/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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

package org.graalvm.wasm.predefined.wasi.fd;

import static org.graalvm.wasm.predefined.wasi.FlagUtils.isSet;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.LinkOption;
import java.nio.file.attribute.FileTime;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import org.graalvm.wasm.memory.WasmMemory;
import org.graalvm.wasm.memory.WasmMemoryLibrary;
import org.graalvm.wasm.predefined.wasi.WasiClockTimeGetNode;
import org.graalvm.wasm.predefined.wasi.types.Dirent;
import org.graalvm.wasm.predefined.wasi.types.Errno;
import org.graalvm.wasm.predefined.wasi.types.Fdstat;
import org.graalvm.wasm.predefined.wasi.types.Filestat;
import org.graalvm.wasm.predefined.wasi.types.Filetype;
import org.graalvm.wasm.predefined.wasi.types.Fstflags;
import org.graalvm.wasm.predefined.wasi.types.Iovec;

import com.oracle.truffle.api.TruffleFile;
import com.oracle.truffle.api.nodes.Node;

public final class FdUtils {

    static final LinkOption[] FOLLOW_LINKS = new LinkOption[0];
    static final LinkOption[] NOFOLLOW_LINKS = new LinkOption[]{LinkOption.NOFOLLOW_LINKS};

    private FdUtils() {

    }

    public static void validateU32MemoryRange(WasmMemory memory, int address, int length) {
        validateU32MemoryRange(address, length, WasmMemoryLibrary.getUncached().byteSize(memory));
    }

    private static void validateU32MemoryRange(int address, int length, long memoryByteSize) {
        Objects.checkFromIndexSize(Integer.toUnsignedLong(address), Integer.toUnsignedLong(length), memoryByteSize);
    }

    private static void validateIovecArray(int iovecArrayAddress, int iovecCount, long memoryByteSize) {
        Objects.checkFromIndexSize(Integer.toUnsignedLong(iovecArrayAddress), Integer.toUnsignedLong(iovecCount) * Iovec.BYTES, memoryByteSize);
    }

    private static void validateIovecBuffers(WasmMemory memory, int iovecArrayAddress, int iovecCount, long memoryByteSize) {
        final WasmMemoryLibrary memoryLib = WasmMemoryLibrary.getUncached();
        for (int i = 0; i < iovecCount; i++) {
            final long iovecAddress = Integer.toUnsignedLong(iovecArrayAddress) + (long) i * Iovec.BYTES;
            final int start = Iovec.readBuf(null, memoryLib, memory, iovecAddress);
            final int len = Iovec.readBufLen(null, memoryLib, memory, iovecAddress);
            validateU32MemoryRange(start, len, memoryByteSize);
        }
    }

    static LinkOption[] linkOptions(boolean followSymlinks) {
        return followSymlinks ? FOLLOW_LINKS : NOFOLLOW_LINKS;
    }

    static Errno writeToStream(Node node, WasmMemory memory, OutputStream stream, int iovecArrayAddress, int iovecCount, int sizeAddress) {
        if (stream == null) {
            return Errno.Acces;
        }
        WasmMemoryLibrary memoryLib = WasmMemoryLibrary.getUncached();
        int totalBytesWritten = 0;
        try {
            final long memoryByteSize = memoryLib.byteSize(memory);
            validateIovecArray(iovecArrayAddress, iovecCount, memoryByteSize);
            validateU32MemoryRange(sizeAddress, Integer.BYTES, memoryByteSize);
            validateIovecBuffers(memory, iovecArrayAddress, iovecCount, memoryByteSize);
            for (int i = 0; i < iovecCount; i++) {
                final long iovecAddress = Integer.toUnsignedLong(iovecArrayAddress) + (long) i * Iovec.BYTES;
                final int start = Iovec.readBuf(node, memoryLib, memory, iovecAddress);
                final int len = Iovec.readBufLen(node, memoryLib, memory, iovecAddress);
                memoryLib.copyToStream(memory, node, stream, start, len);
                totalBytesWritten += len;
            }
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IOException e) {
            return Errno.Io;
        }

        memoryLib.store_i32(memory, node, sizeAddress, totalBytesWritten);
        return Errno.Success;
    }

    static Errno readFromStream(Node node, WasmMemory memory, InputStream stream, int iovecArrayAddress, int iovecCount, int sizeAddress) {
        if (stream == null) {
            return Errno.Acces;
        }
        WasmMemoryLibrary memoryLib = WasmMemoryLibrary.getUncached();
        int totalBytesRead = 0;
        try {
            final long memoryByteSize = memoryLib.byteSize(memory);
            validateIovecArray(iovecArrayAddress, iovecCount, memoryByteSize);
            validateU32MemoryRange(sizeAddress, Integer.BYTES, memoryByteSize);
            validateIovecBuffers(memory, iovecArrayAddress, iovecCount, memoryByteSize);
            for (int i = 0; i < iovecCount; i++) {
                final long iovecAddress = Integer.toUnsignedLong(iovecArrayAddress) + (long) i * Iovec.BYTES;
                final int start = Iovec.readBuf(node, memoryLib, memory, iovecAddress);
                final int len = Iovec.readBufLen(node, memoryLib, memory, iovecAddress);
                final int bytesRead = memoryLib.copyFromStream(memory, node, stream, start, len);
                if (bytesRead == -1) {
                    break;
                }
                totalBytesRead += bytesRead;
            }
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IOException e) {
            return Errno.Io;
        }

        memoryLib.store_i32(memory, node, sizeAddress, totalBytesRead);
        return Errno.Success;
    }

