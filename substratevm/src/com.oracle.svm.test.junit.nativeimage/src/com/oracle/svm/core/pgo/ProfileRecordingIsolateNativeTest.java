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

import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Isolates;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.function.CEntryPointLiteral;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.c.function.InvokeCFunctionPointer;
import org.graalvm.word.Pointer;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalWord;

/**
 * Tests of a {@code --pgo-instrument} image with more than one isolate: only the first isolate of
 * the process records, and a thread without its own branch counters counts apart from the totals
 * that exiting threads add to.
 * <p>
 * The tests reach package-private and private code through {@link Alias} declarations, because
 * the test classes are in another runtime package than the classes they test. The aliases of
 * final fields stay final: Native Image accesses a thread-local only through a compile-time
 * constant.
 */
public class ProfileRecordingIsolateNativeTest {
    /** Branch counts that each of the test's threads adds before it exits. */
    private static final int COUNTS_PER_THREAD = 100_000;
    /** Threads that exit while the test thread counts without its own counters. */
    private static final int EXITING_THREADS = 8;
    /** Branch counts that the test thread adds without its own counters. */
    private static final int SPILLED_COUNTS = 1_000_000;

    private static final CEntryPointLiteral<CountFunction> COUNT_IN_ISOLATE = CEntryPointLiteral.create(ProfileRecordingIsolateNativeTest.class, "countInIsolate", IsolateThread.class,
                    int.class);

    @Before
    public void requireInstrumentedImage() {
        Assume.assumeTrue(ImageInfo.inImageCode());
        Assume.assumeTrue("only a --pgo-instrument image counts branches", BranchProfileRecorder.isEnabled());
    }

    /**
     * A second isolate does not record: the counts of its exiting thread stay out of the totals of
     * the process, which the first isolate records.
     */
    @Test
    public void onlyTheFirstIsolateRecords() {
        Assert.assertTrue(ProfileRecordingIsolate.records());
        int counterIndex = Branches.REACHABILITY_PLACEHOLDER.getCounterIndex();
        long before = trueCount(counterIndex);
        IsolateThread other = Isolates.createIsolate(Isolates.CreateIsolateParameters.getDefault());
        try {
            Assert.assertEquals(0, COUNT_IN_ISOLATE.getFunctionPointer().invoke(other, counterIndex));
        } finally {
            Isolates.tearDownIsolate(other);
        }
        Assert.assertEquals(before, trueCount(counterIndex));
        Assert.assertTrue(ProfileRecordingIsolate.records());
    }

    /**
     * The test thread counts into the spill counters, as a thread whose counter block could not be
     * allocated does, while other threads exit and add their counts to the shared totals. No count
     * of either is lost.
     */
    @Test
    public void spilledCountsStayApartFromExitingThreads() throws InterruptedException {
        int counterIndex = Branches.REACHABILITY_PLACEHOLDER.getCounterIndex();
        long before = trueCount(counterIndex);
        Pointer ownBlock = Counters.BLOCK.get();
        Thread[] threads = new Thread[EXITING_THREADS];
        Counters.BLOCK.set(Branches.spillCounts());
        try {
            for (int i = 0; i < threads.length; i++) {
                threads[i] = new Thread(() -> count(counterIndex, COUNTS_PER_THREAD));
                threads[i].start();
            }
            count(counterIndex, SPILLED_COUNTS);
            for (Thread thread : threads) {
                thread.join();
            }
        } finally {
            Counters.BLOCK.set(ownBlock);
        }
        Assert.assertEquals(before + (long) EXITING_THREADS * COUNTS_PER_THREAD + SPILLED_COUNTS, trueCount(counterIndex));
    }

    private static void count(int counterIndex, int counts) {
        for (int count = 0; count < counts; count++) {
            BranchProfileRecorder.increment(counterIndex, true);
        }
    }

    /** The true-successor count of counter {@code counterIndex} over all threads, read at a safepoint. */
    private static long trueCount(int counterIndex) {
        long[] counts = new long[Branches.registeredSlots()];
        BranchProfileThreadCounters.collect(counts);
        return counts[counterIndex * Branches.COUNTERS_PER_BRANCH + Branches.TRUE_OFFSET];
    }

    private interface CountFunction extends CFunctionPointer {
        @InvokeCFunctionPointer
        int invoke(IsolateThread thread, int counterIndex);
    }

    /**
     * Counts in a thread of this isolate that exits, as {@link #onlyTheFirstIsolateRecords} needs,
     * and tells whether this isolate records: 1 if it does, 0 if not, and -1 if the wait for the
     * thread was interrupted.
     */
    @CEntryPoint(include = CEntryPoint.NotIncludedAutomatically.class, publishAs = CEntryPoint.Publish.NotPublished)
    private static int countInIsolate(@SuppressWarnings("unused") IsolateThread thread, int counterIndex) {
        Thread counting = new Thread(() -> count(counterIndex, COUNTS_PER_THREAD));
        counting.start();
        try {
            counting.join();
        } catch (InterruptedException e) {
            return -1;
        }
        return ProfileRecordingIsolate.records() ? 1 : 0;
    }

    @TargetClass(BranchProfileRecorder.class)
    static final class Branches {
        // Checkstyle: stop
        @Alias //
        static int COUNTERS_PER_BRANCH;
        @Alias //
        static int TRUE_OFFSET;
        @Alias @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.None, isFinal = true) //
        static BranchProfileKey REACHABILITY_PLACEHOLDER;
        // Checkstyle: resume

        @Alias
        static native Pointer spillCounts();

        @Alias
        static native int registeredSlots();
    }

    @TargetClass(BranchProfileThreadCounters.class)
    static final class Counters {
        // Checkstyle: stop
        @Alias @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.None, isFinal = true) //
        static FastThreadLocalWord<Pointer> BLOCK;
        // Checkstyle: resume
    }
}
