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
package org.graalvm.wasm.predefined.jsstring;

import java.util.Arrays;

import org.graalvm.wasm.ImportDescriptor;
import org.graalvm.wasm.WasmLanguage;
import org.graalvm.wasm.WasmModule;
import org.graalvm.wasm.constants.ImportIdentifier;
import org.graalvm.wasm.constants.Mutability;
import org.graalvm.wasm.exception.Failure;
import org.graalvm.wasm.exception.WasmException;
import org.graalvm.wasm.predefined.WasmBuiltin;
import org.graalvm.wasm.predefined.WasmBuiltinRootNode;
import org.graalvm.wasm.predefined.WasmBuiltinSet;
import org.graalvm.wasm.types.AbstractHeapType;
import org.graalvm.wasm.types.ArrayType;
import org.graalvm.wasm.types.DefinedType;
import org.graalvm.wasm.types.FunctionType;
import org.graalvm.wasm.types.NumberType;
import org.graalvm.wasm.types.PackedType;
import org.graalvm.wasm.types.ReferenceType;
import org.graalvm.wasm.types.ValueType;

public enum JSStringBuiltin implements WasmBuiltin {
    cast,
    test,
    fromCharCodeArray,
    intoCharCodeArray,
    fromCharCode,
    fromCodePoint,
    charCodeAt,
    codePointAt,
    length,
    concat,
    substring,
    equals,
    compare;

    @Override
    public WasmBuiltinSet set() {
        return JSStringBuiltinSet.INSTANCE;
    }

    @Override
    public String importName() {
        return name();
    }

    @Override
    public void validateImport(WasmModule module, ImportDescriptor descriptor) {
        if (descriptor.identifier() != ImportIdentifier.FUNCTION) {
            throw invalidImport(descriptor, "Recognized JS string builtins must be function imports.");
        }
        DefinedType definedType = module.importedFunction(descriptor).type();
        if (!isBuiltinDefinedType(definedType)) {
            throw invalidImport(descriptor, "Imported builtin function must have a final type without a supertype in a singleton recursion group.");
        }
        FunctionType type = definedType.asFunctionType();
        boolean valid = switch (this) {
            case cast -> hasSignature(type, new ValueType[]{ReferenceType.EXTERNREF}, new ValueType[]{nonNullExternRef()});
            case test, length -> hasSignature(type, new ValueType[]{ReferenceType.EXTERNREF}, new ValueType[]{NumberType.I32});
            case fromCharCode, fromCodePoint -> hasSignature(type, new ValueType[]{NumberType.I32}, new ValueType[]{nonNullExternRef()});
            case charCodeAt, codePointAt -> hasSignature(type, new ValueType[]{ReferenceType.EXTERNREF, NumberType.I32}, new ValueType[]{NumberType.I32});
            case concat -> hasSignature(type, new ValueType[]{ReferenceType.EXTERNREF, ReferenceType.EXTERNREF}, new ValueType[]{nonNullExternRef()});
            case substring -> hasSignature(type, new ValueType[]{ReferenceType.EXTERNREF, NumberType.I32, NumberType.I32}, new ValueType[]{nonNullExternRef()});
            case equals, compare -> hasSignature(type, new ValueType[]{ReferenceType.EXTERNREF, ReferenceType.EXTERNREF}, new ValueType[]{NumberType.I32});
            case fromCharCodeArray -> hasArraySignature(type, 0, new ValueType[]{null, NumberType.I32, NumberType.I32}, new ValueType[]{nonNullExternRef()});
            case intoCharCodeArray -> hasArraySignature(type, 1, new ValueType[]{ReferenceType.EXTERNREF, null, NumberType.I32}, new ValueType[]{NumberType.I32});
        };
        if (!valid) {
            throw invalidImport(descriptor, "Imported builtin function has an incorrect signature.");
        }
    }

    @Override
    public WasmBuiltinRootNode createRootNode(WasmLanguage language, WasmModule module) {
        return JSStringBuiltinRootNode.create(language, module, this);
    }

    private static ReferenceType nonNullExternRef() {
        return new ReferenceType(false, AbstractHeapType.EXTERN);
    }

    private static boolean hasSignature(FunctionType actual, ValueType[] params, ValueType[] results) {
        return Arrays.equals(actual.paramTypes(), params) && Arrays.equals(actual.resultTypes(), results);
    }

    private static boolean hasArraySignature(FunctionType actual, int arrayParameter, ValueType[] params, ValueType[] results) {
        if (actual.paramTypes().length != params.length || !Arrays.equals(actual.resultTypes(), results)) {
            return false;
        }
        for (int i = 0; i < params.length; i++) {
            if (i == arrayParameter) {
                if (!isJSStringArrayType(actual.paramTypes()[i])) {
                    return false;
                }
            } else if (!actual.paramTypes()[i].equals(params[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks for a nullable reference to {@code (array (mut i16))}, as required by the JS string
     * builtins. The array's defined type must be final, have no supertype, and belong to a singleton
     * recursion group; matching only the expanded array shape is not sufficient.
     */
    private static boolean isJSStringArrayType(ValueType valueType) {
        return valueType instanceof ReferenceType referenceType && referenceType.nullable() &&
                        referenceType.heapType() instanceof DefinedType definedType && isBuiltinDefinedType(definedType) &&
                        definedType.expand() instanceof ArrayType arrayType && arrayType.fieldType().mutability() == Mutability.MUTABLE &&
                        arrayType.fieldType().storageType() == PackedType.I16;
    }

    private static boolean isBuiltinDefinedType(DefinedType type) {
        return type.isFinal() && type.superType() == null && type.isInSingletonRecursionGroup();
    }

    private static WasmException invalidImport(ImportDescriptor descriptor, String message) {
        return WasmException.create(Failure.INVALID_JS_STRING_BUILTIN_SIGNATURE, message + " " + descriptor);
    }
}
