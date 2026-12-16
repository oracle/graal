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
package jdk.graal.compiler.hotspot.test;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.core.common.CompressEncoding;
import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.common.type.ObjectStamp;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.common.type.StampPair;
import jdk.graal.compiler.hotspot.nodes.HotSpotCompressionNode;
import jdk.graal.compiler.hotspot.nodes.type.HotSpotNarrowOopStamp;
import jdk.graal.compiler.java.BytecodeParserOptions;
import jdk.graal.compiler.nodes.CallTargetNode.InvokeKind;
import jdk.graal.compiler.nodes.CompressionNode;
import jdk.graal.compiler.nodes.DeoptimizeNode;
import jdk.graal.compiler.nodes.Invoke;
import jdk.graal.compiler.nodes.ParameterNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.extended.NullCheckNode;
import jdk.graal.compiler.nodes.java.MethodCallTargetNode;
import jdk.graal.compiler.nodes.java.TypeSwitchNode;
import jdk.graal.compiler.nodes.memory.address.OffsetAddressNode;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.common.UseTrappingNullChecksPhase;
import jdk.graal.compiler.phases.common.inlining.InliningPhase;
import jdk.graal.compiler.phases.common.inlining.InliningUtil;
import jdk.graal.compiler.phases.common.inlining.policy.GreedyInliningPolicy;
import jdk.graal.compiler.phases.common.priorityinline.PriorityInliningPhase;
import jdk.graal.compiler.serviceprovider.SpeculationReasonGroup;

import jdk.vm.ci.code.InstalledCode;
import jdk.vm.ci.code.site.ImplicitExceptionDispatch;
import jdk.vm.ci.hotspot.HotSpotResolvedJavaMethod;
import jdk.vm.ci.meta.DeoptimizationAction;
import jdk.vm.ci.meta.DeoptimizationReason;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaTypeProfile;
import jdk.vm.ci.meta.JavaTypeProfile.ProfiledType;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.SpeculationLog;
import jdk.vm.ci.meta.SpeculationLog.Speculation;
import jdk.vm.ci.meta.SpeculationLog.SpeculationReason;
import jdk.vm.ci.meta.TriState;

/**
 * Checks that speculative dispatch and null checks retain the feedback needed to stop deopt cycles.
 */
public class DeoptCycleTest extends HotSpotGraalCompilerTest {
    private static final SpeculationReasonGroup SPECULATIONS = new SpeculationReasonGroup("DeoptCycleTest", String.class);
    private static final SpeculationReason NULL_CHECK_SPECULATION = SPECULATIONS.createSpeculationReason("implicit null check");

    private Object nullableField;

    public interface Receiver {
        int value();
    }

    public static class Base implements Receiver {
        @Override
        public int value() {
            return 0;
        }
    }

    public static final class First extends Base {
        @Override
        public int value() {
            return opaqueValue(1);
        }
    }

    public static final class Second extends Base {
        @Override
        public int value() {
            return opaqueValue(2);
        }
    }

    public static final class Unseen implements Receiver {
        @Override
        public int value() {
            return 3;
        }
    }

    @Before
    public void loadReceivers() {
        // Prevent single-implementor assumptions from resolving the interface call during parsing.
        new First().value();
        new Second().value();
        new Unseen().value();
        ((HotSpotResolvedJavaMethod) getResolvedJavaMethod("opaqueValue")).setNotInlinableOrCompilable();
    }

    public static int opaqueValue(int value) {
        return value;
    }

    public static int dispatch(Receiver receiver) {
        return receiver.value();
    }

    public static int nullableReceiver(Receiver receiver) {
        try {
            return receiver.value();
        } catch (NullPointerException e) {
            return -1;
        }
    }

    @Test
    public void testIncompleteProfileRetainsInterfaceInvoke() throws Exception {
        StructuredGraph graph = dispatchGraph(0.25);
        inline(graph);
        assertInterfaceFallback(graph);
        InstalledCode code = getCode(graph.method(), graph, true);
        Assert.assertEquals(3, code.executeVarargs(new Unseen()));
        Assert.assertTrue("An unrecorded receiver must use the fallback without invalidating code", code.isValid());
    }

