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
package com.oracle.svm.core.heap;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.DuplicatedInNativeCode;

import jdk.graal.compiler.core.common.util.AbstractTypeReader;

/**
 * Run semantics shared by stack-reference-map verification and GC decoding. Readers separately
 * decode the signed variable-length integers; the verifier also checks their ranges and bounds.
 * A negative first gap is an ordinary stack offset. Later negative gaps introduce derived runs.
 */
@DuplicatedInNativeCode
public final class CodeReferenceMapFormat {
    private CodeReferenceMapFormat() {
    }

    /** Uninterruptible duplicate of {@link AbstractTypeReader#decodeSign}. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static long decodeSign(long value) {
        return (value >>> 1) ^ -(value & 1);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean isEndOfMap(long gap, long count) {
        return gap == 0 && count == 0;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean isDerivedRun(boolean first, long gap) {
        return !first && gap < 0;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static long gapSize(long gap, boolean derived) {
        return derived ? -(gap + 1) : gap;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean isCompressed(long signedCount) {
        return signedCount < 0;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static long referenceCount(long signedCount) {
        return signedCount < 0 ? -signedCount : signedCount;
    }
}
