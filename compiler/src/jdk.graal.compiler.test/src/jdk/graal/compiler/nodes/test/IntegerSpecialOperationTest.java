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
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.function.BiFunction;

import org.junit.Test;

import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.Stamp;
import jdk.graal.compiler.core.common.type.StampPair;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.graph.test.GraphTest;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ParameterNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.BinaryArithmeticNode;
import jdk.graal.compiler.nodes.calc.CompressBitsNode;
import jdk.graal.compiler.nodes.calc.ExpandBitsNode;
import jdk.graal.compiler.nodes.calc.IntegerMulHighNode;
import jdk.graal.compiler.nodes.calc.SignExtendNode;
import jdk.graal.compiler.nodes.calc.ZeroExtendNode;
import jdk.graal.compiler.replacements.nodes.arithmetic.UnsignedMulHighNode;
import jdk.graal.compiler.vector.nodes.simd.SimdStamp;
import jdk.vm.ci.meta.JavaConstant;

public class IntegerSpecialOperationTest extends GraphTest {
    private static final List<BiFunction<ValueNode, ValueNode, BinaryArithmeticNode<?>>> OPERATIONS = List.of(
                    IntegerMulHighNode::new, UnsignedMulHighNode::new, CompressBitsNode::new, ExpandBitsNode::new);

    @Test
    public void testNarrowScalarInputs() {
        for (int bits : new int[]{1, 8, 16}) {
            for (IntegerStamp stamp : new IntegerStamp[]{IntegerStamp.create(bits), IntegerStamp.createConstant(bits, -1), IntegerStamp.createConstant(bits, 0), IntegerStamp.create(bits).empty()}) {
                for (var operation : OPERATIONS) {
                    assertThrows(AssertionError.class, () -> operation.apply(parameter(0, stamp), parameter(1, stamp)));
                }
            }
        }
    }

    @Test
    public void testMismatchedScalarInputs() {
        for (var operation : OPERATIONS) {
            for (int bits : new int[]{32, 64}) {
                assertThrows(AssertionError.class, () -> operation.apply(parameter(0, IntegerStamp.createConstant(bits, 0)), parameter(1, IntegerStamp.createConstant(96 - bits, 0))));
            }
        }
    }

    @Test
    public void testNarrowInputsAfterConstruction() {
        for (var operation : OPERATIONS) {
            var options = GraalCompilerTest.getInitialOptions();
            StructuredGraph graph = new StructuredGraph.Builder(options, getDebug(options), AllowAssumptions.NO).build();
            BinaryArithmeticNode<?> node = graph.addOrUniqueWithInputs(operation.apply(parameter(0, IntegerStamp.create(32)), parameter(1, IntegerStamp.create(32))));
            IntegerStamp one = IntegerStamp.createConstant(1, -1);
            node.setX(graph.addOrUnique(parameter(2, one)));
            node.setY(graph.addOrUnique(parameter(3, one)));
            assertThrows(AssertionError.class, node::inferStamp);
        }
    }

    @Test
    public void testExtendedOneBitInputs() {
        IntegerStamp[] stamps = {IntegerStamp.create(1), IntegerStamp.createConstant(1, -1), IntegerStamp.createConstant(1, 0)};
        for (int bits : new int[]{32, 64}) {
            for (boolean signed : new boolean[]{false, true}) {
                for (IntegerStamp a : stamps) {
                    for (IntegerStamp b : stamps) {
                        ValueNode x = extend(parameter(0, a), bits, signed);
                        ValueNode y = extend(parameter(1, b), bits, signed);
                        for (var operation : OPERATIONS) {
                            BinaryArithmeticNode<?> node = operation.apply(x, y);
                            IntegerStamp result = (IntegerStamp) node.stamp(NodeView.DEFAULT);
                            assertEquals(bits, result.getBits());
                            for (long av : new long[]{-1, 0}) {
                                for (long bv : new long[]{-1, 0}) {
                                    if (a.contains(av) && b.contains(bv)) {
                                        JavaConstant ac = JavaConstant.forPrimitiveInt(bits, signed ? av : av & 1);
                                        JavaConstant bc = JavaConstant.forPrimitiveInt(bits, signed ? bv : bv & 1);
                                        JavaConstant expected = (JavaConstant) node.getArithmeticOp().foldConstant(ac, bc);
                                        assertTrue(result + " should contain " + expected, result.contains(expected.asLong()));
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    public void testVectorHighMultiplyInputs() {
        SimdStamp stamp = SimdStamp.broadcast(IntegerStamp.create(16), 8);
        ValueNode x = parameter(0, stamp);
        ValueNode y = parameter(1, stamp);
        assertEquals(stamp, new IntegerMulHighNode(x, y).stamp(NodeView.DEFAULT));
        assertEquals(stamp, new UnsignedMulHighNode(x, y).stamp(NodeView.DEFAULT));
    }

    private static ParameterNode parameter(int index, Stamp stamp) {
        return new ParameterNode(index, StampPair.createSingle(stamp));
    }

    private static ValueNode extend(ValueNode value, int bits, boolean signed) {
        return signed ? SignExtendNode.create(value, bits, NodeView.DEFAULT) : ZeroExtendNode.create(value, bits, NodeView.DEFAULT);
    }
}
