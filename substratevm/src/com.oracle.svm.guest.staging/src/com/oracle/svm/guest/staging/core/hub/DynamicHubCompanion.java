/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.guest.staging.core.hub;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import java.lang.ref.SoftReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.security.ProtectionDomain;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.guest.staging.BuilderImageLayerBuildingSupport;
import com.oracle.svm.guest.staging.GuestStagingDependencyBridge;
import com.oracle.svm.guest.staging.configure.RuntimeDynamicAccessMetadata;
import com.oracle.svm.guest.staging.core.classinitialization.ClassInitializationInfo;
import com.oracle.svm.guest.staging.core.heap.UnknownObjectField;
import com.oracle.svm.guest.staging.core.heap.UnknownPrimitiveField;
import com.oracle.svm.guest.staging.hub.ClassDefinitionInfo;
import com.oracle.svm.guest.staging.layered.LayeredFieldValue;
import com.oracle.svm.guest.staging.layered.LayeredFieldValueTransformer;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.Uninterruptible;

import jdk.internal.vm.annotation.Stable;
import sun.reflect.annotation.AnnotationType;
import sun.reflect.generics.repository.ClassRepository;

/**
 * Storage for non-critical or mutable data of {@link DynamicHub}.
 *
 * Some of these fields are immutable and moving them to a separate read-only companion class might
 * improve sharing between isolates and processes, but could increase image size.
 */
public final class DynamicHubCompanion {
    /** Field used for module information access at run-time. */
    final Module module;

    /**
     * The hub for the superclass, or null if an interface, a primitive type, or
     * {@link java.lang.Object}.
     *
     * @see Class#getSuperclass()
     */
    final DynamicHub superHub;

    /** Source file name if known; null otherwise. */
    final String sourceFileName;

    /** The {@link Modifier modifiers} of this class. */
    final int modifiers;

    /**
     * The class that serves as the host for the nest. All nestmates have the same host. Initially
     * set to {@code null} for runtime-loaded classes.
     */
    @Stable Class<?> nestHost;

    /** The simple binary name of this class, as returned by {@code Class.getSimpleBinaryName0}. */
    final String simpleBinaryName;

    /**
     * The class that declares this class, as returned by {@code Class.getDeclaringClass0} or an
     * exception that happened at image-build time.
     */
    Object declaringClass;

    final String signature;

    /** Similar to {@code DynamicHub.flags}, but set later during the image build. */
    @UnknownPrimitiveField(availability = BuildPhaseProvider.AfterHostedUniverse.class) //
    @LayeredFieldValue(transformer = JNIAccessibleFlagTransformer.class) //
    @Stable byte additionalFlags;

    //
    /**
     * The hub for an array of this type, or null if the array type has been determined as
     * uninstantiated by the static analysis. In layered builds, it is possible for this value to be
     * initially set to null and then updated in a subsequent layer.
     */
    @LayeredFieldValue(transformer = ArrayHubTransformer.class) @Stable DynamicHub arrayHub;

    /**
     * The interfaces that this class implements. Either null (no interfaces), a {@link DynamicHub}
     * (one interface), or a {@link DynamicHub}[] array (more than one interface).
     */
    @Stable Object interfacesEncoding;

    /**
     * Reference to a list of enum values for subclasses of {@link Enum}; null otherwise.
     */
    @Stable Object enumConstantsReference;

    /**
     * Back link to the SubstrateType used by the substrate meta access. Only used for the subset of
     * types for which a SubstrateType exists.
     */
    @UnknownObjectField(availability = BuildPhaseProvider.AfterAnalysis.class, fullyQualifiedTypes = "com.oracle.svm.graal.meta.SubstrateType", canBeNull = true) //
    @Stable DynamicHubProvider metaType;

    /**
     * Metadata for running class initializers at run time. Refers to a singleton marker object for
     * classes/interfaces already initialized during image generation, i.e., this field is never
     * null at run time.
     */
    @Stable ClassInitializationInfo classInitializationInfo;

