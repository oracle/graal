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

import java.util.Map;

import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.nodes.AbstractMergeNode;
import jdk.graal.compiler.nodes.BeginNode;
import jdk.graal.compiler.nodes.FixedGuardNode;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.Invoke;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.extended.BoxNode;
import jdk.graal.compiler.nodes.extended.UnboxNode;
import jdk.graal.compiler.nodes.extended.ValueAnchorNode;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.truffle.TruffleCompilerOptions;
import jdk.graal.compiler.util.EconomicHashMap;
import jdk.vm.ci.meta.JavaKind;

/**
 * Simulates the indexed slots of a speculatively virtual frame. State is associated with fixed
 * control, never bytecode order. Writes only update decoder facts here; the original setters
 * remain in the graph for frame verification, escape analysis, and deoptimization.
 */
public final class OptimisticFrameVirtualization {
    private static final class FirstEntry {
        boolean used;
        boolean reused;
    }

    // A tentative fact may cross several one-ended explosion merges. Overwriting it drops
    // the entire dependency chain. Reusing any of those versions invalidates the fact.
    private record Dependency(FirstEntry version, Dependency parent) {
        boolean commit() {
            int depth = 0;
            for (Dependency d = this; d != null; d = d.parent) {
                if (d.version.reused || ++depth > 64) {
                    return false;
                }
            }
            for (Dependency d = this; d != null; d = d.parent) {
                d.version.used = true;
            }
            return true;
        }
    }

    private record Entry(int tag, ValueNode value, boolean localBox, Dependency dependency) {
    }

    private static final class State {
        final NewFrameNode frame;
        final Entry[] slots;
        boolean shared; // A one-input merge can also refer to this table.

        State(NewFrameNode frame, Entry[] slots) {
            this.frame = frame;
            this.slots = slots;
        }

        State fork() {
            return new State(frame, slots.clone());
        }
    }

    // Limit cumulative decoder scratch, not just the number of predecessor nodes visited.
    // 64K reference cells allow 1K snapshots of a 64-slot frame, but at most 16 of a
    // 4096-slot frame. Charge before allocating, including temporary tables.
    private static final int STATE_BUDGET = 64 * 1024;
    private int remaining = STATE_BUDGET;

    private boolean reserve(int cells) {
        if (cells > remaining) {
            if (remaining >= 0) {
                outgoing.clear();
                // Keep firstEntries: earlier published reads still constrain merge reuse.
                remaining = -1;
            }
            return false;
        }
        remaining -= cells;
        return true;
    }

    private final Map<Node, State> outgoing = new EconomicHashMap<>();
    private final Map<AbstractMergeNode, FirstEntry> firstEntries = new EconomicHashMap<>();
    private final boolean trace;
    private int stateVisits;
    private int writeTables;
    private int writes;
    private int reads;

    public static OptimisticFrameVirtualization create(OptionValues options) {
        if (!TruffleCompilerOptions.OptimisticFrameVirtualization.getValue(options)) {
            return null;
        }
        return new OptimisticFrameVirtualization(TruffleCompilerOptions.TraceOptimisticFrameVirtualization.getValue(options));
    }

    private OptimisticFrameVirtualization(boolean trace) {
        this.trace = trace;
    }

    public void registerFirstEntry(AbstractMergeNode merge) {
        if (reserve(1)) {
            firstEntries.put(merge, new FirstEntry());
        }
    }

    public boolean canReuse(AbstractMergeNode merge) {
        FirstEntry version = firstEntries.remove(merge);
        if (version == null || version.used) {
            return version == null;
        }
        version.reused = true;
        return true;
    }

    /*
     * Resolve the control edge to a table, not a reaching store. Unobserved mutations, loop
     * headers/exits, and exceptional control are barriers. Never move a dynamic value out of a
     * first-entry version: the decoder has not reconstructed loop exits yet.
     */
    private State stateAt(Node position, int steps) {
        return stateAt(position, steps, null);
    }

