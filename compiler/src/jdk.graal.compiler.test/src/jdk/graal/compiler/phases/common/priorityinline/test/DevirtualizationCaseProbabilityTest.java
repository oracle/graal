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
package jdk.graal.compiler.phases.common.priorityinline.test;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.phases.common.priorityinline.nodes.devirtualization.DevirtualizationUtil;

/**
 * Tests {@link DevirtualizationUtil#caseCheckProbability}, the probability of each check of a
 * devirtualization cascade.
 */
public class DevirtualizationCaseProbabilityTest {

    private static final double EPS = 1e-12;

    /**
     * The probability that each check of a cascade over {@code cases} is reached, followed by the
     * probability that the fallback is reached; every check's probability must be between 0 and 1.
     */
    private static double[] reachProbabilities(double[] cases) {
        double[] reach = new double[cases.length + 1];
        double remaining = 1.0;
        double reached = 1.0;
        for (int i = 0; i < cases.length; i++) {
            reach[i] = reached;
            double check = DevirtualizationUtil.caseCheckProbability(cases[i], remaining);
            Assert.assertTrue("check " + i + ": " + check, check >= 0.0 && check <= 1.0);
            reached *= 1.0 - check;
            remaining -= cases[i];
        }
        reach[cases.length] = reached;
        return reach;
    }

    /** A case gets its share of what the earlier cases left. */
    @Test
    public void caseGetsItsShareOfWhatIsLeft() {
        Assert.assertEquals(0.3, DevirtualizationUtil.caseCheckProbability(0.3, 1.0), EPS);
        Assert.assertEquals(0.5, DevirtualizationUtil.caseCheckProbability(0.25, 0.5), EPS);
    }

    /** A case that is at least as likely as what is left takes all of it. */
    @Test
    public void caseAboveWhatIsLeftIsAlwaysTaken() {
        Assert.assertEquals(1.0, DevirtualizationUtil.caseCheckProbability(0.5, 0.5), 0.0);
        Assert.assertEquals(1.0, DevirtualizationUtil.caseCheckProbability(0.6, 0.5), 0.0);
    }

    /** With nothing left, the check counts as taken instead of a negative, infinite or NaN probability. */
    @Test
    public void checkWithNothingLeftIsAlwaysTaken() {
        Assert.assertEquals(1.0, DevirtualizationUtil.caseCheckProbability(0.1, 0.0), 0.0);
        Assert.assertEquals(1.0, DevirtualizationUtil.caseCheckProbability(0.0, 0.0), 0.0);
        Assert.assertEquals(1.0, DevirtualizationUtil.caseCheckProbability(0.1, -1e-9), 0.0);
    }

    /** A case whose probability is below zero is never taken. */
    @Test
    public void negativeCaseIsNeverTaken() {
        Assert.assertEquals(0.0, DevirtualizationUtil.caseCheckProbability(-0.1, 0.5), 0.0);
    }

    /** Cases that add up to less than 1 each get their probability, and the fallback the rest. */
    @Test
    public void cascadeGivesEveryCaseItsProbability() {
        double[] cases = {0.5, 0.3, 0.15};
        double[] reach = reachProbabilities(cases);
        for (int i = 0; i < cases.length; i++) {
            double taken = reach[i] - reach[i + 1];
            Assert.assertEquals("case " + i, cases[i], taken, EPS);
        }
        Assert.assertEquals(0.05, reach[cases.length], EPS);
    }

    /**
     * Cases that add up to a little more than 1 after rounding: the case that uses up the rest takes
     * all of it, so the later case and the fallback are never reached.
     */
    @Test
    public void casesAboveOneLeaveNothingForTheLaterCasesAndTheFallback() {
        double[] reach = reachProbabilities(new double[]{0.6, 0.4 + 1e-12, 0.1});
        Assert.assertEquals(1.0, reach[0], 0.0);
        Assert.assertEquals(0.4, reach[1], EPS);
        Assert.assertEquals(0.0, reach[2], 0.0);
        Assert.assertEquals(0.0, reach[3], 0.0);
    }
}
