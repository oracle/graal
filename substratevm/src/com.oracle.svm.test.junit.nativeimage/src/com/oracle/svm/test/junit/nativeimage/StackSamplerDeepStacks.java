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
package com.oracle.svm.test.junit.nativeimage;

import java.util.Optional;
import java.util.function.IntSupplier;

import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.NeverInline;

/**
 * A recursion whose physical frames each stand for {@link #FRAMES_PER_PHYSICAL_FRAME} frames, for
 * the tests of the stack sampler. It is not in a test class: JUnit keeps the annotations of the
 * methods of a test class in the image, where {@link AlwaysInline} is not available.
 */
public final class StackSamplerDeepStacks {
    /** The frames that each physical frame of {@link #recurseInlinedUnderTheJdk} stands for. */
    public static final int FRAMES_PER_PHYSICAL_FRAME = 10;

    private StackSamplerDeepStacks() {
    }

    /**
     * Calls {@code walk} at {@code depth} physical frames of this method, from under a frame of the
     * JDK, {@link Optional#orElseGet}. Each physical frame is this method and the nine methods
     * inlined into it, through which it calls itself.
     */
    @NeverInline("The walk needs one physical frame for each level")
    public static int recurseInlinedUnderTheJdk(int depth, IntSupplier walk) {
        if (depth == 0) {
            return Optional.<Integer> empty().orElseGet(walk::getAsInt);
        }
        return inlined1(depth, walk) + 1;
    }

    @AlwaysInline("A physical frame of recurseInlinedUnderTheJdk stands for several frames")
    private static int inlined1(int depth, IntSupplier walk) {
        return inlined2(depth, walk);
    }

    @AlwaysInline("A physical frame of recurseInlinedUnderTheJdk stands for several frames")
    private static int inlined2(int depth, IntSupplier walk) {
        return inlined3(depth, walk);
    }

    @AlwaysInline("A physical frame of recurseInlinedUnderTheJdk stands for several frames")
    private static int inlined3(int depth, IntSupplier walk) {
        return inlined4(depth, walk);
    }

    @AlwaysInline("A physical frame of recurseInlinedUnderTheJdk stands for several frames")
    private static int inlined4(int depth, IntSupplier walk) {
        return inlined5(depth, walk);
    }

    @AlwaysInline("A physical frame of recurseInlinedUnderTheJdk stands for several frames")
    private static int inlined5(int depth, IntSupplier walk) {
        return inlined6(depth, walk);
    }

    @AlwaysInline("A physical frame of recurseInlinedUnderTheJdk stands for several frames")
    private static int inlined6(int depth, IntSupplier walk) {
        return inlined7(depth, walk);
    }

    @AlwaysInline("A physical frame of recurseInlinedUnderTheJdk stands for several frames")
    private static int inlined7(int depth, IntSupplier walk) {
        return inlined8(depth, walk);
    }

    @AlwaysInline("A physical frame of recurseInlinedUnderTheJdk stands for several frames")
    private static int inlined8(int depth, IntSupplier walk) {
        return inlined9(depth, walk);
    }

    @AlwaysInline("A physical frame of recurseInlinedUnderTheJdk stands for several frames")
    private static int inlined9(int depth, IntSupplier walk) {
        return recurseInlinedUnderTheJdk(depth - 1, walk);
    }
}
