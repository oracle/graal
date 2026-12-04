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
package com.oracle.svm.interpreter;

import com.oracle.svm.interpreter.metadata.InterpreterUnresolvedSignature;
import com.oracle.svm.shared.AlwaysInline;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.vm.ci.meta.JavaKind;

/**
 * Operand-stack overlay for threaded bytecode handlers. {@code top} is the first slot above
 * the materialized operands. Cached operands start there and occupy the following logical slots:
 *
 * <pre>{@code
 * State                  Logical slots    Valid fields (bottom to top)
 * STATE_TOS_NARROW             1          tosPrimitive0
 * STATE_TOS_NARROW_PAIR        2          tosPrimitive0, tosPrimitive1
 * STATE_TOS_WIDE               2          tosPrimitive0 (all long or double bits)
 * STATE_TOS_WIDE_PAIR          4          tosPrimitive0, tosPrimitive1 (all bits of each value)
 * }</pre>
 *
 * A second consecutive wide push caches both values. A third wide push or a narrow push
 * above wide operands flushes the cached wide values. Object and return-address pushes flush the cache.
 * References always reside in the frame. Profiling and debugging keep all operands materialized.
 */
final class CachedInterpreterOperandStack extends InterpreterOperandStack {
    static final int STATE_TOS_NARROW = 3;
    static final int STATE_TOS_NARROW_PAIR = 4;
    static final int STATE_TOS_WIDE = 5;
    static final int STATE_TOS_WIDE_PAIR = 6;

    private long tosPrimitive0;
    private long tosPrimitive1;

    @AlwaysInline("Expose the operand-stack overlay to escape analysis in interpreter entry")
    CachedInterpreterOperandStack(long top) {
        super(top);
    }

    /** Accepts the base execution modes and the cached states. */
    @Override
    @AlwaysInline("Keep state validation from materializing the operand stack")
    boolean isValidState(int candidateState) {
        return candidateState >= STATE_NORMAL && candidateState <= STATE_TOS_WIDE_PAIR;
    }

    @Override
    @AlwaysInline("Fold the verified top operand shape in each handler variant")
    void checkTopOperandKind(JavaKind kind) {
        // References live in the frame. Cached primitives constrain the width of the top operand.
        boolean compatible = switch (state) {
            case STATE_TOS_NARROW, STATE_TOS_NARROW_PAIR -> kind.isPrimitive() && !kind.needsTwoSlots();
            case STATE_TOS_WIDE, STATE_TOS_WIDE_PAIR -> kind.needsTwoSlots();
            default -> true;
        };
        if (!compatible) {
            GraalDirectives.unreachable();
        }
    }

    @Override
    @AlwaysInline("Fold the verified receiver shape before resolving the field")
    void checkInstanceFieldReceiver(boolean isStore) {
        // References live in the frame. A store can have one cached value above its receiver.
        if (state == STATE_TOS_NARROW_PAIR || state == STATE_TOS_WIDE_PAIR || (!isStore && (state == STATE_TOS_NARROW || state == STATE_TOS_WIDE))) {
            GraalDirectives.unreachable();
        }
    }

    /**
     * Returns the frame stack top after cached operands have been flushed.
     */
    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    long topForFrameStackOperation() {
        assert state < STATE_TOS_NARROW;
        return super.topForFrameStackOperation();
    }

    /** Writes cached operands to the frame before direct frame access or a call. */
    @Override
    @AlwaysInline("Flush cached primitives to the frame")
    void flushCache(InterpreterFrame frame) {
        materialize(frame);
    }

    /** Removes dependencies on inactive cache fields before passing state to the next handler. */
    @Override
    @AlwaysInline("Kill unused cached dependencies before handler dispatch")
    void beforeDispatch() {
        killUnusedFields();
    }

