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

import static com.oracle.svm.core.snippets.SnippetRuntime.findForeignCall;
import static jdk.graal.compiler.core.common.spi.ForeignCallDescriptor.CallSideEffect.NO_SIDE_EFFECT;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.snippets.SnippetRuntime.SubstrateForeignCallDescriptor;
import com.oracle.svm.core.thread.VMThreads;
import com.oracle.svm.guest.staging.c.CGlobalData;
import com.oracle.svm.guest.staging.c.CGlobalDataFactory;
import com.oracle.svm.guest.staging.core.memory.UntrackedNullableNativeMemory;
import com.oracle.svm.guest.staging.core.thread.ThreadListener;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalFactory;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalInt;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalWord;
import com.oracle.svm.guest.staging.snippets.SubstrateForeignCallTarget;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.SubstrateUtil;

import jdk.graal.compiler.core.common.spi.ForeignCallDescriptor;
import jdk.graal.compiler.graph.Node.ConstantNodeParameter;
import jdk.graal.compiler.graph.Node.NodeIntrinsic;
import jdk.graal.compiler.nodes.NamedLocationIdentity;
import jdk.graal.compiler.nodes.extended.ForeignCallNode;
import jdk.internal.misc.Unsafe;

/**
 * Sparse per-thread storage for exact counts of call edges and of switch successors.
 * <p>
 * Every thread that counts owns an open-addressing table (key, count), allocated at its first
 * event, that starts at {@link #INITIAL_BUCKETS} and doubles whenever it is half full, up to
 * {@link #MAX_BUCKETS}. The fast path probes at most {@link #MAX_PROBES} buckets and never
 * allocates; everything else (the first event, growing, a long probe chain, a table at its cap, a
 * thread without a table) goes through one foreign call. A half-full table at the cap is flushed: its counts move to the shared table and it is emptied, so it never fills up.
 * Flushes, exited threads and the dump-time snapshot fold private tables into one shared table of
 * the same layout, without a lock ({@link #mergeIntoShared}). It grows without copying
 * ({@link #growShared}), so a key is dropped only when native memory runs out or the shared table
 * is full at its cap ({@link #MAX_SHARED_BUCKETS}).
 */
public final class CallCountProfileRecorder implements ThreadListener {
    /**
     * Most counters the table keys can tell apart: a key is the counter index plus one, as an
     * unsigned 32-bit value, so every non-negative int index fits.
     */
    private static final int MAX_COUNTERS = Integer.MAX_VALUE;
    /** Buckets of a fresh per-thread table (128 KB). */
    private static final int INITIAL_BUCKETS = 8_192;
    /** Largest per-thread table (4 MB); at half full it is flushed into the shared table. */
    private static final int MAX_BUCKETS = 262_144;
    /** Buckets of a fresh shared table. */
    private static final int INITIAL_SHARED_BUCKETS = 262_144;
    /**
     * Largest shared table (1 GB): bucket offsets are int byte offsets. A shared table at this cap
     * fills up instead of growing.
     */
    private static final int MAX_SHARED_BUCKETS = 1 << 26;
    /** Longest probe chain the inlined fast path follows before it calls the slow path. */
    private static final int MAX_PROBES = 8;
    private static final int HEADER_BYTES = 48;
    /**
     * Events counted into a shared table, set when a table is merged into it. A thread's own table
     * keeps it 0, so that counting an event writes only its bucket: its events are the sum of its
     * counts ({@link #eventsOf}).
     */
    private static final int TOTAL_OFFSET = 0;
    private static final int DROPPED_OFFSET = 8;
    /** Bucket count minus one; swapped together with the table pointer on growth. */
    private static final int MASK_OFFSET = 16;
    /** Occupied buckets; a table grows when this reaches half the bucket count. */
    private static final int SIZE_OFFSET = 24;
    /** The next of the tables that the shared table replaced as it grew ({@link #SHARED_RETIRED}). */
    private static final int NEXT_OFFSET = 32;
    private static final int BUCKET_BYTES = 16;
    private static final int BUCKET_KEY = 0;
    private static final int BUCKET_COUNT = 8;

    private static final Unsafe UNSAFE = Unsafe.getUnsafe();
    private static final FastThreadLocalWord<Pointer> TABLE = FastThreadLocalFactory.createWord("CallCountProfileRecorder.table");
    /**
     * Not 0 once the thread will get no table: its table could not be allocated or was released
     * when the thread exited. The thread then drops its events ({@link #dropWithoutTable}). Only
     * the slow path and the release of the table access it, never instrumented code, so the slow
     * path need not declare that it writes it.
     */
    private static final FastThreadLocalInt NO_TABLE = FastThreadLocalFactory.createInt("CallCountProfileRecorder.noTable");

