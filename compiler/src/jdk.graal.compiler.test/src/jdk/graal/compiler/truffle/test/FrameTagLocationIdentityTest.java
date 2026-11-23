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

import org.junit.Assert;
import org.junit.Test;

import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameExtensions;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.impl.FrameWithoutBoxing;
import com.oracle.truffle.api.test.TestAPIAccessor;
import com.oracle.truffle.runtime.OptimizedCallTarget;

/** Uses incoming materialized frames so the aliasing checks cannot pass through virtualization. */
public class FrameTagLocationIdentityTest extends PartialEvaluationTest {
    private static final FrameExtensions UNSAFE = TestAPIAccessor.runtimeAccess().getFrameExtensionsUnsafe();

    private static MaterializedFrame newFrame(FrameDescriptor descriptor) {
        return Truffle.getRuntime().createMaterializedFrame(new Object[0], descriptor);
    }

    private static FrameWithoutBoxing incoming(VirtualFrame frame, int argument) {
        return (FrameWithoutBoxing) frame.getArguments()[argument];
    }

    private static int tags(int before, int after) {
        return (before << 8) | after;
    }

    /** Checks that frame reset invalidates tag reads and restores the descriptor's default tags. */
    @Test
    public void resetTags() {
        for (boolean illegalDefault : new boolean[]{false, true}) {
            FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
            builder.addSlots(4, FrameSlotKind.Illegal);
            if (illegalDefault) {
                builder.defaultValueIllegal();
            }
            MaterializedFrame frame = newFrame(builder.build());
            OptimizedCallTarget target = compileHelper("resetTags", toRootNode(f -> {
                FrameWithoutBoxing captured = incoming(f, 0);
                int before = captured.getTag(0);
                UNSAFE.resetFrame(captured);
                return tags(before, captured.getTag(0));
            }), new Object[]{frame});
            frame.setInt(0, 42);
            Assert.assertEquals(tags(FrameSlotKind.Int.tag, illegalDefault ? FrameSlotKind.Illegal.tag : FrameSlotKind.Object.tag), target.call(frame));
            assertTrue(target.isValid());
        }
    }

    /** Checks that reset invalidates payload reads and restores static, non-static, and auxiliary slots. */
    @Test
    public void resetPayloads() {
        for (boolean staticSlots : new boolean[]{false, true}) {
            for (Object defaultValue : new Object[]{null, "default"}) {
                FrameDescriptor.Builder builder = FrameDescriptor.newBuilder().defaultValue(defaultValue);
                builder.addSlots(2, staticSlots ? FrameSlotKind.Static : FrameSlotKind.Illegal);
                FrameDescriptor desc = builder.build();
                int auxiliarySlot = desc.findOrAddAuxiliarySlot("auxiliary");
                MaterializedFrame frame = newFrame(desc);
                OptimizedCallTarget target = compileHelper("resetPayloads", toRootNode(f -> {
                    FrameWithoutBoxing captured = incoming(f, 0);
                    Object value = f.getArguments()[1];
                    if (staticSlots) {
                        captured.setObjectStatic(0, value);
                        captured.setLongStatic(1, 42);
                    } else {
                        captured.setObject(0, value);
                        captured.setLong(1, 42);
                    }
                    captured.setAuxiliarySlot(auxiliarySlot, value);
                    Object before = staticSlots ? captured.getObjectStatic(0) : captured.getObject(0);
                    long primitiveBefore = staticSlots ? captured.getLongStatic(1) : captured.getLong(1);
                    UNSAFE.resetFrame(captured);
                    Object after = staticSlots ? captured.getObjectStatic(0) : captured.getObject(0);
                    Object primitiveAfter = staticSlots ? captured.getLongStatic(1) : captured.getObject(1);
                    return new Object[]{before, after, primitiveBefore, primitiveAfter, captured.getAuxiliarySlot(auxiliarySlot)};
                }), new Object[]{frame, new Object()});
                Object value = new Object();
                Assert.assertArrayEquals(new Object[]{value, defaultValue, 42L, staticSlots ? 0L : defaultValue, null}, (Object[]) target.call(frame, value));
                assertTrue(target.isValid());
            }
        }
    }
}
