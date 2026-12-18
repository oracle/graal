/*
 * Copyright (c) 2017, 2026, Oracle and/or its affiliates.
 *
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without modification, are
 * permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this list of
 * conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice, this list of
 * conditions and the following disclaimer in the documentation and/or other materials provided
 * with the distribution.
 *
 * 3. Neither the name of the copyright holder nor the names of its contributors may be used to
 * endorse or promote products derived from this software without specific prior written
 * permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS
 * OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF
 * MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE
 * COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE
 * GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED
 * AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED
 * OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.oracle.truffle.llvm.runtime;

import com.oracle.truffle.api.CallTarget;
import com.oracle.truffle.api.interop.ArityException;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.oracle.truffle.api.interop.UnsupportedTypeException;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.llvm.runtime.nodes.api.LLVMNode;
import com.oracle.truffle.llvm.runtime.types.FunctionType;
import com.oracle.truffle.llvm.runtime.types.Type;

/**
 * Base class for interacting with native code.
 */
public abstract class NativeContextExtension implements ContextExtension {

    public static class UnsupportedNativeTypeException extends Exception {

        private static final long serialVersionUID = 1L;

        // transient to shut up JDK19 warnings (this should never be serialized anyway)
        private final transient Type type;

        public UnsupportedNativeTypeException(Type type) {
            super("unsupported type " + type + " in native interop");
            this.type = type;
        }

        public Type getType() {
            return type;
        }
    }

    public static final class NativeLookupResult {
        private final Object object;

        public NativeLookupResult(Object object) {
            this.object = object;
        }

        public Object getObject() {
            return object;
        }
    }

    public static final class NativePointerIntoLibrary {
        private final long address;

        public NativePointerIntoLibrary(long address) {
            this.address = address;
        }

        public long getAddress() {
            return address;
        }
    }

    public abstract NativePointerIntoLibrary getNativeHandle(String name);

    public abstract CallTarget createNativeWrapperFactory(LLVMFunctionCode code, String backend);

    public abstract void addLibraryHandles(Object library);

    public abstract CallTarget parseNativeLibrary(String path, LLVMContext context) throws UnsatisfiedLinkError;

    public abstract NativeLookupResult getNativeFunctionOrNull(String name);

    public abstract static class WellKnownNativeFunctionNode extends LLVMNode {

        public final Object execute(Object... args) throws ArityException, UnsupportedMessageException, UnsupportedTypeException {
            return executeImpl(args);
        }

        protected abstract Object executeImpl(Object[] args) throws ArityException, UnsupportedMessageException, UnsupportedTypeException;
    }

    public abstract WellKnownNativeFunctionNode getWellKnownNativeFunction(String name, String signature);

    public static final class WellKnownNativeFunctionAndSignature {
        private final Object signature;
        private final Object function;
        private final Object boundSignature;

        public WellKnownNativeFunctionAndSignature(Object signature, Object function, Object boundSignature) {
            this.signature = signature;
            this.function = function;
            this.boundSignature = boundSignature;
        }

        public Object getSignature() {
            return signature;
        }

        public Object getFunction() {
            return function;
        }

        public Object getBoundSignature() {
            return boundSignature;
        }
    }

    public abstract WellKnownNativeFunctionAndSignature getWellKnownNativeFunctionAndSignature(String name, String signature);

    public abstract Object getNativeFunction(String name, String signature);

    public abstract Source getNativeSignatureSourceSkipStackArg(FunctionType type) throws UnsupportedNativeTypeException;

    public abstract String getNativeSignature(FunctionType type);

    public abstract Object createSignature(Source signatureSource);

    public abstract Object bindSignature(LLVMFunctionCode function, Source signatureSource);

    public abstract Object bindSignature(long fnPtr, Source signatureSource);

    private static final String OS_NAME = System.getProperty("os.name").toLowerCase();
    private static final boolean IS_WINDOWS = OS_NAME.contains("windows");
    private static final boolean IS_MAC = OS_NAME.contains("mac");

    /**
     * Whether the host is Windows. Callers that need to branch on native library loading
     * behaviour should use this rather than re-reading {@code os.name}, so that every such
     * decision agrees.
     */
    public static boolean isWindows() {
        return IS_WINDOWS;
    }

    public static String getNativeLibrary(String libname) {
        return getNativeLibraryPrefix() + libname + '.' + getNativeLibrarySuffix();
    }

    public static String getNativeLibraryVersioned(String libname, int version) {
        return getNativeLibraryPrefix() + libname + '.' + getNativeLibrarySuffixVersioned(version);
    }

    public static String getNativeLibraryPrefix() {
        if (IS_WINDOWS) {
            return "";
        } else {
            return "lib";
        }
    }

    public static String getNativeLibrarySuffix() {
        if (IS_MAC) {
            return "dylib";
        } else if (IS_WINDOWS) {
            return "dll";
        } else {
            return "so";
        }
    }

    public static String getNativeLibrarySuffixVersioned(int version) {
        if (IS_MAC) {
            return version + ".dylib";
        } else if (IS_WINDOWS) {
            // no version ATM
            return "dll";
        } else {
            return "so." + version;
        }
    }
}