    /**
     * Memory location of the table contents. The tables are native memory that no Java code can
     * reach, so the fast path reads and writes them under this location only. The snippet that
     * inlines the fast path into instrumented code lists this location and
     * {@link #tablePointerLocation()} as its private locations ({@code SnippetInfo}): locations that
     * only the snippet accesses. The snippet's reads and writes then need not be ordered against the
     * other memory accesses of the method it is inlined into, so a counter update does not stop the
     * compiler from moving, combining or removing the method's own loads and stores. The slow path
     * runs as {@link #INCREMENT_SLOW_PATH}, which writes only these two locations (it may replace the
     * table).
     */
    public static final LocationIdentity TABLE_LOCATION = NamedLocationIdentity.mutable("PGOCallCountTables");

    /** The foreign call of {@link #incrementSlowPath}, the rare path of the inlined increment. */
    public static final SubstrateForeignCallDescriptor INCREMENT_SLOW_PATH = findForeignCall(CallCountProfileRecorder.class, "incrementSlowPath", NO_SIDE_EFFECT, TABLE_LOCATION,
                    TABLE.getLocationIdentity());
    /** Pointer to the shared table; allocated lazily and replaced on growth ({@link #growShared}), with compare-and-swap. */
    private static final CGlobalData<Pointer> SHARED = CGlobalDataFactory.createWord();
    /**
     * The tables that the shared table replaced as it grew since the last snapshot, linked through
     * {@link #NEXT_OFFSET}; null if it did not grow. Threads may still add to them until the next
     * safepoint; a snapshot joins them with the shared table ({@link #collapseSharedTables}).
     */
    private static final CGlobalData<Pointer> SHARED_RETIRED = CGlobalDataFactory.createWord();
    /** Events that could not be counted in any table: no table could be allocated, or the shared table is full. */
    private static final CGlobalData<Pointer> SHARED_DROPPED = CGlobalDataFactory.createWord();
    /** Call edges by counter index. Switch successors take indexes too but have no entry here. */
    private static final ConcurrentMap<Integer, CallCountProfileKey> KEYS = new ConcurrentHashMap<>();
    private static final AtomicInteger NEXT_INDEX = new AtomicInteger();
    /**
     * Counts made on the host, where there are no native tables: the writer tests
     * ({@code IprofWriterTest}) count through {@link #incrementHosted} and read through the snapshot.
     */
    private static final ConcurrentMap<Integer, Long> HOSTED_COUNTS = SubstrateUtil.HOSTED ? new ConcurrentHashMap<>() : null;
    /**
     * Call edges are created after analysis, during compilation. This placeholder, created when the
     * class is initialized at build time, lets the analysis see a numbered
     * {@link CallCountProfileKey} in {@link #KEYS} with all its fields set; the writer and
     * the statistics leave it out.
     */
    private static final CallCountProfileKey REACHABILITY_PLACEHOLDER = create(
                    new ProfileFrame[]{new ProfileFrame("Lcom/oracle/svm/core/pgo/CallCountProfileRecorder;.__unused__()V", 0)});

    private static boolean enabled;
    /**
     * The shared table as the last snapshot took it over; null before the first snapshot or if no
     * event was counted. Only a snapshot changes it, at a safepoint, so the thread that takes the
     * snapshots reads it in place without the lock.
     */
    private static final CGlobalData<Pointer> SNAPSHOT = CGlobalDataFactory.createWord();
    /** Whether a snapshot was taken; {@link #snapshotTotal} and {@link #snapshotDropped} are then set. */
    private static boolean snapshotTaken;
    private static long snapshotTotal;
    private static long snapshotDropped;

    private CallCountProfileRecorder() {
    }

    /**
     * Location of the per-thread table pointer. The snippet that inlines the fast path lists it as a
     * private location, see {@link #TABLE_LOCATION}.
     */
    public static LocationIdentity tablePointerLocation() {
        return TABLE.getLocationIdentity();
    }

    /**
     * Turns call counting on for the image being built. Named apart from {@link #create}, which
     * creates the key of one call edge.
     *
     * @return the thread listener that folds each thread's table into the shared one when the
     *         thread exits or detaches
     */
    public static CallCountProfileRecorder createRecorder() {
        enabled = true;
        return new CallCountProfileRecorder();
    }

    /** Whether the image counts calls, that is, whether {@link #createRecorder} ran at build time. */
    public static boolean isEnabled() {
        return enabled;
    }

    /**
     * Gives out the next counter index, for a call edge ({@link #register}) or a switch successor
     * ({@link SwitchProfileKey}) whose counter node reached machine code. Both are counted in
     * the same tables; only call edges also have a {@link CallCountProfileKey} in
     * {@link #KEYS}, because a switch's own key holds its successors.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    public static int allocateIndex() {
        int index = NEXT_INDEX.getAndIncrement();
        if (index < 0 || index >= MAX_COUNTERS) {
            throw new IllegalStateException("PGO call-count profiler: the image has more than " + MAX_COUNTERS + " call edges and switch successors, the most its table keys can tell apart");
        }
        return index;
    }

    /** Creates the key of a call edge with its counter index right away, as if compiled code already used it. */
    @Platforms(Platform.HOSTED_ONLY.class)
    public static CallCountProfileKey create(ProfileFrame[] context) {
        CallCountProfileKey key = createUnnumbered(context);
        key.counterIndexForCode();
        return key;
    }

