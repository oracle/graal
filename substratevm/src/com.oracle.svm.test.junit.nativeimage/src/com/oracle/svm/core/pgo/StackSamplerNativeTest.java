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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.word.Pointer;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.thread.RecurringCallbackSupport;
import com.oracle.svm.core.thread.RecurringCallbackSupport.RecurringCallbackTimer;
import com.oracle.svm.core.thread.ThreadListenerSupport;
import com.oracle.svm.guest.staging.core.thread.ThreadListener;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalObject;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.test.junit.nativeimage.StackSamplerDeepStacks;
import com.oracle.svm.test.junit.nativeimage.StackSamplerInitializers;

/**
 * Tests of the stack sampler of a {@code --pgo-instrument} image on a real image: the walker that
 * records a truncated stack, the decoding of a stack that leaves the image code, the reuse of the
 * tables of exited threads, and the lifecycle of the sampler on a thread. Only the threads of a
 * sampling image have a sample table, so the tests need such an image.
 * <p>
 * The tests reach the sampler's private code through {@link Alias} declarations. The sampler
 * samples the test thread too, at any safepoint, so a test that reads the scratch area of the
 * walker or writes stacks into a table uses stacks of its own that no sample of the sampler can
 * equal, and reads its own results only.
 */
public class StackSamplerNativeTest {
    /** The marker in the top byte of the first address of the stacks that a test writes: no code or data address has it. */
    private static final long TABLE_FILL_STACKS = 0x41L << 56;
    private static final long BURST_STACKS = 0x42L << 56;
    /** An address that is in no code of the image. */
    private static final long OUTSIDE_THE_IMAGE = 16;
    /** Threads that each start of the burst test runs at the same time, and its rounds. */
    private static final int BURST_THREADS = 8;
    private static final int BURST_ROUNDS = 3;
    private static final int BURST_STACKS_PER_THREAD = 50;
    /** Threads that the test of the table of a thread that filled it starts after it. */
    private static final int SEQUENTIAL_THREADS = 20;
    /** Threads, one after the other, that each fill their table in the test of the bounded memory. */
    private static final int FILLING_THREADS = 8;
    private static final long REGULAR_CALLBACK_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(1);
    /** Samples that a spin of 600 ms must give at least: the sampler's interval is 10 ms. */
    private static final long MIN_SAMPLES_OF_A_SPIN = 5;
    private static final long PAUSE_FOR_THREAD_EXIT_MILLIS = 200;
    /** A stack depth between the 64 frames that the sampler once recorded and {@link Recorder#MAX_FRAMES}. */
    private static final int SEVERAL_HUNDRED_FRAMES = 300;
    private static final String RECURSE_UNDER_THE_JDK = "Lcom/oracle/svm/core/pgo/StackSamplerNativeTest;.recurseUnderTheJdk(I)I";
    private static final String RECURSE_INLINED_UNDER_THE_JDK = "L" + StackSamplerDeepStacks.class.getName().replace('.', '/') + ";.recurseInlinedUnderTheJdk(ILjava/util/function/IntSupplier;)I";

    /** What {@link #recurse} saw in the scratch area of the walker. */
    private static volatile long observedLength;
    private static volatile long observedTruncated;
    private static volatile long observedMarkerSlot;
    private static volatile boolean observedZeroBeforeEnd;
    private static volatile long[] observedChain;
    /** Counts the runs of the regular callback of {@link #regularCallbackStillSleepsDuringClassInitialization}. */
    private static volatile long regularCallbackRuns;

    @Before
    public void requireSamplingImage() {
        Assume.assumeTrue(ImageInfo.inImageCode());
        Assume.assumeTrue("threads have stack-sample tables only in a sampling --pgo-instrument image", StackSampleRecorder.currentTableForTesting().isNonNull());
    }

