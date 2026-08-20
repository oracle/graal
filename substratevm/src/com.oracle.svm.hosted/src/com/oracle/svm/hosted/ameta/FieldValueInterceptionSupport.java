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
package com.oracle.svm.hosted.ameta;

import com.oracle.svm.core.FutureDefaultsOptions;
import com.oracle.svm.hosted.UnknownPrimitiveFieldGuestValue;
import com.oracle.svm.hosted.UnknownObjectFieldGuestValue;
import com.oracle.svm.hosted.LayeredFieldValueGuestValue;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.hosted.Feature.BeforeFieldValueAccess;
import org.graalvm.nativeimage.hosted.Feature.BeforeAnalysisAccess;
import org.graalvm.nativeimage.hosted.FieldValueTransformer;
import org.graalvm.nativeimage.impl.FieldValueTransformerRequiresUniverse;
import org.graalvm.word.impl.Word;

import com.oracle.graal.pointsto.heap.ImageHeapConstant;
import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.svm.util.InterceptedField;
import com.oracle.graal.pointsto.util.AnalysisFuture;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.InjectAccessors;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.feature.JVMCIFeatureAccess;
import com.oracle.svm.core.fieldvaluetransformer.FieldValueTransformerWithAvailability;
import com.oracle.svm.core.fieldvaluetransformer.JVMCIFieldValueTransformerWithAvailability;
import com.oracle.svm.core.fieldvaluetransformer.JVMCIFieldValueTransformerWithReceiverBasedAvailability;
import com.oracle.svm.core.fieldvaluetransformer.JavaConstantWrapper;
import com.oracle.svm.guest.staging.layered.LayeredFieldValue;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.guest.staging.core.heap.UnknownObjectField;
import com.oracle.svm.guest.staging.core.heap.UnknownPrimitiveField;
import com.oracle.svm.guest.staging.layered.LayeredFieldValueTransformer;
import com.oracle.svm.hosted.analysis.FieldValueComputer;
import com.oracle.svm.hosted.classinitialization.ClassInitializationSupport;
import com.oracle.svm.hosted.imagelayer.HostedImageLayerBuildingSupport;
import com.oracle.svm.hosted.imagelayer.LayeredFieldValueTransformerImpl;
import com.oracle.svm.hosted.imagelayer.LayeredFieldValueTransformerSupport;
import com.oracle.svm.hosted.substitute.AnnotationSubstitutionProcessor;
import com.oracle.svm.hosted.substitute.AutomaticUnsafeTransformationSupport;
import com.oracle.svm.hosted.substitute.FieldValueTransformation;
import com.oracle.svm.hosted.substitute.ValueNeverAvailableFieldValueTransformer;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.PartiallyLayerAware;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.ClassUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.GuestAnnotationAccess;
import com.oracle.svm.util.GuestInvoked;
import com.oracle.svm.util.JVMCIFieldValueTransformer;
import com.oracle.svm.util.OriginalClassProvider;
import com.oracle.svm.util.OriginalFieldProvider;

import jdk.graal.compiler.debug.Assertions;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.java.LoadFieldNode;
import jdk.graal.compiler.nodes.spi.CoreProviders;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * This class centralizes access to the several ways we have to transform and intercept field
 * values:
 *
 * {@link FieldValueTransformer} are part of the supported API, and the preferred way of
 * transformation. The non-API {@link FieldValueTransformerWithAvailability} allows to provide field
 * values only after static analysis. The API for registration transformers
 * {@link BeforeAnalysisAccess#registerFieldValueTransformer}. Transformers are also registered
 * automatically for {@link Alias} fields with a {@link RecomputeFieldValue} annotation, as well as
 * by the {@link AutomaticUnsafeTransformationSupport}.
 *
 * {@link UnknownObjectField} and {@link UnknownPrimitiveField} are internal annotations for fields
 * whose value is only available after static analysis. Once the value is available, it is read as
 * usual from the hosted HotSpot field without any further transformation.
 */
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class, other = PartiallyLayerAware.class)
public final class FieldValueInterceptionSupport {
    private static final Object INTERCEPTOR_ACCESSED_MARKER = new Object();

