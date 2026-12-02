/*
 * Copyright (c) 2024, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.api.bytecode.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.bytecode.BytecodeConfig;
import com.oracle.truffle.api.bytecode.BytecodeLocal;
import com.oracle.truffle.api.bytecode.BytecodeNode;
import com.oracle.truffle.api.bytecode.BytecodeParser;
import com.oracle.truffle.api.bytecode.BytecodeRootNode;
import com.oracle.truffle.api.bytecode.BytecodeRootNodes;
import com.oracle.truffle.api.bytecode.BytecodeVersion;
import com.oracle.truffle.api.bytecode.ConstantOperand;
import com.oracle.truffle.api.bytecode.ContinuationResult;
import com.oracle.truffle.api.bytecode.EpilogExceptional;
import com.oracle.truffle.api.bytecode.EpilogReturn;
import com.oracle.truffle.api.bytecode.GenerateBytecode;
import com.oracle.truffle.api.bytecode.GenerateBytecodeTestVariants;
import com.oracle.truffle.api.bytecode.GenerateBytecodeTestVariants.Variant;
import com.oracle.truffle.api.bytecode.Instruction;
import com.oracle.truffle.api.bytecode.Instrumentation;
import com.oracle.truffle.api.bytecode.LocalAccessor;
import com.oracle.truffle.api.bytecode.MaterializedLocalAccessor;
import com.oracle.truffle.api.bytecode.Operation;
import com.oracle.truffle.api.bytecode.Prolog;
import com.oracle.truffle.api.bytecode.serialization.BytecodeDeserializer;
import com.oracle.truffle.api.bytecode.serialization.BytecodeDeserializer.DeserializerContext;
import com.oracle.truffle.api.bytecode.serialization.BytecodeSerializer;
import com.oracle.truffle.api.bytecode.serialization.BytecodeSerializer.SerializerContext;
import com.oracle.truffle.api.bytecode.serialization.SerializationUtils;
import com.oracle.truffle.api.bytecode.test.ConstantOperandTestRootNode.ReplaceValue;
import com.oracle.truffle.api.bytecode.test.error_tests.ExpectError;
import com.oracle.truffle.api.bytecode.test.error_tests.ExpectWarning;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.exception.AbstractTruffleException;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RootNode;

@RunWith(Parameterized.class)
public class ConstantOperandTest {
    private static final BytecodeDSLTestLanguage LANGUAGE = null;

    private enum SerializationMode {
        NONE,
        BUILDER,
        EXECUTION
    }

    private record TestRun(ConstantOperandTestRootNodeBuilder.BytecodeVariant variant, SerializationMode serializationMode) {

        private Class<?> interpreterClass() {
            return variant.getGeneratedClass();
        }

        private boolean inlinesConstants() {
            return interpreterClass() == ConstantOperandTestRootNodeCached.class || interpreterClass() == ConstantOperandTestRootNodeUncached.class;
        }

        private BytecodeSerializer getSerializer() {
            if (inlinesConstants()) {
                return InlinedConstantsSerialization.SERIALIZER;
            } else {
                return ConstantsSerialization.SERIALIZER;
            }
        }

        private BytecodeDeserializer getDeserializer() {
            if (inlinesConstants()) {
                return InlinedConstantsSerialization.DESERIALIZER;
            } else {
                return ConstantsSerialization.DESERIALIZER;
            }
        }

        private static final class ConstantsSerialization {
            private static final byte TAG_BOOL = 1;
            private static final byte TAG_BYTE = 2;
            private static final byte TAG_CHAR = 3;
            private static final byte TAG_SHORT = 4;
            private static final byte TAG_INT = 5;
            private static final byte TAG_FLOAT = 6;
            private static final byte TAG_LONG = 7;
            private static final byte TAG_DOUBLE = 8;
            private static final byte TAG_STRING = 9;

            static final BytecodeSerializer SERIALIZER = (SerializerContext context, DataOutput buffer, Object object) -> {
                if (object instanceof Boolean b) {
                    buffer.writeByte(TAG_BOOL);
                    buffer.writeBoolean(b);
                } else if (object instanceof Byte b) {
                    buffer.writeByte(TAG_BYTE);
                    buffer.writeByte(b);
                } else if (object instanceof Character c) {
                    buffer.writeByte(TAG_CHAR);
                    buffer.writeChar(c);
                } else if (object instanceof Short s) {
                    buffer.writeByte(TAG_SHORT);
                    buffer.writeShort(s);
                } else if (object instanceof Integer i) {
                    buffer.writeByte(TAG_INT);
                    buffer.writeInt(i);
                } else if (object instanceof Float f) {
                    buffer.writeByte(TAG_FLOAT);
                    buffer.writeInt(Float.floatToRawIntBits(f));
                } else if (object instanceof Long l) {
                    buffer.writeByte(TAG_LONG);
                    buffer.writeLong(l);
                } else if (object instanceof Double d) {
                    buffer.writeByte(TAG_DOUBLE);
                    buffer.writeLong(Double.doubleToRawLongBits(d));
                } else if (object instanceof String s) {
                    buffer.writeByte(TAG_STRING);
                    buffer.writeUTF(s);
                } else {
                    throw new AssertionError("Unsupported constant type " + object.getClass());
                }
            };

            static final BytecodeDeserializer DESERIALIZER = (DeserializerContext context, DataInput buffer) -> {
                byte tag = buffer.readByte();
                return switch (tag) {
                    case TAG_BOOL -> buffer.readBoolean();
                    case TAG_BYTE -> buffer.readByte();
                    case TAG_CHAR -> buffer.readChar();
                    case TAG_SHORT -> buffer.readShort();
                    case TAG_INT -> buffer.readInt();
                    case TAG_FLOAT -> buffer.readFloat();
                    case TAG_LONG -> buffer.readLong();
                    case TAG_DOUBLE -> buffer.readDouble();
                    case TAG_STRING -> buffer.readUTF();
                    default -> throw new AssertionError("Unsupported tag " + tag);
                };
            };
        }

        /**
         * When primitive constants are inlined, the user should not have to define how to
         * serialize/deserialize them.
         */
        private static final class InlinedConstantsSerialization {
            private static final byte TAG_STRING = 1;

            static final BytecodeSerializer SERIALIZER = (SerializerContext context, DataOutput buffer, Object object) -> {
                if (object instanceof String s) {
                    buffer.writeByte(TAG_STRING);
                    buffer.writeUTF(s);
                } else {
                    throw new AssertionError("Unsupported constant type " + object.getClass());
                }
            };

            static final BytecodeDeserializer DESERIALIZER = (DeserializerContext context, DataInput buffer) -> {
                byte tag = buffer.readByte();
                return switch (tag) {
                    case TAG_STRING -> buffer.readUTF();
                    default -> throw new AssertionError("Unsupported tag " + tag);
                };
            };
        }
    }

    @Parameters(name = "{0}")
    public static List<TestRun> getParameters() {
        List<TestRun> result = new ArrayList<>();
        for (var bc : ConstantOperandTestRootNodeBuilder.variants()) {
            for (SerializationMode mode : SerializationMode.values()) {
                result.add(new TestRun(bc, mode));
            }
        }
        return result;
    }

    @Parameter(0) public TestRun testRun;

    @SuppressWarnings("unchecked")
    private ConstantOperandTestRootNode parse(BytecodeParser<ConstantOperandTestRootNodeBuilder> parser) {
        BytecodeRootNodes<ConstantOperandTestRootNode> rootNodes = testRun.variant.create(LANGUAGE, BytecodeConfig.DEFAULT, parser);
        if (testRun.serializationMode != SerializationMode.NONE) {
            rootNodes = doRoundTrip(testRun, rootNodes);
        }
        return rootNodes.getNode(0);
    }

    private static BytecodeRootNodes<ConstantOperandTestRootNode> doRoundTrip(TestRun run, BytecodeRootNodes<ConstantOperandTestRootNode> nodes) {
        // Perform a serialize-deserialize round trip.
        BytecodeSerializer serializer = run.getSerializer();
        BytecodeDeserializer deserializer = run.getDeserializer();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            nodes.serializeBuilderBytecode(new DataOutputStream(output), serializer);
            Supplier<DataInput> builderBytecodeInput = () -> SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(output.toByteArray()));
            if (run.serializationMode == SerializationMode.EXECUTION) {
                ByteArrayOutputStream executionBytecodeOutput = new ByteArrayOutputStream();
                nodes.serializeExecutionBytecode(new DataOutputStream(executionBytecodeOutput), BytecodeConfig.DEFAULT, serializer);
                byte[] executionBytecode = executionBytecodeOutput.toByteArray();
                Function<BytecodeConfig, DataInput> executionBytecodeInput = config -> config.matches(BytecodeConfig.DEFAULT)
                                ? SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(executionBytecode))
                                : null;
                return run.variant.deserializeExecutionBytecode(LANGUAGE, BytecodeConfig.DEFAULT, builderBytecodeInput, executionBytecodeInput, deserializer);
            }
            return run.variant.deserializeBuilderBytecode(LANGUAGE, BytecodeConfig.DEFAULT, builderBytecodeInput, deserializer);
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    public void testBasicConstant() {
        ConstantOperandTestRootNode root = parse(b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginDivConstantDividend(84);
            b.emitLoadArgument(0);
            b.endDivConstantDividend();
            b.endReturn();
            b.endRoot();
        });

        assertEquals(42, root.getCallTarget().call(2));
    }

    @Test
    public void testBasicConstantAtEnd() {
        ConstantOperandTestRootNode root = parse(b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginDivConstantDivisor();
            b.emitLoadArgument(0);
            b.endDivConstantDivisor(2);
            b.endReturn();
            b.endRoot();
        });

        assertEquals(42, root.getCallTarget().call(84));
    }

    @Test
    public void testBasicConstantAtBeginAndEnd() {
        ConstantOperandTestRootNode root = parse(b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginGetAttrWithDefault("foo");
            b.emitLoadArgument(0);
            b.endGetAttrWithDefault("bar");
            b.endReturn();
            b.endRoot();
        });

        assertEquals("bar", root.getCallTarget().call(new HashMap<>()));
        assertEquals("baz", root.getCallTarget().call(Map.of("foo", "baz")));
    }

    @Test
    public void testBasicConstantEmit() {
        ConstantOperandTestRootNode root = parse(b -> {
            b.beginRoot();
            b.beginReturn();
            b.emitIntConstant(42);
            b.endReturn();
            b.endRoot();
        });

        assertEquals(42, root.getCallTarget().call());
    }

    @Test
    public void testInstrumentationWithConstant() {
        ConstantOperandTestRootNode root = parse(b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginReplaceValue();
            b.emitLoadArgument(0);
            b.endReplaceValue(42);
            b.endReturn();
            b.endRoot();
        });
        assertEquals(123, root.getCallTarget().call(123));

        root.getRootNodes().update(testRun.variant.newConfigBuilder().addInstrumentation(ReplaceValue.class).build());
        assertEquals(42, root.getCallTarget().call(123));
    }

    @Test
    public void testInstrumentationWithConstantAndYield() {
        /**
         * Regression test: instrumentation constants should be emitted even when instrumentation is
         * disabled, otherwise the layout of the constant pool changes. We expect the layout to be
         * the same in order to update continuation locations after reparsing.
         */
        ConstantOperandTestRootNode root = parse(b -> {
            b.beginRoot();
            b.beginYield();
            b.beginReplaceValue();
            b.emitLoadConstant("hello");
            b.endReplaceValue(123);
            b.endYield();
            b.endRoot();
        });
        ContinuationResult cont = (ContinuationResult) root.getCallTarget().call();
        assertEquals("hello", cont.getResult());

        root.getRootNodes().update(testRun.variant.newConfigBuilder().addInstrumentation(ReplaceValue.class).build());
        cont = (ContinuationResult) root.getCallTarget().call();
        assertEquals(123, cont.getResult());
    }

    @Test
    public void testConstantWithFallback() {
        ConstantOperandTestRootNode root = parse(b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginCheckValue(42);
            b.emitLoadArgument(0);
            b.endCheckValue();
            b.endReturn();
            b.endRoot();
        });
        assertEquals(true, root.getCallTarget().call(42));
        assertEquals(false, root.getCallTarget().call(43));
        assertEquals(false, root.getCallTarget().call("foo"));
    }

    @Test
    public void testLocalAccessor() {
        ConstantOperandTestRootNode root = parse(b -> {
            b.beginRoot();
            BytecodeLocal local = b.createLocal();
            b.beginSetCheckValue(42, local);
            b.emitLoadArgument(0);
            b.endSetCheckValue();

            b.beginReturn();
            b.emitLoadLocal(local);
            b.endReturn();
            b.endRoot();
        });
        assertEquals(true, root.getCallTarget().call(42));
        assertEquals(false, root.getCallTarget().call(43));
        assertEquals(false, root.getCallTarget().call("foo"));
    }

    @Test
    public void testConstantOperandsInProlog() {
        ConstantOperandsInPrologTestRootNode root = ConstantOperandsInPrologTestRootNodeGen.create(LANGUAGE, BytecodeConfig.DEFAULT, b -> {
            b.beginRoot("foo");
            b.beginReturn();
            b.emitLoadConstant(42L);
            b.endReturn();
            b.endRoot(1);
        }).getNode(0);
        assertEquals(42L, root.getCallTarget().call());
        assertEquals(List.of("foo", 1), root.prologEvents);

        ConstantOperandsInPrologTestRootNode root2 = ConstantOperandsInPrologTestRootNodeGen.create(LANGUAGE, BytecodeConfig.DEFAULT, b -> {
            b.beginRoot("bar");
            b.beginReturn();
            b.emitLoadConstant(42L);
            b.endReturn();
            b.endRoot(5);
        }).getNode(0);
        assertEquals(42L, root2.getCallTarget().call());
        assertEquals(List.of("bar", 5), root2.prologEvents);
    }

    @Test
    public void testPrologNull() {
        ConstantOperandsInPrologTestRootNodeGen.create(LANGUAGE, BytecodeConfig.DEFAULT, b -> {
            b.beginRoot("foo");
            assertThrows(IllegalArgumentException.class, () -> b.emitLoadConstant(null));
            b.endRoot(0);
        }).getNode(0);
    }

    @Test
    public void testPrologNullName() {
        ConstantOperandsInPrologTestRootNode root = ConstantOperandsInPrologTestRootNodeGen.create(LANGUAGE, BytecodeConfig.DEFAULT, b -> {
            b.beginRoot(null);
            b.beginReturn();
            b.emitLoadConstant(1L);
            b.endReturn();
            b.endRoot(0);
        }).getNode(0);
        assertEquals(1L, root.getCallTarget().call());
        assertEquals(null, root.prologEvents.get(0));
        assertEquals(0, root.prologEvents.get(1));
    }

    @Test
    public void testConstantNulls() {
        assertThrows(IllegalArgumentException.class, () -> parse(b -> {
            b.beginRoot();
            b.emitLoadConstant(null);
            b.endRoot();
        }));

        assertThrows(IllegalArgumentException.class, () -> parse(b -> {
            b.beginRoot();
            b.beginSetCheckValue(42, null);
            b.emitLoadArgument(0);
            b.endSetCheckValue();
            b.endRoot();
        }));
    }

    @Test
    public void testNullConstantOperands() {
        ConstantOperandTestRootNode missingKey = parse(b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginGetAttrWithDefault(null);
            b.emitLoadArgument(0);
            b.endGetAttrWithDefault("missing");
            b.endReturn();
            b.endRoot();
        });
        assertEquals("missing", missingKey.getCallTarget().call(new HashMap<>()));

        ConstantOperandTestRootNode nullDefault = parse(b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginGetAttrWithDefault("foo");
            b.emitLoadArgument(0);
            b.endGetAttrWithDefault(null);
            b.endReturn();
            b.endRoot();
        });
        assertEquals(null, nullDefault.getCallTarget().call(new HashMap<>()));
        Map<String, Object> present = new HashMap<>();
        present.put("foo", "baz");
        assertEquals("baz", nullDefault.getCallTarget().call(present));
    }

    @Test
    public void testConstantOperandsInPrologNestedRoot() {
        List<ConstantOperandsInPrologTestRootNode> roots = ConstantOperandsInPrologTestRootNodeGen.create(LANGUAGE, BytecodeConfig.DEFAULT, b -> {
            b.beginRoot("foo");

            b.beginRoot("bar");
            b.beginReturn();
            b.emitLoadConstant(234L);
            b.endReturn();
            b.endRoot(123);

            b.beginReturn();
            b.emitLoadConstant(42L);
            b.endReturn();
            b.endRoot(1);
        }).getNodes();

        ConstantOperandsInPrologTestRootNode foo = roots.get(0);
        assertEquals(42L, foo.getCallTarget().call());
        assertEquals(List.of("foo", 1), foo.prologEvents);

        ConstantOperandsInPrologTestRootNode bar = roots.get(1);
        assertEquals(234L, bar.getCallTarget().call());
        assertEquals(List.of("bar", 123), bar.prologEvents);
    }

    @Test
    public void testLongConstants() {
        for (long value : List.of(0L, 42L, -42L, Long.MAX_VALUE, Long.MIN_VALUE)) {
            ConstantOperandTestRootNode root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.emitLongConstant(value);
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "LongConstant");

            root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.beginLongConstantWithOperand(value);
                b.emitLoadNull();
                b.endLongConstantWithOperand();
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "LongConstantWithOperand");
        }
    }

    @Test
    public void testDoubleConstants() {
        for (double value : List.of(0.0d, 42.0d, -42.0d, Double.MAX_VALUE, Double.MIN_VALUE)) {
            ConstantOperandTestRootNode root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.emitDoubleConstant(value);
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "DoubleConstant");

            root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.beginDoubleConstantWithOperand(value);
                b.emitLoadNull();
                b.endDoubleConstantWithOperand();
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "DoubleConstantWithOperand");
        }
    }

    @Test
    public void testDoubleNaNConstants() {
        long firstBits = 0x7ff8000000000001L;
        long secondBits = 0x7ff8000000000002L;
        ConstantOperandTestRootNode root = parse(b -> {
            b.beginRoot();
            b.beginIfThen();
            b.emitLoadArgument(0);
            b.beginReturn();
            b.emitDoubleConstant(Double.longBitsToDouble(firstBits));
            b.endReturn();
            b.endIfThen();
            b.beginReturn();
            b.emitDoubleConstant(Double.longBitsToDouble(secondBits));
            b.endReturn();
            b.endRoot();
        });
        assertEquals(firstBits, Double.doubleToRawLongBits((Double) root.getCallTarget().call(true)));
        assertEquals(secondBits, Double.doubleToRawLongBits((Double) root.getCallTarget().call(false)));
    }

    @Test
    public void testIntConstants() {
        for (int value : List.of(0, 42, -42, Integer.MAX_VALUE, Integer.MIN_VALUE)) {
            ConstantOperandTestRootNode root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.emitIntConstant(value);
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "IntConstant");

            root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.beginIntConstantWithOperand(value);
                b.emitLoadNull();
                b.endIntConstantWithOperand();
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "IntConstantWithOperand");
        }
    }

    @Test
    public void testFloatConstants() {
        for (float value : List.of(0.0f, 42.0f, -42.0f, Float.MAX_VALUE, Float.MIN_VALUE)) {
            ConstantOperandTestRootNode root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.emitFloatConstant(value);
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "FloatConstant");

            root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.beginFloatConstantWithOperand(value);
                b.emitLoadNull();
                b.endFloatConstantWithOperand();
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "FloatConstantWithOperand");
        }
    }

    @Test
    public void testFloatNaNConstants() {
        int firstBits = 0x7fc00001;
        int secondBits = 0x7fc00002;
        ConstantOperandTestRootNode root = parse(b -> {
            b.beginRoot();
            b.beginIfThen();
            b.emitLoadArgument(0);
            b.beginReturn();
            b.emitFloatConstant(Float.intBitsToFloat(firstBits));
            b.endReturn();
            b.endIfThen();
            b.beginReturn();
            b.emitFloatConstant(Float.intBitsToFloat(secondBits));
            b.endReturn();
            b.endRoot();
        });
        assertEquals(firstBits, Float.floatToRawIntBits((Float) root.getCallTarget().call(true)));
        assertEquals(secondBits, Float.floatToRawIntBits((Float) root.getCallTarget().call(false)));
    }

    @Test
    public void testShortConstants() {
        for (short value : List.of((short) 0, (short) 42, (short) -42, Short.MAX_VALUE, Short.MIN_VALUE)) {
            ConstantOperandTestRootNode root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.emitShortConstant(value);
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "ShortConstant");

            root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.beginShortConstantWithOperand(value);
                b.emitLoadNull();
                b.endShortConstantWithOperand();
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "ShortConstantWithOperand");
        }
    }

    @Test
    public void testCharConstants() {
        for (char value : List.of((char) 0, 'a', '?', Character.MAX_VALUE, Character.MIN_VALUE)) {
            ConstantOperandTestRootNode root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.emitCharConstant(value);
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "CharConstant");

            root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.beginCharConstantWithOperand(value);
                b.emitLoadNull();
                b.endCharConstantWithOperand();
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "CharConstantWithOperand");
        }
    }

    @Test
    public void testByteConstants() {
        for (byte value : List.of((byte) 0, (byte) 42, (byte) -42, Byte.MAX_VALUE, Byte.MIN_VALUE)) {
            ConstantOperandTestRootNode root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.emitByteConstant(value);
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "ByteConstant");

            root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.beginByteConstantWithOperand(value);
                b.emitLoadNull();
                b.endByteConstantWithOperand();
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "ByteConstantWithOperand");
        }
    }

    @Test
    public void testBooleanConstants() {
        for (boolean value : List.of(true, false)) {
            ConstantOperandTestRootNode root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.emitBooleanConstant(value);
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "BooleanConstant");

            root = parse(b -> {
                b.beginRoot();
                b.beginReturn();
                b.beginBooleanConstantWithOperand(value);
                b.emitLoadNull();
                b.endBooleanConstantWithOperand();
                b.endReturn();
                b.endRoot();
            });
            assertEquals(value, root.getCallTarget().call());
            assertConstantOperand(value, root, "BooleanConstantWithOperand");
        }
    }

    private void assertConstantOperand(Object value, ConstantOperandTestRootNode root, String instructionName) {
        var instructions = root.getBytecodeNode().getInstructionsAsList().stream().filter(instr -> instr.getName().contains(instructionName)).toList();
        if (instructions.size() != 1) {
            fail("Expected exactly one %s instruction, but %d found: %s".formatted(instructionName, instructions.size(), instructions));
        }
        List<Object> constants = new ArrayList<>();
        for (var arg : instructions.get(0).getArguments()) {
            if (arg.getKind() == Instruction.Argument.Kind.CONSTANT) {
                constants.add(arg.asConstant());
                if (testRun.inlinesConstants()) {
                    assertTrue("Constant " + arg + " was not inlined.", arg.getClass().getName().contains("InlinedConstant"));
                }
            }
        }
        if (constants.size() != 1) {
            fail("Expected exactly one constant operand to %s, but %s found: %s".formatted(instructionName, constants.size(), constants));
        }
        assertEquals(value, constants.get(0));
    }

}

