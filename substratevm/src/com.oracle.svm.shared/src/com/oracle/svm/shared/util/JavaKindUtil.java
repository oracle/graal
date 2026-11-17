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
package com.oracle.svm.shared.util;

import com.oracle.svm.espresso.classfile.JavaKind;

/**
 * Utilities for the guest-facing {@link JavaKind}, not JVMCI's {@code jdk.vm.ci.meta.JavaKind}.
 */
public final class JavaKindUtil {

    private JavaKindUtil() {
    }

    /**
     * Returns the kind for a non-null Java class. All reference types, including arrays, map to
     * {@link JavaKind#Object}; {@code void.class} maps to {@link JavaKind#Void}.
     */
    public static JavaKind fromJavaClass(Class<?> clazz) {
        if (!clazz.isPrimitive()) {
            return JavaKind.Object;
        }
        if (clazz == boolean.class) {
            return JavaKind.Boolean;
        }
        if (clazz == byte.class) {
            return JavaKind.Byte;
        }
        if (clazz == short.class) {
            return JavaKind.Short;
        }
        if (clazz == char.class) {
            return JavaKind.Char;
        }
        if (clazz == int.class) {
            return JavaKind.Int;
        }
        if (clazz == float.class) {
            return JavaKind.Float;
        }
        if (clazz == long.class) {
            return JavaKind.Long;
        }
        if (clazz == double.class) {
            return JavaKind.Double;
        }
        if (clazz == void.class) {
            return JavaKind.Void;
        }
        throw VMError.shouldNotReachHere("Unexpected primitive class: " + clazz);
    }
}
