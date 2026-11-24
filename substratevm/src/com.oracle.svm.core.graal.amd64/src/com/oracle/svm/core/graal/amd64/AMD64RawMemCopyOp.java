/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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

import static jdk.vm.ci.amd64.AMD64.rax;
import static jdk.vm.ci.amd64.AMD64.rcx;
import static jdk.vm.ci.amd64.AMD64.rdi;
import static jdk.vm.ci.amd64.AMD64.rdx;
import static jdk.vm.ci.amd64.AMD64.rsi;
import static jdk.vm.ci.amd64.AMD64.xmm0;
import static jdk.vm.ci.amd64.AMD64.xmm1;
import static jdk.vm.ci.amd64.AMD64.xmm2;
import static jdk.vm.ci.amd64.AMD64.xmm3;
import static jdk.graal.compiler.lir.LIRInstruction.OperandFlag.REG;

import jdk.graal.compiler.asm.Label;
import jdk.graal.compiler.asm.amd64.AMD64Address;
import jdk.graal.compiler.asm.amd64.AMD64Assembler.ConditionFlag;
import jdk.graal.compiler.asm.amd64.AMD64MacroAssembler;
import jdk.graal.compiler.core.common.LIRKind;
import jdk.graal.compiler.core.common.Stride;
import jdk.graal.compiler.debug.Assertions;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.lir.LIRInstructionClass;
import jdk.graal.compiler.lir.amd64.AMD64LIRInstruction;
import jdk.graal.compiler.lir.asm.CompilationResultBuilder;
import jdk.graal.compiler.lir.gen.LIRGeneratorTool;

import jdk.vm.ci.amd64.AMD64;
import jdk.vm.ci.amd64.AMD64Kind;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.code.RegisterValue;
import jdk.vm.ci.meta.Value;

/**
 * Primitive array copy stubs ported from HotSpot's stubGenerator_x86_64.cpp. Used in a number of
 * scenarios where it is necessary to copy raw memory (e.g., when copying the data of a primitive
 * array). Guarantees to always use the largest-possible data type for each individual read and
 * write operation (see examples in {@link com.oracle.svm.core.graal.copying.RawMemCopyNode}).
 *
 * If constructed with a {@code runtimeCheckedCPUFeature} of
 * {@link jdk.vm.ci.amd64.AMD64.CPUFeature#AVX2} or {@link jdk.vm.ci.amd64.AMD64.CPUFeature#AVX},
 * AVX instructions will be generated regardless of the static CPU features controlling code
 * generation outside of this operation.
 */
public class AMD64RawMemCopyOp extends AMD64LIRInstruction {
    public static final LIRInstructionClass<AMD64RawMemCopyOp> TYPE = LIRInstructionClass.create(AMD64RawMemCopyOp.class);

    final boolean disjoint;
    private final int elementByteSize;

    @Use({REG}) Value sourceReg;
    @Use({REG}) Value targetReg;
    @Use({REG}) Value lengthReg;
    @Temp({REG}) Value[] temps;

    private final boolean useUnalignedLoadStores;
    private final int useAVX;

    AMD64RawMemCopyOp(boolean disjoint, int elementByteSize, boolean useUnalignedLoadStores, int useAVX, Value source, Value target, Value length) {
        super(TYPE);
        this.disjoint = disjoint;
        this.sourceReg = source;
        this.targetReg = target;
        this.lengthReg = length;
        this.useUnalignedLoadStores = useUnalignedLoadStores;
        this.useAVX = useAVX;
        this.elementByteSize = elementByteSize;

        Register[] gprTemps = new Register[]{rax, rcx, rdi, rsi, rdx};
        Register[] xmmTemps = useAVX >= 1 ? new Register[]{xmm0, xmm1} : new Register[]{xmm0, xmm1, xmm2, xmm3};
        this.temps = new Value[gprTemps.length + xmmTemps.length];
        for (int i = 0; i < gprTemps.length; i++) {
            temps[i] = gprTemps[i].asValue(LIRKind.value(AMD64Kind.QWORD));
        }
        for (int i = 0; i < xmmTemps.length; i++) {
            temps[i + gprTemps.length] = xmmTemps[i].asValue(LIRKind.value(useAVX >= 1 ? AMD64Kind.V256_BYTE : AMD64Kind.V128_BYTE));
        }
    }

    public static AMD64LIRInstruction create(boolean disjoint, int elementByteSize, LIRGeneratorTool tool, Value source, Value target, Value length,
                    AMD64.CPUFeature runtimeCheckedCPUFeature) {
        RegisterValue sourceReg = rdi.asValue(source.getValueKind());
        RegisterValue targetReg = rsi.asValue(target.getValueKind());
        RegisterValue lengthReg = rdx.asValue(length.getValueKind());

        tool.emitMove(sourceReg, source);
        tool.emitMove(targetReg, target);
        tool.emitMove(lengthReg, length);

        AMD64 arch = (AMD64) tool.target().arch;
        boolean useUnalignedLoadStores = arch.supportsUnalignedMemoryAccess();
        int useAVX = (runtimeCheckedCPUFeature == AMD64.CPUFeature.AVX2 || arch.getFeatures().contains(AMD64.CPUFeature.AVX2)) ? 2
                        : runtimeCheckedCPUFeature == AMD64.CPUFeature.AVX || arch.getFeatures().contains(AMD64.CPUFeature.AVX) ? 1 : 0;

        return new AMD64RawMemCopyOp(disjoint, elementByteSize, useUnalignedLoadStores, useAVX, sourceReg, targetReg, lengthReg);
    }

