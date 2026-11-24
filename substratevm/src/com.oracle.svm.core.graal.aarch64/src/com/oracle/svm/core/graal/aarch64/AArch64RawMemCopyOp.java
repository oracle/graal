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
package com.oracle.svm.core.graal.aarch64;

import static jdk.vm.ci.code.ValueUtil.asRegister;
import static jdk.graal.compiler.asm.aarch64.AArch64Address.createBaseRegisterOnlyAddress;
import static jdk.graal.compiler.asm.aarch64.AArch64Address.createImmediateAddress;
import static jdk.graal.compiler.asm.aarch64.AArch64Address.createPairBaseRegisterOnlyAddress;
import static jdk.graal.compiler.asm.aarch64.AArch64Address.AddressingMode.IMMEDIATE_PAIR_SIGNED_SCALED;
import static jdk.graal.compiler.asm.aarch64.AArch64Address.AddressingMode.IMMEDIATE_PRE_INDEXED;
import static jdk.graal.compiler.asm.aarch64.AArch64Address.AddressingMode.IMMEDIATE_SIGNED_UNSCALED;
import static jdk.graal.compiler.lir.LIRInstruction.OperandFlag.REG;

import jdk.graal.compiler.asm.Label;
import jdk.graal.compiler.asm.aarch64.AArch64Assembler;
import jdk.graal.compiler.asm.aarch64.AArch64MacroAssembler;
import jdk.graal.compiler.core.common.LIRKind;
import jdk.graal.compiler.debug.Assertions;
import jdk.graal.compiler.lir.LIRInstructionClass;
import jdk.graal.compiler.lir.aarch64.AArch64LIRInstruction;
import jdk.graal.compiler.lir.asm.CompilationResultBuilder;
import jdk.graal.compiler.lir.gen.LIRGeneratorTool;

import jdk.vm.ci.aarch64.AArch64Kind;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.meta.AllocatableValue;
import jdk.vm.ci.meta.Value;

/**
 * Primitive array copy stubs ported from HotSpot's stubGenerator_aarch64.cpp for small sizes and
 * https://github.com/ARM-software/optimized-routines/blob/master/string/aarch64/memcpy-advsimd.S
 * for large sizes. Used in a number of scenarios where it is necessary to copy raw memory (e.g.,
 * when copying the data of a primitive array). Guarantees to always use the largest-possible data
 * type for each individual read and write operation (see examples in
 * {@link com.oracle.svm.core.graal.copying.RawMemCopyNode}).
 */
public class AArch64RawMemCopyOp extends AArch64LIRInstruction {
    public static final LIRInstructionClass<AArch64RawMemCopyOp> TYPE = LIRInstructionClass.create(AArch64RawMemCopyOp.class);

    static final int NUM_GP_TEMPS = 6;
    static final int NUM_FP_TEMPS = 8;

    final int elementByteSize;
    final boolean disjoint;

    @Alive({REG}) AllocatableValue source;
    @Alive({REG}) AllocatableValue target;
    @Alive({REG}) AllocatableValue length;

    @Temp({REG}) AllocatableValue[] gpTemps;
    @Temp({REG}) AllocatableValue[] fpTemps;

    AArch64RawMemCopyOp(boolean disjoint, int elementByteSize, AllocatableValue sourceReg, AllocatableValue targetReg, AllocatableValue lengthReg, AllocatableValue[] gpTemps,
                    AllocatableValue[] fpTemps) {
        super(TYPE);
        assert gpTemps.length == NUM_GP_TEMPS;
        assert fpTemps.length == NUM_FP_TEMPS;

        this.elementByteSize = elementByteSize;
        this.disjoint = disjoint;
        this.source = sourceReg;
        this.target = targetReg;
        this.length = lengthReg;
        this.gpTemps = gpTemps;
        this.fpTemps = fpTemps;
    }

