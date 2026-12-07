/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.interpreter.metadata;

import static com.oracle.svm.espresso.classfile.Constants.ACC_HIDDEN;
import static com.oracle.svm.espresso.classfile.Constants.ACC_STABLE;
import static com.oracle.svm.espresso.classfile.Constants.JVM_RECOGNIZED_FIELD_MODIFIERS;

import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.function.Function;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.word.impl.Word;

import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.svm.core.SubstrateMetadata;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.core.interpreter.InterpreterJNIFieldIds;
import com.oracle.svm.core.hub.crema.CremaSupport;
import com.oracle.svm.core.hub.registry.ClassRegistries;
import com.oracle.svm.core.hub.registry.SymbolsSupport;
import com.oracle.svm.core.invoke.ResolvedMember;
import com.oracle.svm.core.jni.headers.JNIFieldId;
import com.oracle.svm.jvmci.shared.meta.SharedField;
import com.oracle.svm.guest.staging.core.stack.StackOverflowCheck;
import com.oracle.svm.espresso.classfile.ClassfileParser;
import com.oracle.svm.espresso.classfile.Constants;
import com.oracle.svm.espresso.classfile.descriptors.Name;
import com.oracle.svm.espresso.classfile.descriptors.Symbol;
import com.oracle.svm.espresso.classfile.descriptors.Type;
import com.oracle.svm.espresso.classfile.descriptors.TypeSymbols;
import com.oracle.svm.guest.staging.core.heap.UnknownObjectField;
import com.oracle.svm.shared.BuildPhaseProvider.AfterCompilation;
import com.oracle.svm.shared.singletons.MultiLayeredImageSingleton;
import com.oracle.svm.shared.util.NumUtil;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAnnotationAccess;

import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.PrimitiveConstant;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.UnresolvedJavaType;

public class InterpreterResolvedJavaField extends InterpreterAnnotated implements ResolvedJavaField, CremaFieldAccess, CremaResolvedMember, ResolvedMember, SubstrateMetadata {
    public static final InterpreterResolvedJavaField[] EMPTY_ARRAY = new InterpreterResolvedJavaField[0];

    // Special offset values
    private static final int FIELD_NOT_INCLUDED = SharedField.LOC_UNINITIALIZED;
    /**
     * Typically used as offset for static fields that are part of the image but are not
     * materialized because all their usages have been inlined.
     * <p>
     * This must be synchronized with {@code HostedField.LOC_UNMATERIALIZED_STATIC_CONSTANT}.
     */
    private static final int FIELD_UNMATERIALIZED = -10;
    private static final int OFFSET_UNINITIALIZED = -11;

    private final int flags;
    private final Symbol<Name> name;
    private final Symbol<Type> typeSymbol;
    private final JavaKind javaKind;

    // Computed after analysis.
    private int offset;
    protected byte layerNum;

    private final InterpreterResolvedObjectType declaringClass;
    protected InterpreterResolvedJavaType resolvedType;

    private final boolean isWordStorage;

    /** Hosted metadata can fill this reference after the field object has entered analysis. */
    @UnknownObjectField(types = {PrimitiveConstant.class, ReferenceConstant.class}, fullyQualifiedTypes = "jdk.vm.ci.meta.NullConstant", //
                    canBeNull = true, availability = AfterCompilation.class) //
    private JavaConstant constantValue;

    @Platforms(Platform.HOSTED_ONLY.class) private AnalysisField originalField;

    /**
     * Ensures that the field metadata is kept for the interpreter, without forcing it into the
     * image. Reachability still depends on the declaring class and field type reachability.
     * Artificial reachability is useful for fields that are reachable at build-time e.g. inlined or
     * substituted. They are never accessed again at runtime in compiled code, but the interpreter
     * may still access them e.g. $assertionsDisabled.
     */
    @Platforms(Platform.HOSTED_ONLY.class) private boolean artificiallyReachable;

    // TODO move to crema once GR-71517 is resolved
    private volatile ResolvedJavaField ristrettoField;
    private static final AtomicReferenceFieldUpdater<InterpreterResolvedJavaField, ResolvedJavaField> RISTRETTO_FIELD_UPDATER = AtomicReferenceFieldUpdater
                    .newUpdater(InterpreterResolvedJavaField.class, ResolvedJavaField.class, "ristrettoField");

