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
package jdk.graal.compiler.truffle.nodes.frame;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.SourceLanguagePositionProvider;
import jdk.graal.compiler.nodes.AbstractMergeNode;
import jdk.graal.compiler.nodes.BeginNode;
import jdk.graal.compiler.nodes.ControlSinkNode;
import jdk.graal.compiler.nodes.FixedGuardNode;
import jdk.graal.compiler.nodes.FixedNode;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.FrameState;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.Invoke;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.MergeNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ReturnNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.extended.BoxNode;
import jdk.graal.compiler.nodes.extended.IntegerSwitchNode;
import jdk.graal.compiler.nodes.extended.UnboxNode;
import jdk.graal.compiler.nodes.extended.ValueAnchorNode;
import jdk.graal.compiler.nodes.graphbuilderconf.InlineInvokePlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins;
import jdk.graal.compiler.nodes.graphbuilderconf.LoopExplosionPlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.NodePlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.ParameterPlugin;
import jdk.graal.compiler.nodes.spi.CoreProviders;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.replacements.PEGraphDecoder;
import jdk.graal.compiler.truffle.TruffleCompilerOptions;
import jdk.vm.ci.code.Architecture;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/** Forwards the tagged contents of indexed virtual-frame slots while decoding Truffle PE. */
public abstract class TrufflePEGraphDecoder extends PEGraphDecoder {
    private static final class SlotState {
        final NewFrameNode frame;
        final ValueNode[] values;
        final byte[] tags;
        Origin[] origins;

        SlotState(NewFrameNode frame) {
            this.frame = frame;
            values = new ValueNode[frame.getIndexedFrameSize()];
            tags = new byte[values.length];
        }

        SlotState(SlotState source) {
            frame = source.frame;
            values = source.values.clone();
            tags = source.tags.clone();
            origins = source.origins == null ? null : source.origins.clone();
        }

        Origin origin(int slot) {
            return origins == null ? null : origins[slot];
        }

        void set(int slot, ValueNode value, byte tag, Origin origin) {
            values[slot] = value;
            tags[slot] = tag;
            if (origin != null && origins == null) {
                origins = new Origin[values.length];
            }
            if (origins != null) {
                origins[slot] = origin;
            }
        }
    }

    private record Requirement(int slot, byte tag, ValueNode value) {
        boolean matches(SlotState state) {
            ValueNode incoming = state.values[slot];
            return incoming != null && incoming.isAlive() && state.tags[slot] == tag && (value == null || value == incoming);
        }
    }

    private static final class FrameExplosionState extends LoopExplosionState {
        NewFrameNode frame;
        List<Requirement> requirements;
        boolean requirementsSealed;

        FrameExplosionState(FrameState state, MergeNode merge) {
            super(state, merge);
        }

        Requirement requirement(int slot) {
            if (requirements != null) {
                for (Requirement requirement : requirements) {
                    if (requirement.slot == slot) {
                        return requirement;
                    }
                }
            }
            return null;
        }

        void require(int slot, byte tag, ValueNode value) {
            if (requirementsSealed) {
                return;
            }
            if (requirements == null) {
                requirements = new ArrayList<>(2);
            }
            for (int i = 0; i < requirements.size(); i++) {
                Requirement previous = requirements.get(i);
                if (previous.slot == slot) {
                    if (previous.value == null && value != null) {
                        requirements.set(i, new Requirement(slot, tag, value));
                    }
                    return;
                }
            }
            requirements.add(new Requirement(slot, tag, value));
        }
    }

