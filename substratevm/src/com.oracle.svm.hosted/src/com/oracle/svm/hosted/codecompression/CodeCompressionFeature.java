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
package com.oracle.svm.hosted.codecompression;

import java.util.List;
import java.util.Set;

import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.codecompression.CompressedBytes;
import com.oracle.graal.pointsto.heap.ImageHeapPrimitiveArray;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.code.CodeInfoTable;
import com.oracle.svm.core.code.ImageCodeInfo;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.hosted.code.CodeSectionLayouter;
import com.oracle.svm.hosted.code.SortByMethodNameCodeSectionLayouter;
import com.oracle.svm.jvmci.shared.meta.SharedMethod;
import com.oracle.svm.core.pltgot.MethodAddressResolver;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.core.codecompression.CodeCompressionSupport;
import com.oracle.svm.core.codecompression.CodeCompressor;
import com.oracle.svm.core.codecompression.CodeDecompressor;
import com.oracle.svm.core.codecompression.CompressedCodeAddressResolver;
import com.oracle.svm.core.codecompression.GZipCodeCompressor;
import com.oracle.svm.core.codecompression.ImageCompressedCodeInfo;
import com.oracle.svm.core.codecompression.ImageCompressedCodeInfoStorage;
import com.oracle.svm.core.codecompression.ZLibCodeDecompressor;
import com.oracle.svm.hosted.FeatureImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeCompilationAccessImpl;
import com.oracle.svm.hosted.c.CGlobalDataFeature;
import com.oracle.svm.hosted.image.NativeImage;
import com.oracle.svm.hosted.image.NativeImageHeap;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.pltgot.HostedPLTGOTConfiguration;
import com.oracle.svm.hosted.pltgot.PLTGOTFeature;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.option.SubstrateOptionsParser;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;

import jdk.graal.compiler.code.CompilationResult;
import jdk.vm.ci.meta.JavaConstant;

