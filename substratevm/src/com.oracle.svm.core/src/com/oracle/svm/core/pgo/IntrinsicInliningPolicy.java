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
package com.oracle.svm.core.pgo;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.replacements.StringLatin1InflateNode;
import jdk.graal.compiler.replacements.StringUTF16CompressNode;
import jdk.graal.compiler.replacements.nodes.ArrayCompareToNode;
import jdk.graal.compiler.replacements.nodes.ArrayCopyWithConversionsNode;
import jdk.graal.compiler.replacements.nodes.ArrayCopyWithConversionsSingleKillNode;
import jdk.graal.compiler.replacements.nodes.ArrayEqualsNode;
import jdk.graal.compiler.replacements.nodes.ArrayFillNode;
import jdk.graal.compiler.replacements.nodes.ArrayIndexOfNode;
import jdk.graal.compiler.replacements.nodes.ArrayRegionCompareToNode;
import jdk.graal.compiler.replacements.nodes.ArrayRegionEqualsNode;
import jdk.graal.compiler.replacements.nodes.ArrayRegionEqualsWithMaskNode;
import jdk.graal.compiler.replacements.nodes.CalcStringAttributesNode;
import jdk.graal.compiler.replacements.nodes.CountPositivesNode;
import jdk.graal.compiler.replacements.nodes.EncodeArrayNode;
import jdk.graal.compiler.replacements.nodes.IndexOfZeroNode;
import jdk.graal.compiler.replacements.nodes.StringCodepointIndexToByteIndexNode;
import jdk.graal.compiler.replacements.nodes.VectorizedHashCodeNode;
import jdk.graal.compiler.replacements.nodes.VectorizedMismatchNode;
import jdk.vm.ci.aarch64.AArch64;
import jdk.vm.ci.code.Architecture;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * Decides, per compilation root, whether array and string intrinsics (indexOf, equals, hashCode,
 * compress, inflate, ...) are emitted inline or as calls to the shared stubs. The stubs keep the
 * image small; inline code saves the call and the stub prologue, which dominates on short arrays.
 * Registered as an image singleton by a profile-aware feature.
 */
@Platforms(Platform.HOSTED_ONLY.class)
public interface IntrinsicInliningPolicy {
    /**
     * Whether {@code intrinsic}, a stub intrinsic node in {@code compilationRoot}, is emitted
     * inline instead of called. {@link #emitInline} calls it only for the nodes that
     * {@link #isInlineable} accepts.
     */
    boolean emitIntrinsicsInline(ResolvedJavaMethod compilationRoot, ValueNode intrinsic);

    /**
     * The one rule of both backends: whether {@code intrinsic} is emitted inline in
     * {@code compilationRoot}. It is, if {@link #isInlineable} accepts the node and the registered
     * policy, if any, selects the root.
     */
    static boolean emitInline(ValueNode intrinsic, Architecture arch, ResolvedJavaMethod compilationRoot) {
        return isInlineable(intrinsic, arch) && ImageSingletons.contains(IntrinsicInliningPolicy.class) &&
                        ImageSingletons.lookup(IntrinsicInliningPolicy.class).emitIntrinsicsInline(compilationRoot, intrinsic);
    }

    /**
     * The stub intrinsics whose inline code is small and fast on short inputs: the array and string
     * intrinsics. Each backend's LIR generator emits them inline, and a node exists only if the
     * image's target CPU features allow it (on AArch64, ASIMD for {@link ArrayIndexOfNode} and
     * {@link VectorizedHashCodeNode}). The inline code uses only the CPU features of the image's
     * static target, while the stub can also use features that it checks for at run time. So on a
     * static target below the features of an intrinsic, such as {@code -march=compatibility} for the
     * AVX intrinsics on AMD64, a hot root runs a scalar loop where the stub would run vector code.
     * All other stub intrinsics (crypto, digests, BigInteger, Base64, Kyber, Dilithium, ...) keep
     * calling their stub. {@link ArrayFillNode} exists only on AArch64, whose LIR generator emits it
     * inline; AMD64 has no such emitter.
     */
    static boolean isInlineable(ValueNode node, Architecture arch) {
        return node instanceof ArrayCompareToNode || node instanceof ArrayCopyWithConversionsNode || node instanceof ArrayCopyWithConversionsSingleKillNode ||
                        node instanceof ArrayEqualsNode || node instanceof ArrayIndexOfNode || node instanceof ArrayRegionCompareToNode || node instanceof ArrayRegionEqualsNode ||
                        node instanceof ArrayRegionEqualsWithMaskNode || node instanceof CalcStringAttributesNode || node instanceof CountPositivesNode || node instanceof EncodeArrayNode ||
                        node instanceof IndexOfZeroNode || node instanceof StringCodepointIndexToByteIndexNode || node instanceof StringLatin1InflateNode ||
                        node instanceof StringUTF16CompressNode || node instanceof VectorizedHashCodeNode || node instanceof VectorizedMismatchNode ||
                        (arch instanceof AArch64 && node instanceof ArrayFillNode);
    }
}
