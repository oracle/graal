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
package jdk.graal.compiler.core.test;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.vector.phases.LoopVectorizationPhase;
import jdk.vm.ci.code.InstalledCode;

public class LogicNegationLIRTest extends GraalCompilerTest {

    public static long k1375(int n, int d) {
        long s = 0;
        int j = 0;
        short i = -32669;
        for (; i < -32657; i++) {
            if (i == d) {
                break;
            }
            s += ((i - (-32668) < 0) == (n < d)) ? (d + 3) : (-32669 <= i ? 11 : 13);
            s += Integer.compare(i, -32658) * 5 + Integer.signum(i - (-32669)) + (Integer.compareUnsigned(i, -32658) < 0 ? 1 : 0);
        }
        return (s * 31 + j) * 31 + (i + j);
    }

    @Test
    public void testKernel() throws Throwable {
        OptionValues noVector = new OptionValues(getInitialOptions(), LoopVectorizationPhase.Options.VectorizeLoops, false);
        for (OptionValues options : new OptionValues[]{getInitialOptions(), noVector}) {
            InstalledCode code = getCode(getResolvedJavaMethod("k1375"), options);
            for (int n : new int[]{-5, -1, 0, 1, 100}) {
                for (int d : new int[]{-32670, -32669, -32668, -32658, -32657, 0}) {
                    Assert.assertEquals(k1375(n, d), code.executeVarargs(n, d));
                }
            }
        }
    }
}
