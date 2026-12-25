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
package com.oracle.svm.hosted.lambda;

import java.util.List;

import org.graalvm.collections.EconomicSet;

import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.graal.pointsto.meta.BaseLayerType;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.hosted.FeatureImpl.AfterAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.DuringSetupAccessImpl;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.util.SubstrateUtil;

import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * @see GeneratedClassRenamingSubstitutionProcessor
 */
@AutomaticallyRegisteredFeature
final class StableGeneratedClassNameFeature implements InternalFeature {
    @Override
    public void duringSetup(DuringSetupAccess access) {
        ((DuringSetupAccessImpl) access).registerSubstitutionProcessor(new GeneratedClassRenamingSubstitutionProcessor());
    }

    @Override
    public void afterAnalysis(AfterAnalysisAccess access) {
        assert checkGeneratedClassNames(((AfterAnalysisAccessImpl) access).getUniverse().getTypes());
    }

    private static boolean checkGeneratedClassNames(List<AnalysisType> types) {
        if (!SubstrateUtil.assertionsEnabled()) {
            throw new AssertionError("Expensive check: should only run with assertions enabled.");
        }
        EconomicSet<String> names = EconomicSet.create();
        for (AnalysisType type : types) {
            ResolvedJavaType wrapped = type.getWrapped();
            if (wrapped instanceof GeneratedClassSubstitutionType) {
                String name = type.toJavaName();
                if (!names.add(name)) {
                    throw new AssertionError("Duplicate generated class name: " + name);
                }
            } else if (!(wrapped instanceof BaseLayerType) && GeneratedClassRenamingSubstitutionProcessor.isStringConcatType(wrapped)) {
                throw new AssertionError("All string concatenation classes should be substituted: " + type.toJavaName());
            }
        }
        return true;
    }
}