    /**
     * Metadata for querying the reflection data. When using layered images this field is always
     * null and should not be queried. Instead, use {@code LayeredReflectionMetadataSingleton}.
     */
    @UnknownObjectField(canBeNull = true, fullyQualifiedTypes = "com.oracle.svm.core.hub.ImageReflectionMetadata", availability = BuildPhaseProvider.AfterCompilation.class) //
    @Stable ReflectionMetadata reflectionMetadata;

    /** Encoded compact image reflection metadata for non-layered image classes. */
    @UnknownPrimitiveField(availability = BuildPhaseProvider.AfterCompilation.class) //
    @Stable int encodedReflectionMetadata;

    @UnknownObjectField(canBeNull = true, fullyQualifiedTypes = "com.oracle.svm.core.hub.ImageDynamicHubMetadata", availability = BuildPhaseProvider.AfterCompilation.class) //
    @Stable DynamicHubMetadata hubMetadata;

    @Platforms(Platform.HOSTED_ONLY.class) //
    @Stable DynamicHub dynamicHub;

    /**
     * Classloader used for loading this class. Most classes have the correct class loader set
     * already at image build time. {@code PredefinedClassesSupport} predefined classes get their
     * classloader only at run time, before "loading" the field value is
     * {@link DynamicHub#NO_CLASS_LOADER}.
     */
    Object classLoader;
    DynamicHubProvider interpreterType;

    String packageName;
    ProtectionDomain protectionDomain;
    ClassRepository genericInfo;
    SoftReference<Target_java_lang_Class_ReflectionData<?>> reflectionData;
    AnnotationType annotationType;
    @UnknownObjectField(fullyQualifiedTypes = "java.lang.Class$AnnotationData", canBeNull = true, availability = BuildPhaseProvider.AfterCompilation.class) //
    Object annotationData;
    Constructor<?> cachedConstructor;
    Object jfrEventConfiguration;
    @Stable RuntimeDynamicAccessMetadata dynamicAccess;
    @Stable RuntimeDynamicAccessMetadata canUnsafeAllocate;
    Object classData;

