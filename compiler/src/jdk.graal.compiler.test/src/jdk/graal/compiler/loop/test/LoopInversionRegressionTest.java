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

import java.util.ArrayDeque;
import java.util.LinkedHashSet;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.loop.phases.AggressivePartialUnrollPhase;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.loop.phases.InjectLoopCounterStampsPhase;
import jdk.graal.compiler.loop.phases.LoopInversionPhase;
import jdk.graal.compiler.nodes.AbstractBeginNode;
import jdk.graal.compiler.nodes.AbstractEndNode;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.PiNode;
import jdk.graal.compiler.nodes.ReturnNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.calc.IntegerBelowNode;
import jdk.graal.compiler.nodes.calc.IntegerLessThanNode;
import jdk.graal.compiler.nodes.loop.CountedLoopInfo;
import jdk.graal.compiler.nodes.loop.Loop;
import jdk.graal.compiler.nodes.loop.LoopsData;
import jdk.graal.compiler.options.OptionValues;
import org.junit.Assert;
import org.junit.Test;

public class LoopInversionRegressionTest extends GraalCompilerTest {

    public static void main() {
        try {
            TT g = new TT();
            g.a();
        } catch (Exception ex) {
        }
    }

    static class TT {
        void a() {
            int c = 1;
            for (; c < 7; c++) {
                D.e();
            }
        }

    }

    static class H {
        static long[] i;
    }

    static class D {
        static long j;

        static void e() {
            int k;
            for (k = -400; k < 3; ++k) {
                j /= H.i[k - 1] = (long) 22.628F;
            }
        }
    }

    @Test
    public void testFuzz() {
        test("main");
    }

    public static int tailCountedLoop(int limit) {
        int i = 0;
        do {
            i++;
        } while (i < limit);
        return i;
    }

    /**
     * Builds the inverted-loop shape used to test the first body update. For example:
     *
     * <pre>
     * int i = Integer.MAX_VALUE;
     * do {
     *     body(i);
     * } while (++i &lt; limit);
     * </pre>
     *
     * The body/root IV is {@code i}; the checked IV is its next value {@code i + 1}. The first increment
     * overflows to {@code Integer.MIN_VALUE} before the condition is tested. A proof about subsequent checked
     * increments must not imply that this first update was safe.
     *
     * <p>Prefer tail-counted detection by marking the parsed loop as compiler-inverted. These fixtures do not
     * build the entry protection of an actual inversion, so explicitly ignore that protection to isolate the
     * overflow proof. Assert distinct body and checked IVs and that the checked IV is safe. The callers check
     * the body IV separately: an entry comparison can make its first update safe, while the boundary-start
     * examples must fail that proof.
     */
    private Loop getInvertedCountedLoop(String snippet) {
        StructuredGraph graph = parseEager(snippet, AllowAssumptions.YES);
        LoopsData loopsData = getDefaultHighTierContext().getLoopsDataProvider().getLoopsData(graph);
        Assert.assertEquals(1, loopsData.loops().size());
        Loop loop = loopsData.loops().get(0);
        loop.loopBegin().setCompilerInverted();
        Assert.assertTrue(loop.detectCounted(true));
        Assert.assertTrue(loop.counted().isInverted());
        Assert.assertNotSame(loop.counted().getLimitCheckedIV(), loop.counted().getBodyIV());
        Assert.assertTrue(loop.counted().counterNeverOverflows());
        return loop;
    }

    public static int entryGuardedTailCountedUp(int start, int limit) {
        if (start >= limit) {
            return 0;
        }
        int i = start;
        do {
            i++;
        } while (i < limit);
        return i;
    }

    public static int entryGuardedTailCountedDown(int start, int limit) {
        if (start <= limit) {
            return 0;
        }
        int i = start;
        do {
            i--;
        } while (i > limit);
        return i;
    }

