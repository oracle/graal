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

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.graalvm.collections.Pair;
import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.graal.pointsto.BigBang;
import com.oracle.objectfile.ObjectFile;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.codecompression.CodeCompressor;
import com.oracle.svm.core.codecompression.CompressedBytes;
import com.oracle.svm.core.codecompression.DecompressedCodeAndDataLayout;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.core.code.CodeInfoEncoder;
import com.oracle.svm.core.code.DynamicMethodAddressResolutionHeapSupport;
import com.oracle.svm.core.graal.code.SubstrateDataBuilder;
import com.oracle.svm.core.graal.nodes.TLABObjectHeaderConstant;
import com.oracle.svm.core.codecompression.CodeCompressionSupport.CompressedCodeRuntimeLayout;
import com.oracle.svm.hosted.DeadlockWatchdog;
import com.oracle.svm.hosted.code.CodeSectionLayouter;
import com.oracle.svm.hosted.code.HostedPatcher;
import com.oracle.svm.hosted.image.LIRNativeImageCodeCache;
import com.oracle.svm.hosted.image.NativeImage;
import com.oracle.svm.hosted.image.NativeImageHeap;
import com.oracle.svm.hosted.image.NativeImageHeapWriter;
import com.oracle.svm.hosted.image.RelocatableBuffer;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.pltgot.GOTEntryAllocator;
import com.oracle.svm.jvmci.shared.meta.SharedMethod;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.code.DataSection;
import jdk.graal.compiler.core.common.CompressEncoding;
import jdk.graal.compiler.core.common.type.CompressibleConstant;
import jdk.graal.compiler.debug.DebugContext;
import jdk.vm.ci.code.site.Call;
import jdk.vm.ci.code.site.DataPatch;
import jdk.vm.ci.code.site.DataSectionReference;
import jdk.vm.ci.code.site.Infopoint;
import jdk.vm.ci.meta.Constant;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.VMConstant;

/**
 * Enables special handling of compressed compilations when
 * {@link CodeCompressionOptions#isCodeCompressionEnabled()} is true, by partitioning compilations
 * into regular and compressed. Regular compilations are ordered by whatever
 * {@link CodeSectionLayouter} is in place, while the compressed compilations are grouped by
 * {@link CodeClusteringStrategy} using a separate {@link CodeSectionLayouter}. For more details see
 * {@link CodeCompressionFeature}.
 */
public final class LIRNativeImageCodeCacheWithCompression extends LIRNativeImageCodeCache {
    private final CompressEncoding compressEncoding;
    private List<Pair<HostedMethod, CompilationResult>> orderedRegularCompilations;
    private DataSection compressedDataSection = new DataSection();
    private final CompressedCodeReferencesHandler referenceHandler = new CompressedCodeReferencesHandler();
    private final CompressedCodeBufferBuilder compressedCodeBufferBuilder;
    private CodeClusters codeClusters;

    private DecompressedCodeAndDataLayout decompressedCodeAndDataLayout;

    /**
     * Page alignment between clusters can leave gaps larger than {@link CodeInfoEncoder}'s
     * 256-byte index interval. methodSpanSize includes the gap up to the next method,
     * so the encoder writes correct index defaults, account the right padding.
     */
    private Map<HostedMethod, Integer> methodSpanSize;

    public LIRNativeImageCodeCacheWithCompression(Map<HostedMethod, CompilationResult> compilations, NativeImageHeap imageHeap) {
        super(compilations, imageHeap);
        compressedCodeBufferBuilder = new CompressedCodeBufferBuilder(imageHeap);
        compressEncoding = ImageSingletons.lookup(CompressEncoding.class);
    }

