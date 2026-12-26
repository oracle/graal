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
package com.oracle.svm.hosted.thread;

import java.util.Arrays;

import org.junit.Assert;
import org.junit.Test;

public class ReachableThreadGroupTest {

    @Test
    public void subgroupsKeepBuilderOrder() {
        ThreadGroup parent = new ThreadGroup("parent");
        ThreadGroup first = new ThreadGroup(parent, "first");
        ThreadGroup second = new ThreadGroup(parent, "second");
        ThreadGroup third = new ThreadGroup(parent, "third");

        ReachableThreadGroup reachable = new ReachableThreadGroup();
        reachable.add(parent, third);
        reachable.add(parent, first);
        reachable.add(parent, second);

        Assert.assertArrayEquals(new ThreadGroup[]{first, second, third}, Arrays.copyOf(reachable.groups, reachable.ngroups));
    }

}
