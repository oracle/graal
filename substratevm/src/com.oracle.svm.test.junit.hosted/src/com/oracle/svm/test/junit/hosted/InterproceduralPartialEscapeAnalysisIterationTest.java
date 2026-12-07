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

import org.graalvm.collections.EconomicSet;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.phases.priorityinline.InterproceduralPartialEscapeAnalysisPhase;

import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.StructuredGraph.ScheduleResult;
import jdk.graal.compiler.nodes.cfg.ControlFlowGraph;
import jdk.graal.compiler.nodes.spi.CoreProviders;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.common.CanonicalizerPhase;
import jdk.graal.compiler.virtual.phases.ea.EffectsPhase;
import jdk.graal.compiler.virtual.phases.ea.ReadEliminationClosure;

public class InterproceduralPartialEscapeAnalysisIterationTest extends GraalCompilerTest {
    public static int snippet(int value) {
        return value;
    }

    /**
     * Model an analysis-only traversal that requests post-processing. Adding a node there gives
     * the shared effects loop a reason to run again on exactly the same graph.
     */
    private static final class CountingPhase extends InterproceduralPartialEscapeAnalysisPhase {
        private int passes;

        CountingPhase(OptionValues options) {
            super(CanonicalizerPhase.create(), options);
        }

        @Override
        protected EffectsPhase.Closure<?> createEffectsClosure(CoreProviders context, ScheduleResult schedule, ControlFlowGraph cfg, OptionValues options) {
            passes++;
            return new ReadEliminationClosure(cfg, false) {
                @Override
                public boolean needsApplyEffects() {
                    Assert.assertFalse("The continuation must come from post-processing", hasChanged());
                    return true;
                }
            };
        }

        @Override
        protected void postIteration(StructuredGraph graph, CoreProviders context, EconomicSet<Node> changedNodes) {
            ConstantNode.forInt(1000 + passes, graph);
        }
    }

    private void checkPasses(int configured, int expected) {
        OptionValues options = new OptionValues(getInitialOptions(), GraalOptions.EscapeAnalysisIterations, configured);
        StructuredGraph graph = parseEager(getResolvedJavaMethod("snippet"), AllowAssumptions.NO, options);
        CountingPhase phase = new CountingPhase(options);
        phase.runAnalysis(graph, getProviders());
        Assert.assertEquals("IPEA passes on one graph with EscapeAnalysisIterations=" + configured, expected, phase.passes);
    }

    @Test
    public void disabled() {
        checkPasses(0, 0);
    }

    @Test
    public void singleIteration() {
        checkPasses(1, 1);
    }

    @Test
    public void postProcessingAddsNode() {
        checkPasses(2, 1);
    }
}
