/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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

package com.oracle.graal.pointsto.meta;

import java.lang.annotation.Annotation;

import com.oracle.graal.pointsto.heap.ImageHeapConstant;
import com.oracle.graal.pointsto.heap.TypedConstant;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.util.GuestAnnotationAccess;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.OriginalMethodProvider;

import jdk.graal.compiler.core.common.spi.MetaAccessExtensionProvider;
import jdk.graal.compiler.debug.GraalError;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

public class AnalysisMetaAccessExtensionProvider implements MetaAccessExtensionProvider {
    @SuppressWarnings("unchecked") //
    private static final Class<? extends Annotation> LAMBDA_FORM_COMPILED = (Class<? extends Annotation>) ReflectionUtil.lookupClass("java.lang.invoke.LambdaForm$Compiled");

    private final AnalysisUniverse aUniverse;

    public AnalysisMetaAccessExtensionProvider(AnalysisUniverse aUniverse) {
        this.aUniverse = aUniverse;
    }

    @Override
    public JavaKind getStorageKind(JavaType type) {
        return ((AnalysisType) type).getStorageKind();
    }

    @Override
    public boolean canConstantFoldDynamicAllocation(ResolvedJavaType t) {
        AnalysisType type = (AnalysisType) t;
        if (aUniverse.sealed()) {
            /* Static analysis has finished, e.g., we are applying static analysis results. */
            return type.isInstantiated();
        } else {
            /* Static analysis is still running, so it will mark the type as instantiated. */
            return true;
        }
    }

    @Override
    public boolean canConstantFoldClass(ResolvedJavaType type) {
        /*
         * Before sealing, scanning a folded constant can make the type reachable. Graph
         * strengthening also uses this provider after sealing, when the shared rule applies.
         */
        return !aUniverse.sealed() || canConstantFoldClassAfterAnalysis((AnalysisType) type);
    }

    public static boolean canConstantFoldClassAfterAnalysis(AnalysisType type) {
        /*
         * Closed-world strengthening removes impossible receiver types, so it can fold without a
         * reachability check. An open-world compilation requires the type to be reachable already.
         * This query leaves reachability unchanged.
         */
        return type.getUniverse().hostVM().isClosedTypeWorld() || type.isReachable();
    }

    @Override
    public boolean isGuaranteedSafepoint(ResolvedJavaMethod method, boolean isDirect) {
        throw GraalError.unimplementedOverride(); // ExcludeFromJacocoGeneratedReport
    }

    @Override
    public boolean isLambdaFormCompiled(ResolvedJavaMethod method) {
        return isLambdaFormCompiledMethod(method);
    }

    public static boolean isLambdaFormCompiledMethod(ResolvedJavaMethod method) {
        ResolvedJavaMethod original = OriginalMethodProvider.getOriginalMethod(method);
        if (original instanceof BaseLayerMethod) {
            /*
             * Base layer methods are not from GuestAccess' host JVMCI provider, but their persisted
             * annotations are available.
             */
            return GuestAnnotationAccess.isAnnotationPresent(original, LAMBDA_FORM_COMPILED);
        }
        return original != null && GuestAccess.get().getProviders().getMetaAccessExtensionProvider().isLambdaFormCompiled(original);
    }

    @Override
    public boolean canVirtualize(ResolvedJavaType instanceType) {
        return true;
    }

    @Override
    public ResolvedJavaField getStaticFieldForAccess(JavaConstant base, long offset, JavaKind accessKind) {
        JavaConstant hostedObject;
        if (base instanceof ImageHeapConstant imageHeapConstant) {
            hostedObject = imageHeapConstant.getHostedObject();
            if (hostedObject == null) {
                return null;
            }
            assert !(hostedObject instanceof ImageHeapConstant);
        } else if (!(base instanceof TypedConstant)) {
            /*
             * Ideally, this path should be unreachable, i.e., we should only see TypedConstant. But
             * the image heap scanning during static analysis is not implemented cleanly enough and
             * invokes this method both with image heap constants and original HotSpot object
             * constants. See AnalysisMetaAccess.lookupJavaType.
             */
            hostedObject = base;
        } else {
            return null;
        }
        MetaAccessExtensionProvider original = GuestAccess.get().getProviders().getMetaAccessExtensionProvider();
        return aUniverse.lookup(original.getStaticFieldForAccess(hostedObject, offset, accessKind));
    }
}
