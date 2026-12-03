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

import static jdk.graal.compiler.nodeinfo.NodeCycles.CYCLES_4;
import static jdk.graal.compiler.nodeinfo.NodeSize.SIZE_4;

import org.graalvm.nativeimage.Platform;

import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.cpufeature.RuntimeCPUFeatureCheck;
import com.oracle.svm.graal.RuntimeCPUFeatureRegion;
import com.oracle.svm.interpreter.metadata.profile.MethodProfile;
import com.oracle.svm.shared.AlwaysInline;

import jdk.graal.compiler.asm.amd64.AMD64Assembler;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.graph.Node.NodeIntrinsic;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.lir.amd64.AMD64Unary;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodes.FixedGlobalValueNumberable;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.spi.LIRLowerable;
import jdk.graal.compiler.nodes.spi.NodeLIRBuilderTool;
import jdk.vm.ci.amd64.AMD64;
import jdk.vm.ci.meta.JavaKind;

/** Hardware population count for profile rank, guarded for compatibility with older CPUs. */
public final class ProfileBitCountSupport {
    /**
     * Counts the set bits with an AMD64 POPCNT instruction. The caller must ensure that POPCNT is
     * enabled for the target CPU or enter a runtime-checked POPCNT feature region before calling.
     */
    @NodeIntrinsic(ProfileBitCountNode.class)
    static native int hardwareCount(long value);

    /** Fixed so the instruction cannot float out of its runtime-checked CPU feature region. */
    @NodeInfo(cycles = CYCLES_4, size = SIZE_4)
    public static final class ProfileBitCountNode extends FixedWithNextNode implements LIRLowerable, FixedGlobalValueNumberable {
        public static final NodeClass<ProfileBitCountNode> TYPE = NodeClass.create(ProfileBitCountNode.class);
        @Input private ValueNode value;

        public ProfileBitCountNode(ValueNode value) {
            super(TYPE, StampFactory.forInteger(JavaKind.Int, 0, 64));
            this.value = value;
        }

        @Override
        public void generate(NodeLIRBuilderTool builder) {
            var gen = builder.getLIRGeneratorTool();
            var result = gen.newVariable(gen.getLIRKind(stamp(NodeView.DEFAULT)));
            gen.append(new AMD64Unary.RMOp(AMD64Assembler.AMD64RMOp.POPCNT, AMD64Assembler.OperandSize.QWORD,
                            result, gen.asAllocatable(builder.operand(value))));
            builder.setResult(this, result);
        }
    }
}

@TargetClass(MethodProfile.class)
final class Target_com_oracle_svm_interpreter_metadata_profile_MethodProfile_ProfileBitCount {
    /**
     * Uses POPCNT for profile-rank lookup when the AMD64 target supports it. A feature known at
     * image build time folds the check away; otherwise the runtime check selects the guarded
     * instruction or the ordinary {@link Long#bitCount(long)} implementation. Other architectures
     * also use that implementation and its existing compiler intrinsic.
     */
    @Substitute
    @AlwaysInline("Select hardware population count only for profile rank")
    static int countProfileBits(long value) {
        if (Platform.includedIn(Platform.AMD64.class) && RuntimeCPUFeatureCheck.isSupported(AMD64.CPUFeature.POPCNT)) {
            RuntimeCPUFeatureRegion region = RuntimeCPUFeatureRegion.enter(AMD64.CPUFeature.POPCNT);
            try {
                return ProfileBitCountSupport.hardwareCount(value);
            } finally {
                region.leave();
            }
        }
        return Long.bitCount(value);
    }
}