    // Copy big chunks forward
    //
    // Inputs:
    // endFrom - source array end address
    // endTo - destination array end address
    // qwordCount - 64-bits element count, negative
    // to - scratch
    // lCopyBytes - entry label
    // lCopy8Bytes - exit label
    //
    // Note comment in the callers: "End pointers are inclusive, and if count is not zero they point
    // to the last unit copied: endTo[0] := endFrom[0]"
    // That is, end pointers point to the last qword to be copied (end address - 8 bytes).
    void copyBytesForward(CompilationResultBuilder crb, AMD64MacroAssembler masm,
                    Register endFrom, Register endTo,
                    Register qwordCount, Register to,
                    Label lCopyBytes, Label lCopy8Bytes) {
        Label lLoop = new Label();
        masm.align(crb.target.wordSize * 2);
        if (useUnalignedLoadStores) {
            Label lEnd = new Label();
            // Copy 64-bytes per iteration
            masm.bind(lLoop);
            // Porting note: The original HotSpot code uses useAVX >= 2 throughout. But 256-bit
            // vmovdqu is also available in AVX, so use it there as well.
            if (useAVX >= 1) {
                masm.vmovdqu(xmm0, new AMD64Address(endFrom, qwordCount, Stride.S8, -56));
                masm.vmovdqu(new AMD64Address(endTo, qwordCount, Stride.S8, -56), xmm0);
                masm.vmovdqu(xmm1, new AMD64Address(endFrom, qwordCount, Stride.S8, -24));
                masm.vmovdqu(new AMD64Address(endTo, qwordCount, Stride.S8, -24), xmm1);
            } else {
                masm.movdqu(xmm0, new AMD64Address(endFrom, qwordCount, Stride.S8, -56));
                masm.movdqu(new AMD64Address(endTo, qwordCount, Stride.S8, -56), xmm0);
                masm.movdqu(xmm1, new AMD64Address(endFrom, qwordCount, Stride.S8, -40));
                masm.movdqu(new AMD64Address(endTo, qwordCount, Stride.S8, -40), xmm1);
                masm.movdqu(xmm2, new AMD64Address(endFrom, qwordCount, Stride.S8, -24));
                masm.movdqu(new AMD64Address(endTo, qwordCount, Stride.S8, -24), xmm2);
                masm.movdqu(xmm3, new AMD64Address(endFrom, qwordCount, Stride.S8, -8));
                masm.movdqu(new AMD64Address(endTo, qwordCount, Stride.S8, -8), xmm3);
            }
            // Entry point of this stub.
            masm.bind(lCopyBytes);
            masm.addq(qwordCount, 8);
            masm.jcc(ConditionFlag.LessEqual, lLoop);
            masm.subq(qwordCount, 4);  // sub(8) and add(4)
            masm.jccb(ConditionFlag.Greater, lEnd);
            // Copy trailing 32 bytes
            if (useAVX >= 1) {
                masm.vmovdqu(xmm0, new AMD64Address(endFrom, qwordCount, Stride.S8, -24));
                masm.vmovdqu(new AMD64Address(endTo, qwordCount, Stride.S8, -24), xmm0);
            } else {
                masm.movdqu(xmm0, new AMD64Address(endFrom, qwordCount, Stride.S8, -24));
                masm.movdqu(new AMD64Address(endTo, qwordCount, Stride.S8, -24), xmm0);
                masm.movdqu(xmm1, new AMD64Address(endFrom, qwordCount, Stride.S8, -8));
                masm.movdqu(new AMD64Address(endTo, qwordCount, Stride.S8, -8), xmm1);
            }
            masm.addq(qwordCount, 4);
            masm.bind(lEnd);
        } else {
            // Copy 32-bytes per iteration
            masm.bind(lLoop);
            masm.movq(to, new AMD64Address(endFrom, qwordCount, Stride.S8, -24));
            masm.movq(new AMD64Address(endTo, qwordCount, Stride.S8, -24), to);
            masm.movq(to, new AMD64Address(endFrom, qwordCount, Stride.S8, -16));
            masm.movq(new AMD64Address(endTo, qwordCount, Stride.S8, -16), to);
            masm.movq(to, new AMD64Address(endFrom, qwordCount, Stride.S8, -8));
            masm.movq(new AMD64Address(endTo, qwordCount, Stride.S8, -8), to);
            masm.movq(to, new AMD64Address(endFrom, qwordCount, Stride.S8, -0));
            masm.movq(new AMD64Address(endTo, qwordCount, Stride.S8, -0), to);

            // Entry point of this stub.
            masm.bind(lCopyBytes);
            masm.addq(qwordCount, 4);
            masm.jcc(ConditionFlag.LessEqual, lLoop);
        }
        masm.subq(qwordCount, 4);
        masm.jcc(ConditionFlag.Less, lCopy8Bytes); // Copy trailing qwords
    }

