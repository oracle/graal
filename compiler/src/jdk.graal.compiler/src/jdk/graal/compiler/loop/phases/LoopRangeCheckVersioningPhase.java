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
package jdk.graal.compiler.loop.phases;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.EconomicSet;

import jdk.graal.compiler.core.common.cfg.CFGLoop;
import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.debug.CounterKey;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.NodeStack;
import jdk.graal.compiler.nodeinfo.InputType;
import jdk.graal.compiler.nodes.AbstractBeginNode;
import jdk.graal.compiler.nodes.BeginNode;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.EndNode;
import jdk.graal.compiler.nodes.FixedNode;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.FrameState;
import jdk.graal.compiler.nodes.GraphState;
import jdk.graal.compiler.nodes.GraphState.StageFlag;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.LogicNegationNode;
import jdk.graal.compiler.nodes.LogicNode;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.MergeNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.PhiNode;
import jdk.graal.compiler.nodes.ProfileData.BranchProbabilityData;
import jdk.graal.compiler.nodes.ProfileData.ProfileSource;
import jdk.graal.compiler.nodes.ProxyNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.IntegerBelowNode;
import jdk.graal.compiler.nodes.calc.IntegerConvertNode;
import jdk.graal.compiler.nodes.calc.IntegerEqualsNode;
import jdk.graal.compiler.nodes.cfg.ControlFlowGraph;
import jdk.graal.compiler.nodes.cfg.HIRBlock;
import jdk.graal.compiler.nodes.loop.BasicInductionVariable;
import jdk.graal.compiler.nodes.loop.CountedLoopInfo;
import jdk.graal.compiler.nodes.loop.DerivedInductionVariable;
import jdk.graal.compiler.nodes.loop.DerivedOffsetInductionVariable;
import jdk.graal.compiler.nodes.loop.DerivedScaledInductionVariable;
import jdk.graal.compiler.nodes.loop.InductionVariable;
import jdk.graal.compiler.nodes.loop.Loop;
import jdk.graal.compiler.nodes.loop.LoopFragmentWhole;
import jdk.graal.compiler.nodes.loop.LoopsData;
import jdk.graal.compiler.options.Option;
import jdk.graal.compiler.options.OptionKey;
import jdk.graal.compiler.options.OptionType;
import jdk.graal.compiler.phases.common.CanonicalizerPhase;
import jdk.graal.compiler.phases.common.PostRunCanonicalizationPhase;
import jdk.graal.compiler.phases.tiers.MidTierContext;

/**
 * Removes array bounds checks and loop-invariant checks from counted loops in code that cannot
 * deoptimize.
 * <p>
 * {@link SpeculativeGuardMovementPhase} and {@link LoopPredicationPhase} replace a bounds check in
 * a loop by a guard in front of the loop that deoptimizes, and a null check of a loop-invariant
 * value is a guard that floats out of the loop. Code without a speculation log, for example code
 * that Native Image compiles ahead of time, cannot do that: a failing check has to throw its
 * exception in the iteration in which it fails. There, a check is an {@link IfNode} with a branch
 * that never returns to the loop, and it stays in the loop. Such a loop has more than one exit,
 * which keeps later phases, in particular loop vectorization, from optimizing it.
 * <p>
 * This phase creates two versions of such a loop. Tests in front of the loop check the
 * loop-invariant conditions and, for every bounds check, that the indices of the first and of the
 * last iteration are in bounds:
 *
 * <pre>
 * for (int i = init; i &lt; limit; i++) {
 *     if (array == null) {
 *         throw new NullPointerException();
 *     }
 *     if (!(i + offset |&lt;| array.length)) {
 *         throw new ArrayIndexOutOfBoundsException(...);
 *     }
 *     body(i);
 * }
 * </pre>
 *
 * becomes
 *
 * <pre>
 * if (array != null &amp;&amp; init + offset |&lt;| array.length &amp;&amp; last + offset |&lt;| array.length) {
 *     for (int i = init; i &lt; limit; i++) {
 *         body(i);
 *     }
 * } else {
 *     // the original loop
 * }
 * </pre>
 *
 * An index is a 32-bit induction variable that is linear in the loop counter. Its first and last
 * value are computed in 64-bit arithmetic, where they cannot overflow. If both are below the
 * length, which is not negative, so are all values in between, and the 32-bit computations in the
 * loop do not overflow either. The original loop remains as the slow version. It throws the
 * exception in the same iteration as before, after the same side effects. If the loop is not
 * entered at all, it does not matter which version is chosen.
 * <p>
 * A test can depend on an earlier one, like the length of an array on its null check. The tests
 * are therefore made in stages: each stage tests the checks whose conditions are available once
 * the earlier stages have succeeded.
 * <p>
 * The duplication is only done for small innermost loops and only if it leaves the fast version
 * with the counted exit as its only exit. The phase is only part of the mid tier if loop
 * vectorization is enabled: a scalar loop gains too little from losing its checks. A loop whose
 * limit test has an execution profile according to which it runs fewer than
 * {@link Options#LoopRangeCheckVersioningMinIterations} iterations is not duplicated.
 */
