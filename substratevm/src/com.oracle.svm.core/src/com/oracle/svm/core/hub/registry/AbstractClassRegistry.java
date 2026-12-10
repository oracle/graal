/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.hub.registry;

import java.util.concurrent.ConcurrentHashMap;

import org.graalvm.collections.EconomicMap;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.core.interpreter.InterpreterJNIFieldIds.InterpreterJNIStaticFieldId;
import com.oracle.svm.core.interpreter.InterpreterJNIMethodIds.InterpreterJNIMethodId;
import com.oracle.svm.espresso.classfile.descriptors.ByteSequence;
import com.oracle.svm.espresso.classfile.descriptors.Symbol;
import com.oracle.svm.espresso.classfile.descriptors.Type;
import com.oracle.svm.espresso.classfile.descriptors.TypeSymbols;
import com.oracle.svm.guest.staging.util.ImageHeapMap;
import com.oracle.svm.shared.util.SubstrateUtil;

import jdk.internal.vm.annotation.Stable;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * A class registry is the VM-internal part of a {@link java.lang.ClassLoader}. It maps class names
 * to class objects, and contains entries for every class for which the associated class loader has
 * initiated loading.
 */
public abstract class AbstractClassRegistry {
    private final EconomicMap<Symbol<Type>, Class<?>> aotClasses;
    /// Classes for which the associated class loader is recorded as an initiating loader.
    /// Values are Class objects or {@link AbstractRuntimeClassRegistry.Placeholder}s tracking
    /// in-progress loading. A placeholder can also expose a registered class until all loading
    /// operations finish, after which it is replaced by the Class object.
    protected final ConcurrentHashMap<Symbol<Type>, Object> runtimeClasses;

    @Stable private InterpreterJNIIdMaps interpreterJNIIdMaps;

    AbstractClassRegistry(ConcurrentHashMap<Symbol<Type>, Object> runtimeClasses) {
        if (SubstrateUtil.HOSTED) {
            this.aotClasses = ImageHeapMap.createNonLayeredMap();
        } else {
            this.aotClasses = null;
        }
        this.runtimeClasses = runtimeClasses;
    }

    protected final Class<?> findAOTLoadedClass(Symbol<Type> name) {
        if (aotClasses == null) {
            return null;
        }
        return aotClasses.get(name);
    }

    public final Class<?> findLoadedClass(Symbol<Type> name) {
        Class<?> aotClass = findAOTLoadedClass(name);
        if (aotClass != null || runtimeClasses == null) {
            return aotClass;
        }
        return getLoadedClass(name);
    }

    protected final Class<?> getLoadedClass(Symbol<Type> name) {
        return loadedClassOrNull(runtimeClasses.get(name));
    }

    protected static Class<?> loadedClassOrNull(Object entry) {
        if (entry instanceof Class<?> clazz) {
            return clazz;
        }
        if (entry instanceof AbstractRuntimeClassRegistry.Placeholder placeholder) {
            return placeholder.loadedClass;
        }
        return null;
    }

    public final Class<?> findLoadedClass(ByteSequence typeBytes) {
        Symbol<Type> type = SymbolsSupport.getTypes().lookupValidType(typeBytes);
        if (type != null) {
            return findLoadedClass(type);
        }
        if (runtimeClasses != null) {
            for (Symbol<Type> runtimeType : runtimeClasses.keySet()) {
                if (runtimeType.hashCode() == typeBytes.hashCode() && runtimeType.contentEquals(typeBytes)) {
                    return findLoadedClass(runtimeType);
                }
            }
        }
        return null;
    }

    public abstract ClassLoader getClassLoader();

    public abstract Class<?> loadClass(Symbol<Type> name) throws ClassNotFoundException;

    public final InterpreterJNIMethodId getOrCreateInterpreterJNIMethodId(ResolvedJavaMethod method) {
        return getOrCreateInterpreterJNIIdMaps().methodIds.computeIfAbsent(method, InterpreterJNIMethodId::allocate);
    }

    public final InterpreterJNIStaticFieldId getOrCreateInterpreterJNIStaticFieldId(ResolvedJavaField field, DynamicHub holder, int offset, int layerNum) {
        assert field.isStatic();
        return getOrCreateInterpreterJNIIdMaps().staticFieldIds.computeIfAbsent(field, _ -> InterpreterJNIStaticFieldId.allocate(holder, offset, layerNum));
    }

    private InterpreterJNIIdMaps getOrCreateInterpreterJNIIdMaps() {
        InterpreterJNIIdMaps result = interpreterJNIIdMaps;
        if (result == null) {
            synchronized (this) {
                result = interpreterJNIIdMaps;
                if (result == null) {
                    result = new InterpreterJNIIdMaps();
                    interpreterJNIIdMaps = result;
                }
            }
        }
        return result;
    }

    private static final class InterpreterJNIIdMaps {
        private final ConcurrentHashMap<ResolvedJavaMethod, InterpreterJNIMethodId> methodIds = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<ResolvedJavaField, InterpreterJNIStaticFieldId> staticFieldIds = new ConcurrentHashMap<>();
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public final void addAOTType(Class<?> cls) {
        assert !cls.isArray() && !cls.isPrimitive();
        TypeSymbols types = SymbolsSupport.getTypes();
        ByteSequence typeBytes = ByteSequence.createTypeFromName(cls.getName());
        Symbol<Type> key = types.getOrCreateValidType(typeBytes, true);
        assert key != null : typeBytes;
        Class<?> prev = aotClasses.put(key, cls);
        assert prev == null || prev == cls : cls;
    }
}
