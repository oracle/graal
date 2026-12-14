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
package jdk.graal.compiler.loop.test;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.loop.phases.LoopPeelingPhase;
import jdk.graal.compiler.loop.phases.LoopRotationPhase;
import jdk.graal.compiler.loop.phases.SimulationBasedLoopPeeling;
import jdk.graal.compiler.nodes.GuardNode;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.ProfileData.ProfileSource;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.calc.IntegerEqualsNode;
import jdk.graal.compiler.nodes.loop.LoopPolicies;
import jdk.graal.compiler.options.OptionValues;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * Tests counted-loop analysis before peeling invalidates cached CFG dominance information.
 */
public class LoopPeelingCountedLoopCachingTest extends GraalCompilerTest {

    private static volatile int stop;

    /**
     * Reproduces a false counted-loop proof after peeling the first loop.
     * <p>
     * The peeled copy reaches the original first loop's entry on the {@code start < limit} true
     * edge. The false edge bypasses that entry and reaches the second loop. The cached CFG still
     * treats the original entry as a dominator of the second loop, so counted-loop detection can
     * incorrectly use {@code start < limit} to prove the required {@code start <= limit}. Reaching
     * the second loop actually implies {@code start >= limit}, and for {@code start > limit} its
     * counter can wrap before reaching {@code limit}.
     * <p>
     * The early return gives the second loop two exits. Peeling adjusts the equality exit's
     * probability only if the loop is classified as counted.
     */
    public static int unprotectedEquality(int start, int limit) {
        int sum = 0;
        do {
            int value = stop;
            if (value == 1) {
                return sum;
            }
            sum += value;
        } while (start < limit);
        int secondSum = 0;
        for (int i = start; i != limit; i++) {
            if (stop == 2) {
                return -2;
            }
            secondSum += i;
        }
        return sum + secondSum;
    }

    /**
     * Checks that the second loop is not incorrectly considered counted (it should retain its
     * profile) with the default policy, forced peeling, and simulation-based peeling.
     */
    @Test
    public void testUnprotectedEquality() {
        OptionValues options = new OptionValues(getInitialOptions(), GraalOptions.FullUnroll, false,
                        GraalOptions.PartialUnroll, false, GraalOptions.LoopUnswitch, false,
                        LoopRotationPhase.Options.LoopRotation, false,
                        LoopPeelingPhase.Options.IterativePeelingLimit, 1, GraalOptions.MinimumPeelFrequency, 0.0f);
        ResolvedJavaMethod method = getResolvedJavaMethod("unprotectedEquality");
        compile(method, null, new OptionValues(options,
                        LoopPolicies.Options.PeelALot, false, SimulationBasedLoopPeeling.Options.SimulationBasedLoopPeeling, false));
        compile(method, null, new OptionValues(options,
                        LoopPolicies.Options.PeelALot, true, SimulationBasedLoopPeeling.Options.SimulationBasedLoopPeeling, true));
        compile(method, null, new OptionValues(options,
                        LoopPolicies.Options.PeelALot, false, SimulationBasedLoopPeeling.Options.SimulationBasedLoopPeeling, true,
                        SimulationBasedLoopPeeling.Options.PeelingConsideredMinRelativeFrequency, 0D,
                        SimulationBasedLoopPeeling.Options.PeelingConsideredMinLoopIterations, 0D));
    }

    @Override
    protected void checkHighTierGraph(StructuredGraph graph) {
        Assert.assertEquals("the guard-free reuse path must be exercised", 0, graph.getNodes(GuardNode.TYPE).count());
        if (LoopPolicies.Options.PeelALot.getValue(graph.getOptions()) || SimulationBasedLoopPeeling.Options.SimulationBasedLoopPeeling.getValue(graph.getOptions())) {
            int peeledLoops = 0;
            for (LoopBeginNode loop : graph.getNodes(LoopBeginNode.TYPE)) {
                if (loop.peelings() == 1) {
                    peeledLoops++;
                }
            }
            Assert.assertEquals("both original loops must be peeled in the same round", 2, peeledLoops);
        }
        Assert.assertEquals("both source loops must survive high tier", 2, graph.getNodes(LoopBeginNode.TYPE).count());
        ValueNode limit = graph.getParameter(1);
        int equalityExits = 0;
        for (IfNode branch : graph.getNodes(IfNode.TYPE)) {
            if (branch.condition() instanceof IntegerEqualsNode equality &&
                            (equality.getX() == limit && equality.getY() instanceof ValuePhiNode || equality.getY() == limit && equality.getX() instanceof ValuePhiNode)) {
                equalityExits++;
                Assert.assertEquals("the unprotected equality exit must retain its profile source", ProfileSource.UNKNOWN, branch.getProfileData().getProfileSource());
                Assert.assertEquals("the unprotected equality exit must retain its probability", 0.5, branch.getTrueSuccessorProbability(), 0.0);
            }
        }
        Assert.assertEquals("the remaining equality loop must have one limit test", 1, equalityExits);
    }
}
