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

import java.util.List;

import org.graalvm.nativeimage.hosted.Feature;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.FeatureImpl.AfterAnalysisAccessImpl;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Tests the implicit {@code toString} method of records. The JDK generates hidden classes for it.
 * They must not be in the image, because their number depends on the order in which the image builder
 * parses the methods.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.RecordToStringTest$TestFeature")
public class RecordToStringTest {

    public static class TestFeature implements Feature {
        @Override
        public void afterAnalysis(AfterAnalysisAccess access) {
            List<String> hiddenClasses = ((AfterAnalysisAccessImpl) access).getUniverse().getTypes().stream() //
                            .filter(type -> type.isReachable() && type.toJavaName().startsWith("java.lang.String$$StringConcat")) //
                            .map(type -> type.toJavaName()).toList();
            Assert.assertEquals("String concatenation classes in the image", List.of(), hiddenClasses);
        }
    }

    record Empty() {
    }

    record Primitives(boolean z, byte b, short s, char c, int i, long j, float f, double d) {
    }

    record References(Object object, String string, int[] array) {
    }

    record Generic<T>(T value) {
    }

    record Accessor(int value) {
        @Override
        public int value() {
            return -value;
        }
    }

    static final class Throwing {
        @Override
        public String toString() {
            throw new IllegalStateException("expected");
        }
    }

    static final class NullString {
        @Override
        public String toString() {
            return null;
        }
    }

    @Test
    public void testPrimitives() {
        Assert.assertEquals("Primitives[z=true, b=-1, s=-300, c=x, i=-2147483648, j=9223372036854775807, f=NaN, d=-0.0]",
                        new Primitives(true, (byte) -1, (short) -300, 'x', Integer.MIN_VALUE, Long.MAX_VALUE, Float.NaN, -0.0).toString());
        Assert.assertEquals("Primitives[z=false, b=1, s=2, c=\u20ac, i=0, j=0, f=1.0E10, d=1.0E-5]",
                        new Primitives(false, (byte) 1, (short) 2, '\u20ac', 0, 0, 1e10f, 1e-5).toString());
    }

    @Test
    public void testReferences() {
        Assert.assertEquals("References[object=null, string=null, array=null]", new References(null, null, null).toString());
        Assert.assertEquals("References[object=null, string=\u20ac, array=null]", new References(new NullString(), "\u20ac", null).toString());
        Assert.assertEquals("Generic[value=Generic[value=[1, 2]]]", new Generic<>(new Generic<>(List.of(1, 2))).toString());
    }

    @Test
    public void testFieldsAreUsedInsteadOfAccessors() {
        Accessor accessor = new Accessor(5);
        Assert.assertEquals(-5, accessor.value());
        Assert.assertEquals("Accessor[value=5]", accessor.toString());
    }

    @Test
    public void testNoComponents() {
        Assert.assertEquals("Empty[]", new Empty().toString());
    }

    @Test
    public void testExceptionIsPropagated() {
        IllegalStateException exception = Assert.assertThrows(IllegalStateException.class, () -> new Generic<>(new Throwing()).toString());
        Assert.assertEquals("expected", exception.getMessage());
    }
}
