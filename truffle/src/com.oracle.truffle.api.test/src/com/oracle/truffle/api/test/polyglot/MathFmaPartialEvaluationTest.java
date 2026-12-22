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
package com.oracle.truffle.api.test.polyglot;

import java.util.function.Supplier;

import org.graalvm.polyglot.Context;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.truffle.api.CallTarget;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.tck.tests.TruffleTestAssumptions;

public class MathFmaPartialEvaluationTest {

    // Without FMA at image build time, these calls must not pull the BigDecimal-based JDK
    // fallback into the set of methods available for runtime compilation.

    @Test
    public void testFloatFma() {
        Supplier<RootNode> root = () -> new RootNode(null) {
            @Override
            public Object execute(VirtualFrame frame) {
                Object[] args = frame.getArguments();
                float result = Math.fma((float) args[0], (float) args[1], (float) args[2]);
                return CompilerDirectives.inCompiledCode() ? result : null;
            }
        };
        // The product alone rounds to 1; fused evaluation retains the negative residual.
        Assert.assertEquals(Float.valueOf(-0x1.0p-26f), callCompiled(root, 1.0f + 0x1.0p-13f, 1.0f - 0x1.0p-13f, -1.0f));
    }

    @Test
    public void testDoubleFma() {
        Supplier<RootNode> root = () -> new RootNode(null) {
            @Override
            public Object execute(VirtualFrame frame) {
                Object[] args = frame.getArguments();
                double result = Math.fma((double) args[0], (double) args[1], (double) args[2]);
                return CompilerDirectives.inCompiledCode() ? result : null;
            }
        };
        Assert.assertEquals(Double.valueOf(-0x1.0p-54), callCompiled(root, 1.0 + 0x1.0p-27, 1.0 - 0x1.0p-27, -1.0));
    }

    private static Object callCompiled(Supplier<RootNode> root, Object... args) {
        TruffleTestAssumptions.assumeOptimizingRuntime();
        try (Context context = Context.newBuilder().allowExperimentalOptions(true) //
                        .option("engine.CompilationFailureAction", "Throw") //
                        .option("engine.BackgroundCompilation", "false") //
                        .option("engine.CompileImmediately", "true") //
                        .build()) {
            context.enter();
            try {
                CallTarget target = root.get().getCallTarget();
                Object result = target.call(args);
                // The first call can deoptimize while initializing argument profiles.
                if (result == null) {
                    result = target.call(args);
                }
                Assert.assertNotNull("Expected the call target to execute compiled code", result);
                return result;
            } finally {
                context.leave();
            }
        }
    }
}
