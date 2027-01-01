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
package com.oracle.svm.core.image;

import java.util.HashSet;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

public class ImageContentIdTest {

    @Test
    public void testContents() {
        byte[] code = new byte[1000];
        byte[] heap = new byte[5000];
        long id = ImageContentId.compute(code, heap);
        Assert.assertNotEquals(0, id);
        Assert.assertEquals(id, ImageContentId.compute(code.clone(), heap.clone()));

        Set<Long> ids = new HashSet<>();
        ids.add(id);
        for (int i = 0; i < heap.length; i++) {
            heap[i]++;
            Assert.assertTrue("Changed byte " + i, ids.add(ImageContentId.compute(code, heap)));
            heap[i]--;
        }
        Assert.assertEquals(id, ImageContentId.compute(code, heap));
    }

    @Test
    public void testSectionBoundaries() {
        Assert.assertNotEquals(ImageContentId.compute(new byte[10], new byte[20]), ImageContentId.compute(new byte[20], new byte[10]));
        Assert.assertNotEquals(ImageContentId.compute(new byte[10], new byte[0]), ImageContentId.compute(new byte[10]));
    }
}
