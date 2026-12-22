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
package jdk.graal.compiler.phases.common.priorityinline.nodes.devirtualization;

import static jdk.vm.ci.meta.DeoptimizationAction.InvalidateReprofile;

import java.util.List;
import java.util.function.Consumer;

import org.graalvm.collections.EconomicSet;

import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.common.type.VoidStamp;
import jdk.graal.compiler.debug.DebugCloseable;
import jdk.graal.compiler.graph.Graph;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.nodeinfo.InputType;
import jdk.graal.compiler.nodes.AbstractBeginNode;
import jdk.graal.compiler.nodes.AbstractMergeNode;
import jdk.graal.compiler.nodes.ControlSinkNode;
import jdk.graal.compiler.nodes.DeadEndNode;
import jdk.graal.compiler.nodes.DeoptimizeNode;
import jdk.graal.compiler.nodes.EndNode;
import jdk.graal.compiler.nodes.FixedGuardNode;
import jdk.graal.compiler.nodes.FixedNode;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.FrameState;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.Invoke;
import jdk.graal.compiler.nodes.InvokeWithExceptionNode;
import jdk.graal.compiler.nodes.LogicNode;
import jdk.graal.compiler.nodes.MergeNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.PhiNode;
import jdk.graal.compiler.nodes.PiNode;
import jdk.graal.compiler.nodes.ProfileData;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.java.ExceptionObjectNode;
import jdk.graal.compiler.nodes.java.InstanceOfNode;
import jdk.graal.compiler.nodes.spi.CoreProviders;
import jdk.graal.compiler.nodes.util.GraphUtil;
import jdk.graal.compiler.phases.common.priorityinline.InliningProvider;
import jdk.vm.ci.meta.DeoptimizationAction;
import jdk.vm.ci.meta.DeoptimizationReason;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.SpeculationLog;

