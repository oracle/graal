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
package com.oracle.svm.hosted.pgo;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.pgo.phases.PGOApplyProfilesPhase;

/**
 * Exercises the public branch and switch probability math on {@link PGOApplyProfilesPhase} that
 * {@code --pgo} relies on. These are pure functions over the {@code long[]} record arrays produced
 * by {@link IprofParser}, so no image build is required.
 */
public class ConditionalProbabilityMathTest {

    /** Tolerance for probabilities that must match exactly up to rounding. */
    private static final double EPS = 1e-9;
    /** Tolerance for a ratio of probabilities, and for probabilities computed in two ways. */
    private static final double RATIO_EPS = 1e-6;
    /** Tolerance for switch probabilities, which are sums of products of exact inputs. */
    private static final double SWITCH_EPS = 1e-12;

    /** The bcis of the two successors of the branch of most records, and their keys. */
    private static final int FIRST_BCI = 20;
    private static final int SECOND_BCI = 53;
    private static final int FIRST_KEY = 0;
    private static final int SECOND_KEY = 1;
    /** The count of the hot successor and of the cold one. */
    private static final int HOT_COUNT = 10;
    private static final int COLD_COUNT = 1;
    /** Records of a branch whose first successor runs {@link #HOT_COUNT} times and its second {@link #COLD_COUNT} times. */
    private static final long[] FIRST_HOT = {FIRST_BCI, FIRST_KEY, HOT_COUNT, SECOND_BCI, SECOND_KEY, COLD_COUNT};
    /** {@link #FIRST_HOT} with the counts swapped. */
    private static final long[] SECOND_HOT = {FIRST_BCI, FIRST_KEY, COLD_COUNT, SECOND_BCI, SECOND_KEY, HOT_COUNT};
    /** Records of a branch that never ran. */
    private static final long[] NOT_RUN = {FIRST_BCI, FIRST_KEY, 0, SECOND_BCI, SECOND_KEY, 0};
    /**
     * Bcis of successors that have no bytecode position: an inlined intrinsic's branch (-1), an
     * exception edge (-4) and a second branch to a shared switch target (-5).
     */
    private static final int NO_BCI = -1;
    private static final int EXCEPTION_EDGE_BCI = -4;
    private static final int ALIAS_BCI = -5;

    /**
     * Records {20, 0, 10, 53, 1, 1}: the successor at BCI 20 taken 10 times, the one at BCI 53
     * once.
     */
    @Test
    public void distributesDocumentedVectorTenToOne() {
        Optional<double[]> probabilities = PGOApplyProfilesPhase.distributeConditionalProbabilities(FIRST_HOT);
        Assert.assertTrue(probabilities.isPresent());
        double[] p = probabilities.get();
        Assert.assertEquals(2, p.length);
        Assert.assertEquals(1.0, p[0] + p[1], EPS);
        Assert.assertEquals((double) HOT_COUNT / COLD_COUNT, p[0] / p[1], RATIO_EPS);
    }

    @Test
    public void aggregatesByValidBci() {
        Optional<Map<Integer, Double>> aggregated = PGOApplyProfilesPhase.aggregatedProbabilities(FIRST_HOT);
        Assert.assertTrue(aggregated.isPresent());
        Map<Integer, Double> byBci = aggregated.get();
        Assert.assertEquals(2, byBci.size());
        Assert.assertTrue(byBci.containsKey(FIRST_BCI));
        Assert.assertTrue(byBci.containsKey(SECOND_BCI));
        Assert.assertEquals(1.0, byBci.get(FIRST_BCI) + byBci.get(SECOND_BCI), EPS);
        Assert.assertTrue("hot branch (first bci) must dominate", byBci.get(FIRST_BCI) > byBci.get(SECOND_BCI));
    }

