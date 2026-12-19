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
package com.oracle.truffle.espresso.libs.libnio.impl;

import static com.oracle.truffle.espresso.ffi.memory.ChunkedNativeMemory.BASE_ADDRESS_ALIGNMENT;
import static com.oracle.truffle.espresso.ffi.memory.NativeMemory.IllegalMemoryAccessException;
import static com.oracle.truffle.espresso.ffi.memory.NativeMemory.MemoryAllocationException;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.channels.FileChannel;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.espresso.ffi.memory.GuestMemoryMap;
import com.oracle.truffle.espresso.ffi.memory.HostMemoryMap;
import com.oracle.truffle.espresso.ffi.memory.NativeMemory;
import com.oracle.truffle.espresso.io.FDAccess;
import com.oracle.truffle.espresso.io.Throw;
import com.oracle.truffle.espresso.io.TruffleIO;
import com.oracle.truffle.espresso.libs.LibsState;
import com.oracle.truffle.espresso.libs.libnio.LibNio;
import com.oracle.truffle.espresso.meta.EspressoError;
import com.oracle.truffle.espresso.meta.Meta;
import com.oracle.truffle.espresso.runtime.EspressoContext;
import com.oracle.truffle.espresso.runtime.staticobject.StaticObject;
import com.oracle.truffle.espresso.substitutions.EspressoSubstitutions;
import com.oracle.truffle.espresso.substitutions.Inject;
import com.oracle.truffle.espresso.substitutions.JavaSubstitution;
import com.oracle.truffle.espresso.substitutions.JavaType;
import com.oracle.truffle.espresso.substitutions.Substitution;
import com.oracle.truffle.espresso.substitutions.Throws;
import jdk.nio.mapmode.ExtendedMapMode;

@EspressoSubstitutions(group = LibNio.class)
public final class Target_sun_nio_ch_FileDispatcherImpl {

    @Substitution
    public static long allocationGranularity0() {
        /*
         * Allocation granularity is only used in {@code FileChannelImpl.mapInternal}.
         * Using {@code BASE_ADDRESS_ALIGNMENT} makes the guest align the file offset
         * passed to {@code map0}.
         */
        return BASE_ADDRESS_ALIGNMENT;
    }

    @Substitution
    @Throws(IOException.class)
    @TruffleBoundary
    public static long map0(@JavaType(FileDescriptor.class) StaticObject fd, int prot, long position, long length, boolean isSync,
                    @Inject TruffleIO io,
                    @Inject EspressoContext ctx) {
        // The mmap syscall expects length to be > 0.
        if (length <= 0) {
            throw Throw.throwIllegalArgumentException("length must be greater than 0", ctx);
        }
        if (position < 0) {
            throw Throw.throwIllegalArgumentException("position must be non-negative", ctx);
        }
        // protect against overflows
        if (length > Long.MAX_VALUE - position) {
            throw Throw.throwIllegalArgumentException("position + length > Long.MAX_VALUE", ctx);
        }
        FileChannel.MapMode mode = getMapMode(prot, isSync, io);
        NativeMemory nativeMemory = ctx.getNativeAccess().nativeMemory();
        LibsState libsState = ctx.getLibsState();
        /*
         * We want to align the host and guest base addresses such that in native memory accesses
         * a valid guest offset corresponds to a valid host offset.
         * FileChannelImpl normally aligns position before calling map0. If it is
         * still unaligned, map the misalignment-prefix as well and exclude it from the guest view.
         */
        int misalignmentPrefix = (int) (position % BASE_ADDRESS_ALIGNMENT);
        long mapPosition = position - misalignmentPrefix;
        // This is safe as position + length <= Long.MAX_VALUE
        long mapLength = length + misalignmentPrefix;

        // wrapper around the host memory map
        HostMemoryMap hostMemoryMap = null;
        // the guest memory map: includes fallbacks and actual host memoryMaps
        GuestMemoryMap guestMemoryMap;
        try {
            hostMemoryMap = io.map(fd, FDAccess.forFileDescriptor(), mode, mapPosition, mapLength);
            long hostAddress = hostMemoryMap.getHostAddress();
            if (hostAddress != -1 && hostAddress % BASE_ADDRESS_ALIGNMENT != 0) {
                // Truffle did not produce an aligned host address for an aligned position
                // Note that we will transition to the fallback case by throwing UnsupportedOperationException
                throw new UnsupportedOperationException("Will be caught immediately");
            }
            // Registers the hostMemoryMap in the guest address space through nativeMemory.
            long guestBaseAddress = nativeMemory.registerMemoryMap(hostMemoryMap);
            // Exclude the alignment prefix from the guest-visible range.
            guestMemoryMap = GuestMemoryMap.mapped(guestBaseAddress, hostMemoryMap, misalignmentPrefix);

        } catch (UnsupportedOperationException e) {
            // Mapping or registration is unsupported; use the copy fallback if possible.
            cleanUpMapFailure(hostMemoryMap);
            // NativeMemory.allocateMemory returns an aligned address.
            guestMemoryMap = createFallbackMemoryMap(fd, mode, position, length, io, ctx);
        } catch (MemoryAllocationException e) {
            cleanUpMapFailure(hostMemoryMap);
            throw Throw.throwOutOfMemoryException(e.getMessage(), ctx);
        } catch (Throwable t) {
            cleanUpMapFailure(hostMemoryMap);
            throw t;
        }
        // Tracks the guestMemoryMaps.
        long guestAddress = guestMemoryMap.getGuestAddress();
        libsState.trackMemoryMap(guestAddress, guestMemoryMap);
        return guestAddress;
    }

