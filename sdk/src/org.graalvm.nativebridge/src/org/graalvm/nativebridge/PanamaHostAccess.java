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
package org.graalvm.nativebridge;

import org.graalvm.nativebridge.BinaryOutput.CCharPointerBinaryOutput;
import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.c.CContext;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.c.type.WordPointer;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;

import java.lang.foreign.Arena;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;

import static org.graalvm.nativebridge.PanamaIsolateAccess.descriptorOf;

/**
 * Provides access to the host from a native image isolate using the Java foreign API. Its
 * counterpart, {@link PanamaIsolateAccess}, provides access to a native image isolate from the host.
 * <p>
 * The class contains both sides of the boundary. Instance methods and
 * {@link #prepareStackForUpcall()} are executed in the isolate and call the host through upcall
 * stubs. The static {@code stub} factory methods and {@link #isUpcallStackProbeRequired()} are
 * executed in the host when an isolate is created; their results are passed to the isolate during
 * its initialization.
 * <p>
 * The generated factory supplies the access object to {@link PanamaHSIsolate#create(PanamaHostAccess)}.
 * Use {@link PanamaHSIsolate#getHostAccess()} to retrieve it.
 */
@SuppressWarnings("restricted")
public final class PanamaHostAccess {

    private static final MethodHandle LOOKUP_END_POINTS = Linker.nativeLinker().downcallHandle(descriptorOf(EndPoint.LOOKUP_END_POINTS.type()));
    private static final MethodHandle SET_ISOLATE_PENDING_EXCEPTION = Linker.nativeLinker().downcallHandle(descriptorOf(EndPoint.SET_ISOLATE_PENDING_EXCEPTION.type()));
    private static final MethodHandle RELEASE_OBJECT_HANDLE = Linker.nativeLinker().downcallHandle(descriptorOf(EndPoint.RELEASE_OBJECT_HANDLE.type()));

    private static final int LOOKUP_FAILED = -1;

    /**
     * Size of the stack region below the caller's frame that {@link #prepareStackForUpcall()}
     * commits. It covers the default HotSpot stack shadow zone (8 pages on Windows AMD64, 12 pages
     * in debug builds) and the frames between the caller and the first Java frame of the upcall. A
     * shadow zone enlarged with {@code -XX:StackShadowPages} beyond 12 pages is not fully covered.
     */
    private static final int UPCALL_STACK_SIZE = 64 * 1024;

    /**
     * Stride of the stack probes, the Windows page size.
     */
    private static final int STACK_PROBE_STRIDE = 4096;

    /**
     * Size of the region at the end of the thread stack that the probe must not touch: the largest
     * guard region HotSpot allows on Windows AMD64. HotSpot places its red, yellow and reserved
     * zones at the end of the stack. Their flags {@code -XX:StackRedPages},
     * {@code -XX:StackYellowPages} and {@code -XX:StackReservedPages} are limited to at most 3, 8
     * and 10 pages of 4 KB, so the guard region never exceeds 84 KB whatever their values.
     */
    private static final int STACK_GUARD_SIZE = (3 + 8 + 10) * 4096;

    /**
     * Whether {@link #prepareStackForUpcall()} probes the stack. During isolate initialization,
     * the host supplies the result of {@link #isUpcallStackProbeRequired()}. Each isolate has a
     * single host access, so the value remains unchanged for the rest of the isolate's lifetime.
     */
    private static boolean upcallStackProbeRequired = true;

    private final BinaryMarshaller<Throwable> throwableMarshaller;

    private final MemorySegment lookupEndPoints;
    private final MemorySegment setIsolatePendingException;
    private final MemorySegment releaseObjectHandle;

    private final ThreadLocal<ForeignException> hostPendingException = new ThreadLocal<>();

