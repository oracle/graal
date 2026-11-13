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
package com.oracle.svm.guest.staging;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.security.ProtectionDomain;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.MissingReflectionRegistrationError;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.impl.RuntimeStateTrimConfig;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CCharPointerPointer;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;

import com.oracle.svm.guest.staging.core.c.NonmovableArray;
import com.oracle.svm.guest.staging.configure.RuntimeDynamicAccessMetadata;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.guest.staging.reflect.RuntimeConstantPool;
import com.oracle.svm.shared.Uninterruptible;

/**
 * Temporary bridge for cutting builder-to-guest migration dependencies.
 * <p>
 * Add methods here only when moving code to guest/staging would otherwise pull in a larger
 * builder-side dependency cluster. Each method must have a concrete deletion condition: remove the
 * method when the delegated implementation moves to guest/staging.
 */
public interface GuestStagingDependencyBridge {

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    static GuestStagingDependencyBridge singleton() {
        return ImageSingletons.lookup(GuestStagingDependencyBridge.class);
    }

    /**
     * During the image build, get the backing array that will be nonmovable in the image heap.
     * <p>
     * Delegates to {@code com.oracle.svm.core.c.NonmovableArrays.getHostedArray(array)}.
     * Remove this method when the hosted array conversion moves to guest staging (GR-78110).
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    <T> T getHostedArray(NonmovableArray<?> array);

    /**
     * Delegates to {@code com.oracle.svm.core.util.NonmovableByteArrayReader.pointerTo}.
     * <p>
     * Remove this method when
     * {@code com.oracle.svm.core.util.NonmovableByteArrayReader.pointerTo} moves to guest/staging.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    Pointer nonmovableByteArrayPointerTo(NonmovableArray<Byte> array, long index);

    /**
     * Delegates to {@code com.oracle.svm.core.c.NonmovableArrays.fromImageHeap(array)}.
     * <p>
     * Remove this method when conversion of image-heap byte arrays to nonmovable arrays moves to
     * guest staging (GR-78110).
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    NonmovableArray<Byte> nonmovableByteArrayFromImageHeap(byte[] array);

    /**
     * Delegates to {@code com.oracle.svm.core.SubstrateOptions.useEpsilonGC()}.
     * <p>
     * Remove this method when GC selection becomes guest-owned.
     */
    boolean useEpsilonGC();

    /**
     * Delegates to {@code com.oracle.svm.core.SubstrateOptions.useSerialGC()}.
     * <p>
     * Remove this method when GC selection becomes guest-owned.
     */
    boolean useSerialGC();

    /**
     * Delegates to {@code com.oracle.svm.core.SubstrateOptions.useG1GC()}.
     * <p>
     * Remove this method when GC selection becomes guest-owned.
     */
    boolean useG1GC();

    /**
     * Delegates to
     * {@code com.oracle.svm.core.heap.ReferenceAccess.singleton().getMaxAddressSpaceSize()}.
     * <p>
     * Remove this method when reference layout information becomes guest-owned.
     */
    UnsignedWord getMaxHeapAddressSpaceSize();

    /**
     * Delegates to
     * {@code com.oracle.svm.core.heap.ReferenceAccess.singleton().getCompressionShift()}.
     * <p>
     * Remove this method when reference layout information becomes guest-owned.
     */
    int getHeapCompressionShift();

    /**
     * Returns the exact canonical {@code NamedLocationIdentity.OFF_HEAP_LOCATION} used by the
     * compiler.
     * <p>
     * Remove this method when the guest-visible word API can directly supply the canonical off-heap
     * identity without a compiler implementation dependency.
     */
    LocationIdentity offHeapLocationIdentity();

    /**
     * Returns the canonical class object for {@code com.oracle.svm.core.hub.DynamicHub}.
     * <p>
     * Remove this method when DynamicHub moves to guest staging (GR-78110).
     */
    Class<?> dynamicHubClass();

