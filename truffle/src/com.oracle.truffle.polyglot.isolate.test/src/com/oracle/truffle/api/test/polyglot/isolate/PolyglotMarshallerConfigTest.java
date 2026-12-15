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
package com.oracle.truffle.api.test.polyglot.isolate;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.lang.annotation.Annotation;
import java.nio.ByteBuffer;

import org.graalvm.nativebridge.BinaryInput;
import org.graalvm.nativebridge.BinaryMarshaller;
import org.graalvm.nativebridge.BinaryOutput;
import org.graalvm.nativebridge.BinaryOutput.ByteArrayBinaryOutput;
import org.graalvm.nativebridge.MarshallerConfig;
import org.junit.Test;

import com.oracle.truffle.api.test.ReflectionUtils;

public class PolyglotMarshallerConfigTest {

    private static final String POLYGLOT_MARSHALLER_CONFIG = "com.oracle.truffle.polyglot.isolate.PolyglotMarshallerConfig";
    private static final MarshallerConfig CONFIG = loadPolyglotMarshallerConfig();
    private static final Class<? extends Annotation> READ_ONLY = loadAnnotation(POLYGLOT_MARSHALLER_CONFIG + "$ReadOnly");
    private static final Class<? extends Annotation> WRITE_ONLY = loadAnnotation(POLYGLOT_MARSHALLER_CONFIG + "$WriteOnly");

