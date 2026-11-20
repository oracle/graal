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

import java.io.IOException;
import java.io.Writer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.graalvm.collections.Pair;

import com.oracle.graal.pointsto.reports.ReportUtils;
import com.oracle.svm.core.codecompression.CompressedBytes;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.codecompression.CodeCompressionSupport;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.pltgot.GOTEntryAllocator;
import com.oracle.svm.hosted.pltgot.HostedPLTGOTConfiguration;

import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.util.json.JsonPrettyWriter;

final class CodeCompressionReportGenerator {
    private enum LayoutArea {
        REGULAR_CODE,
        COMPRESSED_CODE
    }

    private enum CompressionStatus {
        COMPRESSED,
        REJECTED,
        NOT_A_CANDIDATE
    }

    static void report(LIRNativeImageCodeCacheWithCompression codeCache, CodeCompressionSupport support, CompressedBytes compressedBytes) {
        ReportUtils.report("Code compression report", SubstrateOptions.reportsPath(), "code-compression-report", "json",
                        writer -> writeCodeCompressionReport(codeCache, support, compressedBytes, writer));
    }

    private static void writeCodeCompressionReport(LIRNativeImageCodeCacheWithCompression codeCache, CodeCompressionSupport support,
                    CompressedBytes compressedBytes, Writer writer) {
        var gotAllocator = HostedPLTGOTConfiguration.singleton().getGOTEntryAllocator();
        var methodSelection = CodeCompressionMethodSelection.singleton();
        var compressedCompilations = codeCache.getOrderedCompressedCompilations();
        var compilations = codeCache.getOrderedCompilations();
        var clusters = codeCache.getCompressedCodeClusters();
        GraalError.guarantee(compressedBytes.clusterCompressedOffsets().length == clusters.getNumberOfClusters(),
                        "Compressed-code cluster count mismatch: section offsets=%d clusters=%d",
                        compressedBytes.clusterCompressedOffsets().length,
                        clusters.getNumberOfClusters());

        Map<HostedMethod, Integer> methodIndexes = createMethodIndexes(compilations);
        Map<HostedMethod, Integer> clusterMethodIndexes = createClusterMethodIndexes(clusters);

        try (var json = new JsonPrettyWriter(writer)) {
            json.appendObjectStart();
            writeSummary(json, codeCache, support, compressedBytes, compilations.size(), compressedCompilations.size(), clusters.getNumberOfClusters());
            json.appendSeparator();
            writeClusters(json, clusters, compressedBytes, methodIndexes);
            json.appendSeparator();
            writeMethods(json, compilations, gotAllocator, methodSelection, codeCache, clusterMethodIndexes);
            json.appendObjectEnd();
        } catch (IOException e) {
            throw GraalError.shouldNotReachHere(e); // ExcludeFromJacocoGeneratedReport
        }
    }

    private static void writeSummary(JsonPrettyWriter json, LIRNativeImageCodeCacheWithCompression codeCache, CodeCompressionSupport support,
                    CompressedBytes compressedBytes, int methodCount, int compressedCompilationCount, int clusterCount) throws IOException {
        json.quote("summary").appendFieldSeparator().appendObjectStart()
                        .appendKeyValue("methodCount", methodCount)
                        .appendSeparator()
                        .appendKeyValue("regularCompilationCount", codeCache.getCodeAreaCompilationCount())
                        .appendSeparator()
                        .appendKeyValue("compressedCompilationCount", compressedCompilationCount)
                        .appendSeparator()
                        .appendKeyValue("clusterCount", clusterCount)
                        .appendSeparator()
                        .appendKeyValue("clusterRuntimeSize", CodeCompressionOptions.getClusterUncompressedSize())
                        .appendSeparator()
                        .appendKeyValue("regularCodeAreaSize", codeCache.getCodeAreaSize())
                        .appendSeparator()
                        .appendKeyValue("compressedBytesSize", compressedBytes.getSizeInBytes())
                        .appendSeparator()
                        .appendKeyValue("compressedCodeClustersSize", compressedBytes.compressedDataOffset())
                        .appendSeparator()
                        .appendKeyValue("runtimeDecompressedCodeBufferSize", support.getRuntimeDecompressedCodeBufferSize())
                        .appendSeparator()
                        .appendKeyValue("runtimeDecompressedDataOffset", support.getRuntimeDecompressedDataOffset())
                        .appendSeparator()
                        .appendKeyValue("decompressedDataSize", support.getDecompressedDataSize())
                        .appendSeparator()
                        .appendKeyValue("totalDecompressedSize", support.getTotalDecompressedSize())
                        .appendSeparator()
                        .appendKeyValue("compressedDataOffset", compressedBytes.compressedDataOffset())
                        .appendSeparator()
                        .appendKeyValue("compressedDataSize", compressedBytes.compressedDataSize())
                        .appendObjectEnd();
    }

