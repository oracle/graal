/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.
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
package com.oracle.truffle.espresso.vmaccess;

import static com.oracle.truffle.espresso.vmaccess.EspressoExternalConstantReflectionProvider.safeGetClass;

import java.lang.annotation.Annotation;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteOrder;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;

import com.oracle.truffle.espresso.graal.DummyForeignCallsProvider;
import com.oracle.truffle.espresso.graal.DummyLoweringProvider;
import com.oracle.truffle.espresso.graal.DummyPlatformConfigurationProvider;
import com.oracle.truffle.espresso.graal.DummyReplacements;
import com.oracle.truffle.espresso.graal.DummyStampProvider;
import com.oracle.truffle.espresso.graal.EspressoConstantFieldProvider;
import com.oracle.truffle.espresso.graal.EspressoMetaAccessExtensionProvider;
import com.oracle.truffle.espresso.jvmci.DummyCodeCacheProvider;
import com.oracle.truffle.espresso.jvmci.meta.EspressoResolvedJavaType;
import com.oracle.truffle.espresso.jvmci.meta.EspressoResolvedObjectType;

import jdk.graal.compiler.api.replacements.SnippetReflectionProvider;
import jdk.graal.compiler.core.common.spi.ConstantFieldProvider;
import jdk.graal.compiler.core.common.spi.ForeignCallsProvider;
import jdk.graal.compiler.core.common.spi.MetaAccessExtensionProvider;
import jdk.graal.compiler.nodes.loop.LoopsDataProviderImpl;
import jdk.graal.compiler.nodes.spi.LoopsDataProvider;
import jdk.graal.compiler.nodes.spi.LoweringProvider;
import jdk.graal.compiler.nodes.spi.PlatformConfigurationProvider;
import jdk.graal.compiler.nodes.spi.Replacements;
import jdk.graal.compiler.nodes.spi.StampProvider;
import jdk.graal.compiler.phases.util.Providers;
import jdk.graal.compiler.vmaccess.InvocationException;
import jdk.graal.compiler.vmaccess.ResolvedJavaModule;
import jdk.graal.compiler.vmaccess.ResolvedJavaModuleLayer;
import jdk.graal.compiler.vmaccess.ResolvedJavaPackage;
import jdk.graal.compiler.vmaccess.VMAccess;
import jdk.graal.compiler.word.WordTypes;
import jdk.vm.ci.code.CodeCacheProvider;
import jdk.vm.ci.code.TargetDescription;
import jdk.vm.ci.common.JVMCIError;
import jdk.vm.ci.meta.Constant;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaRecordComponent;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.Signature;
import jdk.vm.ci.meta.UnresolvedJavaType;

/**
 * A {@link VMAccess} implementation that reflects on the state of an espresso VM in a Polyglot
 * {@link Context}.
 */
final class EspressoExternalVMAccess implements VMAccess {
    private final EspressoExternalHostProxies hostProxies;
    private final Context context;
    private final EspressoExternalResolvedPrimitiveType[] primitives;
    private final EspressoExternalMetaAccessProvider metaAccess;
    private final EspressoExternalConstantReflectionProvider constantReflection;
    private final MetaAccessExtensionProvider metaAccessExtensionProvider;
    private final Value jvmciHelper;
    private final EspressoExternalResolvedInstanceType[] arrayInterfaces;
    private final Providers providers;
    private final JavaConstant platformClassLoader;
    private final JavaConstant unsafe;
    private JavaConstant systemClassLoader;

    // Checkstyle: stop field name check
    // j.l.Object
    private final EspressoExternalResolvedInstanceType java_lang_Object;
    private final EspressoExternalResolvedJavaMethod java_lang_Object_toString;
    // j.l.Class
    private final EspressoExternalResolvedJavaMethod java_lang_Class_forName_String_boolean_ClassLoader;
    private final EspressoExternalResolvedJavaMethod java_lang_Class_getProtectionDomain;
    final EspressoExternalResolvedJavaMethod java_lang_Class_arrayType;
    private final EspressoExternalResolvedJavaMethod java_lang_Class_getModule;
    private final EspressoExternalResolvedJavaMethod java_lang_Class_getPackage;
    // j.l.a.Annotation
    final ResolvedJavaType java_lang_annotation_Annotation;
    // j.l.ClassNotFoundException
    private final EspressoExternalResolvedInstanceType java_lang_ClassNotFoundException;
    // j.l.Module
    final EspressoExternalResolvedJavaMethod java_lang_Module_getDescriptor;
    final EspressoExternalResolvedJavaMethod java_lang_Module_getPackages;
    final EspressoExternalResolvedJavaMethod java_lang_Module_isExported_String;
    final EspressoExternalResolvedJavaMethod java_lang_Module_isExported_String_Module;
    final EspressoExternalResolvedJavaMethod java_lang_Module_isOpen_String;
    final EspressoExternalResolvedJavaMethod java_lang_Module_isOpen_String_Module;
    final EspressoExternalResolvedJavaMethod java_lang_Module_getName;
    // j.l.Throwable
    final EspressoExternalResolvedInstanceType java_lang_Throwable;
    // j.l.module.ModuleDescriptor
    final EspressoExternalResolvedJavaMethod java_lang_module_ModuleDescriptor_isAutomatic;
    // j.l.NamedPackage
    final EspressoExternalResolvedJavaField java_lang_NamedPackage_module;
    // j.l.Package
    final EspressoExternalResolvedJavaMethod java_lang_Package_getPackageInfo;
    // java.security
    private final EspressoExternalResolvedJavaMethod java_security_ProtectionDomain_getCodeSource;
    private final EspressoExternalResolvedJavaMethod java_security_CodeSource_getLocation;
    // j.l.System
    private final EspressoExternalResolvedJavaMethod java_lang_System_arraycopy;
    // jdk.internal.misc.Unsafe
    private final EspressoExternalResolvedJavaMethod jdk_internal_misc_Unsafe_allocateInstance_Class;

    final EspressoExternalResolvedJavaMethod com_oracle_truffle_espresso_vmaccess_guest_GuestHostProxyHandler_createProxy;
    final EspressoExternalResolvedJavaMethod com_oracle_truffle_espresso_vmaccess_guest_GuestHostProxyHandler_computeMethodMap;
    final EspressoExternalResolvedJavaMethod com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_annotationForMap;
    final EspressoExternalResolvedJavaMethod com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_annotationMemberValue;
    final EspressoExternalResolvedJavaMethod com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_missingTypeProxy;
    final EspressoExternalResolvedJavaMethod com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_elementTypeMismatchProxy;
    final EspressoExternalResolvedJavaMethod com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_enumValue;
    final EspressoExternalResolvedJavaMethod com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_enumArray;

    private final EspressoExternalResolvedInstanceType com_oracle_truffle_espresso_vmaccess_guest_EspressoHostProxyException;
    private final EspressoExternalResolvedJavaMethod com_oracle_truffle_espresso_vmaccess_guest_EspressoHostProxyException_getHostException;

