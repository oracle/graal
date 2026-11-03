/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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

package jdk.graal.compiler.core.test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.common.NumUtil;
import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.StampPair;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.LogicNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ParameterNode;
import jdk.graal.compiler.nodes.ReturnNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.AddNode;
import jdk.graal.compiler.nodes.calc.BinaryArithmeticNode;
import jdk.graal.compiler.nodes.calc.ConditionalNode;
import jdk.graal.compiler.nodes.calc.IntegerBelowNode;
import jdk.graal.compiler.nodes.calc.IntegerLessThanNode;
import jdk.graal.compiler.nodes.calc.MaxNode;
import jdk.graal.compiler.nodes.calc.MinMaxNode;
import jdk.graal.compiler.nodes.calc.MinNode;
import jdk.graal.compiler.nodes.calc.SignExtendNode;
import jdk.graal.compiler.nodes.calc.UnsignedMaxNode;
import jdk.graal.compiler.nodes.calc.UnsignedMinNode;
import jdk.graal.compiler.nodes.calc.ZeroExtendNode;
import jdk.vm.ci.meta.ResolvedJavaMethod;

public class MinMaxCanonicalizationTest extends GraalCompilerTest {

    record ByteHolder(byte b) {

    }

    @Test
    public void testFromConditionalWithExtension() {
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), StructuredGraph.AllowAssumptions.YES).build();
        ParameterNode x = graph.addWithoutUnique(new ParameterNode(0, StampPair.createSingle(IntegerStamp.create(8))));
        for (boolean unsigned : new boolean[]{false, true}) {
            for (boolean flipped : new boolean[]{false, true}) {
                for (boolean zeroExtend : new boolean[]{false, true}) {
                    for (int bound : new int[]{-1, 0, 1}) {
                        ConstantNode narrowBound = ConstantNode.forIntegerBits(8, bound, graph);
                        LogicNode condition = graph.addWithoutUnique(unsigned ? new IntegerBelowNode(x, narrowBound) : new IntegerLessThanNode(x, narrowBound));
                        ValueNode extended = graph.addOrUniqueWithInputs(zeroExtend ? new ZeroExtendNode(x, 32) : new SignExtendNode(x, 32));
                        ConstantNode wideBound = ConstantNode.forInt(bound, graph);
                        ValueNode trueValue = flipped ? wideBound : extended;
                        ValueNode falseValue = flipped ? extended : wideBound;
                        ValueNode minMax = MinMaxNode.fromConditional(condition, trueValue, falseValue, NodeView.DEFAULT);
                        if (zeroExtend && bound < 0) {
                            assertNull(minMax);
                        } else {
                            assertNotNull(minMax);
                        }
                        ConditionalNode conditional = graph.addWithoutUnique(new ConditionalNode(condition, trueValue, falseValue));
                        Assert.assertTrue(((IntegerStamp) conditional.stamp(NodeView.DEFAULT)).contains(bound));
                    }
                }
            }
        }
    }

    @Test
    public void testOffByOneSignExtendOutOfRange() {
        for (int bits : new int[]{8, 16, 32}) {
            StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), StructuredGraph.AllowAssumptions.YES).build();
            ValueNode x = graph.addWithoutUnique(new ParameterNode(0, StampPair.createSingle(IntegerStamp.create(bits))));
            long min = NumUtil.minValue(bits);
            LogicNode condition = graph.addWithoutUnique(new IntegerBelowNode(x, ConstantNode.forIntegerBits(bits, min, graph)));
            ValueNode extended = graph.addOrUnique(new SignExtendNode(x, 64));
            ValueNode constant = ConstantNode.forLong(min - 1, graph);
            for (boolean flipped : new boolean[]{false, true}) {
                ValueNode trueValue = flipped ? constant : extended;
                ValueNode falseValue = flipped ? extended : constant;
                assertNull(MinMaxNode.fromConditional(condition, trueValue, falseValue, NodeView.DEFAULT));
                ConditionalNode conditional = graph.addWithoutUnique(new ConditionalNode(condition, trueValue, falseValue));
                Assert.assertTrue(((IntegerStamp) conditional.stamp(NodeView.DEFAULT)).contains(min - 1));
            }
        }
    }

    @Test
    public void testOffByOneSignExtendInRange() {
        for (int bits : new int[]{8, 16, 32}) {
            long min = NumUtil.minValue(bits);
            for (long value : new long[]{min, min + 1, -1, 0, 1, NumUtil.maxValue(bits)}) {
                ValueNode x = ConstantNode.forIntegerBits(bits, value);
                LogicNode condition = new IntegerBelowNode(x, ConstantNode.forIntegerBits(bits, min + 1));
                ValueNode extended = new SignExtendNode(x, 64);
                ValueNode constant = ConstantNode.forLong(min);
                for (boolean flipped : new boolean[]{false, true}) {
                    ValueNode result = MinMaxNode.fromConditional(condition, flipped ? constant : extended, flipped ? extended : constant, NodeView.DEFAULT);
                    assertNotNull(result);
                    boolean below = Long.compareUnsigned(value & NumUtil.maxValueUnsigned(bits), (min + 1) & NumUtil.maxValueUnsigned(bits)) < 0;
                    Assert.assertEquals(below == flipped ? min : value, result.asJavaConstant().asLong());
                }
            }
        }
    }

    public static int unsignedMinByteArraySnippet(byte[] array, int index) {
        byte b = array[index];
        int u = b & 0xff;
        int result = Integer.compareUnsigned(u, 255) < 0 ? u : -1;
        return result + b;
    }

    public static int minByteZeroExtendArraySnippet(byte[] array, int index) {
        byte b = array[index];
        int u = b & 0xff;
        int result = b < -1 ? u : -1;
        return result + u;
    }

    @Test
    public void testMinByteArrayWithZeroExtension() {
        for (int b = Byte.MIN_VALUE; b <= Byte.MAX_VALUE; b++) {
            test("unsignedMinByteArraySnippet", new byte[]{(byte) b}, 0);
            test("minByteZeroExtendArraySnippet", new byte[]{(byte) b}, 0);
        }
    }

    public static int intParametersSnippet(int a, int b) {
        return a + b;
    }

    public static float floatParametersSnippet(float a, float b) {
        return a + b;
    }

    public static float floatMinSelfSnippet(float x) {
        return Math.min(x, x);
    }

    public static float floatMaxSelfSnippet(float x) {
        return Math.max(x, x);
    }

    public static double doubleMinSelfSnippet(double x) {
        return Math.min(x, x);
    }

    public static double doubleMaxSelfSnippet(double x) {
        return Math.max(x, x);
    }

    @FunctionalInterface
    private interface MinMaxFactory {
        ValueNode create(ValueNode x, ValueNode y);
    }

    @Test
    public void testExtendedConditional() {
        for (boolean zeroExtend : new boolean[]{false, true}) {
            for (boolean unsignedCompare : new boolean[]{false, true}) {
                for (boolean max : new boolean[]{false, true}) {
                    for (int limit : new int[]{63, 127}) {
                        for (int offset : new int[]{0, 1}) {
                            testExtendedConditional(zeroExtend, unsignedCompare, max, limit, offset, 32);
                        }
                    }
                }
            }
        }
    }

    @Test
    public void testIdentityZeroExtendedConditional() {
        for (boolean unsignedCompare : new boolean[]{false, true}) {
            for (boolean max : new boolean[]{false, true}) {
                testExtendedConditional(true, unsignedCompare, max, 63, 0, 8);
            }
        }
    }

    private static void testExtendedConditional(boolean zeroExtend, boolean unsignedCompare, boolean max, int limit, int offset, int compareBits) {
        ParameterNode input = new ParameterNode(0, StampPair.createSingle(IntegerStamp.create(8)));
        ValueNode extended = zeroExtend ? new ZeroExtendNode(input, compareBits) : new SignExtendNode(input, compareBits);
        ConstantNode bound = ConstantNode.forIntegerBits(compareBits, limit + offset);
        LogicNode condition = unsignedCompare ? new IntegerBelowNode(extended, bound) : new IntegerLessThanNode(extended, bound);
        ConstantNode alternate = ConstantNode.forIntegerBits(8, limit);
        ValueNode result = MinMaxNode.fromConditional(condition, max ? alternate : input, max ? input : alternate, NodeView.DEFAULT);
        assertNotNull(result);

        for (int value = Byte.MIN_VALUE; value <= Byte.MAX_VALUE; value++) {
            int wideValue = zeroExtend && compareBits > 8 ? Byte.toUnsignedInt((byte) value) : value;
            boolean less = unsignedCompare ? Integer.compareUnsigned(wideValue, limit + offset) < 0 : wideValue < limit + offset;
            int expected = less != max ? value : limit;
            ValueNode folded = result;
            if (result == input) {
                folded = ConstantNode.forIntegerBits(8, value);
            } else if (result instanceof MinMaxNode<?> minMax) {
                ConstantNode constant = ConstantNode.forIntegerBits(8, value);
                folded = BinaryArithmeticNode.tryConstantFold(minMax.getArithmeticOp(), minMax.getX() == input ? constant : minMax.getX(),
                                minMax.getY() == input ? constant : minMax.getY(), minMax.stamp(NodeView.DEFAULT), NodeView.DEFAULT);
            }
            assertNotNull(folded);
            Assert.assertEquals("zeroExtend=" + zeroExtend + " unsignedCompare=" + unsignedCompare + " max=" + max + " limit=" + limit + " offset=" + offset + " value=" + value,
                            expected, folded.asJavaConstant().asInt());
        }
    }

    @Test
    public void testZeroExtendedConditionalNegativeConstant() {
        ParameterNode input = new ParameterNode(0, StampPair.createSingle(IntegerStamp.create(8)));
        ValueNode extended = new ZeroExtendNode(input, 32);
        for (boolean unsignedCompare : new boolean[]{false, true}) {
            for (int limit : new int[]{Byte.MIN_VALUE, -1}) {
                for (int offset : new int[]{0, 1}) {
                    ConstantNode bound = ConstantNode.forInt(limit + offset);
                    LogicNode condition = unsignedCompare ? new IntegerBelowNode(extended, bound) : new IntegerLessThanNode(extended, bound);
                    ConstantNode alternate = ConstantNode.forIntegerBits(8, limit);
                    assertNull(MinMaxNode.fromConditional(condition, input, alternate, NodeView.DEFAULT));
                    assertNull(MinMaxNode.fromConditional(condition, alternate, input, NodeView.DEFAULT));
                }
            }
        }
    }

    @Test
    public void testSameInputIntegerMinMaxCreateCanonicalizesToInput() {
        StructuredGraph graph = parseEager("intParametersSnippet", StructuredGraph.AllowAssumptions.YES);
        ParameterNode x = graph.getParameter(0);
        assertNotNull(x);

        assertSame(x, MinNode.create(x, x, NodeView.DEFAULT));
        assertSame(x, MaxNode.create(x, x, NodeView.DEFAULT));
        assertSame(x, UnsignedMinNode.create(x, x, NodeView.DEFAULT));
        assertSame(x, UnsignedMaxNode.create(x, x, NodeView.DEFAULT));
    }

    @Test
    public void testSameInputIntegerMinMaxCanonicalizesAfterInputCollapse() {
        assertSameInputIntegerMinMaxCanonicalizesAfterInputCollapse((x, y) -> MinNode.create(x, y, NodeView.DEFAULT));
        assertSameInputIntegerMinMaxCanonicalizesAfterInputCollapse((x, y) -> MaxNode.create(x, y, NodeView.DEFAULT));
        assertSameInputIntegerMinMaxCanonicalizesAfterInputCollapse((x, y) -> UnsignedMinNode.create(x, y, NodeView.DEFAULT));
        assertSameInputIntegerMinMaxCanonicalizesAfterInputCollapse((x, y) -> UnsignedMaxNode.create(x, y, NodeView.DEFAULT));
    }

    @Test
    public void testSameInputFloatingMinMaxCreateCanonicalizesToInput() {
        StructuredGraph graph = parseEager("floatParametersSnippet", StructuredGraph.AllowAssumptions.YES);
        ParameterNode x = graph.getParameter(0);
        assertNotNull(x);

        assertSame(x, MinNode.create(x, x, NodeView.DEFAULT));
        assertSame(x, MaxNode.create(x, x, NodeView.DEFAULT));
    }

    @Test
    public void testFloatSameInputMinMaxSemanticBoundaries() {
        // Raw-bit inputs exercise NaN payload and signed-zero preservation.
        int[] rawValues = {
                        0x00000000, // +0.0f
                        0x80000000, // -0.0f
                        0x7fc12345, // NaN payload
                        0xffc12345, // NaN payload with sign bit set
        };
        for (int raw : rawValues) {
            float value = Float.intBitsToFloat(raw);
            test("floatMinSelfSnippet", value);
            test("floatMaxSelfSnippet", value);
        }
    }

    @Test
    public void testDoubleSameInputMinMaxSemanticBoundaries() {
        // Raw-bit inputs exercise NaN payload and signed-zero preservation.
        long[] rawValues = {
                        0x0000000000000000L, // +0.0d
                        0x8000000000000000L, // -0.0d
                        0x7ff8000000001234L, // NaN payload
                        0xfff8000000001234L, // NaN payload with sign bit set
        };
        for (long raw : rawValues) {
            double value = Double.longBitsToDouble(raw);
            test("doubleMinSelfSnippet", value);
            test("doubleMaxSelfSnippet", value);
        }
    }

    private void assertSameInputIntegerMinMaxCanonicalizesAfterInputCollapse(MinMaxFactory factory) {
        StructuredGraph graph = parseEager("intParametersSnippet", StructuredGraph.AllowAssumptions.YES);
        ParameterNode x = graph.getParameter(0);
        assertNotNull(x);

        ValueNode addZero = graph.addOrUniqueWithInputs(new AddNode(x, ConstantNode.forInt(0, graph)));
        ValueNode minMax = graph.addOrUniqueWithInputs(factory.create(x, addZero));
        ReturnNode returnNode = graph.getNodes(ReturnNode.TYPE).first();
        assertNotNull(returnNode);
        returnNode.result().replaceAtUsages(minMax, n -> n instanceof ReturnNode);

        createCanonicalizerPhase().apply(graph, getProviders());

        assertSame(x, returnNode.result());
    }

    @Override
    protected void assertDeepEquals(String message, Object expected, Object actual, double delta) {
        if (expected instanceof Float && actual instanceof Float) {
            int expectedBits = Float.floatToRawIntBits((Float) expected);
            int actualBits = Float.floatToRawIntBits((Float) actual);
            if (actualBits != expectedBits) {
                Assert.fail((message == null ? "" : message) + "raw float bits not equal " + actualBits + " != " + expectedBits);
            }
        } else if (expected instanceof Double && actual instanceof Double) {
            long expectedBits = Double.doubleToRawLongBits((Double) expected);
            long actualBits = Double.doubleToRawLongBits((Double) actual);
            if (actualBits != expectedBits) {
                Assert.fail((message == null ? "" : message) + "raw double bits not equal " + actualBits + " != " + expectedBits);
            }
        } else {
            super.assertDeepEquals(message, expected, actual, delta);
        }
    }

    public static boolean byteMinSnippet(ByteHolder holder) {
        byte b = holder.b;
        /* This tests a case in IntegerEqualsOp#canonical where we need constants in the graph. */
        return (b < 8 ? b : 8) == 7;
    }

    public static boolean byteMinReference(ByteHolder holder) {
        return holder.b == 7;
    }

    @Test
    public void testByteMin() {
        testByteHolderMethod("byteMinSnippet", "byteMinReference");
    }

    private void testByteHolderMethod(String testSnippetName, String referenceSnippetName) {
        StructuredGraph graph = parseEager(testSnippetName, StructuredGraph.AllowAssumptions.YES);
        createInliningPhase().apply(graph, getDefaultHighTierContext());
        createCanonicalizerPhase().apply(graph, getProviders());

        StructuredGraph referenceGraph = parseEager(referenceSnippetName, StructuredGraph.AllowAssumptions.YES);
        assertEquals(referenceGraph, graph);

        ResolvedJavaMethod referenceMethod = referenceGraph.method();
        for (byte b = 7; b <= 9; b++) {
            testAgainstExpected(graph.method(), executeExpected(referenceMethod, null, new ByteHolder(b)), null, new ByteHolder(b));
        }
    }

    public static boolean byteMaxEqualsToLessThanSnippet(ByteHolder holder) {
        return Math.max(7, holder.b) == 7;
    }

    public static boolean byteMaxEqualsToLessThanReference(ByteHolder holder) {
        return holder.b <= 7;
    }

    @Test
    public void testByteMaxEqualsToLessThan() {
        testByteHolderMethod("byteMaxEqualsToLessThanSnippet", "byteMaxEqualsToLessThanReference");
    }

    private static volatile byte symbolic = 7;

    public static boolean byteMaxEqualsToLessThanSymbolicSnippet(ByteHolder holder) {
        byte other = symbolic;
        /*
         * Many of these tests test a case where we don't need constants in the graph. The tests
         * look cleaner with constants, but here is a demonstration that fully symbolic reasoning
         * works too.
         */
        return Math.max(other, holder.b) == other;
    }

    public static boolean byteMaxEqualsToLessThanSymbolicReference(ByteHolder holder) {
        byte other = symbolic;
        return holder.b <= other;
    }

    @Test
    public void testByteMaxEqualsToLessThanSymbolic() {
        testByteHolderMethod("byteMaxEqualsToLessThanSymbolicSnippet", "byteMaxEqualsToLessThanSymbolicReference");
    }

    public static boolean byteUMaxEqualsToLessThanSnippet(ByteHolder holder) {
        byte b = holder.b;
        int result = Integer.compareUnsigned(b & 0xff, 7) < 0 ? 7 : b & 0xff;
        return result == 7;
    }

    public static boolean byteUMaxEqualsToLessThanReference(ByteHolder holder) {
        return Byte.compareUnsigned(holder.b, (byte) 7) <= 0;
    }

    @Test
    public void testByteUMaxEqualsToLessThan() {
        testByteHolderMethod("byteUMaxEqualsToLessThanSnippet", "byteUMaxEqualsToLessThanReference");
    }

    public static boolean byteMinEqualsToLessThanSnippet(ByteHolder holder) {
        return Math.min(7, holder.b) == 7;
    }

    public static boolean byteMinEqualsToLessThanReference(ByteHolder holder) {
        return holder.b >= 7;
    }

    @Test
    public void testByteMinEqualsToLessThan() {
        testByteHolderMethod("byteMinEqualsToLessThanSnippet", "byteMinEqualsToLessThanReference");
    }

    public static boolean byteUMinEqualsToLessThanSnippet(ByteHolder holder) {
        byte b = holder.b;
        int result = Integer.compareUnsigned(b & 0xff, 7) > 0 ? 7 : b & 0xff;
        return result == 7;
    }

    public static boolean byteUMinEqualsToLessThanReference(ByteHolder holder) {
        return Byte.compareUnsigned(holder.b, (byte) 7) >= 0;
    }

    @Test
    public void testByteUMinEqualsToLessThan() {
        testByteHolderMethod("byteUMinEqualsToLessThanSnippet", "byteUMinEqualsToLessThanReference");
    }
}
