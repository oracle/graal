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

import static jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration.BytecodeExceptionMode.CheckAll;

import java.util.ListIterator;
import java.util.Optional;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.loop.phases.LoopRangeCheckVersioningPhase;
import jdk.graal.compiler.nodes.GraphState;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.tiers.MidTierContext;
import jdk.graal.compiler.phases.tiers.Suites;
import jdk.graal.compiler.vector.phases.LoopVectorizationPhase;
import jdk.vm.ci.meta.SpeculationLog;

/**
 * Tests {@link LoopRangeCheckVersioningPhase} on code that cannot deoptimize and checks array
 * bounds with explicit exception branches, like code that Native Image compiles ahead of time.
 */
public class LoopRangeCheckVersioningTest extends GraalCompilerTest {

    private static final int[] LENGTHS = {0, 1, 2, 7, 16, 17, 33};
    private static final int[] STARTS = {-1, 0, 1, 5, 16, 33, Integer.MAX_VALUE - 1, Integer.MIN_VALUE};
    private static final int[] COUNTS = {-1, 0, 1, 2, 16, 17, 34, Integer.MAX_VALUE};

    /** The number of loops right after the phase, or -1 if it did not run. */
    private int loopsAfterVersioning = -1;

    /** The number of loops right before the phase. */
    private int loopsBeforeVersioning = -1;

    @Override
    protected SpeculationLog getSpeculationLog() {
        return null;
    }

    @Override
    protected GraphBuilderConfiguration editGraphBuilderConfiguration(GraphBuilderConfiguration conf) {
        return super.editGraphBuilderConfiguration(conf).withBytecodeExceptionMode(CheckAll);
    }

    @Override
    protected Suites createSuites(OptionValues opts) {
        Suites suites = super.createSuites(opts).copy();
        ListIterator<BasePhase<? super MidTierContext>> position = suites.getMidTier().findPhase(LoopRangeCheckVersioningPhase.class);
        if (position != null) {
            position.previous();
            position.add(new BasePhase<MidTierContext>() {
                @Override
                public Optional<NotApplicable> notApplicableTo(GraphState graphState) {
                    return ALWAYS_APPLICABLE;
                }

                @Override
                protected void run(StructuredGraph graph, MidTierContext context) {
                    loopsBeforeVersioning = graph.getNodes(LoopBeginNode.TYPE).count();
                }

                @Override
                public CharSequence getName() {
                    return "CountLoopsBeforeVersioning";
                }
            });
            position.next();
            position.add(new BasePhase<MidTierContext>() {
                @Override
                public Optional<NotApplicable> notApplicableTo(GraphState graphState) {
                    return ALWAYS_APPLICABLE;
                }

                @Override
                protected void run(StructuredGraph graph, MidTierContext context) {
                    loopsAfterVersioning = graph.getNodes(LoopBeginNode.TYPE).count();
                }

                @Override
                public CharSequence getName() {
                    return "CountLoopsAfterVersioning";
                }
            });
        }
        return suites;
    }

    private static int[] array(int length, int seed) {
        int[] array = new int[length];
        for (int i = 0; i < length; i++) {
            array[i] = (i + 1) * seed;
        }
        return array;
    }

    private static int hash(int[] array) {
        int hash = 0;
        for (int value : array) {
            hash = hash * 31 + value;
        }
        return hash;
    }

    /** The exception leaves the method: its branch ends in a control sink. */
    public static void orSnippet(int[] source, int sourceStart, int[] dest, int destStart, int count) {
        for (int i = 0; i < count; i++) {
            dest[destStart + i] = source[sourceStart + i] | dest[destStart + i];
        }
    }

