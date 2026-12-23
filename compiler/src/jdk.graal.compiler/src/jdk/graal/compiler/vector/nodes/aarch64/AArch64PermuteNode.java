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

package jdk.graal.compiler.vector.nodes.aarch64;

import jdk.graal.compiler.asm.aarch64.AArch64ASIMDAssembler.ElementSize;
import jdk.graal.compiler.asm.aarch64.ASIMDKind;
import jdk.graal.compiler.core.common.LIRKind;
import jdk.graal.compiler.core.common.NumUtil;
import jdk.graal.compiler.core.common.type.AbstractObjectStamp;
import jdk.graal.compiler.core.common.type.PrimitiveStamp;
import jdk.graal.compiler.core.common.type.Stamp;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.lir.Variable;
import jdk.graal.compiler.lir.aarch64.AArch64PermuteOp;
import jdk.graal.compiler.lir.gen.LIRGeneratorTool;
import jdk.graal.compiler.nodeinfo.NodeCycles;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodeinfo.NodeSize;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.UnaryNode;
import jdk.graal.compiler.nodes.spi.CanonicalizerTool;
import jdk.graal.compiler.nodes.spi.LIRLowerable;
import jdk.graal.compiler.nodes.spi.NodeLIRBuilderTool;
import jdk.graal.compiler.vector.architecture.VectorArchitecture;
import jdk.graal.compiler.vector.nodes.simd.SimdConstant;
import jdk.graal.compiler.vector.nodes.simd.SimdPermuteNode;
import jdk.graal.compiler.vector.nodes.simd.SimdStamp;
import jdk.vm.ci.aarch64.AArch64Kind;
import jdk.vm.ci.code.CodeUtil;
import jdk.vm.ci.meta.AllocatableValue;
import jdk.vm.ci.meta.Constant;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.Value;

@NodeInfo(cycles = NodeCycles.CYCLES_2, size = NodeSize.SIZE_2)
public class AArch64PermuteNode extends UnaryNode implements LIRLowerable {
    public static final NodeClass<AArch64PermuteNode> TYPE = NodeClass.create(AArch64PermuteNode.class);

    protected int[] destinationMapping;
    private final int elementByteSize;

    protected AArch64PermuteNode(Stamp stamp, ValueNode value, int[] destinationMapping, int elementByteSize) {
        super(TYPE, stamp, value);

        this.elementByteSize = elementByteSize;
        this.destinationMapping = destinationMapping;
    }

    public static AArch64PermuteNode create(VectorArchitecture arch, Stamp pStamp, SimdPermuteNode permute) {
        assert pStamp instanceof SimdStamp : pStamp;
        ValueNode input = permute.getValue();
        int[] mapping = permute.getDestinationMapping();

        Stamp elementStamp = ((SimdStamp) input.stamp(NodeView.DEFAULT)).getComponent(0);
        assert (elementStamp instanceof PrimitiveStamp) || elementStamp instanceof AbstractObjectStamp : "Unsupported element stamp " + elementStamp;
        int elementByteSize = arch.getVectorStride(elementStamp);

        return new AArch64PermuteNode(pStamp, input, mapping, elementByteSize);
    }

    @Override
    public Node canonical(CanonicalizerTool tool, ValueNode forValue) {
        /*
         * Currently, this node is created after the last canonicalization round, so this shouldn't
         * be called.
         */
        return this;
    }

    /// Returns the input lane selected for `destinationLane`, in elements rather than bytes.
    public int sourceLane(int destinationLane) {
        return destinationMapping[destinationLane];
    }

    private SimdConstant generatePermuteMapping() {
        int mapLength = destinationMapping.length;
        byte[] byteMap = new byte[mapLength * elementByteSize];
        int mapIdx = 0;
        for (int idx : destinationMapping) {
            for (int byteOffset = 0; byteOffset < elementByteSize; byteOffset++) {
                int byteIndex;
                if (idx == -1) {
                    /* TBL produces zero for indices outside its 16-byte input table. */
                    byteIndex = 16;
                } else {
                    byteIndex = idx * elementByteSize + byteOffset;
                    GraalError.guarantee(byteIndex >= 0 && byteIndex < 16, "unexpected byte index %d", byteIndex);
                }
                byteMap[mapIdx++] = NumUtil.safeToByte(byteIndex);
            }
        }

        Constant[] constants = new Constant[byteMap.length];
        for (int i = 0; i < byteMap.length; i++) {
            constants[i] = JavaConstant.forByte(byteMap[i]);
        }

        return new SimdConstant(constants);
    }

