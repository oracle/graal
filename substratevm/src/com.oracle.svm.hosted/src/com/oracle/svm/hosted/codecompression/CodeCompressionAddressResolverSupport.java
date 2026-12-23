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

import com.oracle.objectfile.BasicProgbitsSectionImpl;
import com.oracle.objectfile.ObjectFile;
import com.oracle.objectfile.SectionName;
import com.oracle.svm.core.codecompression.CodeCompressionSupport;
import com.oracle.svm.core.codecompression.CompressedBytes;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.jvmci.shared.meta.SharedMethod;
import com.oracle.svm.core.pltgot.MethodAddressResolver;
import com.oracle.svm.core.codecompression.CompressedCodeAddressResolver;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.hosted.ProgressReporter;
import com.oracle.svm.hosted.image.AbstractImage;
import com.oracle.svm.hosted.pltgot.HostedPLTGOTConfiguration;
import com.oracle.svm.hosted.pltgot.MethodAddressResolutionSupport;

/**
 * Routes compression candidate calls through PLT/GOT and augments the object file with the compressed
 * code and data needed by {@link CodeCompressionFeature}.
 *
 * Method pointers (MP) and method offsets (MO) use the following routes. Offsets are relative to
 * {@code KnownIntrinsics.codeBase()}. The patched-offset route requires relative code pointers,
 * permission to rewrite the reference to PLT, and selection by the shared call policy. Either
 * the compilation root or the target must be an early compression candidate, and the target
 * must have a compatible PLT/GOT calling convention. Other references use ordinary
 * constant emission. A candidate with a surviving method-reference relocation is rejected from
 * compression.
 * Without relative code pointers, regular-to-compressed pointers use PLT-stub relocations.
 * Candidates rejected after lowering retain their patched PLT-stub offsets in regular code.
 * Regular targets with PLT entries can also yield stable PLT-stub addresses.
 *
 * <pre>
 * +--------------------------+---------------------------------+----------------------------------+------------------------------------+
 * | Case                     | Materialization                 | Pointer value                    | Invocation path                    |
 * +--------------------------+---------------------------------+----------------------------------+------------------------------------+
 * | regular->regular         | Inline MP relocation            | Regular target entry address,    | MP: jump indirectly to target.     |
 * |                          | (MO: method offset constant).   | or stable PLT-stub address       | (MO: reconstruct codeBase +        |
 * |                          |                                 | if the target has a PLT entry.   | offset and jump indirectly.)       |
 * |                          |                                 | (MO: address minus codeBase).    |                                    |
 * +--------------------------+---------------------------------+----------------------------------+------------------------------------+
 * | regular->compressed      | Build-time-patched PLT-stub     | Stable PLT-stub address,         | MP: enter PLT stub to reach        |
 * |                          | offset (MO: offset).            | including after resolution.      | compressed target. (MO:            |
 * |                          |                                 | (MO: stable PLT-stub offset).    | reconstruct codeBase + offset      |
 * |                          |                                 |                                  | first, then enter PLT stub.)       |
 * +--------------------------+---------------------------------+----------------------------------+------------------------------------+
 * | compressed->regular      | Build-time-patched PLT-stub     | Stable PLT-stub address.         | MP: enter PLT stub to reach        |
 * |                          | offset (MO: offset).            | (MO: stable PLT-stub offset).    | regular target. (MO: reconstruct   |
 * |                          |                                 |                                  | codeBase + offset first.)          |
 * +--------------------------+---------------------------------+----------------------------------+------------------------------------+
 * | compressed->compressed   | Build-time-patched PLT-stub     | Stable PLT-stub address,         | MP: enter PLT stub to reach        |
 * |                          | offset (MO: offset).            | including after resolution.      | compressed target. (MO:            |
 * |                          |                                 | (MO: stable PLT-stub offset).    | reconstruct codeBase + offset      |
 * |                          |                                 |                                  | first, then enter PLT stub.)       |
 * +--------------------------+---------------------------------+----------------------------------+------------------------------------+
 * </pre>
 */
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
class CodeCompressionAddressResolverSupport implements MethodAddressResolutionSupport {
    private final CodeCompressionMethodSelection methodSelection;
    private CompressedBytes compressedBytes;

    CodeCompressionAddressResolverSupport(CodeCompressionMethodSelection methodSelection) {
        this.methodSelection = methodSelection;
    }

    @Override
    public boolean shouldRewriteImageHeapRefViaPLTGOT(SharedMethod callee) {
        return !HostedPLTGOTConfiguration.conflictsWithPLTGOTCallingConvention(callee) && methodSelection.isCompressionCandidate(callee);
    }

    @Override
    public boolean shouldCallViaPLTGOT(SharedMethod compilationRoot, SharedMethod callee) {
        return !HostedPLTGOTConfiguration.conflictsWithPLTGOTCallingConvention(callee) &&
                        ((compilationRoot != null && methodSelection.isCompressionCandidate(compilationRoot)) || methodSelection.isCompressionCandidate(callee));
    }

    @Override
    public void augmentImage(AbstractImage abstractImage) {
        assert compressedBytes != null;
        ObjectFile imageObjectFile = abstractImage.getObjectFile();

        byte[] bytes = compressedBytes.bytes();
        CodeCompressionImageMetrics.from(this.compressedBytes, CodeCompressionSupport.singleton()).record(ProgressReporter.singleton());
        BasicProgbitsSectionImpl compressedCodeBufferImpl = new BasicProgbitsSectionImpl(bytes);
        SectionName svmCompressedCodeSectionName = new SectionName.ProgbitsSectionName(CompressedCodeAddressResolver.COMPRESSED_CODE_SECTION_ADDR_SYMBOL_NAME);
        ObjectFile.Section compressedCodeSection = imageObjectFile.newProgbitsSection(svmCompressedCodeSectionName.getFormatDependentName(imageObjectFile.getFormat()),
                        imageObjectFile.getPageSize(), false, false, compressedCodeBufferImpl);
        imageObjectFile.createDefinedSymbol(compressedCodeSection.getName(), compressedCodeSection, 0, 0, false, false, false);
        int wordSize = SubstrateTarget.getWordSize();
        boolean internalSymbolsAreGlobal = SubstrateOptions.InternalSymbolsAreGlobal.getValue();
        imageObjectFile.createDefinedSymbol(CompressedCodeAddressResolver.COMPRESSED_CODE_SECTION_BEGIN_SYMBOL_NAME, compressedCodeSection, 0, wordSize, false,
                        internalSymbolsAreGlobal, internalSymbolsAreGlobal);
        imageObjectFile.createDefinedSymbol(CompressedCodeAddressResolver.COMPRESSED_CODE_SECTION_END_SYMBOL_NAME, compressedCodeSection, bytes.length,
                        wordSize, false, internalSymbolsAreGlobal, internalSymbolsAreGlobal);
    }

    void setCompressedBytes(CompressedBytes compressedBytes) {
        assert this.compressedBytes == null;
        this.compressedBytes = compressedBytes;
    }

    @Override
    public MethodAddressResolver createMethodAddressResolver() {
        return new CompressedCodeAddressResolver();
    }
}
