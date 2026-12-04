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

import org.graalvm.nativebridge.BinaryOutput.MemorySegmentBinaryOutput;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;

/**
 * A {@link SegmentAllocator} that frees its allocations on {@link #close()}, except those
 * explicitly {@linkplain #retain(MemorySegment) retained}. Unlike an {@link Arena}, the allocator
 * does not manage a segment scope. After memory is freed, neither the segment nor any view of it
 * may be used, even if its scope is still alive.
 * <p>
 * When a {@link MemorySegmentBinaryOutput} grows while marshalling a result, retain only the
 * final result before handing it to the caller. Closing the allocator then frees the discarded
 * buffers. If marshalling fails before the result is retained, closing frees all allocations.
 *
 * @see PanamaIsolateAccess#foreignSegmentAllocator()
 */
public interface RetainableSegmentAllocator extends SegmentAllocator, AutoCloseable {

    /**
     * Transfers ownership of the allocation at {@code segment}'s address to the caller, which is
     * then responsible for freeing it. A slice starting at the allocation's base address, such as
     * the result of {@link MemorySegmentBinaryOutput#getMemorySegment()}, retains the entire
     * allocation. If the allocator does not own an allocation at that address, this is a no-op.
     *
     * @param segment the segment to retain
     */
    void retain(MemorySegment segment);

    /**
     * Frees the allocations still owned by this allocator. Retained allocations are not freed.
     */
    @Override
    void close();
}
