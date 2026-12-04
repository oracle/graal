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
package com.oracle.graal.pointsto.standalone.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.oracle.graal.pointsto.PointsToAnalysis;
import com.oracle.graal.pointsto.meta.AnalysisMetaAccess;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.phases.InlineBeforeAnalysisGraphDecoder;
import com.oracle.graal.pointsto.phases.InlineBeforeAnalysisPolicy;
import com.oracle.graal.pointsto.standalone.test.classes.InlineBeforeAnalysisAccountingCase;

import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.NodeSourcePosition;
import jdk.graal.compiler.nodes.CallTargetNode;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InlineInvokePlugin.InlineInfo;
import jdk.graal.compiler.nodes.graphbuilderconf.NodePlugin;
import jdk.graal.compiler.nodes.java.MethodCallTargetNode;
import jdk.graal.compiler.nodes.java.StoreFieldNode;
import jdk.graal.compiler.nodes.spi.CoreProviders;

public class InlineBeforeAnalysisAccountingTest extends StandaloneAnalysisTest {

    @Test
    public void testRootOnly() throws ReflectiveOperationException {
        check("leaf", null, true);
    }

    @Test
    public void testRepeatedInlining() throws ReflectiveOperationException {
        check("repeated", null, true, "leaf", "leaf");
    }

    @Test
    public void testRepeatedNestedInlining() throws ReflectiveOperationException {
        check("repeatedNested", null, true, "outer", "leaf", "outer", "leaf");
    }

    @Test
    public void testAbortedInlining() throws ReflectiveOperationException {
        StructuredGraph graph = check("repeated", "leaf", true);
        assertInvokes(graph, "leaf", "leaf");
    }

    @Test
    public void testAbortedOuterInlining() throws ReflectiveOperationException {
        StructuredGraph graph = check("repeatedNested", "outer", true);
        assertInvokes(graph, "outer", "outer");
    }

    @Test
    public void testAbortedInlineBetweenCommittedInlines() throws ReflectiveOperationException {
        StructuredGraph graph = check("mixed", "outer", true, "leaf", "leaf");
        assertInvokes(graph, "outer");
    }

    @Test
    public void testRecordingDisabled() throws ReflectiveOperationException {
        StructuredGraph graph = check("repeatedNested", null, false);
        assertFalse(graph.isRecordingInlinedMethods());
        assertInvokes(graph);
    }

    private StructuredGraph check(String rootName, String abortMethod, boolean recordInlinedMethods, String... expectedInlines) throws ReflectiveOperationException {
        PointsToAnalysis analysis = createAnalysis(InlineBeforeAnalysisAccountingCase.class);
        AnalysisMethod root = analysis.getMetaAccess().lookupJavaMethod(InlineBeforeAnalysisAccountingCase.class.getDeclaredMethod(rootName, int.class));
        TestPolicy policy = new TestPolicy(abortMethod);
        try (DebugContext debug = new DebugContext.Builder(analysis.getOptions()).build()) {
            StructuredGraph graph = new StructuredGraph.Builder(analysis.getOptions(), debug, StructuredGraph.AllowAssumptions.NO)
                            .method(root).recordInlinedMethods(recordInlinedMethods).build();
            InlineBeforeAnalysisGraphDecoder decoder = new TestDecoder(analysis, policy, graph, root);
            decoder.decode(root);
            assertEquals(List.of(expectedInlines), graph.getInlinedMethods().stream().map(m -> m.getName()).toList());
            int expectedBytecodes = root.getCodeSize();
            for (String name : expectedInlines) {
                expectedBytecodes += analysis.getMetaAccess().lookupJavaMethod(InlineBeforeAnalysisAccountingCase.class.getDeclaredMethod(name, int.class)).getCodeSize();
            }
            assertEquals(expectedBytecodes, graph.getBytecodeSize());
            if ("outer".equals(abortMethod)) {
                // Ensure a nested inline committed before its enclosing scope was rejected.
                assertTrue(policy.committed.contains("leaf"));
            }
            if (abortMethod != null) {
                assertTrue(policy.aborted.contains(abortMethod));
            }
            return graph;
        }
    }

