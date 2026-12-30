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
package com.oracle.truffle.api.dsl.test;

import static com.oracle.truffle.api.dsl.test.TestHelper.createRoot;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.CacheEntry;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.Idempotent;
import com.oracle.truffle.api.dsl.NonIdempotent;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.dsl.UnsupportedSpecializationException;
import com.oracle.truffle.api.dsl.test.CacheEntryTestFactory.AdmissionNodeGen;
import com.oracle.truffle.api.dsl.test.CacheEntryTestFactory.AssumptionNodeGen;
import com.oracle.truffle.api.dsl.test.CacheEntryTestFactory.BoxingNodeGen;
import com.oracle.truffle.api.dsl.test.CacheEntryTestFactory.EmptyNodeGen;
import com.oracle.truffle.api.dsl.test.CacheEntryTestFactory.FallbackNodeGen;
import com.oracle.truffle.api.dsl.test.CacheEntryTestFactory.InlinedEntryUserNodeGen;
import com.oracle.truffle.api.dsl.test.CacheEntryTestFactory.SimpleNodeGen;
import com.oracle.truffle.api.dsl.test.CacheEntryTestFactory.UncachedReplacementNodeGen;
import com.oracle.truffle.api.dsl.test.CacheEntryTestFactory.WidenNodeGen;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.NodeUtil;
import com.oracle.truffle.api.nodes.UnadoptableNode;
import com.oracle.truffle.api.nodes.UnexpectedResultException;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;

@SuppressWarnings({"truffle-inlining", "truffle-neverdefault", "truffle-sharing", "unused"})
public class CacheEntryTest {

    public abstract static class Entry extends Node {
        private final int value;
        private final Assumption assumption;

        protected Entry(int value) {
            this.value = value;
            assumption = Assumption.create();
        }

        protected Entry(Entry original) throws IllegalStateException, AssertionError {
            value = original.value;
            assumption = original.assumption;
        }

        protected Entry(Object first, Object second) {
            this(42);
        }

        public final boolean accepts(int input) {
            return value == input;
        }

        public final int getValue() {
            return value;
        }

        public final Assumption getAssumption() {
            return assumption;
        }
    }

    abstract static class FrameKeyNode extends Node {
        abstract Entry execute(VirtualFrame frame);

        static int key(VirtualFrame frame) {
            return (int) frame.getArguments()[0];
        }

        @Specialization(guards = "entry.accepts(key)", limit = "2")
        static Entry cached(@CacheEntry("key($frame)") Entry entry, @Bind("key($frame)") int key) {
            return entry;
        }
    }

    @Test
    public void testFrameKeyIsDynamic() {
        FrameKeyNode node = createRoot(CacheEntryTestFactory.FrameKeyNodeGen.create());
        FrameDescriptor descriptor = new FrameDescriptor();
        VirtualFrame first = Truffle.getRuntime().createVirtualFrame(new Object[]{1}, descriptor);
        VirtualFrame second = Truffle.getRuntime().createVirtualFrame(new Object[]{2}, descriptor);
        Entry entry = node.execute(first);
        assertEquals(1, entry.getValue());
        assertEquals(2, node.execute(second).getValue());
        assertSame(entry, node.execute(first));
    }

    abstract static class SimpleNode extends Node {
        abstract Entry execute(int value);

        @Specialization(guards = "entry.accepts(value)", limit = "3")
        static Entry cached(int value, @CacheEntry("value") Entry entry,
                        @Cached("entry.getValue()") int payload,
                        @Cached IdentityNode child,
                        @Cached InlinedBranchProfile profile) {
            profile.enter(entry);
            assert payload == entry.getValue();
            assert child.execute(payload) == payload;
            return entry;
        }
    }

    static class IdentityNode extends Node {
        int execute(int value) {
            return value;
        }

        static IdentityNode create() {
            return new IdentityNode();
        }
    }

