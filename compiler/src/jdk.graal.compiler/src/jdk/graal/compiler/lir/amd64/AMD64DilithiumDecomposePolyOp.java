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
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMIOp.EVPTERNLOGD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.EVPADDD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.EVPANDD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.EVPCMPEQD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPADDD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPAND;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPANDN;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPCMPEQD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPMULLD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPSUBD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPXOR;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexShiftOp.VPSRAD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexShiftOp.VPSRLD;
import static jdk.graal.compiler.asm.amd64.AMD64BaseAssembler.EVEXPrefixConfig.B0;
import static jdk.graal.compiler.asm.amd64.AMD64BaseAssembler.EVEXPrefixConfig.Z0;
import static jdk.graal.compiler.asm.amd64.AVXKind.AVXSize.YMM;
import static jdk.graal.compiler.asm.amd64.AVXKind.AVXSize.ZMM;
import static jdk.graal.compiler.lir.amd64.AMD64LIRHelper.recordExternalAddress;
import static jdk.vm.ci.amd64.AMD64.k1;
import static jdk.vm.ci.amd64.AMD64.k2;
import static jdk.vm.ci.amd64.AMD64.k3;
import static jdk.vm.ci.amd64.AMD64.k4;
import static jdk.vm.ci.amd64.AMD64.r11;
import static jdk.vm.ci.amd64.AMD64.r8;
import static jdk.vm.ci.amd64.AMD64.rax;
import static jdk.vm.ci.amd64.AMD64.rcx;
import static jdk.vm.ci.amd64.AMD64.rdi;
import static jdk.vm.ci.amd64.AMD64.rdx;
import static jdk.vm.ci.amd64.AMD64.rsi;
import static jdk.vm.ci.amd64.AMD64.xmm0;
import static jdk.vm.ci.amd64.AMD64.xmm1;
import static jdk.vm.ci.amd64.AMD64.xmm10;
import static jdk.vm.ci.amd64.AMD64.xmm11;
import static jdk.vm.ci.amd64.AMD64.xmm12;
import static jdk.vm.ci.amd64.AMD64.xmm13;
import static jdk.vm.ci.amd64.AMD64.xmm14;
import static jdk.vm.ci.amd64.AMD64.xmm15;
import static jdk.vm.ci.amd64.AMD64.xmm16;
import static jdk.vm.ci.amd64.AMD64.xmm17;
import static jdk.vm.ci.amd64.AMD64.xmm18;
import static jdk.vm.ci.amd64.AMD64.xmm19;
import static jdk.vm.ci.amd64.AMD64.xmm2;
import static jdk.vm.ci.amd64.AMD64.xmm20;
import static jdk.vm.ci.amd64.AMD64.xmm21;
import static jdk.vm.ci.amd64.AMD64.xmm22;
import static jdk.vm.ci.amd64.AMD64.xmm23;
import static jdk.vm.ci.amd64.AMD64.xmm24;
import static jdk.vm.ci.amd64.AMD64.xmm25;
import static jdk.vm.ci.amd64.AMD64.xmm29;
import static jdk.vm.ci.amd64.AMD64.xmm3;
import static jdk.vm.ci.amd64.AMD64.xmm30;
import static jdk.vm.ci.amd64.AMD64.xmm31;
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
@SyncPort(from = "https://github.com/openjdk/jdk25u/blob/55f0d6f178721c93091e40244c2514c029f535f6/src/hotspot/cpu/x86/stubGenerator_x86_64_dilithium.cpp#L1065-L1322",
          sha1 = "09eda6472e1414bfea7caf53cb097289115f92a0")
// @formatter:on
public final class AMD64DilithiumDecomposePolyOp extends AMD64LIRInstruction {

    public static final LIRInstructionClass<AMD64DilithiumDecomposePolyOp> TYPE = LIRInstructionClass.create(AMD64DilithiumDecomposePolyOp.class);

    @Use({OperandFlag.REG}) private Value inputValue;
    @Use({OperandFlag.REG}) private Value lowPartValue;
    @Use({OperandFlag.REG}) private Value highPartValue;
    @Use({OperandFlag.REG}) private Value twoGamma2Value;
    @Use({OperandFlag.REG}) private Value multiplierValue;

    @Def({OperandFlag.REG}) private Value resultValue;

    private final boolean useAVX512;
    @Temp({OperandFlag.REG}) private Value[] temps;

