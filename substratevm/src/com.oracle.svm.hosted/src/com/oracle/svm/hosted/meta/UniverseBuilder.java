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
package com.oracle.svm.hosted.meta;

import com.oracle.svm.core.config.ObjectLayoutCompilerSupport;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.LayoutEncoding;
import com.oracle.svm.hosted.ExcludeFromReferenceMapGuestValue;
import com.oracle.svm.hosted.ContendedGuestValue;
import java.io.Serializable;
import java.lang.reflect.Modifier;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinTask;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.EconomicSet;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.c.function.CEntryPointLiteral;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.word.impl.Word;

import com.oracle.graal.pointsto.BigBang;
import com.oracle.graal.pointsto.ObjectScanner.OtherReason;
import com.oracle.graal.pointsto.ObjectScanner.ScanReason;
import com.oracle.graal.pointsto.constraints.UnsupportedFeatures;
import com.oracle.graal.pointsto.infrastructure.ResolvedSignature;
import com.oracle.graal.pointsto.infrastructure.WrappedConstantPool;
import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.graal.pointsto.meta.AnalysisMetaAccess;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.graal.pointsto.meta.AnalysisUniverse;
import com.oracle.graal.pointsto.meta.BaseLayerMethod;
import com.oracle.graal.pointsto.meta.BaseLayerType;
import com.oracle.graal.pointsto.results.StrengthenGraphs;
import com.oracle.svm.guest.staging.c.function.FunctionPointerHolder;
import com.oracle.svm.core.MethodRefHolder;
import com.oracle.svm.core.StaticFieldsSupport;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.c.BoxedRelocatedPointer;
import com.oracle.svm.guest.staging.c.function.CFunctionOptions;
import com.oracle.svm.guest.staging.core.classinitialization.ClassInitializationInfo;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.core.heap.FillerArray;
import com.oracle.svm.core.heap.FillerObject;
import com.oracle.svm.guest.staging.core.heap.Heap;
import com.oracle.svm.core.heap.InstanceReferenceMapEncoder;
import com.oracle.svm.core.heap.ReferenceMapEncoder;
import com.oracle.svm.core.heap.SmallestPossibleObject;
import com.oracle.svm.core.heap.StoredContinuation;
import com.oracle.svm.core.heap.SubstrateReferenceMap;
import com.oracle.svm.guest.staging.hub.DynamicHubSupport;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.core.imagelayer.DynamicImageLayerInfo;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.guest.staging.meta.MethodRef;
import com.oracle.svm.core.reflect.SubstrateConstructorAccessor;
import com.oracle.svm.core.reflect.SubstrateMethodAccessor;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.hosted.DeadlockWatchdog;
import com.oracle.svm.hosted.HostedConfiguration;
import com.oracle.svm.hosted.NativeImageOptions;
import com.oracle.svm.hosted.OpenTypeWorldSupport;
import com.oracle.svm.hosted.annotation.CustomSubstitutionMethod;
import com.oracle.svm.hosted.classinitialization.ClassInitializationSupport;
import com.oracle.svm.hosted.config.DynamicHubLayout;
import com.oracle.svm.hosted.config.HybridLayout;
import com.oracle.svm.hosted.heap.PodSupport;
import com.oracle.svm.hosted.imagelayer.HostedDynamicLayerInfo;
import com.oracle.svm.hosted.imagelayer.HostedImageLayerBuildingSupport;
import com.oracle.svm.hosted.imagelayer.LayeredStaticFieldSupport;
import com.oracle.svm.hosted.substitute.AnnotationSubstitutionProcessor;
import com.oracle.svm.hosted.substitute.DeletedMethod;
import com.oracle.svm.common.meta.MethodVariant;
import com.oracle.svm.shared.singletons.MultiLayeredImageSingleton;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.GuestAnnotationAccess;

import jdk.graal.compiler.core.common.NumUtil;
import jdk.graal.compiler.debug.Assertions;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.debug.Indent;
import jdk.internal.vm.annotation.Contended;
import jdk.vm.ci.meta.ConstantPool;
import jdk.vm.ci.meta.ExceptionHandler;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.UnresolvedJavaType;

public class UniverseBuilder {
    @Platforms(Platform.HOSTED_ONLY.class) //
    private static final MethodRef[] EMPTY_VTABLE = new MethodRef[0];

    private final AnalysisUniverse aUniverse;
    private final AnalysisMetaAccess aMetaAccess;
    private final HostedUniverse hUniverse;
    private final HostedMetaAccess hMetaAccess;
    private StrengthenGraphs strengthenGraphs;
    private final UnsupportedFeatures unsupportedFeatures;

    public UniverseBuilder(AnalysisUniverse aUniverse, AnalysisMetaAccess aMetaAccess, HostedUniverse hUniverse, HostedMetaAccess hMetaAccess,
                    StrengthenGraphs strengthenGraphs, UnsupportedFeatures unsupportedFeatures) {
        this.aUniverse = aUniverse;
        this.aMetaAccess = aMetaAccess;
        this.hUniverse = hUniverse;
        this.hMetaAccess = hMetaAccess;
        this.strengthenGraphs = strengthenGraphs;
        this.unsupportedFeatures = unsupportedFeatures;
    }

