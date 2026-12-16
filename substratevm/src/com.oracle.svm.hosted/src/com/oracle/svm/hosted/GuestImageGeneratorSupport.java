/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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

import java.lang.reflect.Method;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.function.Function;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.impl.AnnotationExtractor;
import org.graalvm.nativeimage.impl.ImageSingletonsSupport;
import org.graalvm.nativeimage.impl.RuntimeClassInitializationSupport;
import org.graalvm.nativeimage.impl.SizeOfSupport;

import com.oracle.svm.core.GuestImageSingletonSupport;
import com.oracle.svm.core.GuestLibCSupport;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.config.ObjectLayoutCompilerSupport;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.layeredimagesingleton.LoadedLayeredImageSingletonInfo;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.guest.staging.ArgsSupport;
import com.oracle.svm.guest.staging.IsolateArgumentParser;
import com.oracle.svm.guest.staging.JavaMainSupport;
import com.oracle.svm.guest.staging.config.SubstrateGuestTarget;
import com.oracle.svm.guest.staging.core.headers.LibCSupport;
import com.oracle.svm.guest.staging.core.headers.LibMSupport;
import com.oracle.svm.guest.staging.core.headers.WindowsAPIsSupport;
import com.oracle.svm.guest.staging.core.heap.GCCauseSupport;
import com.oracle.svm.guest.staging.core.locks.PlatformLockingSupport;
import com.oracle.svm.guest.staging.core.locks.VMLockSupport;
import com.oracle.svm.guest.staging.core.log.StdErrWriter;
import com.oracle.svm.guest.staging.core.stack.StackOverflowCheck;
import com.oracle.svm.guest.staging.core.thread.ThreadCpuTimeSupport;
import com.oracle.svm.guest.staging.core.util.PlatformTimeUtils;
import com.oracle.svm.hosted.c.SizeOfSupportImpl;
import com.oracle.svm.hosted.classinitialization.ClassInitializationSupport;
import com.oracle.svm.hosted.imagelayer.HostedImageLayerBuildingSupport;
import com.oracle.svm.shared.ImageLayerBuildingSupportProvider;
import com.oracle.svm.shared.c.libc.BionicLibC;
import com.oracle.svm.shared.c.libc.GLibC;
import com.oracle.svm.shared.c.libc.LibCBase;
import com.oracle.svm.shared.c.libc.MuslLibC;
import com.oracle.svm.shared.c.libc.NoLibC;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.shared.config.ObjectLayout.IdentityHashMode;
import com.oracle.svm.shared.singletons.LayeredImageSingletonSupport;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;

import jdk.graal.compiler.vmaccess.InvocationException;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Creates and registers guest-context state needed while setting up an image build.
 */
final class GuestImageGeneratorSupport {
    private static final String LINUX_LIBC_SUPPORT_CLASS_NAME = "com.oracle.svm.guest.staging.core.posix.linux.LinuxLibCSupport";
    private static final String BIONIC_LIBC_SUPPORT_CLASS_NAME = "com.oracle.svm.guest.staging.core.posix.linux.BionicLibCSupport";
    private static final String DARWIN_LIBC_SUPPORT_CLASS_NAME = "com.oracle.svm.guest.staging.core.posix.darwin.DarwinLibCSupport";
    private static final String WINDOWS_LIBC_SUPPORT_CLASS_NAME = "com.oracle.svm.guest.staging.core.windows.WindowsLibCSupport";
    private static final String WINDOWS_ARGS_SUPPORT_CLASS_NAME = "com.oracle.svm.core.windows.WindowsJavaMainWrapperArgsSupport";

    /** Prevents instantiation. */
    private GuestImageGeneratorSupport() {
    }

