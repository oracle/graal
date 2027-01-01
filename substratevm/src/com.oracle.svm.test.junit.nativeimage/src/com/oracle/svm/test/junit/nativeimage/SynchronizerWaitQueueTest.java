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

import java.util.concurrent.locks.AbstractQueuedSynchronizer;
import java.util.concurrent.locks.ReentrantLock;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.image.ImageHeapObject;
import com.oracle.svm.hosted.FeatureImpl.AfterHeapLayoutAccessImpl;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks that a lock in the image heap has no wait queue, which only shows that threads of the image
 * builder had to wait for each other.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.SynchronizerWaitQueueTest$TestFeature")
public class SynchronizerWaitQueueTest {

    public static class TestFeature implements Feature {
        @Override
        public void duringSetup(DuringSetupAccess access) {
            RuntimeClassInitialization.initializeAtBuildTime(ContendedLock.class);
            ContendedLock.waitForLock();
            Object sync = ReflectionUtil.readField(ReentrantLock.class, "sync", ContendedLock.LOCK);
            Assert.assertNotNull(ReflectionUtil.readField(AbstractQueuedSynchronizer.class, "head", sync));
        }

        @Override
        public void afterHeapLayout(AfterHeapLayoutAccess a) {
            for (ImageHeapObject object : ((AfterHeapLayoutAccessImpl) a).getHeap().getObjects()) {
                for (Class<?> clazz = object.getObjectClass(); clazz != null; clazz = clazz.getSuperclass()) {
                    Assert.assertFalse(object.toString(), clazz.getName().matches("java\\.util\\.concurrent\\.locks\\.AbstractQueued(Long)?Synchronizer\\$Node"));
                }
            }
        }
    }

    @Test(timeout = 60_000)
    public void testLock() throws InterruptedException {
        Assert.assertFalse(ContendedLock.LOCK.isLocked());
        for (int i = 0; i < 3; i++) {
            ContendedLock.waitForLock();
        }
        Assert.assertEquals(4, ContendedLock.waits);
        Assert.assertFalse(ContendedLock.LOCK.isLocked());
    }
}

final class ContendedLock {
    static final ReentrantLock LOCK = new ReentrantLock();
    static int waits;

    /** Makes another thread wait for the lock. */
    static void waitForLock() {
        Thread thread = new Thread(() -> {
            LOCK.lock();
            try {
                waits++;
            } finally {
                LOCK.unlock();
            }
        });
        LOCK.lock();
        try {
            thread.start();
            while (!LOCK.hasQueuedThread(thread)) {
                Thread.onSpinWait();
            }
        } finally {
            LOCK.unlock();
        }
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
