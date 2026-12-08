/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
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

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import org.graalvm.word.Pointer;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.code.FrameInfoQueryResult.ValueInfo;
import com.oracle.svm.core.heap.ReferenceAccess;
import com.oracle.svm.core.interpreter.InterpreterFrameSourceInfo;
import com.oracle.svm.interpreter.metadata.InterpreterConstantPool;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.profile.MethodProfile;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.DisallowLayered;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.internal.misc.Unsafe;

/** Heap-backed execution state and JVM slots for one interpreted activation. */
final class HeapInterpreterFrame extends InterpreterFrame {
    private static final Unsafe UNSAFE = Unsafe.getUnsafe();

    @SingletonTraits(access = AllAccess.class, layeredCallbacks = NoLayeredCallbacks.class, other = DisallowLayered.class)
    static final class Access implements InterpreterFrameAccess {
        @Override
        @AlwaysInline("Select heap frame storage at interpreter entry")
        public InterpreterFrame create(InterpreterResolvedJavaMethod method, Object[] arguments) {
            return new HeapInterpreterFrame(method, arguments);
        }

        @Override
        @AlwaysInline("Prove the heap layout selected by handler expansion")
        public HeapInterpreterFrame castForExecution(InterpreterFrame frame) {
            return (HeapInterpreterFrame) frame;
        }

        @Override
        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        public InterpreterFrame readFrame(Pointer sp, ValueInfo valueInfo) {
            Word address = ((Word) sp).add(Word.signed(valueInfo.getData()));
            return (InterpreterFrame) ReferenceAccess.singleton().readObjectAt(address, valueInfo.isCompressedReference());
        }
    }

    private final InterpreterResolvedJavaMethod method;
    private final Object[] cachedEntries;
    /** Profile selected for this activation, or {@code null} when profiling is disabled. */
    private MethodProfile methodProfile;
    private final Object[] arguments;
    private DebugState debugState;
    private Object[] locks = EMPTY;
    private short lockCount;
    /** Compilation policy and stack-walking visibility for this activation. */
    private byte flags;
    private InterpreterFrameSourceInfo syntheticStackTraceCallerInfo;

    private final long[] primitives;
    private final Object[] references;

    HeapInterpreterFrame(InterpreterResolvedJavaMethod method, Object[] arguments) {
        this.method = method;
        InterpreterConstantPool constantPool = method.getConstantPool();
        this.cachedEntries = constantPool == null ? null : constantPool.rawCachedEntries();
        this.arguments = arguments;
        // Rethrow deoptimization needs an exception slot even when the bytecode stack is empty.
        int slotCount = method.getMaxLocals() + Math.max(method.getMaxStackSize(), 1);
        primitives = new long[slotCount];
        references = new Object[slotCount];
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public InterpreterResolvedJavaMethod getMethod() {
        return method;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    Object[] getCachedEntries() {
        return cachedEntries;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    MethodProfile getMethodProfile() {
        return methodProfile;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void setMethodProfile(MethodProfile value) {
        this.methodProfile = value;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    Object[] getArguments() {
        return arguments;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    DebugState getDebugState() {
        return debugState;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void setDebugState(DebugState value) {
        this.debugState = value;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    Object[] getLocks() {
        return locks;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void setLockArray(Object[] value) {
        this.locks = value;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    short getLockCount() {
        return lockCount;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void setLockCount(short value) {
        this.lockCount = value;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    byte getFlags() {
        return flags;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void setFlags(byte value) {
        this.flags = value;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    InterpreterFrameSourceInfo getStackTraceCallerInfo() {
        return syntheticStackTraceCallerInfo;
    }

    @Override
    @AlwaysInline("Keep concrete frame state access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setStackTraceCallerInfo(InterpreterFrameSourceInfo value) {
        this.syntheticStackTraceCallerInfo = value;
    }

    // Heap locals and operands share the same arrays and slot addressing.
    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    long getLocalPrimitive(long localSlot) {
        return getStackPrimitive(localSlot, 0);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void setLocalPrimitive(long localSlot, long value) {
        setStackPrimitive(localSlot, 0, value);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    Object getLocalReference(long localSlot) {
        return getStackReference(localSlot, 0);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void setLocalReference(long localSlot, Object value) {
        setStackReference(localSlot, 0, value);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    long getStackPrimitive(long slot, long constantOffset) {
        return UNSAFE.getLong(primitives, Unsafe.ARRAY_LONG_BASE_OFFSET + (constantOffset * Unsafe.ARRAY_LONG_INDEX_SCALE) + (slot * Unsafe.ARRAY_LONG_INDEX_SCALE));
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void setStackPrimitive(long slot, long constantOffset, long value) {
        UNSAFE.putLong(primitives, Unsafe.ARRAY_LONG_BASE_OFFSET + (constantOffset * Unsafe.ARRAY_LONG_INDEX_SCALE) + (slot * Unsafe.ARRAY_LONG_INDEX_SCALE), value);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    Object getStackReference(long slot, long constantOffset) {
        return UNSAFE.getReference(references, Unsafe.ARRAY_OBJECT_BASE_OFFSET + (constantOffset * Unsafe.ARRAY_OBJECT_INDEX_SCALE) + (slot * Unsafe.ARRAY_OBJECT_INDEX_SCALE));
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void setStackReference(long slot, long constantOffset, Object value) {
        UNSAFE.putReference(references, Unsafe.ARRAY_OBJECT_BASE_OFFSET + (constantOffset * Unsafe.ARRAY_OBJECT_INDEX_SCALE) + (slot * Unsafe.ARRAY_OBJECT_INDEX_SCALE), value);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void incrementLocalInt(long localSlot, int increment) {
        /*
         * IINC operates on a 32-bit int. Access the low 32 bits of the long-backed primitive slot
         * directly, accounting for their target-dependent position within the slot. The folded
         * offset avoids loading and storing the unused upper half.
         */
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + (localSlot * Unsafe.ARRAY_LONG_INDEX_SCALE) + intOffsetWithinLong();
        UNSAFE.putInt(primitives, offset, UNSAFE.getInt(primitives, offset) + increment);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public long getLocalLong(long slot) {
        return getLocalPrimitive(slot);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setLocalLong(long slot, long value) {
        setLocalPrimitive(slot, value);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    long getStackLong(long slot) {
        return getStackPrimitive(slot, 1);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setStackLong(long slot, long value) {
        setStackPrimitive(slot, 1, value);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void copySlot(long top, long sourceOffset, long destinationOffset) {
        long primitive = getStackPrimitive(top, sourceOffset);
        setStackPrimitive(top, destinationOffset, primitive);
        Object reference = getStackReference(top, sourceOffset);
        setStackReference(top, destinationOffset, reference);
    }

    @Override
    @AlwaysInline("Keep concrete heap slot access in bytecode handlers")
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void swapSlots(long top) {
        long primitive = getStackPrimitive(top, -1);
        setStackPrimitive(top, -1, getStackPrimitive(top, -2));
        setStackPrimitive(top, -2, primitive);
        Object reference = getStackReference(top, -1);
        setStackReference(top, -1, getStackReference(top, -2));
        setStackReference(top, -2, reference);
    }

    @Fold
    static int intOffsetWithinLong() {
        return isBigEndian() ? Long.BYTES - Integer.BYTES : 0;
    }
}