    // Boxes
    final EspressoExternalResolvedInstanceType java_lang_Boolean;
    final EspressoExternalResolvedInstanceType java_lang_Byte;
    final EspressoExternalResolvedInstanceType java_lang_Short;
    final EspressoExternalResolvedInstanceType java_lang_Character;
    final EspressoExternalResolvedInstanceType java_lang_Integer;
    final EspressoExternalResolvedInstanceType java_lang_Long;
    final EspressoExternalResolvedInstanceType java_lang_Float;
    final EspressoExternalResolvedInstanceType java_lang_Double;

    final EspressoExternalResolvedJavaMethod java_lang_Boolean_valueOf;
    final EspressoExternalResolvedJavaMethod java_lang_Byte_valueOf;
    final EspressoExternalResolvedJavaMethod java_lang_Short_valueOf;
    final EspressoExternalResolvedJavaMethod java_lang_Character_valueOf;
    final EspressoExternalResolvedJavaMethod java_lang_Integer_valueOf;
    final EspressoExternalResolvedJavaMethod java_lang_Long_valueOf;
    final EspressoExternalResolvedJavaMethod java_lang_Float_valueOf;
    final EspressoExternalResolvedJavaMethod java_lang_Double_valueOf;

    final EspressoExternalResolvedJavaMethod java_lang_Boolean_booleanValue;
    final EspressoExternalResolvedJavaMethod java_lang_Byte_byteValue;
    final EspressoExternalResolvedJavaMethod java_lang_Short_shortValue;
    final EspressoExternalResolvedJavaMethod java_lang_Character_charValue;
    final EspressoExternalResolvedJavaMethod java_lang_Integer_intValue;
    final EspressoExternalResolvedJavaMethod java_lang_Long_longValue;
    final EspressoExternalResolvedJavaMethod java_lang_Float_floatValue;
    final EspressoExternalResolvedJavaMethod java_lang_Double_doubleValue;

    final EspressoExternalResolvedJavaMethod java_util_HashMap_init;
    final EspressoExternalResolvedJavaMethod java_util_Map_put;

    final Value java_lang_String_class;
    final Value byte_array_class;
    // Checkstyle: resume field name check

