/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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

package jdk.graal.compiler.hotspot.test;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.java.BytecodeParserOptions;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.java.NewArrayWithExceptionNode;
import jdk.graal.compiler.options.OptionValues;

/** Allocation OOME handlers must remain visible through compiler-generated cleanup handlers. */
public class OOMEHandlersTest extends GraalCompilerTest {
    private static final Object LOCK = new Object();

    public static int allocationFinally(int length) {
        int result = 0;
        try {
            try {
                result = new int[length].length;
            } finally {
                result += 1000;
            }
        } catch (OutOfMemoryError error) {
            return -2 - result;
        }
        return result;
    }

    public static int allocationMonitor(int length) {
        try {
            synchronized (LOCK) {
                return new int[length].length;
            }
        } catch (OutOfMemoryError error) {
            return -2;
        }
    }

    public static int broadCatch(int length) {
        try {
            return new int[length].length;
        } catch (Throwable error) {
            return -1;
        }
    }

    public static int allocationBeforeHandler(int length) {
        int result = new int[length].length;
        try {
            GraalDirectives.blackhole(result);
        } catch (OutOfMemoryError error) {
            return -1;
        }
        return result;
    }

    public static int allocationAfterHandler(int length) {
        try {
            GraalDirectives.blackhole(length);
        } catch (OutOfMemoryError error) {
            return -1;
        }
        return new int[length].length;
    }

    private void checkCleanup(String method) {
        OptionValues options = new OptionValues(getInitialOptions(), BytecodeParserOptions.DoNotMoveAllocationsWithOOMEHandlers, true);
        // MAX_VALUE is rejected by HotSpot's array-size limit before allocating the payload.
        test(options, method, Integer.MAX_VALUE);
        test(options, method, 3);
        test(options, method, -1);
    }

    @Test
    public void testAllocationFinally() {
        checkCleanup("allocationFinally");
    }

    @Test
    public void testAllocationMonitor() {
        checkCleanup("allocationMonitor");
    }

    @Test
    public void testAutomaticOOMEHandlerClassification() {
        OptionValues options = new OptionValues(getInitialOptions(), BytecodeParserOptions.DoNotMoveAllocationsWithOOMEHandlers, true);
        for (String method : new String[]{"allocationFinally", "allocationMonitor"}) {
            StructuredGraph graph = parseEager(method, StructuredGraph.AllowAssumptions.NO, options);
            Assert.assertTrue(method, graph.getNodes().filter(NewArrayWithExceptionNode.class).count() > 0);
        }
        for (String method : new String[]{"broadCatch", "allocationBeforeHandler", "allocationAfterHandler"}) {
            StructuredGraph graph = parseEager(method, StructuredGraph.AllowAssumptions.NO, options);
            Assert.assertEquals(method, 0, graph.getNodes().filter(NewArrayWithExceptionNode.class).count());
        }
    }
}
