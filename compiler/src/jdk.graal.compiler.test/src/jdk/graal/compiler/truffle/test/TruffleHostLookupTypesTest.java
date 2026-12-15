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

import java.io.IOException;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.TruffleOptions;
import com.oracle.truffle.api.test.SubprocessTestUtils;
import com.oracle.truffle.runtime.OptimizedTruffleRuntime;

import jdk.vm.ci.hotspot.HotSpotJVMCIRuntime;
import jdk.vm.ci.hotspot.HotSpotResolvedObjectType;
import jdk.vm.ci.meta.ResolvedJavaType;

public class TruffleHostLookupTypesTest {

    @Test
    public void testHostAnnotationsLoadedBeforeGuestCompilation() throws IOException, InterruptedException {
        Assume.assumeFalse(TruffleOptions.AOT);
        SubprocessTestUtils.newBuilder(TruffleHostLookupTypesTest.class, () -> {
            var runtime = Truffle.getRuntime();
            Assume.assumeTrue(runtime instanceof OptimizedTruffleRuntime);
            HotSpotJVMCIRuntime jvmci = HotSpotJVMCIRuntime.runtime();
            var metaAccess = jvmci.getHostJVMCIBackend().getMetaAccess();
            var accessingType = (HotSpotResolvedObjectType) metaAccess.lookupJavaType(runtime.getClass());
            // Use names rather than class literals so the test cannot load the annotations itself.
            for (String descriptor : new String[]{"Lcom/oracle/truffle/api/HostCompilerDirectives$BytecodeInterpreterHandler;", "Lcom/oracle/truffle/api/HostCompilerDirectives$InliningRoot;"}) {
                Assert.assertTrue(descriptor, jvmci.lookupType(descriptor, accessingType, false) instanceof ResolvedJavaType);
            }
        }).run();
    }
}
