/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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

import static jdk.graal.compiler.util.Digest.DigestBuilder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.module.Configuration;
import java.lang.module.FindException;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReader;
import java.lang.module.ModuleReference;
import java.lang.module.ResolvedModule;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.channels.ClosedByInterruptException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collector;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.EconomicSet;
import org.graalvm.collections.Equivalence;
import org.graalvm.collections.UnmodifiableEconomicSet;
import org.graalvm.nativeimage.impl.AnnotationExtractor;
import org.graalvm.nativeimage.libgraal.hosted.LibGraalLoader;

import com.oracle.svm.core.FutureDefaultsOptions;
import com.oracle.svm.core.NativeImageClassLoaderOptions;
import com.oracle.svm.core.SharedConstants;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.imagelayer.LayeredImageOptions;
import com.oracle.svm.core.util.ClasspathUtils;
import com.oracle.svm.core.util.InterruptImageBuilding;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.hosted.classinitialization.pbti.PredictableBuildTimeInitializationFeature;
import com.oracle.svm.hosted.driver.IncludeOptionsSupport;
import com.oracle.svm.hosted.driver.LayerOptionsSupport;
import com.oracle.svm.hosted.image.PreserveOptionsSupport;
import com.oracle.svm.hosted.imagelayer.HostedImageLayerBuildingSupport;
import com.oracle.svm.hosted.option.HostedOptionParser;
import com.oracle.svm.shared.option.AccumulatingLocatableMultiOptionValue;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.option.LocatableMultiOptionValue.ValueWithOrigin;
import com.oracle.svm.shared.option.OptionOrigin;
import com.oracle.svm.shared.option.SubstrateOptionsParser;
import com.oracle.svm.shared.util.ClassUtil;
import com.oracle.svm.shared.util.LogUtils;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.HostedModuleSupport;
import com.oracle.svm.util.JVMCIReflectionUtil;

import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.options.OptionDescriptors;
import jdk.graal.compiler.options.OptionKey;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.util.EconomicHashSet;
import jdk.graal.compiler.vmaccess.InvocationException;
import jdk.internal.module.Modules;
import jdk.internal.module.Resources;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Provides class- and module-path support for native image builds.
 *
 * GR-77847: This class needs to be revisited for Terminus.
 */
public final class NativeImageClassLoaderSupport {

    public static final String ALL_UNNAMED = "ALL-UNNAMED";

    private final List<Path> imagecp;
    private final List<Path> buildcp;
    private final List<Path> imagemp;
    private final List<Path> buildmp;

    private final UnmodifiableEconomicSet<Path> imageProvidedJars;
    /**
     * Cleared by {@link #getPathEntryDigests()} on first call.
     */
    private PathDigests pathDigests;
    /**
     * Cached after the mutable {@link #pathDigests} have been aggregated because a single
     * classloader can be reused to build multiple layered images in the same process.
     */
    private List<PathDigestEntry> pathDigestEntries;
    private final Class<?> explodedModuleReaderClass;

    private final ConcurrentHashMap<String, LinkedHashSet<String>> serviceProviders;

    private final ClassLoader classLoader;

    public final ModuleFinder upgradeAndSystemModuleFinder;
    public final ModuleLayer moduleLayerForImageBuild;
    public final ModuleFinder modulepathModuleFinder;
    /**
     * System modules that are transitively read by real application modules on the image module
     * path. These modules are not necessarily explicit image roots, but runtime module metadata and
     * runtime class loading can still need them in the image.
     */
    public final Set<String> imageModulePathRequiredSystemModules;

    private AnnotationExtractor annotationExtractor;

    private Path layerFile;

    private final IncludeSelectors layerSelectors = new IncludeSelectors(LayeredImageOptions.LayerCreate);
    private final IncludeSelectors preserveSelectors = new IncludeSelectors(SubstrateOptions.Preserve);
    private final IncludeSelectors dynamicAccessSelectors = new IncludeSelectors(SubstrateOptions.TrackDynamicAccess);
    private final IncludeSelectors unconditionalInitializationSelectors = new IncludeSelectors(FutureDefaultsOptions.FutureDefaults);
    private boolean includeConfigSealed;
    private ValueWithOrigin<String> preserveAllOrigin;

    public void clearPreserveSelectors() {
        preserveSelectors.clear();
        preserveAllOrigin = null;
    }

    public void clearDynamicAccessSelectors() {
        dynamicAccessSelectors.clear();
    }

    public boolean isPreserveMode() {
        return !preserveSelectors.classpathEntries.isEmpty() || !preserveSelectors.moduleNames.isEmpty() || !preserveSelectors.packages.isEmpty() || isPreserveAll();
    }

    /**
     * @return true if {@link PreserveOptionsSupport#PRESERVE_ALL preserve all} is enabled.
     */
    public boolean isPreserveAll() {
        return preserveAllOrigin().isPresent();
    }

    /**
     * Returns the {@link PreserveOptionsSupport#PRESERVE_ALL preserve all} selector's
     * {@link ValueWithOrigin} if it was set.
     */
    public Optional<ValueWithOrigin<?>> preserveAllOrigin() {
        return Optional.ofNullable(preserveAllOrigin);
    }

    /**
     * Returns the {@link NativeImageClassLoaderSupport#ALL_UNNAMED module} selector's
     * {@link ValueWithOrigin} if it was set. If set, all elements from all class-path entries are
     * preserved.
     */
    public Optional<ValueWithOrigin<?>> preserveClassPathOrigin() {
        return Optional.ofNullable(preserveSelectors.preserveClassPathOrigin);
    }

    public IncludeSelectors getPreserveSelectors() {
        return preserveSelectors;
    }

    public IncludeSelectors getLayerSelectors() {
        return layerSelectors;
    }

    public IncludeSelectors getDynamicAccessSelectors() {
        return dynamicAccessSelectors;
    }

    public boolean dynamicAccessSelectorsEmpty() {
        return dynamicAccessSelectors.classpathEntries().isEmpty() && dynamicAccessSelectors.moduleNames().isEmpty() && dynamicAccessSelectors.packages().isEmpty();
    }

    private LoadClassHandler loadClassHandler;

    private JavaConstant libGraalLoader;
    private List<JavaConstant> classLoaders;

    private final Method implAddReadsAllUnnamed = ReflectionUtil.lookupMethod(Module.class, "implAddReadsAllUnnamed");
    private final Method implAddEnableNativeAccess = ReflectionUtil.lookupMethod(Module.class, "implAddEnableNativeAccess");
    private final Method implAddEnableNativeAccessToAllUnnamed = ReflectionUtil.lookupMethod(Module.class, "implAddEnableNativeAccessToAllUnnamed");

    @SuppressWarnings("this-escape")
    NativeImageClassLoaderSupport(ClassLoader defaultSystemClassLoader, String[] classpath, String[] modulePath) {
        serviceProviders = new ConcurrentHashMap<>();

        imagecp = Arrays.stream(classpath)
                        .map(Path::of)
                        .flatMap(NativeImageClassLoaderSupport::toRealPath)
                        .toList();

        String builderClassPathString = System.getProperty("java.class.path");
        String[] builderClassPathEntries = builderClassPathString.isEmpty() ? new String[0] : builderClassPathString.split(File.pathSeparator);
        if (Arrays.asList(builderClassPathEntries).contains(".")) {
            VMError.shouldNotReachHere("The classpath of " + NativeImageGeneratorRunner.class.getName() +
                            " must not contain \".\". This can happen implicitly if the builder runs exclusively on the --module-path" +
                            " but specifies the " + NativeImageGeneratorRunner.class.getName() + " main class without --module.");
        }
        buildcp = Arrays.stream(builderClassPathEntries)
                        .map(Path::of)
                        .flatMap(NativeImageClassLoaderSupport::toRealPath)
                        .toList();

        imagemp = Arrays.stream(modulePath)
                        .map(Path::of)
                        .flatMap(NativeImageClassLoaderSupport::toRealPath)
                        .toList();

        buildmp = Optional.ofNullable(System.getProperty("jdk.module.path")).stream()
                        .flatMap(s -> Arrays.stream(s.split(File.pathSeparator)))
                        .map(Path::of)
                        .flatMap(NativeImageClassLoaderSupport::toRealPath)
                        .toList();

        upgradeAndSystemModuleFinder = createUpgradeAndSystemModuleFinder();

        imageProvidedJars = parseImageProvidedJarsProperty();

        ModuleFinder modulePathsFinder = getModulePathsFinder();
        Set<String> moduleNames = modulePathsFinder.findAll().stream()
                        .map(moduleReference -> moduleReference.descriptor().name())
                        .collect(Collectors.toSet());

        /**
         * When building a moduleLayer for the module-path passed to native-image we need to be able
         * to resolve against system modules that are not used by the moduleLayer in which the
         * image-builder got loaded into. To do so we use {@link upgradeAndSystemModuleFinder} as
         * {@code ModuleFinder after} in
         * {@link Configuration#resolve(ModuleFinder, ModuleFinder, Collection)}.
         */
        Configuration configuration = ModuleLayer.boot().configuration().resolve(modulePathsFinder, upgradeAndSystemModuleFinder, moduleNames);

        classLoader = new NativeImageClassLoader(imagecp, configuration, defaultSystemClassLoader);

        ModuleLayer moduleLayer = ModuleLayer.defineModules(configuration, List.of(ModuleLayer.boot()), _ -> classLoader).layer();
        adjustBootLayerQualifiedExports(moduleLayer);
        imageModulePathRequiredSystemModules = computeImageModulePathRequiredSystemModules(configuration, moduleNames);
        moduleLayerForImageBuild = moduleLayer;
        allLayers(moduleLayerForImageBuild).stream()
                        .flatMap(layer -> layer.modules().stream())
                        .forEach(this::registerModulePathServiceProviders);

        modulepathModuleFinder = ModuleFinder.of(modulepath().toArray(Path[]::new));

        includeConfigSealed = false;

        explodedModuleReaderClass = ReflectionUtil.lookupClass(false, "jdk.internal.module.ModuleReferences$ExplodedModuleReader");
    }

