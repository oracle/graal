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

import java.io.IOException;

import org.graalvm.word.LocationIdentity;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameExtensions;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.impl.FrameWithoutBoxing;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.test.SubprocessTestUtils;
import com.oracle.truffle.api.test.TestAPIAccessor;
import com.oracle.truffle.runtime.OptimizedCallTarget;

import jdk.graal.compiler.nodes.NamedLocationIdentity;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.memory.ReadNode;
import jdk.graal.compiler.truffle.nodes.ObjectLocationIdentity;
import jdk.vm.ci.meta.JavaKind;

/** Uses incoming materialized frames so the aliasing checks cannot pass through virtualization. */
public class FrameTagLocationIdentityTest extends PartialEvaluationTest {
    private static final FrameExtensions UNSAFE = TestAPIAccessor.runtimeAccess().getFrameExtensionsUnsafe();

    private static FrameDescriptor descriptor(int slots) {
        FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
        builder.addSlots(slots, FrameSlotKind.Illegal);
        return builder.build();
    }

    private static MaterializedFrame newFrame(FrameDescriptor descriptor) {
        return Truffle.getRuntime().createMaterializedFrame(new Object[0], descriptor);
    }

    private static FrameWithoutBoxing incoming(VirtualFrame frame, int argument) {
        return (FrameWithoutBoxing) frame.getArguments()[argument];
    }

    private static int tags(int before, int after) {
        return (before << 8) | after;
    }

    private int frameReads(JavaKind kind) {
        int count = 0;
        for (ReadNode read : lastCompiledGraph.getNodes(ReadNode.TYPE)) {
            if (read.getLocationIdentity() instanceof ObjectLocationIdentity && read.getAccessStamp(NodeView.DEFAULT).getStackKind() == kind) {
                count++;
            }
        }
        return count;
    }

    private int reads(LocationIdentity identity) {
        int count = 0;
        for (ReadNode read : lastCompiledGraph.getNodes(ReadNode.TYPE)) {
            if (read.getLocationIdentity().equals(identity)) {
                count++;
            }
        }
        return count;
    }

    /** Checks that unrelated byte-array writes do not prevent commoning frame-tag reads. */
    @Test
    public void bufferWriteDoesNotKillTag() {
        MaterializedFrame frame = newFrame(descriptor(1));
        byte[] buffer = new byte[1];
        RootNode root = toRootNode(f -> {
            FrameWithoutBoxing captured = incoming(f, 0);
            int before = captured.getTag(0);
            ((byte[]) f.getArguments()[1])[0] = 42;
            return tags(before, captured.getTag(0));
        });
        OptimizedCallTarget target = compileHelper("bufferWriteDoesNotKillTag", root, new Object[]{frame, buffer});
        Assert.assertEquals("Tag reads should common across the buffer write", 1, frameReads(JavaKind.Int));
        for (FrameSlotKind kind : new FrameSlotKind[]{FrameSlotKind.Int, FrameSlotKind.Boolean, FrameSlotKind.Double}) {
            setKind(frame, kind);
            Assert.assertEquals(tags(kind.tag, kind.tag), target.call(frame, buffer));
            Assert.assertEquals(42, buffer[0]);
            assertTrue(target.isValid());
        }
    }

    /** Checks that frame-tag writes do not prevent commoning unrelated byte-array reads. */
    @Test
    public void tagWriteDoesNotKillBuffer() {
        MaterializedFrame frame = newFrame(descriptor(1));
        byte[] buffer = new byte[]{7};
        OptimizedCallTarget target = compileHelper("tagWriteDoesNotKillBuffer", toRootNode(f -> {
            byte[] bytes = (byte[]) f.getArguments()[1];
            int before = bytes[0];
            incoming(f, 0).setInt(0, 123);
            return tags(before, bytes[0]);
        }), new Object[]{frame, buffer});
        Assert.assertEquals(1, reads(NamedLocationIdentity.BYTE_ARRAY_LOCATION));
        for (byte value : new byte[]{0, 1, 127}) {
            buffer[0] = value;
            Assert.assertEquals(tags(value, value), target.call(frame, buffer));
            assertTrue(target.isValid());
        }
    }

