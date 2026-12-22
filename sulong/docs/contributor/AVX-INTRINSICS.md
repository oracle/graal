# Generic-IR AVX/AVX2/FMA intrinsic coverage

This document records which LLVM intrinsics Sulong must implement in order to execute AVX,
AVX2, and FMA code, and how that coverage is organized. The guiding principle is **completeness
with respect to what clang actually emits**: modern clang lowers almost every `<immintrin.h>`
operation — and every auto-vectorized loop — to *generic* LLVM IR rather than to `llvm.x86.*`
intrinsics, so the bulk of the work is making Sulong's generic vector paths correct at 256-bit
(and arbitrary) widths.

## What clang emits

Compiling AVX/AVX2/FMA code (`-mavx2 -mfma`, or `-march=haswell`) with clang 22 (the version
pinned by `sdk/mx.sdk/suite.py`) produces two kinds of vector operations:

1. **Generic LLVM IR** — plain vector `fadd`/`fmul`/`and`/`shl`/`icmp`, `shufflevector`,
   `select`, and the target-independent intrinsics `llvm.fma.*`, `llvm.fmuladd.*`,
   `llvm.sqrt.*`, `llvm.fabs.*`, `llvm.minnum/maxnum/minimum/maximum.*`,
   `llvm.ceil/floor/trunc/rint/nearbyint/round/roundeven.*`, `llvm.copysign.*`,
   `llvm.ctpop/ctlz/cttz.*`, `llvm.{s,u}{add,sub}.sat.*`, `llvm.abs/smax/smin/umax/umin.*`,
   `llvm.fshl/fshr.*`, `llvm.is.fpclass.*`, and `llvm.vector.reduce.*`. This is the vast
   majority of the vector work and is entirely width-parametric in the IR: the same intrinsic
   name appears at `v4f32`, `v8f32`, `v2f64`, `v4f64`, etc., differing only in the `<N x T>`
   suffix.
2. **`llvm.x86.*` residue** — operations whose semantics have *no* generic-IR equivalent and
   so need a dedicated node each: the x86 min/max NaN/second-operand rule
   (`llvm.x86.*.min/max.*`), the SSE4.1/AVX rounding-mode-immediate forms
   (`llvm.x86.*.round.*`), approximate reciprocal square root (`llvm.x86.*.rsqrt.*`), and the
   packed conversions and horizontal/blend/pack forms covered below.

   How large this residue is depends entirely on whether the source calls `_mm256_*`
   intrinsics by hand. Measured against clang 22's `avxintrin.h` / `avx2intrin.h` /
   `fmaintrin.h` (389 public intrinsics, probed by compiling a call to each one):

   - 250 of the 389 lower to generic IR only and need no `llvm.x86.*` node at all;
   - the remaining 139 require 135 distinct `llvm.x86.*` names, of which this runtime
     implements 22. The 113 unimplemented ones are dominated by the packed shifts
     (`ps{ll,rl,ra}{,i,v}`, 26), `ptest`/`vtest`/`movmsk` (18), `maskload`/`maskstore` (16)
     and the gathers (16). Each resolves to `LLVMX86_MissingBuiltin`, which throws
     `LLVMUnsupportedException` if and when the call is executed.

   Ordinary vectorised C/C++ — code that just gets compiled with `-mavx2 -mfma` and relies on
   the loop/SLP vectoriser, which is what Eigen and Ceres are — emits **no** `llvm.x86.*` at
   all. That is why completing the width-generic paths, rather than accumulating `llvm.x86.*`
   special cases, is the approach taken here.

## Dispatch model: length-generic by construction

All generic intrinsics are routed through two width-parametric dispatch paths in
`BasicNodeFactory`, so that any vector length is handled by a single implementation with no
per-width special cases:

- **`getTypedLLVMBuiltin`** parses an intrinsic name with `TYPED_INTRINSIC_PATTERN`
  (`^llvm\.(?<op>[a-z0-9.]+)\.(?<type>(v(?<vlen>[0-9]+))?(?<ptype>[if][0-9]+))`), extracting
  the operation, element type, and optional vector length, then calls
  **`getBuiltinFactory(op, kind)`** to obtain a `TypedBuiltinFactory`. The factory's
  `vector`/`vector1`/`vector2`/`vector3` variants supply a scalar node factory *and* a vector
  node factory; the vector factory receives the parsed length. Scalar per-lane nodes are reused
  across widths by wrapping them in the generic `LLVMVectorUnaryNode` / `LLVMVectorArithmeticNode`
  adapters.
