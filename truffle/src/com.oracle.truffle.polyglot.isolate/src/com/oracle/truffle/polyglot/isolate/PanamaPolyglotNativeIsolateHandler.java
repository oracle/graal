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
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.List;

import org.graalvm.nativebridge.NativeIsolateConfig;
import org.graalvm.nativebridge.PanamaNativeIsolateHandler;
import org.graalvm.nativebridge.PanamaUtil;

@SuppressWarnings("restricted")
final class PanamaPolyglotNativeIsolateHandler implements PanamaNativeIsolateHandler {

    static final MethodHandle CREATE_ISOLATE;
    static final MethodHandle TEAR_DOWN_ISOLATE;

    static {
        Linker linker = Linker.nativeLinker();
        CREATE_ISOLATE = linker.downcallHandle(FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        TEAR_DOWN_ISOLATE = linker.downcallHandle(FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG));
    }

    PanamaPolyglotNativeIsolateHandler() {
    }

    @Override
    @SuppressWarnings("unchecked")
    public long createIsolate(NativeIsolateConfig config, SymbolLookup lookup) {
        MemorySegment create = PanamaUtil.findSymbol(lookup, "Panama_com_oracle_truffle_polyglot_isolate_PanamaPolyglotNativeIsolateHandler_createIsolate");
        int isolationDomain = (int) config.getNativeIsolateHandlerOption(PolyglotNativeIsolateHandler.ISOLATION_DOMAIN);
        List<String> args = (List<String>) config.getNativeIsolateHandlerOption(PolyglotNativeIsolateHandler.ARGUMENTS);
        try (Arena locals = Arena.ofConfined()) {
            int optionsCount = args == null ? 0 : args.size();
            MemorySegment options = MemorySegment.NULL;
            if (optionsCount != 0) {
                options = locals.allocate(ValueLayout.ADDRESS, optionsCount);
                for (int i = 0; i < optionsCount; i++) {
                    options.setAtIndex(ValueLayout.ADDRESS, i, locals.allocateFrom(args.get(i)));
                }
            }
            MemorySegment isolateThread = locals.allocate(ValueLayout.ADDRESS);
            MemorySegment errorDescription = locals.allocate(ValueLayout.ADDRESS);
            int status;
            try {
                status = (int) CREATE_ISOLATE.invokeExact(create, isolationDomain, options, optionsCount, isolateThread, errorDescription);
            } catch (Throwable e) {
                throw PanamaUtil.handleInvokeException(e);
            }
            if (status != 0) {
                MemorySegment description = errorDescription.get(ValueLayout.ADDRESS, 0);
                String message = description.equals(MemorySegment.NULL) ? null : description.reinterpret(Integer.MAX_VALUE).getString(0);
                throw PolyglotIsolateCreateException.create(status, message);
            }
            return isolateThread.get(ValueLayout.ADDRESS, 0).address();
        }
    }

    @Override
    public int tearDownIsolate(SymbolLookup lookup, long isolateAddress, long isolateThreadAddress) {
        MemorySegment teardown = PanamaUtil.findSymbol(lookup, "Panama_com_oracle_truffle_polyglot_isolate_PanamaPolyglotNativeIsolateHandler_tearDownIsolate");
        int res;
        try {
            res = (int) TEAR_DOWN_ISOLATE.invokeExact(teardown, isolateThreadAddress);
        } catch (Throwable e) {
            throw PanamaUtil.handleInvokeException(e);
        }
        return res;
    }

    @Override
    public long createIsolate(NativeIsolateConfig config) {
        throw new IllegalStateException("Not supported by Panama native isolate handler.");
    }

    @Override
    public int tearDownIsolate(long isolateAddress, long isolateThreadAddress) {
        throw new IllegalStateException("Not supported by Panama native isolate handler.");
    }
}