    /** Checks that a tag write through an aliased frame invalidates an earlier tag read. */
    @Test
    public void tagWriteThroughAliasedFrame() {
        FrameDescriptor desc = descriptor(1);
        MaterializedFrame first = newFrame(desc);
        MaterializedFrame second = newFrame(desc);
        OptimizedCallTarget target = compileHelper("tagWriteThroughAliasedFrame", toRootNode(f -> {
            FrameWithoutBoxing read = incoming(f, 0);
            int before = read.getTag(0);
            incoming(f, 1).setBoolean(0, true);
            return tags(before, read.getTag(0));
        }), new Object[]{first, second});
        first.setInt(0, 42);
        Assert.assertEquals(tags(FrameSlotKind.Int.tag, FrameSlotKind.Int.tag), target.call(first, second));
        Assert.assertEquals(tags(FrameSlotKind.Int.tag, FrameSlotKind.Boolean.tag), target.call(first, first));
        assertTrue(target.isValid());
    }

    /** Checks that loop-carried tag changes remain visible through aliased frames. */
    @Test
    public void loopCarriedTagMutation() {
        FrameDescriptor desc = descriptor(1);
        MaterializedFrame reader = newFrame(desc);
        MaterializedFrame writer = newFrame(desc);
        byte[] buffer = new byte[8];
        OptimizedCallTarget target = compileHelper("loopCarriedTagMutation", toRootNode(f -> {
            FrameWithoutBoxing read = incoming(f, 0);
            FrameWithoutBoxing write = incoming(f, 1);
            byte[] bytes = (byte[]) f.getArguments()[2];
            int count = (int) f.getArguments()[3];
            int sum = 0;
            for (int i = 0; i < count; i++) {
                sum += read.getTag(0);
                bytes[i & 7] = (byte) i;
                sum += read.getTag(0);
                write.setBoolean(0, true);
            }
            return sum;
        }), new Object[]{reader, writer, buffer, 17});
        for (int count : new int[]{1, 4, 17}) {
            reader.setInt(0, 42);
            Assert.assertEquals(2 * count * FrameSlotKind.Int.tag, target.call(reader, writer, buffer, count));
            Assert.assertEquals(2 * (FrameSlotKind.Int.tag + (count - 1) * FrameSlotKind.Boolean.tag), target.call(reader, reader, buffer, count));
            assertTrue(target.isValid());
        }
    }

    /** Checks tag updates after slot copies, swaps, and clears. */
    @Test
    public void copySwapAndClear() {
        MaterializedFrame frame = newFrame(descriptor(3));
        OptimizedCallTarget target = compileHelper("copySwapAndClear", toRootNode(f -> {
            FrameWithoutBoxing captured = incoming(f, 0);
            captured.setInt(0, 42);
            captured.setBoolean(1, true);
            captured.copy(0, 2);
            captured.swap(0, 1);
            int result = tags(captured.getTag(0), captured.getTag(1));
            captured.clear(1);
            return (result << 16) | tags(captured.getTag(1), captured.getTag(2));
        }), new Object[]{frame});
        int expected = (tags(FrameSlotKind.Boolean.tag, FrameSlotKind.Int.tag) << 16) | tags(FrameSlotKind.Illegal.tag, FrameSlotKind.Int.tag);
        Assert.assertEquals(expected, target.call(frame));
        Assert.assertEquals(true, frame.getBoolean(0));
        Assert.assertEquals(42, frame.getInt(2));
        assertTrue(target.isValid());
    }

    /** Checks that checked tag and payload accesses still reject invalid slot indices. */
    @Test
    public void checkedBounds() {
        for (boolean write : new boolean[]{false, true}) {
            for (int index : new int[]{-1, Integer.MIN_VALUE, 1, Integer.MAX_VALUE, 0}) {
                MaterializedFrame frame = newFrame(descriptor(1));
                OptimizedCallTarget target = compileHelper("checkedBounds", toRootNode(f -> {
                    FrameWithoutBoxing captured = incoming(f, 0);
                    int slot = (int) f.getArguments()[1];
                    if (write) {
                        captured.setInt(slot, 42);
                        return 42;
                    }
                    return (int) captured.getTag(slot);
                }), new Object[]{frame, 0});
                MaterializedFrame invalidFrame = index == 0 ? newFrame(descriptor(0)) : frame;
                assertTrue(target.isValid());
                try {
                    target.call(invalidFrame, index);
                    fail("Expected ArrayIndexOutOfBoundsException for " + index);
                } catch (ArrayIndexOutOfBoundsException expected) {
                    // Both interpreter array accesses and compiled bounds guards must reject it.
                }
            }
        }
    }

    /** Checks that unchecked frame extensions preserve tag updates and payload reads. */
    @Test
    public void uncheckedAccesses() {
        MaterializedFrame frame = newFrame(descriptor(2));
        OptimizedCallTarget target = compileHelper("uncheckedAccesses", toRootNode(f -> {
            FrameWithoutBoxing captured = incoming(f, 0);
            UNSAFE.setInt(captured, 0, 42);
            int before = UNSAFE.getTag(captured, 0L);
            UNSAFE.setBoolean(captured, 0, true);
            UNSAFE.copy(captured, 0, 1);
            return tags(before, UNSAFE.getTag(captured, 1L));
        }), new Object[]{frame});
        Assert.assertEquals(tags(FrameSlotKind.Int.tag, FrameSlotKind.Boolean.tag), target.call(frame));
        assertTrue(frame.getBoolean(1));
        assertTrue(target.isValid());
    }

