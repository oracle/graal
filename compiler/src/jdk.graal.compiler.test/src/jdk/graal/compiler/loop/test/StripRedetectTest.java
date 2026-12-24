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

import java.lang.reflect.Method;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.phases.MidTier;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.debug.Assertions;
import jdk.graal.compiler.java.BytecodeParserOptions;
import jdk.graal.compiler.loop.phases.CountedStripMiningPhase;
import jdk.graal.compiler.loop.phases.LoopInversionPhase;
import jdk.graal.compiler.loop.phases.LoopRotationPhase;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.EndNode;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.LoopEndNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.calc.AddNode;
import jdk.graal.compiler.nodes.calc.LeftShiftNode;
import jdk.graal.compiler.nodes.loop.DerivedScaledInductionVariable;
import jdk.graal.compiler.nodes.loop.Loop;
import jdk.graal.compiler.nodes.loop.LoopsData;
import jdk.graal.compiler.nodes.util.GraphUtil;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.common.LazyValue;
import jdk.graal.compiler.phases.tiers.MidTierContext;
import jdk.graal.compiler.phases.tiers.Suites;
import jdk.graal.compiler.vector.phases.LoopVectorizationPhase;

public class StripRedetectTest extends GraalCompilerTest {

    @BytecodeParserForceInline
    private static long loopWithTailExit(int start, int limit, int stride) {
        long sum = 0;
        int count = 0;
        for (int i = start; i != limit; i += stride) {
            sum += i;
            if (++count >= 200) {
                break;
            }
        }
        return sum * 31 + count;
    }

    public static long alignedHeadWithTailExit(int offset) {
        return loopWithTailExit(Integer.MIN_VALUE | (offset & 0x7fff_fffe), 0, 2);
    }

    public static long headWithUnknownAlignment(int offset) {
        return loopWithTailExit(Integer.MIN_VALUE | offset, 0, 2);
    }

    public static long mixedHeadLoops(int start, int offset) {
        long skipped = loopWithTailExit(start & ~1, Integer.MAX_VALUE - 1, 6);
        long accepted = loopWithTailExit(Integer.MIN_VALUE | (offset & 0x7fff_fffe), 0, 2);
        return skipped + accepted;
    }

    private OptionValues options() {
        return new OptionValues(getInitialOptions(),
                        GraalOptions.LoopPeeling, false,
                        GraalOptions.FullUnroll, false,
                        GraalOptions.PartialUnroll, false,
                        GraalOptions.LoopUnswitch, false,
                        LoopInversionPhase.Options.LoopInversion, false,
                        LoopRotationPhase.Options.LoopRotation, false,
                        LoopVectorizationPhase.Options.VectorizeLoops, false,
                        MidTier.Options.StripMineCountedLoops, true,
                        MidTier.Options.StripMineNonCountedLoops, false,
                        CountedStripMiningPhase.Options.StripMineALot, true,
                        CountedStripMiningPhase.Options.CountedStripMiningInnerLoopTrips, 10);
    }

    private void assertStripMinedCount(String snippet, OptionValues options, int expectedCount) {
        StructuredGraph graph = getFinalGraph(getResolvedJavaMethod(snippet), options);
        Assert.assertTrue("The compilation must retain the loop", graph.getNodes(LoopBeginNode.TYPE).isNotEmpty());
        int mined = 0;
        for (LoopBeginNode loop : graph.getNodes(LoopBeginNode.TYPE)) {
            if (loop.isCountedStripMinedInner()) {
                mined++;
            }
        }
        Assert.assertEquals(snippet, expectedCount, mined);
    }

    @Test
    public void testPreserveHeadWithTailExit() {
        OptionValues options = new OptionValues(options(), CountedStripMiningPhase.Options.StripMineInvertedLoops, false);
        assertStripMinedCount("alignedHeadWithTailExit", options, 1);
        // The small offset reaches the tail exit, while starting at -4 reaches the head exit.
        test(options, "alignedHeadWithTailExit", 0);
        test(options, "alignedHeadWithTailExit", 0x7fff_fffc);
    }

    @Test
    public void testHeadNeedsAlignedStart() {
        OptionValues options = new OptionValues(options(), CountedStripMiningPhase.Options.StripMineInvertedLoops, false);
        assertStripMinedCount("headWithUnknownAlignment", options, 0);
        test(options, "headWithUnknownAlignment", -3);
        test(options, "headWithUnknownAlignment", -4);
    }

