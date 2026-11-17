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
package com.oracle.svm.core.jdk;

import com.oracle.svm.core.hub.DynamicHubIntrinsics;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.security.ProtectionDomain;

import org.graalvm.nativeimage.MissingReflectionRegistrationError;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.impl.RuntimeStateTrimConfig;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CCharPointerPointer;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;

import com.oracle.svm.guest.staging.option.RuntimeOptionValues.Origin;
import com.oracle.svm.configure.config.ConfigurationMemberInfo.ConfigurationMemberDeclaration;
import com.oracle.svm.configure.config.SignatureUtil;
import com.oracle.svm.core.c.NonmovableArrays;
import com.oracle.svm.core.AssertionsSupport;
import com.oracle.svm.core.Isolates;
import com.oracle.svm.core.RuntimeStateTrimSupport;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.util.NonmovableByteArrayReader;
import com.oracle.svm.core.MissingRegistrationUtils;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.core.annotate.TargetElement;
import com.oracle.svm.core.configure.ConfigurationFiles;
import com.oracle.svm.core.graal.RuntimeCompilation;
import com.oracle.svm.guest.staging.core.c.NonmovableArray;
import com.oracle.svm.guest.staging.core.heap.Heap;
import com.oracle.svm.core.heap.ReferenceAccess;
import com.oracle.svm.core.heap.InstanceReferenceMapEncoder;
import com.oracle.svm.core.headers.LibC;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.core.hub.ImageReflectionMetadata;
import com.oracle.svm.core.hub.PredefinedClassesSupport;
import com.oracle.svm.core.hub.RuntimeClassLoading;
import com.oracle.svm.core.hub.RuntimeInstanceReferenceMapSupport;
import com.oracle.svm.core.hub.registry.ClassRegistries;
import com.oracle.svm.core.hub.crema.CremaSupport;
import com.oracle.svm.core.hub.registry.AbstractRuntimeClassRegistry;
import com.oracle.svm.core.imagelayer.DynamicImageLayerInfo;
import com.oracle.svm.core.log.CoreLogSupport;
import com.oracle.svm.core.log.FunctionPointerLogHandler;
import com.oracle.svm.core.metadata.MetadataTracer;
import com.oracle.svm.core.reflect.MissingReflectionRegistrationUtils;
import com.oracle.svm.core.reflect.serialize.SerializationSupport;
import com.oracle.svm.core.reflect.RuntimeConstantPoolImpl;
import com.oracle.svm.core.reflect.RuntimeReflectionSupport;
import com.oracle.svm.core.thread.JavaThreads;
import com.oracle.svm.core.thread.RecurringCallbackSupport;
import com.oracle.svm.guest.staging.GuestStagingDependencyBridge;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.configure.RuntimeDynamicAccessMetadata;
import com.oracle.svm.guest.staging.jdk.InternalVMMethod;
import com.oracle.svm.guest.staging.jdk.RuntimeSupport;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.guest.staging.reflect.RuntimeConstantPool;
import com.oracle.svm.sdk.staging.layeredimage.LayeredCompilationBehavior;
import com.oracle.svm.sdk.staging.layeredimage.LayeredCompilationBehavior.Behavior;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.singletons.AutomaticallyRegisteredImageSingleton;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredInstallationKind.Duplicable;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.shared.config.ObjectLayout;

import jdk.internal.access.SharedSecrets;
import jdk.internal.reflect.ReflectionFactory;
import jdk.graal.compiler.nodes.NamedLocationIdentity;

/**
 * Provides core implementations for runtime services that guest-staging code cannot yet access
 * directly. The implementation's service-plumbing frames are hidden from exception stack traces.
 */
@InternalVMMethod
@AutomaticallyRegisteredImageSingleton(GuestStagingDependencyBridge.class)
@SingletonTraits(access = AllAccess.class, layeredCallbacks = NoLayeredCallbacks.class, layeredInstallationKind = Duplicable.class)
final class GuestStagingDependencyBridgeImpl implements GuestStagingDependencyBridge {

    @Override
    public Class<?> getClassInitializationCallerClass(Pointer startSP) {
        return StackTraceUtils.getCallerClass(startSP, false);
    }

