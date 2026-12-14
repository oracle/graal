/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.test.junit.hosted;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import org.graalvm.collections.EconomicSet;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.foreign.phases.SubstrateOptimizeSharedArenaAccessPhase;
import com.oracle.svm.core.foreign.phases.SubstrateOptimizeSharedArenaAccessPhase.OptimizeSharedArenaConfig;
import com.oracle.svm.core.nodes.foreign.ScopedMethodNode;

import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.nodes.ReturnNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.cfg.ControlFlowGraph;
import jdk.graal.compiler.phases.tiers.MidTierContext;

public class SharedArenaScopeRestorationTest extends GraalCompilerTest {

    public static int branch(int value) {
        if (value == 0) {
            return 1;
        }
        return 2;
    }

    private void checkScopeRestoration(int nesting) throws Throwable {
        StructuredGraph graph = parseEager("branch", AllowAssumptions.YES);
        Assert.assertEquals("Fixture must have two sibling return paths", 2, graph.getNodes(ReturnNode.TYPE).count());

        ScopedMethodNode[] starts = new ScopedMethodNode[nesting];
        for (int i = 0; i < nesting; i++) {
            starts[i] = graph.add(new ScopedMethodNode());
            graph.addAfterFixed(i == 0 ? graph.start() : starts[i - 1], starts[i]);
        }
        for (ReturnNode ret : graph.getNodes(ReturnNode.TYPE).snapshot()) {
            for (int i = nesting - 1; i >= 0; i--) {
                graph.addBeforeFixed(ret, graph.add(new ScopedMethodNode(starts[i])));
            }
        }
        Assert.assertTrue(graph.verify());
        Assert.assertEquals(nesting * 3, graph.getNodes().filter(ScopedMethodNode.class).count());

        ControlFlowGraph cfg = ControlFlowGraph.newBuilder(graph).modifiableBlocks(true).connectBlocks(true).computeFrequency(true).computeLoops(true).computeDominators(true)
                        .computePostdominators(true).build();
        // Exercise the production scope traversal without a memory access or a full image build.
        Method enumerate = SubstrateOptimizeSharedArenaAccessPhase.class.getDeclaredMethod("enumerateScopedAccesses", OptimizeSharedArenaConfig.class,
                        ControlFlowGraph.class, MidTierContext.class, EconomicSet.class);
        enumerate.setAccessible(true);
        try {
            Assert.assertNull(enumerate.invoke(null, (OptimizeSharedArenaConfig) method -> true, cfg, getDefaultMidTierContext(), EconomicSet.create()));
        } catch (InvocationTargetException exception) {
            throw exception.getCause();
        }
    }

    @Test
    public void oneClosedScopeRestoresAcrossSiblingBlocks() throws Throwable {
        checkScopeRestoration(1);
    }

    @Test
    public void twoClosedScopesRestoreAcrossSiblingBlocks() throws Throwable {
        checkScopeRestoration(2);
    }

    @Test
    public void threeClosedScopesRestoreAcrossSiblingBlocks() throws Throwable {
        checkScopeRestoration(3);
    }
}
