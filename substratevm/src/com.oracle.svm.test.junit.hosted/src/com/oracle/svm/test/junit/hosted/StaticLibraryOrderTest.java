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
package com.oracle.svm.test.junit.hosted;

import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.c.NativeLibraries.DependencyGraph;

/**
 * Checks that the same static libraries and dependencies always result in the same link order.
 */
public class StaticLibraryOrderTest {

    private record Library(String name, List<String> dependencies) {
    }

    private static final List<Library> LIBRARIES = List.of(
                    new Library("app", List.of("net", "zip", "fontmanager", "prefs", "management", "lcms", "jimage", "extnet")),
                    new Library("extnet", List.of("net", "java")),
                    new Library("net", List.of("java")),
                    new Library("zip", List.of("java")),
                    new Library("prefs", List.of("java")),
                    new Library("management", List.of("java")),
                    new Library("java", List.of("jvm")));

    private static List<String> sort(List<Library> libraries) {
        DependencyGraph graph = new DependencyGraph();
        for (Library library : libraries) {
            graph.add(library.name(), library.dependencies());
        }
        return graph.sort();
    }

    @Test
    public void testSameInput() {
        List<String> expected = sort(LIBRARIES);
        for (int i = 0; i < 20; i++) {
            Assert.assertEquals(expected, sort(LIBRARIES));
        }
    }

    @Test
    public void testDependenciesLast() {
        List<String> sorted = sort(LIBRARIES);
        for (Library library : LIBRARIES) {
            for (String dependency : library.dependencies()) {
                Assert.assertTrue(library.name() + " must be before " + dependency + " in " + sorted, sorted.indexOf(library.name()) < sorted.indexOf(dependency));
            }
        }
    }
}