    private static Stream<Path> toRealPath(Path p) {
        try {
            return Stream.of(p.toRealPath());
        } catch (IOException e) {
            return Stream.empty();
        }
    }

    List<Path> classpath() {
        return Stream.concat(imagecp.stream(), buildcp.stream()).distinct().collect(Collectors.toList());
    }

    List<Path> getBuildClassPath() {
        return buildcp;
    }

    List<Path> applicationClassPath() {
        return imagecp;
    }

    public ClassLoader getClassLoader() {
        return classLoader;
    }

    /**
     * Returns the class loader used to load image classes as a constant owned by the guest context.
     * In fully isolated mode, this is the guest system class loader. Otherwise, it is a constant
     * reference to the hosted {@linkplain #getClassLoader() native image class loader}.
     */
    JavaConstant getGuestClassLoader() {
        GuestAccess guestAccess = GuestAccess.get();
        if (guestAccess.isFullyIsolated()) {
            return guestAccess.invokeStatic(guestAccess.elements.java_lang_ClassLoader_getSystemClassLoader);
        }
        return guestAccess.getSnippetReflection().forObject(getClassLoader());
    }

    /**
     * Defines a generated class in the image class loader and returns its guest type. Rejects
     * classes whose name is already visible to that loader.
     */
    public ResolvedJavaType predefineClass(String name, byte[] bytecodes) {
        GuestAccess guest = GuestAccess.get();
        if (!guest.isFullyIsolated()) {
            return guest.lookupType(NativeImageSystemClassLoader.singleton().predefineClass(name, bytecodes, 0, bytecodes.length));
        }
        JavaConstant guestLoader = getGuestClassLoader();
        JavaConstant guestName = guest.asGuestString(name);
        try {
            guest.invokeStatic(guest.elements.java_lang_Class_forName, guestName, JavaConstant.FALSE, guestLoader);
            throw VMError.shouldNotReachHere("The class loader hierarchy already provides a class with the same name as the class submitted for predefinition: " + name);
        } catch (InvocationException e) {
            JavaConstant exceptionObject = e.getExceptionObject();
            if (exceptionObject == null || !guest.elements.java_lang_ClassNotFoundException.isInstance(exceptionObject)) {
                throw e;
            }
        }
        var defineClass = guest.lookupMethod(guest.elements.java_lang_ClassLoader, "defineClass", String.class, byte[].class, int.class, int.class);
        JavaConstant guestClass = guest.invoke(defineClass, guestLoader, guestName,
                        guest.getSnippetReflection().forObject(bytecodes), JavaConstant.INT_0, JavaConstant.forInt(bytecodes.length));
        ResolvedJavaType type = guest.getProviders().getConstantReflection().asJavaType(guestClass);
        type.link();
        return type;
    }

    /**
     * The temporary {@link PathDigests} object is used to create the list of
     * {@link PathDigestEntry} tuples. Note that the {@code pathDigests} field is cleared after the
     * first time this method is called, and subsequent calls return the cached entries.
     */
    public List<PathDigestEntry> getPathEntryDigests() {
        if (pathDigests != null) {
            pathDigestEntries = List.copyOf(PathDigestEntry.aggregatePathDigests(pathDigests));
            pathDigests = null;
        }
        return pathDigestEntries;
    }

    public void initializePathDigests(Path digestIgnoreRelativePath) {
        List<Path> digestIgnorePaths = new ArrayList<>();
        if (digestIgnoreRelativePath != null) {
            try {
                Enumeration<URL> urls = classLoader.getResources(digestIgnoreRelativePath.toString());
                while (urls.hasMoreElements()) {
                    URI uri = urls.nextElement().toURI();
                    if ("jar".equalsIgnoreCase(uri.getScheme())) {
                        String uriString = uri.toString();
                        String fileUriString = uriString.substring("jar:".length(), uriString.indexOf("!/"));
                        uri = URI.create(fileUriString);
                    }
                    digestIgnorePaths.add(Path.of(uri));
                }
            } catch (URISyntaxException | IOException e) {
                throw UserError.abort("Error while looking for %s in %s", digestIgnoreRelativePath, classLoader);
            }
        }

        pathDigests = new PathDigests(filterIgnoredPathEntries(imagecp, digestIgnorePaths), filterIgnoredPathEntries(imagemp, digestIgnorePaths));
        pathDigestEntries = null;
    }

    private static List<Path> filterIgnoredPathEntries(List<Path> pathEntries, List<Path> digestIgnorePaths) {
        return pathEntries.stream().filter(pathEntry -> {
            for (Path p : digestIgnorePaths) {
                if (p.startsWith(pathEntry)) {
                    return false;
                }
            }
            return true;
        }).toList();
    }

    public JavaConstant getLibGraalLoader() {
        VMError.guarantee(libGraalLoader != null, "Invalid access to libGraalLoader before getting set up");
        return libGraalLoader;
    }

    public List<JavaConstant> getClassLoaders() {
        VMError.guarantee(classLoaders != null, "Invalid access to classLoaders before getting set up");
        return classLoaders;
    }

    /**
     * Installs the same-context annotation extractor after the guest VM configuration is available.
     */
    void setAnnotationExtractor(AnnotationExtractor extractor) {
        VMError.guarantee(annotationExtractor == null, "Annotation extractor is already initialized");
        annotationExtractor = Objects.requireNonNull(extractor);
    }

    /**
     * Returns the same-context annotation extractor selected for this image build.
     */
    AnnotationExtractor getAnnotationExtractor() {
        VMError.guarantee(annotationExtractor != null, "Annotation extractor is not initialized");
        return annotationExtractor;
    }

    /**
     * Pre-initializes the dynamic modules that {@link Proxy} creates for public-interface proxy
     * classes.
     *
     * {@link Proxy} assigns names such as {@code jdk.proxyN} lazily, when the first
     * public-interface proxy class is created for a class loader. The assigned module name depends
     * on the class loader and on the order in which proxy modules are allocated. For layered image
     * builds, that order must be stable between layer creation and later layer use, otherwise
     * classes in different layers can observe different dynamic proxy module names.
     *
     * To make the allocation deterministic, create a harmless throw-away proxy class for each
     * relevant class loader before proxy creation can be triggered indirectly by class loading,
     * configuration parsing, or analysis. {@link Runnable} is used only as a simple public
     * interface; the generated proxy classes themselves are not used.
     */
    @SuppressWarnings("deprecation")
    public void preinitializeProxyDynamicModules() {
        Set<ClassLoader> loaders = new EconomicHashSet<>(Equivalence.IDENTITY_WITH_SYSTEM_HASHCODE);
        loaders.add(null);
        loaders.add(ClassLoader.getPlatformClassLoader());
        NativeImageSystemClassLoader systemClassLoader = NativeImageSystemClassLoader.singleton();
        loaders.add(systemClassLoader.defaultSystemClassLoader);
        loaders.add(systemClassLoader);
        for (JavaConstant guestClassLoader : getClassLoaders()) {
            /*
             * GR-77847: This converts a guest class-loader constant back to a builder-hosted object.
             * Terminus must preinitialize proxy dynamic modules in the guest context instead.
             */
            loaders.add(GuestAccess.get().getSnippetReflection().asObject(ClassLoader.class, guestClassLoader));
        }

        for (ClassLoader loader : loaders) {
            Proxy.getProxyClass(loader, Runnable.class);
        }
    }

    public ModuleFinder getModulePathsFinder() {
        return ModuleFinder.of(imagemp.toArray(Path[]::new));
    }

