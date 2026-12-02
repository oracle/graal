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

import com.oracle.svm.core.graal.code.SubstrateLIRGenerator;
import jdk.graal.compiler.nodes.spi.LIRLowerable;

import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.nodeinfo.NodeCycles;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodes.NamedLocationIdentity;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.memory.AbstractMemoryCheckpoint;
import jdk.graal.compiler.nodes.memory.MemoryAccess;
import jdk.graal.compiler.nodes.memory.MemoryKill;
import jdk.graal.compiler.nodes.memory.SingleMemoryKill;
import jdk.graal.compiler.nodes.spi.NodeLIRBuilderTool;
import jdk.vm.ci.meta.JavaKind;
import org.graalvm.word.impl.Word;

/**
 * A node implementing raw copying of memory using vectorized platform-specific stubs.
 * {@link #source} and {@link #target} are the addresses of the start of the data to be copied and
 * the start of the destination region, respectively. {@link #length} is the number of elements of
 * size {@link #elementByteSize} to be copied.
 *
 * This node does not perform any type checks nor insert barriers (see
 * {@link RawObjectMemCopyNode} for a version with barriers).
 * However, it guarantees to always use the largest-possible data type for each individual read and
 * write operation (see AMD64RawMemCopyOp and AArch64RawMemCopyOp). This happens regardless of the
 * {@link #elementByteSize} that is specified, e.g.:
 * <ul>
 * <li>Copying 60 bytes may be split into 4 operations that copy 32, 16, 8, and 4 bytes. However, it
 * is guaranteed that no operation will copy less than 4 bytes.</li>
 * <li>Copying 15 bytes may be split into 4 operations that copy 8, 4, 2, and 1 bytes.</li>
 * </ul>
 *
 * See the target-specific operations for information on how they use the
 * {@link #runtimeCheckedCPUFeature}.
 *
 * @see RawObjectMemCopyNode
 */
@NodeInfo(size = SIZE_256, cycles = NodeCycles.CYCLES_UNKNOWN, allowedUsageTypes = {Memory})
public class RawMemCopyNode extends AbstractMemoryCheckpoint implements LIRLowerable, MemoryAccess, SingleMemoryKill {

    public static final NodeClass<RawMemCopyNode> TYPE = NodeClass.create(RawMemCopyNode.class);
    private final boolean disjoint;
    private final int elementByteSize;
    private @Input ValueNode source;
    private @Input ValueNode target;
    private @Input ValueNode length;
    private @OptionalInput(Memory) MemoryKill lastLocationAccess;
    private LocationIdentity locationIdentity;
    private final Enum<?> runtimeCheckedCPUFeature;

    public RawMemCopyNode(@ConstantNodeParameter JavaKind elementKind, @ConstantNodeParameter boolean disjoint, ValueNode source, ValueNode target, ValueNode length) {
        this(elementKind, disjoint, source, target, length, NamedLocationIdentity.getArrayLocation(elementKind), null);
    }

    public RawMemCopyNode(@ConstantNodeParameter JavaKind elementKind, @ConstantNodeParameter boolean disjoint, ValueNode source, ValueNode target, ValueNode length, LocationIdentity identity) {
        this(elementKind, disjoint, source, target, length, identity, null);
    }

    public RawMemCopyNode(@ConstantNodeParameter JavaKind elementKind, @ConstantNodeParameter boolean disjoint, ValueNode source, ValueNode target, ValueNode length,
                    Enum<?> runtimeCheckedCPUFeature) {
        this(elementKind, disjoint, source, target, length, NamedLocationIdentity.getArrayLocation(elementKind), runtimeCheckedCPUFeature);
    }

    public RawMemCopyNode(@ConstantNodeParameter JavaKind elementKind, @ConstantNodeParameter boolean disjoint, ValueNode source, ValueNode target, ValueNode length, LocationIdentity identity,
                    Enum<?> runtimeCheckedCPUFeature) {

        this(disjoint, elementKind.getByteCount(), source, target, length, identity, runtimeCheckedCPUFeature);
        assert elementKind.isPrimitive() : "this node can only deal with primitive types";
    }

    protected RawMemCopyNode(@ConstantNodeParameter boolean disjoint, @ConstantNodeParameter int elementByteSize, ValueNode source, ValueNode target,
                    ValueNode length, LocationIdentity identity,
                    Enum<?> runtimeCheckedCPUFeature) {
        super(TYPE, StampFactory.forVoid());
        this.disjoint = disjoint;
        this.elementByteSize = elementByteSize;
        this.source = source;
        this.target = target;
        this.length = length;
        this.lastLocationAccess = null;
        this.locationIdentity = identity;
        this.runtimeCheckedCPUFeature = runtimeCheckedCPUFeature;
    }

    @Override
    public void generate(NodeLIRBuilderTool builder) {
        SubstrateLIRGenerator lirGenerator = (SubstrateLIRGenerator) builder.getLIRGeneratorTool();
        lirGenerator.emitRawCopy(disjoint, elementByteSize, builder.operand(source), builder.operand(target), builder.operand(length), runtimeCheckedCPUFeature);
    }

    @NodeIntrinsic
    public static native void copyRawMemory(@ConstantNodeParameter JavaKind elementKind, @ConstantNodeParameter boolean disjoint, Word source, Word target, Word length);

    @NodeIntrinsic
    public static native void copyRawMemory(@ConstantNodeParameter JavaKind elementKind, @ConstantNodeParameter boolean disjoint, Word source, Word target, Word length,
                    @ConstantNodeParameter Enum<?> runtimeCheckedCPUFeature);

    @Override
    public LocationIdentity getKilledLocationIdentity() {
        return locationIdentity;
    }

    @Override
    public LocationIdentity getLocationIdentity() {
        return locationIdentity;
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
}