    private final AnnotationSubstitutionProcessor annotationSubstitutions;
    private final Map<ResolvedJavaField, Object> fieldValueInterceptors = new ConcurrentHashMap<>();
    private final LayeredFieldValueTransformerSupport layeredSupport = HostedImageLayerBuildingSupport.buildingImageLayer() ? LayeredFieldValueTransformerSupport.singleton() : null;

    /**
     * Callbacks for types before their field is read.
     * This is used for on-demand field value transformer registration.
     */
    private final Map<ResolvedJavaType, List<BiConsumer<JVMCIFeatureAccess.BeforeFieldValueAccess, ResolvedJavaType>>> notifications = new ConcurrentHashMap<>();
    private boolean handlerRegistrationSealed;

    /**
     * Map of original types that were already accessed, the future represents
     * operations that have to happen before a field is accessed.
     */
    private final Map<ResolvedJavaType, AnalysisFuture<Void>> accessed = new ConcurrentHashMap<>();
    private final JVMCIFeatureAccess.BeforeFieldValueAccess access = new BeforeFieldValueAccessImpl();

    public static FieldValueInterceptionSupport singleton() {
        return ImageSingletons.lookup(FieldValueInterceptionSupport.class);
    }

    public FieldValueInterceptionSupport(AnnotationSubstitutionProcessor annotationSubstitutions) {
        this.annotationSubstitutions = annotationSubstitutions;
    }

    /**
     * Registration of before-field-value-access handlers must be done in a {@code beforeAnalysis} callback
     * at the latest. Otherwise, an exception will be thrown.
     *
     * <p>
     * These before-field-value-access handlers are a replacement for the dynamic registration of transformers in a
     * reachability handler. These reachability handlers can no longer be used, because
     * {@code PredictableBuildTimeInitializationFeature} would not have access to their results
     * without marking the declaring class of a field as reachable. Therefore, it is also
     * not desirable to allow before-field-value-access handlers to be registered dynamically,
     * during analysis.
     * </p>
     */
    public void sealHandlerRegistration() {
        handlerRegistrationSealed = true;
    }

    /**
     * Returns a {@link JVMCIFieldValueTransformer} if one was already registered for the field. In
     * contrast to most other methods of this class, invoking this method does not prevent a future
     * registration of a field value transformer for that field.
     */
    public JVMCIFieldValueTransformer lookupAlreadyRegisteredTransformer(ResolvedJavaField oField) {
        assert !(oField instanceof OriginalFieldProvider) : oField;

        var existingInterceptor = fieldValueInterceptors.get(oField);
        if (existingInterceptor instanceof FieldValueTransformation fieldValueTransformation) {
            return fieldValueTransformation.getFieldValueTransformer();
        }
        return null;
    }

    /**
     * Register a field value transformer for the provided field. There can only be one transformer
     * per field, if there is already a transformation in place, a {@link UserError} is reported.
     */
    public void registerLegacyFieldValueTransformer(Field reflectionField, FieldValueTransformer transformer) {
        ResolvedJavaField oField = GuestAccess.get().getProviders().getMetaAccess().lookupJavaField(reflectionField);
        JVMCIFieldValueTransformer result;
        if (transformer instanceof JVMCIFieldValueTransformer jvmciFieldValueTransformer) {
            result = jvmciFieldValueTransformer;
        } else {
            result = WrappedFieldValueTransformer.create(GuestAccess.get().getSnippetReflection().forObject(transformer));
        }
        registerFieldValueTransformer(oField, result);
    }

    /**
     * Wraps a {@link FieldValueTransformer} in an {@link JVMCIFieldValueTransformer}.
     */
    public static final class WrappedFieldValueTransformer implements JVMCIFieldValueTransformer {
        private final JavaConstant fieldValueTransformer;

        public static JVMCIFieldValueTransformer create(JavaConstant fieldValueTransformer) {
            return new WrappedFieldValueTransformer(fieldValueTransformer);
        }

        private WrappedFieldValueTransformer(JavaConstant fieldValueTransformer) {
            this.fieldValueTransformer = Objects.requireNonNull(fieldValueTransformer);
        }

        public FieldValueTransformer getFieldValueTransformer() {
            return GuestAccess.get().getSnippetReflection().asObject(FieldValueTransformer.class, fieldValueTransformer);
        }

