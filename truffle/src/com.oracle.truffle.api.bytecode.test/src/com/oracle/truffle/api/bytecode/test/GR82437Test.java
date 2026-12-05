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
package com.oracle.truffle.api.bytecode.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.oracle.truffle.api.bytecode.BytecodeConfig;
import com.oracle.truffle.api.bytecode.BytecodeParser;
import com.oracle.truffle.api.bytecode.BytecodeRootNode;
import com.oracle.truffle.api.bytecode.BytecodeRootNodes;
import com.oracle.truffle.api.bytecode.BytecodeVersion;
import com.oracle.truffle.api.bytecode.ContinuationResult;
import com.oracle.truffle.api.bytecode.GenerateBytecode;
import com.oracle.truffle.api.bytecode.Instrumentation;
import com.oracle.truffle.api.bytecode.serialization.BytecodeDeserializer;
import com.oracle.truffle.api.bytecode.serialization.BytecodeSerializer;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.nodes.RootNode;

public class GR82437Test {

    private static final BytecodeDSLTestLanguage LANGUAGE = null;

    /**
     * Distinct parser constants becoming equal after deserialization should be detected by
     * additional/detailed assertions during execution bytecode deserialization.
     */
    @Test
    public void testDistinctConstantsCollapseAfterDeserialization() {
        Object[] first = new Object[0];
        Object[] second = new Object[0];
        Object[] canonical = new Object[0];
        AssertionError error = assertThrows(AssertionError.class,
                        () -> roundTrip(true, first, second, (context, buffer) -> canonical));
        assertEquals("Distinct constants at constant pool slots 0 and 2 deserialized to an equal object " + canonical +
                        ". The objects were distinct during parsing but equal after deserialization. " +
                        "The deserializer must preserve distinctions between constants, or the parser must canonicalize them to match deserialization.", error.getMessage());
    }

    /**
     * Distinct parser constants becoming equal after deserialization should be detected by
     * additional/detailed assertions during builder bytecode deserialization.
     */
    @Test
    public void testDistinctConstantsCollapseAfterBuilderDeserialization() {
        Object[] canonical = new Object[0];
        AssertionError error = assertThrows(AssertionError.class,
                        () -> roundTrip(false, new Object[0], new Object[0], (context, buffer) -> canonical));
        assertEquals("Distinct constants at serialized object table indices 0 and 1 deserialized to an equal object " + canonical +
                        ". The objects were distinct during parsing but equal after deserialization. " +
                        "The deserializer must preserve distinctions between constants, or the parser must canonicalize them to match deserialization.", error.getMessage());
    }

    @Test
    public void testSharedConstantIsNotDuplicatedAfterDeserialization() throws IOException {
        assertSharedConstantIsNotDuplicated(true);
    }

    @Test
    public void testSharedConstantIsNotDuplicatedAfterBuilderDeserialization() throws IOException {
        assertSharedConstantIsNotDuplicated(false);
    }

    /**
     * Equal parser constants do not become distinct after deserialization even if the deserializer
     * is poorly written, because the serialization logic deduplicates them.
     */
    private static void assertSharedConstantIsNotDuplicated(boolean executionBytecode) throws IOException {
        Object[] constant = new Object[0];
        AtomicInteger decodings = new AtomicInteger();
        BytecodeRootNodes<GR82437RootNode> nodes = roundTrip(executionBytecode, constant, constant, (context, buffer) -> {
            decodings.incrementAndGet();
            // Even though every invocation allocates a fresh identity-based constant, the DSL
            // decodes one serialized entry and shares its result between all references to it.
            return new Object[0];
        });
        assertEquals(1, decodings.get());
        Object decoded = assertSharedConstant(nodes);
        assertNotSame(constant, decoded);

        // Builder bytecode also deduplicates the constant. A reparse can construct a fresh
        // instance, but its two uses must still share that instance and preserve the pool layout.
        nodes.update(GR82437RootNodeGen.BYTECODE.newConfigBuilder().addInstrumentation(GR82437RootNode.Identity.class).build());
        assertEquals(2, decodings.get());
        assertNotSame(decoded, assertSharedConstant(nodes));
    }

