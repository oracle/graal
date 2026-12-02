/*
 * Copyright (c) 2012, 2026, Oracle and/or its affiliates. All rights reserved.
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

import static com.oracle.graal.pointsto.api.PointstoOptions.UseExperimentalReachabilityAnalysis;
import static com.oracle.svm.core.imagelayer.LayeredImageOptions.LayerCreate;
import static com.oracle.svm.hosted.NativeImageOptions.DiagnosticsDir;
import static com.oracle.svm.hosted.NativeImageOptions.DiagnosticsMode;
import static jdk.graal.compiler.hotspot.JVMCIVersionCheck.OPEN_LABSJDK_RELEASE_URL_PATTERN;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.ListIterator;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.graalvm.collections.EconomicSet;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.c.CContext;
import org.graalvm.nativeimage.c.constant.CConstant;
import org.graalvm.nativeimage.c.constant.CEnum;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.c.struct.CPointerTo;
import org.graalvm.nativeimage.c.struct.CStruct;
import org.graalvm.nativeimage.c.struct.RawPointerTo;
import org.graalvm.nativeimage.c.struct.RawStructure;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.Feature.OnAnalysisExitAccess;
import org.graalvm.nativeimage.impl.APIDeprecationSupport;
import org.graalvm.nativeimage.impl.AnnotationExtractor;
import org.graalvm.nativeimage.impl.CConstantValueSupport;
import org.graalvm.nativeimage.impl.RuntimeSerializationSupport;
import org.graalvm.nativeimage.impl.RuntimeStateSupport;
import org.graalvm.nativeimage.impl.SizeOfSupport;
import org.graalvm.nativeimage.impl.VMRuntimeSupport;
import org.graalvm.word.PointerBase;
import com.oracle.graal.pointsto.AnalysisObjectScanningObserver;
import com.oracle.graal.pointsto.AnalysisPolicy;
import com.oracle.graal.pointsto.BigBang;
import com.oracle.graal.pointsto.ClassInclusionPolicy;
import com.oracle.graal.pointsto.ObjectScanningObserver;
import com.oracle.graal.pointsto.api.PointstoOptions;
import com.oracle.graal.pointsto.constraints.UnsupportedFeatureException;
import com.oracle.graal.pointsto.flow.context.bytecode.BytecodeSensitiveAnalysisPolicy;
import com.oracle.graal.pointsto.heap.HeapSnapshotVerifier;
import com.oracle.graal.pointsto.heap.HostedValuesProvider;
import com.oracle.graal.pointsto.heap.ImageHeap;
import com.oracle.graal.pointsto.heap.ImageHeapScanner;
import com.oracle.graal.pointsto.infrastructure.SubstitutionProcessor;
import com.oracle.graal.pointsto.infrastructure.WrappedJavaMethod;
import com.oracle.graal.pointsto.meta.AnalysisFactory;
import com.oracle.graal.pointsto.meta.AnalysisMetaAccess;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.graal.pointsto.meta.AnalysisUniverse;
import com.oracle.graal.pointsto.meta.HostedProviders;
import com.oracle.graal.pointsto.meta.PointsToAnalysisFactory;
import com.oracle.graal.pointsto.reports.AnalysisReporter;
import com.oracle.graal.pointsto.typestate.DefaultAnalysisPolicy;
import com.oracle.graal.pointsto.util.AnalysisError;
import com.oracle.graal.pointsto.util.Timer.StopTimer;
import com.oracle.graal.pointsto.util.TimerCollection;
import com.oracle.graal.reachability.DirectMethodProcessingHandler;
import com.oracle.graal.reachability.MethodSummaryBasedHandler;
import com.oracle.graal.reachability.MethodSummaryProvider;
import com.oracle.graal.reachability.ReachabilityAnalysisFactory;
import com.oracle.graal.reachability.ReachabilityMethodProcessingHandler;
import com.oracle.graal.reachability.ReachabilityObjectScanner;
import com.oracle.graal.reachability.SimpleInMemoryMethodSummaryProvider;
import com.oracle.svm.common.meta.MethodVariant;
import com.oracle.svm.core.BuildArtifacts;
import com.oracle.svm.core.BuildPhaseProviderImpl;
import com.oracle.svm.core.ClassLoaderSupport;
import com.oracle.svm.core.ForeignSupport;
import com.oracle.svm.core.FutureDefaultsOptions;
import com.oracle.svm.core.GuestImageSingletonSupport;
import com.oracle.svm.core.LinkerInvocation;
import com.oracle.svm.core.MethodRefHolder;
import com.oracle.svm.core.MissingRegistrationSupport;
import com.oracle.svm.core.OS;
import com.oracle.svm.core.ParsingReason;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.c.libc.BionicLibC;
import com.oracle.svm.core.c.libc.GLibC;
import com.oracle.svm.core.c.libc.LibCBase;
import com.oracle.svm.core.c.libc.MuslLibC;
import com.oracle.svm.core.c.libc.NoLibC;
import com.oracle.svm.core.c.libc.TemporaryBuildDirectoryProvider;
import com.oracle.svm.core.c.struct.OffsetOf;
import com.oracle.svm.core.cpufeature.RuntimeCPUFeatureCheck;
import com.oracle.svm.core.graal.EconomyGraalConfiguration;
import com.oracle.svm.core.graal.GraalConfiguration;
import com.oracle.svm.core.graal.RuntimeCompilation;
import com.oracle.svm.core.graal.code.SubstrateBackend;
import com.oracle.svm.core.graal.code.SubstratePlatformConfigurationProvider;
import com.oracle.svm.core.graal.jdk.SubstrateArraycopySnippets;
import com.oracle.svm.core.graal.lir.VerifyCFunctionReferenceMapsLIRPhase;
import com.oracle.svm.core.graal.meta.RuntimeConfiguration;
import com.oracle.svm.core.graal.meta.SubstrateForeignCallsProvider;
import com.oracle.svm.core.graal.meta.SubstrateLoweringProvider;
import com.oracle.svm.core.graal.meta.SubstrateReplacements;
import com.oracle.svm.core.graal.meta.SubstrateStampProvider;
import com.oracle.svm.core.graal.phases.CollectDeoptimizationSourcePositionsPhase;
import com.oracle.svm.core.graal.phases.DeadStoreRemovalPhase;
import com.oracle.svm.core.graal.phases.OptimizeExceptionPathsPhase;
import com.oracle.svm.core.graal.phases.RemoveUnwindPhase;
import com.oracle.svm.core.graal.phases.SubstrateSafepointInsertionPhase;
import com.oracle.svm.core.graal.snippets.DeoptTester;
import com.oracle.svm.core.graal.snippets.NodeLoweringProvider;
import com.oracle.svm.core.graal.word.SubstrateWordOperationPlugins;
import com.oracle.svm.core.graal.word.SubstrateWordTypes;
import com.oracle.svm.core.heap.BarrierSetProvider;
import com.oracle.svm.core.heap.RestrictHeapAccessCallees;
import com.oracle.svm.core.hub.DynamicHub;
import com.oracle.svm.core.image.ImageHeapLayoutInfo;
import com.oracle.svm.core.image.ImageHeapLayouter;
import com.oracle.svm.core.image.ImageHeapObjectSorter;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.imagelayer.LayeredImageOptions;
import com.oracle.svm.core.jdk.ImageKindInfoSingleton;
import com.oracle.svm.core.jdk.ServiceCatalogSupport;
import com.oracle.svm.core.layeredimagesingleton.LoadedLayeredImageSingletonInfo;
import com.oracle.svm.core.snippets.SnippetRuntime;
import com.oracle.svm.core.util.ExitStatus;
import com.oracle.svm.core.util.InterruptImageBuilding;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.core.util.UserErrorSupportImpl;
import com.oracle.svm.guest.staging.config.SubstrateGuestLibC;
import com.oracle.svm.guest.staging.jdk.RuntimeSupport;
import com.oracle.svm.guest.staging.meta.MethodOffset;
import com.oracle.svm.guest.staging.meta.MethodPointer;
import com.oracle.svm.guest.staging.option.RuntimeOptionValues;
import com.oracle.svm.guest.staging.option.SharedLayerRuntimeOptionsValues;
import com.oracle.svm.guest.staging.util.LayeredHostedImageHeapMapCollector;
import com.oracle.svm.guest.staging.util.LayeredImageHeapMapStore;
import com.oracle.svm.guest.staging.util.ObservableImageHeapMapProvider;
import com.oracle.svm.hosted.BuildArtifactsExporter.BuildArtifactsImpl;
import com.oracle.svm.hosted.FeatureImpl.AfterAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.AfterCompilationAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.AfterHeapLayoutAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.AfterImageWriteAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.AfterRegistrationAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeCompilationAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeHeapLayoutAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeImageWriteAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeUniverseBuildingAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.ConcurrentAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.DuringAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.OnAnalysisExitAccessImpl;
import com.oracle.svm.hosted.ProgressReporter.ReporterClosable;
import com.oracle.svm.hosted.ameta.AnalysisConstantFieldProvider;
import com.oracle.svm.hosted.ameta.AnalysisConstantReflectionProvider;
import com.oracle.svm.hosted.ameta.FieldValueInterceptionSupport;
import com.oracle.svm.hosted.ameta.SVMHostedValueProvider;
import com.oracle.svm.hosted.analysis.Inflation;
import com.oracle.svm.hosted.analysis.NativeImagePointsToAnalysis;
import com.oracle.svm.hosted.analysis.NativeImageReachabilityAnalysisEngine;
import com.oracle.svm.hosted.analysis.ReachabilityTracePrinter;
import com.oracle.svm.hosted.analysis.SVMAnalysisMetaAccess;
import com.oracle.svm.hosted.analysis.SubstrateUnsupportedFeatures;
import com.oracle.svm.hosted.analysis.tesa.TesaEngine;
import com.oracle.svm.hosted.c.CAnnotationProcessorCache;
import com.oracle.svm.hosted.c.CConstantValueSupportImpl;
import com.oracle.svm.hosted.c.CGlobalDataFeature;
import com.oracle.svm.hosted.c.NativeLibraries;
import com.oracle.svm.hosted.c.OffsetOfSupportImpl;
import com.oracle.svm.hosted.c.SizeOfSupportImpl;
import com.oracle.svm.hosted.c.codegen.CCompilerInvoker;
import com.oracle.svm.hosted.c.libc.HostedLibCBase;
import com.oracle.svm.hosted.cenum.CEnumCallWrapperSubstitutionProcessor;
import com.oracle.svm.hosted.classinitialization.ClassInitializationFeature;
import com.oracle.svm.hosted.classinitialization.ClassInitializationSupport;
import com.oracle.svm.hosted.classinitialization.SimulateClassInitializerSupport;
import com.oracle.svm.hosted.code.CEntryPointCallStubSupport;
import com.oracle.svm.hosted.code.CEntryPointData;
import com.oracle.svm.hosted.code.CEntryPointGuestValue;
import com.oracle.svm.hosted.code.CFunctionSubstitutionProcessor;
import com.oracle.svm.hosted.code.CompileQueue;
import com.oracle.svm.hosted.code.HostedRuntimeConfigurationBuilder;
import com.oracle.svm.hosted.code.NativeMethodSubstitutionProcessor;
import com.oracle.svm.hosted.code.RestrictHeapAccessCalleesImpl;
import com.oracle.svm.hosted.code.SnippetCompilationPolicy;
import com.oracle.svm.hosted.diagnostic.HostedHeapDumpHandler;
import com.oracle.svm.hosted.heap.ObservableImageHeapMapProviderImpl;
import com.oracle.svm.hosted.heap.SVMImageHeapScanner;
import com.oracle.svm.hosted.heap.SVMImageHeapVerifier;
import com.oracle.svm.hosted.image.AbstractImage;
import com.oracle.svm.hosted.image.AbstractImage.NativeImageKind;
import com.oracle.svm.hosted.image.NativeImageCodeCache;
import com.oracle.svm.hosted.image.NativeImageCodeCacheFactory;
import com.oracle.svm.hosted.image.NativeImageHeap;
import com.oracle.svm.hosted.image.PreserveOptionsSupport;
import com.oracle.svm.hosted.imagelayer.AccessImageSingletonFeature;
import com.oracle.svm.hosted.imagelayer.HostedImageLayerBuildingSupport;
import com.oracle.svm.hosted.imagelayer.LayeredFoldFeature;
import com.oracle.svm.hosted.imagelayer.SVMImageLayerLoader;
import com.oracle.svm.hosted.imagelayer.SVMImageLayerSnapshotUtil;
import com.oracle.svm.hosted.imagelayer.SVMImageLayerWriter;
import com.oracle.svm.hosted.jdk.localization.LocalizationFeature;
import com.oracle.svm.hosted.meta.HostedConstantReflectionProvider;
import com.oracle.svm.hosted.meta.HostedMetaAccess;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.meta.HostedSnippetReflectionProvider;
import com.oracle.svm.hosted.meta.HostedUniverse;
import com.oracle.svm.hosted.meta.UniverseBuilder;
import com.oracle.svm.hosted.methodhandles.SVMMethodHandleWithExceptionPlugin;
import com.oracle.svm.hosted.option.HostedOptionProvider;
import com.oracle.svm.hosted.phases.CInterfaceInvocationPlugin;
import com.oracle.svm.hosted.phases.ConstantFoldLoadFieldPlugin;
import com.oracle.svm.hosted.phases.DevirtualizeInterfaceCallPlugin;
import com.oracle.svm.hosted.phases.EarlyConstantFoldLoadFieldPlugin;
import com.oracle.svm.hosted.phases.GuestFoldInvocationPlugin;
import com.oracle.svm.hosted.phases.ImageBuildStatisticsCounterPhase;
import com.oracle.svm.hosted.phases.InjectedAccessorsPlugin;
import com.oracle.svm.hosted.phases.PruneFrameStateValuesPhase;
import com.oracle.svm.hosted.phases.SubstrateClassInitializationPlugin;
import com.oracle.svm.hosted.phases.VerifyDeoptLIRFrameStatesPhase;
import com.oracle.svm.hosted.phases.VerifyNoGuardsPhase;
import com.oracle.svm.hosted.pltgot.PLTGOTOptions;
import com.oracle.svm.hosted.reflect.ReflectionFeature;
import com.oracle.svm.hosted.reflect.proxy.ProxyRenamingSubstitutionProcessor;
import com.oracle.svm.hosted.snippets.SubstrateGraphBuilderPlugins;
import com.oracle.svm.hosted.substitute.AnnotationSubstitutionProcessor;
import com.oracle.svm.hosted.substitute.DeletedFieldsPlugin;
import com.oracle.svm.hosted.substitute.DynamicHubPlugin;
import com.oracle.svm.hosted.substitute.SubstitutionInvocationPlugins;
import com.oracle.svm.hosted.util.CPUTypeAArch64;
import com.oracle.svm.hosted.util.CPUTypeAMD64;
import com.oracle.svm.hosted.util.CPUTypeRISCV64;
import com.oracle.svm.shared.ImageLayerBuildingSupportProvider;
import com.oracle.svm.shared.c.libc.LibCKind;
import com.oracle.svm.shared.option.HostedOptionValues;
import com.oracle.svm.shared.option.OptionClassFilter;
import com.oracle.svm.shared.option.SubstrateOptionsParser;
import com.oracle.svm.shared.singletons.ImageSingletonsSupportImpl;
import com.oracle.svm.shared.singletons.ImageSingletonsSupportImpl.HostedManagement;
import com.oracle.svm.shared.singletons.LayeredImageSingletonSupport;
import com.oracle.svm.shared.util.ClassUtil;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.ReflectionUtil.ReflectionUtilError;
import com.oracle.svm.shared.util.StringUtil;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.ImageBuildStatistics;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.JVMCIRuntimeClassInitializationSupport;
import jdk.graal.compiler.api.replacements.SnippetReflectionProvider;
import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.common.NativeImageSupport;
import jdk.graal.compiler.core.common.spi.ForeignCallsProvider;
import jdk.graal.compiler.core.common.spi.MetaAccessExtensionProvider;
import jdk.graal.compiler.core.common.util.CompilationAlarm;
import jdk.graal.compiler.debug.DebugCloseable;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.debug.DebugContext.Builder;
import jdk.graal.compiler.debug.DebugDumpScope;
import jdk.graal.compiler.debug.Indent;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.java.BciBlockMapping;
import jdk.graal.compiler.lir.phases.LIRSuites;
import jdk.graal.compiler.loop.phases.ConvertDeoptimizeToGuardPhase;
import jdk.graal.compiler.nodes.GraphEncoder;
import jdk.graal.compiler.nodes.gc.BarrierSet;
import jdk.graal.compiler.nodes.graphbuilderconf.ClassInitializationPlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.GeneratedPluginFactory;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins;
import jdk.graal.compiler.nodes.graphbuilderconf.NodePlugin;
import jdk.graal.compiler.nodes.spi.CoreProviders;
import jdk.graal.compiler.nodes.spi.LoweringProvider;
import jdk.graal.compiler.nodes.spi.StampProvider;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.FloatingGuardPhase;
import jdk.graal.compiler.phases.PhaseSuite;
import jdk.graal.compiler.phases.Speculative;
import jdk.graal.compiler.phases.common.AbstractInliningPhase;
import jdk.graal.compiler.phases.common.AddressLoweringPhase;
import jdk.graal.compiler.phases.common.CanonicalizerPhase;
import jdk.graal.compiler.phases.common.DeoptimizationGroupingPhase;
import jdk.graal.compiler.phases.common.FinalCanonicalizerPhase;
import jdk.graal.compiler.phases.common.FrameStateAssignmentPhase;
import jdk.graal.compiler.phases.common.LoopSafepointInsertionPhase;
import jdk.graal.compiler.phases.common.TransplantGraphsPhase;
import jdk.graal.compiler.phases.schedule.SchedulePhase;
import jdk.graal.compiler.phases.tiers.HighTierContext;
import jdk.graal.compiler.phases.tiers.LowTierContext;
import jdk.graal.compiler.phases.tiers.MidTierContext;
import jdk.graal.compiler.phases.tiers.Suites;
import jdk.graal.compiler.phases.util.Providers;
import jdk.graal.compiler.printer.GraalDebugHandlersFactory;
import jdk.graal.compiler.replacements.NodeIntrinsificationProvider;
import jdk.graal.compiler.replacements.StandardGraphBuilderPlugins;
import jdk.graal.compiler.replacements.TargetGraphBuilderPlugins;
import jdk.graal.compiler.word.WordOperationPlugin;
import jdk.graal.compiler.word.WordTypes;
import jdk.internal.loader.ClassLoaders;
import jdk.vm.ci.aarch64.AArch64;
import jdk.vm.ci.amd64.AMD64;
import jdk.vm.ci.code.Architecture;
import jdk.vm.ci.code.CodeCacheProvider;
import jdk.vm.ci.code.TargetDescription;
import jdk.vm.ci.meta.Constant;
import jdk.vm.ci.meta.ConstantReflectionProvider;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.MethodHandleAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.riscv64.RISCV64;

public class NativeImageGenerator {
    protected final FeatureHandler featureHandler;
    protected final ImageClassLoader loader;
    protected final HostedOptionProvider optionProvider;
    protected final ProgressReporter reporter;

    protected AnalysisUniverse aUniverse;
    protected HostedUniverse hUniverse;
    protected Inflation bb;
    protected NativeLibraries nativeLibraries;
    protected AbstractImage image;
    protected AtomicBoolean buildStarted = new AtomicBoolean();

    protected MainEntryPoint mainEntryPoint;

    public NativeImageGenerator(ImageClassLoader loader, HostedOptionProvider optionProvider, MainEntryPoint mainEntryPoint, ProgressReporter reporter) {
        this(loader, optionProvider, mainEntryPoint, reporter, new FeatureHandler());
    }

    protected NativeImageGenerator(ImageClassLoader loader, HostedOptionProvider optionProvider, MainEntryPoint mainEntryPoint, ProgressReporter reporter, FeatureHandler featureHandler) {
        this.loader = loader;
        this.mainEntryPoint = mainEntryPoint;
        this.featureHandler = featureHandler;
        this.optionProvider = optionProvider;
        this.reporter = reporter;
        optionProvider.getHostedValues().put(CompilationAlarm.Options.CompilationNoProgressPeriod, 0D);

        if (!optionProvider.getHostedValues().containsKey(BciBlockMapping.Options.MaxDuplicationFactor)) {
            /*
             * Not being able to parse irreducible loops and jsr/ret structures means that image
             * generation fails. We therefore allow a good bit of duplication.
             */
            optionProvider.getHostedValues().put(BciBlockMapping.Options.MaxDuplicationFactor, 10.0);
        }
    }

    public static Platform loadPlatform(ClassLoader classLoader, String platformClassName) throws ClassNotFoundException {
        Class<?> platformClass;

        platformClass = classLoader.loadClass(platformClassName);

        Object result;
        try {
            result = ReflectionUtil.newInstance(platformClass);
        } catch (ReflectionUtilError ex) {
            throw UserError.abort(ex.getCause(), "Could not instantiate platform class %s. Ensure the class is not abstract and has a no-argument constructor.", platformClassName);
        }

        if (!(result instanceof Platform)) {
            throw UserError.abort("Platform class %s does not implement %s", platformClassName, Platform.class.getTypeName());
        }
        return (Platform) result;
    }

    public static Platform loadPlatform(String os, String arch) {
        ServiceLoader<Platform> loader = ServiceLoader.load(Platform.class);
        for (Platform platform : loader) {
            if (platform.getOS().equals(os) && platform.getArchitecture().equals(arch)) {
                return platform;
            }
        }
        throw UserError.abort("Platform specified as " + os + "-" + arch + " isn't supported.");
    }

    public static Platform getTargetPlatform(ClassLoader classLoader) {
        /*
         * We cannot use a regular hosted option for the platform class: The code that instantiates
         * the platform class runs before options are parsed, because option parsing depends on the
         * platform (there can be platform-specific options). So we need to use a regular system
         * property to specify a platform class explicitly on the command line.
         */

        String platformClassName = System.getProperty(Platform.PLATFORM_PROPERTY_NAME);
        if (platformClassName != null) {
            try {
                return loadPlatform(classLoader, platformClassName);
            } catch (ClassNotFoundException ex) {
                throw UserError.abort("Could not find platform class %s that was specified explicitly on the command line using the system property %s",
                                platformClassName, Platform.PLATFORM_PROPERTY_NAME);
            }
        }

        String os = System.getProperty("svm.targetPlatformOS");
        if (os == null) {
            os = OS.getCurrent().className.toLowerCase(Locale.ROOT);
        }

        String arch = System.getProperty("svm.targetPlatformArch");
        if (arch == null) {
            arch = SubstrateUtil.getArchitectureName();
        }

        return loadPlatform(os, arch);
    }

    /**
     * Duplicates the logic in {@link Platform#includedIn(Class)}, but can be used in cases where
     * the VMConfiguration is not yet set up.
     */
    public static boolean includedIn(Platform platform, Class<? extends Platform> platformGroup) {
        return platformGroup.isInstance(platform);
    }

    /**
     * Returns true if the provided platform is included in at least one of the provided platform
     * groups defined by the annotation. Also returns true if no annotation is provided.
     */
    public static boolean includedIn(Platform platform, Platforms platformsAnnotation) {
        if (platformsAnnotation == null) {
            return true;
        }
        for (Class<? extends Platform> platformGroup : platformsAnnotation.value()) {
            if (includedIn(platform, platformGroup)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns whether {@code platform} is assignable to at least one entry in {@code platforms}.
     */
    public static boolean includedIn(ResolvedJavaType platform, List<ResolvedJavaType> platforms) {
        for (ResolvedJavaType platformGroup : platforms) {
            if (platformGroup.isAssignableFrom(platform)) {
                return true;
            }
        }
        return false;
    }

    private static void loadAndInstallLayeredSingletons(HostedImageLayerBuildingSupport support, HostedManagement hostedSingletonManagement) {
        /*
         * Note we are intentionally adding this singleton early as build flags may depend on it. We
         * also intentionally do not mark this singleton as a LayerImageSingleton to prevent
         * circular dependency complications.
         */
        ImageSingletons.add(ImageLayerBuildingSupportProvider.class, support);

        EconomicSet<Class<?>> loadedSingletonKeys = EconomicSet.emptySet();
        if (support.getSingletonLoader() != null) {
            /*
             * Note eventually this may need to be moved to a later point after the Options Image
             * Singleton is installed.
             */
            loadedSingletonKeys = hostedSingletonManagement.installSingletons(support.getSingletonLoader().loadImageSingletons());
        }
        /* Document what was installed during loading. */
        ImageSingletons.add(LoadedLayeredImageSingletonInfo.class, new LoadedLayeredImageSingletonInfo(loadedSingletonKeys));
    }

    protected SubstrateTarget createTarget() {
        return createTarget(loader.platform);
    }

    public static SubstrateTarget createTarget(Platform platform) {
        if (includedIn(platform, Platform.AMD64.class)) {
            EnumSet<AMD64.CPUFeature> features = CPUTypeAMD64.getSelectedFeatures();
            features.addAll(parseCSVtoEnum(AMD64.CPUFeature.class, NativeImageOptions.CPUFeatures.getValue().values(), AMD64.CPUFeature.values()));
            // GR-33542 RTM is only intermittently detected and is not used by Graal
            features.remove(AMD64.CPUFeature.RTM);
            // set up the runtime checked cpu features
            EnumSet<AMD64.CPUFeature> runtimeCheckedFeatures = features.clone();
            if (NativeImageOptions.RuntimeCheckedCPUFeatures.hasBeenSet()) {
                runtimeCheckedFeatures.addAll(parseCSVtoEnum(AMD64.CPUFeature.class, NativeImageOptions.RuntimeCheckedCPUFeatures.getValue().values(), AMD64.CPUFeature.values()));
            } else {
                Architecture arch = GuestAccess.get().getTarget().arch;
                var disabledFeatures = RuntimeCPUFeatureCheck.getDefaultDisabledFeatures(arch);
                for (Enum<?> feature : RuntimeCPUFeatureCheck.getSupportedFeatures(arch)) {
                    if (!disabledFeatures.contains(feature)) {
                        runtimeCheckedFeatures.add((AMD64.CPUFeature) feature);
                    }
                }
            }
            AMD64 architecture = new AMD64(features);
            return new SubstrateTarget(architecture, true, 16, 0, runtimeCheckedFeatures);
        } else if (includedIn(platform, Platform.AARCH64.class)) {
            EnumSet<AArch64.CPUFeature> features = CPUTypeAArch64.getSelectedFeatures();
            features.addAll(parseCSVtoEnum(AArch64.CPUFeature.class, NativeImageOptions.CPUFeatures.getValue().values(), AArch64.CPUFeature.values()));
            AArch64 architecture = new AArch64(features);
            // runtime checked features are the same as static features on AArch64 for now
            EnumSet<AArch64.CPUFeature> runtimeCheckedFeatures = architecture.getFeatures().clone();
            return new SubstrateTarget(architecture, true, 16, 0, runtimeCheckedFeatures);
        } else if (includedIn(platform, Platform.RISCV64.class)) {
            EnumSet<RISCV64.CPUFeature> features = CPUTypeRISCV64.getSelectedFeatures();
            features.addAll(parseCSVtoEnum(RISCV64.CPUFeature.class, NativeImageOptions.CPUFeatures.getValue().values(), RISCV64.CPUFeature.values()));
            RISCV64 architecture = new RISCV64(features);
            // runtime checked features are the same as static features on RISCV64 for now
            EnumSet<RISCV64.CPUFeature> runtimeCheckedFeatures = architecture.getFeatures().clone();
            return new SubstrateTarget(architecture, true, 16, 0, runtimeCheckedFeatures);
        } else {
            throw UserError.abort("Architecture specified by platform is not supported: %s", platform.getClass().getTypeName());
        }
    }

    /**
     * Executes the image build. Only one image can be built with this generator.
     */
    public void run(Map<ResolvedJavaMethod, CEntryPointData> entryPoints,
                    ResolvedJavaType javaMainClass, ResolvedJavaMethod javaMainMethod, String imageName,
                    NativeImageKind k,
                    SubstitutionProcessor harnessSubstitutions,
                    EconomicSet<String> allOptionNames, TimerCollection timerCollection) {
        if (!buildStarted.compareAndSet(false, true)) {
            throw UserError.abort("An image build has already been performed with this generator.");
        }

        try {
            /*
             * JVMCI 20.2-b01 introduced new methods for linking and querying whether an interface
             * has default methods. Fail early if these methods are missing.
             */
            ResolvedJavaType.class.getDeclaredMethod("link");
        } catch (ReflectiveOperationException ex) {
            throw UserError.abort("JVMCI version provided %s is missing the 'ResolvedJavaType.link()' method added in jvmci-20.2-b01. " +
                            "Please use the latest JVMCI JDK from %s.", System.getProperty("java.home"), OPEN_LABSJDK_RELEASE_URL_PATTERN);
        }

        var hostedOptionValues = new HostedOptionValues(optionProvider.getHostedValues());
        var tempDirectoryOptionValue = NativeImageOptions.TempDirectory.getValue(hostedOptionValues.get()).lastValue().orElse(null);
        try (TemporaryBuildDirectoryProviderImpl tempDirectoryProvider = new TemporaryBuildDirectoryProviderImpl(tempDirectoryOptionValue);
                        HostedImageLayerBuildingSupport imageLayerSupport = HostedImageLayerBuildingSupport.initialize(hostedOptionValues, loader,
                                        tempDirectoryProvider.getTemporaryBuildDirectory())) {
            loader.initBuilderModules();

            installSingletonRegistries(imageLayerSupport);

            setSystemPropertiesForImageLate(k);

            ImageSingletons.add(LayeredImageSingletonSupport.class, (LayeredImageSingletonSupport) ImageSingletonsSupportImpl.get());
            ImageSingletons.add(ProgressReporter.class, reporter);
            ImageSingletons.add(DeadlockWatchdog.class, loader.watchdog);
            ImageSingletons.add(TimerCollection.class, timerCollection);
            ImageSingletons.add(ImageBuildStatistics.TimerCollectionPrinter.class, timerCollection);
            ImageSingletons.add(AnnotationExtractor.class, loader.classLoaderSupport.getAnnotationExtractor());
            if (GuestAccess.get().isFullyIsolated()) {
                GuestImageGeneratorSupport.registerAnnotationExtractor();
            }
            ImageSingletons.add(BuildArtifacts.class, new BuildArtifactsImpl());
            ImageSingletons.add(HostedOptionValues.class, hostedOptionValues);
            if (ImageLayerBuildingSupport.firstImageBuild()) {
                RuntimeSupport runtimeSupport = new RuntimeSupport();
                /*
                 * GR-76880 tracks whether guest/staging should support automatic singleton registration.
                 * Use @AutomaticallyRegisteredImageSingleton here if that support becomes available.
                 */
                ImageSingletons.add(VMRuntimeSupport.class, runtimeSupport);
                ImageSingletons.add(RuntimeStateSupport.class, runtimeSupport);
                ImageSingletons.add(RuntimeSupport.class, runtimeSupport);
            }
            if (ImageLayerBuildingSupport.lastImageBuild()) {
                ImageSingletons.add(RuntimeOptionValues.class, new RuntimeOptionValues(optionProvider.getRuntimeValues(), allOptionNames));
            } else {
                ImageSingletons.add(SharedLayerRuntimeOptionsValues.class, new SharedLayerRuntimeOptionsValues(optionProvider.getRuntimeValues(), allOptionNames));
            }
            ImageSingletons.add(TemporaryBuildDirectoryProvider.class, tempDirectoryProvider);

            doRun(entryPoints, javaMainClass, javaMainMethod, imageName, k, harnessSubstitutions);
        } finally {
            reporter.ensureCreationStageEndCompleted();
        }
    }

    protected static void setSystemPropertiesForImageEarly() {
        VMError.guarantee(ImageInfo.inImageBuildtimeCode(), "Expected ImageInfo.inImageBuildtimeCode() to return true");
        VMError.guarantee(NativeImageSupport.inBuildtimeCode(),
                        "ImageInfo.inImageBuildtimeCode() and NativeImageSupport.inBuildtimeCode() are not in sync");
    }

    private static void setSystemPropertiesForImageLate(NativeImageKind imageKind) {
        VMError.guarantee(ImageInfo.inImageBuildtimeCode(), "System property to indicate image build time is set earlier, before listing classes");
        if (imageKind.isExecutable) {
            setSystemPropertiesForImageLate(ImageInfo.PROPERTY_IMAGE_KIND_VALUE_EXECUTABLE);
        } else {
            setSystemPropertiesForImageLate(ImageInfo.PROPERTY_IMAGE_KIND_VALUE_SHARED_LIBRARY);
        }
    }

    private static void setSystemPropertiesForImageLate(String propertyValue) {
        if (ImageLayerBuildingSupport.lastImageBuild()) {
            ImageKindInfoSingleton singleton = new ImageKindInfoSingleton();
            singleton.setImageKindInfoProperty(propertyValue);
            ImageSingletons.add(ImageKindInfoSingleton.class, singleton);
        }
    }

    public static void clearSystemPropertiesForImage() {
        System.clearProperty(ImageInfo.PROPERTY_IMAGE_KIND_KEY);
    }

    /**
     * Executes the image build after top-level image builder setup has completed.
     *
     * @param javaMainMethod application Java main method to install before analysis, or {@code null}
     *            when the selected entry point already is a C entry point
     */
    protected void doRun(Map<ResolvedJavaMethod, CEntryPointData> entryPoints, ResolvedJavaType javaMainClass, ResolvedJavaMethod javaMainMethod, String imageName, NativeImageKind k,
                    SubstitutionProcessor harnessSubstitutions) {
        List<HostedMethod> hostedEntryPoints = new ArrayList<>();

        OptionValues options = HostedOptionValues.singleton().get();

        try (DebugContext debug = new Builder(options, new GraalDebugHandlersFactory(GuestAccess.get().getSnippetReflection())).build();
                        DebugCloseable _ = () -> featureHandler.forEachFeature(Feature::cleanup)) {
            setupNativeImage(options, entryPoints, javaMainClass, javaMainMethod, imageName, harnessSubstitutions, debug);

            boolean returnAfterAnalysis = runPointsToAnalysis(imageName, options, debug);
            if (returnAfterAnalysis) {
                return;
            }

            NativeImageHeap heap;
            HostedMetaAccess hMetaAccess;
            RuntimeConfiguration runtimeConfiguration;
            try (ReporterClosable _ = reporter.printUniverse()) {
                loader.watchdog.recordActivity();

                hUniverse = new HostedUniverse(bb);
                if (ImageLayerBuildingSupport.buildingSharedLayer()) {
                    HostedImageLayerBuildingSupport.singleton().getWriter().setHostedUniverse(hUniverse);
                }
                if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
                    HostedImageLayerBuildingSupport.singleton().getLoader().setHostedUniverse(hUniverse);
                }
                hMetaAccess = new HostedMetaAccess(hUniverse, bb.getMetaAccess());

                BeforeUniverseBuildingAccessImpl beforeUniverseBuildingConfig = new BeforeUniverseBuildingAccessImpl(featureHandler, loader, debug, hMetaAccess);
                featureHandler.forEachFeature(feature -> feature.beforeUniverseBuilding(beforeUniverseBuildingConfig));

                new UniverseBuilder(aUniverse, bb.getMetaAccess(), hUniverse, hMetaAccess, HostedConfiguration.instance().createStrengthenGraphs(bb, hUniverse),
                                bb.getUnsupportedFeatures()).build(debug);

                if (TesaEngine.enabled()) {
                    /*
                     * Fixed-point loops are started after universe building, because the initial
                     * state for each method is computed after strengthen graphs, which is executed
                     * in UniverseBuilder.
                     */
                    TesaEngine.get().runFixedPointLoops(bb);
                }

                BuildPhaseProviderImpl.markHostedUniverseBuilt();
                ClassInitializationSupport classInitializationSupport = bb.getHostVM().getClassInitializationSupport();
                SubstratePlatformConfigurationProvider platformConfig = getPlatformConfig(hMetaAccess);
                runtimeConfiguration = new HostedRuntimeConfigurationBuilder(options, bb.getHostVM(), hUniverse, hMetaAccess,
                                classInitializationSupport, platformConfig, bb.getSnippetReflectionProvider()).build();
                if (GraalConfiguration.hostedInstance() instanceof HostedGraalConfiguration hostedGraalConfiguration) {
                    hostedGraalConfiguration.setRuntimeConfiguration(runtimeConfiguration);
                    hostedGraalConfiguration.setHostedUniverse(hUniverse);
                }

                // HostedRuntimeConfigurationBuilder already created the default policy's providers.
                for (SnippetCompilationPolicy policy : HostedConfiguration.instance().getSnippetCompilationPolicies()) {
                    HostedProviders providers = (HostedProviders) runtimeConfiguration.getProviders();
                    if (policy != HostedConfiguration.instance().getDefaultSnippetCompilationPolicy()) {
                        providers = policy.createHostedProviders(providers, hUniverse);
                    }
                    ClassInitializationPlugin classInitializationPlugin = policy.getAnalysisProviders().getGraphBuilderPlugins().getClassInitializationPlugin();
                    registerGraphBuilderPlugins(featureHandler, providers, bb.getMetaAccess(), nativeLibraries, loader, ParsingReason.AOTCompilation,
                                    bb.getAnnotationSubstitutionProcessor(), classInitializationPlugin, SubstrateTarget.singleton(), this.isStubBasedPluginsSupported());
                    policy.prepareBackendProviders(runtimeConfiguration);
                }

                if (NativeImageOptions.PrintUniverse.getValue()) {
                    hUniverse.printTypes();
                }

                /* Find the entry point methods in the hosted world. */
                for (AnalysisMethod m : aUniverse.getMethods()) {
                    if (m.isNativeEntryPoint()) {
                        HostedMethod found = hUniverse.lookup(m);
                        assert found != null;
                        hostedEntryPoints.add(found);
                    }
                }
                if (hostedEntryPoints.isEmpty()) {
                    throw UserError.abort("No entry points found, i.e., no method annotated with @%s", CEntryPoint.class.getSimpleName());
                }

                bb.getUnsupportedFeatures().report(bb);

                recordRestrictHeapAccessCallees(aUniverse.getMethods());

                /*
                 * After this point, all TypeFlow (and therefore also TypeState) objects are
                 * unreachable and can be garbage collected. This is important to keep the overall
                 * memory footprint low. However, this also means we no longer have complete call
                 * chain information. Only the summarized information stored in the
                 * StaticAnalysisResult objects is available after this point.
                 */
                bb.cleanupAfterAnalysis();
            } catch (UnsupportedFeatureException ufe) {
                throw UserError.abort(ufe, "%s", ufe.getMessage());
            }

            var hConstantReflection = (HostedConstantReflectionProvider) runtimeConfiguration.getProviders().getConstantReflection();
            ImageHeapLayouter imageHeapLayouter = ImageSingletons.lookup(ImageHeapLayouter.class);
            heap = new NativeImageHeap(aUniverse, hUniverse, hMetaAccess, hConstantReflection, imageHeapLayouter);

            if (ImageLayerBuildingSupport.buildingSharedLayer()) {
                HostedImageLayerBuildingSupport.singleton().getWriter().setNativeImageHeap(heap);
            }

            BeforeCompilationAccessImpl beforeCompilationConfig = new BeforeCompilationAccessImpl(featureHandler, loader, aUniverse, hUniverse, heap, debug, runtimeConfiguration, nativeLibraries);
            featureHandler.forEachFeature(feature -> feature.beforeCompilation(beforeCompilationConfig));

            BuildPhaseProviderImpl.markReadyForCompilation();

            NativeImageCodeCache codeCache;
            try (StopTimer _ = TimerCollection.createTimerAndStart(TimerCollection.Registry.COMPILE_TOTAL)) {
                CompileQueue compileQueue = HostedConfiguration.instance().createCompileQueue(debug, featureHandler, hUniverse, runtimeConfiguration, DeoptTester.enabled());
                if (ImageSingletons.contains(RuntimeCompilationCallbacks.class)) {
                    ImageSingletons.lookup(RuntimeCompilationCallbacks.class).onCompileQueueCreation(bb, hUniverse, compileQueue);
                }
                compileQueue.finish(debug);
                try {
                    compileQueue.runOnExecutor(() -> HostedConfiguration.instance().afterCompileQueue(debug, compileQueue));
                } catch (InterruptedException e) {
                    throw new InterruptImageBuilding();
                }
                BuildPhaseProviderImpl.markCompileQueueFinished();

                /* release memory taken by graphs for the image writing */
                hUniverse.getMethods().forEach(HostedMethod::clear);

                try (ProgressReporter.ReporterClosable _ = reporter.printLayouting()) {
                    codeCache = NativeImageCodeCacheFactory.get().newCodeCache(compileQueue, heap, loader.platform,
                                    ImageSingletons.lookup(TemporaryBuildDirectoryProvider.class).getTemporaryBuildDirectory());
                    codeCache.layoutConstants();
                    codeCache.layoutMethods(debug, bb);
                    codeCache.buildRuntimeMetadata(debug, bb.getSnippetReflectionProvider());
                }

                AfterCompilationAccessImpl config = new AfterCompilationAccessImpl(featureHandler, loader, aUniverse, hUniverse, compileQueue.getCompilations(), codeCache, heap, debug,
                                runtimeConfiguration, nativeLibraries);
                featureHandler.forEachFeature(feature -> feature.afterCompilation(config));
                /* Release compilation debug payload when no later consumer needs it. */
                codeCache.clearCompilationDebugInfo();
                BuildPhaseProviderImpl.markCompilationFinished();
                /* Runtime metadata and feature callbacks no longer need the compile queue maps. */
                compileQueue.purge();
            }

            /* Re-run shadow heap verification after compilation. */
            aUniverse.getHeapVerifier().checkHeapSnapshot(debug, hMetaAccess, "after compilation", bb.getUniverse().getEmbeddedRoots());
            bb.getUnsupportedFeatures().report(bb);

            CodeCacheProvider codeCacheProvider = runtimeConfiguration.getBackendForNormalMethod().getProviders().getCodeCache();
            reporter.printCreationStart();
            try (Indent _ = debug.logAndIndent("create native image")) {
                try (DebugContext.Scope _ = debug.scope("CreateImage", codeCacheProvider)) {
                    try (StopTimer _ = TimerCollection.createTimerAndStart(TimerCollection.Registry.IMAGE)) {
                        loader.watchdog.recordActivity();

                        BeforeHeapLayoutAccessImpl beforeLayoutConfig = new BeforeHeapLayoutAccessImpl(featureHandler, loader, aUniverse, hUniverse, heap, debug, runtimeConfiguration,
                                        nativeLibraries);
                        featureHandler.forEachFeature(feature -> feature.beforeHeapLayout(beforeLayoutConfig));

                        verifyAndSealShadowHeap(codeCache, debug, heap);

                        ImageHeapLayoutInfo heapLayout = buildNativeImageHeap(heap, codeCache);
                        BuildPhaseProviderImpl.markHeapLayoutFinished();

                        AfterHeapLayoutAccessImpl config = new AfterHeapLayoutAccessImpl(featureHandler, loader, heap, heapLayout, hMetaAccess, debug);
                        featureHandler.forEachFeature(feature -> feature.afterHeapLayout(config));

                        createAbstractImage(k, hostedEntryPoints, heap, heapLayout, hMetaAccess, codeCache);

                        FeatureImpl.AfterAbstractImageCreationAccessImpl access = new FeatureImpl.AfterAbstractImageCreationAccessImpl(featureHandler, loader, hMetaAccess, debug, image,
                                        heapLayout, runtimeConfiguration);
                        featureHandler.forEachGraalFeature(feature -> feature.afterAbstractImageCreation(access));

                        image.build(imageName, debug);

                        if (ImageLayerBuildingSupport.buildingSharedLayer()) {
                            HostedImageLayerBuildingSupport.singleton().getWriter().persistAnalysisInfo();
                        }

                        if (NativeImageOptions.PrintUniverse.getValue()) {
                            /*
                             * This debug output must be printed _after_ and not _during_ image
                             * building, because it adds some PrintStream objects to static fields,
                             * which disrupts the heap.
                             */
                            codeCache.printCompilationResults();
                        }

                    }
                } catch (Throwable e) {
                    throw debug.handle(e);
                }
            }

            int numCompilations = codeCache.getCodeAreaCompilationCount();
            int imageDiskFileSize;

            try (StopTimer _ = TimerCollection.createTimerAndStart(TimerCollection.Registry.WRITE)) {
                loader.watchdog.recordActivity();
                BeforeImageWriteAccessImpl beforeConfig = new BeforeImageWriteAccessImpl(featureHandler, loader, imageName, image,
                                runtimeConfiguration, aUniverse, hUniverse, optionProvider, hMetaAccess, debug);
                featureHandler.forEachFeature(feature -> feature.beforeImageWrite(beforeConfig));

                /*
                 * This will write the debug info too -- i.e. we may be writing more than one file,
                 * if the debug info is in a separate file. We need to push writing the file to the
                 * image implementation, because whether the debug info and image share a file or
                 * not is an implementation detail of the image.
                 */
                Path tmpDir = ImageSingletons.lookup(TemporaryBuildDirectoryProvider.class).getTemporaryBuildDirectory();
                LinkerInvocation inv = image.write(debug, generatedFiles(HostedOptionValues.singleton().get()), tmpDir, imageName, beforeConfig);
                if (NativeImageOptions.ExitAfterRelocatableImageWrite.getValue()) {
                    if (ImageSingletons.contains(HostedHeapDumpHandler.class)) {
                        HostedHeapDumpHandler.singleton().dumpAfterImageWrite();
                    }
                    return;
                }

                AfterImageWriteAccessImpl afterConfig = new AfterImageWriteAccessImpl(featureHandler, loader, hUniverse, inv, tmpDir, image.getImageKind(), hMetaAccess, debug);
                featureHandler.forEachFeature(feature -> feature.afterImageWrite(afterConfig));
                try {
                    // size changes during linking and afterConfig phase
                    imageDiskFileSize = (int) inv.getOutputFile().toFile().length();
                } catch (Exception e) {
                    imageDiskFileSize = -1; // we can't read a disk file size
                }
                if (ImageSingletons.contains(HostedHeapDumpHandler.class)) {
                    HostedHeapDumpHandler.singleton().dumpAfterImageWrite();
                }
            }
            try (StopTimer _ = TimerCollection.createTimerAndStart(TimerCollection.Registry.ARCHIVE_LAYER)) {
                if (ImageLayerBuildingSupport.buildingSharedLayer()) {
                    HostedImageLayerBuildingSupport.singleton().persistSingletons();
                    HostedImageLayerBuildingSupport.singleton().archiveLayer();
                }
            }
            reporter.printCreationEnd(image.getImageFileSize(), heap.getCurrentLayerObjectCount(), image.getImageHeapSize(), image.getCodeSize(), numCompilations, image.getDebugInfoSize(),
                            imageDiskFileSize);
            if (ImageSingletons.contains(HostedHeapDumpHandler.class)) {
                HostedHeapDumpHandler.singleton().dumpBuildEnd();
            }
        }
    }

    /*
     * Re-run shadow heap verification before heap layout. This time the verification uses the
     * embedded roots discovered after compilation.
     */
    private void verifyAndSealShadowHeap(NativeImageCodeCache codeCache, DebugContext debug, NativeImageHeap heap) {
        /*
         * Get the embedded constants after compilation to include everything, e.g., interned string
         * from snippet lowering that would otherwise be missed.
         */
        Map<Constant, Object> embeddedConstants = codeCache.initAndGetEmbeddedConstants();
        bb.getUniverse().getHeapVerifier().checkHeapSnapshot(debug, heap.hMetaAccess, "before heap layout", embeddedConstants);
        bb.getUnsupportedFeatures().report(bb);
        /*
         * Seal shadow heap after final verification. Any modification to the shadow heap after this
         * point, i.e., registering a new ImageHeapConstant or materializing the hosted values
         * reader of an existing ImageHeapConstant, will result in an error.
         */
        bb.getUniverse().getHeapScanner().seal();
    }

    protected ImageHeapLayoutInfo buildNativeImageHeap(NativeImageHeap heap, NativeImageCodeCache codeCache) {
        ImageSingletons.lookup(ImageHeapObjectSorter.class).beforeImageHeapTraversal();
        // Start building the model of the native image heap.
        heap.addInitialObjects();
        // Then build the model of the code cache, which can
        // add objects to the native image heap.
        codeCache.addConstantsToHeap();
        // Finish building the model of the native image heap.
        heap.addTrailingObjects();

        ImageHeapLayoutInfo layoutInfo = layoutNativeImageHeap(heap);
        assert !heap.hasDuplicateObjects() : "heap.getObjects() must not contain any duplicates";
        return layoutInfo;
    }

    protected ImageHeapLayoutInfo layoutNativeImageHeap(NativeImageHeap heap) {
        ImageHeapObjectSorter objectSorter = ImageSingletons.lookup(ImageHeapObjectSorter.class);
        ImageHeapLayoutInfo heapLayout = heap.getLayouter().layout(heap, SubstrateOptions.getPageSize(), objectSorter, ImageHeapLayouter.ImageHeapLayouterCallback.NONE);
        objectSorter.afterHeapLayout();
        return heapLayout;
    }

    protected void createAbstractImage(NativeImageKind k, List<HostedMethod> hostedEntryPoints, NativeImageHeap heap, ImageHeapLayoutInfo heapLayout,
                    HostedMetaAccess hMetaAccess, NativeImageCodeCache codeCache) {
        this.image = AbstractImage.create(k, hUniverse, hMetaAccess, nativeLibraries, heap, heapLayout, codeCache, hostedEntryPoints, loader.getClassLoader());
    }

    protected boolean runPointsToAnalysis(String imageName, OptionValues options, DebugContext debug) {
        try (Indent _ = debug.logAndIndent("run analysis")) {
            /*
             * Set the ConcurrentAnalysisAccessImpl before Feature.beforeAnalysis is executed. Some
             * features may already execute some pre-analysis tasks, e.g., reading a hosted field
             * value, that can trigger reachability callbacks.
             */
            ConcurrentAnalysisAccessImpl concurrentConfig = new ConcurrentAnalysisAccessImpl(featureHandler, loader, bb, nativeLibraries, debug);
            aUniverse.setConcurrentAnalysisAccess(concurrentConfig);
            try (Indent _ = debug.logAndIndent("process analysis initializers")) {
                BeforeAnalysisAccessImpl config = new BeforeAnalysisAccessImpl(featureHandler, loader, bb, nativeLibraries, debug);
                ServiceCatalogSupport.singleton().enableServiceCatalogMapTransformer(config);
                featureHandler.forEachFeature(feature -> feature.beforeAnalysis(config));
                if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
                    /* Fold resolution can observe state initialized by any beforeAnalysis callback. */
                    LayeredFoldFeature.singleton().preparePendingApplicationFolds();
                }
                bb.getHostVM().checkWellKnownStableFieldsBeforeAnalysis(bb);
                ServiceCatalogSupport.singleton().seal();
                bb.getHostVM().getClassInitializationSupport().sealConfiguration();
                if (ImageLayerBuildingSupport.buildingImageLayer()) {
                    ImageSingletons.lookup(AccessImageSingletonFeature.class).processRegisteredSingletons(aUniverse);
                    if (ImageLayerBuildingSupport.buildingSharedLayer()) {
                        HostedImageLayerBuildingSupport.singleton().getWriter().initializeExternalValues();
                    }
                }
                if (TesaEngine.enabled()) {
                    /*
                     * Seal the TESA engine, prevent more analyses from being registered.
                     * Technically, we could currently allow registrations even during the
                     * Feature#beforeUniverseBuilding callbacks. But we are intentionally being
                     * stricter about registrations in case we would like to perform some TESA steps
                     * already during or immediately after PTA in the future.
                     */
                    TesaEngine.get().seal();
                }
            }

            try (ReporterClosable _ = ProgressReporter.singleton().printAnalysis(bb.getUniverse(), nativeLibraries.getLibraries())) {
                DuringAnalysisAccessImpl config = new DuringAnalysisAccessImpl(featureHandler, loader, bb, nativeLibraries, debug);
                try {
                    if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
                        /*
                         * All the field value transformers should be installed by this point.
                         * Accessing some fields can trigger reachability callbacks, meaning the
                         * concurrent analysis access needs to be set.
                         */
                        HostedImageLayerBuildingSupport.singleton().getLoader().relinkTransformedStaticFinalFieldValues();
                    }
                    /* All pre-analysis set-up is done and the fixed-point analysis can start. */
                    BuildPhaseProviderImpl.markAnalysisStarted();
                    bb.runAnalysis(debug, (universe) -> {
                        try (StopTimer _ = TimerCollection.createTimerAndStart(TimerCollection.Registry.FEATURES)) {
                            bb.getHostVM().notifyClassReachabilityListener(universe, config);
                            featureHandler.forEachFeature(feature -> {
                                feature.duringAnalysis(config);
                                loader.watchdog.recordActivity();
                            });
                        }
                        /* Analysis is finished if no additional iteration was requested. */
                        return !config.getAndResetRequireAnalysisIteration() && !concurrentConfig.getAndResetRequireAnalysisIteration();
                    });
                } catch (Throwable t) {
                    if (ImageSingletons.contains(RuntimeCompilationCallbacks.class)) {
                        ImageSingletons.lookup(RuntimeCompilationCallbacks.class).reportAnalysisError(aUniverse, t);
                    }

                    if (t instanceof AnalysisError e) {
                        throw UserError.abort(e, "Analysis step failed. Reason: %s.", e.getMessage());
                    } else {
                        throw t;
                    }
                }
                assert verifyAssignableTypes();

                /*
                 * Libraries defined via @CLibrary annotations are added at the end of the list of
                 * libraries so that the written object file AND the static JDK libraries can depend
                 * on them.
                 */
                nativeLibraries.processAnnotated();

                BuildPhaseProviderImpl.markAnalysisFinished();
                AfterAnalysisAccessImpl postConfig = new AfterAnalysisAccessImpl(featureHandler, loader, bb, debug);
                featureHandler.forEachFeature(feature -> feature.afterAnalysis(postConfig));

                checkUniverse();

                /* report the unsupported features by throwing UnsupportedFeatureException */
                bb.getUnsupportedFeatures().report(bb);
                bb.checkUserLimitations();

                if (TesaEngine.enabled()) {
                    TesaEngine.get().saveCallGraph(bb);
                }

                bb.afterAnalysis();
            } catch (UnsupportedFeatureException ufe) {
                throw UserError.abort(ufe, "%s", ufe.getMessage());
            }
        } catch (InterruptedException ie) {
            throw new InterruptImageBuilding();
        } finally {
            OnAnalysisExitAccess onExitConfig = new OnAnalysisExitAccessImpl(featureHandler, loader, bb, debug);
            featureHandler.forEachFeature(feature -> feature.onAnalysisExit(onExitConfig));

            String reportsPath = SubstrateOptions.reportsPath();
            /*
             * Execute analysis reporting here. This code is executed even if unsupported features
             * are reported or the analysis fails due to any other reasons.
             */
            AnalysisReporter.printAnalysisReports(imageName, options, reportsPath, bb);
            ReachabilityTracePrinter.report(imageName, options, reportsPath, bb);
        }
        if (NativeImageOptions.ReturnAfterAnalysis.getValue()) {
            return true;
        }
        if (NativeImageOptions.ExitAfterAnalysis.getValue()) {
            throw new InterruptImageBuilding("Exiting image generation because of " + SubstrateOptionsParser.commandArgument(NativeImageOptions.ExitAfterAnalysis, "+"));
        }
        return false;
    }

    protected boolean verifyAssignableTypes() {
        /*
         * This verification has quadratic complexity, so do it only once after the static analysis
         * has finished, and can be disabled with an option.
         */
        if (SubstrateOptions.DisableTypeIdResultVerification.getValue()) {
            return true;
        }
        try (StopTimer _ = TimerCollection.createTimerAndStart("(verifyAssignableTypes)")) {
            return AnalysisType.verifyAssignableTypes(bb);
        }
    }

    /**
     * Installs image-builder state, including Java-main support when {@code javaMainMethod} is not
     * {@code null}, before analysis starts.
     */
    protected void setupNativeImage(OptionValues options, Map<ResolvedJavaMethod, CEntryPointData> entryPoints, ResolvedJavaType javaMainClass, ResolvedJavaMethod javaMainMethod,
                    String imageName, SubstitutionProcessor harnessSubstitutions, DebugContext debug) {
        try (Indent _ = debug.logAndIndent("setup native-image builder")) {
            try (StopTimer _ = TimerCollection.createTimerAndStart(TimerCollection.Registry.SETUP)) {
                installDefaultExceptionHandler(options, imageName);
                SubstrateTarget target = createTarget();
                ImageSingletons.add(Platform.class, loader.platform);
                ImageSingletons.add(SubstrateTarget.class, target);
                GuestImageGeneratorSupport.setupTargetDescription(target);

                ImageSingletons.add(SubstrateOptions.ReportingSupport.class, new SubstrateOptions.ReportingSupport(
                                DiagnosticsMode.getValue() ? DiagnosticsDir.getValue().lastValue().get() : Path.of("reports")));
                FutureDefaultsOptions.parseAndVerifyOptions();
                if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
                    HostedImageLayerBuildingSupport.singleton().getLoadLayerArchiveSupport().verifyXmlInitialization(FutureDefaultsOptions.xmlInitializedAtRunTime());
                }
                GuestImageGeneratorSupport.installArgsSupport();
                if (javaMainMethod != null) {
                    installJavaMainSupport(javaMainClass, javaMainMethod);
                }

                Providers guestProviders = GuestAccess.get().getProviders();
                MetaAccessProvider originalMetaAccess = guestProviders.getMetaAccess();

                ClassLoaderSupportImpl classLoaderSupport = new ClassLoaderSupportImpl(loader.classLoaderSupport);
                ImageSingletons.add(ClassLoaderSupport.class, classLoaderSupport);
                ImageSingletons.add(LinkAtBuildTimeSupport.class, new LinkAtBuildTimeSupport(loader, classLoaderSupport));
                ImageSingletons.add(ObservableImageHeapMapProvider.class, new ObservableImageHeapMapProviderImpl());

                ClassInitializationSupport classInitializationSupport = new ClassInitializationSupport(loader);
                ImageSingletons.add(JVMCIRuntimeClassInitializationSupport.class, classInitializationSupport);
                GuestImageGeneratorSupport.installClassInitializationSupport(classInitializationSupport);
                ClassInitializationFeature.processClassInitializationOptions(classInitializationSupport);

                OptionClassFilter missingRegistrationClassFilter = OptionClassFilterBuilder.createFilter(loader, SubstrateOptions.ThrowMissingRegistrationErrors,
                                SubstrateOptions.ThrowMissingRegistrationErrorsPaths);
                MissingRegistrationSupport missingRegistrationSupport = new MissingRegistrationSupport(missingRegistrationClassFilter);
                ImageSingletons.add(MissingRegistrationSupport.class, missingRegistrationSupport);

                if (ImageBuildStatistics.Options.CollectImageBuildStatistics.getValue(options)) {
                    ImageSingletons.add(ImageBuildStatistics.class, new ImageBuildStatistics());
                }

                if (SubstrateOptions.useEconomyCompilerConfig()) {
                    GraalConfiguration.setHostedInstanceIfEmpty(new EconomyGraalConfiguration());
                }

                if (ImageLayerBuildingSupport.buildingImageLayer()) {
                    /*
                     * Register those singletons early as it needs to exist before any ImageHeapMap
                     * is created.
                     */
                    ImageSingletons.add(LayeredImageHeapMapStore.class, new LayeredImageHeapMapStore());
                    if (ImageLayerBuildingSupport.buildingInitialLayer()) {
                        ImageSingletons.add(LayeredHostedImageHeapMapCollector.class, new LayeredHostedImageHeapMapCollector());
                    }
                }

                /* Init the BuildPhaseProviderImpl before any features need it. */
                BuildPhaseProviderImpl.init();
                UserErrorSupportImpl.init();

                AutomaticallyRegisteredImageSingletonHandler.registerImageSingletons(loader);
                GuestImageGeneratorSupport.installIsolateArgumentParser();
                GuestImageGeneratorSupport.installGCCauseSupport();

                featureHandler.registerFeatures(loader, originalMetaAccess, debug);
                BuildPhaseProviderImpl.markFeatureRegistrationFinished();

                loader.initCoreModules();

                ImageSingletons.add(APIDeprecationSupport.class,
                                new APIDeprecationSupport(ReflectionFeature.Options.TrackDeprecatedRegistrationUsage.getValue()));

                AfterRegistrationAccessImpl access = new AfterRegistrationAccessImpl(featureHandler, loader, originalMetaAccess, mainEntryPoint, debug);
                featureHandler.forEachFeature(feature -> feature.afterRegistration(access));
                DynamicAccessSupport.setRegistrationSealed();
                setDefaultLibCIfMissing();
                if (Platform.includedIn(Platform.LINUX.class)) {
                    setupGuestLibC();
                }
                MainEntryPoint accessMainEntryPoint = access.getMainEntryPoint();
                if (accessMainEntryPoint != null) {
                    setAndVerifyMainEntryPoint(accessMainEntryPoint, entryPoints);
                }
                registerEntryPoints(entryPoints);

                setDefaultConfiguration();
                GuestImageGeneratorSupport.setupObjectLayout();

                SVMImageLayerSnapshotUtil imageLayerSnapshotUtil = null;
                if (ImageLayerBuildingSupport.buildingImageLayer()) {
                    imageLayerSnapshotUtil = HostedConfiguration.instance().createSVMImageLayerSnapshotUtil(loader);
                }

                Boolean useSharedLayerGraphs = LayeredImageOptions.UseSharedLayerGraphs.getValue();
                Boolean useSharedLayerStrengthenedGraphs = LayeredImageOptions.UseSharedLayerStrengthenedGraphs.getValue();
                if (ImageLayerBuildingSupport.buildingSharedLayer()) {
                    SVMImageLayerWriter imageLayerWriter = new SVMImageLayerWriter(imageLayerSnapshotUtil, useSharedLayerGraphs, useSharedLayerStrengthenedGraphs);
                    HostedImageLayerBuildingSupport.singleton().setWriter(imageLayerWriter);
                }

                if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
                    HostedImageLayerBuildingSupport imageLayerBuildingSupport = HostedImageLayerBuildingSupport.singleton();
                    SVMImageLayerLoader imageLayerLoader = new SVMImageLayerLoader(imageLayerSnapshotUtil, imageLayerBuildingSupport, imageLayerBuildingSupport.getSnapshot(),
                                    imageLayerBuildingSupport.getLoadLayerArchiveSupport().getSnapshotGraphsPath(), useSharedLayerGraphs, useSharedLayerStrengthenedGraphs);
                    imageLayerBuildingSupport.setLoader(imageLayerLoader);
                    CGlobalDataFeature.singleton().getAppLayerCGlobalTracking().initializePriorLayerCGlobals();
                }

                AnnotationSubstitutionProcessor annotationSubstitutions = createAnnotationSubstitutionProcessor(originalMetaAccess, loader, classInitializationSupport);
                CEnumCallWrapperSubstitutionProcessor cEnumProcessor = new CEnumCallWrapperSubstitutionProcessor();
                aUniverse = createAnalysisUniverse(options, target, loader, originalMetaAccess, annotationSubstitutions, cEnumProcessor,
                                classInitializationSupport, Collections.singletonList(harnessSubstitutions), missingRegistrationSupport);

                SVMImageLayerWriter imageLayerWriter = null;
                if (ImageLayerBuildingSupport.buildingSharedLayer()) {
                    imageLayerWriter = HostedImageLayerBuildingSupport.singleton().getWriter();
                    aUniverse.setImageLayerWriter(imageLayerWriter);
                    imageLayerWriter.setAnalysisUniverse(aUniverse);
                }

                SVMImageLayerLoader imageLayerLoader = null;
                if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
                    imageLayerLoader = HostedImageLayerBuildingSupport.singleton().getLoader();
                    imageLayerLoader.setUniverse(aUniverse);
                    aUniverse.setImageLayerLoader(imageLayerLoader);
                    imageLayerLoader.loadLayerAnalysis();
                }

                AnalysisMetaAccess aMetaAccess = new SVMAnalysisMetaAccess(aUniverse, originalMetaAccess);
                if (imageLayerLoader != null) {
                    imageLayerLoader.setMetaAccess(aMetaAccess);
                }
                HostedValuesProvider hostedValuesProvider = new SVMHostedValueProvider(aMetaAccess, aUniverse);
                if (imageLayerLoader != null) {
                    imageLayerLoader.setHostedValuesProvider(hostedValuesProvider);
                }
                SVMHost hostVM = (SVMHost) aUniverse.hostVM();
                ((ConditionalConfigurationRegistry) ImageSingletons.lookup(RuntimeSerializationSupport.class)).setHostVM(hostVM);
                SubstratePlatformConfigurationProvider platformConfig = getPlatformConfig(aMetaAccess);
                HostedProviders analysisProviders = createDefaultAnalysisProviders(aUniverse, guestProviders, platformConfig, aMetaAccess, classInitializationSupport);
                aUniverse.hostVM().initializeProviders(analysisProviders);

                SimulateClassInitializerSupport simulateClassInitializerSupport = hostVM.createSimulateClassInitializerSupport(aMetaAccess);
                ImageSingletons.add(SimulateClassInitializerSupport.class, simulateClassInitializerSupport);
                if (imageLayerWriter != null) {
                    imageLayerWriter.setSimulateClassInitializerSupport(simulateClassInitializerSupport);
                }

                bb = createBigBang(debug, options, aUniverse, aMetaAccess, analysisProviders, annotationSubstitutions);
                aUniverse.setBigBang(bb);
                if (TesaEngine.Options.TransitiveEffectSummaryAnalysis.getValue()) {
                    /*
                     * Tesa only works in ClosedTypeWorld and does not support runtime compilation.
                     * GR-72057 Investigate the usage of TESA with PLT-GOT.
                     */
                    if (SubstrateOptions.useClosedTypeWorld() && !RuntimeCompilation.isEnabled() && !PLTGOTOptions.EnablePLTGOT.getValue()) {
                        TesaEngine engine = new TesaEngine();
                        ImageSingletons.add(TesaEngine.class, engine);
                        /* Register the engine in ImageBuildStatistics for reporting. */
                        ImageSingletons.add(ImageBuildStatistics.TesaPrinter.class, engine);
                    }
                }
                if (imageLayerLoader != null) {
                    imageLayerLoader.initNodeClassMap();
                }

                /* Create the HeapScanner and install it into the universe. */
                ImageHeap imageHeap = new ImageHeap();
                ObjectScanningObserver aScanningObserver;
                if (!UseExperimentalReachabilityAnalysis.getValue(options)) {
                    aScanningObserver = new AnalysisObjectScanningObserver(bb);
                } else {
                    aScanningObserver = new ReachabilityObjectScanner(aMetaAccess);
                }
                ImageHeapScanner heapScanner = new SVMImageHeapScanner(bb, imageHeap, aMetaAccess, analysisProviders.getSnippetReflection(),
                                analysisProviders.getConstantReflection(), aScanningObserver, hostedValuesProvider);
                aUniverse.setHeapScanner(heapScanner);
                if (imageLayerWriter != null) {
                    imageLayerWriter.setImageHeap(imageHeap);
                }
                ((HostedSnippetReflectionProvider) analysisProviders.getSnippetReflection()).setHeapScanner(heapScanner);
                if (imageLayerLoader != null) {
                    imageLayerLoader.postFutureBigbangTasks();
                }
                HeapSnapshotVerifier heapVerifier = new SVMImageHeapVerifier(bb, imageHeap, heapScanner);
                aUniverse.setHeapVerifier(heapVerifier);

                /* Register already created types as assignable. */
                aUniverse.getTypes().forEach(t -> {
                    t.registerAsAssignable(bb);
                    if (t.isReachable()) {
                        bb.onTypeReachable(t);
                    }
                });

                boolean withoutCompilerInvoker = CAnnotationProcessorCache.Options.ExitAfterQueryCodeGeneration.getValue() ||
                                (NativeImageOptions.ExitAfterRelocatableImageWrite.getValue() && CAnnotationProcessorCache.Options.UseCAPCache.getValue());

                if (!withoutCompilerInvoker) {
                    CCompilerInvoker compilerInvoker;
                    if (ImageSingletons.contains(CCompilerInvoker.class)) {
                        compilerInvoker = ImageSingletons.lookup(CCompilerInvoker.class);
                    } else {
                        compilerInvoker = CCompilerInvoker.create(ImageSingletons.lookup(TemporaryBuildDirectoryProvider.class).getTemporaryBuildDirectory());
                        ImageSingletons.add(CCompilerInvoker.class, compilerInvoker);
                    }
                    compilerInvoker.verifyCompiler();
                }

                nativeLibraries = setupNativeLibraries(analysisProviders, cEnumProcessor, classInitializationSupport, debug);
                ImageSingletons.add(NativeLibraries.class, nativeLibraries);

                try (Indent _ = debug.logAndIndent("process startup initializers")) {
                    FeatureImpl.DuringSetupAccessImpl config = new FeatureImpl.DuringSetupAccessImpl(featureHandler, loader, bb, debug);
                    featureHandler.forEachFeature(feature -> feature.duringSetup(config));
                }
                nativeLibraries.collectAllStaticLibs();
                BuildPhaseProviderImpl.markSetupFinished();

                initializeBigBang(bb, options, featureHandler, nativeLibraries, debug, aMetaAccess, aUniverse.getSubstitutions(), loader, true,
                                new SubstrateClassInitializationPlugin(hostVM), this.isStubBasedPluginsSupported(), analysisProviders);

                if (ImageLayerBuildingSupport.buildingSharedLayer()) {
                    HostedImageLayerBuildingSupport.registerBaseLayerTypes(bb, loader.guestTypes);
                    HostedImageLayerBuildingSupport.registerNativeMethodsForBaseImage(bb, loader.guestTypes);
                }

                if (loader.classLoaderSupport.isPreserveMode()) {
                    PreserveOptionsSupport.registerPreservedClasses(bb, loader.guestTypes);
                }

                registerEntryPointStubs(entryPoints);
            }

            ProgressReporter.singleton().printInitializeEnd(filterOutInternalUserFeatures(featureHandler.getUserSpecificFeatures()), loader);
        }
    }

    /**
     * Installs the Java-main support selected by this image generator.
     */
    protected void installJavaMainSupport(ResolvedJavaType javaMainClass, ResolvedJavaMethod javaMainMethod) {
        GuestImageGeneratorSupport.installJavaMainSupport(javaMainClass, javaMainMethod);
    }

    /**
     * Installs the image singleton registries used during image generation.
     */
    private void installSingletonRegistries(HostedImageLayerBuildingSupport imageLayerSupport) {
        /* The callbacks need be installed early, before any singleton is registered. */
        var registrationCallback = imageLayerSupport.createSingletonRegistrationCallback();
        var validationCallback = imageLayerSupport.createSingletonValidationCallback();
        var singletonTraitInjector = imageLayerSupport.getSingletonTraitInjector();
        HostedManagement hostedSingletonManagement = new HostedManagement(loader.classLoaderSupport.getAnnotationExtractor(),
                        registrationCallback, validationCallback, singletonTraitInjector, imageLayerSupport.buildingImageLayer);
        /* Install a singleton registry in the builder context. */
        HostedManagement.install(hostedSingletonManagement);
        NativeImageGenerator.loadAndInstallLayeredSingletons(imageLayerSupport, hostedSingletonManagement);
        if (GuestAccess.get().isFullyIsolated()) {
            /* Install a second singleton registry in the guest context. */
            GuestImageGeneratorSupport.installSingletonRegistry(imageLayerSupport);
        }
    }

    /**
     * Installs the guest-owned target Linux libc identity derived from the authoritative builder
     * selection. Only the enum name crosses the context boundary; the enum value and singleton are
     * created in the guest context. The singleton is used only while folding guest queries during
     * image building; the folded boolean constants are what remain in runtime code.
     */
    @Platforms(Platform.LINUX.class)
    private static void setupGuestLibC() {
        GuestAccess access = GuestAccess.get();
        LibCKind kind = switch (LibCBase.singleton()) {
            case GLibC _ -> LibCKind.GLIBC;
            case MuslLibC _ -> LibCKind.MUSL;
            case BionicLibC _ -> LibCKind.BIONIC;
            case NoLibC _ -> LibCKind.NONE;
            case LibCBase libC -> throw VMError.shouldNotReachHere("Unknown target libc implementation: " + libC.getClass().getName());
        };
        ResolvedJavaMethod ctor = JVMCIReflectionUtil.getDeclaredConstructor(access.getProviders().getMetaAccess(), SubstrateGuestLibC.class, String.class);
        JavaConstant guestLibC = access.invoke(ctor, null, access.asGuestString(kind.name()));
        GuestImageSingletonSupport.add(SubstrateGuestLibC.class, guestLibC);
    }

    /**
     * Filters out internal user features from the report.
     */
    private static List<Feature> filterOutInternalUserFeatures(List<Feature> userSpecificFeatures) {
        return userSpecificFeatures.stream().filter(feature -> {
            Module module = feature.getClass().getModule();
            return !module.isNamed() || !module.getName().startsWith("org.graalvm.nativeimage.");
        }).collect(Collectors.toList());
    }

    /**
     * We install a default uncaught exception handler to make sure that the image build terminates
     * if an uncaught exception is encountered on <b>any</b> thread. As an unexpectedly failing
     * thread could theoretically cause a deadlock if another thread was waiting for its result, we
     * preventively terminate the build via {@link System#exit}.
     */
    private void installDefaultExceptionHandler(OptionValues options, String imageName) {
        /*
         * A flag to make sure we run the reporting only once even if multiple uncaught exceptions
         * are encountered.
         */
        var reportStarted = new AtomicBoolean();
        Thread.setDefaultUncaughtExceptionHandler((_, throwable) -> {
            if (reportStarted.compareAndSet(false, true)) {
                /*
                 * Call into the ProgressReporter to provide error reporting as if the throwable was
                 * thrown on the main thread.
                 */
                reporter.printEpilog(Optional.of(imageName), Optional.of(NativeImageGenerator.this), loader, NativeImageGeneratorRunner.BuildOutcome.FAILED, Optional.of(throwable), options);
                exitBuilderWithError();
            }
        });
    }

    public static void exitBuilderWithError() {
        System.exit(ExitStatus.BUILDER_ERROR.getValue());
    }

    protected void registerEntryPointStubs(Map<ResolvedJavaMethod, CEntryPointData> entryPoints) {
        entryPoints.forEach((method, entryPointData) -> CEntryPointCallStubSupport.singleton().registerStubForMethod(method, () -> entryPointData));
    }

    protected void setDefaultConfiguration() {
        /*
         * Check if any configuration factory class was registered. If not, register the basic one.
         */
        HostedConfiguration.setDefaultIfEmpty();
        GraalConfiguration.setHostedInstanceIfEmpty(new HostedGraalConfiguration());
        GraalConfiguration.setDefaultIfEmpty();
    }

    protected SubstratePlatformConfigurationProvider getPlatformConfig(MetaAccessProvider aMetaAccess) {
        BarrierSet barrierSet = ImageSingletons.lookup(BarrierSetProvider.class).createBarrierSet(aMetaAccess);
        return new SubstratePlatformConfigurationProvider(barrierSet);
    }

    private static void setDefaultLibCIfMissing() {
        if (!ImageSingletons.contains(LibCBase.class)) {
            ImageSingletons.add(LibCBase.class, new NoLibC());
        }
    }

    private void setAndVerifyMainEntryPoint(MainEntryPoint accessMainEntryPoint, Map<ResolvedJavaMethod, CEntryPointData> entryPoints) {
        mainEntryPoint = Objects.requireNonNull(accessMainEntryPoint);
        entryPoints.put(mainEntryPoint.method(), mainEntryPoint.getCEntryPointData());
    }

    public static AnalysisUniverse createAnalysisUniverse(OptionValues options, TargetDescription target, ImageClassLoader loader, MetaAccessProvider originalMetaAccess,
                    AnnotationSubstitutionProcessor annotationSubstitutions, SubstitutionProcessor cEnumProcessor,
                    ClassInitializationSupport classInitializationSupport, List<SubstitutionProcessor> additionalSubstitutions, MissingRegistrationSupport missingRegistrationSupport) {
        SubstitutionProcessor aSubstitutions = createAnalysisSubstitutionProcessor(cEnumProcessor, annotationSubstitutions, additionalSubstitutions);

        SVMHost hostVM = HostedConfiguration.instance().createHostVM(options, loader, classInitializationSupport, annotationSubstitutions, missingRegistrationSupport);

        AnalysisPolicy analysisPolicy = PointstoOptions.AllocationSiteSensitiveHeap.getValue(options) ? new BytecodeSensitiveAnalysisPolicy(options)
                        : new DefaultAnalysisPolicy(options);
        AnalysisFactory analysisFactory;
        if (UseExperimentalReachabilityAnalysis.getValue(options)) {
            analysisFactory = new ReachabilityAnalysisFactory();
        } else {
            analysisFactory = new PointsToAnalysisFactory();
        }
        return new AnalysisUniverse(hostVM, target.wordJavaKind, analysisPolicy, aSubstitutions, originalMetaAccess, analysisFactory);
    }

    public static AnnotationSubstitutionProcessor createAnnotationSubstitutionProcessor(MetaAccessProvider originalMetaAccess, ImageClassLoader loader,
                    ClassInitializationSupport classInitializationSupport) {
        AnnotationSubstitutionProcessor annotationSubstitutions = new AnnotationSubstitutionProcessor(loader, originalMetaAccess, classInitializationSupport);
        var fieldValueInterceptionSupport = new FieldValueInterceptionSupport(annotationSubstitutions);
        ImageSingletons.add(FieldValueInterceptionSupport.class, fieldValueInterceptionSupport);
        annotationSubstitutions.init(fieldValueInterceptionSupport);
        return annotationSubstitutions;
    }

    public static SubstitutionProcessor createAnalysisSubstitutionProcessor(
                    SubstitutionProcessor cEnumProcessor, SubstitutionProcessor annotationSubstitutions,
                    List<SubstitutionProcessor> additionalSubstitutionProcessors) {
        List<SubstitutionProcessor> allProcessors = new ArrayList<>();
        SubstitutionProcessor cFunctionSubstitutions = new CFunctionSubstitutionProcessor();
        SubstitutionProcessor proxySubstitutionProcessor = new ProxyRenamingSubstitutionProcessor();
        allProcessors.addAll(Arrays.asList(annotationSubstitutions, cFunctionSubstitutions, cEnumProcessor, proxySubstitutionProcessor));
        allProcessors.addAll(additionalSubstitutionProcessors);
        return SubstitutionProcessor.chainUpInOrder(allProcessors.toArray(new SubstitutionProcessor[0]));
    }

    public static void initializeBigBang(Inflation bb, OptionValues options, FeatureHandler featureHandler, NativeLibraries nativeLibraries, DebugContext debug,
                    AnalysisMetaAccess aMetaAccess, SubstitutionProcessor substitutions, ImageClassLoader loader, boolean initForeignCalls, ClassInitializationPlugin classInitializationPlugin,
                    boolean supportsStubBasedPlugins, HostedProviders analysisProviders) {
        SubstrateReplacements aReplacements = (SubstrateReplacements) bb.getProviders(MethodVariant.ORIGINAL_METHOD).getReplacements();
        AnalysisUniverse aUniverse = bb.getUniverse();

        /*
         * Eagerly register all target fields of recomputed value fields as unsafe accessed.
         */
        bb.getAnnotationSubstitutionProcessor().registerUnsafeAccessedFields(bb);

        /*
         * Install feature supported substitutions.
         */
        SubstitutionProcessor[] featureNativeSubstitutions = aUniverse.getFeatureNativeSubstitutions();
        if (featureNativeSubstitutions.length > 0) {
            SubstitutionProcessor chain = SubstitutionProcessor.chainUpInOrder(featureNativeSubstitutions);
            SubstitutionProcessor nativeSubstitutionProcessor = new NativeMethodSubstitutionProcessor(chain, aReplacements);
            SubstitutionProcessor.extendsTheChain(substitutions, new SubstitutionProcessor[]{nativeSubstitutionProcessor});
        }
        SubstitutionProcessor.extendsTheChain(substitutions, aUniverse.getFeatureSubstitutions());

        if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
            /*
             * The substitution processor need to be installed as some substituted types can be
             * loaded at this point.
             */
            HostedImageLayerBuildingSupport.singleton().getLoader().relinkNonTransformedStaticFinalFieldValues();
        }

        try (Indent _ = debug.logAndIndent("add initial classes/fields/methods")) {
            registerRootElements(bb);

            List<SnippetCompilationPolicy> policies = HostedConfiguration.instance().getSnippetCompilationPolicies();
            SubstrateTarget target = SubstrateTarget.singleton();
            for (SnippetCompilationPolicy policy : policies) {
                registerGraphBuilderPlugins(featureHandler, policy.getAnalysisProviders(), aMetaAccess, nativeLibraries, loader, ParsingReason.PointsToAnalysis,
                                bb.getAnnotationSubstitutionProcessor(), classInitializationPlugin, target, supportsStubBasedPlugins);
            }
            prepareAnalysisSnippetPolicies(debug, featureHandler, bb, analysisProviders, policies, options, initForeignCalls);
        }

        bb.markInitializationFinished();
    }

    /**
     * System classes and fields are necessary to tell the static analysis that certain things
     * really "exist". The most common reason for that is that there are no instances and
     * allocations of these classes seen during the static analysis. The heap chunks are one good
     * example.
     */
    private static void registerRootElements(Inflation bb) {
        String rootClassReason = "system class included unconditionally";
        String rootMethodReason = "system method included unconditionally";
        bb.addRootClass(Object.class, false, false).registerAsInstantiated(rootClassReason);
        bb.addRootField(DynamicHub.class, "vtable");
        bb.addRootClass(String.class, false, false).registerAsInstantiated(rootClassReason);
        bb.addRootClass(String[].class, false, false).registerAsInstantiated(rootClassReason);
        bb.addRootField(String.class, "value").registerAsInstantiated(rootClassReason);
        bb.addRootClass(long[].class, false, false).registerAsInstantiated(rootClassReason);
        bb.addRootClass(byte[].class, false, false).registerAsInstantiated(rootClassReason);
        bb.addRootClass(byte[][].class, false, false).registerAsInstantiated(rootClassReason);
        bb.addRootClass(Object[].class, false, false).registerAsInstantiated(rootClassReason);
        bb.addRootClass(CFunctionPointer[].class, false, false).registerAsInstantiated(rootClassReason);
        bb.addRootClass(PointerBase[].class, false, false).registerAsInstantiated(rootClassReason);

        bb.addRootClass(ClassLoaders.appClassLoader().getClass(), false, false).registerAsInstantiated(rootClassReason);
        bb.addRootClass(ClassLoaders.platformClassLoader().getClass(), false, false).registerAsInstantiated(rootClassReason);
        bb.addRootClass(BootLoaderSupport.getBootLoader().getClass(), false, false).registerAsInstantiated(rootClassReason);

        /* MethodRef can conceal use of MethodPointer and MethodOffset until after analysis. */
        bb.addRootClass(MethodPointer.class, false, true);
        if (SubstrateOptions.useRelativeCodePointers()) {
            bb.addRootClass(MethodOffset.class, false, true);
        }
        bb.addRootClass(MethodRefHolder.class, false, false).registerAsInstantiated(rootClassReason);

        bb.addRootMethod(ReflectionUtil.lookupMethod(SubstrateArraycopySnippets.class, "doArraycopy",
                        Object.class, int.class, Object.class, int.class, int.class), true, rootMethodReason);
        bb.addRootMethod(ReflectionUtil.lookupMethod(Object.class, "getClass"), true, rootMethodReason);
        for (JavaKind kind : JavaKind.values()) {
            if (kind.isPrimitive() && kind != JavaKind.Void) {
                bb.addRootClass(kind.toJavaClass(), false, true);
                bb.addRootClass(kind.toBoxedJavaClass(), false, true).registerAsInstantiated(rootClassReason);
                bb.addRootField(kind.toBoxedJavaClass(), "value");
                bb.addRootMethod(ReflectionUtil.lookupMethod(kind.toBoxedJavaClass(), "valueOf", kind.toJavaClass()), true, rootMethodReason);
                bb.addRootMethod(ReflectionUtil.lookupMethod(kind.toBoxedJavaClass(), kind.getJavaName() + "Value"), true, rootMethodReason);
                /*
                 * Register the cache location as reachable.
                 * BoxingSnippets$Templates#getCacheLocation accesses the cache field.
                 */
                Class<?>[] innerClasses = kind.toBoxedJavaClass().getDeclaredClasses();
                if (innerClasses != null && innerClasses.length > 0) {
                    bb.getMetaAccess().lookupJavaType(innerClasses[0]).registerAsReachable("inner class of " + rootClassReason);
                }
            }
        }
        /* SubstrateTemplates#toLocationIdentity accesses the Counter.value field. */
        bb.getMetaAccess().lookupJavaType(JavaKind.Void.toJavaClass()).registerAsReachable(rootClassReason);
        bb.getMetaAccess().lookupJavaType(com.oracle.svm.core.util.Counter.class).registerAsReachable(rootClassReason);
        bb.getMetaAccess().lookupJavaType(com.oracle.svm.core.allocationprofile.AllocationCounter.class).registerAsReachable(rootClassReason);
        /*
         * SubstrateAllocationProfilingData is not actually present in the image since it is only
         * allocated at build time, is passed to snippets as a @ConstantParameter, and it only
         * contains final fields that are constant-folded. However, since the profiling object is
         * only allocated during lowering it is processed by the shadow heap after analysis, so its
         * type needs to be already marked reachable at this point.
         */
        bb.getMetaAccess().lookupJavaType(com.oracle.svm.core.graal.snippets.SubstrateAllocationSnippets.SubstrateAllocationProfilingData.class).registerAsReachable(rootClassReason);
        /*
         * Similarly to above, StackSlotIdentity only gets reachable during lowering, through build
         * time allocated constants. It doesn't actually end up in the image heap since all its
         * fields are final and are constant-folded, but the type becomes reachable, through the
         * shadow heap processing, after analysis.
         */
        bb.getMetaAccess().lookupJavaType(com.oracle.svm.core.graal.stackvalue.StackValueNode.StackSlotIdentity.class).registerAsReachable(rootClassReason);

        /* @GuaranteeFolded is not available in the public API, so it has to be injected. */
        bb.getMetaAccess().lookupJavaMethod(ReflectionUtil.lookupMethod(ImageSingletons.class, "lookup", Class.class)).setGuaranteeFolded();
        bb.getMetaAccess().lookupJavaMethod(ReflectionUtil.lookupMethod(ImageSingletons.class, "contains", Class.class)).setGuaranteeFolded();
    }

    public static void performSnippetGraphAnalysis(Inflation bb, SubstrateReplacements replacements, OptionValues options, Function<Object, Object> objectTransformer) {
        boolean trackNodeSourcePosition = GraalOptions.TrackNodeSourcePosition.getValue(options);
        for (var graph : replacements.getSnippetGraphs(trackNodeSourcePosition, options, objectTransformer)) {
            bb.processSnippetGraph(graph);
        }
    }

    private static HostedProviders createDefaultAnalysisProviders(AnalysisUniverse aUniverse,
                    Providers guestProviders, SubstratePlatformConfigurationProvider platformConfig, AnalysisMetaAccess aMetaAccess, ClassInitializationSupport classInitializationSupport) {

        ForeignCallsProvider aForeignCalls = new SubstrateForeignCallsProvider(aMetaAccess, null);
        AnalysisConstantFieldProvider aConstantFieldProvider = new AnalysisConstantFieldProvider(aMetaAccess, (SVMHost) aUniverse.hostVM());

        AnalysisConstantReflectionProvider aConstantReflection = new AnalysisConstantReflectionProvider(aUniverse, aMetaAccess, classInitializationSupport);

        WordTypes aWordTypes = new SubstrateWordTypes(aMetaAccess, SubstrateTarget.getWordKind());

        HostedSnippetReflectionProvider aSnippetReflection = new HostedSnippetReflectionProvider(null, aWordTypes);

        MetaAccessExtensionProvider aMetaAccessExtensionProvider = HostedConfiguration.instance().createAnalysisMetaAccessExtensionProvider(aUniverse);

        LoweringProvider aLoweringProvider = SubstrateLoweringProvider.createForHosted(aMetaAccess, null, platformConfig, aMetaAccessExtensionProvider);

        StampProvider aStampProvider = new SubstrateStampProvider(aMetaAccess);

        HostedProviders analysisProviders = new HostedProviders(aMetaAccess, null, aConstantReflection, aConstantFieldProvider, aForeignCalls, aLoweringProvider, null, aStampProvider,
                        aSnippetReflection,
                        aWordTypes, platformConfig, aMetaAccessExtensionProvider, guestProviders.getLoopsDataProvider());

        return HostedConfiguration.instance().createSnippetAnalysisProviders(analysisProviders);
    }

    private static Inflation createBigBang(DebugContext debug, OptionValues options, AnalysisUniverse aUniverse, AnalysisMetaAccess aMetaAccess, HostedProviders analysisProviders,
                    AnnotationSubstitutionProcessor annotationSubstitutionProcessor) {
        SnippetReflectionProvider snippetReflectionProvider = analysisProviders.getSnippetReflection();
        ConstantReflectionProvider constantReflectionProvider = analysisProviders.getConstantReflection();
        WordTypes wordTypes = analysisProviders.getWordTypes();
        String reason = "included by " + SubstrateOptionsParser.commandArgument(LayerCreate, "");
        ClassInclusionPolicy classInclusionPolicy = ImageLayerBuildingSupport.buildingSharedLayer() ? new ClassInclusionPolicy.SharedLayerImageInclusionPolicy(reason) : null;
        if (PointstoOptions.UseExperimentalReachabilityAnalysis.getValue(options)) {
            ReachabilityMethodProcessingHandler reachabilityMethodProcessingHandler;
            if (PointstoOptions.UseReachabilityMethodSummaries.getValue(options)) {
                MethodSummaryProvider methodSummaryProvider = new SimpleInMemoryMethodSummaryProvider();
                ImageSingletons.add(MethodSummaryProvider.class, methodSummaryProvider);
                reachabilityMethodProcessingHandler = new MethodSummaryBasedHandler(methodSummaryProvider, ImageSingletons.lookup(TimerCollection.class));
            } else {
                reachabilityMethodProcessingHandler = new DirectMethodProcessingHandler();
            }
            return new NativeImageReachabilityAnalysisEngine(options, aUniverse, aMetaAccess, snippetReflectionProvider, constantReflectionProvider, wordTypes, annotationSubstitutionProcessor, debug,
                            ImageSingletons.lookup(TimerCollection.class), reachabilityMethodProcessingHandler, classInclusionPolicy);
        }
        return new NativeImagePointsToAnalysis(options, aUniverse, aMetaAccess, snippetReflectionProvider, constantReflectionProvider, wordTypes, annotationSubstitutionProcessor,
                        new SubstrateUnsupportedFeatures(), debug, ImageSingletons.lookup(TimerCollection.class), classInclusionPolicy);
    }

    protected NativeLibraries setupNativeLibraries(HostedProviders providers, CEnumCallWrapperSubstitutionProcessor cEnumProcessor, ClassInitializationSupport classInitializationSupport,
                    DebugContext debug) {
        try (StopTimer _ = TimerCollection.createTimerAndStart("(cap)")) {
            NativeLibraries nativeLibs = new NativeLibraries(providers, SubstrateTarget.singleton(), classInitializationSupport,
                            ImageSingletons.lookup(TemporaryBuildDirectoryProvider.class).getTemporaryBuildDirectory(), debug);
            cEnumProcessor.setNativeLibraries(nativeLibs);
            processNativeLibraryImports(nativeLibs, classInitializationSupport);

            ImageSingletons.add(SizeOfSupport.class, new SizeOfSupportImpl(nativeLibs));
            ImageSingletons.add(OffsetOf.Support.class, new OffsetOfSupportImpl(nativeLibs));
            ImageSingletons.add(CConstantValueSupport.class, new CConstantValueSupportImpl(nativeLibs));

            if (CAnnotationProcessorCache.Options.ExitAfterQueryCodeGeneration.getValue()) {
                throw new InterruptImageBuilding("Exiting image generation because of " + SubstrateOptionsParser.commandArgument(CAnnotationProcessorCache.Options.ExitAfterQueryCodeGeneration, "+"));
            }

            if (CAnnotationProcessorCache.Options.ExitAfterCAPCache.getValue()) {
                throw new InterruptImageBuilding("Exiting image generation because of " + SubstrateOptionsParser.commandArgument(CAnnotationProcessorCache.Options.ExitAfterCAPCache, "+"));
            }
            if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
                HostedImageLayerBuildingSupport.setupSharedLayerLibrary(nativeLibs);
            }
            return nativeLibs;
        }
    }

    protected void registerEntryPoints(Map<ResolvedJavaMethod, CEntryPointData> entryPoints) {
        for (ResolvedJavaMethod m : loader.guestTypes.findAnnotatedMethods(CEntryPoint.class)) {
            if (!m.isStatic()) {
                throw UserError.abort("Entry point method %s is not static. Add a static modifier to the method.", m.format("%H.%n"));
            }
            CEntryPointGuestValue cEntryPoint = CEntryPointGuestValue.get(m);
            if (GuestAccess.get().callBooleanSupplier(cEntryPoint.include())) {
                entryPoints.put(m, CEntryPointData.create(m));
            }
        }
    }

    /**
     * Record callees of methods that must not allocate.
     */
    protected static void recordRestrictHeapAccessCallees(Collection<AnalysisMethod> methods) {
        ((RestrictHeapAccessCalleesImpl) ImageSingletons.lookup(RestrictHeapAccessCallees.class)).aggregateMethods(methods);
    }

    protected boolean isStubBasedPluginsSupported() {
        return !SubstrateOptions.useLLVMBackend();
    }

    /**
     * Registers plugins on the supplied providers and their replacements. Snippet reflection uses
     * analysis metadata even when the supplied providers use hosted metadata for AOT compilation.
     */
    public static void registerGraphBuilderPlugins(FeatureHandler featureHandler, HostedProviders providers, AnalysisMetaAccess analysisMetaAccess,
                    NativeLibraries nativeLibs, ImageClassLoader loader, ParsingReason reason, AnnotationSubstitutionProcessor annotationSubstitutionProcessor,
                    ClassInitializationPlugin classInitializationPlugin, TargetDescription target, boolean supportsStubBasedPlugins) {
        GraphBuilderConfiguration.Plugins plugins = new GraphBuilderConfiguration.Plugins(new SubstitutionInvocationPlugins(annotationSubstitutionProcessor));

        AnalysisUniverse analysisUniverse = analysisMetaAccess.getUniverse();
        HostedSnippetReflectionProvider analysisSnippetReflection = new HostedSnippetReflectionProvider(analysisUniverse.getHeapScanner(),
                        new SubstrateWordTypes(analysisMetaAccess, SubstrateTarget.getWordKind()));

        SubstrateReplacements replacements = (SubstrateReplacements) providers.getReplacements();
        plugins.appendInlineInvokePlugin(replacements);

        if (reason.duringAnalysis()) {
            MethodHandleAccessProvider methodHandleAccess = providers.getConstantReflection().getMethodHandleAccess();
            NodePlugin methodHandlePlugin = ForeignSupport.isAvailable() ? ForeignHostedSupport.singleton().createHandleWithExceptionPlugin(methodHandleAccess)
                            : new SVMMethodHandleWithExceptionPlugin(methodHandleAccess, false);
            plugins.appendNodePlugin(methodHandlePlugin);
            plugins.appendNodePlugin(new DevirtualizeInterfaceCallPlugin());
        }
        plugins.appendNodePlugin(new DeletedFieldsPlugin());
        plugins.appendNodePlugin(new InjectedAccessorsPlugin());
        plugins.appendNodePlugin(new EarlyConstantFoldLoadFieldPlugin(providers.getMetaAccess()));
        plugins.appendNodePlugin(new ConstantFoldLoadFieldPlugin(reason));
        plugins.appendNodePlugin(new GuestFoldInvocationPlugin());
        plugins.appendNodePlugin(new CInterfaceInvocationPlugin(providers.getMetaAccess(), nativeLibs));
        plugins.appendNodePlugin(new LocalizationFeature.CharsetNodePlugin());
        plugins.appendNodePlugin(new DynamicHubPlugin());

        WordOperationPlugin wordOperationPlugin = new SubstrateWordOperationPlugins(analysisSnippetReflection, providers.getConstantReflection(), providers.getWordTypes(),
                        providers.getPlatformConfigurationProvider().getBarrierSet());
        plugins.appendInlineInvokePlugin(wordOperationPlugin);
        plugins.appendTypePlugin(wordOperationPlugin);
        plugins.appendNodePlugin(wordOperationPlugin);

        plugins.setClassInitializationPlugin(classInitializationPlugin);

        featureHandler.forEachGraalFeature(feature -> feature.registerGraphBuilderPlugins(providers, plugins, reason));

        InvocationPlugins invocationPlugins = plugins.getInvocationPlugins();
        registerGeneratedInvocationPlugins(loader, invocationPlugins, providers, analysisSnippetReflection, target);

        final boolean useExactMathPlugins = SubstrateOptions.useLIRBackend();
        final boolean explicitUnsafeNullChecks = true;
        final boolean enableAesPlugins = true;
        StandardGraphBuilderPlugins.registerInvocationPlugins(analysisSnippetReflection, invocationPlugins, useExactMathPlugins, explicitUnsafeNullChecks, supportsStubBasedPlugins, enableAesPlugins);

        OptionValues options = analysisUniverse.hostVM().options();
        ImageSingletons.lookup(TargetGraphBuilderPlugins.class).registerPlugins(plugins, options);

        SubstrateGraphBuilderPlugins.registerInvocationPlugins(annotationSubstitutionProcessor, loader, invocationPlugins, reason, supportsStubBasedPlugins);

        featureHandler.forEachGraalFeature(feature -> feature.registerInvocationPlugins(providers, plugins, reason));

        providers.setGraphBuilderPlugins(plugins);
        replacements.setGraphBuilderPlugins(plugins);
    }

    /**
     * Discovers concrete {@link GeneratedPluginFactory} implementations and registers their invocation
     * plugins. HotSpot-specific factories are excluded from Native Image registration.
     */
    private static void registerGeneratedInvocationPlugins(ImageClassLoader loader, InvocationPlugins invocationPlugins, Providers providers,
                    SnippetReflectionProvider analysisSnippetReflection, TargetDescription target) {
        NodeIntrinsificationProvider nodeIntrinsificationProvider = new NodeIntrinsificationProvider(providers.getMetaAccess(),
                        analysisSnippetReflection, providers.getForeignCalls(), providers.getWordTypes(), target);
        for (Class<? extends GeneratedPluginFactory> factoryClass : loader.findSubclasses(GeneratedPluginFactory.class, true)) {
            if (!Modifier.isAbstract(factoryClass.getModifiers()) && !factoryClass.getName().contains("hotspot")) {
                GeneratedPluginFactory factory;
                try {
                    factory = factoryClass.getDeclaredConstructor().newInstance();
                } catch (Exception ex) {
                    throw VMError.shouldNotReachHere(ex);
                }
                factory.registerPlugins(invocationPlugins, nodeIntrinsificationProvider);
            }
        }
    }

    /**
     * Registers shared support using the default providers, then encodes each policy's snippets and
     * registers their analysis dependencies.
     */
    private static void prepareAnalysisSnippetPolicies(DebugContext debug, FeatureHandler featureHandler, Inflation bb, HostedProviders defaultProviders,
                    List<SnippetCompilationPolicy> policies, OptionValues options, boolean initForeignCalls) {
        registerReplacementSupport(debug, featureHandler, null, defaultProviders, true, initForeignCalls);
        for (SnippetCompilationPolicy policy : policies) {
            SubstrateReplacements replacements = policy.getAnalysisReplacements();
            assert checkInvocationPluginMethods(replacements);
            replacements.encodeSnippets(new GraphEncoder(SubstrateTarget.getArchitecture()));
            performSnippetGraphAnalysis(bb, replacements, options, Function.identity());
        }
    }

    /** Initializes hosted lowering support, seals its shared registry, then transplants each policy's analyzed snippets. */
    public static void prepareHostedSnippetPolicies(DebugContext debug, FeatureHandler featureHandler, RuntimeConfiguration runtimeConfig) {
        registerReplacementSupport(debug, featureHandler, runtimeConfig, runtimeConfig.getProviders(), true, true);
        HostedConfiguration configuration = HostedConfiguration.instance();
        configuration.getDefaultSnippetCompilationPolicy().getHostedReplacements().sealSnippetTemplateRegistry();
        for (SnippetCompilationPolicy policy : configuration.getSnippetCompilationPolicies()) {
            policy.getHostedReplacements().transplantSnippets();
        }
    }

    /** Registers runtime compiler foreign calls and lowerings, then encodes its snippets during image building. */
    public static void prepareRuntimeReplacements(DebugContext debug, FeatureHandler featureHandler, RuntimeConfiguration runtimeConfig, GraphEncoder encoder) {
        Providers providers = runtimeConfig.getProviders();
        registerReplacementSupport(debug, featureHandler, runtimeConfig, providers, false, true);
        SubstrateReplacements replacements = (SubstrateReplacements) providers.getReplacements();
        assert checkInvocationPluginMethods(replacements);
        replacements.encodeSnippets(encoder);
    }

    /** Registers shared foreign calls and lowerings once, independently of snippet encoding. */
    private static void registerReplacementSupport(DebugContext debug, FeatureHandler featureHandler, RuntimeConfiguration runtimeConfig, Providers providers,
                    boolean hosted, boolean initForeignCalls) {
        OptionValues options = hosted ? HostedOptionValues.singleton().get() : RuntimeOptionValues.singleton().get();

        SubstrateForeignCallsProvider foreignCallsProvider = (SubstrateForeignCallsProvider) providers.getForeignCalls();
        if (initForeignCalls) {
            SnippetRuntime.registerForeignCalls(foreignCallsProvider);
        }
        featureHandler.forEachGraalFeature(feature -> feature.registerForeignCalls(foreignCallsProvider));
        try (DebugContext.Scope _ = debug.scope("RegisterLowerings", new DebugDumpScope("RegisterLowerings"))) {
            SubstrateLoweringProvider lowerer = (SubstrateLoweringProvider) providers.getLowerer();
            Map<Class<? extends Node>, NodeLoweringProvider<?>> lowerings = lowerer.getLowerings();

            lowerer.setConfiguration(runtimeConfig, options, providers);

            featureHandler.forEachGraalFeature(feature -> feature.registerLowerings(runtimeConfig, options, providers, lowerings, hosted));
        } catch (Throwable e) {
            throw debug.handle(e);
        }
    }

    private static boolean checkInvocationPluginMethods(SubstrateReplacements replacements) {
        for (ResolvedJavaMethod method : replacements.getDelayedInvocationPluginMethods()) {
            ResolvedJavaMethod unwrapped = method;
            while (unwrapped instanceof WrappedJavaMethod) {
                unwrapped = ((WrappedJavaMethod) unwrapped).getWrapped();
            }
            if (!method.equals(unwrapped)) {
                String runtimeDescriptor = method.getSignature().toMethodDescriptor();
                String hostedDescriptor = unwrapped.getSignature().toMethodDescriptor();
                if (!runtimeDescriptor.equals(hostedDescriptor)) {
                    String name = method.format("%H.%n");
                    throw new AssertionError(
                                    String.format("Cannot have invocation plugin for a method whose runtime signature is different from its hosted signature:%n" +
                                                    "            method: %s%n" +
                                                    "  hosted signature: %s%n" +
                                                    " runtime signature: %s",
                                                    name, runtimeDescriptor, hostedDescriptor));
                }
            }
            assert method.equals(unwrapped) || method.getSignature().toMethodDescriptor().equals(unwrapped.getSignature().toMethodDescriptor());
        }
        return true;
    }

    public static Suites createSuites(FeatureHandler featureHandler, RuntimeConfiguration runtimeConfig, boolean hosted, OptionValues optionsToUse) {
        SubstrateBackend backend = runtimeConfig.getBackendForNormalMethod();
        Suites suites;
        if (hosted) {
            suites = GraalConfiguration.hostedInstance().createSuites(optionsToUse == null ? HostedOptionValues.singleton().get() : optionsToUse, hosted, SubstrateTarget.getArchitecture());
        } else {
            suites = GraalConfiguration.runtimeInstance().createSuites(optionsToUse == null ? RuntimeOptionValues.singleton().get() : optionsToUse, hosted,
                            SubstrateTarget.getArchitecture());
        }
        return modifySuites(backend, suites, featureHandler, hosted, false, false);
    }

    public static Suites createSuites(FeatureHandler featureHandler, RuntimeConfiguration runtimeConfig, boolean hosted) {
        return createSuites(featureHandler, runtimeConfig, hosted, null);
    }

    public static Suites createFirstTierSuites(FeatureHandler featureHandler, RuntimeConfiguration runtimeConfig, boolean hosted) {
        SubstrateBackend backend = runtimeConfig.getBackendForNormalMethod();
        Suites suites;
        if (hosted) {
            suites = GraalConfiguration.hostedInstance().createFirstTierSuites(HostedOptionValues.singleton().get(), hosted, SubstrateTarget.getArchitecture());
        } else {
            suites = GraalConfiguration.runtimeInstance().createFirstTierSuites(RuntimeOptionValues.singleton().get(), hosted, SubstrateTarget.getArchitecture());
        }
        return modifySuites(backend, suites, featureHandler, hosted, true, false);
    }

    /**
     * Creates a fallback set of {@link Suites} for the given environment and configuration. These
     * suites contain fewer optimizations and can be used as a fallback for problematic
     * compilations.
     */
    public static Suites createFallbackSuites(FeatureHandler featureHandler, RuntimeConfiguration runtimeConfig, boolean hosted) {
        SubstrateBackend backend = runtimeConfig.getBackendForNormalMethod();
        Suites suites;
        if (hosted) {
            suites = GraalConfiguration.hostedInstance().createFallbackSuites(HostedOptionValues.singleton().get(), hosted, SubstrateTarget.getArchitecture());
        } else {
            suites = GraalConfiguration.runtimeInstance().createFallbackSuites(RuntimeOptionValues.singleton().get(), hosted, SubstrateTarget.getArchitecture());
        }
        return modifySuites(backend, suites, featureHandler, hosted, false, true);
    }

    private static Suites modifySuites(SubstrateBackend backend, Suites suites, FeatureHandler featureHandler,
                    boolean hosted, boolean firstTier, boolean fallback) {
        Providers runtimeCallProviders = backend.getProviders();

        PhaseSuite<HighTierContext> highTier = suites.getHighTier();
        PhaseSuite<MidTierContext> midTier = suites.getMidTier();
        PhaseSuite<LowTierContext> lowTier = suites.getLowTier();

        final boolean economy = firstTier || fallback || SubstrateOptions.useEconomyCompilerConfig();

        ListIterator<BasePhase<? super HighTierContext>> position;
        if (hosted) {
            /*
             * Remove any existing method inliner before potentially adding an SVM specific
             * inliner for AOT compilation. Even if `createHostedInliners` below returns
             * null (e.g. when using `-Ob`), SVM still has its own basic inlining system
             * (see com.oracle.svm.hosted.code.CompileQueue.TrivialInliningPlugin).
             */
            highTier.removePhase(AbstractInliningPhase.class);

            position = GraalConfiguration.hostedInstance().createHostedInliners(highTier);
        } else {
            /* Find the runtime inliner. */
            position = highTier.findPhase(AbstractInliningPhase.class);
        }
        if (position != null) {
            /* These two phases must be after all method inlining. */
            position.add(new DeadStoreRemovalPhase());
            position.add(new RemoveUnwindPhase());
        } else {
            /* There is no inlining, so prepend them in reverse order. */
            highTier.prependPhase(new RemoveUnwindPhase());
            highTier.prependPhase(new DeadStoreRemovalPhase());
        }

        lowTier.addBeforeLast(new OptimizeExceptionPathsPhase());

        BasePhase<CoreProviders> addressLoweringPhase = backend.newAddressLoweringPhase(runtimeCallProviders.getCodeCache());
        lowTier.replacePlaceholder(AddressLoweringPhase.class, addressLoweringPhase);
        lowTier.replacePlaceholder(TransplantGraphsPhase.class, new TransplantGraphsPhase(createSuitesForLateSnippetTemplate(suites)));

        if (SharedArenaSupport.isAvailable()) {
            var pos = midTier.findPhase(FrameStateAssignmentPhase.class, true);
            pos.add(SharedArenaSupport.singleton().createOptimizeSharedArenaAccessPhase(hosted));
        }

        /*
         * Graal inserts only loop safepoints. We want a SafepointNode also before every return. Our
         * safepoint insertion phase inserts both kinds of safepoints.
         */
        midTier.findPhase(LoopSafepointInsertionPhase.class).set(new SubstrateSafepointInsertionPhase());

        if (hosted) {
            /*
             * Native debug info supports unavailable locals. Preserve all values only for
             * source-level debugging; the phase itself restricts pruning to eligible handler roots.
             * Keep this guard consistent with FrameInfoRetention.canPruneFrameStateValues.
             */
            if (!SubstrateOptions.getSourceLevelDebug()) {
                var retentionPosition = lowTier.findPhase(FinalCanonicalizerPhase.class);
                if (retentionPosition == null) {
                    retentionPosition = lowTier.findPhase(SchedulePhase.FinalSchedulePhase.class);
                }
                retentionPosition.previous();
                retentionPosition.add(new PruneFrameStateValuesPhase());
            }
            lowTier.appendPhase(new VerifyNoGuardsPhase());

            /* Remove phases that are not suitable for AOT compilation. */
            highTier.removePhase(ConvertDeoptimizeToGuardPhase.class);
            midTier.removePhase(DeoptimizationGroupingPhase.class);
        } else {
            if (economy) {
                ListIterator<BasePhase<? super MidTierContext>> it = midTier.findPhase(FrameStateAssignmentPhase.class);
                it.add(new CollectDeoptimizationSourcePositionsPhase());

                // On SVM, the economy configuration requires a canonicalization run at the end of
                // mid tier.
                it = midTier.findLastPhase();
                it.add(CanonicalizerPhase.createSingleShot());
            } else {
                ListIterator<BasePhase<? super MidTierContext>> it = midTier.findPhase(DeoptimizationGroupingPhase.class);
                if (it != null) {
                    it.previous();
                    it.add(new CollectDeoptimizationSourcePositionsPhase());
                } else {
                    // after FSA
                    it = midTier.findPhase(FrameStateAssignmentPhase.class);
                    it.add(new CollectDeoptimizationSourcePositionsPhase());
                }
            }
        }

        featureHandler.forEachGraalFeature(feature -> feature.registerGraalPhases(runtimeCallProviders, suites, hosted, fallback));

        if (hosted && ImageBuildStatistics.Options.CollectImageBuildStatistics.getValue(HostedOptionValues.singleton().get())) {
            highTier.prependPhase(new ImageBuildStatisticsCounterPhase(ImageBuildStatistics.CheckCountLocation.BEFORE_HIGH_TIER));
            highTier.prependPhase(CanonicalizerPhase.create());
            highTier.findLastPhase().add(CanonicalizerPhase.create());
            highTier.findLastPhase().add(new ImageBuildStatisticsCounterPhase(ImageBuildStatistics.CheckCountLocation.AFTER_HIGH_TIER));
        }

        if (hosted) {
            removePhases(suites, Speculative.class);
            removePhases(suites, FloatingGuardPhase.class);
        }

        return suites;
    }

    private static Suites createSuitesForLateSnippetTemplate(Suites regularCompileSuites) {

        Suites s = regularCompileSuites.copy();

        removePhases(s, Speculative.class);
        removePhases(s, FloatingGuardPhase.class);

        s.getLowTier().removeAllPlaceHolderOfType(TransplantGraphsPhase.class);

        return s;
    }

    private static void removePhases(Suites suites, Class<?> c) {
        suites.getHighTier().removeSubTypePhases(c);
        suites.getMidTier().removeSubTypePhases(c);
        suites.getLowTier().removeSubTypePhases(c);
    }

    @SuppressWarnings("unused")
    public static LIRSuites createLIRSuites(FeatureHandler featureHandler, Providers providers, boolean hosted) {
        LIRSuites lirSuites;

        if (hosted) {
            lirSuites = GraalConfiguration.hostedInstance().createLIRSuites(HostedOptionValues.singleton().get());
            /*
             * Even though this is a verification phase, we want it enabled all the time and not
             * just when assertions are enabled.
             */
            lirSuites.getFinalCodeAnalysisStage().appendPhase(new VerifyCFunctionReferenceMapsLIRPhase());
        } else {
            lirSuites = GraalConfiguration.runtimeInstance().createLIRSuites(RuntimeOptionValues.singleton().get());
        }

        /* Add phases that just perform assertion checking. */
        assert addAssertionLIRPhases(lirSuites, hosted);
        return lirSuites;
    }

    @SuppressWarnings("unused")
    public static LIRSuites createFirstTierLIRSuites(FeatureHandler featureHandler, Providers providers, boolean hosted) {
        LIRSuites lirSuites;
        if (hosted) {
            lirSuites = GraalConfiguration.hostedInstance().createFirstTierLIRSuites(HostedOptionValues.singleton().get());
            lirSuites.getFinalCodeAnalysisStage().appendPhase(new VerifyCFunctionReferenceMapsLIRPhase());
        } else {
            lirSuites = GraalConfiguration.runtimeInstance().createFirstTierLIRSuites(RuntimeOptionValues.singleton().get());
        }

        /* Add phases that just perform assertion checking. */
        assert addAssertionLIRPhases(lirSuites, hosted);
        return lirSuites;
    }

    @SuppressWarnings("unused")
    public static LIRSuites createFallbackLIRSuites(FeatureHandler featureHandler, Providers providers, boolean hosted) {
        LIRSuites lirSuites;
        if (hosted) {
            lirSuites = GraalConfiguration.hostedInstance().createFallbackLIRSuites(HostedOptionValues.singleton().get());
            lirSuites.getFinalCodeAnalysisStage().appendPhase(new VerifyCFunctionReferenceMapsLIRPhase());
        } else {
            lirSuites = GraalConfiguration.runtimeInstance().createFallbackLIRSuites(RuntimeOptionValues.singleton().get());
        }

        /* Add phases that just perform assertion checking. */
        assert addAssertionLIRPhases(lirSuites, hosted);
        return lirSuites;
    }

    private static boolean addAssertionLIRPhases(LIRSuites lirSuites, boolean hosted) {
        if (hosted) {
            lirSuites.getFinalCodeAnalysisStage().appendPhase(new VerifyDeoptLIRFrameStatesPhase());
        }
        return true;
    }

    private void checkUniverse() {
        NamingConventionVerifier.checkUniverse(bb, aUniverse);
        checkForInvalidCallsToEntryPoints();
    }

    /**
     * Entry points use a different calling convention (the native C ABI calling convention), so
     * they must not be called from other Java methods.
     */
    protected void checkForInvalidCallsToEntryPoints() {
        for (AnalysisMethod method : aUniverse.getMethods()) {
            if (method.isNativeEntryPoint()) {
                Set<AnalysisMethod> invocations = method.getCallers();
                if (!invocations.isEmpty()) {
                    String name = method.format("%H.%n(%p)");
                    StringBuilder msg = new StringBuilder("Native entry point is also called from within Java. Invocations: ");
                    String sep = "";
                    for (AnalysisMethod invocation : invocations) {
                        msg.append(sep).append(invocation.format("%H.%n(%p)"));
                        sep = ", ";
                    }
                    bb.getUnsupportedFeatures().addMessage(name, method, msg.toString());
                }
            }
        }

        // the unsupported features are reported after checkUniverse is invoked
    }

    protected void processNativeLibraryImports(NativeLibraries nativeLibs, ClassInitializationSupport classInitializationSupport) {
        GuestTypes guestTypes = loader.guestTypes;
        for (ResolvedJavaMethod method : guestTypes.findAnnotatedMethods(CConstant.class)) {
            if (HostedLibCBase.isMethodProvidedInCurrentLibc(method)) {
                initializeAtBuildTime(method.getDeclaringClass(), classInitializationSupport, CConstant.class);
                nativeLibs.loadJavaMethod(aUniverse.lookup(method));
            }
        }
        for (ResolvedJavaMethod method : guestTypes.findAnnotatedMethods(CFunction.class)) {
            if (HostedLibCBase.isMethodProvidedInCurrentLibc(method)) {
                nativeLibs.loadJavaMethod(aUniverse.lookup(method));
            }
        }
        for (ResolvedJavaType type : guestTypes.findAnnotatedTypes(CStruct.class, false)) {
            if (HostedLibCBase.isTypeProvidedInCurrentLibc(type)) {
                initializeAtBuildTime(type, classInitializationSupport, CStruct.class);
                nativeLibs.loadJavaType(aUniverse.lookup(type));
            }
        }
        for (ResolvedJavaType type : guestTypes.findAnnotatedTypes(RawStructure.class, false)) {
            if (HostedLibCBase.isTypeProvidedInCurrentLibc(type)) {
                initializeAtBuildTime(type, classInitializationSupport, RawStructure.class);
                nativeLibs.loadJavaType(aUniverse.lookup(type));
            }
        }
        for (ResolvedJavaType type : guestTypes.findAnnotatedTypes(CPointerTo.class, false)) {
            if (HostedLibCBase.isTypeProvidedInCurrentLibc(type)) {
                initializeAtBuildTime(type, classInitializationSupport, CPointerTo.class);
                nativeLibs.loadJavaType(aUniverse.lookup(type));
            }
        }
        for (ResolvedJavaType type : guestTypes.findAnnotatedTypes(RawPointerTo.class, false)) {
            if (HostedLibCBase.isTypeProvidedInCurrentLibc(type)) {
                initializeAtBuildTime(type, classInitializationSupport, RawPointerTo.class);
                nativeLibs.loadJavaType(aUniverse.lookup(type));
            }
        }
        for (ResolvedJavaType type : guestTypes.findAnnotatedTypes(CEnum.class, false)) {
            if (HostedLibCBase.isTypeProvidedInCurrentLibc(type)) {
                initializeAtBuildTime(type, classInitializationSupport, CEnum.class);
                nativeLibs.loadJavaType(aUniverse.lookup(type));
            }
        }
        for (ResolvedJavaType type : guestTypes.findAnnotatedTypes(CContext.class, false)) {
            if (HostedLibCBase.isTypeProvidedInCurrentLibc(type)) {
                initializeAtBuildTime(type, classInitializationSupport, CContext.class);
            }
        }
        nativeLibs.processCLibraryAnnotations(loader);

        nativeLibs.finish();
        nativeLibs.reportErrors();
    }

    protected static void initializeAtBuildTime(ResolvedJavaType type, ClassInitializationSupport classInitializationSupport, Class<? extends Annotation> annotationForMessage) {
        String message = "classes annotated with " + ClassUtil.getUnqualifiedName(annotationForMessage) + " are always initialized at image build time";
        classInitializationSupport.initializeAtBuildTime(type, message);
        classInitializationSupport.forceInitializeAtBuildTime(type, message, false);
    }

    public AbstractImage getBuiltImage() {
        return image;
    }

    public BigBang getBigbang() {
        return bb;
    }

    public static Path getOutputDirectory() {
        return NativeImageGenerator.generatedFiles(HostedOptionValues.singleton().get());
    }

    public static Path generatedFiles(OptionValues optionValues) {
        Path path = SubstrateOptions.getImagePath(optionValues);
        if (!Files.exists(path)) {
            try {
                Files.createDirectories(path);
            } catch (IOException ex) {
                throw VMError.shouldNotReachHere(ex);
            }
        }
        if (!Files.isDirectory(path)) {
            throw VMError.shouldNotReachHere("Output path is not a directory: " + path);
        }
        return path.toAbsolutePath();
    }

    private static <T extends Enum<T>> Set<T> parseCSVtoEnum(Class<T> enumType, List<String> csvEnumValues, T[] availValues) {
        EnumSet<T> result = EnumSet.noneOf(enumType);
        for (String enumValue : csvEnumValues) {
            try {
                result.add(Enum.valueOf(enumType, enumValue));
            } catch (IllegalArgumentException iae) {
                throw VMError.shouldNotReachHere("Value '" + enumValue + "' does not exist. Available values are " + StringUtil.joinSingleQuoted(availValues) + ".");
            }
        }
        return result;
    }
}
