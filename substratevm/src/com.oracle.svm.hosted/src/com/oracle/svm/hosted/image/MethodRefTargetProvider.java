/*
 * Copyright (c) 2022, 2022, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.image;

import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.objectfile.ObjectFile;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.guest.staging.meta.MethodOffset;
import com.oracle.svm.guest.staging.meta.MethodPointer;
import com.oracle.svm.hosted.imagelayer.LayeredDispatchTableFeature;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;

@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
public class MethodRefTargetProvider {

    private final boolean imageLayer = ImageLayerBuildingSupport.buildingImageLayer();

    public static MethodRefTargetProvider singleton() {
        return ImageSingletons.lookup(MethodRefTargetProvider.class);
    }

    public int getMethodCodeAddressOffset(HostedMethod target, @SuppressWarnings("unused") boolean permitsRewriteToPLT) {
        return target.getCodeAddressOffset();
    }

    public void markMethodPointerRelocation(ObjectFile.ProgbitsSectionImpl section, int offset, ObjectFile.RelocationKind relocationKind, HostedMethod target,
                    long addend, MethodPointer methodPointer, boolean isInjectedNotCompiled) {
        if (imageLayer && section.getElement().getOwner().getFormat() == ObjectFile.Format.PECOFF && target.isCompiledInPriorLayer()) {
            /*
             * PE/COFF image layers do not export ordinary prior-layer method symbols. Avoid
             * emitting relocations to those symbols.
             */
            return;
        }
        String symbolName;
        if (imageLayer) {
            symbolName = LayeredDispatchTableFeature.singleton().getSymbolName(methodPointer, target, isInjectedNotCompiled);
        } else {
            symbolName = NativeImage.localSymbolNameForMethod(target);
        }
        section.markRelocationSite(offset, relocationKind, symbolName, addend);
    }

    public void markMethodOffsetRelocation(ObjectFile.ProgbitsSectionImpl section, int offset, ObjectFile.RelocationKind relocationKind, HostedMethod target,
                    long addend, MethodOffset methodOffset, boolean isInjectedNotCompiled) {
        if (!imageLayer || !isInjectedNotCompiled) {
            throw VMError.shouldNotReachHere("must be written to image heap without relocation");
        }

        /*
         * Add a relocation entry that will be resolved to the absolute address for the symbol. At
         * runtime, we recompute this address ourselves to become relative to the code base.
         */
        String symbolName = LayeredDispatchTableFeature.singleton().getSymbolName(methodOffset, target, isInjectedNotCompiled);
        section.markRelocationSite(offset, relocationKind, symbolName, addend);
    }
}

@AutomaticallyRegisteredFeature
class MethodRefTargetProviderFeature implements InternalFeature {

    @Override
    public void afterHeapLayout(AfterHeapLayoutAccess access) {
        if (!ImageSingletons.contains(MethodRefTargetProvider.class)) {
            ImageSingletons.add(MethodRefTargetProvider.class, new MethodRefTargetProvider());
        }
    }

}
