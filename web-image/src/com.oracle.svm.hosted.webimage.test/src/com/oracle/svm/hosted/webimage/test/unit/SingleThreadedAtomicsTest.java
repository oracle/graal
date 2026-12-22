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

package com.oracle.svm.hosted.webimage.test.unit;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.webimage.wasm.snippets.SingleThreadedAtomics;

import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.java.MethodCallTargetNode;
import jdk.graal.compiler.test.AddExports;

@AddExports("java.base/jdk.internal.module=jdk.graal.compiler.vmaccess")
public class SingleThreadedAtomicsTest extends GraalCompilerTest {

    private void checkLogicalHelper(String logicalName, String valueName, Class<?> valueType) {
        var logical = getMethod(SingleThreadedAtomics.class, logicalName);
        Assert.assertArrayEquals(new Class<?>[]{int.class, valueType, valueType}, logical.getParameterTypes());
        Assert.assertEquals(boolean.class, logical.getReturnType());

        // Parse the helper without executing memory accesses at a Wasm address on the host JVM.
        StructuredGraph graph = parseEager(asResolvedJavaMethod(logical), AllowAssumptions.NO);
        var calls = graph.getNodes().filter(MethodCallTargetNode.class);
        Assert.assertEquals(1, calls.count());
        Assert.assertEquals(getResolvedJavaMethod(SingleThreadedAtomics.class, valueName), calls.first().targetMethod());
    }

    @Test
    public void logicalByteCompareAndSwap() {
        checkLogicalHelper("logicByteCompareAndSwap", "byteCompareAndSwap", byte.class);
    }

    @Test
    public void logicalCharCompareAndSwap() {
        checkLogicalHelper("logicCharCompareAndSwap", "charCompareAndSwap", char.class);
    }
}
