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

import org.graalvm.nativeimage.c.CContext;
import org.graalvm.nativeimage.c.constant.CConstant;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.c.function.CLibrary;
import org.graalvm.nativeimage.c.struct.AllowNarrowingCast;
import org.graalvm.nativeimage.c.struct.CField;
import org.graalvm.nativeimage.c.struct.CStruct;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.word.Pointer;
import org.graalvm.word.PointerBase;
import org.graalvm.word.UnsignedWord;

@CLibrary("z")
@CContext(ZLibDirectives.class)
final class ZLib {
    static final class Constants {
        @CConstant("Z_OK")
        static native int ok();

        @CConstant("MAX_WBITS")
        static native int maxWBits();

        @CConstant("Z_FINISH")
        static native int finish();

        @CConstant("Z_STREAM_END")
        static native int streamEnd();
    }

    static final class NoTransition {
        @CFunction(value = "inflateInit2_", transition = CFunction.Transition.NO_TRANSITION)
        static native int inflateInit2(ZStream stream, int windowBits, CCharPointer version, int sizeOfStream);

        @CFunction(transition = CFunction.Transition.NO_TRANSITION)
        static native int inflate(ZStream stream, int flush);

        @CFunction(transition = CFunction.Transition.NO_TRANSITION)
        static native int inflateEnd(ZStream stream);

        @CFunction(transition = CFunction.Transition.NO_TRANSITION)
        static native CCharPointer zlibVersion();
    }

    @CStruct(value = "z_stream")
    interface ZStream extends PointerBase {
        @CField(value = "next_in")
        void setNextIn(Pointer value);

        @CField(value = "next_out")
        void setNextOut(Pointer value);

        @CField(value = "avail_in")
        @AllowNarrowingCast
        void setAvailIn(UnsignedWord value);

        @CField(value = "avail_out")
        @AllowNarrowingCast
        void setAvailOut(UnsignedWord value);
    }
}
