/*
 * Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.nodes.test;

import java.util.ArrayList;
import java.util.List;

import com.oracle.truffle.api.CompilerDirectives.EarlyInline;

import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.common.CompilationIdentifier;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.debug.DebugContext.Builder;
import jdk.graal.compiler.java.BytecodeParserOptions;
import jdk.graal.compiler.nodes.EncodedGraph;
import jdk.graal.compiler.nodes.GraphDecoder;
import jdk.graal.compiler.nodes.GraphEncoder;
import jdk.graal.compiler.nodes.Invoke;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InlineInvokePlugin.InlineInfo;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.common.inlining.InliningUtil;
import jdk.graal.compiler.replacements.GraphKit;
import jdk.graal.compiler.truffle.phases.TruffleEarlyInliningPhase;
import jdk.graal.compiler.util.CollectionsUtil;
import org.junit.Assert;
import org.junit.Test;

import jdk.vm.ci.meta.ResolvedJavaMethod;

public class StructuredGraphTest extends GraalCompilerTest {

    @Override
    protected InlineInfo bytecodeParserShouldInlineInvoke(GraphBuilderContext b, ResolvedJavaMethod method, ValueNode[] args) {
        if (BytecodeParserOptions.InlineDuringParsing.getValue(b.getOptions()) && b.getDepth() < 1) {
            return InlineInfo.createStandardInlineInfo(method);
        }
        return InlineInfo.DO_NOT_INLINE_WITH_EXCEPTION;
    }

    @Test
    public void testGetBytecodeSize() {
        OptionValues options = getInitialOptions();
        DebugContext debug = new Builder(options).build();
        ResolvedJavaMethod rootMethod = getResolvedJavaMethod("testGetBytecodeSize");

        // Test graph with root method and inlined methods
        StructuredGraph graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).method(rootMethod).build();
        Assert.assertTrue(graph.getInlinedMethods().isEmpty());
        Assert.assertEquals(rootMethod.getCodeSize(), graph.getBytecodeSize());
        ResolvedJavaMethod otherMethod = getResolvedJavaMethod(GraalCompilerTest.class, "createSuites");
        int expectedBytecodeSize = rootMethod.getCodeSize();
        for (int i = 0; i < 10; i++) {
            graph.recordInlinedMethod(otherMethod);
            expectedBytecodeSize += otherMethod.getCodeSize();
        }
        Assert.assertEquals(expectedBytecodeSize, graph.getBytecodeSize());

        // Test graph with only root method, no inlined methods
        graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).method(rootMethod).build();
        expectedBytecodeSize = rootMethod.getCodeSize();
        Assert.assertEquals(expectedBytecodeSize, graph.getBytecodeSize());

        // Test graph with no root method, only inlined methods
        graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).build();
        expectedBytecodeSize = 0;
        for (int i = 0; i < 10; i++) {
            graph.recordInlinedMethod(otherMethod);
            expectedBytecodeSize += otherMethod.getCodeSize();
        }
        Assert.assertEquals(expectedBytecodeSize, graph.getBytecodeSize());

        // Test graph with no root method, no inlined methods
        graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).build();
        expectedBytecodeSize = 0;
        Assert.assertEquals(expectedBytecodeSize, graph.getBytecodeSize());

        // Without method recording, only the root method is known.
        graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).method(rootMethod).recordInlinedMethods(false).build();
        graph.recordInlinedMethod(otherMethod);
        Assert.assertEquals(rootMethod.getCodeSize(), graph.getBytecodeSize());
        Assert.assertTrue(graph.getInlinedMethods().isEmpty());

        graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).recordInlinedMethods(false).build();
        Assert.assertEquals(0, graph.getBytecodeSize());
    }

    public static int bytecodeSizeRoot(int value) {
        return value * 31 + 7;
    }

    @EarlyInline
    public static int bytecodeSizeCallee(int value) {
        return value + 1;
    }

    public static int bytecodeSizeCaller(int value) {
        return bytecodeSizeCallee(value) + bytecodeSizeCallee(value + 1);
    }

    public static int bytecodeSizeRecursive(int depth, int value) {
        if (depth == 0) {
            return value;
        }
        return bytecodeSizeRecursive(depth - 1, value + 1);
    }

    private StructuredGraph parseBytecodeSizeSnippet(String name, boolean inlineDuringParsing) {
        OptionValues options = new OptionValues(getInitialOptions(), BytecodeParserOptions.InlineDuringParsing, inlineDuringParsing);
        StructuredGraph graph = parseEager(getResolvedJavaMethod(name), AllowAssumptions.YES, options);
        return graph;
    }

    private static List<Invoke> invokes(StructuredGraph graph) {
        List<Invoke> invokes = new ArrayList<>();
        graph.getInvokes().forEach(invokes::add);
        return invokes;
    }

    @Test
    public void testGetBytecodeSizeAfterParsing() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeRoot", false);
        Assert.assertTrue(graph.getInlinedMethods().isEmpty());
        Assert.assertEquals(graph.method().getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testGetBytecodeSizeAfterParserInlining() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeCaller", true);
        Assert.assertTrue(invokes(graph).isEmpty());
        ResolvedJavaMethod callee = getResolvedJavaMethod("bytecodeSizeCallee");
        Assert.assertEquals(List.of(callee, callee), graph.getInlinedMethods());
        Assert.assertEquals(graph.method().getCodeSize() + 2 * getResolvedJavaMethod("bytecodeSizeCallee").getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testGetBytecodeSizeAfterGraphInlining() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeCaller", false);
        StructuredGraph inlineGraph = parseBytecodeSizeSnippet("bytecodeSizeCallee", false);
        List<Invoke> invokes = invokes(graph);
        Assert.assertEquals(2, invokes.size());
        for (Invoke invoke : invokes) {
            InliningUtil.inline(invoke, inlineGraph, false, inlineGraph.method());
        }
        Assert.assertTrue(invokes(graph).isEmpty());
        Assert.assertEquals(List.of(inlineGraph.method(), inlineGraph.method()), graph.getInlinedMethods());
        Assert.assertEquals(graph.method().getCodeSize() + 2 * inlineGraph.method().getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testEarlyInliningMethodRecording() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeCaller", false);
        new TruffleEarlyInliningPhase(graph.getOptions(), createCanonicalizerPhase(), getProviders(),
                        method -> parseEager(method, AllowAssumptions.YES, graph.getOptions()), getMetaAccess().lookupJavaType(EarlyInline.class)).apply(graph);
        ResolvedJavaMethod callee = getResolvedJavaMethod("bytecodeSizeCallee");
        Assert.assertTrue(invokes(graph).isEmpty());
        Assert.assertEquals(List.of(callee, callee), graph.getInlinedMethods());
        Assert.assertEquals(graph.method().getCodeSize() + 2 * callee.getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testGetBytecodeSizeAfterRecursiveParserInlining() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeRecursive", true);
        Assert.assertEquals(1, invokes(graph).size());
        Assert.assertEquals(List.of(graph.method()), graph.getInlinedMethods());
        Assert.assertEquals(2 * graph.method().getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testGetBytecodeSizeAfterRecursiveGraphInlining() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeRecursive", false);
        StructuredGraph inlineGraph = parseBytecodeSizeSnippet("bytecodeSizeRecursive", false);
        InliningUtil.inline(invokes(graph).getFirst(), inlineGraph, false, inlineGraph.method());
        Assert.assertEquals(1, invokes(graph).size());
        Assert.assertEquals(List.of(graph.method()), graph.getInlinedMethods());
        Assert.assertEquals(2 * graph.method().getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testRecordInlinedGraph() {
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(getResolvedJavaMethod("bytecodeSizeRoot")).build();
        StructuredGraph inlineGraph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(getResolvedJavaMethod("bytecodeSizeCallee")).build();
        ResolvedJavaMethod nested = getResolvedJavaMethod("bytecodeSizeRecursive");
        inlineGraph.recordInlinedMethod(nested);
        graph.recordInlinedGraph(inlineGraph);
        graph.recordInlinedGraph(inlineGraph);
        Assert.assertEquals(List.of(inlineGraph.method(), nested, inlineGraph.method(), nested), graph.getInlinedMethods());
        Assert.assertEquals(graph.method().getCodeSize() + 2 * (inlineGraph.method().getCodeSize() + nested.getCodeSize()), graph.getBytecodeSize());
    }

    @Test
    public void testRecordRecursiveInlinedGraph() {
        ResolvedJavaMethod method = getResolvedJavaMethod("bytecodeSizeRecursive");
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(method).build();
        StructuredGraph inlineGraph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(method).build();
        graph.recordInlinedGraph(inlineGraph);
        graph.recordInlinedGraph(inlineGraph);
        Assert.assertEquals(List.of(method, method), graph.getInlinedMethods());
        Assert.assertEquals(3 * method.getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testRecordInlinedGraphWithoutRecording() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeRoot", false);
        ResolvedJavaMethod callee = getResolvedJavaMethod("bytecodeSizeCallee");
        StructuredGraph inlineGraph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(callee).recordInlinedMethods(false).build();
        graph.recordInlinedGraph(inlineGraph);
        graph.recordInlinedGraph(inlineGraph);
        Assert.assertEquals(graph.method().getCodeSize() + 2 * inlineGraph.method().getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testRecordRootlessInlinedGraph() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeRoot", false);
        StructuredGraph inlineGraph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).build();
        ResolvedJavaMethod callee = getResolvedJavaMethod("bytecodeSizeCallee");
        inlineGraph.recordInlinedMethod(callee);
        graph.recordInlinedGraph(inlineGraph);
        Assert.assertEquals(List.of(callee), graph.getInlinedMethods());
        Assert.assertEquals(graph.method().getCodeSize() + callee.getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testCopyInlinedMethods() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeCaller", true);
        StructuredGraph copy = (StructuredGraph) graph.copy(getDebugContext());
        Assert.assertEquals(graph.getInlinedMethods(), copy.getInlinedMethods());
        Assert.assertEquals(graph.getBytecodeSize(), copy.getBytecodeSize());
        copy.recordInlinedMethod(graph.method());
        Assert.assertEquals(2, graph.getInlinedMethods().size());
        Assert.assertEquals(3, copy.getInlinedMethods().size());
    }

    @Test
    public void testEncodedInlinedMethods() {
        for (boolean recording : new boolean[]{false, true}) {
            ResolvedJavaMethod method = getResolvedJavaMethod("bytecodeSizeRoot");
            StructuredGraph graph = parse(builder(method, AllowAssumptions.YES).recordInlinedMethods(recording), getEagerGraphBuilderSuite());
            ResolvedJavaMethod callee = getResolvedJavaMethod("bytecodeSizeCallee");
            graph.recordInlinedMethod(callee);
            graph.recordInlinedMethod(callee);
            EncodedGraph encoded = GraphEncoder.encodeSingleGraph(graph, getTarget().arch);
            Assert.assertEquals(recording, encoded.isRecordingInlinedMethods());
            StructuredGraph decoded = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(method).recordInlinedMethods(recording).build();
            new GraphDecoder(getTarget().arch, decoded).decode(encoded);
            Assert.assertEquals(graph.getInlinedMethods(), decoded.getInlinedMethods());
            Assert.assertEquals(graph.getBytecodeSize(), decoded.getBytecodeSize());
        }
    }

    @Test
    public void testCopyWithDifferentRoot() {
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(getResolvedJavaMethod("bytecodeSizeRoot")).build();
        ResolvedJavaMethod callee = getResolvedJavaMethod("bytecodeSizeCallee");
        graph.recordInlinedMethod(callee);
        graph.recordInlinedMethod(callee);
        StructuredGraph copy = graph.copy(callee, graph.getOptions(), getDebugContext(), false);
        Assert.assertEquals(callee, copy.method());
        Assert.assertEquals(List.of(callee, callee), copy.getInlinedMethods());
        Assert.assertEquals(3 * callee.getCodeSize(), copy.getBytecodeSize());
    }

    @Test
    public void testGraphKitMethodRecording() {
        ResolvedJavaMethod method = getResolvedJavaMethod("bytecodeSizeRoot");
        GraphKit kit = new GraphKit(getDebugContext(), method, getProviders(), getDefaultGraphBuilderPlugins(), CompilationIdentifier.INVALID_COMPILATION_ID, null, false, true) {
        };
        Assert.assertEquals(method, kit.getGraph().method());
        Assert.assertTrue(kit.getGraph().getInlinedMethods().isEmpty());
        Assert.assertEquals(method.getCodeSize(), kit.getGraph().getBytecodeSize());

        GraphKit namedKit = new GraphKit(getDebugContext(), method, getProviders(), getDefaultGraphBuilderPlugins(), CompilationIdentifier.INVALID_COMPILATION_ID, "synthetic", false, true) {
        };
        Assert.assertNull(namedKit.getGraph().method());
        Assert.assertEquals(List.of(method), namedKit.getGraph().getInlinedMethods());
        Assert.assertEquals(method.getCodeSize(), namedKit.getGraph().getBytecodeSize());
    }

    @Test
    public void testCompilationResultRootDependency() throws Throwable {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeRoot", false);
        Assert.assertTrue(graph.getInlinedMethods().isEmpty());
        CompilationResult result = compile(graph.method(), graph);
        Assert.assertEquals(graph.method(), result.getRootMethod());
        Assert.assertArrayEquals(new ResolvedJavaMethod[]{graph.method()}, result.getMethodDependencies());
        Assert.assertEquals(bytecodeSizeRoot(3), addMethod(getDebugContext(), graph.method(), result).executeVarargs(3));
    }

    @Test
    public void testCompilationResultInlineDependencies() throws Throwable {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeCaller", true);
        CompilationResult result = compile(graph.method(), graph);
        Assert.assertEquals(graph.method(), result.getRootMethod());
        Assert.assertEquals(2, result.getMethodDependencies().length);
        Assert.assertEquals(CollectionsUtil.setOf(graph.method(), getResolvedJavaMethod("bytecodeSizeCallee")), CollectionsUtil.setOf(result.getMethodDependencies()));
        Assert.assertEquals(bytecodeSizeCaller(3), addMethod(getDebugContext(), graph.method(), result).executeVarargs(3));
    }

    @Test
    public void testCompilationResultMethodDependencies() {
        CompilationResult result = new CompilationResult("method-dependencies");
        Assert.assertNull(result.getRootMethod());
        Assert.assertNull(result.getMethodDependencies());

        ResolvedJavaMethod root = getResolvedJavaMethod("bytecodeSizeRoot");
        ResolvedJavaMethod callee = getResolvedJavaMethod("bytecodeSizeCallee");
        result.setMethodDependencies(root, List.of(callee, root, callee));
        Assert.assertEquals(root, result.getRootMethod());
        Assert.assertEquals(2, result.getMethodDependencies().length);
        Assert.assertEquals(CollectionsUtil.setOf(root, callee), CollectionsUtil.setOf(result.getMethodDependencies()));

        ResolvedJavaMethod[] dependencies = result.getMethodDependencies();
        result.resetForEmittingCode();
        Assert.assertNull(result.getRootMethod());
        Assert.assertNull(result.getMethodDependencies());
        Assert.assertEquals(CollectionsUtil.setOf(root, callee), CollectionsUtil.setOf(dependencies));

        result.setMethodDependencies(callee, List.of());
        Assert.assertEquals(callee, result.getRootMethod());
        Assert.assertArrayEquals(new ResolvedJavaMethod[]{callee}, result.getMethodDependencies());
    }
}
