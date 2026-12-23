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
 * The inline assembly of Eigen's packet math (Eigen/src/Core/arch/{SSE,AVX}/PacketMath.h) when it
 * is compiled with clang: pmadd uses vfmadd231p{s,d} with a read-write operand, pmin and pmax use
 * v{min,max}p{s,d}, or {min,max}p{s,d} without AVX, and EIGEN_ASM_COMMENT is nothing but a comment.
 *
 * If either operand of a minimum or maximum is a NaN, or if both are zeros, the instruction returns
 * its second source operand, which is the first one in the AT&T syntax used here. The last lanes
 * have such operands, in both orders, so that swapped operands show up in the output.
 */
#define NANF __builtin_nanf("")
#define NAND __builtin_nan("")

static volatile float af[8] = { 1.0f + 0x1p-23f, 2.0f, -3.0f, 0.1f, NANF, 5.0f, 0.0f, -0.0f };
static volatile float bf[8] = { 1.0f - 0x1p-23f, 0.5f, 7.0f, 0.3f, 6.0f, NANF, -0.0f, 0.0f };
static volatile float cf[8] = { -1.0f, 4.0f, 21.0f, -0.03f, 1.0f, 1.0f, -0.0f, 0.0f };
static volatile double ad[8] = { 1.0 + 0x1p-52, 2.0, -3.0, 0.1, NAND, 5.0, 0.0, -0.0 };
static volatile double bd[8] = { 1.0 - 0x1p-52, 0.5, 7.0, 0.3, 6.0, NAND, -0.0, 0.0 };
static volatile double cd[8] = { -1.0, 4.0, 21.0, -0.03, 1.0, 1.0, -0.0, 0.0 };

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

#define FMADD(name, type, insn)                                                                                                                      \
    static type name(type a, type b, type c) {                                                                                                       \
        type res = c;                                                                                                                                \
        __asm__(insn " %[a], %[b], %[c]" : [c] "+x"(res) : [a] "x"(a), [b] "x"(b));                                                                  \
        return res;                                                                                                                                  \
    }

FMADD(fmadd_ps128, __m128, "vfmadd231ps")
FMADD(fmadd_ps256, __m256, "vfmadd231ps")
FMADD(fmadd_pd128, __m128d, "vfmadd231pd")
FMADD(fmadd_pd256, __m256d, "vfmadd231pd")

/* the three operand form, with a separate output */
#define MINMAX_AVX(name, type, insn)                                                                                                                 \
    static type name(type a, type b) {                                                                                                               \
        type res;                                                                                                                                    \
        __asm__(insn " %[a], %[b], %[res]" : [res] "=x"(res) : [a] "x"(a), [b] "x"(b));                                                              \
        return res;                                                                                                                                  \
    }

MINMAX_AVX(vmin_ps128, __m128, "vminps")
MINMAX_AVX(vmax_ps128, __m128, "vmaxps")
MINMAX_AVX(vmin_pd128, __m128d, "vminpd")
MINMAX_AVX(vmax_pd128, __m128d, "vmaxpd")
MINMAX_AVX(vmin_ps256, __m256, "vminps")
MINMAX_AVX(vmax_ps256, __m256, "vmaxps")
MINMAX_AVX(vmin_pd256, __m256d, "vminpd")
MINMAX_AVX(vmax_pd256, __m256d, "vmaxpd")

/* the two operand form, which overwrites its second operand */
#define MINMAX_SSE(name, type, insn)                                                                                                                 \
    static type name(type a, type b) {                                                                                                               \
        type res = b;                                                                                                                                \
        __asm__(insn " %[a], %[res]" : [res] "+x"(res) : [a] "x"(a));                                                                                \
        return res;                                                                                                                                  \
    }

MINMAX_SSE(min_ps128, __m128, "minps")
MINMAX_SSE(max_ps128, __m128, "maxps")
MINMAX_SSE(min_pd128, __m128d, "minpd")
MINMAX_SSE(max_pd128, __m128d, "maxpd")

static void print_ps(const char *label, __m128 v) {
    float out[4];
    _mm_storeu_ps(out, v);
    pfv(label, out, 4);
}

static void print_ps256(const char *label, __m256 v) {
    float out[8];
    _mm256_storeu_ps(out, v);
    pfv(label, out, 8);
}

static void print_pd(const char *label, __m128d v) {
    double out[2];
    _mm_storeu_pd(out, v);
    pdv(label, out, 2);
}

static void print_pd256(const char *label, __m256d v) {
    double out[4];
    _mm256_storeu_pd(out, v);
    pdv(label, out, 4);
}

int main() {
    __asm__("#begin");

    __m256 a8 = load8f(af);
    __m256 b8 = load8f(bf);
    print_ps256("vfmadd231ps_256", fmadd_ps256(a8, b8, load8f(cf)));
    print_ps256("vminps_256", vmin_ps256(a8, b8));
    print_ps256("vmaxps_256", vmax_ps256(a8, b8));

    for (int i = 0; i < 8; i += 4) {
        __m128 a4 = load4f(af + i);
        __m128 b4 = load4f(bf + i);
        print_ps("vfmadd231ps_128", fmadd_ps128(a4, b4, load4f(cf + i)));
        print_ps("vminps_128", vmin_ps128(a4, b4));
        print_ps("vmaxps_128", vmax_ps128(a4, b4));
        print_ps("minps", min_ps128(a4, b4));
        print_ps("maxps", max_ps128(a4, b4));

        __m256d a4d = load4d(ad + i);
        __m256d b4d = load4d(bd + i);
        print_pd256("vfmadd231pd_256", fmadd_pd256(a4d, b4d, load4d(cd + i)));
        print_pd256("vminpd_256", vmin_pd256(a4d, b4d));
        print_pd256("vmaxpd_256", vmax_pd256(a4d, b4d));
    }

    for (int i = 0; i < 8; i += 2) {
        __m128d a2 = load2d(ad + i);
        __m128d b2 = load2d(bd + i);
        print_pd("vfmadd231pd_128", fmadd_pd128(a2, b2, load2d(cd + i)));
        print_pd("vminpd_128", vmin_pd128(a2, b2));
        print_pd("vmaxpd_128", vmax_pd128(a2, b2));
        print_pd("minpd", min_pd128(a2, b2));
        print_pd("maxpd", max_pd128(a2, b2));
    }

    __asm__("#end");
    return 0;
}
