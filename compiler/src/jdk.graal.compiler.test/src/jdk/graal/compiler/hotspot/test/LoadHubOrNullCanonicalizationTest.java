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
package jdk.graal.compiler.hotspot.test;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.common.CompressEncoding;
import jdk.graal.compiler.core.common.type.AbstractPointerStamp;
import jdk.graal.compiler.core.common.type.Stamp;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.common.type.StampPair;
import jdk.graal.compiler.core.common.type.TypeReference;
import jdk.graal.compiler.hotspot.nodes.type.KlassPointerStamp;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.ParameterNode;
import jdk.graal.compiler.nodes.ReturnNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.ConditionalNode;
import jdk.graal.compiler.nodes.calc.IsNullNode;
import jdk.graal.compiler.nodes.extended.LoadHubNode;
import jdk.graal.compiler.nodes.extended.LoadHubOrNullNode;
import jdk.vm.ci.meta.JavaConstant;

public class LoadHubOrNullCanonicalizationTest extends HotSpotGraalCompilerTest {
    @Test
    public void nonNullReceiver() {
        StructuredGraph graph = newGraph();
        ValueNode receiver = addParameter(graph, StampFactory.objectNonNull());
        ValueNode lookup = graph.unique(new LoadHubOrNullNode(KlassPointerStamp.klass(), receiver));

        Assert.assertSame(receiver, ((LoadHubNode) canonicalizeResult(graph, lookup)).getValue());
    }

    @Test
    public void createWithNonNullReceiver() {
        StructuredGraph graph = newGraph();
        ValueNode receiver = addParameter(graph, StampFactory.objectNonNull());
        Assert.assertSame(receiver, ((LoadHubNode) LoadHubOrNullNode.create(receiver, getProviders())).getValue());

        var type = getMetaAccess().lookupJavaType(String.class);
        ValueNode exactReceiver = graph.addWithoutUnique(new ParameterNode(1, StampPair.createSingle(StampFactory.objectNonNull(TypeReference.createExactTrusted(type)))));
        Assert.assertEquals(getConstantReflection().asObjectHub(type), LoadHubOrNullNode.create(exactReceiver, getProviders()).asConstant());
    }

    @Test
    public void nullReceiverWithCompressedHub() {
        StructuredGraph graph = newGraph();
        ValueNode receiver = ConstantNode.forConstant(JavaConstant.NULL_POINTER, getMetaAccess(), graph);
        AbstractPointerStamp hubStamp = KlassPointerStamp.klass().compressed(new CompressEncoding(0, 3));
        ValueNode lookup = graph.unique(new LoadHubOrNullNode(hubStamp, receiver));

        Assert.assertEquals(hubStamp.nullConstant(), canonicalizeResult(graph, lookup).asConstant());
    }

    @Test
    public void exactNullableReceiver() {
        StructuredGraph graph = newGraph();
        var type = getMetaAccess().lookupJavaType(String.class);
        ValueNode receiver = addParameter(graph, StampFactory.object(TypeReference.createExactTrusted(type)));
        ValueNode lookup = graph.unique(new LoadHubOrNullNode(KlassPointerStamp.klass(), receiver));
        var select = (ConditionalNode) canonicalizeResult(graph, lookup);

        Assert.assertSame(receiver, ((IsNullNode) select.condition()).getValue());
        Assert.assertEquals(KlassPointerStamp.klass().nullConstant(), select.trueValue().asConstant());
        Assert.assertEquals(getConstantReflection().asObjectHub(type), select.falseValue().asConstant());
    }

    @Test
    public void nullTestOnHub() {
        StructuredGraph graph = newGraph();
        ValueNode receiver = addParameter(graph, StampFactory.object());
        ValueNode lookup = graph.unique(new LoadHubOrNullNode(KlassPointerStamp.klass(), receiver));
        IsNullNode isNull = graph.unique(new IsNullNode(lookup));
        ValueNode result = graph.unique(new ConditionalNode(isNull));
        var select = (ConditionalNode) canonicalizeResult(graph, result);

        Assert.assertSame(receiver, ((IsNullNode) select.condition()).getValue());
        Assert.assertFalse(lookup.isAlive());
    }

    private StructuredGraph newGraph() {
        return new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.NO).build();
    }

    private static ValueNode addParameter(StructuredGraph graph, Stamp stamp) {
        return graph.addWithoutUnique(new ParameterNode(0, StampPair.createSingle(stamp)));
    }

    private ValueNode canonicalizeResult(StructuredGraph graph, ValueNode result) {
        ReturnNode ret = graph.add(new ReturnNode(result));
        graph.start().setNext(ret);
        createCanonicalizerPhase().apply(graph, getProviders());
        return ret.result();
    }
}
