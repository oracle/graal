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

import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.common.type.StampPair;
import jdk.graal.compiler.core.common.type.TypeReference;
import jdk.graal.compiler.nodes.FixedGuardNode;
import jdk.graal.compiler.nodes.ParameterNode;
import jdk.graal.compiler.nodes.PiNode;
import jdk.graal.compiler.nodes.ReturnNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.debug.BlackholeNode;
import jdk.graal.compiler.nodes.extended.LoadHubOrNullNode;
import jdk.graal.compiler.nodes.java.InstanceOfNode;
import jdk.vm.ci.meta.DeoptimizationAction;
import jdk.vm.ci.meta.DeoptimizationReason;

/**
 * Exercises nullable hub lookups on different refinements of the same receiver.
 */
public class LoadHubOrNullPiTest extends GraalCompilerTest {

    private static final class A extends Parent {
    }

    private static class Base extends Parent {
    }

    private static final class B extends Base {
    }

    public static int exactTypeChecksSnippet(Object object) {
        if (object instanceof A) {
            return 1;
        }
        if (object == null) {
            return 2;
        }
        Base refined = (Base) object;
        return refined instanceof B ? 3 : 4;
    }

    @Test
    public void exactTypeChecks() {
        test("exactTypeChecksSnippet", new A());
        test("exactTypeChecksSnippet", (Object) null);
        test("exactTypeChecksSnippet", new B());
        test("exactTypeChecksSnippet", new Base());
        test("exactTypeChecksSnippet", new Object());
    }

    private static class Parent {
    }

    public static int piChainSnippet(Object receiver, Class<? extends Parent> type) {
        if (!(receiver instanceof Parent parent)) {
            return 0;
        }
        if (parent instanceof A) {
            return 1;
        }
        if (!type.isInstance(parent)) {
            return 2;
        }
        return type.cast(parent) instanceof B ? 3 : 4;
    }

    @Test
    public void piChain() {
        test("piChainSnippet", null, Base.class);
        test("piChainSnippet", new Object(), Base.class);
        test("piChainSnippet", new A(), Parent.class);
        test("piChainSnippet", new Parent(), Base.class);
        test("piChainSnippet", new B(), Base.class);
        test("piChainSnippet", new Base(), Parent.class);
    }

    @Test
    public void shareNullableLookupsThroughPi() {
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.NO).build();
        ValueNode receiver = graph.addWithoutUnique(new ParameterNode(0, StampPair.createSingle(StampFactory.object())));
        TypeReference type = TypeReference.createTrustedWithoutAssumptions(getMetaAccess().lookupJavaType(Base.class));
        var condition = graph.addOrUniqueWithInputs(InstanceOfNode.createAllowNull(type, receiver, null, null));
        FixedGuardNode guard = graph.add(new FixedGuardNode(condition, DeoptimizationReason.ClassCastException, DeoptimizationAction.InvalidateReprofile));
        ValueNode cast = graph.addOrUniqueWithInputs(PiNode.create(receiver, StampFactory.object(type), guard));

        LoadHubOrNullNode original = graph.unique(new LoadHubOrNullNode(getProviders().getStampProvider(), receiver));
        LoadHubOrNullNode refined = graph.unique(new LoadHubOrNullNode(getProviders().getStampProvider(), cast));
        BlackholeNode use = graph.add(new BlackholeNode(original));
        ReturnNode ret = graph.add(new ReturnNode(refined));
        graph.start().setNext(use);
        use.setNext(guard);
        guard.setNext(ret);

        createCanonicalizerPhase().apply(graph, getProviders());
        Assert.assertSame("Nullable lookups should share the original hub load", original, ret.result());
    }

    @Override
    protected void checkMidTierGraph(StructuredGraph graph) {
        super.checkMidTierGraph(graph);
        int nullableHubs = graph.getNodes().filter(LoadHubOrNullNode.class).count();
        if (graph.method().getName().equals("piChainSnippet")) {
            Assert.assertEquals("The receiver is proven non-null by instanceof", 0, nullableHubs);
        } else {
            Assert.assertEquals("The first exact type check has a nullable receiver", 1, nullableHubs);
        }
    }
}