    /// Installs the target libc identity and service in the guest singleton registry.
    ///
    /// [HostedLibCFeature.afterRegistration][com.oracle.svm.hosted.c.libc.HostedLibCFeature#afterRegistration]
    /// selects and registers the authoritative builder identity under [LibCBase]. If no
    /// platform-specific selection is made,
    /// [NativeImageGenerator.setDefaultLibCIfMissing][NativeImageGenerator#setDefaultLibCIfMissing]
    /// registers [NoLibC] instead.
    ///
    /// With non-isolated VMAccess, the builder and guest share the singleton registry, so the
    /// builder registration already provides the identity and a second
    /// [ImageSingletons.add][ImageSingletons#add] under
    /// [LibCBase] would violate the unique-key contract. Fully isolated VMAccess has a separate
    /// guest registry, where an equivalent guest-owned identity must be constructed and registered.
    ///
    /// @param selectedLibC the authoritative builder-selected libc identity
    static void installLibC(LibCBase selectedLibC) {
        if (GuestAccess.get().isFullyIsolated()) {
            installLibCIdentity(selectedLibC);
        }
        GuestLibCSupport.install(installLibCSupport(selectedLibC));
    }

    /**
     * Installs the guest-owned target libc identity derived from the authoritative builder
     * selection. The selected implementation is constructed in the guest context rather than
     * transferring the builder singleton. The singleton is used only while folding guest queries
     * during image building; the folded constants are what remain in runtime code.
     *
     * @param selectedLibC the authoritative builder-selected libc identity
     */
    private static void installLibCIdentity(LibCBase selectedLibC) {
        GuestAccess access = GuestAccess.get();
        ResolvedJavaType implementationType = access.lookupType(getLibCIdentityClass(selectedLibC));
        JavaConstant guestLibC = JVMCIReflectionUtil.newInstance(implementationType);
        GuestImageSingletonSupport.add(LibCBase.class, guestLibC);
    }

    /**
     * Install the native target's runtime services in the guest registry. Other targets retain
     * their own registrations (for example, Web Image's stack bounds implementation).
     */
    static void installPlatformRuntimeSupport() {
        if (ImageLayerBuildingSupport.firstImageBuild()) {
            GuestImageSingletonSupport.add(VMLockSupport.class, JVMCIReflectionUtil.newInstance(GuestAccess.get().lookupType(VMLockSupport.class)));
        }
        if (Platform.includedIn(Platform.LINUX.class) || Platform.includedIn(Platform.DARWIN.class)) {
            if (Platform.includedIn(Platform.LINUX.class)) {
                installPlatformSingleton(PlatformLockingSupport.class, "com.oracle.svm.guest.staging.core.posix.linux.LinuxLockingSupport");
                installPlatformSingleton(StackOverflowCheck.PlatformSupport.class, "com.oracle.svm.guest.staging.core.posix.linux.LinuxStackOverflowSupport");
                installPlatformSingleton(ThreadCpuTimeSupport.class, "com.oracle.svm.guest.staging.core.posix.linux.LinuxThreadCpuTimeSupport", type -> {
                    GuestAccess access = GuestAccess.get();
                    ResolvedJavaMethod ctor = JVMCIReflectionUtil.getDeclaredConstructor(type, access.elements.primitiveBoolean);
                    return access.invoke(ctor, null, JavaConstant.forBoolean(!SubstrateOptions.GraalOS.getValue()));
                });
            } else {
                installPlatformSingleton(PlatformLockingSupport.class, "com.oracle.svm.guest.staging.core.posix.darwin.DarwinLockingSupport");
                installPlatformSingleton(StackOverflowCheck.PlatformSupport.class, "com.oracle.svm.guest.staging.core.posix.darwin.DarwinStackOverflowSupport");
                installPlatformSingleton(ThreadCpuTimeSupport.class, "com.oracle.svm.guest.staging.core.posix.darwin.DarwinThreadCpuTimeSupport");
            }
            installPlatformSingleton(StdErrWriter.class, "com.oracle.svm.guest.staging.core.posix.PosixStdErrWriter");
            installPlatformSingleton(LibMSupport.class, "com.oracle.svm.guest.staging.core.posix.PosixLibMSupport");
            installPlatformSingleton(PlatformTimeUtils.class, "com.oracle.svm.guest.staging.core.posix.PosixPlatformTimeUtils");
        } else if (Platform.includedIn(Platform.WINDOWS.class)) {
            installPlatformSingleton(PlatformLockingSupport.class, "com.oracle.svm.guest.staging.core.windows.WindowsLockingSupport");
            installPlatformSingleton(StackOverflowCheck.PlatformSupport.class, "com.oracle.svm.guest.staging.core.windows.WindowsStackOverflowSupport");
            installPlatformSingleton(ThreadCpuTimeSupport.class, "com.oracle.svm.guest.staging.core.windows.WindowsThreadCpuTimeSupport");
            installPlatformSingleton(WindowsAPIsSupport.class, "com.oracle.svm.guest.staging.core.windows.WindowsAPIsSupport");
            installPlatformSingleton(StdErrWriter.class, "com.oracle.svm.guest.staging.core.windows.WindowsStdErrWriter");
            installPlatformSingleton(LibMSupport.class, "com.oracle.svm.guest.staging.core.windows.WindowsLibMSupport");
            installPlatformSingleton(PlatformTimeUtils.class, "com.oracle.svm.guest.staging.core.windows.WindowsPlatformTimeUtils");
        }
    }

