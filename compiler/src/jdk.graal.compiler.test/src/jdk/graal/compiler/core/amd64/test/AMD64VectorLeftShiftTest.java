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

import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.test.MatchRuleTest;
import jdk.graal.compiler.test.AddModules;
import jdk.graal.compiler.vector.architecture.VectorArchitecture;
import jdk.graal.compiler.vector.architecture.VectorLoweringProvider;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.ShortVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import jdk.vm.ci.amd64.AMD64;

@AddModules("jdk.incubator.vector")
public class AMD64VectorLeftShiftTest extends MatchRuleTest {
    private static final long[] LONGS = {Long.MAX_VALUE, Long.MIN_VALUE, -1, 0, 1, -2, 0x123456789abcdef0L, 0xfedcba9876543210L};

    private Object[] boundArgs;

    @Override
    protected Object[] getArgumentToBind() {
        return boundArgs;
    }

    public static Object shift(VectorSpecies<?> species, Object input, int distance) {
        return species.fromArray(input, 0).lanewise(VectorOperators.LSHL, distance).toArray();
    }

    private void checkShift(VectorSpecies<?> species, Object input, int distance, boolean constant) {
        Assume.assumeTrue(getTarget().arch instanceof AMD64);
        VectorArchitecture arch = ((VectorLoweringProvider) getProviders().getLowerer()).getVectorArchitecture();
        IntegerStamp stamp = IntegerStamp.create(species.elementSize());
        int lanes = species.length();
        int supported = species.elementType() == byte.class ? arch.getSupportedVectorArithmeticLength(stamp, lanes, IntegerStamp.OPS.getAdd())
                        : arch.getSupportedVectorShiftWithScalarCount(stamp, lanes, IntegerStamp.OPS.getShl());
        Assume.assumeTrue(supported == lanes);
        boundArgs = new Object[]{species, NO_BIND, constant ? distance : NO_BIND};
        test("shift", species, input, distance);
    }

    private void checkLeftShiftByOne(VectorSpecies<?> species, Object input, String opcode) {
        checkShift(species, input, 1, true);
        checkLIRforAll("shift", op -> op.name().endsWith(opcode), 1);
        if (species.elementType() == long.class) {
            checkLIRforAll("shift", op -> op.name().endsWith("VPSLLQ"), 0);
        }
    }

    @Test
    public void test128() {
        checkLeftShiftByOne(LongVector.SPECIES_128, LONGS, "VPADDQ");
    }

    @Test
    public void test256() {
        checkLeftShiftByOne(LongVector.SPECIES_256, LONGS, "VPADDQ");
    }

    @Test
    public void test512() {
        checkLeftShiftByOne(LongVector.SPECIES_512, LONGS, "VPADDQ");
    }

    @Test
    public void testNarrowLanes() {
        byte[] bytes = {127, -128, -1, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
        checkLeftShiftByOne(ByteVector.SPECIES_128, bytes, "VPADDB");
        checkShift(ByteVector.SPECIES_128, bytes, 2, true);
        checkLeftShiftByOne(ShortVector.SPECIES_128, new short[]{Short.MAX_VALUE, Short.MIN_VALUE, -1, 0, 1, 2, 3, 4}, "VPADDW");
        checkLeftShiftByOne(IntVector.SPECIES_128, new int[]{Integer.MAX_VALUE, Integer.MIN_VALUE, -1, 0}, "VPADDD");
    }

    @Test
    public void testWideBytes() {
        byte[] in = new byte[ByteVector.SPECIES_512.length()];
        for (int i = 0; i < in.length; i++) {
            in[i] = (byte) (i * 13);
        }
        checkLeftShiftByOne(ByteVector.SPECIES_512, in, "VPADDB");
    }

    @Test
    public void testMaskedShiftCount() {
        checkShift(IntVector.SPECIES_128, new int[]{Integer.MAX_VALUE, Integer.MIN_VALUE, -1, 0}, 33, true);
        checkLIRforAll("shift", op -> op.name().endsWith("VPADDD"), 1);
        checkLIRforAll("shift", op -> op.name().endsWith("VPSLLD"), 0);
    }

    @Test
    public void testOtherCounts() {
        for (boolean constant : new boolean[]{true, false}) {
            checkShift(LongVector.SPECIES_128, LONGS, constant ? 2 : 1, constant);
            checkLIRforAll("shift", op -> op.name().endsWith("VPSLLQ"), 1);
            checkLIRforAll("shift", op -> op.name().endsWith("VPADDQ"), 0);
        }
    }
}
