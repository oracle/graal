/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * The Universal Permissive License (UPL), Version 1.0
 *
 * Subject to the condition set forth below, permission is hereby granted to any
 * person obtaining a copy of this software, associated documentation and/or
 * data (collectively the "Software"), free of charge and under any and all
 * copyright rights in the Software, and any and all patent rights owned or
 * freely licensable by each licensor hereunder covering either (i) the
 * unmodified Software as contributed to or provided by such licensor, or (ii)
 * the Larger Works (as defined below), to deal in both
 *
 * (a) the Software, and
 *
 * (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
 * one is included with the Software each a "Larger Work" to which the Software
 * is contributed by such licensors),
 *
 * without restriction, including without limitation the rights to copy, create
 * derivative works of, display, perform, and distribute the Software and make,
 * use, sell, offer for sale, import, export, have made, and have sold the
 * Software and the Larger Work(s), and to sublicense the foregoing rights on
 * either these or other terms.
 *
 * This license is subject to the following condition:
 *
 * The above copyright notice and either this complete permission notice or at a
 * minimum a reference to the UPL must be included in all copies or substantial
 * portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.oracle.truffle.api.bytecode.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;

import com.oracle.truffle.api.bytecode.BytecodeConfig;
import com.oracle.truffle.api.bytecode.BytecodeRootNode;
import com.oracle.truffle.api.bytecode.BytecodeRootNodes;
import com.oracle.truffle.api.bytecode.BytecodeVersion;
import com.oracle.truffle.api.bytecode.ConstantOperand;
import com.oracle.truffle.api.bytecode.GenerateBytecode;
import com.oracle.truffle.api.bytecode.Operation;
import com.oracle.truffle.api.dsl.CacheEntry;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Idempotent;
import com.oracle.truffle.api.dsl.NonIdempotent;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.object.DynamicObject;
import com.oracle.truffle.api.object.PropertyGetter;
import com.oracle.truffle.api.object.Shape;

@RunWith(Parameterized.class)
public class BytecodeCacheEntryTest {

    @Parameters(name = "uncached={0}")
    public static List<Boolean> parameters() {
        return List.of(false, true);
    }

    @Parameter public boolean uncached;