    /** Constructs a platform service with its guest no-argument constructor. */
    private static void installPlatformSingleton(Class<?> key, String implementationClassName) {
        installPlatformSingleton(key, implementationClassName, JVMCIReflectionUtil::newInstance);
    }

    /** As in automatic singleton registration, do not replace a key handled by layer loading. */
    private static void installPlatformSingleton(Class<?> key, String implementationClassName, Function<ResolvedJavaType, JavaConstant> create) {
        if (!ImageSingletons.lookup(LoadedLayeredImageSingletonInfo.class).handledDuringLoading(key)) {
            GuestAccess access = GuestAccess.get();
            ResolvedJavaType implementation = access.lookupType(implementationClassName);
            VMError.guarantee(implementation != null, "Missing guest platform service %s", implementationClassName);
            GuestImageSingletonSupport.add(access.lookupType(key), create.apply(implementation));
        }
    }

    /** Returns the shared identity class corresponding to the builder-selected libc. */
    private static Class<? extends LibCBase> getLibCIdentityClass(LibCBase selectedLibC) {
        if (selectedLibC instanceof GLibC) {
            return GLibC.class;
        } else if (selectedLibC instanceof MuslLibC) {
            return MuslLibC.class;
        } else if (selectedLibC instanceof BionicLibC) {
            return BionicLibC.class;
        } else if (selectedLibC instanceof NoLibC) {
            return NoLibC.class;
        }
        throw VMError.shouldNotReachHere("Unknown target libc implementation: " + selectedLibC.getClass().getName());
    }

    /**
     * Installs the target libc service in the guest singleton registry and returns its immutable
     * availability for builder-side use.
     * <p>
     * The selected implementation is constructed in the guest context only for the first image
     * build. Extension layers retain the initial service through the initial-layer {@code GuestFold}
     * result and do not construct a replacement guest object.
     *
     * @param selectedLibC the authoritative builder-selected libc identity
     * @return whether target-specific libc runtime support is available in the guest
     */
    private static boolean installLibCSupport(LibCBase selectedLibC) {
        GuestAccess access = GuestAccess.get();
        ResolvedJavaType implementationType = getLibCSupportImplementationType(access, selectedLibC);
        boolean supported = implementationType != null;
        if (ImageLayerBuildingSupport.firstImageBuild() && supported) {
            JavaConstant libCSupport;
            try {
                libCSupport = JVMCIReflectionUtil.newInstance(implementationType);
            } catch (InvocationException ex) {
                throw VMError.shouldNotReachHere("Error creating libc support in the guest context", ex);
            }
            GuestImageSingletonSupport.add(LibCSupport.class, libCSupport);
        }
        return supported;
    }