- **`matchVectorOp`** handles the horizontal reductions (`llvm.vector.reduce.*`) with
  `VECTOR_INTRINSIC_PATTERN`, again width-parametric.

Adding coverage therefore means adding a `getBuiltinFactory` case (and, where no vector node
existed, a width-generic vector node that mirrors the scalar semantics per lane) rather than
enumerating widths.

## Covered generic intrinsics

The following generic intrinsics execute at scalar and at every vector width. Entries marked
**(width)** gained their length-generic vector path in this effort; the rest were already
length-generic.

| Family | Intrinsics | Semantics / implementation |
|---|---|---|
| Fused multiply-add | `llvm.fma.*` | Fused single rounding via `Math.fma` per lane — bit-exact vs native. |
| Multiply-add | `llvm.fmuladd.*` | Decomposed mul+add (fusion is optional for `fmuladd`; see note). |
| Square root | `llvm.sqrt.*` | `Math.sqrt` per lane. |
| Exponent | **(new)** `llvm.frexp.*`, `llvm.ldexp.*` | Exact, including subnormal numbers and signed zeros. Unlike the other families, only the scalar, `v4f32`, `v8f32`, `v2f64`, and `v4f64` forms are supported. |
| Absolute value | `llvm.fabs.*`, `llvm.abs.*` | Sign-bit clear / integer abs. |
| Rounding | `llvm.ceil/floor/rint.*`, **(width)** `llvm.trunc.*`, `llvm.nearbyint.*`, `llvm.roundeven.*`, `llvm.round.*` | See "Rounding contracts". |
| IEEE min/max | **(width)** `llvm.minimum.*` / `llvm.maximum.*` | IEEE-754-2019: propagate NaN, order −0<+0. `Math.min`/`Math.max` match exactly. |
| Numeric min/max | `llvm.maxnum.*`, **(width)** `llvm.minnum.*` | Return the non-NaN operand (see divergence note). |
| Copy sign | **(width)** `llvm.copysign.*` | `Math.copySign` per lane — bit-exact, incl. sign of zero and NaN magnitude. |
| Bit counting | **(width)** `llvm.ctpop.*` / `llvm.ctlz.*` / `llvm.cttz.*` | Per-lane `Integer/Long.bitCount` / `numberOfLeadingZeros` / `numberOfTrailingZeros`; the ctlz/cttz `is_zero_poison` flag is dropped (Sulong returns the full bit width for a zero lane). |
| Saturating integer | **(width)** `llvm.{s,u}add.sat.*` / `llvm.{s,u}sub.sat.*` | Clamp to the element type's range; one length-generic factory over `LLVMSimpleArithmeticPrimitive` covers all element types and widths. |
| Integer min/max | `llvm.smax/smin/umax/umin.*` | Already length-generic. |
| Funnel shift | `llvm.fshl/fshr.*` | Already length-generic. |
| FP classification | `llvm.is.fpclass.*` | Already length-generic (`vector2`). |
| Masked memory access | **(new)** `llvm.masked.load.*`, `llvm.masked.store.*` | `i32`, `float`, and `double` elements. The memory behind a disabled lane is not accessed. |
| Reductions | `llvm.vector.reduce.{add,mul,and,or,xor,fadd,fmax,smax,smin,umax,umin}.*`, **(new)** `.fmin`, `.fmul` | `matchVectorOp`; fmin mirrors fmax (NaN-skipping), fmul is the ordered product with a start operand. |

### Rounding contracts

The rounding intrinsics differ only in their tie-breaking and rounding-mode behavior, and it is
easy to get them subtly wrong:

- `llvm.trunc` — toward zero.
- `llvm.ceil` / `llvm.floor` — toward +∞ / −∞.
- `llvm.round` — round half **away from zero**, independent of the rounding mode.
  Implemented as `rint(x)` with an explicit half-away override, *not* `Math.round` (which is
  round-half-**up**, so `Math.round(-2.5) == -2` whereas `llvm.round(-2.5)` must be `-3`).
