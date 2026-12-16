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
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRMIOp.VPERMQ;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRMIOp.VPSHUFD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRMOp.EVMOVSHDUP;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRMOp.EVMOVSLDUP;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRMOp.VMOVSHDUP;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRMOp.VMOVSLDUP;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMIOp.EVINSERTI64X4;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMIOp.EVSHUFI64X2;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMIOp.VINSERTI128;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMIOp.VPBLENDD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMIOp.VPERM2I128;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMIOp.VSHUFPD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMIOp.VSHUFPS;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.EVPERMT2D;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.EVPERMT2Q;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.EVPMULDQ;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPADDD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPMULDQ;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPSUBD;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPUNPCKHDQ;
import static jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp.VPUNPCKLDQ;
import static jdk.graal.compiler.asm.amd64.AMD64BaseAssembler.EVEXPrefixConfig.B0;
import static jdk.graal.compiler.asm.amd64.AMD64BaseAssembler.EVEXPrefixConfig.Z0;
import static jdk.graal.compiler.asm.amd64.AVXKind.AVXSize.YMM;
import static jdk.graal.compiler.asm.amd64.AVXKind.AVXSize.ZMM;
import static jdk.graal.compiler.lir.amd64.AMD64LIRHelper.pointerConstant;
import static jdk.vm.ci.amd64.AMD64.k1;
import static jdk.vm.ci.amd64.AMD64.k2;
import static jdk.vm.ci.amd64.AMD64.xmm30;
import static jdk.vm.ci.amd64.AMD64.xmm31;

import jdk.graal.compiler.asm.Label;
import jdk.graal.compiler.asm.amd64.AMD64Address;
import jdk.graal.compiler.asm.amd64.AMD64Assembler.AMD64SIMDInstructionEncoding;
import jdk.graal.compiler.asm.amd64.AMD64Assembler.VexRVMOp;
import jdk.graal.compiler.asm.amd64.AMD64MacroAssembler;
import jdk.graal.compiler.asm.amd64.AVXKind.AVXSize;
import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.lir.asm.ArrayDataPointerConstant;
import jdk.graal.compiler.lir.asm.CompilationResultBuilder;
import jdk.vm.ci.code.Register;

final class AMD64DilithiumSupport {
    static final ArrayDataPointerConstant MONT_Q_INV_MOD_R = pointerConstant(4, new int[]{58728449});
    static final ArrayDataPointerConstant DILITHIUM_Q = pointerConstant(4, new int[]{8380417});
    static final ArrayDataPointerConstant MONT_R_SQUARE_MOD_Q = pointerConstant(4, new int[]{2365951});
    static final ArrayDataPointerConstant BARRETT_ADDEND = pointerConstant(4, new int[]{5373807});

    static final ArrayDataPointerConstant[] UNSHUFFLE = {
                    // 128-bit element swap
                    pointerConstant(64, new int[]{0, 0, 1, 0, 8, 0, 9, 0, 4, 0, 5, 0, 12, 0, 13, 0}),
                    pointerConstant(64, new int[]{10, 0, 11, 0, 2, 0, 3, 0, 14, 0, 15, 0, 6, 0, 7, 0}),
                    // Final shuffle for AlmostNtt
                    pointerConstant(64, new int[]{0, 16, 1, 17, 2, 18, 3, 19, 4, 20, 5, 21, 6, 22, 7, 23}),
                    pointerConstant(64, new int[]{24, 8, 25, 9, 26, 10, 27, 11, 28, 12, 29, 13, 30, 14, 31, 15}),
                    // Initial shuffle for AlmostInverseNtt
                    pointerConstant(64, new int[]{0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24, 26, 28, 30}),
                    pointerConstant(64, new int[]{17, 19, 21, 23, 25, 27, 29, 31, 1, 3, 5, 7, 9, 11, 13, 15}),
    };

    private final AMD64MacroAssembler masm;
    private final AVXSize size;
    private final int regCnt;
    private final AMD64SIMDInstructionEncoding encoding;

    AMD64DilithiumSupport(AMD64MacroAssembler masm, AVXSize size) {
        this.masm = masm;
        this.encoding = size == ZMM ? AMD64SIMDInstructionEncoding.EVEX : AMD64SIMDInstructionEncoding.VEX;
        this.size = size;
        this.regCnt = size == ZMM ? 4 : 2;
    }

    void bindLoopHeader(CompilationResultBuilder crb, Label loop) {
        int alignment = GraalOptions.LoopHeaderAlignment.getValue(crb.getOptions());
        if (alignment != 0) {
            masm.align(alignment);
        }
        masm.bind(loop);
    }

    void loadXmms(Register[] regs, Register base, int offset) {
        loadXmms(regs, base, offset, regCnt, size.getBytes());
    }

    void loadXmms(Register[] regs, Register base, int offset, int count) {
        loadXmms(regs, base, offset, count, size.getBytes());
    }

