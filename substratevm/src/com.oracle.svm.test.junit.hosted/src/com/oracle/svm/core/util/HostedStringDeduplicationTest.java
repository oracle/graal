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
package com.oracle.svm.core.util;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.shared.util.ReflectionUtil;

/**
 * Checks that the result of the string de-duplication does not depend on which caller comes first.
 */
public class HostedStringDeduplicationTest {

    private static Object valueArray(String s) {
        return ReflectionUtil.readField(String.class, "value", s);
    }

    private static void assertIndependent(String argument, String result) {
        Assert.assertEquals(argument, result);
        Assert.assertNotSame("The result must be a new string", argument, result);
        Assert.assertNotSame("The result must have its own value array", valueArray(argument), valueArray(result));
    }

    @Test
    public void testResultIsIndependentOfArguments() {
        HostedStringDeduplication deduplication = new HostedStringDeduplication();
        String interned = "HostedStringDeduplicationTest";
        String notInterned = new String(interned.toCharArray());

        String result = deduplication.deduplicate(notInterned, false);
        assertIndependent(notInterned, result);
        assertIndependent(interned, result);
        Assert.assertSame(result, deduplication.deduplicate(interned, true));
        Assert.assertSame(result, deduplication.deduplicate(new String(interned), false));
        Assert.assertSame("Interned strings are not processed", interned, deduplication.deduplicate(interned, false));
    }

    @Test
    public void testInternCheckDoesNotShareValueArray() {
        String notInterned = String.join("-", "HostedStringDeduplicationTest", String.valueOf(System.nanoTime()));
        Assert.assertFalse(HostedStringDeduplication.isInternedString(notInterned));
        assertIndependent(notInterned, notInterned.intern());
        Assert.assertTrue(HostedStringDeduplication.isInternedString(notInterned.intern()));
    }
}
