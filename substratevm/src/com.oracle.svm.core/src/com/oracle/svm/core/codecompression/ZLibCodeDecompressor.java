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

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.c.CContext;
import org.graalvm.nativeimage.c.struct.SizeOf;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.guest.staging.core.headers.LibC;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.DisallowLayered;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;

/**
 * Code decompressor that uses zlib's gzip algorithm to decompress compressed code.
 */
@CContext(ZLibDirectives.class)
@SingletonTraits(access = AllAccess.class, layeredCallbacks = NoLayeredCallbacks.class, other = DisallowLayered.class)
public final class ZLibCodeDecompressor extends CodeDecompressor {

    private static final int DECOMPRESS_ERROR_CODE = -1;

    @Override
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public int decompress(Pointer compressedInputStart, UnsignedWord compressedInputSize, Pointer outputStart, UnsignedWord outputBufferSize) {
        ZLib.ZStream stream = StackValue.get(ZLib.ZStream.class);
        LibC.memset(stream, Word.zero(), SizeOf.unsigned(ZLib.ZStream.class));

        /* Use MAX_WBITS + 16 to initialize inflateInit2 for gzip decompression. */
        int windowBits = ZLib.Constants.maxWBits() + 16;
        int result = ZLib.NoTransition.inflateInit2(stream, windowBits, ZLib.NoTransition.zlibVersion(), SizeOf.get(ZLib.ZStream.class));
        if (result != ZLib.Constants.ok()) {
            return DECOMPRESS_ERROR_CODE;
        }

        /* Set the necessary ZStream fields for gzip decompression. */
        stream.setNextIn(compressedInputStart);
        stream.setAvailIn(compressedInputSize);

        stream.setNextOut(outputStart);
        stream.setAvailOut(outputBufferSize);

        result = ZLib.NoTransition.inflate(stream, ZLib.Constants.finish());
        ZLib.NoTransition.inflateEnd(stream);
        if (result == ZLib.Constants.streamEnd()) {
            return CodeDecompressor.DECOMPRESS_SUCCESS_CODE;
        }
        return DECOMPRESS_ERROR_CODE;
    }

}
