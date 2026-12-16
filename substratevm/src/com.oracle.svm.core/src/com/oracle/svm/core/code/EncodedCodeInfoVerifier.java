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
package com.oracle.svm.core.code;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.graalvm.nativeimage.Platform;

import com.oracle.svm.core.FrameAccess;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.code.CodeInfoEncoder.EncodedCodeInfo;
import com.oracle.svm.core.deopt.DeoptimizationSupport;
import com.oracle.svm.core.heap.CodeReferenceMapFormat;
import com.oracle.svm.guest.staging.core.code.CodeInfo;
import com.oracle.svm.guest.staging.core.heap.ReferenceMapIndex;
import com.oracle.svm.shared.config.ObjectLayout;

import jdk.graal.compiler.core.common.util.UnsafeArrayTypeReader;
import jdk.graal.compiler.core.common.util.UnsafeArrayTypeWriter;

/**
 * Verifies heap-backed encoded runtime metadata before installation. It decodes the tables to
 * check their structure and returns exception-handler mappings that callers can cross-check
 * against separately recorded metadata.
 * <p>
 * Verification neither modifies the {@link EncodedCodeInfo} nor creates a {@link CodeInfo}. The
 * original encoded tables can then be copied by {@link EncodedCodeInfo#prepareForInstall()} and
 * installed for runtime lookup by {@link CodeInfoDecoder}. Callers must keep the tables unchanged
 * between verification and installation; the returned handler mappings are not installed.
 */
public final class EncodedCodeInfoVerifier {
    /* Read multibyte fields bytewise so explicit-layout verification also works outside an image. */
    private static final boolean USE_UNALIGNED_READS = false;

    /** The PC is relative to the code start. The signed handler displacement is relative to that PC. */
    public record ExceptionHandlerEntry(int pcOffset, int handlerDisplacement) {
    }

    public enum TargetArchitecture {
        AMD64,
        AARCH64,
        OTHER
    }

    /** Image settings that determine the entry, reference-map and stack-frame layouts. */
    public record Layout(int referenceSize, int uncompressedReferenceSize, long indexGranularity, boolean lazyDeoptimization,
                    TargetArchitecture architecture, boolean lirBackend, boolean preserveFramePointer) {
        public Layout {
            if ((referenceSize != 4 && referenceSize != 8) || (uncompressedReferenceSize != 4 && uncompressedReferenceSize != 8)) {
                throw malformedRuntimeCodeInfo("invalid stack reference-map configuration");
            }
            if (indexGranularity <= 0 || architecture == null) {
                throw malformedRuntimeCodeInfo("invalid CodeInfo layout");
            }
        }

        private static Layout forCurrentImage() {
            TargetArchitecture architecture = TargetArchitecture.OTHER;
            if (Platform.includedIn(Platform.AMD64.class)) {
                architecture = TargetArchitecture.AMD64;
            } else if (Platform.includedIn(Platform.AARCH64.class)) {
                architecture = TargetArchitecture.AARCH64;
            }
            return new Layout(ObjectLayout.singleton().getReferenceSize(), FrameAccess.uncompressedReferenceSize(), CodeInfoDecoder.indexGranularity(),
                            DeoptimizationSupport.lazyDeoptimizationEnabled(), architecture, SubstrateOptions.useLIRBackend(), SubstrateOptions.PreserveFramePointer.getValue());
        }
    }

    private EncodedCodeInfoVerifier() {
    }

    /** Verifies runtime metadata using the current image's layout. */
    public static List<ExceptionHandlerEntry> verify(EncodedCodeInfo encodedCodeInfo, int codeSize) {
        return verify(encodedCodeInfo, codeSize, Layout.forCurrentImage());
    }

