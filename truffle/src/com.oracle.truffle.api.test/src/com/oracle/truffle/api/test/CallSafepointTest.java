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
package com.oracle.truffle.api.test;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.BeforeClass;
import org.junit.Test;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.ThreadLocalAction;
import com.oracle.truffle.api.exception.AbstractTruffleException;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.test.polyglot.AbstractPolyglotTest;
import com.oracle.truffle.tck.tests.TruffleTestAssumptions;

public class CallSafepointTest extends AbstractPolyglotTest {

    @BeforeClass
    public static void weakEncapsulationOnly() {
        TruffleTestAssumptions.assumeWeakEncapsulation();
    }

    @Test
    public void testCallException() {
        testExceptionalExit(false, new TestException(), false);
    }

    @Test
    public void testRootCallException() {
        testExceptionalExit(true, new TestException(), false);
    }

    @Test
    public void testCallStackOverflow() {
        testExceptionalExit(false, new StackOverflowError(), false);
    }

    @Test
    public void testRootCallStackOverflow() {
        testExceptionalExit(true, new StackOverflowError(), false);
    }

    @Test
    public void testCallActionException() {
        testExceptionalExit(false, new TestException(), true);
    }

    @Test
    public void testRootCallActionException() {
        testExceptionalExit(true, new TestException(), true);
    }

    private void testExceptionalExit(boolean rootCall, Throwable original, boolean actionThrows) {
        needsLanguageEnv = true;
        setupEnv();
        RootNode root = createRoot();
        root.getCallTarget();
        AtomicBoolean performed = new AtomicBoolean();
        TestException actionException = new TestException();
        Runnable execute = () -> {
            languageEnv.submitThreadLocal(new Thread[]{Thread.currentThread()}, new ThreadLocalAction(true, false) {
                @Override
                protected void perform(Access access) {
                    assertSame(root, access.getLocation());
                    performed.set(true);
                    if (actionThrows) {
                        throw actionException;
                    }
                }
            });
            if (original instanceof Error error) {
                throw error;
            }
            throw (RuntimeException) original;
        };
        assertFails(() -> {
            if (rootCall) {
                root.call(null, -1, new Object[]{execute});
            } else {
                root.getCallTarget().call(execute);
            }
        }, Throwable.class, thrown -> {
            assertTrue("Exceptional call exit must poll before propagating the exception", performed.get());
            assertSame(actionThrows ? actionException : original, thrown);
        });
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    protected static void runTestAction(Runnable action) {
        action.run();
    }

    protected RootNode createRoot() {
        return new RootNode(null) {
            @Override
            public Object execute(VirtualFrame frame) {
                runTestAction((Runnable) frame.getArguments()[0]);
                return null;
            }
        };
    }

    @SuppressWarnings("serial")
    private static final class TestException extends AbstractTruffleException {
    }
}