    /**
     * Delegates to {@code com.oracle.svm.core.hub.DynamicHubIntrinsics.readHub(object)}.
     * <p>
     * Remove this method when DynamicHub and its hub-read intrinsic move to guest staging
     * (GR-78110).
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    Object readHub(Object object);

    /**
     * Delegates to {@code com.oracle.svm.core.Isolates.isCurrentFirst()}.
     * <p>
     * Remove this method when {@code com.oracle.svm.core.Isolates} moves to guest/staging or when
     * guest/staging gets its own guest-owned first-isolate query.
     */
    boolean isCurrentFirstIsolate();

    /**
     * Runs Java-level shutdown hooks through
     * {@code com.oracle.svm.core.jdk.Target_java_lang_Shutdown.shutdown()}.
     * <p>
     * Remove this method when substitution processing supports guest-owned substitution classes
     * (GR-71844).
     */
    void runJavaShutdownHooks();

    /**
     * Runs the delayed LogManager shutdown hook through
     * {@code com.oracle.svm.core.jdk.Util_java_lang_Shutdown.runLogManagerShutdownHook()}.
     * <p>
     * Remove this method when the shutdown substitution and its helper can move to guest/staging
     * (GR-71844).
     */
    void runLogManagerShutdownHook();

    /**
     * Returns the active low-level log.
     * <p>
     * Remove this method when the low-level logging implementation moves to guest/staging
     * (GR-77530).
     */
    Log log();

    /**
     * Returns the active low-level log as a {@link PrintStream}.
     * <p>
     * Remove this method when the low-level logging implementation moves to guest/staging
     * (GR-77530).
     */
    PrintStream logStream();

    /**
     * Returns the disabled low-level log.
     * <p>
     * Remove this method when the low-level logging implementation moves to guest/staging
     * (GR-77530).
     */
    Log noopLog();

    /**
     * Configures the low-level log file and registers its teardown hook.
     * <p>
     * Remove this method when the low-level logging implementation moves to guest/staging
     * (GR-77530).
     */
    void configureLogFile(String optionPrefix, String logFile);

    /**
     * Returns whether runtime arguments must be parsed in the current isolate.
     * <p>
     * Remove this method when isolate startup policy moves to guest/staging.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    boolean shouldParseRuntimeOptions(boolean isCompilationIsolate);

    /**
     * Returns whether libc support is available in the image.
     * <p>
     * Remove this method when libc support moves to guest/staging (GR-79128).
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    boolean isLibCSupported();

    /**
     * Returns the current libc errno value.
     * <p>
     * Remove this method when libc support moves to guest/staging (GR-79128).
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    int libcErrno();

    /**
     * Sets the libc errno value.
     * <p>
     * Remove this method when libc support moves to guest/staging (GR-79128).
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    void libcSetErrno(int value);

    /**
     * Checks whether a character is a decimal digit according to libc.
     * <p>
     * Remove this method when libc support moves to guest/staging (GR-79128).
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    int libcIsDigit(int value);

    /**
     * Returns the length of a libc string.
     * <p>
     * Remove this method when libc support moves to guest/staging (GR-79128).
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    UnsignedWord libcStrlen(CCharPointer string);

    /**
     * Parses an unsigned long integer using libc.
     * <p>
     * Remove this method when libc support moves to guest/staging (GR-79128).
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    UnsignedWord libcStrtoull(CCharPointer string, CCharPointerPointer endPtr, int base);

    /// Returns whether strict runtime Java option handling is enabled.
    ///
    /// Remove this method when `StrictRuntimeJavaOptions` moves to guest/staging.
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    boolean strictRuntimeJavaOptions();

    /**
     * Initializes a system property parsed from a runtime Java option.
     * <p>
     * Remove this method when system-property initialization moves to guest/staging.
     */
    void initializeSystemProperty(String key, String value);

