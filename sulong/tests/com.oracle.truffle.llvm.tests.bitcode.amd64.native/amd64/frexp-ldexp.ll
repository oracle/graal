; Regression coverage for frexp and ldexp, scalar and vector. The inputs include signed zeros with an
; exponent for which 2^exp is not representable, so that computing ldexp as value * 2^exp gives a nan,
; and subnormals, which frexp has to normalize and ldexp has to round only once.

target datalayout = "e-m:e-p270:32:32-p271:32:32-p272:64:64-i64:64-i128:128-f80:128-n8:16:32:64-S128"
target triple = "x86_64-unknown-linux-gnu"

@buf = internal global [16 x i32] zeroinitializer, align 32
; +0, -0, 1, -1.5, smallest and largest subnormal, largest finite value, -8
@fin.f64 = internal global [8 x i64] [i64 u0x0000000000000000, i64 u0x8000000000000000, i64 u0x3FF0000000000000, i64 u0xBFF8000000000000, i64 u0x0000000000000001, i64 u0x800FFFFFFFFFFFFF, i64 u0x7FEFFFFFFFFFFFFF, i64 u0xC020000000000000], align 32
@fin.f32 = internal global [8 x i32] [i32 u0x00000000, i32 u0x80000000, i32 u0x3F800000, i32 u0xBFC00000, i32 u0x00000001, i32 u0x807FFFFF, i32 u0x7F7FFFFF, i32 u0xC1000000], align 32
; +inf, -inf, nan, nan
@nonfin.f64 = internal global [4 x i64] [i64 u0x7FF0000000000000, i64 u0xFFF0000000000000, i64 u0x7FF8000000000000, i64 u0x7FF8000000000000], align 32
@nonfin.f32 = internal global [4 x i32] [i32 u0x7F800000, i32 u0xFF800000, i32 u0x7FC00000, i32 u0x7FC00000], align 32
; zeros with an exponent whose power of two is not representable, overflow, underflow, subnormal to
; normal, a tie between two subnormals, -inf
@ldexp.f64 = internal global [8 x i64] [i64 u0x0000000000000000, i64 u0x8000000000000000, i64 u0x8000000000000000, i64 u0x3FF0000000000000, i64 u0xBFF0000000000000, i64 u0x0000000000000001, i64 u0x3FF8000000000000, i64 u0xFFF0000000000000], align 32
@ldexp.f64.exp = internal global [8 x i32] [i32 5000, i32 5000, i32 -5000, i32 2000, i32 -2000, i32 1074, i32 -1074, i32 -5000], align 32
@ldexp.f32 = internal global [8 x i32] [i32 u0x00000000, i32 u0x80000000, i32 u0x80000000, i32 u0x3F800000, i32 u0xBF800000, i32 u0x00000001, i32 u0x3FC00000, i32 u0xFF800000], align 32
@ldexp.f32.exp = internal global [8 x i32] [i32 1000, i32 1000, i32 -1000, i32 300, i32 -300, i32 149, i32 -149, i32 -1000], align 32

@fmt.label = private unnamed_addr constant [4 x i8] c"%s:\00", align 1
@fmt.word = private unnamed_addr constant [6 x i8] c" %08x\00", align 1
@l.frexp.f64 = private unnamed_addr constant [10 x i8] c"frexp.f64\00", align 1
@l.frexp.f32 = private unnamed_addr constant [10 x i8] c"frexp.f32\00", align 1
@l.ldexp.f64 = private unnamed_addr constant [10 x i8] c"ldexp.f64\00", align 1
@l.ldexp.f32 = private unnamed_addr constant [10 x i8] c"ldexp.f32\00", align 1
@l.frexp.v2f64 = private unnamed_addr constant [12 x i8] c"frexp.v2f64\00", align 1
@l.ldexp.v2f64 = private unnamed_addr constant [12 x i8] c"ldexp.v2f64\00", align 1
@l.frexp.v4f64 = private unnamed_addr constant [12 x i8] c"frexp.v4f64\00", align 1
@l.ldexp.v4f64 = private unnamed_addr constant [12 x i8] c"ldexp.v4f64\00", align 1
@l.frexp.v4f32 = private unnamed_addr constant [12 x i8] c"frexp.v4f32\00", align 1
@l.ldexp.v4f32 = private unnamed_addr constant [12 x i8] c"ldexp.v4f32\00", align 1
@l.frexp.v8f32 = private unnamed_addr constant [12 x i8] c"frexp.v8f32\00", align 1
@l.ldexp.v8f32 = private unnamed_addr constant [12 x i8] c"ldexp.v8f32\00", align 1
@l.frexp.nonfinite.f64 = private unnamed_addr constant [20 x i8] c"frexp.nonfinite.f64\00", align 1
@l.frexp.nonfinite.f32 = private unnamed_addr constant [20 x i8] c"frexp.nonfinite.f32\00", align 1

