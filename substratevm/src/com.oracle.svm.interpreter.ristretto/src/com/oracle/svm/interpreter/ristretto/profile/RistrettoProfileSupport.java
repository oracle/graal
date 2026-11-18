/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.interpreter.ristretto.profile;

import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReference;

import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.graal.meta.SubstrateInstalledCodeImpl;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.guest.staging.option.RuntimeOptionKey;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.interpreter.metadata.CremaResolvedJavaMethodImpl;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.profile.MethodProfile;
import com.oracle.svm.interpreter.ristretto.RistrettoConstants;
import com.oracle.svm.interpreter.ristretto.RistrettoFeature;
import com.oracle.svm.interpreter.ristretto.RistrettoOptions;
import com.oracle.svm.interpreter.ristretto.meta.RistrettoMethod;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.graal.compiler.nodes.PauseNode;

public class RistrettoProfileSupport {

    public static final AtomicIntegerFieldUpdater<RistrettoMethod> COMPILATION_STATE_UPDATER = AtomicIntegerFieldUpdater.newUpdater(RistrettoMethod.class, "compilationState");

    @Fold
    public static boolean isEnabled() {
        return ImageSingletons.contains(RistrettoFeature.class);
    }

    public static void trace(RuntimeOptionKey<Boolean> optionKey, String msg, Object... args) {
        if (optionKey.getValue()) {
            Log.log().string(String.format(msg, args));
        }
    }

    /**
     * Profiles a method call and manages the compilation submission process for the Ristretto
     * interpreter. This method implements a thread-safe state machine that handles the lifecycle of
     * method profiling and compilation in a multithreaded environment.
     * <p>
     * For details about the life-cycle of compilations for a given method see
     * {@link RistrettoCompileStateMachine}.
     * <h3>Thread Safety and Invariants</h3>
     * <ul>
     * <li><strong>Atomic State Transitions:</strong> All state changes use
     * {@link AtomicIntegerFieldUpdater#compareAndSet} to ensure thread-safe updates</li>
     * <li><strong>Single Compilation Guarantee:</strong> Each method is compiled exactly once. The
     * first thread that crosses the invocation threshold wins the INTERPRETED-&gt;SUBMITTED
     * transition; duplicate submitters must observe the advanced state and return instead of
     * retrying the submission CAS forever. Once in SUBMITTED or COMPILED state, no further
     * profiling occurs</li>
     * <li><strong>Initialization:</strong> The INIT_VAL to INITIALIZING transition initializes
     * compilation state. Bytecode profiles are allocated lazily when needed</li>
     * <li><strong>Atomic Counting:</strong> Invocation counter increments are atomic with respect to
     * other increments and counter resets</li>
     * <li><strong>Non-Blocking Submission:</strong> Compilation submission only occurs when the
     * invocation count exceeds {@link RistrettoOptions#JITCompilerInvocationThreshold}</li>
     * </ul>
     *
     * <h3>Integration with Compilation Manager</h3> When compilation is triggered, a
     * {@link RistrettoCompilationRequest} is submitted to the {@link RistrettoCompilationManager}
     * via {@link RistrettoCompilationManager#submitCompilationRequest}. The manager uses a
     * {@link PriorityBlockingQueue} for thread-safe queuing and a fixed thread pool for concurrent
     * compilation processing.
     *
     * @param iMethod the interpreter-resolved method being called; only
     *            {@link CremaResolvedJavaMethodImpl} methods participate in runtime compilation
     *            profiling. Other interpreter methods, for example metadata-only AOT methods or
     *            synthetic helpers that are not loaded through Crema, cannot own runtime profiling
     *            state.
     * @return the activation's profile, or null when profiling is disabled or the method has no
     *         bytecodes to profile
     */
    @AlwaysInline("Keep the compilation-disabled interpreter entry call-free")
    public static MethodProfile profileMethodEntry(InterpreterResolvedJavaMethod iMethod) {
        if (!SubstrateOptions.useRistretto()) {
            return null;
        }
        if (!RistrettoProfileSupport.isEnabled()) {
            return null;
        }
        if (!RistrettoOptions.isCompilationEnabled()) {
            return null;
        }
        return profileMethodEntryEnabled(iMethod);
    }