    static Errno writeToStreamAt(Node node, WasmMemory memory, OutputStream stream, int iovecArrayAddress, int iovecCount, SeekableByteChannel channel, long offset, int sizeAddress) {
        if (offset < 0) {
            return Errno.Inval;
        }
        try {
            long currentOffset = channel.position();
            try {
                channel.position(offset);
                return writeToStream(node, memory, stream, iovecArrayAddress, iovecCount, sizeAddress);
            } finally {
                channel.position(currentOffset);
            }
        } catch (IOException e) {
            return Errno.Io;
        }
    }

    static Errno readFromStreamAt(Node node, WasmMemory memory, InputStream stream, int iovecArrayAddress, int iovecCount, SeekableByteChannel channel, long offset, int sizeAddress) {
        if (offset < 0) {
            return Errno.Inval;
        }
        try {
            long currentOffset = channel.position();
            try {
                channel.position(offset);
                return readFromStream(node, memory, stream, iovecArrayAddress, iovecCount, sizeAddress);
            } finally {
                channel.position(currentOffset);
            }
        } catch (IOException e) {
            return Errno.Io;
        }
    }

    /**
     * Writes an <a href=
     * "https://github.com/WebAssembly/WASI/blob/a206794fea66118945a520f6e0af3754cc51860b/phases/snapshot/docs.md#-fdstat-struct"><code>fdstat</code></a>
     * structure to memory.
     */
    static Errno writeFdstat(Node node, WasmMemory memory, int address, Filetype type, short fsFlags, long fsRightsBase, long fsRightsInherting) {
        WasmMemoryLibrary memoryLib = WasmMemoryLibrary.getUncached();
        Fdstat.writeFsFiletype(node, memoryLib, memory, address, type);
        Fdstat.writeFsFlags(node, memoryLib, memory, address, fsFlags);
        Fdstat.writeFsRightsBase(node, memoryLib, memory, address, fsRightsBase);
        Fdstat.writeFsRightsInheriting(node, memoryLib, memory, address, fsRightsInherting);
        return Errno.Success;
    }

    /**
     * Writes an <a href=
     * "https://github.com/WebAssembly/WASI/blob/a206794fea66118945a520f6e0af3754cc51860b/phases/snapshot/docs.md#-filestat-struct"><code>filestat</code></a>
     * structure to memory.
     */
    static Errno writeFilestat(Node node, WasmMemory memory, int address, TruffleFile file, LinkOption[] linkOptions) {
        // Write filestat structure
        // https://github.com/WebAssembly/WASI/blob/main/phases/snapshot/docs.md#-filestat-struct
        WasmMemoryLibrary memoryLib = WasmMemoryLibrary.getUncached();
        try {
            Filestat.writeFiletype(node, memoryLib, memory, address, getType(file, linkOptions));
            Filestat.writeSize(node, memoryLib, memory, address, file.getAttribute(TruffleFile.SIZE, linkOptions));
            Filestat.writeAtim(node, memoryLib, memory, address, file.getAttribute(TruffleFile.LAST_ACCESS_TIME, linkOptions).to(TimeUnit.NANOSECONDS));
            Filestat.writeMtim(node, memoryLib, memory, address, file.getAttribute(TruffleFile.LAST_MODIFIED_TIME, linkOptions).to(TimeUnit.NANOSECONDS));

            try {
                Filestat.writeDev(node, memoryLib, memory, address, file.getAttribute(TruffleFile.UNIX_DEV, linkOptions));
                Filestat.writeIno(node, memoryLib, memory, address, file.getAttribute(TruffleFile.UNIX_INODE, linkOptions));
                Filestat.writeNlink(node, memoryLib, memory, address, file.getAttribute(TruffleFile.UNIX_NLINK, linkOptions));
                Filestat.writeCtim(node, memoryLib, memory, address, file.getAttribute(TruffleFile.UNIX_CTIME, linkOptions).to(TimeUnit.NANOSECONDS));
            } catch (UnsupportedOperationException e) {
                // GR-29297: these attributes are currently not supported on non-Unix platforms.
            }
        } catch (IOException e) {
            return Errno.Io;
        } catch (SecurityException e) {
            return Errno.Acces;
        }
        return Errno.Success;
    }