    @Test
    public void testTailCountedDetection() {
        Loop loop = getInvertedCountedLoop("tailCountedLoop");
        Assert.assertTrue(loop.counted().ivCanNeverOverflow(loop.counted().getBodyIV()));
        Loop up = getInvertedCountedLoop("entryGuardedTailCountedUp");
        Assert.assertTrue(up.counted().ivCanNeverOverflow(up.counted().getBodyIV()));
        Loop down = getInvertedCountedLoop("entryGuardedTailCountedDown");
        Assert.assertTrue(down.counted().ivCanNeverOverflow(down.counted().getBodyIV()));
    }

    public static int entryProtectedTailLoop(int start, int limit) {
        if (start >= limit) {
            return 0;
        }
        int i = start;
        do {
            // Keep a fixed body node before the tail test to prevent head-counted detection.
            GraalDirectives.sideEffect(i);
        } while (++i < limit);
        return i;
    }

    @Test
    public void testLoopCopyDoesNotInheritProtection() {
        StructuredGraph graph = parseEager("entryProtectedTailLoop", AllowAssumptions.YES);
        LoopsData data = getDefaultHighTierContext().getLoopsDataProvider().getLoopsData(graph);
        Assert.assertEquals("The protected fixture must contain one loop", 1, data.loops().size());
        Loop original = data.loops().get(0);
        original.loopBegin().setCompilerInverted();
        Assert.assertTrue("The original loop must have entry protection", original.detectCounted());
        Assert.assertTrue("The fixture must use its tail test", original.counted().isInverted());
        original.counted().getLimitTest().setInvertedLoop(original.loopBegin());

        StructuredGraph copy = graph.copy("copied loop without entry guard", null, graph.getDebug(), graph.getOptions());
        LoopBeginNode copiedHeader = copy.getNodes(LoopBeginNode.TYPE).first();
        AbstractBeginNode entry = AbstractBeginNode.prevBegin(copiedHeader.forwardEnd());
        Assert.assertTrue("Expected an entry guard before " + copiedHeader, entry.predecessor() instanceof IfNode);
        // Remove protection only from the copy; cloning must not turn it into a trusted proof.
        copy.removeSplitPropagate((IfNode) entry.predecessor(), entry);
        LoopsData copiedData = getDefaultHighTierContext().getLoopsDataProvider().getLoopsData(copy);
        Assert.assertEquals("The copy must still contain one loop", 1, copiedData.loops().size());
        original.resetCounted();
        Assert.assertTrue("Cloning must preserve protection of the original loop", original.detectCounted());
        Assert.assertFalse("The copied loop must reprove entry protection", copiedData.loops().get(0).detectCounted());

        test("entryProtectedTailLoop", 0, 0);
        test("entryProtectedTailLoop", 0, 4);
    }

    public static int initiallyWrappingUp(int limit) {
        int i = Integer.MAX_VALUE;
        int negativeIterations = 0;
        do {
            if (i < 0) {
                negativeIterations++;
            }
        } while (++i < limit);
        return negativeIterations;
    }

    @Test
    public void testInitiallyWrappingUp() {
        Loop loop = getInvertedCountedLoop("initiallyWrappingUp");
        Assert.assertFalse(loop.counted().ivCanNeverOverflow(loop.counted().getBodyIV()));
        test("initiallyWrappingUp", Integer.MIN_VALUE + 2);
    }

    public static int initiallyWrappingDown(int limit) {
        int i = Integer.MIN_VALUE;
        int positiveIterations = 0;
        do {
            if (i > 0) {
                positiveIterations++;
            }
        } while (--i > limit);
        return positiveIterations;
    }

    @Test
    public void testInitiallyWrappingDown() {
        Loop loop = getInvertedCountedLoop("initiallyWrappingDown");
        Assert.assertFalse(loop.counted().ivCanNeverOverflow(loop.counted().getBodyIV()));
        test("initiallyWrappingDown", Integer.MAX_VALUE - 2);
    }

