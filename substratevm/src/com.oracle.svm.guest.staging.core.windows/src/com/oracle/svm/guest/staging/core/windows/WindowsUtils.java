/*
 * Copyright (c) 2018, 2023, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.guest.staging.core.windows;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;
import static com.oracle.svm.core.annotate.RecomputeFieldValue.Kind.Custom;
import static com.oracle.svm.guest.staging.core.windows.headers.WinBase.INVALID_HANDLE_VALUE;

import java.io.FileDescriptor;

import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.c.struct.CPointerTo;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CIntPointer;
import org.graalvm.nativeimage.c.type.CLongPointer;
import org.graalvm.nativeimage.hosted.FieldValueTransformer;
import org.graalvm.word.PointerBase;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.guest.staging.c.function.CEntryPointActions;
import com.oracle.svm.guest.staging.core.graal.stackvalue.UnsafeStackValue;
import com.oracle.svm.guest.staging.core.handles.PrimitiveArrayView;
import com.oracle.svm.shared.util.BasedOnJDKFile;
import com.oracle.svm.guest.staging.core.windows.headers.FileAPI;
import com.oracle.svm.guest.staging.core.windows.headers.LibLoaderAPI;
import com.oracle.svm.guest.staging.core.windows.headers.WinBase;
import com.oracle.svm.guest.staging.core.windows.headers.WinBase.HANDLE;
import com.oracle.svm.guest.staging.core.windows.headers.WinBase.HMODULE;
import com.oracle.svm.guest.staging.core.windows.headers.WindowsLibC.WCharPointer;

public class WindowsUtils {

    @TargetClass(className = "java.lang.ProcessImpl")
    private static final class Target_java_lang_ProcessImpl {
        @Alias long handle;
    }

    public static int getpid(java.lang.Process process) {
        Target_java_lang_ProcessImpl processImpl = SubstrateUtil.cast(process, Target_java_lang_ProcessImpl.class);
        return com.oracle.svm.guest.staging.core.windows.headers.Process.NoTransitions.GetProcessId(Word.pointer(processImpl.handle));
    }

    @TargetClass(java.io.FileDescriptor.class)
    private static final class Target_java_io_FileDescriptor {
        /** Invalidates the standard FileDescriptors, which are allowed in the image heap. */
        static class InvalidHandleValueComputer implements FieldValueTransformer {
            @Override
            public Object transform(Object receiver, Object originalValue) {
                return -1L;
            }
        }

        @Alias @RecomputeFieldValue(kind = Custom, declClass = InvalidHandleValueComputer.class)//
        long handle;
    }

    public static void setHandle(FileDescriptor descriptor, HANDLE handle) {
        SubstrateUtil.cast(descriptor, Target_java_io_FileDescriptor.class).handle = handle.rawValue();
    }

    /** Return the error string for the last error, or a default message. */
    public static String lastErrorString(String defaultMsg) {
        int error = WinBase.GetLastError();
        return defaultMsg + " GetLastError: " + error;
    }

    /**
     * Low-level output of bytes already in native memory. This method is allocation free, so that
     * it can be used, e.g., in low-level logging routines.
     */
    public static boolean write(HANDLE handle, CCharPointer bytes, UnsignedWord length) {
        if (handle == INVALID_HANDLE_VALUE()) {
            return false;
        }

        CCharPointer curBuf = bytes;
        UnsignedWord curLen = length;
        while (curLen.notEqual(0)) {
            int writeSize = bytesToTransfer(curLen);
            CIntPointer bytesWritten = UnsafeStackValue.get(CIntPointer.class);
            int ret = FileAPI.WriteFile(handle, curBuf, writeSize, bytesWritten, Word.nullPointer());
            if (ret == 0) {
                return false;
            }

            int writtenCount = bytesWritten.read();
            if (writtenCount <= 0 || writtenCount > writeSize) {
                return false;
            }

            curBuf = curBuf.addressOf(writtenCount);
            curLen = curLen.subtract(writtenCount);
        }
        return true;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean writeUninterruptibly(HANDLE handle, CCharPointer bytes, UnsignedWord length) {
        if (handle == INVALID_HANDLE_VALUE()) {
            return false;
        }

        CCharPointer curBuf = bytes;
        UnsignedWord curLen = length;
        while (curLen.notEqual(0)) {
            int writeSize = bytesToTransfer(curLen);
            CIntPointer bytesWritten = UnsafeStackValue.get(CIntPointer.class);
            int ret = FileAPI.NoTransition.WriteFile(handle, curBuf, writeSize, bytesWritten, Word.nullPointer());
            if (ret == 0) {
                return false;
            }

            int writtenCount = bytesWritten.read();
            if (writtenCount <= 0 || writtenCount > writeSize) {
                return false;
            }

            curBuf = curBuf.addressOf(writtenCount);
            curLen = curLen.subtract(writtenCount);
        }
        return true;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static long readUninterruptibly(HANDLE handle, CCharPointer buffer, UnsignedWord length) {
        if (handle == INVALID_HANDLE_VALUE()) {
            return -1;
        }

        CIntPointer bytesRead = UnsafeStackValue.get(CIntPointer.class);
        if (FileAPI.NoTransition.ReadFile(handle, buffer, bytesToTransfer(length), bytesRead, Word.nullPointer()) == 0) {
            return -1;
        }
        return bytesRead.read();
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static int bytesToTransfer(UnsignedWord length) {
        return length.aboveThan(Integer.MAX_VALUE) ? Integer.MAX_VALUE : (int) length.rawValue();
    }

    public static boolean flush(HANDLE handle) {
        if (handle == INVALID_HANDLE_VALUE()) {
            return false;
        }
        return FileAPI.FlushFileBuffers(handle) != 0;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static boolean flushUninterruptibly(HANDLE handle) {
        if (handle == INVALID_HANDLE_VALUE()) {
            return false;
        }
        return FileAPI.NoTransition.FlushFileBuffers(handle) != 0;
    }

    private static double nanosPerCount = 0L;
    public static final long NANOSECS_PER_SEC = 1000000000L;
    public static final int NANOSECS_PER_MILLISEC = 1000000;

    /** Retrieve a nanosecond counter for elapsed time measurement. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-23+26/src/hotspot/os/windows/os_windows.cpp#L1089-L1096")
    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-23+26/src/hotspot/os/windows/os_windows.cpp#L1194-L1200")
    public static long getNanoCounter() {
        CLongPointer count = StackValue.get(CLongPointer.class);
        if (nanosPerCount == 0d) {
            int code = WinBase.QueryPerformanceFrequency(count);
            assert code != 0 : "QueryPerformanceFrequency failed.";
            long performanceFrequency = count.read();
            nanosPerCount = NANOSECS_PER_SEC / (double) performanceFrequency;
        }

        int code = WinBase.QueryPerformanceCounter(count);
        assert code != 0 : "QueryPerformanceCounter failed.";
        double current = count.read();
        return (long) (current * nanosPerCount);
    }

    /** Sentinel value denoting the uninitialized kernel handle. */
    public static final PointerBase UNINITIALIZED_HANDLE = Word.pointer(1);

    @CPointerTo(nameOfCType = "void*")
    public interface CFunctionPointerPointer<T extends CFunctionPointer> extends PointerBase {
        T read();

        void write(T value);
    }

    /** Sentinel value denoting the uninitialized pointer. */
    public static final PointerBase UNINITIALIZED_POINTER = Word.pointer(0xBAD);

    /**
     * Retrieves and caches the address of an exported function from an already loaded DLL if the
     * cached function pointer is {@linkplain #UNINITIALIZED_POINTER uninitialized}, otherwise it
     * returns the cached value.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static <T extends CFunctionPointer> T getAndCacheFunctionPointer(CFunctionPointerPointer<T> cachedFunctionPointer,
                    CCharPointer dllName, CCharPointer functionName) {
        T functionPointer = cachedFunctionPointer.read();
        if (functionPointer.equal(UNINITIALIZED_POINTER)) {
            functionPointer = getFunctionPointer(dllName, functionName, false);
            cachedFunctionPointer.write(functionPointer);
        }
        return functionPointer;
    }

    /** Retrieves the address of an exported function from an already loaded DLL. */
    @SuppressWarnings("unchecked")
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static <T extends CFunctionPointer> T getFunctionPointer(CCharPointer dllName, CCharPointer functionName, boolean failOnError) {
        PointerBase functionPointer = LibLoaderAPI.GetProcAddress(getDLLHandle(dllName), functionName);
        if (functionPointer.isNull() && failOnError) {
            CEntryPointActions.failFatally(WinBase.GetLastError(), functionName);
        }
        return (T) functionPointer;
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    private static HMODULE getDLLHandle(CCharPointer dllName) {
        HMODULE dllHandle = LibLoaderAPI.GetModuleHandleA(dllName);
        if (dllHandle.isNull()) {
            CEntryPointActions.failFatally(WinBase.GetLastError(), dllName);
        }
        return dllHandle;
    }

    /**
     * Returns a holder that exposes a {@linkplain WCharPointer WCharPointer} to a null-terminated
     * wide C string created from the given Java String.
     */
    public static WCharPointerHolder toWideCString(String javaString) {
        assert javaString != null;
        return new WCharPointerHolder(javaString);
    }

    /**
     * Holder for a null-terminated wide C string. The exposed {@linkplain WCharPointer
     * WCharPointer} remains valid only while this holder is open.
     */
    public static final class WCharPointerHolder implements AutoCloseable {
        private final PrimitiveArrayView wideCString;

        private WCharPointerHolder(String javaString) {
            /*
             * Windows wide C strings use UTF-16LE, matching Java char[]. So we add a trailing NUL
             * and then reinterpret the Java char[] as a wchar_t[].
             */
            int length = javaString.length();
            char[] chars = new char[length + 1]; // trailing NUL
            javaString.getChars(0, length, chars, 0);
            wideCString = PrimitiveArrayView.createForReading(chars);
        }

        /** Returns the pointer to the null-terminated wide C string. */
        public WCharPointer get() {
            return wideCString.addressOfArrayElement(0);
        }

        /** Invalidates the pointer. */
        @Override
        public void close() {
            wideCString.close();
        }
    }
}
