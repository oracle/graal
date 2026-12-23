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
package com.oracle.svm.interpreter.ristretto;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.word.Pointer;

import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.svm.core.deopt.DeoptimizationSlotPacking;
import com.oracle.svm.core.graal.code.InterpreterAccessStubData;
import com.oracle.svm.core.graal.code.PreparedSignature;
import com.oracle.svm.core.ParsingReason;
import com.oracle.svm.core.graal.snippets.NodeLoweringProvider;
import com.oracle.svm.core.graal.meta.RuntimeConfiguration;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.graal.meta.InterpreterExecutionOffsets;
import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.core.methodhandles.RuntimeCallSiteTargetSupport;
import com.oracle.svm.graal.hosted.DeoptimizationFeature;
import com.oracle.svm.graal.hosted.runtimecompilation.RuntimeCompilationFeature;
import com.oracle.svm.guest.staging.core.hub.DynamicHubCompanion;
import com.oracle.svm.guest.staging.jdk.RuntimeSupport;
import com.oracle.svm.hosted.FeatureImpl;
import com.oracle.svm.hosted.meta.HostedMetaAccess;
import com.oracle.svm.interpreter.InterpreterFrame;
import com.oracle.svm.interpreter.InterpreterOptions;
import com.oracle.svm.interpreter.InterpreterStubSection;
import com.oracle.svm.interpreter.RistrettoInterpreterSupport;
import com.oracle.svm.interpreter.hosted.BuildTimeInterpreterUniverse;
import com.oracle.svm.interpreter.hosted.CremaFeature;
import com.oracle.svm.interpreter.hosted.InterpreterFeature;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType;
import com.oracle.svm.interpreter.ristretto.compile.InterpreterDeoptEntryPoints;
import com.oracle.svm.interpreter.ristretto.compile.RistrettoDeoptimizationSupport;
import com.oracle.svm.interpreter.ristretto.compile.RistrettoDeoptimizedInterpreterFrame;
import com.oracle.svm.interpreter.ristretto.compile.RistrettoGraphBuilderPlugins;
import com.oracle.svm.interpreter.ristretto.compile.RistrettoInstalledCode;
import jdk.graal.compiler.nodes.extended.OSRStartNode;
import com.oracle.svm.interpreter.ristretto.meta.RistrettoMethod;
import com.oracle.svm.interpreter.ristretto.profile.RistrettoCompilationManager;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.DisallowLayered;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.NumUtil;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.JVMCIReflectionUtil;

import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.util.Providers;
import jdk.vm.ci.code.InstalledCode;

/**
 * Ristretto provides runtime Just-In-Time (JIT) compilation support for the Crema interpreter in
 * Native Image.
 *
 * Context: Native Image's closed-world model normally forbids loading new classes at runtime. The
 * Crema project adds dynamic class loading and a bytecode interpreter to execute Java bytecode at
 * Native Image runtime. To recover performance, Ristretto integrates with
 * {@link RuntimeCompilationFeature} so that hot interpreted methods can be compiled to machine code
 * at runtime.
 *
 * @see CremaFeature
 * @see InterpreterFeature
 * @see RuntimeCompilationFeature
 * @see RistrettoGraphBuilderPlugins
 * @see RistrettoUtils
 * @see RistrettoDirectives
 */
@AutomaticallyRegisteredFeature
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class, other = DisallowLayered.class)
public final class RistrettoFeature implements InternalFeature {
    private static final String DYNAMIC_HUB_COMPANION_INTERPRETER_TYPE_FIELD = "interpreterType";
    private static final String INTERPRETER_RESOLVED_OBJECT_TYPE_VTABLE_HOLDER_FIELD = "vtableHolder";
    private static final String VTABLE_HOLDER_VTABLE_FIELD = "vtable";
    private static final String INTERPRETER_RESOLVED_JAVA_METHOD_RISTRETTO_METHOD_FIELD = "ristrettoMethod";
    private static final String RISTRETTO_METHOD_INSTALLED_CODE_FIELD = "installedCode";
    private static final String INSTALLED_CODE_ENTRY_POINT_FIELD = "entryPoint";

