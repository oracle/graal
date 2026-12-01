/*
 * Copyright (c) 2022, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.api.bytecode.serialization;

import java.io.DataOutput;
import java.io.IOException;

import com.oracle.truffle.api.bytecode.BytecodeDescriptor;
import com.oracle.truffle.api.bytecode.BytecodeRootNode;
import com.oracle.truffle.api.bytecode.GenerateBytecode;
import com.oracle.truffle.api.source.Source;

/**
 * Represents a class that can serialize constants in a bytecode interpreter.
 * <p>
 * A {@link BytecodeSerializer} establishes a byte encoding for objects. The
 * {@link BytecodeDeserializer} used to deserialize an interpreter should follow the same encoding.
 * <p>
 * For example:
 *
 * <pre>
 * public class MyBytecodeSerializer implements BytecodeSerializer {
 *     &#64;Override
 *     public void serialize(SerializerContext context, DataOutput buffer, Object object) throws IOException {
 *         if (object instanceof Integer i) {
 *             buffer.writeByte(0);
 *             buffer.writeInt(i);
 *         } else if (object instanceof String s) {
 *             buffer.writeByte(1);
 *             buffer.writeUTF(s);
 *         } else ...
 *     }
 * }
 * </pre>
 *
 * A serializer is responsible for encoding:
 * <ul>
 * <li>objects used as constants in the bytecode (e.g., objects passed to {@code emitLoadConstant}
 * or constant operands, except primitive ones that are
 * {@link GenerateBytecode#inlinePrimitiveConstants inlined})</li>
 * <li>objects stored in non-{@code transient} fields of the root node</li>
 * <li>{@link Source} objects passed in builder calls (i.e., sources passed to
 * {@code beginSource})</li>
 * </ul>
 *
 * @see GenerateBytecode#enableSerialization
 * @since 24.2
 */
@FunctionalInterface
public interface BytecodeSerializer {

    /**
     * Interface for a generated class that can serialize a {@link BytecodeRootNode} to a byte
     * buffer.
     *
     * @since 24.2
     */
    interface SerializerContext {
        /**
         * Serializes a {@link BytecodeRootNode} to the byte buffer.
         * <p>
         * The given node must be created by the current parse, otherwise the behaviour of this
         * method is undefined.
         *
         * @since 24.2
         */
        void writeBytecodeNode(DataOutput buffer, BytecodeRootNode node) throws IOException;
    }

    /**
     * The serialization process. The byte encoding of {@code object} should be written to
     * {@code buffer}.
     * <p>
     * The {@code context} is supplied so that a {@link BytecodeSerializer} can transitively
     * serialize other {@link BytecodeRootNode root nodes} (e.g., inner functions) if necessary.
     * Root nodes may not be fully initialized, so this method must not execute these roots or
     * request call targets/metadata updates.
     * <p>
     * The serializer should not rely on side-effects of the language.
     * <p>
     * The serializer should not try to deduplicate constants. The Bytecode DSL avoids serializing
     * the same constant multiple times within a single serialization operation, using object
     * equality to deduplicate constants (except for {@link Float} and {@link Double}, which use
     * raw bits to preserve distinct NaN payloads). However, the same serializer could be used for
     * both {@link BytecodeDescriptor#serializeBuilderBytecode builder bytecode} and
     * {@link BytecodeDescriptor#serializeExecutionBytecode execution bytecode}, and both payloads
     * must be independently decodable.
     * <p>
     * <strong>Object identity</strong>: When object identity matters, the above constraint means
     * that the serializer and deserializer must cooperate to return the same object for repeated
     * decodings. A simple way to achieve this is by caching objects by a language-assigned ID and
     * encoding the ID with the description: on deserialization, the first occurrence of the ID can
     * construct the object and subsequent occurrences can reuse the cached value.
     * <p>
     * Reparsing also affects identity: a reparse should not construct a new object if its identity
     * is important. Reparses use the same deserializer object, so if a caching scheme is used,
     * reparsing should automatically reuse existing objects. If a language serializes both
     * {@link BytecodeDescriptor#serializeBuilderBytecode builder bytecode} and
     * {@link BytecodeDescriptor#serializeExecutionBytecode execution bytecode} it should be careful
     * to reuse the same serializer instance to ensure cache IDs are consistent.
     * <p>
     * <strong>Constant equality</strong>: The builder and deserializer must agree on which
     * constants are equal. Constants that are distinct during parsing must remain distinct after
     * deserialization; otherwise reparsing can change the constant pool layout. For example, a
     * deserializer must not replace distinct empty arrays with one shared array unless the parser
     * also canonicalizes them the same way. To diagnose problems with constant equality on
     * deserialization, enable {@link com.oracle.truffle.api.TruffleOptions#DetailedAssertions}.
     *
     * @since 24.2
     */
    void serialize(SerializerContext context, DataOutput buffer, Object object) throws IOException;
}
