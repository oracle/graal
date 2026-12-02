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
package com.oracle.svm.guest.staging.core.hub;

import static com.oracle.svm.core.annotate.TargetElement.CONSTRUCTOR_NAME;
import static com.oracle.svm.guest.staging.core.graal.meta.DynamicHubOffsets.writeByte;
import static com.oracle.svm.guest.staging.core.graal.meta.DynamicHubOffsets.writeInt;
import static com.oracle.svm.guest.staging.core.graal.meta.DynamicHubOffsets.writeObject;
import static com.oracle.svm.guest.staging.core.graal.meta.DynamicHubOffsets.writeShort;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_CLASSES_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_CONSTRUCTORS_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_DECLARED_CLASSES_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_DECLARED_CONSTRUCTORS_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_DECLARED_FIELDS_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_DECLARED_METHODS_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_FIELDS_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_METHODS_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_NEST_MEMBERS_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_PERMITTED_SUBCLASSES_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_RECORD_COMPONENTS_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.ALL_SIGNERS_FLAG;
import static com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder.CLASS_ACCESS_FLAGS_MASK;
import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;
import static com.oracle.svm.shared.util.NumUtil.safeToByte;

import java.io.InputStream;
import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.lang.annotation.Inherited;
import java.lang.constant.Constable;
import java.lang.constant.ConstantDesc;
import java.lang.invoke.TypeDescriptor;
import java.lang.ref.Reference;
import java.lang.ref.SoftReference;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.GenericDeclaration;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.net.URL;
import java.security.PrivilegedAction;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.graalvm.nativeimage.AnnotationAccess;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.impl.ClassLoadingSupport;
import org.graalvm.nativeimage.impl.InternalPlatform.NATIVE_ONLY;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Delete;
import com.oracle.svm.core.annotate.InjectAccessors;
import com.oracle.svm.core.annotate.KeepOriginal;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.annotate.TargetElement;
import com.oracle.svm.espresso.classfile.JavaKind;
import com.oracle.svm.guest.staging.core.classinitialization.ClassInitializationInfo;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.guest.staging.GuestStagingDependencyBridge;
import com.oracle.svm.guest.staging.SubstrateGuestOptions;
import com.oracle.svm.guest.staging.configure.RuntimeDynamicAccessMetadata;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.guest.staging.core.graal.meta.DynamicHubOffsets;
import com.oracle.svm.guest.staging.core.graal.MemoryBarriers;
import com.oracle.svm.guest.staging.core.graal.MemoryBarriers.BarrierKind;
import com.oracle.svm.guest.staging.core.heap.Heap;
import com.oracle.svm.guest.staging.core.heap.InstanceReferenceMapDecoder.InstanceReferenceMap;
import com.oracle.svm.guest.staging.core.heap.ReferenceMapIndex;
import com.oracle.svm.guest.staging.hub.ClassDefinitionInfo;
import com.oracle.svm.guest.staging.BuilderImageLayerBuildingSupport;
import com.oracle.svm.guest.staging.core.metaspace.Metaspace;
import com.oracle.svm.guest.staging.reflect.RuntimeMetadataDecoder;
import com.oracle.svm.guest.staging.reflect.ConstantPoolProvider;
import com.oracle.svm.guest.staging.reflect.ReflectionModifiers;
import com.oracle.svm.guest.staging.reflect.target.Target_java_lang_reflect_AccessibleObject;
import com.oracle.svm.guest.staging.reflect.target.Target_jdk_internal_reflect_ConstantPool;
import com.oracle.svm.guest.staging.core.heap.UnknownObjectField;
import com.oracle.svm.guest.staging.core.heap.UnknownPrimitiveField;
import com.oracle.svm.guest.staging.hub.HubType;
import com.oracle.svm.guest.staging.hub.Hybrid;
import com.oracle.svm.guest.staging.hub.ReferenceType;
import com.oracle.svm.guest.staging.jdk.ProtectionDomainSupport;
import com.oracle.svm.guest.staging.meta.MethodRef;
import com.oracle.svm.guest.staging.util.LazyFinalReference;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.BuildPhaseProvider.AfterHeapLayout;
import com.oracle.svm.shared.BuildPhaseProvider.AfterHostedUniverse;
import com.oracle.svm.shared.BuilderInvoked;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.SharedIntrinsics;
import com.oracle.svm.shared.SuppressFBWarnings;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.singletons.MultiLayeredImageSingleton;
import com.oracle.svm.shared.util.BasedOnJDKFile;
import com.oracle.svm.shared.util.JavaKindUtil;
import com.oracle.svm.shared.util.NumUtil;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.ReflectionUtil.ReflectionUtilError;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.internal.access.SharedSecrets;
import jdk.internal.misc.Unsafe;
import jdk.internal.reflect.CallerSensitive;
import jdk.internal.reflect.CallerSensitiveAdapter;
import jdk.internal.reflect.ReflectionFactory;
import sun.reflect.annotation.AnnotationType;
import sun.reflect.generics.factory.GenericsFactory;
import sun.reflect.generics.repository.ClassRepository;

/**
 * Information on a single type.
 * <p>
 * During image generation, {@code SVMHost.createHub} constructs the hub in the guest.
 * {@code DynamicHubInitializer.initializeMetaData} fills in metadata during analysis, and
 * {@code UniverseBuilder.buildHubs} installs layout and type-check data. Hubs created at run time
 * use {@link #allocate} instead.
 * <p>
 * Instances of this class that use relocations (for the vtable) reside in a special partition of
 * the image heap in read-only memory. That partition incurs extra initialization and memory
 * overhead. Therefore, this class should contain only data critical for performance (type checks,
 * vtable, GC information). Other data or data that needs to be mutable must be stored in
 * {@link DynamicHubCompanion}. <em>Do not add such fields here.</em>
 * <p>
 * Objects of this class have a special layout. See {@code DynamicHubLayout} for a description of
 * how the object is arranged.
 * <p />
 * In scenarios where a {@code DynamicHub} can be allocated at run-time, it must remain immutable
 * and fixed to its initial address.
 */
@Substitute
@TargetClass(java.lang.Class.class)
@SuppressWarnings({"static-method", "serial"})
@SuppressFBWarnings(value = "Se", justification = "DynamicHub must implement Serializable for compatibility with java.lang.Class, not because of actual serialization")
public final class DynamicHub implements AnnotatedElement, java.lang.reflect.Type, GenericDeclaration, Serializable, TypeDescriptor.OfField<DynamicHub>, Constable {

    // Keep the JDK's package-private visibility so Class.getFields() does not expose this field.
    @Substitute //
    static final Class<?>[] EMPTY_CLASS_ARRAY = new Class<?>[0];

    public static final int CREMA_LAYER_ID = Byte.MAX_VALUE;
    public static final Object UNINITIALIZED_DECLARING_CLASS_SENTINEL = new Object();

    /** Marker value for {@link DynamicHubCompanion#classLoader}. */
    static final Object NO_CLASS_LOADER = new Object();

    @Platforms(Platform.HOSTED_ONLY.class)
    public static final class RespectsClassLoader implements BooleanSupplier {
        @Override
        public boolean getAsBoolean() {
            return GuestStagingDependencyBridge.singleton().respectClassLoader();
        }
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public static final class IgnoresClassLoader implements BooleanSupplier {
        @Override
        public boolean getAsBoolean() {
            return !GuestStagingDependencyBridge.singleton().respectClassLoader();
        }
    }

    @Platforms(Platform.HOSTED_ONLY.class) //
    private final Class<?> hostedJavaClass;

    /**
     * The name of the class this hub is representing, as defined in {@link Class#getName()}.
     *
     * Even though the field is only assigned in the constructor, it cannot be final: The
     * substitution system does not allow a final field when the target class has a field with the
     * same name. And using a different field name fails for various other reasons that are too
     * complicated to fix. Therefore, we ensure early constant folding using an invocation plugin
     * for the getName() method.
     */
    private String name;

    /**
     * Used to quickly determine in which category a certain hub falls (e.g., instance or array).
     * The returned category does not necessarily match the {@link LayoutEncoding}, see
     * {@link Hybrid} objects for more details.
     */
    private final byte hubType;

    /**
     * Used to quickly determine if this class is a subclass of {@link Reference}.
     */
    private final byte referenceType;

    /**
     * Encoding of the object or array size. Decode using {@link LayoutEncoding}.
     */
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private int layoutEncoding;

    /**
     * Unique id number for this type, used for fast type checks and type casts.
     */
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private int typeID;

    // region closed-world only fields

    /**
     * In our current version, type checks are accomplished by performing a range check on a value
     * from an array. The slot to read from the checked type is determined by
     * {@link #getTypeCheckSlot()} and the check passes if {@link #getTypeCheckStart()} <= value <
     * ({@link #getTypeCheckStart()} + {@link #getTypeCheckRange()}).
     */
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private short typeCheckStart;

    /**
     * The number of ids which are in valid range for a type check.
     */
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private short typeCheckRange;

    /**
     * The value slot within the type id slot array to read when comparing against this type.
     */
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private short typeCheckSlot;

    /**
     * Array containing this type's type check id information. During a type check, a requested
     * column of this array is read to determine if this value fits within the range of ids which
     * match the assignee's type.
     */
    @UnknownObjectField(availability = AfterHostedUniverse.class)//
    private short[] closedTypeWorldTypeCheckSlots;

    // endregion closed-world only fields

    // region open-world only fields

    /** Type-check discriminator for an ordinary interface. */
    public static final short INTERFACE_TYPE_ID_DEPTH = -1;

    /** Type-check discriminator for an array whose elemental type is an interface. */
    public static final short INTERFACE_ARRAY_TYPE_ID_DEPTH = -2;

    /**
     * Nonnegative values give the type's depth in the class hierarchy display. Ordinary interfaces
     * use {@link #INTERFACE_TYPE_ID_DEPTH}; interface arrays use
     * {@link #INTERFACE_ARRAY_TYPE_ID_DEPTH}. Dynamic type checks use these negative values to select
     * ordinary interface lookup or structural array comparison from a single field read.
     *
     * Could be adapted so that {@link #getNumClassTypes()} can compute its value from this field,
     * at the cost of increased size of type checks in code.
     */
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private short typeIDDepth;

    /// The number of leading entries in [#openTypeWorldTypeCheckSlots] that belong to the
    /// class hierarchy display for this type.
    ///
    /// These entries correspond to the class-only prefix of the open-world type-check data, from
    /// `java.lang.Object` down to this type for classes, or just `java.lang.Object` for
    /// interfaces. The value is used both to bound class hierarchy checks using
    /// [#getTypeIDDepth()] and to locate where the iterable interface entries begin in
    /// [#openTypeWorldTypeCheckSlots].
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private short numClassTypes;

    /// The number of ordinary-interface entries encoded in the iterable portion of
    /// [#openTypeWorldTypeCheckSlots].
    ///
    /// These entries start after the [#numClassTypes] class-display prefix and are laid out
    /// as `(interfaceID, itableOffset)` pairs. Only ordinary interfaces that are not represented in
    /// [#openTypeWorldInterfaceHashTable] are counted here, so the value determines how many
    /// interface pairs must be scanned for iterative interface type checks and itable lookups.
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private short numIterableInterfaceTypes;

    /**
     * Class-display type IDs followed by ordinary-interface {@code (interfaceID, itableOffset)}
     * pairs for iterative lookup. Interface-array assignability is derived from array ranks and
     * elemental types.
     * This array may be used by the garbage collector and therefore needs to live in the image
     * heap or {@link Metaspace}.
     */
    @UnknownObjectField(availability = AfterHostedUniverse.class)//
    private int[] openTypeWorldTypeCheckSlots;

    /**
     * Unique ID for an ordinary interface; {@link #NO_INTERFACE_ID} otherwise. Interface checks
     * and calls use this ID. Interface-array checks use the elemental interface's ID. IDs must
     * be positive to distinguish them from empty hash table entries.
     */
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private int interfaceID;

    /**
     * InterfaceID for non-interface types.
     */
    public static final int NO_INTERFACE_ID = -1;

    /**
     * Hash table used for ordinary-interface type checks and itable lookups under open type world if
     * {@code SubstrateOptions.useInterfaceHashing()} is enabled. Each entry contains an interface
     * ID and its itable byte offset; see {@code DynamicHubUtils.HASHING_ITABLE_SHIFT}. This array
     * may be used by the garbage collector and therefore needs to live in the image heap or
     * {@link Metaspace}.
     */
    @UnknownObjectField(availability = AfterHostedUniverse.class)//
    private long[] openTypeWorldInterfaceHashTable;

    /**
     * Hashing parameter used for interface hashing under open type world if
     * {@code SubstrateOptions.useInterfaceHashing()} is enabled. With PEXT, this is the bit selection
     * mask; otherwise it packs a shift and mask. All hubs use the same image-wide format, including
     * runtime-loaded hubs. See {@code DynamicHubUtils.hash(int, int)}.
     */
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private int openTypeWorldInterfaceHashParam;

