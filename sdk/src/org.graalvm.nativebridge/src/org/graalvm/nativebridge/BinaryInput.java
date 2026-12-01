/*
 * Copyright (c) 2022, 2026, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.nativebridge;

import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CTypeConversion;

import org.graalvm.nativebridge.BinaryOutput.MemorySegmentBinaryOutput;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.graalvm.nativebridge.BinaryOutput.LARGE_STRING_TAG;
import static org.graalvm.nativebridge.BinaryOutput.NULL;
import static org.graalvm.nativebridge.BinaryOutput.BYTE;
import static org.graalvm.nativebridge.BinaryOutput.BOOLEAN;
import static org.graalvm.nativebridge.BinaryOutput.SHORT;
import static org.graalvm.nativebridge.BinaryOutput.CHAR;
import static org.graalvm.nativebridge.BinaryOutput.INT;
import static org.graalvm.nativebridge.BinaryOutput.LONG;
import static org.graalvm.nativebridge.BinaryOutput.FLOAT;
import static org.graalvm.nativebridge.BinaryOutput.DOUBLE;
import static org.graalvm.nativebridge.BinaryOutput.STRING;
import static org.graalvm.nativebridge.BinaryOutput.ARRAY;
import static org.graalvm.nativebridge.BinaryOutput.bufferSize;

/**
 * A buffer used by the {@link BinaryMarshaller} to unmarshal parameters and results passed by
 * value.
 *
 * @see BinaryOutput
 * @see BinaryMarshaller
 * @see MarshallerConfig.Builder#registerMarshaller(Class, BinaryMarshaller)
 */
public abstract class BinaryInput {

    static final int EOF = -1;

    private byte[] tempEncodingByteBuffer;
    private char[] tempEncodingCharBuffer;
    protected final int length;
    protected int pos;

    private BinaryInput(int length) {
        this.length = length;
    }

    /**
     * Reads a single byte and returns {@code true} if that byte is non-zero, {@code false} if that
     * byte is zero.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     */
    public final boolean readBoolean() throws IndexOutOfBoundsException {
        int b = read();
        if (b < 0) {
            throw new IndexOutOfBoundsException();
        }
        return b != 0;
    }

    /**
     * Reads and returns a single byte.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     */
    public final byte readByte() throws IndexOutOfBoundsException {
        int b = read();
        if (b < 0) {
            throw new IndexOutOfBoundsException();
        }
        return (byte) b;
    }

    /**
     * Reads two bytes and returns a {@code short} value.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     */
    public final short readShort() throws IndexOutOfBoundsException {
        int b1 = read();
        int b2 = read();
        if ((b1 | b2) < 0) {
            throw new IndexOutOfBoundsException();
        }
        return packShort(b1, b2);
    }

    /**
     * Creates a Java {@code short} from given unsigned bytes, where {@code b1} is the most
     * significant byte {@code byte} and {@code b2} is the least significant {@code byte}.
     */
    private static short packShort(int b1, int b2) {
        return (short) ((b1 << 8) + b2);
    }

    /**
     * Reads two bytes and returns a {@code char} value.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     */
    public final char readChar() throws IndexOutOfBoundsException {
        int b1 = read();
        int b2 = read();
        if ((b1 | b2) < 0) {
            throw new IndexOutOfBoundsException();
        }
        return packChar(b1, b2);
    }

    /**
     * Creates a Java {@code char} from given unsigned bytes, where {@code b1} is the most
     * significant byte {@code byte} and {@code b2} is the least significant {@code byte}.
     */
    private static char packChar(int b1, int b2) {
        return (char) ((b1 << 8) + b2);
    }

    /**
     * Reads four bytes and returns an {@code int} value.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     */
    public final int readInt() throws IndexOutOfBoundsException {
        int b1 = read();
        int b2 = read();
        int b3 = read();
        int b4 = read();
        if ((b1 | b2 | b3 | b4) < 0) {
            throw new IndexOutOfBoundsException();
        }
        return packInt(b1, b2, b3, b4);
    }

