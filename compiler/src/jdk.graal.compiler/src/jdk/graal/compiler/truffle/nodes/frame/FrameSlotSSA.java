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
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.truffle.TruffleCompilerOptions;
import jdk.graal.compiler.util.EconomicHashMap;
import jdk.vm.ci.meta.JavaKind;

/**
 * Finds the SSA value of an indexed, non-static virtual-frame slot at a read. Each instance
 * belongs to one decoder graph. Rather than maintaining a slot table for every decoder path,
 * a query walks backward along fixed control flow from the read, looking for a store to the
 * same frame and slot with the required tag and representation. A copy or swap redirects the
 * query to the source slot. A clear kills the previous definition.
 * <p>
 * During decoding, ordinary merges reported to {@link #close} have all their inputs. For example,
 * after a diamond whose arms store {@code x} and {@code y}, a read can use {@code phi(x, y)};
 * if both arms store the same value node, it can use that node directly. A merge with one
 * predecessor <em>so far</em> does not establish that the value from that path dominates the
 * read. For the first version of a merge-explosion key, the decoder can commit to keeping the
 * current entry separate instead: if a later edge reaches that key, it decodes a second, generic
 * version rather than adding the edge to the specialized one. All other open merges stop the
 * search. Across first-entry merges only constants (including boxed Boolean singletons) are
 * forwarded; a dynamic value may need a loop-exit proxy that cannot be placed until reconstruction.
 * <p>
 * After loop reconstruction, {@link #finish} can also follow backedges and construct loop-exit
 * proxies. Both searches are best effort: an unknown effect, incompatible store or exhausted
 * search budget can leave the read for escape analysis. Forwarding replaces reads, not stores
 * or deoptimization frame states.
 */
public final class FrameSlotSSA implements DecodedFrameState {
    // Across 10 sampled HotSpot compilations, maxima were 20 early steps, 1,963 query visits and depth 19.
    // Limit work on the synchronous path before the consumer is decoded.
    private static final int MAX_EARLY_STEPS = 64;
    // A single query shares its work budget across all predecessor paths.
    private static final int MAX_QUERY_STEPS = 8192;
    // Bound compiler stack use at nested merges and loop exits, not guest loop iterations.
    private static final int MAX_QUERY_DEPTH = 128;
    // Over n deep queries, failed searches visit at most MAX_QUERY_STEPS + n * MISS_STEPS_PER_QUERY
    // nodes per phase. Successful proofs keep their allowance for subsequent queries.
    private static final int MISS_STEPS_PER_QUERY = 128;
    private int missBudget = MAX_QUERY_STEPS;

    private final Map<AbstractMergeNode, Boolean> closed = new EconomicHashMap<>();
    private final Map<EdgeSlot, ValueNode> closedSlots = new EconomicHashMap<>();
    // Only first versions of MERGE_EXPLODE keys. TRUE means another edge must use a new version.
    private final Map<AbstractMergeNode, Boolean> firstEntries = new EconomicHashMap<>();
    private final Trace trace;

    private static final class Trace {
        final Map<String, Integer> reasons = new EconomicHashMap<>();
        int early;
        int earlyConstants;
        int delayed;
        int kept;
        int phi;
        int proxy;
    }

    private FrameSlotSSA(boolean tracing) {
        trace = tracing ? new Trace() : null;
    }

    /**
     * Creates per-graph forwarding state if forwarding is enabled for this compilation.
     *
     * @param compilerOptions Truffle compiler options of the engine compiling the graph
     * @return a fresh instance, or {@code null} when forwarding is disabled; enabling tracing
     *         alone does not enable forwarding
     */
    public static FrameSlotSSA create(OptionValues compilerOptions) {
        return TruffleCompilerOptions.FrameSlotForwarding.getValue(compilerOptions) ? new FrameSlotSSA(TruffleCompilerOptions.TraceFrameSlotForwarding.getValue(compilerOptions)) : null;
    }

