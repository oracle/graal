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

import java.lang.reflect.Field;
import java.util.List;
import java.util.stream.Stream;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.code.CodeInfoTable;
import com.oracle.svm.core.code.ImageCodeInfo;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks that the names of reflectively accessible fields are encoded in the order of the fields,
 * and not in the order in which the fields were registered.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.ReflectionMetadataOrderTest$TestFeature")
public class ReflectionMetadataOrderTest {

    private static final String PREFIX = "reflectionMetadataOrder";

    public static class TestFeature implements Feature {
        @Override
        public void beforeAnalysis(BeforeAnalysisAccess a) {
            RuntimeReflection.register(ReflectionMetadataOrderFields.class);
            RuntimeReflection.register(ReflectionMetadataOrderFields.class.getDeclaredFields());
        }

        @Override
        public void beforeImageWrite(BeforeImageWriteAccess a) {
            String[] memberNames = ReflectionUtil.readField(ImageCodeInfo.class, "memberNames", CodeInfoTable.getCurrentLayerImageCodeCache());
            List<String> names = Stream.of(memberNames).filter(name -> name != null && name.startsWith(PREFIX)).toList();
            Assert.assertEquals("Encoded field names", Stream.of("A", "B", "C", "D", "E", "F").map(PREFIX::concat).toList(), names);
        }
    }

    @Test
    public void testLookup() throws ReflectiveOperationException {
        for (Field field : ReflectionMetadataOrderFields.class.getDeclaredFields()) {
            Assert.assertEquals(field.getName().substring(PREFIX.length()), String.valueOf((char) field.getInt(null)));
        }
    }
}

/** The fields are not declared in the order of their names. */
final class ReflectionMetadataOrderFields {
    static int reflectionMetadataOrderF = 'F';
    static int reflectionMetadataOrderB = 'B';
    static int reflectionMetadataOrderE = 'E';
    static int reflectionMetadataOrderA = 'A';
    static int reflectionMetadataOrderD = 'D';
    static int reflectionMetadataOrderC = 'C';
}
