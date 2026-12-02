/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.copying;

import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.impl.InternalPlatform;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;

import com.oracle.svm.core.JavaMemoryUtil;
import com.oracle.svm.core.ParsingReason;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.guest.staging.core.UnmanagedMemoryUtil;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;

import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.UnsignedDivNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration.Plugins;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugin.RequiredInvocationPlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins.Registration;
import jdk.graal.compiler.phases.util.Providers;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaMethod;

@AutomaticallyRegisteredFeature
@Platforms(InternalPlatform.NATIVE_ONLY.class)
class MemoryCopyPluginsFeature implements InternalFeature {
    @Override
    public void registerInvocationPlugins(Providers providers, Plugins plugins, ParsingReason reason) {
        if (!(reason.isForHosted() && (SubstrateOptions.useEconomyCompilerConfig() || SubstrateOptions.useCodeSizeCompilerConfig()))) {
            if (!SubstrateOptions.useLLVMBackend()) {
                Registration unmanagedMemUtil = new Registration(plugins.getInvocationPlugins(), UnmanagedMemoryUtil.class);
                Registration javaMemUtil = new Registration(plugins.getInvocationPlugins(), JavaMemoryUtil.class);
                registerRawCopyPlugins(unmanagedMemUtil, javaMemUtil);
            }
        }
    }

    private static void registerRawCopyPlugins(Registration unmanagedMemUtil, Registration javaMemUtil) {
        registerPointerCopy(unmanagedMemUtil, "copy0", JavaKind.Byte, false);
        registerPointerCopy(unmanagedMemUtil, "copyForward", JavaKind.Byte, true);
        registerPointerCopy(unmanagedMemUtil, "copyBackward", JavaKind.Byte, false);
        registerPointerCopy(unmanagedMemUtil, "copyLongsForward", JavaKind.Long, true);
        registerPointerCopy(unmanagedMemUtil, "copyWordsForward", SubstrateTarget.getWordKind(), true);
        registerPointerCopy(unmanagedMemUtil, "copyLongsBackward", JavaKind.Long, false);

        registerArrayCopy(javaMemUtil, "copyPrimitiveArrayForward", true, false);
        registerArrayCopy(javaMemUtil, "copyPrimitiveArrayBackward", false, false);
        registerArrayCopy(javaMemUtil, "copyReferencesForward", true, true);
        registerArrayCopy(javaMemUtil, "copyReferencesBackward", false, true);
    }

    private static void registerPointerCopy(Registration registration, String name, JavaKind elementKind, boolean disjoint) {
        registration.register(new RequiredInvocationPlugin(name, Pointer.class, Pointer.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode from, ValueNode to, ValueNode size) {
                ValueNode length = b.add(UnsignedDivNode.create(size, ConstantNode.forLong(elementKind.getByteCount()), null, NodeView.DEFAULT));
                b.add(new RawMemCopyNode(elementKind, disjoint, from, to, length, LocationIdentity.any()));
                return true;
            }
        });
    }

    private static void registerArrayCopy(Registration registration, String name, boolean disjoint, boolean isObject) {
        registration.register(new RequiredInvocationPlugin(name, Object.class, UnsignedWord.class, Object.class, UnsignedWord.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode from, ValueNode fromOffset, ValueNode to, ValueNode toOffset, ValueNode length) {
                b.add(new RawMemCopyCallNode(from, fromOffset, to, toOffset, length, disjoint, isObject));
                return true;
            }
        });
    }
}
