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
package micro.benchmarks;

import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/**
 * An array access guarded by a dominating comparison against a bound derived from the same array's
 * length, the shape of {@code String.charAt(i)} where {@code i} is already known to be below
 * {@code value.length >> coder}. Conditional elimination can drop the bounds check
 * {@code i |<| value.length} of the access, because the dominating guard {@code i < bound} and the
 * structural fact {@code bound <= length} (from {@code >>}, {@code >>>} or {@code &}) together imply
 * it.
 *
 * <p>The shift amount and mask are read from fields and the arrays are sized at run time, so the
 * compiler cannot fold the bound numerically; it must use the structural implication. A counted
 * {@code for} loop over the whole array would instead let induction-variable range analysis remove
 * the check on its own, which is why the loop methods read the indexes from an array and the other
 * methods access one guarded element per invocation, walking the index with a stride that defeats
 * that analysis. Without the implication the second
 * bounds check and its exception branch stay in the body; with it the access is a plain indexed load.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class StructuralImplicationBenchmark extends BenchmarkBase {

    @Param({"4096"}) int length;

    private byte[] bytes;
    private int[] ints;
    private int[] indices;
    private int coder;
    private int mask;
    private int cursor;

    @Setup
    public void setup() {
        bytes = new byte[length];
        ints = new int[length];
        indices = new int[1024];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) i;
            ints[i] = i;
        }
        // Indexes in [0, length/2), visited in a stride the compiler cannot bound.
        int h = 1;
        for (int i = 0; i < indices.length; i++) {
            h = h * 1103515245 + 12345;
            indices[i] = (h >>> 1) % (length / 2);
        }
        coder = 1;          // opaque shift amount
        mask = length - 1;  // opaque mask, never larger than length
    }

    private int nextIndex() {
        int c = cursor;
        cursor = (c + 1) & 1023;
        return indices[c];
    }

    /** Guard {@code i < value.length >> coder}; the inner {@code value[i]} check should fold. */
    @Benchmark
    public int shiftRightGuard() {
        byte[] value = bytes;
        int i = nextIndex();
        int bound = value.length >> coder;
        if (i >= 0 && i < bound) {
            return value[i];
        }
        return -1;
    }

    /** Guard {@code i < value.length >>> coder}. */
    @Benchmark
    public int unsignedShiftRightGuard() {
        byte[] value = bytes;
        int i = nextIndex();
        int bound = value.length >>> coder;
        if (i >= 0 && i < bound) {
            return value[i];
        }
        return -1;
    }

    /** Guard {@code i < (array.length & mask)}. */
    @Benchmark
    public int andMaskGuard() {
        int[] a = ints;
        int i = nextIndex();
        int bound = a.length & mask;
        if (i >= 0 && i < bound) {
            return a[i];
        }
        return -1;
    }

    /**
     * Sums {@code value[j]} for indexes {@code j} read from an array, each access guarded by
     * {@code j < value.length >> coder}, so the bounds check that the guard implies is saved on
     * every iteration.
     */
    @Benchmark
    public int shiftRightGuardLoop() {
        byte[] value = bytes;
        int bound = value.length >> coder;
        int[] idx = indices;
        int sum = 0;
        for (int k = 0; k < idx.length; k++) {
            int j = idx[k];
            if (j >= 0 && j < bound) {
                sum += value[j];
            }
        }
        return sum;
    }

    /** Like {@link #shiftRightGuardLoop}, with the guard {@code j < (a.length & mask)}. */
    @Benchmark
    public int andMaskGuardLoop() {
        int[] a = ints;
        int bound = a.length & mask;
        int[] idx = indices;
        int sum = 0;
        for (int k = 0; k < idx.length; k++) {
            int j = idx[k];
            if (j >= 0 && j < bound) {
                sum += a[j];
            }
        }
        return sum;
    }
}
