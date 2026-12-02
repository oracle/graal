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
import com.oracle.svm.guest.staging.core.memory.UntrackedNullableNativeMemory;
import com.oracle.svm.guest.staging.core.thread.ThreadListener;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalFactory;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalWord;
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
 * are decoded into method/BCI frames including inlined frames. A table is never freed: when its
 * thread exits, it waits in a free list for the next thread that attaches, which records into it
 * after the samples it already holds. A table that is more than half full when its thread exits
 * stays out of the free list, still in the list of all tables, so that a new thread never starts
 * with a table that drops its samples; that thread gets a fresh table. So the tables take as much
 * memory as the most threads that ran at one time needed, plus one table for each thread that
 * filled its table.
 * <p>
 * Because the samples come from the very image that will be profiled, every frame resolves against
 * the same methods, unlike stacks recorded by another build.
 */
public final class StackSampleRecorder implements ThreadListener {

    public static final class Options {
        @Option(help = "Sampling interval in milliseconds for call-stack samples in a --pgo-instrument image. 0 disables sampling.")//
        public static final RuntimeOptionKey<Long> PGOSamplingIntervalMillis = new RuntimeOptionKey<>(10L);
    }

    /**
     * Return addresses recorded per sample; deeper frames are truncated (outermost dropped). A
     * truncated sample ends with {@link #TRUNCATION_MARKER}, one entry more than this.
     */
    private static final int MAX_FRAMES = 64;
    /** Last entry of a truncated address chain: the frames after it are not recorded; never a code address. */
    private static final long TRUNCATION_MARKER = 0;

    /*
     * Per-thread table layout (native memory, zero-initialized):
     *   header: nextTable(8) samples(8) dropped(8) truncated(8) arenaUsed(8) nextFreeTable(8) distinctStacks(8)
     *   buckets[BUCKETS]: hash(4) length(4) count(8) arenaOffset(8)   = 24 bytes each
     *   arena[ARENA_LONGS]: recorded addresses
     */
    private static final int HEADER_BYTES = 56;
    private static final int NEXT_OFFSET = 0;
    private static final int SAMPLES_OFFSET = 8;
    private static final int DROPPED_OFFSET = 16;
    private static final int TRUNCATED_OFFSET = 24;
    private static final int ARENA_USED_OFFSET = 32;
    /** Link of the free list ({@link #FREE_TABLES}); the list of all tables uses {@link #NEXT_OFFSET}. */
    private static final int NEXT_FREE_OFFSET = 40;
    /** Number of buckets in use. */
    private static final int DISTINCT_OFFSET = 48;
    private static final int BUCKETS = 8192;
    private static final int BUCKET_BYTES = 24;
    private static final int BUCKET_HASH = 0;
    private static final int BUCKET_LENGTH = 4;
    private static final int BUCKET_COUNT = 8;
    private static final int BUCKET_ARENA = 16;
    private static final int ARENA_LONGS = 65536;
    private static final int TABLE_BYTES = HEADER_BYTES + BUCKETS * BUCKET_BYTES + ARENA_LONGS * Long.BYTES;
    /* Scratch for the current walk, right after the arena: addresses [0, MAX_FRAMES], truncated flag, length. */
    private static final int SCRATCH_OFFSET = TABLE_BYTES;
    private static final int SCRATCH_TRUNCATED = SCRATCH_OFFSET + (MAX_FRAMES + 1) * Long.BYTES;
    private static final int SCRATCH_LENGTH = SCRATCH_TRUNCATED + Long.BYTES;
    private static final int ALLOCATION_BYTES = SCRATCH_LENGTH + Long.BYTES;

    private static final Unsafe UNSAFE = Unsafe.getUnsafe();
    private static final FastThreadLocalWord<Pointer> TABLE = FastThreadLocalFactory.createWord("StackSampleRecorder.table");
    /** Head of the list of every table ever created; tables are never freed. */
    private static final CGlobalData<Pointer> TABLES = CGlobalDataFactory.createWord();
    /**
     * Head of the list of the tables of exited threads, which a starting thread takes before it
     * allocates one. Changed only under {@link #FREE_LOCK}, which only uninterruptible code takes.
     */
    private static final CGlobalData<Pointer> FREE_TABLES = CGlobalDataFactory.createWord();
    private static final CGlobalData<Pointer> FREE_LOCK = CGlobalDataFactory.createWord();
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