    /**
     * Records that every incoming edge of an ordinary encoded merge has been decoded. Call when
     * the decoder processes the merge of a diamond, not when it first processes either arm.
     * Do not report a loop header or a synthetic merge that can still receive another edge.
     *
     * @param merge the merge whose incoming edges are final
     */
    @Override
    public void close(AbstractMergeNode merge) {
        closed.put(merge, Boolean.TRUE);
    }

    /** Registers the only version of this explosion key that the decoder permits us to seal. */
    @Override
    public void registerFirstEntry(AbstractMergeNode merge) {
        firstEntries.put(merge, Boolean.FALSE);
    }

    /** Once a second edge is accepted this merge can no longer be specialized for its entry. */
    @Override
    public boolean canReuse(AbstractMergeNode merge) {
        return firstEntries.remove(merge) != Boolean.TRUE;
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

    /**
     * Queries the result of a single-node intrinsic before the decoder publishes it. For example,
     * in {@code setInt(0, x); getInt(0)}, a matching getter can publish {@code x} directly,
     * whether or not it is a constant. A query across a closed merge may add a phi to the graph.
     * For a boxed constant Boolean the query may insert a new box immediately before the getter
     * to avoid transporting a nonconstant SSA node across a future loop exit. The caller removes
     * the getter on success.
     *
     * @param result the fixed result just appended by the intrinsic
     * @return the value to publish, or {@code null} to leave the original result in place
     */
    @Override
    public ValueNode duringDecode(FixedWithNextNode result) {
        if (result instanceof VirtualFrameGetNode get && eligible(get)) {
            int slot = get.getFrameSlotIndex();
            Node node = get.predecessor();
            ArrayList<AbstractMergeNode> toSeal = null;
            for (int depth = 0; depth < MAX_EARLY_STEPS && node != null; depth++, node = node.predecessor()) {
                if (node instanceof VirtualFrameAccessorNode access) {
                    if (sameSpace(access, get)) {
                        if (access instanceof VirtualFrameSetNode set && set.getFrameSlotIndex() == slot) {
                            if (matches(set, get)) {
                                ValueNode value = set.storedValue();
                                if (toSeal != null) {
                                    // Loop exits have not been reconstructed yet. Do not introduce
                                    // a nonconstant value dependency that would require a proxy.
                                    if (!value.isConstant()) {
                                        if (value instanceof BoxNode box && box.getBoxingKind() == JavaKind.Boolean && box.getValue().isConstant() && box.getLastLocationAccess() == null) {
                                            // Boolean.valueOf selects a singleton. Recreate that
                                            // pure operation here using just its constant input.
                                            BoxNode localBox = (BoxNode) box.copyWithInputs();
                                            get.graph().addBeforeFixed(get, localBox);
                                            value = localBox;
                                        } else {
                                            break;
                                        }
                                    }
                                    for (AbstractMergeNode merge : toSeal) {
                                        firstEntries.put(merge, Boolean.TRUE);
                                    }
                                }
                                if (trace != null) {
                                    trace.early++;
                                    if (value.isConstant()) {
                                        trace.earlyConstants++;
                                    }
                                }
                                return value;
                            }
                            break;
                        }
                        slot = inputSlot(access, slot);
                        if (slot < 0) {
                            break;
                        }
                    }
                } else if (node instanceof AbstractMergeNode merge && firstEntries.containsKey(merge)) {
                    assert merge.forwardEndCount() == 1;
                    if (toSeal == null) {
                        toSeal = new ArrayList<>();
                    }
                    toSeal.add(merge);
                    node = merge.forwardEndAt(0);
                } else if (node instanceof AbstractMergeNode merge && closed.containsKey(merge) && toSeal == null) {
                    Query query = new Query(get, false, closedSlots, closed);
                    ValueNode value = query.merged(merge, slot, 0);
                    if (value != null) {
                        closedSlots.putAll(query.local);
                        if (trace != null) {
                            trace.early++;
                            if (value.isConstant()) {
                                trace.earlyConstants++;
                            }
                        }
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

    /**
     * Replaces provable reads in the completed graph, including getters decoded directly from
     * an encoding. For example, if a loop starts with {@code x} and stores {@code next} on its
     * backedge, a read in the loop can use a header phi with inputs {@code x} and {@code next}.
     * This replacement is visible to later phases, not to earlier decoder decisions.
     *
     * @param graph this decoder's graph after all predecessors and loop exits are known
     */
    @Override
    public void finish(StructuredGraph graph) {
        if (trace == null && graph.getNodes(VirtualFrameGetNode.TYPE).isEmpty()) {
            return;
        }
        // Cleanup searches the completed graph. Start it with a fresh allowance.
        missBudget = MAX_QUERY_STEPS;
        var frames = new EconomicHashMap<NewFrameNode, Boolean>();
        var cache = new EconomicHashMap<EdgeSlot, ValueNode>();
        for (VirtualFrameGetNode get : graph.getNodes(VirtualFrameGetNode.TYPE)) {
            if (!eligible(get)) {
                if (trace != null) {
                    trace.kept++;
                    trace.reasons.merge("ineligible", 1, Integer::sum);
                }
                continue;
            }
            boolean privateFrame = frames.computeIfAbsent(get.getFrame(), FrameSlotSSA::confined);
            Query query = new Query(get, privateFrame, cache, null);
            ValueNode value = query.after(get.predecessor(), get.getFrameSlotIndex(), 0);
            if (value == null) {
                query.discard();
                if (trace != null) {
                    trace.kept++;
                    trace.reasons.merge(query.stop, 1, Integer::sum);
                }
            } else {
                cache.putAll(query.local);
                graph.replaceFixedWithFloating(get, value);
                if (trace != null) {
                    trace.delayed++;
                    if (value instanceof ValuePhiNode) {
                        trace.phi++;
                    } else if (value instanceof ValueProxyNode) {
                        trace.proxy++;
                    }
                }
            }
        }
        if (trace != null) {
            System.err.printf("FRAME_SSA early=%d sealed=%d phi=%d proxy=%d kept=%d reasons=%s earlyConstants=%d%n", trace.early, trace.delayed, trace.phi, trace.proxy, trace.kept, trace.reasons,
                            trace.earlyConstants);
        }
    }

    private record EdgeSlot(Node edge, NewFrameNode frame, int slot, int tag) {
    }

    private final class Query {
        final VirtualFrameGetNode get;
        final boolean privateFrame;
        final Map<EdgeSlot, ValueNode> cache;
        final Map<EdgeSlot, ValueNode> local = new EconomicHashMap<>();
        final ArrayList<ValueNode> allocated = new ArrayList<>();
        final Map<AbstractMergeNode, Boolean> closed;
        String stop = "no-store";
        int remaining;

        Query(VirtualFrameGetNode get, boolean privateFrame, Map<EdgeSlot, ValueNode> cache, Map<AbstractMergeNode, Boolean> closed) {
            missBudget = Math.min(MAX_QUERY_STEPS, missBudget + MISS_STEPS_PER_QUERY);
            remaining = missBudget;
            this.closed = closed;
            this.get = get;
            this.privateFrame = privateFrame;
            this.cache = cache;
        }

        ValueNode after(Node node, int slot, int depth) {
            while (node != null && remaining > 0 && depth < MAX_QUERY_DEPTH) {
                remaining--;
                if (node instanceof VirtualFrameAccessorNode access) {
                    if (sameSpace(access, get)) {
                        if (access instanceof VirtualFrameSetNode set && set.getFrameSlotIndex() == slot) {
                            if (matches(set, get)) {
                                return set.storedValue();
                            }
                            if (trace != null) {
                                stop = "tag/representation";
                            }
                            return null;
                        }
                        slot = inputSlot(access, slot);
                        if (slot < 0) {
                            if (trace != null) {
                                stop = "clear/overwrite";
                            }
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
                    if (trace != null) {
                        stop = node.getNodeClass().shortName();
                    }
                    return null;
                }
                node = node.predecessor();
            }
            if (trace != null) {
                stop = node == null ? "no-store" : "budget";
            }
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
            // Charge only the visits actually spent on this failed query.
            missBudget = remaining;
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