    public void loadAllClasses(ForkJoinPool executor, ImageClassLoader imageClassLoader) {
        VMError.guarantee(!includeConfigSealed, "This method should be executed only once.");

        ValueWithOrigin<String> valueWithOrigin = FutureDefaultsOptions.predictableBuildTimeInitializationOrigin(parsedHostedOptions);
        if (valueWithOrigin != null && PredictableBuildTimeInitializationFeature.Options.InitializeNewRoots.getValue(parsedHostedOptions)) {
            /*
             * This selector mirrors -H:Preserve=all but without actually requiring to resolve
             * all selected modules, nor actually retaining any new types in the generated image.
             * This stops class initialization and disallowed object exceptions being hidden by reachability.
             */
            IncludeOptionsSupport.ExtendedOptionWithOrigin unconditionalInitializationOrigin = new IncludeOptionsSupport.ExtendedOptionWithOrigin(
                            new IncludeOptionsSupport.ExtendedOption("", PreserveOptionsSupport.PRESERVE_ALL), valueWithOrigin);
            for (ModuleReference module : getModulePathsFinder().findAll()) {
                Path modulePath = module.location().map(Path::of).orElse(null);
                if (!imageProvidedJars.contains(modulePath)) {
                    unconditionalInitializationSelectors.addModule(module.descriptor().name(), unconditionalInitializationOrigin);
                }
            }
            PreserveOptionsSupport.JDK_MODULES_TO_PRESERVE.forEach(
                            moduleName -> unconditionalInitializationSelectors.addModule(moduleName, unconditionalInitializationOrigin));
            unconditionalInitializationSelectors.addModule(ALL_UNNAMED, unconditionalInitializationOrigin);
            /*
             * unconditionalInitializationSelectors.verifyAndResolve() is intentionally not called.
             * This selector is a subset of the -H:Preserve=all selector and does not require all
             * modules and class paths to be loaded.
             */
        }

        if (isPreserveAll()) {
            String msg = """
                            This image build includes all classes from the classpath and the JDK via the %s option. This will lead to noticeably bigger images and increased startup times.
                            If you notice '--initialize-at-build-time' related errors during the build, this is because unanticipated types ended up in the image heap.\
                             The cause is one of the libraries on the classpath does not handle correctly when all elements are included in the image.
                            If this happens, please open an issue for the library whose field was containing forbidden types and correct the '--initialize-at-build-time' configuration for your build.
                            """
                            .replace("\n", System.lineSeparator())
                            .formatted(SubstrateOptionsParser.commandArgument(SubstrateOptions.Preserve, PreserveOptionsSupport.PRESERVE_ALL));
            LogUtils.warning(msg);

            var origin = new IncludeOptionsSupport.ExtendedOptionWithOrigin(new IncludeOptionsSupport.ExtendedOption("", PreserveOptionsSupport.PRESERVE_ALL), preserveAllOrigin);
            for (ModuleReference m : getModulePathsFinder().findAll()) {
                var modulePath = m.location().map(Path::of).orElse(null);
                if (!imageProvidedJars.contains(modulePath)) {
                    preserveSelectors.addModule(m.descriptor().name(), origin);
                }
            }
            PreserveOptionsSupport.JDK_MODULES_TO_PRESERVE.forEach(moduleName -> preserveSelectors.addModule(moduleName, origin));
            preserveSelectors.addModule(ALL_UNNAMED, origin);
        }

        layerSelectors.verifyAndResolve();
        preserveSelectors.verifyAndResolve();
        dynamicAccessSelectors.verifyAndResolve();

        includeConfigSealed = true;

        loadClassHandler = new LoadClassHandler(executor, imageClassLoader);
        loadClassHandler.run();

        /*
         * GR-77772: This converts a guest class-loader constant back to a builder-hosted
         * object. Terminus must keep this operation in the guest context instead.
         */
        LibGraalLoader loader = GuestAccess.get().getSnippetReflection().asObject(LibGraalLoader.class, getLibGraalLoader());
        if (loader != null) {
            /* If we have a LibGraalLoader, register its classes to the image builder */
            GuestTypes guestTypes = imageClassLoader.guestTypes;
            for (String fqn : loader.getClassModuleMap().keySet()) {
                try {
                    var clazz = ((ClassLoader) loader).loadClass(fqn);
                    imageClassLoader.registerClass(clazz);
                    guestTypes.registerType(guestTypes.getGuestAccess().lookupType(clazz));
                } catch (ClassNotFoundException e) {
                    throw GraalError.shouldNotReachHere(e, loader + " could not load class " + fqn);
                }
            }
        }
    }

    private HostedOptionParser hostedOptionParser;
    private OptionValues parsedHostedOptions;
    private List<AddExportsAndOpensAndReadsFormatValue> imageExports = List.of();
    private List<AddExportsAndOpensAndReadsFormatValue> imageOpens = List.of();
    private List<AddExportsAndOpensAndReadsFormatValue> imageReads = List.of();
    private List<String> remainingArguments;

    public HostedOptionParser setupHostedOptionParser(List<String> arguments, Predicate<OptionDescriptors> builderOptionFilter) {
        var optionParser = new HostedOptionParser(getClassLoader(), arguments, builderOptionFilter);
        remainingArguments = Collections.unmodifiableList((optionParser.parse()));

        /*
         * The image layer support needs to be configured early to correctly set the
         * class-path/module-path options. Note that parsedHostedOptions is a copy-by-value of
         * hostedOptionParser.getHostedValues(), so we want to affect the options map before it is
         * copied.
         */
        EconomicMap<OptionKey<?>, Object> hostedValues = optionParser.getHostedValues();
        HostedImageLayerBuildingSupport.processLayerOptions(hostedValues, this);
        PreserveOptionsSupport.parsePreserveOption(hostedValues, this);
        DynamicAccessDetectionFeature.parseDynamicAccessOptions(hostedValues, this);
        parsedHostedOptions = new OptionValues(hostedValues);

        if (HostedImageLayerBuildingSupport.isLayerCreateOptionEnabled(parsedHostedOptions)) {
            if (!optionParser.getRuntimeValues().isEmpty()) {
                if (LayeredImageOptions.LayeredImageDiagnosticOptions.WarnOnSharedLayerSetRuntimeOptions.getValue(parsedHostedOptions)) {
                    warn("Runtime option set in shared layer. This will be ignored.");
                    optionParser.clearRuntimeValues();
                } else {
                    throw VMError.shouldNotReachHere("It is currently disallowed to set a runtime option in a shared layer. Please set %s if you want to downgrade this error into a warning.",
                                    SubstrateOptionsParser.commandArgument(LayeredImageOptions.LayeredImageDiagnosticOptions.WarnOnSharedLayerSetRuntimeOptions, "+"));
                }
            }
        }
        this.hostedOptionParser = optionParser;
        return optionParser;
    }

    public HostedOptionParser getHostedOptionParser() {
        return hostedOptionParser;
    }

    public List<String> getRemainingArguments() {
        return remainingArguments;
    }

    public OptionValues getParsedHostedOptions() {
        return parsedHostedOptions;
    }

    /**
     * Gets a finder that locates the upgrade modules and the system modules, in that order. Upgrade
     * modules are used when mx environment variable {@code MX_BUILD_EXPLODED=true} is used.
     */
    private static ModuleFinder createUpgradeAndSystemModuleFinder() {
        ModuleFinder finder = ModuleFinder.ofSystem();
        ModuleFinder upgradeModulePath = finderFor("jdk.module.upgrade.path");
        if (upgradeModulePath != null) {
            finder = ModuleFinder.compose(upgradeModulePath, finder);
        }
        return finder;
    }

    /**
     * Creates a finder from a module path specified by the {@code prop} system property.
     */
    static ModuleFinder finderFor(String prop) {
        String s = System.getProperty(prop);
        if (s == null || s.isEmpty()) {
            return null;
        } else {
            String[] dirs = s.split(File.pathSeparator);
            Path[] paths = new Path[dirs.length];
            int i = 0;
            for (String dir : dirs) {
                paths[i++] = Path.of(dir);
            }
            return ModuleFinder.of(paths);
        }
    }

    private static void adjustBootLayerQualifiedExports(ModuleLayer layer) {
        /*
         * For all qualified exports packages of modules in the boot layer we check if layer
         * contains modules that satisfy such qualified exports. If we find a match we perform a
         * addExports.
         */
        for (Module module : ModuleLayer.boot().modules()) {
            for (ModuleDescriptor.Exports export : module.getDescriptor().exports()) {
                for (String target : export.targets()) {
                    Optional<Module> optExportTargetModule = layer.findModule(target);
                    if (optExportTargetModule.isEmpty()) {
                        continue;
                    }
                    Module exportTargetModule = optExportTargetModule.get();
                    if (module.isExported(export.source(), exportTargetModule)) {
                        continue;
                    }
                    Modules.addExports(module, export.source(), exportTargetModule);
                }
            }
        }
    }

    private void registerModulePathServiceProviders(Module module) {
        ModuleDescriptor descriptor = module.getDescriptor();
        for (ModuleDescriptor.Provides provides : descriptor.provides()) {
            serviceProviders(provides.service()).addAll(provides.providers());
        }
    }

    private LinkedHashSet<String> serviceProviders(String serviceName) {
        return serviceProviders.computeIfAbsent(serviceName, _ -> new LinkedHashSet<>());
    }

    void serviceProvidersForEach(BiConsumer<String, Collection<String>> action) {
        serviceProviders.forEach((key, val) -> action.accept(key, Collections.unmodifiableCollection(val)));
    }

    protected List<Path> modulepath() {
        return Stream.concat(imagemp.stream(), buildmp.stream()).toList();
    }

    protected List<Path> applicationModulePath() {
        return imagemp;
    }

    /**
     * Computes the system modules that are transitively read by application modules passed via
     * {@code -imagemp}.
     *
     * @param configuration module graph resolved from the image module path
     * @param applicationModuleNames module names discovered directly from the image module path
     * @return names of system modules read transitively by application modules
     */
    private Set<String> computeImageModulePathRequiredSystemModules(Configuration configuration, Set<String> applicationModuleNames) {
        Set<ResolvedModule> applicationModules = applicationModuleNames.stream()
                        .map(configuration::findModule)
                        .flatMap(Optional::stream)
                        .filter(module -> !hasFileLocation(module, imageProvidedJars::contains))
                        .collect(Collectors.toSet());
        Set<String> requiredSystemModules = transitiveReads(applicationModules).stream()
                        .map(ResolvedModule::name)
                        .filter(moduleName -> upgradeAndSystemModuleFinder.find(moduleName).isPresent())
                        .collect(Collectors.toUnmodifiableSet());
        return requiredSystemModules;
    }

    /**
     * Returns the transitive closure of {@link ResolvedModule#reads()} for {@code modules}.
     */
    private static Set<ResolvedModule> transitiveReads(Collection<ResolvedModule> modules) {
        Set<ResolvedModule> reads = new LinkedHashSet<>();
        Deque<ResolvedModule> worklist = modules.stream()
                        .flatMap(module -> module.reads().stream())
                        .collect(Collectors.toCollection(ArrayDeque::new));
        while (!worklist.isEmpty()) {
            ResolvedModule module = worklist.removeFirst();
            if (reads.add(module)) {
                module.reads().forEach(worklist::add);
            }
        }
        return Set.copyOf(reads);
    }

    /**
     * Tests whether {@code module} has a {@code file:} location accepted by {@code matches}.
     */
    private static boolean hasFileLocation(ResolvedModule module, Predicate<Path> matches) {
        return module.reference().location().stream()
                        .filter(uri -> "file".equalsIgnoreCase(uri.getScheme()))
                        .map(Path::of)
                        .anyMatch(matches);
    }

