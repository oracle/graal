/*
 * Copyright (c) 2019, 2021, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.jfr;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.util.Collection;
import java.util.List;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.hosted.Feature;

import com.oracle.graal.pointsto.ObjectScanner;
import com.oracle.graal.pointsto.heap.ImageHeapScanner;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.fieldvaluetransformer.JVMCIFieldValueTransformerWithAvailability;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.DynamicHubCompanion;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.guest.staging.hub.DynamicHubSupport;
import com.oracle.svm.core.jfr.JfrFeature;
import com.oracle.svm.core.jfr.JfrJavaEvents;
import com.oracle.svm.core.jfr.traceid.JfrTraceId;
import com.oracle.svm.core.jfr.traceid.JfrTraceIdMap;
import com.oracle.svm.hosted.FeatureImpl;
import com.oracle.svm.hosted.GuestTypes;
import com.oracle.svm.hosted.ameta.FieldValueInterceptionSupport;
import com.oracle.svm.hosted.reflect.ReflectionFeature;
import com.oracle.svm.jvmci.shared.meta.SharedType;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.JVMCIRuntimeClassInitializationSupport;
import com.oracle.svm.util.OriginalClassProvider;
import com.oracle.svm.util.dynamicaccess.JVMCIRuntimeReflection;

import jdk.internal.event.Event;
import jdk.jfr.internal.JVM;
import jdk.jfr.internal.JVMSupport;
import jdk.jfr.internal.MetadataRepository;
import jdk.jfr.internal.TypeLibrary;
import jdk.jfr.internal.event.EventConfiguration;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaType;
import sun.nio.ch.FileChannelImpl;

/**
 * Support for Java-level JFR events. This feature is only present if the {@link JfrFeature} is used
 * as well but it needs functionality that is only available in com.oracle.svm.hosted.
 */
