/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class RandomAccessFileTest {
    public static void main(String[] args) throws IOException {
        Path path = Files.createTempFile("espresso-random-access-", ".bin");
        try {
            testReadWriteAndPosition(path);
            testReadOnly(path);
        } finally {
            Files.delete(path);
        }
    }

    private static void testReadWriteAndPosition(Path path) throws IOException {
        byte[] bytes = {0, 7, 8, 0};
        Files.write(path, new byte[]{11, (byte) 0xff, 13, 14, 15});
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "rw")) {
            file.seek(1);
            check(1, file.getFilePointer());
            check(255, file.read());
            check(2, file.getFilePointer());
            file.write(0x100);
            check(3, file.getFilePointer());
            file.seek(2);
            check(0, file.read());

            FileChannel channel = file.getChannel();
            check(3, channel.position());
            channel.position(1);
            check(1, file.getFilePointer());
            file.write(bytes, 1, 2);
            check(3, file.getFilePointer());
            check(3, channel.position());

            expectThrows(NullPointerException.class, () -> file.write(null, 0, 0));
            expectThrows(IndexOutOfBoundsException.class, () -> file.write(bytes, -1, 1));
            expectThrows(IndexOutOfBoundsException.class, () -> file.write(bytes, 0, -1));
            expectThrows(IndexOutOfBoundsException.class, () -> file.write(bytes, 1, Integer.MAX_VALUE));
            expectThrows(IndexOutOfBoundsException.class, () -> file.write(bytes, bytes.length + 1, 0));
            file.write(bytes, bytes.length, 0);
            check(3, file.getFilePointer());

            file.seek(4);
            check(15, file.read());
            check(-1, file.read());
            check(-1, file.read());
            check(5, file.getFilePointer());
            long largeOffset = (long) Integer.MAX_VALUE + 1;
            file.seek(largeOffset);
            check(largeOffset, file.getFilePointer());

            channel.close();
            expectThrows(IOException.class, file::read);
            expectThrows(IOException.class, () -> file.write(1));
            expectThrows(IOException.class, () -> file.write(bytes, 1, 2));
            expectThrows(IOException.class, file::getFilePointer);
            file.write(bytes, bytes.length, 0);
        }
        byte[] actual = Files.readAllBytes(path);
        if (!Arrays.equals(new byte[]{11, 7, 8, 14, 15}, actual)) {
            throw new AssertionError("Unexpected file contents " + Arrays.toString(actual));
        }
    }

    private static void testReadOnly(Path path) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            expectThrows(IOException.class, () -> file.write(1));
            expectThrows(IOException.class, () -> file.write(new byte[]{1}, 0, 1));
            check(0, file.getFilePointer());
            check(11, file.read());
        }
    }

    private static void check(long expected, long actual) {
        if (expected != actual) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }

    private static void expectThrows(Class<? extends Exception> expected, IOAction action) {
        try {
            action.run();
        } catch (Exception e) {
            if (expected.isInstance(e)) {
                return;
            }
            throw new AssertionError("Expected " + expected.getSimpleName(), e);
        }
        throw new AssertionError("Expected " + expected.getSimpleName());
    }

    @FunctionalInterface
    private interface IOAction {
        void run() throws IOException;
    }
}