    @Test
    public void testFailedSpeculationFallsBackAfterRecompilation() throws Exception {
        getResolvedJavaMethod("dispatch").reprofile();
        Receiver firstReceiver = new First();
        Receiver secondReceiver = new Second();
        for (int i = 0; i < 10_000; i++) {
            Assert.assertEquals(1, dispatch(firstReceiver));
            Assert.assertEquals(2, dispatch(secondReceiver));
        }
        StructuredGraph graph = dispatchGraph(0.0);
        inline(graph);
        Invoke invoke = receiverInvoke(graph);
        Assert.assertEquals(InvokeKind.Virtual, invoke.getInvokeKind());
        Assert.assertEquals(getMetaAccess().lookupJavaType(Base.class), invoke.getTargetMethod().getDeclaringClass());
        Assert.assertEquals(1, graph.getNodes().filter(TypeSwitchNode.class).count());
        DeoptimizeNode deopt = graph.getNodes(DeoptimizeNode.TYPE).first();
        Assert.assertNotNull(deopt);
        Assert.assertNotEquals(SpeculationLog.NO_SPECULATION, deopt.getSpeculation());
        Assert.assertEquals(DeoptimizationReason.TypeCheckedInliningViolated, deopt.getReason());

        InstalledCode first = getCode(graph.method(), graph, true);
        Assert.assertEquals(1, first.executeVarargs(new First()));
        Assert.assertEquals(2, first.executeVarargs(new Second()));
        Assert.assertTrue(first.isValid());
        Assert.assertEquals(3, first.executeVarargs(new Unseen()));
        Assert.assertFalse("An unseen receiver must fail the initial speculation", first.isValid());

        // Model a saturated profile across recompilation: no slot is available for the new type.
        getSpeculationLog().collectFailedSpeculations();
        StructuredGraph recompiled = dispatchGraph(0.0);
        inline(recompiled);
        assertInterfaceFallback(recompiled);
        InstalledCode second = getCode(recompiled.method(), recompiled, true);
        for (Receiver receiver : new Receiver[]{new First(), new Second(), new Unseen()}) {
            Assert.assertEquals(receiver.value(), second.executeVarargs(receiver));
            Assert.assertTrue("Recompilation must retain a working fallback for " + receiver.getClass().getSimpleName(), second.isValid());
        }
    }

    private StructuredGraph dispatchGraph(double notRecordedProbability) {
        // Select the legacy inliner whose devirtualization is under test. Retain calls in the
        // receiver methods so its invoke budget rejects
        // inlining after exploration and attempts devirtualization instead.
        OptionValues options = new OptionValues(getInitialOptions(), PriorityInliningPhase.Options.UsePriorityInlining, false,
                        BytecodeParserOptions.InlineDuringParsing, false,
                        GraalOptions.LimitInlinedInvokes, 0.5, GraalOptions.TrivialInliningSize, 0);
        StructuredGraph graph = parseForCompile(getResolvedJavaMethod("dispatch"), options);
        MethodCallTargetNode target = (MethodCallTargetNode) receiverInvoke(graph).callTarget();
        Assert.assertTrue(target.invokeKind().isInterface());
        double probability = (1.0 - notRecordedProbability) / 2;
        target.setJavaTypeProfile(new JavaTypeProfile(TriState.FALSE, notRecordedProbability,
                        new ProfiledType[]{new ProfiledType(getMetaAccess().lookupJavaType(First.class), probability),
                                        new ProfiledType(getMetaAccess().lookupJavaType(Second.class), probability)}));
        return graph;
    }

    private void inline(StructuredGraph graph) {
        new InliningPhase(new GreedyInliningPolicy(null), createCanonicalizerPhase()).apply(graph, getDefaultHighTierContext());
    }

    private static void assertInterfaceFallback(StructuredGraph graph) {
        Assert.assertTrue(receiverInvoke(graph).getInvokeKind().isInterface());
        Assert.assertEquals(0, graph.getNodes().filter(TypeSwitchNode.class).count());
        Assert.assertEquals(0, graph.getNodes(DeoptimizeNode.TYPE).count());
    }