@AutomaticallyRegisteredFeature
public class JfrEventFeature implements InternalFeature {
    private JfrEventSubstitution eventSubstitution;

    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return JfrFeature.isInConfiguration(false);
    }

    @Override
    public List<Class<? extends Feature>> getRequiredFeatures() {
        return List.of(JfrFeature.class, ReflectionFeature.class);
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        JVMCIRuntimeReflection.register(JVMCIReflectionUtil.getUniqueDeclaredField(GuestAccess.get().lookupType(Throwable.class), "jfrTracing"));
        JVMCIRuntimeReflection.register(JVMCIReflectionUtil.getUniqueDeclaredField(GuestAccess.get().lookupType(FileInputStream.class), "jfrTracing"));
        JVMCIRuntimeReflection.register(JVMCIReflectionUtil.getUniqueDeclaredField(GuestAccess.get().lookupType(FileOutputStream.class), "jfrTracing"));
        JVMCIRuntimeReflection.register(JVMCIReflectionUtil.getUniqueDeclaredField(GuestAccess.get().lookupType(FileChannelImpl.class), "jfrTracing"));
        JVMCIRuntimeReflection.register(JVMCIReflectionUtil.getUniqueDeclaredField(GuestAccess.get().lookupType(RandomAccessFile.class), "jfrTracing"));
    }

    @Override
    public void duringSetup(DuringSetupAccess c) {
        FeatureImpl.DuringSetupAccessImpl config = (FeatureImpl.DuringSetupAccessImpl) c;
        MetaAccessProvider metaAccess = config.getMetaAccess().getWrapped();

        GuestTypes guestTypes = config.getImageClassLoader().guestTypes;
        for (ResolvedJavaType eventSubClass : guestTypes.findSubtypes(guestTypes.getGuestAccess().lookupType(Event.class), false)) {
            String reason = "from feature " + JfrEventFeature.class + " with '" + eventSubClass.toJavaName(false) + "'";
            JVMCIRuntimeClassInitializationSupport.singleton().initializeAtBuildTime(eventSubClass, reason);
        }

        eventSubstitution = new JfrEventSubstitution(metaAccess);
        config.registerSubstitutionProcessor(eventSubstitution);

        /*
         * The value of this field is set later in the beforeCompilation method after analysis
         * finishes, but only in case jfr is enabled, so we do not add @UnknownObjectField
         * annotation to it, because it will be null if jfr is disabled.
         */
        var configField = JVMCIReflectionUtil.getUniqueDeclaredField(metaAccess.lookupJavaType(DynamicHubCompanion.class), "jfrEventConfiguration");
        FieldValueInterceptionSupport.singleton().registerFieldValueTransformer(configField, new JVMCIFieldValueTransformerWithAvailability() {
            @Override
            public boolean isAvailable() {
                return BuildPhaseProvider.isHostedUniverseBuilt();
            }

            @Override
            public JavaConstant transform(JavaConstant receiver, JavaConstant originalValue) {
                return originalValue;
            }
        });

        ImageHeapScanner heapScanner = config.getUniverse().getHeapScanner();
        config.registerOnTypeCreatedCallback(type -> {
            if (!eventSubstitution.needsClassRedefinition(type.getWrapped())) {
                return;
            }
            VMError.guarantee(!BuildPhaseProvider.isAnalysisFinished());

            Class<? extends Event> eventClass = OriginalClassProvider.getJavaClass(type).asSubclass(Event.class);

            EventConfiguration configuration = eventSubstitution.takeEventConfiguration(eventClass);
            if (configuration != null) {
                /*
                 * Set the previously created configuration back for this event class.
                 * This process allows JfrEventSubstitution be used outside the analysis,
                 * without affecting the image heap with extra configuration and type objects.
                 * These objects are only used, if an analysis type is created for said event class.
                 */
                JVMSupport.setConfiguration(eventClass, configuration);
                MetadataRepository.getInstance().register(eventClass);
            }

            /*
             * The rest of the code was previously present in JfrEventSubstitution,
             * but also required the analysis to be used for heap scanning.
             * Now, registration and heap scanning is only performed after AnalysisType is created.
             */
            JfrJavaEvents.registerEventClass(eventClass);

            configuration = JVMSupport.getConfiguration(eventClass);
            if (!configuration.isRegistered()) {
                /* Keep previous behavior, register events that are not registered*/
                configuration.platformEventType().setRegistered(true);
            }

            ObjectScanner.ScanReason reason = new ObjectScanner.OtherReason("Manual rescan for " + eventClass + " triggered from " + JfrEventFeature.class);
            heapScanner.rescanObject(configuration, reason);
        });
    }

    @Override
    public void afterAnalysis(AfterAnalysisAccess access) {
        /* Prune unregistered types that were added from
         * the substitution processor, but did not access onTypeCreated part.
         * This can for example be custom metadata type.
         */
        TypeLibrary.clearUnregistered();
    }

    @Override
    public void beforeCompilation(BeforeCompilationAccess a) {
        // Reserve slot 0 for error-catcher.
        int mapSize = DynamicHubSupport.currentLayer().getMaxTypeId() + 1;

        // Create trace-ID map with fixed size.
        ImageSingletons.lookup(JfrTraceIdMap.class).initialize(mapSize);

        // Scan all classes and build sets of packages, modules and class-loaders. Count all items.
        Collection<? extends SharedType> types = ((FeatureImpl.CompilationAccessImpl) a).getTypes();
        for (SharedType type : types) {
            DynamicHub hub = DynamicHubUtils.getHub(type);
            Class<?> clazz = hub.getHostedJavaClass();
            // Off-set by one for error-catcher
            JfrTraceId.assign(clazz, hub.getTypeID() + 1);
        }

        /* Store the event configuration in the dynamic hub companion. */
        FeatureImpl.CompilationAccessImpl accessImpl = ((FeatureImpl.CompilationAccessImpl) a);
        for (var newEventClass : JfrJavaEvents.getAllEventClasses()) {
            Object ec = JVM.getConfiguration(newEventClass);
            DynamicHub dynamicHub = accessImpl.getMetaAccess().lookupJavaType(newEventClass).getHub();
            dynamicHub.setJrfEventConfiguration(ec);
        }
    }
}
