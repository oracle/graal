/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.graal.pointsto.heap;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.graalvm.collections.EconomicMap;

import com.oracle.graal.pointsto.BigBang;
import com.oracle.graal.pointsto.ObjectScanner;
import com.oracle.graal.pointsto.ObjectScanner.ArrayScan;
import com.oracle.graal.pointsto.ObjectScanner.EmbeddedRootScan;
import com.oracle.graal.pointsto.ObjectScanner.FieldScan;
import com.oracle.graal.pointsto.ObjectScanner.OtherReason;
import com.oracle.graal.pointsto.ObjectScanner.ScanReason;
import com.oracle.graal.pointsto.ObjectScanningObserver;
import com.oracle.graal.pointsto.api.HostVM;
import com.oracle.graal.pointsto.api.ImageLayerLoader;
import com.oracle.graal.pointsto.constraints.UnsupportedFeatureException;
import com.oracle.graal.pointsto.constraints.UnsupportedPlatformException;
import com.oracle.graal.pointsto.heap.HeapSnapshotVerifier.ScanningObserver;
import com.oracle.graal.pointsto.heap.value.ValueSupplier;
import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.graal.pointsto.meta.AnalysisMetaAccess;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.graal.pointsto.meta.AnalysisUniverse;
import com.oracle.graal.pointsto.util.AnalysisError;
import com.oracle.graal.pointsto.util.AnalysisFuture;
import com.oracle.graal.pointsto.util.CompletionExecutor;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.GuestCollectionHelper;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.OriginalMethodProvider;

