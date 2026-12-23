/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.interpreter.ristretto;

import org.graalvm.word.impl.Word;
import org.graalvm.word.UnsignedWord;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.interpreter.ristretto.compile.RistrettoDeoptimizationSupport;
import com.oracle.svm.interpreter.ristretto.compile.RistrettoInstalledCode;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.guest.staging.core.stack.StackOverflowCheck;
import com.oracle.svm.core.graal.snippets.StackOverflowCheckImpl;

import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalFactory;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalObject;
import com.oracle.svm.guest.staging.jdk.InternalVMMethod;
import com.oracle.svm.interpreter.Interpreter.OSRResult;
import com.oracle.svm.interpreter.InterpreterFrame;
import com.oracle.svm.interpreter.InterpreterStubSection;
import com.oracle.svm.interpreter.SemanticJavaException;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.profile.MethodProfile;
import com.oracle.svm.interpreter.ristretto.meta.RistrettoMethod;
import com.oracle.svm.interpreter.ristretto.profile.RistrettoCompilationManager;
import com.oracle.svm.interpreter.ristretto.profile.RistrettoCompilationRequest;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.util.VMError;

/**
 * Runtime support for Ristretto on-stack replacement.
 *
 * The interpreter copies the active frame reference into {@link #CURRENT_OSR_FRAME} immediately before
 * entering an OSR-compiled body. The OSR graph reads live locals from this frame at its entry BCI and
 * then continues as ordinary runtime-compiled Ristretto code.
 *
 * For example, for a method whose loop header is bytecode index {@code 12}:
 *
 * <pre>
 * int sum = seed;          // local 2
 * for (int i = start;      // local 1
 *      i < limit;
 *      i++) {              // backedge reaches BCI 12
 *     sum += i;
 * }
 * return sum;
 * </pre>
 *
 * OSR is attempted just before the interpreter jumps back to BCI 12. At that point the interpreter
 * records the current {@link InterpreterFrame} in {@link #CURRENT_OSR_FRAME}; the OSR graph starts at BCI
 * 12, reads interpreter locals 1 and 2 to materialize {@code i} and {@code sum}, and then executes
 * the rest of the loop in compiled code. Monitor entries remain on that frame, so
 * compiled code can reload the active lock objects while unwinding synchronized regions that were
 * entered by the interpreter.
 */
@InternalVMMethod
public final class RistrettoOSRSupport {
    static final FastThreadLocalObject<InterpreterFrame> CURRENT_OSR_FRAME = FastThreadLocalFactory.createObject(InterpreterFrame.class,
                    "RistrettoOSRSupport.CURRENT_OSR_FRAME");

    /**
     * Checks whether the current backward branch should enter OSR-compiled Ristretto code.
     *
     * <pre>
     * increment and check the OSR backedge counter for targetBCI
     * if an OSR attempt is due:
     *     if the operand stack is not empty:
     *         stay in the interpreter
     *     if count exceeds the current threshold:
     *         submit one OSR compile for targetBCI if necessary
     *     poll installed code
     *     if installed code exists:
     *         leave the interpreter through the compiled entry point
     * </pre>
     *
     * The per-target state is precomputed from the method bytecodes in {@link RistrettoMethod}, so the
     * hot interpreter path does not allocate or hash while executing a loop backedge.
     * This method returns normally when execution should remain interpreted. If it enters compiled
     * code, it transfers the result or exception to the interpreter entry boundary through an internal
     * control-flow marker and does not return to bytecode dispatch.
     *
     * The caller must establish that OSR is enabled for this activation and supply its non-null
     * method profile. The operand-stack check stays in the slow path to keep its frame access and
     * comparison out of the inlined backedge fast path. An attempt with a nonempty stack returns
     * without submitting compilation or entering OSR code.
     */
    @AlwaysInline("Keep the reduced OSR backedge fast path in bytecode-handler stubs")
    public static void tryOSR(MethodProfile methodProfile, InterpreterFrame frame, int targetBCI, int top, boolean knownTarget) {
        int osrThreshold = RistrettoOptions.getJITCompilerOSRBackedgeThreshold();
        boolean shouldProcess = knownTarget
                        ? methodProfile.profileOSRBackedgeAtKnownBCI(targetBCI, osrThreshold)
                        : methodProfile.profileOSRBackedgeAndShouldProcess(targetBCI, osrThreshold);
        if (!shouldProcess) {
            return;
        }
        tryOSRSlowPath(frame, targetBCI, top);
    }