    public Optional<Module> findModule(String moduleName) {
        return moduleLayerForImageBuild.findModule(moduleName);
    }

    void processClassLoaderOptions() {

        if (NativeImageClassLoaderOptions.ListModules.getValue(parsedHostedOptions)) {
            processListModulesOption(moduleLayerForImageBuild);
        }

        imageExports = processOption(NativeImageClassLoaderOptions.AddExports).filter(NativeImageClassLoaderSupport::hasPackage).toList();
        for (var export : imageExports) {
            if (export.targetModules.isEmpty()) {
                Modules.addExportsToAllUnnamed(export.module, export.packageName);
            } else {
                for (Module target : export.targetModules) {
                    Modules.addExports(export.module, export.packageName, target);
                }
            }
        }
        imageOpens = processOption(NativeImageClassLoaderOptions.AddOpens).filter(NativeImageClassLoaderSupport::hasPackage).toList();
        for (var open : imageOpens) {
            if (open.targetModules.isEmpty()) {
                Modules.addOpensToAllUnnamed(open.module, open.packageName);
            } else {
                for (Module target : open.targetModules) {
                    Modules.addOpens(open.module, open.packageName, target);
                }
            }
        }
        imageReads = processOption(NativeImageClassLoaderOptions.AddReads).toList();
        for (var read : imageReads) {
            if (read.allUnnamed) {
                ReflectionUtil.invokeMethod(implAddReadsAllUnnamed, read.module);
            }
            for (Module targetModule : read.targetModules) {
                Modules.addReads(read.module, targetModule);
            }
        }
        NativeImageClassLoaderOptions.EnableNativeAccess.getValue(parsedHostedOptions).values().forEach(moduleName -> {
            if (ALL_UNNAMED.equals(moduleName)) {
                ReflectionUtil.invokeMethod(implAddEnableNativeAccessToAllUnnamed, null);
            } else {
                Module module = findModule(moduleName).orElseThrow(() -> userWarningModuleNotFound(NativeImageClassLoaderOptions.EnableNativeAccess, moduleName));
                ReflectionUtil.invokeMethod(implAddEnableNativeAccess, module);
            }
        });
    }

    /**
     * Print a specially-formatted warning to stderr for compatibility with the output of `java`.
     */
    private static void warn(String message) {
        // Checkstyle: Allow raw info or warning printing - begin
        // Checkstyle: allow System.err (for JDK compatibility)
        System.err.println("WARNING: " + message);
        // Checkstyle: disallow System.err
        // Checkstyle: Allow raw info or warning printing - end
    }

    private static void processListModulesOption(ModuleLayer layer) {
        Class<?> launcherHelperClass = ReflectionUtil.lookupClass(false, "sun.launcher.LauncherHelper");
        Method initOutputMethod = ReflectionUtil.lookupMethod(launcherHelperClass, "initOutput", boolean.class);
        Method showModuleMethod = ReflectionUtil.lookupMethod(launcherHelperClass, "showModule", ModuleReference.class);

        boolean first = true;
        for (ModuleLayer moduleLayer : allLayers(layer)) {
            List<ResolvedModule> resolvedModules = moduleLayer.configuration().modules().stream()
                            .sorted(Comparator.comparing(ResolvedModule::name))
                            .toList();
            if (first) {
                try {
                    initOutputMethod.invoke(null, false);
                } catch (ReflectiveOperationException e) {
                    throw VMError.shouldNotReachHere("Unable to use " + initOutputMethod + " to set printing with " + showModuleMethod + " to System.out.", e);
                }
                first = false;
            } else if (!resolvedModules.isEmpty()) {
                System.out.println();
            }
            for (ResolvedModule resolvedModule : resolvedModules) {
                try {
                    showModuleMethod.invoke(null, resolvedModule.reference());
                } catch (ReflectiveOperationException e) {
                    throw VMError.shouldNotReachHere("Unable to use " + showModuleMethod + " for printing list of modules.", e);
                }
            }
        }

        throw new InterruptImageBuilding("");
    }

    public void propagateQualifiedExports(String fromTargetModule, String toTargetModule) {
        Optional<Module> optFromTarget = moduleLayerForImageBuild.findModule(fromTargetModule);
        Optional<Module> optToTarget = moduleLayerForImageBuild.findModule(toTargetModule);
        VMError.guarantee(optFromTarget.isPresent() && optToTarget.isPresent());
        Module toTarget = optToTarget.get();
        Module fromTarget = optFromTarget.get();

        allLayers(moduleLayerForImageBuild).stream().flatMap(layer -> layer.modules().stream()).forEach(m -> {
            if (!m.equals(toTarget)) {
                for (String p : m.getPackages()) {
                    if (m.isExported(p, fromTarget)) {
                        Modules.addExports(m, p, toTarget);
                    }
                    if (m.isOpen(p, fromTarget)) {
                        Modules.addOpens(m, p, toTarget);
                    }
                }
            }
        });
    }

    public static List<ModuleLayer> allLayers(ModuleLayer moduleLayer) {
        /** Implementation taken from {@link ModuleLayer#layers()} */
        List<ModuleLayer> allLayers = new ArrayList<>();
        EconomicSet<ModuleLayer> visited = EconomicSet.create();
        Deque<ModuleLayer> stack = new ArrayDeque<>();
        visited.add(moduleLayer);
        stack.push(moduleLayer);

        while (!stack.isEmpty()) {
            ModuleLayer layer = stack.pop();
            allLayers.add(layer);

            // push in reverse order
            for (int i = layer.parents().size() - 1; i >= 0; i--) {
                ModuleLayer parent = layer.parents().get(i);
                if (!visited.contains(parent)) {
                    visited.add(parent);
                    stack.push(parent);
                }
            }
        }
        return allLayers;
    }

    private Stream<AddExportsAndOpensAndReadsFormatValue> processOption(OptionKey<AccumulatingLocatableMultiOptionValue.Strings> specificOption) {
        var valuesWithOrigins = specificOption.getValue(parsedHostedOptions).getValuesWithOrigins();
        return valuesWithOrigins.flatMap(valWithOrig -> {
            try {
                return Stream.of(asAddExportsAndOpensAndReadsFormatValue(specificOption, valWithOrig));
            } catch (FindException e) {
                warn(e.getMessage());
                return Stream.empty();
            }
        });
    }

    public void setupLibGraalClassLoader() {
        var className = SubstrateOptions.LibGraalClassLoader.getValue(parsedHostedOptions);
        var guestAccess = GuestAccess.get();
        JavaConstant nativeImageClassLoader = getGuestClassLoader();
        if (!className.isEmpty()) {
            String nameOption = SubstrateOptionsParser.commandArgument(SubstrateOptions.LibGraalClassLoader, className);
            JavaConstant loaderClass;
            try {
                loaderClass = guestAccess.invokeStatic(guestAccess.elements.java_lang_Class_forName,
                                guestAccess.asGuestString(className), JavaConstant.forBoolean(true), nativeImageClassLoader);
            } catch (InvocationException e) {
                throw VMError.shouldNotReachHere("Class named by " + nameOption + " could not be loaded.", e);
            }
            var loaderType = guestAccess.getProviders().getConstantReflection().asJavaType(loaderClass);
            if (!guestAccess.lookupType(LibGraalLoader.class).isAssignableFrom(loaderType)) {
                throw VMError.shouldNotReachHere("Class named by " + nameOption + " does not implement " + LibGraalLoader.class + '.');
            }
            libGraalLoader = guestAccess.invoke(JVMCIReflectionUtil.getDeclaredConstructor(false, loaderType), null);
            classLoaders = List.of(libGraalLoader, nativeImageClassLoader);
        } else {
            libGraalLoader = JavaConstant.NULL_POINTER;
            classLoaders = List.of(nativeImageClassLoader);
        }
    }

    public void allClassesLoaded() {
        if (loadClassHandler != null) {
            GuestTypes guestTypes = loadClassHandler.imageClassLoader.guestTypes;
            guestTypes.validatePackageInclusionRequests(loadClassHandler.includePackages, LayeredImageOptions.LayerCreate, getParsedHostedOptions());
            guestTypes.validatePackageInclusionRequests(loadClassHandler.preservePackages, SubstrateOptions.Preserve, getParsedHostedOptions());
            loadClassHandler = null;
        }
    }

    public Path getLayerFile() {
        return layerFile;
    }

    public void setLayerFile(Path layerFile) {
        this.layerFile = layerFile;
    }

    List<AddExportsAndOpensAndReadsFormatValue> getImageExports() {
        return imageExports;
    }

    List<AddExportsAndOpensAndReadsFormatValue> getImageOpens() {
        return imageOpens;
    }

    List<AddExportsAndOpensAndReadsFormatValue> getImageReads() {
        return imageReads;
    }

    private static boolean hasPackage(AddExportsAndOpensAndReadsFormatValue value) {
        if (value.module.getPackages().contains(value.packageName)) {
            return true;
        }
        warn("package " + value.packageName + " not in " + value.module.getName());
        return false;
    }

    record AddExportsAndOpensAndReadsFormatValue(Module module, String packageName,
                    List<Module> targetModules, boolean allUnnamed) {
    }

