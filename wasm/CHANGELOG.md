# GraalVM WebAssembly (GraalWasm) Changelog

This changelog summarizes major changes to the WebAssembly engine implemented in GraalVM (GraalWasm).

## Version 25.7

* Added support for [WebAssembly JS String Builtins](https://github.com/WebAssembly/js-string-builtins) (`wasm:js-string`) and imported string constants.
* The GraalWasm native standalones now target `x86-64-v3` on AMD64, `apple-m1` on macOS AArch64, and `armv8-a` on other AArch64 platforms.

## Version 25.6

* GraalWasm contexts now enforce single-threaded access. Concurrent WebAssembly execution must use separate polyglot contexts.

## Version 25.4.4

* Implemented the [Tail Call](https://github.com/WebAssembly/tail-call) proposal. This feature is enabled by default and can be disabled with the experimental option `--wasm.TailCalls=false`. The feature comes with an optimization that transforms direct recursive calls (functions calling themselves) into loops. This optimization is enabled by default and can be disabled with the experimental option `--wasm.TailCallLoops=false`.

## Version 25.3.4

* Implemented support for the [branch hinting](https://github.com/WebAssembly/branch-hinting) custom section, allowing GraalWasm to use `if` and `br_if` likelihood hints for optimized code generation.
* Implemented the `table64` part of the [Memory64](https://github.com/WebAssembly/memory64/blob/main/proposals/memory64/Overview.md) proposal. This feature can be enabled with the option `--wasm.Memory64`.
* Implemented the [Wide Arithmetic](https://github.com/WebAssembly/wide-arithmetic) proposal, adding `i64.add128`, `i64.sub128`, `i64.mul_wide_s`, and `i64.mul_wide_u`. This feature is disabled by default and can be enabled with the experimental option `--wasm.WideArithmetic=true`.

## Version 25.1.3

* Adopted a bytecode-handler-based design for the WebAssembly interpreter, improving interpreted performance on Native Image.
* Implemented the [exception handling](https://github.com/WebAssembly/exception-handling) proposal. This feature is enabled by default and can be disabled with the experimental option `wasm.Exceptions=false`.
* Implemented the [legacy exception handling](https://github.com/WebAssembly/exception-handling/tree/main/proposals/exception-handling/legacy) proposal. This feature is disabled by default and can be enabled independently with the experimental option `wasm.LegacyExceptions=true`.
* Implemented the [typed function references](https://github.com/WebAssembly/function-references) proposal. This feature is enabled by default and can be disabled with the experimental option `wasm.TypedFunctionReferences=false`.
* Enabled the standardized features [Extended Constant Expressions](https://github.com/WebAssembly/extended-const/blob/master/proposals/extended-const/Overview.md), [Multiple Memories](https://github.com/WebAssembly/multi-memory/blob/master/proposals/multi-memory/Overview.md), and [Relaxed SIMD](https://github.com/WebAssembly/relaxed-simd/tree/main/proposals/relaxed-simd) by default.
* Implemented the [GC proposal](https://github.com/WebAssembly/gc) proposal. This feature is enabled by default and can be disabled with the experimental option `wasm.GC=false`.

## Version 25.0.0

* BREAKING: Changed Context.eval of _wasm_ sources to return a compiled, but not yet instantiated, module object instead of the module instance.
  To instantiate the module, you have to call `newInstance()` on the module object now, e.g.:
  ```java
  Context c = Context.create();
  Source wasmSource = Source.newBuilder...;
  Value module = c.eval(wasmSource);
  Value instance = module.newInstance(); // < 25.0: c.eval(wasmSource)
  ```
  This change enables modules to be instantiated multiple times—and run independently—within the same context. Previously, each module could only be instantiated once per context.
  `newInstance()` optionally also accepts an import object, similar to the JS WebAssembly API, as well as other modules to be linked together with the module.
  The previous behavior can still be restored with the experimental option `--wasm.EvalReturnsInstance=true`.
  Note: Modules instantiated using `module.newInstance()` are not accessible via `context.getBindings("wasm")`, unlike modules instantiated using `context.eval` when using `--wasm.EvalReturnsInstance=true`.
* BREAKING: Exports are no longer exposed as direct members of the module instance.
  Use the `exports` member of the module instance to access its exports, e.g:.
  ```java
  Value mainFunction = instance.getMember("exports").getMember("main"); // < 25.0: instance.getMember("main")
  ```
  This aligns with the JS WebAssembly API and allows other members to be introduced on the module instance without potential name clashes.
  More information about these API changes and examples can be found in the [GraalWasm Polyglot API Migration Guide](docs/user/GraalWasmAPIMigration.md) and the [Readme](docs/user/README.md).
* Implemented support for editing primitive values during debugging. Fixed several debugger-related issues.
* Added an implementation of the [SIMD](https://github.com/WebAssembly/simd) proposal using the JDK's Vector API. This improves peak performance when running WebAssembly code which makes heavy use of the new instructions in the SIMD proposal. This new implementation is always used in native image. On the JVM, it is opt-in and requires setting `--add-modules=jdk.incubator.vector`. Use of the incubating Vector API will result in the following warning message being printed to stderr:
  ```
  WARNING: Using incubator modules: jdk.incubator.vector
  ```

## Version 24.2.0

* Updated developer metadata of Maven artifacts.
* Deprecated the `--wasm.AsyncParsingBinarySize` and `--wasm.AsyncParsingStackSize` options. These options no longer have any effect and will be removed in a future release.
* Implemented the [Relaxed SIMD](https://github.com/WebAssembly/relaxed-simd) proposal. This feature can be enabled with the option `--wasm.RelaxedSIMD`.

## Version 24.1.0

* Implemented the [SIMD](https://github.com/WebAssembly/simd) proposal. This feature is enabled by default and can be disabled with the option `--wasm.SIMD=false`.
* Implemented `clock_res_get`, `fd_advise`, `fd_datasync`, `fd_fdstat_set_rights`, `fd_filestat_set_size`, `fd_pread`, `fd_pwrite`, `fd_readdir`, `fd_renumber`, `fd_sync` and `fd_tell` in `wasi_snapshot_preview1`.

## Version 23.1.0

* Implemented the [extended const expressions](https://github.com/WebAssembly/extended-const) proposal. The feature can be enabled with the option `--wasm.ExtendedConstExpressions=true`.

## Version 23.0.0

* Added experimental debugging support for DWARFv4. This enables debugging of C, C++, and Rust applications.
* Added experimental support for [Memory64](https://github.com/WebAssembly/memory64). The feature can be enabled with the option `--wasm.Memory64=true`.
* Implemented the [Bulk-Memory](https://github.com/WebAssembly/bulk-memory-operations) and [Reference-Types](https://github.com/WebAssembly/reference-types) proposal. They can be disabled with the option `--wasm.BulkMemoryAndRefTypes`.

## Version 22.3.0

* Implemented the [Multi-Value](https://github.com/WebAssembly/multi-value) proposal. It can be disabled with the
  option `--wasm.MultiValue=false`.
* Sign-Extension-Ops and Saturating-Float-To-Int conversions are now enabled by default.

## Version 22.1.0

* Changed the representation of WebAssembly control flow structures to a flat model. Loops and branches are now
  represented by jumps rather than separated AST nodes.

## Version 22.0.0

* Implemented the [Sign-Extension-Ops](https://github.com/WebAssembly/sign-extension-ops) proposal. It is available
  behind the experimental option `--wasm.SignExtensionOps`.
* GraalWasm adopted the new Frame API.

## Version 21.3.0

* (GR-32924) Added support for importing and exporting mutable globals to GraalWasm, as defined by the respective
  WebAssembly proposal:
  https://github.com/WebAssembly/mutable-global/blob/master/proposals/mutable-global/Overview.md
* (GR-26941) Moved the module-validation checks to an earlier stage, so that the module is completely validated during
  parsing, instead of being validated late, during linking and instantiation. All validation errors are now properly
  reported when `Context#eval` from the Polyglot API is invoked, and similarly when invoking `WebAssembly.validate` from
  the JS-WebAssembly Interface API.
* (GR-33183) Memory-access performance was improved by avoiding a branch due to a out-of-bounds check.
* (GR-32714) Loop-profiling in GraalWasm was made more accurate to enable more loop optimizations.
* (GR-33227) Changed the Interop objects in GraalWasm to allow object-caching in the JS-WebAssembly
  Interface: https://webassembly.github.io/spec/js-api/index.html#object-caches
* (GR-32356) Fixed a bug that caused an overflow during memory or table initialization.
* (GR-33296) Added notifications to JavaScript when the memory grows (i.e., when `mem_grow` instruction executes). This
  improves the compliance of the JS-WebAssembly Interface API.
* (GR-33333) Added support for `BigInt`-to-`i64` conversion in the JS-WebAssembly Interface API:
  https://github.com/WebAssembly/JS-BigInt-integration
* (GR-32590) Improved internal implementation of GraalWasm to make JS-WebAssembly Interface API more compliant.


