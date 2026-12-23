/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.loop.test;

import org.junit.Test;

import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.loop.phases.InjectLoopCounterStampsPhase;
import jdk.graal.compiler.loop.phases.LoopInversionPhase;
import jdk.graal.compiler.options.OptionValues;

/**
 * Tests the inversion of loops whose proxied values contain a floating division by the counter
 * that only the stamp of the counter keeps free of traps.
 *
 * <pre>
 * int i = 5;
 * do {
 *     s += 37L * (i / i);
 *     cnt++;
 *     i--;
 * } while (i &gt; 0 &amp;&amp; cnt &lt; 100);
 * </pre>
 *
 * The counter stamp {@code [1, 5]} lets the division float without a guard. With the body floating,
 * the test {@code i - 1 > 0} is the first node of the loop, the loop is head counted and it is
 * inverted. Inversion duplicates the division for the proxies of the counted exit with the counter
 * of the next iteration, {@code i - 1}, whose stamp {@code [0, 4]} contains 0 although the value
 * never is 0. The duplicate has to keep the stamp of the original divisor. Otherwise it fails the
 * verification of floating divisions, and the canonicalization of the unreachable rest of the loop
 * during full unrolling divides the constant 0 by the constant 0.
 */
public class LoopInversionFloatingDivTest extends GraalCompilerTest {

    public static long divCounterByCounterSnippet(int n) {
        long s = n;
        int cnt = 0;
        int i = 5;
        do {
            s += 37L * (i / i);
            cnt++;
            i--;
        } while (i > 0 && cnt < 100);
        return s * 31 + cnt;
    }

    /** The shape of the fuzzer finding: an unsigned test and a handler for the division. */
    public static long unsignedTestSnippet(int n) {
        long s = n;
        int cnt = 0;
        int i = 5;
        do {
            try {
                s += 37L * (i / (i - 0));
            } catch (ArithmeticException e) {
                s = s * 31 + 43;
            }
            cnt++;
            i--;
        } while (i + Integer.MIN_VALUE > Integer.MIN_VALUE && cnt < 100);
        s += (i == 0) ? 17 : 127;
        return s * 31 + cnt;
    }

    public static long upCountedSnippet(int n) {
        long s = n;
        int cnt = 0;
        int i = 1;
        do {
            s += 37L * (1000 / i) + 1000 % i;
            cnt++;
            i++;
        } while (i < 6 && cnt < 100);
        return s * 31 + cnt;
    }

    public static long longCounterSnippet(long n) {
        long s = n;
        int cnt = 0;
        long i = 5;
        do {
            s += 37L * (1000L / i) + n % i;
            cnt++;
            i--;
        } while (i > 0 && cnt < 100);
        return s * 31 + cnt;
    }

    public static long negativeCounterSnippet(int n) {
        long sum = 0;
        int i = -1;
        int count = 0;
        do {
            sum += n / i;
            count++;
            i--;
        } while (i > -6 && count < 100);
        return sum * 31 + count;
    }

    public static long negativeLongCounterSnippet(long n) {
        long sum = 0;
        long i = -1;
        int count = 0;
        do {
            sum += n / i;
            count++;
            i--;
        } while (i > -6 && count < 100);
        return sum * 31 + count;
    }

    /** The second exit is taken first. */
    public static long secondExitSnippet(int n) {
        long s = 0;
        int cnt = 0;
        int i = 5;
        do {
            s += 37L * (1000 / i);
            cnt++;
            i--;
        } while (i > 0 && cnt < n);
        return s * 31 + cnt * 7 + i;
    }

    /**
     * One exit only, with an unsigned test: the loop reaches the mid tier inversion when it is not
     * fully unrolled before.
     */
    public static long singleExitSnippet(int n) {
        long s = n;
        int i = 5;
        do {
            s += 37L * (i / i);
            i--;
        } while (i + Integer.MIN_VALUE > Integer.MIN_VALUE);
        return s * 31 + i;
    }

    /** The division by zero is reached: the division must not float without a guard. */
    public static long reachesZeroSnippet(int n) {
        long s = n;
        int cnt = 0;
        int i = 5;
        do {
            try {
                s += 37L * (1000 / i);
            } catch (ArithmeticException e) {
                s = s * 31 + 43;
            }
            cnt++;
            i--;
        } while (i >= 0 && cnt < 100);
        return s * 31 + cnt;
    }

    /**
     * The options the snippets rely on, all at their default values: the counter stamp lets the
     * division float, mid tier inversion duplicates it and full unrolling folds the loop.
     */
    private OptionValues options() {
        return new OptionValues(getInitialOptions(),
                        GraalOptions.FloatingDivNodes, true,
                        GraalOptions.FullUnroll, true,
                        InjectLoopCounterStampsPhase.Options.OptLoopPhiStamps, true,
                        LoopInversionPhase.Options.LoopInversion, true,
                        LoopInversionPhase.Options.MidTierInversion, true);
    }

    private void testInts(String snippet) {
        testInts(options(), snippet);
    }

    private void testInts(OptionValues options, String snippet) {
        for (int n : new int[]{0, 1, 2, 3, 5, 7, 100, 1000, -1, -7, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            test(options, snippet, n);
        }
    }

    @Test
    public void testDivCounterByCounter() {
        testInts("divCounterByCounterSnippet");
    }

    @Test
    public void testUnsignedTest() {
        testInts("unsignedTestSnippet");
    }

    @Test
    public void testUpCounted() {
        testInts("upCountedSnippet");
    }

    @Test
    public void testLongCounter() {
        OptionValues options = options();
        for (long n : new long[]{0, 1, 5, 1000, -1, -7, Long.MAX_VALUE, Long.MIN_VALUE}) {
            test(options, "longCounterSnippet", n);
        }
    }

    @Test
    public void testNegativeCounterOverflow() {
        testInts("negativeCounterSnippet");
    }

    @Test
    public void testNegativeLongCounterOverflow() {
        for (long n : new long[]{0, 1, -1, Long.MIN_VALUE, Long.MAX_VALUE}) {
            test(options(), "negativeLongCounterSnippet", n);
        }
    }

    @Test
    public void testSecondExit() {
        testInts("secondExitSnippet");
    }

    @Test
    public void testSingleExitWithoutFullUnroll() {
        testInts(new OptionValues(options(), GraalOptions.FullUnroll, false), "singleExitSnippet");
    }

    @Test
    public void testReachesZero() {
        testInts("reachesZeroSnippet");
    }
}
