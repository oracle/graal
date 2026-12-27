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

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.core.SharedConstants;
import com.oracle.svm.shared.util.TimeUtils;

/** The build time that is visible to the application at run time. */
@Platforms(Platform.HOSTED_ONLY.class)
public final class BuildTime {

    private BuildTime() {
    }

    /**
     * Returns the time from the environment variable
     * {@value SharedConstants#SOURCE_DATE_EPOCH_ENV_VARIABLE} if it is set, and the current time
     * otherwise, in milliseconds since the epoch.
     */
    public static long currentTimeMillis() {
        return currentTimeMillis(System.getenv(SharedConstants.SOURCE_DATE_EPOCH_ENV_VARIABLE));
    }

    static long currentTimeMillis(String sourceDateEpoch) {
        if (sourceDateEpoch == null || sourceDateEpoch.isEmpty()) {
            return TimeUtils.currentTimeMillis();
        }
        try {
            long seconds = Long.parseLong(sourceDateEpoch);
            if (seconds >= 0) {
                return Math.multiplyExact(seconds, 1000L);
            }
        } catch (NumberFormatException | ArithmeticException e) {
            /* Reported below. */
        }
        throw UserError.abort("The value of the environment variable %s must be the number of seconds since the epoch, but it is '%s'.",
                        SharedConstants.SOURCE_DATE_EPOCH_ENV_VARIABLE, sourceDateEpoch);
    }
}