    private static final Method interpEntryVoid = ReflectionUtil.lookupMethod(InterpreterDeoptEntryPoints.class, "entryVoid", RistrettoDeoptimizedInterpreterFrame.class);
    private static final Method interpEntryInt = ReflectionUtil.lookupMethod(InterpreterDeoptEntryPoints.class, "entryInt", RistrettoDeoptimizedInterpreterFrame.class);
    private static final Method interpEntryLong = ReflectionUtil.lookupMethod(InterpreterDeoptEntryPoints.class, "entryLong", RistrettoDeoptimizedInterpreterFrame.class);
    private static final Method interpEntryFloat = ReflectionUtil.lookupMethod(InterpreterDeoptEntryPoints.class, "entryFloat", RistrettoDeoptimizedInterpreterFrame.class);
    private static final Method interpEntryDouble = ReflectionUtil.lookupMethod(InterpreterDeoptEntryPoints.class, "entryDouble", RistrettoDeoptimizedInterpreterFrame.class);
    private static final Method interpEntryObject = ReflectionUtil.lookupMethod(InterpreterDeoptEntryPoints.class, "entryObject", RistrettoDeoptimizedInterpreterFrame.class);
    private static final Method interpEntryBoolean = ReflectionUtil.lookupMethod(InterpreterDeoptEntryPoints.class, "entryBoolean", RistrettoDeoptimizedInterpreterFrame.class);
    private static final Method interpEntryByte = ReflectionUtil.lookupMethod(InterpreterDeoptEntryPoints.class, "entryByte", RistrettoDeoptimizedInterpreterFrame.class);
    private static final Method interpEntryShort = ReflectionUtil.lookupMethod(InterpreterDeoptEntryPoints.class, "entryShort", RistrettoDeoptimizedInterpreterFrame.class);
    private static final Method interpEntryChar = ReflectionUtil.lookupMethod(InterpreterDeoptEntryPoints.class, "entryChar", RistrettoDeoptimizedInterpreterFrame.class);

