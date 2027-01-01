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
package com.oracle.svm.test.junit.nativeimage.thread;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.graalvm.nativeimage.hosted.Feature;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.jfr.HasJfrSupport;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks the ids of threads that are created at image build time. The threads of the VM must have
 * fixed ids, because the ids in the image builder can change between two builds. Threads that are
 * created by user code must keep their ids.
 */
@NativeImageBuildArgs({
                "--initialize-at-build-time=com.oracle.svm.test.junit.nativeimage.thread.BuildTimeThreadIdTest$BuildTimeThread",
                "--features=com.oracle.svm.test.junit.nativeimage.thread.BuildTimeThreadIdTest$TestFeature"
})
public class BuildTimeThreadIdTest {

    /** The value of {@code Thread.PRIMORDIAL_TID}. */
    private static final long MAIN_THREAD_ID = 3;

    /**
     * The threads of the VM must already have the fixed ids in the image builder, so that nothing
     * that is computed from a thread at image build time depends on the original id.
     */
    public static class TestFeature implements Feature {
        private final Map<String, Long> ids = new ConcurrentHashMap<>();

        @Override
        public void duringSetup(DuringSetupAccess access) {
            access.registerObjectReachabilityHandler(thread -> ids.put(thread.getName(), thread.threadId()), Thread.class);
        }

        @Override
        public void afterAnalysis(AfterAnalysisAccess access) {
            Assert.assertEquals(Long.valueOf(MAIN_THREAD_ID), ids.get("main"));
            Assert.assertEquals(Long.valueOf(MAIN_THREAD_ID + 1), ids.get("Reference Handler"));
            if (HasJfrSupport.get()) {
                Assert.assertEquals(Long.valueOf(MAIN_THREAD_ID + 3), ids.get("JFR recorder"));
            }
        }
    }

    static final class BuildTimeThread {
        static final Thread THREAD = new Thread(() -> {
        }, "BuildTimeThread");
        static final long ID = THREAD.threadId();
    }

    @Test
    public void testReferenceHandler() {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().equals("Reference Handler")) {
                Assert.assertEquals(MAIN_THREAD_ID + 1, thread.threadId());
                return;
            }
        }
        Assert.fail("Reference Handler thread not found");
    }

    @Test
    public void testUserThread() {
        Assert.assertEquals(BuildTimeThread.ID, BuildTimeThread.THREAD.threadId());
    }

    @Test
    public void testUniqueIds() {
        Set<Long> ids = new HashSet<>();
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            Assert.assertTrue("Duplicate id of " + thread, ids.add(thread.threadId()));
        }
        Assert.assertTrue("Duplicate id of " + BuildTimeThread.THREAD, ids.add(BuildTimeThread.THREAD.threadId()));

        long newId = new Thread(() -> {
        }).threadId();
        Assert.assertTrue("Duplicate id of a new thread", ids.add(newId));
        Assert.assertTrue("New threads must have higher ids than build-time threads", newId > BuildTimeThread.ID);
    }
}