        @Override
        public JavaConstant transform(JavaConstant receiver, JavaConstant originalValue) {
            GuestAccess access = GuestAccess.get();
            JavaConstant result = access.invoke(access.elements.FieldValueTransformer_transform, fieldValueTransformer, asGuestObject(receiver), asGuestObject(originalValue));
            if (!result.isNull() && access.lookupType(JavaConstantWrapper.class).equals(access.getProviders().getMetaAccess().lookupJavaType(result))) {
                return access.getSnippetReflection().asObject(JavaConstantWrapper.class, result).constant();
            }
            return result;
        }

        private static JavaConstant asGuestObject(JavaConstant value) {
            if (value == null || value.isNull()) {
                return JavaConstant.NULL_POINTER;
            }
            return value.getJavaKind().isPrimitive() ? GuestAccess.get().boxPrimitive(value) : value;
        }

        @Override
        public boolean isAvailable() {
            GuestAccess access = GuestAccess.get();
            return access.invoke(access.elements.FieldValueTransformer_isAvailable, fieldValueTransformer).asBoolean();
        }

        @Override
        public boolean equals(Object o) {
            if (o == null || getClass() != o.getClass()) {
                return false;
            }

            WrappedFieldValueTransformer that = (WrappedFieldValueTransformer) o;
            GuestAccess access = GuestAccess.get();
            return access.invoke(access.elements.java_lang_Object_equals, fieldValueTransformer, that.fieldValueTransformer).asBoolean();
        }

        @Override
        public int hashCode() {
            GuestAccess access = GuestAccess.get();
            return access.invoke(access.elements.java_lang_Object_hashCode, fieldValueTransformer).asInt();
        }

        @Override
        public String toString() {
            GuestAccess access = GuestAccess.get();
            return "Wrapped[" + access.asHostString(access.invoke(access.elements.java_lang_Object_toString, fieldValueTransformer)) + ']';
        }
    }

    /**
     * Register a field value transformer for the provided field. There can only be one transformer
     * per field, if there is already a transformation in place, a {@link UserError} is reported.
     */
    public void registerFieldValueTransformer(ResolvedJavaField oField, JVMCIFieldValueTransformer transformer) {
        if (annotationSubstitutions.isDeleted(oField)) {
            throw UserError.abort("Cannot register a field value transformer for field %s: %s", oField.format("%H.%n"),
                            "The field is marked as deleted, i.e., the field is not available on this platform");
        }
        registerFieldValueTransformer(oField, OriginalClassProvider.getOriginalType(oField.getType()), transformer);
    }

    public void registerFieldValueTransformer(ResolvedJavaField oField, ResolvedJavaType transformedValueAllowedType, JVMCIFieldValueTransformer transformer) {
        assert oField != null && !(oField instanceof OriginalFieldProvider) : oField;

        var transformation = new FieldValueTransformation(transformedValueAllowedType, Objects.requireNonNull(transformer));
        var existingInterceptor = fieldValueInterceptors.putIfAbsent(oField, transformation);

        if (existingInterceptor == INTERCEPTOR_ACCESSED_MARKER) {
            throw UserError.abort("Cannot register a field value transformer for field %s: %s", oField.format("%H.%n"),
                            "The field was already accessed by the static analysis. The transformer must be registered earlier, before the static analysis sees a reference to the field for the first time.");
        } else if (existingInterceptor != null) {
            throw UserError.abort("Cannot register a field value transformer for field %s: %s", oField.format("%H.%n"),
                            "A field value transformer is already registered for this field, or the field value is transformed via an @Alias annotation.");
        }
    }

    /**
     * Registers a programmatic layered field value transformer for an analysis field. This is used
     * when a feature needs the {@link LayeredFieldValueTransformer} semantics, including
     * cross-layer update tracking, but cannot express the transformer with a
     * {@link LayeredFieldValue} annotation on the field.
     */
    public void registerLayeredFieldValueTransformer(AnalysisField aField, LayeredFieldValueTransformer<?> transformer) {
        VMError.guarantee(layeredSupport != null, "Layered field value transformers can only be registered in layered image builds.");
        ResolvedJavaField oField = OriginalFieldProvider.getOriginalField(aField);
        VMError.guarantee(oField != null, "Cannot register a layered field value transformer for synthetic field %s", aField);
        registerFieldValueTransformer(oField, OriginalClassProvider.getOriginalType(oField.getType()), layeredSupport.createTransformer(aField, transformer));
    }

