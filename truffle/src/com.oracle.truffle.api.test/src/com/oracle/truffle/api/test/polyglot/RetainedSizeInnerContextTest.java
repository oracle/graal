/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.api.test.polyglot;

import static org.junit.Assert.assertTrue;

import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;

import org.graalvm.polyglot.Context;
import org.junit.Test;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.TruffleContext;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.instrumentation.TruffleInstrument;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.api.test.common.AbstractExecutableTestLanguage;
import com.oracle.truffle.tck.tests.TruffleTestAssumptions;

public class RetainedSizeInnerContextTest {

    private static final int PAYLOAD_SIZE = 1024 * 1024;

    @Test
    public void testChildOnlyWorkerStack() {
        TruffleTestAssumptions.assumeOptimizingRuntime();
        try (Context context = Context.newBuilder().allowCreateThread(true).build()) {
            long delta = context.eval(WorkerLanguage.ID, "").asLong();
            assertTrue("Expected the child's stack to contribute the payload, measured delta: " + delta, delta >= PAYLOAD_SIZE);
        }
    }

    @TruffleLanguage.Registration(id = WorkerLanguage.ID, name = "Retained size worker")
    public static final class WorkerLanguage extends AbstractExecutableTestLanguage {
        static final String ID = "retained-size-worker";

        @Override
        protected boolean isThreadAccessAllowed(Thread thread, boolean singleThreaded) {
            return true;
        }

        @Override
        @TruffleBoundary
        protected Object execute(RootNode node, Env env, Object[] contextArguments, Object[] frameArguments) throws Exception {
            TruffleContext parent = env.getContext().getParent();
            if (parent == null) {
                try (TruffleContext child = env.newInnerContextBuilder().allowCreateThread(true).build()) {
                    return child.evalPublic(node, Source.newBuilder(ID, "", "child").build());
                }
            }

            TruffleInstrument.Env instrument = env.lookup(env.getInstruments().get(ProxyInstrument.ID), ProxyInstrument.Initialize.class).getEnv();
            RootCallTarget measure = new RootNode(this) {
                @Override
                public Object execute(VirtualFrame frame) {
                    return measureParent(instrument, parent);
                }
            }.getCallTarget();
            FutureTask<Long> measurement = new FutureTask<>(() -> {
                long baseline = (long) measure.call();
                // Only the worker's guest frame holds the array while measuring the parent.
                return (long) measure.call(new byte[PAYLOAD_SIZE]) - baseline;
            });
            Thread worker = env.newTruffleThreadBuilder(measurement).build();
            worker.start();
            TruffleSafepoint.setBlockedThreadInterruptible(node, Thread::join, worker);
            return measurement.get();
        }

        @TruffleBoundary
        private static long measureParent(TruffleInstrument.Env instrument, TruffleContext parent) {
            return instrument.calculateContextHeapSize(parent, Long.MAX_VALUE, new AtomicBoolean());
        }
    }
}