    /**
     * Inherited values may cross several open merges before they are read. A copy preserves the
     * source slot's origin; a new write replaces it. Before reusing a version, validate any late
     * edge against the requirements already committed on that version. An unchecked slot cannot
     * become a new requirement once the version has accepted another edge.
     */
    private record Origin(FrameExplosionState owner, int slot, Origin parent) {
        boolean canRequire(byte tag, ValueNode value) {
            for (Origin origin = this; origin != null; origin = origin.parent) {
                if (!origin.owner.requirementsSealed) {
                    continue;
                }
                Requirement existing = origin.owner.requirement(origin.slot);
                if (existing == null || existing.tag != tag) {
                    return false;
                }
                // A recorded tag check does not establish the slot's value.
                if (value != null && existing.value != value) {
                    return false;
                }
            }
            return true;
        }

        void require(byte tag, ValueNode value) {
            for (Origin origin = this; origin != null; origin = origin.parent) {
                origin.owner.require(origin.slot, tag, value);
            }
        }
    }

    private record MergeInputs(List<SlotState> states) {
    }

    private final boolean enabled;
    private final boolean trace;
    private FixedNode next;
    private SlotState slots;
    private boolean shared;
    private int tables;
    private int sharedJoins;
    private int writes;
    private int reads;

    protected TrufflePEGraphDecoder(Architecture architecture, StructuredGraph graph, OptionValues compilerOptions, CoreProviders providers, LoopExplosionPlugin loopExplosionPlugin,
                    InvocationPlugins invocationPlugins, InlineInvokePlugin[] inlineInvokePlugins, ParameterPlugin parameterPlugin,
                    NodePlugin[] nodePlugins, SourceLanguagePositionProvider sourceLanguagePositionProvider,
                    ConcurrentHashMap<SpecialCallTargetCacheKey, Object> specialCallTargetCache,
                    ConcurrentHashMap<ResolvedJavaMethod, Object> invocationPluginCache, boolean needsExplicitException, boolean forceLink) {
        super(architecture, graph, providers, loopExplosionPlugin, invocationPlugins, inlineInvokePlugins, parameterPlugin, nodePlugins,
                        sourceLanguagePositionProvider, specialCallTargetCache, invocationPluginCache, needsExplicitException, forceLink);
        enabled = compilerOptions != null && TruffleCompilerOptions.OptimisticFrameVirtualization.getValue(compilerOptions);
        trace = enabled && TruffleCompilerOptions.TraceOptimisticFrameVirtualization.getValue(compilerOptions);
    }

    @Override
    protected void enterFixedNode(FixedNode node) {
        if (enabled && !(node instanceof AbstractMergeNode)) {
            resumeAt(node);
        }
    }

    private void resumeAt(FixedNode node) {
        if (node != next) {
            spill();
            slots = (SlotState) takeContinuationData(node);
            shared = slots != null;
        }
        next = null;
    }

    private void spill() {
        if (next != null && next.isAlive() && slots != null) {
            putContinuationData(next, slots);
        }
        forget();
    }

    private void forget() {
        slots = null;
        shared = false;
        next = null;
    }

    @Override
    protected void continueAt(FixedNode successor) {
        next = slots == null ? null : successor;
    }

    @Override
    protected void invalidateContinuation(FixedNode continuation) {
        takeContinuationData(continuation);
        if (next == continuation) {
            forget();
        }
    }

    @Override
    protected void recordMergeInput(AbstractMergeNode merge) {
        int count = merge.forwardEndCount();
        if (count == 1) {
            continueAt(merge);
            return;
        }

        Object previous = takeContinuationData(merge);
        if (slots == null) {
            // The merge can only forward slots if all its inputs are known.
            forget();
            return;
        }
        if (count == 2 && previous instanceof SlotState first && first.frame == slots.frame) {
            var states = new ArrayList<SlotState>(2);
            states.add(first);
            states.add(slots);
            putContinuationData(merge, new MergeInputs(states));
        } else if (previous instanceof MergeInputs inputs && inputs.states.getFirst().frame == slots.frame) {
            inputs.states.add(slots);
            putContinuationData(merge, inputs);
        }
        forget();
    }

