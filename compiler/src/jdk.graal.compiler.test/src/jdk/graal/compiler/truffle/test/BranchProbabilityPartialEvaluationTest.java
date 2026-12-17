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

package jdk.graal.compiler.truffle.test;

import org.graalvm.polyglot.Context;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.dsl.AOTSupport;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateAOT;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.dsl.test.AOTSupportTest;
import com.oracle.truffle.api.dsl.test.AOTSupportTest.TestLanguage;
import com.oracle.truffle.api.bytecode.test.BytecodeDSLTestLanguage;
import com.oracle.truffle.api.bytecode.test.basic_interpreter.AbstractBasicInterpreterTest;
import com.oracle.truffle.api.bytecode.test.basic_interpreter.AbstractBasicInterpreterTest.TestRun;
import com.oracle.truffle.api.bytecode.test.basic_interpreter.BasicInterpreter;
import com.oracle.truffle.api.bytecode.test.basic_interpreter.BasicInterpreterBuilder.BytecodeVariant;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ExecutionSignature;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.profiles.CountingConditionProfile;
import com.oracle.truffle.api.profiles.InlinedCountingConditionProfile;
import com.oracle.truffle.api.profiles.InlinedLoopConditionProfile;
import com.oracle.truffle.api.profiles.LoopConditionProfile;
import com.oracle.truffle.runtime.OptimizedCallTarget;

import jdk.graal.compiler.nodes.AbstractBeginNode;
import jdk.graal.compiler.nodes.FixedNode;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.ProfileData.ProfileSource;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.cfg.ControlFlowGraph;
import jdk.graal.compiler.nodes.cfg.HIRBlock;
import jdk.graal.compiler.nodes.debug.BlackholeNode;
import jdk.graal.compiler.nodes.java.MethodCallTargetNode;
import jdk.graal.compiler.truffle.test.BranchProbabilityPartialEvaluationTestFactory.AOTProfileNodeGen;
import jdk.graal.compiler.truffle.test.BranchProbabilityPartialEvaluationTestFactory.InlinedLoopProfileNodeGen;
import jdk.graal.compiler.truffle.test.BranchProbabilityPartialEvaluationTestFactory.InlinedProfileNodeGen;
import jdk.vm.ci.meta.ResolvedJavaMethod;

public class BranchProbabilityPartialEvaluationTest extends PartialEvaluationTest {

    @Before
    public void setupProfileContext() {
        // Profile warmup must stay in the interpreter even in the compile-immediately gate.
        setupContext(Context.newBuilder().allowExperimentalOptions(true).option("engine.CompileImmediately", "false").option("engine.BackgroundCompilation", "false"));
    }

    @Test
    public void testReportedAndInjectedProbabilitySources() {
        RootNode measured = toRootNode(frame -> {
            if (CompilerDirectives.reportBranchProbability(0.75, (int) frame.getArguments()[0] > 0)) {
                CompilerDirectives.blackhole(1);
            }
            return 0;
        });
        RootNode hint = toRootNode(frame -> {
            if (CompilerDirectives.injectBranchProbability(0.75, (int) frame.getArguments()[0] > 0)) {
                CompilerDirectives.blackhole(1);
            }
            return 0;
        });
        assertBlackholeProbability(partialEval(measured, 1), ProfileSource.PROFILED, 0.75);
        assertBlackholeProbability(partialEval(hint, 1), ProfileSource.INJECTED, 0.75);
    }

    @Test
    public void testCountingConditionProfiles() {
        preventProfileCalls = true;
        for (boolean inlined : new boolean[]{false, true}) {
            RootNode root = new CountingProfileRootNode(inlined);
            for (int i = 0; i < 4; i++) {
                root.getCallTarget().call(i != 0);
            }
            assertBlackholeProbability(partialEval(root, true), ProfileSource.PROFILED, 0.75);
        }
    }

    private static final class CountingProfileRootNode extends RootNode {
        private final CountingConditionProfile profile;
        @Child private InlinedProfileNode inlinedProfile;

        CountingProfileRootNode(boolean inlined) {
            super(null);
            profile = inlined ? null : CountingConditionProfile.create();
            inlinedProfile = inlined ? InlinedProfileNodeGen.create() : null;
        }

        @Override
        public Object execute(VirtualFrame frame) {
            boolean condition = (boolean) frame.getArguments()[0];
            if (inlinedProfile != null) {
                if (inlinedProfile.execute(condition)) {
                    CompilerDirectives.blackhole(1);
                }
            } else if (profile.profile(condition)) {
                CompilerDirectives.blackhole(1);
            }
            return 0;
        }
    }

