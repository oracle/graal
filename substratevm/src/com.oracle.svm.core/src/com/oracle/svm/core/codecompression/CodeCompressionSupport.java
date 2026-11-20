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
package com.oracle.svm.core.codecompression;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import java.util.Arrays;
import java.util.function.Consumer;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.guest.staging.core.heap.UnknownObjectField;
import com.oracle.svm.guest.staging.core.heap.UnknownPrimitiveField;
import com.oracle.svm.shared.singletons.MultiLayeredImageSingleton;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.DisallowLayered;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;

import jdk.graal.compiler.api.replacements.Fold;

/**
 * Stores build-time initialized information describing the compressed code-and-data layout and the
 * state needed for runtime decompression and installation.
 */
@SingletonTraits(access = AllAccess.class, layeredCallbacks = NoLayeredCallbacks.class, other = DisallowLayered.class)
public final class CodeCompressionSupport {

    private static final int UNINITIALIZED_VALUE_MARKER = -1;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.AfterHeapLayout.class) //
    private int runtimeDecompressedCodeBufferSize = UNINITIALIZED_VALUE_MARKER;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.AfterHeapLayout.class) //
    private int runtimeDecompressedDataOffset = UNINITIALIZED_VALUE_MARKER;

    /** Page-padded size controls compression, commitment, and protection. */
    @UnknownPrimitiveField(availability = BuildPhaseProvider.AfterHeapLayout.class) //
    private int decompressedDataSize = UNINITIALIZED_VALUE_MARKER;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.AfterHeapLayout.class) //
    private int totalDecompressedSize = UNINITIALIZED_VALUE_MARKER;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.AfterHeapLayout.class) //
    private int totalCompressedSize = UNINITIALIZED_VALUE_MARKER;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.AfterHeapLayout.class) //
    private int compressedDataOffset = UNINITIALIZED_VALUE_MARKER;

    /**
     * Maps the GOT entry index of a method to the index of the cluster containing that method.
     */
    @UnknownObjectField(availability = BuildPhaseProvider.AfterCompilation.class) //
    private int[] gotEntryToClusterIndex;

    /**
     * Maps the index of a cluster to the cluster's offset in the compressed code section,
     * which is needed to locate the compressed bytes of a cluster for decompression.
     */
    @UnknownObjectField(availability = BuildPhaseProvider.AfterCompilation.class) //
    private int[] clusterCompressedSectionOffset;

    /**
     * The outer array is indexed by cluster, and
     * each inner array contains the GOT entries for that cluster's compressed methods.
     *
     * int[] gotEntries = clusterMethodGotEntries[clusterIndex];
     * gotEntries contains GOT indices (not offsets) of methods residing in cluster with index of {@code clusterIndex}.
     */
    @UnknownObjectField(availability = BuildPhaseProvider.AfterCompilation.class) //
    private int[][] clusterGOTEntries;

    /**
     * The outer array is indexed by cluster, and each inner array contains the
     * decompressed runtime-buffer-relative offsets of that cluster's methods.
     */
    @UnknownObjectField(availability = BuildPhaseProvider.AfterCompilation.class) //
    private int[][] clusterMethodRuntimeOffsets;

    private final ImageCompressedCodeInfo imageCompressedCodeInfo;

    @Fold
    public static CodeCompressionSupport singleton() {
        return ImageSingletons.lookup(CodeCompressionSupport.class);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public CodeCompressionSupport(ImageCompressedCodeInfo compressedCodeImageCodeInfo) {
        this.imageCompressedCodeInfo = compressedCodeImageCodeInfo;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void initialize(CompressedCodeRuntimeLayout layout) {
        assert gotEntryToClusterIndex == null;
        int pageSize = SubstrateOptions.getPageSize();
        gotEntryToClusterIndex = layout.gotEntryToClusterIndex();
        clusterGOTEntries = layout.clusterGOTEntries();
        clusterMethodRuntimeOffsets = layout.clusterMethodRuntimeOffsets();

        int clusterCount = clusterMethodRuntimeOffsets.length;
        clusterCompressedSectionOffset = new int[clusterCount];

        int runtimeCodeBufferSize = layout.runtimeDecompressedCodeBufferSize();
        for (int clusterIndex = 0; clusterIndex < clusterCount; clusterIndex++) {
            int runtimeOffset = clusterMethodRuntimeOffsets[clusterIndex][0];
            int nextRuntimeOffset = clusterIndex + 1 < clusterCount ? clusterMethodRuntimeOffsets[clusterIndex + 1][0] : runtimeCodeBufferSize;
            int runtimeSize = nextRuntimeOffset - runtimeOffset;
            assert runtimeOffset % pageSize == 0;
            assert runtimeSize > 0 && runtimeSize % pageSize == 0;
        }
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void finalizeMetadata(DecompressedCodeAndDataLayout decompressedLayout, CompressedBytes compressedBytes, Consumer<int[]> arraySnapshotUpdater) {
        assert totalCompressedSize == UNINITIALIZED_VALUE_MARKER;
        this.totalCompressedSize = compressedBytes.getSizeInBytes();
        this.runtimeDecompressedCodeBufferSize = decompressedLayout.runtimeDecompressedCodeBufferSize();
        this.runtimeDecompressedDataOffset = decompressedLayout.runtimeDecompressedDataOffset();
        this.decompressedDataSize = decompressedLayout.pageAlignedDecompressedDataSize();
        this.totalDecompressedSize = decompressedLayout.totalDecompressedSize();
        this.compressedDataOffset = compressedBytes.compressedDataOffset();
        /*
         * Keep the pre-allocated array object that is already in the image heap. Assigning a new
         * array after heap layout would leave the image-heap snapshot with the old zero-filled array.
         */
        int[] compressedClusterOffsets = compressedBytes.clusterCompressedOffsets();
        System.arraycopy(compressedClusterOffsets, 0, this.clusterCompressedSectionOffset, 0, compressedClusterOffsets.length);

        /*
         * The clusterCompressedSectionOffset array must exist before heap layout, so address resolution
         * can read the correct offset for the cluster it is decompressing, but its values are known only
         * after uncompressed code is compressed into code clusters. Compressing code into clusters can happen
         * only after it has been patched (image heap access, cglobal data access...), which requires a heap layout.
         * That's why we need to update the existing clusterCompressedSectionOffset snapshot values
         * here in the image heap, once we know the real offsets values.
         */
        arraySnapshotUpdater.accept(this.clusterCompressedSectionOffset);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public int getRuntimeDecompressedCodeBufferSize() {
        assert runtimeDecompressedCodeBufferSize != UNINITIALIZED_VALUE_MARKER;
        return runtimeDecompressedCodeBufferSize;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public int getRuntimeDecompressedDataOffset() {
        assert runtimeDecompressedDataOffset != UNINITIALIZED_VALUE_MARKER;
        return runtimeDecompressedDataOffset;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public int getDecompressedDataSize() {
        assert decompressedDataSize != UNINITIALIZED_VALUE_MARKER;
        return decompressedDataSize;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public int getTotalDecompressedSize() {
        assert totalDecompressedSize != UNINITIALIZED_VALUE_MARKER;
        return totalDecompressedSize;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int getCompressedDataOffset() {
        assert compressedDataOffset != UNINITIALIZED_VALUE_MARKER;
        return compressedDataOffset;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int getCompressedDataSize() {
        assert totalCompressedSize != UNINITIALIZED_VALUE_MARKER;
        assert compressedDataOffset != UNINITIALIZED_VALUE_MARKER;
        assert compressedDataOffset >= 0 && compressedDataOffset <= totalCompressedSize;
        return totalCompressedSize - compressedDataOffset;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    ImageCompressedCodeInfo getCompressedImageCodeInfo() {
        return imageCompressedCodeInfo;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    boolean isCompressed(int gotEntry) {
        return gotEntryToClusterIndex[gotEntry] != UNINITIALIZED_VALUE_MARKER;
    }

    /**
     * @return cluster index to which the method with a given {@code gotEntry} belongs to.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int getClusterIndex(int gotEntry) {
        assert gotEntryToClusterIndex[gotEntry] != UNINITIALIZED_VALUE_MARKER;
        return gotEntryToClusterIndex[gotEntry];
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int getClusterCompressedSectionOffset(int clusterIndex) {
        int offset = clusterCompressedSectionOffset[clusterIndex];
        assert offset != UNINITIALIZED_VALUE_MARKER;
        return offset;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int getClusterCompressedCodeSize(int clusterIndex) {
        int offset = clusterCompressedSectionOffset[clusterIndex];
        if (clusterIndex + 1 < clusterCompressedSectionOffset.length) {
            return clusterCompressedSectionOffset[clusterIndex + 1] - offset;
        }
        return compressedDataOffset - offset;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int getClusterRuntimeCodeOffset(int clusterIndex) {
        int offset = clusterMethodRuntimeOffsets[clusterIndex][0];
        assert offset != UNINITIALIZED_VALUE_MARKER;
        return offset;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int getClusterRuntimeCodeSize(int clusterIndex) {
        assert runtimeDecompressedCodeBufferSize != UNINITIALIZED_VALUE_MARKER;
        int offset = clusterMethodRuntimeOffsets[clusterIndex][0];
        assert offset != UNINITIALIZED_VALUE_MARKER;
        if (clusterIndex + 1 < clusterMethodRuntimeOffsets.length) {
            return clusterMethodRuntimeOffsets[clusterIndex + 1][0] - offset;
        }
        return runtimeDecompressedCodeBufferSize - offset;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int[] getClusterGOTEntries(int clusterIndex) {
        return clusterGOTEntries[clusterIndex];
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int[] getClusterMethodRuntimeOffsets(int clusterIndex) {
        return clusterMethodRuntimeOffsets[clusterIndex];
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static ImageCompressedCodeInfoStorage getCompressedImageCodeInfoStorage() {
        return MultiLayeredImageSingleton.getForLayer(ImageCompressedCodeInfoStorage.class, MultiLayeredImageSingleton.UNKNOWN_LAYER_NUMBER);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public int getClusterCount() {
        return clusterMethodRuntimeOffsets.length;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public record CompressedCodeRuntimeLayout(int[] gotEntryToClusterIndex, int runtimeDecompressedCodeBufferSize, int[][] clusterGOTEntries,
                    int[][] clusterMethodRuntimeOffsets) {
        public CompressedCodeRuntimeLayout {
            assert runtimeDecompressedCodeBufferSize >= 0;
            assert clusterGOTEntries.length == clusterMethodRuntimeOffsets.length;
            boolean[] seenGOTEntries = new boolean[gotEntryToClusterIndex.length];
            for (int i = 0; i < clusterGOTEntries.length; i++) {
                assert clusterGOTEntries[i] != null;
                assert clusterMethodRuntimeOffsets[i] != null;
                assert clusterGOTEntries[i].length > 0;
                assert clusterGOTEntries[i].length == clusterMethodRuntimeOffsets[i].length;
                int runtimeOffset = clusterMethodRuntimeOffsets[i][0];
                int nextRuntimeOffset = i + 1 < clusterMethodRuntimeOffsets.length ? clusterMethodRuntimeOffsets[i + 1][0] : runtimeDecompressedCodeBufferSize;
                assert i != 0 || runtimeOffset == 0;
                assert i == 0 || runtimeOffset > clusterMethodRuntimeOffsets[i - 1][0];
                assert runtimeOffset < nextRuntimeOffset;
                for (int methodIndex = 0; methodIndex < clusterMethodRuntimeOffsets[i].length; methodIndex++) {
                    int runtimeOffsetForMethod = clusterMethodRuntimeOffsets[i][methodIndex];
                    assert runtimeOffsetForMethod >= runtimeOffset && runtimeOffsetForMethod < nextRuntimeOffset;
                    int gotEntry = clusterGOTEntries[i][methodIndex];
                    assert gotEntry >= 0 && gotEntry < gotEntryToClusterIndex.length;
                    assert !seenGOTEntries[gotEntry];
                    seenGOTEntries[gotEntry] = true;
                    assert gotEntryToClusterIndex[gotEntry] == i;
                }
            }
            if (clusterMethodRuntimeOffsets.length == 0) {
                assert runtimeDecompressedCodeBufferSize == 0;
            }
        }

        public static CompressedCodeRuntimeLayout create(int gotEntryCount, int runtimeDecompressedCodeBufferSize, int[][] clusterIndexToGOTEntries,
                        int[][] clusterIndexToMethodRuntimeOffsets) {
            assert gotEntryCount >= 0;
            assert clusterIndexToGOTEntries.length == clusterIndexToMethodRuntimeOffsets.length;
            int[] gotCompressedMethodClusterIndex = new int[gotEntryCount];
            Arrays.fill(gotCompressedMethodClusterIndex, UNINITIALIZED_VALUE_MARKER);
            for (int clusterIndex = 0; clusterIndex < clusterIndexToGOTEntries.length; clusterIndex++) {
                int[] methodGotEntries = clusterIndexToGOTEntries[clusterIndex];
                assert methodGotEntries.length == clusterIndexToMethodRuntimeOffsets[clusterIndex].length;
                for (int methodIndex = 0; methodIndex < methodGotEntries.length; methodIndex++) {
                    int gotEntry = methodGotEntries[methodIndex];
                    assert gotEntry >= 0 && gotEntry < gotCompressedMethodClusterIndex.length;
                    assert gotCompressedMethodClusterIndex[gotEntry] == UNINITIALIZED_VALUE_MARKER;
                    gotCompressedMethodClusterIndex[gotEntry] = clusterIndex;
                }
            }
            return new CompressedCodeRuntimeLayout(gotCompressedMethodClusterIndex, runtimeDecompressedCodeBufferSize, clusterIndexToGOTEntries,
                            clusterIndexToMethodRuntimeOffsets);
        }
    }

}
