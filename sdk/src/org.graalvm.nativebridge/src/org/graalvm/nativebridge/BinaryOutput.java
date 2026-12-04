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

import org.graalvm.nativebridge.MarshallerConfig.Builder;
import org.graalvm.nativeimage.UnmanagedMemory;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CTypeConversion;
import org.graalvm.word.WordFactory;

import java.io.Closeable;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * A buffer used by the {@link BinaryMarshaller} to marshall parameters and results passed by value.
 *
 * @see BinaryInput
 * @see BinaryMarshaller
 * @see Builder#registerMarshaller(Class, BinaryMarshaller)
 */
public abstract class BinaryOutput {

    /**
     * Maximum string length for string encoded by 4 bytes length followed be content.
     */
    private static final int MAX_LENGTH = Integer.MAX_VALUE - Integer.BYTES;
    /**
     * Maximum string length for string encoded by 2 bytes length followed be content.
     */
    private static final int MAX_SHORT_LENGTH = Short.MAX_VALUE;
    /**
     * Tag to distinguish between long and short string. The tag is set in the first string length
     * byte.
     */
    static final int LARGE_STRING_TAG = 1 << 7;

    // Type tags used by writeTypedValue
    static final byte NULL = 0;
    static final byte BOOLEAN = NULL + 1;
    static final byte BYTE = BOOLEAN + 1;
    static final byte SHORT = BYTE + 1;
    static final byte CHAR = SHORT + 1;
    static final byte INT = CHAR + 1;
    static final byte LONG = INT + 1;
    static final byte FLOAT = LONG + 1;
    static final byte DOUBLE = FLOAT + 1;
    static final byte STRING = DOUBLE + 1;
    static final byte ARRAY = STRING + 1;

    private byte[] tempDecodingBuffer;
    protected int pos;

    private BinaryOutput() {
    }

    /**
     * Writes a {@code boolean} as a single byte value. The value {@code true} is written as the
     * value {@code (byte)1}, the value {@code false} is written as the value {@code (byte)0}. The
     * buffer position is incremented by {@code 1}.
     */
    public final void writeBoolean(boolean value) {
        write(value ? 1 : 0);
    }

    /**
     * Writes a {@code byte} as a single byte value. The buffer position is incremented by
     * {@code 1}.
     */
    public final void writeByte(int value) {
        write(value);
    }

    /**
     * Writes a {@code short} as two bytes, high byte first. The buffer position is incremented by
     * {@code 2}.
     */
    public final void writeShort(int value) {
        write((value >>> 8) & 0xff);
        write(value & 0xff);
    }

    /**
     * Writes a {@code char} as two bytes, high byte first. The buffer position is incremented by
     * {@code 2}.
     */
    public final void writeChar(int value) {
        write((value >>> 8) & 0xff);
        write(value & 0xff);
    }

    /**
     * Writes an {@code int} as four bytes, high byte first. The buffer position is incremented by
     * {@code 4}.
     */
    public final void writeInt(int value) {
        write((value >>> 24) & 0xff);
        write((value >>> 16) & 0xff);
        write((value >>> 8) & 0xff);
        write(value & 0xff);
    }

    /**
     * Writes a {@code long} as eight bytes, high byte first. The buffer position is incremented by
     * {@code 8}.
     */
    public final void writeLong(long value) {
        write((int) ((value >>> 56) & 0xff));
        write((int) ((value >>> 48) & 0xff));
        write((int) ((value >>> 40) & 0xff));
        write((int) ((value >>> 32) & 0xff));
        write((int) ((value >>> 24) & 0xff));
        write((int) ((value >>> 16) & 0xff));
        write((int) ((value >>> 8) & 0xff));
        write((int) (value & 0xff));
    }

    /**
     * Converts a {@code float} value to an {@code int} using the
     * {@link Float#floatToIntBits(float)}, and then writes that {@code int} as four bytes, high
     * byte first. The buffer position is incremented by {@code 4}.
     */
    public final void writeFloat(float value) {
        writeInt(Float.floatToIntBits(value));
    }

    /**
     * Converts a {@code double} value to a {@code long} using the
     * {@link Double#doubleToLongBits(double)}, and then writes that {@code long} as eight bytes,
     * high byte first. The buffer position is incremented by {@code 8}.
     */
    public final void writeDouble(double value) {
        writeLong(Double.doubleToLongBits(value));
    }

