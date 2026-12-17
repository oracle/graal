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
package jdk.graal.compiler.phases.common.priorityinline.test;

import java.util.ArrayList;
import java.util.List;
import java.util.ListIterator;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.Equivalence;
import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.test.TestGraphBuilderPhase;
import jdk.graal.compiler.java.GraphBuilderPhase;
import jdk.graal.compiler.nodes.Invoke;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration;
import jdk.graal.compiler.nodes.java.NewInstanceNode;
import jdk.graal.compiler.nodes.spi.CoreProviders;
import jdk.graal.compiler.nodes.util.GraphUtil;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.OptimisticOptimizations;
import jdk.graal.compiler.phases.PhaseSuite;
import jdk.graal.compiler.phases.common.CanonicalizerPhase;
import jdk.graal.compiler.phases.common.inlining.DirectedInliningRules;
import jdk.graal.compiler.phases.common.priorityinline.AbstractPriorityInliningPhase;
import jdk.graal.compiler.phases.common.priorityinline.CallTree;
import jdk.graal.compiler.phases.common.priorityinline.DefaultInliningProvider;
import jdk.graal.compiler.phases.common.priorityinline.DefaultPolicyFactory;
import jdk.graal.compiler.phases.common.priorityinline.Expander;
import jdk.graal.compiler.phases.common.priorityinline.GraphCache;
import jdk.graal.compiler.phases.common.priorityinline.Inliner;
import jdk.graal.compiler.phases.common.priorityinline.InliningMath;
import jdk.graal.compiler.phases.common.priorityinline.InliningProvider;
import jdk.graal.compiler.phases.common.priorityinline.PolicyFactory;
import jdk.graal.compiler.phases.common.priorityinline.PriorityInliningPhase;
import jdk.graal.compiler.phases.common.priorityinline.data.BenefitCostTuple;
import jdk.graal.compiler.phases.common.priorityinline.nodes.CallTreeNode;
import jdk.graal.compiler.phases.common.priorityinline.nodes.InlineCacheNode;
import jdk.graal.compiler.phases.common.priorityinline.nodes.SubgraphNode;
import jdk.graal.compiler.phases.common.priorityinline.tuning.TuningPolicy;
import jdk.graal.compiler.phases.tiers.HighTierContext;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * Tests that an inline cache waits for the call that produces its receiver only when the inlining
 * policy asks for it, that a cache that waits is not charged for the round in which it did not get
 * inlined, that it gets the rounds it waits for, and that the cases of a cache that the call tree
 * refines while the cache is inlined keep the decisions of the round.
 */
public class PriorityInliningReceiverProducerTest extends PriorityInliningTest {

    public interface I {
        int foo();
    }

    public static final class A implements I {
        @Override
        public int foo() {
            return 1;
        }
    }

    public static final class B implements I {
        @Override
        public int foo() {
            return 2;
        }
    }

    @BytecodeParserNeverInline
    public static I create(int i) {
        return (i & 1) == 0 ? new A() : new B();
    }

    @BytecodeParserNeverInline
    public static int wrapper(int i) {
        return create(i).foo();
    }

    public static int caller(int n) {
        int sum = 0;
        for (int i = 0; i < n; i++) {
            sum += wrapper(i);
        }
        return sum;
    }

    /** What the inliner charged and did in one round. */
    private static final class Round {
        long spendingBefore;
        double benefitBefore;
        long spendingAfter;
        double benefitAfter;
        long selectedCost;
        long inlinedCost;
        double inlinedBenefit;
        int postponedCaches;
        /** The adaptive threshold of the postponed cache, and the one that the refunded budget gives. */
        double thresholdOfPostponed = Double.NaN;
        double thresholdFromInlinedCost = Double.NaN;
        /** The inline caches that the round selected and inlined. */
        int inlinedCaches;
        /** The cutoffs left in the call tree at the end of the round. */
        int cutoffsLeft;
        /** The cases that a {@link RefiningCallTree} refined so far, and those still in the tree. */
        int refinedCases;
        int refinedCasesLeft;
    }

    /** Large enough that charging the cache twice moves the over-budget factor of the threshold. */
    private static final int CACHE_COST = 150;

    private static final class RecordingPolicy extends Inliner.DefaultPolicy {
        private final boolean postpone;
        /** Whether the call that creates the receiver is inlined too, in the round of the cache. */
        private final boolean inlineProducer;
        /**
         * The first round that inlines the wrapper. A later round finds the call tree expanded, so
         * no cutoff is left when the wrapper is inlined.
         */
        private final int wrapperRound;
        private final List<Round> rounds = new ArrayList<>();
        private final List<CallTreeNode> selected = new ArrayList<>();
        private int postponeQueries;
        private final EconomicMap<CallTreeNode, BenefitCostTuple> chargedTuple = EconomicMap.create(Equivalence.IDENTITY);

