/*
 * Copyright (c) 2025, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.hub;

import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.CLASS_ACCESS_FLAGS_MASK;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.NO_DATA;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.function.BiFunction;
import java.util.function.IntFunction;

import org.graalvm.collections.EconomicSet;
import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.guest.staging.configure.RuntimeDynamicAccessMetadata;
import com.oracle.svm.guest.staging.core.heap.UnknownPrimitiveField;
import com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.ReflectionMetadata;

/**
 * Instances of this class are used to represent the reflection metadata for Dynamic hubs prepared
 * at build time and included in the image. For dynamic hubs loaded dynamically at runtime
 * {@link RuntimeReflectionMetadata} is used.
 * <p>
 * The image lookup operations were extracted from {@link DynamicHub}. They select and combine image
 * metadata and decode its compact representation. The hub retains its caches, registration checks,
 * and dispatch between image metadata and metadata for runtime-loaded classes. These operations
 * query metadata for the runtime world; they are not builder reflection over guest-owned class
 * mirrors.
 * <p>
 * The builder-side bridge currently routes these runtime-world lookup operations to this
 * implementation. This transitional access reflects the implementation's dependencies on image
 * encoding and image-layer storage. Once the complete lookup implementation and its storage
 * dependencies are guest-accessible, the hub can call these operations directly and the
 * corresponding bridge methods can be removed. This does not require moving the lookup bodies back
 * into {@link DynamicHub}; image metadata selection, merging, and decoding remain separate from hub
 * state and runtime-loaded metadata dispatch.
 */
