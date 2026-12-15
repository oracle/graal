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
package jdk.graal.compiler.core.test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.graph.Graph.NodeEventListener;
import jdk.graal.compiler.graph.Graph.NodeEventScope;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.nodes.BeginNode;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.EndNode;
import jdk.graal.compiler.nodes.GuardNode;
import jdk.graal.compiler.nodes.LogicConstantNode;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.LoopEndNode;
import jdk.graal.compiler.nodes.ParameterNode;
import jdk.graal.compiler.nodes.ReturnNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.calc.AddNode;
import jdk.graal.compiler.nodes.calc.NegateNode;
import jdk.graal.compiler.phases.common.DeadCodeEliminationPhase;
import jdk.vm.ci.code.InstalledCode;
import jdk.vm.ci.meta.DeoptimizationAction;
import jdk.vm.ci.meta.DeoptimizationReason;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.SpeculationLog;

public class DeadCodeEliminationTest extends GraalCompilerTest {

    public static int identitySnippet(int value) {
        return value;
    }

    private StructuredGraph graph() {
        return parseEager("identitySnippet", AllowAssumptions.NO);
    }

    /**
     * Shared inputs retain every live use, including duplicate edges, when interleaved dead users
     * are removed. The resulting graph still computes the expected value.
     */
    @Test
    public void testSharedInputs() throws Exception {
        StructuredGraph graph = graph();
        ParameterNode input = graph.getNodes(ParameterNode.TYPE).first();
        List<Node> dead = new ArrayList<>();
        ValueNode result = input;
        for (int i = 0; i < 32; i++) {
            dead.add(graph.addWithoutUnique(new AddNode(input, input)));
            ValueNode live = graph.addWithoutUnique(new AddNode(input, input));
            result = graph.addWithoutUnique(new AddNode(result, live));
        }
        graph.getNodes(ReturnNode.TYPE).first().replaceFirstInput(input, result);
        List<Node> expected = new ArrayList<>();
        for (Node usage : input.usages()) {
            if (!dead.contains(usage)) {
                expected.add(usage);
            }
        }
        new DeadCodeEliminationPhase().apply(graph);
        List<Node> actual = input.usages().snapshot();
        Assert.assertEquals(expected.size(), actual.size());
        for (Node usage : expected) {
            Assert.assertEquals(Collections.frequency(expected, usage), Collections.frequency(actual, usage));
        }
        for (Node node : dead) {
            assertTrue(node.isDeleted());
        }
        assertTrue(graph.verify());
        InstalledCode code = getCode(graph.method(), graph);
        assertDeepEquals(65 * 7, code.executeVarargs(7));
    }

    /** A single dead use must not disturb the many surviving uses of the same input. */
    @Test
    public void testSingleDeadUse() {
        StructuredGraph graph = graph();
        ParameterNode input = graph.getNodes(ParameterNode.TYPE).first();
        ValueNode result = input;
        for (int i = 0; i < 32; i++) {
            result = graph.addWithoutUnique(new AddNode(result, input));
        }
        graph.getNodes(ReturnNode.TYPE).first().replaceFirstInput(input, result);
        Node dead = graph.addWithoutUnique(new NegateNode(input));
        int usages = input.getUsageCount();
        new DeadCodeEliminationPhase().apply(graph);
        assertTrue(dead.isDeleted());
        Assert.assertEquals(usages - 1, input.getUsageCount());
        assertTrue(graph.verify());
    }

    /** Two edges from one dead user require batch cleanup, even if another input loses one edge. */
    @Test
    public void testDeferredSingleAndRepeatedEdges() {
        StructuredGraph graph = graph();
        ParameterNode input = graph.getNodes(ParameterNode.TYPE).first();
        ValueNode negated = graph.addWithoutUnique(new NegateNode(input));
        Node single = graph.addWithoutUnique(new NegateNode(input));
        Node repeated = graph.addWithoutUnique(new AddNode(negated, negated));
        ValueNode result = input;
        for (int i = 0; i < 32; i++) {
            ValueNode live = graph.addWithoutUnique(new AddNode(input, negated));
            result = graph.addWithoutUnique(new AddNode(result, live));
        }
        graph.getNodes(ReturnNode.TYPE).first().replaceFirstInput(input, result);
        int inputUses = input.getUsageCount();
        int negatedUses = negated.getUsageCount();
        new DeadCodeEliminationPhase().apply(graph);
        assertTrue(single.isDeleted() && repeated.isDeleted());
        Assert.assertEquals(inputUses - 1, input.getUsageCount());
        Assert.assertEquals(negatedUses - 2, negated.getUsageCount());
        assertTrue(graph.verify());
    }

