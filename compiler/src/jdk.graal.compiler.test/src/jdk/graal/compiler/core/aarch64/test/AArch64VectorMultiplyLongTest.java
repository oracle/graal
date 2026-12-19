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

package jdk.graal.compiler.core.aarch64.test;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.test.AddModules;
import jdk.graal.compiler.vector.architecture.VectorArchitecture;
import jdk.graal.compiler.vector.architecture.VectorLoweringProvider;
import jdk.graal.compiler.vector.lir.aarch64.AArch64VectorLongMulOp;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.ShortVector;
import jdk.incubator.vector.VectorOperators;
import jdk.vm.ci.meta.JavaKind;

@AddModules("jdk.incubator.vector")
public class AArch64VectorMultiplyLongTest extends AArch64MatchRuleTest {

    @Before
    public void checkVectorSupport() {
        VectorArchitecture arch = ((VectorLoweringProvider) getProviders().getLowerer()).getVectorArchitecture();
        Assume.assumeTrue(arch.getSupportedVectorArithmeticLength(StampFactory.forKind(JavaKind.Long), 2, IntegerStamp.OPS.getMul()) == 2);
    }

    public static short[] signedByteProduct(byte[] a, byte[] b, short[] out) {
        ShortVector x = (ShortVector) ByteVector.fromArray(ByteVector.SPECIES_64, a, 0).convertShape(VectorOperators.B2S, ShortVector.SPECIES_128, 0);
        ShortVector y = (ShortVector) ByteVector.fromArray(ByteVector.SPECIES_64, b, 0).convertShape(VectorOperators.B2S, ShortVector.SPECIES_128, 0);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    public static short[] unsignedByteProduct(byte[] a, byte[] b, short[] out) {
        ShortVector x = (ShortVector) ByteVector.fromArray(ByteVector.SPECIES_64, a, 0).convertShape(VectorOperators.ZERO_EXTEND_B2S, ShortVector.SPECIES_128, 0);
        ShortVector y = (ShortVector) ByteVector.fromArray(ByteVector.SPECIES_64, b, 0).convertShape(VectorOperators.ZERO_EXTEND_B2S, ShortVector.SPECIES_128, 0);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    @Test
    public void testByteProducts() {
        byte[] a = {-1, Byte.MIN_VALUE, 3, 0, 5, 6, 7, Byte.MAX_VALUE};
        byte[] b = {5, -1, Byte.MIN_VALUE, 7, Byte.MAX_VALUE, -2, 1, 3};
        test("signedByteProduct", a, b, (ArgSupplier) () -> new short[8]);
        checkLIRforAll("signedByteProduct", op -> op.name().equals("SMULL"), 1);
        test("unsignedByteProduct", a, b, (ArgSupplier) () -> new short[8]);
        checkLIRforAll("unsignedByteProduct", op -> op.name().equals("UMULL"), 1);
    }

    public static int[] signedShortProduct(short[] a, short[] b, int[] out) {
        IntVector x = (IntVector) ShortVector.fromArray(ShortVector.SPECIES_64, a, 0).convertShape(VectorOperators.S2I, IntVector.SPECIES_128, 0);
        IntVector y = (IntVector) ShortVector.fromArray(ShortVector.SPECIES_64, b, 0).convertShape(VectorOperators.S2I, IntVector.SPECIES_128, 0);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    public static int[] unsignedShortProduct(short[] a, short[] b, int[] out) {
        IntVector x = (IntVector) ShortVector.fromArray(ShortVector.SPECIES_64, a, 0).convertShape(VectorOperators.ZERO_EXTEND_S2I, IntVector.SPECIES_128, 0);
        IntVector y = (IntVector) ShortVector.fromArray(ShortVector.SPECIES_64, b, 0).convertShape(VectorOperators.ZERO_EXTEND_S2I, IntVector.SPECIES_128, 0);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    @Test
    public void testShortProducts() {
        short[] a = {-1, Short.MIN_VALUE, 3, Short.MAX_VALUE};
        short[] b = {5, -1, Short.MIN_VALUE, 7};
        test("signedShortProduct", a, b, (ArgSupplier) () -> new int[4]);
        checkLIRforAll("signedShortProduct", op -> op.name().equals("SMULL"), 1);
        test("unsignedShortProduct", a, b, (ArgSupplier) () -> new int[4]);
        checkLIRforAll("unsignedShortProduct", op -> op.name().equals("UMULL"), 1);
    }

    public static long[] unsignedWideningProduct(int[] a, int[] b, long[] out) {
        LongVector x = (LongVector) IntVector.fromArray(IntVector.SPECIES_128, a, 0).convert(VectorOperators.ZERO_EXTEND_I2L, 0);
        LongVector y = (LongVector) IntVector.fromArray(IntVector.SPECIES_128, b, 0).convert(VectorOperators.ZERO_EXTEND_I2L, 1);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    @Test
    public void testUnsignedWideningProduct() {
        test("unsignedWideningProduct", new int[]{-1, Integer.MIN_VALUE, 3, 4}, new int[]{5, 6, -1, 7}, (ArgSupplier) () -> new long[2]);
        checkLIRforAll("unsignedWideningProduct", op -> op.name().equals("UMULL"), 1);
        checkLIRforAll("unsignedWideningProduct", op -> op instanceof AArch64VectorLongMulOp, 0);
    }

    public static long[] signedWideningProduct(int[] a, int[] b, long[] out) {
        LongVector x = (LongVector) IntVector.fromArray(IntVector.SPECIES_128, a, 0).convert(VectorOperators.I2L, 0);
        LongVector y = (LongVector) IntVector.fromArray(IntVector.SPECIES_128, b, 0).convert(VectorOperators.I2L, 1);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    @Test
    public void testSignedWideningProduct() {
        test("signedWideningProduct", new int[]{-1, Integer.MIN_VALUE, 3, 4}, new int[]{5, 6, -1, Integer.MIN_VALUE}, (ArgSupplier) () -> new long[2]);
        test("signedWideningProduct", new int[]{0, Integer.MAX_VALUE, 1, -7}, new int[]{-1, 0, Integer.MAX_VALUE, 0}, (ArgSupplier) () -> new long[2]);
        checkLIRforAll("signedWideningProduct", op -> op.name().equals("SMULL"), 1);
        checkLIRforAll("signedWideningProduct", op -> op instanceof AArch64VectorLongMulOp, 0);
    }

    public static int[] byteToIntProduct(byte[] a, byte[] b, int[] out) {
        IntVector x = (IntVector) ByteVector.fromArray(ByteVector.SPECIES_64, a, 0).convertShape(VectorOperators.B2I, IntVector.SPECIES_128, 0);
        IntVector y = (IntVector) ByteVector.fromArray(ByteVector.SPECIES_64, b, 0).convertShape(VectorOperators.B2I, IntVector.SPECIES_128, 0);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    @Test
    public void testByteToIntProduct() {
        test("byteToIntProduct", new byte[]{-1, Byte.MIN_VALUE, 3, 4, 5, 6, 7, 8}, new byte[]{5, 6, -1, 7, 8, 9, 10, 11}, (ArgSupplier) () -> new int[4]);
        checkLIRforAll("byteToIntProduct", op -> op.name().equals("SMULL") || op.name().equals("UMULL"), 0);
    }

    public static int[] shortProduct64(short[] a, short[] b, int[] out) {
        IntVector x = (IntVector) ShortVector.fromArray(ShortVector.SPECIES_64, a, 0).convert(VectorOperators.S2I, 0);
        IntVector y = (IntVector) ShortVector.fromArray(ShortVector.SPECIES_64, b, 0).convert(VectorOperators.S2I, 0);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    @Test
    public void testShortProduct64() {
        test("shortProduct64", new short[]{-1, Short.MIN_VALUE, 3, 4}, new short[]{5, -1, 6, 7}, (ArgSupplier) () -> new int[2]);
        checkLIRforAll("shortProduct64", op -> op.name().equals("SMULL") || op.name().equals("UMULL"), 0);
    }

    public static long[] signedUnsignedWideningProduct(int[] a, int[] b, long[] out) {
        LongVector x = (LongVector) IntVector.fromArray(IntVector.SPECIES_128, a, 0).convert(VectorOperators.I2L, 0);
        LongVector y = (LongVector) IntVector.fromArray(IntVector.SPECIES_128, b, 0).convert(VectorOperators.ZERO_EXTEND_I2L, 1);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    public static long[] unsignedSignedWideningProduct(int[] a, int[] b, long[] out) {
        LongVector x = (LongVector) IntVector.fromArray(IntVector.SPECIES_128, a, 0).convert(VectorOperators.ZERO_EXTEND_I2L, 0);
        LongVector y = (LongVector) IntVector.fromArray(IntVector.SPECIES_128, b, 0).convert(VectorOperators.I2L, 1);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    @Test
    public void testMixedWideningProducts() {
        for (String method : new String[]{"signedUnsignedWideningProduct", "unsignedSignedWideningProduct"}) {
            checkFallbackProduct(method, 2);
        }
    }

    public static long[] sharedWideningProduct(int[] a, int[] b, long[] out) {
        LongVector x = (LongVector) IntVector.fromArray(IntVector.SPECIES_128, a, 0).convert(VectorOperators.ZERO_EXTEND_I2L, 0);
        LongVector y = (LongVector) IntVector.fromArray(IntVector.SPECIES_128, b, 0).convert(VectorOperators.ZERO_EXTEND_I2L, 1);
        x.intoArray(out, 2);
        x.mul(y).intoArray(out, 0);
        return out;
    }

    @Test
    public void testSharedWideningProduct() {
        checkFallbackProduct("sharedWideningProduct", 4);
    }

    private void checkFallbackProduct(String method, int outputLength) {
        test(method, new int[]{-1, Integer.MIN_VALUE, 3, 4}, new int[]{5, 6, -1, Integer.MIN_VALUE}, (ArgSupplier) () -> new long[outputLength]);
        test(method, new int[]{0, Integer.MAX_VALUE, 1, -7}, new int[]{-1, 0, Integer.MAX_VALUE, 0}, (ArgSupplier) () -> new long[outputLength]);
        checkLIRforAll(method, op -> op.name().equals("SMULL") || op.name().equals("UMULL"), 0);
        checkLIRforAll(method, op -> op instanceof AArch64VectorLongMulOp, 1);
    }
}