    Object lookupFieldValueInterceptor(InterceptedField field) {
        var result = field.getFieldValueInterceptor();
        if (result == null) {
            result = computeAndCacheFieldValueInterceptor(field);
        }
        return result == INTERCEPTOR_ACCESSED_MARKER ? null : result;
    }

    private Object computeAndCacheFieldValueInterceptor(InterceptedField field) {
        /*
         * Trigger computation of automatic substitutions. There might be an automatic substitution
         * for the current field, and we must register it before checking if a field value
         * transformer exists.
         */
        if (field instanceof AnalysisField aField && !FutureDefaultsOptions.predictableBuildTimeInitialization()) {
            /* Preserve legacy registration from reachability handlers. */
            aField.markDeclaringClassAsReachable();
        }

        beforeFieldValueAccess(field);

        ResolvedJavaField oField = OriginalFieldProvider.getOriginalField(field);
        Object result = null;
        if (layeredSupport != null) {
            var transformation = createLayeredFieldValueTransformation(oField, field);
            if (transformation != null) {
                /*
                 * There can be a race with another thread, so `result` might not be the same object
                 * as created by this thread. But that is not a problem because they are equivalent
                 * transformers. We only need to check that there was no traditional field value
                 * transformer registered beforehand.
                 */
                result = fieldValueInterceptors.computeIfAbsent(oField, _ -> transformation);
                VMError.guarantee(result instanceof FieldValueTransformation fvt && fvt.getFieldValueTransformer() instanceof LayeredFieldValueTransformerImpl);
            }
        }
        if (result == null) {
            FieldValueComputer computer = createFieldValueComputer(field);
            if (computer != null) {
                VMError.guarantee(oField != null, "Cannot have a @UnknownObjectField or @UnknownPrimitiveField annotation on synthetic field %s", field);

                var interceptor = fieldValueInterceptors.computeIfAbsent(oField, _ -> computer);
                /*
                 * There can be a race with another thread, so `interceptor` might not be the same
                 * object as `computer`. But that is not a problem because they are equivalent
                 * `FieldValueComputer`s. We only need to check that there was no field value
                 * transformer registered beforehand. Unfortunately, we do not have a good stack
                 * trace for the user showing how the field value transformer was created. But we
                 * expect this to be a rare error, since the `@Unknown*Field` annotations are not
                 * public API.
                 */
                if (!(interceptor instanceof FieldValueComputer)) {
                    throw UserError.abort("Cannot register a field value transformer for field %s: %s", field.format("%H.%n"),
                                    "The field is annotated with @UnknownObjectField or @UnknownPrimitiveField.");
                }
                result = interceptor;

            } else if (oField != null) {
                /*
                 * If no field value transformer was registered beforehand, install our marker value
                 * so that later registration of a field value transformer is reported as an error.
                 */
                result = fieldValueInterceptors.computeIfAbsent(oField, _ -> INTERCEPTOR_ACCESSED_MARKER);
            } else {
                /*
                 * This is a synthetic field, so it is not possible to install a field value
                 * transformer for it.
                 */
                result = INTERCEPTOR_ACCESSED_MARKER;
            }
        }

        Objects.requireNonNull(result, "Must have a non-null value now to avoid repeated invocation of this method");
        /*
         * Cache the result for future fast lookups. No need to be atomic here again, that was
         * already done via the operations on `fieldValueInterceptors`. Multiple threads might write
         * the same value into the cache.
         */
        field.setFieldValueInterceptor(result);
        return result;
    }

