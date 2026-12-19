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

import org.junit.Assume;
import org.junit.Test;

import jdk.graal.compiler.asm.amd64.AMD64BaseAssembler;
import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.test.MatchRuleTest;
import jdk.graal.compiler.lir.amd64.vector.AMD64VectorShuffle.ConstShuffleBytesOp;
import jdk.graal.compiler.lir.amd64.vector.AMD64VectorShuffle.ShuffleWordOp;
import jdk.graal.compiler.test.AddModules;
import jdk.graal.compiler.vector.architecture.VectorArchitecture;
import jdk.graal.compiler.vector.architecture.VectorLoweringProvider;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.Vector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import jdk.vm.ci.amd64.AMD64;

@AddModules("jdk.incubator.vector")
public class AMD64VectorByteAlignedRotateTest extends MatchRuleTest {
    private static final LongVector LEFT_COUNTS = LongVector.fromArray(LongVector.SPECIES_128, new long[]{40, 48}, 0);
    private static final LongVector RIGHT_COUNTS = LongVector.fromArray(LongVector.SPECIES_128, new long[]{24, 16}, 0);

    private Object[] boundArgs;

    @Override
    protected Object[] getArgumentToBind() {
        return boundArgs;
    }

    public static byte[] rotate(VectorSpecies<Byte> species, int bits, boolean reinterpret, int left, int right, byte[] input, byte[] out) {
        var bytes = ByteVector.fromArray(species, input, 0);
        var result = switch (bits) {
            case Short.SIZE -> combine(bytes.reinterpretAsShorts(), reinterpret, left, right);
            case Integer.SIZE -> combine(bytes.reinterpretAsInts(), reinterpret, left, right);
            case Long.SIZE -> combine(bytes.reinterpretAsLongs(), reinterpret, left, right);
            default -> throw new AssertionError(bits);
        };
        result.intoArray(out, 0);
        return out;
    }

    private static <E> ByteVector combine(Vector<E> lanes, boolean reinterpret, int left, int right) {
        var l = lanes.lanewise(VectorOperators.LSHL, left);
        var r = lanes.lanewise(VectorOperators.LSHR, right);
        return reinterpret ? l.reinterpretAsBytes().or(r.reinterpretAsBytes()) : l.lanewise(VectorOperators.OR, r).reinterpretAsBytes();
    }

    private void check(VectorSpecies<Byte> species, int bits, int left, int right) {
        Assume.assumeTrue(getTarget().arch instanceof AMD64);
        VectorArchitecture arch = ((VectorLoweringProvider) getProviders().getLowerer()).getVectorArchitecture();
        int length = species.vectorBitSize() / bits;
        Assume.assumeTrue(arch.getSupportedVectorShiftWithScalarCount(IntegerStamp.create(bits), length, IntegerStamp.OPS.getShl()) == length);
        boolean complementary = left + right == bits;
        boolean nativeRotate = bits != Short.SIZE && AMD64BaseAssembler.supportsFullAVX512(((AMD64) getTarget().arch).getFeatures());
        boolean shuffle = !nativeRotate && complementary && right % Byte.SIZE == 0;
        boolean swapDwords = bits == Long.SIZE && right == Integer.SIZE;
        byte[] in = new byte[species.length()];
        for (int i = 0; i < in.length; i++) {
            in[i] = (byte) (i * 13 + 19);
        }
        for (boolean reinterpret : new boolean[]{false, true}) {
            boundArgs = new Object[]{species, bits, reinterpret, left, right, NO_BIND, NO_BIND};
            test("rotate", species, bits, reinterpret, left, right, in, (ArgSupplier) () -> new byte[in.length]);
            checkLIRforAll("rotate", op -> op instanceof ConstShuffleBytesOp, shuffle && !swapDwords ? 1 : 0);
            checkLIRforAll("rotate", op -> op instanceof ShuffleWordOp, shuffle && swapDwords ? 1 : 0);
            String suffix = bits == Long.SIZE ? "Q" : "D";
            checkLIRforAll("rotate", op -> op.name().endsWith("VPROR" + suffix) || op.name().endsWith("VPROL" + suffix), nativeRotate && complementary ? 1 : 0);
        }
    }

    private void checkWidth(VectorSpecies<Byte> species) {
        check(species, Short.SIZE, 8, 8);
        for (int right : new int[]{8, 16, 24}) {
            check(species, Integer.SIZE, Integer.SIZE - right, right);
        }
        if (species.vectorBitSize() > Long.SIZE) {
            for (int right : new int[]{16, 24, 32, 63}) {
                check(species, Long.SIZE, Long.SIZE - right, right);
            }
            check(species, Long.SIZE, 39, 24);
        }
    }

    @Test
    public void test64() {
        checkWidth(ByteVector.SPECIES_64);
    }

    @Test
    public void test128() {
        checkWidth(ByteVector.SPECIES_128);
    }

    @Test
    public void test256() {
        checkWidth(ByteVector.SPECIES_256);
    }

    @Test
    public void test512() {
        checkWidth(ByteVector.SPECIES_512);
    }

    @Test
    public void testFallback() {
        check(ByteVector.SPECIES_128, Short.SIZE, 9, 7);
        check(ByteVector.SPECIES_128, Short.SIZE, 7, 8);
        check(ByteVector.SPECIES_128, Integer.SIZE, 16, 8);
    }

    public static long[] directPerLane(long[] in, long[] out) {
        var v = LongVector.fromArray(LongVector.SPECIES_128, in, 0);
        v.lanewise(VectorOperators.LSHL, LEFT_COUNTS).or(v.lanewise(VectorOperators.LSHR, RIGHT_COUNTS)).intoArray(out, 0);
        return out;
    }

    @Test
    public void testPerLaneRotateCounts() {
        Assume.assumeTrue(getTarget().arch instanceof AMD64);
        VectorArchitecture arch = ((VectorLoweringProvider) getProviders().getLowerer()).getVectorArchitecture();
        Assume.assumeTrue(arch.getSupportedVectorArithmeticLength(IntegerStamp.create(Long.SIZE), 2, IntegerStamp.OPS.getUShr()) == 2);
        test("directPerLane", new long[]{0x123456789abcdef0L, 0xfedcba9876543210L}, (ArgSupplier) () -> new long[2]);
        checkLIRforAll("directPerLane", op -> op.name().endsWith("VPROLQ") || op.name().endsWith("VPRORQ"), 0);
    }
}
