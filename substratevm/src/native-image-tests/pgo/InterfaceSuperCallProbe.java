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
package pgosupercalls;

/**
 * An interface super call, {@code I.super.run2(x)}, in code that {@code --pgo} specializes for the
 * receiver type. The call runs the default method {@code I.run2} whatever the exact type of the
 * receiver is, also when that type overrides it. This is the shape in which a {@code --pgo} build
 * ran the wrong method: trained with mode 0, which passes {@code Leaf} receivers only, the image
 * specialized the super call for {@code Leaf} and, for the second possible type {@code Leaf2},
 * called the override {@code Mid.run2} in place of the default method {@code I.run2}.
 * <p>
 * Usage: {@code InterfaceSuperCallProbe <mode> <calls> <repetitions>}; mode 1 passes both types.
 * The training must be long, as in the gate, so that the loop is a hot root in the stack samples.
 */
public class InterfaceSuperCallProbe {
    interface I {
        default int run2(int x) {
            int acc = 0;
            for (int k = 0; k < 4; k++) {
                acc += step(x + k) * (k + 1);
                if ((acc & 0x10) != 0) {
                    acc ^= step(acc) + k;
                }
            }
            return acc + 1;
        }

        int step(int x);
    }

    static class Mid implements I {
        @Override
        public int run2(int x) {
            int r = I.super.run2(x);
            if ((r & 1) == 0) {
                r = r * 2 + (x & 3);
            } else {
                r = r * 3 - (x & 5);
            }
            return r;
        }

        @Override
        public int step(int x) {
            return x;
        }
    }

    static final class Leaf extends Mid {
        @Override
        public int step(int x) {
            return x + 100;
        }
    }

    static final class Leaf2 extends Mid {
        @Override
        public int step(int x) {
            return x - 100;
        }
    }

    static int go(int i, int mode) {
        Mid m = (mode == 0 || (i & 1) == 0) ? new Leaf() : new Leaf2();
        return m.run2(i);
    }

    static long loop(int n, int mode) {
        long acc = 0;
        for (int i = 0; i < n; i++) {
            acc += go(i, mode);
        }
        return acc;
    }

    public static void main(String[] args) {
        int mode = Integer.parseInt(args[0]);
        int n = Integer.parseInt(args[1]);
        int reps = Integer.parseInt(args[2]);
        long total = 0;
        for (int r = 0; r < reps; r++) {
            total = total * 31 + loop(n, mode);
        }
        System.out.println("RESULT " + total);
    }
}
