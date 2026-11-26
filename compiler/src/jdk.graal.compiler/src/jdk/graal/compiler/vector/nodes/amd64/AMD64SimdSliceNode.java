/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.vector.nodes.amd64;

import jdk.graal.compiler.asm.amd64.AVXKind.AVXSize;
import jdk.graal.compiler.core.common.LIRKind;
import jdk.graal.compiler.core.common.type.PrimitiveStamp;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.nodeinfo.NodeCycles;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodeinfo.NodeSize;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.FloatingNode;
import jdk.graal.compiler.nodes.spi.NodeLIRBuilderTool;
import jdk.graal.compiler.vector.lir.VectorLIRGeneratorTool;
import jdk.graal.compiler.vector.lir.VectorLIRLowerable;
import jdk.graal.compiler.vector.lir.amd64.AMD64VectorArithmeticLIRGenerator;
import jdk.graal.compiler.vector.nodes.simd.SimdBlendWithConstantMaskNode;
import jdk.graal.compiler.vector.nodes.simd.SimdPermuteNode;
import jdk.graal.compiler.vector.nodes.simd.SimdStamp;

/**
 * A slice operation concatenates its inputs into a sequence of {@code VLENGTH * 2} elements, then
 * {@code VLENGTH} elements are collected starting at index {@link #origin} to form the result. If
 * the 2 inputs are the same, then this operation is the same as rotating the input left by
 * {@link #origin} elements.
 */
@NodeInfo(cycles = NodeCycles.CYCLES_1, size = NodeSize.SIZE_1)
public class AMD64SimdSliceNode extends FloatingNode implements VectorLIRLowerable {

    public static final NodeClass<AMD64SimdSliceNode> TYPE = NodeClass.create(AMD64SimdSliceNode.class);

    @Input protected ValueNode src1;
    @Input protected ValueNode src2;
    private final int origin;

    protected AMD64SimdSliceNode(SimdStamp stamp, ValueNode src1, ValueNode src2, int origin) {
        super(TYPE, stamp);
        this.src1 = src1;
        this.src2 = src2;
        this.origin = origin;
    }

    public static AMD64SimdSliceNode create(ValueNode src1, ValueNode src2, int origin) {
        GraalError.guarantee(src1.stamp(NodeView.DEFAULT) instanceof SimdStamp, "unexpected input stamp %s", src1);
        SimdStamp stamp = (SimdStamp) src1.stamp(NodeView.DEFAULT).unrestricted();
        GraalError.guarantee(stamp.isCompatible(src2.stamp(NodeView.DEFAULT)), "unexpected input stamps: %s, %s", src1, src2);
        GraalError.guarantee(origin > 0 && origin < stamp.getVectorLength(), "unexpected origin %d of vector input %s", origin, src1);
        return new AMD64SimdSliceNode(stamp, src1, src2, origin);
    }

    /**
     * Matches two permutations followed by a blend that selects consecutive elements across two
     * input vectors. For example, given {@code a = [a0, a1, a2, a3]} and
     * {@code b = [b0, b1, b2, b3]}:
     *
     * <pre>
     * concatenation: [a0, a1, a2, a3, b0, b1, b2, b3]
     * slice:             [a1, a2, a3, b0]
     * </pre>
     *
     * The slice starts at lane 1 of {@code a}. For 32-bit lanes, {@code VPALIGNR} starts at byte
     * offset {@code 1 * 4 = 4}.
     * <p>
     * Each selector bit chooses between the two permutations. Only the selected permutation's
     * source lane matters at each position. The first selector bit determines which input supplies
     * the suffix.
     */
    public static AMD64SimdSliceNode tryMatch(SimdBlendWithConstantMaskNode blend) {
        if (!(blend.getFalseValues() instanceof SimdPermuteNode x && blend.getTrueValues() instanceof SimdPermuteNode y)) {
            return null;
        }
        SimdStamp stamp = (SimdStamp) blend.stamp(NodeView.DEFAULT);
        boolean[] mask = blend.getSelector();
        if (!(stamp.getComponent(0) instanceof PrimitiveStamp lane &&
                        mask.length * lane.getBits() == AVXSize.XMM.getBytes() * Byte.SIZE &&
                        stamp.isCompatible(x.getValue().stamp(NodeView.DEFAULT)) &&
                        stamp.isCompatible(y.getValue().stamp(NodeView.DEFAULT)))) {
            return null;
        }
        int origin = getSliceOrigin(mask);
        if (origin == -1) {
            return null;
        }
        int[] falseLanes = x.getDestinationMapping();
        int[] trueLanes = y.getDestinationMapping();
        for (int i = 0; i < mask.length; i++) {
            int sourceLane = mask[i] ? trueLanes[i] : falseLanes[i];
            if (sourceLane != (origin + i) % mask.length) {
                return null;
            }
        }
        return mask[0] ? create(y.getValue(), x.getValue(), origin) : create(x.getValue(), y.getValue(), origin);
    }

    /**
     * A slice selects a suffix of the first input followed by a prefix of the second. If the mask
     * switches after {@code split} lanes, the suffix starts at lane {@code mask.length - split}.
     *
     * @return the starting lane, or {@code -1} unless the mask has exactly two nonempty runs
     */
    public static int getSliceOrigin(boolean[] mask) {
        int split = 1;
        while (split < mask.length && mask[split] == mask[0]) {
            split++;
        }
        if (split == mask.length) {
            return -1;
        }
        for (int i = split + 1; i < mask.length; i++) {
            if (mask[i] == mask[0]) {
                return -1;
            }
        }
        return mask.length - split;
    }

    public boolean isRotation(int amount) {
        return src1 == src2 && origin == amount;
    }

    public ValueNode getSrc1() {
        return src1;
    }

    public ValueNode getSrc2() {
        return src2;
    }

    public int getOrigin() {
        return origin;
    }

    @Override
    public void generate(NodeLIRBuilderTool builder, VectorLIRGeneratorTool gen) {
        LIRKind resultKind = builder.getLIRGeneratorTool().getLIRKind(stamp);
        builder.setResult(this, ((AMD64VectorArithmeticLIRGenerator) gen).emitVectorSlice(resultKind, builder.operand(src1), builder.operand(src2), origin));
    }
}
