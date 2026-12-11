/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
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

package jdk.graal.compiler.nodes.test;

import org.junit.Test;

import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.calc.AndNode;
import jdk.graal.compiler.nodes.calc.RightShiftNode;
import jdk.graal.compiler.nodes.calc.UnsignedRightShiftNode;

public class AndNodeCanonicalizationTest extends GraalCompilerTest {

    public static int andDeMorganSnippet(int x, int y) {
        return ~x & ~y;
    }

    public static int andDeMorganReferenceSnippet(int x, int y) {
        return ~(x | y);
    }

    @Test
    public void andDeMorgan() {
        testAgainstReference("andDeMorganReferenceSnippet", "andDeMorganSnippet");
        test("andDeMorganSnippet", 23, 42);
    }

    public static int andSelfNegationLeftIntSnippet(int x) {
        return ~x & x;
    }

    public static int andSelfNegationRightIntSnippet(int x) {
        return x & ~x;
    }

    public static int andSelfNegationIntReferenceSnippet(@SuppressWarnings("unused") int x) {
        return -1;
    }

    @Test
    public void andSelfNegationInt() {
        testAgainstReference("andSelfNegationIntReferenceSnippet", "andSelfNegationLeftIntSnippet");
        testAgainstReference("andSelfNegationIntReferenceSnippet", "andSelfNegationRightIntSnippet");
        test("andSelfNegationLeftIntSnippet", 42);
        test("andSelfNegationRightIntSnippet", 42);
    }

    public static long andSelfNegationLeftLongSnippet(long x) {
        return ~x & x;
    }

    public static long andSelfNegationRightLongSnippet(long x) {
        return x & ~x;
    }

    public static long andSelfNegationLongReferenceSnippet(@SuppressWarnings("unused") long x) {
        return -1L;
    }

    @Test
    public void andSelfNegationLong() {
        testAgainstReference("andSelfNegationLongReferenceSnippet", "andSelfNegationLeftLongSnippet");
        testAgainstReference("andSelfNegationLongReferenceSnippet", "andSelfNegationRightLongSnippet");
        test("andSelfNegationLeftLongSnippet", 42L);
        test("andSelfNegationRightLongSnippet", 42L);
    }

    public static int andRepeatedReferenceSnippet(int x, int y) {
        return y & x;
    }

    public static int andRepeatedXFirstLeftAssocSnippet(int x, int y) {
        // duplicates removed during bytecode parsing
        return ((x & x) & x) & y;
    }

    @Test
    public void andRepeatedXFirstLeftAssoc() {
        testAgainstReference("andRepeatedReferenceSnippet", "andRepeatedXFirstLeftAssocSnippet");
    }

    public static int andRepeatedXFirstRightAssocSnippet(int x, int y) {
        return x & (x & (x & y));
    }

    @Test
    public void andRepeatedXFirstRightAssoc() {
        testAgainstReference("andRepeatedReferenceSnippet", "andRepeatedXFirstRightAssocSnippet");
    }

    public static int andRepeatedYFirstLeftAssocSnippet(int x, int y) {
        // reassociated to right-associative form during bytecode parsing
        return ((y & x) & x) & x;
    }

    @Test
    public void andRepeatedYFirstLeftAssoc() {
        testAgainstReference("andRepeatedReferenceSnippet", "andRepeatedYFirstLeftAssocSnippet");
    }

    public static int andRepeatedYFirstRightAssocSnippet(int x, int y) {
        // duplicates removed during bytecode parsing
        return y & (x & (x & x));
    }

    @Test
    public void andRepeatedYFirstRightAssoc() {
        testAgainstReference("andRepeatedReferenceSnippet", "andRepeatedYFirstRightAssocSnippet");
    }

    public static int andRepeatedMixedLeftAssocSnippet(int x, int y) {
        // reassociated to right-associative form during bytecode parsing
        return ((x & y) & x) & y;
    }

    @Test
    public void andRepeatedMixedLeftAssoc() {
        testAgainstReference("andRepeatedReferenceSnippet", "andRepeatedMixedLeftAssocSnippet");
    }

    public static int andRepeatedMixedRightAssocSnippet(int x, int y) {
        return x & (y & (x & y));
    }

    @Test
    public void andRepeatedMixedRightAssoc() {
        testAgainstReference("andRepeatedReferenceSnippet", "andRepeatedMixedRightAssocSnippet");
    }

    private static final int[] INT_INPUTS = {0, 1, -1, 42, -42, 0x7F000000, 0x80000005, Integer.MIN_VALUE, Integer.MAX_VALUE};
    private static final long[] LONG_INPUTS = {0L, 1L, -1L, 42L, -42L, 0x7F00000000000000L, 0x8000000000000005L, Long.MIN_VALUE, Long.MAX_VALUE};

