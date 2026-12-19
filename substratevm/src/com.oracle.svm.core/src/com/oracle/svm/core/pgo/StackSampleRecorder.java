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
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.Threading;
import org.graalvm.nativeimage.c.function.CodePointer;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.code.CodeInfoDecoder;
import com.oracle.svm.core.code.CodeInfoTable;
import com.oracle.svm.core.code.FrameInfoQueryResult;
import com.oracle.svm.core.deopt.DeoptimizedFrame;
import com.oracle.svm.core.stack.JavaStackWalker;
import com.oracle.svm.core.stack.ParameterizedStackFrameVisitor;
import com.oracle.svm.core.thread.JavaSpinLockUtils;
import com.oracle.svm.core.thread.RecurringCallbackSupport;
import com.oracle.svm.guest.staging.c.CGlobalData;
import com.oracle.svm.guest.staging.c.CGlobalDataFactory;
import com.oracle.svm.guest.staging.core.code.CodeInfo;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.guest.staging.core.UnmanagedMemoryUtil;
import com.oracle.svm.guest.staging.core.memory.UntrackedNullableNativeMemory;
import com.oracle.svm.guest.staging.core.thread.ThreadListener;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalFactory;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalInt;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalWord;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.guest.staging.option.RuntimeOptionKey;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.graal.compiler.options.Option;
import jdk.internal.misc.Unsafe;
import jdk.vm.ci.meta.MetaUtil;

/**
 * Periodic call-stack sampler of a {@code --pgo-instrument} image.
 * <p>
 * Every Java thread registers a recurring callback that walks its own stack and records the return
 * addresses. Recurring callbacks must not allocate on the Java heap, so each thread aggregates its
 * raw address chains in a private native hash table (open addressing, an address arena, sample
 * counts); tables are linked into a global list when created and read at dump time, when addresses
 * are decoded into method/BCI frames including inlined frames. A table starts small and grows: its
 * buckets double when it is half full, up to {@link #MAX_BUCKETS}, and its arena doubles when a new
 * stack does not fit, up to {@link #MAX_ARENA_LONGS}; a new stack that would take a table past a
 * cap, or that finds no native memory for the table to grow, is dropped and counted. A table is
 * never freed: when its thread exits, it waits in a free list for the next thread that starts,
 * which records into it after the samples it already holds. A table that dropped a stack, or that
 * holds more than half of what it can hold at its caps, when its thread exits is first emptied: its
 * samples are folded into one shared aggregate table with the same caps (what does not fit there is
 * counted as dropped) and the table, back at its initial size, goes to the free list. So the tables
 * take as much memory as the most threads that ran at one time needed, plus the aggregate, however
 * many threads come and go, and every sample is kept or counted as dropped.
 * <p>
 * Because the samples come from the very image that will be profiled, every frame resolves against
 * the same methods, unlike stacks recorded by another build.
 */
public final class StackSampleRecorder implements ThreadListener {

    /** The run-time options of the stack sampler. */
    public static final class Options {
        @Option(help = "Sampling interval in milliseconds for call-stack samples in a --pgo-instrument image. 0 disables sampling and allocates no sample tables. " +
                        "JFR execution sampling or another recurring callback takes a thread's callback slot from the sampler, which then takes no samples of that thread; a warning says so.")//
        public static final RuntimeOptionKey<Long> PGOSamplingIntervalMillis = new RuntimeOptionKey<>(10L);
    }

    /**
     * Return addresses recorded per sample; deeper frames are truncated (outermost dropped). A
     * truncated sample ends with {@link #TRUNCATION_MARKER}, one entry more than this.
     */
    private static final int MAX_FRAMES = 512;
    /** Last entry of a truncated address chain: the frames after it are not recorded; never a code address. */
    private static final long TRUNCATION_MARKER = 0;

    /*
     * Per-thread table: one zero-initialized block with the header and the scratch of the walk, and
     * two blocks that grow (native memory):
     *   header: nextTable(8) samples(8) dropped(8) truncated(8) arenaUsed(8) nextFreeTable(8) distinctStacks(8)
     *           buckets(8) bucketMask(8) arena(8) arenaCapacity(8)
     *   scratch: addresses [0, MAX_FRAMES], truncated flag, length
     *   buckets[bucketMask + 1]: hash(4) length(4) count(8) arenaOffset(8)   = 24 bytes each
     *   arena[arenaCapacity]: recorded addresses
     */
    private static final int NEXT_OFFSET = 0;
    private static final int SAMPLES_OFFSET = 8;
    private static final int DROPPED_OFFSET = 16;
    private static final int TRUNCATED_OFFSET = 24;
    /** Longs of the arena in use. */
    private static final int ARENA_USED_OFFSET = 32;
    /** Link of the free list ({@link #FREE_TABLES}); the list of all tables uses {@link #NEXT_OFFSET}. */
    private static final int NEXT_FREE_OFFSET = 40;
    /** Number of buckets in use. */
    private static final int DISTINCT_OFFSET = 48;
    /** The bucket array; replaced when it grows. */
    private static final int BUCKETS_OFFSET = 56;
    /** Number of buckets minus one; the number is a power of two. */
    private static final int BUCKET_MASK_OFFSET = 64;
    /** The arena; replaced when it grows. */
    private static final int ARENA_OFFSET = 72;
    /** Longs the arena holds. */
    private static final int ARENA_CAPACITY_OFFSET = 80;
    private static final int HEADER_BYTES = 88;
    /** Buckets of a fresh table (192 KB). */
    private static final int INITIAL_BUCKETS = 8_192;
    /** Most buckets of a table (1.5 MB): it then holds up to half as many stacks. */
    private static final int MAX_BUCKETS = 65_536;
    private static final int BUCKET_BYTES = 24;
    private static final int BUCKET_HASH = 0;
    private static final int BUCKET_LENGTH = 4;
    private static final int BUCKET_COUNT = 8;
    private static final int BUCKET_ARENA = 16;
    /** Addresses the arena of a fresh table holds (512 KB). */
    private static final int INITIAL_ARENA_LONGS = 65_536;
    /** Most addresses the arena of a table holds (8 MB), at least 2048 stacks of {@link #MAX_FRAMES} frames. */
    private static final int MAX_ARENA_LONGS = 1 << 20;
    /* Scratch for the current walk, right after the header: addresses [0, MAX_FRAMES], truncated flag, length. */
    private static final int SCRATCH_OFFSET = HEADER_BYTES;
    private static final int SCRATCH_TRUNCATED = SCRATCH_OFFSET + (MAX_FRAMES + 1) * Long.BYTES;
    private static final int SCRATCH_LENGTH = SCRATCH_TRUNCATED + Long.BYTES;
    private static final int ALLOCATION_BYTES = SCRATCH_LENGTH + Long.BYTES;

