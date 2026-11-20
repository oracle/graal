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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.graalvm.collections.Pair;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.graal.code.SharedCompilationResult;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.common.NumUtil;

public final class CodeClusters {
    private final List<Pair<HostedMethod, CompilationResult>> orderedCompilations;
    private final List<Cluster> clusters = new ArrayList<>();
    private final Map<HostedMethod, Integer> methodClusterIndexes = new HashMap<>();

    private CodeClusters(List<Pair<HostedMethod, CompilationResult>> orderedCompilations) {
        this.orderedCompilations = List.copyOf(orderedCompilations);
    }

    /**
     * Groups ordered compressed compilations before final method offsets exist. The first method in
     * each cluster gets page-sized code alignment, so later code layout assigns page-aligned cluster
     * offsets.
     */
    static CodeClusters create(List<Pair<HostedMethod, CompilationResult>> orderedCompilations, List<Cluster> clusters) {
        assert validateClusters(orderedCompilations, clusters);
        CodeClusters codeClusters = new CodeClusters(orderedCompilations);
        for (Cluster cluster : clusters) {
            codeClusters.addCluster(cluster);
        }
        return codeClusters;
    }

    private void addCluster(Cluster cluster) {
        int clusterIndex = clusters.size();
        alignClusterStart(cluster.getMethods().getFirst().getRight());
        clusters.add(cluster);
        for (Pair<HostedMethod, CompilationResult> method : cluster.getMethods()) {
            methodClusterIndexes.put(method.getLeft(), clusterIndex);
        }
    }

    public List<Pair<HostedMethod, CompilationResult>> getOrderedCompilations() {
        return orderedCompilations;
    }

    public int getNumberOfClusters() {
        return clusters.size();
    }

    boolean isEmpty() {
        return clusters.isEmpty();
    }

    Cluster get(int index) {
        return clusters.get(index);
    }

    int getClusterIndex(HostedMethod method) {
        Integer clusterIndex = methodClusterIndexes.get(method);
        assert clusterIndex != null : method.format("%H.%n(%p)") + " is not compressed.";
        return clusterIndex;
    }

    /**
     * Converts a code layout offset to a relative offset from the base of the decompressed runtime code buffer.
     * The first compressed method starts at buffer offset zero.
     * Method offsets must already be assigned.
     */
    int getRuntimeDecompressedMethodCodeOffset(int codeLayoutOffset) {
        assert !isEmpty();
        return codeLayoutOffset - orderedCompilations.getFirst().getLeft().getCodeAddressOffset();
    }

    /**
     * Sets each cluster's offset and size in the decompressed code buffer.
     * Must run after method layout, when method offsets are known.
     */
    void initializeRuntimeLayout() {
        if (isEmpty()) {
            return;
        }

        int pageSize = SubstrateOptions.getPageSize();
        for (int clusterIndex = 0; clusterIndex < getNumberOfClusters(); clusterIndex++) {
            Cluster cluster = get(clusterIndex);
            int runtimeOffset = getRuntimeDecompressedMethodCodeOffset(cluster.getMethods().getFirst().getLeft().getCodeAddressOffset());
            int nextRuntimeOffset;
            if (clusterIndex + 1 < getNumberOfClusters()) {
                nextRuntimeOffset = getRuntimeDecompressedMethodCodeOffset(get(clusterIndex + 1).getMethods().getFirst().getLeft().getCodeAddressOffset());
            } else {
                nextRuntimeOffset = align(getRuntimeDecompressedCodeEndOffset(), pageSize);
            }
            cluster.initializeRuntimeLayout(runtimeOffset, nextRuntimeOffset - runtimeOffset);
        }
    }

    /** Returns the code buffer size, including padding to the next page boundary. */
    int getRuntimeDecompressedCodeBufferSize() {
        if (isEmpty()) {
            return 0;
        }
        Cluster lastCluster = clusters.getLast();
        return lastCluster.getRuntimeOffset() + lastCluster.getRuntimeSize();
    }

    /** Returns the offset just past the last method, measured from the start of the code buffer. */
    int getRuntimeDecompressedCodeEndOffset() {
        if (isEmpty()) {
            return 0;
        }
        Pair<HostedMethod, CompilationResult> lastCompilation = orderedCompilations.getLast();
        int lastMethodOffset = lastCompilation.getLeft().getCodeAddressOffset();
        return getRuntimeDecompressedMethodCodeOffset(lastMethodOffset + lastCompilation.getRight().getTargetCodeSize());
    }

