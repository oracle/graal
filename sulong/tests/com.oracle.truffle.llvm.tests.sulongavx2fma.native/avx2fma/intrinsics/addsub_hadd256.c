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
 * Alternating subtract/add and horizontal add of float and double vectors:
 * llvm.x86.sse3.{addsub,hadd}.{ps,pd} and llvm.x86.avx.{addsub,hadd}.{ps,pd}.256.
 *
 * All operands and results are distinct, so that a wrong lane shows up in the output. The 256-bit
 * horizontal add works on each 128-bit lane separately.
 */
static volatile float af[8] = { 1.0f, 2.0f, 4.0f, 8.0f, 16.0f, 32.0f, 64.0f, 128.0f };
static volatile float bf[8] = { 0.5f, 0.25f, 0.125f, 0.0625f, 1024.0f, 2048.0f, 4096.0f, 8192.0f };
static volatile double ad[4] = { 1.0, 2.0, 4.0, 8.0 };
static volatile double bd[4] = { 0.5, 0.25, 0.125, 0.0625 };

/*
 * Load through element-wise volatile reads. Casting the volatile arrays to a non-volatile pointer
 * and loading from that would let LLVM fold the operations against the initializers instead of
 * executing them.
 */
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

static __m128d load2d(const volatile double *src) {
    double tmp[2];
    for (int i = 0; i < 2; i++) {
        tmp[i] = src[i];
    }
    return _mm_loadu_pd(tmp);
}

static __m256d load4d(const volatile double *src) {
    double tmp[4];
    for (int i = 0; i < 4; i++) {
        tmp[i] = src[i];
    }
    return _mm256_loadu_pd(tmp);
}

int main() {
    float outf[8];
    double outd[4];

    _mm_storeu_ps(outf, _mm_addsub_ps(load4f(af), load4f(bf)));
    pfv("addsub_ps", outf, 4);
    _mm_storeu_ps(outf, _mm_hadd_ps(load4f(af), load4f(bf)));
    pfv("hadd_ps", outf, 4);
    _mm_storeu_pd(outd, _mm_addsub_pd(load2d(ad), load2d(bd)));
    pdv("addsub_pd", outd, 2);
    _mm_storeu_pd(outd, _mm_hadd_pd(load2d(ad), load2d(bd)));
    pdv("hadd_pd", outd, 2);

    _mm256_storeu_ps(outf, _mm256_addsub_ps(load8f(af), load8f(bf)));
    pfv("addsub_ps_256", outf, 8);
    _mm256_storeu_ps(outf, _mm256_hadd_ps(load8f(af), load8f(bf)));
    pfv("hadd_ps_256", outf, 8);
    _mm256_storeu_pd(outd, _mm256_addsub_pd(load4d(ad), load4d(bd)));
    pdv("addsub_pd_256", outd, 4);
    _mm256_storeu_pd(outd, _mm256_hadd_pd(load4d(ad), load4d(bd)));
    pdv("hadd_pd_256", outd, 4);

    return 0;
}