    private static final Unsafe UNSAFE = Unsafe.getUnsafe();
    private static final FastThreadLocalWord<Pointer> TABLE = FastThreadLocalFactory.createWord("StackSampleRecorder.table");
    /** Set when the thread found no native memory for a table; it then takes no samples. */
    private static final FastThreadLocalInt TABLE_FAILED = FastThreadLocalFactory.createInt("StackSampleRecorder.tableFailed");
    /** Head of the list of every table ever created; tables are never freed. */
    private static final CGlobalData<Pointer> TABLES = CGlobalDataFactory.createWord();
    /**
     * Head of the list of the tables of exited threads, which a starting thread takes before it
     * allocates one. Changed only under {@link #FREE_LOCK}, which only uninterruptible code takes.
     */
    private static final CGlobalData<Pointer> FREE_TABLES = CGlobalDataFactory.createWord();
    private static final CGlobalData<Pointer> FREE_LOCK = CGlobalDataFactory.createWord();
    /**
     * The table, in the list of all tables, that holds the samples of the tables that were too full
     * to be reused; created when the first one is folded in. Changed only under {@link #AGGREGATE_LOCK}.
     */
    private static final CGlobalData<Pointer> AGGREGATE = CGlobalDataFactory.createWord();
    private static final CGlobalData<Pointer> AGGREGATE_LOCK = CGlobalDataFactory.createWord();
    /** Threads that got a table; a table serves one thread after another. */
    private static final CGlobalData<Pointer> SAMPLED_THREADS = CGlobalDataFactory.createWord();
    /** Threads that got no table because no native memory was left; they take no samples. */
    private static final CGlobalData<Pointer> THREADS_WITHOUT_TABLE = CGlobalDataFactory.createWord();
    /** Set when the dump starts; from then on no thread records a sample, see {@link #stopSampling}. */
    private static volatile boolean stopped;

    private static final RecordingVisitor VISITOR = new RecordingVisitor();
    private static final Threading.RecurringCallback CALLBACK = new SampleCallback();

    /** Set at image build time when the sampler is registered; frame metadata must then carry signatures. */
    @Platforms(Platform.HOSTED_ONLY.class) //
    private static boolean requiresMethodSignatures;

    /** Sampled code addresses that are not in the code of the image while the dump decodes the stacks. */
    private static long unresolvedAddresses;
    /** Samples that the decoding cut at an address outside the image code and kept as truncated stacks. */
    private static long cutSamples;
    /** Samples that the decoding discarded because their innermost address is outside the image code. */
    private static long discardedSamples;
    /** Set when {@link #warnIfSamplerDisplaced} warned. */
    private static boolean displacementWarned;
    /** Tables that {@link #decodeSamples} could not decode. */
    private static long failedTables;

    private StackSampleRecorder() {
    }

    /**
     * Turns stack sampling on for the image being built.
     *
     * @return the thread listener that arms each thread's sampling callback and releases the
     *         thread's table when the thread exits
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    public static StackSampleRecorder create() {
        requiresMethodSignatures = true;
        return new StackSampleRecorder();
    }

    /**
     * Whether the frame metadata must carry method signatures, so that the decoded samples name
     * methods unambiguously.
     *
     * @return {@code true} if {@link #create} ran
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    public static boolean requiresMethodSignatures() {
        return requiresMethodSignatures;
    }

    /**
     * Whether the image samples stacks, that is, whether the sampler was registered. The sampler
     * runs as a recurring callback, so the image then supports recurring callbacks
     * ({@link RecurringCallbackSupport#isEnabled}); an instrumented image built with
     * {@code -H:-PGOSampleStacks} does not.
     */
    @Fold
    public static boolean isPresent() {
        VMError.guarantee(BuildPhaseProvider.isSetupFinished(), "StackSampleRecorder.isPresent() must not be called too early");
        return requiresMethodSignatures;
    }

    /**
     * Arms the callback of the thread. The thread gets its table at its first sample, not here,
     * because threads that start before the runtime options are parsed, the main thread among
     * them, would read the default interval: an image run with
     * {@code -XX:PGOSamplingIntervalMillis=0} allocates no table.
     */
    @Override
    public void beforeThreadRun() {
        long interval = Options.PGOSamplingIntervalMillis.getValue();
        if (interval <= 0 || stopped || !ProfileRecordingIsolate.records() || !RecurringCallbackSupport.isEnabled()) {
            return;
        }
        warnIfSamplerDisplaced();
        /*
         * No table yet: the callback takes one at its first sample, when the runtime options are
         * parsed, also for the threads that start before that.
         *
         * A background callback, so that any other recurring callback, such as the one of the JFR
         * execution sampler, can take over the thread's only callback slot; sampling resumes when
         * that callback is uninstalled.
         */
        RecurringCallbackSupport.installBackgroundCallback(TimeUnit.MILLISECONDS.toNanos(interval), CALLBACK);
    }

