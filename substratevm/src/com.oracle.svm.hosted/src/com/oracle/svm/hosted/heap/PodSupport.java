/*
 * Copyright (c) 2022, 2022, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.heap;

import static java.lang.classfile.ClassFile.ACC_FINAL;
import static java.lang.classfile.ClassFile.ACC_PRIVATE;
import static java.lang.classfile.ClassFile.ACC_PUBLIC;
import static java.lang.classfile.ClassFile.ACC_SUPER;
import static java.lang.classfile.ClassFile.ACC_SYNTHETIC;
import static java.lang.classfile.ClassFile.JAVA_11_VERSION;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.impl.InternalPlatform;

import com.oracle.svm.core.GuestImageSingletonSupport;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.feature.JVMCIFeatureAccess;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.guest.staging.core.deopt.DeoptTest;
import com.oracle.svm.guest.staging.core.heap.Pod;
import com.oracle.svm.guest.staging.core.heap.Pod.Builder;
import com.oracle.svm.guest.staging.core.heap.Pod.RuntimeSupport.PodFactory;
import com.oracle.svm.guest.staging.core.hub.LayoutEncoding;
import com.oracle.svm.guest.staging.hub.Hybrid;
import com.oracle.svm.hosted.FeatureImpl.DuringSetupAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.OnRegistrationAccessImpl;
import com.oracle.svm.hosted.NativeImageClassLoaderSupport;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.PartiallyLayerAware;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.GuestAnnotationAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.OriginalClassProvider;

import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.Signature;

/** Support for preparing the creation of {@link Pod} objects during the image build. */
public interface PodSupport {
    static boolean isPresent() {
        return ImageSingletons.contains(PodSupport.class);
    }

    static PodSupport singleton() {
        if (!ImageSingletons.contains(PodSupport.class)) {
            throw UserError.abort("Pods are not available in this native image build.");
        }
        return ImageSingletons.lookup(PodSupport.class);
    }

    /**
     * Registers a superclass and factory interface so that they are available to build {@link Pod}s
     * at runtime via {@link Builder#createExtending(Class, Class)}. The provided superclass must be
     * non-abstract, non-final and accessible (usually public and in an exported package). The
     * factory interface consist solely of methods with a return type to which the superclass
     * {@linkplain Class#isAssignableFrom is assignable to} and their parameter list musts match
     * exactly the parameter list of one of the constructors of the superclass.
     * <p>
     * This method can be called multiple times for the same superclass and different factory
     * interfaces, and for the same factory interface and different superclasses.
     */
    void registerSuperclass(ResolvedJavaType superClass, ResolvedJavaType factoryInterface);

    boolean isPodClass(ResolvedJavaType type);

    boolean mustReserveArrayFields(ResolvedJavaType type);
}

@AutomaticallyRegisteredFeature
@Platforms(InternalPlatform.NATIVE_ONLY.class)
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class, other = PartiallyLayerAware.class)
final class PodFeature implements PodSupport, InternalFeature {
    /*
     * Use a dedicated package so generated classes land in the image loader's unnamed module,
     * even when that loader also loads Pod.
     */
    private static final String GENERATED_CLASS_PREFIX = "com.oracle.svm.guest.generated.pod.Pod$$Generated";
    private static final AtomicInteger GENERATED_COUNTER = new AtomicInteger();

    /**
     * JVMCI representation of
     * {@link com.oracle.svm.guest.staging.core.heap.Pod.RuntimeSupport.PodSpec PodSpec} during image
     * generation.
     */
    private record BuildTimePodSpec(ResolvedJavaType superType, ResolvedJavaType factoryType) {
    }

    /**
     * JVMCI representation of
     * {@link com.oracle.svm.guest.staging.core.heap.Pod.RuntimeSupport.PodInfo PodInfo} during image
     * generation.
     */
    private record BuildTimePodInfo(ResolvedJavaType podType, ResolvedJavaMethod factoryConstructor) {
    }

    private final Map<BuildTimePodSpec, BuildTimePodInfo> pods = new ConcurrentHashMap<>();

    /**
     * These classes are ancestors of pod classes which directly inherit from {@link Object}, and so
     * they must reserve space for a length field so subclasses (or the class itself) don't place
     * other fields where the length field must be. If a pod subclasses {@link Object} itself, it is
     * itself included in this set.
     */
    private final Set<ResolvedJavaType> classesNeedingArrayFields = ConcurrentHashMap.newKeySet();

