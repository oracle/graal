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

#include <cpuid.h>
#include <stdio.h>

#define OSXSAVE (1 << 27)
#define XSAVE (1 << 26)
#define AVX (1 << 28)
#define AVX2 (1 << 5)

#define XCR0_X87 (1 << 0)
#define XCR0_SSE (1 << 1)
#define XCR0_AVX (1 << 2)
#define XCR0_ALL (XCR0_X87 | XCR0_SSE | XCR0_AVX)

/* Standard-format XSAVE layout: 512-byte legacy region + 64-byte header. */
#define XSAVE_LEGACY_AND_HEADER 576

/*
 * The feature-detection sequence a guest performs before trusting CPUID's AVX bits: leaf-1
 * OSXSAVE, then XGETBV(0) to confirm the OS keeps x87/SSE/AVX state enabled, then leaf-7
 * subleaf-0 for AVX2, and finally leaf-0Dh for the XSAVE state components that the XSAVE and
 * OSXSAVE bits imply.
 *
 * This test prints predicates rather than the register values, because this is the one place
 * where the native reference and Sulong legitimately differ in detail: a real CPU reports its
 * own vendor, family and a far larger feature set and XSAVE area than the emulation does. Only
 * invariants that hold both on any AVX2-capable host and under Sulong are printed, so the two
 * runs agree without the test asserting hard-coded values.
 */
static inline unsigned int xgetbv_low(unsigned int xcr) {
    unsigned int lo;
    unsigned int hi;
    __asm__("xgetbv" : "=a"(lo), "=d"(hi) : "c"(xcr));
    return lo;
}

static void pb(const char *label, int v) {
    printf("%s=%d\n", label, v ? 1 : 0);
}

int main() {
    unsigned int a;
    unsigned int b;
    unsigned int c;
    unsigned int d;

    pb("cpuid_leaf0_ok", __get_cpuid(0x0, &a, &b, &c, &d) != 0);
    /* leaf 0Dh must be reachable, or the XSAVE bit below cannot be validated by the guest */
    pb("max_basic_leaf_at_least_0xd", a >= 0xD);

    pb("cpuid_leaf1_ok", __get_cpuid(0x1, &a, &b, &c, &d) != 0);
    pb("xsave", (c & XSAVE) != 0);
    pb("osxsave", (c & OSXSAVE) != 0);
    pb("avx", (c & AVX) != 0);

    unsigned int xcr0 = xgetbv_low(0);
    pb("xcr0_x87_sse_avx_enabled", (xcr0 & XCR0_ALL) == XCR0_ALL);

    pb("cpuid_leaf7_ok", __get_cpuid_count(0x7, 0, &a, &b, &c, &d) != 0);
    pb("avx2", (b & AVX2) != 0);

    /* leaf 0Dh subleaf 0: supported XCR0 components and the size of the save area */
    pb("cpuid_leaf0xd_sub0_ok", __get_cpuid_count(0xD, 0, &a, &b, &c, &d) != 0);
    pb("leaf0xd_xcr0_supports_x87_sse_avx", (a & XCR0_ALL) == XCR0_ALL);
    pb("leaf0xd_area_size_at_least_legacy", b >= XSAVE_LEGACY_AND_HEADER);

    /* leaf 0Dh subleaf 2: the AVX (YMM_Hi128) state component */
    pb("cpuid_leaf0xd_sub2_ok", __get_cpuid_count(0xD, 2, &a, &b, &c, &d) != 0);
    pb("leaf0xd_avx_component_enumerated", a > 0 && b >= XSAVE_LEGACY_AND_HEADER);
    pb("leaf0xd_avx_is_user_state", (c & 1) == 0);

    return 0;
}