    // endregion open-world only fields

    /**
     * The offset of the synthetic field which stores whatever is used for monitorEnter/monitorExit
     * by an instance of this class. If 0, then instances of this class are locked using a side
     * table.
     */
    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private int monitorOffset;

    @UnknownPrimitiveField(availability = AfterHostedUniverse.class)//
    private int identityHashOffset;

    /**
     * Bit-set for various boolean flags, to reduce size of instances. It is important that this
     * field is final, so that various methods are constant folded for constant classes already
     * before the static analysis.
     */
    private final short flags;

    /** Is this a primitive type. */
    private static final int IS_PRIMITIVE_FLAG_BIT = 0;
    /** Is this an interface. */
    private static final int IS_INTERFACE_FLAG_BIT = 1;
    /** Is this a Hidden Class. */
    private static final int IS_HIDDEN_FLAG_BIT = 2;
    /** Is this a Record Class. */
    private static final int IS_RECORD_FLAG_BIT = 3;
    /**
     * Class/superclass/implemented interfaces has default methods. Necessary metadata for class
     * initialization, but even for classes/interfaces that are already initialized during image
     * generation, so it cannot be a field in {@link ClassInitializationInfo}.
     */
    private static final int HAS_DEFAULT_METHODS_FLAG_BIT = 4;
    /**
     * Directly declares default methods. Necessary metadata for class initialization, but even for
     * interfaces that are already initialized during image generation, so it cannot be a field in
     * {@link ClassInitializationInfo}.
     */
    private static final int DECLARES_DEFAULT_METHODS_FLAG_BIT = 5;
    /** Is this a Sealed Class. */
    private static final int IS_SEALED_FLAG_BIT = 7;
    /** Is this a VM-internal class that should be hidden from stack traces. */
    private static final int IS_VM_INTERNAL_FLAG_BIT = 8;
    /**
     * Indicates this Class was linked during build time. Accessing an unlinked class during run
     * time will throw an error.
     */
    private static final int IS_BUILD_TIME_LINKED_BIT = 9;
    /**
     * Indicates whether the class is a proxy class according to
     * {@link java.lang.reflect.Proxy#isProxyClass}.
     */
    private static final int IS_PROXY_CLASS_BIT = 10;

    /** Indicates whether the type has been discovered as instantiated by the static analysis. */
    private static final int ADDITIONAL_FLAGS_INSTANTIATED_BIT = 0;
    /** Indicates whether this type is accessible through JNI class lookup. */
    private static final int ADDITIONAL_FLAGS_JNI_ACCESSIBLE_BIT = 1;

    /**
     * The hub for the component type of an array, or null if this hub is not an array hub.
     *
     * @see Class#getComponentType()
     */
    @Substitute //
    private final DynamicHub componentType;

    /**
     * Non-array type obtained by removing all array dimensions, or {@code null} for a non-array
     * type. Initialized together with the rank when the hub is created, so structural
     * interface-array checks can read both directly.
     */
    private final DynamicHub arrayElementalType;

    /**
     * Array rank as an unsigned byte. Java arrays support at most 255 dimensions; non-array types
     * use zero.
     */
    private final byte arrayDimensions;

    /** Index into the current layer's instance reference map {@code byte[]}. */
    @Platforms(Platform.HOSTED_ONLY.class) //
    private int referenceMapIndex;

    /**
     * A compressed offset, relative to the heap base, that points to the
     * {@link InstanceReferenceMap} for this hub (see
     * {@link com.oracle.svm.guest.staging.hub.DynamicHubSupport#getInstanceReferenceMap(DynamicHub)}).
     */
    @UnknownPrimitiveField(availability = AfterHeapLayout.class)//
    private int referenceMapCompressedOffset = -1;

    private final byte layerId;

    @UnknownObjectField(availability = AfterHostedUniverse.class)//
    private MethodRef[] vtable;

    private final DynamicHubCompanion companion;

    @Substitute //
    @InjectAccessors(ClassLoaderAccessors.class) //
    private ClassLoader classLoader;

    @Substitute //
    @InjectAccessors(ReflectionDataAccessors.class) //
    private SoftReference<Target_java_lang_Class_ReflectionData<?>> reflectionData;

    @Substitute //
    @InjectAccessors(ClassRedefinedCountAccessors.class) //
    private int classRedefinedCount;

    @Substitute //
    @InjectAccessors(AnnotationDataAccessors.class) //
    private Target_java_lang_Class_AnnotationData annotationData;

    @Substitute //
    @InjectAccessors(AnnotationTypeAccessors.class) //
    private AnnotationType annotationType;

    // This field has a fixed value 3206093459760846163L in java.lang.Class
    @Substitute private static final long serialVersionUID = 3206093459760846163L;

    @Substitute //
    @InjectAccessors(CachedConstructorAccessors.class) //
    private Constructor<?> cachedConstructor;

    @Platforms(Platform.HOSTED_ONLY.class)
    public DynamicHub(Class<?> hostedJavaClass, String name, byte hubType, ReferenceType referenceType, DynamicHub superType,
                    DynamicHub componentHub, boolean isArray, String sourceFileName, int modifiers, short flags, ClassLoader classLoader, boolean isPredefined,
                    Class<?> nestHost, String simpleBinaryName, Object declaringClass, String signature, int layerId) {
        this.hostedJavaClass = hostedJavaClass;
        /* Class names must be interned strings according to the Java specification. */
        this.name = name.intern();
        this.hubType = hubType;
        this.referenceType = referenceType.getValue();
        this.componentType = componentHub;
        /*
         * Use the analysis type's array classification: restored base-layer types may have
         * Object.class as their hosted class, and FillerArray has a synthetic component hub.
         */
        if (isArray) {
            int componentDimensions = componentHub.getArrayDimensions();
            this.arrayElementalType = componentDimensions == 0 ? componentHub : componentHub.arrayElementalType;
            this.arrayDimensions = (byte) (componentDimensions + 1);
        } else {
            this.arrayElementalType = null;
            this.arrayDimensions = 0;
        }

        assert layerId < CREMA_LAYER_ID;
        this.layerId = safeToByte(layerId);

        this.flags = flags;

        Object loader = isPredefined ? NO_CLASS_LOADER : classLoader;
        Object classData = SharedSecrets.getJavaLangAccess().classData(hostedJavaClass);
        this.companion = DynamicHubCompanion.createHosted(hostedJavaClass.getModule(), superType, sourceFileName,
                        modifiers, loader, nestHost, simpleBinaryName, declaringClass, signature, classData, this);
    }

    /**
     * This helper is used for allocating and initializing a new {@code DynamicHub} at runtime.
     * <p>
     * Fields in {@code DynamicHub} are immutable, and writes in this method have location identity
     * {@code ANY_LOCATION}: With this setup the compiler is allowed to float reads above such
     * writes, therefore there must not be any reads in this helper. Also, further code must not be
     * reachable that reads from the just created {@code DynamicHub} in this method.
     * <p>
     * Regular stores should also not be used for non-final fields of {@code DynamicHub}, otherwise
     * the analysis won't conclude immutability for such fields.
     * <p>
     * Note that the GC can handle partially initialized {@code DynamicHub}s therefore this helper
     * does not need to be {@link Uninterruptible}. However, other components might not, e.g. a
     * {@code DynamicHub} must be fully initialized when it is used in an object header.
     */
    @NeverInline("Fields of DynamicHub are immutable. Immutable reads could float above ANY_LOCATION writes.")
    public static DynamicHub allocate(String name, DynamicHub superHub, Object interfacesEncoding, DynamicHub componentHub, String sourceFileName,
                    int modifiers, short flags, ClassLoader classLoader, String simpleBinaryName, Module module,
                    Object declaringClass, String signature,
                    int typeID, int interfaceID,
                    boolean hasClassInitializer,
                    short numClassTypes,
                    short typeIDDepth,
                    short numIterableInterfaceTypes,
                    int[] openTypeWorldTypeCheckSlots,
                    long[] openTypeWorldInterfaceHashTable,
                    int openTypeWorldInterfaceHashParam,
                    int vTableEntries,
                    int[] declaredInstanceReferenceFieldOffsets,
                    int afterFieldsOffset,
                    boolean valueBased,
                    ClassDefinitionInfo info) {
        VMError.guarantee(SubstrateGuestOptions.isRuntimeClassLoadingSupported());

        boolean isInterface = isFlagSet(flags, IS_INTERFACE_FLAG_BIT);
        DynamicHub metadataSuperHub = superHub;
        if (metadataSuperHub == null) {
            VMError.guarantee(isInterface, "Only interfaces should have a null super hub");
            metadataSuperHub = DynamicHub.fromClass(Object.class);
        }
        ReferenceType referenceType = ReferenceType.computeReferenceType(DynamicHub.toClass(metadataSuperHub));
        byte hubType;
        if (componentHub != null) {
            if (componentHub.isPrimitive()) {
                hubType = HubType.PRIMITIVE_ARRAY;
            } else {
                hubType = HubType.OBJECT_ARRAY;
            }
        } else {
            if (referenceType == ReferenceType.None) {
                hubType = HubType.INSTANCE;
            } else {
                hubType = HubType.REFERENCE_INSTANCE;
            }
        }

        DynamicHubOffsets dynamicHubOffsets = DynamicHubOffsets.singleton();
        DynamicHubCompanion companion = DynamicHubCompanion.createAtRuntime(module, superHub, sourceFileName, modifiers, classLoader, simpleBinaryName, declaringClass, signature, info);

        companion.dynamicAccess = RuntimeDynamicAccessMetadata.emptySet(false);
        companion.classInitializationInfo = ClassInitializationInfo.forRuntimeLoadedClass(componentHub != null, hasClassInitializer);
        byte additionalFlags = NumUtil.safeToUByte((companion.additionalFlags & 0xff) | makeFlag(ADDITIONAL_FLAGS_INSTANTIATED_BIT, true) | makeFlag(ADDITIONAL_FLAGS_JNI_ACCESSIBLE_BIT, true));
        writeByte(companion, dynamicHubOffsets.getCompanionAdditionalFlagsOffset(), additionalFlags);

        assert !isFlagSet(flags, IS_PRIMITIVE_FLAG_BIT);
        int layoutEncoding;
        int monitorOffset = 0;
        int identityHashOffset = 0;

        // See also similar logic in UniverseBuilder.buildHubs
        ObjectLayout ol = ObjectLayout.singleton();
        if (componentHub != null) {
            // array
            JavaKind componentKind = JavaKindUtil.fromJavaClass(toClass(componentHub));
            boolean isObject = componentKind == JavaKind.Object;
            layoutEncoding = LayoutEncoding.forArray(isObject, ol.getArrayBaseOffset(componentKind), ol.getArrayIndexShift(componentKind));
            if (ol.isIdentityHashFieldInObjectHeader() || ol.isIdentityHashFieldAtTypeSpecificOffset()) {
                identityHashOffset = NumUtil.safeToInt(ol.getObjectHeaderIdentityHashOffset());
            }
        } else if (isInterface) {
            layoutEncoding = LayoutEncoding.forInterface();
        } else {
            // instance class
            assert !"java.lang.Class".equals(name);
            /*
             * @Hybrid types are not supported. The absence of the annotation is assumed to be
             * checked by callers. See AbstractRuntimeClassRegistry.checkNotHybrid.
             */
            if (Modifier.isAbstract(modifiers)) {
                layoutEncoding = LayoutEncoding.forAbstract();
            } else {
                int instanceSize = afterFieldsOffset;

                boolean needsMonitorOffset = !valueBased;
                if (needsMonitorOffset) {
                    // GR-69304 could look for gaps
                    int size = ol.getReferenceSize();
                    int bits = size - 1;
                    int alignmentAdjust = ((instanceSize + bits) & ~bits) - instanceSize;
                    monitorOffset = instanceSize + alignmentAdjust;
                    instanceSize = monitorOffset + size;
                }

                if (ol.isIdentityHashFieldInObjectHeader()) {
                    identityHashOffset = ol.getObjectHeaderIdentityHashOffset();
                } else if (ol.isIdentityHashFieldAtTypeSpecificOffset() || ol.isIdentityHashFieldOptional()) {
                    // GR-69304 could look for gaps
                    int bits = Integer.BYTES - 1;
                    int alignmentAdjust = ((instanceSize + bits) & ~bits) - instanceSize;
                    identityHashOffset = instanceSize + alignmentAdjust;
                    if (!ol.isIdentityHashFieldOptional()) {
                        instanceSize = identityHashOffset + Integer.BYTES;
                    }
                } else {
                    throw VMError.shouldNotReachHere("Unexpected identity hash mode");
                }
                int alignedInstanceSize = ol.alignUp(instanceSize);
                layoutEncoding = LayoutEncoding.forPureInstance(alignedInstanceSize);
                long sizeWithIdentityHash = LayoutEncoding.getPureInstanceSize(layoutEncoding, identityHashOffset, true);
                if (sizeWithIdentityHash > Heap.getHeap().getMaxInstanceSize()) {
                    throw new LinkageError("Size of " + name + " exceeds the maximum supported by the garbage collector.");
                }
            }
        }

        /* Unsafe allocation is always available for runtime-loaded classes with a pure instance layout. */
        if (LayoutEncoding.isPureInstance(layoutEncoding)) {
            companion.canUnsafeAllocate = RuntimeDynamicAccessMetadata.alwaysAvailable(false);
        }

        companion.interfacesEncoding = interfacesEncoding;

        Metaspace metaspace = Metaspace.singleton();
        VMError.guarantee(metaspace.isInAddressSpace(openTypeWorldTypeCheckSlots) || Heap.getHeap().isInImageHeap(openTypeWorldTypeCheckSlots),
                        "openTypeWorldTypeCheckSlots must be in metaspace or the image heap");
        VMError.guarantee(openTypeWorldInterfaceHashTable == null ? !GuestStagingDependencyBridge.singleton().useInterfaceHashing()
                        : metaspace.isInAddressSpace(openTypeWorldInterfaceHashTable) || Heap.getHeap().isInImageHeap(openTypeWorldInterfaceHashTable),
                        "openTypeWorldInterfaceHashTable must be in metaspace or the image heap, or null when interface hashing is disabled");

        /* Allocate the hub in the metaspace. */
        DynamicHub hub = metaspace.allocateDynamicHub(vTableEntries);
        int referenceMapCompressedOffset = GuestStagingDependencyBridge.singleton().getOrCreateRuntimeReferenceMap(metadataSuperHub, monitorOffset, declaredInstanceReferenceFieldOffsets);

        /* Write fields in defining order. */
        writeObject(hub, dynamicHubOffsets.getNameOffset(), name.intern());
        writeByte(hub, dynamicHubOffsets.getHubTypeOffset(), hubType);
        writeByte(hub, dynamicHubOffsets.getReferenceTypeOffset(), referenceType.getValue());

        writeInt(hub, dynamicHubOffsets.getLayoutEncodingOffset(), layoutEncoding);
        writeInt(hub, dynamicHubOffsets.getTypeIDOffset(), typeID);
        // skip typeCheckStart, typeCheckRange, typeCheckSlot and
        // closedTypeWorldTypeCheckSlots (closed-world only)
        writeShort(hub, dynamicHubOffsets.getTypeIDDepthOffset(), typeIDDepth);
        writeShort(hub, dynamicHubOffsets.getNumClassTypesOffset(), numClassTypes);

        writeShort(hub, dynamicHubOffsets.getNumIterableInterfaceTypesOffset(), numIterableInterfaceTypes);
        writeObject(hub, dynamicHubOffsets.getOpenTypeWorldTypeCheckSlotsOffset(), openTypeWorldTypeCheckSlots);

        writeInt(hub, dynamicHubOffsets.getInterfaceIDOffset(), interfaceID);
        writeObject(hub, dynamicHubOffsets.getOpenTypeWorldInterfaceHashTableOffset(), openTypeWorldInterfaceHashTable);
        writeInt(hub, dynamicHubOffsets.getOpenTypeWorldInterfaceHashParamOffset(), openTypeWorldInterfaceHashParam);

        writeInt(hub, dynamicHubOffsets.getMonitorOffsetOffset(), monitorOffset);
        writeInt(hub, dynamicHubOffsets.getIdentityHashOffsetOffset(), identityHashOffset);

        writeShort(hub, dynamicHubOffsets.getFlagsOffset(), flags);

        writeObject(hub, dynamicHubOffsets.getComponentTypeOffset(), componentHub);
        if (componentHub != null) {
            int componentDimensions = componentHub.getArrayDimensions();
            DynamicHub elementalHub = componentDimensions == 0 ? componentHub : componentHub.arrayElementalType;
            writeObject(hub, dynamicHubOffsets.getArrayElementalTypeOffset(), elementalHub);
            writeByte(hub, dynamicHubOffsets.getArrayDimensionsOffset(), (byte) (componentDimensions + 1));
        } else {
            writeObject(hub, dynamicHubOffsets.getArrayElementalTypeOffset(), null);
            writeByte(hub, dynamicHubOffsets.getArrayDimensionsOffset(), (byte) 0);
        }

        writeInt(hub, dynamicHubOffsets.getReferenceMapCompressedOffsetOffset(), referenceMapCompressedOffset);
        writeByte(hub, dynamicHubOffsets.getLayerIdOffset(), safeToByte(CREMA_LAYER_ID));

        if ((modifiers & AccessFlag.ENUM.mask()) != 0 && DynamicHub.toClass(superHub) == Enum.class) {
            companion.enumConstantsReference = new LazyFinalReference<>(hub.new EnumConstantsSupplier());
        } else {
            companion.enumConstantsReference = null;
        }

        /* Skip vtable (special treatment). */

        return finishInitialization(hub, companion);
    }

    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-25+36/src/java.base/share/classes/java/lang/Class.java#L3435-L3446")
    private final class EnumConstantsSupplier implements Supplier<Object[]> {
        @Override
        public Object[] get() {
            try {
                Method values = getMethod("values");
                // Class.getEnumConstants is a trusted java.base operation and must invoke values()
                // even when the enum package is not exported or open.
                SubstrateUtil.cast(values, Target_java_lang_reflect_AccessibleObject.class).override = true;
                return (Object[]) values.invoke(null);
            } catch (InvocationTargetException | NoSuchMethodException | IllegalAccessException | NullPointerException | ClassCastException ex) {
                // These can happen when users concoct enum-like classes
                // that don't comply with the enum spec.
                return null;
            }
        }
    }

