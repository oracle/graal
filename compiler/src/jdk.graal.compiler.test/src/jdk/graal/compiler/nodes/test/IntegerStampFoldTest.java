/*
 * Copyright (c) 2012, 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.nodes.test;

import static org.junit.Assert.assertEquals;

import java.util.Set;

import org.junit.Test;

import jdk.graal.compiler.core.common.type.ArithmeticOpTable;
import jdk.graal.compiler.core.common.type.ArithmeticOpTable.ShiftOp;
import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.StampPair;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ParameterNode;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.AndNode;
import jdk.graal.compiler.nodes.calc.CompressBitsNode;
import jdk.graal.compiler.nodes.calc.NegateNode;
import jdk.graal.compiler.nodes.calc.RightShiftNode;
import jdk.graal.compiler.nodes.calc.UnsignedRightShiftNode;
import jdk.graal.compiler.test.GraalTest;
import jdk.graal.compiler.util.EconomicHashSet;
import jdk.vm.ci.meta.JavaConstant;

/**
 * This class tests that integer stamps are created correctly for constants.
 */
public class IntegerStampFoldTest extends GraalTest {

    private static final int VALUE_LIMIT = 24;

    public IntegerStampFoldTest() {
    }

    @Test
    public void testCompressEmptyStamp() {
        for (int bits : new int[]{32, 64}) {
            IntegerStamp value = IntegerStamp.create(bits, -10, -5);
            IntegerStamp empty = value.empty();
            assertEquals(empty, IntegerStamp.OPS.getCompress().foldStamp(value, empty));
            assertEquals(empty, IntegerStamp.OPS.getCompress().foldStamp(empty, value));
            assertEquals(empty, IntegerStamp.OPS.getCompress().foldStamp(empty, empty));
        }
    }

    @Test
    public void testCompressEmptyStampNode() {
        for (int bits : new int[]{32, 64}) {
            IntegerStamp value = IntegerStamp.create(bits, -10, -5);
            IntegerStamp empty = value.empty();
            ParameterNode valueNode = new ParameterNode(0, StampPair.createSingle(value));
            ParameterNode emptyNode = new ParameterNode(1, StampPair.createSingle(empty));
            assertEquals(empty, new CompressBitsNode(valueNode, emptyNode).stamp(NodeView.DEFAULT));
            assertEquals(empty, new CompressBitsNode(emptyNode, valueNode).stamp(NodeView.DEFAULT));
            assertEquals(empty, new CompressBitsNode(emptyNode, emptyNode).stamp(NodeView.DEFAULT));
        }
    }

    @Test
    public void test() {
        Set<IntegerStamp> unique = new EconomicHashSet<>();
        for (long a = -VALUE_LIMIT; a <= VALUE_LIMIT; a++) {
            IntegerStamp constantA32 = IntegerStamp.create(32, a, a);
            IntegerStamp constantA64 = IntegerStamp.create(64, a, a);

            for (long b = a + 1; b <= VALUE_LIMIT; b++) {
                IntegerStamp constantB32 = IntegerStamp.create(32, b, b);
                IntegerStamp constantB64 = IntegerStamp.create(64, b, b);
                IntegerStamp stamp32 = (IntegerStamp) constantA32.meet(constantB32);
                IntegerStamp stamp64 = (IntegerStamp) constantA64.meet(constantB64);

                for (long c = -VALUE_LIMIT; c <= VALUE_LIMIT; c++) {
                    for (long d = c; d <= VALUE_LIMIT; d++) {
                        IntegerStamp test32 = IntegerStamp.create(32, c, d).join(stamp32);
                        if (unique.add(test32)) {
                            testStamp(test32);
                        }
                        IntegerStamp test64 = IntegerStamp.create(64, c, d).join(stamp64);
                        if (unique.add(test64)) {
                            testStamp(test64);
                        }
                    }
                }
            }
        }
    }

    @Test
    public void testNarrowShiftStampSoundness() {
        testShiftContains(IntegerStamp.OPS.getShr(), 8, -86, 109, -1, -86);
        testShiftContains(IntegerStamp.OPS.getShr(), 16, -1, 7, 31, -1);
        testShiftContains(IntegerStamp.OPS.getShr(), 8, -57, -57, Integer.MAX_VALUE, -57);

        testShiftContains(IntegerStamp.OPS.getUShr(), 8, -1, -1, 4, -1);
        testShiftContains(IntegerStamp.OPS.getUShr(), 16, -32326, -18233, 1, -18233);
        testShiftContains(IntegerStamp.OPS.getUShr(), 16, -25591, 64, 5, -25591);
    }

