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

import java.lang.foreign.Arena;

/**
 * Represents an entered {@link PanamaNativeIsolate} thread. Each thread owns reusable storage for
 * marshalling calls to its isolate.
 */
public final class PanamaNativeIsolateThread extends NativeIsolateThread {

    private volatile MarshallingBuffers marshallingBuffers;
    private boolean cachedBuffersInUse;
    private boolean closed;
    private ForeignException pendingException;

    PanamaNativeIsolateThread(Thread thread, PanamaNativeIsolate isolate, boolean nativeThread, long isolateThreadId) {
        super(thread, isolate, nativeThread, isolateThreadId);
    }

    @Override
    public PanamaNativeIsolate getIsolate() {
        return (PanamaNativeIsolate) super.getIsolate();
    }

    /**
     * Acquires exclusive marshalling storage while this isolate thread is entered. Overlapping
     * calls receive separate storage, including a separate result-length slot.
     *
     * @return buffers to release on this thread before leaving the isolate
     * @see #releaseMarshallingBuffers(MarshallingBuffers)
     */
    public MarshallingBuffers acquireMarshallingBuffers() {
        assert verifyThread();
        if (cachedBuffersInUse) {
            return new MarshallingBuffers(Arena.ofConfined());
        }
        MarshallingBuffers result = marshallingBuffers;
        if (result == null) {
            synchronized (this) {
                if (closed) {
                    throw new IllegalStateException("Isolate thread " + this + " is already released.");
                }
                result = marshallingBuffers;
                if (result == null) {
                    result = new MarshallingBuffers(Arena.ofShared());
                    marshallingBuffers = result;
                }
            }
        }
        cachedBuffersInUse = true;
        return result;
    }

    /**
     * Returns cached storage to this thread or closes the temporary storage for an overlapping
     * call. Release each acquired pair exactly once, after decoding the result.
     *
     * @param buffers the buffers acquired from this isolate thread
     */
    public void releaseMarshallingBuffers(MarshallingBuffers buffers) {
        assert verifyThread();
        if (buffers == marshallingBuffers) {
            assert cachedBuffersInUse;
            cachedBuffersInUse = false;
        } else {
            buffers.close();
        }
    }

    /**
     * Throws an exception raised by the isolate during the last foreign call performed by the
     * current thread, if there is one, and clears it. Called in the host after each foreign call
     * into the isolate. When no exception is pending the method returns normally.
     */
    public void rethrowIsolatePendingException() {
        if (pendingException != null) {
            throw throwAndClearPendingException();
        }
    }

    private RuntimeException throwAndClearPendingException() {
        ForeignException foreignException = pendingException;
        pendingException = null;
        PanamaNativeIsolate isolate = getIsolate();
        throw foreignException.throwOriginalException(isolate, isolate.getThrowableMarshaller());
    }

    @Override
    synchronized void releaseResources() {
        closed = true;
        if (marshallingBuffers != null) {
            marshallingBuffers.close();
            marshallingBuffers = null;
        }
    }

    void setIsolatePendingException(ForeignException exception) {
        pendingException = exception;
    }
}