    /**
     * Creates a Java {@code int} from given unsigned bytes, where {@code b1} is the most
     * significant byte {@code byte} and {@code b4} is the least significant {@code byte}.
     */
    private static int packInt(int b1, int b2, int b3, int b4) {
        return (b1 << 24) + (b2 << 16) + (b3 << 8) + b4;
    }

    /**
     * Reads eight bytes and returns a {@code long} value.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     */
    public final long readLong() throws IndexOutOfBoundsException {
        int b1 = read();
        int b2 = read();
        int b3 = read();
        int b4 = read();
        int b5 = read();
        int b6 = read();
        int b7 = read();
        int b8 = read();
        if ((b1 | b2 | b3 | b4 | b5 | b6 | b7 | b8) < 0) {
            throw new IndexOutOfBoundsException();
        }
        return packLong(b1, b2, b3, b4, b5, b6, b7, b8);
    }

    /**
     * Creates a Java {@code long} from given unsigned bytes, where {@code b1} is the most
     * significant byte {@code byte} and {@code b8} is the least significant {@code byte}.
     */
    private static long packLong(int b1, int b2, int b3, int b4, int b5, int b6, int b7, int b8) {
        return ((long) b1 << 56) + ((long) b2 << 48) + ((long) b3 << 40) + ((long) b4 << 32) +
                        ((long) b5 << 24) + ((long) b6 << 16) + ((long) b7 << 8) + b8;
    }

    /**
     * Reads four bytes and returns a {@code float} value. It does this by reading an {@code int}
     * value and converting the {@code int} value to a {@code float} using
     * {@link Float#intBitsToFloat(int)}.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     */
    public final float readFloat() throws IndexOutOfBoundsException {
        return Float.intBitsToFloat(readInt());
    }

    /**
     * Reads eight bytes and returns a {@code double} value. It does this by reading a {@code long}
     * value and converting the {@code long} value to a {@code double} using
     * {@link Double#longBitsToDouble(long)}.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     */
    public final double readDouble() throws IndexOutOfBoundsException {
        return Double.longBitsToDouble(readLong());
    }

    /**
     * Reads a single byte. The byte value is returned as an {@code int} in the range {@code 0} to
     * {@code 255}. If no byte is available because the end of the stream has been reached, the
     * value {@code -1} is returned.
     */
    public abstract int read();

    /**
     * Reads {@code len} bytes into a byte array starting at offset {@code off}.
     *
     * @throws IndexOutOfBoundsException if {@code len} is negative or exceeds the remaining bytes
     */
    public abstract void read(byte[] b, int off, int len) throws IndexOutOfBoundsException;

