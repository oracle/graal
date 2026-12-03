/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.truffle.test;

import java.util.List;
import java.util.stream.Stream;

import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.ProfileData.ProfileSource;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.cfg.ControlFlowGraph;
import jdk.graal.compiler.truffle.test.LoopNodePartialEvaluationTestFactory.TestProfileNodeGen;
import org.graalvm.polyglot.Context;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RepeatingNode;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.profiles.InlinedLoopConditionProfile;
import com.oracle.truffle.api.profiles.LoopConditionProfile;
import com.oracle.truffle.runtime.AbstractOptimizedLoopNode;
import com.oracle.truffle.runtime.OptimizedCallTarget;

public class LoopNodePartialEvaluationTest extends PartialEvaluationTest {

    private static class TestLoopRootNode extends RootNode {
        @Child private LoopNode loop;
        final RepeatNTimesNode body;

        TestLoopRootNode(RepeatNTimesNode body) {
            super(null);
            this.loop = Truffle.getRuntime().createLoopNode(body);
            this.body = body;
        }

        @Override
        public Object execute(VirtualFrame frame) {
            assert body.iteration == 0;
            loop.execute(frame);
            assert body.iteration == 0;
            return body.total;
        }
    }

    private static final class RepeatNTimesNode extends Node implements RepeatingNode {
        private final int total;
        int iteration = 0;
        RuntimeException failure;

        private RepeatNTimesNode(int total) {
            this.total = total;
        }

        @Override
        public boolean executeRepeating(VirtualFrame frame) {
            throw CompilerDirectives.shouldNotReachHere("This method must not be called.");
        }

        @Override
        public Object executeRepeatingWithValue(VirtualFrame frame) {
            if (failure != null) {
                throw failure;
            }
            if (iteration < total) {
                iteration++;
                return CONTINUE_LOOP_STATUS;
            } else {
                iteration = 0;
                return BREAK_LOOP_STATUS;
            }
        }
    }

    @Test
    public void testLoopConditionProfile() {
        // Must not compile immediately, the profile is not initialized until the first execution.
        setupContext(Context.newBuilder().allowExperimentalOptions(true).option("engine.CompileImmediately", "false").option("engine.BackgroundCompilation", "false").build());

        TestLoopRootNode repeatRootNode = new TestLoopRootNode(new RepeatNTimesNode(9));
        OptimizedCallTarget target = (OptimizedCallTarget) repeatRootNode.getCallTarget();
        StructuredGraph graph = partialEval(target, new Object[0]);

        Stream<IfNode> ifWithProfile = graph.getNodes(IfNode.TYPE).stream().filter(i -> i.getProfileData().getProfileSource() == ProfileSource.PROFILED);
        IfNode ifNode = ifWithProfile.findFirst().orElseThrow(() -> new AssertionError("If with measured branch probability not found"));
        Assert.assertEquals("Expected true successor probability", 0.9, ifNode.getTrueSuccessorProbability(), 0.01);

        List<LoopBeginNode> loopBegins = graph.getNodes().filter(LoopBeginNode.class).snapshot();
        Assert.assertEquals(loopBegins.toString(), 1, loopBegins.size());
        ControlFlowGraph cfg = ControlFlowGraph.newBuilder(graph).connectBlocks(true).computeFrequency(true).build();
        for (LoopBeginNode loopBegin : loopBegins) {
            Assert.assertEquals("Expected loop frequency", 10.0, cfg.localLoopFrequency(loopBegin), 0.01);
        }
    }

    @Test
    public void testRuntimeLoopProfileOverflow() {
        setupInterpreterWarmupContext();
        TestLoopRootNode root = new TestLoopRootNode(new RepeatNTimesNode(9));
        // Seed the real runtime profile without executing Long.MAX_VALUE iterations.
        ((AbstractOptimizedLoopNode) root.loop).profileCounted(Long.MAX_VALUE);
        assertOverflowLoopProbability(partialEval(root));
    }

    @Test
    public void testLoopConditionProfileOverflow() {
        setupInterpreterWarmupContext();
        assertOverflowLoopProbability(partialEval(new TestProfileRootNode(false), 9));
    }

    @Test
    public void testInlinedLoopConditionProfileOverflow() {
        setupInterpreterWarmupContext();
        assertOverflowLoopProbability(partialEval(new TestProfileRootNode(true), 9));
    }

    private void setupInterpreterWarmupContext() {
        setupContext(Context.newBuilder().allowExperimentalOptions(true).option("engine.CompileImmediately", "false").option("engine.BackgroundCompilation", "false").build());
    }

