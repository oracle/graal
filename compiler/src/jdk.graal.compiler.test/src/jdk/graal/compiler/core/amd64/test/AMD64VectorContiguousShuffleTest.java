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

import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.test.MatchRuleTest;
import jdk.graal.compiler.lir.LIRInstruction;
import jdk.graal.compiler.lir.amd64.vector.AMD64VectorBlend.EvexBlendOp;
import jdk.graal.compiler.lir.amd64.vector.AMD64VectorBlend.VexBlendOp;
import jdk.graal.compiler.lir.amd64.vector.AMD64VectorShuffle.ShuffleWordOp;
import jdk.graal.compiler.lir.amd64.vector.AMD64VectorShuffle.SliceOp;
import jdk.graal.compiler.test.AddModules;
import jdk.graal.compiler.vector.architecture.VectorArchitecture;
import jdk.graal.compiler.vector.architecture.VectorLoweringProvider;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorShuffle;
import jdk.vm.ci.amd64.AMD64;

@AddModules("jdk.incubator.vector")
public class AMD64VectorContiguousShuffleTest extends MatchRuleTest {
    private static final VectorShuffle<Byte> LOW_PAIR = VectorShuffle.fromValues(ByteVector.SPECIES_128, 0, 1, 2, 3, 4, 5, 6, 7, 16, 17, 18, 19, 20, 21, 22, 23);
    private static final VectorShuffle<Byte> HIGH_PAIR = VectorShuffle.fromValues(ByteVector.SPECIES_128, 8, 9, 10, 11, 12, 13, 14, 15, 24, 25, 26, 27, 28, 29, 30, 31);
    private static final VectorShuffle<Byte> WRONG_LANE = VectorShuffle.fromValues(ByteVector.SPECIES_128, 8, 9, 10, 11, 12, 13, 14, 15, 24, 25, 26, 27, 28, 29, 30, 22);
    private static final VectorShuffle<Byte> HIGH_FIRST = VectorShuffle.fromValues(ByteVector.SPECIES_128, 24, 25, 26, 27, 28, 29, 30, 31, 8, 9, 10, 11, 12, 13, 14, 15);
    private static final VectorShuffle<Byte> WRONG_SOURCE = VectorShuffle.fromValues(ByteVector.SPECIES_128, 8, 9, 10, 11, 12, 13, 14, 15, 24, 25, 26, 27, 28, 29, 30, 7);

    private static final VectorShuffle<Integer> DWORD_FIRST = VectorShuffle.fromValues(IntVector.SPECIES_128, 1, 2, 3, 7);
    private static final VectorShuffle<Integer> DWORD_LAST = VectorShuffle.fromValues(IntVector.SPECIES_128, 0, 1, 2, 0);

    private static final VectorShuffle<Integer> ROTATE_FIRST = VectorShuffle.fromValues(IntVector.SPECIES_128, 1, 2, 3, 4);
    private static final VectorShuffle<Integer> ROTATE_SECOND = VectorShuffle.fromValues(IntVector.SPECIES_128, 5, 6, 7, 0);

    public static int[] dwordSlice(int[] a, int[] b, int[] out) {
        var x = IntVector.fromArray(IntVector.SPECIES_128, a, 0);
        var y = IntVector.fromArray(IntVector.SPECIES_128, b, 0);
        x.rearrange(DWORD_FIRST, y.rearrange(DWORD_LAST)).intoArray(out, 0);
        return out;
    }

    public static int[] rotateAndShuffle(int[] a, int[] b, int[] out) {
        var x = IntVector.fromArray(IntVector.SPECIES_128, a, 0);
        var y = IntVector.fromArray(IntVector.SPECIES_128, b, 0);
        x.rearrange(ROTATE_FIRST, y.rearrange(DWORD_LAST)).intoArray(out, 0);
        return out;
    }

    public static int[] shuffleAndRotate(int[] a, int[] b, int[] out) {
        var x = IntVector.fromArray(IntVector.SPECIES_128, a, 0);
        var y = IntVector.fromArray(IntVector.SPECIES_128, b, 0);
        y.rearrange(DWORD_LAST).rearrange(ROTATE_SECOND, x).intoArray(out, 0);
        return out;
    }