@GenerateBytecodeTestVariants({
                @Variant(suffix = "Cached", configuration = @GenerateBytecode(version = BytecodeVersion.LATEST, languageClass = BytecodeDSLTestLanguage.class, enableYield = true, enableSerialization = true, enableUncachedInterpreter = false)),
                @Variant(suffix = "Uncached", configuration = @GenerateBytecode(version = BytecodeVersion.LATEST, languageClass = BytecodeDSLTestLanguage.class, enableYield = true, enableSerialization = true, enableUncachedInterpreter = true)),
                @Variant(suffix = "CachedNoInlining", configuration = @GenerateBytecode(version = BytecodeVersion.LATEST, languageClass = BytecodeDSLTestLanguage.class, enableYield = true, enableSerialization = true, //
                                enableUncachedInterpreter = false, inlinePrimitiveConstants = false)),
                @Variant(suffix = "UncachedNoInlining", configuration = @GenerateBytecode(version = BytecodeVersion.LATEST, languageClass = BytecodeDSLTestLanguage.class, enableYield = true, enableSerialization = true, //
                                enableUncachedInterpreter = true, inlinePrimitiveConstants = false))
})

abstract class ConstantOperandTestRootNode extends RootNode implements BytecodeRootNode {

    protected ConstantOperandTestRootNode(BytecodeDSLTestLanguage language, FrameDescriptor frameDescriptor) {
        super(language, frameDescriptor);
    }