    /**
     * Reads a string using a modified UTF-8 encoding in a machine-independent manner.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     * @throws IllegalArgumentException if the bytes do not represent a valid modified UTF-8
     *             encoding of a string.
     */
    public final String readUTF() throws IndexOutOfBoundsException, IllegalArgumentException {
        int len;
        int b1 = read();
        int b2 = read();
        if ((b1 | b2) < 0) {
            throw new IndexOutOfBoundsException();
        }
        if ((b1 & LARGE_STRING_TAG) == LARGE_STRING_TAG) {
            int b3 = read();
            int b4 = read();
            if ((b3 | b4) < 0) {
                throw new IndexOutOfBoundsException();
            }
            len = ((b1 & ~LARGE_STRING_TAG) << 24) + (b2 << 16) + (b3 << 8) + b4;
        } else {
            len = (b1 << 8) + b2;
        }
        ensureBufferSize(len);
        if (tempEncodingCharBuffer == null || tempEncodingCharBuffer.length < len) {
            tempEncodingCharBuffer = new char[Math.max(bufferSize(0, len), 80)];
        }

        int c1;
        int c2;
        int c3;
        int byteCount = 0;
        int charCount = 0;

        read(tempEncodingByteBuffer, 0, len);

        while (byteCount < len) {
            c1 = tempEncodingByteBuffer[byteCount] & 0xff;
            if (c1 > 127) {
                break;
            }
            byteCount++;
            tempEncodingCharBuffer[charCount++] = (char) c1;
        }

        while (byteCount < len) {
            c1 = tempEncodingByteBuffer[byteCount] & 0xff;
            switch (c1 >> 4) {
                case 0:
                case 1:
                case 2:
                case 3:
                case 4:
                case 5:
                case 6:
                case 7:
                    /* 0xxxxxxx */
                    byteCount++;
                    tempEncodingCharBuffer[charCount++] = (char) c1;
                    break;
                case 12:
                case 13:
                    /* 110x xxxx 10xx xxxx */
                    byteCount += 2;
                    if (byteCount > len) {
                        throw new IllegalArgumentException("Partial character at end");
                    }
                    c2 = tempEncodingByteBuffer[byteCount - 1];
                    if ((c2 & 0xC0) != 0x80) {
                        throw new IllegalArgumentException("malformed input around byte " + byteCount);
                    }
                    tempEncodingCharBuffer[charCount++] = (char) (((c1 & 0x1F) << 6) | (c2 & 0x3F));
                    break;
                case 14:
                    /* 1110 xxxx 10xx xxxx 10xx xxxx */
                    byteCount += 3;
                    if (byteCount > len) {
                        throw new IllegalArgumentException("malformed input: partial character at end");
                    }
                    c2 = tempEncodingByteBuffer[byteCount - 2];
                    c3 = tempEncodingByteBuffer[byteCount - 1];
                    if (((c2 & 0xC0) != 0x80) || ((c3 & 0xC0) != 0x80)) {
                        throw new IllegalArgumentException("malformed input around byte " + (byteCount - 1));
                    }
                    tempEncodingCharBuffer[charCount++] = (char) (((c1 & 0x0F) << 12) | ((c2 & 0x3F) << 6) | (c3 & 0x3F));
                    break;
                default:
                    /* 10xx xxxx, 1111 xxxx */
                    throw new IllegalArgumentException("malformed input around byte " + byteCount);
            }
        }
        // The number of chars produced may be less than len
        return new String(tempEncodingCharBuffer, 0, charCount);
    }

    /**
     * Reads a string using a modified UTF-8 encoding in a machine-independent manner, supporting
     * {@code null} values.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     * @throws IllegalArgumentException if the bytes do not represent a valid modified UTF-8
     *             encoding of a string.
     * @since 25.0
     */
    public final String readString() throws IndexOutOfBoundsException, IllegalArgumentException {
        boolean nonNull = readBoolean();
        if (nonNull) {
            return readUTF();
        } else {
            return null;
        }
    }

    /**
     * Reads a single value, using the data type encoded in the marshalled data.
     *
     * @return The read value, such as a boxed Java primitive, a {@link String}, a {@code null}, or
     *         an array of these types.
     * @throws IndexOutOfBoundsException if there are not enough bytes to read.
     * @throws IllegalArgumentException when the marshaled type is not supported or if the bytes do
     *             not represent a valid modified UTF-8 encoding of a string.
     */
    public final Object readTypedValue() throws IndexOutOfBoundsException, IllegalArgumentException {
        byte tag = readByte();
        switch (tag) {
            case ARRAY:
                int len = readInt();
                Object[] arr = new Object[len];
                for (int i = 0; i < len; i++) {
                    arr[i] = readTypedValue();
                }
                return arr;
            case NULL:
                return null;
            case BOOLEAN:
                return readBoolean();
            case BYTE:
                return readByte();
            case SHORT:
                return readShort();
            case CHAR:
                return readChar();
            case INT:
                return readInt();
            case LONG:
                return readLong();
            case FLOAT:
                return readFloat();
            case DOUBLE:
                return readDouble();
            case STRING:
                return readUTF();
            default:
                throw new IllegalArgumentException(String.format("Unknown tag %d", tag));
        }
    }

    /**
     * Reads {@code len} bytes into a boolean array starting at offset {@code off}.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read
     */
    public final void read(boolean[] b, int off, int len) {
        ensureBufferSize(len);
        read(tempEncodingByteBuffer, 0, len);
        int limit = off + len;
        for (int i = off, j = 0; i < limit; i++) {
            b[i] = tempEncodingByteBuffer[j++] != 0;
        }
    }