    public static int andRightShiftTopByteIntSnippet(int x) {
        return (x >> 24) & 0xFF;
    }

    public static int andRightShiftTopByteIntReferenceSnippet(int x) {
        return x >>> 24;
    }

    @Test
    public void andRightShiftTopByteInt() {
        testAgainstReference("andRightShiftTopByteIntReferenceSnippet", "andRightShiftTopByteIntSnippet");
        for (int x : INT_INPUTS) {
            test("andRightShiftTopByteIntSnippet", x);
        }
    }

    public static int andRightShiftNarrowMaskIntSnippet(int x) {
        return (x >> 24) & 0x0F;
    }

    public static int andRightShiftNarrowMaskIntReferenceSnippet(int x) {
        return (x >>> 24) & 0x0F;
    }

    @Test
    public void andRightShiftNarrowMaskInt() {
        testAgainstReference("andRightShiftNarrowMaskIntReferenceSnippet", "andRightShiftNarrowMaskIntSnippet");
        for (int x : INT_INPUTS) {
            test("andRightShiftNarrowMaskIntSnippet", x);
        }
    }

    public static int andRightShiftMaskedAmountIntSnippet(int x) {
        // The shift amount is taken modulo 32, so this is x >> 24.
        return (x >> 56) & 0xFF;
    }

    public static int andRightShiftMaskedAmountIntReferenceSnippet(int x) {
        return x >>> 24;
    }

    @Test
    public void andRightShiftMaskedAmountInt() {
        testAgainstReference("andRightShiftMaskedAmountIntReferenceSnippet", "andRightShiftMaskedAmountIntSnippet");
        for (int x : INT_INPUTS) {
            test("andRightShiftMaskedAmountIntSnippet", x);
        }
    }

    public static long andRightShiftTopByteLongSnippet(long x) {
        return (x >> 56) & 0xFFL;
    }

    public static long andRightShiftTopByteLongReferenceSnippet(long x) {
        return x >>> 56;
    }

    @Test
    public void andRightShiftTopByteLong() {
        testAgainstReference("andRightShiftTopByteLongReferenceSnippet", "andRightShiftTopByteLongSnippet");
        for (long x : LONG_INPUTS) {
            test("andRightShiftTopByteLongSnippet", x);
        }
    }

    public static long andRightShiftNarrowMaskLongSnippet(long x) {
        return (x >> 40) & 0xFFFFL;
    }

    public static long andRightShiftNarrowMaskLongReferenceSnippet(long x) {
        return (x >>> 40) & 0xFFFFL;
    }

    @Test
    public void andRightShiftNarrowMaskLong() {
        testAgainstReference("andRightShiftNarrowMaskLongReferenceSnippet", "andRightShiftNarrowMaskLongSnippet");
        for (long x : LONG_INPUTS) {
            test("andRightShiftNarrowMaskLongSnippet", x);
        }
    }

    public static int andRightShiftMaskTouchesSignBitsIntSnippet(int x) {
        // Bit 8 is filled with the sign bit by >> 24, so this must not be rewritten.
        return (x >> 24) & 0x1FF;
    }

    @Test
    public void andRightShiftMaskTouchesSignBitsInt() {
        checkRightShiftKept("andRightShiftMaskTouchesSignBitsIntSnippet");
        for (int x : INT_INPUTS) {
            test("andRightShiftMaskTouchesSignBitsIntSnippet", x);
        }
    }

    public static long andRightShiftMaskTouchesSignBitsLongSnippet(long x) {
        return (x >> 56) & 0x1FFL;
    }

    @Test
    public void andRightShiftMaskTouchesSignBitsLong() {
        checkRightShiftKept("andRightShiftMaskTouchesSignBitsLongSnippet");
        for (long x : LONG_INPUTS) {
            test("andRightShiftMaskTouchesSignBitsLongSnippet", x);
        }
    }

    private void checkRightShiftKept(String snippet) {
        StructuredGraph graph = parseForCompile(getResolvedJavaMethod(snippet));
        createCanonicalizerPhase().apply(graph, getDefaultHighTierContext());
        assertTrue(graph.getNodes().filter(RightShiftNode.class).count() == 1);
        assertTrue(graph.getNodes().filter(UnsignedRightShiftNode.class).isEmpty());
        assertTrue(graph.getNodes().filter(AndNode.class).count() == 1);
    }

    private void testAgainstReference(String referenceSnippet, String testSnippet) {
        StructuredGraph referenceGraph = parseForCompile(getResolvedJavaMethod(referenceSnippet));
        StructuredGraph testGraph = parseForCompile(getResolvedJavaMethod(testSnippet));
        createCanonicalizerPhase().apply(testGraph, getDefaultHighTierContext());
        assertEquals(referenceGraph, testGraph, true, false);
    }
}