    @NeverInline("Keep the Ristretto profiling state machine out of the interpreter root")
    private static MethodProfile profileMethodEntryEnabled(InterpreterResolvedJavaMethod iMethod) {
        if (!(iMethod instanceof CremaResolvedJavaMethodImpl)) {
            return null;
        }
        final RistrettoMethod rMethod = RistrettoMethod.getOrCreate(iMethod);

        // Direct reads preserve volatile semantics without the field updater's access checks.
        int oldState = rMethod.compilationState;
        if (oldState == RistrettoConstants.COMPILE_STATE_INTERPRETED) {
            return methodEntryInterpretedCase(iMethod, rMethod);
        }
        return profileMethodEntrySlow(iMethod, rMethod, oldState);
    }

    @NeverInline("Keep initialization and non-interpreted states out of the ordinary entry path")
    private static MethodProfile profileMethodEntrySlow(InterpreterResolvedJavaMethod iMethod, RistrettoMethod rMethod, int initialState) {
        int oldState = initialState;
        if (!RistrettoCompileStateMachine.shouldEnterProfiling(oldState)) {
            /*
             * Invocation-entry compilation is done, but an interpreted activation can still execute
             * loop backedges, for example after deoptimization. Return a profile, allocating it if
             * needed, so OSR can compile and enter while root code remains installed. Methods with
             * no bytecodes to profile return null.
             */
            trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Should not enter profiling for method %s because of state %s%n", iMethod,
                            RistrettoCompileStateMachine.toString(oldState));
            return rMethod.getOrCreateProfileIfNeeded();
        }

