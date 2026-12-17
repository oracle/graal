/*
 * Copyright (c) 2017, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package com.oracle.svm.core.thread;

import static com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess.Access.NO_ALLOCATION;
import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import java.io.Serial;

import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Threading.RecurringCallback;
import org.graalvm.nativeimage.Threading.RecurringCallbackAccess;

import com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess;
import com.oracle.svm.core.jfr.sampler.JfrRecurringCallbackExecutionSampler;
import com.oracle.svm.core.pgo.StackSampleRecorder;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalFactory;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalInt;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalObject;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.guest.staging.util.PreallocatedExceptions;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.options.Option;

/**
 * Recurring callbacks are per-thread timers that invoke a specific callback method at regular
 * (best-effort) time intervals. These callbacks are implemented on top of the safepoint mechanism,
 * see {@link SafepointSlowpath} for more details.
 * <p>
 * Recurring callbacks are executed at the end of the safepoint slowpath, so only carefully designed
 * {@link Uninterruptible} Java code may be executed. Running normal Java code, or even worse JDK
 * code, may result in deadlocks or crashes. Problems typically happen because the recurring
 * callback execution has some unexpected side effect on the execution state of the application or
 * VM. Even allocating Java objects can already be enough to cause problems.
 */
public class RecurringCallbackSupport {
    public static class ConcealedOptions {
        @Option(help = "Support a per-thread timer that is called at a specific interval.") //
        public static final HostedOptionKey<Boolean> SupportRecurringCallback = new HostedOptionKey<>(false);

        @Option(help = "Test whether a thread's recurring callback is pending on each transition from native code to Java.") //
        static final HostedOptionKey<Boolean> CheckRecurringCallbackOnNativeToJavaTransition = new HostedOptionKey<>(false);
    }

    /**
     * The value of this thread-local can change at any safepoint (another thread may for example
     * install a recurring callback for all active threads in a VM operation). We need to take this
     * into account when accessing the value.
     */
    private static final FastThreadLocalObject<RecurringCallbackTimer> timerTL = FastThreadLocalFactory.createObject(RecurringCallbackTimer.class, "RecurringCallbackSupport.timer");
    /**
     * A background callback (see {@link #installBackgroundCallback}), or null. While it runs, it is
     * also the value of {@link #timerTL}; it gives way to any other callback and comes back when
     * that one is uninstalled. The PGO stack sampler is the only user.
     */
    private static final FastThreadLocalObject<RecurringCallbackTimer> backgroundTimerTL = FastThreadLocalFactory.createObject(RecurringCallbackTimer.class,
                    "RecurringCallbackSupport.backgroundTimer");
    /** How often callbacks are suspended, whatever the reason; regular callbacks do not run if this is not 0. */
    private static final FastThreadLocalInt suspendedTL = FastThreadLocalFactory.createInt("RecurringCallbackSupport.suspended");
    /**
     * How often background callbacks are suspended: like {@link #suspendedTL}, but without the
     * suspensions that only concern regular callbacks, see {@link #suspendRegularCallbackTimer}.
     */
    private static final FastThreadLocalInt backgroundSuspendedTL = FastThreadLocalFactory.createInt("RecurringCallbackSupport.backgroundSuspended");

    /** Set once a callback displaced a background callback; see {@link #isBackgroundCallbackDisplaced}. */
    private static boolean backgroundCallbackDisplaced;

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean isEnabled() {
        return ConcealedOptions.SupportRecurringCallback.getValue() || JfrRecurringCallbackExecutionSampler.isPresent() || StackSampleRecorder.isPresent();
    }

    public static RecurringCallbackTimer createCallbackTimer(long intervalNanos, RecurringCallback callback) {
        assert isEnabled();
        assert callback != null;

        return new RecurringCallbackTimer(intervalNanos, callback);
    }

    public static RecurringCallbackTimer createUninitializedCallbackTimer() {
        return new RecurringCallbackTimer();
    }