    @Override
    public boolean loadPredefinedClassIfNotLoaded(ClassLoader loader, ProtectionDomain protectionDomain, Class<?> clazz) {
        return PredefinedClassesSupport.loadClassIfNotLoaded(loader, protectionDomain, clazz);
    }

    @Override
    public void pinCurrentThreadIfVirtual() {
        JavaThreads.VirtualThreadPinning.pinCurrentThreadIfVirtual();
    }

    @Override
    public void unpinCurrentThreadIfVirtual() {
        JavaThreads.VirtualThreadPinning.unpinCurrentThreadIfVirtual();
    }

    @Override
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public void suspendCallbackTimer(String reason) {
        RecurringCallbackSupport.suspendCallbackTimer(reason);
    }

    @Override
    public void resumeCallbackTimer() {
        RecurringCallbackSupport.resumeCallbackTimer();
    }

    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public <T> T getHostedArray(NonmovableArray<?> array) {
        return NonmovableArrays.getHostedArray(array);
    }

    @Override
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public Pointer nonmovableByteArrayPointerTo(NonmovableArray<Byte> array, long index) {
        return NonmovableByteArrayReader.pointerTo(array, index);
    }

    @Override
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public NonmovableArray<Byte> nonmovableByteArrayFromImageHeap(byte[] array) {
        return NonmovableArrays.fromImageHeap(array);
    }

    @Override
    public boolean useEpsilonGC() {
        return SubstrateOptions.useEpsilonGC();
    }

    @Override
    public boolean useSerialGC() {
        return SubstrateOptions.useSerialGC();
    }

    @Override
    public boolean useG1GC() {
        return SubstrateOptions.useG1GC();
    }

    @Override
    public UnsignedWord getMaxHeapAddressSpaceSize() {
        return ReferenceAccess.singleton().getMaxAddressSpaceSize();
    }

    @Override
    public int getHeapCompressionShift() {
        return ReferenceAccess.singleton().getCompressionShift();
    }

    @Override
    public LocationIdentity offHeapLocationIdentity() {
        return NamedLocationIdentity.OFF_HEAP_LOCATION;
    }

    @Override
    public Class<?> dynamicHubClass() {
        return DynamicHub.class;
    }

    @Override
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public Object readHub(Object object) {
        return DynamicHubIntrinsics.readHub(object);
    }

    @Override
    public boolean isCurrentFirstIsolate() {
        return Isolates.isCurrentFirst();
    }

    @Override
    public void runJavaShutdownHooks() {
        Target_java_lang_Shutdown.shutdown();
    }

    @Override
    public void runLogManagerShutdownHook() {
        Util_java_lang_Shutdown.runLogManagerShutdownHook();
    }

    @Override
    public Log log() {
        return CoreLogSupport.log();
    }

    @Override
    public PrintStream logStream() {
        return CoreLogSupport.logStream();
    }

    @Override
    public Log noopLog() {
        return CoreLogSupport.noopLog();
    }

    @Override
    public void configureLogFile(String optionPrefix, String logFile) {
        RuntimeSupport.Hook closeLogFile = FunctionPointerLogHandler.configureLogFile(optionPrefix, logFile);
        RuntimeSupport.getRuntimeSupport().addTearDownHook(closeLogFile);
    }

    @Override
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public boolean shouldParseRuntimeOptions(boolean isCompilationIsolate) {
        return SubstrateOptions.ParseRuntimeOptions.getValue() ||
                        RuntimeCompilation.isEnabled() && SubstrateOptions.SupportCompileInIsolates.getValue() && isCompilationIsolate;
    }

    @Override
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public boolean isLibCSupported() {
        return LibC.isSupported();
    }

    @Override
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public int libcErrno() {
        return LibC.errno();
    }

    @Override
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public void libcSetErrno(int value) {
        LibC.setErrno(value);
    }

    @Override
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public int libcIsDigit(int value) {
        return LibC.isdigit(value);
    }

    @Override
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public UnsignedWord libcStrlen(CCharPointer string) {
        return LibC.strlen(string);
    }

    @Override
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public UnsignedWord libcStrtoull(CCharPointer string, CCharPointerPointer endPtr, int base) {
        return LibC.strtoull(string, endPtr, base);
    }

    @Override
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public boolean strictRuntimeJavaOptions() {
        return SubstrateOptions.StrictRuntimeJavaOptions.getValue();
    }

