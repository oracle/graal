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

#include <immintrin.h>
#include <math.h>
#include "printbits.h"

/*
 * rsqrt is the one intrinsic here whose finite results legitimately differ between the two runs:
 * on hardware VRSQRTPS is a 12-bit approximation (|rel err| <= 1.5 * 2^-12) while Sulong computes
 * the exact 1/sqrt. So the finite lanes print a tolerance *verdict* rather than the lane value --
 * printing the bits would make the native reference diverge from Sulong by design.
 *
 * The special cases are exact per the RSQRTPS table in the Intel SDM, so those are printed as
 * bits: +0 -> +Inf, -0 -> -Inf, +Inf -> +0, any negative operand (including -Inf) -> the
 * indefinite QNaN whose sign bit is set, NaN -> that NaN, and a subnormal operand is treated as
 * a signed zero (so a positive subnormal gives +Inf, not a large finite value).
 *
 * The inputs are volatile so that the intrinsic is actually executed rather than constant-folded
 * at compile time, which would make the comparison vacuous.
 */
#define RSQRT_TOL 0x1.8p-12f

static volatile float in128[4] = {0.25f, 1.0f, 4.0f, 16.0f};
static volatile float in256[8] = {0.0625f, 0.25f, 1.0f, 2.25f, 4.0f, 9.0f, 16.0f, 64.0f};

/* +0, -0, +FLT_TRUE_MIN, -FLT_TRUE_MIN, +Inf, -Inf, NaN, -1 */
static volatile float special[8];

static int within_tol(float actual, float expected) {
    float err = (actual - expected) / expected;
    return err <= RSQRT_TOL && err >= -RSQRT_TOL;
}

int main() {
    float out[8];

    __m128 a = _mm_set_ps(in128[3], in128[2], in128[1], in128[0]);
    _mm_storeu_ps(out, _mm_rsqrt_ps(a));
    pb("m128_lane0_tol", within_tol(out[0], 2.0f));    /* 1/sqrt(0.25) */
    pb("m128_lane1_tol", within_tol(out[1], 1.0f));
    pb("m128_lane2_tol", within_tol(out[2], 0.5f));
    pb("m128_lane3_tol", within_tol(out[3], 0.25f));

    __m256 b = _mm256_set_ps(in256[7], in256[6], in256[5], in256[4],
                             in256[3], in256[2], in256[1], in256[0]);
    _mm256_storeu_ps(out, _mm256_rsqrt_ps(b));
    pb("m256_lane0_tol", within_tol(out[0], 4.0f));
    pb("m256_lane1_tol", within_tol(out[1], 2.0f));
    pb("m256_lane2_tol", within_tol(out[2], 1.0f));
    pb("m256_lane3_tol", within_tol(out[3], 1.0f / 1.5f));
    pb("m256_lane4_tol", within_tol(out[4], 0.5f));
    pb("m256_lane5_tol", within_tol(out[5], 1.0f / 3.0f));
    pb("m256_lane6_tol", within_tol(out[6], 0.25f));
    pb("m256_lane7_tol", within_tol(out[7], 0.125f));

    special[0] = 0.0f;
    special[1] = -0.0f;
    special[2] = 0x1p-149f;  /* FLT_TRUE_MIN, subnormal */
    special[3] = -0x1p-149f;
    special[4] = __builtin_inff();
    special[5] = -__builtin_inff();
    special[6] = __builtin_nanf("");
    special[7] = -1.0f;

    __m256 s = _mm256_set_ps(special[7], special[6], special[5], special[4],
                             special[3], special[2], special[1], special[0]);
    _mm256_storeu_ps(out, _mm256_rsqrt_ps(s));
    pfv("special", out, 8);
    /* the same expectations as predicates, so the intent stays readable in a diff */
    pb("rsqrt_pos_zero_is_posinf", isinf(out[0]) && !signbit(out[0]));
    pb("rsqrt_neg_zero_is_neginf", isinf(out[1]) && signbit(out[1]));
    pb("rsqrt_pos_subnormal_is_posinf", isinf(out[2]) && !signbit(out[2]));
    pb("rsqrt_neg_subnormal_is_neginf", isinf(out[3]) && signbit(out[3]));
    pb("rsqrt_posinf_is_pos_zero", out[4] == 0.0f && !signbit(out[4]));
    pb("rsqrt_neginf_is_nan", isnan(out[5]));
    pb("rsqrt_nan_is_nan", isnan(out[6]));
    pb("rsqrt_negative_is_nan", isnan(out[7]));

    return 0;
}
