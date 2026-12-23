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

import static com.oracle.svm.espresso.classfile.ConstantPool.CONSTANT_Double;
import static com.oracle.svm.espresso.classfile.ConstantPool.CONSTANT_Float;
import static com.oracle.svm.espresso.classfile.ConstantPool.CONSTANT_Integer;
import static com.oracle.svm.espresso.classfile.ConstantPool.CONSTANT_Long;
import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;
import static jdk.graal.compiler.api.directives.GraalDirectives.uncheckedCast;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.nio.ByteOrder;
import java.util.Arrays;

import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.interpreter.InterpreterFrameSourceInfo;
import com.oracle.svm.core.monitor.MonitorSupport;
import com.oracle.svm.espresso.classfile.ConstantPool;
import com.oracle.svm.espresso.classfile.descriptors.Symbol;
import com.oracle.svm.espresso.classfile.descriptors.Type;
import com.oracle.svm.guest.staging.jdk.InternalVMMethod;
import com.oracle.svm.interpreter.debug.DebuggerEvents;
import com.oracle.svm.interpreter.debug.EventKind;
import com.oracle.svm.interpreter.debug.SteppingControl;
import com.oracle.svm.interpreter.metadata.InterpreterConstantPool;
import com.oracle.svm.interpreter.metadata.InterpreterConstantPool.LinkedInvoke;
import com.oracle.svm.interpreter.metadata.InterpreterConstantPoolPrimitiveEntry;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType;
import com.oracle.svm.interpreter.metadata.InterpreterUnresolvedSignature;
import com.oracle.svm.interpreter.metadata.profile.MethodProfile;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.internal.misc.Unsafe;
import jdk.vm.ci.code.BytecodeFrame;
import jdk.vm.ci.meta.JavaKind;

/// Representation-independent operations and shared JVM semantics for one interpreted activation.
///
/// Concrete subclasses own execution state and slot storage together. Shared helpers access that
/// state through representation operations. Typed accessors require slots within the bounds
/// established by verified method metadata because raw accesses do not perform bounds checks.
@InternalVMMethod
public abstract class InterpreterFrame {
    private static final Unsafe UNSAFE = Unsafe.getUnsafe();

    /** The concrete storage type whose arrays the compiled OSR entry reads by field offset. */
    public static final Class<? extends InterpreterFrame> OSR_STORAGE_TYPE = HeapInterpreterFrame.class;

    // region Execution flag constants

    private static final int FORCE_STAY_IN_INTERPRETER = 1;
    private static final int USE_OSR = 1 << 1;
    private static final int TRANSFERRED_TO_OSR = 1 << 2;

    // endregion Execution flag constants

    static final Object[] EMPTY = new Object[0];

    // region Representation state

    /** Returns the method whose activation this frame represents. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public abstract InterpreterResolvedJavaMethod getMethod();

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract Object[] getCachedEntries();

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract MethodProfile getMethodProfile();

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void setMethodProfile(MethodProfile value);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract Object[] getArguments();

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract DebugState getDebugState();

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void setDebugState(DebugState value);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract Object[] getLocks();

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void setLockArray(Object[] value);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract short getLockCount();

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void setLockCount(short value);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract byte getFlags();

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void setFlags(byte value);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract InterpreterFrameSourceInfo getStackTraceCallerInfo();

    /**
     * Sets the synthetic outer caller chain used when stack walking a deopt-resumed interpreter
     * frame.
     *
     * @param callerInfo virtual caller frames peeled out of the compiled inlining stack, or
     *            {@code null} to clear the synthetic caller chain
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public abstract void setStackTraceCallerInfo(InterpreterFrameSourceInfo callerInfo);

    // endregion Representation state

    // region Frame lifecycle and arguments

    /**
     * Creates a managed frame for reconstruction before execution resumes.
     *
     * @param method the interpreted method
     * @param arguments the method arguments
     * @return the new interpreter frame
     */
    public static InterpreterFrame create(InterpreterResolvedJavaMethod method, Object... arguments) {
        return InterpreterFrameAccess.singleton().create(method, arguments);
    }