    @SuppressWarnings("this-escape")
    EspressoExternalVMAccess(Context context) {
        this.context = context;
        Value bindings = context.getBindings("java");
        jvmciHelper = bindings.getMember("<JVMCI_HELPER>");
        bindings.removeMember("<JVMCI_HELPER>");
        metaAccess = new EspressoExternalMetaAccessProvider(this);
        constantReflection = new EspressoExternalConstantReflectionProvider(this);
        metaAccessExtensionProvider = new EspressoMetaAccessExtensionProvider(constantReflection);
        primitives = createPrimitiveTypes();
        java_lang_Object = new EspressoExternalResolvedInstanceType(this, requireMetaObject(context, "java.lang.Object"));
        arrayInterfaces = new EspressoExternalResolvedInstanceType[]{
                        new EspressoExternalResolvedInstanceType(this, requireMetaObject(context, "java.io.Serializable")),
                        new EspressoExternalResolvedInstanceType(this, requireMetaObject(context, "java.lang.Cloneable")),
        };
        providers = createProviders();

        ResolvedJavaType classLoaderType = providers.getMetaAccess().lookupJavaType(ClassLoader.class);
        Signature classLoaderGetterSignature = providers.getMetaAccess().parseMethodDescriptor("()Ljava/lang/ClassLoader;");
        ResolvedJavaMethod getPlatformClassLoader = classLoaderType.findMethod("getPlatformClassLoader", classLoaderGetterSignature);
        platformClassLoader = invoke(getPlatformClassLoader, null);

        ResolvedJavaType classType = providers.getMetaAccess().lookupJavaType(Class.class);
        java_lang_Class_forName_String_boolean_ClassLoader = requireMethod(classType, "forName", "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;", providers);
        java_lang_ClassNotFoundException = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(ClassNotFoundException.class);

        java_lang_Throwable = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(Throwable.class);

        ResolvedJavaType unsafeType = lookupBootClassLoaderType("jdk.internal.misc.Unsafe");
        jdk_internal_misc_Unsafe_allocateInstance_Class = requireMethod(unsafeType, "allocateInstance", "(Ljava/lang/Class;)Ljava/lang/Object;", providers);
        unsafe = invoke(requireMethod(unsafeType, "getUnsafe", "()Ljdk/internal/misc/Unsafe;", providers), null);
        java_lang_System_arraycopy = requireMethod(providers.getMetaAccess().lookupJavaType(System.class), "arraycopy", "(Ljava/lang/Object;ILjava/lang/Object;II)V", providers);

        ResolvedJavaType protectionDomainType = providers.getMetaAccess().lookupJavaType(ProtectionDomain.class);
        ResolvedJavaType codeSourceType = providers.getMetaAccess().lookupJavaType(CodeSource.class);

        java_lang_Class_getProtectionDomain = requireMethod(classType, "getProtectionDomain", "()Ljava/security/ProtectionDomain;", providers);
        java_security_ProtectionDomain_getCodeSource = requireMethod(protectionDomainType, "getCodeSource", "()Ljava/security/CodeSource;", providers);
        java_security_CodeSource_getLocation = requireMethod(codeSourceType, "getLocation", "()Ljava/net/URL;", providers);
        java_lang_Object_toString = requireMethod(java_lang_Object, "toString", "()Ljava/lang/String;", providers);
        java_lang_Class_getModule = requireMethod(classType, "getModule", "()Ljava/lang/Module;", providers);
        java_lang_Class_getPackage = requireMethod(classType, "getPackage", "()Ljava/lang/Package;", providers);
        java_lang_Class_arrayType = requireMethod(classType, "arrayType", "()Ljava/lang/Class;", providers);
        java_lang_annotation_Annotation = providers.getMetaAccess().lookupJavaType(Annotation.class);

        java_lang_String_class = constantReflection.asJavaClass(metaAccess.lookupJavaType(String.class)).getValue();
        byte_array_class = constantReflection.asJavaClass(metaAccess.lookupJavaType(byte[].class)).getValue();

        // j.l.Module
        EspressoExternalResolvedInstanceType moduleType = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(Module.class);
        java_lang_Module_getDescriptor = requireMethod(moduleType, "getDescriptor", "()Ljava/lang/module/ModuleDescriptor;", providers);
        java_lang_Module_getPackages = requireMethod(moduleType, "getPackages", "()Ljava/util/Set;", providers);
        java_lang_Module_isExported_String = requireMethod(moduleType, "isExported", "(Ljava/lang/String;)Z", providers);
        java_lang_Module_isExported_String_Module = requireMethod(moduleType, "isExported", "(Ljava/lang/String;Ljava/lang/Module;)Z", providers);
        java_lang_Module_isOpen_String = requireMethod(moduleType, "isOpen", "(Ljava/lang/String;)Z", providers);
        java_lang_Module_isOpen_String_Module = requireMethod(moduleType, "isOpen", "(Ljava/lang/String;Ljava/lang/Module;)Z", providers);
        java_lang_Module_getName = requireMethod(moduleType, "getName", "()Ljava/lang/String;", providers);
        ResolvedJavaType moduleDescriptorType = providers.getMetaAccess().lookupJavaType(java.lang.module.ModuleDescriptor.class);
        java_lang_module_ModuleDescriptor_isAutomatic = requireMethod(moduleDescriptorType, "isAutomatic", "()Z", providers);

        ResolvedJavaType namedPackageType = lookupBootClassLoaderType("java.lang.NamedPackage");
        java_lang_NamedPackage_module = requireField(namedPackageType, "module");

        ResolvedJavaType packageType = providers.getMetaAccess().lookupJavaType(java.lang.Package.class);
        java_lang_Package_getPackageInfo = requireMethod(packageType, "getPackageInfo", "()Ljava/lang/Class;", providers);

        java_lang_Boolean = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(Boolean.class);
        java_lang_Byte = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(Byte.class);
        java_lang_Short = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(Short.class);
        java_lang_Character = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(Character.class);
        java_lang_Integer = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(Integer.class);
        java_lang_Long = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(Long.class);
        java_lang_Float = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(Float.class);
        java_lang_Double = (EspressoExternalResolvedInstanceType) providers.getMetaAccess().lookupJavaType(Double.class);

        java_lang_Boolean_valueOf = requireMethod(java_lang_Boolean, "valueOf", "(Z)Ljava/lang/Boolean;", providers);
        java_lang_Byte_valueOf = requireMethod(java_lang_Byte, "valueOf", "(B)Ljava/lang/Byte;", providers);
        java_lang_Short_valueOf = requireMethod(java_lang_Short, "valueOf", "(S)Ljava/lang/Short;", providers);
        java_lang_Character_valueOf = requireMethod(java_lang_Character, "valueOf", "(C)Ljava/lang/Character;", providers);
        java_lang_Integer_valueOf = requireMethod(java_lang_Integer, "valueOf", "(I)Ljava/lang/Integer;", providers);
        java_lang_Long_valueOf = requireMethod(java_lang_Long, "valueOf", "(J)Ljava/lang/Long;", providers);
        java_lang_Float_valueOf = requireMethod(java_lang_Float, "valueOf", "(F)Ljava/lang/Float;", providers);
        java_lang_Double_valueOf = requireMethod(java_lang_Double, "valueOf", "(D)Ljava/lang/Double;", providers);

        java_lang_Boolean_booleanValue = requireMethod(java_lang_Boolean, "booleanValue", "()Z", providers);
        java_lang_Byte_byteValue = requireMethod(java_lang_Byte, "byteValue", "()B", providers);
        java_lang_Short_shortValue = requireMethod(java_lang_Short, "shortValue", "()S", providers);
        java_lang_Character_charValue = requireMethod(java_lang_Character, "charValue", "()C", providers);
        java_lang_Integer_intValue = requireMethod(java_lang_Integer, "intValue", "()I", providers);
        java_lang_Long_longValue = requireMethod(java_lang_Long, "longValue", "()J", providers);
        java_lang_Float_floatValue = requireMethod(java_lang_Float, "floatValue", "()F", providers);
        java_lang_Double_doubleValue = requireMethod(java_lang_Double, "doubleValue", "()D", providers);

        java_util_HashMap_init = requireZeroArgumentConstructor(providers.getMetaAccess().lookupJavaType(HashMap.class));
        java_util_Map_put = requireMethod(providers.getMetaAccess().lookupJavaType(Map.class), "put",
                        "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", providers);

        ResolvedJavaType hostProxyHandlerType = lookupPlatformClassLoaderType("com.oracle.truffle.espresso.vmaccess.guest.GuestHostProxyHandler");
        com_oracle_truffle_espresso_vmaccess_guest_GuestHostProxyHandler_createProxy = requireMethod(hostProxyHandlerType, "createProxy",
                        "(Ljava/lang/Object;Ljava/util/Map;Ljava/lang/Class;)Ljava/lang/Object;", providers);
        com_oracle_truffle_espresso_vmaccess_guest_GuestHostProxyHandler_computeMethodMap = requireMethod(hostProxyHandlerType, "computeMethodMap",
                        "(Ljava/lang/Class;Ljava/lang/Object;)Ljava/util/Map;", providers);
        ResolvedJavaType annotationProxyBuilderType = lookupPlatformClassLoaderType("com.oracle.truffle.espresso.vmaccess.guest.GuestAnnotationProxyBuilder");
        com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_annotationForMap = requireMethod(annotationProxyBuilderType, "annotationForMap",
                        "(Ljava/lang/Class;Ljava/util/Map;)Ljava/lang/annotation/Annotation;", providers);
        com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_annotationMemberValue = requireMethod(annotationProxyBuilderType, "annotationMemberValue",
                        "(Ljava/lang/annotation/Annotation;Ljava/lang/String;)Ljava/lang/Object;", providers);
        com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_missingTypeProxy = requireMethod(annotationProxyBuilderType, "missingTypeProxy",
                        "(Ljava/lang/String;)Ljava/lang/Object;", providers);
        com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_elementTypeMismatchProxy = requireMethod(annotationProxyBuilderType, "elementTypeMismatchProxy",
                        "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;", providers);
        com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_enumValue = requireMethod(annotationProxyBuilderType, "enumValue",
                        "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Object;", providers);
        com_oracle_truffle_espresso_vmaccess_guest_GuestAnnotationProxyBuilder_enumArray = requireMethod(annotationProxyBuilderType, "enumArray",
                        "(Ljava/lang/Class;[Ljava/lang/String;)Ljava/lang/Object;", providers);

        com_oracle_truffle_espresso_vmaccess_guest_EspressoHostProxyException = (EspressoExternalResolvedInstanceType) lookupPlatformClassLoaderType(
                        "com.oracle.truffle.espresso.vmaccess.guest.EspressoHostProxyException");
        com_oracle_truffle_espresso_vmaccess_guest_EspressoHostProxyException_getHostException = requireMethod(com_oracle_truffle_espresso_vmaccess_guest_EspressoHostProxyException,
                        "getHostException",
                        "()Ljava/lang/Object;", providers);

        hostProxies = new EspressoExternalHostProxies(this);
    }

    @Override
    public boolean isFullyIsolated() {
        return true;
    }

    private static EspressoExternalResolvedJavaMethod requireMethod(ResolvedJavaType type, String name, String methodDescriptor, Providers providers) {
        Signature forNameSignature = providers.getMetaAccess().parseMethodDescriptor(methodDescriptor);
        EspressoExternalResolvedJavaMethod method = (EspressoExternalResolvedJavaMethod) type.findMethod(name, forNameSignature);
        if (method == null) {
            throw JVMCIError.shouldNotReachHere("Could not find required method:  " + type + "." + name + " " + methodDescriptor);
        }
        return method;
    }

    /**
     * Finds the zero-argument constructor used to instantiate a guest collection through JVMCI.
     */
    private static EspressoExternalResolvedJavaMethod requireZeroArgumentConstructor(ResolvedJavaType type) {
        for (ResolvedJavaMethod method : type.getDeclaredConstructors()) {
            if (method.getSignature().getParameterCount(false) == 0) {
                return (EspressoExternalResolvedJavaMethod) method;
            }
        }
        throw JVMCIError.shouldNotReachHere("Could not find required zero-argument constructor: " + type);
    }