    @Operation
    @ConstantOperand(name = "dividend", type = int.class, javadoc = "The value to be divided")
    public static final class DivConstantDividend {
        @Specialization
        public static int doInts(int constantOperand, int dynamicOperand) {
            return constantOperand / dynamicOperand;
        }
    }

    @Operation
    @ConstantOperand(name = "divisor", type = int.class, javadoc = "The value to divide by", specifyAtEnd = true)
    public static final class DivConstantDivisor {
        @Specialization
        public static int doInts(int dynamicOperand, int constantOperand) {
            return dynamicOperand / constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = String.class)
    @ConstantOperand(type = Object.class, specifyAtEnd = true)
    public static final class GetAttrWithDefault {
        @SuppressWarnings("unchecked")
        @TruffleBoundary
        @Specialization
        public static Object doGetAttr(String key, Object map, Object defaultValue) {
            return ((Map<String, Object>) map).getOrDefault(key, defaultValue);
        }
    }

    @Operation
    @ConstantOperand(type = long.class)
    static final class LongConstant {
        @Specialization
        public static long doLong(long constantOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = long.class)
    static final class LongConstantWithOperand {
        @Specialization
        public static long doLong(long constantOperand, @SuppressWarnings("unused") Object dynamicOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = double.class)
    static final class DoubleConstant {
        @Specialization
        public static double doDouble(double constantOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = double.class)
    static final class DoubleConstantWithOperand {
        @Specialization
        public static double doDouble(double constantOperand, @SuppressWarnings("unused") Object dynamicOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = int.class)
    public static final class IntConstant {
        @Specialization
        public static int doInt(int constantOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = int.class)
    public static final class IntConstantWithOperand {
        @Specialization
        public static int doInt(int constantOperand, @SuppressWarnings("unused") Object dynamicOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = float.class)
    public static final class FloatConstant {
        @Specialization
        public static float doFloat(float constantOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = float.class)
    public static final class FloatConstantWithOperand {
        @Specialization
        public static float doFloat(float constantOperand, @SuppressWarnings("unused") Object dynamicOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = short.class)
    public static final class ShortConstant {
        @Specialization
        public static short doShort(short constantOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = short.class)
    public static final class ShortConstantWithOperand {
        @Specialization
        public static short doShort(short constantOperand, @SuppressWarnings("unused") Object dynamicOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = char.class)
    public static final class CharConstant {
        @Specialization
        public static char doChar(char constantOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = char.class)
    public static final class CharConstantWithOperand {
        @Specialization
        public static char doChar(char constantOperand, @SuppressWarnings("unused") Object dynamicOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = byte.class)
    public static final class ByteConstant {
        @Specialization
        public static byte doByte(byte constantOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = byte.class)
    public static final class ByteConstantWithOperand {
        @Specialization
        public static byte doByte(byte constantOperand, @SuppressWarnings("unused") Object dynamicOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = boolean.class)
    static final class BooleanConstant {
        @Specialization
        public static boolean doBoolean(boolean constantOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = boolean.class)
    static final class BooleanConstantWithOperand {
        @Specialization
        public static boolean doBoolean(boolean constantOperand, @SuppressWarnings("unused") Object dynamicOperand) {
            return constantOperand;
        }
    }

