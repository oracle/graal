/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.polyglot.isolate;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodHandles.Lookup;
import java.lang.invoke.MethodType;
import java.util.Objects;

import org.graalvm.nativebridge.BinaryInput;
import org.graalvm.nativebridge.BinaryMarshaller;
import org.graalvm.nativebridge.BinaryOutput;
import org.graalvm.nativebridge.BinaryOutput.CCharPointerBinaryOutput;
import org.graalvm.nativebridge.BinaryOutput.MemorySegmentBinaryOutput;
import org.graalvm.nativebridge.ForeignObject;
import org.graalvm.nativebridge.MarshallingBuffers;
import org.graalvm.nativebridge.PanamaEntryPoint;
import org.graalvm.nativebridge.PanamaHSIsolate;
import org.graalvm.nativebridge.PanamaHSPeer;
import org.graalvm.nativebridge.PanamaHostAccess;
import org.graalvm.nativebridge.PanamaIsolateAccess;
import org.graalvm.nativebridge.PanamaNativeIsolate;
import org.graalvm.nativebridge.PanamaNativeIsolateThread;
import org.graalvm.nativebridge.PanamaNativePeer;
import org.graalvm.nativebridge.PanamaUtil;
import org.graalvm.nativebridge.Peer;
import org.graalvm.nativebridge.ReferenceHandles;
import org.graalvm.nativebridge.RetainableSegmentAllocator;
import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.UnmanagedMemory;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CIntPointer;
import org.graalvm.word.WordFactory;

import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.library.Message;

/**
 * Optimized {@link ReflectionLibraryDispatch} implementation that uses the Foreign Function and
 * Memory API for foreign isolate calls.
 */
final class PanamaReflectionLibrarySupport {

    private static final int HAS_PENDING_EXCEPTION = Integer.MIN_VALUE;
    private static final BinaryMarshaller<Throwable> THROWABLE_MARSHALLER = PolyglotMarshallerConfig.getInstance().lookupMarshaller(Throwable.class);
    private static final Message MESSAGE_AS_HOST_OBJECT = Message.resolveExact(InteropLibrary.class, "asHostObject", Object.class);

    private PanamaReflectionLibrarySupport() {
    }

    static ReflectionLibraryDispatch createOptimizedHostToGuestDispatch(ForeignContext context, ForeignReflectionLibraryDispatch base) {
        return new HostToGuestPanamaStartPoint(context, base);
    }

    static ReflectionLibraryDispatch createOptimizedGuestToHostDispatch(GuestContext context, ForeignReflectionLibraryDispatch dispatch, long hostStackSpaceHeadroom) {
        return new GuestToHostPanamaStartPoint(context, dispatch, hostStackSpaceHeadroom);
    }

    static MethodHandle[] panamaEndPointHandles() {
        return GuestToHostPanamaEndPoint.PANAMA_ENDPOINT_HANDLES;
    }

    @SuppressWarnings("unused")
    static BinaryOutput dispatch(int messageId, org.graalvm.nativebridge.ProcessIsolate processIsolate, BinaryInput binaryInput) {
        throw new UnsupportedOperationException("Panama reflection-library dispatch is not available for external isolates.");
    }

    @SuppressWarnings("restricted")
    private static final class HostToGuestPanamaStartPoint implements ForeignObject, ReflectionLibraryDispatch {

        private static final MethodHandle DISPATCH;

