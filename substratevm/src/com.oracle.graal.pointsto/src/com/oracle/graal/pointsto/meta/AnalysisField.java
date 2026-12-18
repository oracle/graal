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
package com.oracle.graal.pointsto.meta;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

import com.oracle.graal.pointsto.infrastructure.WrappedJavaField;
import com.oracle.graal.pointsto.util.AnalysisError;
import com.oracle.graal.pointsto.util.AnalysisFuture;
import com.oracle.graal.pointsto.util.AtomicUtils;
import com.oracle.svm.shared.meta.GuaranteeFolded;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.GuestAnnotationAccess;
import com.oracle.svm.util.OriginalClassProvider;
import com.oracle.svm.util.OriginalFieldProvider;

import jdk.graal.compiler.debug.GraalError;
import jdk.vm.ci.code.BytecodePosition;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

public abstract class AnalysisField extends AnalysisElement implements WrappedJavaField, OriginalFieldProvider {

    static final AnalysisField[] EMPTY_ARRAY = new AnalysisField[0];

    private static final AtomicReferenceFieldUpdater<AnalysisField, Object> isAccessedUpdater = AtomicReferenceFieldUpdater
                    .newUpdater(AnalysisField.class, Object.class, "isAccessed");

    private static final AtomicReferenceFieldUpdater<AnalysisField, Object> isReadUpdater = AtomicReferenceFieldUpdater
                    .newUpdater(AnalysisField.class, Object.class, "isRead");

    private static final AtomicReferenceFieldUpdater<AnalysisField, Object> isWrittenUpdater = AtomicReferenceFieldUpdater
                    .newUpdater(AnalysisField.class, Object.class, "isWritten");

    private static final AtomicReferenceFieldUpdater<AnalysisField, Object> isFoldedUpdater = AtomicReferenceFieldUpdater
                    .newUpdater(AnalysisField.class, Object.class, "isFolded");

    private static final AtomicReferenceFieldUpdater<AnalysisField, Object> isUnsafeAccessedUpdater = AtomicReferenceFieldUpdater
                    .newUpdater(AnalysisField.class, Object.class, "isUnsafeAccessed");
    /**
     * Unique id assigned to each {@link AnalysisField}. This id is consistent across layers and can
     * be used to load or match a field in an extension layer.
     */
    private final int id;
    /** Marks a field loaded from a shared layer. */
    private final boolean isInSharedLayer;

    public final ResolvedJavaField wrapped;

    /** The reason flags contain a {@link BytecodePosition} or a reason object. */
    @SuppressWarnings("unused") private volatile Object isRead;
    @SuppressWarnings("unused") private volatile Object isAccessed;
    @SuppressWarnings("unused") private volatile Object isWritten;
    @SuppressWarnings("unused") private volatile Object isFolded;
    @SuppressWarnings("unused") private volatile Object isUnsafeAccessed;

    private ConcurrentMap<Object, Boolean> readBy;
    private ConcurrentMap<Object, Boolean> writtenBy;
    /**
     * Set when a write is registered that is not known to initialize a freshly constructed object:
     * a field store outside an instance initializer of the declaring class, or a write registered
     * without a bytecode position (JNI, unsafe access, image layers).
     */
    private volatile boolean writtenOutsideInitialization;

    /**
     * Field's position in the list of declaring type's fields, including inherited fields. The
     * position needs to be consistent across layers.
     */
    protected int position;

    protected final AnalysisType declaringClass;
    protected final AnalysisType fieldType;

    /**
     * Marks a field whose value is computed during image building, in general derived from other
     * values. The actual meaning of the field value is out of scope of the static analysis, but the
     * value is stored here to allow fast access.
     */
    protected Object fieldValueInterceptor;

    /**
     * When building layered images, for static fields we must keep track of what layer's static
     * fields array the field is assigned in. This also impacts when the underlying value can be
     * read and/or constant folded.
     */
    private final boolean isLayeredStaticField;

