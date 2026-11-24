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

package jdk.graal.compiler.truffle.test;

import org.graalvm.polyglot.Context;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.runtime.OptimizedCallTarget;

public class OptimisticFrameVirtualizationTest extends PartialEvaluationTest {
    @Before
    public void enableVirtualization() {
        setupContext(Context.newBuilder().allowExperimentalOptions(true).option("compiler.OptimisticFrameVirtualization", "true").build());
    }

    @Test
    public void materializeAfterCompilationAndRecompile() {
        var builder = FrameDescriptor.newBuilder();
        builder.addSlots(2, FrameSlotKind.Illegal);
        var root = new RootNode(null, builder.build()) {
            @Override
            public Object execute(VirtualFrame frame) {
                Object marker = frame.getArguments()[1];
                int n = (int) frame.getArguments()[0];
                frame.setObject(0, marker);
                frame.setInt(1, n);
                frame.setInt(1, n + 1);
                if (n < 0) {
                    return frame.materialize();
                }
                return frame.getInt(1);
            }
        };
        Object marker = new Object();
        Object[] warm = {7, marker};
        Assert.assertEquals(8, root.getCallTarget().call(warm));
        OptimizedCallTarget target = compileHelper("beforeMaterialization", root, warm);
        Assert.assertTrue(target.isValid());
        MaterializedFrame first = (MaterializedFrame) target.call(-8, marker);
        Assert.assertSame(marker, first.getObject(0));
        Assert.assertEquals(-7, first.getInt(1));
        Assert.assertFalse(target.isValid());

        Object otherMarker = new Object();
        target.call(-15, otherMarker);
        compileHelper("afterMaterialization", root, warm);
        Assert.assertTrue(target.isValid());
        MaterializedFrame second = (MaterializedFrame) target.call(-21, otherMarker);
        Assert.assertTrue(target.isValid());
        Assert.assertNotSame(first, second);
        Assert.assertSame(otherMarker, second.getObject(0));
        Assert.assertEquals(-20, second.getInt(1));
        Assert.assertEquals(-7, first.getInt(1));
    }

    @Test
    public void materializeWideFrameAfterCopySwapAndClear() {
        final int slots = 65;
        var builder = FrameDescriptor.newBuilder();
        builder.addSlots(slots, FrameSlotKind.Illegal);
        var root = new RootNode(null, builder.build()) {
            @Override
            @ExplodeLoop
            public Object execute(VirtualFrame frame) {
                int n = (int) frame.getArguments()[0];
                for (int i = 0; i < slots; i++) {
                    frame.setInt(i, n + i);
                }
                frame.setObject(32, frame.getArguments()[1]);
                frame.copy(32, 64);
                frame.swap(0, 64);
                frame.clear(32);
                return n < 0 ? frame.materialize() : frame.getInt(64);
            }
        };
        Object marker = new Object();
        Object[] warm = {11, marker};
        Assert.assertEquals(11, root.getCallTarget().call(warm));
        OptimizedCallTarget target = compileHelper("wideFrame", root, warm);
        Assert.assertTrue(target.isValid());
        MaterializedFrame frame = (MaterializedFrame) target.call(-7, marker);
        Assert.assertSame(marker, frame.getObject(0));
        Assert.assertFalse(frame.isObject(32));
        Assert.assertFalse(frame.isInt(32));
        Assert.assertEquals(-7, frame.getInt(64));
        for (int i = 1; i < 64; i++) {
            if (i != 32) {
                Assert.assertEquals(i - 7, frame.getInt(i));
            }
        }
    }
}