    /** Creates storage for ordinary execution, independently of reconstruction storage. */
    @AlwaysInline("Select the concrete frame representation at interpreter entry")
    static InterpreterFrame createForExecution(InterpreterResolvedJavaMethod method, Object[] arguments) {
        return InterpreterFrameAccess.singleton().createForExecution(method, arguments);
    }

    /** Establishes the concrete layout required by the selected handler expansion configuration. */
    @AlwaysInline("Prove the selected frame layout before handler expansion")
    static InterpreterFrame castForExecution(InterpreterFrame frame) {
        return InterpreterFrameAccess.singleton().castForExecution(frame);
    }

    /** Resumes completed reconstruction state; representations may convert storage here. */
    Object resume(int startBCI, int startTop) {
        return Interpreter.executeResumed(this, startBCI, startTop);
    }

    /** Transfers activation state established while reconstructing a frame. */
    void copyResumeStateTo(InterpreterFrame target) {
        target.setLockArray(getLocks());
        target.setLockCount(getLockCount());
        target.setStackTraceCallerInfo(getStackTraceCallerInfo());
        target.setFlags(getFlags());
    }

    /** Releases execution storage after method exit, including exceptional exit. */
    @AlwaysInline("Release representation storage at its owning entry boundary")
    void release() {
    }

    /** Marks the activation as executing inside its physical interpreter root. */
    @AlwaysInline("Keep frame activation in the physical interpreter root")
    void enter() {
    }

    /** Marks the activation as outside its physical interpreter root. */
    @AlwaysInline("Keep frame retirement next to the physical interpreter root")
    void leave() {
    }

    /**
     * Initializes the local slots from this frame's invocation arguments.
     */
    public void initializeLocals() {
        InterpreterResolvedJavaMethod method = getMethod();
        boolean hasReceiver = !method.isStatic();
        int receiverSlot = hasReceiver ? 1 : 0;
        int curSlot = 0;
        if (hasReceiver) {
            Object receiver = uncheckedArgumentAt(0);
            InterpreterUtil.assertion(receiver != null, "null receiver in init arguments !");
            initializeLocalObject(curSlot, receiver);
            curSlot += JavaKind.Object.getSlotCount();
        }

        InterpreterUnresolvedSignature methodSignature = method.getSignature();
        for (int i = 0; i < methodSignature.getParameterCount(false); ++i) {
            JavaKind argType = methodSignature.getParameterKind(i);
            Object argument = uncheckedArgumentAt(i + receiverSlot);
            // @formatter:off
            switch (argType) {
                case Boolean: setLocalInt(curSlot, ((boolean) argument) ? 1 : 0);    break;
                case Byte:    setLocalInt(curSlot, (byte) argument);                 break;
                case Short:   setLocalInt(curSlot, (short) argument);                break;
                case Char:    setLocalInt(curSlot, (char) argument);                 break;
                case Int:     setLocalInt(curSlot, (int) argument);                  break;
                case Float:   setLocalFloat(curSlot, (float) argument);              break;
                case Long:    setLocalLong(curSlot, (long) argument);     ++curSlot; break;
                case Double:  setLocalDouble(curSlot, (double) argument); ++curSlot; break;
                case Object:  initializeLocalObject(curSlot, argument);              break;
                default:
                    throw VMError.shouldNotReachHereAtRuntime();
            }
            // @formatter:on
            ++curSlot;
        }
        finishInitialization();
    }