    /**
     * This step is single threaded, i.e., all the maps are modified only by a single thread, so no
     * synchronization is necessary. Accesses (the lookup methods) are multi-threaded.
     */
    public void build(DebugContext debug) {
        aUniverse.seal();
        DeadlockWatchdog.singleton().recordActivity();

        try (Indent _ = debug.logAndIndent("build universe")) {
            for (AnalysisType aType : aUniverse.getTypes()) {
                makeType(aType);
            }
            for (AnalysisType aType : aUniverse.getTypes()) {
                checkHierarchyForTypeReachedConstraints(aType);
            }
            for (AnalysisField aField : aUniverse.getFields()) {
                makeField(aField);
            }
            for (AnalysisMethod aMethod : aUniverse.getMethods()) {
                assert aMethod.isOriginalMethod();
                Collection<MethodVariant> allMethods = aMethod.getAllMethodVariants();
                HostedMethod origHMethod = null;
                if (allMethods.size() == 1) {
                    origHMethod = makeMethod(aMethod);
                } else {
                    ConcurrentHashMap<MethodVariant.MethodVariantKey, MethodVariant> methodVariantsMap = new ConcurrentHashMap<>();
                    for (MethodVariant method : aMethod.getAllMethodVariants()) {
                        HostedMethod hMethod = makeMethod((AnalysisMethod) method);
                        hMethod.setMethodVariantsMap(methodVariantsMap);
                        MethodVariant previous = methodVariantsMap.put(hMethod.getMethodVariantKey(), hMethod);
                        assert previous == null : "Overwriting method variant key";
                        if (method.equals(aMethod)) {
                            origHMethod = hMethod;
                        }
                    }
                }
                assert origHMethod != null;
                HostedMethod previous = hUniverse.methods.put(aMethod, origHMethod);
                assert previous == null : "Overwriting analysis key";
            }

            // see com.oracle.svm.jvmci.shared.meta.SharedMethod#getIndirectCallTarget for more information
            if (!SubstrateOptions.useClosedTypeWorldHubLayout()) {
                OpenTypeWorldSupport.singleton().computeIndirectCallTargets(hUniverse, hUniverse.methods);
            } else {
                hUniverse.methods.forEach((aMethod, hMethod) -> {
                    assert aMethod.isOriginalMethod();
                    hMethod.setIndirectCallTarget(hMethod);
                });
            }

            DeadlockWatchdog.singleton().recordActivity();
            HostedConfiguration.initializeDynamicHubLayout(hMetaAccess);

            Collection<HostedType> allTypes = hUniverse.types.values();
            HostedType objectType = hUniverse.objectType();
            HostedType cloneableType = hUniverse.types.get(aMetaAccess.lookupJavaType(Cloneable.class));
            HostedType serializableType = hUniverse.types.get(aMetaAccess.lookupJavaType(Serializable.class));
            int numTypeCheckSlots = TypeCheckBuilder.buildTypeMetadata(hUniverse, allTypes, objectType, cloneableType, serializableType);

            collectDeclaredMethods();
            collectMonitorFieldInfo(aUniverse.getBigbang());

            ForkJoinTask<?> profilingInformationBuildTask = ForkJoinTask.adapt(this::buildProfilingInformation).fork();

            layoutInstanceFields(numTypeCheckSlots);
            layoutStaticFields();

            collectMethodImplementations();
            VTableBuilder.buildTables(hUniverse, hMetaAccess);
            buildHubs();

            hUniverse.orderedMethods = new ArrayList<>(hUniverse.methods.values());
            Collections.sort(hUniverse.orderedMethods, HostedUniverse.METHOD_COMPARATOR);
            hUniverse.orderedFields = new ArrayList<>(hUniverse.fields.values());
            Collections.sort(hUniverse.orderedFields, HostedUniverse.FIELD_COMPARATOR_RELAXED);
            profilingInformationBuildTask.join();
        }
    }

    private HostedType lookupType(AnalysisType aType) {
        return Objects.requireNonNull(hUniverse.types.get(aType));
    }

    private HostedType makeType(AnalysisType aType) {
        if (aType == null) {
            return null;
        }

        HostedType hType = hUniverse.types.get(aType);
        if (hType != null) {
            return hType;
        }

        String typeName = aType.getName();

        assert ImageInfo.inImageBuildtimeCode() || !typeName.contains("/hotspot/") || typeName.contains("/jtt/hotspot/") || typeName.contains("/hotspot/shared/") : "HotSpot object in image " +
                        typeName;
        assert !typeName.contains("/analysis/meta/") : "Analysis meta object in image " + typeName;
        assert !typeName.contains("/hosted/meta/") : "Hosted meta object in image " + typeName;

        AnalysisType[] aInterfaces = aType.getInterfaces();
        HostedInterface[] sInterfaces = aInterfaces.length == 0 ? HostedInterface.EMPTY_ARRAY : new HostedInterface[aInterfaces.length];
        for (int i = 0; i < aInterfaces.length; i++) {
            sInterfaces[i] = (HostedInterface) makeType(aInterfaces[i]);
        }

        JavaKind kind = aType.getJavaKind();
        JavaKind storageKind = aType.getStorageKind();

        if (aType.getJavaKind() != JavaKind.Object) {
            assert !aType.isInterface() && !aType.isInstanceClass() && !aType.isArray();
            hType = new HostedPrimitiveType(hUniverse, aType, kind, storageKind);
            hUniverse.kindToType.put(hType.getJavaKind(), hType);

        } else if (aType.isInterface()) {
            assert !aType.isInstanceClass() && !aType.isArray();
            hType = new HostedInterface(hUniverse, aType, kind, storageKind, sInterfaces);

        } else if (aType.isInstanceClass()) {
            assert !aType.isInterface() && !aType.isArray();
            HostedInstanceClass superClass = (HostedInstanceClass) makeType(aType.getSuperclass());
            hType = new HostedInstanceClass(hUniverse, aType, kind, storageKind, superClass, sInterfaces);

            if (superClass == null) {
                hUniverse.kindToType.put(JavaKind.Object, hType);
            }

        } else if (aType.isArray()) {
            assert !aType.isInterface() && !aType.isInstanceClass();
            HostedClass superType = (HostedClass) makeType(aType.getSuperclass());
            HostedType componentType = makeType(aType.getComponentType());

            hType = new HostedArrayClass(hUniverse, aType, kind, storageKind, superType, sInterfaces, componentType);

        } else {
            throw VMError.shouldNotReachHereUnexpectedInput(aType); // ExcludeFromJacocoGeneratedReport
        }

        HostedType existing = hUniverse.types.put(aType, hType);
        if (existing != null) {
            throw VMError.shouldNotReachHere("Overwriting existing type: " + hType + " != " + existing);
        }

        DynamicHub hub = hType.getHub();
        Class<?> hostedJavaClass = hub.getHostedJavaClass();
        AnalysisType aTypeChecked = aMetaAccess.lookupJavaType(hostedJavaClass);
        HostedType hTypeChecked = hMetaAccess.lookupJavaType(hostedJavaClass);
        if ((!sameObject(aType, aTypeChecked) || !sameObject(hTypeChecked, hType)) && !(aType.getWrapped() instanceof BaseLayerType)) {
            throw VMError.shouldNotReachHere("Type mismatch when performing round-trip HostedType/AnalysisType -> DynamicHub -> java.lang.Class -> HostedType/AnalysisType: " + System.lineSeparator() +
                            hType + " @ " + Integer.toHexString(System.identityHashCode(hType)) +
                            " / " + aType + " @ " + Integer.toHexString(System.identityHashCode(aType)) + System.lineSeparator() +
                            " -> " + hub + " -> " + hostedJavaClass + System.lineSeparator() +
                            " -> " + hTypeChecked + " @ " + Integer.toHexString(System.identityHashCode(hTypeChecked)) +
                            " / " + aTypeChecked + " @ " + Integer.toHexString(System.identityHashCode(aTypeChecked)));
        }

        /*
         * Mark all types whose subtype is marked as --initialize-at-build-time types as reached. We
         * need this as interfaces without default methods are not transitively initialized at build
         * time by their subtypes.
         */
        if (hType.wrapped.isReachable() &&
                        ClassInitializationSupport.singleton().maybeInitializeAtBuildTime(aType) &&
                        hub.getClassInitializationInfo().getTypeReached() == ClassInitializationInfo.TypeReached.NOT_REACHED) {
            hType.wrapped.forAllSuperTypes(t -> {
                var superHub = hUniverse.hostVM().dynamicHub(t);
                if (superHub.getClassInitializationInfo().getTypeReached() == ClassInitializationInfo.TypeReached.NOT_REACHED) {
                    superHub.getClassInitializationInfo().setTypeReached();
                }
            });
        }
        return hType;
    }