    private static EspressoExternalResolvedJavaField requireField(ResolvedJavaType type, String fieldName) {
        EspressoExternalResolvedJavaField field = lookupField(type, fieldName);
        if (field == null) {
            throw JVMCIError.shouldNotReachHere("Could not find required field: " + type + "." + fieldName);
        }
        return field;
    }

    private static EspressoExternalResolvedJavaField lookupField(ResolvedJavaType type, String fieldName) {
        ResolvedJavaField[] namedPackageFields = type.getInstanceFields(false);
        for (ResolvedJavaField field : namedPackageFields) {
            if (fieldName.equals(field.getName())) {
                return (EspressoExternalResolvedJavaField) field;
            }
        }
        return null;
    }

    private EspressoExternalResolvedPrimitiveType[] createPrimitiveTypes() {
        EspressoExternalResolvedPrimitiveType[] prims = new EspressoExternalResolvedPrimitiveType[JavaKind.Void.getBasicType() + 1];
        prims[JavaKind.Boolean.getBasicType()] = new EspressoExternalResolvedPrimitiveType(this, JavaKind.Boolean);
        prims[JavaKind.Byte.getBasicType()] = new EspressoExternalResolvedPrimitiveType(this, JavaKind.Byte);
        prims[JavaKind.Short.getBasicType()] = new EspressoExternalResolvedPrimitiveType(this, JavaKind.Short);
        prims[JavaKind.Char.getBasicType()] = new EspressoExternalResolvedPrimitiveType(this, JavaKind.Char);
        prims[JavaKind.Int.getBasicType()] = new EspressoExternalResolvedPrimitiveType(this, JavaKind.Int);
        prims[JavaKind.Float.getBasicType()] = new EspressoExternalResolvedPrimitiveType(this, JavaKind.Float);
        prims[JavaKind.Long.getBasicType()] = new EspressoExternalResolvedPrimitiveType(this, JavaKind.Long);
        prims[JavaKind.Double.getBasicType()] = new EspressoExternalResolvedPrimitiveType(this, JavaKind.Double);
        prims[JavaKind.Void.getBasicType()] = new EspressoExternalResolvedPrimitiveType(this, JavaKind.Void);
        return prims;
    }

    private Providers createProviders() {
        TargetDescription target = DummyCodeCacheProvider.getHostTarget();
        CodeCacheProvider codeCache = new DummyCodeCacheProvider(target);
        ConstantFieldProvider constantFieldProvider = new EspressoConstantFieldProvider(metaAccess);
        ForeignCallsProvider foreignCalls = new DummyForeignCallsProvider();
        LoweringProvider lowerer = new DummyLoweringProvider(target);
        StampProvider stampProvider = new DummyStampProvider();
        PlatformConfigurationProvider platformConfigurationProvider = new DummyPlatformConfigurationProvider();
        SnippetReflectionProvider snippetReflection = new EspressoExternalSnippetReflectionProvider(this);
        WordTypes wordTypes = new WordTypes(metaAccess, target.wordJavaKind);
        LoopsDataProvider loopsDataProvider = new LoopsDataProviderImpl();
        Providers newProviders = new Providers(metaAccess, codeCache, constantReflection, constantFieldProvider, foreignCalls,
                        lowerer, null, stampProvider, platformConfigurationProvider, metaAccessExtensionProvider, snippetReflection,
                        wordTypes, loopsDataProvider);
        Replacements replacements = new DummyReplacements(newProviders);
        return (Providers) replacements.getProviders();
    }

    Context getContext() {
        return context;
    }

    @Override
    public ResolvedJavaType lookupAppClassLoaderType(String name) {
        if (systemClassLoader == null) {
            ResolvedJavaType classLoaderType = providers.getMetaAccess().lookupJavaType(ClassLoader.class);
            Signature classLoaderGetterSignature = providers.getMetaAccess().parseMethodDescriptor("()Ljava/lang/ClassLoader;");
            ResolvedJavaMethod getSystemClassLoader = classLoaderType.findMethod("getSystemClassLoader", classLoaderGetterSignature);
            systemClassLoader = invoke(getSystemClassLoader, null);
        }
        return lookupType(name, systemClassLoader);
    }

    @Override
    public ResolvedJavaType lookupPlatformClassLoaderType(String name) {
        return lookupType(name, platformClassLoader);
    }

    @Override
    public ResolvedJavaType lookupBootClassLoaderType(String name) {
        return lookupType(name, JavaConstant.NULL_POINTER);
    }

    @Override
    public ResolvedJavaModule getModule(ResolvedJavaType type) {
        JavaConstant originalClass = providers.getConstantReflection().asJavaClass(type);
        JavaConstant module = invoke(java_lang_Class_getModule, originalClass);
        if (!(module instanceof EspressoExternalObjectConstant espressoConstant)) {
            throw new IllegalArgumentException("Constant has unexpected type " + module.getClass() + ": " + module);
        }
        Value value = espressoConstant.getValue();
        return new EspressoExternalResolvedJavaModule(this, value);
    }

    @Override
    public ResolvedJavaPackage getPackage(ResolvedJavaType type) {
        JavaConstant originalClass = providers.getConstantReflection().asJavaClass(type);
        JavaConstant pkg = invoke(java_lang_Class_getPackage, originalClass);
        if (pkg.isNull()) {
            return null;
        }
        if (!(pkg instanceof EspressoExternalObjectConstant espressoConstant)) {
            throw new IllegalArgumentException("Constant has unexpected type " + pkg.getClass() + ": " + pkg);
        }
        Value value = espressoConstant.getValue();
        return new EspressoExternalResolvedJavaPackage(this, value);
    }

    @Override
    public ResolvedJavaModuleLayer bootModuleLayer() {
        // Obtain java.lang.ModuleLayer.boot() from the guest and wrap it.
        Value moduleLayerMeta = requireMetaObject("java.lang.ModuleLayer");
        Value bootLayer = moduleLayerMeta.getMember("boot").execute();
        return new EspressoExternalResolvedJavaModuleLayer(this, bootLayer);
    }

    @Override
    public URL getCodeSourceLocation(ResolvedJavaType type) {
        JavaConstant originalClass = providers.getConstantReflection().asJavaClass(type);

        JavaConstant pd = invoke(java_lang_Class_getProtectionDomain, originalClass);
        JavaConstant cs = invoke(java_security_ProtectionDomain_getCodeSource, pd);
        if (cs.isNull()) {
            return null;
        }
        JavaConstant location = invoke(java_security_CodeSource_getLocation, cs);
        if (location.isNull()) {
            return null;
        }
        JavaConstant locationStringConstant = invoke(java_lang_Object_toString, location);
        String locationString = providers.getSnippetReflection().asObject(String.class, locationStringConstant);
        try {
            return new URI(locationString).toURL();
        } catch (MalformedURLException | URISyntaxException e) {
            throw JVMCIError.shouldNotReachHere(e);
        }
    }

    private ResolvedJavaType lookupType(String name, JavaConstant classLoader) {
        JavaConstant nameConstant = constantReflection.forString(name);
        JavaConstant cls;
        try {
            cls = invoke(java_lang_Class_forName_String_boolean_ClassLoader, null, nameConstant, JavaConstant.FALSE, classLoader);
            JVMCIError.guarantee(!cls.isNull(), "forName should return a result or throw");
        } catch (InvocationException e) {
            JavaConstant exceptionObject = e.getExceptionObject();
            if (java_lang_ClassNotFoundException.isInstance(exceptionObject)) {
                return null;
            }
            if (e.getCause() instanceof PolyglotException pe) {
                throw throwHostException(pe);
            }
            throw e;
        }
        return constantReflection.asJavaType(cls);
    }

