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

import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.exception.AbstractTruffleException;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.test.CallSafepointTest;
import com.oracle.truffle.runtime.OptimizedCallTarget;
import com.oracle.truffle.tck.tests.TruffleTestAssumptions;

public class CompiledCallSafepointTest extends CallSafepointTest {

    @BeforeClass
    public static void optimizingRuntimeOnly() {
        TruffleTestAssumptions.assumeOptimizingRuntime();
    }

    // mx test discovery needs a test method in this distribution.
    @Override
    @Test
    public void testCallException() {
        super.testCallException();
    }

    @Override
    protected RootNode createRoot() {
        RootNode root = new RootNode(null) {
            @Override
            public Object execute(VirtualFrame frame) {
                executeBoundary((Runnable) frame.getArguments()[0], CompilerDirectives.inCompiledCode());
                return null;
            }
        };
        OptimizedCallTarget target = (OptimizedCallTarget) root.getCallTarget();
        assertFails(() -> {
            target.call((Object) null);
        }, WarmupException.class);
        target.compile(true);
        target.waitForCompilation();
        assertTrue("Call target must be compiled", target.isValid());
        return root;
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    private static void executeBoundary(Runnable execute, boolean compiled) {
        if (execute == null) {
            throw new WarmupException();
        }
        assertTrue("The exceptional call must execute compiled code", compiled);
        execute.run();
    }

    @SuppressWarnings("serial")
    private static final class WarmupException extends AbstractTruffleException {
    }
}
