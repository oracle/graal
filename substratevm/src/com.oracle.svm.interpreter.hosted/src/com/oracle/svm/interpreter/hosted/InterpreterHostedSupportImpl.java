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
package com.oracle.svm.interpreter.hosted;

import static com.oracle.svm.interpreter.InterpreterSupportImpl.BYTECODE_HANDLER_BCI_LOCAL;

import java.util.ArrayList;
import java.util.List;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.graal.pointsto.constraints.UnsupportedPlatformException;
import com.oracle.graal.pointsto.infrastructure.WrappedJavaMethod;
import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.graal.pointsto.meta.AnalysisUniverse;
import com.oracle.svm.core.MethodRefHolder;
import com.oracle.svm.core.code.FrameInfoEncoder;
import com.oracle.svm.core.interpreter.InterpreterHostedSupport;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.jdk.InternalVMMethod;
import com.oracle.svm.hosted.SubstrateBytecodeHandlerStub;
import com.oracle.svm.hosted.substitute.DeletedElementException;
import com.oracle.svm.interpreter.Interpreter;
import com.oracle.svm.interpreter.InterpreterKnownCompiledEntryPoints;
import com.oracle.svm.interpreter.InterpreterOptions;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.DisallowLayered;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.util.OriginalClassProvider;

import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

@InternalVMMethod
@Platforms(Platform.HOSTED_ONLY.class)
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class, other = DisallowLayered.class)
final class InterpreterHostedSupportImpl implements InterpreterHostedSupport {
    private final CremaSubstitutions cremaSubstitutions = new CremaSubstitutions();

    private final FrameInfoEncoder.ValueRetentionPolicy bytecodeHandlerValueRetentionPolicy = new FrameInfoEncoder.ValueRetentionPolicy() {
        @Override
        public boolean retainLocalValue(ResolvedJavaMethod method, ResolvedJavaMethod caller, int localIndex) {
            /* Stack walking consumes the BCI in the stub or its immediate inlined Java handler. */
            return localIndex == BYTECODE_HANDLER_BCI_LOCAL &&
                            (isInterpreterBytecodeHandlerStub(method) || (caller != null && isInterpreterBytecodeHandlerStub(caller)));
        }

        @Override
        public boolean retainStackOperand(ResolvedJavaMethod method, ResolvedJavaMethod caller, int stackIndex) {
            return false;
        }
    };

    @Override
    public ResolvedJavaType createInterpreterType(DynamicHub hub, ResolvedJavaType type) {
        BuildTimeInterpreterUniverse btiUniverse = BuildTimeInterpreterUniverse.singleton();
        AnalysisType analysisType = (AnalysisType) type;
        AnalysisUniverse analysisUniverse = analysisType.getUniverse();

        /* query type from universe, maybe already exists (due to method creation) */
        InterpreterResolvedJavaType interpreterType = btiUniverse.getOrCreateType(analysisType);

        if (analysisType.isPrimitive()) {
            return interpreterType;
        }

        InterpreterResolvedObjectType objectType = (InterpreterResolvedObjectType) interpreterType;

        ResolvedJavaMethod[] declaredMethods = objectType.getAllDeclaredMethods();
        assert declaredMethods == null || declaredMethods == InterpreterResolvedJavaMethod.EMPTY_ARRAY : "should only be set once";

        List<InterpreterResolvedJavaMethod> methods = buildInterpreterMethods(analysisType, analysisUniverse, btiUniverse);
        List<InterpreterResolvedJavaField> fields = buildInterpreterFields(analysisType, analysisUniverse, btiUniverse);

        objectType.setDeclaredMethods(methods.toArray(InterpreterResolvedJavaMethod.EMPTY_ARRAY));
        objectType.setDeclaredFields(fields.toArray(InterpreterResolvedJavaField.EMPTY_ARRAY));

        return interpreterType;
    }

    private List<InterpreterResolvedJavaMethod> buildInterpreterMethods(AnalysisType analysisType, AnalysisUniverse analysisUniverse, BuildTimeInterpreterUniverse btiUniverse) {
        List<InterpreterResolvedJavaMethod> methods = new ArrayList<>();

        // add declared methods
        for (ResolvedJavaMethod wrappedMethod : analysisType.getWrapped().getDeclaredMethods(false)) {
            addSupportedElements(btiUniverse, analysisUniverse, methods, wrappedMethod);
        }
        // add declared constructors
        for (ResolvedJavaMethod wrappedMethod : analysisType.getWrapped().getDeclaredConstructors(false)) {
            addSupportedElements(btiUniverse, analysisUniverse, methods, wrappedMethod);
        }

        return methods;
    }

