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
package com.oracle.svm.core.pgo;

import java.util.ArrayList;
import java.util.List;

import org.graalvm.nativeimage.IsolateThread;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.thread.ThreadListenerSupport;
import com.oracle.svm.guest.staging.core.thread.ThreadListener;

/**
 * Tests the order in which {@link ThreadListenerSupport} calls its listeners: the PGO counter block
 * must exist before any other listener runs, because instrumented code uses it without a null check.
 */
public class ThreadListenerOrderTest {
    private static ThreadListener recording(String name, List<String> calls) {
        return new ThreadListener() {
            @Override
            public void afterThreadAttach(IsolateThread isolateThread) {
                calls.add("attach " + name);
            }

            @Override
            public void afterThreadExit(IsolateThread isolateThread, Thread javaThread) {
                calls.add("exit " + name);
            }

            @Override
            public void beforeThreadDetach(IsolateThread isolateThread) {
                calls.add("detach " + name);
            }
        };
    }

    @Test
    public void listenerRegisteredFirstIsAttachedFirstAndReleasedLast() {
        List<String> calls = new ArrayList<>();
        ThreadListenerSupport support = new ThreadListenerSupport();
        support.register(recording("a", calls));
        support.registerFirst(recording("counters", calls));
        support.register(recording("b", calls));

        support.afterThreadAttach(null);
        support.afterThreadExit(null, null);
        support.beforeThreadDetach(null);

        Assert.assertEquals(List.of("attach counters", "attach a", "attach b",
                        "exit b", "exit a", "exit counters",
                        "detach b", "detach a", "detach counters"), calls);
    }

    @Test
    public void registeringFirstWithoutOtherListenersWorks() {
        List<String> calls = new ArrayList<>();
        ThreadListenerSupport support = new ThreadListenerSupport();
        support.registerFirst(recording("only", calls));
        support.afterThreadAttach(null);
        Assert.assertEquals(List.of("attach only"), calls);
    }

    /** A second listener registered first would run before the first one, so it is refused. */
    @Test
    public void onlyOneListenerCanBeRegisteredFirst() {
        List<String> calls = new ArrayList<>();
        ThreadListenerSupport support = new ThreadListenerSupport();
        support.registerFirst(recording("counters", calls));
        try {
            support.registerFirst(recording("other", calls));
            Assert.fail("a second registerFirst must fail");
        } catch (Error expected) {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains("registered first"));
        }
        support.afterThreadAttach(null);
        Assert.assertEquals(List.of("attach counters"), calls);
    }
}