    /** Returns the guest type that implements libc support, or {@code null} on unsupported platforms. */
    private static ResolvedJavaType getLibCSupportImplementationType(GuestAccess access, LibCBase selectedLibC) {
        String implementationClassName;
        if (Platform.includedIn(Platform.LINUX.class)) {
            if (selectedLibC instanceof BionicLibC) {
                implementationClassName = BIONIC_LIBC_SUPPORT_CLASS_NAME;
            } else if (selectedLibC instanceof GLibC || selectedLibC instanceof MuslLibC) {
                implementationClassName = LINUX_LIBC_SUPPORT_CLASS_NAME;
            } else {
                throw VMError.shouldNotReachHere("No libc selected for a Linux target");
            }
        } else if (Platform.includedIn(Platform.DARWIN.class)) {
            implementationClassName = DARWIN_LIBC_SUPPORT_CLASS_NAME;
        } else if (Platform.includedIn(Platform.WINDOWS.class)) {
            implementationClassName = WINDOWS_LIBC_SUPPORT_CLASS_NAME;
        } else {
            return null;
        }

        ResolvedJavaType implementationType = access.lookupType(implementationClassName);
        VMError.guarantee(implementationType != null, "Could not resolve guest libc support implementation %s for target platform %s", implementationClassName,
                        ImageSingletons.lookup(Platform.class).getClass().getName());
        return implementationType;
    }

    /**
     * Installs the guest-staging argument support singleton after the image singleton registries
     * have been installed.
     * <p>
     * {@link ArgsSupport} is used by runtime code in guest staging, so fully isolated builds need
     * the singleton instance in the guest registry. The implementation object is therefore created
     * in the guest context and registered through {@link GuestImageSingletonSupport}. The singleton
     * keeps the {@code InitialLayerOnly} layer contract by following the same loaded-key check as
     * automatic singleton registration: if layer loading already handled the key, setup does not
     * create or register a replacement object. GR-76716 tracks direct guest-staging support for
     * automatic singleton registration, which would let this become an ordinary guest-staging
     * registration. GR-76886 tracks moving the Windows-specific implementation into guest staging
     * once the required platform bindings and platform-specific registration selection are
     * guest-staging owned.
     */
    static void installArgsSupport() {
        if (ImageSingletons.lookup(LoadedLayeredImageSingletonInfo.class).handledDuringLoading(ArgsSupport.class)) {
            return;
        }

        GuestAccess access = GuestAccess.get();
        ResolvedJavaType argsSupportType = access.lookupType(ArgsSupport.class);
        ResolvedJavaType implementationType = getArgsSupportImplementationType(access);
        ResolvedJavaMethod ctor = JVMCIReflectionUtil.getDeclaredConstructor(implementationType);
        JavaConstant argsSupport;
        try {
            argsSupport = access.invoke(ctor, null);
        } catch (InvocationException ex) {
            throw VMError.shouldNotReachHere("Error creating Java argument support in the guest context", ex);
        }
        GuestImageSingletonSupport.add(argsSupportType, argsSupport);
    }