    /**
     * Creates host access using the upcall stub addresses supplied by the host.
     *
     * @param throwableMarshaller the marshaller used to serialize and deserialize exceptions
     *            crossing the boundary
     * @param lookupEndPoints the address of the host
     *            {@link #lookupEndPointsStub(Arena) lookupEndPoints} upcall stub
     * @param setIsolatePendingException the address of the host
     *            {@link #setIsolatePendingExceptionStub(Arena) setIsolatePendingException} upcall
     *            stub
     * @param releaseObjectHandle the address of the host
     *            {@link #releaseObjectHandleStub(Arena) releaseObjectHandle} upcall stub
     * @param stackProbeRequired the value of {@link #isUpcallStackProbeRequired()} in the host
     */
    public PanamaHostAccess(BinaryMarshaller<Throwable> throwableMarshaller,
                    MemorySegment lookupEndPoints, MemorySegment setIsolatePendingException, MemorySegment releaseObjectHandle,
                    boolean stackProbeRequired) {
        this.throwableMarshaller = Objects.requireNonNull(throwableMarshaller, "ThrowableMarshaller must be non-null");
        this.lookupEndPoints = Objects.requireNonNull(lookupEndPoints, "LookupEndPoints must be non-null");
        this.setIsolatePendingException = Objects.requireNonNull(setIsolatePendingException, "SetPendingException must be non-null");
        this.releaseObjectHandle = Objects.requireNonNull(releaseObjectHandle, "ReleaseObjectHandle must be non-null");
        upcallStackProbeRequired = stackProbeRequired;
    }

    /**
     * Resolves the host end points of the service identified by {@code serviceId} and writes their
     * addresses into {@code handles}. The end points cannot be returned directly because an upcall
     * may return only a primitive value or a pointer, so the isolate passes a buffer which the host
     * fills in. The returned addresses must be cached by the caller; every call creates new upcall
     * stubs bound to the isolate lifetime.
     *
     * @param serviceId the id of the service to resolve
     * @param handles a buffer of at least {@code handlesLength} pointers to fill in
     * @param handlesLength the capacity of the {@code handles} buffer in pointers
     * @return the number of end point addresses written into {@code handles}
     * @throws IllegalStateException if the host failed to resolve the service end points
     */
    public int lookupEndPoints(int serviceId, MemorySegment handles, int handlesLength) {
        int count;
        try {
            prepareStackForUpcall();
            count = (int) LOOKUP_END_POINTS.invokeExact(lookupEndPoints, CurrentIsolate.getIsolate().rawValue(), serviceId, handles, handlesLength);
        } catch (Throwable e) {
            throw PanamaUtil.handleInvokeException(e);
        }
        if (count == LOOKUP_FAILED) {
            throw new IllegalStateException("The host failed to resolve the end points of the service " + serviceId + '.');
        }
        return count;
    }

    /**
     * Throws an exception raised by the host during the last upcall performed by the current
     * thread, if there is one, and clears it. Called in the isolate after each upcall into the
     * host. When no exception is pending the method returns normally.
     */
    public void rethrowHostPendingException() {
        ForeignException foreignException = hostPendingException.get();
        if (foreignException != null) {
            hostPendingException.remove();
            throw foreignException.throwOriginalException(PanamaHSIsolate.get(), throwableMarshaller);
        }
    }

    void setHostPendingExceptionImpl(ForeignException exception) {
        hostPendingException.set(exception);
    }

    /**
     * Records the {@code throwable} in the host as an exception raised by the isolate. Called in the
     * isolate when an exception escapes an entry point; the host rethrows it using
     * {@link PanamaNativeIsolateThread#rethrowIsolatePendingException()} after the foreign call returns. An
     * exception must never be thrown out of an entry point because that terminates the process.
     *
     * @param throwable the exception to transfer to the host
     */
    public void setIsolatePendingException(Throwable throwable) {
        CCharPointerBinaryOutput out = null;
        try {
            int size;
            MemorySegment target;
            try {
                int lengthEstimate = Math.min(throwableMarshaller.inferSize(throwable), PanamaIsolateAccess.INITIAL_MARSHALLING_BUFFER_SIZE);
                out = CCharPointerBinaryOutput.create(lengthEstimate);
                throwableMarshaller.write(out, throwable);
                size = out.getPosition();
                target = MemorySegment.ofAddress(out.getAddress().rawValue());
            } catch (Throwable t) {
                size = 0;
                target = MemorySegment.NULL;
            }
            try {
                prepareStackForExceptionUpcall();
                SET_ISOLATE_PENDING_EXCEPTION.invokeExact(setIsolatePendingException, CurrentIsolate.getIsolate().rawValue(), target, size);
            } catch (Throwable e) {
                throw PanamaUtil.handleInvokeException(e);
            }
        } finally {
            if (out != null) {
                out.close();
            }
        }
    }

