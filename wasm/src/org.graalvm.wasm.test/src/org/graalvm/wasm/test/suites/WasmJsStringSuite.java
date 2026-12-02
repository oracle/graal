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
package org.graalvm.wasm.test.suites;

import java.io.IOException;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.ByteSequence;
import org.graalvm.wasm.WasmConstant;
import org.graalvm.wasm.WasmContext;
import org.graalvm.wasm.WasmLanguage;
import org.graalvm.wasm.api.Executable;
import org.graalvm.wasm.exception.Failure;
import org.graalvm.wasm.exception.WasmJsApiException;
import org.graalvm.wasm.utils.WasmResource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import com.oracle.truffle.api.strings.TruffleString;

/** Exercises compile-time JS string imports through Wasm calls, including typed GC arrays. */
@RunWith(Parameterized.class)
public class WasmJsStringSuite {
    @Parameterized.Parameters(name = "compiled={0}")
    public static Object[][] data() {
        return new Object[][]{{false}, {true}};
    }

    private static Source source;
    private final boolean compiled;
    private Context context;
    private Value exports;

    public WasmJsStringSuite(boolean compiled) {
        this.compiled = compiled;
    }

    @BeforeClass
    public static void loadModule() throws IOException {
        byte[] binary = WasmResource.getResourceAsBytes(WasmJsStringSuite.class, "/test/wasm-js-string/builtins.wasm", true);
        source = Source.newBuilder(WasmLanguage.ID, ByteSequence.create(binary), "js-string-builtins").option("wasm.BuiltinSets", "js-string").build();
    }

    @Before
    public void openContext() {
        boolean supportsCompilation = Engine.supportsCompilation();
        Assume.assumeTrue("Optimizing runtime is not available", !compiled || supportsCompilation);
        Context.Builder builder = Context.newBuilder(WasmLanguage.ID).allowExperimentalOptions(true);
        if (supportsCompilation) {
            builder.option("engine.Compilation", Boolean.toString(compiled));
        }
        if (compiled) {
            builder.option("engine.CompileImmediately", "true");
            builder.option("engine.BackgroundCompilation", "false");
            builder.option("engine.CompilationFailureAction", "Throw");
        }
        context = builder.build();
        exports = context.eval(source).newInstance().getMember("exports");
    }

    @After
    public void closeContext() {
        if (context != null) {
            context.close();
        }
    }

    private Value call(String name, Object... arguments) {
        return exports.getMember(name).execute(arguments);
    }

    private void assertString(String name, String expected, Object... arguments) {
        Assert.assertEquals(expected, call(name, arguments).asString());
    }

    private void assertInt(String name, int expected, Object... arguments) {
        Assert.assertEquals(expected, call(name, arguments).asInt());
    }

    private PolyglotException assertTrap(Failure failure, String name, Object... arguments) {
        PolyglotException exception = Assert.assertThrows(PolyglotException.class, () -> call(name, arguments));
        Assert.assertTrue(exception.isGuestException());
        Assert.assertFalse(exception.isInternalError());
        Assert.assertFalse(exception.isSyntaxError());
        Assert.assertEquals(Failure.Type.TRAP.name, exception.getGuestObject().getMember("failureType").asString());
        Assert.assertEquals(failure.name, exception.getGuestObject().getMember("failure").asString());
        Assert.assertEquals(name + ": " + failure.name, exception.getMessage());
        return exception;
    }

    private Value arrayOf(int... values) {
        Value array = call("newArray", values.length, 0);
        for (int i = 0; i < values.length; i++) {
            call("arraySet", array, i, values[i]);
        }
        return array;
    }

    private void assertArray(Value array, int... expected) {
        assertInt("arrayLength", expected.length, array);
        for (int i = 0; i < expected.length; i++) {
            assertInt("arrayGet", expected[i], array, i);
        }
    }