    /**
     * Enables the JDK runtime state selected by {@code --enable-preview}.
     * <p>
     * Remove this method when substitutions can move to guest/staging (GR-71844).
     */
    void enablePreviewFeatures();

    /**
     * Returns whether runtime class loading is supported.
     * <p>
     * Remove this method when runtime class loading (aka Crema) options move to guest/staging.
     */
    boolean isRuntimeClassLoadingSupported();

    /**
     * Delegates to {@code com.oracle.svm.core.jdk.StackTraceUtils.getCallerClass(startSP, false)}.
     * <p>
     * Remove this method when caller-class lookup becomes directly available to guest/staging.
     */
    Class<?> getClassInitializationCallerClass(Pointer startSP);

    /**
     * Delegates to {@code com.oracle.svm.core.hub.PredefinedClassesSupport.loadClassIfNotLoaded}.
     * <p>
     * Remove this method when predefined-class loading becomes directly available to guest/staging.
     */
    boolean loadPredefinedClassIfNotLoaded(ClassLoader loader, ProtectionDomain protectionDomain, Class<?> clazz);

    /**
     * Delegates to {@code com.oracle.svm.core.thread.JavaThreads.VirtualThreadPinning.pinCurrentThreadIfVirtual()}.
     * <p>
     * Remove this method when virtual-thread pinning becomes directly available to guest/staging.
     */
    void pinCurrentThreadIfVirtual();

    /**
     * Delegates to {@code com.oracle.svm.core.thread.JavaThreads.VirtualThreadPinning.unpinCurrentThreadIfVirtual()}.
     * <p>
     * Remove this method when virtual-thread pinning becomes directly available to guest/staging.
     */
    void unpinCurrentThreadIfVirtual();

    /**
     * Delegates to {@code com.oracle.svm.core.thread.RecurringCallbackSupport.suspendCallbackTimer(reason)}.
     * <p>
     * Remove this method when recurring-callback timer control becomes directly available to guest/staging.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    void suspendCallbackTimer(String reason);

    /**
     * Delegates to {@code com.oracle.svm.core.thread.RecurringCallbackSupport.resumeCallbackTimer()}.
     * <p>
     * Remove this method when recurring-callback timer control becomes directly available to guest/staging.
     */
    void resumeCallbackTimer();

    /**
     * Returns checked constant-pool access for a run-time-loaded class, or {@code null} when runtime
     * class loading is disabled or {@code clazz} is not runtime-loaded.
     * <p>
     * Remove this method when the constant-pool adapter and its Crema access move to guest/staging.
     */
    RuntimeConstantPool getRuntimeConstantPool(Class<?> clazz);

    /**
     * Delegates to {@code com.oracle.svm.core.hub.DynamicHub.fromClass(clazz).isLoaded()}.
     * <p>
     * Remove this method when DynamicHub and its loaded-state query move to guest staging
     * (GR-78110).
     */
    boolean isClassLoaded(Class<?> clazz);

    /**
     * Delegates to {@code com.oracle.svm.core.hub.DynamicHub.fromClass(clazz).isReached()}.
     * <p>
     * Remove this method when the type-reached query is available directly to guest/staging.
     */
    boolean isTypeReached(Class<?> clazz);

    /**
     * Delegates to
     * {@code com.oracle.svm.core.configure.ConfigurationFiles.Options.TrackUnsatisfiedTypeReachedConditions.getValue()}.
     * <p>
     * Remove this method when tracking unsatisfied type-reached conditions becomes guest-owned.
     */
    boolean trackUnsatisfiedTypeReachedConditions();

    /**
     * Delegates to {@code com.oracle.svm.core.SubstrateOptions.useRistretto()}.
     * <p>
     * Remove this method when Ristretto options move to guest/staging.
     */
    boolean useRistretto();

