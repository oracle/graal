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

import java.util.List;
import java.util.stream.Stream;

import org.junit.Assert;
import org.junit.Test;

/**
 * Checks that the package map of a class loader is filled in the order of the package names, and not
 * in the order in which the static analysis found the packages. The names of the packages have the
 * same hash code. Therefore, they are in the same bucket of the map and keep their insertion order.
 */
public class PackageOrderTest {

    private static final String PREFIX = PackageOrderTest.class.getPackageName() + ".packageorder.";
    private static final List<String> NAMES = Stream.of("anan", "anc0", "c0an", "c0c0").map(PREFIX::concat).toList();

    @Test
    public void testOrder() {
        Assert.assertEquals("Number of hash codes", 1, NAMES.stream().map(String::hashCode).distinct().count());

        /* Not in the order of the names. */
        Object[] objects = {
                        new com.oracle.svm.test.junit.nativeimage.packageorder.c0c0.PackageMember(),
                        new com.oracle.svm.test.junit.nativeimage.packageorder.anc0.PackageMember(),
                        new com.oracle.svm.test.junit.nativeimage.packageorder.c0an.PackageMember(),
                        new com.oracle.svm.test.junit.nativeimage.packageorder.anan.PackageMember(),
        };
        for (Object object : objects) {
            Assert.assertTrue(NAMES.contains(object.getClass().getPackageName()));
        }

        ClassLoader loader = PackageOrderTest.class.getClassLoader();
        Assert.assertEquals("Order of the packages", NAMES, Stream.of(loader.getDefinedPackages()).map(Package::getName).filter(NAMES::contains).toList());
    }
}