    @Test
    public void testTrapMessages() {
        Assert.assertEquals("length: cast failure", assertTrap(Failure.CAST_FAILURE, "length", 42).getMessage());
        Assert.assertEquals("fromCodePoint: invalid code point", assertTrap(Failure.INVALID_CODE_POINT, "fromCodePoint", -1).getMessage());
        Assert.assertEquals("charCodeAt: out of bounds string access", assertTrap(Failure.OUT_OF_BOUNDS_STRING_ACCESS, "charCodeAt", "", 0).getMessage());
        Assert.assertEquals("fromCharCodeArray: null array reference", assertTrap(Failure.NULL_ARRAY_REFERENCE, "fromCharCodeArray", WasmConstant.NULL, 0, 0).getMessage());
        Assert.assertEquals("intoCharCodeArray: out of bounds array access", assertTrap(Failure.OUT_OF_BOUNDS_ARRAY_ACCESS, "intoCharCodeArray", "abc", arrayOf(0), 0).getMessage());
    }

    @Test
    public void testCastAndTest() {
        for (String string : new String[]{"", "abc", "\0\uffff", "\ud83d\ude00", "\ud800", "\udfff"}) {
            assertString("cast", string, string);
            assertInt("test", 1, string);
        }
        for (Object value : new Object[]{WasmConstant.NULL, context.asValue(null), 42, new Object()}) {
            assertInt("test", 0, value);
            assertTrap(Failure.CAST_FAILURE, "cast", value);
        }
    }

    @Test
    public void testStringOperandTypes() {
        Value array = arrayOf();
        for (Object value : new Object[]{WasmConstant.NULL, context.asValue(null), 42, new Object()}) {
            assertTrap(Failure.CAST_FAILURE, "length", value);
            assertTrap(Failure.CAST_FAILURE, "charCodeAt", value, 0);
            assertTrap(Failure.CAST_FAILURE, "codePointAt", value, 0);
            assertTrap(Failure.CAST_FAILURE, "substring", value, 0, 0);
            assertTrap(Failure.CAST_FAILURE, "concat", value, "");
            assertTrap(Failure.CAST_FAILURE, "concat", "", value);
            assertTrap(Failure.CAST_FAILURE, "compare", value, "");
            assertTrap(Failure.CAST_FAILURE, "compare", "", value);
            assertTrap(Failure.CAST_FAILURE, "intoCharCodeArray", value, array, 0);
            if (value != WasmConstant.NULL) {
                assertTrap(Failure.CAST_FAILURE, "equals", value, "");
                assertTrap(Failure.CAST_FAILURE, "equals", "", value);
                assertTrap(Failure.CAST_FAILURE, "equals", value, WasmConstant.NULL);
                assertTrap(Failure.CAST_FAILURE, "equals", WasmConstant.NULL, value);
            }
        }
    }

