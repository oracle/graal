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

package com.oracle.svm.test.junit.nativeimage.jfr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

public class TestJfrFailureCapture extends JfrRecordingTest {
    private static final String FAILURE_DIRECTORY_PROPERTY = "test.jfr.failureDirectory";

    @Rule public TemporaryFolder failureDirectory = new TemporaryFolder();
    private String previousFailureDirectory;

    @Before
    public void configureFailureDirectory() {
        previousFailureDirectory = System.setProperty(FAILURE_DIRECTORY_PROPERTY, failureDirectory.getRoot().toString());
    }

    @After
    public void restoreFailureDirectory() {
        if (previousFailureDirectory == null) {
            System.clearProperty(FAILURE_DIRECTORY_PROPERTY);
        } else {
            System.setProperty(FAILURE_DIRECTORY_PROPERTY, previousFailureDirectory);
        }
    }

    @Test
    public void testValidatorFailure() throws Throwable {
        Recording recording = recordThreadSleep();
        AssertionError failure = new AssertionError("Expected validation failure");
        assertSame(failure, assertThrows(AssertionError.class, () -> stopRecording(recording, _ -> {
            throw failure;
        })));

        Path source = recording.getDestination();
        Path retained = retainedPath(source);
        assertEquals(-1, Files.mismatch(source, retained));
        Files.delete(source);
        assertFalse(Files.exists(source));
        assertFalse(RecordingFile.readAllEvents(retained).isEmpty());
    }

    @Test
    public void testInvalidRecording() throws Throwable {
        Path source = createTempJfrFile();
        Files.write(source, new byte[128]);
        assertThrows(AssertionError.class, () -> checkRecording(null, source, new JfrRecordingState(new String[0]), true));
        assertEquals(-1, Files.mismatch(source, retainedPath(source)));
    }

    @Test
    public void testCaptureFailure() throws Throwable {
        Path notADirectory = failureDirectory.newFile().toPath();
        System.setProperty(FAILURE_DIRECTORY_PROPERTY, notADirectory.toString());
        Recording recording = recordThreadSleep();
        AssertionError failure = new AssertionError("Expected validation failure");
        assertSame(failure, assertThrows(AssertionError.class, () -> stopRecording(recording, _ -> {
            throw failure;
        })));
        assertEquals(1, failure.getSuppressed().length);
        assertTrue(failure.getSuppressed()[0] instanceof IOException);
    }

    private Recording recordThreadSleep() throws Throwable {
        Recording recording = startRecording(new String[]{"jdk.ThreadSleep"});
        Thread.sleep(1);
        return recording;
    }

    private Path retainedPath(Path source) {
        return failureDirectory.getRoot().toPath().resolve(source.getFileName());
    }
}
