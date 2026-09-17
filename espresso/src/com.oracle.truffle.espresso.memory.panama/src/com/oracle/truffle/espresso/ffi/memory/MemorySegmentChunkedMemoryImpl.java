/*
 * Copyright (c) 2018, 2020, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.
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
package com.oracle.truffle.espresso.ffi.memory;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.espresso.meta.EspressoError;

/**
 * An implementation of a chunked native memory where every chunk holds a {@link MemoryChunk}.
 */
public class MemorySegmentChunkedMemoryImpl extends ChunkedNativeMemory<MemorySegmentChunkedMemoryImpl.MemoryChunk> {

    /**
     * A backing memory segment and its arena.
     *
     * @param memorySegment    the backing memory segment
     * @param arena            the arena to close when freeing this chunk
     * @see ChunkedNativeMemory#registerMemoryMap(HostMemoryMap)
     */
    public record MemoryChunk(MemorySegment memorySegment, Arena arena) {
    }

    private static final VarHandle VH_JAVA_BOOLEAN = ValueLayout.JAVA_BOOLEAN.varHandle();
    private static final VarHandle VH_JAVA_BYTE = ValueLayout.JAVA_BYTE.varHandle();
    private static final VarHandle VH_JAVA_CHAR = ValueLayout.JAVA_CHAR.varHandle();
    private static final VarHandle VH_JAVA_SHORT = ValueLayout.JAVA_SHORT.varHandle();
    private static final VarHandle VH_JAVA_INT = ValueLayout.JAVA_INT.varHandle();
    private static final VarHandle VH_JAVA_FLOAT = ValueLayout.JAVA_FLOAT.varHandle();
    private static final VarHandle VH_JAVA_DOUBLE = ValueLayout.JAVA_DOUBLE.varHandle();
    private static final VarHandle VH_JAVA_LONG = ValueLayout.JAVA_LONG.varHandle();

    protected MemorySegmentChunkedMemoryImpl() {
    }

    @Override
    @TruffleBoundary
    protected MemoryChunk allocateChunk(long bytes) throws MemoryAllocationException {
        // At least 8 bytes to ensure aligned accesses work.
        try {
            Arena arena = Arena.ofShared();
            MemorySegment segment = arena.allocate(bytes, BASE_ADDRESS_ALIGNMENT);
            return new MemoryChunk(segment, arena);
        } catch (IllegalArgumentException e) {
            // We should not reach here as we control the arguments.
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw EspressoError.shouldNotReachHere(e);
        } catch (OutOfMemoryError e) {
            throw new MemoryAllocationException(e);
        } catch (Exception e) {
            // allocation failed for some system reason
            throw new MemoryAllocationException(e);
        }
    }

    @Override
    @TruffleBoundary
    protected void freeChunk(MemoryChunk chunk) {
        // we should only free chunks that we own
        assert chunk.arena() != null;
        // closing the arena frees the memory segment
        chunk.arena().close();
    }

