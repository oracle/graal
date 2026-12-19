/*
 * Copyright (c) 2016, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.monitor;

import static jdk.graal.compiler.nodes.extended.BranchProbabilityNode.EXTREMELY_SLOW_PATH_PROBABILITY;
import static jdk.graal.compiler.nodes.extended.BranchProbabilityNode.FAST_PATH_PROBABILITY;
import static jdk.graal.compiler.nodes.extended.BranchProbabilityNode.SLOW_PATH_PROBABILITY;
import static jdk.graal.compiler.nodes.extended.BranchProbabilityNode.probability;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.word.impl.BarrieredAccess;

import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.DynamicHubCompanion;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.core.WeakIdentityHashMap;
import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.jfr.JfrTicks;
import com.oracle.svm.core.jfr.events.JavaMonitorInflateEvent;
import com.oracle.svm.core.monitor.JavaMonitorQueuedSynchronizer.JavaMonitorConditionObject;
import com.oracle.svm.guest.staging.snippets.SubstrateForeignCallTarget;
import com.oracle.svm.guest.staging.core.stack.StackOverflowCheck;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalFactory;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalInt;
import com.oracle.svm.core.thread.JavaThreads;
import com.oracle.svm.guest.staging.core.thread.ThreadStatus;
import com.oracle.svm.core.thread.VMOperationControl;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.SingleLayer;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredInstallationKind.InitialLayerOnly;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.core.common.SuppressFBWarnings;
import jdk.graal.compiler.nodes.PiNode;
import jdk.graal.compiler.nodes.SnippetAnchorNode;
import jdk.graal.compiler.replacements.ReplacementsUtil;
import jdk.internal.misc.Unsafe;

/**
 * Implementation of synchronized-related operations.
 *
 * Most objects used in synchronization operations have a dedicated memory in the object to store a
 * {@link JavaMonitor}. The offset of this memory slot is not fixed, but stored separately for each
 * class, see {@link #getMonitorOffset}. The monitor is implemented with a {@link JavaMonitor}. The
 * first synchronization operation on an object lazily initializes the memory slot with a new
 * {@link JavaMonitor}.
 *
 * There are a few exceptions: Some classes {@link String} and {@link DynamicHub} never have a
 * monitor slot because we want instances in the image heap to be immutable. Arrays never have a
 * monitor slot because it would increase the size of every array and it is not possible to
 * distinguish between arrays with different header sizes. See
 * {@code UniverseBuilder.getImmutableTypes()} for details.
 *
 * Synchronization on {@link String}, arrays, and other types not having a monitor slot fall back to
 * a monitor stored in the {@link #stripes additional monitor maps}. Synchronization of such objects
 * is slower than with a monitor slot because every access takes a map lock. The additional monitor
 * map is split into {@link #STRIPE_COUNT} independent stripes (each with its own map and lock), so
 * threads that synchronize on different objects without a monitor slot mostly use different locks.
 *
 * Since {@link DynamicHub} is also the {@link java.lang.Class} object at run time and static
 * synchronized methods in Java synchronize on the {@link Class} object, using the additional
 * monitor map for {@link DynamicHub} is not an option. Therefore, {@link #replaceObject} replaces
 * {@link DynamicHub} instances with their {@link DynamicHubCompanion} instance (which is mutable)
 * and performs synchronization on the {@link DynamicHubCompanion}.
 *
 * Classes that might be synchronized by the code accessing the additional monitor map must never
 * use the additional monitor map themselves, otherwise recursive map manipulation can corrupt the
 * map. {@link #FORCE_MONITOR_SLOT_TYPES} contains all classes that must have a monitor slot
 * themselves for such correctness reasons.
 *
 * {@link Condition} objects are used to implement {@link #wait()} and {@link #notify()}. When an
 * object monitor needs a condition object, it is atomically swapped into its
 * {@link JavaMonitorConditionObject} field.
 */
@SingletonTraits(access = AllAccess.class, layeredCallbacks = SingleLayer.class, layeredInstallationKind = InitialLayerOnly.class)
public class MultiThreadedMonitorSupport extends MonitorSupport {

    private static final Unsafe UNSAFE = Unsafe.getUnsafe();

