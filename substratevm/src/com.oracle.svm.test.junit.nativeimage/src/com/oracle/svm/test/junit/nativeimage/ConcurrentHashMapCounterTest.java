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

import java.lang.reflect.Array;
import java.util.concurrent.ConcurrentHashMap;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.image.ImageHeapObject;
import com.oracle.svm.hosted.FeatureImpl.AfterHeapLayoutAccessImpl;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks that a map in the image heap has the right size but no counter cells, which only show that
 * several threads of the image builder modified the map at the same time.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.ConcurrentHashMapCounterTest$TestFeature")
public class ConcurrentHashMapCounterTest {

    public static class TestFeature implements Feature {
        @Override
        public void duringSetup(DuringSetupAccess access) {
            RuntimeClassInitialization.initializeAtBuildTime(ContendedMap.class);
            Assert.assertEquals(ContendedMap.SIZE, ContendedMap.MAP.size());

            /* Move a part of the size to a counter cell, as if there had been contention. */
            Class<?> cellClass = ReflectionUtil.lookupClass("java.util.concurrent.ConcurrentHashMap$CounterCell");
            Object cells = Array.newInstance(cellClass, 2);
            Array.set(cells, 1, ReflectionUtil.newInstance(ReflectionUtil.lookupConstructor(cellClass, long.class), 30L));
            ReflectionUtil.writeField(ConcurrentHashMap.class, "counterCells", ContendedMap.MAP, cells);
            ReflectionUtil.writeField(ConcurrentHashMap.class, "baseCount", ContendedMap.MAP, ContendedMap.SIZE - 30L);
            Assert.assertEquals(ContendedMap.SIZE, ContendedMap.MAP.size());
        }

        @Override
        public void afterHeapLayout(AfterHeapLayoutAccess a) {
            for (ImageHeapObject object : ((AfterHeapLayoutAccessImpl) a).getHeap().getObjects()) {
                Assert.assertFalse(object.toString(), object.getObjectClass().getName().contains("ConcurrentHashMap$CounterCell"));
            }
        }
    }

    @Test
    public void testSize() {
        ConcurrentHashMap<Integer, String> map = ContendedMap.MAP;
        Assert.assertEquals(ContendedMap.SIZE, map.size());
        Assert.assertEquals(ContendedMap.SIZE, map.mappingCount());
        map.put(-1, "new");
        Assert.assertEquals(ContendedMap.SIZE + 1, map.size());
        Assert.assertEquals("new", map.remove(-1));
        Assert.assertEquals(ContendedMap.SIZE, map.size());
        for (int i = 0; i < ContendedMap.SIZE; i++) {
            Assert.assertEquals("value " + i, map.get(i));
        }
    }
}

final class ContendedMap {
    static final int SIZE = 100;
    static final ConcurrentHashMap<Integer, String> MAP = new ConcurrentHashMap<>();

    static {
        for (int i = 0; i < SIZE; i++) {
            MAP.put(i, "value " + i);
        }
    }
}
