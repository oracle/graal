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
package jdk.graal.compiler.phases.common.priorityinline.test;

import java.util.ListIterator;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.java.GraphBuilderPhase;
import jdk.graal.compiler.nodes.Invoke;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InlineInvokePlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.NodePlugin;
import jdk.graal.compiler.nodes.java.MethodCallTargetNode;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.PhaseSuite;
import jdk.graal.compiler.phases.tiers.HighTierContext;
import jdk.vm.ci.meta.JavaTypeProfile;
import jdk.vm.ci.meta.JavaTypeProfile.ProfiledType;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.TriState;

/**
 * Regression for a profiled target retained when receiver specialization happens after the inliner
 * has reached its expansion limit.
 * <p>
 * The injected profiles let the inliner explore both {@link Base#value()} and
 * {@link Profiled#value()}. Inlining {@link #receiver()} later exposes a constant {@link Actual}
 * receiver. The profiled override must then be discarded even when the expansion limit has been
 * reached. Otherwise, exploration parses {@code Profiled.value()} with an incompatible constant
 * receiver and attempts to read its field.
 * <p>
 * HotSpot's constant reflection declines such an incompatible field read, allowing compilation to
 * succeed despite the stale target. The field-read observer asserts receiver compatibility before
 * constant reflection runs and then lets normal parsing continue. This makes the inliner regression
 * observable on HotSpot. The compiled snippet also checks ordinary Java dispatch by returning 12.
 * <p>
 * The parser-inlining annotations preserve the calls for the priority inliner. Profiles are attached
 * as the parser creates calls, including calls in methods parsed during inlining.
 */
public class PriorityInliningReceiverCompilationTest extends PriorityInliningTest {
    public static class Base {
        @BytecodeParserNeverInline
        public int value() {
            return 1;
        }
    }

    public static final class Profiled extends Base {
        final int value;

        Profiled(int value) {
            this.value = value;
        }

        @Override
        @BytecodeParserNeverInline
        public int value() {
            return value;
        }
    }

    // Inheriting Base.value keeps its expansion count relevant after receiver specialization.
    public static final class Actual extends Base {
    }

    static final Base RECEIVER = new Actual();

    @BytecodeParserNeverInline
    public static int repeated(Base receiver) {
        // Distinct call sites let normal exploration reach the expansion limit.
        return receiver.value() + receiver.value() + receiver.value() + receiver.value() + receiver.value() + receiver.value() + receiver.value() + receiver.value() + receiver.value() +
                        receiver.value() + receiver.value() + receiver.value();
    }

    /** Exposes the constant receiver when the priority inliner expands this call. */
    @BytecodeParserNeverInline
    public static Base receiver() {
        return RECEIVER;
    }

    public static int snippet() {
        return repeated(receiver());
    }

    @Override
    protected PhaseSuite<HighTierContext> getDefaultGraphBuilderSuite() {
        PhaseSuite<HighTierContext> suite = super.getDefaultGraphBuilderSuite();
        ListIterator<BasePhase<? super HighTierContext>> position = suite.findPhase(GraphBuilderPhase.class);
        GraphBuilderPhase builder = (GraphBuilderPhase) position.previous();
        GraphBuilderConfiguration config = builder.getGraphBuilderConfig().copy();
        config.getPlugins().prependNodePlugin(new NodePlugin() {
            @Override
            public boolean handleLoadField(GraphBuilderContext b, ValueNode object, ResolvedJavaField field) {
                if (field.getDeclaringClass().equals(getResolvedJavaType(Profiled.class)) && object.isJavaConstant() && object.asJavaConstant().isNonNull()) {
                    Assert.assertTrue("Incompatible receiver while parsing the profiled field read",
                                    field.getDeclaringClass().isInstance(object.asJavaConstant()));
                }
                return false;
            }
        });
        JavaTypeProfile profile = new JavaTypeProfile(TriState.FALSE, 0.0,
                        new ProfiledType[]{
                                        new ProfiledType(getResolvedJavaType(Actual.class), 0.99),
                                        new ProfiledType(getResolvedJavaType(Profiled.class), 0.01)});
        config.getPlugins().appendInlineInvokePlugin(new InlineInvokePlugin() {
            @Override
            public void notifyNotInlined(GraphBuilderContext b, ResolvedJavaMethod method, Invoke invoke) {
                if (method.equals(getResolvedJavaMethod(Base.class, "value"))) {
                    ((MethodCallTargetNode) invoke.callTarget()).setJavaTypeProfile(profile);
                }
            }
        });
        position.set(builder.copyWithConfig(config));
        return suite;
    }

    @Test
    public void testSpecializedReceiver() {
        // Load the overriding implementation before referring to it in the injected profiles.
        Assert.assertEquals(2, new Profiled(2).value());
        StructuredGraph graph = getGraph("snippet", getInitialOptions());
        Assert.assertEquals(12, executeVarargsSafe(getCode(getResolvedJavaMethod("snippet"), graph)));
    }
}