    @Test
    public void testNarrowUnsignedRightShiftCanonicalization() {
        ValueNode constantFold = UnsignedRightShiftNode.create(parameter(8, -128, -1), ConstantNode.forInt(7), NodeView.DEFAULT);
        assertTrue(constantFold.isJavaConstant(), "expected narrow unsigned shift to canonicalize to a constant: %s", constantFold);
        assertTrue(constantFold.asJavaConstant().asLong() == -1, "expected -1, got %s", constantFold.asJavaConstant());

        ValueNode notNegation = UnsignedRightShiftNode.create(parameter(8, -1, 0), ConstantNode.forInt(7), NodeView.DEFAULT);
        assertTrue(!(notNegation instanceof NegateNode), "narrow unsigned shift is not equivalent to negation: %s", notNegation);
        assertTrue(notNegation instanceof UnsignedRightShiftNode, "expected canonicalization to keep the narrow unsigned shift: %s", notNegation);

        ValueNode innerShift = UnsignedRightShiftNode.create(parameter(8, -1, 0), ConstantNode.forInt(20), NodeView.DEFAULT);
        ValueNode combinedShift = UnsignedRightShiftNode.create(innerShift, ConstantNode.forInt(20), NodeView.DEFAULT);
        assertTrue(!combinedShift.isJavaConstant(), "narrow repeated unsigned shifts must not fold to a wide-shift zero constant: %s", combinedShift);
    }

    @Test
    public void testNarrowRightShiftAndMaskCanonicalization() {
        // The 8-bit shift is computed in 32 bits, so >> 25 leaves only bits 0-6 free of sign bits
        // and a mask of 0x80 still observes a sign-filled bit.
        ValueNode signBitMasked = AndNode.create(RightShiftNode.create(parameter(8, -128, 127), ConstantNode.forInt(25), NodeView.DEFAULT),
                        ConstantNode.forIntegerBits(8, -128), NodeView.DEFAULT);
        assertTrue(signBitMasked instanceof AndNode and && and.getX() instanceof RightShiftNode, "expected the narrow arithmetic shift to be kept: %s", signBitMasked);

        ValueNode lowBitsMasked = AndNode.create(RightShiftNode.create(parameter(8, -128, 127), ConstantNode.forInt(1), NodeView.DEFAULT),
                        ConstantNode.forIntegerBits(8, 0x7F), NodeView.DEFAULT);
        assertTrue(lowBitsMasked instanceof AndNode and && and.getX() instanceof UnsignedRightShiftNode,
                        "expected the narrow arithmetic shift to become an unsigned shift: %s", lowBitsMasked);
    }

    private static ParameterNode parameter(int bits, long lowerBound, long upperBound) {
        return new ParameterNode(0, StampPair.createSingle(IntegerStamp.create(bits, lowerBound, upperBound)));
    }

    private static void testShiftContains(ShiftOp<?> op, int bits, long lowerBound, long upperBound, long shiftAmount, long value) {
        IntegerStamp stamp = IntegerStamp.create(bits, lowerBound, upperBound);
        assertTrue(stamp.contains(value), "%s should contain concrete value %s", stamp, value);

        IntegerStamp shift = IntegerStamp.create(32, shiftAmount, shiftAmount);
        IntegerStamp foldedStamp = (IntegerStamp) op.foldStamp(stamp, shift);
        JavaConstant foldedConstant = (JavaConstant) op.foldConstant(JavaConstant.forPrimitiveInt(bits, value), JavaConstant.forInt((int) shiftAmount));
        assertTrue(foldedStamp.contains(foldedConstant.asLong()), "%s %s %s = %s, should be contained in %s", value, op, shiftAmount, foldedConstant, foldedStamp);
    }

    private static void testStamp(IntegerStamp stamp) {
        if (stamp.isEmpty()) {
            return;
        }
        for (ArithmeticOpTable.BinaryOp<?> op : IntegerStamp.OPS.getBinaryOps()) {
            if (op != null) {
                testFoldStamp(op, stamp);
            }
        }

        for (ArithmeticOpTable.UnaryOp<?> op : IntegerStamp.OPS.getUnaryOps()) {
            if (op != null) {
                testFoldStamp(op, stamp);
            }
        }

        for (ArithmeticOpTable.ShiftOp<?> op : IntegerStamp.OPS.getShiftOps()) {
            if (op != null) {
                testFoldStamp(op, stamp);
            }
        }
    }