    /**
     * The {@link ClassInitializationInfo#getTypeReached()} for each super-type hub must have a
     * value whose ordinal is greater or equal to its own value.
     */
    private void checkHierarchyForTypeReachedConstraints(AnalysisType type) {
        if (type.isReachable()) {
            var hub = hUniverse.hostVM().dynamicHub(type);
            if (type.getSuperclass() != null) {
                checkSuperHub(hub, hub.getSuperHub());
            }

            for (AnalysisType superInterface : type.getInterfaces()) {
                checkSuperHub(hub, hUniverse.hostVM().dynamicHub(superInterface));
            }
        }
    }

    private static void checkSuperHub(DynamicHub hub, DynamicHub superTypeHub) {
        ClassInitializationInfo.TypeReached typeReached = hub.getClassInitializationInfo().getTypeReached();
        ClassInitializationInfo.TypeReached superTypeReached = superTypeHub.getClassInitializationInfo().getTypeReached();
        VMError.guarantee(superTypeReached.ordinal() >= typeReached.ordinal(),
                        "Super type of a type must have type reached >= than the type: %s is %s but %s is %s", hub.getName(), typeReached, superTypeHub.getName(), superTypeReached);
    }

    /*
     * Normally types need to be compared with equals, and there is a gate check enforcing this.
     * Using a separate method hides the comparison from the checker.
     */
    private static boolean sameObject(Object x, Object y) {
        return x == y;
    }

    private HostedMethod makeMethod(AnalysisMethod aMethod) {
        AnalysisType aDeclaringClass = aMethod.getDeclaringClass();
        HostedType hDeclaringClass = lookupType(aDeclaringClass);
        ResolvedSignature<HostedType> signature = makeSignature(aMethod.getSignature());
        ConstantPool constantPool = null;
        if (!(aMethod.getWrapped() instanceof BaseLayerMethod)) {
            constantPool = makeConstantPool(aMethod.getConstantPool(), aDeclaringClass);
        }

        ExceptionHandler[] aHandlers = aMethod.getExceptionHandlers();
        ExceptionHandler[] sHandlers = new ExceptionHandler[aHandlers.length];
        for (int i = 0; i < aHandlers.length; i++) {
            ExceptionHandler h = aHandlers[i];
            JavaType catchType = h.getCatchType();
            if (h.getCatchType() instanceof AnalysisType) {
                catchType = lookupType((AnalysisType) catchType);
            } else {
                assert catchType == null || catchType instanceof UnresolvedJavaType;
            }
            sHandlers[i] = new ExceptionHandler(h.getStartBCI(), h.getEndBCI(), h.getHandlerBCI(), h.catchTypeCPI(), catchType);
        }

        HostedMethod hMethod = HostedMethod.create(hUniverse, aMethod, hDeclaringClass, signature, constantPool, sHandlers);
        if (HostedImageLayerBuildingSupport.buildingExtensionLayer()) {
            HostedDynamicLayerInfo.singleton().registerHostedMethod(hMethod);
        }

        boolean isCFunction = GuestAnnotationAccess.isAnnotationPresent(aMethod, CFunction.class);
        boolean hasCFunctionOptions = GuestAnnotationAccess.isAnnotationPresent(aMethod, CFunctionOptions.class);
        if (hasCFunctionOptions && !isCFunction) {
            unsupportedFeatures.addMessage(aMethod.format("%H.%n(%p)"), aMethod,
                            "Method annotated with @" + CFunctionOptions.class.getSimpleName() + " must also be annotated with @" + CFunction.class);
        }

        if (isCFunction) {
            if (!aMethod.isNative()) {
                unsupportedFeatures.addMessage(aMethod.format("%H.%n(%p)"), aMethod,
                                "Method annotated with @" + CFunction.class.getSimpleName() + " must be declared native");
            }
        } else if (aMethod.isNative() && !aMethod.isIntrinsicMethod() && !(aMethod.getWrapped() instanceof CustomSubstitutionMethod) &&
                        aMethod.isImplementationInvoked() && !NativeImageOptions.ReportUnsupportedElementsAtRuntime.getValue()) {
            unsupportedFeatures.addMessage(aMethod.format("%H.%n(%p)"), aMethod, AnnotationSubstitutionProcessor.deleteErrorMessage(aMethod, DeletedMethod.NATIVE_MESSAGE, true));
        }

        return hMethod;
    }

    private ResolvedSignature<HostedType> makeSignature(ResolvedSignature<AnalysisType> aSignature) {
        ResolvedSignature<HostedType> hSignature = hUniverse.signatures.get(aSignature);
        if (hSignature == null) {
            HostedType[] paramTypes = new HostedType[aSignature.getParameterCount(false)];
            for (int i = 0; i < paramTypes.length; i++) {
                paramTypes[i] = lookupType(aSignature.getParameterType(i));
            }
            HostedType returnType = lookupType(aSignature.getReturnType());

            hSignature = ResolvedSignature.fromArray(paramTypes, returnType);
            hUniverse.signatures.put(aSignature, hSignature);
        }
        return hSignature;
    }

    private ConstantPool makeConstantPool(ConstantPool aConstantPool, AnalysisType aDefaultAccessingClass) {
        WrappedConstantPool hConstantPool = hUniverse.constantPools.get(aConstantPool);
        if (hConstantPool == null) {
            hConstantPool = new WrappedConstantPool(hUniverse, aConstantPool, aDefaultAccessingClass);
            hUniverse.constantPools.put(aConstantPool, hConstantPool);
        }
        return hConstantPool;
    }

    private void makeField(AnalysisField aField) {
        HostedType holder = lookupType(aField.getDeclaringClass());
        /*
         * If the field is never written, or only assigned null, then we might not have a type for
         * it yet.
         */
        HostedType type = lookupType(aField.getType());

        HostedField hField = new HostedField(aField, holder, type);
        assert !hUniverse.fields.containsKey(aField);
        hUniverse.fields.put(aField, hField);
    }

    private void buildProfilingInformation() {
        /* Convert profiling information after all types and methods have been created. */
        var watchdog = DeadlockWatchdog.singleton();
        hUniverse.methods.values().parallelStream()
                        .forEach(method -> {
                            assert method.isOriginalMethod();
                            watchdog.recordActivity();
                            for (MethodVariant methodVariant : method.getAllMethodVariants()) {
                                HostedMethod hMethod = (HostedMethod) methodVariant;
                                strengthenGraphs.applyResults(hMethod.getWrapped());
                            }
                        });

        strengthenGraphs = null;
    }

    /**
     * We want these types to be immutable so that they can be in the read-only part of the image
     * heap. Those types that contain relocatable pointers *must* be in the read-only relocatables
     * partition of the image heap. Immutable types will not get a monitor field and will always use
     * the secondary storage for monitor slots.
     */
    private static final EconomicSet<Class<?>> IMMUTABLE_TYPES = EconomicSet.create(Arrays.asList(
                    Boolean.class,
                    Byte.class,
                    Short.class,
                    Character.class,
                    Integer.class,
                    Long.class,
                    Float.class,
                    Double.class,
                    String.class,
                    DynamicHub.class,
                    CEntryPointLiteral.class,
                    BoxedRelocatedPointer.class,
                    FunctionPointerHolder.class,
                    MethodRefHolder.class,
                    StoredContinuation.class,
                    SubstrateMethodAccessor.class,
                    SubstrateConstructorAccessor.class,
                    SmallestPossibleObject.class,
                    FillerObject.class,
                    FillerArray.class));

