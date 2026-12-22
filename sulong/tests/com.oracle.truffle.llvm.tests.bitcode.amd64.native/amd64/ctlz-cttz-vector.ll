; Regression coverage for llvm.ctlz and llvm.cttz on 256-bit vectors. They are written out here because
; clang lowers a loop over __builtin_clz or __builtin_ctz to the scalar intrinsics when the target has
; no vector instruction for them.

target datalayout = "e-m:e-p270:32:32-p271:32:32-p272:64:64-i64:64-i128:128-f80:128-n8:16:32:64-S128"
target triple = "x86_64-unknown-linux-gnu"

@buf = internal global [16 x i32] zeroinitializer, align 32
@in.i8 = internal global [32 x i8] [i8 0, i8 1, i8 2, i8 3, i8 7, i8 8, i8 15, i8 16, i8 31, i8 32, i8 63, i8 64, i8 127, i8 -1, i8 -2, i8 -128, i8 -127, i8 4, i8 6, i8 12, i8 20, i8 40, i8 48, i8 80, i8 96, i8 112, i8 -64, i8 -32, i8 -16, i8 -8, i8 -4, i8 5], align 32
@in.i16 = internal global [16 x i16] [i16 0, i16 1, i16 2, i16 3, i16 255, i16 256, i16 -32768, i16 -1, i16 128, i16 512, i16 1024, i16 24, i16 4096, i16 8192, i16 16384, i16 -2], align 32
@in.i32 = internal global [8 x i32] [i32 0, i32 1, i32 6, i32 65535, i32 65536, i32 2147483647, i32 -2147483648, i32 -256], align 32
@in.i64 = internal global [4 x i64] [i64 0, i64 1, i64 4294967296, i64 -9223372036854775808], align 32

@fmt.label = private unnamed_addr constant [4 x i8] c"%s:\00", align 1
@fmt.word = private unnamed_addr constant [6 x i8] c" %08x\00", align 1
@l.ctlz.v32i8 = private unnamed_addr constant [11 x i8] c"ctlz.v32i8\00", align 1
@l.ctlz.v16i16 = private unnamed_addr constant [12 x i8] c"ctlz.v16i16\00", align 1
@l.ctlz.v8i32 = private unnamed_addr constant [11 x i8] c"ctlz.v8i32\00", align 1
@l.ctlz.v4i64 = private unnamed_addr constant [11 x i8] c"ctlz.v4i64\00", align 1
@l.cttz.v32i8 = private unnamed_addr constant [11 x i8] c"cttz.v32i8\00", align 1
@l.cttz.v16i16 = private unnamed_addr constant [12 x i8] c"cttz.v16i16\00", align 1
@l.cttz.v8i32 = private unnamed_addr constant [11 x i8] c"cttz.v8i32\00", align 1
@l.cttz.v4i64 = private unnamed_addr constant [11 x i8] c"cttz.v4i64\00", align 1
@l.ctlz.nonzero = private unnamed_addr constant [13 x i8] c"ctlz.nonzero\00", align 1
@l.cttz.nonzero = private unnamed_addr constant [13 x i8] c"cttz.nonzero\00", align 1

declare i32 @printf(ptr, ...)
declare i32 @putchar(i32)
declare void @llvm.memset.p0.i64(ptr, i8, i64, i1)
declare <32 x i8> @llvm.ctlz.v32i8(<32 x i8>, i1 immarg)
declare <16 x i16> @llvm.ctlz.v16i16(<16 x i16>, i1 immarg)
declare <8 x i32> @llvm.ctlz.v8i32(<8 x i32>, i1 immarg)
declare <4 x i64> @llvm.ctlz.v4i64(<4 x i64>, i1 immarg)
declare <32 x i8> @llvm.cttz.v32i8(<32 x i8>, i1 immarg)
declare <16 x i16> @llvm.cttz.v16i16(<16 x i16>, i1 immarg)
declare <8 x i32> @llvm.cttz.v8i32(<8 x i32>, i1 immarg)
declare <4 x i64> @llvm.cttz.v4i64(<4 x i64>, i1 immarg)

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

  ; The result for a zero lane is the lane width, unless the flag says that it is poison.
  %v314 = load <32 x i8>, ptr @in.i8, align 32
  %v315 = call <32 x i8> @llvm.ctlz.v32i8(<32 x i8> %v314, i1 false)
  store <32 x i8> %v315, ptr @buf, align 32
  call void @show(ptr @l.ctlz.v32i8)

  %v316 = load <16 x i16>, ptr @in.i16, align 32
  %v317 = call <16 x i16> @llvm.ctlz.v16i16(<16 x i16> %v316, i1 false)
  store <16 x i16> %v317, ptr @buf, align 32
  call void @show(ptr @l.ctlz.v16i16)

  %v318 = load <8 x i32>, ptr @in.i32, align 32
  %v319 = call <8 x i32> @llvm.ctlz.v8i32(<8 x i32> %v318, i1 false)
  store <8 x i32> %v319, ptr @buf, align 32
  call void @show(ptr @l.ctlz.v8i32)

  %v320 = load <4 x i64>, ptr @in.i64, align 32
  %v321 = call <4 x i64> @llvm.ctlz.v4i64(<4 x i64> %v320, i1 false)
  store <4 x i64> %v321, ptr @buf, align 32
  call void @show(ptr @l.ctlz.v4i64)

  %v322 = load <32 x i8>, ptr @in.i8, align 32
  %v323 = call <32 x i8> @llvm.cttz.v32i8(<32 x i8> %v322, i1 false)
  store <32 x i8> %v323, ptr @buf, align 32
  call void @show(ptr @l.cttz.v32i8)

  %v324 = load <16 x i16>, ptr @in.i16, align 32
  %v325 = call <16 x i16> @llvm.cttz.v16i16(<16 x i16> %v324, i1 false)
  store <16 x i16> %v325, ptr @buf, align 32
  call void @show(ptr @l.cttz.v16i16)

  %v326 = load <8 x i32>, ptr @in.i32, align 32
  %v327 = call <8 x i32> @llvm.cttz.v8i32(<8 x i32> %v326, i1 false)
  store <8 x i32> %v327, ptr @buf, align 32
  call void @show(ptr @l.cttz.v8i32)

  %v328 = load <4 x i64>, ptr @in.i64, align 32
  %v329 = call <4 x i64> @llvm.cttz.v4i64(<4 x i64> %v328, i1 false)
  store <4 x i64> %v329, ptr @buf, align 32
  call void @show(ptr @l.cttz.v4i64)

  ; All lanes are non-zero.
  %v330 = load <8 x i32>, ptr @in.i32, align 32
  %v331 = or <8 x i32> %v330, <i32 4, i32 4, i32 4, i32 4, i32 4, i32 4, i32 4, i32 4>
  %v332 = call <8 x i32> @llvm.ctlz.v8i32(<8 x i32> %v331, i1 true)
  store <8 x i32> %v332, ptr @buf, align 32
  call void @show(ptr @l.ctlz.nonzero)

  %v333 = load <8 x i32>, ptr @in.i32, align 32
  %v334 = or <8 x i32> %v333, <i32 4, i32 4, i32 4, i32 4, i32 4, i32 4, i32 4, i32 4>
  %v335 = call <8 x i32> @llvm.cttz.v8i32(<8 x i32> %v334, i1 true)
  store <8 x i32> %v335, ptr @buf, align 32
  call void @show(ptr @l.cttz.nonzero)

  ret i32 0
}
