/*
 * Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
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

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import com.oracle.graal.pointsto.ObjectScanner.OtherReason;
import com.oracle.graal.pointsto.ObjectScanner.ScanReason;
import com.oracle.graal.pointsto.heap.ImageHeapConstant;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.fieldvaluetransformer.FieldValueTransformerWithAvailability;
import com.oracle.svm.core.fieldvaluetransformer.JavaConstantWrapper;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.hub.RuntimeClassLoading;
import com.oracle.svm.core.jdk.ResourceLoaderKeys;
import com.oracle.svm.hosted.imagelayer.CrossLayerConstantRegistry;
import com.oracle.svm.hosted.jdk.HostedClassLoaderPackageManagement;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.shared.util.BasedOnJDKFile;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.JVMCIFieldValueTransformer;
import com.oracle.svm.util.JVMCIReflectionUtil;

import jdk.internal.loader.ClassLoaders;
import jdk.vm.ci.meta.JavaConstant;

@AutomaticallyRegisteredFeature
public class ClassLoaderFeature implements InternalFeature {

    private static final String APP_PACKAGE_KEY_NAME = "ClassLoader.Packages#App";
    private static final String PLATFORM_PACKAGE_KEY_NAME = "ClassLoader.Packages#Platform";
    private static final String BOOT_PACKAGE_KEY_NAME = "ClassLoader.Packages#Boot";
    private static final NativeImageSystemClassLoader nativeImageSystemClassLoader = NativeImageSystemClassLoader.singleton();

    /**
     * Field {@link NativeImageSystemClassLoader#defaultSystemClassLoader} contains the original
     * {@code jdk.internal.loader.ClassLoaders.AppClassLoader} of the VM that runs the builder. This
     * is what we want in the image.
     */
    private static final ClassLoader appClassLoader = nativeImageSystemClassLoader.defaultSystemClassLoader;

    private static final ClassLoader platformClassLoader = ClassLoaders.platformClassLoader();
    private static final ClassLoader bootClassLoader = BootLoaderSupport.getBootLoader();

    public static ClassLoader getRuntimeClassLoader(ClassLoader original) {
        if (replaceWithAppClassLoader(original)) {
            return appClassLoader;
        }

        return original;
    }

    private static boolean replaceWithAppClassLoader(ClassLoader loader) {
        if (loader == nativeImageSystemClassLoader) {
            return true;
        }
        if (nativeImageSystemClassLoader.isNativeImageClassLoader(loader)) {
            return true;
        }
        return false;
    }

    private Object runtimeClassLoaderObjectReplacer(Object replaceCandidate) {
        if (replaceCandidate instanceof ClassLoader loader) {
            return getRuntimeClassLoader(loader);
        }
        return replaceCandidate;
    }

    JavaConstant replaceClassLoadersWithLayerConstant(CrossLayerConstantRegistry registry, Object object) {
        if (object instanceof ClassLoader loader) {
            if (replaceWithAppClassLoader(loader) || loader == appClassLoader) {
                return registry.getConstant(ResourceLoaderKeys.APP);
            } else if (loader == platformClassLoader) {
                return registry.getConstant(ResourceLoaderKeys.PLATFORM);
            } else if (loader == bootClassLoader) {
                return registry.getConstant(ResourceLoaderKeys.BOOT);
            } else if (HostedClassLoaderPackageManagement.isGeneratedSerializationClassLoader(loader)) {
                return registry.getConstant(HostedClassLoaderPackageManagement.getClassLoaderSerializationLookupKey(loader));
            } else {
                throw VMError.shouldNotReachHere("Currently unhandled class loader seen in extension layer: %s", loader);
            }
        }

        return null;
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        ResourceLoaderKeys.initializeHostedResourceLoaderSupport(appClassLoader, platformClassLoader, bootClassLoader, ClassLoaderFeature::getRuntimeClassLoader);
    }

    @Override
    public void duringSetup(DuringSetupAccess access) {
        var packageManager = HostedClassLoaderPackageManagement.singleton();
        var registry = CrossLayerConstantRegistry.singletonOrNull();
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            packageManager.initialize(appClassLoader, registry);
        }

        var accessImpl = (FeatureImpl.DuringSetupAccessImpl) access;
        if (ImageLayerBuildingSupport.firstImageBuild()) {
            access.registerObjectReplacer(this::runtimeClassLoaderObjectReplacer);
            if (ImageLayerBuildingSupport.buildingInitialLayer()) {
                accessImpl.registerObjectReachabilityHandler(classLoader -> {
                    if (HostedClassLoaderPackageManagement.isGeneratedSerializationClassLoader(classLoader)) {
                        registry.registerHeapConstant(HostedClassLoaderPackageManagement.getClassLoaderSerializationLookupKey(classLoader), classLoader);
                    }
                }, ClassLoader.class);
            }
        } else {
            var hostedValuesProvider = accessImpl.getUniverse().getHostedValuesProvider();
            // JVMCI migration blocked by GR-72593: Migrate ClassLoaderFeature to terminus
            accessImpl.registerJVMCIObjectToConstantReplacer(constant -> (ImageHeapConstant) replaceClassLoadersWithLayerConstant(registry,
                            hostedValuesProvider.asObject(Object.class, constant)));
            // relink packages defined in the prior layers
            accessImpl.registerJVMCIObjectToConstantReplacer(constant -> packageManager.replaceWithPriorLayerPackage(
                            hostedValuesProvider.asObject(Object.class, constant)));
        }
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        var config = (FeatureImpl.BeforeAnalysisAccessImpl) access;
        var parallelLoaders = new ParallelLoaderTypesTransformer(config.getHostVM());
        parallelLoaders.reachableTypes.add(ClassLoader.class);
        access.registerFieldValueTransformer(ReflectionUtil.lookupField(ReflectionUtil.lookupClass("java.lang.ClassLoader$ParallelLoaders"), "loaderTypes"), parallelLoaders);
        access.registerSubtypeReachabilityHandler((_, type) -> parallelLoaders.reachableTypes.add(type), ClassLoader.class);
        var packagesField = JVMCIReflectionUtil.getUniqueDeclaredField(GuestAccess.get().lookupType(ClassLoader.class), "packages");
        if (!ImageLayerBuildingSupport.buildingImageLayer()) {
            config.registerFieldValueTransformer(packagesField, new TraditionalPackageMapTransformer());
        } else {
            if (ImageLayerBuildingSupport.buildingInitialLayer()) {
                config.registerFieldValueTransformer(packagesField, new InitialLayerPackageMapTransformer());
            } else {
                config.registerFieldValueTransformer(packagesField, new ExtensionLayerPackageMapTransformer());
            }
        }

        if (ImageLayerBuildingSupport.buildingInitialLayer()) {
            /*
             * Note we cannot register these heap constants until the field value transformer has
             * been registered. Otherwise there is a race between this feature and
             * ObservableImageHeapMapProviderImpl#beforeAnalysis, as during heap scanning all
             * fieldValueInterceptors will be computed for the scanned objects.
             */
            var registry = CrossLayerConstantRegistry.singletonOrNull();
            registry.registerHeapConstant(ResourceLoaderKeys.APP, appClassLoader);
            registry.registerHeapConstant(ResourceLoaderKeys.PLATFORM, platformClassLoader);
            registry.registerHeapConstant(ResourceLoaderKeys.BOOT, bootClassLoader);
            registry.registerFutureHeapConstant(APP_PACKAGE_KEY_NAME, config.getMetaAccess().lookupJavaType(ConcurrentHashMap.class));
            registry.registerFutureHeapConstant(PLATFORM_PACKAGE_KEY_NAME, config.getMetaAccess().lookupJavaType(ConcurrentHashMap.class));
            registry.registerFutureHeapConstant(BOOT_PACKAGE_KEY_NAME, config.getMetaAccess().lookupJavaType(ConcurrentHashMap.class));
        }

        if (ImageLayerBuildingSupport.buildingApplicationLayer()) {
            /*
             * We need to scan this because the final package info cannot be installed until after
             * analysis has completed.
             */
            ScanReason reason = new OtherReason("Manual rescan triggered from " + ClassLoaderFeature.class);
            config.rescanObject(HostedClassLoaderPackageManagement.singleton().getPriorAppClassLoaderPackages(), reason);
            config.rescanObject(HostedClassLoaderPackageManagement.singleton().getPriorPlatformClassLoaderPackages(), reason);
            config.rescanObject(HostedClassLoaderPackageManagement.singleton().getPriorBootClassLoaderPackages(), reason);
        }
    }

    @Override
    public void afterAnalysis(AfterAnalysisAccess access) {
        // Register the future constant
        if (ImageLayerBuildingSupport.buildingApplicationLayer()) {
            var registry = CrossLayerConstantRegistry.singletonOrNull();
            registry.finalizeFutureHeapConstant(APP_PACKAGE_KEY_NAME, HostedClassLoaderPackageManagement.singleton().getAppClassLoaderPackages());
            registry.finalizeFutureHeapConstant(PLATFORM_PACKAGE_KEY_NAME, HostedClassLoaderPackageManagement.singleton().getPlatformClassLoaderPackages());
            registry.finalizeFutureHeapConstant(BOOT_PACKAGE_KEY_NAME, HostedClassLoaderPackageManagement.singleton().getBootClassLoaderPackages());
        }
    }

    /// Preserve registrations for image-resident classes without retaining the builder's loaders.
    /// Runtime-initialized classes register when their class initializer runs in the image.
    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jvmci-25.6-b27/src/java.base/share/classes/java/lang/ClassLoader.java#L247-L287")
    private static final class ParallelLoaderTypesTransformer implements FieldValueTransformerWithAvailability {
        private final SVMHost hostVM;
        private final Set<Class<?>> reachableTypes = ConcurrentHashMap.newKeySet();

        private ParallelLoaderTypesTransformer(SVMHost hostVM) {
            this.hostVM = hostVM;
        }

        @Override
        public boolean isAvailable() {
            return !RuntimeClassLoading.isSupported() || BuildPhaseProvider.isHostedUniverseBuilt();
        }

        @Override
        public Object transform(Object receiver, Object originalValue) {
            Set<Class<?>> result = Collections.newSetFromMap(new WeakHashMap<>());
            if (RuntimeClassLoading.isSupported()) {
                Set<?> registeredTypes = (Set<?>) originalValue;
                synchronized (registeredTypes) {
                    for (Class<?> type : reachableTypes) {
                        if (registeredTypes.contains(type) && hostVM.dynamicHub(type).getClassInitializationInfo().isBuildTimeInitialized()) {
                            result.add(type);
                        }
                    }
                }
            }
            return result;
        }
    }

    abstract static class PackageMapTransformer implements FieldValueTransformerWithAvailability {
        // JVMCI migration blocked by GR-72593: Migrate ClassLoaderFeature to terminus

        @Override
        public boolean isAvailable() {
            return BuildPhaseProvider.isHostedUniverseBuilt();
        }

        Object doTransform(Object receiver, Object originalValue) {
            assert receiver instanceof ClassLoader : receiver;
            assert originalValue instanceof ConcurrentHashMap : "Underlying representation has changed: " + originalValue;

            /* Retrieving initial package state for this class loader. */
            ConcurrentHashMap<String, Package> packages = HostedClassLoaderPackageManagement.singleton().getRegisteredPackages((ClassLoader) receiver);
            /* If no package state is available then we must create a clean state. */
            return packages == null ? new ConcurrentHashMap<>() : packages;
        }
    }

    static final class TraditionalPackageMapTransformer extends PackageMapTransformer {

        @Override
        public Object transform(Object receiver, Object originalValue) {
            return doTransform(receiver, originalValue);
        }
    }

    static final class InitialLayerPackageMapTransformer extends PackageMapTransformer {
        final CrossLayerConstantRegistry registry = CrossLayerConstantRegistry.singletonOrNull();

        @Override
        public Object transform(Object receiver, Object originalValue) {
            if (receiver == appClassLoader) {
                /*
                 * This map will be assigned within the application layer. Within this layer we
                 * register a relocatable constant.
                 */
                return new JavaConstantWrapper(registry.getConstant(APP_PACKAGE_KEY_NAME));
            } else if (receiver == platformClassLoader) {
                return new JavaConstantWrapper(registry.getConstant(PLATFORM_PACKAGE_KEY_NAME));
            } else if (receiver == bootClassLoader) {
                return new JavaConstantWrapper(registry.getConstant(BOOT_PACKAGE_KEY_NAME));
            }

            return doTransform(receiver, originalValue);
        }
    }

    static class ExtensionLayerPackageMapTransformer implements JVMCIFieldValueTransformer {

        @Override
        public JavaConstant transform(JavaConstant receiver, JavaConstant originalValue) {
            throw VMError.shouldNotReachHere("No classloaders should be installed in extension layers: %s", receiver);
        }
    }
}
