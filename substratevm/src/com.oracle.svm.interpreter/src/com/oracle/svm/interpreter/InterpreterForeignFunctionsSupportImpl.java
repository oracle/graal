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
package com.oracle.svm.interpreter;

import org.graalvm.nativeimage.c.function.CFunctionPointer;

import com.oracle.svm.core.interpreter.InterpreterForeignFunctionsSupport;
import com.oracle.svm.guest.staging.core.heap.UnknownPrimitiveField;
import com.oracle.svm.guest.staging.jdk.InternalVMMethod;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;

@SingletonTraits(access = BuiltinTraits.AllAccess.class, layeredCallbacks = BuiltinTraits.NoLayeredCallbacks.class, other = BuiltinTraits.DisallowLayered.class)
@InternalVMMethod
public final class InterpreterForeignFunctionsSupportImpl implements InterpreterForeignFunctionsSupport {
    @UnknownPrimitiveField(availability = com.oracle.svm.shared.BuildPhaseProvider.ReadyForCompilation.class) //
    private CFunctionPointer upcallStubPointer;

    @Override
    public Object linkToNative(ForeignDowncallPlan plan, Object[] arguments, int captureMask) {
        return InterpreterStubSection.leaveInterpreterForForeignDowncall(plan, arguments, captureMask);
    }

    @Override
    public CFunctionPointer getUpcallStubPointer() {
        return upcallStubPointer;
    }

    @Override
    public void setUpcallStubPointer(CFunctionPointer pointer) {
        upcallStubPointer = pointer;
    }
}