    /**
     * Installs the isolate argument parser in the builder and guest singleton registries.
     * <p>
     * The parser is manually registered because guest-staging does not participate in automatic
     * singleton registration. Layer loading retains ownership when it has already handled the
     * parser's initial-layer singleton contract.
     */
    static void installIsolateArgumentParser() {
        if (ImageSingletons.lookup(LoadedLayeredImageSingletonInfo.class).handledDuringLoading(IsolateArgumentParser.class)) {
            return;
        }

        IsolateArgumentParser parser = new IsolateArgumentParser();
        IsolateArgumentParser.install(parser);

        GuestAccess access = GuestAccess.get();
        ResolvedJavaType parserType = access.lookupType(IsolateArgumentParser.class);
        ResolvedJavaMethod ctor = JVMCIReflectionUtil.getDeclaredConstructor(parserType);
        JavaConstant guestParser;
        try {
            guestParser = access.invoke(ctor, null);
        } catch (InvocationException ex) {
            throw VMError.shouldNotReachHere("Error creating the isolate argument parser in the guest context", ex);
        }
        ResolvedJavaMethod install = access.lookupMethod(parserType, "install", IsolateArgumentParser.class);
        access.invoke(install, null, guestParser);
    }

    /**
     * Installs the GCCause support singleton in the builder and guest registries. The manual
     * registration can be removed when guest-staging types support automatic singleton
     * registration (GR-76716).
     */
    static void installGCCauseSupport() {
        if (ImageSingletons.lookup(LoadedLayeredImageSingletonInfo.class).handledDuringLoading(GCCauseSupport.class)) {
            return;
        }

        GCCauseSupport support = new GCCauseSupport();
        GCCauseSupport.install(support);

        GuestAccess access = GuestAccess.get();
        ResolvedJavaType supportType = access.lookupType(GCCauseSupport.class);
        ResolvedJavaMethod ctor = JVMCIReflectionUtil.getDeclaredConstructor(supportType);
        JavaConstant guestSupport;
        try {
            guestSupport = access.invoke(ctor, null);
        } catch (InvocationException ex) {
            throw VMError.shouldNotReachHere("Error creating GCCause support in the guest context", ex);
        }
        ResolvedJavaMethod install = access.lookupMethod(supportType, "install", GCCauseSupport.class);
        access.invoke(install, null, guestSupport);
    }

    /**
     * Returns the guest type that should implement the {@link ArgsSupport} singleton for the target
     * platform.
     */
    private static ResolvedJavaType getArgsSupportImplementationType(GuestAccess access) {
        if (Platform.includedIn(Platform.WINDOWS.class)) {
            return access.lookupType(WINDOWS_ARGS_SUPPORT_CLASS_NAME);
        }
        return access.lookupType(ArgsSupport.class);
    }

    /**
     * Installs Java-main state after the image singleton registries have been installed.
     * <p>
     * {@link NativeImageGeneratorRunner} resolves the application Java main method. This method runs
     * in the generator setup phase that has active builder and guest singleton registries. The
     * {@link JavaMainSupport} object is constructed in the guest context because it owns method
     * handles for guest methods, then registered through {@link GuestImageSingletonSupport} so the
     * builder-side code path performs all guest singleton registration consistently.
     *
     * @param javaMainMethod the application Java main method resolved by
     *            {@link NativeImageGeneratorRunner}
     */
    static void installJavaMainSupport(ResolvedJavaType javaMainClass, ResolvedJavaMethod javaMainMethod) {
        GuestAccess access = GuestAccess.get();
        JavaConstant mainClass = access.getProviders().getConstantReflection().asJavaClass(javaMainClass);
        JavaConstant executable = access.asExecutableConstant(javaMainMethod);
        if (mainClass == null || executable == null) {
            throw UserError.abort("Cannot install Java main support because no reflective executable is available for %s.", javaMainMethod.format("%H.%n(%p)"));
        }

        ResolvedJavaType javaMainSupportType = access.lookupType(JavaMainSupport.class);
        ResolvedJavaMethod ctor = JVMCIReflectionUtil.getDeclaredConstructor(access.getProviders().getMetaAccess(), javaMainSupportType, Class.class, Method.class);
        JavaConstant javaMainSupport;
        try {
            javaMainSupport = access.invoke(ctor, null, mainClass, executable);
        } catch (InvocationException ex) {
            if (ex.getCause() instanceof IllegalArgumentException iae) {
                throw UserError.abort(iae, "%s", iae.getMessage());
            }
            throw VMError.shouldNotReachHere("Error creating Java main support in the guest context", ex);
        }
        GuestImageSingletonSupport.add(javaMainSupportType, javaMainSupport);
    }

