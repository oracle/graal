/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.wasm.test.regress;

import static org.graalvm.wasm.predefined.wasi.FlagUtils.flags;
import static org.graalvm.wasm.predefined.wasi.FlagUtils.flagsShort;
import static org.graalvm.wasm.utils.WasmBinaryTools.compileWat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.ByteSequence;
import org.graalvm.polyglot.io.IOAccess;
import org.graalvm.wasm.WasmLanguage;
import org.graalvm.wasm.predefined.wasi.types.Errno;
import org.graalvm.wasm.predefined.wasi.types.Filetype;
import org.graalvm.wasm.predefined.wasi.types.Fstflags;
import org.graalvm.wasm.predefined.wasi.types.Oflags;
import org.graalvm.wasm.predefined.wasi.types.Rights;
import org.junit.Assume;
import org.junit.Test;

public class WasiRegressionTests {
    // Verifies that path_open rejects intermediate symlink traversal outside the preopen root.
    @Test
    public void testPathOpenCannotEscapePreopenedDirectoryThroughSymlink() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            assumeSymbolicLinksSupported(tempRoot);
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Path outsideDirectory = Files.createDirectory(tempRoot.resolve("outside"));
            Files.writeString(preopenedDirectory.resolve("inside.txt"), "inside", StandardCharsets.UTF_8);
            Files.writeString(outsideDirectory.resolve("secret.txt"), "secret", StandardCharsets.UTF_8);
            Files.createSymbolicLink(preopenedDirectory.resolve("escape"), outsideDirectory.toAbsolutePath());

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_open"
                                (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) "inside.txt")
                              (data (i32.const 16) "escape/secret.txt")
                              (export "memory" (memory 0))
                              (func (export "direct") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 0)   ;; dirflags: none
                                  (i32.const 0)   ;; path pointer: "inside.txt"
                                  (i32.const 10)  ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                ))
                              (func (export "escaped") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 0)   ;; dirflags: none
                                  (i32.const 16)  ;; path pointer: "escape/secret.txt"
                                  (i32.const 17)  ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                )))
                            """));

            Source source = Source.newBuilder(WasmLanguage.ID, binary, "main").build();
            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(source).newInstance().getMember("exports");
                assertEquals(Errno.Success.ordinal(), exports.getMember("direct").execute().asInt());
                assertNotEquals(Errno.Success.ordinal(), exports.getMember("escaped").execute().asInt());
            }
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Verifies that path_open allows intermediate symlinks when their resolved target stays inside
    // the preopen root.
    @Test
    public void testPathOpenAllowsIntermediateSymlinkInsidePreopenedDirectory() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            assumeSymbolicLinksSupported(tempRoot);
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Path releasesDirectory = Files.createDirectories(preopenedDirectory.resolve("releases/v1"));
            Files.writeString(releasesDirectory.resolve("log.txt"), "inside", StandardCharsets.UTF_8);
            Files.createSymbolicLink(preopenedDirectory.resolve("current"), releasesDirectory.toAbsolutePath());

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_open"
                                (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) "current/log.txt")
                              (export "memory" (memory 0))
                              (func (export "open") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 0)   ;; dirflags: none
                                  (i32.const 0)   ;; path pointer: "current/log.txt"
                                  (i32.const 15)  ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                )))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                assertEquals(Errno.Success.ordinal(), exports.getMember("open").execute().asInt());
            }
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Verifies that LOOKUP_SYMLINK_FOLLOW still rejects paths that escape through an intermediate
    // symlink before reaching a final symlink.
    @Test
    public void testPathOpenFollowRejectsIntermediateEscapeBeforeFinalSymlink() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            assumeSymbolicLinksSupported(tempRoot);
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Path outsideDirectory = Files.createDirectory(tempRoot.resolve("outside"));
            Path insideTarget = preopenedDirectory.resolve("inside.txt");
            Files.writeString(insideTarget, "inside", StandardCharsets.UTF_8);
            Files.createSymbolicLink(outsideDirectory.resolve("final-link"), insideTarget.toAbsolutePath());
            Files.createSymbolicLink(preopenedDirectory.resolve("escape"), outsideDirectory.toAbsolutePath());

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_open"
                                (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) "escape/final-link")
                              (export "memory" (memory 0))
                              (func (export "followEscapedFinalLink") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 1)   ;; dirflags: LOOKUP_SYMLINK_FOLLOW
                                  (i32.const 0)   ;; path pointer: "escape/final-link"
                                  (i32.const 17)  ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                )))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                assertEquals(Errno.Noent.ordinal(), exports.getMember("followEscapedFinalLink").execute().asInt());
            }
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Verifies that paths which normalize to the preopened directory itself remain accessible.
    @Test
    public void testPathOpsCanAddressThePreopenedDirectoryItself() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Files.createDirectory(preopenedDirectory.resolve("dir"));

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_open"
                                (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                              (import "wasi_snapshot_preview1" "path_filestat_get"
                                (func $path_filestat_get (param i32 i32 i32 i32 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) ".")
                              (data (i32.const 16) "dir/..")
                              (export "memory" (memory 0))
                              (func (export "openRoot") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 0)   ;; dirflags: none
                                  (i32.const 0)   ;; path pointer: "."
                                  (i32.const 1)   ;; path length
                                  (i32.const 2)   ;; oflags: DIRECTORY
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                ))
                              (func (export "statRootViaDotDot") (result i32) (local $ret i32)
                                (local.set $ret
                                  (call $path_filestat_get
                                    (i32.const 3)   ;; fd
                                    (i32.const 0)   ;; flags: none
                                    (i32.const 16)  ;; path pointer: "dir/.."
                                    (i32.const 6)   ;; path length
                                    (i32.const 32)  ;; result address
                                  ))
                                (if (i32.ne (local.get $ret) (i32.const 0))
                                  (then (return (local.get $ret))))
                                (i32.load8_u (i32.const 48))))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                assertEquals(Errno.Success.ordinal(), exports.getMember("openRoot").execute().asInt());
                assertEquals(Filetype.Directory.ordinal(), exports.getMember("statRootViaDotDot").execute().asInt());
            }
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Verifies that fd_filestat_get on a directory fd stats the mapped host directory, not the
    // guest-visible preopen name.
    @Test
    public void testFdFilestatGetStatsPreopenedHostDirectory() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "fd_filestat_get"
                                (func $fd_filestat_get (param i32 i32) (result i32)))
                              (memory 1)
                              (export "memory" (memory 0))
                              (func (export "statPreopenedDirectoryFd") (result i32) (local $ret i32)
                                (local.set $ret
                                  (call $fd_filestat_get
                                    (i32.const 3)   ;; fd
                                    (i32.const 32)  ;; result address
                                  ))
                                (if (i32.ne (local.get $ret) (i32.const 0))
                                  (then (return (local.get $ret))))
                                (i32.load8_u (i32.const 48))))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                assertEquals(Filetype.Directory.ordinal(), exports.getMember("statPreopenedDirectoryFd").execute().asInt());
            }
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Verifies that LOOKUP_SYMLINK_FOLLOW resolves final relative symlink targets from the real
    // parent directory and that followed directory fds stay anchored to the resolved target.
    @Test
    public void testFollowedPathsUseRealParentAndResolvedDirectoryFd() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            assumeSymbolicLinksSupported(tempRoot);
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Path releasesV1 = Files.createDirectories(preopenedDirectory.resolve("releases/v1"));
            Path sharedDirectory = Files.createDirectories(preopenedDirectory.resolve("releases/shared"));
            Files.writeString(sharedDirectory.resolve("inside.txt"), "inside", StandardCharsets.UTF_8);
            Files.createSymbolicLink(preopenedDirectory.resolve("current"), Path.of("releases", "v1"));
            Files.createSymbolicLink(releasesV1.resolve("final-link"), Path.of("..", "shared", "inside.txt"));

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_open"
                                (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                              (import "wasi_snapshot_preview1" "path_filestat_get"
                                (func $path_filestat_get (param i32 i32 i32 i32 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) "current/final-link")
                              (data (i32.const 32) "current")
                              (data (i32.const 48) ".")
                              (export "memory" (memory 0))
                              (func (export "followRelativeFinalLink") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 1)   ;; dirflags: LOOKUP_SYMLINK_FOLLOW
                                  (i32.const 0)   ;; path pointer: "current/final-link"
                                  (i32.const 18)  ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                ))
                              (func (export "statSelfOfFollowedDirectoryFd") (result i32) (local $ret i32)
                                (local.set $ret
                                  (call $path_open
                                    (i32.const 3)   ;; fd
                                    (i32.const 1)   ;; dirflags: LOOKUP_SYMLINK_FOLLOW
                                    (i32.const 32)  ;; path pointer: "current"
                                    (i32.const 7)   ;; path length
                                    (i32.const 2)   ;; oflags: DIRECTORY
                                    (i64.const 262144) ;; rights base: PATH_FILESTAT_GET
                                    (i64.const 0)   ;; rights inheriting: none
                                    (i32.const 0)   ;; fdflags: none
                                    (i32.const 64)  ;; fd address
                                  ))
                                (if (i32.ne (local.get $ret) (i32.const 0))
                                  (then (return (local.get $ret))))
                                (local.set $ret
                                  (call $path_filestat_get
                                    (i32.load (i32.const 64))  ;; fd loaded from memory
                                    (i32.const 0)              ;; flags: none
                                    (i32.const 48)             ;; path pointer: "."
                                    (i32.const 1)              ;; path length
                                    (i32.const 96)             ;; result address
                                  ))
                                (if (i32.ne (local.get $ret) (i32.const 0))
                                  (then (return (local.get $ret))))
                                (i32.load8_u (i32.const 112))))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                assertEquals(Errno.Success.ordinal(), exports.getMember("followRelativeFinalLink").execute().asInt());
                assertEquals(Filetype.Directory.ordinal(), exports.getMember("statSelfOfFollowedDirectoryFd").execute().asInt());
            }
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Verifies that path_open rejects final symlinks by default and only follows them when asked,
    // including dangling and looping final links.
    @Test
    public void testPathOpenHandlesFinalSymlinksAccordingToLookupFlags() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            assumeSymbolicLinksSupported(tempRoot);
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Path outsideDirectory = Files.createDirectory(tempRoot.resolve("outside"));
            Path insideTarget = preopenedDirectory.resolve("inside.txt");
            Path outsideTarget = outsideDirectory.resolve("secret.txt");
            Path missingTarget = preopenedDirectory.resolve("missing.txt");
            Files.writeString(insideTarget, "inside", StandardCharsets.UTF_8);
            Files.writeString(outsideTarget, "secret", StandardCharsets.UTF_8);
            Files.createSymbolicLink(preopenedDirectory.resolve("inside-link"), insideTarget.toAbsolutePath());
            Files.createSymbolicLink(preopenedDirectory.resolve("outside-link"), outsideTarget.toAbsolutePath());
            Files.createSymbolicLink(preopenedDirectory.resolve("dangling-link"), missingTarget.toAbsolutePath());
            Files.createSymbolicLink(preopenedDirectory.resolve("loop-link"), Path.of("loop-link"));

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_open"
                                (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) "inside-link")
                              (data (i32.const 16) "outside-link")
                              (data (i32.const 32) "dangling-link")
                              (data (i32.const 48) "loop-link")
                              (export "memory" (memory 0))
                              (func (export "nofollowInside") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 0)   ;; dirflags: none
                                  (i32.const 0)   ;; path pointer: "inside-link"
                                  (i32.const 11)  ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                ))
                              (func (export "followInside") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 1)   ;; dirflags: LOOKUP_SYMLINK_FOLLOW
                                  (i32.const 0)   ;; path pointer: "inside-link"
                                  (i32.const 11)  ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                ))
                              (func (export "followOutside") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 1)   ;; dirflags: LOOKUP_SYMLINK_FOLLOW
                                  (i32.const 16)  ;; path pointer: "outside-link"
                                  (i32.const 12)  ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                ))
                              (func (export "nofollowDangling") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 0)   ;; dirflags: none
                                  (i32.const 32)  ;; path pointer: "dangling-link"
                                  (i32.const 13)  ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                ))
                              (func (export "followDangling") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 1)   ;; dirflags: LOOKUP_SYMLINK_FOLLOW
                                  (i32.const 32)  ;; path pointer: "dangling-link"
                                  (i32.const 13)  ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                ))
                              (func (export "followLoop") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 1)   ;; dirflags: LOOKUP_SYMLINK_FOLLOW
                                  (i32.const 48)  ;; path pointer: "loop-link"
                                  (i32.const 9)   ;; path length
                                  (i32.const 0)   ;; oflags: none
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                )))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                assertEquals(Errno.Loop.ordinal(), exports.getMember("nofollowInside").execute().asInt());
                assertEquals(Errno.Success.ordinal(), exports.getMember("followInside").execute().asInt());
                assertEquals(Errno.Noent.ordinal(), exports.getMember("followOutside").execute().asInt());
                assertEquals(Errno.Loop.ordinal(), exports.getMember("nofollowDangling").execute().asInt());
                assertEquals(Errno.Noent.ordinal(), exports.getMember("followDangling").execute().asInt());
                assertEquals(Errno.Loop.ordinal(), exports.getMember("followLoop").execute().asInt());
            }
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Verifies that path_open with LOOKUP_SYMLINK_FOLLOW preserves O_CREAT and O_EXCL semantics on
    // dangling final symlinks.
    @Test
    public void testPathOpenCreateFollowsDanglingFinalSymlinks() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            assumeSymbolicLinksSupported(tempRoot);
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Path targetsDirectory = Files.createDirectory(preopenedDirectory.resolve("targets"));
            Path createTarget = targetsDirectory.resolve("created.txt");
            Path exclTarget = targetsDirectory.resolve("excl.txt");
            Files.createSymbolicLink(preopenedDirectory.resolve("create-link"), Path.of("targets", "created.txt"));
            Files.createSymbolicLink(preopenedDirectory.resolve("excl-link"), Path.of("targets", "excl.txt"));

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_open"
                                (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) "create-link")
                              (data (i32.const 16) "excl-link")
                              (export "memory" (memory 0))
                              (func (export "createThroughDanglingLink") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 1)   ;; dirflags: LOOKUP_SYMLINK_FOLLOW
                                  (i32.const 0)   ;; path pointer: "create-link"
                                  (i32.const 11)  ;; path length
                                  (i32.const 1)   ;; oflags: CREAT
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                ))
                              (func (export "createExclusiveThroughDanglingLink") (result i32)
                                (call $path_open
                                  (i32.const 3)   ;; fd
                                  (i32.const 1)   ;; dirflags: LOOKUP_SYMLINK_FOLLOW
                                  (i32.const 16)  ;; path pointer: "excl-link"
                                  (i32.const 9)   ;; path length
                                  (i32.const 5)   ;; oflags: CREAT | EXCL
                                  (i64.const 0)   ;; rights base: none
                                  (i64.const 0)   ;; rights inheriting: none
                                  (i32.const 0)   ;; fdflags: none
                                  (i32.const 64)  ;; fd address
                                )))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                assertEquals(Errno.Success.ordinal(), exports.getMember("createThroughDanglingLink").execute().asInt());
                assertEquals(Errno.Exist.ordinal(), exports.getMember("createExclusiveThroughDanglingLink").execute().asInt());
            }

            assertTrue(Files.exists(createTarget));
            assertEquals(false, Files.exists(exclTarget));
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Verifies that path_filestat_get inspects the final symlink itself unless follow is requested,
    // including for dangling final links.
    @Test
    public void testPathFilestatGetDoesNotFollowFinalSymlinkByDefault() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            assumeSymbolicLinksSupported(tempRoot);
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Path outsideDirectory = Files.createDirectory(tempRoot.resolve("outside"));
            Path outsideTarget = outsideDirectory.resolve("secret.txt");
            Path missingTarget = preopenedDirectory.resolve("missing.txt");
            Files.writeString(outsideTarget, "secret", StandardCharsets.UTF_8);
            Files.createSymbolicLink(preopenedDirectory.resolve("final-link"), outsideTarget.toAbsolutePath());
            Files.createSymbolicLink(preopenedDirectory.resolve("dangling-link"), missingTarget.toAbsolutePath());

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_filestat_get"
                                (func $path_filestat_get (param i32 i32 i32 i32 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) "final-link")
                              (data (i32.const 16) "dangling-link")
                              (export "memory" (memory 0))
                              (func (export "nofollowOutside") (result i32) (local $ret i32)
                                (local.set $ret
                                  (call $path_filestat_get
                                    (i32.const 3)   ;; fd
                                    (i32.const 0)   ;; flags: none
                                    (i32.const 0)   ;; path pointer: "final-link"
                                    (i32.const 10)  ;; path length
                                    (i32.const 32)  ;; result address
                                  ))
                                (if (i32.ne (local.get $ret) (i32.const 0))
                                  (then (return (local.get $ret))))
                                (i32.load8_u (i32.const 48)))
                              (func (export "follow") (result i32)
                                (call $path_filestat_get
                                  (i32.const 3)   ;; fd
                                  (i32.const 1)   ;; flags: LOOKUP_SYMLINK_FOLLOW
                                  (i32.const 0)   ;; path pointer: "final-link"
                                  (i32.const 10)  ;; path length
                                  (i32.const 32)  ;; result address
                                )
                                )
                              (func (export "nofollowDangling") (result i32) (local $ret i32)
                                (local.set $ret
                                  (call $path_filestat_get
                                    (i32.const 3)   ;; fd
                                    (i32.const 0)   ;; flags: none
                                    (i32.const 16)  ;; path pointer: "dangling-link"
                                    (i32.const 13)  ;; path length
                                    (i32.const 32)  ;; result address
                                  ))
                                (if (i32.ne (local.get $ret) (i32.const 0))
                                  (then (return (local.get $ret))))
                                (i32.load8_u (i32.const 48)))
                              (func (export "followDangling") (result i32)
                                (call $path_filestat_get
                                  (i32.const 3)   ;; fd
                                  (i32.const 1)   ;; flags: LOOKUP_SYMLINK_FOLLOW
                                  (i32.const 16)  ;; path pointer: "dangling-link"
                                  (i32.const 13)  ;; path length
                                  (i32.const 32)  ;; result address
                                )
                                ))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                assertEquals(Filetype.SymbolicLink.ordinal(), exports.getMember("nofollowOutside").execute().asInt());
                assertEquals(Errno.Noent.ordinal(), exports.getMember("follow").execute().asInt());
                assertEquals(Filetype.SymbolicLink.ordinal(), exports.getMember("nofollowDangling").execute().asInt());
                assertEquals(Errno.Noent.ordinal(), exports.getMember("followDangling").execute().asInt());
            }
        } finally {
            deleteTree(tempRoot);
        }
    }

    /**
     * Verifies that {@code fd_filestat_set_times} and {@code path_filestat_set_times} return
     * {@link Errno#Inval} without changing either timestamp when a request specifies both an
     * explicit time and {@code NOW} for the same timestamp. In contrast, {@code ATIM_NOW} and
     * {@code MTIM_NOW} together must succeed and update both the access and modification times.
     */
    @Test
    public void testFilestatSetTimesFlags() throws IOException, InterruptedException {
        ByteSequence binary = ByteSequence.create(compileWat("main", """
                        (module
                          (import "wasi_snapshot_preview1" "path_open"
                            (func $open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                          (import "wasi_snapshot_preview1" "fd_filestat_set_times"
                            (func $fd (param i32 i64 i64 i32) (result i32)))
                          (import "wasi_snapshot_preview1" "path_filestat_set_times"
                            (func $path (param i32 i32 i32 i32 i64 i64 i32) (result i32)))
                          (memory (export "memory") 1)
                          (data (i32.const 0) "file.txt")
                          (func (export "open") (param $rights i64) (result i32)
                            (call $open (i32.const 3) (i32.const 0) (i32.const 0) (i32.const 8) (i32.const 0)
                              (local.get $rights) (i64.const 0) (i32.const 0) (i32.const 8)))
                          (func (export "fd") (param $flags i32) (result i32)
                            (call $fd (i32.load (i32.const 8)) (i64.const 0) (i64.const 0) (local.get $flags)))
                          (func (export "path") (param $flags i32) (result i32)
                            (call $path (i32.const 3) (i32.const 0) (i32.const 0) (i32.const 8)
                              (i64.const 0) (i64.const 0) (local.get $flags))))
                        """));
        Path preopen = Files.createTempDirectory("wasi-set-times-");
        try (Context context = contextForPreopenedDirectory(preopen)) {
            Path file = Files.createFile(preopen.resolve("file.txt"));
            BasicFileAttributeView attributes = Files.getFileAttributeView(file, BasicFileAttributeView.class);
            Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
            assertEquals(Errno.Success.ordinal(), exports.getMember("open").execute(flags(Rights.FdFilestatSetTimes)).asInt());
            final int conflictingAtim = flagsShort(Fstflags.Atim, Fstflags.AtimNow, Fstflags.Mtim);
            final int conflictingMtim = flagsShort(Fstflags.Atim, Fstflags.Mtim, Fstflags.MtimNow);
            final int bothNow = flagsShort(Fstflags.AtimNow, Fstflags.MtimNow);
            for (String name : new String[]{"fd", "path"}) {
                Value setTimes = exports.getMember(name);
                attributes.setTimes(FileTime.from(2, TimeUnit.DAYS), FileTime.from(1, TimeUnit.DAYS), null);
                BasicFileAttributes before = attributes.readAttributes();
                for (int conflictingFlags : new int[]{conflictingAtim, conflictingMtim}) {
                    assertEquals(Errno.Inval.ordinal(), setTimes.execute(conflictingFlags).asInt());
                    BasicFileAttributes after = attributes.readAttributes();
                    assertEquals(before.lastModifiedTime(), after.lastModifiedTime());
                    assertEquals(before.lastAccessTime(), after.lastAccessTime());
                }
                assertEquals(Errno.Success.ordinal(), setTimes.execute(bothNow).asInt());
                BasicFileAttributes after = attributes.readAttributes();
                assertNotEquals(before.lastModifiedTime(), after.lastModifiedTime());
                assertNotEquals(before.lastAccessTime(), after.lastAccessTime());
            }
        } finally {
            deleteTree(preopen);
        }
    }

    // Verifies that path_filestat_set_times does not mutate the final symlink target by default.
    @Test
    public void testPathFilestatSetTimesDoesNotMutateSymlinkTargetByDefault() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            assumeSymbolicLinksSupported(tempRoot);
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Path outsideDirectory = Files.createDirectory(tempRoot.resolve("outside"));
            Path outsideTarget = outsideDirectory.resolve("secret.txt");
            Files.writeString(outsideTarget, "secret", StandardCharsets.UTF_8);
            FileTime initialTime = FileTime.from(1_000_000L, TimeUnit.MILLISECONDS);
            Files.setLastModifiedTime(outsideTarget, initialTime);
            FileTime observedInitialTime = Files.getLastModifiedTime(outsideTarget);
            Files.createSymbolicLink(preopenedDirectory.resolve("final-link"), outsideTarget.toAbsolutePath());

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_filestat_set_times"
                                (func $path_filestat_set_times (param i32 i32 i32 i32 i64 i64 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) "final-link")
                              (export "memory" (memory 0))
                              (func (export "nofollow") (result i32)
                                (call $path_filestat_set_times
                                  (i32.const 3)               ;; fd
                                  (i32.const 0)               ;; flags: none
                                  (i32.const 0)               ;; path pointer: "final-link"
                                  (i32.const 10)              ;; path length
                                  (i64.const 0)               ;; atim
                                  (i64.const 9000000000000)   ;; mtim
                                  (i32.const 4)               ;; fstflags: MTIM
                                )))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                exports.getMember("nofollow").execute();
            }

            assertEquals(observedInitialTime.to(TimeUnit.MILLISECONDS), Files.getLastModifiedTime(outsideTarget).to(TimeUnit.MILLISECONDS));
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Verifies that path_unlink_file removes the symlink itself instead of its target.
    @Test
    public void testPathUnlinkFileUnlinksFinalSymlinkWithoutTouchingTarget() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            assumeSymbolicLinksSupported(tempRoot);
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Path outsideDirectory = Files.createDirectory(tempRoot.resolve("outside"));
            Path outsideTarget = outsideDirectory.resolve("secret.txt");
            Path symlink = preopenedDirectory.resolve("final-link");
            Files.writeString(outsideTarget, "secret", StandardCharsets.UTF_8);
            Files.createSymbolicLink(symlink, outsideTarget.toAbsolutePath());

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_unlink_file"
                                (func $path_unlink_file (param i32 i32 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) "final-link")
                              (export "memory" (memory 0))
                              (func (export "unlink") (result i32)
                                (call $path_unlink_file
                                  (i32.const 3)   ;; fd
                                  (i32.const 0)   ;; path pointer: "final-link"
                                  (i32.const 10)  ;; path length
                                )))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                assertEquals(Errno.Success.ordinal(), exports.getMember("unlink").execute().asInt());
            }

            assertEquals(false, Files.exists(symlink, LinkOption.NOFOLLOW_LINKS));
            assertTrue(Files.exists(outsideTarget));
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Verifies that path_remove_directory rejects a final symlink instead of acting on its target.
    @Test
    public void testPathRemoveDirectoryRejectsFinalSymlinkToDirectory() throws IOException, InterruptedException {
        Path tempRoot = Files.createTempDirectory("gr-75058-");
        try {
            assumeSymbolicLinksSupported(tempRoot);
            Path preopenedDirectory = Files.createDirectory(tempRoot.resolve("preopen"));
            Path outsideDirectory = Files.createDirectory(tempRoot.resolve("outside"));
            Path outsideTarget = Files.createDirectory(outsideDirectory.resolve("target-dir"));
            Path symlink = preopenedDirectory.resolve("final-link");
            Files.createSymbolicLink(symlink, outsideTarget.toAbsolutePath());

            ByteSequence binary = ByteSequence.create(compileWat("main", """
                            (module
                              (import "wasi_snapshot_preview1" "path_remove_directory"
                                (func $path_remove_directory (param i32 i32 i32) (result i32)))
                              (memory 1)
                              (data (i32.const 0) "final-link")
                              (export "memory" (memory 0))
                              (func (export "remove") (result i32)
                                (call $path_remove_directory
                                  (i32.const 3)   ;; fd
                                  (i32.const 0)   ;; path pointer: "final-link"
                                  (i32.const 10)  ;; path length
                                )))
                            """));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(Source.newBuilder(WasmLanguage.ID, binary, "main").build()).newInstance().getMember("exports");
                assertEquals(Errno.Notdir.ordinal(), exports.getMember("remove").execute().asInt());
            }

            assertTrue(Files.exists(symlink, LinkOption.NOFOLLOW_LINKS));
            assertTrue(Files.exists(outsideTarget));
        } finally {
            deleteTree(tempRoot);
        }
    }

    // Given a preopened directory without path_create_file,
    // when the guest calls path_open with O_CREAT,
    // then path_open fails with ENOTCAPABLE and does not create the file.
    // Likewise, without path_filestat_set_size, path_open with O_TRUNC must not truncate the file.
    @Test
    public void testPathOpenChecksCreateFileAndFilestatSetSizeRights() throws IOException, InterruptedException {
        Path preopenedDirectory = Files.createTempDirectory("gh-15463-");
        Path oldFile = preopenedDirectory.resolve("old.txt");
        Path newFile = preopenedDirectory.resolve("new.txt");
        Files.writeString(oldFile, "0123456789", StandardCharsets.UTF_8);
        try {
            Source source = Source.newBuilder(WasmLanguage.ID, ByteSequence.create(compileWat("main", PATH_OPEN_RIGHTS_WAT)), "main").build();

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(source).newInstance().getMember("exports");
                assertEquals(Errno.Notcapable.ordinal(), exports.getMember("createWithoutPathCreateFile").execute().asInt());
            }
            assertEquals(false, Files.exists(newFile));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(source).newInstance().getMember("exports");
                assertEquals(Errno.Notcapable.ordinal(), exports.getMember("truncateWithoutPathFilestatSetSize").execute().asInt());
            }
            assertEquals(10, Files.size(oldFile));

            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(source).newInstance().getMember("exports");
                assertEquals(Errno.Success.ordinal(), exports.getMember("openWithRights").execute(16, 7, 1).asInt());
                assertEquals(Errno.Success.ordinal(), exports.getMember("openWithRights").execute(0, 7, 8).asInt());
            }
            assertTrue(Files.exists(newFile));
            assertEquals(0, Files.size(oldFile));
        } finally {
            deleteTree(preopenedDirectory);
        }
    }

    // Given a file descriptor with fd_read but without fd_seek,
    // when the guest calls fd_pread,
    // then fd_pread fails with ENOTCAPABLE. Likewise fd_pwrite requires both fd_write and fd_seek.
    @Test
    public void testPreadAndPwriteRequireFdSeekRight() throws IOException, InterruptedException {
        Path preopenedDirectory = Files.createTempDirectory("gh-15463-");
        Path file = preopenedDirectory.resolve("old.txt");
        Files.writeString(file, "0123456789", StandardCharsets.UTF_8);
        try {
            Source source = Source.newBuilder(WasmLanguage.ID, ByteSequence.create(compileWat("main", PREAD_PWRITE_RIGHTS_WAT)), "main").build();
            long read = flags(Rights.FdRead);
            long write = flags(Rights.FdWrite);
            long seek = flags(Rights.FdSeek);
            try (Context context = contextForPreopenedDirectory(preopenedDirectory)) {
                Value exports = context.eval(source).newInstance().getMember("exports");
                assertEquals(Errno.Notcapable.ordinal(), exports.getMember("preadWithRights").execute(read).asInt());
                assertEquals(Errno.Success.ordinal(), exports.getMember("preadWithRights").execute(read | seek).asInt());
                assertEquals(Errno.Notcapable.ordinal(), exports.getMember("pwriteWithRights").execute(write).asInt());
                assertEquals("0123456789", Files.readString(file));
                assertEquals(Errno.Success.ordinal(), exports.getMember("pwriteWithRights").execute(write | seek).asInt());
            }
        } finally {
            deleteTree(preopenedDirectory);
        }
    }

    private static final String PATH_OPEN_RIGHTS_WAT = """
                    (module
                      (import "wasi_snapshot_preview1" "fd_fdstat_get"
                        (func $fd_fdstat_get (param i32 i32) (result i32)))
                      (import "wasi_snapshot_preview1" "fd_fdstat_set_rights"
                        (func $fd_fdstat_set_rights (param i32 i64 i64) (result i32)))
                      (import "wasi_snapshot_preview1" "path_open"
                        (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                      (memory 1)
                      (data (i32.const 0) "old.txt")
                      (data (i32.const 16) "new.txt")
                      (export "memory" (memory 0))
                      (func $open (param $path i32) (param $pathLength i32) (param $oflags i32) (result i32)
                        (call $path_open
                          (i32.const 3)            ;; preopened directory
                          (i32.const 0)            ;; dirflags
                          (local.get $path)        ;; path pointer
                          (local.get $pathLength)  ;; path length
                          (local.get $oflags)      ;; oflags
                          (i64.const 0)            ;; child rights base
                          (i64.const 0)            ;; child rights inheriting
                          (i32.const 0)            ;; fdflags
                          (i32.const 96)           ;; fd address
                        ))
                      (func $openWithoutRight (param $path i32) (param $pathLength i32) (param $oflags i32) (param $right i64) (result i32)
                        (if (i32.ne (call $fd_fdstat_get (i32.const 3) (i32.const 64)) (i32.const 0))
                          (then (return (i32.const -1))))
                        ;; fdstat layout: fs_rights_base at offset 8, fs_rights_inheriting at offset 16
                        (if (i32.ne
                              (call $fd_fdstat_set_rights
                                (i32.const 3)
                                (i64.and (i64.load (i32.const 72)) (i64.xor (local.get $right) (i64.const -1)))
                                (i64.load (i32.const 80)))
                              (i32.const 0))
                          (then (return (i32.const -2))))
                        (call $open (local.get $path) (local.get $pathLength) (local.get $oflags)))
                      (func (export "createWithoutPathCreateFile") (result i32)
                        (call $openWithoutRight (i32.const 16) (i32.const 7) (i32.const 1) (i64.const 1024)))
                      (func (export "truncateWithoutPathFilestatSetSize") (result i32)
                        (call $openWithoutRight (i32.const 0) (i32.const 7) (i32.const 8) (i64.const 524288)))
                      (func (export "openWithRights") (param $path i32) (param $pathLength i32) (param $oflags i32) (result i32)
                        (call $open (local.get $path) (local.get $pathLength) (local.get $oflags))))
                    """;

    private static final String PREAD_PWRITE_RIGHTS_WAT = """
                    (module
                      (import "wasi_snapshot_preview1" "path_open"
                        (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                      (import "wasi_snapshot_preview1" "fd_pread"
                        (func $fd_pread (param i32 i32 i32 i64 i32) (result i32)))
                      (import "wasi_snapshot_preview1" "fd_pwrite"
                        (func $fd_pwrite (param i32 i32 i32 i64 i32) (result i32)))
                      (memory 1)
                      (data (i32.const 0) "old.txt")
                      (data (i32.const 128) "x")
                      (export "memory" (memory 0))
                      (func $prepare (param $rights i64) (result i32)
                        (local $result i32)
                        (local.set $result
                          (call $path_open
                            (i32.const 3)          ;; preopened directory
                            (i32.const 0)          ;; dirflags
                            (i32.const 0)          ;; path pointer: "old.txt"
                            (i32.const 7)          ;; path length
                            (i32.const 0)          ;; oflags
                            (local.get $rights)    ;; child rights base
                            (i64.const 0)          ;; child rights inheriting
                            (i32.const 0)          ;; fdflags
                            (i32.const 96)         ;; fd address
                          ))
                        (if (i32.ne (local.get $result) (i32.const 0))
                          (then (return (local.get $result))))
                        (i32.store (i32.const 100) (i32.const 128)) ;; iov base
                        (i32.store (i32.const 104) (i32.const 1))   ;; iov length
                        (i32.const 0))
                      (func (export "preadWithRights") (param $rights i64) (result i32)
                        (local $result i32)
                        (local.set $result (call $prepare (local.get $rights)))
                        (if (i32.ne (local.get $result) (i32.const 0))
                          (then (return (local.get $result))))
                        (call $fd_pread
                          (i32.load (i32.const 96)) ;; fd
                          (i32.const 100)           ;; iovs
                          (i32.const 1)             ;; iovs length
                          (i64.const 4)             ;; offset
                          (i32.const 108)           ;; nread address
                        ))
                      (func (export "pwriteWithRights") (param $rights i64) (result i32)
                        (local $result i32)
                        (local.set $result (call $prepare (local.get $rights)))
                        (if (i32.ne (local.get $result) (i32.const 0))
                          (then (return (local.get $result))))
                        (call $fd_pwrite
                          (i32.load (i32.const 96)) ;; fd
                          (i32.const 100)           ;; iovs
                          (i32.const 1)             ;; iovs length
                          (i64.const 4)             ;; offset
                          (i32.const 108)           ;; nwritten address
                        )))
                    """;

    private static final String FD_READDIR_WAT = """
                    (module
                      (import "wasi_snapshot_preview1" "path_open"
                        (func $path_open (param i32 i32 i32 i32 i32 i64 i64 i32 i32) (result i32)))
                      (import "wasi_snapshot_preview1" "fd_readdir"
                        (func $fd_readdir (param i32 i32 i32 i64 i32) (result i32)))
                      (memory 1)
                      (data (i32.const 8) "\\03\\00\\00\\00")  ;; fd to read: the preopened directory
                      (data (i32.const 64) "subdir")
                      (export "memory" (memory 0))
                      (func (export "open") (param $oflags i32) (param $rights i64) (result i32)
                        (call $path_open
                          (i32.const 3)            ;; fd
                          (i32.const 1)            ;; dirflags: symlink follow
                          (i32.const 64)           ;; path pointer: "subdir"
                          (i32.const 6)            ;; path length
                          (local.get $oflags)      ;; oflags
                          (local.get $rights)      ;; rights base
                          (local.get $rights)      ;; rights inheriting
                          (i32.const 0)            ;; fdflags: none
                          (i32.const 8)            ;; fd address
                        ))
                      (func (export "readdir") (param $cookie i64) (result i32)
                        (call $fd_readdir
                          (i32.load (i32.const 8)) ;; fd
                          (i32.const 1024)         ;; buf
                          (i32.const 4096)         ;; buf length
                          (local.get $cookie)      ;; cookie
                          (i32.const 0)            ;; bufused address
                        ))
                      (func (export "load8") (param $address i32) (result i32)
                        (i32.load8_u (local.get $address)))
                      (func (export "load32") (param $address i32) (result i32)
                        (i32.load (local.get $address))))
                    """;

    // Rights requested by Go's wasip1 os.Open for O_RDONLY: file rights only, without fd_readdir.
    private static final long FILE_READ_RIGHTS = (1L << Rights.FdRead.ordinal()) | (1L << Rights.FdSeek.ordinal()) | (1L << Rights.FdTell.ordinal());
    private static final long DIRECTORY_READ_RIGHTS = 1L << Rights.FdReaddir.ordinal();
    private static final int OFLAGS_DIRECTORY = 1 << Oflags.Directory.ordinal();

    // Given a preopen whose guest path does not exist on the host,
    // when the guest reads the preopened directory,
    // then the entries of the mapped host directory are returned instead of EIO.
    @Test
    public void testFdReaddirListsHostDirectoryOfPreopenWithRelativeGuestPath() throws IOException, InterruptedException {
        assertFdReaddirListsHostDirectoryOfPreopen("test");
    }

    // Given a preopen mapped to the guest root,
    // when the guest reads the preopened directory,
    // then the entries of the mapped host directory are returned, not those of the host root.
    @Test
    public void testFdReaddirListsHostDirectoryOfPreopenWithGuestRoot() throws IOException, InterruptedException {
        assertFdReaddirListsHostDirectoryOfPreopen("/");
    }

    // Given a cookie past the "." and ".." entries,
    // when the guest reads the preopened directory,
    // then only the host directory's own entries are returned.
    @Test
    public void testFdReaddirHonorsCookie() throws IOException, InterruptedException {
        Path preopenedDirectory = createDirectoryWithFileAndSubdirectory();
        try (Context context = contextForPreopenedDirectory("/", preopenedDirectory)) {
            Value exports = context.eval(fdReaddirSource()).newInstance().getMember("exports");
            assertEquals(Errno.Success.ordinal(), exports.getMember("readdir").execute(2L).asInt());
            assertEquals(Map.of(
                            "file.txt", Filetype.RegularFile.ordinal(),
                            "subdir", Filetype.Directory.ordinal()), readDirents(exports));
        } finally {
            deleteTree(preopenedDirectory);
        }
    }

    // Given a directory inside the preopen,
    // when the guest opens it without O_DIRECTORY and with file rights (like Go's os.Open does),
    // then path_open fails with EISDIR instead of EIO, so the guest can retry with O_DIRECTORY.
    @Test
    public void testPathOpenOfDirectoryWithoutDirectoryFlagReturnsIsdir() throws IOException, InterruptedException {
        Path preopenedDirectory = createDirectoryWithFileAndSubdirectory();
        try (Context context = contextForPreopenedDirectory("/", preopenedDirectory)) {
            Value exports = context.eval(fdReaddirSource()).newInstance().getMember("exports");
            assertEquals(Errno.Isdir.ordinal(), exports.getMember("open").execute(0, FILE_READ_RIGHTS).asInt());
        } finally {
            deleteTree(preopenedDirectory);
        }
    }

    // Given a subdirectory opened with O_DIRECTORY,
    // when the guest reads the new directory fd,
    // then the entries of the corresponding host subdirectory are returned.
    @Test
    public void testFdReaddirListsHostDirectoryOfDirectoryOpenedWithPathOpen() throws IOException, InterruptedException {
        Path preopenedDirectory = createDirectoryWithFileAndSubdirectory();
        Files.writeString(preopenedDirectory.resolve("subdir").resolve("nested.txt"), "nested", StandardCharsets.UTF_8);
        try (Context context = contextForPreopenedDirectory("/", preopenedDirectory)) {
            Value exports = context.eval(fdReaddirSource()).newInstance().getMember("exports");
            assertEquals(Errno.Success.ordinal(), exports.getMember("open").execute(OFLAGS_DIRECTORY, DIRECTORY_READ_RIGHTS).asInt());
            assertEquals(Errno.Success.ordinal(), exports.getMember("readdir").execute(0L).asInt());
            assertEquals(Map.of(
                            ".", Filetype.Directory.ordinal(),
                            "..", Filetype.Directory.ordinal(),
                            "nested.txt", Filetype.RegularFile.ordinal()), readDirents(exports));
        } finally {
            deleteTree(preopenedDirectory);
        }
    }

    private static void assertFdReaddirListsHostDirectoryOfPreopen(String guestPath) throws IOException, InterruptedException {
        Path preopenedDirectory = createDirectoryWithFileAndSubdirectory();
        try (Context context = contextForPreopenedDirectory(guestPath, preopenedDirectory)) {
            Value exports = context.eval(fdReaddirSource()).newInstance().getMember("exports");
            assertEquals(Errno.Success.ordinal(), exports.getMember("readdir").execute(0L).asInt());
            assertEquals(Map.of(
                            ".", Filetype.Directory.ordinal(),
                            "..", Filetype.Directory.ordinal(),
                            "file.txt", Filetype.RegularFile.ordinal(),
                            "subdir", Filetype.Directory.ordinal()), readDirents(exports));
        } finally {
            deleteTree(preopenedDirectory);
        }
    }

    private static Path createDirectoryWithFileAndSubdirectory() throws IOException {
        Path directory = Files.createTempDirectory("gh-14882-");
        Files.writeString(directory.resolve("file.txt"), "content", StandardCharsets.UTF_8);
        Files.createDirectory(directory.resolve("subdir"));
        return directory;
    }

    private static Source fdReaddirSource() throws IOException, InterruptedException {
        return Source.newBuilder(WasmLanguage.ID, ByteSequence.create(compileWat("main", FD_READDIR_WAT)), "main").build();
    }

    /**
     * Decodes the dirents written by {@code fd_readdir} at address 1024 into a map from name to
     * file type. The number of bytes written is stored at address 0.
     */
    private static Map<String, Integer> readDirents(Value exports) {
        Value load8 = exports.getMember("load8");
        Value load32 = exports.getMember("load32");
        int end = 1024 + load32.execute(0).asInt();
        Map<String, Integer> entries = new TreeMap<>();
        int address = 1024;
        while (address < end) {
            int nameLength = load32.execute(address + 16).asInt();
            int fileType = load8.execute(address + 20).asInt();
            byte[] name = new byte[nameLength];
            for (int i = 0; i < nameLength; i++) {
                name[i] = (byte) load8.execute(address + 24 + i).asInt();
            }
            entries.put(new String(name, StandardCharsets.UTF_8), fileType);
            address += 24 + nameLength;
        }
        return entries;
    }

    private static Context contextForPreopenedDirectory(Path preopenedDirectory) {
        return contextForPreopenedDirectory("test", preopenedDirectory);
    }

    private static Context contextForPreopenedDirectory(String guestPath, Path preopenedDirectory) {
        Context.Builder contextBuilder = Context.newBuilder(WasmLanguage.ID);
        contextBuilder.allowExperimentalOptions(true);
        contextBuilder.allowIO(IOAccess.ALL);
        contextBuilder.option("wasm.Builtins", "wasi_snapshot_preview1");
        contextBuilder.option("wasm.WasiMapDirs", guestPath + "::" + preopenedDirectory.toAbsolutePath());
        return contextBuilder.build();
    }

    private static void assumeSymbolicLinksSupported(Path tempRoot) throws IOException {
        Path target = Files.createFile(tempRoot.resolve("symlink-target"));
        Path link = tempRoot.resolve("symlink-link");
        try {
            Files.createSymbolicLink(link, target.getFileName());
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            Assume.assumeTrue("symbolic links are not supported in this environment", false);
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(target);
        }
    }

    private static void deleteTree(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