    private static void assertOverflowLoopProbability(StructuredGraph graph) {
        List<IfNode> profiledIfs = graph.getNodes(IfNode.TYPE).stream().filter(ifNode -> ifNode.getProfileData().getProfileSource() == ProfileSource.PROFILED).toList();
        Assert.assertEquals("Expected one condition with a measured profile", 1, profiledIfs.size());
        Assert.assertEquals("Long.MAX_VALUE true observations and one false observation round the probability to one", 1.0, profiledIfs.get(0).getTrueSuccessorProbability(), 0.0);
    }

    private static final class TestProfileRootNode extends RootNode {
        @Child private TestProfileNode profile;

        TestProfileRootNode(boolean inlined) {
            super(null);
            profile = TestProfileNodeGen.create(inlined);
        }

        @Override
        public Object execute(VirtualFrame frame) {
            int limit = (int) frame.getArguments()[0];
            int i = 0;
            while (profile.execute(i < limit)) {
                i++;
            }
            return i;
        }
    }

    @GenerateInline(false)
    abstract static class TestProfileNode extends Node {
        final boolean inlined;

        TestProfileNode(boolean inlined) {
            this.inlined = inlined;
        }

        abstract boolean execute(boolean condition);

        @Specialization
        boolean profile(boolean condition, @Cached(inline = false) LoopConditionProfile profile, @Cached InlinedLoopConditionProfile inlinedProfile) {
            if (inlined) {
                if (CompilerDirectives.inInterpreter()) {
                    inlinedProfile.profileCounted(this, Long.MAX_VALUE);
                }
                return inlinedProfile.inject(this, condition);
            } else {
                if (CompilerDirectives.inInterpreter()) {
                    profile.profileCounted(Long.MAX_VALUE);
                }
                return profile.inject(condition);
            }
        }
    }

    @Test
    public void testPrepareLoopForAOT() {
        preventProfileCalls = true;

        setupContext(Context.newBuilder().allowExperimentalOptions(true).option("engine.CompileImmediately", "true").option("engine.BackgroundCompilation", "false").build());

        TestLoopRootNode repeatRootNode = new TestLoopRootNode(new RepeatNTimesNode(9));
        OptimizedCallTarget target = (OptimizedCallTarget) repeatRootNode.getCallTarget();
        target.prepareForAOT();

        StructuredGraph graph = partialEval(target, new Object[0]);

        IfNode branch = graph.getNodes(IfNode.TYPE).first();
        Assert.assertNotNull(branch);
        Assert.assertEquals(ProfileSource.UNKNOWN, branch.getProfileData().getProfileSource());

        target.compile(true);
        assertTrue(target.isValidLastTier());
        target.call();
        assertTrue(target.isValidLastTier());
    }

    @Test
    public void testThrowBeforeLoopConditionIsNotAnObservation() {
        preventProfileCalls = true;
        for (boolean osr : new boolean[]{false, true}) {
            setupContext(Context.newBuilder().allowExperimentalOptions(true).option("engine.CompileImmediately", "false").option("engine.OSR", Boolean.toString(osr)).build());
            RepeatNTimesNode body = new RepeatNTimesNode(9);
            TestLoopRootNode root = new TestLoopRootNode(body);
            body.failure = new IllegalStateException();
            Assert.assertSame(body.failure, Assert.assertThrows(IllegalStateException.class, () -> root.getCallTarget().call()));
            body.failure = null;

            StructuredGraph graph = partialEval(root);
            Assert.assertTrue(graph.getNodes(IfNode.TYPE).stream().noneMatch(branch -> branch.getProfileData().getProfileSource() == ProfileSource.PROFILED));
        }
    }

    @Test
    public void testObservedLoopProbability() {
        setupInterpreterWarmupContext();
        preventProfileCalls = true;
        for (int iterations = 0; iterations <= 1; iterations++) {
            TestLoopRootNode root = new TestLoopRootNode(new RepeatNTimesNode(iterations));
            Assert.assertEquals(iterations, root.getCallTarget().call());
            StructuredGraph graph = partialEval(root);
            IfNode branch = graph.getNodes(IfNode.TYPE).first();
            Assert.assertNotNull(branch);
            Assert.assertEquals(ProfileSource.PROFILED, branch.getProfileData().getProfileSource());
            Assert.assertEquals(iterations / (iterations + 1.0), branch.getTrueSuccessorProbability(), 0.0);
        }
    }

    private static class TestPropagateLoopProfileRootNode extends RootNode {
        @Child private LoopNode loop;
        final TestRepeatingNode body;

        TestPropagateLoopProfileRootNode(TestRepeatingNode body, ProfileSource source) {
            super(null);
            this.loop = source == ProfileSource.PROFILED ? Truffle.getRuntime().createLoopNode(body) : null;
            this.body = body;
        }

        @Override
        public Object execute(VirtualFrame frame) {
            body.reset();
            if (loop != null) {
                loop.execute(frame);
            } else {
                while (CompilerDirectives.injectBranchProbability(0.9, body.executeRepeating(frame))) {
                    // The repeating node executes the loop body.
                }
            }
            body.reset();
            return body.total;
        }
    }

