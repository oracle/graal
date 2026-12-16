/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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

package com.oracle.truffle.api.memory;

import java.util.Objects;

/**
 * Proxies another {@link ByteArraySupport} implementation, adding bounds checking to all accesses.
 * <p>
 * A successful bounds check reads {@code buffer.length}. Passing the buffer through
 * {@link Objects#requireNonNull(Object)} makes this fact explicit during partial evaluation, so
 * Unsafe accesses need no off-heap path for a null base. Keep it after the bounds check because
 * a negative offset must fail before the buffer is dereferenced.
 */
final class CheckedByteArraySupport extends ByteArraySupport {
    final ByteArraySupport access;

    /**
     * @param access proxied {@link ByteArraySupport}
     */
    CheckedByteArraySupport(ByteArraySupport access) {
        this.access = access;
    }

    private byte[] checkBounds(byte[] buffer, int startByteOffset, int length) {
        if (!inBounds(buffer, startByteOffset, length)) {
            throw new ByteArrayOutOfBoundsException();
        }
        return Objects.requireNonNull(buffer);
    }

    private byte[] checkBounds(byte[] buffer, long startByteOffset, long length) {
        if (!inBounds(buffer, startByteOffset, length)) {
            throw new ByteArrayOutOfBoundsException();
        }
        return Objects.requireNonNull(buffer);
    }

    @Override
    public byte getByte(byte[] buffer, int byteOffset) throws IndexOutOfBoundsException {
        return access.getByte(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset);
    }

    @Override
    public byte getByte(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getByte(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset);
    }

    @Override
    public void putByte(byte[] buffer, int byteOffset, byte value) throws IndexOutOfBoundsException {
        access.putByte(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset, value);
    }

    @Override
    public void putByte(byte[] buffer, long byteOffset, byte value) throws IndexOutOfBoundsException {
        access.putByte(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset, value);
    }

    @Override
    public short getShort(byte[] buffer, int byteOffset) throws IndexOutOfBoundsException {
        return access.getShort(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset);
    }

    @Override
    public short getShort(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getShort(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset);
    }

    @Override
    public void putShort(byte[] buffer, int byteOffset, short value) throws IndexOutOfBoundsException {
        access.putShort(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset, value);
    }

    @Override
    public void putShort(byte[] buffer, long byteOffset, short value) throws IndexOutOfBoundsException {
        access.putShort(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset, value);
    }

    @Override
    public int getInt(byte[] buffer, int byteOffset) throws IndexOutOfBoundsException {
        return access.getInt(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset);
    }

    @Override
    public int getInt(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getInt(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset);
    }

    @Override
    public void putInt(byte[] buffer, int byteOffset, int value) throws IndexOutOfBoundsException {
        access.putInt(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset, value);
    }

    @Override
    public void putInt(byte[] buffer, long byteOffset, int value) throws IndexOutOfBoundsException {
        access.putInt(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset, value);
    }

    @Override
    public long getLong(byte[] buffer, int byteOffset) throws IndexOutOfBoundsException {
        return access.getLong(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset);
    }

    @Override
    public long getLong(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getLong(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset);
    }

    @Override
    public void putLong(byte[] buffer, int byteOffset, long value) throws IndexOutOfBoundsException {
        access.putLong(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset, value);
    }

    @Override
    public void putLong(byte[] buffer, long byteOffset, long value) throws IndexOutOfBoundsException {
        access.putLong(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset, value);
    }

    @Override
    public float getFloat(byte[] buffer, int byteOffset) throws IndexOutOfBoundsException {
        return access.getFloat(checkBounds(buffer, byteOffset, Float.BYTES), byteOffset);
    }

    @Override
    public float getFloat(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getFloat(checkBounds(buffer, byteOffset, Float.BYTES), byteOffset);
    }

    @Override
    public void putFloat(byte[] buffer, int byteOffset, float value) throws IndexOutOfBoundsException {
        access.putFloat(checkBounds(buffer, byteOffset, Float.BYTES), byteOffset, value);
    }

    @Override
    public void putFloat(byte[] buffer, long byteOffset, float value) throws IndexOutOfBoundsException {
        access.putFloat(checkBounds(buffer, byteOffset, Float.BYTES), byteOffset, value);
    }

    @Override
    public double getDouble(byte[] buffer, int byteOffset) throws IndexOutOfBoundsException {
        return access.getDouble(checkBounds(buffer, byteOffset, Double.BYTES), byteOffset);
    }

    @Override
    public double getDouble(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getDouble(checkBounds(buffer, byteOffset, Double.BYTES), byteOffset);
    }

    @Override
    public void putDouble(byte[] buffer, int byteOffset, double value) throws IndexOutOfBoundsException {
        access.putDouble(checkBounds(buffer, byteOffset, Double.BYTES), byteOffset, value);
    }

    @Override
    public void putDouble(byte[] buffer, long byteOffset, double value) throws IndexOutOfBoundsException {
        access.putDouble(checkBounds(buffer, byteOffset, Double.BYTES), byteOffset, value);
    }

    @Override
    public short getShortUnaligned(byte[] buffer, int byteOffset) throws IndexOutOfBoundsException {
        return access.getShortUnaligned(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset);
    }

    @Override
    public short getShortUnaligned(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getShortUnaligned(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset);
    }

    @Override
    public int getIntUnaligned(byte[] buffer, int byteOffset) throws IndexOutOfBoundsException {
        return access.getIntUnaligned(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset);
    }

    @Override
    public int getIntUnaligned(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getIntUnaligned(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset);
    }

    @Override
    public long getLongUnaligned(byte[] buffer, int byteOffset) throws IndexOutOfBoundsException {
        return access.getLongUnaligned(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset);
    }