    @GenerateInline(false)
    abstract static class InlinedProfileNode extends Node {
        abstract boolean execute(boolean condition);

        @Specialization
        boolean doProfile(boolean condition, @Cached InlinedCountingConditionProfile profile) {
            return profile.profile(this, condition);
        }
    }

    @Test
    public void testEmptyAndObservedLoopConditionProfiles() {
        preventProfileCalls = true;
        for (boolean inlined : new boolean[]{false, true}) {
            LoopProfileRootNode root = new LoopProfileRootNode(inlined);
            assertBlackholeProbability(partialEval(root, true), ProfileSource.UNKNOWN, 0.5);
            root.observeExit();
            assertBlackholeProbability(partialEval(root, true), ProfileSource.PROFILED, 0.0);
        }
    }

    private static final class LoopProfileRootNode extends RootNode {
        private final LoopConditionProfile profile;
        @Child private InlinedLoopProfileNode inlinedProfile;

        LoopProfileRootNode(boolean inlined) {
            super(null);
            profile = inlined ? null : LoopConditionProfile.create();
            inlinedProfile = inlined ? InlinedLoopProfileNodeGen.create() : null;
            if (inlinedProfile != null) {
                inlinedProfile.execute(false, false);
            }
        }

        void observeExit() {
            if (inlinedProfile != null) {
                inlinedProfile.execute(false, true);
            } else {
                profile.profileCounted(0);
            }
        }

        @Override
        public Object execute(VirtualFrame frame) {
            boolean condition = (boolean) frame.getArguments()[0];
            if (inlinedProfile != null ? inlinedProfile.execute(condition, false) : profile.inject(condition)) {
                CompilerDirectives.blackhole(1);
            }
            return 0;
        }
    }

    @GenerateInline(false)
    abstract static class InlinedLoopProfileNode extends Node {
        abstract boolean execute(boolean condition, boolean observeExit);

        @Specialization
        boolean doProfile(boolean condition, boolean observeExit, @Cached InlinedLoopConditionProfile profile) {
            if (observeExit) {
                profile.profileCounted(this, 0);
            }
            return profile.inject(this, condition);
        }
    }

    @Test
    public void testAOTProfileSeedsAreNotReported() {
        preventProfileCalls = true;
        Context.getCurrent().initialize(AOTSupportTest.LANGUAGE_ID);
        for (ProfileKind kind : ProfileKind.values()) {
            RootNode root = new RootNode(TestLanguage.getCurrentLanguage()) {
                @Child private AOTProfileNode profile = AOTProfileNodeGen.create(kind);

                @Override
                protected ExecutionSignature prepareForAOT() {
                    AOTSupport.prepareForAOT(this);
                    return ExecutionSignature.create(Integer.class, new Class<?>[]{Boolean.class});
                }

                @Override
                public Object execute(VirtualFrame frame) {
                    if (profile.execute((boolean) frame.getArguments()[0])) {
                        CompilerDirectives.blackhole(1);
                    }
                    return 0;
                }
            };
            OptimizedCallTarget target = (OptimizedCallTarget) root.getCallTarget();
            Assert.assertTrue(target.prepareForAOT());
            assertBlackholeProbability(partialEval(root, true), ProfileSource.UNKNOWN, 0.5);

            // The first interpreted execution resets the AOT-prepared profiles.
            target.call(false);
            target.call(true);
            assertBlackholeProbability(partialEval(root, true), ProfileSource.PROFILED, 0.5);
        }
    }

    enum ProfileKind {
        COUNTING,
        INLINED_COUNTING,
        LOOP,
        INLINED_LOOP
    }

    @GenerateAOT
    @GenerateInline(false)
    abstract static class AOTProfileNode extends Node {
        final ProfileKind kind;

        AOTProfileNode(ProfileKind kind) {
            this.kind = kind;
        }

        abstract boolean execute(boolean condition);

        @Specialization
        boolean doProfile(boolean condition,
                        @Cached(inline = false) CountingConditionProfile counting,
                        @Cached InlinedCountingConditionProfile inlinedCounting,
                        @Cached(inline = false) LoopConditionProfile loop,
                        @Cached InlinedLoopConditionProfile inlinedLoop) {
            return switch (kind) {
                case COUNTING -> counting.profile(condition);
                case INLINED_COUNTING -> inlinedCounting.profile(this, condition);
                case LOOP -> loop.profile(condition);
                case INLINED_LOOP -> inlinedLoop.profile(this, condition);
            };
        }
    }