    public static AArch64LIRInstruction create(boolean disjoint, int elementByteSize, LIRGeneratorTool tool, Value source, Value target, Value length) {
        AllocatableValue[] gpTemps = new AllocatableValue[NUM_GP_TEMPS];
        AllocatableValue[] fpTemps = new AllocatableValue[NUM_FP_TEMPS];
        for (int i = 0; i < NUM_GP_TEMPS; i++) {
            gpTemps[i] = tool.newVariable(LIRKind.value(AArch64Kind.QWORD));
        }
        for (int i = 0; i < NUM_FP_TEMPS; i++) {
            fpTemps[i] = tool.newVariable(LIRKind.value(AArch64Kind.DOUBLE));
        }

        return new AArch64RawMemCopyOp(disjoint, elementByteSize, tool.asAllocatable(source), tool.asAllocatable(target), tool.asAllocatable(length), gpTemps, fpTemps);
    }

    @Override
    public void emitCode(CompilationResultBuilder crb, AArch64MacroAssembler masm) {
        Register srcStart = asRegister(source);
        Register dstStart = asRegister(target);
        Register elementCount = asRegister(length);

        Register fpReg1 = asRegister(fpTemps[0]);
        Register fpReg2 = asRegister(fpTemps[1]);
        Register fpReg3 = asRegister(fpTemps[2]);
        Register fpReg4 = asRegister(fpTemps[3]);
        Register fpReg5 = asRegister(fpTemps[4]);
        Register fpReg6 = asRegister(fpTemps[5]);
        Register fpReg7 = asRegister(fpTemps[6]);
        Register fpReg8 = asRegister(fpTemps[7]);

        Register gpReg1 = asRegister(gpTemps[0]);
        Register gpReg2 = asRegister(gpTemps[1]);
        Register gpReg3 = asRegister(gpTemps[2]);
        Register gpReg4 = asRegister(gpTemps[3]);

        Register dstEnd = asRegister(gpTemps[4]);
        Register srcEnd = asRegister(gpTemps[5]);

        Label done = new Label();
        Label copy0To3 = new Label();
        Label copy0To7 = new Label();
        Label copy0To16 = new Label();
        Label copy17To32 = new Label();
        Label copy65To96Continued = new Label();
        Label copy65To128 = new Label();
        Label copyBig = new Label();

        int log2ElementByteSize = AArch64Assembler.getLog2TransferSize(elementByteSize * Byte.SIZE);
        // calculating byte length and ends of src and dst.
        if (log2ElementByteSize != 0) {
            masm.lsl(64, gpReg1, elementCount, log2ElementByteSize);
            masm.add(64, srcEnd, srcStart, gpReg1);
            masm.add(64, dstEnd, dstStart, gpReg1);
        } else {
            masm.add(64, srcEnd, srcStart, elementCount);
            masm.add(64, dstEnd, dstStart, elementCount);
        }

        if (Assertions.detailedAssertionsEnabled(crb.getOptions()) && disjoint) {
            validateDisjoint(crb, masm, srcStart, srcEnd, dstStart);
        }

        /* Determining size range for copy. */

        masm.compare(64, elementCount, 128 / elementByteSize);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.HI, copyBig);

