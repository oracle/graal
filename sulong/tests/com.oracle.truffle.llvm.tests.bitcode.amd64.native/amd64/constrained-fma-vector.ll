; Regression coverage for llvm.experimental.constrained.fma on vectors, which clang emits instead of
; llvm.fma under -ffp-model=strict. In the first lane, (1 + u) * (1 - u) - 1 is -u^2 if the operation
; is fused, and 0 if the product is rounded.

target datalayout = "e-m:e-p270:32:32-p271:32:32-p272:64:64-i64:64-i128:128-f80:128-n8:16:32:64-S128"
target triple = "x86_64-unknown-linux-gnu"

@buf = internal global [16 x i32] zeroinitializer, align 32
@a.f32 = internal global [8 x float] [float 0x3FF0000020000000, float 0x3FF0000020000000, float 1.5, float 2.0, float 3.0, float -4.0, float 0x3FF0000020000000, float 0x7FF0000000000000], align 32
@b.f32 = internal global [8 x float] [float 0x3FEFFFFFC0000000, float 0x3FEFFFFFC0000000, float 2.5, float 4.0, float 5.0, float 0.5, float 0x3FEFFFFFC0000000, float 1.0], align 32
@c.f32 = internal global [8 x float] [float -1.0, float 1.0, float 0.25, float 1.0, float -15.0, float 2.0, float -0.0, float 0xFFF0000000000000], align 32
@a.f64 = internal global [4 x double] [double 0x3FF0000000000001, double 1.5, double 3.0, double 0x3FF0000000000001], align 32
@b.f64 = internal global [4 x double] [double 0x3FEFFFFFFFFFFFFE, double 2.5, double 5.0, double 0x3FEFFFFFFFFFFFFE], align 32
@c.f64 = internal global [4 x double] [double -1.0, double 0.25, double -15.0, double 1.0], align 32

@fmt.label = private unnamed_addr constant [4 x i8] c"%s:\00", align 1
@fmt.word = private unnamed_addr constant [6 x i8] c" %08x\00", align 1
@l.fma.f32 = private unnamed_addr constant [8 x i8] c"fma.f32\00", align 1
@l.fma.v4f32 = private unnamed_addr constant [10 x i8] c"fma.v4f32\00", align 1
@l.fma.v8f32 = private unnamed_addr constant [10 x i8] c"fma.v8f32\00", align 1
@l.fma.f64 = private unnamed_addr constant [8 x i8] c"fma.f64\00", align 1
@l.fma.v2f64 = private unnamed_addr constant [10 x i8] c"fma.v2f64\00", align 1
@l.fma.v4f64 = private unnamed_addr constant [10 x i8] c"fma.v4f64\00", align 1

declare i32 @printf(ptr, ...)
declare i32 @putchar(i32)
declare void @llvm.memset.p0.i64(ptr, i8, i64, i1)
declare float @llvm.experimental.constrained.fma.f32(float, float, float, metadata, metadata)
declare <4 x float> @llvm.experimental.constrained.fma.v4f32(<4 x float>, <4 x float>, <4 x float>, metadata, metadata)
declare <8 x float> @llvm.experimental.constrained.fma.v8f32(<8 x float>, <8 x float>, <8 x float>, metadata, metadata)
declare double @llvm.experimental.constrained.fma.f64(double, double, double, metadata, metadata)
declare <2 x double> @llvm.experimental.constrained.fma.v2f64(<2 x double>, <2 x double>, <2 x double>, metadata, metadata)
declare <4 x double> @llvm.experimental.constrained.fma.v4f64(<4 x double>, <4 x double>, <4 x double>, metadata, metadata)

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

define i32 @main() #0 {
  call void @llvm.memset.p0.i64(ptr align 32 @buf, i8 -18, i64 64, i1 false)

  %a290 = load float, ptr @a.f32, align 4
  %b291 = load float, ptr @b.f32, align 4
  %c292 = load float, ptr @c.f32, align 4
  %v293 = call float @llvm.experimental.constrained.fma.f32(float %a290, float %b291, float %c292, metadata !"round.dynamic", metadata !"fpexcept.strict") #0
  store float %v293, ptr @buf, align 4
  call void @show(ptr @l.fma.f32)

  %a294 = load <4 x float>, ptr @a.f32, align 4
  %b295 = load <4 x float>, ptr @b.f32, align 4
  %c296 = load <4 x float>, ptr @c.f32, align 4
  %v297 = call <4 x float> @llvm.experimental.constrained.fma.v4f32(<4 x float> %a294, <4 x float> %b295, <4 x float> %c296, metadata !"round.dynamic", metadata !"fpexcept.strict") #0
  store <4 x float> %v297, ptr @buf, align 4
  call void @show(ptr @l.fma.v4f32)

  %a298 = load <8 x float>, ptr @a.f32, align 4
  %b299 = load <8 x float>, ptr @b.f32, align 4
  %c300 = load <8 x float>, ptr @c.f32, align 4
  %v301 = call <8 x float> @llvm.experimental.constrained.fma.v8f32(<8 x float> %a298, <8 x float> %b299, <8 x float> %c300, metadata !"round.dynamic", metadata !"fpexcept.strict") #0
  store <8 x float> %v301, ptr @buf, align 4
  call void @show(ptr @l.fma.v8f32)

  %a302 = load double, ptr @a.f64, align 8
  %b303 = load double, ptr @b.f64, align 8
  %c304 = load double, ptr @c.f64, align 8
  %v305 = call double @llvm.experimental.constrained.fma.f64(double %a302, double %b303, double %c304, metadata !"round.dynamic", metadata !"fpexcept.strict") #0
  store double %v305, ptr @buf, align 8
  call void @show(ptr @l.fma.f64)

  %a306 = load <2 x double>, ptr @a.f64, align 8
  %b307 = load <2 x double>, ptr @b.f64, align 8
  %c308 = load <2 x double>, ptr @c.f64, align 8
  %v309 = call <2 x double> @llvm.experimental.constrained.fma.v2f64(<2 x double> %a306, <2 x double> %b307, <2 x double> %c308, metadata !"round.dynamic", metadata !"fpexcept.strict") #0
  store <2 x double> %v309, ptr @buf, align 8
  call void @show(ptr @l.fma.v2f64)

  %a310 = load <4 x double>, ptr @a.f64, align 8
  %b311 = load <4 x double>, ptr @b.f64, align 8
  %c312 = load <4 x double>, ptr @c.f64, align 8
  %v313 = call <4 x double> @llvm.experimental.constrained.fma.v4f64(<4 x double> %a310, <4 x double> %b311, <4 x double> %c312, metadata !"round.dynamic", metadata !"fpexcept.strict") #0
  store <4 x double> %v313, ptr @buf, align 8
  call void @show(ptr @l.fma.v4f64)

  ret i32 0
}

attributes #0 = { strictfp }