    /** Walks the stack of the current thread at {@code depth} frames of this method, and reads what the walker wrote. */
    @NeverInline("The walk needs one physical frame for each level")
    private static int recurse(int depth) {
        if (depth == 0) {
            Pointer table = StackSampleRecorder.currentTableForTesting();
            Callback.walk(table);
            int length = (int) table.readLong(Recorder.SCRATCH_LENGTH);
            long[] chain = new long[length];
            for (int i = 0; i < length; i++) {
                chain[i] = table.readLong(Recorder.SCRATCH_OFFSET + i * Long.BYTES);
            }
            boolean zeroBeforeEnd = false;
            for (int i = 0; i < length - 1; i++) {
                zeroBeforeEnd |= chain[i] == Recorder.TRUNCATION_MARKER;
            }
            observedLength = length;
            observedTruncated = table.readLong(Recorder.SCRATCH_TRUNCATED);
            observedMarkerSlot = length > Recorder.MAX_FRAMES ? chain[Recorder.MAX_FRAMES] : -1;
            observedZeroBeforeEnd = zeroBeforeEnd;
            observedChain = chain;
            return 0;
        }
        return recurse(depth - 1) + 1;
    }

    /**
     * Like {@link #recurse}, but walks from under a frame of the JDK, {@link Optional#orElseGet}.
     * The decoding drops the frames of the Native Image runtime on top of a stack, which the frames
     * of this class, in its package, look like; the frame of the JDK ends them, so the frames of
     * this method below it stay in the decoded stack.
     */
    @NeverInline("The walk needs one physical frame for each level")
    private static int recurseUnderTheJdk(int depth) {
        if (depth == 0) {
            return Optional.<Integer> empty().orElseGet(() -> recurse(0));
        }
        return recurseUnderTheJdk(depth - 1) + 1;
    }

    /**
     * A walk that finds more frames than the sampler records ends its chain with the truncation
     * marker, which the table keeps apart from the same frames of a complete stack and which the
     * decoding turns into a truncated sample. The stack is a real one, deeper than the maximum.
     */
    @Test
    public void walkOfADeepStackEndsWithTheTruncationMarker() {
        recurse(Recorder.MAX_FRAMES * 3);
        Assert.assertEquals(Recorder.MAX_FRAMES + 1, observedLength);
        Assert.assertEquals(1, observedTruncated);
        Assert.assertEquals(Recorder.TRUNCATION_MARKER, observedMarkerSlot);
        Assert.assertFalse("the marker is only the last entry", observedZeroBeforeEnd);
    }

    /** A walk of a shallow stack has no marker. */
    @Test
    public void walkOfAShallowStackHasNoMarker() throws InterruptedException {
        Thread thread = new Thread(() -> recurse(2));
        thread.start();
        thread.join();
        Assert.assertTrue("length " + observedLength, observedLength > 0 && observedLength <= Recorder.MAX_FRAMES);
        Assert.assertEquals(0, observedTruncated);
        Assert.assertEquals(-1, observedMarkerSlot);
        Assert.assertFalse(observedZeroBeforeEnd);
        Assert.assertNotEquals(Recorder.TRUNCATION_MARKER, observedChain[observedChain.length - 1]);
    }

    /** A walk of a stack of several hundred frames, as deep as real applications go, keeps the whole stack. */
    @Test
    public void walkOfAStackOfSeveralHundredFramesHasNoMarker() throws InterruptedException {
        Thread thread = new Thread(() -> recurse(SEVERAL_HUNDRED_FRAMES));
        thread.start();
        thread.join();
        Assert.assertTrue("length " + observedLength, observedLength > SEVERAL_HUNDRED_FRAMES && observedLength <= Recorder.MAX_FRAMES);
        Assert.assertEquals(0, observedTruncated);
        Assert.assertEquals(-1, observedMarkerSlot);
    }

    private static void writeScratch(Pointer table, long[] addresses, boolean truncated) {
        table.writeLong(Recorder.SCRATCH_LENGTH, addresses.length);
        table.writeLong(Recorder.SCRATCH_TRUNCATED, truncated ? 1 : 0);
        for (int i = 0; i < addresses.length; i++) {
            table.writeLong(Recorder.SCRATCH_OFFSET + i * Long.BYTES, addresses[i]);
        }
    }

    private static long[] withLast(long[] chain, long last) {
        long[] result = java.util.Arrays.copyOf(chain, chain.length + 1);
        result[chain.length] = last;
        return result;
    }

    private static long[] withFirst(long first, long[] chain) {
        long[] result = new long[chain.length + 1];
        result[0] = first;
        System.arraycopy(chain, 0, result, 1, chain.length);
        return result;
    }

    /** Decodes every table with the sampling stopped, as the dump does, and starts it again. */
    private static List<StackSampleRecorder.DecodedSample> decodeAll() {
        return decodeAll(null);
    }