    @SuppressWarnings("this-escape")
    public AnalysisField(AnalysisUniverse universe, ResolvedJavaField wrappedField) {
        super(universe.hostVM.enableTrackAcrossLayers());
        assert !wrappedField.isInternal() : wrappedField;

        this.position = -1;

        ResolvedJavaField originalField = OriginalFieldProvider.getOriginalField(wrappedField);
        AnalysisError.guarantee(originalField == null || originalField instanceof BaseLayerField || GuestAccess.get().owns(originalField),
                        "Analysis field is not owned by the guest context: %s", wrappedField);
        this.wrapped = wrappedField;

        boolean trackAccessChain = universe.analysisPolicy().trackAccessChain();
        readBy = trackAccessChain ? new ConcurrentHashMap<>() : null;
        writtenBy = trackAccessChain ? new ConcurrentHashMap<>() : null;

        declaringClass = universe.lookup(wrappedField.getDeclaringClass());
        fieldType = getDeclaredType(universe, wrappedField);

        if (universe.hostVM().buildingExtensionLayer() && declaringClass.isInSharedLayer()) {
            int fid = universe.getImageLayerLoader().lookupHostedFieldInBaseLayer(this);
            if (fid != -1) {
                /*
                 * This id is the actual link between the corresponding field from the shared layer
                 * and this new field.
                 */
                id = fid;
                isInSharedLayer = true;
            } else {
                id = universe.computeNextFieldId();
                isInSharedLayer = false;
            }
        } else {
            id = universe.computeNextFieldId();
            isInSharedLayer = false;
        }
        isLayeredStaticField = isStatic() && universe.hostVM.buildingImageLayer();
    }

    @Override
    protected AnalysisUniverse getUniverse() {
        /* Access the universe via the declaring class to avoid storing it here. */
        return declaringClass.getUniverse();
    }

    private static AnalysisType getDeclaredType(AnalysisUniverse universe, ResolvedJavaField wrappedField) {
        ResolvedJavaType resolvedType;
        try {
            resolvedType = wrappedField.getType().resolve(OriginalClassProvider.getOriginalType(wrappedField.getDeclaringClass()));
        } catch (LinkageError e) {
            /*
             * Type resolution fails if the declared type is missing. Just erase the type by
             * returning the Object type.
             */
            return universe.objectType();
        }

        return universe.lookup(resolvedType);
    }

    @Override
    public ResolvedJavaField getWrapped() {
        return wrapped;
    }

    public int getId() {
        return id;
    }

    public boolean isInSharedLayer() {
        return isInSharedLayer;
    }

    public boolean installableInLayer() {
        if (isLayeredStaticField) {
            return getUniverse().hostVM.installableInLayer(this);
        } else {
            return true;
        }
    }

    public boolean preventConstantFolding() {
        if (isLayeredStaticField) {
            return getUniverse().hostVM.preventConstantFolding(this);
        } else {
            return false;
        }
    }

    @Override
    public int hashCode() {
        return id;
    }

    public JavaKind getStorageKind() {
        return fieldType.getStorageKind();

    }

    public void cleanupAfterAnalysis() {
        readBy = null;
        writtenBy = null;
    }

    /**
     * Registers that the field is read and written by means that are not visible as bytecode: the
     * image heap writer, the runtime, or a {@code Feature}. This keeps the field from being folded
     * but does not enable a write path at run time: writes outside bytecode stores are registered
     * through {@link #registerAsWritten} (JNI) or {@link #registerAsUnsafeAccessed} (Unsafe,
     * reflection, method and var handles), so this does not affect
     * {@link #isWrittenOnlyByInitialization()}.
     */
    public boolean registerAsAccessed(Object reason) {
        checkGuaranteeFolded();
        getDeclaringClass().registerAsReachable(this);

        assert isValidReason(reason) : "Registering a field as accessed needs to provide a valid reason.";
        return AtomicUtils.atomicSetAndRun(this, reason, isAccessedUpdater, () -> {
            onReachable(reason);
            getUniverse().onFieldAccessed(this);
            getUniverse().getHeapScanner().onFieldRead(this);
        });
    }

    /**
     * @param reason the reason why this field is read, non-null
     */
    public boolean registerAsRead(Object reason) {
        checkGuaranteeFolded();
        getDeclaringClass().registerAsReachable(this);

        assert isValidReason(reason) : "Registering a field as read needs to provide a valid reason.";
        if (readBy != null) {
            readBy.put(reason, Boolean.TRUE);
        }
        return AtomicUtils.atomicSetAndRun(this, reason, isReadUpdater, () -> {
            onReachable(reason);
            getUniverse().onFieldAccessed(this);
            getUniverse().getHeapScanner().onFieldRead(this);
        });
    }

