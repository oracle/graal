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
package org.graalvm.nativebridge.processor;

import javax.lang.model.type.DeclaredType;

final class PanamaTypeCache extends NativeTypeCache {

    final DeclaredType arena;
    final DeclaredType functionDescriptor;
    final DeclaredType linker;
    final DeclaredType longBinaryOperator;
    final DeclaredType longUnaryOperator;
    final DeclaredType marshallingBuffers;
    final DeclaredType memorySegment;
    final DeclaredType memorySegmentBinaryInput;
    final DeclaredType memorySegmentBinaryOutput;
    final DeclaredType panamaEntryPoint;
    final DeclaredType panamaHSIsolate;
    final DeclaredType panamaHSPeer;
    final DeclaredType panamaHostAccess;
    final DeclaredType panamaIsolateAccess;
    final DeclaredType panamaNativeIsolate;
    final DeclaredType panamaNativeIsolateHandler;
    final DeclaredType panamaNativeIsolateThread;
    final DeclaredType panamaNativePeer;
    final DeclaredType panamaUtil;
    final DeclaredType pinnedObject;
    final DeclaredType retainableSegmentAllocator;
    final DeclaredType symbolLookup;
    final DeclaredType segmentAllocator;
    final DeclaredType valueLayout;

    PanamaTypeCache(NativeBridgeProcessor processor) {
        super(processor);
        this.arena = processor.getDeclaredType("java.lang.foreign.Arena");
        this.functionDescriptor = processor.getDeclaredType("java.lang.foreign.FunctionDescriptor");
        this.linker = processor.getDeclaredType("java.lang.foreign.Linker");
        this.longBinaryOperator = processor.getDeclaredType("java.util.function.LongBinaryOperator");
        this.longUnaryOperator = processor.getDeclaredType("java.util.function.LongUnaryOperator");
        this.marshallingBuffers = processor.getDeclaredType("org.graalvm.nativebridge.MarshallingBuffers");
        this.memorySegment = processor.getDeclaredType("java.lang.foreign.MemorySegment");
        this.memorySegmentBinaryInput = processor.getDeclaredType("org.graalvm.nativebridge.BinaryInput.MemorySegmentBinaryInput");
        this.memorySegmentBinaryOutput = processor.getDeclaredType("org.graalvm.nativebridge.BinaryOutput.MemorySegmentBinaryOutput");
        this.panamaEntryPoint = processor.getDeclaredType("org.graalvm.nativebridge.PanamaEntryPoint");
        this.panamaHSIsolate = processor.getDeclaredType("org.graalvm.nativebridge.PanamaHSIsolate");
        this.panamaHSPeer = processor.getDeclaredType("org.graalvm.nativebridge.PanamaHSPeer");
        this.panamaHostAccess = processor.getDeclaredType("org.graalvm.nativebridge.PanamaHostAccess");
        this.panamaIsolateAccess = processor.getDeclaredType("org.graalvm.nativebridge.PanamaIsolateAccess");
        this.panamaNativeIsolate = processor.getDeclaredType("org.graalvm.nativebridge.PanamaNativeIsolate");
        this.panamaNativeIsolateHandler = processor.getDeclaredType("org.graalvm.nativebridge.PanamaNativeIsolateHandler");
        this.panamaNativeIsolateThread = processor.getDeclaredType("org.graalvm.nativebridge.PanamaNativeIsolateThread");
        this.panamaNativePeer = processor.getDeclaredType("org.graalvm.nativebridge.PanamaNativePeer");
        this.panamaUtil = processor.getDeclaredType("org.graalvm.nativebridge.PanamaUtil");
        this.pinnedObject = processor.getDeclaredType("org.graalvm.nativeimage.PinnedObject");
        this.retainableSegmentAllocator = processor.getDeclaredType("org.graalvm.nativebridge.RetainableSegmentAllocator");
        this.symbolLookup = processor.getDeclaredType("java.lang.foreign.SymbolLookup");
        this.segmentAllocator = processor.getDeclaredType("java.lang.foreign.SegmentAllocator");
        this.valueLayout = processor.getDeclaredType("java.lang.foreign.ValueLayout");
    }
}
