/*
 * Copyright (c) 2025, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core;

/**
 * Contains constants shared between the driver and the image builder.
 */
public final class SharedConstants {

    /**
     * The name of the environment variable containing the path to the temporary directory that is
     * available during the process lifetime of the Native Image driver.
     */
    public static final String DRIVER_TEMP_DIR_ENV_VARIABLE = "DRIVER_TEMP_DIR_ENV_VARIABLE";

    /**
     * The name of the environment variable that specifies the build time in seconds since the epoch
     * for reproducible builds, see https://reproducible-builds.org/specs/source-date-epoch. The
     * driver always passes it to the image builder.
     */
    public static final String SOURCE_DATE_EPOCH_ENV_VARIABLE = "SOURCE_DATE_EPOCH";

    /**
     * The name of the Java environment variable used to indicate that it is a build initiated due
     * to a {@link com.oracle.svm.core.util.ExitStatus#REBUILD_AFTER_ANALYSIS exit status}. The
     * environment variable is not set for all other builds.
     */
    public static final String REBUILD_AFTER_ANALYSIS_MARKER = "com.oracle.svm.rebuild";

    /**
     * The name of the environment variable containing paths to JAR files that are provided
     * internally by the native image on its image class or module path.
     */
    public static final String IMAGE_PROVIDED_JARS_ENV_VARIABLE = "com.oracle.svm.provided";
}
