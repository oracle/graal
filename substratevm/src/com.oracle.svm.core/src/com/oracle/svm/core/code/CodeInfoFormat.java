/*
 * Copyright (c) 2015, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.code;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;
import static com.oracle.svm.shared.util.VMError.shouldNotReachHereUnexpectedInput;

import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.Uninterruptible;

import jdk.graal.compiler.core.common.util.TypeConversion;

/**
 * Shared format rules for encoding, pre-installation verification and installed CodeInfo lookup.
 * These helpers interpret markers and flags and compute field widths and offsets without reading
 * metadata. Each consumer supplies its own reads: checked heap arrays for verification, nonmovable
 * arrays for allocation-free, uninterruptible runtime lookup.
 * <p>
 * The data is an encoded byte stream to make it as compact as possible, but still allow fast
 * constant time access. There are two different kinds of entries.
 * <p>
 * Regular entries:
 * <pre>
 * u1 basicEntryFlags               // determines field layout (presence and size of fields)
 * u1 deltaIP
 * [s1|s2|s4 frameSizeEncoding]
 * [s1|s2|s4 exceptionOffset]
 * [u2|u4 referenceMapIndex]
 * [s4 frameInfoIndex]
 * [u1 deoptReturnValueIsObject]
 * </pre>
 *
 * Extended entries:
 * <pre>
 * u1 extendedEntryMarker           // selects extended layout
 * u1 deltaIP
 * u1 basicEntryFlags               // determines field layout (together with marker value)
 * [s1|s2|s4 frameSizeEncoding]
 * [s1|s2|s4 exceptionOffset]
 * [u2|u4 referenceMapIndex]
 * [s4 frameInfoIndex | s1|s2 frameInfoIndexDeltaToChunkDefault | empty (use chunk-default frame info)]
 * [s4 framePointerSaveAreaOffset]
 * [u1 deoptReturnValueIsObject]
 * </pre>
 *
 * Extended entries are marked by special marker values which are never used for basicEntryFlags of
 * a regular entry. Certain types of extended entries are used only in the metadata of final images,
 * i.e., non-layered images, or the last layer of a layered image.
 * <p>
 * The decoded flags determine the entry size, with one extra byte ({@code deoptReturnValueIsObject})
 * for deoptimization entries when lazy deoptimization is enabled.
 * The deltaIP is the difference of the IP for this entry and the next entry. The
 * first entry always corresponds to IP zero.
 * <p>
 * This table structure allows linear search for the entry of a given IP. An
 * {@linkplain CodeInfoDecoder#loadEntryOffset index} is used to turn this into a constant time lookup. The index
 * stores the entry offset for every IP at the given {@linkplain CodeInfoDecoder.Options#CodeInfoIndexGranularity
 * granularity}.
 */
final class CodeInfoFormat {
    private CodeInfoFormat() {
    }

    static final int CODE_INFO_INDEX_RUNTIME_ENTRY_BYTES = Integer.BYTES;
    static final int CODE_INFO_INDEX_COMPRESSED_ENTRIES_PER_BLOCK = 8;
    static final int CODE_INFO_INDEX_COMPRESSED_RESIDUAL_BYTES = Short.BYTES;
    static final int CODE_INFO_INDEX_COMPRESSED_BLOCK_BYTES = CODE_INFO_INDEX_RUNTIME_ENTRY_BYTES +
                    (CODE_INFO_INDEX_COMPRESSED_ENTRIES_PER_BLOCK - 1) * CODE_INFO_INDEX_COMPRESSED_RESIDUAL_BYTES;
    static final int BASIC_ENTRY_FLAGS_MASK = 0xFF;
    static final int EXTENDED_ENTRY_FLAG = 1 << 8;
    static final int EXTENDED_ENTRY_MODE_SHIFT = 9;
    /*
     * An extended marker has low nibble 0xf (four-byte frame size and exception displacement).
     * Its high nibble identifies the mode. Keep the same mode number in the decoded flags.
     */
    private static final int EXTENDED_MARKER_LOW_NIBBLE = 0x0f;
    static final int EXTENDED_ENTRY_MODE_LEGACY = 0 << EXTENDED_ENTRY_MODE_SHIFT;
    static final int EXTENDED_ENTRY_MODE_LEGACY_WITH_FRAME_POINTER_SAVE_AREA_OFFSET = 1 << EXTENDED_ENTRY_MODE_SHIFT;
    static final int EXTENDED_ENTRY_MODE_FI_DEFAULT = 2 << EXTENDED_ENTRY_MODE_SHIFT;
    static final int EXTENDED_ENTRY_MODE_FI_INFO_ONLY_S1 = 3 << EXTENDED_ENTRY_MODE_SHIFT;
    static final int EXTENDED_ENTRY_MODE_FI_INFO_ONLY_S2 = 4 << EXTENDED_ENTRY_MODE_SHIFT;
    private static final int LAST_EXTENDED_MODE_NUMBER = EXTENDED_ENTRY_MODE_FI_INFO_ONLY_S2 >>> EXTENDED_ENTRY_MODE_SHIFT;
    private static final int EXTENDED_ENTRY_MODE_MASK = 0xf << EXTENDED_ENTRY_MODE_SHIFT;
    static final int EXTENDED_ENTRY_BASIC_FLAGS_OFFSET = 2;