    @NeverInline("Keep Ristretto OSR machinery out of bytecode-handler stubs")
    private static void tryOSRSlowPath(InterpreterFrame frame, int targetBCI, int top) {
        if (top != frame.getOperandStackStart()) {
            /*
             * Reject OSR when the backedge has live operand-stack values. Ristretto's OSR entry
             * reconstructs locals and monitors from the interpreter frame, but it does not reconstruct
             * operand-stack values. This matches HotSpot OSR semantics: C1 and C2 only enter OSR when
             * the operand stack is empty and otherwise bail out of OSR compilation.
             */
            return;
        }
        if (!frame.isEligibleForOSR()) {
            // Reject sparse/unbalanced lock storage before compilation or installed-code polling.
            // The interpreter retains execution and monitor-cleanup ownership for this activation.
            return;
        }
        // Recover the method here so backedge handlers need not keep it live across counting.
        InterpreterResolvedJavaMethod method = frame.getMethod();
        RistrettoMethod rMethod = RistrettoMethod.getOrCreate(method);
        if (rMethod.getOrCreateProfile().getOSRBackedgeCount(targetBCI) > RistrettoOptions.getJITCompilerOSRBackedgeThreshold() && RistrettoOptions.matchesJITCompileOnly(method)) {
            int requestId = rMethod.claimOSRCompilationRequest(targetBCI);
            if (requestId != RistrettoMethod.NO_OSR_COMPILATION_REQUEST) {
                RistrettoCompilationManager manager = RistrettoCompilationManager.get();
                if (manager == null) {
                    rMethod.onOSRCompilationFailure(targetBCI, requestId);
                } else {
                    manager.submitCompilationRequestForCurrentMode(new RistrettoCompilationRequest(rMethod, RistrettoCompilationRequest.DEFAULT_OSR_COMPILATION_PRIORITY,
                                    targetBCI, requestId));
                }
            }
        }

        // Hold the installed artifact, not a raw pointer across interruptible preparation.
        if (!(rMethod.getOSRInstalledCode(targetBCI) instanceof RistrettoInstalledCode code)) {
            return;
        }
        OSRResult result = enterOSR(method, frame, code);
        if (result != null) {
            throw result.asControlTransferException();
        }
    }

    public static final class TestingBackdoor {
        public static InterpreterFrame getPublishedFrame() {
            return CURRENT_OSR_FRAME.get();
        }

        /** Runs the actual transfer admission with no normal headroom, restoring the boundary before returning. */
        @NeverInline("Set the temporary boundary after allocating the test helper frame")
        @Uninterruptible(reason = "Keep the temporary boundary confined to the uninterruptible transfer check.")
        public static Object transferWithNoStackHeadroom(InterpreterResolvedJavaMethod method, InterpreterFrame frame, RistrettoInstalledCode code) {
            UnsignedWord boundary = StackOverflowCheckImpl.stackBoundaryTL.get();
            StackOverflowCheckImpl.stackBoundaryTL.set(KnownIntrinsics.readStackPointer());
            try {
                return transferOSR(method, frame, code);
            } finally {
                StackOverflowCheckImpl.stackBoundaryTL.set(boundary);
            }
        }