    /**
     * Releases a handle to an object in the host heap, allowing the object to be collected. Called
     * in the isolate when the {@link PanamaHSPeer} owning the handle becomes unreachable.
     *
     * @param handle the host object handle to release
     */
    public boolean releaseObjectHandle(long handle) {
        try {
            prepareStackForUpcall();
            return (boolean) RELEASE_OBJECT_HANDLE.invokeExact(releaseObjectHandle, handle);
        } catch (Throwable e) {
            throw PanamaUtil.handleInvokeException(e);
        }
    }

    /**
     * Creates the upcall stub used by an isolate to resolve host service end points. Called by
     * the generated factory in the host when an isolate is created. The stub address is passed to the isolate during its
     * initialization.
     *
     * @param arena the arena the stub is allocated in. The stub stays valid until the arena is
     *            closed.
     * @return the address of the host end point lookup stub
     */
    public static MemorySegment lookupEndPointsStub(Arena arena) {
        return Linker.nativeLinker().upcallStub(EndPoint.LOOKUP_END_POINTS, descriptorOf(EndPoint.LOOKUP_END_POINTS.type()), arena);
    }

    /**
     * Creates the upcall stub used by an isolate to transfer an exception into the host. Called by
     * the generated factory in the host when an isolate is created. The stub address is passed to the isolate during its
     * initialization.
     *
     * @param arena the arena the stub is allocated in. The stub stays valid until the arena is
     *            closed.
     * @return the address of the exception transfer stub
     */
    public static MemorySegment setIsolatePendingExceptionStub(Arena arena) {
        /*
         * Initialize ForeignException now. When the host heap is exhausted, the end point falls
         * back to the preallocated ForeignException.MARSHALLING_FAILED, and initializing the class
         * at that point would allocate.
         */
        ForeignException.initialize();
        return Linker.nativeLinker().upcallStub(EndPoint.SET_ISOLATE_PENDING_EXCEPTION, descriptorOf(EndPoint.SET_ISOLATE_PENDING_EXCEPTION.type()), arena);
    }

    /**
     * Creates the upcall stub used by an isolate to release a host object handle. Called by
     * the generated factory in the host when an isolate is created. The stub address is passed to the isolate during its
     * initialization.
     *
     * @param arena the arena the stub is allocated in. The stub stays valid until the arena is
     *            closed.
     * @return the address of the host object handle release stub
     */
    public static MemorySegment releaseObjectHandleStub(Arena arena) {
        return Linker.nativeLinker().upcallStub(EndPoint.RELEASE_OBJECT_HANDLE, descriptorOf(EndPoint.RELEASE_OBJECT_HANDLE.type()), arena);
    }

    /**
     * Returns whether isolates must probe the stack before each upcall into this host, see
     * {@link #prepareStackForUpcall()}. Called by the generated factory in the host when an isolate
     * is created. The result is passed to the isolate during its initialization. Must be called in
     * the host: in the isolate, {@link Runtime#version()} is the version of the JDK the image was
     * built with.
     * <p>
     * The probe works around JDK-8394484, which is fixed in JDK 28. Earlier JDK versions are
     * treated as affected until the fix is backported to them.
     *
     * @return {@code true} if the host JDK is affected
     */
    public static boolean isUpcallStackProbeRequired() {
        return !ImageInfo.inImageRuntimeCode() && Runtime.version().feature() < 28;
    }

