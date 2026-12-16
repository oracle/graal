/*
 * Copyright (c) 2024, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.interpreter.hosted;

import static com.oracle.graal.pointsto.ObjectScanner.OtherReason;
import static com.oracle.graal.pointsto.ObjectScanner.ScanReason;
import static com.oracle.svm.interpreter.hosted.InterpreterFeature.assertionsEnabled;
import static com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod.VTBL_NO_DISPATCH;
import static com.oracle.svm.util.GuestAnnotationAccess.newAnnotationValue;

import java.util.List;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Isolate;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.word.Pointer;

import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.graal.pointsto.meta.AnalysisUniverse;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.graal.code.SubstrateBackend;
import com.oracle.svm.core.graal.code.SubstrateBackendWithAssembler;
import com.oracle.svm.core.hub.RuntimeClassLoading;
import com.oracle.svm.core.hub.crema.CremaSupport;
import com.oracle.svm.core.hub.registry.ClassRegistries;
import com.oracle.svm.core.interpreter.InterpreterForeignFunctionsSupport;
import com.oracle.svm.core.interpreter.InterpreterJNIFieldIds;
import com.oracle.svm.core.interpreter.InterpreterJNIMethodIds;
import com.oracle.svm.core.interpreter.InterpreterSupport;
import com.oracle.svm.core.jni.CallVariant;
import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.hosted.FeatureImpl;
import com.oracle.svm.hosted.classloading.RuntimeClassLoadingFeature;
import com.oracle.svm.hosted.code.CEntryPointCallStubSupport;
import com.oracle.svm.hosted.code.CEntryPointData;
import com.oracle.svm.hosted.meta.HostedField;
import com.oracle.svm.hosted.meta.HostedInstanceClass;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.meta.HostedType;
import com.oracle.svm.hosted.meta.HostedUniverse;
import com.oracle.svm.interpreter.CremaSupportImpl;
import com.oracle.svm.interpreter.InterpreterForeignFunctionsSupportImpl;
import com.oracle.svm.interpreter.InterpreterStubSection;
import com.oracle.svm.interpreter.hosted.jni.InterpreterJNIUpcallWrapperMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType;
import com.oracle.svm.jvmci.shared.meta.DeoptStub;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;

import jdk.vm.ci.meta.ResolvedJavaField;

/**
 * In this mode the interpreter is used to execute previously (= image build-time) unknown methods,
 * i.e. methods that are loaded or created at run-time.
 */

@Platforms(Platform.HOSTED_ONLY.class)
@AutomaticallyRegisteredFeature
public class CremaFeature implements InternalFeature {
    private static final String VTABLE_HOLDER_FIELD = "vtableHolder";