    /** Checks tags and payloads for constant and dynamic frame copies, including overlapping ranges. */
    @Test
    public void bulkCopy() {
        for (boolean constant : new boolean[]{false, true}) {
            FrameDescriptor desc = descriptor(8);
            MaterializedFrame source = newFrame(desc);
            MaterializedFrame destination = newFrame(desc);
            initialize(source);
            initialize(destination);
            OptimizedCallTarget target = compileHelper("bulkCopy", toRootNode(f -> {
                FrameWithoutBoxing src = incoming(f, 0);
                FrameWithoutBoxing dst = incoming(f, 1);
                int srcOffset = constant ? 0 : (int) f.getArguments()[2];
                int dstOffset = constant ? 0 : (int) f.getArguments()[3];
                int length = constant ? 3 : (int) f.getArguments()[4];
                int before = dst.getTag(dstOffset);
                src.copyTo(srcOffset, dst, dstOffset, length);
                return tags(before, dst.getTag(dstOffset));
            }), new Object[]{source, destination, 0, 0, 3});
            for (int length : constant ? new int[]{3} : new int[]{0, 1, 3, 8}) {
                initialize(source);
                initialize(destination);
                destination.setDouble(0, -7.0);
                byte before = destination.getTag(0);
                Assert.assertEquals("constant=" + constant + " length=" + length, tags(before, length == 0 ? before : source.getTag(0)), target.call(source, destination, 0, 0, length));
                for (int i = 0; i < length; i++) {
                    Assert.assertEquals(source.getTag(i), destination.getTag(i));
                    Assert.assertEquals(source.getValue(i), destination.getValue(i));
                }
                assertTrue(target.isValid());
            }
            if (!constant) {
                for (int srcOffset : new int[]{0, 1}) {
                    initialize(source);
                    Object[] expected = new Object[8];
                    byte[] expectedTags = new byte[8];
                    for (int i = 0; i < 8; i++) {
                        expected[i] = source.getValue(i);
                        expectedTags[i] = source.getTag(i);
                    }
                    int dstOffset = 1 - srcOffset;
                    int before = expectedTags[dstOffset];
                    System.arraycopy(expected, srcOffset, expected, dstOffset, 6);
                    System.arraycopy(expectedTags, srcOffset, expectedTags, dstOffset, 6);
                    Assert.assertEquals(tags(before, expectedTags[dstOffset]), target.call(source, source, srcOffset, dstOffset, 6));
                    for (int i = 0; i < 8; i++) {
                        Assert.assertEquals(expected[i], source.getValue(i));
                        Assert.assertEquals(expectedTags[i], source.getTag(i));
                    }
                    assertTrue(target.isValid());
                }
            }
        }
    }

    /** Checks constant-copy overlap semantics for aliased and distinct frames with checked and unchecked access. */
    @Test
    public void constantOverlappingCopy() {
        for (boolean staticSlots : new boolean[]{false, true}) {
            for (boolean unchecked : new boolean[]{false, true}) {
                for (int[] range : new int[][]{{0, 1, 3}, {1, 0, 3}, {0, 0, 3}, {0, 4, 3}, {0, 1, 0}}) {
                    int srcOffset = range[0];
                    int dstOffset = range[1];
                    int length = range[2];
                    FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
                    builder.addSlots(8, staticSlots ? FrameSlotKind.Static : FrameSlotKind.Illegal);
                    FrameDescriptor desc = builder.build();
                    MaterializedFrame source = newFrame(desc);
                    MaterializedFrame destination = newFrame(desc);
                    initializeCopyFrame(source, staticSlots);
                    initializeCopyFrame(destination, staticSlots);
                    OptimizedCallTarget target = compileHelper("constantOverlappingCopy", toRootNode(f -> {
                        FrameWithoutBoxing src = incoming(f, 0);
                        FrameWithoutBoxing dst = incoming(f, 1);
                        if (unchecked) {
                            UNSAFE.copyTo(src, srcOffset, dst, dstOffset, length);
                        } else {
                            src.copyTo(srcOffset, dst, dstOffset, length);
                        }
                        return dst.getTag(dstOffset);
                    }), new Object[]{source, destination});
                    for (boolean alias : new boolean[]{false, true}) {
                        initializeCopyFrame(source, staticSlots);
                        MaterializedFrame dst = alias ? source : destination;
                        Object[] expected = initializeCopyFrame(dst, staticSlots);
                        byte[] expectedTags = new byte[8];
                        for (int i = 0; i < expectedTags.length; i++) {
                            expectedTags[i] = dst.getTag(i);
                        }
                        System.arraycopy(expected, srcOffset, expected, dstOffset, length);
                        System.arraycopy(expectedTags, srcOffset, expectedTags, dstOffset, length);
                        Assert.assertEquals(expectedTags[dstOffset], target.call(source, dst));
                        for (int i = 0; i < expected.length; i++) {
                            Object actual = staticSlots ? (expected[i] instanceof Long ? dst.getLongStatic(i) : dst.getObjectStatic(i)) : dst.getValue(i);
                            Assert.assertEquals("slot=" + i, expected[i], actual);
                            Assert.assertEquals(expectedTags[i], dst.getTag(i));
                        }
                        assertTrue(target.isValid());
                    }
                }
            }
        }
    }

