/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
 * Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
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
package jdk.graal.compiler.core.test;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.nodes.FrameState;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.calc.AndNode;
import jdk.graal.compiler.nodes.calc.RightShiftNode;
import jdk.graal.compiler.nodes.calc.UnsignedRightShiftNode;

/**
 * Tests the canonicalization {@code (x >> c) & mask => (x >>> c) & mask} when the mask has no
 * bits in the top {@code c} bits.
 */
public class RightShiftAndMaskCanonicalizationTest extends GraalCompilerTest {

    private static final int[] INT_INPUTS = {0, 1, -1, 42, -42, 0x7F000000, 0x80000005, Integer.MIN_VALUE, Integer.MAX_VALUE};
    private static final long[] LONG_INPUTS = {0L, 1L, -1L, 42L, -42L, 0x7F00000000000000L, 0x8000000000000005L, Long.MIN_VALUE, Long.MAX_VALUE};

    public static int intTopByteSnippet(int x) {
        return (x >> 24) & 0xFF;
    }

    public static int intTopByteReference(int x) {
        return x >>> 24;
    }

    public static int intNarrowMaskSnippet(int x) {
        return (x >> 24) & 0x0F;
    }

    public static int intNarrowMaskReference(int x) {
        return (x >>> 24) & 0x0F;
    }

    public static int intMaskedShiftAmountSnippet(int x) {
        // The shift amount is taken modulo 32, so this is x >> 24.
        return (x >> 56) & 0xFF;
    }

    public static int intMaskedShiftAmountReference(int x) {
        return x >>> 24;
    }

    public static long longTopByteSnippet(long x) {
        return (x >> 56) & 0xFFL;
    }

    public static long longTopByteReference(long x) {
        return x >>> 56;
    }

    public static long longNarrowMaskSnippet(long x) {
        return (x >> 40) & 0xFFFFL;
    }

    public static long longNarrowMaskReference(long x) {
        return (x >>> 40) & 0xFFFFL;
    }

    public static int intMaskTouchesSignBitsSnippet(int x) {
        // Bit 8 is filled with the sign bit by >> 24, so this must not be rewritten.
        return (x >> 24) & 0x1FF;
    }

    public static long longMaskTouchesSignBitsSnippet(long x) {
        return (x >> 56) & 0x1FFL;
    }

    @Test
    public void testRewritten() {
        checkRewrite("intTopByteSnippet", "intTopByteReference");
        checkRewrite("intNarrowMaskSnippet", "intNarrowMaskReference");
        checkRewrite("intMaskedShiftAmountSnippet", "intMaskedShiftAmountReference");
        checkRewrite("longTopByteSnippet", "longTopByteReference");
        checkRewrite("longNarrowMaskSnippet", "longNarrowMaskReference");
    }

    @Test
    public void testNotRewritten() {
        checkNotRewritten("intMaskTouchesSignBitsSnippet");
        checkNotRewritten("longMaskTouchesSignBitsSnippet");
    }

    @Test
    public void testResults() {
        for (int x : INT_INPUTS) {
            test("intTopByteSnippet", x);
            test("intNarrowMaskSnippet", x);
            test("intMaskedShiftAmountSnippet", x);
            test("intMaskTouchesSignBitsSnippet", x);
        }
        for (long x : LONG_INPUTS) {
            test("longTopByteSnippet", x);
            test("longNarrowMaskSnippet", x);
            test("longMaskTouchesSignBitsSnippet", x);
        }
    }

    private void checkRewrite(String snippet, String reference) {
        StructuredGraph graph = getCanonicalizedGraph(snippet);
        Assert.assertEquals(snippet, 0, graph.getNodes().filter(RightShiftNode.class).count());
        Assert.assertEquals(snippet, 1, graph.getNodes().filter(UnsignedRightShiftNode.class).count());
        assertEquals(getCanonicalizedGraph(reference), graph);
    }

    private void checkNotRewritten(String snippet) {
        StructuredGraph graph = getCanonicalizedGraph(snippet);
        Assert.assertEquals(snippet, 1, graph.getNodes().filter(RightShiftNode.class).count());
        Assert.assertEquals(snippet, 0, graph.getNodes().filter(UnsignedRightShiftNode.class).count());
        Assert.assertEquals(snippet, 1, graph.getNodes().filter(AndNode.class).count());
    }

    private StructuredGraph getCanonicalizedGraph(String snippet) {
        StructuredGraph graph = parseEager(snippet, AllowAssumptions.YES);
        createCanonicalizerPhase().apply(graph, getProviders());
        for (FrameState state : graph.getNodes(FrameState.TYPE).snapshot()) {
            state.replaceAtUsages(null);
            state.safeDelete();
        }
        return graph;
    }
}