    public static void installCallback(long intervalNanos, RecurringCallback callback) {
        RecurringCallbackTimer timer = createCallbackTimer(intervalNanos, callback);
        installCallback(CurrentIsolate.getCurrentThread(), timer);
    }

    @Uninterruptible(reason = "Prevent VM operations that modify the recurring callbacks.")
    public static void installCallback(IsolateThread thread, RecurringCallbackTimer timer) {
        assert isEnabled();
        assert timer != null;
        assert timer.isInitialized();
        assert thread == CurrentIsolate.getCurrentThread() || VMOperation.isInProgressAtSafepoint();
        assert timerTL.get(thread) == null || timerTL.get(thread) == backgroundTimerTL.get(thread) : "only one callback can be installed at a time";

        /* A background callback gives way; uninstallCallback brings it back. */
        if (timerTL.get(thread) != null) {
            noteBackgroundCallbackDisplaced();
        }
        timerTL.set(thread, timer);
        SafepointCheckCounter.setVolatile(thread, timer.requestedChecks);
    }

    /**
     * Installs a background callback for the current thread. It runs while no other callback is
     * installed: a callback installed later replaces it, and it runs again once that callback is
     * uninstalled. {@link #getCallback} does not report it, so code that installs its callback only
     * into an empty slot, such as the JFR execution sampler, still does. Uninstalling the regular
     * callback does not remove the background callback; {@link #uninstallBackgroundCallback} does.
     * <p>
     * A thread has only one callback slot. The stack sampler of a {@code --pgo-instrument} image
     * uses this background slot so that it never takes that slot away from the JFR execution
     * sampler or from a callback registered with {@code Threading.registerRecurringCallback}. In
     * turn, the sampler takes no samples of a thread while such a callback is installed on it.
     */
    public static void installBackgroundCallback(long intervalNanos, RecurringCallback callback) {
        installBackgroundCallback0(CurrentIsolate.getCurrentThread(), createCallbackTimer(intervalNanos, callback));
    }

    @Uninterruptible(reason = "Prevent VM operations that modify the recurring callbacks.")
    private static void installBackgroundCallback0(IsolateThread thread, RecurringCallbackTimer timer) {
        assert isEnabled();
        assert timer.isInitialized();
        assert backgroundTimerTL.get(thread) == null : "only one background callback can be installed at a time";

        timer.isBackground = true;
        backgroundTimerTL.set(thread, timer);
        if (timerTL.get(thread) == null) {
            timerTL.set(thread, timer);
            SafepointCheckCounter.setVolatile(thread, timer.requestedChecks);
        } else {
            /* Another callback holds the slot already. */
            noteBackgroundCallbackDisplaced();
        }
    }

    /**
     * Whether a regular callback, such as the one of the JFR execution sampler, ever took the
     * callback slot of a thread from a background callback, or found it taken. The background
     * callback, the PGO stack sampler, takes no samples of that thread meanwhile.
     */
    public static boolean isBackgroundCallbackDisplaced() {
        return backgroundCallbackDisplaced;
    }

    @Uninterruptible(reason = "Prevent VM operations that modify the recurring callbacks.")
    private static void noteBackgroundCallbackDisplaced() {
        backgroundCallbackDisplaced = true;
    }

    /**
     * Removes the background callback of {@code thread}; a regular callback stays. The PGO stack
     * sampler calls it when a thread exits. It does not reset {@link SafepointCheckCounter}, just as
     * {@link #uninstallCallback} does not when it leaves no callback: when the counter runs out and
     * no callback is installed, {@link #maybeExecuteCallback} sets it to its maximum.
     */
    @Uninterruptible(reason = "Prevent VM operations that modify the recurring callbacks.")
    public static void uninstallBackgroundCallback(IsolateThread thread) {
        assert isEnabled();
        /* The bulk detach of the threads that an embedder attached at tear-down is the third case. */
        assert thread == CurrentIsolate.getCurrentThread() || VMOperation.isInProgressAtSafepoint() || ThreadsLock.hasExclusiveWriteAccess();

        RecurringCallbackTimer background = backgroundTimerTL.get(thread);
        if (background != null && timerTL.get(thread) == background) {
            timerTL.set(thread, null);
        }
        backgroundTimerTL.set(thread, null);
    }