    /*
     * Low-level structural definition of the entryFlags bit field.
     */

    static final int DELTA_END_OF_TABLE = 0;

    static final int FS_BITS = 2;
    static final int FS_SHIFT = 0;
    static final int FS_MASK_IN_PLACE = ((1 << FS_BITS) - 1) << FS_SHIFT;
    static final int FS_NO_CHANGE = 0;
    static final int FS_SIZE_S1 = 1;
    static final int FS_SIZE_S2 = 2;
    static final int FS_SIZE_S4 = 3;
    static final int[] FS_MEM_SIZE = {0, Byte.BYTES, Short.BYTES, Integer.BYTES};

    static final int EX_BITS = 2;
    static final int EX_SHIFT = FS_SHIFT + FS_BITS;
    static final int EX_MASK_IN_PLACE = ((1 << EX_BITS) - 1) << EX_SHIFT;
    static final int EX_NO_HANDLER = 0;
    static final int EX_OFFSET_S1 = 1;
    static final int EX_OFFSET_S2 = 2;
    static final int EX_OFFSET_S4 = 3;
    static final int[] EX_MEM_SIZE = {0, Byte.BYTES, Short.BYTES, Integer.BYTES};

    static final int RM_BITS = 2;
    static final int RM_SHIFT = EX_SHIFT + EX_BITS;
    static final int RM_MASK_IN_PLACE = ((1 << RM_BITS) - 1) << RM_SHIFT;
    static final int RM_NO_MAP = 0;
    static final int RM_EMPTY_MAP = 1;
    static final int RM_INDEX_U2 = 2;
    static final int RM_INDEX_U4 = 3;
    static final int[] RM_MEM_SIZE = {0, 0, Character.BYTES, Integer.BYTES};

    static final int FI_BITS = 2;
    static final int FI_SHIFT = RM_SHIFT + RM_BITS;
    static final int FI_MASK_IN_PLACE = ((1 << FI_BITS) - 1) << FI_SHIFT;
    /*
     * Filler frame value. It is needed since we store the nextIP offset in a one-byte field,
     * regardless of the CodeInfo index granularity. See CodeInfoEncoder#encodeIPData for more
     * information.
     */
    static final int FI_NO_INFO = 0;
    static final int FI_DEOPT_ENTRY_INDEX_S4 = 1;
    static final int FI_INFO_ONLY_INDEX_S4 = 2;
    /*
     * Frame value for default frame info. A default frame info contains a method id but without BCI
     * and line number. It is present on each chunk beginning and method starts. See
     * FrameInfoEncoder#addDefaultDebugInfo for more information.
     */
    static final int FI_DEFAULT_INFO_INDEX_S4 = 3;
    static final int[] FI_MEM_SIZE = {0, Integer.BYTES, Integer.BYTES, Integer.BYTES};

    private static final int TOTAL_BITS = FI_SHIFT + FI_BITS;

    static final byte IP_OFFSET;
    private static final byte FS_OFFSET;
    private static final byte[] EX_OFFSET;
    private static final byte[] RM_OFFSET;
    private static final byte[] FI_OFFSET;
    private static final byte[] AFTER_FI_OFFSET;

