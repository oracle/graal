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

import static com.oracle.svm.interpreter.InterpreterOptions.DebuggerWithInterpreter;
import static com.oracle.svm.interpreter.InterpreterOptions.InterpreterTraceSupport;
import static com.oracle.svm.interpreter.InterpreterUtil.forceTraceInterpreter;
import static com.oracle.svm.interpreter.metadata.Bytecodes.INVOKEINTERFACE;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.MissingReflectionRegistrationError;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.impl.ClassLoading;
import org.graalvm.word.Pointer;
import org.graalvm.word.WordBase;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.classinitialization.EnsureClassInitializedNode;
import com.oracle.svm.core.graal.snippets.OpenTypeWorldDispatchTableSnippets;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.guest.staging.core.hub.LayoutEncoding;
import com.oracle.svm.core.hub.RuntimeClassLoading;
import com.oracle.svm.core.hub.crema.CremaResolvedJavaMethod;
import com.oracle.svm.guest.staging.meta.MethodRef;
import com.oracle.svm.core.monitor.MonitorInflationCause;
import com.oracle.svm.core.monitor.MonitorSupport;
import com.oracle.svm.espresso.shared.resolver.CallKind;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.guest.staging.jdk.InternalVMMethod;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.interpreter.metadata.CremaResolvedJavaMethodImpl;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType;
import com.oracle.svm.interpreter.metadata.MetadataUtil;
import com.oracle.svm.interpreter.metadata.ReferenceConstant;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.core.common.SuppressFBWarnings;
import jdk.graal.compiler.nodes.java.ArrayLengthNode;
import jdk.graal.compiler.nodes.java.ClassIsAssignableFromNode;
import jdk.internal.misc.Unsafe;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.PrimitiveConstant;
import jdk.vm.ci.meta.ResolvedJavaType;

@InternalVMMethod
public final class InterpreterToVM {

    private InterpreterToVM() {
        throw VMError.shouldNotReachHereAtRuntime();
    }

    // region Get (array) operations

