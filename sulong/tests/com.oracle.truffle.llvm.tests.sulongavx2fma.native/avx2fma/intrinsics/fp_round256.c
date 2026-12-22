/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without modification, are
 * permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this list of
 * conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice, this list of
 * conditions and the following disclaimer in the documentation and/or other materials provided
 * with the distribution.
 *
 * 3. Neither the name of the copyright holder nor the names of its contributors may be used to
 * endorse or promote products derived from this software without specific prior written
 * permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS
 * OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF
 * MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE
 * COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE
 * GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED
 * AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED
 * OF THE POSSIBILITY OF SUCH DAMAGE.
 */
#include <string.h>

#include "printbits.h"

/*
 * Generic rounding intrinsics at 256-bit width. The __builtin_elementwise_* forms lower to
 * llvm.{ceil,floor,trunc,rint,nearbyint,round,roundeven}.v8f32 / .v4f64 at every -O level.
 *
 * Every lane of every result is printed as a raw bit pattern, so the expected values come from
 * the native reference run rather than from constants in the test.
 *
 * The halfway inputs (x.5) pin the distinct rounding rules against each other:
 *   - round     : half away from zero  (round(2.5) is 3, round(-2.5) is -3)
 *   - roundeven : half to even         (roundeven(2.5) is 2, roundeven(-8.5) is -8)
 *   - rint/nearbyint : honor rounding mode; default is round-to-nearest-even
 * This locks the llvm.round correctness fix (Math.round was round-half-up, giving -2 for -2.5).
 */

typedef float f32x8 __attribute__((vector_size(32)));
typedef double f64x4 __attribute__((vector_size(32)));

static volatile f32x8 in_f = { 2.5f, -2.5f, 0.5f, -0.5f, 2.3f, -2.7f, 7.5f, -8.5f };
static volatile f64x4 in_d = { 2.5, -2.5, 3.5, -0.5 };

/** All eight float lanes of a result vector, in lane order. */
static void pf32x8(const char *label, f32x8 v) {
    float a[8];
    memcpy(a, &v, sizeof(a));
    pfv(label, a, 8);
}

/** All four double lanes of a result vector, in lane order. */
static void pf64x4(const char *label, f64x4 v) {
    double a[4];
    memcpy(a, &v, sizeof(a));
    pdv(label, a, 4);
}

int main() {
    f32x8 f = in_f;
    f64x4 d = in_d;

    f32x8 rf;
    f64x4 rd;

    rf = __builtin_elementwise_ceil(f);
    pf32x8("ceil_f32", rf);
    rd = __builtin_elementwise_ceil(d);
    pf64x4("ceil_f64", rd);

    rf = __builtin_elementwise_floor(f);
    pf32x8("floor_f32", rf);
    rd = __builtin_elementwise_floor(d);
    pf64x4("floor_f64", rd);

    rf = __builtin_elementwise_trunc(f);
    pf32x8("trunc_f32", rf);
    rd = __builtin_elementwise_trunc(d);
    pf64x4("trunc_f64", rd);

    rf = __builtin_elementwise_round(f);
    pf32x8("round_f32", rf);
    rd = __builtin_elementwise_round(d);
    pf64x4("round_f64", rd);

    rf = __builtin_elementwise_roundeven(f);
    pf32x8("roundeven_f32", rf);
    rd = __builtin_elementwise_roundeven(d);
    pf64x4("roundeven_f64", rd);

    rf = __builtin_elementwise_rint(f);
    pf32x8("rint_f32", rf);
    rd = __builtin_elementwise_rint(d);
    pf64x4("rint_f64", rd);

    rf = __builtin_elementwise_nearbyint(f);
    pf32x8("nearbyint_f32", rf);
    rd = __builtin_elementwise_nearbyint(d);
    pf64x4("nearbyint_f64", rd);

    return 0;
}
