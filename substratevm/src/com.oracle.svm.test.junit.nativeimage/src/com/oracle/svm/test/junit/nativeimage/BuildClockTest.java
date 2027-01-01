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

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.TimeZone;

import org.graalvm.nativeimage.hosted.Feature;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.FeatureImpl.AfterHeapLayoutAccessImpl;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/** Checks that the build time is not in the image, and that the clock and time zones work. */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.BuildClockTest$TestFeature")
public class BuildClockTest {

    public static class TestFeature implements Feature {
        @Override
        public void afterHeapLayout(AfterHeapLayoutAccess a) {
            AfterHeapLayoutAccessImpl access = (AfterHeapLayoutAccessImpl) a;
            var offset = access.getMetaAccess().lookupJavaField(ReflectionUtil.lookupField(Clock.class, "offset"));
            Assert.assertTrue(offset.isRead());
            Assert.assertEquals(0, access.getHeap().hConstantReflection.readFieldValue(offset, null).asLong());
        }
    }

    @Test
    public void testClock() {
        for (int i = 0; i < 3; i++) {
            long before = System.currentTimeMillis();
            Instant instant = Clock.systemUTC().instant();
            long after = System.currentTimeMillis();
            Assert.assertTrue(before + " <= " + instant + " <= " + after, before - 1 <= instant.toEpochMilli() && instant.toEpochMilli() <= after + 1);
        }
    }

    @Test
    public void testTimeZones() {
        for (String id : new String[]{"UTC", "Europe/Berlin", "America/New_York", "Asia/Tokyo", "Australia/Sydney", "Africa/Casablanca"}) {
            TimeZone timeZone = TimeZone.getTimeZone(id);
            Assert.assertEquals(id, timeZone.getID());
            int year = LocalDateTime.now().getYear();
            for (int y = 2000; y <= year + 2; y++) {
                for (int month : new int[]{1, 7}) {
                    Instant instant = LocalDateTime.of(y, month, 15, 12, 0).toInstant(ZoneOffset.UTC);
                    Assert.assertEquals(id + " at " + instant, ZoneId.of(id).getRules().getOffset(instant).getTotalSeconds() * 1000, timeZone.getOffset(instant.toEpochMilli()));
                }
            }
        }
    }
}
