/*
 * Copyright (c) 2013, 2019, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.code;

import jdk.graal.compiler.lir.gen.LIRGeneratorTool;
import jdk.vm.ci.code.CallingConvention;
import jdk.vm.ci.meta.AllocatableValue;
import jdk.vm.ci.meta.Value;

public interface SubstrateLIRGenerator extends LIRGeneratorTool {

    @Override
    default AllocatableValue getAdditionalReturnLocation(CallingConvention callingConvention, int index) {
        return ((SubstrateCallingConvention) callingConvention).getAdditionalReturnLocation(index);
    }

    void emitFarReturn(AllocatableValue result, Value sp, Value ip, boolean fromMethodWithCalleeSavedRegisters);

    void emitRawCopy(boolean disjoint, int elementByteSize, Value source, Value target, Value length, Enum<?> runtimeCheckedCPUFeature);

    void emitDeadEnd();

    void emitVerificationMarker(Object marker);

    void emitInstructionSynchronizationBarrier();

    void emitExitMethodAddressResolution(Value ip);
}