    /**
     * Creates the key of one call edge. The key is numbered and registered only when one of
     * its counter nodes is lowered ({@link CallCountProfileKey#counterIndexForCode()}).
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    public static CallCountProfileKey createUnnumbered(ProfileFrame[] context) {
        if (context.length == 0) {
            throw new IllegalArgumentException("PGO call-count profiler: a call edge needs a calling context");
        }
        return new CallCountProfileKey(CallCountProfileKey.NO_INDEX, context);
    }

    /** Gives a call-edge key the next counter index and adds it to the registry the writer reads. */
    @Platforms(Platform.HOSTED_ONLY.class)
    static int register(CallCountProfileKey key) {
        int index = allocateIndex();
        KEYS.put(index, key);
        return index;
    }

    /** Counters numbered so far, call edges and switch successors, that is, counters compiled code uses. */
    @Platforms(Platform.HOSTED_ONLY.class)
    public static int numberedCounterCount() {
        return NEXT_INDEX.get() - 1; // without the reachability placeholder
    }

    @Override
    @Uninterruptible(reason = "Only uninterruptible code may be executed after Thread.exit.")
    public void afterThreadExit(IsolateThread isolateThread, Thread javaThread) {
        releaseTable(isolateThread);
    }

    /** A thread without a {@link Thread} object gets no {@link #afterThreadExit}; its table is released here. */
    @Override
    @Uninterruptible(reason = "Only uninterruptible code may be executed while the thread detaches.")
    public void beforeThreadDetach(IsolateThread isolateThread) {
        releaseTable(isolateThread);
    }

    /**
     * Folds the thread's table into the shared table and frees it; does nothing if it has none. The
     * thread gets no new table: an event it records later is dropped.
     */
    @Uninterruptible(reason = "Only uninterruptible code may be executed after Thread.exit.")
    private static void releaseTable(IsolateThread isolateThread) {
        NO_TABLE.set(isolateThread, 1);
        Pointer table = TABLE.get(isolateThread);
        if (table.isNonNull()) {
            mergeIntoShared(table, false);
            TABLE.set(isolateThread, Word.nullPointer());
            UntrackedNullableNativeMemory.free(table);
        }
    }

    /** Counts one execution of counter {@code counterIndex} in {@link #HOSTED_COUNTS}, for the writer tests. */
    static void incrementHosted(int counterIndex) {
        HOSTED_COUNTS.merge(counterIndex, 1L, Long::sum);
    }

    /**
     * Counts one execution of counter {@code counterIndex} in the current thread's table. This is the
     * fast path that the snippet of {@code CallCountProfileCounterNode} inlines before every
     * instrumented call and into every instrumented switch successor, so it has to stay small and
     * harmless to the code around it:
     * <ul>
     * <li>It reads and writes only the thread's table ({@link #TABLE_LOCATION}) and the table pointer
     * ({@link #tablePointerLocation()}), which the snippet declares private. The counter node can
     * therefore lower to this code without being a memory kill, that is, without a barrier to the
     * compiler's optimization of the method's own loads and stores.</li>
     * <li>It cannot throw and does not allocate, so the inlined code needs no exception edge and no
     * frame state.</li>
     * <li>Everything rare (no table yet, a half-full table, a long probe chain) is the out-of-line
     * call {@link #incrementSlowPath}.</li>
     * </ul>
     */
    @Uninterruptible(reason = "Counter key and total publication must be observed atomically by a safepoint snapshot.")
    public static void increment(int counterIndex) {
        /* Inlined unsigned widening: Integer.toUnsignedLong is not @Uninterruptible. */
        long key = (counterIndex + 1) & 0xffffffffL;
        Pointer table = TABLE.get();
        if (table.isNull() || !addBounded(table, key)) {
            callSlowPath(INCREMENT_SLOW_PATH, key);
        }
    }

    @NodeIntrinsic(value = ForeignCallNode.class)
    private static native void callSlowPath(@ConstantNodeParameter ForeignCallDescriptor descriptor, long key);

    /**
     * Rare path: allocates the thread's table at its first event, grows the private table when it
     * is half full, or flushes it into the shared table when it is half full at its cap, then
     * inserts with an unbounded probe. A thread without a table drops the event
     * ({@link #dropWithoutTable}).
     */
    @SubstrateForeignCallTarget(stubCallingConvention = false, fullyUninterruptible = true)
    @Uninterruptible(reason = "May replace the thread's table and writes native counter memory; needs no deoptimization state.")
    private static void incrementSlowPath(long key) {
        Pointer table = TABLE.get();
        if (table.isNull()) {
            table = allocateFirstTable();
        }
        if (table.isNonNull()) {
            table = growOrFlushIfHalfFull(table);
            if (addUnbounded(table, key, 1)) {
                return;
            }
        }
        dropWithoutTable(1);
    }