    private static Object[] initializeCopyFrame(MaterializedFrame frame, boolean staticSlots) {
        Object[] values = new Object[frame.getFrameDescriptor().getNumberOfSlots()];
        for (int i = 0; i < values.length; i++) {
            if ((i & 1) == 0) {
                long value = 42L + i;
                values[i] = value;
                if (staticSlots) {
                    frame.setLongStatic(i, value);
                } else {
                    frame.setLong(i, value);
                }
            } else {
                String value = "value" + i;
                values[i] = value;
                if (staticSlots) {
                    frame.setObjectStatic(i, value);
                } else {
                    frame.setObject(i, value);
                }
            }
        }
        return values;
    }

    /** Checks static-slot tag handling through writes, copies, swaps, and clears. */
    @Test
    public void staticTags() {
        FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
        builder.addSlots(3, FrameSlotKind.Static);
        MaterializedFrame frame = newFrame(builder.build());
        OptimizedCallTarget target = compileHelper("staticTags", toRootNode(f -> {
            FrameWithoutBoxing captured = incoming(f, 0);
            captured.setIntStatic(0, 42);
            captured.setObjectStatic(1, f.getArguments()[1]);
            captured.copyStatic(0, 2);
            captured.swapStatic(0, 1);
            int result = captured.getIntStatic(1) + captured.getIntStatic(2);
            if (captured.getObjectStatic(0) != f.getArguments()[1]) {
                return -1;
            }
            captured.clearStatic(0);
            captured.setObjectStatic(0, null);
            return result + (captured.getObjectStatic(0) == null ? 1 : 0);
        }), new Object[]{frame, "value"});
        Assert.assertEquals(85, target.call(frame, "other"));
        assertTrue(target.isValid());
    }

    /** Checks that static payload reads common across unrelated object- and primitive-array writes. */
    @Test
    public void staticPayloadIdentities() {
        FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
        builder.addSlots(2, FrameSlotKind.Static);
        MaterializedFrame frame = newFrame(builder.build());
        Object value = new Object();
        frame.setObjectStatic(0, value);
        frame.setLongStatic(1, 42);
        Object[] objects = new Object[1];
        long[] primitives = new long[1];
        OptimizedCallTarget target = compileHelper("staticPayloadIdentities", toRootNode(f -> {
            FrameWithoutBoxing captured = incoming(f, 0);
            Object objectBefore = captured.getObjectStatic(0);
            long primitiveBefore = captured.getLongStatic(1);
            ((Object[]) f.getArguments()[1])[0] = null;
            ((long[]) f.getArguments()[2])[0] = 123;
            return new Object[]{objectBefore, captured.getObjectStatic(0), primitiveBefore, captured.getLongStatic(1)};
        }), new Object[]{frame, objects, primitives});
        Assert.assertEquals("Object reads should common across unrelated array writes", 1, frameReads(JavaKind.Object));
        Assert.assertEquals("Primitive reads should common across unrelated array writes", 1, frameReads(JavaKind.Long));
        Assert.assertArrayEquals(new Object[]{value, value, 42L, 42L}, (Object[]) target.call(frame, objects, primitives));
        assertTrue(target.isValid());
    }

