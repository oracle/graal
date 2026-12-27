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

import java.util.ArrayList;
import java.util.List;
import java.util.ListResourceBundle;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

import org.graalvm.collections.EconomicMap;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeResourceAccess;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.image.ImageHeapObject;
import com.oracle.svm.core.jdk.localization.BundleContentSubstitutedLocalizationSupport;
import com.oracle.svm.hosted.FeatureImpl.AfterHeapLayoutAccessImpl;
import com.oracle.svm.hosted.image.NativeImageHeap;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks that the order of the names of the resource bundles in the image heap does not depend on
 * the order in which they were added.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.BundleNameOrderTest$TestFeature")
public class BundleNameOrderTest {
    /* The names have the same hash code. */
    private static final String FIRST = BundleNameOrderTest.class.getName() + "$Aa";
    private static final String SECOND = BundleNameOrderTest.class.getName() + "$BB";

    public static class Aa extends ListResourceBundle {
        @Override
        protected Object[][] getContents() {
            return new Object[][]{{"key", "first"}};
        }
    }

    public static class BB extends ListResourceBundle {
        @Override
        protected Object[][] getContents() {
            return new Object[][]{{"key", "second"}};
        }
    }

    public static class TestFeature implements Feature {
        @Override
        public void beforeAnalysis(BeforeAnalysisAccess access) {
            Assert.assertEquals(FIRST.hashCode(), SECOND.hashCode());
            Module module = BundleNameOrderTest.class.getModule();
            RuntimeResourceAccess.addResourceBundle(module, SECOND, new Locale[]{Locale.ROOT});
            RuntimeResourceAccess.addResourceBundle(module, FIRST, new Locale[]{Locale.ROOT});
        }

        @Override
        public void afterHeapLayout(AfterHeapLayoutAccess a) {
            AfterHeapLayoutAccessImpl access = (AfterHeapLayoutAccessImpl) a;
            NativeImageHeap heap = access.getHeap();
            var field = access.getMetaAccess().lookupJavaField(ReflectionUtil.lookupField(BundleContentSubstitutedLocalizationSupport.class, "existingBundles"));
            List<String> names = new ArrayList<>();
            for (ImageHeapObject object : heap.getObjects()) {
                if (object.getObjectClass() == BundleContentSubstitutedLocalizationSupport.class) {
                    var map = heap.hConstantReflection.readFieldValue(field, ((NativeImageHeap.ObjectInfo) object).getConstant());
                    for (Object name : heap.aUniverse.getSnippetReflection().asObject(EconomicMap.class, map).getKeys()) {
                        names.add((String) name);
                    }
                }
            }
            Assert.assertTrue(names.toString(), names.contains(FIRST) && names.contains(SECOND));
            Assert.assertEquals(names.stream().sorted().toList(), names);
        }
    }

    @Test
    public void testLookup() {
        Assert.assertEquals("first", ResourceBundle.getBundle(FIRST, Locale.ROOT).getString("key"));
        Assert.assertEquals("second", ResourceBundle.getBundle(SECOND, Locale.ROOT).getString("key"));
        /* Falls back to the root bundle. */
        Assert.assertEquals("first", ResourceBundle.getBundle(FIRST, Locale.JAPAN).getString("key"));
        String missing = System.getProperty("java.version", "") + "Missing";
        Assert.assertThrows(MissingResourceException.class, () -> ResourceBundle.getBundle(missing, Locale.ROOT));
    }
}
