/*
 * Copyright (c) 2023, 2024, Oracle and/or its affiliates. All rights reserved.
 * Copyright (c) 2023, 2024, Red Hat Inc. All rights reserved.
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

package com.oracle.svm.core.nmt;

import com.oracle.svm.core.GuestImageSingletonSupport;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.VMInspectionOptions;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.os.ImageHeapProvider;
import com.oracle.svm.guest.staging.core.nmt.NativeMemoryTracking;
import com.oracle.svm.guest.staging.core.nmt.NmtCategory;
import com.oracle.svm.guest.staging.jdk.RuntimeSupport;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;

import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

@AutomaticallyRegisteredFeature
public class NmtFeature implements InternalFeature {
    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return VMInspectionOptions.hasNativeMemoryTrackingSupport() && ImageLayerBuildingSupport.firstImageBuild();
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        GuestAccess guest = GuestAccess.get();
        ResolvedJavaType type = guest.lookupType(NativeMemoryTracking.class);
        ResolvedJavaMethod constructor = JVMCIReflectionUtil.getDeclaredConstructor(type, guest.elements.primitiveBoolean);
        GuestImageSingletonSupport.add(type, guest.invoke(constructor, null, JavaConstant.forBoolean(SubstrateOptions.ZapNativeMemory.getValue())));
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        NmtRuntimeHooks.register();
    }
}

/** Keeps runtime hook bodies independent of the hosted feature class. */
final class NmtRuntimeHooks {
    /** Registers image heap accounting and shutdown reporting for the initial image. */
    static void register() {
        RuntimeSupport.getRuntimeSupport().addInitializationHook(_ -> {
            NativeMemoryTracking.singleton().trackReserve(ImageHeapProvider.get().getImageHeapReservedBytes(), NmtCategory.ImageHeap);
            NativeMemoryTracking.singleton().trackCommit(ImageHeapProvider.get().getImageHeapMappedBytes(), NmtCategory.ImageHeap);
        });
        RuntimeSupport.getRuntimeSupport().addTearDownHook(_ -> {
            if (VMInspectionOptions.PrintNMTStatistics.getValue()) {
                System.out.println();
                System.out.println(NativeMemoryTracking.singleton().generateReportString());
            }
        });
    }
}
