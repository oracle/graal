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
package com.oracle.svm.core.hub;

import java.lang.reflect.ClassFileFormatVersion;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Delete;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.reflect.CremaSerializationConstructorAccessor;
import com.oracle.svm.core.reflect.serialize.SerializationSupport;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.reflect.fieldaccessor.UnsafeFieldAccessorFactory;
import com.oracle.svm.guest.staging.reflect.target.Target_java_lang_reflect_Constructor;
import com.oracle.svm.guest.staging.reflect.target.Target_jdk_internal_reflect_ConstructorAccessor;
import com.oracle.svm.shared.util.SubstrateUtil;

import jdk.internal.access.JavaLangReflectAccess;
import jdk.internal.reflect.ConstructorAccessor;
import jdk.internal.reflect.FieldAccessor;
import jdk.internal.reflect.ReflectionFactory;

@TargetClass(value = jdk.internal.reflect.ReflectionFactory.class)
final class Target_jdk_internal_reflect_ReflectionFactory {

    @Alias //
    private static ReflectionFactory soleInstance;

    @Alias //
    JavaLangReflectAccess langReflectAccess;

    /**
     * This substitution eliminates the SecurityManager check in the original method, which would
     * make some build-time verifications fail.
     */
    @Substitute
    public static ReflectionFactory getReflectionFactory() {
        return soleInstance;
    }

    /**
     * Do not use the field handle based field accessor our own {@link UnsafeFieldAccessorFactory}.
     * It takes effect when {@code Target_java_lang_reflect_Field#fieldAccessor} is recomputed at
     * runtime. See also GR-39586 and GR-46732.
     */
    @Substitute
    public FieldAccessor newFieldAccessor(Field field0, boolean override) {
        Field field = field0;
        Field root = langReflectAccess.getRoot(field);
        if (root != null) {
            // FieldAccessor will use the root unless the modifiers have
            // been overridden
            if (root.getModifiers() == field.getModifiers() || !override) {
                field = root;
            }
        }
        boolean isFinal = Modifier.isFinal(field.getModifiers());
        boolean isReadOnly = isFinal && (!override || langReflectAccess.isTrustedFinalField(field));
        return UnsafeFieldAccessorFactory.newFieldAccessor(field, isReadOnly);
    }

    @Substitute
    private Constructor<?> generateConstructor(Class<?> cl, Constructor<?> constructorToCall) {
        ConstructorAccessor acc;
        if (!Target_jdk_internal_reflect_MethodHandleAccessorFactory.constructorInSuperclass(cl, constructorToCall)) {
            throw new UnsupportedOperationException(constructorToCall + " not a superclass of " + cl.getName());
        }
        /*
         * Build-time serialization accessors are keyed by the target class and the first
         * non-serializable superclass whose constructor must run. Runtime-loaded Crema classes are
         * not in that build-time table. Crema can allocate the serialization target, then execute
         * the selected superclass constructor directly. Other serialization constructors still use
         * the normal registration checks and accessor lookup.
         *
         * RuntimeClassLoading.isSupported() folds during analysis. When it is false, the accessor
         * allocation disappears before ConstructorAccessor.newInstance virtual dispatch can treat
         * CremaSerializationConstructorAccessor.newInstance as reachable.
         */
        Class<?> constructorClass = constructorToCall.getDeclaringClass();
        boolean runtimeClassLoadingSupported = RuntimeClassLoading.isSupported();
        if (runtimeClassLoadingSupported && DynamicHub.fromClass(cl).isRuntimeLoaded()) {
            acc = new CremaSerializationConstructorAccessor(cl, constructorToCall);
        } else {
            acc = (ConstructorAccessor) SerializationSupport.getRuntimeSerializationConstructorAccessor(cl, constructorClass);
        }
        /*
         * Unlike other root constructors, this constructor is not copied for mutation but directly
         * mutated, as it is not cached. To cache this constructor, setAccessible call must be done
         * on a copy and return that copy instead.
         */
        Constructor<?> ctor = langReflectAccess.newConstructorWithAccessor(constructorToCall, acc);
        /*
         * Runtime-created serialization constructors need the same accessor indirection as
         * image-built reflection metadata. The JDK-private constructorAccessor field is not enough
         * for the substituted Constructor.newInstance path, which falls back to the injected
         * metadata accessor when the direct accessor is not visible to SubstrateVM.
         */
        SubstrateUtil.cast(ctor, Target_java_lang_reflect_Constructor.class).constructorAccessorFromMetadata = SubstrateUtil.cast(acc, Target_jdk_internal_reflect_ConstructorAccessor.class);
        ctor.setAccessible(true);
        return ctor;
    }

    @Substitute
    @SuppressWarnings("static-method")
    private ClassFileFormatVersion classFileFormatVersion(@SuppressWarnings("unused") Class<?> cl) {
        /* We don't have this information for our classes. */
        return null;
    }
}

@TargetClass(className = "jdk.internal.reflect.MethodHandleAccessorFactory")
final class Target_jdk_internal_reflect_MethodHandleAccessorFactory {
    @Alias //
    static native boolean constructorInSuperclass(Class<?> cl, Constructor<?> constructorToCall);
}

/**
 * Ensure that we are not accidentally using the method handle based constructor accessor.
 */
@Delete
@TargetClass(className = "jdk.internal.reflect.DirectConstructorHandleAccessor")
final class Target_jdk_internal_reflect_DirectConstructorHandleAccessor {
}
