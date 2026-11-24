/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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
import static jdk.graal.compiler.nodeinfo.NodeSize.SIZE_256;

import org.graalvm.word.LocationIdentity;

import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.graph.Node.NodeIntrinsicFactory;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.nodeinfo.NodeCycles;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.FixedNode;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.NamedLocationIdentity;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.MulNode;
import jdk.graal.compiler.nodes.extended.ArrayRangeWrite;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.memory.FixedAccessNode;
import jdk.graal.compiler.nodes.memory.MemoryAccess;
import jdk.graal.compiler.nodes.memory.SingleMemoryKill;
import jdk.graal.compiler.nodes.memory.address.AddressNode;
import jdk.graal.compiler.nodes.memory.address.OffsetAddressNode;
import jdk.graal.compiler.nodes.spi.Lowerable;
import jdk.graal.compiler.nodes.spi.LoweringTool;
import jdk.graal.compiler.phases.common.WriteBarrierAdditionPhase;
import jdk.vm.ci.meta.JavaKind;

/**
 * A node implementing raw copying of objects using vectorized platform-specific stubs. In essence,
 * this is a wrapper around {@link RawMemCopyNode}, which ensures that the right barriers are
 * emitted. After {@link WriteBarrierAdditionPhase}, this is node is lowered to a
 * {@link RawMemCopyNode}.
 *
 * We could have made {@link RawMemCopyNode} an {@link FixedAccessNode}, but that would keep the
 * {@linkplain #getAddress() address} input alive, which is potentially unused after the barriers
 * have been created. Also, {@link RawObjectMemCopyNode} has stricter requirement regarding the
 * source and destination inputs (both must be an {@link OffsetAddressNode} with the base pointing
 * to the object start). Thus, creating a wrapper node is the cleaner and less intrusive change. See
 * also {@link #createObjectRawMemCopyNode}.
 *
 * @see RawMemCopyNode
 */
@NodeIntrinsicFactory
@NodeInfo(size = SIZE_256, cycles = NodeCycles.CYCLES_UNKNOWN, allowedUsageTypes = {Memory})
public class RawObjectMemCopyNode extends FixedAccessNode implements ArrayRangeWrite, MemoryAccess, SingleMemoryKill, Lowerable {

    public static final NodeClass<RawObjectMemCopyNode> TYPE = NodeClass.create(RawObjectMemCopyNode.class);

    private final boolean disjoint;
    private final int elementByteSize;
    private final int elementStride;
    @Input private ValueNode source;
    @Input private ValueNode target;
    @Input private ValueNode length;
    private final Enum<?> runtimeCheckedCPUFeature;

    public static boolean intrinsify(GraphBuilderContext b, boolean disjoint, ValueNode src, ValueNode srcOffset, ValueNode dest, ValueNode destOffset, ValueNode length) {
        return intrinsify(b, disjoint, src, srcOffset, dest, destOffset, length, null);
    }

    public static boolean intrinsify(GraphBuilderContext b, boolean disjoint, ValueNode src, ValueNode srcOffset, ValueNode dest, ValueNode destOffset, ValueNode length,
                    Enum<?> runtimeCheckCPUFeature) {
        return createObjectRawMemCopyNode(b, disjoint, src, srcOffset, dest, destOffset, length, runtimeCheckCPUFeature);
    }

    private static boolean createObjectRawMemCopyNode(GraphBuilderContext b, boolean disjoint, ValueNode src, ValueNode srcOffset, ValueNode dest, ValueNode destOffset, ValueNode length,
                    Enum<?> runtimeCheckCPUFeature) {
        var source = new OffsetAddressNode(src, srcOffset);
        var target = new OffsetAddressNode(dest, destOffset);
        int arrayIndexScale = b.getMetaAccess().getArrayIndexScale(JavaKind.Object);
        final AddressNode writeStartAddress;
        final int elementStride;
        if (disjoint) {
            /* Copy from front to back. */
            elementStride = arrayIndexScale;
            writeStartAddress = target;
        } else {
            /* Copy from back to front. */
            elementStride = -arrayIndexScale;
            var offset = MulNode.create(length, ConstantNode.forLong(arrayIndexScale), NodeView.DEFAULT);
            writeStartAddress = new OffsetAddressNode(target, offset);
        }
        b.add(new RawObjectMemCopyNode(disjoint, arrayIndexScale, elementStride, writeStartAddress, source, target, length, NamedLocationIdentity.getArrayLocation(JavaKind.Object),
                        runtimeCheckCPUFeature));
        return true;
    }

    protected RawObjectMemCopyNode(boolean disjoint, int elementByteSize, int elementStride, AddressNode writeStartAddress, ValueNode source, ValueNode target, ValueNode length,
                    LocationIdentity identity, Enum<?> runtimeCheckedCPUFeature) {
        super(TYPE, writeStartAddress, identity, StampFactory.forVoid());
        this.disjoint = disjoint;
        this.elementByteSize = elementByteSize;
        this.elementStride = elementStride;
        this.source = source;
        this.target = target;
        this.length = length;
        this.runtimeCheckedCPUFeature = runtimeCheckedCPUFeature;
    }

    @Override
    public void lower(LoweringTool tool) {
        if (tool.getLoweringStage() == LoweringTool.StandardLoweringStage.LOW_TIER) {
            /*
             * Lower only after barriers have been emitted. Since the loop is implemented in
             * assembly and does not contain safepoints, we don't need any barriers in the loop.
             */
            var rawCopy = graph().add(new RawMemCopyNode(disjoint, elementByteSize, source, target, length, getLocationIdentity(), runtimeCheckedCPUFeature));
            graph().replaceFixedWithFixed(this, rawCopy);
        }
    }

    @NodeIntrinsic
    public static native void copyRawObjects(@ConstantNodeParameter boolean disjoint, Object source, long sourceOffset, Object target, long targetOffset, long length);

    @Override
    public LocationIdentity getKilledLocationIdentity() {
        return getLocationIdentity();
    }

    @Override
    public ValueNode getLength() {
        return length;
    }

    @Override
    public boolean writesObjectArray() {
        return true;
    }

    @Override
    public boolean isInitialization() {
        return false;
    }

    @Override
    public int getElementStride() {
        return elementStride;
    }

    @Override
    public FixedNode preBarrierInsertionPosition() {
        return this;
    }

    @Override
    public FixedWithNextNode postBarrierInsertionPosition() {
        return this;
    }

    @Override
    public boolean canNullCheck() {
        return false;
    }
}