    /**
     * Successors without a bytecode position (an inlined intrinsic's branches, exception edges) are
     * indistinguishable, so their records must not be applied: the only key that survives is a real
     * bytecode index, and a record whose successors are all unknown yields nothing to apply.
     */
    @Test
    public void successorsWithoutBytecodePositionReceiveNoProbability() {
        Map<Integer, Double> bothUnknown = PGOApplyProfilesPhase.aggregatedProbabilities(new long[]{NO_BCI, FIRST_KEY, 115408, NO_BCI, SECOND_KEY, 0}).orElseThrow();
        Assert.assertTrue("two unknown successors cannot be told apart", bothUnknown.isEmpty());
        Map<Integer, Double> exceptionEdge = PGOApplyProfilesPhase.aggregatedProbabilities(new long[]{EXCEPTION_EDGE_BCI, FIRST_KEY, 3, EXCEPTION_EDGE_BCI, SECOND_KEY, 5}).orElseThrow();
        Assert.assertTrue(exceptionEdge.isEmpty());
        int knownCount = 9;
        int unknownCount = 1;
        Map<Integer, Double> oneKnown = PGOApplyProfilesPhase.aggregatedProbabilities(new long[]{FIRST_BCI, FIRST_KEY, knownCount, NO_BCI, SECOND_KEY, unknownCount}).orElseThrow();
        Assert.assertEquals(Set.of(FIRST_BCI), oneKnown.keySet());
        Assert.assertEquals((double) knownCount / (knownCount + unknownCount), oneKnown.get(FIRST_BCI), EPS);
    }

    /**
     * The core correctness property: swapping which branch is hot must swap which BCI receives the
     * higher probability. Opposite profiles produce opposite probabilities.
     */
    @Test
    public void oppositeBranchProfilesProduceOppositeProbabilities() {
        Map<Integer, Double> takeFirst = PGOApplyProfilesPhase.aggregatedProbabilities(FIRST_HOT).orElseThrow();
        Map<Integer, Double> takeSecond = PGOApplyProfilesPhase.aggregatedProbabilities(SECOND_HOT).orElseThrow();

        // When the first branch is hot, its bci dominates.
        Assert.assertTrue(takeFirst.get(FIRST_BCI) > takeFirst.get(SECOND_BCI));
        // When the second branch is hot, its bci dominates -- the opposite assignment.
        Assert.assertTrue(takeSecond.get(SECOND_BCI) > takeSecond.get(FIRST_BCI));

        // The two distributions are mirror images of each other.
        Assert.assertEquals(takeFirst.get(FIRST_BCI), takeSecond.get(SECOND_BCI), RATIO_EPS);
        Assert.assertEquals(takeFirst.get(SECOND_BCI), takeSecond.get(FIRST_BCI), RATIO_EPS);
    }

    @Test
    public void bytecodeIndicesAndMappingsAreExtracted() {
        long[] records = FIRST_HOT;
        int successors = 2;
        Assert.assertArrayEquals(new int[]{FIRST_BCI, SECOND_BCI}, PGOApplyProfilesPhase.bytecodeIndicesForConditionals(records));
        Assert.assertArrayEquals(new int[]{FIRST_KEY, SECOND_KEY}, PGOApplyProfilesPhase.conditionalMappings(records));
        Assert.assertEquals(successors, PGOApplyProfilesPhase.conditionalRecordCount(records.length));
    }

    /**
     * Counts near Long.MAX_VALUE: three records of two keys, where the key with two records has a
     * sum of half of the total, so that the number of its records times the total of the counts does
     * not fit in a long. The probabilities still add up to 1, and the combination is the share of
     * the key divided among its records: 1/3 for each record.
     */
    @Test
    public void countsNearLongMaxValueKeepNormalizedProbabilities() {
        long quarter = Long.MAX_VALUE / 4;
        double[] p = PGOApplyProfilesPhase.distributeConditionalProbabilities(new long[]{20, 0, quarter, 53, 0, quarter, 70, 1, 2 * quarter}).orElseThrow();
        Assert.assertEquals(3, p.length);
        Assert.assertEquals(1.0, p[0] + p[1] + p[2], EPS);
        Assert.assertEquals(0.25, p[0], 1e-6);
        Assert.assertEquals(0.25, p[1], 1e-6);
        Assert.assertEquals(0.5, p[2], 1e-6);
        long near = Long.MAX_VALUE / 2;
        double[] q = PGOApplyProfilesPhase.distributeConditionalProbabilities(new long[]{20, 0, near, 53, 0, near - 1, 70, 0, 1}).orElseThrow();
        Assert.assertEquals(1.0, q[0] + q[1] + q[2], EPS);
        Assert.assertEquals(q[0], q[1], 1e-6);
        Assert.assertEquals(q[1], q[2], 1e-6);
    }

