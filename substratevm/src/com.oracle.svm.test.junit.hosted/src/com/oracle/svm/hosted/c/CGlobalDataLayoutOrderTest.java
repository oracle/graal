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
package com.oracle.svm.hosted.c;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.graal.code.CGlobalDataInfo;
import com.oracle.svm.guest.staging.c.CGlobalData;
import com.oracle.svm.guest.staging.c.CGlobalDataFactory;
import com.oracle.svm.guest.staging.c.CGlobalDataImpl;
import com.oracle.svm.shared.singletons.MultiLayeredImageSingleton;

/**
 * Checks that the layout of C global data does not depend on the order in which entries are found.
 */
public class CGlobalDataLayoutOrderTest {

    private static final int WORD_SIZE = 8;

    private static CGlobalDataInfo info(CGlobalData<?> data, int size) {
        CGlobalDataInfo info = new CGlobalDataInfo((CGlobalDataImpl<?>) data, false, MultiLayeredImageSingleton.UNUSED_LAYER_NUMBER);
        info.assignSize(size);
        return info;
    }

    private static CGlobalDataInfo anonymous(int size, byte value) {
        CGlobalDataInfo info = info(CGlobalDataFactory.createBytes(() -> new byte[]{value}), size);
        byte[] bytes = new byte[size];
        bytes[0] = value;
        info.assignBytes(bytes);
        return info;
    }

    @Test
    public void testSameSize() {
        List<CGlobalDataInfo> expected = List.of(
                        info(CGlobalDataFactory.createBytes(() -> 4, "small"), 4),
                        info(CGlobalDataFactory.createBytes(() -> WORD_SIZE, "a"), WORD_SIZE),
                        info(CGlobalDataFactory.forSymbol("a"), WORD_SIZE),
                        info(CGlobalDataFactory.createBytes(() -> WORD_SIZE, "b"), WORD_SIZE),
                        info(CGlobalDataFactory.forSymbol("c"), WORD_SIZE),
                        /* Created at the same code location, so only the content is different. */
                        anonymous(WORD_SIZE, (byte) 1),
                        anonymous(WORD_SIZE, (byte) 2),
                        anonymous(WORD_SIZE, (byte) 3),
                        info(CGlobalDataFactory.createBytes(() -> 100, "a big one"), 100));

        List<CGlobalDataInfo> shuffled = new ArrayList<>(expected);
        Random random = new Random(42);
        for (int i = 0; i < 50; i++) {
            Collections.shuffle(shuffled, random);
            Assert.assertEquals(expected, shuffled.stream().sorted(CGlobalDataFeature.LAYOUT_ORDER).toList());
        }
    }

    @Test
    public void testCodeLocation() {
        CGlobalDataInfo first = info(CGlobalDataFactory.createWord(), WORD_SIZE);
        CGlobalDataInfo second = info(CGlobalDataFactory.createWord(), WORD_SIZE);
        int order = CGlobalDataFeature.LAYOUT_ORDER.compare(first, second);
        Assert.assertNotEquals(0, order);
        Assert.assertEquals(-Integer.signum(order), Integer.signum(CGlobalDataFeature.LAYOUT_ORDER.compare(second, first)));
    }
}
