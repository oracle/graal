/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.interpreter.metadata.profile;

import static com.oracle.svm.guest.staging.core.graal.KnownIntrinsics.piCastNonNull;

import java.util.Arrays;
import java.util.function.Function;

import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.interpreter.metadata.BytecodeStream;
import com.oracle.svm.interpreter.metadata.Bytecodes;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;
import com.oracle.svm.interpreter.metadata.LookupSwitch;
import com.oracle.svm.interpreter.metadata.TableSwitch;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.NeverInline;

import jdk.graal.compiler.debug.Assertions;
import jdk.internal.misc.Unsafe;
import jdk.vm.ci.meta.DeoptimizationReason;
import jdk.vm.ci.meta.JavaTypeProfile;
import jdk.vm.ci.meta.ProfilingInfo;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.TriState;

/**
 * Collects branch outcomes, receiver types and backedge counts for one {@link ResolvedJavaMethod}.
 * Crema interpreter threads update the profile during execution; the compiler reads it through
 * {@link ProfilingInfo} to make optimization decisions.
 * <p>
 * Most bytecodes need no profile. The counters for those that do are packed into a shared
 * {@code long[]} to avoid allocating a counter object for each site. Backedges, conditional branches
 * and receiver types each have a bitmap that maps bytecode indices (BCIs) to their positions in
 * this storage. This lets an interpreter handler find its counters directly from the current BCI,
 * without searching the other sites or reserving a counter slot for every bytecode.
 * </p>
 *
 * <p>For example, consider this method and its bytecodes:</p>
 * <pre>{@code
 * static int choose(int x) {      // 0: iload_0
 *     if (x == 0) {               // 1: ifne 6
 *         return 1;               // 4: iconst_1; 5: ireturn
 *     }
 *     return 2;                   // 6: iconst_2; 7: ireturn
 * }
 * }</pre>
 *
 * <p>
 * The branch bitmap has only bit 1 set, so the branch at BCI 1 has site index 0. Its taken and
 * not-taken counters occupy {@code counters[branchBase]} and {@code counters[branchBase + 1]}.
 * The handler calls {@link #profileBranchAtKnownBCI(int, boolean)} with BCI 1 and the bytecode's
 * branch outcome. In this example, {@code x != 0} takes the branch to BCI 6 and increments the
 * taken counter. No profile update is needed for the loads, constants or returns.
 * </p>
 * <p>
 * For a larger method, a site's index is the number of earlier set bits in its kind's bitmap.
 * Each word covers 64 BCIs. A matching {@code char[]} stores the number of sites in earlier words,
 * so lookup needs only that prefix count and a population count within the current word:
 * </p>
 * <pre>{@code
 * Example: branch sites at BCIs 3, 9, 64 and 67
 *
 *                           word 0             word 1
 * BCI range                  0..63              64..127
 * sites: long[]          bits 3, 9 set        bits 0, 3 set
 *                        (BCIs 3, 9)         (BCIs 64, 67)
 * rankBeforeWord: char[]       0                    2
 *                                                  |
 * Lookup BCI 67: word = 1, bit = 3                 |
 *   siteIndex = prefix + popcount(bits through bit 3) - 1
 *             =   2    +              2              - 1 = 3
 *
 * counters: long[]
 * +----------------+----------------+------------------+---------------+
 * | backedge pairs |  branch pairs  | type-site counts | switch counts |
 * +----------------+----------------+------------------+---------------+
 * 0                branchBase       typeBase
 *
 * Backedge site i -> counters[2*i]          count
 *                    counters[2*i + 1]      next OSR processing count
 * Branch site i   -> counters[branchBase + 2*i]      taken
 *                    counters[branchBase + 2*i + 1] not taken
 * Example above   -> counters[branchBase + 6]        taken at BCI 67
 *                    counters[branchBase + 7]        not taken at BCI 67
 * }</pre>
 *
 * <p>
 * Each kind occupies a contiguous region of the counter array. A branch update selects its pair
 * using {@code branchBase + 2 * siteIndex}, then increments the chosen counter with Unsafe. A
 * backedge pair holds the hotness count and the count at which OSR should next be attempted.
 * Switches use {@code switchProfiles} pairs of {@code [BCI, counter base]} to locate their case and
 * default counts. Invocation counts are stored in the method, not in this profile.
 * </p>
 * <p>
 * Receiver profiles keep the first observed type directly in {@code typeSlots}, so a method that
 * sees only one type at each site needs no additional type storage. Each type site has an
 * unrecorded-type count and, with positive profile width, a first-type count.
 * Its site index selects two bytes in {@code flags} (null seen and unrecorded type seen). With
 * positive width, it also selects the first type in {@code typeSlots}. Widths greater than one
 * reserve a second region of {@code typeSlots} for references to lazily allocated additional types
 * and their counters. Observing a second distinct type allocates room for all remaining types up to
 * the configured width. Once assigned, a type stays in its slot.
 * </p>
 *
 * <pre>{@code
 * Example: two type sites, configured width 4
 *
 * counters[typeBase..]: [unrecorded0, first0, unrecorded1, first1]
 * flags:               [nullSeen0, unrecordedSeen0, nullSeen1, unrecordedSeen1]
 * typeSlots:           [firstType0, firstType1 | additional0, additional1]
 *                                                |
 *                          allocated on the second distinct type at site 0:
 *                          AdditionalTypeProfileData
 *                            types:    [type1, type2, type3]
 *                            counters: [count1, count2, count3]
 * }</pre>
 *
 * <p>
 * Interpreter updates use Unsafe for bitmap words, prefix counts, flat and additional-type counters,
 * type slots and flags. Switch-metadata searches also use Unsafe. The known-site entry points require
 * a BCI identified during construction; arbitrary-BCI queries check bitmap bounds and membership
 * first. The arrays used for this layout are always non-null; absent profile kinds use shared empty
 * arrays. Construction, compiler snapshots and deoptimization counts use ordinary Java array accesses.
 * </p>
 * <p>
 * <b>Thread Safety and Mutability:</b> Backedge counters use atomic updates. Branch, type and
 * switch counters are approximate and may lose concurrent updates. Type slots are safely published
 * using CAS, additional type data is published with volatile accesses, and independent monotonic flags
 * use volatile bytes. Compiler-facing snapshots are best-effort samples, not atomic views of all
 * profiling data.
 * </p>
 */
public final class MethodProfile {
    private static final Unsafe UNSAFE = Unsafe.getUnsafe();

