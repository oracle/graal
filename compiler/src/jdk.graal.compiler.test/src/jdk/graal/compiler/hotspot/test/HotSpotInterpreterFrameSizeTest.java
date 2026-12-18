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
package jdk.graal.compiler.hotspot.test;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.phases.HighTier;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.options.OptionValues;
import jdk.vm.ci.code.BytecodeFrame;
import jdk.vm.ci.code.InstalledCode;
import jdk.vm.ci.code.site.Call;
import jdk.vm.ci.code.site.Infopoint;
import jdk.vm.ci.hotspot.HotSpotCodeCacheProvider;
import jdk.vm.ci.meta.ResolvedJavaMethod;

public class HotSpotInterpreterFrameSizeTest extends HotSpotGraalCompilerTest {
    public static int run(int value) {
        return inlined(value);
    }

    @BytecodeParserForceInline
    private static int inlined(int value) {
        return opaque(value) + opaque(value + 1);
    }

    @BytecodeParserNeverInline
    private static int opaque(int value) {
        return value + 42;
    }

    @Test
    public void testSharedCallerFrame() {
        OptionValues options = new OptionValues(getInitialOptions(), HighTier.Options.Inline, false);
        test(options, "run", 10);
    }

    @Override
    protected InstalledCode addMethod(DebugContext debug, ResolvedJavaMethod method, CompilationResult result) {
        HotSpotCodeCacheProvider codeCache = (HotSpotCodeCacheProvider) getCodeCache();
        ResolvedJavaMethod opaque = getResolvedJavaMethod("opaque");
        int maximum = 0;
        int calls = 0;
        int sharedCallerBci = -1;
        for (Infopoint infopoint : result.getInfopoints()) {
            if (infopoint.debugInfo == null) {
                continue;
            }
            BytecodeFrame frame = infopoint.debugInfo.frame();
            if (infopoint instanceof Call call && opaque.equals(call.target)) {
                Assert.assertNotNull(frame);
                Assert.assertNotNull(frame.caller());
                Assert.assertEquals(method, frame.caller().getMethod());
                if (calls++ == 0) {
                    sharedCallerBci = frame.caller().getBCI();
                }
                Assert.assertEquals(sharedCallerBci, frame.caller().getBCI());
            }
            for (; frame != null; frame = frame.caller()) {
                maximum = Math.max(maximum, codeCache.interpreterFrameSize(frame));
            }
        }
        Assert.assertEquals(2, calls);
        Assert.assertTrue(maximum > 0);
        Assert.assertEquals(maximum, result.getMaxInterpreterFrameSize());
        return super.addMethod(debug, method, result);
    }
}
