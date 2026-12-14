/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.locks;

import com.oracle.graal.pointsto.heap.ImageHeapScanner;
import com.oracle.svm.core.GuestImageSingletonSupport;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.guest.staging.core.locks.VMCondition;
import com.oracle.svm.guest.staging.core.locks.VMLockSupport;
import com.oracle.svm.guest.staging.core.locks.VMLockingPrimitive;
import com.oracle.svm.guest.staging.core.locks.VMMutex;
import com.oracle.svm.guest.staging.core.locks.VMSemaphore;
import com.oracle.svm.hosted.FeatureImpl.DuringSetupAccessImpl;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.HeapObjectConstantReplacer;
import com.oracle.svm.util.JVMCIReflectionUtil;

import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

/** Builder-side replacement and image-layer policy for guest-owned VM locking primitives. */
@AutomaticallyRegisteredFeature
final class VMLockFeature implements InternalFeature {
    /*
     * Keep one map per placeholder type. Replacing a condition recursively replaces its mutex;
     * using one ConcurrentHashMap would recursively update that map from inside computeIfAbsent,
     * which ConcurrentHashMap explicitly does not support.
     */
    private ClassInstanceReplacer mutexReplacer;
    private ClassInstanceReplacer conditionReplacer;
    private ClassInstanceReplacer semaphoreReplacer;

    private MetaAccessProvider metaAccess;
    private JavaConstant lockSupport;
    private ResolvedJavaMethod conditionMutex;
    private ResolvedJavaMethod createRuntimeMutex;
    private ResolvedJavaMethod createRuntimeCondition;
    private ResolvedJavaMethod createRuntimeSemaphore;
    private ResolvedJavaMethod registerRuntimeMutex;
    private ResolvedJavaMethod registerRuntimeCondition;
    private ResolvedJavaMethod registerRuntimeSemaphore;

    @Override
    public void duringSetup(DuringSetupAccess access) {
        var accessImpl = (DuringSetupAccessImpl) access;
        GuestAccess guest = GuestAccess.get();

        /* Resolve the guest types used by replacement and image-layer validation. */
        metaAccess = guest.getProviders().getMetaAccess();
        ResolvedJavaType mutexType = guest.lookupType(VMMutex.class);
        ResolvedJavaType conditionType = guest.lookupType(VMCondition.class);
        ResolvedJavaType semaphoreType = guest.lookupType(VMSemaphore.class);
        ResolvedJavaType lockingPrimitiveType = guest.lookupType(VMLockingPrimitive.class);

        if (ImageLayerBuildingSupport.firstImageBuild()) {
            /* Resolve guest singleton state and methods used only while creating replacements. */
            lockSupport = GuestImageSingletonSupport.lookup(VMLockSupport.class);
            ResolvedJavaType lockSupportType = guest.lookupType(VMLockSupport.class);
            conditionMutex = JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, conditionType, "getMutex");
            createRuntimeMutex = JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, lockSupportType, "createRuntimeMutex", VMMutex.class);
            createRuntimeCondition = JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, lockSupportType, "createRuntimeCondition", VMCondition.class, VMMutex.class);
            createRuntimeSemaphore = JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, lockSupportType, "createRuntimeSemaphore", VMSemaphore.class);

            registerRuntimeMutex = JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, lockSupportType, "registerRuntimeMutex", VMMutex.class);
            registerRuntimeCondition = JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, lockSupportType, "registerRuntimeCondition", VMCondition.class);
            registerRuntimeSemaphore = JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, lockSupportType, "registerRuntimeSemaphore", VMSemaphore.class);

            /* Replace build-time with run-time objects. */
            mutexReplacer = new ClassInstanceReplacer(mutexType, this::createMutexReplacement,
                            mutex -> guest.invoke(registerRuntimeMutex, lockSupport, mutex));
            conditionReplacer = new ClassInstanceReplacer(conditionType, this::createConditionReplacement, this::onConditionReachable);
            semaphoreReplacer = new ClassInstanceReplacer(semaphoreType, this::createSemaphoreReplacement,
                            semaphore -> guest.invoke(registerRuntimeSemaphore, lockSupport, semaphore));

            /* Install one builder callback to dispatch exact guest placeholder types to their factories. */
            var hostVM = accessImpl.getHostVM();
            accessImpl.registerJVMCIObjectReplacer(new HeapObjectConstantReplacer() {
                @Override
                public JavaConstant replaceConstant(JavaConstant source, boolean reachable) {
                    return hostVM.isRelocatedPointer(source) ? source : replaceObject(source, reachable);
                }
            });
        } else {
            /* Extension layers must not add any extra VMLockingPrimitives. */
            ImageHeapScanner imageHeapScanner = accessImpl.getBigBang().getUniverse().getHeapScanner();
            accessImpl.registerObjectReachabilityHandler(primitive -> verifySharedLayerPrimitive(imageHeapScanner, primitive), lockingPrimitiveType);
        }
    }

    /** Replaces an exact placeholder instance while leaving unrelated guest objects unchanged. */
    private JavaConstant replaceObject(JavaConstant source, boolean reachable) {
        ResolvedJavaType sourceType = metaAccess.lookupJavaType(source);
        if (mutexReplacer.matches(sourceType)) {
            return mutexReplacer.replace(source, reachable);
        } else if (conditionReplacer.matches(sourceType)) {
            return conditionReplacer.replace(source, reachable);
        } else if (semaphoreReplacer.matches(sourceType)) {
            return semaphoreReplacer.replace(source, reachable);
        }
        return source;
    }

    /** Creates the runtime counterpart of a guest-owned mutex placeholder. */
    private JavaConstant createMutexReplacement(JavaConstant source) {
        return GuestAccess.get().invoke(createRuntimeMutex, null, source);
    }

    /** Creates the runtime counterpart of a guest-owned condition placeholder. */
    private JavaConstant createConditionReplacement(JavaConstant source) {
        GuestAccess access = GuestAccess.get();
        JavaConstant mutex = access.invoke(conditionMutex, source);
        JavaConstant runtimeMutex = mutexReplacer.getOrCreateReplacement(mutex);
        return access.invoke(createRuntimeCondition, null, source, runtimeMutex);
    }

    /** Creates the runtime counterpart of a guest-owned semaphore placeholder. */
    private JavaConstant createSemaphoreReplacement(JavaConstant source) {
        return GuestAccess.get().invoke(createRuntimeSemaphore, null, source);
    }

    private void onConditionReachable(JavaConstant condition) {
        GuestAccess guest = GuestAccess.get();
        guest.invoke(registerRuntimeCondition, lockSupport, condition);
        mutexReplacer.onObjectReachable(guest.invoke(conditionMutex, condition));
    }

    /** Rejects VM locking primitives newly introduced by an extension image layer. */
    private static void verifySharedLayerPrimitive(ImageHeapScanner imageHeapScanner, JavaConstant primitive) {
        VMError.guarantee(imageHeapScanner.isObjectInSharedLayer(primitive),
                        "A VMLockingPrimitive is added in an extension layer, which is unsupported: %s", primitive);
    }
}
