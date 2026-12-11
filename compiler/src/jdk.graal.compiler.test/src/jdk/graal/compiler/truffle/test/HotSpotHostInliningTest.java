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

import static jdk.graal.compiler.truffle.hotspot.HotSpotTruffleCompilerImpl.Options.OutlineTruffleInterpreterBytecodeHandler;

import java.util.List;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import com.oracle.truffle.api.CompilerDirectives.EarlyInline;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.HostCompilerDirectives.BytecodeInterpreterHandler;
import com.oracle.truffle.api.HostCompilerDirectives.BytecodeInterpreterHandlerConfig;
import com.oracle.truffle.api.HostCompilerDirectives.BytecodeInterpreterHandlerConfig.Argument;
import com.oracle.truffle.api.HostCompilerDirectives.BytecodeInterpreterSwitch;
import com.oracle.truffle.api.HostCompilerDirectives.InliningCutoff;
import com.oracle.truffle.api.Truffle;

import jdk.graal.compiler.core.phases.HighTier;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.hotspot.HotSpotBackend;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InlineInvokePlugin.InlineInfo;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.tiers.HighTierContext;
import jdk.graal.compiler.truffle.host.HostInliningPhase;
import jdk.graal.compiler.truffle.hotspot.HotSpotHostInliningPhase;
import jdk.graal.compiler.truffle.hotspot.TruffleCommunityCompilerConfiguration;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * Verifies that HotSpot inlines only eligible bytecode handlers when outlining is disabled and
 * does not force-inline methods annotated for guest compilation.
 */
public class HotSpotHostInliningTest extends TruffleCompilerImplTest {

    @Test
    public void testHandlerInlining() throws Throwable {
        Assume.assumeTrue("HotSpot-only test", getBackend() instanceof HotSpotBackend);
        Truffle.getRuntime();

        runTest("smallHandlerSwitch", false, null);
        runTest("smallHandlerSwitch", true, "smallHandler");
        runTest("cutoffHandlerSwitch", false, "cutoffHandler");
        runTest("handlerWithCallSwitch", false, "handlerWithCall");
        runTest("earlyInlineHelperSwitch", false, "earlyInlineHelper");
    }

    private void runTest(String methodName, boolean outlineHandlers, String expectedInvoke) throws Throwable {
        ResolvedJavaMethod method = getResolvedJavaMethod(methodName);
        OptionValues options = new OptionValues(HostInliningTest.createHostInliningOptions(HostInliningTest.NODE_COST_LIMIT, -1),
                        HostInliningPhase.Options.TruffleHostInliningMaxSubtreeInvokes, 2, OutlineTruffleInterpreterBytecodeHandler, outlineHandlers);
        StructuredGraph graph = parseForCompile(method, options);

        getMethod(methodName).invoke(null, 41);

        try (DebugContext.Scope _ = graph.getDebug().scope("Testing", method, graph)) {
            HighTierContext context = getEagerHighTierContext();
            getInstalledHostInliningPhase(options).apply(graph, context);
            HostInliningTest.assertInvokesFound(graph, expectedInvoke != null ? List.of(expectedInvoke) : null, expectedInvoke != null ? List.of(1) : null);
        }
    }

    private HostInliningPhase getInstalledHostInliningPhase(OptionValues options) {
        HighTier highTier = new TruffleCommunityCompilerConfiguration().createHighTier(options);
        var position = highTier.findPhase(HostInliningPhase.class, true);
        Assert.assertNotNull("Expected HostInliningPhase in production high tier", position);
        BasePhase<? super HighTierContext> phase = position.previous();
        Assert.assertTrue("Expected HotSpotHostInliningPhase in production high tier", phase instanceof HotSpotHostInliningPhase);
        return (HostInliningPhase) phase;
    }

    @Override
    protected InlineInfo bytecodeParserShouldInlineInvoke(GraphBuilderContext b, ResolvedJavaMethod method, ValueNode[] args) {
        return InlineInfo.DO_NOT_INLINE_NO_EXCEPTION;
    }

    @BytecodeInterpreterSwitch
    @BytecodeInterpreterHandlerConfig(maximumOperationCode = 0, arguments = {@Argument(returnValue = true)})
    static int smallHandlerSwitch(int value) {
        return smallHandler(value);
    }

    @BytecodeInterpreterSwitch
    @BytecodeInterpreterHandlerConfig(maximumOperationCode = 0, arguments = {@Argument(returnValue = true)})
    static int cutoffHandlerSwitch(int value) {
        return cutoffHandler(value);
    }

    @BytecodeInterpreterSwitch
    @BytecodeInterpreterHandlerConfig(maximumOperationCode = 0, arguments = {@Argument(returnValue = true)})
    static int handlerWithCallSwitch(int value) {
        return handlerWithCall(value);
    }

    @BytecodeInterpreterSwitch
    static int earlyInlineHelperSwitch(int value) {
        return earlyInlineHelper(value);
    }

    @BytecodeInterpreterHandler(0)
    static int smallHandler(int value) {
        return value + 1;
    }

    @BytecodeInterpreterHandler(0)
    @InliningCutoff
    static int cutoffHandler(int value) {
        return value + 1;
    }

    @BytecodeInterpreterHandler(0)
    static int handlerWithCall(int value) {
        return boundary(value);
    }

    @EarlyInline
    @InliningCutoff
    static int earlyInlineHelper(int value) {
        return value + 1;
    }

    @TruffleBoundary
    static int boundary(int value) {
        return value + 1;
    }
}