    /**
     * Types that are used to implement the secondary storage for monitor slots cannot themselves
     * use the additional monitor maps. That could result in recursive manipulation of a stripe's
     * map, which could lead to table corruptions and double insertion of a monitor for the same
     * object, or in taking a second stripe, which can deadlock. Therefore, these types will always
     * get a monitor slot. The boolean value specifies if the monitor slot is also needed for
     * subtypes.
     */
    @Platforms(Platform.HOSTED_ONLY.class)//
    public static final Map<Class<?>, Boolean> FORCE_MONITOR_SLOT_TYPES;

    static {
        try {
            HashMap<Class<?>, Boolean> monitorTypes = new HashMap<>();
            /*
             * The com.oracle.svm.core.WeakIdentityHashMap used to model the
             * com.oracle.svm.core.monitor.MultiThreadedMonitorSupport#stripes maps use
             * java.lang.ref.ReferenceQueue internally. The ReferenceQueue uses the inner static
             * class Lock for all its locking needs.
             */
            monitorTypes.put(Class.forName("java.lang.ref.ReferenceQueue$Lock"), false);
            /* The WeakIdentityHashMap also synchronizes on its internal ReferenceQueue field. */
            monitorTypes.put(java.lang.ref.ReferenceQueue.class, false);

            /*
             * Whenever the monitor allocation in
             * MultiThreadedMonitorSupport.getOrCreateMonitorFromMap() is done via
             * ThreadLocalAllocation.slowPathNewInstance() then
             * LinuxPhysicalMemory$PhysicalMemorySupportImpl.sizeFromCGroup() is called which
             * triggers file IO using the synchronized java.io.FileDescriptor.attach().
             */
            monitorTypes.put(java.io.FileDescriptor.class, false);

            /*
             * LinuxPhysicalMemory$PhysicalMemorySupportImpl.sizeFromCGroup() also calls
             * java.io.FileInputStream.close() which synchronizes on a 'Object closeLock = new
             * Object()' object. We cannot modify the type of the monitor since it is in JDK code.
             * Adding a monitor slot to java.lang.Object doesn't impact any subtypes.
             *
             * This should also take care of the synchronization in
             * ReferenceInternals.processPendingReferences().
             */
            monitorTypes.put(java.lang.Object.class, false);

            /*
             * The map access in MultiThreadedMonitorSupport.getOrCreateMonitorFromMap() calls
             * System.identityHashCode() which on the slow path calls
             * IdentityHashCodeSupport.generateIdentityHashCode(). The hashcode generation calls
             * SplittableRandomAccessors.initialize() which synchronizes on an instance of
             * SplittableRandomAccessors.
             */
            monitorTypes.put(Class.forName("com.oracle.svm.core.jdk.SplittableRandomAccessors"), false);

            /*
             * PhantomCleanable.remove() synchronizes on an instance of PhantomCleanable. When the
             * secondary storage monitors map is modified it can trigger a slow-path-new-instance
             * allocation which in turn can trigger a GC which processes all the pending cleaners.
             */
            monitorTypes.put(Class.forName("jdk.internal.ref.PhantomCleanable"), false);

            /*
             * Use as the delegate for locking on {@link Class} (i.e. {@link DynamicHub}) since the
             * hub itself must be immutable.
             */
            monitorTypes.put(DynamicHubCompanion.class, false);

            /*
             * When a thread exits, it synchronizes on its Java Thread object and changes its state
             * to TERMINATED. Without an explicit monitor slot, the thread could get parked when
             * unlocking its own mutex (because we need to lock the shared monitor map). If the
             * thread gets blocked during unlocking, its thread state would change unexpectedly.
             */
            monitorTypes.put(Thread.class, true);

            FORCE_MONITOR_SLOT_TYPES = Collections.unmodifiableMap(monitorTypes);
        } catch (ClassNotFoundException e) {
            throw VMError.shouldNotReachHere("Error building the list of types that always need a monitor slot.", e);
        }
    }

    /**
     * Secondary storage for monitor slots. Synchronized to prevent concurrent access and
     * modification.
     */
    private final MonitorMapStripe[] stripes = createStripes();

