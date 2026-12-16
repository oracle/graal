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
package com.oracle.svm.interpreter;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.word.Pointer;

import com.oracle.svm.core.code.FrameInfoQueryResult.ValueInfo;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.Uninterruptible;

import jdk.graal.compiler.api.replacements.Fold;

/** Representation selection and physical-root decoding shared by interpreter entry and stack walking. */
public interface InterpreterFrameAccess {
    @Fold
    static InterpreterFrameAccess singleton() {
        return ImageSingletons.lookup(InterpreterFrameAccess.class);
    }

    InterpreterFrame create(InterpreterResolvedJavaMethod method, Object[] arguments);

    @AlwaysInline("Select execution storage without another call boundary")
    default InterpreterFrame createForExecution(InterpreterResolvedJavaMethod method, Object[] arguments) {
        return create(method, arguments);
    }

    /** Proves the concrete type selected by the handler expansion configuration. */
    InterpreterFrame castForExecution(InterpreterFrame frame);

    /**
     * Decodes a frame using its representation's root convention. Capture can occur while a stored
     * continuation must not move, so implementations must not allocate or introduce a safepoint.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    InterpreterFrame readFrame(Pointer sp, ValueInfo valueInfo);
}
