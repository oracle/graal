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
package com.oracle.svm.test.junit.nativeimage;

import org.graalvm.nativeimage.hosted.Feature;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.hosted.FeatureImpl.BeforeCompilationAccessImpl;
import com.oracle.svm.hosted.meta.HostedMetaAccess;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.meta.HostedType;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks that the closed type world vtable builder reuses a vtable slot that all implementations
 * of a method already share.
 *
 * The four interfaces in {@link VTableSlotReuseTypes} declare the same method and are implemented
 * as follows:
 *
 * <pre>
 *            I1  I2  I3  I4
 *   ImplA     x   x   x   x
 *   ImplB     x       x
 *   ImplC         x       x
 * </pre>
 *
 * All four interfaces have the same number of subtypes, so the vtable builder processes them in
 * name order. {@code I1.m} gets a new slot s1 and {@code I2.m} a new slot s2, so
 * {@code ImplA.m} occupies s1 and s2. {@code I3.m} reuses s1, the only slot that {@code ImplA.m}
 * and {@code ImplB.m} share. {@code I4.m} must then reuse s2, which {@code ImplA.m} and
 * {@code ImplC.m} share. If computing the common slots of {@code I3.m} changes the recorded slots
 * of {@code ImplA.m}, the builder no longer finds s2 for {@code I4.m} and gives it a third slot,
 * which makes the vtables of {@code ImplA} and {@code ImplC} one entry longer.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.VTableSlotReuseTest$TestFeature")
public class VTableSlotReuseTest {

    public static class TestFeature implements Feature {
        @Override
        public void beforeCompilation(BeforeCompilationAccess a) {
            if (!SubstrateOptions.useClosedTypeWorldHubLayout()) {
                return;
            }
            HostedMetaAccess metaAccess = ((BeforeCompilationAccessImpl) a).getMetaAccess();
            HostedMethod i2Method = lookupMethod(metaAccess, VTableSlotReuseTypes.I2.class);
            HostedMethod i4Method = lookupMethod(metaAccess, VTableSlotReuseTypes.I4.class);
            Assert.assertEquals("I4.m must reuse the vtable slot of I2.m", i2Method.getVTableIndex(), i4Method.getVTableIndex());

            HostedMethod implAMethod = lookupMethod(metaAccess, VTableSlotReuseTypes.ImplA.class);
            HostedType implA = metaAccess.lookupJavaType(VTableSlotReuseTypes.ImplA.class);
            int implAEntries = 0;
            for (HostedMethod entry : implA.getVTable()) {
                if (entry.equals(implAMethod)) {
                    implAEntries++;
                }
            }
            Assert.assertEquals("Number of vtable entries for ImplA.m", 2, implAEntries);
        }

        private static HostedMethod lookupMethod(HostedMetaAccess metaAccess, Class<?> clazz) {
            try {
                return metaAccess.lookupJavaMethod(clazz.getDeclaredMethod("m"));
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
        }
    }

    @Test
    public void testDispatch() {
        VTableSlotReuseTypes.ImplA a = new VTableSlotReuseTypes.ImplA();
        VTableSlotReuseTypes.ImplB b = new VTableSlotReuseTypes.ImplB();
        VTableSlotReuseTypes.ImplC c = new VTableSlotReuseTypes.ImplC();

        Assert.assertArrayEquals(new int[]{1, 2}, VTableSlotReuseTypes.callI1(new VTableSlotReuseTypes.I1[]{a, b}));
        Assert.assertArrayEquals(new int[]{1, 3}, VTableSlotReuseTypes.callI2(new VTableSlotReuseTypes.I2[]{a, c}));
        Assert.assertArrayEquals(new int[]{1, 2}, VTableSlotReuseTypes.callI3(new VTableSlotReuseTypes.I3[]{a, b}));
        Assert.assertArrayEquals(new int[]{1, 3}, VTableSlotReuseTypes.callI4(new VTableSlotReuseTypes.I4[]{a, c}));
    }
}

/**
 * The types are not nested in the test class so that registering the test class for reflection
 * does not affect them. The receivers are loaded from arrays so that the interface calls are not
 * devirtualized before the static analysis sees them.
 */
final class VTableSlotReuseTypes {

    interface I1 {
        int m();
    }

    interface I2 {
        int m();
    }

    interface I3 {
        int m();
    }

    interface I4 {
        int m();
    }

    static final class ImplA implements I1, I2, I3, I4 {
        @Override
        public int m() {
            return 1;
        }
    }

    static final class ImplB implements I1, I3 {
        @Override
        public int m() {
            return 2;
        }
    }

    static final class ImplC implements I2, I4 {
        @Override
        public int m() {
            return 3;
        }
    }

    static int[] callI1(I1[] receivers) {
        int[] results = new int[receivers.length];
        for (int i = 0; i < receivers.length; i++) {
            results[i] = receivers[i].m();
        }
        return results;
    }

    static int[] callI2(I2[] receivers) {
        int[] results = new int[receivers.length];
        for (int i = 0; i < receivers.length; i++) {
            results[i] = receivers[i].m();
        }
        return results;
    }

    static int[] callI3(I3[] receivers) {
        int[] results = new int[receivers.length];
        for (int i = 0; i < receivers.length; i++) {
            results[i] = receivers[i].m();
        }
        return results;
    }

    static int[] callI4(I4[] receivers) {
        int[] results = new int[receivers.length];
        for (int i = 0; i < receivers.length; i++) {
            results[i] = receivers[i].m();
        }
        return results;
    }
}