    /**
     * Gives the current thread its table at its first event, so that a thread that records nothing
     * costs no table and attaching a thread allocates nothing. Returns null if the thread gets no
     * table ({@link #NO_TABLE}); if the allocation fails, the thread does not try again.
     */
    @Uninterruptible(reason = "Called from the uninterruptible slow path.")
    private static Pointer allocateFirstTable() {
        if (NO_TABLE.get() != 0) {
            return Word.nullPointer();
        }
        Pointer table = allocateTable(INITIAL_BUCKETS);
        if (table.isNull()) {
            NO_TABLE.set(1);
        } else {
            TABLE.set(table);
        }
        return table;
    }

    /**
     * Fast-path insert: follows at most {@link #MAX_PROBES} buckets and refuses to fill the table past
     * half, so chains stay short and the slow path grows the table in time.
     */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static boolean addBounded(Pointer table, long key) {
        int mask = (int) table.readLong(MASK_OFFSET, TABLE_LOCATION);
        int index = mix(key) & mask;
        for (int probe = 0; probe < MAX_PROBES; probe++) {
            int bucket = HEADER_BYTES + index * BUCKET_BYTES;
            long existing = table.readLong(bucket + BUCKET_KEY, TABLE_LOCATION);
            if (existing == key) {
                table.writeLong(bucket + BUCKET_COUNT, table.readLong(bucket + BUCKET_COUNT, TABLE_LOCATION) + 1, TABLE_LOCATION);
                return true;
            }
            if (existing == 0) {
                long size = table.readLong(SIZE_OFFSET, TABLE_LOCATION);
                if (size * 2 >= mask + 1L) {
                    return false;
                }
                table.writeLong(bucket + BUCKET_COUNT, 1, TABLE_LOCATION);
                table.writeLong(bucket + BUCKET_KEY, key, TABLE_LOCATION);
                table.writeLong(SIZE_OFFSET, size + 1, TABLE_LOCATION);
                return true;
            }
            index = (index + 1) & mask;
        }
        return false;
    }

    /** Slow-path insert: probes the whole table; fails only when every bucket is taken. */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static boolean addUnbounded(Pointer table, long key, long count) {
        int mask = (int) table.readLong(MASK_OFFSET, TABLE_LOCATION);
        int index = mix(key) & mask;
        for (int probe = 0; probe <= mask; probe++) {
            int bucket = HEADER_BYTES + index * BUCKET_BYTES;
            long existing = table.readLong(bucket + BUCKET_KEY, TABLE_LOCATION);
            if (existing == key) {
                table.writeLong(bucket + BUCKET_COUNT, table.readLong(bucket + BUCKET_COUNT, TABLE_LOCATION) + count, TABLE_LOCATION);
                return true;
            }
            if (existing == 0) {
                table.writeLong(bucket + BUCKET_COUNT, count, TABLE_LOCATION);
                table.writeLong(bucket + BUCKET_KEY, key, TABLE_LOCATION);
                table.writeLong(SIZE_OFFSET, table.readLong(SIZE_OFFSET, TABLE_LOCATION) + 1, TABLE_LOCATION);
                return true;
            }
            index = (index + 1) & mask;
        }
        return false;
    }

    /** A zeroed table with {@code buckets} buckets and its mask set; null on allocation failure. */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static Pointer allocateTable(int buckets) {
        Pointer table = UntrackedNullableNativeMemory.calloc(Word.unsigned(HEADER_BYTES).add(Word.unsigned(buckets).multiply(BUCKET_BYTES)));
        if (table.isNonNull()) {
            table.writeLong(MASK_OFFSET, buckets - 1L, TABLE_LOCATION);
        }
        return table;
    }

    /**
     * Doubles the thread's table when it is at least half full and below {@link #MAX_BUCKETS}. A
     * half-full table at the cap, or one that cannot grow for lack of memory, is flushed instead:
     * its counts move to the shared table and it is emptied. A private table therefore never fills
     * up, which would make every search for a missing key scan all buckets. Runs only in the
     * uninterruptible slow path, so a safepoint snapshot sees either the old table or the complete
     * new one. Returns the table to use (the old one when it was flushed or nothing was done).
     */
    @Uninterruptible(reason = "Swaps the thread's table; must not be interrupted by a snapshot.")
    private static Pointer growOrFlushIfHalfFull(Pointer table) {
        long buckets = table.readLong(MASK_OFFSET, TABLE_LOCATION) + 1;
        if (table.readLong(SIZE_OFFSET, TABLE_LOCATION) * 2 < buckets) {
            return table;
        }
        Pointer grown = buckets < MAX_BUCKETS ? rehash(table, (int) (buckets * 2)) : Word.nullPointer();
        if (grown.isNull()) {
            mergeIntoShared(table, true);
            return table;
        }
        TABLE.set(grown);
        UntrackedNullableNativeMemory.free(table);
        return grown;
    }

