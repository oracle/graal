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

import java.util.Objects;
import java.util.function.Function;
import java.util.function.LongBinaryOperator;
import java.util.function.LongUnaryOperator;

/**
 * A native isolate accessed through the Java foreign function and memory API.
 */
public final class PanamaNativeIsolate extends NativeIsolate {

    private final BinaryMarshaller<Throwable> throwableMarshaller;
    private final PanamaIsolateAccess access;

    private PanamaNativeIsolate(long isolateId, NativeIsolateConfig config,
                    BinaryMarshaller<Throwable> throwableMarshaller,
                    LongUnaryOperator attachThread,
                    LongUnaryOperator detachThread,
                    LongBinaryOperator tearDown,
                    LongBinaryOperator releaseObjectHandle,
                    Function<PanamaNativeIsolate, PanamaIsolateAccess> accessFactory) {
        super(isolateId, attachThread, detachThread, tearDown, releaseObjectHandle,
                        config.getThreadLocalFactory().get(), config.getOnIsolateTearDownHook());
        this.throwableMarshaller = Objects.requireNonNull(throwableMarshaller, "ThrowableMarshaller must be non-null");
        this.access = Objects.requireNonNull(accessFactory.apply(this), "Access must be non-null");
        if (access.getIsolate() != this) {
            throw new IllegalArgumentException("Access belongs to a different isolate");
        }
    }

    /**
     * Creates and registers a Panama native isolate.
     *
     * @param isolateId the isolate address
     * @param config the isolate configuration
     * @param throwableMarshaller the non-null marshaller used to unmarshal exceptions raised by the
     *            isolate
     * @param attachThread the callback that attaches the current thread to the isolate
     * @param detachThread the callback that detaches the current thread from the isolate
     * @param tearDown the callback that tears down the isolate
     * @param releaseObjectHandle the callback that releases an isolate object handle
     * @param accessFactory creates access for the supplied isolate before registration. It must
     *            not enter or publish the isolate, or invoke callbacks into it.
     * @return the newly created isolate
     * @throws IllegalArgumentException if the factory returns access for another isolate
     * @throws IllegalStateException if an active isolate with {@code isolateId} already exists
     * @throws NullPointerException if the marshaller, access factory, or its result is {@code null}
     */
    public static PanamaNativeIsolate create(long isolateId, NativeIsolateConfig config,
                    BinaryMarshaller<Throwable> throwableMarshaller,
                    LongUnaryOperator attachThread,
                    LongUnaryOperator detachThread,
                    LongBinaryOperator tearDown,
                    LongBinaryOperator releaseObjectHandle,
                    Function<PanamaNativeIsolate, PanamaIsolateAccess> accessFactory) {
        PanamaNativeIsolate isolate = new PanamaNativeIsolate(isolateId, config, throwableMarshaller, attachThread, detachThread, tearDown, releaseObjectHandle, accessFactory);
        return registerIsolate(isolate);
    }

    /**
     * Returns the Panama native isolate with {@code isolateId}.
     *
     * @param isolateId the isolate address
     * @return the Panama native isolate
     * @throws IllegalStateException if no native isolate with the given id exists or that isolate
     *             does not use Panama
     */
    public static PanamaNativeIsolate get(long isolateId) {
        NativeIsolate isolate = NativeIsolate.get(isolateId);
        if (isolate instanceof PanamaNativeIsolate panamaIsolate) {
            return panamaIsolate;
        }
        throw new IllegalStateException("NativeIsolate for isolate 0x" + Long.toHexString(isolateId) + " does not use Panama.");
    }

    @Override
    public PanamaNativeIsolateThread enter() {
        return (PanamaNativeIsolateThread) enterImpl();
    }

    @Override
    public PanamaNativeIsolateThread tryEnter() {
        return (PanamaNativeIsolateThread) tryEnterImpl();
    }

    @Override
    PanamaNativeIsolateThread createIsolateThread(Thread thread, boolean nativeThread, long isolateThreadId) {
        return new PanamaNativeIsolateThread(thread, this, nativeThread, isolateThreadId);
    }

    /**
     * @return the native isolate access bound to this isolate
     */
    public PanamaIsolateAccess getIsolateAccess() {
        return access;
    }

    BinaryMarshaller<Throwable> getThrowableMarshaller() {
        return throwableMarshaller;
    }
}
