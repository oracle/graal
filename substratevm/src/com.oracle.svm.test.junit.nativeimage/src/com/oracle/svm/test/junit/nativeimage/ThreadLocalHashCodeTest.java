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

import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.image.ImageHeapObject;
import com.oracle.svm.hosted.FeatureImpl.AfterHeapLayoutAccessImpl;
import com.oracle.svm.hosted.image.NativeImageHeap;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks that the hash codes of the thread locals in the image heap depend only on their order in
 * the image heap, and not on the number of thread locals that the image builder created.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.ThreadLocalHashCodeTest$TestFeature")
public class ThreadLocalHashCodeTest {

    public static class TestFeature implements Feature {
        @Override
        public void duringSetup(DuringSetupAccess access) {
            RuntimeClassInitialization.initializeAtBuildTime(BuildTimeThreadLocals.class);
        }

        @Override
        public void afterHeapLayout(AfterHeapLayoutAccess a) {
            AfterHeapLayoutAccessImpl access = (AfterHeapLayoutAccessImpl) a;
            NativeImageHeap heap = access.getHeap();
            var hashCodeField = access.getMetaAccess().lookupJavaField(ReflectionUtil.lookupField(ThreadLocal.class, "threadLocalHashCode"));
            int increment = ReflectionUtil.readStaticField(ThreadLocal.class, "HASH_INCREMENT");

            SortedMap<Long, Integer> hashCodes = new TreeMap<>();
            List<Integer> expected = new ArrayList<>();
            for (ImageHeapObject object : heap.getObjects()) {
                if (ThreadLocal.class.isAssignableFrom(object.getObjectClass())) {
                    int hashCode = heap.hConstantReflection.readFieldValue(hashCodeField, ((NativeImageHeap.ObjectInfo) object).getConstant()).asInt();
                    if (object.getObject() == BuildTimeThreadLocals.INHERITABLE) {
                        /* It is a key in the map of the thread. */
                        Assert.assertEquals(ReflectionUtil.<Integer> readField(ThreadLocal.class, "threadLocalHashCode", BuildTimeThreadLocals.INHERITABLE).intValue(), hashCode);
                        continue;
                    }
                    hashCodes.put(object.getOffset(), hashCode);
                    expected.add(-increment * (expected.size() + 1));
                }
            }
            Assert.assertTrue("Number of thread locals: " + expected.size(), expected.size() >= BuildTimeThreadLocals.LOCALS.length);
            Assert.assertEquals(expected, List.copyOf(hashCodes.values()));
        }
    }

    @Test
    public void testValues() throws InterruptedException {
        ThreadLocal<?>[] runTimeLocals = new ThreadLocal<?>[100];
        for (int i = 0; i < runTimeLocals.length; i++) {
            int value = i;
            runTimeLocals[i] = ThreadLocal.withInitial(() -> "run time " + value);
        }
        Runnable check = () -> {
            for (int round = 0; round < 2; round++) {
                for (int i = 0; i < runTimeLocals.length; i++) {
                    Assert.assertEquals("run time " + i, runTimeLocals[i].get());
                    Assert.assertEquals("build time " + i, BuildTimeThreadLocals.LOCALS[i].get());
                }
            }
        };
        check.run();
        Throwable[] error = new Throwable[1];
        Thread thread = new Thread(check);
        thread.setUncaughtExceptionHandler((_, e) -> error[0] = e);
        thread.start();
        thread.join();
        Assert.assertNull(error[0]);
    }

    @Test
    public void testInheritedValue() throws InterruptedException {
        BuildTimeThreadLocals.THREAD.start();
        BuildTimeThreadLocals.THREAD.join();
        Assert.assertEquals("inherited", BuildTimeThreadLocals.inheritedValue);
    }
}

final class BuildTimeThreadLocals {
    static final ThreadLocal<?>[] LOCALS = new ThreadLocal<?>[100];
    static final InheritableThreadLocal<String> INHERITABLE = new InheritableThreadLocal<>();
    /** Has a map with {@link #INHERITABLE} in the image heap. */
    static final Thread THREAD;
    static volatile String inheritedValue;

    static {
        for (int i = 0; i < LOCALS.length; i++) {
            int value = i;
            LOCALS[i] = ThreadLocal.withInitial(() -> "build time " + value);
        }
        INHERITABLE.set("inherited");
        THREAD = new Thread(() -> inheritedValue = INHERITABLE.get());
        INHERITABLE.remove();
    }
}
