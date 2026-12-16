/*
 * Copyright (c) 2015, 2017, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.locks;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Replaces guest objects of one exact class during image building. After the builder matches the
 * source type, it uses the guest object constant as the cache key so repeated references receive
 * the same replacement. The factory creates and registers the replacement on the first lookup.
 */
final class ClassInstanceReplacer {
    private final ResolvedJavaType sourceClass;
    private final Function<JavaConstant, JavaConstant> createReplacement;
    private final Map<JavaConstant, JavaConstant> replacements = new ConcurrentHashMap<>();

    /** Associates an exact guest type with its replacement factory and a separate cache. */
    ClassInstanceReplacer(ResolvedJavaType sourceClass, Function<JavaConstant, JavaConstant> createReplacement) {
        this.sourceClass = sourceClass;
        this.createReplacement = createReplacement;
    }

    /** Tests the exact type so that runtime implementations are not replaced again. */
    boolean matches(ResolvedJavaType type) {
        return sourceClass.equals(type);
    }

    /** Returns the unique replacement for a source constant of the matched type. */
    JavaConstant replace(JavaConstant source) {
        return replacements.computeIfAbsent(source, createReplacement);
    }
}