    /** Installs the guest singleton registry and its image-layer support proxy. */
    static void installSingletonRegistry(HostedImageLayerBuildingSupport imageLayerSupport) {
        GuestImageSingletonSupport.install();
        /* Runtime-only lookups during guest folding must use this registry, not a builder proxy. */
        GuestAccess access = GuestAccess.get();
        ResolvedJavaMethod getSupport = access.lookupMethod(access.lookupType(ImageSingletonsSupport.class), "get");
        GuestImageSingletonSupport.add(LayeredImageSingletonSupport.class, access.invoke(getSupport, null));
        registerImageLayerBuildingSupport(imageLayerSupport);
    }

    /** Registers the builder's image-layer support as a guest host proxy. */
    private static void registerImageLayerBuildingSupport(HostedImageLayerBuildingSupport imageLayerSupport) {
        GuestAccess access = GuestAccess.get();
        ResolvedJavaType key = access.lookupType(ImageLayerBuildingSupportProvider.class);
        JavaConstant hostProxy = access.createHostProxy(imageLayerSupport, key);
        GuestImageSingletonSupport.add(key, hostProxy);
    }

    /** Installs a guest host proxy backed by the builder's class-initialization policy. */
    static void installClassInitializationSupport(ClassInitializationSupport builderSupport) {
        GuestAccess access = GuestAccess.get();
        ResolvedJavaType key = access.lookupType(RuntimeClassInitializationSupport.class);
        /*
         * Resolve the deprecated aliases eagerly instead of requiring the host proxy implementation
         * to invoke default methods from a concealed guest interface package.
         */
        ResolvedJavaType stringType = access.elements.java_lang_String;
        Map<ResolvedJavaMethod, String> methodNameMappings = Map.of(
                        JVMCIReflectionUtil.getUniqueDeclaredMethod(key, "rerunInitialization", stringType, stringType), "initializeAtRunTime",
                        JVMCIReflectionUtil.getUniqueDeclaredMethod(key, "rerunInitialization", access.elements.java_lang_Class, stringType), "initializeAtRunTime");
        JavaConstant hostProxy = access.createHostProxy(builderSupport, key, methodNameMappings);
        GuestImageSingletonSupport.add(key, hostProxy);
    }

    static void installSizeOfSupport(SizeOfSupportImpl builderSupport) {
        ImageSingletons.add(SizeOfSupport.class, builderSupport);
        GuestAccess access = GuestAccess.get();
        if (access.isFullyIsolated()) {
            /* The proxy maps the guest Class argument to the builder's ResolvedJavaType overload. */
            ResolvedJavaType key = access.lookupType(SizeOfSupport.class);
            GuestImageSingletonSupport.add(key, access.createHostProxy(builderSupport, key));
        }
    }

    /** Registers the guest-context annotation extractor. */
    static void registerAnnotationExtractor() {
        GuestAccess access = GuestAccess.get();
        ResolvedJavaType key = access.lookupType(AnnotationExtractor.class);
        JavaConstant hostProxy = access.createHostProxy(new AnnotationExtractorProxyTarget(), key);
        GuestImageSingletonSupport.add(key, hostProxy);
    }

    /**
     * Makes direct guest calls to {@link Platform#includedIn} use the concrete target selected by
     * the builder. Non-isolated guests already see {@code platform} in the shared registry.
     */
    static void installPlatform(Platform platform) {
        GuestAccess access = GuestAccess.get();
        if (access.isFullyIsolated()) {
            GuestImageSingletonSupport.add(Platform.class, JVMCIReflectionUtil.newInstance(access.lookupType(platform.getClass())));
        }
    }

