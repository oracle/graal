/*
 * Copyright (c) 2020, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.methodhandles;

import static com.oracle.svm.core.invoke.MethodHandleUtils.JLI_PACKAGE;

import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.ref.SoftReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.graalvm.collections.EconomicSet;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.hosted.RuntimeReflection;

import com.oracle.graal.pointsto.ObjectScanner;
import com.oracle.graal.pointsto.ObjectScanner.ScanReason;
import com.oracle.graal.pointsto.heap.ImageHeapScanner;
import com.oracle.graal.pointsto.meta.AnalysisMetaAccess;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.fieldvaluetransformer.FieldValueTransformerWithAvailability;
import com.oracle.svm.core.fieldvaluetransformer.NewEmptyArrayFieldValueTransformer;
import com.oracle.svm.core.hub.RuntimeClassLoading;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.invoke.MethodHandleIntrinsic;
import com.oracle.svm.hosted.FeatureImpl.AfterAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.DuringAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.DuringSetupAccessImpl;
import com.oracle.svm.hosted.imagelayer.HostedImageLayerBuildingSupport;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.dynamicaccess.JVMCIRuntimeReflection;

import jdk.graal.compiler.vmaccess.VMAccess;
import sun.invoke.util.ValueConversions;
import sun.invoke.util.Wrapper;

/**
 * Method handles are implemented in Native Image through reflection. A method handle can have one
 * of two forms:
 *
 * <ul>
 * <li>DirectMethodHandle: a method handle that is bound to an actual method. This type of handle
 * contains a MemberName field which links to the Reflection API representation of the method, and
 * is used to invoke it.
 * <li>BoundMethodHandle: a method handle that links to other method handles. It contains a
 * LambdaForm, which is a tree of method handle invocations. These invocations can take three types
 * of arguments: the arguments to the BoundMethodHandle invocation, the results of previous
 * invocations in the tree, or cached parameters stored in the BoundMethodHandle. The return value
 * of the handle is usually the result of the last invocation in the tree.
 * </ul>
 *
 * Both types of method handles are created through the API defined in the {@link java.lang.invoke}
 * package. We mostly reuse the JDK implementation for those, with some exceptions which are
 * detailed in the substitution methods in this package, notably to avoid the runtime compilation of
 * method handle trees into optimized invokers.
 *
 * Some direct method handles with particular semantics (defined in {@link MethodHandleIntrinsic})
 * are directly executed without going through the reflection API. We also substitute the native
 * calls into the JDK internals with equivalent implementations (see
 * {@code Target_java_lang_invoke_MethodHandleNatives}).
 */
@AutomaticallyRegisteredFeature
@SuppressWarnings("unused")
public class MethodHandleFeature implements InternalFeature {

    private Method memberNameIsMethod;
    private Method memberNameIsConstructor;
    private Method memberNameIsField;
    private Method memberNameGetMethodType;
    private Field typedAccessors;
    private Field typedCollectors;

    /**
     * A new {@link MethodType} interning table which contains only objects that are already part of
     * the image. We cannot replace it with an empty table like we do for other caches because the
     * method handle code uses reference comparisons on {@link MethodType} objects and assumes that
     * unidentical objects are not equal. This breaks if an object is created at runtime because an
     * equivalent image heap object is not part of the table and subsequently fails a comparison.
     * In layered builds, this table is created only in the application layer, where MethodType's
     * static fields are installed. It includes persisted MethodTypes from prior layers as well as
     * objects reached during the current analysis.
     */
    private Object runtimeMethodTypeInternTable;
    private Method referencedKeySetAdd;
    private Method referencedKeySetClear;

    /**
     * All method types that belong into {@link #runtimeMethodTypeInternTable}. They are collected by
     * parallel threads, while the layout of the table depends on the insertion order.
     */
    private final Set<MethodType> heapMethodTypes = ConcurrentHashMap.newKeySet();
    private int numInternedHeapMethodTypes;

