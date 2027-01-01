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
package com.oracle.svm.hosted;

import java.util.HashMap;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.jdk.localization.LocalizationSupport;

/** Checks that all locales of a missing locale data bundle use the same string as base name. */
public class MissingBundleNameTest {

    @Test
    public void testSameString() {
        Map<String, String> names = new HashMap<>();
        String baseName = "sun.text.resources.cldr.CollationData";
        String first = LocalizationSupport.missingBundleBaseName(baseName + "_de", names);
        Assert.assertEquals(baseName, first);
        Assert.assertSame(first, LocalizationSupport.missingBundleBaseName(baseName + "_ja_JP", names));
        Assert.assertSame(first, LocalizationSupport.missingBundleBaseName(new String(baseName.toCharArray()), names));
        Assert.assertEquals("sun.text.resources.cldr.BreakIteratorInfo", LocalizationSupport.missingBundleBaseName("sun.text.resources.cldr.BreakIteratorInfo_de", names));
    }
}