    // Copy big chunks backward
    //
    // Inputs:
    // from - source array address
    // dest - destination array address
    // qwordCount - 64-bits element count
    // to - scratch
    // lCopyBytes - entry label
    // lCopy8Bytes - exit label
    //
    void copyBytesBackward(CompilationResultBuilder crb, AMD64MacroAssembler masm,
                    Register from, Register dest,
                    Register qwordCount, Register to,
                    Label lCopyBytes, Label lCopy8Bytes) {
        Label lLoop = new Label();
        masm.align(crb.target.wordSize * 2);
        if (useUnalignedLoadStores) {
            Label lEnd = new Label();
            // Copy 64-bytes per iteration
            masm.bind(lLoop);
            if (useAVX >= 1) {
                masm.vmovdqu(xmm0, new AMD64Address(from, qwordCount, Stride.S8, 32));
                masm.vmovdqu(new AMD64Address(dest, qwordCount, Stride.S8, 32), xmm0);
                masm.vmovdqu(xmm1, new AMD64Address(from, qwordCount, Stride.S8, 0));
                masm.vmovdqu(new AMD64Address(dest, qwordCount, Stride.S8, 0), xmm1);
            } else {
                masm.movdqu(xmm0, new AMD64Address(from, qwordCount, Stride.S8, 48));
                masm.movdqu(new AMD64Address(dest, qwordCount, Stride.S8, 48), xmm0);
                masm.movdqu(xmm1, new AMD64Address(from, qwordCount, Stride.S8, 32));
                masm.movdqu(new AMD64Address(dest, qwordCount, Stride.S8, 32), xmm1);
                masm.movdqu(xmm2, new AMD64Address(from, qwordCount, Stride.S8, 16));
                masm.movdqu(new AMD64Address(dest, qwordCount, Stride.S8, 16), xmm2);
                masm.movdqu(xmm3, new AMD64Address(from, qwordCount, Stride.S8, 0));
                masm.movdqu(new AMD64Address(dest, qwordCount, Stride.S8, 0), xmm3);
            }
            // Entry point of this stub.
            masm.bind(lCopyBytes);
            masm.subq(qwordCount, 8);
            masm.jcc(ConditionFlag.GreaterEqual, lLoop);

            masm.addq(qwordCount, 4);  // add(8) and sub(4)
            masm.jccb(ConditionFlag.Less, lEnd);
            // Copy trailing 32 bytes
            if (useAVX >= 1) {
                masm.vmovdqu(xmm0, new AMD64Address(from, qwordCount, Stride.S8, 0));
                masm.vmovdqu(new AMD64Address(dest, qwordCount, Stride.S8, 0), xmm0);
            } else {
                masm.movdqu(xmm0, new AMD64Address(from, qwordCount, Stride.S8, 16));
                masm.movdqu(new AMD64Address(dest, qwordCount, Stride.S8, 16), xmm0);
                masm.movdqu(xmm1, new AMD64Address(from, qwordCount, Stride.S8, 0));
                masm.movdqu(new AMD64Address(dest, qwordCount, Stride.S8, 0), xmm1);
            }
            masm.subq(qwordCount, 4);
            masm.bind(lEnd);
        } else {
            // Copy 32-bytes per iteration
            masm.bind(lLoop);
            masm.movq(to, new AMD64Address(from, qwordCount, Stride.S8, 24));
            masm.movq(new AMD64Address(dest, qwordCount, Stride.S8, 24), to);
            masm.movq(to, new AMD64Address(from, qwordCount, Stride.S8, 16));
            masm.movq(new AMD64Address(dest, qwordCount, Stride.S8, 16), to);
            masm.movq(to, new AMD64Address(from, qwordCount, Stride.S8, 8));
            masm.movq(new AMD64Address(dest, qwordCount, Stride.S8, 8), to);
            masm.movq(to, new AMD64Address(from, qwordCount, Stride.S8, 0));
            masm.movq(new AMD64Address(dest, qwordCount, Stride.S8, 0), to);

            // Entry point of this stub.
            masm.bind(lCopyBytes);
            masm.subq(qwordCount, 4);
            masm.jcc(ConditionFlag.GreaterEqual, lLoop);
        }
        masm.addq(qwordCount, 4);
        masm.jcc(ConditionFlag.Greater, lCopy8Bytes); // Copy trailing qwords
    }

