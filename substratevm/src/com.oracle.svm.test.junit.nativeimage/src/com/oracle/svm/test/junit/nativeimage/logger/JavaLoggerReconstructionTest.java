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
package com.oracle.svm.test.junit.nativeimage.logger;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks that the {@code java.util.logging} loggers in the image heap depend neither on the garbage
 * collector of the image builder nor on the order in which the loggers were created.
 */
@NativeImageBuildArgs({
                "--features=com.oracle.svm.test.junit.nativeimage.logger.JavaLoggerReconstructionTest$TestFeature",
                "--add-opens=java.logging/java.util.logging=ALL-UNNAMED"
})
public class JavaLoggerReconstructionTest {
    private static final String PREFIX = "com.oracle.svm.test.junit.nativeimage.logger.JavaLoggerReconstructionTest";
    private static final String UNREACHABLE_LOGGER_NAME = PREFIX + ".unreachable";

    public static class TestFeature implements Feature {
        /** Not reachable in the image, but cannot be garbage collected in the image builder. */
        private static Logger unreachableLogger;

        @Override
        public void beforeAnalysis(BeforeAnalysisAccess access) {
            unreachableLogger = Logger.getLogger(UNREACHABLE_LOGGER_NAME);
            Assert.assertSame(unreachableLogger, LogManager.getLogManager().getLogger(UNREACHABLE_LOGGER_NAME));

            RuntimeClassInitialization.initializeAtBuildTime(BuildTimeLoggers.class);
            Field kidsField = ReflectionUtil.lookupField(Logger.class, "kids");
            Assert.assertEquals(List.of("unreachable", "c", "a", "b"), kidNames(kidsField, BuildTimeLoggers.PARENT));
            RuntimeReflection.register(kidsField);
        }
    }

    private static final class BuildTimeLoggers {
        static final Logger PARENT = Logger.getLogger(PREFIX);
        static final Logger C = Logger.getLogger(PREFIX + ".c");
        static final Logger A = Logger.getLogger(PREFIX + ".a");
        static final Logger B = Logger.getLogger(PREFIX + ".b");
    }

    @Test
    public void testUnreachableLoggerIsNotInImageHeap() {
        Assert.assertNull(LogManager.getLogManager().getLogger(UNREACHABLE_LOGGER_NAME));
    }

    @Test
    public void testReferencedLoggersAreReachableAndOrderedByName() throws ReflectiveOperationException {
        Field kidsField = Logger.class.getDeclaredField("kids");
        kidsField.setAccessible(true);
        Assert.assertEquals(List.of("a", "b", "c"), kidNames(kidsField, BuildTimeLoggers.PARENT));
    }

    @Test
    public void testReachableLoggersArePreserved() {
        for (Logger logger : List.of(BuildTimeLoggers.PARENT, BuildTimeLoggers.A, BuildTimeLoggers.B, BuildTimeLoggers.C)) {
            Assert.assertSame(logger, LogManager.getLogManager().getLogger(logger.getName()));
            Assert.assertSame(logger, Logger.getLogger(logger.getName()));
        }
    }

    @Test
    public void testLevelIsPropagated() {
        Assert.assertFalse(BuildTimeLoggers.A.isLoggable(Level.FINE));
        BuildTimeLoggers.PARENT.setLevel(Level.FINE);
        try {
            Assert.assertTrue(BuildTimeLoggers.A.isLoggable(Level.FINE));
        } finally {
            BuildTimeLoggers.PARENT.setLevel(null);
        }
        Assert.assertFalse(BuildTimeLoggers.A.isLoggable(Level.FINE));
    }

    private static List<String> kidNames(Field kidsField, Logger parent) {
        List<?> kids;
        try {
            kids = (List<?>) kidsField.get(parent);
        } catch (IllegalAccessException e) {
            throw new AssertionError("Failed to read the children of a logger", e);
        }
        List<String> names = new ArrayList<>();
        for (Object ref : kids) {
            Logger logger = (Logger) ((Reference<?>) ref).get();
            names.add(logger == null ? "(cleared)" : logger.getName().substring(PREFIX.length() + 1));
        }
        return names;
    }
}