declare i32 @printf(ptr, ...)
declare i32 @putchar(i32)
declare void @llvm.memset.p0.i64(ptr, i8, i64, i1)
declare double @ldexp(double, i32)
declare float @ldexpf(float, i32)
declare { double, i32 } @llvm.frexp.f64.i32(double)
declare { float, i32 } @llvm.frexp.f32.i32(float)
declare double @llvm.ldexp.f64.i32(double, i32)
declare float @llvm.ldexp.f32.i32(float, i32)
declare { <2 x double>, <2 x i32> } @llvm.frexp.v2f64.v2i32(<2 x double>)
declare <2 x double> @llvm.ldexp.v2f64.v2i32(<2 x double>, <2 x i32>)
declare { <4 x double>, <4 x i32> } @llvm.frexp.v4f64.v4i32(<4 x double>)
declare <4 x double> @llvm.ldexp.v4f64.v4i32(<4 x double>, <4 x i32>)
declare { <4 x float>, <4 x i32> } @llvm.frexp.v4f32.v4i32(<4 x float>)
declare <4 x float> @llvm.ldexp.v4f32.v4i32(<4 x float>, <4 x i32>)
declare { <8 x float>, <8 x i32> } @llvm.frexp.v8f32.v8i32(<8 x float>)
declare <8 x float> @llvm.ldexp.v8f32.v8i32(<8 x float>, <8 x i32>)

; Prints @buf as raw 32-bit words, then fills it with a sentinel for the next case.
define internal void @show(ptr %label) {
entry:
  call i32 (ptr, ...) @printf(ptr @fmt.label, ptr %label)
  br label %loop

loop:
  %i = phi i64 [ 0, %entry ], [ %next, %loop ]
  %p = getelementptr inbounds [16 x i32], ptr @buf, i64 0, i64 %i
  %w = load i32, ptr %p, align 4
  call i32 (ptr, ...) @printf(ptr @fmt.word, i32 %w)
  %next = add nuw nsw i64 %i, 1
  %done = icmp eq i64 %next, 16
  br i1 %done, label %exit, label %loop

exit:
  call i32 @putchar(i32 10)
  call void @llvm.memset.p0.i64(ptr align 32 @buf, i8 -18, i64 64, i1 false)
  ret void
}