    @Override
    public Providers getProviders() {
        return providers;
    }

    /**
     * Marker interface for a concrete implementation of a {@link ResolvedJavaType},
     * {@link ResolvedJavaMethod} or {@link ResolvedJavaField} owned by
     * {@link EspressoExternalVMAccess}.
     */
    interface Element {
    }

    @Override
    public boolean owns(ResolvedJavaType value) {
        return value instanceof Element;
    }

    @Override
    public boolean owns(ResolvedJavaMethod value) {
        return value instanceof Element;
    }

    @Override
    public boolean owns(ResolvedJavaField value) {
        return value instanceof Element;
    }

    @Override
    public JavaConstant invoke(ResolvedJavaMethod method, JavaConstant receiver, JavaConstant... arguments) {
        if (!(method instanceof EspressoExternalResolvedJavaMethod espressoMethod)) {
            throw new IllegalArgumentException("Expected an EspressoExternalResolvedJavaMethod, got " + safeGetClass(method));
        }
        return espressoMethod.invoke(receiver, arguments);
    }

    @Override
    public void writeField(ResolvedJavaField field, JavaConstant receiver, JavaConstant value) {
        if (!(field instanceof EspressoExternalResolvedJavaField espressoField)) {
            throw new IllegalArgumentException("Expected an EspressoExternalResolvedJavaField, got " + safeGetClass(field));
        }
        espressoField.writeValue(receiver, value);
    }

    @Override
    public JavaConstant asArrayConstant(ResolvedJavaType componentType, JavaConstant... elements) {
        if (!(componentType.getArrayClass() instanceof EspressoExternalResolvedArrayType arrayType)) {
            throw new IllegalArgumentException("Invalid component type");
        }
        EspressoResolvedJavaType elementalType = arrayType.getElementalType();
        Value array;
        boolean isPrimitiveArray;
        int dimensions = arrayType.getDimensions();
        if (elementalType instanceof EspressoExternalResolvedInstanceType elementalInstanceType) {
            array = invokeJVMCIHelper("newObjectArray", elementalInstanceType.getMetaObject(), dimensions, elements.length);
            isPrimitiveArray = false;
        } else {
            JavaKind javaKind = elementalType.getJavaKind();
            assert javaKind.isPrimitive() && javaKind != JavaKind.Void;
            array = invokeJVMCIHelper("newPrimitiveArray", (int) javaKind.getTypeChar(), dimensions, elements.length);
            isPrimitiveArray = dimensions == 1;
        }
        if (isPrimitiveArray) {
            JavaKind javaKind = elementalType.getJavaKind();
            for (int i = 0; i < elements.length; i++) {
                JavaConstant element = elements[i];
                if (javaKind != element.getJavaKind()) {
                    throw new IllegalArgumentException("Element " + i + " should be a " + javaKind + " but was " + element.getJavaKind());
                }
                if (element.isDefaultForKind()) {
                    continue;
                }
                array.setArrayElement(i, element.asBoxedPrimitive());
            }
        } else {
            for (int i = 0; i < elements.length; i++) {
                JavaConstant element = elements[i];
                if (element.isNull()) {
                    continue;
                }
                if (!(element instanceof EspressoExternalObjectConstant objectElement)) {
                    throw new IllegalArgumentException("Element " + i + " should be an espresso object constant, got " + safeGetClass(element));
                }
                try {
                    array.setArrayElement(i, objectElement.getValue());
                } catch (ClassCastException e) {
                    throw new IllegalArgumentException("Element " + i + " is not an instance of the component type", e);
                }
            }
        }
        return new EspressoExternalObjectConstant(this, array);
    }

    @Override
    public JavaConstant createPrimitiveArray(JavaKind kind, int length) {
        if (kind == null || !kind.isPrimitive() || kind == JavaKind.Void) {
            throw new IllegalArgumentException("Expected a non-void primitive kind, got " + kind);
        }
        if (length < 0) {
            throw new NegativeArraySizeException("Negative array size: " + length);
        }
        Value array = invokeJVMCIHelper("newPrimitiveArray", (int) kind.getTypeChar(), 1, length);
        return new EspressoExternalObjectConstant(this, array);
    }

    @Override
    public JavaConstant clonePrimitiveArray(JavaConstant primitiveArray) {
        if (!(primitiveArray instanceof EspressoExternalObjectConstant objectConstant)) {
            throw new IllegalArgumentException("Expected an EspressoExternalObjectConstant, got " + safeGetClass(primitiveArray));
        }
        EspressoResolvedObjectType arrayType = objectConstant.getType();
        if (!(arrayType.isArray() && arrayType.getComponentType().isPrimitive())) {
            throw new IllegalArgumentException("Expected a primitive array constant, got " + arrayType);
        }
        Value copy = invokeJVMCIHelper("clonePrimitiveArray", objectConstant.getValue());
        return new EspressoExternalObjectConstant(this, copy);
    }

    @Override
    public void copyArray(JavaConstant src, int srcPos, JavaConstant dest, int destPos, int length) {
        if (!(src instanceof EspressoExternalObjectConstant srcArray)) {
            throw new IllegalArgumentException("Expected an EspressoExternalObjectConstant for src, got " + safeGetClass(src));
        }
        if (!(dest instanceof EspressoExternalObjectConstant destArray)) {
            throw new IllegalArgumentException("Expected an EspressoExternalObjectConstant for dest, got " + safeGetClass(dest));
        }
        if (!srcArray.getType().isArray()) {
            throw new IllegalArgumentException("Expected an array constant for src, got " + srcArray.getType());
        }
        if (!destArray.getType().isArray()) {
            throw new IllegalArgumentException("Expected an array constant for dest, got " + destArray.getType());
        }
        try {
            invoke(java_lang_System_arraycopy, null, srcArray, JavaConstant.forInt(srcPos), destArray, JavaConstant.forInt(destPos), JavaConstant.forInt(length));
        } catch (InvocationException e) {
            if (e.getCause() instanceof PolyglotException polyglotException) {
                throw throwHostException(polyglotException);
            }
            throw e;
        }
    }