    /**
     * Reads {@code len} shorts into a short array starting at offset {@code off}.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read
     */
    public final void read(short[] b, int off, int len) {
        int size = len * Short.BYTES;
        ensureBufferSize(size);
        read(tempEncodingByteBuffer, 0, size);
        int limit = off + len;
        for (int i = off, j = 0; i < limit; i++) {
            int b1 = (tempEncodingByteBuffer[j++] & 0xff);
            int b2 = (tempEncodingByteBuffer[j++] & 0xff);
            b[i] = packShort(b1, b2);
        }
    }

    /**
     * Reads {@code len} chars into a char array starting at offset {@code off}.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read
     */
    public final void read(char[] b, int off, int len) {
        int size = len * Character.BYTES;
        ensureBufferSize(size);
        read(tempEncodingByteBuffer, 0, size);
        int limit = off + len;
        for (int i = off, j = 0; i < limit; i++) {
            int b1 = (tempEncodingByteBuffer[j++] & 0xff);
            int b2 = (tempEncodingByteBuffer[j++] & 0xff);
            b[i] = packChar(b1, b2);
        }
    }

    /**
     * Reads {@code len} ints into an int array starting at offset {@code off}.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read
     */
    public final void read(int[] b, int off, int len) {
        int size = len * Integer.BYTES;
        ensureBufferSize(size);
        read(tempEncodingByteBuffer, 0, size);
        int limit = off + len;
        for (int i = off, j = 0; i < limit; i++) {
            int b1 = (tempEncodingByteBuffer[j++] & 0xff);
            int b2 = (tempEncodingByteBuffer[j++] & 0xff);
            int b3 = (tempEncodingByteBuffer[j++] & 0xff);
            int b4 = (tempEncodingByteBuffer[j++] & 0xff);
            b[i] = packInt(b1, b2, b3, b4);
        }
    }

    /**
     * Reads {@code len} longs into a long array starting at offset {@code off}.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read
     */
    public final void read(long[] b, int off, int len) {
        int size = len * Long.BYTES;
        ensureBufferSize(size);
        read(tempEncodingByteBuffer, 0, size);
        int limit = off + len;
        for (int i = off, j = 0; i < limit; i++) {
            int b1 = (tempEncodingByteBuffer[j++] & 0xff);
            int b2 = (tempEncodingByteBuffer[j++] & 0xff);
            int b3 = (tempEncodingByteBuffer[j++] & 0xff);
            int b4 = (tempEncodingByteBuffer[j++] & 0xff);
            int b5 = (tempEncodingByteBuffer[j++] & 0xff);
            int b6 = (tempEncodingByteBuffer[j++] & 0xff);
            int b7 = (tempEncodingByteBuffer[j++] & 0xff);
            int b8 = (tempEncodingByteBuffer[j++] & 0xff);
            b[i] = packLong(b1, b2, b3, b4, b5, b6, b7, b8);
        }
    }

    /**
     * Reads {@code len} floats into a float array starting at offset {@code off}.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read
     */
    public final void read(float[] b, int off, int len) {
        int size = len * Float.BYTES;
        ensureBufferSize(size);
        read(tempEncodingByteBuffer, 0, size);
        int limit = off + len;
        for (int i = off, j = 0; i < limit; i++) {
            int b1 = (tempEncodingByteBuffer[j++] & 0xff);
            int b2 = (tempEncodingByteBuffer[j++] & 0xff);
            int b3 = (tempEncodingByteBuffer[j++] & 0xff);
            int b4 = (tempEncodingByteBuffer[j++] & 0xff);
            b[i] = Float.intBitsToFloat(packInt(b1, b2, b3, b4));
        }
    }