    /** Initializes a reference argument together with representation-specific publication. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    @AlwaysInline("Initialize incoming references and their ownership together")
    void initializeLocalObject(int slot, Object value) {
        setLocalObject(slot, value);
    }

    /** Completes initialization after all invocation arguments are available. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    @AlwaysInline("Complete frame initialization without a call boundary")
    void finishInitialization() {
    }

    /** Completes a call or exception transition after the successor operand stack is installed. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    @AlwaysInline("Complete frame ownership transitions inside bytecode handlers")
    void finishInvocation(@SuppressWarnings("unused") long nextBCI) {
    }

    Object uncheckedArgumentAt(long index) {
        return UNSAFE.getReference(getArguments(), Unsafe.ARRAY_OBJECT_BASE_OFFSET + (index * Unsafe.ARRAY_OBJECT_INDEX_SCALE));
    }

    /**
     * Installs compilation and debugger state when interpretation starts, preserving the independent
     * stack-walking flags.
     */
    void installState(MethodProfile newMethodProfile, boolean newForceStayInInterpreter, boolean newUseOSR, int debuggerEventFlags, int indent) {
        setMethodProfile(newMethodProfile);
        setFlags((byte) ((getFlags() & ~(FORCE_STAY_IN_INTERPRETER | USE_OSR)) |
                        (newForceStayInInterpreter ? FORCE_STAY_IN_INTERPRETER : 0) | (newUseOSR ? USE_OSR : 0)));
        if (Interpreter.Root.debuggerEventsSupported() || InterpreterOptions.InterpreterTraceSupport.getValue()) {
            setDebugState(new DebugState(debuggerEventFlags, indent));
        }
    }

    // endregion Frame lifecycle and arguments

    // region Compilation state accessors

    /** Returns whether calls from this activation must request interpreter execution. */
    boolean forceStayInInterpreter() {
        return (getFlags() & FORCE_STAY_IN_INTERPRETER) != 0;
    }

    /**
     * Whether this activation may profile backedges and attempt Ristretto OSR. This combines the
     * immutable startup configuration with activation-specific profiling and execution state.
     */
    boolean useOSR() {
        return (getFlags() & USE_OSR) != 0;
    }

    // endregion Compilation state accessors

    // region Debugger state

    /** Holds debugger and tracing state installed when interpretation starts. */
    static final class DebugState {
        private SteppingControl steppingControl;
        private boolean stepEventDisabled;
        int debuggerEventFlags;
        int opcode;
        final int indent;
        /**
         * BCI reported while delivering a debugger event. Threaded dispatch delivers the event
         * while the enclosing bytecode handler still carries the preceding BCI, so stack walking
         * uses this value as a temporary override. The value is
         * {@link BytecodeFrame#UNKNOWN_BCI} outside the event callback.
         */
        private int debuggerEventBCI;

        DebugState(int debuggerEventFlags, int indent) {
            this.debuggerEventFlags = debuggerEventFlags;
            this.indent = indent;
            this.opcode = -1;
            this.debuggerEventBCI = BytecodeFrame.UNKNOWN_BCI;
        }

        void publishDebuggerEventBCI(int bci) {
            assert debuggerEventBCI == BytecodeFrame.UNKNOWN_BCI;
            debuggerEventBCI = bci;
        }

        void clearDebuggerEventBCI() {
            debuggerEventBCI = BytecodeFrame.UNKNOWN_BCI;
        }

        @NeverInline("Keep debugger stepping setup out of bytecode-handler stubs")
        boolean beforeInvoke() {
            steppingControl = null;
            stepEventDisabled = false;

            boolean preferStayInInterpreter = false;
            Thread currentThread = Thread.currentThread();
            if (DebuggerEvents.singleton().isEventEnabled(currentThread, EventKind.SINGLE_STEP)) {
                // Disable stepping for inner frames, except for step into, where we must force
                // interpreter execution.
                steppingControl = DebuggerEvents.singleton().getSteppingControl(currentThread);
                if (steppingControl != null) {
                    steppingControl.pushFrame();
                    if (!steppingControl.isActiveAtCurrentFrameDepth()) {
                        DebuggerEvents.singleton().setEventEnabled(currentThread, EventKind.SINGLE_STEP, false);
                        stepEventDisabled = true;
                    }
                    if (steppingControl.getDepth() == SteppingControl.STEP_INTO) {
                        // For now force the callee to stay in interpreter.
                        preferStayInInterpreter = true;
                    }
                }
            }
            return preferStayInInterpreter;
        }