public class LoopRangeCheckVersioningPhase extends PostRunCanonicalizationPhase<MidTierContext> {

    public static class Options {
        //@formatter:off
        @Option(help = "Duplicate counted loops in code that cannot deoptimize: a version without array bounds checks and " +
                       "loop-invariant checks runs if tests in front of the loop prove that none of these checks fails. " +
                       "Only has an effect if loop vectorization (VectorizeLoops) is enabled.", type = OptionType.Expert)
        public static final OptionKey<Boolean> LoopRangeCheckVersioning = new OptionKey<>(true);
        @Option(help = "Maximum number of nodes of a loop that LoopRangeCheckVersioning duplicates.", type = OptionType.Expert)
        public static final OptionKey<Integer> LoopRangeCheckVersioningMaxNodes = new OptionKey<>(150);
        @Option(help = "LoopRangeCheckVersioning does not duplicate a loop that runs fewer iterations than this according to an execution profile of its limit test.", type = OptionType.Expert)
        public static final OptionKey<Double> LoopRangeCheckVersioningMinIterations = new OptionKey<>(4.0);
        //@formatter:on
    }

    private static final CounterKey VERSIONED_LOOPS = DebugContext.counter("LoopRangeCheckVersioning_VersionedLoops");
    private static final CounterKey REMOVED_CHECKS = DebugContext.counter("LoopRangeCheckVersioning_RemovedChecks");

    /** The largest constant factor of an index, see {@link #isExactIn64Bit}. */
    private static final long MAX_SCALE = 1L << 16;
    /** The largest number of additions and subtractions in an index, see {@link #isExactIn64Bit}. */
    private static final int MAX_OFFSETS = 16;
    /** The largest number of checks that are removed from one loop. */
    private static final int MAX_CHECKS = 16;
    /** The largest number of test stages in front of a loop. */
    private static final int MAX_STAGES = 3;
    /** The largest number of floating nodes in the loop that the tested value of a check may consist of. */
    private static final int MAX_INVARIANT_NODES = 16;

    public LoopRangeCheckVersioningPhase(CanonicalizerPhase canonicalizer) {
        super(canonicalizer);
    }

    @Override
    public Optional<NotApplicable> notApplicableTo(GraphState graphState) {
        return NotApplicable.ifAny(
                        super.notApplicableTo(graphState),
                        NotApplicable.unlessRunBefore(this, StageFlag.VALUE_PROXY_REMOVAL, graphState),
                        NotApplicable.unlessRunBefore(this, StageFlag.FSA, graphState));
    }

    /**
     * A check in a loop that leaves the loop for good if it fails.
     *
     * @param ifNode the check
     * @param failsOnTrue whether the true successor leaves the loop
     * @param index the index of a bounds check {@code index |<| range}, {@code null} for a
     *            loop-invariant condition
     * @param range the range of a bounds check
     */
    private record Check(IfNode ifNode, boolean failsOnTrue, InductionVariable index, ValueNode range) {
        boolean isRangeCheck() {
            return index != null;
        }

