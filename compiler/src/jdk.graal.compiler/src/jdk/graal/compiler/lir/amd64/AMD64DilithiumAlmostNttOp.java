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

import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexMoveOp.VMOVDQU64;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRMOp.VPBROADCASTD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRROp.KNOTW;
import static jdk.graal.compiler.asm.amd64.AVXKind.AVXSize.XMM;
import static jdk.graal.compiler.asm.amd64.AVXKind.AVXSize.YMM;
import static jdk.graal.compiler.asm.amd64.AVXKind.AVXSize.ZMM;
import static jdk.graal.compiler.lir.amd64.AMD64LIRHelper.recordExternalAddress;
import static jdk.vm.ci.amd64.AMD64.k1;
import static jdk.vm.ci.amd64.AMD64.k2;
import static jdk.vm.ci.amd64.AMD64.r10;
import static jdk.vm.ci.amd64.AMD64.rax;
import static jdk.vm.ci.amd64.AMD64.rdi;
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
import static jdk.vm.ci.amd64.AMD64.xmm26;
import static jdk.vm.ci.amd64.AMD64.xmm27;
import static jdk.vm.ci.amd64.AMD64.xmm28;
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

import jdk.graal.compiler.asm.amd64.AMD64Address;
import jdk.graal.compiler.asm.amd64.AMD64Assembler.AMD64SIMDInstructionEncoding;
import jdk.graal.compiler.asm.amd64.AMD64MacroAssembler;
import jdk.graal.compiler.asm.amd64.AVXKind.AVXSize;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.lir.LIRInstructionClass;
import jdk.graal.compiler.lir.SyncPort;
import jdk.graal.compiler.lir.asm.CompilationResultBuilder;
import jdk.vm.ci.amd64.AMD64Kind;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.meta.AllocatableValue;
import jdk.vm.ci.meta.Value;

// @formatter:off
@SyncPort(from = "https://github.com/openjdk/jdk25u/blob/55f0d6f178721c93091e40244c2514c029f535f6/src/hotspot/cpu/x86/stubGenerator_x86_64_dilithium.cpp#L44-L393",
          sha1 = "7d87e0d35c382d99fc7550f820b3704217c1a173")
@SyncPort(from = "https://github.com/openjdk/jdk25u/blob/55f0d6f178721c93091e40244c2514c029f535f6/src/hotspot/cpu/x86/stubGenerator_x86_64_dilithium.cpp#L395-L650",
          sha1 = "496aa387bc0fca0885b4d871591f97a8167533ec")
// @formatter:on
public final class AMD64DilithiumAlmostNttOp extends AMD64LIRInstruction {

    public static final LIRInstructionClass<AMD64DilithiumAlmostNttOp> TYPE = LIRInstructionClass.create(AMD64DilithiumAlmostNttOp.class);

    @Use({OperandFlag.REG}) private Value coeffsValue;
    @Use({OperandFlag.REG}) private Value zetasValue;

    @Def({OperandFlag.REG}) private Value resultValue;

    private final boolean useAVX512;
    @Temp({OperandFlag.REG}) private Value[] temps;

