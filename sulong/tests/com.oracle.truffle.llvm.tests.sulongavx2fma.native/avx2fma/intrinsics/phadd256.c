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
 * Integer horizontal add, all four widths of llvm.x86.{ssse3,avx2}.phadd.{d,w}.
 *
 * The 256-bit 16-bit-lane form (_mm256_hadd_epi16 -> llvm.x86.avx2.phadd.w, two <16 x i16>
 * operands) used to have no specialization at all -- only <8 x i16> was handled -- so it threw
 * UnsupportedSpecializationException while the same source ran fine natively.
 *
 * The 256-bit forms apply the adjacent-pair reduction independently within each 128-bit lane,
 * drawing the first half of each lane from the first operand and the second half from the
 * second, so a lane-ordering mistake shows up as a permutation of the printed values. Inputs
 * include values whose sums wrap, since the adds are modular at the lane width.
 */

static volatile int16_t a16[16] = {1, 2, 3, 4, 5, 6, 7, 8,
                                   100, 200, 300, 400, 500, 600, 700, 800};
static volatile int16_t b16[16] = {-1, -2, -3, -4, -5, -6, -7, -8,
                                   32767, 1, -32768, -1, 1000, 2000, 3000, 4000};
static volatile int32_t a32[8] = {1, 2, 3, 4, 100000, 200000, 300000, 400000};
static volatile int32_t b32[8] = {-1, -2, -3, -4, 2147483647, 1, -2147483648, -1};

/*
 * Load through element-wise volatile reads. Casting the volatile arrays to (const __m128i *) and
 * loading from that would discard the volatile qualifier, letting LLVM fold the horizontal adds
 * against the initializers instead of executing them.
 */
static __m128i load8x16(const volatile int16_t *src) {
    int16_t tmp[8];
    for (int i = 0; i < 8; i++) {
        tmp[i] = src[i];
    }
    return _mm_loadu_si128((const __m128i *) tmp);
}

static __m256i load16x16(const volatile int16_t *src) {
    int16_t tmp[16];
    for (int i = 0; i < 16; i++) {
        tmp[i] = src[i];
    }
    return _mm256_loadu_si256((const __m256i *) tmp);
}

static __m128i load4x32(const volatile int32_t *src) {
    int32_t tmp[4];
    for (int i = 0; i < 4; i++) {
        tmp[i] = src[i];
    }
    return _mm_loadu_si128((const __m128i *) tmp);
}

static __m256i load8x32(const volatile int32_t *src) {
    int32_t tmp[8];
    for (int i = 0; i < 8; i++) {
        tmp[i] = src[i];
    }
    return _mm256_loadu_si256((const __m256i *) tmp);
}

int main() {
    int16_t o16[16];
    int32_t o32[8];

    /* 128-bit, 16-bit lanes: llvm.x86.ssse3.phadd.w.128 */
    __m128i x16 = load8x16(a16);
    __m128i y16 = load8x16(b16);
    _mm_storeu_si128((__m128i *) o16, _mm_hadd_epi16(x16, y16));
    for (int i = 0; i < 8; i++) {
        pi("hadd_epi16_128", o16[i]);
    }

    /* 256-bit, 16-bit lanes: llvm.x86.avx2.phadd.w -- the case that used to fail */
    __m256i wx16 = load16x16(a16);
    __m256i wy16 = load16x16(b16);
    _mm256_storeu_si256((__m256i *) o16, _mm256_hadd_epi16(wx16, wy16));
    for (int i = 0; i < 16; i++) {
        pi("hadd_epi16_256", o16[i]);
    }

    /* 128-bit, 32-bit lanes: llvm.x86.ssse3.phadd.d.128 */
    __m128i x32 = load4x32(a32);
    __m128i y32 = load4x32(b32);
    _mm_storeu_si128((__m128i *) o32, _mm_hadd_epi32(x32, y32));
    for (int i = 0; i < 4; i++) {
        pi("hadd_epi32_128", o32[i]);
    }

    /* 256-bit, 32-bit lanes: llvm.x86.avx2.phadd.d */
    __m256i wx32 = load8x32(a32);
    __m256i wy32 = load8x32(b32);
    _mm256_storeu_si256((__m256i *) o32, _mm256_hadd_epi32(wx32, wy32));
    for (int i = 0; i < 8; i++) {
        pi("hadd_epi32_256", o32[i]);
    }

    return 0;
}