    private static void cleanUpMapFailure(HostMemoryMap map) {
        // unmap if possible
        if (map != null) {
            map.unmap();
        }
    }

    /**
     * Creates a fallback memory map by allocating memory and reading the requested
     * file region into it. Supports only READ_ONLY and PRIVATE modes.
     * Frees the allocated memory if reading fails.
     */
    private static GuestMemoryMap createFallbackMemoryMap(@JavaType(FileDescriptor.class) StaticObject fd, FileChannel.MapMode mode, long position, long length,
                    TruffleIO io,
                    EspressoContext ctx) {
        if (mode != FileChannel.MapMode.READ_ONLY && mode != FileChannel.MapMode.PRIVATE) {
            // Fallback is only safe for READ_ONLY or PRIVATE
            throw Throw.throwUnsupported("mmap for: " + mode + " is not supported at the moment", ctx);
        }

        NativeMemory nativeMemory = ctx.getNativeAccess().nativeMemory();
        long guestAddr;

        // allocate memory
        try {
            guestAddr = nativeMemory.allocateMemory(length);
        } catch (MemoryAllocationException e) {
            throw Throw.throwOutOfMemoryException(e.getMessage(), ctx);
        }

        // read file into the allocated memory region
        try {
            readFileIntoMemory(fd, guestAddr, position, length, io);
            return GuestMemoryMap.fallback(guestAddr, length);
        } catch (Throwable t) {
            try {
                nativeMemory.freeMemory(guestAddr);
            } catch (IllegalMemoryAccessException e) {
                t.addSuppressed(e);
            }
            throw t;
        }
    }

    /**
     * Reads up to {@code length} bytes from the file, starting at {@code position},
     * into memory starting at {@code address}.
     * Restores the original file position.
     */
    private static void readFileIntoMemory(@JavaType(FileDescriptor.class) StaticObject fd, long addr, long position, long length,
                    TruffleIO io) {
        long oldPosition = io.position(fd, FDAccess.forFileDescriptor());
        try {
            io.seek(fd, FDAccess.forFileDescriptor(), position);

            long read = 0;
            int nextRead;
            do {
                int chunkSize = (int) Math.min(length - read, Integer.MAX_VALUE);
                nextRead = io.readAddress(
                                fd,
                                FDAccess.forFileDescriptor(),
                                addr + read,
                                chunkSize);

                if (nextRead > 0) {
                    read += nextRead;
                }
            } while (nextRead != io.ioStatusSync.EOF && read < length);
        } finally {
            if (oldPosition != -1) {
                io.seek(fd, FDAccess.forFileDescriptor(), oldPosition);
            }
        }
    }