    private void collectMonitorFieldInfo(BigBang bb) {
        HostedConfiguration.instance().collectMonitorFieldInfo(bb, hUniverse, getImmutableTypes());
    }

    private EconomicSet<AnalysisType> getImmutableTypes() {
        EconomicSet<AnalysisType> immutableTypes = EconomicSet.create(IMMUTABLE_TYPES.size());
        for (Class<?> immutableType : IMMUTABLE_TYPES) {
            Optional<AnalysisType> aType = aMetaAccess.optionalLookupJavaType(immutableType);
            aType.ifPresent(immutableTypes::add);
        }
        return immutableTypes;
    }

    public static boolean isKnownImmutableType(Class<?> clazz) {
        return IMMUTABLE_TYPES.contains(clazz);
    }

    private void layoutInstanceFields(int numTypeCheckSlots) {
        BitSet usedBytes = new BitSet();
        usedBytes.set(0, ObjectLayout.singleton().getFirstFieldOffset());
        layoutInstanceFields(hUniverse.getObjectClass(), HostedField.EMPTY_ARRAY, usedBytes, numTypeCheckSlots);
    }

    private static boolean mustReserveArrayFields(HostedInstanceClass clazz) {
        if (PodSupport.isPresent() && PodSupport.singleton().mustReserveArrayFields(clazz.getJavaClass())) {
            return true;
        }
        if (HybridLayout.isHybrid(clazz)) {
            // A pod ancestor subclassing Object must have already reserved memory for the array
            // fields, unless the pod subclasses Object itself, in which case we would have returned
            // true earlier.
            return !PodSupport.isPresent() || !PodSupport.singleton().isPodClass(clazz.getJavaClass());
        }
        return false;
    }

    private static void reserve(BitSet usedBytes, int offset, int size) {
        int offsetAfter = offset + size;
        assert usedBytes.previousSetBit(offsetAfter - 1) < offset; // (also matches -1)
        usedBytes.set(offset, offsetAfter);
    }

    private static void reserveAtEnd(BitSet usedBytes, int size) {
        int endOffset = usedBytes.length();
        usedBytes.set(endOffset, endOffset + size);
    }

    private void layoutInstanceFields(HostedInstanceClass clazz, HostedField[] superFields, BitSet usedBytes, int numTypeCheckSlots) {
        ArrayList<HostedField> rawFields = new ArrayList<>();
        ArrayList<HostedField> allFields = new ArrayList<>();
        ObjectLayout layout = ObjectLayout.singleton();

        HostedConfiguration.instance().findAllFieldsForLayout(hUniverse, hMetaAccess, hUniverse.fields, rawFields, allFields, clazz);

        int firstInstanceFieldOffset;
        int minimumFirstFieldOffset = layout.getFirstFieldOffset();
        DynamicHubLayout dynamicHubLayout = DynamicHubLayout.singleton();
        if (dynamicHubLayout.isDynamicHub(clazz)) {
            /*
             * Reserve the vtable and typeslots
             */
            int intSize = ObjectLayoutCompilerSupport.sizeInBytes(layout, JavaKind.Int);
            int afterVTableLengthOffset = dynamicHubLayout.getVTableLengthOffset() + intSize;

            /*
             * Reserve the extra memory that DynamicHub fields may use (at least the vtable length
             * field).
             */
            int fieldBytes = afterVTableLengthOffset - minimumFirstFieldOffset;
            assert fieldBytes >= intSize;
            reserve(usedBytes, minimumFirstFieldOffset, fieldBytes);

            if (SubstrateOptions.useClosedTypeWorldHubLayout()) {
                /* Each type check id slot is 2 bytes. */
                assert numTypeCheckSlots != TypeCheckBuilder.UNINITIALIZED_TYPECHECK_SLOTS : "numTypeCheckSlots is uninitialized";
                int slotsSize = numTypeCheckSlots * 2;
                int typeIDSlotsBaseOffset = dynamicHubLayout.getClosedTypeWorldTypeCheckSlotsOffset();
                reserve(usedBytes, typeIDSlotsBaseOffset, slotsSize);
                firstInstanceFieldOffset = typeIDSlotsBaseOffset + slotsSize;
            } else {
                /*
                 * In the open world we do not inline the type checks into the dynamic hub since the
                 * typeIDSlots array will be of variable length.
                 */
                firstInstanceFieldOffset = afterVTableLengthOffset;
            }

        } else if (mustReserveArrayFields(clazz)) {
            int intSize = ObjectLayoutCompilerSupport.sizeInBytes(layout, JavaKind.Int);
            int afterArrayLengthOffset = layout.getArrayLengthOffset() + intSize;
            firstInstanceFieldOffset = afterArrayLengthOffset;

            /*
             * Reserve the extra memory that array fields may use (at least the array length field).
             */
            int arrayFieldBytes = afterArrayLengthOffset - minimumFirstFieldOffset;
            assert arrayFieldBytes >= intSize;
            reserve(usedBytes, minimumFirstFieldOffset, arrayFieldBytes);
        } else {
            firstInstanceFieldOffset = minimumFirstFieldOffset;
        }

        /*
         * Group fields annotated @Contended(tag) by their tag, where a tag of "" implies a group
         * for each individual field. Each group gets padded at the beginning and end to avoid false
         * sharing. Unannotated fields are placed in a separate group which is not padded unless the
         * class itself is annotated @Contended.
         *
         * Sort so that in each group, Object fields are consecutive, and bigger types come first.
         */
        Object uncontendedSentinel = new Object();
        Object unannotatedGroup = GuestAnnotationAccess.isAnnotationPresent(clazz, Contended.class) ? new Object() : uncontendedSentinel;
        /* Preserve insertion order because identity hashes of unnamed groups can differ between image builds. */
        EconomicMap<Object, ArrayList<HostedField>> contentionGroups = EconomicMap.create();
        rawFields.sort(HostedUniverse.FIELD_COMPARATOR_RELAXED);
        for (HostedField field : rawFields) {
            Object group = Optional.ofNullable(ContendedGuestValue.get(field))
                            .map(a -> "".equals(a.value()) ? new Object() : a.value())
                            .orElse(unannotatedGroup);
            contentionGroups.computeIfAbsent(group, _ -> new ArrayList<>()).add(field);
        }

        /* Place uncontended fields first so they can fill available gaps before adding padded groups. */
        ArrayList<HostedField> uncontendedFields = contentionGroups.removeKey(uncontendedSentinel);
        if (uncontendedFields != null) {
            assert !uncontendedFields.isEmpty();
            placeFields(uncontendedFields, usedBytes, 0, layout);
        }

        for (ArrayList<HostedField> groupFields : contentionGroups.getValues()) {
            reserveAtEnd(usedBytes, getContendedPadding());
            int firstOffset = usedBytes.length();
            placeFields(groupFields, usedBytes, firstOffset, layout);
            usedBytes.set(firstOffset, usedBytes.length()); // prevent subclass fields
        }

        if (!contentionGroups.isEmpty()) {
            reserveAtEnd(usedBytes, getContendedPadding());
        }

        BitSet usedBytesInSubclasses = null;
        if (clazz.subTypes.length != 0) {
            usedBytesInSubclasses = (BitSet) usedBytes.clone();
        }

        // Reserve "synthetic" fields in this class (but not subclasses) below.

        /*
         * A reference to a JavaMonitor instance for "synchronized" or Object.wait() and
         * Object.notify() and friends.
         */
        if (clazz.needMonitorField()) {
            int size = layout.getReferenceSize();
            int endOffset = usedBytes.length();
            int offset = findGapForField(usedBytes, 0, size, endOffset);
            if (offset == -1) {
                offset = endOffset + getAlignmentAdjustment(endOffset, size);
            }
            reserve(usedBytes, offset, size);
            clazz.setMonitorFieldOffset(offset);
        }

        /*
         * This sequence of fields is returned by ResolvedJavaType.getInstanceFields, which requires
         * them to in "natural order", i.e., sorted by location (offset).
         */
        allFields.sort(FIELD_LOCATION_COMPARATOR);

        int afterFieldsOffset = usedBytes.length();

        // Identity hash code
        if (clazz.isAbstract()) {
            /* No identity hash field needed. */
        } else if (layout.isIdentityHashFieldInObjectHeader()) {
            clazz.setIdentityHashOffset(layout.getObjectHeaderIdentityHashOffset());
        } else if (HostedConfiguration.isArrayLikeLayout(clazz)) {
            if (layout.isIdentityHashFieldAtTypeSpecificOffset()) {
                clazz.setIdentityHashOffset(layout.getObjectHeaderIdentityHashOffset());
            } else {
                /* Nothing to do - will be treated like an array. */
            }
        } else if (layout.isIdentityHashFieldAtTypeSpecificOffset() || layout.isIdentityHashFieldOptional()) {
            /* Add a synthetic field (in gap if any, or append). */
            int hashSize = Integer.BYTES;
            int endOffset = usedBytes.length();
            int offset = findGapForField(usedBytes, 0, hashSize, endOffset);
            if (offset == -1) {
                offset = endOffset + getAlignmentAdjustment(endOffset, hashSize);
                if (layout.isIdentityHashFieldAtTypeSpecificOffset()) {
                    /* Include the identity hashcode field in the instance size. */
                    afterFieldsOffset = offset + hashSize;
                }
            }
            reserve(usedBytes, offset, hashSize);
            clazz.setIdentityHashOffset(offset);
        }

        clazz.instanceFieldsWithoutSuper = allFields.toArray(HostedField.EMPTY_ARRAY);
        clazz.firstInstanceFieldOffset = firstInstanceFieldOffset;
        clazz.afterFieldsOffset = afterFieldsOffset;
        clazz.instanceSize = layout.alignUp(afterFieldsOffset);

        if (clazz.instanceFieldsWithoutSuper.length == 0) {
            clazz.instanceFieldsWithSuper = superFields;
        } else if (superFields.length == 0) {
            clazz.instanceFieldsWithSuper = clazz.instanceFieldsWithoutSuper;
        } else {
            HostedField[] instanceFieldsWithSuper = Arrays.copyOf(superFields, superFields.length + clazz.instanceFieldsWithoutSuper.length);
            System.arraycopy(clazz.instanceFieldsWithoutSuper, 0, instanceFieldsWithSuper, superFields.length, clazz.instanceFieldsWithoutSuper.length);
            // Fields must be sorted by location, and we might have put a field between super fields
            Arrays.sort(instanceFieldsWithSuper, FIELD_LOCATION_COMPARATOR);
            clazz.instanceFieldsWithSuper = instanceFieldsWithSuper;
        }

        for (HostedType subClass : clazz.subTypes) {
            if (subClass.isInstanceClass()) {
                layoutInstanceFields((HostedInstanceClass) subClass, clazz.instanceFieldsWithSuper, (BitSet) usedBytesInSubclasses.clone(), numTypeCheckSlots);
            }
        }
    }

