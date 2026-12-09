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
package com.oracle.svm.interpreter.ristretto.meta;

import com.oracle.svm.core.classinitialization.TypeReachedProvider;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.graal.meta.SubstrateConstantReflectionProvider;
import com.oracle.svm.graal.meta.SubstrateMetaAccess;
import com.oracle.svm.graal.meta.SubstrateType;
import com.oracle.svm.interpreter.InterpreterToVM;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;
import com.oracle.svm.interpreter.ristretto.RistrettoUtils;

import jdk.graal.compiler.api.replacements.SnippetReflectionProvider;
import jdk.graal.compiler.debug.GraalError;
import jdk.vm.ci.meta.Constant;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.MethodHandleAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Ristretto-specific constant reflection provider that enables runtime access to Crema fields. For
 * instance fields, Crema mirrors the AOT layout used by Native Image. For static fields, however,
 * Crema stores them in a special array within
 * {@link com.oracle.svm.interpreter.metadata.CremaResolvedObjectType}.
 * During profile replay, uninitialized static storage cannot be read as a constant because its
 * initialization barrier executes only when the compiled code runs.
 */
public class RistrettoConstantReflectionProvider extends SubstrateConstantReflectionProvider implements TypeReachedProvider {

    private final SnippetReflectionProvider snippetReflectionProvider;
    private final MethodHandleAccessProvider methodHandleAccessProvider;
    /**
     * Whether this provider compiles prepared profiles. Replay emits runtime initialization
     * barriers, so static fields of uninitialized classes must not be folded from default storage.
     */
    private final boolean replay;

    public RistrettoConstantReflectionProvider(SubstrateMetaAccess metaAccess, SnippetReflectionProvider snippetReflectionProvider, boolean replay) {
        super(metaAccess);
        this.snippetReflectionProvider = snippetReflectionProvider;
        this.methodHandleAccessProvider = new RistrettoMethodHandleAccessProvider(snippetReflectionProvider);
        this.replay = replay;
    }

    @Override
    public ResolvedJavaType asJavaType(Constant constant) {
        SubstrateType sType = (SubstrateType) super.asJavaType(constant);
        if (sType == null) {
            return null;
        }
        return RistrettoType.getOrCreate((InterpreterResolvedJavaType) DynamicHubUtils.getInterpreterType(sType.getHub()));
    }

    @Override
    public JavaConstant readFieldValue(ResolvedJavaField field, JavaConstant receiver) {
        // A replay-time initialization barrier has not executed yet; static storage may
        // still contain default values rather than the class initializer's results.
        if (replay && field.isStatic() && !field.getDeclaringClass().isInitialized()) {
            return null;
        }
        if (field instanceof RistrettoField rField && RistrettoUtils.isRuntimeLoaded(rField.getDeclaringClass())) {
            final InterpreterResolvedJavaField iField = rField.getInterpreterField();
            Object baseObject;
            final InterpreterResolvedJavaType declaringClass = iField.getDeclaringClass();
            JavaKind kind = iField.getJavaKind();
            if (iField.isStatic()) {
                baseObject = iField.getDeclaringClass().getStaticStorage(kind.isPrimitive(), iField.getInstalledLayerNum());
            } else {
                baseObject = snippetReflectionProvider.asObject(declaringClass.getJavaClass(), receiver);
                // A null or incompatible receiver has no instance field value to fold.
                if (baseObject == null) {
                    return null;
                }
            }
            return readConstant(iField.getJavaKind(), baseObject, iField);
        }
        return super.readFieldValue(field, receiver);
    }

    private JavaConstant readConstant(JavaKind kind, Object receiver, InterpreterResolvedJavaField iField) {
        return switch (kind) {
            case Boolean -> JavaConstant.forBoolean(InterpreterToVM.getFieldBoolean(receiver, iField));
            case Byte -> JavaConstant.forByte(InterpreterToVM.getFieldByte(receiver, iField));
            case Short -> JavaConstant.forShort(InterpreterToVM.getFieldShort(receiver, iField));
            case Char -> JavaConstant.forChar(InterpreterToVM.getFieldChar(receiver, iField));
            case Int -> JavaConstant.forInt(InterpreterToVM.getFieldInt(receiver, iField));
            case Long -> JavaConstant.forLong(InterpreterToVM.getFieldLong(receiver, iField));
            case Float -> JavaConstant.forFloat(InterpreterToVM.getFieldFloat(receiver, iField));
            case Double -> JavaConstant.forDouble(InterpreterToVM.getFieldDouble(receiver, iField));
            case Object -> snippetReflectionProvider.forObject(InterpreterToVM.getFieldObject(receiver, iField));
            default -> throw GraalError.shouldNotReachHere("Unknown kind: " + kind);
        };
    }

    @Override
    public boolean initializationCheckRequired(ResolvedJavaType type) {
        // Keep the check until both initialization and type-reached tracking need no slow path.
        return ((SubstrateType) type).getHub().getClassInitializationInfo().isSlowPathRequired();
    }

    @Override
    public MethodHandleAccessProvider getMethodHandleAccess() {
        return methodHandleAccessProvider;
    }
}