    /** Array layout, shared empty storage and OSR scheduling constants. */
    private static final class Constants {
        /** Shared storage for absent counters or bitmap words. */
        private static final long[] EMPTY_LONG_ARRAY = new long[0];
        /** Shared storage for absent switch metadata or backedge targets. */
        private static final int[] EMPTY_INT_ARRAY = new int[0];
        /** Shared prefix array for an empty bitmap. */
        private static final char[] EMPTY_CHAR_ARRAY = new char[0];
        /** Shared flag array for methods without type profiles. */
        private static final byte[] EMPTY_BYTE_ARRAY = new byte[0];
        /** Shared type-slot array when no receiver slots are needed. */
        private static final Object[] EMPTY_OBJECT_ARRAY = new Object[0];
        /** Shared compiler snapshot for a site without recorded types. */
        private static final JavaTypeProfile.ProfiledType[] EMPTY_PROFILED_TYPES = new JavaTypeProfile.ProfiledType[0];
        /** Every one-word index has zero preceding sites; this immutable prefix is shared. */
        private static final char[] SINGLE_WORD_RANK = {0};
        /** Shift from a BCI to its containing 64-bit bitmap word. */
        private static final int BITMAP_WORD_SHIFT = 6;
        /** Mask selecting a BCI's bit within a bitmap word. */
        private static final int BITMAP_BIT_MASK = Long.SIZE - 1;
        /** Capacity multiplier for temporary arrays used during profile construction. */
        private static final int ARRAY_GROWTH_FACTOR = 2;
        /** Number of switch records reserved on the first switch allocation. */
        private static final int INITIAL_SWITCH_PROFILE_CAPACITY = 2;
        /** Number of target BCIs reserved on the first backedge-target allocation. */
        private static final int INITIAL_BACKEDGE_TARGET_CAPACITY = 4;
        /** Metadata entries per switch: BCI followed by counter base. */
        private static final int SWITCH_PROFILE_STRIDE = 2;
        /** Counter-base position within a switch's metadata pair. */
        private static final int SWITCH_COUNTER_BASE_OFFSET = 1;
        /** Counter entries per backedge: hotness count followed by OSR scheduling state. */
        private static final int BACKEDGE_PROFILE_STRIDE = 2;
        /** OSR scheduling position within a backedge's counter pair. */
        private static final int BACKEDGE_PROCESSING_OFFSET = 1;
        /** Counter entries per conditional branch: taken followed by not taken. */
        private static final int BRANCH_PROFILE_STRIDE = 2;
        /** Taken-counter position within a branch's counter pair. */
        private static final int BRANCH_TAKEN_OFFSET = 0;
        /** Not-taken-counter position within a branch's counter pair. */
        private static final int BRANCH_NOT_TAKEN_OFFSET = 1;
        /** Each type site has one unrecorded-type counter, even when the width is zero. */
        private static final int TYPE_UNRECORDED_COUNTER_COUNT = 1;
        /** First-type counter position after the site's unrecorded-type counter. */
        private static final int TYPE_INLINE_COUNTER_OFFSET = 1;
        /** Counter entries per type site with positive width: unrecorded and first type. */
        private static final int TYPE_PROFILE_STRIDE_WITH_INLINE_TYPE = 2;
        /** Type-slot regions at width one: the first type at each site. */
        private static final int TYPE_INLINE_SLOT_REGIONS = 1;
        /** Type-slot regions at larger widths: first types, then additional-data references. */
        private static final int TYPE_SLOT_REGIONS_WITH_ADDITIONAL_DATA = 2;
        /** Null-observation byte within a site's flag pair. */
        private static final int NULL_SEEN = 0;
        /** Unrecorded-type-observation byte within a site's flag pair. */
        private static final int UNRECORDED_TYPE_SEEN = 1;
        /** Flag bytes per type site: null seen followed by unrecorded type seen. */
        private static final int TYPE_FLAG_COUNT = 2;
        /** Number of backedges between attempts to compile or enter OSR code. */
        private static final int OSR_PROCESSING_INTERVAL = 1024;
        /** Requests the OSR slow path at the next execution of this backedge. */
        private static final long OSR_PROCESSING_FORCED = -1;
        /** The backedge count has not yet crossed the initial OSR threshold. */
        private static final long OSR_PROCESSING_BELOW_INITIAL_THRESHOLD = 0;
    }

    /**
     * Flat storage shared by the method's sites: backedge pairs of
     * {@code [count, next OSR processing count]}, branch pairs, then type records of
     * {@code [unrecorded, bucket0]} (only unrecorded for width zero), then switch case counters.
     * With positive width, each type site has one inline reference slot. With width greater than one,
     * observing a second distinct type allocates storage once for the remaining {@code width - 1}
     * types. Existing type/counter pairs never move. Totals are summed when
     * profiles are read, so a recorded receiver updates only its bucket. Inline types and flag pairs
     * use the type-site index. Empty arrays are shared across methods.
     *
     * Backedge updates are atomic because these counters can be reset in place. A plain
     * read/add/write could restore a pre-reset count after reset. Other counts remain approximate;
     * type-slot publication uses CAS and the two independent monotonic flags use volatile bytes.
     */
    private final long[] counters;
    /**
     * Inline type slots indexed by type site, followed by equally many references to
     * {@link AdditionalTypeProfileData} when the width exceeds one. Width zero has no slots;
     * width one has only inline slots. A null inline slot means no type has been recorded, and a
     * null additional-data reference means that site's extra storage has not been allocated.
     * Installed types and additional-data references are never removed or replaced.
     */
    private final Object[] typeSlots;
    /** Unsafe volatile byte pairs per type site: null seen, then unrecorded type seen. */
    private final byte[] flags;
    /** First branch counter in {@link #counters}, after all backedge records. */
    private final int branchBase;
    /** First type counter in {@link #counters}, after all branch records. */
    private final int typeBase;
    /** Maximum types recorded per site, captured at construction; zero disables type buckets. */
    private final int width;
    /** Bitmap of static OSR target BCIs, read with Unsafe during lookup. */
    private final long[] backedgeProfileSites;
    /** Number of earlier backedge sites for each bitmap word, read with Unsafe during lookup. */
    private final char[] backedgeProfileRanks;
    /** Bitmap of conditional-branch BCIs, read with Unsafe during lookup. */
    private final long[] branchProfileSites;
    /** Number of earlier branch sites for each bitmap word, read with Unsafe during lookup. */
    private final char[] branchProfileRanks;
    /** Bitmap of receiver-type-profile BCIs, read with Unsafe during lookup. */
    private final long[] typeProfileSites;
    /** Number of earlier type sites for each bitmap word, read with Unsafe during lookup. */
    private final char[] typeProfileRanks;
    /**
     * BCI-ordered pairs of [BCI, counter base]. Switch counters, including each default counter,
     * occupy the final contiguous region of counters; the next base or array end bounds each switch.
     * Searches and interpreter updates use Unsafe reads within this immutable layout.
     */
    private final int[] switchProfiles;

    /** Method whose bytecodes define this profile's layout. */
    private final ResolvedJavaMethod method;

    /** Explicit maturity override; invocation-based maturity is decided by the consumer. */
    private boolean isMature;

    /**
     * Counts deoptimizations by reason, allocated on the first recorded deoptimization. Access and
     * allocation are protected by this profile's monitor; null means all counts are zero.
     */
    private int[] deoptimizationCounts;

    /**
     * Counts set bits for profile-rank lookup. Native images substitute this implementation with
     * a CPU-feature-guarded AMD64 POPCNT intrinsic, retaining {@link Long#bitCount(long)} as the
     * fallback on unsupported CPUs and other architectures.
     */
    @AlwaysInline("Keep profile population count in the rank lookup")
    static int countProfileBits(long value) {
        return Long.bitCount(value);
    }

    public MethodProfile(ResolvedJavaMethod method) {
        this(method, InterpreterProfilingOptions.JITProfileTypeProfileWidth.getValue());
    }

