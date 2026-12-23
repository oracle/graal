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
#include <math.h>

#include "printbits.h"

/*
 * llvm.copysign.v8f32 / .v4f64 at 256-bit width via __builtin_elementwise_copysign. copysign is
 * a pure bit operation (magnitude of x, sign of y), so Math.copySign per lane is bit-exact vs
 * x86 for every case, including the sign of zero and the magnitude bits of a NaN. The finite and
 * infinite lanes are printed as raw bit patterns, which keeps the signed-zero lanes meaningful,
 * and signbit is printed alongside so the intent of each lane stays visible. The NaN lane prints
 * isnan/signbit rather than its bits, the properties copysign must preserve there.
 */

typedef float f32x8 __attribute__((vector_size(32)));
typedef double f64x4 __attribute__((vector_size(32)));

static volatile f32x8 mag_f = { 3.0f, 3.0f, 0.0f, 0.0f, INFINITY, INFINITY, 5.5f, NAN };
static volatile f32x8 sgn_f = { 1.0f, -1.0f, 2.0f, -2.0f, -1.0f, 1.0f, -0.0f, -1.0f };
static volatile f64x4 mag_d = { 3.0, 3.0, 0.0, INFINITY };
static volatile f64x4 sgn_d = { 1.0, -1.0, -2.0, -1.0 };

int main() {
    f32x8 f = __builtin_elementwise_copysign(mag_f, sgn_f);
    pf("copysign_f32_0", f[0]); /* +3 */
    pb("copysign_f32_0_signbit", signbit(f[0]));
    pf("copysign_f32_1", f[1]); /* -3 */
    pb("copysign_f32_1_signbit", signbit(f[1]));
    pf("copysign_f32_2", f[2]); /* +0 */
    pb("copysign_f32_2_signbit", signbit(f[2]));
    pf("copysign_f32_3", f[3]); /* -0 */
    pb("copysign_f32_3_signbit", signbit(f[3]));
    pf("copysign_f32_4", f[4]); /* -inf */
    pb("copysign_f32_4_isinf", isinf(f[4]));
    pb("copysign_f32_4_signbit", signbit(f[4]));
    pf("copysign_f32_5", f[5]); /* +inf */
    pb("copysign_f32_5_isinf", isinf(f[5]));
    pb("copysign_f32_5_signbit", signbit(f[5]));
    pf("copysign_f32_6", f[6]); /* magnitude 5.5 with sign of -0 -> -5.5 */
    pb("copysign_f32_6_signbit", signbit(f[6]));
    pb("copysign_f32_7_isnan", isnan(f[7])); /* NaN keeps magnitude, takes sign */
    pb("copysign_f32_7_signbit", signbit(f[7]));

    f64x4 d = __builtin_elementwise_copysign(mag_d, sgn_d);
    pd("copysign_f64_0", d[0]);
    pb("copysign_f64_0_signbit", signbit(d[0]));
    pd("copysign_f64_1", d[1]);
    pb("copysign_f64_1_signbit", signbit(d[1]));
    pd("copysign_f64_2", d[2]);
    pb("copysign_f64_2_signbit", signbit(d[2]));
    pd("copysign_f64_3", d[3]);
    pb("copysign_f64_3_isinf", isinf(d[3]));
    pb("copysign_f64_3_signbit", signbit(d[3]));

    return 0;
}
