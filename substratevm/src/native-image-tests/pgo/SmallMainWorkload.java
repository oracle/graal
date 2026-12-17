/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package pgocounts;

/**
 * A main method small enough that Native Image inlines it into its caller. That caller is code of
 * Native Image itself, not of this test or of JUnit: {@code com.oracle.svm.core.JavaMainWrapper},
 * the entry point of every image, which sets up the isolate and the main thread and then calls
 * the main method of the image through a method handle. A {@code --pgo-instrument} image must still
 * count the branches and calls of main. The program counts them itself and prints the counts as
 * {@code count <name> <value>} lines; the {@code pgo profile counts} gate task checks that the
 * profile holds exactly these counts. The task builds the image with {@link #work} and
 * {@link #report} never inlined, so that main stays small and the entries of {@link #work} are
 * counted as the entries of a compilation root.
 */
public final class SmallMainWorkload {
    static final int TRIPS = 1000;

    static int thenRuns;
    static int elseRuns;
    static int workCalls;

    /**
     * The callee of the call in main. It is a separate method on purpose: the gate task checks the
     * entries of a method that main calls, and never inlines it.
     */
    static int work(int value) {
        workCalls++;
        return Integer.toString(value).length();
    }

    /**
     * Prints the counts. It is a separate method on purpose: the gate task never inlines it, so
     * that main stays small enough for Native Image to inline main itself.
     */
    static void report(int total) {
        System.out.println("count loopTrips " + TRIPS);
        System.out.println("count thenRuns " + thenRuns);
        System.out.println("count elseRuns " + elseRuns);
        System.out.println("count workCalls " + workCalls);
        System.out.println("checksum " + total);
    }

    public static void main(String[] args) {
        int total = 0;
        for (int i = 0; i < TRIPS; i++) {
            if (i % 4 == 0) {
                thenRuns++;
                total += work(i);
            } else {
                elseRuns++;
            }
        }
        report(total);
    }
}