; All scalar forms, for the i-th entry of the tables. frexp stores the significand, then the exponent;
; ldexp stores the result of the intrinsic, then the one of the C library function.
define internal void @scalar(i64 %i) {
  %frexp.f64.ptr = getelementptr inbounds double, ptr @fin.f64, i64 %i
  %frexp.f64.in = load double, ptr %frexp.f64.ptr, align 8
  %frexp.f64 = call { double, i32 } @llvm.frexp.f64.i32(double %frexp.f64.in)
  %frexp.f64.sig = extractvalue { double, i32 } %frexp.f64, 0
  %frexp.f64.exp = extractvalue { double, i32 } %frexp.f64, 1
  store double %frexp.f64.sig, ptr @buf, align 8
  store i32 %frexp.f64.exp, ptr getelementptr inbounds (i8, ptr @buf, i64 8), align 4
  call void @show(ptr @l.frexp.f64)

  %frexp.f32.ptr = getelementptr inbounds float, ptr @fin.f32, i64 %i
  %frexp.f32.in = load float, ptr %frexp.f32.ptr, align 4
  %frexp.f32 = call { float, i32 } @llvm.frexp.f32.i32(float %frexp.f32.in)
  %frexp.f32.sig = extractvalue { float, i32 } %frexp.f32, 0
  %frexp.f32.exp = extractvalue { float, i32 } %frexp.f32, 1
  store float %frexp.f32.sig, ptr @buf, align 4
  store i32 %frexp.f32.exp, ptr getelementptr inbounds (i8, ptr @buf, i64 4), align 4
  call void @show(ptr @l.frexp.f32)

  %ldexp.f64.ptr = getelementptr inbounds double, ptr @ldexp.f64, i64 %i
  %ldexp.f64.in = load double, ptr %ldexp.f64.ptr, align 8
  %ldexp.f64.expptr = getelementptr inbounds i32, ptr @ldexp.f64.exp, i64 %i
  %ldexp.f64.exp = load i32, ptr %ldexp.f64.expptr, align 4
  %ldexp.f64 = call double @llvm.ldexp.f64.i32(double %ldexp.f64.in, i32 %ldexp.f64.exp)
  %ldexp.f64.libc = call double @ldexp(double %ldexp.f64.in, i32 %ldexp.f64.exp)
  store double %ldexp.f64, ptr @buf, align 8
  store double %ldexp.f64.libc, ptr getelementptr inbounds (i8, ptr @buf, i64 8), align 8
  call void @show(ptr @l.ldexp.f64)

  %ldexp.f32.ptr = getelementptr inbounds float, ptr @ldexp.f32, i64 %i
  %ldexp.f32.in = load float, ptr %ldexp.f32.ptr, align 4
  %ldexp.f32.expptr = getelementptr inbounds i32, ptr @ldexp.f32.exp, i64 %i
  %ldexp.f32.exp = load i32, ptr %ldexp.f32.expptr, align 4
  %ldexp.f32 = call float @llvm.ldexp.f32.i32(float %ldexp.f32.in, i32 %ldexp.f32.exp)
  %ldexp.f32.libc = call float @ldexpf(float %ldexp.f32.in, i32 %ldexp.f32.exp)
  store float %ldexp.f32, ptr @buf, align 4
  store float %ldexp.f32.libc, ptr getelementptr inbounds (i8, ptr @buf, i64 4), align 4
  call void @show(ptr @l.ldexp.f32)
  ret void
}

define i32 @main() #0 {
entry:
  call void @llvm.memset.p0.i64(ptr align 32 @buf, i8 -18, i64 64, i1 false)
  br label %loop

loop:
  %i = phi i64 [ 0, %entry ], [ %next, %loop ]
  call void @scalar(i64 %i)
  %next = add nuw nsw i64 %i, 1
  %done = icmp eq i64 %next, 8
  br i1 %done, label %vectors, label %loop