    public static int getArrayInt(int index, int[] array) throws SemanticJavaException {
        assert array != null;
        try {
            return array[index];
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static Object getArrayObject(int index, Object[] array) throws SemanticJavaException {
        assert array != null;
        try {
            return array[index];
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static long getArrayLong(int index, long[] array) throws SemanticJavaException {
        assert array != null;
        try {
            return array[index];
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static WordBase getArrayWord(int index, WordBase[] wordArray) throws SemanticJavaException {
        assert wordArray != null;
        try {
            return wordArray[index];
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static float getArrayFloat(int index, float[] array) throws SemanticJavaException {
        assert array != null;
        try {
            return array[index];
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static double getArrayDouble(int index, double[] array) throws SemanticJavaException {
        assert array != null;
        try {
            return array[index];
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static byte getArrayByte(int index, Object array) throws SemanticJavaException {
        if (array instanceof byte[] byteArray) {
            return getArrayByteInternal(index, byteArray);
        } else {
            return getArrayBooleanInternal(index, (boolean[]) array);
        }
    }

    static byte getArrayByteInternal(int index, byte[] array) throws SemanticJavaException {
        assert array != null;
        try {
            return array[index];
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    static byte getArrayBooleanInternal(int index, boolean[] array) throws SemanticJavaException {
        assert array != null;
        try {
            return array[index] ? (byte) 1 : 0;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static char getArrayChar(int index, char[] array) throws SemanticJavaException {
        assert array != null;
        try {
            return array[index];
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static short getArrayShort(int index, short[] array) throws SemanticJavaException {
        assert array != null;
        try {
            return array[index];
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    // endregion

    // region Set (array) operations

    public static void setArrayInt(int value, int index, int[] array) throws SemanticJavaException {
        assert array != null;
        try {
            array[index] = value;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static void setArrayLong(long value, int index, long[] array) throws SemanticJavaException {
        assert array != null;
        try {
            array[index] = value;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static void setArrayWord(WordBase value, int index, WordBase[] array) throws SemanticJavaException {
        assert array != null;
        try {
            array[index] = value;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static void setArrayFloat(float value, int index, float[] array) throws SemanticJavaException {
        assert array != null;
        try {
            array[index] = value;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static void setArrayDouble(double value, int index, double[] array) throws SemanticJavaException {
        assert array != null;
        try {
            array[index] = value;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static void setArrayByte(byte value, int index, /* byte[].class or boolean[].class */ Object array) throws SemanticJavaException {
        if (array instanceof byte[] byteArray) {
            setArrayByteInternal(value, index, byteArray);
        } else {
            setArrayBooleanInternal(value, index, (boolean[]) array);
        }
    }

    static void setArrayByteInternal(byte value, int index, byte[] array) throws SemanticJavaException {
        assert array != null;
        try {
            array[index] = value;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    static void setArrayBooleanInternal(byte value, int index, boolean[] array) throws SemanticJavaException {
        assert array != null;
        try {
            array[index] = (value & 1) != 0; // masked from Java 9+.
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static void setArrayChar(char value, int index, char[] array) throws SemanticJavaException {
        assert array != null;
        try {
            array[index] = value;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static void setArrayShort(short value, int index, short[] array) throws SemanticJavaException {
        assert array != null;
        try {
            array[index] = value;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    @AlwaysInline("Keep the common array store checks on the handler fast path")
    public static void setArrayObject(Object value, int index, Object[] array) throws SemanticJavaException {
        assert array != null;
        if (Integer.compareUnsigned(index, array.length) >= 0) {
            throw SemanticJavaException.raiseArrayIndexOutOfBoundsException(index, array.length);
        }
        long offset = Unsafe.ARRAY_OBJECT_BASE_OFFSET + (long) index * Unsafe.ARRAY_OBJECT_INDEX_SCALE;
        if (value == null) {
            U.putReference(array, offset, null);
            return;
        }

        DynamicHub componentHub = KnownIntrinsics.readHub(array).getComponentHub();
        DynamicHub valueHub = KnownIntrinsics.readHub(value);
        if (!ClassIsAssignableFromNode.isAssignableFrom(componentHub, valueHub, true)) {
            throw SemanticJavaException.raiseArrayStoreException(valueHub);
        }
        U.putReference(array, offset, value);
    }

    // endregion Set (array) operations

    // region Monitor enter/exit

    public static void monitorEnter(InterpreterFrame frame, Object obj) throws SemanticJavaException {
        assert obj != null;
        monitorEnterImpl(obj);
        frame.addLock(obj);
    }

    @NeverInline("Keep runtime monitor acquisition out of bytecode-handler stubs")
    private static void monitorEnterImpl(Object obj) throws SemanticJavaException {
        MonitorSupport.singleton().monitorEnter(obj, MonitorInflationCause.MONITOR_ENTER);
    }

    public static void monitorExit(InterpreterFrame frame, Object obj) throws SemanticJavaException {
        assert obj != null;
        if (!frame.removeLock(obj)) {
            // SVM enforces structured locking for interpreted monitor bytecodes.
            throw SemanticJavaException.raiseIllegalMonitorStateException();
        }
        monitorExitImpl(obj);
    }

    @NeverInline("Keep runtime monitor release out of bytecode-handler stubs")
    @SuppressFBWarnings(value = "IMSE_DONT_CATCH_IMSE", justification = "Intentional.")
    private static void monitorExitImpl(Object obj) throws SemanticJavaException {
        try {
            MonitorSupport.singleton().monitorExit(obj, MonitorInflationCause.VM_INTERNAL);
        } catch (IllegalMonitorStateException e) {
            // GR-55050: Hide intermediate frames on exception.
            throw SemanticJavaException.raiseInlined(e);
        }
    }

    /**
     * Drains registered locks when resumed execution fails before its entry owns cleanup. Each lock
     * is attempted once, and the first exit failure is rethrown after the remaining locks are drained.
     */
    public static void releaseInterpreterFrameLocksOnRecoveryFailure(InterpreterFrame frame) throws Throwable {
        // A completed OSR continuation owns cleanup even while its retired frame retains slots.
        if (frame.isTransferredToOSR()) {
            return;
        }
        // Suspended bytecode monitors are valid here; this is not a guest method exit.
        drainInterpreterFrameLocks(frame.getLocks(), null, false);
    }

    /**
     * Releases all frame-local monitor state. For synchronized methods, the method epilogue releases
     * whatever monitor remains in lock slot 0, matching HotSpot's treatment of bytecode-level
     * monitorenter/monitorexit on the method monitor slot. Primitive exit failures are rethrown after
     * draining the remaining slots, preserving the first failure for recovery.
     */
    @AlwaysInline("Avoid calling monitor cleanup for frames without lock storage")
    public static void releaseInterpreterFrameLocks(InterpreterFrame frame, boolean synchronizedMethod) {
        if (!synchronizedMethod && frame.getLocks().length == 0) {
            return;
        }
        releaseInterpreterFrameLocksSlow(frame, synchronizedMethod);
    }

    @NeverInline("Keep monitor cleanup off the ordinary method return path")
    @SuppressFBWarnings(value = "IMSE_DONT_CATCH_IMSE", justification = "Intentional.")
    private static void releaseInterpreterFrameLocksSlow(InterpreterFrame frame, boolean synchronizedMethod) {
        Object[] locks = frame.getLocks();
        boolean illegalMonitorState = false;
        Throwable firstFailure = null;
        if (synchronizedMethod) {
            if (locks.length == 0 || locks[0] == null) {
                illegalMonitorState = true;
            } else {
                Object lock = locks[0];
                locks[0] = null;
                try {
                    MonitorSupport.singleton().monitorExit(lock, MonitorInflationCause.VM_INTERNAL);
                } catch (Throwable error) {
                    firstFailure = error;
                }
            }
        }
        drainInterpreterFrameLocks(locks, firstFailure, true);
        if (illegalMonitorState) {
            throw new IllegalMonitorStateException();
        }
    }

    /**
     * Clears each claimed slot before exiting its monitor. Drain the remaining slots even when an
     * exit fails. Normal method exit also reports an unbalanced bytecode monitor after the drain.
     */
    private static void drainInterpreterFrameLocks(Object[] locks, Throwable priorFailure, boolean verifyStructuredLocking) {
        Throwable firstFailure = priorFailure;
        boolean hadLocks = false;
        for (int i = locks.length - 1; i >= 0; --i) {
            Object ref = locks[i];
            if (ref != null) {
                // Claim cleanup before the primitive can throw, so recovery never retries this exit.
                locks[i] = null;
                try {
                    MonitorSupport.singleton().monitorExit(ref, MonitorInflationCause.VM_INTERNAL);
                } catch (Throwable error) {
                    if (firstFailure == null) {
                        firstFailure = error;
                    }
                }
                hadLocks = true;
            }
        }
        if (firstFailure != null) {
            U.throwException(firstFailure);
        }
        if (verifyStructuredLocking && hadLocks) {
            throw new IllegalMonitorStateException();
        }
    }

    // endregion

    private static final Unsafe U = initUnsafe();

    private static Unsafe initUnsafe() {
        try {
            return Unsafe.getUnsafe();
        } catch (SecurityException se) {
            try {
                Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
                theUnsafe.setAccessible(true);
                return (Unsafe) theUnsafe.get(Unsafe.class);
            } catch (Exception e) {
                throw new RuntimeException("Exception while trying to get Unsafe", e);
            }
        }
    }

    public static WordBase getFieldWord(Object obj, InterpreterResolvedJavaField wordField) throws SemanticJavaException {
        return getFieldWord(obj, wordField, false);
    }

    public static WordBase getFieldWord(Object obj, InterpreterResolvedJavaField wordField, boolean skipVerification) throws SemanticJavaException {
        assert obj != null;
        assert wordField.isWordStorage();
        return switch (SubstrateTarget.getWordKind()) {
            case Long -> Word.signed(getFieldLong(obj, wordField, skipVerification));
            case Int -> Word.signed(getFieldInt(obj, wordField, skipVerification));
            default -> throw VMError.shouldNotReachHere("Unexpected word kind " + SubstrateTarget.getWordKind());
        };
    }

    public static boolean getFieldBoolean(Object obj, InterpreterResolvedJavaField field) {
        return getFieldBoolean(obj, field, false);
    }

    public static boolean getFieldBoolean(Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            InterpreterUtil.guarantee(!field.isUndefined(), "Cannot load undefined field: %s", field);
        }
        if (field.isUnmaterializedConstant()) {
            return field.getUnmaterializedConstant().asBoolean();
        }
        if (field.isVolatile()) {
            return U.getBooleanVolatile(obj, field.getOffset());
        } else {
            return U.getBoolean(obj, field.getOffset());
        }
    }

    public static int getFieldInt(Object obj, InterpreterResolvedJavaField field) {
        return getFieldInt(obj, field, false);
    }

    public static int getFieldInt(Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            InterpreterUtil.guarantee(!field.isUndefined(), "Cannot load undefined field: %s", field);
        }
        if (field.isUnmaterializedConstant()) {
            return field.getUnmaterializedConstant().asInt();
        }
        if (field.isVolatile()) {
            return U.getIntVolatile(obj, field.getOffset());
        } else {
            return U.getInt(obj, field.getOffset());
        }
    }

    public static long getFieldLong(Object obj, InterpreterResolvedJavaField field) {
        return getFieldLong(obj, field, false);
    }

    public static long getFieldLong(Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            InterpreterUtil.guarantee(!field.isUndefined(), "Cannot load undefined field: %s", field);
        }
        if (field.isUnmaterializedConstant()) {
            return field.getUnmaterializedConstant().asLong();
        }
        if (field.isVolatile()) {
            return U.getLongVolatile(obj, field.getOffset());
        } else {
            return U.getLong(obj, field.getOffset());
        }
    }

    public static byte getFieldByte(Object obj, InterpreterResolvedJavaField field) {
        return getFieldByte(obj, field, false);
    }

    public static byte getFieldByte(Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            InterpreterUtil.guarantee(!field.isUndefined(), "Cannot load undefined field: %s", field);
        }
        if (field.isUnmaterializedConstant()) {
            return (byte) field.getUnmaterializedConstant().asInt();
        }
        if (field.isVolatile()) {
            return U.getByteVolatile(obj, field.getOffset());
        } else {
            return U.getByte(obj, field.getOffset());
        }
    }

    public static short getFieldShort(Object obj, InterpreterResolvedJavaField field) {
        return getFieldShort(obj, field, false);
    }

    public static short getFieldShort(Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            InterpreterUtil.guarantee(!field.isUndefined(), "Cannot load undefined field: %s", field);
        }
        if (field.isUnmaterializedConstant()) {
            return (short) field.getUnmaterializedConstant().asInt();
        }
        if (field.isVolatile()) {
            return U.getShortVolatile(obj, field.getOffset());
        } else {
            return U.getShort(obj, field.getOffset());
        }
    }

    public static float getFieldFloat(Object obj, InterpreterResolvedJavaField field) {
        return getFieldFloat(obj, field, false);
    }

    public static float getFieldFloat(Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            InterpreterUtil.guarantee(!field.isUndefined(), "Cannot load undefined field: %s", field);
        }
        if (field.isUnmaterializedConstant()) {
            return field.getUnmaterializedConstant().asFloat();
        }
        if (field.isVolatile()) {
            return U.getFloatVolatile(obj, field.getOffset());
        } else {
            return U.getFloat(obj, field.getOffset());
        }
    }

    public static double getFieldDouble(Object obj, InterpreterResolvedJavaField field) {
        return getFieldDouble(obj, field, false);
    }

    public static double getFieldDouble(Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            InterpreterUtil.guarantee(!field.isUndefined(), "Cannot load undefined field: %s", field);
        }
        if (field.isUnmaterializedConstant()) {
            return field.getUnmaterializedConstant().asDouble();
        }
        if (field.isVolatile()) {
            return U.getDoubleVolatile(obj, field.getOffset());
        } else {
            return U.getDouble(obj, field.getOffset());
        }
    }

    public static Object getFieldObject(Object obj, InterpreterResolvedJavaField field) {
        return getFieldObject(obj, field, false);
    }

    public static Object getFieldObject(Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            InterpreterUtil.guarantee(!field.isUndefined(), "Cannot load undefined field: %s", field);
        }
        if (field.isUnmaterializedConstant()) {
            JavaConstant constant = field.getUnmaterializedConstant();
            if (JavaConstant.NULL_POINTER.equals(constant)) {
                return null;
            }
            VMError.guarantee(!constant.equals(PrimitiveConstant.ILLEGAL), Interpreter.FAILURE_CONSTANT_NOT_PART_OF_IMAGE_HEAP);
            VMError.guarantee(constant.isNonNull(), Interpreter.FAILURE_CONSTANT_NOT_PART_OF_IMAGE_HEAP);
            return ((ReferenceConstant<?>) constant).getReferent();
        }
        if (field.isVolatile()) {
            return U.getReferenceVolatile(obj, field.getOffset());
        } else {
            return U.getReference(obj, field.getOffset());
        }
    }

    public static char getFieldChar(Object obj, InterpreterResolvedJavaField field) {
        return getFieldChar(obj, field, false);
    }

    public static char getFieldChar(Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            InterpreterUtil.guarantee(!field.isUndefined(), "Cannot load undefined field: %s", field);
        }
        if (field.isUnmaterializedConstant()) {
            return (char) field.getUnmaterializedConstant().asInt();
        }
        if (field.isVolatile()) {
            return U.getCharVolatile(obj, field.getOffset());
        } else {
            return U.getChar(obj, field.getOffset());
        }
    }

    public static void setFieldBoolean(boolean value, Object obj, InterpreterResolvedJavaField field) {
        setFieldBoolean(value, obj, field, false);
    }

    public static void setFieldBoolean(boolean value, Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            ensureMaterialized(field);
        }
        if (field.isVolatile()) {
            U.putBooleanVolatile(obj, field.getOffset(), value);
        } else {
            U.putBoolean(obj, field.getOffset(), value);
        }
    }

    public static void setFieldByte(byte value, Object obj, InterpreterResolvedJavaField field) {
        setFieldByte(value, obj, field, false);
    }

    public static void setFieldByte(byte value, Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            ensureMaterialized(field);
        }
        if (field.isVolatile()) {
            U.putByteVolatile(obj, field.getOffset(), value);
        } else {
            U.putByte(obj, field.getOffset(), value);
        }
    }

    public static void setFieldChar(char value, Object obj, InterpreterResolvedJavaField field) {
        setFieldChar(value, obj, field, false);
    }

    public static void setFieldChar(char value, Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            ensureMaterialized(field);
        }
        if (field.isVolatile()) {
            U.putCharVolatile(obj, field.getOffset(), value);
        } else {
            U.putChar(obj, field.getOffset(), value);
        }
    }

    public static void setFieldShort(short value, Object obj, InterpreterResolvedJavaField field) {
        setFieldShort(value, obj, field, false);
    }

    public static void setFieldShort(short value, Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            ensureMaterialized(field);
        }
        if (field.isVolatile()) {
            U.putShortVolatile(obj, field.getOffset(), value);
        } else {
            U.putShort(obj, field.getOffset(), value);
        }
    }

    public static void setFieldInt(int value, Object obj, InterpreterResolvedJavaField field) {
        setFieldInt(value, obj, field, false);
    }

    public static void setFieldInt(int value, Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            ensureMaterialized(field);
        }
        assert field.getJavaKind() == JavaKind.Int || field.isWordStorage();
        if (field.isVolatile()) {
            U.putIntVolatile(obj, field.getOffset(), value);
        } else {
            U.putInt(obj, field.getOffset(), value);
        }
    }

    public static void setFieldLong(long value, Object obj, InterpreterResolvedJavaField field) {
        setFieldLong(value, obj, field, false);
    }

    public static void setFieldLong(long value, Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            ensureMaterialized(field);
        }
        assert field.getJavaKind() == JavaKind.Long || field.isWordStorage();
        if (field.isVolatile()) {
            U.putLongVolatile(obj, field.getOffset(), value);
        } else {
            U.putLong(obj, field.getOffset(), value);
        }
    }

    public static void setFieldWord(WordBase value, Object obj, InterpreterResolvedJavaField field) {
        setFieldWord(value, obj, field, false);
    }

    public static void setFieldWord(WordBase value, Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            ensureMaterialized(field);
        }
        switch (SubstrateTarget.getWordKind()) {
            case Int -> setFieldInt((int) value.rawValue(), obj, field, true);
            case Long -> setFieldLong(value.rawValue(), obj, field, true);
            default -> throw VMError.shouldNotReachHere("Unexpected word kind " + SubstrateTarget.getWordKind());
        }
    }

    public static void setFieldFloat(float value, Object obj, InterpreterResolvedJavaField field) {
        setFieldFloat(value, obj, field, false);
    }

    public static void setFieldFloat(float value, Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            ensureMaterialized(field);
        }
        if (field.isVolatile()) {
            U.putFloatVolatile(obj, field.getOffset(), value);
        } else {
            U.putFloat(obj, field.getOffset(), value);
        }
    }

    public static void setFieldDouble(double value, Object obj, InterpreterResolvedJavaField field) {
        setFieldDouble(value, obj, field, false);
    }

    public static void setFieldDouble(double value, Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            ensureMaterialized(field);
        }
        if (field.isVolatile()) {
            U.putDoubleVolatile(obj, field.getOffset(), value);
        } else {
            U.putDouble(obj, field.getOffset(), value);
        }
    }

    public static void setFieldObject(Object value, Object obj, InterpreterResolvedJavaField field) {
        setFieldObject(value, obj, field, false);
    }

    public static void setFieldObject(Object value, Object obj, InterpreterResolvedJavaField field, boolean skipVerification) {
        assert obj != null;
        if (!skipVerification) {
            ensureMaterialized(field);
        }
        if (field.isVolatile()) {
            U.putReferenceVolatile(obj, field.getOffset(), value);
        } else {
            U.putReference(obj, field.getOffset(), value);
        }
    }

    public static void ensureMaterialized(InterpreterResolvedJavaField field) {
        InterpreterUtil.guarantee(!RuntimeClassLoading.isSupported() || !field.isUndefined(), "Cannot set undefined field %s", field);
        InterpreterUtil.assertion(field.getOffset() >= 0, "Bad field offset");
    }

    @AlwaysInline("Fold the secondary type-check outlining policy at the call site")
    public static boolean isAssignableFrom(DynamicHub typeHub, DynamicHub instanceHub, boolean outlineSecondary) {
        if (outlineSecondary) {
            return ClassIsAssignableFromNode.isAssignableFrom(typeHub, instanceHub, true);
        }
        return ClassIsAssignableFromNode.isAssignableFrom(typeHub, instanceHub, false);
    }

    /**
     * Subtyping among Array Types The following rules define the direct supertype relation among
     * array types:
     *
     * <ul>
     * <li>If S and T are both reference types, then S[] >1 T[] iff S >1 T.
     * <li>Object >1 Object[]
     * <li>Cloneable >1 Object[]
     * <li>java.io.Serializable >1 Object[]
     * <li>If P is a primitive type, then: Object >1 P[] Cloneable >1 P[] java.io.Serializable >1
     * P[]
     * </ul>
     */
    public static boolean instanceOf(Object instance, InterpreterResolvedJavaType typeToCheck) {
        return instanceOf(instance, typeToCheck.getJavaClass());
    }

    public static boolean instanceOf(Object instance, Class<?> classToCheck) {
        if (instance == null) {
            return false;
        }
        DynamicHub typeHub = DynamicHub.fromClass(classToCheck);
        DynamicHub instanceHub = getObjectHub(instance);
        return isAssignableFrom(typeHub, instanceHub);
    }

    public static DynamicHub getObjectHub(Object object) {
        return KnownIntrinsics.readHub(object);
    }

    public static boolean isAssignableFrom(DynamicHub typeHub, DynamicHub instanceHub) {
        return ClassIsAssignableFromNode.isAssignableFrom(typeHub, instanceHub, true);
    }

    public static int arrayLength(Object array) {
        assert array != null && array.getClass().isArray();
        return ArrayLengthNode.arrayLength(array);
    }

    public static Object createNewReference(InterpreterResolvedJavaType klass) throws SemanticJavaException {
        assert !klass.isPrimitive();
        Class<?> clazz = klass.getJavaClass();
        validateNewReferenceClass(clazz);
        ensureClassInitialized(clazz);
        /*
         * The class and initialization checks above leave only OutOfMemoryError and
         * StackOverflowError to be reported by the intrinsic allocation path.
         */
        return KnownIntrinsics.unvalidatedAllocateInstance(clazz);
    }

    private static void validateNewReferenceClass(Class<?> clazz) throws SemanticJavaException {
        DynamicHub hub = DynamicHub.fromClass(clazz);
        int layoutEncoding = hub.getLayoutEncoding();
        if (!hub.isInstanceClass() || LayoutEncoding.isSpecial(layoutEncoding) || LayoutEncoding.isHybrid(layoutEncoding) || Modifier.isAbstract(hub.getModifiers())) {
            /*
             * Bytecode execution reports invalid NEW targets as InstantiationError instead of the
             * reflection-specific InstantiationException used by Unsafe.allocateInstance.
             */
            throw SemanticJavaException.raiseInstantiationError(clazz.getName());
        } else if (!hub.isInstantiated()) {
            throw InterpreterUtil.shouldNotReachHere("Cannot allocate type that is not marked as instantiated: %s", clazz.getName());
        }
    }

    public static Object createNewPrimitiveArray(byte jvmPrimitiveType, int length) throws SemanticJavaException {
        try {
            return switch (jvmPrimitiveType) {
                case 4 -> new boolean[length];
                case 5 -> new char[length];
                case 6 -> new float[length];
                case 7 -> new double[length];
                case 8 -> new byte[length];
                case 9 -> new short[length];
                case 10 -> new int[length];
                case 11 -> new long[length];
                default -> throw VMError.shouldNotReachHereAtRuntime();
            };
        } catch (NegativeArraySizeException e) {
            throw SemanticJavaException.raise(e);
        }
    }

    public static Object createNewReferenceArray(InterpreterResolvedJavaType componentType, int length) throws SemanticJavaException {
        assert componentType.getJavaKind() != JavaKind.Void;
        assert !componentType.getJavaKind().isPrimitive();
        assert DynamicHub.fromClass(componentType.getJavaClass()).getArrayDimensions() + 1 <= 255;
        if (length < 0) {
            throw SemanticJavaException.raiseNegativeArraySizeException(length);
        }
        return createNewReferenceArrayImpl(componentType, length);
    }

    @NeverInline("Keep reference-array allocation and class-loading scope out of bytecode-handler stubs")
    private static Object createNewReferenceArrayImpl(InterpreterResolvedJavaType componentType, int length) throws SemanticJavaException {
        try (var _ = ClassLoading.allowArbitraryClassLoading(RuntimeClassLoading.isSupported())) {
            /*
             * The intrinsic performs SVM array-hub validation without introducing reflection helper
             * frames into user-visible stack traces.
             */
            return KnownIntrinsics.unvalidatedNewArray(componentType.getJavaClass(), length);
        } catch (IllegalArgumentException | MissingReflectionRegistrationError e) {
            throw SemanticJavaException.raiseInlined(e);
        }
    }

    public static Object createMultiArray(InterpreterResolvedJavaType multiArrayType, int[] dimensions) throws SemanticJavaException {
        assert dimensions.length > 0;
        assert DynamicHub.fromClass(multiArrayType.getJavaClass()).getArrayDimensions() >= dimensions.length;
        assert DynamicHub.fromClass(multiArrayType.getJavaClass()).getArrayDimensions() <= 255;
        for (int d : dimensions) {
            if (d < 0) {
                throw SemanticJavaException.raiseNegativeArraySizeException(d);
            }
        }
        try (var _ = ClassLoading.allowArbitraryClassLoading(RuntimeClassLoading.isSupported())) {
            /*
             * Allocate each dimension through the intrinsic so recursive multi-array creation has
             * the same frame-hiding behavior as single-dimensional array bytecodes.
             */
            return createMultiArrayAtDimension(multiArrayType, dimensions, 0);
        } catch (IllegalArgumentException | MissingReflectionRegistrationError e) {
            throw SemanticJavaException.raise(e);
        }
    }

    private static Object createMultiArrayAtDimension(InterpreterResolvedJavaType arrayType, int[] dimensions, int dimension) {
        InterpreterResolvedJavaType componentType = (InterpreterResolvedJavaType) arrayType.getComponentType();
        Object array = KnownIntrinsics.unvalidatedNewArray(componentType.getJavaClass(), dimensions[dimension]);
        if (dimension + 1 < dimensions.length) {
            Object[] objectArray = (Object[]) array;
            for (int i = 0; i < objectArray.length; i++) {
                objectArray[i] = createMultiArrayAtDimension(componentType, dimensions, dimension + 1);
            }
        }
        return array;
    }

    public static void ensureClassInitialized(InterpreterResolvedObjectType type) {
        ensureClassInitialized(type.getJavaClass());
    }

    /**
     * Ensures that the given class is initialized, which may execute the static initializer of the
     * given class it's superclasses/superinterfaces. Exceptions thrown by class initialization are
     * propagated as a semantic/valid Java exception to the interpreter.
     */
    public static void ensureClassInitialized(Class<?> clazz) throws SemanticJavaException {
        assert clazz != null;
        try {
            EnsureClassInitializedNode.ensureClassInitialized(clazz);
        } catch (Error e) {
            // Only Error is expected here.
            throw SemanticJavaException.raise(e);
        }
    }

    static CFunctionPointer peekAtSVMVTable(Class<?> callTargetClass, Class<?> thisClass, int vTableIndex) {
        DynamicHub callTargetHub = DynamicHub.fromClass(callTargetClass);
        DynamicHub thisHub = DynamicHub.fromClass(thisClass);

        int vtableOffset = DynamicHubUtils.determineDispatchTableOffset(thisHub, callTargetHub, vTableIndex);
        MethodRef vtableEntry = Word.objectToUntrackedPointer(thisHub).readWord(vtableOffset);
        return getSVMVTableCodePointer(vtableEntry);
    }

    private static CFunctionPointer getSVMVTableCodePointer(MethodRef vtableEntry) {
        Pointer codePointer = (Pointer) vtableEntry;
        if (SubstrateOptions.useRelativeCodePointers()) {
            codePointer = codePointer.add(KnownIntrinsics.codeBase());
        }
        return (CFunctionPointer) codePointer;
    }

    private static InterpreterResolvedJavaMethod peekAtInterpreterVTable(InterpreterResolvedObjectType seedType, Class<?> thisClass, int vTableIndex, boolean interfaceDispatch) {
        InterpreterResolvedObjectType objectType = getInterpreterObjectType(thisClass);
        int idx;
        if (SubstrateOptions.useClosedTypeWorldHubLayout() || !interfaceDispatch) {
            idx = vTableIndex;
        } else {
            idx = vTableIndex + objectType.determineITableStartingIndex(seedType);
        }
        return peekAtInterpreterVTable(objectType, idx);
    }

    @AlwaysInline("Share receiver metadata access between dispatch paths")
    private static InterpreterResolvedObjectType getInterpreterObjectType(Class<?> thisClass) {
        ResolvedJavaType thisType;
        if (RuntimeClassLoading.isSupported()) {
            thisType = DynamicHubUtils.getInterpreterType(DynamicHub.fromClass(thisClass));
        } else {
            assert DebuggerWithInterpreter.getValue();
            DebuggerSupport interpreterSupport = ImageSingletons.lookup(DebuggerSupport.class);
            thisType = interpreterSupport.getUniverse().lookupType(thisClass);
        }
        VMError.guarantee(thisType != null);
        VMError.guarantee(thisType instanceof InterpreterResolvedObjectType);

        return (InterpreterResolvedObjectType) thisType;
    }

    @AlwaysInline("Share dispatch-table entry access between dispatch paths")
    private static InterpreterResolvedJavaMethod peekAtInterpreterVTable(InterpreterResolvedObjectType objectType, int idx) {
        InterpreterResolvedJavaMethod[] vTable = objectType.getVtable();
        VMError.guarantee(vTable != null);

        if (idx < 0 || idx >= vTable.length) {
            throw VMError.shouldNotReachHere(MetadataUtil.fmt("Invalid vtable index: %s, for vtable length: %s, and receiver type: %s", idx, vTable.length, objectType));
        }
        return vTable[idx];
    }

    @NeverInline("Keep invocation dispatch implementation out of bytecode-handler stubs")
    public static Object dispatchInvocation(InterpreterResolvedJavaMethod seedMethod, Object[] calleeArgs, CallKind callKind,
                    boolean stayInInterpreter, boolean quiet)
                    throws SemanticJavaException {
        boolean trace = InterpreterTraceSupport.getValue() && !quiet && InterpreterOptions.InterpreterTrace.getValue();

        traceInvocation(seedMethod, callKind, trace);

        // First, find the target method.
        InterpreterResolvedJavaMethod target = callKind == CallKind.DIRECT ? seedMethod : resolveCallSiteTarget(seedMethod, calleeArgs, callKind, trace);
        return invokeResolvedTarget(target, calleeArgs, stayInInterpreter, trace);
    }

    /**
     * Validates the receiver and dispatches using one hashed interface entry. The caller must have
     * profiled and null-checked the receiver, and established that the symbolic interface equals
     * the seed's declaring interface, whose ID is covered by interface hashing.
     */
    @NeverInline("Keep checked interface dispatch out of bytecode-handler stubs")
    static Object dispatchCheckedInterfaceInvocation(InterpreterResolvedJavaMethod seedMethod, Object[] calleeArgs, boolean stayInInterpreter) {
        assert seedMethod.getDeclaringClass().isInterface() && seedMethod.hasDispatchIndex();
        boolean trace = InterpreterTraceSupport.getValue() && InterpreterOptions.InterpreterTrace.getValue();
        traceInvocation(seedMethod, CallKind.ITABLE_LOOKUP, trace);

        Class<?> receiverClass = calleeArgs[0].getClass();
        DynamicHub receiverHub = DynamicHub.fromClass(receiverClass);
        InterpreterResolvedObjectType seedInterface = seedMethod.getDeclaringClass();
        long offset = OpenTypeWorldDispatchTableSnippets.findHashedITableStartingOffset(receiverHub, seedInterface.getHub().getInterfaceID());
        if (GraalDirectives.injectBranchProbability(GraalDirectives.SLOWPATH_PROBABILITY, offset < 0)) {
            throw Interpreter.incompatibleInvokeReceiver(DynamicHubUtils.getInterpreterType(receiverHub), seedInterface, INVOKEINTERFACE);
        }

        int index = seedMethod.getVTableIndex() + InterpreterResolvedObjectType.itableOffsetToIndex(offset);
        InterpreterResolvedJavaMethod target = checkDispatchTarget(seedMethod, peekAtInterpreterVTable(getInterpreterObjectType(receiverClass), index));
        return invokeResolvedTarget(target, calleeArgs, stayInInterpreter, trace);
    }

    @AlwaysInline("Fold tracing in the dispatch entries")
    private static void traceInvocation(InterpreterResolvedJavaMethod seedMethod, CallKind callKind, boolean trace) {
        if (trace) {
            forceTraceInterpreter().string("Dispatching ").string(callKind.toString()).string(" invocation for seed: ").string(seedMethod.toString()).newline();
        }
    }

    @AlwaysInline("Keep resolved invocation handling consistent across dispatch entries")
    private static Object invokeResolvedTarget(InterpreterResolvedJavaMethod target, Object[] calleeArgs, boolean stayInInterpreter, boolean trace) {
        int executionKind = target.getExecutionKind();
        boolean callRuntimeLoadedJNI = executionKind == InterpreterResolvedJavaMethod.EXECUTION_KIND_RUNTIME_NATIVE;

        // Next, determine whether the call should stay in interpreter or call the compiled target.
        /* Runtime bytecodes have only an interpreter stub, and bound intrinsics have no AOT entry. */
        boolean callAOTEntryPoint = !callRuntimeLoadedJNI &&
                        (trace || executionKind == InterpreterResolvedJavaMethod.EXECUTION_KIND_DEFAULT) &&
                        shouldCallAOTEntryPoint(stayInInterpreter, target, trace);

        /* arguments to Log methods might have side-effects */
        if (trace) {
            forceTraceInterpreter()
                            .string(" -> calling (")
                            .string(callRuntimeLoadedJNI ? "jni" : (callAOTEntryPoint ? "compiled" : "interp")).string(") ")
                            .string(target.hasNativeEntryPoint() ? "(compiled entry available) " : "");
            if (target.hasNativeEntryPoint()) {
                Log.log().string("(addr: ").hex(target.getNativeEntryPoint()).string(" ) ");
            }
            Log.log().string(target.getDeclaringClass().getName())
                            .string("::").string(target.getName())
                            .string(target.getSignature().toMethodDescriptor())
                            .newline();
        }

        // All done, we can do the call.
        try {
            if (callRuntimeLoadedJNI) {
                return Interpreter.JNIDowncallRoot.execute(target, calleeArgs);
            } else if (callAOTEntryPoint) {
                return InterpreterStubSection.leaveInterpreter(target.getNativeEntryPoint(), target, calleeArgs);
            } else if (SubstrateOptions.useRistretto() && RistrettoInterpreterSupport.singleton().needsCompiledEntryLookup(target)) {
                return InterpreterStubSection.call(target, calleeArgs, false);
            }
            return Interpreter.execute(target, calleeArgs);
        } catch (Throwable t) {
            throw SemanticJavaException.raiseInlined(t);
        }
    }

    @NeverInline("Keep class initialization and dynamic lookup out of direct calls")
    private static InterpreterResolvedJavaMethod resolveCallSiteTarget(InterpreterResolvedJavaMethod seedMethod, Object[] calleeArgs, CallKind callKind, boolean trace) {
        boolean isVirtual = callKind.hasLookup();
        if (callKind.isStatic()) {
            InterpreterUtil.guarantee(seedMethod.isStatic(), "Statically calling a non-static method: %s", seedMethod);
            ensureClassInitialized(seedMethod.getDeclaringClass());
            return seedMethod;
        } else if (isVirtual && seedMethod.hasDispatchIndex()) {
            InterpreterUtil.guarantee(
                            // Ensure itable lookup happens only for interface method seeds.
                            callKind != CallKind.ITABLE_LOOKUP || seedMethod.getDeclaringClass().isInterface(),
                            "Wrong call kind (%s) for the given method: %s", callKind.toString(), seedMethod);
            Class<?> receiverClass = calleeArgs[0].getClass();
            if (receiverClass.isArray()) {
                // Arrays do not have a vtable
                return seedMethod;
            } else {
                return checkDispatchTarget(seedMethod, peekAtInterpreterVTable(seedMethod.getDeclaringClass(), receiverClass, seedMethod.getVTableIndex(), callKind == CallKind.ITABLE_LOOKUP));
            }
        } else if (isVirtual && seedMethod.isDevirtualized()) {
            InterpreterResolvedJavaMethod target = checkDispatchTarget(seedMethod, seedMethod.devirtualizationTarget());
            if (trace) {
                forceTraceInterpreter().string("found devirtualized target: ").string(target.toString()).newline();
            }
            return target;
        } else {
            InterpreterUtil.guarantee(!isVirtual, "Unable to perform a virtual dispatch for method: %s", seedMethod);
            return seedMethod;
        }
    }

    private static InterpreterResolvedJavaMethod checkDispatchTarget(InterpreterResolvedJavaMethod seedMethod, InterpreterResolvedJavaMethod target) {
        InterpreterUtil.guarantee(target.getSymbolicName() == seedMethod.getSymbolicName() && target.getSymbolicSignature() == seedMethod.getSymbolicSignature(),
                        "Erroneous dispatching for seed: %s%n  With dispatch index: %s%n  Resulted in : %s", seedMethod, seedMethod.getVTableIndex(), target);
        return target;
    }

    static boolean canInvoke(InterpreterResolvedJavaMethod target) {
        return target instanceof CremaResolvedJavaMethod && target.isNative() || canBeInterpreterInvoked(target) || canBeAOTCalled(target);
    }

    private static boolean canBeInterpreterInvoked(InterpreterResolvedJavaMethod target) {
        return target.hasBytecodes() ||
                        (RuntimeClassLoading.isSupported() && target.isSignaturePolymorphicIntrinsic());
    }

    private static boolean canBeAOTCalled(InterpreterResolvedJavaMethod target) {
        return target.hasNativeEntryPoint() &&
                        target.getNativeEntryPoint().isNonNull() &&
                        !target.getNativeEntryPoint().equal(InterpreterKnownCompiledEntryPoints.getMethodNotCompiledHandler());
    }

    @AlwaysInline("Fold invocation tracing in the dispatch entry")
    private static boolean shouldCallAOTEntryPoint(boolean stayInInterpreter, InterpreterResolvedJavaMethod target, boolean trace) {
        boolean canBeInterpreterInvoked = canBeInterpreterInvoked(target);
        boolean canBeAOTCalled = canBeAOTCalled(target);

        if (!canBeInterpreterInvoked && !canBeAOTCalled) {
            String source;
            String reason = "Unable to call method because it can neither be interpreted, nor does it have a valid native entry point.";

            if (target instanceof CremaResolvedJavaMethodImpl) {
                source = "runtime-loaded";
                assert !target.isNative() : "Shouldn't be called for native methods.";
            } else {
                source = "AOT";
                String dotPkg = target.getDeclaringClass().getHub().getPackageName();
                if (!target.getDeclaringClass().getHub().isPreserved()) {
                    reason = MetadataUtil.fmt("Class %s was not preserved during image build.%nConsider using '-H:Preserve=package=%s'.", target.getDeclaringClass().toClassName(), dotPkg);
                }
                if (target.getNativeEntryPoint().equal(InterpreterKnownCompiledEntryPoints.getMethodNotCompiledHandler())) {
                    reason = MetadataUtil.fmt(
                                    "Trying to dispatch to compiled code for AOT method %s but it was not compiled because it was not seen as reachable by analysis.%nConsider using '-H:Preserve=package=%s'",
                                    target, dotPkg);
                }
            }
            InterpreterUtil.guarantee(false, "Unable to call %s method: %s%n%s", source, target, reason);
        }

        if (!canBeInterpreterInvoked) {
            // No valid interpretation target: Unconditional call to compiled target.
            if (trace) {
                forceTraceInterpreter().string("No valid interpretation target, calling compiled target");
                if (stayInInterpreter) {
                    Log.log().string(" (Unable to enforce stay in interpreter)");
                }
                Log.log().string(".").newline();
            }
            return true;
        } else if (!canBeAOTCalled) {
            if (trace) {
                forceTraceInterpreter().string("Invalid native entry point: invoking in interpreter.").newline();
            }
            return false;
        } else if (stayInInterpreter) {
            // Follow the caller's requirement or debugger hint.
            if (trace) {
                forceTraceInterpreter().string("'stayInInterpreter' set to true: invoking in interpreter.").newline();
            }
            return false;
        } else {
            // No more unconditional requirements. Use heuristics.
            if (target instanceof CremaResolvedJavaMethodImpl) {
                if (trace) {
                    forceTraceInterpreter().string("Runtime-loaded method detected: invoking in interpreter.").newline();
                }
                /*
                 * This is a runtime-loaded class. While there exists a valid AOT entry point (the
                 * function pointer we insert in the SVM vtable), it is merely a stub calling back
                 * into the interpreter.
                 */
                return false;
            } else {
                if (trace) {
                    forceTraceInterpreter().string("Defaulting to calling compiled target.").newline();
                }
                // Otherwise prefer calling optimized code.
                return true;
            }
        }
    }

    public static Object nullCheck(Object value) throws SemanticJavaException {
        if (GraalDirectives.injectBranchProbability(GraalDirectives.SLOWPATH_PROBABILITY, value == null)) {
            throw SemanticJavaException.raiseNullPointerException();
        }
        return value;
    }
}
