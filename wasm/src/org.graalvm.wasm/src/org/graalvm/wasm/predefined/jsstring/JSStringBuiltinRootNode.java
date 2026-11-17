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

import org.graalvm.wasm.WasmArguments;
import org.graalvm.wasm.WasmConstant;
import org.graalvm.wasm.WasmContext;
import org.graalvm.wasm.WasmInstance;
import org.graalvm.wasm.WasmLanguage;
import org.graalvm.wasm.WasmModule;
import org.graalvm.wasm.array.WasmInt16Array;
import org.graalvm.wasm.exception.Failure;
import org.graalvm.wasm.exception.WasmException;
import org.graalvm.wasm.exception.WasmJsApiException;
import org.graalvm.wasm.predefined.WasmBuiltinRootNode;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.interop.InteropException;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.oracle.truffle.api.profiles.BranchProfile;
import com.oracle.truffle.api.strings.TruffleString;

/** Base class and factory for the operation-specific JS String builtin roots. */
abstract class JSStringBuiltinRootNode extends WasmBuiltinRootNode {
    private final JSStringBuiltin builtin;
    private final BranchProfile errorBranch = BranchProfile.create();

    private JSStringBuiltinRootNode(WasmLanguage language, WasmModule module, JSStringBuiltin builtin) {
        super(language, module);
        this.builtin = builtin;
    }

    static JSStringBuiltinRootNode create(WasmLanguage language, WasmModule module, JSStringBuiltin builtin) {
        return switch (builtin) {
            case cast -> new CastNode(language, module);
            case test -> new TestNode(language, module);
            case fromCharCodeArray -> new FromCharCodeArrayNode(language, module);
            case intoCharCodeArray -> new IntoCharCodeArrayNode(language, module);
            case fromCharCode -> new FromCharCodeNode(language, module);
            case fromCodePoint -> new FromCodePointNode(language, module);
            case charCodeAt -> new CharCodeAtNode(language, module);
            case codePointAt -> new CodePointAtNode(language, module);
            case length -> new LengthNode(language, module);
            case concat -> new ConcatNode(language, module);
            case substring -> new SubstringNode(language, module);
            case equals -> new EqualsNode(language, module);
            case compare -> new CompareNode(language, module);
        };
    }

    protected static Object argument(Object[] arguments, int index) {
        return WasmArguments.getArgument(arguments, index);
    }

    protected static int intArgument(Object[] arguments, int index) {
        return (int) argument(arguments, index);
    }

    protected final WasmInt16Array requireArray(Object value) {
        if (value == WasmConstant.NULL) {
            throw trap(Failure.NULL_ARRAY_REFERENCE);
        }
        if (!(value instanceof WasmInt16Array array)) {
            throw trap(Failure.CAST_FAILURE);
        }
        return array;
    }

    protected static int stringLength(TruffleString string) {
        return string.byteLength(TruffleString.Encoding.UTF_16) >> 1;
    }

    protected final void checkStringLength(long length, InteropLibrary lengthCheckInterop) {
        Object callback = WasmContext.get(this).getJSStringLengthCheckCallback();
        if (callback != null) {
            try {
                lengthCheckInterop.execute(callback, length);
            } catch (InteropException e) {
                throw new WasmJsApiException(WasmJsApiException.Kind.TypeError, "Unable to call JS string length check callback", e);
            }
        }
    }

    protected final WasmException trap(Failure failure) {
        errorBranch.enter();
        throw trapException(failure);
    }

    @TruffleBoundary
    private WasmException trapException(Failure failure) {
        return WasmException.format(failure, this, "%s: %s", builtin, failure.name);
    }

    @Override
    public final String builtinNodeName() {
        CompilerAsserts.neverPartOfCompilation();
        return builtin.set().importModuleName() + ":" + builtin.importName();
    }

    private abstract static class InteropNode extends JSStringBuiltinRootNode {
        @Child private InteropLibrary interop = InteropLibrary.getFactory().createDispatched(3);
        @Child private TruffleString.SwitchEncodingNode switchEncodingNode = TruffleString.SwitchEncodingNode.create();

        private InteropNode(WasmLanguage language, WasmModule module, JSStringBuiltin builtin) {
            super(language, module, builtin);
        }