    /**
     * Decodes as {@link #decodeAll()} does, calling {@code beforeTable} with the index of each
     * table before that table is decoded; it may throw to make that table fail.
     */
    private static List<StackSampleRecorder.DecodedSample> decodeAll(IntConsumer beforeTable) {
        StackSampleRecorder.stopSampling();
        try {
            return Recorder.decodeSamples(beforeTable);
        } finally {
            Recorder.stopped = false;
        }
    }

    /**
     * An address outside the code of the image, such as one of runtime-compiled code, does not
     * cut the decoding to a stack that looks complete: the part before it is a truncated sample,
     * counted as cut, and a stack that starts outside the image code is discarded and counted.
     * A chain that ends with the marker decodes to a truncated sample without either count.
     */
    @Test
    public void decodingMarksStacksThatLeaveTheImageCode() throws InterruptedException {
        long[][] chains = new long[1][];
        Thread thread = new Thread(() -> {
            recurse(1);
            long[] real = observedChain;
            Pointer table = StackSampleRecorder.currentTableForTesting();
            chains[0] = real;
            writeScratch(table, withLast(real, OUTSIDE_THE_IMAGE), false);
            Callback.record(table);
            writeScratch(table, withFirst(OUTSIDE_THE_IMAGE, real), false);
            Callback.record(table);
            writeScratch(table, withLast(real, Recorder.TRUNCATION_MARKER), true);
            Callback.record(table);
        });
        thread.start();
        thread.join();
        Assert.assertNotNull(chains[0]);

        List<StackSampleRecorder.DecodedSample> samples = decodeAll();
        StackSampleRecorder.Statistics statistics = StackSampleRecorder.statistics(samples.size());
        Assert.assertTrue("cut samples " + statistics.cutSamples(), statistics.cutSamples() >= 1);
        Assert.assertTrue("discarded samples " + statistics.discardedSamples(), statistics.discardedSamples() >= 1);
        Assert.assertTrue(statistics.unresolvedAddresses() >= 2);
        /* The two chains that keep their frames give truncated samples of the thread's real frames. */
        long truncatedThreadStacks = samples.stream().filter(sample -> sample.truncated() && sample.context()[0].methodDescriptor().startsWith("Ljava/lang/Thread;")).count();
        Assert.assertTrue("truncated samples of the thread's stack: " + truncatedThreadStacks, truncatedThreadStacks >= 1);
    }

    /** Walks at {@code depth} frames of {@code recursion} in a new thread and records the walk in the thread's table. */
    private static void walkAndRecordInANewThread(java.util.function.IntUnaryOperator recursion, int depth) throws InterruptedException {
        Thread thread = new Thread(() -> {
            recursion.applyAsInt(depth);
            Pointer table = StackSampleRecorder.currentTableForTesting();
            writeScratch(table, observedChain, observedTruncated != 0);
            Callback.record(table);
        });
        thread.start();
        thread.join();
    }

    /** The frames of {@code sample} that are frames of the method {@code descriptor}. */
    private static long framesOf(StackSampleRecorder.DecodedSample sample, String descriptor) {
        return java.util.Arrays.stream(sample.context()).filter(frame -> frame.methodDescriptor().equals(descriptor)).count();
    }

    /** A real stack of several hundred frames decodes to a complete stack with all of them. */
    @Test
    public void stackOfSeveralHundredFramesDecodesWhole() throws InterruptedException {
        walkAndRecordInANewThread(StackSamplerNativeTest::recurseUnderTheJdk, SEVERAL_HUNDRED_FRAMES);
        Assert.assertEquals("the walk was cut", 0, observedTruncated);
        long whole = decodeAll().stream().filter(sample -> !sample.truncated() && framesOf(sample, RECURSE_UNDER_THE_JDK) > SEVERAL_HUNDRED_FRAMES).count();
        Assert.assertTrue("complete samples with the " + SEVERAL_HUNDRED_FRAMES + " frames of the recursion: " + whole, whole >= 1);
    }