    /**
     * Uses the sorted unique backedge targets already collected from this method's bytecodes.
     * The target array is read during construction, but is neither modified nor retained.
     */
    public MethodProfile(ResolvedJavaMethod method, int[] backedgeTargets) {
        this(method, method.getCode(), backedgeTargets, InterpreterProfilingOptions.JITProfileTypeProfileWidth.getValue());
    }

    /** Captures the configured width once for both layout construction and subsequent updates. */
    private MethodProfile(ResolvedJavaMethod method, int typeProfileWidth) {
        this(method, method.getCode(), typeProfileWidth);
    }

    private MethodProfile(ResolvedJavaMethod method, byte[] code, int typeProfileWidth) {
        this(method, code, inspectBytecodes(code).backedgeTargets(), typeProfileWidth);
    }

    private MethodProfile(ResolvedJavaMethod method, byte[] code, int[] backedgeTargets, int typeProfileWidth) {
        this.method = method;
        int codeSize = BytecodeStream.endBCI(code);
        ProfileSiteIndexBuilder backedgeSites = new ProfileSiteIndexBuilder(codeSize);
        ProfileSiteIndexBuilder branchSites = new ProfileSiteIndexBuilder(codeSize);
        ProfileSiteIndexBuilder typeSites = new ProfileSiteIndexBuilder(codeSize);
        int[] switches = Constants.EMPTY_INT_ARRAY;
        int switchMetadataSize = 0;
        int switchCounterCount = 0;

        for (int targetBCI : backedgeTargets) {
            backedgeSites.add(targetBCI);
        }
        int bci = 0;
        while (bci < codeSize) {
            int opcode = BytecodeStream.currentBC(code, bci);
            if (Bytecodes.isProfiledIfBranch(opcode)) {
                branchSites.add(bci);
            }
            if (opcode == Bytecodes.TABLESWITCH || opcode == Bytecodes.LOOKUPSWITCH) {
                if (switchMetadataSize == switches.length) {
                    switches = Arrays.copyOf(switches, Math.max(Constants.INITIAL_SWITCH_PROFILE_CAPACITY * Constants.SWITCH_PROFILE_STRIDE, Constants.ARRAY_GROWTH_FACTOR * switchMetadataSize));
                }
                int count = Math.addExact(switchNumberOfCases(code, bci, opcode), 1);
                switches[switchMetadataSize++] = bci;
                switches[switchMetadataSize++] = switchCounterCount;
                switchCounterCount = Math.addExact(switchCounterCount, count);
            }
            if (Bytecodes.isTypeProfiled(opcode)) {
                typeSites.add(bci);
            }
            bci = BytecodeStream.nextBCI(code, bci);
        }

        this.backedgeProfileSites = backedgeSites.build();
        this.backedgeProfileRanks = ProfileSiteIndex.ranksFor(backedgeProfileSites);
        this.branchProfileSites = branchSites.build();
        this.branchProfileRanks = ProfileSiteIndex.ranksFor(branchProfileSites);
        this.typeProfileSites = typeSites.build();
        this.typeProfileRanks = ProfileSiteIndex.ranksFor(typeProfileSites);
        this.width = typeSites.size == 0 ? 0 : typeProfileWidth;
        this.branchBase = Constants.BACKEDGE_PROFILE_STRIDE * backedgeSites.size;
        this.typeBase = branchBase + Constants.BRANCH_PROFILE_STRIDE * branchSites.size;
        if (width < 0) {
            throw new IllegalArgumentException("Negative type profile width: " + width);
        }
        int inlineSlots = width == 0 ? 0 : typeSites.size;
        int counterCount = Math.addExact(typeBase, Math.addExact(typeSites.size, inlineSlots));
        for (int i = 0; i < switchMetadataSize; i += Constants.SWITCH_PROFILE_STRIDE) {
            switches[i + Constants.SWITCH_COUNTER_BASE_OFFSET] = Math.addExact(counterCount, switches[i + Constants.SWITCH_COUNTER_BASE_OFFSET]);
        }
        this.switchProfiles = switchMetadataSize == switches.length ? switches : Arrays.copyOf(switches, switchMetadataSize);
        counterCount = Math.addExact(counterCount, switchCounterCount);
        this.counters = counterCount == 0 ? Constants.EMPTY_LONG_ARRAY : new long[counterCount];
        this.typeSlots = inlineSlots == 0 ? Constants.EMPTY_OBJECT_ARRAY
                        : new Object[Math.multiplyExact(inlineSlots, width > 1 ? Constants.TYPE_SLOT_REGIONS_WITH_ADDITIONAL_DATA : Constants.TYPE_INLINE_SLOT_REGIONS)];
        this.flags = typeSites.size == 0 ? Constants.EMPTY_BYTE_ARRAY : new byte[Constants.TYPE_FLAG_COUNT * typeSites.size];
    }

    /**
     * Slots and counters for types beyond a site's inline type. Allocated once when a second
     * distinct type is observed, with capacity for the configured width minus one; it never grows.
     * Existing counters are not copied. Type slots are claimed in order with CAS and never replaced;
     * their counters remain approximate as in the inline slot.
     */
    private static final class AdditionalTypeProfileData {
        /** Recorded types beyond the inline type; null entries have not yet been assigned. */
        private final ResolvedJavaType[] types;
        /** Approximate counts corresponding to the entries in {@link #types}. */
        private final long[] counters;

        AdditionalTypeProfileData(int size) {
            types = new ResolvedJavaType[size];
            counters = new long[size];
        }