    /**
     * Warns once, when the next thread starts, that another recurring callback took the callback
     * slot of the sampler on some thread, which the code that moves the callbacks cannot print.
     */
    private static void warnIfSamplerDisplaced() {
        if (RecurringCallbackSupport.isBackgroundCallbackDisplaced() && !displacementWarned) {
            displacementWarned = true;
            Log.log().string("[PGO] warning: another recurring callback (JFR execution sampling or Threading.registerRecurringCallback) holds the callback slot of a thread, ")
                            .string("so the stack sampler takes no samples of it meanwhile").newline();
        }
    }

    /** Gives the thread a table from the free list or a new one; false, and counted, if no native memory is left. */
    @Uninterruptible(reason = "Takes the free-list lock and allocates native memory only.")
    private static boolean acquireTable(IsolateThread isolateThread) {
        Pointer table = takeFreeTable();
        if (table.isNull()) {
            table = allocateTable();
            if (table.isNull()) {
                UNSAFE.getAndAddLong(null, THREADS_WITHOUT_TABLE.get().rawValue(), 1);
                TABLE_FAILED.set(isolateThread, 1);
                return false;
            }
            linkTable(table);
        }
        TABLE.set(isolateThread, table);
        UNSAFE.getAndAddLong(null, SAMPLED_THREADS.get().rawValue(), 1);
        return true;
    }

    /** Adds a new table to the list of all tables. */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    private static void linkTable(Pointer table) {
        Pointer head = TABLES.get();
        Pointer expected;
        do {
            expected = head.readWord(0);
            table.writeWord(NEXT_OFFSET, expected);
        } while (!head.logicCompareAndSwapWord(0, expected, table, LocationIdentity.ANY_LOCATION));
    }

    /**
     * Disarms the callback when the thread's Java code ends, also when the thread keeps running
     * native code, as the launcher thread does when the main thread is handed over. The table
     * stays with the thread until it exits.
     */
    @Override
    @Uninterruptible(reason = "Prevent VM operations that modify the recurring callbacks.")
    public void afterThreadRun() {
        if (RecurringCallbackSupport.isEnabled()) {
            RecurringCallbackSupport.uninstallBackgroundCallback(CurrentIsolate.getCurrentThread());
        }
    }

    @Override
    @Uninterruptible(reason = "Only uninterruptible code may be executed after Thread.exit.")
    public void afterThreadExit(IsolateThread isolateThread, Thread javaThread) {
        release(isolateThread);
    }

    /** Returns the table of a thread that detaches without {@link #afterThreadExit}, such as one without a Thread object. */
    @Override
    @Uninterruptible(reason = "Only uninterruptible code may be executed while the thread detaches.")
    public void beforeThreadDetach(IsolateThread isolateThread) {
        release(isolateThread);
    }

    /** Disarms the callback of {@code isolateThread} and returns its table; does nothing the second time. */
    @Uninterruptible(reason = "Only uninterruptible code may be executed after Thread.exit.")
    private static void release(IsolateThread isolateThread) {
        if (RecurringCallbackSupport.isEnabled()) {
            RecurringCallbackSupport.uninstallBackgroundCallback(isolateThread);
        }
        Pointer table = TABLE.get(isolateThread);
        if (table.isNonNull()) {
            /* Cleared first, so that the table has one owner at a time and is freed into the list once. */
            TABLE.set(isolateThread, Word.nullPointer());
            TABLE_FAILED.set(isolateThread, 0);
            returnFreeTable(table);
        }
    }

    /** A table from the free list, or null if it is empty. */
    @Uninterruptible(reason = "Holds the free-list lock, which other threads take in uninterruptible code.")
    private static Pointer takeFreeTable() {
        lockFreeTables();
        Pointer table = FREE_TABLES.get().readWord(0);
        if (table.isNonNull()) {
            FREE_TABLES.get().writeWord(0, table.readWord(NEXT_FREE_OFFSET));
            table.writeWord(NEXT_FREE_OFFSET, Word.nullPointer());
        }
        unlockFreeTables();
        return table;
    }

    /**
     * A fresh table: the header and scratch block, {@link #INITIAL_BUCKETS} buckets and an arena of
     * {@link #INITIAL_ARENA_LONGS} addresses; null if native memory ran out.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    private static Pointer allocateTable() {
        Pointer table = UntrackedNullableNativeMemory.calloc(Word.unsigned(ALLOCATION_BYTES));
        Pointer buckets = UntrackedNullableNativeMemory.calloc(Word.unsigned((long) INITIAL_BUCKETS * BUCKET_BYTES));
        Pointer arena = UntrackedNullableNativeMemory.malloc(Word.unsigned((long) INITIAL_ARENA_LONGS * Long.BYTES));
        if (table.isNull() || buckets.isNull() || arena.isNull()) {
            UntrackedNullableNativeMemory.free(table);
            UntrackedNullableNativeMemory.free(buckets);
            UntrackedNullableNativeMemory.free(arena);
            return Word.nullPointer();
        }
        table.writeWord(BUCKETS_OFFSET, buckets);
        table.writeLong(BUCKET_MASK_OFFSET, INITIAL_BUCKETS - 1);
        table.writeWord(ARENA_OFFSET, arena);
        table.writeLong(ARENA_CAPACITY_OFFSET, INITIAL_ARENA_LONGS);
        return table;
    }

    /**
     * Gives the table of an exited thread to the free list. A table that is too full for another
     * thread, because it dropped a stack or holds more than half of what it can hold at its caps,
     * is first folded into the shared {@link #AGGREGATE} and emptied, so that it can be reused and
     * the memory of the tables is bounded by the most threads that ran at one time.
     */
    @Uninterruptible(reason = "Holds the free-list lock, which other threads take in uninterruptible code.")
    private static void returnFreeTable(Pointer table) {
        /* Half of what a table holds at its caps: half the arena, and half the stacks of the buckets, which are at most half full. */
        if (table.readLong(DROPPED_OFFSET) > 0 || table.readLong(ARENA_USED_OFFSET) > MAX_ARENA_LONGS / 2 || table.readLong(DISTINCT_OFFSET) > MAX_BUCKETS / 4) {
            /*
             * Not after the dump stopped the sampling: the dump reads the tables then. A thread that
             * is here before that finishes the fold before the dump's safepoint, like a sample.
             */
            if (stopped || !foldIntoAggregate(table)) {
                /* Too full for another thread; it stays in the list of all tables, which the dump reads. */
                return;
            }
            empty(table);
        }
        lockFreeTables();
        table.writeWord(NEXT_FREE_OFFSET, FREE_TABLES.get().readWord(0));
        FREE_TABLES.get().writeWord(0, table);
        unlockFreeTables();
    }

