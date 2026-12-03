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
package com.oracle.truffle.espresso.engine.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Contexts on a shared {@link Engine} must each see the boot classes of their own
 * {@code java.BootClasspathPrepend} / {@code java.BootClasspathAppend}, see GH-15255.
 */
public class SharedEngineBootClasspathTest {

    private static Path tmp;
    private static Path overlay1;
    private static Path overlay2;

    @BeforeClass
    public static void compileOverlays() throws IOException {
        tmp = Files.createTempDirectory("espresso-boot-overlay");
        overlay1 = compileMarker(1);
        overlay2 = compileMarker(2);
    }

    @AfterClass
    public static void deleteOverlays() throws IOException {
        if (tmp != null) {
            try (var paths = Files.walk(tmp)) {
                paths.sorted((a, b) -> b.compareTo(a)).forEach(p -> p.toFile().delete());
            }
        }
    }

    private static Path compileMarker(int value) throws IOException {
        Path src = tmp.resolve("src" + value).resolve("probe").resolve("BootMarker.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package probe; public class BootMarker { public static int value() { return " + value + "; } }", StandardCharsets.UTF_8);
        Path out = tmp.resolve("overlay" + value);
        Files.createDirectories(out);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "--release", "17", "-d", out.toString(), src.toString()));
        return out;
    }

    private static int markerValue(Engine engine, String bootOption, Path overlay) {
        try (Context context = Context.newBuilder("java").engine(engine).allowExperimentalOptions(true).allowIO(IOAccess.ALL).allowCreateThread(true) //
                        .option("java.JavaHome", System.getProperty("java.home")) //
                        .option(bootOption, overlay.toString()) //
                        .build()) {
            Value marker = context.getBindings("java").getMember("probe.BootMarker");
            assertTrue("BootMarker must be defined by the boot loader", marker.getMember("class").invokeMember("getClassLoader").isNull());
            return marker.invokeMember("value").asInt();
        }
    }

    private static void assertEachContextSeesItsOwnOverlay(String bootOption) {
        try (Engine engine = Engine.create("java")) {
            assertEquals(1, markerValue(engine, bootOption, overlay1));
            assertEquals(2, markerValue(engine, bootOption, overlay2));
        }
    }

    @Test
    public void bootClasspathPrependOnSharedEngine() {
        assertEachContextSeesItsOwnOverlay("java.BootClasspathPrepend");
    }

    @Test
    public void bootClasspathAppendOnSharedEngine() {
        assertEachContextSeesItsOwnOverlay("java.BootClasspathAppend");
    }
}