        ResolvedJavaType typeAt(int index) {
            ResolvedJavaType[] slots = piCastNonNull(types);
            assert index >= 0 && index < slots.length : Assertions.errorMessage(index, slots.length);
            return (ResolvedJavaType) UNSAFE.getReferenceVolatile(slots, Unsafe.ARRAY_OBJECT_BASE_OFFSET + (long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
        }
    }

    /** Returns this site's additional type-profile storage, or null if none has been allocated. */
    private AdditionalTypeProfileData additionalTypeDataAt(int siteIndex) {
        if (width <= 1) {
            return null;
        }
        Object[] slots = piCastNonNull(typeSlots);
        return (AdditionalTypeProfileData) UNSAFE.getReferenceVolatile(slots, additionalTypeDataOffset(siteIndex));
    }

    private long additionalTypeDataOffset(int siteIndex) {
        int index = piCastNonNull(typeSlots).length / Constants.TYPE_SLOT_REGIONS_WITH_ADDITIONAL_DATA + siteIndex;
        return Unsafe.ARRAY_OBJECT_BASE_OFFSET + (long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE;
    }

    /**
     * Returns this site's additional type-profile storage, allocating it if needed and safely
     * publishing it to concurrent readers.
     */
    private synchronized AdditionalTypeProfileData getOrCreateAdditionalTypeData(int siteIndex) {
        AdditionalTypeProfileData additionalData = additionalTypeDataAt(siteIndex);
        if (additionalData == null) {
            additionalData = new AdditionalTypeProfileData(width - 1);
            UNSAFE.putReferenceVolatile(typeSlots, additionalTypeDataOffset(siteIndex), additionalData);
        }
        return additionalData;
    }

    /**
     * Maps a bytecode index to a zero-based profiling-site index within one profile kind.
     * Sites are indexed in increasing BCI order.
     */
    private static final class ProfileSiteIndex {
        /** Returns the site index, or -1 if this BCI has no profile of this kind. */
        static int siteIndexAt(long[] sites, char[] rankBeforeWord, int bci) {
            int wordIndex = bci >>> Constants.BITMAP_WORD_SHIFT;
            if (bci < 0 || wordIndex >= sites.length) {
                return -1;
            }
            int bitIndex = bci & Constants.BITMAP_BIT_MASK;
            // Both arrays have the same length; unused bits in the final word remain clear.
            long word = UNSAFE.getLong(piCastNonNull(sites), Unsafe.ARRAY_LONG_BASE_OFFSET + (long) wordIndex * Unsafe.ARRAY_LONG_INDEX_SCALE);
            long siteBit = 1L << bitIndex;
            if ((word & siteBit) == 0) {
                return -1;
            }
            return rankAt(rankBeforeWord, wordIndex, word, bci);
        }

        /** Interpreter handlers may skip validation when their opcode guarantees a site of this kind. */
        @AlwaysInline("Remove checked-lookup machinery from known profiling sites")
        static int knownSiteIndexAt(long[] sites, char[] rankBeforeWord, int bci) {
            int wordIndex = bci >>> Constants.BITMAP_WORD_SHIFT;
            assert bci >= 0 && wordIndex < sites.length : Assertions.errorMessage(bci, wordIndex, sites.length);
            long word = UNSAFE.getLong(piCastNonNull(sites), Unsafe.ARRAY_LONG_BASE_OFFSET + (long) wordIndex * Unsafe.ARRAY_LONG_INDEX_SCALE);
            return rankAt(rankBeforeWord, wordIndex, word, bci);
        }

        @AlwaysInline("Keep rank arithmetic in the profile lookup")
        private static int rankAt(char[] rankBeforeWord, int wordIndex, long word, int bci) {
            assert wordIndex >= 0 && wordIndex < rankBeforeWord.length : Assertions.errorMessage(bci, wordIndex, rankBeforeWord.length);
            assert (word & (1L << bci)) != 0 : Assertions.errorMessage(bci, word);
            int rank = UNSAFE.getChar(piCastNonNull(rankBeforeWord), Unsafe.ARRAY_CHAR_BASE_OFFSET + (long) wordIndex * Unsafe.ARRAY_CHAR_INDEX_SCALE);
            // Both callers guarantee a set site bit. Count through it, then exclude that site.
            // Java masks the shift distance, so ~bci means 63 - (bci & 63), including word boundaries.
            return rank + countProfileBits(word << ~bci) - 1;
        }

        /** Builds prefix counts for a method's final bitmap. */
        static char[] ranksFor(long[] sites) {
            if (sites.length == 0) {
                return Constants.EMPTY_CHAR_ARRAY;
            }
            if (sites.length == 1) {
                return Constants.SINGLE_WORD_RANK;
            }
            char[] rankBeforeWord = new char[sites.length];
            int rank = 0;
            for (int i = 0; i < sites.length; i++) {
                if (rank > Character.MAX_VALUE) {
                    throw new IllegalArgumentException("Too many profile sites: " + rank);
                }
                rankBeforeWord[i] = (char) rank;
                rank += Long.bitCount(sites[i]);
            }
            return rankBeforeWord;
        }
    }

    /** Collects profiling-site BCIs into a compact bitmap. */
    private static final class ProfileSiteIndexBuilder {
        private final int bciLimit;
        private long[] sites = Constants.EMPTY_LONG_ARRAY;
        private int size;
        private int usedWordCount;

        private ProfileSiteIndexBuilder(int bciLimit) {
            this.bciLimit = bciLimit;
        }

        /** Adds a distinct profiling-site BCI, growing the bitmap to include it if necessary. */
        void add(int bci) {
            if (bci < 0 || bci >= bciLimit) {
                throw new IllegalArgumentException("Profile BCI is outside the method bytecodes: " + bci);
            }
            int wordIndex = bci >>> Constants.BITMAP_WORD_SHIFT;
            if (wordIndex >= sites.length) {
                sites = Arrays.copyOf(sites, Math.min((bciLimit + Long.SIZE - 1) / Long.SIZE, Math.max(wordIndex + 1, sites.length * Constants.ARRAY_GROWTH_FACTOR)));
            }
            long siteBit = 1L << (bci & Constants.BITMAP_BIT_MASK);
            if ((sites[wordIndex] & siteBit) != 0) {
                throw new IllegalArgumentException("Duplicate profile BCI: " + bci);
            }
            sites[wordIndex] |= siteBit;
            size++;
            usedWordCount = Math.max(usedWordCount, wordIndex + 1);
        }

        /** Finishes this builder, transferring its bitmap when no trimming is needed. */
        long[] build() {
            if (size == 0) {
                return Constants.EMPTY_LONG_ARRAY;
            }
            return sites.length == usedWordCount ? sites : Arrays.copyOf(sites, usedWordCount);
        }
    }

    /**
     * Bytecode profiling classification, sorted unique OSR target BCIs and an optional invoke count.
     * The target array may be shared and must not be modified. The invoke count is zero when counting
     * was not requested.
     */
    public record BytecodeProfileInfo(boolean hasBytecodeProfiles, int[] backedgeTargets, int invokeCount) {
        /** Shared result for methods without profiled bytecodes or counted invokes. */
        private static final BytecodeProfileInfo NO_PROFILES = new BytecodeProfileInfo(false, Constants.EMPTY_INT_ARRAY, 0);
        /** Shared result for methods with profiles but without backedges or counted invokes. */
        private static final BytecodeProfileInfo PROFILES_WITHOUT_BACKEDGES = new BytecodeProfileInfo(true, Constants.EMPTY_INT_ARRAY, 0);
    }

    /** Classifies profiling sites and collects OSR targets in one bytecode pass. */
    public static BytecodeProfileInfo inspectBytecodes(byte[] code) {
        return inspectBytecodes(code, false);
    }

    /** Also counts invoke instructions when requested for deoptimization layout construction. */
    public static BytecodeProfileInfo inspectBytecodes(byte[] code, boolean countInvokes) {
        if (code == null || code.length == 0) {
            return BytecodeProfileInfo.NO_PROFILES;
        }
        BackedgeTargetBuilder targets = new BackedgeTargetBuilder();
        boolean hasBytecodeProfiles = false;
        int invokeCount = 0;
        for (int bci = 0; bci < BytecodeStream.endBCI(code); bci = BytecodeStream.nextBCI(code, bci)) {
            int opcode = BytecodeStream.opcode(code, bci);
            if (countInvokes && Bytecodes.isInvoke(opcode)) {
                invokeCount++;
            }
            switch (opcode) {
                case Bytecodes.TABLESWITCH:
                case Bytecodes.LOOKUPSWITCH:
                    hasBytecodeProfiles = true;
                    addSwitchBackedgeTargets(targets, code, bci, opcode);
                    break;
                default:
                    if (!hasBytecodeProfiles) {
                        hasBytecodeProfiles = Bytecodes.isProfiledIfBranch(opcode) || Bytecodes.isTypeProfiled(opcode);
                    }
                    if (isOSRBackedgeBranch(opcode)) {
                        targets.add(bci, BytecodeStream.readBranchDest(code, bci));
                    }
                    break;
            }
        }
        int[] backedgeTargets = targets.sortedUnique();
        if (backedgeTargets.length == 0 && invokeCount == 0) {
            return hasBytecodeProfiles ? BytecodeProfileInfo.PROFILES_WITHOUT_BACKEDGES : BytecodeProfileInfo.NO_PROFILES;
        }
        return new BytecodeProfileInfo(hasBytecodeProfiles || backedgeTargets.length != 0, backedgeTargets, invokeCount);
    }

    private static boolean isOSRBackedgeBranch(int opcode) {
        return Bytecodes.isBranch(opcode) && opcode != Bytecodes.JSR && opcode != Bytecodes.JSR_W;
    }

    /**
     * Adds the default target and all explicit case targets for a switch bytecode when they branch
     * backward.
     */
    private static void addSwitchBackedgeTargets(BackedgeTargetBuilder targets, byte[] code, int bci, int opcode) {
        targets.add(bci, switchDefaultTarget(code, bci, opcode));
        for (int i = 0; i < switchNumberOfCases(code, bci, opcode); i++) {
            targets.add(bci, switchTargetAt(code, bci, opcode, i));
        }
    }

    /**
     * Returns the default branch target for either switch bytecode shape.
     */
    private static int switchDefaultTarget(byte[] code, int bci, int opcode) {
        return switch (opcode) {
            case Bytecodes.TABLESWITCH -> TableSwitch.defaultTarget(code, bci);
            case Bytecodes.LOOKUPSWITCH -> LookupSwitch.defaultTarget(code, bci);
            default -> throw new IllegalArgumentException("Expected switch bytecode: " + opcode);
        };
    }

    /**
     * Returns the number of explicit case targets for either switch bytecode shape.
     */
    private static int switchNumberOfCases(byte[] code, int bci, int opcode) {
        return switch (opcode) {
            case Bytecodes.TABLESWITCH -> TableSwitch.numberOfCases(code, bci);
            case Bytecodes.LOOKUPSWITCH -> LookupSwitch.numberOfCases(code, bci);
            default -> throw new IllegalArgumentException("Expected switch bytecode: " + opcode);
        };
    }

    /**
     * Returns one explicit case target for either switch bytecode shape.
     */
    private static int switchTargetAt(byte[] code, int bci, int opcode, int index) {
        return switch (opcode) {
            case Bytecodes.TABLESWITCH -> TableSwitch.targetAt(code, bci, index);
            case Bytecodes.LOOKUPSWITCH -> LookupSwitch.targetAt(code, bci, index);
            default -> throw new IllegalArgumentException("Expected switch bytecode: " + opcode);
        };
    }

    /** Collects OSR target BCIs without boxing, then sorts and removes duplicate targets. */
    private static final class BackedgeTargetBuilder {
        /*
         * Allocate only when a backward branch is found. Four initial slots cover methods with few
         * OSR-capable targets; larger collections grow geometrically.
         */
        private int[] targets = Constants.EMPTY_INT_ARRAY;
        private int size;

        void add(int bci, int targetBCI) {
            if (targetBCI <= bci && targetBCI >= 0) {
                if (size == targets.length) {
                    targets = Arrays.copyOf(targets, Math.max(Constants.INITIAL_BACKEDGE_TARGET_CAPACITY, targets.length * Constants.ARRAY_GROWTH_FACTOR));
                }
                targets[size] = targetBCI;
                size++;
            }
        }

        int[] sortedUnique() {
            if (size == 0) {
                return Constants.EMPTY_INT_ARRAY;
            }
            Arrays.sort(targets, 0, size);
            int uniqueSize = 1;
            for (int i = 1; i < size; i++) {
                if (targets[i] != targets[uniqueSize - 1]) {
                    targets[uniqueSize++] = targets[i];
                }
            }
            // This builder is no longer used, so an exact-sized buffer can be returned directly.
            return uniqueSize == targets.length ? targets : Arrays.copyOf(targets, uniqueSize);
        }
    }

    /**
     * Similar semantics as {@link ProfilingInfo#isMature()} except this method does not perform an
     * ergonomic decision. A profile is only mature if it was explicitly set with
     * {@link #setMature(boolean)}. Normally this is done by test code for example. Users of this
     * {@link MethodProfile} can combine this with real ergonomics.
     * 
     * @return true if an explicit maturity override has been set on this profiling data; false
     *         otherwise
     */
    public boolean isMature() {
        return isMature;
    }

    public void setMature(boolean mature) {
        isMature = mature;
    }

    /**
     * Increments the hotness counter for the OSR backedge that reaches {@code targetBCI} and returns
     * whether Ristretto should attempt OSR.
     *
     * The OSR slow path is requested on the first backedge beyond {@code osrThreshold}. After the
     * initial threshold crossing, the interpreter checks for installed OSR code at periodic
     * backedge-count intervals. Subsequent runtime changes to the threshold do not affect these
     * periodic checks. The slow path rechecks the current threshold before submitting compilation,
     * but checks for installed OSR code independently of that threshold.
     * {@link #resetOSRBackedgeProcessing(int)} requests the slow path on the next backedge, for example
     * after compilation completes.
     *
     * @return true if the caller should enter the OSR slow path; false if {@code targetBCI} is not a
     *         statically identified OSR target or an OSR attempt is not yet due
     */
    public boolean profileOSRBackedgeAndShouldProcess(int targetBCI, int osrThreshold) {
        int profileIndex = ProfileSiteIndex.siteIndexAt(piCastNonNull(backedgeProfileSites), piCastNonNull(backedgeProfileRanks), targetBCI);
        if (profileIndex < 0) {
            return false;
        }
        return profileOSRBackedgeAtIndex(profileIndex, osrThreshold);
    }

    /** Static non-subroutine backward branches guarantee a profile allocated at their target. */
    @AlwaysInline("Skip checked lookup for statically identified interpreter backedges")
    public boolean profileOSRBackedgeAtKnownBCI(int targetBCI, int osrThreshold) {
        return profileOSRBackedgeAtIndex(ProfileSiteIndex.knownSiteIndexAt(piCastNonNull(backedgeProfileSites), piCastNonNull(backedgeProfileRanks), targetBCI), osrThreshold);
    }

    @AlwaysInline("Keep the same atomic count and scheduling logic on both backedge paths")
    private boolean profileOSRBackedgeAtIndex(int profileIndex, int osrThreshold) {
        assert profileIndex >= 0 && profileIndex < branchBase / Constants.BACKEDGE_PROFILE_STRIDE : Assertions.errorMessage(profileIndex, branchBase);
        long[] values = piCastNonNull(counters);
        // Widen before scaling the pair index, and keep the final array across the atomic update.
        long offset = backedgeCounterOffset(profileIndex);
        long backedgeCount = UNSAFE.getAndAddLong(values, offset, 1L) + 1;
        long processingOffset = osrProcessingOffset(offset);
        long nextProcessingBackedgeCount = UNSAFE.getLong(values, processingOffset);
        if (nextProcessingBackedgeCount == Constants.OSR_PROCESSING_BELOW_INITIAL_THRESHOLD) {
            if (backedgeCount <= osrThreshold) {
                return false;
            }
        } else if (nextProcessingBackedgeCount != Constants.OSR_PROCESSING_FORCED && backedgeCount < nextProcessingBackedgeCount) {
            return false;
        }
        UNSAFE.putLong(values, processingOffset, backedgeCount + Constants.OSR_PROCESSING_INTERVAL);
        return true;
    }

    /** Byte offset of a backedge count, immediately followed by its scheduling state. */
    @AlwaysInline("Fold widened backedge-pair offsets into counter accesses")
    private static long backedgeCounterOffset(int profileIndex) {
        return Unsafe.ARRAY_LONG_BASE_OFFSET + profileIndex * ((long) Constants.BACKEDGE_PROFILE_STRIDE * Unsafe.ARRAY_LONG_INDEX_SCALE);
    }

    /** Byte offset of the scheduling slot immediately after a backedge counter. */
    @AlwaysInline("Fold the scheduling offset into backedge accesses")
    private static long osrProcessingOffset(long countOffset) {
        return countOffset + (long) Constants.BACKEDGE_PROCESSING_OFFSET * Unsafe.ARRAY_LONG_INDEX_SCALE;
    }

    /**
     * Reads the scheduling slot following the backedge count. Zero means the initial threshold has
     * not been crossed, {@link Constants#OSR_PROCESSING_FORCED} requests the next backedge, and a positive
     * value is the next count at which processing is due. Scheduling updates remain approximate: a
     * concurrent write can overwrite a forced request, but periodic checks still poll for installed
     * code. Compilation ownership is synchronized separately by Ristretto.
     */
    @AlwaysInline("Read OSR scheduling state at a validated backedge-site index")
    private long nextOSRProcessingBackedgeCount(int profileIndex) {
        assert profileIndex >= 0 && profileIndex < branchBase / Constants.BACKEDGE_PROFILE_STRIDE : Assertions.errorMessage(profileIndex, branchBase);
        return UNSAFE.getLong(piCastNonNull(counters), osrProcessingOffset(backedgeCounterOffset(profileIndex)));
    }

    @AlwaysInline("Write OSR scheduling state at a validated backedge-site index")
    private void setNextOSRProcessingBackedgeCount(int profileIndex, long value) {
        assert profileIndex >= 0 && profileIndex < branchBase / Constants.BACKEDGE_PROFILE_STRIDE : Assertions.errorMessage(profileIndex, branchBase);
        UNSAFE.putLong(piCastNonNull(counters), osrProcessingOffset(backedgeCounterOffset(profileIndex)), value);
    }

    /** Returns the current hotness count without incrementing it or changing OSR scheduling. */
    public long getOSRBackedgeCount(int targetBCI) {
        return UNSAFE.getLongVolatile(piCastNonNull(counters), backedgeCounterOffset(getOSRBackedgeProfileIndex(targetBCI)));
    }

    /**
     * Requests the Ristretto OSR slow path on the next backedge for {@code targetBCI}.
     *
     * Ristretto calls this after compilation completes so the interpreter can promptly observe
     * installed code or retry a failed compilation. Concurrent scheduling updates can delay this
     * observation until a later periodic attempt.
     */
    public void resetOSRBackedgeProcessing(int targetBCI) {
        setNextOSRProcessingBackedgeCount(getOSRBackedgeProfileIndex(targetBCI), Constants.OSR_PROCESSING_FORCED);
    }

    /**
     * Resets the counter and OSR processing cadence for the backedge that reaches {@code targetBCI}.
     */
    public synchronized void resetOSRBackedgeProfile(int targetBCI) {
        resetOSRBackedgeAtIndex(getOSRBackedgeProfileIndex(targetBCI));
    }

    /**
     * Resets all OSR backedge counters and processing cadence state for this method.
     */
    public synchronized void resetOSRBackedgeProfiles() {
        for (int i = 0; i < branchBase / Constants.BACKEDGE_PROFILE_STRIDE; i++) {
            resetOSRBackedgeAtIndex(i);
        }
    }

    private void resetOSRBackedgeAtIndex(int profileIndex) {
        UNSAFE.putLongVolatile(piCastNonNull(counters), backedgeCounterOffset(profileIndex), 0L);
        setNextOSRProcessingBackedgeCount(profileIndex, Constants.OSR_PROCESSING_BELOW_INITIAL_THRESHOLD);
    }

    /**
     * Returns the site index for an OSR backedge target.
     */
    private int getOSRBackedgeProfileIndex(int targetBCI) {
        int profileIndex = ProfileSiteIndex.siteIndexAt(piCastNonNull(backedgeProfileSites), piCastNonNull(backedgeProfileRanks), targetBCI);
        if (profileIndex >= 0) {
            return profileIndex;
        }
        throw new IllegalArgumentException("No OSR backedge profile for " + method + "@" + targetBCI);
    }

    /** The profiling branch handler guarantees that {@code bci} has a branch record. */
    @AlwaysInline("Keep the branch counter update in the profiling handler")
    public void profileBranchAtKnownBCI(int bci, boolean taken) {
        int siteIndex = ProfileSiteIndex.knownSiteIndexAt(piCastNonNull(branchProfileSites), piCastNonNull(branchProfileRanks), bci);
        incrementApproximateCounter(branchBase + Constants.BRANCH_PROFILE_STRIDE * siteIndex + (taken ? Constants.BRANCH_TAKEN_OFFSET : Constants.BRANCH_NOT_TAKEN_OFFSET));
    }

    /** Type conversion belongs to the snapshot consumer, not to the retained profiling data. */
    public JavaTypeProfile getTypeProfile(int bci, Function<InterpreterResolvedJavaType, ResolvedJavaType> ristrettoTypeSupplier) {
        int siteIndex = ProfileSiteIndex.siteIndexAt(piCastNonNull(typeProfileSites), piCastNonNull(typeProfileRanks), bci);
        return siteIndex < 0 ? null : toTypeProfile(siteIndex, ristrettoTypeSupplier);
    }

    public TriState getNullSeen(int bci) {
        int siteIndex = ProfileSiteIndex.siteIndexAt(piCastNonNull(typeProfileSites), piCastNonNull(typeProfileRanks), bci);
        return siteIndex < 0 ? TriState.UNKNOWN : getNullSeenAtIndex(siteIndex);
    }

    public double getBranchTakenProbability(int bci) {
        int siteIndex = ProfileSiteIndex.siteIndexAt(piCastNonNull(branchProfileSites), piCastNonNull(branchProfileRanks), bci);
        if (siteIndex < 0) {
            return -1D;
        }
        int index = branchBase + Constants.BRANCH_PROFILE_STRIDE * siteIndex;
        long takenCount = counters[index + Constants.BRANCH_TAKEN_OFFSET];
        long notTakenCount = counters[index + Constants.BRANCH_NOT_TAKEN_OFFSET];
        long total = takenCount + notTakenCount;
        return total == 0 ? -1D : (double) takenCount / total;
    }

    /** The switch handler guarantees a switch BCI and a valid case index, including the final default slot. */
    @NeverInline("Keep switch profiling machinery out of bytecode-handler stubs")
    public void profileSwitch(int bci, int caseIndex) {
        int index = findSwitchProfile(bci);
        assert index >= 0 : Assertions.errorMessage(bci, index);
        int base = UNSAFE.getInt(piCastNonNull(switchProfiles), Unsafe.ARRAY_INT_BASE_OFFSET + (long) (index + Constants.SWITCH_COUNTER_BASE_OFFSET) * Unsafe.ARRAY_INT_INDEX_SCALE);
        assert caseIndex >= 0 && caseIndex < switchCounterEnd(index) - base : Assertions.errorMessage(bci, caseIndex, base, switchCounterEnd(index));
        incrementApproximateCounter(base + caseIndex);
    }

    /** Counts switch keys separately even when they share a successor. The final slot is default. */
    public double[] getSwitchProbabilities(int bci) {
        int index = findSwitchProfile(bci);
        if (index < 0) {
            return null;
        }
        int base = switchProfiles[index + Constants.SWITCH_COUNTER_BASE_OFFSET];
        double[] snapshot = new double[switchCounterEnd(index) - base];
        double total = 0;
        for (int i = 0; i < snapshot.length; i++) {
            snapshot[i] = counters[base + i];
            total += snapshot[i];
        }
        if (total == 0) {
            return null;
        }
        // Normalize the same snapshot, since interpreter threads may still update the counters.
        for (int i = 0; i < snapshot.length; i++) {
            snapshot[i] /= total;
        }
        return snapshot;
    }

    private int findSwitchProfile(int bci) {
        int[] profiles = piCastNonNull(switchProfiles);
        for (int i = 0; i < profiles.length; i += Constants.SWITCH_PROFILE_STRIDE) {
            if (UNSAFE.getInt(profiles, Unsafe.ARRAY_INT_BASE_OFFSET + (long) i * Unsafe.ARRAY_INT_INDEX_SCALE) == bci) {
                return i;
            }
        }
        return -1;
    }

    private int switchCounterEnd(int index) {
        int nextIndex = index + Constants.SWITCH_PROFILE_STRIDE;
        return nextIndex < switchProfiles.length ? switchProfiles[nextIndex + Constants.SWITCH_COUNTER_BASE_OFFSET] : counters.length;
    }

    /**
     * The profiling handler guarantees that {@code bci} has a receiver-type record.
     * A null receiver records that null was seen instead of recording a type.
     */
    @AlwaysInline("Keep first-slot receiver hits in the profiling handler")
    public void profileReceiverAtKnownBCI(int bci, Object receiver) {
        int siteIndex = ProfileSiteIndex.knownSiteIndexAt(piCastNonNull(typeProfileSites), piCastNonNull(typeProfileRanks), bci);
        if (receiver == null) {
            markFlag(siteIndex, Constants.NULL_SEEN);
            return;
        }
        Object type = DynamicHubUtils.getInterpreterType(DynamicHub.fromClass(receiver.getClass()));
        incrementTypeProfile(siteIndex, type);
    }

    public synchronized void reprofile() {
        /*
         * The owner resets the invocation count. Keep profiling data and deoptimization counts so the next
         * compile does not repeat the failed speculation. Force OSR targets that already crossed the
         * initial threshold to process their next backedge; other targets keep their initial state.
         */
        for (int i = 0; i < branchBase / Constants.BACKEDGE_PROFILE_STRIDE; i++) {
            if (nextOSRProcessingBackedgeCount(i) != Constants.OSR_PROCESSING_BELOW_INITIAL_THRESHOLD) {
                setNextOSRProcessingBackedgeCount(i, Constants.OSR_PROCESSING_FORCED);
            }
        }
        isMature = false;
    }

    public synchronized void recordDeoptimization(DeoptimizationReason reason) {
        int index = reason.ordinal();
        if (deoptimizationCounts == null) {
            deoptimizationCounts = new int[DeoptimizationReason.values().length];
        }
        deoptimizationCounts[index]++;
    }

    public synchronized int getDeoptimizationCount(DeoptimizationReason reason) {
        int index = reason.ordinal();
        return deoptimizationCounts == null ? 0 : deoptimizationCounts[index];
    }

    @AlwaysInline("Fold profile-counter array offsets into their accesses")
    private static long counterOffset(int index) {
        return Unsafe.ARRAY_LONG_BASE_OFFSET + (long) index * Unsafe.ARRAY_LONG_INDEX_SCALE;
    }

    /**
     * Site indexes and the immutable layout guarantee valid indices. The trusted non-null
     * refinement prevents Unsafe's null-base, off-heap alternative without an exception path.
     */
    @AlwaysInline("Keep approximate counter updates in profiling handlers")
    private void incrementApproximateCounter(int index) {
        incrementApproximateCounter(counters, index);
    }

    @AlwaysInline("Keep approximate counter updates in profiling handlers")
    private static void incrementApproximateCounter(long[] counters, int index) {
        long[] values = piCastNonNull(counters);
        assert index >= 0 && index < values.length : Assertions.errorMessage(index, values.length);
        long offset = counterOffset(index);
        UNSAFE.putLong(values, offset, UNSAFE.getLong(values, offset) + 1L);
    }

    private int typeCounterIndex(int siteIndex) {
        return typeBase + siteIndex * (width == 0 ? Constants.TYPE_UNRECORDED_COUNTER_COUNT : Constants.TYPE_PROFILE_STRIDE_WITH_INLINE_TYPE);
    }

    private boolean flagSeen(int siteIndex, int flag) {
        int index = Constants.TYPE_FLAG_COUNT * siteIndex + flag;
        return UNSAFE.getByteVolatile(piCastNonNull(flags), Unsafe.ARRAY_BYTE_BASE_OFFSET + (long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE) != 0;
    }

    private void markFlag(int siteIndex, int flag) {
        if (!flagSeen(siteIndex, flag)) {
            int index = Constants.TYPE_FLAG_COUNT * siteIndex + flag;
            UNSAFE.putByteVolatile(piCastNonNull(flags), Unsafe.ARRAY_BYTE_BASE_OFFSET + (long) index * Unsafe.ARRAY_BYTE_INDEX_SCALE, (byte) 1);
        }
    }

    private TriState getNullSeenAtIndex(int siteIndex) {
        if (flagSeen(siteIndex, Constants.NULL_SEEN)) {
            return TriState.TRUE;
        }
        // Installed types and the unrecorded-type flag retain non-null observations.
        boolean nonNullSeen = flagSeen(siteIndex, Constants.UNRECORDED_TYPE_SEEN) || (width > 0 && rawTypeAt(siteIndex) != null);
        return nonNullSeen ? TriState.FALSE : TriState.UNKNOWN;
    }

    /** Best-effort total for diagnostics; updates remain approximate. */
    private long typeCount(int siteIndex) {
        int counterIndex = typeCounterIndex(siteIndex);
        long total = counters[counterIndex];
        if (width > 0) {
            total += counters[counterIndex + Constants.TYPE_INLINE_COUNTER_OFFSET];
        }
        AdditionalTypeProfileData additionalData = additionalTypeDataAt(siteIndex);
        if (additionalData != null) {
            for (long count : additionalData.counters) {
                total += count;
            }
        }
        return total;
    }

    /** Identity checks need no checked cast of the Unsafe result to ResolvedJavaType. */
    @AlwaysInline("Keep volatile receiver-slot loads in the profiling fast path")
    private Object rawTypeAt(int index) {
        return UNSAFE.getReferenceVolatile(piCastNonNull(typeSlots), Unsafe.ARRAY_OBJECT_BASE_OFFSET + (long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
    }

    private static int getProfiledTypeCount(Object firstType, AdditionalTypeProfileData additionalData) {
        if (firstType == null) {
            return 0;
        }
        if (additionalData == null) {
            return 1;
        }
        for (int i = 0; i < additionalData.types.length; i++) {
            if (additionalData.typeAt(i) == null) {
                return 1 + i;
            }
        }
        return 1 + additionalData.types.length;
    }

    /** Receiver slots are claimed in order and never cleared while the method is profiled. */
    @AlwaysInline("Keep first-slot receiver hits in the profiling handler")
    private void incrementTypeProfile(int siteIndex, Object type) {
        if (width > 0) {
            Object firstType = rawTypeAt(siteIndex);
            if (firstType != null && sameTypeIdentity(firstType, type)) {
                incrementApproximateCounter(typeCounterIndex(siteIndex) + Constants.TYPE_INLINE_COUNTER_OFFSET);
                return;
            }
        }
        // Installed slots contain ResolvedJavaType values, so an identity hit needs no cast.
        // Misses retain the checked conversion, semantic equality and concurrent installation.
        incrementTypeProfileSlowPath(siteIndex, (ResolvedJavaType) type);
    }

    /** Identity is only a fast-path hint; misses retain semantic equality on the slow path. */
    @AlwaysInline("Keep receiver identity checks in the profiling fast path")
    private static boolean sameTypeIdentity(Object first, Object second) {
        return first == second;
    }

    @AlwaysInline("Share type-slot installation without adding slow-path calls")
    private static Object getOrInstallType(Object[] slots, int index, ResolvedJavaType type) {
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + (long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE;
        Object current = UNSAFE.getReferenceVolatile(slots, offset);
        if (current == null) {
            current = UNSAFE.compareAndExchangeReference(slots, offset, null, type);
            if (current == null) {
                current = type;
            }
        }
        return current;
    }

    @NeverInline("Keep type-slot installation and polymorphic matching out of profiling handlers")
    private void incrementTypeProfileSlowPath(int siteIndex, ResolvedJavaType type) {
        if (width > 0) {
            Object firstType = getOrInstallType(piCastNonNull(typeSlots), siteIndex, type);
            if (firstType.equals(type)) {
                incrementApproximateCounter(typeCounterIndex(siteIndex) + Constants.TYPE_INLINE_COUNTER_OFFSET);
                return;
            }
        }
        if (width <= 1) {
            incrementUnrecorded(siteIndex);
            return;
        }
        AdditionalTypeProfileData additionalData = additionalTypeDataAt(siteIndex);
        if (additionalData == null) {
            additionalData = getOrCreateAdditionalTypeData(siteIndex);
        }
        ResolvedJavaType[] types = piCastNonNull(additionalData.types);
        for (int i = 0; i < types.length; i++) {
            Object slotType = getOrInstallType(types, i, type);
            if (slotType.equals(type)) {
                // Both arrays are created with the same length and never resized.
                incrementApproximateCounter(additionalData.counters, i);
                return;
            }
        }
        incrementUnrecorded(siteIndex);
    }

    private void incrementUnrecorded(int siteIndex) {
        incrementApproximateCounter(typeCounterIndex(siteIndex));
        markFlag(siteIndex, Constants.UNRECORDED_TYPE_SEEN);
    }

    /** Materializes the compiler-facing snapshot without changing the site's allocated capacity. */
    private JavaTypeProfile toTypeProfile(int siteIndex, Function<InterpreterResolvedJavaType, ResolvedJavaType> ristrettoTypeSupplier) {
        Object firstType = width == 0 ? null : rawTypeAt(siteIndex);
        // Published slots and additional type data never move; reuse these references for this snapshot.
        AdditionalTypeProfileData additionalData = firstType == null ? null : additionalTypeDataAt(siteIndex);
        int count = getProfiledTypeCount(firstType, additionalData);
        int counterIndex = typeCounterIndex(siteIndex);
        long unrecorded = counters[counterIndex];
        boolean unrecordedSeen = flagSeen(siteIndex, Constants.UNRECORDED_TYPE_SEEN) || unrecorded != 0;
        if (count == 0) {
            TriState nullSeen = getNullSeenAtIndex(siteIndex);
            if (!unrecordedSeen && nullSeen != TriState.TRUE) {
                return null;
            }
            return new JavaTypeProfile(nullSeen, unrecordedSeen ? 1.0 : 0.0, Constants.EMPTY_PROFILED_TYPES);
        }
        long[] localCounts = new long[count];
        long sum = 0;
        for (int i = 0; i < count; i++) {
            localCounts[i] = i == 0 ? counters[counterIndex + Constants.TYPE_INLINE_COUNTER_OFFSET] : additionalData.counters[i - 1];
            sum += localCounts[i];
        }
        // Racy counts must reserve probability mass for an observed unrecorded type.
        long total = sum + Math.max(unrecorded, unrecordedSeen ? 1L : 0L);
        if (total == 0) {
            return null;
        }
        // Keep normalization and sorting aligned with HotSpotMethodData.createTypeProfile.
        JavaTypeProfile.ProfiledType[] profiledTypes = new JavaTypeProfile.ProfiledType[count];
        double totalProbability = 0.0;
        for (int i = 0; i < count; i++) {
            double probability = (double) localCounts[i] / total;
            totalProbability += probability;
            InterpreterResolvedJavaType recordedType = (InterpreterResolvedJavaType) (i == 0 ? firstType : additionalData.typeAt(i - 1));
            ResolvedJavaType type = recordedType.getRistrettoType(ristrettoTypeSupplier);
            profiledTypes[i] = new JavaTypeProfile.ProfiledType(type, probability);
        }
        Arrays.sort(profiledTypes);
        double notRecorded = !unrecordedSeen && count < width ? 0.0 : Math.min(1.0, Math.max(0.0, 1.0 - totalProbability));
        assert notRecorded == 0 || unrecordedSeen || count == width : Assertions.errorMessage(notRecorded, unrecordedSeen, count, width);
        return new JavaTypeProfile(getNullSeenAtIndex(siteIndex), notRecorded, profiledTypes);
    }

    public static class TestingBackdoor {
        /** Injects a resolved type through the production update path for profile tests. */
        public static void profileType(MethodProfile profile, int bci, Object type) {
            profile.incrementTypeProfile(requireTypeSiteIndex(profile, bci), type);
        }

        public static int osrProcessingInterval() {
            return Constants.OSR_PROCESSING_INTERVAL;
        }

        /** Returns the sampled sum of recorded and unrecorded observations at a type site. */
        public static long getTypeCount(MethodProfile profile, int bci) {
            return profile.typeCount(requireTypeSiteIndex(profile, bci));
        }

        private static int requireTypeSiteIndex(MethodProfile profile, int bci) {
            int siteIndex = ProfileSiteIndex.siteIndexAt(piCastNonNull(profile.typeProfileSites), piCastNonNull(profile.typeProfileRanks), bci);
            if (siteIndex < 0) {
                throw new IllegalArgumentException("No profile at BCI " + bci);
            }
            return siteIndex;
        }
    }
}