    @Override
    protected void transferMerge(AbstractMergeNode merge, FixedNode continuation, boolean closed, LoopExplosionState firstEntry) {
        if (!enabled) {
            return;
        }
        if (merge != next) {
            spill();
            Object data = takeContinuationData(merge);
            if (data instanceof SlotState input) {
                slots = input;
                shared = true;
            } else if (closed && data instanceof MergeInputs inputs && inputs.states.size() == merge.forwardEndCount()) {
                mergeSlots(merge, inputs.states);
            }
        }
        if (!closed) {
            if (slots != null && firstEntry instanceof FrameExplosionState version) {
                version.frame = slots.frame;
                edit(slots.frame);
                for (int slot = 0; slot < slots.values.length; slot++) {
                    if (slots.values[slot] != null) {
                        slots.set(slot, slots.values[slot], slots.tags[slot], new Origin(version, slot, slots.origin(slot)));
                    }
                }
            } else {
                forget();
            }
        }
        continueAt(continuation);
    }

    @Override
    protected LoopExplosionState createLoopExplosionState(FrameState state, MergeNode merge, boolean firstEntry) {
        return enabled && firstEntry ? new FrameExplosionState(state, merge) : super.createLoopExplosionState(state, merge, firstEntry);
    }

    @Override
    protected boolean canReuseExplosionMerge(LoopExplosionState existing, LoopBeginNode incoming) {
        if (!(existing instanceof FrameExplosionState version)) {
            return true;
        }
        // Seal the requirement set before validating the edge: the incoming values can themselves
        // depend on earlier reads from this version. They must not introduce unchecked requirements.
        version.requirementsSealed = true;
        if (version.requirements == null) {
            return true;
        }
        Object data = incoming == next ? slots : getContinuationData(incoming);
        if (data instanceof SlotState input) {
            if (!matches(version, input)) {
                return false;
            }
            recordIncomingRequirements(version, input);
            return true;
        }
        if (data instanceof MergeInputs inputs && inputs.states.size() == incoming.forwardEndCount()) {
            for (SlotState input : inputs.states) {
                if (!matches(version, input)) {
                    return false;
                }
            }
            for (SlotState input : inputs.states) {
                recordIncomingRequirements(version, input);
            }
            return true;
        }
        return false;
    }

    private static boolean matches(FrameExplosionState version, SlotState input) {
        if (input.frame != version.frame) {
            return false;
        }
        for (Requirement required : version.requirements) {
            Origin origin = input.origin(required.slot);
            if (!required.matches(input) || (origin != null && !origin.canRequire(required.tag, required.value))) {
                return false;
            }
        }
        return true;
    }

    private static void recordIncomingRequirements(FrameExplosionState version, SlotState input) {
        for (Requirement required : version.requirements) {
            Origin origin = input.origin(required.slot);
            if (origin != null) {
                origin.require(required.tag, required.value);
            }
        }
    }

    private void mergeSlots(AbstractMergeNode merge, List<SlotState> inputs) {
        SlotState first = inputs.getFirst();
        int inputIndex = 1;
        while (inputIndex < inputs.size() && inputs.get(inputIndex) == first) {
            inputIndex++;
        }
        if (inputIndex == inputs.size()) {
            // Every predecessor already shares this state. Other continuations may still use it.
            slots = first;
            shared = true;
            if (trace) {
                sharedJoins++;
            }
            return;
        }

        edit(first.frame);
        for (int slot = 0; slot < slots.values.length; slot++) {
            ValueNode value = first.values[slot];
            if (value == null || !value.isAlive()) {
                continue;
            }
            byte tag = first.tags[slot];
            Origin origin = first.origin(slot);
            boolean same = true;
            boolean compatible = true;
            for (int i = 1; i < inputs.size(); i++) {
                SlotState input = inputs.get(i);
                ValueNode other = input.values[slot];
                if (other == null || !other.isAlive() || tag != input.tags[slot] || other.getStackKind() != value.getStackKind()) {
                    compatible = false;
                    break;
                }
                // Different tentative origins would require proving both chains on a use.
                if (origin != input.origin(slot)) {
                    compatible = false;
                    break;
                }
                same &= other == value;
            }
            if (compatible) {
                if (!same) {
                    ValuePhiNode phi = graph.addWithoutUnique(new ValuePhiNode(value.stamp(NodeView.DEFAULT).unrestricted(), merge));
                    for (SlotState input : inputs) {
                        phi.addInput(input.values[slot]);
                    }
                    phi.inferStamp();
                    value = phi;
                }
                slots.set(slot, value, tag, origin);
            }
        }
    }

