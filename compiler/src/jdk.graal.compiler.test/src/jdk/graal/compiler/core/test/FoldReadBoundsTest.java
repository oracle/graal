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
package jdk.graal.compiler.core.test;

import java.lang.reflect.Proxy;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.common.Stride;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.StructuredGraph.AllowAssumptions;
import jdk.graal.compiler.nodes.spi.CanonicalizerTool;
import jdk.graal.compiler.nodes.util.ConstantReflectionUtil;
import jdk.vm.ci.meta.JavaConstant;

public class FoldReadBoundsTest extends GraalCompilerTest {
    private static final int BASE = 16;

    private CanonicalizerTool reflectionTool() {
        return (CanonicalizerTool) Proxy.newProxyInstance(CanonicalizerTool.class.getClassLoader(), new Class<?>[]{CanonicalizerTool.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "getMetaAccess" -> getMetaAccess();
                            case "getConstantReflection" -> getProviders().getConstantReflection();
                            default -> throw new AssertionError("Unexpected canonicalizer service: " + method.getName());
                        });
    }

    private boolean canFold(Object array, long offset, Stride stride, int length) {
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.NO).build();
        ConstantNode node = graph.unique(ConstantNode.forConstant(getSnippetReflection().forObject(array), 1, true, getMetaAccess()));
        return ConstantReflectionUtil.canFoldReads(reflectionTool(), node, ConstantNode.forLong(offset, graph), stride, length, (meta, value, kind) -> BASE);
    }

    private Integer startIndex(long offset, Stride stride) {
        StructuredGraph graph = new StructuredGraph.Builder(getInitialOptions(), getDebugContext(), AllowAssumptions.NO).build();
        ConstantNode node = graph.unique(ConstantNode.forConstant(getSnippetReflection().forObject(new byte[1]), 1, true, getMetaAccess()));
        return ConstantReflectionUtil.startIndex(reflectionTool(), node, JavaConstant.forLong(offset), stride, (meta, value, kind) -> BASE);
    }

    @Test
    public void rejectsLengthOverflow() {
        Assert.assertTrue(canFold(new byte[1], BASE, Stride.S1, 1));
        Assert.assertFalse(canFold(new byte[1], BASE + 1, Stride.S1, Integer.MAX_VALUE));
    }

    @Test
    public void rejectsTruncatedOffset() {
        Assert.assertFalse(canFold(new byte[1], BASE + (1L << 32), Stride.S1, 1));
    }

    @Test
    public void indexBoundaries() {
        for (Stride stride : new Stride[]{Stride.S1, Stride.S2, Stride.S4}) {
            Assert.assertEquals(Integer.valueOf(Integer.MAX_VALUE), startIndex(BASE + (long) Integer.MAX_VALUE * stride.value, stride));
            Assert.assertEquals(Integer.valueOf(Integer.MIN_VALUE), startIndex(BASE + (long) Integer.MIN_VALUE * stride.value, stride));
            Assert.assertNull(startIndex(BASE + ((long) Integer.MAX_VALUE + 1) * stride.value, stride));
            Assert.assertNull(startIndex(BASE + ((long) Integer.MIN_VALUE - 1) * stride.value, stride));
            Assert.assertNull(startIndex(Long.MIN_VALUE, stride));
            Assert.assertNull(startIndex(Long.MAX_VALUE, stride));
        }
        Assert.assertEquals(Integer.valueOf(1 << 30), startIndex(BASE + (1L << 32), Stride.S4));
        Assert.assertNull(startIndex(BASE + 1, Stride.S2));
        Assert.assertNull(startIndex(BASE + 2, Stride.S4));
    }

    @Test
    public void physicalStrideBounds() {
        Assert.assertTrue(canFold(new byte[4], BASE, Stride.S2, 2));
        Assert.assertFalse(canFold(new byte[4], BASE, Stride.S2, 3));
        Assert.assertTrue(canFold(new byte[8], BASE + 4, Stride.S4, 1));
        Assert.assertFalse(canFold(new byte[8], BASE + 4, Stride.S4, 2));
        Assert.assertTrue(canFold(new char[2], BASE, Stride.S4, 1));
        Assert.assertFalse(canFold(new char[2], BASE, Stride.S4, 2));
        Assert.assertTrue(canFold(new char[2], BASE + 2, Stride.S2, 1));
        Assert.assertTrue(canFold(new int[2], BASE, Stride.S4, 2));
        Assert.assertFalse(canFold(new int[2], BASE + 4, Stride.S4, 2));
        Assert.assertFalse(canFold(new char[2], BASE, Stride.S1, 3));
    }

    @Test
    public void rangeEdges() {
        Assert.assertTrue(canFold(new byte[4], BASE + 4, Stride.S1, 0));
        Assert.assertFalse(canFold(new byte[4], BASE + 5, Stride.S1, 0));
        Assert.assertFalse(canFold(new byte[4], BASE - 1, Stride.S1, 1));
        Assert.assertFalse(canFold(new byte[4], BASE, Stride.S1, -1));
        Assert.assertFalse(canFold(new byte[4], BASE + 1, Stride.S2, 1));
    }

    @Test
    public void unsupportedReads() {
        Assert.assertFalse(canFold(new Object[1], BASE, Stride.S1, 1));
        Assert.assertFalse(canFold(new long[1], BASE, Stride.S4, 1));
        Assert.assertFalse(canFold(new byte[8], BASE, Stride.S8, 1));
        Assert.assertFalse(canFold(new char[2], BASE, Stride.S1, 1));
    }
}