    /**
     * The {@link #companion} field must be assigned last during initialization, as it determines
     * when a class is regarded as loaded (see {@link #isLoaded()}). Once {@code isLoaded()} returns
     * {@code true}, it is essential that other threads observe consistent and fully initialized
     * values for every field (ensured by the {@link BarrierKind#STORE_STORE} barrier).
     *
     * This guarantee is particularly important for scenarios where code may access newly-allocated
     * {@code DynamicHub}s that might not be fully initialized yet (for example, during heap
     * dumping).
     */
    private static DynamicHub finishInitialization(DynamicHub hub, DynamicHubCompanion companion) {
        MemoryBarriers.memoryBarrier(BarrierKind.STORE_STORE);
        writeObject(hub, DynamicHubOffsets.singleton().getCompanionOffset(), companion);

        /* Emit a final field barrier as if we executed a normal constructor. */
        MemoryBarriers.finalFieldBarrier(hub);
        return hub;
    }

    public static short makeFlags(boolean isPrimitive, boolean isInterface, boolean isHidden, boolean isRecord, boolean hasDefaultMethods, boolean declaresDefaultMethods,
                    boolean isSealed, boolean isVMInternal, boolean isLinked, boolean isProxyClass) {
        return NumUtil.safeToUShort(makeFlag(IS_PRIMITIVE_FLAG_BIT, isPrimitive) |
                        makeFlag(IS_INTERFACE_FLAG_BIT, isInterface) |
                        makeFlag(IS_HIDDEN_FLAG_BIT, isHidden) |
                        makeFlag(IS_RECORD_FLAG_BIT, isRecord) |
                        makeFlag(HAS_DEFAULT_METHODS_FLAG_BIT, hasDefaultMethods) |
                        makeFlag(DECLARES_DEFAULT_METHODS_FLAG_BIT, declaresDefaultMethods) |
                        makeFlag(IS_SEALED_FLAG_BIT, isSealed) |
                        makeFlag(IS_VM_INTERNAL_FLAG_BIT, isVMInternal) |
                        makeFlag(IS_BUILD_TIME_LINKED_BIT, isLinked) |
                        makeFlag(IS_PROXY_CLASS_BIT, isProxyClass));
    }

