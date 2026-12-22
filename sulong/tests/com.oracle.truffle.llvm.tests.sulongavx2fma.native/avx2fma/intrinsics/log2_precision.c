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

#include <math.h>
#include "printbits.h"

/*
 * Precision of llvm.log2 at 256-bit width, via __builtin_elementwise_log2, which clang lowers to
 * llvm.log2.v4f64 / llvm.log2.v8f32 with default flags. (A plain log2() call does not reach this
 * path: clang emits a libm call for it unless -fno-math-errno is in effect, and Sulong resolves
 * that symbol to the native libm.) This is part of the numerical fixes in this change rather than
 * an AVX intrinsic as such; it lives in this suite because that is where those fixes are tested
 * and because Ceres' Jet.Log2 finite-difference check is what surfaced the problem.
 *
 * The results are deliberately NOT printed as raw bits. Sulong computes log2 from Math.log1p and
 * a double-double 1/log(2), landing within ~1.2 ulp of the correctly-rounded value, while the
 * host libm is correctly rounded; the two therefore disagree in the last bit for some inputs by
 * design, and a bit-for-bit comparison would fail on a correct implementation. What is printed is
 * robust to a last-bit difference but not to a real error:
 *
 *   - exactness on powers of two, which must hold in both runs;
 *   - near x == 1, the ratio of log2(x) to its linearisation (x-1)*log2(e), rounded to six
 *     digits. This is the case that regressed: reducing the mantissa to [0.5, 1) made log2 of
 *     values just above 1 cancel catastrophically (log2(nextUp(1.0)) came out
 *     3.3306690738754696e-16 against the correct 3.2034265038149171e-16, ~4% high). A 4% error
 *     moves the sixth digit; a 1 ulp difference does not;
 *   - elsewhere, the result scaled by 1e9 and rounded, pinning ~9 significant digits.
 */

typedef double f64x4 __attribute__((vector_size(32)));
typedef float f32x8 __attribute__((vector_size(32)));

/* 2^0, 2^10, 2^-20, 2^60 */
static volatile f64x4 pow2_d = { 1.0, 1024.0, 0x1p-20, 0x1p60 };
static volatile f32x8 pow2_f = { 1.0f, 2.0f, 0x1p-20f, 0x1p30f, 0.5f, 256.0f, 0x1p-10f, 8.0f };
static const int pow2_d_exp[4] = { 0, 10, -20, 60 };
static const int pow2_f_exp[8] = { 0, 1, -20, 30, -1, 8, -10, 3 };

/* the cancellation region: the first three doubles above 1.0, plus one below */
static volatile f64x4 near1_d = { 1.0000000000000002, 1.0000000000000004, 1.0000000000000007, 0.9999999999999999 };

static volatile f64x4 general_d = { 100.0, 3.0, 0.1, 1e300 };
static volatile f32x8 general_f = { 100.0f, 3.0f, 0.1f, 1e30f, 7.5f, 1023.9f, 1e-30f, 0.3333333f };

/* special values: +0, negative, +Inf, NaN */
static volatile f64x4 special_d;

int main() {
    f64x4 rd = __builtin_elementwise_log2(pow2_d);
    for (int i = 0; i < 4; i++) {
        pb("log2_pow2_f64_exact", rd[i] == (double) pow2_d_exp[i]);
    }

    f32x8 rf = __builtin_elementwise_log2(pow2_f);
    for (int i = 0; i < 8; i++) {
        pb("log2_pow2_f32_exact", rf[i] == (float) pow2_f_exp[i]);
    }

    f64x4 rn = __builtin_elementwise_log2(near1_d);
    for (int i = 0; i < 4; i++) {
        double x = near1_d[i];
        pi("log2_near1_ratio_e6", llround(rn[i] / ((x - 1.0) * M_LOG2E) * 1e6));
    }

    f64x4 rg = __builtin_elementwise_log2(general_d);
    for (int i = 0; i < 4; i++) {
        pi("log2_f64_scaled_e9", llround(rg[i] * 1e9));
    }

    f32x8 rgf = __builtin_elementwise_log2(general_f);
    for (int i = 0; i < 8; i++) {
        /* floats carry ~24 bits, so 1e4 is the right scale for a last-bit-robust comparison */
        pi("log2_f32_scaled_e4", llround((double) rgf[i] * 1e4));
    }

    special_d[0] = 0.0;
    special_d[1] = -1.0;
    special_d[2] = __builtin_inf();
    special_d[3] = __builtin_nan("");
    f64x4 rs = __builtin_elementwise_log2(special_d);
    pb("log2_zero_is_neginf", isinf(rs[0]) && signbit(rs[0]));
    pb("log2_negative_is_nan", isnan(rs[1]));
    pb("log2_inf_is_inf", isinf(rs[2]) && !signbit(rs[2]));
    pb("log2_nan_is_nan", isnan(rs[3]));

    return 0;
}