    /**
     * Set to 1 while the current thread holds the lock of any stripe. A thread must never hold two
     * stripes (or the same stripe twice): that would corrupt a map, and acquiring stripes in
     * different orders in different threads would deadlock. One flag covers all stripes in constant
     * time, instead of asking each stripe's lock whether the current thread holds it.
     */
    private static final FastThreadLocalInt stripeLockedTL = FastThreadLocalFactory.createInt("MultiThreadedMonitorSupport.stripeLocked");

    /**
     * Number of stripes of the additional monitor map, must be a power of two. Two different objects
     * share a stripe with a chance of 1 in {@value}. The stripes are created with the singleton at
     * image build time and live in the image heap, where each costs about 200 bytes because it
     * starts with a small empty table.
     */
    public static final int STRIPE_COUNT = 64;
    private static final int STRIPE_SHIFT = Integer.SIZE - Integer.numberOfTrailingZeros(STRIPE_COUNT);

    /**
     * One part of the secondary storage for monitors: a map and the lock that guards it. Stale weak
     * entries of a map are removed on the next access of that same stripe.
     */
    private static final class MonitorMapStripe {
        /** The monitors of the objects that map to this stripe, guarded by {@link #lock}. */
        final WeakIdentityHashMap<Object, JavaMonitor> monitors = new WeakIdentityHashMap<>();
        /** Guards {@link #monitors}. */
        final ReentrantLock lock = new ReentrantLock();
    }

    /**
     * Creates the stripes.
     *
     * @return a new array with {@link #STRIPE_COUNT} initialized stripes
     */
    private static MonitorMapStripe[] createStripes() {
        MonitorMapStripe[] result = new MonitorMapStripe[STRIPE_COUNT];
        for (int i = 0; i < result.length; i++) {
            result[i] = new MonitorMapStripe();
        }
        return result;
    }

    /**
     * Computes the stripe of an object from its identity hash code. The hash is multiplied by an odd
     * constant derived from the golden ratio and the highest bits of the product are used. The map
     * inside a stripe selects its bucket from the lowest bits of the hash, so the stripe and the
     * bucket do not depend on the same bits and the buckets of a stripe stay evenly used.
     *
     * @param identityHash the value of {@link System#identityHashCode(Object)} of the object
     * @return an index in the range 0 (inclusive) to {@link #STRIPE_COUNT} (exclusive)
     */
    public static int stripeIndex(int identityHash) {
        return (identityHash * 0x9E3779B9) >>> STRIPE_SHIFT;
    }

    /**
     * Returns the lock of a stripe. Only meant for tests that need to hold a stripe.
     *
     * @param index the stripe index, see {@link #stripeIndex(int)}
     * @return the lock that guards the stripe
     * @throws ArrayIndexOutOfBoundsException if the index is not a valid stripe index
     */
    public ReentrantLock getStripeLock(int index) {
        return stripes[index].lock;
    }

    @Override
    public int getParkedThreadStatus(Thread thread, boolean timed) {
        Object blocker = LockSupport.getBlocker(thread);
        if (blocker instanceof JavaMonitorConditionObject) {
            // Blocked on one of the condition objects that implement Object.wait()
            return timed ? ThreadStatus.IN_OBJECT_WAIT_TIMED : ThreadStatus.IN_OBJECT_WAIT;
        } else if (blocker instanceof JavaMonitor) {
            // Blocked directly on the lock
            return ThreadStatus.BLOCKED_ON_MONITOR_ENTER;
        }
        return timed ? ThreadStatus.PARKED_TIMED : ThreadStatus.PARKED;
    }

    @Override
    public void ensureInitialized(Object obj) {
        JavaMonitor monitor = getOrCreateMonitor(obj, MonitorInflationCause.VM_INTERNAL);
        monitor.getOrCreateCondition(true);
    }