public class DevirtualizationUtil {
    /**
     * Creates a devirtualization cascade for a given virtual call.
     * <p>
     * A devirtualization cascade is a sequence of if-then-else checks, where each true branch
     * typically ends with a direct call, and each false branch does the subsequent check. The final
     * false branch is a deopt or a virtual call.
     * <p>
     * Here is an example of a virtual call:
     *
     * <pre>
     *       .          [..receiver..]
     *       |                |
     *    [invoke]-----[MethodCallTarget BaseType.method]
     *       |
     *       .
     * </pre>
     *
     * Here is an example of a devirtualization cascade that dispatches to three methods based on
     * the type of the receiver:
     *
     * <pre>
     *                .                    [..receiver..]
     *                |                      |       |
     *               [if]---[instanceof ImplType1]   |
     *               /  \                            |
     *              /    \                           |
     *             /      \                          |
     *            /        \                         |
     *           /          [if]---[instanceof ImplType2]
     *          /            | \
     *   [ direct invoke  ]  |  \
     *   [ImplType1.method]  |   \
     *          |            |    \
     *          |            |     \
     *          |            |      \
     *          |            |       \
     *          |            |        \
     *          |            |         \
     *          | [ direct invoke  ]  [ virtual invoke  ]
     *          | [ImplType2.invoke]  [ BaseType.method ]
     *          |            |          |
     *          \            |          |
     *           \           |          |
     *            \          |          /
     *             \         |         /
     *              \        |        /
     *               \       |       /
     *                \      |      /
     *                 \     |     /
     *                  \    |    /
     *                   \   |   /
     *                    [merge]
     *                       |
     *                       .
     * </pre>
     *
     * The above example shows a type-based check, but the check can generally be anything that
     * proves that the direct call is equivalent to the virtual call. Note that no inlining happens
     * in the cascade, that is up to the client of this utility to take care off.
     * <p>
     * </p>
     * Each of the checks tests the arguments of the invoke node (for example, using an address, the
     * receiver type-check, or the virtual-table lookup), to prove that in the case of a successful
     * check, the virtual call is equivalent to a direct call corresponding to that check. The check
     * and the creation of the direct-call block are abstracted in a {@link Devirtualization}
     * strategy object.
     *
     * @param invoke Invoke that represents a virtual call that must be devirtualized.
     * @param devirtualizations Non-empty list of devirtualization strategies that will get applied
     *            one after the other. The sum of the probabilities of the devirtualizations must be
     *            less than or equal to 1.0.
     * @param useDeoptAsFallback Whether fallback must be a deopt.
     * @param isFallbackPolymorphic If the fallback is not a deopt, should the fallback invoke be
     *            marked as a polymorphic invoke.
     * @param deoptSpeculation Speculation under which to emit the deopt, if deoptimization is
     *            enabled.
     * @param trackCanonicalizable Tracker for new nodes created during devirtualization.
     */
    @SuppressWarnings("try")
    public static void createDevirtualizationCascade(CoreProviders coreProviders, InliningProvider inliningProvider, Invoke invoke,
                    List<Devirtualization> devirtualizations, boolean useDeoptAsFallback, boolean isFallbackPolymorphic, SpeculationLog.Speculation deoptSpeculation,
                    Consumer<EconomicSet<Node>> trackCanonicalizable) {
        // TODO(GR-42091): Merge useDeoptAsFallback and isFallbackPolymorphic to an enum with Deopt,
        // Monomorphic and Polymorphic.
        assert !devirtualizations.isEmpty() : "Devirtualizations must not be empty";

        // Setup merge and Phi nodes for results and exceptions.
        StructuredGraph graph = invoke.asNode().graph();
        Graph.Mark newNodesMark = graph.getMark();
        FixedGuardNode receiverCheck = findInterfaceReceiverCheck(invoke, devirtualizations);
        ValueNode checkedReceiver = null;
        if (receiverCheck != null) {
            checkedReceiver = invoke.callTarget().arguments().get(0);
            // Exact dispatch cases must not depend on the membership check that moves to the miss.
            invoke.callTarget().arguments().set(0, ((InstanceOfNode) receiverCheck.getCondition()).getValue());
            receiverCheck.setNext(null);
            receiverCheck.replaceAtPredecessor(invoke.asFixedNode());
        }
        FixedNode continuation = invoke.next();
        MergeNode returnMerge = graph.add(new MergeNode());
        returnMerge.setStateAfter((FrameState) invoke.stateAfter().copyWithInputs());
        EndNode endNode = graph.add(new EndNode());
        invoke.setNext(endNode);
        returnMerge.addForwardEnd(endNode);
        returnMerge.setNext(continuation);

        PhiNode returnValuePhi = null;
        if (!(invoke.asNode().stamp(NodeView.DEFAULT) instanceof VoidStamp)) {
            returnValuePhi = graph.addWithoutUnique(new ValuePhiNode(invoke.asNode().stamp(NodeView.DEFAULT).unrestricted(), returnMerge));
            invoke.asNode().replaceAtUsages(returnValuePhi);
            returnValuePhi.addInput(invoke.asNode());
            invoke.stateAfter().replaceFirstInput(returnValuePhi, invoke.asNode());
        }

        AbstractMergeNode exceptionMerge = null;
        PhiNode exceptionObjectPhi = null;
        if (invoke instanceof InvokeWithExceptionNode) {
            InvokeWithExceptionNode invokeWithException = (InvokeWithExceptionNode) invoke;
            ExceptionObjectNode exceptionEdge = (ExceptionObjectNode) invokeWithException.exceptionEdge();
            exceptionMerge = graph.add(new MergeNode());
            FixedNode exceptionSux = exceptionEdge.next();
            EndNode exceptionEnd = graph.add(new EndNode());
            exceptionEdge.setNext(exceptionEnd);
            exceptionMerge.addForwardEnd(exceptionEnd);
            exceptionMerge.setNext(exceptionSux);
            exceptionObjectPhi = graph.addWithoutUnique(new ValuePhiNode(StampFactory.forKind(JavaKind.Object), exceptionMerge));

            exceptionEdge.replaceAtUsages(exceptionMerge, InputType.Anchor, InputType.Guard);
            exceptionEdge.replaceAtUsages(exceptionObjectPhi, InputType.Value);

            assert exceptionEdge.hasNoUsages() : "Must not have usages during rewire " + exceptionEdge;
            exceptionObjectPhi.addInput(exceptionEdge);
            exceptionEdge.stateAfter().replaceFirstInput(exceptionObjectPhi, exceptionEdge);

            int invokeBCI = invoke.bci();
            int exceptionEdgeBCI = exceptionEdge.stateAfter().bci;
            assert exceptionEdgeBCI == invokeBCI : exceptionEdgeBCI + "!=" + invokeBCI;
            assert exceptionEdge.stateAfter().rethrowException() : "Must be a rethrow state " + exceptionEdge.stateAfter();
            exceptionMerge.setStateAfter(exceptionEdge.stateAfter().duplicateModified(JavaKind.Object, JavaKind.Object, exceptionObjectPhi, null));
        }

        // Create one separate block for each invoked method.
        double totalProbability = 1.0;
        for (Devirtualization devirtualization : devirtualizations) {
            double invokeRelativeProbability = devirtualization.probability();
            double trueSuccessorProbability = caseCheckProbability(invokeRelativeProbability, totalProbability);
            totalProbability -= invokeRelativeProbability;
            devirtualizeAndCreateBranch(coreProviders, inliningProvider, graph, invoke, returnMerge, returnValuePhi, exceptionMerge, exceptionObjectPhi, trueSuccessorProbability,
                            devirtualization);
        }

        if (receiverCheck != null) {
            // Preserve the original check and its state before the unmatched invoke or deopt.
            graph.addBeforeFixed(invoke.asFixedNode(), receiverCheck);
            invoke.callTarget().arguments().set(0, checkedReceiver);
        }

        if (useDeoptAsFallback) {
            // We need no fallback => remove original invoke and replace with a deopt or dead end.
            ControlSinkNode sink;
            if (inliningProvider.areDeoptsAllowed()) {
                sink = graph.add(new DeoptimizeNode(InvalidateReprofile, DeoptimizationReason.TypeCheckedInliningViolated, deoptSpeculation));
            } else {
                sink = graph.add(new DeadEndNode());
            }
            FixedWithNextNode invokePred = (FixedWithNextNode) invoke.asNode().predecessor();
            invokePred.setNext(sink);
            GraphUtil.killCFG(invoke.asFixedNode());
        }
        invoke.setPolymorphic(isFallbackPolymorphic);

        if (trackCanonicalizable != null) {
            EconomicSet<Node> newNodes = EconomicSet.create();
            newNodes.addAll(graph.getNewNodes(newNodesMark));
            if (receiverCheck != null) {
                newNodes.add(receiverCheck);
                if (checkedReceiver.isAlive()) {
                    newNodes.add(checkedReceiver);
                }
            }
            trackCanonicalizable.accept(newNodes);
        }
    }