    @Override
    public void initializeSystemProperty(String key, String value) {
        SystemPropertiesSupport.singleton().initializeProperty(key, value);
    }

    @Override
    public void enablePreviewFeatures() {
        Target_jdk_internal_misc_PreviewFeatures.ENABLED = true;
        Target_java_lang_runtime_SwitchBootstraps.previewEnabled = true;
    }

    @Override
    public boolean isRuntimeClassLoadingSupported() {
        return RuntimeClassLoading.isSupported();
    }

    @Override
    public boolean useInterfaceHashing() {
        return SubstrateOptions.useInterfaceHashing();
    }

    @Override
    public int getOrCreateRuntimeReferenceMap(DynamicHub superHub, int monitorOffset, int[] declaredInstanceReferenceFieldOffsets) {
        return RuntimeInstanceReferenceMapSupport.singleton().getOrCreateReferenceMap(superHub, monitorOffset, declaredInstanceReferenceFieldOffsets);
    }

    @Override
    public DynamicHub getOrCreateArrayHub(DynamicHub componentHub) {
        return CremaSupport.singleton().getOrCreateArrayHub(componentHub);
    }

    @Override
    public Class<?> computeDeclaringClass(DynamicHub hub) {
        return CremaSupport.singleton().computeDeclaringClass(hub);
    }

    @Override
    public void prepareAndVerifyClass(DynamicHub hub) {
        CremaSupport.singleton().prepareAndVerify(hub);
    }

    @Override
    public void executeClassInitializer(DynamicHub hub) {
        CremaSupport.singleton().executeClassInitializer(hub);
    }

    @Override
    public Class<?> classForName(String name, ClassLoader loader) throws ClassNotFoundException {
        return ClassRegistries.forName(name, loader);
    }

    @Override
    public void throwIfUnresolvable(Class<?> clazz, ClassLoader loader) {
        PredefinedClassesSupport.throwIfUnresolvable(clazz, loader);
    }

    @Override
    public void tracePredefinedClassLoad(String className, ClassLoader loader) {
        if (RuntimeClassLoading.Options.TraceClassLoading.getValue()) {
            Log.log().string(AbstractRuntimeClassRegistry.traceMessage(className, loader, null, "load", "predefine")).newline();
        }
    }

    @Override
    public InputStream createResourceInputStream(Module module, String resolvedName) {
        return Resources.createInputStream(module, resolvedName);
    }

    @Override
    public boolean isRegisteredForSerialization(DynamicHub hub) {
        return SerializationSupport.isRegisteredForSerialization(hub);
    }

    @Override
    public boolean desiredAssertionStatus(DynamicHub hub) {
        return AssertionsSupport.singleton().desiredAssertionStatus(hub);
    }

    @Override
    public ReflectionFactory getReflectionFactory() {
        return DynamicHubUtils.getReflectionFactory();
    }

    @Override
    public boolean shouldTraceMetadata(RuntimeDynamicAccessMetadata metadata) {
        return MetadataTracer.shouldTraceMetadata(metadata);
    }

    @Override
    public boolean shouldTraceMetadata(boolean metadataMissing, boolean metadataPreserved) {
        return MetadataTracer.shouldTraceMetadata(metadataMissing, metadataPreserved);
    }

    @Override
    public boolean throwMissingRegistrationErrors() {
        return MissingRegistrationUtils.throwMissingRegistrationErrors();
    }

    @Override
    public void reportClassAccess(String className) {
        MissingReflectionRegistrationUtils.reportClassAccess(className);
    }

    @Override
    public void reportClassQuery(Class<?> declaringClass, String methodName) {
        MissingReflectionRegistrationUtils.reportClassQuery(declaringClass, methodName);
    }

    @Override
    public void reportFieldQuery(Class<?> declaringClass, String fieldName) {
        MissingReflectionRegistrationUtils.reportFieldQuery(declaringClass, fieldName);
    }

    @Override
    public void reportMethodQuery(Class<?> declaringClass, String methodName, Class<?>[] parameterTypes) {
        MissingReflectionRegistrationUtils.reportMethodQuery(declaringClass, methodName, parameterTypes);
    }

    @Override
    public void traceReflectionType(Class<?> clazz) {
        MetadataTracer.singleton().traceReflectionType(clazz);
    }