    /** Copies a table into a fresh one with {@code buckets} buckets; null on allocation failure. */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static Pointer rehash(Pointer source, int buckets) {
        Pointer target = allocateTable(buckets);
        if (target.isNull()) {
            return target;
        }
        target.writeLong(TOTAL_OFFSET, source.readLong(TOTAL_OFFSET, TABLE_LOCATION), TABLE_LOCATION);
        target.writeLong(DROPPED_OFFSET, source.readLong(DROPPED_OFFSET, TABLE_LOCATION), TABLE_LOCATION);
        int sourceMask = (int) source.readLong(MASK_OFFSET, TABLE_LOCATION);
        for (int index = 0; index <= sourceMask; index++) {
            int bucket = HEADER_BYTES + index * BUCKET_BYTES;
            long key = source.readLong(bucket + BUCKET_KEY, TABLE_LOCATION);
            if (key != 0) {
                addUnbounded(target, key, source.readLong(bucket + BUCKET_COUNT, TABLE_LOCATION));
            }
        }
        return target;
    }

    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static void clearTable(Pointer table) {
        int mask = (int) table.readLong(MASK_OFFSET, TABLE_LOCATION);
        for (int index = 0; index <= mask; index++) {
            int bucket = HEADER_BYTES + index * BUCKET_BYTES;
            table.writeLong(bucket + BUCKET_KEY, 0, TABLE_LOCATION);
            table.writeLong(bucket + BUCKET_COUNT, 0, TABLE_LOCATION);
        }
        table.writeLong(TOTAL_OFFSET, 0, TABLE_LOCATION);
        table.writeLong(DROPPED_OFFSET, 0, TABLE_LOCATION);
        table.writeLong(SIZE_OFFSET, 0, TABLE_LOCATION);
    }

    /**
     * Bucket index of {@code key} before masking: the first half of the MurmurHash3 64-bit finalizer
     * ({@code fmix64}), that is, a shift-xor, one multiplication and a second shift-xor that folds
     * the product's high bits into the low bits the mask keeps. It costs one multiplication on the
     * fast path. With linear probing at the half load that the tables allow, it spreads consecutive,
     * random and strided keys, and the type profile recorder's (site, type) keys, about as well as an
     * ideal random hash, so few keys need more probes than the fast path follows
     * ({@link #MAX_PROBES}). The full {@code fmix64}, with a second multiplication, spreads them no
     * better; without any mixing, strided keys and (site, type) keys form long probe chains.
     */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static int mix(long key) {
        long value = key;
        value ^= value >>> 33;
        value *= 0xff51afd7ed558ccdL;
        value ^= value >>> 33;
        return (int) value;
    }

    /**
     * The current thread's table, for {@code RecorderTableNativeTest}: the test installs tables of
     * its own and checks them after the production code has grown, flushed or cleared them.
     */
    public static Pointer currentTableForTesting() {
        return TABLE.get();
    }

    /** Sets the current thread's table, for {@code RecorderTableNativeTest}. */
    public static void setTableForTesting(Pointer table) {
        TABLE.set(table);
    }

    /**
     * Drops an event of a thread without a private table, which only a thread whose table could not
     * be allocated or that exited has, and counts it as dropped with one atomic add. Counting it in
     * the shared table would make every event of such a thread a compare-and-swap in a table that
     * all threads write. An isolate that does not record drops the event without counting it.
     */
    @Uninterruptible(reason = "Called from the uninterruptible slow path.")
    private static void dropWithoutTable(long count) {
        if (ProfileRecordingIsolate.records()) {
            addSharedDropped(count);
        }
    }

    /**
     * The events counted into {@code table}, whose counts sum to {@code counted}. A thread's own
     * table keeps no total, so its events are its counts. A shared table, which a snapshot gives
     * back to be merged, keeps its total, which also holds the events it had no room for.
     */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static long eventsOf(Pointer table, long counted) {
        long total = table.readLong(TOTAL_OFFSET, TABLE_LOCATION);
        return total > counted ? total : counted;
    }

    /**
     * Folds a table into the shared table and optionally clears it. In an isolate that does not
     * record, the counts are dropped instead.
     * <p>
     * It takes no lock: it adds each key to the shared table with a compare-and-swap of the key and
     * an atomic add of the count, as {@link BranchProfileRecorder#mergeIntoShared} does for the
     * branch counters, so no thread waits for another one in uninterruptible code, where it could
     * not reach a safepoint. A thread that folds is busy only for as long as its own table takes. A
     * half-full shared table is not copied into a bigger one, which for a table of up to 1 GB would
     * keep the thread busy for long: {@link #growShared} puts a new table in its place and
     * keeps the old one, which a snapshot joins with the new one ({@link #collapseSharedTables}).
     * A thread that folds does not reach a safepoint before it is done, so a snapshot, which runs at
     * a safepoint, never sees a fold half done.
     */
    @Uninterruptible(reason = "Called after Thread.exit, at a safepoint, or from the uninterruptible slow path.")
    private static void mergeIntoShared(Pointer source, boolean clear) {
        if (!ProfileRecordingIsolate.records()) {
            if (clear) {
                clearTable(source);
            }
            return;
        }
        long counted = 0;
        boolean mayGrow = true;
        Pointer shared = Word.nullPointer();
        int sourceMask = (int) source.readLong(MASK_OFFSET, TABLE_LOCATION);
        for (int index = 0; index <= sourceMask; index++) {
            int bucket = HEADER_BYTES + index * BUCKET_BYTES;
            long key = source.readLong(bucket + BUCKET_KEY, TABLE_LOCATION);
            if (key != 0) {
                long count = source.readLong(bucket + BUCKET_COUNT, TABLE_LOCATION);
                counted += count;
                shared = sharedTableOrAllocate();
                if (mayGrow && shared.isNonNull() && needsToGrow(shared)) {
                    Pointer grown = growShared(shared);
                    mayGrow = grown.isNonNull();
                    shared = mayGrow ? grown : shared;
                }
                if (shared.isNull() || !addAtomic(shared, key, count)) {
                    addSharedDropped(count);
                }
            }
        }
        shared = sharedTableOrAllocate();
        if (shared.isNonNull()) {
            addToHeader(shared, TOTAL_OFFSET, eventsOf(source, counted));
            addToHeader(shared, DROPPED_OFFSET, source.readLong(DROPPED_OFFSET, TABLE_LOCATION));
        } else {
            /* No shared table could be allocated: every count was dropped; the events with no room too. */
            addSharedDropped(eventsOf(source, counted) - counted);
        }
        if (clear) {
            clearTable(source);
        }
    }