    private static void writeClusters(JsonPrettyWriter json, CodeClusters clusters, CompressedBytes compressedBytes,
                    Map<HostedMethod, Integer> methodIndexes) throws IOException {
        json.quote("clusters").appendFieldSeparator().appendArrayStart();
        for (int clusterIndex = 0; clusterIndex < clusters.getNumberOfClusters(); clusterIndex++) {
            CodeClusters.Cluster cluster = clusters.get(clusterIndex);
            List<Integer> methodIndexesInCluster = cluster.getMethods().stream()
                            .map(compilation -> getMethodIndex(methodIndexes, compilation.getLeft()))
                            .toList();
            json.appendObjectStart()
                            .appendKeyValue("index", clusterIndex)
                            .appendSeparator()
                            .appendKeyValue("runtimeDecompressedOffset", cluster.getRuntimeOffset())
                            .appendSeparator()
                            .appendKeyValue("runtimeDecompressedSize", cluster.getRuntimeSize())
                            .appendSeparator()
                            .appendKeyValue("compressedCodeOffset", getCompressedCodeOffset(compressedBytes, clusterIndex))
                            .appendSeparator()
                            .appendKeyValue("compressedCodeSize", getCompressedCodeSize(compressedBytes, clusterIndex))
                            .appendSeparator()
                            .appendKeyValue("methodCount", cluster.getMethods().size())
                            .appendSeparator()
                            .quote("methodIndexes").appendFieldSeparator()
                            .print(methodIndexesInCluster)
                            .appendObjectEnd();
            if (clusterIndex < clusters.getNumberOfClusters() - 1) {
                json.appendSeparator();
            }
        }
        json.appendArrayEnd();
    }

    private static void writeMethods(JsonPrettyWriter json, List<Pair<HostedMethod, CompilationResult>> compilations, GOTEntryAllocator gotAllocator,
                    CodeCompressionMethodSelection methodSelection, LIRNativeImageCodeCacheWithCompression codeCache, Map<HostedMethod, Integer> clusterMethodIndexes) throws IOException {
        json.quote("methods").appendFieldSeparator().appendArrayStart();
        for (int i = 0; i < compilations.size(); i++) {
            var compilation = compilations.get(i);
            var method = compilation.getLeft();
            var compilationResult = compilation.getRight();
            int logicalCodeOffset = method.getCodeAddressOffset();
            boolean isCompressed = methodSelection.isCompressed(method);
            var rejectionReasons = methodSelection.getRejectedCompressionCandidateReasons(method).stream().map(Enum::name).toList();
            CompressionStatus compressionStatus = getCompressionStatus(isCompressed, rejectionReasons.isEmpty());
            json.appendObjectStart()
                            .appendKeyValue("index", i)
                            .appendSeparator()
                            .appendKeyValue("gotEntry", gotAllocator.queryGOTEntry(method))
                            .appendSeparator()
                            .appendKeyValue("name", method.format("%H.%n(%p)"))
                            .appendSeparator()
                            .appendKeyValue("layoutArea", (isCompressed ? LayoutArea.COMPRESSED_CODE : LayoutArea.REGULAR_CODE).name())
                            .appendSeparator()
                            .appendKeyValue("compressionStatus", compressionStatus.name())
                            .appendSeparator()
                            .appendKeyValue("logicalCodeOffset", logicalCodeOffset)
                            .appendSeparator()
                            .appendKeyValue("targetCodeSize", compilationResult.getTargetCodeSize());
            if (compressionStatus == CompressionStatus.REJECTED) {
                json.appendSeparator()
                                .quote("compressionRejectionReasons").appendFieldSeparator()
                                .print(rejectionReasons);
            }
            if (isCompressed) {
                json.appendSeparator()
                                .appendKeyValue("runtimeDecompressedOffset", codeCache.getCompressedCodeClusters().getRuntimeDecompressedMethodCodeOffset(logicalCodeOffset))
                                .appendSeparator()
                                .appendKeyValue("clusterIndex", codeCache.getCompressedMethodClusterIndex(method))
                                .appendSeparator()
                                .appendKeyValue("clusterMethodIndex", getClusterMethodIndex(clusterMethodIndexes, method));
            }
            json.appendObjectEnd();
            if (i < compilations.size() - 1) {
                json.appendSeparator();
            }
        }
        json.appendArrayEnd();
    }