    // Arguments:
    // aligned - true => Input and output aligned on a HeapWord == 8-byte boundary
    // ignored
    // name - stub name string
    //
    // Inputs:
    // cRarg0 - source array address
    // cRarg1 - destination array address
    // cRarg2 - element count, treated as ssizeT, can be zero
    //
    // If 'from' and/or 'to' are aligned on 4-, 2-, or 1-byte boundaries,
    // we let the hardware handle it. The one to eight bytes within words,
    // dwords or qwords that span cache line boundaries will still be loaded
    // and stored atomically.
    //
    @SuppressWarnings("unused")
    void generateDisjointByteCopy(CompilationResultBuilder crb, AMD64MacroAssembler masm, boolean aligned) {
        masm.align(crb.target.wordSize * 2);

        Label lCopyBytes = new Label();
        Label lCopy8Bytes = new Label();
        Label lCopy4Bytes = new Label();
        Label lCopy2Bytes = new Label();
        Label lCopyByte = new Label();
        Label lExit = new Label();
        final Register from = rdi;  // source array address
        final Register to = rsi;  // destination array address
        final Register count = rdx;  // elements count
        final Register byteCount = rcx;
        final Register qwordCount = count;
        final Register endFrom = from; // source array end address
        final Register endTo = to;   // destination array end address
        // End pointers are inclusive, and if count is not zero they point
        // to the last unit copied: endTo[0] := endFrom[0]

        // 'from', 'to' and 'count' are now valid
        masm.movq(byteCount, count);
        masm.shrq(count, 3); // count => qwordCount

        // Copy from low to high addresses. Use 'to' as scratch.
        masm.leaq(endFrom, new AMD64Address(from, qwordCount, Stride.S8, -8));
        masm.leaq(endTo, new AMD64Address(to, qwordCount, Stride.S8, -8));
        masm.negq(qwordCount); // make the count negative
        masm.jmp(lCopyBytes);

        // Copy trailing qwords
        masm.bind(lCopy8Bytes);
        masm.movq(rax, new AMD64Address(endFrom, qwordCount, Stride.S8, 8));
        masm.movq(new AMD64Address(endTo, qwordCount, Stride.S8, 8), rax);
        masm.incrementq(qwordCount);
        masm.jcc(ConditionFlag.NotZero, lCopy8Bytes);

        // Check for and copy trailing dword
        masm.bind(lCopy4Bytes);
        masm.testl(byteCount, 4);
        masm.jccb(ConditionFlag.Zero, lCopy2Bytes);
        masm.movl(rax, new AMD64Address(endFrom, 8));
        masm.movl(new AMD64Address(endTo, 8), rax);

        masm.addq(endFrom, 4);
        masm.addq(endTo, 4);

        // Check for and copy trailing word
        masm.bind(lCopy2Bytes);
        masm.testl(byteCount, 2);
        masm.jccb(ConditionFlag.Zero, lCopyByte);
        masm.movw(rax, new AMD64Address(endFrom, 8));
        masm.movw(new AMD64Address(endTo, 8), rax);

        masm.addq(endFrom, 2);
        masm.addq(endTo, 2);

        // Check for and copy trailing byte
        masm.bind(lCopyByte);
        masm.testl(byteCount, 1);
        masm.jccb(ConditionFlag.Zero, lExit);
        masm.movb(rax, new AMD64Address(endFrom, 8));
        masm.movb(new AMD64Address(endTo, 8), rax);

        masm.jmp(lExit);

        // Copy in multi-bytes chunks
        copyBytesForward(crb, masm, endFrom, endTo, qwordCount, rax, lCopyBytes, lCopy8Bytes);
        masm.jmp(lCopy4Bytes);

        masm.bind(lExit);
    }

    // Arguments:
    // aligned - true => Input and output aligned on a HeapWord == 8-byte boundary
    // ignored
    // name - stub name string
    //
    // Inputs:
    // cRarg0 - source array address
    // cRarg1 - destination array address
    // cRarg2 - element count, treated as ssizeT, can be zero
    //
    // If 'from' and/or 'to' are aligned on 4-, 2-, or 1-byte boundaries,
    // we let the hardware handle it. The one to eight bytes within words,
    // dwords or qwords that span cache line boundaries will still be loaded
    // and stored atomically.
    //
    void generateConjointByteCopy(CompilationResultBuilder crb, AMD64MacroAssembler masm, boolean aligned) {
        masm.align(crb.target.wordSize * 2);

        Label lCopyBytes = new Label();
        Label lCopy8Bytes = new Label();
        Label lCopy4Bytes = new Label();
        Label lCopy2Bytes = new Label();
        Label lExit = new Label();
        final Register from = rdi;  // source array address
        final Register to = rsi;  // destination array address
        final Register count = rdx;  // elements count
        final Register byteCount = rcx;
        final Register qwordCount = count;

        /*
         * In the original HotSpot stub, if the overlap test finds that the buffers are disjoint, it
         * jumps directly into the code generated by generateDisjointByteCopy. Here we can't do
         * that, so duplicate its code at the end of this method.
         */
        Label nooverlapTarget = new Label();
        arrayOverlapTest(masm, nooverlapTarget, Stride.S1);

        // 'from', 'to' and 'count' are now valid
        masm.movq(byteCount, count);
        masm.shrq(count, 3);   // count => qwordCount

        // Copy from high to low addresses.

        // Check for and copy trailing byte
        masm.testl(byteCount, 1);
        masm.jcc(ConditionFlag.Zero, lCopy2Bytes);
        masm.movb(rax, new AMD64Address(from, byteCount, Stride.S1, -1));
        masm.movb(new AMD64Address(to, byteCount, Stride.S1, -1), rax);
        masm.decrementq(byteCount); // Adjust for possible trailing word

        // Check for and copy trailing word
        masm.bind(lCopy2Bytes);
        masm.testl(byteCount, 2);
        masm.jcc(ConditionFlag.Zero, lCopy4Bytes);
        masm.movw(rax, new AMD64Address(from, byteCount, Stride.S1, -2));
        masm.movw(new AMD64Address(to, byteCount, Stride.S1, -2), rax);

        // Check for and copy trailing dword
        masm.bind(lCopy4Bytes);
        masm.testl(byteCount, 4);
        masm.jcc(ConditionFlag.Zero, lCopyBytes);
        masm.movl(rax, new AMD64Address(from, qwordCount, Stride.S8));
        masm.movl(new AMD64Address(to, qwordCount, Stride.S8), rax);
        masm.jmp(lCopyBytes);

        // Copy trailing qwords
        masm.bind(lCopy8Bytes);
        masm.movq(rax, new AMD64Address(from, qwordCount, Stride.S8, -8));
        masm.movq(new AMD64Address(to, qwordCount, Stride.S8, -8), rax);
        masm.decrementq(qwordCount);
        masm.jcc(ConditionFlag.NotZero, lCopy8Bytes);

        masm.jmp(lExit);

        // Copy in multi-bytes chunks
        copyBytesBackward(crb, masm, from, to, qwordCount, rax, lCopyBytes, lCopy8Bytes);

        masm.jmp(lExit);

        /* Disjoint case */
        masm.bind(nooverlapTarget);
        generateDisjointByteCopy(crb, masm, aligned);

        masm.bind(lExit);
    }

