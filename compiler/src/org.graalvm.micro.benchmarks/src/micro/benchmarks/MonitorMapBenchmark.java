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

/**
 * Locking objects that have no monitor slot. In Native Image, an object whose type has no monitor
 * slot, such as an array, finds its monitor in a map keyed by the object. Each thread locks only its
 * own objects, so no thread waits for another thread's monitor; any waiting comes from the map. Run
 * with several thread counts ({@code -t}) to see how the map scales. {@link #lockOwnObjectWithSlot}
 * locks an object whose type has a monitor slot, for comparison, and {@link #lockSharedArray} has
 * all threads lock one array.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class MonitorMapBenchmark extends BenchmarkBase {

    /** A type that is locked below, so the image gives it a monitor slot. */
    static final class Lock {
    }

    /** State shared by all threads. */
    @State(Scope.Benchmark)
    public static class Shared {
        final byte[] array = new byte[1];
        int count;
    }

    private final byte[] array = new byte[1];
    private final Lock withSlot = new Lock();
    private int count;

    /** Locks this thread's array, whose monitor is in the map. */
    @Benchmark
    public int lockOwnArray() {
        synchronized (array) {
            return ++count;
        }
    }

    /** Locks this thread's object of a type with a monitor slot. */
    @Benchmark
    public int lockOwnObjectWithSlot() {
        synchronized (withSlot) {
            return ++count;
        }
    }

    /** All threads lock the same array, so they also wait for each other's monitor. */
    @Benchmark
    public int lockSharedArray(Shared shared) {
        synchronized (shared.array) {
            return ++shared.count;
        }
    }
}