    private static void assertInvokes(StructuredGraph graph, String... expected) {
        List<String> actual = new ArrayList<>();
        for (var invoke : graph.getInvokes()) {
            actual.add(invoke.callTarget().targetMethod().getName());
        }
        assertEquals(List.of(expected), actual);
    }

    private static final class TestDecoder extends InlineBeforeAnalysisGraphDecoder {
        private final AnalysisMethod root;

        TestDecoder(PointsToAnalysis analysis, TestPolicy policy, StructuredGraph graph, AnalysisMethod root) {
            super(analysis, policy, graph, analysis.getProviders(root), null);
            this.root = root;
        }

        @Override
        protected LoopScope tryInline(PEMethodScope scope, LoopScope loopScope, InvokeData invokeData, MethodCallTargetNode callTarget) {
            // Standalone marks all methods never-inline. Enable only the fixture calls.
            if (callTarget.invokeKind().isDirect() && callTarget.targetMethod().getDeclaringClass().equals(root.getDeclaringClass())) {
                return doInline(scope, loopScope, invokeData, InlineInfo.createStandardInlineInfo(callTarget.targetMethod()), callTarget.arguments().toArray(ValueNode.EMPTY_ARRAY));
            }
            return null;
        }
    }

    private static final class TestPolicy extends InlineBeforeAnalysisPolicy {
        private final String abortMethod;
        private final List<String> committed = new ArrayList<>();
        private final List<String> aborted = new ArrayList<>();

        TestPolicy(String abortMethod) {
            super(new NodePlugin[0]);
            this.abortMethod = abortMethod;
        }

        private final class Scope extends AbstractPolicyScope {
            private final AnalysisMethod method;

            Scope(int depth, AnalysisMethod method) {
                super(depth);
                this.method = method;
            }

            @Override
            public void commitCalleeScope(AbstractPolicyScope callee) {
                committed.add(((Scope) callee).method.getName());
            }

            @Override
            public void abortCalleeScope(AbstractPolicyScope callee) {
                aborted.add(((Scope) callee).method.getName());
            }

            @Override
            public boolean processNode(AnalysisMetaAccess metaAccess, AnalysisMethod target, Node node) {
                // Each fixture stores after its nested calls, allowing them to commit first.
                return !(target.getName().equals(abortMethod) && node instanceof StoreFieldNode);
            }

            @Override
            public boolean processNonInlinedInvoke(CoreProviders providers, CallTargetNode node) {
                return true;
            }
        }

        @Override
        protected boolean shouldInlineInvoke(GraphBuilderContext b, AbstractPolicyScope scope, AnalysisMethod rootMethod, AnalysisMethod method, ValueNode[] args) {
            return method.getDeclaringClass().equals(rootMethod.getDeclaringClass());
        }

        @Override
        protected InlineInfo createInvokeInfo(AnalysisMethod method) {
            return InlineInfo.createStandardInlineInfo(method);
        }

        @Override
        protected boolean needsExplicitExceptions() {
            return true;
        }

        @Override
        protected boolean tryInvocationPlugins() {
            return false;
        }

        @Override
        protected FixedWithNextNode processInvokeArgs(AnalysisMethod targetMethod, FixedWithNextNode insertionPoint, ValueNode[] arguments, NodeSourcePosition sourcePosition) {
            return insertionPoint;
        }

        @Override
        protected AbstractPolicyScope createRootScope() {
            return new Scope(0, null);
        }

        @Override
        protected AbstractPolicyScope openCalleeScope(AbstractPolicyScope outer, AnalysisMethod caller, AnalysisMethod method) {
            return new Scope(outer.inliningDepth + 1, method);
        }

        @Override
        protected boolean shouldOmitIntermediateMethodInState(AnalysisMethod method) {
            return false;
        }
    }
}
