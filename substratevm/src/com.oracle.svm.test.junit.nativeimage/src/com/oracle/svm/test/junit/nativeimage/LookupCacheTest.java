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

import java.lang.ref.SoftReference;
import java.security.AlgorithmConstraints;
import java.security.CryptoPrimitive;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.DateFormat;
import java.text.DateFormatSymbols;
import java.text.NumberFormat;
import java.util.Date;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.image.ImageHeapObject;
import com.oracle.svm.hosted.FeatureImpl.AfterHeapLayoutAccessImpl;
import com.oracle.svm.hosted.image.NativeImageHeap;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/** Checks that lookup caches of the JDK are empty in the image heap, and that lookups work. */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.LookupCacheTest$TestFeature")
public class LookupCacheTest {

    public static class TestFeature implements Feature {
        private static final Class<?> LOCALE_DATA = ReflectionUtil.lookupClass("sun.util.resources.LocaleData");
        private static final Class<?> LOCALE_PROVIDER_ADAPTER = ReflectionUtil.lookupClass("sun.util.locale.provider.LocaleProviderAdapter");
        private static final Class<?> DISABLED_ALGORITHM_CONSTRAINTS = ReflectionUtil.lookupClass("sun.security.util.DisabledAlgorithmConstraints");
        private static final Class<?> CRYPTO_ALGORITHM_CONSTRAINTS = ReflectionUtil.lookupClass("sun.security.util.CryptoAlgorithmConstraints");

        @Override
        public void duringSetup(DuringSetupAccess access) {
            RuntimeClassInitialization.initializeAtBuildTime(BuildTimeLookups.class);
            BuildTimeLookups.format();
            BuildTimeLookups.constraints = ReflectionUtil.invokeMethod(ReflectionUtil.lookupMethod(DISABLED_ALGORITHM_CONSTRAINTS, "certPathConstraints"), null);
            BuildTimeLookups.checkConstraints();
            Assert.assertFalse(ReflectionUtil.<Map<?, ?>> readStaticField(LOCALE_DATA, "CANDIDATES_MAP").isEmpty());
            Assert.assertFalse(ReflectionUtil.<Map<?, ?>> readStaticField(LOCALE_PROVIDER_ADAPTER, "adapterCache").isEmpty());
            Assert.assertNotNull(ReflectionUtil.<SoftReference<?>> readField(DISABLED_ALGORITHM_CONSTRAINTS, "cacheRef", BuildTimeLookups.constraints).get());
            ReflectionUtil.invokeMethod(ReflectionUtil.lookupMethod(CRYPTO_ALGORITHM_CONSTRAINTS, "permits", String.class, String.class), null, "MessageDigest", "SHA-256");
            BuildTimeLookups.cryptoConstraints = ReflectionUtil.readStaticField(ReflectionUtil.lookupClass("sun.security.util.CryptoAlgorithmConstraints$CryptoHolder"), "CONSTRAINTS");
            Assert.assertNotNull(ReflectionUtil.<SoftReference<?>> readField(CRYPTO_ALGORITHM_CONSTRAINTS, "cacheRef", BuildTimeLookups.cryptoConstraints).get());
        }

        @Override
        public void afterHeapLayout(AfterHeapLayoutAccess a) {
            AfterHeapLayoutAccessImpl access = (AfterHeapLayoutAccessImpl) a;
            checkEmpty(access, LOCALE_DATA, "CANDIDATES_MAP");
            checkEmpty(access, LOCALE_PROVIDER_ADAPTER, "adapterCache");

            checkEmptyReference(access, DISABLED_ALGORITHM_CONSTRAINTS, "cacheRef");
            checkEmptyReference(access, CRYPTO_ALGORITHM_CONSTRAINTS, "cacheRef");
        }

        private static void checkEmptyReference(AfterHeapLayoutAccessImpl access, Class<?> clazz, String fieldName) {
            NativeImageHeap heap = access.getHeap();
            var field = access.getMetaAccess().lookupJavaField(ReflectionUtil.lookupField(clazz, fieldName));
            int count = 0;
            for (ImageHeapObject object : heap.getObjects()) {
                if (object.getObjectClass() == clazz) {
                    var cache = heap.hConstantReflection.readFieldValue(field, ((NativeImageHeap.ObjectInfo) object).getConstant());
                    Assert.assertNull(clazz.getName(), heap.aUniverse.getSnippetReflection().asObject(SoftReference.class, cache).get());
                    count++;
                }
            }
            Assert.assertTrue(clazz.getName(), count > 0);
        }

        private static void checkEmpty(AfterHeapLayoutAccessImpl access, Class<?> clazz, String fieldName) {
            NativeImageHeap heap = access.getHeap();
            var field = access.getMetaAccess().lookupJavaField(ReflectionUtil.lookupField(clazz, fieldName));
            var map = heap.aUniverse.getSnippetReflection().asObject(Map.class, heap.hConstantReflection.readFieldValue(field, null));
            Assert.assertEquals(fieldName, Map.of(), map);
        }
    }

    @Test
    public void testLocaleData() {
        for (int i = 0; i < 2; i++) {
            BuildTimeLookups.format();
            Assert.assertEquals("January", DateFormatSymbols.getInstance(Locale.ENGLISH).getMonths()[0]);
            Assert.assertEquals("1,234.5", NumberFormat.getInstance(Locale.US).format(1234.5));
        }
    }

    @Test
    public void testAlgorithmConstraints() throws NoSuchAlgorithmException {
        for (int i = 0; i < 2; i++) {
            BuildTimeLookups.checkConstraints();
            Assert.assertNotNull(BuildTimeLookups.cryptoConstraints);
            Assert.assertEquals("SHA-256", MessageDigest.getInstance("SHA-256").getAlgorithm());
        }
    }
}

final class BuildTimeLookups {
    static AlgorithmConstraints constraints;
    static AlgorithmConstraints cryptoConstraints;

    static void format() {
        Assert.assertFalse(DateFormat.getDateInstance().format(new Date(0)).isEmpty());
        Assert.assertFalse(NumberFormat.getInstance().format(1.5).isEmpty());
    }

    static void checkConstraints() {
        Set<CryptoPrimitive> primitives = EnumSet.of(CryptoPrimitive.SIGNATURE);
        Assert.assertTrue(constraints.permits(primitives, "SHA256withRSA", null));
        Assert.assertFalse(constraints.permits(primitives, "MD2withRSA", null));
    }
}