    @Platforms(Platform.HOSTED_ONLY.class)
    static DynamicHubCompanion createHosted(Module module, DynamicHub superHub, String sourceFileName, int modifiers,
                    Object classLoader, Class<?> nestHost, String simpleBinaryName, Object declaringClass, String signature, Object classData, DynamicHub dynamicHub) {
        return new DynamicHubCompanion(module, superHub, sourceFileName, modifiers, classLoader, nestHost, simpleBinaryName, declaringClass, signature, classData, dynamicHub);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    private DynamicHubCompanion(Module module, DynamicHub superHub, String sourceFileName, int modifiers,
                    Object classLoader, Class<?> nestHost, String simpleBinaryName, Object declaringClass, String signature, Object classData, DynamicHub dynamicHub) {
        this(module, superHub, sourceFileName, modifiers, classLoader, nestHost, simpleBinaryName, declaringClass, signature, classData, (ProtectionDomain) null);
        this.dynamicHub = dynamicHub;
    }

    static DynamicHubCompanion createAtRuntime(Module module, DynamicHub superHub, String sourceFileName, int modifiers,
                    ClassLoader classLoader, String simpleBinaryName, Object declaringClass, String signature, ClassDefinitionInfo info) {
        assert GuestStagingDependencyBridge.singleton().isRuntimeClassLoadingSupported();
        return new DynamicHubCompanion(module, superHub, sourceFileName, modifiers, classLoader, info.dynamicNest, simpleBinaryName, declaringClass, signature, info.classData, info.protectionDomain);
    }

    private DynamicHubCompanion(Module module, DynamicHub superHub, String sourceFileName, int modifiers,
                    Object classLoader, Class<?> nestHost, String simpleBinaryName, Object declaringClass, String signature, Object classData, ProtectionDomain protectionDomain) {
        this.module = module;
        this.superHub = superHub;
        this.sourceFileName = sourceFileName;
        this.modifiers = modifiers;
        this.nestHost = nestHost;
        this.simpleBinaryName = simpleBinaryName;
        this.declaringClass = declaringClass;
        this.signature = signature;

        this.classLoader = classLoader;
        this.classData = classData;
        this.protectionDomain = protectionDomain;
    }

    public DynamicHubProvider getMetaType() {
        return metaType;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void setMetaType(DynamicHubProvider value) {
        this.metaType = value;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public DynamicHubProvider getInterpreterType() {
        return interpreterType;
    }

    public void setInterpreterType(DynamicHubProvider value) {
        this.interpreterType = value;
    }

    public DynamicHubMetadata getHubMetadata() {
        return hubMetadata;
    }

    public ReflectionMetadata getReflectionMetadata() {
        return reflectionMetadata;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void setEncodedReflectionMetadata(int value) {
        encodedReflectionMetadata = value;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public Object getAnnotationDataHosted() {
        return annotationData;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void setAnnotationDataHosted(Object value) {
        annotationData = value;
    }

    public void setHubMetadata(DynamicHubMetadata hubMetadata) {
        this.hubMetadata = hubMetadata;
    }

    public void setReflectionMetadata(ReflectionMetadata reflectionMetadata) {
        this.reflectionMetadata = reflectionMetadata;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public DynamicHub getDynamicHub() {
        return dynamicHub;
    }

    /**
     * In layered builds it is possible for a {@link DynamicHubCompanion#arrayHub} to become
     * reachable in a later layer than the layer in which the companion is installed in. When this
     * happens we must update the companion's field to point to the newly installed value.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    static class ArrayHubTransformer extends LayeredFieldValueTransformer<DynamicHubCompanion> {
        boolean appLayer = BuilderImageLayerBuildingSupport.buildingApplicationLayer();

        @Override
        public boolean isValueAvailable(DynamicHubCompanion receiver) {
            /*
             * As soon as we have a non-null value we set the field. Otherwise, once the ready for
             * compilation phase has been reached no new dynamic hubs will be added and the value
             * can set.
             */
            return receiver.arrayHub != null || BuildPhaseProvider.isReadyForCompilation();
        }

        @Override
        public Result transform(DynamicHubCompanion receiver) {
            /*
             * When there is a concrete array hub value, then no update is needed in later layers.
             * However, when both the value is null and we are not in the application layer, then we
             * may update the value in a later layer.
             */
            return new Result(receiver.arrayHub, receiver.arrayHub == null && !appLayer);
        }

        @Override
        public boolean isUpdateAvailable(DynamicHubCompanion receiver) {
            /* A concrete new value has been found. */
            return receiver.arrayHub != null;
        }

        @Override
        public Result update(DynamicHubCompanion receiver) {
            assert receiver.arrayHub != null : "update should only be called when a valid arrayHub is available";
            return new Result(receiver.arrayHub, false);
        }
    }

    /**
     * A class installed in an earlier layer can be registered for JNI access in a later layer. In
     * that case, update the already installed companion with the newly set JNI-accessible bit.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    static class JNIAccessibleFlagTransformer extends LayeredFieldValueTransformer<DynamicHubCompanion> {
        boolean appLayer = BuilderImageLayerBuildingSupport.buildingApplicationLayer();

        @Override
        public boolean isValueAvailable(@SuppressWarnings("unused") DynamicHubCompanion receiver) {
            return BuildPhaseProvider.isReadyForCompilation();
        }

        @Override
        public Result transform(DynamicHubCompanion receiver) {
            boolean jniAccessible = DynamicHub.isJNIAccessibleFlagSet(receiver.additionalFlags);
            return new Result(receiver.additionalFlags, !jniAccessible && !appLayer);
        }

        @Override
        public boolean isUpdateAvailable(DynamicHubCompanion receiver) {
            /*
             * Wait until setSharedData has finalized the instantiated bit before caching the
             * one-shot update result for the complete additionalFlags field.
             */
            return BuildPhaseProvider.isReadyForCompilation() && DynamicHub.isJNIAccessibleFlagSet(receiver.additionalFlags);
        }

        @Override
        public Result update(DynamicHubCompanion receiver) {
            assert DynamicHub.isJNIAccessibleFlagSet(receiver.additionalFlags) : "update should only be called when JNI accessibility was enabled";
            return new Result(receiver.additionalFlags, false);
        }
    }
}