        // this point is only reached for state=INIT_VAL|INITIALIZING|NEVER_COMPILED
        do {
            switch (oldState) {
                case RistrettoConstants.COMPILE_STATE_INIT_VAL: {
                    /*
                     * Initialize compilation state by switching to INITIALIZING. Bytecode profile
                     * allocation is independent and happens only when needed.
                     */
                    methodEntryInitCase(iMethod, rMethod);
                    break;
                }
                case RistrettoConstants.COMPILE_STATE_SUBMITTED:
                case RistrettoConstants.COMPILE_STATE_COMPILED: {
                    profileSkipCase(iMethod, rMethod);
                    return null;
                }
                case RistrettoConstants.COMPILE_STATE_INTERPRETED: {
                    // we only increment (and submit if applicable) once, thus return now
                    return methodEntryInterpretedCase(iMethod, rMethod);
                }
                case RistrettoConstants.COMPILE_STATE_INITIALIZING: {
                    /*
                     * TODO GR-71948 - investigate an early return here
                     * 
                     * another thread is initializing the compilation data, do a few more spins
                     * until that is done and then go on
                     */
                    PauseNode.pause();
                    break;
                }
                default:
                    throw VMError.shouldNotReachHere("Unknown state " + oldState);
            }
            oldState = rMethod.compilationState;
        } while (true);
    }

    /**
     * Attempts to compile a runtime-loaded bytecode method before its first interpreter entry when
     * Xcomp is enabled. Xcomp may force only the method's first invocation-entry compilation claim;
     * after that claim, ordinary interpreter profiling controls later compilation. Compilation is
     * skipped when runtime compilation or root compilation is disabled, the method is outside
     * {@code JITCompileOnly}, or the method has no compiler-visible bytecodes. The returned code is
     * only a success signal; the caller must re-read the current entry point in an uninterruptible
     * context before entering it.
     */
    public static SubstrateInstalledCodeImpl compileImmediatelyForXComp(InterpreterResolvedJavaMethod iMethod) {
        VMError.guarantee(RistrettoProfileSupport.isEnabled(), "Xcomp compilation requires Ristretto support");
        if (!RistrettoOptions.JITXComp.getValue()) {
            return null;
        }
        if (!RistrettoOptions.isCompilationEnabled() || !(iMethod instanceof CremaResolvedJavaMethodImpl) || !iMethod.hasBytecodes() || !isInvocationEntryCompilationAllowed(iMethod)) {
            return null;
        }

        RistrettoMethod rMethod = RistrettoMethod.getOrCreate(iMethod);
        int oldState = COMPILATION_STATE_UPDATER.get(rMethod);
        do {
            switch (oldState) {
                case RistrettoConstants.COMPILE_STATE_INIT_VAL:
                case RistrettoConstants.COMPILE_STATE_INTERPRETED:
                    if (rMethod.getCompilationAttempts() != 0) {
                        int currentState = COMPILATION_STATE_UPDATER.get(rMethod);
                        if (currentState == RistrettoConstants.COMPILE_STATE_INIT_VAL || currentState == RistrettoConstants.COMPILE_STATE_INTERPRETED) {
                            return null;
                        }
                        oldState = currentState;
                        continue;
                    }
                    if (rMethod.claimXCompCompilation()) {
                        submitOrWaitForCompilationRequest(rMethod, iMethod, true);
                        return rMethod.installedCode;
                    }
                    break;
                case RistrettoConstants.COMPILE_STATE_COMPILED:
                    return rMethod.installedCode;
                case RistrettoConstants.COMPILE_STATE_SUBMITTED:
                    waitForSubmittedCompilation(rMethod);
                    return rMethod.installedCode;
                case RistrettoConstants.COMPILE_STATE_PERMANENT_BAILOUT:
                case RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS_REACHED:
                    return null;
                case RistrettoConstants.COMPILE_STATE_INITIALIZING:
                    PauseNode.pause();
                    break;
                default:
                    throw VMError.shouldNotReachHere("Unknown state " + oldState);
            }
            oldState = COMPILATION_STATE_UPDATER.get(rMethod);
        } while (true);
    }

    @AlwaysInline("Inline the counter update, not the compilation submission path")
    private static MethodProfile methodEntryInterpretedCase(InterpreterResolvedJavaMethod iMethod, RistrettoMethod rMethod) {
        if (RistrettoOptions.JITXComp.getValue() && rMethod.getCompilationAttempts() == 0) {
            trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Skipping invocation counting in Xcomp mode for %s%n", iMethod);
        } else {
            long count = rMethod.incrementInvocationCount();
            if (RistrettoOptions.JITTraceProfilingIncrements.getValue()) {
                traceInvocationCount(iMethod, rMethod, count);
            }
            if (count > RistrettoOptions.JITCompilerInvocationThreshold.getValue()) {
                methodEntryThresholdReached(iMethod, rMethod);
            }
        }
        return rMethod.getOrCreateProfileIfNeeded();
    }

    @NeverInline("Keep invocation tracing out of the counter update")
    private static void traceInvocationCount(InterpreterResolvedJavaMethod iMethod, RistrettoMethod rMethod, long count) {
        Log.log().string(String.format("[Ristretto Compile Queue]Entering state %s for %s, counter=%s%n",
                        RistrettoCompileStateMachine.toString(COMPILATION_STATE_UPDATER.get(rMethod)), iMethod, count));
    }

    @NeverInline("Keep compilation claiming and submission out of the counter update")
    private static void methodEntryThresholdReached(InterpreterResolvedJavaMethod iMethod, RistrettoMethod rMethod) {
        trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Entering state %s for %s, profile overflown, trying to submit compile%n",
                        RistrettoCompileStateMachine.toString(RistrettoConstants.COMPILE_STATE_INTERPRETED), iMethod);
        if (!isInvocationEntryCompilationAllowed(iMethod)) {
            return;
        }
        /*
         * A failed claim only proves that this caller did not get ownership of the current
         * INTERPRETED -> SUBMITTED transition. The follow-up load may observe SUBMITTED, a
         * later COMPILED state, or a terminal state. An eventual invalidation can move the
         * method back to INTERPRETED in a later compile epoch, but this caller must not spin
         * waiting for that separate future cycle here.
         */
        if (!rMethod.claimInvocationEntryCompilation()) {
            int observedState = COMPILATION_STATE_UPDATER.get(rMethod);
            assert observedState == RistrettoConstants.COMPILE_STATE_SUBMITTED || observedState == RistrettoConstants.COMPILE_STATE_COMPILED ||
                            observedState == RistrettoConstants.COMPILE_STATE_INTERPRETED ||
                            observedState == RistrettoConstants.COMPILE_STATE_PERMANENT_BAILOUT ||
                            observedState == RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS_REACHED : String.format(
                                            "Unexpected compile state after duplicate submission race for %s: %s", iMethod,
                                            RistrettoCompileStateMachine.toString(observedState));
            trace(RistrettoOptions.JITTraceCompilationQueuing,
                            "[Ristretto Compile Queue]Another thread already advanced %s to %s, skipping duplicate submission%n",
                            iMethod, RistrettoCompileStateMachine.toString(observedState));
            return;
        }
        submitOrWaitForCompilationRequest(rMethod, iMethod, false);
    }

    /**
     * Returns whether runtime options permit an invocation-entry compilation for {@code iMethod}.
     * This applies the root-compilation disable flag and {@code JITCompileOnly}; callers separately
     * check that compilation is enabled and compiler-visible bytecodes exist.
     */
    private static boolean isInvocationEntryCompilationAllowed(InterpreterResolvedJavaMethod iMethod) {
        if (RistrettoOptions.JITDisableRootCompiles.getValue()) {
            trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Skipping invocation compilation for %s because root compiles are disabled%n", iMethod);
            return false;
        }
        if (!RistrettoOptions.matchesJITCompileOnly(iMethod)) {
            trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Skipping invocation compilation for %s because it does not match JITCompileOnly%n", iMethod);
            return false;
        }
        return true;
    }

    /**
     * Publishes and submits the invocation-entry request for a method already claimed as
     * {@code COMPILE_STATE_SUBMITTED}. Publishing the request first lets racing Xcomp callers wait
     * for this exact compilation. Mixed mode returns after queueing, while Xbatch and Xcomp wait
     * until the manager reports success, failure, rejection, or shutdown cancellation.
     */
    private static void submitOrWaitForCompilationRequest(RistrettoMethod rMethod, InterpreterResolvedJavaMethod iMethod, boolean xComp) {
        RistrettoCompilationRequest request = null;
        boolean requestPublished = false;
        RistrettoCompilationManager manager;
        try {
            if (xComp) {
                trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Xcomp compiling %s before interpreted entry%n", iMethod);
            } else {
                trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Entering state %s for %s%n",
                                RistrettoCompileStateMachine.toString(COMPILATION_STATE_UPDATER.get(rMethod)), iMethod);
            }
            TestingBackdoor.runBeforeCompilationRequestAllocation();
            request = new RistrettoCompilationRequest(rMethod, RistrettoCompilationRequest.DEFAULT_TOP_TIER_COMPILATION_PRIORITY);
            rMethod.setInvocationCompilationRequest(request);
            requestPublished = true;
            TestingBackdoor.runAfterCompilationRequestPublication();
            manager = RistrettoCompilationManager.get();
        } catch (RuntimeException | Error failure) {
            if (requestPublished) {
                request.cancelBeforeExecution();
            } else {
                rMethod.onCompilationFailure();
            }
            throw failure;
        }
        if (manager == null) {
            request.cancelBeforeExecution();
        } else {
            manager.submitCompilationRequestForCurrentMode(request);
        }
    }

    /**
     * Waits for the request that owns the method's current submitted epoch. A request may still be
     * {@code null} immediately after another thread wins the state transition, so this method spins
     * only through that publication window and otherwise blocks on the published request.
     */
    private static void waitForSubmittedCompilation(RistrettoMethod rMethod) {
        while (true) {
            RistrettoCompilationRequest request = rMethod.getInvocationCompilationRequest();
            if (request != null) {
                request.awaitCompletion();
                return;
            }
            if (COMPILATION_STATE_UPDATER.get(rMethod) != RistrettoConstants.COMPILE_STATE_SUBMITTED) {
                return;
            } else {
                TestingBackdoor.runWhileWaitingForInvocationRequest();
                PauseNode.pause();
            }
        }
    }

    public static final class TestingBackdoor {
        private static final AtomicReference<Runnable> beforeCompilationRequestAllocation = new AtomicReference<>();
        private static final AtomicReference<Runnable> afterCompilationRequestPublication = new AtomicReference<>();
        private static final AtomicReference<Runnable> whileWaitingForInvocationRequest = new AtomicReference<>();

        private TestingBackdoor() {
        }

        public static void installBeforeCompilationRequestAllocationHook(Runnable hook) {
            installHook(beforeCompilationRequestAllocation, hook);
        }

        public static void installAfterCompilationRequestPublicationHook(Runnable hook) {
            installHook(afterCompilationRequestPublication, hook);
        }

        public static void installWhileWaitingForInvocationRequestHook(Runnable hook) {
            installHook(whileWaitingForInvocationRequest, hook);
        }

        public static void clearCompilationRequestPreparationHooks() {
            beforeCompilationRequestAllocation.set(null);
            afterCompilationRequestPublication.set(null);
            whileWaitingForInvocationRequest.set(null);
        }

        private static void installHook(AtomicReference<Runnable> reference, Runnable hook) {
            if (!reference.compareAndSet(null, hook)) {
                throw new IllegalStateException("A compilation-request preparation hook is already installed.");
            }
        }

        private static void runBeforeCompilationRequestAllocation() {
            runHook(beforeCompilationRequestAllocation);
        }

        private static void runAfterCompilationRequestPublication() {
            runHook(afterCompilationRequestPublication);
        }

        private static void runWhileWaitingForInvocationRequest() {
            runHook(whileWaitingForInvocationRequest);
        }

        private static void runHook(AtomicReference<Runnable> reference) {
            Runnable hook = reference.get();
            if (hook != null) {
                hook.run();
            }
        }
    }

    private static void profileSkipCase(InterpreterResolvedJavaMethod iMethod, RistrettoMethod rMethod) {
        // in the meantime compilation happened already, we are done
        trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Entering state %s for %s, skipping any profiling or compilation%n",
                        RistrettoCompileStateMachine.toString(COMPILATION_STATE_UPDATER.get(rMethod)), iMethod);
    }

    private static void methodEntryInitCase(InterpreterResolvedJavaMethod iMethod, RistrettoMethod rMethod) {
        trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Entering state %s for %s%n",
                        RistrettoCompileStateMachine.toString(COMPILATION_STATE_UPDATER.get(rMethod)), iMethod);

        if (COMPILATION_STATE_UPDATER.compareAndSet(rMethod, RistrettoConstants.COMPILE_STATE_INIT_VAL, RistrettoConstants.COMPILE_STATE_INITIALIZING)) {
            trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Entering state %s for %s%n",
                            RistrettoCompileStateMachine.toString(COMPILATION_STATE_UPDATER.get(rMethod)), iMethod);
            if (!COMPILATION_STATE_UPDATER.compareAndSet(rMethod, RistrettoConstants.COMPILE_STATE_INITIALIZING, RistrettoConstants.COMPILE_STATE_INTERPRETED)) {
                throw VMError.shouldNotReachHere("We set transition to COMPILE_STATE_INITIALIZING, we must be allowed to set it to COMPILE_STATE_NEVER_COMPILED");
            }
            // continue to the NEVER_COMPILED state
            trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Compile Queue]Finished setting state %s for %s%n",
                            RistrettoCompileStateMachine.toString(COMPILATION_STATE_UPDATER.get(rMethod)), iMethod);
        }
    }

}
