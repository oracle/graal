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
package com.oracle.svm.core.pgo;

import com.oracle.svm.core.heap.VMOperationInfos;
import com.oracle.svm.core.thread.JavaVMOperation;

/**
 * Takes the snapshots of the branch, call-count and type recorders at one safepoint, so that a
 * profile is one consistent cut through what the threads counted. With a safepoint per recorder, a
 * thread that runs between two of them could make the branch counts of a method exceed its call
 * count, or its receiver counts disagree with its call-edge counts, and {@code --pgo} compares
 * these sections with each other.
 * <p>
 * The operation allocates nothing on the Java heap, since running out of memory in a VM operation
 * is fatal: the branch counts go into an array allocated before it, and the call-count and type
 * recorders take their shared tables over as their snapshots, which they read in place afterwards.
 */
final class ProfileSnapshotOperation extends JavaVMOperation {
    /** Receives the branch counts; null if the branch snapshot is not taken. */
    private final long[] branchCounts;
    private final boolean callCounts;
    private final boolean types;

    private ProfileSnapshotOperation(long[] branchCounts, boolean callCounts, boolean types) {
        super(VMOperationInfos.get(ProfileSnapshotOperation.class, "Collect PGO profiles", SystemEffect.SAFEPOINT));
        this.branchCounts = branchCounts;
        this.callCounts = callCounts;
        this.types = types;
    }

    /**
     * Takes the snapshots for the dump: stops the stack sampler, whose samples the safepoint of the
     * operation completes, and takes the snapshot of every enabled recorder at that safepoint.
     */
    static void takeForDump() {
        StackSampleRecorder.stopSampling();
        long[] branchCounts = BranchProfileRecorder.isEnabled() ? BranchProfileRecorder.newSnapshotArray() : null;
        take(branchCounts, CallCountProfileRecorder.isEnabled(), TypeProfileRecorder.isEnabled());
        if (branchCounts != null) {
            BranchProfileRecorder.setSnapshot(branchCounts);
        }
    }

    /**
     * Adds the branch counts into {@code branchCounts} unless it is null, and takes the call-count
     * and the type snapshot if asked to, all at one safepoint.
     */
    static void take(long[] branchCounts, boolean callCounts, boolean types) {
        new ProfileSnapshotOperation(branchCounts, callCounts, types).enqueue();
    }

    @Override
    protected void operate() {
        if (branchCounts != null) {
            BranchProfileThreadCounters.collectAtSafepoint(branchCounts);
        }
        if (callCounts) {
            CallCountProfileRecorder.takeSnapshotAtSafepoint();
        }
        if (types) {
            TypeProfileRecorder.takeSnapshotAtSafepoint();
        }
    }
}
