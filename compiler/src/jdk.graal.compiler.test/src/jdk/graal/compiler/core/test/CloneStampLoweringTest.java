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

public class CloneStampLoweringTest extends GraalCompilerTest {
    public static long kernel(Object o, Object[] array, int d) {
        long s = 0;
        int t = 0;
        try {
            for (int i = 0; i < (d & 3) + 2; i++) {
                Number[] numbers = (Number[]) array;
                numbers[i] = Integer.valueOf(d);
                t++;
                Object[] copy = array.clone();
                copy[i ^ 1] = o;
                s += ((Number) copy[0]).longValue();
            }
        } catch (ClassCastException e) {
            s = s * 7 + 1;
        } catch (ArrayStoreException e) {
            s = s * 7 + 2;
        } catch (NullPointerException e) {
            s = s * 7 + 3;
        } catch (ArrayIndexOutOfBoundsException e) {
            s = s * 7 + 4;
        }
        return ((s * 31 + t) * 31 + (array == null ? -1 : array.length)) * 31;
    }

    @Test
    public void testKernel() throws Throwable {
        // Compile explicitly first: lowering the clone must not throw a GraalError.
        Assert.assertNotNull(getCode(getResolvedJavaMethod("kernel"), null, true));
        // test() compares with the interpreter and recompiles after deoptimization; the
        // suppliers give each execution a fresh array.
        test("kernel", 9, supply(() -> new Number[]{1, 2, 3, 4}), 0);
        test("kernel", 9, supply(() -> new Integer[]{1, 2, 3, 4}), 1);
        test("kernel", 9, supply(() -> new Object[]{1, 2, 3, 4}), 0);
        test("kernel", 9, supply(() -> new Long[4]), 0);
        test("kernel", "bad store", supply(() -> new Number[]{1, 2, 3, 4}), 0);
        test("kernel", 9, supply(() -> new Integer[]{1}), 0);
        test("kernel", 9, null, 0);
    }
}
