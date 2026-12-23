/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.interpreter.ristretto;

import static jdk.graal.compiler.core.common.memory.MemoryOrderMode.PLAIN;

import com.oracle.svm.core.ReservedRegisters;
import com.oracle.svm.core.graal.nodes.ReadReservedRegisterFixedNode;
import com.oracle.svm.core.graal.snippets.NodeLoweringProvider;
import com.oracle.svm.core.threadlocal.VMThreadLocalOffsetProvider;
import com.oracle.svm.interpreter.InterpreterFrame;
import com.oracle.svm.interpreter.ristretto.compile.OSRTransitionNode;
import com.oracle.svm.util.JVMCIReflectionUtil;

import jdk.graal.compiler.core.common.memory.BarrierType;
import jdk.graal.compiler.core.common.type.Stamp;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.FieldLocationIdentity;
import jdk.graal.compiler.nodes.FrameState;
import jdk.graal.compiler.nodes.NamedLocationIdentity;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.StartNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.NarrowNode;
import jdk.graal.compiler.nodes.calc.ReinterpretNode;
import jdk.graal.compiler.nodes.extended.OSRLocalNode;
import jdk.graal.compiler.nodes.extended.OSRLockNode;
import jdk.graal.compiler.nodes.extended.OSRStartNode;
import jdk.graal.compiler.nodes.extended.JavaReadNode;
import jdk.graal.compiler.nodes.memory.address.AddressNode;
import jdk.graal.compiler.nodes.memory.address.OffsetAddressNode;
import jdk.graal.compiler.nodes.spi.LoweringTool;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaField;
import org.graalvm.word.LocationIdentity;

/** Expands the logical OSR start ahead of the entire fixed body, including a guard at entry. */
final class RistrettoOSRStartLowering implements NodeLoweringProvider<OSRStartNode> {
    @Override
    public void lower(OSRStartNode start, LoweringTool tool) {
        StructuredGraph graph = start.graph();
        if (!graph.getGuardsStage().areDeoptsFixed()) {
            return;
        }
        FrameState state = start.stateAfter();
        OSRTransitionNode completion = graph.add(new OSRTransitionNode(state.locksSize()));
        StartNode newStart = graph.add(new StartNode());
        completion.setStateAfter(state);
        start.setStateAfter(null);
        var body = start.next();
        start.setNext(null);
        completion.setNext(body);
        newStart.setNext(completion);
        graph.setStart(newStart);
        start.replaceAtUsagesAndDelete(newStart);

        var locals = graph.getNodes(OSRLocalNode.TYPE).snapshot();
        var locks = graph.getNodes(OSRLockNode.TYPE).snapshot();
        if (locals.isEmpty() && locks.isEmpty()) {
            return;
        }

        var mark = graph.getMark();
        var reader = EntryReads.start(graph, completion, tool);
        ValueNode primitives = null;
        ValueNode references = null;
        for (OSRLocalNode local : locals) {
            JavaKind kind = local.getStackKind();
            if (kind == JavaKind.Object) {
                if (references == null) {
                    references = reader.storage("references");
                }
                local.replaceAndDelete(reader.element(references, JavaKind.Object, local.index()));
            } else {
                if (primitives == null) {
                    primitives = reader.storage("primitives");
                }
                ValueNode bits = reader.element(primitives, JavaKind.Long, local.index());
                if (kind == JavaKind.Int || kind == JavaKind.Float) {
                    bits = graph.addOrUniqueWithInputs(NarrowNode.create(bits, Integer.SIZE, NodeView.DEFAULT));
                }
                if (kind == JavaKind.Float || kind == JavaKind.Double) {
                    bits = graph.addOrUniqueWithInputs(ReinterpretNode.create(kind, bits, NodeView.DEFAULT));
                }
                GraalError.guarantee(bits.getStackKind() == kind, "Invalid OSR local kind %s", kind);
                local.replaceAndDelete(bits);
            }
        }
        if (!locks.isEmpty()) {
            ValueNode monitors = reader.storage("locks");
            for (OSRLockNode lock : locks) {
                lock.replaceAndDelete(reader.element(monitors, JavaKind.Object, lock.index()));
            }
        }
        // Lower after wiring the whole prefix so backend conversions replace every consumer.
        for (JavaReadNode read : graph.getNewNodes(mark).filter(JavaReadNode.class).snapshot()) {
            read.lower(tool);
        }
    }

    /** The transfer validated the layout and published the frame before entering this graph. */
    private static final class EntryReads {
        private final StructuredGraph graph;
        private final OSRTransitionNode completion;
        private final LoweringTool tool;
        private final ValueNode frame;

        private EntryReads(StructuredGraph graph, OSRTransitionNode completion, LoweringTool tool, ValueNode frame) {
            this.graph = graph;
            this.completion = completion;
            this.tool = tool;
            this.frame = frame;
        }

        static EntryReads start(StructuredGraph graph, OSRTransitionNode completion, LoweringTool tool) {
            var thread = graph.add(new ReadReservedRegisterFixedNode(ReservedRegisters.singleton().getThreadRegister()));
            graph.addBeforeFixed(completion, thread);
            var tls = RistrettoOSRSupport.CURRENT_OSR_FRAME;
            int offset = VMThreadLocalOffsetProvider.getOffset(tls);
            GraalError.guarantee(offset >= 0, "Missing published OSR frame slot");
            ValueNode frame = read(graph, completion, address(graph, thread, offset), tls.getLocationIdentity(), JavaKind.Object, StampFactory.objectNonNull(), BarrierType.NONE);
            return new EntryReads(graph, completion, tool, frame);
        }

        private static AddressNode address(StructuredGraph graph, ValueNode base, long offset) {
            return graph.unique(new OffsetAddressNode(base, ConstantNode.forLong(offset, graph)));
        }

        ValueNode storage(String name) {
            ResolvedJavaField field = JVMCIReflectionUtil.getUniqueDeclaredField(tool.getMetaAccess().lookupJavaType(InterpreterFrame.OSR_STORAGE_TYPE), name);
            int offset = field.getOffset();
            GraalError.guarantee(offset > 0, "Missing interpreter frame field %s", name);
            return read(graph, completion, address(graph, frame, offset), new FieldLocationIdentity(field), JavaKind.Object, StampFactory.objectNonNull(),
                            tool.getLowerer().getBarrierSet().fieldReadBarrierType(field, JavaKind.Object));
        }

        ValueNode element(ValueNode array, JavaKind kind, int slot) {
            long offset = tool.getMetaAccess().getArrayBaseOffset(kind) + (long) slot * tool.getMetaAccess().getArrayIndexScale(kind);
            AddressNode address = address(graph, array, offset);
            LocationIdentity location = NamedLocationIdentity.getArrayLocation(kind);
            Stamp stamp = StampFactory.forKind(kind);
            return read(graph, completion, address, location, kind, stamp, tool.getLowerer().getBarrierSet().readBarrierType(location, address, stamp));
        }

        private static ValueNode read(StructuredGraph graph, OSRTransitionNode completion, AddressNode address, LocationIdentity location,
                        JavaKind kind, Stamp stamp, BarrierType barrier) {
            // A compressible Java read without a guard lowers to a forced-fixed target read.
            JavaReadNode read = graph.add(new JavaReadNode(stamp, kind, address, location, barrier, PLAIN, true));
            graph.addBeforeFixed(completion, read);
            return read;
        }
    }
}
