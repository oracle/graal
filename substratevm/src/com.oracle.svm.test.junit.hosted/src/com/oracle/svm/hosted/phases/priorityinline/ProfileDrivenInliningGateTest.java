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

import java.lang.reflect.Proxy;

import org.graalvm.collections.EconomicMap;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.pgo.profiles.PGOProfilesLookup;
import com.oracle.svm.hosted.pgo.profiles.ProfiledInliningProvider;

import jdk.graal.compiler.options.OptionKey;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.common.priorityinline.CallTree;
import jdk.graal.compiler.phases.common.priorityinline.Inliner;

/**
 * The inliner parts that serve a consumed profile (exact receiver sets, and postponing an inline
 * cache for its receiver producer) run only when the build has a profile, so a Native Image build
 * without {@code --pgo}, the HotSpot JIT and Truffle inline as before.
 */
public class ProfileDrivenInliningGateTest {

    private static final PGOProfilesLookup PROFILE = (PGOProfilesLookup) Proxy.newProxyInstance(PGOProfilesLookup.class.getClassLoader(), new Class<?>[]{PGOProfilesLookup.class},
                    (_, method, _) -> {
                        throw new AssertionError("the gate must not query the profile: " + method);
                    });

    private static OptionValues exactReceiverSets(boolean enabled) {
        EconomicMap<OptionKey<?>, Object> values = OptionValues.newOptionMap();
        ProfiledInliningProvider.Options.PGOExactReceiverSets.update(values, enabled);
        return new OptionValues(values);
    }

    @Test
    public void noProfileMeansNoProfileDrivenInlining() {
        Assert.assertFalse(SubstratePriorityInliningPhase.usesProfileDrivenInlining(null));
        Assert.assertFalse("no exact receiver sets without a profile, even with the option on", SubstratePriorityInliningPhase.refinesExactReceiverSets(null, exactReceiverSets(true)));
        Assert.assertFalse(SubstratePriorityInliningPhase.refinesExactReceiverSets(null, exactReceiverSets(false)));
    }

    @Test
    public void profileTurnsProfileDrivenInliningOn() {
        Assert.assertTrue(SubstratePriorityInliningPhase.usesProfileDrivenInlining(PROFILE));
        Assert.assertTrue(SubstratePriorityInliningPhase.refinesExactReceiverSets(PROFILE, exactReceiverSets(true)));
        Assert.assertFalse("the option still switches exact receiver sets off", SubstratePriorityInliningPhase.refinesExactReceiverSets(PROFILE, exactReceiverSets(false)));
    }

    @Test
    public void onlyTheNativeImagePolicyPostpones() throws NoSuchMethodException {
        Assert.assertFalse("the shared default policy never postpones", new Inliner.DefaultPolicy().postponeForReceiverProducers(null));
        Assert.assertEquals("the Native Image policy decides by the profile", SubstratePolicyFactory.SubstrateInlinerPolicy.class,
                        SubstratePolicyFactory.SubstrateInlinerPolicy.class.getMethod("postponeForReceiverProducers", CallTree.class).getDeclaringClass());
    }
}
