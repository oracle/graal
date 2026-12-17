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

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.shared.util.ClassUtil;

import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.replacements.StringLatin1InflateNode;
import jdk.graal.compiler.replacements.StringUTF16CompressNode;
import jdk.graal.compiler.replacements.nodes.AESNode;
import jdk.graal.compiler.replacements.nodes.ArrayCompareToNode;
import jdk.graal.compiler.replacements.nodes.ArrayCopyWithConversionsNode;
import jdk.graal.compiler.replacements.nodes.ArrayCopyWithConversionsSingleKillNode;
import jdk.graal.compiler.replacements.nodes.ArrayEqualsNode;
import jdk.graal.compiler.replacements.nodes.ArrayFillNode;
import jdk.graal.compiler.replacements.nodes.ArrayIndexOfNode;
import jdk.graal.compiler.replacements.nodes.ArrayRegionCompareToNode;
import jdk.graal.compiler.replacements.nodes.ArrayRegionEqualsNode;
import jdk.graal.compiler.replacements.nodes.ArrayRegionEqualsWithMaskNode;
import jdk.graal.compiler.replacements.nodes.Base64DecodeBlockNode;
import jdk.graal.compiler.replacements.nodes.Base64EncodeBlockNode;
import jdk.graal.compiler.replacements.nodes.BigIntegerLeftShiftWorkerNode;
import jdk.graal.compiler.replacements.nodes.BigIntegerMontgomeryMultiplyNode;
import jdk.graal.compiler.replacements.nodes.BigIntegerMontgomerySquareNode;
import jdk.graal.compiler.replacements.nodes.BigIntegerMulAddNode;
import jdk.graal.compiler.replacements.nodes.BigIntegerMultiplyToLenNode;
import jdk.graal.compiler.replacements.nodes.BigIntegerRightShiftWorkerNode;
import jdk.graal.compiler.replacements.nodes.BigIntegerSquareToLenNode;
import jdk.graal.compiler.replacements.nodes.CRC32CUpdateBytesNode;
import jdk.graal.compiler.replacements.nodes.CRC32UpdateBytesNode;
import jdk.graal.compiler.replacements.nodes.CalcStringAttributesNode;
import jdk.graal.compiler.replacements.nodes.ChaCha20Node;
import jdk.graal.compiler.replacements.nodes.CipherBlockChainingAESNode;
import jdk.graal.compiler.replacements.nodes.CounterModeAESNode;
import jdk.graal.compiler.replacements.nodes.CountPositivesNode;
import jdk.graal.compiler.replacements.nodes.DilithiumNode;
import jdk.graal.compiler.replacements.nodes.ElectronicCodeBookAESNode;
import jdk.graal.compiler.replacements.nodes.EncodeArrayNode;
import jdk.graal.compiler.replacements.nodes.GaloisCounterModeAESNode;
import jdk.graal.compiler.replacements.nodes.GHASHProcessBlocksNode;
import jdk.graal.compiler.replacements.nodes.IndexOfZeroNode;
import jdk.graal.compiler.replacements.nodes.KyberNode;
import jdk.graal.compiler.replacements.nodes.MessageDigestNode;
import jdk.graal.compiler.replacements.nodes.Poly1305ProcessBlocksNode;
import jdk.graal.compiler.replacements.nodes.StringCodepointIndexToByteIndexNode;
import jdk.graal.compiler.replacements.nodes.VectorizedHashCodeNode;
import jdk.graal.compiler.replacements.nodes.VectorizedMismatchNode;
import jdk.vm.ci.aarch64.AArch64;
import jdk.vm.ci.amd64.AMD64;
import jdk.vm.ci.code.Architecture;

/**
 * The rule that both backends apply before they ask the profile whether a compilation root is hot:
 * only the array and string intrinsics are emitted inline, and {@link ArrayFillNode} only on
 * AArch64. The nodes are made without their constructors, as the rule looks at their classes only.
 */
public class IntrinsicInliningPolicyTest {

    private static final Architecture AARCH64 = new AArch64(EnumSet.of(AArch64.CPUFeature.ASIMD));
    private static final Architecture AMD64_ARCH = new AMD64(EnumSet.of(AMD64.CPUFeature.CX8, AMD64.CPUFeature.FXSR, AMD64.CPUFeature.MMX, AMD64.CPUFeature.SSE, AMD64.CPUFeature.SSE2));

    /** The 17 intrinsics that both backends emit inline. */
    private static final List<Class<? extends ValueNode>> ARRAY_AND_STRING = List.of(ArrayCompareToNode.class, ArrayCopyWithConversionsNode.class, ArrayCopyWithConversionsSingleKillNode.class,
                    ArrayEqualsNode.class, ArrayIndexOfNode.class, ArrayRegionCompareToNode.class, ArrayRegionEqualsNode.class, ArrayRegionEqualsWithMaskNode.class, CalcStringAttributesNode.class,
                    CountPositivesNode.class, EncodeArrayNode.class, IndexOfZeroNode.class, StringCodepointIndexToByteIndexNode.class, StringLatin1InflateNode.class, StringUTF16CompressNode.class,
                    VectorizedHashCodeNode.class, VectorizedMismatchNode.class);