    @Test
    public void testPayloadAndAdditionalCaches() {
        SimpleNode node = createRoot(SimpleNodeGen.create());
        Entry one = node.execute(1);
        assertEquals(1, one.getValue());
        assertSame(one, node.execute(1));
        assertNotSame(one, node.execute(2));
        assertEquals(3, node.execute(3).getValue());
        try {
            node.execute(4);
            throw new AssertionError("Limit must be enforced.");
        } catch (UnsupportedSpecializationException expected) {
            assertTrue(expected.getNode() == node);
        }
    }

    abstract static class SharedChildNode extends Node {
        abstract IdentityNode execute(int value, boolean wrapped);

        @Specialization(guards = {"value >= 0", "entry.accepts(value)"}, limit = "2")
        static IdentityNode cached(int value, boolean wrapped, @CacheEntry("value") Entry entry,
                        @Cached.Shared("direct") @Cached("new()") IdentityNode directChild,
                        @Cached.Shared("wrapped") @Cached(value = "createSharedChild()", neverDefault = false) IdentityNode wrappedChild) {
            return wrapped ? wrappedChild : directChild;
        }

        @Specialization(guards = "value < 0")
        static IdentityNode other(int value, boolean wrapped,
                        @Cached.Shared("direct") @Cached("new()") IdentityNode directChild,
                        @Cached.Shared("wrapped") @Cached(value = "createSharedChild()", neverDefault = false) IdentityNode wrappedChild) {
            return wrapped ? wrappedChild : directChild;
        }

        static IdentityNode createSharedChild() {
            return new IdentityNode();
        }
    }

    @Test
    public void testSharedChildrenCanBeReplaced() {
        SharedChildNode node = createRoot(CacheEntryTestFactory.SharedChildNodeGen.create());
        for (boolean wrapped : new boolean[]{false, true}) {
            IdentityNode child = node.execute(1, wrapped);
            assertSame(child, node.execute(-1, wrapped));
            assertTrue(NodeUtil.verify(node));

            IdentityNode replacement = child.replace(IdentityNode.create());
            assertSame(replacement, node.execute(1, wrapped));
            assertSame(replacement, node.execute(-1, wrapped));
            assertTrue(NodeUtil.verify(node));
        }
    }

    static class WideningEntry extends Entry {
        private volatile int lower;

        WideningEntry(int value) {
            super(value);
            lower = value;
        }

        final boolean acceptsRange(int value) {
            return lower <= value && value <= getValue();
        }

        final boolean tryWiden(int value) {
            assertNotNull(getRootNode());
            if (value != (long) getValue() - 1 || lower != getValue()) {
                return false;
            }
            lower = value;
            return true;
        }
    }

    abstract static class WidenNode extends Node {
        abstract IdentityNode execute(int value);

        @Specialization(guards = "entry.acceptsRange(value)", limit = "2")
        static IdentityNode cached(int value, @CacheEntry(value = "value", widen = "entry.tryWiden(value)") WideningEntry entry,
                        @Cached IdentityNode child) {
            return child;
        }

        @Specialization(replaces = "cached")
        static IdentityNode generic(int value) {
            return null;
        }
    }

    @Test
    public void testWidenKeepsEntryAndAdoptedChild() {
        WidenNode node = createRoot(WidenNodeGen.create());
        IdentityNode first = node.execute(10);
        Node entry = first.getParent();
        assertSame(first, node.execute(9));
        assertSame(entry, first.getParent());
        assertSame(first, node.execute(10));

        // Widening did not consume the second slot.
        assertNotNull(node.execute(20));
        assertSame(first, node.execute(9));
    }

    @Test
    public void testWidenAtCapacity() {
        WidenNode node = createRoot(WidenNodeGen.create());
        IdentityNode first = node.execute(10);
        IdentityNode second = node.execute(20);
        assertNotSame(first, second);
        assertSame(second, node.execute(19));
        assertSame(first, node.execute(10));
    }

    @Test
    public void testDeclinedWidenAtCapacityUsesGeneric() {
        WidenNode node = createRoot(WidenNodeGen.create());
        assertNotNull(node.execute(10));
        assertNotNull(node.execute(20));
        assertNull(node.execute(30));
    }

