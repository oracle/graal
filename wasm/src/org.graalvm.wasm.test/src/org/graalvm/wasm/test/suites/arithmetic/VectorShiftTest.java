/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.wasm.test.suites.arithmetic;

import org.graalvm.wasm.constants.Bytecode;
import org.graalvm.wasm.vector.Vector128Ops;
import org.graalvm.wasm.vector.Vector128OpsFallback;
import org.junit.Assert;
import org.junit.Test;

public class VectorShiftTest {
    private static final Vector128Ops<byte[]> OPS = Vector128OpsFallback.create();

    @Test
    public void testNegativeByteLaneShiftCount() {
        byte[] input = OPS.i8x16_splat((byte) 0x81);
        Assert.assertArrayEquals(OPS.i8x16_splat((byte) 0x02), OPS.shift(input, -7, Bytecode.VECTOR_I8X16_SHL));
        Assert.assertArrayEquals(OPS.i8x16_splat((byte) 0xc0), OPS.shift(input, -7, Bytecode.VECTOR_I8X16_SHR_S));
        Assert.assertArrayEquals(OPS.i8x16_splat((byte) 0x40), OPS.shift(input, -7, Bytecode.VECTOR_I8X16_SHR_U));
        Assert.assertArrayEquals(OPS.i8x16_splat((byte) 1), OPS.shift(input, -1, Bytecode.VECTOR_I8X16_SHR_U));
    }

    @Test
    public void testNegativeShortLaneShiftCount() {
        byte[] input = OPS.i16x8_splat((short) 0x8001);
        Assert.assertArrayEquals(OPS.i16x8_splat((short) 0x0002), OPS.shift(input, -15, Bytecode.VECTOR_I16X8_SHL));
        Assert.assertArrayEquals(OPS.i16x8_splat((short) 0xc000), OPS.shift(input, -15, Bytecode.VECTOR_I16X8_SHR_S));
        Assert.assertArrayEquals(OPS.i16x8_splat((short) 0x4000), OPS.shift(input, -15, Bytecode.VECTOR_I16X8_SHR_U));
        Assert.assertArrayEquals(OPS.i16x8_splat((short) 1), OPS.shift(input, -1, Bytecode.VECTOR_I16X8_SHR_U));
    }
}
