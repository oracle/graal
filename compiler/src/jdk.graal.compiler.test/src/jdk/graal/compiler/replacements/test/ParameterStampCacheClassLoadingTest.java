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

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.common.type.ObjectStamp;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.nodes.EncodedGraph;
import jdk.graal.compiler.nodes.GraphEncoder;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InlineInvokePlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.InlineInvokePlugin.InlineInfo;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins;
import jdk.graal.compiler.nodes.graphbuilderconf.NodePlugin;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.replacements.PEGraphDecoder;
import jdk.graal.compiler.replacements.PEGraphDecoder.Options;
import jdk.vm.ci.code.BailoutException;
import jdk.vm.ci.code.InstalledCode;
import jdk.vm.ci.meta.Assumptions;
import jdk.vm.ci.meta.ResolvedJavaMethod;

public class ParameterStampCacheClassLoadingTest extends GraalCompilerTest {

    public static final class Fixtures {
        public static class LeafCandidate {
        }

        public static final class LateSubclass extends LeafCandidate {
        }

        public abstract static class EmptyBase {
        }

        public static final class FirstConcrete extends EmptyBase {
        }

        @BytecodeParserNeverInline
        public static int leafCallee(LeafCandidate value) {
            return value == null ? 13 : 29;
        }

        public static int leafCaller(LeafCandidate first, LeafCandidate second) {
            return leafCallee(first) + leafCallee(second);
        }

        @BytecodeParserNeverInline
        public static int abstractCallee(EmptyBase value) {
            return value == null ? 13 : 29;
        }

        public static int abstractCaller(EmptyBase first, EmptyBase second) {
            return abstractCallee(first) + abstractCallee(second);
        }
    }

    @Test
    public void invalidatedLeafDependencyRejectsInstallation() {
        StructuredGraph graph = decodeAcrossClassLoad(new FixtureLoader(), "leafCaller", "leafCallee", "LateSubclass", true);
        Assert.assertFalse(graph.getAssumptions().isEmpty());
        ResolvedJavaMethod method = graph.method();
        CompilationResult result = compile(method, graph);
        BailoutException failure = Assert.assertThrows(BailoutException.class, () -> getBackend().createDefaultInstalledCode(graph.getDebug(), method, result));
        Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("Code installation failed: dependencies failed"));
    }

    @Test
    public void newConcreteSubtypeAllowsInstallation() throws Exception {
        FixtureLoader loader = new FixtureLoader();
        StructuredGraph graph = decodeAcrossClassLoad(loader, "abstractCaller", "abstractCallee", "FirstConcrete", false);
        Assert.assertTrue(graph.getAssumptions().isEmpty());
        ResolvedJavaMethod method = graph.method();
        CompilationResult result = compile(method, graph);
        InstalledCode code = getBackend().createDefaultInstalledCode(graph.getDebug(), method, result);
        Assert.assertTrue(code.isValid());
        Object receiver = loader.loadFixture("$FirstConcrete").getDeclaredConstructor().newInstance();
        Assert.assertEquals(42, code.executeVarargs(receiver, null));
    }

    private static final class FixtureLoader extends ClassLoader {
        private static final String FIXTURES = ParameterStampCacheClassLoadingTest.class.getName() + "$Fixtures";

        FixtureLoader() {
            super(ParameterStampCacheClassLoadingTest.class.getClassLoader());
        }

        Class<?> loadFixture(String suffix) {
            try {
                return loadClass(FIXTURES + suffix);
            } catch (ClassNotFoundException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            // Each invocation needs its own copy of the methods and their parameter types.
            if (!name.equals(FIXTURES) && !name.startsWith(FIXTURES + "$")) {
                return super.loadClass(name, resolve);
            }
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                String resource = name.replace('.', '/') + ".class";
                try (InputStream stream = getParent().getResourceAsStream(resource)) {
                    if (stream == null) {
                        throw new ClassNotFoundException(name);
                    }
                    byte[] bytes = stream.readAllBytes();
                    loaded = defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }

    private static ObjectStamp freshStamp(ResolvedJavaMethod callee) {
        return (ObjectStamp) StampFactory.createParameterStamps(new Assumptions(), callee)[0];
    }

    private StructuredGraph decodeAcrossClassLoad(FixtureLoader loader, String callerName, String calleeName, String lateClass, boolean initiallyExact) {
        Class<?> fixtures = loader.loadFixture("");
        ResolvedJavaMethod caller = getResolvedJavaMethod(fixtures, callerName);
        ResolvedJavaMethod callee = getResolvedJavaMethod(fixtures, calleeName);
        EncodedGraph encodedCaller = encode(caller);
        EncodedGraph encodedCallee = encode(callee);
        OptionValues options = new OptionValues(getInitialOptions(), Options.BenchmarkPEReuseParameterStamps, true);
        StructuredGraph graph = builder(caller, AllowAssumptions.YES, options).build();
        InlineInvokePlugin inlineCallee = new InlineInvokePlugin() {
            @Override
            public InlineInfo shouldInlineInvoke(GraphBuilderContext context, ResolvedJavaMethod target, ValueNode[] arguments) {
                return target.equals(callee) ? InlineInfo.createStandardInlineInfo(callee) : null;
            }
        };
        ObjectStamp beforeLoad = freshStamp(callee);
        Assert.assertEquals(initiallyExact, beforeLoad.isExactType());
        ObjectStamp[] inlinedStamps = new ObjectStamp[2];
        PEGraphDecoder decoder = new PEGraphDecoder(getTarget().arch, graph, getProviders(), null, new InvocationPlugins(), new InlineInvokePlugin[]{inlineCallee},
                        null, new NodePlugin[0], null, new ConcurrentHashMap<>(), new ConcurrentHashMap<>(), false, false) {
            private int inlineCount;

            @Override
            protected EncodedGraph lookupEncodedGraph(ResolvedJavaMethod method) {
                if (method.equals(caller)) {
                    return encodedCaller;
                }
                Assert.assertEquals(callee, method);
                return encodedCallee;
            }

            @Override
            protected LoopScope doInline(PEMethodScope methodScope, LoopScope loopScope, InvokeData invokeData, InlineInfo inlineInfo, ValueNode[] arguments) {
                LoopScope inlined = super.doInline(methodScope, loopScope, invokeData, inlineInfo, arguments);
                Assert.assertNotNull(inlined);
                inlinedStamps[inlineCount++] = (ObjectStamp) arguments[0].stamp(NodeView.DEFAULT);
                if (inlineCount == 1) {
                    loader.loadFixture("$" + lateClass);
                }
                return inlined;
            }
        };

        decoder.decode(caller);

        ObjectStamp afterLoad = freshStamp(callee);
        Assert.assertEquals(!initiallyExact, afterLoad.isExactType());
        Assert.assertEquals(beforeLoad, inlinedStamps[0]);
        Assert.assertEquals(beforeLoad, inlinedStamps[1]);
        Assert.assertFalse(graph.getInvokes().iterator().hasNext());
        return graph;
    }

    private EncodedGraph encode(ResolvedJavaMethod method) {
        StructuredGraph graph = parseEager(method, AllowAssumptions.NO);
        return GraphEncoder.encodeSingleGraph(graph, getTarget().arch);
    }
}