        RecordingPolicy(boolean postpone) {
            this(postpone, false, 1);
        }

        RecordingPolicy(boolean postpone, boolean inlineProducer, int wrapperRound) {
            this.postpone = postpone;
            this.inlineProducer = inlineProducer;
            this.wrapperRound = wrapperRound;
        }

        @Override
        public boolean postponeForReceiverProducers(CallTree callTree) {
            postponeQueries++;
            return postpone;
        }

        @Override
        public void analyzeCostBenefit(CallTree callTree) {
            super.analyzeCostBenefit(callTree);
            selectOnlyWrapperAndCache(callTree.root(), rounds.size() + 1 >= wrapperRound);
            Round round = new Round();
            round.spendingBefore = callTree.getCurrentSpending();
            round.benefitBefore = callTree.getTotalBenefit();
            rounds.add(round);
            selected.clear();
        }

        /**
         * Makes the decisions that the test needs, whatever the cost model says: the wrapper (from
         * {@link #wrapperRound} on) and the inline cache are inlined, and the call that creates the
         * receiver only if {@link #inlineProducer} is set (see {@link #shouldInline}). All are then
         * queued among the non-inlined descendants, so that the global decision charges them.
         */
        private static void selectOnlyWrapperAndCache(CallTreeNode parent, boolean inlineWrapper) {
            ArrayList<CallTreeNode> queued = new ArrayList<>();
            for (CallTreeNode child : parent.children()) {
                if (isProducer(child)) {
                    child.markNotInlined();
                    queued.add(child);
                } else if (isCache(child)) {
                    child.setCostBenefitTuple(new BenefitCostTuple(5, CACHE_COST));
                    child.markNotInlined();
                    queued.add(child);
                } else if (isWrapper(child)) {
                    if (inlineWrapper) {
                        child.markInlined();
                    } else {
                        child.markNotInlined();
                    }
                    selectOnlyWrapperAndCache(child, inlineWrapper);
                    queued.add(child);
                }
            }
            parent.setNonInlinedDescendants(queued);
        }

        private static boolean isProducer(CallTreeNode node) {
            return node instanceof SubgraphNode && node.targetMethod() != null && node.targetMethod().getName().equals("create");
        }

        private static boolean isWrapper(CallTreeNode node) {
            return node instanceof SubgraphNode && node.targetMethod() != null && node.targetMethod().getName().equals("wrapper");
        }

        private static boolean isCache(CallTreeNode node) {
            return node instanceof InlineCacheNode;
        }

        @Override
        public boolean shouldInline(CallTreeNode node, int expansionRound) {
            if ((isProducer(node) && !inlineProducer) || (isWrapper(node) && rounds.size() < wrapperRound)) {
                return false;
            }
            boolean inline = isWrapper(node) || isCache(node) || isProducer(node) || super.shouldInline(node, expansionRound);
            if (inline) {
                selected.add(node);
                chargedTuple.put(node, node.getCostBenefit());
                Round round = rounds.get(rounds.size() - 1);
                round.selectedCost += node.getCostBenefit().getCost();
            }
            return inline;
        }

        @Override
        public void postInliningRound(CallTree callTree, CoreProviders coreProviders) {
            Round round = rounds.get(rounds.size() - 1);
            round.spendingAfter = callTree.getCurrentSpending();
            round.benefitAfter = callTree.getTotalBenefit();
            round.cutoffsLeft = callTree.root().cutoffCount();
            if (callTree instanceof RefiningCallTree refining) {
                round.refinedCases = refining.copies.size();
                for (SubgraphNode copy : refining.copies) {
                    if (copy.isAlive()) {
                        round.refinedCasesLeft++;
                    }
                }
            }
            for (CallTreeNode node : selected) {
                if (node == callTree.root() || !node.isAlive()) {
                    // The root stays; a selected child that was inlined is gone.
                    round.inlinedCost += chargedTuple.get(node).getCost();
                    round.inlinedBenefit += chargedTuple.get(node).getBenefit();
                    if (node instanceof InlineCacheNode) {
                        round.inlinedCaches++;
                    }
                } else if (node instanceof InlineCacheNode && !node.isMarkedInlined()) {
                    round.postponedCaches++;
                    round.thresholdOfPostponed = InliningMath.defaultInliningThreshold(node, 0);
                    long expectedSpending = round.spendingBefore + round.inlinedCost;
                    int base = PriorityInliningPhase.Options.BaseTargetSpending.getValue(node.getOptions());
                    long factor = (expectedSpending + node.getCostBenefit().getCost()) / base;
                    round.thresholdFromInlinedCost = PriorityInliningPhase.Options.RelativeBenefitInliningCoefficient.getValue(node.getOptions()) * (1 + factor) * (1 << (factor >> 4));
                }
            }
        }
    }

