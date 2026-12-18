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

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.core.common.CompilationIdentifier;
import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.phases.MidTier;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.core.test.TestPhase;
import jdk.graal.compiler.loop.phases.CountedStripMiningPhase;
import jdk.graal.compiler.loop.phases.LoopRotationPhase;
import jdk.graal.compiler.nodes.AbstractBeginNode;
import jdk.graal.compiler.nodes.FixedGuardNode;
import jdk.graal.compiler.nodes.GuardNode;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.extended.GuardedNode;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.common.ConditionalEliminationPhase;
import jdk.graal.compiler.phases.tiers.Suites;
import jdk.graal.compiler.replacements.nodes.arithmetic.IntegerExactArithmeticNode;
import jdk.graal.compiler.replacements.nodes.arithmetic.IntegerExactOverflowNode;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * Tests counted strip mining where the IV update takes a guard input.
 */
public class CountedStripMiningGuardedIVTest extends GraalCompilerTest {
    /**
     * Manually converts the fixed overflow guard to a floating guard anchored at the start of
     * its block. Normal lowering would anchor it above the loop, preventing strip mining.
     */
    @Override
    protected StructuredGraph parseForCompile(ResolvedJavaMethod method, CompilationIdentifier compilationId, OptionValues options) {
        StructuredGraph graph = super.parseForCompile(method, compilationId, options);
        Assert.assertEquals("The fixture must contain one loop", 1, graph.getNodes(LoopBeginNode.TYPE).count());
        int overflowGuards = 0;
        for (FixedGuardNode guard : graph.getNodes(FixedGuardNode.TYPE).snapshot()) {
            if (guard.getCondition() instanceof IntegerExactOverflowNode) {
                AbstractBeginNode anchor = AbstractBeginNode.prevBegin(guard);
                Assert.assertTrue("The overflow guard must be in the loop header", anchor instanceof LoopBeginNode);
                GuardNode floatingGuard = graph.unique(new GuardNode(guard.getCondition(), anchor, guard.getReason(), guard.getAction(), guard.isNegated(),
                                guard.getSpeculation(), guard.getNoDeoptSuccessorPosition()));
                graph.replaceFixedWithFloating(guard, floatingGuard);
                overflowGuards++;
            }
        }
        Assert.assertEquals("The fixture must contain one exact arithmetic guard", 1, overflowGuards);
        return graph;
    }

    /**
     * Checks the guarded backedge update immediately before and after counted strip mining.
     */
    @Override
    protected Suites createSuites(OptionValues opts) {
        Suites suites = super.createSuites(opts);
        var position = suites.getMidTier().findPhase(CountedStripMiningPhase.class);
        Assert.assertNotNull("Expected counted strip mining in the mid tier", position);
        position.previous();
        position.add(checkGuardedUpdate(false));
        position.next();
        position.add(checkGuardedUpdate(true));
        return suites;
    }

    /**
     * Checks that the overflow guard tests the IV carried by the exact update's own phi.
     */
    private static TestPhase checkGuardedUpdate(boolean afterStripMining) {
        return new TestPhase() {
            @Override
            protected void run(StructuredGraph graph) {
                LoopBeginNode loop = graph.getNodes(LoopBeginNode.TYPE).filter(n -> !afterStripMining || ((LoopBeginNode) n).isCountedStripMinedInner()).first();
                Assert.assertNotNull("Expected the original loop or the strip-mined inner loop", loop);
                ValuePhiNode phi = loop.valuePhis().filter(p -> ((ValuePhiNode) p).singleBackValueOrThis() instanceof IntegerExactArithmeticNode).first();
                Assert.assertNotNull("Missing exact IV update " + (afterStripMining ? "after" : "before") + " counted strip mining", phi);
                Assert.assertTrue("The exact IV update must consume a floating overflow guard for its own IV",
                                phi.singleBackValueOrThis() instanceof GuardedNode update && update.getGuard() instanceof GuardNode guard &&
                                                guard.getCondition() instanceof IntegerExactOverflowNode overflow && (overflow.getX() == phi || overflow.getY() == phi));
            }
        };
    }

    /**
     * Checks that the loop is strip mined.
     */
    @Override
    protected void checkMidTierGraph(StructuredGraph graph) {
        assertTrue("The regression must exercise counted strip mining",
                        graph.getNodes(LoopBeginNode.TYPE).filter(n -> ((LoopBeginNode) n).isCountedStripMinedInner()).isNotEmpty());
    }

    /**
     * Preserves the exact updates and the overflow guard until strip mining.
     */
    private static OptionValues options() {
        return new OptionValues(getInitialOptions(),
                        CountedStripMiningPhase.Options.StripMineALot, true,
                        CountedStripMiningPhase.Options.CountedStripMiningInnerLoopTrips, 10,
                        // Keep the stride phi and its update observable after strip mining.
                        CountedStripMiningPhase.Options.RewriteStripMinedCounterTo32Bit, false,
                        MidTier.Options.StripMineNonCountedLoops, false,
                        LoopRotationPhase.Options.LoopRotation, false,
                        GraalOptions.LoopPeeling, false,
                        GraalOptions.SpeculativeGuardMovement, false,
                        ConditionalEliminationPhase.Options.MoveGuardsUpwards, false,
                        MidTier.Options.OptExactArithmetic, false);
    }

    public static int subtractIntSnippet(int start, int limit) {
        if (start <= limit) {
            return start;
        }
        int i = start;
        do {
            GraalDirectives.sideEffect(i);
            i = Math.subtractExact(i, 3);
        } while (i > limit);
        return i;
    }

    @Test
    public void testSubtractInt() {
        test(options(), "subtractIntSnippet", 31, 0);
    }

    public static int addIntSnippet(int start, int limit) {
        if (start >= limit) {
            return start;
        }
        int i = start;
        do {
            GraalDirectives.sideEffect(i);
            i = Math.addExact(i, 3);
        } while (i < limit);
        return i;
    }

    @Test
    public void testAddInt() {
        test(options(), "addIntSnippet", 0, 31);
    }

    /**
     * Accumulates the updated IV in the body and returns both the sum and the final IV.
     */
    public static long useUpdatedIVSnippet(int start, int limit) {
        if (start <= limit) {
            return Integer.toUnsignedLong(start);
        }
        int i = start;
        int sum = 0;
        do {
            i = Math.subtractExact(i, 3);
            GraalDirectives.sideEffect(i);
            sum += i;
        } while (i > limit);
        return ((long) sum << 32) | Integer.toUnsignedLong(i);
    }

    @Test
    public void testUseUpdatedIV() {
        // Eleven iterations cross the ten-iteration strip boundary.
        test(options(), "useUpdatedIVSnippet", 31, 0);
    }
}