        /** Checks whether enough stack space remains for OSR at the supplied stack pointer. */
        public static boolean hasOSREntryStackHeadroom(UnsignedWord sp, InterpreterResolvedJavaMethod method, RistrettoInstalledCode code) {
            return RistrettoOSRSupport.hasEnoughStackSpaceForOSR(sp, method, code);
        }
    }

    private static OSRResult enterOSR(InterpreterResolvedJavaMethod method, InterpreterFrame frame, RistrettoInstalledCode code) {
        InterpreterFrame previousOSRFrame = CURRENT_OSR_FRAME.get();
        VMError.guarantee(previousOSRFrame != frame, "A transferred interpreter activation must not enter OSR again");
        try {
            Object result = transferOSR(method, frame, code);
            // A declined transfer leaves TLS unchanged; a compiled null result still owns frame.
            return CURRENT_OSR_FRAME.get() == frame ? OSRResult.forValue(result) : null;
        } catch (SemanticJavaException e) {
            throw VMError.shouldNotReachHere("Compiled OSR must not return an interpreter exception wrapper", e);
        } catch (Throwable e) {
            if (CURRENT_OSR_FRAME.get() != frame) {
                throw e;
            }
            return OSRResult.forException(e);
        } finally {
            CURRENT_OSR_FRAME.set(previousOSRFrame);
        }
    }

    /**
     * Check that enough stack space remains to enter this installed OSR code. The required space
     * covers the compiled frame, the interpreter leave frames, and the outgoing ABI area. The
     * check reserves the yellow zone even if it is already available. Deoptimization uses the
     * ordinary interpreter recovery path, which makes the yellow zone available during recovery.
     * If there is too little space, execution continues in the interpreter.
     */
    @NeverInline("Read the stack pointer for the OSR stack check after allocating this frame")
    @Uninterruptible(reason = "Keep the OSR entry checks and transfer atomic with respect to safepoints.")
    private static Object transferOSR(InterpreterResolvedJavaMethod method, InterpreterFrame frame, RistrettoInstalledCode code) {
        if (!RistrettoOptions.useDeoptimization() || !frame.hasOSRLockCount(code.getOSRMonitorCount())) {
            return null;
        }
        long entry = code.getEntryPoint();
        if (entry == 0) {
            return null;
        }
        if (!hasEnoughStackSpaceForOSR(KnownIntrinsics.readStackPointer(), method, code)) {
            return null;
        }
        CURRENT_OSR_FRAME.set(frame);
        frame.markTransferredToOSR();
        return InterpreterStubSection.leaveInterpreterOSR(Word.pointer(entry), method);
    }

    @AlwaysInline("Check the remaining stack space without adding a frame")
    @Uninterruptible(reason = Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static boolean hasEnoughStackSpaceForOSR(UnsignedWord sp, InterpreterResolvedJavaMethod method, RistrettoInstalledCode code) {
        long transferSize = (long) RistrettoDeoptimizationSupport.osrTransferFrameSize() + InterpreterStubSection.getStackSize(method.getPreparedSignature());
        UnsignedWord boundary = StackOverflowCheckImpl.stackBoundaryTL.get();
        if (StackOverflowCheck.singleton().isYellowZoneAvailable()) {
            boundary = boundary.add(StackOverflowCheck.Options.StackYellowZoneSize.getValue());
        }
        return hasOSRStackHeadroom(sp, boundary, transferSize, code.getOSRStackRequirement());
    }

    /** Checks whether the stack space above the boundary covers the transfer and installed code. */
    @AlwaysInline("Avoid an extra frame while checking the remaining stack space")
    @Uninterruptible(reason = Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean hasOSRStackHeadroom(UnsignedWord sp, UnsignedWord boundary, long transferSize, long installedRequirement) {
        long required = transferSize + installedRequirement;
        // The sum of two nonnegative signed longs can only overflow to a negative value.
        return transferSize >= 0 && installedRequirement >= 0 && required >= 0 &&
                        sp.aboveThan(boundary) && sp.subtract(boundary).aboveThan(Word.unsigned(required));
    }
}
