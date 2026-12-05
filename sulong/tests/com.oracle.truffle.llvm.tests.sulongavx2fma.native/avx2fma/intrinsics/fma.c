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
 * llvm.fma requires the correctly-rounded fused result, so hardware FMA (native run) and any
 * correct emulation must agree bit-for-bit. Every result is printed as its raw bit pattern, and
 * the cases below include ones where the fused result differs from a double-rounded
 * multiply+add, so a non-fused emulation shows up as a diff against the native reference run.
 */

/* volatile stops clang from constant-folding the whole test away at compile time */
static volatile float vfa = 1.0f + 0x1p-23f;
static volatile float vfb = 1.0f - 0x1p-23f;
static volatile float vfc = -1.0f;
static volatile double vda = 1.0 + 0x1p-52;
static volatile double vdb = 1.0 - 0x1p-52;

/* per-lane operands for the v8f32 case; lanes 0-3 are the fused-only case, 4-7 exact integers */
static volatile float vxf[8] = {1.0f + 0x1p-23f, 1.0f + 0x1p-23f, 1.0f + 0x1p-23f, 1.0f + 0x1p-23f,
                                1.5f, 2.0f, 3.0f, -4.0f};
static volatile float vyf[8] = {1.0f - 0x1p-23f, 1.0f - 0x1p-23f, 1.0f - 0x1p-23f, 1.0f - 0x1p-23f,
                                2.5f, 4.0f, 5.0f, 0.5f};
static volatile float vzf[8] = {-1.0f, -1.0f, -1.0f, -1.0f,
                                0.25f, 1.0f, -15.0f, 3.0f};

int main() {
    /* scalar: float fma is exactly representable through double arithmetic */
    float fa = vfa;
    float fb = vfb;
    float fc = vfc;
    float fr = __builtin_fmaf(fa, fb, fc);
    pf("fmaf_scalar", fr); /* (1+u)(1-u)-1 = -u^2 exactly, u=2^-23 */

    double da = vda;
    double db = vdb;
    double dr = __builtin_fma(da, db, -1.0);
    pd("fma_scalar", dr); /* representable, only via fused rounding */

    /* 128-bit float lanes: llvm.fma.v4f32 */
    __m128 x4 = _mm_set_ps(2.0f, 3.0f, fa, 1.5f);
    __m128 y4 = _mm_set_ps(4.0f, 5.0f, fb, 2.5f);
    __m128 z4 = _mm_set_ps(1.0f, -15.0f, fc, 0.25f);
    __m128 r4 = _mm_fmadd_ps(x4, y4, z4);
    float out4[4];
    _mm_storeu_ps(out4, r4);
    /* lane 0: 1.5*2.5+0.25, lane 1: fused-only result, lane 2: 3*5-15, lane 3: 2*4+1 */
    pfv("fmadd_ps_128", out4, 4);

    /* 256-bit double lanes: llvm.fma.v4f64 */
    __m256d x = _mm256_set_pd(da, 2.0, -3.0, 0.5);
    __m256d y = _mm256_set_pd(db, 0.5, 2.0, 8.0);
    __m256d z = _mm256_set_pd(-1.0, 1.0, 6.0, -4.0);
    __m256d r = _mm256_fmadd_pd(x, y, z);
    double out[4];
    _mm256_storeu_pd(out, r);
    /* lane 0: 0.5*8-4, lane 1: -3*2+6, lane 2: 2*0.5+1, lane 3: fused-only result */
    pdv("fmadd_pd_256", out, 4);

    /*
     * 256-bit float lanes: llvm.fma.v8f32. The operands are loaded from volatile arrays rather
     * than splatted with _mm256_set1_ps: given a splat, LLVM collapses the whole 8-lane FMA into
     * a single llvm.fma.f32 plus a broadcast at -O2 and above, so llvm.fma.v8f32 survived only at
     * -O0 -- a width this suite never builds, since its variants are bitcode-O1/O2/O3. Distinct
     * per-lane values keep the 256-bit intrinsic in the IR at every level.
     *
     * Lanes 0-3 repeat the fused-only (1+u)(1-u)-1 = -u^2 case; lanes 4-7 are exact small
     * integers, so the whole vector is reproducible either way.
     */
    /*
     * Copy element by element. Casting the volatile arrays to (const float *) and loading from
     * that would discard the volatile qualifier, and LLVM would then fold the whole FMA against
     * the initializers -- at -O2 the entire 8-lane result became a stored constant vector.
     */
    float tmpx[8];
    float tmpy[8];
    float tmpz[8];
    for (int i = 0; i < 8; i++) {
        tmpx[i] = vxf[i];
        tmpy[i] = vyf[i];
        tmpz[i] = vzf[i];
    }
    __m256 xf = _mm256_loadu_ps(tmpx);
    __m256 yf = _mm256_loadu_ps(tmpy);
    __m256 zf = _mm256_loadu_ps(tmpz);
    __m256 rf = _mm256_fmadd_ps(xf, yf, zf);
    float outf[8];
    _mm256_storeu_ps(outf, rf);
    pfv("fmadd_ps_256", outf, 8);

    /* fmsub/fnmadd variants lower to llvm.fma with negated operands */
    __m256d rs = _mm256_fmsub_pd(x, y, z);
    double outs[4];
    _mm256_storeu_pd(outs, rs);
    /* lane 0: 0.5*8+4, lane 1: -3*2-6 */
    pdv("fmsub_pd_256", outs, 4);

    __m256d rn = _mm256_fnmadd_pd(x, y, z);
    double outn[4];
    _mm256_storeu_pd(outn, rn);
    /* lane 0: -(0.5*8)-4, lane 1: -(-3*2)+6 */
    pdv("fnmadd_pd_256", outn, 4);

    return 0;
}