    private static final Comparator<HostedField> FIELD_LOCATION_COMPARATOR = (a, b) -> {
        if (!a.hasLocation() || !b.hasLocation()) { // hybrid fields
            return Boolean.compare(a.hasLocation(), b.hasLocation());
        }
        return Integer.compare(a.getLocation(), b.getLocation());
    };

    private static int getContendedPadding() {
        Integer value = SubstrateOptions.ContendedPaddingWidth.getValue();
        return (value > 0) ? value : 0; // no alignment required, placing fields takes care of it
    }

    private static void placeFields(ArrayList<HostedField> fields, BitSet usedBytes, int minOffset, ObjectLayout layout) {
        int lastSearchSize = -1;
        boolean lastSearchSuccess = false;
        for (HostedField field : fields) {
            int fieldSize = ObjectLayoutCompilerSupport.sizeInBytes(layout, field.getStorageKind());
            int offset = -1;
            int endOffset = usedBytes.length();
            if (lastSearchSuccess || lastSearchSize != fieldSize) {
                offset = findGapForField(usedBytes, minOffset, fieldSize, endOffset);
                lastSearchSuccess = (offset != -1);
                lastSearchSize = fieldSize;
            }
            if (offset == -1) {
                offset = endOffset + getAlignmentAdjustment(endOffset, fieldSize);
            }
            reserve(usedBytes, offset, fieldSize);
            field.setLocation(offset, MultiLayeredImageSingleton.NONSTATIC_FIELD_LAYER_NUMBER);
        }
    }

    private static int findGapForField(BitSet usedBytes, int minOffset, int fieldSize, int endOffset) {
        int candidateOffset = -1;
        int candidateSize = -1;
        int offset = usedBytes.nextClearBit(minOffset);
        while (offset < endOffset) {
            int size = usedBytes.nextSetBit(offset + 1) - offset;
            int adjustment = getAlignmentAdjustment(offset, fieldSize);
            if (size >= adjustment + fieldSize) { // fit
                if (candidateOffset == -1 || size < candidateSize) { // better fit
                    candidateOffset = offset + adjustment;
                    candidateSize = size;
                }
            }
            offset = usedBytes.nextClearBit(offset + size);
        }
        return candidateOffset;
    }

    private static int getAlignmentAdjustment(int offset, int alignment) {
        int bits = alignment - 1;
        assert (alignment & bits) == 0 : "expecting power of 2";
        int alignedOffset = (offset + bits) & ~bits;
        return alignedOffset - offset;
    }

    private static boolean skipStaticField(HostedField field, LayeredStaticFieldSupport layeredStaticFieldSupport) {
        if (layeredStaticFieldSupport != null) {
            return layeredStaticFieldSupport.skipStaticField(field, UniverseBuilder::skipStaticField0);
        } else {
            return skipStaticField0(field);
        }
    }