    /** Independent inputs retain their live users when each loses a small number of dead uses. */
    @Test
    public void testDisjointInputs() {
        StructuredGraph graph = graph();
        ParameterNode input = graph.getNodes(ParameterNode.TYPE).first();
        List<Node> live = new ArrayList<>();
        List<Node> dead = new ArrayList<>();
        ValueNode result = input;
        for (int i = 0; i < 32; i++) {
            ValueNode value = graph.addWithoutUnique(new AddNode(input, ConstantNode.forInt(i, graph)));
            live.add(value);
            dead.add(graph.addWithoutUnique(new AddNode(value, value)));
            result = graph.addWithoutUnique(new AddNode(result, value));
        }
        graph.getNodes(ReturnNode.TYPE).first().replaceFirstInput(input, result);
        new DeadCodeEliminationPhase().apply(graph);
        for (Node node : live) {
            assertTrue(node.isAlive());
            Assert.assertEquals(1, node.getUsageCount());
        }
        for (Node node : dead) {
            assertTrue(node.isDeleted());
        }
        assertTrue(graph.verify());
    }

    /** Unreachable cyclic inputs are removed without retaining the cycle or touching live inputs. */
    @Test
    public void testDeadCycle() {
        StructuredGraph graph = graph();
        LoopBeginNode merge = graph.add(new LoopBeginNode());
        EndNode end = graph.add(new EndNode());
        merge.addForwardEnd(end);
        LoopEndNode backedge = graph.add(new LoopEndNode(merge));
        merge.setNext(backedge);
        ValuePhiNode phi = graph.addWithoutUnique(new ValuePhiNode(StampFactory.forKind(JavaKind.Int), merge));
        phi.addInput(graph.getNodes(ParameterNode.TYPE).first());
        phi.addInput(phi);
        new DeadCodeEliminationPhase().apply(graph);
        assertTrue(merge.isDeleted());
        assertTrue(end.isDeleted());
        assertTrue(backedge.isDeleted());
        assertTrue(phi.isDeleted());
        assertTrue(graph.verify());
    }

    /** Unused guards survive exactly when their anchors are reachable. */
    @Test
    public void testGuardReachability() {
        StructuredGraph graph = graph();
        LogicConstantNode condition = LogicConstantNode.tautology(graph);
        GuardNode live = graph.addWithoutUnique(new GuardNode(condition, graph.start(), DeoptimizationReason.UnreachedCode,
                        DeoptimizationAction.InvalidateReprofile, false, SpeculationLog.NO_SPECULATION, null));
        BeginNode deadAnchor = graph.add(new BeginNode());
        GuardNode dead = graph.addWithoutUnique(new GuardNode(condition, deadAnchor, DeoptimizationReason.UnreachedCode,
                        DeoptimizationAction.InvalidateReprofile, false, SpeculationLog.NO_SPECULATION, null));
        new DeadCodeEliminationPhase().apply(graph);
        assertTrue(live.isAlive());
        assertTrue(condition.isAlive());
        assertTrue(dead.isDeleted());
        assertTrue(deadAnchor.isDeleted());
        Assert.assertEquals(1, condition.getUsageCount());
        assertTrue(graph.verify());
    }

    /** Removal callbacks must not see stale dead usages on a surviving input. */
    @Test
    @SuppressWarnings("try")
    public void testRemovalListener() {
        StructuredGraph graph = graph();
        ParameterNode input = graph.getNodes(ParameterNode.TYPE).first();
        List<Node> dead = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            dead.add(graph.addWithoutUnique(new AddNode(input, input)));
        }
        List<Node> removed = new ArrayList<>();
        NodeEventListener listener = new NodeEventListener() {
            @Override
            public void nodeRemoved(Node node) {
                for (Node usage : input.usages()) {
                    assertTrue(usage.isAlive());
                }
                if (dead.contains(node)) {
                    removed.add(node);
                }
            }
        };
        try (NodeEventScope scope = graph.trackNodeEvents(listener)) {
            new DeadCodeEliminationPhase().apply(graph);
        }
        Assert.assertEquals(dead.size(), removed.size());
        assertTrue(removed.containsAll(dead));
        assertTrue(graph.verify());
    }

    /** DCE leaves an entirely reachable graph and its usages unchanged. */
    @Test
    public void testNoDeadNodes() {
        StructuredGraph graph = graph();
        List<Node> nodes = graph.getNodes().snapshot();
        ParameterNode input = graph.getNodes(ParameterNode.TYPE).first();
        List<Node> usages = input.usages().snapshot();
        new DeadCodeEliminationPhase().apply(graph);
        Assert.assertEquals(nodes, graph.getNodes().snapshot());
        Assert.assertEquals(usages, input.usages().snapshot());
        assertTrue(graph.verify());
    }
}
