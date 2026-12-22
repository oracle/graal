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
package com.oracle.svm.hosted.pgo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.oracle.svm.core.util.UserError;

/**
 * Unit tests for how {@code --pgo=<dir>} lists the .iprof files of a directory, and for the bound
 * on how many it merges.
 */
public class PGOProfileDirectoryTest {

    /** The directory of the test, deleted after it. */
    private Path directory;

    @Before
    public void createDirectory() throws IOException {
        directory = Files.createTempDirectory("pgo-profile-directory");
    }

    @After
    public void deleteDirectory() throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    /** Creates {@code count} empty .iprof files, and one file of another kind, in the directory. */
    private void createProfiles(int count) throws IOException {
        for (int i = 0; i < count; i++) {
            Files.createFile(directory.resolve(String.format("run-%05d.iprof", i)));
        }
        Files.createFile(directory.resolve("notes.txt"));
    }

    /** A directory of MAX_INPUT_PROFILES files is listed in name order, without other files. */
    @Test
    public void listsUpToTheBound() throws IOException {
        createProfiles(PGOProfileUseFeature.MAX_INPUT_PROFILES);
        List<Path> profiles = PGOProfileUseFeature.listProfiles(directory.toString());
        Assert.assertEquals(PGOProfileUseFeature.MAX_INPUT_PROFILES, profiles.size());
        Assert.assertEquals(directory.resolve("run-00000.iprof"), profiles.getFirst());
    }

    /**
     * {@code <dir>:<weight>} gives every .iprof file of the directory that weight, and a directory
     * without a weight gives its files the default weight.
     */
    @Test
    public void weightOfADirectoryAppliesToEachOfItsFiles() throws IOException {
        createProfiles(2);
        List<PGOProfileUseFeature.InputProfile> weighted = PGOProfileUseFeature.resolveInputs(directory + ":2.5");
        Assert.assertEquals(List.of(directory.resolve("run-00000.iprof"), directory.resolve("run-00001.iprof")), weighted.stream().map(PGOProfileUseFeature.InputProfile::path).toList());
        for (PGOProfileUseFeature.InputProfile input : weighted) {
            Assert.assertEquals(input.path().toString(), 2.5, input.weight(), 0.0);
        }
        for (PGOProfileUseFeature.InputProfile input : PGOProfileUseFeature.resolveInputs(directory.toString())) {
            Assert.assertEquals(input.path().toString(), 1.0, input.weight(), 0.0);
        }
    }

    /** One file more than MAX_INPUT_PROFILES fails the build, naming the directory. */
    @Test
    public void rejectsMoreFilesThanTheBound() throws IOException {
        createProfiles(PGOProfileUseFeature.MAX_INPUT_PROFILES + 1);
        try {
            PGOProfileUseFeature.listProfiles(directory.toString());
            Assert.fail("expected a UserException for " + (PGOProfileUseFeature.MAX_INPUT_PROFILES + 1) + " files");
        } catch (UserError.UserException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains(directory.toString()));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains((PGOProfileUseFeature.MAX_INPUT_PROFILES + 1) + " .iprof files"));
        }
    }

    /** Files of several directories and list entries count together against one bound. */
    @Test
    public void boundCountsFilesOfAllDirectoriesAndListEntries() throws IOException {
        Path second = Files.createDirectory(directory.resolve("second"));
        int half = PGOProfileUseFeature.MAX_INPUT_PROFILES / 2;
        for (int i = 0; i < half; i++) {
            Files.createFile(directory.resolve(String.format("a-%05d.iprof", i)));
        }
        for (int i = 0; i < half + 1; i++) {
            Files.createFile(second.resolve(String.format("b-%05d.iprof", i)));
        }
        /* Each directory is far below the bound alone, but together they hold one file more than it. */
        Assert.assertEquals(half, PGOProfileUseFeature.listProfiles(directory.toString()).size());
        Assert.assertEquals(half + 1, PGOProfileUseFeature.listProfiles(second.toString()).size());
        try {
            PGOProfileUseFeature.resolveInputs(directory + "," + second);
            Assert.fail("expected a UserException for the files of two directories");
        } catch (UserError.UserException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("more than " + PGOProfileUseFeature.MAX_INPUT_PROFILES));
        }
        /* A long list of files, without a directory, is bounded as well. */
        StringBuilder list = new StringBuilder();
        for (int i = 0; i <= PGOProfileUseFeature.MAX_INPUT_PROFILES; i++) {
            list.append(i == 0 ? "" : ",").append("missing-").append(i).append(".iprof");
        }
        try {
            PGOProfileUseFeature.resolveInputs(list.toString());
            Assert.fail("expected a UserException for a list of too many files");
        } catch (UserError.UserException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("more than " + PGOProfileUseFeature.MAX_INPUT_PROFILES));
        }
        /* The bound itself is accepted. */
        Assert.assertEquals(PGOProfileUseFeature.MAX_INPUT_PROFILES, PGOProfileUseFeature.resolveInputs(list.substring(0, list.lastIndexOf(","))).size());
    }

    /** A weighted spec is split before it is made a path, so a Windows-style one is not an invalid path. */
    @Test
    public void specWithAWeightIsNotTakenForAPathFirst() {
        Assert.assertFalse(PGOProfileUseFeature.isDirectory("C:\\profiles\\run.iprof:2"));
        /* A NUL character is not valid in a path on any system, as a colon after a drive letter is not on Windows. */
        Assert.assertFalse(PGOProfileUseFeature.isDirectory("run\0.iprof:2"));
        Assert.assertTrue(PGOProfileUseFeature.isDirectory(directory.toString()));
        PGOProfileUseFeature.ProfileSpec parsed = PGOProfileUseFeature.ProfileSpec.parse("C:\\profiles\\run.iprof:2");
        Assert.assertEquals("C:\\profiles\\run.iprof", parsed.path());
        Assert.assertEquals(2.0, parsed.weight(), 0.0);
        try {
            PGOProfileUseFeature.resolveInputs("run\0.iprof:2");
            Assert.fail("expected a UserException for an invalid path");
        } catch (UserError.UserException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("is not valid"));
        }
    }
}