    public AMD64DilithiumAlmostNttOp(AllocatableValue resultValue, AllocatableValue coeffsValue, AllocatableValue zetasValue, boolean useAVX512) {
        super(TYPE);
        this.useAVX512 = useAVX512;

        GraalError.guarantee(asRegister(resultValue).equals(rax), "expect resultValue at rax, but was %s", resultValue);
        GraalError.guarantee(asRegister(coeffsValue).equals(rdi), "expect coeffsValue at rdi, but was %s", coeffsValue);
        GraalError.guarantee(asRegister(zetasValue).equals(rsi), "expect zetasValue at rsi, but was %s", zetasValue);

        this.resultValue = resultValue;
        this.coeffsValue = coeffsValue;
        this.zetasValue = zetasValue;

        this.temps = useAVX512 ? new Value[]{
                        r10.asValue(),
                        k1.asValue(),
                        k2.asValue(),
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
                        xmm26.asValue(),
                        xmm27.asValue(),
                        xmm28.asValue(),
                        xmm29.asValue(),
                        xmm30.asValue(),
                        xmm31.asValue(),
        }
                        : new Value[]{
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
        GraalError.guarantee(coeffsValue.getPlatformKind().equals(AMD64Kind.QWORD), "Invalid coeffsValue kind: %s", coeffsValue);
        GraalError.guarantee(zetasValue.getPlatformKind().equals(AMD64Kind.QWORD), "Invalid zetasValue kind: %s", zetasValue);

        Register coeffs = asRegister(coeffsValue);
        Register zetas = asRegister(zetasValue);
        AVXSize size = useAVX512 ? ZMM : YMM;
        AMD64SIMDInstructionEncoding encoding = useAVX512 ? AMD64SIMDInstructionEncoding.EVEX : AMD64SIMDInstructionEncoding.VEX;
        AMD64DilithiumSupport helpers = new AMD64DilithiumSupport(masm, size);

        Register scratch = r10;

        // Each level represents one iteration of the outer for loop of the Java version
        // In each of these iterations half of the coefficients are (Montgomery)
        // multiplied by a zeta corresponding to the coefficient and then these
        // products will be added to and subtracted from the other half of the
        // coefficients. In each level we just shuffle the coefficients that need to
        // be multiplied by the zetas in one set, the rest to another set of vector
        // registers, then redistribute the addition/subtraction results.

        // For levels 0 and 1 the zetas are not different within the 4 xmm registers
        // that we would use for them, so we use only one register.

        // AVX2 version uses the first half of these arrays
        Register[] coeffs1 = {xmm0, xmm1, xmm16, xmm17};
        Register[] coeffs2 = {xmm2, xmm3, xmm18, xmm19};
        Register[] coeffs3 = {xmm4, xmm5, xmm20, xmm21};
        Register[] coeffs4 = {xmm6, xmm7, xmm22, xmm23};
        Register[] scratch1 = {xmm8, xmm9, xmm24, xmm25};
        Register[] scratch2 = {xmm10, xmm11, xmm26, xmm27};
        Register[] zetas1 = {xmm12, xmm12, xmm12, xmm12};
        Register[] zetas2 = {xmm12, xmm12, xmm13, xmm13};
        Register[] zetas3 = {xmm12, xmm13, xmm28, xmm29};
        Register montQInvModR = xmm14;
        Register dilithiumQ = xmm15;
        Register unshuffle1 = xmm30;
        Register unshuffle2 = xmm31;
        Register mergeMask1 = k1;
        Register mergeMask2 = k2;

        // q^-1 mod 2^32
        VPBROADCASTD.encoding(encoding).emit(masm, size, montQInvModR, recordExternalAddress(crb, AMD64DilithiumSupport.MONT_Q_INV_MOD_R));
        // q
        VPBROADCASTD.encoding(encoding).emit(masm, size, dilithiumQ, recordExternalAddress(crb, AMD64DilithiumSupport.DILITHIUM_Q));

        if (size == ZMM) {
            // levels 0-3, register shuffles:
            Register[] coeffs1Layout1 = {xmm0, xmm1, xmm2, xmm3};
            Register[] coeffs2Layout1 = {xmm16, xmm17, xmm18, xmm19};
            Register[] coeffs3Layout1 = {xmm4, xmm5, xmm6, xmm7};
            Register[] coeffs4Layout1 = {xmm20, xmm21, xmm22, xmm23};
            Register[] coeffs1Layout2 = {xmm0, xmm16, xmm2, xmm18};
            Register[] coeffs2Layout2 = {xmm1, xmm17, xmm3, xmm19};
            Register[] coeffs3Layout2 = {xmm4, xmm20, xmm6, xmm22};
            Register[] coeffs4Layout2 = {xmm5, xmm21, xmm7, xmm23};

            // constants for shuffle and montMul64
            masm.movq(scratch, 0b1010101010101010);
            masm.kmovw(mergeMask1, scratch);
            KNOTW.emit(masm, XMM, mergeMask2, mergeMask1);
            VMOVDQU64.encoding(encoding).emit(masm, size, unshuffle1, recordExternalAddress(crb, AMD64DilithiumSupport.UNSHUFFLE[0]));
            VMOVDQU64.encoding(encoding).emit(masm, size, unshuffle2, recordExternalAddress(crb, AMD64DilithiumSupport.UNSHUFFLE[1]));

            // 4*64-byte registers
            int memStep = 4 * 64;
            helpers.loadXmms(coeffs1, coeffs, 0 * memStep);
            helpers.loadXmms(coeffs2, coeffs, 1 * memStep);
            helpers.loadXmms(coeffs3, coeffs, 2 * memStep);
            helpers.loadXmms(coeffs4, coeffs, 3 * memStep);

            // level 0-3 can be done by shuffling registers (also notice fewer zetas loads, they repeat)
            // level 0 - 128
            // scratch1 = coeffs3 * zetas1
            // coeffs3, coeffs1 = coeffs1 +/- scratch1
            // scratch1 = coeffs4 * zetas1
            // coeffs4, coeffs2 = coeffs2 +/- scratch1
            VMOVDQU64.encoding(encoding).emit(masm, size, zetas1[0], new AMD64Address(zetas, 0));
            helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs3, zetas1, coeffs3, scratch2, false);
            helpers.subAdd(coeffs3, coeffs1, coeffs1, scratch1);
            helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs4, zetas1, coeffs4, scratch2, false);
            helpers.subAdd(coeffs4, coeffs2, coeffs2, scratch1);

            // level 1 - 64
            VMOVDQU64.encoding(encoding).emit(masm, size, zetas1[0], new AMD64Address(zetas, 512));
            helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs2, zetas1, coeffs2, scratch2, false);
            helpers.subAdd(coeffs2, coeffs1, coeffs1, scratch1);

