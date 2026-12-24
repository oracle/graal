# GraalOS

This GraalVM can be used to build GraalApps for GraalOS.

To build a GraalApp, point `JAVA_HOME` at this GraalVM, and add the option `-H:+GraalOS` to the native-image commandline.
This is currently an experimental option, so `-H:+UnlockExperimentalVMOptions` is also needed.

This can also be done by sourcing the script `$JAVA_HOME/lib/graalos/build-env.sh`.

## Building C and C++ Applications with CMake

Set `JAVA_HOME` to this GraalVM installation and select the toolchain for your target.
For example, to build with software control-flow integrity (SWCFI), run:

```shell
cmake -S . -B build \
    -DCMAKE_TOOLCHAIN_FILE="$JAVA_HOME/lib/toolchains/musl-swcfi/lib/cmake/toolchain.cmake"
cmake --build build
```

Use a separate build directory for each variant (`musl-swcfi`, `musl-hwcfi`, or `musl-nocfi`).
CMake detects Clang and its compile features from the selected wrappers.
On Linux, the packaged musl loader runs dynamic `try_run()` probes and CTest executable targets by default.
To use a different runner, set `CMAKE_CROSSCOMPILING_EMULATOR` at configuration time.
For example, pass `-DCMAKE_CROSSCOMPILING_EMULATOR:STRING='cmake;-E;env;--'` to launch executables directly on a compatible Linux host.
