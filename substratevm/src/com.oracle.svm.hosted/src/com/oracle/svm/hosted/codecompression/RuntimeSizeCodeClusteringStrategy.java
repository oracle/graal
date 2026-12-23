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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.graalvm.collections.Pair;

import com.oracle.svm.core.graal.code.SharedCompilationResult;
import com.oracle.svm.hosted.code.CodeSectionLayouter;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.common.NumUtil;

/**
 * Groups methods into clusters using {@link CodeCompressionOptions#getClusterUncompressedSize()} as a packing target. When the
 * next method would make a non-empty cluster exceed the target size, the current cluster is closed and
 * the method starts the next cluster. If the method alone reaches or exceeds the target, current empty
 * cluster becomes a one-method cluster whose runtime size includes page-alignment padding.
 */
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
final class RuntimeSizeCodeClusteringStrategy implements CodeClusteringStrategy {
    private final CodeSectionLayouter layouter;

    RuntimeSizeCodeClusteringStrategy(CodeSectionLayouter layouter) {
        this.layouter = layouter;
    }

    @Override
    public CodeClusters createCodeClusters(Map<HostedMethod, CompilationResult> compressedCompilationsMap) {
        List<Pair<HostedMethod, CompilationResult>> orderedCompilations = layout(compressedCompilationsMap);
        int clusterRuntimeSize = CodeCompressionOptions.getClusterUncompressedSize();
        if (clusterRuntimeSize == 0) {
            List<CodeClusters.Cluster> clusters = orderedCompilations.isEmpty() ? List.of() : List.of(new CodeClusters.Cluster(orderedCompilations));
            return CodeClusters.create(orderedCompilations, clusters);
        }
        List<CodeClusters.Cluster> clusters = new ArrayList<>();
        List<Pair<HostedMethod, CompilationResult>> currentClusterMethods = new ArrayList<>();
        int currentClusterSize = 0;
        for (Pair<HostedMethod, CompilationResult> method : orderedCompilations) {
            int combinedSize = appendCompilationSize(currentClusterSize, method);
            if (!currentClusterMethods.isEmpty() && combinedSize > clusterRuntimeSize) {
                clusters.add(new CodeClusters.Cluster(currentClusterMethods));
                currentClusterMethods = new ArrayList<>();
                currentClusterSize = 0;
            }

            currentClusterMethods.add(method);
            currentClusterSize = appendCompilationSize(currentClusterSize, method);
            if (currentClusterSize >= clusterRuntimeSize) {
                clusters.add(new CodeClusters.Cluster(currentClusterMethods));
                currentClusterMethods = new ArrayList<>();
                currentClusterSize = 0;
            }
        }
        if (!currentClusterMethods.isEmpty()) {
            clusters.add(new CodeClusters.Cluster(currentClusterMethods));
        }
        return CodeClusters.create(orderedCompilations, clusters);
    }

    private List<Pair<HostedMethod, CompilationResult>> layout(Map<HostedMethod, CompilationResult> compressedCompilationsMap) {
        return layouter.layout(compressedCompilationsMap)
                        .stream()
                        .map(hm -> Pair.create(hm, compressedCompilationsMap.get(hm)))
                        .toList();
    }

    private static int appendCompilationSize(int startOffset, Pair<HostedMethod, CompilationResult> method) {
        CompilationResult compilation = method.getRight();
        int offset = align(startOffset, SharedCompilationResult.getCodeAlignment(compilation));
        return addOffset(offset, compilation.getTargetCodeSize());
    }

    private static int align(int current, int alignment) {
        VMError.guarantee(current >= 0 && alignment > 0 && NumUtil.isUnsignedPowerOf2(alignment), "invalid argument %d - %d", current, alignment);
        int result = NumUtil.roundUp(current, alignment);
        if (result < current) {
            throw VMError.shouldNotReachHere("Code size is larger than 2GB");
        }
        return result;
    }

    private static int addOffset(int current, int offset) {
        VMError.guarantee(current >= 0 && offset >= 0, "invalid argument %d - %d", current, offset);
        int result = current + offset;
        if (result < 0) {
            throw VMError.shouldNotReachHere("Code size is larger than 2GB");
        }
        return result;
    }
}
