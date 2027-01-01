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
package com.oracle.svm.guest.staging.reflect.target;

import java.lang.reflect.Executable;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.hosted.FieldValueTransformer;

/**
 * Shares equal signatures, parameter types and exception types of reflection objects in the image
 * heap. The JDK shares them only between the copies of one root object. It refers to the root
 * objects with a {@link java.lang.ref.SoftReference}, so whether two copies of a method have the
 * same root depends on the garbage collections of the image builder. The arrays are never exposed
 * to users, e.g., {@link Executable#getParameterTypes()} returns a copy.
 */
@Platforms(Platform.HOSTED_ONLY.class)
final class SharedReflectionDataTransformer implements FieldValueTransformer {
    private static final ConcurrentHashMap<Object, Object> sharedValues = new ConcurrentHashMap<>();

    @Override
    public Object transform(Object receiver, Object originalValue) {
        if (originalValue == null) {
            return null;
        }
        Object key = originalValue instanceof Class<?>[] types ? List.of(types) : originalValue;
        return sharedValues.computeIfAbsent(key, k -> originalValue);
    }
}