    private State stateAt(Node position, int steps, NewFrameNode frameForWrite) {
        boolean writeLookup = frameForWrite != null;
        boolean canMove = writeLookup;
        if (remaining < 0) {
            return null;
        }
        Node node = position;
        for (int i = steps; i < 64 && node != null; i++) {
            if (trace) {
                stateVisits++;
            }
            State state = outgoing.get(node);
            if (state != null) {
                if (!writeLookup) {
                    return state;
                }
                if (canMove && state.frame == frameForWrite && !state.shared && node instanceof VirtualFrameSetNode) {
                    // Move, don't alias: an earlier lookup that reaches this setter will now
                    // miss, never see the later writes. The setter is still a barrier.
                    outgoing.remove(node);
                    return state;
                }
                return copyForWrite(state, frameForWrite);
            }
            if (!(node instanceof FixedWithNextNode)) {
                canMove = false;
            }
            if (node instanceof AbstractMergeNode merge && firstEntries.containsKey(merge) && merge.forwardEndCount() == 1) {
                State incoming = stateAt(merge.forwardEndAt(0).predecessor(), i + 1);
                if (incoming == null || !reserve(incoming.slots.length)) {
                    return null;
                }
                State constants = incoming.fork();
                FirstEntry version = firstEntries.get(merge);
                boolean any = false;
                for (int slot = 0; slot < constants.slots.length; slot++) {
                    Entry e = constants.slots[slot];
                    if (e != null && e.value.isAlive() && e.value.isConstant()) {
                        constants.slots[slot] = new Entry(e.tag, e.value, false, new Dependency(version, e.dependency));
                        any = true;
                    } else if (e != null && e.value.isAlive() && e.value instanceof BoxNode box && box.getBoxingKind() == JavaKind.Boolean &&
                                    box.getValue().isConstant() && box.getLastLocationAccess() == null) {
                        constants.slots[slot] = new Entry(e.tag, box, true, new Dependency(version, e.dependency));
                        any = true;
                    } else {
                        constants.slots[slot] = null;
                    }
                }
                if (any) {
                    outgoing.put(merge, constants);
                    return writeLookup ? copyForWrite(constants, frameForWrite) : constants;
                }
                return null;
            }
            if (node instanceof VirtualFrameAccessorNode access) {
                if (!access.accessFlags.updatesFrame()) {
                    node = node.predecessor();
                    continue;
                }
                if (access.getType() == VirtualFrameAccessType.Indexed && access.accessFlags == VirtualFrameAccessFlags.NON_STATIC_UPDATE &&
                                (access instanceof VirtualFrameCopyNode || access instanceof VirtualFrameSwapNode || access instanceof VirtualFrameClearNode)) {
                    State before = stateAt(node.predecessor(), i + 1);
                    if (before == null || before.frame != access.getFrame() || !reserve(before.slots.length)) {
                        return null;
                    }
                    State after = before.fork();
                    int src = access.getFrameSlotIndex();
                    if (access instanceof VirtualFrameCopyNode copy) {
                        after.slots[copy.getTargetSlotIndex()] = before.slots[src];
                    } else if (access instanceof VirtualFrameSwapNode swap) {
                        int dst = swap.getTargetSlotIndex();
                        after.slots[dst] = before.slots[src];
                        after.slots[src] = before.slots[dst];
                    } else {
                        after.slots[src] = null;
                    }
                    outgoing.put(node, after);
                    return writeLookup ? copyForWrite(after, frameForWrite) : after;
                }
            }
            // Normal calls do not expose the active virtual frame. Writable stack inspection
            // leaves compiled execution. The call and its deoptimization state stay in the graph.
            if (!(node instanceof Invoke || node instanceof BeginNode || node instanceof IfNode || node instanceof FixedGuardNode || node instanceof ValueAnchorNode ||
                            node instanceof BoxNode || node instanceof UnboxNode)) {
                return null;
            }
            node = node.predecessor();
        }
        return null;
    }

