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
package com.oracle.svm.hosted.pgo.profiles;

import java.io.StringReader;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.pgo.IprofParser;

import jdk.graal.compiler.graph.NodeSourcePosition;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * Unit tests for {@link ProfiledInliningProvider}: the thresholds of a hot context, and the
 * call-count hotness, the calls through one call edge of a compilation root per entry of that root.
 */
public class ProfiledInliningProviderTest {
    /**
     * A profile up to the value of its {@code callCountProfiles} section. It declares the root
     * {@code bar} (id 7) and the method {@code caller} (id 8), which {@code bar} calls at bci 5 and
     * which calls {@code bar} at bci 3.
     */
    private static final String PREFIX = "{\"version\":\"1.1.0\",\"types\":[{\"id\":1,\"name\":\"com.example.Foo\"},{\"id\":2,\"name\":\"void\"},{\"id\":3,\"name\":\"int\"}]," +
                    "\"methods\":[{\"id\":7,\"name\":\"bar\",\"signature\":[1,2,3]},{\"id\":8,\"name\":\"caller\",\"signature\":[1,2,3]}],\"conditionalProfiles\":[],\"callCountProfiles\":";
    /** The descriptor of {@code caller}. */
    private static final String CALLER_DESC = "Lcom/example/Foo;.caller(I)V";

    /**
     * The hotness of the call from {@code bar} at bci 5 to {@code caller}, in the profile whose
     * {@code callCountProfiles} section is the array {@code entries}.
     */
    private static double hotnessOfCallInBar(String entries) throws Exception {
        IprofProfilesLookup lookup = IprofProfileResolverTest.buildLookup(new IprofParser().parse(new StringReader(PREFIX + entries + "}")),
                        Set.of(IprofProfileResolverTest.BAR_DESC, CALLER_DESC));
        ResolvedJavaMethod bar = IprofProfileResolverTest.mockBarMethod();
        return ProfiledInliningProvider.callCountHotness(lookup, bar, new NodeSourcePosition(null, bar, 5), IprofProfileResolverTest.mockMethod("caller"));
    }

    /** The thresholds of a hot context: the least share of the root's samples, the least samples of the context and of the profile. */
    private static final double MIN_RATIO = 0.05;
    private static final int MIN_SAMPLES = 50;
    private static final int MIN_PROFILE_SAMPLES = 5000;
    /** Values just below each threshold. */
    private static final double RATIO_BELOW_MIN = 0.049;
    private static final long SAMPLES_BELOW_MIN = 49;
    private static final long PROFILE_SAMPLES_BELOW_MIN = 4999;
    /** Values far above a threshold, so that only the other thresholds decide. */
    private static final double HIGH_RATIO = 0.5;
    private static final long HIGH_SAMPLES = 500;
    /** Thresholds of 0, with which a context that was never sampled must still not be selected. */
    private static final double NO_MIN_RATIO = 0.0;
    private static final int NO_MIN_SAMPLES = 0;
    private static final double SOME_RATIO = 0.1;
    private static final long SOME_SAMPLES = 100;

    private static boolean isHot(double ratio, long samples, long profileSamples) {
        return ProfiledInliningProvider.isHotContext(ratio, samples, profileSamples, MIN_RATIO, MIN_SAMPLES, MIN_PROFILE_SAMPLES);
    }

    private static boolean isHotWithoutThresholds(double ratio, long samples) {
        return ProfiledInliningProvider.isHotContext(ratio, samples, MIN_PROFILE_SAMPLES, NO_MIN_RATIO, NO_MIN_SAMPLES, NO_MIN_SAMPLES);
    }

    @Test
    public void selectsContextOnlyWhenAllThresholdsAreMet() {
        Assert.assertTrue(isHot(MIN_RATIO, MIN_SAMPLES, MIN_PROFILE_SAMPLES));
        Assert.assertFalse(isHot(RATIO_BELOW_MIN, HIGH_SAMPLES, MIN_PROFILE_SAMPLES));
        Assert.assertFalse(isHot(HIGH_RATIO, SAMPLES_BELOW_MIN, MIN_PROFILE_SAMPLES));
        Assert.assertFalse(isHot(HIGH_RATIO, HIGH_SAMPLES, PROFILE_SAMPLES_BELOW_MIN));
    }

    @Test
    public void neverSelectsAnUnobservedContext() {
        Assert.assertFalse(isHotWithoutThresholds(NO_MIN_RATIO, NO_MIN_SAMPLES));
        Assert.assertFalse(isHotWithoutThresholds(SOME_RATIO, NO_MIN_SAMPLES));
        Assert.assertFalse(isHotWithoutThresholds(NO_MIN_RATIO, SOME_SAMPLES));
    }

    /**
     * A method entered mostly through virtual calls: {@code bar} runs 1,000,000 times, but only 10
     * of those runs come from exact calls, the others from virtual calls that no call edge counts.
     * Its call to {@code caller} runs 1,000 times, so 0.001 times per run, not once.
     */
    @Test
    public void dividesByTheEntriesOfTheRoot() throws Exception {
        double hotness = hotnessOfCallInBar("[{\"ctx\":\"7:0\",\"records\":[1000000]},{\"ctx\":\"7:0<8:3\",\"records\":[10]},{\"ctx\":\"8:0<7:5\",\"records\":[1000]}]");
        Assert.assertEquals(0.001, hotness, 1e-12);
    }

    /**
     * {@code caller} calls {@code bar} 1,000 times, but those calls were inlined and never enter
     * the compiled {@code bar}, which runs 10 times. Its call to {@code caller} runs in each of them.
     */
    @Test
    public void leavesOutCallsThatWereInlined() throws Exception {
        double hotness = hotnessOfCallInBar("[{\"ctx\":\"7:0\",\"records\":[10]},{\"ctx\":\"7:0<8:3\",\"records\":[1000]},{\"ctx\":\"8:0<7:5\",\"records\":[10]}]");
        Assert.assertEquals(1.0, hotness, 0.0);
    }

    /** A call that runs more often than the root is entered has hotness 1. */
    @Test
    public void capsAtOne() throws Exception {
        Assert.assertEquals(1.0, hotnessOfCallInBar("[{\"ctx\":\"7:0\",\"records\":[10]},{\"ctx\":\"8:0<7:5\",\"records\":[30]}]"), 0.0);
    }

    /** Without entries of the root there is no call-count hotness, however often it was called. */
    @Test
    public void isZeroWithoutEntries() throws Exception {
        Assert.assertEquals(0.0, hotnessOfCallInBar("[{\"ctx\":\"7:0<8:3\",\"records\":[10]},{\"ctx\":\"8:0<7:5\",\"records\":[1000]}]"), 0.0);
    }

    /** Without calls on the edge there is no call-count hotness. */
    @Test
    public void isZeroWithoutCallsOnTheEdge() throws Exception {
        Assert.assertEquals(0.0, hotnessOfCallInBar("[{\"ctx\":\"7:0\",\"records\":[10]}]"), 0.0);
    }
}
