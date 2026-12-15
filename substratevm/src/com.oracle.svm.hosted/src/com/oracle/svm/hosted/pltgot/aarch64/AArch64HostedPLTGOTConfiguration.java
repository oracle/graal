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
package com.oracle.svm.hosted.pltgot.aarch64;

import java.lang.reflect.Method;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.core.aarch64.SubstrateAArch64MacroAssembler;
import com.oracle.svm.core.pltgot.aarch64.AArch64ExitMethodAddressResolutionOp;
import com.oracle.svm.core.pltgot.aarch64.AArch64MethodAddressResolutionDispatcher;
import com.oracle.svm.hosted.pltgot.HostedPLTGOTConfiguration;
import com.oracle.svm.hosted.pltgot.PLTStubGenerator;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.DisallowLayered;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.ReflectionUtil;

import jdk.graal.compiler.lir.LIRInstruction;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.code.RegisterConfig;
import jdk.vm.ci.code.RegisterValue;

@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class, other = DisallowLayered.class)
public final class AArch64HostedPLTGOTConfiguration extends HostedPLTGOTConfiguration {

    @Override
    public Method getArchSpecificResolverAsMethod() {
        return ReflectionUtil.lookupMethod(AArch64MethodAddressResolutionDispatcher.class, "resolveMethodAddress");
    }

    @Override
    public PLTStubGenerator createArchSpecificPLTStubGenerator() {
        return new AArch64PLTStubGenerator();
    }

    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public Register getExitMethodAddressResolutionRegister(RegisterConfig registerConfig) {
        return SubstrateAArch64MacroAssembler.scratch2;
    }

    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public LIRInstruction createExitMethodAddressResolutionOp(RegisterValue exitThroughRegisterValue) {
        return new AArch64ExitMethodAddressResolutionOp(exitThroughRegisterValue);
    }

    @Override
    public Register getGOTPassingRegister(RegisterConfig registerConfig) {
        throw new UnsupportedOperationException("AArch64 passes GOT entries via (unused) deopt frame handle slot.");
    }
}