    private void edit(NewFrameNode target) {
        if (slots == null || slots.frame != target) {
            slots = new SlotState(target);
        } else if (shared) {
            slots = new SlotState(slots);
        } else {
            return;
        }
        shared = false;
        if (trace) {
            tables++;
        }
    }

    @Override
    protected void handleFixedNode(MethodScope methodScope, LoopScope loopScope, int nodeOrderId, FixedNode node) {
        if (!enabled) {
            super.handleFixedNode(methodScope, loopScope, nodeOrderId, node);
            return;
        }
        Node predecessor = node.predecessor();
        FixedNode successor = node instanceof FixedWithNextNode withNext ? withNext.next() : null;
        super.handleFixedNode(methodScope, loopScope, nodeOrderId, node);
        if (successor != null && successor.isAlive()) {
            if (remainsOnPath((FixedWithNextNode) node, predecessor, successor)) {
                observe(node);
            } else if (predecessor instanceof FixedWithNextNode before && before.isAlive()) {
                observePath(before.next(), successor);
            } else {
                forget();
            }
            continueAt(successor);
        } else if (slots != null && node.isAlive() && (node instanceof IfNode || node instanceof IntegerSwitchNode)) {
            for (Node arm : node.successors()) {
                putContinuationData((FixedNode) arm, slots);
            }
            forget();
        } else {
            forget();
        }
    }

    private static boolean remainsOnPath(FixedWithNextNode node, Node predecessor, FixedNode successor) {
        if (!node.isAlive() || node.predecessor() != predecessor || node.next() != successor || successor.predecessor() != node) {
            return false;
        }
        // Check both directions: decoding may have replaced the predecessor's outgoing edge.
        return !(predecessor instanceof FixedWithNextNode before) || before.next() == node;
    }

    @Override
    protected void afterInvocationPlugin(FixedWithNextNode predecessor, FixedWithNextNode last, boolean consumed) {
        if (enabled) {
            if (last == null || consumed) {
                forget();
            } else if (last != predecessor) {
                observePath(predecessor.next(), last.next());
            }
        }
    }

    @Override
    protected void beforeInlineReturn(List<ControlSinkNode> exits, boolean singleReturn) {
        if (enabled) {
            SlotState result = null;
            for (ControlSinkNode exit : exits) {
                if (exit instanceof ReturnNode) {
                    resumeAt(exit);
                    if (singleReturn && exit.isAlive()) {
                        result = slots;
                    }
                }
            }
            slots = result;
            next = null;
            shared = result != null;
        }
    }

    /** Observe only the segment just emitted, not a chain of predecessors. */
    private void observePath(FixedNode start, FixedNode continuation) {
        for (FixedNode node = start; node != continuation;) {
            if (node instanceof FixedWithNextNode fixed) {
                observe(fixed);
                node = fixed.next();
            } else {
                forget();
                return;
            }
        }
    }

    private void observe(FixedNode node) {
        if (node instanceof VirtualFrameAccessorNode access) {
            if (access.accessFlags.updatesFrame()) {
                observeFrameWrite(access);
            }
            return;
        }
        if (node instanceof BeginNode || node instanceof Invoke || node instanceof FixedGuardNode || node instanceof ValueAnchorNode ||
                        node instanceof BoxNode || node instanceof UnboxNode) {
            // A normal call cannot mutate an unmaterialized frame. Existing frame intrinsics
            // and escape analysis enforce that contract without undoing PE rewrites.
            return;
        }
        forget();
    }