    /** Checks static primitive copies with dynamic indices, self-copies, and raw payload bits. */
    @Test
    public void staticPrimitiveCopy() {
        FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
        builder.addSlots(2, FrameSlotKind.Static);
        MaterializedFrame frame = newFrame(builder.build());
        frame.setLongStatic(0, 42);
        frame.setLongStatic(1, 123);
        OptimizedCallTarget target = compileHelper("staticPrimitiveCopy", toRootNode(f -> {
            FrameWithoutBoxing captured = incoming(f, 0);
            int source = (int) f.getArguments()[1];
            int destination = (int) f.getArguments()[2];
            long before = captured.getLongStatic(destination);
            captured.copyPrimitiveStatic(source, destination);
            return new long[]{before, captured.getLongStatic(destination)};
        }), new Object[]{frame, 0, 1});
        for (long value : new long[]{0, -1, Long.MIN_VALUE, Long.MAX_VALUE, 0x7ff8000000000001L}) {
            for (int source = 0; source < 2; source++) {
                for (int destination = 0; destination < 2; destination++) {
                    frame.setLongStatic(0, value);
                    frame.setLongStatic(1, ~value);
                    long expected = frame.getLongStatic(source);
                    long before = frame.getLongStatic(destination);
                    Assert.assertArrayEquals(new long[]{before, expected}, (long[]) target.call(frame, source, destination));
                    Assert.assertEquals(expected, frame.getLongStatic(source));
                    assertTrue(target.isValid());

                    frame.setLongStatic(destination, before);
                    frame.copyPrimitiveStatic(source, destination);
                    Assert.assertEquals(expected, frame.getLongStatic(destination));
                }
            }
        }
    }

    /** Checks all static scalar kinds, including signed zero and NaN payload preservation. */
    @Test
    public void staticScalarRoundTrips() {
        Object[][] values = {
                        {new Object(), null},
                        {Byte.MIN_VALUE, Byte.MAX_VALUE},
                        {false, true},
                        {Integer.MIN_VALUE, Integer.MAX_VALUE},
                        {Long.MIN_VALUE, Long.MAX_VALUE},
                        {-0.0f, Float.intBitsToFloat(0x7fc00001)},
                        {-0.0d, Double.longBitsToDouble(0x7ff8000000000001L)}
        };
        FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
        builder.addSlots(2, FrameSlotKind.Static);
        FrameDescriptor desc = builder.build();
        for (int kind = 0; kind < values.length; kind++) {
            final int type = kind;
            for (Object value : values[kind]) {
                MaterializedFrame frame = newFrame(desc);
                // Compile each value shape separately to avoid an unrelated null-profile deopt.
                OptimizedCallTarget target = compileHelper("staticScalarRoundTrips", toRootNode(f -> staticScalarRoundTrip(incoming(f, 0),
                                (int) f.getArguments()[1], type, f.getArguments()[2])), new Object[]{frame, 0, value});
                for (int slot = 0; slot < 2; slot++) {
                    Object expected = switch (kind) {
                        case 5 -> Float.floatToRawIntBits((float) value);
                        case 6 -> Double.doubleToRawLongBits((double) value);
                        default -> value;
                    };
                    Assert.assertEquals(expected, target.call(frame, slot, value));
                    Assert.assertTrue("kind=" + kind + " slot=" + slot + " value=" + value, target.isValid());
                    Assert.assertEquals(expected, staticScalarRoundTrip((FrameWithoutBoxing) frame, slot, kind, value));
                }
            }
        }
    }

    private static Object staticScalarRoundTrip(FrameWithoutBoxing frame, int slot, int kind, Object value) {
        switch (kind) {
            case 0:
                frame.setObjectStatic(slot, value);
                return frame.getObjectStatic(slot);
            case 1:
                frame.setByteStatic(slot, (byte) value);
                return frame.getByteStatic(slot);
            case 2:
                frame.setBooleanStatic(slot, (boolean) value);
                return frame.getBooleanStatic(slot);
            case 3:
                frame.setIntStatic(slot, (int) value);
                return frame.getIntStatic(slot);
            case 4:
                frame.setLongStatic(slot, (long) value);
                return frame.getLongStatic(slot);
            case 5:
                frame.setFloatStatic(slot, (float) value);
                return Float.floatToRawIntBits(frame.getFloatStatic(slot));
            case 6:
                frame.setDoubleStatic(slot, (double) value);
                return Double.doubleToRawLongBits(frame.getDoubleStatic(slot));
            default:
                throw new AssertionError(kind);
        }
    }