    // Arguments:
    // aligned - true => Input and output aligned on a HeapWord == 8-byte boundary
    // ignored
    // name - stub name string
    //
    // Inputs:
    // cRarg0 - source array address
    // cRarg1 - destination array address
    // cRarg2 - element count, treated as ssizeT, can be zero
    //
    // If 'from' and/or 'to' are aligned on 4- or 2-byte boundaries, we
    // let the hardware handle it. The two or four words within dwords
    // or qwords that span cache line boundaries will still be loaded
    // and stored atomically.
    //
    @SuppressWarnings("unused")
    void generateDisjointShortCopy(CompilationResultBuilder crb, AMD64MacroAssembler masm, boolean aligned) {
        masm.align(crb.target.wordSize * 2);

        Label lCopyBytes = new Label();
        Label lCopy8Bytes = new Label();
        Label lCopy4Bytes = new Label();
        Label lCopy2Bytes = new Label();
        Label lExit = new Label();
        final Register from = rdi;  // source array address
        final Register to = rsi;  // destination array address
        final Register count = rdx;  // elements count
        final Register wordCount = rcx;
        final Register qwordCount = count;
        final Register endFrom = from; // source array end address
        final Register endTo = to;   // destination array end address
        // End pointers are inclusive, and if count is not zero they point
        // to the last unit copied: endTo[0] := endFrom[0]

        // 'from', 'to' and 'count' are now valid
        masm.movq(wordCount, count);
        masm.shrq(count, 2); // count => qwordCount

        // Copy from low to high addresses. Use 'to' as scratch.
        masm.leaq(endFrom, new AMD64Address(from, qwordCount, Stride.S8, -8));
        masm.leaq(endTo, new AMD64Address(to, qwordCount, Stride.S8, -8));
        masm.negq(qwordCount);
        masm.jmp(lCopyBytes);

        // Copy trailing qwords
        masm.bind(lCopy8Bytes);
        masm.movq(rax, new AMD64Address(endFrom, qwordCount, Stride.S8, 8));
        masm.movq(new AMD64Address(endTo, qwordCount, Stride.S8, 8), rax);
        masm.incrementq(qwordCount);
        masm.jcc(ConditionFlag.NotZero, lCopy8Bytes);

        // Original 'dest' is trashed, so we can't use it as a
        // base register for a possible trailing word copy

        // Check for and copy trailing dword
        masm.bind(lCopy4Bytes);
        masm.testl(wordCount, 2);
        masm.jccb(ConditionFlag.Zero, lCopy2Bytes);
        masm.movl(rax, new AMD64Address(endFrom, 8));
        masm.movl(new AMD64Address(endTo, 8), rax);

        masm.addq(endFrom, 4);
        masm.addq(endTo, 4);

        // Check for and copy trailing word
        masm.bind(lCopy2Bytes);
        masm.testl(wordCount, 1);
        masm.jcc(ConditionFlag.Zero, lExit);
        masm.movw(rax, new AMD64Address(endFrom, 8));
        masm.movw(new AMD64Address(endTo, 8), rax);

        masm.jmp(lExit);

        // Copy in multi-bytes chunks
        copyBytesForward(crb, masm, endFrom, endTo, qwordCount, rax, lCopyBytes, lCopy8Bytes);
        masm.jmp(lCopy4Bytes);

        masm.bind(lExit);
    }