    /** The shared table as last published; null if none was allocated yet. */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static Pointer sharedTable() {
        return Word.pointer(UNSAFE.getLongAcquire(null, SHARED.get().rawValue()));
    }

    /**
     * The shared table, allocated on first use; null if it could not be allocated. Of the threads
     * that allocate it at the same time, one publishes its table; the others free theirs.
     */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static Pointer sharedTableOrAllocate() {
        Pointer shared = sharedTable();
        if (shared.isNonNull()) {
            return shared;
        }
        Pointer allocated = allocateTable(INITIAL_SHARED_BUCKETS);
        if (allocated.isNull()) {
            return allocated;
        }
        if (!UNSAFE.compareAndSetLong(null, SHARED.get().rawValue(), 0, allocated.rawValue())) {
            UntrackedNullableNativeMemory.free(allocated);
        }
        return sharedTable();
    }

    /** Whether {@code shared} is half full and below {@link #MAX_SHARED_BUCKETS}. */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static boolean needsToGrow(Pointer shared) {
        long buckets = shared.readLong(MASK_OFFSET, TABLE_LOCATION) + 1;
        return buckets < MAX_SHARED_BUCKETS && UNSAFE.getLongVolatile(null, shared.add(SIZE_OFFSET).rawValue()) * 2 >= buckets;
    }

    /**
     * Replaces the shared table {@code shared}, which is half full, by an empty one with twice the
     * buckets, and returns the shared table to add to from now on; null if no bigger table could be
     * allocated, so that the caller stops trying for this fold. The replaced table is not copied: it
     * moves to {@link #SHARED_RETIRED} with what it counted, and a snapshot joins it with the others
     * ({@link #collapseSharedTables}). A thread that read the shared table before it was replaced
     * may still add to the old one, which the snapshot counts too. Of the threads that replace a
     * table at the same time, one wins; the others free their table.
     */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static Pointer growShared(Pointer shared) {
        Pointer grown = allocateTable((int) ((shared.readLong(MASK_OFFSET, TABLE_LOCATION) + 1) * 2));
        if (grown.isNull()) {
            return grown;
        }
        if (!UNSAFE.compareAndSetLong(null, SHARED.get().rawValue(), shared.rawValue(), grown.rawValue())) {
            /* Another thread replaced it first. */
            UntrackedNullableNativeMemory.free(grown);
            return sharedTable();
        }
        long retired;
        do {
            retired = UNSAFE.getLongVolatile(null, SHARED_RETIRED.get().rawValue());
            shared.writeLong(NEXT_OFFSET, retired, TABLE_LOCATION);
        } while (!UNSAFE.compareAndSetLong(null, SHARED_RETIRED.get().rawValue(), retired, shared.rawValue()));
        return grown;
    }

    /**
     * Adds {@code count} to the count of {@code key} in a shared table, which other threads add to
     * at the same time: an empty bucket is taken with a compare-and-swap of its key, and the count
     * is added atomically. A key, once in a bucket, stays there. Fails only when every bucket is
     * taken by another key.
     */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static boolean addAtomic(Pointer table, long key, long count) {
        int mask = (int) table.readLong(MASK_OFFSET, TABLE_LOCATION);
        int index = mix(key) & mask;
        for (int probe = 0; probe <= mask; probe++) {
            Pointer bucket = table.add(HEADER_BYTES + index * BUCKET_BYTES);
            long existing = UNSAFE.getLongVolatile(null, bucket.add(BUCKET_KEY).rawValue());
            if (existing == 0) {
                if (UNSAFE.compareAndSetLong(null, bucket.add(BUCKET_KEY).rawValue(), 0, key)) {
                    UNSAFE.getAndAddLong(null, table.add(SIZE_OFFSET).rawValue(), 1);
                    existing = key;
                } else {
                    existing = UNSAFE.getLongVolatile(null, bucket.add(BUCKET_KEY).rawValue());
                }
            }
            if (existing == key) {
                UNSAFE.getAndAddLong(null, bucket.add(BUCKET_COUNT).rawValue(), count);
                return true;
            }
            index = (index + 1) & mask;
        }
        return false;
    }