    @Override
    public long getLongUnaligned(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getLongUnaligned(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset);
    }

    @Override
    public byte getByteVolatile(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getByteVolatile(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset);
    }

    @Override
    public void putByteVolatile(byte[] buffer, long byteOffset, byte value) throws IndexOutOfBoundsException {
        access.putByteVolatile(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset, value);
    }

    @Override
    public short getShortVolatile(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getShortVolatile(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset);
    }

    @Override
    public void putShortVolatile(byte[] buffer, long byteOffset, short value) throws IndexOutOfBoundsException {
        access.putShortVolatile(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset, value);
    }

    @Override
    public int getIntVolatile(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getIntVolatile(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset);
    }

    @Override
    public void putIntVolatile(byte[] buffer, long byteOffset, int value) throws IndexOutOfBoundsException {
        access.putIntVolatile(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset, value);
    }

    @Override
    public long getLongVolatile(byte[] buffer, long byteOffset) throws IndexOutOfBoundsException {
        return access.getLongVolatile(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset);
    }

    @Override
    public void putLongVolatile(byte[] buffer, long byteOffset, long value) throws IndexOutOfBoundsException {
        access.putLongVolatile(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset, value);
    }

    @Override
    public byte getAndAddByte(byte[] buffer, long byteOffset, byte delta) throws IndexOutOfBoundsException {
        return access.getAndAddByte(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset, delta);
    }

    @Override
    public short getAndAddShort(byte[] buffer, long byteOffset, short delta) throws IndexOutOfBoundsException {
        return access.getAndAddShort(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset, delta);
    }

    @Override
    public int getAndAddInt(byte[] buffer, long byteOffset, int delta) throws IndexOutOfBoundsException {
        return access.getAndAddInt(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset, delta);
    }

    @Override
    public long getAndAddLong(byte[] buffer, long byteOffset, long delta) throws IndexOutOfBoundsException {
        return access.getAndAddLong(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset, delta);
    }

    @Override
    public byte getAndBitwiseAndByte(byte[] buffer, long byteOffset, byte mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseAndByte(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset, mask);
    }

    @Override
    public short getAndBitwiseAndShort(byte[] buffer, long byteOffset, short mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseAndShort(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset, mask);
    }

    @Override
    public int getAndBitwiseAndInt(byte[] buffer, long byteOffset, int mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseAndInt(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset, mask);
    }

    @Override
    public long getAndBitwiseAndLong(byte[] buffer, long byteOffset, long mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseAndLong(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset, mask);
    }

    @Override
    public byte getAndBitwiseOrByte(byte[] buffer, long byteOffset, byte mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseOrByte(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset, mask);
    }

    @Override
    public short getAndBitwiseOrShort(byte[] buffer, long byteOffset, short mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseOrShort(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset, mask);
    }

    @Override
    public int getAndBitwiseOrInt(byte[] buffer, long byteOffset, int mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseOrInt(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset, mask);
    }

    @Override
    public long getAndBitwiseOrLong(byte[] buffer, long byteOffset, long mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseOrLong(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset, mask);
    }

    @Override
    public byte getAndBitwiseXorByte(byte[] buffer, long byteOffset, byte mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseXorByte(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset, mask);
    }

    @Override
    public short getAndBitwiseXorShort(byte[] buffer, long byteOffset, short mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseXorShort(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset, mask);
    }

    @Override
    public int getAndBitwiseXorInt(byte[] buffer, long byteOffset, int mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseXorInt(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset, mask);
    }

    @Override
    public long getAndBitwiseXorLong(byte[] buffer, long byteOffset, long mask) throws IndexOutOfBoundsException {
        return access.getAndBitwiseXorLong(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset, mask);
    }

    @Override
    public byte getAndSetByte(byte[] buffer, long byteOffset, byte newValue) throws IndexOutOfBoundsException {
        return access.getAndSetByte(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset, newValue);
    }

    @Override
    public short getAndSetShort(byte[] buffer, long byteOffset, short newValue) throws IndexOutOfBoundsException {
        return access.getAndSetShort(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset, newValue);
    }

    @Override
    public int getAndSetInt(byte[] buffer, long byteOffset, int newValue) throws IndexOutOfBoundsException {
        return access.getAndSetInt(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset, newValue);
    }

    @Override
    public long getAndSetLong(byte[] buffer, long byteOffset, long newValue) throws IndexOutOfBoundsException {
        return access.getAndSetLong(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset, newValue);
    }

    @Override
    public byte compareAndExchangeByte(byte[] buffer, long byteOffset, byte expected, byte x) throws IndexOutOfBoundsException {
        return access.compareAndExchangeByte(checkBounds(buffer, byteOffset, Byte.BYTES), byteOffset, expected, x);
    }

    @Override
    public short compareAndExchangeShort(byte[] buffer, long byteOffset, short expected, short x) throws IndexOutOfBoundsException {
        return access.compareAndExchangeShort(checkBounds(buffer, byteOffset, Short.BYTES), byteOffset, expected, x);
    }

    @Override
    public int compareAndExchangeInt(byte[] buffer, long byteOffset, int expected, int x) throws IndexOutOfBoundsException {
        return access.compareAndExchangeInt(checkBounds(buffer, byteOffset, Integer.BYTES), byteOffset, expected, x);
    }

    @Override
    public long compareAndExchangeLong(byte[] buffer, long byteOffset, long expected, long x) throws IndexOutOfBoundsException {
        return access.compareAndExchangeLong(checkBounds(buffer, byteOffset, Long.BYTES), byteOffset, expected, x);
    }
}