    /**
     * The probability that the type or method check of one case of a devirtualization cascade
     * succeeds, given the probability of the case and what is left for it and the later cases.
     * Rounding can make the case probabilities add up to a little more than 1, for example after an
     * inline cache scaled its cases back to the call's frequency. Then nothing is left for the last
     * cases, and dividing by what is left would give a negative or infinite branch probability: the
     * check then counts as always taken, which leaves no flow for the later cases and the fallback.
     *
     * @param caseProbability the probability of the case among all calls
     * @param remainingProbability one minus the probabilities of the earlier cases
     * @return the probability of the check's true successor, between 0 and 1
     */
    public static double caseCheckProbability(double caseProbability, double remainingProbability) {
        return remainingProbability <= 0.0 ? 1.0 : Math.max(0.0, Math.min(1.0, caseProbability / remainingProbability));
    }

    /// Finds an adjacent membership check that every exact receiver dispatch case proves. The
    /// symbolic interface `I` may inherit the invoked method from a parent interface; implementing
    /// that parent alone does not satisfy the check against `I`.
    ///
    /// The recognized control-flow pattern contains a guard immediately before the interface invoke:
    ///
    /// ```
    /// guard = FixedGuard(receiver instanceof I, ClassCastException, None)
    /// checkedReceiver = Pi(receiver, nonNull(I), guard)
    /// invokeinterface I.m(checkedReceiver)
    /// ```
    ///
    /// The `Pi` is optional when the guard has no users:
    ///
    /// ```
    /// FixedGuard(receiver instanceof I, ClassCastException, None)
    /// invokeinterface I.m(receiver)
    /// ```
    ///
    /// When present, the `Pi` must be the guard's only user, and its only use must be the invoke's
    /// receiver argument. This allows exact dispatch cases to use the original receiver without
    /// depending on the guard that moves to the unmatched path. No intervening control-flow node
    /// may separate the guard and invoke, so moving the guard cannot cross argument evaluation or
    /// other effects.
    ///
    /// Every dispatch case must test an exact receiver class that implements `I`. A successful
    /// case supplies an exact, non-null `Pi` for its direct invoke. The caller moves the membership
    /// guard and its original `Pi`, if present, to the unmatched path before the fallback.
    ///
    /// The fallback is the original interface invoke or a deoptimization before any target body
    /// executes. Dispatch based only on a resolved method is insufficient: a receiver outside `I`
    /// can inherit the same implementation as a valid receiver. Such dispatches, and checks with
    /// other dependents, remain unchanged.
    private static FixedGuardNode findInterfaceReceiverCheck(Invoke invoke, List<Devirtualization> devirtualizations) {
        if (!invoke.callTarget().invokeKind().isInterface() || !(invoke.asNode().predecessor() instanceof FixedGuardNode guard) ||
                        !(guard.predecessor() instanceof FixedWithNextNode) || guard.isNegated() || guard.getReason() != DeoptimizationReason.ClassCastException ||
                        guard.getAction() != DeoptimizationAction.None || !(guard.getCondition() instanceof InstanceOfNode instanceOf)) {
            return null;
        }
        ResolvedJavaType symbolicType = invoke.callTarget().referencedType();
        if (symbolicType == null || !symbolicType.isInterface() || !symbolicType.equals(instanceOf.getCheckedStamp().type()) ||
                        instanceOf.getCheckedStamp().isExactType() || !instanceOf.getCheckedStamp().nonNull()) {
            return null;
        }
        ValueNode receiver = invoke.callTarget().arguments().get(0);
        if (receiver instanceof PiNode pi && pi.getGuard() == guard) {
            if (pi.object() != instanceOf.getValue() || !pi.hasExactlyOneUsage() || pi.usages().first() != invoke.callTarget() ||
                            !guard.hasExactlyOneUsage() || guard.usages().first() != pi) {
                return null;
            }
        } else if (receiver != instanceOf.getValue() || !guard.hasNoUsages()) {
            return null;
        }
        for (Devirtualization devirtualization : devirtualizations) {
            if (!(devirtualization instanceof ReceiverBasedDevirtualization receiverDispatch) || !symbolicType.isAssignableFrom(receiverDispatch.dispatchedType())) {
                return null;
            }
        }
        return guard;
    }