    /** Atomically adds {@code value} to the header field at {@code offset} of a shared table. */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static void addToHeader(Pointer table, int offset, long value) {
        if (value != 0) {
            UNSAFE.getAndAddLong(null, table.add(offset).rawValue(), value);
        }
    }

    /**
     * Joins the shared table with the tables that it replaced as it grew ({@link #SHARED_RETIRED})
     * into one table, which holds every key once; does nothing if it did not grow. Runs at a
     * safepoint, where no thread folds a table, and where the time it takes delays no safepoint. The
     * new table has room for as many keys as all the tables hold together, unless that is more than
     * {@link #MAX_SHARED_BUCKETS} allows; whatever does not fit is dropped. If it cannot be allocated,
     * the retired tables are folded into the shared one.
     */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static void collapseSharedTables() {
        Pointer current = SHARED.get().readWord(0);
        Pointer retired = SHARED_RETIRED.get().readWord(0);
        if (retired.isNull()) {
            return;
        }
        long keys = current.readLong(SIZE_OFFSET, TABLE_LOCATION);
        for (Pointer table = retired; table.isNonNull(); table = table.readWord(NEXT_OFFSET)) {
            keys += table.readLong(SIZE_OFFSET, TABLE_LOCATION);
        }
        long buckets = INITIAL_SHARED_BUCKETS;
        while (buckets < MAX_SHARED_BUCKETS && keys * 2 > buckets) {
            buckets *= 2;
        }
        Pointer joined = allocateTable((int) buckets);
        if (joined.isNonNull()) {
            foldTable(joined, current);
            UntrackedNullableNativeMemory.free(current);
        } else {
            joined = current;
        }
        Pointer table = retired;
        while (table.isNonNull()) {
            Pointer next = table.readWord(NEXT_OFFSET);
            foldTable(joined, table);
            UntrackedNullableNativeMemory.free(table);
            table = next;
        }
        SHARED.get().writeWord(0, joined);
        SHARED_RETIRED.get().writeWord(0, Word.nullPointer());
    }

    /** Adds the counts, the total and the dropped events of {@code table} to {@code target}; what has no room in it is dropped. */
    @Uninterruptible(reason = "Operates only on native counter tables.")
    private static void foldTable(Pointer target, Pointer table) {
        int mask = (int) table.readLong(MASK_OFFSET, TABLE_LOCATION);
        for (int index = 0; index <= mask; index++) {
            int bucket = HEADER_BYTES + index * BUCKET_BYTES;
            long key = table.readLong(bucket + BUCKET_KEY, TABLE_LOCATION);
            if (key != 0 && !addUnbounded(target, key, table.readLong(bucket + BUCKET_COUNT, TABLE_LOCATION))) {
                /* Its events are in the total that the target takes over. */
                addSharedDropped(table.readLong(bucket + BUCKET_COUNT, TABLE_LOCATION));
            }
        }
        target.writeLong(TOTAL_OFFSET, target.readLong(TOTAL_OFFSET, TABLE_LOCATION) + table.readLong(TOTAL_OFFSET, TABLE_LOCATION), TABLE_LOCATION);
        target.writeLong(DROPPED_OFFSET, target.readLong(DROPPED_OFFSET, TABLE_LOCATION) + table.readLong(DROPPED_OFFSET, TABLE_LOCATION), TABLE_LOCATION);
    }

    @Uninterruptible(reason = "May be called while a thread is attaching or exiting.")
    private static void addSharedDropped(long count) {
        if (count != 0) {
            UNSAFE.getAndAddLong(null, SHARED_DROPPED.get().rawValue(), count);
        }
    }

    /**
     * Takes a snapshot at a safepoint: folds the live threads' tables into the shared table and takes
     * the shared table over as the snapshot, which {@link #getCount} and {@link #statistics} read in
     * place. It copies nothing, so it needs no memory for a copy, and it runs no instrumented code.
     * On the host, which has no tables, the snapshot reads {@link #HOSTED_COUNTS} instead.
     */
    private static void takeSnapshot() {
        if (SubstrateUtil.HOSTED) {
            takeHostedSnapshot();
            return;
        }
        ProfileSnapshotOperation.take(null, true, false);
    }

    /** The totals of {@link #HOSTED_COUNTS}, which {@link #getCount} then reads on the host. */
    private static void takeHostedSnapshot() {
        long total = 0;
        for (long count : HOSTED_COUNTS.values()) {
            total += count;
        }
        snapshotTotal = total;
        snapshotDropped = 0;
        snapshotTaken = true;
    }