    @Override
    public void traceReflectionArrayType(Class<?> componentClass) {
        MetadataTracer.singleton().traceReflectionArrayType(componentClass);
    }

    @Override
    public void traceReflectionFieldLookup(Class<?> receiverClass, String fieldName, Field field, boolean publicOnly, boolean negative) {
        ConfigurationMemberDeclaration declaration = publicOnly ? ConfigurationMemberDeclaration.PRESENT : ConfigurationMemberDeclaration.DECLARED;
        if (field != null && !negative) {
            // Register declaring type before receiver type, as the declaring type supplies lookup metadata.
            MetadataTracer.singleton().traceReflectionType(field.getDeclaringClass());
            MetadataTracer.singleton().traceReflectionType(receiverClass);
        } else {
            MetadataTracer.singleton().traceFieldAccess(receiverClass, fieldName, declaration);
        }
    }

    @Override
    public void traceReflectionMethodLookup(Class<?> receiverClass, String methodName, Class<?>[] parameterTypes, Executable executable, boolean publicOnly, boolean negative) {
        ConfigurationMemberDeclaration declaration = publicOnly ? ConfigurationMemberDeclaration.PRESENT : ConfigurationMemberDeclaration.DECLARED;
        if (executable != null && !negative) {
            // Register declaring type before receiver type, as the declaring type supplies lookup metadata.
            MetadataTracer.singleton().traceReflectionType(executable.getDeclaringClass());
            MetadataTracer.singleton().traceReflectionType(receiverClass);
        } else {
            MetadataTracer.singleton().traceMethodAccess(receiverClass, methodName, SignatureUtil.toInternalSignature(parameterTypes), declaration);
        }
    }

    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean isPredefinedClass(Class<?> hostedJavaClass) {
        return PredefinedClassesSupport.isPredefined(hostedJavaClass);
    }

    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public Object getHostedClassData(Class<?> hostedJavaClass) {
        return SharedSecrets.getJavaLangAccess().classData(hostedJavaClass);
    }

    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean respectClassLoader() {
        return ClassRegistries.respectClassLoader();
    }

    @Override
    public RuntimeConstantPool getRuntimeConstantPool(Class<?> clazz) {
        if (!RuntimeClassLoading.isSupported()) {
            return null;
        }
        DynamicHub hub = DynamicHub.fromClass(clazz);
        if (!hub.isRuntimeLoaded()) {
            return null;
        }
        return new RuntimeConstantPoolImpl(CremaSupport.singleton().getConstantPool(hub));
    }

    @Override
    public boolean isClassLoaded(Class<?> clazz) {
        return DynamicHub.fromClass(clazz).isLoaded();
    }

    @Override
    public boolean isTypeReached(Class<?> clazz) {
        return DynamicHub.fromClass(clazz).isReached();
    }

    @Override
    public boolean trackUnsatisfiedTypeReachedConditions() {
        return ConfigurationFiles.Options.TrackUnsatisfiedTypeReachedConditions.getValue();
    }

    @Override
    public boolean useRistretto() {
        return SubstrateOptions.useRistretto();
    }

    @Override
    public void enableTraceClassLoading() {
        RuntimeClassLoading.Options.TraceClassLoading.update(true, Origin.CommandLine);
    }

    @Override
    public void updateRuntimeAssertionStatus(String classOrPackage, boolean enable) {
        AssertionsSupport.singleton().updateRuntimeAssertionStatus(classOrPackage, enable);
    }

    @Override
    public void updateRuntimeSystemAssertionStatus(boolean enable) {
        AssertionsSupport.singleton().updateRuntimeSystemAssertionStatus(enable);
    }

    @Override
    public void setVerifyMode(String mode) {
        RuntimeClassLoading.Options.ClassVerification.update(RuntimeClassLoading.VerifyMode.valueOf(mode), Origin.CommandLine);
    }

    @Override
    public void endOfParsing() {
        maybeReportImageClasses();
    }

    private static void maybeReportImageClasses() {
        if (RuntimeClassLoading.isSupported() && RuntimeClassLoading.Options.TraceClassLoading.getValue()) {
            Heap.getHeap().visitLoadedClasses((cls) -> {
                DynamicHub hub = DynamicHub.fromClass(cls);
                if (!hub.isArray() && !hub.isPrimitive()) {
                    Log.log().string(AbstractRuntimeClassRegistry.traceMessage(hub.getName(), hub.getClassLoader(), null, "load", "image")).newline();
                }
            });
        }
    }

