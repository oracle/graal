/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.amd64;

import static jdk.graal.compiler.lir.LIRInstruction.OperandFlag.HINT;
import static jdk.graal.compiler.lir.LIRInstruction.OperandFlag.REG;
import static jdk.vm.ci.code.ValueUtil.asRegister;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import com.oracle.svm.core.ReservedRegisters;
import com.oracle.svm.core.graal.code.MethodRefPLTOffsetCodeAnnotation;
import com.oracle.svm.core.meta.SubstrateMethodOffsetConstant;
import com.oracle.svm.core.meta.SubstrateMethodRefConstant;
import com.oracle.svm.guest.staging.meta.MethodRef;

import jdk.graal.compiler.asm.amd64.AMD64Address;
import jdk.graal.compiler.asm.amd64.AMD64MacroAssembler;
import jdk.graal.compiler.core.common.Stride;
import jdk.graal.compiler.lir.LIRInstructionClass;
import jdk.graal.compiler.lir.StandardOp;
import jdk.graal.compiler.lir.amd64.AMD64LIRInstruction;
import jdk.graal.compiler.lir.asm.CompilationResultBuilder;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.meta.AllocatableValue;

public final class AMD64LoadMethodRefConstantOp extends AMD64LIRInstruction implements StandardOp.LoadConstantOp {
    public static final LIRInstructionClass<AMD64LoadMethodRefConstantOp> TYPE = LIRInstructionClass.create(AMD64LoadMethodRefConstantOp.class);
    private final SubstrateMethodRefConstant constant;
    private final boolean loadPLTStub;
    private final boolean asCodeBaseOffset;
    @Def({REG, HINT}) private AllocatableValue result;

    AMD64LoadMethodRefConstantOp(AllocatableValue result, SubstrateMethodRefConstant constant, boolean loadPLTStub) {
        super(TYPE);
        this.constant = constant;
        this.result = result;
        this.loadPLTStub = loadPLTStub;
        this.asCodeBaseOffset = constant instanceof SubstrateMethodOffsetConstant;
    }

    @Override
    public void emitCode(CompilationResultBuilder crb, AMD64MacroAssembler masm) {
        Register resultReg = asRegister(result);
        if (loadPLTStub) {
            masm.movq(resultReg, 0L);
            int movqImmPos = masm.position() - Long.BYTES;
            crb.compilationResult.addAnnotation(new AMD64PLTOffsetCodeAnnotation(movqImmPos, constant.getMethodRef()));
            if (!asCodeBaseOffset) {
                masm.leaq(resultReg, new AMD64Address(ReservedRegisters.singleton().getCodeBaseRegister(), resultReg, Stride.S1));
            }
        } else {
            crb.recordInlineDataInCode(constant.toMethodPointerConstant());
            masm.leaq(resultReg, masm.getPlaceholder(masm.position()));
            if (asCodeBaseOffset) {
                masm.subq(resultReg, ReservedRegisters.singleton().getCodeBaseRegister());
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

    private static final class AMD64PLTOffsetCodeAnnotation extends MethodRefPLTOffsetCodeAnnotation {
        private AMD64PLTOffsetCodeAnnotation(int position, MethodRef methodRef) {
            super(position, methodRef);
        }

        @Override
        public void patch(int pltOffset, byte[] code) {
            ByteBuffer.wrap(code).order(ByteOrder.LITTLE_ENDIAN).putLong(getPosition(), pltOffset);
        }
    }
}
