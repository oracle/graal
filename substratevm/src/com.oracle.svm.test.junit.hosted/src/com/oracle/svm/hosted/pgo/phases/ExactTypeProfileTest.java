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
package com.oracle.svm.hosted.pgo.phases;

import static jdk.graal.compiler.nodes.extended.BranchProbabilityNode.EXTREMELY_SLOW_PATH_PROBABILITY;

import java.util.Arrays;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.pgo.PGOUtils;

import jdk.vm.ci.meta.JavaMethodProfile.ProfiledMethod;
import jdk.vm.ci.meta.JavaTypeProfile;
import jdk.vm.ci.meta.JavaTypeProfile.ProfiledType;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.TriState;
import jdk.vm.ci.runtime.JVMCI;

/**
 * Tests the order of the exact type profiles that {@code --pgo} builds: JVMCI profiles must list
 * their entries by descending probability, and entries of equal probability must not depend on the
 * order in which they were collected, so that two builds from one profile give the same code.
 */
public class ExactTypeProfileTest {

    private static final MetaAccessProvider META_ACCESS = JVMCI.getRuntime().getHostJVMCIBackend().getMetaAccess();

    private static ResolvedJavaType type(Class<?> clazz) {
        return META_ACCESS.lookupJavaType(clazz);
    }

    private static List<String> names(ProfiledType[] types) {
        return Arrays.stream(types).map(type -> type.getType().toJavaName()).toList();
    }

    /**
     * An observed type that is rarer than the floor that the unobserved types get ends up behind
     * them, so the profile stays sorted; the floored types are ordered by name.
     */
    @Test
    public void observedTypeBelowTheFloorIsSortedBehindTheUnobservedTypes() {
        double rare = EXTREMELY_SLOW_PATH_PROBABILITY / 2;
        JavaTypeProfile exact = new JavaTypeProfile(TriState.FALSE, 0.0, new ProfiledType[]{new ProfiledType(type(String.class), 1.0 - rare), new ProfiledType(type(Integer.class), rare),
                        new ProfiledType(type(Short.class), 0.0), new ProfiledType(type(Long.class), 0.0)});
        ProfiledType[] adjusted = PGOApplyProfilesPhase.withoutZeroProbabilities(exact).getTypes();
        Assert.assertEquals(List.of("java.lang.String", "java.lang.Long", "java.lang.Short", "java.lang.Integer"), names(adjusted));
        double sum = 0.0;
        for (int i = 0; i < adjusted.length; i++) {
            Assert.assertTrue(names(adjusted).toString(), i == 0 || adjusted[i - 1].getProbability() >= adjusted[i].getProbability());
            sum += adjusted[i].getProbability();
        }
        Assert.assertEquals(EXTREMELY_SLOW_PATH_PROBABILITY, adjusted[1].getProbability(), 0.0);
        Assert.assertEquals(EXTREMELY_SLOW_PATH_PROBABILITY, adjusted[2].getProbability(), 0.0);
        Assert.assertEquals(1.0, sum, 1e-12);
    }

    /** A profile without zero probabilities is returned as it is. */
    @Test
    public void profileWithoutZeroProbabilitiesIsKept() {
        JavaTypeProfile exact = new JavaTypeProfile(TriState.FALSE, 0.0, new ProfiledType[]{new ProfiledType(type(String.class), 0.75), new ProfiledType(type(Integer.class), 0.25)});
        Assert.assertSame(exact, PGOApplyProfilesPhase.withoutZeroProbabilities(exact));
    }

    /** Types of equal probability are ordered by name, whatever order they come in. */
    @Test
    public void typesOfEqualProbabilityAreSortedByName() {
        ProfiledType[] types = {new ProfiledType(type(String.class), 0.25), new ProfiledType(type(Long.class), 0.25), new ProfiledType(type(Integer.class), 0.5)};
        PGOUtils.sortByProbability(types);
        Assert.assertEquals(List.of("java.lang.Integer", "java.lang.Long", "java.lang.String"), names(types));
    }

    /** Methods of equal probability are ordered by name, whatever order they come in. */
    @Test
    public void methodsOfEqualProbabilityAreSortedByName() throws NoSuchMethodException {
        ProfiledMethod[] methods = {new ProfiledMethod(META_ACCESS.lookupJavaMethod(String.class.getMethod("length")), 0.25),
                        new ProfiledMethod(META_ACCESS.lookupJavaMethod(String.class.getMethod("isEmpty")), 0.25),
                        new ProfiledMethod(META_ACCESS.lookupJavaMethod(String.class.getMethod("hashCode")), 0.5)};
        PGOUtils.sortByProbability(methods);
        Assert.assertEquals(List.of("hashCode", "isEmpty", "length"), Arrays.stream(methods).map(method -> method.getMethod().getName()).toList());
    }
}
