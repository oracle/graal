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

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.jvmci.shared.meta.SharedMethod;
import com.oracle.svm.shared.util.SubstrateUtil;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.graal.compiler.lir.LIRInstruction;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.code.RegisterConfig;
import jdk.vm.ci.code.RegisterValue;

/**
 * Provides PLT/GOT code generation support to compiler backends. This class gives the backends
 * access to the hosted PLT/GOT configuration supplied by the image builder.
 */
public abstract class PLTGOTConfiguration {
    @Platforms(Platform.HOSTED_ONLY.class) //
    protected MethodAddressResolver methodAddressResolver;

    @Fold
    public static boolean isEnabled() {
        return ImageSingletons.contains(PLTGOTConfiguration.class);
    }

    @Fold
    public static PLTGOTConfiguration singleton() {
        return ImageSingletons.lookup(PLTGOTConfiguration.class);
    }

    @Fold
    public MethodAddressResolver getMethodAddressResolver() {
        return methodAddressResolver;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public abstract Register getExitMethodAddressResolutionRegister(RegisterConfig registerConfig);

    @Platforms(Platform.HOSTED_ONLY.class)
    public abstract LIRInstruction createExitMethodAddressResolutionOp(RegisterValue exitThroughRegisterValue);

    @Platforms(Platform.HOSTED_ONLY.class)
    public abstract MethodAddressResolutionPolicy getMethodAddressResolutionPolicy();

    public boolean shouldCallViaPLTGOT(SharedMethod compilationRoot, SharedMethod callee) {
        return SubstrateUtil.HOSTED && getMethodAddressResolutionPolicy().shouldCallViaPLTGOT(compilationRoot, callee);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public abstract int getOrAddMethodGOTEntry(SharedMethod method);
}