    /**
     * A stack that decodes to more frames than the iprof parser accepts keeps that many inner
     * frames, as a truncated stack: the walk records {@link Recorder#MAX_FRAMES} physical frames,
     * which stand for {@link StackSamplerDeepStacks#FRAMES_PER_PHYSICAL_FRAME} times more frames.
     */
    @Test
    public void stackThatDecodesToMoreFramesThanTheParserAcceptsIsCut() throws InterruptedException {
        Assert.assertTrue((long) Recorder.MAX_FRAMES * StackSamplerDeepStacks.FRAMES_PER_PHYSICAL_FRAME > IprofFormat.MAX_SAMPLED_STACK_DEPTH);
        walkAndRecordInANewThread(depth -> StackSamplerDeepStacks.recurseInlinedUnderTheJdk(depth, () -> recurse(0)), Recorder.MAX_FRAMES * 2);
        Assert.assertEquals("the walk was not cut", 1, observedTruncated);
        List<StackSampleRecorder.DecodedSample> samples = decodeAll();
        for (StackSampleRecorder.DecodedSample sample : samples) {
            Assert.assertTrue("a sample of " + sample.context().length + " frames", sample.context().length <= IprofFormat.MAX_SAMPLED_STACK_DEPTH);
        }
        long cut = samples.stream().filter(sample -> sample.truncated() && sample.context().length == IprofFormat.MAX_SAMPLED_STACK_DEPTH &&
                        framesOf(sample, RECURSE_INLINED_UNDER_THE_JDK) > 0).count();
        Assert.assertTrue("samples of the recursion cut at " + IprofFormat.MAX_SAMPLED_STACK_DEPTH + " frames: " + cut, cut >= 1);
    }

    /** The first address of the stack of bucket {@code bucket} of {@code table}, or 0 for an empty bucket. */
    private static long firstAddress(Pointer table, int bucket) {
        Pointer buckets = table.readWord(Recorder.BUCKETS_OFFSET);
        int base = bucket * Recorder.BUCKET_BYTES;
        if (buckets.readInt(base + Recorder.BUCKET_LENGTH) == 0) {
            return 0;
        }
        Pointer arena = table.readWord(Recorder.ARENA_OFFSET);
        return arena.readLong((int) buckets.readLong(base + Recorder.BUCKET_ARENA) * Long.BYTES);
    }

    /** The samples in {@code table} of the stacks whose first address has {@code marker} in its top byte. */
    private static long samplesOfStacksMarked(Pointer table, long marker) {
        Pointer buckets = table.readWord(Recorder.BUCKETS_OFFSET);
        long samples = 0;
        for (int bucket = 0; bucket <= table.readLong(Recorder.BUCKET_MASK_OFFSET); bucket++) {
            long first = firstAddress(table, bucket);
            if (first != 0 && (first & (0xFFL << 56)) == marker) {
                samples += buckets.readLong(bucket * Recorder.BUCKET_BYTES + Recorder.BUCKET_COUNT);
            }
        }
        return samples;
    }

    /** Records the stack {@code index} of {@code owner}, which has {@link Recorder#MAX_FRAMES} frames and its own first address. */
    private static void recordStack(Pointer table, long marker, long owner, int index) {
        long first = marker | (owner << 32) | ((long) index << 8);
        long[] stack = new long[Recorder.MAX_FRAMES];
        for (int frame = 0; frame < stack.length; frame++) {
            stack[frame] = first + frame;
        }
        writeScratch(table, stack, false);
        Callback.record(table);
    }

