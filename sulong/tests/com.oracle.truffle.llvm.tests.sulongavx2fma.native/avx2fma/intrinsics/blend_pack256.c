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
 * Variable blends and the unsigned saturating pack:
 * llvm.x86.sse41.{blendvps,blendvpd,pblendvb,packusdw} and
 * llvm.x86.{avx.blendv.ps.256,avx.blendv.pd.256,avx2.pblendvb,avx2.packusdw}.
 *
 * A blend selects by the sign bit of each mask lane only, so the masks contain negative zeros and
 * values that differ from an all-ones or all-zeros mask in every other bit. The 256-bit pack works
 * on each 128-bit lane separately.
 */
static volatile int32_t a32[8] = { 1, 65535, 65536, -1, 2147483647, -2147483647 - 1, 0, 300 };
static volatile int32_t b32[8] = { -2, 2, 40000, 70000, 32768, 65534, -65536, 5 };
static volatile float mask_ps[8] = { -0.0f, 0.0f, -1.5f, 1.5f, 3.0f, -3.0f, 0x1p-149f, -0x1p-149f };
static volatile double mask_pd[4] = { -0.0, 1.0, 0.0, -0x1p-1074 };
static volatile uint8_t mask_epi8[32] = { 0x80, 0x7f, 0xff, 0x00, 0x01, 0xfe, 0x40, 0x81, 0x00, 0x00, 0xc0, 0x3f, 0x80, 0x80, 0x7e, 0x02,
                                          0x7f, 0x80, 0x00, 0xff, 0xfe, 0x01, 0x81, 0x40, 0x90, 0x10, 0x3f, 0xc0, 0x08, 0x88, 0x02, 0x7e };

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

static __m256i load_epi32(const volatile int32_t *src) {
    int32_t tmp[8];
    for (int i = 0; i < 8; i++) {
        tmp[i] = src[i];
    }
    return _mm256_loadu_si256((const __m256i *) tmp);
}

static __m256i load_epi8(const volatile uint8_t *src) {
    uint8_t tmp[32];
    for (int i = 0; i < 32; i++) {
        tmp[i] = src[i];
    }
    return _mm256_loadu_si256((const __m256i *) tmp);
}

static void print_128(const char *label, __m128i v) {
    float out[4];
    _mm_storeu_ps(out, _mm_castsi128_ps(v));
    pfv(label, out, 4);
}

static void print_256(const char *label, __m256i v) {
    float out[8];
    _mm256_storeu_ps(out, _mm256_castsi256_ps(v));
    pfv(label, out, 8);
}

int main() {
    __m256i a = load_epi32(a32);
    __m256i b = load_epi32(b32);
    __m256i m = load_epi8(mask_epi8);
    __m128i alow = _mm256_castsi256_si128(a);
    __m128i blow = _mm256_castsi256_si128(b);

    print_128("blendv_ps", _mm_castps_si128(_mm_blendv_ps(_mm_castsi128_ps(alow), _mm_castsi128_ps(blow), load4f(mask_ps))));
    print_128("blendv_pd", _mm_castpd_si128(_mm_blendv_pd(_mm_castsi128_pd(alow), _mm_castsi128_pd(blow), load2d(mask_pd))));
    print_128("blendv_epi8", _mm_blendv_epi8(alow, blow, _mm256_castsi256_si128(m)));
    print_128("packus_epi32", _mm_packus_epi32(alow, blow));

    print_256("blendv_ps_256", _mm256_castps_si256(_mm256_blendv_ps(_mm256_castsi256_ps(a), _mm256_castsi256_ps(b), load8f(mask_ps))));
    print_256("blendv_pd_256", _mm256_castpd_si256(_mm256_blendv_pd(_mm256_castsi256_pd(a), _mm256_castsi256_pd(b), load4d(mask_pd))));
    print_256("blendv_epi8_256", _mm256_blendv_epi8(a, b, m));
    print_256("packus_epi32_256", _mm256_packus_epi32(a, b));

    return 0;
}