public final class ImageReflectionMetadata implements ReflectionMetadata {
    @UnknownPrimitiveField(availability = BuildPhaseProvider.CompileQueueFinished.class)//
    final int fieldsEncodingIndex;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.CompileQueueFinished.class)//
    final int methodsEncodingIndex;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.CompileQueueFinished.class)//
    final int constructorsEncodingIndex;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.CompileQueueFinished.class)//
    final int recordComponentsEncodingIndex;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.CompileQueueFinished.class)//
    final int dynamicAccessIndex;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.CompileQueueFinished.class)//
    final int unsafeAllocatedIndex;

    @UnknownPrimitiveField(availability = BuildPhaseProvider.CompileQueueFinished.class)//
    final int classFlags;

    ImageReflectionMetadata(int fieldsEncodingIndex, int methodsEncodingIndex, int constructorsEncodingIndex, int recordComponentsEncodingIndex, int dynamicAccessIndex, int unsafeAllocatedIndex,
                    int classFlags) {
        this.fieldsEncodingIndex = fieldsEncodingIndex;
        this.methodsEncodingIndex = methodsEncodingIndex;
        this.constructorsEncodingIndex = constructorsEncodingIndex;
        this.recordComponentsEncodingIndex = recordComponentsEncodingIndex;
        this.dynamicAccessIndex = dynamicAccessIndex;
        this.unsafeAllocatedIndex = unsafeAllocatedIndex;
        this.classFlags = classFlags;
    }

    static int encode(int fieldsEncodingIndex, int methodsEncodingIndex, int constructorsEncodingIndex, int recordComponentsEncodingIndex, int dynamicAccessIndex,
                    int unsafeAllocationIndex, int classFlags, int defaultClassFlags) {
        return ImageReflectionMetadataEncoding.encode(fieldsEncodingIndex, methodsEncodingIndex, constructorsEncodingIndex, recordComponentsEncodingIndex, dynamicAccessIndex, unsafeAllocationIndex,
                        classFlags, defaultClassFlags);
    }

    static boolean hasMetadata(int encodedReflectionMetadata) {
        return ImageReflectionMetadataEncoding.hasMetadata(encodedReflectionMetadata);
    }

    static int getClassFlags(int encodedReflectionMetadata, int defaultClassFlags) {
        return ImageReflectionMetadataEncoding.getClassFlags(encodedReflectionMetadata, defaultClassFlags);
    }

    public static boolean isImageClassFlagSet(DynamicHub hub, int encoded, int mask) {
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            for (var reflectionMetadataSingleton : LayeredReflectionMetadataSingleton.singletons()) {
                ReflectionMetadata metadata = reflectionMetadataSingleton.getReflectionMetadata(hub);
                if (metadata != null && (metadata.getClassFlags() & mask) != 0) {
                    return true;
                }
            }
            return false;
        }
        return hasMetadata(encoded) && (getClassFlags(encoded, 0) & mask) != 0;
    }

    public static int getImageClassAccessFlags(DynamicHub hub, int encoded, int modifiers) {
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            int classAccessFlags = 0;
            for (var reflectionMetadataSingleton : LayeredReflectionMetadataSingleton.singletons()) {
                ImageReflectionMetadata metadata = reflectionMetadataSingleton.getReflectionMetadata(hub);
                classAccessFlags |= metadata != null ? (metadata.classFlags & CLASS_ACCESS_FLAGS_MASK) : modifiers;
            }
            return classAccessFlags;
        }
        if (hasMetadata(encoded)) {
            return getClassFlags(encoded, modifiers) & CLASS_ACCESS_FLAGS_MASK;
        }
        return modifiers;
    }

    static RuntimeDynamicAccessMetadata getDynamicAccessMetadata(int encodedReflectionMetadata, int layerNum) {
        return ImageReflectionMetadataEncoding.getDynamicAccessMetadata(encodedReflectionMetadata, layerNum);
    }

    static RuntimeDynamicAccessMetadata getUnsafeAllocationMetadata(int encodedReflectionMetadata, int layerNum) {
        return ImageReflectionMetadataEncoding.getUnsafeAllocationMetadata(encodedReflectionMetadata, layerNum);
    }

    public static RuntimeDynamicAccessMetadata getImageDynamicAccessMetadata(DynamicHub hub, int encoded) {
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            var singletons = LayeredReflectionMetadataSingleton.singletons();
            for (int layerNum = 0; layerNum < singletons.length; ++layerNum) {
                ImageReflectionMetadata metadata = singletons[layerNum].getReflectionMetadata(hub);
                if (metadata != null && metadata.dynamicAccessIndex != NO_DATA) {
                    return metadata.getDynamicAccessMetadata(hub, layerNum);
                }
            }
            return null;
        }
        return getDynamicAccessMetadata(encoded, hub.getLayerId());
    }

    public static RuntimeDynamicAccessMetadata getImageUnsafeAllocationMetadata(DynamicHub hub, int encoded) {
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            var singletons = LayeredReflectionMetadataSingleton.singletons();
            for (int layerNum = 0; layerNum < singletons.length; ++layerNum) {
                ImageReflectionMetadata metadata = singletons[layerNum].getReflectionMetadata(hub);
                if (metadata != null && metadata.unsafeAllocatedIndex != NO_DATA) {
                    return metadata.getUnsafeAllocationMetadata(hub, layerNum);
                }
            }
            return null;
        }
        return getUnsafeAllocationMetadata(encoded, hub.getLayerId());
    }

    static Field[] getDeclaredFields(int encodedReflectionMetadata, DynamicHub declaringClass, boolean publicOnly, int layerNum) {
        return ImageReflectionMetadataEncoding.getDeclaredFields(encodedReflectionMetadata, declaringClass, publicOnly, layerNum);
    }

    static Method[] getDeclaredMethods(int encodedReflectionMetadata, DynamicHub declaringClass, boolean publicOnly, int layerNum) {
        return ImageReflectionMetadataEncoding.getDeclaredMethods(encodedReflectionMetadata, declaringClass, publicOnly, layerNum);
    }

    static Constructor<?>[] getDeclaredConstructors(int encodedReflectionMetadata, DynamicHub declaringClass, boolean publicOnly, int layerNum) {
        return ImageReflectionMetadataEncoding.getDeclaredConstructors(encodedReflectionMetadata, declaringClass, publicOnly, layerNum);
    }

    public static Field[] getImageDeclaredFields(DynamicHub hub, int encoded, boolean publicOnly) {
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            return getLayeredElements(hub, (metadata, layerNum) -> metadata.getDeclaredFields(hub, publicOnly, layerNum), Field[]::new);
        }
        return getDeclaredFields(encoded, hub, publicOnly, 0);
    }

    public static Method[] getImageDeclaredMethods(DynamicHub hub, int encoded, boolean publicOnly) {
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            return getLayeredElements(hub, (metadata, layerNum) -> metadata.getDeclaredMethods(hub, publicOnly, layerNum), Method[]::new);
        }
        return getDeclaredMethods(encoded, hub, publicOnly, 0);
    }

    public static Constructor<?>[] getImageDeclaredConstructors(DynamicHub hub, int encoded, boolean publicOnly) {
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            return getLayeredElements(hub, (metadata, layerNum) -> metadata.getDeclaredConstructors(hub, publicOnly, layerNum), Constructor<?>[]::new);
        }
        return getDeclaredConstructors(encoded, hub, publicOnly, 0);
    }

    private static <T> T[] getLayeredElements(DynamicHub hub, BiFunction<ReflectionMetadata, Integer, T[]> elementsAccessor, IntFunction<T[]> generator) {
        EconomicSet<T> elements = EconomicSet.create();
        var layeredReflectionMetadata = LayeredReflectionMetadataSingleton.singletons();
        for (int layerNum = layeredReflectionMetadata.length - 1; layerNum >= 0; layerNum--) {
            ReflectionMetadata metadata = layeredReflectionMetadata[layerNum].getReflectionMetadata(hub);
            if (metadata != null) {
                T[] layerElements = elementsAccessor.apply(metadata, layerNum);
                elements.addAll(Arrays.asList(layerElements));
            }
        }
        return elements.toArray(generator.apply(elements.size()));
    }

    public static RecordComponent[] getImageRecordComponents(DynamicHub hub, int encoded) {
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            LayeredReflectionMetadataSingleton[] singletons = LayeredReflectionMetadataSingleton.singletons();
            for (int layerNum = singletons.length - 1; layerNum >= 0; --layerNum) {
                ImageReflectionMetadata reflectionMetadata = singletons[layerNum].getReflectionMetadata(hub);
                if (reflectionMetadata != null && reflectionMetadata.recordComponentsEncodingIndex != NO_DATA) {
                    return ImageSingletons.lookup(RuntimeMetadataDecoder.class).parseRecordComponents(DynamicHub.toClass(hub), reflectionMetadata.recordComponentsEncodingIndex, layerNum);
                }
            }
            /* See ReflectionDataBuilder.buildRecordComponents() for details. */
            throw DynamicHub.recordsNotAvailable(hub);
        }
        if (!hasMetadata(encoded)) {
            /* See ReflectionDataBuilder.buildRecordComponents() for details. */
            throw DynamicHub.recordsNotAvailable(hub);
        }
        return getRecordComponents(encoded, hub, 0);
    }

    static RecordComponent[] getRecordComponents(int encodedReflectionMetadata, DynamicHub declaringClass, int layerNum) {
        return ImageReflectionMetadataEncoding.getRecordComponents(encodedReflectionMetadata, declaringClass, layerNum);
    }

    @Override
    public int getClassFlags() {
        return classFlags;
    }

    @Override
    public Field[] getDeclaredFields(DynamicHub declaringClass, boolean publicOnly, int layerNum) {
        if (fieldsEncodingIndex == NO_DATA) {
            return new Field[0];
        }
        return ImageSingletons.lookup(RuntimeMetadataDecoder.class).parseFields(DynamicHub.toClass(declaringClass), fieldsEncodingIndex, publicOnly, layerNum);
    }

    @Override
    public Method[] getDeclaredMethods(DynamicHub declaringClass, boolean publicOnly, int layerNum) {
        if (methodsEncodingIndex == NO_DATA) {
            return new Method[0];
        }
        return ImageSingletons.lookup(RuntimeMetadataDecoder.class).parseMethods(DynamicHub.toClass(declaringClass), methodsEncodingIndex, publicOnly, layerNum);
    }

    @Override
    public Constructor<?>[] getDeclaredConstructors(DynamicHub declaringClass, boolean publicOnly, int layerNum) {
        if (constructorsEncodingIndex == NO_DATA) {
            return new Constructor<?>[0];
        }
        return ImageSingletons.lookup(RuntimeMetadataDecoder.class).parseConstructors(DynamicHub.toClass(declaringClass), constructorsEncodingIndex, publicOnly, layerNum);
    }

    @Override
    public RecordComponent[] getRecordComponents(DynamicHub declaringClass, int layerNum) {
        if (recordComponentsEncodingIndex == NO_DATA) {
            /* See ReflectionDataBuilder.buildRecordComponents() for details. */
            throw DynamicHub.recordsNotAvailable(declaringClass);
        }
        return ImageSingletons.lookup(RuntimeMetadataDecoder.class).parseRecordComponents(DynamicHub.toClass(declaringClass), recordComponentsEncodingIndex, layerNum);
    }

    @Override
    public RuntimeDynamicAccessMetadata getDynamicAccessMetadata(DynamicHub dynamicHub, int layerNum) {
        if (dynamicAccessIndex == NO_DATA) {
            return null;
        }
        return ImageSingletons.lookup(RuntimeMetadataDecoder.class).parseDynamicAccessMetadata(dynamicAccessIndex, layerNum);
    }

    @Override
    public RuntimeDynamicAccessMetadata getUnsafeAllocationMetadata(DynamicHub dynamicHub, int layerNum) {
        if (unsafeAllocatedIndex == NO_DATA) {
            return null;
        }
        return ImageSingletons.lookup(RuntimeMetadataDecoder.class).parseDynamicAccessMetadata(unsafeAllocatedIndex, layerNum);
    }
}