    /**
     * Prepares the stack of the current thread for an upcall into the host. Called in the isolate
     * immediately before each upcall stub invocation. Does nothing on platforms other than Windows,
     * and when the host JDK is not affected, see {@link #isUpcallStackProbeRequired()}.
     * <p>
     * Windows reserves a thread stack up front but commits it lazily, one page at a time. The page
     * just below the committed part is a guard page. Touching the guard page commits it, moves the
     * guard page one page down, and updates the stack limit recorded in the thread environment
     * block. Touching any page further down faults, so the stack must be touched in order, from
     * the top down.
     * <p>
     * Java code compiled by HotSpot does not touch the stack in order. On method entry it bangs the
     * stack once, a whole shadow zone below the stack pointer, and relies on the pages in between
     * being committed already. If they are not, the bang skips the guard page and faults. HotSpot
     * handles the fault by committing the memory directly, which does not update the stack limit
     * in the thread environment block. Windows then does not dispatch any later fault raised in a
     * frame below that limit to the exception handler of HotSpot, and the process is terminated.
     * <p>
     * A JNI upcall enters Java through {@code JavaCalls::call_helper}, which prevents this, while a
     * Panama upcall stub enters Java directly and does not. Before calling into Java,
     * {@code JavaCalls::call_helper} checks that the shadow zone fits on the stack and calls
     * {@code os::map_stack_shadow_pages}, which on Windows touches every page of the shadow zone
     * from the top down, so that Windows commits them through the guard page.
     * <p>
     * This method does the same for a Panama upcall: it touches the pages below the caller's frame
     * from the top down.
     * <p>
     * The stack overflow check of the caller's frame does not cover the touched pages, so this
     * method checks first that they fit on the stack above the HotSpot guard zones. If they do
     * not, there is not enough stack left for the upcall, and this method throws a
     * {@link StackOverflowError} in the isolate before touching any page.
     * <p>
     * TODO: GR-76181, JDK-8394484
     *
     * @throws StackOverflowError if there is not enough stack space for the upcall
     */
    public static void prepareStackForUpcall() {
        touchStackForUpcall(true);
    }

    /**
     * Best-effort variant of {@link #prepareStackForUpcall()} for the upcall that reports an
     * exception escaping an entry point to the host. It never throws: if the probe does not fit on
     * the stack, it touches only the pages that do. Unlike an ordinary upcall, the report has no
     * shallower frame to unwind to, and failing to deliver it terminates the process, so attempting
     * the upcall is never worse than giving up.
     */
    private static void prepareStackForExceptionUpcall() {
        touchStackForUpcall(false);
    }

    private static void touchStackForUpcall(boolean failIfNotFit) {
        if (ImageInfo.inImageRuntimeCode() && Platform.includedIn(Platform.WINDOWS.class) && upcallStackProbeRequired) {
            /*
             * This probe assumes its starting page is already committed or is the Windows guard
             * page. If a large Native Image frame has skipped the guard page, probing downward from
             * that frame cannot repair the gap (see GR-76181).
             * Volatile reads are neither removed nor reordered by the compiler, and unlike writes
             * they cannot corrupt live stack data when this method is inlined into a caller with a
             * large frame.
             */
            Pointer probeStart = StackValue.get(Long.BYTES);
            WordPointer stackLowLimit = StackValue.get(WordPointer.class);
            WordPointer stackHighLimit = StackValue.get(WordPointer.class);
            Kernel32.getCurrentThreadStackLimits(stackLowLimit, stackHighLimit);
            Pointer stackEnd = stackLowLimit.read();
            Pointer safeEnd = stackEnd.add(STACK_GUARD_SIZE);
            int probeSize = UPCALL_STACK_SIZE;
            if (probeStart.subtract(UPCALL_STACK_SIZE).belowThan(safeEnd)) {
                if (failIfNotFit) {
                    throw new StackOverflowError("Not enough stack space for an upcall into the host.");
                }
                probeSize = probeStart.aboveThan(safeEnd) ? (int) probeStart.subtract(safeEnd).rawValue() : -1;
            }
            for (int offset = 0; offset <= probeSize; offset += STACK_PROBE_STRIDE) {
                probeStart.readWordVolatile(-offset, LocationIdentity.ANY_LOCATION);
            }
        }
    }

    /**
     * Windows API functions used by {@link #prepareStackForUpcall()}.
     */
    @CContext(Kernel32.Directives.class)
    @Platforms(Platform.WINDOWS.class)
    private static final class Kernel32 {

        /**
         * Retrieves the boundaries of the stack reservation of the current thread. The function
         * neither blocks nor calls back to Java, so it is called without a thread state
         * transition.
         */
        @CFunction(value = "GetCurrentThreadStackLimits", transition = CFunction.Transition.NO_TRANSITION)
        static native void getCurrentThreadStackLimits(WordPointer lowLimit, WordPointer highLimit);

        static final class Directives implements CContext.Directives {

            @Override
            public boolean isInConfiguration() {
                return Platform.includedIn(Platform.WINDOWS.class);
            }
        }
    }

