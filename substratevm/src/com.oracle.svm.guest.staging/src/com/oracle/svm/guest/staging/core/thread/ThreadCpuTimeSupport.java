/*
 * Copyright (c) 2022, 2022, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.guest.staging.core.thread;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.IsolateThread;

import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.imagelayer.LayeredGuestFoldResolver;
import com.oracle.svm.shared.meta.GuestFold;
import com.oracle.svm.shared.singletons.LayeredImageSingletonSupport;

/**
 * Support for getting thread execution time.
 */
public interface ThreadCpuTimeSupport {

    /**
     * Returns the current thread execution time.
     *
     * @param includeSystemTime if {@code true} includes both system and user time, if {@code false}
     *            returns user time.
     * @throws UnsupportedOperationException if OS specific implementation does not support given
     *             parameters.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    long getCurrentThreadCpuTime(boolean includeSystemTime);

    /**
     * Returns the thread CPU time.
     *
     * @param isolateThread the thread for which the information should be queried.
     * @param includeSystemTime if {@code true} includes both system and user time, if {@code false}
     *            returns user time.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    long getThreadCpuTime(IsolateThread isolateThread, boolean includeSystemTime);

    /** Returns whether the target supplies a thread CPU clock in the initial layer. */
    @GuestFold(resolver = LayeredGuestFoldResolver.INITIAL_LAYER)
    static boolean isSupported() {
        return ImageSingletons.contains(ThreadCpuTimeSupport.class);
    }

    @GuestFold(resolver = LayeredGuestFoldResolver.INITIAL_LAYER)
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static ThreadCpuTimeSupport getInstance() {
        return LayeredImageSingletonSupport.singleton().lookup(ThreadCpuTimeSupport.class, true, false);
    }
}