    /**
     * Whether the field value transformer requires the analysis.
     * A layered transformer cannot be installed without an AnalysisField, or
     * executing the transformer requires universe elements or internal operations that expand
     * the analysis/hosted universe or image heap, as described in {@link FieldValueTransformerRequiresUniverse}.
     */
    public boolean requiresAnalysis(InterceptedField field) {
        if (layeredSupport != null && GuestAnnotationAccess.getAnnotation(field, LayeredFieldValue.class) != null) {
            /* Check for the annotation before the field value transformer can be installed. */
            return true;
        }

        Object interceptor = lookupFieldValueInterceptor(field);
        if (interceptor instanceof FieldValueTransformation transformation) {
            interceptor = transformation.getFieldValueTransformer();
        }

        if (interceptor instanceof WrappedFieldValueTransformer wrappedFieldValueTransformer) {
            interceptor = wrappedFieldValueTransformer.getFieldValueTransformer();
        }

        if (interceptor instanceof LayeredFieldValueTransformerImpl) {
            return true;
        }

        return interceptor instanceof FieldValueTransformerRequiresUniverse;
    }

    /**
     * Check if a field value is intentionally never available
     * when {@link ValueNeverAvailableFieldValueTransformer} is used.
     */
    public boolean isValueNeverAvailable(InterceptedField field) {
        Object interceptor = lookupFieldValueInterceptor(field);
        if (interceptor instanceof FieldValueTransformation transformation) {
            interceptor = transformation.getFieldValueTransformer();
        }
        return interceptor instanceof ValueNeverAvailableFieldValueTransformer;
    }

    /**
     * Returns whether the field uses a layered field value transformer.
     */
    public boolean isLayeredFieldValue(InterceptedField field) {
        Object interceptor = lookupFieldValueInterceptor(field);
        if (interceptor instanceof FieldValueTransformation transformation) {
            interceptor = transformation.getFieldValueTransformer();
        }
        if (interceptor instanceof WrappedFieldValueTransformer wrappedFieldValueTransformer) {
            interceptor = wrappedFieldValueTransformer.getFieldValueTransformer();
        }
        return interceptor instanceof LayeredFieldValueTransformerImpl;
    }

    /**
     * Check if the value of the provided field is currently available. This does not register a
     * notification or retry. After this method has been called, it is not possible to install a
     * transformer anymore.
     */
    public boolean isValueAvailable(InterceptedField field, JavaConstant receiver) {
        return isValueAvailable(field, receiver, false);
    }

    boolean isValueAvailable(InterceptedField field, JavaConstant receiver, boolean unknownReceiver) {
        var interceptor = lookupFieldValueInterceptor(field);
        if (interceptor instanceof FieldValueTransformation transformation) {
            var transformer = transformation.getFieldValueTransformer();
            if (transformer instanceof JVMCIFieldValueTransformerWithReceiverBasedAvailability transformerWithReceiver) {
                assert unknownReceiver || (!field.isStatic() && receiver != null) : Assertions.errorMessage("Missing receiver", field, receiver);
                if (unknownReceiver) {
                    // Receiver is unknown - we cannot resolve this query
                    return false;
                } else {
                    return transformerWithReceiver.isAvailable(receiver);
                }
            } else {
                return transformer.isAvailable();
            }
        } else if (interceptor instanceof FieldValueComputer computer) {
            return computer.isAvailable();
        }
        return true;
    }

    /**
     * Returns true if a field value interceptor ({@link FieldValueTransformation} or
     * {@link FieldValueComputer}) has been registered for this field. Unlike
     * {@link #hasFieldValueTransformer(InterceptedField)}, calling this method is side effect free.
     */
    public static boolean hasFieldValueInterceptor(InterceptedField field) {
        var interceptor = field.getFieldValueInterceptor();
        if (interceptor == null) {
            /* The interceptor might not be cached on the field. */
            var oField = OriginalFieldProvider.getOriginalField(field);
            interceptor = singleton().fieldValueInterceptors.get(oField);
        }

        if (interceptor != null && interceptor != INTERCEPTOR_ACCESSED_MARKER) {
            VMError.guarantee(interceptor instanceof FieldValueTransformation || interceptor instanceof FieldValueComputer);
            return true;
        }
        return false;
    }

    /**
     * Returns true if a field value transformer has been registered for this field. After this
     * method has been called, it is not possible to install a transformer anymore.
     */
    public boolean hasFieldValueTransformer(InterceptedField field) {
        return lookupFieldValueInterceptor(field) instanceof FieldValueTransformation;
    }