    private AddExportsAndOpensAndReadsFormatValue asAddExportsAndOpensAndReadsFormatValue(OptionKey<?> option, ValueWithOrigin<String> valueOrigin) {
        OptionOrigin optionOrigin = valueOrigin.origin();
        String optionValue = valueOrigin.value();

        boolean reads = option.equals(NativeImageClassLoaderOptions.AddReads);
        String format = reads ? NativeImageClassLoaderOptions.AddReadsFormat : NativeImageClassLoaderOptions.AddExportsAndOpensFormat;
        String syntaxErrorMessage = " Allowed value format: " + format;

        /*
         * Parsing logic mimics jdk.internal.module.ModuleBootstrap.decode(String)
         */

        int equalsPos = optionValue.indexOf("=");
        if (equalsPos <= 0) {
            throw userErrorAddExportsAndOpensAndReads(option, optionOrigin, optionValue, syntaxErrorMessage);
        }

        String modulePackage = optionValue.substring(0, equalsPos);
        String targetModuleNames = optionValue.substring(equalsPos + 1);

        if (targetModuleNames.isEmpty()) {
            throw userErrorAddExportsAndOpensAndReads(option, optionOrigin, optionValue, syntaxErrorMessage);
        }

        List<String> targetModuleNamesList = new ArrayList<>();
        for (String s : targetModuleNames.split(",")) {
            if (!s.isEmpty()) {
                targetModuleNamesList.add(s);
            }
        }
        if (targetModuleNamesList.isEmpty()) {
            throw userErrorAddExportsAndOpensAndReads(option, optionOrigin, optionValue, syntaxErrorMessage);
        }

        String moduleName;
        String packageName;
        if (reads) {
            moduleName = modulePackage;
            packageName = null;
        } else {
            String[] moduleAndPackage = modulePackage.split("/");
            if (moduleAndPackage.length != 2) {
                throw userErrorAddExportsAndOpensAndReads(option, optionOrigin, optionValue, syntaxErrorMessage);
            }

            moduleName = moduleAndPackage[0];
            packageName = moduleAndPackage[1];
            if (moduleName.isEmpty() || packageName.isEmpty()) {
                throw userErrorAddExportsAndOpensAndReads(option, optionOrigin, optionValue, syntaxErrorMessage);
            }
        }

        Module module = findModule(moduleName).orElseThrow(() -> {
            throw userWarningModuleNotFound(option, moduleName);
        });
        boolean allUnnamed = targetModuleNamesList.contains(ALL_UNNAMED);
        List<Module> targetModules;
        if (allUnnamed && !reads) {
            targetModules = Collections.emptyList();
        } else {
            targetModules = targetModuleNamesList.stream()
                            .filter(mn -> !mn.equals(ALL_UNNAMED))
                            .map(mn -> findModule(mn)
                                            .orElseThrow(() -> userWarningModuleNotFound(option, mn)))
                            .collect(Collectors.toList());
        }
        return new AddExportsAndOpensAndReadsFormatValue(module, packageName, targetModules, allUnnamed);
    }

    private static UserError.UserException userErrorAddExportsAndOpensAndReads(OptionKey<?> option, OptionOrigin origin, String value, String detailMessage) {
        Objects.requireNonNull(detailMessage, "missing detailMessage");
        return UserError.abort("Invalid option %s provided by %s.%s", SubstrateOptionsParser.commandArgument(option, value), origin, detailMessage);
    }

    private static FindException userWarningModuleNotFound(OptionKey<?> option, String moduleName) {
        String optionName = SubstrateOptionsParser.commandArgument(option, "");
        return new FindException("Unknown module: " + moduleName + " specified to " + optionName);
    }

    Class<?> loadClassFromModule(Module module, String className) {
        assert isModuleClassLoader(classLoader, module.getClassLoader()) : "Argument `module` is java.lang.Module from unknown ClassLoader";
        return Class.forName(module, className);
    }

    private static boolean isModuleClassLoader(ClassLoader loader, ClassLoader moduleClassLoader) {
        if (moduleClassLoader == loader) {
            return true;
        } else {
            if (loader == null) {
                return false;
            }
            return isModuleClassLoader(loader.getParent(), moduleClassLoader);
        }
    }

    private static UnmodifiableEconomicSet<Path> parseImageProvidedJarsProperty() {
        EconomicSet<Path> imageProvidedJars = EconomicSet.create();
        String args = System.getProperty(SharedConstants.IMAGE_PROVIDED_JARS_ENV_VARIABLE, "");
        if (!args.isEmpty()) {
            String[] parts = args.split(File.pathSeparator);
            for (String part : parts) {
                imageProvidedJars.add(Path.of(part));
            }
        }
        return imageProvidedJars; // unmodifiable
    }

    record PackageRequest(Set<String> requestedPackages,
                    List<LayerOptionsSupport.PackageOptionValue> requestedPackageWildcards) {
        public static PackageRequest create(Set<LayerOptionsSupport.PackageOptionValue> javaPackagesToInclude) {
            Set<String> tempRequestedPackages = new LinkedHashSet<>();
            List<LayerOptionsSupport.PackageOptionValue> tempRequestedPackageWildcards = new ArrayList<>();
            for (LayerOptionsSupport.PackageOptionValue value : javaPackagesToInclude) {
                if (value.isWildcard()) {
                    tempRequestedPackageWildcards.add(value);
                } else {
                    tempRequestedPackages.add(value.name());
                }
            }
            return new PackageRequest(Collections.unmodifiableSet(tempRequestedPackages), List.copyOf(tempRequestedPackageWildcards));
        }

        public boolean shouldInclude(String packageName) {
            if (requestedPackages.contains(packageName)) {
                return true;
            }
            for (LayerOptionsSupport.PackageOptionValue requestedPackageWildcard : requestedPackageWildcards) {
                if (packageName.startsWith(requestedPackageWildcard.name())) {
                    return true;
                }
            }
            return false;
        }

    }

    private final class LoadClassHandler {

        private final ForkJoinPool executor;
        private final ImageClassLoader imageClassLoader;

        LongAdder entriesProcessed;
        volatile String currentlyProcessedEntry;
        boolean initialReport;

        PackageRequest includePackages;
        PackageRequest preservePackages;

        private LoadClassHandler(ForkJoinPool executor, ImageClassLoader imageClassLoader) {
            this.executor = executor;
            this.imageClassLoader = imageClassLoader;

            entriesProcessed = new LongAdder();
            currentlyProcessedEntry = "Unknown Entry";
            initialReport = true;

            includePackages = PackageRequest.create(layerSelectors.packages.keySet());
            preservePackages = PackageRequest.create(preserveSelectors.packages.keySet());
        }

        private enum InitModuleAction {
            LoadLink,
            LoadLinkAndRegisterTypes;

            boolean registerTypes() {
                return this == LoadLinkAndRegisterTypes;
            }
        }

        private void run() {
            ScheduledExecutorService scheduledExecutor = Executors.newSingleThreadScheduledExecutor();
            try {
                scheduledExecutor.scheduleAtFixedRate(() -> {
                    if (initialReport) {
                        initialReport = false;
                        System.out.println("Loading classes is taking a long time. This can be caused by class- or module-path entries that point to large directory structures.");
                    }
                    System.out.println("Total processed entries: " + entriesProcessed.longValue() + ", current entry: " + currentlyProcessedEntry);
                }, 5, 1, TimeUnit.MINUTES);

                /*
                 * Modules for which LoadClassHandler.initModule must be called explicitly. The
                 * reasons differ by module, so each entry must document why the initModule
                 * processing is needed.
                 */
                EconomicMap<String, InitModuleAction> modulesRequiringInitModule = EconomicMap.create();
                /*
                 * The -H:Preserve=package=... suboption can request packages from java.base, such
                 * as sun.invoke.util, so initModule must scan java.base for those classes/packages.
                 */
                modulesRequiringInitModule.put("java.base", InitModuleAction.LoadLink);
                /*
                 * Ensure generated @NodeIntrinsic plugin classes from jdk.graal.compiler are
                 * eagerly registered before analysis starts parsing code that uses them, e.g.
                 * BranchProbabilityNode.probability(...) and UnreachableNode.unreachable().
                 */
                modulesRequiringInitModule.put("jdk.graal.compiler", InitModuleAction.LoadLinkAndRegisterTypes);
                /*
                 * Ensure enterprise nodes, snippets, and lowering code are eagerly available before
                 * image compilation reaches them, e.g. EE CopyOfSnippets / CopyOfNode lowering.
                 */
                modulesRequiringInitModule.put("com.oracle.graal.graal_enterprise", InitModuleAction.LoadLinkAndRegisterTypes);
                /*
                 * Word and C interface types such as WordPointer and CCharPointer must be available
                 * during analysis for native-image hosted intrinsics.
                 */
                modulesRequiringInitModule.put("org.graalvm.nativeimage", InitModuleAction.LoadLinkAndRegisterTypes);
                /*
                 * libjvmcicompiler analysis reaches JNIUtil and needs the org.graalvm.jniutils
                 * word-based JNI interfaces eagerly available. A cleaner fix would package jniutils
                 * only for image builds that need it, but that is blocked by the currently built-in
                 * org.graalvm.truffle.runtime module depending on org.graalvm.jniutils. Defer that
                 * packaging cleanup to GR-74275.
                 */
                modulesRequiringInitModule.put("org.graalvm.jniutils", InitModuleAction.LoadLinkAndRegisterTypes);

                upgradeAndSystemModuleFinder.findAll().stream()
                                .map(v -> v.descriptor().name())
                                .filter(n -> getJavaModuleNamesToInclude().contains(n) || getJavaModuleNamesToPreserve().contains(n))
                                .distinct().forEach(mn -> modulesRequiringInitModule.putIfAbsent(mn, InitModuleAction.LoadLinkAndRegisterTypes));

                Set<String> explicitlyAddedModules = HostedModuleSupport.parseModuleSetModifierProperty(HostedModuleSupport.PROPERTY_IMAGE_EXPLICITLY_ADDED_MODULES);
                for (String moduleName : imageModulePathRequiredSystemModules) {
                    /*
                     * Application module-path entries can require system modules that are already
                     * visible to the builder VM. BootClassRegistry resolves a runtime-loaded boot
                     * class' package to its jimage module, e.g. javax.xml.namespace.QName to
                     * java.xml, through the runtime BuiltinClassLoader.packageToModule metadata.
                     * Load and link these modules so their package descriptors are included in the
                     * synthesized runtime boot module layer, without registering their classes as
                     * analysis types.
                     */
                    modulesRequiringInitModule.putIfAbsent(moduleName, InitModuleAction.LoadLink);
                }

                for (ModuleReference moduleReference : upgradeAndSystemModuleFinder.findAll()) {
                    String moduleName = moduleReference.descriptor().name();
                    InitModuleAction action = modulesRequiringInitModule.get(moduleName);
                    if (explicitlyAddedModules.contains(moduleName) && action == null) {
                        /*
                         * Make sure --add-modules can be used to make -H:Preserve=package= work for
                         * built-in modules other than java.base.
                         */
                        action = InitModuleAction.LoadLink;
                    }
                    if (action != null) {
                        initModule(moduleReference, action.registerTypes());
                    }
                }

                for (ModuleReference moduleReference : modulepathModuleFinder.findAll()) {
                    /*
                     * For all modules on the imageMP we need tracking so that e.g.
                     * -H:Preserve=package= works for them.
                     */
                    initModule(moduleReference, true);
                }

                classpath().forEach(this::loadClassesFromPath);
            } finally {
                scheduledExecutor.shutdown();
            }
        }