            VMOVDQU64.encoding(encoding).emit(masm, size, zetas1[0], new AMD64Address(zetas, 4 * 64 + 512));
            helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs4, zetas1, coeffs4, scratch2, false);
            helpers.subAdd(coeffs4, coeffs3, coeffs3, scratch1);

            // level 2 - 32
            VMOVDQU64.encoding(encoding).emit(masm, size, zetas2[0], new AMD64Address(zetas, 2 * 512));
            VMOVDQU64.encoding(encoding).emit(masm, size, zetas2[2], new AMD64Address(zetas, 2 * 64 + 2 * 512));
            helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs2Layout1, zetas2, coeffs2Layout1, scratch2, false);
            helpers.subAdd(coeffs2Layout1, coeffs1Layout1, coeffs1Layout1, scratch1);

            VMOVDQU64.encoding(encoding).emit(masm, size, zetas2[0], new AMD64Address(zetas, 4 * 64 + 2 * 512));
            VMOVDQU64.encoding(encoding).emit(masm, size, zetas2[2], new AMD64Address(zetas, 6 * 64 + 2 * 512));
            helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs4Layout1, zetas2, coeffs4Layout1, scratch2, false);
            helpers.subAdd(coeffs4Layout1, coeffs3Layout1, coeffs3Layout1, scratch1);

            // level 3 - 16
            helpers.loadXmms(zetas3, zetas, 3 * 512);
            helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs2Layout2, zetas3, coeffs2Layout2, scratch2, false);
            helpers.subAdd(coeffs2Layout2, coeffs1Layout2, coeffs1Layout2, scratch1);

            helpers.loadXmms(zetas3, zetas, 4 * 64 + 3 * 512);
            helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs4Layout2, zetas3, coeffs4Layout2, scratch2, false);
            helpers.subAdd(coeffs4Layout2, coeffs3Layout2, coeffs3Layout2, scratch1);

            for (int level = 4, distance = 8; level < 8; level++, distance /= 2) {
                // zetas = load(level * 512)
                // coeffs1Layout2, scratch1 = shuffle(coeffs1Layout2, coeffs2Layout2)
                // scratch1 = scratch1 * zetas
                // coeffs2Layout2 = coeffs1Layout2 - scratch1
                // coeffs1Layout2 = coeffs1Layout2 + scratch1
                helpers.loadXmms(zetas3, zetas, level * 512);
                // coeffs2Layout2 freed
                helpers.shuffle(scratch1, coeffs1Layout2, coeffs2Layout2, distance * 32);
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, scratch1, zetas3, coeffs2Layout2, scratch2, level == 7);
                helpers.subAdd(coeffs2Layout2, coeffs1Layout2, coeffs1Layout2, scratch1);

                helpers.loadXmms(zetas3, zetas, 4 * 64 + level * 512);
                // coeffs4Layout2 freed
                helpers.shuffle(scratch1, coeffs3Layout2, coeffs4Layout2, distance * 32);
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, scratch1, zetas3, coeffs4Layout2, scratch2, level == 7);
                helpers.subAdd(coeffs4Layout2, coeffs3Layout2, coeffs3Layout2, scratch1);
            }

            // constants for final unshuffle
            VMOVDQU64.encoding(encoding).emit(masm, size, unshuffle1, recordExternalAddress(crb, AMD64DilithiumSupport.UNSHUFFLE[2]));
            VMOVDQU64.encoding(encoding).emit(masm, size, unshuffle2, recordExternalAddress(crb, AMD64DilithiumSupport.UNSHUFFLE[3]));
            helpers.shuffle(scratch1, coeffs1Layout2, coeffs2Layout2, 0);
            helpers.shuffle(scratch1, coeffs3Layout2, coeffs4Layout2, 0);

            helpers.storeXmms(coeffs, 0 * memStep, coeffs1);
            helpers.storeXmms(coeffs, 1 * memStep, coeffs2);
            helpers.storeXmms(coeffs, 2 * memStep, coeffs3);
            helpers.storeXmms(coeffs, 3 * memStep, coeffs4);
        } else { // Assembler::AVX_256bit
            // levels 0-4, register shuffles:
            Register[] coeffs1Layout1 = {xmm0, xmm2};
            Register[] coeffs2Layout1 = {xmm1, xmm3};
            Register[] coeffs3Layout1 = {xmm4, xmm6};
            Register[] coeffs4Layout1 = {xmm5, xmm7};

            Register[] coeffs1Layout2 = {xmm0, xmm1, xmm2, xmm3};
            Register[] coeffs2Layout2 = {xmm4, xmm5, xmm6, xmm7};

            // Since we cannot fit the entire payload into registers, we process the
            // input in two stages. For the first half, load 8 registers, each 32 integers
            // apart. With one load, we can process level 0-2 (128-, 64- and 32-integers
            // apart). For the remaining levels, load 8 registers from consecutive memory
            // (16-, 8-, 4-, 2-, 1-integer apart)
            // Levels 5, 6, 7 (4-, 2-, 1-integer apart) require shuffles within registers.
            // On the other levels, shuffles can be done by rearranging the register order

            // Four batches of 8 registers each, 128 bytes apart
            for (int i = 0; i < 4; i++) {
                helpers.loadXmms(coeffs1Layout2, coeffs, i * 32 + 0 * 128, 4, 128);
                helpers.loadXmms(coeffs2Layout2, coeffs, i * 32 + 4 * 128, 4, 128);

                // level 0-2 can be done by shuffling registers (also notice fewer zetas loads, they repeat)
                // level 0 - 128
                VMOVDQU64.encoding(encoding).emit(masm, size, zetas1[0], new AMD64Address(zetas, 0));
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs3, zetas1, coeffs3, scratch2, false);
                helpers.subAdd(coeffs3, coeffs1, coeffs1, scratch1);
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs4, zetas1, coeffs4, scratch2, false);
                helpers.subAdd(coeffs4, coeffs2, coeffs2, scratch1);

                // level 1 - 64
                VMOVDQU64.encoding(encoding).emit(masm, size, zetas1[0], new AMD64Address(zetas, 512));
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs2, zetas1, coeffs2, scratch2, false);
                helpers.subAdd(coeffs2, coeffs1, coeffs1, scratch1);

                VMOVDQU64.encoding(encoding).emit(masm, size, zetas1[0], new AMD64Address(zetas, 4 * 64 + 512));
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs4, zetas1, coeffs4, scratch2, false);
                helpers.subAdd(coeffs4, coeffs3, coeffs3, scratch1);

                // level 2 - 32
                helpers.loadXmms(zetas3, zetas, 2 * 512, 2, 128);
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs2Layout1, zetas3, coeffs2Layout1, scratch2, false);
                helpers.subAdd(coeffs2Layout1, coeffs1Layout1, coeffs1Layout1, scratch1);

                helpers.loadXmms(zetas3, zetas, 4 * 64 + 2 * 512, 2, 128);
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs4Layout1, zetas3, coeffs4Layout1, scratch2, false);
                helpers.subAdd(coeffs4Layout1, coeffs3Layout1, coeffs3Layout1, scratch1);

                helpers.storeXmms(coeffs, i * 32 + 0 * 128, coeffs1Layout2, 4, 128);
                helpers.storeXmms(coeffs, i * 32 + 4 * 128, coeffs2Layout2, 4, 128);
            }

            // Four batches of 8 registers, consecutive loads
            for (int i = 0; i < 4; i++) {
                helpers.loadXmms(coeffs1Layout2, coeffs, i * 256, 4);
                helpers.loadXmms(coeffs2Layout2, coeffs, 128 + i * 256, 4);

                // level 3 - 16
                VMOVDQU64.encoding(encoding).emit(masm, size, zetas1[0], new AMD64Address(zetas, i * 128 + 3 * 512));
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs2, zetas1, coeffs2, scratch2, false);
                helpers.subAdd(coeffs2, coeffs1, coeffs1, scratch1);

                VMOVDQU64.encoding(encoding).emit(masm, size, zetas1[0], new AMD64Address(zetas, i * 128 + 64 + 3 * 512));
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs4, zetas1, coeffs4, scratch2, false);
                helpers.subAdd(coeffs4, coeffs3, coeffs3, scratch1);

                // level 4 - 8
                helpers.loadXmms(zetas3, zetas, i * 128 + 4 * 512);
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs2Layout1, zetas3, coeffs2Layout1, scratch2, false);
                helpers.subAdd(coeffs2Layout1, coeffs1Layout1, coeffs1Layout1, scratch1);

                helpers.loadXmms(zetas3, zetas, i * 128 + 64 + 4 * 512);
                helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, coeffs4Layout1, zetas3, coeffs4Layout1, scratch2, false);
                helpers.subAdd(coeffs4Layout1, coeffs3Layout1, coeffs3Layout1, scratch1);

                for (int level = 5, distance = 4; level < 8; level++, distance /= 2) {
                    // zetas = load(level * 512)
                    // coeffs1Layout2, scratch1 = shuffle(coeffs1Layout2, coeffs2Layout2)
                    // scratch1 = scratch1 * zetas
                    // coeffs2Layout2 = coeffs1Layout2 - scratch1
                    // coeffs1Layout2 = coeffs1Layout2 + scratch1
                    helpers.loadXmms(zetas3, zetas, i * 128 + level * 512);
                    // coeffs2Layout2 freed
                    helpers.shuffle(scratch1, coeffs1Layout1, coeffs2Layout1, distance * 32);
                    helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, scratch1, zetas3, coeffs2Layout1, scratch2, level == 7);
                    helpers.subAdd(coeffs2Layout1, coeffs1Layout1, coeffs1Layout1, scratch1);

                    helpers.loadXmms(zetas3, zetas, i * 128 + 64 + level * 512);
                    // coeffs4Layout2 freed
                    helpers.shuffle(scratch1, coeffs3Layout1, coeffs4Layout1, distance * 32);
                    helpers.montMul64(montQInvModR, dilithiumQ, mergeMask2, scratch1, scratch1, zetas3, coeffs4Layout1, scratch2, level == 7);
                    helpers.subAdd(coeffs4Layout1, coeffs3Layout1, coeffs3Layout1, scratch1);
                }

                helpers.shuffle(scratch1, coeffs1Layout1, coeffs2Layout1, 0);
                helpers.shuffle(scratch1, coeffs3Layout1, coeffs4Layout1, 0);

                helpers.storeXmms(coeffs, i * 256, coeffs1Layout2, 4);
                helpers.storeXmms(coeffs, 128 + i * 256, coeffs2Layout2, 4);
            }
        }

        // The intrinsic returns zero. The Java implementation returns one.
        masm.movq(asRegister(resultValue), 0);
    }
}
