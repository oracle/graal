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
import java.util.BitSet;
import java.util.Optional;
import java.util.StringTokenizer;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks that method types in the image heap are part of the intern table that is used at run time.
 */
@NativeImageBuildArgs("--initialize-at-build-time=com.oracle.svm.test.junit.nativeimage.MethodTypeInternTableTest$BuildTimeMethodTypes")
public class MethodTypeInternTableTest {

    static class BuildTimeMethodTypes {
        static final Class<?>[] CLASSES = {BitSet.class, StringTokenizer.class, Optional.class, short.class, long[].class};
        static final MethodType[] TYPES = new MethodType[CLASSES.length * CLASSES.length];

        static {
            for (int i = 0; i < TYPES.length; i++) {
                TYPES[i] = create(i);
            }
        }

        static MethodType create(int index) {
            Class<?> first = CLASSES[index / CLASSES.length];
            Class<?> second = CLASSES[index % CLASSES.length];
            return MethodType.methodType(first, second, second, first);
        }
    }

    @Test
    public void testIdentity() {
        for (int i = 0; i < BuildTimeMethodTypes.TYPES.length; i++) {
            Assert.assertSame(BuildTimeMethodTypes.TYPES[i], BuildTimeMethodTypes.create(i));
        }
    }
}