    // Arguments:
    // aligned - true => Input and output aligned on a HeapWord == 8-byte boundary
    // ignored
    // name - stub name string
    //
    // Inputs:
    // cRarg0 - source array address
    // cRarg1 - destination array address
    // cRarg2 - element count, treated as ssizeT, can be zero
    //
    // If 'from' and/or 'to' are aligned on 4- or 2-byte boundaries, we
    // let the hardware handle it. The two or four words within dwords
    // or qwords that span cache line boundaries will still be loaded
    // and stored atomically.
    //
    void generateConjointShortCopy(CompilationResultBuilder crb, AMD64MacroAssembler masm, boolean aligned) {
        masm.align(crb.target.wordSize * 2);

        Label lCopyBytes = new Label();
        Label lCopy8Bytes = new Label();
        Label lCopy4Bytes = new Label();
        Label lExit = new Label();
        final Register from = rdi;  // source array address
        final Register to = rsi;  // destination array address
        final Register count = rdx;  // elements count
        final Register wordCount = rcx;
        final Register qwordCount = count;

        Label nooverlapTarget = new Label();
        arrayOverlapTest(masm, nooverlapTarget, Stride.S2);

        // 'from', 'to' and 'count' are now valid
        masm.movq(wordCount, count);
        masm.shrq(count, 2); // count => qwordCount

        // Copy from high to low addresses. Use 'to' as scratch.

        // Check for and copy trailing word
        masm.testl(wordCount, 1);
        masm.jccb(ConditionFlag.Zero, lCopy4Bytes);
        masm.movw(rax, new AMD64Address(from, wordCount, Stride.S2, -2));
        masm.movw(new AMD64Address(to, wordCount, Stride.S2, -2), rax);

        // Check for and copy trailing dword
        masm.bind(lCopy4Bytes);
        masm.testl(wordCount, 2);
        masm.jcc(ConditionFlag.Zero, lCopyBytes);
        masm.movl(rax, new AMD64Address(from, qwordCount, Stride.S8));
        masm.movl(new AMD64Address(to, qwordCount, Stride.S8), rax);
        masm.jmp(lCopyBytes);

        // Copy trailing qwords
        masm.bind(lCopy8Bytes);
        masm.movq(rax, new AMD64Address(from, qwordCount, Stride.S8, -8));
        masm.movq(new AMD64Address(to, qwordCount, Stride.S8, -8), rax);
        masm.decrementq(qwordCount);
        masm.jcc(ConditionFlag.NotZero, lCopy8Bytes);

        masm.jmp(lExit);

        // Copy in multi-bytes chunks
        copyBytesBackward(crb, masm, from, to, qwordCount, rax, lCopyBytes, lCopy8Bytes);

        masm.jmp(lExit);

        /* Disjoint case */
        masm.bind(nooverlapTarget);
        generateDisjointShortCopy(crb, masm, aligned);

        masm.bind(lExit);
    }

    // Arguments:
    // aligned - true => Input and output aligned on a HeapWord == 8-byte boundary
    // ignored
    // isOop - true => oop array, so generate store check code
    // name - stub name string
    //
    // Inputs:
    // cRarg0 - source array address
    // cRarg1 - destination array address
    // cRarg2 - element count, treated as ssizeT, can be zero
    //
    // If 'from' and/or 'to' are aligned on 4-byte boundaries, we let
    // the hardware handle it. The two dwords within qwords that span
    // cache line boundaries will still be loaded and stored atomicly.
    //
    @SuppressWarnings("unused")
    void generateDisjointIntOopCopy(CompilationResultBuilder crb, AMD64MacroAssembler masm, boolean aligned, boolean isOop) {
        masm.align(crb.target.wordSize * 2);

        Label lCopyBytes = new Label();
        Label lCopy8Bytes = new Label();
        Label lCopy4Bytes = new Label();
        Label lExit = new Label();
        final Register from = rdi;  // source array address
        final Register to = rsi;  // destination array address
        final Register count = rdx;  // elements count
        final Register dwordCount = rcx;
        final Register qwordCount = count;
        final Register endFrom = from; // source array end address
        final Register endTo = to;   // destination array end address
        // End pointers are inclusive, and if count is not zero they point
        // to the last unit copied: endTo[0] := endFrom[0]

        // 'from', 'to' and 'count' are now valid
        masm.movq(dwordCount, count);
        masm.shrq(count, 1); // count => qwordCount

        // Copy from low to high addresses. Use 'to' as scratch.
        masm.leaq(endFrom, new AMD64Address(from, qwordCount, Stride.S8, -8));
        masm.leaq(endTo, new AMD64Address(to, qwordCount, Stride.S8, -8));
        masm.negq(qwordCount);
        masm.jmp(lCopyBytes);

        // Copy trailing qwords
        masm.bind(lCopy8Bytes);
        masm.movq(rax, new AMD64Address(endFrom, qwordCount, Stride.S8, 8));
        masm.movq(new AMD64Address(endTo, qwordCount, Stride.S8, 8), rax);
        masm.incrementq(qwordCount);
        masm.jcc(ConditionFlag.NotZero, lCopy8Bytes);

        // Check for and copy trailing dword
        masm.bind(lCopy4Bytes);
        masm.testl(dwordCount, 1); // Only byte test since the value is 0 or 1
        masm.jccb(ConditionFlag.Zero, lExit);
        masm.movl(rax, new AMD64Address(endFrom, 8));
        masm.movl(new AMD64Address(endTo, 8), rax);

        masm.jmp(lExit);

        // Copy in multi-bytes chunks
        copyBytesForward(crb, masm, endFrom, endTo, qwordCount, rax, lCopyBytes, lCopy8Bytes);
        masm.jmp(lCopy4Bytes);

        masm.bind(lExit);
    }