    /**
     * Registers that the field is written.
     *
     * @param reason the reason why this field is written, non-null
     */
    public boolean registerAsWritten(Object reason) {
        return registerAsWritten(reason, isWrittenByOwnConstructor(reason));
    }

    /**
     * Registers a write that initializes a freshly allocated object before any other code can
     * observe it, such as the field values of a {@code CommitAllocationNode}. Unlike
     * {@link #registerAsWritten(Object)} this does not count as a write after construction,
     * regardless of the method the reason points to.
     *
     * @param reason the reason why this field is written, non-null
     */
    public boolean registerAsWrittenByInitialization(Object reason) {
        return registerAsWritten(reason, true);
    }

    private boolean registerAsWritten(Object reason, boolean initializingWrite) {
        checkGuaranteeFolded();
        getDeclaringClass().registerAsReachable(this);

        assert isValidReason(reason) : "Registering a field as written needs to provide a valid reason.";
        if (writtenBy != null) {
            writtenBy.put(reason, Boolean.TRUE);
        }
        if (!initializingWrite) {
            writtenOutsideInitialization = true;
        }
        return AtomicUtils.atomicSetAndRun(this, reason, isWrittenUpdater, () -> {
            onReachable(reason);
            if (Modifier.isVolatile(getModifiers()) || getStorageKind() == JavaKind.Object) {
                getUniverse().onFieldAccessed(this);
            }
        });
    }

    /**
     * Supplies conservative field summaries for roots, conservative unsafe writes, and hosted
     * values unavailable during analysis.
     * <p>
     * In points-to analysis, uses the effective field bound after dropping unchecked interface
     * constraints and permits null. Closed bounds supply all instantiated assignable types,
     * including types instantiated later during analysis. Open bounds require saturation, which may
     * lose bound and nullability precision. Finite reference coverage requires every possible value
     * type to be registered as instantiated; injection does not perform that registration. Tracked
     * primitive fields receive unconstrained values.
     * <p>
     * Also summarizes reference-array elements along the bound's declared dimensions, permitting
     * null independently of the array reference, including immediate array contents under an
     * effective Object bound. When array flow aliasing is disabled, concrete arrays admitted by generic
     * or covariant bounds require separate coverage (GR-80697). Injection does not change write permissions.
     * <p>
     * Reference values enter the initial flow. Propagation to an instance field's sink requires a
     * receiver-specific field flow created and connected by analyzing a field load or store, or by
     * heap scanning. A retained load creates these connections only when its receiver flow contains
     * an analyzed object. Once connected, both existing and future initial-flow values reach the
     * sink. Static reference fields share their initial and sink flows.
     */
    public void injectConservativeFieldValues() {
        /* By default, nothing to do. */
    }

    /**
     * Summarizes unavailable reference values using bounds and nullability guaranteed by the
     * producer. The bounds must cover all summarized non-null values and be assignable to the effective
     * field bound. They may supply stricter guarantees, including interface constraints that the
     * field declaration does not enforce.
     * <p>
     * Saturation, type registration, array element summaries, and propagation follow
     * {@link #injectConservativeFieldValues()}. {@code canBeNull} applies to field references;
     * reference-array elements remain nullable. An empty list contributes null when
     * {@code canBeNull} is true, and no values otherwise.
     */
    public abstract void injectConservativeFieldValues(List<AnalysisType> customBounds, boolean canBeNull);

    /**
     * Injects field values without summarizing array contents. Uses the effective bound, nullability,
     * and propagation rules of {@link #injectConservativeFieldValues()}. Use when array contents are
     * already covered by analyzed stores, heap scanning, or another summary.
     */
    public void injectFieldValueBound() {
        /* By default, nothing to do. */
    }

    public boolean isGuaranteeFolded() {
        return GuestAnnotationAccess.isAnnotationPresent(this, GuaranteeFolded.class);
    }

    public void checkGuaranteeFolded() {
        AnalysisError.guarantee(!isGuaranteeFolded(), "A field that is guaranteed to always be folded is seen as accessed: %s. ", this);
    }