        /**
         * Determines if {@code moduleReference} refers to a module that is visible to the guest
         * context. This is a temporary measure for Terminus to limit scanning of classes to only
         * those visible to the guest context when it differs from the host context.
         */
        private boolean isVisibleToGuest(ModuleReference moduleReference) {
            if (!imageClassLoader.guestTypes.getGuestAccess().isFullyIsolated()) {
                // Guest and host see the same paths
                return true;
            }
            URI uri = moduleReference.location().get();
            for (var jar : imageProvidedJars) {
                if (jar.toUri().equals(uri)) {
                    return true;
                }
            }
            return false;
        }

        private void initModule(ModuleReference moduleReference, boolean registerTypes) {
            String moduleReferenceLocation = moduleReference.location().map(URI::toString).orElse("UnknownModuleReferenceLocation");
            currentlyProcessedEntry = moduleReferenceLocation;
            Optional<Module> optionalModule = findModule(moduleReference.descriptor().name());
            if (optionalModule.isEmpty()) {
                return;
            }

            boolean visibleToGuest = isVisibleToGuest(moduleReference);
            if (!visibleToGuest && !registerTypes) {
                return;
            }

            try (ModuleReader moduleReader = moduleReference.open()) {
                Module module = optionalModule.get();
                final boolean includeUnconditionally = layerSelectors.moduleNames().contains(module.getName());
                final boolean initializeUnconditionally = unconditionalInitializationSelectors.moduleNames().contains(module.getName());
                final boolean preserveModule = preserveSelectors.moduleNames().contains(module.getName());
                var container = moduleReference.location().orElseThrow();
                final boolean isBuilderContainer = ModuleLayer.boot().equals(module.getLayer());
                if (isBuilderContainer) {
                    imageClassLoader.guestTypes.builderURILocations.add(container);
                }
                final boolean isInImageModulePathOfLayeredBuild = pathDigests != null && pathDigests.mpDigests.containsKey(container);
                final boolean isJar = ClasspathUtils.isJar(Path.of(container));
                try (Stream<String> moduleResources = moduleReaderListFollowSymlinks(moduleReader, container)) {
                    moduleResources.forEach(moduleResource -> {
                        char fileSystemSeparatorChar = '/';
                        String className = extractClassName(moduleResource, fileSystemSeparatorChar);
                        if (className != null) {
                            currentlyProcessedEntry = moduleReferenceLocation + fileSystemSeparatorChar + moduleResource;
                            if (visibleToGuest) {
                                executor.execute(() -> handleClassFileName(container, module, className, includeUnconditionally, registerTypes, preserveModule, isBuilderContainer,
                                                initializeUnconditionally));
                            } else {
                                executor.execute(() -> {
                                    handleBuilderModuleClassFileName(module, className, registerTypes);
                                });
                            }
                        }
                        if (isInImageModulePathOfLayeredBuild) {
                            executor.execute(() -> PathDigests.storePathFileDigest(container, moduleResource, isJar, pathDigests.mpDigests));
                        }
                        entriesProcessed.increment();
                    });
                }
            } catch (IOException e) {
                throw new RuntimeException("Unable get list of resources in module" + moduleReference.descriptor().name(), e);
            }
        }

        /**
         * This method extends {@link ModuleReader#list} with the ability to follow symlinks when
         * the given {@link ModuleReader} corresponds to a
         * {@code jdk.internal.module.ModuleReferences$ExplodedModuleReader} (i.e.,
         * {@code container} is a directory which contains the contents of the module).
         * <p>
         * Class loaders can load resources pointed to by a symlink present on the modulepath,
         * meaning the extension below is necessary if we want to keep track of such resources
         * (e.g., for digest computation in layered builds).
         */
        @SuppressWarnings("resource")
        private Stream<String> moduleReaderListFollowSymlinks(ModuleReader reader, URI container) throws IOException {
            if (explodedModuleReaderClass == null || !reader.getClass().isAssignableFrom(explodedModuleReaderClass)) {
                return reader.list();
            }

            Path dir = Path.of(container);
            // See {@code jdk.internal.module.ModuleReferences$ExplodedModuleReader#list}.
            return Files.walk(dir, Integer.MAX_VALUE, FileVisitOption.FOLLOW_LINKS)
                            .map(f -> Resources.toResourceName(dir, f))
                            .filter(Predicate.not(String::isEmpty));
        }

        private void loadClassesFromPath(Path path) {
            final boolean includeUnconditionally = layerSelectors.classpathEntries().contains(path);
            final boolean includeAllMetadata = preserveSelectors.classpathEntries().contains(path);
            final boolean initializeUnconditionally = unconditionalInitializationSelectors.classpathEntries().contains(path);
            if (ClasspathUtils.isJar(path)) {
                try {
                    URI container = path.toAbsolutePath().toUri();
                    URI jarURI = new URI("jar:" + container);
                    FileSystem probeJarFileSystem;
                    try {
                        probeJarFileSystem = FileSystems.newFileSystem(jarURI, Collections.emptyMap());
                    } catch (UnsupportedOperationException e) {
                        /* Silently ignore invalid jar-files on image-classpath */
                        probeJarFileSystem = null;
                    }
                    if (probeJarFileSystem != null) {
                        try (FileSystem jarFileSystem = probeJarFileSystem) {
                            loadClassesFromPath(container, jarFileSystem.getPath("/"), null, Collections.emptySet(), includeUnconditionally, includeAllMetadata, initializeUnconditionally, true);
                        }
                    }
                } catch (ClosedByInterruptException ignored) {
                    throw new InterruptImageBuilding();
                } catch (IOException | URISyntaxException e) {
                    throw VMError.shouldNotReachHere(e);
                }
            } else {
                URI container = path.toUri();
                loadClassesFromPath(container, path, ClassUtil.CLASS_MODULE_PATH_EXCLUDE_DIRECTORIES_ROOT, ClassUtil.CLASS_MODULE_PATH_EXCLUDE_DIRECTORIES, includeUnconditionally,
                                includeAllMetadata, initializeUnconditionally, false);
            }
        }

        private static final String CLASS_EXTENSION = ".class";

        private void loadClassesFromPath(URI container, Path root, Path excludeRoot, Set<Path> excludes, boolean includeUnconditionally, boolean includeAllMetadata,
                        boolean initializeUnconditionally, boolean isJar) {
            boolean useFilter = root.equals(excludeRoot);
            if (useFilter) {
                String excludesStr = excludes.stream().map(Path::toString).collect(Collectors.joining(", "));
                LogUtils.warning("Using directory %s on classpath is discouraged. Reading classes/resources from directories %s will be suppressed.", excludeRoot, excludesStr);
            }
            FileVisitor<Path> visitor = new SimpleFileVisitor<>() {
                private final char fileSystemSeparatorChar = root.getFileSystem().getSeparator().charAt(0);
                private final boolean isInImageClassPathOfLayeredBuild = pathDigests != null && pathDigests.getCpDigests().containsKey(container);

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    currentlyProcessedEntry = dir.toUri().toString();
                    if (useFilter && excludes.contains(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return super.preVisitDirectory(dir, attrs);
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    assert !excludes.contains(file.getParent()) : "Visiting file '" + file + "' with excluded parent directory";
                    String fileName = root.relativize(file).toString();
                    registerClassPathServiceProviders(fileName, file);
                    String className = extractClassName(fileName, fileSystemSeparatorChar);
                    if (className != null) {
                        currentlyProcessedEntry = file.toUri().toString();
                        executor.execute(() -> handleClassFileName(container, null, className, includeUnconditionally, true, includeAllMetadata, false, initializeUnconditionally));
                    }
                    if (isInImageClassPathOfLayeredBuild) {
                        executor.execute(() -> PathDigests.storePathFileDigest(container, fileName, isJar, pathDigests.cpDigests));
                    }
                    entriesProcessed.increment();
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    /* Silently ignore inaccessible files or directories. */
                    return FileVisitResult.CONTINUE;
                }
            };

            try {
                Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, visitor);
            } catch (IOException ex) {
                throw VMError.shouldNotReachHere(ex);
            }
        }

        private static final String SERVICE_PREFIX = "META-INF/services/";
        private static final String SERVICE_PREFIX_VARIANT = File.separatorChar == '/' ? null : SERVICE_PREFIX.replace('/', File.separatorChar);