    // Arguments:
    // aligned - true => Input and output aligned on a HeapWord == 8-byte boundary
    // ignored
    // isOop - true => oop array, so generate store check code
    // name - stub name string
    //
    // Inputs:
    // cRarg0 - source array address
    // cRarg1 - destination array address
    // cRarg2 - element count, treated as ssizeT, can be zero
    //
    // If 'from' and/or 'to' are aligned on 4-byte boundaries, we let
    // the hardware handle it. The two dwords within qwords that span
    // cache line boundaries will still be loaded and stored atomicly.
    //
    void generateConjointIntOopCopy(CompilationResultBuilder crb, AMD64MacroAssembler masm, boolean aligned, boolean isOop) {
        masm.align(crb.target.wordSize * 2);

        Label lCopyBytes = new Label();
        Label lCopy8Bytes = new Label();
        Label lExit = new Label();
        final Register from = rdi;  // source array address
        final Register to = rsi;  // destination array address
        final Register count = rdx;  // elements count
        final Register dwordCount = rcx;
        final Register qwordCount = count;

        Label nooverlapTarget = new Label();
        arrayOverlapTest(masm, nooverlapTarget, Stride.S4);

        // 'from', 'to' and 'count' are now valid
        masm.movq(dwordCount, count);
        masm.shrq(count, 1); // count => qwordCount

        // Copy from high to low addresses. Use 'to' as scratch.

        // Check for and copy trailing dword
        masm.testl(dwordCount, 1);
        masm.jcc(ConditionFlag.Zero, lCopyBytes);
        masm.movl(rax, new AMD64Address(from, dwordCount, Stride.S4, -4));
        masm.movl(new AMD64Address(to, dwordCount, Stride.S4, -4), rax);
        masm.jmp(lCopyBytes);

        // Copy trailing qwords
        masm.bind(lCopy8Bytes);
        masm.movq(rax, new AMD64Address(from, qwordCount, Stride.S8, -8));
        masm.movq(new AMD64Address(to, qwordCount, Stride.S8, -8), rax);
        masm.decrementq(qwordCount);
        masm.jcc(ConditionFlag.NotZero, lCopy8Bytes);

        masm.jmp(lExit);

        // Copy in multi-bytes chunks
        copyBytesBackward(crb, masm, from, to, qwordCount, rax, lCopyBytes, lCopy8Bytes);

        masm.jmp(lExit);

        /* Disjoint case */
        masm.bind(nooverlapTarget);
        generateDisjointIntOopCopy(crb, masm, aligned, isOop);

        masm.bind(lExit);
    }

    // Arguments:
    // aligned - true => Input and output aligned on a HeapWord boundary == 8 bytes
    // ignored
    // isOop - true => oop array, so generate store check code
    // name - stub name string
    //
    // Inputs:
    // cRarg0 - source array address
    // cRarg1 - destination array address
    // cRarg2 - element count, treated as ssizeT, can be zero
    //
    @SuppressWarnings("unused")
    void generateDisjointLongOopCopy(CompilationResultBuilder crb, AMD64MacroAssembler masm, boolean aligned, boolean isOop) {
        masm.align(crb.target.wordSize * 2);

        Label lCopyBytes = new Label();
        Label lCopy8Bytes = new Label();
        Label lExit = new Label();
        final Register from = rdi;  // source array address
        final Register to = rsi;  // destination array address
        final Register qwordCount = rdx;  // elements count
        final Register endFrom = from; // source array end address
        final Register endTo = rcx;  // destination array end address
        // End pointers are inclusive, and if count is not zero they point
        // to the last unit copied: endTo[0] := endFrom[0]

        // 'from', 'to' and 'qwordCount' are now valid

        // Copy from low to high addresses. Use 'to' as scratch.
        masm.leaq(endFrom, new AMD64Address(from, qwordCount, Stride.S8, -8));
        masm.leaq(endTo, new AMD64Address(to, qwordCount, Stride.S8, -8));
        masm.negq(qwordCount);
        masm.jmp(lCopyBytes);

        // Copy trailing qwords
        masm.bind(lCopy8Bytes);
        masm.movq(rax, new AMD64Address(endFrom, qwordCount, Stride.S8, 8));
        masm.movq(new AMD64Address(endTo, qwordCount, Stride.S8, 8), rax);
        masm.incrementq(qwordCount);
        masm.jcc(ConditionFlag.NotZero, lCopy8Bytes);

        masm.jmp(lExit);

        // Copy in multi-bytes chunks
        copyBytesForward(crb, masm, endFrom, endTo, qwordCount, rax, lCopyBytes, lCopy8Bytes);

        masm.bind(lExit);
    }