        /** The successor in the loop. Values that depend on the check are anchored there. */
        AbstractBeginNode passed() {
            return failsOnTrue ? ifNode.falseSuccessor() : ifNode.trueSuccessor();
        }

        /** The value that must be available in front of the loop to test this check there. */
        ValueNode tested() {
            return isRangeCheck() ? range : ifNode.condition();
        }
    }

    @Override
    protected void run(StructuredGraph graph, MidTierContext context) {
        if (!graph.hasLoops() || graph.getSpeculationLog() != null) {
            /* Code that can deoptimize hoists these checks speculatively. */
            return;
        }
        EconomicSet<LoopBeginNode> visited = EconomicSet.create();
        boolean changed;
        do {
            changed = false;
            LoopsData data = context.getLoopsDataProvider().getLoopsData(graph);
            data.detectCountedLoops();
            for (Loop loop : data.loops()) {
                if (!loop.getCFGLoop().getChildren().isEmpty() || !visited.add(loop.loopBegin())) {
                    continue;
                }
                List<List<Check>> stages = findChecks(loop);
                if (stages == null) {
                    continue;
                }
                if (stages.size() > 1 && loop.loopBegin().stateAfter() == null) {
                    /* The merge in front of the slow version needs a frame state. */
                    continue;
                }
                /* The slow version must not be duplicated again. */
                visited.add(createVersions(loop, stages));
                /* The loops data is stale now. */
                changed = true;
                break;
            }
        } while (changed);
    }

