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
package jdk.graal.compiler.replacements.test;

import org.junit.Test;

import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.LogicNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ReturnNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.AddNode;
import jdk.graal.compiler.nodes.calc.CompareNode;
import jdk.graal.compiler.nodes.calc.ConditionalNode;
import jdk.graal.compiler.nodes.calc.SignExtendNode;
import jdk.graal.compiler.nodes.java.InstanceOfNode;
import jdk.graal.compiler.phases.common.CanonicalizerPhase;
import jdk.graal.compiler.phases.common.GuardLoweringPhase;
import jdk.graal.compiler.phases.common.HighTierLoweringPhase;
import jdk.graal.compiler.phases.common.MidTierLoweringPhase;
import jdk.graal.compiler.phases.common.RemoveValueProxyPhase;
import jdk.graal.compiler.replacements.InstanceOfSnippetsTemplates;

/**
 * Tests that {@link InstanceOfSnippetsTemplates} does not create comparisons narrower than the
 * target supports when the first of several usages materializes an {@code instanceof} as a sub-word
 * value. Such a usage is the result of storing a type check to a {@code boolean} field: the
 * narrowing for the store is folded into the constants of the {@link ConditionalNode}.
 */
public class InstanceOfNarrowMaterializationTest extends GraalCompilerTest {

    static int snippet(Object o) {
        return o instanceof CharSequence ? 1 : 0;
    }

    @Test
    public void testNarrowMaterializationFirst() {
        test(true);
    }

    @Test
    public void testNarrowMaterializationLast() {
        test(false);
    }

    private void test(boolean narrowFirst) {
        StructuredGraph graph = parseEager("snippet", StructuredGraph.AllowAssumptions.YES);
        CanonicalizerPhase canonicalizer = createCanonicalizerPhase();
        canonicalizer.apply(graph, getDefaultHighTierContext());
        new HighTierLoweringPhase(canonicalizer).apply(graph, getDefaultHighTierContext());
        new RemoveValueProxyPhase(canonicalizer).apply(graph, getDefaultMidTierContext());
        new GuardLoweringPhase().apply(graph, getDefaultMidTierContext());

        InstanceOfNode instanceOf = graph.getNodes().filter(InstanceOfNode.class).first();
        assertTrue("expected an instanceof", instanceOf != null);
        ConditionalNode conditional = instanceOf.usages().filter(ConditionalNode.class).first();
        assertTrue("expected a materialized instanceof", conditional != null);

        ReturnNode returnNode = graph.getNodes(ReturnNode.TYPE).first();
        returnNode.replaceFirstInput(conditional, ConstantNode.forInt(0, graph));
        conditional.safeDelete();

        // The snippet is instantiated for the first usage and its result is reused by the others.
        ValueNode narrow;
        ValueNode wide;
        if (narrowFirst) {
            narrow = materialize(instanceOf, 8, 1, 0);
            wide = materialize(instanceOf, 32, 3, 5);
        } else {
            wide = materialize(instanceOf, 32, 3, 5);
            narrow = materialize(instanceOf, 8, 1, 0);
        }
        assertTrue("unexpected usage order", instanceOf.usages().first() == (narrowFirst ? narrow : wide));
        ValueNode sum = graph.addOrUniqueWithInputs(AddNode.create(SignExtendNode.create(narrow, 32, NodeView.DEFAULT), wide, NodeView.DEFAULT));
        returnNode.replaceFirstInput(returnNode.result(), sum);

        // HotSpot lowers instanceof nodes in the mid tier, after guard lowering.
        new MidTierLoweringPhase(canonicalizer).apply(graph, getDefaultMidTierContext());

        assertTrue("instanceof should have been lowered", graph.getNodes().filter(InstanceOfNode.class).isEmpty());
        int smallestCompareWidth = getProviders().getLowerer().smallestCompareWidth();
        for (CompareNode compare : graph.getNodes().filter(CompareNode.class)) {
            if (compare.getX().stamp(NodeView.DEFAULT) instanceof IntegerStamp stamp) {
                assertTrue(stamp.getBits() >= smallestCompareWidth, "%s compares %d bits but the target requires at least %d", compare, stamp.getBits(), smallestCompareWidth);
            }
        }
    }

    private static ValueNode materialize(LogicNode condition, int bits, long trueValue, long falseValue) {
        StructuredGraph graph = condition.graph();
        IntegerStamp stamp = StampFactory.forInteger(bits);
        return graph.addWithoutUnique(new ConditionalNode(condition, ConstantNode.forIntegerStamp(stamp, trueValue, graph), ConstantNode.forIntegerStamp(stamp, falseValue, graph)));
    }
}