    @Test
    public void testDynamicKey() {
        BytecodeRootNodes<CacheEntryRootNode> nodes = CacheEntryRootNodeGen.create(null, BytecodeConfig.DEFAULT, b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginReadDynamic();
            b.emitLoadArgument(0);
            b.emitLoadArgument(1);
            b.emitLoadArgument(2);
            b.endReadDynamic();
            b.endReturn();
            b.endRoot();
        });
        CacheEntryRootNode root = nodes.getNode(0);
        root.getBytecodeNode().setUncachedThreshold(uncached ? Integer.MAX_VALUE : 0);
        DynamicObject receiver = new TestObject();
        DynamicObject.PutNode put = DynamicObject.PutNode.getUncached();
        put.execute(receiver, "first", 42);
        put.execute(receiver, "second", 43L);
        assertEquals(42, root.getCallTarget().call(receiver, "first", -1));
        assertEquals(43L, root.getCallTarget().call(receiver, "second", -1));
        assertEquals(-1, root.getCallTarget().call(receiver, "missing", -1));
        assertEquals(-2, root.getCallTarget().call(receiver, "missing", -2));
        // A fourth key replaces the three cached entries.
        assertEquals(-3, root.getCallTarget().call(receiver, "fourth", -3));
        assertEquals(43L, root.getCallTarget().call(receiver, "second", -1));
        put.execute(receiver, "first", "changed");
        assertEquals("changed", root.getCallTarget().call(receiver, "first", -1));
    }

    @Test
    public void testConstantKey() {
        BytecodeRootNodes<CacheEntryRootNode> nodes = CacheEntryRootNodeGen.create(null, BytecodeConfig.DEFAULT, b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginReadFixed("value");
            b.emitLoadArgument(0);
            b.emitLoadArgument(1);
            b.endReadFixed();
            b.endReturn();
            b.endRoot();
        });
        CacheEntryRootNode root = nodes.getNode(0);
        root.getBytecodeNode().setUncachedThreshold(uncached ? Integer.MAX_VALUE : 0);
        DynamicObject receiver = new TestObject();
        assertEquals(-1, root.getCallTarget().call(receiver, -1));
        assertEquals(-2, root.getCallTarget().call(receiver, -2));
        DynamicObject.PutNode put = DynamicObject.PutNode.getUncached();
        put.execute(receiver, "value", 42);
        assertEquals(42, root.getCallTarget().call(receiver, -1));
        put.execute(receiver, "value", "changed");
        assertEquals("changed", root.getCallTarget().call(receiver, -1));
        // Force overflow even if changing the value did not change the shape.
        put.execute(receiver, "extra", 1);
        assertEquals("changed", root.getCallTarget().call(receiver, -1));
        put.execute(receiver, "another", 2);
        assertEquals("changed", root.getCallTarget().call(receiver, -1));
    }

    private CacheEntryRootNode createWideningRoot(int limit) {
        BytecodeRootNodes<CacheEntryRootNode> nodes = CacheEntryRootNodeGen.create(null, BytecodeConfig.DEFAULT, b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginWidenKey();
            b.emitLoadArgument(0);
            b.endWidenKey();
            b.endReturn();
            b.endRoot();
        });
        CacheEntryRootNode root = nodes.getNode(0);
        root.limit = limit;
        root.getBytecodeNode().setUncachedThreshold(uncached ? Integer.MAX_VALUE : 0);
        return root;
    }

    @Test
    public void testZeroLimitSkipsConstruction() {
        CacheEntryRootNode root = createWideningRoot(0);
        assertEquals(10, root.getCallTarget().call(10));
        assertEquals(20, root.getCallTarget().call(20));
        assertEquals(0, root.entriesCreated);
    }

    @Test
    public void testWidening() {
        CacheEntryRootNode root = createWideningRoot(1);
        Object first = root.getCallTarget().call(10);
        Object second = root.getCallTarget().call(9);
        if (uncached) {
            assertEquals(10, first);
            assertEquals(9, second);
        } else {
            assertTrue(first instanceof WideningKeyEntry);
            assertSame(first, second);
            assertSame(first, root.getCallTarget().call(10));
        }
        assertEquals(20, root.getCallTarget().call(20));
        assertEquals(30, root.getCallTarget().call(30));
        assertEquals(uncached ? 0 : 1, root.entriesCreated);
    }

    static class WideningKeyEntry extends Node {
        private final int key;
        private final int bytecodeIndex;
        private volatile boolean widened;

        WideningKeyEntry(int key, int bytecodeIndex, CacheEntryRootNode root) {
            root.entriesCreated++;
            this.key = key;
            this.bytecodeIndex = bytecodeIndex;
        }

        final boolean accepts(int value) {
            return value == key || widened && value == (long) key - 1;
        }

        final boolean tryWiden(int value, int bci) {
            assertEquals(bytecodeIndex, bci);
            if (widened || value != (long) key - 1) {
                return false;
            }
            widened = true;
            return true;
        }
    }

    private static final class TestObject extends DynamicObject {
        TestObject() {
            super(Shape.newBuilder().build());
        }
    }

    abstract static class PropertyReadEntry extends Node {

        private final Shape shape;
        private final Object key;
        private final PropertyGetter getter;

        protected PropertyReadEntry(Shape shape, Object key) {
            this.shape = shape;
            this.key = key;
            this.getter = shape.makePropertyGetter(key);
        }

        @NonIdempotent
        public final boolean accepts(DynamicObject receiver, Object requestedKey) {
            return receiver.getShape() == shape && key == requestedKey;
        }

        @Idempotent
        public final Shape getShape() {
            return shape;
        }

        public final Object get(DynamicObject receiver, Object defaultValue) {
            return getter == null ? defaultValue : getter.get(receiver);
        }
    }

    @GenerateBytecode(version = BytecodeVersion.LATEST, languageClass = BytecodeDSLTestLanguage.class, enableUncachedInterpreter = true)
    abstract static class CacheEntryRootNode extends DebugBytecodeRootNode implements BytecodeRootNode {

        private int limit;
        private int entriesCreated;

        protected CacheEntryRootNode(BytecodeDSLTestLanguage language, FrameDescriptor frameDescriptor) {
            super(language, frameDescriptor);
        }

        @Operation
        static final class ReadDynamic {

            @SuppressWarnings("unused")
            @Specialization(guards = "entry.accepts(receiver, key)", limit = "3", excludeForUncached = true)
            static Object cached(DynamicObject receiver, Object key, Object defaultValue,
                            @CacheEntry({"receiver.getShape()", "key"}) PropertyReadEntry entry) {
                return entry.get(receiver, defaultValue);
            }

            @Specialization(replaces = "cached")
            static Object generic(DynamicObject receiver, Object key, Object defaultValue,
                            @Cached DynamicObject.GetNode getNode) {
                return getNode.execute(receiver, key, defaultValue);
            }
        }

        final int getLimit() {
            return limit;
        }

        @Operation
        static final class WidenKey {
            @SuppressWarnings("unused")
            @Specialization(guards = "entry.accepts(value)", limit = "$rootNode.getLimit()")
            static Object cached(int value,
                            @CacheEntry(value = {"value", "$bytecodeIndex", "$rootNode"}, widen = "entry.tryWiden(value, $bytecodeIndex)") WideningKeyEntry entry) {
                return entry;
            }

            @Specialization(replaces = "cached")
            static Object generic(int value) {
                return value;
            }
        }

        @Operation
        @ConstantOperand(type = String.class)
        static final class ReadFixed {

            @SuppressWarnings("unused")
            @Specialization(guards = "receiver.getShape() == entry.getShape()", limit = "3", excludeForUncached = true)
            static Object cached(VirtualFrame frame, String key, DynamicObject receiver, Object defaultValue,
                            @CacheEntry({"receiver.getShape()", "key"}) PropertyReadEntry entry) {
                return entry.get(receiver, defaultValue);
            }

            @Specialization(replaces = "cached")
            static Object generic(String key, DynamicObject receiver, Object defaultValue,
                            @Cached DynamicObject.GetNode getNode) {
                return getNode.execute(receiver, key, defaultValue);
            }
        }
    }
}