    /**
     * A call tree that refines the cases of an inline cache once its receiver is a merge of
     * allocations, as the call tree of the Native Image PGO inliner does: it replaces each case with
     * a copy made by {@link SubgraphNode#specializeForReceiverType}. The receiver becomes such a
     * merge when the call that creates it is inlined, so the refinement happens while the cache
     * itself is inlined, after the round chose the cases to inline.
     */
    private static final class RefiningCallTree extends CallTree {
        /** The copies made so far; each case is refined once. */
        private final List<SubgraphNode> copies = new ArrayList<>();

        RefiningCallTree(CanonicalizerPhase canonicalizer, Expander.Policy expansionPolicy, TuningPolicy tuningPolicy, HighTierContext context, InliningProvider inliningProvider,
                        GraphCache<ResolvedJavaMethod, StructuredGraph> graphCache, SubgraphNode root, OptionValues options, DirectedInliningRules.RuleSet directedRules) {
            super(canonicalizer, expansionPolicy, tuningPolicy, context, inliningProvider, graphCache, root, options, directedRules);
        }

        @Override
        public void refineInlineCacheChildren(InlineCacheNode cache) {
            Invoke invoke = cache.invoke();
            if (invoke == null || !invoke.asNode().isAlive() || invoke.callTarget().arguments().isEmpty() || !isMergeOfAllocations(invoke.callTarget().arguments().get(0))) {
                return;
            }
            for (CallTreeNode child : cache.children().snapshot()) {
                if (child instanceof SubgraphNode subgraph && subgraph.getDispatchedType() != null && !copies.contains(subgraph)) {
                    SubgraphNode copy = subgraph.specializeForReceiverType(subgraph.getDispatchedType(), subgraph.getFrequency());
                    subgraph.replaceAtPredecessor(copy);
                    subgraph.safeDelete();
                    copies.add(copy);
                }
            }
        }