    /**
     * Returns the Graal IR node that intrinsifies the provided field load, or null if no
     * intrinsification is possible.
     */
    public ValueNode tryIntrinsifyFieldLoad(CoreProviders providers, LoadFieldNode node) {
        var field = (AnalysisField) node.field();

        var interceptor = lookupFieldValueInterceptor(field);
        if (!(interceptor instanceof FieldValueTransformation transformation)) {
            return null;
        }
        var transformer = transformation.getFieldValueTransformer();
        if (!(transformer instanceof JVMCIFieldValueTransformerWithAvailability transformerWithAvailability)) {
            return null;
        }

        JavaConstant receiver;
        if (field.isStatic()) {
            receiver = null;
        } else {
            receiver = node.object().asJavaConstant();
            /*
             * The receiver constant might not be an instance of the field's declaring class,
             * because during optimizations the load can actually be dead code that will be removed
             * later. We do not want to burden the field value transformers with such details, so we
             * check here.
             */
            if (!(receiver instanceof ImageHeapConstant imageHeapConstant) || !field.getDeclaringClass().isAssignableFrom(imageHeapConstant.getType())) {
                return null;
            }
        }

        return transformerWithAvailability.intrinsify(providers, receiver);
    }

    JavaConstant readFieldValue(InterceptedField field, JavaConstant receiver) {
        assert isValueAvailable(field, receiver) : field;
        /* Cannot read a value that requires analysis, without an analysis field */
        assert !requiresAnalysis(field) || field instanceof AnalysisField;
        JavaConstant value;
        var interceptor = lookupFieldValueInterceptor(field);
        if (interceptor instanceof FieldValueTransformation transformation) {
            value = transformation.readValue(field, receiver);

        } else if (!field.getDeclaringClass().isInitialized()) {
            /*
             * The class is initialized at image run time. We must not use any field value from the
             * image builder VM, even if the class is already initialized there. We need to return
             * the value expected before running the class initializer.
             */
            if (field.isStatic()) {
                /*
                 * Use the value from the constant pool attribute for the static field. That is the
                 * value before the class initializer is executed.
                 */
                JavaConstant constantValue = field.getConstantValue();
                if (constantValue != null) {
                    value = constantValue;
                } else {
                    value = JavaConstant.defaultForKind(field.getJavaKind());
                }

            } else {
                /*
                 * Classes that are initialized at run time must not have instances in the image
                 * heap. Invoking instance methods would miss the class initialization checks. Image
                 * generation should have been aborted earlier with a user-friendly message, this is
                 * just a safeguard.
                 */
                throw VMError.shouldNotReachHere("Cannot read instance field of a class that is initialized at run time: " + field.format("%H.%n"));
            }

        } else {
            ResolvedJavaField oField = OriginalFieldProvider.getOriginalField(field);
            if (oField == null) {
                throw VMError.shouldNotReachHere("Cannot read value of field that has no host value: " + field.format("%H.%n"));
            }
            value = GuestAccess.get().getProviders().getConstantReflection().readFieldValue(oField, receiver);
        }

        return interceptValue(field, value);
    }

    private static JavaConstant interceptValue(InterceptedField field, JavaConstant value) {
        JavaConstant result = value;
        if (result != null) {
            result = filterInjectedAccessor(field, result);
            result = interceptAssertionStatus(field, result);
            result = interceptWordField(field, result);
        }
        return result;
    }

    /**
     * Fields whose accesses are intercepted by injected accessors are not actually present in the
     * image. Ideally they should never be read, but there are corner cases where this happens. We
     * intercept the value and return 0 / null.
     */
    private static JavaConstant filterInjectedAccessor(InterceptedField field, JavaConstant value) {
        if (GuestAnnotationAccess.isAnnotationPresent(field, InjectAccessors.class)) {
            assert !(field instanceof AnalysisField aField) || !aField.isAccessed();
            return JavaConstant.defaultForKind(value.getJavaKind());
        }
        return value;
    }

