/*
 * Copyright (c) 2015, 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.nodes;

import java.util.List;
import java.util.Objects;

import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.util.ObjectCopier;
import jdk.vm.ci.meta.Assumptions;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * A {@link StructuredGraph} encoded in a compact binary representation as a byte[] array. See
 * {@link GraphEncoder} for a description of the encoding format. Use {@link GraphDecoder} for
 * decoding.
 */
public class EncodedGraph {

    /**
     * A marker for a node in an encoded graph. The reason to encode graphs is usually to reduce the
     * memory footprint, because encoded graphs are much smaller than non-encoded graphs. But the
     * encoding/decoding cycle does not preserve the identity of node objects: all nodes are newly
     * allocated during decoding, and keeping a single node of a graph alive would keep the whole
     * graph alive. So it is not possible to keep a direct reference to a node in an encoded graph.
     * This class serves as a marker instead: All markers passed into
     * {@link GraphEncoder#encode(StructuredGraph, Iterable)} and
     * {@link GraphDecoder#decode(EncodedGraph, Iterable)} are properly updated, so that after
     * decoding the {@link #getNode()} method returns the new node of the just decoded graph.
     */
    public static class EncodedNodeReference {
        static final int DECODED = -1;
        static final int CLEARED = -2;

        Node node;
        int orderId;

        public EncodedNodeReference(Node node) {
            this.node = Objects.requireNonNull(node);
            this.orderId = DECODED;
        }

        public Node getNode() {
            if (orderId != DECODED) {
                throw GraalError.shouldNotReachHere("Cannot access node while graph is encoded"); // ExcludeFromJacocoGeneratedReport
            }
            return node;
        }

        /**
         * Clears the reference, all future encode, decode, or access operations will throw an
         * exception.
         */
        public void clear() {
            node = null;
            orderId = CLEARED;
        }
    }

    private final byte[] encoding;
    private final int startOffset;
    protected final Object[] objects;
    private final NodeClassMap nodeClasses;
    private final Assumptions assumptions;
    private final List<ResolvedJavaMethod> inlinedMethods;
    private final boolean trackNodeSourcePosition;
    private final boolean hasUnsafeAccess;

    /**
     * The "table of contents" of the encoded graph, i.e., the mapping from orderId numbers to the
     * offset in the encoded byte[] array. Used as a cache during decoding.
     */
    @ObjectCopier.Transformed(transformer = NodeStartOffsetsTransformer.class) //
    protected int[] nodeStartOffsets;

    public static final class NodeStartOffsetsTransformer implements ObjectCopier.Transformer {
        @Override
        public Object encodeValue(ObjectCopier.Encoder encoder, Object receiver, Object value) {
            /*
             * The nodeStartOffsets is only used as a cache for decoding, so it is not copied to
             * ensure not having inconsistent caching information in the new EncodedGraph.
             */
            return null;
        }
    }

    public EncodedGraph(byte[] encoding, int startOffset, Object[] objects, NodeClassMap nodeClasses, StructuredGraph sourceGraph) {
        this(encoding,
                        startOffset,
                        objects,
                        nodeClasses,
                        sourceGraph.getAssumptions(),
                        sourceGraph.isRecordingInlinedMethods() ? sourceGraph.getInlinedMethods() : null,
                        sourceGraph.hasUnsafeAccess(),
                        sourceGraph.trackNodeSourcePosition());
    }

    public EncodedGraph(byte[] encoding, int startOffset, Object[] objects, NodeClassMap nodeClasses, Assumptions assumptions, List<ResolvedJavaMethod> inlinedMethods,
                    boolean hasUnsafeAccess, boolean trackNodeSourcePosition) {
        this.encoding = encoding;
        this.startOffset = startOffset;
        this.objects = objects;
        this.nodeClasses = nodeClasses;
        this.assumptions = assumptions;
        this.inlinedMethods = inlinedMethods;
        this.trackNodeSourcePosition = trackNodeSourcePosition;
        this.hasUnsafeAccess = hasUnsafeAccess;
    }

    public byte[] getEncoding() {
        return encoding;
    }

    public int getStartOffset() {
        return startOffset;
    }

    public Object[] getObjects() {
        return objects;
    }

    public int getNumObjects() {
        return objects.length;
    }

    public Object getObject(int i) {
        return objects[i];
    }

    public void setObject(int i, Object object) {
        objects[i] = object;
    }

    public NodeClassMap getNodeClasses() {
        return nodeClasses;
    }

    public NodeClass<?> getNodeClass(int id) {
        return nodeClasses.get(id);
    }

    public Assumptions getAssumptions() {
        return assumptions;
    }

    public boolean isRecordingInlinedMethods() {
        return inlinedMethods != null;
    }

    /**
     * Gets the inline occurrences recorded in the source graph, excluding its root occurrence.
     * Returns {@code null} if recording was disabled.
     *
     * @see StructuredGraph#getInlinedMethods()
     */
    public List<ResolvedJavaMethod> getInlinedMethods() {
        return inlinedMethods;
    }

    public boolean trackNodeSourcePosition() {
        return trackNodeSourcePosition;
    }

    public boolean hasUnsafeAccess() {
        return hasUnsafeAccess;
    }

    @SuppressWarnings("unused")
    public boolean isCallToOriginal(ResolvedJavaMethod callTarget) {
        return false;
    }
}
