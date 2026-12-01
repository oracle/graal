/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.guest.staging.core.headers;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CCharPointerPointer;
import org.graalvm.word.PointerBase;
import org.graalvm.word.SignedWord;
import org.graalvm.word.UnsignedWord;

import com.oracle.svm.shared.Uninterruptible;

/**
 * Platform-independent LibC support. Use {@link LibC} for general libc operations. Use a native
 * memory API for allocation and release, and release memory through the same API that allocated it.
 * <p>
 * The allocation methods below back those memory APIs and form one raw libc allocation family:
 * memory obtained through {@link #malloc}, {@link #calloc}, or {@link #realloc} must be released
 * through {@link #free}.
 * Runtime code that needs Native Image allocation tracking must instead use the appropriate
 * tracking-aware memory API and release the memory through that same API. Conversely,
 * {@link LibC#free} is only for memory allocated directly by libc or other native code.
 */
public interface LibCSupport {
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    int errno();

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    void setErrno(int value);

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    <T extends PointerBase> T memcpy(T dest, PointerBase src, UnsignedWord n);

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    <T extends PointerBase> int memcmp(T s1, T s2, UnsignedWord n);

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    <T extends PointerBase> T memmove(T dest, PointerBase src, UnsignedWord n);

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    <T extends PointerBase> T memset(T s, SignedWord c, UnsignedWord n);

    /** Don't call this directly, see {@code NativeMemory} for more details. */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    <T extends PointerBase> T malloc(UnsignedWord size);

    /** Don't call this directly, see {@code NativeMemory} for more details. */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    <T extends PointerBase> T calloc(UnsignedWord nmemb, UnsignedWord size);

    /** Don't call this directly, see {@code NativeMemory} for more details. */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    <T extends PointerBase> T realloc(PointerBase ptr, UnsignedWord size);

    /** Don't call this directly, see {@code NativeMemory} for more details. */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    void free(PointerBase ptr);

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    void exit(int status);

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    void abort();

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    UnsignedWord strlen(CCharPointer str);

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    CCharPointer strdup(CCharPointer str);

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    int strcmp(CCharPointer s1, CCharPointer s2);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int strncmp(CCharPointer s1, CCharPointer s2, UnsignedWord n);

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    int isdigit(int c);

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    UnsignedWord strtoull(CCharPointer string, CCharPointerPointer endPtr, int base);
}
