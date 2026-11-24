/*
 * Copyright (c) 2014, 2020, Oracle and/or its affiliates. All rights reserved.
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

package com.oracle.svm.hosted.image;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.function.ObjIntConsumer;

import org.graalvm.nativeimage.c.function.RelocatedPointer;

import com.oracle.graal.pointsto.heap.ImageHeapConstant;
import com.oracle.objectfile.ObjectFile;
import com.oracle.svm.core.graal.code.CGlobalDataBasePointer;
import com.oracle.svm.guest.staging.meta.MethodRef;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.core.common.NumUtil;
import jdk.vm.ci.code.site.Reference;

/**
 * Offers a {@link ByteBuffer} with additional support for marking relocation sites within the
 * buffer for later processing.
 */
public final class RelocatableBuffer {
    private static final int INITIAL_RELOCS_CAPACITY = 16;

    private final ByteBuffer byteBuffer;

    /*
     * Relocations are stored in columnar form and sorted lazily by offset
     * (see ensureSorted). Large images can contain millions of relocations.
     * Columnar storage uses a small fraction of the space that map nodes,
     * boxed primitives, and record-like objects would require.
     */
    private int count = 0;
    private int[] offsets = new int[INITIAL_RELOCS_CAPACITY];
    private long[] addends = new long[INITIAL_RELOCS_CAPACITY];
    private ObjectFile.RelocationKind[] kinds = new ObjectFile.RelocationKind[INITIAL_RELOCS_CAPACITY];
    private Object[] targets = new Object[INITIAL_RELOCS_CAPACITY];
    private boolean sorted = true;

    public RelocatableBuffer(long size, ByteOrder byteOrder) {
        int intSize = NumUtil.safeToInt(size);
        this.byteBuffer = ByteBuffer.wrap(new byte[intSize]).order(byteOrder);
    }

    public void addRelocationWithoutAddend(int offset, ObjectFile.RelocationKind relocationKind, Object targetObject) {
        addRelocationWithAddend(offset, relocationKind, 0, targetObject);
    }

    public void addRelocationWithAddend(int offset, ObjectFile.RelocationKind relocationKind, long addend, Object targetObject) {
        assert Info.isValidTarget(targetObject) : targetObject;
        if (count == offsets.length) {
            int newLength = count * 2;
            offsets = Arrays.copyOf(offsets, newLength);
            addends = Arrays.copyOf(addends, newLength);
            kinds = Arrays.copyOf(kinds, newLength);
            targets = Arrays.copyOf(targets, newLength);
        }
        if (count > 0 && offset <= offsets[count - 1]) {
            sorted = false;
        }
        offsets[count] = offset;
        addends[count] = addend;
        kinds[count] = relocationKind;
        targets[count] = targetObject;
        count++;
    }

    /**
     * Sorts the relocations by offset and checks that they do not overlap.
     */
    private void ensureSorted() {
        if (!sorted) {
            long[] keys = new long[count];
            for (int i = 0; i < count; i++) {
                assert offsets[i] >= 0 : offsets[i];
                keys[i] = ((long) offsets[i] << 32) | i;
            }
            Arrays.sort(keys);
            int[] newOffsets = new int[count];
            long[] newAddends = new long[count];
            ObjectFile.RelocationKind[] newKinds = new ObjectFile.RelocationKind[count];
            Object[] newTargets = new Object[count];
            for (int k = 0; k < count; k++) {
                int i = (int) keys[k];
                newOffsets[k] = offsets[i];
                newAddends[k] = addends[i];
                newKinds[k] = kinds[i];
                newTargets[k] = targets[i];
            }
            offsets = newOffsets;
            addends = newAddends;
            kinds = newKinds;
            targets = newTargets;
            sorted = true;
        }
        for (int i = 1; i < count; i++) {
            if ((long) offsets[i - 1] + kinds[i - 1].getRelocationSize() > offsets[i]) {
                throw VMError.shouldNotReachHere("Relocation %s at offset %d overlaps with relocation %s at offset %d", createInfo(i - 1), offsets[i - 1], createInfo(i), offsets[i]);
            }
        }
    }

    private Info createInfo(int i) {
        return new Info(kinds[i], addends[i], targets[i]);
    }

    public boolean hasRelocations() {
        return count > 0;
    }

    public void forEachRelocation(ObjIntConsumer<Info> action) {
        ensureSorted();
        for (int i = 0; i < count; i++) {
            action.accept(createInfo(i), offsets[i]);
        }
    }

    public byte[] getBackingArray() {
        return byteBuffer.array();
    }

    public ByteBuffer getByteBuffer() {
        return byteBuffer;
    }

    public static final class Info {
        private final ObjectFile.RelocationKind relocationKind;
        private final long addend;
        /**
         * The referenced object on the heap. If this is an instance of a {@link RelocatedPointer},
         * than the relocation is not treated as a data relocation but has a special meaning, e.g. a
         * code (text section) or constants (rodata section) relocation.
         */
        private final Object targetObject;

        Info(ObjectFile.RelocationKind kind, long addend, Object targetObject) {
            this.relocationKind = kind;
            this.addend = addend;
            this.targetObject = targetObject;

            /* Sanity check for allowed groups of target objects. */
            assert isValidTarget(targetObject) : targetObject;
        }

        static boolean isValidTarget(Object targetObject) {
            return targetObject instanceof Reference || targetObject instanceof MethodRef || targetObject instanceof CGlobalDataBasePointer || targetObject instanceof ImageHeapConstant;
        }

        public int getRelocationSize() {
            return relocationKind.getRelocationSize();
        }

        public ObjectFile.RelocationKind getRelocationKind() {
            return relocationKind;
        }

        public long getAddend() {
            return addend;
        }

        public Object getTargetObject() {
            return targetObject;
        }

        @Override
        public String toString() {
            return "RelocatableBuffer.Info(targetObject=" + targetObject + " relocationKind=" + relocationKind + " addend=" + addend + ")";
        }
    }
}
