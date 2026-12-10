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

package jdk.graal.compiler.asm.aarch64.test;

import static org.junit.Assert.assertArrayEquals;

import java.util.EnumSet;

import org.junit.Test;

import jdk.graal.compiler.asm.aarch64.AArch64Assembler.ShiftType;
import jdk.graal.compiler.core.aarch64.test.AArch64TestMacroAssembler;
import jdk.graal.compiler.test.GraalTest;
import jdk.vm.ci.aarch64.AArch64;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.code.TargetDescription;

public class AArch64AddSubImmediateTest extends GraalTest {

    private static final Register SRC = AArch64.r10;
    private static final Register SCRATCH = AArch64.r12;
    private final TargetDescription target = new TargetDescription(new AArch64(EnumSet.of(AArch64.CPUFeature.FP)), true, 16, 4096, true);

    @Test
    public void testSignedImmediate() {
        for (int size : new int[]{32, 64}) {
            for (Register dst : new Register[]{SRC, AArch64.r11}) {
                AArch64TestMacroAssembler masm = new AArch64TestMacroAssembler(target);
                TestProtectedAssembler asm = new TestProtectedAssembler(target);

                masm.add(size, dst, SRC, 17, SCRATCH);
                asm.add(size, dst, SRC, 17);
                masm.add(size, dst, SRC, -17, SCRATCH);
                asm.sub(size, dst, SRC, 17);
                masm.sub(size, dst, SRC, 17, SCRATCH);
                asm.sub(size, dst, SRC, 17);
                masm.sub(size, dst, SRC, -17, SCRATCH);
                asm.add(size, dst, SRC, 17);

                assertArrayEquals("size=" + size + ", dst=" + dst, asm.close(true), masm.close(true));
            }
        }
    }

    @Test
    public void testMinValue() {
        for (int size : new int[]{32, 64}) {
            for (Register dst : new Register[]{SRC, AArch64.r11}) {
                AArch64TestMacroAssembler masm = new AArch64TestMacroAssembler(target);
                TestProtectedAssembler asm = new TestProtectedAssembler(target);
                Register temp = dst.equals(SRC) ? SCRATCH : dst;

                masm.add(size, dst, SRC, Integer.MIN_VALUE, SCRATCH);
                asm.orr(size, temp, AArch64.zr, Integer.MIN_VALUE);
                asm.add(size, dst, SRC, temp, ShiftType.LSL, 0);
                masm.sub(size, dst, SRC, Integer.MIN_VALUE, SCRATCH);
                asm.orr(size, temp, AArch64.zr, Integer.MIN_VALUE);
                asm.sub(size, dst, SRC, temp, ShiftType.LSL, 0);

                assertArrayEquals("size=" + size + ", dst=" + dst, asm.close(true), masm.close(true));
            }
        }
    }
}
