/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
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
package com.oracle.svm.core.pgo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.AbstractList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests where {@link IprofWriter#write} puts a profile: through a temporary file that is moved
 * over the target once complete, over an older file, and never over a profile that another process
 * wrote while this one ran, which sends the profile to {@code <name>-<pid>.iprof} next to it. The
 * test with several processes at once is the dump-file check of the {@code pgo} gate tag, since a
 * file lock is held by a whole process.
 */
public class IprofWriterFileTest {
    /** The start of the pretend process that writes: files modified from then on are another process's. */
    private static final long START_MILLIS = 1_700_000_000_000L;
    private static final String PID = Long.toString(ProcessHandle.current().pid());

    private Path directory;

    @Before
    public void createDirectory() throws IOException {
        directory = Files.createTempDirectory("iprof-writer-file-test");
    }

    @After
    public void deleteDirectory() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.toList()) {
                Files.delete(file);
            }
        }
        Files.delete(directory);
    }

    @Test
    public void defaultFileNameIsDefaultIprof() {
        Assert.assertEquals("default.iprof", ProfileDumper.Options.ProfilesDumpFile.getDefaultValue());
    }

    /** A move that fails after the target was reserved removes the reservation, so no empty profile is left. */
    @Test
    public void failedMoveLeavesNoEmptyProfile() throws IOException {
        Path reservation = Files.createFile(directory.resolve("default.iprof"));
        try {
            IprofWriter.moveOverReservation(directory.resolve("missing.tmp"), reservation);
            Assert.fail("moving a file that does not exist must fail");
        } catch (NoSuchFileException expected) {
            // The temporary file does not exist.
        }
        Assert.assertFalse(Files.exists(reservation));
    }

    @Test
    public void writesTheRequestedFileAndLeavesNoTemporaryFile() throws IOException {
        Path target = directory.resolve("default.iprof");
        Assert.assertEquals(target, write(target).path());
        Assert.assertEquals(Set.of("default.iprof"), files());
        Assert.assertTrue(Files.readString(target).contains("\"version\""));
    }

    @Test
    public void replacesAProfileOfAnEarlierRun() throws IOException {
        Path target = directory.resolve("default.iprof");
        createFile(target, "earlier run", START_MILLIS - 60_000);
        Assert.assertEquals(target, write(target).path());
        Assert.assertEquals(Set.of("default.iprof"), files());
        Assert.assertTrue(Files.readString(target).contains("\"version\""));
    }

    @Test
    public void keepsAProfileThatAnotherProcessWroteMeanwhile() throws IOException {
        Path target = directory.resolve("default.iprof");
        createFile(target, "other process", START_MILLIS);
        Path written = write(target).path();
        Assert.assertEquals(directory.resolve("default-" + PID + ".iprof"), written);
        Assert.assertEquals("other process", Files.readString(target));
        Assert.assertTrue(Files.readString(written).contains("\"version\""));
        Assert.assertEquals(Set.of("default.iprof", "default-" + PID + ".iprof"), files());
    }

    @Test
    public void triesFurtherNamesWhileTheyHoldNewerProfiles() throws IOException {
        Path target = directory.resolve("default.iprof");
        createFile(target, "first", START_MILLIS + 1);
        createFile(directory.resolve("default-" + PID + ".iprof"), "second", START_MILLIS + 2);
        Path written = write(target).path();
        Assert.assertEquals(directory.resolve("default-" + PID + "-2.iprof"), written);
        Assert.assertEquals("first", Files.readString(target));
        Assert.assertEquals("second", Files.readString(directory.resolve("default-" + PID + ".iprof")));
    }

    @Test
    public void appendsTheProcessIdToANameWithoutTheIprofSuffix() throws IOException {
        Path target = directory.resolve("profile");
        createFile(target, "other process", START_MILLIS);
        Assert.assertEquals(directory.resolve("profile-" + PID), write(target).path());
    }

    /** A write that fails leaves the previous profile in place, and no temporary file. */
    @Test
    public void failedWriteKeepsThePreviousProfile() throws IOException {
        Path target = directory.resolve("default.iprof");
        createFile(target, "earlier run", START_MILLIS - 60_000);
        List<StackSampleRecorder.DecodedSample> failing = new AbstractList<>() {
            @Override
            public StackSampleRecorder.DecodedSample get(int index) {
                throw new IllegalStateException("the profile cannot be written");
            }

            @Override
            public int size() {
                return 1;
            }
        };
        Assert.assertThrows(IllegalStateException.class,
                        () -> IprofWriter.write(target, START_MILLIS, List.of(), failing, List.of(), List.of(), List.of(), null));
        Assert.assertEquals("earlier run", Files.readString(target));
        Assert.assertEquals(Set.of("default.iprof"), files());
    }

    /**
     * On a file system whose locks fail, a profile of an earlier run is still replaced, run after
     * run, as it is where the lock works, and a profile that is newer than this process is not.
     */
    @Test
    public void replacesAnEarlierProfileWhereLocksFail() throws IOException {
        Path target = directory.resolve("default.iprof");
        IprofWriter.FileLocker saved = IprofWriter.fileLocker;
        IprofWriter.fileLocker = _ -> {
            throw new IOException("locks are not supported");
        };
        try {
            for (int run = 0; run < 15; run++) {
                createFile(target, "earlier run " + run, START_MILLIS - 60_000);
                Assert.assertEquals(target, write(target).path());
                Assert.assertTrue(Files.readString(target).contains("\"version\""));
                Assert.assertEquals(Set.of("default.iprof"), files());
            }
            createFile(target, "other process", START_MILLIS);
            Assert.assertEquals(directory.resolve("default-" + PID + ".iprof"), write(target).path());
            Assert.assertEquals("other process", Files.readString(target));
        } finally {
            IprofWriter.fileLocker = saved;
        }
    }

    /**
     * A profile of an earlier run that this process may not write is kept, as where it holds a
     * newer profile, even though the lock is never tried: making a profile read-only keeps it.
     */
    @Test
    public void keepsAnEarlierProfileThatThisProcessMayNotWrite() throws IOException {
        Path target = directory.resolve("default.iprof");
        createFile(target, "read-only", START_MILLIS - 60_000);
        Assert.assertTrue(target.toFile().setWritable(false, false));
        try {
            Assume.assumeFalse("this user may write a read-only file", Files.isWritable(target));
            Path written = write(target).path();
            Assert.assertEquals(directory.resolve("default-" + PID + ".iprof"), written);
            Assert.assertEquals("read-only", Files.readString(target));
            Assert.assertTrue(Files.readString(written).contains("\"version\""));
        } finally {
            Assert.assertTrue(target.toFile().setWritable(true, false));
        }
    }

    /** A profile is not dropped when every name of the ladder holds a newer profile. */
    @Test
    public void keepsTheProfileWhenEveryNameIsTaken() throws IOException {
        Path target = directory.resolve("default.iprof");
        createFile(target, "taken", START_MILLIS + 1);
        createFile(directory.resolve("default-" + PID + ".iprof"), "taken", START_MILLIS + 1);
        for (int candidate = 2; candidate < 10; candidate++) {
            createFile(directory.resolve("default-" + PID + "-" + candidate + ".iprof"), "taken", START_MILLIS + 1);
        }
        Path written = write(target).path();
        Assert.assertTrue(written.toString(), written.getFileName().toString().startsWith("default-" + PID + "-"));
        Assert.assertTrue(Files.readString(written).contains("\"version\""));
        Assert.assertEquals("taken", Files.readString(target));
    }

    private static IprofWriter.WrittenProfile write(Path target) throws IOException {
        return IprofWriter.write(target, START_MILLIS, List.of(), List.of(), List.of(), List.of(), List.of(), null);
    }

    private static void createFile(Path file, String content, long modifiedMillis) throws IOException {
        Files.writeString(file, content);
        Files.setLastModifiedTime(file, FileTime.fromMillis(modifiedMillis));
    }

    private Set<String> files() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return new TreeSet<>(files.map(file -> file.getFileName().toString()).toList());
        }
    }
}