    static class CountingEntry extends Entry {
        CountingEntry(int value, List<Integer> created) {
            super(value);
            created.add(value);
        }
    }

    abstract static class LimitedNode extends Node {
        private final int limit;

        LimitedNode(int limit) {
            this.limit = limit;
        }

        final int getLimit() {
            return limit;
        }

        abstract Entry execute(int value, List<Integer> created);

        @Specialization(guards = "entry.accepts(value)", limit = "getLimit()")
        static Entry cached(int value, List<Integer> created, @CacheEntry({"value", "created"}) CountingEntry entry) {
            return entry;
        }

        @Specialization(replaces = "cached")
        static Entry generic(int value, List<Integer> created) {
            return null;
        }
    }

    @Test
    public void testZeroLimitSkipsConstruction() {
        LimitedNode node = createRoot(CacheEntryTestFactory.LimitedNodeGen.create(0));
        List<Integer> created = new ArrayList<>();
        assertNull(node.execute(1, created));
        assertNull(node.execute(2, created));
        assertTrue(created.isEmpty());
    }

    @Test
    public void testFullCacheSkipsConstruction() {
        LimitedNode node = createRoot(CacheEntryTestFactory.LimitedNodeGen.create(2));
        List<Integer> created = new ArrayList<>();
        Entry first = node.execute(1, created);
        assertNotNull(node.execute(2, created));
        assertSame(first, node.execute(1, created));
        assertNull(node.execute(3, created));
        assertNull(node.execute(4, created));
        assertEquals(List.of(1, 2), created);
    }

    abstract static class ZeroLimitNode extends Node {
        abstract Entry execute(int value, List<Integer> created);

        @Specialization(guards = "entry.accepts(value)", limit = "0")
        static Entry cached(int value, List<Integer> created, @CacheEntry({"value", "created"}) CountingEntry entry) {
            return entry;
        }
    }

    @Test
    public void testConstantZeroLimitSkipsConstruction() {
        ZeroLimitNode node = createRoot(CacheEntryTestFactory.ZeroLimitNodeGen.create());
        List<Integer> created = new ArrayList<>();
        assertThrows(UnsupportedSpecializationException.class, () -> node.execute(1, created));
        assertTrue(created.isEmpty());
    }

    abstract static class UnrolledLimitNode extends Node {
        abstract Entry execute(int value, List<Integer> created);

        @Idempotent
        static int getLimit() {
            return 1;
        }

        @Specialization(guards = "entry.accepts(value)", limit = "getLimit()", unroll = 2)
        static Entry cached(int value, List<Integer> created, @CacheEntry({"value", "created"}) CountingEntry entry) {
            return entry;
        }
    }

    @Test
    public void testUnrolledLimitSkipsDisabledSlots() {
        UnrolledLimitNode node = createRoot(CacheEntryTestFactory.UnrolledLimitNodeGen.create());
        List<Integer> created = new ArrayList<>();
        Entry first = node.execute(1, created);
        assertThrows(UnsupportedSpecializationException.class, () -> node.execute(2, created));
        assertSame(first, node.execute(1, created));
        assertEquals(List.of(1), created);
    }

    abstract static class DependentLimitNode extends Node {
        abstract Entry execute(int value, List<Integer> created);

        @Specialization(guards = "entry.accepts(value)", limit = "limit")
        static Entry cached(int value, List<Integer> created, @CacheEntry({"value", "created"}) CountingEntry entry,
                        @Cached("entry.getValue()") int limit) {
            return entry;
        }
    }

    @Test
    public void testCachedLimitRequiresCandidate() {
        DependentLimitNode node = createRoot(CacheEntryTestFactory.DependentLimitNodeGen.create());
        List<Integer> created = new ArrayList<>();
        Entry first = node.execute(2, created);
        assertThrows(UnsupportedSpecializationException.class, () -> node.execute(1, created));
        assertSame(first, node.execute(2, created));
        assertEquals(List.of(2, 1), created);
    }

