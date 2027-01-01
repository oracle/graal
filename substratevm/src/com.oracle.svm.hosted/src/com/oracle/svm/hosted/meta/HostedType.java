/*
 * Copyright (c) 2012, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.meta;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.DynamicHubProvider;
import com.oracle.svm.guest.staging.jdk.InternalVMMethod;
import com.oracle.svm.util.GuestAnnotationAccess;
import org.graalvm.word.WordBase;

import com.oracle.graal.pointsto.infrastructure.WrappedJavaType;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.hub.RuntimeClassLoading;
import com.oracle.svm.jvmci.shared.meta.SharedType;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.OriginalClassProvider;

import jdk.graal.compiler.debug.Assertions;
import jdk.vm.ci.meta.Assumptions.AssumptionResult;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaRecordComponent;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.UnresolvedJavaType;

public abstract class HostedType extends HostedElement implements SharedType, DynamicHubProvider, WrappedJavaType, OriginalClassProvider {

    public static final int INVALID_TYPECHECK_ID = -1;

    public static final HostedType[] EMPTY_ARRAY = new HostedType[0];

    protected final HostedUniverse universe;
    protected final AnalysisType wrapped;

    private final JavaKind kind;
    private final JavaKind storageKind;

    private final HostedClass superClass;
    private final HostedInterface[] interfaces;

    protected HostedArrayClass arrayType;

    /**
     * Sentinel marker for the uninitialized state of {@link #permittedSubclasses}. Indicates that
     * the permitted subclasses (for sealed types) has not yet been computed. Distinguishes this
     * state from both a computed {@code null} (not sealed) and a computed list (which may be
     * empty).
     */
    private static final List<? extends HostedType> PERMITTED_SUBCLASSES_UNINITIALIZED = new ArrayList<>();
    private List<? extends HostedType> permittedSubclasses = PERMITTED_SUBCLASSES_UNINITIALIZED;
    protected HostedType[] subTypes;
    protected HostedField[] staticFields;

    boolean loadedFromPriorLayer;
    protected int typeID;
    protected HostedMethod[] allDeclaredMethods;

    // region closed-world only fields

    protected HostedMethod[] closedTypeWorldVTable;

    /**
     * Start of type check range check. See {@link DynamicHub}.typeCheckStart
     */
    protected short typeCheckStart;

    /**
     *
     * Number of values within type check range check. See {@link DynamicHub}.typeCheckRange
     */
    protected short typeCheckRange;

    /**
     * Type check array slot to read for type check range check. See
     * {@link DynamicHub}.typeCheckSlot
     */
    protected short typeCheckSlot;

    /**
     * Array used within type checks. See {@link DynamicHub}.typeCheckSlots
     */
    protected short[] closedTypeWorldTypeCheckSlots;

    // endregion closed-world only fields

    // region open-world only fields

    protected HostedType[] typeCheckInterfaceOrder;
    /**
     * Flattened array of all dispatch tables methods installed in the hub for this type.
     */
    protected HostedMethod[] openTypeWorldDispatchTables;
    /**
     * The dispatch table metadata used by Crema: for interfaces, the i-table prototype; for
     * abstract types, the vtable; for other types, the dispatch table (v- & i-tables).
     */
    protected HostedMethod[] cremaOpenTypeWorldDispatchTables;
    /**
     * Used for tracking original call targets contained within the dispatch table. This is in
     * contrast with {@link #openTypeWorldDispatchTables}, which contains the resolved methods for
     * each of the targets for this given type. In other words,
     *
     * <code> openTypeWorldDispatchTables[i] = resolveMethod(openTypeWorldDispatchTableSlotTargets[i], [HostedType]) </code>
     */
    protected HostedMethod[] openTypeWorldDispatchTableSlotTargets;
    protected int[] itableStartingOffsets;

    /**
     * Instance class depth. Due to single-inheritance a parent class will be at the same depth in
     * all subtypes. For interface types we set this to a negative value.
     */
    protected int typeIDDepth;

    /*
     * Since we store interfaces within the openTypeWorldTypeCheckSlots, we must know both the
     * number of class and interface types to ensure we read from the correct locations.
     */

    protected int numClassTypes;

    protected int numInterfaceTypes;

    protected int[] openTypeWorldTypeCheckSlots;

    protected int interfaceID;

    // endregion open-world only fields

    public static final Object UNINITIALIZED = new Object();

    /**
     * The unique implementor of this type that can replace it in stamps as an exact type.
     * <p>
     * A {@code null} value means there is no unique implementor that can replace this type. The
     * field is set to this type itself if it has no instantiated subtypes to enable its usage as an
     * exact type, e.g., in places where the original stamp was non-exact.
     * <p>
     * In open-world analysis the field is set to {@code null} for non-leaf types since we have to
     * assume that there may be some instantiated subtypes that we haven't seen yet.
     */
    protected Object uniqueConcreteImplementation = UNINITIALIZED;

    /**
     * A more precise subtype that can replace this type as the declared type of values.
     * <p>
     * A {@code null} value means that no non-null value of this type or any subtype can exist,
     * including through permitted extensions. Graph strengthening can then replace a nullable
     * stamp with an always-null stamp or a non-null stamp with an empty stamp. The field is set to
     * this type itself when no narrower bound can be justified.
     * <p>
     * In open-world analysis the field is set to this type itself for non-leaf types since we have
     * to assume that there may be some instantiated subtypes that we haven't seen yet.
     * Uninstantiated non-core types with object storage also retain this type: even a final type
     * can receive its first instance in a later layer. A complete subtype hierarchy does not
     * establish a complete set of allocations. Preserving this bound does not mark the type as
     * instantiated in analysis.
     */
    protected Object strengthenStampType = UNINITIALIZED;

    public HostedType(HostedUniverse universe, AnalysisType wrapped, JavaKind kind, JavaKind storageKind, HostedClass superClass, HostedInterface[] interfaces) {
        this.universe = universe;
        this.wrapped = wrapped;
        this.kind = kind;
        this.storageKind = storageKind;
        this.superClass = superClass;
        this.interfaces = interfaces;
        this.typeID = INVALID_TYPECHECK_ID;
    }

    public HostedType getStrengthenStampType() {
        VMError.guarantee(strengthenStampType != UNINITIALIZED, "The strengthenStampType field not initialized for %s", this);
        return (HostedType) strengthenStampType;
    }

    public HostedType[] getSubTypes() {
        assert subTypes != null;
        return subTypes;
    }

    protected HostedMethod[] getClosedTypeWorldVTable() {
        assert closedTypeWorldVTable != null;
        return closedTypeWorldVTable;
    }

    public HostedMethod[] getOpenTypeWorldDispatchTables() {
        assert openTypeWorldDispatchTables != null;
        return openTypeWorldDispatchTables;
    }

    public HostedMethod[] getCremaOpenTypeWorldDispatchTables() {
        assert cremaOpenTypeWorldDispatchTables != null : this;
        return cremaOpenTypeWorldDispatchTables;
    }

    public HostedMethod[] getOpenTypeWorldDispatchTableSlotTargets() {
        assert openTypeWorldDispatchTableSlotTargets != null;
        return openTypeWorldDispatchTableSlotTargets;
    }

    public HostedMethod[] getVTable() {
        return SubstrateOptions.useClosedTypeWorldHubLayout() ? getClosedTypeWorldVTable() : getOpenTypeWorldDispatchTables();
    }

    public HostedMethod[] getInterpreterDispatchTable() {
        return RuntimeClassLoading.isSupported() ? getCremaOpenTypeWorldDispatchTables() : getVTable();
    }

    public int getInterpreterClassVTableLength() {
        if (itableStartingOffsets != null && itableStartingOffsets.length > 0) {
            return itableStartingOffsets[0];
        }
        /*
         * i-table offsets are only initialized for open-world dispatch tables. Otherwise the
         * interpreter dispatch table is just the class vtable, so its full length is correct.
         */
        assert SubstrateOptions.useClosedTypeWorldHubLayout() || itableStartingOffsets != null : this;
        return getInterpreterDispatchTable().length;
    }

    @Override
    public int getTypeID() {
        assert typeID != INVALID_TYPECHECK_ID;
        return typeID;
    }

    public void setTypeCheckRange(short typeCheckStart, short typeCheckRange) {
        assert SubstrateOptions.useClosedTypeWorldHubLayout();
        this.typeCheckStart = typeCheckStart;
        this.typeCheckRange = typeCheckRange;
    }

    public void setTypeCheckSlot(short typeCheckSlot) {
        assert SubstrateOptions.useClosedTypeWorldHubLayout();
        this.typeCheckSlot = typeCheckSlot;
    }

    public void setClosedTypeWorldTypeCheckSlots(short[] closedTypeWorldTypeCheckSlots) {
        assert SubstrateOptions.useClosedTypeWorldHubLayout();
        this.closedTypeWorldTypeCheckSlots = closedTypeWorldTypeCheckSlots;
    }

    public short getTypeCheckStart() {
        assert SubstrateOptions.useClosedTypeWorldHubLayout();
        return typeCheckStart;
    }

    @Override
    public TypeCheckInfo getTypeCheckInfo() {
        assert SubstrateOptions.useClosedTypeWorldHubLayout();
        return new TypeCheckInfo(typeCheckStart, typeCheckRange, typeCheckSlot);
    }

    public short getTypeCheckRange() {
        assert SubstrateOptions.useClosedTypeWorldHubLayout();
        return typeCheckRange;
    }

    public short getTypeCheckSlot() {
        assert SubstrateOptions.useClosedTypeWorldHubLayout();
        return typeCheckSlot;
    }

    public short[] getClosedTypeWorldTypeCheckSlots() {
        assert SubstrateOptions.useClosedTypeWorldHubLayout();
        assert closedTypeWorldTypeCheckSlots != null;
        return closedTypeWorldTypeCheckSlots;
    }

    public void setTypeIDDepth(int typeIDDepth) {
        assert !SubstrateOptions.useClosedTypeWorldHubLayout();
        this.typeIDDepth = typeIDDepth;
    }

    public void setNumClassTypes(int numClassTypes) {
        assert !SubstrateOptions.useClosedTypeWorldHubLayout();
        this.numClassTypes = numClassTypes;
    }

    public void setNumInterfaceTypes(int numInterfaceTypes) {
        assert !SubstrateOptions.useClosedTypeWorldHubLayout();
        this.numInterfaceTypes = numInterfaceTypes;
    }

    public void setOpenTypeWorldTypeCheckSlots(int[] openTypeWorldTypeCheckSlots) {
        assert !SubstrateOptions.useClosedTypeWorldHubLayout();
        this.openTypeWorldTypeCheckSlots = openTypeWorldTypeCheckSlots;
    }

    public int getTypeIDDepth() {
        assert !SubstrateOptions.useClosedTypeWorldHubLayout();
        return typeIDDepth;
    }

    public int getNumClassTypes() {
        assert !SubstrateOptions.useClosedTypeWorldHubLayout();
        return numClassTypes;
    }

    public int getNumInterfaceTypes() {
        assert !SubstrateOptions.useClosedTypeWorldHubLayout();
        return numInterfaceTypes;
    }

    public int[] getOpenTypeWorldTypeCheckSlots() {
        assert !SubstrateOptions.useClosedTypeWorldHubLayout();
        assert openTypeWorldTypeCheckSlots != null : this;
        return openTypeWorldTypeCheckSlots;
    }

    @Override
    public int getInterfaceID() {
        return interfaceID;
    }

    @Override
    public boolean isWordType() {
        /* Word types have the kind Object, but a primitive storageKind. */
        boolean wordType = kind != storageKind;
        assert !wordType || kind.isObject() : Assertions.errorMessage("Only words are expected to have a discrepancy between java kind and storage kind", this);
        return wordType;
    }

    /**
     * Returns all methods (including constructors and synthetic methods) that have this type as the
     * {@link HostedMethod#getDeclaringClass() declaring class}.
     */
    public HostedMethod[] getAllDeclaredMethods() {
        assert allDeclaredMethods != null : "not initialized yet";
        return allDeclaredMethods;
    }

    public void loadTypeAndInterfaceID(int newTypeID, int newInterfaceID) {
        this.typeID = newTypeID;
        this.interfaceID = newInterfaceID;
        this.loadedFromPriorLayer = true;
    }

    @Override
    public DynamicHub getHub() {
        return universe.hostVM().dynamicHub(wrapped);
    }

    @Override
    public int hashCode() {
        return getName().hashCode();
    }

    @Override
    public AnalysisType getWrapped() {
        return wrapped;
    }

    public boolean isInstantiated() {
        return wrapped.isInstantiated();
    }

    @Override
    public final String getName() {
        return wrapped.getName();
    }

    @Override
    public String toClassName() {
        return wrapped.toClassName();
    }

    @Override
    public String toJavaName() {
        return wrapped.toJavaName();
    }

    @Override
    public String toJavaName(boolean qualified) {
        return wrapped.toJavaName(qualified);
    }

    @Override
    public final JavaKind getJavaKind() {
        return kind;
    }

    /**
     * The kind of the field in memory (in contrast to {@link #getJavaKind()}, which is the kind of
     * the field on the Java type system level). For example {@link WordBase word types} have a
     * {@link #getJavaKind} of {@link JavaKind#Object}, but a primitive {@link #storageKind}.
     */
    @Override
    public final JavaKind getStorageKind() {
        return storageKind;
    }

    @Override
    public final ResolvedJavaType resolve(ResolvedJavaType accessingClass) {
        return this;
    }

    @Override
    public ResolvedJavaType lookupType(UnresolvedJavaType unresolvedJavaType, boolean resolve) {
        return universe.lookup(wrapped.lookupType(unresolvedJavaType, resolve));
    }

    @Override
    public final boolean hasFinalizer() {
        /* We just ignore finalizers. */
        return false;
    }

    @Override
    public final AssumptionResult<Boolean> hasFinalizableSubclass() {
        /* We just ignore finalizers. */
        return new AssumptionResult<>(false);
    }

    @Override
    public final boolean isInitialized() {
        /*
         * Note that we do not delegate to wrapped.isInitialized here: when a class initializer is
         * simulated at image build time, then AnalysisType.isInitialized() returns false but
         * DynamicHub.isInitialized returns true. We want to treat such classes as initialized
         * during AOT compilation.
         */
        return getHub().isInitialized();
    }

    @Override
    public void initialize() {
        wrapped.initialize();
    }

    @Override
    public final HostedArrayClass getArrayClass() {
        return arrayType;
    }

    @Override
    public boolean isHidden() {
        return wrapped.isHidden();
    }

    @Override
    public List<? extends HostedType> getPermittedSubclasses() {
        if (isPrimitive() || isArray()) {
            return null;
        }
        if (permittedSubclasses == PERMITTED_SUBCLASSES_UNINITIALIZED) {
            List<? extends AnalysisType> aPermittedSubclasses = wrapped.getPermittedSubclasses();
            permittedSubclasses = aPermittedSubclasses == null ? null : aPermittedSubclasses.stream().map(universe::lookup).collect(Collectors.toUnmodifiableList());
        }
        return permittedSubclasses;
    }

    public HostedType getArrayClass(int dimension) {
        HostedType result = this;
        for (int i = 0; i < dimension; i++) {
            result = result.arrayType;
            if (result == null) {
                return null;
            }
        }
        return result;
    }

    @Override
    public abstract HostedField[] getInstanceFields(boolean includeSuperclasses);

    @Override
    public ResolvedJavaField[] getStaticFields() {
        assert staticFields != null;
        return staticFields;
    }

    @Override
    public final HostedClass getSuperclass() {
        return superClass;
    }

    @Override
    public final HostedInterface[] getInterfaces() {
        return interfaces;
    }

    @Override
    public abstract HostedType getComponentType();

    public abstract HostedType getBaseType();

    public abstract int getArrayDimension();

    @Override
    public AssumptionResult<ResolvedJavaType> findLeafConcreteSubtype() {
        ResolvedJavaType result = getSingleImplementor();
        if (result == null) {
            return null;
        } else {
            return new AssumptionResult<>(result);
        }
    }

    @Override
    public HostedType getSingleImplementor() {
        VMError.guarantee(uniqueConcreteImplementation != UNINITIALIZED, "The uniqueConcreteImplementation field not initialized for %s", this);
        return (HostedType) uniqueConcreteImplementation;
    }

    @Override
    public final boolean isAssignableFrom(ResolvedJavaType other) {
        return wrapped.isAssignableFrom(((HostedType) other).wrapped);
    }

    @Override
    public final HostedType findLeastCommonAncestor(ResolvedJavaType otherType) {
        return universe.lookup(wrapped.findLeastCommonAncestor(((HostedType) otherType).wrapped));
    }

    @Override
    public ResolvedJavaMethod resolveConcreteMethod(ResolvedJavaMethod m, ResolvedJavaType callerType) {
        HostedMethod method = (HostedMethod) m;

        AnalysisMethod aResult = wrapped.resolveConcreteMethod(method.wrapped);
        HostedMethod hResult;
        if (aResult == null) {
            hResult = null;
        } else if (!aResult.isImplementationInvoked() && !isWordType()) {
            /*
             * Filter out methods that are not seen as invoked by the static analysis, e.g., because
             * the declaring type is not instantiated. Word types are an exception, because methods
             * of word types are never marked as invoked (they are always intrinsified).
             */
            hResult = null;
        } else {
            hResult = universe.lookup(aResult);
        }

        return hResult;
    }

    @Override
    public final int getModifiers() {
        return wrapped.getModifiers();
    }

    @Override
    public final boolean isInstance(JavaConstant obj) {
        return wrapped.isInstance(obj);
    }

    @Override
    public ResolvedJavaField findInstanceFieldWithOffset(long offset, JavaKind expectedKind) {
        return null;
    }

    @Override
    public String getSourceFileName() {
        return wrapped.getSourceFileName();
    }

    @Override
    public String toString() {
        return "HostedType<" + toJavaName(false) + " -> " + wrapped.toString() + ">";
    }

    @Override
    public boolean isLocal() {
        return wrapped.isLocal();
    }

    @Override
    public boolean isMember() {
        return wrapped.isLocal();
    }

    @Override
    public HostedType getEnclosingType() {
        return universe.lookup(wrapped.getEnclosingType());
    }

    @Override
    public HostedMethod getEnclosingMethod() {
        return universe.lookup(wrapped.getEnclosingMethod());
    }

    @Override
    public ResolvedJavaType[] getDeclaredTypes() {
        ResolvedJavaType[] declaredTypes = wrapped.getDeclaredTypes();
        for (int i = 0; i < declaredTypes.length; i++) {
            declaredTypes[i] = universe.lookup(declaredTypes[i]);
        }
        return declaredTypes;
    }

    @Override
    public ResolvedJavaMethod[] getDeclaredConstructors() {
        return getDeclaredConstructors(true);
    }

    @Override
    public List<? extends ResolvedJavaRecordComponent> getRecordComponents() {
        return wrapped.getRecordComponents();
    }

    @Override
    public HostedMethod[] getDeclaredConstructors(boolean forceLink) {
        VMError.guarantee(forceLink == false, "only use getDeclaredConstructors without forcing to link, because linking can throw LinkageError");
        return universe.lookup(wrapped.getDeclaredConstructors(forceLink));
    }

    @Override
    public ResolvedJavaMethod[] getDeclaredMethods() {
        return getDeclaredMethods(true);
    }

    @Override
    public HostedMethod[] getDeclaredMethods(boolean forceLink) {
        VMError.guarantee(forceLink == false, "only use getDeclaredMethods without forcing to link, because linking can throw LinkageError");
        return universe.lookup(wrapped.getDeclaredMethods(forceLink));
    }

    @Override
    public ResolvedJavaMethod getClassInitializer() {
        return universe.lookup(wrapped.getClassInitializer());
    }

    @Override
    public boolean isLinked() {
        /*
         * If the wrapped type is referencing some missing types verification may fail and the type
         * will not be linked.
         */
        return wrapped.isLinked();
    }

    @Override
    public void link() {
        wrapped.link();
    }

    @Override
    public boolean isRecord() {
        return wrapped.isRecord();
    }

    @Override
    public boolean hasDefaultMethods() {
        return wrapped.hasDefaultMethods();
    }

    @Override
    public boolean declaresDefaultMethods() {
        return wrapped.declaresDefaultMethods();
    }

    @Override
    public boolean isCloneableWithAllocation() {
        return wrapped.isCloneableWithAllocation();
    }

    @Override
    public ResolvedJavaType unwrapTowardsOriginalType() {
        return wrapped;
    }

    public Class<?> getJavaClass() {
        return OriginalClassProvider.getJavaClass(this);
    }

    @Override
    public AssumptionResult<ResolvedJavaMethod> findUniqueConcreteMethod(ResolvedJavaMethod m) {
        if (m.canBeStaticallyBound() || universe.hostVM().isClosedTypeWorld()) {
            return SharedType.super.findUniqueConcreteMethod(m);
        }
        /*
         * With an open type world analysis we cannot make assumptions for methods that cannot be
         * trivially statically bound.
         */
        return null;
    }

    @Override
    public boolean isInternalVMMethods() {
        return GuestAnnotationAccess.isAnnotationPresent(this, InternalVMMethod.class);
    }
}