    /** Creates and registers the target description in the guest context. */
    static void setupTargetDescription(SubstrateTarget target) {
        GuestAccess access = GuestAccess.get();
        ResolvedJavaMethod ctor = JVMCIReflectionUtil.getDeclaredConstructor(access.getProviders().getMetaAccess(), SubstrateGuestTarget.class, int.class, ByteOrder.class);

        JavaConstant wordSize = JavaConstant.forInt(target.wordSize);
        JavaConstant byteOrder = JVMCIReflectionUtil.readStaticField(access.elements.java_nio_ByteOrder, target.arch.getByteOrder().toString());
        JavaConstant guestTargetDescription = access.invoke(ctor, null, wordSize, byteOrder);

        GuestImageSingletonSupport.add(SubstrateGuestTarget.class, guestTargetDescription);
    }

    /**
     * Installs a guest copy of the builder-selected object layout for fully isolated builds.
     * Non-isolated builds already share the builder's singleton registry.
     */
    static void setupObjectLayout() {
        GuestAccess access = GuestAccess.get();
        if (!access.isFullyIsolated()) {
            return;
        }
        ObjectLayout layout = ObjectLayout.singleton();
        ResolvedJavaType guestLayoutType = access.lookupType(ObjectLayout.class);
        ResolvedJavaType guestIdentityHashModeType = access.lookupType(IdentityHashMode.class);
        ResolvedJavaType guestIntType = access.elements.primitiveInt;
        ResolvedJavaMethod ctor = JVMCIReflectionUtil.getDeclaredConstructor(guestLayoutType,
                        guestIntType, guestIntType, guestIntType, guestIntType,
                        guestIntType, guestIntType, guestIntType, guestIntType,
                        guestIdentityHashModeType, guestIntType, guestIntType);
        IdentityHashMode identityHashMode;
        if (layout.isIdentityHashFieldInObjectHeader()) {
            identityHashMode = IdentityHashMode.OBJECT_HEADER;
        } else if (layout.isIdentityHashFieldAtTypeSpecificOffset()) {
            identityHashMode = IdentityHashMode.TYPE_SPECIFIC;
        } else {
            VMError.guarantee(layout.isIdentityHashFieldOptional());
            identityHashMode = IdentityHashMode.OPTIONAL;
        }
        int headerIdentityHashOffset = layout.isIdentityHashFieldOptional()
                        ? -1
                        : layout.getObjectHeaderIdentityHashOffset();
        ResolvedJavaMethod valueOf = JVMCIReflectionUtil.getUniqueDeclaredMethod(
                        access.getProviders().getMetaAccess(), guestIdentityHashModeType,
                        "valueOf", String.class);
        JavaConstant guestLayout;
        try {
            JavaConstant guestIdentityHashMode = access.invoke(valueOf, null,
                            access.asGuestString(identityHashMode.name()));
            guestLayout = access.invoke(ctor, null,
                            JavaConstant.forInt(layout.getReferenceSize()),
                            JavaConstant.forInt(layout.getAlignment()),
                            JavaConstant.forInt(layout.getHubSize()),
                            JavaConstant.forInt(layout.getHubOffset()),
                            JavaConstant.forInt(layout.getFirstFieldOffset()),
                            JavaConstant.forInt(layout.getArrayLengthOffset()),
                            JavaConstant.forInt(ObjectLayoutCompilerSupport.getArrayBaseOffset(layout, JavaKind.Byte)),
                            JavaConstant.forInt(headerIdentityHashOffset),
                            guestIdentityHashMode,
                            JavaConstant.forInt(layout.getIdentityHashCodeNumBits()),
                            JavaConstant.forInt(layout.getIdentityHashCodeShift()));
        } catch (InvocationException ex) {
            throw VMError.shouldNotReachHere("Error creating the object layout in the guest context", ex);
        }
        GuestImageSingletonSupport.add(guestLayoutType, guestLayout);
    }

}