    public static int lagDiffEarlyExit(int init, int limit, int p, int x) {
        int prev = p;
        int cur = p;
        int i = init;
        while (true) {
            int d = cur - prev;
            if (i >= limit) {
                return d;
            }
            if (i == x) {
                return -1;
            }
            prev = cur;
            cur = cur + 3;
            i++;
        }
    }

    @Test
    public void testLagDiffEarlyExit() {
        test("lagDiffEarlyExit", 0, 1, 5, 99);
        test("lagDiffEarlyExit", 0, 4, 5, 99);
        test("lagDiffEarlyExit", 0, 0, 5, 99);
        test("lagDiffEarlyExit", 0, 4, 5, 2);
        test("lagDiffEarlyExit", 0, 10, 5, 7);
    }

    /**
     * Inversion can fold the moved test of j and expose the unprotected tail test of i.
     */
    public static long secondCounterSnippet(long n, long d) {
        long s = 0;
        int cnt = 0;
        int[] a = new int[16];
        long i = -1;
        long j = Long.MIN_VALUE;
        do {
            s += (i & 0xFFFFFFFFL) * 3 + a[(int) (j & 15)];
            i += 1;
            if (j < n + d) {
                break;
            }
            j += -2;
            if (++cnt >= 150) {
                break;
            }
        } while (Long.compareUnsigned(i, -1) < 0);
        for (int v : a) {
            s = s * 31 + v;
        }
        return s * 31 + cnt + i - j;
    }

    OptionValues highTierInversionOptions() {
        return new OptionValues(getInitialOptions(), LoopInversionPhase.Options.HighTierInversion, true);
    }

    private StructuredGraph assertLoopsCanExit(String snippet, OptionValues options) {
        StructuredGraph graph = getFinalGraph(getResolvedJavaMethod(snippet), options);
        assertLoopsReachReturn(graph, snippet);
        return graph;
    }

    /**
     * Checks reachability before executing compiled code. A faulty loop can lack safepoints,
     * so a JUnit timeout alone cannot interrupt it.
     */
    static void assertLoopsReachReturn(StructuredGraph graph, String snippet) {
        for (LoopBeginNode loopBegin : graph.getNodes(LoopBeginNode.TYPE)) {
            boolean reachesReturn = false;
            LinkedHashSet<Node> visited = new LinkedHashSet<>();
            ArrayDeque<Node> worklist = new ArrayDeque<>();
            worklist.push(loopBegin);
            while (!worklist.isEmpty() && !reachesReturn) {
                Node cur = worklist.pop();
                if (!visited.add(cur)) {
                    continue;
                }
                if (cur instanceof ReturnNode) {
                    reachesReturn = true;
                } else if (cur instanceof AbstractEndNode end) {
                    worklist.push(end.merge());
                } else {
                    for (Node successor : cur.cfgSuccessors()) {
                        worklist.push(successor);
                    }
                }
            }
            Assert.assertTrue("loop " + loopBegin + " of " + snippet + " has no path to a return", reachesReturn);
        }
    }

    @Test
    public void testSecondCounterHighTierInversion() {
        assertLoopsCanExit("secondCounterSnippet", highTierInversionOptions());
        // n + d == Long.MIN_VALUE: exits by the test on cnt after 150 iterations
        test(highTierInversionOptions(), "secondCounterSnippet", Long.MAX_VALUE, 1L);
        // leaves by the test on j in the first iteration
        test(highTierInversionOptions(), "secondCounterSnippet", 0L, 1L);
        test(highTierInversionOptions(), "secondCounterSnippet", Long.MIN_VALUE, 3L);
    }

    @Test
    public void testSecondCounterDefault() {
        assertLoopsCanExit("secondCounterSnippet", getInitialOptions());
        test("secondCounterSnippet", Long.MAX_VALUE, 1L);
        test("secondCounterSnippet", 0L, 1L);
    }

