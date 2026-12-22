; Regression coverage for llvm.masked.load and llvm.masked.store of i32, float and double vectors,
; with mixed masks and with widths that are not a power of two. The vectorizers emit the latter for
; the remainder of a loop.

target datalayout = "e-m:e-p270:32:32-p271:32:32-p272:64:64-i64:64-i128:128-f80:128-n8:16:32:64-S128"
target triple = "x86_64-unknown-linux-gnu"

@buf = internal global [16 x i32] zeroinitializer, align 32
@in.i32 = internal global [8 x i32] [i32 1, i32 -2, i32 3, i32 -4, i32 5, i32 -6, i32 7, i32 -8], align 32
@in.f32 = internal global [8 x float] [float 1.5, float -2.5, float -0.0, float 4.5, float 0x7FF8002000000000, float -6.5, float 0x7FF0000000000000, float 8.5], align 32
@in.f64 = internal global [8 x double] [double 1.5, double -2.5, double -0.0, double 4.5, double 0x7FF8000000000001, double -6.5, double 0x7FF0000000000000, double 8.5], align 32

@fmt.label = private unnamed_addr constant [4 x i8] c"%s:\00", align 1
@fmt.word = private unnamed_addr constant [6 x i8] c" %08x\00", align 1
@l.load.v8i32 = private unnamed_addr constant [11 x i8] c"load.v8i32\00", align 1
@l.load.v4i32 = private unnamed_addr constant [11 x i8] c"load.v4i32\00", align 1
@l.load.v7i32 = private unnamed_addr constant [11 x i8] c"load.v7i32\00", align 1
@l.load.v8f32 = private unnamed_addr constant [11 x i8] c"load.v8f32\00", align 1
@l.load.v4f32 = private unnamed_addr constant [11 x i8] c"load.v4f32\00", align 1
@l.load.v5f32 = private unnamed_addr constant [11 x i8] c"load.v5f32\00", align 1
@l.load.v4f64 = private unnamed_addr constant [11 x i8] c"load.v4f64\00", align 1
@l.load.v3f64 = private unnamed_addr constant [11 x i8] c"load.v3f64\00", align 1
@l.load.none = private unnamed_addr constant [10 x i8] c"load.none\00", align 1
@l.store.none = private unnamed_addr constant [11 x i8] c"store.none\00", align 1
@l.store.v8i32 = private unnamed_addr constant [12 x i8] c"store.v8i32\00", align 1
@l.store.v4i32 = private unnamed_addr constant [12 x i8] c"store.v4i32\00", align 1
@l.store.v7i32 = private unnamed_addr constant [12 x i8] c"store.v7i32\00", align 1
@l.store.v8f32 = private unnamed_addr constant [12 x i8] c"store.v8f32\00", align 1
@l.store.v4f32 = private unnamed_addr constant [12 x i8] c"store.v4f32\00", align 1
@l.store.v5f32 = private unnamed_addr constant [12 x i8] c"store.v5f32\00", align 1
@l.store.v4f64 = private unnamed_addr constant [12 x i8] c"store.v4f64\00", align 1
@l.store.v3f64 = private unnamed_addr constant [12 x i8] c"store.v3f64\00", align 1
@l.signmask.load = private unnamed_addr constant [14 x i8] c"signmask.load\00", align 1
@l.signmask.store = private unnamed_addr constant [15 x i8] c"signmask.store\00", align 1

