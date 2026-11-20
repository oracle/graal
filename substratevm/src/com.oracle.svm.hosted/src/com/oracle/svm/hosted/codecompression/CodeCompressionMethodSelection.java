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

import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.core.meta.SubstrateMethodRefConstant;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.core.c.CGlobalDataLoadPolicy;
import com.oracle.svm.jvmci.shared.meta.SharedMethod;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.pltgot.HostedPLTGOTConfiguration;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;

import jdk.graal.compiler.code.CompilationResult;
import jdk.vm.ci.code.site.Call;
import jdk.vm.ci.code.site.ConstantReference;
import jdk.vm.ci.code.site.DataPatch;
import jdk.vm.ci.code.site.Infopoint;
import jdk.vm.ci.code.site.Reference;

/**
 * Tracks the hosted lifecycle of code-compression method selection.
 *
 * Candidate methods are selected before compilation so lowering can route calls to and from them
 * through PLT/GOT. The final compressed set is sealed after compilation, when the generated code
 * can be inspected for constructs that compressed code does not support yet.
 *
 * Candidate membership is specific to each method variant. Built-in selectors enumerate original
 * methods; another variant does not inherit candidacy from its original method.
 *
 * See {@link CodeCompressionFeature} for more details.
 */
@SingletonTraits(access = BuiltinTraits.BuildtimeAccessOnly.class, layeredCallbacks = BuiltinTraits.NoLayeredCallbacks.class, other = BuiltinTraits.DisallowLayered.class)
public final class CodeCompressionMethodSelection {
    private Set<SharedMethod> compressionCandidates;
    private Map<HostedMethod, CompilationResult> compressedMethods;
    private Map<SharedMethod, EnumSet<CompressionCandidateRejectionReason>> rejectedCompressionCandidates;

    private static final String[] CODE_COMPRESSION_INFRASTRUCTURE_PACKAGES = {
                    "com.oracle.svm.core.pltgot.",
                    "com.oracle.svm.core.codecompression.",
    };

    private static final String[] GC_INFRASTRUCTURE_PACKAGES = {
                    "com.oracle.svm.core.g1.",
                    "com.oracle.svm.core.gc.shared.",
                    "com.oracle.svm.core.genscavenge.",
    };

    enum CompressionCandidateRejectionReason {
        /**
         * Method references that were not rewritten to PLT offsets still require relocations that
         * compressed code cannot support. This includes identity-preserving references, targets
         * that cannot be called via PLT/GOT, and loads with relative code pointers disabled.
         */
        CONTAINS_METHOD_REF_RELOCATION,
        /**
         * Another compilation contains a method reference to this target that cannot be rewritten
         * to PLT. Its direct relocation requires the target to remain in regular code.
         */
        REFERENCED_BY_NON_REWRITEABLE_METHOD_REF,
        /**
         * A method-reference relocation remains with relative code pointers disabled, which
         * prevents rewriting method references to PLT offsets. Recorded only for methods that
         * contain such a relocation, in addition to the unsupported-relocation reason.
         */
        RELATIVE_CODE_POINTERS_DISABLED,
        /**
         * The method itself cannot be called through PLT/GOT, as determined by
         * {@link HostedPLTGOTConfiguration#conflictsWithPLTGOTCallingConvention} and
         * {@link HostedPLTGOTConfiguration#calledBeforeHeapBaseIsInitialized}. Compressed methods require this
         * call path so the resolver can install their code before execution.
         */
        NOT_PLT_GOT_CALLABLE,
        /**
         * The method belongs to a package in {@link #CODE_COMPRESSION_INFRASTRUCTURE_PACKAGES}.
         * PLT/GOT and code-compression infrastructure must remain available without requiring
         * compressed code to be installed first.
         */
        CODE_COMPRESSION_INFRASTRUCTURE,
        /**
         * The method belongs to a package in {@link #GC_INFRASTRUCTURE_PACKAGES}. This package-level
         * exclusion keeps GC and allocation infrastructure out of the compression candidate set.
         */
        GC_ALLOCATION_INFRASTRUCTURE,
        /**
         * The compiled method contains a direct call. Compressed code requires calls through
         * PLT/GOT because its runtime location is not fixed by the image code layout.
         */
        CONTAINS_DIRECT_CALL
    }

