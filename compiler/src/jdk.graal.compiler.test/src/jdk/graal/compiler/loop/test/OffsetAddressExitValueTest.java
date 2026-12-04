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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.ListIterator;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.guards.optimistic.memory.OptimisticAliasingAnalysisPhase;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.PhaseSuite;
import jdk.graal.compiler.phases.common.GuardLoweringPhase;
import jdk.graal.compiler.phases.common.OptimizeOffsetAddressPhase;
import jdk.graal.compiler.phases.tiers.MidTierContext;
import jdk.graal.compiler.phases.tiers.Suites;
import jdk.graal.compiler.vector.phases.NodeVectorizationPhase;
import jdk.vm.ci.code.InstalledCode;
import jdk.vm.ci.code.InvalidInstalledCodeException;
import jdk.vm.ci.hotspot.HotSpotResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * {@link OptimizeOffsetAddressPhase} rewrites {@code ZeroExtend(phi + c)} to
 * {@code ZeroExtend(phi) + c} if the phi is positive. The extremum of a counted loop is the last
 * value in the body, but the phi also takes the exit value, and code behind the counted exit test
 * can share the address once the proxies are gone. Here the pre loop of the partial unrolling
 * stops at {@code i = -3}: {@code a[i + 3]} is {@code a[0]}, and {@code ZeroExtend(-3) + 3} is
 * 2^32. The pipeline is the reduced plan of a fuzzed compilation; the default order is not known to
 * reach this. A regression reads far outside the array, so it can end the VM.
 */
public class OffsetAddressExitValueTest extends GraalCompilerTest {

    static final int[] A = new int[1000];

    private static final Set<String> HIGH = new LinkedHashSet<>(List.of("CanonicalizerPhase", "DisableOverflownCountedLoopsPhase", "HighTierLoweringPhase"));
    private static final Set<String> MID = new LinkedHashSet<>(List.of("InjectLoopCounterStampsPhase", "GuardLoweringPhase", "AggressivePartialUnrollPhase", "RemoveValueProxyPhase",
                    "MidTierLoweringPhase",
                    "FrameStateAssignmentPhase"));
    private static final Set<String> LOW = new LinkedHashSet<>(List.of("LowTierLoweringPhase", "OptimizeOffsetAddressPhase", "AddressLoweringByUsePhase", "AddressLoweringByNodePhase",
                    "FinalSchedulePhase"));

    /** Leaves the first phase of each class in {@code keep}. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void keepOnly(PhaseSuite tier, Set<String> keep) {
        List<?> phases = List.copyOf(tier.getPhases());
        Set<String> seen = new LinkedHashSet<>();
        List<Integer> remove = new ArrayList<>();
        for (int i = 0; i < phases.size(); i++) {
            String name = phases.get(i).getClass().getSimpleName();
            if (!keep.contains(name) || !seen.add(name)) {
                remove.add(i);
            }
        }
        for (int k = remove.size() - 1; k >= 0; k--) {
            ListIterator<?> it = tier.findPhase((Class) BasePhase.class);
            for (int i = 0; i < remove.get(k); i++) {
                it.next();
            }
            it.remove();
        }
    }

    @Override
    protected Suites createSuites(OptionValues opts) {
        Suites suites = super.createSuites(opts);
        PhaseSuite<MidTierContext> midTier = suites.getMidTier();
        BasePhase<? super MidTierContext> aliasing = midTier.findPhase(OptimisticAliasingAnalysisPhase.class).previous();
        keepOnly(suites.getHighTier(), HIGH);
        keepOnly(midTier, MID);
        keepOnly(suites.getLowTier(), LOW);
        midTier.insertAfterPhase(GuardLoweringPhase.class, aliasing);
        return suites;
    }

    public static long exitValueAddress() {
        int init = 3;
        int lim = -226;
        long s = 0;
        long n = 0;
        int[] loc = new int[8];
        try {
            for (int i = init; i > lim; i += -3) {
                s += A[i + 3] + i;
                loc[(int) n & 7] = (int) s;
                n++;
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            return -1000000 - n;
        }
        return s * 31 + n + loc[3];
    }

    /** Compiled without a profile: running the snippet first changes the unrolling decisions. */
    @Test
    public void exitValueOfPreLoop() throws InvalidInstalledCodeException {
        ResolvedJavaMethod method = getResolvedJavaMethod("exitValueAddress");
        ((HotSpotResolvedJavaMethod) method).reprofile();
        // This reduced scalar plan has no vector materialization or lowering phases.
        OptionValues options = new OptionValues(getInitialOptions(), NodeVectorizationPhase.Options.VectorizeAllocation, false);
        InstalledCode code = getCode(method, null, true, false, options);
        Assert.assertEquals(-1000003L, code.executeVarargs());
    }
}