- `llvm.roundeven` — round half **to even**, independent of the mode: exactly `Math.rint`.
- `llvm.rint` — honor the current rounding mode (default: nearest-ties-to-even).
- `llvm.nearbyint` — `rint` without raising the inexact exception. Sulong does not track FP
  exception flags, so it is identical to `rint` and reuses its factory verbatim.

### Note on `llvm.fmuladd`

The `fmuladd` cases decompose into separate multiply and add nodes. This is spec-legal (fusion
is optional for `fmuladd`, unlike `fma`), but results can differ from native hardware (which
fuses) by up to 1 ulp per operation. `llvm.fma`, by contrast, is contractually fused and is
implemented with `Math.fma` so that it is bit-identical to native.

### Documented divergences

- **`minnum`/`maxnum` on signed zero and NaN-vs-NaN.** Sulong computes these with
  `Math.min`/`Math.max` on the non-NaN lanes, which orders −0 below +0; the x86
  `vminps`/`vmaxps`-based lowering instead returns the *second* operand for equal-magnitude
  zeros (and for NaN operands before the NaN-fixup). The results therefore agree on distinct
  finite lanes and on NaN-vs-number, but may differ in the sign of a ±0 result. Differential
  tests for these two intrinsics deliberately avoid ±0-only and NaN-vs-NaN lanes. (The IEEE
  `minimum`/`maximum` intrinsics have no such divergence and *are* tested on those edges.)
- **`llvm.x86.*.rsqrt.*`** is an *approximation*: hardware guarantees only
  |relative error| ≤ 1.5×2⁻¹². It is implemented as `(float)(1.0 / Math.sqrt(x))`.
  The tests print whether a finite result is within this bound instead of printing the result.
  Only the special cases, such as zeros and infinities, are compared with native bit for bit.

## `llvm.x86.*` residue

These have no generic-IR equivalent and are implemented as dedicated nodes:

| Intrinsic | Node |
|---|---|
| `llvm.x86.{sse,sse2,avx}.{min,max}.{ps,pd}[.256]` | `LLVMX86_VectorMathNode` (128- and 256-bit min/max with the x86 second-operand NaN rule). |
| `llvm.x86.{sse41,avx}.round.{ps,pd}[.256]` | round with 4-bit rounding-mode immediate (`_MM_FROUND_*`: nearest/floor/ceil/trunc). |
| `llvm.x86.{sse,avx}.rsqrt.ps[.256]` | approximate reciprocal square root (see divergence note). |
| `llvm.x86.sse41.blendv{ps,pd}`, `llvm.x86.avx.blendv.{ps,pd}.256`, `llvm.x86.{sse41,avx2}.pblendvb` | `LLVMX86_VectorBlendvNode` and `LLVMX86_VectorPblendvbNode` (select by the sign bit of each mask lane). |
| `llvm.x86.{sse41,avx2}.packusdw` | `LLVMX86_VectorPackusdwNode` (unsigned saturation, separately for each 128-bit lane). |
| `llvm.x86.{sse3,avx}.addsub.{ps,pd}[.256]` | `LLVMX86_VectorAddSubNode` (subtract in the even lanes, add in the odd lanes). |
| `llvm.x86.{sse3,avx}.hadd.{ps,pd}[.256]`, `llvm.x86.{ssse3,avx2}.phadd.{d,w}[.128]` | `LLVMX86_VectorHorizontalAddFloatNode` and `LLVMX86_VectorHorizontalAddNode` (separately for each 128-bit lane). |
| `llvm.x86.sse2.cvt[t]{ps,pd}2dq`, `llvm.x86.avx.cvt[t].{ps,pd}2dq.256`, `llvm.x86.sse2.cvtpd2ps`, `llvm.x86.avx.cvt.pd2.ps.256` | `LLVMX86_ConversionNode` (packed conversions; an `i32` result that is out of range is `0x80000000`). |

## Differential test methodology