    /** A branch with total count zero yields no probabilities (not-executed guard). */
    @Test
    public void allZeroCountsYieldNoProbabilities() {
        Assert.assertTrue(PGOApplyProfilesPhase.distributeConditionalProbabilities(NOT_RUN).isEmpty());
        Assert.assertTrue(PGOApplyProfilesPhase.aggregatedProbabilities(NOT_RUN).isEmpty());
    }

    /**
     * Switch-style records where several branches share a target (marked by an invalid alias BCI)
     * aggregate their counts onto the single valid BCI.
     */
    @Test
    public void invalidAliasBciFoldsIntoSharedKey() {
        // Two records with the second key share a target: one carries the valid second bci, the other the alias bci.
        long[] records = {FIRST_BCI, FIRST_KEY, HOT_COUNT, SECOND_BCI, SECOND_KEY, 5, ALIAS_BCI, SECOND_KEY, 5};
        Optional<Map<Integer, Double>> aggregated = PGOApplyProfilesPhase.aggregatedProbabilities(records);
        Assert.assertTrue(aggregated.isPresent());
        Map<Integer, Double> byBci = aggregated.get();
        // Only valid bcis appear as keys; the alias bci is folded away.
        Assert.assertFalse(byBci.containsKey(ALIAS_BCI));
        Assert.assertTrue(byBci.containsKey(FIRST_BCI));
        Assert.assertTrue(byBci.containsKey(SECOND_BCI));
    }

    /**
     * With one key per successor, every key gets its successor's recorded probability and the prior
     * probabilities play no part.
     */
    @Test
    public void switchProbabilitiesAreInstalledAtomically() {
        double[] result = PGOApplyProfilesPhase.distributeSwitchProbabilities(new int[]{0, 1, 2}, new double[]{1.0 / 3, 1.0 / 3, 1.0 / 3}, new double[]{0.2, 0.3, 0.5});
        Assert.assertArrayEquals(new double[]{0.2, 0.3, 0.5}, result, SWITCH_EPS);
    }

    /**
     * Keys 0 and 1 share successor 0, whose recorded probability 0.6 is split 1:2 as their priors
     * 0.1 and 0.2 are; key 2 alone gets successor 1's 0.4.
     */
    @Test
    public void sharedSwitchTargetPreservesPriorKeyRatio() {
        double[] result = PGOApplyProfilesPhase.distributeSwitchProbabilities(new int[]{0, 0, 1}, new double[]{0.1, 0.2, 0.7}, new double[]{0.6, 0.4});
        Assert.assertArrayEquals(new double[]{0.2, 0.4, 0.4}, result, SWITCH_EPS);
    }

    /**
     * Keys 0 and 1 share successor 0 and have no prior probability, so they split its 0.6 evenly;
     * keys 2 and 3 share successor 1 and split its 0.4 1:3, as their priors are.
     */
    @Test
    public void keysOfATargetWithoutPriorsShareItsProbabilityEvenly() {
        double[] result = PGOApplyProfilesPhase.distributeSwitchProbabilities(new int[]{0, 0, 1, 1}, new double[]{0.0, 0.0, 0.25, 0.75}, new double[]{0.6, 0.4});
        Assert.assertArrayEquals(new double[]{0.3, 0.3, 0.1, 0.3}, result, SWITCH_EPS);
    }
}