    public static CodeCompressionMethodSelection singleton() {
        return ImageSingletons.lookup(CodeCompressionMethodSelection.class);
    }

    public boolean isCompressionCandidate(SharedMethod method) {
        assert compressionCandidates != null : "Compression candidates have not been initialized yet.";
        return compressionCandidates.contains(method);
    }

    public boolean isCompressed(SharedMethod method) {
        assert compressedMethods != null : "Compressed methods have not been finalized yet.";
        assert method != null;
        return compressedMethods.containsKey(method);
    }

    Set<SharedMethod> getRegularMethodsCalledThroughGOT(SharedMethod[] got) {
        return Arrays.stream(got)
                        .filter(Predicate.not(this::isCompressed))
                        .collect(Collectors.toSet());
    }

    EnumSet<CompressionCandidateRejectionReason> getRejectedCompressionCandidateReasons(SharedMethod method) {
        assert rejectedCompressionCandidates != null : "Compression candidates have not been finalized yet.";
        return rejectedCompressionCandidates.getOrDefault(method, EnumSet.noneOf(CompressionCandidateRejectionReason.class));
    }

    void initializeCandidates(Set<HostedMethod> candidates) {
        assert !BuildPhaseProvider.isCompileQueueFinished() : "Trying to mark compression candidates after the compile queue has finished.";
        assert compressedMethods == null : "Trying to add compression candidates after compressed methods are sealed.";
        assert rejectedCompressionCandidates == null : "Trying to initialize rejected compression candidates twice.";
        rejectedCompressionCandidates = new HashMap<>();
        compressionCandidates = new HashSet<>();
        for (SharedMethod candidateMethod : candidates) {
            var rejectionReasons = getCompressionCandidateRejectionReasons(candidateMethod);
            if (rejectionReasons.isEmpty()) {
                compressionCandidates.add(candidateMethod);
            } else {
                rejectedCompressionCandidates.put(candidateMethod, rejectionReasons);
            }
        }
        /*
         * We mark compression candidates for access via image heap because indirect CGlobalData
         * lowering happens while compiling candidate methods.
         */
        CGlobalDataLoadPolicy.singleton().markForAccessViaImageHeap(compressionCandidates);
    }

    /**
     * After compilation, some compression candidates may contain unsupported code shapes. Those
     * methods are not compressed and their rejection reasons are recorded for debugging purposes.
     */
    Map<HostedMethod, CompilationResult> finalizeCompressedMethods(Map<HostedMethod, CompilationResult> allCompilations) {
        assert BuildPhaseProvider.isCompileQueueFinished();
        assert compressedMethods == null : "Trying to seal compressed methods twice.";
        assert compressionCandidates != null;

        Set<SharedMethod> nonRewriteableMethodRefTargets = collectNonRewriteableMethodRefTargets(allCompilations);

        compressedMethods = new HashMap<>();
        for (var entry : allCompilations.entrySet()) {
            HostedMethod method = entry.getKey();
            if (!compressionCandidates.contains(method)) {
                continue;
            }
            CompilationResult compilation = entry.getValue();
            EnumSet<CompressionCandidateRejectionReason> rejectionReasons = getCompressionCandidateRejectionReasons(compilation);
            if (nonRewriteableMethodRefTargets.contains(method)) {
                rejectionReasons.add(CompressionCandidateRejectionReason.REFERENCED_BY_NON_REWRITEABLE_METHOD_REF);
            }
            if (rejectionReasons.isEmpty()) {
                compressedMethods.put(method, compilation);
            } else {
                rejectedCompressionCandidates.put(method, rejectionReasons);
            }
        }
        verifyCompressedMethodsArePLTGOTCallable(compressedMethods);
        return compressedMethods;
    }