    private AnalysisMethod enterVTableInterpreterStub;
    private AnalysisMethod enterDirectInterpreterStub;
    private AnalysisMethod enterInterpreterForFFMUpcall;
    private AnalysisMethod enterInterpreterJNIUpcallVarargsVirtualWrapper;
    private AnalysisMethod enterInterpreterJNIUpcallArrayVirtualWrapper;
    private AnalysisMethod enterInterpreterJNIUpcallVaListVirtualWrapper;
    private AnalysisMethod enterInterpreterJNIUpcallVarargsNonVirtualWrapper;
    private AnalysisMethod enterInterpreterJNIUpcallArrayNonVirtualWrapper;
    private AnalysisMethod enterInterpreterJNIUpcallVaListNonVirtualWrapper;

    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return RuntimeClassLoading.isSupported();
    }

    @Override
    public List<Class<? extends Feature>> getRequiredFeatures() {
        return List.of(InterpreterFeature.class, RuntimeClassLoadingFeature.class);
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        ImageSingletons.add(CremaSupport.class, new CremaSupportImpl());
        VMError.guarantee(!RuntimeClassLoading.isSupported() || ClassRegistries.respectClassLoader());
        if (SubstrateOptions.isForeignAPIEnabled()) {
            ImageSingletons.add(InterpreterForeignFunctionsSupport.class, new InterpreterForeignFunctionsSupportImpl());
        }
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        FeatureImpl.BeforeAnalysisAccessImpl accessImpl = (FeatureImpl.BeforeAnalysisAccessImpl) access;
        try {
            var metaAccess = accessImpl.getMetaAccess();
            AnalysisType declaringClass = metaAccess.lookupJavaType(InterpreterStubSection.class);

            enterVTableInterpreterStub = (AnalysisMethod) JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, declaringClass,
                            "enterVTableInterpreterStub", int.class, Pointer.class);
            accessImpl.registerAsRoot(enterVTableInterpreterStub, true, "stub for interpreter");

            enterDirectInterpreterStub = (AnalysisMethod) JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, declaringClass,
                            "enterDirectInterpreterStub", InterpreterResolvedJavaMethod.class, Pointer.class);
            accessImpl.registerAsRoot(enterDirectInterpreterStub, true, "stub for interpreter");

            if (InterpreterForeignFunctionsSupport.isAvailable()) {
                AnalysisMethod enterInterpreterForFFMUpcallTarget = (AnalysisMethod) JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, declaringClass,
                                "enterInterpreterForFFMUpcall", Pointer.class, Isolate.class, Pointer.class);
                CEntryPointData entryPointData = CEntryPointData.create(enterInterpreterForFFMUpcallTarget);
                enterInterpreterForFFMUpcall = CEntryPointCallStubSupport.singleton().registerStubForMethod(enterInterpreterForFFMUpcallTarget, () -> entryPointData, List.of(
                                newAnnotationValue(DeoptStub.class, "stubType", DeoptStub.StubType.InterpreterFFMUpcallStub)));
            }

            access.registerAsInHeap(InterpreterJNIFieldIds.InterpreterJNIStaticFieldId.class);
            access.registerAsInHeap(InterpreterJNIMethodIds.InterpreterJNIMethodId.class);

            CEntryPointData unpublished = CEntryPointData.createCustomUnpublished();
            enterInterpreterJNIUpcallVarargsVirtualWrapper = registerInterpreterJNIUpcallWrapperMethod(accessImpl, CallVariant.VARARGS, false, unpublished);
            enterInterpreterJNIUpcallArrayVirtualWrapper = registerInterpreterJNIUpcallWrapperMethod(accessImpl, CallVariant.ARRAY, false, unpublished);
            enterInterpreterJNIUpcallVaListVirtualWrapper = registerInterpreterJNIUpcallWrapperMethod(accessImpl, CallVariant.VA_LIST, false, unpublished);
            enterInterpreterJNIUpcallVarargsNonVirtualWrapper = registerInterpreterJNIUpcallWrapperMethod(accessImpl, CallVariant.VARARGS, true, unpublished);
            enterInterpreterJNIUpcallArrayNonVirtualWrapper = registerInterpreterJNIUpcallWrapperMethod(accessImpl, CallVariant.ARRAY, true, unpublished);
            enterInterpreterJNIUpcallVaListNonVirtualWrapper = registerInterpreterJNIUpcallWrapperMethod(accessImpl, CallVariant.VA_LIST, true, unpublished);

            AnalysisType invokers = accessImpl.findTypeByName("java.lang.invoke.Invokers$Holder");
            for (AnalysisMethod invokersMethod : invokers.getDeclaredMethods(false)) {
                accessImpl.registerAsRoot(invokersMethod, false, "Used by method handles with crema");
            }
        } catch (NoSuchMethodError e) {
            throw VMError.shouldNotReachHere(e);
        }
    }

    private static AnalysisMethod registerInterpreterJNIUpcallWrapperMethod(FeatureImpl.BeforeAnalysisAccessImpl access, CallVariant callVariant, boolean nonVirtual, CEntryPointData entryPointData) {
        InterpreterJNIUpcallWrapperMethod wrapper = new InterpreterJNIUpcallWrapperMethod(callVariant, nonVirtual, access.getUniverse().getOriginalMetaAccess(), access.getBigBang()
                        .getWordTypes());
        AnalysisMethod analysisWrapper = access.getUniverse().lookup(wrapper);
        access.getBigBang().addRootMethod(analysisWrapper, true, "Registered in " + CremaFeature.class);
        analysisWrapper.registerAsNativeEntryPoint(entryPointData);
        return analysisWrapper;
    }

    @Override
    public void afterAnalysis(AfterAnalysisAccess access) {
        AnalysisUniverse aUniverse = ((FeatureImpl.AfterAnalysisAccessImpl) access).getUniverse();
        BuildTimeInterpreterUniverse btiUniverse = BuildTimeInterpreterUniverse.singleton();

        if (assertionsEnabled()) {
            for (AnalysisType analysisType : aUniverse.getTypes()) {
                if (!analysisType.isReachable()) {
                    continue;
                }
                assert btiUniverse.getType(analysisType) != null : "type is reachable but not part of interpreter universe: " + analysisType;
            }
        }
    }

    @Override
    public void beforeCompilation(BeforeCompilationAccess access) {
        FeatureImpl.BeforeCompilationAccessImpl accessImpl = (FeatureImpl.BeforeCompilationAccessImpl) access;
        HostedUniverse hUniverse = accessImpl.getUniverse();
        BuildTimeInterpreterUniverse iUniverse = BuildTimeInterpreterUniverse.singleton();
        ResolvedJavaField vtableHolderField = JVMCIReflectionUtil.getUniqueDeclaredField(GuestAccess.get().lookupType(InterpreterResolvedObjectType.class), VTABLE_HOLDER_FIELD);

        for (HostedMethod method : hUniverse.getMethods()) {
            InterpreterResolvedJavaMethod iMethod = iUniverse.getMethod(method);
            if (iMethod == null) {
                continue;
            }
            if (method.hasVTableIndex()) {
                iMethod.setVTableIndex(method.getVTableIndex());
            } else if (!(method.isStatic() || method.isConstructor()) && (method.isPrivate() || method.isFinal() || method.getDeclaringClass().isFinalFlagSet())) {
                /*
                 * This helps when such methods are called with call kind VTABLE_LOOKUP. Most crema
                 * paths ensure those methods will end up being called with call kind DIRECT, but
                 * setting this up anyway makes the crema call path more robust.
                 */
                iMethod.setVTableIndex(VTBL_NO_DISPATCH);
            }
        }

        ScanReason reason = new OtherReason("Manual rescan triggered before compilation from " + CremaFeature.class);
        for (HostedType hType : hUniverse.getTypes()) {
            iUniverse.mirrorSVMVTable(hType, objectType -> accessImpl.getHeapScanner().rescanField(objectType, vtableHolderField, reason));
        }

        InterpreterFeature.prepareSignatures();

        accessImpl.registerAsImmutable(CremaSupport.singleton());
        CremaSupport.singleton().setEnterDirectInterpreterStubEntryPoint(MethodRefSupport.createMethodPointer(hUniverse.lookup(enterDirectInterpreterStub)));
        if (InterpreterForeignFunctionsSupport.isAvailable()) {
            accessImpl.registerAsImmutable(InterpreterForeignFunctionsSupport.singleton());
            InterpreterForeignFunctionsSupport.singleton().setUpcallStubPointer(MethodRefSupport.createMethodPointer(hUniverse.lookup(enterInterpreterForFFMUpcall)));
        }
        InterpreterSupport.singleton().setInterpreterJNIUpcallWrapperEntryPoints(MethodRefSupport.createMethodPointer(hUniverse.lookup(enterInterpreterJNIUpcallVarargsVirtualWrapper)),
                        MethodRefSupport.createMethodPointer(hUniverse.lookup(enterInterpreterJNIUpcallArrayVirtualWrapper)),
                        MethodRefSupport.createMethodPointer(hUniverse.lookup(enterInterpreterJNIUpcallVaListVirtualWrapper)),
                        MethodRefSupport.createMethodPointer(hUniverse.lookup(enterInterpreterJNIUpcallVarargsNonVirtualWrapper)),
                        MethodRefSupport.createMethodPointer(hUniverse.lookup(enterInterpreterJNIUpcallArrayNonVirtualWrapper)),
                        MethodRefSupport.createMethodPointer(hUniverse.lookup(enterInterpreterJNIUpcallVaListNonVirtualWrapper)));
    }

    @Override
    public void afterCompilation(AfterCompilationAccess access) {
        FeatureImpl.AfterCompilationAccessImpl accessImpl = (FeatureImpl.AfterCompilationAccessImpl) access;
        BuildTimeInterpreterUniverse iUniverse = BuildTimeInterpreterUniverse.singleton();

        for (HostedType type : accessImpl.getUniverse().getTypes()) {
            if (type.isPrimitive() || type.isArray()) {
                continue;
            }
            InterpreterResolvedJavaType iType = iUniverse.getType(type.getWrapped());
            if (iType == null) {
                assert !type.getWrapped().isReachable() : "No interpreter type for " + type;
                continue;
            }

            // Setup fields info
            InterpreterResolvedObjectType objectType = (InterpreterResolvedObjectType) iType;
            initializeInterpreterFields(iUniverse, (HostedField[]) type.getStaticFields());
            if (!type.isInterface()) {
                HostedInstanceClass instanceClass = (HostedInstanceClass) type;
                objectType.setAfterFieldsOffset(instanceClass.getAfterFieldsOffset());
                initializeInterpreterFields(iUniverse, instanceClass.getInstanceFields(false));
            }
            objectType.sortDeclaredFields();
        }
    }

    private static void initializeInterpreterFields(BuildTimeInterpreterUniverse iUniverse, HostedField[] fields) {
        for (HostedField hostedField : fields) {
            InterpreterResolvedJavaField iField = iUniverse.getField(hostedField.getWrapped());
            if (iField == null) {
                assert !hostedField.isAccessed() : "No interpreter field for " + hostedField;
                continue;
            }
            if (iField.isArtificiallyReachable()) {
                VMError.guarantee(iField.isUnmaterializedConstant());
                continue;
            }
            iUniverse.initializeJavaFieldFromHosted(hostedField, iField);
        }
    }

    @Override
    public void afterAbstractImageCreation(AfterAbstractImageCreationAccess access) {
        FeatureImpl.AfterAbstractImageCreationAccessImpl accessImpl = ((FeatureImpl.AfterAbstractImageCreationAccessImpl) access);
        InterpreterStubSectionBuilder stubSection = ImageSingletons.lookup(InterpreterStubSectionBuilder.class);

        SubstrateBackend b = accessImpl.getRuntimeConfiguration().getBackendForNormalMethod();
        if (b instanceof SubstrateBackendWithAssembler<?> bAsm) {
            stubSection.createInterpreterVTableEnterStubSection(accessImpl.getImage(), bAsm);
        } else {
            throw VMError.shouldNotReachHere("Needs a backend with an assembler, it is not available with backend %s", b.getClass());
        }
    }

    @Override
    public void beforeImageWrite(BeforeImageWriteAccess access) {
        FeatureImpl.BeforeImageWriteAccessImpl accessImpl = (FeatureImpl.BeforeImageWriteAccessImpl) access;
        InterpreterStubSectionBuilder stubSection = ImageSingletons.lookup(InterpreterStubSectionBuilder.class);
        stubSection.markEnterStubPatch(accessImpl.getHostedUniverse().lookup(enterVTableInterpreterStub));
    }
}
