/*
 * Copyright (c) 2013, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package com.oracle.svm.core;

import static com.oracle.svm.core.SubstrateControlFlowIntegrity.Options.CFI;
import static com.oracle.svm.core.SubstrateOptions.OptimizationLevel.O2;
import static com.oracle.svm.core.SubstrateOptions.OptimizationLevel.O3;
import static com.oracle.svm.guest.staging.option.RuntimeOptionKey.RuntimeOptionKeyFlag.Immutable;
import static com.oracle.svm.guest.staging.option.RuntimeOptionKey.RuntimeOptionKeyFlag.RegisterForIsolateArgumentParser;
import static com.oracle.svm.guest.staging.option.RuntimeOptionKey.RuntimeOptionKeyFlag.RelevantForCompilationIsolates;
import static com.oracle.svm.guest.staging.option.RuntimeOptionValidators.NON_NEGATIVE;
import static com.oracle.svm.guest.staging.option.RuntimeOptionValidators.NOT_ENABLED_ON_WINDOWS;
import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;
import static jdk.graal.compiler.core.common.SpectrePHTMitigations.None;
import static jdk.graal.compiler.core.common.SpectrePHTMitigations.Options.SpectrePHTBarriers;
import static jdk.graal.compiler.options.OptionType.Expert;
import static jdk.graal.compiler.options.OptionType.User;
import static org.graalvm.nativeimage.impl.InternalPlatform.NATIVE_ONLY;
import static org.graalvm.nativeimage.impl.InternalPlatform.PLATFORM_JNI;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.UnmodifiableEconomicMap;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platform.HOSTED_ONLY;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.impl.InternalPlatform;

import com.oracle.svm.shared.c.libc.LibCBase;
import com.oracle.svm.shared.c.libc.MuslLibC;
import com.oracle.svm.core.graal.RuntimeCompilation;
import com.oracle.svm.core.heap.ReferenceHandler;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.core.hub.RuntimeClassLoading;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.jdk.VectorAPIEnabled;
import com.oracle.svm.core.option.GCOptionValue;
import com.oracle.svm.core.thread.RecurringCallbackSupport;
import com.oracle.svm.core.thread.VMOperationControl;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.guest.staging.IsolateArgumentParser;
import com.oracle.svm.guest.staging.SubstrateGuestOptions;
import com.oracle.svm.guest.staging.option.RuntimeOptionKey;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.option.APIOption;
import com.oracle.svm.shared.option.APIOptionGroup;
import com.oracle.svm.shared.option.AccumulatingLocatableMultiOptionValue;
import com.oracle.svm.shared.option.BundleMember;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.option.HostedOptionValues;
import com.oracle.svm.shared.option.LayerVerifiedOption;
import com.oracle.svm.shared.option.LayerVerifiedOption.Kind;
import com.oracle.svm.shared.option.LayerVerifiedOption.Severity;
import com.oracle.svm.shared.option.OptionMigrationMessage;
import com.oracle.svm.shared.option.ReplacingLocatableMultiOptionValue;
import com.oracle.svm.shared.option.SubstrateOptionsParser;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.LogUtils;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.TimeUtils;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.graal.compiler.asm.amd64.AMD64Assembler;
import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.phases.LowTier;
import jdk.graal.compiler.core.phases.MidTier;
import jdk.graal.compiler.duplication.phases.PullThroughPhiPhase;
import jdk.graal.compiler.loop.phases.CountedStripMiningReassociationPhase;
import jdk.graal.compiler.loop.phases.LoopInversionPhase;
import jdk.graal.compiler.loop.phases.LoopRotationPhase;
import jdk.graal.compiler.options.Option;
import jdk.graal.compiler.options.OptionKey;
import jdk.graal.compiler.options.OptionStability;
import jdk.graal.compiler.options.OptionType;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.common.DeadCodeEliminationPhase;
import jdk.graal.compiler.phases.schedule.PartialRedundancySchedulePhase;
import jdk.graal.compiler.vector.phases.ConditionalMoveOptimizationPhase;
import jdk.graal.compiler.vector.phases.LoopVectorizationPhase;
import jdk.graal.compiler.vector.replacements.VectorIntrinsics;
import jdk.internal.misc.Unsafe;
import jdk.vm.ci.amd64.AMD64;
import jdk.vm.ci.code.CodeUtil;

public class SubstrateOptions {

    @Option(help = "Check for stack overflow in method prologue")//
    public static final HostedOptionKey<Boolean> StackOverflowCheckInPrologue = new HostedOptionKey<>(true);
    @Option(help = "Check for safepoints in method epilogue")//
    public static final HostedOptionKey<Boolean> SafepointCheckInEpilogue = new HostedOptionKey<>(true);
    @Option(help = "Enable use of priority inlining during AOT compilation.")//
    public static final HostedOptionKey<Boolean> AOTPriorityInline = new HostedOptionKey<>(true);
    @Option(help = "Perform method-based checks during inlining.", type = OptionType.Debug)//
    public static final HostedOptionKey<Boolean> UseMethodChecks = new HostedOptionKey<>(true);
    @Option(help = "Deprecated, option no longer has any effect.", deprecated = true, deprecationMessage = "It no longer has any effect, and no replacement is available")//
    static final HostedOptionKey<Boolean> ParseOnce = new HostedOptionKey<>(true);
    @Option(help = "Deprecated, option no longer has any effect.", deprecated = true, deprecationMessage = "It no longer has any effect, and no replacement is available")//
    static final HostedOptionKey<Boolean> ParseOnceJIT = new HostedOptionKey<>(true);
    public static final String OPTIMIZE_DEFAULT_VALUE = "2";

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Preserve the local variable information for every Java source line to allow line-by-line stepping in the debugger. Allow the lookup of Java-level method information, e.g., in stack traces.")//
    public static final HostedOptionKey<Boolean> SourceLevelDebug = new HostedOptionKey<>(false);
    @Option(help = "Constrain debug info generation to the comma-separated list of package prefixes given to this option.")//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> SourceLevelDebugFilter = new HostedOptionKey<>(
                    AccumulatingLocatableMultiOptionValue.Strings.buildWithCommaDelimiter());

    @Option(help = "Image Build ID is a 128-bit UUID string generated randomly, once per bundle or digest of input args when bundles are not used.")//
    public static final HostedOptionKey<String> ImageBuildID = new HostedOptionKey<>("");

    @Option(help = "Module containing the class that contains the main entry point. Optional if --shared is used.", type = OptionType.User)//
    public static final HostedOptionKey<String> Module = new HostedOptionKey<>("");

    @Option(help = "Class containing the default entry point method. Optional if --shared is used.", type = OptionType.User, stability = OptionStability.STABLE)//
    public static final HostedOptionKey<String> Class = new HostedOptionKey<>("");

    @Option(help = "Name of the main entry point method. Optional if --shared is used.")//
    public static final HostedOptionKey<String> Method = new HostedOptionKey<>("main");

    @APIOption(name = "-o", valueSeparator = APIOption.WHITESPACE_SEPARATOR)//
    @Option(help = "Name of the output file to be generated", type = OptionType.User)//
    public static final HostedOptionKey<String> Name = new HostedOptionKey<>("");

    @APIOption(name = "shared")//
    @Option(help = "Build shared library")//
    public static final HostedOptionKey<Boolean> SharedLibrary = new HostedOptionKey<>(false);

    @APIOption(name = "static")//
    @Option(help = "Build statically linked executable (requires static libc and zlib)")//
    public static final HostedOptionKey<Boolean> StaticExecutable = new HostedOptionKey<>(false, key -> {
        if (!key.getValue()) {
            return;
        }

        if (!Platform.includedIn(Platform.LINUX.class)) {
            throw UserError.invalidOptionValue(key, key.getValue(),
                            "Building static executable images is currently only supported on Linux. Remove the '--static' option or build on a Linux machine");
        }
        if (!LibCBase.targetLibCIs(MuslLibC.class)) {
            throw UserError.invalidOptionValue(key, key.getValue(),
                            "Building static executable images is only supported with musl libc. Remove the '--static' option or add the '--libc=musl' option.");
        }
    });

    @APIOption(name = "libc")//
    @Option(help = "Selects the libc implementation to use. Available implementations: glibc, musl, bionic")//
    public static final HostedOptionKey<String> UseLibC = new HostedOptionKey<>(null) {
        @Override
        public String getValue(OptionValues values) {
            if (!hasBeenSet(values)) {
                return Platform.includedIn(Platform.ANDROID.class)
                                ? "bionic"
                                : System.getProperty("substratevm.HostLibC", "glibc");
            }
            return super.getValue(values);
        }
    };

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @APIOption(name = "target")//
    @Option(help = "Selects native-image compilation target (in <OS>-<architecture> format). Defaults to host's OS-architecture pair.")//
    public static final HostedOptionKey<String> TargetPlatform = new HostedOptionKey<>("") {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, String oldValue, String newValue) {
            String updatedNewValue;
            // both darwin and macos refer to Platform.MacOS
            if (newValue.equals("macos")) {
                updatedNewValue = "darwin";
            } else {
                updatedNewValue = newValue;
            }
            super.onValueUpdate(values, oldValue, updatedNewValue);

        }
    };

    @APIOption(name = "static-nolibc")//
    @Option(help = "Build statically linked executable with libc dynamically linked", type = Expert, stability = OptionStability.EXPERIMENTAL)//
    public static final HostedOptionKey<Boolean> StaticExecutableWithDynamicLibC = new HostedOptionKey<>(false);

    @Option(help = "Builds image with libstdc++ statically linked into the image (if needed)", type = Expert, stability = OptionStability.EXPERIMENTAL)//
    public static final HostedOptionKey<Boolean> StaticLibStdCpp = new HostedOptionKey<>(false);

    @Option(help = "Builds Windows executables with the Visual C++ runtime (vcruntime) statically linked and the Universal CRT dynamically linked, " +
                    "so the executable does not require the Visual C++ Redistributable. Shared libraries are linked as before. " +
                    "Images that load JDK AWT libraries still require the redistributable.", type = Expert, stability = OptionStability.EXPERIMENTAL)//
    public static final HostedOptionKey<Boolean> StaticVCRuntime = new HostedOptionKey<>(false);

    @Option(help = "Enable JVMCI in the guest", type = Expert, stability = OptionStability.EXPERIMENTAL)//
    public static final HostedOptionKey<Boolean> EnableJVMCIGuest = new HostedOptionKey<>(false);

    public static final String IMAGE_CLASSPATH_PREFIX = "-imagecp";
    public static final String IMAGE_MODULEPATH_PREFIX = "-imagemp";
    public static final String KEEP_ALIVE_PREFIX = "-keepalive";
    private static ValueUpdateHandler<OptimizationLevel> optimizeValueUpdateHandler;
    public static OptionEnabledHandler<Boolean> imageLayerCreateEnabledHandler;

    @Fold
    public static boolean getSourceLevelDebug() {
        return SourceLevelDebug.getValue();
    }

    @Fold
    public static Predicate<String> getSourceLevelDebugFilter() {
        return makeFilter(SourceLevelDebugFilter.getValue().values());
    }

    @Fold
    public static UUID getImageBuildID() {
        return UUID.fromString(SubstrateOptions.ImageBuildID.getValue());
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    private static Predicate<String> makeFilter(List<String> definedFilters) {
        if (definedFilters.isEmpty()) {
            return _ -> true;
        }
        return javaName -> {
            for (String wildCard : definedFilters) {
                if (javaName.startsWith(wildCard)) {
                    return true;
                }
            }
            return false;
        };
    }

    @Fold
    public static boolean useCompressedReferences() {
        Boolean value = ConcealedOptions.UseCompressedReferences.getValue();
        if (value != null) {
            return value;
        }
        return true;
    }

    /**
     * The currently supported optimization levels. See the option description of {@link #Optimize}
     * for a description of the levels.
     */
    public enum OptimizationLevel {
        O0("No optimizations", "0"),
        O1("Basic optimizations", "1"),
        O2("Advanced optimizations", "2"),
        O3("All optimizations for best performance", "3"),
        BUILD_TIME("Optimize for fastest build time", "b"),
        SIZE("Optimize for size", "s");

        private final String description;
        private final String optionSwitch;

        OptimizationLevel(String description, String optionSwitch) {
            this.description = description;
            this.optionSwitch = optionSwitch;
        }

        public String getDescription() {
            return description;
        }

        public String getOptionSwitch() {
            return optionSwitch;
        }

        /**
         * Determine if this level is one of the given ones.
         */
        public boolean isOneOf(OptimizationLevel... levels) {
            if (levels != null) {
                for (OptimizationLevel level : levels) {
                    if (level.equals(this)) {
                        return true;
                    }
                }
            }
            return false;
        }

    }

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @APIOption(name = "-O", valueSeparator = APIOption.NO_SEPARATOR)//
    @Option(help = "Control code optimizations: b - optimize for fastest build time, s - optimize for size, " +
                    "0 - no optimizations, 1 - basic optimizations, 2 - advanced optimizations, 3 - all optimizations for best performance.", type = OptionType.User)//
    public static final HostedOptionKey<String> Optimize = new HostedOptionKey<>(OPTIMIZE_DEFAULT_VALUE) {

        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, String oldValue, String newValue) {
            OptimizationLevel newLevel = parseOptimizationLevel(newValue);

            // `-g -O0` is recommended for a better debugging experience
            if (newLevel == OptimizationLevel.O0) {
                // TrackNodeSourcePosition is needed as a prerequisite for the debuginfo generator
                // to ensure the compiler provides node source positions in the first place
                GraalOptions.TrackNodeSourcePosition.update(values, true);
                // Needed for runtime compiled code (e.g. debuginfo for runtime compiled code,
                // tracing deoptimizations)
                SubstrateOptions.IncludeNodeSourcePositions.update(values, true);
                // SourceLevelDebug persists info about local vars and methods for step-by-step
                // debugging
                SubstrateOptions.SourceLevelDebug.update(values, true);
                // AOTTrivialInline turned off to ensure that trivial methods are not inlined and
                // can be stepped into
                SubstrateOptions.AOTTrivialInline.update(values, false);
            }

            /*
             * We do not want to enable this optimization yet by default, because it reduces the
             * precision of implicit stack traces. But for optimized release builds, including pgo
             * builds, it is a valuable image size reduction.
             */
            if (!values.containsKey(SubstrateOptions.ReduceImplicitExceptionStackTraceInformation) && newLevel == OptimizationLevel.O3) {
                SubstrateOptions.ReduceImplicitExceptionStackTraceInformation.update(values, true);
            } else if (newLevel == OptimizationLevel.BUILD_TIME) {
                /*
                 * Disable in economy mode as there is no final canonicalizer which is required for
                 * cleanup up after this phase.
                 */
                SubstrateOptions.ReduceImplicitExceptionStackTraceInformation.update(values, false);
            }

            GraalOptions.OptimizeLongJumps.update(values, !newLevel.isOneOf(OptimizationLevel.O0, OptimizationLevel.BUILD_TIME));

            if (newLevel == OptimizationLevel.SIZE) {
                configureOptimizeForCodeSize(values, true, true, true);
            }
            SubstrateOptions.AOTPriorityInline.update(values, newLevel.isOneOf(O2, O3));

            if (optimizeValueUpdateHandler != null) {
                optimizeValueUpdateHandler.onValueUpdate(values, newLevel);
            }

        }
    };

    public static void configureOptimizeForCodeSize(EconomicMap<OptionKey<?>, Object> values,
                    boolean disableVectorization,
                    boolean disableLoopOptimizations,
                    boolean disablePEA) {
        enable(GraalOptions.ReduceCodeSize, values);
        enable(ReduceImplicitExceptionStackTraceInformation, values);
        enable(GraalOptions.OptimizeLongJumps, values);

        /* Control flow duplication almost always increases code size. */
        disable(GraalOptions.OptDuplication, values);
        disable(PullThroughPhiPhase.Options.OptPullThroughPhi, values);

        /* Partial redundancy scheduling duplicates operations and can increase code size. */
        disable(PartialRedundancySchedulePhase.Options.PartialRedundancyScheduling, values);

        /*
         * Expanding checkcasts for performance increases code size.
         */
        disable(GraalOptions.EarlyExpandCheckCast, values);

        /* Breaking chained phis can increase code size by adding copies. */
        disable(LowTier.Options.BreakChainedPhis, values);

        if (disableLoopOptimizations) {
            /*
             * Remove all loop optimizations that can increase code size, i.e., duplicate a loop
             * body somehow.
             */
            disable(GraalOptions.LoopPeeling, values);
            disable(GraalOptions.LoopUnswitch, values);
            disable(GraalOptions.FullUnroll, values);
            disable(GraalOptions.PartialUnroll, values);
            disable(LoopVectorizationPhase.Options.VectorizeLoops, values);
            disable(MidTier.Options.OptimisticAliasingAnalysis, values);
            disable(MidTier.Options.StripMineCountedLoops, values);
            disable(MidTier.Options.StripMineNonCountedLoops, values);
            disable(MidTier.Options.StripMiningPreparationPhases, values);
            disable(LoopInversionPhase.Options.LoopInversion, values);
            disable(LoopRotationPhase.Options.LoopRotation, values);
            disable(CountedStripMiningReassociationPhase.Options.StripMiningReassociation, values);
        }

        /*
         * Exact math operations can fan out
         */
        disable(MidTier.Options.OptExactArithmetic, values);

        if (disableVectorization) {
            disable(VectorIntrinsics.Options.Vectorization, values);
        }

        enable(ConditionalMoveOptimizationPhase.Options.CMoveALot, values);

        /*
         * Do not align code to further reduce code size.
         */
        ConcealedOptions.CodeAlignment.update(values, 1);
        GraalOptions.LoopHeaderAlignment.update(values, 0);
        GraalOptions.IsolatedLoopHeaderAlignment.update(values, 0);
        // We cannot check for architecture at the moment because ImageSingletons has not been
        // initialized yet
        disable(AMD64Assembler.Options.UseBranchesWithin32ByteBoundary, values);

        if (disablePEA) {
            /*
             * Do not run PEA - it can fan out allocations too much.
             */
            disable(GraalOptions.PartialEscapeAnalysis, values);
        }

        /*
         * Do not fan out division.
         */
        disable(GraalOptions.OptimizeDiv, values);

        /*
         * Do more conditional elimination.
         */
        GraalOptions.ConditionalEliminationMaxIterations.update(values, 10);

        /*
         * Every dead code elimination should be non-optional
         */
        disable(DeadCodeEliminationPhase.Options.ReduceDCE, values);

        /*
         * Disable AOT Inlining
         */
        disable(SubstrateOptions.AOTPriorityInline, values);
    }

    /**
     * Sets {@code key} to false in {@code values}. This silently overrides any existing value for
     * {@code key} in {@code values}.
     */
    public static void disable(OptionKey<Boolean> key, EconomicMap<OptionKey<?>, Object> values) {
        key.update(values, false);
    }

    /**
     * Sets {@code key} to true in {@code values}. This silently overrides any existing value for
     * {@code key} in {@code values}.
     */
    public static void enable(OptionKey<Boolean> key, EconomicMap<OptionKey<?>, Object> values) {
        key.update(values, true);
    }

    /**
     * Only allows 'b' or positive numeric optimization levels, throws a user error otherwise.
     */
    private static OptimizationLevel parseOptimizationLevel(String value) {
        if (value.equals("b")) {
            return OptimizationLevel.BUILD_TIME;
        }
        if (value.equals("s")) {
            return OptimizationLevel.SIZE;
        }

        int intLevel;
        try {
            intLevel = Integer.parseInt(value);
        } catch (NumberFormatException nfe) {
            intLevel = -1;
        }

        if (intLevel == 0) {
            return OptimizationLevel.O0;
        } else if (intLevel == 1) {
            return OptimizationLevel.O1;
        } else if (intLevel == 2) {
            return OptimizationLevel.O2;
        } else if (intLevel > 2) {
            // We allow all positive numbers, and treat that as our current highest supported level.
            return OptimizationLevel.O3;
        } else {
            throw UserError.invalidOptionValue(Optimize, value, "Accepted values are 'b' or numeric value >= 0");
        }
    }

    @Fold
    public static OptimizationLevel optimizationLevel() {
        return parseOptimizationLevel(Optimize.getValue());
    }

    public static boolean useEconomyCompilerConfig(OptionValues options) {
        return "b".equals(Optimize.getValue(options));
    }

    public static boolean useCodeSizeCompilerConfig(OptionValues options) {
        return "s".equals(Optimize.getValue(options));
    }

    @Fold
    public static boolean useEconomyCompilerConfig() {
        return useEconomyCompilerConfig(HostedOptionValues.singleton().get());
    }

    @Fold
    public static boolean useCodeSizeCompilerConfig() {
        return useCodeSizeCompilerConfig(HostedOptionValues.singleton().get());
    }

    @Fold
    public static boolean isMaximumOptimizationLevel() {
        return optimizationLevel() == O3;
    }

    public static boolean isMaximumOptimizationLevel(UnmodifiableEconomicMap<OptionKey<?>, Object> values) {
        String level = (String) values.get(Optimize, Optimize.getDefaultValue());
        return parseOptimizationLevel(level) == O3;
    }

    public interface ValueUpdateHandler<T> {
        void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, T newValue);
    }

    public interface OptionEnabledHandler<T> {
        void onOptionEnabled(EconomicMap<OptionKey<?>, Object> values);
    }

    public static void setOptimizeValueUpdateHandler(ValueUpdateHandler<OptimizationLevel> updateHandler) {
        SubstrateOptions.optimizeValueUpdateHandler = updateHandler;
    }

    public static void setImageLayerCreateEnabledHandler(OptionEnabledHandler<Boolean> updateHandler) {
        SubstrateOptions.imageLayerCreateEnabledHandler = updateHandler;
    }

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Track NodeSourcePositions during runtime-compilation")//
    public static final HostedOptionKey<Boolean> IncludeNodeSourcePositions = new HostedOptionKey<>(false);

    @Option(help = "Provide debuginfo for runtime-compiled code.")//
    public static final HostedOptionKey<Boolean> RuntimeDebugInfo = new HostedOptionKey<>(false, SubstrateOptions::validateRuntimeDebugInfo);

    private static void validateRuntimeDebugInfo(HostedOptionKey<Boolean> optionKey) {
        if (optionKey.getValue()) {
            if (!useDebugInfoGeneration()) {
                throw UserError.invalidOptionValue(optionKey, optionKey.getValue(), "The option can only be enabled if debug info generation is enabled ('-g')");
            } else if (!OS.LINUX.isCurrent()) {
                throw UserError.invalidOptionValue(optionKey, optionKey.getValue(), "The option is only supported on Linux.");
            } else if (!RuntimeCompilation.isEnabled()) {
                throw UserError.invalidOptionValue(optionKey, optionKey.getValue(), "The option only works if run-time compilation support is enabled.");
            }
        }
    }

    @Option(help = "Search path for C libraries passed to the linker (list of comma-separated directories)", stability = OptionStability.STABLE)//
    @BundleMember(role = BundleMember.Role.Input)//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Paths> CLibraryPath = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Paths.buildWithCommaDelimiter());

    @Option(help = "Pass the provided raw option that will be appended to the linker command to produce the final binary. The possible options are platform specific and passed through without any validation.", //
                    stability = OptionStability.STABLE)//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> NativeLinkerOption = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Strings.build());

    @Option(help = "Path passed to the linker as the -rpath (list of comma-separated directories)")//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> LinkerRPath = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Strings.buildWithCommaDelimiter());

    @Platforms(HOSTED_ONLY.class)
    public static Path getImagePath(OptionValues optionValues) {
        VMError.guarantee(optionValues != null);
        if (!ConcealedOptions.Path.hasBeenSet(optionValues)) {
            VMError.shouldNotReachHere("Image builder requires %s", SubstrateOptionsParser.commandArgument(ConcealedOptions.Path, "<builder output directory>"));
        }
        return Path.of(ConcealedOptions.Path.getValue(optionValues));
    }

    @Platforms(HOSTED_ONLY.class)
    public static Path getImagePath() {
        return getImagePath(HostedOptionValues.singleton().get());
    }

    public static final class GCGroup implements APIOptionGroup {
        @Override
        public String name() {
            return "gc";
        }

        @Override
        public String helpText() {
            return "Select native-image garbage collector implementation.";
        }

        @Override
        public HostedOptionKey<ReplacingLocatableMultiOptionValue.DelimitedString> multiValueOption() {
            return SupportedGCs;
        }
    }

    @Option(help = "Please use '--gc=*' instead. Possible values are listed with '--help'.")//
    public static final HostedOptionKey<ReplacingLocatableMultiOptionValue.DelimitedString> SupportedGCs = new HostedOptionKey<>(
                    ReplacingLocatableMultiOptionValue.DelimitedString.buildWithCommaDelimiter(GCOptionValue.Serial.getValue())) {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, ReplacingLocatableMultiOptionValue.DelimitedString oldValue,
                        ReplacingLocatableMultiOptionValue.DelimitedString newValue) {

            if (newValue.contains(GCOptionValue.G1.getValue())) {
                SubstrateOptions.AllowVMInternalThreads.update(values, true);
                SubstrateOptions.ConcealedOptions.UseDedicatedVMOperationThread.update(values, true);
                SubstrateOptions.SupportCompileInIsolates.update(values, false);
            }

            super.onValueUpdate(values, oldValue, newValue);
        }
    };

    @Fold
    public static boolean useSerialGC() {
        return !SubstrateOptions.SupportedGCs.hasBeenSet() || SubstrateOptions.SupportedGCs.getValue().contains(GCOptionValue.Serial.getValue());
    }

    @Fold
    public static boolean useEpsilonGC() {
        return SubstrateOptions.SupportedGCs.getValue().contains(GCOptionValue.Epsilon.getValue());
    }

    @Fold
    public static boolean useG1GC() {
        return SubstrateOptions.SupportedGCs.getValue().contains(GCOptionValue.G1.getValue());
    }

    public static class DeprecatedOptions {

        @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
        @APIOption(name = "serial", group = GCGroup.class, customHelp = "Serial garbage collector")//
        @Option(help = "Use a serial GC", deprecated = true, deprecationMessage = "Please use '--gc=serial' instead")//
        public static final HostedOptionKey<Boolean> UseSerialGC = new HostedOptionKey<>(true) {
            @Override
            protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, Boolean oldValue, Boolean newValue) {
                if (newValue) {
                    SubstrateOptions.SupportedGCs.update(values, ReplacingLocatableMultiOptionValue.DelimitedString.buildWithCommaDelimiter(GCOptionValue.Serial.getValue()));
                } else if (!values.containsKey(SubstrateOptions.SupportedGCs) ||
                                ((ReplacingLocatableMultiOptionValue.DelimitedString) values.get(SubstrateOptions.SupportedGCs)).contains(GCOptionValue.Serial.getValue())) {
                    SubstrateOptions.SupportedGCs.update(values, ReplacingLocatableMultiOptionValue.DelimitedString.buildWithCommaDelimiter());
                }
            }
        };

        @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
        @APIOption(name = "epsilon", group = GCGroup.class, customHelp = "Epsilon garbage collector")//
        @Option(help = "Use a no-op GC", deprecated = true, deprecationMessage = "Please use '--gc=epsilon' instead")//
        public static final HostedOptionKey<Boolean> UseEpsilonGC = new HostedOptionKey<>(false) {
            @Override
            protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, Boolean oldValue, Boolean newValue) {
                if (newValue) {
                    SubstrateOptions.SupportedGCs.update(values, ReplacingLocatableMultiOptionValue.DelimitedString.buildWithCommaDelimiter(GCOptionValue.Epsilon.getValue()));
                } else if (values.containsKey(SubstrateOptions.SupportedGCs) &&
                                ((ReplacingLocatableMultiOptionValue.DelimitedString) values.get(SubstrateOptions.SupportedGCs)).contains(GCOptionValue.Epsilon.getValue())) {
                    SubstrateOptions.SupportedGCs.update(values, ReplacingLocatableMultiOptionValue.DelimitedString.buildWithCommaDelimiter());
                }
            }
        };

        @Option(help = "The number of nanoseconds that the isolate teardown can take before warnings are printed. Disabled if less or equal to 0.", //
                        deprecated = true, deprecationMessage = "Use -XX:TearDownWarningSeconds=<secs> instead")//
        public static final RuntimeOptionKey<Long> TearDownWarningNanos = new RuntimeOptionKey<>(0L, RelevantForCompilationIsolates);

        @Option(help = "The number of nanoseconds that the isolate teardown can take before a fatal error is thrown. Disabled if less or equal to 0.", //
                        deprecated = true, deprecationMessage = "Use -XX:TearDownFailureSeconds=<secs> instead")//
        public static final RuntimeOptionKey<Long> TearDownFailureNanos = new RuntimeOptionKey<>(0L, RelevantForCompilationIsolates);

        public static final int Automatic = 5;
        public static final int NoFallback = 0;

        public static final String OptionNameAutoFallback = "auto-fallback";
        public static final String OptionNameNoFallback = "no-fallback";

        @APIOption(name = OptionNameAutoFallback, fixedValue = "" + Automatic, customHelp = "build stand-alone image if possible", deprecated = "No effect, no replacement available") //
        @APIOption(name = OptionNameNoFallback, fixedValue = "" + NoFallback, customHelp = "build stand-alone image or report failure", deprecated = "No effect, no replacement available") //
        @Option(help = "Deprecated, option no longer has any effect.", deprecated = true, deprecationMessage = "It no longer has any effect, and no replacement is available")//
        public static final HostedOptionKey<Integer> FallbackThreshold = new HostedOptionKey<>(Automatic);
    }

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Enable detection and runtime container configuration support.")//
    public static final HostedOptionKey<Boolean> UseContainerSupport = new HostedOptionKey<>(true);

    @Option(help = "Deprecated, has no effect.", deprecated = true) //
    public static final HostedOptionKey<Long> InternalThreadStackSize = new HostedOptionKey<>(0L);

    @Option(help = "The maximum number of lines in the stack trace for Java exceptions (0 means all)", type = OptionType.User)//
    public static final RuntimeOptionKey<Integer> MaxJavaStackTraceDepth = new RuntimeOptionKey<>(1024);

    /* Same option name and specification as the Java HotSpot VM. */
    @Option(help = "Maximum total size of NIO direct-buffer allocations", type = OptionType.Expert)//
    public static final RuntimeOptionKey<Long> MaxDirectMemorySize = new RuntimeOptionKey<>(0L);

    @Option(help = "Verify naming conventions during image construction.")//
    public static final HostedOptionKey<Boolean> VerifyNamingConventions = new HostedOptionKey<>(false);

    @Option(help = "Disable the substitutions matched by the option value. " +
                    "A value can be a fully qualified method name with parameter list, a fully qualified method name without parameter list, or a fully qualified type name. " +
                    "When multiple methods match a value, then all matching substitutions are disabled.")//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> DisableSubstitution = new HostedOptionKey<>(
                    AccumulatingLocatableMultiOptionValue.Strings.build());

    @Option(help = "Deprecated, has no effect.", deprecated = true) //
    public static final HostedOptionKey<Boolean> MultiThreaded = new HostedOptionKey<>(true);

    @Option(help = "Force no direct relocations to be present in the text section of the generated image", type = OptionType.Debug) //
    public static final HostedOptionKey<Boolean> NoDirectRelocationsInText = new HostedOptionKey<>(true);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Deprecated. Isolate support is always enabled.", deprecated = true, deprecationMessage = "Isolate support is always enabled.") //
    public static final HostedOptionKey<Boolean> SpawnIsolates = new HostedOptionKey<>(true, optionKey -> {
        if (!optionKey.getValue()) {
            throw UserError.invalidOptionValue(optionKey, false, "Isolate support can no longer be disabled.");
        }
    });

    @Option(help = "At CEntryPoints check that the passed IsolateThread is valid.") //
    public static final HostedOptionKey<Boolean> CheckIsolateThreadAtEntry = new HostedOptionKey<>(false);

    @Option(help = "Trace VMOperation execution.")//
    public static final HostedOptionKey<Boolean> TraceVMOperations = new HostedOptionKey<>(false);

    private static final String DEPRECATION_MESSAGE_TCI = "This option is not required anymore with the strict image heap enabled by default.";
    @APIOption(name = "trace-class-initialization", deprecated = DEPRECATION_MESSAGE_TCI)//
    @Option(help = "Comma-separated list of fully-qualified class names that class initialization is traced for.", deprecated = true, deprecationMessage = DEPRECATION_MESSAGE_TCI)//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> TraceClassInitialization = new HostedOptionKey<>(
                    AccumulatingLocatableMultiOptionValue.Strings.buildWithCommaDelimiter());

    @APIOption(name = "trace-object-instantiation")//
    @Option(help = "Comma-separated list of fully-qualified class names that object instantiation is traced for.")//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> TraceObjectInstantiation = new HostedOptionKey<>(
                    AccumulatingLocatableMultiOptionValue.Strings.buildWithCommaDelimiter());

    @Option(help = "Trace all native tool invocations as part of image building", type = User)//
    public static final HostedOptionKey<Boolean> TraceNativeToolUsage = new HostedOptionKey<>(false);

    private static final String DEPRECATION_MESSAGE_ENABLE_HTTP = """
                    Use reachability metadata instead. Add this entry to META-INF/native-image/reachability-metadata.json:
                    {
                      "reflection": [
                        {
                          "type": "sun.net.www.protocol.http.Handler",
                          "methods": [
                            {
                              "name": "<init>",
                              "parameterTypes": []
                            }
                          ]
                        }
                      ]
                    }""";
    private static final String DEPRECATION_MESSAGE_ENABLE_HTTPS = """
                    Use reachability metadata instead. Add this entry to META-INF/native-image/reachability-metadata.json:
                    {
                      "reflection": [
                        {
                          "type": "sun.net.www.protocol.https.Handler",
                          "methods": [
                            {
                              "name": "<init>",
                              "parameterTypes": []
                            }
                          ]
                        }
                      ]
                    }""";
    @APIOption(name = "enable-http", fixedValue = "http", customHelp = "enable http support in the generated image", deprecated = DEPRECATION_MESSAGE_ENABLE_HTTP)//
    @APIOption(name = "enable-https", fixedValue = "https", customHelp = "enable https support in the generated image", deprecated = DEPRECATION_MESSAGE_ENABLE_HTTPS)//
    @APIOption(name = "enable-url-protocols", deprecated = "Use reachability metadata instead.")//
    @Option(help = "List of comma separated URL protocols to enable.")//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> EnableURLProtocols = new HostedOptionKey<>(
                    AccumulatingLocatableMultiOptionValue.Strings.buildWithCommaDelimiter());

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "URL protocol and URI scheme for embedded resources. Select an unused scheme to avoid collisions with application filesystem providers.", type = OptionType.Expert)//
    public static final HostedOptionKey<String> ResourceProtocol = new HostedOptionKey<>("resource", SubstrateOptions::validateResourceProtocol) {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, String oldValue, String newValue) {
            super.onValueUpdate(values, oldValue, newValue);
            // Leave non-ASCII input for validation, since Unicode case folding can produce ASCII.
            if (newValue.chars().allMatch(c -> c <= 0x7f)) {
                values.put(this, newValue.toLowerCase(Locale.ROOT));
            }
        }
    };

    private static void validateResourceProtocol(HostedOptionKey<String> optionKey) {
        String scheme = optionKey.getValue();
        // URL.of forbids overriding file and jrt handlers; URL parsing treats url: as a special prefix.
        if (scheme.equals("file") || scheme.equals("jrt") || scheme.equals("url")) {
            throw UserError.invalidOptionValue(optionKey, scheme, "The URI scheme is reserved by the JDK and cannot be used for embedded resources");
        }
        try {
            if (scheme.equals(new URI(scheme, "/", null).getScheme())) {
                return;
            }
        } catch (URISyntaxException e) {
            // Report the invalid option below.
        }
        throw UserError.invalidOptionValue(optionKey, optionKey.getValue(),
                        "Expected a non-empty URI scheme starting with an ASCII letter and containing only ASCII letters, digits, '+', '-', or '.'");
    }

    private static final String DEPRECATION_MESSAGE_DISABLE_URL_PROTOCOLS = "Non-default URL protocols are disabled unless registered in reachability metadata. " +
                    "This option has no reachability-metadata replacement for default protocols such as file and resource.";
    @Option(help = "List of comma separated URL protocols that must never be included.", deprecated = true, deprecationMessage = DEPRECATION_MESSAGE_DISABLE_URL_PROTOCOLS)//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> DisableURLProtocols = new HostedOptionKey<>(
                    AccumulatingLocatableMultiOptionValue.Strings.buildWithCommaDelimiter());

    @SuppressWarnings("unused") //
    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @APIOption(name = "enable-all-security-services")//
    @Option(help = "Add all security service classes to the generated image.", deprecated = true)//
    public static final HostedOptionKey<Boolean> EnableAllSecurityServices = new HostedOptionKey<>(false);

    @Option(help = "Enable Java Native Interface (JNI) support.")//
    public static final HostedOptionKey<Boolean> JNI = new HostedOptionKey<>(true);

    @Option(help = "Report information about known JNI elements when lookup fails", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> JNIVerboseLookupErrors = new HostedOptionKey<>(false);

    @Option(help = "Export Invocation API symbols.", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> JNIExportSymbols = new HostedOptionKey<>(true);

    @Option(help = "JNI functions will return more specific error codes.", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> JNIEnhancedErrorCodes = new HostedOptionKey<>(false);

    @Option(help = "Enable JVM Tool Interface (JVMTI) support.", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> JVMTI = new HostedOptionKey<>(false);

    @Option(help = "Loads the specified native agent library. " +
                    "After the library name, a comma-separated list of options specific to the library can be used.", type = OptionType.User)//
    public static final RuntimeOptionKey<String> JVMTIAgentLib = new RuntimeOptionKey<>(null);

    @Option(help = "Loads the specified native agent library specified by the absolute path name. " +
                    "After the library path, a comma-separated list of options specific to the library can be used.", type = OptionType.User)//
    public static final RuntimeOptionKey<String> JVMTIAgentPath = new RuntimeOptionKey<>(null);

    public static final String BUILD_ARTIFACTS_FILE_NAME = "build-artifacts.json";
    @Option(help = "Create a " + BUILD_ARTIFACTS_FILE_NAME + " file in the build directory. The output conforms to the JSON schema located at: " +
                    "docs/reference-manual/native-image/assets/build-artifacts-schema-v0.9.0.json", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> GenerateBuildArtifactsFile = new HostedOptionKey<>(false);

    /*
     * Build output options.
     */

    @APIOption(name = "color")//
    @Option(help = "Color build output ('always', 'never', or 'auto')", type = OptionType.User)//
    public static final HostedOptionKey<String> Color = new HostedOptionKey<>("auto");

    public static boolean hasColorsEnabled(OptionValues values) {
        if (Color.hasBeenSet(values)) {
            String value = Color.getValue(values);
            return switch (value) {
                case "always" -> true;
                case "auto" -> {
                    /* Fail only when assertions are enabled. */
                    assert false : "'auto' value should have been resolved in the driver";
                    yield false;
                }
                case "never" -> false;
                default -> throw UserError.invalidOptionValue(Color, value, "Only 'always', 'never', and 'auto' are accepted values");
            };
        }
        return false;
    }

    @APIOption(name = "silent")//
    @Option(help = "Silence build output", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> BuildOutputSilent = new HostedOptionKey<>(false);

    @Option(help = "Deprecated, option no longer has any effect.", type = OptionType.User, deprecated = true, deprecationMessage = "It no longer has any effect, and no replacement is available")//
    public static final HostedOptionKey<Boolean> BuildOutputPrefix = new HostedOptionKey<>(false);

    @Option(help = "Color build output (enabled by default if colors are supported by terminal)", type = OptionType.User, deprecated = true, deprecationMessage = "Please use '--color' instead.")//
    public static final HostedOptionKey<Boolean> BuildOutputColorful = new HostedOptionKey<>(false);

    @Option(help = "Show links in build output (defaults to the value of BuildOutputColorful)", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> BuildOutputLinks = new HostedOptionKey<>(false);

    @Option(help = "Report progress in build output (default is adaptive)", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> BuildOutputProgress = new HostedOptionKey<>(false);

    @Option(help = "Show code and heap breakdowns as part of the build output", type = OptionType.User, deprecated = true, deprecationMessage = "Deprecated without replacement")//
    public static final HostedOptionKey<Boolean> BuildOutputBreakdowns = new HostedOptionKey<>(true);

    @Option(help = "Show recommendations as part of the build output", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> BuildOutputRecommendations = new HostedOptionKey<>(true);

    @Option(help = "Print GC warnings as part of build output", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> BuildOutputGCWarnings = new HostedOptionKey<>(true);

    @Option(help = "Write code breakdown information into CSV file", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> BuildOutputCodeBreakdownFile = new HostedOptionKey<>(false);

    @BundleMember(role = BundleMember.Role.Output)//
    @Option(help = "Print build output statistics as JSON to the specified file. " +
                    "The output conforms to the JSON schema located at: " +
                    "docs/reference-manual/native-image/assets/build-output-schema-v0.9.4.json", type = OptionType.User)//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Paths> BuildOutputJSONFile = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Paths.build());

    public static final String NATIVE_IMAGE_OPTIONS_ENV_VAR = "NATIVE_IMAGE_OPTIONS";

    public static final String BUILD_MEMORY_USAGE_REASON_TEXT_PROPERTY = "svm.build.memoryUsageReasonText";

    /*
     * Object and array allocation options.
     */
    @Option(help = "Number of cache lines to load after the array allocation using prefetch instructions.")//
    public static final HostedOptionKey<Integer> AllocatePrefetchLines = new HostedOptionKey<>(4);

    @Option(help = "Number of cache lines to load after the object address using prefetch instructions.")//
    public static final HostedOptionKey<Integer> AllocateInstancePrefetchLines = new HostedOptionKey<>(1);

    @Fold
    public static int getAllocatePrefetchStyle() {
        Integer style = ConcealedOptions.AllocatePrefetchStyle.getValue();
        if (style != null) {
            return style;
        }
        /*
         * Prefetches do not lead to measurable performance improvements on SerialGC, so disable
         * them by default if SerialGC is selected.
         */
        return SubstrateOptions.useSerialGC() ? 0 : 1;
    }

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Sets the prefetch instruction to prefetch ahead of the allocation pointer. Possible values are from 0 to 3. The actual instructions behind the values depend on the platform.")//
    public static final HostedOptionKey<Integer> AllocatePrefetchInstr = new HostedOptionKey<>(0);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Sets the size (in bytes) of the prefetch distance for object allocation. " +
                    "Memory about to be written with the value of new objects is prefetched up to this distance starting from the address of the last allocated object. " +
                    "Each Java thread has its own allocation point.")//
    public static final HostedOptionKey<Integer> AllocatePrefetchDistance = new HostedOptionKey<>(192);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Sets the step size (in bytes) for sequential prefetch instructions.")//
    public static final HostedOptionKey<Integer> AllocatePrefetchStepSize = new HostedOptionKey<>(64);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "How many bytes to pad fields and classes marked @Contended with.") //
    public static final HostedOptionKey<Integer> ContendedPaddingWidth = new HostedOptionKey<>(128);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Add additional header bytes to each object, for diagnostic purposes.", type = OptionType.Debug) //
    public static final HostedOptionKey<Integer> AdditionalHeaderBytes = new HostedOptionKey<>(0, SubstrateOptions::validateAdditionalHeaderBytes);

    private static void validateAdditionalHeaderBytes(HostedOptionKey<Integer> optionKey) {
        int value = optionKey.getValue();
        if (value < 0 || value % 4 != 0) {
            throw UserError.invalidOptionValue(optionKey, value, "The value must be 0 or a positive multiple of 4.");
        }
    }

    @Option(help = "Allocate memory for identity hash codes only for those objects that need it.", type = Expert)//
    public static final HostedOptionKey<Boolean> OptionalIdentityHashCodes = new HostedOptionKey<>(null, optionKey -> {
        if (!Boolean.TRUE.equals(optionKey.getValue())) {
            return;
        }

        if (!useSerialGC() && !useEpsilonGC()) {
            throw UserError.abort("The option '" + optionKey.getName() + "' can only be used together with the serial ('--gc=serial') or the epsilon garbage collector ('--gc=epsilon').");
        }
        if (!canUseOptionalIdentityHashCodes()) {
            throw UserError.abort("Option %s cannot be used together with %s or %s.",
                            SubstrateOptionsParser.commandArgument(optionKey, "+"),
                            SubstrateOptionsParser.commandArgument(ConcealedOptions.UseCompressedReferences, "-"),
                            SubstrateOptionsParser.commandArgument(ConcealedOptions.UseCompressedReferenceShift, "-"));
        }
    });

    public static boolean canUseOptionalIdentityHashCodes() {
        return useCompressedReferences() && ConcealedOptions.UseCompressedReferenceShift.getValue();
    }

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Fill unused and freed native memory with sentinel values. Needs NMT.", type = OptionType.Debug) //
    public static final HostedOptionKey<Boolean> ZapNativeMemory = new HostedOptionKey<>(false, SubstrateOptions::validateZapNativeMemory);

    private static void validateZapNativeMemory(HostedOptionKey<Boolean> optionKey) {
        if (optionKey.getValue() && !VMInspectionOptions.hasNativeMemoryTrackingSupport()) {
            throw UserError.abort("The option '" + optionKey.getName() + "' can only be enabled if NMT is enabled as well ('--enable-monitoring=nmt').");
        }
    }

    public static long getTearDownWarningNanos() {
        if (ConcealedOptions.TearDownWarningSeconds.getValue() != 0) {
            return TimeUtils.secondsToNanos(ConcealedOptions.TearDownWarningSeconds.getValue());
        }
        return DeprecatedOptions.TearDownWarningNanos.getValue();
    }

    public static long getTearDownFailureNanos() {
        if (ConcealedOptions.TearDownFailureSeconds.getValue() != 0) {
            return TimeUtils.secondsToNanos(ConcealedOptions.TearDownFailureSeconds.getValue());
        }
        return DeprecatedOptions.TearDownFailureNanos.getValue();
    }

    @Option(help = "Define the maximum number of stores for which the loop that zeroes out objects is unrolled.")//
    public static final HostedOptionKey<Integer> MaxUnrolledObjectZeroingStores = new HostedOptionKey<>(8);

    @Option(help = "Deprecated, has no effect.", deprecated = true)//
    static final HostedOptionKey<Boolean> StackTrace = new HostedOptionKey<>(true);

    @Option(help = "Parse and consume standard options and system properties from the command line arguments when the VM is created.", stability = OptionStability.STABLE)//
    public static final HostedOptionKey<Boolean> ParseRuntimeOptions = new HostedOptionKey<>(true);

    @Option(help = """
                    Enable strict handling of Java VM options at image run time.

                    When disabled, the VM consumes only the historical options:

                     * -Dname=value and -Dname
                     * -Xms, -Xmx, -Xmn, -Xss
                     * Native Image runtime -XX: options

                    Furthermore:
                     * Java-looking arguments are passed to application main, or
                       silently ignored by JNI_CreateJavaVM / graal_create_isolate.
                     * Direct -Djdk.module.* properties are treated as ordinary properties.

                    When enabled, supported Java VM options are parsed, recognized but unsupported
                    options are rejected, and `--` separates VM options from application arguments
                    for Java main entry points.""", type = OptionType.Expert)//
    public static final HostedOptionKey<Boolean> StrictRuntimeJavaOptions = new HostedOptionKey<>(false);

    @Option(help = "Enable wildcard expansion in command line arguments on Windows.")//
    public static final HostedOptionKey<Boolean> EnableWildcardExpansion = new HostedOptionKey<>(true);

    @Option(help = "Deprecated", deprecated = true)//
    static final HostedOptionKey<Boolean> AOTInline = new HostedOptionKey<>(true);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Perform trivial method inlining in the AOT compiled native image")//
    public static final HostedOptionKey<Boolean> AOTTrivialInline = new HostedOptionKey<>(true);

    @LayerVerifiedOption(kind = Kind.Removed, severity = Severity.Warn, positional = false)//
    @Option(help = "file:doc-files/NeverInlineHelp.txt", type = OptionType.Debug)//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> NeverInline = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Strings.build());

    @Option(help = "file:doc-files/NeverInlineHelp.txt")//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> NeverInlineTrivial = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Strings.build());

    @Option(help = "Maximum number of nodes in a method so that it is considered trivial.")//
    public static final HostedOptionKey<Integer> MaxNodesInTrivialMethod = new HostedOptionKey<>(20);

    @Option(help = "Maximum number of invokes in a method so that it is considered trivial (for testing only).")//
    public static final HostedOptionKey<Integer> MaxInvokesInTrivialMethod = new HostedOptionKey<>(1);

    @Option(help = "Maximum number of nodes in a method so that it is considered trivial, if it does not have any invokes.")//
    public static final HostedOptionKey<Integer> MaxNodesInTrivialLeafMethod = new HostedOptionKey<>(40);

    @Option(help = "The maximum number of nodes in a graph allowed after trivial inlining.")//
    public static final HostedOptionKey<Integer> MaxNodesAfterTrivialInlining = new HostedOptionKey<>(Integer.MAX_VALUE);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Saves stack base pointer on the stack on method entry.")//
    public static final HostedOptionKey<Boolean> PreserveFramePointer = new HostedOptionKey<>(false);

    /** Whether {@code FramePointerPhase} is enabled in general (not all methods are supported). */
    @Fold
    public static boolean useFramePointerPhase() {
        Boolean value = ConcealedOptions.UseFramePointerPhase.getValue();
        if (value != null) {
            return value;
        }
        return Platform.includedIn(InternalPlatform.WINDOWS_BASE.class) && Platform.includedIn(Platform.AMD64.class);
    }

    private static void validateUseFramePointerPhase(HostedOptionKey<Boolean> optionKey) {
        if (optionKey.hasBeenSet() && optionKey.getValue() && !Platform.includedIn(Platform.AMD64.class)) {
            throw UserError.invalidOptionValue(optionKey, true, "FramePointerPhase is supported only on AMD64.");
        }
    }

    /**
     * Whether frames have a frame pointer slot. Note that the slot might just contain a spilled
     * register value and not a valid frame pointer unless {@link #PreserveFramePointer} is enabled.
     */
    @Fold
    public static boolean hasFramePointerSlot() {
        /* We always push the frame pointer register to the stack on AArch64 and RISCV64. */
        return SubstrateOptions.PreserveFramePointer.getValue() || Platform.includedIn(Platform.AARCH64.class) || Platform.includedIn(Platform.RISCV64.class);
    }

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Use callee saved registers to reduce spilling for low-frequency calls to stubs (if callee saved registers are supported by the architecture)")//
    public static final HostedOptionKey<Boolean> UseCalleeSavedRegisters = new HostedOptionKey<>(true);

    @Option(help = "Report error if <typename>[:<UsageKind>{,<UsageKind>}] is discovered during analysis (valid values for UsageKind: Reachable, Instantiated).", type = OptionType.Debug)//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> ReportAnalysisForbiddenType = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Strings.build());

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Backend used by the compiler", type = OptionType.User)//
    public static final HostedOptionKey<String> CompilerBackend = new HostedOptionKey<>("lir") {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, String oldValue, String newValue) {
            if ("llvm".equals(newValue)) {
                /* See GR-14405, https://github.com/oracle/graal/issues/1056 */
                GraalOptions.EmitStringSubstitutions.update(values, false);
                /*
                 * The code information is filled before linking, which means that stripping dead
                 * functions makes it incoherent with the executable.
                 */
                RemoveUnusedSymbols.update(values, false);
                InternalSymbolsAreGlobal.update(values, true);
                /*
                 * The LLVM backend doesn't support speculative execution attack mitigation
                 */
                SpectrePHTBarriers.update(values, None);
            }
        }
    };

    @Fold
    public static boolean useLLVMBackend() {
        return "llvm".equals(CompilerBackend.getValue());
    }

    @Fold
    public static boolean useLIRBackend() {
        return "lir".equals(CompilerBackend.getValue());
    }

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Use linker option to prevent unreferenced symbols in image.")//
    public static final HostedOptionKey<Boolean> RemoveUnusedSymbols = new HostedOptionKey<>(true);
    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Use linker option to remove all local symbols from image.")//
    public static final HostedOptionKey<Boolean> DeleteLocalSymbols = new HostedOptionKey<>(true);
    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Compatibility option to make symbols used for the image heap global. " +
                    "Using global symbols is problematic for shared libraries because the loader implicitly changes the value when the symbol is already defined in the executable loading the library. " +
                    "Setting this option to true preserves the broken behavior of old Native Image versions.")//
    public static final HostedOptionKey<Boolean> InternalSymbolsAreGlobal = new HostedOptionKey<>(false);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Common prefix used by method symbols in image.")//
    public static final HostedOptionKey<String> ImageSymbolsPrefix = new HostedOptionKey<>("");

    /**
     * Needs to be removed as part of GR-50210.
     */
    @Option(help = "Fold SecurityManager getter.", stability = OptionStability.EXPERIMENTAL, type = OptionType.Expert) //
    public static final HostedOptionKey<Boolean> FoldSecurityManagerGetter = new HostedOptionKey<>(true);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @APIOption(name = "native-compiler-path")//
    @Option(help = "Provide custom path to C compiler used for query code compilation and linking.", type = OptionType.User)//
    public static final HostedOptionKey<String> CCompilerPath = new HostedOptionKey<>(null);
    @APIOption(name = "native-compiler-options")//
    @Option(help = "Provide custom C compiler option used for query code compilation.", type = OptionType.User)//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> CCompilerOption = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Strings.build());

    @Option(help = "Use strict checks when performing query code compilation.", type = OptionType.User)//
    public static final HostedOptionKey<Boolean> StrictQueryCodeCompilation = new HostedOptionKey<>(true);

    @APIOption(name = "native-image-info")//
    @Option(help = "Show native-toolchain information and image-build settings", type = User)//
    public static final HostedOptionKey<Boolean> DumpTargetInfo = new HostedOptionKey<>(false);

    @Option(help = "Check if native-toolchain is known to work with native-image", type = Expert)//
    public static final HostedOptionKey<Boolean> CheckToolchain = new HostedOptionKey<>(true);

    @Option(help = "When set to true, the image generator verifies that the image heap does not contain a home directory as a substring", type = User, stability = OptionStability.STABLE)//
    public static final HostedOptionKey<Boolean> DetectUserDirectoriesInImageHeap = new HostedOptionKey<>(false);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Determines if a null region is present between the heap base and the image heap.", type = Expert)//
    public static final HostedOptionKey<Boolean> UseNullRegion = new HostedOptionKey<>(true);

    @Option(help = "The interval in minutes between watchdog checks (0 disables the watchdog)", type = OptionType.Expert)//
    public static final HostedOptionKey<Integer> DeadlockWatchdogInterval = new HostedOptionKey<>(10);
    @Option(help = "Exit the image builder VM after printing call stacks", type = OptionType.Expert)//
    public static final HostedOptionKey<Boolean> DeadlockWatchdogExitOnTimeout = new HostedOptionKey<>(true);

    /**
     * The alignment for JIT compiled methods.
     */
    @Fold
    public static int runtimeCodeAlignment() {
        int value = ConcealedOptions.CodeAlignment.getValue();
        // In runtime compiled methods, data is also aligned according to the return value of this
        // method. As a result, it needs to be at least defaultCodeAlignment() so that it can
        // support the allocation of large constants such as SIMD ones.
        return Math.max(value, defaultCodeAlignment());
    }

    /**
     * The alignment for AOT compiled methods.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    public static int buildTimeCodeAlignment() {
        int value = ConcealedOptions.CodeAlignment.getValue();
        if (value > 0) {
            // In contrast to runtimeCodeAlignment, this value can be less than
            // defaultCodeAlignment() so that methods can be more densely packed in the generated
            // native image.
            return value;
        }

        return defaultCodeAlignment();
    }

    private static int defaultCodeAlignment() {
        return SubstrateTarget.getArchitecture() instanceof AMD64 ? 32 : 16;
    }

    private static void validateCodeAlignment(HostedOptionKey<Integer> optionKey) {
        /*
         * Executable memory can be committed directly, and therefore placed at a randomized
         * address, whenever the virtual-memory granularity is a multiple of the requested
         * alignment. Every supported runtime page size is a multiple of MINIMUM_PAGE_SIZE, so
         * any divisor of it is compatible with randomized mappings on all supported systems.
         */
        if (RandomizeRuntimeCodeCache.getValue() && MINIMUM_PAGE_SIZE % runtimeCodeAlignment() != 0) {
            throw UserError.invalidOptionValue(optionKey, optionKey.getValue(),
                            String.format("Runtime code alignment must evenly divide the minimum supported runtime page size (%d bytes) when %s is enabled. Use a compatible alignment or disable runtime code cache randomization",
                                            MINIMUM_PAGE_SIZE, SubstrateOptionsParser.commandArgument(RandomizeRuntimeCodeCache, "+")));
        }
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public static int buildTimeCodeAlignment(OptionValues options) {
        int value = ConcealedOptions.CodeAlignment.getValue(options);
        return value > 0 ? value : buildTimeCodeAlignment();
    }

    @Option(help = "Determines if VM internal threads (e.g., a dedicated VM operation or reference handling thread) are allowed in this image.", type = OptionType.Expert) //
    public static final HostedOptionKey<Boolean> AllowVMInternalThreads = new HostedOptionKey<>(true);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Determines if debugging-specific helper methods are embedded into the image. Those methods can be called directly from the debugger to obtain or print additional information.", type = OptionType.Debug) //
    public static final HostedOptionKey<Boolean> IncludeDebugHelperMethods = new HostedOptionKey<>(false);

    private static final String ENABLE_DEBUGINFO_OPTION = "-g";
    // Only raise error if -g is used in current layer build but missing in the previous layer build
    @LayerVerifiedOption(apiOption = ENABLE_DEBUGINFO_OPTION, kind = Kind.Added, severity = Severity.Error, message = "If you want to use " + ENABLE_DEBUGINFO_OPTION +
                    " in this layer, use a base layer that also got built with " + ENABLE_DEBUGINFO_OPTION + ".")//
    // ... but use stricter check for raw (non-API) use of GenerateDebugInfo
    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @APIOption(name = ENABLE_DEBUGINFO_OPTION, fixedValue = "2", customHelp = "generate debugging information")//
    @Option(help = "Insert debug info into the generated native image or library")//
    public static final HostedOptionKey<Integer> GenerateDebugInfo = new HostedOptionKey<>(0, SubstrateOptions::validateGenerateDebugInfo) {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, Integer oldValue, Integer newValue) {
            if (OS.WINDOWS.isCurrent()) {
                /* Keep symbols on Windows. The symbol table is part of the pdb-file. */
                DeleteLocalSymbols.update(values, newValue == 0);
            }
        }
    };

    private static void validateGenerateDebugInfo(HostedOptionKey<Integer> optionKey) {
        if (OS.DARWIN.isCurrent() && optionKey.hasBeenSet() && optionKey.getValue() > 0) {
            LogUtils.warning("Using %s is not supported on macOS", SubstrateOptionsParser.commandArgument(optionKey, optionKey.getValue().toString()));
        }
    }

    public static boolean useDebugInfoGeneration() {
        return useLIRBackend() && GenerateDebugInfo.getValue() > 0;
    }

    @Option(help = "Number of threads used to generate debug info.") //
    public static final HostedOptionKey<Integer> DebugInfoGenerationThreadCount = new HostedOptionKey<>(0, SubstrateOptions::validateDebugInfoGenerationThreadCount);

    private static void validateDebugInfoGenerationThreadCount(HostedOptionKey<Integer> optionKey) {
        int value = optionKey.getValue();
        if (value < 0) {
            throw UserError.invalidOptionValue(optionKey, value, "The value must be bigger than 0");
        }
    }

    @Option(help = "Directory under which to create source file cache for Application or GraalVM classes")//
    static final HostedOptionKey<String> DebugInfoSourceCacheRoot = new HostedOptionKey<>("sources");

    @Option(help = "Temporary option to disable checking of image builder module dependencies or increasing its verbosity", type = OptionType.Debug)//
    public static final HostedOptionKey<Integer> CheckBootModuleDependencies = new HostedOptionKey<>(1);

    @Platforms(HOSTED_ONLY.class)
    public static Path getDebugInfoSourceCacheRoot() {
        try {
            return SubstrateOptions.getImagePath().resolve(DebugInfoSourceCacheRoot.getValue());
        } catch (InvalidPathException ipe) {
            throw UserError.invalidOptionValue(DebugInfoSourceCacheRoot, DebugInfoSourceCacheRoot.getValue(), "The path is invalid");
        }
    }

    @Option(help = "Use a separate file for debug info.")//
    public static final HostedOptionKey<Boolean> StripDebugInfo = new HostedOptionKey<>(!OS.DARWIN.isCurrent(), SubstrateOptions::validateStripDebugInfo);

    private static void validateStripDebugInfo(HostedOptionKey<Boolean> optionKey) {
        Boolean optionValue = optionKey.getValue();
        if (OS.DARWIN.isCurrent() && optionKey.hasBeenSet() && optionKey.getValue()) {
            throw UserError.invalidOptionValue(optionKey, optionValue, "The option is not supported on macOS");
        }
        if (OS.WINDOWS.isCurrent() && optionKey.hasBeenSet() && !optionKey.getValue()) {
            throw UserError.invalidOptionValue(optionKey, optionValue, "The option is not supported on Windows (debug info is always generated in a separate file)");
        }
    }

    @Option(help = "Omit generation of DebugLineInfo originating from inlined methods") //
    public static final HostedOptionKey<Boolean> OmitInlinedMethodDebugLineInfo = new HostedOptionKey<>(false);

    @Option(help = "Specify maximum inlining depth to consider when building DebugCodeInfo") //
    public static final HostedOptionKey<Integer> DebugCodeInfoMaxDepth = new HostedOptionKey<>(Integer.MAX_VALUE);

    @Option(help = "Do not use SourceMappings for generating DebugCodeInfo (i.e. only use Infopoints)") //
    public static final HostedOptionKey<Boolean> DebugCodeInfoUseSourceMappings = new HostedOptionKey<>(false);

    @Option(help = "Emit debuginfo debug.svm.imagebuild.* sections with detailed image-build options.")//
    public static final HostedOptionKey<Boolean> UseImagebuildDebugSections = new HostedOptionKey<>(true);

    @APIOption(name = "install-exit-handlers", deprecated = "--install-exit-handlers is enabled by default for executables and it can likely be removed. To use this option for the shared libraries, please use -H:+InstallExitHandlers.")//
    @Option(help = "Provide java.lang.Terminator exit handlers. Default value is true for executables and false for shared libraries because this option installs signal handlers.", type = Expert, stability = OptionStability.EXPERIMENTAL)//
    protected static final HostedOptionKey<Boolean> InstallExitHandlers = new HostedOptionKey<>(null) {
        @Override
        public Boolean getValue(OptionValues values) {
            if (!hasBeenSet(values)) {
                return isExecutableHelper();
            }
            return super.getValue(values);
        }
    };

    @Option(help = "Support runtime compilation in separate isolates (enable at runtime with option CompileInIsolates).") //
    public static final HostedOptionKey<Boolean> SupportCompileInIsolates = new HostedOptionKey<>(true);

    @Option(help = "Compile the application for GraalOS.", type = OptionType.User) //
    public static final HostedOptionKey<Boolean> GraalOS = new HostedOptionKey<>(false, SubstrateOptions::validateGraalOSOption) {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, Boolean oldValue, Boolean newValue) {
            super.onValueUpdate(values, oldValue, newValue);
            if (newValue) {
                // in GraalOS mode, we default to a maximum of 16GB of reserved address space
                if (!values.containsKey(ConcealedOptions.MaxReservedAddressSpaceSize)) {
                    ConcealedOptions.MaxReservedAddressSpaceSize.update(values, 16L << 30);
                }
                // GraalOS treats non-null mmap addresses as explicit placements, so disable runtime code cache randomization.
                if (!values.containsKey(SubstrateOptions.RandomizeRuntimeCodeCache)) {
                    SubstrateOptions.RandomizeRuntimeCodeCache.update(values, false);
                }
                // compiling in Isolates would reserve too much additional address space
                if (!values.containsKey(SubstrateOptions.SupportCompileInIsolates)) {
                    SubstrateOptions.SupportCompileInIsolates.update(values, false);
                }
                // in GraalOS mode, we default to full software CFI
                if (!values.containsKey(CFI)) {
                    CFI.update(values, SubstrateControlFlowIntegrity.CFIOptions.SW);
                }
                // static linking of JDK libs, but dynamic linking against musl
                if (!values.containsKey(SubstrateOptions.StaticExecutableWithDynamicLibC)) {
                    SubstrateOptions.StaticExecutableWithDynamicLibC.update(values, true);
                }
                // position-independent executable (retain relocation info)
                // needed because -pie is not the default with StaticExecutableWithDynamicLibC
                NativeLinkerOption.update(values, "-pie");

                boolean cfiEnabled = values.get(CFI, CFI.getDefaultValue()) == SubstrateControlFlowIntegrity.CFIOptions.SW;

                if (!values.containsKey(SubstrateOptions.UseLibC)) {
                    // change default libc (both in option and system property)
                    String libc = cfiEnabled ? "musl-swcfi" : "musl";
                    SubstrateOptions.UseLibC.update(values, libc);
                    System.setProperty("substratevm.HostLibC", libc);

                    /*
                     * Unfortunately, CLibraryPath is initialized based on the libc option in an
                     * earlier phase, so we need to patch it from "glibc" to the actual libc we want
                     * to use.
                     */
                    AccumulatingLocatableMultiOptionValue<?> cLibPath = (AccumulatingLocatableMultiOptionValue<?>) values.get(SubstrateOptions.CLibraryPath);
                    if (cLibPath == null) {
                        throw UserError.abort("'%s' must be set when building with '%s'.", SubstrateOptionsParser.commandArgument(SubstrateOptions.CLibraryPath, ""),
                                        SubstrateOptionsParser.commandArgument(GraalOS, "+"));
                    }
                    List<?> cLibPaths = cLibPath.values();
                    if (cLibPaths == null) {
                        throw UserError.abort("'%s' must be set when building with '%s'.", SubstrateOptionsParser.commandArgument(SubstrateOptions.CLibraryPath, ""),
                                        SubstrateOptionsParser.commandArgument(GraalOS, "+"));
                    }
                    AccumulatingLocatableMultiOptionValue<Path> newCLibPaths = AccumulatingLocatableMultiOptionValue.Paths.buildWithCustomDelimiter(cLibPath.getDelimiter());
                    for (Object pathObj : cLibPaths) {
                        Path path = (Path) pathObj;
                        if (path.endsWith("glibc")) {
                            Path parent = path.getParent();
                            if (parent == null) {
                                throw UserError.abort("Invalid top-level directory for '%s' in '%s'.", path, SubstrateOptionsParser.commandArgument(SubstrateOptions.CLibraryPath,
                                                cLibPaths.stream().map(Object::toString).collect(Collectors.joining(cLibPath.getDelimiter()))));
                            }
                            Path newPath = parent.resolve(libc);
                            newCLibPaths.valueUpdate(newPath);
                        } else {
                            newCLibPaths.valueUpdate(path);
                        }
                    }
                    values.put(SubstrateOptions.CLibraryPath, newCLibPaths);
                }
                // for SW-CFI, we know the path to the compiler toolchain
                if (cfiEnabled && !values.containsKey(SubstrateOptions.CCompilerPath)) {
                    String toolchain = "musl-swcfi";
                    Path path = Paths.get(System.getProperty("java.home")).resolve(Paths.get("lib", "toolchains", toolchain, "bin", "clang"));
                    if (path == null || !Files.exists(path)) {
                        throw VMError.shouldNotReachHere("Toolchain compiler \"%s\" not found in %s", toolchain, path);
                    }
                    try {
                        path = path.toRealPath();
                    } catch (IOException e) {
                        throw VMError.shouldNotReachHere("Toolchain compiler \"%s\" not found in %s", toolchain, path);
                    }
                    SubstrateOptions.CCompilerPath.update(values, path.toString());
                }
                // disable container support in GraalOS [GR-64318]
                SubstrateOptions.UseContainerSupport.update(values, false);
            }
        }
    };

    private static void validateGraalOSOption(HostedOptionKey<Boolean> optionKey) {
        if (optionKey.getValue()) {
            if (!Platform.includedIn(Platform.LINUX_AMD64.class)) {
                throw UserError.invalidOptionValue(optionKey, optionKey.getValue(), "The option is only supported on Linux/amd64.");
            }

            if (SubstrateOptions.StaticExecutable.getValue()) {
                throw UserError.invalidOptionValue(SubstrateOptions.StaticExecutable, true,
                                "Fully static executables are not supported for GraalOS; use '--static-nolibc' instead");
            }

            /*
             * Ensure that these options are enabled for GraalOS, even if the default changes to
             * "false".
             */
            if (!SubstrateOptions.NoDirectRelocationsInText.getValue()) {
                throw UserError.invalidOptionValue(SubstrateOptions.NoDirectRelocationsInText, false, "Needs to be enabled for GraalOS");
            }
            if (!SubstrateOptions.StaticExecutableWithDynamicLibC.getValue()) {
                throw UserError.invalidOptionValue(SubstrateOptions.StaticExecutableWithDynamicLibC, false, "Needs to be enabled for GraalOS");
            }
        }
    }

    public static boolean shouldCompileInIsolates() {
        /*
         * If SupportCompileInIsolates is disabled, CompileInIsolates becomes unreachable because
         * this expression is folded, and cannot be used at runtime.
         */
        return SupportCompileInIsolates.getValue() && ConcealedOptions.CompileInIsolates.getValue();
    }

    @Option(help = "Options that are passed to each compilation isolate. Individual arguments are separated by spaces. Arguments that contain spaces need to be enclosed by single quotes.") //
    public static final RuntimeOptionKey<String> CompilationIsolateOptions = new RuntimeOptionKey<>(null);

    @Option(help = "Size of the reserved address space of each compilation isolate (0: default for new isolates).") //
    public static final RuntimeOptionKey<Long> CompilationIsolateAddressSpaceSize = new RuntimeOptionKey<>(0L);

    /** Query these options only through an appropriate method. */
    public static class ConcealedOptions {

        /** Use {@link com.oracle.svm.core.heap.ReferenceAccess#getMaxAddressSpaceSize()} instead. */
        @Option(help = "Maximum allowed address space size for the Java heap (0: no limit).", type = OptionType.Expert) //
        public static final HostedOptionKey<Long> MaxReservedAddressSpaceSize = new HostedOptionKey<>(0L);

        @Option(help = "Activate runtime compilation in separate isolates (enable support during image build with option SupportCompileInIsolates).") //
        public static final RuntimeOptionKey<Boolean> CompileInIsolates = new RuntimeOptionKey<>(true, RelevantForCompilationIsolates);

        /** Use {@link VMOperationControl#useDedicatedVMOperationThread()} instead. */
        @Option(help = "Determines if VM operations should be executed in a dedicated thread.", type = OptionType.Expert)//
        public static final HostedOptionKey<Boolean> UseDedicatedVMOperationThread = new HostedOptionKey<>(false);

        /** Use {@link ReferenceHandler#isExecutedManually()} instead. */
        @Option(help = "Determines if the reference handling is executed automatically or manually.", type = OptionType.Expert) //
        public static final RuntimeOptionKey<Boolean> AutomaticReferenceHandling = new RuntimeOptionKey<>(true, RegisterForIsolateArgumentParser);

        /** Use {@link com.oracle.svm.core.jvmstat.PerfManager#usePerfData()} instead. */
        @Option(help = "Flag to disable jvmstat instrumentation for performance testing.")//
        public static final RuntimeOptionKey<Boolean> UsePerfData = new RuntimeOptionKey<>(true, RegisterForIsolateArgumentParser);

        @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error) //
        @Option(help = "Enable FramePointerPhase for methods that modify the stack pointer. Enabled by default for Windows on AMD64.")//
        public static final HostedOptionKey<Boolean> UseFramePointerPhase = new HostedOptionKey<>(null, SubstrateOptions::validateUseFramePointerPhase);

        @Option(help = "Use compressed references (32-bit instead of 64-bit references to Java objects).", stability = OptionStability.STABLE) //
        @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error) //
        public static final HostedOptionKey<Boolean> UseCompressedReferences = new HostedOptionKey<>(null);

        @Option(help = "Use bit-shifting to enlarge the address range with narrow references.") //
        @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error) //
        public static final HostedOptionKey<Boolean> UseCompressedReferenceShift = new HostedOptionKey<>(true);

        /** Use {@link SubstrateOptions#getPageSize()} instead. */
        @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
        @Option(help = "The largest page size of machines that can run the image. The default of 0 automatically selects a typically suitable value.")//
        protected static final HostedOptionKey<Integer> PageSize = new HostedOptionKey<>(0, SubstrateOptions::validatePageSize);

        @Option(help = "Physical memory size (in bytes). By default, the value is queried from the OS/container during VM startup.", type = OptionType.Expert)//
        public static final RuntimeOptionKey<Long> MaxRAM = new RuntimeOptionKey<>(0L, RegisterForIsolateArgumentParser);

        /** Use {@link SubstrateOptions#getAllocatePrefetchStyle()} instead. */
        @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
        @Option(help = "Generated code style for prefetch instructions: for 0 or less no prefetch instructions are generated and for 1 or more prefetch instructions are introduced after each allocation.")//
        public static final HostedOptionKey<Integer> AllocatePrefetchStyle = new HostedOptionKey<>(null);

        /**
         * Use {@link SubstrateOptions#buildTimeCodeAlignment()} or
         * {@link SubstrateOptions#runtimeCodeAlignment()} instead.
         */
        @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
        @Option(help = "Alignment of AOT and JIT compiled code in bytes. The default of 0 automatically selects a suitable value.")//
        public static final HostedOptionKey<Integer> CodeAlignment = new HostedOptionKey<>(0, SubstrateOptions::validateCodeAlignment);

        @OptionMigrationMessage("Use the '-o' option instead.")//
        @Option(help = "Directory of the image file to be generated", type = OptionType.User)//
        public static final HostedOptionKey<String> Path = new HostedOptionKey<>(null);

        /** Use {@link SubstrateOptions#hasDumpRuntimeCompiledMethodsSupport()} instead. */
        @Option(help = "Dump the instructions of runtime compiled methods in temporary files.") //
        public static final RuntimeOptionKey<Boolean> DumpRuntimeCompiledMethods = new RuntimeOptionKey<>(false, null, NOT_ENABLED_ON_WINDOWS);

        @Option(help = "Avoid linker relocations for code and instead emit address computations.", type = OptionType.Expert) //
        @LayerVerifiedOption(severity = Severity.Error, kind = Kind.Changed, positional = false) //
        public static final HostedOptionKey<Boolean> RelativeCodePointers = new HostedOptionKey<>(true, SubstrateOptions::validateRelativeCodePointers);

        /** Use {@link SubstrateOptions#getTearDownWarningNanos()} instead. */
        @Option(help = "The number of seconds that the isolate teardown can take before warnings are printed. Disabled if less or equal to 0.")//
        public static final RuntimeOptionKey<Long> TearDownWarningSeconds = new RuntimeOptionKey<>(0L, RelevantForCompilationIsolates);

        /** Use {@link SubstrateOptions#getTearDownFailureNanos()} instead. */
        @Option(help = "The number of seconds that the isolate teardown can take before a fatal error is thrown. Disabled if less or equal to 0.")//
        public static final RuntimeOptionKey<Long> TearDownFailureSeconds = new RuntimeOptionKey<>(0L, RelevantForCompilationIsolates);

        /** Use {@link SubstrateOptions#useInterfaceHashing()} instead. */
        @Option(help = "Enables hashing-based interface type checks and interface method dispatch. This option is only available when ClosedTypeWorldHubLayout is disabled.", type = OptionType.Debug) //
        public static final HostedOptionKey<Boolean> UseInterfaceHashing = new HostedOptionKey<>(null, key -> {
            if (key.hasBeenSet() && key.getValue()) {
                UserError.guarantee(!useClosedTypeWorldHubLayout(), "Support for interface hashing is only available with an open world hub layout. " +
                                "Enable the open world hub layout with %s",
                                SubstrateOptionsParser.commandArgument(ClosedTypeWorldHubLayout, "-"));
            }
        });

        /** Use {@link SubstrateOptions#usePextInterfaceHashing()} instead. */
        @Option(help = "Use PEXT to compute interface hash-table indices. Selected automatically for open type world interface hashing on AMD64 targets with BMI2. Can be disabled on CPUs with slow PEXT.", type = OptionType.Debug) //
        @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error) //
        public static final HostedOptionKey<Boolean> UsePextInterfaceHashing = new HostedOptionKey<>(null, key -> {
            if (Boolean.TRUE.equals(key.getValue())) {
                UserError.guarantee(useInterfaceHashing() && !useClosedTypeWorldHubLayout(), "UsePextInterfaceHashing requires open type world interface hashing.");
                UserError.guarantee(SubstrateTarget.getArchitecture() instanceof AMD64 arch && arch.getFeatures().contains(AMD64.CPUFeature.BMI2),
                                "UsePextInterfaceHashing requires BMI2 in the target CPU baseline (for example, -march=x86-64-v3).");
            }
        });

        /** Use {@link SubstrateOptions#isSignalHandlingAllowed()} instead. */
        @Option(help = "Enables signal handling", stability = OptionStability.EXPERIMENTAL, type = Expert)//
        public static final RuntimeOptionKey<Boolean> EnableSignalHandling = new RuntimeOptionKey<>(null, RegisterForIsolateArgumentParser) {
            @Override
            protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, Boolean oldValue, Boolean newValue) {
                if (!SubstrateUtil.HOSTED && !SubstrateGuestOptions.installSignalHandlersEarly()) {
                    /*
                     * If signal handlers are not installed during early VM startup, then it is fine
                     * if this option value changes after early startup. We need to copy the new
                     * value to the isolate argument parser though to ensure that the values there
                     * are up-to-date as well.
                     */
                    int optionIndex = IsolateArgumentParser.getOptionIndex(EnableSignalHandling);
                    IsolateArgumentParser.singleton().setBooleanOptionValue(optionIndex, newValue);
                }
                super.onValueUpdate(values, oldValue, newValue);
            }
        };

        /** Use {@link SubstrateOptions#useRistretto()} instead. */
        @Option(help = "Prepare native image to compile bytecodes at runtime.")//
        public static final HostedOptionKey<Boolean> GraalJITCompileAtRuntime = new HostedOptionKey<>(false, ConcealedOptions::validateGraalJITCompileAtRuntime) {
            @Override
            protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, Boolean oldValue, Boolean newValue) {
                super.onValueUpdate(values, oldValue, newValue);
                if (newValue) {
                    SubstrateOptions.SupportCompileInIsolates.update(values, false);
                    SubstrateOptions.EnableJVMCIGuest.update(values, true);
                }
            }
        };

        private static void validateGraalJITCompileAtRuntime(HostedOptionKey<Boolean> actualValue) {
            if (actualValue.getValue()) {
                if (!RuntimeClassLoading.Options.RuntimeClassLoading.getValue()) {
                    throw UserError.abort("Cannot enable Ristretto compilation if RuntimeClassLoading is not enabled.");
                }
                if (SubstrateOptions.SupportCompileInIsolates.getValue()) {
                    throw UserError.abort("Cannot enable Ristretto compilation if SupportCompileInIsolates is enabled.");
                }
                if (RecurringCallbackSupport.ConcealedOptions.SupportRecurringCallback.getValue()) {
                    throw UserError.abort("Cannot enable Ristretto compilation if SupportRecurringCallback is enabled.");
                }
            }
        }

        /** Use {@link SubstrateOptions#isForeignAPIEnabled} instead. */
        @Option(help = "Support for calls via the Java Foreign Function and Memory API", type = Expert) //
        public static final HostedOptionKey<Boolean> ForeignAPISupport = new HostedOptionKey<>(null, ConcealedOptions::validateForeignAPISupport);

        private static void validateForeignAPISupport(HostedOptionKey<Boolean> optionKey) {
            if (Boolean.TRUE.equals(optionKey.getValue()) && useLLVMBackend()) {
                throw UserError.invalidOptionValue(optionKey, true, "Support for the Foreign Function and Memory API is not available with the LLVM backend.");
            }
        }
    }

    @Option(help = "Overwrites the available number of processors provided by the OS. Any value <= 0 means using the processor count from the OS.")//
    public static final RuntimeOptionKey<Integer> ActiveProcessorCount = new RuntimeOptionKey<>(-1, RegisterForIsolateArgumentParser, RelevantForCompilationIsolates);

    @Option(help = "Include WhiteBox API to be used at run-time with the `-XX:+WhiteBoxAPI` option.", type = OptionType.Debug)//
    public static final HostedOptionKey<Boolean> IncludeWhiteBoxAPI = new HostedOptionKey<>(false);

    /// Enables the HotSpot-compatible WhiteBox API for boot-loaded test classes at run-time.
    @Option(help = "Enable the HotSpot-compatible WhiteBox API for boot-loaded test classes.", type = OptionType.Debug)//
    public static final RuntimeOptionKey<Boolean> WhiteBoxAPI = new RuntimeOptionKey<>(false);

    @Option(help = "For internal purposes only. Disables type id result verification even when running with assertions enabled.", stability = OptionStability.EXPERIMENTAL, type = OptionType.Debug)//
    public static final HostedOptionKey<Boolean> DisableTypeIdResultVerification = new HostedOptionKey<>(true);

    @LayerVerifiedOption(kind = Kind.Changed, severity = Severity.Error)//
    @Option(help = "Determines if the system locale should be used at run-time. If this is disabled, the locale 'en-US' will be used instead.", stability = OptionStability.EXPERIMENTAL, type = Expert)//
    public static final HostedOptionKey<Boolean> UseSystemLocale = new HostedOptionKey<>(true);

    @Option(help = "Dump heap to file (see HeapDumpPath) the first time the image throws java.lang.OutOfMemoryError because it ran out of Java heap.")//
    public static final RuntimeOptionKey<Boolean> HeapDumpOnOutOfMemoryError = new RuntimeOptionKey<>(false);

    @Option(help = "Path of the file or directory in which heap dumps are created. An empty value means a default file " +
                    "name will be used. An existing directory means the dump will be placed in the directory and have " +
                    "the default file name.") //
    public static final RuntimeOptionKey<String> HeapDumpPath = new RuntimeOptionKey<>("", Immutable);

    @Option(help = "A prefix that is used for heap dump filenames if no heap dump filename was specified explicitly.")//
    public static final HostedOptionKey<String> HeapDumpDefaultFilenamePrefix = new HostedOptionKey<>("svm-heapdump-");

    @Option(help = "Create a heap dump and exit.")//
    public static final RuntimeOptionKey<Boolean> DumpHeapAndExit = new RuntimeOptionKey<>(false, Immutable);

    @Option(help = "Print some VM information and exit.")//
    public static final RuntimeOptionKey<Boolean> PrintVMInfoAndExit = new RuntimeOptionKey<>(false, Immutable);

    @Option(help = "Enable Java Flight Recorder.")//
    public static final RuntimeOptionKey<Boolean> FlightRecorder = new RuntimeOptionKey<>(false, Immutable);

    @Option(help = "file:doc-files/StartFlightRecordingHelp.txt")//
    public static final RuntimeOptionKey<String> StartFlightRecording = new RuntimeOptionKey<>("", Immutable);

    @Option(help = "file:doc-files/FlightRecorderLoggingHelp.txt")//
    public static final RuntimeOptionKey<String> FlightRecorderLogging = new RuntimeOptionKey<>("all=warning", Immutable);

    @Option(help = "file:doc-files/FlightRecorderOptionsHelp.txt")//
    public static final RuntimeOptionKey<String> FlightRecorderOptions = new RuntimeOptionKey<>("", Immutable);

    @Platforms(HOSTED_ONLY.class)
    public static String reportsPath() {
        Path reportsPath = ImageSingletons.lookup(ReportingSupport.class).reportsPath;
        if (reportsPath.isAbsolute()) {
            return reportsPath.toString();
        }
        return getImagePath().resolve(reportsPath).toString();
    }

    @SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
    public static class ReportingSupport {
        Path reportsPath;

        public ReportingSupport(Path reportingPath) {
            this.reportsPath = reportingPath;
        }
    }

    /**
     * Minimum runtime page size for AMD64IndexOfZeroOp and AArch64IndexOfZeroOp. If we ever target
     * a system with a smaller page size, this would need to be configurable.
     */
    public static final int MINIMUM_PAGE_SIZE = 4096;

    @Fold
    public static int getPageSize() {
        int value = ConcealedOptions.PageSize.getValue();
        if (value == 0) {
            /*
             * Assume at least a 64k page size if none was specified. This maximizes compatibility
             * because images can be executed as long as run-time page size <= build-time page size.
             */
            return Math.max(64 * 1024, Unsafe.getUnsafe().pageSize());
        }
        VMError.guarantee(value >= MINIMUM_PAGE_SIZE && CodeUtil.isPowerOf2(value), "page size must be greater or equal to 4KB and a power of 2");
        return value;
    }

    private static void validatePageSize(HostedOptionKey<Integer> optionKey) {
        int value = optionKey.getValue();
        if (value == 0) {
            return;
        }
        if (value < MINIMUM_PAGE_SIZE || !CodeUtil.isPowerOf2(value)) {
            throw UserError.invalidOptionValue(ConcealedOptions.PageSize, value, "page size must be greater or equal to 4KB and a power of 2");
        }
    }

    @Option(help = "Specifies how many details are printed for certain diagnostic thunks, e.g.: 'DumpThreads:1,DumpRegisters:2'. " +
                    "A value of 1 will result in the maximum amount of information, higher values will print less information. " +
                    "By default, the most detailed output is enabled for all diagnostic thunks. Wildcards (*) are supported in the name of the diagnostic thunk.", type = Expert)//
    public static final RuntimeOptionKey<String> DiagnosticDetails = new RuntimeOptionKey<>("", RelevantForCompilationIsolates) {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, String oldValue, String newValue) {
            super.onValueUpdate(values, oldValue, newValue);
            SubstrateDiagnostics.updateInitialInvocationCounts(newValue);
        }
    };

    @Option(help = "Only print diagnostic output that is async signal safe.", type = OptionType.Expert)//
    public static final HostedOptionKey<Boolean> AsyncSignalSafeDiagnostics = new HostedOptionKey<>(false);

    @Option(help = "Specifies the number of entries that diagnostic buffers have.", type = OptionType.Debug)//
    public static final HostedOptionKey<Integer> DiagnosticBufferSize = new HostedOptionKey<>(30);

    @Option(help = "Determines if frame anchors are verified at run-time.", type = OptionType.Debug)//
    public static final HostedOptionKey<Boolean> VerifyFrameAnchors = new HostedOptionKey<>(false);

    @Option(help = "Determines if frame accesses are verified at run-time.", type = OptionType.Debug)//
    public static final HostedOptionKey<Boolean> VerifyFrameAccess = new HostedOptionKey<>(false);

    @SuppressWarnings("unused")//
    @APIOption(name = "configure-reflection-metadata", deprecated = "This option has no function anymore.")//
    @Option(help = "Enable runtime instantiation of reflection objects for non-invoked methods.", type = OptionType.Expert, deprecated = true)//
    public static final HostedOptionKey<Boolean> ConfigureReflectionMetadata = new HostedOptionKey<>(true);

    @Option(help = "Print a list of parsed metadata configuration files.", type = OptionType.Expert)//
    public static final HostedOptionKey<Boolean> ReportUsedMetadataFiles = new HostedOptionKey<>(false);

    @Option(help = "Include a list of methods included in the image for runtime inspection.", type = OptionType.Expert)//
    public static final HostedOptionKey<Boolean> IncludeMethodData = new HostedOptionKey<>(false);

    @Option(help = "Verify type states computed by the static analysis at run time. This is useful when diagnosing problems in the static analysis, but reduces peak performance significantly.", type = OptionType.Debug)//
    public static final HostedOptionKey<Boolean> VerifyTypes = new HostedOptionKey<>(false);

    @Option(help = "Force many trampolines to be needed for inter-method calls. Normally trampolines are only used when a method destination is outside the range of a pc-relative branch instruction.", type = OptionType.Debug)//
    public static final HostedOptionKey<Boolean> UseDirectCallTrampolinesALot = new HostedOptionKey<>(false);

    @Option(help = "Initializes and runs main entry point in a new native thread.", type = Expert)//
    public static final HostedOptionKey<Boolean> RunMainInNewThread = new HostedOptionKey<>(false) {
        @Override
        public Boolean getValue(OptionValues values) {
            if (!hasBeenSet(values) && Platform.includedIn(Platform.LINUX.class) && LibCBase.targetLibCIs(MuslLibC.class)) {
                return true;
            }
            return super.getValue(values);
        }
    };

    @Option(help = "Instead of abort, only warn if image builder classes are found on the image class-path.", type = OptionType.Debug, //
                    deprecated = true, deprecationMessage = "This option was introduced to simplify migration to GraalVM 23.0 and will be removed in a future release")//
    public static final HostedOptionKey<Boolean> AllowDeprecatedBuilderClassesOnImageClasspath = new HostedOptionKey<>(false);

    @APIOption(name = "exact-reachability-metadata", defaultValue = "")//
    @Option(help = "file:doc-files/ExactReachabilityMetadataHelp.txt")//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> ThrowMissingRegistrationErrors = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Strings.build());

    @APIOption(name = "exact-reachability-metadata-path")//
    @Option(help = "file:doc-files/ExactReachabilityMetadataPathHelp.txt")//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> ThrowMissingRegistrationErrorsPaths = new HostedOptionKey<>(
                    AccumulatingLocatableMultiOptionValue.Strings.build());

    public enum ReportingMode {
        Warn,
        Throw,
        ExitTest,
        Exit
    }

    @Option(help = """
                    Select the mode in which the missing reflection registrations will be reported.
                    Possible values are:",
                     "Throw" (default): Throw a MissingReflectionRegistrationError;
                     "Exit": Call System.exit() to avoid accidentally catching the error;
                     "Warn": Print a message to stdout, including a stack trace to see what caused the issue.""")//
    public static final RuntimeOptionKey<ReportingMode> MissingRegistrationReportingMode = new RuntimeOptionKey<>(
                    ReportingMode.Throw);

    @Option(help = "Number of context lines printed for each missing registration error in Warn mode")//
    public static final RuntimeOptionKey<Integer> MissingRegistrationWarnContextLines = new RuntimeOptionKey<>(8);

    @Option(help = "Instead of warning, throw IOExceptions for link-at-build-time resources at build time")//
    public static final HostedOptionKey<Boolean> ThrowLinkAtBuildTimeIOExceptions = new HostedOptionKey<>(false);

    @Option(help = "Allows the addresses of pinned objects to be passed to other code.", type = OptionType.Expert) //
    public static final HostedOptionKey<Boolean> PinnedObjectAddressing = new HostedOptionKey<>(true);

    @Option(help = "Enable and disable normal processing of flags relating to experimental options.", type = OptionType.Expert, stability = OptionStability.EXPERIMENTAL) //
    public static final HostedOptionKey<Boolean> UnlockExperimentalVMOptions = new HostedOptionKey<>(false);

    @Option(help = "Deprecated, option no longer has any effect.", deprecated = true, deprecationMessage = "It no longer has any effect, and no replacement is available")//
    public static final HostedOptionKey<Boolean> UseOldMethodHandleIntrinsics = new HostedOptionKey<>(false);

    @BundleMember(role = BundleMember.Role.InputReference, valuePrefix = "path=", delimiter = ",")//
    @Option(help = "file:doc-files/PreserveHelp.txt")//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> Preserve = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Strings.build());

    @Option(help = "Ignore classes or packages (comma separated) from the ones included with '-H:Preserve'. This can be used to workaround potential issues related to '-H:Preserve'.", type = OptionType.Debug) //
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> IgnorePreserveForClasses = new HostedOptionKey<>(
                    AccumulatingLocatableMultiOptionValue.Strings.buildWithCommaDelimiter());

    @Option(help = "Include JNI metadata for preserved types.")//
    public static final HostedOptionKey<Boolean> PreserveIncludesJNI = new HostedOptionKey<>(true);

    @Fold
    public static boolean isForeignAPIEnabled() {
        Boolean value = ConcealedOptions.ForeignAPISupport.getValue();
        if (value != null) {
            return value;
        }
        /* Enabled by default but disabled for the LLVM backend. */
        return !useLLVMBackend();
    }

    @Option(help = "Support for intrinsics from the Java Vector API", type = Expert) //
    public static final HostedOptionKey<Boolean> VectorAPISupport = new HostedOptionKey<>(true);

    @Option(help = "Enable support for Arena.ofShared ", type = Expert)//
    public static final HostedOptionKey<Boolean> SharedArenaSupport = new HostedOptionKey<>(true, key -> {
        if (isSharedArenaSupportEnabled()) {
            // GR-65162: Shared arenas cannot be used together with Vector API support
            UserError.guarantee(!VectorAPIEnabled.getValue(), "Support for Arena.ofShared (which is part of the FFM API) is not available with Vector API support. " +
                            "Either disable Vector API support using %s or replace usages of Arena.ofShared with Arena.ofAuto and disable shared arena support using %s.",
                            SubstrateOptionsParser.commandArgument(VectorAPISupport, "-"),
                            SubstrateOptionsParser.commandArgument(key, "-"));
        }
    });

    @Fold
    public static boolean isSharedArenaSupportEnabled() {
        if (!isForeignAPIEnabled() || !SubstrateOptions.SharedArenaSupport.getValue()) {
            return false;
        }
        if (SubstrateOptions.SharedArenaSupport.hasBeenSet()) {
            return true;
        }
        if (VectorAPIEnabled.getValue()) {
            // GR-65162: Shared arenas cannot be used together with Vector API support
            return false;
        }
        return Platform.includedIn(PLATFORM_JNI.class) && Platform.includedIn(NATIVE_ONLY.class);
    }

    @Option(help = "Assume new types cannot be added after analysis", type = OptionType.Expert) //
    public static final HostedOptionKey<Boolean> ClosedTypeWorld = new HostedOptionKey<>(true) {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, Boolean oldValue, Boolean newValue) {
            ClosedTypeWorldHubLayout.update(values, newValue);
        }
    };

    @Option(help = "Use the closed type world dynamic hub representation. This is only allowed when the option ClosedTypeWorld is also set to true.", type = OptionType.Expert) //
    public static final HostedOptionKey<Boolean> ClosedTypeWorldHubLayout = new HostedOptionKey<>(true);

    @Option(help = "Maximum interface ID eligible for hashing with UseInterfaceHashing. Must be between 0 and 65535, the current hash construction limit. Larger IDs remain supported through iterative lookup.", type = OptionType.Debug) //
    public static final HostedOptionKey<Integer> InterfaceHashingMaxId = new HostedOptionKey<>(DynamicHubUtils.MAX_HASHED_INTERFACE_ID, key -> {
        if (key.hasBeenSet()) {
            UserError.guarantee(useInterfaceHashing(), "Interface hashing needs to be enabled for the InterfaceHashingMaxId to be used. " +
                            "Enable interface hashing with %s",
                            SubstrateOptionsParser.commandArgument(ConcealedOptions.UseInterfaceHashing, "+"));
        }
        int value = key.getValue();
        if (value < 0 || value > DynamicHubUtils.MAX_HASHED_INTERFACE_ID) {
            UserError.invalidOptionValue(key, value, "The specified value must be between 0 and " + DynamicHubUtils.MAX_HASHED_INTERFACE_ID + " (the current hash construction limit)");
        }
    });

    /**
     * Returns whether open type world interface hash tables use PEXT to compute table indices.
     * The choice is fixed during image building based on the target CPU features and applies to
     * all image layers and runtime-loaded classes, keeping table construction and lookup consistent.
     */
    @Fold
    public static boolean usePextInterfaceHashing() {
        return !Boolean.FALSE.equals(ConcealedOptions.UsePextInterfaceHashing.getValue()) && useInterfaceHashing() && !useClosedTypeWorldHubLayout() &&
                        SubstrateTarget.getArchitecture() instanceof AMD64 arch &&
                        arch.getFeatures().contains(AMD64.CPUFeature.BMI2);
    }

    @Fold
    public static boolean useClosedTypeWorldHubLayout() {
        return ClosedTypeWorldHubLayout.getValue();
    }

    @Fold
    public static boolean useClosedTypeWorld() {
        return ClosedTypeWorld.getValue();
    }

    @Fold
    public static boolean useInterfaceHashing() {
        if (ConcealedOptions.UseInterfaceHashing.getValue() != null) {
            return ConcealedOptions.UseInterfaceHashing.getValue();
        }
        return !useClosedTypeWorldHubLayout();
    }

    @Fold
    public static int interfaceHashingMaxId() {
        return InterfaceHashingMaxId.getValue();
    }

    /** By default, signal handling is only allowed for executables. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean isSignalHandlingAllowed() {
        int optionIndex = IsolateArgumentParser.getOptionIndex(ConcealedOptions.EnableSignalHandling);
        if (IsolateArgumentParser.singleton().isNull(optionIndex)) {
            return isExecutableHelper();
        }
        return IsolateArgumentParser.singleton().getBooleanOptionValue(optionIndex);
    }

    /**
     * When building the initial layer, it's impossible to know if the application layer will be an
     * executable, or a shared library. For this reason, the exit handlers should always be
     * installed in the initial layer and the decision to run it or not is delayed to run time.
     */
    @Fold
    static boolean isExecutableHelper() {
        return ImageLayerBuildingSupport.buildingInitialLayer() || ImageInfo.isExecutable();
    }

    public static class TruffleStableOptions {

        @Option(help = "Enable the auxiliary engine cache features at runtime.", stability = OptionStability.STABLE) //
        public static final HostedOptionKey<Boolean> AuxiliaryEngineCache = new HostedOptionKey<>(false);

        @Option(help = "Automatically copy the necessary language resources to the resources directory next to the produced image.", type = User, stability = OptionStability.STABLE)//
        public static final HostedOptionKey<Boolean> CopyLanguageResources = new HostedOptionKey<>(false);

        @Option(help = "Automatically include the necessary language internal resources in the produced image.", type = User, stability = OptionStability.STABLE)//
        public static final HostedOptionKey<Boolean> IncludeLanguageResources = new HostedOptionKey<>(true);
    }

    @Option(help = "Reduce the amount of metadata in the image for implicit exceptions by removing inlining information from the stack trace. " +
                    "This makes the image smaller, but also the stack trace of implicit exceptions less precise.", type = OptionType.Expert)//
    public static final HostedOptionKey<Boolean> ReduceImplicitExceptionStackTraceInformation = new HostedOptionKey<>(false);

    @Option(help = "Allow all instantiated types to be allocated via Unsafe.allocateInstance().", type = OptionType.Expert, //
                    deprecated = true, deprecationMessage = "ThrowMissingRegistrationErrors is the preferred way of configuring this on a per-type level.") //
    public static final HostedOptionKey<Boolean> AllowUnsafeAllocationOfAllInstantiatedTypes = new HostedOptionKey<>(null);

    @Option(help = "Enable fallback to mremap for initializing the image heap.")//
    public static final HostedOptionKey<Boolean> MremapImageHeap = new HostedOptionKey<>(true, key -> {
        if (key.hasBeenSet() && !Platform.includedIn(Platform.LINUX.class)) {
            throw UserError.invalidOptionValue(key, key.getValue(), "Mapping the image heap with mremap() is only supported on Linux.");
        }
    });

    @Option(help = """
                    Specify the fully qualified name of a class that implements org.graalvm.nativeimage.libgraal.LibGraalLoader.

                    This option is only supported for building the libgraal shared library.

                    The named class is instantiated via the default constructor.
                    It affects image building as follows:

                     1. The custom loader is used to lookup Feature implementations passed via the --features option.
                     2. All @CEntryPoint definitions in classes loaded by the custom loader are processed.
                     3. All @TargetClass substitutions in classes loaded by the custom loader are processed.""")//
    public static final HostedOptionKey<String> LibGraalClassLoader = new HostedOptionKey<>("");

    @Option(help = "Flag indicating if the code checking for closed arenas should print to stdout when it sees an exception.", type = OptionType.Debug)//
    public static final HostedOptionKey<Boolean> PrintClosedArenaUponThrow = new HostedOptionKey<>(false);

    @Fold
    public static boolean printClosedArenaUponThrow() {
        return PrintClosedArenaUponThrow.getValue();
    }

    @Fold
    public static boolean useRelativeCodePointers() {
        return ConcealedOptions.RelativeCodePointers.getValue() &&
                        (Platform.includedIn(PLATFORM_JNI.class) || Platform.includedIn(NATIVE_ONLY.class)) &&
                        !useLLVMBackend();
    }

    /** @see #useRelativeCodePointers() */
    private static void validateRelativeCodePointers(HostedOptionKey<Boolean> optionKey) {
        if (!optionKey.hasBeenSet() || !optionKey.getValue()) {
            return;
        }

        String enabledOption = SubstrateOptionsParser.commandArgument(optionKey, "+");

        UserError.guarantee(Platform.includedIn(PLATFORM_JNI.class) || Platform.includedIn(NATIVE_ONLY.class), "%s is supported only with hardware target platforms.", enabledOption);

        // The concept of a code base would need to be introduced in the LLVM backend first.
        UserError.guarantee(!useLLVMBackend(), "%s is currently not supported with the LLVM backend.", enabledOption);
    }

    public static boolean hasDumpRuntimeCompiledMethodsSupport() {
        return !Platform.includedIn(InternalPlatform.WINDOWS_BASE.class) && ConcealedOptions.DumpRuntimeCompiledMethods.getValue();
    }

    @Option(help = "file:doc-files/TrackDynamicAccessHelp.txt", stability = OptionStability.EXPERIMENTAL)//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> TrackDynamicAccess = new HostedOptionKey<>(
                    AccumulatingLocatableMultiOptionValue.Strings.buildWithCommaDelimiter());

    @Option(help = "Track System.getProperty(\\\"java.home\\\") usage in reachable parts of the project.")//
    public static final HostedOptionKey<Boolean> TrackJavaHomeAccess = new HostedOptionKey<>(false);

    @Option(help = "Output all System.getProperty(\\\"java.home\\\") calls in reachable parts of the project.")//
    public static final HostedOptionKey<Boolean> TrackJavaHomeAccessDetailed = new HostedOptionKey<>(false) {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, Boolean oldValue, Boolean newValue) {
            if (newValue) {
                TrackJavaHomeAccess.update(values, true);
            }
        }
    };

    @Option(help = "Fallback to economy mode in case a compilation during native image generation fails.")//
    public static final HostedOptionKey<Boolean> EnableFallbackCompilation = new HostedOptionKey<>(false, SubstrateOptions::validateEnableFallbackCompilation);

    private static void validateEnableFallbackCompilation(HostedOptionKey<Boolean> optionKey) {
        if (optionKey.getValue() && SubstrateOptions.useEconomyCompilerConfig()) {
            throw UserError.invalidOptionValue(optionKey, true,
                            String.format("Combining the option %s with %s is not supported", SubstrateOptionsParser.commandArgument(SubstrateOptions.EnableFallbackCompilation, "+"),
                                            SubstrateOptionsParser.commandArgument(SubstrateOptions.Optimize, "b")));
        }
    }

    public static boolean canEnableFallbackCompilation() {
        return !EnableFallbackCompilation.getValue() && !useEconomyCompilerConfig();
    }

    @Option(help = "Passes the numbers of warnings that occurred in the driver phase to the builder.", type = OptionType.Debug, stability = OptionStability.STABLE) //
    public static final HostedOptionKey<Integer> DriverWarningsCount = new HostedOptionKey<>(0);

    @APIOption(name = "-Werror", defaultValue = "all")//
    @Option(help = "Treat warnings as errors and terminate build.")//
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> TreatWarningsAsError = new HostedOptionKey<>(AccumulatingLocatableMultiOptionValue.Strings.build(), key -> {
        key.getValue().getValuesWithOrigins().forEach(option -> {
            if (!option.origin().commandLineLike()) {
                throw UserError.abort("Option '%s' provided by %s can only be used on the command line.",
                                SubstrateOptionsParser.commandArgument(key, option.value()), option.origin());
            }
        });
    });

    /**
     * Determine if Ristretto is enabled as the bytecode JIT at runtime.
     */
    @Fold
    public static boolean useRistretto() {
        return ConcealedOptions.GraalJITCompileAtRuntime.getValue();
    }

    @Option(type = Expert, help = "Support for continuations which are used by virtual threads. " +
                    "If disabled, virtual threads can be started but each of them is backed by a platform thread.") //
    public static final HostedOptionKey<Boolean> VMContinuations = new HostedOptionKey<>(true);

    @Option(help = "Maximum random offset in bytes applied to entry points of runtime-installed methods, to make them less predictable. " +
                    "The effective padding is rounded up to architecture-specific alignment.", type = Expert) //
    public static final RuntimeOptionKey<Integer> MaxRuntimeCodeOffset = new RuntimeOptionKey<>(0, NON_NEGATIVE, null, RelevantForCompilationIsolates);

    @Option(help = "Emit fast path in monitor snippets", type = Expert) //
    public static final HostedOptionKey<Boolean> UseMonitorFastPath = new HostedOptionKey<>(true);

    @Option(help = "Map the runtime code cache at pseudo-random addresses. This fragments the virtual address space, which can make subsequent reservations of very large contiguous ranges harder to satisfy.", type = Expert) //
    public static final HostedOptionKey<Boolean> RandomizeRuntimeCodeCache = new HostedOptionKey<>(true);

    @Option(help = "Size in bytes of an address space to reserve for auxiliary images.", stability = OptionStability.STABLE)//
    public static final HostedOptionKey<Long> ReservedAuxiliaryImageBytes = new HostedOptionKey<>(0L, optionKey -> {
        if (optionKey.getValue() < 0) {
            throw UserError.invalidOptionValue(optionKey, optionKey.getValue(), "The value must be non-negative");
        }
    });

}
