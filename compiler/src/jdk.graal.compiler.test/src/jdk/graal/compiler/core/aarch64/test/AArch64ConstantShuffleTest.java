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
}
