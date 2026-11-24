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

import org.graalvm.collections.EconomicSet;

import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.nodes.AbstractMergeNode;
import jdk.graal.compiler.nodes.FixedNode;
import jdk.graal.compiler.nodes.FrameState;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.LoopExitNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.spi.NodeWithState;
import jdk.graal.compiler.nodes.util.GraphUtil;
import jdk.graal.compiler.nodes.virtual.VirtualObjectNode;
import jdk.graal.compiler.nodes.virtual.VirtualObjectState;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.truffle.TruffleCompilerOptions;
import jdk.graal.compiler.truffle.TruffleTierContext;
import jdk.vm.ci.meta.ConstantReflectionProvider;

/**
 * Replace a frame whose only executable uses are indexed setters with deoptimization metadata.
 * Run after frame access verification (including its fixups), before ordinary escape analysis.
 */
public final class FrameStateMappingPhase extends BasePhase<TruffleTierContext> {
    private record Site(FixedNode owner, FrameState state, List<VirtualFrameSetNode> backwards) {
    }

    private static final class Budget {
        private long remaining = 64 * 1024;

        boolean spend(long n) {
            remaining -= n;
            return remaining >= 0;
        }
    }

    @Override
    protected void run(StructuredGraph graph, TruffleTierContext context) {
        Budget budget = new Budget();
        int mapped = 0;
        int removed = 0;
        for (NewFrameNode frame : graph.getNodes(NewFrameNode.TYPE)) {
            if (budget.remaining < 0) {
                break;
            }
            int writes = tryMap(graph, frame, context.getConstantReflection(), budget);
            if (writes > 0) {
                mapped++;
                removed += writes;
            }
        }
        if (TruffleCompilerOptions.TraceOptimisticFrameVirtualization.getValue(context.compilerOptions)) {
            System.err.printf("FRAME_MAPPINGS frames=%d removedWrites=%d%n", mapped, removed);
        }
    }

    private static int tryMap(StructuredGraph graph, NewFrameNode frame, ConstantReflectionProvider reflection, Budget budget) {
        if (!frame.getIntrinsifyAccessors() || frame.isBytecodeOSRTransferTarget() || !frame.virtualFrame.hasExactlyOneUsage()) {
            return 0;
        }
        for (ValueNode array : frame.virtualFrameArrays) {
            if (array instanceof VirtualObjectNode && !array.hasExactlyOneUsage()) {
                return 0;
            }
        }
        List<VirtualFrameSetNode> writes = new ArrayList<>();
        List<FrameState> states = new ArrayList<>();
        EconomicSet<FrameState> affected = EconomicSet.create();
        for (Node use : frame.usages()) {
            if (!budget.spend(1)) {
                return 0;
            }
            if (use instanceof VirtualFrameSetNode set && set.getFrame() == frame && set.storedValue() != frame && !(set.storedValue() instanceof VirtualObjectNode) &&
                            set.getType() == VirtualFrameAccessType.Indexed && set.getAccessFlags() == VirtualFrameAccessFlags.NON_STATIC_UPDATE && !frame.isStatic(set.getFrameSlotIndex())) {
                writes.add(set);
            } else if (use instanceof FrameState fs && fs.values().contains(frame)) {
                if (affected.add(fs)) {
                    states.add(fs);
                }
            } else {
                return 0;
            }
        }
        if (writes.isEmpty()) {
            return 0;
        }
        List<Site> sites = new ArrayList<>();
        long cells = frame.virtualFrame.entryCount();
        for (ValueNode array : frame.virtualFrameArrays) {
            if (array instanceof VirtualObjectNode object) {
                cells += object.entryCount();
            }
        }
        for (int i = 0; i < states.size(); i++) {
            FrameState fs = states.get(i);
            for (Node use : fs.usages()) {
                if (!budget.spend(1)) {
                    return 0;
                }
                if (use instanceof FrameState inner && inner.outerFrameState() == fs) {
                    if (affected.add(inner)) {
                        states.add(inner);
                    }
                } else if (use instanceof FixedNode owner && owner instanceof NodeWithState) {
                    List<VirtualFrameSetNode> backwards = new ArrayList<>();
                    // No ordinary use can change this frame indirectly. Even an invoke is fine;
                    // what matters here is the exact history at the deoptimization point.
                    for (Node n = owner; n != frame;) {
                        if (n == null || n instanceof LoopBeginNode || n instanceof LoopExitNode || !budget.spend(1)) {
                            return 0;
                        }
                        if (n instanceof VirtualFrameSetNode set && set.getFrame() == frame) {
                            backwards.add(set);
                        }
                        if (n instanceof AbstractMergeNode merge) {
                            if (merge.forwardEndCount() != 1) {
                                return 0;
                            }
                            n = merge.forwardEndAt(0);
                        } else {
                            n = n.predecessor();
                        }
                    }
                    for (FrameState part = fs; part != null; part = part.outerFrameState()) {
                        if (!budget.spend(1L + part.values().size() + part.virtualObjectMappingCount()) || (part.values().contains(frame) && !budget.spend(cells + backwards.size()))) {
                            return 0;
                        }
                    }
                    sites.add(new Site(owner, fs, backwards));
                } else {
                    return 0;
                }
            }
        }

        // Nothing above this point mutates the graph. In particular, fallback retains ALL writes.
        for (Site site : sites) {
            Node user = site.owner;
            for (FrameState part = site.state; part != null && affected.contains(part); part = part.outerFrameState()) {
                FrameState unique = part;
                if (part.hasMoreThanOneUsage()) {
                    unique = part.duplicate();
                    user.replaceFirstInput(part, unique);
                }
                if (part.values().contains(frame)) {
                    map(graph, frame, reflection, site.backwards, unique);
                    unique.replaceAllInputs(frame, frame.virtualFrame);
                }
                user = unique;
            }
        }
        for (FrameState fs : states.reversed()) {
            if (fs.isAlive()) {
                GraphUtil.tryKillUnused(fs);
            }
        }
        for (VirtualFrameSetNode set : writes) {
            graph.removeFixed(set);
        }
        graph.removeFixed(frame);
        return writes.size();
    }

    private static void map(StructuredGraph graph, NewFrameNode frame, ConstantReflectionProvider reflection, List<VirtualFrameSetNode> backwards, FrameState fs) {
        int width = frame.getIndexedFrameSize();
        ValueNode[] objects = new ValueNode[width];
        ValueNode[] primitives = new ValueNode[width];
        ValueNode[] tags = new ValueNode[width];
        frame.initializeObjectAndTagEntries(reflection, objects, tags);
        for (VirtualFrameSetNode set : backwards.reversed()) {
            int slot = set.getFrameSlotIndex();
            tags[slot] = frame.smallIntConstants.get(set.getAccessTag());
            if (set.getAccessTag() == NewFrameNode.FrameSlotKindObjectTag) {
                objects[slot] = set.storedValue();
                primitives[slot] = null; // default long
            } else {
                primitives[slot] = set.storedValue();
            }
        }
        ValueNode[][] entries = {objects, primitives, tags};
        for (int i = 0; i < frame.virtualFrameArrays.size(); i++) {
            if (frame.virtualFrameArrays.get(i) instanceof VirtualObjectNode array) {
                fs.addVirtualObjectMapping(graph.addWithoutUnique(new VirtualObjectState(array, i < entries.length ? entries[i] : new ValueNode[array.entryCount()])));
            }
        }
        fs.addVirtualObjectMapping(graph.addWithoutUnique(new VirtualObjectState(frame.virtualFrame, frame.initialFrameEntries())));
    }
}