        private void registerClassPathServiceProviders(String fileName, Path serviceRegistrationFile) {
            boolean found = fileName.startsWith(SERVICE_PREFIX) || (SERVICE_PREFIX_VARIANT != null && fileName.startsWith(SERVICE_PREFIX_VARIANT));
            if (!found) {
                return;
            }
            Path serviceFileName = serviceRegistrationFile.getFileName();
            if (serviceFileName == null) {
                return;
            }
            String serviceName = serviceFileName.toString();
            if (!serviceName.isEmpty()) {
                List<String> providerNames = new ArrayList<>();
                try (Stream<String> serviceConfig = Files.lines(serviceRegistrationFile)) {
                    serviceConfig.forEach(ln -> {
                        int ci = ln.indexOf('#');
                        String providerName = (ci >= 0 ? ln.substring(0, ci) : ln).trim();
                        if (!providerName.isEmpty()) {
                            providerNames.add(providerName);
                        }
                    });
                } catch (Exception e) {
                    LogUtils.warning("Image builder cannot read service configuration file " + fileName);
                }
                if (!providerNames.isEmpty()) {
                    LinkedHashSet<String> providersForService = serviceProviders(serviceName);
                    synchronized (providersForService) {
                        providersForService.addAll(providerNames);
                    }
                }
            }
        }

        /**
         * Take a file name from a possibly-multi-versioned jar file and remove the versioning
         * information. See
         * <a href="https://docs.oracle.com/javase/9/docs/api/java/util/jar/JarFile.html">...</a>
         * for the specification of the versioning strings.
         * <p>
         * Then, depend on the JDK class loading mechanism to prefer the appropriately-versioned
         * class when the class is loaded. The same class name be loaded multiple times, but each
         * request will return the same appropriately-versioned class. If a higher-versioned class
         * is not available in a lower-versioned JDK, a ClassNotFoundException will be thrown, which
         * will be handled appropriately.
         */
        private String extractClassName(String fileName, char fileSystemSeparatorChar) {
            if (!fileName.endsWith(CLASS_EXTENSION)) {
                return null;
            }
            String versionedPrefix = "META-INF/versions/";
            String versionedSuffix = "/";
            String result = fileName;
            if (fileName.startsWith(versionedPrefix)) {
                final int versionedSuffixIndex = fileName.indexOf(versionedSuffix, versionedPrefix.length());
                if (versionedSuffixIndex >= 0) {
                    result = fileName.substring(versionedSuffixIndex + versionedSuffix.length());
                }
            }
            String strippedClassFileName = result.substring(0, result.length() - CLASS_EXTENSION.length());
            return strippedClassFileName.equals("module-info") ? null : strippedClassFileName.replace(fileSystemSeparatorChar, '.');
        }

        /**
         * Processes the name of a class discovered while scanning a classpath or module-path
         * origin.
         */
        private void handleClassFileName(URI container, Module module, String className, boolean includeUnconditionally, boolean registerTypes, boolean preserveReflectionMetadata,
                        boolean isBuilderContainer, boolean initializeUnconditionally) {
            handleClassFileNameInBuilderContext(module, className, registerTypes);

            imageClassLoader.guestTypes.handleClassFileName(container,
                            module,
                            className,
                            packageName(className),
                            includeUnconditionally,
                            registerTypes,
                            preserveReflectionMetadata,
                            isBuilderContainer,
                            initializeUnconditionally,
                            includePackages,
                            preservePackages);

            imageClassLoader.watchdog.recordActivity();
        }

        private void handleClassFileNameInBuilderContext(Module module, String className, boolean registerTypes) {
            Class<?> clazz = null;
            try {
                clazz = imageClassLoader.forName(className, module);
            } catch (AssertionError error) {
                VMError.shouldNotReachHere(error);
            } catch (ClassNotFoundException | SecurityException | LinkageError t) {
                LinkageError le = t instanceof LinkageError l ? l : (LinkageError) new NoClassDefFoundError(className).initCause(t);
                ImageClassLoader.handleClassLoadingError(le, "host: resolving class %s in %s", className, module);
            }

            if (clazz != null && registerTypes) {
                imageClassLoader.registerClass(clazz);
            }
        }

        private void handleBuilderModuleClassFileName(Module module, String className, boolean registerTypes) {
            Class<?> clazz = null;
            try {
                clazz = imageClassLoader.forName(className, module);
            } catch (AssertionError error) {
                VMError.shouldNotReachHere(error);
            } catch (ClassNotFoundException | SecurityException | LinkageError t) {
                LinkageError le = t instanceof LinkageError l ? l : (LinkageError) new NoClassDefFoundError(className).initCause(t);
                ImageClassLoader.handleClassLoadingError(le, "host: resolving class %s in %s", className, module);
            }

            if (clazz != null && registerTypes) {
                imageClassLoader.registerBuilderClass(clazz);
            }
            imageClassLoader.watchdog.recordActivity();
        }
    }

    private static String packageName(String className) {
        int packageSep = className.lastIndexOf('.');
        return packageSep > 0 ? className.substring(0, packageSep) : "";
    }

    public Set<String> getJavaModuleNamesToInclude() {
        return layerSelectors.moduleNames();
    }

    public Set<String> getJavaModuleNamesToPreserve() {
        return preserveSelectors.moduleNames();
    }

    public Set<Path> getJavaPathsToInclude() {
        return layerSelectors.classpathEntries();
    }

    public Set<Path> getClassPathEntriesToPreserve() {
        return preserveSelectors.classpathEntries();
    }

    public void setPreserveAll(ValueWithOrigin<String> valueWithOrigin) {
        this.preserveAllOrigin = valueWithOrigin;
    }

    public void setTrackAllDynamicAccess(ValueWithOrigin<String> valueWithOrigin) {
        var origin = new IncludeOptionsSupport.ExtendedOptionWithOrigin(new IncludeOptionsSupport.ExtendedOption("", DynamicAccessDetectionFeature.TRACK_ALL), valueWithOrigin);
        for (ModuleReference m : getModulePathsFinder().findAll()) {
            var modulePath = m.location().map(Path::of).orElse(null);
            if (!imageProvidedJars.contains(modulePath)) {
                dynamicAccessSelectors.addModule(m.descriptor().name(), origin);
            }
        }
        dynamicAccessSelectors.addModule(ALL_UNNAMED, origin);
    }

    public class IncludeSelectors {
        private static final String CLASS_INCLUSION_SEALED_MSG = "Class inclusion configuration is already sealed.";

        /**
         * This is non-null if {@link NativeImageClassLoaderSupport#ALL_UNNAMED} is used as a module
         * preserve selector. With this enabled, all elements from all class-path entries are
         * preserved.
         */
        private ValueWithOrigin<?> preserveClassPathOrigin;
        private final Map<String, IncludeOptionsSupport.ExtendedOptionWithOrigin> moduleNames = new LinkedHashMap<>();
        private final Map<IncludeOptionsSupport.PackageOptionValue, IncludeOptionsSupport.ExtendedOptionWithOrigin> packages = new LinkedHashMap<>();
        private final Map<Path, IncludeOptionsSupport.ExtendedOptionWithOrigin> classpathEntries = new LinkedHashMap<>();
        private final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> option;

        public IncludeSelectors(HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> option) {
            this.option = option;
        }

        public void verifyAndResolve() {
            verifyAllRequestedModulesPresent();
            verifyClasspathEntriesPresentAndResolve();
        }

        /**
         * Verify all requested class-path entries are on the application class-path and resolve
         * them.
         */
        private void verifyClasspathEntriesPresentAndResolve() {
            EconomicSet<Path> resolvedJavaPathsToInclude = EconomicSet.create();
            List<String> missingClassPathEntries = new ArrayList<>();
            classpathEntries.keySet().forEach(requestedCPEntry -> {
                Optional<Path> optResolvedEntry = toRealPath(requestedCPEntry).findAny();
                if (optResolvedEntry.isPresent()) {
                    Path resolvedEntry = optResolvedEntry.get();
                    if (applicationClassPath().contains(resolvedEntry)) {
                        resolvedJavaPathsToInclude.add(resolvedEntry);
                        return;
                    }
                }
                missingClassPathEntries.add(requestedCPEntry.toString());
            });

            if (!missingClassPathEntries.isEmpty()) {
                boolean plural = missingClassPathEntries.size() > 1;
                String pluralS = plural ? "s" : "";
                String pluralEntries = plural ? "entries" : "entry";
                String msg = String.format("Class-path entry request%s (path=...) %s do not match the application class-path %s. Provide a class-path that contains the %s or remove %s from option.",
                                pluralS, String.join(", ", missingClassPathEntries), pluralEntries,
                                pluralEntries, pluralEntries);
                String listOfOptions = missingClassPathEntries.stream()
                                .map(Path::of)
                                .map(classpathEntries::get)
                                .map(this::originatingOptionString)
                                .distinct()
                                .collect(singleOrMultiLine(plural));
                msg += String.format(" The missing classpath entries were requested in the following option%s: %s", pluralS, listOfOptions);
                throw UserError.abort(msg);
            } else {
                /*
                 * Replace entries with resolved ones so that they are correctly matched in
                 * LoadClassHandler.loadClassesFromPath.
                 */
                classpathEntries.clear();
                for (Path path : resolvedJavaPathsToInclude) {
                    /* ExtendedOptionWithOrigin of resolved entries are not needed anymore */
                    classpathEntries.put(path, null);
                }
            }
        }

        private static Collector<CharSequence, ?, String> singleOrMultiLine(boolean plural) {
            if (plural) {
                String indentation = "  ";
                return Collectors.joining(System.lineSeparator() + indentation, System.lineSeparator() + indentation, "");
            } else {
                return Collectors.joining(", ");
            }
        }