    /**
     * Adds the samples of {@code table} to the shared aggregate table, which has the caps of any
     * table: a stack that does not fit there is dropped and counted. Returns false, and changes
     * nothing, if there is no aggregate table and no native memory for one.
     */
    @Uninterruptible(reason = "Holds the aggregate lock, which other threads take in uninterruptible code.")
    private static boolean foldIntoAggregate(Pointer table) {
        JavaSpinLockUtils.lockNoTransition(null, AGGREGATE_LOCK.get().rawValue());
        try {
            Pointer aggregate = AGGREGATE.get().readWord(0);
            if (aggregate.isNull()) {
                aggregate = allocateTable();
                if (aggregate.isNull()) {
                    return false;
                }
                linkTable(aggregate);
                AGGREGATE.get().writeWord(0, aggregate);
            }
            aggregate.writeLong(SAMPLES_OFFSET, aggregate.readLong(SAMPLES_OFFSET) + table.readLong(SAMPLES_OFFSET));
            aggregate.writeLong(DROPPED_OFFSET, aggregate.readLong(DROPPED_OFFSET) + table.readLong(DROPPED_OFFSET));
            aggregate.writeLong(TRUNCATED_OFFSET, aggregate.readLong(TRUNCATED_OFFSET) + table.readLong(TRUNCATED_OFFSET));
            Pointer buckets = table.readWord(BUCKETS_OFFSET);
            Pointer arena = table.readWord(ARENA_OFFSET);
            long bucketCount = table.readLong(BUCKET_MASK_OFFSET) + 1;
            for (int b = 0; b < bucketCount; b++) {
                int bucket = b * BUCKET_BYTES;
                int length = buckets.readInt(bucket + BUCKET_LENGTH);
                if (length == 0) {
                    continue;
                }
                Pointer stack = arena.add(Word.unsigned(buckets.readLong(bucket + BUCKET_ARENA) * Long.BYTES));
                for (int i = 0; i < length; i++) {
                    aggregate.writeLong(SCRATCH_OFFSET + i * Long.BYTES, stack.readLong(i * Long.BYTES));
                }
                aggregate.writeLong(SCRATCH_LENGTH, length);
                SampleCallback.insert(aggregate, length, buckets.readLong(bucket + BUCKET_COUNT));
            }
            return true;
        } finally {
            UNSAFE.putIntRelease(null, AGGREGATE_LOCK.get().rawValue(), 0);
        }
    }

    /**
     * Empties a table whose samples were folded elsewhere, and gives it back its initial size if
     * native memory allows; otherwise it keeps its blocks.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    private static void empty(Pointer table) {
        if (table.readLong(BUCKET_MASK_OFFSET) + 1 != INITIAL_BUCKETS || table.readLong(ARENA_CAPACITY_OFFSET) != INITIAL_ARENA_LONGS) {
            Pointer buckets = UntrackedNullableNativeMemory.calloc(Word.unsigned((long) INITIAL_BUCKETS * BUCKET_BYTES));
            Pointer arena = UntrackedNullableNativeMemory.malloc(Word.unsigned((long) INITIAL_ARENA_LONGS * Long.BYTES));
            if (buckets.isNonNull() && arena.isNonNull()) {
                UntrackedNullableNativeMemory.free(table.readWord(BUCKETS_OFFSET));
                UntrackedNullableNativeMemory.free(table.readWord(ARENA_OFFSET));
                table.writeWord(BUCKETS_OFFSET, buckets);
                table.writeLong(BUCKET_MASK_OFFSET, INITIAL_BUCKETS - 1);
                table.writeWord(ARENA_OFFSET, arena);
                table.writeLong(ARENA_CAPACITY_OFFSET, INITIAL_ARENA_LONGS);
            } else {
                UntrackedNullableNativeMemory.free(buckets);
                UntrackedNullableNativeMemory.free(arena);
            }
        }
        UnmanagedMemoryUtil.fill(table.readWord(BUCKETS_OFFSET), Word.unsigned((table.readLong(BUCKET_MASK_OFFSET) + 1) * BUCKET_BYTES), (byte) 0);
        table.writeLong(SAMPLES_OFFSET, 0);
        table.writeLong(DROPPED_OFFSET, 0);
        table.writeLong(TRUNCATED_OFFSET, 0);
        table.writeLong(ARENA_USED_OFFSET, 0);
        table.writeLong(DISTINCT_OFFSET, 0);
    }

    /**
     * A spin lock rather than a lock-free list: a thread that read the head and its link could
     * otherwise install a stale link after other threads took that head and gave it back.
     */
    @Uninterruptible(reason = "Native spin lock of the free list.")
    private static void lockFreeTables() {
        /* Held for a few instructions only; waiters pause and yield. */
        JavaSpinLockUtils.lockNoTransition(null, FREE_LOCK.get().rawValue());
    }