        @NeverInline("Keep debugger stepping cleanup out of bytecode-handler stubs")
        void afterInvoke() {
            Thread currentThread = Thread.currentThread();
            SteppingControl newSteppingControl = DebuggerEvents.singleton().getSteppingControl(currentThread);
            if (newSteppingControl != null) {
                if (DebuggerEvents.singleton().isEventEnabled(currentThread, EventKind.SINGLE_STEP)) {
                    newSteppingControl.popFrame();
                } else if (steppingControl == newSteppingControl && stepEventDisabled) {
                    // Re-enable stepping events that could have been disabled by step outer/out
                    // into inner frames.
                    DebuggerEvents.singleton().setEventEnabled(currentThread, EventKind.SINGLE_STEP, true);
                    newSteppingControl.popFrame();
                }
            }
        }
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    int getDebuggerEventBCI() {
        DebugState state = getDebugState();
        return state != null ? state.debuggerEventBCI : BytecodeFrame.UNKNOWN_BCI;
    }

    // endregion Debugger state

    // region Raw slot accessors

    /** Raw local accesses use JVM local indices, independently of operand-stack storage. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract long getLocalPrimitive(long localSlot);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void setLocalPrimitive(long localSlot, long value);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract Object getLocalReference(long localSlot);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void setLocalReference(long localSlot, Object value);

    /** Raw stack accesses use logical stack indices, independently of local storage. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract long getStackPrimitive(long slot, long constantOffset);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void setStackPrimitive(long slot, long constantOffset, long value);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract Object getStackReference(long slot, long constantOffset);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void setStackReference(long slot, long constantOffset, Object value);

    /** Copies one JVM slot without changing the operand-stack top. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void copySlot(long top, long sourceOffset, long destinationOffset);

    /** Exchanges the two JVM slots immediately below {@code top}. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract void swapSlots(long top);

    /** Clears a dead reference without changing the primitive part of the slot. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void clearStackReference(long slot, long offset) {
        setStackReference(slot, offset, null);
    }

    /** Replaces one JVM slot with primitive bits, discarding any reference in that slot. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void overwriteStackPrimitive(long slot, long offset, long value) {
        clearStackReference(slot, offset);
        setStackPrimitive(slot, offset, value);
    }

    // endregion Raw slot accessors

    // region Local accessors

    /**
     * Returns the receiver in local slot zero.
     *
     * @return the receiver
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public Object getThis() {
        return getLocalReference(0);
    }

    /**
     * Returns the int in a local slot.
     *
     * @param localSlot the local slot
     * @return the int in the slot
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public int getLocalInt(long localSlot) {
        return (int) getLocalPrimitive(localSlot);
    }

    /**
     * Stores an int in a local slot.
     *
     * @param localSlot the local slot
     * @param value the int to store
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setLocalInt(long localSlot, int value) {
        setLocalPrimitive(localSlot, value);
    }

    /**
     * Increments the int in a local slot.
     *
     * @param localSlot the local slot
     * @param increment the value to add
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public abstract void incrementLocalInt(long localSlot, int increment);

    /**
     * Returns the float in a local slot.
     *
     * @param localSlot the local slot
     * @return the float in the slot
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public float getLocalFloat(long localSlot) {
        return Float.intBitsToFloat((int) getLocalPrimitive(localSlot));
    }

    /**
     * Stores a float in a local slot.
     *
     * @param localSlot the local slot
     * @param value the float to store
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setLocalFloat(long localSlot, float value) {
        setLocalPrimitive(localSlot, Float.floatToRawIntBits(value));
    }

    /**
     * Returns the long in a local slot.
     *
     * @param localSlot the local slot
     * @return the long in the slot
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public abstract long getLocalLong(long localSlot);

    /**
     * Stores a long in a local slot.
     *
     * @param localSlot the local slot
     * @param value the long to store
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public abstract void setLocalLong(long localSlot, long value);

    /**
     * Returns the double in a local slot.
     *
     * @param localSlot the local slot
     * @return the double in the slot
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public double getLocalDouble(long localSlot) {
        return Double.longBitsToDouble(getLocalLong(localSlot));
    }

    /**
     * Stores a double in a local slot.
     *
     * @param localSlot the local slot
     * @param value the double to store
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setLocalDouble(long localSlot, double value) {
        setLocalLong(localSlot, Double.doubleToRawLongBits(value));
    }

    /**
     * Returns the object in a local slot.
     *
     * @param localSlot the local slot
     * @return the object in the slot
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public Object getLocalObject(long localSlot) {
        return getLocalReference(localSlot);
    }

    /** Checks compatibility with one compiled entry after storage eligibility was established. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public boolean hasOSRLockCount(int expectedCount) {
        return expectedCount >= 0 && getLockCount() == expectedCount;
    }

    /**
     * Checks that compiled OSR can read this frame's storage and map its locks to monitor depths.
     * Balanced and recursive acquisitions use a dense prefix. Frames with a different storage
     * type or an unbalanced lock layout remain interpreted.
     */
    public boolean isEligibleForOSR() {
        if (getClass() != OSR_STORAGE_TYPE) {
            return false;
        }
        int activeLockCount = getLockCount();
        Object[] locks = getLocks();
        if (activeLockCount < 0 || activeLockCount > locks.length) {
            return false;
        }
        for (int i = 0; i < activeLockCount; i++) {
            if (locks[i] == null) {
                return false;
            }
        }
        for (int i = activeLockCount; i < locks.length; i++) {
            if (locks[i] != null) {
                return false;
            }
        }
        return true;
    }

