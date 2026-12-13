/*
 * Copyright (c) 2022, 2022, Oracle and/or its affiliates. All rights reserved.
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

package com.oracle.svm.core.posix;

import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.function.CEntryPointLiteral;
import org.graalvm.nativeimage.c.function.CodePointer;
import org.graalvm.word.Pointer;

import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.core.RegisterDumper;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.guest.staging.c.function.CEntryPointOptions;
import com.oracle.svm.guest.staging.core.headers.LibC;
import com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess;
import com.oracle.svm.guest.staging.core.posix.headers.Signal;
import com.oracle.svm.core.sampler.SubstrateSigprofHandler;
import com.oracle.svm.shared.Uninterruptible;

/**
 * <p>
 * This class serves as the core for POSIX-based SIGPROF signal handlers.
 * </p>
 *
 * <p>
 * POSIX supports two types of timers: the global timer and per-thread timer. Both timers can
 * interrupt threads that are blocked. This may result in situations where the VM operation changes
 * unexpectedly while a thread executes signal handler code:
 * <ul>
 * <li>Thread A requests a safepoint.
 * <li>Thread B is blocked because of the safepoint but the VM did not start executing the VM
 * operation yet (i.e., there is no VM operation in progress).
 * <li>Thread B receives a SIGPROF signal and starts executing the signal handler.
 * <li>The VM reaches a safepoint and thread A starts executing the VM operation.
 * <li>Thread B continues executing the signal handler while the VM operation is now suddenly in
 * progress.
 * </ul>
 * </p>
 */
public abstract class PosixSubstrateSigprofHandler extends SubstrateSigprofHandler {
    private static final CEntryPointLiteral<Signal.AdvancedSignalDispatcher> advancedSignalDispatcher = CEntryPointLiteral.create(PosixSubstrateSigprofHandler.class,
                    "dispatch", int.class, Signal.siginfo_t.class, Signal.ucontext_t.class);

    @Override
    protected void installSignalHandler() {
        PosixSignalHandlerSupport.installNativeSignalHandler(Signal.SignalEnum.SIGPROF, advancedSignalDispatcher.getFunctionPointer(), Signal.SA_RESTART(),
                        SubstrateOptions.isSignalHandlingAllowed());
    }

    @SuppressWarnings("unused")
    @CEntryPoint(include = CEntryPoint.NotIncludedAutomatically.class, publishAs = CEntryPoint.Publish.NotPublished)
    @CEntryPointOptions(prologue = CEntryPointOptions.NoPrologue.class, epilogue = CEntryPointOptions.NoEpilogue.class)
    @RestrictHeapAccess(access = RestrictHeapAccess.Access.NO_ALLOCATION, reason = "Must not allocate in sigprof signal handler.")
    @Uninterruptible(reason = "Signal handler may only execute uninterruptible code.")
    private static void dispatch(@SuppressWarnings("unused") int signalNumber, @SuppressWarnings("unused") Signal.siginfo_t sigInfo, Signal.ucontext_t uContext) {
        /* We need to keep the code in this method to a minimum to avoid races. */
        int savedErrno = LibC.errno();
        try {
            if (tryEnterIsolate()) {
                dispatch0(uContext);
            }
        } finally {
            LibC.setErrno(savedErrno);
        }
    }

    @Uninterruptible(reason = "The method executes during signal handling.", callerMustBe = true)
    @NeverInline("Base registers are set in caller, prevent reads from floating before that.")
    private static void dispatch0(Signal.ucontext_t uContext) {
        CodePointer ip = (CodePointer) RegisterDumper.singleton().getIP(uContext);
        Pointer sp = (Pointer) RegisterDumper.singleton().getSP(uContext);
        tryUninterruptibleStackWalk(ip, sp, true);
    }
}
