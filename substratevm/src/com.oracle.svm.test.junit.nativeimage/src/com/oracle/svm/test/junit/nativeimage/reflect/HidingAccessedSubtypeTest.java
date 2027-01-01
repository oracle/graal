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
package com.oracle.svm.test.junit.nativeimage.reflect;

import java.util.ArrayList;
import java.util.List;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.annotate.Delete;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Registers classes for reflection whose overriding methods or hiding fields are deleted by a
 * substitution. Deleted members are never registered, so the image must record them as hiding
 * members. Otherwise a lookup on the class returns the member of the supertype. The result must be
 * the same for all members, independent of the order in which the supertype members are registered.
 *
 * Hiding members are only recorded without exact reachability metadata, which is the default for
 * this test image.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.reflect.HidingAccessedSubtypeTest$TestFeature")
public class HidingAccessedSubtypeTest {

    private static final String[] MEMBER_NAMES = {"first", "second", "third"};

    public static class TestFeature implements Feature {
        @Override
        public void beforeAnalysis(BeforeAnalysisAccess access) {
            RuntimeReflection.register(HidingAccessedSubtypeTypes.MethodChild.class);
            RuntimeReflection.register(HidingAccessedSubtypeTypes.FieldChild.class);
        }
    }

    @Test
    public void deletedMethodsHideSupertypeMethods() {
        List<String> notHidden = new ArrayList<>();
        for (String name : MEMBER_NAMES) {
            try {
                if (HidingAccessedSubtypeTypes.MethodChild.class.getMethod(name).getDeclaringClass() == HidingAccessedSubtypeTypes.MethodBase.class) {
                    notHidden.add(name);
                }
            } catch (NoSuchMethodException e) {
                /* Expected, the overriding method is deleted. */
            }
        }
        Assert.assertEquals("Names for which getMethod() returned the overridden method", List.of(), notHidden);
    }

    @Test
    public void deletedFieldsHideSupertypeFields() {
        List<String> notHidden = new ArrayList<>();
        for (String name : MEMBER_NAMES) {
            try {
                if (HidingAccessedSubtypeTypes.FieldChild.class.getField(name).getDeclaringClass() == HidingAccessedSubtypeTypes.FieldBase.class) {
                    notHidden.add(name);
                }
            } catch (NoSuchFieldException e) {
                /* Expected, the hiding field is deleted. */
            }
        }
        Assert.assertEquals("Names for which getField() returned the hidden field", List.of(), notHidden);
    }
}

/**
 * The types are not nested in the test class so that registering the test class for reflection does
 * not affect them.
 */
final class HidingAccessedSubtypeTypes {

    public static class MethodBase {
        public int first() {
            return 1;
        }

        public int second() {
            return 1;
        }

        public int third() {
            return 1;
        }
    }

    public static class MethodChild extends MethodBase {
        @Override
        public int first() {
            return 2;
        }

        @Override
        public int second() {
            return 2;
        }

        @Override
        public int third() {
            return 2;
        }
    }

    public static class FieldBase {
        public int first = 1;
        public int second = 1;
        public int third = 1;
    }

    @SuppressWarnings("hiding")
    public static class FieldChild extends FieldBase {
        public int first = 2;
        public int second = 2;
        public int third = 2;
    }
}

@TargetClass(HidingAccessedSubtypeTypes.MethodChild.class)
final class Target_com_oracle_svm_test_junit_nativeimage_reflect_HidingAccessedSubtypeTypes_MethodChild {
    @Delete
    native int first();

    @Delete
    native int second();

    @Delete
    native int third();
}

@TargetClass(HidingAccessedSubtypeTypes.FieldChild.class)
final class Target_com_oracle_svm_test_junit_nativeimage_reflect_HidingAccessedSubtypeTypes_FieldChild {
    @Delete int first;
    @Delete int second;
    @Delete int third;
}