    @Operation
    @ConstantOperand(type = int.class)
    @SuppressWarnings("unused")
    public static final class CheckValue {
        @Specialization(guards = "arg == constantOperand")
        public static boolean doMatch(int constantOperand, int arg) {
            return true;
        }

        @Fallback
        public static boolean doNoMatch(int constantOperand, Object arg) {
            return false;
        }
    }

    @Operation
    @ConstantOperand(type = int.class)
    @ConstantOperand(type = LocalAccessor.class)
    @SuppressWarnings("unused")
    public static final class SetCheckValue {
        @Specialization(guards = "arg == constantOperand")
        public static void doMatch(VirtualFrame frame, int constantOperand, LocalAccessor setter, int arg,
                        @Bind BytecodeNode bytecode,
                        @Bind("$bytecodeIndex") int bci) {
            setter.setBoolean(bytecode, frame, true);
        }

        @Fallback
        public static void doNoMatch(VirtualFrame frame, int constantOperand, LocalAccessor setter, Object arg,
                        @Bind BytecodeNode bytecode,
                        @Bind("$bytecodeIndex") int bci) {
            setter.setBoolean(bytecode, frame, false);
        }
    }

    @Instrumentation
    @ConstantOperand(type = int.class, specifyAtEnd = true)
    public static final class ReplaceValue {
        @Specialization
        public static int doInt(@SuppressWarnings("unused") Object ignored, int replacement) {
            return replacement;
        }
    }

