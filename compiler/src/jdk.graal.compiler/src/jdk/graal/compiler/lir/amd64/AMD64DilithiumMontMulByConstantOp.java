/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.lir.amd64;

import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRMOp.VPBROADCASTD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRROp.EVPBROADCASTD_GPR;
import static jdk.graal.compiler.asm.amd64.AVXKind.AVXSize.YMM;
import static jdk.graal.compiler.asm.amd64.AVXKind.AVXSize.ZMM;
import static jdk.graal.compiler.lir.amd64.AMD64LIRHelper.recordExternalAddress;
import static jdk.vm.ci.amd64.AMD64.k1;
import static jdk.vm.ci.amd64.AMD64.r10;
import static jdk.vm.ci.amd64.AMD64.r11;
import static jdk.vm.ci.amd64.AMD64.rax;
import static jdk.vm.ci.amd64.AMD64.rdi;
import static jdk.vm.ci.amd64.AMD64.rsi;
import static jdk.vm.ci.amd64.AMD64.xmm0;
import static jdk.vm.ci.amd64.AMD64.xmm1;
import static jdk.vm.ci.amd64.AMD64.xmm10;
import static jdk.vm.ci.amd64.AMD64.xmm16;
import static jdk.vm.ci.amd64.AMD64.xmm17;
import static jdk.vm.ci.amd64.AMD64.xmm18;
import static jdk.vm.ci.amd64.AMD64.xmm19;
import static jdk.vm.ci.amd64.AMD64.xmm2;
import static jdk.vm.ci.amd64.AMD64.xmm20;
import static jdk.vm.ci.amd64.AMD64.xmm21;
import static jdk.vm.ci.amd64.AMD64.xmm22;
import static jdk.vm.ci.amd64.AMD64.xmm23;
import static jdk.vm.ci.amd64.AMD64.xmm3;
import static jdk.vm.ci.amd64.AMD64.xmm4;
import static jdk.vm.ci.amd64.AMD64.xmm5;
import static jdk.vm.ci.amd64.AMD64.xmm6;
import static jdk.vm.ci.amd64.AMD64.xmm7;
import static jdk.vm.ci.amd64.AMD64.xmm8;
import static jdk.vm.ci.amd64.AMD64.xmm9;
import static jdk.vm.ci.code.ValueUtil.asRegister;

import jdk.graal.compiler.asm.Label;
import jdk.graal.compiler.asm.amd64.AMD64Assembler.AMD64SIMDInstructionEncoding;
import jdk.graal.compiler.asm.amd64.AMD64Assembler.ConditionFlag;
import jdk.graal.compiler.asm.amd64.AMD64MacroAssembler;
import jdk.graal.compiler.asm.amd64.AVXKind.AVXSize;
import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.lir.LIRInstructionClass;
import jdk.graal.compiler.lir.SyncPort;
import jdk.graal.compiler.lir.asm.CompilationResultBuilder;
import jdk.vm.ci.amd64.AMD64Kind;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.meta.AllocatableValue;
import jdk.vm.ci.meta.Value;

// @formatter:off
@SyncPort(from = "https://github.com/openjdk/jdk25u/blob/55f0d6f178721c93091e40244c2514c029f535f6/src/hotspot/cpu/x86/stubGenerator_x86_64_dilithium.cpp#L978-L1063",
          sha1 = "14629f76cd58805d8a0812de2c9db385d5c1dd77")
// @formatter:on
public final class AMD64DilithiumMontMulByConstantOp extends AMD64LIRInstruction {

    public static final LIRInstructionClass<AMD64DilithiumMontMulByConstantOp> TYPE = LIRInstructionClass.create(AMD64DilithiumMontMulByConstantOp.class);

    @Use({OperandFlag.REG}) private Value coeffsValue;
    @Use({OperandFlag.REG}) private Value constantValue;

    @Def({OperandFlag.REG}) private Value resultValue;

    private final boolean useAVX512;
    @Temp({OperandFlag.REG}) private Value[] temps;

