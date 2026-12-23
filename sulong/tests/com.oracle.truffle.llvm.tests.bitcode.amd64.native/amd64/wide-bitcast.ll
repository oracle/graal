; Regression coverage for bitcasts between vectors and wide integers. clang emits them when it keeps
; a 256-bit vector in an i256, or splits one into its two i128 lanes. Every input byte is distinct, so
; that a wrong lane or byte order shows up in the output.

target datalayout = "e-m:e-p270:32:32-p271:32:32-p272:64:64-i64:64-i128:128-f80:128-n8:16:32:64-S128"
target triple = "x86_64-unknown-linux-gnu"

@buf = internal global [16 x i32] zeroinitializer, align 32
@in = internal global [8 x i32] [i32 u0x00010203, i32 u0x84858687, i32 u0x08090A0B, i32 u0x8C8D8E8F, i32 u0x10111213, i32 u0x94959697, i32 u0x18191A1B, i32 u0x9C9D9E9F], align 32

@fmt.label = private unnamed_addr constant [4 x i8] c"%s:\00", align 1
@fmt.word = private unnamed_addr constant [6 x i8] c" %08x\00", align 1
@l.v8i32.to.i256 = private unnamed_addr constant [14 x i8] c"v8i32.to.i256\00", align 1
@l.v4i64.to.i256 = private unnamed_addr constant [14 x i8] c"v4i64.to.i256\00", align 1
@l.v8f32.to.i256 = private unnamed_addr constant [14 x i8] c"v8f32.to.i256\00", align 1
@l.v4f64.to.i256 = private unnamed_addr constant [14 x i8] c"v4f64.to.i256\00", align 1
@l.i256.to.v8i32 = private unnamed_addr constant [14 x i8] c"i256.to.v8i32\00", align 1
@l.i256.to.v4i64 = private unnamed_addr constant [14 x i8] c"i256.to.v4i64\00", align 1
@l.i256.to.v8f32 = private unnamed_addr constant [14 x i8] c"i256.to.v8f32\00", align 1
@l.i256.to.v4f64 = private unnamed_addr constant [14 x i8] c"i256.to.v4f64\00", align 1
@l.v8i32.roundtrip = private unnamed_addr constant [16 x i8] c"v8i32.roundtrip\00", align 1
@l.v4i64.roundtrip = private unnamed_addr constant [16 x i8] c"v4i64.roundtrip\00", align 1
@l.v8f32.roundtrip = private unnamed_addr constant [16 x i8] c"v8f32.roundtrip\00", align 1
@l.v4f64.roundtrip = private unnamed_addr constant [16 x i8] c"v4f64.roundtrip\00", align 1
@l.v8i32.lanes = private unnamed_addr constant [12 x i8] c"v8i32.lanes\00", align 1
@l.v4i64.lanes = private unnamed_addr constant [12 x i8] c"v4i64.lanes\00", align 1
@l.v8f32.lanes = private unnamed_addr constant [12 x i8] c"v8f32.lanes\00", align 1
@l.v4f64.lanes = private unnamed_addr constant [12 x i8] c"v4f64.lanes\00", align 1
@l.v4i32.roundtrip = private unnamed_addr constant [16 x i8] c"v4i32.roundtrip\00", align 1
@l.v2i64.roundtrip = private unnamed_addr constant [16 x i8] c"v2i64.roundtrip\00", align 1
@l.v4f32.roundtrip = private unnamed_addr constant [16 x i8] c"v4f32.roundtrip\00", align 1
@l.v2f64.roundtrip = private unnamed_addr constant [16 x i8] c"v2f64.roundtrip\00", align 1
@l.v8f32.to.v32i8 = private unnamed_addr constant [15 x i8] c"v8f32.to.v32i8\00", align 1
@l.v8f32.to.v4i64 = private unnamed_addr constant [15 x i8] c"v8f32.to.v4i64\00", align 1
@l.v4f64.to.v8f32 = private unnamed_addr constant [15 x i8] c"v4f64.to.v8f32\00", align 1
@l.v4i64.to.v8i32 = private unnamed_addr constant [15 x i8] c"v4i64.to.v8i32\00", align 1
@l.i64.to.v2f32 = private unnamed_addr constant [13 x i8] c"i64.to.v2f32\00", align 1
@l.double.to.v2f32 = private unnamed_addr constant [16 x i8] c"double.to.v2f32\00", align 1