    /**
     * Answers the checks of the loop, by the stage in which they can be tested in front of the
     * loop, or {@code null} if the loop is not to be duplicated.
     */
    private static List<List<Check>> findChecks(Loop loop) {
        if (!loop.isCounted()) {
            return null;
        }
        StructuredGraph graph = loop.loopBegin().graph();
        DebugContext debug = graph.getDebug();
        CountedLoopInfo counted = loop.counted();
        /*
         * The trip count has to bound all induction variables of the loop: the counter and its
         * root must not overflow (see SpeculativeGuardMovementPhase, hasSafeControllingLoop).
         * Without deoptimization there is no overflow guard to rely on.
         */
        if (!counted.loopAndRootCanNeverOverflow()) {
            return null;
        }
        if (counted.isUnsignedCheck() && !isSameSignUnsignedCheck(counted)) {
            /* The counter may cross zero, see SpeculativeGuardMovementPhase. */
            return null;
        }
        /*
         * A loop that is known to run only a few iterations does not pay for the tests in front of
         * it and for its copy. Only a profile of the limit test from an execution of the program
         * says so: injected probabilities are also on limit tests of loops that run for long, and
         * the frequency of the loop counts as trusted if just the probability of a check was
         * injected.
         */
        IfNode limitTest = counted.getLimitTest();
        if (limitTest.profileSource() == ProfileSource.PROFILED) {
            double iterations = 1 / Math.max(limitTest.probability(counted.getCountedExit()), 1e-9);
            if (iterations < Options.LoopRangeCheckVersioningMinIterations.getValue(graph.getOptions())) {
                debug.log(DebugContext.DETAILED_LEVEL, "LoopRangeCheckVersioning: %s only runs about %.2f iterations", loop, iterations);
                return null;
            }
        }
        if (loop.inside().nodes().count() > Options.LoopRangeCheckVersioningMaxNodes.getValue(graph.getOptions())) {
            debug.log(DebugContext.DETAILED_LEVEL, "LoopRangeCheckVersioning: %s is too large", loop);
            return null;
        }

        ControlFlowGraph cfg = loop.loopsData().getCFG();
        CFGLoop<HIRBlock> cfgLoop = loop.getCFGLoop();
        EconomicMap<Node, InductionVariable> inductionVariables = loop.getInductionVariables();
        List<Check> checks = new ArrayList<>();
        boolean hasRangeCheck = false;
        for (IfNode ifNode : loop.inside().nodes().filter(IfNode.class)) {
            if (ifNode == counted.getLimitTest()) {
                continue;
            }
            /*
             * The failing branch must never come back to the loop. A branch that ends in a control
             * sink, like the one that throws the exception, has no LoopExitNode.
             */
            boolean trueExits = cfgLoop.isNaturalExit(cfg.blockFor(ifNode.trueSuccessor()));
            boolean falseExits = cfgLoop.isNaturalExit(cfg.blockFor(ifNode.falseSuccessor()));
            if (trueExits == falseExits) {
                /* A conditional in the loop body, not a check. */
                continue;
            }
            InductionVariable index = null;
            ValueNode range = null;
            if (falseExits && ifNode.condition() instanceof IntegerBelowNode below && below.getY().stamp(NodeView.DEFAULT) instanceof IntegerStamp rangeStamp &&
                            rangeStamp.getBits() == Integer.SIZE && rangeStamp.lowerBound() >= 0) {
                InductionVariable iv = inductionVariables.get(below.getX());
                if (iv != null && iv.getLoop() == loop && isExactIn64Bit(iv, counted)) {
                    index = iv;
                    range = below.getY();
                    hasRangeCheck = true;
                }
            }
            checks.add(new Check(ifNode, trueExits, index, range));
        }
        if (!hasRangeCheck || checks.size() > MAX_CHECKS) {
            return null;
        }
        /* Without all other exits gone, the fast version is not simpler for later phases. */
        if (cfgLoop.getNaturalExits().size() != checks.size() + 1) {
            debug.log(DebugContext.DETAILED_LEVEL, "LoopRangeCheckVersioning: %s has %d exits and %d checks", loop, cfgLoop.getNaturalExits().size(), checks.size());
            return null;
        }

        /* Sort the checks into stages. */
        List<List<Check>> stages = new ArrayList<>();
        EconomicSet<Node> passed = EconomicSet.create();
        while (!checks.isEmpty()) {
            List<Check> stage = new ArrayList<>();
            for (Check check : checks) {
                if (isAvailableBeforeLoop(check.tested(), loop, passed)) {
                    stage.add(check);
                }
            }
            if (stage.isEmpty() || stages.size() == MAX_STAGES) {
                debug.log(DebugContext.DETAILED_LEVEL, "LoopRangeCheckVersioning: %s has %d checks that cannot be tested in front of the loop, for example %s", loop, checks.size(),
                                checks.get(0).ifNode);
                return null;
            }
            for (Check check : stage) {
                passed.add(check.passed());
            }
            checks.removeAll(stage);
            stages.add(stage);
        }
        return stages;
    }

    /**
     * Answers whether a value can be computed in front of the loop once the given checks have
     * passed there: it is defined outside of the loop, or it is a floating node in the loop that
     * depends only on such values and on these checks.
     */
    private static boolean isAvailableBeforeLoop(Node value, Loop loop, EconomicSet<Node> passed) {
        NodeStack worklist = new NodeStack();
        worklist.push(value);
        int visited = 0;
        while (!worklist.isEmpty()) {
            Node node = worklist.pop();
            if (loop.isOutsideLoop(node) || passed.contains(node)) {
                continue;
            }
            if (++visited > MAX_INVARIANT_NODES || node instanceof FixedNode || node instanceof PhiNode || node instanceof ProxyNode || !(node instanceof ValueNode)) {
                return false;
            }
            for (Node input : node.inputs()) {
                worklist.push(input);
            }
        }
        return true;
    }