    @Test
    public void testLengthAndCharacterAccess() {
        for (String string : new String[]{"", "abc", "\0\uffff", "\ud83d\ude00", "\ud800x", "\ud800\ud800", "\udfff"}) {
            assertInt("length", string.length(), string);
            for (int index = 0; index < string.length(); index++) {
                assertInt("charCodeAt", string.charAt(index), string, index);
                assertInt("codePointAt", string.codePointAt(index), string, index);
            }
            for (int index : new int[]{string.length(), -1, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
                assertTrap(Failure.OUT_OF_BOUNDS_STRING_ACCESS, "charCodeAt", string, index);
                assertTrap(Failure.OUT_OF_BOUNDS_STRING_ACCESS, "codePointAt", string, index);
            }
        }
    }

    @Test
    public void testInteropStringEncodings() {
        String text = "\u00e9\u0100\ud83d\ude00";
        for (TruffleString.Encoding encoding : new TruffleString.Encoding[]{TruffleString.Encoding.UTF_8, TruffleString.Encoding.UTF_32}) {
            TruffleString string = TruffleString.fromJavaStringUncached(text, encoding);
            assertInt("test", 1, string);
            assertString("cast", text, string);
            assertInt("length", text.length(), string);
            for (int index = 0; index < text.length(); index++) {
                assertInt("charCodeAt", text.charAt(index), string, index);
                assertInt("codePointAt", text.codePointAt(index), string, index);
            }
            assertString("substring", text.substring(1, 3), string, 1, 3);
            assertString("concat", text + text, string, text);
            assertString("concat", text + text, text, string);
            assertInt("equals", 1, string, text);
            assertInt("equals", 1, text, string);
            assertInt("compare", 0, string, text);
            assertInt("compare", 0, text, string);
            Value array = call("newArray", text.length(), 0);
            assertInt("intoCharCodeArray", text.length(), string, array, 0);
            assertArray(array, text.chars().toArray());
        }
    }

    @Test
    public void testFromCharCode() {
        for (int code : new int[]{0, 255, 256, 0xd800, 0xdfff, 0xffff, 0x10000, 0x10041, -1, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertString("fromCharCode", String.valueOf((char) code), code);
        }
    }

    @Test
    public void testFromCodePoint() {
        for (int code : new int[]{0, 255, 256, 0xd800, 0xdfff, 0xffff, 0x10000, 0x1f600, 0x10ffff}) {
            assertString("fromCodePoint", new String(Character.toChars(code)), code);
        }
        for (int code : new int[]{0x110000, -1, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertTrap(Failure.INVALID_CODE_POINT, "fromCodePoint", code);
        }
    }

    @Test
    public void testConcat() {
        assertString("concat", "", "", "");
        assertString("concat", "abc", "", "abc");
        assertString("concat", "abc", "abc", "");
        assertString("concat", "abcd", "ab", "cd");
        assertString("concat", "\ud83d\ude00", "\ud83d", "\ude00");
        assertString("concat", "\udfff\ud800", "\udfff", "\ud800");
    }

    @Test
    public void testEqualsAndCompare() {
        String[] strings = {"", "a", "aa", "b", "\0", "\ud800", "\ud800\udc00", "\udfff", "\ue000", "\uffff"};
        for (String first : strings) {
            for (String second : strings) {
                assertInt("equals", first.equals(second) ? 1 : 0, first, second);
                assertInt("compare", Integer.signum(first.compareTo(second)), first, second);
            }
        }
        assertInt("equals", 1, WasmConstant.NULL, WasmConstant.NULL);
        assertInt("equals", 0, WasmConstant.NULL, "");
        assertInt("equals", 0, "", WasmConstant.NULL);
    }

    @Test
    public void testSubstring() {
        assertString("substring", "", "", 0, 0);
        assertString("substring", "", "abc", 2, 1);
        assertString("substring", "", "abc", 1, 1);
        assertString("substring", "", "abc", 3, 99);
        assertString("substring", "", "abc", 4, 99);
        assertString("substring", "bc", "abc", 1, 99);
        assertString("substring", "abc", "abc", 0, -1);
        assertString("substring", "abc", "abc", 0, Integer.MIN_VALUE);
        assertString("substring", "", "abc", -1, -1);
        assertString("substring", "", "abc", Integer.MIN_VALUE, -1);
        assertString("substring", "\ud83d", "\ud83d\ude00", 0, 1);
        assertString("substring", "\ude00", "\ud83d\ude00", 1, 2);
    }

    @Test
    public void testFromCharCodeArray() {
        Value array = arrayOf('a', 0, 0xd83d, 0xde00, 0xd800, 0xffff);
        assertString("fromCharCodeArray", "a\0\ud83d\ude00\ud800\uffff", array, 0, 6);
        assertString("fromCharCodeArray", "\ud83d\ude00", array, 2, 4);
        assertString("fromCharCodeArray", "\ude00", array, 3, 4);
        assertString("fromCharCodeArray", "", array, 3, 3);
        assertString("fromCharCodeArray", "", array, 6, 6);
        assertString("fromCharCodeArray", "", arrayOf(), 0, 0);
        assertArray(array, 'a', 0, 0xd83d, 0xde00, 0xd800, 0xffff);
    }

    private void setEmbedderStringLengthLimit(long limit) {
        context.enter();
        try {
            WasmContext.get(null).setJSStringLengthCheckCallback(new Executable(arguments -> {
                Assert.assertEquals(1, arguments.length);
                if ((long) arguments[0] > limit) {
                    throw new WasmJsApiException(WasmJsApiException.Kind.RangeError, "test string length limit");
                }
                return WasmConstant.VOID;
            }));
        } finally {
            context.leave();
        }
    }

    @Test
    public void testConcatUsesEmbedderStringLimit() {
        setEmbedderStringLengthLimit(2);
        assertString("concat", "ab", "a", "b");
        assertString("concat", "ab", "", "ab");
        assertString("concat", "ab", "ab", "");
        for (String[] pair : new String[][]{{"ab", "c"}, {"", "abc"}, {"abc", ""}}) {
            PolyglotException exception = Assert.assertThrows(PolyglotException.class, () -> call("concat", pair[0], pair[1]));
            Assert.assertTrue(exception.isGuestException());
            Assert.assertEquals("test string length limit", exception.getMessage());
        }
        assertTrap(Failure.CAST_FAILURE, "concat", "abc", 42);
    }

    @Test
    public void testFromCharCodeArrayUsesEmbedderStringLimit() {
        setEmbedderStringLengthLimit(2);
        Value array = arrayOf('a', 'b', 'c');
        assertString("fromCharCodeArray", "ab", array, 0, 2);
        assertString("fromCharCodeArray", "bc", array, 1, 3);
        assertString("fromCharCodeArray", "", array, 0, 0);
        assertTrap(Failure.OUT_OF_BOUNDS_ARRAY_ACCESS, "fromCharCodeArray", array, 0, 4);
        PolyglotException exception = Assert.assertThrows(PolyglotException.class, () -> call("fromCharCodeArray", array, 0, 3));
        Assert.assertTrue(exception.isGuestException());
        Assert.assertEquals("test string length limit", exception.getMessage());
        assertArray(array, 'a', 'b', 'c');
    }

    @Test
    public void testFromCharCodeArrayBounds() {
        Value array = arrayOf(1, 2, 3);
        for (int[] range : new int[][]{{0, 4}, {4, 4}, {2, 1}, {-1, 0}, {0, -1}, {Integer.MIN_VALUE, 0}, {0, Integer.MIN_VALUE}}) {
            assertTrap(Failure.OUT_OF_BOUNDS_ARRAY_ACCESS, "fromCharCodeArray", array, range[0], range[1]);
            assertArray(array, 1, 2, 3);
        }
        assertTrap(Failure.OUT_OF_BOUNDS_ARRAY_ACCESS, "fromCharCodeArray", arrayOf(), 0, 1);
        assertTrap(Failure.NULL_ARRAY_REFERENCE, "fromCharCodeArray", WasmConstant.NULL, 0, 0);
        assertTrap(Failure.NULL_ARRAY_REFERENCE, "fromCharCodeArray", WasmConstant.NULL, 0, 1);
    }

    @Test
    public void testIntoCharCodeArray() {
        Value array = call("newArray", 6, 0xcafe);
        assertInt("intoCharCodeArray", 4, "\0\uffff\ud83d\ude00", array, 1);
        assertArray(array, 0xcafe, 0, 0xffff, 0xd83d, 0xde00, 0xcafe);
        assertInt("intoCharCodeArray", 1, "\ud800", array, 5);
        assertArray(array, 0xcafe, 0, 0xffff, 0xd83d, 0xde00, 0xd800);
        assertInt("intoCharCodeArray", 0, "", array, 6);
        assertArray(array, 0xcafe, 0, 0xffff, 0xd83d, 0xde00, 0xd800);
        assertInt("intoCharCodeArray", 0, "", arrayOf(), 0);
    }

    @Test
    public void testIntoCharCodeArrayTrapsWithoutWriting() {
        Value array = arrayOf(1, 2, 3);
        for (int start : new int[]{1, 3, 4, -1, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertTrap(Failure.OUT_OF_BOUNDS_ARRAY_ACCESS, "intoCharCodeArray", "abc", array, start);
            assertArray(array, 1, 2, 3);
        }
        for (int start : new int[]{4, -1, Integer.MIN_VALUE}) {
            assertTrap(Failure.OUT_OF_BOUNDS_ARRAY_ACCESS, "intoCharCodeArray", "", array, start);
            assertArray(array, 1, 2, 3);
        }
        assertTrap(Failure.OUT_OF_BOUNDS_ARRAY_ACCESS, "intoCharCodeArray", "a", arrayOf(), 0);
        assertTrap(Failure.NULL_ARRAY_REFERENCE, "intoCharCodeArray", "", WasmConstant.NULL, 0);
        assertTrap(Failure.NULL_ARRAY_REFERENCE, "intoCharCodeArray", "a", WasmConstant.NULL, 0);
        assertTrap(Failure.NULL_ARRAY_REFERENCE, "intoCharCodeArray", WasmConstant.NULL, WasmConstant.NULL, 0);
    }
}
