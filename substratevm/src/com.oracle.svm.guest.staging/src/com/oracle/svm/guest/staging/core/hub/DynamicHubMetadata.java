/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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

package com.oracle.svm.guest.staging.core.hub;

/** Typed metadata operations associated with a {@link DynamicHub}. */
public interface DynamicHubMetadata {

    /**
     * @return null or a value compatible with {@code java.lang.Class.EnclosingMethodInfo(Object[])}
     */
    Object[] getEnclosingMethod(DynamicHub declaringClass);

    Object[] getSigners(DynamicHub declaringClass);

    byte[] getRawAnnotations(DynamicHub declaringClass);

    byte[] getRawTypeAnnotations(DynamicHub declaringClass);

    Class<?>[] getDeclaredClasses(DynamicHub declaringClass);

    Class<?>[] getNestMembers(DynamicHub declaringClass);

    /**
     * Returns the nest host for {@code declaringClass}. Image metadata already has this value
     * cached on the hub; an uncached lookup is only supported for runtime-loaded classes.
     */
    Class<?> getNestHost(DynamicHub declaringClass);

    /**
     * Sets the signers for {@code declaringClass}. Runtime metadata stores signers for non-array
     * classes; image metadata cannot be changed at run time.
     */
    void setSigners(DynamicHub declaringClass, Object[] signers);

    /**
     * Returns the permitted subclasses for {@code declaringClass}.
     * <p>
     * This method must only be called when {@code declaringClass} represents a sealed type.
     */
    Class<?>[] getPermittedSubClasses(DynamicHub declaringClass);
}