    @Override
    public void generate(NodeLIRBuilderTool gen) {
        LIRGeneratorTool tool = gen.getLIRGeneratorTool();
        Value input = gen.operand(value);
        Variable result = tool.newVariable(tool.getLIRKind(stamp(NodeView.DEFAULT)));
        if (hasMatchingVectorWidth(input) &&
                        (tryEmitCyclicPermute(tool, result, input) || tryEmitUnzip(tool, result, input) || tryEmitDuplicatedLanes(tool, result, input))) {
            gen.setResult(this, result);
            return;
        }

        SimdConstant simdConstant = generatePermuteMapping();
        LIRKind constantKind = LIRKind.value(ASIMDKind.getASIMDKind(AArch64Kind.BYTE, simdConstant.getVectorLength()));
        Value permuteMapping = tool.emitConstant(constantKind, simdConstant);
        tool.append(new AArch64PermuteOp.ASIMDBinaryOp(AArch64PermuteOp.TBL, result, tool.asAllocatable(input), tool.asAllocatable(permuteMapping)));
        gen.setResult(this, result);
    }

    /// Whether the mapping covers the entire 64- or 128-bit input vector.
    private boolean hasMatchingVectorWidth(Value input) {
        int bytes = destinationMapping.length * elementByteSize;
        return (bytes == 8 || bytes == 16) && input.getPlatformKind().getSizeInBytes() == bytes;
    }

    /// Matches non-identity rotations of the whole lane sequence: start at any nonzero lane and
    /// take every lane in order, wrapping from the last lane back to the first. For input
    /// `[a, b, c, d]`, the only matches are:
    ///
    /// - Start at lane 1: `[b, c, d, a]`.
    /// - Start at lane 2: `[c, d, a, b]`.
    /// - Start at lane 3: `[d, a, b, c]`.
    ///
    /// Swapping adjacent pairs (`[b, a, d, c]`) is not a rotation.
    ///
    /// Using the input for both operands of `EXT` makes the byte slice wrap at the vector boundary.
    /// The byte offset is the first source lane index times the element size in bytes. For four
    /// 32-bit lanes, lane 3 starts at byte offset `3 * 4 = 12`: `ext vD.16b, vA.16b, vA.16b, #12`.
    private boolean tryEmitCyclicPermute(LIRGeneratorTool tool, Variable result, Value input) {
        assert hasMatchingVectorWidth(input) : input;
        int length = destinationMapping.length;
        int first = destinationMapping[0];
        if (first <= 0 || first >= length) {
            return false;
        }
        for (int i = 1; i < length; i++) {
            if (destinationMapping[i] != (first + i) % length) {
                return false;
            }
        }
        AllocatableValue src = tool.asAllocatable(input);
        tool.append(new AArch64PermuteOp.ExtractOp(result, src, src, first * elementByteSize));
        return true;
    }

    /// Matches shuffles that select every other lane and repeat the entire selection. With input
    /// `[a, b, c, d]` as both operands:
    ///
    /// - `UZP1` repeats the sequence of even-indexed lanes: `[a, c, a, c]`.
    /// - `UZP2` repeats the sequence of odd-indexed lanes: `[b, d, b, d]`.
    ///
    /// With only two lanes, the results are `[a, a]` and `[b, b]`, respectively. Each instruction
    /// lane may span several mapping elements: selecting bytes `[0..3, 8..11]` twice is a `UZP1`
    /// on four 32-bit lanes.
    ///
    /// @return true if an unzip was emitted
    private boolean tryEmitUnzip(LIRGeneratorTool tool, Variable result, Value input) {
        assert hasMatchingVectorWidth(input) : input;
        int length = destinationMapping.length;
        int first = destinationMapping[0];
        for (int group = 1; group <= length / 2; group *= 2) {
            if (first != 0 && first != group) {
                continue;
            }
            if (isRepeatedUnzip(group, first)) {
                ElementSize laneSize = ElementSize.fromSize(group * elementByteSize * Byte.SIZE);
                AllocatableValue src = tool.asAllocatable(input);
                AArch64PermuteOp op = first == 0 ? AArch64PermuteOp.UNZIPEVEN : AArch64PermuteOp.UNZIPODD;
                tool.append(new AArch64PermuteOp.ASIMDBinaryOp(op, laneSize, result, src, src));
                return true;
            }
        }
        return false;
    }