    int getLocalReturnAddress(long localSlot) {
        Object result = getLocalReference(localSlot);
        assert result != null;
        return ((ReturnAddress) result).bci();
    }

    /**
     * Stores an object in a local slot.
     *
     * @param localSlot the local slot
     * @param value the object to store
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setLocalObject(long localSlot, Object value) {
        setLocalReference(localSlot, value);
    }

    // endregion Local accessors

    // region Operand stack accessors

    /**
     * Returns the first logical operand-stack slot. This numbering does not require locals and
     * operands to occupy adjacent storage locations.
     *
     * @return the number of local slots in this frame
     */
    public int getOperandStackStart() {
        return getMethod().getMaxLocals();
    }

    /**
     * Stores an int in an operand stack slot.
     *
     * @param slot the operand stack slot
     * @param value the int to store
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setStackInt(long slot, int value) {
        setStackPrimitive(slot, 0, value);
    }

    /**
     * Stores a float in an operand stack slot.
     *
     * @param slot the operand stack slot
     * @param value the float to store
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setStackFloat(long slot, float value) {
        setStackPrimitive(slot, 0, Float.floatToRawIntBits(value));
    }

    /** Reads a long starting at the same first JVM slot used by {@link #setStackLong(long, long)}. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    abstract long getStackLong(long slot);

    /**
     * Stores a long in two consecutive operand stack slots.
     * <p>
     * {@code slot} is the first JVM slot occupied by the category-2 value. The concrete
     * representation determines how the bits are stored across the two slots.
     *
     * @param slot the first operand stack slot
     * @param value the long to store
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public abstract void setStackLong(long slot, long value);

    /**
     * Stores a double in two consecutive operand stack slots.
     * <p>
     * {@code slot} is the first JVM slot occupied by the category-2 value. The concrete
     * representation determines how the bits are stored across the two slots.
     *
     * @param slot the first operand stack slot
     * @param value the double to store
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setStackDouble(long slot, double value) {
        setStackLong(slot, Double.doubleToRawLongBits(value));
    }

    /**
     * Returns the object in an operand stack slot.
     *
     * @param slot the operand stack slot
     * @return the object in the slot
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public Object getStackObject(long slot) {
        return getStackReference(slot, 0);
    }

    /**
     * Stores an object in an operand stack slot.
     *
     * @param slot the operand stack slot
     * @param value the object to store
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void setStackObject(long slot, Object value) {
        setStackReference(slot, 0, value);
    }

    /**
     * Clears the primitive and reference values in an operand stack slot.
     *
     * @param slot the operand stack slot to clear
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void clearStackSlot(long slot) {
        setStackReference(slot, 0, null);
        setStackPrimitive(slot, 0, 0);
    }

    /**
     * Clears the active operand stack slots in this frame.
     *
     * Revisit this clearing loop if we need to distinguish the pre-BCI and post-BCI frame
     * states precisely: exception dispatch clears the old operands and installs the exception
     * before entering the handler, and a safepoint in this loop could observe a partial update.
     *
     * @param top the exclusive upper bound of the active operand stack
     */
    public void clearOperandStack(long top) {
        long stackStart = getOperandStackStart();
        for (long slot = top - 1; slot >= stackStart; --slot) {
            clearStackSlot(slot);
        }
    }