    /**
     * Verifies the runtime index, entry stream, exception-handler targets and stack-reference maps
     * before installation. The caller must verify that each in-bounds frame-info index selects a
     * valid frame record, and check frame bounds and compatibility with the installed code.
     *
     * @return decoded handler mappings for caller-side consistency checks
     * @throws IllegalArgumentException if the checked metadata is malformed or unsupported
     */
    public static List<ExceptionHandlerEntry> verify(EncodedCodeInfo encodedCodeInfo, int codeSize, Layout layout) {
        if (encodedCodeInfo == null) {
            throw malformedRuntimeCodeInfo("missing encoded metadata");
        }
        if (codeSize <= 0) {
            throw malformedRuntimeCodeInfo("installed code must not be empty");
        }
        if (encodedCodeInfo.codeInfoIndexEntriesPerBlock() != 1) {
            throw malformedRuntimeCodeInfo("runtime code must use an uncompressed CodeInfo index");
        }
        byte[] defaultFrameInfoIndexes = encodedCodeInfo.codeInfoDefaultFrameInfoIndexes();
        if (defaultFrameInfoIndexes != null) {
            throw malformedRuntimeCodeInfo("runtime code must not use final-image default frame-info indexes");
        }

        byte[] index = encodedCodeInfo.codeInfoIndex();
        byte[] encodings = encodedCodeInfo.codeInfoEncodings();
        if (index == null || encodings == null) {
            throw malformedRuntimeCodeInfo("missing CodeInfo index or entry stream");
        }

        long granularity = layout.indexGranularity();
        long indexEntryCount = ((long) codeSize - 1) / granularity + 1;
        long expectedIndexSize = indexEntryCount * CodeInfoFormat.CODE_INFO_INDEX_RUNTIME_ENTRY_BYTES;
        if (expectedIndexSize != index.length) {
            throw malformedRuntimeCodeInfo("CodeInfo index size does not match installed code size");
        }

        CheckedReferenceMaps referenceMaps = new CheckedReferenceMaps(encodedCodeInfo.stackReferenceMapEncoding(), layout);
        List<ExceptionHandlerEntry> handlers = new ArrayList<>();
        int entryOffset = 0;
        int entryIP = 0;
        int indexEntry = 0;
        long nextIndexIP = 0;
        int framePointerSaveAreaOffset = CodeInfoQueryResult.NO_FRAME_POINTER_SAVE_AREA_OFFSET;
        int methodStartIP = 0;
        int methodFrameSizeEncoding = 0;
        long furthestHandlerIP = -1;
        int defaultFrameInfoIndex = -1;
        while (true) {
            int entryFlags = checkedLoadEntryFlags(encodings, entryOffset);
            long entrySize = CodeInfoFormat.entrySize(entryFlags, layout.lazyDeoptimization());
            checkedRange(encodings, entryOffset, entrySize, "CodeInfo entry stream");
            int frameSizeEncoding = CodeInfoDecoder.INVALID_SIZE_ENCODING;
            if (CodeInfoFormat.extractFS(entryFlags) != CodeInfoFormat.FS_NO_CHANGE) {
                frameSizeEncoding = checkedLoadFrameSizeEncoding(encodings, entryOffset, entryFlags);
                if ((frameSizeEncoding & ~CodeInfoDecoder.FRAME_SIZE_STATUS_MASK) <= 0) {
                    throw malformedRuntimeCodeInfo("invalid explicit frame-size encoding");
                }
            }
            boolean startsMethod = (frameSizeEncoding & CodeInfoDecoder.FRAME_SIZE_METHOD_START) != 0;
            if (entryIP == 0 || startsMethod) {
                if (furthestHandlerIP >= entryIP) {
                    throw malformedRuntimeCodeInfo("exception-handler target crosses a method boundary");
                }
                methodStartIP = entryIP;
                methodFrameSizeEncoding = frameSizeEncoding & ~CodeInfoDecoder.FRAME_SIZE_METHOD_START;
                defaultFrameInfoIndex = -1;
            } else if (frameSizeEncoding != CodeInfoDecoder.INVALID_SIZE_ENCODING && frameSizeEncoding != methodFrameSizeEncoding) {
                throw malformedRuntimeCodeInfo("frame size or frame flags change within a method");
            }
            int frameInfo = CodeInfoFormat.extractFI(entryFlags);
            boolean isIndexAnchor = entryIP == nextIndexIP;
            if (isIndexAnchor) {
                long indexedOffset = checkedGetU4(index, (long) indexEntry * CodeInfoFormat.CODE_INFO_INDEX_RUNTIME_ENTRY_BYTES, "CodeInfo index");
                if (indexedOffset != entryOffset) {
                    throw malformedRuntimeCodeInfo("CodeInfo index does not point to its entry-stream anchor");
                }
                if (frameSizeEncoding == CodeInfoDecoder.INVALID_SIZE_ENCODING) {
                    throw malformedRuntimeCodeInfo("CodeInfo index anchor has no frame size");
                }
                if (frameInfo == CodeInfoFormat.FI_NO_INFO) {
                    throw malformedRuntimeCodeInfo("CodeInfo index anchor has no frame info");
                }
                indexEntry++;
                nextIndexIP += granularity;
            } else if (entryIP > nextIndexIP) {
                throw malformedRuntimeCodeInfo("CodeInfo entry stream skips an index anchor");
            }

            boolean hasSaveAreaField = CodeInfoFormat.isExtendedWithFramePointerSaveAreaOffset(entryFlags);
            if (isIndexAnchor || hasSaveAreaField) {
                int offset = hasSaveAreaField ? UnsafeArrayTypeReader.getS4(encodings, CodeInfoFormat.offsetFramePointerSaveAreaOffset(entryOffset, entryFlags), USE_UNALIGNED_READS)
                                : CodeInfoQueryResult.NO_FRAME_POINTER_SAVE_AREA_OFFSET;
                // Indexed lookup starts with no save area. Only a method start can establish a new offset.
                if (entryIP != 0 && offset != framePointerSaveAreaOffset && !(startsMethod && hasSaveAreaField)) {
                    throw malformedRuntimeCodeInfo("inconsistent frame-pointer save area");
                }
                framePointerSaveAreaOffset = offset;
            }

            long mapIndex = switch (CodeInfoFormat.extractRM(entryFlags)) {
                case CodeInfoFormat.RM_NO_MAP -> ReferenceMapIndex.NO_REFERENCE_MAP;
                case CodeInfoFormat.RM_EMPTY_MAP -> ReferenceMapIndex.EMPTY_REFERENCE_MAP;
                case CodeInfoFormat.RM_INDEX_U2 -> UnsafeArrayTypeReader.getU2(encodings, CodeInfoFormat.offsetRM(entryOffset, entryFlags), USE_UNALIGNED_READS);
                case CodeInfoFormat.RM_INDEX_U4 -> UnsafeArrayTypeReader.getU4(encodings, CodeInfoFormat.offsetRM(entryOffset, entryFlags), USE_UNALIGNED_READS);
                default -> throw malformedRuntimeCodeInfo("invalid reference-map encoding");
            };
            boolean hasReferenceMap = mapIndex != ReferenceMapIndex.NO_REFERENCE_MAP;
            boolean hasExactFrameInfo = frameInfo == CodeInfoFormat.FI_INFO_ONLY_INDEX_S4 || frameInfo == CodeInfoFormat.FI_DEOPT_ENTRY_INDEX_S4;
            if (hasReferenceMap != hasExactFrameInfo) {
                throw malformedRuntimeCodeInfo("stack reference map and exact frame info must occur together");
            }
            if (hasReferenceMap) {
                referenceMaps.validateUse(mapIndex, framePointerSaveAreaOffset, methodFrameSizeEncoding);
            }

            if (CodeInfoFormat.extractEX(entryFlags) != CodeInfoFormat.EX_NO_HANDLER) {
                int exceptionOffset = checkedLoadExceptionOffset(encodings, entryOffset, entryFlags);
                if (exceptionOffset == 0) {
                    throw malformedRuntimeCodeInfo("exception-handler offset must not be zero");
                }
                long handlerIP = (long) entryIP + exceptionOffset;
                if (handlerIP < 0 || handlerIP >= codeSize) {
                    throw malformedRuntimeCodeInfo("exception-handler target is outside installed code");
                }
                if (layout.architecture() == TargetArchitecture.AARCH64 && (handlerIP & 3) != 0) {
                    throw malformedRuntimeCodeInfo("exception-handler target is not instruction-aligned");
                }
                if (handlerIP < methodStartIP) {
                    throw malformedRuntimeCodeInfo("exception-handler target crosses a method boundary");
                }
                furthestHandlerIP = Math.max(furthestHandlerIP, handlerIP);
                handlers.add(new ExceptionHandlerEntry(entryIP, exceptionOffset));
            }

            int deltaIP = UnsafeArrayTypeReader.getU1(encodings, CodeInfoFormat.offsetIP(entryOffset));
            if (frameInfo != CodeInfoFormat.FI_NO_INFO) {
                int frameInfoIndex = UnsafeArrayTypeReader.getS4(encodings, CodeInfoFormat.offsetFI(entryOffset, entryFlags), USE_UNALIGNED_READS);
                byte[] frames = encodedCodeInfo.frameInfoEncodings();
                if (frames == null || frameInfoIndex < 0 || frameInfoIndex >= frames.length) {
                    throw malformedRuntimeCodeInfo("frame-info index outside the frame-info table");
                }
                if (frameInfo == CodeInfoFormat.FI_DEFAULT_INFO_INDEX_S4) {
                    if (defaultFrameInfoIndex >= 0 && frameInfoIndex != defaultFrameInfoIndex) {
                        throw malformedRuntimeCodeInfo("default frame-info index changes within a method");
                    }
                    defaultFrameInfoIndex = frameInfoIndex;
                }
            }
            // Exact frame info covers only its own PC. A gap requires an earlier fallback.
            int coveredBytes = deltaIP == CodeInfoFormat.DELTA_END_OF_TABLE ? codeSize - entryIP : deltaIP;
            if (defaultFrameInfoIndex < 0 && (frameInfo == CodeInfoFormat.FI_NO_INFO || coveredBytes != 1)) {
                throw malformedRuntimeCodeInfo("missing default frame info for runtime lookup");
            }
            long nextEntryOffset = entryOffset + entrySize;
            if (deltaIP == CodeInfoFormat.DELTA_END_OF_TABLE) {
                if (nextEntryOffset != encodings.length) {
                    throw malformedRuntimeCodeInfo("CodeInfo entry stream has trailing data");
                }
                if (indexEntry != indexEntryCount) {
                    throw malformedRuntimeCodeInfo("CodeInfo entry stream ends before its last index anchor");
                }
                break;
            }

            long nextEntryIP = (long) entryIP + deltaIP;
            if (nextEntryIP >= codeSize) {
                throw malformedRuntimeCodeInfo("CodeInfo entry PC is outside installed code");
            }
            entryOffset = (int) nextEntryOffset;
            entryIP = (int) nextEntryIP;
        }
        return List.copyOf(handlers);
    }

