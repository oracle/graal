/*
 * Copyright (c) 2024, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.copying;

import static jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options.Vectorization;

import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.nodeinfo.NodeCycles;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodeinfo.NodeSize;
import jdk.graal.compiler.nodes.GraphState;
import jdk.graal.compiler.nodes.LogicConstantNode;
import jdk.graal.compiler.nodes.LogicNode;
import jdk.graal.compiler.nodes.spi.Lowerable;
import jdk.graal.compiler.nodes.spi.LoweringProvider;
import jdk.graal.compiler.nodes.spi.LoweringTool;
import jdk.graal.compiler.vector.architecture.VectorArchitecture;
import jdk.graal.compiler.vector.architecture.VectorLoweringProvider;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.TriState;

/**
 * A node for checking during a runtime compilation whether vectorization support is available.
 * "Vectorization support" means that the {@code Vectorization} option is set, a
 * {@link VectorLoweringProvider} is available, and the vector lowering phases will run in the
 * current compilation. The latter condition excludes economy (Truffle tier 1) compilations. As
 * there is no direct way to query the compiler configuration or the phase suite, this check relies
 * on stage flags set during the compilation.
 * <p/>
 *
 * This node is meant to be used to set up the following code shape:
 *
 * <pre>
 * if (HaveRuntimeVectorization) {
 *     // vector code
 * } else {
 *     // scalar code
 * }
 * </pre>
 *
 * This node will rewrite itself to a logic constant once it can determine whether all conditions
 * for vector support are satisfied. This will happen during low tier lowering at the latest.
 */
@NodeInfo(size = NodeSize.SIZE_0, cycles = NodeCycles.CYCLES_0)
public class HaveRuntimeVectorizationNode extends LogicNode implements Lowerable {
    public static final NodeClass<HaveRuntimeVectorizationNode> TYPE = NodeClass.create(HaveRuntimeVectorizationNode.class);

    public HaveRuntimeVectorizationNode() {
        super(TYPE);
    }

    /**
     * Tries to determine if vectorization is supported by the target and vector nodes can be
     * lowered in the current compiler configuration. Warning: Do not call this from a
     * canonicalization rule, since canonicalizations can run at image build time. We want to delay
     * this decision to compilations that happen at image run time.
     */
    private TriState haveVectorization(LoweringProvider lowerer) {
        if (!Vectorization.getValue(graph().getOptions())) {
            return TriState.FALSE;
        }
        if (!(lowerer instanceof VectorLoweringProvider vectorLoweringProvider)) {
            return TriState.FALSE;
        }
        VectorArchitecture arch = vectorLoweringProvider.getVectorArchitecture();
        if (arch.getMaxVectorLength(StampFactory.forKind(JavaKind.Long)) == 1) {
            return TriState.FALSE;
        }
        if (graph().getGraphState().requiresFutureStage(GraphState.StageFlag.VECTOR_LOWERING)) {
            /*
             * If we get here, vectorization is allowed by flags, is supported by the target, and we
             * now know that vector lowering will run, i.e., we are in a compiler configuration that
             * supports high-level vector nodes.
             */
            return TriState.TRUE;
        }
        return TriState.UNKNOWN;
    }

    @Override
    public void lower(LoweringTool tool) {
        TriState haveVectorization = haveVectorization(tool.getLowerer());
        if (haveVectorization.isKnown()) {
            replaceAtUsagesAndDelete(LogicConstantNode.forBoolean(haveVectorization.toBoolean(), graph()));
        } else if (tool.getLoweringStage() == LoweringTool.StandardLoweringStage.LOW_TIER) {
            /* We couldn't prove that vectorization is allowed, so be conservative. */
            replaceAtUsagesAndDelete(LogicConstantNode.contradiction(graph()));
        }
    }
}