        masm.compare(64, elementCount, 16 / elementByteSize);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.LS, copy0To16);

        masm.compare(64, elementCount, 64 / elementByteSize);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.HI, copy65To128);

        masm.compare(64, elementCount, 32 / elementByteSize);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.LS, copy17To32);

        /*
         * In general for small byte sizes, the strategy is to perform two sets of memory access:
         * one from the beginning, and another from the end. Even if there is some overlap, this
         * guarantees the entire region will be covered. In addition, all loads are performed before
         * all stores, so no consideration needs to be made on whether the regions are disjoint or
         * not. Finally, because there are very few memory accesses, we assume it is not worthwhile
         * to use aligned memory accesses.
         *
         * The copying code for sizes 0-96 bytes is directly taken from HotSpot.
         */

        // fall-through
        /* #### 33..64 bytes #### */

        // loads first
        masm.fldp(128, fpReg1, fpReg2, createPairBaseRegisterOnlyAddress(128, srcStart));
        masm.fldp(128, fpReg3, fpReg4, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcEnd, -32));

        // stores afterwards
        masm.fstp(128, fpReg1, fpReg2, createPairBaseRegisterOnlyAddress(128, dstStart));
        masm.fstp(128, fpReg3, fpReg4, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstEnd, -32));

        masm.jmp(done);

        masm.align(16);
        /* #### 17..32 bytes #### */
        masm.bind(copy17To32);

        /*
         * Note: while it is also valid to use floating point memory operations here, and both are
         * probably equivalent, I think there is a slight chance for better throughput for the gp
         * operations (via _maybe_ using smaller physical registers).
         */

        // loads first
        masm.ldp(64, gpReg1, gpReg2, createPairBaseRegisterOnlyAddress(64, srcStart));
        masm.ldp(64, gpReg3, gpReg4, createImmediateAddress(64, IMMEDIATE_PAIR_SIGNED_SCALED, srcEnd, -16));

        // stores afterwards
        masm.stp(64, gpReg1, gpReg2, createPairBaseRegisterOnlyAddress(64, dstStart));
        masm.stp(64, gpReg3, gpReg4, createImmediateAddress(64, IMMEDIATE_PAIR_SIGNED_SCALED, dstEnd, -16));

        masm.jmp(done);

        masm.align(16);
        /* #### 65..128 bytes #### */
        masm.bind(copy65To128);

        // loads first
        masm.fldp(128, fpReg1, fpReg2, createPairBaseRegisterOnlyAddress(128, srcStart));
        masm.fldp(128, fpReg3, fpReg4, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcStart, 32));

        masm.compare(64, elementCount, 96 / elementByteSize);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.LS, copy65To96Continued);
        // fall-through
        /* #### 97..128 bytes #### */

        masm.fldp(128, fpReg5, fpReg6, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcEnd, -64));
        masm.fldp(128, fpReg7, fpReg8, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcEnd, -32));

        // stores afterwards
        masm.fstp(128, fpReg1, fpReg2, createPairBaseRegisterOnlyAddress(128, dstStart));
        masm.fstp(128, fpReg3, fpReg4, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstStart, 32));
        masm.fstp(128, fpReg5, fpReg6, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstEnd, -64));
        masm.fstp(128, fpReg7, fpReg8, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstEnd, -32));

        masm.jmp(done);

        masm.align(16);
        masm.bind(copy65To96Continued);
        /*
         * From HotSpot:
         *
         * Unaligned pointers can be an issue for copying. The issue has more chances to happen when
         * granularity of data is less than 4 (sizeof(jint)). Pointers for arrays of jint are at
         * least 4 byte aligned. Pointers for arrays of jlong are 8 byte aligned. The most
         * performance drop has been seen for the range 65-80 bytes. For such cases using the pair
         * of 64-bit ldp/stp instead of the third pair of 128-bit ldp/stp fixes the performance
         * issue.
         */
        if (elementByteSize < Integer.BYTES) {
            Label copy81To96 = new Label();
            masm.compare(64, elementCount, 80 / elementByteSize);
            masm.branchConditionally(AArch64Assembler.ConditionFlag.HI, copy81To96);
            // if size <= 80, then use a gp ldp to load the remaining bytes
            masm.ldp(64, gpReg1, gpReg2, createImmediateAddress(64, IMMEDIATE_PAIR_SIGNED_SCALED, srcEnd, -16));

            // stores afterwards
            masm.fstp(128, fpReg1, fpReg2, createPairBaseRegisterOnlyAddress(128, dstStart));
            masm.fstp(128, fpReg3, fpReg4, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstStart, 32));
            masm.stp(64, gpReg1, gpReg2, createImmediateAddress(64, IMMEDIATE_PAIR_SIGNED_SCALED, dstEnd, -16));

            masm.jmp(done);

            masm.bind(copy81To96);
        }
        masm.fldp(128, fpReg5, fpReg6, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcEnd, -32));

        // stores afterwards
        masm.fstp(128, fpReg1, fpReg2, createPairBaseRegisterOnlyAddress(128, dstStart));
        masm.fstp(128, fpReg3, fpReg4, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstStart, 32));
        masm.fstp(128, fpReg5, fpReg6, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstEnd, -32));

        masm.jmp(done);

        masm.align(16);
        /* #### 0..16 bytes #### */
        masm.bind(copy0To16);
        masm.compare(64, elementCount, 8 / elementByteSize);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.LO, copy0To7);

        /* #### 8..16 bytes #### */
        // loads first
        masm.ldr(64, gpReg1, createBaseRegisterOnlyAddress(64, srcStart));
        masm.ldr(64, gpReg2, createImmediateAddress(64, IMMEDIATE_SIGNED_UNSCALED, srcEnd, -8));

        // stores afterwards
        masm.str(64, gpReg1, createBaseRegisterOnlyAddress(64, dstStart));
        masm.str(64, gpReg2, createImmediateAddress(64, IMMEDIATE_SIGNED_UNSCALED, dstEnd, -8));

        masm.jmp(done);

        if (elementByteSize < 8) {
            masm.align(16);
            /* #### 0..7 bytes #### */
            masm.bind(copy0To7);
            /*
             * Checking if less than 4 bytes. Note that we are using the element size to simplify
             * the calculation.
             */
            masm.tbz(elementCount, 2 - log2ElementByteSize, copy0To3);

            /* #### 4..7 bytes #### */

            // loads first
            masm.ldr(32, gpReg1, createBaseRegisterOnlyAddress(32, srcStart));
            masm.ldr(32, gpReg2, createImmediateAddress(32, IMMEDIATE_SIGNED_UNSCALED, srcEnd, -4));

            // stores afterwards
            masm.str(32, gpReg1, createBaseRegisterOnlyAddress(32, dstStart));
            masm.str(32, gpReg2, createImmediateAddress(32, IMMEDIATE_SIGNED_UNSCALED, dstEnd, -4));
            masm.jmp(done);

            if (elementByteSize < 4) {
                masm.align(16);
                /* #### 0..3 bytes #### */
                masm.bind(copy0To3);
                // if count == 0, then branch to end
                masm.cbz(32, elementCount, done);
                if (elementByteSize == 2) {
                    // elementCount must be 1 (only valid option within [1,3] bytes).
                    masm.ldr(16, gpReg1, createBaseRegisterOnlyAddress(16, srcStart));
                    masm.str(16, gpReg1, createBaseRegisterOnlyAddress(16, dstStart));

                    masm.jmp(done);
                } else {
                    assert elementByteSize == 1;

                    /*
                     * HotSpot uses 3 byte-sized copies to handle this case. However, because we
                     * must always copy with the largest size possible, we must use a two byte copy
                     * if possible. Since at this point 1 <= count <= 3 we can check count >= 2 by
                     * looking at bit index 1 of element count.
                     */

                    // load last byte first.
                    masm.ldr(8, gpReg1, createImmediateAddress(8, IMMEDIATE_SIGNED_UNSCALED, srcEnd, -1));

                    // check if count is 1
                    Label copyOne = new Label();
                    masm.tbz(elementCount, 1, copyOne);

                    // count is >= 2 bytes: copy the first 2 bytes with 2-byte mem ops.
                    masm.ldr(16, gpReg2, createBaseRegisterOnlyAddress(16, srcStart));
                    masm.str(16, gpReg2, createBaseRegisterOnlyAddress(16, dstStart));

                    masm.bind(copyOne);

                    /*
                     * Store the last byte. Note when count == 2 this will cause the last byte to be
                     * stored twice; however, that will not be noticeable.
                     */
                    masm.str(8, gpReg1, createImmediateAddress(8, IMMEDIATE_SIGNED_UNSCALED, dstEnd, -1));

                    masm.jmp(done);
                }
            }
        }

        masm.align(16);
        /* #### > 96 bytes #### */
        masm.bind(copyBig);

        /*
         * For large copies I am using Arm's optimized copy routines found in
         * https://github.com/ARM-software/optimized-routines/blob/master/string/aarch64/memcpy-
         * advsimd.S The general process is to first do an unaligned 16-byte access, and then do
         * aligned 16-byte accesses in pipelined loop of 64 bytes until the last 64 bytes, which are
         * also accessed via unaligned mem ops.
         */
        Register[] gpRegs = {gpReg1, gpReg2, gpReg3, gpReg4};
        Register[] fpRegs = {fpReg1, fpReg2, fpReg3, fpReg4, fpReg5, fpReg6};
        if (disjoint) {
            /*
             * In the disjoint case, copy forwards can always be used.
             */
            copyForwards(masm, srcStart, srcEnd, dstStart, dstEnd, gpRegs, fpRegs);
        } else {
            /*
             * In the conjoint case since there is potentially overlap the direction of the copy is
             * dependent on the order of the source and target.
             */
            // Determine whether to copy forward or backwards
            Label doCopyForwards = new Label();

            // copy forwards if srcStart >= dstStart
            masm.cmp(64, srcStart, dstStart);
            masm.branchConditionally(AArch64Assembler.ConditionFlag.HS, doCopyForwards);

            // fall-through: dst is higher
            // if there is no overlap, then also copy forwards
            masm.cmp(64, srcEnd, dstStart);
            masm.branchConditionally(AArch64Assembler.ConditionFlag.LS, doCopyForwards);

            /* Copy backwards. */
            copyBackwards(masm, srcStart, srcEnd, dstStart, dstEnd, gpRegs, fpRegs);
            masm.jmp(done);

            /* Copy forwards. */
            masm.bind(doCopyForwards);
            copyForwards(masm, srcStart, srcEnd, dstStart, dstEnd, gpRegs, fpRegs);
        }

        masm.align(16);
        /* The following copy sizes are only possible with an elementCount of 0. */
        if (elementByteSize >= 8) {
            masm.bind(copy0To7);
        }
        if (elementByteSize >= 4) {
            masm.bind(copy0To3);
        }

        // finished
        masm.bind(done);
    }

    /**
     * This method is copied from
     * https://github.com/ARM-software/optimized-routines/blob/6798b507248ad22a289d40668848fc49b2ca5c29/string/aarch64/memcpy-advsimd.S#L139.
     */
    private static void copyForwards(AArch64MacroAssembler masm, Register srcStart, Register srcEnd, Register dstStart, Register dstEnd, Register[] gpRegs, Register[] fpRegs) {
        Register tmp1 = gpRegs[0];
        Register srcLoop = gpRegs[1];
        Register dstLoop = gpRegs[2];
        Register count = gpRegs[3];

        Register fpA = fpRegs[0];
        Register fpB = fpRegs[1];
        Register fpC = fpRegs[2];
        Register fpD = fpRegs[3];
        Register fpE = fpRegs[4];
        Register fpF = fpRegs[5];

        Label loop64 = new Label();
        Label copy64FromEnd = new Label();

        // head
        masm.sub(64, count, dstEnd, dstStart);
        masm.fldr(128, fpD, createBaseRegisterOnlyAddress(128, srcStart));
        masm.and(64, tmp1, srcStart, 0xFL);
        masm.bic(64, srcLoop, srcStart, 0xFL);
        masm.sub(64, dstLoop, dstStart, tmp1);
        masm.add(64, count, count, tmp1);
        masm.fldp(128, fpA, fpB, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcLoop, 16));
        masm.fstr(128, fpD, createBaseRegisterOnlyAddress(128, dstStart));
        masm.fldp(128, fpC, fpD, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcLoop, 48));
        masm.subs(64, count, count, 128 + 16);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.LS, copy64FromEnd);

        // loop
        masm.bind(loop64);
        masm.fstp(128, fpA, fpB, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstLoop, 16));
        masm.fldp(128, fpA, fpB, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcLoop, 80));
        masm.fstp(128, fpC, fpD, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstLoop, 48));
        masm.fldp(128, fpC, fpD, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcLoop, 112));
        masm.add(64, srcLoop, srcLoop, 64);
        masm.add(64, dstLoop, dstLoop, 64);
        masm.subs(64, count, count, 64);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.HI, loop64);

        // tail
        masm.bind(copy64FromEnd);
        masm.fldp(128, fpE, fpF, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcEnd, -64));
        masm.fstp(128, fpA, fpB, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstLoop, 16));
        masm.fldp(128, fpA, fpB, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcEnd, -32));
        masm.fstp(128, fpC, fpD, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstLoop, 48));
        masm.fstp(128, fpE, fpF, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstEnd, -64));
        masm.fstp(128, fpA, fpB, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstEnd, -32));
    }

    /**
     * This method is copied from
     * https://github.com/ARM-software/optimized-routines/blob/6798b507248ad22a289d40668848fc49b2ca5c29/string/aarch64/memcpy-advsimd.S#L172.
     */
    private static void copyBackwards(AArch64MacroAssembler masm, Register srcStart, Register srcEnd, Register dstStart, Register dstEnd, Register[] gpRegs, Register[] fpRegs) {
        Register tmp1 = gpRegs[0];
        Register srcLoop = gpRegs[1];
        Register dstLoop = gpRegs[2];
        Register count = gpRegs[3];

        Register fpA = fpRegs[0];
        Register fpB = fpRegs[1];
        Register fpC = fpRegs[2];
        Register fpD = fpRegs[3];
        Register fpE = fpRegs[4];
        Register fpF = fpRegs[5];

        Label loop64Backwards = new Label();
        Label copy64FromStart = new Label();

        // head
        masm.sub(64, count, dstEnd, dstStart);
        masm.fldr(128, fpD, createImmediateAddress(128, IMMEDIATE_SIGNED_UNSCALED, srcEnd, -16));
        masm.and(64, tmp1, srcEnd, 0xFL);
        masm.bic(64, srcLoop, srcEnd, 0xFL);
        masm.sub(64, count, count, tmp1);
        masm.fldp(128, fpA, fpB, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcLoop, -32));
        masm.fstr(128, fpD, createImmediateAddress(128, IMMEDIATE_SIGNED_UNSCALED, dstEnd, -16));
        masm.fldp(128, fpC, fpD, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcLoop, -64));
        masm.sub(64, dstLoop, dstEnd, tmp1);
        masm.subs(64, count, count, 128);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.LS, copy64FromStart);

        // loop
        masm.bind(loop64Backwards);
        masm.fstr(128, fpB, createImmediateAddress(128, IMMEDIATE_SIGNED_UNSCALED, dstLoop, -16));
        masm.fstr(128, fpA, createImmediateAddress(128, IMMEDIATE_SIGNED_UNSCALED, dstLoop, -32));
        masm.fldp(128, fpA, fpB, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcLoop, -96));
        masm.fstr(128, fpD, createImmediateAddress(128, IMMEDIATE_SIGNED_UNSCALED, dstLoop, -48));
        masm.fstr(128, fpC, createImmediateAddress(128, IMMEDIATE_PRE_INDEXED, dstLoop, -64));
        masm.fldp(128, fpC, fpD, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcLoop, -128));
        masm.sub(64, srcLoop, srcLoop, 64);
        masm.subs(64, count, count, 64);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.HI, loop64Backwards);

        // tail
        masm.bind(copy64FromStart);
        masm.fldp(128, fpE, fpF, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, srcStart, 32));
        masm.fstp(128, fpA, fpB, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstLoop, -32));
        masm.fldp(128, fpA, fpB, createPairBaseRegisterOnlyAddress(128, srcStart));
        masm.fstp(128, fpC, fpD, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstLoop, -64));
        masm.fstp(128, fpE, fpF, createImmediateAddress(128, IMMEDIATE_PAIR_SIGNED_SCALED, dstStart, 32));
        masm.fstp(128, fpA, fpB, createPairBaseRegisterOnlyAddress(128, dstStart));
    }

    /**
     * Currently disjoint means that copyForwards can be used. This means either:
     *
     * <ul>
     * <li>src and dst are disjoint</li>
     * <li>srcStart >= dstStart, so copyForwards can be used</li>
     * </ul>
     */
    private static void validateDisjoint(CompilationResultBuilder crb, AArch64MacroAssembler masm, Register srcStart, Register srcEnd, Register dstStart) {

        Label assumptionsValidated = new Label();

        // compare beginnings
        masm.cmp(64, srcStart, dstStart);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.HS, assumptionsValidated);

        // fall-through: dst is higher - must be disjoint to copy forwards
        masm.cmp(64, srcEnd, dstStart);
        masm.branchConditionally(AArch64Assembler.ConditionFlag.LS, assumptionsValidated);
        crb.blockComment("[UNEXPECTED RAW COPY OVERLAP]");
        masm.illegal();

        // done: no problem found
        masm.bind(assumptionsValidated);
    }

}