    private static MarshallerConfig loadPolyglotMarshallerConfig() {
        try {
            Class<?> clz = Class.forName(POLYGLOT_MARSHALLER_CONFIG, false, PolyglotMarshallerConfigTest.class.getClassLoader());
            return (MarshallerConfig) ReflectionUtils.invokeStatic(clz, "getInstance");
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static Class<? extends Annotation> loadAnnotation(String className) {
        try {
            return Class.forName(className, false, PolyglotMarshallerConfigTest.class.getClassLoader()).asSubclass(Annotation.class);
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void testWriteOnlyWritesRemainingBytes() {
        ByteBuffer source = ByteBuffer.wrap(new byte[]{0, 1, 2, 3, 4, 5, 6, 7}).position(2).limit(6);
        assertWriteOnlyPayload(source, new byte[]{2, 3, 4, 5});
    }

    @Test
    public void testWriteOnlyWritesRemainingBytesOfSlice() {
        ByteBuffer source = ByteBuffer.wrap(new byte[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9}).slice(1, 8).position(2).limit(6);
        assertWriteOnlyPayload(source, new byte[]{3, 4, 5, 6});
    }

    @Test
    public void testByteBufferReadUpdateRespectsSliceOffset() {
        BinaryMarshaller<ByteBuffer> marshaller = CONFIG.lookupMarshaller(ByteBuffer.class);
        ByteBuffer source = ByteBuffer.wrap(new byte[]{1, 2, 3, 4}).position(1).limit(3);
        byte[] backing = {9, 9, 9, 9, 9, 9, 9, 9};
        ByteBuffer target = ByteBuffer.wrap(backing).slice(2, 4);
        ByteArrayBinaryOutput out = BinaryOutput.create();
        marshaller.writeUpdate(out, source);
        marshaller.readUpdate(null, asInput(out), target);
        assertArrayEquals(new byte[]{9, 9, 1, 2, 3, 4, 9, 9}, backing);
        assertEquals(1, target.position());
        assertEquals(3, target.limit());
    }

    @Test
    public void testReadOnlyWriteUpdateRespectsSliceOffset() {
        BinaryMarshaller<ByteBuffer> marshaller = CONFIG.lookupMarshaller(ByteBuffer.class, READ_ONLY);
        ByteBuffer source = ByteBuffer.wrap(new byte[]{9, 9, 1, 2, 3, 9}).slice(2, 3).position(2);
        ByteArrayBinaryOutput out = BinaryOutput.create();
        marshaller.writeUpdate(out, source);
        assertLengthPrefixedPayload(out, new byte[]{1, 2});
    }

    @Test
    public void testReadOnlyReadUpdateRespectsSliceOffsetAndPosition() {
        BinaryMarshaller<ByteBuffer> marshaller = CONFIG.lookupMarshaller(ByteBuffer.class, READ_ONLY);
        ByteBuffer source = ByteBuffer.allocate(3).put(new byte[]{1, 2});
        byte[] backing = {9, 9, 9, 9, 9, 9, 9, 9};
        ByteBuffer target = ByteBuffer.wrap(backing).slice(2, 5).position(1).limit(4);
        ByteArrayBinaryOutput out = BinaryOutput.create();
        marshaller.writeUpdate(out, source);
        marshaller.readUpdate(null, asInput(out), target);
        assertArrayEquals(new byte[]{9, 9, 9, 1, 2, 9, 9, 9}, backing);
        assertEquals(3, target.position());
        assertEquals(4, target.limit());
    }

    @Test
    public void testByteBufferReadUpdateRejectsCapacityMismatch() {
        BinaryMarshaller<ByteBuffer> marshaller = CONFIG.lookupMarshaller(ByteBuffer.class);
        ByteBuffer source = ByteBuffer.wrap(new byte[]{1, 2, 3, 4});
        byte[] backing = {9, 9, 9, 9, 9, 9, 9, 9};
        ByteBuffer target = ByteBuffer.wrap(backing).slice(2, 3);
        ByteArrayBinaryOutput out = BinaryOutput.create();
        marshaller.writeUpdate(out, source);
        assertThrows(IllegalArgumentException.class, () -> marshaller.readUpdate(null, asInput(out), target));
        assertArrayEquals(new byte[]{9, 9, 9, 9, 9, 9, 9, 9}, backing);
    }

    @Test
    public void testReadOnlyReadUpdateRejectsLengthExceedingRemaining() {
        BinaryMarshaller<ByteBuffer> marshaller = CONFIG.lookupMarshaller(ByteBuffer.class, READ_ONLY);
        ByteBuffer source = ByteBuffer.allocate(4).put(new byte[]{1, 2, 3, 4});
        byte[] backing = {9, 9, 9, 9, 9, 9, 9, 9};
        ByteBuffer target = ByteBuffer.wrap(backing).slice(2, 5).position(1).limit(3);
        ByteArrayBinaryOutput out = BinaryOutput.create();
        marshaller.writeUpdate(out, source);
        assertThrows(IllegalArgumentException.class, () -> marshaller.readUpdate(null, asInput(out), target));
        assertArrayEquals(new byte[]{9, 9, 9, 9, 9, 9, 9, 9}, backing);
        assertEquals(1, target.position());
    }

    @Test
    public void testReadOnlyReadUpdateRejectsNegativeLength() {
        BinaryMarshaller<ByteBuffer> marshaller = CONFIG.lookupMarshaller(ByteBuffer.class, READ_ONLY);
        ByteBuffer target = ByteBuffer.allocate(4);
        ByteArrayBinaryOutput out = BinaryOutput.create();
        out.writeByte(1); // Non-null marker expected by the registered marshaller.
        out.writeInt(-1);
        assertThrows(IllegalArgumentException.class, () -> marshaller.readUpdate(null, asInput(out), target));
        assertEquals(0, target.position());
    }

    private static void assertWriteOnlyPayload(ByteBuffer source, byte[] expected) {
        BinaryMarshaller<ByteBuffer> marshaller = CONFIG.lookupMarshaller(ByteBuffer.class, WRITE_ONLY);
        int position = source.position();
        int limit = source.limit();
        ByteArrayBinaryOutput out = BinaryOutput.create();
        marshaller.write(out, source);
        assertLengthPrefixedPayload(out, expected);
        assertEquals(position, source.position());
        assertEquals(limit, source.limit());
    }

    private static void assertLengthPrefixedPayload(ByteArrayBinaryOutput out, byte[] expected) {
        BinaryInput in = asInput(out);
        assertEquals(1, in.readByte()); // Non-null marker from the registered marshaller.
        assertEquals(expected.length, in.readInt());
        byte[] actual = new byte[expected.length];
        in.read(actual, 0, actual.length);
        assertArrayEquals(expected, actual);
        assertEquals(-1, in.read());
    }

    private static BinaryInput asInput(ByteArrayBinaryOutput out) {
        return BinaryInput.create(out.getArray(), out.getPosition());
    }
}
