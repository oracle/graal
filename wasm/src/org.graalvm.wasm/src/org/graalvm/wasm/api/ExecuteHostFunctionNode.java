/*
 * Copyright (c) 2019, 2025, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.wasm.api;

import org.graalvm.wasm.WasmArguments;
import org.graalvm.wasm.WasmConstant;
import org.graalvm.wasm.WasmContext;
import org.graalvm.wasm.WasmFunction;
import org.graalvm.wasm.WasmFunctionInstance;
import org.graalvm.wasm.WasmInstance;
import org.graalvm.wasm.WasmLanguage;
import org.graalvm.wasm.exception.Failure;
import org.graalvm.wasm.exception.WasmException;
import org.graalvm.wasm.types.FunctionType;
import org.graalvm.wasm.types.NumberType;
import org.graalvm.wasm.types.ReferenceType;
import org.graalvm.wasm.types.ValueType;
import org.graalvm.wasm.types.VectorType;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.interop.ArityException;
import com.oracle.truffle.api.interop.InteropException;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.InvalidArrayIndexException;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.oracle.truffle.api.interop.UnsupportedTypeException;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.profiles.BranchProfile;

/**
 * Wrapper call target for executing imported host functions in the parent context.
 */
public final class ExecuteHostFunctionNode extends RootNode {
    private final FunctionType functionType;
    private final int functionIndex;
    private final BranchProfile errorBranch = BranchProfile.create();
    @Child private InteropLibrary functionInterop;
    @Child private InteropLibrary arrayInterop;
    @Child private InteropLibrary resultInterop;

    public ExecuteHostFunctionNode(WasmLanguage language, WasmFunction fn) {
        super(language);
        this.functionType = fn.type().asFunctionType();
        this.functionIndex = fn.index();
        this.functionInterop = InteropLibrary.getFactory().createDispatched(5);
        if (fn.resultCount() > 1) {
            this.arrayInterop = InteropLibrary.getFactory().createDispatched(5);
        }
    }

    @Override
    public Object execute(VirtualFrame frame) {
        assert WasmArguments.isValid(frame.getArguments());
        final WasmInstance instance = WasmArguments.getModuleInstance(frame.getArguments());

        // Imported executables come from the parent context
        Object[] arguments = WasmArguments.getArguments(frame.getArguments());
        try {
            Object result;
            WasmFunctionInstance functionInstance = instance.functionInstance(functionIndex);
            assert functionInstance.context() == WasmContext.get(null);
            Object executable = functionInstance.getImportedFunction();
            result = functionInterop.execute(executable, arguments);

            int resultCount = functionType.resultTypes().length;
            CompilerAsserts.partialEvaluationConstant(resultCount);
            if (resultCount == 0) {
                return WasmConstant.VOID;
            } else if (resultCount == 1) {
                return convertResult(result, functionType.resultTypes()[0]);
            } else {
                pushMultiValueResult(result, resultCount);
                return WasmConstant.MULTI_VALUE;
            }
        } catch (UnsupportedTypeException | UnsupportedMessageException | ArityException e) {
            errorBranch.enter();
            throw WasmException.format(Failure.UNSPECIFIED_TRAP, this, "Call failed: %s", getMessage(e));
        }
    }

    /**
     * Convert result to a WebAssembly value. Note: In most cases, the result values will already be
     * of the correct boxed type because they're already converted on the JS side, so we only need
     * to unbox and can forego InteropLibrary.
     */
    private Object convertResult(Object result, ValueType resultType) throws UnsupportedMessageException {
        CompilerAsserts.partialEvaluationConstant(resultType);
        if (resultType instanceof NumberType numberType) {
            return switch (numberType) {
                case I32 -> asInt(result);
                case I64 -> asLong(result);
                case F32 -> asFloat(result);
                case F64 -> asDouble(result);
            };
        } else if (resultType instanceof VectorType vectorType) {
            if (vectorType.matchesValue(result)) {
                return result;
            }
        } else if (((ReferenceType) resultType).matchesValue(result)) {
            return result;
        }
        errorBranch.enter();
        throw WasmException.create(Failure.TYPE_MISMATCH);
    }

    @ExplodeLoop
    private void pushMultiValueResult(Object result, int resultCount) {
        CompilerAsserts.partialEvaluationConstant(resultCount);
        if (!arrayInterop.hasArrayElements(result)) {
            errorBranch.enter();
            throw WasmException.create(Failure.UNSUPPORTED_MULTI_VALUE_TYPE);
        }
        try {
            final int size = (int) arrayInterop.getArraySize(result);
            if (size != resultCount) {
                errorBranch.enter();
                throw WasmException.create(Failure.INVALID_MULTI_VALUE_ARITY);
            }
            final var multiValueStack = WasmLanguage.get(this).multiValueStack();
            multiValueStack.resize(resultCount);
            final long[] primitiveMultiValueStack = multiValueStack.primitiveStack();
            final Object[] objectMultiValueStack = multiValueStack.objectStack();
            for (int i = 0; i < resultCount; i++) {
                ValueType resultType = functionType.resultTypes()[i];
                CompilerAsserts.partialEvaluationConstant(resultType);
                Object value = arrayInterop.readArrayElement(result, i);
                if (resultType instanceof NumberType numberType) {
                    primitiveMultiValueStack[i] = switch (numberType) {
                        case I32 -> asInt(value);
                        case I64 -> asLong(value);
                        case F32 -> Float.floatToRawIntBits(asFloat(value));
                        case F64 -> Double.doubleToRawLongBits(asDouble(value));
                    };
                    continue;
                } else if (resultType instanceof VectorType vectorType) {
                    if (vectorType.matchesValue(value)) {
                        objectMultiValueStack[i] = value;
                        continue;
                    }
                } else if (((ReferenceType) resultType).matchesValue(value)) {
                    objectMultiValueStack[i] = value;
                    continue;
                }
                errorBranch.enter();
                throw WasmException.create(Failure.INVALID_TYPE_IN_MULTI_VALUE);
            }
        } catch (UnsupportedMessageException | InvalidArrayIndexException e) {
            errorBranch.enter();
            throw WasmException.create(Failure.INVALID_TYPE_IN_MULTI_VALUE);
        }
    }

    private int asInt(Object result) throws UnsupportedMessageException {
        if (result instanceof Integer i) {
            return i;
        } else {
            return resultInterop().asInt(result);
        }
    }

    private long asLong(Object result) throws UnsupportedMessageException {
        if (result instanceof Long l) {
            return l;
        } else {
            return resultInterop().asLong(result);
        }
    }

    private float asFloat(Object result) throws UnsupportedMessageException {
        if (result instanceof Float f) {
            return f;
        } else {
            return resultInterop().asFloat(result);
        }
    }

    private double asDouble(Object result) throws UnsupportedMessageException {
        if (result instanceof Double d) {
            return d;
        } else {
            return resultInterop().asDouble(result);
        }
    }

    private InteropLibrary resultInterop() {
        InteropLibrary interop = resultInterop;
        if (interop == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            resultInterop = interop = insert(InteropLibrary.getFactory().createDispatched(5));
        }
        return interop;
    }

    @TruffleBoundary
    private static String getMessage(InteropException e) {
        return e.getMessage();
    }

    // TODO: Do we need the 3 overrides below?
    @Override
    public String getName() {
        return "wasm-function:execute";
    }

    @Override
    public String toString() {
        return getName();
    }

    @Override
    protected boolean isInstrumentable() {
        return false;
    }
}
