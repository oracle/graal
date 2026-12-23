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
 * Two families of 256-bit floating-point min/max with different NaN/zero contracts:
 *
 *   __builtin_elementwise_min/max  -> llvm.minnum/maxnum : return the non-NaN operand when one
 *       is NaN. Printed as bits only for distinct finite lanes and NaN-vs-number lanes. The +-0
 *       and NaN-vs-NaN sign choices differ between Sulong's Java-based emulation and the x86
 *       second-operand rule, so those lanes are deliberately not exercised here.
 *
 *   __builtin_elementwise_minimum/maximum -> llvm.minimum/maximum : IEEE-754-2019, propagate NaN
 *       and order -0.0 < +0.0. Java's Math.min/max match these exactly, so the signed-zero edges
 *       are printed as bits. The NaN lanes are printed as isnan predicates rather than bits,
 *       because which operand's NaN payload is propagated is not pinned down by either contract.
 */

typedef float f32x8 __attribute__((vector_size(32)));
typedef double f64x4 __attribute__((vector_size(32)));

static volatile f32x8 af = { 1.0f, -2.0f, 3.5f, -0.5f, 5.0f, -6.0f, 7.0f, -8.0f };
static volatile f32x8 bf = { 0.5f, -1.0f, 4.0f, -0.75f, 4.0f, -7.0f, 8.0f, -9.0f };
static volatile f64x4 ad = { 1.0, -2.0, 3.5, -0.5 };
static volatile f64x4 bd = { 0.5, -1.0, 4.0, -0.75 };

/* NaN-vs-number lanes for the maxnum/minnum contract. */
static volatile f32x8 nan_a = { NAN, 2.0f, NAN, -3.0f, NAN, 6.0f, NAN, -8.0f };
static volatile f32x8 nan_b = { 3.0f, NAN, -4.0f, NAN, 5.0f, NAN, -8.0f, NAN };

/* Signed-zero and NaN lanes for the IEEE minimum/maximum contract. */
static volatile f32x8 z_a = { -0.0f, 0.0f, NAN, 1.0f, -0.0f, 0.0f, 2.0f, NAN };
static volatile f32x8 z_b = { 0.0f, -0.0f, 1.0f, NAN, 0.0f, -0.0f, NAN, 2.0f };

static void print_f32x8(const char *label, f32x8 v) {
    float tmp[8];
    for (int i = 0; i < 8; i++) {
        tmp[i] = v[i];
    }
    pfv(label, tmp, 8);
}

static void print_f64x4(const char *label, f64x4 v) {
    double tmp[4];
    for (int i = 0; i < 4; i++) {
        tmp[i] = v[i];
    }
    pdv(label, tmp, 4);
}

int main() {
    print_f32x8("maxnum_f32", __builtin_elementwise_max(af, bf));
    print_f32x8("minnum_f32", __builtin_elementwise_min(af, bf));
    print_f64x4("maxnum_f64", __builtin_elementwise_max(ad, bd));
    print_f64x4("minnum_f64", __builtin_elementwise_min(ad, bd));

    /* maxnum/minnum drop the NaN and return the numeric operand. */
    print_f32x8("maxnum_nan", __builtin_elementwise_max(nan_a, nan_b));
    print_f32x8("minnum_nan", __builtin_elementwise_min(nan_a, nan_b));

#if __has_builtin(__builtin_elementwise_maximum) && __has_builtin(__builtin_elementwise_minimum)
    /* IEEE maximum: +0.0 > -0.0, and NaN propagates. */
    f32x8 mx = __builtin_elementwise_maximum(z_a, z_b);
    pf("ieee_max_lane0", mx[0]); /* maximum(-0, +0) -> +0 */
    pf("ieee_max_lane1", mx[1]); /* maximum(+0, -0) -> +0 */
    pf("ieee_max_lane4", mx[4]);
    pf("ieee_max_lane5", mx[5]);
    pb("ieee_max_lane2_nan", isnan(mx[2]));
    pb("ieee_max_lane3_nan", isnan(mx[3]));
    pb("ieee_max_lane6_nan", isnan(mx[6]));
    pb("ieee_max_lane7_nan", isnan(mx[7]));

    /* IEEE minimum: -0.0 < +0.0, and NaN propagates. */
    f32x8 mn = __builtin_elementwise_minimum(z_a, z_b);
    pf("ieee_min_lane0", mn[0]); /* minimum(-0, +0) -> -0 */
    pf("ieee_min_lane1", mn[1]); /* minimum(+0, -0) -> -0 */
    pf("ieee_min_lane4", mn[4]);
    pf("ieee_min_lane5", mn[5]);
    pb("ieee_min_lane2_nan", isnan(mn[2]));
    pb("ieee_min_lane3_nan", isnan(mn[3]));
    pb("ieee_min_lane6_nan", isnan(mn[6]));
    pb("ieee_min_lane7_nan", isnan(mn[7]));
#endif

    return 0;
}