    /**
     * Regression test: constant operand names should be transformed to prevent local variable conflicts in codegen.
     */
    @Operation
    @ConstantOperand(type = Object.class, name = "root")
    public static final class OperationWithRootConstantName {
        @Specialization
        public static void doObject(@SuppressWarnings("unused") Object constant) {
            // do nothing
        }
    }
}

@GenerateBytecode(version = BytecodeVersion.LATEST, languageClass = BytecodeDSLTestLanguage.class)
abstract class ConstantOperandsInPrologTestRootNode extends RootNode implements BytecodeRootNode {
    public final List<Object> prologEvents = new ArrayList<>();

    protected ConstantOperandsInPrologTestRootNode(BytecodeDSLTestLanguage language, FrameDescriptor frameDescriptor) {
        super(language, frameDescriptor);
    }

    @Prolog
    @ConstantOperand(type = String.class)
    @ConstantOperand(type = int.class, specifyAtEnd = true)
    public static final class PrologOperation {
        @Specialization
        @TruffleBoundary
        public static void doVoid(String name, int number, @Bind ConstantOperandsInPrologTestRootNode root) {
            root.prologEvents.add(name);
            root.prologEvents.add(number);
        }
    }

}

@GenerateBytecode(version = BytecodeVersion.LATEST, languageClass = BytecodeDSLTestLanguage.class)
@SuppressWarnings("unused")
abstract class ConstantOperandErrorRootNode extends RootNode implements BytecodeRootNode {
    protected ConstantOperandErrorRootNode(BytecodeDSLTestLanguage language, FrameDescriptor frameDescriptor) {
        super(language, frameDescriptor);
    }