    @SubstrateForeignCallTarget(stubCallingConvention = false)
    @Uninterruptible(reason = "Avoid stack overflow error before yellow zone has been activated")
    private static void slowPathMonitorEnter(Object obj) {
        try {
            singleton().monitorEnter(obj, MonitorInflationCause.MONITOR_ENTER);

        } catch (OutOfMemoryError ex) {
            /*
             * Exposing OutOfMemoryError to application. Note that since the foreign call from
             * snippets to this method does not have an exception edge, it is possible this throw
             * will miss the proper exception handler.
             */
            throw ex;
        } catch (Throwable ex) {
            /*
             * The foreign call from snippets to this method does not have an exception edge. So we
             * could miss an exception handler if we unwind an exception from this method.
             *
             * The only exception that the monitorenter bytecode is specified to throw is a
             * NullPointerException, and the null check already happens beforehand. So any exception
             * would be surprising to users anyway.
             *
             * Finally, it would not be clear whether the monitor is locked or unlocked in case of
             * an exception.
             */
            throw VMError.shouldNotReachHere("Unexpected exception in MonitorSupport.monitorEnter", ex);
        }
    }

    @Override
    @Uninterruptible(reason = "Avoid stack overflow error before yellow zone has been activated", calleeMustBe = false)
    public final void monitorEnter(Object obj, MonitorInflationCause cause) {
        /*
         * A stack overflow error for a monitorenter bytecode would be unexpected and cannot be
         * thrown reliably (see slow path). On other code paths, a stack overflow in the middle of
         * monitor code still poses a danger of corrupting state, although, unlike for exit, wait,
         * and notify, no specific failure pattern is known for acquiring a monitor. In any case,
         * enabling the yellow zone prevents stack overflows to begin with.
         */
        StackOverflowCheck.singleton().makeYellowZoneAvailable();
        VMOperationControl.guaranteeOkayToBlock("No Java synchronization must be performed within a VMOperation: if the object is already locked, the VM is deadlocked");
        try {
            monitorEnterImpl(obj, cause);
        } finally {
            StackOverflowCheck.singleton().protectYellowZone();
        }
    }

    protected void monitorEnterImpl(Object obj, MonitorInflationCause cause) {
        if (probability(SLOW_PATH_PROBABILITY, !tryInflatedMonitorEnter(obj, getMonitorOffset(obj)))) {
            JavaMonitor lockObject = getOrCreateMonitor(obj, cause);
            lockObject.monitorEnter(obj);
        }
    }

    @AlwaysInline("monitor fast path")
    static boolean tryInflatedMonitorEnter(Object obj, int monitorOffset) {
        if (probability(FAST_PATH_PROBABILITY, monitorOffset != 0)) {
            Object existingMonitor = BarrieredAccess.readObject(obj, monitorOffset);
            return tryFastMonitorEnter(existingMonitor);
        }
        return false;
    }

    @AlwaysInline("monitor fast path")
    protected static boolean tryFastMonitorEnter(Object existingMonitor) {
        if (probability(FAST_PATH_PROBABILITY, existingMonitor != null)) {
            if (probability(EXTREMELY_SLOW_PATH_PROBABILITY, !VMOperationControl.isOkayToBlock())) {
                return false; // fail on slow-path
            }

            if (GraalDirectives.inIntrinsic()) {
                ReplacementsUtil.dynamicAssert(existingMonitor instanceof JavaMonitor, "expecting inflated monitor");
            } else {
                assert existingMonitor instanceof JavaMonitor;
            }

            JavaMonitor inflatedMonitor = (JavaMonitor) PiNode.piCast(existingMonitor, JavaMonitor.class, false, true, SnippetAnchorNode.anchor());
            return inflatedMonitor.tryFastMonitorEnter();
        }
        return false;
    }

    @AlwaysInline("monitor fast path")
    public static int tryFastBalancedMonitorExit(Object existingMonitor) {
        /*
         * Because Graal enforces structured locking, and we do not support deflation, if we reach
         * here, we must always have an inflated monitor.
         */
        ReplacementsUtil.dynamicAssert(existingMonitor instanceof JavaMonitor, "expecting inflated monitor");

        JavaMonitor inflatedMonitor = (JavaMonitor) PiNode.piCast(existingMonitor, JavaMonitor.class, false, true, SnippetAnchorNode.anchor());
        return inflatedMonitor.tryFastBalancedMonitorExit();
    }