    public boolean hasObjectData(CompilationResult compilation) {
        VMError.guarantee(compressedDataSection != null, "Compressed data section has been released.");
        for (DataPatch patch : compilation.getDataPatches()) {
            if (patch.reference instanceof DataSectionReference reference) {
                for (DataSection.Data data : compressedDataSection) {
                    if (data.getReference() == reference && data instanceof SubstrateDataBuilder.ObjectData) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    protected List<Pair<HostedMethod, CompilationResult>> layoutCompilations() {
        CodeCompressionMethodSelection methodSelection = CodeCompressionMethodSelection.singleton();
        /*
         * Candidates are chosen before compilation so calls to and from them can be routed
         * through PLT/GOT during lowering. Once the final CompilationResult exists, method selection seals the
         * subset that can actually be emitted into .svm_zcode.
         */
        Map<HostedMethod, CompilationResult> compressedCompilationsMap = methodSelection.finalizeCompressedMethods(compilationsMap);
        Map<HostedMethod, CompilationResult> regularCompilationsMap = new HashMap<>(compilationsMap);
        compressedCompilationsMap.keySet().forEach(regularCompilationsMap::remove);
        assert verifyCompressedCompilations(compressedCompilationsMap);

        orderedRegularCompilations = doLayoutCompilations(regularCompilationsMap, ImageSingletons.lookup(CodeSectionLayouter.class), getInvalidCodeAddressHandler(imageHeap.hMetaAccess));
        assert regularCompilationsMap.size() == orderedRegularCompilations.size();
        CodeClusteringStrategy clusteringStrategy = getCodeClusteringStrategy();
        codeClusters = clusteringStrategy.createCodeClusters(compressedCompilationsMap);
        List<Pair<HostedMethod, CompilationResult>> orderedCompressedCompilations = codeClusters.getOrderedCompilations();
        assert compressedCompilationsMap.size() == orderedCompressedCompilations.size();

        List<Pair<HostedMethod, CompilationResult>> allCompilations = new ArrayList<>(orderedRegularCompilations);
        allCompilations.addAll(orderedCompressedCompilations);
        assert allCompilations.size() == compilationsMap.size();
        return allCompilations;
    }

    private static CodeClusteringStrategy getCodeClusteringStrategy() {
        return ImageSingletons.lookup(CodeClusteringStrategy.class);
    }

    @Override
    public void layoutMethods(DebugContext debug, BigBang bb) {
        super.layoutMethods(debug, bb);
        initializeClusteredMethodCodeGapSizes();
        initializeClustersRuntimeOffset();
        decompressedCodeAndDataLayout = DecompressedCodeAndDataLayout.create(codeClusters.getRuntimeDecompressedCodeBufferSize(),
                        compressedDataSection.getSectionSize(), SubstrateOptions.getPageSize());
    }

    /**
     * Sets each method's code-info range after code offsets are final.
     *
     * Normal method alignment leaves small gaps, usually 16 or 32 bytes. Page alignment
     * between clusters can leave gaps large enough to skip a 256-byte index boundary
     * in {@link CodeInfoEncoder}. Extend each method's range to the next method's
     * offset so the encoder fills in index defaults for the gap.
     */

    private void initializeClusteredMethodCodeGapSizes() {
        methodSpanSize = new HashMap<>();
        List<Pair<HostedMethod, CompilationResult>> compilations = getOrderedCompilations();
        for (int i = 0; i < compilations.size(); i++) {
            HostedMethod method = compilations.get(i).getLeft();
            int methodStart = method.getCodeAddressOffset();
            int codeInfoEnd = addOffset(methodStart, codeSizeFor(method));
            if (i + 1 < compilations.size()) {
                codeInfoEnd = Math.max(codeInfoEnd, compilations.get(i + 1).getLeft().getCodeAddressOffset());
            }
            methodSpanSize.put(method, codeInfoEnd - methodStart);
        }
    }

    /**
     * Converts final logical compressed-method offsets into runtime cluster ranges. Decompressed
     * code starts at the first compressed method, so cluster offsets are stored relative to that
     * method and remain page aligned.
     */
    private void initializeClustersRuntimeOffset() {
        if (!hasCompressedCompilations()) {
            return;
        }
        codeClusters.initializeRuntimeLayout();
    }

    @Override
    public void purge() {
        super.purge();
        orderedRegularCompilations = null;
        codeClusters = null;
        methodSpanSize = null;
        referenceHandler.clear();
    }

    @Override
    public void patchAndWriteCode(DebugContext debug, RelocatableBuffer buffer, ObjectFile objectFile, boolean releaseCodeEmissionState) {
        /*
         * Compilations for compression are patched and written differently from non-compressed
         * compilations, so we only handle non-compressed compilations here. Compressed compilations retain
         * their bytes and patch metadata until the .svm_zcode section is emitted.
         */
        super.patchAndWriteCode(debug, buffer, getOrderedRegularCompilations(), releaseCodeEmissionState);
    }

    @Override
    public List<Pair<HostedMethod, CompilationResult>> getCodeAreaCompilations() {
        return getOrderedRegularCompilations();
    }

    @Override
    public void layoutConstants() {
        VMError.guarantee(BuildPhaseProvider.isCompileQueueFinished(), "Constant layout requires a finished compile queue.");
        List<Pair<HostedMethod, CompilationResult>> deterministicCompilations = getDeterministicCompilationUnitOrderForConstantLayout();
        assert verifyDataSectionOwnership(deterministicCompilations);
        collectConstants(deterministicCompilations, (method, compilation) -> {
            DataSection destination = CodeCompressionMethodSelection.singleton().isCompressed(method) ? compressedDataSection : dataSection;
            destination.addAll(compilation.getDataSection());
        });
        closeDataSection(dataSection);
        closeDataSection(compressedDataSection);
    }

    private static boolean verifyDataSectionOwnership(List<Pair<HostedMethod, CompilationResult>> compilations) {
        Map<DataSectionReference, CompilationResult> owners = new IdentityHashMap<>();
        for (var pair : compilations) {
            CompilationResult compilation = pair.getRight();
            for (DataSection.Data data : compilation.getDataSection()) {
                DataSectionReference reference = data.getReference();
                assert reference != null;
                assert owners.put(reference, compilation) == null : "Data section item belongs to multiple compilations: " + compilation;
            }
        }
        for (var pair : compilations) {
            CompilationResult compilation = pair.getRight();
            for (DataPatch patch : compilation.getDataPatches()) {
                if (patch.reference instanceof DataSectionReference reference) {
                    assert owners.get(reference) == compilation : "Data section patch refers outside its compilation: " + compilation;
                }
            }
        }
        return true;
    }

    @Override
    public Map<Constant, Object> initAndGetEmbeddedConstants() {
        Map<Constant, Object> constants = super.initAndGetEmbeddedConstants();
        collectDataSectionConstants(compressedDataSection, constants, imageHeap.reasonSupport.dataSection());
        return constants;
    }

    @Override
    protected void encodeMethod(CodeInfoEncoder codeInfoEncoder, Pair<HostedMethod, CompilationResult> pair) {
        assert methodSpanSize != null : "Code-info sizes are not initialized.";
        HostedMethod method = pair.getLeft();
        Integer methodCodeSpan = methodSpanSize.get(method);
        assert methodCodeSpan != null : String.format("Code-info sizes are not initialized for %s", method.format("%H.%n(%p)"));
        codeInfoEncoder.addMethod(method, pair.getRight(), method.getCodeAddressOffset(), methodCodeSpan);
    }

    CompressedBytes compressCodeAndData() {
        assert BuildPhaseProvider.isHeapLayoutFinished() : "Preparing methods for compression requires image heap layout.";
        if (!hasCompressedCompilations()) {
            return new CompressedBytes(new byte[0], new int[0], 0);
        }
        RelocatableBuffer buffer = new RelocatableBuffer(getDecompressedCodeAndDataLayout().totalDecompressedSize(), SubstrateTarget.getArchitecture().getByteOrder());
        prepareMethodsForCompression(buffer);
        return compressCodeAndData(buffer);
    }

    private CompressedBytes compressCodeAndData(RelocatableBuffer buffer) {
        CodeClusters clusters = getCompressedCodeClusters();
        byte[] uncompressedBuffer = buffer.getBackingArray();
        CodeCompressor compressor = CodeCompressor.singleton();
        ByteArrayOutputStream compressedStreams = new ByteArrayOutputStream();
        int[] clusterCompressedOffsets = new int[clusters.getNumberOfClusters()];
        for (int i = 0; i < clusters.getNumberOfClusters(); i++) {
            CodeClusters.Cluster cluster = clusters.get(i);
            clusterCompressedOffsets[i] = compressedStreams.size();
            compressedStreams.writeBytes(compressor.compress(uncompressedBuffer, cluster.getRuntimeOffset(), cluster.getRuntimeSize()));
        }
        int compressedDataOffset = compressedStreams.size();
        DecompressedCodeAndDataLayout layout = getDecompressedCodeAndDataLayout();
        int decompressedDataSizeWithPadding = layout.pageAlignedDecompressedDataSize();
        if (decompressedDataSizeWithPadding != 0) {
            compressedStreams.writeBytes(compressor.compress(uncompressedBuffer, getDecompressedCodeAndDataLayout().runtimeDecompressedDataOffset(), decompressedDataSizeWithPadding));
        }
        return new CompressedBytes(compressedStreams.toByteArray(), clusterCompressedOffsets, compressedDataOffset);
    }

    DecompressedCodeAndDataLayout getDecompressedCodeAndDataLayout() {
        assert decompressedCodeAndDataLayout != null;
        return decompressedCodeAndDataLayout;
    }

    void clearCompressedCodeEmissionState() {
        clearCodeEmissionState(getOrderedCompressedCompilations());
    }

    CompressedCodeRuntimeLayout computeCompressedCodeRuntimeLayout(GOTEntryAllocator gotEntryAllocator) {
        assert codeClusters != null : "Compressed-code clusters are only available after code layout.";
        int clusterCount = codeClusters.getNumberOfClusters();
        int pageSize = SubstrateOptions.getPageSize();
        int[][] clusterMethodGOTEntries = new int[clusterCount][];
        int[][] clusterMethodRuntimeOffsets = new int[clusterCount][];

        for (int clusterIndex = 0; clusterIndex < clusterCount; clusterIndex++) {
            CodeClusters.Cluster cluster = codeClusters.get(clusterIndex);
            assert cluster.hasRuntimeLayout() : "Compressed-code cluster runtime layout was not initialized.";
            assert !cluster.getMethods().isEmpty() : "Compressed-code cluster must contain at least one method";
            int methodCount = cluster.getMethods().size();
            int runtimeOffset = cluster.getRuntimeOffset();
            int runtimeSize = cluster.getRuntimeSize();
            assert runtimeOffset % pageSize == 0 : "Compressed-code cluster runtime offset must be page-aligned";
            assert runtimeSize > 0 && runtimeSize % pageSize == 0 : "Compressed-code cluster runtime size must be a positive page multiple";

            clusterMethodGOTEntries[clusterIndex] = new int[methodCount];
            clusterMethodRuntimeOffsets[clusterIndex] = new int[methodCount];
            int methodIndex = 0;
            for (Pair<HostedMethod, CompilationResult> compressedCompilation : cluster.getMethods()) {
                HostedMethod method = compressedCompilation.getLeft();
                int gotEntry = gotEntryAllocator.queryGOTEntry(method);
                assert gotEntry != GOTEntryAllocator.GOT_NO_ENTRY;
                int methodRuntimeOffset = codeClusters.getRuntimeDecompressedMethodCodeOffset(method.getCodeAddressOffset());
                assert methodRuntimeOffset >= runtimeOffset && methodRuntimeOffset < runtimeOffset + runtimeSize : method.format("%H.%n(%p)");
                assert methodIndex != 0 || methodRuntimeOffset == runtimeOffset : "First compressed method must start at the cluster runtime offset.";
                clusterMethodGOTEntries[clusterIndex][methodIndex] = gotEntry;
                clusterMethodRuntimeOffsets[clusterIndex][methodIndex] = methodRuntimeOffset;
                methodIndex++;
            }
            assert methodIndex == methodCount : "Compressed method runtime layout count mismatch.";
        }

        return CompressedCodeRuntimeLayout.create(gotEntryAllocator.getGOT().length, codeClusters.getRuntimeDecompressedCodeBufferSize(), clusterMethodGOTEntries,
                        clusterMethodRuntimeOffsets);
    }

    @Override
    protected void processDataPatch(RelocatableBuffer codeBuffer, HostedMethod method, CompilationResult compilation, DataPatch dataPatch, HostedPatcher patcher) {
        /*
         * Compressed methods use the separate data section. Indirect CGlobalData loads also remain
         * in candidates rejected after compilation, so referenceHandler processes both groups.
         * It patches base-relative instruction offsets and records external symbol slots for relocation.
         * Thus, symbolReferencesInCompressedCode also includes slots referenced by rejected candidates.
         */
        if (CodeCompressionMethodSelection.singleton().isCompressed(method) && dataPatch.reference instanceof DataSectionReference reference) {
            patchCompressedDataSectionReference(method, compilation, dataPatch, reference, patcher);
        } else if (!referenceHandler.processDataPatch(compilation, dataPatch, patcher)) {
            super.processDataPatch(codeBuffer, method, compilation, dataPatch, patcher);
        }
    }

    private void patchCompressedDataSectionReference(HostedMethod method, CompilationResult compilation, DataPatch dataPatch, DataSectionReference reference, HostedPatcher patcher) {
        int methodRuntimeOffset = codeClusters.getRuntimeDecompressedMethodCodeOffset(method.getCodeAddressOffset());
        long targetOffset = (long) getDecompressedCodeAndDataLayout().runtimeDecompressedDataOffset() + reference.getOffset();
        long patchSiteOffset = (long) methodRuntimeOffset + dataPatch.pcOffset;
        long displacement = targetOffset - patchSiteOffset;
        VMError.guarantee(reference.getOffset() >= 0 && reference.getOffset() < getDecompressedCodeAndDataLayout().decompressedDataSize(),
                        "Compressed data reference is outside the shared data: method=%s referenceOffset=%,d dataSize=%,d",
                        method.format("%H.%n(%p)"), reference.getOffset(), getDecompressedCodeAndDataLayout().decompressedDataSize());
        patcher.patch(methodRuntimeOffset, (int) displacement, compilation.getTargetCode());
    }

    /**
     * <pre>
     * Prepares code and data for compression. Patching must be done before compression because we
     * can't patch compressed code. Before compressing methods, we patch:
     * 1) Data-section PC-relative accesses: the data section is installed at a known, page-aligned
     * offset from the start of the decompressed code buffer. Patch the displacement from each access
     * to its target.
     *
     * 2) CGlobalData offsets: generated code loads the CGlobalData base address from the image heap.
     * Patch the offset added to that base to address the data or its symbol-reference slot. For a
     * symbol reference, generated code loads the target address from that slot.
     *
     * 3) Method references: method-reference constants redirected through PLT/GOT are emitted with
     * placeholder instruction immediates. Patch these with the target PLT stub's offset from the
     * image code base. Generated code adds the code-base register when an absolute method pointer
     * is needed; method-offset values are not changed.
     *
     * 4) Object constants: patch image-heap offsets in compilation code.
     * Write embedded object references in the data section using heap-relative encoding.
     * </pre>
     */
    private void prepareMethodsForCompression(RelocatableBuffer codeBuffer) {
        patchCode(DebugContext.forCurrentThread(), codeBuffer);
        compressedCodeBufferBuilder.build(codeBuffer, codeClusters);
        codeBuffer.getByteBuffer().position(getDecompressedCodeAndDataLayout().runtimeDecompressedDataOffset());
        compressedDataSection.buildDataSection(codeBuffer.getByteBuffer(), (position, constant) -> patchEmbeddedConstant(codeBuffer, position, constant));
    }

    private void patchCode(DebugContext debug, RelocatableBuffer codeBuffer) {
        DeadlockWatchdog watchdog = DeadlockWatchdog.singleton();
        boolean dynamicMethodResolutionEnabled = DynamicMethodAddressResolutionHeapSupport.isEnabled();
        for (Pair<HostedMethod, CompilationResult> entry : getOrderedCompressedCompilations()) {
            watchdog.recordActivity();
            HostedMethod method = entry.getLeft();
            CompilationResult compilation = entry.getRight();
            patchMethodCode(debug, codeBuffer, method, compilation, dynamicMethodResolutionEnabled);
        }
    }

    void releaseCompressedDataSection() {
        compressedDataSection = null;
    }

    /* References in movable data must use heap-relative encoding. TLAB headers use the inherited writer. */
    private void patchEmbeddedConstant(RelocatableBuffer codeBuffer, int position, VMConstant constant) {
        if (constant instanceof TLABObjectHeaderConstant objectHeaderConstant) {
            writeTLABObjectHeader(codeBuffer, position, objectHeaderConstant);
            return;
        }
        VMError.guarantee(constant instanceof JavaConstant, "Unsupported embedded constant in compressed data: %s", constant);
        JavaConstant javaConstant = (JavaConstant) constant;
        VMError.guarantee(javaConstant.getJavaKind() == JavaKind.Object && javaConstant instanceof CompressibleConstant compressible && compressible.isCompressed(),
                        "Compressed data must contain a compressed object reference: %s", javaConstant);
        VMError.guarantee(compressEncoding.hasBase(), "Compressed compilation data requires heap-relative object references.");
        long heapOffset = imageHeap.getConstantInfo(javaConstant).getOffset();
        NativeImageHeapWriter.writeHeapRelativeReference(codeBuffer, position, heapOffset, compressEncoding);
    }

    void markRelocationsForCompressedCode(NativeImage image) {
        referenceHandler.markRelocations(image);
    }

    @Override
    public int getCodeAreaSize() {
        /*
         * Compressed methods are assigned synthetic codeAddressOffset values greater than those of the
         * non-compressed methods so build-time code-info encodings can describe one logical layout.
         * Their bytes are not emitted into non-compressed code section. The real method-code part of
         * non-compressed code area ends where the first compressed method would start; NativeImage
         * appends PLT stubs after this size when PLT/GOT is enabled.
         */
        if (!hasCompressedCompilations()) {
            return super.getCodeAreaSize();
        }
        var compressedCompilations = getOrderedCompressedCompilations();
        return compressedCompilations.getFirst().getLeft().getCodeAddressOffset();
    }

    List<Pair<HostedMethod, CompilationResult>> getOrderedCompressedCompilations() {
        return getCompressedCodeClusters().getOrderedCompilations();
    }

    boolean hasCompressedCompilations() {
        return !getOrderedCompressedCompilations().isEmpty();
    }

    int getRuntimeDecompressedCodeSize() {
        return getCompressedCodeClusters().getRuntimeDecompressedCodeEndOffset();
    }

    public CodeClusters getCompressedCodeClusters() {
        assert codeClusters != null : "Compressed-code clusters are only available after code layout.";
        return codeClusters;
    }

    public int getCompressedMethodClusterIndex(HostedMethod method) {
        assert codeClusters != null : "Compressed-code clusters are only available after code layout.";
        return codeClusters.getClusterIndex(method);
    }

    private List<Pair<HostedMethod, CompilationResult>> getOrderedRegularCompilations() {
        assert orderedRegularCompilations != null : "Ordered regular compilations are only available after code layout.";
        return orderedRegularCompilations;
    }

    private static boolean verifyCompressedCompilations(Map<HostedMethod, CompilationResult> compressedCompilationsMap) {
        /*
         * All calls from compressed methods must go through PLT/GOT. The runtime buffer's address is unknown at build time,
         * so we cannot calculate PC-relative call offsets from compressed methods to regular methods.
         * Calls to methods in another cluster also need PLT/GOT so the resolver can install that cluster before executing the
         * target method. Direct calls between methods in the same cluster are not supported yet.
         */
        StringBuilder directCallSites = new StringBuilder();
        for (var entry : compressedCompilationsMap.entrySet()) {
            HostedMethod caller = entry.getKey();
            CompilationResult compilation = entry.getValue();
            for (Infopoint infopoint : compilation.getInfopointsForCodeEmission()) {
                if (infopoint instanceof Call call && call.direct) {
                    assert call.target != null;
                    SharedMethod target = (SharedMethod) call.target;
                    directCallSites.append(String.format("Direct call in compressed method: %s -> %s%n",
                                    caller.format("%H.%n(%p)"), target.format("%H.%n(%p)")));
                }
            }
        }
        assert directCallSites.isEmpty() : String.format("Compressed methods must not contain direct calls:%n%s", directCallSites);
        return true;
    }

}
