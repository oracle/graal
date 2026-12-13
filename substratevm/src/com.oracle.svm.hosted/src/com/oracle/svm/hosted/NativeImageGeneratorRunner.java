/*
 * Copyright (c) 2016, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted;

import java.io.File;
import java.io.IOException;
import java.lang.module.ModuleFinder;
import java.lang.module.ResolvedModule;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TimerTask;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.type.CCharPointerPointer;

import com.oracle.graal.pointsto.infrastructure.SubstitutionProcessor;
import com.oracle.graal.pointsto.util.AnalysisError;
import com.oracle.graal.pointsto.util.AnalysisError.ParsingError;
import com.oracle.graal.pointsto.util.ParallelExecutionException;
import com.oracle.graal.pointsto.util.Timer;
import com.oracle.graal.pointsto.util.Timer.StopTimer;
import com.oracle.graal.pointsto.util.TimerCollection;
import com.oracle.svm.core.JavaMainWrapper;
import com.oracle.svm.core.NativeImageClassLoaderOptions;
import com.oracle.svm.core.OS;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.imagelayer.LayeredImageOptions;
import com.oracle.svm.core.util.ExitStatus;
import com.oracle.svm.core.util.InterruptImageBuilding;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.core.util.UserError.UserException;
import com.oracle.svm.guest.staging.JavaMainWrapperStub;
import com.oracle.svm.hosted.code.CEntryPointData;
import com.oracle.svm.hosted.image.AbstractImage.NativeImageKind;
import com.oracle.svm.hosted.imagelayer.HostedImageLayerBuildingSupport;
import com.oracle.svm.hosted.option.HostedOptionParser;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.option.SubstrateOptionsParser;
import com.oracle.svm.shared.singletons.ImageSingletonsSupportImpl;
import com.oracle.svm.shared.util.ClassUtil;
import com.oracle.svm.shared.util.LogUtils;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAnnotationAccess;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.HostedModuleSupport;

import jdk.graal.compiler.annotation.AnnotationValue;
import jdk.graal.compiler.options.OptionDescriptors;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.vmaccess.InvocationException;
import jdk.graal.compiler.vmaccess.VMAccess;
import jdk.vm.ci.aarch64.AArch64;
import jdk.vm.ci.amd64.AMD64;
import jdk.vm.ci.code.Architecture;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.MetaUtil;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.Signature;
import jdk.vm.ci.riscv64.RISCV64;
import jdk.vm.ci.runtime.JVMCI;

public class NativeImageGeneratorRunner {

    public static final String NATIVE_IMAGE_MODULE_PREFIX = "org.graalvm.nativeimage.";
    public static final String IMAGE_BUILDER_ARG_FILE_OPTION = "--image-args-file=";

    private volatile NativeImageGenerator generator;

    public enum BuildOutcome {
        SUCCESSFUL,
        FAILED,
        STOPPED;

        public boolean successful() {
            return this.equals(SUCCESSFUL);
        }
    }

    public static void main(String[] args) {
        List<NativeImageGeneratorRunnerProvider> providers = new ArrayList<>();
        ServiceLoader.load(NativeImageGeneratorRunnerProvider.class).forEach(providers::add);

        var ueh = ForkJoinPool.commonPool().getUncaughtExceptionHandler();
        if (!(ueh instanceof CommonPoolUncaughtExceptionHandler)) {
            throw VMError.shouldNotReachHere("Unable to install " + CommonPoolUncaughtExceptionHandler.class.getName() +
                            " via java.util.concurrent.ForkJoinPool.common.exceptionHandler system property");
        }

        if (providers.isEmpty()) {
            new NativeImageGeneratorRunner().start(args);
        } else {
            if (providers.size() > 1) {
                throw VMError.shouldNotReachHere("There are multiple services provided under %s: %s", NativeImageGeneratorRunnerProvider.class.getName(), providers);
            }

            providers.getFirst().run(args);
        }
    }

    protected void start(String[] args) {
        List<String> arguments = new ArrayList<>(Arrays.asList(args));
        arguments = extractDriverArguments(arguments);
        final String[] classPath = extractImagePathEntries(arguments, SubstrateOptions.IMAGE_CLASSPATH_PREFIX);
        final String[] modulePath = extractImagePathEntries(arguments, SubstrateOptions.IMAGE_MODULEPATH_PREFIX);
        String keepAliveFile = extractKeepAliveFile(arguments);
        TimerTask timerTask = null;
        if (keepAliveFile != null) {
            timerTask = new TimerTask() {
                Path file = Paths.get(keepAliveFile);
                int fileHashCode = 0;

                @Override
                public void run() {
                    try {
                        int currentFileHashCode = Arrays.hashCode(Files.readAllBytes(file));
                        if (fileHashCode == 0) {
                            fileHashCode = currentFileHashCode;
                        } else if (currentFileHashCode != fileHashCode) {
                            throw new RuntimeException();
                        }
                    } catch (Exception e) {
                        e.printStackTrace(System.out);
                        System.out.flush();
                        System.exit(ExitStatus.WATCHDOG_EXIT.getValue());
                    }
                }
            };
            java.util.Timer timer = new java.util.Timer("native-image pid watcher");
            timer.scheduleAtFixedRate(timerTask, 0, 1000);
        }
        int exitStatus;
        ClassLoader applicationClassLoader = Thread.currentThread().getContextClassLoader();
        try {
            ImageClassLoader imageClassLoader = installNativeImageClassLoader(classPath, modulePath, arguments);
            List<String> remainingArguments = imageClassLoader.classLoaderSupport.getRemainingArguments();
            if (!remainingArguments.isEmpty()) {
                throw UserError.abort("Unknown options: %s", String.join(" ", remainingArguments));
            }

            Integer checkDependencies = SubstrateOptions.CheckBootModuleDependencies.getValue(imageClassLoader.classLoaderSupport.getParsedHostedOptions());
            if (checkDependencies > 0) {
                checkBootModuleDependencies(checkDependencies > 1);
            }
            exitStatus = build(imageClassLoader);
        } catch (UserException e) {
            reportUserError(e.getMessage());
            exitStatus = ExitStatus.BUILDER_ERROR.getValue();
        } catch (InterruptImageBuilding e) {
            if (e.getReason().isPresent()) {
                exitStatus = e.getExitStatus().orElse(ExitStatus.OK).getValue();
                String reason = e.getReason().get();
                if (!reason.isEmpty()) {
                    LogUtils.info(reason);
                }
            } else {
                exitStatus = ExitStatus.BUILDER_INTERRUPT_WITHOUT_REASON.getValue();
            }
        } catch (Throwable err) {
            reportFatalError(err);
            exitStatus = ExitStatus.BUILDER_ERROR.getValue();
        } finally {
            uninstallNativeImageClassLoader();
            Thread.currentThread().setContextClassLoader(applicationClassLoader);
            if (timerTask != null) {
                timerTask.cancel();
            }
        }
        System.exit(exitStatus);
    }

    private static void checkBootModuleDependencies(boolean verbose) {
        Set<Module> allModules = ModuleLayer.boot().modules();
        Set<Module> transitiveBuilderModules = getNativeImageBuilderModules();
        if (verbose) {
            System.out.println(transitiveBuilderModules.stream()
                            .map(Module::getName)
                            .collect(Collectors.joining(System.lineSeparator(), "All builder modules: " + System.lineSeparator(), System.lineSeparator())));
        }

        Set<Module> modulesBuilderDependsOn = new LinkedHashSet<>();
        for (Module builderModule : transitiveBuilderModules) {
            transitiveRequires(verbose, builderModule, allModules, modulesBuilderDependsOn);
        }
        modulesBuilderDependsOn.removeAll(transitiveBuilderModules);
        if (verbose) {
            System.out.println(modulesBuilderDependsOn.stream()
                            .map(Module::getName)
                            .collect(Collectors.joining(System.lineSeparator(), "All modules the builder modules depend on: " + System.lineSeparator(), System.lineSeparator())));
        }

        Set<String> expectedBuilderDependencies = Set.of(
                        "java.base",
                        "java.instrument",
                        "java.management",
                        "java.logging",
                        // workaround for GR-47773 on the module-path which requires java.sql (like
                        // truffle) or java.xml
                        "java.sql",
                        "java.xml",
                        "java.transaction.xa",
                        "jdk.management",
                        "java.compiler",
                        "jdk.jfr",
                        "jdk.zipfs",
                        "jdk.management.jfr");

        Set<String> unexpectedBuilderDependencies = modulesBuilderDependsOn.stream().map(Module::getName).collect(Collectors.toSet());
        unexpectedBuilderDependencies.removeAll(expectedBuilderDependencies);
        if (!unexpectedBuilderDependencies.isEmpty()) {
            throw VMError.shouldNotReachHere("Unexpected image builder module-dependencies: " + String.join(", ", unexpectedBuilderDependencies));
        }
    }

    /**
     * Returns what are considered native-image builder modules: those are the modules with prefix
     * {@value NativeImageGeneratorRunner#NATIVE_IMAGE_MODULE_PREFIX} and their reader modules.
     * Readability is computed from the resolved boot configuration because image builds can add
     * dynamic read edges that cannot be removed from a long-lived test process.
     */
    public static Set<Module> getNativeImageBuilderModules() {
        ModuleLayer bootLayer = ModuleLayer.boot();
        final var allResolvedModules = bootLayer.configuration().modules();
        Set<Module> transitiveBuilderModules = new LinkedHashSet<>();
        for (ResolvedModule module : allResolvedModules) {
            if (module.name().startsWith(NATIVE_IMAGE_MODULE_PREFIX)) {
                transitiveReaders(module, allResolvedModules, bootLayer, transitiveBuilderModules);
            }
        }
        return transitiveBuilderModules;
    }

    private static void transitiveReaders(ResolvedModule readModule, Set<ResolvedModule> potentialReaders, ModuleLayer bootLayer, Set<Module> actualReaders) {
        for (ResolvedModule potentialReader : potentialReaders) {
            if (potentialReader.equals(readModule) || potentialReader.reads().contains(readModule)) {
                Module potentialReaderModule = bootLayer.findModule(potentialReader.name()).orElseThrow();
                if (actualReaders.add(potentialReaderModule)) {
                    transitiveReaders(potentialReader, potentialReaders, bootLayer, actualReaders);
                }
            }
        }
    }

    private static void transitiveRequires(boolean verbose, Module requiringModule, Set<Module> potentialNeededModules, Set<Module> actualNeededModules) {
        for (Module potentialNeedModule : potentialNeededModules) {
            if (requiringModule.canRead(potentialNeedModule)) {
                /* Filter out GraalVM modules */
                if (potentialNeedModule.getName().equals("jdk.internal.vm.ci") || /* JVMCI */
                                /* graal */
                                potentialNeedModule.getName().startsWith("org.graalvm.") ||
                                potentialNeedModule.getName().startsWith("jdk.graal.compiler") ||
                                /* enterprise graal */
                                potentialNeedModule.getName().startsWith("com.oracle.graal.") ||
                                /* exclude all truffle modules */
                                potentialNeedModule.getName().startsWith("com.oracle.truffle.") ||
                                /* llvm-backend optional dependencies */
                                potentialNeedModule.getName().startsWith("com.oracle.svm.shadowed.")) {
                    continue;
                }
                if (actualNeededModules.add(potentialNeedModule)) {
                    if (verbose) {
                        System.out.println(requiringModule + " reads " + potentialNeedModule);
                    }
                    transitiveRequires(verbose, potentialNeedModule, potentialNeededModules, actualNeededModules);
                }
            }
        }
    }

    public static void uninstallNativeImageClassLoader() {
        ClassLoader loader = ClassLoader.getSystemClassLoader();
        if (loader instanceof NativeImageSystemClassLoader) {
            ((NativeImageSystemClassLoader) loader).setNativeImageClassLoader(null);
        }
    }

    private static VMAccess getVmAccess(VMAccess.Builder builder, String[] classpath, String[] originalModulePath, OptionValues options) {
        boolean jvmciGuestEnabled = SubstrateOptions.EnableJVMCIGuest.getValue(options);

        final String[] modulepath = filterModulePath(originalModulePath, jvmciGuestEnabled, builder.isFullyIsolated());

        builder.classPath(List.of(classpath));
        builder.modulePath(List.of(modulepath));

        // Make all modules on the image module path be root modules
        // so that their enclosed types can be looked up via VMAccess.
        ModuleFinder.of(Stream.of(modulepath).map(Path::of).toArray(Path[]::new))//
                        .findAll()//
                        .forEach(ref -> builder.addModule(ref.descriptor().name()));

        if (builder.isFullyIsolated()) {
            /*
             * The isolated guest does not inherit system properties from the builder VM. Mark code
             * in the guest as image build-time code so that the ImageInfo API reports the correct
             * execution context.
             */
            builder.systemProperty(ImageInfo.PROPERTY_IMAGE_CODE_KEY, ImageInfo.PROPERTY_IMAGE_CODE_VALUE_BUILDTIME);

            // Propagate --add-exports into the Espresso guest.
            // GR-73131 will make this non-Espresso specific.
            List<String> addExports = NativeImageClassLoaderOptions.AddExports.getValue(options).values();
            addExports.add("java.base/jdk.internal.access=org.graalvm.nativeimage.guest.staging");
            // Constructing the guest NMT counters initializes UninterruptibleUtils.AtomicLong.
            addExports.add("java.base/jdk.internal.misc=org.graalvm.nativeimage.guest.staging");
            addExports.add("java.base/jdk.internal.module=org.graalvm.nativeimage.shared");
            builder.vmOption("java.AddExports=" + String.join(File.pathSeparator, addExports));

            if (jvmciGuestEnabled) {
                // Guest version of -XX:+EnableJVMCI that is currently passed by
                // the driver to the builder VM as part of the "graal compiler flags".
                // See `mx_substratevm.py:compute_graal_compiler_flags_map`
                builder.vmOption("java.EnableJVMCI=true");
            }
        }
        return builder.build();
    }

    private static String[] filterModulePath(String[] originalModulePath, boolean jvmciGuestEnabled, boolean isFullyIsolated) {
        if (!isFullyIsolated || jvmciGuestEnabled) {
            // no filtering
            return originalModulePath;
        } else {
            // filter out jvmci guest modules if JVMCI is not enabled
            final String[] modulepath = Arrays.stream(originalModulePath).filter(s -> HostedModuleSupport.JVMCI_GUEST_JARS.stream().noneMatch(s::endsWith)).toArray(String[]::new);
            int expectedRemovalCount = HostedModuleSupport.JVMCI_GUEST_JARS.size();
            int actualRemovalCount = originalModulePath.length - modulepath.length;
            if (actualRemovalCount != expectedRemovalCount) {
                String expectedJars = HostedModuleSupport.JVMCI_GUEST_JARS.stream().sorted().collect(Collectors.joining("\n  "));
                throw VMError.shouldNotReachHere(
                                "Expected JVMCI guest modules to be removed from module path (expected removal count: %d, actual removal count: %d); " +
                                                "expected JVMCI guest jars:\n  %s\nmodule path:\n  %s",
                                expectedRemovalCount, actualRemovalCount, expectedJars, String.join("\n  ", originalModulePath));
            }
            return modulepath;
        }
    }

    /**
     * Installs a class loader hierarchy that resolves classes and resources available in
     * {@code classpath} and {@code modulepath}. The parent for the installed {@code ClassLoader} is
     * the default system class loader (jdk.internal.loader.ClassLoaders.AppClassLoader and
     * sun.misc.Launcher.AppClassLoader for JDK11, 8 respectively).
     * <p>
     * We use a custom system class loader {@link NativeImageSystemClassLoader} that delegates to
     * the {@code ClassLoader} that {@link NativeImageClassLoaderSupport} creates, thus allowing the
     * resolution of classes in {@code classpath} and {@code modulepath} via system class loader.
     *
     * @param classpath for the application and image should be built for.
     * @param modulepath for the application and image should be built for (only for Java >= 11).
     * @param arguments
     * @return NativeImageClassLoaderSupport that exposes the {@code ClassLoader} for image building
     *         via {@link NativeImageClassLoaderSupport#getClassLoader()}.
     */
    public static ImageClassLoader installNativeImageClassLoader(String[] classpath, String[] modulepath, List<String> arguments) {
        NativeImageSystemClassLoader nativeImageSystemClassLoader = NativeImageSystemClassLoader.singleton();
        VMAccess.Builder vmAccessBuilder = GuestAccess.getVmAccessBuilder();
        final String[] guestModulePath;
        final Predicate<OptionDescriptors> builderOptionFilter;
        if (vmAccessBuilder.isFullyIsolated()) {
            // no need for guest modules in the native image class loader if isolated
            guestModulePath = new String[0];
            builderOptionFilter = od -> {
                Module optionModule = od.getClass().getModule();
                if (!optionModule.isNamed()) {
                    return true;
                }
                String moduleName = optionModule.getName();
                return HostedModuleSupport.GUEST_MODULES.stream().noneMatch(moduleName::equals);
            };
        } else {
            guestModulePath = modulepath;
            builderOptionFilter = null;
        }
        NativeImageClassLoaderSupport nativeImageClassLoaderSupport = new NativeImageClassLoaderSupport(nativeImageSystemClassLoader.defaultSystemClassLoader, classpath, guestModulePath);
        nativeImageClassLoaderSupport.setupHostedOptionParser(arguments, builderOptionFilter);
        VMAccess vmAccess = getVmAccess(vmAccessBuilder, classpath, modulepath, nativeImageClassLoaderSupport.getParsedHostedOptions());
        GuestAccess.plantConfiguration(vmAccess);
        nativeImageClassLoaderSupport.setAnnotationExtractor(GuestAnnotationAccess.initializeBackends());
        nativeImageClassLoaderSupport.setupLibGraalClassLoader();
        /* Perform additional post-processing with the created nativeImageClassLoaderSupport */
        for (NativeImageClassLoaderPostProcessing postProcessing : ServiceLoader.load(NativeImageClassLoaderPostProcessing.class)) {
            postProcessing.apply(nativeImageClassLoaderSupport);
        }
        ClassLoader nativeImageClassLoader = nativeImageClassLoaderSupport.getClassLoader();
        Thread.currentThread().setContextClassLoader(nativeImageClassLoader);
        /*
         * Make NativeImageSystemClassLoader delegate to the classLoader provided by
         * NativeImageClassLoaderSupport, enabling resolution of classes and resources during image
         * build-time present on the image classpath and modulepath.
         */
        nativeImageSystemClassLoader.setNativeImageClassLoader(nativeImageClassLoader);
        if (HostedImageLayerBuildingSupport.isLayeredImageBuild(nativeImageClassLoaderSupport.getParsedHostedOptions())) {
            nativeImageClassLoaderSupport.preinitializeProxyDynamicModules();
        }

        /*
         * Iterating all classes can already trigger class initialization: We need annotation
         * information, which triggers class initialization of annotation classes and enum classes
         * referenced by annotations. Therefore, we need to have the system properties that indicate
         * "during image build" set up already at this time.
         */
        NativeImageGenerator.setSystemPropertiesForImageEarly();

        /*
         * Size the common pool before creating the image class loader because it is the first
         * component to use the common pool.
         */
        NativeImageOptions.setCommonPoolParallelism(nativeImageClassLoaderSupport.getParsedHostedOptions());

        checkCommonPool(nativeImageClassLoader);

        return new ImageClassLoader(NativeImageGenerator.getTargetPlatform(nativeImageClassLoader), nativeImageClassLoaderSupport);
    }

    /**
     * Check that tasks executing in the {@linkplain ForkJoinPool#commonPool() common fork-join
     * pool} see the expected class loader as {@linkplain Thread#getContextClassLoader context class
     * loader}.
     */
    private static void checkCommonPool(ClassLoader expectedLoader) {
        Runnable check = () -> {
            ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
            VMError.guarantee(contextClassLoader == expectedLoader,
                            "Threads of the common fork-join pool don't see the expected context class loader. " +
                                            "Expected %s got %s. %n" +
                                            "To fix this error add -Djava.util.concurrent.ForkJoinPool.common.threadFactory=%s",
                            expectedLoader, contextClassLoader, NativeImageSystemClassLoader.NativeImageForkJoinWorkerThreadFactory.class.getName());
        };
        int parallelism = ForkJoinPool.commonPool().getParallelism();
        List<ForkJoinTask<?>> tasks = new ArrayList<>(parallelism);
        for (int i = 0; i < parallelism; i++) {
            tasks.add(ForkJoinPool.commonPool().submit(check));
        }
        try {
            for (ForkJoinTask<?> task : tasks) {
                task.get();
            }
        } catch (ExecutionException e) {
            throw VMError.shouldNotReachHere(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static List<String> extractDriverArguments(List<String> args) {
        ArrayList<String> result = args.stream().filter(arg -> !arg.startsWith(IMAGE_BUILDER_ARG_FILE_OPTION)).collect(Collectors.toCollection(ArrayList::new));
        Optional<String> argsFile = args.stream().filter(arg -> arg.startsWith(IMAGE_BUILDER_ARG_FILE_OPTION)).findFirst();

        if (argsFile.isPresent()) {
            String argFilePath = argsFile.get().substring(IMAGE_BUILDER_ARG_FILE_OPTION.length());
            try {
                String options = new String(Files.readAllBytes(Paths.get(argFilePath)));
                result.addAll(Arrays.asList(options.split("\0")));
            } catch (IOException e) {
                throw VMError.shouldNotReachHere("Exception occurred during image builder argument file processing", e);
            }
        }
        return result;
    }

    public static String[] extractImagePathEntries(List<String> arguments, String pathPrefix) {
        int cpArgIndex = arguments.indexOf(pathPrefix);
        String msgTail = " '" + pathPrefix + " <Path entries separated by File.pathSeparator>' argument.";
        if (cpArgIndex == -1) {
            return new String[0];
        }
        arguments.remove(cpArgIndex);
        try {
            String imageClasspath = arguments.remove(cpArgIndex);
            return imageClasspath.split(File.pathSeparator, Integer.MAX_VALUE);
        } catch (IndexOutOfBoundsException e) {
            throw UserError.abort("Missing path entries for %s", msgTail);
        }
    }

    public static String extractKeepAliveFile(List<String> arguments) {
        int cpIndex = arguments.indexOf(SubstrateOptions.KEEP_ALIVE_PREFIX);
        if (cpIndex >= 0) {
            if (cpIndex + 1 >= arguments.size()) {
                throw UserError.abort("Path to keep-alive file must be provided after the '%s' argument", SubstrateOptions.KEEP_ALIVE_PREFIX);
            }
            arguments.remove(cpIndex);
            String pidStr = arguments.get(cpIndex);
            arguments.remove(cpIndex);
            return pidStr;
        }
        return null;
    }

    private static void reportToolUserError(String msg) {
        reportUserError("native-image " + msg);
    }

    private static boolean isValidArchitecture() {
        final Architecture originalTargetArch = GuestAccess.get().getTarget().arch;
        return originalTargetArch instanceof AMD64 || originalTargetArch instanceof AArch64 || originalTargetArch instanceof RISCV64;
    }

    private static boolean isValidOperatingSystem() {
        return OS.LINUX.isCurrent() || OS.DARWIN.isCurrent() || OS.WINDOWS.isCurrent();
    }

    private int buildImage(ImageClassLoader classLoader) {
        if (!verifyValidJavaVersionAndPlatform()) {
            return ExitStatus.BUILDER_ERROR.getValue();
        }

        HostedOptionParser optionParser = classLoader.classLoaderSupport.getHostedOptionParser();
        OptionValues parsedHostedOptions = classLoader.classLoaderSupport.getParsedHostedOptions();

        String imageName = SubstrateOptions.Name.getValue(parsedHostedOptions);
        TimerCollection timerCollection = new TimerCollection();
        Timer totalTimer = timerCollection.get(TimerCollection.Registry.TOTAL);

        if (NativeImageOptions.ListCPUFeatures.getValue(parsedHostedOptions)) {
            printCPUFeatures(classLoader.platform);
            return ExitStatus.OK.getValue();
        }

        ProgressReporter reporter = new ProgressReporter(parsedHostedOptions);
        Throwable unhandledThrowable = null;
        BuildOutcome buildOutcome = BuildOutcome.FAILED;
        try (StopTimer _ = totalTimer.start()) {
            Timer classlistTimer = timerCollection.get(TimerCollection.Registry.CLASSLIST);
            try (StopTimer _ = classlistTimer.start()) {
                classLoader.loadAllClasses();
            }
            if (imageName.isEmpty()) {
                throw UserError.abort("No output file name specified. Use '%s'", SubstrateOptionsParser.commandArgument(SubstrateOptions.Name, "<output-file>"));
            }
            Path imageNamePath = Path.of(imageName);
            assert imageNamePath.equals(imageNamePath.getFileName()) : "Expected a simple filename for -H:Name, got: " + imageName;
            try {
                Map<ResolvedJavaMethod, CEntryPointData> entryPoints = new HashMap<>();
                MainEntryPoint mainEntryPoint = null;
                ResolvedJavaType applicationMainClass = null;
                ResolvedJavaMethod applicationMainMethod = null;

                NativeImageKind imageKind = null;
                boolean isStaticExecutable = SubstrateOptions.StaticExecutable.getValue(parsedHostedOptions);
                boolean isSharedLibrary = SubstrateOptions.SharedLibrary.getValue(parsedHostedOptions);
                boolean layerCreateOptionEnabled = HostedImageLayerBuildingSupport.isLayerCreateOptionEnabled(parsedHostedOptions);
                if (isStaticExecutable && isSharedLibrary) {
                    reportConflictingOptions(SubstrateOptions.SharedLibrary, SubstrateOptions.StaticExecutable);
                } else if (isStaticExecutable && layerCreateOptionEnabled) {
                    reportConflictingOptions(SubstrateOptions.StaticExecutable, LayeredImageOptions.LayerCreate);
                } else if (isSharedLibrary && layerCreateOptionEnabled) {
                    reportConflictingOptions(SubstrateOptions.SharedLibrary, LayeredImageOptions.LayerCreate);
                } else if (isSharedLibrary) {
                    imageKind = NativeImageKind.SHARED_LIBRARY;
                } else if (layerCreateOptionEnabled) {
                    imageKind = NativeImageKind.IMAGE_LAYER;
                } else if (isStaticExecutable) {
                    imageKind = NativeImageKind.STATIC_EXECUTABLE;
                } else {
                    imageKind = NativeImageKind.EXECUTABLE;
                }

                String className = SubstrateOptions.Class.getValue(parsedHostedOptions);
                String moduleName = SubstrateOptions.Module.getValue(parsedHostedOptions);
                if (imageKind.isExecutable && moduleName.isEmpty() && className.isEmpty()) {
                    throw UserError.abort("Must specify main entry point class when building %s native image. Use '%s'.", imageKind,
                                    SubstrateOptionsParser.commandArgument(SubstrateOptions.Class, "<fully-qualified-class-name>"));
                }

                reporter.printStart(imageName, imageKind);

                if (!className.isEmpty() || !moduleName.isEmpty()) {
                    String mainEntryPointName = SubstrateOptions.Method.getValue(parsedHostedOptions);
                    if (mainEntryPointName.isEmpty()) {
                        throw UserError.abort("Must specify main entry point method when building %s native image. Use '%s'.", imageKind,
                                        SubstrateOptionsParser.commandArgument(SubstrateOptions.Method, "<method-name>"));
                    }
                    ResolvedJavaMethod mainEntryMethod;
                    GuestAccess access = GuestAccess.get();
                    try {
                        ResolvedJavaType buildTimeSupport = access.lookupType("com.oracle.svm.guest.hosted.BuildTimeSupport");
                        ResolvedJavaMethod getMainEntryPointInfoMethod = access.lookupMethod(buildTimeSupport, "getMainEntryPointInfo",
                                        String.class,
                                        String.class,
                                        String.class);
                        JavaConstant mainEntryPointInfo = access.invokeStatic(getMainEntryPointInfoMethod,
                                        access.asGuestString(className),
                                        access.asGuestString(moduleName),
                                        access.asGuestString(mainEntryPointName));
                        ResolvedJavaType mainEntryPointInfoType = access.lookupType("com.oracle.svm.guest.hosted.BuildTimeSupport$MainEntryPointInfo");
                        ResolvedJavaMethod mainClassAccessor = access.lookupMethod(mainEntryPointInfoType, "mainClass");
                        ResolvedJavaMethod mainMethodAccessor = access.lookupMethod(mainEntryPointInfoType, "mainMethod");
                        applicationMainClass = access.getProviders().getConstantReflection().asJavaType(access.invoke(mainClassAccessor, mainEntryPointInfo));
                        mainEntryMethod = access.asResolvedJavaMethod(access.invoke(mainMethodAccessor, mainEntryPointInfo));
                    } catch (InvocationException ex) {
                        if (ex.getCause() instanceof ClassNotFoundException cnfe && cnfe.getMessage().equals(className)) {
                            throw UserError.abort(classLoader.getMainClassNotFoundErrorMessage(className));
                        }
                        throw UserError.abort(ex, "Error in guest");
                    }

                    ResolvedJavaMethod cEntryPointMethod;
                    String cEntryFunctionSig = "(I" + MetaUtil.toInternalName(CCharPointerPointer.class.getName()) + ";)";
                    if (mainEntryMethod.getSignature().toMethodDescriptor().startsWith(cEntryFunctionSig)) {
                        /*
                         * The resolved method already is the native image entry point.
                         */
                        cEntryPointMethod = mainEntryMethod;
                    } else {
                        /*
                         * The resolved method is the application Java main invoked by the wrapper
                         * entry point.
                         */
                        applicationMainMethod = mainEntryMethod;
                        cEntryPointMethod = getMainEntryMethod(classLoader);
                    }

                    verifyMainEntryPoint(cEntryPointMethod);
                    mainEntryPoint = createMainEntryPoint(imageKind, cEntryPointMethod);
                }

                generator = createImageGenerator(classLoader, optionParser, mainEntryPoint, reporter);
                generator.run(entryPoints, applicationMainClass, applicationMainMethod, imageName, imageKind, SubstitutionProcessor.IDENTITY, optionParser.getRuntimeOptionNames(), timerCollection);
                buildOutcome = BuildOutcome.SUCCESSFUL;
            } finally {
                if (!buildOutcome.successful()) {
                    reporter.printUnsuccessfulInitializeEnd();
                }
            }
        } catch (InterruptImageBuilding e) {
            Optional<ExitStatus> exitStatus = e.getExitStatus();
            if (exitStatus.isPresent()) {
                if (exitStatus.get().equals(ExitStatus.REBUILD_AFTER_ANALYSIS)) {
                    buildOutcome = BuildOutcome.STOPPED;
                }
            }
            throw e;
        } catch (ParsingError e) {
            NativeImageGeneratorRunner.reportFatalError(e);
            return ExitStatus.BUILDER_ERROR.getValue();
        } catch (UserException | AnalysisError e) {
            reportUserError(e, parsedHostedOptions);
            return ExitStatus.BUILDER_ERROR.getValue();
        } catch (ParallelExecutionException pee) {
            boolean hasUserError = false;
            for (Throwable exception : pee.getExceptions()) {
                if (exception instanceof UserException) {
                    reportUserError(exception, parsedHostedOptions);
                    hasUserError = true;
                } else if (exception instanceof AnalysisError && !(exception instanceof ParsingError)) {
                    reportUserError(exception, parsedHostedOptions);
                    hasUserError = true;
                } else if (exception.getCause() instanceof UserException) {
                    reportUserError(exception.getCause(), parsedHostedOptions);
                    hasUserError = true;
                }
            }

            if (!hasUserError) {
                unhandledThrowable = pee;
            }
            return ExitStatus.BUILDER_ERROR.getValue();
        } catch (Throwable e) {
            unhandledThrowable = e;
            return ExitStatus.BUILDER_ERROR.getValue();
        } finally {
            reportEpilog(imageName, reporter, classLoader, buildOutcome, unhandledThrowable, parsedHostedOptions);
            NativeImageGenerator.clearSystemPropertiesForImage();
            ImageSingletonsSupportImpl.HostedManagement.clear();
        }
        return ExitStatus.OK.getValue();
    }

    protected void verifyMainEntryPoint(ResolvedJavaMethod mainEntryPoint) {
        AnnotationValue cEntryPoint = GuestAnnotationAccess.getAnnotationValue(mainEntryPoint, CEntryPoint.class);
        if (cEntryPoint == null) {
            throw UserError.abort("Entry point '%s' must have the '@%s' annotation", mainEntryPoint.format("%R %H.%n(%P)"), CEntryPoint.class.getSimpleName());
        }
    }

    private static void reportConflictingOptions(HostedOptionKey<Boolean> o1, HostedOptionKey<?> o2) {
        throw UserError.abort("Cannot pass both options: %s and %s", SubstrateOptionsParser.commandArgument(o1, "+"), SubstrateOptionsParser.commandArgument(o2, "+"));
    }

    protected void reportEpilog(String imageName, ProgressReporter reporter, ImageClassLoader classLoader, BuildOutcome buildOutcome, Throwable unhandledThrowable, OptionValues parsedHostedOptions) {
        reporter.printEpilog(Optional.ofNullable(imageName), Optional.ofNullable(generator), classLoader, buildOutcome, Optional.ofNullable(unhandledThrowable), parsedHostedOptions);
    }

    protected NativeImageGenerator createImageGenerator(ImageClassLoader classLoader, HostedOptionParser optionParser, MainEntryPoint mainEntryPoint,
                    ProgressReporter reporter) {
        return new NativeImageGenerator(classLoader, optionParser, mainEntryPoint, reporter);
    }

    protected MainEntryPoint createMainEntryPoint(NativeImageKind imageKind, ResolvedJavaMethod mainEntryMethod) {
        Signature sig = mainEntryMethod.getSignature();
        String expect = "(I%s)I".formatted(MetaUtil.toInternalName(CCharPointerPointer.class.getName()));
        String actual = sig.toMethodDescriptor();
        if (!actual.equals(expect)) {
            throw UserError.abort("Main entry point must have signature '%s', not '%s'.", expect, actual);
        }
        return new MainEntryPoint(mainEntryMethod, () -> CEntryPointData.create(mainEntryMethod, imageKind.mainEntryPointName));
    }

    /**
     * Returns the native-image C entry point that wraps application Java main invocation.
     * <p>
     * Fully isolated Terminus builds resolve this entry point from the guest context and use the
     * intentionally inert {@link JavaMainWrapperStub}. Normal builds use
     * {@link JavaMainWrapper#run(int, CCharPointerPointer)}. GR-72850 tracks a single Java main
     * wrapper path for both cases.
     */
    protected ResolvedJavaMethod getMainEntryMethod(@SuppressWarnings("unused") ImageClassLoader classLoader) throws NoSuchMethodException {
        GuestAccess access = GuestAccess.get();
        if (access.isFullyIsolated()) {
            return access.lookupMethod(access.lookupType(JavaMainWrapperStub.class), "run", int.class, CCharPointerPointer.class);
        }
        return access.lookupMethod(JavaMainWrapper.class.getDeclaredMethod("run", int.class, CCharPointerPointer.class));
    }

    public static boolean verifyValidJavaVersionAndPlatform() {
        if (!isValidArchitecture()) {
            reportToolUserError("Runs on AMD64, AArch64 and RISCV64 only. Detected architecture: " + ClassUtil.getUnqualifiedName(GuestAccess.get().getTarget().arch.getClass()));
        }
        if (!isValidOperatingSystem()) {
            reportToolUserError("Runs on Linux, Mac OS X and Windows only. Detected OS: " + System.getProperty("os.name"));
            return false;
        }

        return true;
    }

    public static void printCPUFeatures(Platform platform) {
        StringBuilder message = new StringBuilder();
        Architecture arch = JVMCI.getRuntime().getHostJVMCIBackend().getTarget().arch;
        if (NativeImageGenerator.includedIn(platform, Platform.AMD64.class)) {
            message.append("All AMD64 CPUFeatures: ").append(Arrays.toString(AMD64.CPUFeature.values()));
            if (arch instanceof AMD64) {
                message.append(System.lineSeparator()).append("Host machine AMD64 CPUFeatures: ").append(((AMD64) arch).getFeatures().toString());
            }
        } else {
            assert NativeImageGenerator.includedIn(platform, Platform.AARCH64.class);
            message.append("All AArch64 CPUFeatures: ").append(Arrays.toString(AArch64.CPUFeature.values()));
            if (arch instanceof AArch64) {
                message.append(System.lineSeparator()).append("Host machine AArch64 CPUFeatures: ").append(((AArch64) arch).getFeatures().toString());
            }
        }
        System.out.println(message);
    }

    /**
     * Reports an unexpected error caused by a crash in the SVM image builder.
     *
     * @param e error to be reported.
     */
    protected static void reportFatalError(Throwable e) {
        System.out.print("Fatal error: ");
        e.printStackTrace(System.out);
    }

    /**
     * Reports an unexpected error caused by a crash in the SVM image builder.
     *
     * @param e error to be reported.
     * @param msg message to report.
     */
    protected static void reportFatalError(Throwable e, String msg) {
        System.out.print("Fatal error: " + msg);
        e.printStackTrace(System.out);
    }

    /**
     * Function for reporting all fatal errors in SVM.
     *
     * @param msg error message that is printed.
     */
    public static void reportUserError(String msg) {
        System.out.println("Error: " + msg);
    }

    /**
     * Function for reporting all fatal errors in SVM.
     *
     * @param e error message that is printed.
     * @param parsedHostedOptions
     */
    public static void reportUserError(Throwable e, OptionValues parsedHostedOptions) {
        reportUserException(e, parsedHostedOptions);
    }

    private static void reportUserException(Throwable e, OptionValues parsedHostedOptions) {
        if (e instanceof UserException ue) {
            for (String message : ue.getMessages()) {
                reportUserError(message);
            }
        } else {
            reportUserError(e.getMessage());
        }
        Throwable cause = e.getCause();
        if (cause != null) {
            System.out.print("Caused by: ");
            cause.printStackTrace(System.out);
        }
        if (parsedHostedOptions != null && NativeImageOptions.ReportExceptionStackTraces.getValue(parsedHostedOptions)) {
            System.out.print("Internal exception: ");
            e.printStackTrace(System.out);
        }
        System.out.flush();
    }

    public int build(ImageClassLoader imageClassLoader) {
        return buildImage(imageClassLoader);
    }
}