    private void addSupportedElements(BuildTimeInterpreterUniverse btiUniverse, AnalysisUniverse analysisUniverse, List<InterpreterResolvedJavaMethod> methods,
                    ResolvedJavaMethod wrappedMethod) {
        if (!analysisUniverse.hostVM().platformSupported(wrappedMethod)) {
            /* ignore e.g. hosted methods */
            return;
        }

        AnalysisMethod analysisMethod;
        try {
            analysisMethod = analysisUniverse.lookup(wrappedMethod);
        } catch (DeletedElementException e) {
            /* deleted via substitution */
            return;
        } catch (UnsupportedPlatformException e) {
            /* Method has hosted type in signature */
            return;
        }
        InterpreterResolvedJavaMethod method = btiUniverse.getOrCreateMethod(analysisMethod, shouldRetainMethodCode(analysisMethod));
        if (!method.isAbstract()) {
            MethodRefHolder substitution = cremaSubstitutions.get(method);
            if (substitution != null) {
                method.setNativeEntryPoint(substitution);
            } else {
                method.setNativeEntryPoint(InterpreterResolvedJavaMethod.createMethodRef(analysisMethod));
            }
        } else {
            method.setNativeEntryPoint(InterpreterKnownCompiledEntryPoints.getThrowAbstractMethodErrorStub());
        }
        methods.add(method);
    }

    private static boolean shouldRetainMethodCode(AnalysisMethod analysisMethod) {
        /*
         * AOT methods normally should not retain bytecodes: they increase image heap size and are
         * usually unusable at runtime because constant-pool accesses cannot be resolved against a
         * proper runtime constant pool.
         *
         * Keep bytecodes for java.lang.Object::<init> as a temporary exception. Its body is
         * effectively just a ret instruction, and Ristretto currently relies on that behavior.
         */
        return analysisMethod.isConstructor() && analysisMethod.getDeclaringClass().toJavaName().equals(Object.class.getName());
    }

    private static List<InterpreterResolvedJavaField> buildInterpreterFields(AnalysisType analysisType, AnalysisUniverse analysisUniverse, BuildTimeInterpreterUniverse btiUniverse) {
        List<InterpreterResolvedJavaField> fields = new ArrayList<>();
        buildInterpreterFieldsFromArray(analysisUniverse, btiUniverse, analysisType.getWrapped().getInstanceFields(false), fields);
        buildInterpreterFieldsFromArray(analysisUniverse, btiUniverse, analysisType.getWrapped().getStaticFields(), fields);
        return fields;
    }

    private static void buildInterpreterFieldsFromArray(AnalysisUniverse analysisUniverse, BuildTimeInterpreterUniverse btiUniverse, ResolvedJavaField[] declaredFields,
                    List<InterpreterResolvedJavaField> fields) {
        for (ResolvedJavaField wrappedField : declaredFields) {
            if (wrappedField.isInternal()) {
                /* ignore internal fields */
                continue;
            }
            if (!analysisUniverse.hostVM().platformSupported(wrappedField)) {
                /* ignore e.g. hosted fields */
                continue;
            }
            if (wrappedField.getType() instanceof ResolvedJavaType resolvedFieldType && !analysisUniverse.hostVM().platformSupported(resolvedFieldType)) {
                /* ignore fields with unsupported types */
                continue;
            }
            AnalysisField analysisField;
            try {
                analysisField = analysisUniverse.lookup(wrappedField);
            } catch (DeletedElementException e) {
                /* deleted */
                continue;
            }
            InterpreterResolvedJavaField field = btiUniverse.getOrCreateField(analysisField);
            fields.add(field);
        }
    }

    @Override
    public void buildMethodIdMapping(ResolvedJavaMethod[] encodedMethods) {
        if (!InterpreterOptions.DebuggerWithInterpreter.getValue()) {
            return;
        }
        assert encodedMethods[0] == null;
        for (int i = 1; i < encodedMethods.length; i++) {
            ResolvedJavaMethod method = encodedMethods[i];
            if (method != null) {
                BuildTimeInterpreterUniverse.singleton().getMethod(method).setMethodId(i);
            }
        }
    }

    @Override
    public boolean isInterpreterBytecodeHandlerStub(ResolvedJavaMethod method) {
        ResolvedJavaMethod unwrapped = method;
        while (unwrapped instanceof WrappedJavaMethod wrapped) {
            unwrapped = wrapped.getWrapped();
        }
        return unwrapped instanceof SubstrateBytecodeHandlerStub stub && !stub.isDefaultStub() &&
                        OriginalClassProvider.getJavaClass(stub.getDeclaringClass()) == Interpreter.Root.class;
    }

    @Override
    public FrameInfoEncoder.ValueRetentionPolicy getBytecodeHandlerValueRetentionPolicy() {
        return bytecodeHandlerValueRetentionPolicy;
    }
}
