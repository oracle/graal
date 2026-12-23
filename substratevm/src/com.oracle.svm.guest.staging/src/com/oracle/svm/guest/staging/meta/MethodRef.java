/*
 * Copyright (c) 2025, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.guest.staging.meta;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.word.WordBase;

/**
 * A reference to a method target. Subtypes are instantiated for specific target methods during the
 * image build and embedded in image heap objects, for example, in dispatch tables, or wrapped in
 * compiler constants.
 *
 * When a target method call is redirected through PLT/GOT (if it {@link MethodRef#permitsRewriteToPLT()}),
 * the address or offset refers to a PLT stub instead of the target method's code.
 * On the first call, the PLT stub calls the method resolver (unless the target was marked for direct initialization),
 * which may update the GOT entry so that future calls bypass the resolver.
 * The reference itself always refers to the PLT stub.
 * See {@code com.oracle.svm.core.pltgot.MethodAddressResolver} for more information on method resolution.
 *
 * Instances are created and their target methods resolved through
 * {@code com.oracle.svm.core.meta.MethodRefSupport} at image build time.
 */
public interface MethodRef extends WordBase {
    @Platforms(Platform.HOSTED_ONLY.class)
    boolean permitsRewriteToPLT();
}
