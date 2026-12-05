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

/*
 * Printing helpers for the differential AVX/AVX2/FMA tests.
 *
 * The test harness runs each test twice -- once compiled natively and once as bitcode under
 * Sulong -- and compares the two stdout streams (see BaseSuiteHarness). So these tests print
 * their results instead of asserting them: a divergence between the native and the emulated
 * implementation shows up as a diff, and the expected values live in the reference run rather
 * than being hard-coded in the test.
 *
 * Floating-point results are printed as raw bit patterns rather than with %f or %a. That makes
 * the comparison exact and independent of the printf implementation, and it captures the sign
 * of a zero and the sign and payload of a NaN -- divergences a decimal rendering would hide.
 */
#ifndef AVX2FMA_PRINTBITS_H
#define AVX2FMA_PRINTBITS_H

#include <stdint.h>
#include <stdio.h>
#include <string.h>

/** One float, as its 32-bit pattern. */
static inline void pf(const char *label, float v) {
    uint32_t bits;
    memcpy(&bits, &v, sizeof(bits));
    printf("%s=%08lx\n", label, (unsigned long) bits);
}

/** One double, as its 64-bit pattern. */
static inline void pd(const char *label, double v) {
    uint64_t bits;
    memcpy(&bits, &v, sizeof(bits));
    printf("%s=%016llx\n", label, (unsigned long long) bits);
}

/** n floats from an array, one labelled line each. */
static inline void pfv(const char *label, const float *v, int n) {
    for (int i = 0; i < n; i++) {
        uint32_t bits;
        memcpy(&bits, &v[i], sizeof(bits));
        printf("%s[%d]=%08lx\n", label, i, (unsigned long) bits);
    }
}

/** n doubles from an array, one labelled line each. */
static inline void pdv(const char *label, const double *v, int n) {
    for (int i = 0; i < n; i++) {
        uint64_t bits;
        memcpy(&bits, &v[i], sizeof(bits));
        printf("%s[%d]=%016llx\n", label, i, (unsigned long long) bits);
    }
}

/** A signed integer result of any width. */
static inline void pi(const char *label, long long v) {
    printf("%s=%lld\n", label, v);
}

/** An unsigned integer result of any width. */
static inline void pu(const char *label, unsigned long long v) {
    printf("%s=%llu\n", label, v);
}

/**
 * A predicate, normalised to 0 or 1. Use this where the value itself is allowed to differ
 * between the two runs but the property is not -- isnan/signbit checks, and tolerance verdicts
 * for the approximate intrinsics such as rsqrt.
 */
static inline void pb(const char *label, int v) {
    printf("%s=%d\n", label, v ? 1 : 0);
}

#endif
