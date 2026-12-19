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
package com.oracle.svm.hosted.pgo;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;

import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Build-time set of exact runtime types observed at a monitor operation in training. A type absent
 * from the set may omit its inline monitor field; runtime synchronization remains correct through
 * {@code MultiThreadedMonitorSupport}'s secondary monitor map, which takes one global lock and is
 * far slower under contention. So a type whose monitor the Native Image runtime itself takes keeps
 * its field, whatever the training run did (see {@link #RUNTIME_LOCKED_SUPERTYPES}).
 */
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
public final class MonitorProfiledTypes {
    /**
     * Types whose instances the Native Image runtime locks on its own, so that training rarely sees
     * the subtypes that production uses, and the secondary monitor map would be slow for them. A
     * type is kept when it is one of these or a subtype of one. Other runtime locks are not listed
     * because they are taken once for lazy initialization (for example
     * {@code Target_java_util_ListResourceBundle_SubstituteLoadLookup}, {@code ProviderConfig},
     * {@code JarModuleReader}), on the types that always keep a field
     * ({@code MultiThreadedMonitorSupport.FORCE_MONITOR_SLOT_TYPES}: Thread, Object and others) or
     * on {@code Class} objects.
     * <ul>
     * <li>{@code Throwable}: {@code Target_java_lang_Throwable.fillInStackTrace(int)} runs
     * {@code synchronized (this)} for every exception that is created.</li>
     * </ul>
     * Class loaders are not listed: a class loader that training never locked loses its field like
     * any other type.
     */
    static final List<String> RUNTIME_LOCKED_SUPERTYPES = List.of("java.lang.Throwable");

    private final Set<String> observedTypeDescriptors;
    private final long recordedEvents;
    private int synchronizedTypes;
    private int retainedTypes;
    private final List<String> runtimeLockedTypeNames = new ArrayList<>();
    private final List<String> omittedTypeNames = new ArrayList<>();

    MonitorProfiledTypes(Set<String> observedTypeDescriptors, long recordedEvents) {
        this.observedTypeDescriptors = Set.copyOf(observedTypeDescriptors);
        this.recordedEvents = recordedEvents;
    }

    /**
     * Whether {@code type} is one of {@link #RUNTIME_LOCKED_SUPERTYPES} or a subtype of one.
     */
    static boolean isLockedByRuntime(ResolvedJavaType type) {
        for (ResolvedJavaType current = type; current != null; current = current.getSuperclass()) {
            if (RUNTIME_LOCKED_SUPERTYPES.contains(current.toJavaName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code type} keeps its inline monitor field: when the runtime locks it itself, or
     * when training observed it. The profile names types by JVM descriptor, the form
     * {@link ResolvedJavaType#getName()} returns.
     */
    public boolean retainMonitorField(ResolvedJavaType type) {
        if (isLockedByRuntime(type)) {
            synchronizedTypes++;
            retainedTypes++;
            runtimeLockedTypeNames.add(type.toJavaName());
            return true;
        }
        return retainMonitorField(type.getName(), type.toJavaName());
    }

    boolean retainMonitorField(String typeDescriptor) {
        return retainMonitorField(typeDescriptor, typeDescriptor);
    }

    private boolean retainMonitorField(String typeDescriptor, String typeName) {
        synchronizedTypes++;
        if (observedTypeDescriptors.contains(typeDescriptor)) {
            retainedTypes++;
            return true;
        }
        omittedTypeNames.add(typeName);
        return false;
    }

    int observedTypes() {
        return observedTypeDescriptors.size();
    }

    long recordedEvents() {
        return recordedEvents;
    }

    int synchronizedTypes() {
        return synchronizedTypes;
    }

    int retainedTypes() {
        return retainedTypes;
    }

    int omittedTypes() {
        return synchronizedTypes - retainedTypes;
    }

    /** The number of types that kept their field because the runtime locks them. */
    int runtimeLockedTypes() {
        return runtimeLockedTypeNames.size();
    }

    /** The names of the types that kept their field because the runtime locks them, sorted. */
    List<String> runtimeLockedTypeNames() {
        return runtimeLockedTypeNames.stream().sorted().toList();
    }

    /** The names of the types that lost their field, sorted. */
    List<String> omittedTypeNames() {
        return omittedTypeNames.stream().sorted().toList();
    }
}