    @Override
    @LayeredCompilationBehavior(Behavior.PINNED_TO_INITIAL_LAYER)
    public void trimRuntimeState(RuntimeStateTrimConfig config) {
        RuntimeStateTrimSupport.singleton().trimRuntimeState(config);
    }

    @Override
    public boolean isImageClassFlagSet(Class<?> declaringClass, int encoded, int mask) {
        return ImageReflectionMetadata.isImageClassFlagSet(DynamicHub.fromClass(declaringClass), encoded, mask);
    }

    @Override
    public int getImageClassAccessFlags(Class<?> declaringClass, int encoded, int modifiers) {
        return ImageReflectionMetadata.getImageClassAccessFlags(DynamicHub.fromClass(declaringClass), encoded, modifiers);
    }

    @Override
    public RuntimeDynamicAccessMetadata getImageDynamicAccessMetadata(Class<?> declaringClass, int encoded) {
        return ImageReflectionMetadata.getImageDynamicAccessMetadata(DynamicHub.fromClass(declaringClass), encoded);
    }

    @Override
    public RuntimeDynamicAccessMetadata getImageUnsafeAllocationMetadata(Class<?> declaringClass, int encoded) {
        return ImageReflectionMetadata.getImageUnsafeAllocationMetadata(DynamicHub.fromClass(declaringClass), encoded);
    }

    @Override
    public Field[] getImageDeclaredFields(Class<?> declaringClass, int encoded, boolean publicOnly) {
        return ImageReflectionMetadata.getImageDeclaredFields(DynamicHub.fromClass(declaringClass), encoded, publicOnly);
    }

    @Override
    public Method[] getImageDeclaredMethods(Class<?> declaringClass, int encoded, boolean publicOnly) {
        return ImageReflectionMetadata.getImageDeclaredMethods(DynamicHub.fromClass(declaringClass), encoded, publicOnly);
    }

    @Override
    public Constructor<?>[] getImageDeclaredConstructors(Class<?> declaringClass, int encoded, boolean publicOnly) {
        return ImageReflectionMetadata.getImageDeclaredConstructors(DynamicHub.fromClass(declaringClass), encoded, publicOnly);
    }

    @Override
    public RecordComponent[] getImageRecordComponents(Class<?> declaringClass, int encoded) {
        return ImageReflectionMetadata.getImageRecordComponents(DynamicHub.fromClass(declaringClass), encoded);
    }

    @Override
    public boolean isRuntimeLoadedClass(Class<?> clazz) {
        return DynamicHub.fromClass(clazz).isRuntimeLoaded();
    }

    @Override
    public Parameter[] getRuntimeReflectParameters(Executable executable, Object parameterMetadata) {
        if (!RuntimeClassLoading.isSupported()) {
            throw VMError.shouldNotReachHere("Runtime class loading is disabled");
        }
        return RuntimeReflectionSupport.getRuntimeReflectParameters(executable, parameterMetadata);
    }

    @Override
    @AlwaysInline("tracing should fold away when disabled")
    public boolean isMetadataTracingEnabled() {
        return MetadataTracer.enabled();
    }

    @Override
    public void traceReflectionExecutableAccess(Executable executable) {
        String methodName = executable instanceof Constructor<?> ? TargetElement.CONSTRUCTOR_NAME : executable.getName();
        MetadataTracer.singleton().traceMethodAccess(executable.getDeclaringClass(), methodName,
                        SignatureUtil.toInternalSignature(executable.getParameterTypes()), ConfigurationMemberDeclaration.DECLARED);
    }

    @Override
    public MissingReflectionRegistrationError reportInvokedExecutable(Executable executable) {
        return MissingReflectionRegistrationUtils.reportInvokedExecutable(executable);
    }

    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public int currentImageLayerNumber() {
        return DynamicImageLayerInfo.getCurrentLayerNumber();
    }


    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public int computeReferenceMapCompressedOffset(long currentLayerRefMapDataStart, int referenceMapIndex) {
        return InstanceReferenceMapEncoder.computeReferenceMapCompressedOffset(currentLayerRefMapDataStart, referenceMapIndex);
    }
}
