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
package com.oracle.svm.core.jfr;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.hosted.FieldValueTransformer;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.TargetClass;

@TargetClass(className = "jdk.jfr.internal.PlatformEventType", onlyWith = HasJfrSupport.class)
final class Target_jdk_jfr_internal_PlatformEventType {
    /** See {@link NoStackFilterTransformer}. */
    @Alias @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.Custom, declClass = NoStackFilterTransformer.class) //
    private long startFilterId;
}

/**
 * Stack filters are not supported at run time, see
 * {@link Target_jdk_jfr_internal_JVM#registerStackFilter}. The id refers to a filter in the host VM
 * and depends on the order in which the image builder registered the events, so it must not end up
 * in the image heap.
 */
@Platforms(Platform.HOSTED_ONLY.class)
final class NoStackFilterTransformer implements FieldValueTransformer {
    private static final long NO_STACK_FILTER = -1;

    @Override
    public Object transform(Object receiver, Object originalValue) {
        return NO_STACK_FILTER;
    }
}