    @Uninterruptible(reason = "Native spin lock of the free list.")
    private static void unlockFreeTables() {
        UNSAFE.putIntRelease(null, FREE_LOCK.get().rawValue(), 0);
    }

    private static final class SampleCallback implements Threading.RecurringCallback {
        @Override
        public void run(Threading.RecurringCallbackAccess access) {
            if (stopped) {
                return;
            }
            Pointer table = TABLE.get();
            if (table.isNull()) {
                /* A thread that started before the options were parsed is armed with the default interval. */
                if (TABLE_FAILED.get() != 0 || Options.PGOSamplingIntervalMillis.getValue() <= 0 || !acquireTable(CurrentIsolate.getCurrentThread())) {
                    return;
                }
                table = TABLE.get();
            }
            walk(table);
            record(table);
        }

        /** Walks from this method's caller; runtime frames above the application are stripped at dump time. */
        @NeverInline("Starting a stack walk in the caller frame")
        @Uninterruptible(reason = "Stack walk must not be interrupted.")
        private static void walk(Pointer table) {
            table.writeLong(SCRATCH_TRUNCATED, 0);
            table.writeLong(SCRATCH_LENGTH, 0);
            Pointer sp = KnownIntrinsics.readCallerStackPointer();
            CodePointer ip = KnownIntrinsics.readReturnAddress();
            JavaStackWalker.walkCurrentThread(sp, Word.nullPointer(), ip, VISITOR, null);
        }

        /**
         * Open-addressed insert of the scratch stack into the thread's table. A new stack first
         * makes the table grow where it has no room: the buckets double when the stack would fill
         * them past half, and the arena doubles when the stack does not fit. A new stack that a
         * table at a cap, or one that found no native memory to grow, has no room for is dropped.
         * Allocates no Java objects, and is uninterruptible so that a sample that starts before
         * {@link #stopSampling} sets {@link #stopped} is complete, growth included, when its
         * safepoint is reached.
         */
        @Uninterruptible(reason = "Must not reach a safepoint between the check of stopped and the last write to the table.")
        private static void record(Pointer table) {
            int length = (int) table.readLong(SCRATCH_LENGTH);
            if (length <= 0 || stopped) {
                return;
            }
            table.writeLong(SAMPLES_OFFSET, table.readLong(SAMPLES_OFFSET) + 1);
            if (table.readLong(SCRATCH_TRUNCATED) != 0) {
                table.writeLong(TRUNCATED_OFFSET, table.readLong(TRUNCATED_OFFSET) + 1);
            }
            insert(table, length, 1);
        }

        /**
         * Adds {@code count} samples of the stack in the scratch area of {@code table}: counts them
         * in the bucket of the stack, or takes a new bucket, which makes the table grow where it has
         * no room. A new stack that a table at a cap, or one that found no native memory to grow,
         * has no room for is dropped, with its {@code count} samples.
         */
        @Uninterruptible(reason = "Must not reach a safepoint between the check of stopped and the last write to the table.")
        private static void insert(Pointer table, int length, long count) {
            int hash = 1;
            for (int i = 0; i < length; i++) {
                long address = table.readLong(SCRATCH_OFFSET + i * Long.BYTES);
                hash = 31 * hash + (int) (address ^ (address >>> 32));
            }
            int bucket = findBucket(table, hash, length);
            Pointer buckets = table.readWord(BUCKETS_OFFSET);
            if (bucket >= 0 && buckets.readInt(bucket + BUCKET_LENGTH) != 0) {
                buckets.writeLong(bucket + BUCKET_COUNT, buckets.readLong(bucket + BUCKET_COUNT) + count);
                return;
            }
            long distinct = table.readLong(DISTINCT_OFFSET);
            if (bucket < 0 || (distinct + 1) * 2 > table.readLong(BUCKET_MASK_OFFSET) + 1) {
                if (!growBuckets(table)) {
                    table.writeLong(DROPPED_OFFSET, table.readLong(DROPPED_OFFSET) + count);
                    return;
                }
                bucket = findBucket(table, hash, length);
                buckets = table.readWord(BUCKETS_OFFSET);
            }
            long arenaUsed = table.readLong(ARENA_USED_OFFSET);
            if (arenaUsed + length > table.readLong(ARENA_CAPACITY_OFFSET) && !growArena(table, arenaUsed + length)) {
                table.writeLong(DROPPED_OFFSET, table.readLong(DROPPED_OFFSET) + count);
                return;
            }
            Pointer arena = table.readWord(ARENA_OFFSET);
            for (int i = 0; i < length; i++) {
                arena.writeLong((int) (arenaUsed + i) * Long.BYTES, table.readLong(SCRATCH_OFFSET + i * Long.BYTES));
            }
            table.writeLong(ARENA_USED_OFFSET, arenaUsed + length);
            table.writeLong(DISTINCT_OFFSET, distinct + 1);
            buckets.writeInt(bucket + BUCKET_HASH, hash);
            buckets.writeInt(bucket + BUCKET_LENGTH, length);
            buckets.writeLong(bucket + BUCKET_ARENA, arenaUsed);
            buckets.writeLong(bucket + BUCKET_COUNT, count);
        }