        static {
            DISPATCH = Linker.nativeLinker().downcallHandle(FunctionDescriptor.of(ValueLayout.ADDRESS,
                            ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        }

        private static final class ForeignMethods {

            final PanamaIsolateAccess isolatedAccess;
            final MemorySegment dispatch;

            ForeignMethods(PanamaNativeIsolate isolate) {
                isolatedAccess = isolate.getIsolateAccess();
                SymbolLookup lookup = isolatedAccess.getSymbolLookup();
                dispatch = PanamaUtil.findSymbol(lookup, "Panama_com_oracle_truffle_polyglot_isolate_PanamaReflectionLibrarySupport_00024HostToGuestPanamaStartPoint_dispatch");
            }
        }

        private final ForeignContext context;
        private final ForeignReflectionLibraryDispatch reflectionLibraryService;
        private final PanamaNativePeer peer;
        private final ForeignMethods foreignMethods;

        HostToGuestPanamaStartPoint(ForeignContext context, ForeignReflectionLibraryDispatch reflectionLibraryService) {
            this.context = context;
            this.reflectionLibraryService = Objects.requireNonNull(reflectionLibraryService, "reflectionLibraryService must be non-null");
            this.peer = (PanamaNativePeer) reflectionLibraryService.getPeer();
            this.foreignMethods = peer.getIsolate().getSingleton(ForeignMethods.class, (isolate) -> new ForeignMethods((PanamaNativeIsolate) isolate));
        }

        @Override
        public Peer getPeer() {
            return peer;
        }

        @Override
        public void setPeer(Peer newPeer) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void releaseReference(long handle) {
            reflectionLibraryService.releaseReference(handle);
        }

        @Override
        public Object dispatch(long objectHandle, int messageId, Object[] args) {
            PanamaNativeIsolate nativeIsolate = peer.getIsolate();
            PanamaNativeIsolateThread isolateThread = nativeIsolate.enter();
            try {
                MarshallingBuffers buffers = isolateThread.acquireMarshallingBuffers();
                MemorySegmentBinaryOutput out = null;
                try {
                    MemorySegment serializedArgs;
                    int serializedArgsCapacity;
                    int serializedArgsLength;
                    if (args.length > 0) {
                        out = BinaryOutput.create(Arena::ofConfined, buffers.getMarshallingBuffer());
                        BinaryProtocol.writeHostTypedValue(out, args, context.getGuestToHostReceiver());
                        serializedArgs = out.getMemorySegment();
                        serializedArgsCapacity = out.getCapacity();
                        serializedArgsLength = out.getPosition();
                    } else {
                        serializedArgs = buffers.getMarshallingBuffer();
                        serializedArgsCapacity = (int) serializedArgs.byteSize();
                        serializedArgsLength = 0;
                    }
                    MemorySegment serializedResultLength = buffers.getMarshallingResultLength();
                    serializedResultLength.set(ValueLayout.JAVA_INT, 0, 0);
                    MemorySegment serializedResult = MemorySegment.NULL;
                    try {
                        try {
                            serializedResult = (MemorySegment) DISPATCH.invokeExact(foreignMethods.dispatch, isolateThread.getIsolateThreadId(), peer.getHandle(), objectHandle,
                                            messageId, serializedArgs, serializedArgsCapacity, serializedArgsLength, serializedResultLength);
                        } catch (Throwable e) {
                            throw PanamaUtil.handleInvokeException(e);
                        }
                        int resultLength = serializedResultLength.get(ValueLayout.JAVA_INT, 0);
                        if (resultLength == HAS_PENDING_EXCEPTION) {
                            isolateThread.rethrowIsolatePendingException();
                            throw new IllegalStateException("The isolate reported a pending exception, but no pending exception is set.");
                        }
                        if (serializedResult.address() == 0) {
                            return null;
                        }
                        BinaryInput in = BinaryInput.create(serializedResult.reinterpret(resultLength));
                        boolean success = in.readBoolean();
                        if (success && MESSAGE_AS_HOST_OBJECT.getId() == messageId) {
                            return THROWABLE_MARSHALLER.read(nativeIsolate, in);
                        }
                        Object result = BinaryProtocol.readHostTypedValue(in, context);
                        if (success) {
                            return result;
                        }
                        throw throwUnchecked(RuntimeException.class, (Throwable) result);
                    } finally {
                        if (serializedResult.address() != serializedArgs.address()) {
                            foreignMethods.isolatedAccess.freeForeignSegment(serializedResult);
                        }
                    }
                } finally {
                    try {
                        if (out != null && out.getAllocator() instanceof Arena arena) {
                            arena.close();
                        }
                    } finally {
                        isolateThread.releaseMarshallingBuffers(buffers);
                    }
                }
            } finally {
                isolateThread.leave();
            }
        }
    }

    @SuppressWarnings({"unused", "restricted"})
    private static final class HostToGuestPanamaEndPoint {

        @CEntryPoint(name = "Panama_com_oracle_truffle_polyglot_isolate_PanamaReflectionLibrarySupport_00024HostToGuestPanamaStartPoint_dispatch", include = PolyglotIsolateGuestFeatureEnabled.class)
        static CCharPointer dispatch(@CEntryPoint.IsolateThreadContext long isolateThreadId, long objectReferencesHandle, long objectId, int messageId,
                        CCharPointer serializedArgs, int serializedArgsCapacity, int serializedArgsLength, CIntPointer serializedResultLength) {
            try {
                GuestObjectReferences guestObjectReferences = ReferenceHandles.resolve(objectReferencesHandle, GuestObjectReferences.class);
                Object[] args;
                if (serializedArgsLength != 0) {
                    BinaryInput in = BinaryInput.create(serializedArgs, serializedArgsLength);
                    args = (Object[]) BinaryProtocol.readGuestTypedValue(in, guestObjectReferences.guestContext);
                } else {
                    args = null;
                }
                boolean success = false;
                Object result;
                try {
                    result = guestObjectReferences.dispatch(objectId, messageId, args);
                    success = true;
                } catch (Throwable t) {
                    if (BinaryProtocol.isSupportedException(t)) {
                        result = t;
                    } else {
                        throw t;
                    }
                }
                if (result == null) {
                    return WordFactory.nullPointer();
                }
                // The result is written into the caller's marshalling buffer, it grows if needed.
                BinaryOutput.CCharPointerBinaryOutput out = BinaryOutput.CCharPointerBinaryOutput.create(serializedArgs, serializedArgsCapacity, false);
                try {
                    out.writeBoolean(success);
                    if (success && MESSAGE_AS_HOST_OBJECT.getId() == messageId) {
                        THROWABLE_MARSHALLER.write(out, (Throwable) result);
                    } else if (!success && result instanceof HSTruffleException hsTruffleException) {
                        BinaryProtocol.writeTruffleExceptionWithoutUnboxing(out, hsTruffleException, guestObjectReferences);
                    } else {
                        BinaryProtocol.writeGuestTypedValue(out, result, guestObjectReferences);
                    }
                    serializedResultLength.write(out.getPosition());
                    return out.getAddress();
                } catch (Throwable marshallerException) {
                    out.close();
                    throw marshallerException;
                }
            } catch (Throwable t) {
                serializedResultLength.write(HAS_PENDING_EXCEPTION);
                setIsolatePendingException(t);
                return WordFactory.nullPointer();
            }
        }
    }

    @SuppressWarnings("restricted")
    private static final class GuestToHostPanamaStartPoint implements ForeignObject, ReflectionLibraryDispatch {

        private static final int STATIC_BUFFER_SIZE = 4096;
        private static final int SERVICE_ID = PolyglotIsolateForeignFactoryGen.lookupServiceId(PanamaReflectionLibrarySupport.class);
        private static final MethodHandle DISPATCH;

        static {
            DISPATCH = Linker.nativeLinker().downcallHandle(FunctionDescriptor.of(ValueLayout.ADDRESS,
                            ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        }

        private static final class ForeignMethods {

            static ForeignMethods cache;

            final PanamaHostAccess hostAccess;
            final MemorySegment dispatch;

            ForeignMethods(PanamaHSIsolate isolate) {
                hostAccess = isolate.getHostAccess();
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment endPoints = arena.allocate(ValueLayout.ADDRESS);
                    int count = hostAccess.lookupEndPoints(SERVICE_ID, endPoints, 1);
                    if (count != 1) {
                        throw new IllegalStateException("The host returned " + count + " end points, expected 1");
                    }
                    dispatch = endPoints.get(ValueLayout.ADDRESS, 0);
                }
            }
        }

        private final GuestContext context;
        private final ForeignReflectionLibraryDispatch reflectionLibraryService;
        private final PanamaHSPeer peer;
        private final long hostStackSpaceHeadroom;
        private final ForeignMethods foreignMethods;

        GuestToHostPanamaStartPoint(GuestContext context, ForeignReflectionLibraryDispatch reflectionLibraryService, long hostStackSpaceHeadroom) {
            this.context = Objects.requireNonNull(context, "Context must be non-null");
            this.reflectionLibraryService = Objects.requireNonNull(reflectionLibraryService, "Dispatch must be non-null");
            this.peer = (PanamaHSPeer) reflectionLibraryService.getPeer();
            this.hostStackSpaceHeadroom = hostStackSpaceHeadroom;
            ForeignMethods localForeignMethods = ForeignMethods.cache;
            if (localForeignMethods == null) {
                localForeignMethods = ForeignMethods.cache = new ForeignMethods(peer.getIsolate());
            }
            this.foreignMethods = localForeignMethods;
        }

        @Override
        public Peer getPeer() {
            return peer;
        }

        @Override
        public void setPeer(Peer newPeer) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void releaseReference(long objectHandle) {
            reflectionLibraryService.releaseReference(objectHandle);
        }

        @Override
        public Object dispatch(long objectHandle, int messageId, Object[] args) {
            if (hostStackSpaceHeadroom != 0L && !StackPointerRetriever.fitsOnStack(hostStackSpaceHeadroom, PolyglotIsolateGuestSupport.getHostStackOverflowLimit())) {
                throw new StackOverflowError("Not enough stack space to perform a host call from isolated guest language.");
            }
            PanamaHostAccess.prepareStackForUpcall();
            CIntPointer serializedResultLength = StackValue.get(CIntPointer.class);
            CCharPointer staticBuffer = StackValue.get(STATIC_BUFFER_SIZE);
            CCharPointerBinaryOutput out = null;
            try {
                MemorySegment serializedArgs;
                int serializedArgsCapacity;
                int serializedArgsLength;
                if (args.length > 0) {
                    out = BinaryOutput.create(staticBuffer, STATIC_BUFFER_SIZE, false);
                    BinaryProtocol.writeGuestTypedValue(out, args, context.hostToGuestObjectReferences);
                    serializedArgs = MemorySegment.ofAddress(out.getAddress().rawValue());
                    serializedArgsCapacity = out.getCapacity();
                    serializedArgsLength = out.getPosition();
                } else {
                    serializedArgs = MemorySegment.ofAddress(staticBuffer.rawValue());
                    serializedArgsCapacity = STATIC_BUFFER_SIZE;
                    serializedArgsLength = 0;
                }
                MemorySegment serializedResult = MemorySegment.NULL;
                try {
                    try {
                        serializedResultLength.write(0);
                        serializedResult = (MemorySegment) DISPATCH.invokeExact(foreignMethods.dispatch, CurrentIsolate.getIsolate().rawValue(), peer.getHandle(), objectHandle,
                                        messageId, serializedArgs, serializedArgsCapacity, serializedArgsLength, MemorySegment.ofAddress(serializedResultLength.rawValue()));
                    } catch (Throwable e) {
                        throw PanamaUtil.handleInvokeException(e);
                    }
                    int resultLength = serializedResultLength.read();
                    if (resultLength == HAS_PENDING_EXCEPTION) {
                        foreignMethods.hostAccess.rethrowHostPendingException();
                        throw new IllegalStateException("The host reported a pending exception, but no pending exception is set.");
                    }
                    if (serializedResult.address() == 0) {
                        return null;
                    }
                    BinaryInput in = BinaryInput.create(WordFactory.pointer(serializedResult.address()), resultLength);
                    boolean success = in.readBoolean();
                    if (success && MESSAGE_AS_HOST_OBJECT.getId() == messageId) {
                        return THROWABLE_MARSHALLER.read(peer.getIsolate(), in);
                    }
                    Object result = BinaryProtocol.readGuestTypedValue(in, context);
                    if (success) {
                        return result;
                    }
                    throw throwUnchecked(RuntimeException.class, (Throwable) result);
                } finally {
                    if (serializedResult.address() != serializedArgs.address()) {
                        UnmanagedMemory.free(WordFactory.pointer(serializedResult.address()));
                    }
                }
            } finally {
                if (out != null) {
                    out.close();
                }
            }
        }
    }

    @SuppressWarnings({"unused", "restricted"})
    private static final class GuestToHostPanamaEndPoint {

        static final MethodHandle[] PANAMA_ENDPOINT_HANDLES;

        /**
         * A segment spanning the whole address space, used to write to a native address without
         * creating a new segment.
         */
        private static final MemorySegment ADDRESS_SPACE = MemorySegment.NULL.reinterpret(Long.MAX_VALUE);

        static {
            Lookup lookup = MethodHandles.lookup();
            try {
                PANAMA_ENDPOINT_HANDLES = new MethodHandle[]{
                                lookup.findStatic(GuestToHostPanamaEndPoint.class, "dispatch", MethodType.methodType(MemorySegment.class,
                                                long.class, long.class, long.class, int.class, MemorySegment.class, int.class, int.class, MemorySegment.class))
                };
            } catch (ReflectiveOperationException reflectiveException) {
                throw new RuntimeException(reflectiveException);
            }
        }

        @PanamaEntryPoint
        static MemorySegment dispatch(long isolateAddress, long objectReferencesHandle, long objectId, int messageId,
                        MemorySegment serializedArgs, int serializedArgsCapacity, int serializedArgsLength, MemorySegment serializedResultLength) {
            try {
                PanamaNativeIsolate nativeIsolate = PanamaNativeIsolate.get(isolateAddress);
                HostObjectReferences hostObjectReferences = ReferenceHandles.resolve(objectReferencesHandle, HostObjectReferences.class);
                Object[] args;
                if (serializedArgsLength != 0) {
                    MemorySegment serializedArgsReinterpreted = serializedArgs.reinterpret(serializedArgsLength);
                    BinaryInput in = BinaryInput.create(serializedArgsReinterpreted);
                    args = (Object[]) BinaryProtocol.readHostTypedValue(in, hostObjectReferences.foreignContext);
                } else {
                    args = null;
                }
                boolean success = false;
                Object result;
                try {
                    result = hostObjectReferences.dispatch(objectId, messageId, args);
                    success = true;
                } catch (Throwable t) {
                    if (BinaryProtocol.isSupportedException(t)) {
                        result = t;
                    } else {
                        throw t;
                    }
                }
                if (result == null) {
                    return MemorySegment.NULL;
                }
                MemorySegmentBinaryOutput out = null;
                MemorySegment serializedResult = MemorySegment.NULL;
                try {
                    PanamaIsolateAccess isolatedAccess = nativeIsolate.getIsolateAccess();
                    out = BinaryOutput.create(isolatedAccess.foreignSegmentAllocatorSupplier(), serializedArgs.reinterpret(serializedArgsCapacity));
                    out.writeBoolean(success);
                    if (success && MESSAGE_AS_HOST_OBJECT.getId() == messageId) {
                        THROWABLE_MARSHALLER.write(out, (Throwable) result);
                    } else {
                        BinaryProtocol.writeHostTypedValue(out, result, hostObjectReferences.foreignContext.getGuestToHostReceiver());
                    }
                    ADDRESS_SPACE.set(ValueLayout.JAVA_INT, serializedResultLength.address(), out.getPosition());
                    serializedResult = out.getMemorySegment();
                } finally {
                    if (out != null) {
                        SegmentAllocator allocator = out.getAllocator();
                        if (allocator instanceof RetainableSegmentAllocator retainableAllocator) {
                            retainableAllocator.retain(serializedResult);
                            retainableAllocator.close();
                        }
                    }
                }
                return serializedResult;
            } catch (Throwable t) {
                /*
                 * Write through the preallocated ADDRESS_SPACE segment, reinterpreting
                 * serializedResultLength allocates and fails when the host heap is exhausted.
                 */
                ADDRESS_SPACE.set(ValueLayout.JAVA_INT, serializedResultLength.address(), HAS_PENDING_EXCEPTION);
                setHostPendingException(isolateAddress, t);
                return MemorySegment.NULL;
            }
        }
    }

    private static void setIsolatePendingException(Throwable exception) {
        try {
            PanamaHSIsolate.get().getHostAccess().setIsolatePendingException(exception);
        } catch (Throwable setPendingExceptionFailure) {
            InternalError fatal = new InternalError("Failed to pass an exception to the caller.", exception);
            fatal.addSuppressed(setPendingExceptionFailure);
            throw fatal;
        }
    }

    private static void setHostPendingException(long isolateAddress, Throwable exception) {
        try {
            PanamaNativeIsolate.get(isolateAddress).getIsolateAccess().setHostPendingException(exception);
        } catch (Throwable setPendingExceptionFailure) {
            InternalError fatal = new InternalError("Failed to pass an exception to the caller.", exception);
            fatal.addSuppressed(setPendingExceptionFailure);
            throw fatal;
        }
    }

    @SuppressWarnings({"unchecked", "unused"})
    private static <T extends Throwable> T throwUnchecked(Class<T> exceptionClass, Throwable exception) throws T {
        throw (T) exception;
    }
}