    @Override
    public void writeArrayElement(JavaConstant array, int index, JavaConstant element) {
        if (!(array instanceof EspressoExternalObjectConstant espressoArray)) {
            throw new IllegalArgumentException("Expected an EspressoExternalObjectConstant, got " + safeGetClass(array));
        }
        EspressoResolvedObjectType arrayType = espressoArray.getType();
        if (!arrayType.isArray()) {
            throw new IllegalArgumentException("Expected an array type, got " + arrayType);
        }
        ResolvedJavaType componentType = arrayType.getComponentType();
        Object unwrappedValue;
        if (componentType.isPrimitive()) {
            if (componentType.getJavaKind() != element.getJavaKind()) {
                throw new IllegalArgumentException("Element " + element + " should be a " + componentType.getJavaKind() + ", got " + element.getJavaKind());
            }
            unwrappedValue = element.asBoxedPrimitive();
        } else if (element.isNull()) {
            unwrappedValue = null;
        } else {
            if (!(element instanceof EspressoExternalObjectConstant objectElement)) {
                throw new IllegalArgumentException("Element " + element + " should be an espresso object constant, got " + safeGetClass(element));
            }
            unwrappedValue = objectElement.getValue();
        }
        try {
            espressoArray.getValue().setArrayElement(index, unwrappedValue);
        } catch (ClassCastException e) {
            /*
             * This exception suggests that the element is not assignable to the component type of
             * the array, but let's double-check to make sure we do not re-interpret an unrelated
             * exception.
             */
            if (element instanceof EspressoExternalObjectConstant objectConstant && !componentType.isAssignableFrom(objectConstant.getType())) {
                throw new IllegalArgumentException("Element " + element + " of type " + objectConstant.getType() + " is not assignable to " + componentType, e);
            }
            // Unrelated exception, just rethrow it.
            throw e;
        }
    }

    @Override
    public ResolvedJavaMethod asResolvedJavaMethod(Constant constant) {
        if (constant instanceof EspressoExternalObjectConstant espressoConstant) {
            // j.l.r.Executable?
            Value value = espressoConstant.getValue();
            String name = value.getMetaObject().getMetaQualifiedName();
            if ("java.lang.reflect.Method".equals(name) || "java.lang.reflect.Constructor".equals(name)) {
                return EspressoExternalConstantReflectionProvider.methodAsJavaResolvedMethod(value, this);
            }
        }
        return null;
    }

    @Override
    public ResolvedJavaField asResolvedJavaField(Constant constant) {
        if (constant instanceof EspressoExternalObjectConstant espressoConstant) {
            // j.l.r.Field?
            Value value = espressoConstant.getValue();
            if ("java.lang.reflect.Field".equals(value.getMetaObject().getMetaQualifiedName())) {
                return EspressoExternalConstantReflectionProvider.fieldAsJavaResolvedField(value, this);
            }
        }
        return null;
    }

    @Override
    public ResolvedJavaPackage asResolvedJavaPackage(Constant constant) {
        if (constant instanceof EspressoExternalObjectConstant espressoConstant) {
            Value value = espressoConstant.getValue();
            if ("java.lang.Package".equals(value.getMetaObject().getMetaQualifiedName())) {
                return new EspressoExternalResolvedJavaPackage(this, value);
            }
        }
        return null;
    }

    @Override
    public ResolvedJavaRecordComponent asResolvedJavaRecordComponent(Constant constant) {
        if (constant instanceof EspressoExternalObjectConstant espressoConstant &&
                        "java.lang.reflect.RecordComponent".equals(espressoConstant.getValue().getMetaObject().getMetaQualifiedName())) {
            Value value = espressoConstant.getValue();
            /*
             * The default JVMCI lookup accepts a host RecordComponent. Mirror its matching logic for
             * this guest reflection object.
             */
            ResolvedJavaType declaringRecord = EspressoExternalConstantReflectionProvider.classAsType(value.invokeMember("getDeclaringRecord"), this);
            String name = value.invokeMember("getName").asString();
            ResolvedJavaType type = EspressoExternalConstantReflectionProvider.classAsType(value.invokeMember("getType"), this);
            for (ResolvedJavaRecordComponent component : declaringRecord.getRecordComponents()) {
                if (component.getName().equals(name) && component.getType().equals(type)) {
                    return component;
                }
            }
            throw new JVMCIError("unresolved RecordComponent %s", value);
        }
        return null;
    }

    @Override
    public JavaConstant asFieldConstant(ResolvedJavaField field) {
        if (!(field instanceof EspressoExternalResolvedJavaField espressoField)) {
            throw new IllegalArgumentException("Expected an EspressoExternalResolvedJavaMethod, got " + safeGetClass(field));
        }
        if (field.isInternal()) {
            return null;
        }
        Value value = espressoField.getReflectFieldMirror();
        if (value.isNull()) {
            return null;
        }
        return new EspressoExternalObjectConstant(this, value);
    }

    @Override
    public JavaConstant asExecutableConstant(ResolvedJavaMethod method) {
        if (!(method instanceof EspressoExternalResolvedJavaMethod espressoMethod)) {
            throw new IllegalArgumentException("Expected an EspressoExternalResolvedJavaMethod, got " + safeGetClass(method));
        }
        if (espressoMethod.isClassInitializer()) {
            return null;
        }
        Value value = espressoMethod.getReflectExecutableMirror();
        if (value.isNull()) {
            return null;
        }
        return new EspressoExternalObjectConstant(this, value);
    }

    static RuntimeException throwHostException(PolyglotException e) {
        throw sneakyThrow(asHostException(e));
    }

    /**
     * Attempts to convert {@code e} into an equivalent host-side Java exception. This allows
     * host-side {@code catch} statements to work as expected instead of being by-passed due to
     * exception wrapping. Conversion fails if {@code !e.isGuestException()} or the type of the
     * guest exception is missing or is not one of the handled conversion types.
     * <p>
     * Conversion is applied recursively to {@code e.getCause()} if it's non-null.
     *
     * @return the converted exception if conversion was possible, {@code e} otherwise
     */
    private static Throwable asHostException(PolyglotException e) {
        if (e.isHostException()) {
            Throwable hostException = e.asHostException();
            if (hostException != null) {
                return hostException;
            }
        }
        if (!e.isGuestException()) {
            return e;
        }
        Value guestException = e.getGuestObject();
        if (guestException == null || guestException.isNull()) {
            return e;
        }
        Value guestExceptionMetaobject = guestException.getMetaObject();
        if (guestExceptionMetaobject == null || guestExceptionMetaobject.isNull()) {
            return e;
        }
        String guestExceptionQualifiedType = guestExceptionMetaobject.getMetaQualifiedName();
        final String message = e.getMessage();
        Throwable t = switch (guestExceptionQualifiedType) {
            // Exceptions
            case "java.lang.ArithmeticException" -> new ArithmeticException(message);
            case "java.lang.ArrayIndexOutOfBoundsException" -> new ArrayIndexOutOfBoundsException(message);
            case "java.lang.ArrayStoreException" -> new ArrayStoreException(message);
            case "java.lang.ClassCastException" -> new ClassCastException(message);
            case "java.lang.ClassNotFoundException" -> new ClassNotFoundException(message);
            case "java.lang.CloneNotSupportedException" -> new CloneNotSupportedException(message);
            case "java.lang.IllegalAccessException" -> new IllegalAccessException(message);
            case "java.lang.IllegalArgumentException" -> new IllegalArgumentException(message);
            case "java.lang.IllegalStateException" -> new IllegalStateException(message);
            case "java.lang.IndexOutOfBoundsException" -> new IndexOutOfBoundsException(message);
            case "java.lang.InstantiationException" -> new InstantiationException(message);
            case "java.lang.reflect.InaccessibleObjectException" -> new java.lang.reflect.InaccessibleObjectException(message);
            case "java.lang.NegativeArraySizeException" -> new NegativeArraySizeException(message);
            case "java.lang.NoSuchFieldException" -> new NoSuchFieldException(message);
            case "java.lang.NoSuchMethodException" -> new NoSuchMethodException(message);
            case "java.lang.NullPointerException" -> new NullPointerException(message);
            case "java.lang.RuntimeException" -> new RuntimeException(message);
            case "java.lang.StringIndexOutOfBoundsException" -> new StringIndexOutOfBoundsException(message);
            case "java.lang.UnsupportedOperationException" -> new UnsupportedOperationException(message);
            case "java.lang.invoke.WrongMethodTypeException" -> new java.lang.invoke.WrongMethodTypeException(message);

            // Errors
            case "java.lang.AbstractMethodError" -> new AbstractMethodError(message);
            case "java.lang.BootstrapMethodError" -> new BootstrapMethodError(message);
            case "java.lang.ClassCircularityError" -> new ClassCircularityError(message);
            case "java.lang.ClassFormatError" -> new ClassFormatError(message);
            case "java.lang.IllegalAccessError" -> new IllegalAccessError(message);
            case "java.lang.IncompatibleClassChangeError" -> new IncompatibleClassChangeError(message);
            case "java.lang.InstantiationError" -> new InstantiationError(message);
            case "java.lang.InternalError" -> new InternalError(message);
            case "java.lang.LinkageError" -> new LinkageError(message);
            case "java.lang.NoClassDefFoundError" -> new NoClassDefFoundError(message);
            case "java.lang.NoSuchFieldError" -> new NoSuchFieldError(message);
            case "java.lang.NoSuchMethodError" -> new NoSuchMethodError(message);
            case "java.lang.OutOfMemoryError" -> new OutOfMemoryError(message);
            case "java.lang.StackOverflowError" -> new StackOverflowError(message);
            case "java.lang.UnsatisfiedLinkError" -> new UnsatisfiedLinkError(message);
            default -> {
                // All exceptions in the `java.` namespace should be converted.
                assert !guestExceptionQualifiedType.startsWith("java.") : "missing conversion for " + guestExceptionQualifiedType;
                yield e;
            }
        };
        if (t != e) {
            t.setStackTrace(e.getStackTrace());
            Throwable cause = e.getCause();
            if (cause != null) {
                if (cause instanceof PolyglotException polyglotCause) {
                    t.initCause(asHostException(polyglotCause));
                } else {
                    t.initCause(cause);
                }
            }
        }
        return t;
    }