        /**
         * The bucket, as a byte offset into the bucket array, that holds the scratch stack, or else
         * the empty bucket where it goes; -1 if there is neither, which a table that is at most
         * half full never has.
         */
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        private static int findBucket(Pointer table, int hash, int length) {
            Pointer buckets = table.readWord(BUCKETS_OFFSET);
            int mask = (int) table.readLong(BUCKET_MASK_OFFSET);
            int index = hash & mask;
            for (int probe = 0; probe <= mask; probe++) {
                int bucket = index * BUCKET_BYTES;
                int bucketLength = buckets.readInt(bucket + BUCKET_LENGTH);
                if (bucketLength == 0 || (bucketLength == length && buckets.readInt(bucket + BUCKET_HASH) == hash && sameAddresses(table, buckets, bucket, length))) {
                    return bucket;
                }
                index = (index + 1) & mask;
            }
            return -1;
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        private static boolean sameAddresses(Pointer table, Pointer buckets, int bucket, int length) {
            Pointer arena = table.readWord(ARENA_OFFSET);
            Pointer stack = arena.add(Word.unsigned(buckets.readLong(bucket + BUCKET_ARENA) * Long.BYTES));
            for (int i = 0; i < length; i++) {
                if (stack.readLong(i * Long.BYTES) != table.readLong(SCRATCH_OFFSET + i * Long.BYTES)) {
                    return false;
                }
            }
            return true;
        }

        /**
         * Doubles the buckets of {@code table} unless they are at {@link #MAX_BUCKETS}: moves every
         * stack to a new bucket array by the hash it keeps, and frees the old one. Returns whether
         * the table grew.
         */
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        private static boolean growBuckets(Pointer table) {
            long count = table.readLong(BUCKET_MASK_OFFSET) + 1;
            if (count >= MAX_BUCKETS) {
                return false;
            }
            Pointer grown = UntrackedNullableNativeMemory.calloc(Word.unsigned(count * 2 * BUCKET_BYTES));
            if (grown.isNull()) {
                return false;
            }
            Pointer buckets = table.readWord(BUCKETS_OFFSET);
            int mask = (int) (count * 2 - 1);
            for (int from = 0; from < count; from++) {
                int source = from * BUCKET_BYTES;
                int length = buckets.readInt(source + BUCKET_LENGTH);
                if (length == 0) {
                    continue;
                }
                int hash = buckets.readInt(source + BUCKET_HASH);
                int index = hash & mask;
                while (grown.readInt(index * BUCKET_BYTES + BUCKET_LENGTH) != 0) {
                    index = (index + 1) & mask;
                }
                int target = index * BUCKET_BYTES;
                grown.writeInt(target + BUCKET_HASH, hash);
                grown.writeInt(target + BUCKET_LENGTH, length);
                grown.writeLong(target + BUCKET_COUNT, buckets.readLong(source + BUCKET_COUNT));
                grown.writeLong(target + BUCKET_ARENA, buckets.readLong(source + BUCKET_ARENA));
            }
            table.writeWord(BUCKETS_OFFSET, grown);
            table.writeLong(BUCKET_MASK_OFFSET, mask);
            UntrackedNullableNativeMemory.free(buckets);
            return true;
        }

        /**
         * Doubles the arena of {@code table}, as often as it takes to hold {@code needed}
         * addresses, unless that takes it past {@link #MAX_ARENA_LONGS}. Returns whether the arena
         * now holds them.
         */
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        private static boolean growArena(Pointer table, long needed) {
            long capacity = table.readLong(ARENA_CAPACITY_OFFSET);
            while (capacity < needed && capacity < MAX_ARENA_LONGS) {
                capacity *= 2;
            }
            if (capacity < needed) {
                return false;
            }
            Pointer arena = table.readWord(ARENA_OFFSET);
            Pointer grown = UntrackedNullableNativeMemory.realloc(arena, Word.unsigned(capacity * Long.BYTES));
            if (grown.isNull()) {
                return false;
            }
            table.writeWord(ARENA_OFFSET, grown);
            table.writeLong(ARENA_CAPACITY_OFFSET, capacity);
            return true;
        }
    }

    private static final class RecordingVisitor extends ParameterizedStackFrameVisitor {
        @Override
        @Uninterruptible(reason = "Called during stack walk.")
        protected boolean visitRegularFrame(Pointer sp, CodePointer ip, CodeInfo codeInfo, Object data) {
            /* Word values cannot travel through the Object parameter; the table is thread-local anyway. */
            Pointer table = TABLE.get();
            int length = (int) table.readLong(SCRATCH_LENGTH);
            if (length >= MAX_FRAMES) {
                /* More frames follow: mark the chain, so that its outermost frame is not taken for an entry point. */
                table.writeLong(SCRATCH_OFFSET + length * Long.BYTES, TRUNCATION_MARKER);
                table.writeLong(SCRATCH_LENGTH, length + 1);
                table.writeLong(SCRATCH_TRUNCATED, 1);
                return false;
            }
            table.writeLong(SCRATCH_OFFSET + length * Long.BYTES, ip.rawValue());
            table.writeLong(SCRATCH_LENGTH, length + 1);
            return true;
        }

        @Override
        @Uninterruptible(reason = "Called during stack walk.")
        protected boolean visitDeoptimizedFrame(Pointer originalSP, CodePointer deoptStubIP, DeoptimizedFrame deoptimizedFrame, Object data) {
            return true;
        }

        @Override
        @Uninterruptible(reason = "Called during stack walk.")
        protected boolean unknownFrame(Pointer sp, CodePointer ip, Object data) {
            return false;
        }
    }

    // --- dump-time decoding -----------------------------------------------------------------

    /**
     * A decoded sample: its calling context, innermost frame first, and how often it was seen.
     * {@code truncated} is set when the stack continues beyond its outermost frame, because the
     * sampler recorded no more frames or a frame outside the code of the image cut the decoding;
     * that outermost frame is then not an entry point.
     */
    public record DecodedSample(ProfileFrame[] context, long count, boolean truncated) {
        /** A sample of a complete stack. */
        public DecodedSample(ProfileFrame[] context, long count) {
            this(context, count, false);
        }
    }