/**
 * Code compression reduces image code size by storing selected methods in compressed form in the
 * image and installing their machine code lazily at run time, on demand.
 * <p>
 * Code compression uses {@link PLTGOTFeature} to enable dynamic address
 * resolution during runtime with added code decompression step.
 * When {@link CodeCompressionOptions#isCodeCompressionEnabled()} is true, a
 * {@link CompressionCandidatesSelector} selects compression candidates before compilation starts.
 * This early candidate set is needed because call lowering depends on whether a method may later
 * be compressed.
 * <p>
 * The final compressed set is decided after compilation because some unsupported constructs are
 * only visible in the {@link CompilationResult}. A candidate is rejected if its generated code still
 * contains method-reference relocations or another code construct that does not yet have
 * build-time patching support for compressed code. Rejected
 * candidates stay in the regular code area, together with methods that were never selected
 * as candidates. Candidates that don't contain unsupported code constructs
 * become compressed methods and are emitted into compressed section {@code .svm_zcode}.
 * ({@link CompressedCodeAddressResolver#COMPRESSED_CODE_SECTION_ADDR_SYMBOL_NAME}).
 * Methods are compressed and; decompressed and installed in groups called
 * clusters.
 * <p>
 * Before compilation, calls to or from compression candidates are routed through PLT/GOT
 * ({@link PLTGOTFeature}). During runtime, this indirection lets {@link MethodAddressResolver} install method's
 * code when execution reaches a call to a compressed-method. Once a cluster is installed, every subsequent call
 * to any method in that cluster doesn't trigger decompression, but is routed directly through the GOT table.
 *
 * <p>
 * Call-site behavior (Caller -> Callee):
 * <ol>
 * <li><b>Regular -> Compressed:</b> Calls go through PLT/GOT to install the callee's cluster on
 * first use.</li>
 * <li><b>Compressed -> Regular:</b> Also routed through PLT/GOT. Since compressed code cannot
 * contain relocations, addresses of required regular methods are stored in the GOT and read
 * directly without resolution.</li>
 * <li><b>Compressed -> Compressed:</b> Also routed through PLT/GOT. Direct calls inside a cluster
 * is subject to future work optimization.
 * Cross-cluster calls must use PLT/GOT because the target cluster might not yet be
 * installed.
 * </li>
 * </ol>
 *
 * On disk, the single {@code .svm_zcode} section contains independently compressed cluster streams
 * in the order produced from the ordered compressed compilations, followed by the shared
 * compilation-data stream. This data belongs to compressed methods; it is not general image data.
 * {@code z(C0)} denotes the compressed bytes for cluster {@code C0}; {@code z(D)} denotes the
 * compressed shared-data stream; and {@code m(C0, 1)} denotes method {@code 1} after cluster
 * {@code C0} has been decompressed into the runtime buffer. {@link CodeCompressionSupport} records
 * each cluster's offset in {@code .svm_zcode}, its page-aligned runtime-buffer offset and size,
 * and the GOT entries for the methods in the cluster.
 * <p>
 * During isolate creation, the runtime reserves one process-wide buffer for executable clusters and
 * shared data, and prepares executable CodeInfo in each isolate. On the first compressed call, it
 * installs the shared compilation data before publishing the target cluster's method addresses.
 * The installed data pages are read-only; installed code pages are executable. Later calls install
 * only their target cluster.
 * Cluster offsets in this buffer are derived from the logical code layout: the buffer can have a different absolute
 * address, but decompressed methods keep the same relative positions they had before compression.
 * Installing a cluster commits its runtime range, decompresses {@code z(Ci)} into that range,
 * changes the pages to executable, and updates the cluster's GOT entries to point at the
 * corresponding {@code m(Ci, *)} addresses. Other clusters are installed when one of their methods
 * is first resolved.
 *
 * In the example below we can see the layout of the runtime memory-mapped buffer for decompressed code
 * after C0 and C4 clusters have been installed. In the example, cluster C0 contains ten methods and cluster C4
 * contains six methods. The dots {@code ...} represent omitted methods for the sake of compactness,
 * the dashes {@code ---} represent memory that is reserved but not yet committed, {@code gap}
 * represents page-alignment padding, {@code D} is the read-only shared-data region, and
 * {@code m(Ci, k)} represents machine code for method {@code k} in cluster {@code Ci}.
 * <pre>
 *                                            Running process
 *      Image on disk         Before decompression       After decompression
 * +--------------------+    +--------------------+     +--------------------+
 * |      .text         |    |      .text         |     |      .text         |
 * |        R0          |    |        R0          |     |        R0          | <--- currentLayerCodeInfo#codeStart
 * |        R1          |    |        R1          |     |        R1          |
 * |       ...          |    |       ...          |     |       ...          |
 * |        Rn          |    |        Rn          |     |        Rn          |
 * |--------------------|    |--------------------|     |--------------------|   currentLayerCodeInfo#nextCodeInfo
 * |     .svm_heap      |    |     .svm_heap      |     |     .svm_heap      |                                   |
 * +--------------------+    +--------------------+     +--------------------+  +--------------------------------+
 * |    .svm_zcode      |                                                       |
 * |  z(C0)|z(C1)|z(Cm) |      Runtime memory mapped -> |--------------------|  +--> compressedCodeInfo
 * |      z(D)          |                               |      m(C0, 0)      | <---- compressedCodeInfo#codeStart
 * |--------------------|                               |      m(C0, 1)      |
 *                                                      |        ...         |
 *                                                      |      m(C0, 9)      |
 *                                                      |        ---         |
 *                                                      |        ---         |
 *                                                      |      m(C4, 0)      |
 *                                                      |      m(C4, 1)      |
 *                                                      |        ...         |
 *                                                      |      m(C4, 5)      |
 *                                                      |        ---         |
 *                                                      |      padding       |
 *                                                      |         D          | read-only
 *                                                      |--------------------|
 * </pre>
 *
 * Code compression requires special handling of code that contains dynamic linker relocations:
 * - for {@link com.oracle.svm.core.graal.code.CGlobalDataReference} handling see usages of {@link com.oracle.svm.core.c.CGlobalDataLoadPolicy} and {@link com.oracle.svm.core.graal.code.CGlobalDataIndirectReference}
 * - for {@link com.oracle.svm.core.meta.SubstrateMethodPointerConstant} and {@link com.oracle.svm.core.meta.SubstrateMethodOffsetConstant} see {@link CodeCompressionAddressResolverSupport}
 */
