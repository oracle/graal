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
package com.oracle.svm.core.codecompression;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import jdk.graal.compiler.core.common.NumUtil;

/** Page-aligned code and data ranges in the runtime reservation. */
@Platforms(Platform.HOSTED_ONLY.class)
public record DecompressedCodeAndDataLayout(int runtimeDecompressedCodeBufferSize, int runtimeDecompressedDataOffset,
                int decompressedDataSize, int pageAlignedDecompressedDataSize, int totalDecompressedSize) {

    public static DecompressedCodeAndDataLayout create(int codeSize, int dataSize, int pageSize) {
        assert codeSize >= 0 && dataSize >= 0 && pageSize > 0;
        assert codeSize % pageSize == 0;
        int dataOffset = Math.toIntExact(NumUtil.roundUp((long) codeSize, pageSize));
        int dataRegionSize = Math.toIntExact(NumUtil.roundUp((long) dataSize, pageSize));
        int reservationSize = Math.addExact(dataOffset, dataRegionSize);
        return new DecompressedCodeAndDataLayout(codeSize, dataOffset, dataSize, dataRegionSize, reservationSize);
    }
}