    /**
     * Intercept assertion status: the value of the field during image generation does not matter at
     * all (because it is the hosted assertion status), we instead return the appropriate runtime
     * assertion status. Field loads are also intrinsified early in
     * {@link com.oracle.svm.hosted.phases.EarlyConstantFoldLoadFieldPlugin}, but we could still see
     * such a field here if user code, e.g., accesses it via reflection.
     */
    private static JavaConstant interceptAssertionStatus(InterceptedField field, JavaConstant value) {
        Boolean enabled = ClassInitializationSupport.foldedAssertionStatus(field);
        if (enabled != null) {
            return JavaConstant.forBoolean(!enabled);
        }
        return value;
    }

    /**
     * Intercept {@link Word} fields. {@link Word} values are boxed objects in the hosted world, but
     * primitive values in the runtime world, so the default value of {@link Word} fields is 0.
     */
    private static JavaConstant interceptWordField(InterceptedField field, JavaConstant value) {
        if (value.getJavaKind() == JavaKind.Object && value.isNull() && field.getType().isWordType()) {
            return JavaConstant.forIntegerKind(SubstrateTarget.getWordKind(), 0);
        }
        return value;
    }

    private FieldValueTransformation createLayeredFieldValueTransformation(ResolvedJavaField oField, InterceptedField field) {
        LayeredFieldValueGuestValue layeredFieldValue = LayeredFieldValueGuestValue.get(oField);
        if (layeredFieldValue != null) {
            assert field instanceof AnalysisField : "Cannot create layered field value transformer without analysis field";

            var transformer = layeredSupport.createTransformer((AnalysisField) field, layeredFieldValue);
            return new FieldValueTransformation(OriginalClassProvider.getOriginalType(oField.getType()), transformer);
        }
        return null;
    }

    private static FieldValueComputer createFieldValueComputer(InterceptedField field) {
        UnknownObjectFieldGuestValue unknownObjectField = UnknownObjectFieldGuestValue.get(field);
        if (unknownObjectField != null) {
            checkMisplacedAnnotation(field.getStorageKind().isObject(), field);
            return new FieldValueComputer(
                            GuestAccess.get().createBooleanSupplier(unknownObjectField.availability()),
                            extractAnnotationTypes(field, unknownObjectField.types(), unknownObjectField.fullyQualifiedTypes()),
                            unknownObjectField.canBeNull());
        }
        UnknownPrimitiveFieldGuestValue unknownPrimitiveField = UnknownPrimitiveFieldGuestValue.get(field);
        if (unknownPrimitiveField != null) {
            checkMisplacedAnnotation(field.getStorageKind().isPrimitive(), field);
            return new FieldValueComputer(
                            GuestAccess.get().createBooleanSupplier(unknownPrimitiveField.availability()),
                            List.of(field.getType()),
                            false);
        }
        return null;
    }

    /**
     * For compatibility reasons, we cannot unify {@link UnknownObjectField} and
     * {@link UnknownPrimitiveField} into a single annotation, but we can at least notify the
     * developers if the annotation is misplaced, e.g. {@link UnknownObjectField} is used on a
     * primitive field and vice versa.
     */
    private static void checkMisplacedAnnotation(boolean condition, InterceptedField field) {
        if (!condition) {
            String fieldType;
            Class<? extends Annotation> expectedAnnotationType;
            Class<? extends Annotation> usedAnnotationType;
            if (field.getStorageKind().isObject()) {
                fieldType = "object";
                expectedAnnotationType = UnknownObjectField.class;
                usedAnnotationType = UnknownPrimitiveField.class;
            } else {
                fieldType = "primitive";
                expectedAnnotationType = UnknownPrimitiveField.class;
                usedAnnotationType = UnknownObjectField.class;
            }
            throw UserError.abort("@%s should not be used on %s fields, use @%s on %s instead.", ClassUtil.getUnqualifiedName(usedAnnotationType),
                            fieldType, ClassUtil.getUnqualifiedName(expectedAnnotationType), field.format("%H.%n"));
        }
    }

