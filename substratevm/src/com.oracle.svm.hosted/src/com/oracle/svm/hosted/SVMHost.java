/*
 * Copyright (c) 2016, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.graalvm.collections.EconomicSet;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.c.constant.CConstant;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.word.impl.Word.Operation;

import com.oracle.graal.pointsto.BigBang;
import com.oracle.graal.pointsto.PointsToAnalysis;
import com.oracle.graal.pointsto.api.HostVM;
import com.oracle.graal.pointsto.constraints.UnsupportedFeatureException;
import com.oracle.graal.pointsto.constraints.UnsupportedPlatformException;
import com.oracle.graal.pointsto.flow.AnalysisParsedGraph.GraphMetadata;
import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.graal.pointsto.meta.AnalysisMetaAccess;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.graal.pointsto.meta.AnalysisUniverse;
import com.oracle.graal.pointsto.meta.BaseLayerType;
import com.oracle.graal.pointsto.meta.HostedProviders;
import com.oracle.graal.pointsto.phases.InlineBeforeAnalysisGraphDecoder;
import com.oracle.graal.pointsto.phases.InlineBeforeAnalysisPolicy;
import com.oracle.graal.pointsto.util.AnalysisError;
import com.oracle.svm.common.meta.MethodVariant;
import com.oracle.svm.core.MissingRegistrationSupport;
import com.oracle.svm.core.NeverInlineTrivial;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateOptions.OptimizationLevel;
import com.oracle.svm.core.annotate.Delete;
import com.oracle.svm.core.annotate.InjectAccessors;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.code.FactoryMethodMarker;
import com.oracle.svm.core.encoder.SymbolEncoder;
import com.oracle.svm.core.graal.meta.SubstrateForeignCallLinkage;
import com.oracle.svm.core.graal.meta.SubstrateForeignCallsProvider;
import com.oracle.svm.core.graal.stackvalue.StackValueNode;
import com.oracle.svm.core.heap.Target_java_lang_ref_Reference;
import com.oracle.svm.core.hub.PredefinedClassesSupport;
import com.oracle.svm.core.imagelayer.DynamicImageLayerInfo;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.interpreter.InterpreterSupport;
import com.oracle.svm.core.stringformat.StringFormatPhase;
import com.oracle.svm.core.thread.ContinuationSupport;
import com.oracle.svm.core.threadlocal.VMThreadLocalInfo;
import com.oracle.svm.core.threadlocal.VMThreadLocalSupport;
import com.oracle.svm.core.util.Counter;
import com.oracle.svm.core.util.HostedStringDeduplication;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.guest.staging.core.heap.StoredContinuation;
import com.oracle.svm.guest.staging.core.heap.UnknownClass;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.DynamicHubCompanion;
import com.oracle.svm.guest.staging.hub.HubType;
import com.oracle.svm.guest.staging.hub.ReferenceType;
import com.oracle.svm.hosted.analysis.SVMParsingSupport;
import com.oracle.svm.hosted.c.libc.HostedLibCBase;
import com.oracle.svm.hosted.classinitialization.ClassInitializationFeature;
import com.oracle.svm.hosted.classinitialization.ClassInitializationOptions;
import com.oracle.svm.hosted.classinitialization.ClassInitializationSupport;
import com.oracle.svm.hosted.classinitialization.SimulateClassInitializerSupport;
import com.oracle.svm.hosted.code.CEntryPointGuestValue;
import com.oracle.svm.hosted.code.InliningUtilities;
import com.oracle.svm.hosted.code.SubstrateCompilationDirectives;
import com.oracle.svm.hosted.code.UninterruptibleAnnotationChecker;
import com.oracle.svm.hosted.dynamicaccessinference.ConstantExpressionRegistry;
import com.oracle.svm.hosted.dynamicaccessinference.StrictDynamicAccessInferenceFeature;
import com.oracle.svm.hosted.fieldfolding.StaticFinalFieldFoldingPhase;
import com.oracle.svm.hosted.heap.PodSupport;
import com.oracle.svm.hosted.imagelayer.HostedDynamicLayerInfo;
import com.oracle.svm.hosted.imagelayer.HostedImageLayerBuildingSupport;
import com.oracle.svm.hosted.imagelayer.LayeredStaticFieldSupport;
import com.oracle.svm.hosted.imagelayer.SVMImageLayerLoader;
import com.oracle.svm.hosted.meta.HostedField;
import com.oracle.svm.hosted.meta.HostedType;
import com.oracle.svm.hosted.meta.HostedUniverse;
import com.oracle.svm.hosted.meta.PatchedWordConstant;
import com.oracle.svm.hosted.phases.AnalysisGraphBuilderPhase;
import com.oracle.svm.hosted.phases.DynamicAccessMarkingPhase;
import com.oracle.svm.hosted.phases.ImplicitAssertionsPhase;
import com.oracle.svm.hosted.phases.InlineBeforeAnalysisGraphDecoderImpl;
import com.oracle.svm.hosted.phases.InlineBeforeAnalysisPolicyImpl;
import com.oracle.svm.hosted.phases.InlineBeforeAnalysisPolicyUtils;
import com.oracle.svm.hosted.sboutlining.SBOutliningFeature;
import com.oracle.svm.hosted.sboutlining.SBOutliningPhase;
import com.oracle.svm.hosted.substitute.AnnotationSubstitutionProcessor;
import com.oracle.svm.hosted.substitute.AutomaticUnsafeTransformationSupport;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.NeverStrengthenGraphWithConstants;
import com.oracle.svm.shared.meta.GuaranteeFolded;
import com.oracle.svm.shared.meta.GuestFold;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.option.SubstrateOptionsParser;
import com.oracle.svm.shared.util.LogUtils;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.GuestAnnotationAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.OriginalClassProvider;
import com.oracle.svm.util.OriginalFieldProvider;
import com.oracle.svm.util.OriginalMethodProvider;

import jdk.graal.compiler.annotation.AnnotationValueSupport;
import jdk.graal.compiler.api.replacements.Fold;
import jdk.graal.compiler.core.common.spi.ForeignCallDescriptor;
import jdk.graal.compiler.core.common.spi.ForeignCallsProvider;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.debug.MethodFilter;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.Node.NodeIntrinsic;
import jdk.graal.compiler.hotspot.word.HotSpotOperation;
import jdk.graal.compiler.java.GraphBuilderPhase.Instance;
import jdk.graal.compiler.java.LambdaUtils;
import jdk.graal.compiler.nodes.StaticDeoptimizingNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.extended.FieldOffsetProvider;
import jdk.graal.compiler.nodes.extended.RawStoreNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration;
import jdk.graal.compiler.nodes.graphbuilderconf.IntrinsicContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins;
import jdk.graal.compiler.nodes.java.AbstractUnsafeCompareAndSwapNode;
import jdk.graal.compiler.nodes.java.AtomicReadAndAddNode;
import jdk.graal.compiler.nodes.java.AtomicReadAndWriteNode;
import jdk.graal.compiler.nodes.java.StoreFieldNode;
import jdk.graal.compiler.options.Option;
import jdk.graal.compiler.options.OptionKey;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.OptimisticOptimizations;
import jdk.graal.compiler.phases.common.BoxNodeIdentityPhase;
import jdk.graal.compiler.phases.common.CanonicalizerPhase;
import jdk.graal.compiler.virtual.phases.ea.PartialEscapePhase;
import jdk.graal.compiler.vmaccess.InvocationException;
import jdk.internal.loader.NativeLibraries;
import jdk.internal.vm.annotation.DontInline;
import jdk.internal.vm.annotation.ForceInline;
import jdk.internal.vm.annotation.Stable;
import jdk.vm.ci.meta.ConstantReflectionProvider;
import jdk.vm.ci.meta.DeoptimizationReason;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.annotation.Annotated;
import jdk.vm.ci.runtime.JVMCI;

public class SVMHost extends HostVM {
    private final ConcurrentHashMap<AnalysisType, JavaConstant> typeToHub = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<JavaConstant, AnalysisType> hubToType = new ConcurrentHashMap<>();
    private final boolean verifyNamingConventions;

    public enum UsageKind {
        Instantiated,
        Reachable
    }

    private final Map<String, Set<UsageKind>> forbiddenTypes;
    private final Platform platform;
    private final ImageClassLoader loader;
    private final ClassInitializationSupport classInitializationSupport;
    private final LinkAtBuildTimeSupport linkAtBuildTimeSupport;
    private final HostedStringDeduplication stringTable;
    private final AutomaticUnsafeTransformationSupport automaticUnsafeTransformations;

    /**
     * Optionally keep the Graal graphs alive during analysis. This increases the memory footprint
     * and should therefore never be enabled in production.
     */
    private ConcurrentMap<AnalysisMethod, StructuredGraph> analysisGraphs;

    /*
     * Information that is collected from the Graal graphs parsed during analysis, so that we do not
     * need to keep the whole graphs alive.
     */
    private final ConcurrentMap<AnalysisMethod, Boolean> containsStackValueNode = new ConcurrentHashMap<>();
    private final ConcurrentMap<AnalysisMethod, Boolean> analysisTrivialMethods = new ConcurrentHashMap<>();

    private final Set<AnalysisField> finalFieldsInitializedOutsideOfConstructor = ConcurrentHashMap.newKeySet();
    /**
     * We do not allow the folding of arbitrary {@link Stable} fields if the analysis has not
     * finished yet as it leads to non-deterministic results, because the initialization code often
     * runs in parallel with the analysis, creating race conditions. However, we need to allow the
     * folding of {@link Stable} fields in some cases to improve analysis precision. If we know that
     * such fields are initialized before parsing any method that reads their values, the analysis
     * results should still be deterministic.
     */
    private final Set<AnalysisField> stableFieldsToFoldBeforeAnalysis = ConcurrentHashMap.newKeySet();
    private final MethodVariantsAnalysisPolicy methodVariantsAnalysisPolicy;
    private final SVMParsingSupport parsingSupport;
    private final InlineBeforeAnalysisPolicy inlineBeforeAnalysisPolicy;

    private final AnnotationSubstitutionProcessor annotationSubstitutions;
    private final MissingRegistrationSupport missingRegistrationSupport;

    private final SymbolEncoder encoder = SymbolEncoder.singleton();

    private com.oracle.svm.hosted.c.NativeLibraries nativeLibraries;
    private Collection<Path> allStaticLibNames;

    private final int layerId;
    private final boolean buildingImageLayer = ImageLayerBuildingSupport.buildingImageLayer();
    private final boolean buildingInitialLayer = ImageLayerBuildingSupport.buildingInitialLayer();
    private final boolean buildingSharedLayer = ImageLayerBuildingSupport.buildingSharedLayer();
    private final boolean buildingExtensionLayer = ImageLayerBuildingSupport.buildingExtensionLayer();

    // All elements below are from the host VM universe, not the analysis universe

    /**
     * Contains fields that should be kept as closed in an open-world analysis. In general these are
     * fields that should not be written to because, e.g., they need to be folded in the base image.
     */
    private final EconomicSet<ResolvedJavaField> closedWorldFields;

    /**
     * Some modules contain native methods that should never be in the image, as they are either
     * hosted only, or currently unsupported in layered images.
     */
    protected final EconomicSet<Module> sharedLayerForbiddenModules;

    private final ResolvedJavaType optionKeyType;
    private final ResolvedJavaType featureType;

    private final Boolean optionAllowUnsafeAllocationOfAllInstantiatedTypes = SubstrateOptions.AllowUnsafeAllocationOfAllInstantiatedTypes.getValue();
    private final boolean isClosedTypeWorld = SubstrateOptions.useClosedTypeWorld();
    private final LayeredStaticFieldSupport layeredStaticFieldSupport;
    private final MetaAccessProvider originalMetaAccess;
    private final ResolvedJavaMethod dynamicHubConstructor;
    private final ResolvedJavaMethod dynamicHubSetCanUnsafeAllocate;
    private final ResolvedJavaMethod computeReferenceType;

    private final ConstantExpressionRegistry constantExpressionRegistry;

    private final boolean trackDynamicAccess;
    private DynamicAccessMethodLookupSupport dynamicAccessMethodLookupSupport = null;

    @SuppressWarnings("this-escape")
    public SVMHost(OptionValues options, ImageClassLoader loader, ClassInitializationSupport classInitializationSupport, AnnotationSubstitutionProcessor annotationSubstitutions,
                    MissingRegistrationSupport missingRegistrationSupport) {
        super(options, loader.getClassLoader());
        this.loader = loader;
        this.classInitializationSupport = classInitializationSupport;
        this.annotationSubstitutions = annotationSubstitutions;
        this.missingRegistrationSupport = missingRegistrationSupport;
        this.originalMetaAccess = GuestAccess.get().getProviders().getMetaAccess();
        /*
         * Resolve the constructor before hub creation starts, including the bootstrap hubs for Object and
         * Cloneable. The constructor belongs to the original guest type, not the analysis universe.
         */
        ResolvedJavaType dynamicHubType = originalMetaAccess.lookupJavaType(DynamicHub.class);
        this.dynamicHubConstructor = JVMCIReflectionUtil.getDeclaredConstructor(false, originalMetaAccess, dynamicHubType,
                        Class.class, String.class, byte.class, ReferenceType.class, DynamicHub.class, DynamicHub.class, boolean.class,
                        String.class, int.class, short.class, ClassLoader.class, boolean.class,
                        Class.class, String.class, Object.class, String.class, int.class);
        this.dynamicHubSetCanUnsafeAllocate = JVMCIReflectionUtil.getUniqueDeclaredMethod(dynamicHubType, "setCanUnsafeAllocate");
        this.computeReferenceType = JVMCIReflectionUtil.getUniqueDeclaredMethod(originalMetaAccess, ReferenceType.class, "computeReferenceType", Class.class);
        this.stringTable = HostedStringDeduplication.singleton();
        this.forbiddenTypes = setupForbiddenTypes(options);
        this.automaticUnsafeTransformations = new AutomaticUnsafeTransformationSupport(options, annotationSubstitutions, loader);
        this.platform = loader.platform;
        this.linkAtBuildTimeSupport = LinkAtBuildTimeSupport.singleton();
        if (ImageSingletons.contains(MethodVariantsAnalysisPolicy.class)) {
            methodVariantsAnalysisPolicy = ImageSingletons.lookup(MethodVariantsAnalysisPolicy.class);
        } else {
            /* Install the default so no other policy can be installed. */
            ImageSingletons.add(MethodVariantsAnalysisPolicy.class, DEFAULT_METHOD_VARIANTS_ANALYSIS_POLICY);
            methodVariantsAnalysisPolicy = DEFAULT_METHOD_VARIANTS_ANALYSIS_POLICY;
        }
        InlineBeforeAnalysisPolicyUtils inliningUtils = new InlineBeforeAnalysisPolicyUtils();
        inlineBeforeAnalysisPolicy = new InlineBeforeAnalysisPolicyImpl(this, inliningUtils);
        if (ImageSingletons.contains(SVMParsingSupport.class)) {
            parsingSupport = ImageSingletons.lookup(SVMParsingSupport.class);
            parsingSupport.initializeInlineBeforeAnalysisPolicy(this, inliningUtils);
        } else {
            parsingSupport = null;
        }
        layerId = buildingImageLayer ? DynamicImageLayerInfo.getCurrentLayerNumber() : 0;

        /*
         * Only closed-world builds outside extension layers can omit this set. Extension
         * layers need it for the shared-field write check.
         */
        boolean needsClosedWorldFieldSet = !isClosedTypeWorld || buildingExtensionLayer();
        closedWorldFields = needsClosedWorldFieldSet ? getAlwaysClosedFields() : null;
        sharedLayerForbiddenModules = buildingSharedLayer ? initializeSharedLayerForbiddenModules() : null;
        layeredStaticFieldSupport = buildingImageLayer ? LayeredStaticFieldSupport.singleton() : null;

        optionKeyType = lookupOriginalType(OptionKey.class);
        featureType = lookupOriginalType(Feature.class);

        verifyNamingConventions = SubstrateOptions.VerifyNamingConventions.getValue();

        constantExpressionRegistry = StrictDynamicAccessInferenceFeature.isActive() ? ConstantExpressionRegistry.singleton() : null;

        trackDynamicAccess = DynamicAccessDetectionSupport.isDynamicAccessTrackingEnabled();
    }

    /**
     * Returns true if the type is part of a module in
     * {@link ImageClassLoader#getCoreGuestModules()} and is not annotated with
     * {@link FactoryMethodMarker}. During the Terminus migration, non-isolated builds also treat
     * host-side SVM modules that still own runtime code as core modules.
     */
    @Override
    public boolean isCoreType(ResolvedJavaType type) {
        ResolvedJavaType originalType = OriginalClassProvider.getOriginalType(type);
        if (!loader.getCoreGuestModules().contains(GuestAccess.get().getModule(originalType))) {
            return false;
        }
        return !GuestAnnotationAccess.isAnnotationPresent(originalType, FactoryMethodMarker.class);
    }

    @Override
    public boolean buildingImageLayer() {
        return buildingImageLayer;
    }

    @Override
    public boolean buildingInitialLayer() {
        return buildingInitialLayer;
    }

    @Override
    public boolean buildingSharedLayer() {
        return buildingSharedLayer;
    }

    @Override
    public boolean buildingExtensionLayer() {
        return buildingExtensionLayer;
    }

    /**
     * If we are skipping the analysis of a prior layer method, we must ensure analysis was
     * performed in the prior layer and the analysis results have been serialized. Currently, this
     * approximates to either:
     * <ol>
     * <li>We have a strengthened graph available. See
     * {@link SVMImageLayerLoader#hasStrengthenedGraph} for which strengthened graphs are persisted.
     * Having an analysis parsed graph (see {@link SVMImageLayerLoader#hasAnalysisParsedGraph}) is
     * not enough because methods with only an analysis parsed graph are inlined before analysis,
     * but not analyzed. Additionally, having a strengthened graph implies also having an analysis
     * parsed graph.</li>
     * <li>A compile target exists this layer can call.</li>
     * </ol>
     *
     * This criteria will be further improved as part of GR-57021.
     */
    @Override
    public boolean analyzedInPriorLayer(AnalysisMethod method) {
        SVMImageLayerLoader imageLayerLoader = HostedImageLayerBuildingSupport.singleton().getLoader();
        return imageLayerLoader.hasStrengthenedGraph(method) || HostedDynamicLayerInfo.singleton().compiledInPriorLayer(method);
    }

    private static Map<String, Set<UsageKind>> setupForbiddenTypes(OptionValues options) {
        List<String> forbiddenTypesOptionValues = SubstrateOptions.ReportAnalysisForbiddenType.getValue(options).values();
        Map<String, Set<UsageKind>> forbiddenTypes = new HashMap<>();
        for (String forbiddenTypesOptionValue : forbiddenTypesOptionValues) {
            String[] typeNameUsageKind = forbiddenTypesOptionValue.split(":", 2);
            EnumSet<UsageKind> usageKinds;
            if (typeNameUsageKind.length == 1) {
                usageKinds = EnumSet.allOf(UsageKind.class);
            } else {
                usageKinds = EnumSet.noneOf(UsageKind.class);
                String[] usageKindValues = typeNameUsageKind[1].split(",");
                for (String usageKindValue : usageKindValues) {
                    usageKinds.add(UsageKind.valueOf(usageKindValue));
                }

            }
            forbiddenTypes.put(typeNameUsageKind[0], usageKinds);
        }
        return forbiddenTypes.isEmpty() ? null : forbiddenTypes;
    }

    private void checkForbidden(AnalysisType type, UsageKind kind) {
        if (verifyNamingConventions) {
            NamingConventionVerifier.checkName(null, type);
        }

        if (forbiddenTypes == null) {
            return;
        }

        /*
         * We check the class hierarchy, because putting a restriction on a superclass should cover
         * all subclasses too.
         *
         * We do not check the interface hierarchy for now, although it would be possible. But it
         * seems less likely that someone registers an interface as forbidden.
         */
        for (AnalysisType cur = type; cur != null; cur = cur.getSuperclass()) {
            var forbiddenType = forbiddenTypes.get(cur.getWrapped().toJavaName());
            if (forbiddenType != null && forbiddenType.contains(kind)) {
                throw new UnsupportedFeatureException("Forbidden type " + cur.getWrapped().toJavaName() +
                                (cur.equals(type) ? "" : " (superclass of " + type.getWrapped().toJavaName() + ")") +
                                " UsageKind: " + kind);
            }
        }
    }

    @Override
    public Instance createGraphBuilderPhase(HostedProviders builderProviders, GraphBuilderConfiguration graphBuilderConfig, OptimisticOptimizations optimisticOpts,
                    IntrinsicContext initialIntrinsicContext) {
        return new AnalysisGraphBuilderPhase(builderProviders, graphBuilderConfig, optimisticOpts, initialIntrinsicContext, this);
    }

    @Override
    public String getImageName() {
        return SubstrateOptions.Name.getValue(options);
    }

    @Override
    public void recordActivity() {
        loader.watchdog.recordActivity();
    }

    @Override
    public boolean isRelocatedPointer(JavaConstant constant) {
        return constant instanceof PatchedWordConstant;
    }

    @Override
    public void validateReachableObject(BigBang bb, JavaConstant constant) {
        Object obj = bb.getSnippetReflectionProvider().asObject(Object.class, constant);
        ImageSingletons.lookup(ClassInitializationFeature.class).checkImageHeapInstance(obj);
    }

    @Override
    public void registerType(AnalysisType analysisType) {
        JavaConstant hub = createHub(analysisType);

        registerType(analysisType, hub);
    }

    @Override
    public void registerType(AnalysisType analysisType, int identityHashCode) {
        JavaConstant hub = createHub(analysisType);

        /*
         * The reverse-map key hashes the hub referent, so restore its persisted identity hash code
         * before registering it in either map.
         */
        ConstantReflectionProvider constantReflection = GuestAccess.get().getProviders().getConstantReflection();
        int actualHashCode = constantReflection.makeIdentityHashCode(hub, identityHashCode);
        if (actualHashCode != identityHashCode) {
            throw VMError.shouldNotReachHere("The identity hash code was already set to %d when trying to set it to %d from the base layer.",
                            actualHashCode, identityHashCode);
        }

        registerType(analysisType, hub);
    }

    /**
     * Register the hub->type and type->hub mappings.
     */
    private void registerType(AnalysisType analysisType, JavaConstant hub) {
        Object existing = typeToHub.put(analysisType, hub);
        assert existing == null;
        existing = hubToType.put(hub, analysisType);
        assert existing == null;
    }

    @Override
    public void beforeFieldValueAccess(ResolvedJavaType type) {
        var oType = OriginalClassProvider.getOriginalType(type);

        /*
         * These transformations are required to be available before field's value is
         * accessed. Both beforeFieldValueAccess and onTypeReachable can be called
         * simultaneously and their behavior around field value transformers has to be
         * synchronized.
         *
         * Additionally, when the type becomes reachable, fields that
         * were accessed by the initializer, need to be marked as unsafely accessed.
         */
        automaticUnsafeTransformations
                        .getOrComputeTransformations(this, oType)
                        .ensureDone();
    }

    @Override
    public void onTypeReachable(BigBang bb, AnalysisType analysisType) {
        if (!analysisType.isReachable()) {
            throw VMError.shouldNotReachHere("Registering and initializing a type that was not yet marked as reachable: " + analysisType);
        }
        if (BuildPhaseProvider.isAnalysisFinished()) {
            throw VMError.shouldNotReachHere("Initializing type after analysis: " + analysisType);
        }
        checkForbidden(analysisType, UsageKind.Reachable);

        /* Decide when the type should be initialized. */
        classInitializationSupport.maybeInitializeAtBuildTime(analysisType);

        /* Compute the automatic substitutions. See beforeFieldValueAccess for reference. */
        ResolvedJavaType type = OriginalClassProvider.getOriginalType(analysisType);
        var pendingFieldAccesses = automaticUnsafeTransformations
                        .getOrComputeTransformations(this, type)
                        .ensureDone();

        for (var pendingAccess : pendingFieldAccesses) {
            var field = bb.getUniverse().lookup(pendingAccess.targetField());

            bb.postTask(_ -> field.registerAsUnsafeAccessed(pendingAccess.reason()));
        }
    }

    @Override
    public void onTypeInstantiated(BigBang bb, AnalysisType type) {
        checkForbidden(type, UsageKind.Instantiated);

        if (optionAllowUnsafeAllocationOfAllInstantiatedTypes != null) {
            if (optionAllowUnsafeAllocationOfAllInstantiatedTypes) {
                type.registerAsUnsafeAllocated("All types are registered as Unsafe allocated via option -H:+AllowUnsafeAllocationOfAllInstantiatedTypes");
                setCanUnsafeAllocate(type);
            } else {
                /*
                 * No default registration for unsafe allocation, setting the explicit option has
                 * precedence over the generic ThrowMissingRegistrationError option.
                 */
            }
        } else if (!missingRegistrationSupport.reportMissingRegistrationErrors(type)) {
            type.registerAsUnsafeAllocated("Type is not listed as ThrowMissingRegistrationError and therefore registered as Unsafe allocated automatically for compatibility reasons");
            setCanUnsafeAllocate(type);
        }
    }

    private void setCanUnsafeAllocate(ResolvedJavaType type) {
        GuestAccess.get().invoke(dynamicHubSetCanUnsafeAllocate, dynamicHubConstant(type));
    }

    @Override
    public boolean isInitialized(AnalysisType type) {
        boolean initializedAtBuildTime = classInitializationSupport.maybeInitializeAtBuildTime(type);
        assert !initializedAtBuildTime || type.getWrapped().isInitialized() : "Types that are not marked for runtime initializations must have been initialized: " + type;

        return initializedAtBuildTime;
    }

    @Override
    public GraphBuilderConfiguration updateGraphBuilderConfiguration(GraphBuilderConfiguration config, AnalysisMethod method) {
        GraphBuilderConfiguration updatedConfig = config
                        .withRetainLocalVariables(retainLocalVariables())
                        .withFullInfopoints(SubstrateOptions.getSourceLevelDebug() && SubstrateOptions.getSourceLevelDebugFilter().test(method.getDeclaringClass().toJavaName()));
        if (parsingSupport != null) {
            return parsingSupport.updateGraphBuilderConfiguration(updatedConfig, method);
        }
        return updatedConfig;
    }

    private static boolean retainLocalVariables() {
        /*
         * Disabling liveness analysis preserves the values of local variables beyond the
         * bytecode-liveness. This greatly helps debugging. Note that when local variable numbers
         * are reused by javac, local variables can still be assigned to illegal values.
         */
        return SubstrateOptions.optimizationLevel() == OptimizationLevel.O0 || InterpreterSupport.isEnabled();
    }

    @Override
    public Optional<AnalysisMethod> handleForeignCall(ForeignCallDescriptor foreignCallDescriptor, ForeignCallsProvider foreignCallsProvider) {
        SubstrateForeignCallsProvider foreignCalls = (SubstrateForeignCallsProvider) foreignCallsProvider;
        /* In unit tests, we run with no registered foreign calls. */
        if (!foreignCalls.hasForeignCalls()) {
            return Optional.empty();
        }
        SubstrateForeignCallLinkage linkage = foreignCalls.lookupOptionalForeignCall(foreignCallDescriptor);
        if (linkage == null && foreignCalls.hasForeignCall(foreignCallDescriptor)) {
            /* CPU-feature variants are explicitly rooted and have no ordinary analysis target. */
            return Optional.empty();
        }
        if (linkage == null) {
            linkage = foreignCalls.lookupForeignCall(foreignCallDescriptor);
        }
        return Optional.of((AnalysisMethod) linkage.getMethod());
    }

    public DynamicHub dynamicHub(Class<?> type) {
        return dynamicHub(providers.getMetaAccess().lookupJavaType(type));
    }

    public DynamicHub dynamicHub(ResolvedJavaType type) {
        JavaConstant hubConstant = dynamicHubConstant(type);
        if (hubConstant.isNull()) {
            return null;
        }
        return GuestAccess.get().asHostObject(DynamicHub.class, hubConstant);
    }

    /**
     * Returns the raw guest hub constant, not an image-heap-wrapped constant. An unregistered
     * supported type is represented by the guest null sentinel.
     */
    public JavaConstant dynamicHubConstant(ResolvedJavaType type) {
        AnalysisType aType;
        if (type instanceof AnalysisType) {
            aType = (AnalysisType) type;
        } else if (type instanceof HostedType) {
            aType = ((HostedType) type).getWrapped();
        } else {
            throw VMError.shouldNotReachHere("Found unsupported type: " + type);
        }
        /* Ensure that the hub is registered in both typeToHub and hubToType. */
        JavaConstant hub = typeToHub.get(aType);
        return hub == null ? JavaConstant.NULL_POINTER : hub;
    }

    public AnalysisType lookupType(DynamicHub hub) {
        assert hub != null : "Hub must not be null";
        return lookupType(GuestAccess.get().getSnippetReflection().forObject(hub));
    }

    public AnalysisType lookupType(JavaConstant hubConstant) {
        return hubToType.get(hubConstant);
    }

    private JavaConstant createHub(AnalysisType type) {
        GuestAccess guestAccess = GuestAccess.get();
        ConstantReflectionProvider guestConstantReflection = guestAccess.getProviders().getConstantReflection();
        JavaConstant superHub = JavaConstant.NULL_POINTER;
        if ((type.isInstanceClass() && type.getSuperclass() != null) || type.isArray()) {
            superHub = dynamicHubConstant(type.getSuperclass());
        }
        ResolvedJavaType originalType = OriginalClassProvider.getOriginalType(type);
        JavaConstant javaClassConstant = guestConstantReflection.asJavaClass(originalType);
        /*
         * Classes generated by DynamicProxySupport are proper proxy classes in the VM that
         * defined them, so the guest Proxy.isProxyClass check also recognizes them.
         */
        boolean isProxyClass = JVMCIReflectionUtil.isProxyClass(originalType);
        JavaConstant componentHub = JavaConstant.NULL_POINTER;
        if (type.isArray()) {
            componentHub = dynamicHubConstant(type.getComponentType());
        } else if (guestAccess.elements.FillerArray.equals(originalType)) {
            componentHub = dynamicHubConstant(type.getUniverse().lookup(HybridGuestValue.get(originalType).componentType()));
        }
        int modifiers = JVMCIReflectionUtil.getJavaLanguageModifiers(originalType);

        JavaConstant guestClassLoader = loader.getDynamicHubClassLoader(originalType, isProxyClass);

        String className = encoder.encodeClass(type.toClassName());
        if (className.endsWith(BaseLayerType.BASE_LAYER_SUFFIX.substring(0, BaseLayerType.BASE_LAYER_SUFFIX.length() - 1))) {
            className = className.substring(0, className.length() - BaseLayerType.BASE_LAYER_SUFFIX.length() + 1);
        }
        /*
         * There is no need to have file names and simple binary names as interned strings. So we
         * perform our own de-duplication.
         */
        JavaConstant sourceFileNameConstant = stringTable.deduplicateGuestString(encoder.encodeSourceFile(type.getSourceFileName(), type));
        JavaConstant simpleBinaryNameConstant = stringTable.deduplicateGuestString(getSimpleBinaryName(originalType));

        ResolvedJavaType nestHostType = GuestAccess.get().getNestHost(originalType);
        VMError.guarantee(platformSupported(nestHostType), "The NestHost %s for %s is not available in this platform.", nestHostType, originalType);

        boolean isHidden = originalType.isHidden();
        boolean isRecord = JVMCIReflectionUtil.isRecord(originalType);
        boolean isSealed = JVMCIReflectionUtil.isSealed(originalType);
        boolean isVMInternal = GuestAnnotationAccess.isAnnotationPresent(type, GuestAccess.elements().InternalVMMethod);
        boolean isLinked = type.isLinked();

        boolean isPredefined = PredefinedClassesSupport.isPredefined(originalType);
        if (isPredefined && LambdaUtils.isLambdaClassName(className)) {
            nestHostType = PredefinedClassesSupport.adjustLambdaNestHost(className, originalType, loader.classLoaderSupport.getGuestClassLoader());
        }
        JavaConstant nestHostConstant = guestConstantReflection.asJavaClass(nestHostType);

        short flags = DynamicHub.makeFlags(originalType.isPrimitive(), originalType.isInterface(), isHidden, isRecord,
                        type.hasDefaultMethods(), type.declaresDefaultMethods(), isSealed, isVMInternal, isLinked, isProxyClass);

        JavaConstant signatureConstant = JVMCIReflectionUtil.getGenericSignatureConstant(originalType);
        JavaConstant declaringClassConstant = getDeclaringClass(originalType, javaClassConstant);
        return invokeDynamicHubConstructor(javaClassConstant, guestConstantReflection.forString(className), computeHubType(type), guestAccess.invokeStatic(computeReferenceType, javaClassConstant),
                        superHub, componentHub, type.isArray(), sourceFileNameConstant, modifiers, flags, guestClassLoader, isPredefined, nestHostConstant,
                        simpleBinaryNameConstant, declaringClassConstant, signatureConstant, layerId);
    }

    private JavaConstant invokeDynamicHubConstructor(JavaConstant javaClassConstant, JavaConstant classNameConstant, byte hubType, JavaConstant referenceTypeConstant,
                    JavaConstant superHubConstant, JavaConstant componentHubConstant, boolean isArray, JavaConstant sourceFileNameConstant, int modifiers, short flags,
                    JavaConstant classLoaderConstant, boolean isPredefined, JavaConstant nestHostConstant, JavaConstant simpleBinaryNameConstant,
                    JavaConstant declaringClassConstant, JavaConstant signatureConstant, int hubLayerId) {
        GuestAccess guestAccess = GuestAccess.get();
        return guestAccess.invoke(dynamicHubConstructor, null,
                        javaClassConstant,
                        classNameConstant,
                        JavaConstant.forByte(hubType),
                        referenceTypeConstant,
                        superHubConstant,
                        componentHubConstant,
                        JavaConstant.forBoolean(isArray),
                        sourceFileNameConstant,
                        JavaConstant.forInt(modifiers),
                        JavaConstant.forShort(flags),
                        classLoaderConstant,
                        JavaConstant.forBoolean(isPredefined),
                        nestHostConstant,
                        simpleBinaryNameConstant,
                        declaringClassConstant,
                        signatureConstant,
                        JavaConstant.forInt(hubLayerId));
    }

    private JavaConstant getDeclaringClass(ResolvedJavaType originalType, JavaConstant classMirror) {
        GuestAccess access = GuestAccess.get();
        ResolvedJavaMethod getDeclaringClass = access.elements.java_lang_Class_getDeclaringClass0;
        try {
            return access.invoke(getDeclaringClass, classMirror);
        } catch (InvocationException e) {
            JavaConstant exception = e.getExceptionObject();
            if (exception == null || !access.lookupType(LinkageError.class).isInstance(exception)) {
                throw VMError.shouldNotReachHere(e);
            }
            /*
             * An IncompatibleClassChangeError can mean that the two classes disagree on the
             * InnerClasses attribute, not that the declaring class cannot be linked. Always defer
             * that error to run time (some Kotlin-generated classes have such a mismatch).
             */
            if (access.lookupType(IncompatibleClassChangeError.class).isInstance(exception) || !linkAtBuildTimeSupport.linkAtBuildTime(originalType)) {
                return exception;
            }
            String message = "Discovered a type for which " + getDeclaringClass.getName() + " cannot be called: " + JVMCIReflectionUtil.getTypeName(originalType) + ". " +
                            linkAtBuildTimeSupport.errorMessageFor(originalType);
            throw new UnsupportedFeatureException(message, e.getCause() instanceof LinkageError ? e.getCause() : e);
        }
    }

    private static String getSimpleBinaryName(ResolvedJavaType originalType) {
        GuestAccess access = GuestAccess.get();
        JavaConstant classConstant = access.getProviders().getConstantReflection().asJavaClass(originalType);
        return access.asHostString(access.invoke(access.elements.java_lang_Class_getSimpleBinaryName0, classConstant));
    }

    public static boolean isUnknownClass(ResolvedJavaType resolvedJavaType) {
        return GuestAnnotationAccess.isAnnotationPresent(resolvedJavaType, UnknownClass.class);
    }

    public ClassInitializationSupport getClassInitializationSupport() {
        return classInitializationSupport;
    }

    private static byte computeHubType(AnalysisType type) {
        if (type.isArray()) {
            if (type.getComponentType().isPrimitive() || type.getComponentType().isWordType()) {
                return HubType.PRIMITIVE_ARRAY;
            } else {
                return HubType.OBJECT_ARRAY;
            }
        } else if (type.isInstanceClass()) {
            if (GuestAccess.elements().java_lang_ref_Reference.isAssignableFrom(OriginalClassProvider.getOriginalType(type))) {
                return HubType.REFERENCE_INSTANCE;
            } else if (PodSupport.isPresent() && PodSupport.singleton().isPodClass(type)) {
                return HubType.POD_INSTANCE;
            } else if (ContinuationSupport.isSupported() && GuestAccess.get().lookupType(StoredContinuation.class).equals(OriginalClassProvider.getOriginalType(type))) {
                return HubType.STORED_CONTINUATION_INSTANCE;
            } else if (GuestAccess.elements().FillerArray.equals(OriginalClassProvider.getOriginalType(type))) {
                return HubType.PRIMITIVE_ARRAY;
            }
            assert !Target_java_lang_ref_Reference.class.descriptorString().equals(JVMCIReflectionUtil.getTypeDescriptor(OriginalClassProvider.getOriginalType(
                            type))) : "should not see substitution type here";
            return HubType.INSTANCE;
        }
        return HubType.OTHER;
    }

    @Override
    public void checkType(ResolvedJavaType type, AnalysisUniverse universe) {
        GuestAccess guestAccess = GuestAccess.get();
        ResolvedJavaType originalType = OriginalClassProvider.getOriginalType(type);
        JavaConstant originalClass = guestAccess.getProviders().getConstantReflection().asJavaClass(originalType);
        JavaConstant originalClassLoader = guestAccess.invoke(guestAccess.elements.java_lang_Class_getClassLoader, originalClass);
        if (NativeImageSystemClassLoader.singleton().isDisallowedClassLoader(originalClassLoader)) {
            String message = "Class " + originalType.toJavaName() + " was loaded by " + originalClassLoader + " and not by the current image class loader " + classLoader + ". ";
            message += "This usually means that some objects from a previous build leaked in the current build. ";
            message += "This can happen when using the image build server. ";
            message += "To fix the issue you must reset all static state from the bootclasspath and application classpath that points to the application objects. ";
            message += "If the offending code is in JDK code please file a bug with GraalVM. ";
            throw new UnsupportedFeatureException(message);
        }
        if (originalType.isRecord()) {
            try {
                for (var recordComponent : originalType.getRecordComponents()) {
                    ResolvedJavaType componentType = recordComponent.getType().resolve(originalType);
                    if (guestAccess.elements.WordBase.isAssignableFrom(componentType)) {
                        throw UserError.abort("Records cannot use Word types. " +
                                        "The equals/hashCode/toString implementation of records uses method handles, and Word types are not supported as parameters of method handle invocations. " +
                                        "Record type: `" + originalType.toJavaName() + "`, component: `" + recordComponent.getName() + "` of type `" + componentType.toJavaName() + "`");
                    }
                }
            } catch (LinkageError e) {
                /*
                 * If a record refers to a missing/incomplete type then Class.getRecordComponents()
                 * will throw a LinkageError. It's safe to ignore this here since the Word type
                 * restriction applies to VM classes which should be fully defined.
                 */
            }
        }
    }

    /** Validate writes to always-closed fields from a newly parsed or loaded method graph. */
    public void checkClosedFieldWrites(AnalysisMethod method, List<AnalysisField> closedFieldWrites) {
        if (buildingExtensionLayer()) {
            ExtensionLayerImageFeature.checkNewClosedFieldWrites(method, closedFieldWrites);
        }
    }

    protected boolean deoptsForbidden(AnalysisMethod method) {
        /*
         * Runtime compiled methods can deoptimize.
         */
        return method.getMethodVariantKey() != SubstrateCompilationDirectives.RUNTIME_COMPILED_METHOD;
    }

    @Override
    public void methodAfterParsingHook(BigBang bb, AnalysisMethod method, StructuredGraph graph, GraphMetadata.Builder metadata) {
        if (graph != null) {
            if (deoptsForbidden(method)) {
                graph.getGraphState().configureExplicitExceptionsNoDeoptIfNecessary();
            }
            if (parsingSupport != null) {
                parsingSupport.afterParsingHook(method, graph);
            }

            if (buildingImageLayer()) {
                /*
                 * Conservatively retain writes observed after parsing and the parsing-support hook,
                 * before static-final-field folding, optimizeAfterParsing, and final canonicalization.
                 * Later elimination of a store does not discharge its validation obligation. Parsing
                 * may already have simplified the graph, so this is not a bytecode-level write summary.
                 */
                List<AnalysisField> closedFieldWrites = graph.getNodes().stream().map(SVMHost::getWrittenField)
                                .filter(field -> field != null && isAlwaysClosedField(field)).distinct().toList();
                metadata.setClosedFieldWrites(closedFieldWrites);
                checkClosedFieldWrites(method, closedFieldWrites);
            }

            if (!SubstrateCompilationDirectives.isRuntimeCompiledMethod(method)) {
                /*
                 * All JIT-compiled classes that we care about, like Truffle languages, are
                 * initialized at image build time. So we do not need to make the
                 * StaticFinalFieldFoldingPhase and the nodes it references safe for execution at
                 * image run time.
                 */
                if (StaticFinalFieldFoldingPhase.isEnabled() && !SubstrateCompilationDirectives.isDeoptTarget(method) && allowAnalysisSpecialization(method)) {
                    new StaticFinalFieldFoldingPhase().apply(graph, getProviders(method.getMethodVariantKey()));
                }
                /*
                 * Runtime compiled methods should not have assertions. If they do, then they should
                 * be caught via the blocklist instead of being converted to bytecode exceptions.
                 */
                new ImplicitAssertionsPhase().apply(graph, getProviders(method.getMethodVariantKey()));
            }
            UninterruptibleAnnotationChecker.checkAfterParsing(method, graph, bb.getConstantReflectionProvider());

            optimizeAfterParsing(bb, method, graph);
            /*
             * Do a complete Canonicalizer run once before graph encoding, to clean up any leftover
             * uncanonicalized nodes.
             */
            CanonicalizerPhase.create().apply(graph, getProviders(method.getMethodVariantKey()));
            /*
             * To avoid keeping the whole Graal graphs alive in production use cases, we extract the
             * necessary bits of information and store them in secondary storage maps.
             */
            if (InliningUtilities.isTrivialMethod(graph)) {
                analysisTrivialMethods.put(method, true);
            }

            if (trackDynamicAccess) {
                if (dynamicAccessMethodLookupSupport == null) {
                    dynamicAccessMethodLookupSupport = DynamicAccessMethodLookupSupport.instance();
                }
                if (dynamicAccessMethodLookupSupport.lookupDynamicAccessMethod(graph.method()) != null) {
                    new DynamicAccessMarkingPhase().apply(graph, bb.getProviders(method));
                }
            }

            super.methodAfterParsingHook(bb, method, graph, metadata);
        }
    }

    /**
     * Resolve direct field stores and Unsafe writes whose offset implements
     * {@link FieldOffsetProvider}, identifying the target field. Plain and volatile Unsafe writes can
     * still be {@link RawStoreNode}s before canonicalization converts them to {@link StoreFieldNode}s,
     * while atomic updates retain their own node classes. Opaque offsets and accesses without an
     * object receiver do not identify a field here.
     * <p>
     * Points-to analysis uses the same criterion for precise field accesses. It can model other
     * Unsafe accesses through indexed or generic unsafe flows, or conservative field summaries,
     * without identifying a target field here. Such accesses can still be supported: returning
     * {@code null} does not establish absence of field writes, grant write permission, or provide
     * memory safety for arbitrary offsets.
     */
    private static AnalysisField getWrittenField(Node node) {
        return (AnalysisField) switch (node) {
            case StoreFieldNode store -> store.field();
            case RawStoreNode store -> getFieldFromNode(store.object(), store.offset());
            case AbstractUnsafeCompareAndSwapNode atomic -> getFieldFromNode(atomic.object(), atomic.offset());
            case AtomicReadAndWriteNode atomic -> getFieldFromNode(atomic.object(), atomic.offset());
            case AtomicReadAndAddNode atomic -> getFieldFromNode(atomic.object(), atomic.offset());
            default -> null;
        };
    }

    private static AnalysisField getFieldFromNode(ValueNode object, ValueNode offset) {
        if (object.getStackKind() == JavaKind.Object && offset instanceof FieldOffsetProvider fieldOffset) {
            return (AnalysisField) fieldOffset.getField();
        }
        return null;
    }

    protected void optimizeAfterParsing(BigBang bb, AnalysisMethod method, StructuredGraph graph) {
        if (bb.escapeAnalysisBeforeAnalysis()) {
            if (method.isOriginalMethod()) {
                /*
                 * Deoptimization Targets cannot have virtual objects in frame states.
                 *
                 * For runtime compiled methods, PEA should run after analysis, since
                 * InlinedInvokeArgumentNodes from early inlining would keep objects materialized.
                 */
                new BoxNodeIdentityPhase().apply(graph, getProviders(method.getMethodVariantKey()));
                new PartialEscapePhase(false, false, CanonicalizerPhase.create(), null, options).apply(graph, getProviders(method.getMethodVariantKey()));
            }
        }
        if (shouldIntrinsifyStringFormat(method)) {
            new StringFormatPhase(allowStringFormatFormatterFallback()).apply(graph, bb.getProviders(method));
        }
        if (method.isOriginalMethod() && SBOutliningFeature.outlineSBSequences()) {
            /*
             * SB outlining creates synthetic graphs into which deoptimizations cannot be inserted.
             * It also alters frame states in a deoptimization-unsafe way.
             */
            new SBOutliningPhase().apply(graph, bb.getProviders(method));
        }
    }

    protected boolean shouldIntrinsifyStringFormat(AnalysisMethod method) {
        return method.isOriginalMethod() && StringFormatPhase.Options.IntrinsifyStringFormat.getValue();
    }

    protected boolean allowStringFormatFormatterFallback() {
        return true;
    }

    @Override
    public void methodBeforeTypeFlowCreationHook(BigBang bb, AnalysisMethod method, StructuredGraph graph) {
        if (method.isNativeEntryPoint() && !Modifier.isStatic(graph.method().getModifiers())) {
            ValueNode receiver = graph.start().stateAfter().localAt(0);
            if (receiver != null && receiver.hasUsages()) {
                /*
                 * Entry point methods should be static. However, for unit testing we also use JUnit
                 * test methods as entry points, and they are by convention non-static. If the
                 * receiver was used, the execution would crash because the receiver is null (or
                 * undefined).
                 */
                bb.getUnsupportedFeatures().addMessage(method.format("%H.%n(%p)"), method, "Entry point is non-static and uses its receiver: " + method.format("%r %H.%n(%p)"));
            }
        }

        if (!NativeImageOptions.ReportUnsupportedElementsAtRuntime.getValue()) {
            for (Node n : graph.getNodes()) {
                if (n instanceof StaticDeoptimizingNode node) {

                    if (node.getReason() == DeoptimizationReason.JavaSubroutineMismatch) {
                        bb.getUnsupportedFeatures().addMessage(method.format("%H.%n(%p)"), method, "The bytecodes of the method " + method.format("%H.%n(%p)") +
                                        " contain a JSR/RET structure that could not be simplified by the compiler. The JSR bytecode is unused and deprecated since Java 6. Please recompile your application with a newer Java compiler." +
                                        System.lineSeparator() + "To diagnose the issue, you can add the option " +
                                        SubstrateOptionsParser.commandArgument(NativeImageOptions.ReportUnsupportedElementsAtRuntime, "+") +
                                        ". The error is then reported at run time when the JSR/RET is executed.");
                    }
                }
            }
        }

        if (analysisGraphs != null) {
            /*
             * Keeping the whole Graal graphs alive is reserved for special use cases, e.g.,
             * verification features.
             */
            analysisGraphs.put(method, graph);
        }
        for (Node n : graph.getNodes()) {
            if (n instanceof StackValueNode) {
                containsStackValueNode.put(method, true);
            } else if (n instanceof ReachabilityCallbackNode node) {
                bb.postTask(_ -> node.getRegistrationTask().ensureDone());
            }
        }
    }

    public void keepAnalysisGraphs() {
        if (analysisGraphs == null) {
            analysisGraphs = new ConcurrentHashMap<>();
        }
    }

    public StructuredGraph getAnalysisGraph(AnalysisMethod method) {
        VMError.guarantee(analysisGraphs != null, "Keeping of analysis graphs must be enabled manually");
        return analysisGraphs.get(method);
    }

    public boolean containsStackValueNode(AnalysisMethod method) {
        return containsStackValueNode.containsKey(method);
    }

    public boolean isAnalysisTrivialMethod(AnalysisMethod method) {
        return analysisTrivialMethods.containsKey(method);
    }

    @Override
    public boolean hasNeverInlineDirective(ResolvedJavaMethod method) {
        if (GuestAnnotationAccess.isAnnotationPresent(method, NeverInline.class)) {
            return true;
        }

        if (GuestAnnotationAccess.isAnnotationPresent(method, DontInline.class)) {
            return true;
        }

        if (!SubstrateOptions.NeverInline.hasBeenSet()) {
            return false;
        }

        return SubstrateOptions.NeverInline.getValue().values().stream()
                        .map(MethodFilter::parse)
                        .anyMatch(filter -> filter.matches(method));
    }

    @Override
    public boolean hasNeverStrengthenGraphWithConstantsDirective(ResolvedJavaMethod method) {
        return GuestAnnotationAccess.isAnnotationPresent(method, NeverStrengthenGraphWithConstants.class);
    }

    @Override
    public boolean hasAlwaysInlineDirective(ResolvedJavaMethod method) {
        return GuestAnnotationAccess.isAnnotationPresent(method, AlwaysInline.class) || GuestAnnotationAccess.isAnnotationPresent(method, ForceInline.class);
    }

    private InlineBeforeAnalysisPolicy inlineBeforeAnalysisPolicy(MethodVariant.MethodVariantKey methodVariantKey) {
        if (parsingSupport != null) {
            return parsingSupport.inlineBeforeAnalysisPolicy(methodVariantKey, inlineBeforeAnalysisPolicy);
        }
        return inlineBeforeAnalysisPolicy;
    }

    @Override
    public InlineBeforeAnalysisGraphDecoder createInlineBeforeAnalysisGraphDecoder(BigBang bb, AnalysisMethod method, StructuredGraph resultGraph) {
        return new InlineBeforeAnalysisGraphDecoderImpl(bb, inlineBeforeAnalysisPolicy(method.getMethodVariantKey()), resultGraph, bb.getProviders(method));
    }

    public static class Options {
        @Option(help = "Enable the behavior of old GraalVM versions. When enabled, interfaces not available for the current platform are filtered.", //
                        deprecated = true, deprecationMessage = "This option was introduced to simplify migration to GraalVM 21.2 and will be removed in a future release")//
        public static final HostedOptionKey<Boolean> PlatformInterfaceCompatibilityMode = new HostedOptionKey<>(false);
    }

    @Override
    public boolean skipInterface(AnalysisUniverse universe, ResolvedJavaType interfaceType, ResolvedJavaType implementingType) {
        if (!platformSupported(interfaceType)) {
            String message = "The interface " + interfaceType.toJavaName(true) + " is not available in the current platform, but used by " + implementingType.toJavaName(true) + ". " +
                            "GraalVM before version 21.2 ignored such interfaces, but this was an oversight.";

            String commandArgument = SubstrateOptionsParser.commandArgument(Options.PlatformInterfaceCompatibilityMode, "+");
            if (Options.PlatformInterfaceCompatibilityMode.getValue()) {
                LogUtils.warning("%s The interface is filtered because the compatibility option %s is used. This option will be removed in a future GraalVM version.", message, commandArgument);
                return true;
            } else {
                throw new UnsupportedPlatformException(
                                message + " The old behavior can be temporarily restored using the option " + commandArgument + ". This option will be removed in a future GraalVM version.");
            }
        }
        return false;
    }

    @Override
    public boolean platformSupported(AnnotatedElement element) {
        return platformSupported(GuestAccess.get().toAnnotated(element));
    }

    @Override
    public boolean platformSupported(Annotated element) {
        return loader.isPlatformSupported(element, platform) == ImageClassLoader.PlatformSupportResult.YES;
    }

    /**
     * Gets a {@link ResolvedJavaType} for {@code clazz} from the host VM universe.
     */
    private ResolvedJavaType lookupOriginalType(Class<?> clazz) {
        return originalMetaAccess.lookupJavaType(clazz);
    }

    /**
     * Gets a {@link ResolvedJavaField} declared in {@code declaringClass} from the host VM
     * universe.
     */
    private ResolvedJavaField lookupOriginalDeclaredField(Class<?> declaringClass, String fieldName) {
        return JVMCIReflectionUtil.getUniqueDeclaredField(originalMetaAccess, declaringClass, fieldName);
    }

    /**
     * @return fields that should stay closed even in an open-world analysis.
     */
    private EconomicSet<ResolvedJavaField> getAlwaysClosedFields() {
        EconomicSet<ResolvedJavaField> closedFields = EconomicSet.create(24);

        /*
         * These fields need to be folded as they are used in snippets, and they must be accessed
         * without producing reads with side effects.
         */
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "layoutEncoding"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "numClassTypes"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "numIterableInterfaceTypes"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "openTypeWorldTypeCheckSlots"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "openTypeWorldInterfaceHashParam"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "openTypeWorldInterfaceHashTable"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "interfaceID"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "typeIDDepth"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "arrayDimensions"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "arrayElementalType"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "typeID"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "monitorOffset"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "hubType"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "companion"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHubCompanion.class, "arrayHub"));
        closedFields.add(lookupOriginalDeclaredField(DynamicHubCompanion.class, "additionalFlags"));

        /* Needs to be immutable for correct lowering of SubstrateIdentityHashCodeNode. */
        closedFields.add(lookupOriginalDeclaredField(DynamicHub.class, "identityHashOffset"));

        /*
         * Including this field makes ThreadLocalAllocation.getTlabDescriptorSize reachable through
         * ThreadLocalAllocation.regularTLAB which is accessed with
         * FastThreadLocalBytes.getSizeSupplier
         */
        closedFields.add(lookupOriginalDeclaredField(VMThreadLocalInfo.class, "sizeSupplier"));
        /*
         * These fields need to fold to constants when compiling the base layer. Including them as
         * shared-layer root fields would mark them as accessed, which prevents constant folding.
         */
        closedFields.add(lookupOriginalDeclaredField(VMThreadLocalSupport.class, "vmThreadSize"));
        closedFields.add(lookupOriginalDeclaredField(VMThreadLocalSupport.class, "vmThreadReferenceMapEncoding"));
        closedFields.add(lookupOriginalDeclaredField(VMThreadLocalSupport.class, "vmThreadReferenceMapIndex"));
        /* This field cannot be written to (see documentation) */
        closedFields.add(lookupOriginalDeclaredField(Counter.Group.class, "enabled"));
        /* This field can contain a reference to a Thread, which is not allowed in the heap */
        closedFields.add(lookupOriginalDeclaredField(NativeLibraries.class, "nativeLibraryLockMap"));

        return closedFields;
    }

    protected EconomicSet<Module> initializeSharedLayerForbiddenModules() {
        EconomicSet<Module> forbiddenModules = EconomicSet.create(20);
        forbiddenModules.add(JVMCI.class.getModule());
        addForbiddenModule(forbiddenModules, "com.oracle.svm.shadowed.org.bytedeco.llvm.global.LLVM");
        addForbiddenModule(forbiddenModules, "com.oracle.svm.shadowed.org.bytedeco.javacpp.presets.javacpp");
        addForbiddenModule(forbiddenModules, "com.oracle.truffle.polyglot.JDKSupport");
        addForbiddenModule(forbiddenModules, "com.oracle.truffle.polyglot.isolate.PolyglotIsolateAccessor");
        addForbiddenModule(forbiddenModules, "com.oracle.truffle.runtime.hotspot.libgraal.LibGraal");
        return forbiddenModules;
    }

    protected static void addForbiddenModule(EconomicSet<Module> sharedLayerForbiddenModules, String className) {
        Class<?> clazz = ReflectionUtil.lookupClass(true, className);
        if (clazz != null) {
            sharedLayerForbiddenModules.add(clazz.getModule());
        }
    }

    /** If it's not one of the known builder types it must be an original VM type. */
    private static boolean isOriginalType(ResolvedJavaType type) {
        return !(type instanceof OriginalClassProvider);
    }

    /** If it's not one of the known builder methods it must be an original VM method. */
    private static boolean isOriginalMethod(ResolvedJavaMethod method) {
        return !(method instanceof OriginalMethodProvider);
    }

    /** If it's not one of the known builder fields it must be an original VM fields. */
    private static boolean isOriginalField(ResolvedJavaField field) {
        return !(field instanceof OriginalFieldProvider);
    }

    /**
     * Check if an original {@link ResolvedJavaType} should be included in the image. This method
     * should not be called with an {@link AnalysisType} or any other SVM specific types.
     */
    @Override
    public boolean isSupportedOriginalType(BigBang bb, ResolvedJavaType type) {
        AnalysisError.guarantee(isOriginalType(type), "Expected an original VM type, found %s", type.getClass());

        if (!platformSupported(type)) {
            return false;
        }

        if (featureType.isAssignableFrom(type)) {
            return false;
        }

        if (annotationSubstitutions.isDeleted(type)) {
            return false;
        }

        /* Substitution types should never be reachable directly. */
        if (GuestAnnotationAccess.isAnnotationPresent(type, TargetClass.class)) {
            return false;
        }

        /* Remaining types should match the naming conventions. */
        if (verifyNamingConventions) {
            NamingConventionVerifier.checkName(bb, type);
        }

        return super.isSupportedOriginalType(bb, type);
    }

    /**
     * Check if an {@link AnalysisMethod} should be included in the image. For checking its
     * annotations we rely on the {@link GuestAnnotationAccess} unwrapping mechanism to include any
     * annotations injected in the substitution layer.
     */
    @Override
    public boolean isSupportedAnalysisMethod(BigBang bb, AnalysisMethod method) {
        if (!platformSupported(method)) {
            return false;
        }
        if (!isSupportedMethod(bb, method)) {
            return false;
        }
        /* Methods that are always folded don't need to be included. */
        if (method.isGuaranteeFolded()) {
            return false;
        }

        /* Remaining methods should match the naming conventions. */
        if (verifyNamingConventions) {
            NamingConventionVerifier.checkName(bb, method);
        }

        return super.isSupportedAnalysisMethod(bb, method);
    }

    /**
     * Check if an original host VM method should be included in the image. This allows us to create
     * the corresponding {@link AnalysisMethod} lazily, only if it needs to be analyzed.
     * <p>
     * There is some redundancy with {@link #isSupportedAnalysisMethod(BigBang, AnalysisMethod)},
     * however we keep them separated due to the particularities of the substitution layer.
     * Annotations of {@link AnalysisMethod}s can be queried directly, but for original host VM
     * methods we need to go via the corresponding substitution method, if any, since the
     * substitution mechanism can inject annotations in the original methods, like @{@link Fold}.
     */
    @Override
    public boolean isSupportedOriginalMethod(BigBang bb, ResolvedJavaMethod method) {
        AnalysisError.guarantee(isOriginalMethod(method), "Expected an original VM method, found %s", method.getClass());

        if (!platformSupported(method)) {
            return false;
        }

        if (!isSupportedMethod(bb, method)) {
            return false;
        }
        if (!hasSupportedOriginalSignatureTypes(bb, method)) {
            return false;
        }
        /* If the method is substituted we need to check the substitution layer for @Fold. */
        ResolvedJavaMethod substitutionMethod = bb.getUniverse().getSubstitutions().lookup(method);
        if (!isSupportedMethod(bb, substitutionMethod)) {
            return false;
        }

        /* Remaining methods should match the naming conventions. */
        if (verifyNamingConventions) {
            NamingConventionVerifier.checkName(bb, method);
        }

        return super.isSupportedOriginalMethod(bb, method);
    }

    /**
     * Checks whether an original method's signature only references types that can be represented in
     * the shared layer. This runs before substitution lookup so speculatively included base-layer
     * methods do not create JNI wrappers or analysis methods whose signatures contain deleted types.
     */
    private boolean hasSupportedOriginalSignatureTypes(BigBang bb, ResolvedJavaMethod method) {
        ResolvedJavaType accessingClass = method.getDeclaringClass();
        if (!isSupportedOriginalDeclaredType(bb, method.getSignature().getReturnType(accessingClass), accessingClass)) {
            return false;
        }
        for (int i = 0; i < method.getSignature().getParameterCount(false); i++) {
            if (!isSupportedOriginalDeclaredType(bb, method.getSignature().getParameterType(i, accessingClass), accessingClass)) {
                return false;
            }
        }
        return true;
    }

    private boolean isSupportedOriginalDeclaredType(BigBang bb, JavaType type, ResolvedJavaType accessingClass) {
        ResolvedJavaType resolvedType;
        try {
            resolvedType = type instanceof ResolvedJavaType ? (ResolvedJavaType) type : type.resolve(accessingClass);
        } catch (LinkageError e) {
            return false;
        }
        ResolvedJavaType elementalType = resolvedType.getElementalType();
        return elementalType.isPrimitive() || isSupportedOriginalType(bb, elementalType);
    }

    private boolean isSupportedMethod(BigBang bb, ResolvedJavaMethod method) {
        /*
         * Methods annotated with @Fold or @GuestFold should not be included in the base image as
         * they are replaced by the invocation plugin with a constant. If reachable in an extension
         * image, the plugin will replace it again.
         */
        if (GuestAnnotationAccess.isAnnotationPresent(method, Fold.class) || GuestAnnotationAccess.isAnnotationPresent(method, GuestFold.class)) {
            return false;
        }

        /* Methods that are always folded don't need to be included. */
        if (GuestAnnotationAccess.isAnnotationPresent(method, GuaranteeFolded.class)) {
            return false;
        }

        /* Deleted methods should not be included in the image. */
        if (annotationSubstitutions.isDeleted(method)) {
            return false;
        }

        /*
         * Methods whose graph cannot be created should not be in the image. Those methods are
         * compiled in a different way and cannot be included in the same way as normal methods.
         */
        if (GuestAnnotationAccess.isAnnotationPresent(method, CConstant.class) || GuestAnnotationAccess.isAnnotationPresent(method, Operation.class) ||
                        GuestAnnotationAccess.isAnnotationPresent(method, NodeIntrinsic.class) || GuestAnnotationAccess.isAnnotationPresent(method, HotSpotOperation.class)) {
            return false;
        }

        /* Methods that are not provided in the current Libc should not be included. */
        if (!method.isConstructor() && !HostedLibCBase.isMethodProvidedInCurrentLibc(method)) {
            return false;
        }

        /* Methods that are not in the native libraries configuration should not be included. */
        if (nativeLibraries == null) {
            nativeLibraries = com.oracle.svm.hosted.c.NativeLibraries.singleton();
            allStaticLibNames = nativeLibraries.getAllStaticLibNames();
        }
        if (!nativeLibraries.isMethodInConfiguration(method)) {
            return false;
        }

        /*
         * Methods from a CLibrary that is not included in the static libraries of the image should
         * not be included.
         */
        CLibraryGuestValue cLibrary = nativeLibraries.getCLibrary(method);
        if (cLibrary != null && allStaticLibNames.stream().noneMatch(lib -> lib.toString().contains(cLibrary.value()))) {
            return false;
        }

        /* Methods with an invocation plugin should not be included. */
        InvocationPlugins invocationPlugins = getProviders(MethodVariant.ORIGINAL_METHOD).getGraphBuilderPlugins().getInvocationPlugins();
        if (invocationPlugins.lookupInvocation(method, bb.getOptions()) != null) {
            return false;
        }

        /* CEntryPoint methods should not be included according to their predicate. */
        CEntryPointGuestValue cEntryPoint = CEntryPointGuestValue.get(method);
        return cEntryPoint == null || GuestAccess.get().callBooleanSupplier(cEntryPoint.include());
    }

    /**
     * Check if an {@link AnalysisField} should be included in the image. For checking its
     * annotations we rely on the {@link GuestAnnotationAccess} unwrapping mechanism to include any
     * annotations injected in the substitution layer.
     */
    @Override
    public boolean isSupportedAnalysisField(BigBang bb, AnalysisField field) {
        if (!platformSupported(field)) {
            return false;
        }

        /* Options should not be in the image */
        if (optionKeyType.isAssignableFrom(OriginalClassProvider.getOriginalType(field.getType()))) {
            return false;
        }

        /* Fields that are always folded don't need to be included. */
        if (field.isGuaranteeFolded()) {
            return false;
        }

        /* Fields that are deleted or substituted should not be in the image. */
        if (GuestAnnotationAccess.isAnnotationPresent(field, Delete.class) || GuestAnnotationAccess.isAnnotationPresent(field, InjectAccessors.class)) {
            return false;
        }

        /* Remaining fields should match the naming conventions. */
        if (verifyNamingConventions) {
            NamingConventionVerifier.checkName(bb, field);
        }

        return super.isSupportedAnalysisField(bb, field);
    }

    /**
     * Check if an original host VM field should be included in the image. This allows us to create
     * the corresponding {@link AnalysisField} lazily, only if it needs to be analyzed
     * <p>
     * There is some redundancy with {@link #isSupportedAnalysisField(BigBang, AnalysisField)},
     * however we keep them separated due to the particularities of the substitution layer.
     * Annotations of {@link AnalysisField}s can be queried directly, but for original host VM
     * fields we need to go via the corresponding substitution field, if any, since the substitution
     * mechanism can inject annotations in the original fields, like @{@link InjectAccessors}.
     */
    @Override
    public boolean isSupportedOriginalField(BigBang bb, ResolvedJavaField field) {
        AnalysisError.guarantee(isOriginalField(field), "Expected an original VM field, found %s", field.getClass());

        if (!platformSupported(field) || field.isInternal()) {
            return false;
        }

        /* Options should not be in the image */
        if (field.getType() instanceof ResolvedJavaType fieldType && optionKeyType.isAssignableFrom(fieldType)) {
            return false;
        }

        /* Fields that are always folded don't need to be included. */
        if (GuestAnnotationAccess.isAnnotationPresent(field, GuaranteeFolded.class)) {
            return false;
        }

        /* Fields that are deleted or substituted should not be in the image. */
        if (annotationSubstitutions.isDeleted(field) || annotationSubstitutions.hasInjectAccessors(field)) {
            return false;
        }

        if (!isSupportedOriginalDeclaredType(bb, field.getType(), field.getDeclaringClass())) {
            return false;
        }

        /* Remaining fields should match the naming conventions. */
        if (verifyNamingConventions) {
            NamingConventionVerifier.checkName(bb, field);
        }

        return super.isSupportedOriginalField(bb, field);
    }

    /**
     * Determine if a type should be included in the shared layer.
     */
    @Override
    public boolean isTypeIncludedInSharedLayer(ResolvedJavaType type) {
        // GR-71702 will prevent batch registering svm.core elements as roots
        return !isJDKGraalCompilerType(type);
    }

    private static boolean isJDKGraalCompilerType(ResolvedJavaType type) {
        return type.toJavaName().startsWith("jdk.graal.compiler");
    }

    /**
     * Determine if a field should be force-included in the shared layer.
     */
    @Override
    public boolean isFieldIncludedInSharedLayer(ResolvedJavaField field) {
        if (isAlwaysClosedField(field)) {
            return false;
        }
        return super.isFieldIncludedInSharedLayer(field);
    }

    @Override
    public boolean isAlwaysClosedField(ResolvedJavaField field) {
        /* Note that DynamicHub may not be seen as core. */
        return closedWorldFields.contains(OriginalFieldProvider.getOriginalField(field));
    }

    @Override
    public boolean isClosedTypeWorld() {
        return isClosedTypeWorld;
    }

    @Override
    public boolean enableTrackAcrossLayers() {
        return buildingSharedLayer();
    }

    @Override
    public boolean enableReachableInCurrentLayer() {
        return buildingExtensionLayer;
    }

    @Override
    public boolean installableInLayer(AnalysisField aField) {
        return layeredStaticFieldSupport.installableInLayer(aField);
    }

    @Override
    public boolean preventConstantFolding(AnalysisField aField) {
        return layeredStaticFieldSupport.preventConstantFolding(aField);
    }

    private final List<BiPredicate<AnalysisMethod, AnalysisMethod>> neverInlineTrivialHandlers = new CopyOnWriteArrayList<>();

    public void registerNeverInlineTrivialHandler(BiPredicate<AnalysisMethod, AnalysisMethod> handler) {
        neverInlineTrivialHandlers.add(handler);
    }

    public boolean neverInlineTrivial(AnalysisMethod caller, AnalysisMethod callee) {
        if (!callee.canBeInlined()) {
            return true;
        }
        NeverInlineTrivialGuestValue neverInlineTrivial = NeverInlineTrivialGuestValue.get(callee);
        if (neverInlineTrivial != null) {
            List<ResolvedJavaType> onlyWith = neverInlineTrivial.onlyWith();
            if (shouldEvaluateNeverInlineTrivialOnlyWith(onlyWith)) {
                return evaluateOnlyWith(onlyWith, callee.toString(), null);
            }
            return true;
        }
        for (var handler : neverInlineTrivialHandlers) {
            if (handler.test(caller, callee)) {
                return true;
            }
        }
        if (!SubstrateOptions.NeverInlineTrivial.hasBeenSet()) {
            return false;
        }
        return SubstrateOptions.NeverInlineTrivial.getValue().values().stream().anyMatch(re -> MethodFilter.parse(re).matches(callee));
    }

    private static boolean shouldEvaluateNeverInlineTrivialOnlyWith(List<ResolvedJavaType> onlyWith) {
        return onlyWith.size() != 1 || !onlyWith.getFirst().equals(GuestAccess.get().lookupType(NeverInlineTrivial.NeverInlined.class));
    }

    public static boolean evaluateOnlyWith(Class<?>[] onlyWith, String context, Class<?> originalClass) {
        for (Class<?> onlyWithClass : onlyWith) {
            Object onlyWithProvider;
            try {
                onlyWithProvider = ReflectionUtil.newInstance(onlyWithClass);
            } catch (ReflectionUtil.ReflectionUtilError ex) {
                throw UserError.abort(ex.getCause(), "Class specified as onlyWith for %s cannot be loaded or instantiated: %s", context, onlyWithClass.getTypeName());
            }

            boolean onlyWithResult;
            if (onlyWithProvider instanceof BooleanSupplier) {
                onlyWithResult = ((BooleanSupplier) onlyWithProvider).getAsBoolean();
            } else if (onlyWithProvider instanceof Predicate) {
                @SuppressWarnings("unchecked")
                Predicate<Class<?>> predicate = (Predicate<Class<?>>) onlyWithProvider;
                onlyWithResult = predicate.test(originalClass);
            } else {
                throw UserError.abort("Class specified as onlyWith for %s does not implement %s or %s",
                                context, BooleanSupplier.class.getSimpleName(), Predicate.class.getSimpleName());
            }

            if (!onlyWithResult) {
                return false;
            }
        }
        return true;
    }

    public static boolean evaluateOnlyWith(List<ResolvedJavaType> onlyWith, String context, ResolvedJavaType originalType) {
        GuestAccess guestAccess = GuestAccess.get();
        for (ResolvedJavaType onlyWithType : onlyWith) {
            boolean onlyWithResult;
            if (guestAccess.elements.java_util_function_BooleanSupplier.isAssignableFrom(onlyWithType)) {
                onlyWithResult = guestAccess.callBooleanSupplier(onlyWithType);
            } else if (guestAccess.elements.java_util_function_Predicate.isAssignableFrom(onlyWithType)) {
                JavaConstant originalClass = originalType == null ? JavaConstant.NULL_POINTER
                                : guestAccess.getProviders().getConstantReflection().asJavaClass(OriginalClassProvider.getOriginalType(originalType));
                onlyWithResult = guestAccess.callPredicate(onlyWithType, originalClass);
            } else {
                throw UserError.abort("Class specified as onlyWith for %s does not implement %s or %s", context,
                                BooleanSupplier.class.getSimpleName(), Predicate.class.getSimpleName());
            }
            if (!onlyWithResult) {
                return false;
            }
        }
        return true;
    }

    @Override
    public Comparator<? super ResolvedJavaType> getTypeComparator() {
        return (Comparator<ResolvedJavaType>) (o1, o2) -> {
            return HostedUniverse.TYPE_COMPARATOR.compare((HostedType) o1, (HostedType) o2);
        };
    }

    /**
     * According to the Java VM specification, final instance fields are only allowed to be written
     * in a constructor. But some compilers violate the spec, notably the Scala compiler. This means
     * final fields of image heap objects can be modified at image run time, and constant folding
     * such fields at image build time would fold in the wrong value. As a workaround, we record
     * which final instance fields are written outside of a constructor, and disable constant
     * folding for those fields.
     *
     * Note that there can be races: A constant folding can happen during bytecode parsing before
     * the store was recorded. Currently, we do not encounter that problem because constant folding
     * only happens after static analysis. But there would not be a good solution other than
     * aborting the image build, because a constant folding cannot be reversed.
     */
    public void recordFieldStore(ResolvedJavaField field, ResolvedJavaMethod method) {
        if (!field.isStatic() && field.isFinal() && (!method.isConstructor() || !field.getDeclaringClass().equals(method.getDeclaringClass()))) {
            AnalysisField aField = field instanceof HostedField ? ((HostedField) field).getWrapped() : (AnalysisField) field;
            finalFieldsInitializedOutsideOfConstructor.add(aField);
        }
    }

    /**
     * Check the set of well-known {@link Stable} fields and if any of them is already initialized
     * (has a non-default value), allow its constant folding. This method should be called <b>before
     * analysis</b> but after all {@link Feature#beforeAnalysis} callbacks finished to give features
     * a chance to initialize the {@link Stable} fields.
     *
     * @see #stableFieldsToFoldBeforeAnalysis
     *
     * @implNote The "set" is currently only a single field {@code Unsafe.memoryAccessWarned}, but
     *           we may extend that in the future.
     */
    public void checkWellKnownStableFieldsBeforeAnalysis(BigBang bb) {
        assert !BuildPhaseProvider.isAnalysisStarted() : "This method should be called before the analysis is started.";
        /*
         * Folding of Unsafe.memoryAccessWarned is important to remove the code that prints the
         * warning when unsafe is used for the first time (see Unsafe.beforeMemoryAccess), which
         * would otherwise be marked as reachable. Unsafe.memoryAccessWarned is not initialized
         * early enough in every build, but if it is already initialized by this point, it is
         * beneficial to fold it.
         */
        var field = ReflectionUtil.lookupField(loader.findClassOrFail("sun.misc.Unsafe"), "memoryAccessWarned");
        try {
            var memoryAccessWarned = (boolean) field.get(null);
            if (memoryAccessWarned) {
                allowStableFieldFoldingBeforeAnalysis(bb.getMetaAccess().lookupJavaField(field));
            }
        } catch (IllegalAccessException e) {
            throw VMError.shouldNotReachHere(e);
        }
    }

    /**
     * @see #stableFieldsToFoldBeforeAnalysis
     */
    public boolean allowConstantFolding(ResolvedJavaField field) {
        AnalysisField aField = field instanceof HostedField ? ((HostedField) field).getWrapped() : (AnalysisField) field;
        if (!BuildPhaseProvider.isAnalysisFinished() && !aField.isFinal() &&
                        GuestAnnotationAccess.isAnnotationPresent(aField, Stable.class)) {
            return stableFieldsToFoldBeforeAnalysis.contains(aField);
        }
        return !finalFieldsInitializedOutsideOfConstructor.contains(aField);
    }

    /**
     * Allows the given {@link Stable} field to be folded before analysis. Use with caution and only
     * when you know that the given field is initialized before any method that reads its value is
     * parsed, because trying to fold such a {@link Stable} field which still has a default value by
     * the time the analysis is started results in a <b>build failure</b>, because if the
     * initialization occurs later, the folding might result in <i>non-deterministic behavior</i>,
     * as the field will get folded before/during analysis only in some builds when the
     * initialization happened fast enough, resulting in unstable number of reachable methods and
     * unstable decisions of the simulation of class initializers.
     * <p>
     * This method can be applied only if the following conditions are met:
     * <ol>
     * <li>The declaring class of the field should be explicitly registered for <i>build time
     * initialization</i>.</li>
     * <li>The field should be annotated with {@link Stable}.</li>
     * </ol>
     *
     * @see #stableFieldsToFoldBeforeAnalysis
     * @see SimulateClassInitializerSupport
     */
    public void allowStableFieldFoldingBeforeAnalysis(AnalysisField field) {
        String fieldFormat = field.format("%H.%n");
        VMError.guarantee(classInitializationSupport.shouldInitializeAtBuildTime(field.getDeclaringClass()),
                        "Only fields of classes explicitly configured for build time initialization are allowed: %s.", fieldFormat);
        VMError.guarantee(AnnotationValueSupport.getAnnotationValue(field.getWrapped(), Stable.class) != null, "This method should only be called for fields annotated with @Stable: %s.",
                        fieldFormat);
        VMError.guarantee(stableFieldsToFoldBeforeAnalysis.add(field), "Field %s is already registered.", fieldFormat);
    }

    @Override
    public Object parseGraph(BigBang bb, DebugContext debug, AnalysisMethod method) {
        if (parsingSupport != null) {
            return parsingSupport.parseGraph(bb, debug, method);
        } else {
            return super.parseGraph(bb, debug, method);
        }
    }

    @Override
    public boolean validateGraph(PointsToAnalysis bb, StructuredGraph graph) {
        if (parsingSupport != null) {
            return parsingSupport.validateGraph(bb, graph);
        } else {
            return super.validateGraph(bb, graph);
        }
    }

    @Override
    public StructuredGraph.AllowAssumptions allowAssumptions(AnalysisMethod method) {
        if (parsingSupport != null) {
            if (parsingSupport.allowAssumptions(method)) {
                return StructuredGraph.AllowAssumptions.YES;
            }
        }
        return super.allowAssumptions(method);
    }

    @Override
    public boolean recordInlinedMethods(AnalysisMethod method) {
        if (parsingSupport != null) {
            return parsingSupport.recordInlinedMethods(method);
        }
        return super.recordInlinedMethods(method);
    }

    @Override
    public HostedProviders getProviders(MethodVariant.MethodVariantKey key) {
        if (parsingSupport != null) {
            HostedProviders p = parsingSupport.getHostedProviders(key);
            if (p != null) {
                return p;
            }
        }
        return super.getProviders(key);
    }

    @Override
    public MethodVariantsAnalysisPolicy getMethodVariantsAnalysisPolicy() {
        return methodVariantsAnalysisPolicy;
    }

    @Override
    public boolean ignoreInstanceOfTypeDisallowed() {
        if (ClassInitializationOptions.AllowDeprecatedInitializeAllClassesAtBuildTime.getValue()) {
            /*
             * Compatibility mode for Helidon MP: It initializes all classes at build time, and
             * relies on the side effect of a class initializer of a class that is only used in an
             * instanceof. See https://github.com/oracle/graal/pull/5224#issuecomment-1279586997 for
             * details.
             */
            return true;
        }
        return super.ignoreInstanceOfTypeDisallowed();
    }

    @Override
    public Predicate<AnalysisType> getStrengthenGraphsTypePredicate(MethodVariant.MethodVariantKey key) {
        if (parsingSupport != null) {
            var result = parsingSupport.getStrengthenGraphsTypePredicate(key);
            if (result != null) {
                return result;
            }
        }
        return super.getStrengthenGraphsTypePredicate(key);
    }

    @Override
    public boolean allowConstantFolding(AnalysisMethod method) {
        /*
         * Currently constant folding is only enabled for original methods which do not deoptimize.
         * More work is needed to support it within deoptimization targets and runtime-compiled
         * methods.
         */
        return method.isOriginalMethod() && !SubstrateCompilationDirectives.singleton().isRegisteredForDeoptTesting(method);
    }

    public SimulateClassInitializerSupport createSimulateClassInitializerSupport(AnalysisMetaAccess aMetaAccess) {
        return new SimulateClassInitializerSupport(aMetaAccess, this);
    }

    public ConstantExpressionRegistry getConstantExpressionRegistry() {
        return constantExpressionRegistry;
    }

    @Override
    public EconomicSet<Module> getSharedLayerForbiddenModules() {
        return sharedLayerForbiddenModules;
    }

    @Override
    public String loaderName(AnalysisType type) {
        var originalLoader = OriginalClassProvider.getJavaClass(type).getClassLoader();
        var runtimeLoader = dynamicHub(type).getClassLoader();
        if (Objects.equals(originalLoader, runtimeLoader)) {
            return loaderName(originalLoader);
        }
        return loaderName(originalLoader) + "->" + loaderName(runtimeLoader);
    }
}