    /** Checks static object copies and swaps with dynamic indices and aliased slots. */
    @Test
    public void staticObjectCopyAndSwap() {
        FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
        builder.addSlots(2, FrameSlotKind.Static);
        MaterializedFrame frame = newFrame(builder.build());
        frame.setObjectStatic(0, null);
        frame.setObjectStatic(1, null);
        OptimizedCallTarget target = compileHelper("staticObjectCopyAndSwap", toRootNode(f -> {
            FrameWithoutBoxing captured = incoming(f, 0);
            int source = (int) f.getArguments()[1];
            int destination = (int) f.getArguments()[2];
            Object before = captured.getObjectStatic(destination);
            captured.copyObjectStatic(source, destination);
            Object copied = captured.getObjectStatic(destination);
            captured.setObjectStatic(source, f.getArguments()[3]);
            captured.swapObjectStatic(source, destination);
            return new Object[]{before, copied, captured.getObjectStatic(source), captured.getObjectStatic(destination)};
        }), new Object[]{frame, 0, 1, null});
        for (Object value : new Object[]{new Object(), null}) {
            for (int source = 0; source < 2; source++) {
                for (int destination = 0; destination < 2; destination++) {
                    Object replacement = new Object();
                    frame.setObjectStatic(0, value);
                    frame.setObjectStatic(1, value);
                    Object expectedSource = source == destination ? replacement : value;
                    Assert.assertArrayEquals(new Object[]{value, value, expectedSource, replacement}, (Object[]) target.call(frame, source, destination, replacement));
                    assertTrue(target.isValid());
                }
            }
        }
    }

    /** Checks bounds failures for static slot operations and the interpreter no-op behavior of primitive clears. */
    @Test
    public void staticBounds() {
        FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
        builder.addSlots(2, FrameSlotKind.Static);
        FrameDescriptor desc = builder.build();
        for (int operation = 0; operation < 15; operation++) {
            if (operation == 11 && !FrameWithoutBoxing.class.desiredAssertionStatus()) {
                // clearPrimitiveStatic is a no-op in the interpreter without assertions, so
                // deoptimization may complete without a bounds exception.
                continue;
            }
            final int op = operation;
            for (int index : new int[]{-1, Integer.MIN_VALUE, 2, Integer.MAX_VALUE, 0}) {
                MaterializedFrame frame = newFrame(desc);
                OptimizedCallTarget target = compileHelper("staticBounds", toRootNode(f -> {
                    FrameWithoutBoxing captured = incoming(f, 0);
                    int slot = (int) f.getArguments()[1];
                    switch (op) {
                        case 0:
                            return captured.getObjectStatic(slot);
                        case 1:
                            captured.setObjectStatic(slot, null);
                            break;
                        case 2:
                            return captured.getLongStatic(slot);
                        case 3:
                            captured.setLongStatic(slot, 42);
                            break;
                        case 4:
                            captured.copyObjectStatic(slot, 0);
                            break;
                        case 5:
                            captured.copyObjectStatic(0, slot);
                            break;
                        case 6:
                            captured.copyPrimitiveStatic(slot, 0);
                            break;
                        case 7:
                            captured.copyPrimitiveStatic(0, slot);
                            break;
                        case 8:
                            captured.swapObjectStatic(0, slot);
                            break;
                        case 9:
                            captured.swapPrimitiveStatic(slot, 0);
                            break;
                        case 10:
                            captured.clearObjectStatic(slot);
                            break;
                        case 11:
                            captured.clearPrimitiveStatic(slot);
                            break;
                        case 12:
                            captured.clearStatic(slot);
                            break;
                        case 13:
                            captured.copyStatic(0, slot);
                            break;
                        case 14:
                            captured.swapStatic(0, slot);
                            break;
                        default:
                            throw new AssertionError(op);
                    }
                    return 0;
                }), new Object[]{frame, 0});
                assertTrue(target.isValid());
                try {
                    target.call(index == 0 ? newFrame(descriptor(0)) : frame, index);
                    fail("Expected ArrayIndexOutOfBoundsException for operation=" + op + " index=" + index);
                } catch (ArrayIndexOutOfBoundsException expected) {
                    // Also exercised without frame assertions, when only payload checks remain.
                }
            }
        }
    }

    /** Checks that primitive payload reads remain ordered around constant and dynamic frame copies. */
    @Test
    public void bulkCopyPreservesPayloadReads() {
        for (boolean staticSlots : new boolean[]{false, true}) {
            for (boolean constant : new boolean[]{false, true}) {
                FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
                builder.addSlots(1, staticSlots ? FrameSlotKind.Static : FrameSlotKind.Illegal);
                FrameDescriptor desc = builder.build();
                MaterializedFrame source = newFrame(desc);
                MaterializedFrame destination = newFrame(desc);
                if (staticSlots) {
                    source.setLongStatic(0, 2);
                    destination.setLongStatic(0, 1);
                } else {
                    source.setLong(0, 2);
                    destination.setLong(0, 1);
                }
                OptimizedCallTarget target = compileHelper("bulkCopyPreservesPayloadReads", toRootNode(f -> {
                    FrameWithoutBoxing src = incoming(f, 0);
                    FrameWithoutBoxing dst = incoming(f, 1);
                    long before = staticSlots ? dst.getLongStatic(0) : dst.getLong(0);
                    src.copyTo(0, dst, 0, constant ? 1 : (int) f.getArguments()[2]);
                    return before * 100 + (staticSlots ? dst.getLongStatic(0) : dst.getLong(0));
                }), new Object[]{source, destination, 1});
                if (staticSlots) {
                    destination.setLongStatic(0, 1);
                } else {
                    destination.setLong(0, 1);
                }
                Assert.assertEquals("static=" + staticSlots + " constant=" + constant, 102L, target.call(source, destination, 1));
                assertTrue(target.isValid());
            }
        }
    }