    @SubstrateForeignCallTarget(stubCallingConvention = false)
    @Uninterruptible(reason = "Avoid stack overflow error before yellow zone has been activated", calleeMustBe = false)
    private static void slowPathMonitorExit(Object obj, int status) {
        StackOverflowCheck.singleton().makeYellowZoneAvailable();
        try {
            ((MultiThreadedMonitorSupport) singleton()).slowPathMonitorExit0(obj, status);

        } catch (OutOfMemoryError ex) {
            /*
             * Exposing OutOfMemoryError to application. Note that since the foreign call from
             * snippets to this method does not have an exception edge, it is possible this throw
             * will miss the proper exception handler.
             */
            throw ex;
        } catch (Throwable ex) {
            /*
             * The foreign call from snippets to this method does not have an exception edge. So we
             * could miss an exception handler if we unwind an exception from this method.
             *
             * Graal enforces structured locking and unlocking. This is a restriction compared to
             * the Java Virtual Machine Specification, but it ensures that we never need to throw an
             * IllegalMonitorStateException.
             */
            throw VMError.shouldNotReachHere("Unexpected exception in MonitorSupport.monitorExit", ex);

        } finally {
            StackOverflowCheck.singleton().protectYellowZone();
        }
    }

    private void slowPathMonitorExit0(Object obj, int status) {
        if (status == JavaMonitor.FastMonitorExitStatus.MUST_SIGNAL_SUCCESSOR) {
            Object existingMonitor = BarrieredAccess.readObject(obj, getMonitorOffset(obj));
            ((JavaMonitor) existingMonitor).signalReleaseSuccessor();
        } else if (status == JavaMonitor.FastMonitorExitStatus.USE_SLOW_PATH) {
            /*
             * Monitor inflation cannot happen here because Graal enforces structured locking and
             * unlocking.
             */
            monitorExitImpl(obj, MonitorInflationCause.VM_INTERNAL);
        } else {
            throw VMError.shouldNotReachHere("Invalid status code from monitorexit fast-path: " + status);
        }
    }

    @Override
    @Uninterruptible(reason = "Avoid stack overflow error before yellow zone has been activated", calleeMustBe = false)
    public final void monitorExit(Object obj, MonitorInflationCause cause) {
        /* A stack overflow here could release the lock without waking a successor. */
        StackOverflowCheck.singleton().makeYellowZoneAvailable();
        try {
            monitorExitImpl(obj, cause);
        } finally {
            StackOverflowCheck.singleton().protectYellowZone();
        }
    }

    protected void monitorExitImpl(Object obj, MonitorInflationCause cause) {
        JavaMonitor lockObject = getOrCreateMonitor(obj, cause);
        lockObject.monitorExit();
    }

    @Override
    public Object prepareRelockObject(Object obj) {
        /*
         * We ensure that the lock for the object exists, so that the actual re-locking during
         * deoptimization can be uninterruptible.
         *
         * Unfortunately, we cannot do any assertion checking in this method: deoptimization can run
         * in any thread, i.e., not necessarily in the thread that the lock will be for. And while
         * the frame that is deoptimized must have had the object locked, the thread could have
         * given up the lock as part of a wait() - so at this time any thread is allowed to hold the
         * lock.
         *
         * Because any thread can hold the lock at this time, there is no way we can patch any
         * internal state of the lock immediately here. The actual state patching therefore happens
         * later in doRelockObject.
         */
        return getOrCreateMonitor(obj, MonitorInflationCause.VM_INTERNAL);
    }

    @Uninterruptible(reason = "called during deoptimization")
    @Override
    public void doRelockObject(Object obj, Object lockData) {
        JavaMonitor lock = (JavaMonitor) lockData;
        lock.relockObject();
    }

    @Override
    public boolean isLockedByCurrentThread(Object obj) {
        JavaMonitor lockObject = getMonitor(obj);
        return lockObject != null && lockObject.isHeldByCurrentThread();
    }

    @Override
    public boolean isLockedByAnyThread(Object obj) {
        JavaMonitor lockObject = getMonitor(obj);
        return lockObject != null && lockObject.isLocked();
    }

