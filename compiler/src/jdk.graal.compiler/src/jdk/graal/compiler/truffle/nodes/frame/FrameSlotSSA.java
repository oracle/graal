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
import java.util.Map;

import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.nodes.AbstractMergeNode;
import jdk.graal.compiler.nodes.BeginNode;
import jdk.graal.compiler.nodes.FixedGuardNode;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.FrameState;
import jdk.graal.compiler.nodes.GraphState.StageFlag;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.LoopExitNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ProxyNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.ValueProxyNode;
import jdk.graal.compiler.nodes.extended.BoxNode;
import jdk.graal.compiler.nodes.extended.UnboxNode;
import jdk.graal.compiler.nodes.extended.ValueAnchorNode;
import jdk.graal.compiler.util.EconomicHashMap;

/**
 * Demand-driven reaching definitions. The fixed graph supplies the edge identities, so inlining,
 * path duplication and pending decoder work do not require copying slot tables. During decode a
 * getter is the pending definition at an open join: consumers cannot fold to the first input.
 * After loop reconstruction all phi predecessors and loop exits are known.
 */
public final class FrameSlotSSA {
    public static FrameSlotSSA create() {
        return Boolean.getBoolean("experiment.frameSSA") ? new FrameSlotSSA() : null;
    }

    private final boolean trace = Boolean.getBoolean("experiment.traceFrameSSA");
    private final Map<AbstractMergeNode, Boolean> closed = new EconomicHashMap<>();
    private final Map<EdgeSlot, ValueNode> closedSlots = new EconomicHashMap<>();
    private final Map<String, Integer> reasons = trace ? new EconomicHashMap<>() : null;
    private int early;
    private int delayed;
    private int kept;
    private int phi;
    private int proxy;

    /** Only encoded non-loop merges reach this hook, not keyed explosion headers. */
    public void close(AbstractMergeNode merge) {
        closed.put(merge, Boolean.TRUE);
    }

    private static boolean eligible(VirtualFrameGetNode get) {
        return get.getType() == VirtualFrameAccessType.Indexed && get.getAccessFlags() == VirtualFrameAccessFlags.NON_STATIC &&
                        get.getFrame().getIntrinsifyAccessors() && !get.getFrame().isStatic(get.getFrameSlotIndex());
    }

    private static boolean transparent(Node node) {
        return node instanceof BeginNode || node instanceof IfNode || node instanceof FixedGuardNode || node instanceof BoxNode ||
                        node instanceof UnboxNode || node instanceof ValueAnchorNode;
    }

    private static boolean sameSpace(VirtualFrameAccessorNode access, VirtualFrameGetNode get) {
        return access.getFrame() == get.getFrame() && access.getType() == get.getType();
    }

    private static boolean matches(VirtualFrameSetNode set, VirtualFrameGetNode get) {
        return set.getAccessFlags() == VirtualFrameAccessFlags.NON_STATIC_UPDATE && set.getAccessTag() == get.getAccessTag() &&
                        set.storedValue().getStackKind() == get.getStackKind();
    }

    /** Maps an outgoing slot to its incoming slot, or -1 if the previous definition was killed. */
    private static int inputSlot(VirtualFrameAccessorNode access, int slot) {
        int src = access.getFrameSlotIndex();
        if (access instanceof VirtualFrameCopyNode copy && slot == copy.getTargetSlotIndex()) {
            return copy.getAccessFlags() == VirtualFrameAccessFlags.NON_STATIC_UPDATE ? src : -1;
        }
        if (access instanceof VirtualFrameSwapNode swap && (slot == src || slot == swap.getTargetSlotIndex())) {
            return swap.getAccessFlags() == VirtualFrameAccessFlags.NON_STATIC_UPDATE ? (slot == src ? swap.getTargetSlotIndex() : src) : -1;
        }
        return src == slot && access.getAccessFlags().updatesFrame() && !(access instanceof VirtualFrameCopyNode) ? -1 : slot;
    }