    abstract static class AdmissionNode extends Node {
        abstract Entry execute(int value, Runnable onAccept);

        @Specialization(guards = "accepts(bound, value, onAccept)", limit = "2")
        static Entry cached(int value, Runnable onAccept, @CacheEntry("value") Entry entry,
                        @Bind("entry") Entry bound) {
            return entry;
        }

        @NonIdempotent
        static boolean accepts(Entry entry, int value, Runnable onAccept) {
            assertNotNull(entry.getRootNode());
            if (value < 0 || !entry.accepts(value)) {
                return false;
            }
            if (onAccept != null) {
                onAccept.run();
            }
            return true;
        }
    }

    @Test
    public void testRejectedCandidateLeavesHeadAdopted() {
        AdmissionNode node = createRoot(AdmissionNodeGen.create());
        Entry head = node.execute(1, null);
        assertThrows(UnsupportedSpecializationException.class, () -> node.execute(-1, null));
        assertSame(node, head.getParent());
        assertSame(head, node.execute(1, null));
    }

    @Test
    public void testFullCacheLeavesHeadAdopted() {
        AdmissionNode node = createRoot(AdmissionNodeGen.create());
        Entry first = node.execute(1, null);
        Entry head = node.execute(2, null);
        assertSame(head, first.getParent());
        assertThrows(UnsupportedSpecializationException.class, () -> node.execute(3, null));
        assertSame(node, head.getParent());
        assertSame(head, first.getParent());
    }

    @Test
    public void testRetryDoesNotReparentOldHead() {
        AdmissionNode node = createRoot(AdmissionNodeGen.create());
        Entry first = node.execute(1, null);
        // Publish a different entry in the guard, after the outer execution has read the head.
        assertThrows(UnsupportedSpecializationException.class, () -> node.execute(2, () -> node.execute(3, null)));
        Entry head = node.execute(3, null);
        assertSame(node, head.getParent());
        assertSame(head, first.getParent());
    }

    @GenerateInline
    @GenerateCached(false)
    abstract static class InlinedEntryNode extends Node {
        abstract Entry execute(Node node, int value);

        @Specialization(guards = "entry.accepts(value)", limit = "2")
        static Entry cached(Node node, int value, @CacheEntry("checkedValue(node, value)") Entry entry) {
            return entry;
        }

        static int checkedValue(Node node, int value) {
            assertNotNull(node.getRootNode());
            return value;
        }
    }

    abstract static class InlinedEntryUserNode extends Node {
        abstract Entry execute(int value);

        @Specialization
        static Entry useInlinedEntry(int value, @Bind Node node, @Cached InlinedEntryNode inlined) {
            return inlined.execute(node, value);
        }
    }

    @Test
    public void testInlinedEntryUsesEnclosingNode() {
        InlinedEntryUserNode node = createRoot(InlinedEntryUserNodeGen.create());
        Entry first = node.execute(1);
        Entry head = node.execute(2);
        assertThrows(UnsupportedSpecializationException.class, () -> node.execute(3));
        assertSame(node, head.getParent());
        assertSame(head, first.getParent());
    }

    abstract static class BoxingNode extends Node {
        abstract Object executeGeneric(int value, Entry expected);

        abstract int executeInt(int value, Entry expected) throws UnexpectedResultException;

        @Specialization(guards = "entry.accepts(value)", limit = "2", rewriteOn = UnexpectedResultException.class)
        static int cachedInt(int value, Entry expected, @CacheEntry("value") Entry entry) throws UnexpectedResultException {
            assertSame(expected, entry);
            return entry.getValue();
        }

        @Specialization(guards = "entry.accepts(value)", limit = "2", replaces = "cachedInt")
        static Object cached(int value, Entry expected, @CacheEntry("value") Entry entry) {
            return entry;
        }
    }

    @Test
    public void testBoxingUsesSameEntry() throws UnexpectedResultException {
        BoxingNode node = createRoot(BoxingNodeGen.create());
        Entry entry = (Entry) node.executeGeneric(42, null);
        assertEquals(42, node.executeInt(42, entry));
        assertSame(entry, node.executeGeneric(42, null));
    }

