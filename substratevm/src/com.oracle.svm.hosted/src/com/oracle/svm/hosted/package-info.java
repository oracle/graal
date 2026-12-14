/*
 * Copyright (c) 2019, 2019, Oracle and/or its affiliates. All rights reserved.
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

@Platforms(Platform.HOSTED_ONLY.class)
@GenerateAnnotationWrapper({
                CBitfield.class,
                CConstant.class,
                CContext.class,
                CEntryPointBuiltinImplementation.class,
                CEnum.class,
                CEnumConstant.class,
                CField.class,
                CFieldAddress.class,
                CFieldOffset.class,
                CFunctionOptions.class,
                CHeader.class,
                CLibrary.class,
                CPointerTo.class,
                CStruct.class,
                CTypedef.class,
                Contended.class,
                Delete.class,
                DeoptStub.class,
                ExcludeFromReferenceMap.class,
                Hybrid.class,
                InjectAccessors.class,
                LayeredFieldValue.class,
                LibCSpecific.class,
                NeverInlineTrivial.class,
                PodFactory.class,
                RawPointerTo.class,
                RawStructure.class,
                RestrictHeapAccess.class,
                SuppressSVMWarnings.class,
                UnknownObjectField.class,
                UnknownPrimitiveField.class,
})
package com.oracle.svm.hosted;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.c.CContext;
import org.graalvm.nativeimage.c.CHeader;
import org.graalvm.nativeimage.c.constant.CConstant;
import org.graalvm.nativeimage.c.constant.CEnum;
import org.graalvm.nativeimage.c.constant.CEnumConstant;
import org.graalvm.nativeimage.c.function.CLibrary;
import org.graalvm.nativeimage.c.struct.CBitfield;
import org.graalvm.nativeimage.c.struct.CField;
import org.graalvm.nativeimage.c.struct.CFieldAddress;
import org.graalvm.nativeimage.c.struct.CFieldOffset;
import org.graalvm.nativeimage.c.struct.CPointerTo;
import org.graalvm.nativeimage.c.struct.CStruct;
import org.graalvm.nativeimage.c.struct.RawPointerTo;
import org.graalvm.nativeimage.c.struct.RawStructure;
import org.graalvm.nativeimage.c.type.CTypedef;

import com.oracle.svm.common.annotation.GenerateAnnotationWrapper;
import com.oracle.svm.core.NeverInlineTrivial;
import com.oracle.svm.core.annotate.Delete;
import com.oracle.svm.core.annotate.InjectAccessors;
import com.oracle.svm.shared.c.libc.LibCSpecific;
import com.oracle.svm.jvmci.shared.meta.DeoptStub;
import com.oracle.svm.core.heap.ExcludeFromReferenceMap;
import com.oracle.svm.guest.staging.core.heap.Pod.RuntimeSupport.PodFactory;
import com.oracle.svm.guest.staging.hub.Hybrid;
import com.oracle.svm.guest.staging.layered.LayeredFieldValue;
import com.oracle.svm.guest.staging.c.function.CEntryPointBuiltins.CEntryPointBuiltinImplementation;
import com.oracle.svm.guest.staging.c.function.CFunctionOptions;
import com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess;
import com.oracle.svm.guest.staging.core.heap.UnknownObjectField;
import com.oracle.svm.guest.staging.core.heap.UnknownPrimitiveField;

import jdk.graal.compiler.core.common.SuppressSVMWarnings;
import jdk.internal.vm.annotation.Contended;