    public ValueNode duringDecode(FixedWithNextNode result) {
        if (result instanceof VirtualFrameGetNode get && eligible(get)) {
            int slot = get.getFrameSlotIndex();
            Node node = get.predecessor();
            for (int depth = 0; depth < 64 && node != null; depth++, node = node.predecessor()) {
                if (node instanceof VirtualFrameAccessorNode access) {
                    if (sameSpace(access, get)) {
                        if (access instanceof VirtualFrameSetNode set && set.getFrameSlotIndex() == slot) {
                            if (matches(set, get)) {
                                early++;
                                return set.storedValue();
                            }
                            break;
                        }
                        slot = inputSlot(access, slot);
                        if (slot < 0) {
                            break;
                        }
                    }
                } else if (node instanceof AbstractMergeNode merge && closed.containsKey(merge)) {
                    Query query = new Query(get, false, closedSlots, closed);
                    ValueNode value = query.merged(merge, slot, 0);
                    if (value != null) {
                        closedSlots.putAll(query.local);
                        early++;
                        return value;
                    }
                    query.discard();
                    break;
                } else if (!transparent(node)) {
                    break;
                }
            }
        }
        return null;
    }

    /**
     * A completed-graph proof that arbitrary calls cannot reach this allocation or its backing
     * arrays. A frame state is not a publication on the continuing compiled path. In particular,
     * neither passing a frame as a stored value nor a materialization marker is a benign use.
     */
    private static boolean confined(NewFrameNode frame) {
        for (Node use : frame.usages()) {
            if (!(use instanceof FrameState || use instanceof VirtualFrameAccessorNode a && a.getFrame() == frame &&
                            !(a instanceof VirtualFrameSetNode set && set.storedValue() == frame))) {
                return false;
            }
        }
        for (ValueNode array : new ValueNode[]{frame.getTagArray(VirtualFrameAccessType.Indexed), frame.getObjectArray(VirtualFrameAccessType.Indexed),
                        frame.getPrimitiveArray(VirtualFrameAccessType.Indexed)}) {
            if (!array.hasExactlyOneUsage() || array.singleUsage() != frame) {
                return false;
            }
        }
        return true;
    }

    /** Finalize pending reads, including already encoded getters not created by a plugin here. */
    public void finish(StructuredGraph graph) {
        if (!trace && graph.getNodes(VirtualFrameGetNode.TYPE).isEmpty()) {
            return;
        }
        var frames = new EconomicHashMap<NewFrameNode, Boolean>();
        var cache = new EconomicHashMap<EdgeSlot, ValueNode>();
        for (VirtualFrameGetNode get : graph.getNodes(VirtualFrameGetNode.TYPE)) {
            if (!eligible(get)) {
                kept++;
                if (trace) {
                    reasons.merge("ineligible", 1, Integer::sum);
                }
                continue;
            }
            boolean privateFrame = frames.computeIfAbsent(get.getFrame(), FrameSlotSSA::confined);
            Query query = new Query(get, privateFrame, cache, null);
            ValueNode value = query.after(get.predecessor(), get.getFrameSlotIndex(), 0);
            if (value == null) {
                query.discard();
                kept++;
                if (trace) {
                    reasons.merge(query.stop, 1, Integer::sum);
                }
            } else {
                cache.putAll(query.local);
                graph.replaceFixedWithFloating(get, value);
                delayed++;
                if (value instanceof ValuePhiNode) {
                    phi++;
                } else if (value instanceof ValueProxyNode) {
                    proxy++;
                }
            }
        }
        if (trace) {
            System.err.printf("FRAME_SSA early=%d sealed=%d phi=%d proxy=%d kept=%d reasons=%s%n", early, delayed, phi, proxy, kept, reasons);
        }
    }

    private record EdgeSlot(Node edge, NewFrameNode frame, int slot, int tag) {
    }