Coverage is verified by differential tests.
Each test is run natively to produce a reference (`ref.out`), and under Sulong.
The exit code and stdout must be identical.
The tests print raw bit patterns instead of checking their results, so that a different sign of a zero or a different NaN is visible too.

There are two groups of tests:

- C programs in _sulong/tests/com.oracle.truffle.llvm.tests.sulongavx2fma.native/avx2fma/intrinsics/_.
  They are compiled with `-mavx2 -mfma` at `-O1`, `-O2`, and `-O3`.
- LLVM IR in _sulong/tests/com.oracle.truffle.llvm.tests.bitcode.amd64.native/amd64/_.
  It covers operations that clang does not reliably emit from C: masked loads and stores, bitcasts to wide integers, `llvm.frexp` and `llvm.ldexp`, constrained FMA, vector `llvm.ctlz` and `llvm.cttz`, and `llvm.vector.reduce.fmul`.

To exercise a specific generic intrinsic at a chosen width **at every optimization level**, the C
tests prefer clang's `__builtin_elementwise_*` / `__builtin_reduce_*` builtins on
`vector_size(32)` types (e.g. `__builtin_elementwise_roundeven`,
`__builtin_elementwise_add_sat`, `__builtin_reduce_min`). Unlike loop-vectorizer pragmas, these
emit the exact intrinsic at the exact width regardless of `-O` level.
Inputs are `volatile` to block constant folding, and include edge values: NaN, ±0, ±∞, saturation boundaries, and exact halves.
Builtins whose availability is version-dependent are guarded with `__has_builtin`.

When you add a C test, check that the intrinsic is in the output of `clang -mavx2 -mfma -S -emit-llvm` at every level.
Clang replaces many `_mm256_*` intrinsics with generic IR, and vectorizes a loop only if it is profitable.
If the intrinsic is missing, write the test in LLVM IR.

These tests cover individual operations.
They do not replace running a complete library that is compiled with `-mavx2 -mfma`, such as Eigen.

## Related runtime gaps

Executing AVX bitcode also requires several non-intrinsic pieces, implemented alongside:

- CPUID emulation (`LLVMAMD64CpuidNode`) reports the AVX/AVX2/FMA/XSAVE/OSXSAVE feature bits,
  so that a guest doing its own `cpuid`-based dispatch selects the vector paths. Only levels
  whose intrinsics are actually implemented are advertised: SSSE3, SSE4.1 and SSE4.2 are
  deliberately left off, and leaf 0 reports a maximum basic leaf of `0Dh` so that the XSAVE
  state components implied by the XSAVE/OSXSAVE bits are enumerable at leaf `0Dh`.
- Note that `__builtin_cpu_supports` does **not** observe any of this. It reads the
  `__cpu_model` global, which `com.oracle.truffle.llvm.libraries.bitcode/src/builtin.c`
  defines as all zeros with no `__cpu_indicator_init`, so it reports no features regardless of
  the emulated CPUID. Only explicit `cpuid` / `__get_cpuid` inline assembly sees the bits.
  Implementing `__cpu_indicator_init` would be a separate change.
- `xgetbv` must be implemented in the inline-asm interpreter (`AsmFactory`); glibc probes it
  (the OSXSAVE gate) before trusting the CPUID AVX bit. The XCR0 value it reports
  (`LLVMAMD64XgetbvNode`) has to stay consistent with both the leaf 1 feature bits and the
  leaf `0Dh` enumeration.
- `vzeroupper` / `vzeroall` are accepted as no-ops, both as inline assembly (`AsmFactory`) and
  as the `llvm.x86.avx.vzeroupper` / `vzeroall` intrinsics. There is no YMM register state to
  clear and no SSE/AVX transition penalty to avoid, but guests emit them on the way out of AVX
  code, so they must execute rather than abort.
- By default, the Sulong toolchain launcher passes `-mno-sse3 -mno-avx` (`ClangLikeBase`), so that code is not compiled to these intrinsics unintentionally.
  An explicit option, such as `-mavx2`, overrides this because it follows the default options.
  To remove the default options, for example when you use `-march`, set the `SULONG_VECTORIZATION` environment variable to `avx2`, or to `sse4` to keep only `-mno-avx`.
