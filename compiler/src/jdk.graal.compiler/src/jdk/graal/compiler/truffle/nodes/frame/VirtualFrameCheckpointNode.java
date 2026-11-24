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

import static jdk.graal.compiler.nodeinfo.NodeCycles.CYCLES_0;
import static jdk.graal.compiler.nodeinfo.NodeSize.SIZE_0;

import java.util.Arrays;

import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.graph.IterableNodeType;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.graph.NodeInputList;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.spi.Virtualizable;
import jdk.graal.compiler.nodes.spi.VirtualizerTool;
import jdk.graal.compiler.nodes.virtual.VirtualObjectNode;
import jdk.vm.ci.meta.JavaKind;

/**
 * The dirty part of a decoder virtual frame at a fixed control point. Entries are graph inputs
 * (not just decoder references): they survive canonicalization and reach PEA, which owns the
 * mappings at safepoints. No physical store or load is generated for the checkpoint.
 */
@NodeInfo(cycles = CYCLES_0, size = SIZE_0)
public final class VirtualFrameCheckpointNode extends VirtualFrameAccessorNode implements Virtualizable, IterableNodeType {
    public static final NodeClass<VirtualFrameCheckpointNode> TYPE = NodeClass.create(VirtualFrameCheckpointNode.class);

    @Input private NodeInputList<ValueNode> values;
    private int[] slots;
    private int[] tags;

    public VirtualFrameCheckpointNode(VirtualFrameSetNode set) {
        super(TYPE, StampFactory.forVoid(), set.getFrame(), set.getFrameSlotIndex(), set.getAccessTag(), VirtualFrameAccessType.Indexed, VirtualFrameAccessFlags.NON_STATIC_UPDATE);
        values = new NodeInputList<>(this, new ValueNode[]{set.storedValue()});
        slots = new int[]{frameSlotIndex};
        tags = new int[]{accessTag};
    }

    boolean absorb(VirtualFrameSetNode set) {
        return absorb(set.getFrameSlotIndex(), set.getAccessTag(), set.storedValue());
    }

    boolean absorb(VirtualFrameCheckpointNode next) {
        if (values.size() + next.values.size() > 32) {
            return false;
        }
        for (int i = 0; i < next.values.size(); i++) {
            boolean added = absorb(next.slots[i], next.tags[i], next.values.get(i));
            assert added;
        }
        return true;
    }

    private boolean absorb(int slot, int tag, ValueNode value) {
        for (int i = values.size() - 1; i >= 0; i--) {
            if (slots[i] == slot) {
                // A primitive write does not erase the object lane. Preserve cross-tag updates.
                if (tags[i] == tag) {
                    values.set(i, value);
                    return true;
                }
                break;
            }
        }
        if (values.size() == 32) {
            return false;
        }
        int i = values.size();
        slots = Arrays.copyOf(slots, i + 1);
        tags = Arrays.copyOf(tags, i + 1);
        slots[i] = slot;
        tags[i] = tag;
        values.add(value);
        return true;
    }

    @Override
    public void virtualize(VirtualizerTool tool) {
        if (tool.getAlias(frame.getTagArray(type)) instanceof VirtualObjectNode tagArray &&
                        tool.getAlias(frame.getObjectArray(type)) instanceof VirtualObjectNode objects &&
                        tool.getAlias(frame.getPrimitiveArray(type)) instanceof VirtualObjectNode primitives) {
            for (int i = 0; i < values.size(); i++) {
                ValueNode value = values.get(i);
                boolean object = value.getStackKind() == JavaKind.Object;
                tool.setVirtualEntry(tagArray, slots[i], getConstant(tags[i]));
                if (!tool.setVirtualEntry(object ? objects : primitives, slots[i], value, object ? JavaKind.Object : JavaKind.Long, -1)) {
                    insertDeoptimization(tool);
                    return;
                }
                if (object) {
                    tool.setVirtualEntry(primitives, slots[i], ConstantNode.defaultForKind(JavaKind.Long, graph()), JavaKind.Long, -1);
                }
            }
            tool.delete();
        } else {
            insertDeoptimization(tool);
        }
    }

    @Override
    public <S> void updateVerificationState(VirtualFrameVerificationStateUpdater<S> updater, S state) {
        for (int i = 0; i < values.size(); i++) {
            updater.set(state, slots[i], (byte) tags[i]);
        }
    }
}