    /**
     * Threads that fill their table, one after the other, do not leave a table each behind: the
     * samples of a table that is too full go to the shared aggregate table when its thread exits
     * and the table is reused. The native memory of the tables stays bounded, and every sample is
     * kept or counted as dropped: the samples in buckets plus the dropped ones are all of them.
     */
    @Test
    public void threadsThatFillTheirTablesLeaveBoundedMemoryAndLoseNoSample() throws InterruptedException {
        long[] before = StackSampleRecorder.keptAndDroppedForTesting(TABLE_FILL_STACKS);
        long bytesBefore = StackSampleRecorder.tableBytesForTesting();
        long stacksPerThread = Recorder.MAX_ARENA_LONGS / Recorder.MAX_FRAMES + 40;
        for (int i = 0; i < FILLING_THREADS; i++) {
            int owner = i + 1;
            Thread filler = new Thread(() -> {
                /* Filling the table takes longer than the sampling interval: no walk of the sampler may replace a stack in the scratch area. */
                sampler().afterThreadRun();
                Pointer table = StackSampleRecorder.currentTableForTesting();
                for (int stack = 0; stack < stacksPerThread; stack++) {
                    recordStack(table, TABLE_FILL_STACKS, owner, stack);
                }
            });
            filler.start();
            filler.join();
            Thread.sleep(PAUSE_FOR_THREAD_EXIT_MILLIS);
        }
        long[] after = StackSampleRecorder.keptAndDroppedForTesting(TABLE_FILL_STACKS);
        long kept = after[0] - before[0];
        long dropped = after[1] - before[1];
        Assert.assertTrue("no sample was kept", kept > 0);
        Assert.assertTrue("no sample was dropped", dropped > 0);
        Assert.assertEquals("kept " + kept + " + dropped " + dropped, FILLING_THREADS * stacksPerThread, kept + dropped);
        /* The aggregate table and one more table at most, not one table at the caps for each thread. */
        long tableAtItsCaps = Recorder.ALLOCATION_BYTES + (long) Recorder.MAX_BUCKETS * Recorder.BUCKET_BYTES + (long) Recorder.MAX_ARENA_LONGS * Long.BYTES;
        long growth = StackSampleRecorder.tableBytesForTesting() - bytesBefore;
        Assert.assertTrue("the tables grew by " + growth + " bytes for " + FILLING_THREADS + " filling threads", growth <= 2 * tableAtItsCaps);
    }

    /** A thread that starts after a thread filled its table gets a table that drops nothing. */
    @Test
    public void threadAfterAFilledTableDropsNothing() throws InterruptedException {
        Thread filler = new Thread(() -> {
            sampler().afterThreadRun();
            Pointer table = StackSampleRecorder.currentTableForTesting();
            for (int stack = 0; stack < Recorder.MAX_ARENA_LONGS / Recorder.MAX_FRAMES + 40; stack++) {
                recordStack(table, TABLE_FILL_STACKS, 100, stack);
            }
        });
        filler.start();
        filler.join();
        Thread.sleep(PAUSE_FOR_THREAD_EXIT_MILLIS);
        for (int i = 0; i < SEQUENTIAL_THREADS; i++) {
            int thread = i;
            long[] dropped = new long[1];
            Thread started = new Thread(() -> {
                Pointer table = StackSampleRecorder.currentTableForTesting();
                long before = table.readLong(Recorder.DROPPED_OFFSET);
                recordStack(table, TABLE_FILL_STACKS, 2, thread);
                dropped[0] = table.readLong(Recorder.DROPPED_OFFSET) - before;
            });
            started.start();
            started.join();
            Assert.assertEquals("thread " + i + " dropped its stack", 0, dropped[0]);
        }
    }

    /**
     * A table whose decoding fails costs the samples of that table only: the decoding counts it and
     * returns the other tables. The test fails each table in turn, by throwing before its decoding.
     */
    @Test
    public void failureToDecodeOneTableLosesOnlyThatTable() throws InterruptedException {
        walkAndRecordInANewThread(StackSamplerNativeTest::recurseUnderTheJdk, SEVERAL_HUNDRED_FRAMES);
        Thread.sleep(PAUSE_FOR_THREAD_EXIT_MILLIS);
        int[] calls = new int[1];
        int baseline = decodeAll(_ -> calls[0]++).size();
        Assert.assertEquals(0, StackSampleRecorder.failedTables());
        Assert.assertTrue("decoded stacks " + baseline, baseline > 0);
        Assert.assertEquals(StackSampleRecorder.tableCountForTesting(), calls[0]);
        boolean lostSomething = false;
        for (int failing = 0; failing < calls[0]; failing++) {
            int failingTable = failing;
            List<StackSampleRecorder.DecodedSample> samples = decodeAll(index -> {
                if (index == failingTable) {
                    throw new OutOfMemoryError("test");
                }
            });
            Assert.assertEquals("failed tables when table " + failing + " fails", 1, StackSampleRecorder.failedTables());
            Assert.assertTrue(samples.size() <= baseline);
            lostSomething |= samples.size() < baseline;
        }
        Assert.assertTrue("no failing table held a stack of its own", lostSomething);
        Assert.assertEquals(baseline, decodeAll().size());
        Assert.assertEquals(0, StackSampleRecorder.failedTables());
    }

