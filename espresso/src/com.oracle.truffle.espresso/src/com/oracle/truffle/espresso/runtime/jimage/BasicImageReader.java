/*
 * Copyright (c) 2014, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.espresso.runtime.jimage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.Set;

import org.graalvm.polyglot.io.FileChannel;

import com.oracle.truffle.api.TruffleFile;
import com.oracle.truffle.api.TruffleLogger;
import com.oracle.truffle.espresso.classfile.descriptors.ByteSequence;
import com.oracle.truffle.espresso.ffi.memory.HostMemoryMap;
import com.oracle.truffle.espresso.runtime.jimage.decompressor.Decompressor;
import com.oracle.truffle.espresso.runtime.jimage.decompressor.ResourceDecompressor;

public class BasicImageReader implements AutoCloseable, ResourceDecompressor.StringsProvider {
    public static final TruffleLogger LOGGER = TruffleLogger.getLogger("java", BasicImageReader.class);

    private final ByteOrder byteOrder;
    private final String name;
    // kept for closing the mapped segment
    private HostMemoryMap hostMemoryMap = null;
    // ByteBuffer read-only view of the hostMemoryMap
    private final ByteBuffer memoryMap;
    private final ImageHeader header;

    private final long indexSize;
    private final IntBuffer redirect;
    private final IntBuffer offsets;
    private final ByteBuffer locations;
    private final ByteBuffer strings;
    private final ImageStringsReader stringsReader;
    private final Decompressor decompressor;

    protected BasicImageReader(TruffleFile tf, Path jimagePath, ByteOrder byteOrder) throws IOException {
        Objects.requireNonNull(jimagePath);
        this.byteOrder = Objects.requireNonNull(byteOrder);
        this.name = tf.getPath();

        ByteBuffer map;

        if (Runtime.version().feature() >= 22) {
            map = mmapWithTruffle(tf);
        } else {
            map = mmapWithHost(jimagePath);
        }

        int headerSize = ImageHeader.getHeaderSize();
        if (map == null || map.capacity() < headerSize) {
            unmapMemoryMap();
            throw new NotAnImageFile();
        }

        // Interpret the image file header
        header = readHeader(intBuffer(map, 0, headerSize));
        indexSize = header.getIndexSize();

        memoryMap = map.asReadOnlyBuffer();

        // Interpret the image index
        if (memoryMap.capacity() < indexSize) {
            unmapMemoryMap();
            throw new IOException("The image file \"" + name + "\" is corrupted");
        }
        redirect = intBuffer(memoryMap, header.getRedirectOffset(), header.getRedirectSize());
        offsets = intBuffer(memoryMap, header.getOffsetsOffset(), header.getOffsetsSize());
        locations = slice(memoryMap, header.getLocationsOffset(), header.getLocationsSize());
        strings = slice(memoryMap, header.getStringsOffset(), header.getStringsSize());

        stringsReader = new ImageStringsReader(strings);
        decompressor = new Decompressor();
    }

    private ByteBuffer mmapWithTruffle(TruffleFile tf) throws IOException {
        FileChannel channel = tf.newByteChannel(Set.of(StandardOpenOption.READ));
        try {
            hostMemoryMap = HostMemoryMap.create(channel, java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, channel.size());
            return hostMemoryMap.asHostMapView(ByteBuffer.class);
        } catch (UnsupportedOperationException ignore) {
            // the fallback goes over Truffle too
            return fallbackPlainRead(channel);
        } finally {
            channel.close();
        }
    }

    private static ByteBuffer mmapWithHost(Path jimagePath) throws IOException {
        java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(jimagePath, StandardOpenOption.READ);
        try {
            return channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, channel.size());
        } catch (UnsupportedOperationException e) {
            return fallbackPlainRead(channel);
        } finally {
            channel.close();
        }
    }

    private static ByteBuffer fallbackPlainRead(SeekableByteChannel channel) throws IOException {
        long lastRead;
        ByteBuffer map = ByteBuffer.allocateDirect(Math.toIntExact(channel.size()));
        do {
            lastRead = channel.read(map);
        } while (lastRead >= 0 && map.hasRemaining());
        return map;
    }

    public static final class NotAnImageFile extends IOException {
        static final long serialVersionUID = -3240111096036918189L;
    }

    public static BasicImageReader open(TruffleFile tf, Path jimagePath) throws IOException {
        return new BasicImageReader(tf, jimagePath, ByteOrder.nativeOrder());
    }

    private ImageHeader readHeader(IntBuffer buffer) throws IOException {
        ImageHeader result = ImageHeader.readFrom(buffer);

        if (result.getMagic() != ImageHeader.MAGIC) {
            unmapMemoryMap();
            throw new NotAnImageFile();
        }

        if (result.getMajorVersion() != ImageHeader.MAJOR_VERSION ||
                        result.getMinorVersion() != ImageHeader.MINOR_VERSION) {
            unmapMemoryMap();
            throw new IOException("The image file \"" + name + "\" is not " +
                            "the correct version. Major: " + result.getMajorVersion() +
                            ". Minor: " + result.getMinorVersion());
        }

        return result;
    }

    private static ByteBuffer slice(ByteBuffer buffer, int position, int capacity) {
        // Note that this is the only limit and position manipulation of
        // BasicImageReader private ByteBuffers. The synchronize could be avoided
        // by cloning the buffer to make a local copy, but at the cost of creating
        // a new object.
        synchronized (buffer) {
            buffer.limit(position + capacity);
            buffer.position(position);
            return buffer.slice();
        }
    }

    private IntBuffer intBuffer(ByteBuffer buffer, int offset, int size) {
        return slice(buffer, offset, size).order(byteOrder).asIntBuffer();
    }

    @Override
    public void close() throws IOException {
        unmapMemoryMap();
        hostMemoryMap = null;
    }

    private void unmapMemoryMap() {
        if (hostMemoryMap != null) {
            hostMemoryMap.unmap();
        }
    }

    public ImageLocation findLocation(ByteSequence module, ByteSequence path) {
        int index = getLocationIndex(module, path);
        if (index < 0) {
            return null;
        }
        ImageLocation attributes = getAttributes(offsets.get(index));
        // Make sure result is not a false positive.
        if (!attributes.verify(module, path, stringsReader)) {
            return null;
        }
        return attributes;
    }

    public ImageLocation findLocation(ByteSequence path) {
        int index = getLocationIndex(path);
        if (index < 0) {
            return null;
        }
        ImageLocation attributes = getAttributes(offsets.get(index));
        if (!attributes.verify(path, stringsReader)) {
            return null;
        }
        return attributes;
    }

    // Details of the algorithm used here can be found in
    // jdk.tools.jlink.internal.PerfectHashBuilder.
    public int getLocationIndex(ByteSequence path) {
        int count = header.getTableLength();
        int index = redirect.get(ImageStringsReader.hashCode(path) % count);
        if (index < 0) {
            // index is twos complement of location attributes index.
            return -index - 1;
        } else if (index > 0) {
            // index is hash seed needed to compute location attributes index.
            return ImageStringsReader.hashCode(path, index) % count;
        } else {
            // No entry.
            return -1;
        }
    }

    private int getLocationIndex(ByteSequence module, ByteSequence path) {
        int count = header.getTableLength();
        int index = redirect.get(ImageStringsReader.hashCode(module, path) % count);
        if (index < 0) {
            // index is twos complement of location attributes index.
            return -index - 1;
        } else if (index > 0) {
            // index is hash seed needed to compute location attributes index.
            return ImageStringsReader.hashCode(module, path, index) % count;
        } else {
            // No entry.
            return -1;
        }
    }

    public ImageLocation getAttributes(int offset) {
        if (offset < 0 || offset >= locations.limit()) {
            throw new IndexOutOfBoundsException(String.format("offset out of bounds: %d not in [0, %d[", offset, locations.limit()));
        }
        return ImageLocation.decompress(locations, offset);
    }

    public String getString(int offset) {
        if (offset < 0 || offset >= strings.limit()) {
            throw new IndexOutOfBoundsException(String.format("offset out of bounds: %d not in [0, %d[", offset, strings.limit()));
        }
        return ImageStringsReader.stringFromByteBuffer(strings, offset);
    }

    public ByteBuffer getRawString(int offset) {
        if (offset < 0 || offset >= strings.limit()) {
            throw new IndexOutOfBoundsException(String.format("offset out of bounds: %d not in [0, %d[", offset, strings.limit()));
        }
        return ImageStringsReader.rawStringFromByteBuffer(strings, offset);
    }

    private static byte[] getBufferBytes(ByteBuffer buffer) {
        Objects.requireNonNull(buffer);
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
    }

    private ByteBuffer readBuffer(long offset, long size) {
        if (offset < 0 || offset >= Integer.MAX_VALUE) {
            throw new IndexOutOfBoundsException("Bad offset: " + offset);
        }

        if (size < 0 || size >= Integer.MAX_VALUE) {
            throw new IndexOutOfBoundsException("Bad size: " + size);
        }

        ByteBuffer buffer = slice(memoryMap, (int) offset, (int) size);
        buffer.order(byteOrder);

        return buffer;
    }

    public byte[] getResource(ImageLocation loc) {
        ByteBuffer buffer = getResourceBuffer(loc);
        if (buffer != null) {
            return getBufferBytes(buffer);
        }
        return null;
    }

    public ByteBuffer getResourceBuffer(ImageLocation loc) {
        Objects.requireNonNull(loc);
        long offset = loc.getContentOffset() + indexSize;
        long compressedSize = loc.getCompressedSize();
        long uncompressedSize = loc.getUncompressedSize();

        if (compressedSize < 0 || compressedSize > Integer.MAX_VALUE) {
            throw new IndexOutOfBoundsException("Bad compressed size: " + compressedSize);
        }

        if (uncompressedSize < 0 || uncompressedSize > Integer.MAX_VALUE) {
            throw new IndexOutOfBoundsException("Bad uncompressed size: " + uncompressedSize);
        }

        if (compressedSize == 0) {
            return readBuffer(offset, uncompressedSize);
        } else {
            ByteBuffer buffer = readBuffer(offset, compressedSize);
            return decompressor.decompressResource(byteOrder, this, buffer);
        }
    }
}