    private static Set<SharedMethod> collectNonRewriteableMethodRefTargets(Map<HostedMethod, CompilationResult> compilations) {
        Set<SharedMethod> nonRewriteableMethodRefTargets = new HashSet<>();
        for (CompilationResult compilation : compilations.values()) {
            for (DataPatch patch : compilation.getDataPatches()) {
                SubstrateMethodRefConstant constant = CompressedCodeReferencesHandler.getNonRewriteableMethodRefConstant(patch.reference);
                if (constant != null) {
                    nonRewriteableMethodRefTargets.add((SharedMethod) MethodRefSupport.getMethod(constant.getMethodRef()));
                }
            }
        }

        return nonRewriteableMethodRefTargets;
    }

    private static void verifyCompressedMethodsArePLTGOTCallable(Map<HostedMethod, CompilationResult> candidates) {
        List<String> notPLTGOTCallable = candidates.keySet().stream()
                        .filter(Predicate.not(HostedPLTGOTConfiguration::canCallViaPLTGOT))
                        .map(m -> m.format("%H.%n(%p)"))
                        .toList();
        assert notPLTGOTCallable.isEmpty() : String.format("Trying to add compressed methods that are not callable via PLT/GOT: %s", notPLTGOTCallable);
    }

    private static EnumSet<CompressionCandidateRejectionReason> getCompressionCandidateRejectionReasons(SharedMethod method) {
        EnumSet<CompressionCandidateRejectionReason> rejectionReasons = EnumSet.noneOf(CompressionCandidateRejectionReason.class);
        if (!HostedPLTGOTConfiguration.canCallViaPLTGOT(method)) {
            rejectionReasons.add(CompressionCandidateRejectionReason.NOT_PLT_GOT_CALLABLE);
        }
        if (isInExcludedPackages(method, CODE_COMPRESSION_INFRASTRUCTURE_PACKAGES)) {
            rejectionReasons.add(CompressionCandidateRejectionReason.CODE_COMPRESSION_INFRASTRUCTURE);
        }
        if (isInExcludedPackages(method, GC_INFRASTRUCTURE_PACKAGES)) {
            rejectionReasons.add(CompressionCandidateRejectionReason.GC_ALLOCATION_INFRASTRUCTURE);
        }
        return rejectionReasons;
    }

    private static EnumSet<CompressionCandidateRejectionReason> getCompressionCandidateRejectionReasons(CompilationResult compilation) {
        EnumSet<CompressionCandidateRejectionReason> rejectionReasons = EnumSet.noneOf(CompressionCandidateRejectionReason.class);
        if (containsMethodRefRelocation(compilation)) {
            rejectionReasons.add(CompressionCandidateRejectionReason.CONTAINS_METHOD_REF_RELOCATION);
            if (!SubstrateOptions.useRelativeCodePointers()) {
                rejectionReasons.add(CompressionCandidateRejectionReason.RELATIVE_CODE_POINTERS_DISABLED);
            }
        }
        for (Infopoint info : compilation.getInfopoints()) {
            if (info instanceof Call call && call.direct) {
                rejectionReasons.add(CompressionCandidateRejectionReason.CONTAINS_DIRECT_CALL);
            }
        }
        return rejectionReasons;
    }

    private static boolean containsMethodRefRelocation(CompilationResult compilation) {
        return compilation.getDataPatches().stream().anyMatch(patch -> isMethodRefRelocation(patch.reference));
    }

    private static boolean isMethodRefRelocation(Reference reference) {
        return reference instanceof ConstantReference constantRef && constantRef.getConstant() instanceof SubstrateMethodRefConstant;
    }

    private static boolean isInExcludedPackages(SharedMethod method, String[] excludedPackages) {
        String qualifiedClassName = method.format("%H");
        for (var excludedPackage : excludedPackages) {
            if (qualifiedClassName.startsWith(excludedPackage)) {
                return true;
            }
        }
        return false;
    }
}