    /**
     * A signed tail test can canonicalize to unsigned after the pre-loop, although the body IV
     * still starts below zero. Entry checks and trip counts must account for that first value.
     */
    public static long tailCountedSnippet(int n) {
        long s = 0;
        int cnt = 0;
        int[] a = new int[16];
        int i = -2;
        do {
            a[cnt & 15] += i;
            s += a[(cnt * 7) & 15];
            if (GraalDirectives.injectBranchProbability(0.01, ++cnt >= 200)) {
                break;
            }
            i++;
        } while (GraalDirectives.injectBranchProbability(0.99, i < (n & 255)));
        for (int v : a) {
            s = s * 31 + v;
        }
        return s * 31 + cnt ^ (i * 3);
    }

    public static long headCountedSnippet(int n) {
        long s = 0;
        int cnt = 0;
        int[] a = new int[16];
        int i = -2;
        for (; GraalDirectives.injectBranchProbability(0.99, i < (n & 255)); i++) {
            a[cnt & 15] += i;
            s += a[(cnt * 7) & 15];
            if (GraalDirectives.injectBranchProbability(0.01, ++cnt >= 200)) {
                break;
            }
        }
        for (int v : a) {
            s = s * 31 + v;
        }
        return s * 31 + cnt ^ (i * 3);
    }

    private void testValues(OptionValues options, String snippet) {
        assertLoopsCanExit(snippet, options);
        // (n & 255) == 0: leaves by the test on i after two iterations
        test(options, snippet, 0);
        // leaves by the test on i after 3, 7, 58 and 102 iterations
        test(options, snippet, 1);
        test(options, snippet, 5);
        test(options, snippet, -200);
        test(options, snippet, 100);
        // leaves by the test on cnt after 200 iterations
        test(options, snippet, 200);
        test(options, snippet, 255);
    }

    @Test
    public void testTailCountedDefault() {
        testValues(getInitialOptions(), "tailCountedSnippet");
    }

    @Test
    public void testTailCountedHighTierInversion() {
        testValues(highTierInversionOptions(), "tailCountedSnippet");
    }

    @Test
    public void testHeadCountedHighTierInversion() {
        testValues(highTierInversionOptions(), "headCountedSnippet");
    }

    @Test
    public void testHeadCountedDefault() {
        testValues(getInitialOptions(), "headCountedSnippet");
    }

    // Cover both directions, body/test offsets, array/field effects, and split-only control.
    static long field;

    /* Counts down from 1, the cap exit follows the decrement. */
    public static long countDownArraySnippet(int n) {
        long s = 0;
        int cnt = 0;
        int[] a = new int[16];
        final int limit = -(n & 255) - 3;
        int i = 1;
        do {
            a[i & 15] ^= cnt;
            s = s * 3 + i;
            i -= 1;
            if (GraalDirectives.injectBranchProbability(0.01, ++cnt >= 200)) {
                break;
            }
        } while (GraalDirectives.injectBranchProbability(0.99, i > limit));
        for (int v : a) {
            s = s * 31 + v;
        }
        return s * 31 + cnt;
    }

    /* Counts down from 1, the cap exit precedes the decrement. */
    public static long countDownMidExitSnippet(int n) {
        long s = 0;
        int cnt = 0;
        int[] a = new int[16];
        final int limit = -((n & 255) + 1);
        int i = 1;
        do {
            a[i & 15] ^= cnt;
            s = s * 3 + i;
            cnt++;
            if (GraalDirectives.injectBranchProbability(0.01, cnt > 400)) {
                break;
            }
            i -= 1;
        } while (GraalDirectives.injectBranchProbability(0.99, i > limit));
        for (int v : a) {
            s = s * 31 + v;
        }
        return s * 31 + cnt;
    }

