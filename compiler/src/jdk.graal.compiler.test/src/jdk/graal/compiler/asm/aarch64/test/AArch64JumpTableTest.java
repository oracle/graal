/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
 * Copyright (c) 2026, IBM Inc. All rights reserved.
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
package jdk.graal.compiler.asm.aarch64.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.EnumSet;

import org.junit.Test;

import jdk.graal.compiler.asm.Label;
import jdk.graal.compiler.asm.aarch64.AArch64MacroAssembler;
import jdk.graal.compiler.asm.aarch64.AArch64MacroAssembler.JumpTableOutOfBoundsException;
import jdk.graal.compiler.core.aarch64.test.AArch64TestMacroAssembler;
import jdk.graal.compiler.core.common.PermanentBailoutException;
import jdk.graal.compiler.test.GraalTest;
import jdk.vm.ci.aarch64.AArch64;
import jdk.vm.ci.code.TargetDescription;

public class AArch64JumpTableTest extends GraalTest {
    private static final int ADR_LIMIT = 1 << 20;
    private static final int FAR_LIMIT = 0x10ff000; // First aligned offset beyond the ADR + ADD range.
    private static final int INSTRUCTION_SIZE = Integer.BYTES;

    private static AArch64TestMacroAssembler newAssembler() {
        AArch64 arch = new AArch64(EnumSet.of(AArch64.CPUFeature.FP));
        return new AArch64TestMacroAssembler(new TargetDescription(arch, true, 16, 4096, true));
    }

    private static Label emitAddressAndPad(AArch64MacroAssembler masm, int displacement, int instructionCount) {
        // Place the ADR at a nonzero PC so that an absolute code offset cannot pass the test.
        masm.nop();
        int start = masm.position();
        Label table = new Label();
        masm.loadJumpTableAddress(AArch64.r3, table);
        assertEquals(start + instructionCount * INSTRUCTION_SIZE, masm.position());
        while (masm.position() < start + displacement) {
            masm.nop();
        }
        return table;
    }

    private static int decodeAdr(int instruction) {
        // Match ADR (not ADRP) to x3; leave both immediate fields unmasked.
        assertEquals(0x10000003, instruction & 0x9f00001f);
        int immediate = ((instruction >>> 5) & 0x7ffff) << 2 | ((instruction >>> 29) & 3);
        return (immediate << 11) >> 11;
    }

    private static int decodeShiftedAdd(int instruction) {
        // Match a 64-bit ADD immediate with both operands x3 and a shift of 12.
        assertEquals(0x91400063, instruction & 0xffc003ff);
        return ((instruction >>> 10) & 0xfff) << 12;
    }

    @Test
    public void testShortAddress() {
        AArch64MacroAssembler masm = newAssembler();
        Label table = emitAddressAndPad(masm, ADR_LIMIT - INSTRUCTION_SIZE, 1);
        masm.bind(table);
        assertEquals(table.position() - INSTRUCTION_SIZE, decodeAdr(masm.getInt(INSTRUCTION_SIZE)));
        assertEquals(table.position(), masm.position());
    }

    @Test
    public void testFarAddressAfterRetry() {
        AArch64MacroAssembler masm = newAssembler();
        Label shortTable = emitAddressAndPad(masm, ADR_LIMIT, 1);
        assertThrows(JumpTableOutOfBoundsException.class, () -> masm.bind(shortTable));

        masm.setUseFarJumpTableAddresses();
        for (int displacement : new int[]{ADR_LIMIT, 1 << 24, FAR_LIMIT - INSTRUCTION_SIZE}) {
            masm.reset();
            Label table = emitAddressAndPad(masm, displacement, 2);
            masm.bind(table);
            int low = decodeAdr(masm.getInt(INSTRUCTION_SIZE));
            int high = decodeShiftedAdd(masm.getInt(2 * INSTRUCTION_SIZE));
            assertEquals(table.position() - INSTRUCTION_SIZE, high + low);
            assertEquals(table.position(), masm.position());
        }
    }

    @Test
    public void testFarAddressOutOfRange() {
        AArch64MacroAssembler masm = newAssembler();
        masm.setUseFarJumpTableAddresses();
        Label table = emitAddressAndPad(masm, FAR_LIMIT, 2);
        assertThrows(PermanentBailoutException.class, () -> masm.bind(table));
    }
}