    @Override
    @Uninterruptible(reason = "Avoid stack overflow error before yellow zone has been activated", calleeMustBe = false)
    protected final void doWait(Object obj, long timeoutMillis) throws InterruptedException {
        /* A stack overflow here could return control to the caller without reacquiring the lock. */
        StackOverflowCheck.singleton().makeYellowZoneAvailable();
        try {
            doWaitImpl(obj, timeoutMillis);
        } finally {
            StackOverflowCheck.singleton().protectYellowZone();
        }
    }

    @SuppressFBWarnings(value = {"WA_AWAIT_NOT_IN_LOOP"}, justification = "This method is a wait implementation.")
    private void doWaitImpl(Object obj, long timeoutMillis) throws InterruptedException {
        /*
         * Our monitor implementation does not pin virtual threads, so avoid
         * jdk.internal.misc.Blocker which expects and asserts that a virtual thread is pinned
         * unless the thread is pinned for other reasons. Also, we get interrupted on the virtual
         * thread instead of the carrier thread, which clears the carrier thread's interrupt status
         * too, so we don't have to intercept an InterruptedException from the carrier thread to
         * clear the virtual thread interrupt.
         */
        boolean attempted = false;
        boolean pinned = JavaThreads.isCurrentThreadVirtualAndPinned();
        if (pinned) {
            attempted = Target_jdk_internal_misc_Blocker.begin();
        }
        try {
            /*
             * Ensure that the current thread holds the lock. Required by the specification of
             * Object.wait, and also required for our implementation.
             */
            JavaMonitor lock = ensureLocked(obj, MonitorInflationCause.WAIT);
            JavaMonitorConditionObject condition = lock.getOrCreateCondition(true);
            if (timeoutMillis == 0L) {
                condition.await(obj);
            } else {
                condition.await(obj, timeoutMillis, TimeUnit.MILLISECONDS);
            }
        } finally {
            if (pinned) {
                Target_jdk_internal_misc_Blocker.end(attempted);
            }
        }
    }

    @Override
    @Uninterruptible(reason = "Avoid stack overflow error before yellow zone has been activated", calleeMustBe = false)
    public final void notify(Object obj, boolean notifyAll) {
        /*
         * A stack overflow here might skip threads to notify, and might drop a thread entirely when
         * transferring waiters to the lock contender queue, leaving it stranded.
         */
        StackOverflowCheck.singleton().makeYellowZoneAvailable();
        try {
            notifyImpl(obj, notifyAll);
        } finally {
            StackOverflowCheck.singleton().protectYellowZone();
        }
    }

    protected void notifyImpl(Object obj, boolean notifyAll) {
        /* Make sure the current thread holds the lock on the receiver. */
        JavaMonitor lock = ensureLocked(obj, MonitorInflationCause.NOTIFY);
        /* Find the wait/notify condition of the receiver. */
        JavaMonitorConditionObject condition = lock.getOrCreateCondition(false);
        /* If the receiver does not have a condition, then it has not been waited on. */
        if (condition != null) {
            if (notifyAll) {
                condition.signalAll();
            } else {
                condition.signal();
            }
        }
    }

    /** Returns the lock of the object. */
    protected JavaMonitor ensureLocked(Object obj, MonitorInflationCause cause) {
        JavaMonitor lockObject = getOrCreateMonitor(obj, cause);
        if (!lockObject.isHeldByCurrentThread()) {
            throw new IllegalMonitorStateException("Receiver is not locked by the current thread.");
        }
        return lockObject;
    }

    protected static int getMonitorOffset(Object obj) {
        return DynamicHub.fromClass(obj.getClass()).getMonitorOffset();
    }

    protected static Object replaceObject(Object unreplacedObject) {
        if (unreplacedObject instanceof DynamicHub) {
            /*
             * Classes (= DynamicHub) never have a monitor slot because they must be immutable.
             * Since the companion object is never exposed to user code, we can use it as a
             * replacement object that is mutable and is marked to always have a monitor slot.
             */
            return ((DynamicHub) unreplacedObject).getCompanion();
        }
        return unreplacedObject;
    }

    protected final JavaMonitor getMonitor(Object obj) {
        return getOrCreateMonitor(obj, false, null);
    }

    protected final JavaMonitor getOrCreateMonitor(Object obj, MonitorInflationCause cause) {
        return getOrCreateMonitor(obj, true, cause);
    }