    @Operation
    @ConstantOperand(type = int.class)
    public static final class NotEnoughBeginOperands1 {
        @ExpectError("Specialization should declare at least 1 operand (one for each ConstantOperand).")
        @Specialization
        public static void doOperation(VirtualFrame frame) {
        }
    }

    @Operation
    @ConstantOperand(type = int.class)
    @ConstantOperand(type = double.class)
    public static final class NotEnoughBeginOperands2 {
        @ExpectError("Specialization should declare at least 2 operands (one for each ConstantOperand).")
        @Specialization
        public static void doOperation(VirtualFrame frame, int const1) {
        }
    }

    @Operation
    @ConstantOperand(type = int.class, specifyAtEnd = true)
    public static final class NotEnoughEndOperands1 {
        @ExpectError("Specialization should declare at least 1 operand (one for each ConstantOperand).")
        @Specialization
        public static void doOperation(VirtualFrame frame) {
        }
    }

    @Operation
    @ConstantOperand(type = int.class, specifyAtEnd = true)
    @ConstantOperand(type = double.class, specifyAtEnd = true)
    public static final class NotEnoughEndOperands2 {
        @ExpectError("Specialization should declare at least 2 operands (one for each ConstantOperand).")
        @Specialization
        public static void doOperation(VirtualFrame frame, int const1) {
        }
    }

