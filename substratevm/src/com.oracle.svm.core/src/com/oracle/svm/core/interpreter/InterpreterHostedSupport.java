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
package com.oracle.svm.core.interpreter;

import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.svm.core.code.FrameInfoEncoder;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.shared.util.VMError;

import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

public interface InterpreterHostedSupport {
    static InterpreterHostedSupport singleton() {
        VMError.guarantee(InterpreterSupport.isEnabled());
        return ImageSingletons.lookup(InterpreterHostedSupport.class);
    }

    /**
     * Creates the interpreter type associated with this {@link DynamicHub}, inheriting the declared
     * members of {@code type}.
     */
    ResolvedJavaType createInterpreterType(DynamicHub hub, ResolvedJavaType type);

    /**
     * Array index is the unique identifier (aka. "sourceMethodId") for a compiled method, where
     * index 0 means "unknown". This is used to build a mapping from compiled methods to interpreter
     * methods.
     */
    void buildMethodIdMapping(ResolvedJavaMethod[] encodedMethods);

    /**
     * Returns whether {@code method} is a bytecode-handler stub generated from a method annotated
     * with {@link jdk.graal.compiler.api.directives.BytecodeInterpreterDirectives.BytecodeInterpreterHandler}.
     * <p>
     * For details about generated handlers, see the
     * <a href="https://github.com/oracle/graal/blob/master/truffle/docs/OneCompilationPerBytecodeHandler.md">
     * One Compilation per Bytecode Handler documentation</a>.
     */
    boolean isInterpreterBytecodeHandlerStub(ResolvedJavaMethod method);

    /**
     * Returns the local and operand-stack retention policy for bytecode-handler stub frame chains.
     * Hosted compilation selects this policy only when deoptimization, debugging, and explicit
     * frame-information requirements permit pruning.
     */
    FrameInfoEncoder.ValueRetentionPolicy getBytecodeHandlerValueRetentionPolicy();
}
