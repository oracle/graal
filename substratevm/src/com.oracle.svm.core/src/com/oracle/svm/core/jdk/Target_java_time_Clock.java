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
package com.oracle.svm.core.jdk;

import java.time.Clock;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.InjectAccessors;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.shared.util.TimeUtils;

/**
 * The initial offset of the system clock is the time at which {@link Clock} is initialized, i.e.,
 * the image build time. It is only a starting point that is recomputed when it is out of range, so
 * do not put the build time into the image.
 */
@TargetClass(Clock.class)
final class Target_java_time_Clock {
    // Checkstyle: stop
    @Alias @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.Reset) //
    private static long OFFSET_SEED;
    // Checkstyle: resume

    @Alias @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.Reset) //
    private static long offset;
}

@TargetClass(className = "sun.util.calendar.ZoneInfoFile")
final class Target_sun_util_calendar_ZoneInfoFile {
    // Checkstyle: stop
    @Alias @InjectAccessors(ZoneInfoFileCurrentTimeAccessor.class) //
    private static long CURRT;
    // Checkstyle: resume
}

/**
 * {@code ZoneInfoFile} compares the last transition of a time zone with the current time to decide
 * whether the GMT offset can still change. Use the time at which the zone is loaded and not the
 * image build time.
 */
final class ZoneInfoFileCurrentTimeAccessor {
    static long get() {
        return TimeUtils.currentTimeMillis() / 1000;
    }
}
