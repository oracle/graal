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
 * Array and reference accesses whose address is {@code base + (extend(index) << shift) + header}.
 * In Native Image, where derived references are not allowed, that address has no AArch64 addressing
 * mode, so an access could materialize the array header offset in a register before the load or
 * store. The access can instead add the scaled index to the base in a scratch register and keep the
 * header as the displacement. A non-null compressed reference loaded from an array is decoded by one
 * add with an extended (zero-extended) register operand.
 *
 * <p>Every index here is one the compiler cannot strength-reduce into a pointer increment: it comes
 * from another array, a running hash or a non-unit stride, so the element address is recomputed from
 * the base on each iteration. The reference loops additionally read a field through each loaded
 * {@code Object[]} element, so every element load is followed by a compressed-reference decode.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class AArch64AddressModeBenchmark extends BenchmarkBase {

    @Param({"1024", "65536"}) int length;

    private int[] indices;
    private int[] intSrc;
    private int[] intDst;
    private long[] longSrc;
    private long[] longDst;
    private Node[] nodes;

    static final class Node {
        int value;

        Node(int value) {
            this.value = value;
        }
    }

    @Setup
    public void setup() {
        indices = new int[length];
        intSrc = new int[length];
        intDst = new int[length];
        longSrc = new long[length];
        longDst = new long[length];
        nodes = new Node[length];
        // A permutation-like index order the compiler cannot see through, so the element address is
        // never a pointer the loop can bump by a constant stride.
        int h = 1;
        for (int i = 0; i < length; i++) {
            h = h * 1103515245 + 12345;
            indices[i] = (h >>> 1) % length;
            intSrc[i] = i;
            longSrc[i] = i;
            nodes[i] = new Node(i);
        }
    }

    /** Gather-scatter of {@code int[]} elements at indexes read from another array. */
    @Benchmark
    public int[] intGatherScatter() {
        int[] idx = indices;
        int[] s = intSrc;
        int[] d = intDst;
        for (int i = 0; i < idx.length; i++) {
            int j = idx[i];
            d[j] = s[j] + i;
        }
        return d;
    }

    /** Gather-scatter of {@code long[]} elements, a shift-of-3 scaled index. */
    @Benchmark
    public long[] longGatherScatter() {
        int[] idx = indices;
        long[] s = longSrc;
        long[] d = longDst;
        for (int i = 0; i < idx.length; i++) {
            int j = idx[i];
            d[j] = s[j] + i;
        }
        return d;
    }

    /** Read {@code int[]} elements at a running hash index; a plain load with a computed index. */
    @Benchmark
    public int intHashLoad() {
        int[] s = intSrc;
        int n = s.length;
        int h = 0;
        int k = 1;
        for (int i = 0; i < n; i++) {
            k = k * 1103515245 + 12345;
            h += s[(k >>> 1) % n];
        }
        return h;
    }

    /** Sum a field read through each {@code Object[]} element: load reference, decode, read field. */
    @Benchmark
    public int referenceFieldSum() {
        Node[] ns = nodes;
        int sum = 0;
        for (int i = 0; i < ns.length; i++) {
            sum += ns[i].value;
        }
        return sum;
    }

    /** Field read through references chased at a non-unit stride, so each load needs a decode. */
    @Benchmark
    public int referenceStridedFieldSum() {
        Node[] ns = nodes;
        int n = ns.length;
        int sum = 0;
        for (int i = 0; i < n; i++) {
            sum += ns[(i * 7) % n].value;
        }
        return sum;
    }
}
