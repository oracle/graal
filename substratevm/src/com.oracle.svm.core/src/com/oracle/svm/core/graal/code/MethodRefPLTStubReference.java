/*
 * Copyright (c) 2023, 2024, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.code;

import java.util.Objects;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.guest.staging.meta.MethodRef;

import jdk.vm.ci.code.site.Reference;

/** Explicit reference to the stable PLT-stub address of a method. */
@Platforms(Platform.HOSTED_ONLY.class)
public final class MethodRefPLTStubReference extends Reference {
    private final MethodRef methodRef;

    public MethodRefPLTStubReference(MethodRef methodRef) {
        assert methodRef.permitsRewriteToPLT();
        this.methodRef = Objects.requireNonNull(methodRef);
    }

    public MethodRef getMethodRef() {
        return methodRef;
    }

    @Override
    public boolean equals(Object obj) {
        return obj == this || obj instanceof MethodRefPLTStubReference that && MethodRefSupport.getMethod(methodRef).equals(MethodRefSupport.getMethod(that.methodRef));
    }

    @Override
    public int hashCode() {
        return MethodRefSupport.getMethod(methodRef).hashCode();
    }
}