    public AMD64DilithiumDecomposePolyOp(AllocatableValue resultValue, AllocatableValue inputValue, AllocatableValue lowPartValue, AllocatableValue highPartValue,
                    AllocatableValue twoGamma2Value, AllocatableValue multiplierValue, boolean useAVX512) {
        super(TYPE);
        this.useAVX512 = useAVX512;

        GraalError.guarantee(asRegister(resultValue).equals(rax), "expect resultValue at rax, but was %s", resultValue);
        GraalError.guarantee(asRegister(inputValue).equals(rdi), "expect inputValue at rdi, but was %s", inputValue);
        GraalError.guarantee(asRegister(lowPartValue).equals(rsi), "expect lowPartValue at rsi, but was %s", lowPartValue);
        GraalError.guarantee(asRegister(highPartValue).equals(rdx), "expect highPartValue at rdx, but was %s", highPartValue);
        GraalError.guarantee(asRegister(twoGamma2Value).equals(rcx), "expect twoGamma2Value at rcx, but was %s", twoGamma2Value);
        GraalError.guarantee(asRegister(multiplierValue).equals(r8), "expect multiplierValue at r8, but was %s", multiplierValue);

        this.resultValue = resultValue;
        this.inputValue = inputValue;
        this.lowPartValue = lowPartValue;
        this.highPartValue = highPartValue;
        this.twoGamma2Value = twoGamma2Value;
        this.multiplierValue = multiplierValue;

        this.temps = useAVX512 ? new Value[]{
                        rdi.asValue(),
                        rsi.asValue(),
                        rdx.asValue(),
                        r11.asValue(),
                        k1.asValue(),
                        k2.asValue(),
                        k3.asValue(),
                        k4.asValue(),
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
                        xmm11.asValue(),
                        xmm12.asValue(),
                        xmm13.asValue(),
                        xmm14.asValue(),
                        xmm15.asValue(),
                        xmm16.asValue(),
                        xmm17.asValue(),
                        xmm18.asValue(),
                        xmm19.asValue(),
                        xmm20.asValue(),
                        xmm21.asValue(),
                        xmm22.asValue(),
                        xmm23.asValue(),
                        xmm24.asValue(),
                        xmm25.asValue(),
                        xmm29.asValue(),
                        xmm30.asValue(),
                        xmm31.asValue(),
        }
                        : new Value[]{
                                        rdi.asValue(),
                                        rsi.asValue(),
                                        rdx.asValue(),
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
                                        xmm11.asValue(),
                                        xmm12.asValue(),
                                        xmm13.asValue(),
                                        xmm14.asValue(),
                                        xmm15.asValue(),
                        };
    }