    private CountedStripMiningPhase advanceToStripMining(StructuredGraph graph, MidTierContext context) {
        Suites suites = createSuites(graph.getOptions());
        suites.getHighTier().apply(graph, getDefaultHighTierContext());
        for (BasePhase<? super MidTierContext> phase : suites.getMidTier().getPhases()) {
            if (phase instanceof CountedStripMiningPhase stripMining) {
                return stripMining;
            }
            phase.apply(graph, context);
        }
        throw new AssertionError("Counted strip mining must run");
    }

    @Test
    public void testSkipChangedExit() {
        OptionValues options = options();
        StructuredGraph graph = parseEager("mixedHeadLoops", StructuredGraph.AllowAssumptions.YES, options);
        MidTierContext context = getDefaultMidTierContext();
        CountedStripMiningPhase phase = advanceToStripMining(graph, context);
        // The even counter's upper bound proves the head test before widening. Stride six
        // alone cannot establish that it hits the limit. The count-based tail is a different exit.
        LoopsData loops = context.getLoopsDataProvider().getLoopsData(graph);
        loops.detectCountedLoops();
        Assert.assertEquals("Expected both loops at strip mining", 2, loops.countedLoops().size());
        Loop loop = loops.countedLoops().stream().filter(candidate -> candidate.counted().getLimit().isJavaConstant() &&
                        candidate.counted().getLimit().asJavaConstant().asInt() == Integer.MAX_VALUE - 1).findFirst().orElseThrow(() -> new AssertionError(
                                        "Expected the loop with the upper-bound exit"));
        Assert.assertFalse("Expected a counted head", loop.counted().isInverted());
        // Strip mining reuses the original header for the inner loop.
        LoopBeginNode originalHeader = loop.loopBegin();
        var originalPhi = loop.counted().getBodyIV().valueNode();
        var originalStamp = originalPhi.stamp(NodeView.DEFAULT);
        Assert.assertTrue("Expected a loop-carried counter: " + originalPhi, originalHeader.isPhiAtMerge(originalPhi));
        phase.apply(graph, context);
        Assert.assertFalse("A changed exit must be skipped", originalHeader.isCountedStripMinedInner());
        Assert.assertTrue("Skipping the loop must preserve its original phi: " + originalPhi, originalPhi.isAlive());
        Assert.assertEquals("Skipping the loop must preserve its counter stamp", originalStamp, originalPhi.stamp(NodeView.DEFAULT));
        Assert.assertEquals("The other loop must still strip-mine", 1L, graph.getNodes(LoopBeginNode.TYPE).stream().filter(LoopBeginNode::isCountedStripMinedInner).count());
        test(options, "mixedHeadLoops", Integer.MAX_VALUE - 7, 0);
        test(options, "mixedHeadLoops", Integer.MAX_VALUE - 3, 0x7fff_fffc);
    }

    public static long headWithBasicTailCounter(int unused) {
        long sum = 0;
        int count = 0;
        for (int i = Integer.MIN_VALUE; i != 0; i += 2) {
            sum += i;
            if (count++ >= 199) {
                break;
            }
        }
        return sum * 31 + count;
    }

    public static int shiftedCounter(int start, int limit) {
        int sum = 0;
        for (int i = start; i < limit; i++) {
            sum += i << 1;
        }
        return sum;
    }

    @Test
    public void testSchedulePreservesScale() throws ReflectiveOperationException {
        StructuredGraph graph = parseEager("shiftedCounter", StructuredGraph.AllowAssumptions.NO);
        LeftShiftNode shift = graph.getNodes().filter(LeftShiftNode.class).first();
        Loop loop = getDefaultHighTierContext().getLoopsDataProvider().getLoopsData(graph).loops().getFirst();
        var iv = (DerivedScaledInductionVariable) loop.getInductionVariables().get(shift);
        // The shift uses the distance 1. Only the induction variable references the scale 2.
        Assert.assertEquals("Expected a scale of two for a one-bit shift", 2, iv.getScale().asJavaConstant().asInt());
        Assert.assertTrue("The scale must have no graph users", iv.getScale().hasNoUsages());

        graph.clearLastSchedule();
        Method schedule = CountedStripMiningPhase.class.getDeclaredMethod("lazyEarliestSchedule", StructuredGraph.class);
        schedule.setAccessible(true);
        Assert.assertNotNull("Expected an earliest schedule", ((LazyValue<?>) schedule.invoke(null, graph)).get());
        Assert.assertTrue("Scheduling must keep the scale alive for safepoint analysis", iv.getScale().isAlive());
        Assert.assertTrue("The initial value must be usable after scheduling", iv.initNode().isAlive());
    }

    @Test
    public void testWidenLoopCarriedCounter() throws ReflectiveOperationException {
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext()).build();
        LoopBeginNode loop = graph.add(new LoopBeginNode());
        EndNode entry = graph.add(new EndNode());
        graph.start().setNext(entry);
        loop.addForwardEnd(entry);
        loop.setNext(graph.add(new LoopEndNode(loop)));