        private static boolean isMergeOfAllocations(ValueNode value) {
            if (!(GraphUtil.unproxify(value) instanceof ValuePhiNode phi)) {
                return false;
            }
            for (ValueNode input : phi.values()) {
                if (!(input instanceof NewInstanceNode)) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final class TestPhase extends AbstractPriorityInliningPhase {
        /** Whether the call tree is a {@link RefiningCallTree}. */
        private final boolean refine;

        TestPhase(OptionValues options, InliningProvider provider, CanonicalizerPhase canonicalizer, boolean refine) {
            super(canonicalizer, options, provider);
            this.refine = refine;
        }

        @Override
        protected CallTree createCallTree(HighTierContext context, StructuredGraph graph, Expander.Policy expanderPolicy, TuningPolicy analysis) {
            if (!refine) {
                return super.createCallTree(context, graph, expanderPolicy, analysis);
            }
            GraphCache<ResolvedJavaMethod, StructuredGraph> graphCache = new GraphCache<>();
            return new RefiningCallTree(canonicalizer, expanderPolicy, analysis, context, getInliningProvider(), graphCache, createRootNode(graphCache, graph), graph.getOptions(), directedRules);
        }
    }

    private RecordingPolicy run(boolean postpone) {
        return run(new RecordingPolicy(postpone), false);
    }

    private RecordingPolicy run(RecordingPolicy policy, boolean refine) {
        // Give the call site of foo a receiver profile with both types.
        for (int i = 0; i < 2_000; i++) {
            caller(20);
        }
        OptionValues options = getInitialOptions();
        PolicyFactory factory = new DefaultPolicyFactory() {
            @Override
            public Inliner.Policy createInlinerPolicy(OptionValues o) {
                return policy;
            }
        };
        InliningProvider provider = new DefaultInliningProvider() {
            @Override
            public PolicyFactory policy(OptionValues o) {
                return factory;
            }
        };
        StructuredGraph graph = parseEager(getResolvedJavaMethod("caller"), StructuredGraph.AllowAssumptions.YES);
        PhaseSuite<HighTierContext> suite = getDefaultGraphBuilderSuite();
        HighTierContext context = new HighTierContext(getProviders(), suite, OptimisticOptimizations.ALL);
        createCanonicalizerPhase().apply(graph, context);
        new TestPhase(options, provider, createCanonicalizerPhase(), refine).apply(graph, context);
        return policy;
    }

    @Override
    protected PhaseSuite<HighTierContext> getDefaultGraphBuilderSuite() {
        // Pass @BytecodeParserNeverInline plugins to the inliner.
        PhaseSuite<HighTierContext> suite = super.getDefaultGraphBuilderSuite();
        ListIterator<BasePhase<? super HighTierContext>> iterator = suite.findPhase(GraphBuilderPhase.class);
        GraphBuilderConfiguration gbConfCopy = editGraphBuilderConfiguration(GraphBuilderConfiguration.getDefault(getDefaultGraphBuilderPlugins()));
        iterator.remove();
        iterator.add(new TestGraphBuilderPhase(gbConfCopy));
        return suite;
    }

    private static void assertChargedOnce(RecordingPolicy policy) {
        for (Round round : policy.rounds) {
            Assert.assertEquals("spending of a round is the cost of what it inlined", round.spendingBefore + round.inlinedCost, round.spendingAfter);
            Assert.assertEquals("benefit of a round is the benefit of what it inlined", round.benefitBefore + round.inlinedBenefit, round.benefitAfter, 1e-9);
        }
    }

    @Test
    public void defaultPolicyNeverPostponesAndChargesEachNodeOnce() {
        Assert.assertFalse(new Inliner.DefaultPolicy().postponeForReceiverProducers(null));
        RecordingPolicy policy = run(false);
        Assert.assertFalse(policy.rounds.isEmpty());
        for (Round round : policy.rounds) {
            Assert.assertEquals("the default policy never postpones", 0, round.postponedCaches);
        }
        Assert.assertTrue("the inliner asks the policy", policy.postponeQueries > 0);
        Assert.assertTrue("the cache is inlined in the first round", policy.rounds.get(0).inlinedCost >= CACHE_COST);
        assertChargedOnce(policy);
    }

    @Test
    public void postponementIsRefundedAndCombinesIntoBudget() {
        RecordingPolicy policy = run(true);
        int postponed = 0;
        for (Round round : policy.rounds) {
            postponed += round.postponedCaches;
            if (round.postponedCaches > 0) {
                Assert.assertEquals("the postponed cache was selected but not inlined", round.inlinedCost + CACHE_COST, round.selectedCost);
                // The budget threshold combines spending and the cost of the node; it must be the
                // one of the refunded spending.
                Assert.assertEquals(round.thresholdFromInlinedCost, round.thresholdOfPostponed, 1e-9);
            }
        }
        Assert.assertTrue("the scenario postpones an inline cache ", postponed > 0);
        assertChargedOnce(policy);
    }

    /**
     * A cache that waits for the call that produces its receiver gets the rounds it waits for even
     * when the round that postponed it left no cutoff, and it is inlined once it stops waiting. The
     * wrapper is inlined in the second round, after the call tree is expanded, and the producer is
     * never inlined.
     */
    @Test
    public void postponedCacheIsInlinedEvenWhenNoCutoffIsLeft() {
        RecordingPolicy policy = run(new RecordingPolicy(true, false, 2), false);
        int lastPostponing = -1;
        boolean postponedWithoutCutoffs = false;
        for (int i = 0; i < policy.rounds.size(); i++) {
            Round round = policy.rounds.get(i);
            if (round.postponedCaches > 0) {
                lastPostponing = i;
                postponedWithoutCutoffs |= round.cutoffsLeft == 0;
            }
        }
        Assert.assertTrue("the scenario postpones the cache", lastPostponing >= 0);
        Assert.assertTrue("a round that postponed the cache left no cutoff", postponedWithoutCutoffs);
        int inlinedLater = 0;
        for (int i = lastPostponing + 1; i < policy.rounds.size(); i++) {
            inlinedLater += policy.rounds.get(i).inlinedCaches;
        }
        Assert.assertEquals("the postponed cache is inlined after it stops waiting", 1, inlinedLater);
    }

    /**
     * The cases that the call tree refines while it inlines a cache keep the mark that the round
     * gave them, so the round inlines them. The round inlines the call that creates the receiver
     * before the cache, so the receiver of the cache is then a merge of the two allocations, and the
     * call tree refines both cases. The wrapper is inlined in the second round, when the producer
     * and both cases are expanded.
     */
    @Test
    public void casesRefinedWhileTheCacheIsInlinedAreInlinedInTheSameRound() {
        RecordingPolicy policy = run(new RecordingPolicy(true, true, 2), true);
        Round refining = null;
        for (Round round : policy.rounds) {
            if (round.refinedCases > 0) {
                refining = round;
                break;
            }
        }
        Assert.assertNotNull("a round refines the cases of the cache", refining);
        Assert.assertEquals("cases the call tree refined while it inlined the cache", 2, refining.refinedCases);
        Assert.assertEquals("refined cases that their round did not inline", 0, refining.refinedCasesLeft);
    }
}