    private static List<ResolvedJavaType> extractAnnotationTypes(InterceptedField field, List<ResolvedJavaType> types, List<String> fullyQualifiedTypes) {
        List<ResolvedJavaType> annotationTypes = new ArrayList<>(types);
        for (String annotationTypeName : fullyQualifiedTypes) {
            ResolvedJavaType annotationType = GuestAccess.get().lookupType(annotationTypeName);
            UserError.guarantee(annotationType != null, "Specified computed value type not found: %s", annotationTypeName);
            annotationTypes.add(annotationType);
        }

        if (annotationTypes.isEmpty()) {
            /* If no types are specified, fall back to the field declared type. */
            var fieldType = field.getType();
            UserError.guarantee(fieldType.isConcreteType(), "Illegal use of @UnknownObjectField annotation on field %s. " +
                            "The field type must be concrete or the annotation must declare a concrete type.", field);
            /*
             * CustomTypeFieldHandler.transformTypes could mix different
             * InterceptedFieldType implementations, so original has to be used here.
             */
            annotationTypes.add(OriginalClassProvider.getOriginalType(fieldType));
        }
        return annotationTypes;
    }

    private final class BeforeFieldValueAccessImpl implements BeforeFieldValueAccess, JVMCIFeatureAccess.BeforeFieldValueAccess {
        FieldValueInterceptionSupport support = FieldValueInterceptionSupport.this;

        @Override
        public void registerFieldValueTransformer(Field field, FieldValueTransformer transformer) {
            support.registerLegacyFieldValueTransformer(field, transformer);
        }

        /**
         * Guest-invoked method for on-demand field value transformer registration.
         *
         * @param field a JVMCI field representing the guest {@link Field} to transform
         * @param transformer a {@link JavaConstant} representing the guest {@link FieldValueTransformer}
         * @see BeforeFieldValueAccess#registerFieldValueTransformer(Field, FieldValueTransformer)
         */
        @GuestInvoked
        public void registerFieldValueTransformer(ResolvedJavaField field, JavaConstant transformer) {
            registerFieldValueTransformer(field, WrappedFieldValueTransformer.create(transformer));
        }

        @Override
        public void registerFieldValueTransformer(ResolvedJavaField field, JVMCIFieldValueTransformer transformer) {
            ResolvedJavaField originalField = OriginalFieldProvider.getOriginalField(field);
            VMError.guarantee(originalField != null, "Cannot register a field value transformer for synthetic field %s", field);
            support.registerFieldValueTransformer(originalField, transformer);
        }
    }

    /**
     * Register a before field value access handler to allow on-demand registration
     * of field value transformers. If a subtype was already accessed before, then
     * the callback is called for it.
     *
     * @param callback Callback for field value transformer on-demand registration
     * @param baseType Base type for which the callback is called for
     */
    public void registerBeforeFieldValueAccessHandler(BiConsumer<JVMCIFeatureAccess.BeforeFieldValueAccess, ResolvedJavaType> callback, ResolvedJavaType baseType) {
        ResolvedJavaType originalBaseType = OriginalClassProvider.getOriginalType(baseType);

        UserError.guarantee(!handlerRegistrationSealed, "Handlers for beforeFieldValueAccess must be registered before analysis.");
        /*
         * Handler registration and field access are synchronous during beforeAnalysis callbacks.
         * Registration is sealed before parallel field access begins, so analysis workers only
         * read these lists.
         */
        notifications.computeIfAbsent(originalBaseType, _ -> new ArrayList<>()).add(callback);

        /* Run the callback for already seen types */
        accessed.forEach((originalType, _) -> {
            if (originalBaseType.isAssignableFrom(originalType)) {
                callback.accept(access, originalType);
            }
        });
    }

    /**
     * Register all field value transformer before a field value is accessed.
     * Including callbacks from notifications and automatic transformer registration
     * {@link AutomaticUnsafeTransformationSupport}.
     *
     * @param field Field that is being read
     */
    public void beforeFieldValueAccess(InterceptedField field) {
        var type = field.getDeclaringClass();
        ResolvedJavaType originalType = OriginalClassProvider.getOriginalType(type);

        Callable<Void> task = () -> {
            field.beforeFieldValueAccess();

            notifications.forEach((baseType, typeNotifications) -> {
                if (!baseType.isAssignableFrom(originalType)) {
                    return;
                }

                typeNotifications.forEach(callback -> {
                    callback.accept(access, originalType);
                });
            });

            return null;
        };

        accessed.computeIfAbsent(originalType, _ -> new AnalysisFuture<>(task)).ensureDone();
    }
}