    /** The exception is caught: its branch is a loop exit. The result shows the writes before it. */
    public static int orCaughtSnippet(int[] source, int sourceStart, int[] dest, int destStart, int count) {
        int result = 0;
        try {
            for (int i = 0; i < count; i++) {
                dest[destStart + i] = source[sourceStart + i] | dest[destStart + i];
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            result = 1;
        }
        return hash(dest) * 2 + result;
    }

    public static int downCaughtSnippet(int[] source, int[] dest, int from) {
        int result = 0;
        try {
            for (int i = from; i >= 0; i--) {
                dest[i] += source[i];
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            result = 1;
        }
        return hash(dest) * 2 + result;
    }

    public static int scaledCaughtSnippet(int[] source, int[] dest, int count, int offset) {
        int result = 0;
        try {
            for (int i = 0; i < count; i++) {
                dest[i] = source[2 * i + offset];
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            result = 1;
        }
        return hash(dest) * 2 + result;
    }

    public static int lengthLimitCaughtSnippet(int[] source, int[] dest) {
        int result = 0;
        try {
            for (int i = 0; i < dest.length; i++) {
                dest[i] = source[i] | dest[i];
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            result = 1;
        }
        return hash(dest) * 2 + result;
    }

    public static int sumSnippet(int[] source, int from, int to) {
        int sum = 0;
        for (int i = from; i < to; i++) {
            sum += source[i];
        }
        return sum;
    }

    public static class Holder {
        int[] words;

        Holder(int[] words) {
            this.words = words;
        }
    }

    /** The arrays are read from fields in the loop: their null checks are loop invariant. */
    public static void fieldsSnippet(Holder dest, Holder source, int count) {
        for (int i = 0; i < count; i++) {
            dest.words[i] |= source.words[i];
        }
    }

    public static int fieldsCaughtSnippet(Holder dest, Holder source, int count) {
        int result = 0;
        try {
            for (int i = 0; i < count; i++) {
                dest.words[i] |= source.words[i];
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            result = 1;
        } catch (NullPointerException e) {
            result = 2;
        }
        return (dest == null || dest.words == null ? 7 : hash(dest.words)) * 4 + result;
    }

    /** The destination is only accessed, and its checks only made, for some elements. */
    public static int conditionalCaughtSnippet(int[] source, int[] dest, int start, int count) {
        int result = 0;
        try {
            for (int i = 0; i < count; i++) {
                int word = source[start + i];
                if ((word & 4) != 0) {
                    dest[start + i] = word;
                }
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            result = 1;
        } catch (NullPointerException e) {
            result = 2;
        }
        return (dest == null ? 7 : hash(dest)) * 4 + result;
    }

    /**
     * The index has two offsets that cannot be folded into one and a scale. From
     * {@code Integer.MIN_VALUE} to {@code Integer.MAX_VALUE} the loop has a trip count of 2^32 - 1:
     * the index of the last iteration is only correct if the trip count is treated as unsigned.
     */
    public static int chainedOffsetsCaughtSnippet(int[] source, int[] dest, int from, int to, int offset1, int offset2) {
        int result = 0;
        try {
            for (int i = from; i < to; i++) {
                dest[((i + offset1) << 1) + offset2] += source[((i + offset1) << 1) + offset2 + 1];
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            result = 1;
        }
        return hash(dest) * 2 + result;
    }

    public static int stride3CaughtSnippet(int[] dest, int from, int to, int offset) {
        int result = 0;
        try {
            /* The limit is small enough for the counter not to overflow. */
            for (int i = from; i < (to >> 2); i += 3) {
                dest[i - offset] ^= i;
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            result = 1;
        }
        return hash(dest) * 2 + result;
    }

    public static void fewIterationsSnippet(int[] source, int[] dest, int count) {
        for (int i = 0; i < count; i++) {
            dest[i] |= source[i];
        }
    }

    public static void manyIterationsSnippet(int[] source, int[] dest, int count) {
        for (int i = 0; i < count; i++) {
            dest[i] |= source[i];
        }
    }

    @Test
    public void testChainedOffsets() {
        int min = Integer.MIN_VALUE;
        int max = Integer.MAX_VALUE;
        int[] bounds = {min, min + 3, -4, 0, 2, 16, max - 3, max};
        int[] offsets = {min + 1, -70000, -3, -1, 0, 1, 4, 6, 9, max - 2, max};
        loopsAfterVersioning = -1;
        for (int length : new int[]{0, 5, 33}) {
            for (int from : bounds) {
                for (int to : bounds) {
                    for (int offset1 : offsets) {
                        for (int offset2 : offsets) {
                            test("chainedOffsetsCaughtSnippet", array(length, 3), supply(() -> array(length, 5)), from, to, offset1, offset2);
                        }
                    }
                }
            }
        }
        Assert.assertEquals("one loop must be duplicated", loopsBeforeVersioning + 1, loopsAfterVersioning);
    }

    @Test
    public void testStride3() {
        loopsAfterVersioning = -1;
        for (int length : LENGTHS) {
            for (int from : STARTS) {
                for (int to : COUNTS) {
                    for (int offset : new int[]{Integer.MIN_VALUE, -2, 0, 1, 5, Integer.MAX_VALUE}) {
                        test("stride3CaughtSnippet", supply(() -> array(length, 5)), from, to, offset);
                    }
                }
            }
        }
        Assert.assertEquals("one loop must be duplicated", loopsBeforeVersioning + 1, loopsAfterVersioning);
    }

    /** Only an execution profile of the limit test keeps a loop from being duplicated. */
    @Test
    public void testProfiledIterations() {
        int[] source = array(64, 3);
        int[] dest = array(64, 5);
        for (int i = 0; i < 30_000; i++) {
            fewIterationsSnippet(source, dest, 1);
        }
        for (int i = 0; i < 2_000; i++) {
            manyIterationsSnippet(source, dest, 64);
        }
        loopsAfterVersioning = -1;
        test("manyIterationsSnippet", source, supply(() -> array(64, 5)), 64);
        Assert.assertEquals("one loop must be duplicated", loopsBeforeVersioning + 1, loopsAfterVersioning);
        loopsAfterVersioning = -1;
        test("fewIterationsSnippet", source, supply(() -> array(64, 5)), 1);
        Assume.assumeTrue("needs a mature profile of the snippet", getResolvedJavaMethod("fewIterationsSnippet").getProfilingInfo().isMature());
        Assert.assertEquals("a loop that runs one iteration must not be duplicated", loopsBeforeVersioning, loopsAfterVersioning);
    }

    @Test
    public void testVersionsCreated() {
        loopsAfterVersioning = -1;
        test("orSnippet", array(16, 3), 0, supply(() -> array(16, 5)), 0, 16);
        Assert.assertEquals("one loop without and one loop with bounds checks", 2, loopsAfterVersioning);
    }

    @Test
    public void testDisabled() {
        loopsAfterVersioning = -1;
        OptionValues options = new OptionValues(getInitialOptions(), LoopRangeCheckVersioningPhase.Options.LoopRangeCheckVersioning, false);
        test(options, "orSnippet", array(16, 3), 0, supply(() -> array(16, 5)), 0, 16);
        Assert.assertEquals("the phase must not run", -1, loopsAfterVersioning);
    }

    @Test
    public void testDisabledWithoutLoopVectorization() {
        loopsAfterVersioning = -1;
        OptionValues options = new OptionValues(getInitialOptions(), LoopVectorizationPhase.Options.VectorizeLoops, false);
        test(options, "orSnippet", array(16, 3), 0, supply(() -> array(16, 5)), 0, 16);
        Assert.assertEquals("the phase must not run", -1, loopsAfterVersioning);
    }

    @Test
    public void testTooLarge() {
        loopsAfterVersioning = -1;
        OptionValues options = new OptionValues(getInitialOptions(), LoopRangeCheckVersioningPhase.Options.LoopRangeCheckVersioningMaxNodes, 1);
        test(options, "orSnippet", array(16, 3), 0, supply(() -> array(16, 5)), 0, 16);
        Assert.assertEquals("the loop must not be duplicated", 1, loopsAfterVersioning);
    }

    @Test
    public void testStagedVersionsCreated() {
        loopsAfterVersioning = -1;
        test("fieldsSnippet", supply(() -> new Holder(array(16, 5))), new Holder(array(16, 3)), 16);
        Assert.assertEquals("one loop without and one loop with null and bounds checks", 2, loopsAfterVersioning);
    }

    @Test
    public void testFields() {
        for (int sourceLength : LENGTHS) {
            for (int destLength : LENGTHS) {
                for (int count : COUNTS) {
                    test("fieldsSnippet", supply(() -> new Holder(array(destLength, 5))), new Holder(array(sourceLength, 3)), count);
                    test("fieldsCaughtSnippet", supply(() -> new Holder(array(destLength, 5))), new Holder(array(sourceLength, 3)), count);
                }
            }
            for (int count : COUNTS) {
                test("fieldsCaughtSnippet", supply(() -> new Holder(array(sourceLength, 5))), new Holder(null), count);
                test("fieldsCaughtSnippet", new Holder(null), new Holder(array(sourceLength, 3)), count);
                test("fieldsCaughtSnippet", supply(() -> new Holder(array(sourceLength, 5))), null, count);
                test("fieldsCaughtSnippet", null, new Holder(array(sourceLength, 3)), count);
                test("fieldsSnippet", supply(() -> new Holder(array(sourceLength, 5))), new Holder(null), count);
                test("fieldsSnippet", null, new Holder(array(sourceLength, 3)), count);
                /* The same array as source and destination. */
                Holder both = new Holder(array(sourceLength, 5));
                test("fieldsCaughtSnippet", both, both, count);
            }
        }
    }

    @Test
    public void testConditional() {
        for (int sourceLength : LENGTHS) {
            for (int destLength : LENGTHS) {
                for (int start : STARTS) {
                    for (int count : COUNTS) {
                        test("conditionalCaughtSnippet", array(sourceLength, 3), supply(() -> array(destLength, 5)), start, count);
                    }
                }
            }
            test("conditionalCaughtSnippet", array(sourceLength, 3), null, 0, sourceLength);
            test("conditionalCaughtSnippet", null, supply(() -> array(sourceLength, 5)), 0, sourceLength);
        }
    }

    @Test
    public void testOr() {
        for (int sourceLength : LENGTHS) {
            for (int destLength : LENGTHS) {
                for (int start : STARTS) {
                    for (int count : COUNTS) {
                        test("orSnippet", array(sourceLength, 3), start, supply(() -> array(destLength, 5)), 1, count);
                        test("orCaughtSnippet", array(sourceLength, 3), start, supply(() -> array(destLength, 5)), 1, count);
                        test("orCaughtSnippet", array(sourceLength, 3), 1, supply(() -> array(destLength, 5)), start, count);
                    }
                }
            }
        }
    }

    @Test
    public void testDown() {
        for (int sourceLength : LENGTHS) {
            for (int destLength : LENGTHS) {
                for (int start : STARTS) {
                    test("downCaughtSnippet", array(sourceLength, 3), supply(() -> array(destLength, 5)), start);
                }
            }
        }
    }

    @Test
    public void testScaled() {
        for (int sourceLength : LENGTHS) {
            for (int destLength : LENGTHS) {
                for (int offset : STARTS) {
                    for (int count : COUNTS) {
                        test("scaledCaughtSnippet", array(sourceLength, 3), supply(() -> array(destLength, 5)), count, offset);
                    }
                }
            }
        }
    }

    @Test
    public void testLengthLimit() {
        for (int sourceLength : LENGTHS) {
            for (int destLength : LENGTHS) {
                test("lengthLimitCaughtSnippet", array(sourceLength, 3), supply(() -> array(destLength, 5)));
            }
        }
    }

    @Test
    public void testSum() {
        for (int sourceLength : LENGTHS) {
            for (int from : STARTS) {
                for (int to : COUNTS) {
                    test("sumSnippet", array(sourceLength, 3), from, to);
                }
            }
        }
    }
}