    @SuppressWarnings("try")
    private static void devirtualizeAndCreateBranch(CoreProviders coreProviders, InliningProvider inliningProvider, StructuredGraph graph, Invoke invoke, MergeNode returnMerge, PhiNode returnValuePhi,
                    AbstractMergeNode exceptionMerge, PhiNode exceptionObjectPhi, double trueSuccessorProbability, Devirtualization devirtualization) {
        try (DebugCloseable ignored = graph.withNodeSourcePosition(devirtualization.callerPosition())) {
            AbstractBeginNode invocationBlock = devirtualization.createInvocationBlock(graph, invoke, returnMerge, returnValuePhi, exceptionMerge, exceptionObjectPhi, inliningProvider);
            LogicNode condition = devirtualization.createDevirtualizationCondition(coreProviders, inliningProvider, graph, invoke, invocationBlock);
            FixedWithNextNode invokePred = (FixedWithNextNode) invoke.asNode().predecessor();
            invokePred.setNext(null);
            ProfileData.ProfileSource source = graph.getProfilingInfo() != null && graph.getProfilingInfo().isMature() ? ProfileData.ProfileSource.PROFILED : ProfileData.ProfileSource.UNKNOWN;
            IfNode ifNode = graph.add(new IfNode(condition, invocationBlock, invoke.asFixedNode(), ProfileData.BranchProbabilityData.create(trueSuccessorProbability, source)));
            invokePred.setNext(ifNode);
        }
    }

}