    /**
     * A counted loop with an unsigned limit test is fine if the counter and the limit have the same
     * sign: canonicalization creates such tests from signed ones, for example for
     * {@code i < array.length}.
     */
    private static boolean isSameSignUnsignedCheck(CountedLoopInfo counted) {
        LogicNode limitCheck = counted.getLimitTest().condition();
        if (limitCheck instanceof IntegerEqualsNode) {
            /*
             * Loop.detectCounted only counts a loop with an equality test as unsigned if its
             * start and its constant limit have the same sign, see
             * SpeculativeGuardMovementPhase.shouldOptimizeUnsignedCheckedLoop.
             */
            return true;
        }
        return limitCheck instanceof IntegerBelowNode below && below.getX().stamp(NodeView.DEFAULT) instanceof IntegerStamp xStamp &&
                        below.getY().stamp(NodeView.DEFAULT) instanceof IntegerStamp yStamp && IntegerStamp.sameSign(xStamp, yStamp);
    }

    /**
     * Answers whether the value of the index in an iteration can be computed from the trip count in
     * 64-bit arithmetic without overflow. This is the case for a 32-bit value that is derived from
     * the counter of the loop, which does not overflow, by adding or subtracting 32-bit values and
     * by at most one multiplication with a small constant.
     */
    private static boolean isExactIn64Bit(InductionVariable index, CountedLoopInfo counted) {
        if (!(index.valueNode().stamp(NodeView.DEFAULT) instanceof IntegerStamp stamp) || stamp.getBits() != Integer.SIZE) {
            return false;
        }
        int offsets = 0;
        boolean scaled = false;
        InductionVariable current = index;
        while (current instanceof DerivedInductionVariable derived) {
            if (derived instanceof DerivedOffsetInductionVariable) {
                if (++offsets > MAX_OFFSETS) {
                    return false;
                }
            } else if (derived instanceof DerivedScaledInductionVariable && !scaled && hasSmallConstantScale(derived)) {
                scaled = true;
            } else {
                /* Conversions and other scales can wrap. */
                return false;
            }
            current = derived.getBase();
        }
        return current instanceof BasicInductionVariable && current == counted.getLimitCheckedIV().getRootIV() && current.valueNode().stamp(NodeView.DEFAULT) instanceof IntegerStamp rootStamp &&
                        rootStamp.getBits() == Integer.SIZE;
    }

    private static boolean hasSmallConstantScale(DerivedInductionVariable scaled) {
        if (!scaled.isConstantScale(scaled.getBase())) {
            return false;
        }
        long scale = scaled.constantScale(scaled.getBase());
        return scale >= -MAX_SCALE && scale <= MAX_SCALE;
    }

    /**
     * Answers the frame state in front of the loop: the state of the loop begin with the values
     * that the loop phis have when the loop is entered. It is the state of the merge in front of
     * the slow version.
     */
    private static FrameState stateBeforeLoop(LoopBeginNode loopBegin) {
        FrameState state = loopBegin.stateAfter().duplicateWithVirtualState();
        EndNode forwardEnd = loopBegin.forwardEnd();
        state.applyToVirtual(virtualState -> {
            for (PhiNode phi : loopBegin.phis()) {
                virtualState.replaceAllInputs(phi, phi.valueAt(forwardEnd));
            }
        });
        return state;
    }

    /** Creates the condition under which none of the checks of a stage fails. */
    private static LogicNode createTest(Loop loop, List<Check> stage) {
        StructuredGraph graph = loop.loopBegin().graph();
        IntegerStamp longStamp = IntegerStamp.create(Long.SIZE);
        /* If the loop is not entered, the values computed here are meaningless and not needed. */
        ValueNode maxTripCount = loop.counted().maxTripCountNode(true);
        ValueNode one = ConstantNode.forLong(1, graph);
        LogicNode test = null;
        for (Check check : stage) {
            if (check.isRangeCheck()) {
                ValueNode range = IntegerConvertNode.convert(check.range, longStamp, graph, NodeView.DEFAULT);
                ValueNode first = check.index.extremumNode(true, longStamp, one);
                ValueNode last = check.index.extremumNode(true, longStamp, maxTripCount);
                test = and(test, graph.addOrUniqueWithInputs(IntegerBelowNode.create(first, range, NodeView.DEFAULT)), false);
                test = and(test, graph.addOrUniqueWithInputs(IntegerBelowNode.create(last, range, NodeView.DEFAULT)), false);
            } else {
                test = and(test, check.ifNode.condition(), check.failsOnTrue);
            }
        }
        return test;
    }

