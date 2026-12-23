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
package com.oracle.svm.test.junit.hosted;

import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.interpreter.ristretto.OSRTransferStackVerifier;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.test.GraalCompilerTest;

public class OSRTransferStackVerifierTest extends GraalCompilerTest {
    @Test
    public void rejectsExtraOutOfLineFrame() {
        var transfer = getResolvedJavaMethod("transfer");
        var prepare = getResolvedJavaMethod("prepare");
        var extraHelper = getResolvedJavaMethod("extraHelper");
        var leaveStub = getResolvedJavaMethod("leaveStub");

        var transferCode = new CompilationResult("transfer");
        transferCode.setTotalFrameSize(128); // Already live when checking headroom.
        transferCode.recordCall(0, 4, prepare, null, true);
        var prepareCode = new CompilationResult("prepare");
        prepareCode.setTotalFrameSize(16);
        prepareCode.recordCall(0, 4, leaveStub, null, true);
        var leaveStubCode = new CompilationResult("leaveStub");
        leaveStubCode.setTotalFrameSize(32);
        int budget = 48;
        OSRTransferStackVerifier.verify(transfer, leaveStub, budget, Map.of(transfer, transferCode, prepare, prepareCode, leaveStub, leaveStubCode)::get);

        var changedPrepareCode = new CompilationResult("prepare with an out-of-line helper");
        changedPrepareCode.setTotalFrameSize(16);
        changedPrepareCode.recordCall(0, 4, extraHelper, null, true);
        var extraHelperCode = new CompilationResult("extraHelper");
        extraHelperCode.setTotalFrameSize(16);
        extraHelperCode.recordCall(0, 4, leaveStub, null, true);
        var compilations = Map.of(transfer, transferCode, prepare, changedPrepareCode, extraHelper, extraHelperCode, leaveStub, leaveStubCode);

        var error = Assert.assertThrows(VMError.HostedError.class, () -> OSRTransferStackVerifier.verify(transfer, leaveStub, budget, compilations::get));
        Assert.assertTrue(error.getMessage(), error.getMessage().contains("exceeds its fixed stack budget by 16 bytes"));
        Assert.assertTrue(error.getMessage(), error.getMessage().contains("extraHelper"));
    }

    @Test
    public void rejectsUnresolvedLeaveStubCall() {
        var transfer = getResolvedJavaMethod("transfer");
        var leaveStub = getResolvedJavaMethod("leaveStub");
        var transferCode = new CompilationResult("transfer");
        transferCode.setTotalFrameSize(16);
        transferCode.recordCall(0, 4, leaveStub, null, true);
        var leaveStubCode = new CompilationResult("leaveStub");
        leaveStubCode.setTotalFrameSize(32);
        leaveStubCode.recordCall(8, 4, null, null, false);
        var compilations = Map.of(transfer, transferCode, leaveStub, leaveStubCode);

        var error = Assert.assertThrows(VMError.HostedError.class, () -> OSRTransferStackVerifier.verify(transfer, leaveStub, 32, compilations::get));
        Assert.assertTrue(error.getMessage(), error.getMessage().contains("Unresolved call in the OSR transfer path"));
        Assert.assertTrue(error.getMessage(), error.getMessage().contains("leaveStub"));
    }

    public static void transfer() {
    }

    public static void prepare() {
    }

    public static void extraHelper() {
    }

    public static void leaveStub() {
    }
}
