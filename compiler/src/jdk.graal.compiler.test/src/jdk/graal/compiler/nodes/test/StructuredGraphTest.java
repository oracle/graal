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

import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.debug.DebugContext.Builder;
import jdk.graal.compiler.java.BytecodeParserOptions;
import jdk.graal.compiler.nodes.Invoke;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InlineInvokePlugin.InlineInfo;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.common.inlining.InliningUtil;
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
        Assert.assertTrue(graph.getMethods().isEmpty());
        Assert.assertEquals(0, graph.getBytecodeSize());
        graph.recordMethod(rootMethod);
        ResolvedJavaMethod otherMethod = getResolvedJavaMethod(GraalCompilerTest.class, "createSuites");
        int expectedBytecodeSize = rootMethod.getCodeSize();
        for (int i = 0; i < 10; i++) {
            graph.recordMethod(otherMethod);
            expectedBytecodeSize += otherMethod.getCodeSize();
        }
        Assert.assertEquals(expectedBytecodeSize, graph.getBytecodeSize());

        // Test graph with only root method, no inlined methods
        graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).method(rootMethod).build();
        graph.recordMethod(rootMethod);
        expectedBytecodeSize = rootMethod.getCodeSize();
        Assert.assertEquals(expectedBytecodeSize, graph.getBytecodeSize());

        // Test graph with no root method, only inlined methods
        graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).build();
        expectedBytecodeSize = 0;
        for (int i = 0; i < 10; i++) {
            graph.recordMethod(otherMethod);
            expectedBytecodeSize += otherMethod.getCodeSize();
        }
        Assert.assertEquals(expectedBytecodeSize, graph.getBytecodeSize());

        // Test graph with no root method, no inlined methods
        graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).build();
        expectedBytecodeSize = 0;
        Assert.assertEquals(expectedBytecodeSize, graph.getBytecodeSize());

        // Without method recording, only the root method is known.
        graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).method(rootMethod).recordInlinedMethods(false).build();
        graph.recordMethod(otherMethod);
        Assert.assertEquals(rootMethod.getCodeSize(), graph.getBytecodeSize());
        Assert.assertTrue(graph.getMethods().isEmpty());

        graph = new StructuredGraph.Builder(options, debug, AllowAssumptions.YES).recordInlinedMethods(false).build();
        Assert.assertEquals(0, graph.getBytecodeSize());
    }

    public static int bytecodeSizeRoot(int value) {
        return value * 31 + 7;
    }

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
        Assert.assertEquals(graph.method(), graph.getMethods().getFirst());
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
        Assert.assertEquals(graph.method().getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testGetBytecodeSizeAfterParserInlining() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeCaller", true);
        Assert.assertTrue(invokes(graph).isEmpty());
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
        Assert.assertEquals(graph.method().getCodeSize() + 2 * inlineGraph.method().getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testGetBytecodeSizeAfterRecursiveParserInlining() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeRecursive", true);
        Assert.assertEquals(1, invokes(graph).size());
        Assert.assertEquals(2 * graph.method().getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testGetBytecodeSizeAfterRecursiveGraphInlining() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeRecursive", false);
        StructuredGraph inlineGraph = parseBytecodeSizeSnippet("bytecodeSizeRecursive", false);
        InliningUtil.inline(invokes(graph).getFirst(), inlineGraph, false, inlineGraph.method());
        Assert.assertEquals(1, invokes(graph).size());
        Assert.assertEquals(2 * graph.method().getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testGetBytecodeSizeAfterUpdatingRecordedMethods() {
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(getResolvedJavaMethod("bytecodeSizeRoot")).build();
        StructuredGraph inlineGraph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(getResolvedJavaMethod("bytecodeSizeCallee")).build();
        graph.recordMethod(graph.method());
        inlineGraph.recordMethod(inlineGraph.method());
        graph.updateMethods(inlineGraph);
        graph.updateMethods(inlineGraph);
        Assert.assertEquals(graph.method().getCodeSize() + 2 * inlineGraph.method().getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testGetBytecodeSizeAfterUpdatingRecordedRecursiveMethods() {
        ResolvedJavaMethod method = getResolvedJavaMethod("bytecodeSizeRecursive");
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(method).build();
        StructuredGraph inlineGraph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(method).build();
        graph.recordMethod(method);
        inlineGraph.recordMethod(method);
        graph.updateMethods(inlineGraph);
        graph.updateMethods(inlineGraph);
        Assert.assertEquals(3 * method.getCodeSize(), graph.getBytecodeSize());
    }

    @Test
    public void testGetBytecodeSizeAfterUpdatingUnrecordedMethods() {
        StructuredGraph graph = parseBytecodeSizeSnippet("bytecodeSizeRoot", false);
        StructuredGraph inlineGraph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.YES).method(getResolvedJavaMethod("bytecodeSizeCallee"))
                        .recordInlinedMethods(false).build();
        graph.updateMethods(inlineGraph);
        graph.updateMethods(inlineGraph);
        Assert.assertEquals(graph.method().getCodeSize() + 2 * inlineGraph.method().getCodeSize(), graph.getBytecodeSize());
    }
}