    private StackSampleRecorder() {
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public static StackSampleRecorder create() {
        requiresMethodSignatures = true;
        return new StackSampleRecorder();
    }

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
     * Gives the thread its table before it can run any Java code, so that no instrumented code of
     * a foreign thread runs without one. The callback is armed in {@link #beforeThreadRun}, which
     * runs once the thread can allocate.
     */
    @Override
    @Uninterruptible(reason = "Thread state not set up.")
    public void afterThreadAttach(IsolateThread isolateThread) {
        if (Options.PGOSamplingIntervalMillis.getValue() <= 0 || stopped || TABLE.get(isolateThread).isNonNull() || !ProfileRecordingIsolate.records()) {
            return;
        }
        Pointer table = takeFreeTable();
        if (table.isNull()) {
            table = UntrackedNullableNativeMemory.calloc(Word.unsigned(ALLOCATION_BYTES));
            if (table.isNull()) {
                UNSAFE.getAndAddLong(null, THREADS_WITHOUT_TABLE.get().rawValue(), 1);
                return;
            }
            Pointer head = TABLES.get();
            Pointer expected;
            do {
                expected = head.readWord(0);
                table.writeWord(NEXT_OFFSET, expected);
            } while (!head.logicCompareAndSwapWord(0, expected, table, LocationIdentity.ANY_LOCATION));
        }
        TABLE.set(isolateThread, table);
        UNSAFE.getAndAddLong(null, SAMPLED_THREADS.get().rawValue(), 1);
    }

    @Override
    public void beforeThreadRun() {
        long interval = Options.PGOSamplingIntervalMillis.getValue();
        if (interval <= 0 || stopped || TABLE.get().isNull() || !RecurringCallbackSupport.isEnabled()) {
            return;
        }
        /*
         * A background callback, so that any other recurring callback, such as the one of the JFR
         * execution sampler, can take over the thread's only callback slot; sampling resumes when
         * that callback is uninstalled.
         */
        RecurringCallbackSupport.installBackgroundCallback(TimeUnit.MILLISECONDS.toNanos(interval), CALLBACK);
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

    @Uninterruptible(reason = "Holds the free-list lock, which other threads take in uninterruptible code.")
    private static void returnFreeTable(Pointer table) {
        if (table.readLong(DROPPED_OFFSET) > 0 || table.readLong(ARENA_USED_OFFSET) > ARENA_LONGS / 2 || table.readLong(DISTINCT_OFFSET) > BUCKETS / 2) {
            /* Too full for another thread; it stays in the list of all tables, which the dump reads. */
            return;
        }
        lockFreeTables();
        table.writeWord(NEXT_FREE_OFFSET, FREE_TABLES.get().readWord(0));
        FREE_TABLES.get().writeWord(0, table);
        unlockFreeTables();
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
            Pointer table = TABLE.get();
            if (table.isNull() || stopped) {
                return;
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
         * Open-addressed insert of the scratch stack into the thread's table. Allocation-free, and
         * uninterruptible so that a sample that starts before {@link #stopSampling} sets
         * {@link #stopped} is complete when its safepoint is reached.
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
            int hash = 1;
            for (int i = 0; i < length; i++) {
                long address = table.readLong(SCRATCH_OFFSET + i * Long.BYTES);
                hash = 31 * hash + (int) (address ^ (address >>> 32));
            }
            int index = hash & (BUCKETS - 1);
            for (int probe = 0; probe < BUCKETS; probe++) {
                int bucket = HEADER_BYTES + index * BUCKET_BYTES;
                int bucketLength = table.readInt(bucket + BUCKET_LENGTH);
                if (bucketLength == 0) {
                    long arenaUsed = table.readLong(ARENA_USED_OFFSET);
                    if (arenaUsed + length > ARENA_LONGS) {
                        table.writeLong(DROPPED_OFFSET, table.readLong(DROPPED_OFFSET) + 1);
                        return;
                    }
                    int arenaBase = HEADER_BYTES + BUCKETS * BUCKET_BYTES;
                    for (int i = 0; i < length; i++) {
                        table.writeLong(arenaBase + (int) (arenaUsed + i) * Long.BYTES, table.readLong(SCRATCH_OFFSET + i * Long.BYTES));
                    }
                    table.writeLong(ARENA_USED_OFFSET, arenaUsed + length);
                    table.writeLong(DISTINCT_OFFSET, table.readLong(DISTINCT_OFFSET) + 1);
                    table.writeInt(bucket + BUCKET_HASH, hash);
                    table.writeInt(bucket + BUCKET_LENGTH, length);
                    table.writeLong(bucket + BUCKET_ARENA, arenaUsed);
                    table.writeLong(bucket + BUCKET_COUNT, 1);
                    return;
                }
                if (bucketLength == length && table.readInt(bucket + BUCKET_HASH) == hash && sameAddresses(table, bucket, length)) {
                    table.writeLong(bucket + BUCKET_COUNT, table.readLong(bucket + BUCKET_COUNT) + 1);
                    return;
                }
                index = (index + 1) & (BUCKETS - 1);
            }
            table.writeLong(DROPPED_OFFSET, table.readLong(DROPPED_OFFSET) + 1);
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        private static boolean sameAddresses(Pointer table, int bucket, int length) {
            int arenaBase = HEADER_BYTES + BUCKETS * BUCKET_BYTES + (int) table.readLong(bucket + BUCKET_ARENA) * Long.BYTES;
            for (int i = 0; i < length; i++) {
                if (table.readLong(arenaBase + i * Long.BYTES) != table.readLong(SCRATCH_OFFSET + i * Long.BYTES)) {
                    return false;
                }
            }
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
                    long discardedSamples) {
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

    /** The current thread's table, for {@code RecorderTableNativeTest}. */
    public static Pointer currentTableForTesting() {
        return TABLE.get();
    }

    public static boolean hasSamples() {
        for (Pointer table = TABLES.get().readWord(0); table.isNonNull(); table = table.readWord(NEXT_OFFSET)) {
            if (table.readLong(SAMPLES_OFFSET) > 0) {
                return true;
            }
        }
        return false;
    }

    public static Statistics statistics(int decodedStacks) {
        long samples = 0;
        long dropped = 0;
        long truncated = 0;
        for (Pointer table = TABLES.get().readWord(0); table.isNonNull(); table = table.readWord(NEXT_OFFSET)) {
            samples += table.readLong(SAMPLES_OFFSET);
            dropped += table.readLong(DROPPED_OFFSET);
            truncated += table.readLong(TRUNCATED_OFFSET);
        }
        return new Statistics(samples, dropped, truncated, SAMPLED_THREADS.get().readLong(0), unresolvedAddresses, decodedStacks, threadsWithoutTable(), cutSamples, discardedSamples);
    }

    /**
     * Decodes every recorded address chain into method/BCI frames. Frames of the Native Image
     * runtime on top of the stack (the safepoint slow path that ran the sampler) are dropped, and
     * identical decoded stacks from all threads are merged.
     */
    public static List<DecodedSample> decodeSamples() {
        Map<DecodedStack, long[]> merged = new HashMap<>();
        cutSamples = 0;
        discardedSamples = 0;
        CodeInfoDecoder.FrameInfoCursor cursor = new CodeInfoDecoder.FrameInfoCursor();
        for (Pointer table = TABLES.get().readWord(0); table.isNonNull(); table = table.readWord(NEXT_OFFSET)) {
            int arenaBase = HEADER_BYTES + BUCKETS * BUCKET_BYTES;
            for (int b = 0; b < BUCKETS; b++) {
                int bucket = HEADER_BYTES + b * BUCKET_BYTES;
                int length = table.readInt(bucket + BUCKET_LENGTH);
                if (length == 0) {
                    continue;
                }
                long count = table.readLong(bucket + BUCKET_COUNT);
                int arena = arenaBase + (int) table.readLong(bucket + BUCKET_ARENA) * Long.BYTES;
                DecodedStack key = decode(cursor, table, arena, length, count);
                if (key != null) {
                    merged.computeIfAbsent(key, _ -> new long[1])[0] += count;
                }
            }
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

    /** The frames of a decoded stack, innermost first, and whether the stack continues beyond the outermost one. */
    private record DecodedStack(List<ProfileFrame> frames, boolean truncated) {
    }

    /**
     * The frames of one recorded address chain, innermost first; null if nothing is left. Only
     * code of the image is decoded: the code info of runtime-compiled code can be freed, and its
     * addresses reused, by the time the dump decodes them. A chain is cut at the first address
     * outside the image code and the inner part is kept as a truncated stack; a chain whose
     * innermost address is outside the image code is discarded. Both are counted, by samples.
     */
    private static DecodedStack decode(CodeInfoDecoder.FrameInfoCursor cursor, Pointer table, int arena, int length, long count) {
        List<ProfileFrame> frames = new ArrayList<>();
        boolean seenApplicationFrame = false;
        boolean truncated = false;
        for (int i = 0; i < length; i++) {
            long address = table.readLong(arena + i * Long.BYTES);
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
