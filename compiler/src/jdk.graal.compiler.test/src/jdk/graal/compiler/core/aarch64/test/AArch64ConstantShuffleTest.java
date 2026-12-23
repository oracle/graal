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
import org.junit.Test;

import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.test.AddModules;
import jdk.graal.compiler.vector.architecture.VectorArchitecture;
import jdk.graal.compiler.vector.architecture.VectorLoweringProvider;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorShuffle;

@AddModules("jdk.incubator.vector")
public class AArch64ConstantShuffleTest extends AArch64MatchRuleTest {
    private static final VectorShuffle<Byte> EVEN_WORDS = VectorShuffle.fromValues(ByteVector.SPECIES_128, 0, 1, 2, 3, 8, 9, 10, 11, 0, 1, 2, 3, 8, 9, 10, 11);
    private static final VectorShuffle<Byte> ODD_DWORDS = VectorShuffle.fromValues(ByteVector.SPECIES_128, 8, 9, 10, 11, 12, 13, 14, 15, 8, 9, 10, 11, 12, 13, 14, 15);
    private static final VectorShuffle<Byte> ODD_BYTES = VectorShuffle.fromValues(ByteVector.SPECIES_64, 1, 3, 5, 7, 1, 3, 5, 7);
    private static final VectorShuffle<Byte> NEAR_MISS = VectorShuffle.fromValues(ByteVector.SPECIES_128, 0, 1, 2, 3, 8, 9, 10, 11, 0, 1, 2, 3, 8, 9, 10, 12);

    private static final VectorShuffle<Byte> COPY_EVEN_WORDS = VectorShuffle.fromValues(ByteVector.SPECIES_128, 0, 1, 2, 3, 0, 1, 2, 3, 8, 9, 10, 11, 8, 9, 10, 11);
    private static final VectorShuffle<Byte> COPY_ODD_BYTES = VectorShuffle.fromValues(ByteVector.SPECIES_64, 1, 1, 3, 3, 5, 5, 7, 7);
    private static final VectorShuffle<Byte> COPY_LOW_BYTES = VectorShuffle.fromValues(ByteVector.SPECIES_64, 0, 0, 1, 1, 2, 2, 3, 3);
    private static final VectorShuffle<Byte> COPY_HIGH_SHORTS = VectorShuffle.fromValues(ByteVector.SPECIES_128, 8, 9, 8, 9, 10, 11, 10, 11, 12, 13, 12, 13, 14, 15, 14, 15);
    private static final VectorShuffle<Byte> NOT_DUPLICATED = VectorShuffle.fromValues(ByteVector.SPECIES_128, 8, 9, 8, 9, 10, 11, 10, 11, 12, 13, 12, 13, 14, 15, 14, 14);

    private static final VectorShuffle<Integer> ROTATE_INTS = VectorShuffle.fromValues(IntVector.SPECIES_128, 3, 0, 1, 2);
    private static final VectorShuffle<Byte> ROTATE_BYTES = VectorShuffle.fromValues(ByteVector.SPECIES_64, 1, 2, 3, 4, 5, 6, 7, 0);
    private static final VectorShuffle<Byte> NOT_CYCLIC = VectorShuffle.fromValues(ByteVector.SPECIES_64, 1, 2, 3, 4, 5, 6, 7, 1);

    private static final VectorShuffle<Byte> EXTRACT = VectorShuffle.fromValues(ByteVector.SPECIES_128, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23);
    private static final VectorShuffle<Byte> EXTRACT_REVERSE = VectorShuffle.fromValues(ByteVector.SPECIES_64, 11, 12, 13, 14, 15, 0, 1, 2);
    private static final VectorShuffle<Byte> WRONG_SOURCE = VectorShuffle.fromValues(ByteVector.SPECIES_64, 11, 12, 13, 14, 15, 0, 1, 10);

    private static final VectorShuffle<Byte> PAIR_ZIP_LOW = VectorShuffle.fromValues(ByteVector.SPECIES_64, 0, 8, 1, 9, 2, 10, 3, 11);
    private static final VectorShuffle<Byte> PAIR_ZIP_HIGH = VectorShuffle.fromValues(ByteVector.SPECIES_128, 24, 25, 26, 27, 8, 9, 10, 11, 28, 29, 30, 31, 12, 13, 14, 15);
    private static final VectorShuffle<Byte> PAIR_TRN_EVEN = VectorShuffle.fromValues(ByteVector.SPECIES_64, 0, 8, 2, 10, 4, 12, 6, 14);
    private static final VectorShuffle<Byte> PAIR_TRN_ODD = VectorShuffle.fromValues(ByteVector.SPECIES_64, 1, 9, 3, 11, 5, 13, 7, 15);
    private static final VectorShuffle<Byte> PAIR_UZP_EVEN = VectorShuffle.fromValues(ByteVector.SPECIES_128, 0, 1, 2, 3, 8, 9, 10, 11, 16, 17, 18, 19, 24, 25, 26, 27);
    private static final VectorShuffle<Byte> PAIR_UZP_ODD = VectorShuffle.fromValues(ByteVector.SPECIES_64, 1, 3, 5, 7, 9, 11, 13, 15);
    private static final VectorShuffle<Byte> PAIR_WRONG_BYTE = VectorShuffle.fromValues(ByteVector.SPECIES_128, 24, 25, 26, 27, 8, 9, 10, 11, 28, 29, 30, 31, 12, 13, 15, 14);
    private static final VectorShuffle<Byte> PAIR_WRONG_INPUT = VectorShuffle.fromValues(ByteVector.SPECIES_64, 0, 8, 1, 9, 2, 10, 3, 3);