    void loadXmms(Register[] regs, Register base, int offset, int count, int stride) {
        for (int i = 0; i < count; i++) {
            VMOVDQU64.encoding(encoding).emit(masm, size, regs[i], new AMD64Address(base, offset + i * stride));
        }
    }

    void storeXmms(Register base, int offset, Register[] regs) {
        storeXmms(base, offset, regs, regCnt, size.getBytes());
    }

    void storeXmms(Register base, int offset, Register[] regs, int count) {
        storeXmms(base, offset, regs, count, size.getBytes());
    }

    void storeXmms(Register base, int offset, Register[] regs, int count, int stride) {
        for (int i = 0; i < count; i++) {
            VMOVDQU64.encoding(encoding).emit(masm, size, new AMD64Address(base, offset + i * stride), regs[i]);
        }
    }

    void subAdd(Register[] subResult, Register[] addResult, Register[] input1, Register[] input2) {
        for (int i = 0; i < regCnt; i++) {
            VPSUBD.encoding(encoding).emit(masm, size, subResult[i], input1[i], input2[i]);
        }

        for (int i = 0; i < regCnt; i++) {
            VPADDD.encoding(encoding).emit(masm, size, addResult[i], input1[i], input2[i]);
        }
    }

    // Multiply the even lanes into scratch2, then the odd lanes into output. Merge the high
    // dwords of the two products after Montgomery reduction. The NTT zetas are duplicated in
    // adjacent lanes at levels 0-6 (inverse levels 1-7) and need no second-operand shuffle.
    void montMul64(Register qInv, Register q, Register mergeMask, Register[] output, Register[] input1, Register[] input2, Register[] scratch1, Register[] scratch2, boolean input2NeedsShuffle) {
        VexRVMOp multiply = size == ZMM ? EVPMULDQ : VPMULDQ;
        Register[] scratch = scratch1 == input1 ? output : scratch1;

        // scratch = input1_even * input2_even
        for (int i = 0; i < regCnt; i++) {
            multiply.emit(masm, size, scratch[i], input1[i], input2[i]);
        }

        // scratch2_low = scratch_low * qInv
        for (int i = 0; i < regCnt; i++) {
            multiply.emit(masm, size, scratch2[i], scratch[i], qInv);
        }

        // scratch2 = scratch2_low * q
        for (int i = 0; i < regCnt; i++) {
            multiply.emit(masm, size, scratch2[i], scratch2[i], q);
        }

        // scratch2_high = scratch_high - scratch2_high
        for (int i = 0; i < regCnt; i++) {
            VPSUBD.encoding(encoding).emit(masm, size, scratch2[i], scratch[i], scratch2[i]);
        }

        // input1_even = input1_odd
        // input2_even = input2_odd
        for (int i = 0; i < regCnt; i++) {
            VPSHUFD.encoding(encoding).emit(masm, size, input1[i], input1[i], 0xB1);
            if (input2NeedsShuffle) {
                VPSHUFD.encoding(encoding).emit(masm, size, input2[i], input2[i], 0xB1);
            }
        }

        // scratch1 = input1_even*input2_even
        for (int i = 0; i < regCnt; i++) {
            multiply.emit(masm, size, scratch1[i], input1[i], input2[i]);
        }

        // output = scratch1_low * qInv
        for (int i = 0; i < regCnt; i++) {
            multiply.emit(masm, size, output[i], scratch1[i], qInv);
        }

        // output = output * q
        for (int i = 0; i < regCnt; i++) {
            multiply.emit(masm, size, output[i], output[i], q);
        }

        // output_high = scratch1_high - output_high
        for (int i = 0; i < regCnt; i++) {
            VPSUBD.encoding(encoding).emit(masm, size, output[i], scratch1[i], output[i]);
        }

        // output = select(output_high, scratch2_high)
        if (size == YMM) {
            for (int i = 0; i < regCnt; i++) {
                VMOVSHDUP.emit(masm, size, scratch2[i], scratch2[i]);
            }
            for (int i = 0; i < regCnt; i++) {
                VPBLENDD.emit(masm, size, output[i], output[i], scratch2[i], 0b01010101);
            }
        } else {
            for (int i = 0; i < regCnt; i++) {
                EVMOVSHDUP.emit(masm, ZMM, output[i], scratch2[i], mergeMask, Z0, B0);
            }
        }
    }

