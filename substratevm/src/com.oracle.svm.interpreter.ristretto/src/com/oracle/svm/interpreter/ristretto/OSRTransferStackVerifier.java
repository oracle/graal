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

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Function;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.core.snippets.ImplicitExceptions;
import com.oracle.svm.interpreter.InterpreterStubSection;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.code.CompilationResult;
import jdk.vm.ci.code.site.Call;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/** Hosted check of the fixed frames on the emitted OSR transfer call paths. */
@Platforms(Platform.HOSTED_ONLY.class)
public final class OSRTransferStackVerifier {
    private OSRTransferStackVerifier() {
    }

    public static void verify(ResolvedJavaMethod transfer, ResolvedJavaMethod leaveStub, int budget, Function<ResolvedJavaMethod, CompilationResult> compilations) {
        CompilationResult transferResult = compilations.apply(transfer);
        VMError.guarantee(transferResult != null, "Missing compilation for the OSR transfer: %s", transfer);
        Set<ResolvedJavaMethod> path = new LinkedHashSet<>();
        /*
         * The stack pointer is read inside transferOSR. Its frame is already allocated, but
         * conservatively check its calls even before the stack check.
         */
        VMError.guarantee(verifyCalls(transfer, transferResult, leaveStub, budget, compilations, path), "OSR transfer has no compiled call path to the leave stub");
    }

    private static boolean verifyCalls(ResolvedJavaMethod method, CompilationResult result, ResolvedJavaMethod leaveStub, int remaining,
                    Function<ResolvedJavaMethod, CompilationResult> compilations, Set<ResolvedJavaMethod> path) {
        VMError.guarantee(path.add(method), "Recursive call in the OSR transfer path: %s -> %s", path, method);
        boolean reachesLeaveStub = method.equals(leaveStub);
        /*
         * The backends emit the leave stub's dynamic OSR call directly in the assembler. The
         * installed OSR frame and outgoing ABI area have separate runtime stack accounting.
         */
        for (var infopoint : result.getInfopoints()) {
            if (!(infopoint instanceof Call call)) {
                continue;
            }
            VMError.guarantee(call.direct && call.target instanceof ResolvedJavaMethod, "Unresolved call in the OSR transfer path: %s -> %s at pc %s", path, call.target, call.pcOffset);
            var callee = (ResolvedJavaMethod) call.target;
            if (hasSeparateStackHandling(callee)) {
                continue;
            }
            CompilationResult calleeResult = compilations.apply(callee);
            VMError.guarantee(calleeResult != null, "Missing compilation for the OSR transfer path: %s -> %s", path, callee);
            int calleeRemaining = remaining - calleeResult.getTotalFrameSize();
            VMError.guarantee(calleeRemaining >= 0, "OSR transfer exceeds its fixed stack budget by %s bytes: %s -> %s", -calleeRemaining, path, callee);
            reachesLeaveStub |= verifyCalls(callee, calleeResult, leaveStub, calleeRemaining, compilations, path);
        }
        path.remove(method);
        return reachesLeaveStub;
    }

    private static boolean hasSeparateStackHandling(ResolvedJavaMethod callee) {
        String holder = callee.getDeclaringClass().toJavaName();
        String name = callee.getName();
        // Nonreturning compiler exception paths do not continue the transfer.
        if (holder.equals(ImplicitExceptions.class.getName())) {
            return name.startsWith("throwCached") || name.startsWith("throwNew");
        }
        if (holder.equals(VMError.class.getName())) {
            return name.equals("shouldNotReachHere") || name.equals("shouldNotReachHereAtRuntime");
        }
        // Result decoding runs after the leave stub has returned, with normal stack checks.
        return holder.equals(InterpreterStubSection.class.getName()) && name.equals("decodeReturnValueInterruptibly0");
    }
}
