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

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.FeatureImpl.AfterHeapLayoutAccessImpl;
import com.oracle.svm.hosted.image.NativeImageHeap;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

import jdk.vm.ci.meta.JavaConstant;

/**
 * Checks that the image heap does not depend on whether copies of a reflection object were created
 * from the same root object, which depends on the garbage collections of the image builder.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.ReflectionObjectCopiesTest$TestFeature")
public class ReflectionObjectCopiesTest {

    public static class TestFeature implements Feature {
        @Override
        public void beforeAnalysis(BeforeAnalysisAccess access) {
            RuntimeClassInitialization.initializeAtBuildTime(ReflectionObjects.class);
            for (int i = 0; i < 2; i++) {
                /* These methods create new root objects for each call. */
                Method[] methods = ReflectionUtil.invokeMethod(ReflectionUtil.lookupMethod(Class.class, "getDeclaredMethods0", boolean.class), Target.class, false);
                Constructor<?>[] constructors = ReflectionUtil.invokeMethod(ReflectionUtil.lookupMethod(Class.class, "getDeclaredConstructors0", boolean.class), Target.class, false);
                Field[] fields = ReflectionUtil.invokeMethod(ReflectionUtil.lookupMethod(Class.class, "getDeclaredFields0", boolean.class), Target.class, false);
                ReflectionObjects.METHODS[i] = copy(Method.class, methods[0]);
                ReflectionObjects.CONSTRUCTORS[i] = copy(Constructor.class, constructors[0]);
                ReflectionObjects.FIELDS[i] = copy(Field.class, fields[0]);
            }
            Assert.assertNotSame(ReflectionUtil.readField(Method.class, "root", ReflectionObjects.METHODS[0]), ReflectionUtil.readField(Method.class, "root", ReflectionObjects.METHODS[1]));
            RuntimeReflection.register(ReflectionObjects.METHODS);
            RuntimeReflection.register(ReflectionObjects.CONSTRUCTORS);
            RuntimeReflection.register(ReflectionObjects.FIELDS);
        }

        private static <T> T copy(Class<T> type, T root) {
            return ReflectionUtil.invokeMethod(ReflectionUtil.lookupMethod(type, "copy"), root);
        }

        @Override
        public void afterHeapLayout(AfterHeapLayoutAccess a) {
            AfterHeapLayoutAccessImpl access = (AfterHeapLayoutAccessImpl) a;
            NativeImageHeap heap = access.getHeap();
            Map<Object, JavaConstant> constants = new IdentityHashMap<>();
            for (var object : heap.getObjects()) {
                Object hosted = object.getObject();
                if (hosted instanceof AccessibleObject) {
                    constants.put(hosted, object.getConstant());
                }
            }
            check(access, constants, Method.class, ReflectionObjects.METHODS, List.of("parameterTypes", "exceptionTypes", "signature"));
            check(access, constants, Constructor.class, ReflectionObjects.CONSTRUCTORS, List.of("parameterTypes", "exceptionTypes", "signature"));
            check(access, constants, Field.class, ReflectionObjects.FIELDS, List.of("signature"));
        }

        private static void check(AfterHeapLayoutAccessImpl access, Map<Object, JavaConstant> constants, Class<?> type, Object[] copies, List<String> sharedFields) {
            for (Object copy : copies) {
                Assert.assertTrue(read(access, constants, type, "root", copy).isNull());
            }
            for (String name : sharedFields) {
                JavaConstant value = read(access, constants, type, name, copies[0]);
                Assert.assertFalse(name, value.isNull());
                Assert.assertEquals(type + "." + name, value, read(access, constants, type, name, copies[1]));
            }
        }

        private static JavaConstant read(AfterHeapLayoutAccessImpl access, Map<Object, JavaConstant> constants, Class<?> type, String name, Object receiver) {
            var field = access.getMetaAccess().lookupJavaField(ReflectionUtil.lookupField(type, name));
            return access.getHeap().hConstantReflection.readFieldValue(field, constants.get(receiver));
        }
    }

    // Checkstyle: allow direct annotation access

    @Test
    public void testMethods() throws ReflectiveOperationException {
        Assert.assertEquals(ReflectionObjects.METHODS[0], ReflectionObjects.METHODS[1]);
        for (Method method : ReflectionObjects.METHODS) {
            Assert.assertEquals(List.of("a"), method.invoke(new Target<>("x"), List.of("a")));
            Assert.assertEquals("method", method.getAnnotation(Name.class).value());
            Assert.assertEquals("java.util.List<T>", method.getGenericReturnType().getTypeName());
            Assert.assertArrayEquals(new Class<?>[]{List.class}, method.getParameterTypes());
            Assert.assertNotSame(method.getParameterTypes(), method.getParameterTypes());
            Assert.assertArrayEquals(new Class<?>[]{IllegalStateException.class}, method.getExceptionTypes());
        }
    }

    @Test
    public void testConstructors() throws ReflectiveOperationException {
        Assert.assertEquals(ReflectionObjects.CONSTRUCTORS[0], ReflectionObjects.CONSTRUCTORS[1]);
        for (Constructor<?> constructor : ReflectionObjects.CONSTRUCTORS) {
            Assert.assertEquals("y", ((Target<?>) constructor.newInstance("y")).value);
            Assert.assertEquals("constructor", constructor.getAnnotation(Name.class).value());
        }
    }

    @Test
    public void testFields() throws ReflectiveOperationException {
        Assert.assertEquals(ReflectionObjects.FIELDS[0], ReflectionObjects.FIELDS[1]);
        for (Field field : ReflectionObjects.FIELDS) {
            Assert.assertEquals("z", field.get(new Target<>("z")));
            Assert.assertEquals("field", field.getAnnotation(Name.class).value());
        }
    }

    // Checkstyle: disallow direct annotation access

    @Retention(RetentionPolicy.RUNTIME)
    @interface Name {
        String value();
    }

    static class Target<T> {
        @Name("field") final T value;

        @Name("constructor")
        Target(T value) throws IllegalStateException {
            this.value = value;
        }

        @Name("method")
        List<T> method(List<T> list) throws IllegalStateException {
            return list;
        }
    }
}

final class ReflectionObjects {
    static final Method[] METHODS = new Method[2];
    static final Constructor<?>[] CONSTRUCTORS = new Constructor<?>[2];
    static final Field[] FIELDS = new Field[2];
}
