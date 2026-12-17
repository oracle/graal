/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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

import org.graalvm.nativeimage.IsolateThread;

import com.oracle.svm.shared.Uninterruptible;

public interface ThreadListener {
    /**
     * Called from {@code VMThreads.attachCurrentThread} once the thread is registered, before the
     * thread can execute any Java code and before it has a {@link Thread} object. This is the only
     * callback that precedes every possible Java execution on the thread, including constructing
     * the {@link Thread} object of a foreign thread. Implementations may only access image-heap
     * objects and native memory.
     */
    @Uninterruptible(reason = "Thread state not set up.")
    @SuppressWarnings("unused")
    default void afterThreadAttach(IsolateThread isolateThread) {
    }

    @Uninterruptible(reason = "Only uninterruptible code may be executed before the thread is fully started.")
    @SuppressWarnings("unused")
    default void afterThreadStart(IsolateThread isolateThread, Thread javaThread) {
    }

    default void beforeThreadRun() {
    }

    /**
     * Implementations must not throw any exceptions. Note that this method is called on listeners
     * in the reverse order of {@link #beforeThreadRun}.
     */
    @Uninterruptible(reason = "Only uninterruptible because we need to prevent stack overflow errors. Implementations may execute interruptible code.")
    default void afterThreadRun() {
    }

    /**
     * Implementations must not throw any exceptions. Note that this method is called on listeners
     * in the reverse order of {@link #afterThreadStart}.
     */
    @Uninterruptible(reason = "Only uninterruptible code may be executed after Thread.exit.")
    @SuppressWarnings("unused")
    default void afterThreadExit(IsolateThread isolateThread, Thread javaThread) {
    }

    /**
     * Called for every thread that detaches, after {@link #afterThreadExit} if the thread has a
     * {@link Thread} object. A thread without one, such as a thread whose {@link Thread} object
     * could not be created, gets no {@link #afterThreadExit}, so this is where state set up in
     * {@link #afterThreadAttach} must be released. Implementations must not throw any exceptions
     * and may only access image-heap objects and native memory. Called on listeners in the reverse
     * order of {@link #afterThreadAttach}.
     * <p>
     * There are two callers. {@code VMThreads.detachCurrentThread} calls it on the detaching thread
     * itself. {@code VMThreads.detachAllExternallyStartedThreadsWithoutCleanupForTearDown} calls it
     * during isolate tear-down, on the thread that tears the isolate down and holds the
     * {@code ThreadsLock}, for each other thread that an embedder attached; such a thread must not
     * run Java code at that point, as the tear-down contract requires. So {@code isolateThread} is
     * not always the current thread: an implementation must use it, not the current thread.
     *
     * @param isolateThread the thread that detaches
     */
    @Uninterruptible(reason = "Only uninterruptible code may be executed while the thread detaches.")
    @SuppressWarnings("unused")
    default void beforeThreadDetach(IsolateThread isolateThread) {
    }
}
