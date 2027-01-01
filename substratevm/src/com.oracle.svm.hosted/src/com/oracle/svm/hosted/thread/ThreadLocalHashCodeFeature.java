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
package com.oracle.svm.hosted.thread;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.fieldvaluetransformer.FieldValueTransformerWithAvailability;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.hosted.FeatureImpl.AfterHeapLayoutAccessImpl;
import com.oracle.svm.hosted.image.NativeImageHeap;
import com.oracle.svm.hosted.image.NativeImageHeap.ObjectInfo;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.collections.ConcurrentIdentityHashMap;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.VMError;

/**
 * Assigns new hash codes to the {@link ThreadLocal} objects in the image heap. The JDK computes the
 * hash code of a {@link ThreadLocal} from the number of instances that were created before it. In
 * the image builder, this number depends on thread scheduling.
 * <p>
 * The hash codes are multiples of the same constant as in the JDK. The thread locals in the image
 * heap use the negative multiples, and {@code ThreadLocal.nextHashCode} starts at 0 at run time.
 * Therefore, all hash codes together are still one sequence without duplicates. Only the keys of a
 * {@code ThreadLocalMap} in the image heap keep their hash code, because the positions of the
 * entries depend on it.
 */
@AutomaticallyRegisteredFeature
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
final class ThreadLocalHashCodeFeature implements InternalFeature {
    private static final Class<?> THREAD_LOCAL_MAP_CLASS = ReflectionUtil.lookupClass("java.lang.ThreadLocal$ThreadLocalMap");
    private static final Field HASH_CODE_FIELD = ReflectionUtil.lookupField(ThreadLocal.class, "threadLocalHashCode");
    private static final int HASH_INCREMENT = ReflectionUtil.readStaticField(ThreadLocal.class, "HASH_INCREMENT");

    private final Map<ThreadLocal<?>, Integer> hashCodes = new ConcurrentIdentityHashMap<>();

    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        /* The thread locals of an extension layer could get the same hash codes again. */
        return ImageLayerBuildingSupport.firstImageBuild();
    }

    @Override
    public void duringSetup(DuringSetupAccess access) {
        access.registerObjectReachabilityHandler(this::keepHashCodes, THREAD_LOCAL_MAP_CLASS);
    }

    /** The positions of the entries in the map depend on the hash codes of the keys. */
    private void keepHashCodes(Object threadLocalMap) {
        Object[] table = ReflectionUtil.readField(THREAD_LOCAL_MAP_CLASS, "table", threadLocalMap);
        for (Object entry : table) {
            if (entry != null && ((Reference<?>) entry).get() instanceof ThreadLocal<?> threadLocal) {
                hashCodes.put(threadLocal, originalHashCode(threadLocal));
            }
        }
    }

    private static int originalHashCode(ThreadLocal<?> threadLocal) {
        return ReflectionUtil.readField(ThreadLocal.class, "threadLocalHashCode", threadLocal);
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        access.registerFieldValueTransformer(HASH_CODE_FIELD, new FieldValueTransformerWithAvailability() {
            @Override
            public boolean isAvailable() {
                return BuildPhaseProvider.isHeapLayoutFinished();
            }

            @Override
            public Object transform(Object receiver, Object originalValue) {
                Integer hashCode = hashCodes.get(receiver);
                VMError.guarantee(hashCode != null, "Thread local was added after the image heap layout: %s", receiver);
                return hashCode;
            }
        });
        AtomicInteger nextHashCode = new AtomicInteger();
        access.registerFieldValueTransformer(ReflectionUtil.lookupField(ThreadLocal.class, "nextHashCode"), (_, _) -> nextHashCode);
    }

    /**
     * Assigns the hash codes in the order of the objects in the image heap. All other orders, e.g.,
     * the one in which the analysis finds the objects, can depend on thread scheduling.
     */
    @Override
    public void afterHeapLayout(AfterHeapLayoutAccess access) {
        NativeImageHeap heap = ((AfterHeapLayoutAccessImpl) access).getHeap();
        List<ObjectInfo> threadLocals = new ArrayList<>();
        for (ObjectInfo object : heap.getObjects()) {
            if (heap.hMetaAccess.isInstanceOf(object.getConstant(), ThreadLocal.class)) {
                threadLocals.add(object);
            }
        }
        threadLocals.sort(Comparator.comparingLong(ObjectInfo::getOffset));
        int hashCode = 0;
        for (ObjectInfo object : threadLocals) {
            ThreadLocal<?> threadLocal = (ThreadLocal<?>) object.getObject();
            if (!hashCodes.containsKey(threadLocal)) {
                hashCode -= HASH_INCREMENT;
                hashCodes.put(threadLocal, hashCode);
            }
        }
    }
}