    @Uninterruptible(reason = "Prevent VM operations that modify the recurring callbacks.")
    public static void uninstallCallback() {
        uninstallCallback(CurrentIsolate.getCurrentThread());
    }

    @Uninterruptible(reason = "Prevent VM operations that modify the recurring callbacks.")
    public static void uninstallCallback(IsolateThread thread) {
        assert isEnabled();
        assert thread == CurrentIsolate.getCurrentThread() || VMOperation.isInProgressAtSafepoint();

        RecurringCallbackTimer background = backgroundTimerTL.get(thread);
        if (background != null && timerTL.get(thread) == background) {
            /* Only the background callback runs; it stays. */
            return;
        }
        timerTL.set(thread, background);
        if (background != null) {
            /* The other timer drove the counter meanwhile, so the background timer starts over. */
            background.restart(thread, System.nanoTime());
        }
    }

    /** The installed callback, or null if there is none or only a background callback runs. */
    @Uninterruptible(reason = "Prevent VM operations that modify the recurring callbacks.", callerMustBe = true)
    public static RecurringCallback getCallback(IsolateThread thread) {
        assert isEnabled();
        assert thread == CurrentIsolate.getCurrentThread() || VMOperation.isInProgressAtSafepoint();

        RecurringCallbackTimer value = timerTL.get(thread);
        if (value != null && value != backgroundTimerTL.get(thread)) {
            return value.callback;
        }
        return null;
    }

    /**
     * Updates the statistics that are used to compute how frequently this thread needs to enter the
     * safepoint slowpath and executes the callback if necessary. This also resets the
     * {@link SafepointCheckCounter} so that some time can pass before this thread enters the
     * safepoint slowpath again.
     *
     * Note that the callback execution may throw exceptions, so this is NOT necessarily fully
     * uninterruptible.
     */
    @Uninterruptible(reason = "Must not contain safepoint checks.")
    static void maybeExecuteCallback() {
        assert VMThreads.StatusSupport.isStatusJava() : "must only be executed when the thread is in Java state";

        RecurringCallbackTimer timer = isEnabled() ? timerTL.get() : null;
        if (timer != null) {
            timer.evaluate();
        } else {
            SafepointCheckCounter.setVolatile(SafepointCheckCounter.MAX_VALUE);
        }
    }

    /**
     * Whether any callback is installed, a background callback included, unlike
     * {@link #getCallback}: this predicate and {@link #needsNativeToJavaSlowpath} are about the
     * timer that drives {@link SafepointCheckCounter}, and a background callback has one too.
     */
    @Uninterruptible(reason = "Prevent VM operations that modify the recurring callbacks.", callerMustBe = true)
    static boolean isCallbackInstalled(IsolateThread thread) {
        return isEnabled() && timerTL.get(thread) != null;
    }

    static boolean needsNativeToJavaSlowpath() {
        return isEnabled() && ConcealedOptions.CheckRecurringCallbackOnNativeToJavaTransition.getValue() && timerTL.get() != null && !isCallbackTimerSuspended();
    }

