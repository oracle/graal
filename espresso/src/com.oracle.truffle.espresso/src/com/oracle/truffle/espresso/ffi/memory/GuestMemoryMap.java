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

import static com.oracle.truffle.espresso.ffi.memory.ChunkedNativeMemory.BASE_ADDRESS_ALIGNMENT;

/**
 * Represents a guest-visible file mapping backed by either a host mapping
 * or a memory allocation containing a copy of the file contents.
 * <p>
 * A host mapping may include a prefix before the requested file position to align
 * its base address. This class generally hides that prefix: the guest address and
 * size exclude it, and {@link #asGuestView(Class)} returns a view of the
 * guest-visible region. The full host mapping still includes the prefix, and its
 * base address is needed for deregistration and unmapping.
 */
public final class GuestMemoryMap {
    private final long size;
    private final HostMemoryMap hostMemoryMap;
    private final long guestAddress;
    private final int misalignmentPrefixSize;

    private GuestMemoryMap(long guestAddress, HostMemoryMap hostMemoryMap, long size, int misalignmentPrefixSize) {
        this.guestAddress = guestAddress;
        this.hostMemoryMap = hostMemoryMap;
        this.size = size;
        this.misalignmentPrefixSize = misalignmentPrefixSize;
    }

    /**
     * Creates a guest memory map backed by a host mapping. Assumes that the guest base address
     * and the host base address are aligned according to {@link ChunkedNativeMemory#BASE_ADDRESS_ALIGNMENT}.
     * The guest-visible region of the memory map starts after the misalignment-prefix.
     *
     * @param guestBaseAddress the base address of the full mapping in guest memory,
     *            aligned in the same way as the host address
     * @param memory the full host mapping, including the prefix
     * @param misalignmentPrefixSize the number of bytes before the guest-visible region
     * @return the guest memory map
     */
    public static GuestMemoryMap mapped(long guestBaseAddress, HostMemoryMap memory, int misalignmentPrefixSize) {
        assert guestBaseAddress % BASE_ADDRESS_ALIGNMENT == 0;
        // either it is heap-backed or aligned
        assert memory.getHostAddress() == -1 || memory.getHostAddress() % BASE_ADDRESS_ALIGNMENT == 0;
        return new GuestMemoryMap(guestBaseAddress + misalignmentPrefixSize, memory,
                        memory.getSize() - misalignmentPrefixSize, misalignmentPrefixSize);
    }

    /**
     * Creates a guest memory map backed by an existing fallback allocation.
     */
    public static GuestMemoryMap fallback(long guestAddress, long size) {
        return new GuestMemoryMap(guestAddress, null, size, 0);
    }

    /**
     * @return the size of the guest-visible region in bytes.
     * This excludes the misalignmentPrefixSize.
     */
    public long getSize() {
        return size;
    }

    /**
     * @return whether the region uses a fallback allocation.
     */
    public boolean isFallback() {
        return hostMemoryMap == null;
    }

    /**
     * @return the start of the guest-visible region, after any misalignment-prefix
     */
    public long getGuestAddress() {
        return guestAddress;
    }

    /**
     * @return the full host mapping, including any misalignment-prefix, or {@code null} for a fallback allocation
     */
    public HostMemoryMap getHostMemoryMap() {
        return hostMemoryMap;
    }

    /**
     * Returns a view of the guest-visible region, excluding the misalignment-prefix.
     *
     * @param <T> the requested representation type
     * @param mappingType the class identifying the requested representation
     * @return the view, or {@code null} for a fallback allocation
     * @throws UnsupportedOperationException if {@code mappingType} is neither
     *             {@code MemorySegment.class} nor {@code ByteBuffer.class}
     */
    public <T> T asGuestView(Class<T> mappingType) {
        if (hostMemoryMap != null) {
            return hostMemoryMap.asGuestMapView(mappingType, misalignmentPrefixSize);
        }
        return null;
    }

    /**
     * @return the number of bytes before the guest-visible region in the host mapping
     */
    public int getMisalignmentPrefixSize() {
        return misalignmentPrefixSize;
    }
}