    /**
     * Enables tracing of class loading. Enabled through {@code --verbose} or {@code --verbose:class}.
     * <p>
     * Remove this method when runtime class loading (aka Crema) options move to guest/staging.
     */
    void enableTraceClassLoading();

    /// Applies a runtime assertion directive to a class, package, or the application default.
    ///
    /// Remove this method when runtime assertion support moves to guest/staging.
    /// @param classOrPackage target class or package to which directive applies.
    /// A value of `""` applies the directive to all classes.
    void updateRuntimeAssertionStatus(String classOrPackage, boolean enable);

    /// Updates the runtime assertion default for bootstrap-loaded classes.
    ///
    /// Remove this method when runtime assertion support moves to guest/staging.
    void updateRuntimeSystemAssertionStatus(boolean enable);

    /// Updates the bytecode verification mode selected by a Java VM option.
    ///
    /// The mode is represented as a string here because guest/staging must not depend on the
    /// runtime class-loading implementation.
    void setVerifyMode(String mode);

    /**
     * This method is called at the end of runtime options parsing.
     * <p>
     * Remove this method when runtime option parsing fully moves to guest/staging.
     */
    void endOfParsing();

    /**
     * Delegates to
     * {@code com.oracle.svm.core.RuntimeStateTrimSupport.trimRuntimeState(config)}.
     * <p>
     * Remove this method when {@code com.oracle.svm.core.RuntimeStateTrimSupport} moves
     * to guest/staging.
     */
    void trimRuntimeState(RuntimeStateTrimConfig config);

    /** Remove when {@code DynamicHub} moves to guest/staging. */
    boolean isRuntimeLoadedClass(Class<?> clazz);

    /** Remove when parameter metadata conversion moves to guest/staging. */
    Parameter[] getRuntimeReflectParameters(Executable executable, Object parameterMetadata);

    /** Remove when metadata tracing moves to guest/staging. */
    boolean isMetadataTracingEnabled();

    /** Remove when metadata tracing moves to guest/staging. */
    void traceReflectionExecutableAccess(Executable executable);

    /** Remove when missing-reflection-registration reporting moves to guest/staging. */
    MissingReflectionRegistrationError reportInvokedExecutable(Executable executable);

    /** Remove when layered-image reflection support moves to guest/staging. */
    @Platforms(Platform.HOSTED_ONLY.class)
    int currentImageLayerNumber();

    /*
     * Image-reflection lookup operations extracted from DynamicHub and provided by
     * ImageReflectionMetadata. The declaringClass argument is the represented Java class, not the
     * class of the hub implementation. These operations query runtime-world metadata rather than
     * performing builder reflection over guest-owned class mirrors.
     * <p>
     * Remove this group when the corresponding complete image lookup implementation and its storage
     * dependencies are directly accessible to guest/staging. Moving DynamicHub alone does not
     * satisfy this condition.
     */
    boolean isImageClassFlagSet(Class<?> declaringClass, int encoded, int mask);

    int getImageClassAccessFlags(Class<?> declaringClass, int encoded, int modifiers);

    RuntimeDynamicAccessMetadata getImageDynamicAccessMetadata(Class<?> declaringClass, int encoded);

    RuntimeDynamicAccessMetadata getImageUnsafeAllocationMetadata(Class<?> declaringClass, int encoded);

    Field[] getImageDeclaredFields(Class<?> declaringClass, int encoded, boolean publicOnly);

    Method[] getImageDeclaredMethods(Class<?> declaringClass, int encoded, boolean publicOnly);

    Constructor<?>[] getImageDeclaredConstructors(Class<?> declaringClass, int encoded, boolean publicOnly);

    RecordComponent[] getImageRecordComponents(Class<?> declaringClass, int encoded);


    /**
     * Computes the compressed offset for a reference map during hosted initialization.
     * Remove when the reference-map encoder is directly accessible to guest code.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    int computeReferenceMapCompressedOffset(long currentLayerRefMapDataStart, int referenceMapIndex);
}