    /**
     * Writes cached slots to the frame and advances {@code top} past them, preserving the logical
     * operand stack. Resets the cache state to {@link #STATE_NORMAL} and discards both cached values.
     * Profiling and debugging modes already use the frame directly and retain their state.
     */
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void materialize(InterpreterFrame frame) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                frame.setPrimitive(top, 0, tosPrimitive0);
                top++;
                state = STATE_NORMAL;
            }
            case STATE_TOS_NARROW_PAIR -> {
                frame.setPrimitive(top, 0, tosPrimitive0);
                frame.setPrimitive(top, 1, tosPrimitive1);
                top += 2;
                state = STATE_NORMAL;
            }
            case STATE_TOS_WIDE_PAIR -> {
                super.pushLong(frame, tosPrimitive0);
                super.pushLong(frame, tosPrimitive1);
                state = STATE_NORMAL;
            }
            case STATE_TOS_WIDE -> {
                super.pushLong(frame, tosPrimitive0);
                state = STATE_NORMAL;
            }
            default -> {
            }
        }
        killUnusedFields();
    }

    /**
     * Replaces unused cache fields with unconstrained values to remove dependencies on their previous
     * contents. This lets the compiler leave their handler return registers unchanged, avoiding moves
     * to preserve stale values or initialize unused registers. These values must not be observed.
     */
    @AlwaysInline("Kill dependencies on unused cached primitive values")
    void killUnusedFields() {
        switch (state) {
            case STATE_TOS_NARROW, STATE_TOS_WIDE -> tosPrimitive1 = GraalDirectives.unconstrainedValue();
            case STATE_TOS_NARROW_PAIR, STATE_TOS_WIDE_PAIR -> {
            }
            default -> {
                tosPrimitive0 = GraalDirectives.unconstrainedValue();
                tosPrimitive1 = GraalDirectives.unconstrainedValue();
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void pushInt(InterpreterFrame frame, int value) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                tosPrimitive1 = value;
                state = STATE_TOS_NARROW_PAIR;
            }
            case STATE_TOS_NARROW_PAIR -> {
                frame.setPrimitive(top, 0, tosPrimitive0);
                tosPrimitive0 = tosPrimitive1;
                tosPrimitive1 = value;
                top++;
            }
            case STATE_TOS_WIDE, STATE_TOS_WIDE_PAIR -> {
                // With no mixed cache state, pushing an int shift count spills the long and the shift reloads it.
                materialize(frame);
                tosPrimitive0 = value;
                state = STATE_TOS_NARROW;
            }
            case STATE_PROFILING, STATE_DEBUGGING -> super.pushInt(frame, value);
            default -> {
                tosPrimitive0 = value;
                state = STATE_TOS_NARROW;
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void pushLong(InterpreterFrame frame, long value) {
        if (state == STATE_PROFILING || state == STATE_DEBUGGING) {
            super.pushLong(frame, value);
        } else if (state == STATE_TOS_WIDE) {
            tosPrimitive1 = value;
            state = STATE_TOS_WIDE_PAIR;
        } else {
            materialize(frame);
            tosPrimitive0 = value;
            state = STATE_TOS_WIDE;
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void pushObject(InterpreterFrame frame, Object value) {
        materialize(frame);
        super.pushObject(frame, value);
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void pushReturnAddress(InterpreterFrame frame, int targetBCI) {
        materialize(frame);
        super.pushReturnAddress(frame, targetBCI);
    }

    /**
     * Pops arguments from right to left, consuming cached slots before entering the frame-only loop.
     * Materializes any cached operands below the arguments and preserves profiling or debugging mode.
     */
    @Override
    @AlwaysInline("Keep the materialized state constant in the argument loop")
    void popArguments(InterpreterFrame frame, byte[] argumentKinds, Object[] arguments, long initialArgumentIndex, boolean hasStackReceiver) {
        // A stack receiver is a materialized reference below all cached primitive arguments.
        int firstParameter = hasStackReceiver ? 1 : 0;
        long argumentIndex = initialArgumentIndex;
        if (state == STATE_TOS_NARROW_PAIR || state == STATE_TOS_WIDE_PAIR) {
            if (!hasStackReceiver && argumentIndex < 0) {
                materialize(frame);
                return;
            }
            // Keep later decrements based on the index, not the original allocation length.
            argumentIndex = GraalDirectives.opaque(argumentIndex);
            popArgument(frame, argumentKinds, arguments, argumentIndex);
            argumentIndex--;
            assert state == STATE_TOS_NARROW || state == STATE_TOS_WIDE;
        }
        if (state == STATE_TOS_NARROW || state == STATE_TOS_WIDE) {
            if (!hasStackReceiver && argumentIndex < 0) {
                materialize(frame);
                return;
            }
            popArgument(frame, argumentKinds, arguments, argumentIndex);
            argumentIndex--;
            assert state == STATE_NORMAL;
        }
        killUnusedFields();
        assert state == STATE_NORMAL || state == STATE_PROFILING || state == STATE_DEBUGGING;
        // Restore the entry mode before each pop so the compiler sees a fixed, non-cached state
        // inside the loop rather than merging cache-state transitions across iterations.
        int invocationState = state;
        for (; GraalDirectives.injectBranchProbability(0.5, argumentIndex >= firstParameter); argumentIndex--) {
            state = invocationState;
            popArgument(frame, argumentKinds, arguments, argumentIndex);
        }
    }

    /**
     * Collects arguments from an already materialized stack, using the supplied appendix as the last
     * argument. Keeps the entry mode constant across pops so the loop does not merge cached states.
     */
    @Override
    @AlwaysInline("Keep materialized invocation argument stack transitions together")
    void popArgumentsWithAppendix(InterpreterFrame frame, boolean hasReceiver, InterpreterUnresolvedSignature signature, Object[] arguments, Object appendix) {
        assert state == STATE_NORMAL || state == STATE_PROFILING || state == STATE_DEBUGGING;
        int invocationState = state;
        int argumentCount = signature.getParameterCount(false);
        int receiverCount = hasReceiver ? 1 : 0;

        int lastStackArgument = argumentCount - 1;
        assert signature.getParameterKind(lastStackArgument) == JavaKind.Object;
        arguments[lastStackArgument + receiverCount] = appendix;
        lastStackArgument--;
        for (int index = lastStackArgument; index >= 0; index--) {
            // Keep the entry mode constant across virtual pops in the loop.
            setState(invocationState);
            arguments[index + receiverCount] = popKind(frame, signature.getParameterKind(index));
        }
        if (hasReceiver) {
            arguments[0] = popObject(frame);
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    int popInt(InterpreterFrame frame) {
        if (state == STATE_TOS_WIDE || state == STATE_TOS_WIDE_PAIR) {
            GraalDirectives.unreachable();
        }
        switch (state) {
            case STATE_TOS_NARROW -> {
                state = STATE_NORMAL;
                return (int) tosPrimitive0;
            }
            case STATE_TOS_NARROW_PAIR -> {
                state = STATE_TOS_NARROW;
                return (int) tosPrimitive1;
            }
            default -> {
                int value = (int) frame.getPrimitive(top, -1);
                top--;
                return value;
            }
        }
    }

    /**
     * Peels cached ints before entering the frame-only loop, avoiding cache-state transitions in the
     * loop. Materializes any cached operands below the requested ints before returning.
     */
    @Override
    @AlwaysInline("Keep the cache state constant in the bulk int loop")
    void popInts(InterpreterFrame frame, int[] values) {
        int index = values.length - 1;
        if (state == STATE_TOS_NARROW_PAIR) {
            if (index < 0) {
                materialize(frame);
                return;
            }
            values[index] = popInt(frame);
            index--;
            assert state == STATE_TOS_NARROW;
        }
        if (state == STATE_TOS_NARROW) {
            if (index < 0) {
                materialize(frame);
                return;
            }
            values[index] = popInt(frame);
            index--;
            assert state == STATE_NORMAL;
        }
        if (state == STATE_TOS_WIDE || state == STATE_TOS_WIDE_PAIR) {
            assert index < 0;
            materialize(frame);
            return;
        }
        killUnusedFields();
        assert state == STATE_NORMAL || state == STATE_PROFILING || state == STATE_DEBUGGING;
        // Restore the entry mode on each iteration to keep the state fixed inside the loop.
        int invocationState = state;
        for (; index >= 0; index--) {
            state = invocationState;
            values[index] = super.popInt(frame);
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    long popLong(InterpreterFrame frame) {
        if (state == STATE_TOS_WIDE_PAIR) {
            state = STATE_TOS_WIDE;
            return tosPrimitive1;
        }
        if (state == STATE_TOS_WIDE) {
            state = STATE_NORMAL;
            return tosPrimitive0;
        }
        if (state == STATE_TOS_NARROW || state == STATE_TOS_NARROW_PAIR) {
            GraalDirectives.unreachable();
        }
        return super.popLong(frame);
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    Object popObject(InterpreterFrame frame) {
        if (state >= STATE_TOS_NARROW) {
            // Objects are never cached, so verified bytecode cannot enter this variant.
            GraalDirectives.unreachable();
        }
        return super.popObject(frame);
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void pop1(InterpreterFrame frame, boolean clear) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                state = STATE_NORMAL;
            }
            case STATE_TOS_NARROW_PAIR -> {
                state = STATE_TOS_NARROW;
            }
            case STATE_TOS_WIDE, STATE_TOS_WIDE_PAIR -> GraalDirectives.unreachable();
            default -> {
                if (clear) {
                    frame.setReference(top, -1, null);
                }
                top--;
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void pop2(InterpreterFrame frame, boolean clear) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                if (clear) {
                    frame.setReference(top, -1, null);
                }
                top--;
                state = STATE_NORMAL;
            }
            case STATE_TOS_WIDE_PAIR -> state = STATE_TOS_WIDE;
            case STATE_TOS_NARROW_PAIR, STATE_TOS_WIDE -> {
                state = STATE_NORMAL;
            }
            default -> {
                if (clear) {
                    frame.setReference(top, -1, null);
                    frame.setReference(top, -2, null);
                }
                top -= 2;
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    int peekInt(InterpreterFrame frame, long initialOffset) {
        if (state == STATE_TOS_NARROW_PAIR) {
            if (initialOffset == -1) {
                return (int) tosPrimitive1;
            }
            if (initialOffset == -2) {
                return (int) tosPrimitive0;
            }
        }
        if (state == STATE_TOS_NARROW && initialOffset == -1) {
            return (int) tosPrimitive0;
        }
        long offset = initialOffset + cachedSlotCount();
        if (offset >= 0) {
            GraalDirectives.unreachable();
        }
        return (int) frame.getPrimitive(top, offset);
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    long peekLong(InterpreterFrame frame, long initialOffset) {
        if (state == STATE_TOS_WIDE_PAIR) {
            if (initialOffset == -1) {
                return tosPrimitive1;
            }
            if (initialOffset == -3) {
                return tosPrimitive0;
            }
        }
        if (state == STATE_TOS_WIDE && initialOffset == -1) {
            return tosPrimitive0;
        }
        long offset = initialOffset + cachedSlotCount();
        if (offset >= 0) {
            GraalDirectives.unreachable();
        }
        return super.peekLong(frame, offset);
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    Object peekObject(InterpreterFrame frame, long initialOffset) {
        long offset = initialOffset + cachedSlotCount();
        if (offset >= 0) {
            GraalDirectives.unreachable();
        }
        return frame.getReference(top, offset);
    }

    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    private int cachedSlotCount() {
        return switch (state) {
            case STATE_TOS_NARROW -> 1;
            case STATE_TOS_NARROW_PAIR, STATE_TOS_WIDE -> 2;
            case STATE_TOS_WIDE_PAIR -> 4;
            default -> 0;
        };
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void dup1(InterpreterFrame frame) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                tosPrimitive1 = tosPrimitive0;
                state = STATE_TOS_NARROW_PAIR;
            }
            case STATE_TOS_NARROW_PAIR -> {
                frame.setPrimitive(top, 0, tosPrimitive0);
                tosPrimitive0 = tosPrimitive1;
                top++;
            }
            case STATE_TOS_WIDE, STATE_TOS_WIDE_PAIR -> GraalDirectives.unreachable();
            default -> {
                copySlot(frame, -1, 0);
                top++;
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void dupx1(InterpreterFrame frame) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                copySlot(frame, -1, 0);
                overwriteSlot(frame, -1, tosPrimitive0);
                top++;
            }
            case STATE_TOS_NARROW_PAIR -> {
                frame.setPrimitive(top, 0, tosPrimitive1);
                top++;
            }
            case STATE_TOS_WIDE, STATE_TOS_WIDE_PAIR -> GraalDirectives.unreachable();
            default -> {
                super.dupx1(frame);
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void dupx2(InterpreterFrame frame) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                copySlot(frame, -1, 0);
                copySlot(frame, -2, -1);
                overwriteSlot(frame, -2, tosPrimitive0);
                top++;
            }
            case STATE_TOS_NARROW_PAIR -> {
                copySlot(frame, -1, 0);
                overwriteSlot(frame, -1, tosPrimitive1);
                top++;
            }
            case STATE_TOS_WIDE, STATE_TOS_WIDE_PAIR -> GraalDirectives.unreachable();
            default -> {
                super.dupx2(frame);
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void dup2(InterpreterFrame frame) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                frame.setPrimitive(top, 0, tosPrimitive0);
                copySlot(frame, -1, 1);
                top += 2;
            }
            case STATE_TOS_NARROW_PAIR -> {
                frame.setPrimitive(top, 0, tosPrimitive0);
                frame.setPrimitive(top, 1, tosPrimitive1);
                top += 2;
            }
            case STATE_TOS_WIDE -> pushLong(frame, tosPrimitive0);
            case STATE_TOS_WIDE_PAIR -> {
                super.pushLong(frame, tosPrimitive0);
                tosPrimitive0 = tosPrimitive1;
            }
            default -> {
                super.dup2(frame);
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void dup2x1(InterpreterFrame frame) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                copySlot(frame, -1, 1);
                copySlot(frame, -2, 0);
                copySlot(frame, -1, -2);
                overwriteSlot(frame, -1, tosPrimitive0);
                top += 2;
            }
            case STATE_TOS_NARROW_PAIR -> {
                copySlot(frame, -1, 1);
                overwriteSlot(frame, -1, tosPrimitive0);
                overwriteSlot(frame, 0, tosPrimitive1);
                top += 2;
            }
            case STATE_TOS_WIDE_PAIR -> GraalDirectives.unreachable();
            case STATE_TOS_WIDE -> {
                copySlot(frame, -1, 1);
                frame.setReference(top, -1, null);
                frame.setStackLong(top - 1, tosPrimitive0);
                top += 2;
            }
            default -> {
                super.dup2x1(frame);
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void dup2x2(InterpreterFrame frame) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                copySlot(frame, -1, 1);
                copySlot(frame, -2, 0);
                copySlot(frame, -3, -1);
                copySlot(frame, 1, -3);
                overwriteSlot(frame, -2, tosPrimitive0);
                top += 2;
            }
            case STATE_TOS_NARROW_PAIR -> {
                copySlot(frame, -1, 1);
                copySlot(frame, -2, 0);
                overwriteSlot(frame, -2, tosPrimitive0);
                overwriteSlot(frame, -1, tosPrimitive1);
                top += 2;
            }
            case STATE_TOS_WIDE -> {
                copySlot(frame, -2, 0);
                copySlot(frame, -1, 1);
                frame.setReference(top, -2, null);
                frame.setReference(top, -1, null);
                frame.setStackLong(top - 2, tosPrimitive0);
                top += 2;
            }
            case STATE_TOS_WIDE_PAIR -> {
                // Inserting the duplicate below the cached pair leaves both registers in place.
                super.pushLong(frame, tosPrimitive1);
            }
            default -> {
                super.dup2x2(frame);
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void swap(InterpreterFrame frame) {
        switch (state) {
            case STATE_TOS_NARROW -> {
                copySlot(frame, -1, 0);
                overwriteSlot(frame, -1, tosPrimitive0);
                top++;
                state = STATE_NORMAL;
            }
            case STATE_TOS_NARROW_PAIR -> {
                long value = tosPrimitive0;
                tosPrimitive0 = tosPrimitive1;
                tosPrimitive1 = value;
            }
            case STATE_TOS_WIDE, STATE_TOS_WIDE_PAIR -> GraalDirectives.unreachable();
            default -> {
                super.swap(frame);
            }
        }
    }

    @Override
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    void clearOperandStack(InterpreterFrame frame) {
        tosPrimitive0 = 0;
        tosPrimitive1 = 0;
        if (state >= STATE_TOS_NARROW) {
            state = STATE_NORMAL;
        }
        super.clearOperandStack(frame);
    }

    /**
     * Copies both the primitive and reference parts of a frame slot. Offsets are relative to
     * {@code top}, excluding cached slots; neither the stack top nor the cache is changed.
     */
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    private void copySlot(InterpreterFrame frame, long srcOffset, long dstOffset) {
        frame.setPrimitive(top, dstOffset, frame.getPrimitive(top, srcOffset));
        frame.setReference(top, dstOffset, frame.getReference(top, srcOffset));
    }

    /**
     * Replaces a frame slot with a primitive value, clearing any reference previously held there.
     * The offset is relative to {@code top}, excluding cached slots; the top and cache are unchanged.
     */
    @AlwaysInline("Keep InterpreterOperandStack virtual-expanded")
    private void overwriteSlot(InterpreterFrame frame, long offset, long value) {
        frame.setReference(top, offset, null);
        frame.setPrimitive(top, offset, value);
    }
}
