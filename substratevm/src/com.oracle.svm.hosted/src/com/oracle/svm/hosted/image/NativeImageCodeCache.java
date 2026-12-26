/*
 * Copyright (c) 2012, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.image;

import static com.oracle.svm.core.MissingRegistrationUtils.throwMissingRegistrationErrors;
import static com.oracle.svm.shared.util.VMError.shouldNotReachHere;
import static com.oracle.svm.shared.util.VMError.shouldNotReachHereUnexpectedInput;

import java.io.PrintWriter;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

import com.oracle.svm.shared.config.ObjectLayout;
import org.graalvm.collections.EconomicSet;
import org.graalvm.collections.Pair;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.graal.pointsto.AbstractAnalysisEngine;
import com.oracle.graal.pointsto.BigBang;
import com.oracle.graal.pointsto.infrastructure.WrappedElement;
import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.graal.pointsto.reports.ReportUtils;
import com.oracle.graal.pointsto.util.CompletionExecutor;
import com.oracle.objectfile.ObjectFile;
import com.oracle.svm.common.meta.MethodVariant;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.guest.staging.core.code.CodeInfo;
import com.oracle.svm.core.code.CodeInfoAccess;
import com.oracle.svm.core.code.CodeInfoEncoder;
import com.oracle.svm.core.code.CodeInfoQueryResult;
import com.oracle.svm.core.code.CodeInfoTable;
import com.oracle.svm.core.code.FrameInfoDecoder;
import com.oracle.svm.core.code.FrameInfoDecoder.ConstantAccess;
import com.oracle.svm.core.code.FrameInfoEncoder;
import com.oracle.svm.core.code.FrameInfoQueryResult;
import com.oracle.svm.core.code.FrameSourceInfo;
import com.oracle.svm.core.code.ImageCodeInfo.HostedImageCodeInfo;
import com.oracle.svm.core.configure.ConditionalRuntimeValue;
import com.oracle.svm.core.deopt.DeoptEntryInfopoint;
import com.oracle.svm.core.graal.code.SubstrateDataBuilder;
import com.oracle.svm.core.graal.nodes.TLABObjectHeaderConstant;
import com.oracle.svm.guest.staging.core.heap.Heap;
import com.oracle.svm.core.interpreter.InterpreterHostedSupport;
import com.oracle.svm.core.interpreter.InterpreterSupport;
import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.core.meta.CompressedNullConstant;
import com.oracle.svm.core.meta.SubstrateMethodPointerConstant;
import com.oracle.svm.core.sampler.CallStackFrameMethodInfo;
import com.oracle.svm.core.util.Counter;
import com.oracle.svm.hosted.DeadlockWatchdog;
import com.oracle.svm.hosted.NativeImageOptions;
import com.oracle.svm.hosted.code.CodeSectionLayouter;
import com.oracle.svm.hosted.code.DeoptimizationUtils;
import com.oracle.svm.hosted.code.FrameInfoRetention;
import com.oracle.svm.hosted.code.HostedImageHeapConstantPatch;
import com.oracle.svm.hosted.code.SortByMethodNameCodeSectionLayouter;
import com.oracle.svm.hosted.code.SubstrateCompilationDirectives;
import com.oracle.svm.hosted.code.SubstrateCompilationDirectives.DeoptSourceFrameInfo;
import com.oracle.svm.hosted.image.NativeImage.NativeTextSectionImpl;
import com.oracle.svm.hosted.meta.HostedField;
import com.oracle.svm.hosted.meta.HostedMetaAccess;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.meta.HostedType;
import com.oracle.svm.hosted.meta.HostedUniverse;
import com.oracle.svm.hosted.reflect.ReflectionHostedSupport;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.option.HostedOptionValues;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.OriginalClassProvider;

import jdk.graal.compiler.api.replacements.SnippetReflectionProvider;
import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.code.DataSection;
import jdk.graal.compiler.core.common.NumUtil;
import jdk.graal.compiler.core.common.type.CompressibleConstant;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.debug.DebugOptions;
import jdk.graal.compiler.options.Option;
import jdk.graal.compiler.util.EconomicHashMap;
import jdk.vm.ci.code.BytecodeFrame;
import jdk.vm.ci.code.BytecodePosition;
import jdk.vm.ci.code.site.Call;
import jdk.vm.ci.code.site.ConstantReference;
import jdk.vm.ci.code.site.DataPatch;
import jdk.vm.ci.code.site.DataSectionReference;
import jdk.vm.ci.code.site.Infopoint;
import jdk.vm.ci.meta.Constant;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.VMConstant;

public abstract class NativeImageCodeCache {

    private Map<Constant, Object> embeddedConstants = new EconomicHashMap<>();

    public static class Options {
        @Option(help = "Verify that all possible deoptimization entry points have been properly compiled and registered in the metadata")//
        public static final HostedOptionKey<Boolean> VerifyDeoptimizationEntryPoints = new HostedOptionKey<>(false);
    }

    private int codeAreaSize = -1;

    protected final NativeImageHeap imageHeap;

    /** The entirety of compilations in this code cache. */
    protected Map<HostedMethod, CompilationResult> compilationsMap;

    private List<Pair<HostedMethod, CompilationResult>> orderedCompilations;

    /**
     * Order in which compilation units should be traversed when adding constants to the
     * native-image heap. This traversal order affects the discovery order of non-root image-heap
     * objects.
     * <p>
     * To maximize determinism between builds in the order in which constants are added to the
     * native-image heap, although full determinism cannot be guaranteed, this list is sorted by
     * {@link HostedMethod} name. The name is expected to be stable across builds for semantically
     * equivalent compilation units.
     */
    private List<Pair<HostedMethod, CompilationResult>> deterministicCompilationUnitOrderForConstantLayout;

    protected final Platform targetPlatform;

    protected DataSection dataSection;

    private Map<Constant, Object> constantReasons = new HashMap<>();

    public NativeImageCodeCache(Map<HostedMethod, CompilationResult> compilationResultMap, NativeImageHeap imageHeap) {
        this(compilationResultMap, imageHeap, ImageSingletons.lookup(Platform.class));
    }

    public void purge() {
        VMError.guarantee(compilationsMap != null && orderedCompilations != null, "Code cache already purged.");
        /* addConstantsToHeap() releases this construction-only ordering before purge(). */
        assert deterministicCompilationUnitOrderForConstantLayout == null : "Constant layout state must be cleared after adding constants to the image heap";
        assert (embeddedConstants == null || requiresEmbeddedConstantsAfterHeapConstruction()) && constantReasons == null : "Embedded constant state must be cleared after its final consumer";
        embeddedConstants = null;
        compilationsMap = null;
        orderedCompilations = null;
        /* Constants and their relocations are already in the object-file sections. */
        dataSection = null;
    }

    @SuppressWarnings("this-escape")//
    public NativeImageCodeCache(Map<HostedMethod, CompilationResult> compilationsMap, NativeImageHeap imageHeap, Platform targetPlatform) {
        this.compilationsMap = compilationsMap;
        this.imageHeap = imageHeap;
        this.dataSection = new DataSection();
        this.targetPlatform = targetPlatform;
        this.orderedCompilations = layoutCompilations();
        this.deterministicCompilationUnitOrderForConstantLayout = doLayoutCompilations(compilationsMap, new SortByMethodNameCodeSectionLayouter());
    }

    public abstract int getCodeCacheSize();

    /**
     * Some code cache implementations emit their method code into a separate linker input. In that
     * case, the native image object file still needs a text section while it is being built, but
     * that section must not define the final code section boundary symbols.
     */
    public boolean definesTextSectionBoundarySymbols() {
        return true;
    }

    public NativeImageHeap getImageHeap() {
        return imageHeap;
    }

    public int getCodeAreaSize() {
        assert codeAreaSize >= 0;
        return codeAreaSize;
    }

    public int getCodeAreaCompilationCount() {
        return getCodeAreaCompilations().size();
    }

    public void setCodeAreaSize(int size) {
        assert size >= 0;
        assert codeAreaSize == -1;
        codeAreaSize = size;
    }

    public Pair<HostedMethod, CompilationResult> getFirstCompilation() {
        return orderedCompilations.getFirst();
    }

    public Pair<HostedMethod, CompilationResult> getLastCompilation() {
        return orderedCompilations.getLast();
    }

    protected List<Pair<HostedMethod, CompilationResult>> layoutCompilations() {
        return doLayoutCompilations(compilationsMap, ImageSingletons.lookup(CodeSectionLayouter.class), getInvalidCodeAddressHandler(imageHeap.hMetaAccess));
    }

    /**
     * Returns the ordered list of compilations from {@code compilationMap} using {@code layouter} as the ordering strategy.
     * If {@code invalidMethod} is not null it will be at index 0 in the returned ordered list.
     */
    protected static List<Pair<HostedMethod, CompilationResult>> doLayoutCompilations(Map<HostedMethod, CompilationResult> compilationMap, CodeSectionLayouter layouter, HostedMethod invalidMethod) {
        List<Pair<HostedMethod, CompilationResult>> orderedCompilations = new ArrayList<>(compilationMap.size());

        if (invalidMethod != null) {
            /*
             * We force this method to be at code offset 0 to make that offset and address invalid.
             */
            orderedCompilations.add(Pair.create(invalidMethod, compilationMap.get(invalidMethod)));
        }

        for (HostedMethod method : layouter.layout(compilationMap)) {
            if (!method.equals(invalidMethod)) {
                orderedCompilations.add(Pair.create(method, compilationMap.get(method)));
            }
        }

        assert orderedCompilations.size() == compilationMap.size();
        return orderedCompilations;
    }

    protected static List<Pair<HostedMethod, CompilationResult>> doLayoutCompilations(Map<HostedMethod, CompilationResult> compilationMap, CodeSectionLayouter layouter) {
        return doLayoutCompilations(compilationMap, layouter, null);
    }

    protected static HostedMethod getInvalidCodeAddressHandler(HostedMetaAccess metaAccess) {
        Method invalidCodeMethod = MethodPointerInvalidHandlerFeature.getInvalidCodeAddressHandler();
        return (invalidCodeMethod == null) ? null : metaAccess.lookupJavaMethod(invalidCodeMethod);
    }

    public List<Pair<HostedMethod, CompilationResult>> getOrderedCompilations() {
        assert orderedCompilations != null;
        return orderedCompilations;
    }

    public List<Pair<HostedMethod, CompilationResult>> getCodeAreaCompilations() {
        return getOrderedCompilations();
    }

    /**
     * Builds the image-wide data section's emitted-item view for resolving
     * {@link DataSectionReference data-section references} after merging all per-compilation data
     * sections.
     */
    public DataSection.EmittedItems buildDataSectionEmittedItems() {
        return dataSection.buildEmittedItems(HostedOptionValues.singleton().get(), 1, SubstrateTarget.getArchitecture().getByteOrder());
    }

    /**
     * Returns those compilations for which the image should contain symbols.
     */
    public List<Pair<HostedMethod, CompilationResult>> getCompilationsWithSymbols() {
        return getCodeAreaCompilations();
    }

    public abstract int codeSizeFor(HostedMethod method);

    public CompilationResult compilationResultFor(HostedMethod method) {
        return compilationsMap.get(method);
    }

    public abstract void layoutMethods(DebugContext debug, BigBang bb);

    public void layoutConstants() {
        collectConstants(deterministicCompilationUnitOrderForConstantLayout, (_, compilation) -> dataSection.addAll(compilation.getDataSection()));
        closeDataSection(dataSection);
    }

    /**
     * Records constant origins before the callback merges each compilation's data and empties its data section.
     * The compression cache routes data to two sections through this single deterministic traversal.
     * This preserves the constant origins used during image-heap discovery.
     */
    protected final void collectConstants(List<Pair<HostedMethod, CompilationResult>> compilations, BiConsumer<HostedMethod, CompilationResult> collectData) {
        DeadlockWatchdog watchdog = ImageSingletons.lookup(DeadlockWatchdog.class);
        for (Pair<HostedMethod, CompilationResult> pair : compilations) {
            CompilationResult compilation = pair.getRight();
            recordConstantsForCompilation(compilation);
            collectData.accept(pair.getLeft(), compilation);
            watchdog.recordActivity();
        }
    }

    /** Request compilation reasons only for object data or constant-reference patches. */
    private void recordConstantsForCompilation(CompilationResult compilation) {
        ImageHeapReasonSupport reasonSupport = imageHeap.reasonSupport;

        for (DataSection.Data data : compilation.getDataSection()) {
            if (data instanceof SubstrateDataBuilder.ObjectData objectData) {
                constantReasons.put(objectData.getConstant(), reasonSupport.compilation(compilation));
            }
        }

        for (DataPatch patch : compilation.getDataPatches()) {
            if (patch.reference instanceof ConstantReference) {
                VMConstant constant = ((ConstantReference) patch.reference).getConstant();
                constantReasons.put(constant, reasonSupport.compilation(compilation));
            }
        }
    }

    protected static void closeDataSection(DataSection section) {
        section.close(HostedOptionValues.singleton().get(), 1);
    }

    protected final List<Pair<HostedMethod, CompilationResult>> getDeterministicCompilationUnitOrderForConstantLayout() {
        return deterministicCompilationUnitOrderForConstantLayout;
    }

    /** Get constants embedded in the data section and compilation results. */
    public Map<Constant, Object> initAndGetEmbeddedConstants() {
        VMError.guarantee(BuildPhaseProvider.isCompilationFinished(), "Code cache embedded constants are available only after compilation.");
        VMError.guarantee(embeddedConstants != null && embeddedConstants.isEmpty(), "Embedded constants are already computed or were released.");
        collectEmbeddedConstants(dataSection, deterministicCompilationUnitOrderForConstantLayout);
        return embeddedConstants;
    }

    protected static void collectDataSectionConstants(DataSection section, Map<Constant, Object> constants, Object reason) {
        for (DataSection.Data data : section) {
            if (data instanceof SubstrateDataBuilder.ObjectData objectData) {
                constants.putIfAbsent(objectData.getConstant(), reason);
            }
        }
    }

    private void collectEmbeddedConstants(DataSection section, List<Pair<HostedMethod, CompilationResult>> compilations) {
        collectDataSectionConstants(section, embeddedConstants, imageHeap.reasonSupport.dataSection());

        for (Pair<HostedMethod, CompilationResult> pair : compilations) {
            BytecodePosition position = AbstractAnalysisEngine.syntheticSourcePosition(pair.getLeft().getWrapped());
            CompilationResult compilationResult = pair.getRight();
            for (DataPatch patch : compilationResult.getDataPatches()) {
                if (patch.reference instanceof ConstantReference ref) {
                    if (ref.getConstant() instanceof JavaConstant jc) {
                        if (jc.getJavaKind() == JavaKind.Object) {
                            embeddedConstants.put(jc, position);
                        } else if (jc instanceof TLABObjectHeaderConstant ohc) {
                            embeddedConstants.put(ohc.hub(), position);
                        } else {
                            throw VMError.shouldNotReachHereUnexpectedInput(jc);
                        }
                    } else {
                        embeddedConstants.put(ref.getConstant(), position);
                    }
                }
            }
            for (CompilationResult.CodeAnnotation codeAnnotation : compilationResult.getCodeAnnotations()) {
                if (codeAnnotation instanceof HostedImageHeapConstantPatch patch) {
                    embeddedConstants.put(patch.constant, position);
                }
            }
        }
    }

    public Map<Constant, Object> getEmbeddedConstants() {
        VMError.guarantee(embeddedConstants != null && !embeddedConstants.isEmpty(), "Embedded constants should already be computed and not yet released.");
        return Collections.unmodifiableMap(embeddedConstants);
    }

    private static <K, V> void forEachSorted(Map<K, V> map, Comparator<? super K> order, BiConsumer<K, V> action) {
        map.entrySet().stream().sorted(Map.Entry.comparingByKey(order)).forEachOrdered(entry -> action.accept(entry.getKey(), entry.getValue()));
    }

    public void addConstantsToHeap() {
        ImageHeapReasonSupport reasonSupport = imageHeap.reasonSupport;
        getEmbeddedConstants().forEach((constant, reason) -> {
            Object addReason = reason instanceof BytecodePosition position
                            ? reasonSupport.bytecodePosition(position)
                            : reason;
            addConstantToHeap(constant, addReason);
        });
        /*
         * Once all embedded constants have been added to the image heap, constantReasons and the
         * deterministic traversal order are no longer queried. Native code emission resolves
         * constants through NativeImageHeap, but some backends retain the embeddedConstants map,
         * including its reason values. The separate constantReasons map is always released.
         */
        if (!requiresEmbeddedConstantsAfterHeapConstruction()) {
            embeddedConstants = null;
        }
        constantReasons = null;
        deterministicCompilationUnitOrderForConstantLayout = null;
    }

    /**
     * Whether the backend still needs to distinguish embedded roots from other heap objects during
     * code generation. Overrides must retain the map until their last consumer has finished.
     */
    protected boolean requiresEmbeddedConstantsAfterHeapConstruction() {
        return false;
    }

    private void addConstantToHeap(Constant constant, Object reason) {
        if (constant instanceof SubstrateMethodPointerConstant) {
            /*
             * This constant represents a pointer to a method, and as such, should not be added to
             * the heap
             */
            return;
        }

        HostedType hostedType = imageHeap.hMetaAccess.lookupJavaType((JavaConstant) constant);
        if (!hostedType.isInstantiated()) {
            throw shouldNotReachHere("Non-instantiated type referenced by a compiled method: " + hostedType.getName() + "." +
                            (reason != null ? " Method: " + reason : ""));
        }
        imageHeap.addConstant((JavaConstant) constant, false, reason != null ? reason : constantReasons.get(constant));
    }

    public int getAlignedConstantsSize() {
        return ObjectLayout.singleton().alignUp(dataSection.getSectionSize());
    }

    public void buildRuntimeMetadata(DebugContext debug, SnippetReflectionProvider snippetReflectionProvider) {
        buildRuntimeMetadata(debug, snippetReflectionProvider, MethodRefSupport.createMethodPointer(getFirstCompilation().getLeft(), false), Word.signed(getCodeAreaSize()));
    }

    static class HostedConstantAccess extends ConstantAccess {
        private final SnippetReflectionProvider snippetReflection;

        HostedConstantAccess(SnippetReflectionProvider snippetReflection) {
            this.snippetReflection = snippetReflection;
        }

        @Override
        public JavaConstant forObject(Object object, boolean isCompressedReference) {
            if (object == null) {
                return isCompressedReference ? CompressedNullConstant.COMPRESSED_NULL : JavaConstant.NULL_POINTER;
            }
            JavaConstant constant = snippetReflection.forObject(object);
            if (constant instanceof CompressibleConstant compressible && isCompressedReference != compressible.isCompressed()) {
                return isCompressedReference ? compressible.compress() : compressible.uncompress();
            }
            return constant;
        }

        @Override
        public Object asObject(JavaConstant constant) {
            return snippetReflection.asObject(Object.class, constant);
        }
    }

    protected void buildRuntimeMetadata(DebugContext debug, SnippetReflectionProvider snippetReflection, CFunctionPointer firstMethod, UnsignedWord codeSize) {
        // Build run-time metadata.
        HostedFrameInfoCustomization frameInfoCustomization = new HostedFrameInfoCustomization();
        CodeInfoEncoder.Encoders encoders = new CodeInfoEncoder.Encoders(true, clazz -> {
            if (clazz != null) {
                Optional<HostedType> hostedType = imageHeap.hMetaAccess.optionalLookupJavaType(clazz);
                if (hostedType.isPresent()) {
                    boolean reachable = hostedType.get().getWrapped().isReachable();
                    VMError.guarantee(reachable, "Type added to the runtime metadata was seen by the analysis, but not marked as reachable: %s", clazz);
                } else {
                    throw VMError.shouldNotReachHere("Type added to the runtime metadata without being seen by the analysis: %s", clazz);
                }
            }
        }, false);
        HostedConstantAccess hostedConstantAccess = new HostedConstantAccess(snippetReflection);
        CodeInfoEncoder codeInfoEncoder = new CodeInfoEncoder(frameInfoCustomization, encoders, hostedConstantAccess);
        DeadlockWatchdog watchdog = ImageSingletons.lookup(DeadlockWatchdog.class);
        for (Pair<HostedMethod, CompilationResult> pair : getOrderedCompilations()) {
            encodeMethod(codeInfoEncoder, pair);
            watchdog.recordActivity();
        }

        HostedUniverse hUniverse = imageHeap.hUniverse;
        HostedMetaAccess hMetaAccess = imageHeap.hMetaAccess;
        RuntimeMetadataEncoder runtimeMetadataEncoder = ImageSingletons.lookup(ReflectionMetadataEncoderFactory.class).create(hUniverse.getSnippetReflection(), encoders, hMetaAccess);
        ReflectionHostedSupport reflectionSupport = ImageSingletons.lookup(ReflectionHostedSupport.class);

        /*
         * The reflection registries are filled by concurrent analysis tasks, and many of their keys
         * do not have a stable hash code. The encoding depends on the order in which elements are
         * added, so always add them in the order of the hosted universe.
         */
        Comparator<Class<?>> classOrder = Comparator.comparing(clazz -> hMetaAccess.lookupJavaType(clazz), HostedUniverse.TYPE_COMPARATOR);
        Comparator<AnalysisType> typeOrder = Comparator.comparing(type -> hUniverse.optionalLookup(type), Comparator.nullsFirst(HostedUniverse.TYPE_COMPARATOR));
        Comparator<AnalysisType[]> parameterTypesOrder = (types1, types2) -> Arrays.compare(types1, types2, typeOrder);
        Comparator<AnalysisMethod.Signature> signatureOrder = Comparator.comparing(AnalysisMethod.Signature::name).thenComparing(AnalysisMethod.Signature::parameterTypes, parameterTypesOrder);
        Comparator<AnalysisField> fieldOrder = Comparator.comparing(field -> hUniverse.lookup(field), HostedUniverse.FIELD_COMPARATOR);
        Comparator<AnalysisMethod> methodOrder = Comparator.comparing(method -> hUniverse.lookup(method), HostedUniverse.METHOD_COMPARATOR);

        Map<ResolvedJavaType, Set<ResolvedJavaType>> innerClasses = reflectionSupport.getReflectionInnerClasses();
        Set<?> heapDynamicHubs = reflectionSupport.getHeapDynamicHubs();
        for (HostedType type : hUniverse.getTypes()) {
            if (type.getWrapped().isReachable() && heapDynamicHubs.contains(type.getHub())) {
                ResolvedJavaType[] typeInnerClasses = innerClasses.getOrDefault(OriginalClassProvider.getOriginalType(type), Collections.emptySet()).stream() //
                                .sorted(Comparator.comparing(ResolvedJavaType::getName)).toArray(ResolvedJavaType[]::new);
                runtimeMetadataEncoder.addClassMetadata(type, typeInnerClasses);
            }
        }

        forEachSorted(reflectionSupport.getClassLookupErrors(), classOrder, (clazz, error) -> {
            HostedType type = hMetaAccess.lookupJavaType(clazz);
            runtimeMetadataEncoder.addClassLookupError(type, error);
        });

        Map<Class<?>, Throwable> declaredFieldLookupErrors = reflectionSupport.getDeclaredFieldLookupErrors();
        Map<Class<?>, Throwable> publicFieldLookupErrors = reflectionSupport.getPublicFieldLookupErrors();
        Set<Class<?>> fieldLookupErrorClasses = new HashSet<>(declaredFieldLookupErrors.keySet());
        fieldLookupErrorClasses.addAll(publicFieldLookupErrors.keySet());
        fieldLookupErrorClasses.stream().sorted(classOrder).forEachOrdered(clazz -> {
            HostedType type = hMetaAccess.lookupJavaType(clazz);
            runtimeMetadataEncoder.addFieldLookupErrors(type, declaredFieldLookupErrors.get(clazz), publicFieldLookupErrors.get(clazz));
        });

        Map<Class<?>, Throwable> declaredMethodLookupErrors = reflectionSupport.getDeclaredMethodLookupErrors();
        Map<Class<?>, Throwable> publicMethodLookupErrors = reflectionSupport.getPublicMethodLookupErrors();
        Set<Class<?>> methodLookupErrorClasses = new HashSet<>(declaredMethodLookupErrors.keySet());
        methodLookupErrorClasses.addAll(publicMethodLookupErrors.keySet());
        methodLookupErrorClasses.stream().sorted(classOrder).forEachOrdered(clazz -> {
            HostedType type = hMetaAccess.lookupJavaType(clazz);
            runtimeMetadataEncoder.addMethodLookupErrors(type, declaredMethodLookupErrors.get(clazz), publicMethodLookupErrors.get(clazz));
        });

        Map<Class<?>, Throwable> declaredConstructorLookupErrors = reflectionSupport.getDeclaredConstructorLookupErrors();
        Map<Class<?>, Throwable> publicConstructorLookupErrors = reflectionSupport.getPublicConstructorLookupErrors();
        Set<Class<?>> constructorLookupErrorClasses = new HashSet<>(declaredConstructorLookupErrors.keySet());
        constructorLookupErrorClasses.addAll(publicConstructorLookupErrors.keySet());
        constructorLookupErrorClasses.stream().sorted(classOrder).forEachOrdered(clazz -> {
            HostedType type = hMetaAccess.lookupJavaType(clazz);
            runtimeMetadataEncoder.addConstructorLookupErrors(type, declaredConstructorLookupErrors.get(clazz), publicConstructorLookupErrors.get(clazz));
        });

        forEachSorted(reflectionSupport.getRecordComponentLookupErrors(), classOrder, (clazz, error) -> {
            HostedType type = hMetaAccess.lookupJavaType(clazz);
            runtimeMetadataEncoder.addRecordComponentsLookupError(type, error);
        });

        EconomicSet<AnalysisField> includedFields = EconomicSet.create();
        EconomicSet<AnalysisMethod> includedMethods = EconomicSet.create();
        Map<AnalysisType, Map<AnalysisField, ConditionalRuntimeValue<Field>>> configurationFields = reflectionSupport.getReflectionFields();
        Map<AnalysisType, Map<AnalysisMethod, ConditionalRuntimeValue<Executable>>> configurationExecutables = reflectionSupport.getReflectionExecutables();

        forEachSorted(reflectionSupport.getHeapReflectionFields(), fieldOrder, ((analysisField, reflectField) -> {
            if (includedFields.add(analysisField)) {
                HostedField hostedField = hUniverse.lookup(analysisField);
                runtimeMetadataEncoder.addHeapAccessibleObjectMetadata(hostedField, reflectField,
                                configurationFields.getOrDefault(analysisField.getDeclaringClass(), Collections.emptyMap()).containsKey(analysisField));
            }
        }));

        forEachSorted(reflectionSupport.getHeapReflectionExecutables(), methodOrder, ((analysisMethod, reflectMethod) -> {
            if (includedMethods.add(analysisMethod)) {
                HostedMethod hostedMethod = hUniverse.lookup(analysisMethod);
                runtimeMetadataEncoder.addHeapAccessibleObjectMetadata(hostedMethod, reflectMethod,
                                configurationExecutables.getOrDefault(analysisMethod.getDeclaringClass(), Collections.emptyMap()).containsKey(analysisMethod));
            }
        }));

        forEachSorted(configurationFields, typeOrder, (_, classFields) -> forEachSorted(classFields, fieldOrder, (analysisField, reflectField) -> {
            if (includedFields.add(analysisField)) {
                HostedField hostedField = hUniverse.lookup(analysisField);
                runtimeMetadataEncoder.addReflectionFieldMetadata(hostedField, reflectField);
            }
        }));

        forEachSorted(configurationExecutables, typeOrder, (_, classMethods) -> forEachSorted(classMethods, methodOrder, (analysisMethod, reflectMethod) -> {
            if (includedMethods.add(analysisMethod)) {
                HostedMethod method = hUniverse.lookup(analysisMethod);
                JavaConstant accessor = reflectionSupport.getAccessor(analysisMethod);
                runtimeMetadataEncoder.addReflectionExecutableMetadata(method, reflectMethod, accessor);
            }
        }));

        for (AnalysisField analysisField : reflectionSupport.getHidingReflectionFields().stream().map(AnalysisField.class::cast).sorted(fieldOrder).toList()) {
            if (includedFields.add(analysisField)) {
                HostedType declaringType = hUniverse.lookup(analysisField.getDeclaringClass());
                String name = analysisField.getName();
                HostedType type = hUniverse.lookup(analysisField.getType());
                int modifiers = analysisField.getModifiers();
                runtimeMetadataEncoder.addHidingFieldMetadata(analysisField, declaringType, name, type, modifiers);
            }
        }

        for (AnalysisMethod analysisMethod : reflectionSupport.getHidingReflectionMethods().stream().map(AnalysisMethod.class::cast).sorted(methodOrder).toList()) {
            if (includedMethods.add(analysisMethod)) {
                HostedType declaringType = hUniverse.lookup(analysisMethod.getDeclaringClass());
                String name = analysisMethod.getName();
                HostedType[] parameterTypes = analysisMethod.getSignature().toParameterList(null).stream() //
                                .map(hUniverse::lookup) //
                                .toArray(HostedType[]::new);
                int modifiers = analysisMethod.getModifiers();
                HostedType returnType = hUniverse.lookup(analysisMethod.getSignature().getReturnType());
                runtimeMetadataEncoder.addHidingMethodMetadata(analysisMethod, declaringType, name, parameterTypes, modifiers, returnType);
            }
        }

        watchdog.recordActivity();

        if (SubstrateOptions.IncludeMethodData.getValue()) {
            for (HostedField field : hUniverse.getFields()) {
                if (field.isAccessed() && !includedFields.contains(field.getWrapped())) {
                    runtimeMetadataEncoder.addReachableFieldMetadata(field);
                }
            }

            for (HostedMethod method : hUniverse.getMethods()) {
                if (method.getWrapped().isReachable() && !method.getWrapped().isIntrinsicMethod() && !includedMethods.contains(method.getWrapped())) {
                    runtimeMetadataEncoder.addReachableExecutableMetadata(method);
                }
            }
        }

        if (throwMissingRegistrationErrors()) {
            forEachSorted(reflectionSupport.getNegativeFieldQueries(), typeOrder, (analysisType, fields) -> {
                HostedType hostedType = hUniverse.optionalLookup(analysisType);
                if (hostedType != null) {
                    for (String field : fields.stream().sorted().toList()) {
                        runtimeMetadataEncoder.addNegativeFieldQueryMetadata(hostedType, field);
                    }
                }
            });

            forEachSorted(reflectionSupport.getNegativeMethodQueries(), typeOrder, (analysisType, methodSignatures) -> {
                HostedType hostedType = hUniverse.optionalLookup(analysisType);
                if (hostedType != null) {
                    for (AnalysisMethod.Signature methodSignature : methodSignatures.stream().sorted(signatureOrder).toList()) {
                        HostedType[] parameterTypes = hUniverse.optionalLookup(methodSignature.parameterTypes());
                        if (parameterTypes != null) {
                            runtimeMetadataEncoder.addNegativeMethodQueryMetadata(hostedType, methodSignature.name(), parameterTypes);
                        }
                    }
                }
            });

            forEachSorted(reflectionSupport.getNegativeConstructorQueries(), typeOrder, (analysisType, constructorSignatures) -> {
                HostedType hostedType = hUniverse.optionalLookup(analysisType);
                if (hostedType != null) {
                    for (AnalysisType[] analysisParameterTypes : constructorSignatures.stream().sorted(parameterTypesOrder).toList()) {
                        HostedType[] parameterTypes = hUniverse.optionalLookup(analysisParameterTypes);
                        if (parameterTypes != null) {
                            runtimeMetadataEncoder.addNegativeConstructorQueryMetadata(hostedType, parameterTypes);
                        }
                    }
                }
            });
        }

        if (NativeImageOptions.PrintMethodHistogram.getValue()) {
            System.out.println("encoded deopt entry points                 ; " + frameInfoCustomization.numDeoptEntryPoints);
            System.out.println("encoded during call entry points           ; " + frameInfoCustomization.numDuringCallEntryPoints);
        }

        HostedImageCodeInfo imageCodeInfo = installCodeInfo(snippetReflection, firstMethod, codeSize, codeInfoEncoder, runtimeMetadataEncoder, watchdog);

        if (ImageSingletons.contains(CallStackFrameMethodInfo.class)) {
            ImageSingletons.lookup(CallStackFrameMethodInfo.class).initialize(encoders, hMetaAccess);
        }

        if (InterpreterSupport.isEnabled()) {
            // Required to precisely obtain the associated interpreter method from a compiled stack
            // frame.
            InterpreterHostedSupport.singleton().buildMethodIdMapping(encoders.getEncodedMethods());
        }

        if (CodeInfoEncoder.Options.CodeInfoEncoderCounters.getValue()) {
            System.out.println("****Start Code Info Encoder Counters****");
            for (Counter counter : ImageSingletons.lookup(CodeInfoEncoder.Counters.class).group.getCounters()) {
                System.out.println(counter.getName() + " ; " + counter.getValue());
            }
            System.out.println("****End Code Info Encoder Counters****");
        }

        if (Options.VerifyDeoptimizationEntryPoints.getValue()) {
            /*
             * Missing deoptimization entry points lead to hard-to-debug transient failures, so we
             * want the verification on all the time and not just when assertions are on.
             */
            verifyDeoptEntries(imageCodeInfo, hostedConstantAccess);
        }

        assert verifyMethods(debug, hUniverse, codeInfoEncoder, imageCodeInfo, hostedConstantAccess);
    }

    /**
     * Releases debug payload after all {@code afterCompilation} feature callbacks have consumed
     * it. Runtime code info has already been encoded by this point. Reconstructing standard
     * infopoints adds some allocation work, and this cleanup makes {@code afterCompilation} the
     * final supported consumer boundary unless native debug-info generation or compiler dumps need
     * the payload later.
     */
    public void clearCompilationDebugInfo() {
        if (SubstrateOptions.useDebugInfoGeneration()) {
            return;
        }
        /*
         * The post-patching dump can disassemble code and read infopoint debug annotations. Retain
         * them whenever dumping is configured: the filter may only enable a later scope, and CFG
         * dumps can be requested without PrintBackendCFG through CodeGen/CodeInstall filters.
         */
        if (DebugOptions.Dump.getValue(HostedOptionValues.singleton().get()) != null) {
            return;
        }
        for (Pair<HostedMethod, CompilationResult> pair : getOrderedCompilations()) {
            pair.getRight().clearInfopointDebugInfo();
        }
    }

    protected HostedImageCodeInfo installCodeInfo(SnippetReflectionProvider snippetReflection, CFunctionPointer firstMethod, UnsignedWord codeSize, CodeInfoEncoder codeInfoEncoder,
                    RuntimeMetadataEncoder runtimeMetadataEncoder, DeadlockWatchdog watchdog) {
        HostedImageCodeInfo imageCodeInfo = CodeInfoTable.getCurrentLayerImageCodeCache().getHostedImageCodeInfo();
        codeInfoEncoder.encodeAllAndInstall(imageCodeInfo, new HostedInstantReferenceAdjuster(snippetReflection), watchdog::recordActivity);
        runtimeMetadataEncoder.encodeAllAndInstall();
        imageCodeInfo.setCodeStart(firstMethod);
        imageCodeInfo.setCodeSize(codeSize);
        imageCodeInfo.setDataOffset(codeSize);
        imageCodeInfo.setDataSize(Word.zero()); // (only for data immediately after code)
        imageCodeInfo.setCodeAndDataMemorySize(codeSize);
        imageCodeInfo.setRelativeIPOffset(Word.zero());
        return imageCodeInfo;
    }

    protected void encodeMethod(CodeInfoEncoder codeInfoEncoder, Pair<HostedMethod, CompilationResult> pair) {
        final HostedMethod method = pair.getLeft();
        final CompilationResult compilation = pair.getRight();
        codeInfoEncoder.addMethod(method, compilation, method.getCodeAddressOffset(), codeSizeFor(method));
    }

    private void verifyDeoptEntries(CodeInfo codeInfo, ConstantAccess constantAccess) {
        boolean hasError = false;
        List<Entry<AnalysisMethod, Map<Long, DeoptSourceFrameInfo>>> deoptEntries = new ArrayList<>(SubstrateCompilationDirectives.singleton().getDeoptEntries().entrySet());
        deoptEntries.sort(Comparator.comparing(e -> e.getKey().format("%H.%n(%p)")));

        for (Entry<AnalysisMethod, Map<Long, DeoptSourceFrameInfo>> entry : deoptEntries) {
            HostedMethod method = imageHeap.hUniverse.lookup(entry.getKey().getMethodVariant(MethodVariant.ORIGINAL_METHOD));

            if (method.hasCalleeSavedRegisters()) {
                System.out.println("DeoptEntry has callee saved registers: " + method.format("%H.%n(%p)"));
                hasError = true;
            }

            List<Entry<Long, DeoptSourceFrameInfo>> sourceFrameInfos = new ArrayList<>(entry.getValue().entrySet());
            sourceFrameInfos.sort(Comparator.comparingLong(Entry::getKey));

            for (Entry<Long, DeoptSourceFrameInfo> sourceFrameInfo : sourceFrameInfos) {
                hasError = verifyDeoptEntry(codeInfo, method, sourceFrameInfo, constantAccess) || hasError;
            }
        }
        if (hasError) {
            VMError.shouldNotReachHere("Verification of deoptimization entry points failed");
        }
    }

    private static boolean verifyDeoptEntry(CodeInfo codeInfo, HostedMethod method, Entry<Long, DeoptSourceFrameInfo> sourceFrameInfo, ConstantAccess constantAccess) {
        int deoptOffsetInImage = method.getImageCodeDeoptOffset();
        long encodedBci = sourceFrameInfo.getKey();

        if (sourceFrameInfo.getValue() == DeoptSourceFrameInfo.INVALID_DEOPT_SOURCE_FRAME) {
            return error(method, encodedBci, "Incompatible source frames; multiple frames with different sizes of locals, locks, and/or stack values exist");
        }

        if (deoptOffsetInImage <= 0) {
            return error(method, encodedBci, "entry point method not compiled");
        }

        CodeInfoQueryResult result = new CodeInfoQueryResult();
        long relativeIP = CodeInfoAccess.lookupDeoptimizationEntrypoint(codeInfo, deoptOffsetInImage, encodedBci, result, constantAccess);
        if (relativeIP < 0) {
            return error(method, encodedBci, "entry point not found");
        }
        FrameInfoQueryResult targetFrame = result.getFrameInfo();
        if (targetFrame == null || !targetFrame.isDeoptEntry() || targetFrame.getEncodedBci() != encodedBci) {
            return error(method, encodedBci, "entry point found, but wrong property");
        }

        /*
         * All DeoptEntries not corresponding to exception objects must have an exception handler.
         */
        boolean hasExceptionHandler = result.getExceptionOffset() != 0;
        switch (targetFrame.getStackState()) {
            case BeforePop:
            case AfterPop:
                if (!hasExceptionHandler) {
                    return error(method, encodedBci, "no exception handler registered for deopt entry");
                }
                break;
            case Rethrow:
                if (hasExceptionHandler) {
                    return error(method, encodedBci, "exception handler registered for rethrowException");
                }
                break;
            default:
                return error(method, encodedBci, "invalid encoded bci");
        }

        /*
         * Validating the sizes of the source and target frames match.
         */

        DeoptSourceFrameInfo sourceFrame = sourceFrameInfo.getValue();
        FrameInfoQueryResult.ValueInfo[] targetValues = targetFrame.getValueInfos();
        List<JavaKind> sourceKinds = Arrays.asList(sourceFrame.expectedKinds);
        if (targetFrame.getNumLocals() != sourceFrame.numLocals || targetFrame.getNumStack() != sourceFrame.numStack || targetFrame.getNumLocks() != sourceFrame.numLocks) {
            StringBuilder errorMessage = new StringBuilder();
            errorMessage.append("Mismatch between number of expected values in target and source.").append(System.lineSeparator());
            errorMessage.append(String.format("Target: locals-%d, stack-%d, locks-%d.%n", targetFrame.getNumLocals(), targetFrame.getNumStack(), targetFrame.getNumLocks()));
            appendFrameInfo(errorMessage, true, Arrays.stream(targetValues).map(FrameInfoQueryResult.ValueInfo::getKind).collect(Collectors.toList()));
            errorMessage.append(String.format("Source: locals-%d, stack-%d, locks-%d.%n", sourceFrame.numLocals, sourceFrame.numStack, sourceFrame.numLocks));
            appendFrameInfo(errorMessage, false, sourceKinds);
            return error(method, encodedBci, errorMessage.toString());
        }

        /*
         * Validating the value kinds expected by the target frame is a subset of the source frame.
         */

        boolean validTarget = true;
        for (int i = 0; i < targetValues.length; i++) {
            JavaKind targetKind = targetValues[i].getKind();
            if (targetKind != JavaKind.Illegal) {
                if (targetKind != sourceKinds.get(i)) {
                    validTarget = false;
                    break;
                }
            }
        }

        if (!validTarget) {
            StringBuilder errorMessage = new StringBuilder();
            errorMessage.append(String.format("Deoptimization source frame is not a superset of the target frame.%n"));
            appendFrameInfo(errorMessage, true, Arrays.stream(targetValues).map(FrameInfoQueryResult.ValueInfo::getKind).collect(Collectors.toList()));
            appendFrameInfo(errorMessage, false, sourceKinds);
            return error(method, encodedBci, errorMessage.toString());
        }
        return false;
    }

    private static void appendFrameInfo(StringBuilder builder, boolean isTarget, List<JavaKind> javaKinds) {
        builder.append(String.format("***%s Frame***%n", isTarget ? "Target" : "Source"));
        for (int i = 0; i < javaKinds.size(); i++) {
            builder.append(String.format("index %d: %s%n", i, javaKinds.get(i)));
        }
    }

    private static boolean error(HostedMethod method, long encodedBci, String msg) {
        System.out.println(method.format("%H.%n(%p)") + ", encodedBci " + encodedBci + " (bci " + FrameInfoDecoder.readableBci(encodedBci) + "):" + System.lineSeparator() + msg);
        return true;
    }

    protected boolean verifyMethods(DebugContext debug, HostedUniverse hUniverse, CodeInfoEncoder codeInfoEncoder, CodeInfo codeInfo, ConstantAccess constantAccess) {
        /*
         * Run method verification in parallel to reduce computation time.
         */
        BigBang bb = hUniverse.getBigBang();
        CompletionExecutor executor = new CompletionExecutor(debug, bb);
        try {
            executor.init();
            executor.start();
            for (Pair<HostedMethod, CompilationResult> pair : getOrderedCompilations()) {
                HostedMethod method = pair.getLeft();
                executor.execute(_ -> CodeInfoEncoder.verifyMethod(method, pair.getRight(), method.getCodeAddressOffset(), codeSizeFor(method), codeInfo, constantAccess));
            }
            executor.complete();
        } catch (InterruptedException e) {
            throw VMError.shouldNotReachHere("Failed to verify methods");
        }
        codeInfoEncoder.verifyFrameInfo(codeInfo);
        return true;
    }

    /**
     * Patches and writes code, optionally releasing code-emission state. Callers may request release
     * only when no later consumers such as debug-info generation or platform unwind metadata remain.
     * Backends may release each compilation immediately after writing it, while relocations are
     * accumulating, or retain their own patching and writing phases internally.
     */
    public abstract void patchAndWriteCode(DebugContext debug, RelocatableBuffer buffer, ObjectFile objectFile, boolean releaseCodeEmissionState);

    /**
     * Clears per-compilation state after all target code bytes and relocation records have been
     * emitted. Callers must first exclude later consumers such as debug-info generation and
     * platform unwind metadata.
     */
    protected static void clearCodeEmissionState(List<Pair<HostedMethod, CompilationResult>> compilations) {
        for (Pair<HostedMethod, CompilationResult> pair : compilations) {
            pair.getRight().clearCodeEmissionState();
        }
    }

    public void writeConstants(NativeImageHeapWriter writer, RelocatableBuffer buffer) {
        dataSection.buildDataSection(buffer.getByteBuffer(), (position, constant) -> {
            if (constant instanceof TLABObjectHeaderConstant objectHeaderConstant) {
                writeTLABObjectHeader(buffer, position, objectHeaderConstant);
            } else {
                writer.writeReference(buffer, position, (JavaConstant) constant, "VMConstant: " + constant);
            }
        });
    }

    protected final void writeTLABObjectHeader(RelocatableBuffer buffer, int position, TLABObjectHeaderConstant constant) {
        JavaConstant hub = constant.hub();
        long hubOffsetFromHeapBase = imageHeap.getConstantInfo(hub).getOffset();
        VMError.guarantee(hubOffsetFromHeapBase != 0, "hub must be non-null: %s", hub);
        long targetValue = Heap.getHeap().getObjectHeader().encodeAsTLABObjectHeader(hubOffsetFromHeapBase);
        if (constant.getJavaKind() == JavaKind.Long) {
            buffer.getByteBuffer().putLong(position, targetValue);
        } else {
            buffer.getByteBuffer().putInt(position, NumUtil.safeToUInt(targetValue));
        }
    }

    public abstract NativeTextSectionImpl getTextSectionImpl(RelocatableBuffer buffer, ObjectFile objectFile, NativeImageCodeCache codeCache);

    public Path[] getCCInputFiles(Path tempDirectory, String imageName) {
        return new Path[]{tempDirectory.resolve(imageName + ObjectFile.getFilenameSuffix())};
    }

    public abstract List<ObjectFile.Symbol> getSymbols(ObjectFile objectFile);

    public void printCompilationResults() {
        String reportsPath = SubstrateOptions.reportsPath();
        ReportUtils.report("compilation results", reportsPath, "universe_compilation", "txt", this::printCompilationResults);
    }

    private void printCompilationResults(PrintWriter writer) {

        writer.println("--- compiled methods");
        for (Pair<HostedMethod, CompilationResult> pair : getOrderedCompilations()) {
            HostedMethod method = pair.getLeft();
            CompilationResult result = pair.getRight();
            writer.format("%8d %5d %s: frame %d%n", method.getCodeAddressOffset(), result.getTargetCodeSize(), method.getQualifiedName(), result.getTotalFrameSize());
        }
        writer.println("--- vtables:");
        for (HostedType type : imageHeap.hUniverse.getTypes()) {
            HostedMethod[] vtable = type.getVTable();
            for (int i = 0; i < vtable.length; i++) {
                HostedMethod method = vtable[i];
                if (method != null) {
                    CompilationResult comp = compilationResultFor(vtable[i]);
                    if (comp != null) {
                        writer.format("%d %s @ %d: %s = 0x%x%n", type.getTypeID(), type.toJavaName(false), i, method.format("%r %n(%p)"), method.getCodeAddressOffset());
                    }
                }
            }
        }

    }

    private static final class HostedFrameInfoCustomization extends FrameInfoEncoder.SourceFieldsFromMethod {
        int numDeoptEntryPoints;
        int numDuringCallEntryPoints;

        @Override
        protected Class<?> getDeclaringJavaClass(ResolvedJavaMethod method) {
            HostedType type = (HostedType) method.getDeclaringClass();
            assert type.getWrapped().isReachable() : "Declaring class not marked as used, therefore the DynamicHub is not initialized properly: " + method.format("%H.%n(%p)");
            return type.getJavaClass();
        }

        @Override
        protected int computeSourceMethodFlags(ResolvedJavaMethod method, boolean isHidden, boolean isLambdaFormCompiled) {
            return FrameSourceInfo.MethodFlags.computeSourceMethodFlags(method.getModifiers(), isHidden, isLambdaFormCompiled, isInterpreterBytecodeHandlerStub(method));
        }

        private static boolean isInterpreterBytecodeHandlerStub(ResolvedJavaMethod method) {
            return InterpreterSupport.isEnabled() && InterpreterHostedSupport.singleton().isInterpreterBytecodeHandlerStub(method);
        }

        @Override
        protected boolean storeDeoptTargetMethod() {
            return false;
        }

        @Override
        protected void recordFrame(ResolvedJavaMethod method, Infopoint infopoint, boolean isDeoptEntry) {
            super.recordFrame(method, infopoint, isDeoptEntry);

            if (isDeoptEntry) {
                /* Collect number of entry points for later printing of statistics. */
                if (infopoint instanceof DeoptEntryInfopoint) {
                    numDeoptEntryPoints++;
                } else if (infopoint instanceof Call) {
                    numDuringCallEntryPoints++;
                } else {
                    throw shouldNotReachHereUnexpectedInput(infopoint); // ExcludeFromJacocoGeneratedReport
                }
            }
        }

        @Override
        protected boolean includeLocalValues(ResolvedJavaMethod method, Infopoint infopoint, boolean isDeoptEntry) {
            if (isDeoptEntry || ((HostedMethod) method).compilationInfo.canDeoptForTesting() || isInterpreterBytecodeHandlerStub(method)) {
                /*
                 * Need to restore locals from deoptimization source, or preserve the threaded
                 * handler arguments used by stack walking.
                 */
                return true;
            }

            BytecodeFrame topFrame = infopoint.debugInfo.frame();
            for (BytecodeFrame frame = topFrame; frame != null; frame = frame.caller()) {
                if (SubstrateCompilationDirectives.singleton().isFrameInformationRequired(frame.getMethod()) || isInterpreterBytecodeHandlerStub(frame.getMethod())) {
                    /*
                     * Somewhere in the inlining hierarchy is a method for which frame information
                     * was explicitly requested, or a threaded handler stub whose inlined Java
                     * handler owns the BCI needed during stack walking. For simplicity, we output
                     * frame information for all methods in the inlining chain.
                     *
                     * We require frame information, for example, for frames that must be visible to
                     * SubstrateStackIntrospection.
                     */
                    return true;
                }
            }

            return false;
        }

        @Override
        protected FrameInfoEncoder.ValueRetentionPolicy getValueRetentionPolicy(ResolvedJavaMethod method, Infopoint infopoint, boolean isDeoptEntry) {
            return FrameInfoRetention.getValueRetentionPolicy((HostedMethod) method, isDeoptEntry, infopoint.debugInfo.frame());
        }

        @Override
        protected boolean isDeoptEntry(ResolvedJavaMethod method, CompilationResult compilation, Infopoint infopoint) {
            return DeoptimizationUtils.isDeoptEntry((HostedMethod) method, compilation, infopoint);
        }
    }

    public interface RuntimeMetadataEncoder {
        void addClassMetadata(HostedType type, ResolvedJavaType[] reflectionClasses);

        void addReflectionFieldMetadata(HostedField sharedField, ConditionalRuntimeValue<Field> reflectField);

        void addReflectionExecutableMetadata(HostedMethod sharedMethod, ConditionalRuntimeValue<Executable> reflectMethod, JavaConstant accessor);

        void addHeapAccessibleObjectMetadata(WrappedElement hostedElement, AccessibleObject object, boolean registered);

        void addHidingFieldMetadata(AnalysisField analysisField, HostedType declType, String name, HostedType type, int modifiers);

        void addHidingMethodMetadata(AnalysisMethod analysisMethod, HostedType declType, String name, HostedType[] paramTypes, int modifiers, HostedType returnType);

        void addReachableFieldMetadata(HostedField field);

        void addReachableExecutableMetadata(HostedMethod method);

        void addNegativeFieldQueryMetadata(HostedType declaringClass, String fieldName);

        void addNegativeMethodQueryMetadata(HostedType declaringClass, String methodName, HostedType[] parameterTypes);

        void addNegativeConstructorQueryMetadata(HostedType declaringClass, HostedType[] parameterTypes);

        void addClassLookupError(HostedType declaringClass, Throwable exception);

        void addFieldLookupErrors(HostedType declaringClass, Throwable declaredException, Throwable publicException);

        void addMethodLookupErrors(HostedType declaringClass, Throwable declaredException, Throwable publicException);

        void addConstructorLookupErrors(HostedType declaringClass, Throwable declaredException, Throwable publicException);

        void addRecordComponentsLookupError(HostedType declaringClass, Throwable exception);

        void encodeAllAndInstall();

        Method getRoot = ReflectionUtil.lookupMethod(AccessibleObject.class, "getRoot");

        static AccessibleObject getHolder(AccessibleObject accessibleObject) {
            try {
                AccessibleObject root = (AccessibleObject) getRoot.invoke(accessibleObject);
                return root == null ? accessibleObject : root;
            } catch (InvocationTargetException | IllegalAccessException e) {
                throw VMError.shouldNotReachHere(e);
            }
        }

    }

    public interface ReflectionMetadataEncoderFactory {
        RuntimeMetadataEncoder create(SnippetReflectionProvider snippetReflection, CodeInfoEncoder.Encoders encoders, HostedMetaAccess hMetaAccess);
    }
}
