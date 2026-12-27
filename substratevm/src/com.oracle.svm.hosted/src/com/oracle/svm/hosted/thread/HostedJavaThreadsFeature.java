/*
 * Copyright (c) 2024, 2026, Oracle and/or its affiliates. All rights reserved.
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

import java.util.Arrays;
import java.util.Map;

import org.graalvm.nativeimage.ImageSingletons;
import com.oracle.svm.util.JVMCIRuntimeClassInitializationSupport;

import com.oracle.graal.pointsto.ObjectScanner.OtherReason;
import com.oracle.graal.pointsto.ObjectScanner.ScanReason;
import com.oracle.svm.core.deopt.RuntimeAssumptionSupport;
import com.oracle.svm.core.fieldvaluetransformer.FieldValueTransformerWithAvailability;
import com.oracle.svm.core.fieldvaluetransformer.JVMCIFieldValueTransformerWithAvailability;
import com.oracle.svm.core.fieldvaluetransformer.NewInstanceOfFixedClassFieldValueTransformer;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.thread.JavaThreads;
import com.oracle.svm.core.thread.JavaThreadsFeature;
import com.oracle.svm.core.thread.PlatformThreads;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.hosted.FeatureImpl;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.collections.ConcurrentIdentityHashMap;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.singletons.AutomaticallyRegisteredImageSingleton;
import com.oracle.svm.shared.singletons.ImageSingletonLoader;
import com.oracle.svm.shared.singletons.ImageSingletonWriter;
import com.oracle.svm.shared.singletons.LayeredPersistFlags;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.LayeredCallbacksSingletonTrait;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredCallbacksSupplier;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.ClassUtil;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;

import jdk.vm.ci.meta.ConstantReflectionProvider;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaType;

@AutomaticallyRegisteredFeature
public class HostedJavaThreadsFeature extends JavaThreadsFeature {

    /** Delays reading one transient thread-bookkeeping field and validates its final value. */
    private static final class DeferredThreadFieldTransformer implements JVMCIFieldValueTransformerWithAvailability {
        private final String fieldName;

        private DeferredThreadFieldTransformer(ResolvedJavaField field) {
            this.fieldName = field.format("%H.%n");
        }

        @Override
        public boolean isAvailable() {
            return BuildPhaseProvider.isAnalysisFinished();
        }

        @Override
        public JavaConstant transform(JavaConstant receiver, JavaConstant originalValue) {
            UserError.guarantee(originalValue.isNull(), "A transient thread-bookkeeping field cannot legally hold a thread reference after analysis has finished. " +
                            "The field identifies the current owner or waiter of a concurrency primitive, but all application threads must have completed by this point. " +
                            "A non-null value indicates that an application thread is still running or that the concurrency primitive was misused. Offending field: %s. Offending receiver: %s",
                            fieldName,
                            receiver);
            return originalValue;
        }
    }

    /**
     * Removes the wait queue of a synchronizer. A synchronizer allocates the head node of its queue
     * when a thread has to wait for the first time, and keeps it afterwards. So the queue only
     * shows whether threads of the image builder had to wait for each other.
     */
    private static final class WaitQueueTransformer implements JVMCIFieldValueTransformerWithAvailability {
        private final ResolvedJavaField waiterField;
        private final ResolvedJavaField nextField;

        private WaitQueueTransformer(ResolvedJavaType nodeType) {
            this.waiterField = JVMCIReflectionUtil.getUniqueDeclaredField(nodeType, "waiter");
            this.nextField = JVMCIReflectionUtil.getUniqueDeclaredField(nodeType, "next");
        }

        @Override
        public boolean isAvailable() {
            return BuildPhaseProvider.isAnalysisFinished();
        }

        @Override
        public JavaConstant transform(JavaConstant receiver, JavaConstant originalValue) {
            ConstantReflectionProvider constantReflection = GuestAccess.get().getProviders().getConstantReflection();
            for (JavaConstant node = originalValue; node.isNonNull(); node = constantReflection.readFieldValue(nextField, node)) {
                JavaConstant waiter = constantReflection.readFieldValue(waiterField, node);
                UserError.guarantee(waiter.isNull(), "A thread of the image builder still waits for a concurrency primitive in the image heap after analysis has finished. " +
                                "All application threads must have completed by this point. Offending receiver: %s", receiver);
            }
            return JavaConstant.NULL_POINTER;
        }
    }

    /**
     * All {@link Thread} objects that are reachable in the image heap. Only unstarted threads,
     * i.e., threads in state NEW, are allowed.
     */
    final Map<Thread, Boolean> reachableThreads = new ConcurrentIdentityHashMap<>();
    /**
     * All {@link ThreadGroup} objects that are reachable in the image heap. The value of the map is
     * a helper object storing information that is used by the field value recomputations.
     */
    final Map<ThreadGroup, ReachableThreadGroup> reachableThreadGroups = new ConcurrentIdentityHashMap<>();
    /** No new threads and thread groups can be discovered after the static analysis. */
    private boolean sealed;

    @Override
    public void duringSetup(DuringSetupAccess a) {
        FeatureImpl.DuringSetupAccessImpl access = (FeatureImpl.DuringSetupAccessImpl) a;
        access.registerObjectReachabilityHandler(this::collectReachableThreads, Thread.class);
        access.registerObjectReachabilityHandler(this::collectReachableThreadGroups, ThreadGroup.class);

        /*
         * This currently only means that we don't support setting custom values for
         * java.lang.ScopedValue.cacheSize at runtime.
         */
        JVMCIRuntimeClassInitializationSupport rci = JVMCIRuntimeClassInitializationSupport.singleton();
        rci.initializeAtBuildTime("java.lang.ScopedValue");
        rci.initializeAtBuildTime("java.lang.ScopedValue$Cache");
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess a) {
        a.registerFieldValueTransformer(ReflectionUtil.lookupField(ThreadGroup.class, "ngroups"), new FieldValueTransformerWithAvailability() {
            // JVMCI migration blocked by GR-72587: Migrate (virtual) thread support for terminus

            /*
             * We must wait until reachableThreadGroups stabilizes after analysis to replace this
             * value.
             */
            @Override
            public boolean isAvailable() {
                return BuildPhaseProvider.isHostedUniverseBuilt();
            }

            @Override
            public Object transform(Object receiver, Object originalValue) {
                return requireReachableThreadGroup((ThreadGroup) receiver).ngroups;
            }
        });

        a.registerFieldValueTransformer(ReflectionUtil.lookupField(ThreadGroup.class, "groups"), new FieldValueTransformerWithAvailability() {
            // JVMCI migration blocked by GR-72587: Migrate (virtual) thread support for terminus

            /*
             * We must wait until reachableThreadGroups stabilizes after analysis to replace this
             * value.
             */
            @Override
            public boolean isAvailable() {
                return BuildPhaseProvider.isHostedUniverseBuilt();
            }

            @Override
            public Object transform(Object receiver, Object originalValue) {
                return requireReachableThreadGroup((ThreadGroup) receiver).groups;
            }
        });

        FeatureImpl.BeforeAnalysisAccessImpl access = (FeatureImpl.BeforeAnalysisAccessImpl) a;
        removeWaitQueue(access, "java.util.concurrent.locks.AbstractQueuedSynchronizer");
        removeWaitQueue(access, "java.util.concurrent.locks.AbstractQueuedLongSynchronizer");
        registerDeferredThreadField(access, "java.util.concurrent.locks.AbstractOwnableSynchronizer", "exclusiveOwnerThread");
        registerDeferredThreadField(access, "java.util.concurrent.locks.AbstractQueuedSynchronizer$Node", "waiter");
        registerDeferredThreadField(access, "java.util.concurrent.locks.AbstractQueuedLongSynchronizer$Node", "waiter");
        registerDeferredThreadField(access, "java.util.concurrent.locks.ReentrantReadWriteLock$Sync", "firstReader");

        // Analysis can observe a hosted worker as the transient runtime-assumption lock owner.
        registerDeferredThreadField(access, RuntimeAssumptionSupport.class.getName(), "lockHolder");

        var trackerType = GuestAccess.get().lookupType(jdk.internal.misc.ThreadTracker.class);
        resetThreadTracker(access, "java.net.URL$ThreadTrackHolder", "TRACKER", trackerType);
        resetThreadTracker(access, "java.nio.charset.Charset$ThreadTrackHolder", "TRACKER", trackerType);
        resetThreadTracker(access, "java.util.jar.JarFile$ThreadTrackHolder", "TRACKER", trackerType);
        resetThreadTracker(access, "jdk.internal.event.EventHelper$ThreadTrackHolder", "TRACKER", trackerType);
        resetThreadTracker(access, "sun.security.provider.certpath.ForwardBuilder$ThreadTrackerHolder", "AIA_TRACKER", trackerType);
    }

    /** Thread-group field transformers may only use groups registered during analysis. */
    private ReachableThreadGroup requireReachableThreadGroup(ThreadGroup group) {
        ReachableThreadGroup reachableGroup = reachableThreadGroups.get(group);
        UserError.guarantee(reachableGroup != null, "Cannot write thread group '%s' to the image heap: it was not registered as reachable during analysis.", group.getName());
        return reachableGroup;
    }

    /**
     * Keeps a transient thread-bookkeeping field unavailable until
     * {@link BuildPhaseProvider#isAnalysisFinished()} returns {@code true}, then requires its value
     * to be {@code null}.
     */
    private static void registerDeferredThreadField(FeatureImpl.BeforeAnalysisAccessImpl access, String declaringClass, String fieldName) {
        ResolvedJavaField field = JVMCIReflectionUtil.getUniqueDeclaredField(GuestAccess.get().lookupType(declaringClass), fieldName);
        access.registerFieldValueTransformer(field, new DeferredThreadFieldTransformer(field));
    }

    private static void removeWaitQueue(FeatureImpl.BeforeAnalysisAccessImpl access, String declaringClass) {
        ResolvedJavaType synchronizerType = GuestAccess.get().lookupType(declaringClass);
        WaitQueueTransformer transformer = new WaitQueueTransformer(GuestAccess.get().lookupType(declaringClass + "$Node"));
        access.registerFieldValueTransformer(JVMCIReflectionUtil.getUniqueDeclaredField(synchronizerType, "head"), transformer);
        access.registerFieldValueTransformer(JVMCIReflectionUtil.getUniqueDeclaredField(synchronizerType, "tail"), transformer);
    }

    /**
     * Replaces one JDK-owned tracker with a fresh empty instance using
     * {@link NewInstanceOfFixedClassFieldValueTransformer}.
     */
    private static void resetThreadTracker(FeatureImpl.BeforeAnalysisAccessImpl access, String declaringClass, String fieldName, ResolvedJavaType trackerType) {
        access.registerFieldValueTransformer(JVMCIReflectionUtil.getUniqueDeclaredField(GuestAccess.get().lookupType(declaringClass), fieldName),
                        new NewInstanceOfFixedClassFieldValueTransformer(trackerType, true));
    }

    private void collectReachableThreads(Thread thread) {
        if (thread.getState() == Thread.State.NEW) {
            registerReachableObject(reachableThreads, thread, Boolean.TRUE);
        } else {
            /*
             * Started Threads must not be in the image heap. The error is reported in
             * DisallowedImageHeapObjectFeature (which is in a hosted project).
             */
        }
    }

    private void collectReachableThreadGroups(ThreadGroup group) {
        if (registerReachableObject(reachableThreadGroups, group, new ReachableThreadGroup())) {
            ThreadGroup parent = group.getParent();
            if (parent != null) {
                /* Ensure ReachableThreadGroup object for parent is created. */
                collectReachableThreadGroups(parent);
                /*
                 * Build the tree of thread groups that is then written out in the image heap. This
                 * tree is a subtree of all thread groups in the image generator, containing only
                 * the thread groups that were found as reachable at run time.
                 */
                reachableThreadGroups.get(parent).add(group);
            } else {
                assert group == PlatformThreads.singleton().systemGroup;
            }
        }
    }

    private <K, V> boolean registerReachableObject(Map<K, V> map, K object, V value) {
        boolean result = map.putIfAbsent(object, value) == null;
        if (sealed && result) {
            throw UserError.abort("%s is reachable in the image heap but was not seen during the points-to analysis: %s", ClassUtil.getUnqualifiedName(object.getClass()), object);
        }
        return result;
    }

    @Override
    public void duringAnalysis(DuringAnalysisAccess access) {
        /*
         * Because we do not make the reachableThreadGroups available until afterAnalysis, we must
         * ensure its contents are scanned during analysis.
         */
        var config = (FeatureImpl.DuringAnalysisAccessImpl) access;
        ScanReason reason = new OtherReason("Manual rescan triggered from " + HostedJavaThreadsFeature.class);
        for (ReachableThreadGroup threadGroup : reachableThreadGroups.values()) {
            config.rescanObject(threadGroup.groups, reason);
        }
    }

    @Override
    public void afterAnalysis(AfterAnalysisAccess a) {
        /*
         * No more changes to the reachable threads and thread groups are allowed after the
         * analysis.
         */
        sealed = true;

        /*
         * Compute the maximum thread id and autonumber sequence from all reachable threads, and use
         * these numbers as the initial values at run time. This still means that numbers are not
         * dense when threads other than the main thread are reachable. However, changing the thread
         * id or autonumber of a thread that the user created during image generation would be an
         * intrusion with unpredictable side effects.
         */
        long maxThreadId = HostedJavaThreadsMetadata.singleton().maxThreadId;
        int maxAutonumber = HostedJavaThreadsMetadata.singleton().maxAutonumber;
        for (Thread thread : reachableThreads.keySet()) {
            maxThreadId = Math.max(maxThreadId, threadId(thread));
            maxAutonumber = Math.max(maxAutonumber, autonumberOf(thread));
        }

        assert maxThreadId >= 1 : "main thread with id 1 must always be found";

        if (ImageLayerBuildingSupport.buildingSharedLayer()) {
            /*
             * Update max numbers seen
             */
            HostedJavaThreadsMetadata.singleton().maxThreadId = maxThreadId;
            HostedJavaThreadsMetadata.singleton().maxAutonumber = maxAutonumber;
        } else {
            /*
             * Store the values within the application layer singleton.
             */
            JavaThreads.JavaThreadNumberSingleton.singleton().setThreadNumberInfo(maxThreadId, maxAutonumber);
        }
    }

    private static final String AUTONUMBER_PREFIX = "Thread-";

    static int autonumberOf(Thread thread) {
        if (thread.getName().startsWith(AUTONUMBER_PREFIX)) {
            try {
                return Integer.parseInt(thread.getName().substring(AUTONUMBER_PREFIX.length()));
            } catch (NumberFormatException ex) {
                /*
                 * Ignore. If the suffix is not a valid integer number, then the thread name is not
                 * an autonumber name.
                 */
            }
        }
        return -1;
    }
}