import jdk.graal.compiler.api.replacements.SnippetReflectionProvider;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.phases.util.Providers;
import jdk.vm.ci.code.BytecodePosition;
import jdk.vm.ci.meta.ConstantReflectionProvider;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Maintains shadow-heap snapshots and their semantic reachability. Creating or structurally
 * traversing an {@link ImageHeapConstant} does not make it reachable; speculative compiler and
 * cache entries may remain unreachable.
 * <p>
 * Every object retained by a final runtime-heap edge must pass through
 * {@link #markReachable(JavaConstant, ObjectScanner.ScanReason)}. The first transition validates
 * hosted objects, runs reachability callbacks, registers the object and its type, and recursively
 * scans its contents.
 * <p>
 * Field-value availability is polled. An unavailable field is skipped without notification and
 * must be revisited by a later scan, explicit rescan, or heap verification.
 * <p>
 * Scanning is triggered when:
 * <ul>
 * <li>a static final field is marked as accessed, or</li>s
 * <li>a method is parsed and embedded roots are discovered</li>
 * </ul>
 * <p>
 * When an instance field is marked as accessed the objects of its declaring type (and all the
 * subtypes) are re-scanned.
 */
public abstract class ImageHeapScanner {

    protected final BigBang bb;
    protected final ImageHeap imageHeap;
    protected final AnalysisMetaAccess metaAccess;
    protected final AnalysisUniverse universe;
    protected final HostVM hostVM;

    protected final SnippetReflectionProvider snippetReflection;
    protected final ConstantReflectionProvider constantReflection;
    protected final HostedValuesProvider hostedValuesProvider;
    protected final ConstantReflectionProvider hostedConstantReflection;
    protected final SnippetReflectionProvider hostedSnippetReflection;

    private final AnalysisType stringType;
    private final AnalysisType enumType;
    private final ResolvedJavaMethod hashCodeMethod;

    protected ObjectScanningObserver scanningObserver;

    private boolean sealed;

    /** Reserved for constants that are only known late, e.g., like interned strings array. */
    public static final ScanReason LATE_SCAN = new OtherReason("Constant scanned manually after sealing the heap.");

    /** Used when creating a constant for immutable-object registration. */
    public static final ScanReason IMMUTABLE_REGISTRATION = new OtherReason("Constant created for immutable-object registration.");

    public ImageHeapScanner(BigBang bb, ImageHeap heap, AnalysisMetaAccess aMetaAccess, SnippetReflectionProvider aSnippetReflection,
                    ConstantReflectionProvider aConstantReflection, ObjectScanningObserver aScanningObserver, HostedValuesProvider aHostedValuesProvider) {
        this.bb = bb;
        imageHeap = heap;
        metaAccess = aMetaAccess;
        universe = aMetaAccess.getUniverse();
        hostVM = aMetaAccess.getUniverse().hostVM();
        snippetReflection = aSnippetReflection;
        constantReflection = aConstantReflection;
        hostedValuesProvider = aHostedValuesProvider;
        scanningObserver = aScanningObserver;
        Providers providers = GuestAccess.get().getProviders();
        hostedConstantReflection = providers.getConstantReflection();
        hostedSnippetReflection = providers.getSnippetReflection();
        stringType = metaAccess.lookupJavaType(String.class);
        enumType = metaAccess.lookupJavaType(Enum.class);
        hashCodeMethod = OriginalMethodProvider.getOriginalMethod(JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess.lookupJavaType(Object.class), "hashCode"));
    }

    public ConstantReflectionProvider getConstantReflection() {
        return constantReflection;
    }

    public void seal() {
        this.sealed = true;
    }

    public void scanEmbeddedRoot(JavaConstant root, BytecodePosition position) {
        if (isNonNullObjectConstant(root)) {
            EmbeddedRootScan reason = new EmbeddedRootScan(position, root);
            ImageHeapConstant value = getOrCreateImageHeapConstant(root, reason);
            markReachable(value, reason);
        }
    }

    public void onFieldRead(AnalysisField field) {
        assert field.isRead() : field;
        /* Check if the value is available before accessing it. */
        if (field.isStatic()) {
            postTask(() -> onStaticFieldRead(field));
        } else {
            /* Trigger field scanning for the already processed objects. */
            postTask(() -> onInstanceFieldRead(field, field.getDeclaringClass()));
        }
    }

    private void onStaticFieldRead(AnalysisField field) {
        FieldScan reason = new FieldScan(field);
        if (!field.installableInLayer()) {
            /*
             * For non-installable static fields we do not scan the constant value, but instead
             * inject its type state in the field flow. This will be propagated to any corresponding
             * field loads.
             *
             * GR-52421: the field state needs to be serialized from the base layer analysis
             */
            field.injectConservativeFieldValues();
        } else if (isValueAvailable(field, null)) {
            JavaConstant fieldValue = readStaticFieldValue(field);
            if (fieldValue instanceof ImageHeapConstant imageHeapConstant && field.isFinal()) {
                AnalysisError.guarantee(imageHeapConstant.getOrigin() != null, "The origin of the constant %s should have been registered before", imageHeapConstant);
            }
            markReachable(fieldValue, reason);
            notifyAnalysis(field, null, fieldValue, reason);
        }
    }

    private void onInstanceFieldRead(AnalysisField field, AnalysisType type) {
        for (AnalysisType subtype : type.getSubTypes()) {
            for (ImageHeapConstant imageHeapConstant : imageHeap.getReachableObjects(subtype)) {
                FieldScan reason = new FieldScan(field, imageHeapConstant);
                if (imageHeapConstant instanceof ImageHeapRelocatableConstant) {
                    // This constant has no contents to be scanned.
                    continue;
                }
                ImageHeapInstance imageHeapInstance = (ImageHeapInstance) imageHeapConstant;
                updateInstanceField(field, imageHeapInstance, reason, null);
            }
            /* Subtypes include this type itself. */
            if (!subtype.equals(type)) {
                onInstanceFieldRead(field, subtype);
            }
        }
    }

    /**
     * Computes the class initialization status and the snapshot of all static fields. This is an
     * expensive operation and therefore done in an asynchronous task.
     */
    public TypeData computeTypeData(AnalysisType type) {
        GraalError.guarantee(type.isReachable(), "TypeData is only available for reachable types");

        /*
         * Snapshot all static fields. This reads the raw field value of all fields regardless of
         * reachability status. Executing a task creates a structural snapshot without marking an
         * object value reachable. The field value is processed when a field is marked as reachable,
         * in onFieldValueReachable().
         */
        ResolvedJavaField[] staticFields = type.getStaticFields();
        TypeData data = new TypeData(staticFields.length);
        for (ResolvedJavaField javaField : staticFields) {
            AnalysisField field = (AnalysisField) javaField;
            ValueSupplier<JavaConstant> rawFieldValue = readHostedFieldValue(field, null);
            data.setFieldTask(field, new AnalysisFuture<>(() -> {
                JavaConstant value = createFieldValue(field, rawFieldValue, new FieldScan(field));
                if (value instanceof ImageHeapConstant imageHeapConstant && field.isFinal()) {
                    imageHeapConstant.setOrigin(field);
                }
                data.setFieldValue(field, value);
                return value;
            }));
        }

        return data;
    }

    void markTypeReachable(AnalysisType type, ScanReason reason) {
        if (universe.sealed() && !type.isReachable()) {
            throw AnalysisError.typeNotFound(type);
        }
        type.registerAsReachable(reason);
    }

    void markTypeInstantiated(AnalysisType type, ScanReason reason) {
        if (universe.sealed() && !type.isInstantiated()) {
            throw AnalysisError.typeNotFound(type);
        }
        type.registerAsInstantiated(reason);
    }

    public JavaConstant getImageHeapConstant(JavaConstant constant) {
        if (isNonNullObjectConstant(constant)) {
            return (ImageHeapConstant) imageHeap.getSnapshot(constant);
        }
        return constant;
    }

    /**
     * Creates or retrieves a structural snapshot for {@code object} without marking it reachable.
     * Callers that retain it in the runtime heap must call
     * {@link #markReachable(JavaConstant, ScanReason)}.
     */
    public JavaConstant createImageHeapConstant(Object object, ScanReason reason) {
        /*
         * First, get the hosted constant representation and pre-process the object if necessary,
         * e.g., transform RelocatedPointer into RelocatableConstant and WordBase into Integer.
         */
        JavaConstant hostedConstant = hostedValuesProvider.forObject(object);
        /* Then create an {@link ImageHeapConstant} from a hosted constant. */
        return createImageHeapConstant(hostedConstant, reason);
    }

    /**
     * Create an {@link ImageHeapConstant} from a hosted constant, if that constant represents an
     * object, otherwise return the input content. This does not mark the snapshot reachable.
     */
    public JavaConstant createImageHeapConstant(JavaConstant constant, ScanReason reason) {
        if (isNonNullObjectConstant(constant)) {
            return getOrCreateImageHeapConstant(constant, reason);
        }
        return constant;
    }

    public ImageHeapConstant toImageHeapObject(JavaConstant constant, ScanReason reason) {
        assert constant != null && isNonNullObjectConstant(constant) : constant;
        return markReachable(getOrCreateImageHeapConstant(constant, reason), reason, null);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    protected ImageHeapConstant getOrCreateImageHeapConstant(JavaConstant javaConstant, ScanReason reason) {
        ScanReason nonNullReason = Objects.requireNonNull(reason);
        Object existingTask = imageHeap.getSnapshot(javaConstant);
        if (existingTask == null) {
            ImageLayerLoader imageLayerLoader = universe.getImageLayerLoader();
            if (hostVM.buildingExtensionLayer() && imageLayerLoader.hasValueForConstant(javaConstant)) {
                ImageHeapConstant value = imageLayerLoader.getValueForConstant(javaConstant);
                ensureFieldPositionsComputed(value, nonNullReason);
                AnalysisError.guarantee(value.getHostedObject().equals(javaConstant));
                /*
                 * The layer loader already provides the canonical constant. Publish it directly:
                 * a future would expose an unfinished task to concurrent heap verification even
                 * though the value is already available.
                 */
                imageHeap.setValue(javaConstant, value);
                return value;
            }
            checkSealed(reason, "Trying to create a new ImageHeapConstant for %s after the ImageHeapScanner is sealed.", javaConstant);
            AnalysisFuture<ImageHeapConstant> newTask = new AnalysisFuture<>(() -> {
                ImageHeapConstant imageHeapConstant = createImageHeapObject(javaConstant, nonNullReason);
                /* When the image heap object is created replace the future in the map. */
                imageHeap.setValue(javaConstant, imageHeapConstant);
                return imageHeapConstant;
            });
            existingTask = imageHeap.setTask(javaConstant, newTask);
            if (existingTask == null) {
                return newTask.ensureDone();
            }
        }
        return existingTask instanceof ImageHeapConstant ? (ImageHeapConstant) existingTask : ((AnalysisFuture<ImageHeapConstant>) existingTask).ensureDone();
    }

    private void ensureFieldPositionsComputed(ImageHeapConstant baseLayerConstant, ScanReason reason) {
        AnalysisType objectType = baseLayerConstant.getType();
        markTypeReachable(objectType, reason);
        objectType.getStaticFields();
        objectType.getInstanceFields(true);
    }

    private void checkSealed(ScanReason reason, String format, Object... args) {
        if (sealed && reason != LATE_SCAN) {
            throw AnalysisError.sealedHeapError(HeapSnapshotVerifier.formatReason(bb, reason, format, args));
        }
    }

    /**
     * Create the ImageHeapConstant object wrapper, capture the hosted state of fields and arrays,
     * and install a future that can process them.
     */
    protected ImageHeapConstant createImageHeapObject(JavaConstant constant, ScanReason reason) {
        assert constant.getJavaKind() == JavaKind.Object && !constant.isNull() : constant;

        Optional<JavaConstant> replaced = maybeReplace(constant, reason);
        if (replaced.isPresent()) {
            /*
             * This ensures that we have a unique ImageHeapObject for the original and replaced
             * object. As a side effect, this runs all object transformer again on the replaced
             * constant.
             */
            return getOrCreateImageHeapConstant(replaced.get(), reason);
        }

        /*
         * Access the constant type after the replacement. Some constants may have types that should
         * not be reachable at run time and thus are replaced.
         */
        AnalysisType type;
        try {
            type = universe.lookup(GuestAccess.get().getProviders().getMetaAccess().lookupJavaType(constant));
        } catch (UnsupportedPlatformException ex) {
            StringBuilder backtrace = new StringBuilder();
            ObjectScanner.buildObjectBacktrace(bb, reason, backtrace);
            UnsupportedPlatformException diagnosticException = new UnsupportedPlatformException(ex.getMessage() + System.lineSeparator() + backtrace);
            diagnosticException.initCause(ex);
            throw diagnosticException;
        }

        if (type.isArray()) {
            Integer length = hostedValuesProvider.readArrayLength(constant);
            if (type.getComponentType().isPrimitive()) {
                return new ImageHeapPrimitiveArray(type, constant, constant, length);
            } else {
                return createImageHeapObjectArray(constant, type, length, reason);
            }
        } else {
            return createImageHeapInstance(constant, type, reason);
        }
    }

    private ImageHeapArray createImageHeapObjectArray(JavaConstant constant, AnalysisType type, int length, ScanReason reason) {
        ImageHeapObjectArray array = new ImageHeapObjectArray(type, constant, length);
        /* Read hosted array element values only when the array is initialized. */
        array.constantData.hostedValuesReader = new AnalysisFuture<>(() -> {
            checkSealed(reason, "Trying to materialize an ImageHeapObjectArray for %s after the ImageHeapScanner is sealed.", constant);
            markTypeReachable(type, reason);
            ScanReason arrayReason = new ArrayScan(type, array, reason);
            Object[] elementValues = ImageHeapObjectArray.createElementValues(length);
            for (int idx = 0; idx < length; idx++) {
                final JavaConstant rawElementValue = hostedValuesProvider.readArrayElement(constant, idx);
                int finalIdx = idx;
                elementValues[idx] = new AnalysisFuture<>(() -> {
                    JavaConstant arrayElement = createImageHeapConstant(rawElementValue, arrayReason);
                    array.setElement(finalIdx, arrayElement);
                    return arrayElement;
                });
            }
            array.setElementValues(elementValues);
        });
        return array;
    }

    public void registerBaseLayerValue(ImageHeapConstant constant, Object reason) {
        if (constant instanceof ImageHeapRelocatableConstant) {
            // relocatable constants have no backing hosted object
            return;
        }
        JavaConstant hostedValue = constant.getHostedObject();
        AnalysisError.guarantee(hostedValue.isNonNull(), "A relinked constant cannot have a NULL_CONSTANT hosted value.");
        Object existingSnapshot = imageHeap.getSnapshot(hostedValue);
        if (existingSnapshot != null) {
            AnalysisError.guarantee(existingSnapshot.equals(constant) || existingSnapshot instanceof AnalysisFuture<?> task && task.ensureDone().equals(constant),
                            "Found unexpected snapshot value for base layer value.%nExisting value: %s.%nNew value: %s.%nHosted value: %s.%nReason: %s.",
                            existingSnapshot, constant, hostedValue, reason);
        } else {
            imageHeap.setValue(hostedValue, constant);
        }
    }

    private ImageHeapInstance createImageHeapInstance(JavaConstant constant, AnalysisType type, ScanReason reason) {
        ImageHeapInstance instance = new ImageHeapInstance(type, constant);
        /* Read hosted field values only when the receiver is initialized. */
        instance.constantData.hostedValuesReader = new AnalysisFuture<>(() -> {
            checkSealed(reason, "Trying to materialize an ImageHeapInstance for %s after the ImageHeapScanner is sealed.", constant);
            /* If this is a Class constant register the corresponding type as reachable. */
            AnalysisType typeFromClassConstant = (AnalysisType) constantReflection.asJavaType(instance);
            if (typeFromClassConstant != null) {
                markTypeReachable(typeFromClassConstant, reason);
            }
            /* We are about to query the type's fields, the type must be marked as reachable. */
            markTypeReachable(type, reason);
            ResolvedJavaField[] instanceFields = type.getInstanceFields(true);
            Object[] hostedFieldValues = ImageHeapInstance.createFieldValues(instanceFields.length);
            for (ResolvedJavaField javaField : instanceFields) {
                AnalysisField field = (AnalysisField) javaField;
                ValueSupplier<JavaConstant> rawFieldValue;
                if (!type.isInitialized()) {
                    /*
                     * We cannot read the hosted value of an object whose type is initialized at run
                     * time. If the object is marked as reachable later on, it will be reported as
                     * an unsupported feature. But we must not fail here earlier with an internal
                     * error.
                     */
                    rawFieldValue = ValueSupplier.lazyValue(() -> null, () -> false);
                } else {
                    try {
                        rawFieldValue = readHostedFieldValue(field, constant);
                    } catch (InternalError | TypeNotPresentException | LinkageError e) {
                        /* Ignore missing type errors. */
                        continue;
                    }
                }
                hostedFieldValues[field.getPosition()] = new AnalysisFuture<>(() -> {
                    ScanReason fieldReason = new FieldScan(field, instance, reason);
                    JavaConstant value = createFieldValue(field, instance, rawFieldValue, fieldReason);
                    instance.setFieldValue(field, value);
                    return value;
                });
            }
            instance.setFieldValues(hostedFieldValues);
        });
        return instance;
    }

    /**
     * Applies registered object replacers to a scanned constant before it is added to the image
     * heap.
     */
    private Optional<JavaConstant> maybeReplace(JavaConstant constant, ScanReason reason) {
        maybeForceHashCodeComputation(constant);

        /* Run all registered object replacers. */
        if (constant.getJavaKind() == JavaKind.Object) {
            try {
                JavaConstant replaced = universe.replaceConstantWithAllReplacers(constant);
                if (!replaced.equals(constant)) {
                    return Optional.of(replaced);
                }
            } catch (UnsupportedFeatureException e) {
                /* Enhance the unsupported feature message with the object trace and rethrow. */
                StringBuilder backtrace = new StringBuilder();
                ObjectScanner.buildObjectBacktrace(bb, reason, backtrace);
                throw new UnsupportedFeatureException(e.getMessage() + System.lineSeparator() + backtrace, e);
            }

        }
        return Optional.empty();
    }

    public void maybeForceHashCodeComputation(JavaConstant constant) {
        JavaConstant unwrapped = Objects.requireNonNull(constant, "The constant passed into maybeForceHashCodeComputation should never be null.");
        if (constant instanceof ImageHeapConstant imageHeapConstant) {
            unwrapped = Objects.requireNonNull(imageHeapConstant.getHostedObject(),
                            () -> "ImageHeapConstant passed into maybeForceHashCodeComputation should always have an associated hosted object: " + imageHeapConstant);
        }
        var type = metaAccess.getWrapped().lookupJavaType(unwrapped);
        if (type == null) {
            return;
        }
        if (stringType.isAssignableFrom(type)) {
            forceHashCodeComputation(unwrapped);
        } else if (enumType.isAssignableFrom(type)) {
            /*
             * Starting with JDK 21, Enum caches the identity hash code in a separate hash field. We
             * want to allow Enum values to be manually marked as immutable objects, so we eagerly
             * initialize the hash field. This is safe because Enum.hashCode() is a final method,
             * i.e., cannot be overwritten by the user.
             */
            forceHashCodeComputation(unwrapped);
        }
    }

    /**
     * For immutable Strings and other objects in the native image heap, force eager computation of
     * the hash field.
     */
    private void forceHashCodeComputation(JavaConstant constant) {
        GuestAccess.get().invoke(hashCodeMethod, constant);
    }

    JavaConstant onFieldValueReachable(AnalysisField field, JavaConstant fieldValue, ScanReason reason, Consumer<ScanReason> onAnalysisModified) {
        return onFieldValueReachable(field, null, ValueSupplier.eagerValue(fieldValue), reason, onAnalysisModified);
    }

    JavaConstant onFieldValueReachable(AnalysisField field, ImageHeapInstance receiver, JavaConstant fieldValue, ScanReason reason, Consumer<ScanReason> onAnalysisModified) {
        return onFieldValueReachable(field, receiver, ValueSupplier.eagerValue(fieldValue), reason, onAnalysisModified);
    }

    /** Snapshots a field value, marks it reachable, and reports the field edge to analysis. */
    JavaConstant onFieldValueReachable(AnalysisField field, ImageHeapInstance receiver, ValueSupplier<JavaConstant> rawValue, ScanReason reason, Consumer<ScanReason> onAnalysisModified) {
        // Static field can be read for constant folding before being marked as reachable.
        AnalysisError.guarantee(field.isStatic() || field.isReachable(), "Field value is only reachable when field is reachable: %s", field);
        JavaConstant fieldValue = createFieldValue(field, receiver, rawValue, reason);
        markReachable(fieldValue, reason, onAnalysisModified);
        notifyAnalysis(field, receiver, fieldValue, reason, onAnalysisModified);
        return fieldValue;
    }

    protected JavaConstant createFieldValue(AnalysisField field, ValueSupplier<JavaConstant> rawValue, ScanReason reason) {
        return createFieldValue(field, null, rawValue, reason);
    }

    /**
     * Materializes a field-value snapshot without marking it reachable or notifying analysis.
     */
    @SuppressWarnings("unused")
    protected JavaConstant createFieldValue(AnalysisField field, ImageHeapInstance receiver, ValueSupplier<JavaConstant> rawValue, ScanReason reason) {
        /*
         * Check if the field value is available. If not, trying to access it is an error. This
         * forces the callers to only trigger the execution of the future task when the value is
         * ready to be materialized.
         */
        AnalysisError.guarantee(rawValue.isAvailable(), "Value not yet available for %s", field);
        return createImageHeapConstant(rawValue.get(), reason);
    }

    private void notifyAnalysis(AnalysisField field, ImageHeapInstance receiver, JavaConstant fieldValue, ScanReason reason) {
        notifyAnalysis(field, receiver, fieldValue, reason, null);
    }

    private void notifyAnalysis(AnalysisField field, ImageHeapInstance receiver, JavaConstant fieldValue, ScanReason reason, Consumer<ScanReason> onAnalysisModified) {
        if (scanningObserver != null) {
            /* Notify the points-to analysis of the scan. */
            boolean analysisModified = doNotifyAnalysis(field, receiver, fieldValue, reason);
            if (analysisModified && onAnalysisModified != null) {
                onAnalysisModified.accept(reason);
            }
        }
    }

    private boolean doNotifyAnalysis(AnalysisField field, JavaConstant receiver, JavaConstant fieldValue, ScanReason reason) {
        boolean analysisModified = false;
        if (fieldValue.getJavaKind() == JavaKind.Object && hostVM.isRelocatedPointer(fieldValue)) {
            analysisModified = scanningObserver.forRelocatedPointerFieldValue(receiver, field, fieldValue, reason);
        } else if (fieldValue.isNull()) {
            analysisModified = scanningObserver.forNullFieldValue(receiver, field, reason);
        } else if (fieldValue.getJavaKind() == JavaKind.Object) {
            analysisModified = scanningObserver.forNonNullFieldValue(receiver, field, fieldValue, reason);
        } else if (bb.trackPrimitiveValues() && fieldValue.getJavaKind().isNumericInteger()) {
            analysisModified = scanningObserver.forPrimitiveFieldValue(receiver, field, fieldValue, reason);
        }
        return analysisModified;
    }

    protected JavaConstant onArrayElementReachable(ImageHeapArray array, AnalysisType arrayType, JavaConstant rawElementValue, int elementIndex, ScanReason reason,
                    Consumer<ScanReason> onAnalysisModified) {
        JavaConstant elementValue = createImageHeapConstant(rawElementValue, reason);
        markReachable(elementValue, reason, onAnalysisModified);
        notifyAnalysis(array, arrayType, elementIndex, reason, onAnalysisModified, elementValue);
        return elementValue;
    }

    private void notifyAnalysis(ImageHeapArray array, AnalysisType arrayType, int elementIndex, ScanReason reason, Consumer<ScanReason> onAnalysisModified, JavaConstant elementValue) {
        if (scanningObserver != null && arrayType.getComponentType().getJavaKind() == JavaKind.Object) {
            if (elementValue.getJavaKind() != JavaKind.Object) {
                /*
                 * WordBase values (except RelocatedPointer) are transformed to their raw Int value,
                 * however an array of such values will still have an Object type.
                 */
                return;
            }
            /* Notify the points-to analysis of the scan. */
            boolean analysisModified = notifyAnalysis(array, arrayType, elementValue, elementIndex, reason);
            if (analysisModified && onAnalysisModified != null) {
                onAnalysisModified.accept(reason);
            }
        }
    }

    private boolean isNonNullObjectConstant(JavaConstant constant) {
        return constant.getJavaKind() == JavaKind.Object && constant.isNonNull() && !universe.hostVM().isRelocatedPointer(constant);
    }

    private boolean notifyAnalysis(JavaConstant array, AnalysisType arrayType, JavaConstant elementValue, int elementIndex, ScanReason reason) {
        boolean analysisModified;
        if (elementValue.isNull()) {
            analysisModified = scanningObserver.forNullArrayElement(array, arrayType, elementIndex, reason);
        } else {
            if (universe.hostVM().isRelocatedPointer(elementValue)) {
                return false;
            }
            AnalysisType elementType = metaAccess.lookupJavaType(elementValue);
            analysisModified = scanningObserver.forNonNullArrayElement(array, arrayType, elementValue, elementType, elementIndex, reason);
        }
        return analysisModified;
    }

    /**
     * Marks an object constant reachable. The first transition retains {@code reason} and schedules
     * validation, callbacks, type registration, and recursive scanning.
     */
    public JavaConstant markReachable(JavaConstant constant, ScanReason reason) {
        return markReachable(constant, reason, null);
    }

    private JavaConstant markReachable(JavaConstant constant, ScanReason reason, Consumer<ScanReason> onAnalysisModified) {
        if (isNonNullObjectConstant(constant)) {
            return markReachable((ImageHeapConstant) constant, reason, onAnalysisModified);
        }
        return constant;
    }

    private ImageHeapConstant markReachable(ImageHeapConstant imageHeapConstant, ScanReason reason, Consumer<ScanReason> onAnalysisModified) {
        if (imageHeapConstant.markReachable(reason)) {
            /* Follow all the array elements and reachable field values asynchronously. */
            maybeRunInExecutor(unused -> onObjectReachable(imageHeapConstant, reason, onAnalysisModified));
        }
        return imageHeapConstant;
    }

    /**
     * Validates a newly reachable hosted object, triggers any reachability callbacks, and then
     * scans the object's contents into the image heap.
     */
    protected void onObjectReachable(ImageHeapConstant imageHeapConstant, ScanReason reason, Consumer<ScanReason> onAnalysisModified) {

        AnalysisType objectType = imageHeapConstant.getType();
        if (imageHeapConstant.isBackedByHostedObject()) {
            /* Simulated constants don't have a backing object and don't need to be processed. */
            try {
                /*
                 * Before adding the object to ImageHeap.reachableObjects, where it could be read by
                 * other threads, run validation checks, e.g., verify that the object's type can be
                 * initialized at build time.
                 */
                hostVM.validateReachableObject(bb, imageHeapConstant);
                if (objectType.hasReachabilityCallbacks()) {
                    /*
                     * Reachability hooks can reject objects based on additional conditions, e.g., a
                     * started Thread should never be added to the image heap, but the structure of
                     * the object is valid, as ensured by the validation above.
                     */
                    objectType.notifyObjectReachable(imageHeapConstant.getHostedObject(), reason);
                }
            } catch (UnsupportedFeatureException e) {
                /* Enhance the unsupported feature message with the object trace and rethrow. */
                StringBuilder backtrace = new StringBuilder();
                ObjectScanner.buildObjectBacktrace(bb, reason, backtrace);
                throw new UnsupportedFeatureException(e.getMessage() + System.lineSeparator() + backtrace, e);
            }
        }

        imageHeap.addReachableObject(objectType, imageHeapConstant);

        markTypeInstantiated(objectType, reason);
        if (imageHeapConstant instanceof ImageHeapObjectArray imageHeapArray) {
            AnalysisType arrayType = imageHeapArray.getType();
            for (int idx = 0; idx < imageHeapArray.getLength(); idx++) {
                JavaConstant elementValue = imageHeapArray.readElementValue(idx);
                ArrayScan arrayScanReason = new ArrayScan(arrayType, imageHeapArray, reason, idx);
                markReachable(elementValue, arrayScanReason, onAnalysisModified);
                notifyAnalysis(imageHeapArray, arrayType, idx, arrayScanReason, onAnalysisModified, elementValue);
            }
        } else if (imageHeapConstant instanceof ImageHeapInstance imageHeapInstance) {
            for (ResolvedJavaField javaField : objectType.getInstanceFields(true)) {
                AnalysisField field = (AnalysisField) javaField;
                if (field.isRead()) {
                    updateInstanceField(field, imageHeapInstance, new FieldScan(field, imageHeapInstance, reason), onAnalysisModified);
                }
            }
        } else if (imageHeapConstant instanceof ImageHeapRelocatableConstant) {
            /*
             * Currently we expect any type registration needed for ImageHeapRelocatableConstants to
             * be manually implemented by the user.
             */
        }
    }

    private void updateInstanceField(AnalysisField field, ImageHeapInstance imageHeapInstance, ScanReason reason, Consumer<ScanReason> onAnalysisModified) {
        if (isValueAvailable(field, imageHeapInstance)) {
            JavaConstant fieldValue = imageHeapInstance.readFieldValue(field);
            markReachable(fieldValue, reason, onAnalysisModified);
            notifyAnalysis(field, imageHeapInstance, fieldValue, reason, onAnalysisModified);
        }
    }

    /**
     * Polls whether the field value may be read. Returning {@code false} does not schedule a retry.
     */
    // GR-79995: Replace polling with explicit availability-transition notifications.
    @SuppressWarnings("unused")
    public boolean isValueAvailable(AnalysisField field, JavaConstant receiver) {
        return true;
    }

    protected String formatReason(String message, ScanReason reason) {
        return message + ' ' + reason;
    }

    /**
     * Redirect static fields reading. The implementors can overwrite this and provide additional
     * sources for static fields values.
     */
    public JavaConstant readStaticFieldValue(AnalysisField field) {
        return field.getDeclaringClass().getOrComputeData().readFieldValue(field);
    }

    protected ValueSupplier<JavaConstant> readHostedFieldValue(AnalysisField field, JavaConstant receiver) {
        return hostedValuesProvider.readFieldValue(field, receiver);
    }

    /**
     * Trigger rescanning of a root field. If the value was not scanned before it will first be
     * scanned and added to the shadow heap, then it will be linked to the field. If the value is
     * already in the shadow heap it will not be rescanned, i.e., its fields will not be followed,
     * with an exception: if the value is a supported guest collection type then its elements will
     * be rescanned too.
     * <p>
     * The provided {@link ResolvedJavaField} must be the original field owned by
     * {@link GuestAccess}, not an analysis wrapper. Use
     * {@code OriginalFieldProvider.getOriginalField()} when adapting a field from another layer.
     */
    public void rescanRoot(ResolvedJavaField field, ScanReason rescanReason) {
        maybeRunInExecutor(unused -> {
            AnalysisType type = universe.lookup(field.getDeclaringClass());
            if (type.isReachable()) {
                rescanRootImpl(lookupAnalysisField(field), rescanReason);
            }
        });
    }

    private void rescanRootImpl(AnalysisField field, ScanReason rescanReason) {
        JavaConstant fieldValue = readHostedFieldValue(field, null).get();
        TypeData typeData = field.getDeclaringClass().getOrComputeData();
        AnalysisFuture<JavaConstant> fieldTask = patchStaticField(typeData, field, fieldValue, rescanReason, null);
        if (field.isRead() || field.isFolded()) {
            rescanCollectionElements(fieldTask.ensureDone(), new FieldScan(field, null, rescanReason));
        }
    }

    /**
     * Trigger rescanning of an instance field. If the receiver value or field value were not
     * scanned before they will first be scanned and added to the shadow heap, then the value will
     * be linked to the field. If the value is already in the shadow heap and reachable it will not
     * be rescanned, i.e., its fields will not be followed. An equal but unreachable
     * {@link ImageHeapConstant} is processed through the normal field-reachability path. If the
     * value is a supported guest collection type then its elements will be rescanned too.
     * <p>
     * The provided {@link ResolvedJavaField} must be the original field owned by
     * {@link GuestAccess}, not an analysis wrapper. Use
     * {@code OriginalFieldProvider.getOriginalField()} when adapting a field from another layer.
     */
    public void rescanField(Object receiver, ResolvedJavaField field, ScanReason reason) {
        rescanField(field, () -> asConstant(receiver), reason);
    }

    protected void rescanFieldConstant(JavaConstant receiver, ResolvedJavaField field, ScanReason reason) {
        rescanField(field, () -> receiver, reason);
    }

    private void rescanField(ResolvedJavaField field, Supplier<JavaConstant> receiverSupplier, ScanReason reason) {
        maybeRunInExecutor(unused -> {
            AnalysisField analysisField = lookupAnalysisField(field);
            AnalysisType type = analysisField.getType();
            if (type.isReachable()) {
                assert !analysisField.isStatic() : analysisField;
                if (!analysisField.isReachable()) {
                    return;
                }
                JavaConstant receiverConstant = receiverSupplier.get();
                Optional<JavaConstant> replaced = maybeReplace(receiverConstant, reason);
                if (replaced.isPresent()) {
                    if (replaced.get().isNull()) {
                        /* There was some problem during replacement, bailout. */
                        return;
                    }
                    receiverConstant = replaced.get();
                }
                JavaConstant fieldValue = readHostedFieldValue(analysisField, receiverConstant).get();
                if (fieldValue != null) {
                    ImageHeapInstance receiverObject = (ImageHeapInstance) toImageHeapObject(receiverConstant, reason);
                    JavaConstant fieldSnapshot = receiverObject.readFieldValue(analysisField);
                    JavaConstant unwrappedSnapshot = ScanningObserver.maybeUnwrapSnapshot(fieldSnapshot, fieldValue instanceof ImageHeapConstant);

                    if (fieldSnapshot instanceof ImageHeapConstant ihc && ihc.isInSharedLayer() && ihc.getHostedObject() == null) {
                        /*
                         * We cannot verify a base layer constant which doesn't have a backing
                         * hosted object. Since the hosted object is missing the constant would be
                         * replaced with the new hosted object reachable from the field, which would
                         * be wrong.
                         */
                        return;
                    }

                    boolean constantEqual = Objects.equals(unwrappedSnapshot, fieldValue);
                    if (constantEqual) {
                        ScanningObserver.patchPrimitiveArrayValue(bb, fieldSnapshot, fieldValue);
                    }
                    boolean unreachableHeapConstant = fieldSnapshot instanceof ImageHeapConstant imageHeapConstant && !imageHeapConstant.isReachable();
                    if (!constantEqual || unreachableHeapConstant) {
                        AnalysisFuture<JavaConstant> fieldTask = patchInstanceField(receiverObject, analysisField, fieldValue, reason, null);
                        if (analysisField.isRead() || analysisField.isFolded()) {
                            JavaConstant constant = fieldTask.ensureDone();
                            ensureReaderInstalled(constant);
                            rescanCollectionElements(constant, reason);
                        }
                    }
                }
            }
        });
    }

    private AnalysisField lookupAnalysisField(ResolvedJavaField field) {
        AnalysisError.guarantee(GuestAccess.get().owns(field),
                        "The ResolvedJavaField %s must be the original field. Use OriginalFieldProvider.getOriginalField() to retrieve it.", field);
        return universe.lookup(field);
    }

    /**
     * For image heap constants created during verification, i.e., either correct values set lazily
     * but for which the {@link ImageHeapConstant} was not yet created or values created by patching
     * a wrong snapshot, we need to manually ensure that the readers are installed since the
     * verification will continue expanding them.
     */
    void ensureReaderInstalled(JavaConstant constant) {
        if (isNonNullObjectConstant(constant)) {
            ((ImageHeapConstant) constant).ensureReaderInstalled();
        }
    }

    protected AnalysisFuture<JavaConstant> patchStaticField(TypeData typeData, AnalysisField field, JavaConstant fieldValue, ScanReason reason, Consumer<ScanReason> onAnalysisModified) {
        AnalysisFuture<JavaConstant> task = new AnalysisFuture<>(() -> {
            JavaConstant value = onFieldValueReachable(field, fieldValue, reason, onAnalysisModified);
            if (value instanceof ImageHeapConstant imageHeapConstant && field.isFinal()) {
                imageHeapConstant.setOrigin(field);
            }
            typeData.setFieldValue(field, value);
            return value;
        });
        typeData.setFieldTask(field, task);
        return task;
    }

    protected AnalysisFuture<JavaConstant> patchInstanceField(ImageHeapInstance receiverObject, AnalysisField field, JavaConstant fieldValue, ScanReason reason,
                    Consumer<ScanReason> onAnalysisModified) {
        AnalysisFuture<JavaConstant> task = new AnalysisFuture<>(() -> {
            JavaConstant value = onFieldValueReachable(field, receiverObject, fieldValue, reason, onAnalysisModified);
            receiverObject.setFieldValue(field, value);
            return value;
        });
        receiverObject.setFieldTask(field, task);
        return task;
    }

    protected AnalysisFuture<JavaConstant> patchArrayElement(ImageHeapObjectArray arrayObject, int index, JavaConstant elementValue, ScanReason reason,
                    Consumer<ScanReason> onAnalysisModified) {
        AnalysisFuture<JavaConstant> task = new AnalysisFuture<>(() -> {
            JavaConstant value = onArrayElementReachable(arrayObject, arrayObject.getType(), elementValue, index, reason, onAnalysisModified);
            arrayObject.setElement(index, value);
            return value;
        });
        arrayObject.setElementTask(index, task);
        return task;
    }

    /**
     * Returns true if the provided {@code constant} has an {@link ImageHeapConstant}
     * representation, meaning it is a candidate to be installed in the image heap.
     */
    public boolean hasImageHeapConstant(JavaConstant constant) {
        return imageHeap.getSnapshot(Objects.requireNonNull(constant)) instanceof ImageHeapConstant;
    }

    /**
     * Returns true if the object represented by {@code constant} was seen as reachable by the
     * static analysis.
     */
    public boolean isObjectReachable(JavaConstant constant) {
        return checkConstant(Objects.requireNonNull(constant), ImageHeapConstant::isReachable);
    }

    /**
     * Returns whether the object represented by {@code constant} comes from a shared image layer.
     */
    public boolean isObjectInSharedLayer(JavaConstant constant) {
        return checkConstant(Objects.requireNonNull(constant), ImageHeapConstant::isInSharedLayer);
    }

    private boolean checkConstant(JavaConstant constant, Predicate<ImageHeapConstant> predicate) {
        Object existingTask = imageHeap.getSnapshot(constant);
        if (existingTask instanceof ImageHeapConstant imageHeapConstant) {
            return predicate.test(imageHeapConstant);
        }
        return false;
    }

    /**
     * Add the constant to the image heap and, if it unwraps to a supported guest collection,
     * rescan its elements.
     */
    public void rescanConstant(JavaConstant constant, ScanReason reason) {
        if (constant == null || constant.isNull()) {
            return;
        }

        maybeRunInExecutor(unused -> {
            doScan(constant, reason);
            rescanCollectionElements(constant, reason);
        });
    }

    /**
     * Temporary helper to add the object to the image heap until all clients can be migrated to the
     * Terminus constant-based API.
     */
    public void rescanObject(Object object, ScanReason reason) {
        if (object == null) {
            return;
        }

        rescanConstant(asConstant(object), reason);
    }

    private void rescanCollectionElements(JavaConstant constant, ScanReason reason) {
        JavaConstant hostedConstant = constant instanceof ImageHeapConstant imageHeapConstant ? imageHeapConstant.getHostedObject() : constant;
        if (hostedConstant == null || !isNonNullObjectConstant(hostedConstant)) {
            return;
        }
        GuestAccess access = GuestAccess.get();
        ResolvedJavaType collectionType = access.getProviders().getMetaAccess().lookupJavaType(hostedConstant);
        Consumer<JavaConstant> scanElement = element -> doScan(hostedValuesProvider.canonicalizeConstant(element), reason);
        if (collectionType.isArray()) {
            if (!collectionType.getComponentType().isPrimitive()) {
                GuestCollectionHelper.forEachArrayElement(hostedConstant, scanElement);
            }
        } else if (access.elements.java_util_Collection.isAssignableFrom(collectionType)) {
            GuestCollectionHelper.forEachCollectionElement(hostedConstant, scanElement);
        } else if (access.elements.java_util_Map.isAssignableFrom(collectionType)) {
            GuestCollectionHelper.forEachMapEntry(hostedConstant, (key, value) -> {
                scanElement.accept(key);
                scanElement.accept(value);
            });
        } else if (access.lookupType(EconomicMap.class).isAssignableFrom(collectionType)) {
            rescanEconomicMap(hostedConstant, reason);
        }
    }

    protected void rescanEconomicMap(JavaConstant map, ScanReason reason) {
        GuestCollectionHelper.forEachEconomicMapEntry(map, (key, value) -> {
            doScan(hostedValuesProvider.canonicalizeConstant(key), reason);
            doScan(hostedValuesProvider.canonicalizeConstant(value), reason);
        });
    }

    public void doScan(JavaConstant constant, ScanReason reason) {
        JavaConstant value = createImageHeapConstant(constant, reason);
        markReachable(value, reason, null);
    }

    private JavaConstant asConstant(Object object) {
        return hostedValuesProvider.forObject(object);
    }

    public void cleanupAfterAnalysis() {
        scanningObserver = null;
        if (!hostVM.buildingImageLayer()) {
            imageHeap.releaseReachableObjects();
        }
    }

    public HostedValuesProvider getHostedValuesProvider() {
        return hostedValuesProvider;
    }

    /**
     * When a re-scanning is triggered while the analysis is running in parallel, it is necessary to
     * do the re-scanning in a separate executor task to avoid deadlocks. For example,
     * lookupJavaField might need to wait for the reachability handler to be finished that actually
     * triggered the re-scanning. We reuse the analysis executor, whose lifetime is controlled by
     * the analysis engine.
     *
     * In the (legacy) Feature.duringAnalysis state, the executor is not running and we must not
     * schedule new tasks, because that would be treated as "the analysis has not finished yet". So
     * in that case we execute the task directly. A task that runs in the Feature.duringAnalysis
     * stage and modifies the analysis state should itself trigger an additional analysis iteration.
     */
    protected void maybeRunInExecutor(CompletionExecutor.DebugContextRunnable task) {
        if (bb.executorIsStarted()) {
            bb.postTask(task);
        } else {
            task.run(null);
        }
    }

    /**
     * Post the task to the analysis executor. Its lifetime is controlled by the analysis engine or
     * the heap verifier such that all heap scanning tasks are also completed when analysis reaches
     * a stable state or heap verification is completed.
     */
    private void postTask(Runnable task) {
        bb.postTask(debug -> task.run());
    }
}
