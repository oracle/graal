/*
 * Copyright (c) 2016, 2022, Oracle and/or its affiliates.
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
package com.oracle.truffle.llvm.runtime.nodes.asm;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.dsl.NodeChild;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.profiles.IntValueProfile;
import com.oracle.truffle.llvm.runtime.nodes.asm.support.LLVMAMD64WriteValueNode;
import com.oracle.truffle.llvm.runtime.nodes.api.LLVMExpressionNode;
import com.oracle.truffle.llvm.runtime.nodes.api.LLVMStatementNode;

@NodeChild(value = "level", type = LLVMExpressionNode.class)
@NodeChild(value = "subleaf", type = LLVMExpressionNode.class)
public abstract class LLVMAMD64CpuidNode extends LLVMStatementNode {
    public static final String BRAND = "Sulong"; // at most 48 characters
    public static final String VENDOR_ID = "SulongLLVM64"; // exactly 12 characters

    @CompilationFinal(dimensions = 1) public static final int[] BRAND_I32 = getI32(BRAND, 12);
    @CompilationFinal(dimensions = 1) public static final int[] VENDOR_ID_I32 = getI32(VENDOR_ID, 3);

    private final IntValueProfile profile;

    private static int[] getI32(String s, int len) {
        CompilerAsserts.neverPartOfCompilation();
        int[] i32 = new int[len];
        for (int i = 0; i < len; i++) {
            byte b1 = getI8(s, i * 4);
            byte b2 = getI8(s, i * 4 + 1);
            byte b3 = getI8(s, i * 4 + 2);
            byte b4 = getI8(s, i * 4 + 3);
            i32[i] = Byte.toUnsignedInt(b1) | Byte.toUnsignedInt(b2) << 8 | Byte.toUnsignedInt(b3) << 16 | Byte.toUnsignedInt(b4) << 24;
        }
        return i32;
    }

    private static byte getI8(String s, int offset) {
        CompilerAsserts.neverPartOfCompilation();
        if (offset >= s.length()) {
            return 0;
        } else {
            return (byte) s.charAt(offset);
        }
    }

    @Child private LLVMAMD64WriteValueNode eax;
    @Child private LLVMAMD64WriteValueNode ebx;
    @Child private LLVMAMD64WriteValueNode ecx;
    @Child private LLVMAMD64WriteValueNode edx;

    // FN=1: EDX
    public static final int TSC_IS_SUPPORTED = 1 << 4;
    // FN=1: ECX
    public static final int RDRND_IS_SUPPORTED = 1 << 30;
    // FN=7/0: EBX
    public static final int RDSEED_IS_SUPPORTED = 1 << 18;
    public static final int EBX_AVX2_SUPPORTED = 1 << 5;
    // FN=80000001h: EDX
    public static final int LM_IS_SUPPORTED = (1 << 29);
    // FN=80000001h: ECX
    public static final int LAHF_LM_IS_SUPPORTED = 1;

    public static final int EDX_SSE_SUPPORTED = 1 << 25;
    public static final int EDX_SSE2_SUPPORTED = 1 << 26;
    public static final int ECX_SSE3_SUPPORTED = 1 << 0;
    public static final int ECX_FMA_SUPPORTED = 1 << 12;
    public static final int ECX_XSAVE_SUPPORTED = 1 << 26;
    public static final int ECX_OSXSAVE_SUPPORTED = 1 << 27;
    public static final int ECX_AVX_SUPPORTED = 1 << 28;

    /*
     * FN=0Dh: XSAVE state-component enumeration. Must stay consistent with the XCR0 value reported
     * by LLVMAMD64XgetbvNode and with the XSAVE/OSXSAVE bits in leaf 1 -- feature detection that
     * trusts the AVX bit does so only after confirming, via leaf 0Dh and XGETBV, that the OS has
     * enabled AVX state.
     *
     * Layout for XCR0 = x87|SSE|AVX: the 512-byte legacy FXSAVE region, then the 64-byte XSAVE
     * header, then the 256-byte YMM_Hi128 component at offset 576.
     */
    public static final int XSAVE_LEGACY_AND_HEADER_SIZE = 512 + 64;
    public static final int XSAVE_AVX_STATE_OFFSET = XSAVE_LEGACY_AND_HEADER_SIZE;
    public static final int XSAVE_AVX_STATE_SIZE = 256;
    public static final int XSAVE_AREA_SIZE = XSAVE_AVX_STATE_OFFSET + XSAVE_AVX_STATE_SIZE;
    /** Subleaf index of the AVX (YMM_Hi128) state component, i.e. XCR0 bit 2. */
    public static final int XSAVE_AVX_SUBLEAF = 2;

    public LLVMAMD64CpuidNode(LLVMAMD64WriteValueNode eax, LLVMAMD64WriteValueNode ebx, LLVMAMD64WriteValueNode ecx, LLVMAMD64WriteValueNode edx) {
        this.eax = eax;
        this.ebx = ebx;
        this.ecx = ecx;
        this.edx = edx;
        profile = IntValueProfile.createIdentityProfile();
    }

    @Specialization
    protected void doOp(VirtualFrame frame, int level, int subleaf) {
        int a;
        int b;
        int c;
        int d;
        switch (profile.profile(level)) {
            case 0:
                // Get Vendor ID/Highest Function Parameter
                // 0Dh, not 7: leaf 1 advertises XSAVE/OSXSAVE, and the XSAVE state components
                // those imply are enumerated by leaf 0Dh, so the maximum basic leaf has to reach
                // it. Reporting 7 here made the XSAVE claim unverifiable by the guest.
                a = 0xD; // max supported function
                b = VENDOR_ID_I32[0];
                d = VENDOR_ID_I32[1];
                c = VENDOR_ID_I32[2];
                break;
            case 1:
                // Processor Info and Feature Bits
                // EAX:
                // 3:0 - Stepping
                // 7:4 - Model
                // 11:8 - Family
                // 13:12 - Processor Type
                // 19:16 - Extended Model
                // 27:20 - Extended Family
                a = 0;
                b = 0;
                /*
                 * Only feature levels whose intrinsics are actually implemented are advertised.
                 * SSSE3, SSE4.1 and SSE4.2 are deliberately not reported even though the hardware
                 * this emulates would have them: Sulong implements almost none of the
                 * llvm.x86.ssse3 and llvm.x86.sse41 intrinsics and none at all of llvm.x86.sse42,
                 * and no path here needs them. A guest that asks and gets "no" falls back to a
                 * baseline implementation, which works.
                 */
                c = RDRND_IS_SUPPORTED | ECX_SSE3_SUPPORTED | ECX_FMA_SUPPORTED |
                                ECX_XSAVE_SUPPORTED | ECX_OSXSAVE_SUPPORTED | ECX_AVX_SUPPORTED;
                d = TSC_IS_SUPPORTED | EDX_SSE_SUPPORTED | EDX_SSE2_SUPPORTED;
                break;
            case 7:
                // Extended Features
                a = 0; // max supported subleaf
                if (subleaf == 0) {
                    b = RDSEED_IS_SUPPORTED | EBX_AVX2_SUPPORTED;
                } else {
                    b = 0;
                }
                c = 0;
                d = 0;
                break;
            case 0xD:
                // Processor Extended State Enumeration (XSAVE), consistent with LLVMAMD64XgetbvNode
                switch (subleaf) {
                    case 0:
                        // EAX/EDX: the XCR0 state-component bitmap this processor supports.
                        // EBX: size of the save area for the components currently enabled in XCR0.
                        // ECX: size of the save area for all supported components. Both are the
                        // same here because XGETBV always reports every supported component as
                        // enabled.
                        a = LLVMAMD64XgetbvNode.XCR0_X87 | LLVMAMD64XgetbvNode.XCR0_SSE | LLVMAMD64XgetbvNode.XCR0_AVX;
                        b = XSAVE_AREA_SIZE;
                        c = XSAVE_AREA_SIZE;
                        d = 0;
                        break;
                    case 1:
                        // XSAVE extensions: XSAVEOPT/XSAVEC/XGETBV(ECX=1)/XSAVES are all absent,
                        // and there are no supervisor state components.
                        a = 0;
                        b = 0;
                        c = 0;
                        d = 0;
                        break;
                    case XSAVE_AVX_SUBLEAF:
                        // The YMM_Hi128 component: its size and its offset in the XSAVE area.
                        // ECX bit 0 clear = user state (XCR0, not IA32_XSS); bit 1 clear = no
                        // 64-byte alignment requirement in the compacted format.
                        a = XSAVE_AVX_STATE_SIZE;
                        b = XSAVE_AVX_STATE_OFFSET;
                        c = 0;
                        d = 0;
                        break;
                    default:
                        // no further state components
                        a = 0;
                        b = 0;
                        c = 0;
                        d = 0;
                        break;
                }
                break;
            case 0x80000000:
                // Get Highest Extended Function Supported
                a = 0x80000004;
                b = 0;
                c = 0;
                d = 0;
                break;
            case 0x80000001:
                // Extended Processor Info and Feature Bits
                a = 0;
                b = 0;
                c = LAHF_LM_IS_SUPPORTED;
                d = LM_IS_SUPPORTED;
                break;
            case 0x80000002:
                // Processor Brand String
                a = BRAND_I32[0];
                b = BRAND_I32[1];
                c = BRAND_I32[2];
                d = BRAND_I32[3];
                break;
            case 0x80000003:
                // Processor Brand String
                a = BRAND_I32[4];
                b = BRAND_I32[5];
                c = BRAND_I32[6];
                d = BRAND_I32[7];
                break;
            case 0x80000004:
                // Processor Brand String
                a = BRAND_I32[8];
                b = BRAND_I32[9];
                c = BRAND_I32[10];
                d = BRAND_I32[11];
                break;
            default:
                // Fallback: bits cleared = feature(s) not available
                a = 0;
                b = 0;
                c = 0;
                d = 0;
        }
        eax.execute(frame, a);
        ebx.execute(frame, b);
        ecx.execute(frame, c);
        edx.execute(frame, d);
    }
}