    private static void testFoldStamp(ArithmeticOpTable.BinaryOp<?> op, IntegerStamp stamp) {
        for (long a = -VALUE_LIMIT; a <= VALUE_LIMIT; a++) {
            IntegerStamp constant = IntegerStamp.create(stamp.getBits(), a, a);
            IntegerStamp foldedStamp = (IntegerStamp) op.foldStamp(stamp, constant);
            assertTrue(!foldedStamp.isEmpty(), "%s %s %s is empty", stamp, op, constant);

            if (a == 0 && (op.equals(IntegerStamp.OPS.getDiv()) || op.equals(IntegerStamp.OPS.getRem()))) {
                // Can't constant fold div/rem by 0.
                continue;
            }
            /*
             * The folded stamp must contain the result of op(x, a) for all x in the original stamp.
             * Don't test all x, but at least the stamp's lower and upper bounds.
             */
            JavaConstant aConstant = JavaConstant.forPrimitiveInt(stamp.getBits(), a);
            JavaConstant lower = JavaConstant.forPrimitiveInt(stamp.getBits(), stamp.lowerBound());
            JavaConstant lowerFolded = (JavaConstant) op.foldConstant(lower, aConstant);
            assertTrue(foldedStamp.contains(lowerFolded.asLong()), "%s %s %s = %s, should be contained in %s", lower, op, aConstant, lowerFolded, foldedStamp);
            JavaConstant upper = JavaConstant.forPrimitiveInt(stamp.getBits(), stamp.upperBound());
            JavaConstant upperFolded = (JavaConstant) op.foldConstant(upper, aConstant);
            assertTrue(foldedStamp.contains(upperFolded.asLong()), "%s %s %s = %s, should be contained in %s", upper, op, aConstant, upperFolded, foldedStamp);
        }
    }

    private static void testFoldStamp(ArithmeticOpTable.UnaryOp<?> op, IntegerStamp stamp) {
        IntegerStamp foldedStamp = (IntegerStamp) op.foldStamp(stamp);
        assertTrue(!foldedStamp.isEmpty(), "%s %s is empty", op, stamp);

        JavaConstant lower = JavaConstant.forPrimitiveInt(stamp.getBits(), stamp.lowerBound());
        JavaConstant lowerFolded = (JavaConstant) op.foldConstant(lower);
        assertTrue(foldedStamp.contains(lowerFolded.asLong()), "%s %s = %s, should be contained in %s", op, lower, lowerFolded, foldedStamp);
        JavaConstant upper = JavaConstant.forPrimitiveInt(stamp.getBits(), stamp.upperBound());
        JavaConstant upperFolded = (JavaConstant) op.foldConstant(upper);
        assertTrue(foldedStamp.contains(upperFolded.asLong()), "%s %s = %s, should be contained in %s", op, upper, upperFolded, foldedStamp);
    }

    private static void testFoldStamp(ArithmeticOpTable.ShiftOp<?> op, IntegerStamp stamp) {
        for (long a = -VALUE_LIMIT; a <= VALUE_LIMIT; a++) {
            IntegerStamp constant = IntegerStamp.create(32, a, a);
            IntegerStamp foldedStamp = (IntegerStamp) op.foldStamp(stamp, constant);
            assertTrue(!foldedStamp.isEmpty(), "%s %s is empty", op, stamp);

            JavaConstant lower = JavaConstant.forPrimitiveInt(stamp.getBits(), stamp.lowerBound());
            JavaConstant lowerFolded = (JavaConstant) op.foldConstant(lower, JavaConstant.forInt((int) a));
            assertTrue(foldedStamp.contains(lowerFolded.asLong()), "%s %s %s = %s, should be contained in %s", lower, op, a, lowerFolded, foldedStamp);
            JavaConstant upper = JavaConstant.forPrimitiveInt(stamp.getBits(), stamp.upperBound());
            JavaConstant upperFolded = (JavaConstant) op.foldConstant(upper, JavaConstant.forInt((int) a));
            assertTrue(foldedStamp.contains(upperFolded.asLong()), "%s %s %s = %s, should be contained in %s", upper, op, a, upperFolded, foldedStamp);
        }
    }
}
