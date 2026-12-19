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

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.runtime.JVMCI;

public class MonitorProfiledTypesTest {
    @Test
    public void retainsExactlyObservedTypesAndReportsDecisions() {
        Set<String> observed = new HashSet<>(Set.of("Lexample/Locked;", "Lexample/AlsoLocked;"));
        MonitorProfiledTypes profiles = new MonitorProfiledTypes(observed, 1234);
        observed.clear(); // Constructor must own an immutable snapshot.

        Assert.assertTrue(profiles.retainMonitorField("Lexample/Locked;"));
        Assert.assertFalse(profiles.retainMonitorField("Lexample/NeverLocked;"));
        Assert.assertTrue(profiles.retainMonitorField("Lexample/AlsoLocked;"));

        Assert.assertEquals(2, profiles.observedTypes());
        Assert.assertEquals(1234, profiles.recordedEvents());
        Assert.assertEquals(3, profiles.synchronizedTypes());
        Assert.assertEquals(2, profiles.retainedTypes());
        Assert.assertEquals(1, profiles.omittedTypes());
    }

    /** The number of monitor events that the profile of the throwables test claims to have recorded. */
    private static final long RECORDED_EVENTS = 10;
    /** The types the throwables test queries: two observed, and seven that training did not observe. */
    private static final int OBSERVED_AND_QUERIED_TYPES = 9;
    /** The queried types that keep their monitor field: the two observed ones and the three throwables that training did not observe. */
    private static final int RETAINED_TYPES = 5;
    /** The queried types that lose it: the two class loaders, Object and String. */
    private static final int OMITTED_TYPES = 4;
    /** The queried types that are kept only as locked by the runtime: the four throwable types, one of which training also observed. */
    private static final int RUNTIME_LOCKED_TYPES = 4;
    /** The type that is counted once, as runtime-locked, although training observed it too. */
    private static final int OBSERVED_AND_RUNTIME_LOCKED_TYPES = 1;

    private static final class TrainedFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static final class UntrainedFailure extends IllegalStateException {
        private static final long serialVersionUID = 1L;
    }

    private static final class UntrainedLoader extends ClassLoader {
    }

    private static final class UntrainedLock {
    }

    private static ResolvedJavaType type(Class<?> clazz) {
        MetaAccessProvider metaAccess = JVMCI.getRuntime().getHostJVMCIBackend().getMetaAccess();
        return metaAccess.lookupJavaType(clazz);
    }

    @Test
    public void throwablesKeepTheirFieldAndClassLoadersLoseItWhenTrainingMissedThem() {
        Set<String> observed = Set.of(type(TrainedFailure.class).getName(), type(UntrainedLock.class).getName());
        MonitorProfiledTypes profiles = new MonitorProfiledTypes(observed, RECORDED_EVENTS);

        // Observed in training: kept as before. (A Throwable that training observed is kept too.)
        Assert.assertTrue(profiles.retainMonitorField(type(TrainedFailure.class)));
        Assert.assertTrue(profiles.retainMonitorField(type(UntrainedLock.class)));
        // Locked by the runtime, never by training: kept, at any depth of the hierarchy.
        Assert.assertTrue(profiles.retainMonitorField(type(UntrainedFailure.class)));
        Assert.assertTrue(profiles.retainMonitorField(type(IllegalStateException.class)));
        Assert.assertTrue(profiles.retainMonitorField(type(Throwable.class)));
        // A class loader that training never locked is not exempt: omitted.
        Assert.assertFalse(profiles.retainMonitorField(type(UntrainedLoader.class)));
        Assert.assertFalse(profiles.retainMonitorField(type(ClassLoader.class)));
        // Neither: omitted.
        Assert.assertFalse(profiles.retainMonitorField(type(Object.class)));
        Assert.assertFalse(profiles.retainMonitorField(type(String.class)));

        Assert.assertEquals(OBSERVED_AND_QUERIED_TYPES, profiles.synchronizedTypes());
        Assert.assertEquals(RETAINED_TYPES, profiles.retainedTypes());
        Assert.assertEquals(OMITTED_TYPES, profiles.omittedTypes());
        // TrainedFailure was observed and is also runtime-locked: it counts once, as runtime-locked.
        Assert.assertEquals(RUNTIME_LOCKED_TYPES, profiles.runtimeLockedTypes());
        Assert.assertEquals(profiles.synchronizedTypes(), profiles.omittedTypes() + profiles.runtimeLockedTypes() + OBSERVED_AND_RUNTIME_LOCKED_TYPES);
        Assert.assertEquals(List.of("java.lang.ClassLoader", UntrainedLoader.class.getName(), "java.lang.Object", "java.lang.String").stream().sorted().toList(), profiles.omittedTypeNames());
        Assert.assertTrue(profiles.runtimeLockedTypeNames().contains(UntrainedFailure.class.getName()));
        Assert.assertFalse(profiles.runtimeLockedTypeNames().contains(UntrainedLock.class.getName()));
        Assert.assertFalse(profiles.runtimeLockedTypeNames().contains(UntrainedLoader.class.getName()));
    }
}
