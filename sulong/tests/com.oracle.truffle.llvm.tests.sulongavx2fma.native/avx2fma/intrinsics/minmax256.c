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

/*
 * 256-bit floating-point max/min: _mm256_max_pd / _mm256_min_pd and _mm256_max_ps /
 * _mm256_min_ps. Every result lane is printed as its raw bit pattern, so the expected values come
 * from the native reference run rather than from constants in the test.
 *
 * NaN and +/-0 lanes are deliberately avoided: Sulong's emulation follows Java Math.max/min
 * semantics there, which differ from the x86 second-operand rule.
 *
 * The inputs are volatile so that the intrinsics are actually executed rather than constant-folded
 * at compile time, which would make the comparison vacuous.
 */

static volatile double ad[4] = { -0.5, 3.5, -2.0, 1.0 };
static volatile double bd[4] = { -0.75, 4.0, -1.0, 0.5 };
static volatile float af[8] = { -1.0f, 2.0f, -3.0f, 4.0f, -5.0f, 6.0f, -7.0f, 8.0f };
static volatile float bf[8] = { -1.5f, 2.5f, -3.5f, 3.5f, -5.5f, 6.5f, -6.5f, 7.5f };

int main() {
    __m256d a = _mm256_set_pd(ad[3], ad[2], ad[1], ad[0]);
    __m256d b = _mm256_set_pd(bd[3], bd[2], bd[1], bd[0]);

    double out[4];
    _mm256_storeu_pd(out, _mm256_max_pd(a, b));
    pdv("max_pd", out, 4);
    _mm256_storeu_pd(out, _mm256_min_pd(a, b));
    pdv("min_pd", out, 4);

    __m256 c = _mm256_set_ps(af[7], af[6], af[5], af[4], af[3], af[2], af[1], af[0]);
    __m256 d = _mm256_set_ps(bf[7], bf[6], bf[5], bf[4], bf[3], bf[2], bf[1], bf[0]);

    float outf[8];
    _mm256_storeu_ps(outf, _mm256_max_ps(c, d));
    pfv("max_ps", outf, 8);
    _mm256_storeu_ps(outf, _mm256_min_ps(c, d));
    pfv("min_ps", outf, 8);

    return 0;
}