    /** Checked counterpart of CodeReferenceMapDecoder's run-length stream reader. */
    private static final class CheckedReferenceMaps {
        private final byte[] bytes;
        private final Map<Long, TreeMap<Long, Long>> slotsByMapIndex = new HashMap<>();
        private final int saveAreaSize;
        private final boolean amd64LIR;
        private final boolean aarch64LIR;
        private final boolean preservesBasePointer;
        private final int uncompressedReferenceSize;
        private int position;

        CheckedReferenceMaps(byte[] bytes, Layout layout) {
            if (bytes == null) {
                throw malformedRuntimeCodeInfo("invalid stack reference-map configuration");
            }
            if (bytes.length != 0 && (bytes.length < 2 || bytes[0] != 0 || bytes[1] != 0)) {
                throw malformedRuntimeCodeInfo("stack reference maps must start with the empty map");
            }
            amd64LIR = layout.architecture() == TargetArchitecture.AMD64 && layout.lirBackend();
            aarch64LIR = layout.architecture() == TargetArchitecture.AARCH64 && layout.lirBackend();
            preservesBasePointer = amd64LIR && layout.preserveFramePointer();
            uncompressedReferenceSize = layout.uncompressedReferenceSize();
            // The AMD64 prologue copies the return address after the local save slot when chaining frames.
            saveAreaSize = preservesBasePointer ? 2 * uncompressedReferenceSize : uncompressedReferenceSize;
            this.bytes = bytes;
            while (position < bytes.length) {
                long mapIndex = position;
                slotsByMapIndex.put(mapIndex, scanMap(layout.referenceSize()));
            }
        }