    /**
     * Reads {@code len} doubles into a double array starting at offset {@code off}.
     *
     * @throws IndexOutOfBoundsException if there are not enough bytes to read
     */
    public final void read(double[] b, int off, int len) {
        int size = len * Double.BYTES;
        ensureBufferSize(size);
        read(tempEncodingByteBuffer, 0, size);
        int limit = off + len;
        for (int i = off, j = 0; i < limit; i++) {
            int b1 = (tempEncodingByteBuffer[j++] & 0xff);
            int b2 = (tempEncodingByteBuffer[j++] & 0xff);
            int b3 = (tempEncodingByteBuffer[j++] & 0xff);
            int b4 = (tempEncodingByteBuffer[j++] & 0xff);
            int b5 = (tempEncodingByteBuffer[j++] & 0xff);
            int b6 = (tempEncodingByteBuffer[j++] & 0xff);
            int b7 = (tempEncodingByteBuffer[j++] & 0xff);
            int b8 = (tempEncodingByteBuffer[j++] & 0xff);
            b[i] = Double.longBitsToDouble(packLong(b1, b2, b3, b4, b5, b6, b7, b8));
        }
    }

    /**
     * Returns a read only {@link ByteBuffer} backed by the {@link BinaryInput} internal buffer. The
     * content of the buffer will start at the {@link BinaryInput}'s current position. The buffer's
     * capacity and limit will be {@code len}, its position will be zero, its mark will be
     * undefined, and its byte order will be {@link ByteOrder#BIG_ENDIAN BIG_ENDIAN}. After a
     * successful call, the {@link BinaryInput}'s current position is incremented by the
     * {@code len}.
     *
     * @throws IndexOutOfBoundsException if {@code len} is negative or exceeds the remaining bytes
     */
    public abstract ByteBuffer asByteBuffer(int len);

    final void checkRemaining(int len) {
        if (len < 0 || len > length - pos) {
            throw new IndexOutOfBoundsException("Cannot read " + len + " bytes with " + (length - pos) + " bytes remaining");
        }
    }

    /**
     * Creates a new buffer backed by a byte array.
     */
    public static BinaryInput create(byte[] buffer) {
        return new ByteArrayBinaryInput(buffer);
    }

    /**
     * Creates a new buffer backed by a byte array only up to a given length.
     */
    public static BinaryInput create(byte[] buffer, int length) {
        return new ByteArrayBinaryInput(buffer, length);
    }

    /**
     * Creates a new buffer wrapping an off-heap memory segment starting at an {@code address}
     * having {@code length} bytes.
     */
    public static BinaryInput create(CCharPointer address, int length) {
        return new CCharPointerInput(address, length);
    }

    /**
     * Creates an input over the entire segment without copying its contents. To read only part of
     * a segment, pass a {@linkplain MemorySegment#asSlice(long, long) slice} of it.
     *
     * @param segment the segment containing the marshalled data
     * @return an input positioned at the first byte of the segment
     * @throws IndexOutOfBoundsException if the segment size does not fit into an {@code int}
     */
    public static MemorySegmentBinaryInput create(MemorySegment segment) {
        long len = segment.byteSize();
        int intLen = (int) len;
        if (len != intLen) {
            throw new IndexOutOfBoundsException("Memory segment size must fit into int but was " + len);
        }
        return new MemorySegmentBinaryInput(segment, intLen);
    }

    private void ensureBufferSize(int len) {
        if (tempEncodingByteBuffer == null || tempEncodingByteBuffer.length < len) {
            tempEncodingByteBuffer = new byte[Math.max(bufferSize(0, len), 80)];
        }
    }

    static final class ByteArrayBinaryInput extends BinaryInput {

        private final byte[] buffer;

        ByteArrayBinaryInput(byte[] buffer) {
            super(buffer.length);
            this.buffer = buffer;
        }

        ByteArrayBinaryInput(byte[] buffer, int length) {
            super(length);
            this.buffer = buffer;
        }

        @Override
        public int read() {
            if (pos >= length) {
                return EOF;
            }
            return (buffer[pos++] & 0xff);
        }

        @Override
        public void read(byte[] b, int off, int len) {
            checkRemaining(len);
            System.arraycopy(buffer, pos, b, off, len);
            pos += len;
        }