    @Operation
    @ConstantOperand(type = int.class)
    @ConstantOperand(type = int.class, specifyAtEnd = true)
    public static final class NotEnoughBeginOrEndOperands {
        @ExpectError("Specialization should declare at least 2 operands (one for each ConstantOperand).")
        @Specialization
        public static void doOperation(VirtualFrame frame, int const1) {
        }
    }

    @Operation
    @ConstantOperand(type = int.class)
    @ConstantOperand(type = int.class, specifyAtEnd = true)
    public static final class DifferentDynamicArgumentCount {
        @Specialization
        public static void doOperation(VirtualFrame frame, int const1, Object dynamic1, int const2) {
        }

        @ExpectError("Error calculating operation signature: all specializations must have the same number of operands.")
        @Specialization
        public static void doOperation2(VirtualFrame frame, int const1, Object dynamic1, Object dynamic2, int const2) {
        }
    }

    @Operation
    @ConstantOperand(type = int.class)
    @ConstantOperand(type = double.class, specifyAtEnd = true)
    public static final class IncompatibleOperandType1 {
        @Specialization
        public static void doOperation(VirtualFrame frame,
                        int const1,
                        Object dynamic1,
                        @ExpectError("Constant operand parameter must have type double.") String const2) {
        }

        @Specialization
        public static void doOperation2(VirtualFrame frame,
                        @ExpectError("Constant operand parameter must have type int.") double const1,
                        Object dynamic1,
                        double const2) {
        }
    }

    @Operation
    @ConstantOperand(type = int.class)
    @ConstantOperand(type = String.class)
    @ConstantOperand(type = double.class, specifyAtEnd = true)
    @ConstantOperand(type = int[].class, specifyAtEnd = true)
    public static final class IncompatibleOperandType2 {
        @Specialization
        public static void doOperation(VirtualFrame frame,
                        int const1,
                        @ExpectError("Constant operand parameter must have type String.") int const2,
                        Object dynamic1,
                        double const3,
                        @ExpectError("Constant operand parameter must have type int[].") double const4) {
        }

        @Specialization
        public static void doOperation2(VirtualFrame frame,
                        @ExpectError("Constant operand parameter must have type int.") double const1,
                        String const2,
                        Object dynamic1,
                        @ExpectError("Constant operand parameter must have type double.") String const3,
                        int[] const4) {
        }
    }