    /**
     * A regular callback that takes the slot of the sampler's background callback, or finds the
     * slot taken, is noted, so that the dump can warn.
     */
    @Test
    public void callbackThatTakesTheSamplersSlotIsNoted() throws InterruptedException {
        Assume.assumeTrue("the sampler arms a background callback only if recurring callbacks are on", RecurringCallbackSupport.isEnabled());
        StackSampleRecorder recorder = sampler();
        boolean[] noted = new boolean[3];
        Thread thread = new Thread(() -> {
            Support.backgroundCallbackDisplaced = false;
            /* The sampler is armed: a regular callback takes its slot. */
            RecurringCallbackSupport.installCallback(REGULAR_CALLBACK_INTERVAL_NANOS, _ -> {
            });
            noted[0] = RecurringCallbackSupport.isBackgroundCallbackDisplaced();
            RecurringCallbackSupport.uninstallCallback();
            /* The sampler arms itself after a regular callback: it finds the slot taken. */
            recorder.afterThreadRun();
            Support.backgroundCallbackDisplaced = false;
            noted[1] = RecurringCallbackSupport.isBackgroundCallbackDisplaced();
            RecurringCallbackSupport.installCallback(REGULAR_CALLBACK_INTERVAL_NANOS, _ -> {
            });
            recorder.beforeThreadRun();
            noted[2] = RecurringCallbackSupport.isBackgroundCallbackDisplaced();
            RecurringCallbackSupport.uninstallCallback();
        });
        thread.start();
        thread.join();
        Assert.assertTrue("a regular callback took the slot of the sampler without a note", noted[0]);
        Assert.assertFalse("the note was set without a displacement", noted[1]);
        Assert.assertTrue("the sampler found the slot taken without a note", noted[2]);
    }

