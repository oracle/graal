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
package com.oracle.truffle.api.bytecode.test.examples;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.function.Supplier;

import org.junit.Test;

import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.TruffleOptions;
import com.oracle.truffle.api.bytecode.BytecodeBuilder;
import com.oracle.truffle.api.bytecode.BytecodeConfig;
import com.oracle.truffle.api.bytecode.BytecodeDescriptor;
import com.oracle.truffle.api.bytecode.BytecodeParser;
import com.oracle.truffle.api.bytecode.BytecodeRootNode;
import com.oracle.truffle.api.bytecode.BytecodeRootNodes;
import com.oracle.truffle.api.bytecode.BytecodeVersion;
import com.oracle.truffle.api.bytecode.ConstantOperand;
import com.oracle.truffle.api.bytecode.GenerateBytecode;
import com.oracle.truffle.api.bytecode.Operation;
import com.oracle.truffle.api.bytecode.ShortCircuitOperation;
import com.oracle.truffle.api.bytecode.serialization.BytecodeDeserializer;
import com.oracle.truffle.api.bytecode.serialization.BytecodeSerializer;
import com.oracle.truffle.api.bytecode.serialization.SerializationUtils;
import com.oracle.truffle.api.bytecode.test.BytecodeDSLTestLanguage;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.api.source.SourceSection;

/**
 * Serialization allows you to persist bytecode nodes (say, to disk) by encoding them as an array of
 * bytes. These bytes can be deserialized to produce the original bytecode nodes. This technique can
 * be useful to avoid re-parsing a source program multiple times (similar to CPython's .pyc files).
 * <p>
 * When serialization is enabled, the Bytecode DSL generates most of the serialization logic
 * automatically. A language only needs to specify how to encode/decode its constants, and the
 * generated code handles the rest. This tutorial will explain how to integrate serialization with
 * your Bytecode DSL interpreter.
 */
public class SerializationTutorial {
    /**
     * The first step to using serialization is to enable it in the generated code. Modifying your
     * {@link GenerateBytecode} specification, set {@code enableSerialization = true}. Then, rebuild
     * your project to update the generated interpreter.
     * <p>
     * When serialization is enabled, the interpreter's {@link BytecodeDescriptor} provides
     * methods that you can use to serialize/deserialize your bytecode nodes. The Bytecode DSL also
     * validates that all of the non-{@code transient} fields (which will be serialized) are
     * reachable.
     */
    @GenerateBytecode(version = BytecodeVersion.LATEST, languageClass = BytecodeDSLTestLanguage.class, enableSerialization = true)
    @ShortCircuitOperation(name = "Or", operator = ShortCircuitOperation.Operator.OR_RETURN_CONVERTED, booleanConverter = SerializableBytecodeNode.AsBoolean.class)
    public abstract static class SerializableBytecodeNode extends RootNode implements BytecodeRootNode {
        public static final Object NULL = new Object();

        /**
         * All non-{@code transient} mutable fields will be included in serialization. This includes
         * fields in parent classes. All of these fields must be visible to the generated root node
         * (i.e., at least package-visible or {@code protected} if the class declaring the field is
         * in another package).
         */
        protected String name = null; // will be serialized
        protected transient String transientField = null; // will not be serialized

        protected SerializableBytecodeNode(BytecodeDSLTestLanguage language, FrameDescriptor frameDescriptor) {
            super(language, frameDescriptor);
        }

        @Operation
        public static final class Add {
            @Specialization
            public static int doInt(int x, int y) {
                return x + y;
            }
        }

        @Operation
        @ConstantOperand(type = int.class, name = "constant")
        public static final class AddConstant {
            @Specialization
            public static int doInt(int constant, int value) {
                return constant + value;
            }
        }

        @Operation
        public static final class ArrayRead {
            @Specialization
            public static Object doObjectArray(Object[] arr, int i) {
                return arr[i];
            }
        }

        @Operation
        public static final class ArrayLength {
            @Specialization
            public static int doObjectArray(Object[] arr) {
                return arr.length;
            }
        }

        @Operation
        public static final class LessThan {
            @Specialization
            public static boolean doInt(int x, int y) {
                return x < y;
            }
        }

        @Operation
        public static final class AsBoolean {
            @Specialization
            public static boolean doBoolean(boolean b) {
                return b;
            }
        }
    }

    /**
     * The Bytecode DSL automatically generates a serialization encoding and the logic to
     * serialize/deserialize bytecode. This logic persists the execution data (bytecode, constants,
     * etc.) and the non-{@code transient} fields of each root node.
     * <p>
     * The actual encoding is not exposed to the language, but the way that nodes are serialized is
     * important: serialization replays the parser, recording the sequence of
     * {@link BytecodeBuilder} calls invoked by the {@link BytecodeParser} as bytes. Any
     * non-{@code transient} field values set inside the parser will be persisted as well. To
     * rebuild the nodes at a later time, deserialization replays the builder calls and restores the
     * field values. Importantly, this means that parsers should not have side effects aside from
     * field stores (e.g., calls to non-builder methods), because they are not captured by
     * serialization.
     * <p>
     * The serialization logic cannot encode/decode user objects, such as {@code LoadConstant}
     * constants, {@link ConstantOperand} values, and root node fields. Languages must provide the
     * serialization logic for these objects themselves using {@link BytecodeSerializer} and
     * {@link BytecodeDeserializer} instances.
     * <p>
     * Before we define our own serialization logic, let's quickly define a concrete program to use
     * as a running example. This program takes an integer n and returns information about the n-th
     * planet in our solar system.
     */
    record Planet(String name, int diameterInKm) {
    }