    /// Tests a candidate lane width against the entire destination mapping. In the first half, each
    /// run of `group` output elements copies one source lane and skips the next. Thus `i / group`
    /// counts the source lanes skipped before output element `i`. The second half must select
    /// exactly the same source elements as the first.
    ///
    /// @param group number of consecutive mapping elements in one NEON lane
    /// @param first initial source element index: zero for even lanes, `group` for odd lanes
    private boolean isRepeatedUnzip(int group, int first) {
        int half = destinationMapping.length / 2;
        assert CodeUtil.isPowerOf2(group) && group <= half : group;
        assert first == 0 || first == group : first;
        for (int i = 0; i < half; i++) {
            int expected = first + i + (i / group) * group;
            if (destinationMapping[i] != expected || destinationMapping[i + half] != expected) {
                return false;
            }
        }
        return true;
    }

    /// Matches shuffles that duplicate selected lanes by using the same vector for both instruction
    /// operands. For input `[a, b, c, d]` in lane order:
    ///
    /// - `TRN1` duplicates the even-indexed lanes: `[a, a, c, c]`.
    /// - `TRN2` duplicates the odd-indexed lanes: `[b, b, d, d]`.
    /// - `ZIP1` duplicates each lane in the low half: `[a, a, b, b]`.
    /// - `ZIP2` duplicates each lane in the high half: `[c, c, d, d]`.
    ///
    /// Each instruction lane may span several mapping elements.
    private boolean tryEmitDuplicatedLanes(LIRGeneratorTool tool, Variable result, Value input) {
        assert hasMatchingVectorWidth(input) : input;
        int length = destinationMapping.length;
        int first = destinationMapping[0];
        // Two-lane forms duplicate a single lane and are already matched by tryEmitUnzip.
        for (int group = 1; group <= length / 4; group *= 2) {
            int stride = destinationMapping[2 * group] - first;
            AArch64PermuteOp op = zipOrTranspose(length, group, first, stride);
            if (op != null && duplicatesLanes(group, first, stride)) {
                ElementSize laneSize = ElementSize.fromSize(group * elementByteSize * Byte.SIZE);
                AllocatableValue src = tool.asAllocatable(input);
                tool.append(new AArch64PermuteOp.ASIMDBinaryOp(op, laneSize, result, src, src));
                return true;
            }
        }
        return false;
    }

    /// Classifies the first two lanes selected from one input, in units of mapping elements.
    /// `ZIP1`/`ZIP2` (`ZIPLOW`/`ZIPHIGH`) copy consecutive lanes from the low or high half.
    /// `TRN1`/`TRN2` (`ZIPEVEN`/`ZIPODD`) select the even or odd lanes from the full input.
    /// The caller must still check the complete mapping for the candidate instruction.
    public static AArch64PermuteOp zipOrTranspose(int length, int group, int first, int stride) {
        if (stride == group && (first == 0 || first == length / 2)) {
            return first == 0 ? AArch64PermuteOp.ZIPLOW : AArch64PermuteOp.ZIPHIGH;
        } else if (stride == 2 * group && (first == 0 || first == group)) {
            return first == 0 ? AArch64PermuteOp.ZIPEVEN : AArch64PermuteOp.ZIPODD;
        }
        return null;
    }

    /// Checks that both copies of every selected source lane preserve all its elements in order.
    private boolean duplicatesLanes(int group, int first, int stride) {
        assert CodeUtil.isPowerOf2(group) && group <= destinationMapping.length / 4 : group;
        assert stride == group || stride == 2 * group : stride;
        assert first == 0 || first == (stride == group ? destinationMapping.length / 2 : group) : first;
        for (int dst = 0, src = first; dst < destinationMapping.length; dst += 2 * group, src += stride) {
            for (int j = 0; j < group; j++) {
                if (destinationMapping[dst + j] != src + j || destinationMapping[dst + group + j] != src + j) {
                    return false;
                }
            }
        }
        return true;
    }
}
