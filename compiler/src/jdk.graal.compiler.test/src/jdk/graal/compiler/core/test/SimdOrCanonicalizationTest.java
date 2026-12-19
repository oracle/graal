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

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.StampPair;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ParameterNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.OrNode;
import jdk.graal.compiler.nodes.calc.ReinterpretNode;
import jdk.graal.compiler.vector.nodes.simd.SimdStamp;

public final class SimdOrCanonicalizationTest extends GraalCompilerTest {
    private final StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext()).build();

    private ValueNode parameter(int index, int bits) {
        return graph.addWithoutUnique(new ParameterNode(index, StampPair.createSingle(SimdStamp.broadcast(IntegerStamp.create(bits), 128 / bits))));
    }

    private ValueNode reinterpret(ValueNode input, int bits) {
        SimdStamp stamp = SimdStamp.broadcast(IntegerStamp.create(bits), 128 / bits);
        return graph.addOrUniqueWithInputs(ReinterpretNode.create(stamp, input, NodeView.DEFAULT));
    }

    @Test
    public void testReinterpretResult() {
        ValueNode x = parameter(0, Long.SIZE);
        ValueNode y = parameter(1, Long.SIZE);
        OrNode or = graph.unique(new OrNode(reinterpret(x, Short.SIZE), reinterpret(y, Short.SIZE)));
        ValueNode result = or.canonical(null, or.getX(), or.getY());
        Assert.assertTrue(result instanceof ReinterpretNode);
        Assert.assertTrue(or.stamp(NodeView.DEFAULT).isCompatible(result.stamp(NodeView.DEFAULT)));
        OrNode inner = (OrNode) ((ReinterpretNode) result).getValue();
        Assert.assertSame(x, inner.getX());
        Assert.assertSame(y, inner.getY());
    }

    @Test
    public void testDifferentInputLanes() {
        ValueNode x = reinterpret(parameter(0, Long.SIZE), Byte.SIZE);
        ValueNode y = reinterpret(parameter(1, Integer.SIZE), Byte.SIZE);
        OrNode or = graph.unique(new OrNode(x, y));
        Assert.assertSame(or, or.canonical(null, x, y));
    }

    @Test
    public void testSharedReinterpret() {
        ValueNode x = reinterpret(parameter(0, Long.SIZE), Byte.SIZE);
        ValueNode y = reinterpret(parameter(1, Long.SIZE), Byte.SIZE);
        OrNode or = graph.unique(new OrNode(x, y));
        graph.unique(new OrNode(x, parameter(2, Byte.SIZE)));
        Assert.assertSame(or, or.canonical(null, x, y));
    }
}