    /** Checks that dynamic bulk copies observe compiled source writes to all three backing arrays. */
    @Test
    public void dynamicCopyObservesSourceWrites() {
        FrameDescriptor desc = descriptor(2);
        MaterializedFrame src = newFrame(desc);
        MaterializedFrame dst = newFrame(desc);
        RootNode root = toRootNode(f -> {
            FrameWithoutBoxing source = incoming(f, 0);
            FrameWithoutBoxing destination = incoming(f, 1);
            source.setObject(0, f.getArguments()[2]);
            source.setLong(1, (long) f.getArguments()[3]);
            source.copyTo(0, destination, 0, (int) f.getArguments()[4]);
            return new Object[]{destination.getTag(0), destination.getObject(0), destination.getTag(1), destination.getLong(1)};
        });
        Object[] arguments = {src, dst, "warmup", 1L, 2};
        var graph = partialEval((OptimizedCallTarget) root.getCallTarget(), arguments);
        boolean sawBulkCopy = false;
        for (var invoke : graph.getInvokes()) {
            var method = invoke.getTargetMethod();
            if (method != null && method.getName().equals("bulkCopy") && method.getDeclaringClass().toJavaName().equals(FrameWithoutBoxing.class.getName())) {
                sawBulkCopy = true;
            }
        }
        assertTrue("The dynamic bulk copy must remain opaque to guest compilation", sawBulkCopy);
        OptimizedCallTarget target = compileHelper("dynamicCopyObservesSourceWrites", root, arguments);
        dst.setLong(0, 0L);
        dst.setObject(1, null);
        Assert.assertArrayEquals(new Object[]{FrameSlotKind.Object.tag, "copied", FrameSlotKind.Long.tag, 42L}, (Object[]) target.call(src, dst, "copied", 42L, 2));
        assertTrue(target.isValid());
    }

    /** Checks object read/write ordering around constant copies with aliased or distinct frames. */
    @Test
    public void constantCopyPreservesObjectReads() {
        for (boolean staticSlots : new boolean[]{false, true}) {
            FrameDescriptor.Builder builder = FrameDescriptor.newBuilder();
            builder.addSlots(1, staticSlots ? FrameSlotKind.Static : FrameSlotKind.Illegal);
            FrameDescriptor desc = builder.build();
            MaterializedFrame source = newFrame(desc);
            MaterializedFrame destination = newFrame(desc);
            OptimizedCallTarget target = compileHelper("constantCopyPreservesObjectReads", toRootNode(f -> {
                FrameWithoutBoxing src = incoming(f, 0);
                FrameWithoutBoxing dst = incoming(f, 1);
                Object before = staticSlots ? dst.getObjectStatic(0) : dst.getObject(0);
                Object value = f.getArguments()[2];
                if (staticSlots) {
                    src.setObjectStatic(0, value);
                } else {
                    src.setObject(0, value);
                }
                src.copyTo(0, dst, 0, 1);
                Object copied = staticSlots ? dst.getObjectStatic(0) : dst.getObject(0);
                Object after = f.getArguments()[3];
                if (staticSlots) {
                    src.setObjectStatic(0, after);
                } else {
                    src.setObject(0, after);
                }
                return new Object[]{before, copied};
            }), new Object[]{source, destination, new Object(), new Object()});
            for (boolean alias : new boolean[]{false, true}) {
                MaterializedFrame dst = alias ? source : destination;
                Object before = new Object();
                Object value = new Object();
                Object after = new Object();
                if (staticSlots) {
                    dst.setObjectStatic(0, before);
                } else {
                    dst.setObject(0, before);
                }
                Assert.assertArrayEquals(new Object[]{before, value}, (Object[]) target.call(source, dst, value, after));
                Assert.assertSame(after, staticSlots ? source.getObjectStatic(0) : source.getObject(0));
                Assert.assertSame(alias ? after : value, staticSlots ? dst.getObjectStatic(0) : dst.getObject(0));
                assertTrue(target.isValid());
            }
        }
    }