    /**
     * Suspends the execution of recurring callbacks for the current thread. In some code parts
     * (e.g., when executing VM operations), we need to suspend the recurring callback execution
     * temporarily because we can't deal with arbitrary code execution or thrown exceptions.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static void suspendCallbackTimer(@SuppressWarnings("unused") String reason) {
        if (!isEnabled()) {
            return;
        }

        /*
         * Even if no callback is installed at the moment, we still need to increment the counter
         * because a callback could be installed at a later point.
         */
        incrementSuspended();
        incrementBackgroundSuspended();
    }

    /**
     * Like {@link #suspendCallbackTimer}, but a background callback keeps running. For code that
     * must not run arbitrary callbacks, such as application code that a regular callback could
     * interrupt with an exception, but where a callback that is uninterruptible, allocation-free
     * and lock-free is harmless, like the callback of the PGO stack sampler. Pair it with
     * {@link #resumeRegularCallbackTimer}.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static void suspendRegularCallbackTimer(@SuppressWarnings("unused") String reason) {
        if (!isEnabled()) {
            return;
        }
        incrementSuspended();
    }

    /**
     * Resumes the execution of recurring callbacks for the current thread. The callback execution
     * might be triggered at the next safepoint check.
     */
    @Uninterruptible(reason = "Must not contain safepoint checks.")
    public static void resumeCallbackTimerAtNextSafepointCheck() {
        if (!isEnabled()) {
            return;
        }

        decrementSuspended();
        decrementBackgroundSuspended();
        if (!isTimerOfCurrentThreadSuspended()) {
            RecurringCallbackTimer timer = timerTL.get();
            if (timer != null) {
                long nowNanos = System.nanoTime();
                /*
                 * A lot of time can have passed since callbacks were suspended. Update the
                 * statistics and the counter so that the callback can trigger at the next safepoint
                 * if necessary.
                 */
                timer.updateStatistics(nowNanos);
                timer.updateCounter(nowNanos);
            }
        }
    }

    /**
     * Like {@link #resumeCallbackTimerAtNextSafepointCheck()} but with the difference that this
     * method may trigger the execution of the recurring callback right away.
     */
    public static void resumeCallbackTimer() {
        if (!isEnabled()) {
            return;
        }

        decrementSuspended();
        decrementBackgroundSuspended();
        if (!isTimerOfCurrentThreadSuspended()) {
            resumeCallbackTimer0();
        }
    }

    /** Resumes what {@link #suspendRegularCallbackTimer} suspended; like {@link #resumeCallbackTimer} otherwise. */
    public static void resumeRegularCallbackTimer() {
        if (!isEnabled()) {
            return;
        }

        decrementSuspended();
        if (!isTimerOfCurrentThreadSuspended()) {
            resumeCallbackTimer0();
        }
    }

    /**
     * Whether the timer of the current thread is suspended by its own rule (see
     * {@link RecurringCallbackTimer#isSuspended}), so that a background timer that a resume enables
     * gets its counter set although regular callbacks may still be suspended; without a timer,
     * whether regular callbacks are suspended.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static boolean isTimerOfCurrentThreadSuspended() {
        RecurringCallbackTimer timer = timerTL.get();
        return timer != null ? timer.isSuspended() : isCallbackTimerSuspended();
    }

    @Uninterruptible(reason = "Prevent unexpected recurring callback execution (pending exception must not be destroyed).")
    private static void resumeCallbackTimer0() {
        try {
            maybeExecuteCallback();
        } catch (SafepointException e) {
            /* Callers cannot declare `throws Throwable`. */
            throwUnchecked(RecurringCallbackTimer.getAndClearPendingException());
        }
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean isCallbackUnsupportedOrTimerSuspended() {
        return !isEnabled() || isCallbackTimerSuspended();
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean isCallbackTimerSuspended() {
        assert isEnabled();
        return suspendedTL.get() != 0;
    }

    /** Whether the background callback of the current thread is suspended, which regular suspensions alone do not do. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static boolean isBackgroundCallbackTimerSuspended() {
        assert isEnabled();
        return backgroundSuspendedTL.get() != 0;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static void incrementBackgroundSuspended() {
        assert isEnabled();
        assert backgroundSuspendedTL.get() >= 0;
        backgroundSuspendedTL.set(backgroundSuspendedTL.get() + 1);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static void decrementBackgroundSuspended() {
        assert isEnabled();
        int newValue = backgroundSuspendedTL.get() - 1;
        assert newValue >= 0;
        backgroundSuspendedTL.set(newValue);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static void incrementSuspended() {
        assert isEnabled();
        assert suspendedTL.get() >= 0;
        suspendedTL.set(suspendedTL.get() + 1);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static void decrementSuspended() {
        assert isEnabled();
        int newValue = suspendedTL.get() - 1;
        assert newValue >= 0;
        suspendedTL.set(newValue);
    }

    @SuppressWarnings("unchecked")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static <T extends Throwable> void throwUnchecked(Throwable exception) throws T {
        throw (T) exception; // T is inferred as RuntimeException, but doesn't have to be
    }

    /**
     * Instances of this class are always only used by a single thread.
     *
     * The timer starts with an initial {@link #INITIAL_CHECKS number of safepoint check operations}
     * for the interval and then measures how frequently check operations occur to determine the
     * period of check operations for the requested time intervals. The timer uses an exponentially
     * weighted moving average (EWMA) to adapt to a changing frequency of safepoint checks in the
     * code that the thread executes.
     */
    public static class RecurringCallbackTimer {
        private static final FastThreadLocalObject<Throwable> EXCEPTION_TL = FastThreadLocalFactory.createObject(Throwable.class, "RecurringCallbackTimer.exception");
        private static final RecurringCallbackAccess CALLBACK_ACCESS = new RecurringCallbackAccessImpl();

        /**
         * Weight of the newest sample in {@link #ewmaChecksPerNano}. Older samples have a total
         * weight of 1 - {@link #EWMA_LAMBDA}.
         */
        private static final double EWMA_LAMBDA = 0.3;
        private static final double TARGET_INTERVAL_FLEXIBILITY = 0.95;
        private static final int INITIAL_CHECKS = 100;

        private long targetIntervalNanos;
        private long flexibleTargetIntervalNanos;
        private RecurringCallback callback;

        private int requestedChecks;
        private double ewmaChecksPerNano;
        private long lastCaptureNanos;
        private long lastCallbackExecutionNanos;

        /**
         * This field does not need to be volatile because it is only used by a single thread and
         * only modified in uninterruptible code to prevent recursive recurring callback invocation.
         * As recurring callbacks can only be invoked at safepoint checks, there is never the risk
         * that we see a stale value because of read elimination.
         */
        private boolean isExecuting = false;

        /** Set when this timer is installed as a background callback, which only some suspensions stop. */
        private boolean isBackground;

        RecurringCallbackTimer() {
        }

        RecurringCallbackTimer(long targetIntervalNanos, RecurringCallback callback) {
            initialize(targetIntervalNanos, callback);
        }

        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        @SuppressWarnings("hiding")
        public void initialize(long targetIntervalNanos, RecurringCallback callback) {
            VMError.guarantee(!isInitialized(), "initialize() may only be called once");
            VMError.guarantee(targetIntervalNanos > 0, "invalid recurring callback interval");

            this.targetIntervalNanos = targetIntervalNanos;
            this.flexibleTargetIntervalNanos = (long) (targetIntervalNanos * TARGET_INTERVAL_FLEXIBILITY);
            this.callback = callback;

            long nowNanos = System.nanoTime();
            this.lastCaptureNanos = nowNanos;
            this.lastCallbackExecutionNanos = nowNanos;
            this.requestedChecks = INITIAL_CHECKS;
        }

        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        private boolean isInitialized() {
            return targetIntervalNanos > 0;
        }

        @Uninterruptible(reason = "Prevent recurring callback execution.", callerMustBe = true)
        public static Throwable getAndClearPendingException() {
            Throwable t = EXCEPTION_TL.get();
            VMError.guarantee(t != null, "There must be a recurring callback exception pending.");
            EXCEPTION_TL.set(null);
            return t;
        }

        @Uninterruptible(reason = "Must not contain safepoint checks.")
        void evaluate() {
            long nowNanos = System.nanoTime();
            updateStatistics(nowNanos);
            maybeExecuteCallback(nowNanos);
        }

        @Uninterruptible(reason = "Must be uninterruptible to avoid races with the safepoint code.")
        void updateStatistics(long nowNanos) {
            long elapsedNanos = nowNanos - lastCaptureNanos;

            int skippedChecks = getSkippedChecks(CurrentIsolate.getCurrentThread());
            int executedChecks = requestedChecks - skippedChecks;
            assert executedChecks >= 0;
            if (elapsedNanos > 0 && executedChecks > 0) {
                double checksPerNano = executedChecks / (double) elapsedNanos;
                if (ewmaChecksPerNano == 0) { // initialization
                    ewmaChecksPerNano = checksPerNano;
                } else {
                    ewmaChecksPerNano = EWMA_LAMBDA * checksPerNano + (1 - EWMA_LAMBDA) * ewmaChecksPerNano;
                }
                lastCaptureNanos = nowNanos;
            }
        }

        @Uninterruptible(reason = "Must be uninterruptible to avoid races with the safepoint code.")
        private static int getSkippedChecks(IsolateThread thread) {
            int rawValue = SafepointCheckCounter.getVolatile(thread);
            return rawValue >= 0 ? rawValue : -rawValue;
        }

        @Uninterruptible(reason = "Must not contain safepoint checks.")
        private void maybeExecuteCallback(long nowNanos) {
            if (!shouldExecute(nowNanos)) {
                updateCounter(nowNanos);
                return;
            }

            /*
             * Before executing the callback, reset the safepoint requested counter as we don't want
             * to trigger another callback execution in the near future. Note that we already called
             * updateStatistics() in the caller, so this doesn't skew the recurring callback
             * statistics.
             *
             * Recurring callbacks typically execute VM-internal code that performs hardly any
             * safepoint checks. The number of performed safepoint checks can be very different from
             * the application code. Therefore, we explicitly don't update the recurring callback
             * statistics anywhere in this method as this could skew the numbers.
             */
            setCounter(SafepointCheckCounter.MAX_VALUE);
            try {
                invokeCallback();
                /*
                 * The callback is allowed to throw an exception (e.g., to stop or interrupt
                 * long-running code). All code that must run to reinitialize the recurring callback
                 * state must therefore be in a finally-block.
                 */
            } finally {
                long afterNanos = System.nanoTime();
                lastCallbackExecutionNanos = afterNanos;
                /*
                 * The callback can reach a safepoint check, where another timer can take this
                 * thread's slot (a background callback gives way to it). The counter then belongs
                 * to that timer, which set it when it was installed.
                 */
                if (timerTL.get() == this) {
                    updateCounter(afterNanos);
                }
            }
        }

        @Uninterruptible(reason = "Must not contain safepoint checks.")
        private boolean shouldExecute(long nowNanos) {
            /*
             * Allow the callback to trigger a bit early - otherwise, it can happen that we enter
             * the slowpath many times while closing in on the deadline.
             */
            return !isCallbackDisabled() && nowNanos >= lastCallbackExecutionNanos + flexibleTargetIntervalNanos;
        }

        @Uninterruptible(reason = "Must not contain safepoint checks.")
        private void updateCounter(long nowNanos) {
            long nextDeadline = lastCallbackExecutionNanos + targetIntervalNanos;
            long remainingNanos = nextDeadline - nowNanos;
            if (remainingNanos < 0 && isCallbackDisabled()) {
                /*
                 * If we are already behind the deadline and recurring callbacks are disabled for
                 * some reason, then we can safely assume that there won't be any need to trigger
                 * recurring callback execution for a long time (reenabling the callbacks triggers
                 * the execution explicitly).
                 */
                setCounter(SafepointCheckCounter.MAX_VALUE);
            } else {
                setCounter(checksFor(remainingNanos));
            }
        }

        /** The safepoint checks that this thread performs in {@code nanos}, at its measured rate. */
        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        private int checksFor(long nanos) {
            double checks = ewmaChecksPerNano * nanos;
            return checks > SafepointCheckCounter.MAX_VALUE ? SafepointCheckCounter.MAX_VALUE : ((checks < 1) ? 1 : (int) checks);
        }

        /**
         * Starts this timer over on {@code thread} after another timer drove its
         * {@link SafepointCheckCounter}: the statistics count the checks from now on, and the
         * counter runs out at this timer's next deadline.
         */
        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        void restart(IsolateThread thread, long nowNanos) {
            lastCaptureNanos = nowNanos;
            requestedChecks = checksFor(lastCallbackExecutionNanos + targetIntervalNanos - nowNanos);
            SafepointCheckCounter.setVolatile(thread, requestedChecks);
        }

        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        void setCounter(int value) {
            requestedChecks = value;
            SafepointCheckCounter.setVolatile(value);
        }

        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        private boolean isCallbackDisabled() {
            /*
             * When a thread holds the ThreadsLock with write access, safepoint checks are typically
             * either disallowed or recurring callbacks are explicitly disabled. However, if a
             * thread acquires the ThreadsLock while in STATUS_IN_NATIVE, it is possible to enter
             * the safepoint slowpath when doing the transition back to STATUS_IN_JAVA.
             *
             * Recurring callbacks may trigger VM operations such as GCs. So. deadlocks could happen
             * if we tried to execute a recurring callback while holding the ThreadsLock with write
             * access.
             */
            return isExecuting || isSuspended() || ThreadsLock.hasWriteAccess();
        }

        /**
         * Whether suspensions keep this timer from running its callback: for a background timer
         * only the suspensions that stop background callbacks, otherwise every suspension.
         */
        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        boolean isSuspended() {
            return isBackground ? isBackgroundCallbackTimerSuspended() : isCallbackTimerSuspended();
        }

        /**
         * Recurring callbacks may be executed in any method that contains a safepoint check. This
         * includes methods that need to be allocation free. Therefore, recurring callbacks must not
         * allocate any Java heap memory.
         */
        @Uninterruptible(reason = "Required by caller, but does not apply to callee.", calleeMustBe = false)
        @RestrictHeapAccess(reason = "Recurring callbacks must not allocate.", access = NO_ALLOCATION)
        private void invokeCallback() {
            /*
             * The callback that is invoked below may contain interruptible code. So, we explicitly
             * need to prevent recursive recurring callback invocations.
             */
            isExecuting = true;
            try {
                callback.run(CALLBACK_ACCESS);
            } catch (SafepointException e) {
                throw e;
            } catch (Throwable t) {
                /*
                 * Recurring callbacks are specified to ignore exceptions (except if the exception
                 * is thrown via RecurringCallbackAccess.throwException(), which is handled above).
                 * We cannot even log the exception because that could lead to a StackOverflowError
                 * (especially when the recurring callback failed with a StackOverflowError).
                 */
            } finally {
                isExecuting = false;
            }
        }

        /**
         * We need to distinguish between arbitrary exceptions (must be swallowed) and exceptions
         * that are thrown via {@link RecurringCallbackAccess#throwException} (must be forwarded to
         * the application). When a recurring callback uses
         * {@link RecurringCallbackAccess#throwException}, we store the exception in a thread local
         * (to avoid allocations) and throw a pre-allocated marker exception instead. We catch the
         * marker exception internally, accesses the thread local, and rethrow that exception.
         */
        private static final class RecurringCallbackAccessImpl implements RecurringCallbackAccess {
            @Override
            public void throwException(Throwable t) {
                EXCEPTION_TL.set(t);
                throw SafepointException.SINGLETON;
            }
        }
    }

    static final class SafepointException extends RuntimeException {
        public static final SafepointException SINGLETON = PreallocatedExceptions.prepare(new SafepointException());

        @Serial //
        private static final long serialVersionUID = 1L;

        private SafepointException() {
        }
    }
}
