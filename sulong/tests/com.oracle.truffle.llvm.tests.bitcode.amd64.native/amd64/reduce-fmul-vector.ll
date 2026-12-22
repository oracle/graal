; Regression coverage for llvm.vector.reduce.fmul. There is no builtin for it, and the vectorizer only
; emits it for a reassociable product. Without the reassoc flag, as here, the lanes have to be
; multiplied in order, beginning with the start value.

target datalayout = "e-m:e-p270:32:32-p271:32:32-p272:64:64-i64:64-i128:128-f80:128-n8:16:32:64-S128"
target triple = "x86_64-unknown-linux-gnu"

@buf = internal global [16 x i32] zeroinitializer, align 32
; exact products
@exact.f32 = internal global [8 x float] [float 2.0, float 0.5, float 4.0, float 0.25, float 8.0, float 0.125, float -16.0, float 3.0], align 32
@exact.f64 = internal global [4 x double] [double 3.0, double -1.0, double 7.0, double 2.0], align 32
; the product overflows or underflows only if the lanes are multiplied in order
@order.f32 = internal global [8 x float] [float 0x4630000000000000, float 0x39B0000000000000, float 0x39B0000000000000, float 0x4630000000000000, float 1.0, float 1.0, float 3.0, float 1.0], align 32
@order.f64 = internal global [4 x double] [double 0x7E70000000000000, double 0x0170000000000000, double 0x0170000000000000, double 3.0], align 32
; every multiplication rounds
@round.f32 = internal global [8 x float] [float 0x3FB99999A0000000, float 0x3FC99999A0000000, float 0x3FD3333340000000, float 0x3FD99999A0000000, float 0x3FE6666660000000, float 0x3FF19999A0000000, float 0x4000CCCCC0000000, float 0x4008CCCCC0000000], align 32
@round.f64 = internal global [4 x double] [double 0.1, double 0.7, double 1.1, double 2.3], align 32

@fmt.label = private unnamed_addr constant [4 x i8] c"%s:\00", align 1
@fmt.word = private unnamed_addr constant [6 x i8] c" %08x\00", align 1
@l.exact.v4f32 = private unnamed_addr constant [12 x i8] c"exact.v4f32\00", align 1
@l.order.v4f32 = private unnamed_addr constant [12 x i8] c"order.v4f32\00", align 1
@l.round.v4f32 = private unnamed_addr constant [12 x i8] c"round.v4f32\00", align 1
@l.exact.v8f32 = private unnamed_addr constant [12 x i8] c"exact.v8f32\00", align 1
@l.order.v8f32 = private unnamed_addr constant [12 x i8] c"order.v8f32\00", align 1
@l.round.v8f32 = private unnamed_addr constant [12 x i8] c"round.v8f32\00", align 1
@l.exact.v2f64 = private unnamed_addr constant [12 x i8] c"exact.v2f64\00", align 1
@l.order.v2f64 = private unnamed_addr constant [12 x i8] c"order.v2f64\00", align 1
@l.round.v2f64 = private unnamed_addr constant [12 x i8] c"round.v2f64\00", align 1
@l.exact.v4f64 = private unnamed_addr constant [12 x i8] c"exact.v4f64\00", align 1
@l.order.v4f64 = private unnamed_addr constant [12 x i8] c"order.v4f64\00", align 1
@l.round.v4f64 = private unnamed_addr constant [12 x i8] c"round.v4f64\00", align 1

declare i32 @printf(ptr, ...)
declare i32 @putchar(i32)
declare void @llvm.memset.p0.i64(ptr, i8, i64, i1)
declare float @llvm.vector.reduce.fmul.v4f32(float, <4 x float>)
declare float @llvm.vector.reduce.fmul.v8f32(float, <8 x float>)
declare double @llvm.vector.reduce.fmul.v2f64(double, <2 x double>)
declare double @llvm.vector.reduce.fmul.v4f64(double, <4 x double>)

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