    private void observeFrameWrite(VirtualFrameAccessorNode access) {
        if (access.getType() != VirtualFrameAccessType.Indexed || access.accessFlags != VirtualFrameAccessFlags.NON_STATIC_UPDATE) {
            forget();
            return;
        }

        NewFrameNode frame = access.getFrame();
        int index = access.getFrameSlotIndex();
        if (!frame.getIntrinsifyAccessors() || frame.isStatic(index)) {
            forget();
            return;
        }
        if (access instanceof VirtualFrameSetNode set) {
            edit(frame);
            slots.set(index, set.storedValue(), (byte) access.getAccessTag(), null);
            if (trace) {
                writes++;
            }
            return;
        }

        if (slots == null || slots.frame != frame) {
            forget();
            return;
        }
        edit(frame);
        switch (access) {
            case VirtualFrameCopyNode copy -> slots.set(copy.getTargetSlotIndex(), slots.values[index], slots.tags[index], slots.origin(index));
            case VirtualFrameSwapNode swap -> {
                int dest = swap.getTargetSlotIndex();
                ValueNode value = slots.values[dest];
                byte tag = slots.tags[dest];
                Origin origin = slots.origin(dest);
                slots.set(dest, slots.values[index], slots.tags[index], slots.origin(index));
                slots.set(index, value, tag, origin);
            }
            case VirtualFrameClearNode clear -> slots.set(index, null, (byte) 0, null);
            default -> forget();
        }
    }

    @Override
    protected ValueNode replacePluginResult(FixedWithNextNode result) {
        if (slots == null || !(result instanceof VirtualFrameAccessorNode get)) {
            return null;
        }
        if (get.getType() != VirtualFrameAccessType.Indexed || slots.frame != get.getFrame()) {
            return null;
        }
        boolean readValue = get instanceof VirtualFrameGetNode;
        if (readValue) {
            if (get.accessFlags != VirtualFrameAccessFlags.NON_STATIC) {
                return null;
            }
        } else if (!(get instanceof VirtualFrameIsNode || get instanceof VirtualFrameGetTagNode)) {
            return null;
        }

        int index = get.getFrameSlotIndex();
        ValueNode value = slots.values[index];
        if (value == null || !value.isAlive()) {
            return null;
        }
        byte tag = slots.tags[index];
        if (readValue && (tag != get.getAccessTag() || value.getStackKind() != get.getStackKind())) {
            return null;
        }
        Origin origin = slots.origin(index);
        if (origin != null) {
            ValueNode required = readValue ? value : null;
            if (!origin.canRequire(tag, required)) {
                return null;
            }
            origin.require(tag, required);
        }
        if (trace) {
            reads++;
        }
        if (get instanceof VirtualFrameGetTagNode) {
            return get.getConstant(tag);
        }
        if (get instanceof VirtualFrameIsNode) {
            return get.getConstant(tag == get.getAccessTag() ? 1 : 0);
        }
        if (origin != null && value instanceof BoxNode box && box.getBoxingKind() == JavaKind.Boolean && box.getValue().isConstant() && box.getLastLocationAccess() == null) {
            BoxNode copy = (BoxNode) box.copyWithInputs();
            graph.addBeforeFixed(get, copy);
            return copy;
        }
        return value;
    }

    @Override
    protected void cleanupGraph(MethodScope rootMethodScope) {
        super.cleanupGraph(rootMethodScope);
        if (trace) {
            System.err.printf("FRAME_VIRTUAL writes=%d earlyReads=%d remainingReads=%d tables=%d sharedJoins=%d%n", writes, reads, graph.getNodes(VirtualFrameGetNode.TYPE).count(), tables,
                            sharedJoins);
        }
    }
}