    /**
     * Transfers an exception raised by an isolate end point to its host caller.
     * <p>
     * Called in the isolate from an end point's catch block. After this method returns, the end
     * point returns normally, using a default result for non-void methods. The host caller rethrows
     * the pending exception through
     * {@link PanamaNativeIsolateThread#rethrowIsolatePendingException()}.
     * <p>
     * If notifying the host fails, this method throws an {@link InternalError} that must escape the
     * native entry point to trigger fatal exception handling rather than return an undefined
     * result. Failures while receiving an exception must instead be handled locally, without
     * initiating another transfer through this helper.
     *
     * @param exception the exception to transfer to the host
     * @throws InternalError if the host cannot be notified of the pending exception
     */
    public static void endPointException(Throwable exception) {
        try {
            PanamaHSIsolate.get().getHostAccess().setIsolatePendingException(exception);
        } catch (Throwable setPendingExceptionFailure) {
            // The caller cannot be notified, terminate the process rather than return an undefined result.
            InternalError fatal = new InternalError("Failed to pass an exception to the caller.", exception);
            fatal.addSuppressed(setPendingExceptionFailure);
            throw fatal;
        }
    }

    static final class EndPoint {

        private static final MethodHandle LOOKUP_END_POINTS = resolveMethod("lookupEndPoints", int.class, long.class, int.class, MemorySegment.class, int.class);
        private static final MethodHandle SET_ISOLATE_PENDING_EXCEPTION = resolveMethod("setIsolatePendingException", void.class, long.class, MemorySegment.class, int.class);
        private static final MethodHandle RELEASE_OBJECT_HANDLE = resolveMethod("releaseObjectHandle", boolean.class, long.class);

        @SuppressWarnings("unused")
        @PanamaEntryPoint
        static int lookupEndPoints(long isolateId, int serviceId, MemorySegment handles, int handlesLength) {
            try {
                PanamaNativeIsolate isolate = PanamaNativeIsolate.get(isolateId);
                PanamaIsolateAccess isolatedAccess = isolate.getIsolateAccess();
                MemorySegment[] stubs = isolatedAccess.lookupEndPoints(serviceId);
                if (stubs.length > handlesLength) {
                    return LOOKUP_FAILED;
                }
                MemorySegment target = handles.reinterpret(handlesLength * ValueLayout.ADDRESS.byteSize());
                for (int i = 0; i < stubs.length; i++) {
                    target.setAtIndex(ValueLayout.ADDRESS, i, stubs[i]);
                }
                return stubs.length;
            } catch (Throwable t) {
                return LOOKUP_FAILED;
            }
        }

        @SuppressWarnings("unused")
        @PanamaEntryPoint
        static void setIsolatePendingException(long isolateId, MemorySegment serializedException, int exceptionLength) {
            PanamaNativeIsolateThread isolateThread;
            try {
                isolateThread = (PanamaNativeIsolateThread) PanamaNativeIsolate.get(isolateId).getIsolateThread();
            } catch (Throwable t) {
                // The caller cannot be resolved.
                throw new InternalError("Failed to pass an exception to the caller.", t);
            }
            ForeignException exception;
            if (serializedException.address() == 0L) {
                exception = ForeignException.MARSHALLING_FAILED;
            } else {
                try {
                    exception = ForeignException.create(serializedException.reinterpret(exceptionLength).toArray(ValueLayout.JAVA_BYTE), ForeignException.HOST_TO_GUEST);
                } catch (Throwable t) {
                    /*
                     * Typically the host heap is exhausted. Pass the pre-allocated exception, which needs no allocation.
                     */
                    exception = ForeignException.MARSHALLING_FAILED;
                }
            }
            isolateThread.setIsolatePendingException(exception);
        }

        @SuppressWarnings("unused")
        @PanamaEntryPoint
        static boolean releaseObjectHandle(long objectHandle) {
            try {
                ReferenceHandles.remove(objectHandle);
                return true;
            } catch (Throwable t) {
                return false;
            }
        }

        private static MethodHandle resolveMethod(String name, Class<?> rType, Class<?>... parameterTypes) {
            try {
                return MethodHandles.lookup().findStatic(EndPoint.class, name, MethodType.methodType(rType, parameterTypes));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
