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

import java.util.List;
import java.util.Map;

import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.nodes.AbstractMergeNode;
import jdk.graal.compiler.nodes.BeginNode;
import jdk.graal.compiler.nodes.ControlSinkNode;
import jdk.graal.compiler.nodes.FixedGuardNode;
import jdk.graal.compiler.nodes.FixedNode;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.Invoke;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ReturnNode;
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
 * Forwards tagged indexed slots during decoding. Only the active continuation can mutate a
 * table. Pending edges share immutable snapshots. Setters stay in the graph for ordinary PEA.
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

    private record Snapshot(NewFrameNode frame, Entry[] slots) {
    }

    private static final int STATE_BUDGET = 64 * 1024;
    private final Map<FixedNode, Snapshot> pending = new EconomicHashMap<>();
    private final Map<AbstractMergeNode, FirstEntry> firstEntries = new EconomicHashMap<>();

    // The fast path: one owner, one next node, no snapshot for straight-line control.
    private FixedNode next;
    private NewFrameNode frame;
    private Snapshot incoming;
    private Entry[] writable;
    private int remaining = STATE_BUDGET;
    private final boolean trace;
    private int tables;
    private int writes;
    private int reads;

    public static OptimisticFrameVirtualization create(OptionValues options) {
        return TruffleCompilerOptions.OptimisticFrameVirtualization.getValue(options) ? new OptimisticFrameVirtualization(TruffleCompilerOptions.TraceOptimisticFrameVirtualization.getValue(options))
                        : null;
    }

    private OptimisticFrameVirtualization(boolean trace) {
        this.trace = trace;
    }

    private boolean reserve(int cells) {
        if (cells > remaining) {
            remaining = -1;
            pending.clear();
            forget();
            // Keep firstEntries: previously forwarded reads still constrain reuse.
            return false;
        }
        remaining -= cells;
        return true;
    }

    private Entry[] entries() {
        return writable == null ? incoming.slots : writable;
    }

    private void resume(Snapshot snapshot) {
        incoming = snapshot;
        frame = snapshot == null ? null : snapshot.frame;
        writable = null;
    }

    public void forget() {
        resume(null);
    }

    private Snapshot freeze() {
        if (writable != null) {
            incoming = new Snapshot(frame, writable);
            writable = null;
        }
        return incoming;
    }

    public void enter(FixedNode node) {
        if (!(node instanceof AbstractMergeNode)) {
            resumeAt(node);
        }
    }

    private void resumeAt(FixedNode node) {
        if (node != next) {
            if (next != null && next.isAlive() && frame != null && reserve(1)) {
                pending.put(next, freeze());
            }
            resume(pending.remove(node));
        }
        next = null;
    }

    public void advance(FixedNode successor) {
        next = frame == null ? null : successor;
    }

    public void invalidate(FixedNode continuation) {
        pending.remove(continuation);
        if (next == continuation) {
            next = null;
            forget();
        }
    }

    public void resumeReturn(List<ControlSinkNode> exits, boolean singleReturn) {
        Snapshot result = null;
        for (ControlSinkNode exit : exits) {
            if (exit instanceof ReturnNode) {
                enter(exit);
                if (singleReturn && exit.isAlive()) {
                    result = freeze();
                }
            }
        }
        next = null;
        resume(result);
    }

    public void split(FixedNode split) {
        if (frame != null) {
            Snapshot snapshot = freeze();
            for (Node successor : split.successors()) {
                if (!reserve(1)) {
                    break;
                }
                pending.put((FixedNode) successor, snapshot);
            }
        }
        forget();
    }

    public boolean canReuse(AbstractMergeNode merge) {
        FirstEntry version = firstEntries.remove(merge);
        if (version == null || version.used) {
            return version == null;
        }
        version.reused = true;
        return true;
    }

    public void join(AbstractMergeNode merge, boolean closed, boolean firstExplodedEntry) {
        int count = merge.forwardEndCount();
        if (closed && count == 1 && next == merge.forwardEndAt(0)) {
            // An elided one-input join is just another linear continuation.
            next = null;
            return;
        }
        resumeAt(merge);
        forget();
        if (count == 1) {
            Snapshot state = pending.remove(merge.forwardEndAt(0));
            if (state != null) {
                if (closed) {
                    resume(state);
                } else if (firstExplodedEntry) {
                    specialize(merge, state);
                }
            }
        } else if (closed && count > 1 && reserve(count)) {
            Snapshot[] inputs = new Snapshot[count];
            for (int i = 0; i < count; i++) {
                inputs[i] = pending.remove(merge.forwardEndAt(i));
            }
            mergeSlots(merge, inputs);
        } else {
            for (var end : merge.forwardEnds()) {
                pending.remove(end);
            }
        }
    }

    private void specialize(AbstractMergeNode merge, Snapshot state) {
        if (!reserve(state.slots.length + 1)) {
            return;
        }
        FirstEntry version = new FirstEntry();
        firstEntries.put(merge, version);
        frame = state.frame;
        writable = new Entry[state.slots.length];
        if (trace) {
            tables++;
        }
        for (int slot = 0; slot < writable.length; slot++) {
            Entry e = state.slots[slot];
            if (e != null && e.value.isAlive()) {
                if (e.value.isConstant()) {
                    writable[slot] = new Entry(e.tag, e.value, false, new Dependency(version, e.dependency));
                } else if (e.value instanceof BoxNode box && box.getBoxingKind() == JavaKind.Boolean &&
                                box.getValue().isConstant() && box.getLastLocationAccess() == null) {
                    writable[slot] = new Entry(e.tag, box, true, new Dependency(version, e.dependency));
                }
            }
        }
    }

    private void mergeSlots(AbstractMergeNode merge, Snapshot[] inputs) {
        Snapshot first = inputs[0];
        if (first == null) {
            return;
        }
        for (Snapshot input : inputs) {
            if (input == null || input.frame != first.frame) {
                return;
            }
        }
        if (!reserve(first.slots.length)) {
            return;
        }
        frame = first.frame;
        writable = new Entry[first.slots.length];
        if (trace) {
            tables++;
        }
        for (int slot = 0; slot < writable.length; slot++) {
            Entry entry = first.slots[slot];
            if (entry == null || entry.localBox || !entry.value.isAlive()) {
                continue;
            }
            boolean same = true;
            boolean compatible = true;
            for (int i = 1; i < inputs.length; i++) {
                Entry other = inputs[i].slots[slot];
                if (other == null || other.localBox || other.tag != entry.tag || other.dependency != entry.dependency ||
                                !other.value.isAlive() || other.value.getStackKind() != entry.value.getStackKind()) {
                    compatible = false;
                    break;
                }
                same &= other.value == entry.value;
            }
            if (compatible) {
                if (same) {
                    writable[slot] = entry;
                } else {
                    ValuePhiNode phi = merge.graph().addWithoutUnique(new ValuePhiNode(entry.value.stamp(NodeView.DEFAULT).unrestricted(), merge));
                    for (Snapshot input : inputs) {
                        phi.addInput(input.slots[slot].value);
                    }
                    phi.inferStamp();
                    writable[slot] = new Entry(entry.tag, phi, false, entry.dependency);
                }
            }
        }
    }

    private boolean edit(NewFrameNode target) {
        if (frame != target) {
            forget();
        }
        if (writable == null) {
            int width = target.getIndexedFrameSize();
            if (!reserve(width)) {
                return false;
            }
            writable = incoming == null ? new Entry[width] : incoming.slots.clone();
            frame = target;
            incoming = null;
            if (trace) {
                tables++;
            }
        }
        return true;
    }

    /** Observe only the segment just emitted by the decoder, never search predecessors. */
    public void observePath(FixedNode start, FixedNode continuation) {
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

    /**
     * Observe a decoded fixed effect on its normal path. For an unmodeled effect, forget facts
     * rather than treating the absence of an intrinsic as proof that nothing was written.
     */
    public void observe(FixedNode node) {
        if (remaining < 0) {
            return;
        }
        if (node instanceof VirtualFrameAccessorNode access) {
            if (!access.accessFlags.updatesFrame()) {
                return;
            }
            NewFrameNode target = access.getFrame();
            int index = access.getFrameSlotIndex();
            if (access.getType() == VirtualFrameAccessType.Indexed && access.accessFlags == VirtualFrameAccessFlags.NON_STATIC_UPDATE &&
                            target.getIntrinsifyAccessors() && !target.isStatic(index)) {
                if (access instanceof VirtualFrameSetNode set) {
                    if (edit(target)) {
                        writable[index] = new Entry(access.getAccessTag(), set.storedValue(), false, null);
                        if (trace) {
                            writes++;
                        }
                    }
                    return;
                }
                if (frame == target && edit(target)) {
                    if (access instanceof VirtualFrameCopyNode copy) {
                        writable[copy.getTargetSlotIndex()] = writable[index];
                        return;
                    } else if (access instanceof VirtualFrameSwapNode swap) {
                        int dst = swap.getTargetSlotIndex();
                        Entry tmp = writable[dst];
                        writable[dst] = writable[index];
                        writable[index] = tmp;
                        return;
                    } else if (access instanceof VirtualFrameClearNode) {
                        writable[index] = null;
                        return;
                    }
                }
            }
        } else if (node instanceof BeginNode || node instanceof Invoke || node instanceof FixedGuardNode || node instanceof ValueAnchorNode ||
                        node instanceof BoxNode || node instanceof UnboxNode) {
            // A normal call doesn't expose the virtual frame to writes in compiled execution.
            return;
        }
        forget();
    }

    public ValueNode duringDecode(FixedWithNextNode result) {
        if (!(result instanceof VirtualFrameAccessorNode get) || get.getType() != VirtualFrameAccessType.Indexed ||
                        !(get instanceof VirtualFrameGetNode && get.accessFlags == VirtualFrameAccessFlags.NON_STATIC || get instanceof VirtualFrameIsNode ||
                                        get instanceof VirtualFrameGetTagNode)) {
            return null;
        }
        if (frame != get.getFrame()) {
            return null;
        }
        Entry entry = entries()[get.getFrameSlotIndex()];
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
            System.err.printf("FRAME_VIRTUAL writes=%d earlyReads=%d remainingReads=%d tables=%d%n", writes, reads, graph.getNodes(VirtualFrameGetNode.TYPE).count(), tables);
        }
    }
}