    @Override
    protected long getChunkSize(MemoryChunk chunk) {
        return chunk.memorySegment().byteSize();
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public void putByteImpl(MemoryChunk chunk, long offset, byte value, MemoryAccessMode accessMode) {
        MemorySegment seg = chunk.memorySegment();
        switch (accessMode) {
            case MemoryAccessMode.PLAIN -> VH_JAVA_BYTE.set(seg, offset, value);
            case MemoryAccessMode.OPAQUE -> VH_JAVA_BYTE.setOpaque(seg, offset, value);
            case MemoryAccessMode.RELEASE_ACQUIRE -> VH_JAVA_BYTE.setRelease(seg, offset, value);
            case MemoryAccessMode.VOLATILE -> VH_JAVA_BYTE.setVolatile(seg, offset, value);
        }
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public void putShortImpl(MemoryChunk chunk, long offset, short value, MemoryAccessMode accessMode) {
        MemorySegment seg = chunk.memorySegment();
        switch (accessMode) {
            case MemoryAccessMode.PLAIN -> VH_JAVA_SHORT.set(seg, offset, value);
            case MemoryAccessMode.OPAQUE -> VH_JAVA_SHORT.setOpaque(seg, offset, value);
            case MemoryAccessMode.RELEASE_ACQUIRE -> VH_JAVA_SHORT.setRelease(seg, offset, value);
            case MemoryAccessMode.VOLATILE -> VH_JAVA_SHORT.setVolatile(seg, offset, value);
        }
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public void putIntImpl(MemoryChunk chunk, long offset, int value, MemoryAccessMode accessMode) {
        MemorySegment seg = chunk.memorySegment();
        switch (accessMode) {
            case MemoryAccessMode.PLAIN -> VH_JAVA_INT.set(seg, offset, value);
            case MemoryAccessMode.OPAQUE -> VH_JAVA_INT.setOpaque(seg, offset, value);
            case MemoryAccessMode.RELEASE_ACQUIRE -> VH_JAVA_INT.setRelease(seg, offset, value);
            case MemoryAccessMode.VOLATILE -> VH_JAVA_INT.setVolatile(seg, offset, value);
        }
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public void putLongImpl(MemoryChunk chunk, long offset, long value, MemoryAccessMode accessMode) {
        MemorySegment seg = chunk.memorySegment();
        switch (accessMode) {
            case MemoryAccessMode.PLAIN -> VH_JAVA_LONG.set(seg, offset, value);
            case MemoryAccessMode.OPAQUE -> VH_JAVA_LONG.setOpaque(seg, offset, value);
            case MemoryAccessMode.RELEASE_ACQUIRE -> VH_JAVA_LONG.setRelease(seg, offset, value);
            case MemoryAccessMode.VOLATILE -> VH_JAVA_LONG.setVolatile(seg, offset, value);
        }
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public byte getByteImpl(MemoryChunk chunk, long offset, MemoryAccessMode accessMode) {
        MemorySegment seg = chunk.memorySegment();
        return switch (accessMode) {
            case MemoryAccessMode.PLAIN -> (byte) VH_JAVA_BYTE.get(seg, offset);
            case MemoryAccessMode.OPAQUE -> (byte) VH_JAVA_BYTE.getOpaque(seg, offset);
            case MemoryAccessMode.RELEASE_ACQUIRE -> (byte) VH_JAVA_BYTE.getAcquire(seg, offset);
            case MemoryAccessMode.VOLATILE -> (byte) VH_JAVA_BYTE.getVolatile(seg, offset);
        };
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public short getShortImpl(MemoryChunk chunk, long offset, MemoryAccessMode accessMode) {
        MemorySegment seg = chunk.memorySegment();
        return switch (accessMode) {
            case MemoryAccessMode.PLAIN -> (short) VH_JAVA_SHORT.get(seg, offset);
            case MemoryAccessMode.OPAQUE -> (short) VH_JAVA_SHORT.getOpaque(seg, offset);
            case MemoryAccessMode.RELEASE_ACQUIRE -> (short) VH_JAVA_SHORT.getAcquire(seg, offset);
            case MemoryAccessMode.VOLATILE -> (short) VH_JAVA_SHORT.getVolatile(seg, offset);
        };
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public int getIntImpl(MemoryChunk chunk, long offset, MemoryAccessMode accessMode) {
        MemorySegment seg = chunk.memorySegment();
        return switch (accessMode) {
            case MemoryAccessMode.PLAIN -> (int) VH_JAVA_INT.get(seg, offset);
            case MemoryAccessMode.OPAQUE -> (int) VH_JAVA_INT.getOpaque(seg, offset);
            case MemoryAccessMode.RELEASE_ACQUIRE -> (int) VH_JAVA_INT.getAcquire(seg, offset);
            case MemoryAccessMode.VOLATILE -> (int) VH_JAVA_INT.getVolatile(seg, offset);
        };
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public long getLongImpl(MemoryChunk chunk, long offset, MemoryAccessMode accessMode) {
        MemorySegment seg = chunk.memorySegment();
        return switch (accessMode) {
            case MemoryAccessMode.PLAIN -> (long) VH_JAVA_LONG.get(seg, offset);
            case MemoryAccessMode.OPAQUE -> (long) VH_JAVA_LONG.getOpaque(seg, offset);
            case MemoryAccessMode.RELEASE_ACQUIRE -> (long) VH_JAVA_LONG.getAcquire(seg, offset);
            case MemoryAccessMode.VOLATILE -> (long) VH_JAVA_LONG.getVolatile(seg, offset);
        };
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public boolean compareAndSetIntImpl(MemoryChunk chunk, long offset, int expected, int newValue) {
        return VH_JAVA_INT.compareAndSet(chunk.memorySegment(), offset, expected, newValue);
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public boolean compareAndSetLongImpl(MemoryChunk chunk, long offset, long expected, long newValue) {
        return VH_JAVA_LONG.compareAndSet(chunk.memorySegment(), offset, expected, newValue);
    }

    @Override
    public void setMemoryImpl(MemoryChunk chunk, long offset, long bytes, byte value) {
        chunk.memorySegment().asSlice(offset, bytes).fill(value);
    }

    @Override
    public void copyMemoryImpl(MemoryChunk fromChunk, long fromOffset, MemoryChunk toChunk, long toOffset, long byteSize) {
        MemorySegment.copy(fromChunk.memorySegment(), fromOffset, toChunk.memorySegment(), toOffset, byteSize);
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public void writeMemoryImpl(MemoryChunk chunk, long offset, byte[] buf) {
        MemorySegment.copy(buf, 0, chunk.memorySegment(), ValueLayout.JAVA_BYTE, offset, buf.length);
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public void readMemoryImpl(MemoryChunk chunk, long offset, byte[] buf) {
        MemorySegment.copy(chunk.memorySegment(), ValueLayout.JAVA_BYTE, offset, buf, 0, buf.length);
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public ByteBuffer wrapChunk(MemoryChunk chunk, long offset, int bytes) {
        return chunk.memorySegment().asSlice(offset, bytes).asByteBuffer();
    }

    @Override
    public MemoryChunk mappedMemoryAsChunk(HostMemoryMap map) {
        MemorySegment seg = map.asHostMapView(MemorySegment.class);
        // arena is null as we don't own the segment
        return new MemoryChunk(seg, null);
    }

    // region overwrites for default methods in NativeMemory

    @Override
    @TruffleBoundary(allowInlining = true)
    public void putBoolean(long address, boolean value, MemoryAccessMode accessMode) throws IllegalMemoryAccessException {
        MemoryChunk chunk = getChunk(address);
        MemorySegment seg = chunk.memorySegment();
        long chunkOffset = getChunkOffset(address);
        validateAccess(seg.byteSize(), chunkOffset, 1);
        switch (accessMode) {
            case MemoryAccessMode.PLAIN -> VH_JAVA_BOOLEAN.set(seg, chunkOffset, value);
            case MemoryAccessMode.OPAQUE -> VH_JAVA_BOOLEAN.setOpaque(seg, chunkOffset, value);
            case MemoryAccessMode.RELEASE_ACQUIRE -> VH_JAVA_BOOLEAN.setRelease(seg, chunkOffset, value);
            case MemoryAccessMode.VOLATILE -> VH_JAVA_BOOLEAN.setVolatile(seg, chunkOffset, value);
        }
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public void putChar(long address, char value, MemoryAccessMode accessMode) throws IllegalMemoryAccessException {
        MemoryChunk chunk = getChunk(address);
        MemorySegment seg = chunk.memorySegment();
        long chunkOffset = getChunkOffset(address);
        validateAccess(seg.byteSize(), chunkOffset, Character.BYTES);
        switch (accessMode) {
            case MemoryAccessMode.PLAIN -> VH_JAVA_CHAR.set(seg, chunkOffset, value);
            case MemoryAccessMode.OPAQUE -> VH_JAVA_CHAR.setOpaque(seg, chunkOffset, value);
            case MemoryAccessMode.RELEASE_ACQUIRE -> VH_JAVA_CHAR.setRelease(seg, chunkOffset, value);
            case MemoryAccessMode.VOLATILE -> VH_JAVA_CHAR.setVolatile(seg, chunkOffset, value);
        }
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public void putFloat(long address, float value, MemoryAccessMode accessMode) throws IllegalMemoryAccessException {
        MemoryChunk chunk = getChunk(address);
        MemorySegment seg = chunk.memorySegment();
        long chunkOffset = getChunkOffset(address);
        validateAccess(seg.byteSize(), chunkOffset, Float.BYTES);
        switch (accessMode) {
            case MemoryAccessMode.PLAIN -> VH_JAVA_FLOAT.set(seg, chunkOffset, value);
            case MemoryAccessMode.OPAQUE -> VH_JAVA_FLOAT.setOpaque(seg, chunkOffset, value);
            case MemoryAccessMode.RELEASE_ACQUIRE -> VH_JAVA_FLOAT.setRelease(seg, chunkOffset, value);
            case MemoryAccessMode.VOLATILE -> VH_JAVA_FLOAT.setVolatile(seg, chunkOffset, value);
        }
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public void putDouble(long address, double value, MemoryAccessMode accessMode) throws IllegalMemoryAccessException {
        MemoryChunk chunk = getChunk(address);
        MemorySegment seg = chunk.memorySegment();
        long chunkOffset = getChunkOffset(address);
        validateAccess(seg.byteSize(), chunkOffset, Double.BYTES);
        switch (accessMode) {
            case MemoryAccessMode.PLAIN -> VH_JAVA_DOUBLE.set(seg, chunkOffset, value);
            case MemoryAccessMode.OPAQUE -> VH_JAVA_DOUBLE.setOpaque(seg, chunkOffset, value);
            case MemoryAccessMode.RELEASE_ACQUIRE -> VH_JAVA_DOUBLE.setRelease(seg, chunkOffset, value);
            case MemoryAccessMode.VOLATILE -> VH_JAVA_DOUBLE.setVolatile(seg, chunkOffset, value);
        }
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public boolean getBoolean(long address, MemoryAccessMode accessMode) throws IllegalMemoryAccessException {
        MemoryChunk chunk = getChunk(address);
        MemorySegment seg = chunk.memorySegment();
        long chunkOffset = getChunkOffset(address);
        validateAccess(seg.byteSize(), chunkOffset, 1);
        return switch (accessMode) {
            case MemoryAccessMode.PLAIN -> (boolean) VH_JAVA_BOOLEAN.get(seg, chunkOffset);
            case MemoryAccessMode.OPAQUE -> (boolean) VH_JAVA_BOOLEAN.getOpaque(seg, chunkOffset);
            case MemoryAccessMode.RELEASE_ACQUIRE -> (boolean) VH_JAVA_BOOLEAN.getAcquire(seg, chunkOffset);
            case MemoryAccessMode.VOLATILE -> (boolean) VH_JAVA_BOOLEAN.getVolatile(seg, chunkOffset);
        };
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public char getChar(long address, MemoryAccessMode accessMode) throws IllegalMemoryAccessException {
        MemoryChunk chunk = getChunk(address);
        MemorySegment seg = chunk.memorySegment();
        long chunkOffset = getChunkOffset(address);
        validateAccess(seg.byteSize(), chunkOffset, Character.BYTES);
        return switch (accessMode) {
            case MemoryAccessMode.PLAIN -> (char) VH_JAVA_CHAR.get(seg, chunkOffset);
            case MemoryAccessMode.OPAQUE -> (char) VH_JAVA_CHAR.getOpaque(seg, chunkOffset);
            case MemoryAccessMode.RELEASE_ACQUIRE -> (char) VH_JAVA_CHAR.getAcquire(seg, chunkOffset);
            case MemoryAccessMode.VOLATILE -> (char) VH_JAVA_CHAR.getVolatile(seg, chunkOffset);
        };
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public float getFloat(long address, MemoryAccessMode accessMode) throws IllegalMemoryAccessException {
        MemoryChunk chunk = getChunk(address);
        MemorySegment seg = chunk.memorySegment();
        long chunkOffset = getChunkOffset(address);
        validateAccess(seg.byteSize(), chunkOffset, Float.BYTES);
        return switch (accessMode) {
            case MemoryAccessMode.PLAIN -> (float) VH_JAVA_FLOAT.get(seg, chunkOffset);
            case MemoryAccessMode.OPAQUE -> (float) VH_JAVA_FLOAT.getOpaque(seg, chunkOffset);
            case MemoryAccessMode.RELEASE_ACQUIRE -> (float) VH_JAVA_FLOAT.getAcquire(seg, chunkOffset);
            case MemoryAccessMode.VOLATILE -> (float) VH_JAVA_FLOAT.getVolatile(seg, chunkOffset);
        };
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public double getDouble(long address, MemoryAccessMode accessMode) throws IllegalMemoryAccessException {
        MemoryChunk chunk = getChunk(address);
        MemorySegment seg = chunk.memorySegment();
        long chunkOffset = getChunkOffset(address);
        validateAccess(seg.byteSize(), chunkOffset, Double.BYTES);
        return switch (accessMode) {
            case MemoryAccessMode.PLAIN -> (double) VH_JAVA_DOUBLE.get(seg, chunkOffset);
            case MemoryAccessMode.OPAQUE -> (double) VH_JAVA_DOUBLE.getOpaque(seg, chunkOffset);
            case MemoryAccessMode.RELEASE_ACQUIRE -> (double) VH_JAVA_DOUBLE.getAcquire(seg, chunkOffset);
            case MemoryAccessMode.VOLATILE -> (double) VH_JAVA_DOUBLE.getVolatile(seg, chunkOffset);
        };
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public long compareAndExchangeLong(long address, long expected, long newValue) throws IllegalMemoryAccessException {
        MemoryChunk chunk = getChunk(address);
        MemorySegment seg = chunk.memorySegment();
        long chunkOffset = getChunkOffset(address);
        validateAccess(seg.byteSize(), chunkOffset, Long.BYTES);
        return (long) VH_JAVA_LONG.compareAndExchange(seg, chunkOffset, expected, newValue);
    }

    @Override
    @TruffleBoundary(allowInlining = true)
    public int compareAndExchangeInt(long address, int expected, int newValue) throws IllegalMemoryAccessException {
        MemoryChunk chunk = getChunk(address);
        MemorySegment seg = chunk.memorySegment();
        long chunkOffset = getChunkOffset(address);
        validateAccess(seg.byteSize(), chunkOffset, Integer.BYTES);
        return (int) VH_JAVA_INT.compareAndExchange(seg, chunkOffset, expected, newValue);
    }

    // endregion
}