    public void registerAsFolded(Object reason) {
        getDeclaringClass().registerAsReachable(this);

        assert isValidReason(reason) : "Registering a field as folded needs to provide a valid reason.";
        AtomicUtils.atomicSetAndRun(this, reason, isFoldedUpdater, () -> {
            assert getDeclaringClass().isReachable() : this;
            onReachable(reason);
        });
    }

    public boolean registerAsUnsafeAccessed(Object reason) {
        checkGuaranteeFolded();
        assert isValidReason(reason) : "Registering a field as unsafe accessed needs to provide a valid reason.";
        registerAsAccessed(reason);
        /*
         * A field can potentially be registered as unsafe accessed multiple times. This is
         * especially true for the Graal nodes because FieldsOffsetsFeature.registerFields iterates
         * over all the unsafe accessed fields of a node, including those in the super types.
         *
         * To avoid using a hash set to keep track of the accessed fields in the analysis type we
         * only register fields as unsafe accessed with their declaring type once.
         */

        return AtomicUtils.atomicSetAndRun(this, reason, isUnsafeAccessedUpdater, () -> {
            /*
             * The atomic updater ensures that the field is registered as unsafe accessed with its
             * declaring class only once. However, at the end of this call the registration might
             * still be in progress. The first thread that calls this methods enters the if and
             * starts the registration, the next threads return right away, while the registration
             * might still be in progress.
             */

            registerAsWritten(reason);

            if (!getUniverse().analysisPolicy().useConservativeUnsafeAccess()) {
                if (isStatic()) {
                    /* Register the static field as unsafe accessed with the analysis universe. */
                    getUniverse().registerUnsafeAccessedStaticField(this);
                } else {
                    /* Register the instance field as unsafe accessed on the declaring type. */
                    AnalysisType declaringType = getDeclaringClass();
                    declaringType.registerUnsafeAccessedField(this);
                }
            }
        });
    }

    public boolean isUnsafeAccessed() {
        return AtomicUtils.isSet(this, isUnsafeAccessedUpdater);
    }

    public Object getReadBy() {
        return isReadUpdater.get(this);
    }

    public Object getAccessedReason() {
        return isAccessed;
    }

    /**
     * Returns true if the field is reachable. Fields that are read or manually registered as
     * reachable are always reachable. For fields that are write-only, more cases need to be
     * considered:
     *
     * If a primitive field is never read, writes to it are useless as well and we can eliminate the
     * field. Unless the field is volatile, because the write is a memory barrier and therefore has
     * side effects.
     *
     * Object fields must be preserved even when they are never read, because the reachability of an
     * object is an observable side effect: Removing an object field could lead to a ReferenceQueue
     * processing the no-longer-stored value object. An example is the field DirectByteBuffer.att:
     * It is never read, but it ensures that native memory is not reclaimed when only a view to a
     * DirectByteBuffer remains reachable.
     */
    public boolean isAccessed() {
        return AtomicUtils.isSet(this, isAccessedUpdater) || AtomicUtils.isSet(this, isReadUpdater) ||
                        (AtomicUtils.isSet(this, isWrittenUpdater) && (Modifier.isVolatile(getModifiers()) || getStorageKind() == JavaKind.Object));
    }

    public boolean isRead() {
        return AtomicUtils.isSet(this, isAccessedUpdater) || AtomicUtils.isSet(this, isReadUpdater);
    }

    public Object getReadReason() {
        return isRead;
    }

    public boolean isWritten() {
        return AtomicUtils.isSet(this, isAccessedUpdater) || AtomicUtils.isSet(this, isWrittenUpdater);
    }

    /**
     * Whether every registered write to this field initializes a freshly constructed object: a
     * field store inside an instance initializer of the declaring class, or the field value of an
     * allocation materialized by escape analysis. The JVM verifier only permits bytecode stores to
     * {@code final} instance fields in such initializers; every other write path (Unsafe, core
     * reflection, JNI, method and var handles) registers a reason that is not attributed to
     * initialization. Reliable only once the analysis has finished and only for analyses that
     * register every bytecode field store.
     */
    public boolean isWrittenOnlyByInitialization() {
        return !writtenOutsideInitialization;
    }