    // endregion Operand stack accessors

    // region Lock accessors

    /**
     * Sets this frame's locks. The first {@code initialLockCount} entries must be non-null monitor
     * objects in acquisition order, including repeated acquisitions. Remaining entries must be null.
     * The caller relinquishes ownership of the array, which this frame modifies as locks are
     * acquired and released.
     */
    public void setLocks(Object[] initialLocks, int initialLockCount) {
        assert getLocks() == EMPTY && getLockCount() == 0;
        assert initialLockCount >= 0 && initialLockCount <= initialLocks.length;
        setLockArray(initialLocks);
        setLockCount(initialLockCount > Short.MAX_VALUE ? -1 : (short) initialLockCount);
    }

    /**
     * Returns the object stored in the specified lock slot.
     *
     * @param index the lock slot index
     * @return the lock object, or {@code null} if the slot is empty
     */
    public Object getLock(int index) {
        return getLocks()[index];
    }

    @NeverInline("Keep lock-array growth out of bytecode-handler stubs")
    private static Object[] growLocks(Object[] locks, int capacity) {
        return Arrays.copyOf(locks, Math.max(capacity, (locks.length * 2) + 1));
    }

    void addLock(Object ref) {
        assert ref != null;
        assert MonitorSupport.singleton().isLockedByCurrentThread(ref);
        Object[] locks = getLocks();
        short lockCount = getLockCount();
        if (lockCount >= 0) {
            // Fast path, balanced locks.
            if (lockCount >= locks.length) {
                locks = growLocks(locks, lockCount + 1);
                setLockArray(locks);
            }
            locks[lockCount] = ref;
            // Preserve all acquisitions, using the scan fallback when the counter is exhausted.
            setLockCount(lockCount == Short.MAX_VALUE ? -1 : (short) (lockCount + 1));
        } else {
            // Unbalanced locks, linear scan.
            for (int i = 0; i < locks.length; ++i) {
                if (locks[i] == null) {
                    locks[i] = ref;
                    return;
                }
            }
            // No free slot found.
            int oldLockCount = locks.length;
            locks = growLocks(locks, oldLockCount + 1);
            setLockArray(locks);
            assert locks[oldLockCount] == null;
            locks[oldLockCount] = ref;
        }
    }

    /// Removes one frame-local monitor acquisition for `ref`, if this frame recorded one.
    boolean removeLock(Object ref) {
        assert ref != null;
        Object[] locks = getLocks();
        short lockCount = getLockCount();
        if (lockCount > 0 && locks[lockCount - 1] == ref) {
            // Fast path, balanced locks.
            locks[--lockCount] = null;
            setLockCount(lockCount);
            return true;
        } else {
            setLockCount((short) -1);
            // Unbalanced locks, linear scan.
            for (int i = locks.length - 1; i >= 0; --i) {
                if (locks[i] == ref) {
                    locks[i] = null;
                    return true;
                }
            }
            return false;
        }
    }

    Object getSynchronizedMethodLock() {
        assert getMethod().isSynchronized();
        return getMethod().isStatic() ? getMethod().getDeclaringClass().getJavaClass() : getThis();
    }

    // endregion Lock accessors

    // region OSR handoff

