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
package com.oracle.svm.test.junit.nativeimage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.c.CContext;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.hosted.Feature;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.FeatureImpl.BeforeAnalysisAccessImpl;
import com.oracle.svm.hosted.GuestTypes;
import com.oracle.svm.test.api.NativeImageBuildArgs;

import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Checks that the order of the native libraries passed to the linker does not depend on the order
 * in which the builder loads the application classes, nor on the identity of the directives.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.NativeLibraryOrderTest$TestFeature")
public class NativeLibraryOrderTest {

    public static class TestFeature implements Feature {
        @Override
        public void beforeAnalysis(BeforeAnalysisAccess a) {
            BeforeAnalysisAccessImpl access = (BeforeAnalysisAccessImpl) a;
            GuestTypes guestTypes = access.getImageClassLoader().guestTypes;

            List<String> types = guestTypes.findAnnotatedTypes(CContext.class, false).stream().map(ResolvedJavaType::getName).toList();
            assertSorted("Annotated types", types);
            List<String> methodHolders = guestTypes.findAnnotatedMethods(CFunction.class).stream().map(ResolvedJavaMethod::getDeclaringClass).map(ResolvedJavaType::getName).toList();
            assertSorted("Classes of annotated methods", methodHolders);

            if (PosixOnlyDirectives.supported()) {
                List<String> libraries = List.copyOf(access.getNativeLibraries().getLibraries());
                List<String> expected = List.of("m", "dl", "pthread", "dl", "m", "pthread");
                Assert.assertTrue("Libraries of the directives must be in the order of the classes that use them: " + libraries, Collections.indexOfSubList(libraries, expected) >= 0);
            }
        }

        private static void assertSorted(String message, List<String> actual) {
            Assert.assertTrue(message + " expected", actual.size() > 1);
            List<String> expected = new ArrayList<>(actual);
            Collections.sort(expected);
            Assert.assertEquals(message, expected, actual);
        }
    }

    @Test
    public void testFeature() {
        /* All checks are done by the feature when the image is built. */
    }

    /** Directives that add a library that is available on all supported POSIX platforms. */
    abstract static class PosixOnlyDirectives implements CContext.Directives {
        private final String library;

        PosixOnlyDirectives(String library) {
            this.library = library;
        }

        static boolean supported() {
            return Platform.includedIn(Platform.LINUX.class) || Platform.includedIn(Platform.DARWIN.class);
        }

        @Override
        public boolean isInConfiguration() {
            return supported();
        }

        @Override
        public List<String> getLibraries() {
            return List.of(library);
        }
    }

    static class Directives1 extends PosixOnlyDirectives {
        Directives1() {
            super("m");
        }
    }

    @CContext(Directives1.class)
    static class Functions1 {
        @CFunction
        static native void function1();
    }

    static class Directives2 extends PosixOnlyDirectives {
        Directives2() {
            super("dl");
        }
    }

    @CContext(Directives2.class)
    static class Functions2 {
        @CFunction
        static native void function2();
    }

    static class Directives3 extends PosixOnlyDirectives {
        Directives3() {
            super("pthread");
        }
    }

    @CContext(Directives3.class)
    static class Functions3 {
        @CFunction
        static native void function3();
    }

    static class Directives4 extends PosixOnlyDirectives {
        Directives4() {
            super("dl");
        }
    }

    @CContext(Directives4.class)
    static class Functions4 {
        @CFunction
        static native void function4();
    }

    static class Directives5 extends PosixOnlyDirectives {
        Directives5() {
            super("m");
        }
    }

    @CContext(Directives5.class)
    static class Functions5 {
        @CFunction
        static native void function5();
    }

    static class Directives6 extends PosixOnlyDirectives {
        Directives6() {
            super("pthread");
        }
    }

    @CContext(Directives6.class)
    static class Functions6 {
        @CFunction
        static native void function6();
    }
}