    /**
     * Determines whether a static field does not need to be written to the native-image heap.
     */
    private static boolean skipStaticField0(HostedField field) {
        AnalysisField aField = field.getWrapped();
        if (aField.isWritten() || MaterializedConstantFields.singleton().contains(aField)) {
            return false;
        }

        if (!aField.isAccessed()) {
            // if the field is never accessed then it does not need to be materialized
            return true;
        }

        /*
         * The field can be treated as a constant. Check if constant is available.
         */

        var interceptor = aField.getFieldValueInterceptor();
        if (interceptor == null) {
            return true;
        }

        boolean available = field.isValueAvailable(null);
        if (!available) {
            /*
             * Since the value is not yet available we must register it as a
             * MaterializedConstantField. Note the field may be constant folded at a later point
             * when the value becomes available. However, at this phase of the image building
             * process this is not determinable.
             */
            MaterializedConstantFields.singleton().register(field.wrapped);
        }

        return available;
    }

    public static class StaticFieldOffsets {
        public int nextPrimitiveField = 0;
        public int nextObjectField = 0;
    }

    private void layoutStaticFields() {
        ArrayList<HostedField> staticFields = new ArrayList<>();
        for (HostedField field : hUniverse.fields.values()) {
            if (Modifier.isStatic(field.getModifiers())) {
                staticFields.add(field);
            }
        }

        // Sort so that a) all Object fields are consecutive, and b) bigger types come first.
        Collections.sort(staticFields, HostedUniverse.FIELD_COMPARATOR_RELAXED);

        ObjectLayout layout = ObjectLayout.singleton();

        StaticFieldOffsets currentLayerOffsets = new StaticFieldOffsets();
        LayeredStaticFieldSupport layeredStaticFieldSupport = null;
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            layeredStaticFieldSupport = LayeredStaticFieldSupport.singleton();
            if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
                layeredStaticFieldSupport.reinitializeKnownFields(staticFields);
            }
            if (ImageLayerBuildingSupport.buildingApplicationLayer()) {
                currentLayerOffsets = layeredStaticFieldSupport.getAppLayerStaticFieldOffsets();
            }
        }

        @SuppressWarnings("unchecked")
        List<HostedField>[] fieldsOfTypes = (List<HostedField>[]) new ArrayList<?>[DynamicHubSupport.currentLayer().getMaxTypeId()];

        int currentLayer = DynamicImageLayerInfo.getCurrentLayerNumber();
        boolean checkLayerNum = ImageLayerBuildingSupport.buildingImageLayer();
        for (HostedField field : staticFields) {
            if (skipStaticField(field, layeredStaticFieldSupport)) {
                // no assignment needed
                if (field.isReachable()) {
                    // record that field was not materialized
                    field.setUnmaterializedStaticConstant(currentLayer);
                }
            } else {
                int layerNum = StaticFieldsSupport.getInstalledLayerNum(field.getWrapped());
                if (field.getLocation() != HostedField.LOC_UNINITIALIZED) {
                    assert layeredStaticFieldSupport.wasReinitialized(field);
                } else {
                    StaticFieldOffsets offsets = currentLayerOffsets;
                    if (checkLayerNum && currentLayer != layerNum) {
                        assert currentLayer < layerNum : Assertions.errorMessage(currentLayer, layerNum);
                        offsets = layeredStaticFieldSupport.getFutureLayerOffsets(field, layerNum);
                    }
                    if (field.getStorageKind().isObject()) {
                        field.setLocation(NumUtil.safeToInt(ObjectLayoutCompilerSupport.getArrayElementOffset(layout, JavaKind.Object, offsets.nextObjectField)), layerNum);
                        offsets.nextObjectField += 1;
                    } else {
                        int fieldSize = ObjectLayoutCompilerSupport.sizeInBytes(layout, field.getStorageKind());
                        while (ObjectLayoutCompilerSupport.getArrayElementOffset(layout, JavaKind.Byte, offsets.nextPrimitiveField) % fieldSize != 0) {
                            // Insert padding byte for alignment
                            offsets.nextPrimitiveField++;
                        }
                        field.setLocation(NumUtil.safeToInt(ObjectLayoutCompilerSupport.getArrayElementOffset(layout, JavaKind.Byte, offsets.nextPrimitiveField)), layerNum);
                        offsets.nextPrimitiveField += fieldSize;
                    }
                }
            }

            int typeId = field.getDeclaringClass().getTypeID();
            if (fieldsOfTypes[typeId] == null) {
                fieldsOfTypes[typeId] = new ArrayList<>();
            }
            fieldsOfTypes[typeId].add(field);
        }

        for (HostedType type : hUniverse.getTypes()) {
            List<HostedField> fieldsOfType = fieldsOfTypes[type.getTypeID()];
            if (fieldsOfType != null) {
                type.staticFields = fieldsOfType.toArray(new HostedField[fieldsOfType.size()]);
            } else {
                type.staticFields = HostedField.EMPTY_ARRAY;
            }
        }

        Object[] staticObjectFields = new Object[currentLayerOffsets.nextObjectField];
        byte[] staticPrimitiveFields = new byte[currentLayerOffsets.nextPrimitiveField];
        StaticFieldsSupport.setData(staticObjectFields, staticPrimitiveFields);
        /* After initializing the static field arrays add them to the shadow heap. */
        ScanReason reason = new OtherReason("Manual rescan for static fields triggered from " + UniverseBuilder.class);
        aUniverse.getHeapScanner().rescanObject(StaticFieldsSupport.getCurrentLayerStaticObjectFields(), reason);
        aUniverse.getHeapScanner().rescanObject(StaticFieldsSupport.getCurrentLayerStaticPrimitiveFields(), reason);
    }

    @SuppressWarnings("unchecked")
    private void collectDeclaredMethods() {
        List<HostedMethod>[] methodsOfType = (ArrayList<HostedMethod>[]) new ArrayList<?>[DynamicHubSupport.currentLayer().getMaxTypeId()];
        for (HostedMethod method : hUniverse.methods.values()) {
            int typeId = method.getDeclaringClass().getTypeID();
            List<HostedMethod> list = methodsOfType[typeId];
            if (list == null) {
                list = new ArrayList<>();
                methodsOfType[typeId] = list;
            }
            list.add(method);
        }

        for (HostedType type : hUniverse.getTypes()) {
            List<HostedMethod> list = methodsOfType[type.getTypeID()];
            if (list != null) {
                Collections.sort(list, HostedUniverse.METHOD_COMPARATOR);
                type.allDeclaredMethods = list.toArray(HostedMethod.EMPTY_ARRAY);
            } else {
                type.allDeclaredMethods = HostedMethod.EMPTY_ARRAY;
            }
        }
    }

    private void collectMethodImplementations() {
        for (HostedMethod method : hUniverse.methods.values()) {

            // Reuse the implementations from the analysis method.
            method.implementations = hUniverse.lookup(method.wrapped.collectMethodImplementations(false).toArray(AnalysisMethod.EMPTY_ARRAY));
            Arrays.sort(method.implementations, HostedUniverse.METHOD_COMPARATOR);
        }
    }

    private void buildHubs() {
        InstanceReferenceMapEncoder referenceMapEncoder = new InstanceReferenceMapEncoder();
        Map<HostedType, ReferenceMapEncoder.Input> referenceMaps = new HashMap<>();
        for (HostedType type : hUniverse.getTypes()) {
            ReferenceMapEncoder.Input referenceMap = createReferenceMap(type);
            assert ((SubstrateReferenceMap) referenceMap).hasNoDerivedOffsets();
            referenceMaps.put(type, referenceMap);
            referenceMapEncoder.add(referenceMap);
        }
        DynamicHubSupport.currentLayer().setReferenceMapEncoding(referenceMapEncoder.encodeAll());

        ObjectLayout ol = ObjectLayout.singleton();
        DynamicHubLayout dynamicHubLayout = DynamicHubLayout.singleton();
        boolean closedTypeWorldHubLayout = SubstrateOptions.useClosedTypeWorldHubLayout();
        boolean useOffsets = SubstrateOptions.useRelativeCodePointers();

        // Hash tables are immutable once constructed. Share equal contents within this image layer;
        // the build-local map and its content-based LongBuffer keys do not enter the image heap.
        Map<LongBuffer, long[]> interfaceHashTables = new HashMap<>();

        for (HostedType type : hUniverse.getTypes()) {
            hUniverse.hostVM().recordActivity();

            // See also similar logic in DynamicHub.allocate
            int layoutHelper;
            int monitorOffset = 0;
            int identityHashOffset = 0;
            if (type.isInstanceClass()) {
                HostedInstanceClass instanceClass = (HostedInstanceClass) type;
                if (instanceClass.isAbstract()) {
                    layoutHelper = LayoutEncoding.forAbstract();
                } else if (dynamicHubLayout.isDynamicHub(type)) {
                    layoutHelper = forArrayLike(type, true, false, dynamicHubLayout.vTableOffset(),
                                    ObjectLayoutCompilerSupport.getArrayIndexShift(ol, dynamicHubLayout.getVTableSlotStorageKind()));
                } else if (HybridLayout.isHybrid(type)) {
                    HybridLayout hybridLayout = new HybridLayout(instanceClass, ol, hMetaAccess);
                    JavaKind storageKind = hybridLayout.getArrayElementStorageKind();
                    boolean isObject = (storageKind == JavaKind.Object);
                    layoutHelper = forArrayLike(type, true, isObject, hybridLayout.getArrayBaseOffset(),
                                    ObjectLayoutCompilerSupport.getArrayIndexShift(ol, storageKind));
                } else {
                    int instanceSize = instanceClass.getInstanceSize();
                    long sizeWithIdentityHash = LayoutEncoding.getPureInstanceSize(instanceSize, instanceClass.getIdentityHashOffset(), true);
                    UserError.guarantee(instanceSize > 0 && sizeWithIdentityHash <= Heap.getHeap().getMaxInstanceSize(),
                                    "Size of %s exceeds the maximum supported by the garbage collector.", type.toJavaName());
                    layoutHelper = forPureInstance(type, instanceSize);
                }
                monitorOffset = instanceClass.getMonitorFieldOffset();
                identityHashOffset = instanceClass.getIdentityHashOffset();
            } else if (type.isArray()) {
                JavaKind storageKind = type.getComponentType().getStorageKind();
                boolean isObject = (storageKind == JavaKind.Object);
                layoutHelper = forArrayLike(type, false, isObject, ObjectLayoutCompilerSupport.getArrayBaseOffset(ol, storageKind), ObjectLayoutCompilerSupport.getArrayIndexShift(ol,
                                storageKind));
                if (ol.isIdentityHashFieldInObjectHeader() || ol.isIdentityHashFieldAtTypeSpecificOffset()) {
                    identityHashOffset = NumUtil.safeToInt(ol.getObjectHeaderIdentityHashOffset());
                }
            } else if (type.isInterface()) {
                layoutHelper = LayoutEncoding.forInterface();
            } else if (type.isPrimitive()) {
                layoutHelper = LayoutEncoding.forPrimitive();
            } else {
                throw VMError.shouldNotReachHereUnexpectedInput(type); // ExcludeFromJacocoGeneratedReport
            }

            // pointer maps in Dynamic Hub
            ReferenceMapEncoder.Input referenceMap = referenceMaps.get(type);
            assert referenceMap != null;
            assert ((SubstrateReferenceMap) referenceMap).hasNoDerivedOffsets();
            ReferenceMapEncoder.OffsetIterator iter = referenceMap.getOffsets();
            assert !iter.hasNext() || iter.nextInt() >= ObjectLayout.singleton().getFirstFieldOffset();

            long referenceMapIndex = referenceMapEncoder.lookupEncoding(referenceMap);

            DynamicHub hub = type.getHub();
            hub.setSharedData(layoutHelper, monitorOffset, identityHashOffset, referenceMapIndex, type.isInstantiated());
            if (HostedImageLayerBuildingSupport.buildingExtensionLayer()) {
                HostedImageLayerBuildingSupport.singleton().getLoader().verifyObjectLayoutCompatibility(type);
            }

            if (closedTypeWorldHubLayout) {
                MethodRef[] vtable = createVTable(type.closedTypeWorldVTable, useOffsets);
                hub.setClosedTypeWorldData(vtable, type.getTypeID(), type.getTypeCheckStart(), type.getTypeCheckRange(),
                                type.getTypeCheckSlot(), type.getClosedTypeWorldTypeCheckSlots());
            } else {
                setOpenTypeWorldData(type, dynamicHubLayout, hub, useOffsets, interfaceHashTables);
            }
        }
    }

    private static int forPureInstance(HostedType type, int size) {
        guaranteeEncoding(type, true, LayoutEncoding.isPureInstance(size),
                        "Instance type size must be above special values for encoding: " + size);
        int encoding = LayoutEncoding.forPureInstance(size);
        guaranteeEncoding(type, true, LayoutEncoding.isPureInstance(encoding), "Instance type encoding denotes an instance");
        guaranteeEncoding(type, false, LayoutEncoding.isArray(encoding) || LayoutEncoding.isArrayLike(encoding),
                        "Instance type encoding denotes an array-like object");
        guaranteeEncoding(type, false, LayoutEncoding.isHybrid(encoding), "Instance type encoding denotes a hybrid");
        guaranteeEncoding(type, false, LayoutEncoding.isObjectArray(encoding) || LayoutEncoding.isArrayLikeWithObjectElements(encoding),
                        "Instance type encoding denotes an object array");
        guaranteeEncoding(type, false, LayoutEncoding.isPrimitiveArray(encoding) || LayoutEncoding.isArrayLikeWithPrimitiveElements(encoding),
                        "Instance type encoding denotes a primitive array");
        guaranteeEncoding(type, true, LayoutEncoding.getPureInstanceAllocationSize(encoding).equal(Word.unsigned(size)),
                        "Instance type encoding size matches type size");
        return encoding;
    }

    private static int forArrayLike(HostedType type, boolean isHybrid, boolean objectElements, int arrayBaseOffset, int arrayIndexShift) {
        assert isHybrid != type.isArray();
        int encoding = isHybrid ? LayoutEncoding.forHybrid(objectElements, arrayBaseOffset, arrayIndexShift)
                        : LayoutEncoding.forArray(objectElements, arrayBaseOffset, arrayIndexShift);

        guaranteeEncoding(type, true, LayoutEncoding.isArrayLike(encoding), "Array-like object encoding denotes an array-like object");
        guaranteeEncoding(type, !isHybrid, LayoutEncoding.isArray(encoding), "Encoding denotes an array");
        guaranteeEncoding(type, isHybrid, LayoutEncoding.isHybrid(encoding), "Encoding denotes a hybrid");
        guaranteeEncoding(type, false, LayoutEncoding.isPureInstance(encoding), "Array-like object encoding denotes an instance type");
        guaranteeEncoding(type, objectElements, LayoutEncoding.isArrayLikeWithObjectElements(encoding),
                        "Encoding denotes an array-like object with object elements");
        guaranteeEncoding(type, !objectElements, LayoutEncoding.isArrayLikeWithPrimitiveElements(encoding),
                        "Encoding denotes an array-like object with primitive elements");
        guaranteeEncoding(type, !isHybrid && objectElements, LayoutEncoding.isObjectArray(encoding), "Encoding denotes an object array");
        guaranteeEncoding(type, !isHybrid && !objectElements, LayoutEncoding.isPrimitiveArray(encoding), "Encoding denotes a primitive array");
        guaranteeEncoding(type, true, LayoutEncoding.getArrayBaseOffset(encoding).equal(Word.unsigned(arrayBaseOffset)),
                        "Encoding denotes a base offset of " + arrayBaseOffset + " (actual value: " + LayoutEncoding.getArrayBaseOffset(encoding) + ')');
        guaranteeEncoding(type, true, LayoutEncoding.getArrayIndexShift(encoding) == arrayIndexShift,
                        "Encoding denotes an index shift of " + arrayIndexShift + " (actual value: " + LayoutEncoding.getArrayIndexShift(encoding) + ')');
        return encoding;
    }

    private static void guaranteeEncoding(HostedType type, boolean expected, boolean actual, String description) {
        if (actual != expected) {
            throw VMError.shouldNotReachHere(description + ": expected to be " + expected + ". " +
                            "This error is caused by an incorrect compact encoding of a type " +
                            "(a class, array or a primitive). The error occurred with the following type, but also could be caused " +
                            "by characteristics of the overall type hierarchy: " + type + ". Please report this problem and the " +
                            "conditions in which it occurs and include any noteworthy characteristics of the type hierarchy and " +
                            "architecture of the application and the libraries and frameworks it uses.");
        }
    }

    /**
     * See {@link DynamicHubUtils#computeOpenTypeWorldTypeCheckData} for details on the
     * {@link DynamicHub} type check layout in the open type world.
     */
    private static void setOpenTypeWorldData(HostedType type, DynamicHubLayout dynamicHubLayout, DynamicHub hub, boolean useOffsets, Map<LongBuffer, long[]> interfaceHashTables) {
        boolean implementsMethods = type.itableStartingOffsets.length > 0;
        int numClassTypes = type.numClassTypes;
        int[] typeHierarchy = new int[numClassTypes];
        System.arraycopy(type.openTypeWorldTypeCheckSlots, 0, typeHierarchy, 0, numClassTypes);

        if (type.isArray()) {
            VMError.guarantee(!implementsMethods, "Array types must not have interface dispatch tables: %s", type);
        }
        int[] interfaceIDs = Arrays.stream(type.typeCheckInterfaceOrder)
                        .mapToInt(t -> {
                            VMError.guarantee(t.isInterface(), "Expected an ordinary interface membership: %s", t);
                            return t.getInterfaceID();
                        }).toArray();
        int[] iTableOffsets = type.itableStartingOffsets;

        long vTableOffset = dynamicHubLayout.vTableOffset();
        long vTableSlotSize = dynamicHubLayout.vTableSlotSize;

        DynamicHubUtils.TypeCheckData typeCheckData = DynamicHubUtils.computeOpenTypeWorldTypeCheckData(implementsMethods, typeHierarchy, interfaceIDs, iTableOffsets, vTableOffset,
                        vTableSlotSize);

        long[] interfaceHashTable = typeCheckData.openTypeWorldInterfaceHashTable();
        if (interfaceHashTable != null) {
            interfaceHashTable = interfaceHashTables.computeIfAbsent(LongBuffer.wrap(interfaceHashTable), LongBuffer::array);
        }

        MethodRef[] vtable = createVTable(type.openTypeWorldDispatchTables, useOffsets);
        hub.setOpenTypeWorldData(vtable, type.getTypeID(), type.getInterfaceID(), type.getTypeIDDepth(), type.getNumClassTypes(), typeCheckData.numIterableInterfaces(),
                        typeCheckData.openTypeWorldTypeCheckSlots(),
                        interfaceHashTable, typeCheckData.openTypeWorldInterfaceHashParam());
    }

    private static MethodRef[] createVTable(HostedMethod[] methods, boolean useOffsets) {
        if (methods.length == 0) {
            return EMPTY_VTABLE;
        }
        MethodRef[] vtable = new MethodRef[methods.length];
        for (int i = 0; i < methods.length; i++) {
            HostedMethod method = methods[i];
            if (useOffsets) {
                vtable[i] = MethodRefSupport.createMethodOffset(method);
            } else {
                /*
                 * We install a CodePointer in the vtable; when generating relocation info, we will
                 * know these point into .text
                 */
                vtable[i] = MethodRefSupport.createMethodPointer(method);
            }
        }
        return vtable;
    }

    private static ReferenceMapEncoder.Input createReferenceMap(HostedType type) {
        HostedField[] fields = type.getInstanceFields(true);
        SubstrateReferenceMap referenceMap = new SubstrateReferenceMap();
        for (HostedField field : fields) {
            if (field.getType().getStorageKind() == JavaKind.Object && field.hasLocation() && !excludeFromReferenceMap(field)) {
                referenceMap.markReferenceAtOffset(field.getLocation(), true);
            }
        }
        if (type.isInstanceClass()) {
            final HostedInstanceClass instanceClass = (HostedInstanceClass) type;
            /*
             * If the instance type has a monitor field, add it to the reference map.
             */
            final int monitorOffset = instanceClass.getMonitorFieldOffset();
            if (monitorOffset >= 0) {
                referenceMap.markReferenceAtOffset(monitorOffset, true);
            }
        }
        return referenceMap;
    }

    private static boolean excludeFromReferenceMap(HostedField field) {
        ExcludeFromReferenceMapGuestValue annotation = ExcludeFromReferenceMapGuestValue.get(field);
        if (annotation != null) {
            return GuestAccess.get().callBooleanSupplier(annotation.onlyIf());
        }
        return false;
    }
}