    static final Object[] PLANETS = new Object[]{
                    new Planet("Mercury", 4879), new Planet("Venus", 12104), new Planet("Earth", 12756), new Planet("Mars", 3475),
                    new Planet("Jupiter", 142984), new Planet("Saturn", 120536), new Planet("Uranus", 51118), new Planet("Neptune", 49528)
    };

    /**
     * This parser hard-codes a program just for testing. Typically, your parser should call into a
     * parser framework (e.g., a tree visitor) with a given input program.
     */
    static final BytecodeParser<SerializableBytecodeNodeGen.Builder> PARSER = b -> {
        // @formatter:off
        b.beginRoot();
            // return (n < 0 or PLANETS.length - 1 < n) ? NULL : PLANETS[n]
            b.beginReturn();
                b.beginConditional();
                    b.beginOr();
                        b.beginLessThan();
                            b.emitLoadArgument(0);
                            b.emitLoadConstant(0);
                        b.endLessThan();

                        b.beginLessThan();
                            b.beginAddConstant(-1);
                                b.beginArrayLength();
                                    b.emitLoadConstant(PLANETS);
                                b.endArrayLength();
                            b.endAddConstant();

                            b.emitLoadArgument(0);
                        b.endLessThan();
                    b.endOr();

                    b.emitLoadConstant(SerializableBytecodeNode.NULL);

                    b.beginArrayRead();
                        b.emitLoadConstant(PLANETS);
                        b.emitLoadArgument(0);
                    b.endArrayRead();

                b.endConditional();
            b.endReturn();
        SerializableBytecodeNode root = b.endRoot();
        root.name = "getPlanet";
        root.transientField = "I won't be serialized";
        // @formatter:on
    };

    /**
     * Let's write a quick test for this program -- we'll want it for later.
     */
    public void doTest(SerializableBytecodeNode rootNode) {
        RootCallTarget callTarget = rootNode.getCallTarget();
        for (int i = 0; i < PLANETS.length; i++) {
            assertEquals(PLANETS[i], callTarget.call(i));
        }
        assertEquals(SerializableBytecodeNode.NULL, callTarget.call(-1));
        assertEquals(SerializableBytecodeNode.NULL, callTarget.call(PLANETS.length));
    }

    @Test
    public void testProgram() {
        BytecodeRootNodes<SerializableBytecodeNode> nodes = SerializableBytecodeNodeGen.BYTECODE.create(getLanguage(), BytecodeConfig.DEFAULT, PARSER);
        SerializableBytecodeNode rootNode = nodes.getNode(0);

        // The fields are set by the parser.
        assertEquals("getPlanet", rootNode.name);
        assertEquals("I won't be serialized", rootNode.transientField);

        doTest(rootNode);
    }

    /**
     * Now, we return to our goal of implementing serialization. As mentioned above, a language
     * provides the logic for encoding/decoding language constants by defining
     * {@link BytecodeSerializer} and {@link BytecodeDeserializer} objects. Both objects should
     * agree on an unambiguous encoding for constants.
     * <p>
     * Let's define the actual {@link BytecodeSerializer}. We define a set of type codes for each
     * kind of constant that can appear in the bytecode/as a field. For each constant kind, the
     * serializer encodes all of the information required for a value to be reconstructed during
     * deserialization.
     */
    static final byte TYPE_INT = 0;
    static final byte TYPE_STRING = 1;
    static final byte TYPE_NULL = 2;
    static final byte TYPE_OBJECT_ARRAY = 3;
    static final byte TYPE_PLANET = 4;

    static class ExampleBytecodeSerializer implements BytecodeSerializer {
        @Override
        public void serialize(SerializerContext context, DataOutput buffer, Object object) throws IOException {
            if (object instanceof Integer i) {
                // For ints, we encode the int value.
                buffer.writeByte(TYPE_INT);
                buffer.writeInt(i);
            } else if (object instanceof String s) {
                // For strings, we encode the String value.
                buffer.writeByte(TYPE_STRING);
                buffer.writeUTF(s); // encode the String value
            } else if (object == SerializableBytecodeNode.NULL) {
                // For NULL, the type code *is* the encoding.
                buffer.writeByte(TYPE_NULL);
            } else if (object instanceof Object[] arr) {
                // For arrays, we encode the length and then recursively encode each array element.
                buffer.writeByte(TYPE_OBJECT_ARRAY);
                buffer.writeInt(arr.length);
                for (Object o : arr) {
                    serialize(context, buffer, o);
                }
            } else if (object instanceof Planet p) {
                // For Planets, we encode the name and diameter.
                buffer.writeByte(TYPE_PLANET);
                buffer.writeUTF(p.name);
                buffer.writeInt(p.diameterInKm);
            } else {
                // It takes some trial and error to cover all of the constants used in your
                // interpreter. It can be helpful to provide a useful fallback message.
                throw new AssertionError("Unsupported constant " + object);
            }
        }
    }