    protected InterpreterResolvedJavaField(
                    Symbol<Name> name, Symbol<Type> typeSymbol, int flags,
                    InterpreterResolvedJavaType resolvedType, InterpreterResolvedObjectType declaringClass,
                    int offset,
                    JavaConstant constant,
                    boolean isWordStorage) {
        this.name = MetadataUtil.requireNonNull(name);
        this.typeSymbol = MetadataUtil.requireNonNull(typeSymbol);
        this.javaKind = CremaTypeAccess.symbolToJvmciKind(typeSymbol);
        this.flags = flags;
        this.declaringClass = MetadataUtil.requireNonNull(declaringClass);
        this.offset = offset;
        this.constantValue = constant;
        this.isWordStorage = isWordStorage;
        this.resolvedType = resolvedType;
        if (resolvedType == null && TypeSymbols.isPrimitive(typeSymbol)) {
            // Primitive types are trivially resolved.
            this.resolvedType = InterpreterResolvedPrimitiveType.fromKind(CremaTypeAccess.symbolToJvmciKind(typeSymbol));
        }
        this.layerNum = NumUtil.safeToByte(Modifier.isStatic(flags) /*- Prevents 'this-escape' warning. */
                        ? MultiLayeredImageSingleton.LAYER_NUM_UNINSTALLED
                        : MultiLayeredImageSingleton.NONSTATIC_FIELD_LAYER_NUMBER);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public static InterpreterResolvedJavaField createAtBuildTime(AnalysisField originalField, InterpreterResolvedObjectType declaringClass) {
        Symbol<Name> nameSymbol = SymbolsSupport.getNames().getOrCreate(originalField.getName());
        Symbol<Type> typeSymbol = CremaTypeAccess.jvmciNameToType(originalField.getType().getName());
        boolean isStable = GuestAnnotationAccess.isAnnotationPresent(originalField, jdk.internal.vm.annotation.Stable.class);
        boolean isHidden = originalField.isInternal();
        int flags = createFlags(originalField.getModifiers(), isStable, isHidden);
        InterpreterResolvedJavaField field = new InterpreterResolvedJavaField(
                        nameSymbol, typeSymbol, flags,
                        /*- resolvedType */ null,
                        declaringClass,
                        OFFSET_UNINITIALIZED,
                        /*- constantValue */ null,
                        originalField.getType().isWordType());
        field.setOriginalField(originalField);
        return field;
    }

    private static int createFlags(int modifiers, boolean isStable, boolean isHidden) {
        return modifiers | (isStable ? ACC_STABLE : 0) | (isHidden ? ACC_HIDDEN : 0);
    }

    public static InterpreterResolvedJavaField createForInterpreter(String name, int flags,
                    JavaType type, InterpreterResolvedObjectType declaringClass,
                    int offset,
                    JavaConstant constant,
                    boolean isWordStorage,
                    int layerNum) {
        MetadataUtil.requireNonNull(type);
        MetadataUtil.requireNonNull(declaringClass);
        Symbol<Name> nameSymbol = SymbolsSupport.getNames().getOrCreate(name);
        InterpreterResolvedJavaType resolvedType = type instanceof InterpreterResolvedJavaType ? (InterpreterResolvedJavaType) type : null;
        Symbol<Type> symbolicType = resolvedType == null ? CremaTypeAccess.jvmciNameToType(type.getName()) : resolvedType.getSymbolicType();
        InterpreterResolvedJavaField result = new InterpreterResolvedJavaField(nameSymbol, symbolicType, flags, resolvedType, declaringClass, offset, constant, isWordStorage);
        if (result.isStatic()) {
            result.layerNum = NumUtil.safeToByte(layerNum);
        }
        return result;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public final AnalysisField getOriginalField() {
        return originalField;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public final void setOriginalField(AnalysisField originalField) {
        this.originalField = originalField;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public final void setUnmaterializedConstant(JavaConstant constant) {
        assert JavaConstant.NULL_POINTER.equals(constant) || constant instanceof PrimitiveConstant || constant instanceof ReferenceConstant<?>;
        this.offset = InterpreterResolvedJavaField.FIELD_UNMATERIALIZED;
        this.constantValue = constant;
    }

    public ResolvedJavaField getRistrettoField(Function<InterpreterResolvedJavaField, ResolvedJavaField> ristrettoFieldSupplier) {
        if (this.ristrettoField != null) {
            return this.ristrettoField;
        }
        /*
         * We allow concurrent allocation of a ristretto field per interpreter field. Eventually
         * however we CAS on the pointer in the interpreter representation, if another thread was
         * faster return its field.
         */
        return getOrSetRistrettoField(ristrettoFieldSupplier.apply(this));
    }

    private ResolvedJavaField getOrSetRistrettoField(ResolvedJavaField newRistrettoField) {
        if (RISTRETTO_FIELD_UPDATER.compareAndSet(this, null, newRistrettoField)) {
            return newRistrettoField;
        }
        var field = this.ristrettoField;
        assert field != null : "If CAS for null fails must have written a field already";
        return field;
    }

    public final boolean isUnmaterializedConstant() {
        return this.offset == FIELD_UNMATERIALIZED;
    }

    /**
     * A field is undefined when it is unmaterialized, and the value is not preserved for the
     * interpreter, or if the field is otherwise not part of the image. Examples of undefined fields
     * include: {@link Word} subtypes, {@link DynamicHub}'s vtable.
     */
    public final boolean isUndefined() {
        if (offset == FIELD_NOT_INCLUDED) {
            return true;
        }
        if (isUnmaterializedConstant()) {
            JavaConstant constant = getUnmaterializedConstant();
            return constant == null || constant.getJavaKind() == JavaKind.Illegal;
        }
        return false;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public final void setOffset(int offset) {
        VMError.guarantee(this.offset == OFFSET_UNINITIALIZED || this.offset == offset, "InterpreterField offset should not be set twice.");
        this.offset = offset;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public final void setInstalledLayerNum(int layerNum) {
        assert isStatic();
        VMError.guarantee(this.layerNum == MultiLayeredImageSingleton.LAYER_NUM_UNINSTALLED || this.layerNum == layerNum);
        this.layerNum = NumUtil.safeToByte(layerNum);

    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public final void setResolvedType(InterpreterResolvedJavaType resolvedType) {
        VMError.guarantee(this.resolvedType == null || this.resolvedType.equals(resolvedType),
                        "InterpreterField resolvedType should not be set twice.");
        this.resolvedType = resolvedType;
    }

    @Override
    public final int getModifiers() {
        return flags & JVM_RECOGNIZED_FIELD_MODIFIERS;
    }

    @Override
    public final int getOffset() {
        return offset;
    }

    public final int getInstalledLayerNum() {
        return layerNum;
    }

    /** Returns whether this field has addressable storage that can be encoded in a JNI field ID. */
    public final boolean canCreateJNIFieldId() {
        int fieldOffset = getOffset();
        return isStatic() ? fieldOffset >= 0 && getInstalledLayerNum() != MultiLayeredImageSingleton.LAYER_NUM_UNINSTALLED : fieldOffset > 0;
    }

    /**
     * Gets or creates the tagged JNI field ID for this interpreter field. Instance field IDs encode
     * the field offset directly. Static field IDs are cached by the declaring class loader's
     * registry and encode the declaring hub, offset, and installed static-storage layer in a
     * metaspace node.
     *
     * @return the JNI field ID
     */
    public final JNIFieldId getOrCreateJNIFieldId() {
        assert canCreateJNIFieldId();
        int fieldOffset = getOffset();
        if (!isStatic()) {
            return InterpreterJNIFieldIds.forInstanceField(fieldOffset);
        }
        DynamicHub hub = getDeclaringClass().getHub();
        ClassLoader loader = getDeclaringClass().getJavaClass().getClassLoader();
        var node = ClassRegistries.runtimeLastLayer().getRegistry(loader).getOrCreateInterpreterJNIStaticFieldId(
                        this, hub, fieldOffset, getInstalledLayerNum());
        return InterpreterJNIFieldIds.forStaticField(node);
    }

    @Override
    public final String getName() {
        return name.toString();
    }

    @Override
    public final Symbol<Name> getSymbolicName() {
        return name;
    }

    @Override
    public JavaType getType() {
        /*
         * For fields created at build-time, the type is set if it is available. We explicitly do
         * not want to trigger field type resolution at build-time.
         *
         * If the resolvedType is null, the type was not included in the image. If we were to
         * eagerly create a ResolvedJavaType for it, we would force it back in.
         */
        if (resolvedType == null) {
            // Not included. return the unresolved type.
            return UnresolvedJavaType.create(typeSymbol.toString());
        }
        return resolvedType;
    }

    public InterpreterResolvedJavaType getResolvedType() {
        return resolvedType;
    }

    @Override
    public final JavaKind getJavaKind() {
        return javaKind;
    }

    public final boolean isWordStorage() {
        return isWordStorage;
    }

    public final Symbol<Type> getSymbolicType() {
        return typeSymbol;
    }

    @Override
    public final InterpreterResolvedObjectType getDeclaringClass() {
        return declaringClass;
    }

    public final JavaConstant getUnmaterializedConstant() {
        assert offset == FIELD_UNMATERIALIZED;
        // constantValue can be "Illegal" for some folded constants, for which the value is not
        // stored in the image heap.
        // Also take into account WordBase types, which have an Object kind, but the constantValue
        // is a long.
        assert (isWordStorage()) || constantValue == null || constantValue.equals(JavaConstant.ILLEGAL) || getJavaKind() == constantValue.getJavaKind();
        return constantValue;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public final boolean isArtificiallyReachable() {
        return artificiallyReachable;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public final void markAsArtificiallyReachable() {
        this.artificiallyReachable = true;
    }

    @Override
    public final String toString() {
        return "InterpreterResolvedJavaField<holder=" + getDeclaringClass().getName() + " name=" + name + " descriptor=" + typeSymbol + " offset=" + offset + ">";
    }

    @Override
    public final boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof InterpreterResolvedJavaField)) {
            return false;
        }
        InterpreterResolvedJavaField that = (InterpreterResolvedJavaField) other;
        return name.equals(that.name) && declaringClass.equals(that.declaringClass) && typeSymbol.equals(that.typeSymbol);
    }

    @Override
    public final int hashCode() {
        int result = MetadataUtil.hashCode(name);
        result = 31 * result + MetadataUtil.hashCode(declaringClass);
        result = 31 * result + MetadataUtil.hashCode(typeSymbol);
        return result;
    }

    // region Unimplemented methods

    @Override
    public final boolean shouldEnforceInitializerCheck() {
        // Match HotSpot's bytecode rule: enforce final-field initializer writes for Java 9+ class
        // files.
        return getDeclaringClass().getConstantPool().getMajorVersion() >= ClassfileParser.JAVA_9_VERSION;
    }

    @Override
    public final void loadingConstraints(InterpreterResolvedJavaType accessingClass) {
        /*
         * Loading-constraint checks can update shared VM state and therefore must not be interrupted
         * by a StackOverflowError. Make the yellow zone available before doing any constraint work
         * so a check that starts near the regular stack boundary can finish. No application code is
         * invoked while the yellow zone is available.
         */
        StackOverflowCheck.singleton().makeYellowZoneAvailable();
        try {
            ClassLoader loader1 = accessingClass.getClassLoader();
            ClassLoader loader2 = getDeclaringClass().getClassLoader();

            if (loader1 != loader2) {
                CremaSupport.singleton().checkLoadingConstraint(getSymbolicType(), loader1, loader2);
            }
        } finally {
            StackOverflowCheck.singleton().protectYellowZone();
        }
    }

    @Override
    public final boolean isInternal() {
        throw VMError.intentionallyUnimplemented();
    }

    @Override
    public final boolean isSynthetic() {
        return (flags & Constants.ACC_SYNTHETIC) != 0;
    }

    public final boolean isTrustedFinal() {
        SubstrateUtil.guaranteeRuntimeOnly();
        return isFinal() && (isStatic() || Record.class.isAssignableFrom(getDeclaringClass().getJavaClass()) || getDeclaringClass().isHidden());
    }

    // endregion Unimplemented methods
}
