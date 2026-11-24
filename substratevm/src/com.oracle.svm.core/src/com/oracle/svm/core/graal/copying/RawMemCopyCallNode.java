/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.copying;

import static jdk.graal.compiler.nodeinfo.InputType.Memory;
import static jdk.graal.compiler.nodeinfo.NodeCycles.CYCLES_UNKNOWN;
import static jdk.graal.compiler.nodeinfo.NodeSize.SIZE_UNKNOWN;

import java.util.Arrays;

import org.graalvm.word.LocationIdentity;

import jdk.graal.compiler.core.common.spi.ForeignCallDescriptor;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.nodeinfo.InputType;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.GetObjectAddressNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.extended.ForeignCallNode;
import jdk.graal.compiler.nodes.memory.AbstractMemoryCheckpoint;
import jdk.graal.compiler.nodes.memory.MemoryAccess;
import jdk.graal.compiler.nodes.memory.MemoryKill;
import jdk.graal.compiler.nodes.memory.SingleMemoryKill;
import jdk.graal.compiler.nodes.memory.address.OffsetAddressNode;
import jdk.graal.compiler.nodes.spi.Canonicalizable;
import jdk.graal.compiler.nodes.spi.CanonicalizerTool;
import jdk.graal.compiler.nodes.spi.Lowerable;
import jdk.graal.compiler.nodes.spi.LoweringTool;

/**
 * Emits a call that copies raw memory between Java objects using vectorized platform-specific
 * stubs. Both {@link #src} and {@link #dest} must be non-null.
 *
 * Primitive copies pass raw addresses and a byte count. Reference copies pass the base objects,
 * offsets, and reference count so that {@link RawObjectMemCopyNode} can insert range barriers.
 * Callers perform any required array store checks.
 */
@NodeInfo(allowedUsageTypes = {Memory}, cycles = CYCLES_UNKNOWN, size = SIZE_UNKNOWN)
public final class RawMemCopyCallNode extends AbstractMemoryCheckpoint implements Lowerable, SingleMemoryKill, MemoryAccess, Canonicalizable {
    public static final NodeClass<RawMemCopyCallNode> TYPE = NodeClass.create(RawMemCopyCallNode.class);

    @Input protected ValueNode src;
    @Input protected ValueNode srcOffset;
    @Input protected ValueNode dest;
    @Input protected ValueNode destOffset;
    @Input protected ValueNode size;

    @OptionalInput(Memory) MemoryKill lastLocationAccess;

    private final LocationIdentity locationIdentity;
    private final LocationIdentity killedLocationIdentity;
    private boolean disjoint;
    private final boolean isObject;

    public RawMemCopyCallNode(ValueNode src, ValueNode srcOffset, ValueNode dest, ValueNode destOffset, ValueNode size,
                    LocationIdentity locationIdentity, LocationIdentity killedLocationIdentity, boolean disjoint, boolean isObject) {
        super(TYPE, StampFactory.forVoid());
        this.src = src;
        this.srcOffset = srcOffset;
        this.dest = dest;
        this.destOffset = destOffset;
        this.size = size;

        this.locationIdentity = locationIdentity;
        this.killedLocationIdentity = killedLocationIdentity;
        this.disjoint = disjoint;
        this.isObject = isObject;
    }

    public ValueNode getSource() {
        return src;
    }

    public ValueNode getSourceOffset() {
        return srcOffset;
    }

    public ValueNode getDestination() {
        return dest;
    }

    public ValueNode getDestinationOffset() {
        return destOffset;
    }

    public ValueNode getSize() {
        return size;
    }

    public boolean isDisjoint() {
        return disjoint;
    }

    public boolean isObject() {
        return isObject;
    }

    @Override
    public MemoryKill getLastLocationAccess() {
        return lastLocationAccess;
    }

    @Override
    public void setLastLocationAccess(MemoryKill lla) {
        updateUsagesInterface(lastLocationAccess, lla);
        lastLocationAccess = lla;
    }

    @Override
    public LocationIdentity getLocationIdentity() {
        return locationIdentity;
    }

    @Override
    public LocationIdentity getKilledLocationIdentity() {
        return killedLocationIdentity;
    }

    @Override
    public boolean hasSideEffect() {
        return !killedLocationIdentity.isInit();
    }

    @Override
    public Node canonical(CanonicalizerTool tool) {
        if (getSize().isConstant() && getSize().asConstant().isDefaultForKind()) {
            if (lastLocationAccess != null) {
                replaceAtUsages(lastLocationAccess.asNode(), InputType.Memory);
            }
            return null;
        }
        return this;
    }

    @Override
    public void lower(LoweringTool tool) {
        if (graph().getGuardsStage().areFrameStatesAtDeopts()) {
            StructuredGraph graph = graph();
            final ForeignCallNode call;
            if (isObject()) {
                ForeignCallDescriptor desc = RawMemCopyForeignCalls.lookupRawObjectMemCopyDescriptor(isDisjoint(), getKilledLocationIdentity());
                assert desc != null : "no descriptor for rawmemcopy, disjoint " + isDisjoint() + ", object";
                call = graph.add(new ForeignCallNode(desc, getSource(), getSourceOffset(), getDestination(), getDestinationOffset(), getSize()));
            } else {
                ForeignCallDescriptor desc = RawMemCopyForeignCalls.lookupPrimitiveRawMemCopyDescriptor(isDisjoint(), getKilledLocationIdentity());
                assert desc != null : "no descriptor for rawmemcopy, disjoint " + isDisjoint() + ", primitive";
                ValueNode srcAddr = computeBase(getSource(), getSourceOffset());
                ValueNode destAddr = computeBase(getDestination(), getDestinationOffset());
                call = graph.add(new ForeignCallNode(desc, srcAddr, destAddr, getSize()));
            }

            LocationIdentity[] callKills = call.getKilledLocationIdentities();
            assert callKills.length == 1 && callKills[0].equals(getKilledLocationIdentity()) : String.format("%s: should kill %s, unexpected kills: %s", call, getKilledLocationIdentity(),
                            Arrays.toString(callKills));
            graph.replaceFixedWithFixed(this, call);
        }
    }

    private ValueNode computeBase(ValueNode base, ValueNode offset) {
        FixedWithNextNode basePtr = graph().add(new GetObjectAddressNode(base));
        graph().addBeforeFixed(this, basePtr);
        return graph().unique(new OffsetAddressNode(basePtr, offset));
    }
}
