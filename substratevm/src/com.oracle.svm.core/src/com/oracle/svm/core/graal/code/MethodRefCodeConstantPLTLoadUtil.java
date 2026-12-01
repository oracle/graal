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
package com.oracle.svm.core.graal.code;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.core.meta.SubstrateMethodRefConstant;
import com.oracle.svm.core.pltgot.PLTGOTConfiguration;
import com.oracle.svm.guest.staging.meta.MethodRef;
import com.oracle.svm.jvmci.shared.meta.SharedMethod;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;

public final class MethodRefCodeConstantPLTLoadUtil {
    private MethodRefCodeConstantPLTLoadUtil() {
    }

    /**
     * For a method-reference constant in compiled code, determines whether to load the target's
     * PLT-stub address instead of its entry address. If this method returns {@code true}, it also
     * reserves a GOT entry for the target.
     *
     * This path embeds PLT-stub offsets relative to the code base register. This avoids linker
     * relocations for these references, but requires relative code pointers.
     */
    public static boolean shouldLoadPLTStubRelativeToCodeBase(SharedMethod compilationRoot, SubstrateMethodRefConstant targetMethodConstant) {
        if (!SubstrateUtil.HOSTED) {
            throw VMError.shouldNotReachHere("Method reference constants must not be emitted for runtime-compiled code.");
        }
        MethodRef methodRef = targetMethodConstant.getMethodRef();
        if (!methodRef.permitsRewriteToPLT()) {
            return false;
        }
        if (!PLTGOTConfiguration.isEnabled()) {
            return false;
        }
        if (!SubstrateOptions.useRelativeCodePointers()) {
            return false;
        }
        PLTGOTConfiguration configuration = PLTGOTConfiguration.singleton();
        SharedMethod target = (SharedMethod) MethodRefSupport.getMethod(methodRef);
        if (!configuration.shouldCallViaPLTGOT(compilationRoot, target)) {
            return false;
        }
        configuration.getOrAddMethodGOTEntry(target);
        return true;
    }
}
