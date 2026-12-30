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
package jdk.graal.compiler.core.test;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.common.spi.ConstantFieldProvider;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.memory.FloatingReadNode;
import jdk.graal.compiler.nodes.spi.CanonicalizerTool;
import jdk.graal.compiler.phases.common.CanonicalizerPhase;
import jdk.graal.compiler.phases.common.FloatingReadPhase;
import jdk.graal.compiler.phases.common.HighTierLoweringPhase;
import jdk.graal.compiler.phases.util.Providers;
import jdk.vm.ci.meta.ResolvedJavaField;

/**
 * Tests that {@code FloatingReadNode.tryRewireMemoryInputForTrustedFinalLoad} rewires the memory
 * input of a trusted-final load to the {@code StartNode} of an ordinary graph, but not of a
 * substitution (snippet template) graph: snippet instantiation substitutes the {@code StartNode}
 * with a predecessor that is not a memory kill, so a load rewired to it would break instantiation.
 */
public class FloatingReadTrustedFinalTest extends GraalCompilerTest {

    public static class Holder {
        public int a;
    }

    /**
     * Reads {@code c.a} after a write to the same field of another object. The read's memory input
     * is that write, not the start of the graph, until it is rewired.
     */
    public static int readAfterWrite(Holder c, Holder d) {
        d.a = 1;
        return c.a;
    }

    /**
     * A constant field provider that reports every field as a trusted final and otherwise
     * delegates.
     */
    private static final class TrustEverythingProvider implements ConstantFieldProvider {
        private final ConstantFieldProvider delegate;

        TrustEverythingProvider(ConstantFieldProvider delegate) {
            this.delegate = delegate;
        }

        @Override
        public <T> T readConstantField(ResolvedJavaField field, ConstantFieldTool<T> tool) {
            return delegate.readConstantField(field, tool);
        }

        @Override
        public boolean maybeFinal(ResolvedJavaField field) {
            return delegate.maybeFinal(field);
        }

        @Override
        public boolean isTrustedFinal(CanonicalizerTool tool, ResolvedJavaField field) {
            return true;
        }
    }

    /**
     * Lowers and floats the reads of {@code readAfterWrite}, then canonicalizes it with a provider
     * that trusts every field.
     *
     * @param substitution whether the graph is built as a substitution graph
     * @return the only floating read of {@code Holder.a} that is not rewired by lowering itself
     */
    private FloatingReadNode floatAndCanonicalizeWithTrustedFields(boolean substitution) {
        StructuredGraph graph = parse(builder(getResolvedJavaMethod("readAfterWrite"), AllowAssumptions.NO).setIsSubstitution(substitution), getEagerGraphBuilderSuite());
        Assert.assertEquals(substitution, graph.isSubstitution());
        CanonicalizerPhase canonicalizer = createCanonicalizerPhase();
        new HighTierLoweringPhase(canonicalizer).apply(graph, getProviders());
        new FloatingReadPhase(canonicalizer).apply(graph, getProviders());
        Assert.assertEquals(1, graph.getNodes().filter(FloatingReadNode.class).count());
        FloatingReadNode before = graph.getNodes().filter(FloatingReadNode.class).first();
        Assert.assertNotSame("the read must start out with the write as its memory input", graph.start(), before.getLastLocationAccess());

        Providers trusting = getProviders().copyWith(new TrustEverythingProvider(getProviders().getConstantFieldProvider()));
        canonicalizer.apply(graph, trusting);
        Assert.assertEquals(1, graph.getNodes().filter(FloatingReadNode.class).count());
        return graph.getNodes().filter(FloatingReadNode.class).first();
    }

    @Test
    public void trustedFinalLoadIsRewiredToStartInOrdinaryGraph() {
        FloatingReadNode read = floatAndCanonicalizeWithTrustedFields(false);
        Assert.assertSame(read.graph().start(), read.getLastLocationAccess());
    }

    @Test
    public void trustedFinalLoadIsNotRewiredInSubstitutionGraph() {
        FloatingReadNode read = floatAndCanonicalizeWithTrustedFields(true);
        Assert.assertNotSame(read.graph().start(), read.getLastLocationAccess());
    }
}
