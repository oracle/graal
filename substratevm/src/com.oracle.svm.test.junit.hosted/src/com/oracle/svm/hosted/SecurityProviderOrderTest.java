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
package com.oracle.svm.hosted;

import java.io.Serial;
import java.lang.ref.WeakReference;
import java.security.Provider;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.Assert;
import org.junit.Test;

public class SecurityProviderOrderTest {

    private static final class TestProvider extends Provider {
        @Serial private static final long serialVersionUID = 1L;

        TestProvider(String name) {
            super(name, "1", "");
        }
    }

    /** All keys are in the same bucket of a hash table, which then keeps the insertion order. */
    private static final class Key extends WeakReference<Provider> {
        Key(Provider provider) {
            super(provider);
        }

        @Override
        public int hashCode() {
            return 42;
        }

        @Override
        public boolean equals(Object other) {
            return this == other;
        }
    }

    @Test
    public void testCopyInProviderOrder() {
        List<Provider> providers = new ArrayList<>();
        for (String name : List.of("A", "B", "C", "D", "E", "removed")) {
            providers.add(new TestProvider(name));
        }
        Random random = new Random(42);
        for (int i = 0; i < 50; i++) {
            Collections.shuffle(providers, random);
            Map<Key, Object> cache = new ConcurrentHashMap<>();
            for (Provider provider : providers) {
                cache.put(new Key(provider), "result " + provider.getName());
            }
            Map<Key, Object> copy = SecurityServicesFeature.copyInProviderOrder(cache, provider -> provider.getName().equals("removed"));

            List<String> names = new ArrayList<>();
            copy.forEach((key, result) -> {
                names.add(key.get().getName());
                Assert.assertEquals("result " + key.get().getName(), result);
            });
            Assert.assertEquals(List.of("A", "B", "C", "D", "E"), names);
        }
    }
}
