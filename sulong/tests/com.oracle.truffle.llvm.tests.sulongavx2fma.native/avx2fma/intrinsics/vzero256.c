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
 * The intrinsic spelling of vzeroupper / vzeroall: _mm256_zeroupper() and _mm256_zeroall(),
 * which lower to llvm.x86.avx.vzeroupper and llvm.x86.avx.vzeroall. Before these were dispatched
 * they resolved to LLVMX86_MissingBuiltin and threw LLVMUnsupportedException(MISSING_BUILTIN)
 * when executed, so this test exists to show they run. See vzeroupper001.c in the inlineasm
 * suite for the inline-assembly spelling.
 *
 * Both are no-ops in Sulong, which keeps vector values in frame slots rather than in a YMM
 * register file. On real hardware they clear the upper 128 bits of the YMM registers (vzeroall
 * clears all of them), so every value that has to survive the calls is round-tripped through
 * memory: comparing a value the hardware had zeroed in a register against Sulong's untouched
 * copy would test the register allocator, not the instructions.
 */

static volatile double seed = 2.5;

int main() {
    double a[4];
    float b[8];

    __m256d vd = _mm256_set_pd(seed + 3.0, seed + 2.0, seed + 1.0, seed);
    _mm256_storeu_pd(a, vd);

    _mm256_zeroupper();

    /* reload after the barrier and print; must be unchanged */
    __m256d back = _mm256_loadu_pd(a);
    _mm256_storeu_pd(a, back);
    pdv("after_zeroupper", a, 4);

    __m256 vf = _mm256_set1_ps((float) seed);
    _mm256_storeu_ps(b, vf);

    _mm256_zeroall();

    __m256 backf = _mm256_loadu_ps(b);
    _mm256_storeu_ps(b, backf);
    pfv("after_zeroall", b, 8);

    /* arithmetic still works afterwards */
    __m256d sum = _mm256_add_pd(_mm256_loadu_pd(a), _mm256_set1_pd(1.0));
    _mm256_storeu_pd(a, sum);
    pdv("sum_after_zero", a, 4);

    pb("reached_end", 1);

    return 0;
}
