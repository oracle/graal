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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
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
 * Allocation-free recorder of the dynamic types that {@code --pgo-instrument} images observe at two
 * kinds of sites: the receiver of an indirect call ({@code virtualInvokeProfiles}) and the object
 * of a monitor enter ({@code monitorProfiles}). Each receiver site has its own counts per type;
 * monitor profiles are global per type, so every monitor enter counts into one shared site
 * ({@link #monitorKey()}).
 * <p>
 * Same storage shape as {@link CallCountProfileRecorder}: a per-thread open-addressing table keyed
 * by (site, type id) that starts at {@link #INITIAL_BUCKETS} and doubles whenever it is half full,
 * up to {@link #MAX_BUCKETS}, and is flushed into the shared table when it is half full at the cap;
 * a fast path bounded to {@link #MAX_PROBES} probes; one foreign call for the first event, which
 * allocates the thread's table, growth, flushes, long chains, or a missing table; and a shared
 * table of the same layout, into which private tables are merged without a lock
 * ({@link #mergeIntoShared}) and which grows without copying ({@link #growShared}).
 */
public final class TypeProfileRecorder implements ThreadListener {
    /**
     * Most sites the table keys can tell apart: a key holds the site index plus one in its upper 32
     * bits, so every non-negative int index fits.
     */
    private static final int MAX_SITES = Integer.MAX_VALUE;
    /** Buckets of a fresh per-thread table (256 KB). */
    private static final int INITIAL_BUCKETS = 16_384;
    /** Largest per-thread table (4 MB); at half full it is flushed into the shared table. */
    private static final int MAX_BUCKETS = 262_144;
    /** Buckets of a fresh shared table. */
    private static final int INITIAL_SHARED_BUCKETS = 131_072;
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
    private static final FastThreadLocalWord<Pointer> TABLE = FastThreadLocalFactory.createWord("TypeProfileRecorder.table");
    /**
     * Not 0 once the thread will get no table: its table could not be allocated or was released
     * when the thread exited. The thread then drops its events ({@link #dropWithoutTable}). Only
     * the slow path and the release of the table access it, never instrumented code, so the slow
     * path need not declare that it writes it.
     */
    private static final FastThreadLocalInt NO_TABLE = FastThreadLocalFactory.createInt("TypeProfileRecorder.noTable");

    /**
     * Location of the table contents. The tables are native memory that is never aliased with any
     * Java-visible memory, so the fast path accesses them under this name and a snippet that contains
     * the fast path declares it private. The slow path runs as {@link #RECORD_SLOW_PATH}, which kills
     * only this location and {@link #tablePointerLocation()} (it may replace the table).
     */
    public static final LocationIdentity TABLE_LOCATION = NamedLocationIdentity.mutable("PGOTypeProfileTables");

    /** The foreign call of {@link #recordSlowPath}, the rare path of the inlined record. */
    public static final SubstrateForeignCallDescriptor RECORD_SLOW_PATH = findForeignCall(TypeProfileRecorder.class, "recordSlowPath", NO_SIDE_EFFECT, TABLE_LOCATION,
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
    private static final ConcurrentMap<Integer, TypeProfileKey> KEYS = new ConcurrentHashMap<>();
    private static final AtomicInteger NEXT_SITE = new AtomicInteger();
    /**
     * Counts of {@link #recordType} in hosted unit tests ({@code TypeProfileRecorderTest}), which run
     * without the native tables; null in an image.
     */
    private static final ConcurrentMap<Long, Long> HOSTED_COUNTS = SubstrateUtil.HOSTED ? new ConcurrentHashMap<>() : null;

    /**
     * Descriptor of every image type by type id, registered after compilation. Lets sites whose
     * receiver type state was unknown to the static analysis (saturated or absent static type
     * profile) still be decoded: the recorder keys by the dynamic hub id, this table names it.
     */
    private static final ConcurrentMap<Integer, String> TYPE_DESCRIPTORS_BY_ID = new ConcurrentHashMap<>();

    /**
     * Sites are created after analysis, during compilation. This placeholder, created when the class
     * is initialized at build time, lets the analysis see a numbered {@link TypeProfileKey} in
     * {@link #KEYS} with all its fields set; the decoder and the statistics leave it out.
     */
    private static final TypeProfileKey REACHABILITY_PLACEHOLDER = createReceiverKey(
                    new ProfileFrame[]{new ProfileFrame("Lcom/oracle/svm/core/pgo/TypeProfileRecorder;.__unused__()V", -1)}, new int[]{-1}, new String[]{"Ljava/lang/Object;"});

    /**
     * The shared table as the last snapshot took it over; null before the first snapshot or if no
     * event was counted. Only a snapshot changes it, at a safepoint, so the thread that takes the
     * snapshots reads it in place without the lock.
     */
    private static final CGlobalData<Pointer> SNAPSHOT = CGlobalDataFactory.createWord();
    /** On the host, which has no tables: the keys and counts of {@link #HOSTED_COUNTS} at the last snapshot. */
    private static long[] hostedSnapshotKeys;
    private static long[] hostedSnapshotCounts;
    /** Whether a snapshot was taken; {@link #snapshotTotal} and {@link #snapshotDropped} are then set. */
    private static boolean snapshotTaken;
    private static long snapshotTotal;
    private static long snapshotDropped;
    /** Build-time constant captured in the instrumented image. */
    private static boolean enabled;
    private static boolean monitorProfilesEnabled;

    private TypeProfileRecorder() {
    }

    /** Location of the per-thread table pointer; a snippet that reads it must declare it private. */
    public static LocationIdentity tablePointerLocation() {
        return TABLE.getLocationIdentity();
    }

    /**
     * Turns type counting on for the image being built.
     *
     * @return the thread listener that folds each thread's table into the shared one when the
     *         thread exits or detaches
     */
    public static TypeProfileRecorder create() {
        enabled = true;
        return new TypeProfileRecorder();
    }

    /** Whether the image counts object types, that is, whether {@link #create} ran at build time. */
    public static boolean isEnabled() {
        return enabled;
    }

    /** Turns on the counting of the types that monitor enters lock, for the image being built. */
    public static void enableMonitorProfiles() {
        monitorProfilesEnabled = true;
    }

    /** Whether the image counts the types that monitor enters lock. */
    public static boolean monitorProfilesEnabled() {
        return monitorProfilesEnabled;
    }

    /** Creates a receiver key with its site index right away, as if compiled code already used it. */
    @Platforms(Platform.HOSTED_ONLY.class)
    public static TypeProfileKey createReceiverKey(ProfileFrame[] context, int[] receiverTypeIds, String[] receiverTypeDescriptors) {
        TypeProfileKey key = createUnnumberedReceiverKey(context, receiverTypeIds, receiverTypeDescriptors);
        key.siteIndexForCode();
        return key;
    }

    /**
     * Creates the key of one receiver call. The key is numbered and registered only when one
     * of its counter nodes is lowered ({@link TypeProfileKey#siteIndexForCode()}).
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    public static TypeProfileKey createUnnumberedReceiverKey(ProfileFrame[] context, int[] receiverTypeIds, String[] receiverTypeDescriptors) {
        if (context.length == 0 || receiverTypeIds.length != receiverTypeDescriptors.length) {
            throw new IllegalArgumentException("PGO receiver profiler: a site needs a calling context and one descriptor per receiver type id");
        }
        return new TypeProfileKey(TypeProfileKey.NO_INDEX, context, receiverTypeIds, receiverTypeDescriptors, false);
    }

    /** Gives a receiver key the next site index and adds it to the registry the writer reads. */
    @Platforms(Platform.HOSTED_ONLY.class)
    static int register(TypeProfileKey key) {
        int index = NEXT_SITE.getAndIncrement();
        if (index < 0 || index >= MAX_SITES) {
            throw new IllegalStateException("PGO receiver profiler: the image has more than " + MAX_SITES + " receiver sites, the most its table keys can tell apart");
        }
        KEYS.put(index, key);
        return index;
    }

    /** Receiver keys numbered so far, that is, receiver keys whose counters compiled code uses. */
    @Platforms(Platform.HOSTED_ONLY.class)
    public static int numberedReceiverSiteCount() {
        int count = 0;
        for (TypeProfileKey key : KEYS.values()) {
            if (key != REACHABILITY_PLACEHOLDER && !key.isMonitorKey()) {
                count++;
            }
        }
        return count;
    }

    /**
     * The one key that every monitor enter counts under. Monitor profiles are global by dynamic
     * type, so a key for each monitor enter would only take table capacity and
     * displace receiver keys without adding information to the profile.
     */
    public static TypeProfileKey monitorKey() {
        return MonitorSiteHolder.SITE;
    }

    private static TypeProfileKey createMonitorKey() {
        int index = NEXT_SITE.getAndIncrement();
        if (index < 0 || index >= MAX_SITES) {
            throw new IllegalStateException("PGO monitor profiler: the image has more than " + MAX_SITES + " receiver and monitor sites, the most the table keys can tell apart");
        }
        TypeProfileKey key = new TypeProfileKey(index, new ProfileFrame[0], new int[0], new String[0], true);
        KEYS.put(index, key);
        return key;
    }

    /** Delays allocation so images without monitor instrumentation contain no monitor key. */
    private static final class MonitorSiteHolder {
        private static final TypeProfileKey SITE = createMonitorKey();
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

    /** Registers the descriptor of an image type so that receivers unknown to a site's static profile can be named. */
    public static void registerTypeDescriptor(int typeId, String descriptor) {
        TYPE_DESCRIPTORS_BY_ID.putIfAbsent(typeId, descriptor);
    }

    /**
     * Snippet body: records the dynamic type of {@code object}, the receiver of an indirect call or
     * the object of a monitor enter. No hosted branch, nothing that can throw, and memory accesses
     * only to {@link #tablePointerLocation()} and {@link #TABLE_LOCATION}, so that the node lowering
     * to it need not be a memory kill.
     */
    public static void record(int siteIndex, Object object) {
        if (object != null) {
            recordTypeRuntime(siteIndex, KnownIntrinsics.readHub(object).getTypeID());
        }
    }

    /**
     * Snippet body for a probe whose object escape analysis replaced: the type is a compile-time
     * constant. Same rules as {@link #record}.
     */
    public static void recordKnownType(int siteIndex, int typeId) {
        recordTypeRuntime(siteIndex, typeId);
    }

    /** Records one event of type {@code typeId} at site {@code siteIndex}, in {@link #HOSTED_COUNTS} when hosted. */
    static void recordType(int siteIndex, int typeId) {
        if (SubstrateUtil.HOSTED) {
            HOSTED_COUNTS.merge(((long) (siteIndex + 1) << 32) | Integer.toUnsignedLong(typeId), 1L, Long::sum);
            return;
        }
        recordTypeRuntime(siteIndex, typeId);
    }

    private static void recordTypeRuntime(int siteIndex, int typeId) {
        long key = ((long) (siteIndex + 1) << 32) | (typeId & 0xffffffffL);
        Pointer table = TABLE.get();
        if (table.isNull() || !addBounded(table, key)) {
            callSlowPath(RECORD_SLOW_PATH, key);
        }
    }

    @NodeIntrinsic(value = ForeignCallNode.class)
    private static native void callSlowPath(@ConstantNodeParameter ForeignCallDescriptor descriptor, long key);

    /**
     * Rare path, compiled separately so that the snippet contains no allocation or atomics:
     * allocates the thread's table at its first event, grows the private table when it is half
     * full, or flushes it into the shared table when it is half full at its cap, then inserts with
     * an unbounded probe. A thread without a table drops the event ({@link #dropWithoutTable}).
     */
    @SubstrateForeignCallTarget(stubCallingConvention = false, fullyUninterruptible = true)
    @Uninterruptible(reason = "May replace the thread's table and writes native counter memory; needs no deoptimization state.")
    private static void recordSlowPath(long key) {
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
     * uninterruptible slow path, so a safepoint merge sees either the old table or the complete new
     * one. Returns the table to use (the old one when it was flushed or nothing was done).
     */
    @Uninterruptible(reason = "Swaps the thread's table; must not be interrupted by a merge.")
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

    /** Bucket index of {@code key} before masking; the same hash as {@code CallCountProfileRecorder.mix}. */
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
     * the shared table over as the snapshot, which the decoders and {@link #statistics} read in
     * place. It copies nothing, so it needs no memory for a copy.
     */
    private static void takeSnapshot() {
        if (SubstrateUtil.HOSTED) {
            List<Map.Entry<Long, Long>> entries = new ArrayList<>(HOSTED_COUNTS.entrySet());
            hostedSnapshotKeys = new long[entries.size()];
            hostedSnapshotCounts = new long[entries.size()];
            long total = 0;
            for (int index = 0; index < entries.size(); index++) {
                hostedSnapshotKeys[index] = entries.get(index).getKey();
                hostedSnapshotCounts[index] = entries.get(index).getValue();
                total += entries.get(index).getValue();
            }
            snapshotTotal = total;
            snapshotDropped = 0;
            snapshotTaken = true;
            return;
        }
        ProfileSnapshotOperation.take(null, false, true);
    }

    /**
     * Takes the shared table over as the snapshot; events recorded later go into a new shared table.
     * The previous snapshot's table, if any, becomes the shared table again first and takes in what
     * was recorded since, so every snapshot holds all events recorded so far. Runs at a safepoint,
     * after the live threads' tables were folded into the shared table.
     */
    @Uninterruptible(reason = "Replaces the shared table, which threads add to in uninterruptible code; runs at a safepoint, so none does meanwhile.")
    private static void takeOverSharedTable() {
        collapseSharedTables();
        Pointer previous = SNAPSHOT.get().readWord(0);
        if (previous.isNonNull()) {
            Pointer recorded = SHARED.get().readWord(0);
            SHARED.get().writeWord(0, previous);
            if (recorded.isNonNull()) {
                mergeIntoShared(recorded, false);
                UntrackedNullableNativeMemory.free(recorded);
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

    /** Buckets of the last snapshot, empty ones included; {@link #snapshotKey} is 0 for an empty one. */
    private static int snapshotBuckets() {
        if (SubstrateUtil.HOSTED) {
            return hostedSnapshotKeys.length;
        }
        Pointer table = SNAPSHOT.get().readWord(0);
        return table.isNull() ? 0 : (int) table.readLong(MASK_OFFSET) + 1;
    }

    /** The key in bucket {@code index} of the last snapshot, read in place; 0 if the bucket is empty. */
    private static long snapshotKey(int index) {
        if (SubstrateUtil.HOSTED) {
            return hostedSnapshotKeys[index];
        }
        Pointer table = SNAPSHOT.get().readWord(0);
        return table.readLong(HEADER_BYTES + index * BUCKET_BYTES + BUCKET_KEY);
    }

    /** The count in bucket {@code index} of the last snapshot, read in place. */
    private static long snapshotCount(int index) {
        if (SubstrateUtil.HOSTED) {
            return hostedSnapshotCounts[index];
        }
        Pointer table = SNAPSHOT.get().readWord(0);
        return table.readLong(HEADER_BYTES + index * BUCKET_BYTES + BUCKET_COUNT);
    }

    /**
     * The type part of {@link ProfileSnapshotOperation}: folds the live threads' tables into the
     * shared table and takes the shared table over as the snapshot ({@link #takeOverSharedTable}).
     * Runs at a safepoint, so no other thread folds a table or replaces the shared table meanwhile.
     * Allocating on the Java heap at the safepoint would make running out of memory fatal.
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

    /**
     * Takes the snapshot that {@link #decodeProfiles()} and {@link #statistics()} read, on its own.
     * The dump takes it together with the other recorders' snapshots
     * ({@link ProfileSnapshotOperation#takeForDump}).
     */
    public static void prepareSnapshot() {
        takeSnapshot();
    }

    /** Decodes the receiver and the monitor profiles from the last snapshot; takes one if none exists. */
    public static DecodedTypeProfiles decodeProfiles() {
        if (!snapshotTaken) {
            takeSnapshot();
        }
        return new DecodedTypeProfiles(decodeReceiverProfiles(), decodeMonitorProfiles());
    }

    private static List<DecodedReceiverProfile> decodeReceiverProfiles() {
        Map<ContextKey, Map<String, Long>> aggregate = new HashMap<>();
        for (int bucket = 0; bucket < snapshotBuckets(); bucket++) {
            long key = snapshotKey(bucket);
            if (key == 0) {
                continue;
            }
            int siteIndex = (int) (key >>> 32) - 1;
            int typeId = (int) key;
            TypeProfileKey profileKey = KEYS.get(siteIndex);
            if (profileKey == null || profileKey.isMonitorKey()) {
                continue;
            }
            String descriptor = profileKey.receiverTypeDescriptor(typeId);
            if (descriptor == null) {
                descriptor = TYPE_DESCRIPTORS_BY_ID.get(typeId);
            }
            if (descriptor == null) {
                continue;
            }
            ContextKey context = new ContextKey(List.of(profileKey.context()));
            aggregate.computeIfAbsent(context, _ -> new HashMap<>()).merge(descriptor, snapshotCount(bucket), Long::sum);
        }
        List<DecodedReceiverProfile> result = new ArrayList<>();
        aggregate.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> result.add(
                        new DecodedReceiverProfile(entry.getKey().frames.toArray(ProfileFrame[]::new), new TreeMap<>(entry.getValue()))));
        return result;
    }

    /** The types of the locked objects counted under the monitor key, with their counts. */
    private static Map<String, Long> decodeMonitorProfiles() {
        Map<String, Long> result = new TreeMap<>();
        for (int bucket = 0; bucket < snapshotBuckets(); bucket++) {
            long key = snapshotKey(bucket);
            if (key == 0) {
                continue;
            }
            int siteIndex = (int) (key >>> 32) - 1;
            int typeId = (int) key;
            TypeProfileKey profileKey = KEYS.get(siteIndex);
            if (profileKey == null || !profileKey.isMonitorKey()) {
                continue;
            }
            String descriptor = TYPE_DESCRIPTORS_BY_ID.get(typeId);
            if (descriptor != null) {
                result.merge(descriptor, snapshotCount(bucket), Long::sum);
            }
        }
        return result;
    }

    /**
     * What the type tables saw, for the dump's statistics.
     *
     * @return the statistics of the last snapshot, which is taken now if none exists
     */
    public static Statistics statistics() {
        if (!snapshotTaken) {
            takeSnapshot();
        }
        int receiverSites = 0;
        for (TypeProfileKey profileKey : KEYS.values()) {
            if (profileKey != REACHABILITY_PLACEHOLDER && !profileKey.isMonitorKey()) {
                receiverSites++;
            }
        }
        long receiverEvents = 0;
        long monitorEvents = 0;
        long unknownReceivers = 0;
        long unknownMonitors = 0;
        for (int bucket = 0; bucket < snapshotBuckets(); bucket++) {
            long key = snapshotKey(bucket);
            if (key == 0) {
                continue;
            }
            int siteIndex = (int) (key >>> 32) - 1;
            int typeId = (int) key;
            TypeProfileKey profileKey = KEYS.get(siteIndex);
            if (profileKey == null) {
                continue;
            }
            long count = snapshotCount(bucket);
            if (profileKey.isMonitorKey()) {
                monitorEvents += count;
                if (!TYPE_DESCRIPTORS_BY_ID.containsKey(typeId)) {
                    unknownMonitors += count;
                }
            } else {
                receiverEvents += count;
                if (profileKey.receiverTypeDescriptor(typeId) == null && !TYPE_DESCRIPTORS_BY_ID.containsKey(typeId)) {
                    unknownReceivers += count;
                }
            }
        }
        return new Statistics(receiverSites, receiverEvents, monitorEvents, snapshotTotal, snapshotDropped, unknownReceivers, unknownMonitors);
    }

    /**
     * The decoded type profiles of the process, as {@link #decodeProfiles()} returns them.
     *
     * @param receiverProfiles the receiver type counts of every calling context of an indirect call
     * @param monitorProfiles how often a monitor enter locked an object of each type, by type
     *            descriptor
     */
    public record DecodedTypeProfiles(List<DecodedReceiverProfile> receiverProfiles, Map<String, Long> monitorProfiles) {
        public DecodedTypeProfiles {
            receiverProfiles = List.copyOf(receiverProfiles);
            monitorProfiles = Map.copyOf(monitorProfiles);
        }
    }

    /** Receiver type counts of one calling context; {@code context} is innermost frame first. */
    public record DecodedReceiverProfile(ProfileFrame[] context, Map<String, Long> countsByTypeDescriptor) {
        public DecodedReceiverProfile {
            context = context.clone();
            countsByTypeDescriptor = Map.copyOf(countsByTypeDescriptor);
        }
    }

    /**
     * What the recorder saw: the numbered receiver sites, the receiver and monitor events, all
     * events, the events that were lost (no table had room for them, or no memory was left to copy
     * them for the dump), and the events whose type has no name in the image.
     */
    public record Statistics(int receiverSites, long receiverEvents, long monitorEvents, long events, long dropped, long unknownReceivers, long unknownMonitors) {
    }

    /** A calling context as a map key, ordered by {@link ProfileFrame#CONTEXT_LIST_ORDER}. */
    private record ContextKey(List<ProfileFrame> frames) implements Comparable<ContextKey> {
        @Override
        public int compareTo(ContextKey other) {
            return ProfileFrame.CONTEXT_LIST_ORDER.compare(frames, other.frames);
        }
    }
}
