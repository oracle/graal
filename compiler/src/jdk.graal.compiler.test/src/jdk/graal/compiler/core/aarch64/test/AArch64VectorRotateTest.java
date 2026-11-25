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

package jdk.graal.compiler.core.aarch64.test;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.test.AddModules;
import jdk.graal.compiler.vector.architecture.VectorArchitecture;
import jdk.graal.compiler.vector.architecture.VectorLoweringProvider;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.VectorOperators;
import jdk.vm.ci.meta.JavaKind;

@AddModules("jdk.incubator.vector")
public class AArch64VectorRotateTest extends AArch64MatchRuleTest {
    private static final long[] INPUT = {0x0123_4567_89ab_cdefL, 0x8000_0000_0000_0001L};

    @Before
    public void checkVectorShifts() {
        VectorArchitecture arch = ((VectorLoweringProvider) getProviders().getLowerer()).getVectorArchitecture();
        Assume.assumeTrue(arch.getSupportedVectorShiftWithScalarCount(StampFactory.forKind(JavaKind.Long), 2, IntegerStamp.OPS.getUShr()) == 2);
    }

    public static byte[] rotate32(long[] in, byte[] out) {
        LongVector v = LongVector.fromArray(LongVector.SPECIES_128, in, 0);
        v.lanewise(VectorOperators.LSHR, 32).reinterpretAsBytes().or(v.lanewise(VectorOperators.LSHL, 32).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    public static byte[] rotate24(long[] in, byte[] out) {
        LongVector v = LongVector.fromArray(LongVector.SPECIES_128, in, 0);
        v.lanewise(VectorOperators.LSHL, 40).reinterpretAsBytes().or(v.lanewise(VectorOperators.LSHR, 24).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    public static long[] rotate63(long[] in, long[] out) {
        LongVector v = LongVector.fromArray(LongVector.SPECIES_128, in, 0);
        v.lanewise(VectorOperators.LSHL, 1).or(v.lanewise(VectorOperators.LSHR, 63)).intoArray(out, 0);
        return out;
    }

    public static byte[] rotateInt16(long[] in, byte[] out) {
        var v = LongVector.fromArray(LongVector.SPECIES_128, in, 0).reinterpretAsInts();
        v.lanewise(VectorOperators.LSHR, 16).reinterpretAsBytes().or(v.lanewise(VectorOperators.LSHL, 16).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    public static byte[] rotateInt7(long[] in, byte[] out) {
        var v = LongVector.fromArray(LongVector.SPECIES_128, in, 0).reinterpretAsInts();
        v.lanewise(VectorOperators.LSHR, 7).reinterpretAsBytes().or(v.lanewise(VectorOperators.LSHL, 25).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    public static byte[] rotateShort8(long[] in, byte[] out) {
        var v = LongVector.fromArray(LongVector.SPECIES_128, in, 0).reinterpretAsShorts();
        v.lanewise(VectorOperators.LSHR, 8).reinterpretAsBytes().or(v.lanewise(VectorOperators.LSHL, 8).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    public static byte[] rotateShort3(long[] in, byte[] out) {
        var v = LongVector.fromArray(LongVector.SPECIES_128, in, 0).reinterpretAsShorts();
        v.lanewise(VectorOperators.LSHR, 3).reinterpretAsBytes().or(v.lanewise(VectorOperators.LSHL, 13).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    public static byte[] rotateByte4(long[] in, byte[] out) {
        var v = LongVector.fromArray(LongVector.SPECIES_128, in, 0).reinterpretAsBytes();
        v.lanewise(VectorOperators.LSHR, 4).reinterpretAsBytes().or(v.lanewise(VectorOperators.LSHL, 4).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    public static byte[] rotateByte1(long[] in, byte[] out) {
        var v = LongVector.fromArray(LongVector.SPECIES_128, in, 0).reinterpretAsBytes();
        v.lanewise(VectorOperators.LSHR, 1).reinterpretAsBytes().or(v.lanewise(VectorOperators.LSHL, 7).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    public static byte[] rotateBytes64(byte[] in, byte[] out) {
        var v = ByteVector.fromArray(ByteVector.SPECIES_64, in, 0);
        v.lanewise(VectorOperators.LSHL, 3).or(v.lanewise(VectorOperators.LSHR, 5)).intoArray(out, 0);
        return out;
    }

    public static byte[] rotateShorts64(byte[] in, byte[] out) {
        var v = ByteVector.fromArray(ByteVector.SPECIES_64, in, 0).reinterpretAsShorts();
        v.lanewise(VectorOperators.LSHL, 8).or(v.lanewise(VectorOperators.LSHR, 8)).reinterpretAsBytes().intoArray(out, 0);
        return out;
    }

    public static byte[] rotateInts64(byte[] in, byte[] out) {
        var v = ByteVector.fromArray(ByteVector.SPECIES_64, in, 0).reinterpretAsInts();
        v.lanewise(VectorOperators.LSHR, 7).reinterpretAsBytes().or(v.lanewise(VectorOperators.LSHL, 25).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    public static byte[] byteOvershift(long[] in, byte[] out) {
        var v = LongVector.fromArray(LongVector.SPECIES_128, in, 0).reinterpretAsBytes();
        // Two successive shifts discard the whole lane. Treating 11 as 3 would create a false rotate.
        v.lanewise(VectorOperators.LSHL, 6).lanewise(VectorOperators.LSHL, 5).or(v.lanewise(VectorOperators.LSHR, 5)).intoArray(out, 0);
        return out;
    }

    public static byte[] nonComplementary(long[] in, byte[] out) {
        LongVector v = LongVector.fromArray(LongVector.SPECIES_128, in, 0);
        v.lanewise(VectorOperators.LSHR, 24).reinterpretAsBytes().or(v.lanewise(VectorOperators.LSHL, 39).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    public static byte[] differentInputs(long[] a, long[] b, byte[] out) {
        LongVector x = LongVector.fromArray(LongVector.SPECIES_128, a, 0);
        LongVector y = LongVector.fromArray(LongVector.SPECIES_128, b, 0);
        x.lanewise(VectorOperators.LSHR, 32).reinterpretAsBytes().or(y.lanewise(VectorOperators.LSHL, 32).reinterpretAsBytes()).intoArray(out, 0);
        return out;
    }

    @Test
    public void testNarrowRotates() {
        checkNarrowRotate("rotateInt16", "REV32");
        checkNarrowRotate("rotateInt7", "SLI");
        checkNarrowRotate("rotateShort8", "REV16");
        checkNarrowRotate("rotateShort3", "SLI");
        checkNarrowRotate("rotateByte4", "SLI");
        checkNarrowRotate("rotateByte1", "SLI");
        test("byteOvershift", INPUT, (ArgSupplier) () -> new byte[16]);
        checkLIRforAll("byteOvershift", op -> op.name().equals("SLI"), 0);
    }

    private void checkNarrowRotate(String name, String opcode) {
        test(name, INPUT, (ArgSupplier) () -> new byte[16]);
        checkLIRforAll(name, op -> op.name().equals(opcode), 1);
    }

    @Test
    public void test64BitVectors() {
        byte[] in = {0, 1, -1, 42, -128, 3, 100, -11};
        for (String method : new String[]{"rotateBytes64", "rotateShorts64", "rotateInts64"}) {
            test(method, in, (ArgSupplier) () -> new byte[in.length]);
            String opcode = method.equals("rotateShorts64") ? "REV16" : "SLI";
            checkLIRforAll(method, op -> op.name().equals(opcode), 1);
        }
    }

    @Test
    public void testHalfRotate() {
        test("rotate32", INPUT, (ArgSupplier) () -> new byte[16]);
        checkLIRforAll("rotate32", op -> op.name().equals("REV64"), 1);
    }

    @Test
    public void testShiftInsert() {
        test("rotate24", INPUT, (ArgSupplier) () -> new byte[16]);
        checkLIRforAll("rotate24", op -> op.name().equals("LSR"), 1);
        checkLIRforAll("rotate24", op -> op.name().equals("SLI"), 1);
        test("rotate63", INPUT, (ArgSupplier) () -> new long[2]);
        checkLIRforAll("rotate63", op -> op.name().equals("LSR"), 1);
        checkLIRforAll("rotate63", op -> op.name().equals("SLI"), 1);
    }

    @Test
    public void testNonRotates() {
        test("nonComplementary", INPUT, (ArgSupplier) () -> new byte[16]);
        checkLIRforAll("nonComplementary", op -> op.name().equals("SLI"), 0);
        test("differentInputs", INPUT, new long[]{5, -7}, (ArgSupplier) () -> new byte[16]);
        checkLIRforAll("differentInputs", op -> op.name().equals("REV64"), 0);
    }
}
