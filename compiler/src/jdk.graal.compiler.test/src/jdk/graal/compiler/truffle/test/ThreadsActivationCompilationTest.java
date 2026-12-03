/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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

import static org.junit.Assert.assertTrue;

import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.Test;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.ThreadLocalAction;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.TruffleContext;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.instrumentation.ThreadsActivationListener;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.TruffleObject;
import com.oracle.truffle.api.library.ExportLibrary;
import com.oracle.truffle.api.library.ExportMessage;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.test.polyglot.AbstractPolyglotTest;
import com.oracle.truffle.api.test.polyglot.ProxyLanguage.LanguageContext;
import com.oracle.truffle.runtime.OptimizedCallTarget;

public class ThreadsActivationCompilationTest extends AbstractPolyglotTest {

    @Test
    public void testThreadActivationCompilation() {
        needsInstrumentEnv = true;
        setupEnv(Context.newBuilder().allowExperimentalOptions(true).option("engine.CompileImmediately", "false").option("engine.BackgroundCompilation", "false").build());

        AtomicReference<Boolean> compiledEnter = new AtomicReference<>();
        AtomicReference<Boolean> compiledLeave = new AtomicReference<>();
        compiledEnter.set(Boolean.FALSE);
        compiledLeave.set(Boolean.FALSE);
        Assumption singleContext = Truffle.getRuntime().createAssumption();
        instrumentEnv.getInstrumenter().attachThreadsActivationListener(new ThreadsActivationListener() {
            @Override
            public void onLeaveThread(TruffleContext c) {
                if (singleContext.isValid()) {
                    CompilerAsserts.partialEvaluationConstant(c);
                    CompilerAsserts.partialEvaluationConstant(this);
                }
                if (CompilerDirectives.inCompiledCode()) {
                    compiledLeave.set(Boolean.TRUE);
                }
            }

            @Override
            public void onEnterThread(TruffleContext c) {
                if (singleContext.isValid()) {
                    CompilerAsserts.partialEvaluationConstant(c);
                    CompilerAsserts.partialEvaluationConstant(this);
                }
                if (CompilerDirectives.inCompiledCode()) {
                    compiledEnter.set(Boolean.TRUE);
                }
            }
        });

        context.enter();

        compiledEnter.set(Boolean.FALSE);
        compiledLeave.set(Boolean.FALSE);

        OptimizedCallTarget target = (OptimizedCallTarget) new RootNode(null) {
            @Override
            public Object execute(VirtualFrame frame) {
                TruffleContext tc = (TruffleContext) frame.getArguments()[0];
                Object prev = tc.enter(this);

                if (CompilerDirectives.inCompiledCode()) {
                    if (!compiledEnter.get()) {
                        CompilerDirectives.shouldNotReachHere();
                    }
                }

                tc.leave(this, prev);

                if (CompilerDirectives.inCompiledCode()) {
                    if (!compiledLeave.get()) {
                        CompilerDirectives.shouldNotReachHere();
                    }
                }
                return null;
            }
        }.getCallTarget();
        TruffleContext tc = LanguageContext.get(null).getEnv().getContext();
        singleContext.invalidate();
        target.call(tc);
        target.compile(true);
        assertTrue(target.isValidLastTier());
        target.call(tc);

        assertTrue(target.isValidLastTier());
        assertTrue(compiledEnter.get());
        assertTrue(compiledLeave.get());

        context.leave();
        context.close();

    }

    @Test
    public void testRecurringActionOnCompiledValueExecute() {
        enterContext = false;
        needsLanguageEnv = true;
        setupEnv(Context.newBuilder().allowExperimentalOptions(true).option("engine.CompileImmediately", "false").option("engine.BackgroundCompilation", "false").build());

        PollingExecutable receiver = new PollingExecutable();
        Value value = context.asValue(receiver);
        // Warm up and compile the host-to-guest entry while outside the context.
        value.execute();
        receiver.executeTarget.compile(true);
        assertTrue("Value.execute() should reach the poll in compiled code", value.execute().asBoolean());

        AtomicInteger deliveries = new AtomicInteger();
        Future<Void> action = languageEnv.submitThreadLocal(new Thread[]{Thread.currentThread()}, new ThreadLocalAction(false, false, true) {
            @Override
            protected void perform(Access access) {
                deliveries.incrementAndGet();
            }
        });
        try {
            for (int i = 0; i < 10; i++) {
                value.execute();
            }
            assertTrue("No action delivered during 10 Value.execute() calls", deliveries.get() > 0);
        } finally {
            action.cancel(false);
        }
    }

    @ExportLibrary(InteropLibrary.class)
    static final class PollingExecutable implements TruffleObject {
        private OptimizedCallTarget executeTarget;

        @ExportMessage
        @SuppressWarnings("static-method")
        boolean isExecutable() {
            return true;
        }

        @ExportMessage
        boolean execute(@SuppressWarnings("unused") Object[] arguments, @Bind Node location) {
            if (CompilerDirectives.inInterpreter()) {
                executeTarget = (OptimizedCallTarget) location.getRootNode().getCallTarget();
            }
            TruffleSafepoint.pollHere(location);
            return CompilerDirectives.inCompiledCode();
        }
    }
}
