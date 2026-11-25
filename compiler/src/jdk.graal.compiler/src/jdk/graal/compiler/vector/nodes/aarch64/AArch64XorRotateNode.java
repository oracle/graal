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
package jdk.graal.compiler.vector.nodes.aarch64;

import jdk.graal.compiler.core.common.type.Stamp;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.lir.aarch64.AArch64ArithmeticOp.ASIMDXorRotateOp;
import jdk.graal.compiler.nodeinfo.NodeCycles;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodeinfo.NodeSize;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.BinaryNode;
import jdk.graal.compiler.nodes.spi.CanonicalizerTool;
import jdk.graal.compiler.nodes.spi.LIRLowerable;
import jdk.graal.compiler.nodes.spi.NodeLIRBuilderTool;

/** Rotates the bitwise XOR of two vectors right within each 64-bit lane. */
@NodeInfo(cycles = NodeCycles.CYCLES_2, size = NodeSize.SIZE_1)
public final class AArch64XorRotateNode extends BinaryNode implements LIRLowerable {
    public static final NodeClass<AArch64XorRotateNode> TYPE = NodeClass.create(AArch64XorRotateNode.class);

    /** Number of bits to rotate the XOR result to the right within each 64-bit lane. */
    private final int distance;

    /** Keeps the OR's result stamp because the XOR inputs may have a different lane width. */
    public AArch64XorRotateNode(Stamp stamp, ValueNode x, ValueNode y, int distance) {
        super(TYPE, stamp, x, y);
        this.distance = distance;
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
    public void generate(NodeLIRBuilderTool gen) {
        var tool = gen.getLIRGeneratorTool();
        var result = tool.newVariable(tool.getLIRKind(stamp(NodeView.DEFAULT)));
        tool.append(new ASIMDXorRotateOp(result, tool.asAllocatable(gen.operand(x)), tool.asAllocatable(gen.operand(y)), distance));
        gen.setResult(this, result);
    }
}
