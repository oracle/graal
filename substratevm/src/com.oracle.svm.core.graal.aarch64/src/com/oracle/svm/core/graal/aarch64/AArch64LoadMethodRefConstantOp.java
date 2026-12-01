/*
 * Copyright (c) 2022, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.aarch64;

import static jdk.graal.compiler.lir.LIRInstruction.OperandFlag.HINT;
import static jdk.graal.compiler.lir.LIRInstruction.OperandFlag.REG;
import static jdk.vm.ci.code.ValueUtil.asRegister;

import com.oracle.svm.core.ReservedRegisters;
import com.oracle.svm.core.graal.code.MethodRefPLTStubReference;
import com.oracle.svm.core.meta.SubstrateMethodOffsetConstant;
import com.oracle.svm.core.meta.SubstrateMethodRefConstant;

import jdk.graal.compiler.asm.aarch64.AArch64MacroAssembler;
import jdk.graal.compiler.lir.LIRInstructionClass;
import jdk.graal.compiler.lir.StandardOp;
import jdk.graal.compiler.lir.aarch64.AArch64LIRInstruction;
import jdk.graal.compiler.lir.asm.CompilationResultBuilder;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.meta.AllocatableValue;

public final class AArch64LoadMethodRefConstantOp extends AArch64LIRInstruction implements StandardOp.LoadConstantOp {
    public static final LIRInstructionClass<AArch64LoadMethodRefConstantOp> TYPE = LIRInstructionClass.create(AArch64LoadMethodRefConstantOp.class);
    private final SubstrateMethodRefConstant constant;
    private final boolean loadPLTStub;
    private final boolean asCodeBaseOffset;
    @Def({REG, HINT}) private AllocatableValue result;

    AArch64LoadMethodRefConstantOp(AllocatableValue result, SubstrateMethodRefConstant constant, boolean loadPLTStub) {
        super(TYPE);
        this.constant = constant;
        this.result = result;
        this.loadPLTStub = loadPLTStub;
        this.asCodeBaseOffset = constant instanceof SubstrateMethodOffsetConstant;
    }

    @Override
    protected void emitCode(CompilationResultBuilder crb, AArch64MacroAssembler masm) {
        Register resultReg = asRegister(result);
        if (loadPLTStub) {
            masm.movWithReferenceAnnotation(resultReg, 0, new MethodRefPLTStubReference(constant.getMethodRef()));
            if (!asCodeBaseOffset) {
                masm.add(64, resultReg, resultReg, ReservedRegisters.singleton().getCodeBaseRegister());
            }
        } else {
            crb.recordInlineDataInCode(constant.toMethodPointerConstant());
            masm.adrpAdd(resultReg);
            if (asCodeBaseOffset) {
                masm.sub(64, resultReg, resultReg, ReservedRegisters.singleton().getCodeBaseRegister());
            }
        }
    }

    @Override
    public AllocatableValue getResult() {
        return result;
    }

    @Override
    public SubstrateMethodRefConstant getConstant() {
        return constant;
    }

    @Override
    public boolean canRematerializeToStack() {
        return false;
    }
}
