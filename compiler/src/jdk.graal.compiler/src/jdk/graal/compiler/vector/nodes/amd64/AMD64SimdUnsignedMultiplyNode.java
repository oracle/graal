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

package jdk.graal.compiler.vector.nodes.amd64;

import static jdk.graal.compiler.nodeinfo.NodeCycles.CYCLES_4;
import static jdk.graal.compiler.nodeinfo.NodeSize.SIZE_1;

import jdk.graal.compiler.core.common.LIRKind;
import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.Stamp;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.BinaryNode;
import jdk.graal.compiler.nodes.calc.MulNode;
import jdk.graal.compiler.nodes.calc.ReinterpretNode;
import jdk.graal.compiler.nodes.calc.ZeroExtendNode;
import jdk.graal.compiler.nodes.spi.CanonicalizerTool;
import jdk.graal.compiler.nodes.spi.NodeLIRBuilderTool;
import jdk.graal.compiler.vector.lir.VectorLIRGeneratorTool;
import jdk.graal.compiler.vector.lir.VectorLIRLowerable;
import jdk.graal.compiler.vector.lir.amd64.AMD64VectorArithmeticLIRGenerator;
import jdk.graal.compiler.vector.nodes.simd.SimdCutNode;
import jdk.graal.compiler.vector.nodes.simd.SimdPermuteNode;
import jdk.graal.compiler.vector.nodes.simd.SimdStamp;

/// `VPMULUDQ` multiplies unsigned dwords 0 and 2 of each XMM input and produces two qwords.
@NodeInfo(cycles = CYCLES_4, size = SIZE_1)
public final class AMD64SimdUnsignedMultiplyNode extends BinaryNode implements VectorLIRLowerable {
    public static final NodeClass<AMD64SimdUnsignedMultiplyNode> TYPE = NodeClass.create(AMD64SimdUnsignedMultiplyNode.class);

    protected AMD64SimdUnsignedMultiplyNode(Stamp stamp, ValueNode x, ValueNode y) {
        super(TYPE, stamp, x, y);
    }

    public static AMD64SimdUnsignedMultiplyNode tryMatch(MulNode mul) {
        if (mul.stamp(NodeView.DEFAULT) instanceof SimdStamp stamp && stamp.getVectorLength() == 2 &&
                        mul.getX() instanceof ZeroExtendNode x && mul.getY() instanceof ZeroExtendNode y &&
                        x.getInputBits() == Integer.SIZE && x.getResultBits() == Long.SIZE &&
                        y.getInputBits() == Integer.SIZE && y.getResultBits() == Long.SIZE) {
            return new AMD64SimdUnsignedMultiplyNode(stamp, matchUnsignedMultiplyOperand(x), matchUnsignedMultiplyOperand(y));
        }
        return null;
    }

    /// A zero extension already places the factors in dwords 0 and 2. Bypass it and the preceding
    /// shuffle if the shuffle packed those same dwords into the low half. Only the two dwords kept
    /// by the cut matter: `[0, 2, ...]` in dwords or `[0, 1, 2, 3, 8, 9, 10, 11, ...]` in bytes.
    private static ValueNode matchUnsignedMultiplyOperand(ZeroExtendNode extend) {
        if (!(extend.hasExactlyOneUsage() && extend.getValue() instanceof SimdCutNode cut && cut.getOffset() == 0 && cut.getLength() == 2)) {
            return extend;
        }
        ValueNode value = cut.getValue();
        if (value instanceof ReinterpretNode reinterpret) {
            value = reinterpret.getValue();
        }
        if (!(value instanceof SimdPermuteNode permute && permute.getValue().stamp(NodeView.DEFAULT) instanceof SimdStamp source &&
                        source.getComponent(0) instanceof IntegerStamp lane &&
                        (lane.getBits() == Byte.SIZE || lane.getBits() == Integer.SIZE))) {
            return extend;
        }
        int elementsPerDword = Integer.SIZE / lane.getBits();
        int[] mapping = permute.getDestinationMapping();
        if (source.getVectorLength() != 4 * elementsPerDword || mapping.length != source.getVectorLength()) {
            return extend;
        }
        for (int i = 0; i < elementsPerDword; i++) {
            if (mapping[i] != i || mapping[elementsPerDword + i] != 2 * elementsPerDword + i) {
                return extend;
            }
        }
        return permute.getValue();
    }

    @Override
    public Node canonical(CanonicalizerTool tool, ValueNode forX, ValueNode forY) {
        return this;
    }

    @Override
    public Stamp foldStamp(Stamp stampX, Stamp stampY) {
        return stamp;
    }

    @Override
    public void generate(NodeLIRBuilderTool builder, VectorLIRGeneratorTool gen) {
        LIRKind resultKind = builder.getLIRGeneratorTool().getLIRKind(stamp(NodeView.DEFAULT));
        builder.setResult(this, ((AMD64VectorArithmeticLIRGenerator) gen).emitVectorUnsignedMultiply(resultKind, builder.operand(x), builder.operand(y)));
    }
}
