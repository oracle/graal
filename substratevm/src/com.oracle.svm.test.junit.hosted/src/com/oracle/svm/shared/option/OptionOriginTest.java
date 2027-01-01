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
package com.oracle.svm.shared.option;

import static org.junit.Assert.assertEquals;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

/**
 * Checks that the {@link OptionOrigin} subclasses with content-based {@code equals} also have a
 * content-based {@code hashCode}, so that equal origins hash equally and are deduplicated in hash
 * based collections, and that the origin sets built by {@link OptionClassFilter} have a fixed
 * order.
 */
public class OptionOriginTest {

    private static void assertEqualOriginsCollapse(OptionOrigin a, OptionOrigin b) {
        assertEquals(a, b);
        assertEquals("equal origins must have equal hash codes: " + a, a.hashCode(), b.hashCode());
        Set<OptionOrigin> set = new HashSet<>();
        set.add(a);
        set.add(b);
        assertEquals("equal origins must be deduplicated in a HashSet: " + a, 1, set.size());
    }

    @Test
    public void commandLineOriginHashCodeConsistentWithEquals() {
        assertEqualOriginsCollapse(new CommandLineOptionOrigin(true), new CommandLineOptionOrigin(true));
        assertEqualOriginsCollapse(new CommandLineOptionOrigin(false), new CommandLineOptionOrigin(false));
        assertEqualOriginsCollapse(OptionOrigin.commandLineAPIOptionOriginSingleton, new CommandLineOptionOrigin(true));
        assertEqualOriginsCollapse(OptionOrigin.commandLineNonAPIOptionOriginSingleton, new CommandLineOptionOrigin(false));
    }

    @Test
    public void driverOriginHashCodeConsistentWithEquals() {
        assertEqualOriginsCollapse(new DriverOptionOrigin(), new DriverOptionOrigin());
        assertEqualOriginsCollapse(OptionOrigin.driverStableOriginSingleton, new DriverOptionOrigin());
    }

    @Test
    public void commandLineReasonHasFixedOrder() {
        OptionClassFilter filter = new OptionClassFilter(Map.of(), Map.of(), Map.of(), new LinkedHashSet<>(), true);
        /* Both origins print as "command line", so compare isStable to tell API and non-API apart. */
        assertEquals("reasonCommandLine must list the API origin (isStable=true) before the non-API origin (isStable=false)",
                        List.of(true, false), filter.isPackageOrClassIncluded("any.package").stream().map(OptionOrigin::isStable).toList());
    }
}
