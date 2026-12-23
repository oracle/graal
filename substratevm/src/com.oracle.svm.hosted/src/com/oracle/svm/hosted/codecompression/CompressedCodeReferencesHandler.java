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

import java.util.HashSet;
import java.util.Set;

import com.oracle.svm.core.graal.code.CGlobalDataIndirectReference;
import com.oracle.svm.core.graal.code.CGlobalDataInfo;
import com.oracle.svm.core.meta.SubstrateMethodRefConstant;
import com.oracle.svm.hosted.code.HostedPatcher;
import com.oracle.svm.hosted.image.NativeImage;

import jdk.graal.compiler.code.CompilationResult;
import jdk.vm.ci.code.site.ConstantReference;
import jdk.vm.ci.code.site.DataPatch;
import jdk.vm.ci.code.site.Reference;

final class CompressedCodeReferencesHandler {
    private final Set<CGlobalDataInfo> symbolReferencesInCompressedCode = new HashSet<>();

    /**
     * Returns the existing method-reference constant if {@code reference} contains a
     * {@link SubstrateMethodRefConstant} that forbids PLT rewriting, or {@code null} otherwise.
     */
    static SubstrateMethodRefConstant getNonRewriteableMethodRefConstant(Reference reference) {
        if (reference instanceof ConstantReference constantReference && constantReference.getConstant() instanceof SubstrateMethodRefConstant constant &&
                        !constant.getMethodRef().permitsRewriteToPLT()) {
            return constant;
        }
        return null;
    }

    boolean processDataPatch(CompilationResult compilation, DataPatch dataPatch, HostedPatcher patcher) {
        if (dataPatch.reference instanceof CGlobalDataIndirectReference ref) {
            if (ref.getDataInfo().isSymbolReference()) {
                symbolReferencesInCompressedCode.add(ref.getDataInfo());
            }
            patcher.patch(-1, -1, compilation.getTargetCode());
            return true;
        }
        return false;
    }

    void markRelocations(NativeImage image) {
        for (CGlobalDataInfo dataInfo : symbolReferencesInCompressedCode) {
            assert dataInfo.isSymbolReference();
            image.markCGlobalDataSymbolReferenceRelocation(dataInfo.getOffset(), dataInfo.getData().symbolName);
        }
    }

    void clear() {
        symbolReferencesInCompressedCode.clear();
    }
}
