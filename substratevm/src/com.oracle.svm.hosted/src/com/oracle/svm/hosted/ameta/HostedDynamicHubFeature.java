/*
 * Copyright (c) 2017, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.ameta;

import com.oracle.graal.pointsto.meta.AnalysisMetaAccess;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.hosted.FeatureImpl.DuringSetupAccessImpl;
import com.oracle.svm.hosted.SVMHost;
import com.oracle.svm.hosted.substitute.DeletedElementException;
import com.oracle.svm.hosted.substitute.RenamedTypeUtils;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.util.HeapObjectReplacer;

import jdk.vm.ci.meta.MetaAccessProvider;

@AutomaticallyRegisteredFeature
public class HostedDynamicHubFeature implements InternalFeature {
    private AnalysisMetaAccess metaAccess;
    private MetaAccessProvider originalMetaAccess;
    private SVMHost hostVM;

    @Override
    public void duringSetup(DuringSetupAccess a) {
        DuringSetupAccessImpl access = (DuringSetupAccessImpl) a;
        metaAccess = access.getMetaAccess();
        originalMetaAccess = access.getUniverse().getOriginalMetaAccess();
        hostVM = access.getHostVM();

        // Replace all instances of Class with the corresponding DynamicHub obtained from SVMHost
        access.registerObjectReplacer(new HeapObjectReplacer() {
            @Override
            public Object replaceObject(Object source, boolean reachable) {
                if (source instanceof Class<?> clazz) {
                    if (reachable) {
                        return hostVM.dynamicHub(metaAccess.lookupJavaType(clazz));
                    }

                    if (!BuildPhaseProvider.isAnalysisFinished() && RenamedTypeUtils.isRenamedType(originalMetaAccess.lookupJavaType(clazz))) {
                        /* Delay renamed type processing to a later stage. */
                        return CANNOT_REPLACE_MARKER;
                    }

                    try {
                        /* Use an existing hub when inspecting an object outside the image heap. */
                        var type = metaAccess.optionalLookupJavaType(clazz);

                        if (type.isEmpty()) {
                            return CANNOT_REPLACE_MARKER;
                        }

                        return hostVM.dynamicHub(type.get());
                    } catch (DeletedElementException e) {
                        return CANNOT_REPLACE_MARKER;
                    }
                }
                return source;
            }
        });
    }
}