    /* Counts down from 1 with a field store instead of an array store. */
    public static long countDownFieldSnippet(int n) {
        long s = 0;
        int cnt = 0;
        final int limit = -(n & 255) - 3;
        int i = 1;
        field = 0;
        do {
            field += i;
            s += field;
            i -= 1;
            cnt++;
            if (GraalDirectives.injectBranchProbability(0.01, cnt > 400)) {
                break;
            }
        } while (GraalDirectives.injectBranchProbability(0.99, i > limit));
        return s * 31 + cnt + i;
    }

    /* Counts up from -4 in a for loop with an inclusive test. */
    public static long countUpForSnippet(long n) {
        long s = 0;
        int cnt = 0;
        int[] a = new int[16];
        final long limit = n & 15;
        long i = -4;
        for (; GraalDirectives.injectBranchProbability(0.99, i <= limit); i += 1) {
            a[cnt & 15] += (int) i;
            s += a[(cnt * 7) & 15];
            if (GraalDirectives.injectBranchProbability(0.01, ++cnt >= 200)) {
                break;
            }
        }
        for (int v : a) {
            s = s * 31 + v;
        }
        return s * 31 + cnt ^ (i * 3);
    }

    /* Counts up from -3 in a do-while loop with an inclusive test. */
    public static long countUpDoWhileSnippet(long n) {
        long s = 0;
        int cnt = 0;
        int[] a = new int[16];
        final long limit = n >>> 56;
        long i = -3;
        do {
            s += a[cnt & 15];
            a[(cnt + 1) & 15] = (int) (i * 3);
            i += 1;
            if (GraalDirectives.injectBranchProbability(0.01, ++cnt >= 200)) {
                break;
            }
        } while (GraalDirectives.injectBranchProbability(0.99, i <= limit));
        for (int v : a) {
            s = s * 31 + v;
        }
        return s * 31 + cnt ^ (i * 3);
    }

    static final long[] VALUES = {0, 1, 2, 5, 15, 56, 100, 200, 255, 256, -1, -200, Integer.MAX_VALUE, Integer.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE + 9, 0x7F000000};

    OptionValues preMainPostOnlyOptions() {
        return new OptionValues(getInitialOptions(), AggressivePartialUnrollPhase.Options.InsertPreMainPostOnly, true);
    }

    private void testIntValues(OptionValues options, String snippet) {
        assertLoopsCanExit(snippet, options);
        for (long value : VALUES) {
            test(options, snippet, (int) value);
        }
    }

    private void testLongValues(OptionValues options, String snippet) {
        assertLoopsCanExit(snippet, options);
        for (long value : VALUES) {
            test(options, snippet, value);
        }
    }

    @Test
    public void testCountDownArray() {
        testIntValues(getInitialOptions(), "countDownArraySnippet");
    }

    @Test
    public void testCountDownMidExit() {
        testIntValues(getInitialOptions(), "countDownMidExitSnippet");
    }

    @Test
    public void testCountDownField() {
        testIntValues(getInitialOptions(), "countDownFieldSnippet");
    }

    @Test
    public void testCountUpFor() {
        testLongValues(getInitialOptions(), "countUpForSnippet");
    }

    @Test
    public void testCountUpDoWhile() {
        testLongValues(getInitialOptions(), "countUpDoWhileSnippet");
    }

    @Test
    public void testCountDownArrayPreMainPostOnly() {
        testIntValues(preMainPostOnlyOptions(), "countDownArraySnippet");
    }

    @Test
    public void testCountDownMidExitPreMainPostOnly() {
        testIntValues(preMainPostOnlyOptions(), "countDownMidExitSnippet");
    }

    @Test
    public void testCountDownFieldPreMainPostOnly() {
        testIntValues(preMainPostOnlyOptions(), "countDownFieldSnippet");
    }

    @Test
    public void testCountUpForPreMainPostOnly() {
        testLongValues(preMainPostOnlyOptions(), "countUpForSnippet");
    }

