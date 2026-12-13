/*
 * Copyright (c) 2016, 2019, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.posix.darwin;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.c.struct.SizeOf;
import org.graalvm.nativeimage.c.type.CIntPointer;
import org.graalvm.nativeimage.c.type.WordPointer;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.guest.staging.core.graal.stackvalue.UnsafeStackValue;
import com.oracle.svm.guest.staging.core.headers.LibC;
import com.oracle.svm.core.heap.PlatformPhysicalMemorySupport;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.guest.staging.core.posix.headers.darwin.DarwinSysctl;
import com.oracle.svm.guest.staging.core.posix.headers.darwin.Sysctl;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.RuntimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.SingleLayer;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredInstallationKind.InitialLayerOnly;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;

@SingletonTraits(access = RuntimeAccessOnly.class, layeredCallbacks = SingleLayer.class, layeredInstallationKind = InitialLayerOnly.class)
public class DarwinPhysicalMemorySupportImpl extends PlatformPhysicalMemorySupport {
    @Override
    public UnsignedWord size() {
        CIntPointer namePointer = UnsafeStackValue.get(2, CIntPointer.class);
        namePointer.write(0, DarwinSysctl.CTL_HW());
        namePointer.write(1, DarwinSysctl.HW_MEMSIZE());

        WordPointer physicalMemoryPointer = UnsafeStackValue.get(WordPointer.class);
        WordPointer physicalMemorySizePointer = UnsafeStackValue.get(WordPointer.class);
        physicalMemorySizePointer.write(SizeOf.unsigned(WordPointer.class));
        final int sysctlResult = Sysctl.sysctl(namePointer, 2, physicalMemoryPointer, physicalMemorySizePointer, Word.nullPointer(), 0);
        if (sysctlResult != 0) {
            Log.log().string("DarwinPhysicalMemorySupportImpl.size(): sysctl() returns with errno: ").signed(LibC.errno()).newline();
            throw VMError.shouldNotReachHere("DarwinPhysicalMemorySupportImpl.size() failed.");
        }
        return physicalMemoryPointer.read();
    }
}

@AutomaticallyRegisteredFeature
class DarwinPhysicalMemorySupportFeature implements InternalFeature {
    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return ImageLayerBuildingSupport.firstImageBuild();
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        if (!ImageSingletons.contains(PlatformPhysicalMemorySupport.class)) {
            ImageSingletons.add(PlatformPhysicalMemorySupport.class, new DarwinPhysicalMemorySupportImpl());
        }
    }
}