    @SuppressWarnings("unchecked")
    static <T extends Throwable> RuntimeException sneakyThrow(Throwable ex) throws T {
        throw (T) ex;
    }

    Value getPrimitiveClass(JavaKind kind) {
        return switch (kind) {
            case Boolean -> getPrimitiveClass("Boolean");
            case Byte -> getPrimitiveClass("Byte");
            case Short -> getPrimitiveClass("Short");
            case Char -> getPrimitiveClass("Character");
            case Int -> getPrimitiveClass("Integer");
            case Float -> getPrimitiveClass("Float");
            case Long -> getPrimitiveClass("Long");
            case Double -> getPrimitiveClass("Double");
            case Void -> getPrimitiveClass("Void");
            default -> throw new IllegalArgumentException("Bad primitive kind: " + kind);
        };
    }

    private Value getPrimitiveClass(String boxName) {
        String identifier = "java.lang." + boxName;
        Value result = requireMetaObject(context, identifier).getMember("TYPE");
        assert result.getMember("static").isMetaObject() : result;
        return result;
    }

    private static Value requireMetaObject(Context context, String name) {
        Value result = lookupMetaObject(context, name);
        JVMCIError.guarantee(result != null && !result.isNull(), "Couldn't find %s", name);
        return result;
    }

    private static Value lookupMetaObject(Context context, String name) {
        Value result;
        try {
            result = context.getBindings("java").getMember(name);
        } catch (PolyglotException e) {
            throw throwHostException(e);
        }
        JVMCIError.guarantee(result == null || result.isMetaObject(), "Unexpected result: %s", result);
        return result;
    }

    Value lookupMetaObject(String name) {
        return lookupMetaObject(context, name);
    }

    Value requireMetaObject(String name) {
        return requireMetaObject(context, name);
    }

    JavaType lookupType(String name, ResolvedJavaType accessingClass, boolean resolve) {
        Objects.requireNonNull(accessingClass);
        Objects.requireNonNull(name);
        if (!(accessingClass instanceof EspressoExternalResolvedInstanceType accessingInstantType)) {
            throw new IllegalArgumentException("Expected an espresso instance type as accessing class");
        }
        return lookupType(name, accessingInstantType, resolve);
    }

    EspressoExternalResolvedInstanceType getJavaLangObject() {
        return java_lang_Object;
    }

    EspressoExternalResolvedInstanceType[] getArrayInterfaces() {
        return arrayInterfaces;
    }

    JavaType lookupType(String name, EspressoExternalResolvedInstanceType accessingClass, boolean resolve) {
        JVMCIError.guarantee(!name.isEmpty(), "Name must not be empty");
        if (name.charAt(0) == '[') {
            int dims = 0;
            do {
                dims++;
            } while (dims < name.length() && name.charAt(dims) == '[');
            if (dims >= name.length()) {
                throw new IllegalArgumentException("Invalid type: " + name);
            }
            JavaType javaType = lookupNonArrayType(name.substring(dims), accessingClass, resolve);
            if (javaType instanceof EspressoResolvedJavaType resolved) {
                return new EspressoExternalResolvedArrayType(resolved, dims, this);
            }
            if (resolve) {
                throw new NoClassDefFoundError(name);
            }
            return UnresolvedJavaType.create(name);
        }
        return lookupNonArrayType(name, accessingClass, resolve);
    }

    private JavaType lookupNonArrayType(String name, EspressoExternalResolvedInstanceType accessingClass, boolean resolve) {
        assert !name.isEmpty() && name.charAt(0) != '[';
        if (name.length() == 1) {
            JavaKind kind = JavaKind.fromPrimitiveOrVoidTypeChar(name.charAt(0));
            return forPrimitiveKind(kind);
        }
        JVMCIError.guarantee(name.charAt(0) == 'L' && name.charAt(name.length() - 1) == ';', "Invalid type: " + name);
        Value meta = invokeJVMCIHelper("lookupInstanceType", name, accessingClass.getMetaObject(), resolve);
        if (meta.isNull()) {
            if (resolve) {
                /*
                 * lookupInstanceType should throw for unresolved symbols when resolve is true. It
                 * can currently return null for symbols unknown to Espresso; see GR-76549 for fixing
                 * that in the guest helper.
                 */
                throw new LinkageError("Could not resolve type " + name);
            }
            return UnresolvedJavaType.create(name);
        }
        return new EspressoExternalResolvedInstanceType(this, meta);
    }

    EspressoExternalResolvedPrimitiveType forPrimitiveKind(JavaKind kind) {
        if (!kind.isPrimitive()) {
            throw new IllegalArgumentException("Not a primitive kind: " + kind);
        }
        return forPrimitiveBasicType(kind.getBasicType());
    }