    /**
     * Decodes the native integer {@code prot} into {@link java.nio.channels.FileChannel.MapMode}.
     */
    private static FileChannel.MapMode getMapMode(int prot, boolean isSync, TruffleIO io) {
        if (prot == io.fileChannelImplSync.MAP_PV) {
            return FileChannel.MapMode.PRIVATE;
        }
        if (prot == io.fileChannelImplSync.MAP_RO) {
            return isSync ? ExtendedMapMode.READ_ONLY_SYNC : FileChannel.MapMode.READ_ONLY;
        }
        if (prot == io.fileChannelImplSync.MAP_RW) {
            return isSync ? ExtendedMapMode.READ_WRITE_SYNC : FileChannel.MapMode.READ_WRITE;
        }

        /*
         * prot is either one of the constants above or io.fileChannelImplSync.MAP_INVALID.
         * In the latter case, this method is not reached because UnsupportedOperationException
         * is thrown in the guest by sun.nio.ch.FileChannelImpl.checkMode.
         */
        assert prot == io.fileChannelImplSync.MAP_INVALID;
        throw EspressoError.shouldNotReachHere(
                        "MAP_INVALID triggers UnsupportedOperationException in the guest");
    }

    @Substitution
    @TruffleBoundary
    public static int unmap0(long address, long length, @Inject Meta meta,
                    @Inject LibsState libsState, @Inject EspressoContext ctx) {
        try {
            GuestMemoryMap guestMemoryMap = libsState.untrackMemoryMap(address);
            // check if address and length refer to a mapped region
            if (guestMemoryMap == null) {
                throw Throw.throwIllegalArgumentException("Address and length must refer to a mappedMemory region!", ctx);
            }
            // we assume unmap0 always unmaps the full memory region
            assert length == guestMemoryMap.getSize();
            libsState.doUnmap(guestMemoryMap);
        } catch (IllegalMemoryAccessException e) {
            throw meta.throwIllegalArgumentExceptionBoundary("Invalid memory access: address should refer to a value returned by allocate!");
        }
        return 0;
    }

    @Substitution
    public static int maxDirectTransferSize0() {
        // Direct transfers are not supported (see transferTo0), so there is no limit to impose.
        // This mirrors sun.nio.ch.UnixFileDispatcherImpl#maxDirectTransferSize. The value must be
        // positive: FileChannelImpl.transferTo uses it to bound the count of the direct attempt.
        return Integer.MAX_VALUE;
    }

    @Substitution
    @SuppressWarnings("unused")
    public static long transferTo0(@JavaType(FileDescriptor.class) StaticObject src, long position, long count, @JavaType(FileDescriptor.class) StaticObject dst, boolean append,
                    @Inject TruffleIO io) {
        /*
         * Direct transfers (sendfile, copy_file_range) are not supported. Returning UNSUPPORTED
         * makes sun.nio.ch.FileChannelImpl remember this and fall back to its mapped or read/write
         * transfer paths, like sun.nio.ch.UnixFileDispatcherImpl does.
         *
         * sun.nio.ch.FileChannelImpl.transferTo throws ClosedByInterrupt. Have this in mind when
         * implementing direct transfers and take com.oracle.truffle.espresso.io.TruffleIO.accept as
         * reference.
         */
        return io.ioStatusSync.UNSUPPORTED;
    }

    @Substitution
    @SuppressWarnings("unused")
    public static long transferFrom0(@JavaType(FileDescriptor.class) StaticObject src, @JavaType(FileDescriptor.class) StaticObject dst, long position, long count, boolean append,
                    @Inject TruffleIO io) {
        /*
         * Direct transfers (copy_file_range) are not supported. Returning UNSUPPORTED makes
         * sun.nio.ch.FileChannelImpl remember this and fall back to its mapped or read/write
         * transfer paths, like sun.nio.ch.UnixFileDispatcherImpl does.
         *
         * sun.nio.ch.FileChannelImpl.transferFrom throws ClosedByInterrupt. Have this in mind when
         * implementing direct transfers and take com.oracle.truffle.espresso.io.TruffleIO.accept as
         * reference.
         */
        return io.ioStatusSync.UNSUPPORTED;
    }