    @Test
    public void testNullReceiverFailsTypeSpeculation() throws Exception {
        ResolvedJavaMethod method = getResolvedJavaMethod("nullableReceiver");
        method.reprofile();
        Receiver receiver = new First();
        for (int i = 0; i < 10_000; i++) {
            Assert.assertEquals(1, nullableReceiver(receiver));
        }
        OptionValues options = new OptionValues(getInitialOptions(), PriorityInliningPhase.Options.UsePriorityInlining, false);
        StructuredGraph graph = parseForCompile(method, options);
        Invoke invoke = receiverInvoke(graph);
        JavaTypeProfile profile = ((MethodCallTargetNode) invoke.callTarget()).getTypeProfile();
        Assert.assertNotNull(profile);
        Assert.assertEquals(1, profile.getTypes().length);
        SpeculationReason reason = InliningUtil.createSpeculation(invoke, profile);
        inline(graph);

        InstalledCode first = getCode(method, graph, true);
        Assert.assertEquals(-1, first.executeVarargs((Object) null));
        Assert.assertFalse(first.isValid());
        SpeculationLog log = getSpeculationLog();
        log.collectFailedSpeculations();
        Assert.assertFalse("The type speculation must fail even when the receiver is null", log.maySpeculate(reason));

        InstalledCode second = getCode(method, parseForCompile(method, options), true);
        Assert.assertEquals(-1, second.executeVarargs((Object) null));
        Assert.assertTrue("Observed null receivers must stop invalidating code after recompilation", second.isValid());
        Assert.assertEquals(1, second.executeVarargs(receiver));
        Assert.assertTrue(second.isValid());
    }

    public Object sharedNullCheck() {
        Object value = nullableField;
        if (value == null) {
            GraalDirectives.deoptimize(DeoptimizationAction.InvalidateReprofile, DeoptimizationReason.NullCheckException, false);
        }
        return value;
    }

    public Object speculativeNullCheck() {
        Object value = nullableField;
        if (value == null) {
            GraalDirectives.deoptimize(DeoptimizationAction.InvalidateReprofile, DeoptimizationReason.NullCheckException, NULL_CHECK_SPECULATION);
        }
        return value;
    }

    @Test
    public void testImplicitNullCheckDispatch() {
        OptionValues options = getInitialOptions();
        Assume.assumeTrue(UseTrappingNullChecksPhase.Options.UseTrappingNullChecks.getValue(options));
        Assume.assumeTrue(createSuites(options).getLowTier().findPhase(UseTrappingNullChecksPhase.class) != null);

        ImplicitExceptionDispatch shared = implicitNullCheckDispatch("sharedNullCheck");
        Assert.assertEquals(shared.pcOffset, shared.dispatchOffset);

        ImplicitExceptionDispatch speculative = implicitNullCheckDispatch("speculativeNullCheck");
        Assert.assertNotEquals(speculative.pcOffset, speculative.dispatchOffset);
    }

    private ImplicitExceptionDispatch implicitNullCheckDispatch(String snippet) {
        var dispatches = compile(snippet).getInfopoints().stream().filter(ImplicitExceptionDispatch.class::isInstance).map(ImplicitExceptionDispatch.class::cast).toList();
        Assert.assertEquals(snippet, 1, dispatches.size());
        return dispatches.getFirst();
    }

    @Test
    public void testCompressedNullCheckPreservesSpeculation() {
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.NO).build();
        CompressEncoding encoding = new CompressEncoding(0, 3);
        ParameterNode compressed = graph.addWithoutUnique(new ParameterNode(0, StampPair.createSingle(HotSpotNarrowOopStamp.compressed((ObjectStamp) StampFactory.object(), encoding))));
        CompressionNode uncompressed = HotSpotCompressionNode.uncompress(graph, compressed, encoding);
        Speculation speculation = getSpeculationLog().speculate(SPECULATIONS.createSpeculationReason("compressed null check"));
        JavaConstant reasonAndAction = getMetaAccess().encodeDeoptActionAndReason(DeoptimizationAction.InvalidateReprofile, DeoptimizationReason.TypeCheckedInliningViolated, 0);
        JavaConstant encodedSpeculation = getMetaAccess().encodeSpeculation(speculation);

        NullCheckNode nullCheck = NullCheckNode.create(compressed, reasonAndAction, encodedSpeculation);

        // Verify that the uncompress-usage path was taken, rather than the direct constructor path.
        OffsetAddressNode address = nullCheck.inputs().filter(OffsetAddressNode.class).first();
        Assert.assertNotNull(address);
        Assert.assertSame(uncompressed, address.getBase());
        Assert.assertEquals(reasonAndAction, nullCheck.getDeoptReasonAndAction());
        Assert.assertEquals(encodedSpeculation, nullCheck.getDeoptSpeculation());
    }

    private static Invoke receiverInvoke(StructuredGraph graph) {
        for (Invoke invoke : graph.getInvokes()) {
            if (invoke.getTargetMethod().getName().equals("value")) {
                return invoke;
            }
        }
        throw new AssertionError("Missing receiver invoke");
    }
}
