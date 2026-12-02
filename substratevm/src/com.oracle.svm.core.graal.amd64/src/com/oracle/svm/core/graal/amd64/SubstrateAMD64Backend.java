/*
 * Copyright (c) 2012, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.amd64;

import static com.oracle.svm.core.graal.code.SubstrateBackend.SubstrateMarkId.PROLOGUE_DECD_RSP;
import static com.oracle.svm.core.graal.code.SubstrateBackend.SubstrateMarkId.PROLOGUE_END;
import static com.oracle.svm.core.graal.code.SubstrateBackend.SubstrateMarkId.PROLOGUE_PUSH_RBP;
import static com.oracle.svm.core.graal.code.SubstrateBackend.SubstrateMarkId.PROLOGUE_SET_FRAME_POINTER;
import static com.oracle.svm.shared.util.VMError.unsupportedFeature;
import static jdk.graal.compiler.lir.LIRInstruction.OperandFlag.REG;
import static jdk.graal.compiler.lir.LIRValueUtil.differentRegisters;
import static jdk.vm.ci.amd64.AMD64.rax;
import static jdk.vm.ci.amd64.AMD64.rbp;
import static jdk.vm.ci.amd64.AMD64.rsp;
import static jdk.vm.ci.amd64.AMD64.CPUFeature.AVX;
import static jdk.vm.ci.code.ValueUtil.asRegister;
import static jdk.vm.ci.code.ValueUtil.isRegister;
import static jdk.vm.ci.code.ValueUtil.isStackSlot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.function.BiConsumer;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.core.CGlobalDataPointerSingleton;
import com.oracle.svm.core.CPUFeatureAccess;
import com.oracle.svm.core.CalleeSavedRegisters;
import com.oracle.svm.core.FrameAccess;
import com.oracle.svm.core.code.ImageCodeInfoProvider;
import com.oracle.svm.core.InterpreterJNIUpcallStubGuestValue;
import com.oracle.svm.core.ReservedRegisters;
import com.oracle.svm.core.SubstrateControlFlowIntegrity;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.c.BoxedRelocatedPointer;
import com.oracle.svm.core.c.CGlobalDataLoadPolicy;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.core.deopt.DeoptimizationRuntime;
import com.oracle.svm.core.deopt.DeoptimizationSupport;
import com.oracle.svm.jvmci.shared.meta.DeoptStub;
import com.oracle.svm.jvmci.shared.code.AssignedLocation;
import com.oracle.svm.core.graal.code.PatchConsumerFactory;
import com.oracle.svm.core.graal.code.SharedCompilationResult;
import com.oracle.svm.core.graal.code.StubCallingConvention;
import com.oracle.svm.core.graal.code.SubstrateBackend;
import com.oracle.svm.core.graal.code.SubstrateBackendWithAssembler;
import com.oracle.svm.core.graal.code.SubstrateCallingConvention;
import com.oracle.svm.jvmci.shared.code.SubstrateCallingConventionKind;
import com.oracle.svm.jvmci.shared.code.SubstrateCallingConventionType;
import com.oracle.svm.core.graal.code.SubstrateCompiledCode;
import com.oracle.svm.core.graal.code.SubstrateDataBuilder;
import com.oracle.svm.core.graal.code.SubstrateDebugInfoBuilder;
import com.oracle.svm.core.graal.code.SubstrateFrameContextSupport;
import com.oracle.svm.core.graal.code.SubstrateFrameContextSupport.FrameContextWithTailCallTrampolines;
import com.oracle.svm.core.graal.code.SubstrateLIRGenerator;
import com.oracle.svm.core.graal.code.SubstrateNodeLIRBuilder;
import com.oracle.svm.core.graal.lir.VerificationMarkerOp;
import com.oracle.svm.core.graal.meta.KnownOffsets;
import com.oracle.svm.core.graal.meta.SharedConstantReflectionProvider;
import com.oracle.svm.core.graal.meta.SubstrateForeignCallLinkage;
import com.oracle.svm.core.graal.meta.SubstrateForeignCallsProvider;
import com.oracle.svm.core.graal.meta.SubstrateRegisterConfig;
import com.oracle.svm.core.graal.nodes.CGlobalDataLoadAddressNode;
import com.oracle.svm.core.graal.nodes.ComputedIndirectCallTargetNode;
import com.oracle.svm.core.graal.nodes.ComputedIndirectCallTargetNode.Computation;
import com.oracle.svm.core.graal.nodes.ComputedIndirectCallTargetNode.FieldLoad;
import com.oracle.svm.core.graal.nodes.ComputedIndirectCallTargetNode.FieldLoadIfZero;
import com.oracle.svm.core.graal.snippets.StackOverflowCheckImpl;
import com.oracle.svm.core.heap.ReferenceAccess;
import com.oracle.svm.core.heap.SubstrateReferenceMapBuilder;
import com.oracle.svm.core.imagelayer.DynamicImageLayerInfo;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.interpreter.InterpreterSupport;
import com.oracle.svm.core.jni.CallVariant;
import com.oracle.svm.core.meta.CompressedNullConstant;
import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.jvmci.shared.meta.SharedField;
import com.oracle.svm.jvmci.shared.meta.SharedMethod;
import com.oracle.svm.core.meta.SubstrateMethodOffsetConstant;
import com.oracle.svm.core.meta.SubstrateMethodPointerConstant;
import com.oracle.svm.core.meta.SubstrateObjectConstant;
import com.oracle.svm.core.pgo.IntrinsicInliningPolicy;
import com.oracle.svm.core.nodes.SafepointCheckNode;
import com.oracle.svm.core.nodes.SubstrateIndirectCallTargetNode;
import com.oracle.svm.core.pltgot.GOTAccess;
import com.oracle.svm.core.pltgot.GOTCall;
import com.oracle.svm.core.pltgot.PLTGOTConfiguration;
import com.oracle.svm.core.thread.VMThreads.StatusSupport;
import com.oracle.svm.core.threadlocal.VMThreadLocalOffsetProvider;
import com.oracle.svm.shared.option.HostedOptionValues;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.asm.BranchTargetOutOfBoundsException;
import jdk.graal.compiler.asm.Label;
import jdk.graal.compiler.asm.amd64.AMD64Address;
import jdk.graal.compiler.asm.amd64.AMD64Assembler;
import jdk.graal.compiler.asm.amd64.AMD64BaseAssembler;
import jdk.graal.compiler.asm.amd64.AMD64MacroAssembler;
import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.amd64.AMD64ArithmeticLIRGenerator;
import jdk.graal.compiler.core.amd64.AMD64LIRGenerator;
import jdk.graal.compiler.core.amd64.AMD64LIRKindTool;
import jdk.graal.compiler.core.amd64.AMD64MoveFactory;
import jdk.graal.compiler.core.amd64.AMD64MoveFactoryBase;
import jdk.graal.compiler.core.amd64.AMD64NodeLIRBuilder;
import jdk.graal.compiler.core.amd64.AMD64NodeMatchRules;
import jdk.graal.compiler.core.common.CompilationIdentifier;
import jdk.graal.compiler.core.common.CompressEncoding;
import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.core.common.LIRKind;
import jdk.graal.compiler.core.common.NumUtil;
import jdk.graal.compiler.core.common.Stride;
import jdk.graal.compiler.core.common.alloc.RegisterAllocationConfig;
import jdk.graal.compiler.core.common.calc.Condition;
import jdk.graal.compiler.core.common.memory.MemoryExtendKind;
import jdk.graal.compiler.core.common.memory.MemoryOrderMode;
import jdk.graal.compiler.core.common.spi.ForeignCallDescriptor;
import jdk.graal.compiler.core.common.spi.ForeignCallLinkage;
import jdk.graal.compiler.core.common.spi.LIRKindTool;
import jdk.graal.compiler.core.common.type.CompressibleConstant;
import jdk.graal.compiler.core.gen.DebugInfoBuilder;
import jdk.graal.compiler.core.gen.LIRGenerationProvider;
import jdk.graal.compiler.core.gen.NodeLIRBuilder;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.lir.ConstantValue;
import jdk.graal.compiler.lir.LIR;
import jdk.graal.compiler.lir.LIRFrameState;
import jdk.graal.compiler.lir.LIRInstruction;
import jdk.graal.compiler.lir.LIRInstructionClass;
import jdk.graal.compiler.lir.LabelRef;
import jdk.graal.compiler.lir.Opcode;
import jdk.graal.compiler.lir.StandardOp.BlockEndOp;
import jdk.graal.compiler.lir.StandardOp.LoadConstantOp;
import jdk.graal.compiler.lir.SwitchStrategy;
import jdk.graal.compiler.lir.ValueConsumer;
import jdk.graal.compiler.lir.Variable;
import jdk.graal.compiler.lir.amd64.AMD64AddressValue;
import jdk.graal.compiler.lir.amd64.AMD64BreakpointOp;
import jdk.graal.compiler.lir.amd64.AMD64Call;
import jdk.graal.compiler.lir.amd64.AMD64ControlFlow.BranchOp;
import jdk.graal.compiler.lir.amd64.AMD64FrameMap;
import jdk.graal.compiler.lir.amd64.AMD64FrameMapBuilder;
import jdk.graal.compiler.lir.amd64.AMD64LIRInstruction;
import jdk.graal.compiler.lir.amd64.AMD64Move;
import jdk.graal.compiler.lir.amd64.AMD64Move.PointerCompressionOp;
import jdk.graal.compiler.lir.amd64.AMD64PrefetchOp;
import jdk.graal.compiler.lir.amd64.AMD64ReadProcid;
import jdk.graal.compiler.lir.amd64.AMD64ReadTimestampCounterWithProcid;
import jdk.graal.compiler.lir.amd64.AMD64VZeroUpper;
import jdk.graal.compiler.lir.asm.CompilationResultBuilder;
import jdk.graal.compiler.lir.asm.CompilationResultBuilderFactory;
import jdk.graal.compiler.lir.asm.DataBuilder;
import jdk.graal.compiler.lir.asm.EntryPointDecorator;
import jdk.graal.compiler.lir.asm.FrameContext;
import jdk.graal.compiler.lir.framemap.FrameMap;
import jdk.graal.compiler.lir.framemap.FrameMapBuilder;
import jdk.graal.compiler.lir.framemap.FrameMapBuilderTool;
import jdk.graal.compiler.lir.framemap.ReferenceMapBuilder;
import jdk.graal.compiler.lir.gen.LIRGenerationResult;
import jdk.graal.compiler.lir.gen.LIRGeneratorTool;
import jdk.graal.compiler.lir.gen.MoveFactory;
import jdk.graal.compiler.lir.gen.MoveFactory.BackupSlotProvider;
import jdk.graal.compiler.nodes.BreakpointNode;
import jdk.graal.compiler.nodes.CallTargetNode;
import jdk.graal.compiler.nodes.DirectCallTargetNode;
import jdk.graal.compiler.nodes.IndirectCallTargetNode;
import jdk.graal.compiler.nodes.InvokeWithExceptionNode;
import jdk.graal.compiler.nodes.LogicNode;
import jdk.graal.compiler.nodes.LoweredCallTargetNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ParameterNode;
import jdk.graal.compiler.nodes.SafepointNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.spi.CoreProviders;
import jdk.graal.compiler.nodes.spi.NodeLIRBuilderTool;
import jdk.graal.compiler.nodes.spi.NodeValueMap;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.PreLIRGraphVerifier;
import jdk.graal.compiler.phases.common.AddressLoweringByNodePhase;
import jdk.graal.compiler.phases.constantblinding.ConstantBlindingInstance;
import jdk.graal.compiler.phases.util.Providers;
import jdk.graal.compiler.replacements.StringLatin1InflateNode;
import jdk.graal.compiler.replacements.StringUTF16CompressNode;
import jdk.graal.compiler.replacements.amd64.AMD64IntrinsicStubs;
import jdk.graal.compiler.replacements.nodes.ArrayCompareToNode;
import jdk.graal.compiler.replacements.nodes.ArrayCopyWithConversionsNode;
import jdk.graal.compiler.replacements.nodes.ArrayCopyWithConversionsSingleKillNode;
import jdk.graal.compiler.replacements.nodes.ArrayEqualsNode;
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
import jdk.graal.compiler.vector.lir.amd64.AMD64SimdLIRKindTool;
import jdk.graal.compiler.vector.lir.amd64.AMD64VectorArithmeticLIRGenerator;
import jdk.graal.compiler.vector.lir.amd64.AMD64VectorMoveFactory;
import jdk.graal.compiler.vector.lir.amd64.AMD64VectorNodeMatchRules;
import jdk.graal.compiler.vector.nodes.simd.SimdConstant;
import jdk.vm.ci.amd64.AMD64;
import jdk.vm.ci.amd64.AMD64.CPUFeature;
import jdk.vm.ci.amd64.AMD64Kind;
import jdk.vm.ci.code.CallingConvention;
import jdk.vm.ci.code.CodeCacheProvider;
import jdk.vm.ci.code.CodeUtil;
import jdk.vm.ci.code.CompilationRequest;
import jdk.vm.ci.code.CompiledCode;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.code.RegisterAttributes;
import jdk.vm.ci.code.RegisterConfig;
import jdk.vm.ci.code.RegisterValue;
import jdk.vm.ci.code.StackSlot;
import jdk.vm.ci.code.TargetDescription;
import jdk.vm.ci.code.ValueUtil;
import jdk.vm.ci.code.site.ConstantReference;
import jdk.vm.ci.code.site.InfopointReason;
import jdk.vm.ci.meta.AllocatableValue;
import jdk.vm.ci.meta.Constant;
import jdk.vm.ci.meta.ConstantReflectionProvider;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.PlatformKind;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.Value;

public class SubstrateAMD64Backend extends SubstrateBackendWithAssembler<AMD64MacroAssembler> implements LIRGenerationProvider {
    public static final Register HIDDEN_ARGUMENT_REGISTER = AMD64.rax;

    protected static CompressEncoding getCompressEncoding() {
        return ImageSingletons.lookup(CompressEncoding.class);
    }

    public SubstrateAMD64Backend(Providers providers) {
        super(providers, false);
    }

    /**
     * Returns {@code true} if a call from run-time compiled code to AOT compiled code is an AVX-SSE
     * transition. For AOT compilations, this always returns {@code false}.
     */
    @SuppressWarnings("unlikely-arg-type")
    public static boolean runtimeToAOTIsAvxSseTransition(TargetDescription target) {
        if (SubstrateUtil.HOSTED) {
            // hosted does not need to care about this
            return false;
        }
        var arch = (AMD64) target.arch;
        var hostedCPUFeatures = ImageSingletons.lookup(CPUFeatureAccess.class).buildtimeCPUFeatures();
        var runtimeCPUFeatures = arch.getFeatures();
        return !hostedCPUFeatures.contains(AVX) && runtimeCPUFeatures.contains(AVX);
    }

    /**
     * When software control flow integrity is enabled, the CFITargetRegister is overwritten in
     * calls. This must be explicitly stated to ensure the register allocator knows this register
     * will be killed by the call.
     */
    private static AllocatableValue getCFITargetRegister() {
        return SubstrateControlFlowIntegrity.useSoftwareCFI() ? SubstrateControlFlowIntegrity.singleton().getCFITargetRegister().asValue() : Value.ILLEGAL;
    }

    @Opcode("CALL_DIRECT")
    public static class SubstrateAMD64DirectCallOp extends AMD64Call.DirectCallOp {
        public static final LIRInstructionClass<SubstrateAMD64DirectCallOp> TYPE = LIRInstructionClass.create(SubstrateAMD64DirectCallOp.class);

        private final int newThreadStatus;
        @Use({REG, OperandFlag.ILLEGAL}) private Value javaFrameAnchor;
        @Temp({REG, OperandFlag.ILLEGAL}) private Value javaFrameAnchorTemp;

        private final boolean destroysCallerSavedRegisters;
        @Temp({REG, OperandFlag.ILLEGAL}) private Value exceptionTemp;

        @Temp({REG, OperandFlag.ILLEGAL}) private AllocatableValue cfiTargetRegister;

        public SubstrateAMD64DirectCallOp(ResolvedJavaMethod callTarget, Value result,
                        Value[] parameters, Value[] temps, Value[] additionalReturns, LIRFrameState state,
                        Value javaFrameAnchor, Value javaFrameAnchorTemp, int newThreadStatus, boolean destroysCallerSavedRegisters, Value exceptionTemp) {
            super(TYPE, callTarget, result, parameters, temps, additionalReturns, state);
            this.newThreadStatus = newThreadStatus;
            this.javaFrameAnchor = javaFrameAnchor;
            this.javaFrameAnchorTemp = javaFrameAnchorTemp;
            this.destroysCallerSavedRegisters = destroysCallerSavedRegisters;
            this.exceptionTemp = exceptionTemp;
            this.cfiTargetRegister = getCFITargetRegister();

            assert differentRegisters(parameters, temps, javaFrameAnchor, javaFrameAnchorTemp, cfiTargetRegister);
        }

        @Override
        public void emitCode(CompilationResultBuilder crb, AMD64MacroAssembler masm) {
            maybeTransitionToNative(crb, masm, javaFrameAnchor, javaFrameAnchorTemp, state, newThreadStatus);
            AMD64Call.directCall(crb, masm, callTarget, null, false, state);
        }

        @Override
        public boolean destroysCallerSavedRegisters() {
            return destroysCallerSavedRegisters;
        }
    }

    @Opcode("CALL_INDIRECT")
    public static class SubstrateAMD64IndirectCallOp extends AMD64Call.IndirectCallOp {
        public static final LIRInstructionClass<SubstrateAMD64IndirectCallOp> TYPE = LIRInstructionClass.create(SubstrateAMD64IndirectCallOp.class);

        private final int newThreadStatus;
        @Use({REG, OperandFlag.ILLEGAL}) private Value javaFrameAnchor;
        @Temp({REG, OperandFlag.ILLEGAL}) private Value javaFrameAnchorTemp;

        private final boolean destroysCallerSavedRegisters;
        @Temp({REG, OperandFlag.ILLEGAL}) private Value exceptionTemp;

        /*
         * Make it explicit that this operation overrides a given register (rax or r10).
         */
        @Temp({REG}) private Value targetAddressRegister;
        private final BiConsumer<CompilationResultBuilder, Integer> offsetRecorder;

        @Def({REG}) private Value[] multipleResults;

        @Temp({REG, OperandFlag.ILLEGAL}) AllocatableValue cfiTargetRegister;

        @Use({REG, OperandFlag.ILLEGAL}) private Value hiddenArgument;
        /* Make HIDDEN_ARGUMENT_REGISTER usage explicit */
        @Temp({REG, OperandFlag.ILLEGAL}) private Value hiddenArgumentTemp;

        SubstrateCallingConventionType callingConventionType;

        public SubstrateAMD64IndirectCallOp(ResolvedJavaMethod callTarget, Value result,
                        Value[] parameters, Value[] temps, Value targetAddress, LIRFrameState state,
                        Value javaFrameAnchor, Value javaFrameAnchorTemp, int newThreadStatus, boolean destroysCallerSavedRegisters, Value exceptionTemp,
                        BiConsumer<CompilationResultBuilder, Integer> offsetRecorder) {
            this(callTarget, result, parameters, temps, targetAddress, state, javaFrameAnchor, javaFrameAnchorTemp, newThreadStatus, destroysCallerSavedRegisters, exceptionTemp, offsetRecorder,
                            new Value[0], null, Value.ILLEGAL);
        }

        public SubstrateAMD64IndirectCallOp(ResolvedJavaMethod callTarget, Value result, Value[] parameters, Value[] temps, Value targetAddress,
                        LIRFrameState state, Value javaFrameAnchor, Value javaFrameAnchorTemp, int newThreadStatus, boolean destroysCallerSavedRegisters, Value exceptionTemp,
                        BiConsumer<CompilationResultBuilder, Integer> offsetRecorder, Value[] multipleResults, SubstrateCallingConventionType callingConventionType, Value hiddenArgument) {
            super(TYPE, callTarget, result, parameters, temps, targetAddress, state);
            this.newThreadStatus = newThreadStatus;
            this.javaFrameAnchor = javaFrameAnchor;
            this.javaFrameAnchorTemp = javaFrameAnchorTemp;
            this.destroysCallerSavedRegisters = destroysCallerSavedRegisters;
            this.exceptionTemp = exceptionTemp;
            this.targetAddress = targetAddress;
            this.targetAddressRegister = targetAddress;
            this.offsetRecorder = offsetRecorder;
            this.multipleResults = multipleResults;
            this.callingConventionType = callingConventionType;
            this.cfiTargetRegister = getCFITargetRegister();
            this.hiddenArgument = hiddenArgument;
            this.hiddenArgumentTemp = hiddenArgument;

            assert differentRegisters(parameters, temps, targetAddress, javaFrameAnchor, javaFrameAnchorTemp, cfiTargetRegister, hiddenArgumentTemp);
        }

        @Override
        public void emitCode(CompilationResultBuilder crb, AMD64MacroAssembler masm) {
            maybeTransitionToNative(crb, masm, javaFrameAnchor, javaFrameAnchorTemp, state, newThreadStatus);

            int offset = AMD64Call.indirectCall(crb, masm, asRegister(targetAddress), callTarget, state, callingConventionType);
            if (offsetRecorder != null) {
                offsetRecorder.accept(crb, offset);
            }
        }

        @Override
        public boolean destroysCallerSavedRegisters() {
            return destroysCallerSavedRegisters;
        }
    }

    @Opcode("CALL_COMPUTED_INDIRECT")
    public static class SubstrateAMD64ComputedIndirectCallOp extends AMD64Call.MethodCallOp {
        public static final LIRInstructionClass<SubstrateAMD64ComputedIndirectCallOp> TYPE = LIRInstructionClass.create(SubstrateAMD64ComputedIndirectCallOp.class);

        // addressBase is killed during code generation
        @Use({REG}) private Value addressBase;
        @Temp({REG}) private Value addressBaseTemp;

        @Temp({REG, OperandFlag.ILLEGAL}) private Value exceptionTemp;
        @Temp({REG, OperandFlag.ILLEGAL}) private AllocatableValue cfiTargetRegister;
        private final Computation[] addressComputation;
        private final LIRKindTool lirKindTool;
        private final ConstantReflectionProvider constantReflection;

        public SubstrateAMD64ComputedIndirectCallOp(ResolvedJavaMethod callTarget, Value result, Value[] parameters, Value[] temps,
                        Value addressBase, Computation[] addressComputation,
                        LIRFrameState state, Value exceptionTemp, LIRKindTool lirKindTool, ConstantReflectionProvider constantReflection) {
            super(TYPE, callTarget, result, parameters, temps, Value.NO_VALUES, state);
            this.addressBase = this.addressBaseTemp = addressBase;
            this.exceptionTemp = exceptionTemp;
            this.addressComputation = addressComputation;
            this.cfiTargetRegister = getCFITargetRegister();
            this.lirKindTool = lirKindTool;
            this.constantReflection = constantReflection;
            assert differentRegisters(parameters, temps, addressBase, cfiTargetRegister);
        }

        @Override
        public void emitCode(CompilationResultBuilder crb, AMD64MacroAssembler masm) {
            int compressionShift = ReferenceAccess.singleton().getCompressionShift();
            Register computeRegister = asRegister(addressBase);
            AMD64BaseAssembler.OperandSize lastOperandSize = AMD64BaseAssembler.OperandSize.get(addressBase.getPlatformKind());
            boolean nextMemoryAccessNeedsDecompress = false;

            for (var computation : addressComputation) {
                /*
                 * Both supported computations are field loads. The difference is the memory address
                 * (which either reads from the current computed value, or from a newly provided
                 * constant object).
                 */
                SharedField field;
                AMD64Address memoryAddress;
                Label done = null;

                if (computation instanceof FieldLoad) {
                    field = (SharedField) ((FieldLoad) computation).getField();
                    if (nextMemoryAccessNeedsDecompress) {
                        /*
                         * Manual implementation of the only compressed reference scheme that is
                         * currently in use: references are relative to the heap base register, with
                         * an optional shift that is known to be a valid addressing mode.
                         */
                        memoryAddress = new AMD64Address(ReservedRegisters.singleton().getHeapBaseRegister(),
                                        computeRegister, Stride.fromLog2(compressionShift),
                                        field.getOffset());
                    } else {
                        memoryAddress = new AMD64Address(computeRegister, field.getOffset());
                    }

                } else if (computation instanceof FieldLoadIfZero) {
                    done = new Label();
                    VMError.guarantee(!nextMemoryAccessNeedsDecompress, "Comparison with compressed null value not implemented");
                    masm.cmpAndJcc(lastOperandSize, computeRegister, 0, AMD64Assembler.ConditionFlag.NotEqual, done, true);

                    JavaConstant object = ((FieldLoadIfZero) computation).getObject();
                    field = (SharedField) ((FieldLoadIfZero) computation).getField();
                    /*
                     * Loading a field from a constant object can be expressed with a single mov
                     * instruction: the object is in the image heap, so the displacement relative to
                     * the heap base is a constant.
                     */
                    memoryAddress = new AMD64Address(ReservedRegisters.singleton().getHeapBaseRegister(),
                                    Register.None, Stride.S1,
                                    field.getOffset() + addressDisplacement(object, constantReflection),
                                    addressDisplacementAnnotation(object));

                } else {
                    throw VMError.shouldNotReachHere("Computation is not supported yet: " + computation.getClass().getTypeName());
                }

                switch (field.getStorageKind()) {
                    case Int:
                        lastOperandSize = AMD64BaseAssembler.OperandSize.DWORD;
                        nextMemoryAccessNeedsDecompress = false;
                        break;
                    case Long:
                        lastOperandSize = AMD64BaseAssembler.OperandSize.QWORD;
                        nextMemoryAccessNeedsDecompress = false;
                        break;
                    case Object:
                        lastOperandSize = AMD64BaseAssembler.OperandSize.get(lirKindTool.getNarrowOopKind().getPlatformKind());
                        nextMemoryAccessNeedsDecompress = true;
                        break;
                    default:
                        throw VMError.shouldNotReachHere("Kind is not supported yet: " + field.getStorageKind());
                }
                AMD64Assembler.AMD64RMOp.MOV.emit(masm, lastOperandSize, computeRegister, memoryAddress);

                if (done != null) {
                    masm.bind(done);
                }
            }

            VMError.guarantee(!nextMemoryAccessNeedsDecompress, "Final computed call target address is not a primitive value");
            AMD64Call.indirectCall(crb, masm, computeRegister, callTarget, state);
        }
    }

    public static Object addressDisplacementAnnotation(JavaConstant constant) {
        if (SubstrateUtil.HOSTED) {
            /*
             * AOT compilation during image generation happens before the image heap objects are
             * laid out. So the offset of the constant is not known yet during compilation time, and
             * instead needs to be patched in later. We annotate the machine code with the constant
             * that needs to be patched in.
             */
            return constant;
        } else {
            return null;
        }
    }

    public static int addressDisplacement(JavaConstant constant, ConstantReflectionProvider constantReflection) {
        if (SubstrateUtil.HOSTED) {
            return 0;
        } else {
            /*
             * For JIT compilation at run time, the image heap is known and immutable, so the offset
             * of the constant can be emitted immediately. No patching is required later on.
             */
            return ((SharedConstantReflectionProvider) constantReflection).getImageHeapOffset(constant);
        }
    }

    public static void maybeTransitionToNative(CompilationResultBuilder crb, AMD64MacroAssembler masm, Value javaFrameAnchor, Value temp, LIRFrameState state,
                    int newThreadStatus) {
        if (ValueUtil.isIllegal(javaFrameAnchor)) {
            /* Not a call that needs to set up a JavaFrameAnchor. */
            assert newThreadStatus == StatusSupport.STATUS_ILLEGAL;
            return;
        }
        assert StatusSupport.isValidStatus(newThreadStatus);

        Register anchor = ValueUtil.asRegister(javaFrameAnchor);
        Register lastJavaIP = ValueUtil.asRegister(temp);

        /*
         * Record the last Java instruction pointer. Note that this is actually not the return
         * address of the call, but that is fine. Patching the offset of the lea instruction would
         * be possible but more complex than just recording the reference map information twice for
         * different instructions.
         *
         * We record the instruction to load the current instruction pointer as a Call infopoint, so
         * that the same metadata is emitted in the machine code as for a normal call instruction.
         * We are already in the code emission from a single LIR instruction. So the register
         * allocator cannot interfere anymore, the reference map for the two calls is produced from
         * the same point regarding to register spilling.
         *
         * The lea loads the offset 0 relative to the end of the lea instruction, which is the same
         * as for a call instruction. So the usual AMD64 specific semantics that all the metadata is
         * registered for the end of the instruction just works.
         */
        int startPos = masm.position();
        masm.leaq(lastJavaIP, new AMD64Address(AMD64.rip));
        /*
         * We always record an indirect call, because the direct/indirect flag of the safepoint is
         * not used (the target method of the recorded call is null anyway).
         */
        crb.recordIndirectCall(startPos, masm.position(), null, state);

        KnownOffsets knownOffsets = KnownOffsets.singleton();
        masm.movq(new AMD64Address(anchor, knownOffsets.getJavaFrameAnchorLastIPOffset()), lastJavaIP);
        masm.movq(new AMD64Address(anchor, knownOffsets.getJavaFrameAnchorLastSPOffset()), AMD64.rsp);

        /* Change the VMThread status from Java to Native. */
        masm.movl(new AMD64Address(ReservedRegisters.singleton().getThreadRegister(), knownOffsets.getVMThreadStatusOffset()), newThreadStatus);
    }

    /**
     * Marks a point that is unreachable because a previous instruction never returns.
     */
    @Opcode("DEAD_END")
    public static class DeadEndOp extends LIRInstruction implements BlockEndOp {
        public static final LIRInstructionClass<DeadEndOp> TYPE = LIRInstructionClass.create(DeadEndOp.class);

        public DeadEndOp() {
            super(TYPE);
        }

        @Override
        public void emitCode(CompilationResultBuilder crb) {
            if (SubstrateUtil.assertionsEnabled()) {
                ((AMD64Assembler) crb.asm).int3();
            }
        }
    }

    protected static final class SubstrateLIRGenerationResult extends LIRGenerationResult {

        private final SharedMethod method;

        public SubstrateLIRGenerationResult(CompilationIdentifier compilationId, LIR lir, FrameMapBuilder frameMapBuilder, CallingConvention callingConvention,
                        RegisterAllocationConfig registerAllocationConfig, SharedMethod method) {
            super(compilationId, lir, frameMapBuilder, registerAllocationConfig, callingConvention);
            this.method = method;

            if (method.hasCalleeSavedRegisters()) {
                AMD64CalleeSavedRegisters calleeSavedRegisters = AMD64CalleeSavedRegisters.singleton();
                FrameMap frameMap = ((FrameMapBuilderTool) frameMapBuilder).getFrameMap();
                int registerSaveAreaSizeInBytes = calleeSavedRegisters.getSaveAreaSize();
                StackSlot calleeSaveArea = frameMap.allocateStackMemory(registerSaveAreaSizeInBytes, frameMap.getTarget().wordSize);

                /*
                 * The offset of the callee save area must be fixed early during image generation.
                 * It is accessed when compiling methods that have a call with callee-saved calling
                 * convention. Here we verify that offset computed earlier is the same as the offset
                 * actually reserved.
                 */
                calleeSavedRegisters.verifySaveAreaOffsetInFrame(calleeSaveArea.getRawOffset());
            }

            if (method.canDeoptimize() || method.isDeoptTarget()) {
                ((FrameMapBuilderTool) frameMapBuilder).getFrameMap().reserveOutgoing(16);
            }
        }

        public SharedMethod getMethod() {
            return method;
        }

        @Override
        public boolean emitIndirectTargetBranchMarkers() {
            return SubstrateControlFlowIntegrity.useSoftwareCFI();
        }
    }

    /**
     * Inserts a {@linkplain AMD64VZeroUpper vzeroupper} instruction before calls that are an
     * AVX-SSE transition.
     *
     * The following cases are distinguished:
     *
     * First, check whether a run-time compiled method calling an AOT compiled method is an AVX-SSE
     * transition, i.e., AVX was not enabled for AOT but is enabled for JIT compilation.
     *
     * Only emit vzeroupper if the call uses a
     * {@linkplain SubstrateAMD64LIRGenerator#getDestroysCallerSavedRegisters caller-saved} calling
     * convention. For {@link StubCallingConvention stub calling convention} calls, which are
     * {@linkplain SharedMethod#hasCalleeSavedRegisters() callee-saved}, all handling is done on the
     * callee side.
     *
     * No vzeroupper is emitted for {@linkplain #isRuntimeToRuntimeCall runtime-to-runtime calls},
     * because both, the caller and the callee, have been compiled using the CPU features.
     */
    private void vzeroupperBeforeCall(SubstrateAMD64LIRGenerator gen, Value[] arguments, LIRFrameState callState, SharedMethod targetMethod) {
        // TODO maybe avoid vzeroupper if the callee does not use SSE (cf. hsLinkage.mayContainFP())
        if (runtimeToAOTIsAvxSseTransition(gen.target()) && gen.getDestroysCallerSavedRegisters(targetMethod) && !isRuntimeToRuntimeCall(callState)) {
            /*
             * We exclude the argument registers from the zeroing LIR instruction since it violates
             * the LIR semantics of @Temp that values must not be live. Note that the emitted
             * machine instruction actually zeros _all_ XMM registers which is fine since we know
             * that their upper half is not used.
             */
            gen.append(new AMD64VZeroUpper(arguments, gen.getRegisterConfig()));
        }
    }

    protected class SubstrateAMD64LIRGenerator extends AMD64LIRGenerator implements SubstrateLIRGenerator {
        private final PLTGOTConfiguration pltGOTConfiguration;

        public SubstrateAMD64LIRGenerator(LIRKindTool lirKindTool, AMD64ArithmeticLIRGenerator arithmeticLIRGen, MoveFactory moveFactory, Providers providers, LIRGenerationResult lirGenRes) {
            super(lirKindTool, arithmeticLIRGen, null, moveFactory, providers, lirGenRes);
            this.pltGOTConfiguration = PLTGOTConfiguration.isEnabled() ? PLTGOTConfiguration.singleton() : null;
        }

        @Override
        public void emitRawCopy(boolean disjoint, int elementByteSize, Value source, Value target, Value length, Enum<?> runtimeCheckedCPUFeature) {
            append(AMD64RawMemCopyOp.create(disjoint, elementByteSize, this, source, target, length, (AMD64.CPUFeature) runtimeCheckedCPUFeature));
        }

        @Override
        public void emitStrategySwitch(SwitchStrategy strategy, AllocatableValue key, LabelRef[] keyTargets, LabelRef defaultTarget) {
            boolean needsTemp = !LIRKind.isValue(key);
            append(new SubstrateAMD64StrategySwitchOp(strategy, keyTargets, defaultTarget, key, needsTemp ? newVariable(key.getValueKind()) : Value.ILLEGAL));
        }

        @Override
        protected jdk.graal.compiler.lir.amd64.AMD64ControlFlow.StrategySwitchOp createStrategySwitchOp(SwitchStrategy strategy, LabelRef[] keyTargets, LabelRef defaultTarget,
                        AllocatableValue key, AllocatableValue temp) {
            return new SubstrateAMD64StrategySwitchOp(strategy, keyTargets, defaultTarget, key, temp);
        }

        @Override
        public void emitReturn(JavaKind kind, Value input, AllocatableValue tailCallTarget, AllocatableValue[] additionalReturns) {
            AllocatableValue operand = Value.ILLEGAL;
            if (input != null) {
                operand = resultOperandForReturn(kind, input);
                emitMove(operand, input);
            }
            append(emitReturnOp(operand, tailCallTarget, additionalReturns));
        }

        protected AMD64ReturnOp emitReturnOp(AllocatableValue operand, AllocatableValue tailCallTarget, AllocatableValue[] additionalReturns) {
            if (SubstrateControlFlowIntegrity.useSoftwareCFI()) {
                SubstrateCallingConvention convention = (SubstrateCallingConvention) getResult().getCallingConvention();
                SubstrateCallingConventionType conventionType = (SubstrateCallingConventionType) convention.getType();
                boolean validateReturn = !(conventionType.nativeABI() && SubstrateControlFlowIntegrity.singleton().getCFIMode() == SubstrateControlFlowIntegrity.CFIOptions.SW_NONATIVE);
                boolean restoreScratchRegisters = getResult().getMethod().hasCalleeSavedRegisters() || conventionType.usesReturnBuffer() || additionalReturns.length > 0;
                return new AMD64CFIReturnOp(operand, validateReturn, restoreScratchRegisters, tailCallTarget, additionalReturns);
            }
            return new AMD64ReturnOp(operand, tailCallTarget, additionalReturns);
        }

        @Override
        public SubstrateLIRGenerationResult getResult() {
            return (SubstrateLIRGenerationResult) super.getResult();
        }

        @Override
        public SubstrateRegisterConfig getRegisterConfig() {
            return (SubstrateRegisterConfig) super.getRegisterConfig();
        }

        private AllocatableValue resultOperandForReturn(JavaKind kind, Value input) {
            if (getResult().getCallingConvention() instanceof SubstrateCallingConvention callingConvention &&
                            callingConvention.getType() instanceof SubstrateCallingConventionType callingConventionType && callingConventionType.customABI()) {
                AllocatableValue returnLocation = callingConvention.getReturn();
                if (!Value.ILLEGAL.equals(returnLocation)) {
                    return returnLocation;
                }
            }
            return resultOperandFor(kind, input.getValueKind());
        }

        protected boolean getDestroysCallerSavedRegisters(ResolvedJavaMethod targetMethod) {
            if (getResult().getMethod().isDeoptTarget()) {
                /*
                 * The Deoptimizer cannot restore register values, so in a deoptimization target
                 * method all registers must always be caller saved. It is of course inefficient to
                 * caller-save all registers and then invoke a method that callee-saves all
                 * registers again. But deoptimization entry point methods cannot be optimized
                 * aggressively anyway.
                 */
                return true;
            }
            if (targetMethod == null) {
                return true;
            }
            SharedMethod sharedMethod = (SharedMethod) targetMethod;
            if (sharedMethod.hasCalleeSavedRegisters()) {
                return false;
            }
            if (sharedMethod.getCallingConventionKind().isCustom()) {
                return sharedMethod.getCustomCallingConventionType().destroysCallerSavedRegisters();
            }
            return true;
        }

        protected Value emitIndirectForeignCallAddress(ForeignCallLinkage linkage) {
            SubstrateForeignCallLinkage callTarget = (SubstrateForeignCallLinkage) linkage;
            SharedMethod targetMethod = (SharedMethod) callTarget.getMethod();

            if (shouldEmitPLTGOTCall(targetMethod)) {
                return getGOTEntryAddress(targetMethod);
            }

            if (SubstrateUtil.HOSTED && targetMethod.forceIndirectCall()) {
                DynamicImageLayerInfo dynamicImageLayerInfo = DynamicImageLayerInfo.singleton();
                if (dynamicImageLayerInfo.isMethodCompilationDelayed(targetMethod)) {
                    AllocatableValue methodAddress = newVariable(getLIRKindTool().getWordKind());
                    append(new AMD64CGlobalDataDirectLoadAddressOp(dynamicImageLayerInfo.getSymbolForDelayedMethod(targetMethod), methodAddress));
                    return methodAddress;
                } else {
                    /*
                     * Load the address for the start of the text section and then add in the offset
                     * for this specific method.
                     */
                    var methodLocation = dynamicImageLayerInfo.getPriorLayerMethodLocation(targetMethod);
                    AllocatableValue basePointerAddress = newVariable(getLIRKindTool().getWordKind());
                    append(new AMD64CGlobalDataDirectLoadAddressOp(methodLocation.base(), basePointerAddress));
                    Value codeOffsetInSection = emitConstant(getLIRKindTool().getWordKind(), JavaConstant.forLong(methodLocation.offset()));
                    return getArithmetic().emitAdd(basePointerAddress, codeOffsetInSection, false);
                }
            }
            Value codeOffsetInImage = emitConstant(getLIRKindTool().getWordKind(), JavaConstant.forLong(targetMethod.getImageCodeOffset()));
            Value codeInfo = emitJavaConstant(SubstrateObjectConstant.forObject(ImageCodeInfoProvider.getImageCodeInfo(targetMethod)));
            Value codeStartField = new AMD64AddressValue(getLIRKindTool().getWordKind(), asAllocatable(codeInfo), KnownOffsets.singleton().getImageCodeInfoCodeStartOffset());
            Value codeStart = getArithmetic().emitLoad(getLIRKindTool().getWordKind(), codeStartField, null, MemoryOrderMode.PLAIN, MemoryExtendKind.DEFAULT);
            return getArithmetic().emitAdd(codeStart, codeOffsetInImage, false);
        }

        @Override
        protected void emitForeignCallOp(ForeignCallLinkage linkage, Value result, Value[] arguments, Value[] temps, LIRFrameState info) {
            SubstrateForeignCallLinkage callTarget = (SubstrateForeignCallLinkage) linkage;
            SharedMethod targetMethod = (SharedMethod) callTarget.getMethod();
            Value exceptionTemp = getExceptionTemp(info != null && info.exceptionEdge != null);

            vzeroupperBeforeCall(this, arguments, info, targetMethod);
            if (shouldEmitIndirectForeignCall(targetMethod)) {
                AllocatableValue targetRegister = AMD64.rax.asValue(SubstrateTarget.getWordStamp().getLIRKind(getLIRKindTool()));
                Value targetAddress = emitIndirectForeignCallAddress(linkage);
                emitMove(targetRegister, targetAddress); // targetAddress is a CFunctionPointer
                append(createIndirectForeignCallOp(targetMethod, result, arguments, temps, targetRegister, info, exceptionTemp));
            } else {
                append(createDirectForeignCallOp(targetMethod, result, arguments, temps, info, exceptionTemp));
            }
        }

        protected AMD64Call.IndirectCallOp createIndirectForeignCallOp(SharedMethod targetMethod, Value result, Value[] arguments, Value[] temps, AllocatableValue targetRegister,
                        LIRFrameState info, Value exceptionTemp) {
            return new SubstrateAMD64IndirectCallOp(targetMethod, result, arguments, temps, targetRegister, info,
                            Value.ILLEGAL, Value.ILLEGAL, StatusSupport.STATUS_ILLEGAL, getDestroysCallerSavedRegisters(targetMethod), exceptionTemp, null);
        }

        protected AMD64Call.DirectCallOp createDirectForeignCallOp(SharedMethod targetMethod, Value result, Value[] arguments, Value[] temps, LIRFrameState info, Value exceptionTemp) {
            return new SubstrateAMD64DirectCallOp(targetMethod, result, arguments, temps, Value.NO_VALUES, info, Value.ILLEGAL,
                            Value.ILLEGAL, StatusSupport.STATUS_ILLEGAL, getDestroysCallerSavedRegisters(targetMethod), exceptionTemp);
        }

        private Variable getGOTEntryAddress(SharedMethod callee) {
            assert pltGOTConfiguration != null : "Foreign call through the GOT table is only possible if the PLT/GOT is enabled.";
            LIRKind wordKind = getLIRKindTool().getWordKind();
            var heapBase = ReservedRegisters.singleton().getHeapBaseRegister().asValue(wordKind);
            var heapBaseOffset = GOTAccess.getGOTEntryOffsetFromHeapRegister(pltGOTConfiguration.getMethodGOTEntry(callee));
            Value gotEntryAddress = new AMD64AddressValue(wordKind, heapBase, heapBaseOffset);
            return getArithmetic().emitLoad(wordKind, gotEntryAddress, null, MemoryOrderMode.PLAIN, MemoryExtendKind.DEFAULT);
        }

        /**
         * Returns whether a foreign/runtime call must be emitted through a register target
         * materialized by generated code instead of as a direct call relocation. Foreign call
         * targets can require this when the image policy forbids direct calls, when the callee is
         * supplied by another layer, or when PLT/GOT routing is required for the caller/callee pair.
         */
        protected boolean shouldEmitIndirectForeignCall(SharedMethod callee) {
            return shouldEmitOnlyIndirectCalls() || callee.forceIndirectCall() || shouldEmitPLTGOTCall(callee);
        }

        private boolean shouldEmitPLTGOTCall(SharedMethod callee) {
            return pltGOTConfiguration != null && pltGOTConfiguration.shouldCallViaPLTGOT(getResult().getMethod(), callee);
        }

        /**
         * For invokes that have an exception handler, the register used for the incoming exception
         * is destroyed at the call site even when registers are caller saved. The normal object
         * return register is used in {@link NodeLIRBuilder#emitReadExceptionObject} also for the
         * exception.
         */
        protected Value getExceptionTemp(boolean hasExceptionEdge) {
            if (hasExceptionEdge) {
                return getRegisterConfig().getReturnRegister(JavaKind.Object).asValue();
            } else {
                return Value.ILLEGAL;
            }
        }

        @Override
        public void emitUnwind(Value operand) {
            throw VMError.shouldNotReachHere("handled by lowering");
        }

        @Override
        public void emitDeoptimize(Value actionAndReason, Value failedSpeculation, LIRFrameState state) {
            if (!SubstrateUtil.HOSTED && DeoptimizationSupport.enabled()) {
                ForeignCallLinkage linkage = getForeignCalls().lookupForeignCall(DeoptimizationRuntime.DEOPTIMIZE);
                emitForeignCall(linkage, state, actionAndReason, failedSpeculation);
                append(new DeadEndOp());
            } else {
                throw VMError.shouldNotReachHere("Substrate VM does not use deoptimization");
            }
        }

        @Override
        public void emitVerificationMarker(Object marker) {
            append(new VerificationMarkerOp(marker));
        }

        @Override
        public void emitInstructionSynchronizationBarrier() {
            throw VMError.shouldNotReachHere("AMD64 does not need instruction synchronization");
        }

        @Override
        public void emitExitMethodAddressResolution(Value ip) {
            PLTGOTConfiguration configuration = PLTGOTConfiguration.singleton();
            RegisterValue exitThroughRegisterValue = configuration.getExitMethodAddressResolutionRegister(getRegisterConfig()).asValue(ip.getValueKind());
            emitMove(exitThroughRegisterValue, ip);
            append(configuration.createExitMethodAddressResolutionOp(exitThroughRegisterValue));
        }

        @Override
        public void emitFarReturn(AllocatableValue result, Value sp, Value ip, boolean fromMethodWithCalleeSavedRegisters) {
            append(new AMD64FarReturnOp(result, asAllocatable(sp), asAllocatable(ip), fromMethodWithCalleeSavedRegisters));
        }

        @Override
        public void emitDeadEnd() {
            append(new DeadEndOp());
        }

        @Override
        public void emitPrefetchAllocate(Value address) {
            append(new AMD64PrefetchOp(asAddressValue(address), SubstrateOptions.AllocatePrefetchInstr.getValue()));
        }

        @Override
        public Value emitCompress(Value pointer, CompressEncoding encoding, boolean isNonNull) {
            Variable result = newVariable(getLIRKindTool().getNarrowOopKind());
            append(new AMD64Move.CompressPointerOp(result, asAllocatable(pointer), ReservedRegisters.singleton().getHeapBaseRegister().asValue(), encoding, true, getLIRKindTool()));
            return result;
        }

        @Override
        public Value emitUncompress(Value pointer, CompressEncoding encoding, boolean isNonNull) {
            assert pointer.getValueKind(LIRKind.class).getPlatformKind() == getLIRKindTool().getNarrowOopKind().getPlatformKind();
            Variable result = newVariable(getLIRKindTool().getObjectKind());
            append(new AMD64Move.UncompressPointerOp(result, asAllocatable(pointer), ReservedRegisters.singleton().getHeapBaseRegister().asValue(), encoding, true, getLIRKindTool()));
            return result;
        }

        @Override
        public void emitConvertNullToZero(AllocatableValue result, AllocatableValue value) {
            append(new AMD64Move.ConvertNullToZeroOp(result, value));
        }

        @Override
        public void emitConvertZeroToNull(AllocatableValue result, Value value) {
            append(new AMD64Move.ConvertZeroToNullOp(result, (AllocatableValue) value));
        }

        @Override
        public void emitProcid(AllocatableValue dst) {
            if (supportsCPUFeature(CPUFeature.RDPID)) {
                append(new AMD64ReadProcid(dst));
            } else {
                AMD64ReadTimestampCounterWithProcid procid = new AMD64ReadTimestampCounterWithProcid();
                append(procid);
                emitMove(dst, procid.getProcidResult());
            }
            getArithmetic().emitAnd(dst, emitConstant(LIRKind.value(AMD64Kind.DWORD), JavaConstant.forInt(0xfff)));
        }

        @Override
        public int getArrayLengthOffset() {
            return ObjectLayout.singleton().getArrayLengthOffset();
        }

        @Override
        public boolean isReservedRegister(Register r) {
            return ReservedRegisters.singleton().isReservedRegister(r);
        }

        @Override
        protected void emitRangeTableSwitch(int lowKey, LabelRef defaultTarget, LabelRef[] targets, SwitchStrategy remainingStrategy, LabelRef[] remainingTargets, AllocatableValue key,
                        boolean inputMayBeOutOfRange, boolean mayEmitThreadedCode) {
            super.emitRangeTableSwitch(lowKey, defaultTarget, targets, remainingStrategy, remainingTargets, key, inputMayBeOutOfRange, mayEmitThreadedCode);
            markIndirectBranchTargets(targets);
        }

        @Override
        protected void emitHashTableSwitch(JavaConstant[] keys, LabelRef defaultTarget, LabelRef[] targets, AllocatableValue value, Value hash) {
            super.emitHashTableSwitch(keys, defaultTarget, targets, value, hash);
            markIndirectBranchTargets(targets);
        }

        private void markIndirectBranchTargets(LabelRef[] labels) {
            for (LabelRef label : labels) {
                label.getTargetBlock().setIndirectBranchTarget();
            }
        }
    }

    public class SubstrateAMD64NodeLIRBuilder extends AMD64NodeLIRBuilder implements SubstrateNodeLIRBuilder {

        private AllocatableValue[] callerReturnLocations = AllocatableValue.NONE;

        public SubstrateAMD64NodeLIRBuilder(StructuredGraph graph, LIRGeneratorTool gen, AMD64NodeMatchRules nodeMatchRules) {
            super(graph, gen, nodeMatchRules);
        }

        @Override
        public void visitSafepointNode(SafepointNode node) {
            throw VMError.shouldNotReachHere("handled by lowering");
        }

        @Override
        public void visitBreakpointNode(BreakpointNode node) {
            JavaType[] sig = new JavaType[node.arguments().size()];
            for (int i = 0; i < sig.length; i++) {
                sig[i] = node.arguments().get(i).stamp(NodeView.DEFAULT).javaType(gen.getMetaAccess());
            }

            CallingConvention convention = gen.getRegisterConfig().getCallingConvention(SubstrateCallingConventionKind.Java.toType(true), null, sig, gen);
            append(new AMD64BreakpointOp(visitInvokeArguments(convention, node.arguments(), null)));
        }

        @Override
        protected DebugInfoBuilder createDebugInfoBuilder(StructuredGraph graph, NodeValueMap nodeValueMap) {
            return new SubstrateDebugInfoBuilder(graph, gen.getProviders().getMetaAccessExtensionProvider(), nodeValueMap);
        }

        @Override
        protected void prologSetParameterNodes(StructuredGraph graph, Value[] params) {
            SubstrateCallingConvention convention = (SubstrateCallingConvention) gen.getResult().getCallingConvention();
            for (ParameterNode param : graph.getNodes(ParameterNode.TYPE)) {
                Value inputValue = params[param.index()];
                Value paramValue = gen.emitMove(inputValue);

                /*
                 * In the native ABI, some parameters are not extended to the equivalent Java stack
                 * kinds.
                 */
                if (inputValue.getPlatformKind().getSizeInBytes() < Integer.BYTES) {
                    SubstrateCallingConventionType type = (SubstrateCallingConventionType) convention.getType();
                    assert !type.outgoing && type.nativeABI();
                    JavaKind kind = convention.getArgumentStorageKinds()[param.index()];
                    JavaKind stackKind = kind.getStackKind();
                    if (kind.isUnsigned()) {
                        paramValue = gen.getArithmetic().emitZeroExtend(paramValue, kind.getBitCount(), stackKind.getBitCount());
                    } else {
                        paramValue = gen.getArithmetic().emitSignExtend(paramValue, kind.getBitCount(), stackKind.getBitCount());
                    }
                }

                assert paramValue.getValueKind().equals(gen.getLIRKind(param.stamp(NodeView.DEFAULT)));

                setResult(param, paramValue);
            }
        }

        @Override
        public Value[] visitInvokeArguments(CallingConvention invokeCc, Collection<ValueNode> arguments, LoweredCallTargetNode callTarget) {
            if (callTarget instanceof SubstrateIndirectCallTargetNode substrateCallTarget && substrateCallTarget.getHiddenArgument() != null) {
                // See SubstrateAMD64NodeLIRBuilder#emitIndirectCall
                Value hiddenArgument = HIDDEN_ARGUMENT_REGISTER.asValue(LIRKind.value(AMD64Kind.QWORD));
                gen.emitMove((AllocatableValue) hiddenArgument, operand(substrateCallTarget.getHiddenArgument()));
            }

            Value[] values = super.visitInvokeArguments(invokeCc, arguments, callTarget);
            SubstrateCallingConvention convention = (SubstrateCallingConvention) invokeCc;
            callerReturnLocations = convention.getAdditionalReturnLocations();
            SubstrateCallingConventionType type = (SubstrateCallingConventionType) convention.getType();

            if (type.usesReturnBuffer()) {
                /*
                 * We save the return buffer so that it can be accessed after the call.
                 */
                assert values.length > 0;
                Value returnBuffer = values[0];
                Variable saved = gen.newVariable(returnBuffer.getValueKind());
                gen.append(gen.getSpillMoveFactory().createMove(saved, returnBuffer));
                values[0] = saved;
            }

            if (type.nativeABI() && type.mayBeVarargs()) {
                VMError.guarantee(values.length == invokeCc.getArgumentCount() - 1, "The last argument should be missing.");
                AllocatableValue raxValue = invokeCc.getArgument(values.length);
                VMError.guarantee(raxValue instanceof RegisterValue && ((RegisterValue) raxValue).getRegister().equals(rax));

                values = Arrays.copyOf(values, values.length + 1);

                // Native functions might have varargs, in which case we need to set %al to the
                // number of XMM registers used for passing arguments
                int xmmCount = 0;
                for (int i = 0; i < values.length - 1; ++i) {
                    Value v = values[i];
                    if (isRegister(v) && asRegister(v).getRegisterCategory().equals(AMD64.XMM)) {
                        xmmCount++;
                    }
                }
                assert xmmCount <= 8;
                gen.emitMoveConstant(raxValue, JavaConstant.forInt(xmmCount));
                values[values.length - 1] = raxValue;
            }

            return values;
        }

        protected boolean getDestroysCallerSavedRegisters(ResolvedJavaMethod targetMethod) {
            return ((SubstrateAMD64LIRGenerator) gen).getDestroysCallerSavedRegisters(targetMethod);
        }

        /**
         * For invokes that have an exception handler, the register used for the incoming exception
         * is destroyed at the call site even when registers are caller saved. The normal object
         * return register is used in {@link NodeLIRBuilder#emitReadExceptionObject} also for the
         * exception.
         */
        protected Value getExceptionTemp(CallTargetNode callTarget) {
            return ((SubstrateAMD64LIRGenerator) gen).getExceptionTemp(callTarget.invoke() instanceof InvokeWithExceptionNode);
        }

        public BiConsumer<CompilationResultBuilder, Integer> getOffsetRecorder(@SuppressWarnings("unused") IndirectCallTargetNode callTargetNode) {
            return null;
        }

        private static AllocatableValue asReturnedValue(AssignedLocation assignedLocation) {
            assert assignedLocation.assignsToRegister();
            Register.RegisterCategory category = assignedLocation.register().getRegisterCategory();
            LIRKind kind;
            if (category.equals(AMD64.CPU)) {
                kind = LIRKind.value(AMD64Kind.QWORD);
            } else if (category.equals(AMD64.XMM)) {
                kind = LIRKind.value(AMD64Kind.V128_DOUBLE);
            } else {
                throw unsupportedFeature("Register category " + category + " should not be used for returns spanning multiple registers.");
            }
            return assignedLocation.register().asValue(kind);
        }

        private Value[] getCallerReturns(SubstrateCallingConventionType callingConventionType, Value result, Value[] parameters) {
            Value[] parameterReturns = callingConventionType.getAdditionalReturns(result, parameters);
            if (callerReturnLocations.length == 0) {
                return parameterReturns;
            }
            Value[] callerReturns = Arrays.copyOf(parameterReturns, parameterReturns.length + callerReturnLocations.length);
            System.arraycopy(callerReturnLocations, 0, callerReturns, parameterReturns.length, callerReturnLocations.length);
            return callerReturns;
        }

        @Override
        protected void emitInvoke(LoweredCallTargetNode callTarget, Value[] parameters, LIRFrameState callState, Value result) {
            var cc = (SubstrateCallingConventionType) callTarget.callType();
            verifyCallTarget(callTarget);
            if (callTarget instanceof ComputedIndirectCallTargetNode) {
                assert !cc.customABI();
                emitComputedIndirectCall((ComputedIndirectCallTargetNode) callTarget, result, parameters, AllocatableValue.NONE, callState);
            } else {
                super.emitInvoke(callTarget, parameters, callState, result);
            }

            if (cc.usesReturnBuffer()) {
                /*
                 * The buffer argument was saved in visitInvokeArguments, so that the value was not
                 * killed by the call.
                 */
                Value returnBuffer = parameters[0];
                long offset = 0;
                for (AssignedLocation ret : cc.returnSaving) {
                    Value saveLocation = gen.getArithmetic().emitAdd(returnBuffer, gen.emitJavaConstant(JavaConstant.forLong(offset)), false);
                    AllocatableValue returnedValue = asReturnedValue(ret);
                    gen.getArithmetic().emitStore(returnedValue.getValueKind(), saveLocation, returnedValue, callState, MemoryOrderMode.PLAIN);
                    offset += returnedValue.getPlatformKind().getSizeInBytes();
                }
            }
        }

        @Override
        protected void emitDirectCall(DirectCallTargetNode callTarget, Value result, Value[] parameters, Value[] temps, LIRFrameState callState) {
            SubstrateCallingConventionType cc = (SubstrateCallingConventionType) callTarget.callType();
            ResolvedJavaMethod targetMethod = callTarget.targetMethod();
            vzeroupperBeforeCall((SubstrateAMD64LIRGenerator) getLIRGeneratorTool(), parameters, callState, (SharedMethod) targetMethod);

            Value[] actualTemps = temps;
            Value[] additionalReturns = Value.NO_VALUES;

            if (cc.customABI()) {
                GraalError.guarantee(temps.length == 0, "existing temps");
                actualTemps = cc.getKilledRegister(getCodeCache().getRegisterConfig().getCallerSaveRegisters());
                additionalReturns = getCallerReturns(cc, result, parameters);
            }

            append(createDirectCallOp(callTarget, targetMethod, result, parameters, actualTemps, additionalReturns, callState));
        }

        protected AMD64Call.DirectCallOp createDirectCallOp(DirectCallTargetNode callTarget, ResolvedJavaMethod targetMethod, Value result, Value[] parameters, Value[] temps,
                        Value[] additionalReturns, LIRFrameState callState) {
            return new SubstrateAMD64DirectCallOp(targetMethod, result, parameters, temps, additionalReturns, callState,
                            setupJavaFrameAnchor(callTarget), setupJavaFrameAnchorTemp(callTarget), getNewThreadStatus(callTarget),
                            getDestroysCallerSavedRegisters(targetMethod), getExceptionTemp(callTarget));
        }

        @Override
        protected void emitIndirectCall(IndirectCallTargetNode callTarget, Value result, Value[] parameters, Value[] temps, LIRFrameState callState) {
            boolean hasHiddenArgument = callTarget instanceof SubstrateIndirectCallTargetNode substrateIndirectCallTargetNode && substrateIndirectCallTargetNode.getHiddenArgument() != null;
            boolean unknownNativeABI = ((SubstrateCallingConventionType) callTarget.callType()).unknownNativeABI();

            // The register allocator cannot handle variables at call sites, need a fixed register.
            // Do not use RAX for C calls, it contains the number of XMM registers for varargs.
            // RAX can also be used for the hidden argument (non-native ABI only).
            Register targetAddressRegister = AMD64.rax;
            if (hasHiddenArgument || unknownNativeABI) {
                targetAddressRegister = AMD64.r10;
            }
            AllocatableValue targetAddress = targetAddressRegister.asValue(SubstrateTarget.getWordStamp().getLIRKind(getLIRGeneratorTool().getLIRKindTool()));
            gen.emitMove(targetAddress, operand(callTarget.computedAddress()));
            ResolvedJavaMethod targetMethod = callTarget.targetMethod();
            vzeroupperBeforeCall((SubstrateAMD64LIRGenerator) getLIRGeneratorTool(), parameters, callState, (SharedMethod) targetMethod);

            Value[] actualTemps = temps;
            Value[] multipleResults = Value.NO_VALUES;
            var callingConventionType = (SubstrateCallingConventionType) callTarget.callType();
            if (callingConventionType.customABI()) {
                if (callingConventionType.usesReturnBuffer()) {
                    multipleResults = Arrays.stream(callingConventionType.returnSaving)
                                    .map(SubstrateAMD64NodeLIRBuilder::asReturnedValue)
                                    .toList().toArray(new Value[0]);
                } else {
                    GraalError.guarantee(temps.length == 0, "existing temps");
                    actualTemps = Arrays.stream(callingConventionType.getKilledRegister(getCodeCache().getRegisterConfig().getCallerSaveRegisters()))
                                    .filter(value -> !asRegister(value).equals(asRegister(targetAddress)))
                                    .toArray(Value[]::new);
                    multipleResults = getCallerReturns(callingConventionType, result, parameters);
                }
            }

            Value hiddenArgument = Value.ILLEGAL;
            if (hasHiddenArgument) {
                // See SubstrateAMD64NodeLIRBuilder#visitInvokeArguments
                hiddenArgument = HIDDEN_ARGUMENT_REGISTER.asValue(LIRKind.value(AMD64Kind.QWORD));
            }

            append(new SubstrateAMD64IndirectCallOp(targetMethod, result, parameters, actualTemps, targetAddress, callState,
                            setupJavaFrameAnchor(callTarget), setupJavaFrameAnchorTemp(callTarget), getNewThreadStatus(callTarget),
                            getDestroysCallerSavedRegisters(targetMethod), getExceptionTemp(callTarget), getOffsetRecorder(callTarget), multipleResults, callingConventionType, hiddenArgument));
        }

        protected void emitComputedIndirectCall(ComputedIndirectCallTargetNode callTarget, Value result, Value[] parameters, Value[] temps, LIRFrameState callState) {
            assert !((SubstrateCallingConventionType) callTarget.callType()).nativeABI();
            // The register allocator cannot handle variables at call sites, need a fixed register.
            AllocatableValue addressBase = AMD64.rax.asValue(callTarget.getAddressBase().stamp(NodeView.DEFAULT).getLIRKind(getLIRGeneratorTool().getLIRKindTool()));
            gen.emitMove(addressBase, operand(callTarget.getAddressBase()));
            ResolvedJavaMethod targetMethod = callTarget.targetMethod();
            vzeroupperBeforeCall((SubstrateAMD64LIRGenerator) getLIRGeneratorTool(), parameters, callState, (SharedMethod) targetMethod);
            append(new SubstrateAMD64ComputedIndirectCallOp(targetMethod, result, parameters, temps, addressBase, callTarget.getAddressComputation(), callState,
                            getExceptionTemp(callTarget), gen.getLIRKindTool(), getConstantReflection()));
        }

        protected AllocatableValue setupJavaFrameAnchor(CallTargetNode callTarget) {
            if (!hasJavaFrameAnchor(callTarget)) {
                return Value.ILLEGAL;
            }

            /* Register allocator cannot handle variables at call sites, need a fixed register. */
            Register frameAnchorRegister = AMD64.rbx;
            AllocatableValue frameAnchor = frameAnchorRegister.asValue(SubstrateTarget.getWordStamp().getLIRKind(getLIRGeneratorTool().getLIRKindTool()));
            gen.emitMove(frameAnchor, operand(getJavaFrameAnchor(callTarget)));
            return frameAnchor;
        }

        protected AllocatableValue setupJavaFrameAnchorTemp(CallTargetNode callTarget) {
            if (!hasJavaFrameAnchor(callTarget)) {
                return Value.ILLEGAL;
            }

            /* Register allocator cannot handle variables at call sites, need a fixed register. */
            return AMD64.r12.asValue(SubstrateTarget.getWordStamp().getLIRKind(getLIRGeneratorTool().getLIRKindTool()));
        }

        @Override
        public void emitBranch(LogicNode node, LabelRef trueSuccessor, LabelRef falseSuccessor, double trueSuccessorProbability) {
            if (node instanceof SafepointCheckNode) {
                AMD64SafepointCheckOp op = new AMD64SafepointCheckOp();
                append(op);
                append(new BranchOp(op.getConditionFlag(), trueSuccessor, falseSuccessor, trueSuccessorProbability));
            } else {
                super.emitBranch(node, trueSuccessor, falseSuccessor, trueSuccessorProbability);
            }
        }

        @Override
        @Platforms(Platform.HOSTED_ONLY.class)
        public void emitCGlobalDataLoadAddress(CGlobalDataLoadAddressNode node) {
            SharedMethod method = (SharedMethod) node.graph().method();
            LIRKind wordKind = gen.getLIRKindTool().getWordKind();
            Variable result = gen.newVariable(wordKind);
            if (CGlobalDataLoadPolicy.singleton().shouldAccessViaImageHeap(method)) {
                Variable baseAddress = readCGlobalDataBaseAddressFromImageHeap(wordKind);
                append(new AMD64CGlobalDataIndirectLoadAddressOp(node.getDataInfo(), result, baseAddress));
            } else {
                append(new AMD64CGlobalDataDirectLoadAddressOp(node.getDataInfo(), result));
            }
            setResult(node, result);
        }

        @Platforms(Platform.HOSTED_ONLY.class)
        private Variable readCGlobalDataBaseAddressFromImageHeap(LIRKind wordKind) {
            assert !ImageLayerBuildingSupport.buildingImageLayer() : "Indirect CGlobalData access via the image heap is not yet implemented for layered images.";
            JavaConstant runtimeBaseAddress = getProviders()
                            .getSnippetReflection()
                            .forObject(CGlobalDataPointerSingleton.currentLayer().getRuntimeBaseAddress());
            AllocatableValue base = gen.emitLoadConstant(gen.getValueKind(runtimeBaseAddress.getJavaKind()), runtimeBaseAddress);
            int offset = getProviders()
                            .getMetaAccess()
                            .lookupJavaField(ReflectionUtil.lookupField(BoxedRelocatedPointer.class, "pointer"))
                            .getOffset();
            return gen.getArithmetic().emitLoad(wordKind, new AMD64AddressValue(wordKind, base, offset), null, MemoryOrderMode.PLAIN, MemoryExtendKind.DEFAULT);
        }

        @Override
        public Variable emitReadReturnAddress() {
            assert FrameAccess.returnAddressSize() > 0;
            return getLIRGeneratorTool().emitMove(StackSlot.get(getLIRGeneratorTool().getLIRKind(SubstrateTarget.getWordStamp()), -FrameAccess.returnAddressSize(), true));
        }

        @Override
        public ForeignCallLinkage lookupGraalStub(ValueNode valueNode, ForeignCallDescriptor foreignCallDescriptor) {
            SharedMethod method = (SharedMethod) valueNode.graph().method();
            if (method != null && method.isForeignCallTarget()) {
                // Emit assembly for snippet stubs
                return null;
            }
            if (AMD64IntrinsicStubs.shouldInlineIntrinsic(valueNode, gen)) {
                // intrinsic can emit specialized code that is small enough to warrant being inlined
                return null;
            }
            if (SubstrateUtil.HOSTED && method != null && isArrayOrStringIntrinsic(valueNode) && ImageSingletons.contains(IntrinsicInliningPolicy.class) &&
                            ImageSingletons.lookup(IntrinsicInliningPolicy.class).emitIntrinsicsInline(method)) {
                // Emit the intrinsic inline instead of calling the stub.
                return null;
            }
            // Assume the SVM ForeignCallSignature are identical to the Graal ones.
            SubstrateForeignCallsProvider foreignCalls = (SubstrateForeignCallsProvider) gen.getForeignCalls();
            return foreignCalls.lookupForeignCallWithCPUFeatures(foreignCallDescriptor, ((AMD64) gen.target().arch).getFeatures());
        }

        /**
         * The array and string intrinsics that the AMD64 LIR generator can emit inline. A node
         * exists only if the image's target CPU features contain the minimum features of its
         * stub, and the inline operation tests its runtime-checked features at run time, as the
         * stub does. All other stub intrinsics (crypto, digests, BigInteger, Kyber, Dilithium,
         * ArrayFillNode, ...) keep calling their stub.
         */
        private static boolean isArrayOrStringIntrinsic(ValueNode node) {
            return node instanceof ArrayCompareToNode || node instanceof ArrayCopyWithConversionsNode || node instanceof ArrayCopyWithConversionsSingleKillNode ||
                            node instanceof ArrayEqualsNode || node instanceof ArrayIndexOfNode || node instanceof ArrayRegionCompareToNode || node instanceof ArrayRegionEqualsNode ||
                            node instanceof ArrayRegionEqualsWithMaskNode || node instanceof CalcStringAttributesNode || node instanceof CountPositivesNode || node instanceof EncodeArrayNode ||
                            node instanceof IndexOfZeroNode || node instanceof StringCodepointIndexToByteIndexNode || node instanceof StringLatin1InflateNode ||
                            node instanceof StringUTF16CompressNode || node instanceof VectorizedHashCodeNode || node instanceof VectorizedMismatchNode;
        }
    }

    /**
     * Generates a method's prologue and epilogue.
     * <p>
     * Depending on the {@linkplain SubstrateAMD64FrameMap frame map} properties and whether the rbp
     * register is saved by the caller or the callee, we use different forms of prologue and
     * epilogue.
     * <p>
     * If a method doesn't need a frame pointer, we use the following forms:
     *
     * <pre>
     *          |    needsFramePointer = false    |
     *          +---------------------------------+
     *          |   preserveFramePointer = ...    |
     *          |     false      |      true      |
     *  --------+----------------+----------------+
     *          |  ; prologue    |  ; prologue    |
     *          |  sub rsp, #fs  |  push rbp      |
     *          |                |  mov rbp, rsp  |
     *  rbp is  |                |  sub rsp, #fs  |
     *  caller  |                |                |
     *  saved   |  ; epilogue    |  ; epilogue    |
     *          |  add rsp, #fs  |  add rsp, #fs  |
     *          |  ret           |  pop rbp       |
     *          |                |  ret           |
     *  --------+----------------+----------------+
     *          |  ; prologue    |  ; prologue    |
     *          |  push rbp      |  push rbp      |
     *          |  sub rsp, #fs  |  mov rbp, rsp  |
     *  rbp is  |                |  sub rsp, #fs  |
     *  callee  |                |                |
     *  saved   |  ; epilogue    |  ; epilogue    |
     *          |  add rsp, #fs  |  add rsp, #fs  |
     *          |  pop rbp       |  pop rbp       |
     *          |  ret           |  ret           |
     *  --------+----------------+----------------+
     *
     *  Legend:
     *    #fs - frame size
     * </pre>
     * <p>
     * If a method does need a frame pointer, we use the following forms:
     *
     * <pre>
     *          |             needsFramePointer = true              |
     *          +---------------------------------------------------+
     *          |            preserveFramePointer = ...             |
     *          |          false          |          true           |
     *  --------+-------------------------+-------------------------+
     *          |  ; prologue             |  ; prologue             |
     *          |  sub rsp, #fs           |  push rbp               |
     *          |  mov rbp, rsp           |  sub rsp, #fs           |
     *          |                         |  mov #fp[rsp], rbp      |
     *  rbp is  |                         |  mov rbp, #fs+8[rsp]    |
     *  caller  |                         |  mov #fp+8[rsp], rbp    |
     *  saved   |                         |  lea rbp, #fp[rsp]      |
     *          |                         |                         |
     *          |  ; epilogue             |  ; epilogue             |
     *          |  lea rsp, #fs[rbp]      |  lea rsp, #fs-#fp[rbp]  |
     *          |  ret                    |  pop rbp                |
     *          |                         |  ret                    |
     *  --------+-------------------------+-------------------------+
     *          |  ; prologue             |  ; prologue             |
     *          |  push rbp               |  push rbp               |
     *          |  sub rsp, #fs           |  sub rsp, #fs           |
     *          |  mov rbp, rsp           |  mov #fp[rsp], rbp      |
     *  rbp is  |                         |  mov rbp, #fs+8[rsp]    |
     *  callee  |                         |  mov #fp+8[rsp], rbp    |
     *  saved   |                         |  lea rbp, #fp[rsp]      |
     *          |                         |                         |
     *          |  ; epilogue             |  ; epilogue             |
     *          |  lea rsp, #fs[rbp]      |  lea rsp, #fs-#fp[rbp]  |
     *          |  pop rbp                |  pop rbp                |
     *          |  ret                    |  ret                    |
     *  --------+-------------------------+-------------------------+
     *
     *  Legend:
     *    #fs - frame size
     *    #fp - frame pointer save area offset
     * </pre>
     *
     * Note that the platform ABI may require a certain form of prologue/epilogue (e.g., see
     * <a href="https://learn.microsoft.com/en-us/cpp/build/prolog-and-epilog?view=msvc-170">x64
     * prolog and epilog</a> for Windows), so any changes must take all such requirements into
     * account.
     */
    public static class SubstrateAMD64FrameContext implements FrameContext {

        protected final SharedMethod method;
        protected final CallingConvention callingConvention;

        protected SubstrateAMD64FrameContext(SharedMethod method, CallingConvention callingConvention) {
            this.method = method;
            this.callingConvention = callingConvention;
        }

        @Override
        public void enter(CompilationResultBuilder crb) {
            AMD64MacroAssembler asm = (AMD64MacroAssembler) crb.asm;

            makeFrame(crb, asm);
            if (shouldReserveStackFrame(method, crb.frameMap, crb.getLIR())) {
                crb.recordMark(PROLOGUE_DECD_RSP);
            }

            maybeSetFramePointer(crb, asm);

            if (method.hasCalleeSavedRegisters()) {
                VMError.guarantee(!method.isDeoptTarget(), "Deoptimization runtime cannot fill the callee saved registers");
                AMD64CalleeSavedRegisters.singleton().emitSave((AMD64MacroAssembler) crb.asm, crb.frameMap.totalFrameSize(), crb);
            }
            crb.recordMark(PROLOGUE_END);
        }

        protected void makeFrame(CompilationResultBuilder crb, AMD64MacroAssembler asm) {
            if (SubstrateBackend.shouldRandomizeRuntimeCodeOffset(method)) {
                SubstrateBackend.randomizeRuntimeCodeOffset(crb, offset -> {
                    /* The actual code start should be word aligned to avoid slow execution. */
                    int alignedOffset = NumUtil.roundUp(offset, SubstrateTarget.getWordSize());
                    for (int i = 0; i < alignedOffset; i++) {
                        asm.int3();
                    }
                });
            }
            /* Indirect calls must target the marker after the randomized padding. */
            asm.maybeEmitIndirectTargetMarker();
            reserveStackFrame(crb, asm);
        }

        protected final void reserveStackFrame(CompilationResultBuilder crb, AMD64MacroAssembler asm) {
            maybePushBasePointer(crb, asm);
            if (shouldReserveStackFrame(method, crb.frameMap, crb.getLIR())) {
                asm.decrementq(rsp, crb.frameMap.frameSize());
            }
        }

        protected void maybePushBasePointer(CompilationResultBuilder crb, AMD64MacroAssembler asm) {
            SubstrateAMD64FrameMap frameMap = (SubstrateAMD64FrameMap) crb.frameMap;
            if (frameMap.preserveFramePointer() || isCalleeSaved(rbp, frameMap.getRegisterConfig(), method)) {
                asm.push(rbp);
                crb.recordMark(PROLOGUE_PUSH_RBP);
            }
            if (frameMap.preserveFramePointer() && !frameMap.needsFramePointer()) {
                /* We won't be using rbp as a frame pointer, so we form a frame chain here. */
                asm.movq(rbp, rsp);
            }
        }

        /** Establishes rbp as the frame pointer if needed, while taking care of frame chaining. */
        private static void maybeSetFramePointer(CompilationResultBuilder crb, AMD64MacroAssembler asm) {
            SubstrateAMD64FrameMap frameMap = (SubstrateAMD64FrameMap) crb.frameMap;
            if (frameMap.needsFramePointer()) {
                if (frameMap.preserveFramePointer()) {
                    /*
                     * We need to form a frame chain using the frame pointer save area because we
                     * will be using rbp as the frame pointer.
                     */
                    int framePointerSaveAreaOffset = frameMap.getFramePointerSaveAreaOffset();
                    /* So we first store rbp ... */
                    asm.movq(asm.makeAddress(rsp, framePointerSaveAreaOffset), rbp);
                    /* ... then copy the return address ... */
                    asm.movq(rbp, asm.makeAddress(rsp, frameMap.frameSize() + frameMap.getTarget().wordSize));
                    asm.movq(asm.makeAddress(rsp, framePointerSaveAreaOffset + frameMap.getTarget().wordSize), rbp);
                    /* ... and set the frame pointer to [rsp + framePointerSaveAreaOffset]. */
                    asm.leaq(rbp, asm.makeAddress(rsp, framePointerSaveAreaOffset));
                } else {
                    /* Set the frame pointer to [rsp]. */
                    asm.movq(rbp, rsp);
                }
                crb.recordMark(PROLOGUE_SET_FRAME_POINTER);
            }
        }

        @Override
        public void leave(CompilationResultBuilder crb) {
            AMD64MacroAssembler asm = (AMD64MacroAssembler) crb.asm;
            SubstrateAMD64FrameMap frameMap = (SubstrateAMD64FrameMap) crb.frameMap;
            crb.recordMark(SubstrateMarkId.EPILOGUE_START);

            if (method.hasCalleeSavedRegisters()) {
                JavaKind returnKind = method.getSignature().getReturnKind();
                Register returnRegister = null;
                if (returnKind != JavaKind.Void) {
                    returnRegister = frameMap.getRegisterConfig().getReturnRegister(returnKind);
                }
                AMD64CalleeSavedRegisters.singleton().emitRestore(asm, frameMap.totalFrameSize(), returnRegister, crb);
            }

            if (frameMap.needsFramePointer()) {
                int framePointerOffset = frameMap.preserveFramePointer() ? frameMap.getFramePointerSaveAreaOffset() : 0;
                asm.leaq(rsp, asm.makeAddress(rbp, frameMap.frameSize() - framePointerOffset));
                crb.recordMark(SubstrateMarkId.EPILOGUE_INCD_RSP);
            } else if (shouldReserveStackFrame(method, frameMap, crb.getLIR())) {
                asm.incrementq(rsp, frameMap.frameSize());
                crb.recordMark(SubstrateMarkId.EPILOGUE_INCD_RSP);
            }

            if (frameMap.preserveFramePointer() || isCalleeSaved(rbp, frameMap.getRegisterConfig(), method)) {
                asm.pop(rbp);
                crb.recordMark(SubstrateMarkId.EPILOGUE_POP_RBP);
            }
        }

        @Override
        public void returned(CompilationResultBuilder crb) {
            crb.recordMark(SubstrateMarkId.EPILOGUE_END);
        }

    }

    /**
     * Emits a tail jump whose target is processed like a direct call by patching and relocation.
     */
    private static void conditionalTailCall(CompilationResultBuilder crb, AMD64MacroAssembler asm, AMD64Assembler.ConditionFlag condition, ResolvedJavaMethod callTarget) {
        int before = asm.position();
        asm.jcc(condition);
        int after = asm.position();
        crb.recordDirectCall(before, after, callTarget, null);
    }

    /**
     * A caller selected for PLT/GOT dispatch cannot use a direct PC-relative jump. The target must
     * be loaded from its GOT entry.
     *
     * @param jumpThroughRegister clobbered only on the taken slow path. The fast path skips the GOT
     *            load.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    private static void conditionalTailCallViaGOT(CompilationResultBuilder crb, AMD64MacroAssembler asm, AMD64Assembler.ConditionFlag condition, SharedMethod callTarget,
                    Register jumpThroughRegister) {
        int gotEntry = PLTGOTConfiguration.singleton().getMethodGOTEntry(callTarget);
        int gotEntryOffset = GOTAccess.getGOTEntryOffsetFromHeapRegister(gotEntry);

        Label fastPath = new Label();
        asm.jcc(condition.negate(), fastPath);
        int before = asm.position();
        asm.movq(jumpThroughRegister, new AMD64Address(ReservedRegisters.singleton().getHeapBaseRegister(), gotEntryOffset));
        asm.jmp(jumpThroughRegister);
        int after = asm.position();
        crb.recordIndirectCall(before, after, callTarget, null);
        crb.compilationResult.addInfopoint(new GOTCall(before, null, InfopointReason.BYTECODE_POSITION, callTarget));
        asm.bind(fastPath);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    private static boolean shouldCallViaPLTGOT(SharedMethod caller, SharedMethod callee) {
        return PLTGOTConfiguration.isEnabled() && PLTGOTConfiguration.singleton().shouldCallViaPLTGOT(caller, callee);
    }

    protected class TailCallSubstrateAMD64FrameContext extends SubstrateAMD64FrameContext implements FrameContextWithTailCallTrampolines {
        /* Template operation so that frame-context code can invoke instance methods. */
        private static final AMD64SafepointCheckOp SAFEPOINT_CHECK_OP = new AMD64SafepointCheckOp();

        private final SubstrateFrameContextSupport.TailCallTrampolines trampolines = new SubstrateFrameContextSupport.TailCallTrampolines();

        TailCallSubstrateAMD64FrameContext(SharedMethod method, CallingConvention callingConvention) {
            super(method, callingConvention);
        }

        @Override
        protected void makeFrame(CompilationResultBuilder crb, AMD64MacroAssembler asm) {
            if (!frameContextSupport.emitStackOverflowCheckInPrologue(method)) {
                super.makeFrame(crb, asm);
                return;
            }

            if (SubstrateBackend.shouldRandomizeRuntimeCodeOffset(method)) {
                SubstrateBackend.randomizeRuntimeCodeOffset(crb, offset -> {
                    int alignedOffset = NumUtil.roundUp(offset, SubstrateTarget.getWordSize());
                    for (int i = 0; i < alignedOffset; i++) {
                        asm.int3();
                    }
                });
            }
            asm.maybeEmitIndirectTargetMarker();
            makeFrameWithStackOverflowCheck(crb, asm);
        }

        /**
         * Emits the stack overflow check in the method prologue with a tail call to the slow path.
         * The tail call avoids creating an additional frame for the slow path. The jump is still
         * recorded as a call without debug information.
         * <p>
         * The stack trace starts at the caller frame. This is valid for a stack overflow because
         * its top frame is not specified. The check includes the additional space needed by every
         * possible deoptimization frame.
         */
        private void makeFrameWithStackOverflowCheck(CompilationResultBuilder crb, AMD64MacroAssembler asm) {
            /* Materialize the prospective stack pointer in a temporary register. */
            Register temp = getTailCallScratchRegister(crb);

            int deoptFrameSize = SubstrateFrameContextSupport.getDeoptFrameSize(crb);
            /* The return address is already pushed, so subtract it from the total frame size. */
            int frameSize = crb.frameMap.totalFrameSize() - crb.target.arch.getReturnAddressSize();
            /*
             * Use LEA as a three-operand subtraction so the source stack pointer and result can be
             * in different registers without an additional move.
             */
            asm.leaq(temp, new AMD64Address(AMD64.rsp, -(frameSize + deoptFrameSize)));
            asm.cmpq(temp, new AMD64Address(ReservedRegisters.singleton().getThreadRegister(), VMThreadLocalOffsetProvider.getOffset(StackOverflowCheckImpl.stackBoundaryTL)));
            AMD64Assembler.ConditionFlag condition = AMD64Assembler.ConditionFlag.BelowEqual;
            if (SubstrateUtil.HOSTED) {
                SharedMethod callTarget = (SharedMethod) SubstrateFrameContextSupport.getStackOverflowCallTarget(crb, method);
                if (shouldCallViaPLTGOT(method, callTarget)) {
                    conditionalTailCallViaGOT(crb, asm, condition, callTarget, temp);
                } else {
                    conditionalTailCall(crb, asm, condition, callTarget);
                }
            } else {
                asm.jcc(condition, trampolines.createOrGetStackOverflowTrampoline());
            }

            if (deoptFrameSize == 0) {
                /* The temporary value is the new stack pointer. */
                maybePushBasePointer(crb, asm);
                asm.movq(AMD64.rsp, temp);
            } else {
                /* The temporary value includes check-only deoptimization space. */
                reserveStackFrame(crb, asm);
            }
        }

        @Override
        public void leave(CompilationResultBuilder crb) {
            super.leave(crb);

            if (frameContextSupport.emitSafepointCheckInEpilogue(method)) {
                AMD64MacroAssembler asm = (AMD64MacroAssembler) crb.asm;
                /*
                 * The return value must survive the tail call. The stub calling convention
                 * preserves primitive return values in callee-saved registers. An object return
                 * value must also be present in the slow-path reference map, so it uses a
                 * dedicated target with the ForwardReturnValue calling convention.
                 */
                VMError.guarantee(CalleeSavedRegisters.supportedByPlatform(), "Non-object return value is preserved via callee saved registers");
                SAFEPOINT_CHECK_OP.emitCode(crb, asm);
                AMD64Assembler.ConditionFlag condition = SAFEPOINT_CHECK_OP.getConditionFlag();
                if (SubstrateUtil.HOSTED) {
                    SharedMethod callTarget = (SharedMethod) SubstrateFrameContextSupport.getSlowPathSafepointCallTarget(crb, method);
                    if (shouldCallViaPLTGOT(method, callTarget)) {
                        /*
                         * Only the PLT/GOT path needs a scratch register. Stub-calling-convention
                         * methods are callee-saved and normally cannot provide one here.
                         */
                        Register jumpThroughRegister = getTailCallScratchRegister(crb);
                        conditionalTailCallViaGOT(crb, asm, condition, callTarget, jumpThroughRegister);
                    } else {
                        conditionalTailCall(crb, asm, condition, callTarget);
                    }
                } else {
                    asm.jcc(condition, trampolines.createOrGetSlowPathSafepointTrampoline());
                }
            }
        }

        @Override
        public void emitTailCallTrampolines(CompilationResultBuilder crb) {
            AMD64MacroAssembler asm = (AMD64MacroAssembler) crb.asm;
            if (trampolines.isStackOverflowTrampolinePresent()) {
                asm.bind(trampolines.createOrGetStackOverflowTrampoline());
                emitTrampolineCall(crb, asm, SubstrateFrameContextSupport.getStackOverflowCallTarget(crb, method));
            }
            if (trampolines.isSlowPathSafepointTrampolinePresent()) {
                asm.bind(trampolines.createOrGetSlowPathSafepointTrampoline());
                emitTrampolineCall(crb, asm, SubstrateFrameContextSupport.getSlowPathSafepointCallTarget(crb, method));
            }
        }

        private void emitTrampolineCall(CompilationResultBuilder crb, AMD64MacroAssembler asm, ResolvedJavaMethod callTarget) {
            assert !SubstrateUtil.HOSTED;
            /*
             * Runtime-installed code can be outside the range of a direct jump to AOT code. Load
             * the target address into a register and jump through that register.
             */
            Register addressReg = getTailCallScratchRegister(crb);

            int before = asm.position();
            asm.movq(addressReg, SubstrateFrameContextSupport.getCallTargetAddress(callTarget));
            asm.jmp(addressReg);
            /* A trampoline jump does not need an additional CFI marker. */
            int after = asm.position();
            crb.recordIndirectCall(before, after, callTarget, null);
        }

        private Register getTailCallScratchRegister(CompilationResultBuilder crb) {
            assert !method.hasCalleeSavedRegisters() : "The tail call scratch register is not compatible with callee-saved registers";

            /*
             * Prologue and epilogue code can use a non-parameter, non-callee-saved register because
             * the method body is not live at either point. AMD64 has no reserved scratch register.
             */
            Register scratchRegister = AMD64.rbx;
            assert callingConvention.getArguments().stream() //
                            .filter(ValueUtil::isRegister) //
                            .map(ValueUtil::asRegister) //
                            .noneMatch(scratchRegister::equals) : "tail call scratch register must not be an argument";
            assert !crb.frameMap.getRegisterConfig().getCalleeSaveRegisters().contains(scratchRegister) : "tail call scratch register must not be callee saved";
            return scratchRegister;
        }
    }

    /**
     * Generates the prologue of a {@link com.oracle.svm.jvmci.shared.meta.DeoptStub.StubType#EntryStub}
     * method.
     */
    protected static class DeoptEntryStubContext extends SubstrateAMD64FrameContext {
        protected DeoptEntryStubContext(SharedMethod method, CallingConvention callingConvention) {
            super(method, callingConvention);
        }

        @Override
        public void enter(CompilationResultBuilder tasm) {
            AMD64MacroAssembler asm = (AMD64MacroAssembler) tasm.asm;
            RegisterConfig registerConfig = tasm.frameMap.getRegisterConfig();
            Register frameRegister = registerConfig.getFrameRegister();
            Register gpReturnReg = registerConfig.getReturnRegister(JavaKind.Long);
            Register fpReturnReg = registerConfig.getReturnRegister(JavaKind.Double);
            Register firstArgument = ValueUtil.asRegister(callingConvention.getArgument(0));
            assert !firstArgument.equals(gpReturnReg) : "overwriting return register";

            /*
             * Since this is the target for all deoptimizations we must mark the start of this
             * routine as an indirect target.
             */
            asm.maybeEmitIndirectTargetMarker();

            /*
             * Keep the return address slot. The correct return address is written in the stub
             * itself (read more there). The original return address is stored in the deopt slot.
             *
             * Keeping this slot also ensures that the stack pointer is aligned properly.
             */
            asm.subq(registerConfig.getFrameRegister(), FrameAccess.returnAddressSize());

            super.enter(tasm);

            /*
             * Synthesize the parameters for the deopt stub. This needs to be done after enter() to
             * avoid overwriting register values that it might save to the stack.
             */

            /* Pass the address of the frame to deoptimize as first argument. */
            asm.leaq(firstArgument, new AMD64Address(frameRegister, tasm.frameMap.totalFrameSize()));

            /* Copy the original return registers values into the argument registers. */
            asm.movq(ValueUtil.asRegister(callingConvention.getArgument(1)), gpReturnReg);
            asm.movdq(ValueUtil.asRegister(callingConvention.getArgument(2)), fpReturnReg);
        }
    }

    /**
     * Generates the epilogue of a {@link com.oracle.svm.jvmci.shared.meta.DeoptStub.StubType#ExitStub}
     * method.
     *
     * Note no special handling is necessary for CFI as this will be a direct call from the
     * {@link com.oracle.svm.jvmci.shared.meta.DeoptStub.StubType#EntryStub}.
     */
    protected static class DeoptExitStubContext extends SubstrateAMD64FrameContext {
        protected DeoptExitStubContext(SharedMethod method, CallingConvention callingConvention) {
            super(method, callingConvention);
        }

        @Override
        public void enter(CompilationResultBuilder tasm) {
            AMD64MacroAssembler asm = (AMD64MacroAssembler) tasm.asm;

            /* The new stack pointer is passed in as the first method parameter. */
            Register firstParameter = ValueUtil.asRegister(callingConvention.getArgument(0));
            asm.movq(rsp, firstParameter);
            /*
             * Compensate that we set the stack pointer after the return address was pushed. Note
             * that the "new" frame location does not have a valid return address at this point.
             * That is OK because the return address for the deoptimization target frame will be
             * patched into this location.
             *
             * We make space for at least 2 return address sizes. This ensures the stack is 16 byte
             * aligned. If the compiler uses a relative base pointer (rbp register) to remember the
             * old stack pointer, we use the additional space to store this value.
             */
            asm.subq(rsp, 2 * FrameAccess.returnAddressSize());

            /*
             * Save the floating point return value (which is the third argument to the function)
             * onto the stack so that it can be restored on leave. We don't actually require the gp
             * return value to be pushed on the stack, but we must ensure the stack is 16 byte
             * aligned, so we push it anyway.
             */
            asm.push(ValueUtil.asRegister(callingConvention.getArgument(1)));
            asm.push(ValueUtil.asRegister(callingConvention.getArgument(2)));

            super.enter(tasm);
        }

        @Override
        public void leave(CompilationResultBuilder tasm) {
            AMD64MacroAssembler asm = (AMD64MacroAssembler) tasm.asm;
            RegisterConfig registerConfig = tasm.frameMap.getRegisterConfig();
            Register gpReturnReg = registerConfig.getReturnRegister(JavaKind.Long);
            Register fpReturnReg = registerConfig.getReturnRegister(JavaKind.Double);

            super.leave(tasm);

            /*
             * Restore the floating point return value from the stack into the floating point return
             * register. The general purpose register is returned by the rewriteStackStub function.
             */
            asm.movq(fpReturnReg, new AMD64Address(rsp, 0));
            asm.addq(rsp, 8);
            asm.pop(gpReturnReg);

            /*
             * If the compiler uses a relative base pointer, we restore it again here. Otherwise we
             * need to skip over it to restore the stack.
             */
            if (((SubstrateAMD64RegisterConfig) tasm.frameMap.getRegisterConfig()).shouldUseBasePointer()) {
                asm.pop(rbp);
            } else {
                asm.addq(rsp, 8);
            }
        }
    }

    static class SubstrateReferenceMapBuilderFactory implements FrameMap.ReferenceMapBuilderFactory {
        @Override
        public ReferenceMapBuilder newReferenceMapBuilder(int totalFrameSize) {
            return new SubstrateReferenceMapBuilder(totalFrameSize);
        }
    }

    public static final class SubstrateAMD64StrategySwitchOp extends jdk.graal.compiler.lir.amd64.AMD64ControlFlow.StrategySwitchOp {
        public static final LIRInstructionClass<SubstrateAMD64StrategySwitchOp> TYPE = LIRInstructionClass.create(SubstrateAMD64StrategySwitchOp.class);

        private SubstrateAMD64StrategySwitchOp(SwitchStrategy strategy, LabelRef[] keyTargets, LabelRef defaultTarget, AllocatableValue key, AllocatableValue scratch) {
            super(TYPE, strategy, keyTargets, defaultTarget, key, scratch);
        }

        @Override
        protected void emitObjectComparison(CompilationResultBuilder crb, AMD64MacroAssembler masm, Register keyRegister, Register scratchRegister, JavaConstant jc) {
            if (jc instanceof CompressibleConstant constant && !jc.isNull()) {
                /*
                 * Strategy-switch object keys are uncompressed hub references, so compressed object
                 * constants must be uncompressed before the pointer compare.
                 */
                assert !constant.isCompressed() : constant;
                SubstrateAMD64MoveFactory.LoadCompressedObjectConstantOp.emitLoadObjectConstant(crb, masm, scratchRegister, constant, ReservedRegisters.singleton().getHeapBaseRegister(),
                                getCompressEncoding().getShift());
                masm.cmpptr(keyRegister, scratchRegister);
            } else {
                super.emitObjectComparison(crb, masm, keyRegister, scratchRegister, jc);
            }
        }
    }

    private class SubstrateAMD64MoveFactory extends AMD64MoveFactory {
        private final SharedMethod method;
        private final LIRKindTool lirKindTool;

        SubstrateAMD64MoveFactory(BackupSlotProvider backupSlotProvider, SharedMethod method, LIRKindTool lirKindTool) {
            super(backupSlotProvider);
            this.method = method;
            this.lirKindTool = lirKindTool;
        }

        @Override
        public boolean allowConstantToStackMove(Constant constant) {
            if (constant instanceof SubstrateObjectConstant && method.isDeoptTarget()) {
                return false;
            }
            return super.allowConstantToStackMove(constant);
        }

        private static JavaConstant getZeroConstant(AllocatableValue dst) {
            int size = dst.getPlatformKind().getSizeInBytes() * Byte.SIZE;
            switch (size) {
                case 32:
                    return JavaConstant.INT_0;
                case 64:
                    return JavaConstant.LONG_0;
                default:
                    throw VMError.shouldNotReachHereUnexpectedInput(size); // ExcludeFromJacocoGeneratedReport
            }
        }

        private static AMD64LIRInstruction createLoadMethodPointerConstant(AllocatableValue dst, SubstrateMethodPointerConstant constant) {
            if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
                if (constant.getMethod() instanceof SharedMethod sharedMethod && sharedMethod.forceIndirectCall()) {
                    DynamicImageLayerInfo dynamicImageLayerInfo = DynamicImageLayerInfo.singleton();
                    if (dynamicImageLayerInfo.isMethodCompilationDelayed(sharedMethod)) {
                        return new AMD64CGlobalDataDirectLoadAddressOp(dynamicImageLayerInfo.getSymbolForDelayedMethod(sharedMethod), dst);
                    } else {
                        /*
                         * AMD64LoadMethodRefConstantOp retrieves the address via a PC-relative
                         * load. This is not possible to do in extension layers when referring to
                         * methods defined in prior layers.
                         */
                        var methodLocation = dynamicImageLayerInfo.getPriorLayerMethodLocation(sharedMethod);
                        return new AMD64CGlobalDataDirectLoadAddressOp(methodLocation.base(), dst, methodLocation.offset());
                    }
                }
            }

            return new AMD64LoadMethodRefConstantOp(dst, constant);
        }

        private static AMD64LIRInstruction createLoadMethodOffsetConstant(AllocatableValue dst, SubstrateMethodOffsetConstant constant) {
            if (ImageLayerBuildingSupport.buildingExtensionLayer()) {
                if (MethodRefSupport.getMethod(constant.offset()) instanceof SharedMethod sharedMethod && sharedMethod.forceIndirectCall()) {
                    DynamicImageLayerInfo dynamicImageLayerInfo = DynamicImageLayerInfo.singleton();
                    if (dynamicImageLayerInfo.isMethodCompilationDelayed(sharedMethod)) {
                        return new AMD64LoadLayeredMethodOffsetConstantOp(dynamicImageLayerInfo.getSymbolForDelayedMethod(sharedMethod), dst, 0);
                    } else {
                        var methodLocation = dynamicImageLayerInfo.getPriorLayerMethodLocation(sharedMethod);
                        return new AMD64LoadLayeredMethodOffsetConstantOp(methodLocation.base(), dst, methodLocation.offset());
                    }
                }
            }

            return new AMD64LoadMethodRefConstantOp(dst, constant);
        }

        @Override
        public AMD64LIRInstruction createLoad(AllocatableValue dst, Constant src) {
            if (CompressedNullConstant.COMPRESSED_NULL.equals(src)) {
                return super.createLoad(dst, getZeroConstant(dst));
            } else if (src instanceof CompressibleConstant constant) {
                return loadObjectConstant(dst, constant);
            } else if (src instanceof SubstrateMethodOffsetConstant constant) {
                return createLoadMethodOffsetConstant(dst, constant);
            } else if (src instanceof SubstrateMethodPointerConstant constant) {
                return createLoadMethodPointerConstant(dst, constant);
            }
            return super.createLoad(dst, src);
        }

        @Override
        public LIRInstruction createStackLoad(AllocatableValue dst, Constant src) {
            if (CompressedNullConstant.COMPRESSED_NULL.equals(src)) {
                return super.createStackLoad(dst, getZeroConstant(dst));
            } else if (src instanceof CompressibleConstant constant) {
                return loadObjectConstant(dst, constant);
            } else if (src instanceof SubstrateMethodOffsetConstant constant) {
                return createLoadMethodOffsetConstant(dst, constant);
            } else if (src instanceof SubstrateMethodPointerConstant constant) {
                return createLoadMethodPointerConstant(dst, constant);
            }
            return super.createStackLoad(dst, src);
        }

        @Override
        public Register getPreferredGeneralPurposeScratchRegister() {
            return ReservedRegisters.singleton().getCodeBaseRegister();
        }

        @Override
        public boolean canInlineConstant(Constant c) {
            if (SubstrateOptions.useCompressedReferences()) {
                if (CompressedNullConstant.COMPRESSED_NULL.equals(c)) {
                    return true;
                } else if (c instanceof CompressibleConstant) {
                    return ((CompressibleConstant) c).isCompressed();
                }
            }
            return super.canInlineConstant(c);
        }

        private AMD64LIRInstruction loadObjectConstant(AllocatableValue dst, CompressibleConstant constant) {
            ConstantReflectionProvider constantReflection = getProviders().getConstantReflection();
            if (!constant.isCompressed() && AMD64ImageHeapAddressOptimizationPhase.canOptimize(constant, constantReflection)) {
                return new LoadUncompressedImageHeapConstantOp(dst, constant);
            }

            RegisterValue heapBase = ReservedRegisters.singleton().getHeapBaseRegister().asValue();
            return new LoadCompressedObjectConstantOp(dst, constant, heapBase, getCompressEncoding(), lirKindTool);
        }

        /*
         * The constant denotes the result produced by this node. Thus if the constant is
         * compressed, the result must be compressed and vice versa. Both compressed and
         * uncompressed constants can be loaded by compiled code.
         *
         * Method getConstant() could uncompress the constant value from the node input. That would
         * require a few indirections and an allocation of an uncompressed constant. The allocation
         * could be eliminated if we stored uncompressed ConstantValue as input. But as this method
         * looks performance-critical, it is still faster to memorize the original constant in the
         * node.
         */
        public static final class LoadCompressedObjectConstantOp extends PointerCompressionOp implements LoadConstantOp {
            public static final LIRInstructionClass<LoadCompressedObjectConstantOp> TYPE = LIRInstructionClass.create(LoadCompressedObjectConstantOp.class);
            private final CompressibleConstant constant;

            static Constant asCompressed(CompressibleConstant constant) {
                // We only want compressed references in code
                return constant.isCompressed() ? constant : constant.compress();
            }

            LoadCompressedObjectConstantOp(AllocatableValue result, CompressibleConstant constant, AllocatableValue baseRegister, CompressEncoding encoding, LIRKindTool lirKindTool) {
                super(TYPE, result, new ConstantValue(lirKindTool.getNarrowOopKind(), asCompressed(constant)), baseRegister, encoding, true, lirKindTool);
                this.constant = constant;
            }

            @Override
            public Constant getConstant() {
                return constant;
            }

            @Override
            public void emitCode(CompilationResultBuilder crb, AMD64MacroAssembler masm) {
                /*
                 * WARNING: must NOT have side effects. Preserve the flags register!
                 */
                emitLoadObjectConstant(crb, masm, getResultRegister(), constant, getBaseRegister(), getShift());
            }

            static void emitLoadObjectConstant(CompilationResultBuilder crb, AMD64MacroAssembler masm, Register resultReg, CompressibleConstant constant, Register baseReg, int shift) {
                int referenceSize = ObjectLayout.singleton().getReferenceSize();
                Constant inputConstant = asCompressed(constant);
                if (masm.inlineObjects()) {
                    crb.recordInlineDataInCode(inputConstant);
                    if (referenceSize == 4) {
                        masm.movl(resultReg, 0xDEADDEAD, true);
                    } else {
                        masm.movq(resultReg, 0xDEADDEADDEADDEADL, true);
                    }
                } else {
                    AMD64Address address = (AMD64Address) crb.recordDataReferenceInCode(inputConstant, referenceSize);
                    if (referenceSize == 4) {
                        masm.movl(resultReg, address);
                    } else {
                        masm.movq(resultReg, address);
                    }
                }
                if (!constant.isCompressed()) { // the result is expected to be uncompressed
                    boolean preserveFlagsRegister = true;
                    emitUncompressWithBaseRegister(masm, resultReg, baseReg, shift, preserveFlagsRegister);
                }
            }

            @Override
            public boolean canRematerializeToStack() {
                /* This operation MUST have a register as its destination. */
                return false;
            }
        }
    }

    private FrameMapBuilder newFrameMapBuilder(RegisterConfig registerConfig, SharedMethod method) {
        FrameMap frameMap = new SubstrateAMD64FrameMap(getCodeCache(), (SubstrateAMD64RegisterConfig) registerConfig, new SubstrateReferenceMapBuilderFactory(), method);
        return new AMD64FrameMapBuilder(frameMap, getCodeCache(), registerConfig);
    }

    /**
     * Bytecode handlers are tail-dispatched like interpreter codelets. A handler that does not use
     * the stack and cannot call does not need the alignment-only frame reservation that ordinary
     * AMD64 methods use to align the stack at call sites.
     */
    private static boolean shouldReserveStackFrame(SharedMethod method, FrameMap frameMap, LIR lir) {
        SubstrateAMD64FrameMap substrateFrameMap = (SubstrateAMD64FrameMap) frameMap;
        if (!SubstrateUtil.HOSTED || !InterpreterSupport.isEnabled() || !InterpreterSupport.singleton().isInterpreterBytecodeHandlerStub(method)) {
            return true;
        }
        if (substrateFrameMap.preserveFramePointer() || substrateFrameMap.needsFramePointer() || method.hasCalleeSavedRegisters()) {
            return true;
        }
        /* Explicit handler safepoints have a slow-path call in the final LIR. */
        return frameMap.frameNeedsAllocating() || lirRequiresStackFrame(lir);
    }

    private static boolean lirRequiresStackFrame(LIR lir) {
        class StackSlotFinder implements ValueConsumer {
            private boolean found;

            @Override
            public void visitValue(Value value, LIRInstruction.OperandMode mode, EnumSet<LIRInstruction.OperandFlag> flags) {
                found |= isStackSlot(value);
            }

            boolean found() {
                return found;
            }
        }
        StackSlotFinder stackSlotFinder = new StackSlotFinder();
        for (int blockId : lir.getBlocks()) {
            if (!LIR.isBlockDeleted(blockId)) {
                for (LIRInstruction op : lir.getLIRforBlock(lir.getBlockById(blockId))) {
                    if (op instanceof AMD64Call.CallOp || op.modifiesStackPointer()) {
                        return true;
                    }
                    op.visitEachValueForward(stackSlotFinder);
                    op.visitEachState(stackSlotFinder);
                    if (stackSlotFinder.found()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * AMD64 Substrate VM specific frame map.
     * <p>
     * The layout is basically the same as {@link AMD64FrameMap} except that space for rbp is also
     * reserved when rbp is callee saved, not just if {@link #preserveFramePointer} is true, and
     * that space for the frame pointer save area is reserved at the end of the overflow argument
     * area if {@link #needsFramePointer} is true.
     *
     * <pre>
     *   Base       Contents
     *
     *            :                                :  -----
     *   caller   | incoming overflow argument n   |    ^
     *   frame    :     ...                        :    | positive
     *            | incoming overflow argument 0   |    | offsets
     *   ---------+--------------------------------+---------------------
     *   current  | return address                 |    |            ^
     *   frame    +--------------------------------+    |            |
     *            | preserved rbp                  |    |            |
     *            | iff preserveFramePointer       |    |            |
     *            |     || rbp is callee saved     |    |            |
     *            +--------------------------------+    |            |    -----
     *            |                                |    |            |      |
     *            : callee save area               :    |            |      |
     *            |                                |    |            |      |
     *            +--------------------------------+    |            |      |
     *            | spill slot 0                   |    | negative   |      |
     *            :     ...                        :    v offsets    |      |
     *            | spill slot n                   |  -----        total  frame
     *            +--------------------------------+               frame  size
     *            | alignment padding              |               size     |
     *            +--------------------------------+  -----          |      |
     *            | frame pointer save area        |    ^            |      |
     *            | iff needsFramePointer          |    |            |      |
     *            +--------------------------------+    |            |      |
     *            | outgoing overflow argument n   |    |            |      |
     *            :     ...                        :    | positive   |      |
     *            | outgoing overflow argument 0   |    | offsets    v      v
     *    %sp--&gt;  +--------------------------------+---------------------------
     *
     * </pre>
     *
     * The frame pointer save area actually serves two purposes:
     * <ul>
     * <li>If {@link #preserveFramePointer} is true, it is used for
     * {@linkplain SubstrateAMD64FrameContext#maybeSetFramePointer frame chaining}.
     * <li>If {@link #preserveFramePointer} is false, it is used as a spill slot in
     * {@linkplain FramePointerPhase}.
     * </ul>
     */
    static class SubstrateAMD64FrameMap extends AMD64FrameMap {
        /**
         * If true, space for the {@linkplain #allocateFramePointerSaveArea frame pointer save area}
         * is reserved, and the {@linkplain SubstrateAMD64FrameContext frame context} establishes
         * rbp as the {@linkplain SubstrateAMD64FrameContext#maybeSetFramePointer frame pointer}.
         */
        private boolean needsFramePointer;

        /** The offset at which the frame pointer save area is located. */
        private int framePointerSaveAreaOffset = -1;

        private StackSlot interpreterData;
        private StackSlot interpreterLeaveData;

        SubstrateAMD64FrameMap(CodeCacheProvider codeCache, SubstrateAMD64RegisterConfig registerConfig, ReferenceMapBuilderFactory referenceMapFactory, SharedMethod method) {
            super(codeCache, registerConfig, referenceMapFactory, registerConfig.shouldUseBasePointer());
            if (!preserveFramePointer() && isCalleeSaved(rbp, registerConfig, method)) {
                assert initialSpillSize == returnAddressSize() && spillSize == initialSpillSize : "rbp must be right after the return address";
                initialSpillSize += getTarget().wordSize;
                spillSize += getTarget().wordSize;
            }
        }

        void allocateInterpreterData() {
            assert interpreterData == null;
            interpreterData = allocateStackMemory(AMD64InterpreterStubs.sizeOfInterpreterData(), getTarget().wordSize);
        }

        StackSlot getInterpreterData() {
            return interpreterData;
        }

        void allocateInterpreterLeaveData() {
            assert interpreterLeaveData == null;
            interpreterLeaveData = allocateStackMemory(2 * getTarget().wordSize, getTarget().wordSize);
        }

        StackSlot getInterpreterLeaveData() {
            return interpreterLeaveData;
        }

        private boolean finalized;

        @Override
        public void finish() {
            finalized = true;
            if (needsFramePointer) {
                allocateFramePointerSaveArea();
            }
            super.finish();
        }

        /**
         * Reserves space for the frame pointer save area at the end of the overflow argument area.
         * <p>
         * If {@link #preserveFramePointer} is true, it also includes an additional slot for the
         * return address.
         */
        private void allocateFramePointerSaveArea() {
            assert framePointerSaveAreaOffset == -1;
            int framePointerSaveAreaSize = getTarget().wordSize;
            if (preserveFramePointer()) {
                framePointerSaveAreaSize += returnAddressSize();
            }
            framePointerSaveAreaOffset = NumUtil.roundUp(outgoingSize, framePointerSaveAreaSize);
            reserveOutgoing(framePointerSaveAreaOffset + framePointerSaveAreaSize);
        }

        void setNeedsFramePointer() {
            assert !finalized;
            needsFramePointer = true;
        }

        boolean needsFramePointer() {
            assert finalized;
            return needsFramePointer;
        }

        int getFramePointerSaveAreaOffset() {
            assert needsFramePointer() : "no frame pointer save area";
            assert framePointerSaveAreaOffset != -1;
            return framePointerSaveAreaOffset;
        }
    }

    private static boolean isCalleeSaved(Register register, RegisterConfig config, SharedMethod method) {
        RegisterAttributes registerAttributes = config.getAttributesMap().get(register.number);
        return registerAttributes.isCalleeSave() || registerAttributes.isAllocatable() && method.hasCalleeSavedRegisters();
    }

    @Override
    public LIRGenerationResult newLIRGenerationResult(CompilationIdentifier compilationId, LIR lir, RegisterAllocationConfig registerAllocationConfig, StructuredGraph graph, Object stub) {
        SharedMethod method = (SharedMethod) graph.method();

        SubstrateCallingConventionKind ccKind = method.getCallingConventionKind();
        SubstrateCallingConventionType ccType = ccKind.isCustom() ? method.getCustomCallingConventionType() : ccKind.toType(false);
        CallingConvention callingConvention = CodeUtil.getCallingConvention(getCodeCache(), ccType, method, this);
        LIRGenerationResult lirGenerationResult = new SubstrateLIRGenerationResult(compilationId, lir, newFrameMapBuilder(registerAllocationConfig.getRegisterConfig(), method), callingConvention,
                        registerAllocationConfig, method);

        FrameMap frameMap = ((FrameMapBuilderTool) lirGenerationResult.getFrameMapBuilder()).getFrameMap();
        DeoptStub.StubType stubType = method.getDeoptStubType();

        /*
         * Ristretto currently makes this path reachable during analysis. Avoid accessing the
         * hosted-only CallVariant in that case until GR-74744 is fixed.
         */
        if (SubstrateUtil.HOSTED) {
            InterpreterJNIUpcallStubGuestValue jniAnnotation = InterpreterJNIUpcallStubGuestValue.get(method);
            if (jniAnnotation != null && jniAnnotation.callVariant() == CallVariant.VARARGS) {
                assert InterpreterSupport.isEnabled();
                ((SubstrateAMD64FrameMap) frameMap).allocateInterpreterData();
            }
            if (stubType == DeoptStub.StubType.InterpreterFFMUpcallStub) {
                assert InterpreterSupport.isEnabled();
                ((SubstrateAMD64FrameMap) frameMap).allocateInterpreterData();
            }
        }
        if (stubType == DeoptStub.StubType.InterpreterEnterStub) {
            assert InterpreterSupport.isEnabled();
            ((SubstrateAMD64FrameMap) frameMap).allocateInterpreterData();
        } else if (stubType == DeoptStub.StubType.InterpreterLeaveStub || stubType == DeoptStub.StubType.InterpreterNativeDowncallStub) {
            assert InterpreterSupport.isEnabled();
            ((SubstrateAMD64FrameMap) frameMap).allocateInterpreterLeaveData();
        }

        return lirGenerationResult;
    }

    protected static boolean isVectorizationTarget() {
        return ((AMD64) SubstrateTarget.getArchitecture()).getFeatures().contains(AMD64.CPUFeature.AVX);
    }

    protected AMD64ArithmeticLIRGenerator createArithmeticLIRGen(RegisterValue nullRegisterValue) {
        if (isVectorizationTarget()) {
            return AMD64VectorArithmeticLIRGenerator.create(nullRegisterValue, SubstrateTarget.getArchitecture());
        } else {
            return new AMD64ArithmeticLIRGenerator(nullRegisterValue);
        }
    }

    protected AMD64MoveFactoryBase createMoveFactory(LIRGenerationResult lirGenRes, BackupSlotProvider backupSlotProvider) {
        SharedMethod method = ((SubstrateLIRGenerationResult) lirGenRes).getMethod();
        AMD64MoveFactoryBase factory = new SubstrateAMD64MoveFactory(backupSlotProvider, method, createLirKindTool());
        if (isVectorizationTarget()) {
            factory = new AMD64VectorMoveFactory(factory, backupSlotProvider,
                            AMD64Assembler.AMD64SIMDInstructionEncoding.forFeatures(((AMD64) SubstrateTarget.getArchitecture()).getFeatures()));
        }
        return factory;
    }

    private static final class SubstrateAMD64LIRKindTool extends AMD64LIRKindTool implements AMD64SimdLIRKindTool {
        @Override
        public LIRKind getNarrowOopKind() {
            PlatformKind kind = SubstrateOptions.useCompressedReferences() ? AMD64Kind.DWORD : AMD64Kind.QWORD;
            return LIRKind.compressedReference(kind);
        }

        @Override
        public LIRKind getNarrowPointerKind() {
            throw VMError.shouldNotReachHereAtRuntime(); // ExcludeFromJacocoGeneratedReport
        }
    }

    protected LIRKindTool createLirKindTool() {
        return new SubstrateAMD64LIRKindTool();
    }

    protected class SubstrateAMD64VectorLIRGenerator extends SubstrateAMD64LIRGenerator {
        public SubstrateAMD64VectorLIRGenerator(LIRKindTool lirKindTool, AMD64ArithmeticLIRGenerator arithmeticLIRGen, MoveFactory moveFactory, Providers providers,
                        LIRGenerationResult lirGenRes) {
            super(lirKindTool, arithmeticLIRGen, moveFactory, providers, lirGenRes);
        }

        @Override
        public Variable emitIntegerTestMove(Value left, Value right, Value trueValue, Value falseValue) {
            if (arithmeticLIRGen instanceof AMD64VectorArithmeticLIRGenerator vectorGen) {
                Variable vectorResult = vectorGen.emitVectorIntegerTestMove(left, right, trueValue, falseValue);
                if (vectorResult != null) {
                    return vectorResult;
                }
            }
            return super.emitIntegerTestMove(left, right, trueValue, falseValue);
        }

        @Override
        public Variable emitConditionalMove(PlatformKind cmpKind, Value left, Value right, Condition cond, boolean unorderedIsTrue, Value trueValue, Value falseValue) {
            if (arithmeticLIRGen instanceof AMD64VectorArithmeticLIRGenerator vectorGen) {
                Variable vectorResult = vectorGen.emitVectorConditionalMove(cmpKind, left, right, cond, unorderedIsTrue, trueValue, falseValue);
                if (vectorResult != null) {
                    return vectorResult;
                }
            }
            return super.emitConditionalMove(cmpKind, left, right, cond, unorderedIsTrue, trueValue, falseValue);
        }

        @Override
        public Value emitConstant(LIRKind kind, Constant constant) {
            int length = kind.getPlatformKind().getVectorLength();
            if (length == 1) {
                return super.emitConstant(kind, constant);
            } else if (constant instanceof SimdConstant simd) {
                /*
                 * JVMCI doesn't have a 16-bit vector kind. Two-byte constants are assigned a 32-bit
                 * kind instead.
                 */
                boolean specialCaseTwoBytes = kind.getPlatformKind().equals(AMD64Kind.V32_BYTE) && simd.getSerializedSize() == 2;
                assert specialCaseTwoBytes || simd.getVectorLength() == length : constant + " " + length;
                return super.emitConstant(kind, simd);
            } else {
                return super.emitConstant(kind, SimdConstant.broadcast(constant, length));
            }
        }

        @Override
        public Variable emitReverseBytes(Value input) {
            AMD64Kind kind = (AMD64Kind) input.getPlatformKind();
            if (kind.getVectorLength() == 1) {
                return super.emitReverseBytes(input);
            }
            return ((AMD64VectorArithmeticLIRGenerator) getArithmetic()).emitReverseBytes(input);
        }
    }

    @Override
    public LIRGeneratorTool newLIRGenerator(LIRGenerationResult lirGenRes) {
        RegisterValue nullRegisterValue = ReservedRegisters.singleton().getHeapBaseRegister().asValue();
        AMD64ArithmeticLIRGenerator arithmeticLIRGen = createArithmeticLIRGen(nullRegisterValue);
        BackupSlotProvider backupSlotProvider = new BackupSlotProvider(lirGenRes.getFrameMapBuilder());
        AMD64MoveFactoryBase moveFactory = createMoveFactory(lirGenRes, backupSlotProvider);
        if (isVectorizationTarget()) {
            return new SubstrateAMD64VectorLIRGenerator(createLirKindTool(), arithmeticLIRGen, moveFactory, getProviders(), lirGenRes);
        } else {
            return new SubstrateAMD64LIRGenerator(createLirKindTool(), arithmeticLIRGen, moveFactory, getProviders(), lirGenRes);
        }
    }

    protected AMD64NodeMatchRules createMatchRules(LIRGeneratorTool lirGen) {
        if (isVectorizationTarget()) {
            return new AMD64VectorNodeMatchRules(lirGen);
        } else {
            return new AMD64NodeMatchRules(lirGen);
        }
    }

    @Override
    public NodeLIRBuilderTool newNodeLIRBuilder(StructuredGraph graph, LIRGeneratorTool lirGen) {
        assert PreLIRGraphVerifier.createInstance(graph.getOptions()).verify(graph) : "Graph must verify pre LIR";
        AMD64NodeMatchRules nodeMatchRules = createMatchRules(lirGen);
        return new SubstrateAMD64NodeLIRBuilder(graph, lirGen, nodeMatchRules);
    }

    @Override
    public CompilationResultBuilder newCompilationResultBuilder(LIRGenerationResult lirGenResult, FrameMap frameMap, CompilationResult compilationResult, CompilationResultBuilderFactory factory,
                    EntryPointDecorator entryPointDecorator) {
        LIR lir = lirGenResult.getLIR();
        OptionValues options = lir.getOptions();
        AMD64MacroAssembler masm = createAssembler(options);
        if (!SubstrateUtil.HOSTED && ConstantBlindingInstance.shouldForce4ByteDisplacements(options)) {
            masm.setForce4ByteNonZeroDisplacements(true);
        }
        PatchConsumerFactory patchConsumerFactory;
        if (SubstrateUtil.HOSTED) {
            patchConsumerFactory = PatchConsumerFactory.HostedPatchConsumerFactory.factory();
        } else {
            patchConsumerFactory = PatchConsumerFactory.NativePatchConsumerFactory.factory();
        }
        masm.setCodePatchingAnnotationConsumer(patchConsumerFactory.newConsumer(compilationResult));
        SharedMethod method = ((SubstrateLIRGenerationResult) lirGenResult).getMethod();
        DeoptStub.StubType stubType = method.getDeoptStubType();
        DataBuilder dataBuilder = new SubstrateDataBuilder();
        CallingConvention callingConvention = lirGenResult.getCallingConvention();
        FrameContext frameContext = createFrameContext(method, stubType, callingConvention);
        DebugContext debug = lir.getDebug();
        Register uncompressedNullRegister = ReservedRegisters.singleton().getHeapBaseRegister();
        CompilationResultBuilder crb = factory.createBuilder(getProviders(), frameMap, masm, dataBuilder, frameContext, options, debug, compilationResult, uncompressedNullRegister, lir);
        boolean reserveStackFrame = shouldReserveStackFrame(method, frameMap, lir);
        int totalFrameSize = reserveStackFrame ? frameMap.totalFrameSize() : frameMap.totalFrameSize() - frameMap.frameSize();
        crb.setTotalFrameSize(totalFrameSize);
        var sharedCompilationResult = (SharedCompilationResult) compilationResult;
        var substrateAMD64FrameMap = (SubstrateAMD64FrameMap) frameMap;
        sharedCompilationResult.setFrameSize(reserveStackFrame ? substrateAMD64FrameMap.frameSize() : 0);
        if (SubstrateUtil.HOSTED) {
            sharedCompilationResult.setCodeAlignment(SubstrateOptions.buildTimeCodeAlignment(options));
        }
        if (substrateAMD64FrameMap.needsFramePointer()) {
            sharedCompilationResult.setFramePointerSaveAreaOffset(substrateAMD64FrameMap.getFramePointerSaveAreaOffset());
        }
        return crb;
    }

    @Override
    public AMD64MacroAssembler createAssembler(OptionValues options) {
        if (SubstrateControlFlowIntegrity.useSoftwareCFI()) {
            return new AMD64SoftwareCFISubstrateMacroAssembler(getTarget(), options, true);
        }
        return new SubstrateAMD64MacroAssembler(getTarget(), options, true);
    }

    protected FrameContext createFrameContext(SharedMethod method, DeoptStub.StubType stubType, CallingConvention callingConvention) {
        // GR-60556: This should compose better with custom stub frame contexts.
        if (stubType == DeoptStub.StubType.NoDeoptStub && frameContextSupport.canEmitTailCalls(method)) {
            return new TailCallSubstrateAMD64FrameContext(method, callingConvention);
        }
        return switch (stubType) {
            case EntryStub -> new DeoptEntryStubContext(method, callingConvention);
            case ExitStub -> new DeoptExitStubContext(method, callingConvention);
            case InterpreterEnterStub -> {
                assert InterpreterSupport.isEnabled();
                yield new AMD64InterpreterStubs.InterpreterEnterStubContext(method, callingConvention);
            }
            case InterpreterJNIUpcallStub -> {
                /*
                 * Ristretto currently makes this frame context reachable during analysis. As it uses a hosted type explicitly
                 * avoid it in that case until GR-74744 is fixed.
                 */
                if (SubstrateUtil.HOSTED) {
                    assert InterpreterSupport.isEnabled();
                    yield new AMD64InterpreterStubs.InterpreterJNIUpcallStubContext(method, callingConvention);
                } else {
                    throw VMError.shouldNotReachHere("JNI interpreter stubs cannot be generated at run-time");
                }
            }
            case InterpreterFFMUpcallStub -> {
                if (SubstrateUtil.HOSTED) {
                    assert InterpreterSupport.isEnabled();
                    yield new AMD64InterpreterStubs.InterpreterFFMUpcallStubContext(method, callingConvention);
                } else {
                    throw VMError.shouldNotReachHere("FFM interpreter stubs cannot be generated at run-time");
                }
            }
            case InterpreterLeaveStub -> {
                assert InterpreterSupport.isEnabled();
                yield new AMD64InterpreterStubs.InterpreterLeaveStubContext(method, callingConvention);
            }
            case InterpreterNativeDowncallStub -> {
                assert InterpreterSupport.isEnabled();
                yield new AMD64InterpreterStubs.InterpreterNativeDowncallStubContext(method, callingConvention);
            }
            case InterpreterDeoptEntryPointStub -> {
                assert InterpreterSupport.isEnabled();
                assert SubstrateOptions.useRistretto();
                yield new AMD64InterpreterStubs.InterpreterEntryPointStubFrameContext(method, callingConvention);

            }
            case NoDeoptStub -> new SubstrateAMD64FrameContext(method, callingConvention);
        };
    }

    @Override
    public BasePhase<CoreProviders> newAddressLoweringPhase(CodeCacheProvider codeCache) {
        CompressEncoding compressEncoding = ImageSingletons.lookup(CompressEncoding.class);
        return new AddressLoweringByNodePhase(new SubstrateAMD64AddressLowering(compressEncoding));
    }

    @Override
    public CompiledCode createCompiledCode(ResolvedJavaMethod method, CompilationRequest compilationRequest, CompilationResult compilationResult, boolean isDefault, OptionValues options) {
        return new SubstrateCompiledCode(compilationResult);
    }

    @Override
    public void emitCode(CompilationResultBuilder crb, ResolvedJavaMethod installedCodeOwner, EntryPointDecorator entryPointDecorator) {
        crb.emitLIR();
        if (GraalOptions.OptimizeLongJumps.getValue(crb.getOptions())) {
            optimizeLongJumps(crb);
        }
        if (crb.frameContext instanceof FrameContextWithTailCallTrampolines frameContext) {
            frameContext.emitTailCallTrampolines(crb);
        }
    }

    protected void resetForEmittingCode(CompilationResultBuilder crb) {
        crb.resetForEmittingCode();
        if (crb.frameContext instanceof TailCallSubstrateAMD64FrameContext frameContext) {
            frameContext.trampolines.clear();
        }
    }

    @Override
    public boolean stackOverflowCheckedInPrologue(SharedMethod method) {
        return frameContextSupport.stackOverflowCheckedInPrologue(method);
    }

    @Override
    public boolean safepointCheckedInEpilogue(SharedMethod method) {
        return frameContextSupport.safepointCheckedInEpilogue(method);
    }

    @Override
    public CompilationResult createJNITrampolineMethod(ResolvedJavaMethod method, CompilationIdentifier identifier,
                    RegisterValue threadArg, int threadIsolateOffset, int threadCodeBaseOffset, RegisterValue methodIdArg, int methodObjEntryPointOffset,
                    InterpreterJNITrampolineData interpreterData) {
        CompilationResult result = new CompilationResult(identifier);
        AMD64MacroAssembler asm = createAssembler(HostedOptionValues.singleton().get());
        PatchConsumerFactory patchConsumerFactory = PatchConsumerFactory.HostedPatchConsumerFactory.factory();
        asm.setCodePatchingAnnotationConsumer(patchConsumerFactory.newConsumer(result));
        if (SubstrateControlFlowIntegrity.enabled()) {
            asm.endbranch();
        }
        Register jumpTargetRegister = SubstrateControlFlowIntegrity.useSoftwareCFI() ? SubstrateControlFlowIntegrity.singleton().getCFITargetRegister() : rax;
        if (interpreterData != null) {
            Label nonInterpreterMethodId = new Label();
            // Negative method IDs encode InterpreterResolvedJavaMethod instances.
            asm.testq(methodIdArg.getRegister(), methodIdArg.getRegister());
            asm.jccb(AMD64Assembler.ConditionFlag.GreaterEqual, nonInterpreterMethodId);
            result.recordDataPatch(asm.position(), new ConstantReference(new SubstrateMethodPointerConstant(MethodRefSupport.createMethodPointer(interpreterData.wrapperMethod()))));
            asm.leaq(jumpTargetRegister, asm.getPlaceholder(asm.position()));
            asm.jmp(jumpTargetRegister);
            asm.bind(nonInterpreterMethodId);
        }
        asm.movq(rax, new AMD64Address(threadArg.getRegister(), threadIsolateOffset));
        /*
         * Load the isolate pointer from the JNIEnv argument (same as the isolate thread). The
         * isolate pointer is equivalent to the heap base address (which would normally be provided
         * via Isolate.getHeapBase which is a no-op), which we then use to access the method object
         * and read the entry point.
         */
        asm.addq(rax, methodIdArg.getRegister()); // address of JNIAccessibleMethod
        asm.movq(jumpTargetRegister, new AMD64Address(rax, methodObjEntryPointOffset));
        if (threadCodeBaseOffset >= 0) {
            asm.addq(jumpTargetRegister, new AMD64Address(threadArg.getRegister(), threadCodeBaseOffset));
        }
        asm.jmp(jumpTargetRegister);
        result.recordMark(asm.position(), PROLOGUE_DECD_RSP);
        result.recordMark(asm.position(), PROLOGUE_END);
        byte[] instructions = asm.close(true);
        result.setTargetCode(instructions, instructions.length);
        result.setTotalFrameSize(FrameAccess.returnAddressSize());
        return result;
    }

    /**
     * Performs a code emit from LIR and replaces jumps with 4byte displacement by equivalent
     * instructions with single byte displacement, where possible. If any of these optimizations
     * unexpectedly results in a {@link BranchTargetOutOfBoundsException}, code without any
     * optimized jumps will be emitted.
     */
    @SuppressWarnings("static-method")
    private void optimizeLongJumps(CompilationResultBuilder crb) {
        // Triggers a reset of the assembler during which replaceable jumps are identified.
        resetForEmittingCode(crb);
        try {
            crb.emitLIR();
        } catch (BranchTargetOutOfBoundsException e) {
            /*
             * Alignments have invalidated the assumptions regarding short jumps. Trigger fail-safe
             * mode and emit unoptimized code.
             */
            AMD64MacroAssembler masm = (AMD64MacroAssembler) crb.asm;
            masm.disableOptimizeLongJumpsAfterException();
            crb.resetForEmittingCode();
            crb.emitLIR();
        }
    }

    @Override
    public RegisterAllocationConfig newRegisterAllocationConfig(RegisterConfig registerConfig, String[] allocationRestrictedTo, Object stub) {
        RegisterConfig registerConfigNonNull = registerConfig == null ? getCodeCache().getRegisterConfig() : registerConfig;
        return new SubstrateAMD64RegisterAllocationConfig(registerConfigNonNull, allocationRestrictedTo);
    }

    static class SubstrateAMD64RegisterAllocationConfig extends RegisterAllocationConfig {
        /**
         * If true, rbp is removed from the set of allocatable registers.
         */
        private boolean preserveFramePointer;

        SubstrateAMD64RegisterAllocationConfig(RegisterConfig registerConfig, String[] allocationRestrictedTo) {
            super(registerConfig, allocationRestrictedTo);
        }

        private boolean initialized;

        @Override
        protected List<Register> initAllocatable(List<Register> registers) {
            initialized = true;
            if (preserveFramePointer) {
                var allocatableRegisters = new ArrayList<>(registers);
                allocatableRegisters.remove(rbp);
                return super.initAllocatable(List.copyOf(allocatableRegisters));
            }
            return super.initAllocatable(registers);
        }

        void setPreserveFramePointer() {
            assert !initialized;
            preserveFramePointer = true;
        }

        boolean preserveFramePointer() {
            assert initialized;
            return preserveFramePointer;
        }
    }
}