    @Test
    public void testCountUpDoWhilePreMainPostOnly() {
        testLongValues(preMainPostOnlyOptions(), "countUpDoWhileSnippet");
    }

    public static long unsignedTailWithBoundedLimit(long n) {
        int limit = (int) n & 0xffff;
        int i = 0;
        long sum = 0;
        if (i < limit) {
            do {
                sum = sum * 3 + i;
                GraalDirectives.sideEffect(i);
            } while (GraalDirectives.injectBranchProbability(0.99, Integer.compareUnsigned(++i, limit) < 0));
        }
        return sum;
    }

    @Test
    public void testUnsignedTailWithBoundedLimit() {
        OptionValues options = new OptionValues(unsignedBoundaryOptions(), InjectLoopCounterStampsPhase.Options.OptLoopPhiStamps, false);
        testUnsignedMainLoop(options, "unsignedTailWithBoundedLimit");
    }

    public static long unsignedUpSignedBoundarySnippet(long n) {
        long i = Long.MAX_VALUE - 1;
        long limit = Long.MIN_VALUE | (n & 65535);
        long sum = 0;
        int count = 0;
        do {
            sum = sum * 3 + i;
            i++;
            // Keep the cap behind a fixed body node so it is not the head-counted test.
            GraalDirectives.sideEffect();
            if (GraalDirectives.injectBranchProbability(0.01, ++count >= 200)) {
                break;
            }
        } while (GraalDirectives.injectBranchProbability(0.99, Long.compareUnsigned(i, limit) < 0));
        return sum * 31 + count + i;
    }

    public static long unsignedDownSignedBoundarySnippet(long n) {
        long i = Long.MIN_VALUE + 1;
        long limit = Long.MAX_VALUE - (n & 65535);
        long sum = 0;
        int count = 0;
        do {
            sum = sum * 3 + i;
            i--;
            GraalDirectives.sideEffect();
            if (GraalDirectives.injectBranchProbability(0.01, ++count >= 200)) {
                break;
            }
        } while (GraalDirectives.injectBranchProbability(0.99, Long.compareUnsigned(i, limit) > 0));
        return sum * 31 + count + i;
    }

    /** Retains a main loop while testing counters that cross the signed boundary. */
    private OptionValues unsignedBoundaryOptions() {
        return new OptionValues(getInitialOptions(), GraalOptions.FullUnroll, false, GraalOptions.LoopPeeling, false,
                        AggressivePartialUnrollPhase.Options.AggressivePartialUnroll, true, AggressivePartialUnrollPhase.Options.ForceUnroll, true);
    }

    private void testUnsignedMainLoop(OptionValues options, String snippet) {
        StructuredGraph graph = assertLoopsCanExit(snippet, options);
        boolean hasMainLoop = false;
        for (LoopBeginNode loopBegin : graph.getNodes(LoopBeginNode.TYPE)) {
            hasMainLoop |= loopBegin.isMainLoop();
        }
        Assert.assertTrue("Expected a main loop for " + snippet, hasMainLoop);
        test(options, snippet, 0L);
        test(options, snippet, 5L);
        test(options, snippet, 65535L);
    }

    @Test
    public void testUnsignedUpSignedBoundary() {
        OptionValues options = unsignedBoundaryOptions();
        testUnsignedMainLoop(options, "unsignedUpSignedBoundarySnippet");
        testUnsignedMainLoop(new OptionValues(options, AggressivePartialUnrollPhase.Options.InsertPreMainPostOnly, true), "unsignedUpSignedBoundarySnippet");
    }

    public static long unsignedUpTailWithNegativeLimit(long n) {
        long i = n & ~1L;
        long limit = Long.MIN_VALUE | (n & 65535);
        do {
            GraalDirectives.sideEffect(i);
            i++;
        } while (i < limit);
        return i;
    }