        /* Verify all requested modules are present on the module path */
        private void verifyAllRequestedModulesPresent() {
            List<Map.Entry<String, IncludeOptionsSupport.ExtendedOptionWithOrigin>> missingModules = moduleNames.entrySet().stream()
                            .filter(e -> findModule(e.getKey()).isEmpty())
                            .toList();
            if (!missingModules.isEmpty()) {
                boolean plural = missingModules.size() > 1;
                String pluralS = plural ? "s" : "";
                String listOfModules = missingModules.stream().map(Map.Entry::getKey).collect(Collectors.joining(", "));
                String msg = String.format("Module request%s (module=...) %s could not find requested module%s. " +
                                "Provide a module-path that contains the specified module%s or remove %s from option.",
                                pluralS, listOfModules, pluralS,
                                pluralS, plural ? "entries" : "entry");
                String listOfOptions = missingModules.stream()
                                .map(Map.Entry::getValue)
                                .map(this::originatingOptionString)
                                .distinct()
                                .collect(singleOrMultiLine(plural));
                msg += String.format(" The missing modules were requested in the following option%s: %s", pluralS, listOfOptions);
                throw UserError.abort(msg);
            }
        }

        private String originatingOptionString(IncludeOptionsSupport.ExtendedOptionWithOrigin v) {
            return SubstrateOptionsParser.commandArgument(option, v.valueWithOrigin().value().toString()) + " from " + v.valueWithOrigin().origin();
        }

        public void addModule(String moduleName, IncludeOptionsSupport.ExtendedOptionWithOrigin extendedOptionWithOrigin) {
            VMError.guarantee(!includeConfigSealed, CLASS_INCLUSION_SEALED_MSG);
            if (moduleName.equals(ALL_UNNAMED)) {
                IncludeOptionsSupport.ExtendedOptionWithOrigin includeOptionsSupport = null;
                if (extendedOptionWithOrigin != null) {
                    preserveClassPathOrigin = extendedOptionWithOrigin.valueWithOrigin();
                    includeOptionsSupport = new IncludeOptionsSupport.ExtendedOptionWithOrigin(extendedOptionWithOrigin.option(), extendedOptionWithOrigin.valueWithOrigin());
                }
                for (Path path : applicationClassPath()) {
                    if (!imageProvidedJars.contains(path)) {
                        classpathEntries.put(path, includeOptionsSupport);
                    }
                }
            } else {
                moduleNames.put(moduleName, extendedOptionWithOrigin);
            }
        }

        public void addPackage(LayerOptionsSupport.PackageOptionValue packageOptionValue) {
            VMError.guarantee(!includeConfigSealed, CLASS_INCLUSION_SEALED_MSG);
            packages.put(packageOptionValue, null);
        }

        public void addClassPathEntry(String cpEntry, IncludeOptionsSupport.ExtendedOptionWithOrigin extendedOptionWithOrigin) {
            VMError.guarantee(!includeConfigSealed, CLASS_INCLUSION_SEALED_MSG);
            classpathEntries.put(Path.of(cpEntry), extendedOptionWithOrigin);
        }

        public void clear() {
            packages.clear();
            moduleNames.clear();
            classpathEntries.clear();
            preserveClassPathOrigin = null;
        }

        public Set<Path> classpathEntries() {
            return classpathEntries.keySet();
        }

        public Set<String> moduleNames() {
            return moduleNames.keySet();
        }

        public Set<IncludeOptionsSupport.PackageOptionValue> packages() {
            return packages.keySet();
        }
    }

    /**
     * Updates the digest without materializing the whole resource in one byte array. The buffer is
     * filled before each update so the digest does not depend on arbitrary short-read boundaries
     * from the input stream. This avoids overflowing {@link Integer#MAX_VALUE} for path digest
     * inputs larger than a single Java byte array can represent.
     */
    static void updatePathDigest(DigestBuilder db, InputStream input) throws IOException {
        byte[] buffer = new byte[PathDigests.FILE_DIGEST_BUFFER_SIZE];
        int buffered = 0;
        int bytesRead;
        while ((bytesRead = input.read(buffer, buffered, buffer.length - buffered)) != -1) {
            if (bytesRead == 0) {
                continue;
            }
            buffered += bytesRead;
            if (buffered == buffer.length) {
                db.update(buffer);
                buffered = 0;
            }
        }
        if (buffered > 0) {
            db.update(Arrays.copyOf(buffer, buffered));
        }
    }

    /**
     * Stores a collection of individual class/resource file digests that is updated during class
     * loading. In particular, {@code PathDigests} objects store and update two
     * {@link EconomicMap}s, one for class-path entries and the other for module-path entries. Each
     * {@link EconomicMap} maps a path entry (i.e., URI of a directory/jar) to a list of individual
     * digests for the files it contains. Each digest is checksum of a file's contents and its name
     * (i.e. path relative to the directory/jar). The order in which the individual digests are
     * collected is non-deterministic so the list is sorted when they are
     * {@linkplain PathDigestEntry#aggregate aggregated} after class loading into a list of
     * {@link PathDigestEntry}.
     */
    private static final class PathDigests {
        /**
         * Map from a class-path entry to the list of checksums for the resources loaded via the
         * entry. Each element of the list is a checksum of a resource's contents and its name.
         */
        private final EconomicMap<URI, List<String>> cpDigests = EconomicMap.create();

        /**
         * Map from a module-path entry to the list of checksums for the resources loaded via the
         * entry. Each element of the list is a checksum of a resource's contents and its name.
         */
        private final EconomicMap<URI, List<String>> mpDigests = EconomicMap.create();

        private static final int FILE_DIGEST_BUFFER_SIZE = 64 * 1024;

        private PathDigests(List<Path> imagecp, List<Path> imagemp) {
            imagecp.stream()
                            .map(Path::toUri)
                            .forEach(path -> cpDigests.put(path, new ArrayList<>()));
            imagemp.stream()
                            .map(Path::toUri)
                            .forEach(path -> mpDigests.put(path, new ArrayList<>()));
        }

        /**
         * Records the digest for a resource found via a class-path or module-path entry. The
         * recorded digest is a checksum of the resource's contents and its name.
         *
         * @param container the URI of the class-path or module-path entry
         * @param resource the path the resource relative to {@code container}
         * @param isJar specifies if the class-path or module-path entry is a jar file
         * @param digests where to record the digest
         */
        private static void storePathFileDigest(URI container, String resource, boolean isJar, EconomicMap<URI, List<String>> digests) {
            DigestBuilder db = new DigestBuilder();
            try {
                if (isJar) {
                    try (JarFile jarFile = new JarFile(new File(container), true, ZipFile.OPEN_READ, JarFile.runtimeVersion())) {
                        JarEntry jarEntry = jarFile.getJarEntry(resource);
                        try (InputStream input = jarFile.getInputStream(jarEntry)) {
                            updatePathDigest(db, input);
                        }
                    }
                } else {
                    Path resourcePath = Path.of(container).resolve(resource);
                    if (!resourcePath.toFile().isFile()) {
                        return;
                    }
                    try (InputStream input = Files.newInputStream(resourcePath)) {
                        updatePathDigest(db, input);
                    }
                }
            } catch (IOException e) {
                throw UserError.abort("Image builder cannot read file: " + resource);
            }

            db.update(resource.getBytes(StandardCharsets.UTF_8));
            List<String> containerDigests = digests.get(container);
            synchronized (containerDigests) {
                containerDigests.add(new String(db.digest(), StandardCharsets.UTF_8));
            }
        }

        private EconomicMap<URI, List<String>> getCpDigests() {
            return cpDigests;
        }

        private EconomicMap<URI, List<String>> getMpDigests() {
            return mpDigests;
        }
    }

    /**
     * Describes an entry on a class-path or module-path and the checksum of its contents.
     *
     * @param type origin of the {@code path} value
     * @param digest checksum computed from the contents of all files loaded from {@code path}
     * @param path an absolute file-system path corresponding to an entry on a class-path or
     *            module-path
     */
    public record PathDigestEntry(PathType type, String digest, Path path) {

        /**
         * Aggregate the contents of {@link PathDigests} to create a list of
         * {@link PathDigestEntry}. The individual file digests of a path entry are aggregated into
         * a final digest that encodes information about all the contents of that path entry.
         */
        private static List<PathDigestEntry> aggregatePathDigests(PathDigests pathDigests) {
            Objects.requireNonNull(pathDigests, "NativeImageClassLoaderSupport#pathDigests should not be empty for a layered build.");

            List<PathDigestEntry> aggregatedDigests = new ArrayList<>();
            aggregatedDigests.addAll(aggregate(pathDigests.getCpDigests(), PathType.cp));
            aggregatedDigests.addAll(aggregate(pathDigests.getMpDigests(), PathType.mp));
            return aggregatedDigests;
        }

        private static List<PathDigestEntry> aggregate(EconomicMap<URI, List<String>> pathDigests, PathType type) {
            List<PathDigestEntry> aggregatedDigests = new ArrayList<>();
            var cursor = pathDigests.getEntries();
            while (cursor.advance()) {
                DigestBuilder db = new DigestBuilder();
                cursor.getValue().stream()
                                .sorted()
                                .map(d -> d.getBytes(StandardCharsets.UTF_8))
                                .forEach(db::update);
                Path path = Path.of(cursor.getKey());
                String digest = new String(db.digest(), StandardCharsets.UTF_8);
                aggregatedDigests.add(new PathDigestEntry(type, digest, path));
            }
            return aggregatedDigests;
        }

        public static PathDigestEntry of(String digestEntry) {
            String[] envVarArr = digestEntry.split(":", 3);
            return new PathDigestEntry(PathType.valueOf(envVarArr[0]), envVarArr[1], Path.of(envVarArr[2]));
        }

        @Override
        public String toString() {
            return type + ":" + digest + ":" + path;
        }

        /**
         * Constants denoting whether a path originates from a class-path or a module-path
         * specification.
         */
        public enum PathType {
            /**
             * Denotes a class-path as the origin of a path.
             */
            cp,

            /**
             * Denotes a module-path as the origin of a path.
             */
            mp
        }
    }
}
