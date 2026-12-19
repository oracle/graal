# Eigen + Ceres validation harness (manual)

End-to-end validation for the AVX/AVX2/FMA work: a CMake superbuild that compiles
[Eigen](https://eigen.tuxfamily.org) 3.4.0 and [Ceres Solver](http://ceres-solver.org) 2.2.0 from
source with the Sulong bootstrap toolchain and runs their own unit-test suites under `lli`.

**This is not part of any gate.** It is a manual harness, run by hand when the AVX intrinsic
paths change. It takes roughly two hours, downloads and builds two third-party projects, and
needs a Linux x86-64 host. The tests that run in CI are the `mx unittest` suites instead:

- `com.oracle.truffle.llvm.tests.sulongavx2fma.native` — the per-intrinsic differential tests
- `com.oracle.truffle.llvm.tests.inlineasm.native` — `cpuid`/`xgetbv`/`vzeroupper` inline assembly

Those run as part of `mx unittest SulongSuite` and need no separate job.

## Running it

```bash
export JAVA_HOME=/path/to/jvmci-jdk
mx --primary-suite-path sulong build
./sulong/tests/avx-fma-eigen-ceres/run-tests.sh
```

Optional environment: `MX`, `SULONG_DIR`, `BUILD_PARALLEL`, `CTEST_PARALLEL`, and `SKIP_MKL` to
skip the MKL-backed variant.

## What it covers

Two variants:

- **`bitcode`** — pure-bitcode Eigen + Ceres. This is what exercises the 256-bit AVX2/FMA packet
  paths (Eigen's `packetmath` and `vectorization_logic`) and Ceres' dense linear algebra.
- **`mkl`** — Ceres re-run with `LAPACK=ON`, binding Intel MKL's `libmkl_rt.so` from bitcode
  through Sulong's native interface. Skipped cleanly when MKL is not present.

A CMake toolchain file declares a cross-compile whose `CROSSCOMPILING_EMULATOR` is `lli`, so every
`add_test` runs on the Sulong LLVM runtime; `sulong-add-test-shim.cmake` covers the two `add_test`
signatures that otherwise suppress the emulator prepend. `ctest --output-junit` XML is written to
`build-*/test-reports/`.

Last run: Eigen 77/77 and Ceres 84/84 under `lli` in the `bitcode` variant, Ceres 84/84 in the
`mkl` variant, 2h03m56s on an `ubuntu-latest` runner.
