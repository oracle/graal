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

#include <stdint.h>
#include "printbits.h"

/*
 * Vector bit-counting intrinsics at 256-bit width:
 *
 *   llvm.ctpop.v*  via __builtin_elementwise_popcount  -- always emitted at the exact width.
 *   llvm.ctlz.v* / llvm.cttz.v*  via scalar clz/ctz loops -- the loop vectorizer emits the
 *       vector intrinsic when profitable. These lower to scalar code on AVX2 hardware (there is
 *       no vector LZCNT/TZCNT below AVX-512), so the intrinsic may or may not survive in the IR;
 *       either way the differential result is identical. Inputs are strictly non-zero so the
 *       count-leading/trailing-zero results are well defined.
 *
 * Every computed lane is printed; the expected counts live in the native reference run. The
 * 8- and 16-bit input vectors repeat their distinct values across the upper half of the vector,
 * so printing the lower half covers every distinct input.
 */

typedef int8_t i8x32 __attribute__((vector_size(32)));
typedef int16_t i16x16 __attribute__((vector_size(32)));
typedef int32_t i32x8 __attribute__((vector_size(32)));
typedef int64_t i64x4 __attribute__((vector_size(32)));

static volatile i8x32 v8 = {0, 1, 2, 3, 7, 8, 15, 16, 31, 32, 63, 64, 127, -1, -2, -128,
                            0, 1, 2, 3, 7, 8, 15, 16, 31, 32, 63, 64, 127, -1, -2, -128};
static volatile i16x16 v16 = {0, 1, 3, 7, 0xFF, 0x100, 0x7FFF, -1,
                              0, 1, 3, 7, 0xFF, 0x100, 0x7FFF, -1};
static volatile i32x8 v32 = {0, 1, 3, 0xFFFF, 0x10000, 0x7FFFFFFF, -1, -256};
static volatile i64x4 v64 = {0, 1, 0x100000000LL, -1};

static volatile uint32_t clz_in[8] = {1u, 2u, 3u, 0xFFu, 0x8000u, 0x80000000u, 0x7FFFFFFFu, 0xABCDu};

int main() {
    i8x32 p8 = __builtin_elementwise_popcount(v8);
    pi("popcount_i8_lane0", p8[0]);
    pi("popcount_i8_lane1", p8[1]);
    pi("popcount_i8_lane2", p8[2]);
    pi("popcount_i8_lane3", p8[3]);
    pi("popcount_i8_lane4", p8[4]);
    pi("popcount_i8_lane5", p8[5]);
    pi("popcount_i8_lane6", p8[6]);
    pi("popcount_i8_lane7", p8[7]);
    pi("popcount_i8_lane8", p8[8]);
    pi("popcount_i8_lane9", p8[9]);
    pi("popcount_i8_lane10", p8[10]);
    pi("popcount_i8_lane11", p8[11]);
    pi("popcount_i8_lane12", p8[12]);
    pi("popcount_i8_lane13", p8[13]); /* -1 -> 0xFF -> 8 */
    pi("popcount_i8_lane14", p8[14]);
    pi("popcount_i8_lane15", p8[15]); /* -128 -> 0x80 -> 1 */

    i16x16 p16 = __builtin_elementwise_popcount(v16);
    pi("popcount_i16_lane0", p16[0]);
    pi("popcount_i16_lane1", p16[1]);
    pi("popcount_i16_lane2", p16[2]);
    pi("popcount_i16_lane3", p16[3]);
    pi("popcount_i16_lane4", p16[4]);
    pi("popcount_i16_lane5", p16[5]);
    pi("popcount_i16_lane6", p16[6]);
    pi("popcount_i16_lane7", p16[7]);

    i32x8 p32 = __builtin_elementwise_popcount(v32);
    pi("popcount_i32_lane0", p32[0]);
    pi("popcount_i32_lane1", p32[1]);
    pi("popcount_i32_lane2", p32[2]);
    pi("popcount_i32_lane3", p32[3]);
    pi("popcount_i32_lane4", p32[4]);
    pi("popcount_i32_lane5", p32[5]);
    pi("popcount_i32_lane6", p32[6]);
    pi("popcount_i32_lane7", p32[7]);

    i64x4 p64 = __builtin_elementwise_popcount(v64);
    pi("popcount_i64_lane0", p64[0]);
    pi("popcount_i64_lane1", p64[1]);
    pi("popcount_i64_lane2", p64[2]);
    pi("popcount_i64_lane3", p64[3]);

    /* Count leading / trailing zeros over a non-zero array (may vectorize to llvm.ctlz/cttz). */
    uint32_t clz[8];
    uint32_t ctz[8];
    for (int i = 0; i < 8; i++) {
        clz[i] = __builtin_clz(clz_in[i]);
        ctz[i] = __builtin_ctz(clz_in[i]);
    }
    pu("clz_lane0", clz[0]); /* 1 */
    pu("ctz_lane0", ctz[0]);
    pu("clz_lane1", clz[1]); /* 2 */
    pu("ctz_lane1", ctz[1]);
    pu("clz_lane2", clz[2]); /* 3 */
    pu("ctz_lane2", ctz[2]);
    pu("clz_lane3", clz[3]); /* 0xFF */
    pu("ctz_lane3", ctz[3]);
    pu("clz_lane4", clz[4]); /* 0x8000 */
    pu("ctz_lane4", ctz[4]);
    pu("clz_lane5", clz[5]); /* 0x80000000 */
    pu("ctz_lane5", ctz[5]);
    pu("clz_lane6", clz[6]); /* 0x7FFFFFFF */
    pu("ctz_lane6", ctz[6]);
    pu("clz_lane7", clz[7]); /* 0xABCD */
    pu("ctz_lane7", ctz[7]);

    return 0;
}