        @Override
        public ByteBuffer asByteBuffer(int len) {
            checkRemaining(len);
            ByteBuffer result = ByteBuffer.wrap(buffer, pos, len).slice().asReadOnlyBuffer();
            pos += len;
            return result;
        }

        byte[] getArray() {
            return buffer;
        }
    }

    static final class CCharPointerInput extends BinaryInput {

        /**
         * Represents the point at which the average cost of a JNI call exceeds the expense of an
         * element by element copy. See {@code java.nio.Bits#JNI_COPY_TO_ARRAY_THRESHOLD}.
         */
        private static final int BYTEBUFFER_COPY_TO_ARRAY_THRESHOLD = 6;

        private final CCharPointer address;
        /**
         * ByteBuffer view of this {@link CCharPointerInput} direct memory. The ByteBuffer is used
         * for bulk data transfers, where the bulk ByteBuffer operations outperform element by
         * element copying by an order of magnitude.
         */
        private ByteBuffer byteBufferView;

        CCharPointerInput(CCharPointer address, int length) {
            super(length);
            this.address = address;
        }

        @Override
        public int read() {
            if (pos >= length) {
                return EOF;
            }
            return (address.read(pos++) & 0xff);
        }

        @Override
        public void read(byte[] b, int off, int len) {
            checkRemaining(len);
            if (len > BYTEBUFFER_COPY_TO_ARRAY_THRESHOLD) {
                if (byteBufferView == null) {
                    byteBufferView = CTypeConversion.asByteBuffer(address, length);
                }
                byteBufferView.position(pos);
                byteBufferView.get(b, off, len);
            } else {
                for (int i = 0, j = pos; i < len; i++, j++) {
                    b[off + i] = address.read(j);
                }
            }
            pos += len;
        }

        @Override
        public ByteBuffer asByteBuffer(int len) {
            checkRemaining(len);
            ByteBuffer result = CTypeConversion.asByteBuffer(address.addressOf(pos), len).order(ByteOrder.BIG_ENDIAN).asReadOnlyBuffer();
            pos += len;
            return result;
        }

        public CCharPointer getAddress() {
            return address;
        }
    }

    /**
     * Reads directly from a caller-owned memory segment. The caller must keep the backing memory
     * accessible while using the input or any view obtained from it. A segment returned by
     * {@link MemorySegmentBinaryOutput#getMemorySegment()} already covers exactly the written bytes.
     *
     * @see BinaryInput#create(MemorySegment)
     */
    public static final class MemorySegmentBinaryInput extends BinaryInput {

        private final MemorySegment segment;

        MemorySegmentBinaryInput(MemorySegment segment, int length) {
            super(length);
            this.segment = segment;
        }

        @Override
        public int read() {
            if (pos >= length) {
                return EOF;
            }
            return segment.get(ValueLayout.JAVA_BYTE, pos++) & 0xff;
        }

        @Override
        public void read(byte[] b, int off, int len) {
            checkRemaining(len);
            MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, pos, b, off, len);
            pos += len;
        }

        @Override
        public ByteBuffer asByteBuffer(int len) {
            checkRemaining(len);
            ByteBuffer result = segment.asSlice(pos, len).asByteBuffer().order(ByteOrder.BIG_ENDIAN).asReadOnlyBuffer();
            pos += len;
            return result;
        }

        /**
         * Returns a read-only view of the next {@code len} bytes and advances the position by that
         * many bytes on success.
         *
         * @param len the number of bytes to consume
         * @return a slice sharing the input's backing memory
         * @throws IndexOutOfBoundsException if {@code len} is negative or exceeds the remaining bytes
         */
        public MemorySegment asSlice(int len) {
            MemorySegment res = segment.asSlice(pos, len);
            if (!segment.isReadOnly()) {
                res = res.asReadOnly();
            }
            pos += len;
            return res;
        }

        /**
         * Returns a read-only view of the entire input, independent of the current read position.
         *
         * @return the full backing segment as a read-only view
         */
        public MemorySegment getMemorySegment() {
            return segment.isReadOnly() ? segment : segment.asReadOnly();
        }
    }
}