vectors:
  ; Only the significand is shown: LLVM 22 miscompiles the exponents for x86-64, so the native
  ; reference is wrong. The v4f64 form below shows both.
  %v1 = load <2 x double>, ptr getelementptr inbounds (double, ptr @fin.f64, i64 4), align 8
  %s2 = call { <2 x double>, <2 x i32> } @llvm.frexp.v2f64.v2i32(<2 x double> %v1)
  %m3 = extractvalue { <2 x double>, <2 x i32> } %s2, 0
  store <2 x double> %m3, ptr @buf, align 8
  call void @show(ptr @l.frexp.v2f64)

  %v5 = load <2 x double>, ptr getelementptr inbounds (double, ptr @ldexp.f64, i64 4), align 8
  %e6 = load <2 x i32>, ptr getelementptr inbounds (i32, ptr @ldexp.f64.exp, i64 4), align 4
  %v7 = call <2 x double> @llvm.ldexp.v2f64.v2i32(<2 x double> %v5, <2 x i32> %e6)
  store <2 x double> %v7, ptr @buf, align 8
  call void @show(ptr @l.ldexp.v2f64)

  %v8 = load <4 x double>, ptr @fin.f64, align 8
  %s9 = call { <4 x double>, <4 x i32> } @llvm.frexp.v4f64.v4i32(<4 x double> %v8)
  %m10 = extractvalue { <4 x double>, <4 x i32> } %s9, 0
  %e11 = extractvalue { <4 x double>, <4 x i32> } %s9, 1
  store <4 x double> %m10, ptr @buf, align 8
  store <4 x i32> %e11, ptr getelementptr inbounds (i8, ptr @buf, i64 32), align 4
  call void @show(ptr @l.frexp.v4f64)

  %v12 = load <4 x double>, ptr @ldexp.f64, align 8
  %e13 = load <4 x i32>, ptr @ldexp.f64.exp, align 4
  %v14 = call <4 x double> @llvm.ldexp.v4f64.v4i32(<4 x double> %v12, <4 x i32> %e13)
  store <4 x double> %v14, ptr @buf, align 8
  call void @show(ptr @l.ldexp.v4f64)

  %v15 = load <4 x double>, ptr getelementptr inbounds (double, ptr @fin.f64, i64 4), align 8
  %s16 = call { <4 x double>, <4 x i32> } @llvm.frexp.v4f64.v4i32(<4 x double> %v15)
  %m17 = extractvalue { <4 x double>, <4 x i32> } %s16, 0
  %e18 = extractvalue { <4 x double>, <4 x i32> } %s16, 1
  store <4 x double> %m17, ptr @buf, align 8
  store <4 x i32> %e18, ptr getelementptr inbounds (i8, ptr @buf, i64 32), align 4
  call void @show(ptr @l.frexp.v4f64)

  %v19 = load <4 x double>, ptr getelementptr inbounds (double, ptr @ldexp.f64, i64 4), align 8
  %e20 = load <4 x i32>, ptr getelementptr inbounds (i32, ptr @ldexp.f64.exp, i64 4), align 4
  %v21 = call <4 x double> @llvm.ldexp.v4f64.v4i32(<4 x double> %v19, <4 x i32> %e20)
  store <4 x double> %v21, ptr @buf, align 8
  call void @show(ptr @l.ldexp.v4f64)

  %v22 = load <4 x float>, ptr getelementptr inbounds (float, ptr @fin.f32, i64 4), align 4
  %s23 = call { <4 x float>, <4 x i32> } @llvm.frexp.v4f32.v4i32(<4 x float> %v22)
  %m24 = extractvalue { <4 x float>, <4 x i32> } %s23, 0
  %e25 = extractvalue { <4 x float>, <4 x i32> } %s23, 1
  store <4 x float> %m24, ptr @buf, align 4
  store <4 x i32> %e25, ptr getelementptr inbounds (i8, ptr @buf, i64 16), align 4
  call void @show(ptr @l.frexp.v4f32)

  %v26 = load <4 x float>, ptr getelementptr inbounds (float, ptr @ldexp.f32, i64 4), align 4
  %e27 = load <4 x i32>, ptr getelementptr inbounds (i32, ptr @ldexp.f32.exp, i64 4), align 4
  %v28 = call <4 x float> @llvm.ldexp.v4f32.v4i32(<4 x float> %v26, <4 x i32> %e27)
  store <4 x float> %v28, ptr @buf, align 4
  call void @show(ptr @l.ldexp.v4f32)

  %v29 = load <8 x float>, ptr @fin.f32, align 4
  %s30 = call { <8 x float>, <8 x i32> } @llvm.frexp.v8f32.v8i32(<8 x float> %v29)
  %m31 = extractvalue { <8 x float>, <8 x i32> } %s30, 0
  %e32 = extractvalue { <8 x float>, <8 x i32> } %s30, 1
  store <8 x float> %m31, ptr @buf, align 4
  store <8 x i32> %e32, ptr getelementptr inbounds (i8, ptr @buf, i64 32), align 4
  call void @show(ptr @l.frexp.v8f32)

  %v33 = load <8 x float>, ptr @ldexp.f32, align 4
  %e34 = load <8 x i32>, ptr @ldexp.f32.exp, align 4
  %v35 = call <8 x float> @llvm.ldexp.v8f32.v8i32(<8 x float> %v33, <8 x i32> %e34)
  store <8 x float> %v35, ptr @buf, align 4
  call void @show(ptr @l.ldexp.v8f32)

  ; The exponent of an infinity or a nan is unspecified, so only the significand is shown.
  %v36 = load <4 x double>, ptr @nonfin.f64, align 8
  %s37 = call { <4 x double>, <4 x i32> } @llvm.frexp.v4f64.v4i32(<4 x double> %v36)
  %m38 = extractvalue { <4 x double>, <4 x i32> } %s37, 0
  store <4 x double> %m38, ptr @buf, align 8
  call void @show(ptr @l.frexp.nonfinite.f64)

  %v39 = load <4 x float>, ptr @nonfin.f32, align 4
  %s40 = call { <4 x float>, <4 x i32> } @llvm.frexp.v4f32.v4i32(<4 x float> %v39)
  %m41 = extractvalue { <4 x float>, <4 x i32> } %s40, 0
  store <4 x float> %m41, ptr @buf, align 4
  call void @show(ptr @l.frexp.nonfinite.f32)

  ret i32 0
}

; Without AVX, llvm.frexp.v4f64.v4i32 is split into two v2f64 halves, on which the x86 backend of
; LLVM 22 crashes.
attributes #0 = { "target-features"="+avx" }
