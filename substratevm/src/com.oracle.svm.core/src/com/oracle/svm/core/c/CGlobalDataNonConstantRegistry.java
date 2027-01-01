/*
 * Copyright (c) 2020, 2020, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.c;

import java.util.Comparator;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.Equivalence;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.core.graal.code.CGlobalDataInfo;
import com.oracle.svm.guest.staging.util.ImageHeapMap;
import com.oracle.svm.guest.staging.c.CGlobalDataImpl;
import com.oracle.svm.shared.util.VMError;

/**
 * The following class is a helper registry, that contains only CGlobalDataInfo for non-constant
 * symbols defining during image generation. This object will be burned into a native image.
 */
public class CGlobalDataNonConstantRegistry {

    private final EconomicMap<CGlobalDataImpl<?>, CGlobalDataInfo> cGlobalDataInfos = ImageHeapMap.create(Equivalence.IDENTITY, "cGlobalDataInfos", keyOrder());

    /**
     * {@link CGlobalDataImpl} has neither a hash code nor a string representation that is the same in
     * every build. Therefore, order the entries by symbol name, or by the code location if they have
     * no name.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    static Comparator<CGlobalDataImpl<?>> keyOrder() {
        Comparator<StackWalker.StackFrame> locationOrder = Comparator.comparing(StackWalker.StackFrame::toString).thenComparingInt(StackWalker.StackFrame::getByteCodeIndex);
        return Comparator.comparing((CGlobalDataImpl<?> data) -> data.symbolName, Comparator.nullsLast(Comparator.naturalOrder())) //
                        .thenComparing(data -> data.codeLocation, Comparator.nullsFirst(locationOrder));
    }

    /**
     * Invoked at runtime via com.oracle.svm.hosted.c.CGlobalDataFeature#getCGlobalDataInfoMethod.
     */
    @NeverInline("CGlobalDataFeature expects that this call is not inlined")
    public CGlobalDataInfo getCGlobalDataInfo(CGlobalDataImpl<?> cGlobalData) {
        CGlobalDataInfo res = cGlobalDataInfos.get(cGlobalData);
        if (res == null) {
            throw VMError.shouldNotReachHere("Non-constant C global data must be registered via a factory method with a parameter named \"nonConstant\" whose value must be true");
        }
        return res;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void registerNonConstantSymbol(CGlobalDataInfo cGlobalDataInfo) {
        /*
         * Note at build time ImageHeapMaps are backed by a concurrent hash map, so this code is
         * thread safe.
         */
        cGlobalDataInfos.put(cGlobalDataInfo.getData(), cGlobalDataInfo);
    }
}
