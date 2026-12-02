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

import com.oracle.svm.core.ParsingReason;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.guest.staging.core.UnmanagedMemoryUtil;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.option.HostedOptionValues;

import jdk.graal.compiler.core.common.memory.BarrierType;
import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.IntegerConvertNode;
import jdk.graal.compiler.nodes.calc.UnsignedDivNode;
import jdk.graal.compiler.nodes.extended.BranchProbabilityNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration.Plugins;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugin.RequiredInvocationPlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins.Registration;
import jdk.graal.compiler.nodes.memory.MemoryAnchorNode;
import jdk.graal.compiler.nodes.memory.address.OffsetAddressNode;
import jdk.graal.compiler.nodes.spi.LoweringProvider;
import jdk.graal.compiler.phases.util.Providers;
import jdk.graal.compiler.replacements.InvocationPluginHelper;
import jdk.graal.compiler.vector.architecture.VectorArchitecture;
import jdk.graal.compiler.vector.architecture.VectorLoweringProvider;
import jdk.graal.compiler.vector.nodes.consumer.VectorWriteNode;
import jdk.graal.compiler.vector.nodes.producer.FillVectorNode;
import jdk.graal.compiler.vector.replacements.VectorIntrinsics;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaMethod;

@AutomaticallyRegisteredFeature
@Platforms(InternalPlatform.NATIVE_ONLY.class)
class MemoryFillPluginsFeature implements InternalFeature {
    @Override
    public void registerInvocationPlugins(Providers providers, Plugins plugins, ParsingReason reason) {
        if (!(reason.isForHosted() && (SubstrateOptions.useEconomyCompilerConfig() || SubstrateOptions.useCodeSizeCompilerConfig()))) {
            boolean hosted = reason.isForHosted();
            if (haveVectorization(providers, hosted)) {
                registerVectorPlugins(new Registration(plugins.getInvocationPlugins(), UnmanagedMemoryUtil.class), hosted);
            }
        }
    }

    private static boolean haveVectorization(Providers providers, boolean hosted) {
        if (!hosted) {
            /*
             * For runtime compilations, don't decide at image build time. Instead, assume
             * optimistically that vectorization will be available, and do the actual check at
             * runtime.
             */
            return true;
        }
        if (VectorIntrinsics.Options.Vectorization.getValue(HostedOptionValues.singleton().get())) {
            LoweringProvider lowerer = providers.getLowerer();
            if (lowerer instanceof VectorLoweringProvider) {
                VectorArchitecture arch = ((VectorLoweringProvider) lowerer).getVectorArchitecture();
                return arch.getMaxVectorLength(StampFactory.forKind(JavaKind.Long)) > 1;
            }
        }
        return false;
    }

    private static void registerVectorPlugins(Registration unmanagedMemUtil, boolean hosted) {
        unmanagedMemUtil.register(new RequiredInvocationPlugin("fill", Pointer.class, UnsignedWord.class, byte.class) {
            private static void buildByteFill(GraphBuilderContext b, ValueNode to, ValueNode size, ValueNode fillValue) {
                MemoryAnchorNode anchor = b.add(new MemoryAnchorNode(LocationIdentity.any()));
                OffsetAddressNode start = b.add(OffsetAddressNode.create(to));
                // The value is passed in as an i32, but we want a byte.
                ValueNode byteValue = IntegerConvertNode.convert(fillValue, IntegerStamp.create(8), NodeView.DEFAULT);
                VectorWriteNode write = b.add(new VectorWriteNode(start, LocationIdentity.any(), new FillVectorNode(byteValue), size, 1, false, BarrierType.NONE));
                write.setLastLocationAccess(anchor);
            }

            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode to, ValueNode size, ValueNode fillValue) {
                if (hosted) {
                    buildByteFill(b, to, size, fillValue);
                } else if (b.canInvokeFallback()) {
                    try (InvocationPluginHelper helper = new InvocationPluginHelper(b, targetMethod)) {
                        helper.doFallbackIfNot(b.add(new HaveRuntimeVectorizationNode()), BranchProbabilityNode.SLOW_PATH_PROBABILITY);
                        buildByteFill(b, to, size, fillValue);
                        helper.emitFinalReturn(JavaKind.Void, null);
                    }
                } else {
                    return false;
                }
                return true;
            }
        });

        unmanagedMemUtil.register(new RequiredInvocationPlugin("fillLongs", Pointer.class, UnsignedWord.class, long.class) {
            private static void buildLongFill(GraphBuilderContext b, ValueNode to, ValueNode size, ValueNode longValue) {
                MemoryAnchorNode anchor = b.add(new MemoryAnchorNode(LocationIdentity.any()));
                OffsetAddressNode start = b.add(OffsetAddressNode.create(to));
                ValueNode length = b.add(UnsignedDivNode.create(size, ConstantNode.forLong(Long.BYTES), null, NodeView.DEFAULT));
                VectorWriteNode write = b.add(new VectorWriteNode(start, LocationIdentity.any(), new FillVectorNode(longValue), length, 8, false, BarrierType.NONE));
                write.setLastLocationAccess(anchor);
            }

            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode to, ValueNode size, ValueNode longValue) {
                if (hosted) {
                    buildLongFill(b, to, size, longValue);
                } else if (b.canInvokeFallback()) {
                    try (InvocationPluginHelper helper = new InvocationPluginHelper(b, targetMethod)) {
                        helper.doFallbackIfNot(b.add(new HaveRuntimeVectorizationNode()), BranchProbabilityNode.SLOW_PATH_PROBABILITY);
                        buildLongFill(b, to, size, longValue);
                        helper.emitFinalReturn(JavaKind.Void, null);
                    }
                } else {
                    return false;
                }
                return true;
            }
        });
    }
}
