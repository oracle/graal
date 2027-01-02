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

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.WeakIdentityHashMap;

/** Tests {@link WeakIdentityHashMap#getWithIdentityHashCode}. */
public class WeakIdentityHashMapTest {

    /** A key whose {@code equals} compares values, so that equal keys can have different identities. */
    private record Key(int value) {
    }

    /** The lookup with a given identity hash code finds what {@link WeakIdentityHashMap#get} finds. */
    @Test
    public void lookupWithIdentityHashCodeMatchesGet() {
        WeakIdentityHashMap<Object, Integer> map = new WeakIdentityHashMap<>();
        Object[] keys = new Object[1000];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = new byte[1];
            map.put(keys[i], i);
        }
        for (int i = 0; i < keys.length; i++) {
            Object key = keys[i];
            Integer value = map.getWithIdentityHashCode(key, System.identityHashCode(key));
            Assert.assertEquals(Integer.valueOf(i), value);
            Assert.assertSame(map.get(key), value);
        }
    }

    /** Keys are compared by identity: an equal key with another identity is not found. */
    @Test
    public void lookupWithIdentityHashCodeComparesIdentity() {
        WeakIdentityHashMap<Object, String> map = new WeakIdentityHashMap<>();
        Key key = new Key(1);
        Key equalKey = new Key(1);
        map.put(key, "value");
        Assert.assertEquals(key, equalKey);
        Assert.assertEquals("value", map.getWithIdentityHashCode(key, System.identityHashCode(key)));
        Assert.assertNull(map.getWithIdentityHashCode(equalKey, System.identityHashCode(equalKey)));
    }

    /** A key that was never added, or that was removed, is not found. */
    @Test
    public void lookupWithIdentityHashCodeOfAbsentKey() {
        WeakIdentityHashMap<Object, String> map = new WeakIdentityHashMap<>();
        Object key = new Object();
        Assert.assertNull(map.getWithIdentityHashCode(key, System.identityHashCode(key)));
        map.put(key, "value");
        map.remove(key);
        Assert.assertNull(map.getWithIdentityHashCode(key, System.identityHashCode(key)));
    }
}
