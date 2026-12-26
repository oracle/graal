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

import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import org.graalvm.nativeimage.hosted.Feature;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.FeatureImpl.BeforeCompilationAccessImpl;
import com.oracle.svm.hosted.meta.HostedField;
import com.oracle.svm.hosted.meta.HostedMetaAccess;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks that static fields of the same kind are laid out by class and name, and not in the order
 * in which the static analysis found them.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.StaticFieldOrderTest$TestFeature")
public class StaticFieldOrderTest {

    public static class TestFeature implements Feature {
        @Override
        public void beforeCompilation(BeforeCompilationAccess a) {
            HostedMetaAccess metaAccess = ((BeforeCompilationAccessImpl) a).getMetaAccess();
            for (Class<?> type : List.of(int.class, String.class)) {
                List<HostedField> fields = Stream.of(StaticFieldOrderFields.class.getDeclaredFields()) //
                                .filter(field -> field.getType() == type).map(metaAccess::lookupJavaField).toList();
                Assert.assertEquals("Number of fields", 6, fields.size());
                for (HostedField field : fields) {
                    Assert.assertTrue(field + " must have a location", field.hasLocation());
                }
                Assert.assertEquals("Order of the static fields with type " + type.getName(),
                                fields.stream().map(HostedField::getName).sorted().toList(),
                                fields.stream().sorted(Comparator.comparingInt(HostedField::getLocation)).map(HostedField::getName).toList());
            }
        }
    }

    @Test
    public void testAccess() {
        String value = System.getProperty("java.version", "");
        StaticFieldOrderFields.set(value.length(), value);
        Assert.assertEquals(6 * value.length(), StaticFieldOrderFields.sum());
        Assert.assertEquals(value.repeat(6), StaticFieldOrderFields.concat());
    }
}

/** The fields are not declared in the order of their names. */
final class StaticFieldOrderFields {
    static int intF;
    static int intB;
    static int intE;
    static int intA;
    static int intD;
    static int intC;

    static String stringF;
    static String stringB;
    static String stringE;
    static String stringA;
    static String stringD;
    static String stringC;

    static void set(int intValue, String stringValue) {
        intF = intValue;
        intB = intValue;
        intE = intValue;
        intA = intValue;
        intD = intValue;
        intC = intValue;
        stringF = stringValue;
        stringB = stringValue;
        stringE = stringValue;
        stringA = stringValue;
        stringD = stringValue;
        stringC = stringValue;
    }

    static int sum() {
        return intA + intB + intC + intD + intE + intF;
    }

    static String concat() {
        return stringA + stringB + stringC + stringD + stringE + stringF;
    }
}