    /** Checks object copies between static and non-static slots in both directions, including aliased frames. */
    @Test
    public void constantCopyBetweenStaticAndNonStaticSlots() {
        FrameDescriptor.Builder builder = FrameDescriptor.newBuilder().defaultValue("default");
        builder.addSlot(FrameSlotKind.Static, null, null);
        builder.addSlot(FrameSlotKind.Illegal, null, null);
        FrameDescriptor desc = builder.build();
        for (boolean sourceStatic : new boolean[]{false, true}) {
            int srcSlot = sourceStatic ? 0 : 1;
            int dstSlot = sourceStatic ? 1 : 0;
            OptimizedCallTarget target = compileHelper("constantCopyBetweenStaticAndNonStaticSlots", toRootNode(f -> {
                FrameWithoutBoxing src = incoming(f, 0);
                FrameWithoutBoxing dst = incoming(f, 1);
                // An unwritten static source has tag zero, just like a non-static object slot,
                // allowing the copied object to be read through either kind of accessor.
                if (!sourceStatic) {
                    src.setObject(srcSlot, f.getArguments()[2]);
                }
                Object before = sourceStatic ? dst.getObject(dstSlot) : dst.getObjectStatic(dstSlot);
                src.copyTo(srcSlot, dst, dstSlot, 1);
                Object copied = sourceStatic ? dst.getObject(dstSlot) : dst.getObjectStatic(dstSlot);
                return new Object[]{before, copied};
            }), new Object[]{newFrame(desc), newFrame(desc), new Object()});
            for (boolean alias : new boolean[]{false, true}) {
                MaterializedFrame src = newFrame(desc);
                MaterializedFrame dst = alias ? src : newFrame(desc);
                Object before = new Object();
                Object value = new Object();
                if (sourceStatic) {
                    dst.setObject(dstSlot, before);
                } else {
                    dst.setObjectStatic(dstSlot, before);
                }
                Assert.assertArrayEquals(new Object[]{before, sourceStatic ? "default" : value}, (Object[]) target.call(src, dst, value));
                assertTrue(target.isValid());
            }
        }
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

    /** Checks that dedicated tag identities do not prevent frame allocation and tag-read elimination. */
    @Test
    public void virtualFrameStillEliminates() {
        RootNode root = new RootNode(null, descriptor(2)) {
            @Override
            public Object execute(VirtualFrame frame) {
                frame.setInt(0, 42);
                frame.copy(0, 1);
                return frame.getInt(1);
            }
        };
        OptimizedCallTarget target = assertPartialEvalEquals(() -> 42, root);
        Assert.assertEquals(42, target.call());
        assertTrue(target.isValid());
    }

    /** Repeats the frame regressions with frame assertions disabled to exercise payload checks independently. */
    @Test
    public void withoutFrameAssertions() throws IOException, InterruptedException {
        SubprocessTestUtils.newBuilder(FrameTagLocationIdentityTest.class, () -> {
            assertFalse(FrameWithoutBoxing.class.desiredAssertionStatus());
            bufferWriteDoesNotKillTag();
            tagWriteDoesNotKillBuffer();
            tagWriteThroughAliasedFrame();
            loopCarriedTagMutation();
            copySwapAndClear();
            checkedBounds();
            uncheckedAccesses();
            bulkCopy();
            constantOverlappingCopy();
            staticTags();
            staticPayloadIdentities();
            staticPrimitiveCopy();
            staticScalarRoundTrips();
            staticObjectCopyAndSwap();
            staticBounds();
            bulkCopyPreservesPayloadReads();
            dynamicCopyObservesSourceWrites();
            constantCopyPreservesObjectReads();
            constantCopyBetweenStaticAndNonStaticSlots();
            resetTags();
            resetPayloads();
            virtualFrameStillEliminates();
        }).disableAssertions(FrameWithoutBoxing.class).run();
    }

    private static void setKind(MaterializedFrame frame, FrameSlotKind kind) {
        switch (kind) {
            case Int -> frame.setInt(0, 42);
            case Boolean -> frame.setBoolean(0, true);
            case Double -> frame.setDouble(0, 42.5);
            default -> throw new AssertionError(kind);
        }
    }

    private static void initialize(MaterializedFrame frame) {
        for (int i = 0; i < frame.getFrameDescriptor().getNumberOfSlots(); i++) {
            if ((i & 1) == 0) {
                frame.setInt(i, 42 + i);
            } else {
                frame.setObject(i, "value" + i);
            }
        }
    }
}
