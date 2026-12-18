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
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.Blackhole;

/**
 * Loops that read {@code final} instance fields of the benchmark object while every iteration hands
 * a value to {@link Blackhole#consume}, whose volatile accesses order memory. A final field that the
 * compiler does not trust is loaded again after each of those accesses; a trusted final field is
 * loaded once, before the loop.
 * <p>
 * The fields are written only in the constructor, and the benchmark object reaches the benchmark
 * method as its receiver, so it is fully constructed there. The loop bound and the stride come from
 * system properties so that neither the compiler nor a static analysis can fold them to constants.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class FinalFieldBenchmark extends BenchmarkBase {

    private static final int LENGTH = 1024;

    private final int[] values;
    private final int limit;
    private final int step;

    public FinalFieldBenchmark() {
        values = new int[LENGTH];
        for (int i = 0; i < LENGTH; i++) {
            values[i] = i;
        }
        limit = Integer.getInteger("micro.benchmarks.FinalFieldBenchmark.limit", LENGTH);
        step = Integer.getInteger("micro.benchmarks.FinalFieldBenchmark.step", 1);
    }

    /**
     * Sums the array. The array, the loop bound and the stride are final fields, read on every
     * iteration unless they are trusted.
     */
    @Benchmark
    public int sumAcrossConsume(Blackhole bh) {
        int sum = 0;
        for (int i = 0; i < limit; i += step) {
            sum += values[i];
            bh.consume(sum);
        }
        return sum;
    }

    /**
     * Counts the elements below a threshold. The array is a final field, read on every iteration
     * unless it is trusted.
     */
    @Benchmark
    public int countAcrossConsume(Blackhole bh) {
        int count = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] < limit / 2) {
                count++;
            }
            bh.consume(count);
        }
        return count;
    }
}