        protected static boolean isNull(Object value) {
            return value == WasmConstant.NULL;
        }

        protected final boolean isString(Object value) {
            return !isNull(value) && interop.isString(value) && !interop.hasIdentity(value);
        }

        protected final TruffleString requireString(Object value) {
            if (!isString(value)) {
                throw trap(Failure.CAST_FAILURE);
            }
            try {
                return switchEncodingNode.execute(interop.asTruffleString(value), TruffleString.Encoding.UTF_16);
            } catch (UnsupportedMessageException e) {
                throw WasmException.create(Failure.UNSPECIFIED_INTERNAL, e.getMessage());
            }
        }
    }

    private static final class CastNode extends InteropNode {
        private CastNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.cast);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            return requireString(argument(frame.getArguments(), 0));
        }
    }

    private static final class TestNode extends InteropNode {
        private TestNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.test);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            return isString(argument(frame.getArguments(), 0)) ? 1 : 0;
        }
    }

    private static final class FromCharCodeArrayNode extends JSStringBuiltinRootNode {
        @Child private TruffleString.FromCharArrayUTF16Node fromCharArrayNode = TruffleString.FromCharArrayUTF16Node.create();
        @Child private InteropLibrary lengthCheckInterop = InteropLibrary.getFactory().createDispatched(1);

        private FromCharCodeArrayNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.fromCharCodeArray);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            Object[] arguments = frame.getArguments();
            WasmInt16Array array = requireArray(argument(arguments, 0));
            long start = Integer.toUnsignedLong(intArgument(arguments, 1));
            long end = Integer.toUnsignedLong(intArgument(arguments, 2));
            if (start > end || end > array.length()) {
                throw trap(Failure.OUT_OF_BOUNDS_ARRAY_ACCESS);
            }
            long length = end - start;
            checkStringLength(length, lengthCheckInterop);
            char[] chars = new char[(int) length];
            for (int i = 0; i < chars.length; i++) {
                chars[i] = (char) array.get((int) start + i);
                TruffleSafepoint.poll(this);
            }
            return fromCharArrayNode.execute(chars);
        }
    }

    private static final class IntoCharCodeArrayNode extends InteropNode {
        @Child private TruffleString.ReadCharUTF16Node readCharNode = TruffleString.ReadCharUTF16Node.create();

        private IntoCharCodeArrayNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.intoCharCodeArray);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            Object[] arguments = frame.getArguments();
            WasmInt16Array array = requireArray(argument(arguments, 1));
            TruffleString string = requireString(argument(arguments, 0));
            long start = Integer.toUnsignedLong(intArgument(arguments, 2));
            int length = stringLength(string);
            if (start + length > array.length()) {
                throw trap(Failure.OUT_OF_BOUNDS_ARRAY_ACCESS);
            }
            for (int i = 0; i < length; i++) {
                array.set((int) start + i, (short) readCharNode.execute(string, i));
                TruffleSafepoint.poll(this);
            }
            return length;
        }
    }

    private static final class FromCharCodeNode extends JSStringBuiltinRootNode {
        @Child private TruffleString.FromCodePointNode fromCodePointNode = TruffleString.FromCodePointNode.create();

        private FromCharCodeNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.fromCharCode);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            int charCode = intArgument(frame.getArguments(), 0);
            return fromCodePointNode.execute(charCode & 0xffff, TruffleString.Encoding.UTF_16);
        }
    }

    private static final class FromCodePointNode extends JSStringBuiltinRootNode {
        @Child private TruffleString.FromCodePointNode fromCodePointNode = TruffleString.FromCodePointNode.create();

        private FromCodePointNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.fromCodePoint);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            long codePoint = Integer.toUnsignedLong(intArgument(frame.getArguments(), 0));
            if (codePoint > Character.MAX_CODE_POINT) {
                throw trap(Failure.INVALID_CODE_POINT);
            }
            return fromCodePointNode.execute((int) codePoint, TruffleString.Encoding.UTF_16);
        }
    }

    private static final class CharCodeAtNode extends InteropNode {
        @Child private TruffleString.ReadCharUTF16Node readCharNode = TruffleString.ReadCharUTF16Node.create();

        private CharCodeAtNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.charCodeAt);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            Object[] arguments = frame.getArguments();
            TruffleString string = requireString(argument(arguments, 0));
            long index = Integer.toUnsignedLong(intArgument(arguments, 1));
            if (index >= stringLength(string)) {
                throw trap(Failure.OUT_OF_BOUNDS_STRING_ACCESS);
            }
            return (int) readCharNode.execute(string, (int) index);
        }
    }

    private static final class CodePointAtNode extends InteropNode {
        @Child private TruffleString.CodePointAtByteIndexNode codePointAtNode = TruffleString.CodePointAtByteIndexNode.create();

        private CodePointAtNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.codePointAt);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            Object[] arguments = frame.getArguments();
            TruffleString string = requireString(argument(arguments, 0));
            long index = Integer.toUnsignedLong(intArgument(arguments, 1));
            int length = stringLength(string);
            if (index >= length) {
                throw trap(Failure.OUT_OF_BOUNDS_STRING_ACCESS);
            }
            return codePointAtNode.execute(string, (int) index << 1, TruffleString.Encoding.UTF_16);
        }
    }

    private static final class LengthNode extends InteropNode {
        private LengthNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.length);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            return stringLength(requireString(argument(frame.getArguments(), 0)));
        }
    }

    private static final class ConcatNode extends InteropNode {
        @Child private TruffleString.ConcatNode concatNode = TruffleString.ConcatNode.create();
        @Child private InteropLibrary lengthCheckInterop = InteropLibrary.getFactory().createDispatched(1);

        private ConcatNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.concat);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            Object[] arguments = frame.getArguments();
            TruffleString left = requireString(argument(arguments, 0));
            TruffleString right = requireString(argument(arguments, 1));
            checkStringLength((long) stringLength(left) + stringLength(right), lengthCheckInterop);
            return concatNode.execute(left, right, TruffleString.Encoding.UTF_16, true);
        }
    }

    private static final class SubstringNode extends InteropNode {
        @Child private TruffleString.SubstringByteIndexNode substringNode = TruffleString.SubstringByteIndexNode.create();

        private SubstringNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.substring);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            Object[] arguments = frame.getArguments();
            TruffleString string = requireString(argument(arguments, 0));
            long start = Integer.toUnsignedLong(intArgument(arguments, 1));
            long end = Integer.toUnsignedLong(intArgument(arguments, 2));
            int length = stringLength(string);
            if (start > end || start > length) {
                return TruffleString.Encoding.UTF_16.getEmpty();
            }
            int clampedEnd = (int) Math.min(end, length);
            return substringNode.execute(string, (int) start << 1, (clampedEnd - (int) start) << 1, TruffleString.Encoding.UTF_16, true);
        }
    }

    private static final class EqualsNode extends InteropNode {
        @Child private TruffleString.EqualNode equalNode = TruffleString.EqualNode.create();

        private EqualsNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.equals);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            Object[] arguments = frame.getArguments();
            Object firstValue = argument(arguments, 0);
            Object secondValue = argument(arguments, 1);
            boolean firstNull = isNull(firstValue);
            boolean secondNull = isNull(secondValue);
            if (firstNull || secondNull) {
                if (!firstNull && !isString(firstValue) || !secondNull && !isString(secondValue)) {
                    throw trap(Failure.CAST_FAILURE);
                }
                return firstNull == secondNull ? 1 : 0;
            }
            return equalNode.execute(requireString(firstValue), requireString(secondValue), TruffleString.Encoding.UTF_16) ? 1 : 0;
        }
    }

    private static final class CompareNode extends InteropNode {
        @Child private TruffleString.CompareCharsUTF16Node compareNode = TruffleString.CompareCharsUTF16Node.create();

        private CompareNode(WasmLanguage language, WasmModule module) {
            super(language, module, JSStringBuiltin.compare);
        }

        @Override
        public Object executeWithInstance(VirtualFrame frame, @SuppressWarnings("unused") WasmInstance instance) {
            Object[] arguments = frame.getArguments();
            return Integer.signum(compareNode.execute(requireString(argument(arguments, 0)), requireString(argument(arguments, 1))));
        }
    }
}
