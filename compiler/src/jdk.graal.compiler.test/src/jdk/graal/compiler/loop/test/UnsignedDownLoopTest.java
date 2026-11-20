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

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.phases.fuzzing.FuzzedSuites;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.core.test.TestPhase;
import jdk.graal.compiler.loop.phases.AggressivePartialUnrollPhase;
import jdk.graal.compiler.loop.phases.InjectLoopCounterStampsPhase;
import jdk.graal.compiler.loop.phases.LoopInversionPhase;
import jdk.graal.compiler.loop.phases.LoopPeelingPhase;
import jdk.graal.compiler.nodes.LoopBeginNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.PhaseSuite;
import jdk.graal.compiler.phases.common.AddressLoweringPhase;
import jdk.graal.compiler.phases.common.CanonicalizerPhase;
import jdk.graal.compiler.phases.common.DisableOverflownCountedLoopsPhase;
import jdk.graal.compiler.phases.common.FrameStateAssignmentPhase;
import jdk.graal.compiler.phases.common.GuardLoweringPhase;
import jdk.graal.compiler.phases.common.LowTierLoweringPhase;
import jdk.graal.compiler.phases.common.MidTierLoweringPhase;
import jdk.graal.compiler.phases.common.RemoveValueProxyPhase;
import jdk.graal.compiler.phases.schedule.SchedulePhase;
import jdk.graal.compiler.phases.tiers.HighTierContext;
import jdk.graal.compiler.phases.tiers.LowTierContext;
import jdk.graal.compiler.phases.tiers.MidTierContext;
import jdk.graal.compiler.phases.tiers.Suites;
import jdk.graal.compiler.vector.phases.NodeVectorizationPhase;
import jdk.vm.ci.code.InstalledCode;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * The main loop that pre/main/post insertion makes of {@code snippet(126, -126)} counts down from
 * 12 with stride -14 and its exit test {@code i - 14 < -111} becomes unsigned (both sides are
 * negative). The body IV starts non-negative, the limit-checked IV {@code i - 14} negative, so the
 * trip count computed from the body IV start in unsigned order is 0 although the loop runs 9 times.
 * Stamp injection then collapses the counter to a constant and the loop loses its exit: the
 * compiled code never terminates. Such a loop must not use unsigned trip-count arithmetic from the body IV start.
 *
 * The phases are the default suites' own instances in the order of a fuzzed compilation plan
 * (reduced from 295 phases). The check after the mid-tier partial unrolling runs before any code
 * is executed, since the broken code would not terminate.
 */
@SuppressWarnings("unchecked")
public class UnsignedDownLoopTest extends GraalCompilerTest {

    static final int[] A = new int[1000];

    static {
        for (int k = 0; k < A.length; k++) {
            A[k] = k * 7 - 3000;
        }
    }

    public static long snippet(byte x, byte y) {
        int init = -100 + x;
        int lim = y;
        long s = 0;
        long n = 0;
        int[] loc = new int[8];
        try {
            int i = init;
            if (i > lim) {
                do {
                    s += A[i & 1023] + ((i ^ 1) - 7);
                    loc[(int) n & 7] = (int) s;
                    n++;
                    i += -7;
                } while (i > lim);
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            return -1000000 - n;
        }
        return s * 31 + n + loc[3];
    }

    @Override
    protected Object[] getArgumentToBind() {
        return new Object[]{(byte) 126, (byte) -126};
    }

    private static <C> BasePhase<? super C> first(PhaseSuite<?> tier, Class<?> phaseClass) {
        for (BasePhase<?> p : tier.getPhases()) {
            if (phaseClass.isInstance(p)) {
                return (BasePhase<? super C>) p;
            }
        }
        throw new AssertionError("no " + phaseClass.getSimpleName() + " in " + tier);
    }

    @Override
    protected Suites createSuites(OptionValues opts) {
        Suites d = super.createSuites(opts);
        PhaseSuite<HighTierContext> high = new PhaseSuite<>();
        high.appendPhase(first(d.getHighTier(), DisableOverflownCountedLoopsPhase.class));
        high.appendPhase(first(d.getHighTier(), InjectLoopCounterStampsPhase.class));
        high.appendPhase(first(d.getHighTier(), CanonicalizerPhase.class));
        high.appendPhase(first(d.getHighTier(), AggressivePartialUnrollPhase.class));
        PhaseSuite<MidTierContext> mid = new PhaseSuite<>();
        mid.appendPhase(first(d.getHighTier(), LoopPeelingPhase.class));
        mid.appendPhase(first(d.getMidTier(), LoopInversionPhase.class));
        mid.appendPhase(first(d.getMidTier(), AggressivePartialUnrollPhase.class));
        mid.appendPhase(new TestPhase() {
            @Override
            protected void run(StructuredGraph graph) {
                for (LoopBeginNode loopBegin : graph.getNodes(LoopBeginNode.TYPE)) {
                    Assert.assertTrue("loop without exit: " + loopBegin, loopBegin.loopExits().isNotEmpty());
                }
            }
        });
        mid.appendPhase(first(d.getMidTier(), RemoveValueProxyPhase.class));
        mid.appendPhase(first(d.getMidTier(), GuardLoweringPhase.class));
        mid.appendPhase(first(d.getMidTier(), MidTierLoweringPhase.class));
        mid.appendPhase(first(d.getMidTier(), FrameStateAssignmentPhase.class));
        PhaseSuite<LowTierContext> low = new PhaseSuite<>();
        low.appendPhase(first(d.getLowTier(), LowTierLoweringPhase.class));
        low.appendPhase(first(d.getLowTier(), AddressLoweringPhase.class));
        // the schedule a fuzzed plan appends to its low tier
        low.appendPhase(new SchedulePhase(SchedulePhase.SchedulingStrategy.LATEST_OUT_OF_LOOPS));
        return new Suites(high, mid, low);
    }

    @Test
    public void downLoopFromNonNegativeStart() throws Exception {
        ResolvedJavaMethod m = getResolvedJavaMethod("snippet");
        ((jdk.vm.ci.hotspot.HotSpotResolvedJavaMethod) m).reprofile();
        // This reduced scalar plan has no vector materialization or lowering phases.
        OptionValues options = new OptionValues(FuzzedSuites.fuzzingOptions(getInitialOptions()), NodeVectorizationPhase.Options.VectorizeAllocation, false);
        InstalledCode code = getCode(m, null, true, false, options);
        Assert.assertEquals(snippet((byte) 126, (byte) -126), (long) code.executeVarargs((byte) 126, (byte) -126));
    }
}
