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

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Classes whose run-time class initializer spins for a while, for the tests of the stack sampler.
 * They are in the package that the test project initializes at run time: a class that is
 * initialized at image build time never runs its initializer in the image.
 */
public final class StackSamplerInitializers {
    /** How long a class initializer spins. */
    public static final long SPIN_NANOS = TimeUnit.MILLISECONDS.toNanos(600);

    /** Reads the number that a class initializer reports twice, before and after its spin; set by the test before it initializes the class. */
    public static volatile LongSupplier meter;

    private StackSamplerInitializers() {
    }

    /** Spins for {@link #SPIN_NANOS} in code that has safepoint checks. */
    public static long spin() {
        long end = System.nanoTime() + SPIN_NANOS;
        long sink = 0;
        while (System.nanoTime() < end) {
            sink++;
        }
        return sink;
    }

    /** The class initializer spins and records how much {@link #meter} gained meanwhile. */
    public static final class Metered {
        public static final long STARTED_AT = System.nanoTime();
        public static final long GAINED = measure();

        private static long measure() {
            long before = meter.getAsLong();
            spin();
            return meter.getAsLong() - before;
        }

        public static void touch() {
        }
    }

    /** Like {@link Metered}, for another test: a class is initialized once. */
    public static final class MeteredAgain {
        public static final long STARTED_AT = System.nanoTime();
        public static final long GAINED = measure();

        private static long measure() {
            long before = meter.getAsLong();
            spin();
            return meter.getAsLong() - before;
        }

        public static void touch() {
        }
    }
}