    private static final class Query {
        final VirtualFrameGetNode get;
        final boolean privateFrame;
        final Map<EdgeSlot, ValueNode> cache;
        final Map<EdgeSlot, ValueNode> local = new EconomicHashMap<>();
        final ArrayList<ValueNode> allocated = new ArrayList<>();
        final Map<AbstractMergeNode, Boolean> closed;
        String stop = "no-store";
        int remaining = 8192;

        Query(VirtualFrameGetNode get, boolean privateFrame, Map<EdgeSlot, ValueNode> cache, Map<AbstractMergeNode, Boolean> closed) {
            this.closed = closed;
            this.get = get;
            this.privateFrame = privateFrame;
            this.cache = cache;
        }

        ValueNode after(Node node, int slot, int depth) {
            while (node != null && --remaining > 0 && depth < 128) {
                if (node instanceof VirtualFrameAccessorNode access) {
                    if (sameSpace(access, get)) {
                        if (access instanceof VirtualFrameSetNode set && set.getFrameSlotIndex() == slot) {
                            if (matches(set, get)) {
                                return set.storedValue();
                            }
                            stop = "tag/representation";
                            return null;
                        }
                        slot = inputSlot(access, slot);
                        if (slot < 0) {
                            stop = "clear/overwrite";
                            return null;
                        }
                    }
                } else if (node instanceof AbstractMergeNode merge) {
                    return closed == null || closed.containsKey(merge) ? merged(merge, slot, depth) : null;
                } else if (node instanceof LoopExitNode exit) {
                    if (closed != null) {
                        return null;
                    }
                    ValueNode value = after(exit.predecessor(), slot, depth + 1);
                    if (value == null || value.isConstant() || !get.graph().isBeforeStage(StageFlag.VALUE_PROXY_REMOVAL) ||
                                    value instanceof ProxyNode p && p.proxyPoint() == exit) {
                        return value;
                    }
                    ValueProxyNode p = get.graph().addWithoutUnique(new ValueProxyNode(value, exit));
                    allocated.add(p);
                    return p;
                } else if (node == get.getFrame() || !(privateFrame || transparent(node))) {
                    stop = node.getNodeClass().shortName();
                    return null;
                }
                node = node.predecessor();
            }
            stop = node == null ? "no-store" : "budget";
            return null;
        }

        private ValueNode merged(AbstractMergeNode merge, int slot, int depth) {
            EdgeSlot key = new EdgeSlot(merge, get.getFrame(), slot, get.getAccessTag());
            ValueNode known = local.get(key);
            if (known != null) {
                return known;
            }
            known = cache.get(key);
            if (known != null && known.isAlive()) {
                return known;
            }
            int count = merge.phiPredecessorCount();
            if (count == 0) {
                return null;
            }
            ValueNode first = null;
            ValuePhiNode joined = null;
            for (int i = 0; i < count; i++) {
                if (i == 1 && merge instanceof LoopBeginNode) {
                    // Only a seeded loop can close a cycle. Never use its entry as the backedge.
                    joined = newPhi(merge);
                    joined.addInput(first);
                    local.put(key, joined);
                }
                ValueNode value = after(merge.phiPredecessorAt(i).predecessor(), slot, depth + 1);
                if (value == null) {
                    return null;
                }
                if (i == 0) {
                    first = value;
                } else if (joined == null && value != first) {
                    joined = newPhi(merge);
                    for (int j = 0; j < i; j++) {
                        joined.addInput(first);
                    }
                }
                if (joined != null) {
                    joined.addInput(value);
                }
            }
            ValueNode result = joined == null ? first : joined;
            local.put(key, result);
            return result;
        }

        private ValuePhiNode newPhi(AbstractMergeNode merge) {
            ValuePhiNode result = get.graph().addWithoutUnique(new ValuePhiNode(get.stamp(NodeView.DEFAULT).unrestricted(), merge));
            allocated.add(result);
            return result;
        }

        void discard() {
            // No provisional phi or proxy has been published to graph consumers or the cache.
            for (ValueNode node : allocated) {
                node.clearInputs();
            }
            for (ValueNode node : allocated) {
                node.safeDelete();
            }
        }
    }
}
