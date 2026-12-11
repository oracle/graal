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

import org.graalvm.jniutils.NativeBridgeSupport;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.UnmanagedMemory;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CCharPointerPointer;
import org.graalvm.word.PointerBase;
import org.graalvm.word.WordFactory;
import org.graalvm.nativebridge.BinaryOutput.MemorySegmentBinaryOutput;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * Provides access to a native image isolate from the host using the Java foreign API. Its
 * counterpart, {@link PanamaHostAccess}, provides access to the host from a native image isolate.
 * <p>
 * The class contains both sides of the boundary. Instance methods are executed in the host and call
 * the isolate through downcall handles bound to the isolate {@code @CEntryPoint} functions. The
 * nested end point methods are compiled into the isolate image and implement those functions.
 * <p>
 * Each {@link PanamaNativeIsolate} has an access object created before registration and available
 * through {@link PanamaNativeIsolate#getIsolateAccess()}. It also holds the isolate scoped
 * foreign resources, symbol lookup, and foreign call handles.
 */
@SuppressWarnings("restricted")
public final class PanamaIsolateAccess {

    static final int INITIAL_MARSHALLING_BUFFER_SIZE = 16 << 10;

    private static final MethodHandle FREE_FOREIGN_SEGMENT = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
    private static final MethodHandle FREE_FOREIGN_SEGMENTS = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
    private static final MethodHandle ALLOCATE_FOREIGN_SEGMENT = Linker.nativeLinker().downcallHandle(FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG));
    private static final MethodHandle SET_HOST_PENDING_EXCEPTION = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));

    private final PanamaNativeIsolate isolate;
    private final Arena upcallArena;
    private final SymbolLookup symbolLookup;
    private final IntFunction<MethodHandle[]> endPointHandles;
    private final BinaryMarshaller<Throwable> throwableMarshaller;

    private final MemorySegment allocateForeignSegment;
    private final MemorySegment freeForeignSegment;
    private final MemorySegment freeForeignSegments;
    private final MemorySegment setHostPendingException;
    private final Supplier<SegmentAllocator> foreignSegmentAllocatorSupplier;

    /**
     * Creates access to the isolate and resolves its native entry points without entering it.
     *
     * @param isolate the isolate to bind the created instance to
     * @param upcallArena the arena owning the host end point upcall stubs. It must not be closed before
     *            the isolate is torn down.
     * @param symbolLookup the symbol lookup for the isolate library. Its backing resources must
     *            remain alive until the isolate is torn down, independently of the upcall arena.
     * @param endPointHandles a function resolving the host end points of a bridged service by its
     *            service id. The returned handles are ordered as expected by the isolate side proxy
     *            of that service. The function is called lazily, when the isolate first uses the
     *            service, so the end points of services the isolate never calls are not resolved.
     * @param throwableMarshaller the marshaller used to serialize and deserialize exceptions
     *            crossing the boundary
     */
    public PanamaIsolateAccess(PanamaNativeIsolate isolate, Arena upcallArena, SymbolLookup symbolLookup,
                    IntFunction<MethodHandle[]> endPointHandles, BinaryMarshaller<Throwable> throwableMarshaller) {
        this.isolate = Objects.requireNonNull(isolate, "Isolate must be non-null");
        this.upcallArena = Objects.requireNonNull(upcallArena, "UpcallArena must be non-null");
        this.symbolLookup = Objects.requireNonNull(symbolLookup, "SymbolLookup must be non-null");
        this.endPointHandles = Objects.requireNonNull(endPointHandles, "EndPointHandles must be non-null");
        this.throwableMarshaller = Objects.requireNonNull(throwableMarshaller, "ThrowableMarshaller must be non-null");
        this.allocateForeignSegment = PanamaUtil.findSymbol(symbolLookup, "Panama_org_graalvm_nativebridge_PanamaIsolateAccess_00024EndPoint_allocateForeignSegment");
        this.freeForeignSegment = PanamaUtil.findSymbol(symbolLookup, "Panama_org_graalvm_nativebridge_PanamaIsolateAccess_00024EndPoint_freeForeignSegment");
        this.freeForeignSegments = PanamaUtil.findSymbol(symbolLookup, "Panama_org_graalvm_nativebridge_PanamaIsolateAccess_00024EndPoint_freeForeignSegments");
        this.setHostPendingException = PanamaUtil.findSymbol(symbolLookup, "Panama_org_graalvm_nativebridge_PanamaIsolateAccess_00024EndPoint_setHostPendingException");
        this.foreignSegmentAllocatorSupplier = this::foreignSegmentAllocator;
    }

    /**
     * Returns the isolate this instance is bound to.
     *
     * @return the native image isolate accessed by this instance
     */
    public PanamaNativeIsolate getIsolate() {
        return isolate;
    }

    /**
     * Returns the symbol lookup for the isolate library. Used to bind downcall handles for the
     * isolate entry points.
     *
     * @return the isolate library's symbol lookup
     */
    public SymbolLookup getSymbolLookup() {
        return symbolLookup;
    }

    /**
     * Allocates {@code size} bytes in the isolate unmanaged memory. The returned segment is owned by
     * the isolate and must be released either in the isolate by {@link UnmanagedMemory#free(PointerBase)},
     * or in host by {@link #freeForeignSegment(MemorySegment)}.
     *
     * @param size the number of bytes to allocate
     * @return a segment of {@code size} bytes, or {@link MemorySegment#NULL} if {@code size} is
     *         {@code 0}
     * @throws IllegalArgumentException if {@code size} is negative
     * @throws OutOfMemoryError if the isolate cannot allocate the memory
     */
    public MemorySegment allocateForeignSegment(long size) {
        if (size < 0) {
            throw new IllegalArgumentException("Invalid allocation size " + size);
        } else if (size == 0) {
            return MemorySegment.NULL;
        }
        MemorySegment segment;
        NativeIsolateThread thread = this.isolate.enter();
        try {
            segment = (MemorySegment) ALLOCATE_FOREIGN_SEGMENT.invokeExact(allocateForeignSegment, thread.getIsolateThreadId(), size);
        } catch (Throwable e) {
            throw PanamaUtil.handleInvokeException(e);
        } finally {
            thread.leave();
        }
        if (segment.address() == 0L) {
            throw new OutOfMemoryError("Cannot allocate isolate unmanaged memory of size " + size + "B");
        } else {
            return segment.reinterpret(size);
        }
    }

    /**
     * Creates an allocator for unmanaged memory in this isolate. The caller must close it on the
     * creating thread. Closing frees all allocations except those explicitly
     * {@linkplain RetainableSegmentAllocator#retain(MemorySegment) retained}. A retained allocation
     * must be freed by its new owner, using {@link #freeForeignSegment(MemorySegment)} on the host
     * or {@link UnmanagedMemory#free(PointerBase)} in the isolate.
     * <p>
     * The allocator supports only byte alignment {@code 1}; any other alignment results in
     * {@link IllegalArgumentException}. Allocating, retaining, or closing on another thread throws
     * {@link WrongThreadException}. Performing any of these operations after close on the creating
     * thread throws {@link IllegalStateException}.
     *
     * @return a new thread-confined allocator for the isolate's unmanaged memory
     */
    public RetainableSegmentAllocator foreignSegmentAllocator() {
        return new ForeignSegmentAllocator(this);
    }

    /**
     * Returns a cached supplier that creates a new {@link #foreignSegmentAllocator() foreign
     * segment allocator} on each call to {@link Supplier#get()}. When passed to
     * {@link BinaryOutput#create(Supplier, MemorySegment)}, the supplier is used only if the
     * output outgrows its initial segment. If an allocator is created, the caller must close it.
     *
     * @return the cached supplier of retainable segment allocators
     * @see MemorySegmentBinaryOutput#getAllocator()
     */
    public Supplier<SegmentAllocator> foreignSegmentAllocatorSupplier() {
        return foreignSegmentAllocatorSupplier;
    }

    /**
     * Releases a segment allocated in the isolate unmanaged memory, either by
     * {@link #allocateForeignSegment(long)} or by the isolate itself when returning a variable
     * sized result.
     * <p>
     * A segment with an address of {@code 0} ({@code NULL}) is a valid input, passing such a segment is a safe no-op.
     * </p>
     *
     * @param segment the segment to release, or a {@code NULL} segment which will be ignored
     */
    public void freeForeignSegment(MemorySegment segment) {
        if (segment.address() != 0L) {
            NativeIsolateThread thread = this.isolate.enter();
            try {
                FREE_FOREIGN_SEGMENT.invokeExact(freeForeignSegment, thread.getIsolateThreadId(), segment);
            } catch (Throwable e) {
                throw PanamaUtil.handleInvokeException(e);
            } finally {
                thread.leave();
            }
        }
    }

    private void freeForeignSegments(MemorySegment[] segments) {
        NativeIsolateThread thread = this.isolate.enter();
        try (Arena localArena = Arena.ofConfined()) {
            MemorySegment segmentArray = localArena.allocate(ValueLayout.ADDRESS, segments.length);
            for (int i = 0; i < segments.length; i++) {
                segmentArray.setAtIndex(ValueLayout.ADDRESS, i, segments[i]);
            }
            try {
                FREE_FOREIGN_SEGMENTS.invokeExact(freeForeignSegments, thread.getIsolateThreadId(), segmentArray, segments.length);
            } catch (Throwable e) {
                throw PanamaUtil.handleInvokeException(e);
            }
        } finally {
            thread.leave();
        }
    }

    /**
     * Records the {@code throwable} in the isolate as an exception raised by the host. Called in the
     * host when an exception escapes an end point invoked by the isolate; the isolate rethrows it
     * using {@link PanamaHostAccess#rethrowHostPendingException()} after the upcall returns. An
     * exception must never be thrown out of an upcall stub because that terminates the process.
     *
     * @param throwable the exception to transfer to the isolate
     */
    public void setHostPendingException(Throwable throwable) {
        NativeIsolateThread thread = this.isolate.enter();
        Arena localArena = null;
        try {
            int size;
            MemorySegment segment;
            try {
                // Allocates in the host heap, which may be exhausted. Fall back to a NULL segment.
                localArena = Arena.ofConfined();
                int estimatedSize = Math.min(throwableMarshaller.inferSize(throwable), INITIAL_MARSHALLING_BUFFER_SIZE);
                MemorySegmentBinaryOutput out = MemorySegmentBinaryOutput.create(localArena, estimatedSize);
                throwableMarshaller.write(out, throwable);
                size = out.getPosition();
                segment = out.getMemorySegment();
            } catch (Throwable t) {
                size = 0;
                segment = MemorySegment.NULL;
            }
            try {
                SET_HOST_PENDING_EXCEPTION.invokeExact(setHostPendingException, thread.getIsolateThreadId(), segment, size);
            } catch (Throwable e) {
                throw PanamaUtil.handleInvokeException(e);
            }
        } finally {
            try {
                if (localArena != null) {
                    localArena.close();
                }
            } finally {
                thread.leave();
            }
        }
    }

    /**
     * Transfers an exception raised by a host end point to the calling isolate.
     * <p>
     * Called in the host from an upcall end point's catch block. After this method returns, the end
     * point returns normally, using a default result for non-void methods. The isolate rethrows the
     * pending exception through {@link PanamaHostAccess#rethrowHostPendingException()}.
     * <p>
     * If notifying the isolate fails, this method throws an {@link InternalError} that must escape
     * the upcall stub to terminate the process rather than return an undefined result. Failures
     * while receiving an exception must instead be handled locally, without initiating another
     * transfer through this helper.
     *
     * @param isolateAddress the address of the isolate that invoked the host end point
     * @param exception the exception to transfer to the isolate
     * @throws InternalError if the isolate cannot be notified of the pending exception
     */
    public static void endPointException(long isolateAddress, Throwable exception) {
        try {
            PanamaNativeIsolate.get(isolateAddress).getIsolateAccess().setHostPendingException(exception);
        } catch (Throwable setPendingExceptionFailure) {
            // The caller cannot be notified, terminate the process rather than return an undefined result.
            InternalError fatal = new InternalError("Failed to pass an exception to the caller.", exception);
            fatal.addSuppressed(setPendingExceptionFailure);
            throw fatal;
        }
    }

    MemorySegment[] lookupEndPoints(int serviceId) {
        MethodHandle[] handles = endPointHandles.apply(serviceId);
        MemorySegment[] stubs = new MemorySegment[handles.length];
        Linker linker = Linker.nativeLinker();
        for (int i = 0; i < handles.length; i++) {
            stubs[i] = linker.upcallStub(handles[i], descriptorOf(handles[i].type()), upcallArena);
        }
        return stubs;
    }

    static FunctionDescriptor descriptorOf(MethodType type) {
        MemoryLayout[] parameters = new MemoryLayout[type.parameterCount()];
        for (int i = 0; i < parameters.length; i++) {
            parameters[i] = layoutOf(type.parameterType(i));
        }
        return type.returnType() == void.class ? FunctionDescriptor.ofVoid(parameters)
                        : FunctionDescriptor.of(layoutOf(type.returnType()), parameters);
    }

    private static MemoryLayout layoutOf(Class<?> type) {
        if (type == boolean.class) {
            return ValueLayout.JAVA_BOOLEAN;
        } else if (type == byte.class) {
            return ValueLayout.JAVA_BYTE;
        } else if (type == char.class) {
            return ValueLayout.JAVA_CHAR;
        } else if (type == short.class) {
            return ValueLayout.JAVA_SHORT;
        } else if (type == int.class) {
            return ValueLayout.JAVA_INT;
        } else if (type == long.class) {
            return ValueLayout.JAVA_LONG;
        } else if (type == float.class) {
            return ValueLayout.JAVA_FLOAT;
        } else if (type == double.class) {
            return ValueLayout.JAVA_DOUBLE;
        } else if (type == MemorySegment.class) {
            return ValueLayout.ADDRESS;
        } else {
            throw new IllegalArgumentException("Unsupported end point type " + type.getName() +
                            ". An end point may only use primitive types and MemorySegment.");
        }
    }

    @SuppressWarnings("unused")
    static final class EndPoint {

        @CEntryPoint(name = "Panama_org_graalvm_nativebridge_PanamaIsolateAccess_00024EndPoint_freeForeignSegment", include = NativeBridgeEnabled.class)
        static void freeForeignSegment(@CEntryPoint.IsolateThreadContext org.graalvm.nativeimage.IsolateThread thread,
                        CCharPointer segment) {
            UnmanagedMemory.free(segment);
        }

        @CEntryPoint(name = "Panama_org_graalvm_nativebridge_PanamaIsolateAccess_00024EndPoint_freeForeignSegments", include = NativeBridgeEnabled.class)
        static void freeForeignSegments(@CEntryPoint.IsolateThreadContext org.graalvm.nativeimage.IsolateThread thread,
                        CCharPointerPointer segments, int length) {
            for (int i = 0; i < length; i++) {
                UnmanagedMemory.free(segments.read(i));
            }
        }

        @CEntryPoint(name = "Panama_org_graalvm_nativebridge_PanamaIsolateAccess_00024EndPoint_allocateForeignSegment", include = NativeBridgeEnabled.class)
        static CCharPointer allocateForeignSegment(@CEntryPoint.IsolateThreadContext org.graalvm.nativeimage.IsolateThread thread,
                        long size) {
            try {
                return UnmanagedMemory.malloc(WordFactory.unsigned(size));
            } catch (OutOfMemoryError e) {
                return WordFactory.nullPointer();
            }
        }

        @CEntryPoint(name = "Panama_org_graalvm_nativebridge_PanamaIsolateAccess_00024EndPoint_setHostPendingException", include = NativeBridgeEnabled.class)
        static void setHostPendingException(@CEntryPoint.IsolateThreadContext IsolateThread thread,
                        CCharPointer serializedException, int exceptionLength) {
            try {
                ForeignException exception;
                if (serializedException.isNull()) {
                    exception = ForeignException.MARSHALLING_FAILED;
                } else {
                    exception = ForeignException.create(MemorySegment.ofAddress(serializedException.rawValue()).reinterpret(exceptionLength).toArray(ValueLayout.JAVA_BYTE),
                                    ForeignException.GUEST_TO_HOST);
                }
                PanamaHSIsolate.get().getHostAccess().setHostPendingExceptionImpl(exception);
            } catch (Throwable t) {
                try {
                    PanamaHSIsolate.get().getHostAccess().setHostPendingExceptionImpl(ForeignException.MARSHALLING_FAILED);
                } catch (Throwable setPendingExceptionFailure) {
                    InternalError fatal = new InternalError("Failed to pass an exception to the caller.", t);
                    fatal.addSuppressed(setPendingExceptionFailure);
                    throw fatal;
                }
            }
        }
    }

    private static final class NativeBridgeEnabled implements BooleanSupplier {

        @Override
        public boolean getAsBoolean() {
            return ImageSingletons.contains(NativeBridgeSupport.class);
        }
    }

    private static final class ForeignSegmentAllocator implements RetainableSegmentAllocator {

        private final PanamaIsolateAccess isolatedAccess;
        private final Thread owner;
        private final ArrayList<MemorySegment> allocatedSegments = new ArrayList<>();
        private boolean closed;

        private ForeignSegmentAllocator(PanamaIsolateAccess isolatedAccess) {
            this.isolatedAccess = Objects.requireNonNull(isolatedAccess, "Owner access must be non-null");
            this.owner = Thread.currentThread();
        }

        @Override
        public MemorySegment allocate(long byteSize, long byteAlignment) {
            checkOwnerThread();
            checkClosed();
            if (byteAlignment != 1) {
                throw new IllegalArgumentException("Unsupported alignment " + byteAlignment + ", supported value is only 1");
            }
            MemorySegment segment = isolatedAccess.allocateForeignSegment(byteSize);
            allocatedSegments.add(segment);
            return segment;
        }

        @Override
        public void retain(MemorySegment segment) {
            checkOwnerThread();
            checkClosed();
            allocatedSegments.remove(segment);
        }

        @Override
        public void close() {
            checkOwnerThread();
            checkClosed();
            int size = allocatedSegments.size();
            if (size == 1) {
                isolatedAccess.freeForeignSegment(allocatedSegments.getFirst());
            } else if (size > 1) {
                isolatedAccess.freeForeignSegments(allocatedSegments.toArray(MemorySegment[]::new));
            }
            allocatedSegments.clear();
            closed = true;
        }

        private void checkOwnerThread() {
            if (Thread.currentThread() != owner) {
                throw new WrongThreadException("Attempted access outside the allocator's owner thread");
            }
        }

        private void checkClosed() {
            if (closed) {
                throw new IllegalStateException("Allocator is already closed");
            }
        }
    }
}