    /**
     * A write is attributed to construction only when it is a bytecode-position reason inside an
     * instance initializer of this field's declaring class. Any other reason, including string
     * reasons from registration APIs and synthetic positions of methods a constructor was inlined
     * into, is conservatively treated as a write after construction.
     */
    private boolean isWrittenByOwnConstructor(Object reason) {
        if (reason instanceof BytecodePosition writePosition && writePosition.getMethod() != null) {
            ResolvedJavaMethod writer = writePosition.getMethod();
            return writer.isConstructor() && writer.getDeclaringClass().equals(getDeclaringClass());
        }
        return false;
    }

    public Object getWrittenReason() {
        return isWritten;
    }

    public boolean isFolded() {
        return AtomicUtils.isSet(this, isFoldedUpdater);
    }

    public Object getFoldedReason() {
        return isFolded;
    }

    @Override
    public boolean isReachable() {
        return AtomicUtils.isSet(this, isAccessedUpdater) || AtomicUtils.isSet(this, isReadUpdater) ||
                        AtomicUtils.isSet(this, isWrittenUpdater) || AtomicUtils.isSet(this, isFoldedUpdater);
    }

    @Override
    public void onReachable(Object reason) {
        registerAsTrackedAcrossLayers(reason);
        notifyReachabilityCallbacks(declaringClass.getUniverse(), new ArrayList<>());
    }

    @Override
    protected void onTrackedAcrossLayers(Object reason) {
        AnalysisError.guarantee(!getUniverse().sealed(), "Field %s was marked as tracked after the universe was sealed", this);
    }

    public Object getFieldValueInterceptor() {
        return fieldValueInterceptor;
    }

    public void setFieldValueInterceptor(Object fieldValueInterceptor) {
        this.fieldValueInterceptor = fieldValueInterceptor;
    }

    @Override
    public String getName() {
        return wrapped.getName();
    }

    public void setPosition(int newPosition) {
        AnalysisError.guarantee(position == -1 || newPosition == position, "Position already set for field %s, old position: %d, new position: %d", this, position, newPosition);
        this.position = newPosition;
    }

    public int getPosition() {
        AnalysisError.guarantee(position != -1, "Unknown position for field %s", this);
        return position;
    }

    @Override
    public AnalysisType getType() {
        return fieldType;
    }

    @Override
    public int getModifiers() {
        return wrapped.getModifiers();
    }

    @Override
    public int getOffset() {
        /*
         * The static analysis itself does not use field offsets. We could return the offset from
         * the hosting HotSpot VM, but it is safer to disallow the operation entirely. The offset
         * from the hosting VM can be accessed by explicitly calling `wrapped.getOffset()`.
         */
        throw GraalError.unimplementedOverride(); // ExcludeFromJacocoGeneratedReport
    }

    @Override
    public AnalysisType getDeclaringClass() {
        return declaringClass;
    }

    @Override
    public boolean isInternal() {
        return false;
    }

    @Override
    public boolean isSynthetic() {
        return wrapped.isSynthetic();
    }

    @Override
    public boolean isStatic() {
        return Modifier.isStatic(this.getModifiers());
    }

    @Override
    public String toString() {
        return "AnalysisField<" + format("%h.%n") + " -> " + wrapped.toString() + ", accessed: " + (isAccessed != null) +
                        ", read: " + (isRead != null) + ", written: " + (isWritten != null) + ", folded: " + isFolded() + ">";
    }

    @Override
    public ResolvedJavaField unwrapTowardsOriginalField() {
        return wrapped;
    }

    @Override
    public JavaConstant getConstantValue() {
        return getUniverse().lookup(getWrapped().getConstantValue());
    }

    /**
     * Ensure that all reachability handlers that were present at the time the declaring type was
     * marked as reachable are executed before accessing field values. This allows a field value
     * transformer to be installed reliably in a reachability handler.
     */
    public void beforeFieldValueAccess() {
        declaringClass.registerAsReachable(this);

        declaringClass.forAllSuperTypes(type -> {
            type.ensureOnTypeReachableTaskDone();

            List<AnalysisFuture<Void>> notifications = type.scheduledTypeReachableNotifications;
            if (notifications != null) {
                for (var notification : notifications) {
                    notification.ensureDone();
                }
                /*
                 * Now we know all the handlers have been executed, no checks are necessary anymore.
                 */
                type.scheduledTypeReachableNotifications = null;
            }
        });
    }
}
