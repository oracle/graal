/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.nativebridge.processor.test.nativetonative;

import org.graalvm.nativebridge.ForeignObject;
import org.graalvm.nativebridge.GenerateHotSpotToNativeBridge;
import org.graalvm.nativebridge.GenerateHotSpotToNativeFactory;
import org.graalvm.nativebridge.GenerateNativeToNativeBridge;
import org.graalvm.nativebridge.GenerateNativeToNativeFactory;
import org.graalvm.nativebridge.NativeIsolateConfig;
import org.graalvm.nativebridge.PanamaNativeIsolateHandler;
import org.graalvm.nativebridge.processor.test.LocalService;
import org.graalvm.nativebridge.processor.test.Service;
import org.graalvm.nativebridge.processor.test.TestMarshallerConfig;

import java.lang.foreign.SymbolLookup;

@GenerateHotSpotToNativeFactory(marshallers = TestMarshallerConfig.class, initialService = MixedDifferentIsolateHandlerService.class, isolateHandler = IsolateHandlerImpl1.class)
@GenerateNativeToNativeFactory(marshallers = TestMarshallerConfig.class, initialService = MixedDifferentIsolateHandlerService.class, isolateHandler = IsolateHandlerImpl2.class)
final class MixedDifferentIsolateHandler {
}

@GenerateHotSpotToNativeBridge(factory = MixedDifferentIsolateHandler.class, implementation = LocalService.class)
@GenerateNativeToNativeBridge(factory = MixedDifferentIsolateHandler.class, implementation = LocalService.class)
abstract class MixedDifferentIsolateHandlerService implements ForeignObject, Service {
}

@GenerateHotSpotToNativeFactory(marshallers = TestMarshallerConfig.class, initialService = MixedDefaultHostHandlerService.class)
@GenerateNativeToNativeFactory(marshallers = TestMarshallerConfig.class, initialService = MixedDefaultHostHandlerService.class, isolateHandler = IsolateHandlerImpl1.class)
final class MixedDefaultHostHandler {
}

@GenerateHotSpotToNativeBridge(factory = MixedDefaultHostHandler.class, implementation = LocalService.class)
@GenerateNativeToNativeBridge(factory = MixedDefaultHostHandler.class, implementation = LocalService.class)
abstract class MixedDefaultHostHandlerService implements ForeignObject, Service {
}

@GenerateHotSpotToNativeFactory(marshallers = TestMarshallerConfig.class, initialService = MixedDefaultNativeHandlerService.class, isolateHandler = IsolateHandlerImpl1.class)
@GenerateNativeToNativeFactory(marshallers = TestMarshallerConfig.class, initialService = MixedDefaultNativeHandlerService.class)
final class MixedDefaultNativeHandler {
}

@GenerateHotSpotToNativeBridge(factory = MixedDefaultNativeHandler.class, implementation = LocalService.class)
@GenerateNativeToNativeBridge(factory = MixedDefaultNativeHandler.class, implementation = LocalService2.class)
abstract class MixedDefaultNativeHandlerService implements ForeignObject, Service {
}

final class IsolateHandlerImpl1 implements PanamaNativeIsolateHandler {

    @Override
    public long createIsolate(NativeIsolateConfig config) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int tearDownIsolate(long isolateAddress, long isolateThreadAddress) {
        throw new UnsupportedOperationException();
    }

    @Override
    public long createIsolate(NativeIsolateConfig config, SymbolLookup isolateLibrary) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int tearDownIsolate(SymbolLookup isolateLibrary, long isolateAddress, long isolateThreadAddress) {
        throw new UnsupportedOperationException();
    }
}

final class IsolateHandlerImpl2 implements PanamaNativeIsolateHandler {

    @Override
    public long createIsolate(NativeIsolateConfig config) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int tearDownIsolate(long isolateAddress, long isolateThreadAddress) {
        throw new UnsupportedOperationException();
    }

    @Override
    public long createIsolate(NativeIsolateConfig config, SymbolLookup isolateLibrary) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int tearDownIsolate(SymbolLookup isolateLibrary, long isolateAddress, long isolateThreadAddress) {
        throw new UnsupportedOperationException();
    }
}