    private JavaMonitor getOrCreateMonitor(Object obj, boolean createIfNotExisting, MonitorInflationCause cause) {
        int monitorOffset = getMonitorOffset(obj);
        if (monitorOffset != 0) {
            /* The common case: pointer to the monitor reserved in the object. */
            return getOrCreateMonitorFromObject(obj, createIfNotExisting, monitorOffset, cause);
        } else {
            return getOrCreateMonitorSlow(obj, createIfNotExisting, cause);
        }
    }

    private JavaMonitor getOrCreateMonitorSlow(Object unreplacedObject, boolean createIfNotExisting, MonitorInflationCause cause) {
        Object replacedObject = replaceObject(unreplacedObject);
        if (replacedObject != unreplacedObject) {
            int monitorOffset = getMonitorOffset(replacedObject);
            if (monitorOffset != 0) {
                return getOrCreateMonitorFromObject(replacedObject, createIfNotExisting, monitorOffset, cause);
            }
        }
        /* No memory reserved for a lock in the object, fall back to secondary storage. */
        return getOrCreateMonitorFromMap(replacedObject, createIfNotExisting, cause);
    }

    protected JavaMonitor getOrCreateMonitorFromObject(Object obj, boolean createIfNotExisting, int monitorOffset, MonitorInflationCause cause) {
        JavaMonitor existingMonitor = (JavaMonitor) BarrieredAccess.readObject(obj, monitorOffset);
        if (existingMonitor != null || !createIfNotExisting) {
            return existingMonitor;
        }
        long startTicks = JfrTicks.elapsedTicks();
        /* Atomically put a new lock in place of the null at the monitorOffset. */
        JavaMonitor newMonitor = newMonitorLock();
        if (UNSAFE.compareAndSetReference(obj, monitorOffset, null, newMonitor)) {
            JavaMonitorInflateEvent.emit(obj, startTicks, cause);
            return newMonitor;
        }
        /* We lost the race, use the lock some other thread installed. */
        return (JavaMonitor) BarrieredAccess.readObject(obj, monitorOffset);
    }

    protected JavaMonitor getOrCreateMonitorFromMap(Object obj, boolean createIfNotExisting, MonitorInflationCause cause) {
        IsolateThread thread = CurrentIsolate.getCurrentThread();
        VMError.guarantee(stripeLockedTL.get(thread) == 0,
                        "Recursive manipulation of the additional monitor maps can lead to table corruptions and double insertion of a monitor for the same object, or to a deadlock between stripes");

        /*
         * Lock the stripe of the object and maybe add a monitor for this object. Only objects that
         * map to the same stripe contend for the lock.
         */
        int identityHashCode = System.identityHashCode(obj);
        MonitorMapStripe stripe = stripes[stripeIndex(identityHashCode)];
        stripe.lock.lock();
        stripeLockedTL.set(thread, 1);
        try {
            /* The map does not compute the identity hash code again. */
            JavaMonitor existingMonitor = stripe.monitors.getWithIdentityHashCode(obj, identityHashCode);
            if (existingMonitor != null || !createIfNotExisting) {
                return existingMonitor;
            }
            return createMonitorAndAddToMap(stripe, obj, cause);
        } finally {
            stripeLockedTL.set(thread, 0);
            stripe.lock.unlock();
        }
    }

    @NeverInline("Prevent deadlocks in case of an OutOfMemoryError.")
    private JavaMonitor createMonitorAndAddToMap(MonitorMapStripe stripe, Object obj, MonitorInflationCause cause) {
        long startTicks = JfrTicks.elapsedTicks();
        JavaMonitor newMonitor = newMonitorLock();
        JavaMonitor previousEntry = stripe.monitors.put(obj, newMonitor);
        VMError.guarantee(previousEntry == null, "Replaced monitor in secondary storage map");
        JavaMonitorInflateEvent.emit(obj, startTicks, cause);
        return newMonitor;
    }

    protected JavaMonitor newMonitorLock() {
        return new JavaMonitor();
    }
}

@TargetClass(className = "jdk.internal.misc.Blocker")
final class Target_jdk_internal_misc_Blocker {

    @Alias
    public static native boolean begin();

    @Alias
    public static native void end(boolean attempted);
}
