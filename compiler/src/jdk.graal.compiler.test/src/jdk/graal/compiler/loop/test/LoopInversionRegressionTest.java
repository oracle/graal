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
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.loop.phases.LoopInversionPhase;
import jdk.graal.compiler.nodes.AbstractBeginNode;
import jdk.graal.compiler.nodes.AbstractEndNode;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.ReturnNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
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
}