        private TreeMap<Long, Long> scanMap(int referenceSize) {
            // Keep ordinary runs as ranges, even when a short encoding denotes many slots.
            TreeMap<Long, Long> slots = new TreeMap<>();
            long offset = 0;
            boolean first = true;
            while (true) {
                int gap = readSignedInt();
                int signedCount = readSignedInt();
                if (CodeReferenceMapFormat.isEndOfMap(gap, signedCount)) {
                    return slots;
                }
                boolean derived = CodeReferenceMapFormat.isDerivedRun(first, gap);
                long count = CodeReferenceMapFormat.referenceCount(signedCount);
                int size = CodeReferenceMapFormat.isCompressed(signedCount) ? referenceSize : uncompressedReferenceSize;
                if (count > Integer.MAX_VALUE) {
                    throw malformedRuntimeCodeInfo("stack reference-map count overflows");
                }
                // The encoder emits an empty (-1, 0) prefix so a following negative gap can mark a derived run.
                if (count == 0 && !(first && gap == -1)) {
                    throw malformedRuntimeCodeInfo("invalid empty stack reference-map run");
                }
                offset += CodeReferenceMapFormat.gapSize(gap, derived);
                checkOffset(offset);
                if (derived) {
                    if (offset % size != 0) {
                        throw malformedRuntimeCodeInfo("derived stack reference base is not aligned to its slot size");
                    }
                    if (count > bytes.length - position) {
                        throw malformedRuntimeCodeInfo("truncated derived stack references");
                    }
                    for (long i = 0; i < count; i++) {
                        int delta = readSignedInt();
                        if (delta == 0) {
                            throw malformedRuntimeCodeInfo("derived stack reference aliases its base");
                        }
                        long derivedOffset = offset + (long) delta * size;
                        checkOffset(derivedOffset);
                        recordSlots(slots, derivedOffset, derivedOffset + size);
                    }
                    recordSlots(slots, offset, offset + size);
                    offset += size;
                } else if (count != 0) {
                    recordSlots(slots, offset, offset + count * size);
                    offset += count * size;
                }
                checkOffset(offset);
                first = false;
            }
        }

