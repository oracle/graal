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

#include "printbits.h"

/* exercises llvm.x86.avx.round.pd.256/ps.256 and llvm.x86.sse41.round.ps/pd, including
 * nearest-even halfway behavior, which distinguishes rint from round. With _MM_FROUND_NO_EXC,
 * clang replaces rounding to nearest and truncation by llvm.roundeven and llvm.trunc, so every
 * direction is also used without it, which keeps the x86 intrinsic. Every rounded lane is
 * printed as a raw bit pattern -- which also captures the sign of a zero result -- so the
 * expected values come from the native reference run rather than from constants in the test. */

/* The inputs are volatile so the rounding intrinsics really run instead of being constant
 * folded. */
static volatile double in_d[4] = { 2.3, -2.3, 2.5, -1.5 };
static volatile float in_f[8] = { 3.2f, -3.2f, 7.7f, -7.7f, 1.5f, -1.5f, 0.5f, -0.5f };
static volatile float in_s[4] = { 1.2f, -1.2f, 2.5f, -2.5f };

#define ROUND(direction, mode)                                                                                                                       \
    _mm256_storeu_pd(out, _mm256_round_pd(a, mode));                                                                                                 \
    pdv("x86_round_pd256_" direction, out, 4);                                                                                                       \
    _mm256_storeu_ps(outf, _mm256_round_ps(b, mode));                                                                                                \
    pfv("x86_round_ps256_" direction, outf, 8);                                                                                                      \
    _mm_storeu_pd(out, _mm_round_pd(d, mode));                                                                                                       \
    pdv("x86_round_pd128_" direction, out, 2);                                                                                                       \
    _mm_storeu_ps(outs, _mm_round_ps(c, mode));                                                                                                      \
    pfv("x86_round_ps128_" direction, outs, 4)

int main() {
    __m256d a = _mm256_set_pd(in_d[3], in_d[2], in_d[1], in_d[0]);
    double out[4];

    _mm256_storeu_pd(out, _mm256_round_pd(a, _MM_FROUND_TO_NEAREST_INT | _MM_FROUND_NO_EXC));
    pdv("round_pd256_nearest", out, 4);

    _mm256_storeu_pd(out, _mm256_floor_pd(a));
    pdv("floor_pd256", out, 4);

    _mm256_storeu_pd(out, _mm256_ceil_pd(a));
    pdv("ceil_pd256", out, 4);

    _mm256_storeu_pd(out, _mm256_round_pd(a, _MM_FROUND_TO_ZERO | _MM_FROUND_NO_EXC));
    pdv("round_pd256_tozero", out, 4);

    __m256 b = _mm256_set_ps(in_f[7], in_f[6], in_f[5], in_f[4], in_f[3], in_f[2], in_f[1], in_f[0]);
    float outf[8];

    _mm256_storeu_ps(outf, _mm256_round_ps(b, _MM_FROUND_TO_NEAREST_INT | _MM_FROUND_NO_EXC));
    pfv("round_ps256_nearest", outf, 8);

    __m128 c = _mm_set_ps(in_s[3], in_s[2], in_s[1], in_s[0]);
    float outs[4];
    _mm_storeu_ps(outs, _mm_round_ps(c, _MM_FROUND_TO_NEAREST_INT | _MM_FROUND_NO_EXC));
    pfv("round_ps128_nearest", outs, 4);
    _mm_storeu_ps(outs, _mm_floor_ps(c));
    pfv("floor_ps128", outs, 4);

    __m128d d = _mm_set_pd(in_d[3], in_d[2]);
    ROUND("nearest", _MM_FROUND_TO_NEAREST_INT);
    ROUND("down", _MM_FROUND_TO_NEG_INF);
    ROUND("up", _MM_FROUND_TO_POS_INF);
    ROUND("tozero", _MM_FROUND_TO_ZERO);

    return 0;
}