    private static LogicNode and(LogicNode conditions, LogicNode condition, boolean negated) {
        if (conditions == null) {
            return negated ? condition.graph().addOrUniqueWithInputs(LogicNegationNode.create(condition)) : condition;
        }
        return LogicNode.and(conditions, false, condition, negated, BranchProbabilityData.unknown());
    }

    /**
     * Duplicates the loop and removes the checks from the original, which runs if the tests in
     * front of the two loops succeed.
     *
     * @return the begin of the slow version
     */
    private static LoopBeginNode createVersions(Loop loop, List<List<Check>> stages) {
        StructuredGraph graph = loop.loopBegin().graph();
        DebugContext debug = graph.getDebug();
        debug.log(DebugContext.DETAILED_LEVEL, "LoopRangeCheckVersioning: versioning %s with %d test stages", loop, stages.size());
        debug.dump(DebugContext.VERBOSE_LEVEL, graph, "Before range check versioning of %s", loop.loopBegin());

        /* Duplicate first: the tests use nodes of the loop, which must not be duplicated with it. */
        LoopFragmentWhole fastLoop = loop.whole();
        LoopFragmentWhole slowLoop = fastLoop.duplicate();
        LoopBeginNode slowLoopBegin = slowLoop.getDuplicatedNode(loop.loopBegin());

        /*
         * Create the tests while the loop entry is still in place: the trip count of a loop with a
         * stride other than 1 and -1 is computed by a fixed division node, which
         * CountedLoopInfo.maxTripCountNode inserts in front of the loop entry. It is then executed
         * before the tests.
         */
        List<LogicNode> tests = new ArrayList<>();
        for (List<Check> stage : stages) {
            tests.add(createTest(loop, stage));
        }

        FixedNode entry = fastLoop.entryPoint();
        FixedWithNextNode last = graph.add(new BeginNode());
        entry.replaceAtPredecessor(last);
        List<AbstractBeginNode> failedTests = new ArrayList<>();
        for (int i = 0; i < stages.size(); i++) {
            List<Check> stage = stages.get(i);
            AbstractBeginNode passed = graph.add(new BeginNode());
            AbstractBeginNode failed = graph.add(new BeginNode());
            failedTests.add(failed);
            last.setNext(graph.add(new IfNode(tests.get(i), passed, failed, BranchProbabilityData.injected(0.99))));
            /* What depends on a check in the loop now depends on its test in front of the loop. */
            for (Check check : stage) {
                check.passed().replaceAtUsages(passed, InputType.Guard, InputType.Anchor);
            }
            last = passed;
        }
        last.setNext(entry);

        /* All failing tests continue with the slow version. */
        if (failedTests.size() == 1) {
            failedTests.get(0).setNext(slowLoop.entryPoint());
        } else {
            MergeNode slowMerge = graph.add(new MergeNode());
            slowMerge.setStateAfter(stateBeforeLoop(loop.loopBegin()));
            slowMerge.setNext(slowLoop.entryPoint());
            for (AbstractBeginNode failed : failedTests) {
                EndNode failedEnd = graph.add(new EndNode());
                failed.setNext(failedEnd);
                slowMerge.addForwardEnd(failedEnd);
            }
        }

        for (List<Check> stage : stages) {
            for (Check check : stage) {
                if (check.ifNode.isAlive()) {
                    graph.removeSplitPropagate(check.ifNode, check.passed());
                    REMOVED_CHECKS.increment(debug);
                }
            }
        }
        VERSIONED_LOOPS.increment(debug);
        graph.getOptimizationLog().report(LoopRangeCheckVersioningPhase.class, "LoopRangeCheckVersioning", loop.loopBegin());
        debug.dump(DebugContext.VERBOSE_LEVEL, graph, "After range check versioning of %s", loop.loopBegin());
        return slowLoopBegin;
    }

    @Override
    public float codeSizeIncrease() {
        return 2.0f;
    }
}