    private static Map<HostedMethod, Integer> createMethodIndexes(List<Pair<HostedMethod, CompilationResult>> compilations) {
        Map<HostedMethod, Integer> methodIndexes = new HashMap<>();
        for (int i = 0; i < compilations.size(); i++) {
            HostedMethod method = compilations.get(i).getLeft();
            GraalError.guarantee(methodIndexes.put(method, i) == null, "Duplicate method in code-compression report: %s", formatMethod(method));
        }
        return methodIndexes;
    }

    private static Map<HostedMethod, Integer> createClusterMethodIndexes(CodeClusters clusters) {
        Map<HostedMethod, Integer> clusterMethodIndexes = new HashMap<>();
        for (int clusterIndex = 0; clusterIndex < clusters.getNumberOfClusters(); clusterIndex++) {
            List<Pair<HostedMethod, CompilationResult>> methods = clusters.get(clusterIndex).getMethods();
            for (int clusterMethodIndex = 0; clusterMethodIndex < methods.size(); clusterMethodIndex++) {
                HostedMethod method = methods.get(clusterMethodIndex).getLeft();
                GraalError.guarantee(clusterMethodIndexes.put(method, clusterMethodIndex) == null,
                                "Duplicate compressed method in code-compression report: %s", formatMethod(method));
            }
        }
        return clusterMethodIndexes;
    }

    private static int getMethodIndex(Map<HostedMethod, Integer> methodIndexes, HostedMethod method) {
        Integer methodIndex = methodIndexes.get(method);
        GraalError.guarantee(methodIndex != null, "Compressed cluster method is missing from final method list: %s", formatMethod(method));
        return methodIndex;
    }

    private static int getClusterMethodIndex(Map<HostedMethod, Integer> clusterMethodIndexes, HostedMethod method) {
        Integer clusterMethodIndex = clusterMethodIndexes.get(method);
        GraalError.guarantee(clusterMethodIndex != null, "Compressed method is missing from cluster membership: %s", formatMethod(method));
        return clusterMethodIndex;
    }

    private static int getCompressedCodeOffset(CompressedBytes compressedBytes, int clusterIndex) {
        return compressedBytes.clusterCompressedOffsets()[clusterIndex];
    }

    private static int getCompressedCodeSize(CompressedBytes compressedBytes, int clusterIndex) {
        int offset = getCompressedCodeOffset(compressedBytes, clusterIndex);
        int[] clusterCompressedOffsets = compressedBytes.clusterCompressedOffsets();
        if (clusterIndex + 1 < clusterCompressedOffsets.length) {
            return clusterCompressedOffsets[clusterIndex + 1] - offset;
        }
        return compressedBytes.compressedDataOffset() - offset;
    }

    private static String formatMethod(HostedMethod method) {
        return method == null ? "<unknown>" : method.format("%H.%n(%p)");
    }

    private static CompressionStatus getCompressionStatus(boolean isCompressed, boolean rejectionReasonsEmpty) {
        if (isCompressed) {
            return CompressionStatus.COMPRESSED;
        }
        return rejectionReasonsEmpty ? CompressionStatus.NOT_A_CANDIDATE : CompressionStatus.REJECTED;
    }
}