    @Test
    public void testUnsignedUpTailWithNegativeLimit() {
        assertUnsignedUpTailRange("unsignedUpTailWithNegativeLimit", false);
    }

    public static int unsignedUpTailFirstUpdateWraps(int n) {
        int i = -4 - (n & 4);
        do {
            GraalDirectives.sideEffect(i);
            i += 0x55555556;
        } while (i < -2);
        return i;
    }

    @Test
    public void testUnsignedUpTailFirstUpdateWraps() {
        assertUnsignedUpTailRange("unsignedUpTailFirstUpdateWraps", true);
    }

    private void assertUnsignedUpTailRange(String snippet, boolean complexSignednessRange) {
        StructuredGraph graph = parseEager(snippet, AllowAssumptions.YES);
        Assert.assertEquals("Expected a single tail test", 1, graph.getNodes(IfNode.TYPE).count());
        IfNode tail = graph.getNodes(IfNode.TYPE).first();
        Assert.assertTrue("Expected a comparison on the checked counter: " + tail.condition(), tail.condition() instanceof IntegerLessThanNode);
        IntegerLessThanNode comparison = (IntegerLessThanNode) tail.condition();
        // Model the unsigned comparison directly so canonicalization cannot fold it first.
        tail.setCondition(graph.addWithoutUnique(new IntegerBelowNode(comparison.getX(), comparison.getY())));
        LoopsData loops = getDefaultHighTierContext().getLoopsDataProvider().getLoopsData(graph);
        Assert.assertEquals("Expected one loop", 1, loops.loops().size());
        Loop loop = loops.loops().get(0);
        CountedLoopInfo counted = loop.detectCountedLoopIf(tail, Loop.IfPosition.LoopEnd, false);
        Assert.assertNotNull("Expected a tail-counted loop", counted);
        Assert.assertTrue("The tail comparison must be unsigned", counted.isUnsignedCheck());
        Assert.assertNotSame("The body must use the previous counter value", counted.getBodyIV(), counted.getLimitCheckedIV());
        Assert.assertEquals("Unsigned wraparound in the first update must prevent counted loop detection", complexSignednessRange, counted.isInvertedLoopComplexSignednessRange());
    }

    @Test
    public void testUnsignedDownSignedBoundary() {
        OptionValues options = unsignedBoundaryOptions();
        testUnsignedMainLoop(options, "unsignedDownSignedBoundarySnippet");
        testUnsignedMainLoop(new OptionValues(options, AggressivePartialUnrollPhase.Options.InsertPreMainPostOnly, true), "unsignedDownSignedBoundarySnippet");
    }

    /** The positive Pi is valid for every tested value, including the first wrapped update. */
    public static long unsignedDownPositivePiSnippet() {
        long i = Long.MIN_VALUE;
        long sum = 0;
        int count = 0;
        do {
            GraalDirectives.sideEffect(i);
            sum += i;
            count++;
            i--;
        } while (Long.compareUnsigned(GraalDirectives.positivePi(i), Long.MAX_VALUE - 5) > 0);
        return sum * 31 + count;
    }

    @Test
    public void testUnsignedDownPositivePi() {
        StructuredGraph graph = parseEager("unsignedDownPositivePiSnippet", AllowAssumptions.YES);
        createCanonicalizerPhase().apply(graph, getDefaultHighTierContext());
        Assert.assertTrue("The checked value must carry a real Pi refinement", graph.getNodes().filter(PiNode.class).isNotEmpty());
        LoopsData loopsData = getDefaultHighTierContext().getLoopsDataProvider().getLoopsData(graph);
        Assert.assertEquals(1, loopsData.loops().size());
        Loop loop = loopsData.loops().get(0);
        Assert.assertEquals(1, graph.getNodes(IfNode.TYPE).count());
        // Check the tail-count calculation directly: unsigned MIN_VALUE is above MAX_VALUE - 5,
        // so the first body iteration is protected. Full loop detection has additional restrictions.
        CountedLoopInfo counted = loop.detectCountedLoopIf(graph.getNodes(IfNode.TYPE).first(), Loop.IfPosition.LoopEnd, false);
        Assert.assertNotNull(counted);
        Assert.assertTrue("A MIN_VALUE to MAX_VALUE update must retain unsigned counting", counted.isUnsignedCheck());
        Assert.assertEquals(-459L, unsignedDownPositivePiSnippet());
        assertLoopsCanExit("unsignedDownPositivePiSnippet", getInitialOptions());
        test("unsignedDownPositivePiSnippet");
    }

