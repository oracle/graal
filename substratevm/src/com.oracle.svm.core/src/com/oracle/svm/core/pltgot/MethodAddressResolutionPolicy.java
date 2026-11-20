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
package com.oracle.svm.core.pltgot;

import com.oracle.svm.core.graal.code.MethodRefCodeConstantPLTLoadUtil;
import com.oracle.svm.guest.staging.meta.MethodOffset;
import com.oracle.svm.guest.staging.meta.MethodPointer;
import com.oracle.svm.guest.staging.meta.MethodRef;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.jvmci.shared.meta.SharedMethod;

/**
 * Decides which calls and method references use PLT/GOT.
 */
@Platforms(Platform.HOSTED_ONLY.class)
public interface MethodAddressResolutionPolicy {
    /**
     * Decides whether (non-inlined) calls from the given compilation to the given target method should go through PLT/GOT.
     * This method is invoked on a case-by-case basis during method compilations.
     * For direct calls, it introduces a GOT entry and a PLT stub for the target method.
     * For virtual calls, this method is called separately for each implementation of the declared target.
     * Selected implementations receive GOT entries and PLT stubs, and their vtable entries point to those stubs.
     *
     * This method does not affect inlining decisions. Inlined calls do not go through PLT/GOT.
     * (However, see {@link MethodRefCodeConstantPLTLoadUtil} for particularities with inlining of virtual calls.)
     *
     * This method is also called for {@link MethodRef} constants in code if they can be rewritten to use PLT stubs.
     * This enables avoiding linker relocations, which, for example, is vital for code compression.
     */
    boolean shouldCallViaPLTGOT(SharedMethod compilationRoot, SharedMethod callee);

    /**
     * Decides whether {@linkplain MethodPointer method pointers} or {@linkplain MethodOffset method offsets}
     * on the image heap targeting the given method should be redirected through PLT/GOT.
     * This includes references stored in virtual dispatch tables (vtables), reflection accessors and JNI method metadata.
     * This method is invoked after compilations have finished to finalize populating the PLT/GOT.
     * No additional entries can be added afterward.
     * <em>However:</em> even if this method returns {@code false} for a specific method (or would do so),
     * a prior call to {@link #shouldCallViaPLTGOT(SharedMethod,SharedMethod)} can have added the method to PLT/GOT already.
     * In that case, image heap references that permit PLT rewriting ({@code permitsRewriteToPLT}) will be redirected.
     */
    boolean shouldRewriteImageHeapRefViaPLTGOT(SharedMethod callee);
}