    static {
        assert TOTAL_BITS <= Byte.SIZE;
        int maxFlag = 1 << TOTAL_BITS;

        /*
         * With lazy deoptimization, we have an extra byte in the code info, which keeps track of
         * whether each infopoint is at a call that returns an object. This byte is stored after the
         * FI (frameInfo) section. It is accounted for by the entrySize() method.
         */
        IP_OFFSET = 1;
        FS_OFFSET = 2;
        EX_OFFSET = new byte[maxFlag];
        RM_OFFSET = new byte[maxFlag];
        FI_OFFSET = new byte[maxFlag];
        AFTER_FI_OFFSET = new byte[maxFlag];
        for (int i = 0; i < maxFlag; i++) {
            EX_OFFSET[i] = TypeConversion.asU1(FS_OFFSET + FS_MEM_SIZE[extractFS(i)]);
            RM_OFFSET[i] = TypeConversion.asU1(EX_OFFSET[i] + EX_MEM_SIZE[extractEX(i)]);
            FI_OFFSET[i] = TypeConversion.asU1(RM_OFFSET[i] + RM_MEM_SIZE[extractRM(i)]);
            AFTER_FI_OFFSET[i] = TypeConversion.asU1(FI_OFFSET[i] + FI_MEM_SIZE[extractFI(i)]);
        }

        assert isExtendedEntryMarker((EX_OFFSET_S4 << EX_SHIFT) | (FS_SIZE_S4 << FS_SHIFT)) : "ensure very rare flag combination for extended entry markers";
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static int extractFS(int entryFlags) {
        return (entryFlags & FS_MASK_IN_PLACE) >> FS_SHIFT;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static int extractEX(int entryFlags) {
        return (entryFlags & EX_MASK_IN_PLACE) >> EX_SHIFT;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static int extractRM(int entryFlags) {
        return (entryFlags & RM_MASK_IN_PLACE) >> RM_SHIFT;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static int extractFI(int entryFlags) {
        return (entryFlags & FI_MASK_IN_PLACE) >> FI_SHIFT;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static int basicEntryFlags(int entryFlags) {
        return entryFlags & BASIC_ENTRY_FLAGS_MASK;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static boolean isExtendedEntryMarker(int firstByte) {
        return (firstByte & 0xf) == EXTENDED_MARKER_LOW_NIBBLE && (firstByte >>> 4) <= LAST_EXTENDED_MODE_NUMBER;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static boolean isExtendedEntry(int entryFlags) {
        return (entryFlags & EXTENDED_ENTRY_FLAG) != 0;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static int extendedEntryMode(int entryFlags) {
        return entryFlags & EXTENDED_ENTRY_MODE_MASK;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static boolean isExtendedFIInfoOnlyS1(int entryFlags) {
        return isExtendedEntry(entryFlags) && extendedEntryMode(entryFlags) == EXTENDED_ENTRY_MODE_FI_INFO_ONLY_S1;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static boolean isExtendedFIInfoOnlyS2(int entryFlags) {
        return isExtendedEntry(entryFlags) && extendedEntryMode(entryFlags) == EXTENDED_ENTRY_MODE_FI_INFO_ONLY_S2;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static boolean isExtendedFIDefault(int entryFlags) {
        return isExtendedEntry(entryFlags) && extendedEntryMode(entryFlags) == EXTENDED_ENTRY_MODE_FI_DEFAULT;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static boolean isExtendedWithFramePointerSaveAreaOffset(int entryFlags) {
        return isExtendedEntry(entryFlags) && extendedEntryMode(entryFlags) == EXTENDED_ENTRY_MODE_LEGACY_WITH_FRAME_POINTER_SAVE_AREA_OFFSET;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static int withFIInfoOnly(int flagsWithoutFI) {
        return (flagsWithoutFI & ~FI_MASK_IN_PLACE) | (FI_INFO_ONLY_INDEX_S4 << FI_SHIFT);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static int withFIDefault(int flagsWithoutFI) {
        return (flagsWithoutFI & ~FI_MASK_IN_PLACE) | (FI_DEFAULT_INFO_INDEX_S4 << FI_SHIFT);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static int basicFlagsSizeForExtendedEntries(int entryFlags) {
        return isExtendedEntry(entryFlags) ? 1 : 0;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static int frameInfoMemSize(int entryFlags) {
        if (isExtendedFIInfoOnlyS1(entryFlags)) {
            return Byte.BYTES;
        } else if (isExtendedFIInfoOnlyS2(entryFlags)) {
            return Short.BYTES;
        } else if (isExtendedFIDefault(entryFlags)) {
            return 0;
        }
        return FI_MEM_SIZE[extractFI(entryFlags)];
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static long offsetIP(long entryOffset) {
        return entryOffset + IP_OFFSET;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static long offsetFS(long entryOffset, int entryFlags) {
        assert extractFS(entryFlags) != FS_NO_CHANGE;
        return entryOffset + FS_OFFSET + basicFlagsSizeForExtendedEntries(entryFlags);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static long getU1(byte[] data, long byteIndex) {
        return data[(int) byteIndex] & 0xFF;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static long offsetEX(long entryOffset, int entryFlags) {
        assert extractEX(entryFlags) != EX_NO_HANDLER;
        return entryOffset + getU1(EX_OFFSET, basicEntryFlags(entryFlags)) + basicFlagsSizeForExtendedEntries(entryFlags);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static long offsetRM(long entryOffset, int entryFlags) {
        assert extractRM(entryFlags) != RM_NO_MAP && extractRM(entryFlags) != RM_EMPTY_MAP;
        return entryOffset + getU1(RM_OFFSET, basicEntryFlags(entryFlags)) + basicFlagsSizeForExtendedEntries(entryFlags);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static long offsetFI(long entryOffset, int entryFlags) {
        assert extractFI(entryFlags) != FI_NO_INFO;
        return entryOffset + getU1(FI_OFFSET, basicEntryFlags(entryFlags)) + basicFlagsSizeForExtendedEntries(entryFlags);
    }

    @AlwaysInline("Make IP-lookup loop call free")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static long afterFrameInfoOffset(int entryFlags) {
        return getU1(AFTER_FI_OFFSET, basicEntryFlags(entryFlags)) + basicFlagsSizeForExtendedEntries(entryFlags) - FI_MEM_SIZE[extractFI(entryFlags)] + frameInfoMemSize(entryFlags);
    }

    @AlwaysInline("Make IP-lookup loop call free")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static long afterFramePointerSaveAreaOffset(int entryFlags) {
        return afterFrameInfoOffset(entryFlags) + (isExtendedWithFramePointerSaveAreaOffset(entryFlags) ? Integer.BYTES : 0);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static long offsetFramePointerSaveAreaOffset(long entryOffset, int entryFlags) {
        assert isExtendedWithFramePointerSaveAreaOffset(entryFlags);
        return entryOffset + afterFrameInfoOffset(entryFlags);
    }

    /** Omits frame-info bits when the extended marker already identifies the frame-info kind. */
    static int encodeExtendedEntryBasicFlags(int entryFlags) {
        assert isExtendedEntry(entryFlags);
        int basicFlags = basicEntryFlags(entryFlags);
        return switch (extendedEntryMode(entryFlags)) {
            case EXTENDED_ENTRY_MODE_LEGACY, EXTENDED_ENTRY_MODE_LEGACY_WITH_FRAME_POINTER_SAVE_AREA_OFFSET -> basicFlags;
            case EXTENDED_ENTRY_MODE_FI_DEFAULT, EXTENDED_ENTRY_MODE_FI_INFO_ONLY_S1, EXTENDED_ENTRY_MODE_FI_INFO_ONLY_S2 -> basicFlags & ~FI_MASK_IN_PLACE;
            default -> throw shouldNotReachHereUnexpectedInput(entryFlags);
        };
    }

    /** Interprets an extended marker after the caller has read its separate basic flags. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static int decodeExtendedEntryFlags(int firstByte, int basicEntryFlags) {
        assert isExtendedEntryMarker(firstByte);
        int mode = (firstByte >>> 4) << EXTENDED_ENTRY_MODE_SHIFT;
        int flags = switch (mode) {
            case EXTENDED_ENTRY_MODE_FI_DEFAULT -> withFIDefault(basicEntryFlags);
            case EXTENDED_ENTRY_MODE_FI_INFO_ONLY_S1, EXTENDED_ENTRY_MODE_FI_INFO_ONLY_S2 -> withFIInfoOnly(basicEntryFlags);
            default -> basicEntryFlags;
        };
        return EXTENDED_ENTRY_FLAG | mode | flags;
    }

    static int encodeFirstByte(int entryFlags) {
        if (!isExtendedEntry(entryFlags)) {
            return basicEntryFlags(entryFlags);
        }
        int modeNumber = extendedEntryMode(entryFlags) >>> EXTENDED_ENTRY_MODE_SHIFT;
        assert modeNumber <= LAST_EXTENDED_MODE_NUMBER;
        return (modeNumber << 4) | EXTENDED_MARKER_LOW_NIBBLE;
    }

    /** Final-image entries need side tables that runtime-installed metadata does not carry. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static boolean isRuntimeEntry(int entryFlags) {
        return !isExtendedEntry(entryFlags) || extendedEntryMode(entryFlags) == EXTENDED_ENTRY_MODE_LEGACY ||
                        extendedEntryMode(entryFlags) == EXTENDED_ENTRY_MODE_LEGACY_WITH_FRAME_POINTER_SAVE_AREA_OFFSET;
    }

    @AlwaysInline("Make IP-lookup loop call free")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static long entrySize(int entryFlags, boolean encodeDeoptReturnValue) {
        return afterFramePointerSaveAreaOffset(entryFlags) + (hasDeoptReturnValue(entryFlags, encodeDeoptReturnValue) ? Byte.BYTES : 0);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static boolean hasDeoptReturnValue(int entryFlags, boolean encodeDeoptReturnValue) {
        return encodeDeoptReturnValue && extractFI(entryFlags) == FI_DEOPT_ENTRY_INDEX_S4;
    }

}
