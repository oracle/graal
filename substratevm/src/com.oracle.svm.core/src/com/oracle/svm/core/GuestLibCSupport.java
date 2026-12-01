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
package com.oracle.svm.core;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.shared.c.libc.LibCBase;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.util.GuestAccess;

import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Builder-side record of the selected guest libc type and whether target-specific libc runtime
 * support is available in the guest context. The record is installed after guest singleton
 * initialization and does not change during the image build.
 */
@Platforms(Platform.HOSTED_ONLY.class)
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
public final class GuestLibCSupport {
    private final boolean supported;
    /** Cached guest JVMCI type of the registered libc, scoped to this image build. */
    private final ResolvedJavaType selectedLibCType;

    /** Creates the builder-side record for the completed guest libc initialization. */
    private GuestLibCSupport(boolean supported) {
        this.supported = supported;
        var selectedLibC = GuestImageSingletonSupport.lookup(LibCBase.class);
        this.selectedLibCType = GuestAccess.get().getProviders().getMetaAccess().lookupJavaType(selectedLibC);
    }

    /**
     * Records the completed guest libc initialization outcome for builder-side folds and annotation
     * filtering.
     */
    public static void install(boolean supported) {
        ImageSingletons.add(GuestLibCSupport.class, new GuestLibCSupport(supported));
    }

    /** Returns whether the guest has target-specific libc runtime support. */
    public static boolean isSupported() {
        return ImageSingletons.lookup(GuestLibCSupport.class).supported;
    }

    /** Returns the guest JVMCI type of the selected libc. */
    public static ResolvedJavaType getSelectedLibCType() {
        return ImageSingletons.lookup(GuestLibCSupport.class).selectedLibCType;
    }
}