    @Test
    public void testDwordSlice() {
        Assume.assumeTrue(getTarget().arch instanceof AMD64);
        VectorArchitecture arch = ((VectorLoweringProvider) getProviders().getLowerer()).getVectorArchitecture();
        Assume.assumeTrue(arch.getSupportedVectorPermuteLength(StampFactory.forInteger(Integer.SIZE), 4) == 4);
        for (String method : new String[]{"dwordSlice", "rotateAndShuffle", "shuffleAndRotate"}) {
            test(method, new int[]{0, 1, 2, 3}, new int[]{4, 5, 6, 7}, (ArgSupplier) () -> new int[4]);
            checkLIRforAll(method, op -> op instanceof SliceOp, 1);
            checkLIRforAll(method, op -> op instanceof ShuffleWordOp, 0);
            checkLIRforAll(method, AMD64VectorContiguousShuffleTest::isBlend, 0);
        }
    }

    public static byte[] forward(byte[] a, byte[] b, byte[] out) {
        var x = ByteVector.fromArray(ByteVector.SPECIES_128, a, 0);
        var y = ByteVector.fromArray(ByteVector.SPECIES_128, b, 0);
        x.rearrange(HIGH_PAIR, y.rearrange(LOW_PAIR, y)).intoArray(out, 0);
        return out;
    }

    public static byte[] reverse(byte[] a, byte[] b, byte[] out) {
        var x = ByteVector.fromArray(ByteVector.SPECIES_128, a, 0);
        var y = ByteVector.fromArray(ByteVector.SPECIES_128, b, 0);
        x.rearrange(LOW_PAIR, x).rearrange(HIGH_FIRST, y).intoArray(out, 0);
        return out;
    }

    public static byte[] wrongSource(byte[] a, byte[] b, byte[] out) {
        var x = ByteVector.fromArray(ByteVector.SPECIES_128, a, 0);
        var y = ByteVector.fromArray(ByteVector.SPECIES_128, b, 0);
        x.rearrange(WRONG_SOURCE, y.rearrange(LOW_PAIR, y)).intoArray(out, 0);
        return out;
    }

    public static byte[] wrongLane(byte[] a, byte[] b, byte[] out) {
        var x = ByteVector.fromArray(ByteVector.SPECIES_128, a, 0);
        var y = ByteVector.fromArray(ByteVector.SPECIES_128, b, 0);
        x.rearrange(WRONG_LANE, y.rearrange(LOW_PAIR, y)).intoArray(out, 0);
        return out;
    }

    @Test
    public void testSlices() {
        Assume.assumeTrue(getTarget().arch instanceof AMD64);
        VectorArchitecture arch = ((VectorLoweringProvider) getProviders().getLowerer()).getVectorArchitecture();
        Assume.assumeTrue(arch.getSupportedVectorPermuteLength(StampFactory.forInteger(Byte.SIZE), 16) == 16);
        byte[] a = new byte[16];
        byte[] b = new byte[16];
        for (int i = 0; i < 16; i++) {
            a[i] = (byte) i;
            b[i] = (byte) (16 + i);
        }
        for (String method : new String[]{"forward", "reverse", "wrongSource", "wrongLane"}) {
            test(method, a, b, (ArgSupplier) () -> new byte[16]);
            if (method.startsWith("wrong")) {
                // A single-input rotation can still use a SliceOp; the two inputs need a blend.
                checkLIRforAll(method, AMD64VectorContiguousShuffleTest::isBlend, 1);
            } else {
                checkLIRforAll(method, op -> op instanceof SliceOp, 1);
                checkLIRforAll(method, AMD64VectorContiguousShuffleTest::isBlend, 0);
            }
        }
    }

    private static boolean isBlend(LIRInstruction op) {
        return op instanceof VexBlendOp || op instanceof EvexBlendOp;
    }
}