    public static int unsignedDownFirstBodySnippet() {
        int i = 12;
        int count = 0;
        do {
            GraalDirectives.sideEffect(i);
            count++;
            i -= 14;
        } while (Integer.compareUnsigned(i, -111) >= 0);
        return count;
    }

    public static int unsignedDownFirstBodyAtZeroSnippet() {
        int i = 0;
        int count = 0;
        do {
            GraalDirectives.sideEffect(i);
            count++;
            i -= 14;
        } while (Integer.compareUnsigned(i, -111) >= 0);
        return count;
    }

    private void assertUnsignedDownFirstBody(String snippet, long expected) {
        StructuredGraph graph = parseEager(snippet, AllowAssumptions.YES);
        createCanonicalizerPhase().apply(graph, getDefaultHighTierContext());
        LoopsData loopsData = getDefaultHighTierContext().getLoopsDataProvider().getLoopsData(graph);
        Assert.assertEquals(1, loopsData.loops().size());
        Loop loop = loopsData.loops().get(0);
        // A nonnegative body start can become negative before the first tail test.
        // Its original signed entry protection does not justify unsigned trip-count arithmetic.
        loop.loopBegin().setMainLoop();
        Assert.assertFalse(loop.loopBegin().isProtectedNonOverflowingUnsigned());
        if (loop.detectCounted()) {
            Assert.assertEquals("An entered downward main loop cannot have zero trips", expected, loop.counted().constantMaxTripCount().asLong());
        }
        test(snippet);
    }

    @Test
    public void testUnsignedDownFirstBody() {
        Assert.assertEquals(9, unsignedDownFirstBodySnippet());
        assertUnsignedDownFirstBody("unsignedDownFirstBodySnippet", 9);
    }

    @Test
    public void testUnsignedDownFirstBodyAtZero() {
        Assert.assertEquals(8, unsignedDownFirstBodyAtZeroSnippet());
        assertUnsignedDownFirstBody("unsignedDownFirstBodyAtZeroSnippet", 8);
    }

    public static int unsignedDownNegativeRegionSnippet() {
        int i = -2;
        int count = 0;
        do {
            GraalDirectives.sideEffect(i);
            count++;
            i -= 14;
        } while (Integer.compareUnsigned(i, -111) >= 0);
        return count;
    }

    @Test
    public void testUnsignedDownNegativeRegion() {
        StructuredGraph graph = parseEager("unsignedDownNegativeRegionSnippet", AllowAssumptions.YES);
        createCanonicalizerPhase().apply(graph, getDefaultHighTierContext());
        LoopsData data = getDefaultHighTierContext().getLoopsDataProvider().getLoopsData(graph);
        Assert.assertEquals(1, data.loops().size());
        Loop loop = data.loops().get(0);
        Assert.assertTrue(loop.loopBegin().isSimpleLoop());
        Assert.assertFalse(loop.loopBegin().isProtectedNonOverflowingUnsigned());
        Assert.assertTrue("A wholly negative unsigned range remains countable", loop.detectCounted());
        Assert.assertEquals(8L, loop.counted().constantMaxTripCount().asLong());
        Assert.assertEquals(8, unsignedDownNegativeRegionSnippet());
        test("unsignedDownNegativeRegionSnippet");
    }
}