    /**
     * Takes the shared table over as the snapshot; events counted later go into a new shared table.
     * The previous snapshot's table, if any, becomes the shared table again first and takes in what
     * was counted since, so every snapshot holds all events counted so far. Runs at a safepoint,
     * after the live threads' tables were folded into the shared table.
     */
    @Uninterruptible(reason = "Replaces the shared table, which threads add to in uninterruptible code; runs at a safepoint, so none does meanwhile.")
    private static void takeOverSharedTable() {
        collapseSharedTables();
        Pointer previous = SNAPSHOT.get().readWord(0);
        if (previous.isNonNull()) {
            Pointer counted = SHARED.get().readWord(0);
            SHARED.get().writeWord(0, previous);
            if (counted.isNonNull()) {
                mergeIntoShared(counted, false);
                UntrackedNullableNativeMemory.free(counted);
                /* The merge may have grown the table. */
                collapseSharedTables();
            }
        }
        Pointer shared = SHARED.get().readWord(0);
        SHARED.get().writeWord(0, Word.nullPointer());
        SNAPSHOT.get().writeWord(0, shared);
        long total = 0;
        long dropped = SHARED_DROPPED.get().readLong(0);
        if (shared.isNonNull()) {
            total = shared.readLong(TOTAL_OFFSET);
            dropped += shared.readLong(DROPPED_OFFSET);
        }
        snapshotTotal = total;
        snapshotDropped = dropped;
        snapshotTaken = true;
    }

    /** The count of {@code key} in the snapshot's table, 0 if it holds none; read in place. */
    private static long countInSnapshot(long key) {
        Pointer table = SNAPSHOT.get().readWord(0);
        if (table.isNull()) {
            return 0;
        }
        int mask = (int) table.readLong(MASK_OFFSET);
        int index = mix(key) & mask;
        for (int probe = 0; probe <= mask; probe++) {
            int bucket = HEADER_BYTES + index * BUCKET_BYTES;
            long existing = table.readLong(bucket + BUCKET_KEY);
            if (existing == key) {
                return table.readLong(bucket + BUCKET_COUNT);
            }
            if (existing == 0) {
                return 0;
            }
            index = (index + 1) & mask;
        }
        return 0;
    }

    /**
     * The call-count part of {@link ProfileSnapshotOperation}: folds the live threads' tables into
     * the shared table and takes the shared table over as the snapshot ({@link #takeOverSharedTable}).
     * Runs at a safepoint and allocates nothing on the Java heap.
     */
    static void takeSnapshotAtSafepoint() {
        for (IsolateThread thread = VMThreads.firstThread(); thread.isNonNull(); thread = VMThreads.nextThread(thread)) {
            Pointer table = TABLE.get(thread);
            if (table.isNonNull()) {
                mergeIntoShared(table, true);
            }
        }
        takeOverSharedTable();
    }

    /** The count of a call edge or switch successor in the last snapshot; takes one if none exists. */
    public static long getCount(int counterIndex) {
        if (!snapshotTaken) {
            takeSnapshot();
        }
        if (SubstrateUtil.HOSTED) {
            return HOSTED_COUNTS.getOrDefault(counterIndex, 0L);
        }
        return countInSnapshot((counterIndex + 1) & 0xffffffffL);
    }

    /**
     * The call edges whose counters compiled code uses.
     *
     * @return a new list of the keys, ordered by calling context
     */
    public static List<CallCountProfileKey> getKeys() {
        List<CallCountProfileKey> result = new ArrayList<>();
        for (CallCountProfileKey key : KEYS.values()) {
            if (key != REACHABILITY_PLACEHOLDER) {
                result.add(key);
            }
        }
        result.sort(Comparator.comparing(CallCountProfileKey::context, ProfileFrame.CONTEXT_ORDER));
        return result;
    }

    /**
     * Takes the snapshot that {@link #getCount} reads, on its own. The dump takes it together with the
     * other recorders' snapshots ({@link ProfileSnapshotOperation#takeForDump}).
     */
    public static void prepareSnapshot() {
        takeSnapshot();
    }

    /**
     * What the call-count tables saw, for the dump's statistics.
     *
     * @return the statistics of the last snapshot, which is taken now if none exists
     */
    public static Statistics statistics() {
        if (!snapshotTaken) {
            takeSnapshot();
        }
        Pointer table = SNAPSHOT.get().readWord(0);
        int keys = table.isNull() ? 0 : (int) table.readLong(SIZE_OFFSET);
        long attributed = 0;
        int mappedKeys = 0;
        for (int counterIndex : KEYS.keySet()) {
            long count = countInSnapshot((counterIndex + 1) & 0xffffffffL);
            if (count != 0) {
                mappedKeys++;
                attributed += count;
            }
        }
        return new Statistics(KEYS.size() - 1, snapshotTotal, snapshotDropped, keys, mappedKeys, attributed);
    }

    /**
     * What the call-count tables saw: the numbered call edges, the counted events (call edges and
     * switch successors), the events no table had room for, the distinct counters that were hit, and
     * how many of those counters and of their events belong to call edges.
     */
    public record Statistics(int callEdges, long events, long dropped, int keys, int mappedKeys, long attributedEvents) {
    }
}
