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

package com.oracle.svm.test.junit.nativeimage;

import java.lang.invoke.MethodType;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.FeatureImpl.AfterHeapLayoutAccessImpl;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

import jdk.vm.ci.meta.JavaConstant;

/**
 * Checks that method types with equal parameters share the parameter array in the image heap, also
 * if they were created independently.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.MethodTypeParametersTest$TestFeature")
public class MethodTypeParametersTest {

    static final class Parameter {
    }

    static final class MethodTypes {
        static final MethodType FIRST = MethodType.methodType(int.class, Parameter.class, String.class);
        static final MethodType SECOND = MethodType.methodType(long.class, Parameter.class, String.class);
    }

    public static class TestFeature implements Feature {
        @Override
        public void beforeAnalysis(BeforeAnalysisAccess access) {
            RuntimeClassInitialization.initializeAtBuildTime(MethodTypes.class);
            Class<?>[] first = ReflectionUtil.readField(MethodType.class, "ptypes", MethodTypes.FIRST);
            Class<?>[] second = ReflectionUtil.readField(MethodType.class, "ptypes", MethodTypes.SECOND);
            Assert.assertNotSame("The JDK does not share these arrays", first, second);
        }

        @Override
        public void afterHeapLayout(AfterHeapLayoutAccess a) {
            AfterHeapLayoutAccessImpl access = (AfterHeapLayoutAccessImpl) a;
            Map<Object, JavaConstant> constants = new IdentityHashMap<>();
            for (var object : access.getHeap().getObjects()) {
                if (object.getObject() instanceof MethodType type) {
                    constants.put(type, object.getConstant());
                }
            }
            JavaConstant first = readParameters(access, constants.get(MethodTypes.FIRST));
            Assert.assertFalse(first.isNull());
            Assert.assertEquals(first, readParameters(access, constants.get(MethodTypes.SECOND)));
        }

        private static JavaConstant readParameters(AfterHeapLayoutAccessImpl access, JavaConstant methodType) {
            var field = access.getMetaAccess().lookupJavaField(ReflectionUtil.lookupField(MethodType.class, "ptypes"));
            return access.getHeap().hConstantReflection.readFieldValue(field, methodType);
        }
    }

    @Test
    public void testMethodTypes() {
        Assert.assertEquals(int.class, MethodTypes.FIRST.returnType());
        Assert.assertEquals(long.class, MethodTypes.SECOND.returnType());
        for (MethodType type : List.of(MethodTypes.FIRST, MethodTypes.SECOND)) {
            Assert.assertEquals(List.of(Parameter.class, String.class), type.parameterList());
            /* The returned array is a copy. */
            type.parameterArray()[0] = Object.class;
            Assert.assertEquals(Parameter.class, type.parameterType(0));
        }
        Assert.assertSame(MethodTypes.FIRST, MethodType.methodType(int.class, Parameter.class, String.class));
    }
}
