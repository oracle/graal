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
package com.oracle.svm.core.g1;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.c.struct.SizeOf;
import org.graalvm.word.Pointer;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.g1.nativelib.G1Library;
import com.oracle.svm.core.g1.nativelib.G1Structs.G1RegionBoundaries;
import com.oracle.svm.guest.staging.core.heap.ObjectVisitor;
import com.oracle.svm.guest.staging.core.hub.LayoutEncoding;
import com.oracle.svm.guest.staging.core.memory.NullableNativeMemory;
import com.oracle.svm.guest.staging.core.nmt.NmtCategory;
import com.oracle.svm.core.thread.RecurringCallbackSupport;
import com.oracle.svm.core.thread.VMOperation;
import com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess;
import com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess.Access;
import com.oracle.svm.guest.staging.util.PreallocatedExceptions;

public class G1HeapWalker {
    private static final OutOfMemoryError OUT_OF_MEMORY_ERROR = PreallocatedExceptions.createOutOfMemoryError("Ran out of native memory while preparing the heap walk.");

    public static void walkCollectedHeap(ObjectVisitor visitor) {
        RecurringCallbackSupport.suspendCallbackTimer("Recurring callbacks could allocate.");
        try {
            G1ImageHeapInfo imageHeapInfo = G1Heap.getImageHeapInfo();
            int fromRegion = G1Metaspace.getRegionCount() + imageHeapInfo.getNumRegions();
            G1CommittedMemoryProvider memoryProvider = ImageSingletons.lookup(G1CommittedMemoryProvider.class);
            walkRegions(visitor, fromRegion, memoryProvider.getMaxRegions());
        } finally {
            RecurringCallbackSupport.resumeCallbackTimer();
        }
    }

    public static void walkMetaspace(ObjectVisitor visitor) {
        RecurringCallbackSupport.suspendCallbackTimer("Recurring callbacks could allocate.");
        try {
            walkRegions(visitor, 0, G1Metaspace.getRegionCount());
        } finally {
            RecurringCallbackSupport.resumeCallbackTimer();
        }
    }

    @RestrictHeapAccess(access = Access.NO_ALLOCATION, reason = "Allocations could change the heap regions")
    private static void walkRegions(ObjectVisitor visitor, int fromRegion, int toRegion) {
        assert RecurringCallbackSupport.isCallbackUnsupportedOrTimerSuspended();
        VMOperation.guaranteeInProgressAtSafepoint("must only be executed at a safepoint");

        G1CommittedMemoryProvider memoryProvider = ImageSingletons.lookup(G1CommittedMemoryProvider.class);
        int maxRegions = memoryProvider.getMaxRegions();

        G1RegionBoundaries regionBoundaries = NullableNativeMemory.calloc(Word.unsigned(maxRegions).multiply(SizeOf.get(G1RegionBoundaries.class)), NmtCategory.GC);
        if (regionBoundaries.isNull()) {
            throw OUT_OF_MEMORY_ERROR;
        }

        try {
            G1Library.getRegionBoundaries(regionBoundaries);
            for (int i = fromRegion; i < toRegion; i++) {
                G1RegionBoundaries bounds = regionBoundaries.addressOf(i);
                if (bounds.bottom().equal(0)) {
                    continue;
                }

                Word bottom = bounds.bottom();
                Word top = bounds.top();
                Pointer cur = bottom;
                while (cur.belowThan(top)) {
                    Object o = cur.toObject();
                    visitor.visitObject(o);
                    cur = LayoutEncoding.getObjectEndInGC(o);
                }
            }
        } finally {
            NullableNativeMemory.free(regionBoundaries);
        }
    }
}
