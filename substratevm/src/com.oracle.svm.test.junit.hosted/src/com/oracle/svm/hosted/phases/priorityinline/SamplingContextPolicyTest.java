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
package com.oracle.svm.hosted.phases.priorityinline;

import org.junit.Assert;
import org.junit.Test;

public class SamplingContextPolicyTest {
    /** The samples of the root of the compilation in {@link #createsRootRelativeSamplingContext}. */
    private static final long ROOT_SAMPLES = 200;
    /** The samples of the context in {@link #createsRootRelativeSamplingContext}. */
    private static final long CONTEXT_SAMPLES = 50;
    /** {@link #CONTEXT_SAMPLES} out of {@link #ROOT_SAMPLES}. */
    private static final double CONTEXT_SHARE_OF_ROOT = 0.25;
    private static final long NO_SAMPLES = 0;
    /** The hotness of a context that has call counts only, and no samples. */
    private static final double CALL_ONLY_HOTNESS = 1.0;

    /** The hotness of the context in {@link #selectedBonusComposesWithPriorSmoothBonus}, which the scaled bonus multiplies. */
    private static final double HOTNESS = 0.25;
    /** A bonus of 1 and no bonus, for both bonus arguments of {@code hotnessMultiplier}. */
    private static final int BONUS = 1;
    private static final int NO_BONUS = 0;

    @Test
    public void createsRootRelativeSamplingContext() {
        SubstrateInliningProvider.SamplingContext context = SubstrateInliningProvider.createSamplingContext(ROOT_SAMPLES, CONTEXT_SAMPLES);
        Assert.assertEquals(CONTEXT_SHARE_OF_ROOT, context.rootRelativeHotness(), 0.0);
        Assert.assertEquals(CONTEXT_SAMPLES, context.samples());
        Assert.assertSame(SubstrateInliningProvider.SamplingContext.COLD, SubstrateInliningProvider.createSamplingContext(NO_SAMPLES, CONTEXT_SAMPLES));
        Assert.assertSame(SubstrateInliningProvider.SamplingContext.COLD, SubstrateInliningProvider.createSamplingContext(ROOT_SAMPLES, NO_SAMPLES));
    }

    @Test
    public void callCountHotnessIsStoredWithoutSamplingSupport() {
        SubstrateInliningProvider.SamplingContext callOnly = new SubstrateInliningProvider.SamplingContext(CALL_ONLY_HOTNESS, NO_SAMPLES);
        Assert.assertTrue(SamplingCallTreeState.shouldStore(callOnly));
        Assert.assertFalse(SamplingCallTreeState.shouldStore(SubstrateInliningProvider.SamplingContext.COLD));
    }

    @Test
    public void selectedBonusComposesWithPriorSmoothBonus() {
        /* The multiplier is 1 + scaledBonus * hotness + selectedContextBonus. */
        double scaledOnly = SubstratePolicyFactory.SubstrateExpanderPolicy.hotnessMultiplier(HOTNESS, BONUS, NO_BONUS);
        Assert.assertEquals(1 + HOTNESS, scaledOnly, 0.0);
        double scaledAndSelected = SubstratePolicyFactory.SubstrateExpanderPolicy.hotnessMultiplier(HOTNESS, BONUS, BONUS);
        Assert.assertEquals(1 + HOTNESS + BONUS, scaledAndSelected, 0.0);
        double selectedOnly = SubstratePolicyFactory.SubstrateExpanderPolicy.hotnessMultiplier(HOTNESS, NO_BONUS, BONUS);
        Assert.assertEquals(1 + BONUS, selectedOnly, 0.0);
    }
}
