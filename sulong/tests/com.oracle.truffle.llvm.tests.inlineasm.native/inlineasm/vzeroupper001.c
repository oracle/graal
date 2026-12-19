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

#include <stdio.h>

/*
 * vzeroupper / vzeroall as inline assembly. Guests emit vzeroupper on the way out of AVX code
 * to avoid the hardware's SSE/AVX transition penalty; before these were added to the inline-asm
 * grammar the surrounding asm statement aborted with LLVMUnsupportedException(INLINE_ASSEMBLER)
 * as soon as it executed, so the point of this test is that they parse and run at all.
 *
 * Both are no-ops in Sulong: there is no YMM register file to clear and no transition penalty.
 * On real hardware they do clear the upper 128 bits of the YMM registers (vzeroall clears all of
 * them), so this test deliberately keeps only integer values live across the two statements --
 * printing anything that had been held in a vector register would compare the hardware's zeroing
 * against Sulong's no-op rather than testing the instructions themselves.
 */
static volatile int seed = 7;

int main() {
    int a = seed;

    __asm__ volatile("vzeroupper");
    int b = a * 3;

    __asm__ volatile("vzeroall");
    int c = b + a;

    printf("a=%d\n", a);
    printf("b=%d\n", b);
    printf("c=%d\n", c);

    /* both again, back to back, to cover a statement containing only these instructions */
    __asm__ volatile("vzeroupper");
    __asm__ volatile("vzeroupper");
    printf("reached_end=1\n");

    return 0;
}