        IntegerStamp bounded = IntegerStamp.create(32, 0, 7);
        ValuePhiNode previous = graph.addWithoutUnique(new ValuePhiNode(bounded, loop));
        ValuePhiNode counter = graph.addWithoutUnique(new ValuePhiNode(bounded, loop));
        ConstantNode zero = ConstantNode.forInt(0, graph);
        AddNode next = graph.addWithoutUnique(new AddNode(counter, ConstantNode.forInt(1, graph)));
        previous.addInput(zero);
        previous.addInput(counter);
        counter.addInput(zero);
        counter.addInput(next);
        Assert.assertSame("Visit the previous-value phi first", previous, loop.valuePhis().first());

        Method widen = CountedStripMiningPhase.class.getDeclaredMethod("widenPhisForStripMining", LoopBeginNode.class);
        widen.setAccessible(true);
        widen.invoke(null, loop);

        IntegerStamp unrestricted = bounded.unrestricted();
        Assert.assertEquals("A phi used as a backedge must stay unrestricted until the rewrite", unrestricted, counter.stamp(NodeView.DEFAULT));
        Assert.assertEquals("Re-infer arithmetic backedges using the unrestricted counter", unrestricted, next.stamp(NodeView.DEFAULT));
    }

    @Test
    public void testPreserveHeadWithBasicTailCounter() {
        OptionValues options = new OptionValues(options(), CountedStripMiningPhase.Options.StripMineInvertedLoops, false);
        assertStripMinedCount("headWithBasicTailCounter", options, 1);
        test(options, "headWithBasicTailCounter", 0);
    }

    public static long preparedTail(int n, int[] values) {
        int limit = (n & 255) + 32;
        int i = 0;
        long sum = 0;
        do {
            values[i & 7] = i;
            sum += values[(i + 1) & 7];
            i++;
        } while (i < limit);
        return sum * 31 + values[0];
    }

    @Test
    public void testUnscheduledBackedge() {
        OptionValues options = new OptionValues(options(), CountedStripMiningPhase.Options.StripMineInvertedLoops, true, Assertions.Options.DetailedAsserts, false);
        StructuredGraph graph = parseEager("preparedTail", StructuredGraph.AllowAssumptions.YES, options);
        MidTierContext context = getDefaultMidTierContext();
        CountedStripMiningPhase phase = advanceToStripMining(graph, context);
        LoopBeginNode header = graph.getNodes(LoopBeginNode.TYPE).first();
        // A dead phi cycle has no fixed user to pull its backedge into the earliest schedule.
        ConstantNode zero = ConstantNode.forInt(0, graph);
        ValuePhiNode dead = graph.addWithoutUnique(new ValuePhiNode(zero.stamp(NodeView.DEFAULT).unrestricted(), header));
        dead.addInput(zero);
        dead.addInput(graph.addWithoutUnique(new AddNode(dead, ConstantNode.forInt(13, graph))));
        phase.apply(graph, context);
        Assert.assertFalse("Skip a loop whose backedge dominance cannot be established", header.isCountedStripMinedInner());
    }

    @Test
    public void testPreparedTailStillMined() {
        OptionValues options = new OptionValues(options(), CountedStripMiningPhase.Options.StripMineInvertedLoops, true);
        assertStripMinedCount("preparedTail", options, 1);
        OptionValues headOnly = new OptionValues(options, CountedStripMiningPhase.Options.StripMineInvertedLoops, false);
        assertStripMinedCount("preparedTail", headOnly, 0);
        for (int n : new int[]{0, 1, 200, 255}) {
            test(options, "preparedTail", n, supply(() -> new int[8]));
        }
    }

    /**
     * Use explicit branch probabilities so the default strip-mining heuristic sees the same
     * producer and consumer loop shapes regardless of how the VM profiles the test.
     */
    public static long exposedHeadAfterProxyRemoval(int[] array, int seed, int stop, int start, int limit, long tailLimit) {
        if (tailLimit <= 0 || array == null) {
            return -1;
        }
        int warm = seed & 7;
        long sum = 0;
        int lengthAtExit;
        int nextLengthAtExit;
        for (;;) {
            warm = (warm + 1) & 7;
            sum += warm;
            if (GraalDirectives.injectBranchProbability(0.045, warm == stop)) {
                return -sum;
            }
            if (GraalDirectives.injectBranchProbability(0.43, (warm & 1) != 0)) {
                continue;
            }
            lengthAtExit = array.length;
            nextLengthAtExit = lengthAtExit + 1;
            if (GraalDirectives.injectBranchProbability(0.25, warm == 0)) {
                break;
            }
        }

        long trips = 0;
        int i = start;
        do {
            // Removing the producer's exit proxies exposes the identity and then the head exit.
            if (GraalDirectives.injectBranchProbability(GraalDirectives.SLOWPATH_PROBABILITY, (nextLengthAtExit - lengthAtExit - 1) * i != 0)) {
                return -1;
            }
            if (GraalDirectives.injectBranchProbability(0.001, i >= limit)) {
                return sum;
            }
            sum += i++;
        } while (GraalDirectives.injectIterationCount(2_000, ++trips < tailLimit));
        return sum;
    }

    @Test
    public void testSkipNewlyExposedHead() {
        OptionValues options = getInitialOptions();
        Assume.assumeTrue("Counted loop strip mining must remain enabled", MidTier.Options.StripMineCountedLoops.getValue(options));
        Assume.assumeTrue("Escape analysis must remain enabled", GraalOptions.PartialEscapeAnalysis.getValue(options));
        Assume.assumeTrue("Read elimination must remain enabled", GraalOptions.OptReadElimination.getValue(options));
        Assume.assumeFalse("Use default strip-mining profitability", CountedStripMiningPhase.Options.StripMineALot.getValue(options));
        Assume.assumeTrue("Inverted loop strip mining must remain enabled", CountedStripMiningPhase.Options.StripMineInvertedLoops.getValue(options));
        int minFrequency = CountedStripMiningPhase.Options.CountedStripMiningMinFrequency.getValue(options);
        Assume.assumeTrue("Use the default strip-mining frequency threshold", minFrequency == CountedStripMiningPhase.Options.CountedStripMiningMinFrequency.getDefaultValue());

        int[] array = new int[4];
        // The structural check needs distinct exit proxies for length and length + 1. Late proxy
        // insertion can expose the head exit before strip mining. Keep the runtime tests below on the caller's options.
        OptionValues shapeOptions = new OptionValues(options, BytecodeParserOptions.ParserCreateProxies, true);
        StructuredGraph graph = parseEager("exposedHeadAfterProxyRemoval", StructuredGraph.AllowAssumptions.YES, shapeOptions);
        MidTierContext context = getDefaultMidTierContext();
        CountedStripMiningPhase phase = advanceToStripMining(graph, context);
        LoopsData loops = context.getLoopsDataProvider().getLoopsData(graph);
        loops.detectCountedLoops();
        // The producer can also have a counted exit, depending on the compiled graph.
        var tailLimit = graph.getParameter(5);
        var consumers = loops.countedLoops().stream().filter(loop -> GraphUtil.unproxify(loop.counted().getLimit()) == tailLimit).toList();
        Assert.assertEquals("Expected one counted consumer with the long tail limit", 1, consumers.size());
        Loop consumer = consumers.getFirst();
        Assert.assertTrue("The redundant branch hides the head exit", consumer.counted().isInverted());
        double frequency = consumer.localLoopFrequency();
        Assert.assertTrue("The consumer must pass the default frequency threshold: " + frequency,
                        frequency >= minFrequency);
        LoopBeginNode header = consumer.loopBegin();
        var tailTest = consumer.counted().getLimitTest();
        var counterPhi = consumer.counted().getBodyIV().valueNode();
        Assert.assertTrue("Expected a loop-carried tail counter: " + counterPhi, header.isPhiAtMerge(counterPhi));
        phase.apply(graph, context);

        Loop surviving = context.getLoopsDataProvider().getLoopsData(graph).loop(header);
        Assert.assertNotNull("The consumer must survive proxy cleanup", surviving);
        Assert.assertTrue("Removing the redundant branch must expose the head exit", surviving.detectCounted() && !surviving.counted().isInverted());
        Assert.assertNotSame("Proxy cleanup must change the selected limit test", tailTest, surviving.counted().getLimitTest());
        Assert.assertFalse("A changed exit must be skipped", header.isCountedStripMinedInner());
        Assert.assertTrue("Reject the changed exit before replacing loop phis: " + counterPhi, counterPhi.isAlive());
        test(options, "exposedHeadAfterProxyRemoval", array, 1, 9, 1, 40, 100L);
        test(options, "exposedHeadAfterProxyRemoval", array, 1, 9, 1, 400, 3L);
        test(options, "exposedHeadAfterProxyRemoval", array, 1, 2, 1, 40, 100L);
        test(options, "exposedHeadAfterProxyRemoval", array, 1, 9, 1, 40, 0L);
        test(options, "exposedHeadAfterProxyRemoval", null, 1, 9, 1, 40, 100L);
    }
}
