/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package jdk.graal.compiler.truffle.test;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.graalvm.polyglot.Context;
import org.junit.Test;

import com.oracle.truffle.api.bytecode.BytecodeConfig;
import com.oracle.truffle.api.bytecode.BytecodeLocal;
import com.oracle.truffle.api.bytecode.BytecodeLocation;
import com.oracle.truffle.api.bytecode.BytecodeNode;
import com.oracle.truffle.api.bytecode.ContinuationResult;
import com.oracle.truffle.api.bytecode.test.BytecodeDSLTestLanguage;
import com.oracle.truffle.api.bytecode.test.basic_interpreter.BasicInterpreter;
import com.oracle.truffle.api.bytecode.test.basic_interpreter.BasicInterpreterWithBE;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.runtime.OptimizedCallTarget;

public class BytecodeDSLContinuationTagInvalidationTest extends TestWithSynchronousCompiling {
    /**
     * Reparsing bytecode nodes with new bytecodes should share the same tags assumption.
     */
    @Test
    public void testTagWriteRacesWithBytecodeReplacement() throws Exception {
        Context.getCurrent().initialize(BytecodeDSLTestLanguage.ID);
        var nodes = BasicInterpreterWithBE.create(BytecodeDSLTestLanguage.REF.get(null), BytecodeConfig.DEFAULT, b -> {
            b.beginRoot();
            BytecodeLocal local = b.createLocal();
            b.beginStoreLocal(local);
            b.emitLoadArgument(0);
            b.endStoreLocal();
            b.beginYield();
            b.beginIncrementValue();
            b.emitLoadConstant(0L);
            b.endIncrementValue();
            b.endYield();
            b.beginReturn();
            b.emitLoadLocal(local);
            b.endReturn();
            b.endRoot();
        });
        var root = nodes.getNode(0);
        ContinuationResult suspended = (ContinuationResult) root.getCallTarget().call(42L);
        BytecodeNode original = root.getBytecodeNode();
        BytecodeLocation captured = suspended.getBytecodeLocation();
        var resolved = new CompletableFuture<BytecodeNode>();
        var allowWrite = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Void> writer = executor.submit(() -> {
                // 1. Obtain the "new" bytecode location before write.
                BytecodeLocation location = captured.update();
                resolved.complete(location.getBytecodeNode());
                // 2. Yield control to main thread.
                assertTrue("Timed out waiting to write", allowWrite.await(60, SECONDS));
                // 7. Generalize the local tag to OBJECT.
                location.getBytecodeNode().setLocalValue(location.getBytecodeIndex(), suspended.getFrame(), 0, "changed");
                return null;
            });
            assertSame(original, resolved.get(60, SECONDS));
            // 3. Trigger instrumentation reparse, which reuses the tags.
            nodes.update(BasicInterpreterWithBE.BYTECODE.newConfigBuilder().addInstrumentation(BasicInterpreter.IncrementValue.class).build());
            BytecodeNode replacement = root.getBytecodeNode();
            assertNotSame(original, replacement);

            // 4. Specialize the local tag to LONG.
            ContinuationResult warmup = (ContinuationResult) root.getCallTarget().call(42L);
            assertEquals(1L, warmup.getResult());
            assertEquals(42L, warmup.continueWith(null));
            OptimizedCallTarget target = (OptimizedCallTarget) warmup.getContinuationCallTarget();
            assertSame(suspended.getContinuationCallTarget(), target);
            // 5. Compile the continuation.
            target.compile(true);
            assertCompiled(target);
            assertEquals(FrameSlotKind.Long, replacement.getLocals().get(0).getTypeProfile());

            // 6. Yield control to the writer thread.
            allowWrite.countDown();
            writer.get(60, SECONDS);
            // 8. The compiled continuation should get invalidated.
            assertEquals(FrameSlotKind.Object, replacement.getLocals().get(0).getTypeProfile());
            assertFalse("The tag write must invalidate the compiled continuation before its next resume", target.isValid());
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * After a source-only reparse, writes through either node must invalidate continuations
     * compiled against the current tags assumption.
     */
    @Test
    public void testTagWriteAfterSourceUpdateAndAssumptionRenewal() {
        Context.getCurrent().initialize(BytecodeDSLTestLanguage.ID);
        var nodes = BasicInterpreterWithBE.create(BytecodeDSLTestLanguage.REF.get(null), BytecodeConfig.DEFAULT, b -> {
            b.beginRoot();
            BytecodeLocal first = b.createLocal();
            BytecodeLocal second = b.createLocal();
            b.beginStoreLocal(first);
            b.emitLoadArgument(0);
            b.endStoreLocal();
            b.beginStoreLocal(second);
            b.emitLoadArgument(1);
            b.endStoreLocal();
            b.beginYield();
            b.emitLoadLocal(first);
            b.endYield();
            b.beginReturn();
            b.emitLoadLocal(second);
            b.endReturn();
            b.endRoot();
        });
        var root = nodes.getNode(0);
        ContinuationResult suspended = (ContinuationResult) root.getCallTarget().call(1L, 42L);
        BytecodeLocation captured = suspended.getBytecodeLocation().update();
        BytecodeNode original = captured.getBytecodeNode();
        assertSame(root.getBytecodeNode(), original);
        assertTrue(nodes.ensureSourceInformation());
        BytecodeNode replacement = root.getBytecodeNode();
        assertNotSame(original, replacement);
        assertEquals(FrameSlotKind.Long, replacement.getLocals().get(0).getTypeProfile());
        assertEquals(FrameSlotKind.Long, replacement.getLocals().get(1).getTypeProfile());

        // Compile with both locals profiled as LONG.
        ContinuationResult warmup = (ContinuationResult) root.getCallTarget().call(1L, 42L);
        assertEquals(42L, warmup.continueWith(null));
        OptimizedCallTarget target = (OptimizedCallTarget) warmup.getContinuationCallTarget();
        assertSame(suspended.getContinuationCallTarget(), target);
        target.compile(true);
        assertCompiled(target);

        // Generalize the first local to OBJECT. The continuation should deopt.
        ContinuationResult firstWrite = (ContinuationResult) root.getCallTarget().call("first", 42L);
        assertFalse("The write through the replacement must invalidate the compiled continuation", target.isValid());
        assertEquals("first", firstWrite.getResult());
        assertEquals(42L, firstWrite.continueWith(null));
        assertEquals(FrameSlotKind.Object, original.getLocals().get(0).getTypeProfile());
        assertEquals(FrameSlotKind.Long, original.getLocals().get(1).getTypeProfile());
        assertEquals(FrameSlotKind.Object, replacement.getLocals().get(0).getTypeProfile());
        assertEquals(FrameSlotKind.Long, replacement.getLocals().get(1).getTypeProfile());

        // Compile with the new profile.
        target.compile(true);
        assertCompiled(target);

        // Generalize the second local to OBJECT using the original bytecode node.
        // It should still invalidate the continuation (because they share the cyclic assumption).
        original.setLocalValue(captured.getBytecodeIndex(), suspended.getFrame(), 1, "second");
        assertEquals(FrameSlotKind.Object, original.getLocals().get(1).getTypeProfile());
        assertEquals(FrameSlotKind.Object, replacement.getLocals().get(1).getTypeProfile());
        assertFalse("The second tag write must invalidate the compiled continuation", target.isValid());

        // Compilation should stabilize.
        assertEquals("second", suspended.continueWith(null));
        target.compile(true);
        assertCompiled(target);
        ContinuationResult fresh = (ContinuationResult) root.getCallTarget().call("first", "fresh");
        assertEquals("fresh", fresh.continueWith(null));
        assertCompiled(target);
    }
}
