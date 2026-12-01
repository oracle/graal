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
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Reusable per-thread foreign memory for marshalling Panama calls.
 */
public final class MarshallingBuffers {

    private static final long MARSHALLING_BUFFER_SIZE = 4096;

    private final Arena arena;
    private final MemorySegment marshallingBuffer;
    private final MemorySegment marshallingResultLength;
    private boolean closed;

    MarshallingBuffers(Arena arena) {
        this.arena = arena;
        try {
            MemorySegment marshallingStorage = arena.allocate(MARSHALLING_BUFFER_SIZE + ValueLayout.JAVA_INT.byteSize(), ValueLayout.JAVA_INT.byteAlignment());
            this.marshallingBuffer = marshallingStorage.asSlice(0, MARSHALLING_BUFFER_SIZE);
            this.marshallingResultLength = marshallingStorage.asSlice(MARSHALLING_BUFFER_SIZE, ValueLayout.JAVA_INT.byteSize());
        } catch (Throwable t) {
            arena.close();
            throw t;
        }
    }

    /**
     * Returns the marshalling buffer for this acquisition. Do not use it after releasing the pair.
     *
     * @return the reusable marshalling buffer
     */
    public MemorySegment getMarshallingBuffer() {
        return marshallingBuffer;
    }

    /**
     * Returns storage for this acquisition's result length, sized and aligned for
     * {@link ValueLayout#JAVA_INT}. Do not use it after releasing the pair.
     *
     * @return the reusable result-length storage
     */
    public MemorySegment getMarshallingResultLength() {
        return marshallingResultLength;
    }

    synchronized void close() {
        if (!closed) {
            closed = true;
            arena.close();
        }
    }
}