    @ExpectError("Nodes cannot be used as constant operands.")
    @Operation
    @ConstantOperand(type = Node.class)
    public static final class NodeConstant {
        @Specialization
        public static void doNode(Node n) {
        }
    }

    // No error expected.
    @Operation
    @ConstantOperand(type = RootNode.class)
    public static final class RootNodeConstant {
        @Specialization
        public static void doNode(RootNode n) {
        }
    }

    @ExpectError("An @EpilogReturn operation cannot declare constant operands.")
    @EpilogReturn
    @ConstantOperand(type = int.class)
    public static final class ConstantOperandInEpilogReturn {
        @Specialization
        public static Object doEpilog(VirtualFrame frame, int const1, Object returnValue) {
            return returnValue;
        }
    }

    @ExpectError("An @EpilogExceptional operation cannot declare constant operands.")
    @EpilogExceptional
    @ConstantOperand(type = int.class)
    public static final class ConstantOperandInEpilogExceptional {
        @Specialization
        public static void doEpilog(VirtualFrame frame, int const1, AbstractTruffleException ate) {
        }
    }

    @Operation
    @ExpectError("Constant operands with non-zero dimensions are not supported.")
    @ConstantOperand(type = int[].class, dimensions = 1)
    public static final class UnsupportedDimensions {
        @Specialization
        public static void doOperation(VirtualFrame frame, int[] consts) {
        }
    }

    @Operation
    @ExpectError("MaterializedLocalAccessor cannot be used because materialized local accesses are disabled.%")
    @ConstantOperand(type = MaterializedLocalAccessor.class)
    public static final class UnsupportedMaterializedLocalAccessor {
        @Specialization
        public static void doOperation(VirtualFrame frame, MaterializedLocalAccessor accessor) {
        }
    }

    // warnings

    @ExpectWarning({
                    "Specializations use multiple different names for this operand ([foo, bar, baz]). It is recommended to use the same name in each specialization or to explicitly provide a name for the operand.",
                    "Specializations use multiple different names for this operand ([a, b, c]). It is recommended to use the same name in each specialization or to explicitly provide a name for the operand."
    })
    @Operation
    @ConstantOperand(type = int.class)
    @ConstantOperand(type = int.class, specifyAtEnd = true)
    public static final class AmbiguousInferredParameterName {
        @Specialization
        public static void doOperation(VirtualFrame frame, int foo, int dynamic1, int a) {
        }

        @Specialization
        public static void doOperation2(VirtualFrame frame, int bar, String dynamic1, int b) {
        }

        @Specialization
        public static void doOperation3(VirtualFrame frame, int baz, Object dynamic1, int c) {
        }
    }

    @ExpectWarning("The specifyAtEnd attribute is unnecessary. This operation does not take any dynamic operands, so all operands will be provided to a single emitExplicitSpecifyAtEndTrue method.")
    @Operation
    @ConstantOperand(type = int.class, specifyAtEnd = true)
    public static final class ExplicitSpecifyAtEndTrue {
        @Specialization
        public static void doOperation(VirtualFrame frame, int const1) {
        }
    }

    @ExpectWarning("The specifyAtEnd attribute is unnecessary. This operation does not take any dynamic operands, so all operands will be provided to a single emitExplicitSpecifyAtEndFalse method.")
    @Operation
    @ConstantOperand(type = int.class, specifyAtEnd = false)
    public static final class ExplicitSpecifyAtEndFalse {
        @Specialization
        public static void doOperation(VirtualFrame frame, int const1) {
        }
    }

    @ExpectWarning("The specifyAtEnd attribute is unnecessary. This operation does not take any dynamic operands, so all operands will be provided to a single emitExplicitSpecifyAtEndInstrumentation method.")
    @Instrumentation
    @ConstantOperand(type = int.class, specifyAtEnd = true)
    public static final class ExplicitSpecifyAtEndInstrumentation {
        @Specialization
        public static void doOperation(VirtualFrame frame, int const1) {
        }
    }

    /**
     * Regression test: using the name "returnValue" for a constant conflicted with an internal
     * parameter name. Operations with operands named "returnValue" should be permitted without
     * issue. Operand names that cannot be Java identifiers are disallowed.
     */
    @Operation
    @ConstantOperand(type = Object.class, name = "returnValue")
    public static final class OperationWithPermittedConstantName {
        @Specialization
        public static void doObject(@SuppressWarnings("unused") Object constant) {
            // do nothing
        }
    }

    @Operation
    @ExpectWarning({
                    "Invalid constant operand name \" \". Operand name must be a valid Java identifier.",
                    "Invalid constant operand name \"4abc\". Operand name must be a valid Java identifier.",
                    "Invalid constant operand name \"returnValue#\". Operand name must be a valid Java identifier.",
    })
    @ConstantOperand(type = Object.class, name = " ")
    @ConstantOperand(type = Object.class, name = "4abc")
    @ConstantOperand(type = Object.class, name = "returnValue#")
    public static final class OperationWithForbiddenConstantName {
        @Specialization
        @SuppressWarnings("unused")
        public static void doObject(Object const1, Object const2, Object const3) {
            // do nothing
        }

    }
}