    // Arguments:
    // aligned - true => Input and output aligned on a HeapWord boundary == 8 bytes
    // ignored
    // isOop - true => oop array, so generate store check code
    // name - stub name string
    //
    // Inputs:
    // cRarg0 - source array address
    // cRarg1 - destination array address
    // cRarg2 - element count, treated as ssizeT, can be zero
    //
    void generateConjointLongOopCopy(CompilationResultBuilder crb, AMD64MacroAssembler masm, boolean aligned, boolean isOop) {
        masm.align(crb.target.wordSize * 2);

        Label lCopyBytes = new Label();
        Label lCopy8Bytes = new Label();
        Label lExit = new Label();
        final Register from = rdi;  // source array address
        final Register to = rsi;  // destination array address
        final Register qwordCount = rdx;  // elements count

        Label nooverlapTarget = new Label();
        arrayOverlapTest(masm, nooverlapTarget, Stride.S8);
        // 'from', 'to' and 'qwordCount' are now valid

        masm.jmp(lCopyBytes);

        // Copy trailing qwords
        masm.bind(lCopy8Bytes);
        masm.movq(rax, new AMD64Address(from, qwordCount, Stride.S8, -8));
        masm.movq(new AMD64Address(to, qwordCount, Stride.S8, -8), rax);
        masm.decrementq(qwordCount);
        masm.jcc(ConditionFlag.NotZero, lCopy8Bytes);

        masm.jmp(lExit);

        // Copy in multi-bytes chunks
        copyBytesBackward(crb, masm, from, to, qwordCount, rax, lCopyBytes, lCopy8Bytes);

        masm.jmp(lExit);

        /* Disjoint case */
        masm.bind(nooverlapTarget);
        generateDisjointLongOopCopy(crb, masm, aligned, isOop);

        masm.bind(lExit);
    }

    void arrayOverlapTest(AMD64MacroAssembler masm, Label noOverlapTarget, Stride sf) {
        final Register from = rdi;
        final Register to = rsi;
        final Register count = rdx;
        final Register endFrom = rax;

        masm.cmpq(to, from);
        masm.leaq(endFrom, new AMD64Address(from, count, sf, 0));

        masm.jcc(ConditionFlag.BelowEqual, noOverlapTarget);
        masm.cmpq(to, endFrom);
        masm.jcc(ConditionFlag.AboveEqual, noOverlapTarget);
    }

    /**
     * Currently disjoint means that copyForwards can be used. This means either:
     *
     * <ul>
     * <li>src and dst are disjoint</li>
     * <li>from >= to, so copyForwards can be used</li>
     * </ul>
     */
    private void validateDisjoint(CompilationResultBuilder crb, AMD64MacroAssembler masm) {
        Label assumptionsValidated = new Label();

        final Register from = rdi;  // source array address
        final Register to = rsi;  // destination array address
        final Register count = rdx;  // elements count
        // temporarily using register to store endFrom
        final Register endFrom = rax;

        // computing ends
        masm.leaq(endFrom, new AMD64Address(from, count, Stride.fromInt(elementByteSize), 0));

        // compare beginnings
        masm.cmpq(from, to);
        masm.jcc(ConditionFlag.AboveEqual, assumptionsValidated);

        // fall-through: to is higher - must be disjoint to copy forwards
        masm.cmpq(endFrom, to);
        masm.jcc(ConditionFlag.BelowEqual, assumptionsValidated);
        crb.blockComment("[UNEXPECTED RAW COPY OVERLAP]");
        masm.illegal();

        // done: no problem found
        masm.bind(assumptionsValidated);

    }

    @Override
    public void emitCode(CompilationResultBuilder crb, AMD64MacroAssembler masm) {
        // We have no implementations that actually use the aligned flag.
        boolean aligned = false;
        // We don't deal with oop copies yet.
        boolean isOop = false;

        if (disjoint) {
            if (Assertions.detailedAssertionsEnabled(crb.getOptions())) {
                validateDisjoint(crb, masm);
            }
            switch (elementByteSize) {
                case Byte.BYTES:
                    generateDisjointByteCopy(crb, masm, aligned);
                    break;
                case Short.BYTES:
                    generateDisjointShortCopy(crb, masm, aligned);
                    break;
                case Integer.BYTES:
                    generateDisjointIntOopCopy(crb, masm, aligned, isOop);
                    break;
                case Long.BYTES:
                    generateDisjointLongOopCopy(crb, masm, aligned, isOop);
                    break;
                default:
                    GraalError.shouldNotReachHere("no arraycopy stub for " + elementByteSize + " bytes, disjoint " + disjoint); // ExcludeFromJacocoGeneratedReport
            }
        } else {
            switch (elementByteSize) {
                case Byte.BYTES:
                    generateConjointByteCopy(crb, masm, aligned);
                    break;
                case Short.BYTES:
                    generateConjointShortCopy(crb, masm, aligned);
                    break;
                case Integer.BYTES:
                    generateConjointIntOopCopy(crb, masm, aligned, isOop);
                    break;
                case Long.BYTES:
                    generateConjointLongOopCopy(crb, masm, aligned, isOop);
                    break;
                default:
                    GraalError.shouldNotReachHere("no arraycopy stub for " + elementByteSize + " bytes, disjoint " + disjoint); // ExcludeFromJacocoGeneratedReport
            }
        }
    }
}
