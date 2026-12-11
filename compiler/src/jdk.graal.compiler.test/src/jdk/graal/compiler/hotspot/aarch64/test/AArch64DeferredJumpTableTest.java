/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
 * Copyright (c) 2026, IBM Inc. All rights reserved.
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
package jdk.graal.compiler.hotspot.aarch64.test;

import static org.junit.Assume.assumeTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.asm.Label;
import jdk.graal.compiler.asm.aarch64.AArch64MacroAssembler;
import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.code.CompilationResult.JumpTable;
import jdk.graal.compiler.core.GraalCompiler;
import jdk.graal.compiler.core.aarch64.test.AArch64TestMacroAssembler;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.hotspot.aarch64.AArch64HotSpotBackend;
import jdk.graal.compiler.lir.aarch64.AArch64ControlFlow.RangeTableSwitchOp;
import jdk.graal.compiler.lir.asm.CompilationResultBuilder;
import jdk.graal.compiler.lir.asm.CompilationResultBuilderFactory;
import jdk.graal.compiler.lir.asm.EntryPointDecorator;
import jdk.graal.compiler.lir.gen.LIRGenerationResult;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.spi.CoreProviders;
import jdk.vm.ci.aarch64.AArch64;
import jdk.vm.ci.meta.ResolvedJavaMethod;

public class AArch64DeferredJumpTableTest extends GraalCompilerTest {
    private static final int ADR_RANGE = 1 << 20;
    private static volatile int sideEffect;

    public static int switchTargets(int key) {
        if (key != 0) {
            sideEffect = key;
        }
        return key;
    }

    @Test
    public void testDeferredTableAddressAndEntriesAfterRetry() {
        assumeTrue("requires the AArch64 HotSpot backend", getBackend() instanceof AArch64HotSpotBackend);
        List<Boolean> conservativeAttempts = new ArrayList<>();
        compileWithDecorator(new EntryPointDecorator() {
            @Override
            public void initialize(CoreProviders providers, LIRGenerationResult lirGenRes) {
            }

            @Override
            public void emitEntryPoint(CompilationResultBuilder crb, boolean beforeFrameSetup) {
                if (!beforeFrameSetup) {
                    return;
                }
                conservativeAttempts.add(crb.usesConservativeLabelRanges());
                AArch64MacroAssembler masm = (AArch64MacroAssembler) crb.asm;
                Label before = new Label();
                Label after = new Label();
                masm.bind(before);
                int pc = masm.position();
                RangeTableSwitchOp.emitJumpTable(crb, masm, AArch64.r1, AArch64.r0, 0, 1, Stream.of(before, after));
                for (int i = 0; i < ADR_RANGE; i += Integer.BYTES) {
                    masm.nop();
                }
                crb.getLIR().addSlowPath(null, () -> {
                    masm.bind(after);
                    List<JumpTable> tables = crb.compilationResult.getCodeAnnotations().stream().filter(JumpTable.class::isInstance).map(JumpTable.class::cast).toList();
                    Assert.assertEquals(1, tables.size());
                    JumpTable table = tables.get(0);
                    int tableStart = table.getPosition();
                    assertFarTableAddress(crb, pc, tableStart);

                    Assert.assertEquals(0, table.low);
                    Assert.assertEquals(1, table.high);
                    Assert.assertEquals(JumpTable.EntryFormat.OFFSET_ONLY, table.entryFormat);

                    // Each entry is a signed offset from the start of the table to its target.
                    Assert.assertEquals(before.position(), tableStart + masm.getInt(tableStart));
                    Assert.assertEquals(after.position(), tableStart + masm.getInt(tableStart + Integer.BYTES));
                });
            }
        });
        Assert.assertEquals(List.of(false, false), conservativeAttempts);
    }

    private static void assertFarTableAddress(CompilationResultBuilder crb, int pc, int tableStart) {
        int distance = tableStart - pc;
        Assert.assertTrue("test table must be beyond the reach of a single ADR", distance >= ADR_RANGE);

        // For this table, ADD covers whole 4 KiB steps and ADR covers the remaining bytes.
        int remainingBytes = distance % 4096;
        AArch64TestMacroAssembler expected = new AArch64TestMacroAssembler(crb.target);
        expected.adr(AArch64.r1, remainingBytes);
        expected.add(64, AArch64.r1, AArch64.r1, distance - remainingBytes);
        Assert.assertEquals("ADR", expected.getInt(0), crb.asm.getInt(pc));
        Assert.assertEquals("ADD", expected.getInt(Integer.BYTES), crb.asm.getInt(pc + Integer.BYTES));
    }

    private void compileWithDecorator(EntryPointDecorator decorator) {
        // Compile without installing: the decorator emits synthetic code.
        ResolvedJavaMethod method = getResolvedJavaMethod("switchTargets");
        StructuredGraph graph = parseForCompile(method);
        GraalCompiler.compile(new GraalCompiler.Request<>(graph, method, getProviders(), getBackend(), getDefaultGraphBuilderSuite(), getOptimisticOptimizations(),
                        graph.getProfilingInfo(), createSuites(graph.getOptions()), createLIRSuites(graph.getOptions()), new CompilationResult(graph.compilationId()),
                        CompilationResultBuilderFactory.Default, decorator, null, true));
    }
}