    /**
     * Marks this frame as retired for a committed OSR transfer. The OSR continuation owns
     * monitor cleanup, and stack walking omits this frame.
     */
    @Uninterruptible(reason = Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void markTransferredToOSR() {
        setFlags((byte) (getFlags() | TRANSFERRED_TO_OSR));
    }

    boolean isTransferredToOSR() {
        return (getFlags() & TRANSFERRED_TO_OSR) != 0;
    }

    // endregion OSR handoff

    // region Constant pool accessors

    /**
     * Reads a cached entry without resolution or bounds checks. Bytecode verification establishes
     * valid constant-pool indices; if verification is disabled, the supplied bytecode is trusted.
     */
    Object uncheckedPeekCachedEntry(long cpi) {
        return UNSAFE.getReference(getCachedEntries(), Unsafe.ARRAY_OBJECT_BASE_OFFSET + cpi * Unsafe.ARRAY_OBJECT_INDEX_SCALE);
    }

    /**
     * Publishes a numeric entry in the constant-pool cache shared by frames for this method. The caller
     * must establish that {@code cpi} is a valid numeric constant-pool index and that {@code constant}
     * has the corresponding type and value; dynamic constants must not use this representation.
     * Concurrent first loads may create equivalent entries, so only an empty slot is replaced.
     */
    void cachePrimitiveConstant(long cpi, InterpreterConstantPoolPrimitiveEntry constant) {
        UNSAFE.compareAndSetReference(getCachedEntries(), Unsafe.ARRAY_OBJECT_BASE_OFFSET + cpi * Unsafe.ARRAY_OBJECT_INDEX_SCALE, null, constant);
    }

    ConstantPool.Tag constantPoolTagAt(long cpi) {
        return getMethod().getConstantPool().tagAt((int) cpi);
    }

    int constantPoolIntAt(long cpi) {
        Object entry = uncheckedPeekCachedEntry(cpi);
        assert entry == null || entry instanceof InterpreterConstantPoolPrimitiveEntry;
        if (entry != null) {
            InterpreterConstantPoolPrimitiveEntry primitiveConstant = uncheckedCast(entry, InterpreterConstantPoolPrimitiveEntry.class);
            assert primitiveConstant.tag() == CONSTANT_Integer;
            return primitiveConstant.asInt();
        }
        return UNSAFE.getInt(getMethod().getConstantPool().rawEntries(), Unsafe.ARRAY_INT_BASE_OFFSET + cpi * Unsafe.ARRAY_INT_INDEX_SCALE);
    }

    float constantPoolFloatAt(long cpi) {
        Object entry = uncheckedPeekCachedEntry(cpi);
        assert entry == null || entry instanceof InterpreterConstantPoolPrimitiveEntry;
        if (entry != null) {
            InterpreterConstantPoolPrimitiveEntry primitiveConstant = uncheckedCast(entry, InterpreterConstantPoolPrimitiveEntry.class);
            assert primitiveConstant.tag() == CONSTANT_Float;
            return primitiveConstant.asFloat();
        }
        return Float.intBitsToFloat(UNSAFE.getInt(getMethod().getConstantPool().rawEntries(), Unsafe.ARRAY_INT_BASE_OFFSET + cpi * Unsafe.ARRAY_INT_INDEX_SCALE));
    }

    long constantPoolLongAt(long cpi) {
        Object entry = uncheckedPeekCachedEntry(cpi);
        assert entry == null || entry instanceof InterpreterConstantPoolPrimitiveEntry;
        if (entry != null) {
            InterpreterConstantPoolPrimitiveEntry primitiveConstant = uncheckedCast(entry, InterpreterConstantPoolPrimitiveEntry.class);
            assert primitiveConstant.tag() == CONSTANT_Long;
            return primitiveConstant.asLong();
        }
        return constantPoolRawLongAt(cpi);
    }

    double constantPoolDoubleAt(long cpi) {
        Object entry = uncheckedPeekCachedEntry(cpi);
        assert entry == null || entry instanceof InterpreterConstantPoolPrimitiveEntry;
        if (entry != null) {
            InterpreterConstantPoolPrimitiveEntry primitiveConstant = uncheckedCast(entry, InterpreterConstantPoolPrimitiveEntry.class);
            assert primitiveConstant.tag() == CONSTANT_Double;
            return primitiveConstant.asDouble();
        }
        return Double.longBitsToDouble(constantPoolRawLongAt(cpi));
    }

    /**
     * Reads two verified constant-pool words with a single unaligned load. Each word is in native
     * byte order, with the high word first, so little-endian targets need a word swap.
     */
    private long constantPoolRawLongAt(long cpi) {
        long value = UNSAFE.getLongUnaligned(getMethod().getConstantPool().rawEntries(), Unsafe.ARRAY_INT_BASE_OFFSET + cpi * Unsafe.ARRAY_INT_INDEX_SCALE);
        return isBigEndian() ? value : Long.rotateLeft(value, Integer.SIZE);
    }

    @Fold
    static boolean isBigEndian() {
        return SubstrateTarget.getArchitecture().getByteOrder() == ByteOrder.BIG_ENDIAN;
    }

    Object constantPoolResolvedAt(long cpi) {
        return constantPoolResolvedAt(cpi, getMethod().getDeclaringClass());
    }

    Object constantPoolResolvedAt(long cpi, InterpreterResolvedObjectType accessingClass) {
        Object entry = uncheckedPeekCachedEntry(cpi);
        if (!InterpreterConstantPool.isUnresolved(entry)) {
            return entry;
        }
        return resolveConstantPoolEntry(cpi, accessingClass);
    }

    @NeverInline("Keep constant-pool resolution and cache publication out of bytecode-handler stubs")
    private Object resolveConstantPoolEntry(long cpi, InterpreterResolvedObjectType accessingClass) {
        return getMethod().getConstantPool().resolvedAt((int) cpi, accessingClass);
    }

    InterpreterResolvedObjectType constantPoolResolvedTypeAt(long cpi) {
        Object entry = uncheckedPeekCachedEntry(cpi);
        if (entry instanceof InterpreterResolvedObjectType resolved) {
            return resolved;
        }
        return getMethod().getConstantPool().resolvedTypeAt(getMethod().getDeclaringClass(), (int) cpi);
    }

    InterpreterResolvedJavaMethod constantPoolResolvedMethodAt(long cpi) {
        Object entry = uncheckedPeekCachedEntry(cpi);
        if (entry instanceof InterpreterResolvedJavaMethod resolved) {
            return resolved;
        }
        return getMethod().getConstantPool().resolvedMethodAt(getMethod().getDeclaringClass(), (int) cpi);
    }

    InterpreterResolvedJavaField constantPoolResolvedFieldAt(long cpi) {
        Object entry = uncheckedPeekCachedEntry(cpi);
        if (entry instanceof InterpreterResolvedJavaField resolved) {
            return resolved;
        }
        return getMethod().getConstantPool().resolvedFieldAt(getMethod().getDeclaringClass(), (int) cpi);
    }

    String constantPoolStringAt(long cpi) {
        return getMethod().getConstantPool().resolveStringAt((int) cpi);
    }

    MethodType constantPoolMethodTypeAt(long cpi) {
        return getMethod().getConstantPool().resolvedMethodTypeAt((char) cpi, getMethod().getDeclaringClass());
    }

    MethodHandle constantPoolMethodHandleAt(long cpi) {
        return getMethod().getConstantPool().resolvedMethodHandleAt((int) cpi, getMethod().getDeclaringClass());
    }

    Object constantPoolDynamicConstantAt(long cpi) {
        return getMethod().getConstantPool().resolvedDynamicConstantAt((int) cpi, getMethod().getDeclaringClass());
    }

    Symbol<Type> constantPoolDynamicType(long cpi) {
        return getMethod().getConstantPool().dynamicType((int) cpi);
    }

    long constantPoolMemberClassIndex(long cpi) {
        return getMethod().getConstantPool().memberClassIndex((int) cpi);
    }

    LinkedInvoke constantPoolPeekLinkedInvoke(long cpi, int opcode) {
        return InterpreterConstantPool.peekLinkedInvoke(uncheckedPeekCachedEntry(cpi), opcode);
    }

    LinkedInvoke constantPoolCacheLinkedInvoke(long cpi, int opcode, LinkedInvoke linkedInvoke) {
        return getMethod().getConstantPool().cacheLinkedInvoke((int) cpi, opcode, linkedInvoke);
    }

    // endregion Constant pool accessors

}