    /**
     * What the sampler saw: {@code samples} counts the dropped and the truncated samples too.
     * {@code threadsWithoutTable} counts the threads that got no table and so took no samples,
     * {@code cutSamples} the samples that the decoding cut at a frame outside the code of the image
     * (they are kept as truncated stacks) and {@code discardedSamples} those it dropped because the
     * innermost frame is outside that code.
     */
    public record Statistics(long samples, long dropped, long truncated, long threads, long unresolvedAddresses, int decodedStacks, long threadsWithoutTable, long cutSamples,
                    long discardedSamples, long failedTables) {
    }

    /** Threads that took no samples because no native memory was left for their table. */
    public static long threadsWithoutTable() {
        return THREADS_WITHOUT_TABLE.get().readLong(0);
    }

    /**
     * Stops sampling in every thread; the tables keep the samples they hold. The profile dump
     * calls this first, so that no thread writes a table while the dump reads it and the dump
     * does not sample its own work. A thread that is recording a sample when {@link #stopped} is
     * set finishes it before it reaches the next safepoint, and a sample that starts later sees
     * {@link #stopped}. So the tables may be read once a safepoint was reached after this call:
     * the safepoint of {@link ProfileSnapshotOperation}, at which the dump takes the other
     * recorders' snapshots.
     */
    public static void stopSampling() {
        stopped = true;
    }

    /** The current thread's table, or null if it has none yet; unlike {@link #currentTableForTesting}, it takes none. For tests. */
    public static Pointer currentTableIfAnyForTesting() {
        return TABLE.get();
    }

    /**
     * The current thread's table, for the native tests. A thread takes its table at its first
     * sample; this gives it one at once when sampling is on, as the first sample would.
     */
    public static Pointer currentTableForTesting() {
        if (isPresent() && TABLE.get().isNull() && !stopped && Options.PGOSamplingIntervalMillis.getValue() > 0 && ProfileRecordingIsolate.records()) {
            acquireTable(CurrentIsolate.getCurrentThread());
        }
        return TABLE.get();
    }

    /** Native memory of every table of the process in bytes: headers, buckets and arenas. For tests. */
    public static long tableBytesForTesting() {
        long bytes = 0;
        for (Pointer table = TABLES.get().readWord(0); table.isNonNull(); table = table.readWord(NEXT_OFFSET)) {
            bytes += ALLOCATION_BYTES + (table.readLong(BUCKET_MASK_OFFSET) + 1) * BUCKET_BYTES + table.readLong(ARENA_CAPACITY_OFFSET) * Long.BYTES;
        }
        return bytes;
    }

    /** Number of tables, the aggregate included. For tests. */
    public static int tableCountForTesting() {
        int tables = 0;
        for (Pointer table = TABLES.get().readWord(0); table.isNonNull(); table = table.readWord(NEXT_OFFSET)) {
            tables++;
        }
        return tables;
    }

    /**
     * Over every table, as {@code {kept, dropped}}: the samples that sit in buckets of stacks
     * whose first address has {@code marker} in its top byte, and the dropped samples of all
     * stacks, which a test that fills tables with stacks of its own reads as a difference.
     * For tests.
     */
    public static long[] keptAndDroppedForTesting(long marker) {
        long kept = 0;
        long dropped = 0;
        for (Pointer table = TABLES.get().readWord(0); table.isNonNull(); table = table.readWord(NEXT_OFFSET)) {
            dropped += table.readLong(DROPPED_OFFSET);
            Pointer buckets = table.readWord(BUCKETS_OFFSET);
            Pointer arena = table.readWord(ARENA_OFFSET);
            long bucketCount = table.readLong(BUCKET_MASK_OFFSET) + 1;
            for (int b = 0; b < bucketCount; b++) {
                int bucket = b * BUCKET_BYTES;
                if (buckets.readInt(bucket + BUCKET_LENGTH) != 0) {
                    long first = arena.readLong((int) buckets.readLong(bucket + BUCKET_ARENA) * Long.BYTES);
                    if ((first & (0xFFL << 56)) == marker) {
                        kept += buckets.readLong(bucket + BUCKET_COUNT);
                    }
                }
            }
        }
        return new long[]{kept, dropped};
    }