    abstract static class AssumptionNode extends Node {
        enum CachedState {
            EVEN,
            ODD
        }

        abstract Entry execute(int value);

        @Specialization(guards = "entry.accepts(value)", assumptions = "entry.getAssumption()", limit = "3")
        static Entry cached(int value, @CacheEntry("value") Entry entry,
                        @Cached("entry.getValue()") int payload,
                        @Cached IdentityNode child,
                        @Cached("stateFor(value)") CachedState state) {
            assert payload == entry.getValue();
            assert child.execute(payload) == payload;
            assertSame(stateFor(value), state);
            return entry;
        }

        static CachedState stateFor(int value) {
            return (value & 1) == 0 ? CachedState.EVEN : CachedState.ODD;
        }
    }

    @Test
    public void testRemovalCopiesPrivatePayload() {
        for (int removed = 1; removed <= 3; removed++) {
            AssumptionNode node = createRoot(AssumptionNodeGen.create());
            List<Entry> entries = new ArrayList<>();
            for (int value = 1; value <= 3; value++) {
                entries.add(node.execute(value));
            }
            entries.get(removed - 1).getAssumption().invalidate();
            assertEquals(4, node.execute(4).getValue());
            for (int value = 1; value <= 3; value++) {
                if (value != removed) {
                    Entry survivor = node.execute(value);
                    assertEquals(value, survivor.getValue());
                    assertSame(entries.get(value - 1).getAssumption(), survivor.getAssumption());
                }
            }
            assertTrue(NodeUtil.verify(node));
        }
    }

    abstract static class NullArgumentsNode extends Node {
        abstract Entry execute(int value);

        @Specialization(guards = "entry.accepts(value)", assumptions = "entry.getAssumption()", limit = "2")
        static Entry cached(int value, @CacheEntry({"null", "null"}) Entry entry) {
            return entry;
        }
    }

    @Test
    public void testNullArgumentsSelectEntryConstructor() {
        NullArgumentsNode node = createRoot(CacheEntryTestFactory.NullArgumentsNodeGen.create());
        assertEquals(42, node.execute(42).getValue());
    }

    @GenerateUncached
    abstract static class FallbackNode extends Node {
        abstract int execute(Object value);

        @Specialization(guards = "entry.accepts(value)", limit = "1", excludeForUncached = true)
        static int cached(int value, @CacheEntry EmptyEntry entry) {
            return value;
        }

        @Specialization
        static int generic(int value) {
            return -value;
        }

        @Fallback
        static int fallback(Object value) {
            return 0;
        }
    }

    @Test
    public void testGenericSpecializationShieldsFallback() {
        FallbackNode node = createRoot(FallbackNodeGen.create());
        assertEquals(42, node.execute(42));
        assertEquals(-43, node.execute(43));
        assertEquals(0, node.execute("other"));
        assertEquals(42, node.execute(42));
        assertEquals(-42, FallbackNodeGen.getUncached().execute(42));
        assertEquals(0, FallbackNodeGen.getUncached().execute("other"));
    }

    @GenerateUncached
    abstract static class UncachedReplacementNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry != null")
        static int cached(int value, @CacheEntry("1") Entry entry) {
            return value + entry.getValue();
        }

