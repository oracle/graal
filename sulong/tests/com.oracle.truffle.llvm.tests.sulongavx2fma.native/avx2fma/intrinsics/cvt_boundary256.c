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
#include <stdint.h>
#include "printbits.h"

/*
 * Packed float/double -> i32 conversion at the edges of the i32 range:
 * llvm.x86.{sse2,avx}.cvt{,t}{pd,ps}2dq, and double -> float conversion: llvm.x86.sse2.cvtpd2ps and
 * llvm.x86.avx.cvt.pd2.ps.256.
 *
 * The hardware rounds first and only then decides whether the result fits, returning the
 * "integer indefinite" value 0x80000000 when it does not. Checking the operand instead of the
 * rounded value let 2147483647.5 through -- it rounds to 2^31, which is out of range, so the
 * hardware gives 0x80000000 while a Java (int) cast saturates to 0x7fffffff. That input is the
 * first one below.
 *
 * Also covered: the nearest-even tie direction, the exactly-representable -2^31 (a valid result,
 * not indefinite), NaN and both infinities, and the truncating cvtt* forms.
 *
 * The narrowing conversion rounds to nearest even as well. Its inputs are a tie, a value that
 * overflows to infinity, one that becomes subnormal and one that underflows to a negative zero.
 */

/* 2147483647.5 rounds to 2^31 -> indefinite; .4 stays in range; -2147483648.5 ties to -2^31 */
static volatile double edge_d[4] = { 2147483647.5, 2147483647.4, -2147483648.5, -2147483649.0 };
static volatile double spec_d[4] = { 0.0 / 1.0, 2147483648.0, -2147483648.0, 0.5 };
static volatile double nan_d[4];
static volatile float edge_f[4] = { 2147483648.0f, 2147483520.0f, -2147483648.0f, 1.5f };
static volatile float trunc_f[4] = { 2.9f, -2.9f, 0.9f, -0.9f };
static volatile float wide_f[8] = { 2147483648.0f, -2147483648.0f, 2.5f, -3.5f, 2147483520.0f, -0.0f, 0.9f, 1e30f };
static volatile double narrow_d[4] = { 1.0 + 0x1p-24, 1e300, 0x1.8p-149, -1e-300 };

/*
 * Load four doubles / floats from a volatile array through element-wise volatile reads. Casting
 * the array to (const double *) and loading from that would discard the volatile qualifier, and
 * LLVM would then constant-fold the conversion against the initializer instead of executing it.
 */
static __m256d load4d(const volatile double *src) {
    double tmp[4];
    for (int i = 0; i < 4; i++) {
        tmp[i] = src[i];
    }
    return _mm256_loadu_pd(tmp);
}

static __m128d load2d(const volatile double *src) {
    double tmp[2];
    for (int i = 0; i < 2; i++) {
        tmp[i] = src[i];
    }
    return _mm_loadu_pd(tmp);
}

static __m128 load4f(const volatile float *src) {
    float tmp[4];
    for (int i = 0; i < 4; i++) {
        tmp[i] = src[i];
    }
    return _mm_loadu_ps(tmp);
}

static __m256 load8f(const volatile float *src) {
    float tmp[8];
    for (int i = 0; i < 8; i++) {
        tmp[i] = src[i];
    }
    return _mm256_loadu_ps(tmp);
}

static void print_i32x8(const char *label, __m256i v) {
    int32_t out[8];
    _mm256_storeu_si256((__m256i *) out, v);
    for (int i = 0; i < 8; i++) {
        pi(label, out[i]);
    }
}

static void print_f32x4(const char *label, __m128 v) {
    float out[4];
    _mm_storeu_ps(out, v);
    pfv(label, out, 4);
}

static void print_i32x4(const char *label, __m128i v) {
    int32_t out[4];
    _mm_storeu_si128((__m128i *) out, v);
    for (int i = 0; i < 4; i++) {
        pi(label, out[i]);
    }
}

int main() {
    nan_d[0] = __builtin_nan("");
    nan_d[1] = __builtin_inf();
    nan_d[2] = -__builtin_inf();
    nan_d[3] = 1.5;

    /* 256-bit double -> 4 x i32, round to nearest even */
    print_i32x4("cvt_pd2dq_256_edge", _mm256_cvtpd_epi32(load4d(edge_d)));
    print_i32x4("cvt_pd2dq_256_spec", _mm256_cvtpd_epi32(load4d(spec_d)));
    print_i32x4("cvt_pd2dq_256_nan", _mm256_cvtpd_epi32(load4d(nan_d)));

    /* 256-bit double -> 4 x i32, truncating */
    print_i32x4("cvtt_pd2dq_256_edge", _mm256_cvttpd_epi32(load4d(edge_d)));
    print_i32x4("cvtt_pd2dq_256_nan", _mm256_cvttpd_epi32(load4d(nan_d)));

    /* 128-bit double -> i32 in the low two lanes, upper two zeroed */
    print_i32x4("cvt_pd2dq_128", _mm_cvtpd_epi32(load2d(edge_d)));
    print_i32x4("cvtt_pd2dq_128", _mm_cvttpd_epi32(load2d(edge_d)));

    /* float -> i32 */
    print_i32x4("cvt_ps2dq_128_edge", _mm_cvtps_epi32(load4f(edge_f)));
    print_i32x4("cvtt_ps2dq_128_edge", _mm_cvttps_epi32(load4f(edge_f)));
    print_i32x4("cvt_ps2dq_128_trunc", _mm_cvtps_epi32(load4f(trunc_f)));
    print_i32x4("cvtt_ps2dq_128_trunc", _mm_cvttps_epi32(load4f(trunc_f)));
    print_i32x8("cvt_ps2dq_256", _mm256_cvtps_epi32(load8f(wide_f)));
    print_i32x8("cvtt_ps2dq_256", _mm256_cvttps_epi32(load8f(wide_f)));

    /* double -> float; the 128-bit form zeroes the upper two lanes */
    print_f32x4("cvt_pd2ps_128_tie", _mm_cvtpd_ps(load2d(narrow_d)));
    print_f32x4("cvt_pd2ps_128_small", _mm_cvtpd_ps(load2d(narrow_d + 2)));
    print_f32x4("cvt_pd2ps_256", _mm256_cvtpd_ps(load4d(narrow_d)));
    print_f32x4("cvt_pd2ps_256_nan", _mm256_cvtpd_ps(load4d(nan_d)));

    return 0;
}
