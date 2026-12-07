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

import static jdk.graal.compiler.loop.phases.LoopPeelingPhase.Options.IterativePeelingLimit;

import java.util.ListIterator;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.core.test.TestPhase;
import jdk.graal.compiler.debug.DebugOptions;
import jdk.graal.compiler.duplication.phases.simulation.DuplicationOptions;
import jdk.graal.compiler.loop.phases.LoopPeelingPhase;
import jdk.graal.compiler.loop.phases.SimulationBasedLoopPeeling;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.contract.NodeCostUtil;
import jdk.graal.compiler.phases.tiers.HighTierContext;
import jdk.graal.compiler.phases.tiers.Suites;

/**
 * Tests that simulation-based peeling shares a graph-size check across candidate loops.
 */
public class LoopPeelingGraphSizeTest extends GraalCompilerTest {

    /**
     * The graph size immediately before the high-tier peeling phase in the most recent compilation.
     */
    private int sizeBeforePeeling;

    /**
     * The expected number of candidates that reach high-tier peeling simulation in the current run.
     */
    private int expectedSimulations;

    /**
     * Two counted loops in the same compilation.
     */
    public static int twoLoops(int[] a, int[] b, int limit) {
        int sum = 0;
        for (int i = 0; i < limit; i++) {
            sum += GraalDirectives.sideEffect(a[i]);
        }
        for (int i = 0; i < limit; i++) {
            sum += GraalDirectives.sideEffect(b[i]);
        }
        return sum;
    }

    /**
     * Checks that two candidate loops share one graph-size computation in a single round.
     */
    @Test
    public void oneSizeCheckForTwoLoops() {
        testGraphSizeChecks(1);
    }

    /**
     * Checks that each of two peeling rounds computes its own graph-size estimate.
     */
    @Test
    public void sizeCheckRecomputedForNextRound() {
        testGraphSizeChecks(2);
    }

    /**
     * Provides a constant counted loop followed by a loop with a dynamic start and limit.
     */
    public static int growingTripCountGraph(int start, int limit) {
        int sum = 0;
        for (int i = 0; i < 32; i++) {
            sum += GraalDirectives.sideEffect(i);
        }
        for (int i = start; i < limit; i++) {
            sum += GraalDirectives.sideEffect(i);
        }
        return sum;
    }

    /**
     * Checks that trip-count nodes added for the second candidate can exhaust the size budget.
     */
    @Test
    public void graphCrossesSizeLimitWithinRound() {
        OptionValues options = new OptionValues(getInitialOptions(),
                        DebugOptions.Counters, LoopPeelingPhase.GraphSizeChecks.getName() + "," + SimulationBasedLoopPeeling.PeelingSimulations.getName(),
                        GraalOptions.FullUnroll, false,
                        SimulationBasedLoopPeeling.Options.SimulationBasedLoopPeeling, true,
                        SimulationBasedLoopPeeling.Options.PeelingConsideredMinRelativeFrequency, 0D,
                        SimulationBasedLoopPeeling.Options.PeelingConsideredMinLoopIterations, 0D,
                        IterativePeelingLimit, 1,
                        DuplicationOptions.MaxGraphSizeNodeCost, Integer.MAX_VALUE);
        expectedSimulations = 2;
        test(options, "growingTripCountGraph", 3, 10);
        Assert.assertTrue("the first graph must provide a positive size budget", sizeBeforePeeling > 0);
        expectedSimulations = 1;
        test(new OptionValues(options, DuplicationOptions.MaxGraphSizeNodeCost, sizeBeforePeeling), "growingTripCountGraph", 3, 10);
    }

    /**
     * Measures the graph size immediately before the regular peeling phase.
     */
    @Override
    protected Suites createSuites(OptionValues options) {
        Suites suites = super.createSuites(options);
        ListIterator<BasePhase<? super HighTierContext>> peeling = suites.getHighTier().findPhase(LoopPeelingPhase.class);
        Assert.assertNotNull("high tier must include loop peeling", peeling);
        peeling.previous();
        peeling.add(new TestPhase() {
            @Override
            protected void run(StructuredGraph graph) {
                sizeBeforePeeling = NodeCostUtil.computeGraphSize(graph);
            }
        });
        return suites;
    }

    /**
     * Compiles two loops that exceed the graph-size limit in every selection round.
     */
    private void testGraphSizeChecks(int iterations) {
        OptionValues options = new OptionValues(getInitialOptions(),
                        DebugOptions.Counters, LoopPeelingPhase.GraphSizeChecks.getName(),
                        SimulationBasedLoopPeeling.Options.SimulationBasedLoopPeeling, true,
                        SimulationBasedLoopPeeling.Options.PeelingConsideredMinRelativeFrequency, 0D,
                        SimulationBasedLoopPeeling.Options.PeelingConsideredMinLoopIterations, 0D,
                        IterativePeelingLimit, iterations,
                        DuplicationOptions.MaxGraphSizeNodeCost, 0);
        test(options, "twoLoops", new int[]{1, 2, 3}, new int[]{4, 5, 6}, 3);
    }

    /**
     * Checks that candidate selection uses one whole-graph scan per round. Verifies that an
     * initially over-budget graph is never peeled and that a candidate is skipped if its trip-count
     * nodes push the graph over budget before simulation.
     */
    @Override
    protected void checkHighTierGraph(StructuredGraph graph) {
        if (graph.method().getName().equals("growingTripCountGraph")) {
            Assert.assertEquals("trip-count growth should block the second simulation only with the measured limit",
                            expectedSimulations, SimulationBasedLoopPeeling.PeelingSimulations.getCurrentValue(graph.getDebug()));
            Assert.assertEquals("both candidates must share one full size scan", 1, LoopPeelingPhase.GraphSizeChecks.getCurrentValue(graph.getDebug()));
            return;
        }
        Assert.assertEquals("both loops must survive to the end of high tier", 2, graph.getNodes(LoopBeginNode.TYPE).count());
        for (LoopBeginNode loop : graph.getNodes(LoopBeginNode.TYPE)) {
            Assert.assertEquals("the graph exceeds the peeling size limit", 0, loop.peelings());
        }
        long expectedChecks = IterativePeelingLimit.getValue(graph.getOptions());
        Assert.assertEquals("one graph-size check per round should serve both candidates", expectedChecks, LoopPeelingPhase.GraphSizeChecks.getCurrentValue(graph.getDebug()));
    }
}
