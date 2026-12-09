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
package com.oracle.svm.core.encoder;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * This interface provides hooks to encode the names of modules, packages, classes, source files,
 * methods, and fields. Encoding these symbols allows an implementation to control which names are
 * present in the image, as well as those included in stack traces and heap dumps. Type arguments
 * may be hosted or analysis wrappers around guest JVMCI types; implementations that need a
 * different representation should normalize them there.
 */
@Platforms(Platform.HOSTED_ONLY.class)
public interface SymbolEncoder {
    String encodeModule(String moduleName);

    String encodePackage(String packageName);

    String encodeClass(String className);

    String encodeSourceFile(String sourceFileName, ResolvedJavaType type);

    String encodeMethod(String methodName, ResolvedJavaType type);

    String encodeField(String fieldName, ResolvedJavaType type);

    @Fold
    static SymbolEncoder singleton() {
        return ImageSingletons.lookup(SymbolEncoder.class);
    }
}
