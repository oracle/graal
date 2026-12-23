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
package com.oracle.svm.core.codecompression;

import org.graalvm.nativeimage.c.function.CodePointer;

import com.oracle.svm.core.code.CodeInfoAccess;
import com.oracle.svm.core.code.CodeInfoTable;
import com.oracle.svm.core.code.ImageCodeInfo;
import com.oracle.svm.shared.Uninterruptible;

/**
 * {@link ImageCompressedCodeInfo} is a singleton that is associated with runtime decompressed and
 * installed code, similar to how {@link ImageCodeInfo} is associated with the AOT compiled code
 * that resides in the regular code section. The two objects share code info encoding metadata,
 * but have different {@code codeStart}, {@code codeSize}, and {@code relativeIPOffset} values.
 * This allows both non-compressed and compressed code to share and reuse code info
 * metadata for stack-walking, exception unwinding etc. During encoding, it is as if all non-compressed
 * methods (R0...Rn) are placed at the beginning of a unified code section, followed by compressed
 * methods (C0...Cm) at the end shown in the example below.
 *
 * <pre>
* +-------------------------------------------------------------------+
* |  R0   |   R1   |      ...     |  Rn  |  C0  |  C1  |  ...  |  Cm  |
* +-------------------------------------------------------------------+
* ^                                      ^
* | ImageCodeInfo#codeStart              | CompressedCodeInfo#codeStart = initialized during isolate creation
* | ImageCodeInfo#relativeIPOffset = 0   | CompressedCodeInfo#relativeIPOffset = offset(C0)
* | ImageCodeInfo#codeSize = offset(C0)  | CompressedCodeInfo#codeSize = end(Cm) - offset(C0)
 * </pre>
 *
 * This enables us to "observe" both non-compressed and compressed methods as a part of a single code
 * section from the perspective of {@link CodeInfoAccess} and code info encoding, but have the
 * compressed code reside in a runtime allocated memory buffer, separate from the regular .text
 * section. {@link CodeInfoAccess#relativeIP} maps runtime code pointers to the build-time relative
 * IPs used by code info encodings by adding {@code relativeIPOffset}, which for the non-compressed code
 * info object is 0, but for compressed code is the starting offset of the first compressed method
 * C0.
 *
 * The lookup range ends at the end of the last compressed method. Final page padding remains
 * reserved for decompression and protection, but is outside this range.
 *
 * During isolate creation, we initialize the {@code CodeInfoImpl} object for compressed code and
 * link it with the current layer's {@code CodeInfoImpl} (see {@link CompressedCodeAddressResolver}).
 */
public final class ImageCompressedCodeInfo extends ImageCodeInfo {

    @Uninterruptible(reason = "Must be fully uninterruptible.")
    static void prepareCompressedCodeInfo(CodePointer runtimeCodeBuffer) {
        CodeCompressionSupport codeCompressionSupport = CodeCompressionSupport.singleton();
        var firstImageCodeInfo = CodeInfoTable.getFirstImageCodeInfo();
        var nextImageCodeInfo = CodeInfoAccess.getNextImageCodeInfo(firstImageCodeInfo);
        var compressedCodeInfo = CodeCompressionSupport.getCompressedImageCodeInfoStorage().getCodeInfo();
        prepareCodeInfo0(codeCompressionSupport.getCompressedImageCodeInfo(), compressedCodeInfo, nextImageCodeInfo);
        CodeInfoAccess.setNextImageCodeInfo(firstImageCodeInfo, compressedCodeInfo);
        CodeInfoAccess.setCodeStart(compressedCodeInfo, runtimeCodeBuffer);
    }
}