    // Exchange alternating elements between input1 and input2. Update input1 in place and
    // write the shuffled input2 into output2. The initial inverse NTT shuffle (1) and final
    // forward NTT shuffle (0) update both inputs and use output2 as scratch.
    void shuffle(Register[] output2, Register[] input1, Register[] input2, int elementBits) {
        if (size == YMM) {
            switch (elementBits) {
                case 128:
                    for (int i = 0; i < regCnt; i++) {
                        VPERM2I128.emit(masm, size, output2[i], input1[i], input2[i], 0b110001);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        VINSERTI128.emit(masm, size, input1[i], input1[i], input2[i], 1);
                    }
                    break;
                case 64:
                    for (int i = 0; i < regCnt; i++) {
                        VSHUFPD.encoding(encoding).emit(masm, size, output2[i], input1[i], input2[i], 0b11111111);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        VSHUFPD.encoding(encoding).emit(masm, size, input1[i], input1[i], input2[i], 0b00000000);
                    }
                    break;
                case 32:
                    for (int i = 0; i < regCnt; i++) {
                        VMOVSHDUP.emit(masm, size, output2[i], input1[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        VPBLENDD.emit(masm, size, output2[i], output2[i], input2[i], 0b10101010);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        VMOVSLDUP.emit(masm, size, input2[i], input2[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        VPBLENDD.emit(masm, size, input1[i], input1[i], input2[i], 0b10101010);
                    }
                    break;
                // Special cases
                case 1: // initial shuffle for dilithiumAlmostInverseNtt
                    // shuffle all even 32bit columns to input1, and odd to input2
                    for (int i = 0; i < regCnt; i++) {
                        // 0b-3-1-3-1
                        VSHUFPS.emit(masm, size, output2[i], input1[i], input2[i], 0b11011101);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        // 0b-2-0-2-0
                        VSHUFPS.emit(masm, size, input1[i], input1[i], input2[i], 0b10001000);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        VPERMQ.emit(masm, size, input2[i], output2[i], 0b11011000);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        // 0b-3-1-2-0
                        VPERMQ.emit(masm, size, input1[i], input1[i], 0b11011000);
                    }
                    break;
                case 0: // final unshuffle for dilithiumAlmostNtt
                    // reverse case 1: all even are in input1 and odd in input2, put back
                    for (int i = 0; i < regCnt; i++) {
                        VPUNPCKHDQ.emit(masm, size, output2[i], input1[i], input2[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        VPUNPCKLDQ.emit(masm, size, input1[i], input1[i], input2[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        VPERM2I128.emit(masm, size, input2[i], input1[i], output2[i], 0b110001);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        VINSERTI128.emit(masm, size, input1[i], input1[i], output2[i], 1);
                    }
                    break;
                default:
                    throw GraalError.shouldNotReachHereUnexpectedValue(elementBits); // ExcludeFromJacocoGeneratedReport
            }
        } else {
            switch (elementBits) {
                case 256:
                    for (int i = 0; i < regCnt; i++) {
                        // 0b-3-2-3-2
                        EVSHUFI64X2.emit(masm, size, output2[i], input1[i], input2[i], 0b11101110);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        EVINSERTI64X4.emit(masm, size, input1[i], input1[i], input2[i], 1);
                    }
                    break;
                case 128:
                    for (int i = 0; i < regCnt; i++) {
                        VMOVDQU64.encoding(encoding).emit(masm, size, output2[i], input2[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        EVPERMT2Q.emit(masm, size, output2[i], xmm31, input1[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        EVPERMT2Q.emit(masm, size, input1[i], xmm30, input2[i]);
                    }

                    break;
                case 64:
                    for (int i = 0; i < regCnt; i++) {
                        VSHUFPD.encoding(encoding).emit(masm, size, output2[i], input1[i], input2[i], 0b11111111);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        VSHUFPD.encoding(encoding).emit(masm, size, input1[i], input1[i], input2[i], 0b00000000);
                    }
                    break;
                case 32:
                    for (int i = 0; i < regCnt; i++) {
                        VMOVDQU64.encoding(encoding).emit(masm, size, output2[i], input2[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        EVMOVSHDUP.emit(masm, ZMM, output2[i], input1[i], k2, Z0, B0);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        EVMOVSLDUP.emit(masm, ZMM, input1[i], input2[i], k1, Z0, B0);
                    }
                    break;
                // Special cases
                case 1: // initial shuffle for dilithiumAlmostInverseNtt
                    // shuffle all even 32bit columns to input1, and odd to input2
                    for (int i = 0; i < regCnt; i++) {
                        VMOVDQU64.encoding(encoding).emit(masm, size, output2[i], input2[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        EVPERMT2D.emit(masm, size, input2[i], xmm31, input1[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        EVPERMT2D.emit(masm, size, input1[i], xmm30, output2[i]);
                    }
                    break;
                case 0: // final unshuffle for dilithiumAlmostNtt
                    // reverse case 1: all even are in input1 and odd in input2, put back
                    for (int i = 0; i < regCnt; i++) {
                        VMOVDQU64.encoding(encoding).emit(masm, size, output2[i], input2[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        EVPERMT2D.emit(masm, size, input2[i], xmm31, input1[i]);
                    }
                    for (int i = 0; i < regCnt; i++) {
                        EVPERMT2D.emit(masm, size, input1[i], xmm30, output2[i]);
                    }
                    break;
                default:
                    throw GraalError.shouldNotReachHereUnexpectedValue(elementBits); // ExcludeFromJacocoGeneratedReport
            }
        }
    }
}