    private EspressoExternalResolvedPrimitiveType forPrimitiveBasicType(int basicType) {
        if (primitives[basicType] == null) {
            throw new IllegalArgumentException("No primitive type for basic type " + basicType);
        }
        return primitives[basicType];
    }

    Value invokeJVMCIHelper(String method, Object... args) {
        try {
            return jvmciHelper.invokeMember(method, args);
        } catch (PolyglotException e) {
            throw throwHostException(e);
        }
    }

    JavaType toJavaType(Value value) {
        if (value.isNull()) {
            return null;
        }
        if (value.isString()) {
            return UnresolvedJavaType.create(value.asString());
        }
        return toResolvedJavaType(value);
    }

    private EspressoResolvedJavaType toResolvedJavaType(Value value) {
        // See com.oracle.truffle.espresso.impl.jvmci.external.TypeWrapper
        char kindChar = (char) value.getMember("kind").asInt();
        if (kindChar == '[') {
            EspressoResolvedJavaType elemental = toResolvedJavaType(value.getMember("elemental"));
            int dimensions = value.getMember("dimensions").asInt();
            return new EspressoExternalResolvedArrayType(elemental, dimensions, this);
        } else if (kindChar == 'A') {
            // JVMCI and Espresso JavaKind return `A` as the object type char
            return new EspressoExternalResolvedInstanceType(this, value.getMember("meta"));
        } else {
            return forPrimitiveKind(JavaKind.fromPrimitiveOrVoidTypeChar(kindChar));
        }
    }

    public EspressoExternalObjectConstant unsafeAllocateInstance(EspressoExternalResolvedInstanceType type) {
        return (EspressoExternalObjectConstant) invoke(jdk_internal_misc_Unsafe_allocateInstance_Class, unsafe, getProviders().getConstantReflection().asJavaClass(type));
    }

    byte[] getRawAnnotationBytes(Value metaObject, int category) {
        Value bytes = invokeJVMCIHelper("getRawAnnotationBytes", metaObject, category);
        if (bytes.isNull()) {
            return null;
        }
        long size = bytes.getBufferSize();
        byte[] result = new byte[Math.toIntExact(size)];
        bytes.readBuffer(0, result, 0, result.length);
        return result;
    }

    public boolean hasAnnotations(Value metaObject) {
        return invokeJVMCIHelper("hasAnnotations", metaObject).asBoolean();
    }

    @Override
    public void copyMemory(JavaConstant src, int srcFrom, int srcTo, byte[] dst, int dstFrom) {
        if (!(src instanceof EspressoExternalObjectConstant objectConstant)) {
            throw new IllegalArgumentException("Expected an EspressoExternalObjectConstant, got " + safeGetClass(src));
        }
        EspressoResolvedObjectType arrayType = objectConstant.getType();
        if (!(arrayType.isArray() && arrayType.getComponentType().isPrimitive())) {
            throw new IllegalArgumentException("Source should be a primitive array, got " + arrayType);
        }
        try {
            objectConstant.getValue().readBuffer(srcFrom, dst, dstFrom, srcTo - srcFrom);
        } catch (IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("Failed to copy into " + src, e);
        }
    }

    /**
     * The value is decoded directly from Espresso interop buffer access using native endianness to
     * match hosted unaligned read semantics.
     */
    @Override
    public JavaConstant readPrimitiveArrayUnaligned(JavaConstant array, JavaKind kind, int offset) {
        if (kind == null || !kind.isPrimitive() || kind == JavaKind.Void) {
            throw new IllegalArgumentException("Expected a non-void primitive kind, got " + kind);
        }
        if (!(array instanceof EspressoExternalObjectConstant objectConstant)) {
            throw new IllegalArgumentException("Expected an EspressoExternalObjectConstant, got " + safeGetClass(array));
        }
        EspressoResolvedObjectType arrayType = objectConstant.getType();
        if (!(arrayType.isArray() && arrayType.getComponentType().isPrimitive())) {
            throw new IllegalArgumentException("Source should be a primitive array, got " + arrayType);
        }
        Value value = objectConstant.getValue();
        long byteLength = value.getBufferSize();
        int bytesToRead = kind.getByteCount();
        if (offset < 0 || (long) offset + bytesToRead > byteLength) {
            throw new IllegalArgumentException("Invalid input range: " + offset + ".." + (offset + bytesToRead) + " for buffer size " + byteLength);
        }
        return switch (kind) {
            case Boolean -> JavaConstant.forBoolean(value.readBufferByte(offset) != 0);
            case Byte -> JavaConstant.forByte(value.readBufferByte(offset));
            case Short -> JavaConstant.forShort(value.readBufferShort(ByteOrder.nativeOrder(), offset));
            case Char -> JavaConstant.forChar((char) value.readBufferShort(ByteOrder.nativeOrder(), offset));
            case Int -> JavaConstant.forInt(value.readBufferInt(ByteOrder.nativeOrder(), offset));
            case Long -> JavaConstant.forLong(value.readBufferLong(ByteOrder.nativeOrder(), offset));
            case Float -> JavaConstant.forFloat(value.readBufferFloat(ByteOrder.nativeOrder(), offset));
            case Double -> JavaConstant.forDouble(value.readBufferDouble(ByteOrder.nativeOrder(), offset));
            default -> throw new IllegalArgumentException("Unsupported kind: " + kind);
        };
    }

    @Override
    public JavaConstant createHostProxy(Object hostTarget, ResolvedJavaType guestType) {
        return createHostProxy(hostTarget, guestType, Collections.emptyMap());
    }

    @Override
    public JavaConstant createHostProxy(Object hostTarget, ResolvedJavaType guestType, Map<ResolvedJavaMethod, String> methodNameMappings) {
        Objects.requireNonNull(hostTarget);
        // The mappings become part of a cache key, so snapshot them to prevent caller mutations.
        Map<ResolvedJavaMethod, String> copiedMethodNameMappings = Map.copyOf(methodNameMappings);
        if (!(Objects.requireNonNull(guestType) instanceof EspressoExternalResolvedInstanceType espressoGuestType) || !espressoGuestType.isInterface()) {
            throw new IllegalArgumentException("Invalid guest type");
        }
        Value hostProxy = hostProxies.createHostProxy(hostTarget, espressoGuestType, copiedMethodNameMappings);
        return new EspressoExternalObjectConstant(this, hostProxy);
    }

    @Override
    public Throwable unwrapHostProxyException(JavaConstant guestWrapper) {
        Objects.requireNonNull(guestWrapper);
        if (!(guestWrapper instanceof EspressoExternalObjectConstant espressoWrapper)) {
            return null;
        }
        Throwable throwable = maybeUnwrapHostException(espressoWrapper.getValue());
        if (throwable == null) {
            return null;
        }
        return throwable;
    }

    Throwable maybeUnwrapHostException(Value guestWrapper) {
        Value hostExceptionClass = com_oracle_truffle_espresso_vmaccess_guest_EspressoHostProxyException.getMetaObject().getMember("class");
        if (!guestWrapper.getMetaObject().equals(hostExceptionClass)) {
            return null;
        }
        Value hostExceptionValue = com_oracle_truffle_espresso_vmaccess_guest_EspressoHostProxyException_getHostException.getMirror().execute(guestWrapper);
        return hostExceptionValue.asHostObject();
    }
}
