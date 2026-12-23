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
#include <stdio.h>
#include <string.h>

/*
 * Scalar float and double operands of inline assembly. A register holds the bit pattern of such an
 * operand, so the value must not be converted to an integer when it is passed to the assembly, nor
 * back when it is read from it.
 *
 * The inputs are not integers, or are out of the range of a 64-bit integer, or have a sign that an
 * integer cannot represent, so that any conversion changes the bits.
 */
static volatile float floats[] = { -0.0f, 0.0f, 1.5f, -2.75f, 0x1p-149f, -3e38f, __builtin_inff(), -__builtin_nanf("") };
static volatile double doubles[] = { -0.0, 0.0, 1.5, -2.75, 0x1p-1074, -1e300, __builtin_inf(), -__builtin_nan("") };

static uint32_t float_bits(float f) {
    uint32_t bits;
    memcpy(&bits, &f, sizeof(bits));
    return bits;
}

static uint64_t double_bits(double d) {
    uint64_t bits;
    memcpy(&bits, &d, sizeof(bits));
    return bits;
}

/* The inline signbit() of the x86-64 headers of glibc 2.17. */
static int signbit_float(float x) {
    int m;
    __asm__("pmovmskb %1, %0" : "=r"(m) : "x"(x));
    return (m & 0x8) != 0;
}

static int signbit_double(double x) {
    int m;
    __asm__("pmovmskb %1, %0" : "=r"(m) : "x"(x));
    return (m & 0x80) != 0;
}

/* Values that are only passed through, such as by an optimization barrier. */
static float barrier_float(float x) {
    __asm__("" : "+x"(x));
    return x;
}

static double barrier_double(double x) {
    __asm__("" : "+x"(x));
    return x;
}

static float matching_float(float x) {
    float r;
    __asm__("" : "=x"(r) : "0"(x));
    return r;
}

static double matching_double(double x) {
    double r;
    __asm__("" : "=x"(r) : "0"(x));
    return r;
}

/* Floating-point values in general purpose registers. */
static uint32_t float_to_gpr(float x) {
    uint32_t r;
    __asm__("movl %1, %0" : "=r"(r) : "r"(x));
    return r;
}

static uint64_t double_to_gpr(double x) {
    uint64_t r;
    __asm__("movq %1, %0" : "=r"(r) : "r"(x));
    return r;
}

static float gpr_to_float(uint32_t x) {
    float r;
    __asm__("movl %1, %0" : "=r"(r) : "r"(x));
    return r;
}

static double gpr_to_double(uint64_t x) {
    double r;
    __asm__("movq %1, %0" : "=r"(r) : "r"(x));
    return r;
}

int main() {
    for (int i = 0; i < 8; i++) {
        float f = floats[i];
        printf("float %08x: signbit %d, barrier %08x, matching %08x, to gpr %08x, from gpr %08x\n", float_bits(f), signbit_float(f),
               float_bits(barrier_float(f)), float_bits(matching_float(f)), float_to_gpr(f), float_bits(gpr_to_float(float_bits(f))));
    }
    for (int i = 0; i < 8; i++) {
        double d = doubles[i];
        printf("double %016llx: signbit %d, barrier %016llx, matching %016llx, to gpr %016llx, from gpr %016llx\n",
               (unsigned long long) double_bits(d), signbit_double(d), (unsigned long long) double_bits(barrier_double(d)),
               (unsigned long long) double_bits(matching_double(d)), (unsigned long long) double_to_gpr(d),
               (unsigned long long) double_bits(gpr_to_double(double_bits(d))));
    }
    return 0;
}
