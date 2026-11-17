/*
 * Copyright (c) 2021, 2021, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.heap;

import java.util.function.Consumer;

import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.graal.pointsto.BigBang;
import com.oracle.graal.pointsto.ObjectScanner.ScanReason;
import com.oracle.graal.pointsto.ObjectScanningObserver;
import com.oracle.graal.pointsto.heap.HostedValuesProvider;
import com.oracle.graal.pointsto.heap.ImageHeap;
import com.oracle.graal.pointsto.heap.ImageHeapConstant;
import com.oracle.graal.pointsto.heap.ImageHeapScanner;
import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.graal.pointsto.meta.AnalysisMetaAccess;
import com.oracle.graal.pointsto.util.CompletionExecutor;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.hosted.ameta.AnalysisConstantReflectionProvider;
import com.oracle.svm.hosted.ameta.FieldValueInterceptionSupport;
import com.oracle.svm.hosted.reflect.ReflectionHostedSupport;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.OriginalClassProvider;

import jdk.graal.compiler.api.replacements.SnippetReflectionProvider;
import jdk.vm.ci.meta.ConstantReflectionProvider;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaType;

public class SVMImageHeapScanner extends ImageHeapScanner {

    private final ResolvedJavaType economicMapImplType;
    private final ResolvedJavaField economicMapImplEntriesField;
    private final ResolvedJavaField economicMapImplHashArrayField;
    private final ResolvedJavaField economicMapImplTotalEntriesField;
    private final ResolvedJavaField economicMapImplDeletedEntriesField;
    private final ReflectionHostedSupport reflectionSupport;
    private final FieldValueInterceptionSupport fieldValueInterceptionSupport;

    @SuppressWarnings("this-escape")
    public SVMImageHeapScanner(BigBang bb, ImageHeap imageHeap, AnalysisMetaAccess metaAccess, SnippetReflectionProvider snippetReflection,
                    ConstantReflectionProvider aConstantReflection, ObjectScanningObserver aScanningObserver, HostedValuesProvider hostedValuesProvider) {
        super(bb, imageHeap, metaAccess, snippetReflection, aConstantReflection, aScanningObserver, hostedValuesProvider);
        economicMapImplType = GuestAccess.get().lookupType("org.graalvm.collections.EconomicMapImpl");
        economicMapImplEntriesField = JVMCIReflectionUtil.getUniqueDeclaredField(economicMapImplType, "entries");
        economicMapImplHashArrayField = JVMCIReflectionUtil.getUniqueDeclaredField(economicMapImplType, "hashArray");
        economicMapImplTotalEntriesField = JVMCIReflectionUtil.getUniqueDeclaredField(economicMapImplType, "totalEntries");
        economicMapImplDeletedEntriesField = JVMCIReflectionUtil.getUniqueDeclaredField(economicMapImplType, "deletedEntries");
        reflectionSupport = ImageSingletons.lookup(ReflectionHostedSupport.class);
        fieldValueInterceptionSupport = FieldValueInterceptionSupport.singleton();
    }

    @Override
    protected ImageHeapConstant getOrCreateImageHeapConstant(JavaConstant javaConstant, ScanReason reason) {
        return super.getOrCreateImageHeapConstant(javaConstant, reason);
    }

    @Override
    public boolean isValueAvailable(AnalysisField field, JavaConstant receiver) {
        return fieldValueInterceptionSupport.isValueAvailable(field, receiver);
    }

    /**
     * Redirect static field reading through the {@link AnalysisConstantReflectionProvider}. This
     * provider first checks if a value for the field is available from the simulated-values
     * registry. If not, it reads from the shadow heap.
     */
    @Override
    public JavaConstant readStaticFieldValue(AnalysisField field) {
        AnalysisConstantReflectionProvider aConstantReflection = (AnalysisConstantReflectionProvider) this.constantReflection;
        return aConstantReflection.readValue(field, null, true, true);
    }

    @Override
    protected void rescanEconomicMap(JavaConstant map, ScanReason reason) {
        super.rescanEconomicMap(map, reason);
        /* Make sure any EconomicMapImpl$CollisionLink objects are scanned. */
        ResolvedJavaType mapType = GuestAccess.get().getProviders().getMetaAccess().lookupJavaType(map);
        if (economicMapImplType.equals(mapType)) {
            rescanFieldConstant(map, economicMapImplEntriesField, reason);
            rescanFieldConstant(map, economicMapImplHashArrayField, reason);
            rescanFieldConstant(map, economicMapImplTotalEntriesField, reason);
            rescanFieldConstant(map, economicMapImplDeletedEntriesField, reason);
        }
    }

    @Override
    protected void onObjectReachable(ImageHeapConstant imageHeapConstant, ScanReason reason, Consumer<ScanReason> onAnalysisModified) {
        super.onObjectReachable(imageHeapConstant, reason, onAnalysisModified);
        JavaConstant hostedObject = imageHeapConstant.getHostedObject();
        if (hostedObject == null) {
            return;
        }
        ResolvedJavaType type = OriginalClassProvider.getOriginalType(imageHeapConstant.getType());
        var elements = GuestAccess.elements();
        if (elements.java_lang_reflect_Field.isAssignableFrom(type)) {
            reflectionSupport.registerHeapReflectionField(hostedObject, reason);
        } else if (elements.java_lang_reflect_Executable.isAssignableFrom(type)) {
            reflectionSupport.registerHeapReflectionExecutable(hostedObject, reason);
        } else if (snippetReflection.asObject(Object.class, imageHeapConstant) instanceof DynamicHub hub) {
            // GR-78110: avoid unwrapping the constant once DynamicHub is guest-visible.
            reflectionSupport.registerHeapDynamicHub(hub, reason);
        }
    }

    @Override
    protected void maybeRunInExecutor(CompletionExecutor.DebugContextRunnable task) {
        if (BuildPhaseProvider.isAnalysisStarted()) {
            super.maybeRunInExecutor(task);
        } else {
            /*
             * Before the analysis is started post all scanning tasks to the executor. They will be
             * executed after the analysis starts.
             */
            bb.postTask(task);
        }
    }
}
