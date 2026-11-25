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
        unmanagedMemUtil.register(new RequiredInvocationPlugin("copyNonEqual", Pointer.class, Pointer.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode from, ValueNode to, ValueNode size) {
                b.add(new RawMemCopyNode(JavaKind.Byte, false, from, to, size, LocationIdentity.any()));
                return true;
            }
        });

        unmanagedMemUtil.register(new RequiredInvocationPlugin("copyForward", Pointer.class, Pointer.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode from, ValueNode to, ValueNode size) {
                b.add(new RawMemCopyNode(JavaKind.Byte, true, from, to, size, LocationIdentity.any()));
                return true;
            }
        });

        unmanagedMemUtil.register(new RequiredInvocationPlugin("copyBackward", Pointer.class, Pointer.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode from, ValueNode to, ValueNode size) {
                b.add(new RawMemCopyNode(JavaKind.Byte, false, from, to, size, LocationIdentity.any()));
                return true;
            }
        });

        unmanagedMemUtil.register(new RequiredInvocationPlugin("copyLongsForward", Pointer.class, Pointer.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode from, ValueNode to, ValueNode size) {
                UnsignedDivNode length = b.add(new UnsignedDivNode(size, ConstantNode.forLong(8), null));
                b.add(new RawMemCopyNode(JavaKind.Long, true, from, to, length, LocationIdentity.any()));
                return true;
            }
        });

        unmanagedMemUtil.register(new RequiredInvocationPlugin("copyWordsForward", Pointer.class, Pointer.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode from, ValueNode to, ValueNode size) {
                int wordSize = SubstrateTarget.getWordSize();
                assert wordSize == 8 || wordSize == 4;
                JavaKind javaKind = wordSize == 8 ? JavaKind.Long : JavaKind.Int;
                UnsignedDivNode length = b.add(new UnsignedDivNode(size, ConstantNode.forLong(wordSize), null));
                b.add(new RawMemCopyNode(javaKind, true, from, to, length, LocationIdentity.any()));
                return true;
            }
        });

        unmanagedMemUtil.register(new RequiredInvocationPlugin("copyLongsBackward", Pointer.class, Pointer.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode from, ValueNode to, ValueNode size) {
                UnsignedDivNode length = b.add(new UnsignedDivNode(size, ConstantNode.forLong(8), null));
                b.add(new RawMemCopyNode(JavaKind.Long, false, from, to, length, LocationIdentity.any()));
                return true;
            }
        });

        javaMemUtil.register(new RequiredInvocationPlugin("copyPrimitiveArrayForward", Object.class, UnsignedWord.class, Object.class, UnsignedWord.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode fromArray, ValueNode fromOffset, ValueNode toArray, ValueNode toOffset,
                            ValueNode size) {
                b.add(new RawMemCopyCallNode(fromArray, fromOffset, toArray, toOffset, size, LocationIdentity.any(), LocationIdentity.any(), true, false));
                return true;
            }
        });

        javaMemUtil.register(new RequiredInvocationPlugin("copyPrimitiveArrayBackward", Object.class, UnsignedWord.class, Object.class, UnsignedWord.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode fromArray, ValueNode fromOffset, ValueNode toArray, ValueNode toOffset,
                            ValueNode size) {
                b.add(new RawMemCopyCallNode(fromArray, fromOffset, toArray, toOffset, size, LocationIdentity.any(), LocationIdentity.any(), false, false));
                return true;
            }
        });

        javaMemUtil.register(new RequiredInvocationPlugin("copyReferencesForward", Object.class, UnsignedWord.class, Object.class, UnsignedWord.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode fromArray, ValueNode fromOffset, ValueNode toArray, ValueNode toOffset,
                            ValueNode size) {
                b.add(new RawMemCopyCallNode(fromArray, fromOffset, toArray, toOffset, size, LocationIdentity.any(), LocationIdentity.any(), true, true));
                return true;
            }
        });

        javaMemUtil.register(new RequiredInvocationPlugin("copyReferencesBackward", Object.class, UnsignedWord.class, Object.class, UnsignedWord.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode fromArray, ValueNode fromOffset, ValueNode toArray, ValueNode toOffset,
                            ValueNode size) {
                b.add(new RawMemCopyCallNode(fromArray, fromOffset, toArray, toOffset, size, LocationIdentity.any(), LocationIdentity.any(), false, true));
                return true;
            }
        });
    }
}
