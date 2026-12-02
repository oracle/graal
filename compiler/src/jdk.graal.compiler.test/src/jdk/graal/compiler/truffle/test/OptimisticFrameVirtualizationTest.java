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

import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.BasePhase.PhaseOptions;
import jdk.graal.compiler.truffle.nodes.frame.NewFrameNode;
import jdk.graal.compiler.truffle.nodes.frame.VirtualFrameSetNode;

import org.graalvm.polyglot.Context;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameInstance.FrameAccess;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.FrameSlotTypeException;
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

    private static FrameDescriptor indexedSlots(int slots) {
        var builder = FrameDescriptor.newBuilder();
        builder.addSlots(slots, FrameSlotKind.Illegal);
        return builder.build();
    }

    private static RootNode frameRoot(int slots, FrameFunction body) {
        return new RootNode(null, indexedSlots(slots)) {
            @Override
            public Object execute(VirtualFrame frame) {
                return body.execute(frame);
            }
        };
    }

    @TruffleBoundary
    private static int iterationMarker(int remaining) {
        return remaining - 1;
    }

    @TruffleBoundary
    private static int iterationMarker(int[] remaining) {
        return --remaining[0];
    }

    @Test
    public void reuseStraightLineTable() {
        RootNode root = new RootNode(null, indexedSlots(1024)) {
            @Override
            @ExplodeLoop
            public Object execute(VirtualFrame frame) {
                Object marker = frame.getArguments()[0];
                frame.setObject(1000, marker);
                for (int i = 0; i < 80; i++) {
                    frame.setInt(i, i);
                }
                boolean same = frame.getObject(1000) == marker;
                CompilerAsserts.partialEvaluationConstant(same);
                return same && frame.getInt(79) == 79;
            }
        };
        var target = compileHelper("straightLineTable", root, new Object[]{new Object()});
        Assert.assertEquals(true, target.call(new Object()));
        Assert.assertTrue(target.isValid());
    }

    @Test
    public void tableReuseDoesNotAffectSiblingPath() {
        RootNode root = frameRoot(2, frame -> {
            boolean overwrite = (boolean) frame.getArguments()[0];
            frame.setInt(0, 7);
            if (overwrite) {
                frame.setInt(0, 9);
                frame.setInt(1, 42);
                int value = frame.getInt(0);
                CompilerAsserts.partialEvaluationConstant(value);
                return value;
            }
            int value = frame.getInt(0);
            CompilerAsserts.partialEvaluationConstant(value);
            return value;
        });
        var target = (OptimizedCallTarget) root.getCallTarget();
        Assert.assertEquals(7, target.call(false));
        Assert.assertEquals(9, target.call(true));
        compileHelper("siblingTable", root, new Object[]{false});
        Assert.assertEquals(7, target.call(false));
        Assert.assertEquals(9, target.call(true));
        Assert.assertTrue(target.isValid());
    }

    @Test
    public void unrolledExitsDoNotReuseTheFirstExitValue() {
        RootNode root = new RootNode(null, indexedSlots(1)) {
            @Override
            @ExplodeLoop(kind = ExplodeLoop.LoopExplosionKind.FULL_UNROLL)
            public Object execute(VirtualFrame frame) {
                int stop = (int) frame.getArguments()[0];
                frame.setInt(0, 0);
                for (int i = 1; i <= 3; i++) {
                    frame.setInt(0, i);
                    if (i == stop) {
                        break;
                    }
                }
                return frame.getInt(0);
            }
        };
        var target = (OptimizedCallTarget) root.getCallTarget();
        for (int i = 1; i <= 3; i++) {
            Assert.assertEquals(i, target.call(i));
        }
        compileHelper("unrolledExits", root, new Object[]{1});
        for (int i = 1; i <= 3; i++) {
            Assert.assertEquals(i, target.call(i));
        }
        Assert.assertTrue(target.isValid());
    }

    private static volatile int publishedIteration;

    @Test
    public void wideFrameKeepsForwardingUntilMaterialization() {
        var root = new RootNode(null, indexedSlots(1024)) {
            @Override
            @ExplodeLoop
            public Object execute(VirtualFrame frame) {
                frame.setObject(1023, frame.getArguments()[1]);
                int forwarded = 0;
                for (int i = 0; i < 72; i++) {
                    publishedIteration = i; // A new table is needed after each unmodeled effect.
                    frame.setInt(3, i);
                    if (CompilerDirectives.isPartialEvaluationConstant(frame.getInt(3))) {
                        forwarded++;
                    }
                }
                if ((boolean) frame.getArguments()[0]) {
                    return frame.materialize();
                }
                return forwarded;
            }
        };
        Object marker = new Object();
        var target = (OptimizedCallTarget) root.getCallTarget();
        target.call(false, marker);
        target.compile(true);
        target.waitForCompilation();
        Assert.assertEquals(72, target.call(false, marker));
        Assert.assertTrue(target.isValid());
        Object last = new Object();
        MaterializedFrame materialized = (MaterializedFrame) target.call(true, last);
        Assert.assertSame(last, materialized.getObject(1023));
        Assert.assertEquals(71, materialized.getInt(3));
    }

    @Test
    public void outOfBoundsReadKeepsItsException() {
        RootNode root = frameRoot(1, frame -> {
            boolean badIndex = (boolean) frame.getArguments()[0];
            frame.setInt(0, 42);
            int valid = frame.getInt(0);
            CompilerAsserts.partialEvaluationConstant(valid);
            return badIndex ? frame.getInt(1) : valid;
        });
        var target = (OptimizedCallTarget) root.getCallTarget();
        Assert.assertThrows(ArrayIndexOutOfBoundsException.class, () -> target.call(true));
        Assert.assertEquals(42, target.call(false));
        compileHelper("outOfBoundsFrameRead", root, new Object[]{false});
        Assert.assertTrue(target.isValid());
        Assert.assertEquals(42, target.call(false));
        Assert.assertThrows(ArrayIndexOutOfBoundsException.class, () -> target.call(true));
    }

    @TruffleBoundary
    private static Object readArray(Object[] array) {
        return array[0];
    }

    @Test
    public void primitiveWriteWithMaterializedObjectLane() throws NoSuchFieldException {
        Class<?> impl = Truffle.getRuntime().createVirtualFrame(new Object[0], FrameDescriptor.newBuilder().build()).getClass();
        long offset = UNSAFE.objectFieldOffset(impl.getDeclaredField("indexedLocals"));
        RootNode root = frameRoot(2, frame -> {
            Object marker = frame.getArguments()[0];
            int value = (int) frame.getArguments()[1];
            frame.setObject(0, marker);
            Object observed = readArray((Object[]) UNSAFE.getReference(frame, offset));
            frame.setInt(1, value);
            return observed == marker ? frame.getInt(1) : -1;
        });
        var target = (OptimizedCallTarget) root.getCallTarget();
        Object marker = new Object();
        Assert.assertEquals(5, target.call(marker, 5));
        target.compile(true);
        target.waitForCompilation();
        Assert.assertTrue(target.isValid());
        Assert.assertEquals(43, target.call(new Object(), 43));
        Assert.assertTrue(target.isValid());
    }

    @Test
    public void tagQueriesAtConsumer() {
        RootNode root = frameRoot(2, frame -> {
            int n = (int) frame.getArguments()[0];
            frame.setInt(0, n);
            frame.copy(0, 1);
            boolean matches = frame.isInt(1) && !frame.isByte(1) && frame.getTag(1) == FrameSlotKind.Int.tag;
            CompilerAsserts.partialEvaluationConstant(matches);
            return matches ? n : -1;
        });
        var target = compileHelper("tagQueries", root, new Object[]{7});
        Assert.assertEquals(42, target.call(42));
        Assert.assertTrue(target.isValid());
    }

    @Test
    public void positiveMergedSlotAtConsumer() {
        RootNode root = frameRoot(1, frame -> {
            if ((boolean) frame.getArguments()[0]) {
                frame.setInt(0, 1);
            } else {
                frame.setInt(0, 2);
            }
            int value = frame.getInt(0);
            CompilerAsserts.partialEvaluationConstant(value > 0);
            return value;
        });
        var target = (OptimizedCallTarget) root.getCallTarget();
        target.call(true);
        target.call(false);
        compileHelper("positiveMergedSlot", root, new Object[]{true});
        Assert.assertEquals(1, target.call(true));
        Assert.assertEquals(2, target.call(false));
        Assert.assertTrue(target.isValid());
    }

    @Test
    public void backedgeCanReuseVersionAfterOverwritingOperand() {
        assertBackedgeWithLiveOperand(false, 9);
    }

    @Test
    public void matchingLiveOperandReusesFoldedBranch() {
        assertBackedgeWithLiveOperand(true, 7);
    }

    @Test
    public void conflictingLiveOperandDoesNotReuseFoldedBranch() {
        assertBackedgeWithLiveOperand(true, 9);
    }

    private void assertBackedgeWithLiveOperand(boolean consume, int backedgeValue) {
        var root = new RootNode(null, indexedSlots(1)) {
            @Override
            @ExplodeLoop(kind = ExplodeLoop.LoopExplosionKind.MERGE_EXPLODE)
            public Object execute(VirtualFrame frame) {
                int pc = CompilerDirectives.mergeExplodeKey(0);
                while (true) {
                    switch (pc) {
                        case 0 -> {
                            frame.setInt(0, 7);
                            pc = 1;
                        }
                        case 1 -> {
                            if (!consume) {
                                frame.setInt(0, 9);
                            }
                            boolean first = frame.getInt(0) == 7;
                            // Keep the trip count out of the tracked slots so only the operand
                            // under test can constrain reuse of this bytecode.
                            if (iterationMarker((int[]) frame.getArguments()[0]) < 0) {
                                return first;
                            }
                            frame.setInt(0, backedgeValue);
                        }
                        default -> throw new AssertionError();
                    }
                }
            }
        };
        var target = (OptimizedCallTarget) root.getCallTarget();
        target.call(new int[]{0});
        target.call(new int[]{4});
        var graph = partialEval(target, new Object[]{new int[]{2}});
        Assert.assertEquals(consume && backedgeValue != 7 ? 2 : 1, countInvokes(graph, "iterationMarker"));
        compile(target, graph);
        Assert.assertEquals(consume, target.call(new int[]{0}));
        Assert.assertEquals(consume && backedgeValue == 7, target.call(new int[]{11}));
        Assert.assertTrue(target.isValid());
    }

    @Test
    public void stackConstantForwardsWithoutPeeling() {
        assertStackIdentityAcrossDispatch(true);
    }

    @Test
    public void stackRuntimeValueForwardsWithoutPeeling() {
        assertStackIdentityAcrossDispatch(false);
    }

    private void assertStackIdentityAcrossDispatch(boolean constantOperand) {
        var root = new RootNode(null, indexedSlots(3)) {
            @Override
            @ExplodeLoop(kind = ExplodeLoop.LoopExplosionKind.MERGE_EXPLODE)
            public Object execute(VirtualFrame frame) {
                frame.setInt(2, (int) frame.getArguments()[1]);
                int bci = CompilerDirectives.mergeExplodeKey(0);
                while (true) {
                    switch (bci) {
                        case 0 -> { // PUSH_ARG (or PUSH_CONST for the control case)
                            frame.setObject(0, constantOperand ? this : frame.getArguments()[0]);
                            bci = 1;
                        }
                        case 1 -> { // DUP
                            frame.copy(0, 1);
                            bci = 2;
                        }
                        case 2 -> { // IF_REF_EQ
                            boolean same = frame.getObject(0) == frame.getObject(1);
                            CompilerAsserts.partialEvaluationConstant(same);
                            if (!same) {
                                return false;
                            }
                            int remaining = iterationMarker(frame.getInt(2));
                            if (remaining < 0) {
                                return true;
                            }
                            frame.setInt(2, remaining);
                            bci = 0; // Re-enter before the push, not at the consumer.
                        }
                        default -> throw new AssertionError();
                    }
                }
            }
        };
        var target = (OptimizedCallTarget) root.getCallTarget();
        Object marker = new Object();
        Assert.assertEquals(true, target.call(marker, 0));
        Assert.assertEquals(true, target.call(marker, 4));
        StructuredGraph graph = partialEval(target, new Object[]{marker, 2});
        Assert.assertEquals("expected one copy of the stack consumer", 1, countInvokes(graph, "iterationMarker"));
        compile(target, graph);
        Assert.assertEquals(true, target.call(new Object(), 0));
        Assert.assertEquals(true, target.call(new Object(), 11));
        Assert.assertTrue(target.isValid());
    }

    private static int countInvokes(StructuredGraph graph, String methodName) {
        int count = 0;
        for (var invoke : graph.getInvokes()) {
            if (invoke.getTargetMethod().getName().equals(methodName)) {
                count++;
            }
        }
        return count;
    }

    @Test
    public void forwardRuntimeObjectToIdentityComparison() {
        RootNode root = frameRoot(2, frame -> {
            Object value = frame.getArguments()[0];
            Object replacement = frame.getArguments()[1];
            frame.setObject(0, value);
            frame.copy(0, 1);
            frame.setObject(0, replacement);
            Object copy = frame.getObject(1);
            // Only the identity comparison, not the argument, is a PE constant. A getter
            // eliminated later by escape analysis cannot satisfy this assertion during decode.
            CompilerAsserts.partialEvaluationConstant(copy == value);
            return copy == frame.getObject(0);
        });
        Object a = new Object();
        Object b = new Object();
        Assert.assertEquals(false, root.getCallTarget().call(a, b));
        Assert.assertEquals(true, root.getCallTarget().call(a, a));
        var target = compileHelper("dynamicIdentity", root, new Object[]{a, b});
        Assert.assertEquals(true, target.call(b, b));
        Assert.assertEquals(false, target.call(b, a));
        Assert.assertTrue(target.isValid());
    }

    @TruffleBoundary
    private static void inspectCaller(int mode, Object marker) {
        if (mode != 0) {
            Object observed = Truffle.getRuntime().iterateFrames(f -> {
                if (mode == 2) {
                    Assert.assertTrue("expected an installed guest frame", f.getCompilationTier() > 0);
                }
                var caller = f.getFrame(FrameAccess.READ_WRITE);
                caller.setInt(0, 41);
                return caller.getObject(1);
            });
            Assert.assertSame(marker, observed);
        }
    }

    private boolean inspectBeforePEA;

    @Override
    protected OptionValues getGraalOptions() {
        OptionValues options = super.getGraalOptions();
        return inspectBeforePEA ? new OptionValues(options, PhaseOptions.CompilationExcludePhases, "PartialEscape") : options;
    }

    @Test
    public void forwardingLeavesWritesForPEA() {
        RootNode root = frameRoot(2, frame -> {
            int argument = (int) frame.getArguments()[0];
            frame.setInt(0, 7);
            frame.setInt(1, argument);
            int selector = frame.getInt(0);
            CompilerAsserts.partialEvaluationConstant(selector);
            return selector + frame.getInt(1);
        });
        inspectBeforePEA = true;
        StructuredGraph before = partialEval(root, 19);
        Assert.assertEquals(1, before.getNodes(NewFrameNode.TYPE).count());
        Assert.assertEquals(2, before.getNodes().filter(VirtualFrameSetNode.class).count());
        inspectBeforePEA = false;
        StructuredGraph after = partialEval(root, 19);
        Assert.assertEquals(0, after.getNodes(NewFrameNode.TYPE).count());
        Assert.assertEquals(0, after.getNodes().filter(VirtualFrameSetNode.class).count());
    }

    @Test
    public void stackWalkAtTwoDifferentWrites() {
        RootNode root = frameRoot(2, frame -> {
            Object first = frame.getArguments()[0];
            Object second = frame.getArguments()[1];
            frame.setInt(0, 7);
            frame.setObject(1, first);
            inspectCaller((int) frame.getArguments()[2], first);
            frame.setObject(1, second);
            inspectCaller((int) frame.getArguments()[3], second);
            return frame.getInt(0);
        });
        var target = (OptimizedCallTarget) root.getCallTarget();
        Object a = new Object();
        Object b = new Object();
        for (int site = 0; site < 2; site++) {
            Assert.assertEquals(41, target.call(a, b, 1 - site, site));
            Assert.assertEquals(7, target.call(b, a, 0, 0));
            target.compile(true);
            target.waitForCompilation();
            Assert.assertTrue(target.isValid());
            Assert.assertEquals(41, target.call(b, a, site == 0 ? 2 : 0, site == 1 ? 2 : 0));
        }
    }

    @Test
    public void constantAcrossUnannotatedCall() {
        RootNode root = frameRoot(1, frame -> {
            Runnable action = (Runnable) frame.getArguments()[0];
            frame.setInt(0, 7);
            action.run();
            int value = frame.getInt(0);
            CompilerAsserts.partialEvaluationConstant(value);
            return value;
        });
        int[] count = {0};
        Runnable first = () -> count[0]++;
        Runnable second = () -> count[0] += 2;
        var target = (OptimizedCallTarget) root.getCallTarget();
        target.call(first);
        target.call(second);
        StructuredGraph graph = partialEval(target, new Object[]{first});
        Assert.assertTrue("expected a residual call", countInvokes(graph, "run") > 0);
        target.compile(true);
        target.waitForCompilation();
        int before = count[0];
        Assert.assertEquals(7, target.call(first));
        Assert.assertEquals(7, target.call(second));
        Assert.assertEquals(before + 3, count[0]);
        Assert.assertTrue(target.isValid());
    }

    @Test
    public void constantAcrossBoundaryAndStackWalk() {
        RootNode root = frameRoot(2, frame -> {
            int mode = (int) frame.getArguments()[0];
            Object marker = frame.getArguments()[1];
            frame.setInt(0, 7);
            frame.setObject(1, marker);
            inspectCaller(mode, marker);
            int selector = frame.getInt(0);
            CompilerAsserts.partialEvaluationConstant(selector);
            return selector;
        });
        Object marker = new Object();
        var target = (OptimizedCallTarget) root.getCallTarget();
        Assert.assertEquals(41, target.call(1, marker));
        Assert.assertEquals(7, target.call(0, marker));
        target.compile(true);
        target.waitForCompilation();
        Assert.assertTrue(target.isValid());
        Assert.assertEquals(7, target.call(0, marker));
        Assert.assertEquals(41, target.call(2, new Object()));
    }

    @Test
    public void typedReadAfterMixedTagMerge() {
        RootNode root = frameRoot(1, frame -> {
            int value = (int) frame.getArguments()[0];
            if (value < 0) {
                frame.setByte(0, (byte) value);
            } else {
                frame.setInt(0, value);
            }
            try {
                return frame.getInt(0);
            } catch (FrameSlotTypeException expected) {
                // Byte and Int both use an Int stack value. A failed tag check resumes here
                // in the interpreter, with the byte written before the read.
                Assert.assertTrue(CompilerDirectives.inInterpreter());
                return 1000 + frame.getByte(0);
            }
        });
        Assert.assertEquals(993, root.getCallTarget().call(-7));
        var target = compileHelper("mixedTags", root, new Object[]{17});
        Assert.assertEquals(41, target.call(41));
        Assert.assertTrue(target.isValid());
        Assert.assertEquals(981, target.call(-19));
        Assert.assertFalse(target.isValid());
    }

    @Test
    public void mergeDifferentRuntimeWrites() {
        RootNode root = frameRoot(1, frame -> {
            int a = (int) frame.getArguments()[0];
            int b = (int) frame.getArguments()[1];
            if (a < b) {
                frame.setInt(0, a + 1);
            } else {
                frame.setInt(0, b - 1);
            }
            return frame.getInt(0);
        });
        Assert.assertEquals(3, root.getCallTarget().call(2, 5));
        Assert.assertEquals(1, root.getCallTarget().call(5, 2));
        var target = compileHelper("dynamicMerge", root, new Object[]{2, 5});
        Assert.assertEquals(-12, target.call(-13, 4));
        Assert.assertEquals(-14, target.call(4, -13));
        Assert.assertEquals(99, target.call(100, 100));
        Assert.assertTrue(target.isValid());
    }

    @Test
    public void runtimeValuesAcrossLoopExit() {
        RootNode root = frameRoot(2, frame -> {
            int n = (int) frame.getArguments()[0];
            frame.setInt(0, (int) frame.getArguments()[1]);
            frame.setInt(1, (int) frame.getArguments()[2]);
            for (int i = 0; i < n; i++) {
                int sum = frame.getInt(0) + frame.getInt(1);
                frame.copy(1, 0);
                frame.setInt(1, sum);
            }
            return new int[]{frame.getInt(0), frame.getInt(1)};
        });
        root.getCallTarget().call(0, 1, 2);
        root.getCallTarget().call(3, 1, 2);
        var target = compileHelper("dynamicLoopExit", root, new Object[]{3, 1, 2});
        Assert.assertArrayEquals(new int[]{-7, 11}, (int[]) target.call(0, -7, 11));
        Assert.assertArrayEquals(new int[]{11, 4}, (int[]) target.call(1, -7, 11));
        Assert.assertArrayEquals(new int[]{19, 34}, (int[]) target.call(4, -7, 11));
        Assert.assertTrue(target.isValid());
    }

    @Test
    public void runtimeIndexMayAliasEitherKnownSlot() {
        RootNode root = frameRoot(2, frame -> {
            int index = (int) frame.getArguments()[0];
            int value = (int) frame.getArguments()[1];
            frame.setInt(0, value);
            frame.setInt(1, -value);
            int old = frame.getInt(index);
            frame.setInt(index, value + 1);
            return new int[]{old, frame.getInt(0), frame.getInt(1)};
        });
        Assert.assertArrayEquals(new int[]{5, 6, -5}, (int[]) root.getCallTarget().call(0, 5));
        Assert.assertArrayEquals(new int[]{-5, 5, 6}, (int[]) root.getCallTarget().call(1, 5));
        var target = compileHelper("indexAlias", root, new Object[]{1, 5});
        Assert.assertArrayEquals(new int[]{-17, -16, 17}, (int[]) target.call(0, -17));
        Assert.assertArrayEquals(new int[]{17, -17, -16}, (int[]) target.call(1, -17));
        // A dynamic index can materialize the backing arrays. After accessor speculation
        // fails, the recompiled target must support both aliases without another invalidation.
        if (!target.isValid()) {
            compileHelper("indexAliasAfterDeopt", root, new Object[]{0, -17});
        }
        Assert.assertArrayEquals(new int[]{31, 32, -31}, (int[]) target.call(0, 31));
        Assert.assertArrayEquals(new int[]{-31, 31, 32}, (int[]) target.call(1, 31));
        Assert.assertTrue(target.isValid());
    }

    @Test
    public void materializeAfterCompilationAndRecompile() {
        var root = new RootNode(null, indexedSlots(2)) {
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
        var root = new RootNode(null, indexedSlots(slots)) {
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