    private static final VectorShuffle<Byte> SELECT_ODD = VectorShuffle.fromValues(ByteVector.SPECIES_64, 0, 9, 2, 11, 4, 13, 6, 15);
    private static final VectorShuffle<Byte> SELECT_EVEN = VectorShuffle.fromValues(ByteVector.SPECIES_64, 8, 1, 10, 3, 12, 5, 14, 7);

    public static byte[] evenWords(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, in, 0).rearrange(EVEN_WORDS).intoArray(out, 0);
        return out;
    }

    @Test
    public void testEvenWords() {
        checkShuffle("evenWords", 16, "UNZIPEVEN");
    }

    public static byte[] oddDoubleWords(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, in, 0).rearrange(ODD_DWORDS).intoArray(out, 0);
        return out;
    }

    @Test
    public void testOddDoubleWords() {
        checkShuffle("oddDoubleWords", 16, "UNZIPODD");
    }

    public static byte[] oddBytes(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, in, 0).rearrange(ODD_BYTES).intoArray(out, 0);
        return out;
    }

    @Test
    public void testOddBytes() {
        checkShuffle("oddBytes", 8, "UNZIPODD");
    }

    public static byte[] nearMiss(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, in, 0).rearrange(NEAR_MISS).intoArray(out, 0);
        return out;
    }

    @Test
    public void testNearMiss() {
        checkShuffle("nearMiss", 16, "TBL");
    }

    public static byte[] copyEvenWords(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, in, 0).rearrange(COPY_EVEN_WORDS).intoArray(out, 0);
        return out;
    }

    public static byte[] copyOddBytes(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, in, 0).rearrange(COPY_ODD_BYTES).intoArray(out, 0);
        return out;
    }

    public static byte[] copyLowBytes(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, in, 0).rearrange(COPY_LOW_BYTES).intoArray(out, 0);
        return out;
    }

    public static byte[] copyHighShorts(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, in, 0).rearrange(COPY_HIGH_SHORTS).intoArray(out, 0);
        return out;
    }

    public static byte[] notDuplicated(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, in, 0).rearrange(NOT_DUPLICATED).intoArray(out, 0);
        return out;
    }

    @Test
    public void testDuplicatedLanes() {
        checkShuffle("copyEvenWords", 16, "ZIPEVEN");
        checkShuffle("copyOddBytes", 8, "ZIPODD");
        checkShuffle("copyLowBytes", 8, "ZIPLOW");
        checkShuffle("copyHighShorts", 16, "ZIPHIGH");
        checkShuffle("notDuplicated", 16, "TBL");
    }

    public static byte[] rotateInts(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, in, 0).reinterpretAsInts().rearrange(ROTATE_INTS).reinterpretAsBytes().intoArray(out, 0);
        return out;
    }

    public static byte[] rotateBytes(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, in, 0).rearrange(ROTATE_BYTES).intoArray(out, 0);
        return out;
    }

    public static byte[] notCyclic(byte[] in, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, in, 0).rearrange(NOT_CYCLIC).intoArray(out, 0);
        return out;
    }

    @Test
    public void testCyclicPermute() {
        checkShuffle("rotateInts", 16, "EXT");
        checkShuffle("rotateBytes", 8, "EXT");
        checkShuffle("notCyclic", 8, "TBL");
    }

    private void checkShuffle(String method, int length, String opcode) {
        VectorArchitecture arch = ((VectorLoweringProvider) getProviders().getLowerer()).getVectorArchitecture();
        Assume.assumeTrue(arch.getSupportedVectorPermuteLength(StampFactory.forInteger(Byte.SIZE), length) == length);
        byte[] in = new byte[length];
        for (int i = 0; i < length; i++) {
            in[i] = (byte) i;
        }
        test(method, in, (ArgSupplier) () -> new byte[length]);
        checkLIRforAll(method, op -> op.name().equals(opcode), 1);
    }

    public static byte[] extract(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, a, 0).rearrange(EXTRACT, ByteVector.fromArray(ByteVector.SPECIES_128, b, 0)).intoArray(out, 0);
        return out;
    }

    public static byte[] extractReverse(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, a, 0).rearrange(EXTRACT_REVERSE, ByteVector.fromArray(ByteVector.SPECIES_64, b, 0)).intoArray(out, 0);
        return out;
    }

    public static byte[] wrongSource(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, a, 0).rearrange(WRONG_SOURCE, ByteVector.fromArray(ByteVector.SPECIES_64, b, 0)).intoArray(out, 0);
        return out;
    }

    @Test
    public void testExtract() {
        checkPair("extract", 16, "EXT", 1);
        checkPair("extractReverse", 8, "EXT", 1);
        // Both inputs rotate, but the source mask still requires a blend rather than one EXT.
        checkPair("wrongSource", 8, "EXT", 2);
        checkLIRforAll("wrongSource", op -> op.name().equals("CMOV"), 1);
    }

    public static byte[] pairZipLow(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, a, 0).rearrange(PAIR_ZIP_LOW, ByteVector.fromArray(ByteVector.SPECIES_64, b, 0)).intoArray(out, 0);
        return out;
    }

    public static byte[] pairZipHigh(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, a, 0).rearrange(PAIR_ZIP_HIGH, ByteVector.fromArray(ByteVector.SPECIES_128, b, 0)).intoArray(out, 0);
        return out;
    }

    public static byte[] pairTrnEven(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, a, 0).rearrange(PAIR_TRN_EVEN, ByteVector.fromArray(ByteVector.SPECIES_64, b, 0)).intoArray(out, 0);
        return out;
    }

    public static byte[] pairTrnOdd(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, a, 0).rearrange(PAIR_TRN_ODD, ByteVector.fromArray(ByteVector.SPECIES_64, b, 0)).intoArray(out, 0);
        return out;
    }

    public static byte[] pairUzpEven(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, a, 0).rearrange(PAIR_UZP_EVEN, ByteVector.fromArray(ByteVector.SPECIES_128, b, 0)).intoArray(out, 0);
        return out;
    }

    public static byte[] pairUzpOdd(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, a, 0).rearrange(PAIR_UZP_ODD, ByteVector.fromArray(ByteVector.SPECIES_64, b, 0)).intoArray(out, 0);
        return out;
    }

    public static byte[] pairWrongByte(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_128, a, 0).rearrange(PAIR_WRONG_BYTE, ByteVector.fromArray(ByteVector.SPECIES_128, b, 0)).intoArray(out, 0);
        return out;
    }

    public static byte[] pairWrongInput(byte[] a, byte[] b, byte[] out) {
        ByteVector.fromArray(ByteVector.SPECIES_64, a, 0).rearrange(PAIR_WRONG_INPUT, ByteVector.fromArray(ByteVector.SPECIES_64, b, 0)).intoArray(out, 0);
        return out;
    }

    public static byte[] pairPermutedLeft(byte[] a, byte[] b, byte[] out) {
        ByteVector x = ByteVector.fromArray(ByteVector.SPECIES_64, a, 0);
        ByteVector y = ByteVector.fromArray(ByteVector.SPECIES_64, b, 0).rearrange(COPY_ODD_BYTES);
        y.rearrange(SELECT_ODD, x).intoArray(out, 0);
        return out;
    }

    public static byte[] pairPermutedRight(byte[] a, byte[] b, byte[] out) {
        ByteVector x = ByteVector.fromArray(ByteVector.SPECIES_64, a, 0);
        ByteVector y = ByteVector.fromArray(ByteVector.SPECIES_64, b, 0).rearrange(COPY_ODD_BYTES);
        x.rearrange(SELECT_EVEN, y).intoArray(out, 0);
        return out;
    }

    @Test
    public void testPairShuffles() {
        checkPair("pairZipLow", 8, "ZIPLOW", 1);
        checkPair("pairZipHigh", 16, "ZIPHIGH", 1);
        checkPair("pairTrnEven", 8, "ZIPEVEN", 1);
        checkPair("pairTrnOdd", 8, "ZIPODD", 1);
        checkPair("pairUzpEven", 16, "UNZIPEVEN", 1);
        checkPair("pairUzpOdd", 8, "UNZIPODD", 1);
        checkPair("pairPermutedLeft", 8, "ZIPODD", 1);
        checkPair("pairPermutedRight", 8, "ZIPODD", 1);
        checkPair("pairWrongByte", 16, "CMOV", 1);
        checkPair("pairWrongInput", 8, "CMOV", 1);
    }

    private void checkPair(String method, int length, String opcode, int expected) {
        VectorArchitecture arch = ((VectorLoweringProvider) getProviders().getLowerer()).getVectorArchitecture();
        Assume.assumeTrue(arch.getSupportedVectorPermuteLength(StampFactory.forInteger(Byte.SIZE), length) == length);
        byte[] a = new byte[length];
        byte[] b = new byte[length];
        for (int i = 0; i < length; i++) {
            a[i] = (byte) i;
            b[i] = (byte) (length + i);
        }
        test(method, a, b, (ArgSupplier) () -> new byte[length]);
        checkLIRforAll(method, op -> op.name().equals(opcode), expected);
        if (expected == 1 && !opcode.equals("CMOV")) {
            checkLIRforAll(method, op -> op.name().equals("CMOV"), 0);
        }
    }
}