        @Specialization(replaces = "cached")
        static int generic(int value) {
            return value;
        }
    }

    @Test
    public void testUncachedUsesReplacingSpecialization() {
        UncachedReplacementNode node = createRoot(UncachedReplacementNodeGen.create());
        assertEquals(2, node.execute(1));
        assertEquals(1, UncachedReplacementNodeGen.getUncached().execute(1));
    }

    public abstract static class EmptyEntry extends Node {
        private final int expected = 42;
        private final Assumption assumption = Assumption.create();

        protected EmptyEntry() {
        }

        public final boolean accepts(int value) {
            return value == expected;
        }

        public final Assumption getAssumption() {
            return assumption;
        }
    }

    abstract static class EmptyNode extends Node {
        abstract EmptyEntry execute(int value);

        @Specialization(guards = "entry.accepts(value)", limit = "1", assumptions = "entry.getAssumption()")
        static EmptyEntry cached(int value, @CacheEntry EmptyEntry entry) {
            return entry;
        }
    }

    @Test
    public void testSingleSlotAssumptionWithoutCopyConstructor() {
        EmptyNode node = createRoot(EmptyNodeGen.create());
        EmptyEntry original = node.execute(42);
        original.getAssumption().invalidate();
        EmptyEntry replacement = node.execute(42);
        assertNotSame(original, replacement);
        assertTrue(replacement.getAssumption().isValid());
    }

    public abstract static class GenericEntry<T> extends Node {
        private final T value;
        private final Assumption assumption;

        protected GenericEntry(T value) {
            this.value = value;
            assumption = Assumption.create();
        }

        protected GenericEntry(GenericEntry<T> original) {
            value = original.value;
            assumption = original.assumption;
        }

        public final boolean accepts(Object input) {
            return value == input;
        }

        public final T getValue() {
            return value;
        }

        public final Assumption getAssumption() {
            return assumption;
        }
    }

    abstract static class GenericNode extends Node {
        abstract GenericEntry<String> execute(String value);

        @Specialization(guards = "entry.accepts(value)", assumptions = "entry.getAssumption()", limit = "3")
        static GenericEntry<String> cached(String value, @CacheEntry("value") GenericEntry<String> entry) {
            return entry;
        }
    }

    @Test
    public void testGenericConstructorsAndCopy() {
        GenericNode node = createRoot(CacheEntryTestFactory.GenericNodeGen.create());
        GenericEntry<String> one = node.execute("one");
        GenericEntry<String> two = node.execute("two");
        two.getAssumption().invalidate();
        assertEquals("three", node.execute("three").getValue());
        assertSame(one.getAssumption(), node.execute("one").getAssumption());
        assertEquals("one", node.execute("one").getValue());
    }

    public abstract static class VarargsEntry extends Node {
        private final int value;
        private final Object[] keys;

        protected VarargsEntry(int value, Object... keys) {
            this.value = value;
            this.keys = keys;
        }

        public final boolean accepts(int input) {
            return value == input;
        }

        public final int getKeyCount() {
            return keys.length;
        }
    }

    abstract static class VarargsNode extends Node {
        abstract VarargsEntry execute(int value, Object[] keys);

        @Specialization(guards = "entry.accepts(value)", limit = "3")
        static VarargsEntry cached(int value, Object[] keys, @CacheEntry({"value", "keys"}) VarargsEntry entry) {
            return entry;
        }
    }

    @Test
    public void testVarargsConstructor() {
        VarargsNode node = createRoot(CacheEntryTestFactory.VarargsNodeGen.create());
        Object[] keys = {"first", "second"};
        VarargsEntry entry = node.execute(42, keys);
        assertEquals(2, entry.getKeyCount());
        assertSame(entry, node.execute(42, keys));
    }

    public abstract static class ThrowingEntry extends Node {
        private final int value;

        protected ThrowingEntry(int value) throws IOException {
            if (value < 0) {
                throw new IOException("Negative value.");
            }
            this.value = value;
        }

        public final boolean accepts(int input) {
            return value == input;
        }
    }

    abstract static class ThrowingNode extends Node {
        abstract ThrowingEntry execute(int value) throws IOException;

        @Specialization(guards = "entry.accepts(value)", limit = "3")
        static ThrowingEntry cached(int value, @CacheEntry("value") ThrowingEntry entry) throws IOException {
            return entry;
        }
    }

    @Test
    public void testConstructorExceptionDoesNotPublishEntry() throws IOException {
        ThrowingNode node = createRoot(CacheEntryTestFactory.ThrowingNodeGen.create());
        try {
            node.execute(-1);
            throw new AssertionError("Constructor exception must propagate.");
        } catch (IOException expected) {
            assertTrue(expected.getMessage() != null);
        }
        ThrowingEntry entry = node.execute(42);
        assertSame(entry, node.execute(42));
    }

    abstract static class AbstractMethodEntry extends Node {
        abstract boolean accepts(int value);
    }

    abstract static class AbstractMethodErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)", limit = "2")
        static int cached(int value,
                        @ExpectError("A cache entry class must not require implementation of abstract methods.") @CacheEntry AbstractMethodEntry entry) {
            return value;
        }
    }

    static class ReservedFieldEntry extends Node {
        // Checkstyle: stop field name check
        final int key_;
        // Checkstyle: resume field name check

        ReservedFieldEntry(int key) {
            this.key_ = key;
        }
    }

    abstract static class ReservedFieldErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.key_ == value", limit = "2")
        static int cached(int value,
                        @ExpectError("Cache entry field 'key_' must not end with an underscore. This suffix is reserved for generated fields.") @CacheEntry("value") ReservedFieldEntry entry,
                        @Cached("entry.key_") int key) {
            return key;
        }
    }

    public static final class FinalEntry extends Node {
        private final int expected = 42;

        public boolean accepts(int value) {
            return value == expected;
        }
    }

    abstract static class FinalErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)")
        static int cached(int value,
                        @ExpectError("A cache entry class must not be final.") @CacheEntry FinalEntry entry) {
            return value;
        }
    }

    static class UnadoptableEntry extends Entry implements UnadoptableNode {
        UnadoptableEntry(int value) {
            super(value);
        }
    }

    abstract static class UnadoptableEntryErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)", limit = "1")
        static int cached(int value,
                        @ExpectError("A cache entry class must not implement UnadoptableNode.") @CacheEntry("value") UnadoptableEntry entry) {
            return value;
        }
    }

    static sealed class SealedEntry extends Entry permits SealedEntryImpl {
        SealedEntry(int value) {
            super(value);
        }
    }

    static final class SealedEntryImpl extends SealedEntry {
        SealedEntryImpl(int value) {
            super(value);
        }
    }

    abstract static class SealedEntryErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)")
        static int cached(int value,
                        @ExpectError("A cache entry class must not be sealed.") @CacheEntry("value") SealedEntry entry) {
            return value;
        }
    }

    class InnerEntry extends Entry {
        InnerEntry(int value) {
            super(value);
        }
    }

    abstract static class InnerEntryErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)")
        static int cached(int value,
                        @ExpectError("A cache entry member class must be static.") @CacheEntry("value") InnerEntry entry) {
            return value;
        }
    }

    abstract static class WidenTypeErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)")
        static int cached(int value,
                        @ExpectError("A cache entry widen expression must return boolean.") @CacheEntry(value = "value", widen = "entry.getValue()") Entry entry) {
            return value;
        }
    }

    abstract static class WidenMultipleGuardsErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = {"value >= 0", "entry.accepts(value)"})
        static int cached(int value,
                        @ExpectError("Cache entry widening requires a single explicit specialization guard that binds the entry.") //
                        @CacheEntry(value = "value", widen = "entry.accepts(value)") Entry entry) {
            return value;
        }
    }

    abstract static class WidenOtherCacheErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)")
        static int cached(int value,
                        @ExpectError("A cache entry widen expression cannot bind other DSL-injected parameter 'cachedValue'.") //
                        @CacheEntry(value = "value", widen = "entry.accepts(cachedValue)") Entry entry,
                        @Cached("value") int cachedValue) {
            return value;
        }
    }

    abstract static class WidenNotBoundErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)")
        static int cached(int value,
                        @ExpectError("A cache entry widen expression must bind the cache entry parameter.") @CacheEntry(value = "value", widen = "true") Entry entry) {
            return value;
        }
    }

    abstract static class GuardErrorNode extends Node {
        abstract int execute(int value);

        @Specialization
        static int cached(int value,
                        @ExpectError("A cache entry must be bound in a specialization guard.") @CacheEntry("value") Entry entry) {
            return value;
        }
    }

    abstract static class CacheBeforeEntryErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)")
        static int cached(int value, @Cached("value") int cachedValue,
                        @ExpectError("@CacheEntry must precede all @Cached, @CachedLibrary and @Bind parameters.") @CacheEntry("value") Entry entry) {
            return cachedValue;
        }
    }

    abstract static class BindBeforeEntryErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)")
        static int cached(int value, @Bind("value") int boundValue,
                        @ExpectError("@CacheEntry must precede all @Cached, @CachedLibrary and @Bind parameters.") @CacheEntry("value") Entry entry) {
            return boundValue;
        }
    }

    abstract static class CachedDependencyErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)")
        static int cached(int value,
                        @ExpectError("A cache entry initializer cannot bind DSL-injected parameter 'cachedValue'.") @CacheEntry("cachedValue") Entry entry,
                        @Cached("value") int cachedValue) {
            return cachedValue;
        }
    }

    abstract static class BindDependencyErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)")
        static int cached(int value,
                        @ExpectError("A cache entry initializer cannot bind DSL-injected parameter 'boundValue'.") @CacheEntry("boundValue") Entry entry,
                        @Bind("value") int boundValue) {
            return boundValue;
        }
    }

    abstract static class MultipleErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = {"first.accepts(value)", "second.accepts(value)"})
        static int cached(int value, @CacheEntry("value") Entry first,
                        @ExpectError("At most one @CacheEntry parameter is permitted per specialization.") @CacheEntry("value") Entry second) {
            return value;
        }
    }

    abstract static class CopyErrorNode extends Node {
        static final Assumption ASSUMPTION = Assumption.create();

        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)", assumptions = "ASSUMPTION")
        static int cached(int value,
                        @ExpectError("A cache entry used with assumptions must declare an accessible copy constructor taking its own type.") @CacheEntry EmptyEntry entry) {
            return value;
        }
    }

    abstract static class ReachableFallbackErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)", limit = "1")
        static int cached(int value,
                        @ExpectError("A cache entry specialization cannot reach @Fallback. Add a more generic specialization before @Fallback.") @CacheEntry("value") Entry entry) {
            return value;
        }

        @Fallback
        static int fallback(int value) {
            return -value;
        }
    }

    abstract static class FallbackWithCachesErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = {"entry.accepts(value)", "value == key"}, assumptions = "entry.getAssumption()", limit = "2")
        static int cached(int value,
                        @ExpectError("A cache entry specialization cannot reach @Fallback. Add a more generic specialization before @Fallback.") @CacheEntry("value") Entry entry,
                        @Cached("value") int key) {
            return key;
        }

        @Fallback
        static int fallback(int value) {
            return -value;
        }
    }

    static class CheckedCopyEntry extends Entry {
        CheckedCopyEntry(int value) {
            super(value);
        }

        CheckedCopyEntry(CheckedCopyEntry original) throws IOException {
            super(original);
        }
    }

    abstract static class AssumptionCheckedCopyErrorNode extends Node {
        abstract int execute(int value) throws IOException;

        @Specialization(guards = "entry.accepts(value)", assumptions = "entry.getAssumption()")
        static int cached(int value,
                        @ExpectError("A cache entry copy constructor used with assumptions must not declare checked exceptions: IOException.") @CacheEntry("value") CheckedCopyEntry entry) {
            return value;
        }
    }

    abstract static class TypeErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "value == entry.length()")
        static int cached(int value,
                        @ExpectError("A cache entry must be a class extending Node.") @CacheEntry String entry) {
            return value;
        }
    }

    @GenerateUncached
    abstract static class UncachedErrorNode extends Node {
        abstract int execute(int value);

        @Specialization(guards = "entry.accepts(value)", limit = "1")
        static int cached(int value,
                        @ExpectError("Cache entry specializations cannot execute uncached. Define a replacing specialization or set excludeForUncached=true.") @CacheEntry("value") Entry entry) {
            return value;
        }
    }
}