    @Substitution
    @Throws(IOException.class)
    public static long seek0(@JavaType(FileDescriptor.class) StaticObject fd, long offset,
                    @Inject TruffleIO io) {
        if (offset < 0) {
            return io.position(fd, FDAccess.forFileDescriptor());
        }
        io.seek(fd, FDAccess.forFileDescriptor(), offset);
        return 0;
    }

    @Substitution
    @Throws(IOException.class)
    @SuppressWarnings("unused")
    public static int force0(@JavaType(FileDescriptor.class) StaticObject fd, boolean metadata) {
        throw JavaSubstitution.unimplemented();
    }

    @Substitution
    @Throws(IOException.class)
    public static int truncate0(@JavaType(FileDescriptor.class) StaticObject fd, long size, @Inject TruffleIO io) {
        io.truncate(fd, FDAccess.forFileDescriptor(), size);
        return 0;
    }

    @Substitution
    @Throws(IOException.class)
    @SuppressWarnings("unused")
    public static int lock0(@JavaType(FileDescriptor.class) StaticObject fd, boolean blocking, long pos, long size, boolean shared) {
        throw JavaSubstitution.unimplemented();
    }

    @Substitution
    @Throws(IOException.class)
    @SuppressWarnings("unused")
    public static void release0(@JavaType(FileDescriptor.class) StaticObject fd, long pos, long size) {
        throw JavaSubstitution.unimplemented();
    }

    @Substitution
    @Throws(IOException.class)
    public static long size0(@JavaType(FileDescriptor.class) StaticObject fd, @Inject TruffleIO io) {
        return io.length(fd, FDAccess.forFileDescriptor());
    }

    @Substitution
    @Throws(IOException.class)
    public static int pread0(@JavaType(FileDescriptor.class) StaticObject fd, long address, int len, long position,
                    @Inject TruffleIO io) {
        // Currently, this is not thread safe as we temporarily update the position of the file.
        long oldPos = io.position(fd, FDAccess.forFileDescriptor());
        try {
            io.seek(fd, FDAccess.forFileDescriptor(), position);
            /*
             * This might not read the full requested length which is acceptable according to the
             * documentation of the syscall pread. Additionally native method reads the memory in
             * plain mode.
             */
            return io.readAddress(fd, FDAccess.forFileDescriptor(), address, len);
        } finally {
            io.seek(fd, FDAccess.forFileDescriptor(), oldPos);
        }
    }

    @Substitution
    @Throws(IOException.class)
    public static int pwrite0(@JavaType(FileDescriptor.class) StaticObject fd, long address, int len, long position,
                    @Inject TruffleIO io) {
        // Currently, this is not thread safe as we temporarily update the position of the file.
        long oldPos = io.position(fd, FDAccess.forFileDescriptor());
        try {
            io.seek(fd, FDAccess.forFileDescriptor(), position);
            /*
             * This might not write the full requested length which is acceptable according to the
             * documentation of the syscall pwrite. Additionally native method reads the memory in
             * plain mode.
             */
            return io.writeAddress(fd, FDAccess.forFileDescriptor(), address, len);
        } finally {
            io.seek(fd, FDAccess.forFileDescriptor(), oldPos);
        }
    }

    @Substitution
    @Throws(IOException.class)
    @SuppressWarnings("unused")
    public static void dup0(@JavaType(FileDescriptor.class) StaticObject fd1, @JavaType(FileDescriptor.class) StaticObject fd2) {
        throw JavaSubstitution.unimplemented();
    }

    @Substitution
    @Throws(IOException.class)
    @SuppressWarnings("unused")
    public static int setDirect0(@JavaType(FileDescriptor.class) StaticObject fd, @JavaType(String.class) StaticObject path) {
        throw JavaSubstitution.unimplemented();
    }

    @Substitution
    @Throws(IOException.class)
    public static int available0(@JavaType(FileDescriptor.class) StaticObject fd, @Inject TruffleIO io) {
        return io.available(fd, FDAccess.forFileDescriptor());
    }
}