    private final Object heapSpeciesDataLock = new Object();
    private EconomicSet<Object> heapSpeciesData = EconomicSet.create();

    @Override
    public void duringSetup(DuringSetupAccess access) {
        Class<?> memberNameClass = ReflectionUtil.lookupClass("java.lang.invoke.MemberName");
        memberNameIsMethod = ReflectionUtil.lookupMethod(memberNameClass, "isMethod");
        memberNameIsConstructor = ReflectionUtil.lookupMethod(memberNameClass, "isConstructor");
        memberNameIsField = ReflectionUtil.lookupMethod(memberNameClass, "isField");
        memberNameGetMethodType = ReflectionUtil.lookupMethod(memberNameClass, "getMethodType");

        Class<?> arrayAccessorClass = ReflectionUtil.lookupClass("java.lang.invoke.MethodHandleImpl$ArrayAccessor");
        typedAccessors = ReflectionUtil.lookupField(arrayAccessorClass, "TYPED_ACCESSORS");
        Class<?> makersClass = ReflectionUtil.lookupClass("java.lang.invoke.MethodHandleImpl$Makers");
        typedCollectors = ReflectionUtil.lookupField(makersClass, "TYPED_COLLECTORS");

        var accessImpl = (DuringSetupAccessImpl) access;
        if (ImageLayerBuildingSupport.lastImageBuild()) {
            Class<?> referencedKeySetClass = ReflectionUtil.lookupClass("jdk.internal.util.ReferencedKeySet");
            // The following call must match the static initializer of MethodType#internTable.
            Method create = ReflectionUtil.lookupMethod(referencedKeySetClass, "create", boolean.class, Supplier.class);
            runtimeMethodTypeInternTable = ReflectionUtil.invokeMethod(create, null,
                            /* isSoft */ false, (Supplier<Object>) () -> new ConcurrentHashMap<>(512));
            referencedKeySetAdd = ReflectionUtil.lookupMethod(referencedKeySetClass, "add", Object.class);
            referencedKeySetClear = ReflectionUtil.lookupMethod(referencedKeySetClass, "clear");
            accessImpl.registerObjectReachabilityHandler(this::registerHeapMethodType, MethodType.class);
        }

        MethodHandleInvokerRenamingSubstitutionProcessor substitutionProcessor = new MethodHandleInvokerRenamingSubstitutionProcessor(accessImpl.getBigBang());
        ImageSingletons.add(MethodHandleInvokerRenamingSubstitutionProcessor.class, substitutionProcessor);
        accessImpl.registerSubstitutionProcessor(substitutionProcessor);

        accessImpl.registerObjectReachabilityHandler(member -> registerHeapMemberName((Member) member), memberNameClass);
        Class<?> speciesDataClass = ReflectionUtil.lookupClass("java.lang.invoke.BoundMethodHandle$SpeciesData");
        accessImpl.registerObjectReachabilityHandler(this::registerHeapSpeciesData, speciesDataClass);
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess a) {
        var access = (BeforeAnalysisAccessImpl) a;

        eagerlyInitializeMHImplFunctions();
        eagerlyInitializeMHImplConstantHandles();
        eagerlyInitializeInvokersFunctions();
        eagerlyInitializeValueConversionsCaches();
        eagerlyInitializeCallSite();
        eagerlyInitializeLazyInitializingVarHandle();

        access.registerSubtypeReachabilityHandler(MethodHandleFeature::registerVarHandleMethodsForReflection, VarHandle.class);
        access.registerSubtypeReachabilityHandler(MethodHandleFeature::scanBoundMethodHandle, ReflectionUtil.lookupClass("java.lang.invoke.BoundMethodHandle"));

        AnalysisMetaAccess metaAccess = access.getMetaAccess();
        ImageHeapScanner heapScanner = access.getUniverse().getHeapScanner();
        var hostedValuesProvider = access.getUniverse().getHostedValuesProvider();

        access.registerFieldValueTransformer(
                        ReflectionUtil.lookupField(ReflectionUtil.lookupClass("java.lang.invoke.ClassSpecializer"), "cache"),
                        new FieldValueTransformerWithAvailability() {
                            // JVMCI migration blocked by GR-72590: Migrate MethodHandleFeature to
                            // terminus
                            private static final Class<?> SPECIES_DATA_CLASS = ReflectionUtil.lookupClass("java.lang.invoke.ClassSpecializer$SpeciesData");

                            /*
                             * The value of the ClassSpecializer.cache is not seen by the analysis
                             * because the transformer declares the AfterAnalysis availability. This
                             * is unsafe, and it relies on the fact that the underlying data
                             * structure, a ConcurrentHashMap, was already seen by the analysis from
                             * other uses, and that the analysis already has a full view of its type
                             * structure. GR-46027 will implement a safe solution.
                             */
                            @Override
                            public boolean isAvailable() {
                                return BuildPhaseProvider.isHostedUniverseBuilt();
                            }

                            @Override
                            @SuppressWarnings("unchecked")
                            public Object transform(Object receiver, Object originalValue) {
                                ConcurrentHashMap<Object, Object> originalMap = (ConcurrentHashMap<Object, Object>) originalValue;
                                EconomicSet<Object> reachableSpeciesData = takeReachableSpeciesData();
                                ConcurrentHashMap<Object, Object> filteredMap = new ConcurrentHashMap<>();
                                originalMap.forEach((key, speciesData) -> {
                                    if (reachableSpeciesData.contains(speciesData)) {
                                        filteredMap.put(key, speciesData);
                                    }
                                });
                                return filteredMap;
                            }
                        });
        access.registerFieldValueTransformer(
                        JVMCIReflectionUtil.getUniqueDeclaredField(access.findTypeByName("java.lang.invoke.DirectMethodHandle").unwrapTowardsOriginalType(), "ACCESSOR_FORMS"),
                        NewEmptyArrayFieldValueTransformer.INSTANCE);
        if (ImageLayerBuildingSupport.lastImageBuild()) {
            access.registerFieldValueTransformer(
                            ReflectionUtil.lookupField(ReflectionUtil.lookupClass("java.lang.invoke.MethodType"), "internTable"),
                            (receiver, originalValue) -> runtimeMethodTypeInternTable);
            if (ImageLayerBuildingSupport.buildingApplicationLayer()) {
                /*
                 * Shared layer code can use MethodTypes that are never visited by this layer's
                 * reachability callbacks. Keep them in the runtime intern table so that runtime
                 * lookups return the same objects as those embedded in shared layer code.
                 */
                HostedImageLayerBuildingSupport.singleton().getLoader().forEachPersistedMethodType(this::registerHeapMethodType);
            }
        }

        // We initialize most of method-handle-related classes eagerly.
        access.allowStableFieldFoldingBeforeAnalysis(access.findField("java.lang.invoke.MethodHandleImpl", "ARRAYS"));
        access.allowStableFieldFoldingBeforeAnalysis(access.findField("java.lang.invoke.ClassSpecializer$SpeciesData", "factories"));
        access.allowStableFieldFoldingBeforeAnalysis(access.findField("java.lang.invoke.ClassSpecializer$SpeciesData", "nominalGetters"));
        access.allowStableFieldFoldingBeforeAnalysis(access.findField("java.lang.invoke.MethodType", "form"));
        access.allowStableFieldFoldingBeforeAnalysis(access.findField("java.lang.invoke.SimpleMethodHandle", "BMH_SPECIES"));
        access.allowStableFieldFoldingBeforeAnalysis(access.findField("jdk.internal.reflect.ReflectionFactory", "config"));

        FieldValueTransformerWithAvailability methodHandleArrayTransformer = new FieldValueTransformerWithAvailability() {
            // JVMCI migration blocked by GR-72590: Migrate MethodHandleFeature to terminus
            @Override
            public boolean isAvailable() {
                return BuildPhaseProvider.isHostedUniverseBuilt();
            }

            @Override
            @SuppressWarnings("unchecked")
            public Object transform(Object receiver, Object originalValue) {
                MethodHandle[] originalArray = (MethodHandle[]) originalValue;
                MethodHandle[] filteredArray = new MethodHandle[originalArray.length];
                for (int i = 0; i < originalArray.length; i++) {
                    MethodHandle handle = originalArray[i];
                    if (handle != null && heapScanner.isObjectReachable(hostedValuesProvider.forObject(handle))) {
                        filteredArray[i] = handle;
                    }
                }
                return filteredArray;
            }
        };

        /*
         * SpeciesData.transformHelpers and MethodHandleImpl.ARRAYS are lazily initialized caches of
         * MethodHandle objects. We do not want to make a MethodHandle reachable just because the
         * image builder initialized a cache, so we filter out unreachable objects. This also solves
         * the problem when late image heap re-scanning after static analysis would see a method
         * handle that was not yet cached during static analysis, in which case image building would
         * fail because new types would be made reachable after analysis.
         */
        access.registerFieldValueTransformer(ReflectionUtil.lookupField(ReflectionUtil.lookupClass("java.lang.invoke.ClassSpecializer$SpeciesData"), "transformHelpers"), methodHandleArrayTransformer);
        access.registerFieldValueTransformer(ReflectionUtil.lookupField(ReflectionUtil.lookupClass("java.lang.invoke.MethodHandleImpl"), "ARRAYS"), methodHandleArrayTransformer);

        /*
         * StringConcatFactory$InlineHiddenClassStrategy was added in JDK 24, as well as its CACHE
         * field, so there is no need to filter for previous JDK versions.
         */
        Class<?> referencedKeyMapClazz = ReflectionUtil.lookupClass("jdk.internal.util.ReferencedKeyMap");
        Method createMethod = ReflectionUtil.lookupMethod(referencedKeyMapClazz, "create", boolean.class, Supplier.class);
        Method concurrentHashMapSupplierMethod = ReflectionUtil.lookupMethod(referencedKeyMapClazz, "concurrentHashMapSupplier");
        Class<?> methodHandlePair = ReflectionUtil.lookupClass("java.lang.invoke.StringConcatFactory$InlineHiddenClassStrategy$MethodHandlePair");
        Method constructorGetter = ReflectionUtil.lookupMethod(methodHandlePair, "constructor");
        Method concatenatorGetter = ReflectionUtil.lookupMethod(methodHandlePair, "concatenator");

        /*
         * StringConcatFactory$InlineHiddenClassStrategy.CACHE is a cache like
         * SpeciesData.transformHelpers, so it needs a similar transformation for the same reasons.
         */
        access.registerFieldValueTransformer(
                        ReflectionUtil.lookupField(ReflectionUtil.lookupClass("java.lang.invoke.StringConcatFactory$InlineHiddenClassStrategy"), "CACHE"),
                        new FieldValueTransformerWithAvailability() {
                            // JVMCI migration blocked by GR-72590: Migrate MethodHandleFeature to
                            // terminus
                            @Override
                            public boolean isAvailable() {
                                return BuildPhaseProvider.isHostedUniverseBuilt();
                            }

                            @Override
                            @SuppressWarnings("unchecked")
                            public Object transform(Object receiver, Object originalValue) {
                                Map<Object, SoftReference<Object>> cache = (Map<Object, SoftReference<Object>>) originalValue;
                                Map<Object, Object> result = ReflectionUtil.invokeMethod(createMethod, null, true, ReflectionUtil.invokeMethod(concurrentHashMapSupplierMethod, null));

                                for (var entry : cache.entrySet()) {
                                    SoftReference<Object> value = entry.getValue();
                                    Object object = value.get();
                                    if (object != null) {
                                        MethodHandle constructor = ReflectionUtil.invokeMethod(constructorGetter, object);
                                        MethodHandle concatenator = ReflectionUtil.invokeMethod(concatenatorGetter, object);
                                        if (constructor != null && concatenator != null && heapScanner.isObjectReachable(hostedValuesProvider.forObject(constructor)) &&
                                                        heapScanner.isObjectReachable(hostedValuesProvider.forObject(concatenator))) {
                                            result.put(entry.getKey(), value);
                                        }
                                    }
                                }

                                return result;
                            }
                        });

        /*
         * Retrieve all six basic types from the java.lang.invoke.LambdaForm$BasicType class (void,
         * int, long, float, double, Object) and invoke the
         * java.lang.invoke.LambdaForm.createFormsFor method to ensure that the analysis tracks
         * these types. This addresses an issue that arises when these types are created after
         * analysis as a side effect of using reflection in the image builder (for example in a
         * method Feature.beforeCompilation()), thereby registering new elements into the image heap
         * (elements that were not tracked in the analysis).
         */
        Class<?> lambdaFormClass = ReflectionUtil.lookupClass("java.lang.invoke.LambdaForm");
        Class<?> basicTypeClass = ReflectionUtil.lookupClass("java.lang.invoke.LambdaForm$BasicType");
        Method createFormsForMethod = ReflectionUtil.lookupMethod(lambdaFormClass, "createIdentityForm", basicTypeClass);
        try {
            for (Object type : (Object[]) ReflectionUtil.readStaticField(basicTypeClass, "ALL_TYPES")) {
                createFormsForMethod.invoke(null, type);
            }
        } catch (ReflectiveOperationException e) {
            VMError.shouldNotReachHere("Can not invoke createFormsForm method to register base types from the java.lang.invoke.LambdaForm$BasicType class.");
        }

        /*
         * Allocating PerfCounter objects at run-time is not supported. For more details see the
         * Target_jdk_internal_perf_PerfCounter substitutions. Here we ensure that the @Stable field
         * java.lang.invoke.LambdaForm.LF_FAILED is initialized and is allowed to be folded before
         * analysis to eliminate any code paths that would try initializing it.
         */
        Method failedCompilationCounterMethod = ReflectionUtil.lookupMethod(lambdaFormClass, "failedCompilationCounter");
        ReflectionUtil.invokeMethod(failedCompilationCounterMethod, null);
        access.allowStableFieldFoldingBeforeAnalysis(access.findField(lambdaFormClass, "LF_FAILED"));

        // The following call sites produce side effects by generating BoundMethodHandle
        // species, which are subsequently referenced by java.lang.invoke.LambdaForm$Holder.
        MethodHandles.constant(long.class, 0L);
        MethodHandles.constant(float.class, 0.0f);

        if (RuntimeClassLoading.isSupported()) {
            /*
             * When crema is enabled, the standard, class-generating, method handle code paths are
             * used. This requires some methods to always be available to be called by such
             * generated code.
             */
            // MethodHandles.classData(Class)
            AnalysisType methodHandlesType = metaAccess.lookupJavaType(MethodHandles.class);
            AnalysisMethod classDataMethod = (AnalysisMethod) JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, methodHandlesType, "classData", Class.class);
            access.registerAsRoot(classDataMethod, true, "This can be accessed by generated code when crema is enabled");

            // BoundMethodHandle(MethodType, LambdaForm)
            VMAccess vmAccess = GuestAccess.get();
            AnalysisType boundMHType = metaAccess.getUniverse().lookup(vmAccess.lookupBootClassLoaderType("java.lang.invoke.BoundMethodHandle"));
            AnalysisType methodTypeType = metaAccess.getUniverse().lookup(vmAccess.lookupBootClassLoaderType("java.lang.invoke.MethodType"));
            AnalysisType lambdaFormType = metaAccess.getUniverse().lookup(vmAccess.lookupBootClassLoaderType("java.lang.invoke.LambdaForm"));
            AnalysisMethod bmhCtor = (AnalysisMethod) JVMCIReflectionUtil.getDeclaredConstructor(boundMHType, methodTypeType, lambdaFormType);
            access.registerAsRoot(bmhCtor, true, "This can be accessed by generated code when crema is enabled");

            // DirectMethodHandle$Holder helpers
            for (Method method : ReflectionUtil.lookupClass("java.lang.invoke.DirectMethodHandle$Holder").getDeclaredMethods()) {
                access.registerAsRoot(method, true, "This can be accessed by generated code when crema is enabled");
            }
        }
    }

    private static void eagerlyInitializeMHImplFunctions() {
        var methodHandleImplClass = ReflectionUtil.lookupClass("java.lang.invoke.MethodHandleImpl");
        int count = ((Object[]) ReflectionUtil.readStaticField(methodHandleImplClass, "NFS")).length;
        var getFunctionMethod = ReflectionUtil.lookupMethod(methodHandleImplClass, "getFunction", byte.class);
        for (int i = 0; i < count; i++) {
            ReflectionUtil.invokeMethod(getFunctionMethod, null, (byte) i);
        }
    }

    private static void eagerlyInitializeMHImplConstantHandles() {
        var methodHandleImplClass = ReflectionUtil.lookupClass("java.lang.invoke.MethodHandleImpl");
        int count = ((Object[]) ReflectionUtil.readStaticField(methodHandleImplClass, "HANDLES")).length;
        var getConstantHandleMethod = ReflectionUtil.lookupMethod(methodHandleImplClass, "getConstantHandle", int.class);
        for (int i = 0; i < count; i++) {
            ReflectionUtil.invokeMethod(getConstantHandleMethod, null, i);
        }
    }

    private static void eagerlyInitializeInvokersFunctions() {
        var invokerksClass = ReflectionUtil.lookupClass("java.lang.invoke.Invokers");
        int count = ((Object[]) ReflectionUtil.readStaticField(invokerksClass, "NFS")).length;
        var getFunctionMethod = ReflectionUtil.lookupMethod(invokerksClass, "getFunction", byte.class);
        for (int i = 0; i < count; i++) {
            ReflectionUtil.invokeMethod(getFunctionMethod, null, (byte) i);
        }
    }

    /**
     * Eagerly initialize method handle caches in {@link ValueConversions} so that 1) we avoid
     * reflection registration for conversion methods, and 2) the static analysis already sees a
     * consistent snapshot that does not change after analysis when the JDK needs more conversions.
     */
    private static void eagerlyInitializeValueConversionsCaches() {
        ValueConversions.ignore();

        for (Wrapper src : Wrapper.values()) {
            if (src != Wrapper.VOID && src.primitiveType().isPrimitive()) {
                ValueConversions.boxExact(src);

                ValueConversions.unboxExact(src, false);
                ValueConversions.unboxExact(src, true);
                ValueConversions.unboxWiden(src);
                ValueConversions.unboxCast(src);
            }

            for (Wrapper dst : Wrapper.values()) {
                if (src != Wrapper.VOID && dst != Wrapper.VOID && (src == dst || (src.primitiveType().isPrimitive() && dst.primitiveType().isPrimitive()))) {
                    ValueConversions.convertPrimitive(src, dst);
                }
            }
        }
    }

    private static void eagerlyInitializeCallSite() {
        ReflectionUtil.invokeMethod(ReflectionUtil.lookupMethod(CallSite.class, "getTargetHandle"), null);
        ReflectionUtil.invokeMethod(ReflectionUtil.lookupMethod(CallSite.class, "uninitializedCallSiteHandle"), null);
    }

    /**
     * Eagerly initializes a JDK method-handle cache that would otherwise trigger reflection
     * registration after analysis.
     */
    private static void eagerlyInitializeLazyInitializingVarHandle() {
        Class<?> lazyInitializingVarHandleClass = ReflectionUtil.lookupClass(true, "java.lang.invoke.LazyInitializingVarHandle");
        if (lazyInitializingVarHandleClass != null) {
            ReflectionUtil.invokeMethod(ReflectionUtil.lookupMethod(lazyInitializingVarHandleClass, "ensureInitializedMh"), null);
        }
    }

    private static void registerVarHandleMethodsForReflection(FeatureAccess access, Class<?> subtype) {
        if (subtype.getPackage().getName().equals(JLI_PACKAGE) && subtype != VarHandle.class) {
            JVMCIRuntimeReflection.register(((DuringAnalysisAccessImpl) access).getMetaAccess().lookupJavaType(subtype).getDeclaredMethods(false));
        }
    }

    public void registerHeapMethodType(MethodType methodType) {
        assert ImageLayerBuildingSupport.lastImageBuild();
        heapMethodTypes.add(methodType);
    }

    /**
     * Fills {@link #runtimeMethodTypeInternTable} with all method types found so far, in an order
     * that does not depend on when they were found.
     *
     * @return false if there are no new method types since the last call.
     */
    private boolean updateRuntimeMethodTypeInternTable(AnalysisMetaAccess metaAccess) {
        List<MethodType> methodTypes = new ArrayList<>(heapMethodTypes);
        if (methodTypes.size() == numInternedHeapMethodTypes) {
            return false;
        }
        numInternedHeapMethodTypes = methodTypes.size();
        /* Use the type names of the analysis, which are stable for classes generated at build time. */
        Function<Class<?>, String> typeName = type -> metaAccess.lookupJavaType(type).toJavaName();
        Map<MethodType, String> names = new HashMap<>();
        for (MethodType methodType : methodTypes) {
            names.put(methodType, methodType.parameterList().stream().map(typeName).collect(Collectors.joining(",", "(", ")" + typeName.apply(methodType.returnType()))));
        }
        methodTypes.sort(Comparator.comparing(names::get));
        try {
            referencedKeySetClear.invoke(runtimeMethodTypeInternTable);
            for (MethodType methodType : methodTypes) {
                referencedKeySetAdd.invoke(runtimeMethodTypeInternTable, methodType);
            }
        } catch (ReflectiveOperationException e) {
            throw VMError.shouldNotReachHere(e);
        }
        return true;
    }

    public void registerHeapMemberName(Member memberName) {
        /*
         * We used to register only MemberName instances which are reachable from MethodHandle
         * objects, but code optimizations can eliminate a MethodHandle object which might never
         * become reachable otherwise and leave a MemberName object behind which is still used for a
         * call or field access. Therefore, we register all MemberName instances in the image heap,
         * which should only come into existence via MethodHandle objects, in any case.
         */
        try {
            Class<?> declaringClass = memberName.getDeclaringClass();
            boolean isMethod = (boolean) memberNameIsMethod.invoke(memberName);
            boolean isConstructor = (boolean) memberNameIsConstructor.invoke(memberName);
            boolean isField = (boolean) memberNameIsField.invoke(memberName);
            String name = (isMethod || isField) ? memberName.getName() : null;
            Class<?>[] paramTypes = null;
            if (isMethod || isConstructor) {
                MethodType methodType = (MethodType) memberNameGetMethodType.invoke(memberName);
                paramTypes = methodType.parameterArray();
            }
            if (isMethod) {
                RuntimeReflection.register(declaringClass.getDeclaredMethod(name, paramTypes));
            } else if (isConstructor) {
                RuntimeReflection.register(declaringClass.getDeclaredConstructor(paramTypes));
            } else if (isField) {
                RuntimeReflection.register(declaringClass.getDeclaredField(name));
            }
        } catch (NoSuchMethodException | NoSuchFieldException e) {
            /* Internal, malformed or illegal member name, we do not need to register it */
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw VMError.shouldNotReachHere(e);
        }
    }

    public void registerHeapSpeciesData(Object speciesData) {
        synchronized (heapSpeciesDataLock) {
            VMError.guarantee(heapSpeciesData != null, "The collected SpeciesData objects have already been processed.");
            heapSpeciesData.add(speciesData);
        }
    }

    private EconomicSet<Object> takeReachableSpeciesData() {
        synchronized (heapSpeciesDataLock) {
            VMError.guarantee(heapSpeciesData != null, "The collected SpeciesData objects have already been processed.");
            EconomicSet<Object> result = heapSpeciesData;
            /*
             * No uses of heapSpeciesData should be needed after this point. Setting it to null while
             * holding the lock prevents concurrent object-reachable callbacks from silently adding
             * SpeciesData objects after filtering has started.
             */
            heapSpeciesData = null;
            return result;
        }
    }

    @Override
    public void duringAnalysis(DuringAnalysisAccess a) {
        DuringAnalysisAccessImpl access = (DuringAnalysisAccessImpl) a;
        int numTypes = access.getUniverse().getTypes().size();
        ScanReason reason = new ObjectScanner.OtherReason("Manual rescan triggered during analysis from " + MethodHandleFeature.class);
        access.rescanRoot(typedAccessors, reason);
        access.rescanRoot(typedCollectors, reason);
        if (ImageLayerBuildingSupport.lastImageBuild()) {
            updateRuntimeMethodTypeInternTable(access.getMetaAccess());
            access.rescanObject(runtimeMethodTypeInternTable, reason);
        }
        if (numTypes != access.getUniverse().getTypes().size()) {
            access.requireAnalysisIteration();
        }
    }

    private static void scanBoundMethodHandle(DuringAnalysisAccess a, Class<?> bmhSubtype) {
        /* Allow access to species class args at runtime */
        for (Field field : bmhSubtype.getDeclaredFields()) {
            if (field.getName().startsWith("arg")) {
                RuntimeReflection.register(field);
                if (!field.getType().isPrimitive()) {
                    field.setAccessible(true);
                }
            }
        }

        DuringAnalysisAccessImpl access = (DuringAnalysisAccessImpl) a;
        access.getBigBang().postTask(unused -> {
            Field bmhSpeciesField = ReflectionUtil.lookupField(true, bmhSubtype, "BMH_SPECIES");
            if (bmhSpeciesField != null) {
                if (RuntimeClassLoading.isSupported()) {
                    /*
                     * When crema is enabled, the method handle code will read this field
                     * "reflectively" through a member name. It is not enough to preserve
                     * java.lang.invoke since the BoundMethodHandle subclasses can be dynamically
                     * generated at build time.
                     */
                    access.registerAsAccessed(bmhSpeciesField);
                }
                access.rescanRoot(bmhSpeciesField, new ObjectScanner.OtherReason("Manual rescan triggered from a subtype reachability handler in " + MethodHandleFeature.class));
            }
        });

        if (!access.getBigBang().executorIsStarted()) {
            access.requireAnalysisIteration();
        }
    }

    @Override
    public void afterAnalysis(AfterAnalysisAccess a) {
        assert MethodHandleInvokerRenamingSubstitutionProcessor.singleton().checkAllTypeNames();
        AfterAnalysisAccessImpl access = (AfterAnalysisAccessImpl) a;
        if (ImageLayerBuildingSupport.lastImageBuild() && updateRuntimeMethodTypeInternTable(access.getMetaAccess())) {
            /* The heap verification at the end of the analysis can still find new method types. */
            access.rescanObject(runtimeMethodTypeInternTable, new ObjectScanner.OtherReason("Manual rescan triggered after analysis from " + MethodHandleFeature.class));
        }
    }
}
