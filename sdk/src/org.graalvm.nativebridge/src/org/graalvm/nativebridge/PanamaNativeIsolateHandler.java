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

import java.lang.foreign.SymbolLookup;

/**
 * A {@link NativeIsolateHandler} that can be used with the Panama transport. A custom
 * {@link GenerateHotSpotToNativeFactory#isolateHandler() isolate handler} must implement this
 * interface when the factory is generated with Panama support, that is, when it is compiled with
 * source level 22 or later.
 * <p>
 * The Panama transport is selected at runtime by supplying a {@link PanamaNativeIsolateConfig} to
 * the generated factory. With this configuration the factory calls
 * {@link #createIsolate(NativeIsolateConfig, SymbolLookup)} and
 * {@link #tearDownIsolate(SymbolLookup, long, long)}. Otherwise it uses the JNI transport and calls
 * the inherited {@link NativeIsolateHandler} methods.
 * <p>
 * The {@link SymbolLookup} passed to both methods is provided by the generated factory. When
 * supplied through {@link PanamaNativeIsolateConfig.Builder#libraryLookup(SymbolLookup)}, the lookup and
 * its backing resources remain caller-owned. Otherwise the factory loads the library using its
 * per-isolate arena. The lookup must remain valid from the
 * {@link #createIsolate(NativeIsolateConfig, SymbolLookup) createIsolate} call until
 * {@link #tearDownIsolate(SymbolLookup, long, long) tearDownIsolate} succeeds. The handler must not
 * use the lookup, or any symbol found by it, after a successful tear down.
 *
 * @see GenerateHotSpotToNativeFactory#isolateHandler()
 * @see GenerateNativeToNativeFactory#isolateHandler()
 */
public interface PanamaNativeIsolateHandler extends NativeIsolateHandler {

    /**
     * Creates and initializes a new isolate using the Panama transport, returning the isolate
     * thread address, or {@code 0} if the isolate cannot be created.
     *
     * @param config the isolate configuration
     * @param isolateLibrary the symbol lookup for the {@link NativeIsolateConfig#getIsolateLibrary()
     *            isolate library}
     */
    long createIsolate(NativeIsolateConfig config, SymbolLookup isolateLibrary);

    /**
     * Disposes of an isolate created by {@link #createIsolate(NativeIsolateConfig, SymbolLookup)}
     * and releases its resources. Returns {@code 0} on success or a non-zero value if an error
     * occurs. After a successful tear down, the generated factory releases its per-isolate arena,
     * including any factory-owned library mapping. A caller-supplied lookup and its backing
     * resources are not released by the factory.
     *
     * @param isolateLibrary the symbol lookup for the isolate library, the same instance passed to
     *            {@link #createIsolate(NativeIsolateConfig, SymbolLookup)}
     * @param isolateAddress the address of the isolate to dispose
     * @param isolateThreadAddress the address of the isolate thread of the thread shutting down the
     *            isolate
     */
    int tearDownIsolate(SymbolLookup isolateLibrary, long isolateAddress, long isolateThreadAddress);
}