    private static int makeFlag(int flagBit, boolean value) {
        int flagMask = 1 << flagBit;
        return value ? flagMask : 0;
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    private static boolean isFlagSet(byte flags, int flagBit) {
        int flagMask = 1 << flagBit;
        return (flags & flagMask) != 0;
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    private static boolean isFlagSet(short flags, int flagBit) {
        int flagMask = 1 << flagBit;
        return (flags & flagMask) != 0;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void setClassInitializationInfo(ClassInitializationInfo classInitializationInfo) {
        assert companion.classInitializationInfo == null;
        assert classInitializationInfo != null;
        companion.classInitializationInfo = classInitializationInfo;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void setSharedData(int layoutEncoding, int monitorOffset, int identityHashOffset, long referenceMapIndex, boolean isInstantiated) {
        VMError.guarantee(monitorOffset >= -1, "Class %s has an invalid monitor field offset.", name);
        VMError.guarantee(identityHashOffset >= -1,
                        "Class %s has an invalid identity hash code field offset. Most likely, its objects are larger than supported.", name);

        this.layoutEncoding = layoutEncoding;
        this.monitorOffset = monitorOffset == -1 ? 0 : monitorOffset;
        this.identityHashOffset = identityHashOffset == -1 ? 0 : identityHashOffset;

        VMError.guarantee(NumUtil.isInt(referenceMapIndex), "Reference map index not within integer range");
        this.referenceMapIndex = (int) referenceMapIndex;

        assert !isFlagSet(companion.additionalFlags, ADDITIONAL_FLAGS_INSTANTIATED_BIT);
        companion.additionalFlags = NumUtil.safeToUByte((companion.additionalFlags & 0xff) | makeFlag(ADDITIONAL_FLAGS_INSTANTIATED_BIT, isInstantiated));
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void setJNIAccessible() {
        companion.additionalFlags = NumUtil.safeToUByte((companion.additionalFlags & 0xff) | makeFlag(ADDITIONAL_FLAGS_JNI_ACCESSIBLE_BIT, true));
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void setClosedTypeWorldData(MethodRef[] vtable, int typeID, short typeCheckStart, short typeCheckRange, short typeCheckSlot, short[] typeCheckSlots) {
        assert this.vtable == null : "Initialization must be called only once";

        this.typeID = typeID;
        this.typeCheckStart = typeCheckStart;
        this.typeCheckRange = typeCheckRange;
        this.typeCheckSlot = typeCheckSlot;
        this.closedTypeWorldTypeCheckSlots = typeCheckSlots;
        this.vtable = vtable;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void setOpenTypeWorldData(MethodRef[] vtable, int typeID, int interfaceID, int typeCheckDepth, int numClassTypes, int numIterableInterfaceTypes, int[] typeCheckSlots,
                    long[] openTypeWorldInterfaceHashTable,
                    int openTypeWorldInterfaceHashParam) {
        assert this.vtable == null : "Initialization must be called only once";

        this.typeID = typeID;
        this.interfaceID = interfaceID;
        this.typeIDDepth = NumUtil.safeToShortAE(typeCheckDepth);
        this.numClassTypes = NumUtil.safeToShortAE(numClassTypes);
        this.numIterableInterfaceTypes = NumUtil.safeToShortAE(numIterableInterfaceTypes);
        this.openTypeWorldTypeCheckSlots = typeCheckSlots;
        this.vtable = vtable;
        this.openTypeWorldInterfaceHashTable = openTypeWorldInterfaceHashTable;
        this.openTypeWorldInterfaceHashParam = openTypeWorldInterfaceHashParam;
    }

    public void setArrayHub(DynamicHub arrayHub) {
        assert (companion.arrayHub == null || companion.arrayHub == arrayHub) && arrayHub != null : companion.arrayHub + " - " + arrayHub;
        assert arrayHub.getComponentHub() == this;
        companion.arrayHub = arrayHub;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void setInterfacesEncoding(Object interfacesEncoding) {
        assert companion.interfacesEncoding == null;
        companion.interfacesEncoding = interfacesEncoding;
    }

    public Object getInterfacesEncoding() {
        return companion.interfacesEncoding;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean shouldInitEnumConstants() {
        return companion.enumConstantsReference == null;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void initEnumConstants(Enum<?>[] enumConstants) {
        assert companion.enumConstantsReference == null;
        /* Enum is eagerly initialized, so no need for `LazyFinalReference`. */
        companion.enumConstantsReference = enumConstants;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void initEnumConstantsAtRuntime(Class<?> enumClass) {
        assert companion.enumConstantsReference == null;
        /* Adapted from `Class.getEnumConstantsShared`. */
        try {
            Method values = ReflectionUtil.lookupMethod(enumClass, "values");
            companion.enumConstantsReference = new LazyFinalReference<>(createEnumConstantsSupplier(values));
        } catch (ReflectionUtilError e) {
            if (e.getCause() instanceof NoClassDefFoundError noClassDefFoundError) {
                String message = noClassDefFoundError.getMessage();
                companion.enumConstantsReference = new LazyFinalReference<>(createEnumConstantsErrorSupplier(message));
            } else {
                /*
                 * This can happen when users concoct enum-like classes that don't comply with the enum
                 * spec.
                 */
                companion.enumConstantsReference = null;
            }
        } catch (NoClassDefFoundError e) {
            /*
             * This can happen when an enum references a missing class. So, in order to match the
             * JVM behaviour, we rethrow the error at runtime.
             */
            String message = e.getMessage();
            companion.enumConstantsReference = new LazyFinalReference<>(createEnumConstantsErrorSupplier(message));
        }
    }

    /**
     * Keep these supplier factories visible to runtime analysis so their lambda types are available
     * when enum metadata is populated in an extension layer. InitialLayerFeature registers these
     * methods and getClasses() as pinned to the initial layer.
     */
    private static Supplier<Object> createEnumConstantsSupplier(Method values) {
        return () -> initEnumConstantsAtRuntime(values);
    }

    private static Supplier<Object> createEnumConstantsErrorSupplier(String message) {
        return () -> throwNoClassDefFoundErrorAtRuntime(message);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public String getSignature() {
        return companion.signature;
    }

    private DynamicHubMetadata hubMetadata() {
        return companion.hubMetadata;
    }

    private int encodedReflectionMetadata() {
        assert !BuilderImageLayerBuildingSupport.buildingImageLayer() : "The non-layered reflection metadata should never be accessed in a layered context";
        return companion.encodedReflectionMetadata;
    }

    private void checkClassFlag(int mask, String methodName) {
        if (isPrimitive() || isArray()) {
            return;
        }
        RuntimeDynamicAccessMetadata dynamicAccessMetadata = getDynamicAccessMetadata();
        boolean classFlagSet = isClassFlagSet(mask);
        GuestStagingDependencyBridge bridge = GuestStagingDependencyBridge.singleton();
        if (bridge.isMetadataTracingEnabled() && bridge.shouldTraceMetadata(!classFlagSet, dynamicAccessMetadata != null && dynamicAccessMetadata.isPreserved())) {
            bridge.traceReflectionType(toClass(this));
        }
        if (bridge.throwMissingRegistrationErrors() && !(classFlagSet && dynamicAccessMetadata != null && dynamicAccessMetadata.satisfied())) {
            bridge.reportClassQuery(DynamicHub.toClass(this), methodName);
        }
    }

    private boolean isClassFlagSet(int mask) {
        int encoded = BuilderImageLayerBuildingSupport.buildingImageLayer() ? 0 : encodedReflectionMetadata();
        return GuestStagingDependencyBridge.singleton().isImageClassFlagSet(this, encoded, mask);
    }

    /** Executed at runtime. */
    private static Object initEnumConstantsAtRuntime(Method values) {
        try {
            return values.invoke(null);
        } catch (InvocationTargetException | IllegalAccessException e) {
            /*
             * These can happen when users concoct enum-like classes that don't comply with the enum
             * spec.
             */
            return null;
        }
    }

    /** Executed at runtime. */
    private static Object throwNoClassDefFoundErrorAtRuntime(String message) {
        throw new NoClassDefFoundError(message);
    }

    public boolean hasDefaultMethods() {
        return isFlagSet(flags, HAS_DEFAULT_METHODS_FLAG_BIT);
    }

    public boolean declaresDefaultMethods() {
        return isFlagSet(flags, DECLARES_DEFAULT_METHODS_FLAG_BIT);
    }

    public ClassInitializationInfo getClassInitializationInfo() {
        return companion.classInitializationInfo;
    }

    public boolean isInitialized() {
        return companion.classInitializationInfo.isInitialized();
    }

    public void ensureInitialized() {
        KnownIntrinsics.ensureClassInitialized(toClass(this));
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public String getSourceFileName() {
        return companion.sourceFileName;
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public int getLayoutEncoding() {
        return layoutEncoding;
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public int getTypeID() {
        return typeID;
    }

    public short getTypeCheckSlot() {
        return typeCheckSlot;
    }

    public short getTypeCheckStart() {
        return typeCheckStart;
    }

    public short getTypeCheckRange() {
        return typeCheckRange;
    }

    public int getTypeIDDepth() {
        return typeIDDepth;
    }

    public int getNumClassTypes() {
        return numClassTypes;
    }

    /**
     * The number of interfaces that are stored in {@link #openTypeWorldTypeCheckSlots} and need to
     * be iterated for type checks or itable loading. Interfaces represented in
     * {@link #openTypeWorldInterfaceHashTable} are excluded from this count.
     */
    public int getNumIterableInterfaceTypes() {
        return numIterableInterfaceTypes;
    }

    public int[] getOpenTypeWorldTypeCheckSlots() {
        return openTypeWorldTypeCheckSlots;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public int getInterfaceID() {
        return interfaceID;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public long[] getOpenTypeWorldInterfaceHashTable() {
        return openTypeWorldInterfaceHashTable;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public int getOpenTypeWorldInterfaceHashParam() {
        return openTypeWorldInterfaceHashParam;
    }

    public int getMonitorOffset() {
        return monitorOffset;
    }

    /** Returns the stored offset for hosted layout checks, or zero when no field exists. */
    @Platforms(Platform.HOSTED_ONLY.class)
    public int getIdentityHashOffsetOrZero() {
        return identityHashOffset;
    }

    /**
     * If possible, use {@link LayoutEncoding#getIdentityHashOffset(Object)} instead. If the hash
     * code field is optional, note that this method may return an offset that is outside the bounds
     * of a newly allocated object.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public int getIdentityHashOffset() {
        ObjectLayout ol = ObjectLayout.singleton();
        if (ol.isIdentityHashFieldInObjectHeader()) { // enable elimination of our field
            return ol.getObjectHeaderIdentityHashOffset();
        }

        int result = identityHashOffset;
        if (SharedIntrinsics.inIntrinsic()) {
            SharedIntrinsics.dynamicAssert(result > 0, "must have an identity hash field");
        } else {
            assert result > 0 : "must have an identity hash field";
        }
        return result;
    }

    public DynamicHub getSuperHub() {
        return companion.superHub;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public DynamicHub getComponentHub() {
        return componentType;
    }

    /** Returns the array rank in the range 0..255; non-array types have rank zero. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public int getArrayDimensions() {
        return arrayDimensions & 0xff;
    }

    /** Returns the elemental hub of an array, or {@code null} for a non-array type. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public DynamicHub getArrayElementalHub() {
        return arrayElementalType;
    }

    /**
     * Returns a hub for an array type whose component type is this hub.
     * <p>
     * This method should only be preferred to {@link #getOrCreateArrayHub()} when used at build
     * time or in snippets. For reflective accesses {@link #arrayType()} can be used instead, in
     * particular it should be used when reflection metadata validation should be performed.
     * <p>
     * If this returns {@code null}, in cases where runtime class loading is
     * {@code RuntimeClassLoading.isSupported()}, {@link #getOrCreateArrayHub} can be
     * used to create the array hub. In that case, the return value of {@link #getOrCreateArrayHub}
     * must be used since this may in some cases continue to return {@code null}.
     */
    public DynamicHub getArrayHub() {
        return companion.arrayHub;
    }

    public DynamicHub getOrCreateArrayHub() {
        DynamicHub arrayHub = getArrayHub();
        if (SubstrateGuestOptions.isRuntimeClassLoadingSupported() && arrayHub == null) {
            arrayHub = GuestStagingDependencyBridge.singleton().getOrCreateArrayHub(this);
            assert arrayHub != null;
        }
        return arrayHub;
    }

    @AlwaysInline("GC performance")
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public int getReferenceMapCompressedOffset() {
        assert referenceMapCompressedOffset >= 0;
        return referenceMapCompressedOffset;
    }

    /**
     * Initializes the {@link #referenceMapCompressedOffset} based on the
     * {@link #referenceMapIndex}.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    public void initializeReferenceMapCompressedOffset(long currentLayerRefMapDataStart) {
        assert referenceMapCompressedOffset == -1;
        assert ReferenceMapIndex.denotesValidReferenceMap(referenceMapIndex);
        if (Platform.includedIn(NATIVE_ONLY.class)) {
            this.referenceMapCompressedOffset = GuestStagingDependencyBridge.singleton().computeReferenceMapCompressedOffset(currentLayerRefMapDataStart, referenceMapIndex);
        } else {
            /* Remove once a heap base is supported, see GR-68847. */
            this.referenceMapCompressedOffset = referenceMapIndex;
        }
    }

    /**
     * The identifier of the {@code ImageLayerBuildingSupport} layer that introduces this type,
     * which is an index into the array returned by
     * {@link MultiLayeredImageSingleton#getAllLayers}.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public int getLayerId() {
        return layerId;
    }

    public boolean isInstantiated() {
        return isFlagSet(companion.additionalFlags, ADDITIONAL_FLAGS_INSTANTIATED_BIT);
    }

    public boolean isJNIAccessible() {
        return isJNIAccessibleFlagSet(companion.additionalFlags);
    }

    static boolean isJNIAccessibleFlagSet(byte additionalFlags) {
        return isFlagSet(additionalFlags, ADDITIONAL_FLAGS_JNI_ACCESSIBLE_BIT);
    }

    public boolean canUnsafeInstantiateAsInstanceFastPath() {
        return LayoutEncoding.isPureInstance(layoutEncoding) && companion.canUnsafeAllocate != null && companion.canUnsafeAllocate.isKnownSatisfied();
    }

    public boolean canUnsafeInstantiateAsInstanceSlowPath() {
        assert LayoutEncoding.isPureInstance(layoutEncoding) : "expected to be checked by caller";

        RuntimeDynamicAccessMetadata canUnsafeAllocate = canUnsafeAllocate();
        return canUnsafeAllocate != null && canUnsafeAllocate.satisfied();
    }

    public RuntimeDynamicAccessMetadata getUnsafeAllocationMetadata() {
        return canUnsafeAllocate();
    }

    private RuntimeDynamicAccessMetadata canUnsafeAllocate() {
        if (companion.canUnsafeAllocate == null) {
            int encoded = BuilderImageLayerBuildingSupport.buildingImageLayer() ? 0 : encodedReflectionMetadata();
            companion.canUnsafeAllocate = GuestStagingDependencyBridge.singleton().getImageUnsafeAllocationMetadata(this, encoded);
        }
        return companion.canUnsafeAllocate;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    @BuilderInvoked
    public void setCanUnsafeAllocate() {
        companion.canUnsafeAllocate = RuntimeDynamicAccessMetadata.alwaysAvailable(false);
    }

    public boolean isPreservedForUnsafeAllocation() {
        RuntimeDynamicAccessMetadata canUnsafeAllocate = getUnsafeAllocationMetadata();
        return canUnsafeAllocate != null && canUnsafeAllocate.isPreserved();
    }

    public boolean isProxyClass() {
        return isFlagSet(flags, IS_PROXY_CLASS_BIT);
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static DynamicHub fromClass(Class<?> clazz) {
        return SubstrateUtil.cast(clazz, DynamicHub.class);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public DynamicHubCompanion getCompanion() {
        return companion;
    }

    /*
     * Note that this method must be a static method and not an instance method, otherwise null
     * values cannot be converted.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static Class<?> toClass(DynamicHub hub) {
        return SubstrateUtil.cast(hub, Class.class);
    }

    /**
     * Returns the {@link Class} object that represents the type during image generation.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    public Class<?> getHostedJavaClass() {
        return hostedJavaClass;
    }

    @Substitute
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public String getName() {
        return name;
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public int getHubType() {
        return hubType;
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public boolean isInstanceClass() {
        return HubType.isInstance(hubType);
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public boolean isPodInstanceClass() {
        return HubType.isPodInstance(hubType);
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public boolean isReferenceInstanceClass() {
        return HubType.isReferenceInstance(hubType);
    }

    @Substitute
    @Override
    public boolean isArray() {
        throw VMError.shouldNotReachHere("Intrinsified in StandardGraphBuilderPlugins.");
    }

    public boolean hubIsArray() {
        return HubType.isArray(hubType);
    }

    @Substitute
    public boolean isInterface() {
        return isFlagSet(flags, IS_INTERFACE_FLAG_BIT);
    }

    @Substitute
    @Override
    public boolean isPrimitive() {
        return isFlagSet(flags, IS_PRIMITIVE_FLAG_BIT);
    }

    /**
     * Returns the Java view over this class' modifiers. Note that this is different from the JVM
     * modifiers for inner classes.
     * <p>
     * Consider the following:
     *
     * <pre>
     * public class A {
     *     protected class B {
     *     }
     * }
     * </pre>
     *
     * The Java view of {@code B}'s access flag has its {@link Modifier#PROTECTED protected} bit
     * set, whereas the JVM considers {@code B}'s access flags to have its {@link Modifier#PUBLIC
     * public} bit set.
     */
    @Substitute
    public int getModifiers() {
        return companion.modifiers;
    }

    @KeepOriginal
    public native Set<AccessFlag> accessFlags();

    @KeepOriginal
    private native int getClassAccessFlagsRaw();

    /*
     * The JDK implementation of Class.accessFlags() calls this native primitive, so only the
     * primitive is substituted while the Java-level AccessFlag location logic remains in JDK code.
     */
    @Substitute
    private int getClassAccessFlagsRaw0() {
        return getClassAccessFlags();
    }

    public int getClassAccessFlags() {
        if (BuilderImageLayerBuildingSupport.buildingImageLayer()) {
            return GuestStagingDependencyBridge.singleton().getImageClassAccessFlags(this, 0, companion.modifiers);
        } else if (isRuntimeLoaded()) {
            return getClassAccessFlags(companion.reflectionMetadata);
        } else {
            return GuestStagingDependencyBridge.singleton().getImageClassAccessFlags(this, encodedReflectionMetadata(), companion.modifiers);
        }
    }

    private int getClassAccessFlags(ReflectionMetadata reflectionMetadata) {
        return reflectionMetadata != null ? (reflectionMetadata.getClassFlags() & CLASS_ACCESS_FLAGS_MASK) : companion.modifiers;
    }

    @Substitute
    public DynamicHub getComponentType() {
        return componentType;
    }

    @Substitute
    private DynamicHub getSuperclass() {
        return companion.superHub;
    }

    @Substitute
    private boolean isInstance(@SuppressWarnings("unused") Object obj) {
        throw VMError.shouldNotReachHere("Intrinsified in StandardGraphBuilderPlugins.");
    }

    @Substitute
    private Object cast(@SuppressWarnings("unused") Object obj) {
        throw VMError.shouldNotReachHere("Intrinsified in StandardGraphBuilderPlugins.");
    }

    @Substitute
    private boolean isAssignableFrom(@SuppressWarnings("unused") Class<?> cls) {
        throw VMError.shouldNotReachHere("Intrinsified in StandardGraphBuilderPlugins.");
    }

    @Substitute
    private boolean isAnnotation() {
        // Extending Annotation alone does not make an interface an annotation type.
        return (getModifiers() & AccessFlag.ANNOTATION.mask()) != 0;
    }

    @Substitute
    private boolean isEnum() {
        if (toClass(getSuperclass()) != java.lang.Enum.class) {
            return false;
        }
        if (isRuntimeLoaded()) {
            return (getModifiers() & AccessFlag.ENUM.mask()) != 0;
        }
        /*
         * We do not do the check "this.getModifiers() & ENUM) != 0" because we do not have the full
         * modifier bits.
         */
        return true;
    }

    @KeepOriginal
    private native Object[] getEnumConstants();

    @Substitute
    public Object[] getEnumConstantsShared() {
        Object enumConstantsReference = companion.enumConstantsReference;
        if (enumConstantsReference instanceof LazyFinalReference) {
            return (Object[]) ((LazyFinalReference<?>) enumConstantsReference).get();
        }
        return (Object[]) enumConstantsReference;
    }

    @KeepOriginal
    public native URL getResource(String resourceName);

    @Substitute
    @CallerSensitive
    @TargetElement(name = "getResourceAsStream", onlyWith = IgnoresClassLoader.class)
    public InputStream getResourceAsStreamSubstitution(String resourceName) {
        String resolvedName = resolveName(resourceName);
        return GuestStagingDependencyBridge.singleton().createResourceInputStream(companion.module, resolvedName);
    }

    @KeepOriginal
    @CallerSensitive
    @TargetElement(name = "getResourceAsStream", onlyWith = RespectsClassLoader.class)
    public native InputStream getResourceAsStreamOriginal(String resourceName);

    @KeepOriginal
    private native String resolveName(String resourceName);

    @KeepOriginal
    private native boolean isOpenToCaller(String resourceName, Class<?> caller);

    @Substitute
    public ClassLoader getClassLoader() {
        Object loader = companion.classLoader;
        VMError.guarantee(loader != NO_CLASS_LOADER);
        return (ClassLoader) loader;
    }

    @KeepOriginal
    public native ClassLoader getClassLoader0();

    public boolean isLoaded() {
        return companion != null && companion.classLoader != NO_CLASS_LOADER;
    }

    public void setClassLoaderAtRuntime(ClassLoader loader) {
        VMError.guarantee(companion.classLoader == NO_CLASS_LOADER && loader != NO_CLASS_LOADER);
        GuestStagingDependencyBridge.singleton().tracePredefinedClassLoad(getName(), loader);
        companion.classLoader = loader;
    }

    @KeepOriginal
    private native String getSimpleName();

    @KeepOriginal //
    private native String getSimpleName0();

    @KeepOriginal
    private native String getCanonicalName();

    @KeepOriginal
    private native String getCanonicalName0();

    @KeepOriginal
    @Override
    public native String getTypeName();

    @KeepOriginal
    private native String getSimpleBinaryName();

    @KeepOriginal
    private native <U> Class<? extends U> asSubclass(Class<U> clazz);

    @KeepOriginal
    private native boolean isAnonymousClass();

    @Substitute
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public boolean isHidden() {
        return isFlagSet(flags, IS_HIDDEN_FLAG_BIT);
    }

    @Substitute
    public boolean isRecord() {
        return isFlagSet(flags, IS_RECORD_FLAG_BIT);
    }

    @Substitute
    public boolean isSealed() {
        return isFlagSet(flags, IS_SEALED_FLAG_BIT);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public boolean isVMInternal() {
        return isFlagSet(flags, IS_VM_INTERNAL_FLAG_BIT);
    }

    private boolean isBuildTimeLinked() {
        return isFlagSet(flags, IS_BUILD_TIME_LINKED_BIT);
    }

    public boolean isLinked() {
        if (isBuildTimeLinked()) {
            return true;
        }
        if (SubstrateGuestOptions.isRuntimeClassLoadingSupported()) {
            return getClassInitializationInfo().isLinked();
        }
        return false;
    }

    public boolean isRegisteredForSerialization() {
        return GuestStagingDependencyBridge.singleton().isRegisteredForSerialization(this);
    }

    @KeepOriginal
    private native boolean isLocalClass();

    @KeepOriginal
    private native boolean isMemberClass();

    @KeepOriginal
    private native boolean isLocalOrAnonymousClass();

    @KeepOriginal
    private native Class<?> getEnclosingClass();

    @KeepOriginal
    private native Class<?> getDeclaringClass();

    @Substitute
    private Class<?> getDeclaringClass0() {
        Object declaringClass = companion.declaringClass;
        if (declaringClass == null) {
            return null;
        } else if (declaringClass instanceof Class) {
            GuestStagingDependencyBridge.singleton().throwIfUnresolvable((Class<?>) declaringClass, getClassLoader0());
            return (Class<?>) declaringClass;
        } else if (declaringClass == UNINITIALIZED_DECLARING_CLASS_SENTINEL) {
            if (!SubstrateGuestOptions.isRuntimeClassLoadingSupported()) {
                throw VMError.shouldNotReachHere("UNINITIALIZED_DECLARING_CLASS_SENTINEL but no runtime class loading");
            }
            companion.declaringClass = GuestStagingDependencyBridge.singleton().computeDeclaringClass(this);
            VMError.guarantee(companion.declaringClass != UNINITIALIZED_DECLARING_CLASS_SENTINEL);
            return getDeclaringClass0();
        } else if (declaringClass instanceof LinkageError) {
            throw (LinkageError) declaringClass;
        } else {
            throw VMError.shouldNotReachHereUnexpectedInput(declaringClass); // ExcludeFromJacocoGeneratedReport
        }
    }

    @KeepOriginal
    public native DynamicHub[] getInterfaces();

    @KeepOriginal
    private native DynamicHub[] getInterfaces(boolean cloneArray);

    @KeepOriginal
    public native Object newInstance() throws Throwable;

// Checkstyle: allow direct annotation access (false positives)

    @KeepOriginal
    @Override
    public native <T extends Annotation> T getAnnotation(Class<T> annotationClass);

    @Substitute
    @Override
    public boolean isAnnotationPresent(Class<? extends Annotation> annotationClass) {
        return getAnnotation(annotationClass) != null;
    }

    @KeepOriginal
    @Override
    public native Annotation[] getAnnotations();

    @Substitute
    @Override
    @SuppressWarnings("unchecked")
    public <T extends Annotation> T[] getAnnotationsByType(Class<T> annotationClass) {

        /*
         * Custom rewrite of GenericDeclaration.super.getAnnotationsByType(annotationClass) to avoid
         * the call to AnnotationType.getInstance(annotationClass).isInherited(). Calling
         * AnnotationType.getInstance(annotationClass) requires registration of the corresponding
         * AnnotationType objects in the image heap during image build time. This is currently done
         * only for repeatable annotations for space economy reasons.
         */
        T[] result = getDeclaredAnnotationsByType(annotationClass);

        if (result.length == 0 && AnnotationAccess.isAnnotationPresent(annotationClass, Inherited.class)) {
            DynamicHub superClass = this.getSuperclass();
            if (superClass != null) {
                /* Determine if the annotation is associated with the superclass. */
                result = superClass.getAnnotationsByType(annotationClass);
            }
        }

        return result;
    }

    @KeepOriginal
    @Override
    public native Annotation[] getDeclaredAnnotations();

    /**
     * In JDK this method uses a lazily computed map of annotations.
     * <p>
     * In SVM we have a pre-initialized array so we use a less efficient implementation from
     * {@link AnnotatedElement} that does the same.
     */
    @KeepOriginal
    @Override
    public native <A extends Annotation> A[] getDeclaredAnnotationsByType(Class<A> annotationClass);

    @KeepOriginal
    @Override
    public native <T extends Annotation> T getDeclaredAnnotation(Class<T> annotationClass);

// Checkstyle: disallow direct annotation access

    @Substitute
    private Field[] getFields() {
        checkClassFlag(ALL_FIELDS_FLAG, "getFields");
        return copyFields(privateGetPublicFields());
    }

    public RuntimeDynamicAccessMetadata getDynamicAccessMetadata() {
        if (companion.dynamicAccess == null) {
            int encoded = BuilderImageLayerBuildingSupport.buildingImageLayer() ? 0 : encodedReflectionMetadata();
            companion.dynamicAccess = GuestStagingDependencyBridge.singleton().getImageDynamicAccessMetadata(this, encoded);
        }
        return companion.dynamicAccess;
    }

    public boolean isPreserved() {
        var dynamicAccess = getDynamicAccessMetadata();
        return dynamicAccess != null && dynamicAccess.isPreserved();
    }

    @Substitute
    public Method[] getMethods() {
        checkClassFlag(ALL_METHODS_FLAG, "getMethods");
        return copyMethods(privateGetPublicMethods());
    }

    @Substitute
    private Constructor<?>[] getConstructors() {
        checkClassFlag(ALL_CONSTRUCTORS_FLAG, "getConstructors");
        return copyConstructors(privateGetDeclaredConstructors(true));
    }

    @Substitute
    public Field getField(String fieldName) throws NoSuchFieldException {
        Objects.requireNonNull(fieldName);
        Field field = getField0(fieldName);
        checkField(fieldName, field, true);
        return getReflectionFactory().copyField(field);
    }

    private void checkField(String fieldName, Field field, boolean publicOnly) throws NoSuchFieldException {
        GuestStagingDependencyBridge bridge = GuestStagingDependencyBridge.singleton();
        boolean throwMissingErrors = bridge.throwMissingRegistrationErrors();
        Class<?> clazz = DynamicHub.toClass(this);

        if (field == null) {
            boolean allFieldsRegistered = allElementsRegistered(publicOnly, ALL_DECLARED_FIELDS_FLAG, ALL_FIELDS_FLAG);
            if (bridge.isMetadataTracingEnabled() && bridge.shouldTraceMetadata(!allFieldsRegistered, isPreserved())) {
                traceFieldLookup(fieldName, field, publicOnly);
            }
            if (throwMissingErrors && !allFieldsRegistered) {
                bridge.reportFieldQuery(clazz, fieldName);
            }
            /*
             * If getDeclaredFields (or getFields for a public field) is registered, we know for
             * sure that the field does indeed not exist if we don't find it.
             */
            throw new NoSuchFieldException(fieldName);
        } else {
            RuntimeMetadataDecoder decoder = ImageSingletons.lookup(RuntimeMetadataDecoder.class);
            int fieldModifiers = ReflectionModifiers.getRawModifiers(field);
            boolean negative = decoder.isNegative(fieldModifiers);
            boolean hiding = decoder.isHiding(fieldModifiers);
            RuntimeDynamicAccessMetadata dynamicAccessMetadata = getDynamicAccessMetadata(field);
            boolean metadataRegisteredForReplay = negative || (dynamicAccessMetadata != null && dynamicAccessMetadata.isPreserved());
            if (bridge.isMetadataTracingEnabled() && bridge.shouldTraceMetadata(dynamicAccessMetadata == null, metadataRegisteredForReplay)) {
                traceFieldLookup(fieldName, field, publicOnly, negative);
            }
            if (throwMissingErrors && (hiding || (dynamicAccessMetadata != null && !dynamicAccessMetadata.queryConditions().satisfied()))) {
                bridge.reportFieldQuery(clazz, fieldName);
            }
            if (negative || hiding) {
                throw new NoSuchFieldException(fieldName);
            }
        }
    }

    private void traceFieldLookup(String fieldName, Field field, boolean publicOnly) {
        traceFieldLookup(fieldName, field, publicOnly, false);
    }

    private void traceFieldLookup(String fieldName, Field field, boolean publicOnly, boolean negative) {
        GuestStagingDependencyBridge.singleton().traceReflectionFieldLookup(toClass(this), fieldName, field, publicOnly, negative);
    }

    @Substitute
    private Method getMethod(String methodName, Class<?>... parameterTypes) throws NoSuchMethodException {
        Objects.requireNonNull(methodName);
        Method method = getMethod0(methodName, parameterTypes);
        checkMethod(methodName, parameterTypes, method, true);
        return getReflectionFactory().copyMethod(method);
    }

    private void checkMethod(String methodName, Class<?>[] parameterTypes, Method method, boolean publicOnly) throws NoSuchMethodException {
        if (!checkMethodExists(methodName, parameterTypes, method, publicOnly)) {
            throw new NoSuchMethodException(methodToString(methodName, parameterTypes));
        }
    }

    private boolean checkMethodExists(String methodName, Class<?>[] parameterTypes, Method method, boolean publicOnly) {
        if (CONSTRUCTOR_NAME.equals(methodName)) {
            return false;
        }
        return checkExecutableExists(methodName, parameterTypes, method, publicOnly);
    }

    private void checkConstructor(Class<?>[] parameterTypes, Constructor<?> constructor, boolean publicOnly) throws NoSuchMethodException {
        if (!checkExecutableExists(CONSTRUCTOR_NAME, parameterTypes, constructor, publicOnly)) {
            throw new NoSuchMethodException(methodToString(CONSTRUCTOR_NAME, parameterTypes));
        }
    }

    /**
     * Checks if the method exists and reports any missing reflection registration errors.
     *
     * @return true if the method exists and is visible, false if missing (NoSuchMethodException).
     */
    private boolean checkExecutableExists(String methodName, Class<?>[] parameterTypes, Executable method, boolean publicOnly) {
        GuestStagingDependencyBridge bridge = GuestStagingDependencyBridge.singleton();
        boolean throwMissingErrors = bridge.throwMissingRegistrationErrors();
        Class<?> clazz = DynamicHub.toClass(this);

        if (method == null) {
            boolean isConstructor = methodName.equals(CONSTRUCTOR_NAME);
            int allDeclaredFlag = isConstructor ? ALL_DECLARED_CONSTRUCTORS_FLAG : ALL_DECLARED_METHODS_FLAG;
            int allPublicFlag = isConstructor ? ALL_CONSTRUCTORS_FLAG : ALL_METHODS_FLAG;
            boolean allExecutablesRegistered = allElementsRegistered(publicOnly, allDeclaredFlag, allPublicFlag);
            boolean missingMetadata = !allExecutablesRegistered && !(isConstructor && isInterface());
            if (bridge.isMetadataTracingEnabled() && bridge.shouldTraceMetadata(missingMetadata, isPreserved())) {
                traceMethodLookup(methodName, parameterTypes, method, publicOnly);
            }
            if (throwMissingErrors && missingMetadata) {
                bridge.reportMethodQuery(clazz, methodName, parameterTypes);
            }
            /*
             * If getDeclaredMethods (or getMethods for a public method) is registered, we know for
             * sure that the method does indeed not exist if we don't find it. This is also the case
             * when querying an interface constructor.
             */
            return false;
        } else if (SubstrateUtil.cast(method.getDeclaringClass(), DynamicHub.class).isRuntimeLoaded()) {
            return true;
        } else {
            RuntimeMetadataDecoder decoder = ImageSingletons.lookup(RuntimeMetadataDecoder.class);
            int methodModifiers = ReflectionModifiers.getRawModifiers(method);
            boolean negative = decoder.isNegative(methodModifiers);
            boolean hiding = decoder.isHiding(methodModifiers);
            RuntimeDynamicAccessMetadata dynamicAccessMetadata = getDynamicAccessMetadata(method);
            boolean metadataRegisteredForReplay = negative || (dynamicAccessMetadata != null && dynamicAccessMetadata.isPreserved());
            if (bridge.isMetadataTracingEnabled() && bridge.shouldTraceMetadata(dynamicAccessMetadata == null, metadataRegisteredForReplay)) {
                traceMethodLookup(methodName, parameterTypes, method, publicOnly, negative);
            }
            if (throwMissingErrors && (hiding || (dynamicAccessMetadata != null && !dynamicAccessMetadata.queryConditions().satisfied()))) {
                bridge.reportMethodQuery(clazz, methodName, parameterTypes);
            }
            return !(negative || hiding);
        }
    }

    private void traceMethodLookup(String methodName, Class<?>[] parameterTypes, Executable method, boolean publicOnly) {
        traceMethodLookup(methodName, parameterTypes, method, publicOnly, false);
    }

    private void traceMethodLookup(String methodName, Class<?>[] parameterTypes, Executable method, boolean publicOnly, boolean negative) {
        GuestStagingDependencyBridge.singleton().traceReflectionMethodLookup(toClass(this), methodName, parameterTypes, method, publicOnly, negative);
    }

    private boolean allElementsRegistered(boolean publicOnly, int allDeclaredElementsFlag, int allPublicElementsFlag) {
        if (isClassFlagSet(allDeclaredElementsFlag) || (publicOnly && isClassFlagSet(allPublicElementsFlag))) {
            RuntimeDynamicAccessMetadata metadata = getDynamicAccessMetadata();
            return metadata == null || metadata.satisfied();
        }
        return false;
    }

    private static RuntimeDynamicAccessMetadata getDynamicAccessMetadata(AnnotatedElement element) {
        return SubstrateUtil.cast(element, Target_java_lang_reflect_AccessibleObject.class).dynamicAccessMetadata;
    }

    @KeepOriginal
    private native Constructor<?> getConstructor(Class<?>... parameterTypes);

    @Substitute
    public Class<?>[] getDeclaredClasses() {
        checkClassFlag(ALL_DECLARED_CLASSES_FLAG, "getDeclaredClasses");
        return getDeclaredClasses0();
    }

    @Substitute
    @SuppressWarnings("deprecation")
    public Class<?>[] getClasses() {
        checkClassFlag(ALL_CLASSES_FLAG, "getClasses");

        // Privileged so this implementation can look at DECLARED classes,
        // something the caller might not have privilege to do. The code here
        // is allowed to look at DECLARED classes because (1) it does not hand
        // out anything other than public members and (2) public member access
        // has already been ok'd by the SecurityManager.

        return java.security.AccessController.doPrivileged(
                        (PrivilegedAction<Class<?>[]>) () -> {
                            List<Class<?>> list = new ArrayList<>();
                            DynamicHub currentClass = DynamicHub.this;
                            while (currentClass != null) {
                                for (Class<?> m : currentClass.getDeclaredClasses0()) {
                                    if (Modifier.isPublic(m.getModifiers())) {
                                        list.add(m);
                                    }
                                }
                                currentClass = currentClass.getSuperHub();
                            }
                            return list.toArray(new Class<?>[0]);
                        });
    }

    @Substitute
    private Field[] getDeclaredFields() {
        checkClassFlag(ALL_DECLARED_FIELDS_FLAG, "getDeclaredFields");
        return copyFields(privateGetDeclaredFields(false));
    }

    @Substitute
    public Method[] getDeclaredMethods() {
        checkClassFlag(ALL_DECLARED_METHODS_FLAG, "getDeclaredMethods");
        return copyMethods(privateGetDeclaredMethods(false));
    }

    @Substitute
    private Constructor<?>[] getDeclaredConstructors() {
        checkClassFlag(ALL_DECLARED_CONSTRUCTORS_FLAG, "getDeclaredConstructors");
        return copyConstructors(privateGetDeclaredConstructors(false));
    }

    /**
     * @see #filterFields(Field...)
     */
    @Substitute
    public Field getDeclaredField(String fieldName) throws NoSuchFieldException {
        Objects.requireNonNull(fieldName);
        Field field = searchFields(privateGetDeclaredFields(false), fieldName);
        checkField(fieldName, field, false);
        return getReflectionFactory().copyField(field);
    }

    @Substitute
    public Method getDeclaredMethod(String methodName, Class<?>... parameterTypes) throws NoSuchMethodException {
        Objects.requireNonNull(methodName);
        Method method = searchMethods(privateGetDeclaredMethods(false), methodName, parameterTypes);
        checkMethod(methodName, parameterTypes, method, false);
        return getReflectionFactory().copyMethod(method);
    }

    /** Returns the declared method matching the complete JVM descriptor. */
    public Method getDeclaredMethodByDescriptor(String methodName, Class<?> returnType, Class<?>[] parameterTypes) throws NoSuchMethodException {
        Objects.requireNonNull(methodName);
        Method method = searchMethods(privateGetDeclaredMethods(false), methodName, returnType, parameterTypes);
        checkMethod(methodName, parameterTypes, method, false);
        return getReflectionFactory().copyMethod(method);
    }

    @KeepOriginal
    private native Constructor<?> getDeclaredConstructor(Class<?>... parameterTypes);

    @KeepOriginal
    private native Constructor<?>[] privateGetDeclaredConstructors(boolean publicOnly);

    @KeepOriginal
    private native Field[] privateGetDeclaredFields(boolean publicOnly);

    @KeepOriginal
    private native Method[] privateGetDeclaredMethods(boolean publicOnly);

    @KeepOriginal
    private native Field[] privateGetPublicFields();

    @KeepOriginal
    native Method[] privateGetPublicMethods();

    @KeepOriginal
    private native RecordComponent[] getRecordComponents();

    @Substitute
    private RecordComponent[] getRecordComponents0() {
        checkClassFlag(ALL_RECORD_COMPONENTS_FLAG, "getRecordComponents");
        if (isRuntimeLoaded()) {
            return companion.reflectionMetadata.getRecordComponents(this, getLayerId());
        }
        int encodedReflectionMetadata = BuilderImageLayerBuildingSupport.buildingImageLayer() ? 0 : encodedReflectionMetadata();
        return GuestStagingDependencyBridge.singleton().getImageRecordComponents(this, encodedReflectionMetadata);
    }

    public static RuntimeException recordsNotAvailable(DynamicHub declaringClass) {
        return VMError.unsupportedFeature("Record components not available for record class " + declaringClass.getTypeName() + ". " +
                        "All record component accessor methods of this record class must be included in the reflection configuration at image build time, then this method can be called.");
    }

    @KeepOriginal
    public native Class<?>[] getPermittedSubclasses();

    @Substitute
    private static ReflectionFactory getReflectionFactory() {
        return GuestStagingDependencyBridge.singleton().getReflectionFactory();
    }

    @KeepOriginal
    private static native Field searchFields(Field[] fields, String name);

    @KeepOriginal
    private static native Method searchMethods(Method[] allMethods, String name, Class<?>[] parameterTypes);

    private static Method searchMethods(Method[] allMethods, String name, Class<?> returnType, Class<?>[] parameterTypes) {
        ReflectionFactory reflectionFactory = getReflectionFactory();
        for (Method m : allMethods) {
            if (m.getName().equals(name) && m.getReturnType() == returnType &&
                            arrayContentsEq(parameterTypes, reflectionFactory.getExecutableSharedParameterTypes(m))) {
                return m;
            }
        }
        return null;
    }

    @Substitute
    private Constructor<?> getConstructor0(Class<?>[] parameterTypes, int which) throws NoSuchMethodException {
        ReflectionFactory fact = getReflectionFactory();
        Constructor<?>[] constructors = privateGetDeclaredConstructors((which == Member.PUBLIC));
        Constructor<?> candidate = null;
        for (Constructor<?> constructor : constructors) {
            if (arrayContentsEq(parameterTypes,
                            fact.getExecutableSharedParameterTypes(constructor))) {
                candidate = constructor;
            }
        }
        checkConstructor(parameterTypes, candidate, which == Member.PUBLIC);
        return candidate;
    }

    @KeepOriginal
    private static native boolean arrayContentsEq(Object[] a1, Object[] a2);

    /**
     * @see #filterFields(Field...)
     */
    @Substitute
    private static Field[] copyFields(Field[] original) {
        Field[] arg = filterFields(original);
        Field[] out = new Field[arg.length];
        ReflectionFactory fact = getReflectionFactory();
        for (int i = 0; i < arg.length; i++) {
            out[i] = fact.copyField(arg[i]);
        }
        return out;
    }

    /**
     * @see #filterMethods(Method...)
     */
    @Substitute
    private static Method[] copyMethods(Method[] original) {
        Method[] arg = filterMethods(original);
        Method[] out = new Method[arg.length];
        ReflectionFactory fact = getReflectionFactory();
        for (int i = 0; i < arg.length; i++) {
            out[i] = fact.copyMethod(arg[i]);
        }
        return out;
    }

    /**
     * @see #filterConstructors(Constructor[])
     */
    @Substitute
    private static Constructor<?>[] copyConstructors(Constructor<?>[] original) {
        Constructor<?>[] arg = filterConstructors(original);
        Constructor<?>[] out = new Constructor<?>[arg.length];
        ReflectionFactory fact = getReflectionFactory();
        for (int i = 0; i < arg.length; i++) {
            out[i] = fact.copyConstructor(arg[i]);
        }
        return out;
    }

    @KeepOriginal
    @Override
    public native TypeVariable<?>[] getTypeParameters();

    @KeepOriginal
    public native Type[] getGenericInterfaces();

    @KeepOriginal
    public native Type getGenericSuperclass();

    @KeepOriginal
    public native AnnotatedType getAnnotatedSuperclass();

    @KeepOriginal
    public native AnnotatedType[] getAnnotatedInterfaces();

    @KeepOriginal
    private native Method getEnclosingMethod();

    @KeepOriginal
    private native Constructor<?> getEnclosingConstructor();

    @KeepOriginal
    @CallerSensitive
    private static native Class<?> forName(String className) throws ClassNotFoundException;

    @KeepOriginal
    @CallerSensitiveAdapter
    private static native Class<?> forName(String className, Class<?> caller) throws ClassNotFoundException;

    @KeepOriginal
    private static native Class<?> forName(Module module, String className);

    @KeepOriginal
    private static native Class<?> forName(String name, boolean initialize, ClassLoader loader);

    @Substitute
    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-25+16/src/java.base/share/native/libjava/Class.c#L97-L144")
    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-25+16/src/hotspot/share/prims/jvm.cpp#L803-L821")
    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-25+16/src/hotspot/share/prims/jvm.cpp#L3303-L3312")
    private static Class<?> forName0(String name, boolean initialize, ClassLoader loader, @SuppressWarnings("unused") Class<?> caller) throws ClassNotFoundException {
        // this accepts dot-names and arrays types (`[...`), it refuses slash-names
        if (name.contains("/")) {
            throw new ClassNotFoundException(name);
        }
        Class<?> result = GuestStagingDependencyBridge.singleton().classForName(name, loader);
        if (initialize) {
            DynamicHub.fromClass(result).ensureInitialized();
        }
        return result;
    }

    @KeepOriginal
    public static native Class<?> forPrimitiveName(String primitiveName);

    @KeepOriginal
    private native Package getPackage();

    @Substitute //
    public String getPackageName() {
        if (SubstrateUtil.HOSTED) { // avoid eager initialization in image heap
            return computePackageName();
        }
        if (companion.packageName == null) {
            companion.packageName = computePackageName();
        }
        return companion.packageName;
    }

    private boolean isHybrid() {
        if (SubstrateUtil.HOSTED) {
            return AnnotationAccess.isAnnotationPresent(hostedJavaClass, Hybrid.class);
        } else {
            return LayoutEncoding.isHybrid(getLayoutEncoding());
        }
    }

    String computePackageName() {
        String pn = null;
        DynamicHub me = this;
        if (!isHybrid() && getArrayDimensions() != 0) {
            me = getArrayElementalHub();
        }
        if (me.isPrimitive()) {
            pn = "java.lang";
        } else {
            String cn = me.getName();
            int dot = cn.lastIndexOf('.');
            pn = (dot != -1) ? cn.substring(0, dot).intern() : "";
        }
        return pn;
    }

    /**
     * This method is a copy of {@link Class#toString()}. We cannot use {@link KeepOriginal} because
     * then it would be a native method that cannot be invoked at image build time, which is bad for
     * debug printing.
     */
    @Substitute
    @Override
    public String toString() {
        return (isInterface() ? "interface " : (isPrimitive() ? "" : "class ")) + getName();
    }

    @KeepOriginal
    public native String toGenericString();

    @KeepOriginal
    private native void addSealingInfo(int modifiersParam, StringBuilder sb);

    @KeepOriginal
    private native boolean hasSealedAncestor(Class<?> clazz);

    @KeepOriginal
    public native boolean isSynthetic();

    @Substitute
    public Object[] getSigners() {
        if (isPrimitive()) {
            return null;
        }
        checkClassFlag(ALL_SIGNERS_FLAG, "getSigners");
        if (hubMetadata() == null) {
            return null;
        }
        return hubMetadata().getSigners(this);
    }

    @Substitute
    public ProtectionDomain getProtectionDomain() {
        if (companion.protectionDomain == null) {
            if (getClassLoader() == null) {
                companion.protectionDomain = ProtectionDomainSupport.bootAllPermDomain();
            } else {
                companion.protectionDomain = ProtectionDomainSupport.allPermDomain();
            }
        }
        return companion.protectionDomain;
    }

    public void setProtectionDomainAtRuntime(ProtectionDomain protectionDomain) {
        VMError.guarantee(companion.protectionDomain == null && protectionDomain != null);
        companion.protectionDomain = protectionDomain;
    }

    @KeepOriginal
    public native boolean desiredAssertionStatus();

    @Substitute //
    public Module getModule() {
        return companion.module;
    }

    @Substitute //
    public String methodToString(String nameArg, Class<?>[] argTypes) {
        return describeMethod(getName() + "." + nameArg + "(", argTypes, ")");
    }

    private static String describeMethod(String prefix, Class<?>[] argTypes, String suffix) {
        StringJoiner sj = new StringJoiner(", ", prefix, suffix);
        if (argTypes != null) {
            for (Class<?> c : argTypes) {
                sj.add((c == null) ? "null" : c.getName());
            }
        }
        return sj.toString();
    }

    @KeepOriginal //
    private native <T> Target_java_lang_Class_ReflectionData<T> reflectionData();

    @KeepOriginal
    private native boolean isTopLevelClass();

    @Substitute //
    private String getSimpleBinaryName0() {
        return companion.simpleBinaryName;
    }

    /**
     * Used by {@link java.util.ServiceLoader} to find any {@code public static provider()} method.
     *
     * @see #filterMethods(Method...)
     */
    @Substitute //
    @SuppressWarnings({"unused"})
    List<Method> getDeclaredPublicMethods(String methodName, Class<?>... parameterTypes) {
        Method[] methods = privateGetDeclaredMethods(/* publicOnly */ true);
        ReflectionFactory factory = getReflectionFactory();
        List<Method> result = new ArrayList<>();
        boolean matchedAnyRegistered = false;
        for (Method method : methods) {
            if (method.getName().equals(methodName) && Arrays.equals(factory.getExecutableSharedParameterTypes(method), parameterTypes)) {
                matchedAnyRegistered = true;
                /*
                 * We've matched a registered method query, but we still need to check it's not a
                 * negative method or hiding method.
                 */
                if (checkMethodExists(methodName, parameterTypes, method, /* publicOnly */ true)) {
                    result.add(factory.copyMethod(method));
                }
            }
        }
        if (!matchedAnyRegistered) {
            /*
             * No matching method was registered. Report a missing registration error if no bulk
             * query for all (public or declared) methods was registered for reflection either.
             */
            checkMethodExists(methodName, parameterTypes, null, /* publicOnly */ true);
        }
        return result;
    }

    @Substitute
    public Class<?> getNestHost() {
        if (companion.nestHost != null) {
            return companion.nestHost;
        } else if (SubstrateGuestOptions.isRuntimeClassLoadingSupported()) {
            /*
             * The nest host is only ever initially null for runtime loaded dynamic hubs, since for
             * hosted Dynamic hubs, the nest host is determined during creation. Hence, we know that
             * in this branch, we're dealing with a Crema dynamic hub.
             */
            return companion.nestHost = hubMetadata().getNestHost(this);
        } else {
            throw VMError.shouldNotReachHere("Nest host should only be uninitialized for runtime loaded classes.");
        }
    }

    @Substitute
    public boolean isNestmateOf(Class<?> c) {
        return getNestHost() == DynamicHub.fromClass(c).getNestHost();
    }

    @KeepOriginal
    public native Class<?>[] getNestMembers();

    @Substitute
    @Override
    public DynamicHub componentType() {
        return componentType;
    }

    @Substitute
    @Override
    public DynamicHub arrayType() {
        Class<?> clazz = toClass(this);
        int dimensions = getArrayDimensions();
        if (clazz == void.class || dimensions >= 255) {
            throw new UnsupportedOperationException(new IllegalArgumentException());
        }
        boolean followReflectionConfiguration = ClassLoadingSupport.singleton().followReflectionConfiguration();
        DynamicHub arrayHub = getArrayHub();
        DynamicHub elementalHub = dimensions == 0 ? this : getArrayElementalHub();
        if (SubstrateGuestOptions.isRuntimeClassLoadingSupported() && arrayHub == null && elementalHub.isRuntimeLoaded()) {
            // Arrays of runtime-loaded elemental types have always-available metadata.
            arrayHub = getOrCreateArrayHub();
        }
        RuntimeDynamicAccessMetadata dynamicAccessMetadata = arrayHub != null ? arrayHub.getDynamicAccessMetadata() : null;
        GuestStagingDependencyBridge bridge = GuestStagingDependencyBridge.singleton();
        if (bridge.isMetadataTracingEnabled() && bridge.shouldTraceMetadata(dynamicAccessMetadata)) {
            bridge.traceReflectionArrayType(clazz);
        }
        // this access is validated even if the array hub exists
        if (SubstrateGuestOptions.isRuntimeClassLoadingSupported()) {
            if (bridge.throwMissingRegistrationErrors() &&
                            followReflectionConfiguration &&
                            (dynamicAccessMetadata == null || !dynamicAccessMetadata.satisfied())) {
                bridge.reportClassAccess(getTypeName() + "[]");
            }
        } else {
            if (followReflectionConfiguration && (arrayHub == null || (bridge.throwMissingRegistrationErrors() &&
                            (dynamicAccessMetadata == null || !dynamicAccessMetadata.satisfied())))) {
                bridge.reportClassAccess(getTypeName() + "[]");
            }
        }
        if (SubstrateGuestOptions.isRuntimeClassLoadingSupported() && arrayHub == null) {
            arrayHub = getOrCreateArrayHub();
            assert arrayHub != null;
        }
        return arrayHub;
    }

    @KeepOriginal
    private native Class<?> elementType();

    @KeepOriginal
    @Override
    public native String descriptorString();

    @KeepOriginal
    @Override
    public native Optional<? extends ConstantDesc> describeConstable();

    @KeepOriginal
    private static native String typeVarBounds(TypeVariable<?> typeVar);

    /*
     * We are defensive and also handle private native methods by marking them as deleted. If they
     * are reachable, the user is certainly doing something wrong. But we do not want to fail with a
     * linking error.
     */
    @Delete
    private static native void registerNatives();

    @Delete
    static native Class<?> getPrimitiveClass(String name);

    @Substitute
    private Object[] getEnclosingMethod0() {
        if (hubMetadata() == null) {
            return null;
        }
        return hubMetadata().getEnclosingMethod(this);
    }

    @Substitute
    private DynamicHub[] getInterfaces0() {
        Object interfacesEncoding = companion.interfacesEncoding;
        if (interfacesEncoding == null) {
            return new DynamicHub[0];
        } else if (interfacesEncoding instanceof DynamicHub) {
            return new DynamicHub[]{(DynamicHub) interfacesEncoding};
        } else {
            return (DynamicHub[]) interfacesEncoding;
        }
    }

    @Substitute
    private void setSigners(Object[] signers) {
        DynamicHubMetadata metadata = hubMetadata();
        if (metadata != null) {
            metadata.setSigners(this, signers);
            return;
        }
        throw VMError.unsupportedFeature("Class metadata cannot be changed at run time");
    }

    @Delete
    private native java.security.ProtectionDomain getProtectionDomain0();

    @Substitute
    private String getGenericSignature0() {
        return companion.signature;
    }

    @Substitute
    byte[] getRawAnnotations() {
        if (hubMetadata() == null) {
            return null;
        }
        return hubMetadata().getRawAnnotations(this);
    }

    @Substitute
    byte[] getRawTypeAnnotations() {
        if (hubMetadata() == null) {
            return null;
        }
        return hubMetadata().getRawTypeAnnotations(this);
    }

    @Substitute
    Target_jdk_internal_reflect_ConstantPool getConstantPool() {
        if (isRuntimeLoaded()) {
            assert !isPrimitive();
            if (hubIsArray()) {
                return null;
            }
            return new Target_jdk_internal_reflect_ConstantPool(layerId, DynamicHub.toClass(this));
        }
        if (BuilderImageLayerBuildingSupport.buildingImageLayer()) {
            return ConstantPoolProvider.singletons()[layerId].getConstantPool();
        } else {
            return null;
        }
    }

    @Substitute
    private Field[] getDeclaredFields0(boolean publicOnly) {
        if (BuilderImageLayerBuildingSupport.buildingImageLayer()) {
            return GuestStagingDependencyBridge.singleton().getImageDeclaredFields(this, 0, publicOnly);
        } else if (isRuntimeLoaded()) {
            return getDeclaredFields0(publicOnly, companion.reflectionMetadata, getLayerId());
        } else {
            return GuestStagingDependencyBridge.singleton().getImageDeclaredFields(this, encodedReflectionMetadata(), publicOnly);
        }
    }

    private Field[] getDeclaredFields0(boolean publicOnly, ReflectionMetadata reflectionMetadata, int layerNum) {
        if (reflectionMetadata == null) {
            return new Field[0];
        }
        return reflectionMetadata.getDeclaredFields(this, publicOnly, layerNum);
    }

    @Substitute
    private Method[] getDeclaredMethods0(boolean publicOnly) {
        if (BuilderImageLayerBuildingSupport.buildingImageLayer()) {
            return GuestStagingDependencyBridge.singleton().getImageDeclaredMethods(this, 0, publicOnly);
        } else if (isRuntimeLoaded()) {
            return getDeclaredMethods0(publicOnly, companion.reflectionMetadata, getLayerId());
        } else {
            return GuestStagingDependencyBridge.singleton().getImageDeclaredMethods(this, encodedReflectionMetadata(), publicOnly);
        }
    }

    private Method[] getDeclaredMethods0(boolean publicOnly, ReflectionMetadata reflectionMetadata, int layerNum) {
        if (reflectionMetadata == null) {
            return new Method[0];
        }
        return reflectionMetadata.getDeclaredMethods(this, publicOnly, layerNum);
    }

    @Substitute
    private Constructor<?>[] getDeclaredConstructors0(boolean publicOnly) {
        if (BuilderImageLayerBuildingSupport.buildingImageLayer()) {
            return GuestStagingDependencyBridge.singleton().getImageDeclaredConstructors(this, 0, publicOnly);
        } else if (isRuntimeLoaded()) {
            return getDeclaredConstructors0(publicOnly, companion.reflectionMetadata, getLayerId());
        } else {
            return GuestStagingDependencyBridge.singleton().getImageDeclaredConstructors(this, encodedReflectionMetadata(), publicOnly);
        }
    }

    private Constructor<?>[] getDeclaredConstructors0(boolean publicOnly, ReflectionMetadata reflectionMetadata, int layerNum) {
        if (reflectionMetadata == null) {
            return new Constructor<?>[0];
        }
        return reflectionMetadata.getDeclaredConstructors(this, publicOnly, layerNum);
    }

    @Substitute
    private Class<?>[] getDeclaredClasses0() {
        if (hubMetadata() == null) {
            return new Class<?>[0];
        }
        return hubMetadata().getDeclaredClasses(this);
    }

    // Retrieves the desired assertion status of the class from the VM
    @Substitute
    private static boolean desiredAssertionStatus0(Class<?> clazz) {
        DynamicHub hub = DynamicHub.fromClass(clazz);
        return GuestStagingDependencyBridge.singleton().desiredAssertionStatus(hub);
    }

    @Delete
    private native Class<?> getNestHost0();

    @Substitute
    private Class<?>[] getNestMembers0() {
        checkClassFlag(ALL_NEST_MEMBERS_FLAG, "getNestMembers");
        if (hubMetadata() == null) {
            return new Class<?>[]{DynamicHub.toClass(this)};
        }
        return hubMetadata().getNestMembers(this);
    }

    @Delete
    private native String initClassName();

    @KeepOriginal
    private static native Class<?> toClass(Type o);

    @Substitute
    private ClassRepository getGenericInfo() {
        if (companion.genericInfo == null) {
            companion.genericInfo = computeGenericInfo();
        }
        return (companion.genericInfo != ClassRepository.NONE) ? companion.genericInfo : null;
    }

    ClassRepository computeGenericInfo() {
        String genericSignature = getGenericSignature0();
        if (genericSignature == null) {
            return ClassRepository.NONE;
        } else {
            return ClassRepository.make(genericSignature, getFactory());
        }
    }

    @KeepOriginal
    private native Target_java_lang_Class_EnclosingMethodInfo getEnclosingMethodInfo();

    @KeepOriginal
    private native boolean hasEnclosingMethodInfo();

    @KeepOriginal
    private native <T> Target_java_lang_Class_ReflectionData<T> newReflectionData(SoftReference<Target_java_lang_Class_ReflectionData<T>> oldReflectionData,
                    int redefinitionCount);

    @KeepOriginal
    private native Target_java_lang_Class_AnnotationData annotationData();

    @KeepOriginal
    private native Target_java_lang_Class_AnnotationData createAnnotationData(int redefinitionCount);

    @Substitute
    private Class<?>[] getPermittedSubclasses0() {
        if (!isSealed()) {
            return null;
        }
        checkClassFlag(ALL_PERMITTED_SUBCLASSES_FLAG, "getPermittedSubclasses");
        if (hubMetadata() == null) {
            return new Class<?>[0];
        }
        return hubMetadata().getPermittedSubClasses(this);
    }

    @KeepOriginal
    private native GenericsFactory getFactory();

    @KeepOriginal
    native Method findMethod(boolean publicOnly, String nameParam, Class<?>... parameterTypes);

    @KeepOriginal
    private native Method getMethod0(String methodName, Class<?>[] parameterTypes);

    @KeepOriginal
    private static native void addAll(Collection<Field> c, Field[] o);

    @KeepOriginal
    private native Target_java_lang_PublicMethods_MethodList getMethodsRecursive(String methodName, Class<?>[] parameterTypes, boolean includeStatic, boolean publicOnly);

    @KeepOriginal
    private native Field getField0(String fieldName);

    @KeepOriginal
    native AnnotationType getAnnotationType();

    @KeepOriginal
    static native byte[] getExecutableTypeAnnotationBytes(Executable ex);

    @KeepOriginal
    private native boolean isDirectSubType(Class<?> c);

    @KeepOriginal
    native boolean casAnnotationType(AnnotationType oldType, AnnotationType newType);

    @Substitute
    Object getClassData() {
        return companion.classData;
    }

    /*
     * We need to filter out hiding and negative elements at the last moment. This ensures that the
     * JDK internals see them as regular methods and fields and ensure their visibility is correct,
     * but they should not be returned to application code.
     */
    private static Field[] filterFields(Field... fields) {
        List<Field> filtered = new ArrayList<>();
        RuntimeMetadataDecoder decoder = ImageSingletons.lookup(RuntimeMetadataDecoder.class);
        for (Field field : fields) {
            int modifiers = ReflectionModifiers.getRawModifiers(field);
            if (!decoder.isHiding(modifiers) && !decoder.isNegative(modifiers)) {
                filtered.add(field);
            }
        }
        return filtered.toArray(new Field[0]);
    }

    private static Method[] filterMethods(Method... methods) {
        List<Method> filtered = new ArrayList<>();
        RuntimeMetadataDecoder decoder = ImageSingletons.lookup(RuntimeMetadataDecoder.class);
        for (Method method : methods) {
            int modifiers = ReflectionModifiers.getRawModifiers(method);
            if (!decoder.isHiding(modifiers) && !decoder.isNegative(modifiers)) {
                filtered.add(method);
            }
        }
        return filtered.toArray(new Method[0]);
    }

    private static Constructor<?>[] filterConstructors(Constructor<?>... constructors) {
        List<Constructor<?>> filtered = new ArrayList<>();
        RuntimeMetadataDecoder decoder = ImageSingletons.lookup(RuntimeMetadataDecoder.class);
        for (Constructor<?> constructor : constructors) {
            if (!decoder.isNegative(ReflectionModifiers.getRawModifiers(constructor))) {
                filtered.add(constructor);
            }
        }
        return filtered.toArray(new Constructor<?>[0]);
    }

    public void setJrfEventConfiguration(Object configuration) {
        companion.jfrEventConfiguration = configuration;
    }

    public Object getJfrEventConfiguration() {
        return companion.jfrEventConfiguration;
    }

    public boolean isReached() {
        return companion.classInitializationInfo.isTypeReached(this);
    }

    @AlwaysInline("Ensure branches are eliminated when it's not supported")
    public boolean isRuntimeLoaded() {
        return SubstrateGuestOptions.isRuntimeClassLoadingSupported() && getLayerId() == CREMA_LAYER_ID;
    }

    private static final class ReflectionDataAccessors {
        @SuppressWarnings("unused")
        private static SoftReference<Target_java_lang_Class_ReflectionData<?>> getReflectionData(DynamicHub that) {
            return that.companion.reflectionData;
        }
    }

    private static final class ClassRedefinedCountAccessors {
        @SuppressWarnings("unused")
        private static int getClassRedefinedCount(DynamicHub that) {
            return 0;
        }
    }

    private static final class ClassLoaderAccessors {
        @SuppressWarnings("unused")
        private static ClassLoader getClassLoader(DynamicHub that) {
            return that.getClassLoader();
        }
    }

    private static final class AnnotationDataAccessors {
        @SuppressWarnings("unused")
        private static Target_java_lang_Class_AnnotationData getAnnotationData(DynamicHub that) {
            return SubstrateUtil.cast(that.companion.annotationData, Target_java_lang_Class_AnnotationData.class);
        }
    }

    private static final class AnnotationTypeAccessors {
        @SuppressWarnings("unused")
        private static AnnotationType getAnnotationType(DynamicHub that) {
            return that.companion.annotationType;
        }
    }

    private static final class CachedConstructorAccessors {
        @SuppressWarnings("unused")
        private static Constructor<?> getCachedConstructor(DynamicHub that) {
            /*
             * The JavaDoc for the Class.newInstance method states that "The class is initialized if
             * it has not already been initialized". However, it doesn't specify if the absence of a
             * nullary constructor will result in an InstantiationException before the class is
             * initialized. We eagerly initialize the class to conform with JCK tests.
             */
            that.ensureInitialized();
            return that.companion.cachedConstructor;
        }

        @SuppressWarnings("unused")
        private static void setCachedConstructor(DynamicHub that, Constructor<?> value) {
            that.companion.cachedConstructor = value;
        }
    }

}

@TargetClass(className = "java.lang.Class", innerClass = "ReflectionData")
final class Target_java_lang_Class_ReflectionData<T> {
    // Checkstyle: stop
    @Alias //
    static String NULL_SENTINEL;
    // Checkstyle: resume
}

@TargetClass(className = "java.lang.Class", innerClass = "EnclosingMethodInfo")
final class Target_java_lang_Class_EnclosingMethodInfo {
}

@TargetClass(className = "java.lang.Class", innerClass = "AnnotationData")
final class Target_java_lang_Class_AnnotationData {
}

@TargetClass(className = "java.lang.PublicMethods", innerClass = "MethodList")
final class Target_java_lang_PublicMethods_MethodList {
}

@TargetClass(className = "java.lang.Class", innerClass = "Atomic")
final class Target_java_lang_Class_Atomic {
    @Delete static Unsafe unsafe;

    @Alias //
    @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.FieldOffset, declClass = DynamicHubCompanion.class, name = "reflectionData") //
    private static long reflectionDataOffset;

    @Alias //
    @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.FieldOffset, declClass = DynamicHubCompanion.class, name = "annotationType") //
    private static long annotationTypeOffset;

    @Alias //
    @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.FieldOffset, declClass = DynamicHubCompanion.class, name = "annotationData") //
    private static long annotationDataOffset;

    @Substitute
    static <T> boolean casReflectionData(DynamicHub clazz,
                    SoftReference<Target_java_lang_Class_ReflectionData<T>> oldData,
                    SoftReference<Target_java_lang_Class_ReflectionData<T>> newData) {
        return Unsafe.getUnsafe().compareAndSetReference(clazz.getCompanion(), reflectionDataOffset, oldData, newData);
    }

    @Substitute
    static boolean casAnnotationType(DynamicHub clazz,
                    AnnotationType oldType,
                    AnnotationType newType) {
        return Unsafe.getUnsafe().compareAndSetReference(clazz.getCompanion(), annotationTypeOffset, oldType, newType);
    }

    @Substitute
    static boolean casAnnotationData(DynamicHub clazz,
                    Target_java_lang_Class_AnnotationData oldData,
                    Target_java_lang_Class_AnnotationData newData) {
        return Unsafe.getUnsafe().compareAndSetReference(clazz.getCompanion(), annotationDataOffset, oldData, newData);
    }
}