    private final RistrettoPreserveBytecodeSupport preserveBytecodeSupport = new RistrettoPreserveBytecodeSupport();

    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return SubstrateOptions.useRistretto();
    }

    @Override
    public List<Class<? extends Feature>> getRequiredFeatures() {
        return List.of(RuntimeCompilationFeature.class, CremaFeature.class);
    }

    @Override
    public void onRegistration(OnRegistrationAccess access) {
        ImageSingletons.add(RistrettoFeature.class, this);
        ImageSingletons.add(RistrettoInterpreterSupport.class, new RistrettoInterpreterSupportImpl());
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        RuntimeSupport.getRuntimeSupport().addStartupHook(new RistrettoOptionsStartupHook());
        RuntimeSupport.getRuntimeSupport().addTearDownHook(RistrettoCompilationManager.getProfileSupportTearDownHook());

        if (RistrettoOptions.useDeoptimization()) {
            RuntimeSupport.getRuntimeSupport().addStartupHook(new RistrettoCallSiteTargetAssumptionStartupHook());
            ImageSingletons.add(RistrettoDeoptimizationSupport.class, new RistrettoDeoptimizationSupport());
        }
    }

    /**
     * Preserves Ristretto directive types required at runtime.
     */
    @Override
    public void beforeAnalysis(BeforeAnalysisAccess a) {
        FeatureImpl.BeforeAnalysisAccessImpl access = (FeatureImpl.BeforeAnalysisAccessImpl) a;
        preserveBytecodeSupport.beforeAnalysis(access);
        RistrettoUtils.forcePreserveType(access.getBigBang(), RistrettoDirectives.class);
        RistrettoOptions.configureCallSiteTargetValueAssumptions();

        /*
         * The low-level Ristretto fast path reads these fields via offsets recorded in
         * InterpreterExecutionOffsets. Analysis does not necessarily observe those reads as normal
         * Java field loads, so preserve the hosted field metadata explicitly.
         */
        var metaAccess = access.getMetaAccess();
        registerFastPathField(access, metaAccess.lookupJavaType(DynamicHubCompanion.class), DYNAMIC_HUB_COMPANION_INTERPRETER_TYPE_FIELD);
        registerFastPathField(access, metaAccess.lookupJavaType(InterpreterResolvedObjectType.class), INTERPRETER_RESOLVED_OBJECT_TYPE_VTABLE_HOLDER_FIELD);
        registerFastPathField(access, metaAccess.lookupJavaType(InterpreterResolvedObjectType.VTableHolder.class), VTABLE_HOLDER_VTABLE_FIELD);
        registerFastPathField(access, metaAccess.lookupJavaType(InterpreterResolvedJavaMethod.class), INTERPRETER_RESOLVED_JAVA_METHOD_RISTRETTO_METHOD_FIELD);
        registerFastPathField(access, metaAccess.lookupJavaType(RistrettoMethod.class), RISTRETTO_METHOD_INSTALLED_CODE_FIELD);
        registerFastPathField(access, metaAccess.lookupJavaType(InstalledCode.class), INSTALLED_CODE_ENTRY_POINT_FIELD);

        if (RistrettoOptions.useDeoptimization()) {
            // OSR lowering reads these arrays through their hosted field offsets.
            AnalysisType storageType = metaAccess.lookupJavaType(InterpreterFrame.OSR_STORAGE_TYPE);
            registerFastPathField(access, storageType, "primitives");
            registerFastPathField(access, storageType, "references");
            registerFastPathField(access, storageType, "locks");

            DeoptimizationFeature.registerDeoptimizeRuntimeAsRoot(access, RistrettoFeature.class);

            access.registerAsRoot(interpEntryVoid, true, "Interpreter Entry Point For Ristretto Deopt " + RistrettoFeature.class);
            access.registerAsRoot(interpEntryInt, true, "Interpreter Entry Point For Ristretto Deopt " + RistrettoFeature.class);
            access.registerAsRoot(interpEntryLong, true, "Interpreter Entry Point For Ristretto Deopt " + RistrettoFeature.class);
            access.registerAsRoot(interpEntryFloat, true, "Interpreter Entry Point For Ristretto Deopt " + RistrettoFeature.class);
            access.registerAsRoot(interpEntryDouble, true, "Interpreter Entry Point For Ristretto Deopt " + RistrettoFeature.class);
            access.registerAsRoot(interpEntryObject, true, "Interpreter Entry Point For Ristretto Deopt " + RistrettoFeature.class);

            access.registerAsRoot(interpEntryBoolean, true, "Interpreter Entry Point For Ristretto Deopt " + RistrettoFeature.class);
            access.registerAsRoot(interpEntryByte, true, "Interpreter Entry Point For Ristretto Deopt " + RistrettoFeature.class);
            access.registerAsRoot(interpEntryShort, true, "Interpreter Entry Point For Ristretto Deopt " + RistrettoFeature.class);
            access.registerAsRoot(interpEntryChar, true, "Interpreter Entry Point For Ristretto Deopt " + RistrettoFeature.class);
        }
    }

    @Override
    public void duringAnalysis(DuringAnalysisAccess a) {
        preserveBytecodeSupport.duringAnalysis(a);
    }

    @Override
    public void afterAnalysis(AfterAnalysisAccess access) {
        preserveBytecodeSupport.afterAnalysis((FeatureImpl.AfterAnalysisAccessImpl) access);
    }

    @Override
    public void afterCompilation(AfterCompilationAccess access) {
        var accessImpl = (FeatureImpl.AfterCompilationAccessImpl) access;
        if (!InterpreterOptions.DebuggerWithInterpreter.getValue()) {
            /*
             * Crema has initialized generic field metadata before this callback. The debugger owns
             * complete pools when enabled; otherwise hydrate only types with retained method bodies
             * before checking which Ristretto selections survived final executable-callee pruning.
             */
            BuildTimeInterpreterUniverse.singleton().createConstantPoolsForMethodBodies(accessImpl.getUniverse());
        }
        preserveBytecodeSupport.afterCompilation(accessImpl);
        if (RistrettoOptions.useDeoptimization()) {
            int leaveSize = 0;
            int stubSize = 0;
            int leaveHelperSize = 0;
            int leaveHelper0Size = 0;
            int invokePreparedSize = 0;
            int transferLeafSize = 0;
            var compilations = accessImpl.getCompilations();
            var stubDataType = accessImpl.getMetaAccess().lookupJavaType(InterpreterAccessStubData.class);
            for (var compilation : compilations.entrySet()) {
                var method = compilation.getKey();
                if (compilation.getValue().result == null) {
                    continue;
                }
                int size = compilation.getValue().result.getTotalFrameSize();
                String holder = method.getDeclaringClass().toJavaName();
                if (holder.equals(InterpreterStubSection.class.getName())) {
                    if (method.getName().equals("leaveInterpreterOSR")) {
                        leaveSize = Math.max(leaveSize, size);
                    } else if (method.getName().equals("leaveInterpreterStub")) {
                        stubSize = Math.max(stubSize, size);
                    } else if (method.getName().equals("leaveInterpreter")) {
                        leaveHelperSize = Math.max(leaveHelperSize, size);
                    } else if (method.getName().equals("leaveInterpreter0")) {
                        leaveHelper0Size = Math.max(leaveHelper0Size, size);
                    } else if (method.getName().equals("invokePrepared")) {
                        invokePreparedSize = Math.max(invokePreparedSize, size);
                    }
                }
                String name = method.getName();
                boolean isStubAccessor = (name.equals("setSp") || name.equals("setStackSize")) && stubDataType.isAssignableFrom(method.getDeclaringClass());
                if (isOSRTransferLeaf(holder, name, isStubAccessor)) {
                    transferLeafSize = Math.max(transferLeafSize, size);
                }
            }
            VMError.guarantee(leaveSize > 0 && stubSize > 0, "Missing OSR transfer frame sizes");
            // The shared leave helpers and invokePrepared may each have an out-of-line frame.
            // Their leaf calls can nest two frames (for example setStackSize -> deopt-slot encoding).
            // This also covers the potentially out-of-line OSR handoff marker after the stack check.
            int transferSize = Math.addExact(Math.addExact(leaveSize, stubSize), Math.addExact(leaveHelperSize, leaveHelper0Size));
            transferSize = Math.addExact(Math.addExact(transferSize, invokePreparedSize), Math.multiplyExact(2, transferLeafSize));
            var metaAccess = accessImpl.getMetaAccess();
            var transfer = metaAccess.lookupJavaMethod(ReflectionUtil.lookupMethod(RistrettoOSRSupport.class, "transferOSR",
                            InterpreterResolvedJavaMethod.class, InterpreterFrame.class, RistrettoInstalledCode.class));
            var leaveStub = metaAccess.lookupJavaMethod(ReflectionUtil.lookupMethod(InterpreterStubSection.class, "leaveInterpreterStub",
                            CFunctionPointer.class, Pointer.class, long.class, boolean.class));
            OSRTransferStackVerifier.verify(transfer, leaveStub, transferSize, method -> {
                var compilation = compilations.get(method);
                return compilation == null ? null : compilation.result;
            });
            RistrettoDeoptimizationSupport.initializeStackSizes(transferSize);
        }
    }

    /** Potential out-of-line leaf calls after the OSR stack check on the null-argument leave path. */
    private static boolean isOSRTransferLeaf(String holder, String name, boolean isStubAccessor) {
        return (holder.equals(InterpreterFrame.class.getName()) && name.equals("markTransferredToOSR")) ||
                        (holder.equals(InterpreterResolvedJavaMethod.class.getName()) && name.equals("getPreparedSignature")) ||
                        (holder.equals(PreparedSignature.class.getName()) &&
                                        (name.equals("getArgumentTypes") || name.equals("getReturnKind") || name.equals("getStackSize"))) ||
                        isStubAccessor ||
                        (holder.equals(DeoptimizationSlotPacking.class.getName()) && name.equals("encodeVariableFrameSizeIntoDeoptSlot")) ||
                        (holder.equals(NumUtil.class.getName()) && name.equals("roundUp")) ||
                        (holder.equals(VMError.class.getName()) && name.equals("guarantee"));
    }

    private static void registerFastPathField(FeatureImpl.BeforeAnalysisAccessImpl access, AnalysisType declaringType, String fieldName) {
        access.registerAsAccessed((AnalysisField) JVMCIReflectionUtil.getUniqueDeclaredField(declaringType, fieldName),
                        "Read by the Ristretto fast path via hosted field offsets.");
    }

    @Override
    public void beforeCompilation(BeforeCompilationAccess a) {
        FeatureImpl.BeforeCompilationAccessImpl config = (FeatureImpl.BeforeCompilationAccessImpl) a;
        preserveBytecodeSupport.beforeCompilation(config);
        initializeExecutionOffsets(config);
        if (RistrettoOptions.useDeoptimization()) {
            config.registerAsImmutable(ImageSingletons.lookup(RistrettoDeoptimizationSupport.class));
            HostedMetaAccess metaAccess = config.getMetaAccess();

            RistrettoDeoptimizationSupport.initialize(
                            MethodRefSupport.createMethodPointer(metaAccess.lookupJavaMethod(interpEntryVoid)),
                            MethodRefSupport.createMethodPointer(metaAccess.lookupJavaMethod(interpEntryInt)),
                            MethodRefSupport.createMethodPointer(metaAccess.lookupJavaMethod(interpEntryLong)),
                            MethodRefSupport.createMethodPointer(metaAccess.lookupJavaMethod(interpEntryFloat)),
                            MethodRefSupport.createMethodPointer(metaAccess.lookupJavaMethod(interpEntryDouble)),
                            MethodRefSupport.createMethodPointer(metaAccess.lookupJavaMethod(interpEntryObject)),
                            MethodRefSupport.createMethodPointer(metaAccess.lookupJavaMethod(interpEntryBoolean)),
                            MethodRefSupport.createMethodPointer(metaAccess.lookupJavaMethod(interpEntryByte)),
                            MethodRefSupport.createMethodPointer(metaAccess.lookupJavaMethod(interpEntryShort)),
                            MethodRefSupport.createMethodPointer(metaAccess.lookupJavaMethod(interpEntryChar)));
        }
    }

    private static void initializeExecutionOffsets(FeatureImpl.BeforeCompilationAccessImpl access) {
        var metaAccess = access.getMetaAccess();
        var dynamicHubCompanionType = metaAccess.lookupJavaType(DynamicHubCompanion.class);
        var interpreterResolvedObjectType = metaAccess.lookupJavaType(InterpreterResolvedObjectType.class);
        var vtableHolderType = metaAccess.lookupJavaType(InterpreterResolvedObjectType.VTableHolder.class);
        var interpreterResolvedJavaMethodType = metaAccess.lookupJavaType(InterpreterResolvedJavaMethod.class);
        var ristrettoMethodType = metaAccess.lookupJavaType(RistrettoMethod.class);
        var installedCodeType = metaAccess.lookupJavaType(InstalledCode.class);

        InterpreterExecutionOffsets offsets = new InterpreterExecutionOffsets(
                        JVMCIReflectionUtil.getUniqueDeclaredField(dynamicHubCompanionType, DYNAMIC_HUB_COMPANION_INTERPRETER_TYPE_FIELD).getOffset(),
                        JVMCIReflectionUtil.getUniqueDeclaredField(interpreterResolvedObjectType, INTERPRETER_RESOLVED_OBJECT_TYPE_VTABLE_HOLDER_FIELD).getOffset(),
                        JVMCIReflectionUtil.getUniqueDeclaredField(vtableHolderType, VTABLE_HOLDER_VTABLE_FIELD).getOffset(),
                        JVMCIReflectionUtil.getUniqueDeclaredField(interpreterResolvedJavaMethodType, INTERPRETER_RESOLVED_JAVA_METHOD_RISTRETTO_METHOD_FIELD).getOffset(),
                        JVMCIReflectionUtil.getUniqueDeclaredField(ristrettoMethodType, RISTRETTO_METHOD_INSTALLED_CODE_FIELD).getOffset(),
                        JVMCIReflectionUtil.getUniqueDeclaredField(installedCodeType, INSTALLED_CODE_ENTRY_POINT_FIELD).getOffset());

        ImageSingletons.add(InterpreterExecutionOffsets.class, offsets);
        access.registerAsImmutable(offsets);
    }

    // TODO GR-71480 - invocation plugins for Ristretto
    /**
     * Registers Ristretto graph builder plugins that lower Crema interpreter operations and
     * runtime-compilation hooks.
     */
    @Override
    public void registerGraphBuilderPlugins(Providers providers, GraphBuilderConfiguration.Plugins plugins, ParsingReason reason) {
        registerRistrettoGraphBuilderPlugins(plugins);
    }

    /**
     * Installs the hosted-safe subset of Ristretto graph builder plugins into the given plugin set.
     *
     * @param plugins graph builder plugin container to mutate
     */
    public static void registerRistrettoGraphBuilderPlugins(GraphBuilderConfiguration.Plugins plugins) {
        RistrettoGraphBuilderPlugins.setHostedGraphBuilderPlugins(plugins);
    }

    @Override
    public void registerLowerings(RuntimeConfiguration runtimeConfig, OptionValues options, Providers providers,
                    Map<Class<? extends Node>, NodeLoweringProvider<?>> lowerings, boolean hosted) {
        if (!hosted) {
            lowerings.put(OSRStartNode.class, new RistrettoOSRStartLowering());
        }
    }

    public static final class RistrettoEnabled implements BooleanSupplier {
        @Override
        public boolean getAsBoolean() {
            return SubstrateOptions.useRistretto();
        }
    }
}

/** Configures CallSite target-assumption tracking after runtime options are parsed. */
final class RistrettoCallSiteTargetAssumptionStartupHook implements RuntimeSupport.Hook {
    @Override
    public void execute(boolean isFirstIsolate) {
        RuntimeCallSiteTargetSupport.setTargetAssumptionTrackingEnabled(
                        RistrettoOptions.JITUseCallSiteTargetValueAssumptions.getValue());
    }
}