    @Override
    public void emitCode(CompilationResultBuilder crb, AMD64MacroAssembler masm) {
        GraalError.guarantee(inputValue.getPlatformKind().equals(AMD64Kind.QWORD), "Invalid inputValue kind: %s", inputValue);
        GraalError.guarantee(lowPartValue.getPlatformKind().equals(AMD64Kind.QWORD), "Invalid lowPartValue kind: %s", lowPartValue);
        GraalError.guarantee(highPartValue.getPlatformKind().equals(AMD64Kind.QWORD), "Invalid highPartValue kind: %s", highPartValue);
        GraalError.guarantee(twoGamma2Value.getPlatformKind().equals(AMD64Kind.DWORD), "Invalid twoGamma2Value kind: %s", twoGamma2Value);
        GraalError.guarantee(multiplierValue.getPlatformKind().equals(AMD64Kind.DWORD), "Invalid multiplierValue kind: %s", multiplierValue);

        Register input = asRegister(inputValue);
        Register lowPart = asRegister(lowPartValue);
        Register highPart = asRegister(highPartValue);
        Register rTwoGamma2 = asRegister(twoGamma2Value);
        Register rMultiplier = asRegister(multiplierValue);
        AVXSize size = useAVX512 ? ZMM : YMM;
        AMD64SIMDInstructionEncoding encoding = useAVX512 ? AMD64SIMDInstructionEncoding.EVEX : AMD64SIMDInstructionEncoding.VEX;
        AMD64DilithiumSupport helpers = new AMD64DilithiumSupport(masm, size);

        Label loop = new Label();

        Register len = r11;

        Register one = xmm0;
        Register gamma2 = xmm1;
        Register twoGamma2 = xmm2;
        Register barrettMultiplier = xmm3;
        Register barrettAddend = xmm4;
        Register dilithiumQ = xmm5;
        // AVX512-only
        Register zero = xmm29;
        // AVX512-only
        Register minusOne = xmm30;
        // AVX512-only
        Register qMinus1 = xmm31;

        Register[] rPlus = {xmm6, xmm7, xmm16, xmm17};
        Register[] quotient = {xmm8, xmm9, xmm18, xmm19};
        Register[] r0 = {xmm10, xmm11, xmm20, xmm21};
        Register[] mask = {xmm12, xmm13, xmm22, xmm23};
        Register[] tmp1 = {xmm14, xmm15, xmm24, xmm25};

        // q
        VPBROADCASTD.encoding(encoding).emit(masm, size, dilithiumQ, recordExternalAddress(crb, AMD64DilithiumSupport.DILITHIUM_Q));
        // addend for Barrett reduction
        VPBROADCASTD.encoding(encoding).emit(masm, size, barrettAddend, recordExternalAddress(crb, AMD64DilithiumSupport.BARRETT_ADDEND));
        if (size == ZMM) {
            // 0
            VPXOR.encoding(encoding).emit(masm, size, zero, zero, zero);
            // -1
            EVPTERNLOGD.emit(masm, ZMM, minusOne, minusOne, minusOne, 0xff);
            VPSRLD.encoding(encoding).emit(masm, size, one, minusOne, 31);
            // q - 1
            VPSUBD.encoding(encoding).emit(masm, size, qMinus1, dilithiumQ, one);
            // 2 * gamma2
            EVPBROADCASTD_GPR.emit(masm, size, twoGamma2, rTwoGamma2);
        } else {
            VPCMPEQD.emit(masm, size, one, one, one);
            VPSRLD.encoding(encoding).emit(masm, size, one, one, 31);
            masm.movdl(twoGamma2, rTwoGamma2);
            // 2 * gamma2
            VPBROADCASTD.encoding(encoding).emit(masm, size, twoGamma2, twoGamma2);
        }

        // gamma2
        VPSRAD.encoding(encoding).emit(masm, size, gamma2, twoGamma2, 1);

        if (size == ZMM) {
            // multiplier for mod 2 * gamma2 reduce
            EVPBROADCASTD_GPR.emit(masm, size, barrettMultiplier, rMultiplier);
        } else {
            masm.movdl(barrettMultiplier, rMultiplier);
            VPBROADCASTD.encoding(encoding).emit(masm, size, barrettMultiplier, barrettMultiplier);
        }

        // Total payload is 1024 bytes
        // Number of bytes per loop iteration
        int memStep = 4 * 64;
        // Register array length
        int regCnt = 4;
        if (size == YMM) {
            memStep = 2 * 32;
            regCnt = 2;
        }

        masm.movl(len, 1024);

        masm.align(GraalOptions.LoopHeaderAlignment.getValue(crb.getOptions()));
        masm.bind(loop);

        helpers.loadXmms(rPlus, input, 0);

        masm.addq(input, memStep);

        // rplus = rplus - ((rplus + 5373807) >> 23) * dilithiumQ;
        for (int i = 0; i < regCnt; i++) {
            VPADDD.encoding(encoding).emit(masm, size, tmp1[i], rPlus[i], barrettAddend);
        }

        for (int i = 0; i < regCnt; i++) {
            VPSRAD.encoding(encoding).emit(masm, size, tmp1[i], tmp1[i], 23);
        }

        for (int i = 0; i < regCnt; i++) {
            VPMULLD.encoding(encoding).emit(masm, size, tmp1[i], tmp1[i], dilithiumQ);
        }

        for (int i = 0; i < regCnt; i++) {
            VPSUBD.encoding(encoding).emit(masm, size, rPlus[i], rPlus[i], tmp1[i]);
        }

        // rplus = rplus + ((rplus >> 31) & dilithiumQ);
        for (int i = 0; i < regCnt; i++) {
            VPSRAD.encoding(encoding).emit(masm, size, tmp1[i], rPlus[i], 31);
        }

        for (int i = 0; i < regCnt; i++) {
            VPAND.encoding(encoding).emit(masm, size, tmp1[i], tmp1[i], dilithiumQ);
        }

        for (int i = 0; i < regCnt; i++) {
            VPADDD.encoding(encoding).emit(masm, size, rPlus[i], rPlus[i], tmp1[i]);
        }

        // int quotient = (rplus * barrettMultiplier) >> 22;
        for (int i = 0; i < regCnt; i++) {
            VPMULLD.encoding(encoding).emit(masm, size, quotient[i], rPlus[i], barrettMultiplier);
        }

        for (int i = 0; i < regCnt; i++) {
            VPSRAD.encoding(encoding).emit(masm, size, quotient[i], quotient[i], 22);
        }

        // int r0 = rplus - quotient * twoGamma2;
        for (int i = 0; i < regCnt; i++) {
            VPMULLD.encoding(encoding).emit(masm, size, r0[i], quotient[i], twoGamma2);
        }

        for (int i = 0; i < regCnt; i++) {
            VPSUBD.encoding(encoding).emit(masm, size, r0[i], rPlus[i], r0[i]);
        }

        // int mask = (twoGamma2 - r0) >> 22;
        for (int i = 0; i < regCnt; i++) {
            VPSUBD.encoding(encoding).emit(masm, size, mask[i], twoGamma2, r0[i]);
        }

        for (int i = 0; i < regCnt; i++) {
            VPSRAD.encoding(encoding).emit(masm, size, mask[i], mask[i], 22);
        }

        // r0 -= (mask & twoGamma2);
        for (int i = 0; i < regCnt; i++) {
            VPAND.encoding(encoding).emit(masm, size, tmp1[i], mask[i], twoGamma2);
        }

        for (int i = 0; i < regCnt; i++) {
            VPSUBD.encoding(encoding).emit(masm, size, r0[i], r0[i], tmp1[i]);
        }

        // quotient += (mask & 1);
        for (int i = 0; i < regCnt; i++) {
            VPAND.encoding(encoding).emit(masm, size, tmp1[i], mask[i], one);
        }

        for (int i = 0; i < regCnt; i++) {
            VPADDD.encoding(encoding).emit(masm, size, quotient[i], quotient[i], tmp1[i]);
        }

        // mask = (twoGamma2 / 2 - r0) >> 31;
        for (int i = 0; i < regCnt; i++) {
            VPSUBD.encoding(encoding).emit(masm, size, mask[i], gamma2, r0[i]);
        }

        for (int i = 0; i < regCnt; i++) {
            VPSRAD.encoding(encoding).emit(masm, size, mask[i], mask[i], 31);
        }

        // r0 -= (mask & twoGamma2);
        for (int i = 0; i < regCnt; i++) {
            VPAND.encoding(encoding).emit(masm, size, tmp1[i], mask[i], twoGamma2);
        }

        for (int i = 0; i < regCnt; i++) {
            VPSUBD.encoding(encoding).emit(masm, size, r0[i], r0[i], tmp1[i]);
        }

        // quotient += (mask & 1);
        for (int i = 0; i < regCnt; i++) {
            VPAND.encoding(encoding).emit(masm, size, tmp1[i], mask[i], one);
        }

        for (int i = 0; i < regCnt; i++) {
            VPADDD.encoding(encoding).emit(masm, size, quotient[i], quotient[i], tmp1[i]);
        }
        // r1 in rPlus
        // int r1 = rplus - r0 - (dilithiumQ - 1);
        // 0 if rplus - r0 == (dilithiumQ - 1), -1 otherwise
        // r1 = (r1 | (-r1)) >> 31;
        for (int i = 0; i < regCnt; i++) {
            VPSUBD.encoding(encoding).emit(masm, size, rPlus[i], rPlus[i], r0[i]);
        }

        if (size == ZMM) {
            Register[] eqMsk = {k1, k2, k3, k4};
            for (int i = 0; i < regCnt; i++) {
                EVPCMPEQD.emit(masm, ZMM, eqMsk[i], rPlus[i], qMinus1);
            }

            // add -1 or keep as is, using eqMsk as filter
            // r0 += ~r1;
            for (int i = 0; i < regCnt; i++) {
                EVPADDD.emit(masm, ZMM, r0[i], r0[i], minusOne, eqMsk[i], Z0, B0);
            }

            // r1 in quotient
            // copy 0 or keep as is, using eqMsk as filter
            // r1 = r1 & quotient;
            for (int i = 0; i < regCnt; i++) {
                EVPANDD.emit(masm, ZMM, quotient[i], quotient[i], zero, eqMsk[i], Z0, B0);
            }
        } else {
            Register qMinusOneAVX2 = tmp1[0];
            // q - 1
            VPSUBD.encoding(encoding).emit(masm, size, qMinusOneAVX2, dilithiumQ, one);

            for (int i = 0; i < regCnt; i++) {
                VPCMPEQD.emit(masm, size, mask[i], rPlus[i], qMinusOneAVX2);
            }

            // r0 += ~r1;
            // mask already negated
            for (int i = 0; i < regCnt; i++) {
                VPADDD.encoding(encoding).emit(masm, size, r0[i], r0[i], mask[i]);
            }

            // r1 in quotient
            // r1 = r1 & quotient;
            for (int i = 0; i < regCnt; i++) {
                VPANDN.emit(masm, size, quotient[i], mask[i], quotient[i]);
            }
        }

        // r1 in quotient
        // lowPart[m] = r0;
        // highPart[m] = r1;
        helpers.storeXmms(highPart, 0, quotient);
        helpers.storeXmms(lowPart, 0, r0);

        masm.addq(highPart, memStep);
        masm.addq(lowPart, memStep);
        masm.sublAndJcc(len, memStep, ConditionFlag.NotEqual, loop, false);

        // The intrinsic returns zero. The Java implementation returns one.
        masm.movq(asRegister(resultValue), 0);
    }
}
