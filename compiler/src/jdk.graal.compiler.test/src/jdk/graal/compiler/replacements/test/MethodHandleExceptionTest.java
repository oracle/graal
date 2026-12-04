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
package jdk.graal.compiler.replacements.test;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration.BytecodeExceptionMode;
import jdk.graal.compiler.replacements.InlineDuringParsingPlugin;
import jdk.graal.compiler.replacements.nodes.MethodHandleNode;
import jdk.graal.compiler.replacements.nodes.MethodHandleWithExceptionNode;

import jdk.vm.ci.code.InstalledCode;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.TriState;

/**
 * Tests exception handling when a method-handle target becomes known after parsing.
 */
public class MethodHandleExceptionTest extends GraalCompilerTest {
    private static final MethodHandle HANDLE;
    static {
        try {
            HANDLE = MethodHandles.lookup().findStatic(MethodHandleExceptionTest.class, "target", MethodType.methodType(int.class, int.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private BytecodeExceptionMode exceptionMode = BytecodeExceptionMode.CheckAll;

    public static int target(int value) {
        if (value < 0) {
            throw new IllegalArgumentException();
        }
        return value;
    }

    // Let normal inlining expose the handle after parsing has created the unresolved macro.
    @BytecodeParserNeverInline(invokeWithException = true)
    public static MethodHandle getHandle() {
        return HANDLE;
    }

    public static int invoke(int value) throws Throwable {
        try {
            return (int) getHandle().invokeExact(value);
        } catch (IllegalArgumentException e) {
            return -1;
        }
    }

    @Override
    protected GraphBuilderConfiguration editGraphBuilderConfiguration(GraphBuilderConfiguration conf) {
        conf.getPlugins().appendInlineInvokePlugin(new InlineDuringParsingPlugin());
        return super.editGraphBuilderConfiguration(conf).withBytecodeExceptionMode(exceptionMode);
    }

    @Override
    protected void checkHighTierGraph(StructuredGraph graph) {
        Assert.assertEquals("Inlining getHandle must resolve the delayed method-handle call", 0,
                        graph.getNodes().filter(MethodHandleWithExceptionNode.class).count());
        Assert.assertEquals(0, graph.getNodes().filter(MethodHandleNode.class).count());
    }

    @Test
    public void testDelayedResolutionPreservesExceptionEdge() throws Throwable {
        checkDelayedResolution();
    }

    @Test
    public void testProfiledExceptionPreservesExceptionEdge() throws Throwable {
        exceptionMode = BytecodeExceptionMode.Profile;
        checkDelayedResolution();
    }

    private void checkDelayedResolution() throws Throwable {
        ResolvedJavaMethod method = getResolvedJavaMethod("invoke");
        method.reprofile();
        // Populate real exception feedback in the snippet and its method-handle adapters.
        for (int i = 0; i < 10_000; i++) {
            Assert.assertEquals(7, invoke(7));
            Assert.assertEquals(-1, invoke(-1));
        }

        StructuredGraph graph = parseForCompile(method);
        Assert.assertEquals(0, graph.getNodes().filter(MethodHandleNode.class).count());
        Assert.assertEquals(1, graph.getNodes().filter(MethodHandleWithExceptionNode.class).count());
        MethodHandleWithExceptionNode macro = graph.getNodes().filter(MethodHandleWithExceptionNode.class).first();
        if (exceptionMode == BytecodeExceptionMode.Profile) {
            Assert.assertEquals(TriState.TRUE, macro.getContextMethod().getProfilingInfo().getExceptionSeen(macro.bci()));
        }

        // The ordinary compilation pipeline inlines getHandle, exposing the constant target.
        InstalledCode code = getCode(method, graph, true);
        Assert.assertEquals(7, code.executeVarargs(7));
        for (int i = 0; i < 2; i++) {
            Assert.assertEquals(-1, code.executeVarargs(-1));
            Assert.assertTrue("Repeated method-handle exceptions must stay in compiled code", code.isValid());
        }
    }

    @Test
    public void testOmittedExceptionEdge() {
        exceptionMode = BytecodeExceptionMode.OmitAll;
        StructuredGraph graph = parseEager("invoke", AllowAssumptions.YES);
        Assert.assertEquals(1, graph.getNodes().filter(MethodHandleNode.class).count());
        Assert.assertEquals(0, graph.getNodes().filter(MethodHandleWithExceptionNode.class).count());
    }
}