        private static void recordSlots(TreeMap<Long, Long> slots, long start, long end) {
            if (overlaps(slots, start, end)) {
                throw malformedRuntimeCodeInfo("overlapping stack reference slots");
            }
            slots.put(start, end);
        }

        private static boolean overlaps(TreeMap<Long, Long> slots, long start, long end) {
            // Stored ranges are disjoint and half-open. If the last range starting before end
            // ends at or before start, every earlier range does too.
            var preceding = slots.lowerEntry(end);
            return preceding != null && preceding.getValue() > start;
        }

        void validateUse(long mapIndex, int saveAreaOffset, int frameSizeEncoding) {
            var slots = slotsByMapIndex.get(mapIndex);
            if (slots == null) {
                throw malformedRuntimeCodeInfo("stack reference-map index does not name a map start");
            }
            if (saveAreaOffset != CodeInfoQueryResult.NO_FRAME_POINTER_SAVE_AREA_OFFSET && overlaps(slots, saveAreaOffset, (long) saveAreaOffset + saveAreaSize)) {
                throw malformedRuntimeCodeInfo("stack reference overlaps the frame-pointer save area");
            }
            int frameHeaderSize = 0;
            if (amd64LIR) {
                boolean hasSavedBasePointer = preservesBasePointer || CodeInfoQueryResult.isEntryPoint(frameSizeEncoding) || CodeInfoQueryResult.hasCalleeSavedRegisters(frameSizeEncoding);
                frameHeaderSize = uncompressedReferenceSize + (hasSavedBasePointer ? uncompressedReferenceSize : 0);
            } else if (aarch64LIR) {
                frameHeaderSize = 2 * uncompressedReferenceSize;
            }
            long frameSize = CodeInfoDecoder.decodeTotalFrameSize(frameSizeEncoding);
            if (frameHeaderSize != 0 && overlaps(slots, frameSize - frameHeaderSize, frameSize)) {
                throw malformedRuntimeCodeInfo("stack reference overlaps the frame header");
            }
        }

        private static void checkOffset(long offset) {
            if (offset < Integer.MIN_VALUE || offset > Integer.MAX_VALUE) {
                throw malformedRuntimeCodeInfo("stack reference-map offset overflows");
            }
        }