    /**
     * The assertion message when the constant pool resizes should describe potential causes and
     * direct the user to enable detailed assertions.
     */
    @Test
    public void testReparseConstantPoolSizeMessage() {
        Object[] first = new Object[0];
        Object[] second = new Object[0];
        AtomicInteger parses = new AtomicInteger();
        BytecodeRootNodes<GR82437RootNode> nodes = GR82437RootNodeGen.BYTECODE.create(LANGUAGE, BytecodeConfig.DEFAULT, b -> {
            b.beginRoot();
            b.beginYield();
            b.emitLoadConstant(first);
            b.endYield();
            b.beginReturn();
            // We can't trip this assertion using a bad deserializer because the detailed assertion
            // trips first. Instead, deliberately make the reparse non-idempotent.
            b.emitLoadConstant(parses.getAndIncrement() == 0 ? second : first);
            b.endReturn();
            b.endRoot();
        });
        AssertionError error = assertThrows(AssertionError.class,
                        () -> nodes.update(GR82437RootNodeGen.BYTECODE.newConfigBuilder().addInstrumentation(GR82437RootNode.Identity.class).build()));
        assertEquals("Constant pool size changed from 3 to 2 after reparsing. " +
                        "This can happen if the builder is not idempotent. " +
                        "It can also happen if deserialization returns equal values for constants that were previously distinct. " +
                        "Enable -ea -Dtruffle.DetailedAssertions=true to identify which constants became equal when loading serialized bytecode, before a later reparse fails.",
                        error.getMessage());
    }

    private static Object assertSharedConstant(BytecodeRootNodes<GR82437RootNode> nodes) {
        ContinuationResult result = (ContinuationResult) nodes.getNode(0).getCallTarget().call();
        assertSame(result.getResult(), result.continueWith(null));
        return result.getResult();
    }

    private static BytecodeRootNodes<GR82437RootNode> roundTrip(boolean executionBytecode, Object first, Object second, BytecodeDeserializer deserializer) throws IOException {
        BytecodeParser<GR82437RootNodeGen.Builder> parser = b -> {
            b.beginRoot();
            b.beginYield();
            b.emitLoadConstant(first);
            b.endYield();
            b.beginReturn();
            b.emitLoadConstant(second);
            b.endReturn();
            b.endRoot();
        };
        BytecodeSerializer serializer = (context, buffer, object) -> {
            assertTrue(object instanceof Object[]);
            assertEquals(0, ((Object[]) object).length);
        };
        ByteArrayOutputStream builder = new ByteArrayOutputStream();
        GR82437RootNodeGen.BYTECODE.serializeBuilderBytecode(new DataOutputStream(builder), serializer, parser);
        if (!executionBytecode) {
            return GR82437RootNodeGen.BYTECODE.deserializeBuilderBytecode(LANGUAGE, BytecodeConfig.DEFAULT,
                            () -> new DataInputStream(new ByteArrayInputStream(builder.toByteArray())), deserializer);
        }
        ByteArrayOutputStream execution = new ByteArrayOutputStream();
        GR82437RootNodeGen.BYTECODE.serializeExecutionBytecode(LANGUAGE, new DataOutputStream(execution), BytecodeConfig.DEFAULT, serializer, parser);
        return GR82437RootNodeGen.BYTECODE.deserializeExecutionBytecode(LANGUAGE, BytecodeConfig.DEFAULT,
                        () -> new DataInputStream(new ByteArrayInputStream(builder.toByteArray())),
                        config -> config.matches(BytecodeConfig.DEFAULT) ? new DataInputStream(new ByteArrayInputStream(execution.toByteArray())) : null,
                        deserializer);
    }

    @GenerateBytecode(version = BytecodeVersion.LATEST, languageClass = BytecodeDSLTestLanguage.class, enableYield = true, enableSerialization = true, additionalAssertions = true)
    abstract static class GR82437RootNode extends RootNode implements BytecodeRootNode {

        protected GR82437RootNode(BytecodeDSLTestLanguage language, FrameDescriptor frameDescriptor) {
            super(language, frameDescriptor);
        }

        // Enabling this instrumentation triggers a bytecode reparse without changing the program.
        @Instrumentation
        static final class Identity {
            @Specialization
            static Object perform(Object value) {
                return value;
            }
        }
    }

}