    /**
     * Let's check that the serializer works. The
     * {@link BytecodeDescriptor#serializeBuilderBytecode} method is available through
     * {@code SerializableBytecodeNodeGen.BYTECODE}. The method takes a few arguments:
     * <ol>
     * <li>A {@link DataOutput} buffer to write the bytes to.</li>
     * <li>The {@link BytecodeSerializer} object.</li>
     * <li>The {@link BytecodeParser} parser that gets invoked to perform serialization.</li>
     * </ol>
     */
    @Test
    public void testSerialize() throws IOException {
        // Set up our output buffer.
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        // Invoke serializeBuilderBytecode.
        SerializableBytecodeNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(output), new ExampleBytecodeSerializer(), PARSER);

        // The results will be written to the output buffer.
        byte[] serialized = output.toByteArray();

        // Since we haven't defined the deserializer, we can't do anything with the bytes yet, but
        // we can validate that the array is non-empty.
        assertNotEquals(0, serialized.length);
    }

    /**
     * Now, we can define the deserializer. For each constant kind, the deserializer should
     * reconstruct values using the same encoding defined by the serializer.
     */
    static class ExampleBytecodeDeserializer implements BytecodeDeserializer {
        @Override
        public Object deserialize(DeserializerContext context, DataInput buffer) throws IOException {
            byte typeCode = buffer.readByte();
            return doDeserialize(context, buffer, typeCode);
        }

        protected Object doDeserialize(DeserializerContext context, DataInput buffer, byte typeCode) throws IOException {
            return switch (typeCode) {
                case TYPE_INT -> buffer.readInt();
                case TYPE_STRING -> buffer.readUTF();
                case TYPE_NULL -> SerializableBytecodeNode.NULL;
                case TYPE_OBJECT_ARRAY -> {
                    int length = buffer.readInt();
                    Object[] result = new Object[length];
                    for (int i = 0; i < length; i++) {
                        result[i] = deserialize(context, buffer);
                    }
                    yield result;
                }
                case TYPE_PLANET -> {
                    String name = buffer.readUTF();
                    int diameter = buffer.readInt();
                    yield new Planet(name, diameter);
                }
                default -> throw new AssertionError("Unknown type code " + typeCode);
            };
        }
    }

    /**
     * Finally, we can test the serialization process end-to-end. The
     * {@link BytecodeDescriptor#deserializeBuilderBytecode} method is available through the same
     * descriptor. The method takes a few arguments:
     * <ol>
     * <li>A {@link TruffleLanguage} language used when creating each root node</li>
     * <li>A {@link BytecodeConfig} config that specifies which metadata to parse from the
     * serialized bytes (serialization encodes all metadata).</li>
     * <li>A {@link Supplier} that supplies a {@link DataInput} to read.
     * Deserialization can happen multiple times because of reparsing. The supplier is responsible
     * for producing a fresh {@link DataInput} each time it is called.</li>
     * <li>The {@link BytecodeDeserializer} object.</li>
     * </ol>
     */
    @Test
    public void testRoundTrip() throws IOException {
        // First, serialize the program to get a byte array.
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        SerializableBytecodeNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(output), new ExampleBytecodeSerializer(), PARSER);
        byte[] serialized = output.toByteArray();

        // Now, deserialize the bytes to produce a BytecodeRootNodes instance.
        Supplier<DataInput> builderBytecodeInput = () -> SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(serialized));
        BytecodeRootNodes<SerializableBytecodeNode> nodes = SerializableBytecodeNodeGen.BYTECODE.deserializeBuilderBytecode(
                        getLanguage(),
                        BytecodeConfig.DEFAULT,
                        builderBytecodeInput,
                        new ExampleBytecodeDeserializer());

        // It should produce a single root node.
        assertEquals(1, nodes.count());
        SerializableBytecodeNode rootNode = nodes.getNode(0);

        // The name field, set inside the parser, is restored, but the transient field is not.
        assertEquals("getPlanet", rootNode.name);
        assertNull(rootNode.transientField);

        // Finally, the root node should have the same semantics as the original program.
        doTest(rootNode);
    }

    /*
     * The above example should give you enough information to implement basic serialization in your
     * language. The rest of this tutorial covers some of the more advanced features of
     * serialization.
     */

    /**
     * <strong>Serializing existing {@link BytecodeRootNodes}</strong>
     * <p>
     * In addition to {@link BytecodeDescriptor#serializeBuilderBytecode}, the Bytecode DSL also
     * defines a {@link BytecodeRootNodes#serializeBuilderBytecode} method to serialize an existing
     * {@link BytecodeRootNodes} instance.
     * <p>
     * This method does the same thing as {@link BytecodeDescriptor#serializeBuilderBytecode}, with
     * one subtle difference: when serializing fields, it uses the existing nodes' fields, rather
     * than the values of the fields set by the parser. We can illustrate this by modifying the name
     * before serialization.
     */
    @Test
    public void testSerializeInstanceMethod() throws IOException {
        // Parse (just like before).
        BytecodeRootNodes<SerializableBytecodeNode> nodes = SerializableBytecodeNodeGen.BYTECODE.create(getLanguage(), BytecodeConfig.DEFAULT, PARSER);
        SerializableBytecodeNode rootNode = nodes.getNode(0);
        assertEquals("getPlanet", rootNode.name);

        // Modify the field.
        rootNode.name = "myRootNode";

        // Serialize using the instance method.
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        nodes.serializeBuilderBytecode(new DataOutputStream(output), new ExampleBytecodeSerializer());
        byte[] serialized = output.toByteArray();

        // Now, deserialize (just like before).
        Supplier<DataInput> builderBytecodeInput = () -> SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(serialized));
        BytecodeRootNodes<SerializableBytecodeNode> deserializedNodes = SerializableBytecodeNodeGen.BYTECODE.deserializeBuilderBytecode(
                        getLanguage(),
                        BytecodeConfig.DEFAULT,
                        builderBytecodeInput,
                        new ExampleBytecodeDeserializer());

        // Test the result.
        assertEquals(1, deserializedNodes.count());
        SerializableBytecodeNode deserializedRootNode = deserializedNodes.getNode(0);
        doTest(deserializedRootNode);

        // The modified name is restored after deserialization.
        assertEquals("myRootNode", deserializedRootNode.name);
    }

    /**
     * <strong>Metadata</strong>
     * <p>
     * The source and instrumentation metadata provided by the parser is included during
     * serialization. Here's an example program that annotates its operations with source
     * information.
     */
    static final Source SOURCE = Source.newBuilder(BytecodeDSLTestLanguage.ID, "return arg + 1", "source1.src").build();

    static final BytecodeParser<SerializableBytecodeNodeGen.Builder> PARSER_WITH_SOURCES = b -> {
        // @formatter:off
        b.beginRoot();
        b.beginSource(SOURCE);
            // return arg + 1
            b.beginSourceSection(0, 14);
            b.beginReturn();
                // arg + 1
                b.beginSourceSection(7, 7);
                b.beginAdd();
                    // arg
                    b.beginSourceSection(7, 3);
                    b.emitLoadArgument(0);
                    b.endSourceSection();
                    // 1
                    b.beginSourceSection(13, 1);
                    b.emitLoadConstant(1);
                    b.endSourceSection();
                b.endAdd();
                b.endSourceSection();
            b.endReturn();
            b.endSourceSection();
        b.endSource();
        SerializableBytecodeNode rootNode = b.endRoot();
        rootNode.name = "addOne";
        // @formatter:on
    };

    /**
     * And here's some test code to ensure it works normally.
     */
    public void doTestSourceProgram(SerializableBytecodeNode rootNode) {
        assertEquals(42, rootNode.getCallTarget().call(41));
        SourceSection section = rootNode.ensureSourceSection();
        assertNotNull(section);
        assertEquals(BytecodeDSLTestLanguage.ID, section.getSource().getLanguage());
        assertEquals("source1.src", section.getSource().getName());
        assertEquals("return arg + 1", section.getCharacters());
    }

    @Test
    public void testSourceProgram() {
        BytecodeRootNodes<SerializableBytecodeNode> nodes = SerializableBytecodeNodeGen.BYTECODE.create(getLanguage(), BytecodeConfig.DEFAULT, PARSER_WITH_SOURCES);
        assertEquals(1, nodes.count());
        doTestSourceProgram(nodes.getNode(0));
    }

    /**
     * The serialization logic automatically encodes all of this metadata <em>except</em> for
     * {@link Source}s. We can see this if we try to serialize the program.
     */
    @Test
    public void testSerializeSourceProgram() throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            SerializableBytecodeNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(output), new ExampleBytecodeSerializer(), PARSER_WITH_SOURCES);
            fail("should not reach here");
        } catch (AssertionError ex) {
            assertTrue(ex.getMessage().startsWith("Unsupported constant"));
        }
    }

    /**
     * Since {@link Source}s are constructed in many different ways, it's up to the language to
     * define how to encode/decode {@link Source}s. We can extend the serializer and deserializer as
     * follows.
     */
    static final byte TYPE_SOURCE = 5;

    static class ExampleBytecodeSerializerWithSources extends ExampleBytecodeSerializer {
        @Override
        public void serialize(SerializerContext context, DataOutput buffer, Object object) throws IOException {
            if (object instanceof Source source) {
                buffer.writeByte(TYPE_SOURCE);
                // Serialize the name.
                buffer.writeUTF(source.getName());
                /*
                 * Serialize the characters.
                 *
                 * Note: serializing the full source characters is a naive way to serialize Sources.
                 * Your encoding should reflect the constraints and needs of your language (e.g., a
                 * file path may be enough to reconstruct a Source at some later point in time).
                 */
                buffer.writeUTF(source.getCharacters().toString());
            } else {
                // Fall back on the base serializer.
                super.serialize(context, buffer, object);
            }
        }
    }

    static class ExampleBytecodeDeserializerWithSources extends ExampleBytecodeDeserializer {
        @Override
        protected Object doDeserialize(DeserializerContext context, DataInput buffer, byte typeCode) throws IOException {
            if (typeCode == TYPE_SOURCE) {
                String name = buffer.readUTF();
                String contents = buffer.readUTF();
                return Source.newBuilder(BytecodeDSLTestLanguage.ID, contents, name).build();
            } else {
                // Fall back on the base deserializer.
                return super.doDeserialize(context, buffer, typeCode);
            }
        }
    }

    /**
     * The source info should be available after a serialization + deserialization round trip.
     */
    @Test
    public void testSourceProgramRoundTrip() throws IOException {
        // Do a serialize + deserialize round trip.
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        SerializableBytecodeNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(output), new ExampleBytecodeSerializerWithSources(), PARSER_WITH_SOURCES);
        byte[] serialized = output.toByteArray();
        Supplier<DataInput> builderBytecodeInput = () -> SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(serialized));
        BytecodeRootNodes<SerializableBytecodeNode> nodes = SerializableBytecodeNodeGen.BYTECODE.deserializeBuilderBytecode(
                        getLanguage(),
                        BytecodeConfig.DEFAULT,
                        builderBytecodeInput,
                        new ExampleBytecodeDeserializerWithSources());

        assertEquals(1, nodes.count());
        SerializableBytecodeNode rootNode = nodes.getNode(0);

        // Test that the behaviour and source information is the same.
        doTestSourceProgram(rootNode);
    }

    /**
     * <strong>Root node constants</strong>
     * <p>
     * Recall that one parser invocation can produce multiple root nodes (e.g., nested nodes).
     * Here's an example program that returns a different root node depending on the value of its
     * first argument.
     */
    static final BytecodeParser<SerializableBytecodeNodeGen.Builder> MULTIPLE_ROOT_NODES_PARSER = b -> {
        // @formatter:off
        b.beginRoot();
            // def plusOne(x) = x + 1
            b.beginRoot();
                b.beginReturn();
                    b.beginAddConstant(1);
                        b.emitLoadArgument(0);
                    b.endAddConstant();
                b.endReturn();
            SerializableBytecodeNode plusOne = b.endRoot();
            plusOne.name = "plusOne";

            // def timesTwo(x) = x + x
            b.beginRoot();
                b.beginReturn();
                    b.beginAdd();
                        b.emitLoadArgument(0);
                        b.emitLoadArgument(0);
                    b.endAdd();
                b.endReturn();
            SerializableBytecodeNode timesTwo = b.endRoot();
            timesTwo.name = "timesTwo";

            // return arg ? plusOne : timesTwo
            b.beginReturn();
                b.beginConditional();
                    b.emitLoadArgument(0);
                    b.emitLoadConstant(plusOne);
                    b.emitLoadConstant(timesTwo);
                b.endConditional();
            b.endReturn();
        SerializableBytecodeNode rootNode = b.endRoot();
        rootNode.name = "rootNode";
        // @formatter:on
    };

    /**
     * And here's some test code to ensure it works normally.
     */
    public void doTestMultipleRootNodes(SerializableBytecodeNode rootNode) {
        assertEquals("rootNode", rootNode.name);

        RootCallTarget callTarget = rootNode.getCallTarget();
        SerializableBytecodeNode plusOne = (SerializableBytecodeNode) callTarget.call(true);
        assertEquals("plusOne", plusOne.name);
        assertEquals(42, plusOne.getCallTarget().call(41));

        SerializableBytecodeNode timesTwo = (SerializableBytecodeNode) callTarget.call(false);
        assertEquals("timesTwo", timesTwo.name);
        assertEquals(42, timesTwo.getCallTarget().call(21));
    }

    /**
     * Serialization is designed to support multiple root nodes. However, if one root node
     * references a second root node as a constant, your custom serializer needs a way to encode a
     * reference to the second node. The {@link BytecodeSerializer.SerializerContext} and
     * {@link BytecodeDeserializer.DeserializerContext} parameters allow us to encode other root
     * nodes (from the same parse) as constants. We can extend the serializer and deserializer as
     * follows.
     */
    static final byte TYPE_ROOT_NODE = 6;

    static class ExampleBytecodeSerializerWithRootNodes extends ExampleBytecodeSerializer {
        @Override
        public void serialize(SerializerContext context, DataOutput buffer, Object object) throws IOException {
            if (object instanceof SerializableBytecodeNode rootNode) {
                buffer.writeByte(TYPE_ROOT_NODE);
                // Use the context to write a reference to the root node. This root node must be
                // declared by the current parse, otherwise the behaviour is undefined.
                context.writeBytecodeNode(buffer, rootNode);
            } else {
                // Fall back on the base serializer.
                super.serialize(context, buffer, object);
            }
        }
    }

    static class ExampleBytecodeDeserializerWithRootNodes extends ExampleBytecodeDeserializer {
        @Override
        protected Object doDeserialize(DeserializerContext context, DataInput buffer, byte typeCode) throws IOException {
            if (typeCode == TYPE_ROOT_NODE) {
                // Use the context to read the root node.
                return context.readBytecodeNode(buffer);
            } else {
                // Fall back on the base deserializer.
                return super.doDeserialize(context, buffer, typeCode);
            }
        }
    }

    /**
     * The program should work the same way after a serialization + deserialization round trip.
     */
    @Test
    public void testMultipleRootNodesRoundTrip() throws IOException {
        // First, let's parse the nodes normally and test the behaviour.
        BytecodeRootNodes<SerializableBytecodeNode> nodes = SerializableBytecodeNodeGen.BYTECODE.create(getLanguage(), BytecodeConfig.DEFAULT, MULTIPLE_ROOT_NODES_PARSER);
        assertEquals(3, nodes.count());
        SerializableBytecodeNode rootNode = nodes.getNode(0);
        doTestMultipleRootNodes(rootNode);

        // Now, let's do a serialize + deserialize round trip and test the behaviour.
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        nodes.serializeBuilderBytecode(new DataOutputStream(output), new ExampleBytecodeSerializerWithRootNodes());
        byte[] serialized = output.toByteArray();
        Supplier<DataInput> builderBytecodeInput = () -> SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(serialized));
        BytecodeRootNodes<SerializableBytecodeNode> roundTripNodes = SerializableBytecodeNodeGen.BYTECODE.deserializeBuilderBytecode(
                        getLanguage(),
                        BytecodeConfig.DEFAULT,
                        builderBytecodeInput,
                        new ExampleBytecodeDeserializerWithRootNodes());

        assertEquals(3, roundTripNodes.count());
        SerializableBytecodeNode roundTripRootNode = roundTripNodes.getNode(0);
        doTestMultipleRootNodes(roundTripRootNode);
    }

    /**
     * <strong>Execution bytecode</strong>
     * <p>
     * Deserializing a builder payload replays builder calls to construct the bytecodes. To reduce
     * this work at startup, {@link BytecodeDescriptor#serializeExecutionBytecode} can produce an
     * additional payload containing the executable bytecodes and metadata for a particular
     * {@link BytecodeConfig}.
     * <p>
     * Supply both payloads to {@link BytecodeDescriptor#deserializeExecutionBytecode}. Its execution
     * input function receives the requested configuration, augmented with globally enabled metadata
     * or instrumentation. Return an input for a matching payload to load the bytecodes directly, or
     * {@code null} to replay the builder payload. A returned payload with a mismatched configuration
     * causes an error. The builder payload is also needed for later metadata updates, which always
     * replay the builder calls.
     * <p>
     * This example serializes the source program's execution bytecode with
     * {@link BytecodeConfig#DEFAULT}, omitting source information. The input helpers count how
     * often each payload is requested, showing that requesting sources later reads the builder
     * payload without reopening the execution bytecode payload.
     */
    @Test
    public void testExecutionBytecodeSourceProgramRoundTrip() throws IOException {
        // Serialize both payloads. It is up to the language to decide how to persist these
        // payloads (e.g., in separate files or one file).
        ExampleBytecodeSerializerWithSources serializer = new ExampleBytecodeSerializerWithSources();
        ByteArrayOutputStream builderBytecodeOutput = new ByteArrayOutputStream();
        SerializableBytecodeNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(builderBytecodeOutput), serializer, PARSER_WITH_SOURCES);
        ByteArrayOutputStream executionBytecodeOutput = new ByteArrayOutputStream();
        SerializableBytecodeNodeGen.BYTECODE.serializeExecutionBytecode(getLanguage(), new DataOutputStream(executionBytecodeOutput), BytecodeConfig.DEFAULT, serializer, PARSER_WITH_SOURCES);

        // Deserialize the bytecodes, requesting the DEFAULT config used by the execution bytecode payload.
        CountingInputSupplier builderBytecodeInput = new CountingInputSupplier(builderBytecodeOutput.toByteArray());
        CountingInputSupplier executionBytecodeInput = new CountingInputSupplier(executionBytecodeOutput.toByteArray());
        BytecodeRootNodes<SerializableBytecodeNode> nodes = SerializableBytecodeNodeGen.BYTECODE.deserializeExecutionBytecode(
                        getLanguage(), BytecodeConfig.DEFAULT, builderBytecodeInput,
                        config -> config.matches(BytecodeConfig.DEFAULT) ? executionBytecodeInput.get() : null,
                        new ExampleBytecodeDeserializerWithSources());
        assertEquals(1, nodes.count());
        SerializableBytecodeNode rootNode = nodes.getNode(0);

        // Validate that the execution bytecode payload was used to load this node.
        assertEquals(0, builderBytecodeInput.invocations);
        assertEquals(1, executionBytecodeInput.invocations);
        assertNull(rootNode.getBytecodeNode().getSourceInformation());
        assertEquals(42, rootNode.getCallTarget().call(41));

        // Reparses should use the builder payload.
        assertTrue(nodes.ensureSourceInformation());
        assertEquals(1, builderBytecodeInput.invocations);
        assertEquals(1, executionBytecodeInput.invocations);
        doTestSourceProgram(rootNode);

        assertTrue(nodes.ensureComplete());
        assertEquals(2, builderBytecodeInput.invocations);
        assertEquals(1, executionBytecodeInput.invocations);
        doTestSourceProgram(rootNode);
    }

    /** Supplies a fresh input for each request and counts how often the payload is requested. */
    static final class CountingInputSupplier implements Supplier<DataInput> {
        private final byte[] bytes;
        private int invocations;

        CountingInputSupplier(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public DataInput get() {
            invocations++;
            return SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(bytes));
        }
    }

    /**
     * <strong>Object identity</strong>
     * <p>
     * The previous examples reconstruct constants by value. This means that reparsing can
     * deserialize them again and produce different objects for the same constants. We can
     * demonstrate this with a test.
     */
    @Test
    public void testIdentityNotPreserved() throws IOException {
        // First, create the serialized representation.
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        SerializableBytecodeNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(output), new ExampleBytecodeSerializer(), PARSER);
        byte[] serialized = output.toByteArray();

        // Then, deserialize the root node (so that reparsing uses the deserializer)
        Supplier<DataInput> builderBytecodeInput = () -> SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(serialized));
        SerializableBytecodeNode rootNode = SerializableBytecodeNodeGen.BYTECODE.deserializeBuilderBytecode(getLanguage(), BytecodeConfig.DEFAULT, builderBytecodeInput,
                        new ExampleBytecodeDeserializer()).getNode(0);

        // Obtain one of the deserialized constants.
        Planet planetBeforeReparse = (Planet) rootNode.getCallTarget().call(0);
        assertEquals(PLANETS[0], planetBeforeReparse);

        // Trigger reparse, which re-runs the deserializer.
        assertTrue(rootNode.getRootNodes().ensureComplete());

        // Obtain the newly deserialized constant.
        Planet planetAfterReparse = (Planet) rootNode.getCallTarget().call(0);
        assertEquals(PLANETS[0], planetAfterReparse);
        // The constants do not match after reparsing.
        assertNotSame(planetBeforeReparse, planetAfterReparse);
    }

    /**
     * When identity matters we must encode it in our serializer and deserializer. Let's extend
     * them to treat planets as identity-sensitive.
     * <p>
     * We assign each planet an ID and cache it in an {@link IdentityHashMap}. Reusing the serializer
     * preserves these IDs across serialization operations, including builder and execution bytecode
     * payloads.
     */
    static class ExampleBytecodeSerializerWithPlanetIdentity extends ExampleBytecodeSerializer {
        private final IdentityHashMap<Object, Integer> planetIds = new IdentityHashMap<>();

        @Override
        public void serialize(SerializerContext context, DataOutput buffer, Object object) throws IOException {
            if (object instanceof Planet p) {
                buffer.writeByte(TYPE_PLANET);
                // Get the existing planet ID, if seen before, otherwise reserve a new ID.
                int planetId = planetIds.computeIfAbsent(object, key -> planetIds.size());
                // Write out the ID.
                buffer.writeInt(planetId);
                // Always write the attributes: each payload must be independently decodable, even if
                // this serializer has already assigned the planet an ID.
                buffer.writeUTF(p.name);
                buffer.writeInt(p.diameterInKm);
            } else {
                // Fall back on the base serializer.
                super.serialize(context, buffer, object);
            }
        }
    }

    /**
     * The deserializer caches each decoded planet by ID. Repeated occurrences return the same
     * object without constructing a new one.
     */
    static class ExampleBytecodeDeserializerWithPlanetIdentity extends ExampleBytecodeDeserializer {
        private final HashMap<Integer, Planet> planets = new HashMap<>();

        @Override
        protected Object doDeserialize(DeserializerContext context, DataInput buffer, byte typeCode) throws IOException {
            if (typeCode == TYPE_PLANET) {
                int planetId = buffer.readInt();
                // NB: consume name/diameter even if planetId was seen before.
                String name = buffer.readUTF();
                int diameter = buffer.readInt();
                if (planets.containsKey(planetId)) {
                    // Reuse existing planet.
                    return planets.get(planetId);
                } else {
                    // First time encountering this planet ID; create it.
                    Planet result = new Planet(name, diameter);
                    planets.put(planetId, result);
                    return result;
                }
            } else {
                // Fall back on the base deserializer.
                return super.doDeserialize(context, buffer, typeCode);
            }
        }
    }

    /**
     * With these changes, serialization should properly handle planet identity.
     */
    @Test
    public void testIdentityPreserved() throws IOException {
        // First, create the serialized representation.
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        SerializableBytecodeNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(output), new ExampleBytecodeSerializerWithPlanetIdentity(), PARSER);
        byte[] serialized = output.toByteArray();

        // Then, deserialize the root node (so that reparsing uses the deserializer)
        Supplier<DataInput> builderBytecodeInput = () -> SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(serialized));
        SerializableBytecodeNode rootNode = SerializableBytecodeNodeGen.BYTECODE.deserializeBuilderBytecode(getLanguage(), BytecodeConfig.DEFAULT, builderBytecodeInput,
                        new ExampleBytecodeDeserializerWithPlanetIdentity()).getNode(0);

        // Obtain one of the deserialized constants.
        Planet planetBeforeReparse = (Planet) rootNode.getCallTarget().call(0);
        assertEquals(PLANETS[0], planetBeforeReparse);

        // Trigger reparse, which re-runs the deserializer.
        assertTrue(rootNode.getRootNodes().ensureComplete());

        // Obtain the newly deserialized constant.
        Planet planetAfterReparse = (Planet) rootNode.getCallTarget().call(0);
        assertEquals(PLANETS[0], planetAfterReparse);
        // The constants should match after reparsing.
        assertSame(planetBeforeReparse, planetAfterReparse);
    }

    /**
     * When producing both builder and execution bytecode payloads, it is important to use the same
     * serializer instance so that each planet has the same ID in both.
     */
    @Test
    public void testIdentityPreservedWithExecutionBytecode() throws IOException {
        // Create both payloads using the same serializer and its planet-to-ID cache.
        ExampleBytecodeSerializerWithPlanetIdentity serializer = new ExampleBytecodeSerializerWithPlanetIdentity();
        ByteArrayOutputStream builderBytecodeOutput = new ByteArrayOutputStream();
        SerializableBytecodeNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(builderBytecodeOutput), serializer, PARSER);
        ByteArrayOutputStream executionBytecodeOutput = new ByteArrayOutputStream();
        SerializableBytecodeNodeGen.BYTECODE.serializeExecutionBytecode(getLanguage(), new DataOutputStream(executionBytecodeOutput), BytecodeConfig.DEFAULT, serializer, PARSER);

        // Deserialize the bytecodes, requesting the DEFAULT config used by the execution bytecode payload.
        CountingInputSupplier builderBytecodeInput = new CountingInputSupplier(builderBytecodeOutput.toByteArray());
        CountingInputSupplier executionBytecodeInput = new CountingInputSupplier(executionBytecodeOutput.toByteArray());
        SerializableBytecodeNode rootNode = SerializableBytecodeNodeGen.BYTECODE.deserializeExecutionBytecode(
                        getLanguage(), BytecodeConfig.DEFAULT, builderBytecodeInput,
                        config -> config.matches(BytecodeConfig.DEFAULT) ? executionBytecodeInput.get() : null,
                        new ExampleBytecodeDeserializerWithPlanetIdentity()).getNode(0);
        assertEquals(0, builderBytecodeInput.invocations);
        assertEquals(1, executionBytecodeInput.invocations);

        // Obtain a planet from the bytecode derived from the execution bytecode payload.
        Planet planetBeforeReparse = (Planet) rootNode.getCallTarget().call(0);
        assertEquals(PLANETS[0], planetBeforeReparse);

        // A reparse switches to the builder payload, retaining the same deserializer and cache.
        // Because we used the same serializer instance, the planet IDs match in both payloads.
        assertTrue(rootNode.getRootNodes().ensureComplete());
        assertEquals(1, builderBytecodeInput.invocations);
        assertEquals(1, executionBytecodeInput.invocations);
        Planet planetAfterReparse = (Planet) rootNode.getCallTarget().call(0);
        assertEquals(PLANETS[0], planetAfterReparse);
        assertSame(planetBeforeReparse, planetAfterReparse);
    }

    /**
     * <strong>Constant equality</strong>
     * <p>
     * For correctness reasons, the parser and deserializer must agree on constant equality. In
     * this example, the parser creates distinct empty arrays, but the deserializer decodes empty
     * arrays to the same singleton instance. This is a hard to debug problem that only surfaces
     * in specific scenarios (like during reparsing).
     * <p>
     * Enable {@code -Dtruffle.DetailedAssertions=true} to detect this problem eagerly while
     * loading serialized bytecode.
     */
    @Test
    public void testConstantEquality() throws IOException {
        assumeTrue("Run with -Dtruffle.DetailedAssertions=true to demonstrate the diagnostic.", TruffleOptions.DetailedAssertions);

        // This parser creates two distinct empty array constants.
        BytecodeParser<SerializableBytecodeNodeGen.Builder> faultyParser = b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginAdd();
            for (int i = 0; i < 2; i++) {
                b.beginArrayLength();
                b.emitLoadConstant(new Object[0]);
                b.endArrayLength();
            }
            b.endAdd();
            b.endReturn();
            b.endRoot();
        };

        // The serializer encodes each array normally, but the deserializer canonicalizes empty arrays.
        Object[] emptyArray = new Object[0];
        BytecodeSerializer serializer = new ExampleBytecodeSerializer();
        BytecodeDeserializer deserializer = new ExampleBytecodeDeserializer() {
            @Override
            protected Object doDeserialize(DeserializerContext context, DataInput buffer, byte typeCode) throws IOException {
                if (typeCode == TYPE_OBJECT_ARRAY) {
                    int length = buffer.readInt();
                    if (length == 0) {
                        return emptyArray;
                    }
                    Object[] result = new Object[length];
                    for (int i = 0; i < length; i++) {
                        result[i] = deserialize(context, buffer);
                    }
                    return result;
                } else {
                    return super.doDeserialize(context, buffer, typeCode);
                }
            }
        };

        ByteArrayOutputStream faultyOutput = new ByteArrayOutputStream();
        SerializableBytecodeNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(faultyOutput), serializer, faultyParser);
        Supplier<DataInput> faultyInput = () -> SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(faultyOutput.toByteArray()));
        // The extra assertion identifies the constants that became equal during deserialization.
        AssertionError error = assertThrows(AssertionError.class,
                        () -> SerializableBytecodeNodeGen.BYTECODE.deserializeBuilderBytecode(getLanguage(), BytecodeConfig.DEFAULT, faultyInput, deserializer));
        assertTrue(error.getMessage(), error.getMessage().contains("Distinct constants at serialized object table indices"));

        // Fix the parser to canonicalize empty arrays too, so both sides agree on equality.
        BytecodeParser<SerializableBytecodeNodeGen.Builder> fixedParser = b -> {
            b.beginRoot();
            b.beginReturn();
            b.beginAdd();
            for (int i = 0; i < 2; i++) {
                b.beginArrayLength();
                b.emitLoadConstant(emptyArray);
                b.endArrayLength();
            }
            b.endAdd();
            b.endReturn();
            b.endRoot();
        };

        ByteArrayOutputStream fixedOutput = new ByteArrayOutputStream();
        SerializableBytecodeNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(fixedOutput), serializer, fixedParser);
        Supplier<DataInput> fixedInput = () -> SerializationUtils.createByteBufferDataInput(ByteBuffer.wrap(fixedOutput.toByteArray()));
        SerializableBytecodeNode rootNode = SerializableBytecodeNodeGen.BYTECODE.deserializeBuilderBytecode(
                        getLanguage(), BytecodeConfig.DEFAULT, fixedInput, deserializer).getNode(0);
        assertEquals(0, rootNode.getCallTarget().call());
        assertTrue(rootNode.getRootNodes().ensureComplete());
        assertEquals(0, rootNode.getCallTarget().call());
    }

    /**
     * One of the parameters to {@link BytecodeDescriptor#create} and the deserialization methods
     * is a language instance. For simplicity, we return null here.
     */
    private static BytecodeDSLTestLanguage getLanguage() {
        return null;
    }
}
