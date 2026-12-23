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

import java.io.IOException;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.test.SubprocessTest;
import jdk.graal.compiler.loop.phases.InjectLoopCounterStampsPhase;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.loop.CountedLoopInfo;
import jdk.graal.compiler.nodes.loop.Loop;
import jdk.graal.compiler.nodes.loop.LoopsData;

/** Descending derived counters must not give their zero-crossing root an unsigned stamp. */
public class DownIVExitTest extends SubprocessTest {

    public static int zeroExtremumSnippet(int limit) {
        int j = 0;
        while (Integer.compareUnsigned(j - 1, limit) >= 0) {
            GraalDirectives.blackhole(j);
            j--;
        }
        return j;
    }

    public static long zeroExtremumLongSnippet(long limit) {
        long j = 0;
        while (Long.compareUnsigned(j - 1, limit) >= 0) {
            GraalDirectives.blackhole(j);
            j--;
        }
        return j;
    }

    @Test
    public void testZeroExtremumIncludesFinalUpdate() {
        checkZeroExtremumIncludesFinalUpdate("zeroExtremumSnippet", 32);
    }

    @Test
    public void testLongZeroExtremumIncludesFinalUpdate() {
        checkZeroExtremumIncludesFinalUpdate("zeroExtremumLongSnippet", 64);
    }

    private void checkZeroExtremumIncludesFinalUpdate(String snippet, int bits) {
        StructuredGraph graph = parseEager(snippet, StructuredGraph.AllowAssumptions.NO);
        createCanonicalizerPhase().apply(graph, getDefaultHighTierContext());
        // Keep the limit as a parameter so the comparison is not rewritten to equality.
        graph.getParameter(0).setStamp(IntegerStamp.create(bits, -1, -1));
        LoopsData loops = getDefaultHighTierContext().getLoopsDataProvider().getLoopsData(graph);
        Assert.assertEquals(1, loops.loops().size());
        Loop loop = loops.loops().get(0);
        Assert.assertTrue(loop.detectCounted());
        CountedLoopInfo counted = loop.counted();
        Assert.assertTrue(counted.isUnsignedCheck());
        Assert.assertFalse(counted.isInverted());
        Assert.assertTrue(counted.counterNeverOverflows());
        Assert.assertNotSame(counted.getLimitCheckedIV(), counted.getLimitCheckedIV().getRootIV());
        ValuePhiNode root = counted.getLimitCheckedIV().getRootIV().valueNode();
        Assert.assertEquals(-1L, counted.getLimitCheckedIV().getRootIV().constantStride());
        Assert.assertEquals(0L, counted.getLimitCheckedIV().getRootIV().constantInit());

        new InjectLoopCounterStampsPhase().apply(graph, getDefaultHighTierContext());
        Assert.assertTrue("root phi must survive stamp injection", root.isAlive());
        IntegerStamp stamp = (IntegerStamp) root.stamp(NodeView.DEFAULT);
        Assert.assertEquals(bits, stamp.getBits());
        Assert.assertEquals(-1L, stamp.lowerBound());
        Assert.assertEquals(0L, stamp.upperBound());
    }

    public static long snippet(int n, int d) {
        long s = 0;
        int cnt = 0;
        int[] a = new int[16];
        int x = 0;
        final int limit = n | 64;
        final int jLimit = -((n & 63) + 30);
        int j = 0;
        int i = d & 15;
        try {
            do {
                x = 16 - i;
                s += x;
                j--;
                if (j <= jLimit) {
                    s += i;
                    break;
                }
                if (++cnt >= ((d & 127) + 40)) {
                    GraalDirectives.blackhole(j);
                    GraalDirectives.blackhole(cnt);
                    GraalDirectives.blackhole(i);
                    break;
                }
                i += 3;
                s += i;
            } while (Integer.compareUnsigned(i, limit) < 0);
        } catch (RuntimeException e) {
            s = s * 7 + 3;
        }
        for (int v : a) {
            s = s * 31 + v;
        }
        return ((s * 31 + cnt) * 31 + x) * 31 + i + j;
    }

    private void checkProfiledSnippet() {
        // The subprocess excludes automatic compilation of snippet, including OSR. These calls
        // and the reference invocations in test therefore run in the interpreter.
        for (int r = 0; r < 1000; r++) {
            snippet(5, 1);
            snippet(Integer.MIN_VALUE, -3);
            snippet(-1, 70000);
        }
        test("snippet", 0, 0);
        test("snippet", 1, 1);
        test("snippet", 100, 3);
    }

    @Test
    public void testProfiledExitValue() throws IOException, InterruptedException {
        launchSubprocess(this::checkProfiledSnippet,
                        "-XX:CompileCommand=exclude," + DownIVExitTest.class.getName() + "::snippet");
    }
}