@AutomaticallyRegisteredFeature
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
public class CodeCompressionFeature implements InternalFeature {
    private CodeCompressionSupport codeCompressionSupport;
    private CodeCompressionMethodSelection methodSelection;
    private CodeCompressionAddressResolverSupport addressResolverSupport;
    private ImageCompressedCodeInfo compressedCodeImageCodeInfo;
    private LIRNativeImageCodeCacheWithCompression codeCache;
    private CompressedBytes compressedBytes;

    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return CodeCompressionOptions.isCodeCompressionEnabled();
    }

    @Override
    public List<Class<? extends Feature>> getRequiredFeatures() {
        return List.of(PLTGOTFeature.class, CGlobalDataFeature.class);
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        UserError.guarantee(CodeCompressionOptions.isPlatformSupported(), "%s is currently not supported on %s platform.",
                        SubstrateOptionsParser.commandArgument(CodeCompressionOptions.ConcealedOptions.EnableCodeCompression, "+"),
                        ImageSingletons.lookup(Platform.class).getOS());
        UserError.guarantee(!ImageLayerBuildingSupport.buildingImageLayer(), "%s is currently not supported with Layers. Please build a single layer image to use code compression.",
                        SubstrateOptionsParser.commandArgument(CodeCompressionOptions.ConcealedOptions.EnableCodeCompression, "+"));
        UserError.guarantee(ImageInfo.isExecutable(), "Code compression currently only supports executables.");
        UserError.guarantee(!SubstrateOptions.useLLVMBackend(), "%s is currently not supported with the LLVM backend, please use %s.",
                        SubstrateOptionsParser.commandArgument(CodeCompressionOptions.ConcealedOptions.EnableCodeCompression, "+"),
                        SubstrateOptionsParser.commandArgument(SubstrateOptions.CompilerBackend, "lir"));
        ImageSingletons.add(CodeCompressor.class, new GZipCodeCompressor());
        ImageSingletons.add(CodeDecompressor.class, new ZLibCodeDecompressor());
        compressedCodeImageCodeInfo = new ImageCompressedCodeInfo();
        codeCompressionSupport = new CodeCompressionSupport(compressedCodeImageCodeInfo);
        methodSelection = new CodeCompressionMethodSelection();
        ImageSingletons.add(CodeCompressionSupport.class, codeCompressionSupport);
        ImageSingletons.add(CodeCompressionMethodSelection.class, methodSelection);
        addressResolverSupport = new CodeCompressionAddressResolverSupport(methodSelection);
        HostedPLTGOTConfiguration.singleton().initializeMethodAddressResolutionSupport(addressResolverSupport);
    }

    @Override
    public void duringSetup(DuringSetupAccess access) {
        /*
         * We initialize ImageCompressedCodeInfoStorage here to make sure that the SizeOfSupport -
         * which ImageCompressedCodeInfoStorage needs - is initialized.
         */
        ImageSingletons.add(ImageCompressedCodeInfoStorage.class, new ImageCompressedCodeInfoStorage());

    }

    @Override
    public void afterAnalysis(AfterAnalysisAccess access) {
        if (!ImageSingletons.contains(CompressionCandidatesSelector.class)) {
            ImageSingletons.add(CompressionCandidatesSelector.class, createCompressionCandidatesSelector());
        }
        if (!ImageSingletons.contains(CodeClusteringStrategy.class)) {
            ImageSingletons.add(CodeClusteringStrategy.class, createCodeClusteringStrategy());
        }
    }

    protected CompressionCandidatesSelector createCompressionCandidatesSelector() {
        return new AllHostedMethodsCompressionCandidatesSelector();
    }

    protected CodeSectionLayouter createCompressedCodeSectionLayouter() {
        return new SortByMethodNameCodeSectionLayouter();
    }

    protected CodeClusteringStrategy createCodeClusteringStrategy() {
        return new RuntimeSizeCodeClusteringStrategy(createCompressedCodeSectionLayouter());
    }

    @Override
    public void beforeCompilation(BeforeCompilationAccess a) {
        BeforeCompilationAccessImpl access = (BeforeCompilationAccessImpl) a;
        /*
         * Select candidates after analysis populated the hosted universe, but before compilation
         * fixes PLT/GOT call lowering and backend code-shape decisions that depend on whether a
         * method might live in the compressed section.
         */
        var selector = CompressionCandidatesSelector.singleton();
        var compressionCandidates = selector.selectCandidates(access.getMetaAccess());
        methodSelection.initializeCandidates(compressionCandidates);
    }

    @Override
    public void afterCompilation(AfterCompilationAccess a) {
        var access = ((FeatureImpl.AfterCompilationAccessImpl) a);
        codeCache = (LIRNativeImageCodeCacheWithCompression) access.getCodeCache();

        if (codeCache.hasCompressedCompilations()) {
            var compressedOrderedCompilations = codeCache.getOrderedCompressedCompilations();
            compressedCodeImageCodeInfo.setSharedEncodingFrom(CodeInfoTable.getCurrentLayerImageCodeCache());
            ImageCodeInfo.HostedImageCodeInfo hCompressedInfo = compressedCodeImageCodeInfo.getHostedImageCodeInfo();
            HostedMethod firstCompressedMethod = compressedOrderedCompilations.getFirst().getLeft();
            hCompressedInfo.setCodeSize(Word.unsigned(codeCache.getRuntimeDecompressedCodeSize()));
            hCompressedInfo.setRelativeIPOffset(Word.unsigned(firstCompressedMethod.getCodeAddressOffset()));
            compressedCodeImageCodeInfo.registerAsImmutable(access);
        }

        /*
         * Mark GOT entries for direct initialization to methods that reside in the regular code
         * section.
         *
         * These are non-compressed methods that are called from compressed code and are thus called
         * indirectly through the GOT table. Since their offsets in the code section are known, the
         * corresponding entries can be initialized directly without invoking the runtime resolver.
         */
        var got = HostedPLTGOTConfiguration.singleton().getGOTEntryAllocator().getGOT();
        Set<SharedMethod> resolveDirectly = methodSelection.getRegularMethodsCalledThroughGOT(got);
        PLTGOTFeature.singleton().markForDirectGOTInitialization(resolveDirectly);
    }

    @Override
    public void beforeHeapLayout(BeforeHeapLayoutAccess access) {
        /*
         * Initialize the data needed for runtime code decompression and installation. Must be done
         * after compilation since we can't know the compressed code size in advance.
         */
        var gotEntryAllocator = HostedPLTGOTConfiguration.singleton().getGOTEntryAllocator();
        codeCompressionSupport.initialize(codeCache.computeCompressedCodeRuntimeLayout(gotEntryAllocator));
    }

    @Override
    public void afterHeapLayout(AfterHeapLayoutAccess access) {
        assert compressedBytes == null;
        var accessImpl = (FeatureImpl.AfterHeapLayoutAccessImpl) access;
        compressedBytes = codeCache.compressCodeAndData();
        codeCache.releaseCompressedDataSection();
        addressResolverSupport.setCompressedBytes(compressedBytes);
        codeCompressionSupport.finalizeMetadata(codeCache.getDecompressedCodeAndDataLayout(), compressedBytes, array -> updateImageHeapArraySnapshotValues(accessImpl.getHeap(), array));
    }

    private static void updateImageHeapArraySnapshotValues(NativeImageHeap imageHeap, int[] array) {
        if (array.length == 0) {
            return;
        }
        var objectInfo = imageHeap.getObjectInfo(array);
        assert objectInfo != null;
        ImageHeapPrimitiveArray imageHeapArray = (ImageHeapPrimitiveArray) objectInfo.getConstant();
        for (int i = 0; i < array.length; i++) {
            imageHeapArray.setElement(i, JavaConstant.forInt(array[i]));
        }
    }

    @Override
    public void beforeImageWrite(BeforeImageWriteAccess a) {
        var access = (FeatureImpl.BeforeImageWriteAccessImpl) a;
        var image = (NativeImage) access.getImage();
        codeCache.markRelocationsForCompressedCode(image);
        if (CodeCompressionOptions.isCodeCompressionReportEnabled()) {
            CodeCompressionReportGenerator.report(codeCache, codeCompressionSupport, compressedBytes);
        }
        if (!NativeImage.isCodeEmissionStateRequiredForImageWrite()) {
            /* Compressed bytes and relocation/report data have reached their final consumers. */
            codeCache.clearCompressedCodeEmissionState();
        }
    }
}