    public AMD64DilithiumMontMulByConstantOp(AllocatableValue resultValue, AllocatableValue coeffsValue, AllocatableValue constantValue, boolean useAVX512) {
        super(TYPE);
        this.useAVX512 = useAVX512;

        GraalError.guarantee(asRegister(resultValue).equals(rax), "expect resultValue at rax, but was %s", resultValue);
        GraalError.guarantee(asRegister(coeffsValue).equals(rdi), "expect coeffsValue at rdi, but was %s", coeffsValue);
        GraalError.guarantee(asRegister(constantValue).equals(rsi), "expect constantValue at rsi, but was %s", constantValue);

        this.resultValue = resultValue;
        this.coeffsValue = coeffsValue;
        this.constantValue = constantValue;

        this.temps = useAVX512 ? new Value[]{
                        rdi.asValue(),
                        r11.asValue(),
                        r10.asValue(),
                        k1.asValue(),
                        xmm0.asValue(),
                        xmm1.asValue(),
                        xmm2.asValue(),
                        xmm3.asValue(),
                        xmm4.asValue(),
                        xmm5.asValue(),
                        xmm6.asValue(),
                        xmm7.asValue(),
                        xmm8.asValue(),
                        xmm9.asValue(),
                        xmm10.asValue(),
                        xmm16.asValue(),
                        xmm17.asValue(),
                        xmm18.asValue(),
                        xmm19.asValue(),
                        xmm20.asValue(),
                        xmm21.asValue(),
                        xmm22.asValue(),
                        xmm23.asValue(),
        }
                        : new Value[]{
                                        rdi.asValue(),
                                        r11.asValue(),
                                        xmm0.asValue(),
                                        xmm1.asValue(),
                                        xmm2.asValue(),
                                        xmm3.asValue(),
                                        xmm4.asValue(),
                                        xmm5.asValue(),
                                        xmm6.asValue(),
                                        xmm7.asValue(),
                                        xmm8.asValue(),
                                        xmm9.asValue(),
                                        xmm10.asValue(),
                        };
    }

    @Override
    public void emitCode(CompilationResultBuilder crb, AMD64MacroAssembler masm) {
        GraalError.guarantee(coeffsValue.getPlatformKind().equals(AMD64Kind.QWORD), "Invalid coeffsValue kind: %s", coeffsValue);
        GraalError.guarantee(constantValue.getPlatformKind().equals(AMD64Kind.DWORD), "Invalid constantValue kind: %s", constantValue);

        Register coeffs = asRegister(coeffsValue);
        Register rConstant = asRegister(constantValue);
        AVXSize size = useAVX512 ? ZMM : YMM;
        AMD64SIMDInstructionEncoding encoding = useAVX512 ? AMD64SIMDInstructionEncoding.EVEX : AMD64SIMDInstructionEncoding.VEX;
        AMD64DilithiumSupport helpers = new AMD64DilithiumSupport(masm, size);

        Label loop = new Label();

        Register scratch = r10;
        Register len = r11;

        Register montQInvModR = xmm8;
        Register dilithiumQ = xmm9;

        Register[] coeffs1 = {xmm0, xmm1, xmm16, xmm17};
        Register[] coeffs2 = {xmm2, xmm3, xmm18, xmm19};
        Register[] scratch1 = {xmm4, xmm5, xmm20, xmm21};
        Register[] scratch2 = {xmm6, xmm7, xmm22, xmm23};
        Register[] constants = {xmm10, xmm10, xmm10, xmm10};
        Register constant = constants[0];
        Register mergeMask = k1;

        // load constants for montMul64
        // q^-1 mod 2^32
        VPBROADCASTD.encoding(encoding).emit(masm, size, montQInvModR, recordExternalAddress(crb, AMD64DilithiumSupport.MONT_Q_INV_MOD_R));
        // q
        VPBROADCASTD.encoding(encoding).emit(masm, size, dilithiumQ, recordExternalAddress(crb, AMD64DilithiumSupport.DILITHIUM_Q));
        if (size == YMM) {
            masm.movdl(constant, rConstant);
            // constant multiplier
            VPBROADCASTD.encoding(encoding).emit(masm, size, constant, constant);
        } else {
            // constant multiplier
            EVPBROADCASTD_GPR.emit(masm, size, constant, rConstant);

            // dw-mask
            masm.movq(scratch, 0b0101010101010101);
            masm.kmovw(mergeMask, scratch);
        }

        // Total payload is 256*int32s.
        // - memStep is number of bytes one montMul64 processes.
        // - loopCnt is number of iterations it will take to process entire payload.
        // - (two memSteps per loop)
        int memStep = 4 * 64;
        int loopCnt = 2;
        if (size == YMM) {
            memStep = 2 * 32;
            loopCnt = 8;
        }

        masm.movl(len, loopCnt);

        masm.align(GraalOptions.LoopHeaderAlignment.getValue(crb.getOptions()));
        masm.bind(loop);

        helpers.loadXmms(coeffs1, coeffs, 0);
        helpers.loadXmms(coeffs2, coeffs, memStep);
        helpers.montMul64(montQInvModR, dilithiumQ, mergeMask, coeffs1, coeffs1, constants, scratch1, scratch2, false);
        helpers.montMul64(montQInvModR, dilithiumQ, mergeMask, coeffs2, coeffs2, constants, scratch1, scratch2, false);
        helpers.storeXmms(coeffs, 0, coeffs1);
        helpers.storeXmms(coeffs, memStep, coeffs2);

        masm.subl(len, 1);
        masm.addq(coeffs, 2 * memStep);
        masm.cmplAndJcc(len, 0, ConditionFlag.NotEqual, loop, false);

        // The intrinsic returns zero. The Java implementation returns one.
        masm.movq(asRegister(resultValue), 0);
    }
}