class ReachableThreadGroup {
    int ngroups;
    ThreadGroup[] groups;

    /* Copy of ThreadGroup.add(). */
    synchronized void add(ThreadGroup g) {
        if (groups == null) {
            groups = new ThreadGroup[4];
        } else if (ngroups == groups.length) {
            groups = Arrays.copyOf(groups, ngroups * 2);
        }
        groups[ngroups] = g;
        ngroups++;
    }
}

@AutomaticallyRegisteredImageSingleton
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = HostedJavaThreadsMetadata.LayeredCallbacks.class)
class HostedJavaThreadsMetadata {
    long maxThreadId;
    int maxAutonumber;

    HostedJavaThreadsMetadata() {
        this.maxThreadId = 0;
        this.maxAutonumber = -1;
    }

    static HostedJavaThreadsMetadata singleton() {
        return ImageSingletons.lookup(HostedJavaThreadsMetadata.class);
    }

    private HostedJavaThreadsMetadata(long maxThreadId, int maxAutonumber) {
        this.maxThreadId = maxThreadId;
        this.maxAutonumber = maxAutonumber;
    }

    public LayeredPersistFlags preparePersist(ImageSingletonWriter writer) {
        writer.writeLong("maxThreadId", maxThreadId);
        writer.writeInt("maxAutonumber", maxAutonumber);
        return LayeredPersistFlags.CREATE;
    }

    static class LayeredCallbacks extends SingletonLayeredCallbacksSupplier {
        @Override
        public LayeredCallbacksSingletonTrait getLayeredCallbacksTrait() {
            SingletonLayeredCallbacks<HostedJavaThreadsMetadata> action = new SingletonLayeredCallbacks<>() {
                @Override
                public LayeredPersistFlags doPersist(ImageSingletonWriter writer, HostedJavaThreadsMetadata singleton) {
                    return singleton.preparePersist(writer);
                }

                @Override
                public Class<? extends LayeredSingletonInstantiator<?>> getSingletonInstantiator() {
                    return SingletonInstantiator.class;
                }
            };
            return new LayeredCallbacksSingletonTrait(action);
        }
    }

    static class SingletonInstantiator implements SingletonLayeredCallbacks.LayeredSingletonInstantiator<HostedJavaThreadsMetadata> {
        @Override
        public HostedJavaThreadsMetadata createFromLoader(ImageSingletonLoader loader) {
            long maxThreadId = loader.readLong("maxThreadId");
            int maxAutonumber = loader.readInt("maxAutonumber");

            return new HostedJavaThreadsMetadata(maxThreadId, maxAutonumber);
        }
    }
}
