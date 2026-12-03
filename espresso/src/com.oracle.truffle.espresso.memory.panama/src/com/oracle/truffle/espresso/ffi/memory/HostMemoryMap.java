/*
 * Copyright (c) 2023, Oracle and/or its affiliates. All rights reserved.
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

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel.MapMode;

import org.graalvm.polyglot.io.FileChannel;

/**
 * Represents a host memory-mapped file region created through
 * {@link FileChannel#map(MapMode, long, long, Object)}.
 * Handles JDK-version-dependent mapping and provides a common interface
 * for accessing and unmapping the region.
 *
 * Use {@link #asHostMapView(Class)} to obtain a {@code MemorySegment} or
 * {@code ByteBuffer} view. Call {@link #unmap()} when the mapping is no
 * longer needed; unmapping invalidates all previously obtained views.
 *
 * The base implementation used on JDK versions earlier than 22 does not
 * support file mapping and throws {@link UnsupportedOperationException}.
 */
public final class HostMemoryMap {
    private final MemorySegment segment;
    private final long hostAddress;
    private final Arena arena;

    private HostMemoryMap(MemorySegment segment, long hostAddress, Arena arena) {
        this.segment = segment;
        this.hostAddress = hostAddress;
        this.arena = arena;
    }

    /**
     * Maps a file region using a shared arena owned by the returned object.
     *
     * @param fileChannel the channel to map
     * @param mode the mapping mode
     * @param offset the offset of the mapped region
     * @param size the size of the mapped region
     * @return the mapped memory region
     * @throws IOException if an I/O error occurs while creating the mapping
     * @throws UnsupportedOperationException if the channel does not support mapping
     */
    public static HostMemoryMap create(FileChannel fileChannel, MapMode mode,
                    long offset, long size) throws IOException {
        Arena arena = Arena.ofShared();
        try {
            MemorySegment segment = (MemorySegment) fileChannel.map(mode, offset, size, arena);
            long hostAddress = segment.isNative() ? segment.address() : -1;
            return new HostMemoryMap(segment, hostAddress, arena);
        } catch (Throwable t) {
            arena.close();
            throw t;
        }
    }

    /**
     * @return the host address of this mapped memory region, or -1 if it is backed by the heap
     */
    public long getHostAddress() {
        return hostAddress;
    }

    /**
     * Returns the underlying memory map in the requested representation.
     * <p>
     * If {@code mappingType} is {@code MemorySegment.class}, this method returns the
     * underlying memory segment. If it is {@code ByteBuffer.class}, this method returns
     * a byte-buffer view of that segment.
     * <p>
     * Both representations become invalid when {@link #unmap()} is called.
     *
     * @param <T> the requested representation type
     * @param mappingType the class identifying the requested representation
     * @return the underlying memory segment or a byte-buffer view of it
     * @throws UnsupportedOperationException if {@code mappingType} is neither
     *             {@code MemorySegment.class} nor {@code ByteBuffer.class}
     */
    public <T> T asHostMapView(Class<T> mappingType) {
        return asViewImpl(mappingType, segment);
    }

    /**
     * Returns a view of the mapping after the given prefix.
     * This is basically a helper method for {@link GuestMemoryMap#asGuestView(Class)}
     * to handle the version-specific {@code MemorySegment}.
     *
     * @param <T> the requested representation type
     * @param mappingType the class identifying the requested representation
     * @param mappingPrefixSize the number of bytes to exclude from the start
     * @return the requested view
     * @throws UnsupportedOperationException if {@code mappingType} is neither
     *             {@code MemorySegment.class} nor {@code ByteBuffer.class}
     */
    <T> T asGuestMapView(Class<T> mappingType, int mappingPrefixSize) {
        return asViewImpl(mappingType, segment.asSlice(mappingPrefixSize));
    }

    private static <T> T asViewImpl(Class<T> mappingType, MemorySegment viewSegment) {
        if (mappingType == MemorySegment.class) {
            return mappingType.cast(viewSegment);
        } else if (mappingType == ByteBuffer.class) {
            return mappingType.cast(viewSegment.asByteBuffer());
        } else {
            throw new UnsupportedOperationException("Unsupported mapping type " + mappingType);
        }
    }

    /**
     * Unmaps this memory region by closing its arena.
     * All previously obtained views become invalid.
     */
    public void unmap() {
        arena.close();
    }

    /**
     * @return the size of the underlying segment in bytes
     */
    public long getSize() {
        return segment.byteSize();
    }
}