    static int writeDirent(Node node, WasmMemory memory, int address, TruffleFile file, int nameLength, long offset, LinkOption[] linkOptions) throws IOException {
        WasmMemoryLibrary memoryLib = WasmMemoryLibrary.getUncached();
        Dirent.writeDNext(node, memoryLib, memory, address, offset);
        try {
            Dirent.writeDIno(node, memoryLib, memory, address, file.getAttribute(TruffleFile.UNIX_INODE, linkOptions));
        } catch (UnsupportedOperationException e) {
            // GR-29297: these attributes are currently not supported on non-Unix platforms.
        }
        Dirent.writeDNamlen(node, memoryLib, memory, address, nameLength);
        Dirent.writeDType(node, memoryLib, memory, address, FdUtils.getType(file, linkOptions));
        return Dirent.BYTES;
    }

    static int writeSyntheticDirent(Node node, WasmMemory memory, int address, int nameLength, long offset, long inode, Filetype type) {
        WasmMemoryLibrary memoryLib = WasmMemoryLibrary.getUncached();
        Dirent.writeDNext(node, memoryLib, memory, address, offset);
        Dirent.writeDIno(node, memoryLib, memory, address, inode);
        Dirent.writeDNamlen(node, memoryLib, memory, address, nameLength);
        Dirent.writeDType(node, memoryLib, memory, address, type);
        return Dirent.BYTES;
    }

    static byte[] writeDirentToByteArray(TruffleFile file, int nameLength, long offset, LinkOption[] linkOptions) throws IOException {
        byte[] buffer = new byte[Dirent.BYTES];
        Dirent.writeDNextToByteArray(buffer, 0, offset);
        try {
            Dirent.writeDInoToByteArray(buffer, 0, file.getAttribute(TruffleFile.UNIX_INODE, linkOptions));
        } catch (UnsupportedOperationException e) {
            // GR-29297: these attributes are currently not supported on non-Unix platforms.
        }
        Dirent.writeDNamlen(buffer, 0, nameLength);
        Dirent.writeDType(buffer, 0, FdUtils.getType(file, linkOptions));
        return buffer;
    }

    static byte[] writeSyntheticDirentToByteArray(int nameLength, long offset, long inode, Filetype type) {
        byte[] buffer = new byte[Dirent.BYTES];
        Dirent.writeDNextToByteArray(buffer, 0, offset);
        Dirent.writeDInoToByteArray(buffer, 0, inode);
        Dirent.writeDNamlen(buffer, 0, nameLength);
        Dirent.writeDType(buffer, 0, type);
        return buffer;
    }

    static Filetype getType(TruffleFile file) throws IOException {
        return getType(file, FOLLOW_LINKS);
    }

    static Filetype getType(TruffleFile file, LinkOption[] linkOptions) throws IOException {
        if (file.getAttribute(TruffleFile.IS_DIRECTORY, linkOptions)) {
            return Filetype.Directory;
        } else if (file.getAttribute(TruffleFile.IS_REGULAR_FILE, linkOptions)) {
            return Filetype.RegularFile;
        } else if (file.getAttribute(TruffleFile.IS_SYMBOLIC_LINK, linkOptions)) {
            return Filetype.SymbolicLink;
        } else {
            return Filetype.Unknown;
        }
    }

    /**
     * Sets the timestamps selected by {@code fstFlags}. Explicit times are in nanoseconds since
     * the Unix epoch. If both NOW flags are set, both timestamps use the same clock reading.
     * Modification time is written before access time; the two writes are not atomic.
     *
     * @return {@link Errno#Inval} without writing either timestamp if an explicit time and NOW
     *         are requested for the same timestamp; otherwise {@link Errno#Success} on completion
     * @throws IOException if a timestamp write fails due to an I/O error
     * @throws SecurityException if the file system denies a timestamp write
     */
    static Errno setTimes(TruffleFile file, long atim, long mtim, int fstFlags, LinkOption[] linkOptions) throws IOException {
        final boolean setMtim = isSet(fstFlags, Fstflags.Mtim);
        final boolean mtimNow = isSet(fstFlags, Fstflags.MtimNow);
        final boolean setAtim = isSet(fstFlags, Fstflags.Atim);
        final boolean atimNow = isSet(fstFlags, Fstflags.AtimNow);
        if ((setMtim && mtimNow) || (setAtim && atimNow)) {
            return Errno.Inval;
        }
        final FileTime now = mtimNow || atimNow ? FileTime.from(WasiClockTimeGetNode.realtimeNow(), TimeUnit.NANOSECONDS) : null;
        if (setMtim || mtimNow) {
            file.setLastModifiedTime(mtimNow ? now : FileTime.from(mtim, TimeUnit.NANOSECONDS), linkOptions);
        }
        // Set access time last so no subsequent timestamp update can disturb it.
        if (setAtim || atimNow) {
            file.setLastAccessTime(atimNow ? now : FileTime.from(atim, TimeUnit.NANOSECONDS), linkOptions);
        }
        return Errno.Success;
    }
}