    @Test
    public void testMeasuredEndpointsReplaceInjectedHint() {
        for (boolean taken : new boolean[]{false, true}) {
            RootNode root = toRootNode(frame -> {
                boolean condition = materializeWithHint((int) frame.getArguments()[0]);
                if (CompilerDirectives.reportBranchProbability(taken ? 1.0 : 0.0, condition)) {
                    CompilerDirectives.blackhole(1);
                }
                return 0;
            });
            assertBlackholeProbability(partialEval(root, taken ? 1 : -1), ProfileSource.PROFILED, taken ? 1.0 : 0.0);
        }
    }

    private static boolean materializeWithHint(int value) {
        if (CompilerDirectives.injectBranchProbability(0.75, value > 0)) {
            CompilerDirectives.blackhole(2);
            return true;
        }
        CompilerDirectives.blackhole(3);
        return false;
    }

    @Test
    public void testGeneratedBytecodeBranchProfile() {
        Context.getCurrent().initialize(BytecodeDSLTestLanguage.ID);
        preventProfileCalls = true;
        ResolvedJavaMethod blackhole = getResolvedJavaMethod(BasicInterpreter.Blackhole.class, "perform", Object.class);
        for (BytecodeVariant variant : AbstractBasicInterpreterTest.allVariants()) {
            TestRun run = new TestRun(variant, false, false, false);
            BasicInterpreter root = AbstractBasicInterpreterTest.parseNode(run, BytecodeDSLTestLanguage.REF.get(null), "branchProbability", b -> {
                b.beginRoot();
                b.beginIfThen();
                b.emitLoadArgument(0);
                b.beginBlackhole();
                b.emitLoadConstant(1L);
                b.endBlackhole();
                b.endIfThen();
                b.beginReturn();
                b.emitLoadConstant(0L);
                b.endReturn();
                b.endRoot();
            });
            root.getBytecodeNode().setUncachedThreshold(0);
            for (int i = 0; i < 4; i++) {
                Assert.assertEquals(0L, root.getCallTarget().call(i != 0));
            }
            StructuredGraph graph = partialEval(root, true);
            FixedNode marker = null;
            for (MethodCallTargetNode call : graph.getNodes(MethodCallTargetNode.TYPE)) {
                if (call.targetMethod().equals(blackhole)) {
                    Assert.assertNull(marker);
                    marker = call.invoke().asFixedNode();
                }
            }
            assertBranchProbability(graph, marker, ProfileSource.PROFILED, 0.75);
        }
    }

    private static void assertBlackholeProbability(StructuredGraph graph, ProfileSource source, double expectedProbability) {
        FixedNode marker = null;
        for (BlackholeNode node : graph.getNodes().filter(BlackholeNode.class)) {
            if (node.getValue().isConstant() && node.getValue().asJavaConstant().asInt() == 1) {
                Assert.assertNull(marker);
                marker = node;
            }
        }
        assertBranchProbability(graph, marker, source, expectedProbability);
    }

    private static void assertBranchProbability(StructuredGraph graph, FixedNode marker, ProfileSource source, double expectedProbability) {
        Assert.assertNotNull("Missing taken-path marker", marker);
        IfNode branch = null;
        for (IfNode candidate : graph.getNodes(IfNode.TYPE)) {
            if (candidate.getProfileData().getProfileSource() == source) {
                Assert.assertNull("Multiple branches with source " + source, branch);
                branch = candidate;
            }
        }
        Assert.assertNotNull("Missing branch with source " + source, branch);
        ControlFlowGraph cfg = ControlFlowGraph.newBuilder(graph).connectBlocks(true).computeDominators(true).build();
        HIRBlock markerBlock = cfg.blockFor(marker);
        boolean trueEdge = cfg.blockFor(branch.trueSuccessor()).dominates(markerBlock);
        boolean falseEdge = cfg.blockFor(branch.falseSuccessor()).dominates(markerBlock);
        Assert.assertTrue("Exactly one edge must lead to the marker", trueEdge ^ falseEdge);
        AbstractBeginNode taken = branch.successor(trueEdge);
        Assert.assertEquals(expectedProbability, branch.probability(taken), 0.0);
    }
}
