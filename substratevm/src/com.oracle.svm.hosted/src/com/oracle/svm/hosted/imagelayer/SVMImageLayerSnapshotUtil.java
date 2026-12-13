/*
 * Copyright (c) 2024, 2024, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.imagelayer;

import static com.oracle.svm.hosted.methodhandles.InjectedInvokerRenamingSubstitutionProcessor.isInjectedInvokerType;
import static com.oracle.svm.hosted.methodhandles.MethodHandleInvokerRenamingSubstitutionProcessor.isMethodHandleType;
import static com.oracle.svm.hosted.reflect.proxy.ProxyRenamingSubstitutionProcessor.isProxyType;
import static jdk.graal.compiler.java.LambdaUtils.isLambdaType;

import java.io.IOException;
import java.lang.constant.ClassDesc;
import java.lang.invoke.MethodType;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;

import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.graal.pointsto.ObjectScanner.OtherReason;
import com.oracle.graal.pointsto.ObjectScanner.ScanReason;
import com.oracle.graal.pointsto.heap.ImageHeapConstant;
import com.oracle.graal.pointsto.heap.ImageHeapInstance;
import com.oracle.graal.pointsto.heap.ImageHeapObjectArray;
import com.oracle.graal.pointsto.heap.ImageHeapPrimitiveArray;
import com.oracle.graal.pointsto.heap.ImageHeapRelocatableConstant;
import com.oracle.graal.pointsto.infrastructure.ResolvedSignature;
import com.oracle.graal.pointsto.infrastructure.SubstitutionProcessor;
import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.graal.pointsto.meta.AnalysisUniverse;
import com.oracle.graal.pointsto.meta.PointsToAnalysisField;
import com.oracle.graal.pointsto.meta.PointsToAnalysisMethod;
import com.oracle.graal.pointsto.meta.PointsToAnalysisType;
import com.oracle.graal.pointsto.util.AnalysisError;
import com.oracle.svm.common.meta.MethodVariant;
import com.oracle.svm.core.c.struct.CInterfaceLocationIdentity;
import com.oracle.svm.core.graal.code.CGlobalDataInfo;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.DynamicHubCompanion;
import com.oracle.svm.guest.staging.meta.MethodOffset;
import com.oracle.svm.guest.staging.meta.MethodPointer;
import com.oracle.svm.guest.staging.meta.MethodRef;
import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.core.reflect.serialize.SerializationSupport;
import com.oracle.svm.core.threadlocal.VMThreadLocalInfo;
import com.oracle.svm.guest.staging.c.CGlobalDataImpl;
import com.oracle.svm.guest.staging.core.thread.OSThreadLocals;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocal;
import com.oracle.svm.hosted.ForeignHostedSupport;
import com.oracle.svm.hosted.ImageClassLoader;
import com.oracle.svm.hosted.VMFeature;
import com.oracle.svm.hosted.c.AppLayerCGlobalTracking;
import com.oracle.svm.hosted.c.CGlobalDataFeature;
import com.oracle.svm.hosted.c.InitialLayerCGlobalTracking;
import com.oracle.svm.hosted.code.FactoryMethod;
import com.oracle.svm.hosted.code.IncompatibleClassChangeFallbackMethod;
import com.oracle.svm.hosted.meta.HostedArrayClass;
import com.oracle.svm.hosted.meta.HostedInstanceClass;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.meta.HostedSnippetReflectionProvider;
import com.oracle.svm.hosted.meta.HostedType;
import com.oracle.svm.hosted.meta.HostedUniverse;
import com.oracle.svm.hosted.substitute.SubstitutionMethod;
import com.oracle.svm.hosted.thread.VMThreadLocalCollector;
import com.oracle.svm.shared.option.HostedOptionValues;
import com.oracle.svm.shared.util.ModuleSupport;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.OriginalClassProvider;
import com.oracle.svm.util.OriginalMethodProvider;

import jdk.graal.compiler.api.replacements.SnippetReflectionProvider;
import jdk.graal.compiler.nodes.EncodedGraph;
import jdk.graal.compiler.nodes.FieldLocationIdentity;
import jdk.graal.compiler.nodes.NodeClassMap;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.util.ObjectCopier;
import jdk.graal.compiler.util.ObjectCopierInputStream;
import jdk.graal.compiler.util.ObjectCopierOutputStream;
import jdk.graal.compiler.vmaccess.ResolvedJavaModule;
import jdk.vm.ci.hotspot.HotSpotResolvedJavaMethod;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.UnresolvedJavaMethod;

public class SVMImageLayerSnapshotUtil {

    public static final String CONSTRUCTOR_NAME = "<init>";
    public static final String CLASS_INIT_NAME = "<clinit>";

    public static final String PERSISTED = "Persisted in a previous layer.";
    public static final String TRACKED_REASON = "reachable from a graph";
    public static final ScanReason PERSISTED_CONSTANT = new OtherReason("Constant persisted in a previous layer.");

    public static final int UNDEFINED_CONSTANT_ID = -1;
    public static final int UNDEFINED_FIELD_INDEX = -1;
    public static final int UNDEFINED_KEY_STORE_ID = -1;
    public static final int UNDEFINED_SINGLETON_OBJ_ID = -1;

    public static final String GENERATED_SERIALIZATION = "jdk.internal.reflect.GeneratedSerializationConstructorAccessor";

    static final ResolvedJavaType DYNAMIC_HUB = GuestAccess.get().lookupType(DynamicHub.class);
    static final ResolvedJavaField COMPANION = JVMCIReflectionUtil.getUniqueDeclaredField(DYNAMIC_HUB, "companion");
    static final ResolvedJavaField NAME = JVMCIReflectionUtil.getUniqueDeclaredField(DYNAMIC_HUB, "name");
    static final ResolvedJavaField COMPONENT_TYPE = JVMCIReflectionUtil.getUniqueDeclaredField(DYNAMIC_HUB, "componentType");

    static final ResolvedJavaType DYNAMIC_HUB_COMPANION = GuestAccess.get().lookupType(DynamicHubCompanion.class);
    static final ResolvedJavaField CLASS_INITIALIZATION_INFO = JVMCIReflectionUtil.getUniqueDeclaredField(DYNAMIC_HUB_COMPANION, "classInitializationInfo");
    static final ResolvedJavaField SUPER_HUB = JVMCIReflectionUtil.getUniqueDeclaredField(DYNAMIC_HUB_COMPANION, "superHub");
    static final ResolvedJavaField INTERFACES_ENCODING = JVMCIReflectionUtil.getUniqueDeclaredField(DYNAMIC_HUB_COMPANION, "interfacesEncoding");
    static final ResolvedJavaField ENUM_CONSTANTS_REFERENCE = JVMCIReflectionUtil.getUniqueDeclaredField(DYNAMIC_HUB_COMPANION, "enumConstantsReference");
    static final ResolvedJavaField ARRAY_HUB = JVMCIReflectionUtil.getUniqueDeclaredField(DYNAMIC_HUB_COMPANION, "arrayHub");

    static final ResolvedJavaType STRING = GuestAccess.get().elements.java_lang_String;
    static final ResolvedJavaType ENUM = GuestAccess.get().lookupType(Enum.class);
    static final ResolvedJavaType METHOD_TYPE = GuestAccess.get().lookupType(MethodType.class);

    protected static final Set<ResolvedJavaField> DYNAMIC_HUB_RELINKED_FIELDS = Set.of(COMPANION, NAME, COMPONENT_TYPE);
    protected static final Set<ResolvedJavaField> DYNAMIC_HUB_COMPANION_RELINKED_FIELDS = Set.of(CLASS_INITIALIZATION_INFO, SUPER_HUB, ARRAY_HUB);

    private static final Class<?> SOURCE_ROOTS = ReflectionUtil.lookupClass("com.oracle.svm.hosted.image.sources.SourceCache$SourceRoots");
    private static final Class<?> COMPLETABLE_FUTURE = ReflectionUtil.lookupClass("com.oracle.svm.core.jdk.CompletableFutureFieldHolder");

    /**
     * This map stores the field indexes that should be relinked using the hosted value of a
     * constant from the key type.
     */
    protected final Map<AnalysisType, Set<Integer>> fieldsToRelink = new ConcurrentHashMap<>();
    private final ImageClassLoader imageClassLoader;
    protected final List<Field> externalValueFields;
    /** This needs to be initialized after analysis, as some fields are not available before. */
    protected Map<Object, Field> externalValues;

    @SuppressWarnings("this-escape")
    public SVMImageLayerSnapshotUtil(ImageClassLoader imageClassLoader) {
        try {
            this.externalValueFields = ObjectCopier.getExternalValueFields();
        } catch (IOException e) {
            throw AnalysisError.shouldNotReachHere("Unexpected exception when creating external value fields list", e);
        }
        this.imageClassLoader = imageClassLoader;
        addSVMExternalValueFields();
    }

    /**
     * Gets the externalValues (like {@link ObjectCopier#getExternalValueFields()}) of classes from
     * the SVM core classes.
     */
    private void addSVMExternalValueFields() {
        // Shared graphs refer to these slots by field, but guest staging is outside the builder scan.
        externalValueFields.addAll(getStaticFinalObjectFields(OSThreadLocals.class));
        for (URI svmURI : getBuilderLocations()) {
            for (String className : imageClassLoader.guestTypes.getDiscoveredClassNames(svmURI)) {
                try {
                    Class<?> clazz = imageClassLoader.forName(className);
                    externalValueFields.addAll(getStaticFinalObjectFields(clazz));
                } catch (ClassNotFoundException e) {
                    throw AnalysisError.shouldNotReachHere("The class %s from the modulePath %s was not found".formatted(className, svmURI.getPath()), e);
                }
            }
        }
    }

    public List<Field> getStaticFinalObjectFields(Class<?> clazz) {
        /*
         * GR-73295: Make the parameter {@link ResolvedJavaType} once the {@link ObjectCopier} is
         * migrated to JVMCI reflection.
         */
        ResolvedJavaType type = GuestAccess.get().lookupType(clazz);
        String packageName = JVMCIReflectionUtil.getPackageName(type);
        if (!shouldScanPackage(packageName)) {
            return List.of();
        }

        if (!shouldScanClass(clazz)) {
            return List.of();
        }

        /* The ObjectCopier needs to access the static fields by reflection */
        ResolvedJavaModule module = JVMCIReflectionUtil.getModule(type);
        if (module.getName() != null) {
            ModuleSupport.accessPackagesToClass(ModuleSupport.Access.OPEN, ObjectCopier.class, false, module.getName(), packageName);
        }

        return ObjectCopier.getStaticFinalObjectFields(clazz);
    }

    protected Set<URI> getBuilderLocations() {
        try {
            Set<URI> uris = new HashSet<>();

            Class<?> vmFeatureClass = ImageSingletons.lookup(VMFeature.class).getClass();
            GuestAccess access = GuestAccess.get();
            uris.add(access.getCodeSourceLocation(access.lookupType(VMFeature.class)).toURI());
            if (vmFeatureClass != VMFeature.class) {
                uris.add(access.getCodeSourceLocation(access.lookupType(vmFeatureClass)).toURI());
            }

            if (ForeignHostedSupport.isAvailable()) {
                Class<?> foreignFunctionsFeature = ImageSingletons.lookup(ForeignHostedSupport.class).getClass();
                uris.add(access.getCodeSourceLocation(access.lookupType(foreignFunctionsFeature)).toURI());
            }

            return uris;
        } catch (URISyntaxException e) {
            throw VMError.shouldNotReachHere("Error when trying to get SVM URI", e);
        }
    }

    @SuppressWarnings("unused")
    protected boolean shouldScanPackage(String packageName) {
        return true;
    }

    private static boolean shouldScanClass(Class<?> clazz) {
        /* This class should not be scanned because it needs to be initialized after the analysis */
        return !clazz.equals(SOURCE_ROOTS) && !clazz.equals(COMPLETABLE_FUTURE);
    }

    /**
     * Get all the field indexes that should be relinked using the hosted value of a constant from
     * the given type.
     */
    public Set<Integer> getRelinkedFields(AnalysisType type, AnalysisUniverse universe) {
        Set<Integer> result = fieldsToRelink.computeIfAbsent(type, _ -> {
            if (type.equals(universe.lookup(DYNAMIC_HUB))) {
                return getRelinkedFields(type, DYNAMIC_HUB_RELINKED_FIELDS, universe);
            } else if (type.equals(universe.lookup(DYNAMIC_HUB_COMPANION))) {
                return getRelinkedFields(type, DYNAMIC_HUB_COMPANION_RELINKED_FIELDS, universe);
            }
            return null;
        });
        if (result == null) {
            return Set.of();
        }
        return result;
    }

    private static Set<Integer> getRelinkedFields(AnalysisType type, Set<ResolvedJavaField> typeRelinkedFieldsSet, AnalysisUniverse universe) {
        type.getInstanceFields(true);
        return typeRelinkedFieldsSet.stream().map(universe::lookup).map(AnalysisField::getPosition).collect(Collectors.toSet());
    }

    public SVMGraphEncoder getGraphEncoder(NodeClassMap nodeClassMap) {
        return new SVMGraphEncoder(externalValues, nodeClassMap);
    }

    public AbstractSVMGraphDecoder getGraphHostedToAnalysisElementsDecoder(AnalysisMethod analysisMethod, SnippetReflectionProvider snippetReflectionProvider, NodeClassMap nodeClassMap) {
        return new SVMGraphHostedToAnalysisElementsDecoder(EncodedGraph.class, analysisMethod, snippetReflectionProvider, nodeClassMap);
    }

    public AbstractSVMGraphDecoder getGraphDecoder(AnalysisMethod analysisMethod, SnippetReflectionProvider snippetReflectionProvider, NodeClassMap nodeClassMap) {
        return new SVMGraphDecoder(EncodedGraph.class, analysisMethod, snippetReflectionProvider, nodeClassMap);
    }

    /**
     * Compute and cache the final {@code externalValues} map in
     * {@link SVMImageLayerSnapshotUtil#externalValues} to avoid computing it for each graph.
     * <p>
     * A single {@code ObjectCopier.Encoder} instance could alternatively be used for all graphs,
     * but it would then be impossible to process multiple graphs concurrently.
     */
    public void initializeExternalValues() {
        assert externalValues == null : "The external values should be computed only once.";
        externalValues = ObjectCopier.Encoder.gatherExternalValues(externalValueFields);
    }

    public String getTypeDescriptor(AnalysisType type) {
        return getTypeDescriptor(type, type.getUniverse().getSubstitutions());
    }

    public String getTypeDescriptor(ResolvedJavaType rawType, SubstitutionProcessor substitutions) {
        if (rawType.isArray()) {
            /* Array names can contain an unstable generated name instead of its substitution. */
            return getTypeDescriptor(rawType.getComponentType(), substitutions) + "[]";
        }
        ResolvedJavaType type = substitutedType(rawType, substitutions);
        String javaName = type.toJavaName(true);
        if (javaName.contains(GENERATED_SERIALIZATION)) {
            return getGeneratedSerializationName(type);
        }
        if (isProxyType(type)) {
            return proxyTypeDescriptor(OriginalClassProvider.getOriginalType(type));
        }
        return addModuleName(javaName, JVMCIReflectionUtil.getModule(type).getName());
    }

    /// The defining loader and ordered interface list identify the proxy independently of the
    /// generated class name. Interface descriptors are self-delimiting, even for empty lists.
    public static String proxyTypeDescriptor(ResolvedJavaType proxyType) {
        GuestAccess access = GuestAccess.get();
        StringBuilder descriptor = new StringBuilder("proxy:");
        for (ResolvedJavaType iface : proxyType.getInterfaces()) {
            descriptor.append(ClassDesc.of(iface.toClassName()).descriptorString());
        }
        JavaConstant loader = JVMCIReflectionUtil.getClassLoader(proxyType);
        if (loader.isNull()) {
            descriptor.append(":bootstrap");
        } else {
            String name = access.asHostString(access.invoke(access.elements.java_lang_ClassLoader_getName, loader));
            if (name == null) {
                descriptor.append(":unnamed:").append(access.getProviders().getMetaAccess().lookupJavaType(loader).toClassName());
            } else {
                descriptor.append(":named:").append(name);
            }
        }
        return descriptor.append(';').toString();
    }

    public String getMethodDescriptor(AnalysisMethod method) {
        return getMethodDescriptor(method, method.getUniverse(), type -> ((AnalysisType) type).getId());
    }

    String getMethodDescriptor(ResolvedJavaMethod method, AnalysisUniverse universe, ToIntFunction<ResolvedJavaType> typeId) {
        SubstitutionProcessor substitutions = universe.getSubstitutions();
        ResolvedJavaMethod wrapped = method instanceof AnalysisMethod analysisMethod ? analysisMethod.wrapped : method;
        ResolvedJavaType declaringClass = substitutedType(method.getDeclaringClass(), substitutions);
        String moduleName = JVMCIReflectionUtil.getModule(declaringClass).getName();
        if (declaringClass.toJavaName(true).contains(GENERATED_SERIALIZATION)) {
            return getGeneratedSerializationName(declaringClass) + ":" + method.getName();
        }
        if (wrapped instanceof FactoryMethod factoryMethod) {
            if (isProxyType(factoryMethod.getInstantiatedType())) {
                // The generated stub name contains a digest of the hosted proxy package.
                AnalysisMethod targetConstructor = universe.optionalLookup(factoryMethod.getTargetConstructor());
                AnalysisType instantiatedType = universe.optionalLookup(factoryMethod.getInstantiatedType());
                var variant = method instanceof AnalysisMethod analysisMethod ? analysisMethod.getMethodVariantKey() : MethodVariant.ORIGINAL_METHOD;
                return "proxy-factory:" + targetConstructor.getId() + ":" + instantiatedType.getId() + ":" + factoryMethod.throwAllocatedObject() + ":" + variant;
            }
            ResolvedJavaMethod targetConstructor = substitutions.lookup(factoryMethod.getTargetConstructor());
            return addModuleName(substitutedType(targetConstructor.getDeclaringClass(), substitutions).toJavaName(true) + formatMethod(method, declaringClass, universe, "%R %H.%n(%P)"), moduleName);
        }
        if (wrapped instanceof IncompatibleClassChangeFallbackMethod fallbackMethod) {
            ResolvedJavaMethod originalMethod = fallbackMethod.getOriginal();
            if (originalMethod != null) {
                return addModuleName(formatMethod(method, declaringClass, universe, "%H.%n(%P)") + " " + getResolvedJavaMethodQualifiedName(originalMethod), moduleName);
            }
        }
        if (wrapped instanceof SubstitutionMethod substitutionMethod) {
            /*
             * A layered image can track both the original method and its substitution wrapper when
             * a substitution calls an aliased original method. The descriptor therefore needs to
             * encode both identities to remain unique and stable across layers.
             */
            ResolvedJavaMethod annotated = substitutionMethod.getAnnotated();
            ResolvedJavaMethod original = substitutionMethod.getOriginal();
            String annotatedModule = JVMCIReflectionUtil.getModule(annotated.getDeclaringClass()).getName();
            String originalModule = JVMCIReflectionUtil.getModule(original.getDeclaringClass()).getName();
            return addModuleName(getResolvedJavaMethodQualifiedName(original), originalModule) + "->" + addModuleName(getResolvedJavaMethodQualifiedName(annotated), annotatedModule);
        }
        if (isProxyType(declaringClass)) {
            // Use the resolved signature and owner IDs. A parameter package can itself contain
            // the generated module name and must retain its identity.
            ResolvedJavaType owner = method.getDeclaringClass();
            var signature = method.getSignature();
            StringBuilder descriptor = new StringBuilder("proxy-method:").append(typeId.applyAsInt(owner)).append(':').append(method.getName()).append('(');
            for (int i = 0; i < signature.getParameterCount(false); i++) {
                var parameter = universe.resolveSignatureType(signature.getParameterType(i, owner), owner);
                descriptor.append(typeId.applyAsInt(parameter)).append(',');
            }
            var returnType = universe.resolveSignatureType(signature.getReturnType(owner), owner);
            return descriptor.append(')').append(typeId.applyAsInt(returnType)).toString();
        }
        if (!(wrapped instanceof HotSpotResolvedJavaMethod)) {
            return addModuleName(formatMethod(method, declaringClass, universe, "%R %H.%n(%P)"), moduleName);
        }
        /*
         * Those methods cannot use the name of the wrapped method as it would not use the name of
         * the SubstitutionType
         */
        if (isLambdaType(declaringClass) || isInjectedInvokerType(declaringClass) || isMethodHandleType(declaringClass)) {
            return formatMethod(method, declaringClass, universe, "%R %H.%n(%P)");
        }
        Executable originalMethod = OriginalMethodProvider.getJavaMethod(method);
        if (originalMethod != null) {
            return addModuleName(originalMethod.toString(), moduleName);
        }
        /*
         * The wrapped qualified method is needed here as the AnalysisMethod replaces unresolved
         * parameter or return types with java.lang.Object, potentially causing method descriptor
         * duplication. The wrapped method signature preserves the original type information,
         * preventing this issue.
         */
        return addModuleName(getResolvedJavaMethodQualifiedName(wrapped), moduleName);
    }

    /*
     * The GeneratedSerializationConstructorAccessor names created in SerializationSupport are not
     * stable in a multi threading context. To ensure the correct one is matched in the extension
     * image, the constructor accessors table from SerializationSupport is accessed.
     */
    private static String getGeneratedSerializationName(ResolvedJavaType type) {
        Class<?> constructorAccessor = OriginalClassProvider.getJavaClass(type);
        SerializationSupport serializationRegistry = SerializationSupport.currentLayer();
        SerializationSupport.SerializationLookupKey serializationLookupKey = serializationRegistry.getKeyFromConstructorAccessorClass(constructorAccessor);
        return generatedSerializationClassName(serializationLookupKey);
    }

    private static String generatedSerializationClassName(SerializationSupport.SerializationLookupKey serializationLookupKey) {
        return GENERATED_SERIALIZATION + ":" + serializationLookupKey.declaringClassId() + "," + serializationLookupKey.targetConstructorClassId();
    }

    private static String addModuleName(String elementName, String moduleName) {
        return moduleName + ":" + elementName;
    }

    private static ResolvedJavaType substitutedType(ResolvedJavaType type, SubstitutionProcessor substitutions) {
        return type instanceof AnalysisType ? type : substitutions.lookup(type);
    }

    private static String formatMethod(ResolvedJavaMethod method, ResolvedJavaType declaringClass, AnalysisUniverse universe, String format) {
        if (method instanceof AnalysisMethod) {
            return method.format(format);
        }
        var signature = method.getSignature();
        if (method instanceof FactoryMethod) {
            /* FactoryMethodSupport already builds the signature from analysis types. */
            return new UnresolvedJavaMethod(method.getName(), signature, declaringClass).format(format);
        }
        /* Match AnalysisMethod's substituted signature without creating analysis elements. */
        ResolvedJavaType accessingClass = method.getDeclaringClass();
        SubstitutionProcessor substitutions = universe.getSubstitutions();
        ResolvedJavaType[] parameters = new ResolvedJavaType[signature.getParameterCount(false)];
        for (int i = 0; i < parameters.length; i++) {
            var parameterType = universe.resolveSignatureType(signature.getParameterType(i, accessingClass), accessingClass);
            parameters[i] = substitutedType(parameterType, substitutions);
        }
        var returnType = universe.resolveSignatureType(signature.getReturnType(accessingClass), accessingClass);
        var substitutedSignature = ResolvedSignature.fromArray(parameters, substitutedType(returnType, substitutions));
        return new UnresolvedJavaMethod(method.getName(), substitutedSignature, declaringClass).format(format);
    }

    private static String getResolvedJavaMethodQualifiedName(ResolvedJavaMethod method) {
        return method.format("%R %H.%n(%P)");
    }

    public static class SVMGraphEncoder extends ObjectCopier.Encoder {
        @SuppressWarnings("this-escape")
        public SVMGraphEncoder(Map<Object, Field> externalValues, NodeClassMap nodeClassMap) {
            super(externalValues);
            addBuiltin(new ImageHeapConstantBuiltIn(HostedImageLayerBuildingSupport.singleton().getWriter(), null));
            addBuiltin(new AnalysisTypeBuiltIn(null));
            addBuiltin(new AnalysisMethodBuiltIn(null, null));
            addBuiltin(new MethodRefBuiltIn(null, null, false));
            addBuiltin(new AnalysisFieldBuiltIn(null));
            addBuiltin(new FieldLocationIdentityBuiltIn(null));
            addBuiltin(new HostedTypeBuiltIn(null));
            addBuiltin(new HostedMethodBuiltIn(null));
            HostedOptionValuesBuiltIn hostedOptionValuesBuiltIn = new HostedOptionValuesBuiltIn();
            addBuiltin(hostedOptionValuesBuiltIn);
            addBuiltin(new HostedOptionValuesPayloadBuiltIn());
            addBuiltin(new HostedSnippetReflectionProviderBuiltIn(null));
            addBuiltin(new CInterfaceLocationIdentityBuiltIn());
            addBuiltin(new FastThreadLocalLocationIdentityBuiltIn());
            addBuiltin(new VMThreadLocalInfoBuiltIn());
            LayeredCGlobalTracking cGlobalTracking = new LayeredCGlobalTracking(CGlobalDataFeature.singleton().getInitialLayerCGlobalTracking(), null);
            addBuiltin(new CGlobalDataImplBuiltIn(cGlobalTracking));
            addBuiltin(new CGlobalDataInfoBuiltIn(cGlobalTracking));
            if (nodeClassMap != null) {
                addBuiltin(new NodeClassMapBuiltin(nodeClassMap));
            }
        }
    }

    public abstract static class AbstractSVMGraphDecoder extends ObjectCopier.Decoder {
        protected final HostedImageLayerBuildingSupport imageLayerBuildingSupport;

        @SuppressWarnings("this-escape")
        public AbstractSVMGraphDecoder(Class<?> clazz, AnalysisMethod analysisMethod, SnippetReflectionProvider snippetReflectionProvider, NodeClassMap nodeClassMap) {
            super(clazz);
            this.imageLayerBuildingSupport = HostedImageLayerBuildingSupport.singleton();
            SVMImageLayerLoader imageLayerLoader = imageLayerBuildingSupport.getLoader();
            addBuiltin(new ImageHeapConstantBuiltIn(null, imageLayerLoader));
            addBuiltin(new AnalysisTypeBuiltIn(imageLayerLoader));
            addBuiltin(new AnalysisMethodBuiltIn(imageLayerLoader, analysisMethod));
            addBuiltin(new AnalysisFieldBuiltIn(imageLayerLoader));
            addBuiltin(new FieldLocationIdentityBuiltIn(imageLayerLoader));
            HostedOptionValuesBuiltIn hostedOptionValuesBuiltIn = new HostedOptionValuesBuiltIn();
            addBuiltin(hostedOptionValuesBuiltIn);
            addBuiltin(new HostedOptionValuesPayloadBuiltIn());
            addBuiltin(new HostedSnippetReflectionProviderBuiltIn(snippetReflectionProvider));
            addBuiltin(new CInterfaceLocationIdentityBuiltIn());
            addBuiltin(new FastThreadLocalLocationIdentityBuiltIn());
            addBuiltin(new VMThreadLocalInfoBuiltIn());
            LayeredCGlobalTracking cGlobalTracking = new LayeredCGlobalTracking(null, CGlobalDataFeature.singleton().getAppLayerCGlobalTracking());
            addBuiltin(new CGlobalDataImplBuiltIn(cGlobalTracking));
            addBuiltin(new CGlobalDataInfoBuiltIn(cGlobalTracking));
            if (nodeClassMap != null) {
                addBuiltin(new NodeClassMapBuiltin(nodeClassMap));
            }
        }

        @Override
        public Class<?> loadClass(String className) {
            return imageLayerBuildingSupport.lookupClass(false, className);
        }
    }

    public static class SVMGraphHostedToAnalysisElementsDecoder extends AbstractSVMGraphDecoder {
        @SuppressWarnings("this-escape")
        public SVMGraphHostedToAnalysisElementsDecoder(Class<?> clazz, AnalysisMethod analysisMethod, SnippetReflectionProvider snippetReflectionProvider, NodeClassMap nodeClassMap) {
            super(clazz, analysisMethod, snippetReflectionProvider, nodeClassMap);
            SVMImageLayerLoader imageLayerLoader = imageLayerBuildingSupport.getLoader();
            addBuiltin(new HostedToAnalysisTypeDecoderBuiltIn(imageLayerLoader));
            addBuiltin(new HostedToAnalysisMethodDecoderBuiltIn(imageLayerLoader));
            addBuiltin(new MethodRefBuiltIn(imageLayerLoader, analysisMethod, true));
        }
    }

    public static class SVMGraphDecoder extends AbstractSVMGraphDecoder {
        @SuppressWarnings("this-escape")
        public SVMGraphDecoder(Class<?> clazz, AnalysisMethod analysisMethod, SnippetReflectionProvider snippetReflectionProvider, NodeClassMap nodeClassMap) {
            super(clazz, analysisMethod, snippetReflectionProvider, nodeClassMap);
            SVMImageLayerLoader imageLayerLoader = imageLayerBuildingSupport.getLoader();
            addBuiltin(new HostedTypeBuiltIn(imageLayerLoader));
            addBuiltin(new HostedMethodBuiltIn(imageLayerLoader));
            addBuiltin(new MethodRefBuiltIn(imageLayerLoader, analysisMethod, false));
        }
    }

    /**
     * Builtin to replace a {@link NodeClassMap} during encoding with a placeholder so that a single
     * map will be shared by all {@link EncodedGraph}s processed by a
     * {@link jdk.graal.compiler.util.ObjectCopier.Encoder}.
     */
    public static class NodeClassMapBuiltin extends ObjectCopier.Builtin {
        private final NodeClassMap nodeClassMap;

        protected NodeClassMapBuiltin(NodeClassMap nodeClassMap) {
            super(NodeClassMap.class);
            this.nodeClassMap = Objects.requireNonNull(nodeClassMap);
        }

        @Override
        public void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            if (nodeClassMap != obj) {
                throw AnalysisError.shouldNotReachHere("Unexpected NodeClassMap instance encountered");
            }
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            return nodeClassMap;
        }
    }

    public static class ImageHeapConstantBuiltIn extends ObjectCopier.Builtin {
        private final SVMImageLayerWriter imageLayerWriter;
        private final SVMImageLayerLoader imageLayerLoader;

        protected ImageHeapConstantBuiltIn(SVMImageLayerWriter imageLayerWriter, SVMImageLayerLoader imageLayerLoader) {
            super(ImageHeapConstant.class, ImageHeapInstance.class, ImageHeapObjectArray.class, ImageHeapPrimitiveArray.class, ImageHeapRelocatableConstant.class);
            this.imageLayerWriter = imageLayerWriter;
            this.imageLayerLoader = imageLayerLoader;
        }

        @Override
        public void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            ImageHeapConstant imageHeapConstant = (ImageHeapConstant) obj;
            imageLayerWriter.forcePersistConstant(imageHeapConstant);
            stream.writePackedUnsignedInt(ImageHeapConstant.getConstantID(imageHeapConstant));
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            int id = stream.readPackedUnsignedInt();
            return imageLayerLoader.getOrCreateConstant(id);
        }
    }

    public static class AnalysisTypeBuiltIn extends ObjectCopier.Builtin {
        private final SVMImageLayerLoader imageLayerLoader;

        protected AnalysisTypeBuiltIn(SVMImageLayerLoader imageLayerLoader) {
            super(AnalysisType.class, PointsToAnalysisType.class);
            this.imageLayerLoader = imageLayerLoader;
        }

        @Override
        public void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            AnalysisType type = (AnalysisType) obj;
            type.registerAsTrackedAcrossLayers(TRACKED_REASON);
            stream.writePackedUnsignedInt(type.getId());
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            int id = stream.readPackedUnsignedInt();
            return imageLayerLoader.getAnalysisTypeForBaseLayerId(id);
        }
    }

    public static class AnalysisMethodBuiltIn extends ObjectCopier.Builtin {
        private final SVMImageLayerLoader imageLayerLoader;
        private final AnalysisMethod analysisMethod;

        protected AnalysisMethodBuiltIn(SVMImageLayerLoader imageLayerLoader, AnalysisMethod analysisMethod) {
            super(AnalysisMethod.class, PointsToAnalysisMethod.class);
            this.imageLayerLoader = imageLayerLoader;
            this.analysisMethod = analysisMethod;
        }

        @Override
        public void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            AnalysisMethod method = (AnalysisMethod) obj;
            method.registerAsTrackedAcrossLayers(TRACKED_REASON);
            stream.writePackedUnsignedInt(method.getId());
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            int id = stream.readPackedUnsignedInt();
            if (id == analysisMethod.getId()) {
                return analysisMethod;
            }
            return imageLayerLoader.getAnalysisMethodForBaseLayerId(id);
        }
    }

    public static class AnalysisFieldBuiltIn extends ObjectCopier.Builtin {
        private final SVMImageLayerLoader imageLayerLoader;

        protected AnalysisFieldBuiltIn(SVMImageLayerLoader imageLayerLoader) {
            super(AnalysisField.class, PointsToAnalysisField.class);
            this.imageLayerLoader = imageLayerLoader;
        }

        @Override
        public void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            AnalysisField field = (AnalysisField) obj;
            int id = encodeField(field);
            stream.writePackedUnsignedInt(id);
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            int id = stream.readPackedUnsignedInt();
            return decodeField(imageLayerLoader, id);
        }
    }

    public static class FieldLocationIdentityBuiltIn extends ObjectCopier.Builtin {
        private final SVMImageLayerLoader imageLayerLoader;

        protected FieldLocationIdentityBuiltIn(SVMImageLayerLoader imageLayerLoader) {
            super(FieldLocationIdentity.class);
            this.imageLayerLoader = imageLayerLoader;
        }

        @Override
        public void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            FieldLocationIdentity fieldLocationIdentity = (FieldLocationIdentity) obj;
            int id = encodeField((AnalysisField) fieldLocationIdentity.getField());
            stream.writePackedUnsignedInt(id);
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            int id = stream.readPackedUnsignedInt();
            return new FieldLocationIdentity(decodeField(imageLayerLoader, id));
        }
    }

    private static int encodeField(AnalysisField field) {
        field.registerAsTrackedAcrossLayers(TRACKED_REASON);
        return field.getId();
    }

    private static AnalysisField decodeField(SVMImageLayerLoader imageLayerLoader, int id) {
        return imageLayerLoader.getAnalysisFieldForBaseLayerId(id);
    }

    public abstract static class AbstractHostedTypeBuiltIn extends ObjectCopier.Builtin {
        protected final SVMImageLayerLoader svmImageLayerLoader;

        protected AbstractHostedTypeBuiltIn(SVMImageLayerLoader svmImageLayerLoader) {
            super(HostedType.class, HostedInstanceClass.class, HostedArrayClass.class);
            this.svmImageLayerLoader = svmImageLayerLoader;
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            int id = ((HostedType) obj).getWrapped().getId();
            stream.writePackedUnsignedInt(id);
        }
    }

    public static class HostedToAnalysisTypeDecoderBuiltIn extends AbstractHostedTypeBuiltIn {
        protected HostedToAnalysisTypeDecoderBuiltIn(SVMImageLayerLoader svmImageLayerLoader) {
            super(svmImageLayerLoader);
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            return getAnalysisType(svmImageLayerLoader, stream);
        }
    }

    public static class HostedTypeBuiltIn extends AbstractHostedTypeBuiltIn {
        protected HostedTypeBuiltIn(SVMImageLayerLoader svmImageLayerLoader) {
            super(svmImageLayerLoader);
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            HostedUniverse hostedUniverse = svmImageLayerLoader.getHostedUniverse();
            return hostedUniverse.lookup(getAnalysisType(svmImageLayerLoader, stream));
        }
    }

    private static AnalysisType getAnalysisType(SVMImageLayerLoader imageLayerLoader, ObjectCopierInputStream stream) throws IOException {
        int id = stream.readPackedUnsignedInt();
        return imageLayerLoader.getAnalysisTypeForBaseLayerId(id);
    }

    public abstract static class AbstractHostedMethodBuiltIn extends ObjectCopier.Builtin {
        protected final SVMImageLayerLoader svmImageLayerLoader;

        protected AbstractHostedMethodBuiltIn(SVMImageLayerLoader svmImageLayerLoader) {
            super(HostedMethod.class);
            this.svmImageLayerLoader = svmImageLayerLoader;
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            stream.writePackedUnsignedInt(((HostedMethod) obj).getWrapped().getId());
        }

        @Override
        protected abstract Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException;
    }

    public static class HostedToAnalysisMethodDecoderBuiltIn extends AbstractHostedMethodBuiltIn {
        protected HostedToAnalysisMethodDecoderBuiltIn(SVMImageLayerLoader svmImageLayerLoader) {
            super(svmImageLayerLoader);
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            return getAnalysisMethod(svmImageLayerLoader, stream);
        }
    }

    public static class HostedMethodBuiltIn extends AbstractHostedMethodBuiltIn {
        protected HostedMethodBuiltIn(SVMImageLayerLoader svmImageLayerLoader) {
            super(svmImageLayerLoader);
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            HostedUniverse hostedUniverse = svmImageLayerLoader.getHostedUniverse();
            return hostedUniverse.lookup(getAnalysisMethod(svmImageLayerLoader, stream));
        }
    }

    private static AnalysisMethod getAnalysisMethod(SVMImageLayerLoader imageLayerLoader, ObjectCopierInputStream stream) throws IOException {
        int id = stream.readPackedUnsignedInt();
        return imageLayerLoader.getAnalysisMethodForBaseLayerId(id);
    }

    private static final class MethodRefBuiltIn extends ObjectCopier.Builtin {
        private static final byte ANALYSIS_METHOD = 0;
        private static final byte HOSTED_METHOD = 1;

        private final AnalysisMethodBuiltIn analysisMethodBuiltin;
        private final AbstractHostedMethodBuiltIn hostedMethodBuiltin;

        MethodRefBuiltIn(SVMImageLayerLoader imageLayerLoader, AnalysisMethod analysisMethod, boolean hostedToAnalysis) {
            super(MethodRef.class, MethodPointer.class, MethodOffset.class);
            this.analysisMethodBuiltin = new AnalysisMethodBuiltIn(imageLayerLoader, analysisMethod);
            this.hostedMethodBuiltin = hostedToAnalysis ? new HostedToAnalysisMethodDecoderBuiltIn(imageLayerLoader) : new HostedMethodBuiltIn(imageLayerLoader);
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            MethodRef methodRef = (MethodRef) obj;
            ResolvedJavaMethod method = MethodRefSupport.getMethod(methodRef);
            if (method instanceof HostedMethod) {
                stream.writeByteValue(HOSTED_METHOD);
                hostedMethodBuiltin.encode(encoder, stream, method);
            } else if (method instanceof AnalysisMethod) {
                stream.writeByteValue(ANALYSIS_METHOD);
                analysisMethodBuiltin.encode(encoder, stream, method);
            } else {
                throw VMError.shouldNotReachHere("Unsupported method reference target: " + method.getClass().getName());
            }
            boolean permitsRewriteToPLT;
            if (methodRef instanceof MethodPointer pointer) {
                permitsRewriteToPLT = pointer.permitsRewriteToPLT();
            } else if (methodRef instanceof MethodOffset offset) {
                permitsRewriteToPLT = offset.permitsRewriteToPLT();
            } else {
                throw VMError.shouldNotReachHere("Unsupported method reference type: " + methodRef.getClass().getName());
            }
            stream.writeByteValue((byte) (permitsRewriteToPLT ? 1 : 0));
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            ResolvedJavaMethod method = switch (stream.readByteValue()) {
                case ANALYSIS_METHOD -> (ResolvedJavaMethod) analysisMethodBuiltin.decode(decoder, AnalysisMethod.class, stream);
                case HOSTED_METHOD -> (ResolvedJavaMethod) hostedMethodBuiltin.decode(decoder, HostedMethod.class, stream);
                default -> throw VMError.shouldNotReachHere("Unknown method reference target kind");
            };
            byte permitsRewriteToPLT = stream.readByteValue();
            VMError.guarantee(permitsRewriteToPLT == 0 || permitsRewriteToPLT == 1, "Invalid permitsRewriteToPLT value: %d", permitsRewriteToPLT);
            if (concreteType == MethodPointer.class) {
                return MethodRefSupport.createMethodPointer(method, permitsRewriteToPLT == 1);
            } else if (concreteType == MethodOffset.class) {
                return MethodRefSupport.createMethodOffset(method, permitsRewriteToPLT == 1);
            }
            throw VMError.shouldNotReachHere("Unsupported method reference type: " + concreteType.getName());
        }
    }

    public static class HostedOptionValuesBuiltIn extends ObjectCopier.Builtin {
        protected HostedOptionValuesBuiltIn() {
            super(HostedOptionValues.class);
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            return HostedOptionValues.singleton();
        }
    }

    public static class HostedOptionValuesPayloadBuiltIn extends ObjectCopier.Builtin {
        protected HostedOptionValuesPayloadBuiltIn() {
            super(OptionValues.class);
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            VMError.guarantee(obj == HostedOptionValues.singleton().get(),
                            "Only the HostedOptionValues singleton payload is supported: %s", obj);
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            VMError.guarantee(concreteType == OptionValues.class, "Unexpected concrete type: %s", concreteType);
            return HostedOptionValues.singleton().get();
        }
    }

    public static class HostedSnippetReflectionProviderBuiltIn extends ObjectCopier.Builtin {
        private final SnippetReflectionProvider snippetReflectionProvider;

        protected HostedSnippetReflectionProviderBuiltIn(SnippetReflectionProvider snippetReflectionProvider) {
            super(SnippetReflectionProvider.class, HostedSnippetReflectionProvider.class);
            this.snippetReflectionProvider = snippetReflectionProvider;
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            return snippetReflectionProvider;
        }
    }

    public static class CInterfaceLocationIdentityBuiltIn extends ObjectCopier.Builtin {
        protected CInterfaceLocationIdentityBuiltIn() {
            super(CInterfaceLocationIdentity.class);
        }

        private static String asString(Object obj) {
            var cInterfaceLocationIdentity = (CInterfaceLocationIdentity) obj;
            return cInterfaceLocationIdentity.toString();
        }

        @Override
        protected void makeChildIds(ObjectCopier.Encoder encoder, Object obj, ObjectCopier.ObjectPath objectPath) {
            encoder.makeStringId(asString(obj), objectPath);
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            String string = asString(obj);
            encoder.writeString(stream, string);
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            String encoded = decoder.readString(stream);
            return new CInterfaceLocationIdentity(encoded);
        }
    }

    public static class FastThreadLocalLocationIdentityBuiltIn extends ObjectCopier.Builtin {
        protected FastThreadLocalLocationIdentityBuiltIn() {
            super(FastThreadLocal.FastThreadLocalLocationIdentity.class);
        }

        private static FastThreadLocal getFastThreadLocal(Object obj) {
            var fastThreadLocalLocationIdentity = (FastThreadLocal.FastThreadLocalLocationIdentity) obj;
            return ReflectionUtil.readField(FastThreadLocal.FastThreadLocalLocationIdentity.class, "this$0", fastThreadLocalLocationIdentity);
        }

        @Override
        protected void makeChildIds(ObjectCopier.Encoder encoder, Object obj, ObjectCopier.ObjectPath objectPath) {
            makeStaticFieldIds(encoder, objectPath, getFastThreadLocal(obj));
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            writeStaticField(encoder, stream, getFastThreadLocal(obj));
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            FastThreadLocal fastThreadLocal = readStaticFieldAndGetObject(decoder, stream);
            return fastThreadLocal.getLocationIdentity();
        }
    }

    public static class VMThreadLocalInfoBuiltIn extends ObjectCopier.Builtin {
        protected VMThreadLocalInfoBuiltIn() {
            super(VMThreadLocalInfo.class);
        }

        private static FastThreadLocal getThreadLocal(Object obj) {
            VMThreadLocalCollector vmThreadLocalCollector = ImageSingletons.lookup(VMThreadLocalCollector.class);
            return vmThreadLocalCollector.getThreadLocal((VMThreadLocalInfo) obj);
        }

        @Override
        protected void makeChildIds(ObjectCopier.Encoder encoder, Object obj, ObjectCopier.ObjectPath objectPath) {
            makeStaticFieldIds(encoder, objectPath, getThreadLocal(obj));
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            writeStaticField(encoder, stream, getThreadLocal(obj));
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            FastThreadLocal fastThreadLocal = readStaticFieldAndGetObject(decoder, stream);
            return ImageSingletons.lookup(VMThreadLocalCollector.class).forFastThreadLocal(fastThreadLocal);
        }
    }

    static final class LayeredCGlobalTracking {
        private final InitialLayerCGlobalTracking initialLayerTracking;
        private final AppLayerCGlobalTracking appLayerTracking;

        private LayeredCGlobalTracking(InitialLayerCGlobalTracking initialLayerTracking, AppLayerCGlobalTracking appLayerTracking) {
            this.initialLayerTracking = initialLayerTracking;
            this.appLayerTracking = appLayerTracking;
        }

        int getEncodedIndex(CGlobalDataImpl<?> data) {
            return initialLayerTracking.getEncodedIndex(data);
        }

        CGlobalDataImpl<?> getCGlobalDataImpl(int index) {
            return appLayerTracking.registerOrGetCGlobalDataImplByPersistedIndex(index);
        }

        CGlobalDataInfo getCGlobalDataInfo(int index) {
            return appLayerTracking.registerOrGetCGlobalDataInfoByPersistedIndex(index);
        }
    }

    private static class CGlobalDataImplBuiltIn extends ObjectCopier.Builtin {
        private final LayeredCGlobalTracking cGlobalTracking;

        CGlobalDataImplBuiltIn(LayeredCGlobalTracking cGlobalTracking) {
            super(CGlobalDataImpl.class);
            this.cGlobalTracking = cGlobalTracking;
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            int id = cGlobalTracking.getEncodedIndex((CGlobalDataImpl<?>) obj);
            stream.writePackedUnsignedInt(id);
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            int id = stream.readPackedUnsignedInt();
            return cGlobalTracking.getCGlobalDataImpl(id);
        }
    }

    private static class CGlobalDataInfoBuiltIn extends ObjectCopier.Builtin {
        private final LayeredCGlobalTracking cGlobalTracking;

        CGlobalDataInfoBuiltIn(LayeredCGlobalTracking cGlobalTracking) {
            super(CGlobalDataInfo.class);
            this.cGlobalTracking = cGlobalTracking;
        }

        @Override
        protected void encode(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object obj) throws IOException {
            int id = cGlobalTracking.getEncodedIndex(((CGlobalDataInfo) obj).getData());
            stream.writePackedUnsignedInt(id);
        }

        @Override
        protected Object decode(ObjectCopier.Decoder decoder, Class<?> concreteType, ObjectCopierInputStream stream) throws IOException {
            int id = stream.readPackedUnsignedInt();
            return cGlobalTracking.getCGlobalDataInfo(id);
        }
    }

    private static void makeStaticFieldIds(ObjectCopier.Encoder encoder, ObjectCopier.ObjectPath objectPath, Object object) {
        ResolvedJavaField staticField = GuestAccess.get().lookupField(encoder.getExternalValues().get(object));
        encoder.makeStringId(staticField.getDeclaringClass().toJavaName(), objectPath);
        encoder.makeStringId(staticField.getName(), objectPath);
    }

    private static void writeStaticField(ObjectCopier.Encoder encoder, ObjectCopierOutputStream stream, Object object) throws IOException {
        ResolvedJavaField staticField = GuestAccess.get().lookupField(encoder.getExternalValues().get(object));
        encoder.writeString(stream, staticField.getDeclaringClass().toJavaName());
        encoder.writeString(stream, staticField.getName());
    }

    private static <T> T readStaticFieldAndGetObject(ObjectCopier.Decoder decoder, ObjectCopierInputStream stream) throws IOException {
        String className = decoder.readString(stream);
        String fieldName = decoder.readString(stream);
        Class<?> declaringClass = ReflectionUtil.lookupClass(false, className);
        return ReflectionUtil.readStaticField(declaringClass, fieldName);
    }
}
