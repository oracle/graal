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
package com.oracle.svm.guest.staging.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.Equivalence;
import org.graalvm.collections.UnmodifiableMapCursor;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.guest.staging.util.ImageHeapMap.HostedImageHeapMap;
import com.oracle.svm.shared.collections.ConcurrentIdentityHashMap;

/**
 * Checks that maps in the image heap do not depend on the order in which their entries are added.
 */
public class ImageHeapMapOrderTest {

    /** Strings with the same hash code are in the same bin of a hash map. */
    private static final List<String> KEYS = List.of("AaAa", "AaBB", "BBAa", "BBBB", "one", "two", "three", "four", "five", "six", "seven", "eight");

    private static List<String> entries(UnmodifiableMapCursor<?, ?> cursor) {
        List<String> entries = new ArrayList<>();
        while (cursor.advance()) {
            entries.add(cursor.getKey() + "=" + cursor.getValue());
        }
        return entries;
    }

    private static List<String> imageHeapMapEntries(List<String> keys, int updateAt) {
        EconomicMap<Object, Object> currentLayerMap = EconomicMap.create();
        HostedImageHeapMap<String, Integer> map = new HostedImageHeapMap<>(new ConcurrentHashMap<>(), Equivalence.DEFAULT, null, currentLayerMap, currentLayerMap);
        for (int i = 0; i < keys.size(); i++) {
            if (i == updateAt) {
                map.update();
            }
            map.put(keys.get(i), KEYS.indexOf(keys.get(i)));
        }
        map.update();
        return entries(currentLayerMap.getEntries());
    }

    private static List<String> deferredKeyMapEntries(List<String> keys) {
        DeferredKeyMap<String, String, Integer> map = new DeferredKeyMap<>(key -> "runtime " + key);
        for (String key : keys) {
            map.putHosted(key, KEYS.indexOf(key));
        }
        map.seal();
        return entries(map.getRuntimeEntries());
    }

    @Test
    public void testImageHeapMap() {
        List<String> expected = imageHeapMapEntries(KEYS, 0);
        Assert.assertEquals(KEYS.size(), expected.size());

        List<String> shuffled = new ArrayList<>(KEYS);
        Random random = new Random(42);
        for (int i = 0; i < 50; i++) {
            Collections.shuffle(shuffled, random);
            Assert.assertEquals(expected, imageHeapMapEntries(shuffled, random.nextInt(KEYS.size())));
        }
    }

    /** The string representation and the hash code are not the same in every build. */
    private static final class IdentityKey {
        private final String name;

        IdentityKey(String name) {
            this.name = name;
        }
    }

    @Test
    public void testKeyOrder() {
        List<String> names = KEYS.stream().sorted().toList();
        List<String> shuffled = new ArrayList<>(KEYS);
        Random random = new Random(42);
        for (int i = 0; i < 50; i++) {
            Collections.shuffle(shuffled, random);
            EconomicMap<Object, Object> currentLayerMap = EconomicMap.create(Equivalence.IDENTITY);
            HostedImageHeapMap<IdentityKey, String> map = new HostedImageHeapMap<>(new ConcurrentIdentityHashMap<>(), Equivalence.IDENTITY, Comparator.comparing(key -> key.name), currentLayerMap,
                            currentLayerMap);
            for (String name : shuffled) {
                map.put(new IdentityKey(name), name);
            }
            map.update();
            List<Object> values = new ArrayList<>();
            currentLayerMap.getValues().forEach(values::add);
            Assert.assertEquals(names, values);
        }
    }

    @Test
    public void testDeferredKeyMap() {
        List<String> expected = deferredKeyMapEntries(KEYS);
        Assert.assertEquals(KEYS.size(), expected.size());

        List<String> shuffled = new ArrayList<>(KEYS);
        Random random = new Random(42);
        for (int i = 0; i < 50; i++) {
            Collections.shuffle(shuffled, random);
            Assert.assertEquals(expected, deferredKeyMapEntries(shuffled));
        }
    }
}