    private static boolean validateClusters(List<Pair<HostedMethod, CompilationResult>> orderedCompilations, List<Cluster> clusters) {
        assert orderedCompilations != null : "Ordered compressed compilations must be initialized.";
        assert clusters != null : "Compressed-code clusters must be initialized.";

        Set<HostedMethod> orderedMethods = new HashSet<>();
        for (Pair<HostedMethod, CompilationResult> compilation : orderedCompilations) {
            HostedMethod method = compilation.getLeft();
            boolean added = orderedMethods.add(method);
            assert added : "Duplicate compressed method: " + formatMethod(method);
        }

        int orderedCompilationIndex = 0;
        for (Cluster cluster : clusters) {
            assert cluster != null && !cluster.getMethods().isEmpty() : "Compressed-code clusters must be non-empty.";
            for (Pair<HostedMethod, CompilationResult> compilation : cluster.getMethods()) {
                HostedMethod method = compilation.getLeft();
                assert orderedCompilationIndex < orderedCompilations.size() : "Compressed-code clusters contain more methods than ordered compressed compilations.";

                Pair<HostedMethod, CompilationResult> expected = orderedCompilations.get(orderedCompilationIndex);
                assert expected.getLeft().equals(method) : String.format("Compressed-code cluster order mismatch at index %d: expected %s, got %s.", orderedCompilationIndex,
                                formatMethod(expected.getLeft()), formatMethod(method));
                assert expected.getRight().equals(compilation.getRight()) : String.format(
                                "Compressed-code cluster compilation result mismatch at index %d for %s: expected result for %s, got result for %s.",
                                orderedCompilationIndex, formatMethod(expected.getLeft()), formatMethod(expected.getLeft()), formatMethod(method));
                orderedCompilationIndex++;
            }
        }

        assert orderedCompilationIndex == orderedCompilations.size() : String.format("Compressed-code cluster flattened size mismatch: expected %d methods, got %d methods.",
                        orderedCompilations.size(), orderedCompilationIndex);
        return true;
    }

    private static void alignClusterStart(CompilationResult compilation) {
        int clusterStartAlignment = Math.max(SubstrateOptions.getPageSize(), SharedCompilationResult.getCodeAlignment(compilation));
        if (compilation instanceof SharedCompilationResult sharedCompilation) {
            sharedCompilation.setCodeAlignment(clusterStartAlignment);
        } else {
            VMError.guarantee(SharedCompilationResult.getCodeAlignment(compilation) >= clusterStartAlignment, "Cannot enforce page alignment for compressed-code cluster start: %s", compilation);
        }
    }

    private static int align(int current, int alignment) {
        VMError.guarantee(current >= 0 && alignment > 0 && NumUtil.isUnsignedPowerOf2(alignment), "invalid argument %d - %d", current, alignment);
        int result = NumUtil.roundUp(current, alignment);
        if (result < current) {
            throw VMError.shouldNotReachHere("Code size is larger than 2GB");
        }
        return result;
    }

    private static String formatMethod(HostedMethod method) {
        return method == null ? "<null>" : method.format("%H.%n(%p)");
    }

    static final class Cluster {
        private final List<Pair<HostedMethod, CompilationResult>> methods;
        private int runtimeOffset = -1;
        private int runtimeSize = -1;

        Cluster(List<Pair<HostedMethod, CompilationResult>> methods) {
            this.methods = methods;
        }

        List<Pair<HostedMethod, CompilationResult>> getMethods() {
            return methods;
        }

        boolean hasRuntimeLayout() {
            return runtimeOffset >= 0 && runtimeSize > 0;
        }

        private void initializeRuntimeLayout(int offset, int size) {
            assert !hasRuntimeLayout() : "Compressed-code cluster runtime layout is already initialized.";
            assert offset >= 0 : "Compressed-code cluster runtime offset must be initialized.";
            assert size > 0 : "Compressed-code cluster runtime size must be initialized.";
            this.runtimeOffset = offset;
            this.runtimeSize = size;
        }

        int getRuntimeOffset() {
            assert hasRuntimeLayout() : "Compressed-code cluster runtime layout was not initialized.";
            return runtimeOffset;
        }

        int getRuntimeSize() {
            assert hasRuntimeLayout() : "Compressed-code cluster runtime layout was not initialized.";
            return runtimeSize;
        }
    }
}
