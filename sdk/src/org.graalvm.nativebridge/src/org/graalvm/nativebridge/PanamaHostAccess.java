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
 * The class contains both sides of the boundary. Instance methods are executed in the isolate and
 * call the host through upcall stubs. The static {@code stub} factory methods are executed in the
 * host when an isolate is created; they create the upcall stubs whose addresses are passed to the
 * isolate during its initialization.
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
     */
    public PanamaHostAccess(BinaryMarshaller<Throwable> throwableMarshaller,
                    MemorySegment lookupEndPoints, MemorySegment setIsolatePendingException, MemorySegment releaseObjectHandle) {
        this.throwableMarshaller = Objects.requireNonNull(throwableMarshaller, "ThrowableMarshaller must be non-null");
        this.lookupEndPoints = Objects.requireNonNull(lookupEndPoints, "LookupEndPoints must be non-null");
        this.setIsolatePendingException = Objects.requireNonNull(setIsolatePendingException, "SetPendingException must be non-null");
        this.releaseObjectHandle = Objects.requireNonNull(releaseObjectHandle, "ReleaseObjectHandle must be non-null");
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
            PanamaUtil.prepareStackForUpcall();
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
                PanamaUtil.prepareStackForExceptionUpcall();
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
            PanamaUtil.prepareStackForUpcall();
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
