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

package jdk.graal.compiler.core.amd64.test;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.test.MatchRuleTest;
import jdk.graal.compiler.test.AddModules;
import jdk.graal.compiler.vector.architecture.VectorArchitecture;
import jdk.graal.compiler.vector.architecture.VectorLoweringProvider;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorShuffle;
import jdk.vm.ci.amd64.AMD64;
import jdk.vm.ci.meta.JavaKind;

@AddModules("jdk.incubator.vector")
public class AMD64VectorMultiplyUnsignedEvenTest extends MatchRuleTest {
    private static final VectorShuffle<Byte> EVEN = VectorShuffle.fromValues(ByteVector.SPECIES_128, 0, 1, 2, 3, 8, 9, 10, 11, 0, 1, 2, 3, 8, 9, 10, 11);
    private static final VectorShuffle<Byte> ODD = VectorShuffle.fromValues(ByteVector.SPECIES_128, 4, 5, 6, 7, 12, 13, 14, 15, 4, 5, 6, 7, 12, 13, 14, 15);
    private static final VectorShuffle<Byte> SWAPPED = VectorShuffle.fromValues(ByteVector.SPECIES_128, 0, 1, 2, 3, 9, 8, 10, 11, 0, 1, 2, 3, 8, 9, 10, 11);

    private static final VectorShuffle<Integer> EVEN_DWORDS = VectorShuffle.fromValues(IntVector.SPECIES_128, 0, 2, 3, 1);
    private static final VectorShuffle<Integer> REVERSED_PAIR = VectorShuffle.fromValues(IntVector.SPECIES_128, 2, 0, 3, 1);

    private final int[] a = {Integer.MIN_VALUE, 42, 0xfedcba98, 7};
    private final int[] b = {-1, 15, 0x89abcdef, 9};

    @Before
    public void checkTarget() {
        Assume.assumeTrue(getTarget().arch instanceof AMD64);
        VectorArchitecture arch = ((VectorLoweringProvider) getProviders().getLowerer()).getVectorArchitecture();
        Assume.assumeTrue(arch.getSupportedVectorArithmeticLength(StampFactory.forKind(JavaKind.Long), 2, IntegerStamp.OPS.getMul()) == 2);
    }

    private static IntVector select(int[] in, VectorShuffle<Byte> mask) {
        return IntVector.fromArray(IntVector.SPECIES_128, in, 0).reinterpretAsBytes().rearrange(mask).reinterpretAsInts();
    }

    private static IntVector selectDwords(int[] in, VectorShuffle<Integer> mask) {
        return IntVector.fromArray(IntVector.SPECIES_128, in, 0).rearrange(mask);
    }

    private static LongVector widen(IntVector in) {
        return (LongVector) in.convert(VectorOperators.ZERO_EXTEND_I2L, 0);
    }

    public static long[] unsignedEven(int[] a, int[] b, long[] out) {
        widen(select(a, EVEN)).mul(widen(select(b, EVEN))).intoArray(out, 0);
        return out;
    }

    public static long[] dwords(int[] a, int[] b, long[] out) {
        widen(selectDwords(a, EVEN_DWORDS)).mul(widen(selectDwords(b, EVEN_DWORDS))).intoArray(out, 0);
        return out;
    }

    public static long[] mixed(int[] a, int[] b, long[] out) {
        widen(selectDwords(a, EVEN_DWORDS)).mul(widen(select(b, EVEN))).intoArray(out, 0);
        return out;
    }

    @Test
    public void testEvenDwords() {
        long first = Integer.toUnsignedLong(a[0]) * Integer.toUnsignedLong(b[0]);
        long second = Integer.toUnsignedLong(a[2]) * Integer.toUnsignedLong(b[2]);
        Assert.assertArrayEquals(new long[]{first, second}, unsignedEven(a, b, new long[2]));
        for (String method : new String[]{"unsignedEven", "dwords", "mixed"}) {
            checkLIRforAll(method, op -> op.name().endsWith("VPMULUDQ"), 1);
            // The generic pre-AVX512 qword multiply can also contain a VPMULUDQ. Check that the
            // extensions feeding it were actually subsumed by the match.
            checkLIRforAll(method, op -> op.name().endsWith("VPMOVZXDQ"), 0);
            test(method, a, b, (ArgSupplier) () -> new long[2]);
        }
    }

    public static long[] packed(int[] a, int[] b, long[] out) {
        widen(IntVector.fromArray(IntVector.SPECIES_128, a, 0)).mul(widen(IntVector.fromArray(IntVector.SPECIES_128, b, 0))).intoArray(out, 0);
        return out;
    }

    public static long[] contiguous(int[] a, int[] b, long[] out) {
        widen(IntVector.fromArray(IntVector.SPECIES_128, a, 0)).mul(widen(select(b, EVEN))).intoArray(out, 0);
        return out;
    }

    public static long[] odd(int[] a, int[] b, long[] out) {
        widen(select(a, EVEN)).mul(widen(select(b, ODD))).intoArray(out, 0);
        return out;
    }

    public static long[] swapped(int[] a, int[] b, long[] out) {
        widen(select(a, SWAPPED)).mul(widen(select(b, EVEN))).intoArray(out, 0);
        return out;
    }

    public static long[] reversedPair(int[] a, int[] b, long[] out) {
        widen(selectDwords(a, REVERSED_PAIR)).mul(widen(selectDwords(b, EVEN_DWORDS))).intoArray(out, 0);
        return out;
    }

    @Test
    public void testProductsWithExtensions() {
        checkLIRforAll("odd", op -> op.name().endsWith("VPMOVZXDQ"), 1);
        for (String method : new String[]{"packed", "contiguous", "odd", "swapped", "reversedPair"}) {
            checkLIRforAll(method, op -> op.name().endsWith("VPMULUDQ"), 1);
            checkLIRforAll(method, op -> op.name().endsWith("VPMULLD"), 0);
            test(method, a, b, (ArgSupplier) () -> new long[2]);
        }
    }

    public static long[] shared(int[] a, int[] b, long[] out) {
        LongVector x = widen(select(a, EVEN));
        x.intoArray(out, 2);
        x.mul(widen(select(b, EVEN))).intoArray(out, 0);
        return out;
    }

    @Test
    public void testSharedOperand() {
        checkLIRforAll("shared", op -> op.name().endsWith("VPMULLD"), 0);
        checkLIRforAll("shared", op -> op.name().endsWith("VPMULLQ"), 0);
        checkLIRforAll("shared", op -> op.name().endsWith("VPMULUDQ"), 1);
        checkLIRforAll("shared", op -> op.name().endsWith("VPMOVZXDQ"), 1);
        test("shared", a, b, (ArgSupplier) () -> new long[4]);
    }

    public static long[] signed(int[] a, int[] b, long[] out) {
        LongVector x = (LongVector) select(a, EVEN).convert(VectorOperators.I2L, 0);
        x.mul(widen(select(b, EVEN))).intoArray(out, 0);
        return out;
    }

    @Test
    public void testSignedOperand() {
        test("signed", a, b, (ArgSupplier) () -> new long[2]);
    }
}