define i32 @main() {
  call void @llvm.memset.p0.i64(ptr align 32 @buf, i8 -18, i64 64, i1 false)

  %v336 = load <4 x float>, ptr @exact.f32, align 4
  %v337 = call float @llvm.vector.reduce.fmul.v4f32(float 1.0, <4 x float> %v336)
  store float %v337, ptr @buf, align 4
  call void @show(ptr @l.exact.v4f32)

  %v338 = load <4 x float>, ptr @exact.f32, align 4
  %v339 = call float @llvm.vector.reduce.fmul.v4f32(float -0.0, <4 x float> %v338)
  store float %v339, ptr @buf, align 4
  call void @show(ptr @l.exact.v4f32)

  %v340 = load <4 x float>, ptr @exact.f32, align 4
  %v341 = call float @llvm.vector.reduce.fmul.v4f32(float 2.5, <4 x float> %v340)
  store float %v341, ptr @buf, align 4
  call void @show(ptr @l.exact.v4f32)

  %v342 = load <4 x float>, ptr @order.f32, align 4
  %v343 = call float @llvm.vector.reduce.fmul.v4f32(float 0x4630000000000000, <4 x float> %v342)
  store float %v343, ptr @buf, align 4
  call void @show(ptr @l.order.v4f32)

  %v344 = load <4 x float>, ptr @round.f32, align 4
  %v345 = call float @llvm.vector.reduce.fmul.v4f32(float 1.0, <4 x float> %v344)
  store float %v345, ptr @buf, align 4
  call void @show(ptr @l.round.v4f32)

  %v346 = load <8 x float>, ptr @exact.f32, align 4
  %v347 = call float @llvm.vector.reduce.fmul.v8f32(float 1.0, <8 x float> %v346)
  store float %v347, ptr @buf, align 4
  call void @show(ptr @l.exact.v8f32)

  %v348 = load <8 x float>, ptr @exact.f32, align 4
  %v349 = call float @llvm.vector.reduce.fmul.v8f32(float -0.0, <8 x float> %v348)
  store float %v349, ptr @buf, align 4
  call void @show(ptr @l.exact.v8f32)

  %v350 = load <8 x float>, ptr @exact.f32, align 4
  %v351 = call float @llvm.vector.reduce.fmul.v8f32(float 2.5, <8 x float> %v350)
  store float %v351, ptr @buf, align 4
  call void @show(ptr @l.exact.v8f32)

  %v352 = load <8 x float>, ptr @order.f32, align 4
  %v353 = call float @llvm.vector.reduce.fmul.v8f32(float 0x4630000000000000, <8 x float> %v352)
  store float %v353, ptr @buf, align 4
  call void @show(ptr @l.order.v8f32)

  %v354 = load <8 x float>, ptr @round.f32, align 4
  %v355 = call float @llvm.vector.reduce.fmul.v8f32(float 1.0, <8 x float> %v354)
  store float %v355, ptr @buf, align 4
  call void @show(ptr @l.round.v8f32)

  %v356 = load <2 x double>, ptr @exact.f64, align 8
  %v357 = call double @llvm.vector.reduce.fmul.v2f64(double 1.0, <2 x double> %v356)
  store double %v357, ptr @buf, align 8
  call void @show(ptr @l.exact.v2f64)

  %v358 = load <2 x double>, ptr @exact.f64, align 8
  %v359 = call double @llvm.vector.reduce.fmul.v2f64(double -0.0, <2 x double> %v358)
  store double %v359, ptr @buf, align 8
  call void @show(ptr @l.exact.v2f64)

  %v360 = load <2 x double>, ptr @exact.f64, align 8
  %v361 = call double @llvm.vector.reduce.fmul.v2f64(double 2.5, <2 x double> %v360)
  store double %v361, ptr @buf, align 8
  call void @show(ptr @l.exact.v2f64)

  %v362 = load <2 x double>, ptr @order.f64, align 8
  %v363 = call double @llvm.vector.reduce.fmul.v2f64(double 0x7E70000000000000, <2 x double> %v362)
  store double %v363, ptr @buf, align 8
  call void @show(ptr @l.order.v2f64)

  %v364 = load <2 x double>, ptr @round.f64, align 8
  %v365 = call double @llvm.vector.reduce.fmul.v2f64(double 1.0, <2 x double> %v364)
  store double %v365, ptr @buf, align 8
  call void @show(ptr @l.round.v2f64)

  %v366 = load <4 x double>, ptr @exact.f64, align 8
  %v367 = call double @llvm.vector.reduce.fmul.v4f64(double 1.0, <4 x double> %v366)
  store double %v367, ptr @buf, align 8
  call void @show(ptr @l.exact.v4f64)

  %v368 = load <4 x double>, ptr @exact.f64, align 8
  %v369 = call double @llvm.vector.reduce.fmul.v4f64(double -0.0, <4 x double> %v368)
  store double %v369, ptr @buf, align 8
  call void @show(ptr @l.exact.v4f64)

  %v370 = load <4 x double>, ptr @exact.f64, align 8
  %v371 = call double @llvm.vector.reduce.fmul.v4f64(double 2.5, <4 x double> %v370)
  store double %v371, ptr @buf, align 8
  call void @show(ptr @l.exact.v4f64)

  %v372 = load <4 x double>, ptr @order.f64, align 8
  %v373 = call double @llvm.vector.reduce.fmul.v4f64(double 0x7E70000000000000, <4 x double> %v372)
  store double %v373, ptr @buf, align 8
  call void @show(ptr @l.order.v4f64)

  %v374 = load <4 x double>, ptr @round.f64, align 8
  %v375 = call double @llvm.vector.reduce.fmul.v4f64(double 1.0, <4 x double> %v374)
  store double %v375, ptr @buf, align 8
  call void @show(ptr @l.round.v4f64)

  ret i32 0
}