    private static final class TestRepeatingNode extends Node implements RepeatingNode {
        final int total;
        final boolean twoEnds;
        final boolean trueContinue;

        int iteration = 0;
        int[] hole = new int[4];

        private TestRepeatingNode(int total, boolean twoEnds, boolean trueContinue) {
            this.total = total;
            this.twoEnds = twoEnds;
            this.trueContinue = trueContinue;
        }

        @Override
        public boolean executeRepeating(VirtualFrame frame) {
            if (executeCondition(frame)) {
                executeBody(frame);
                return true;
            }
            return false;
        }

        private boolean executeCondition(@SuppressWarnings("unused") VirtualFrame frame) {
            // actual loop condition
            if (trueContinue) {
                return iteration < total;
            } else {
                return iteration > 0;
            }
        }

        private void advance() {
            if (trueContinue) {
                iteration++;
            } else {
                iteration--;
            }
        }

        void reset() {
            if (trueContinue) {
                iteration = 0;
            } else {
                iteration = total;
            }
        }

        private void executeBody(@SuppressWarnings("unused") VirtualFrame frame) {
            if (!twoEnds) {
                advance();
            }
            // just some code with branches
            double rand = random();
            int[] h = hole;
            if (rand < 0.75) {
                if (rand < 0.25) {
                    h[0]++;
                }
                if (rand < 0.5) {
                    h[1]++;
                } else {
                    h[2]++;
                }
            } else {
                h[3]++;
            }
            if (twoEnds) {
                // produces another merge with exactly two ends
                advance();
            }
        }

        @TruffleBoundary
        private static double random() {
            return Math.random();
        }
    }

    @Test
    public void testPropagateLoopProfileTwoEnds() {
        testPropagateLoopProfile(true);
    }

    @Test
    public void testPropagateLoopProfileMoreEnds() {
        testPropagateLoopProfile(false);
    }

    @Test
    public void testMeasuredLoopProfileReplacesInjectedHint() {
        setupInterpreterWarmupContext();
        RootNode root = toRootNode(frame -> {
            int limit = (int) frame.getArguments()[0];
            int i = 0;
            while (true) {
                Object status;
                if (CompilerDirectives.injectBranchProbability(0.5, i < limit)) {
                    CompilerDirectives.blackhole(i);
                    status = RepeatingNode.CONTINUE_LOOP_STATUS;
                } else {
                    CompilerDirectives.blackhole(limit);
                    status = null;
                }
                // A null check exercises the loop-exit rewrite, not integer phi elimination.
                if (CompilerDirectives.reportBranchProbability(0.1, status == null)) {
                    return i;
                }
                i++;
            }
        });
        assertLoopProfile(partialEval(root, 9), ProfileSource.PROFILED, 0.9);
    }

    private void testPropagateLoopProfile(boolean twoEnds) {
        // Must not compile immediately, the profile is not initialized until the first execution.
        setupInterpreterWarmupContext();
        for (ProfileSource source : new ProfileSource[]{ProfileSource.INJECTED, ProfileSource.PROFILED}) {
            assertPropagatedLoopProfile(twoEnds, true, source);
            assertPropagatedLoopProfile(twoEnds, false, source);
        }
    }

    private void assertPropagatedLoopProfile(boolean twoEnds, boolean trueContinue, ProfileSource source) {
        RootNode root = new TestPropagateLoopProfileRootNode(new TestRepeatingNode(9, twoEnds, trueContinue), source);
        assertLoopProfile(partialEval(root), source, trueContinue ? 0.9 : 0.1);
    }

    private static void assertLoopProfile(StructuredGraph graph, ProfileSource source, double expectedProbability) {
        IfNode ifNode = null;
        for (IfNode branch : graph.getNodes(IfNode.TYPE)) {
            if (branch.getProfileData().getProfileSource() == source) {
                Assert.assertNull("Multiple branches with source " + source, ifNode);
                ifNode = branch;
            }
        }
        Assert.assertNotNull("Missing loop branch with source " + source, ifNode);
        Assert.assertEquals("Expected true successor probability", expectedProbability, ifNode.getTrueSuccessorProbability(), 0.01);

        List<LoopBeginNode> loopBegins = graph.getNodes().filter(LoopBeginNode.class).snapshot();
        Assert.assertEquals(loopBegins.toString(), 1, loopBegins.size());
        ControlFlowGraph cfg = ControlFlowGraph.newBuilder(graph).connectBlocks(true).computeFrequency(true).build();
        for (LoopBeginNode loopBegin : loopBegins) {
            Assert.assertEquals("Expected loop frequency", 10.0, cfg.localLoopFrequency(loopBegin), 0.01);
        }
    }

}