    private JVMCIFeatureAccess.BeforeAnalysisAccess analysisAccess;
    private NativeImageClassLoaderSupport classLoaderSupport;
    private ResolvedJavaMethod registerPodMethod;
    private volatile boolean instantiated = false;
    private boolean sealed = false;

    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return !ImageLayerBuildingSupport.buildingImageLayer();
    }

    @Override
    public void onRegistration(OnRegistrationAccess access) {
        classLoaderSupport = ((OnRegistrationAccessImpl) access).getImageClassLoader().classLoaderSupport;
        ImageSingletons.add(PodSupport.class, this);
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        GuestAccess guestAccess = GuestAccess.get();
        installRuntimeSupport(guestAccess);
        registerSuperclass(guestAccess.lookupType(Object.class), guestAccess.lookupType(Supplier.class));
    }

    private void installRuntimeSupport(GuestAccess guestAccess) {
        ResolvedJavaType supportType = guestAccess.lookupType(Pod.RuntimeSupport.class);
        ResolvedJavaMethod constructor = JVMCIReflectionUtil.getDeclaredConstructor(supportType);
        JavaConstant support = guestAccess.invoke(constructor, null);
        registerPodMethod = guestAccess.lookupMethod(supportType, "registerPod", Class.class, Class.class, Class.class,
                        java.lang.reflect.Constructor.class);
        GuestImageSingletonSupport.add(supportType, support);
    }

    @Override
    public void duringSetup(DuringSetupAccess access) {
        ((DuringSetupAccessImpl) access).registerSubstitutionProcessor(new PodFactorySubstitutionProcessor());
    }

    @Override
    public void beforeAnalysis(Feature.BeforeAnalysisAccess access) {
        analysisAccess = (JVMCIFeatureAccess.BeforeAnalysisAccess) access;
        GuestAccess guestAccess = GuestAccess.get();
        ResolvedJavaType builderType = guestAccess.lookupType(Builder.class);
        ResolvedJavaMethod[] constructors = builderType.getDeclaredConstructors(false);
        analysisAccess.registerJVMCIReachabilityHandler(
                        this::registerAsInstantiated, constructors);
    }

    private void registerAsInstantiated(JVMCIFeatureAccess.DuringAnalysisAccess access) {
        instantiated = true;
        pods.forEach((spec, podInfo) -> registerPodAsInstantiated(access, spec, podInfo));
    }

    private void registerPodAsInstantiated(JVMCIFeatureAccess.BeforeAnalysisAccess access, BuildTimePodSpec spec, BuildTimePodInfo info) {
        access.registerAsInHeap(info.podType());
        registerPod(spec, info);
    }

    private void registerPod(BuildTimePodSpec spec, BuildTimePodInfo info) {
        GuestAccess guestAccess = GuestAccess.get();
        JavaConstant superClass = guestAccess.getProviders().getConstantReflection().asJavaClass(spec.superType());
        JavaConstant factoryInterface = guestAccess.getProviders().getConstantReflection().asJavaClass(spec.factoryType());
        JavaConstant podClass = guestAccess.getProviders().getConstantReflection().asJavaClass(info.podType());
        JavaConstant factoryConstructor = guestAccess.asExecutableConstant(info.factoryConstructor());
        if (superClass == null || factoryInterface == null || podClass == null || factoryConstructor == null) {
            throw UserError.abort("Unable to materialize guest constants for generated Pod %s", info.podType().toJavaName());
        }

        JavaConstant support = GuestImageSingletonSupport.lookup(registerPodMethod.getDeclaringClass());
        guestAccess.invoke(registerPodMethod, support, superClass, factoryInterface, podClass, factoryConstructor);
    }

    @Override
    public void registerSuperclass(ResolvedJavaType superType, ResolvedJavaType factoryType) {
        if (sealed) {
            throw UserError.abort("Pod superclasses can not be registered after analysis has finished");
        }
        ResolvedJavaType superClass = OriginalClassProvider.getOriginalType(superType);
        ResolvedJavaType factoryInterface = OriginalClassProvider.getOriginalType(factoryType);
        BuildTimePodSpec spec = new BuildTimePodSpec(superClass, factoryInterface);
        if (pods.containsKey(spec)) {
            return;
        }
        if (!factoryInterface.isInterface()) {
            throw new IllegalArgumentException("Factory is not an interface: " + factoryInterface);
        }
        GuestAccess guestAccess = GuestAccess.get();
        JavaConstant factoryClass = guestAccess.getProviders().getConstantReflection().asJavaClass(factoryInterface);
        ResolvedJavaMethod[] factoryMethods = guestAccess.asResolvedJavaMethods(guestAccess.invoke(GuestAccess.elements().java_lang_Class_getMethods, factoryClass));
        for (ResolvedJavaMethod method : factoryMethods) {
            ResolvedJavaType returnType = (ResolvedJavaType) method.getSignature().getReturnType(method.getDeclaringClass());
            if (!returnType.isAssignableFrom(superClass)) {
                throw new IllegalArgumentException("The return type of '" + method.format("%H.%n(%p)") + "' is not assignable from '" + superClass.toJavaName() + "'");
            }
            if (findConstructor(superClass, method) == null) {
                throw new IllegalArgumentException("Method '" + method.format("%H.%n(%p)") + "' does not match any constructor in '" + superClass.toJavaName() + "'");
            }
        }
        ResolvedJavaType podType = generatePodClass(superClass);
        ResolvedJavaMethod factoryConstructor = generatePodFactory(podType, factoryInterface, factoryMethods);
        BuildTimePodInfo info = new BuildTimePodInfo(podType, factoryConstructor);
        if (pods.putIfAbsent(spec, info) != null) {
            return; // lost a race with another thread
        }

        if (instantiated) {
            registerPodAsInstantiated(analysisAccess, spec, info);
        }
        ResolvedJavaType objectType = guestAccess.elements.java_lang_Object;
        ResolvedJavaType ancestorType = podType;
        while (!ancestorType.getSuperclass().equals(objectType)) {
            ancestorType = ancestorType.getSuperclass();
        }
        classesNeedingArrayFields.add(ancestorType);
    }

    private static ResolvedJavaMethod findConstructor(ResolvedJavaType type, ResolvedJavaMethod method) {
        Signature signature = method.getSignature();
        ResolvedJavaType[] parameterTypes = new ResolvedJavaType[signature.getParameterCount(false)];
        for (int i = 0; i < parameterTypes.length; i++) {
            parameterTypes[i] = (ResolvedJavaType) signature.getParameterType(i, method.getDeclaringClass());
        }
        return JVMCIReflectionUtil.getDeclaredConstructor(true, type, parameterTypes);
    }

    /**
     * Returns the descriptor for a resolved guest type.
     *
     * @param type the resolved guest type
     * @return the JVM descriptor for {@code type}
     */
    private static ClassDesc classDesc(ResolvedJavaType type) {
        return ClassDesc.ofDescriptor(JVMCIReflectionUtil.getTypeDescriptor(type));
    }

    /**
     * For pods, we need a designated class that (1) is a {@link Hybrid} class and so must never be
     * allocated as an instance class because its {@link LayoutEncoding} describes it as an array
     * and (2) is not subclassed since fields in a subclass would overlap with the array part.
     */
    private ResolvedJavaType generatePodClass(ResolvedJavaType superClass) {
        String className = GENERATED_CLASS_PREFIX + GENERATED_COUNTER.incrementAndGet();

        ClassDesc thisCD = ClassDesc.of(className);
        ClassDesc superCD = classDesc(superClass);

        byte[] data = ClassFile.of().build(thisCD, clb -> {
            clb.withVersion(JAVA_11_VERSION, 0);
            clb.withFlags(ACC_PUBLIC | ACC_SUPER | ACC_SYNTHETIC | ACC_FINAL);
            clb.withSuperclass(superCD);

            ClassDesc hybridCD = classDesc(GuestAccess.get().lookupType(Hybrid.class));
            AnnotationValue byteClassValue = AnnotationValue.ofClass(ClassDesc.ofDescriptor("B"));
            Annotation hybridAnno = Annotation.of(hybridCD, AnnotationElement.of("componentType", byteClassValue));
            clb.with(RuntimeVisibleAnnotationsAttribute.of(hybridAnno));
        });

        ResolvedJavaType podClass = classLoaderSupport.predefineClass(className, data);
        assert podClass.getSuperclass().equals(superClass);
        return podClass;
    }

    /**
     * Generate a concrete subclass of the provided factory interface with dummy methods that are
     * subsequently substituted with {@link PodFactorySubstitutionMethod} to allocate pod instances
     * and invoke the matching superclass constructor on them.
     */
    private ResolvedJavaMethod generatePodFactory(ResolvedJavaType podClass, ResolvedJavaType factoryInterface, ResolvedJavaMethod[] factoryMethods) {
        String name = GENERATED_CLASS_PREFIX + "Factory" + GENERATED_COUNTER.incrementAndGet();

        ClassDesc thisCD = ClassDesc.of(name);
        ClassDesc podCD = classDesc(GuestAccess.get().lookupType(Pod.class));
        ClassDesc objectCD = ConstantDescs.CD_Object;
        ClassDesc factoryIntfCD = classDesc(factoryInterface);

        byte[] data = ClassFile.of().build(thisCD, clb -> {
            clb.withVersion(JAVA_11_VERSION, 0);
            clb.withFlags(ACC_PUBLIC | ACC_SUPER | ACC_SYNTHETIC | ACC_FINAL);
            clb.withSuperclass(objectCD);
            clb.withInterfaceSymbols(factoryIntfCD);

            ClassDesc podFactoryCD = classDesc(GuestAccess.get().lookupType(PodFactory.class));
            AnnotationValue podClassValue = AnnotationValue.ofClass(classDesc(podClass));
            Annotation podFactoryAnno = Annotation.of(podFactoryCD, AnnotationElement.of("podClass", podClassValue));
            clb.with(RuntimeVisibleAnnotationsAttribute.of(podFactoryAnno));

            clb.withField("pod", podCD, fb -> fb.withFlags(ACC_PRIVATE | ACC_FINAL | ACC_SYNTHETIC));

            MethodTypeDesc ctorMtd = MethodTypeDesc.of(ConstantDescs.CD_void, podCD);
            clb.withMethod("<init>", ctorMtd, ACC_PUBLIC | ACC_SYNTHETIC, mb -> {
                mb.withCode(cb -> {
                    cb.aload(0);
                    cb.invokespecial(objectCD, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void));
                    cb.aload(0);
                    cb.aload(1);
                    cb.putfield(thisCD, "pod", podCD);
                    cb.return_();
                });
            });

            for (ResolvedJavaMethod method : factoryMethods) {
                Signature signature = method.getSignature();
                ClassDesc returnCD = classDesc((ResolvedJavaType) signature.getReturnType(method.getDeclaringClass()));
                ClassDesc[] paramCDs = IntStream.range(0, signature.getParameterCount(false))
                                .mapToObj(i -> classDesc((ResolvedJavaType) signature.getParameterType(i, method.getDeclaringClass())))
                                .toArray(ClassDesc[]::new);
                MethodTypeDesc mtd = MethodTypeDesc.of(returnCD, paramCDs);

                String mname = method.getName();
                int flags = ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC;
                clb.withMethod(mname, mtd, flags, mb -> {
                    if (GuestAnnotationAccess.isAnnotationPresent(method, GuestAccess.get().lookupType(DeoptTest.class))) {
                        ClassDesc deoptCD = classDesc(GuestAccess.get().lookupType(DeoptTest.class));
                        mb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(deoptCD)));
                    }
                    mb.withCode(cb -> {
                        cb.aconst_null();
                        cb.areturn();
                    });
                });
            }
        });

        ResolvedJavaType factoryType = classLoaderSupport.predefineClass(name, data);
        assert factoryInterface.isAssignableFrom(factoryType);
        return JVMCIReflectionUtil.getDeclaredConstructor(factoryType, GuestAccess.get().lookupType(Pod.class));
    }

    @Override
    public boolean isPodClass(ResolvedJavaType type) {
        ResolvedJavaType originalType = OriginalClassProvider.getOriginalType(type);
        if ((originalType.getModifiers() & ACC_SYNTHETIC) != 0) {
            for (BuildTimePodInfo info : pods.values()) {
                if (info.podType().equals(originalType)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mustReserveArrayFields(ResolvedJavaType type) {
        return classesNeedingArrayFields.contains(OriginalClassProvider.getOriginalType(type));
    }

    @Override
    public void afterAnalysis(AfterAnalysisAccess access) {
        analysisAccess = null;
        sealed = true;
    }
}