        private int readSignedInt() {
            long value = 0;
            int shift = 0;
            while (true) {
                int next = checkedGetU1(bytes, position++, "stack reference map");
                value += (long) next << shift;
                /* Encoder offsets and counts are ints; reject overflow before sign decoding. */
                if (value > 0xffff_ffffL) {
                    throw malformedRuntimeCodeInfo("stack reference-map integer overflows");
                }
                if (next < UnsafeArrayTypeWriter.NUM_LOW_CODES) {
                    return (int) CodeReferenceMapFormat.decodeSign(value);
                }
                shift += (int) UnsafeArrayTypeWriter.HIGH_WORD_SHIFT;
                if (shift > 30) {
                    throw malformedRuntimeCodeInfo("stack reference-map integer is too long");
                }
            }
        }
    }

    private static int checkedLoadEntryFlags(byte[] encodings, int entryOffset) {
        int firstByte = checkedGetU1(encodings, entryOffset, "CodeInfo entry stream");
        if (!CodeInfoFormat.isExtendedEntryMarker(firstByte)) {
            return firstByte;
        }
        int basicEntryFlags = checkedGetU1(encodings, (long) entryOffset + CodeInfoFormat.EXTENDED_ENTRY_BASIC_FLAGS_OFFSET, "CodeInfo entry stream");
        int entryFlags = CodeInfoFormat.decodeExtendedEntryFlags(firstByte, basicEntryFlags);
        if (!CodeInfoFormat.isRuntimeEntry(entryFlags)) {
            throw malformedRuntimeCodeInfo("runtime code uses a final-image CodeInfo entry");
        }
        return entryFlags;
    }

    private static int checkedLoadFrameSizeEncoding(byte[] encodings, int entryOffset, int entryFlags) {
        long offset = CodeInfoFormat.offsetFS(entryOffset, entryFlags);
        return switch (CodeInfoFormat.extractFS(entryFlags)) {
            case CodeInfoFormat.FS_SIZE_S1 -> UnsafeArrayTypeReader.getS1(encodings, offset);
            case CodeInfoFormat.FS_SIZE_S2 -> UnsafeArrayTypeReader.getS2(encodings, offset, USE_UNALIGNED_READS);
            case CodeInfoFormat.FS_SIZE_S4 -> UnsafeArrayTypeReader.getS4(encodings, offset, USE_UNALIGNED_READS);
            default -> throw malformedRuntimeCodeInfo("invalid frame-size encoding");
        };
    }

    private static int checkedLoadExceptionOffset(byte[] encodings, int entryOffset, int entryFlags) {
        long offset = CodeInfoFormat.offsetEX(entryOffset, entryFlags);
        return switch (CodeInfoFormat.extractEX(entryFlags)) {
            case CodeInfoFormat.EX_OFFSET_S1 -> UnsafeArrayTypeReader.getS1(encodings, offset);
            case CodeInfoFormat.EX_OFFSET_S2 -> UnsafeArrayTypeReader.getS2(encodings, offset, USE_UNALIGNED_READS);
            case CodeInfoFormat.EX_OFFSET_S4 -> UnsafeArrayTypeReader.getS4(encodings, offset, USE_UNALIGNED_READS);
            default -> throw malformedRuntimeCodeInfo("invalid exception-handler encoding");
        };
    }

    private static int checkedGetU1(byte[] data, long offset, String tableName) {
        checkedRange(data, offset, Byte.BYTES, tableName);
        return UnsafeArrayTypeReader.getU1(data, offset);
    }

    private static long checkedGetU4(byte[] data, long offset, String tableName) {
        checkedRange(data, offset, Integer.BYTES, tableName);
        return UnsafeArrayTypeReader.getU4(data, offset, USE_UNALIGNED_READS);
    }

    private static void checkedRange(byte[] data, long offset, long size, String tableName) {
        if (offset < 0 || size < 0 || offset > data.length || size > data.length - offset) {
            throw malformedRuntimeCodeInfo(tableName + " is truncated");
        }
    }

    private static IllegalArgumentException malformedRuntimeCodeInfo(String reason) {
        return new IllegalArgumentException("Malformed runtime CodeInfo: " + reason);
    }
}