    /**
     * Stub intrinsics that keep calling their stub on both backends: the AES modes, GHASH, the
     * digests, ChaCha20, Poly1305, the CRCs, Base64, the BigInteger helpers (multiply, square,
     * multiply-add, Montgomery, shifts), and every Kyber and Dilithium node.
     */
    private static final List<Class<? extends ValueNode>> OTHERS = othersWithNestedNodes(AESNode.class, CipherBlockChainingAESNode.class, CounterModeAESNode.class,
                    ElectronicCodeBookAESNode.class, GaloisCounterModeAESNode.class, GHASHProcessBlocksNode.class, CRC32UpdateBytesNode.class, CRC32CUpdateBytesNode.class,
                    Base64EncodeBlockNode.class, Base64DecodeBlockNode.class, BigIntegerMultiplyToLenNode.class, BigIntegerSquareToLenNode.class, BigIntegerMulAddNode.class,
                    BigIntegerMontgomeryMultiplyNode.class, BigIntegerMontgomerySquareNode.class, BigIntegerLeftShiftWorkerNode.class, BigIntegerRightShiftWorkerNode.class,
                    ChaCha20Node.class, Poly1305ProcessBlocksNode.class, MessageDigestNode.class, KyberNode.class, DilithiumNode.class);

    /** The given node classes that can be instantiated, and the concrete nested ones of each. */
    @SafeVarargs
    private static List<Class<? extends ValueNode>> othersWithNestedNodes(Class<? extends ValueNode>... classes) {
        List<Class<? extends ValueNode>> result = new ArrayList<>();
        for (Class<? extends ValueNode> nodeClass : classes) {
            if (!Modifier.isAbstract(nodeClass.getModifiers())) {
                result.add(nodeClass);
            }
            for (Class<?> nested : nodeClass.getDeclaredClasses()) {
                if (ValueNode.class.isAssignableFrom(nested) && !Modifier.isAbstract(nested.getModifiers())) {
                    result.add(nested.asSubclass(ValueNode.class));
                }
            }
        }
        return result;
    }

    private static ValueNode nodeOf(Class<? extends ValueNode> nodeClass) {
        try {
            Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return nodeClass.cast(((sun.misc.Unsafe) field.get(null)).allocateInstance(nodeClass));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void arrayAndStringIntrinsicsAreInlineableOnBothBackends() {
        Assert.assertEquals(17, ARRAY_AND_STRING.size());
        for (Class<? extends ValueNode> nodeClass : ARRAY_AND_STRING) {
            ValueNode node = nodeOf(nodeClass);
            Assert.assertTrue(ClassUtil.getUnqualifiedName(nodeClass) + " on AArch64", IntrinsicInliningPolicy.isInlineable(node, AARCH64));
            Assert.assertTrue(ClassUtil.getUnqualifiedName(nodeClass) + " on AMD64", IntrinsicInliningPolicy.isInlineable(node, AMD64_ARCH));
        }
    }

    @Test
    public void otherStubIntrinsicsKeepCallingTheirStub() {
        // Montgomery, mulAdd, Kyber and Dilithium are among them.
        Assert.assertTrue(OTHERS.contains(BigIntegerMontgomeryMultiplyNode.class));
        Assert.assertTrue(OTHERS.contains(BigIntegerMulAddNode.class));
        Assert.assertTrue(OTHERS.contains(KyberNode.KyberNttNode.class));
        Assert.assertTrue(OTHERS.stream().anyMatch(c -> c.getName().startsWith(DilithiumNode.class.getName() + "$")));
        for (Class<? extends ValueNode> nodeClass : OTHERS) {
            ValueNode node = nodeOf(nodeClass);
            Assert.assertFalse(ClassUtil.getUnqualifiedName(nodeClass) + " on AArch64", IntrinsicInliningPolicy.isInlineable(node, AARCH64));
            Assert.assertFalse(ClassUtil.getUnqualifiedName(nodeClass) + " on AMD64", IntrinsicInliningPolicy.isInlineable(node, AMD64_ARCH));
        }
    }

    @Test
    public void arrayFillIsInlineableOnAArch64Only() {
        ValueNode fill = nodeOf(ArrayFillNode.class);
        Assert.assertTrue(IntrinsicInliningPolicy.isInlineable(fill, AARCH64));
        Assert.assertFalse(IntrinsicInliningPolicy.isInlineable(fill, AMD64_ARCH));
    }
}