    /**
     * A burst of threads that run at the same time and exit, again and again, takes no more tables
     * than the threads of one burst need, and the tables hold every stack of every burst, because
     * a table keeps the stacks of its earlier threads.
     */
    @Test
    public void burstsOfThreadsReuseTheTablesAndKeepEverySample() throws InterruptedException {
        Map<Long, Long> lastSamplesByTable = new HashMap<>();
        Set<Long> tables = new HashSet<>();
        for (int round = 0; round < BURST_ROUNDS; round++) {
            CyclicBarrier allRunning = new CyclicBarrier(BURST_THREADS);
            long[][] results = new long[BURST_THREADS][2];
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < BURST_THREADS; i++) {
                int thread = i;
                int owner = round * BURST_THREADS + i + 1;
                Thread started = new Thread(() -> {
                    /* No walk of the sampler may replace a stack in the scratch area; the test counts every stack. */
                    sampler().afterThreadRun();
                    Pointer table = StackSampleRecorder.currentTableForTesting();
                    for (int stack = 0; stack < BURST_STACKS_PER_THREAD; stack++) {
                        recordStack(table, BURST_STACKS, owner, stack);
                    }
                    try {
                        allRunning.await();
                    } catch (InterruptedException | BrokenBarrierException e) {
                        throw new AssertionError(e);
                    }
                    results[thread][0] = table.rawValue();
                    results[thread][1] = samplesOfStacksMarked(table, BURST_STACKS);
                });
                threads.add(started);
                started.start();
            }
            for (Thread thread : threads) {
                thread.join();
            }
            Set<Long> inRound = new HashSet<>();
            for (long[] result : results) {
                Assert.assertNotEquals(0, result[0]);
                Assert.assertTrue("two threads of a round had the same table", inRound.add(result[0]));
                tables.add(result[0]);
                lastSamplesByTable.put(result[0], result[1]);
            }
            Thread.sleep(PAUSE_FOR_THREAD_EXIT_MILLIS);
        }
        Assert.assertTrue(tables.size() + " tables for bursts of " + BURST_THREADS + " threads", tables.size() <= BURST_THREADS + 2);
        long total = 0;
        for (long samples : lastSamplesByTable.values()) {
            total += samples;
        }
        Assert.assertEquals((long) BURST_ROUNDS * BURST_THREADS * BURST_STACKS_PER_THREAD, total);
    }

    /** A thread that attaches while the dump has stopped the sampling takes no table. */
    @Test
    public void threadThatStartsAfterTheSamplingStoppedHasNoTable() throws InterruptedException {
        long[] table = {-1};
        Recorder.stopped = true;
        try {
            Thread thread = new Thread(() -> table[0] = StackSampleRecorder.currentTableForTesting().rawValue());
            thread.start();
            thread.join();
        } finally {
            Recorder.stopped = false;
        }
        Assert.assertEquals(0, table[0]);
        Thread after = new Thread(() -> table[0] = StackSampleRecorder.currentTableForTesting().rawValue());
        after.start();
        after.join();
        Assert.assertNotEquals(0, table[0]);
    }

    /**
     * The sampler's callback ends with the thread's Java code and starts again with the next:
     * when the main thread is handed over, the launcher thread runs {@code afterThreadRun} and
     * the new thread {@code beforeThreadRun}, and the first thread must not keep an armed callback.
     */
    @Test
    public void callbackIsDisarmedWhenTheThreadsJavaCodeEnds() throws InterruptedException {
        Assume.assumeTrue("the sampler arms a background callback only if recurring callbacks are on", RecurringCallbackSupport.isEnabled());
        StackSampleRecorder recorder = sampler();
        boolean[] armed = new boolean[3];
        RecurringCallbackTimer[] timers = new RecurringCallbackTimer[2];
        Thread thread = new Thread(() -> {
            timers[0] = Support.backgroundTimerTL.get();
            armed[0] = timers[0] != null;
            recorder.afterThreadRun();
            armed[1] = Support.backgroundTimerTL.get() != null;
            recorder.beforeThreadRun();
            timers[1] = Support.backgroundTimerTL.get();
            armed[2] = timers[1] != null;
        });
        thread.start();
        thread.join();
        Assert.assertTrue("the thread starts armed", armed[0]);
        Assert.assertFalse("afterThreadRun leaves the callback armed", armed[1]);
        Assert.assertTrue("beforeThreadRun does not arm the callback", armed[2]);
        Assert.assertNotSame(timers[0], timers[1]);
    }

    /** The samples that the current thread's table holds. */
    private static long samplesOfThisThread() {
        return StackSampleRecorder.currentTableForTesting().readLong(Recorder.SAMPLES_OFFSET);
    }

    /** The sampler among the thread listeners of the image. */
    private static StackSampleRecorder sampler() {
        for (ThreadListener listener : SubstrateUtil.cast(ThreadListenerSupport.get(), Listeners.class).listeners) {
            if (listener instanceof StackSampleRecorder recorder) {
                return recorder;
            }
        }
        throw new AssertionError("the sampler is not a thread listener");
    }

    /**
     * A thread that detaches without {@code afterThreadExit}, such as one whose Thread object
     * could not be created, gives its table back in {@code beforeThreadDetach} and is disarmed.
     * The test calls it on a running thread, then gives the thread a table again.
     */
    @Test
    public void detachReturnsTheTable() throws InterruptedException {
        StackSampleRecorder recorder = sampler();
        boolean[] released = new boolean[2];
        Thread thread = new Thread(() -> {
            recorder.beforeThreadDetach(CurrentIsolate.getCurrentThread());
            released[0] = StackSampleRecorder.currentTableIfAnyForTesting().isNull();
            released[1] = Support.backgroundTimerTL.get() == null;
            recorder.beforeThreadRun();
        });
        thread.start();
        thread.join();
        Assert.assertTrue("beforeThreadDetach kept the table", released[0]);
        Assert.assertTrue("beforeThreadDetach left the callback armed", released[1]);
    }

    /** Spins outside a class initializer, and returns the samples that the thread's table gained. */
    @NeverInline("The spin must keep its safepoint checks")
    private static long spinAndCountSamples() {
        long before = samplesOfThisThread();
        StackSamplerInitializers.spin();
        return samplesOfThisThread() - before;
    }

    /**
     * The sampler keeps sampling while its thread runs a class initializer at run time. Recurring
     * callbacks are suspended there, but the sampler's callback is a background callback, which
     * does not depend on what a regular callback may interrupt.
     */
    @Test
    public void samplerSamplesDuringClassInitialization() {
        Assume.assumeTrue("the sampler arms a background callback only if recurring callbacks are on", RecurringCallbackSupport.isEnabled());
        Assume.assumeTrue("this thread runs the sampler's callback", Support.backgroundTimerTL.get() != null);
        long control = spinAndCountSamples();
        Assume.assumeTrue("the sampler took " + control + " samples of a spin outside a class initializer", control >= MIN_SAMPLES_OF_A_SPIN);
        StackSamplerInitializers.meter = StackSamplerNativeTest::samplesOfThisThread;
        long before = System.nanoTime();
        StackSamplerInitializers.Metered.touch();
        Assume.assumeTrue("the class was initialized at build time", StackSamplerInitializers.Metered.STARTED_AT >= before);
        Assert.assertTrue("samples taken in the class initializer: " + StackSamplerInitializers.Metered.GAINED + ", outside: " + control,
                        StackSamplerInitializers.Metered.GAINED >= MIN_SAMPLES_OF_A_SPIN);
    }

    /** A regular callback still does not run in a class initializer. */
    @Test
    public void regularCallbackStillSleepsDuringClassInitialization() {
        Assume.assumeTrue("recurring callbacks are on in a sampling --pgo-instrument image", RecurringCallbackSupport.isEnabled());
        RecurringCallbackSupport.installCallback(REGULAR_CALLBACK_INTERVAL_NANOS, _ -> regularCallbackRuns++);
        try {
            long start = System.nanoTime();
            long end = start + TimeUnit.MILLISECONDS.toNanos(100);
            while (System.nanoTime() < end && regularCallbackRuns < 5) {
                Thread.onSpinWait();
            }
            Assume.assumeTrue("the regular callback did not run outside a class initializer", regularCallbackRuns >= 5);
            StackSamplerInitializers.meter = () -> regularCallbackRuns;
            long before = System.nanoTime();
            StackSamplerInitializers.MeteredAgain.touch();
            Assume.assumeTrue("the class was initialized at build time", StackSamplerInitializers.MeteredAgain.STARTED_AT >= before);
            /* The callback may run once as the class initializer ends; it would have run hundreds of times. */
            long during = StackSamplerInitializers.MeteredAgain.GAINED;
            Assert.assertTrue("the regular callback ran " + during + " times in a class initializer", during <= 1);
        } finally {
            RecurringCallbackSupport.uninstallCallback();
        }
    }

    @TargetClass(StackSampleRecorder.class)
    static final class Recorder {
        // Checkstyle: stop
        @Alias //
        static int MAX_FRAMES;
        @Alias //
        static long TRUNCATION_MARKER;
        @Alias //
        static int SAMPLES_OFFSET;
        @Alias //
        static int DROPPED_OFFSET;
        @Alias //
        static int BUCKETS_OFFSET;
        @Alias //
        static int BUCKET_MASK_OFFSET;
        @Alias //
        static int ARENA_OFFSET;
        @Alias //
        static int BUCKET_BYTES;
        @Alias //
        static int BUCKET_LENGTH;
        @Alias //
        static int BUCKET_COUNT;
        @Alias //
        static int BUCKET_ARENA;
        @Alias //
        static int MAX_ARENA_LONGS;
        @Alias //
        static int MAX_BUCKETS;
        @Alias //
        static int ALLOCATION_BYTES;
        @Alias //
        static int SCRATCH_OFFSET;
        @Alias //
        static int SCRATCH_TRUNCATED;
        @Alias //
        static int SCRATCH_LENGTH;
        /** Set by the dump when it starts; the tests set it to stop the sampling and reset it. */
        @Alias //
        static boolean stopped;
        // Checkstyle: resume

        @Alias
        static native List<StackSampleRecorder.DecodedSample> decodeSamples(IntConsumer beforeTable);
    }

    @TargetClass(className = "com.oracle.svm.core.pgo.StackSampleRecorder", innerClass = "SampleCallback")
    static final class Callback {
        @Alias
        static native void walk(Pointer table);

        @Alias
        static native void record(Pointer table);
    }

    @TargetClass(ThreadListenerSupport.class)
    static final class Listeners {
        @Alias //
        ThreadListener[] listeners;
    }

    @TargetClass(RecurringCallbackSupport.class)
    static final class Support {
        @Alias @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.None, isFinal = true) //
        static FastThreadLocalObject<RecurringCallbackTimer> backgroundTimerTL;
        @Alias //
        static boolean backgroundCallbackDisplaced;
    }
}