declare i32 @printf(ptr, ...)
declare i32 @putchar(i32)
declare void @llvm.memset.p0.i64(ptr, i8, i64, i1)
declare <8 x i32> @llvm.masked.load.v8i32.p0(ptr, <8 x i1>, <8 x i32>)
declare void @llvm.masked.store.v8i32.p0(<8 x i32>, ptr, <8 x i1>)
declare <4 x i32> @llvm.masked.load.v4i32.p0(ptr, <4 x i1>, <4 x i32>)
declare void @llvm.masked.store.v4i32.p0(<4 x i32>, ptr, <4 x i1>)
declare <7 x i32> @llvm.masked.load.v7i32.p0(ptr, <7 x i1>, <7 x i32>)
declare void @llvm.masked.store.v7i32.p0(<7 x i32>, ptr, <7 x i1>)
declare <8 x float> @llvm.masked.load.v8f32.p0(ptr, <8 x i1>, <8 x float>)
declare void @llvm.masked.store.v8f32.p0(<8 x float>, ptr, <8 x i1>)
declare <4 x float> @llvm.masked.load.v4f32.p0(ptr, <4 x i1>, <4 x float>)
declare void @llvm.masked.store.v4f32.p0(<4 x float>, ptr, <4 x i1>)
declare <5 x float> @llvm.masked.load.v5f32.p0(ptr, <5 x i1>, <5 x float>)
declare void @llvm.masked.store.v5f32.p0(<5 x float>, ptr, <5 x i1>)
declare <4 x double> @llvm.masked.load.v4f64.p0(ptr, <4 x i1>, <4 x double>)
declare void @llvm.masked.store.v4f64.p0(<4 x double>, ptr, <4 x i1>)
declare <3 x double> @llvm.masked.load.v3f64.p0(ptr, <3 x i1>, <3 x double>)
declare void @llvm.masked.store.v3f64.p0(<3 x double>, ptr, <3 x i1>)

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

  ; Disabled lanes of a load come from the pass-through operand.
  %v1 = call <8 x i32> @llvm.masked.load.v8i32.p0(ptr align 4 @in.i32, <8 x i1> <i1 true, i1 false, i1 true, i1 true, i1 false, i1 false, i1 false, i1 true>, <8 x i32> <i32 100, i32 101, i32 102, i32 103, i32 104, i32 105, i32 106, i32 107>)
  store <8 x i32> %v1, ptr @buf, align 4
  call void @show(ptr @l.load.v8i32)

  %v2 = call <4 x i32> @llvm.masked.load.v4i32.p0(ptr align 4 @in.i32, <4 x i1> <i1 false, i1 true, i1 true, i1 false>, <4 x i32> <i32 100, i32 101, i32 102, i32 103>)
  store <4 x i32> %v2, ptr @buf, align 4
  call void @show(ptr @l.load.v4i32)

  %v3 = call <7 x i32> @llvm.masked.load.v7i32.p0(ptr align 4 @in.i32, <7 x i1> <i1 false, i1 true, i1 false, i1 true, i1 true, i1 false, i1 true>, <7 x i32> <i32 100, i32 101, i32 102, i32 103, i32 104, i32 105, i32 106>)
  store <7 x i32> %v3, ptr @buf, align 4
  call void @show(ptr @l.load.v7i32)

  %v4 = call <8 x float> @llvm.masked.load.v8f32.p0(ptr align 4 @in.f32, <8 x i1> <i1 true, i1 false, i1 true, i1 true, i1 false, i1 false, i1 false, i1 true>, <8 x float> <float 100.0, float 101.0, float 102.0, float 103.0, float 104.0, float 105.0, float 106.0, float 107.0>)
  store <8 x float> %v4, ptr @buf, align 4
  call void @show(ptr @l.load.v8f32)

  %v5 = call <4 x float> @llvm.masked.load.v4f32.p0(ptr align 4 @in.f32, <4 x i1> <i1 false, i1 true, i1 true, i1 false>, <4 x float> <float 100.0, float 101.0, float 102.0, float 103.0>)
  store <4 x float> %v5, ptr @buf, align 4
  call void @show(ptr @l.load.v4f32)

  %v6 = call <5 x float> @llvm.masked.load.v5f32.p0(ptr align 4 @in.f32, <5 x i1> <i1 true, i1 false, i1 false, i1 true, i1 true>, <5 x float> <float 100.0, float 101.0, float 102.0, float 103.0, float 104.0>)
  store <5 x float> %v6, ptr @buf, align 4
  call void @show(ptr @l.load.v5f32)

  %v7 = call <4 x double> @llvm.masked.load.v4f64.p0(ptr align 8 @in.f64, <4 x i1> <i1 false, i1 true, i1 true, i1 false>, <4 x double> <double 100.0, double 101.0, double 102.0, double 103.0>)
  store <4 x double> %v7, ptr @buf, align 8
  call void @show(ptr @l.load.v4f64)

  %v8 = call <3 x double> @llvm.masked.load.v3f64.p0(ptr align 8 @in.f64, <3 x i1> <i1 true, i1 false, i1 true>, <3 x double> <double 100.0, double 101.0, double 102.0>)
  store <3 x double> %v8, ptr @buf, align 8
  call void @show(ptr @l.load.v3f64)

  ; The memory behind disabled lanes is not accessed at all.
  %v9 = call <4 x float> @llvm.masked.load.v4f32.p0(ptr align 4 null, <4 x i1> zeroinitializer, <4 x float> <float 100.0, float 101.0, float 102.0, float 103.0>)
  store <4 x float> %v9, ptr @buf, align 4
  call void @show(ptr @l.load.none)

  call void @llvm.masked.store.v4f32.p0(<4 x float> <float 100.0, float 101.0, float 102.0, float 103.0>, ptr align 4 null, <4 x i1> zeroinitializer)
  call void @show(ptr @l.store.none)

  ; A store leaves the memory behind disabled lanes, and past the end of the vector, untouched.
  %v10 = load <8 x i32>, ptr @in.i32, align 4
  call void @llvm.masked.store.v8i32.p0(<8 x i32> %v10, ptr align 4 @buf, <8 x i1> <i1 true, i1 false, i1 true, i1 true, i1 false, i1 false, i1 false, i1 true>)
  call void @show(ptr @l.store.v8i32)

  %v11 = load <4 x i32>, ptr @in.i32, align 4
  call void @llvm.masked.store.v4i32.p0(<4 x i32> %v11, ptr align 4 @buf, <4 x i1> <i1 false, i1 true, i1 true, i1 false>)
  call void @show(ptr @l.store.v4i32)

  %v12 = load <7 x i32>, ptr @in.i32, align 4
  call void @llvm.masked.store.v7i32.p0(<7 x i32> %v12, ptr align 4 @buf, <7 x i1> <i1 false, i1 true, i1 false, i1 true, i1 true, i1 false, i1 true>)
  call void @show(ptr @l.store.v7i32)

  %v13 = load <8 x float>, ptr @in.f32, align 4
  call void @llvm.masked.store.v8f32.p0(<8 x float> %v13, ptr align 4 @buf, <8 x i1> <i1 true, i1 false, i1 true, i1 true, i1 false, i1 false, i1 false, i1 true>)
  call void @show(ptr @l.store.v8f32)

  %v14 = load <4 x float>, ptr @in.f32, align 4
  call void @llvm.masked.store.v4f32.p0(<4 x float> %v14, ptr align 4 @buf, <4 x i1> <i1 false, i1 true, i1 true, i1 false>)
  call void @show(ptr @l.store.v4f32)

  %v15 = load <5 x float>, ptr @in.f32, align 4
  call void @llvm.masked.store.v5f32.p0(<5 x float> %v15, ptr align 4 @buf, <5 x i1> <i1 true, i1 false, i1 false, i1 true, i1 true>)
  call void @show(ptr @l.store.v5f32)

  %v16 = load <4 x double>, ptr @in.f64, align 8
  call void @llvm.masked.store.v4f64.p0(<4 x double> %v16, ptr align 8 @buf, <4 x i1> <i1 false, i1 true, i1 true, i1 false>)
  call void @show(ptr @l.store.v4f64)

  %v17 = load <3 x double>, ptr @in.f64, align 8
  call void @llvm.masked.store.v3f64.p0(<3 x double> %v17, ptr align 8 @buf, <3 x i1> <i1 true, i1 false, i1 true>)
  call void @show(ptr @l.store.v3f64)

  ; The mask is usually computed, e.g. from the sign bits of an integer vector.
  %v18 = load <8 x i32>, ptr @in.i32, align 4
  %m19 = icmp slt <8 x i32> %v18, zeroinitializer
  %v20 = call <8 x float> @llvm.masked.load.v8f32.p0(ptr align 4 @in.f32, <8 x i1> %m19, <8 x float> zeroinitializer)
  store <8 x float> %v20, ptr @buf, align 4
  call void @show(ptr @l.signmask.load)

  call void @llvm.masked.store.v8f32.p0(<8 x float> %v20, ptr align 4 @buf, <8 x i1> %m19)
  call void @show(ptr @l.signmask.store)

  ret i32 0
}
