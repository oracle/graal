/*
 * Copyright (c) 2013, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.c.util;

import static com.oracle.svm.shared.util.VMError.shouldNotReachHere;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.core.c.libc.TemporaryBuildDirectoryProvider;

import jdk.graal.compiler.debug.DebugContext;

public class FileUtils {

    /// Maximum number of attempts to delete a file whose access is temporarily denied.
    private static final int DELETE_MAX_ATTEMPTS = 20;

    /// Delay between attempts to delete a file, in milliseconds.
    private static final long DELETE_RETRY_MILLIS = 250L;

    /// Deletes `path`, retrying access denials that may occur while Windows releases an executable
    /// after process exit or another process temporarily holds the file open. Other I/O failures are
    /// propagated immediately. Interruption stops the retries and preserves the interrupt status.
    public static void deleteWithRetry(Path path) throws IOException {
        for (int attempt = 1; attempt <= DELETE_MAX_ATTEMPTS; attempt++) {
            try {
                Files.delete(path);
                return;
            } catch (AccessDeniedException ex) {
                if (attempt == DELETE_MAX_ATTEMPTS) {
                    throw ex;
                }
                try {
                    Thread.sleep(DELETE_RETRY_MILLIS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while waiting to retry deletion of " + path, interrupted);
                }
            }
        }
    }

    public static void drainInputStream(InputStream source, OutputStream sink) {
        byte[] buffer = new byte[4 * 1024];
        try {
            while (true) {
                int read = source.read(buffer);
                if (read == -1) {
                    break;
                }
                sink.write(buffer, 0, read);
            }
        } catch (IOException ex) {
            throw shouldNotReachHere(ex);
        }
    }

    public static List<String> readAllLines(InputStream source) {
        return new BufferedReader(new InputStreamReader(source)).lines().toList();
    }

    public static int executeCommand(String... args) throws IOException, InterruptedException {
        return executeCommand(Arrays.asList(args));
    }

    public static int executeCommand(List<String> args) throws IOException, InterruptedException {
        return executeCommand(args, null);
    }

    public static int executeCommand(List<String> args, Path commandDir) throws IOException, InterruptedException {
        ProcessBuilder command = prepareCommand(args, commandDir).redirectErrorStream(true);

        traceCommand(command);

        Process process = command.start();
        try (Closeable _ = process::destroy) {

            try (InputStream inputStream = process.getInputStream()) {
                traceCommandOutput(readAllLines(inputStream));
            }

            return process.waitFor();
        }
    }

    public static ProcessBuilder prepareCommand(List<String> args, Path commandDir) throws IOException {
        ProcessBuilder command = new ProcessBuilder().command(args);

        Path tempDir;
        if (commandDir != null) {
            tempDir = commandDir;
        } else {
            Path temp = ImageSingletons.lookup(TemporaryBuildDirectoryProvider.class).getTemporaryBuildDirectory();
            tempDir = temp.resolve(Paths.get(args.get(0)).getFileName());
        }
        Files.createDirectories(tempDir);
        command.directory(tempDir.toFile());

        return command;
    }

    public static void traceCommand(ProcessBuilder command) {
        if (isTraceEnabled()) {
            String commandLine = SubstrateUtil.getShellCommandString(command.command(), false);
            trace(">> %s", commandLine);
        }
    }

    public static void traceCommandOutput(List<String> lines) {
        if (isTraceEnabled()) {
            for (String line : lines) {
                trace("># %s", line);
            }
        }
    }

    private static boolean isTraceEnabled() {
        return SubstrateOptions.TraceNativeToolUsage.getValue() ||
                        DebugContext.forCurrentThread().isLogEnabled(DebugContext.VERBOSE_LEVEL);
    }

    private static void trace(String format, String arg) {
        assert isTraceEnabled();
        DebugContext debug = DebugContext.forCurrentThread();
        if (debug.isLogEnabled(DebugContext.VERBOSE_LEVEL)) {
            debug.log(format, arg);
        } else {
            System.out.printf(format + "%n", arg);
        }
    }
}