    /** Whether any table of the process holds a sample. */
    public static boolean hasSamples() {
        for (Pointer table = TABLES.get().readWord(0); table.isNonNull(); table = table.readWord(NEXT_OFFSET)) {
            if (table.readLong(SAMPLES_OFFSET) > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * What the sampler saw over all tables, for the dump's statistics.
     *
     * @param decodedStacks the number of distinct stacks the decoding produced
     * @return the statistics, with the counts of the last {@link #decodeSamples} run
     */
    public static Statistics statistics(int decodedStacks) {
        long samples = 0;
        long dropped = 0;
        long truncated = 0;
        for (Pointer table = TABLES.get().readWord(0); table.isNonNull(); table = table.readWord(NEXT_OFFSET)) {
            samples += table.readLong(SAMPLES_OFFSET);
            dropped += table.readLong(DROPPED_OFFSET);
            truncated += table.readLong(TRUNCATED_OFFSET);
        }
        return new Statistics(samples, dropped, truncated, SAMPLED_THREADS.get().readLong(0), unresolvedAddresses, decodedStacks, threadsWithoutTable(), cutSamples, discardedSamples, failedTables);
    }

    /**
     * Decodes every recorded address chain into method/BCI frames. Frames of the Native Image
     * runtime on top of the stack (the safepoint slow path that ran the sampler) are dropped, and
     * identical decoded stacks from all threads are merged.
     *
     * @return the decoded stacks with their counts, the most frequent first
     */
    public static List<DecodedSample> decodeSamples() {
        return decodeSamples(null);
    }

    /**
     * Decodes as {@link #decodeSamples()} does, and calls {@code beforeTable} before each table.
     *
     * @param beforeTable called with the index of each table in the list of tables before that
     *            table is decoded, or {@code null}; the tests throw from it to make one table fail
     * @return the decoded stacks with their counts, the most frequent first
     */
    private static List<DecodedSample> decodeSamples(IntConsumer beforeTable) {
        Map<DecodedStack, long[]> merged = new HashMap<>();
        cutSamples = 0;
        discardedSamples = 0;
        failedTables = 0;
        CodeInfoDecoder.FrameInfoCursor cursor = new CodeInfoDecoder.FrameInfoCursor();
        int index = 0;
        for (Pointer table = TABLES.get().readWord(0); table.isNonNull(); table = table.readWord(NEXT_OFFSET)) {
            try {
                if (beforeTable != null) {
                    beforeTable.accept(index);
                }
                decodeTable(table, cursor, merged);
            } catch (Throwable t) {
                /* Out of memory, for example: the samples of this table are lost and counted, the other tables and sections are kept. */
                failedTables++;
            }
            index++;
        }
        List<DecodedSample> result = new ArrayList<>(merged.size());
        merged.forEach((key, count) -> result.add(new DecodedSample(key.frames().toArray(ProfileFrame[]::new), count[0], key.truncated())));
        result.sort((a, b) -> {
            int c = Long.compare(b.count(), a.count());
            c = c != 0 ? c : ProfileFrame.CONTEXT_ORDER.compare(a.context(), b.context());
            return c != 0 ? c : Boolean.compare(a.truncated(), b.truncated());
        });
        return result;
    }

    private static void decodeTable(Pointer table, CodeInfoDecoder.FrameInfoCursor cursor, Map<DecodedStack, long[]> merged) {
        Pointer buckets = table.readWord(BUCKETS_OFFSET);
        Pointer arena = table.readWord(ARENA_OFFSET);
        int bucketCount = (int) table.readLong(BUCKET_MASK_OFFSET) + 1;
        for (int b = 0; b < bucketCount; b++) {
            int bucket = b * BUCKET_BYTES;
            int length = buckets.readInt(bucket + BUCKET_LENGTH);
            if (length == 0) {
                continue;
            }
            long count = buckets.readLong(bucket + BUCKET_COUNT);
            Pointer stack = arena.add(Word.unsigned(buckets.readLong(bucket + BUCKET_ARENA) * Long.BYTES));
            DecodedStack key = decode(cursor, stack, length, count);
            if (key != null) {
                merged.computeIfAbsent(key, _ -> new long[1])[0] += count;
            }
        }
    }

    /** Tables whose decoding failed in the last {@link #decodeSamples}; their samples are missing from the result. */
    public static long failedTables() {
        return failedTables;
    }

    /** The frames of a decoded stack, innermost first, and whether the stack continues beyond the outermost one. */
    private record DecodedStack(List<ProfileFrame> frames, boolean truncated) {
    }

    /**
     * The frames of one recorded address chain, innermost first; null if nothing is left. Only
     * code of the image is decoded: the code info of runtime-compiled code can be freed, and its
     * addresses reused, by the time the dump decodes them. A chain is cut at the first address
     * outside the image code and the inner part is kept as a truncated stack; a chain whose
     * innermost address is outside the image code is discarded. Both are counted, by samples. A
     * chain that decodes to more frames than {@link IprofFormat#MAX_SAMPLED_STACK_DEPTH}, which the
     * iprof parser rejects, keeps that many inner frames, as a truncated stack.
     */
    private static DecodedStack decode(CodeInfoDecoder.FrameInfoCursor cursor, Pointer stack, int length, long count) {
        List<ProfileFrame> frames = new ArrayList<>();
        boolean seenApplicationFrame = false;
        boolean truncated = false;
        for (int i = 0; i < length; i++) {
            long address = stack.readLong(i * Long.BYTES);
            if (address == TRUNCATION_MARKER) {
                truncated = true;
                break;
            }
            CodePointer ip = Word.pointer(address);
            CodeInfo info = CodeInfoTable.lookupImageCodeInfo(ip);
            if (info.isNull()) {
                unresolvedAddresses++;
                truncated = true;
                if (frames.isEmpty()) {
                    discardedSamples += count;
                    return null;
                }
                cutSamples += count;
                break;
            }
            cursor.initialize(info, ip, false);
            while (cursor.advance()) {
                FrameInfoQueryResult frame = cursor.get();
                if (frame.getSourceClass() == null || frame.isNativeMethod()) {
                    continue;
                }
                String className = frame.getSourceClass().getName();
                if (!seenApplicationFrame && isNativeImageRuntime(className)) {
                    continue;
                }
                seenApplicationFrame = true;
                frames.add(new ProfileFrame(methodDescriptor(className, frame.getSourceMethodName(), frame.getSourceMethodSignature()), frame.getBci()));
            }
            if (frames.size() > IprofFormat.MAX_SAMPLED_STACK_DEPTH) {
                frames.subList(IprofFormat.MAX_SAMPLED_STACK_DEPTH, frames.size()).clear();
                truncated = true;
                break;
            }
        }
        return frames.isEmpty() ? null : new DecodedStack(frames, truncated);
    }

    private static boolean isNativeImageRuntime(String className) {
        return className.startsWith("com.oracle.svm.") || className.startsWith("org.graalvm.nativeimage.") || className.startsWith("org.graalvm.word.");
    }

    /**
     * {@code Lpkg/Cls;.name(params)ret}: the same canonical form the hosted side derives from a
     * resolved method, for example {@code Ljava/lang/String;.charAt(I)C} for class
     * {@code java.lang.String}, method {@code charAt} and signature {@code (I)C}.
     */
    static String methodDescriptor(String className, String methodName, String signature) {
        return MetaUtil.toInternalName(className) + '.' + methodName + signature;
    }
}
