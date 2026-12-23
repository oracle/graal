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
package com.oracle.svm.hosted.codecompression;

import java.nio.ByteBuffer;

import org.graalvm.collections.Pair;

import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.hosted.image.LIRNativeImageCodeCache;
import com.oracle.svm.hosted.image.NativeImage;
import com.oracle.svm.hosted.image.NativeImageHeap;
import com.oracle.svm.hosted.image.RelocatableBuffer;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.code.CompilationResult;
import jdk.vm.ci.aarch64.AArch64;
import jdk.vm.ci.code.Architecture;
import jdk.vm.ci.code.site.ConstantReference;

/**
 * Creates the byte stream that will be compressed into {@code .svm_zcode}.
 * <p>
 * The relocation entries in {@code buffer} come from {@code patchCode}. They are build-time
 * patch sites, not relocations to leave for the loader or runtime. After this step, runtime
 * installation only decompresses the bytes and makes the buffer executable.
 */
final class CompressedCodeBufferBuilder {
    private final NativeImageHeap imageHeap;

    CompressedCodeBufferBuilder(NativeImageHeap imageHeap) {
        this.imageHeap = imageHeap;
    }

    void build(RelocatableBuffer buffer, CodeClusters codeClusters) {
        assert !codeClusters.isEmpty();
        copyCompilationCodeBytes(buffer, codeClusters);
        resolveReferences(buffer, codeClusters);
    }

    private static void copyCompilationCodeBytes(RelocatableBuffer buffer, CodeClusters codeClusters) {
        ByteBuffer bb = buffer.getByteBuffer();
        int runtimeDecompressedCodeBufferSize = codeClusters.getRuntimeDecompressedCodeBufferSize();
        for (int i = 0; i < runtimeDecompressedCodeBufferSize; i++) {
            bb.put(i, LIRNativeImageCodeCache.CODE_FILLER_BYTE);
        }
        for (Pair<HostedMethod, CompilationResult> pair : codeClusters.getOrderedCompilations()) {
            HostedMethod currentMethod = pair.getLeft();
            CompilationResult compilationResult = pair.getRight();
            bb.position(codeClusters.getRuntimeDecompressedMethodCodeOffset(currentMethod.getCodeAddressOffset()));
            bb.put(compilationResult.getTargetCode(), 0, compilationResult.getTargetCodeSize());
        }
    }

    private void resolveReferences(RelocatableBuffer buffer, CodeClusters codeClusters) {
        Architecture arch = SubstrateTarget.getArchitecture();
        buffer.forEachRelocation((info, offset) -> {
            int relativeOffset = codeClusters.getRuntimeDecompressedMethodCodeOffset(offset);
            assert arch instanceof AArch64 || info.getRelocationSize() == 4 || info.getRelocationSize() == 8 : "AMD64 Data relocation size should be 4 or 8 bytes. Got size: " +
                            info.getRelocationSize();
            ConstantReference constantReference = guaranteeReferenceSupportedInCompressedCode(info);
            NativeImage.markConstantReference(buffer, relativeOffset, info, constantReference, arch, imageHeap);
        });
    }

    private static ConstantReference guaranteeReferenceSupportedInCompressedCode(RelocatableBuffer.Info info) {
        Object target = info.getTargetObject();
        String targetType = target.getClass().getName();
        VMError.guarantee(target instanceof ConstantReference, "%s type of reference is not currently supported in the compressed section", targetType);
        return (ConstantReference) target;
    }
}