    public void close(AbstractMergeNode merge) {
        if (merge instanceof LoopBeginNode || merge.forwardEndCount() == 0) {
            return;
        }
        int count = merge.forwardEndCount();
        if (!reserve(count)) {
            return;
        }
        State[] states = new State[count];
        for (int i = 0; i < count; i++) {
            states[i] = stateAt(merge.forwardEndAt(i).predecessor(), 0);
            if (states[i] == null || i > 0 && states[i].frame != states[0].frame) {
                return;
            }
        }
        if (count == 1) {
            states[0].shared = true;
            outgoing.put(merge, states[0]);
            return;
        }
        if (!reserve(states[0].slots.length)) {
            return;
        }
        State result = states[0].fork();
        for (int slot = 0; slot < result.slots.length; slot++) {
            Entry first = result.slots[slot];
            if (first == null || !first.value.isAlive()) {
                result.slots[slot] = null;
                continue;
            }
            boolean same = true;
            for (int i = 1; i < count; i++) {
                Entry next = states[i].slots[slot];
                if (next == null || next.tag != first.tag || next.dependency != first.dependency || !next.value.isAlive() || next.localBox || first.localBox ||
                                next.value.getStackKind() != first.value.getStackKind()) {
                    result.slots[slot] = null;
                    break;
                }
                same &= next.value == first.value;
            }
            if (!same && result.slots[slot] != null) {
                ValuePhiNode phi = merge.graph().addWithoutUnique(new ValuePhiNode(first.value.stamp(NodeView.DEFAULT).unrestricted(), merge));
                for (State state : states) {
                    phi.addInput(state.slots[slot].value);
                }
                phi.inferStamp();
                result.slots[slot] = new Entry(first.tag, phi, false, first.dependency);
            }
        }
        outgoing.put(merge, result);
    }

    private State copyForWrite(State state, NewFrameNode frame) {
        if (!reserve(frame.getIndexedFrameSize())) {
            return null;
        }
        if (trace) {
            writeTables++;
        }
        return state != null && state.frame == frame ? state.fork() : new State(frame, new Entry[frame.getIndexedFrameSize()]);
    }

    public void recordWrite(FixedWithNextNode result) {
        if (!(result instanceof VirtualFrameSetNode set) || set.getType() != VirtualFrameAccessType.Indexed || set.accessFlags != VirtualFrameAccessFlags.NON_STATIC_UPDATE ||
                        !set.getFrame().getIntrinsifyAccessors() || set.getFrame().isStatic(set.getFrameSlotIndex())) {
            return;
        }
        NewFrameNode frame = set.getFrame();
        State next = stateAt(set.predecessor(), 0, frame);
        if (next == null) {
            next = copyForWrite(null, frame);
            if (next == null) {
                return;
            }
        }
        next.slots[set.getFrameSlotIndex()] = new Entry(set.getAccessTag(), set.storedValue(), false, null);
        if (trace) {
            writes++;
        }
        outgoing.put(set, next);
    }

    public ValueNode duringDecode(FixedWithNextNode result) {
        if (!(result instanceof VirtualFrameAccessorNode get) || get.getType() != VirtualFrameAccessType.Indexed ||
                        !(get instanceof VirtualFrameGetNode && get.accessFlags == VirtualFrameAccessFlags.NON_STATIC || get instanceof VirtualFrameIsNode ||
                                        get instanceof VirtualFrameGetTagNode)) {
            return null;
        }
        State state = stateAt(get.predecessor(), 0);
        if (state == null || state.frame != get.getFrame()) {
            return null;
        }
        Entry entry = state.slots[get.getFrameSlotIndex()];
        if (entry == null || !entry.value.isAlive() || (get instanceof VirtualFrameGetNode && (entry.tag != get.getAccessTag() || entry.value.getStackKind() != get.getStackKind()))) {
            // The ordinary getter retains its tag guard, including definite mismatch deopts.
            return null;
        }
        if (entry.dependency != null && !entry.dependency.commit()) {
            return null;
        }
        if (trace) {
            reads++;
        }
        // Entries describe non-static indexed slots; their tags need no static-tag normalization.
        if (get instanceof VirtualFrameGetTagNode) {
            return get.getConstant(entry.tag);
        }
        if (get instanceof VirtualFrameIsNode) {
            return get.getConstant(entry.tag == get.getAccessTag() ? 1 : 0);
        }
        if (entry.localBox) {
            BoxNode box = (BoxNode) entry.value.copyWithInputs();
            get.graph().addBeforeFixed(get, box);
            return box;
        }
        return entry.value;
    }

    public void finish(StructuredGraph graph) {
        if (trace) {
            System.err.printf("FRAME_VIRTUAL writes=%d earlyReads=%d remainingReads=%d stateVisits=%d writeTables=%d%n", writes, reads, graph.getNodes(VirtualFrameGetNode.TYPE).count(), stateVisits,
                            writeTables);
        }
    }
}