    /**
     * Writes the lowest byte of the argument as a single byte value. The buffer position is
     * incremented by {@code 1}.
     */
    public abstract void write(int b);

    /**
     * Writes {@code len} bytes from the byte {@code array} starting at offset {@code off}. The
     * buffer position is incremented by {@code len}.
     */
    public abstract void write(byte[] array, int off, int len);

    /**
     * Reserves a buffer space. The reserved space can be used for out parameters.
     *
     * @param numberOfBytes number of bytes to reserve
     * @throws IllegalArgumentException if {@code numberOfBytes} is negative
     * @throws IndexOutOfBoundsException if the new position would exceed {@link Integer#MAX_VALUE}
     */
    public abstract void skip(int numberOfBytes);

    final int checkedEndPosition(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Negative byte count: " + count);
        }
        if (count > Integer.MAX_VALUE - pos) {
            throw new IndexOutOfBoundsException("Position " + pos + " plus " + count + " bytes exceeds the maximum capacity");
        }
        return pos + count;
    }

    /**
     * Writes a string using a modified UTF-8 encoding in a machine-independent manner.
     *
     * @throws IllegalArgumentException if the {@code string} cannot be encoded using modified UTF-8
     *             encoding.
     */
    public final void writeUTF(String string) throws IllegalArgumentException {
        int len = string.length();
        long utfLen = 0;
        int c;
        int count = 0;

        for (int i = 0; i < len; i++) {
            c = string.charAt(i);
            if ((c >= 0x0001) && (c <= 0x007F)) {
                utfLen++;
            } else if (c > 0x07FF) {
                utfLen += 3;
            } else {
                utfLen += 2;
            }
        }

        if (utfLen > MAX_LENGTH) {
            throw new IllegalArgumentException("String too long to encode, " + utfLen + " bytes");
        }
        int headerSize;
        if (utfLen > MAX_SHORT_LENGTH) {
            headerSize = Integer.BYTES;
            ensureBufferSize(headerSize, (int) utfLen);
            tempDecodingBuffer[count++] = (byte) ((LARGE_STRING_TAG | (utfLen >>> 24)) & 0xff);
            tempDecodingBuffer[count++] = (byte) ((utfLen >>> 16) & 0xFF);
        } else {
            headerSize = Short.BYTES;
            ensureBufferSize(headerSize, (int) utfLen);
        }
        tempDecodingBuffer[count++] = (byte) ((utfLen >>> 8) & 0xFF);
        tempDecodingBuffer[count++] = (byte) (utfLen & 0xFF);

        int i = 0;
        for (; i < len; i++) {
            c = string.charAt(i);
            if (!((c >= 0x0001) && (c <= 0x007F))) {
                break;
            }
            tempDecodingBuffer[count++] = (byte) c;
        }

        for (; i < len; i++) {
            c = string.charAt(i);
            if ((c >= 0x0001) && (c <= 0x007F)) {
                tempDecodingBuffer[count++] = (byte) c;
            } else if (c > 0x07FF) {
                tempDecodingBuffer[count++] = (byte) (0xE0 | ((c >> 12) & 0x0F));
                tempDecodingBuffer[count++] = (byte) (0x80 | ((c >> 6) & 0x3F));
                tempDecodingBuffer[count++] = (byte) (0x80 | (c & 0x3F));
            } else {
                tempDecodingBuffer[count++] = (byte) (0xC0 | ((c >> 6) & 0x1F));
                tempDecodingBuffer[count++] = (byte) (0x80 | (c & 0x3F));
            }
        }
        write(tempDecodingBuffer, 0, (int) (headerSize + utfLen));
    }

    /**
     * Writes a string using a modified UTF-8 encoding in a machine-independent manner, supporting
     * {@code null} values.
     *
     * @throws IllegalArgumentException if the {@code string} cannot be encoded using modified
     *             UTF-8.
     * @since 25.0
     */
    public final void writeString(String string) throws IllegalArgumentException {
        if (string != null) {
            writeBoolean(true);
            writeUTF(string);
        } else {
            writeBoolean(false);
        }
    }

    /**
     * Returns this buffer's position.
     */
    public int getPosition() {
        return pos;
    }

    /**
     * Returns this buffer's capacity, the number of bytes the buffer can hold without growing. The
     * capacity is always greater than or equal to the {@link #getPosition() position}. Writing
     * past the capacity grows the buffer, which may move its content to a new location.
     */
    public abstract int getCapacity();

    /**
     * Returns <code>true</code> if a value is a typed value writable using
     * {@link #writeTypedValue(Object)}, else <code>false</code>.
     */
    public static boolean isTypedValue(Object value) {
        if (value == null) {
            return true;
        }
        return value instanceof Object[] || value instanceof Boolean || value instanceof Byte ||
                        value instanceof Short || value instanceof Character || value instanceof Integer ||
                        value instanceof Long || value instanceof Float || value instanceof Double || value instanceof String;
    }

    /**
     * Writes the value that is represented by the given object, together with information on the
     * value's data type. Supported types are boxed Java primitive types, {@link String},
     * {@code null}, and arrays of these types.
     *
     * @throws IllegalArgumentException when the {@code value} type is not supported or the
     *             {@code value} is a string which cannot be encoded using modified UTF-8 encoding.
     * @see #isTypedValue(Object) to find out whether a value can be serialized.
     */
    public final void writeTypedValue(Object value) throws IllegalArgumentException {
        if (value instanceof Object[] arr) {
            writeByte(ARRAY);
            writeInt(arr.length);
            for (Object arrElement : arr) {
                writeTypedValue(arrElement);
            }
        } else if (value == null) {
            writeByte(NULL);
        } else if (value instanceof Boolean) {
            writeByte(BOOLEAN);
            writeBoolean((boolean) value);
        } else if (value instanceof Byte) {
            writeByte(BYTE);
            writeByte((byte) value);
        } else if (value instanceof Short) {
            writeByte(SHORT);
            writeShort((short) value);
        } else if (value instanceof Character) {
            writeByte(CHAR);
            writeChar((char) value);
        } else if (value instanceof Integer) {
            writeByte(INT);
            writeInt((int) value);
        } else if (value instanceof Long) {
            writeByte(LONG);
            writeLong((long) value);
        } else if (value instanceof Float) {
            writeByte(FLOAT);
            writeFloat((float) value);
        } else if (value instanceof Double) {
            writeByte(DOUBLE);
            writeDouble((double) value);
        } else if (value instanceof String) {
            writeByte(STRING);
            writeUTF((String) value);
        } else {
            throw new IllegalArgumentException(String.format("Unsupported type %s", value.getClass()));
        }
    }

    /**
     * Writes {@code len} bytes from the boolean {@code array} starting at offset {@code off}. The
     * value {@code true} is written as the value {@code (byte)1}, the value {@code false} is
     * written as the value {@code (byte)0}. The buffer position is incremented by {@code len}.
     */
    public final void write(boolean[] array, int off, int len) {
        ensureBufferSize(0, len);
        for (int i = 0, j = 0; i < len; i++, j++) {
            tempDecodingBuffer[j] = (byte) (array[off + i] ? 1 : 0);
        }
        write(tempDecodingBuffer, 0, len);
    }

    /**
     * Writes {@code len} shorts from the {@code array} starting at offset {@code off}. The buffer
     * position is incremented by {@code 2 * len}.
     */
    public final void write(short[] array, int off, int len) {
        int size = len * Short.BYTES;
        ensureBufferSize(0, size);
        for (int i = 0, j = 0; i < len; i++) {
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 8) & 0xff);
            tempDecodingBuffer[j++] = (byte) (array[off + i] & 0xff);
        }
        write(tempDecodingBuffer, 0, size);
    }

    /**
     * Writes {@code len} chars from the {@code array} starting at offset {@code off}. The buffer
     * position is incremented by {@code 2 * len}.
     */
    public final void write(char[] array, int off, int len) {
        int size = len * Character.BYTES;
        ensureBufferSize(0, size);
        for (int i = 0, j = 0; i < len; i++) {
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 8) & 0xff);
            tempDecodingBuffer[j++] = (byte) (array[off + i] & 0xff);
        }
        write(tempDecodingBuffer, 0, size);
    }

    /**
     * Writes {@code len} ints from the {@code array} starting at offset {@code off}. The buffer
     * position is incremented by {@code 4 * len}.
     */
    public final void write(int[] array, int off, int len) {
        int size = len * Integer.BYTES;
        ensureBufferSize(0, size);
        for (int i = 0, j = 0; i < len; i++) {
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 24) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 16) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 8) & 0xff);
            tempDecodingBuffer[j++] = (byte) (array[off + i] & 0xff);
        }
        write(tempDecodingBuffer, 0, size);
    }

    /**
     * Writes {@code len} longs from the {@code array} starting at offset {@code off}. The buffer
     * position is incremented by {@code 8 * len}.
     */
    public final void write(long[] array, int off, int len) {
        int size = len * Long.BYTES;
        ensureBufferSize(0, size);
        for (int i = 0, j = 0; i < len; i++) {
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 56) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 48) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 40) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 32) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 24) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 16) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((array[off + i] >>> 8) & 0xff);
            tempDecodingBuffer[j++] = (byte) (array[off + i] & 0xff);
        }
        write(tempDecodingBuffer, 0, size);
    }

    /**
     * Writes {@code len} floats from the {@code array} starting at offset {@code off}. Each
     * {@code float} value is converted to an {@code int} using the
     * {@link Float#floatToIntBits(float)} and written as an int. The buffer position is incremented
     * by {@code 4 * len}.
     */
    public final void write(float[] array, int off, int len) {
        int size = len * Float.BYTES;
        ensureBufferSize(0, size);
        for (int i = 0, j = 0; i < len; i++) {
            int bits = Float.floatToIntBits(array[off + i]);
            tempDecodingBuffer[j++] = (byte) ((bits >>> 24) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((bits >>> 16) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((bits >>> 8) & 0xff);
            tempDecodingBuffer[j++] = (byte) (bits & 0xff);
        }
        write(tempDecodingBuffer, 0, size);
    }

    /**
     * Writes {@code len} doubles from the {@code array} starting at offset {@code off}. Each
     * {@code double} value is converted to an {@code lang} using the
     * {@link Double#doubleToLongBits(double)} and written as a long. The buffer position is
     * incremented by {@code 8 * len}.
     */
    public final void write(double[] array, int off, int len) {
        int size = len * Double.BYTES;
        ensureBufferSize(Integer.BYTES, size);
        for (int i = 0, j = 0; i < len; i++) {
            long bits = Double.doubleToLongBits(array[off + i]);
            tempDecodingBuffer[j++] = (byte) ((bits >>> 56) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((bits >>> 48) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((bits >>> 40) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((bits >>> 32) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((bits >>> 24) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((bits >>> 16) & 0xff);
            tempDecodingBuffer[j++] = (byte) ((bits >>> 8) & 0xff);
            tempDecodingBuffer[j++] = (byte) (bits & 0xff);
        }
        write(tempDecodingBuffer, 0, size);
    }

    private void ensureBufferSize(int headerSize, int dataSize) {
        if (tempDecodingBuffer == null || tempDecodingBuffer.length < (headerSize + dataSize)) {
            tempDecodingBuffer = new byte[bufferSize(headerSize, dataSize)];
        }
    }

    /**
     * Creates a new buffer backed by a byte array.
     */
    public static ByteArrayBinaryOutput create() {
        return new ByteArrayBinaryOutput(ByteArrayBinaryOutput.INITIAL_SIZE);
    }

    /**
     * Creates a new buffer wrapping the {@code initialBuffer}. If the {@code initialBuffer}
     * capacity is not sufficient for writing the data, a new array is allocated. Always use
     * {@link ByteArrayBinaryOutput#getArray()} to obtain the marshaled data.
     */
    public static ByteArrayBinaryOutput create(byte[] initialBuffer) {
        Objects.requireNonNull(initialBuffer, "InitialBuffer must be non null.");
        return new ByteArrayBinaryOutput(initialBuffer);
    }

    /**
     * Creates a new buffer wrapping an off-heap memory segment starting at {@code address} having
     * {@code length} bytes. If the capacity of an off-heap memory segment is not sufficient for
     * writing the data, a new off-heap memory is allocated. Always use
     * {@link CCharPointerBinaryOutput#getAddress()} to obtain the marshaled data.
     *
     * @param address the off-heap memory address
     * @param length the off-heap memory size
     * @param dynamicallyAllocated {@code true} if the memory was dynamically allocated and should
     *            be freed when the buffer is closed; {@code false} for the stack allocated memory.
     */
    public static CCharPointerBinaryOutput create(CCharPointer address, int length, boolean dynamicallyAllocated) {
        return new CCharPointerBinaryOutput(address, length, dynamicallyAllocated);
    }

    /**
     * Creates an output with a newly allocated backing segment. The output uses the same allocator
     * if it needs more space.
     *
     * @param allocator the allocator for the initial segment and any larger replacements
     * @param initialSize the initial capacity in bytes, which must be nonnegative
     * @return an empty segment-backed output
     */
    public static MemorySegmentBinaryOutput create(SegmentAllocator allocator, int initialSize) {
        return new MemorySegmentBinaryOutput(allocator, initialSize);
    }

    /**
     * Creates an output that writes into existing memory starting at offset zero. No allocation is
     * needed while the data fits in the initial segment.
     *
     * @param allocator the allocator to use when the output outgrows its backing segment
     * @param initialSegment the caller's writable segment, at most {@link Integer#MAX_VALUE} bytes
     * @return an empty output initially backed by {@code initialSegment}
     */
    public static MemorySegmentBinaryOutput create(SegmentAllocator allocator, MemorySegment initialSegment) {
        return new MemorySegmentBinaryOutput(allocator, initialSegment);
    }

    /**
     * Creates an output that writes into existing memory starting at offset zero. The first write
     * or skip that requires more space obtains an allocator from the supplier on the calling
     * thread. Subsequent allocations reuse that allocator.
     *
     * @param allocatorSupplier supplies a non-null allocator whose resources the caller manages
     * @param initialSegment the caller's writable segment, at most {@link Integer#MAX_VALUE} bytes
     * @return an empty output initially backed by {@code initialSegment}
     * @see MemorySegmentBinaryOutput#getAllocator()
     */
    public static MemorySegmentBinaryOutput create(Supplier<SegmentAllocator> allocatorSupplier, MemorySegment initialSegment) {
        return new MemorySegmentBinaryOutput(allocatorSupplier, initialSegment);
    }

    /**
     * Creates a {@link BinaryOutput} by consuming the internal storage of {@code binaryInput}.
     * After this call, {@code binaryInput} is in a moved-from state and must not be used further.
     * The returned {@link BinaryOutput} type corresponds to the type of {@code binaryInput}. If
     * {@code binaryInput} is byte array-based, a {@link ByteArrayBinaryOutput} will be created. If
     * {@code binaryInput} is backed by a C pointer, a {@link CCharPointerBinaryOutput} will be created.
     *
     * @throws IllegalArgumentException if the input is not backed by a byte array or a C pointer
     */
    public static BinaryOutput claimBuffer(BinaryInput binaryInput) {
        if (binaryInput instanceof BinaryInput.ByteArrayBinaryInput arrayInput) {
            return create(arrayInput.getArray());
        } else if (binaryInput instanceof BinaryInput.CCharPointerInput pointerInput) {
            return create(pointerInput.getAddress(), pointerInput.length, false);
        } else {
            throw new IllegalArgumentException("Unsupported binaryInput " + binaryInput);
        }
    }

    static int bufferSize(int headerSize, int dataSize) {
        return headerSize + (dataSize <= MAX_SHORT_LENGTH ? dataSize << 1 : dataSize);
    }

    /**
     * A {@link BinaryOutput} backed by a byte array.
     */
    public static final class ByteArrayBinaryOutput extends BinaryOutput {

        private static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;
        static final int INITIAL_SIZE = 32;

        private byte[] buffer;

        private ByteArrayBinaryOutput(int size) {
            buffer = new byte[size];
        }

        private ByteArrayBinaryOutput(byte[] initialBuffer) {
            buffer = initialBuffer;
        }

        @Override
        public int getCapacity() {
            return buffer.length;
        }

        @Override
        public void write(int b) {
            if (pos >= buffer.length) {
                ensureCapacity(checkedEndPosition(1));
            }
            buffer[pos] = (byte) b;
            pos++;
        }

        @Override
        public void write(byte[] b, int off, int len) {
            int end = checkedEndPosition(len);
            ensureCapacity(end);
            System.arraycopy(b, off, buffer, pos, len);
            pos = end;
        }

        @Override
        public void skip(int numberOfBytes) {
            int end = checkedEndPosition(numberOfBytes);
            ensureCapacity(end);
            pos = end;
        }

        /**
         * Returns the byte array containing the marshalled data.
         */
        public byte[] getArray() {
            return buffer;
        }

        private void ensureCapacity(int neededCapacity) {
            if (neededCapacity - buffer.length > 0) {
                int newCapacity = buffer.length << 1;
                if (newCapacity - neededCapacity < 0) {
                    newCapacity = neededCapacity;
                }
                if (newCapacity - MAX_ARRAY_SIZE > 0) {
                    throw new OutOfMemoryError();
                }
                buffer = Arrays.copyOf(buffer, newCapacity);
            }
        }

        /**
         * Creates a new buffer backed by a byte array. The buffer initial size is
         * {@code initialSize}.
         */
        public static ByteArrayBinaryOutput create(int initialSize) {
            return new ByteArrayBinaryOutput(initialSize);
        }
    }

    /**
     * A {@link BinaryOutput} backed by an off-heap memory.
     */
    public static final class CCharPointerBinaryOutput extends BinaryOutput implements Closeable {

        /**
         * Represents the point at which the average cost of a JNI call exceeds the expense of an
         * element by element copy. See {@code java.nio.Bits#JNI_COPY_FROM_ARRAY_THRESHOLD}.
         */
        private static final int BYTEBUFFER_COPY_FROM_ARRAY_THRESHOLD = 6;

        private CCharPointer address;
        private int length;
        private boolean unmanaged;
        /**
         * ByteBuffer view of this {@link CCharPointerBinaryOutput} direct memory. The ByteBuffer is
         * used for bulk data transfers, where the bulk ByteBuffer operations outperform element by
         * element copying by an order of magnitude.
         */
        private ByteBuffer byteBufferView;

        private CCharPointerBinaryOutput(CCharPointer address, int length, boolean unmanaged) {
            this.address = address;
            this.length = length;
            this.unmanaged = unmanaged;
        }

        @Override
        public int getCapacity() {
            checkClosed();
            return length;
        }

        @Override
        public int getPosition() {
            checkClosed();
            return super.getPosition();
        }

        /**
         * Returns an address of an off-heap memory segment containing the marshalled data.
         */
        public CCharPointer getAddress() {
            checkClosed();
            return address;
        }

        @Override
        public void write(int b) {
            checkClosed();
            if (pos >= length) {
                ensureCapacity(checkedEndPosition(1));
            }
            address.write(pos, (byte) b);
            pos++;
        }

        @Override
        public void write(byte[] b, int off, int len) {
            checkClosed();
            if ((off | len | b.length) < 0 || b.length - off < len) {
                throw new IndexOutOfBoundsException("offset: " + off + ", length: " + len + ", array length: " + b.length);
            }
            int end = checkedEndPosition(len);
            ensureCapacity(end);
            if (len > BYTEBUFFER_COPY_FROM_ARRAY_THRESHOLD) {
                if (byteBufferView == null) {
                    byteBufferView = CTypeConversion.asByteBuffer(address, length);
                }
                byteBufferView.position(pos);
                byteBufferView.put(b, off, len);
            } else {
                for (int i = 0; i < len; i++) {
                    address.write(pos + i, b[off + i]);
                }
            }
            pos = end;
        }

        /**
         * {@inheritDoc}
         *
         * @throws IllegalStateException if the buffer is closed
         */
        @Override
        public void skip(int numberOfBytes) {
            checkClosed();
            int end = checkedEndPosition(numberOfBytes);
            ensureCapacity(end);
            pos = end;
        }

        /**
         * Closes the buffer and frees off-heap allocated resources.
         */
        @Override
        public void close() {
            if (unmanaged) {
                UnmanagedMemory.free(address);
                byteBufferView = null;
                address = WordFactory.nullPointer();
                length = 0;
                unmanaged = false;
                pos = Integer.MIN_VALUE;
            }
        }

        private void checkClosed() {
            if (pos == Integer.MIN_VALUE) {
                throw new IllegalStateException("Already closed");
            }
        }

        private void ensureCapacity(int neededCapacity) {
            if (neededCapacity - length > 0) {
                byteBufferView = null;
                int newCapacity = length << 1;
                if (newCapacity - neededCapacity < 0) {
                    newCapacity = neededCapacity;
                }
                if (newCapacity - Integer.MAX_VALUE > 0) {
                    throw new OutOfMemoryError();
                }
                if (unmanaged) {
                    address = UnmanagedMemory.realloc(address, WordFactory.unsigned(newCapacity));
                } else {
                    CCharPointer newAddress = UnmanagedMemory.malloc(newCapacity);
                    memcpy(newAddress, address, pos);
                    address = newAddress;
                }
                length = newCapacity;
                unmanaged = true;
            }
        }

        private static void memcpy(CCharPointer dst, CCharPointer src, int len) {
            for (int i = 0; i < len; i++) {
                dst.write(i, src.read(i));
            }
        }

        /**
         * Creates a new buffer backed by an off-heap memory segment. The buffer initial size is
         * {@code initialSize}.
         */
        public static CCharPointerBinaryOutput create(int initialSize) {
            return new CCharPointerBinaryOutput(UnmanagedMemory.malloc(initialSize), initialSize, true);
        }
    }

    /**
     * Writes directly to a memory segment. When the output needs more space, it copies the written
     * prefix into a larger segment and continues writing there. Use {@link #getMemorySegment()}
     * after marshalling to obtain the complete result.
     * <p>
     * The output neither releases segments nor closes the allocator. The caller manages their
     * lifetimes, for example by using an arena scoped to the foreign call.
     */
    public static final class MemorySegmentBinaryOutput extends BinaryOutput {

        private final Supplier<SegmentAllocator> allocatorSupplier;
        private SegmentAllocator allocator;
        private int length;
        private MemorySegment segment;

        private MemorySegmentBinaryOutput(SegmentAllocator allocator, int initialSize) {
            this.allocatorSupplier = null;
            this.allocator = Objects.requireNonNull(allocator, "Allocator must not be null");
            this.length = initialSize;
            this.segment = allocator.allocate(initialSize);
        }

        private MemorySegmentBinaryOutput(SegmentAllocator allocator, MemorySegment segment) {
            this.allocatorSupplier = null;
            this.allocator = Objects.requireNonNull(allocator, "Allocator must not be null");
            this.length = (int) segment.byteSize();
            this.segment = segment;
        }

        private MemorySegmentBinaryOutput(Supplier<SegmentAllocator> allocatorSupplier, MemorySegment segment) {
            this.allocatorSupplier = Objects.requireNonNull(allocatorSupplier, "AllocatorSupplier must not be null");
            this.length = (int) segment.byteSize();
            this.segment = segment;
        }

        @Override
        public int getCapacity() {
            return length;
        }

        /**
         * Returns a view of the written prefix without copying it. Its size is fixed at the current
         * {@linkplain #getPosition() position}. If the output grows, an earlier view still refers
         * to the previous backing segment.
         *
         * @return the written prefix of the current segment
         */
        public MemorySegment getMemorySegment() {
            return segment.asSlice(0, pos);
        }

        /**
         * Returns the allocator without invoking the supplier.
         *
         * @return the allocator passed to the factory or obtained from the supplier, or {@code null}
         *         if the output has not yet obtained an allocator from the supplier
         */
        public SegmentAllocator getAllocator() {
            return allocator;
        }

        @Override
        public void write(int b) {
            if (pos >= length) {
                ensureCapacity(checkedEndPosition(1));
            }
            segment.set(ValueLayout.JAVA_BYTE, pos, (byte) b);
            pos++;
        }

        @Override
        public void write(byte[] b, int off, int len) {
            if ((off | len | b.length) < 0 || b.length - off < len) {
                throw new IndexOutOfBoundsException("offset: " + off + ", length: " + len + ", array length: " + b.length);
            }
            int end = checkedEndPosition(len);
            ensureCapacity(end);
            MemorySegment.copy(b, off, segment, ValueLayout.JAVA_BYTE, pos, len);
            pos = end;
        }

        @Override
        public void skip(int numberOfBytes) {
            int end = checkedEndPosition(numberOfBytes);
            ensureCapacity(end);
            pos = end;
        }

        private void ensureCapacity(int neededCapacity) {
            if (neededCapacity - length > 0) {
                int newCapacity = length << 1;
                if (newCapacity - neededCapacity < 0) {
                    newCapacity = neededCapacity;
                }
                if (allocator == null) {
                    allocator = allocatorSupplier.get();
                }
                MemorySegment newSegment = allocator.allocate(newCapacity);
                MemorySegment.copy(segment, 0, newSegment, 0, pos);
                segment = newSegment;
                length = newCapacity;
            }
        }
    }
}
