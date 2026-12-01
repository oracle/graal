/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * The Universal Permissive License (UPL), Version 1.0
 *
 * Subject to the condition set forth below, permission is hereby granted to any
 * person obtaining a copy of this software, associated documentation and/or
 * data (collectively the "Software"), free of charge and under any and all
 * copyright rights in the Software, and any and all patent rights owned or
 * freely licensable by each licensor hereunder covering either (i) the
 * unmodified Software as contributed to or provided by such licensor, or (ii)
 * the Larger Works (as defined below), to deal in both
 *
 * (a) the Software, and
 *
 * (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
 * one is included with the Software each a "Larger Work" to which the Software
 * is contributed by such licensors),
 *
 * without restriction, including without limitation the rights to copy, create
 * derivative works of, display, perform, and distribute the Software and make,
 * use, sell, offer for sale, import, export, have made, and have sold the
 * Software and the Larger Work(s), and to sublicense the foregoing rights on
 * either these or other terms.
 *
 * This license is subject to the following condition:
 *
 * The above copyright notice and either this complete permission notice or at a
 * minimum a reference to the UPL must be included in all copies or substantial
 * portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package org.graalvm.nativebridge.processor.test;

import org.graalvm.nativebridge.BinaryInput;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.word.WordFactory;
import org.junit.Assert;
import org.junit.Test;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

public class BinaryInputTest {

    @Test
    public void testByteArrayViewUsesLogicalLength() {
        verifyViewBounds(BinaryInput.create(new byte[]{1, 2, 3, 4}, 3));
    }

    @Test
    public void testMemorySegmentViewBounds() {
        verifyViewBounds(BinaryInput.create(MemorySegment.ofArray(new byte[]{1, 2, 3})));
    }

    @Test
    public void testCCharPointerRejectsInvalidLengthBeforeAccess() {
        // These requests must fail without using the pointer.
        CCharPointer address = ImageInfo.inImageCode() ? WordFactory.nullPointer() : null;
        BinaryInput input = BinaryInput.create(address, 3);
        Assert.assertThrows(IndexOutOfBoundsException.class, () -> input.asByteBuffer(-1));
        Assert.assertThrows(IndexOutOfBoundsException.class, () -> input.asByteBuffer(4));
        Assert.assertThrows(IndexOutOfBoundsException.class, () -> input.read(new byte[0], 0, -1));
        Assert.assertThrows(IndexOutOfBoundsException.class, () -> input.read(new byte[4], 0, 4));
    }

    private static void verifyViewBounds(BinaryInput input) {
        Assert.assertThrows(IndexOutOfBoundsException.class, () -> input.asByteBuffer(-1));
        Assert.assertThrows(IndexOutOfBoundsException.class, () -> input.read(new byte[0], 0, -1));
        Assert.assertEquals(1, input.read());
        Assert.assertThrows(IndexOutOfBoundsException.class, () -> input.asByteBuffer(3));
        Assert.assertThrows(IndexOutOfBoundsException.class, () -> input.asByteBuffer(Integer.MAX_VALUE));
        Assert.assertThrows(IndexOutOfBoundsException.class, () -> input.read(new byte[0], 0, Integer.MAX_VALUE));
        ByteBuffer view = input.asByteBuffer(2);
        Assert.assertTrue(view.isReadOnly());
        Assert.assertEquals(0, view.position());
        Assert.assertEquals(2, view.capacity());
        Assert.assertEquals(2, view.get());
        Assert.assertEquals(3, view.get());
        Assert.assertEquals(0, input.asByteBuffer(0).remaining());
        Assert.assertEquals(-1, input.read());
    }
}
