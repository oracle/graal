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
package com.oracle.svm.test.junit.hosted;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.guest.staging.util.AbstractImageHeapList;
import com.oracle.svm.guest.staging.util.ImageHeapCollectionSupport;
import com.oracle.svm.guest.staging.util.ImageHeapList;

/**
 * Tests that {@link ImageHeapCollectionSupport} tracks image-heap lists by identity. Image-heap
 * lists are {@link java.util.AbstractList}s, so their {@code equals} and {@code hashCode} depend on
 * their current content.
 */
public class ImageHeapCollectionSupportTest {

    /** Records the objects passed to the rescan callback, compared by identity. */
    private static final class Rescans {
        final Set<Object> objects = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        int analysisIterations;

        void updateAndRescan(ImageHeapCollectionSupport support) {
            support.updateAndRescanCollections(objects::add, () -> analysisIterations++);
        }
    }

    private static final class HashCounting {
        static final AtomicInteger HASH_CODE_CALLS = new AtomicInteger();

        @Override
        public int hashCode() {
            HASH_CODE_CALLS.incrementAndGet();
            return 42;
        }

        @Override
        public boolean equals(Object obj) {
            return this == obj;
        }
    }

    /**
     * Two distinct lists that are both empty when they become reachable must both be tracked, so
     * that an element added to the second one later reaches its run-time list.
     */
    @Test
    public void equalListsReachedTogetherAreBothUpdated() {
        ImageHeapCollectionSupport support = new ImageHeapCollectionSupport();
        AbstractImageHeapList<String> first = ImageHeapList.create(String.class);
        AbstractImageHeapList<String> second = ImageHeapList.create(String.class);

        List<?> firstRuntime = (List<?>) support.replaceHostedWithRuntime(first);
        List<?> secondRuntime = (List<?>) support.replaceHostedWithRuntime(second);
        Assert.assertNotSame(firstRuntime, secondRuntime);

        second.add("element");

        Rescans rescans = new Rescans();
        rescans.updateAndRescan(support);

        Assert.assertEquals("run-time list of the second image-heap list", List.of("element"), secondRuntime);
        Assert.assertTrue("run-time list of the second image-heap list must be rescanned", rescans.objects.contains(secondRuntime));
        Assert.assertTrue(firstRuntime.isEmpty());
        Assert.assertFalse(support.needsUpdate());
    }

    /**
     * Two run-time lists that are equal after the update are distinct objects in the image heap,
     * and each of them must be rescanned.
     */
    @Test
    public void runtimeListsWithEqualContentAreAllRescanned() {
        ImageHeapCollectionSupport support = new ImageHeapCollectionSupport();
        AbstractImageHeapList<String> first = ImageHeapList.create(String.class);
        AbstractImageHeapList<String> second = ImageHeapList.create(String.class);
        first.add("element");

        List<?> firstRuntime = (List<?>) support.replaceHostedWithRuntime(first);
        List<?> secondRuntime = (List<?>) support.replaceHostedWithRuntime(second);
        second.add("element");

        Rescans rescans = new Rescans();
        rescans.updateAndRescan(support);

        Assert.assertEquals(List.of("element"), firstRuntime);
        Assert.assertEquals(List.of("element"), secondRuntime);
        Assert.assertTrue("run-time list of the first image-heap list must be rescanned", rescans.objects.contains(firstRuntime));
        Assert.assertTrue("run-time list of the second image-heap list must be rescanned", rescans.objects.contains(secondRuntime));
        Assert.assertEquals(1, rescans.analysisIterations);
    }

    /**
     * Tracking a list must not call {@code hashCode} on its elements.
     */
    @Test
    public void listElementsAreNotHashed() {
        ImageHeapCollectionSupport support = new ImageHeapCollectionSupport();
        AbstractImageHeapList<HashCounting> list = ImageHeapList.create(HashCounting.class);
        list.add(new HashCounting());
        HashCounting.HASH_CODE_CALLS.set(0);

        support.replaceHostedWithRuntime(list);
        list.add(new HashCounting());
        new Rescans().updateAndRescan(support);
        support.verifyCollectionsAreStableAfterAnalysis();

        Assert.assertEquals("calls of hashCode on list elements", 0, HashCounting.HASH_CODE_CALLS.get());
    }
}