declare i32 @printf(ptr, ...)
declare i32 @putchar(i32)
declare void @llvm.memset.p0.i64(ptr, i8, i64, i1)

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

  ; Vector -> i256: the first lane ends up in the least significant bits.
  %v21 = load <8 x i32>, ptr @in, align 32
  %v22 = bitcast <8 x i32> %v21 to i256
  store i256 %v22, ptr @buf, align 16
  call void @show(ptr @l.v8i32.to.i256)

  %v23 = load <4 x i64>, ptr @in, align 32
  %v24 = bitcast <4 x i64> %v23 to i256
  store i256 %v24, ptr @buf, align 16
  call void @show(ptr @l.v4i64.to.i256)

  %v25 = load <8 x float>, ptr @in, align 32
  %v26 = bitcast <8 x float> %v25 to i256
  store i256 %v26, ptr @buf, align 16
  call void @show(ptr @l.v8f32.to.i256)

  %v27 = load <4 x double>, ptr @in, align 32
  %v28 = bitcast <4 x double> %v27 to i256
  store i256 %v28, ptr @buf, align 16
  call void @show(ptr @l.v4f64.to.i256)

  ; i256 -> vector, of a value that did not come from a vector.
  %v29 = load i256, ptr @in, align 16
  %v30 = lshr i256 %v29, 64
  %v31 = bitcast i256 %v30 to <8 x i32>
  store <8 x i32> %v31, ptr @buf, align 32
  call void @show(ptr @l.i256.to.v8i32)

  %v32 = load i256, ptr @in, align 16
  %v33 = lshr i256 %v32, 64
  %v34 = bitcast i256 %v33 to <4 x i64>
  store <4 x i64> %v34, ptr @buf, align 32
  call void @show(ptr @l.i256.to.v4i64)

  %v35 = load i256, ptr @in, align 16
  %v36 = lshr i256 %v35, 64
  %v37 = bitcast i256 %v36 to <8 x float>
  store <8 x float> %v37, ptr @buf, align 32
  call void @show(ptr @l.i256.to.v8f32)

  %v38 = load i256, ptr @in, align 16
  %v39 = lshr i256 %v38, 64
  %v40 = bitcast i256 %v39 to <4 x double>
  store <4 x double> %v40, ptr @buf, align 32
  call void @show(ptr @l.i256.to.v4f64)

  ; Round trips.
  %v41 = load <8 x i32>, ptr @in, align 32
  %v42 = bitcast <8 x i32> %v41 to i256
  %v43 = bitcast i256 %v42 to <8 x i32>
  store <8 x i32> %v43, ptr @buf, align 32
  call void @show(ptr @l.v8i32.roundtrip)

  %v44 = load <4 x i64>, ptr @in, align 32
  %v45 = bitcast <4 x i64> %v44 to i256
  %v46 = bitcast i256 %v45 to <4 x i64>
  store <4 x i64> %v46, ptr @buf, align 32
  call void @show(ptr @l.v4i64.roundtrip)

  %v47 = load <8 x float>, ptr @in, align 32
  %v48 = bitcast <8 x float> %v47 to i256
  %v49 = bitcast i256 %v48 to <8 x float>
  store <8 x float> %v49, ptr @buf, align 32
  call void @show(ptr @l.v8f32.roundtrip)

  %v50 = load <4 x double>, ptr @in, align 32
  %v51 = bitcast <4 x double> %v50 to i256
  %v52 = bitcast i256 %v51 to <4 x double>
  store <4 x double> %v52, ptr @buf, align 32
  call void @show(ptr @l.v4f64.roundtrip)

  ; Splitting a vector into its 128-bit lanes.
  %v53 = load <8 x i32>, ptr @in, align 32
  %v54 = bitcast <8 x i32> %v53 to <2 x i128>
  %v55 = extractelement <2 x i128> %v54, i64 1
  %v56 = extractelement <2 x i128> %v54, i64 0
  store i128 %v55, ptr @buf, align 16
  store i128 %v56, ptr getelementptr inbounds (i8, ptr @buf, i64 16), align 16
  call void @show(ptr @l.v8i32.lanes)

  %v57 = load <4 x i64>, ptr @in, align 32
  %v58 = bitcast <4 x i64> %v57 to <2 x i128>
  %v59 = extractelement <2 x i128> %v58, i64 1
  %v60 = extractelement <2 x i128> %v58, i64 0
  store i128 %v59, ptr @buf, align 16
  store i128 %v60, ptr getelementptr inbounds (i8, ptr @buf, i64 16), align 16
  call void @show(ptr @l.v4i64.lanes)

  %v61 = load <8 x float>, ptr @in, align 32
  %v62 = bitcast <8 x float> %v61 to <2 x i128>
  %v63 = extractelement <2 x i128> %v62, i64 1
  %v64 = extractelement <2 x i128> %v62, i64 0
  store i128 %v63, ptr @buf, align 16
  store i128 %v64, ptr getelementptr inbounds (i8, ptr @buf, i64 16), align 16
  call void @show(ptr @l.v8f32.lanes)

  %v65 = load <4 x double>, ptr @in, align 32
  %v66 = bitcast <4 x double> %v65 to <2 x i128>
  %v67 = extractelement <2 x i128> %v66, i64 1
  %v68 = extractelement <2 x i128> %v66, i64 0
  store i128 %v67, ptr @buf, align 16
  store i128 %v68, ptr getelementptr inbounds (i8, ptr @buf, i64 16), align 16
  call void @show(ptr @l.v4f64.lanes)

  ; 128-bit round trips.
  %v69 = load <4 x i32>, ptr @in, align 16
  %v70 = bitcast <4 x i32> %v69 to i128
  %v71 = bitcast i128 %v70 to <4 x i32>
  store <4 x i32> %v71, ptr @buf, align 16
  call void @show(ptr @l.v4i32.roundtrip)

  %v72 = load <2 x i64>, ptr @in, align 16
  %v73 = bitcast <2 x i64> %v72 to i128
  %v74 = bitcast i128 %v73 to <2 x i64>
  store <2 x i64> %v74, ptr @buf, align 16
  call void @show(ptr @l.v2i64.roundtrip)

  %v75 = load <4 x float>, ptr @in, align 16
  %v76 = bitcast <4 x float> %v75 to i128
  %v77 = bitcast i128 %v76 to <4 x float>
  store <4 x float> %v77, ptr @buf, align 16
  call void @show(ptr @l.v4f32.roundtrip)

  %v78 = load <2 x double>, ptr @in, align 16
  %v79 = bitcast <2 x double> %v78 to i128
  %v80 = bitcast i128 %v79 to <2 x double>
  store <2 x double> %v80, ptr @buf, align 16
  call void @show(ptr @l.v2f64.roundtrip)

  ; Reinterpreting lanes, and scalars as vectors.
  %v81 = load <8 x float>, ptr @in, align 32
  %v82 = bitcast <8 x float> %v81 to <32 x i8>
  store <32 x i8> %v82, ptr @buf, align 32
  call void @show(ptr @l.v8f32.to.v32i8)

  %v83 = load <8 x float>, ptr @in, align 32
  %v84 = bitcast <8 x float> %v83 to <4 x i64>
  store <4 x i64> %v84, ptr @buf, align 32
  call void @show(ptr @l.v8f32.to.v4i64)

  %v85 = load <4 x double>, ptr @in, align 32
  %v86 = bitcast <4 x double> %v85 to <8 x float>
  store <8 x float> %v86, ptr @buf, align 32
  call void @show(ptr @l.v4f64.to.v8f32)

  %v87 = load <4 x i64>, ptr @in, align 32
  %v88 = bitcast <4 x i64> %v87 to <8 x i32>
  store <8 x i32> %v88, ptr @buf, align 32
  call void @show(ptr @l.v4i64.to.v8i32)

  %v89 = load i64, ptr @in, align 32
  %v90 = bitcast i64 %v89 to <2 x float>
  store <2 x float> %v90, ptr @buf, align 32
  call void @show(ptr @l.i64.to.v2f32)

  %v91 = load double, ptr @in, align 32
  %v92 = bitcast double %v91 to <2 x float>
  store <2 x float> %v92, ptr @buf, align 32
  call void @show(ptr @l.double.to.v2f32)

  ret i32 0
}
