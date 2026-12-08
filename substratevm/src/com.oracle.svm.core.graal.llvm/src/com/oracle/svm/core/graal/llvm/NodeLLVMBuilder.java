/*
 * Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.llvm;

import static jdk.graal.compiler.debug.GraalError.shouldNotReachHere;
import static jdk.graal.compiler.debug.GraalError.shouldNotReachHereUnexpectedValue;
import static jdk.graal.compiler.debug.GraalError.unimplemented;
import static jdk.graal.compiler.debug.GraalError.unimplementedOverride;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.graalvm.collections.EconomicSet;
import org.graalvm.collections.Pair;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.core.ReservedRegisters;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.core.graal.code.CGlobalDataDirectReference;
import com.oracle.svm.core.graal.code.CGlobalDataInfo;
import com.oracle.svm.core.graal.code.SubstrateBackend;
import com.oracle.svm.jvmci.shared.code.SubstrateCallingConventionKind;
import com.oracle.svm.jvmci.shared.code.SubstrateCallingConventionType;
import com.oracle.svm.core.graal.code.SubstrateDebugInfoBuilder;
import com.oracle.svm.core.graal.code.SubstrateNodeLIRBuilder;
import com.oracle.svm.core.graal.llvm.lowering.LLVMAddressLowering.LLVMAddressValue;
import com.oracle.svm.core.graal.llvm.runtime.LLVMExceptionUnwind;
import com.oracle.svm.core.graal.llvm.util.LLVMIRBuilder;
import com.oracle.svm.core.graal.llvm.util.LLVMUtils;
import com.oracle.svm.core.graal.llvm.util.LLVMUtils.LLVMKind;
import com.oracle.svm.core.graal.llvm.util.LLVMUtils.LLVMPendingSpecialRegisterRead;
import com.oracle.svm.core.graal.llvm.util.LLVMUtils.LLVMValueWrapper;
import com.oracle.svm.core.graal.llvm.util.LLVMUtils.LLVMVariable;
import com.oracle.svm.core.graal.meta.KnownOffsets;
import com.oracle.svm.core.graal.nodes.CGlobalDataLoadAddressNode;
import com.oracle.svm.core.graal.nodes.ComputedIndirectCallTargetNode;
import com.oracle.svm.core.meta.SubstrateMethodRefStamp;
import com.oracle.svm.jvmci.shared.meta.SharedField;
import com.oracle.svm.core.nodes.SafepointCheckNode;
import com.oracle.svm.core.thread.RecurringCallbackSupport;
import com.oracle.svm.core.thread.SafepointCheckCounter;
import com.oracle.svm.core.thread.VMThreads;
import com.oracle.svm.shadowed.org.bytedeco.llvm.LLVM.LLVMBasicBlockRef;
import com.oracle.svm.shadowed.org.bytedeco.llvm.LLVM.LLVMTypeRef;
import com.oracle.svm.shadowed.org.bytedeco.llvm.LLVM.LLVMValueRef;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.common.NumUtil;
import jdk.graal.compiler.core.common.calc.Condition;
import jdk.graal.compiler.core.common.cfg.BasicBlock;
import jdk.graal.compiler.core.common.cfg.BlockMap;
import jdk.graal.compiler.core.common.spi.ForeignCallLinkage;
import jdk.graal.compiler.core.common.type.Stamp;
import jdk.graal.compiler.core.gen.DebugInfoBuilder;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.graph.GraalGraphError;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.NodeInputList;
import jdk.graal.compiler.graph.iterators.NodeIterable;
import jdk.graal.compiler.lir.ConstantValue;
import jdk.graal.compiler.lir.LIRFrameState;
import jdk.graal.compiler.lir.LIRValueUtil;
import jdk.graal.compiler.lir.Variable;
import jdk.graal.compiler.nodes.AbstractBeginNode;
import jdk.graal.compiler.nodes.AbstractEndNode;
import jdk.graal.compiler.nodes.AbstractMergeNode;
import jdk.graal.compiler.nodes.BreakpointNode;
import jdk.graal.compiler.nodes.DeoptimizingNode;
import jdk.graal.compiler.nodes.DirectCallTargetNode;
import jdk.graal.compiler.nodes.FrameState;
import jdk.graal.compiler.nodes.FullInfopointNode;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.IndirectCallTargetNode;
import jdk.graal.compiler.nodes.Invoke;
import jdk.graal.compiler.nodes.InvokeWithExceptionNode;
import jdk.graal.compiler.nodes.LogicConstantNode;
import jdk.graal.compiler.nodes.LogicNode;
import jdk.graal.compiler.nodes.LoopEndNode;
import jdk.graal.compiler.nodes.LoweredCallTargetNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ParameterNode;
import jdk.graal.compiler.nodes.SafepointNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.ValuePhiNode;
import jdk.graal.compiler.nodes.calc.CompareNode;
import jdk.graal.compiler.nodes.calc.ConditionalNode;
import jdk.graal.compiler.nodes.calc.IntegerTestNode;
import jdk.graal.compiler.nodes.calc.IsNullNode;
import jdk.graal.compiler.nodes.cfg.HIRBlock;
import jdk.graal.compiler.nodes.extended.ForeignCall;
import jdk.graal.compiler.nodes.extended.ForeignCallNode;
import jdk.graal.compiler.nodes.extended.ForeignCallWithExceptionNode;
import jdk.graal.compiler.nodes.extended.SwitchNode;
import jdk.graal.compiler.nodes.java.TypeSwitchNode;
import jdk.graal.compiler.nodes.spi.LIRLowerable;
import jdk.graal.compiler.nodes.spi.NodeLIRBuilderTool;
import jdk.vm.ci.code.DebugInfo;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.code.RegisterValue;
import jdk.vm.ci.code.site.InfopointReason;
import jdk.vm.ci.meta.Assumptions;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.PlatformKind;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.Value;
import jdk.vm.ci.meta.ValueKind;

public class NodeLLVMBuilder implements NodeLIRBuilderTool, SubstrateNodeLIRBuilder {
    private final LLVMGenerator gen;
    private final LLVMIRBuilder builder;
    private final DebugInfoBuilder debugInfoBuilder;

    private final Map<Node, LLVMValueWrapper> valueMap = new HashMap<>();
    private final EconomicSet<BasicBlock<?>> processedBlocks = EconomicSet.create();
    private final Map<ValuePhiNode, LLVMValueRef> backwardsPhi = new HashMap<>();
    private long nextCGlobalId = 0L;

    @SuppressWarnings("this-escape")
    protected NodeLLVMBuilder(StructuredGraph graph, LLVMGenerator gen) {
        this.gen = gen;
        this.builder = gen.getBuilder();
        this.debugInfoBuilder = new SubstrateDebugInfoBuilder(graph, gen.getProviders().getMetaAccessExtensionProvider(), this);
        setCompilationResultMethod(gen.getCompilationResult(), graph);

        for (HIRBlock block : graph.getLastSchedule().getCFG().getBlocks()) {
            gen.appendBasicBlock(block);
        }
    }

    private static void setCompilationResultMethod(CompilationResult result, StructuredGraph graph) {
        Assumptions assumptions = graph.getAssumptions();
        if (assumptions != null && !assumptions.isEmpty()) {
            result.setAssumptions(assumptions.toArray());
        }

        ResolvedJavaMethod rootMethod = graph.method();
        if (rootMethod != null) {
            result.setMethodDependencies(rootMethod, graph.getInlinedMethods());
        }

        result.setHasUnsafeAccess(graph.hasUnsafeAccess());
    }

    private static boolean requiresPredecessorMaterialization(Value operand) {
        if (LIRValueUtil.isVariable(operand)) {
            Variable variable = LIRValueUtil.asVariable(operand);
            return variable instanceof LLVMPendingSpecialRegisterRead;
        }
        return false;
    }

    @Override
    public LLVMGenerator getLIRGeneratorTool() {
        return gen;
    }

    @Override
    public boolean narrowsUseCastValue() {
        return gen.getProviders().getLowerer().narrowsUseCastValue();
    }

    private LLVMTypeRef getLLVMType(ValueNode node) {
        return gen.getLLVMType(node.stamp(NodeView.DEFAULT));
    }

    private LLVMValueRef buildValue(LLVMValueRef value, LLVMTypeRef type) {
        return LLVMIRBuilder.isObjectType(LLVMIRBuilder.typeOf(value)) && LLVMIRBuilder.isObjectType(type) ? gen.buildReferenceValue(value, type, false) : value;
    }

    private static boolean needsBuildValue(LLVMValueRef value, LLVMTypeRef type) {
        LLVMTypeRef valueType = LLVMIRBuilder.typeOf(value);
        return LLVMIRBuilder.isObjectType(valueType) && LLVMIRBuilder.isObjectType(type) && LLVMIRBuilder.isCompressedPointerType(valueType) != LLVMIRBuilder.isCompressedPointerType(type);
    }

    private LLVMValueRef[] buildValues(LLVMValueRef[] values, LLVMTypeRef[] types) {
        LLVMValueRef[] result = new LLVMValueRef[values.length];
        int fixedArgumentCount = Math.min(values.length, types.length);
        for (int i = 0; i < fixedArgumentCount; i++) {
            result[i] = buildValue(values[i], types[i]);
        }
        System.arraycopy(values, fixedArgumentCount, result, fixedArgumentCount, values.length - fixedArgumentCount);
        return result;
    }

    @Override
    public void doBlock(HIRBlock block, StructuredGraph graph, BlockMap<List<Node>> blockMap) {
        assert !processedBlocks.contains(block) : "Block already processed " + block;
        assert verifyPredecessors(block);

        gen.beginBlock(block);
        if (block == graph.getLastSchedule().getCFG().getStartBlock()) {
            assert block.getPredecessorCount() == 0;

            long startPatchpointID = LLVMGenerator.nextPatchpointId.getAndIncrement();
            builder.buildStackmap(builder.constantLong(startPatchpointID));
            gen.getCompilationResult().recordInfopoint(NumUtil.safeToInt(startPatchpointID), null, InfopointReason.METHOD_START);

            if (gen.isEntryPoint()) {
                /*
                 * Entry points can change the thread and heap base registers in a separate
                 * prologue method. Make the changes visible to LLVM so that it restores the
                 * caller's register values on return. For example, after creating an isolate, this
                 * lets the current thread get back its original thread and heap base values.
                 */
                gen.clobberRegister(ReservedRegisters.singleton().getThreadRegister().name);
                gen.clobberRegister(ReservedRegisters.singleton().getHeapBaseRegister().name);
            }

            for (ParameterNode param : graph.getNodes(ParameterNode.TYPE)) {
                LLVMValueRef paramValue = builder.getFunctionParam(param.index());
                setResult(param, paramValue);
            }

            gen.getDebugInfoPrinter().printFunction(graph, this);
        } else {
            assert block.getPredecessorCount() > 0;
            // create phi-in value array
            AbstractBeginNode begin = block.getBeginNode();
            if (begin instanceof AbstractMergeNode) {
                AbstractMergeNode merge = (AbstractMergeNode) begin;
                for (ValuePhiNode phiNode : merge.valuePhis()) {
                    List<LLVMValueRef> forwardPhis = new ArrayList<>();
                    List<LLVMBasicBlockRef> forwardBlocks = new ArrayList<>();
                    LLVMTypeRef phiType = getLLVMType(phiNode);

                    boolean hasBackwardIncomingEdges = false;
                    for (int i = 0; i < block.getPredecessorCount(); i++) {
                        HIRBlock predecessor = block.getPredecessorAt(i);
                        if (processedBlocks.contains(predecessor)) {
                            ValueNode phiValue = phiNode.valueAt((AbstractEndNode) predecessor.getEndNode());
                            LLVMValueRef value;
                            Value operand = operand(phiValue);
                            if (requiresPredecessorMaterialization(operand)) {
                                /*
                                 * The pending value may need to perform instructions, so put them
                                 * at the end of the predecessor's successor-specific block instead
                                 * of before the phi.
                                 */
                                HIRBlock currentBlock = (HIRBlock) gen.getCurrentBlock();
                                gen.editBlock(predecessor, begin);
                                value = buildValue(llvmOperand(phiValue), phiType);
                                gen.resumeBlock(currentBlock);
                            } else {
                                value = llvmOperand(phiValue);
                                if (needsBuildValue(value, phiType)) {
                                    HIRBlock currentBlock = (HIRBlock) gen.getCurrentBlock();
                                    gen.editBlock(predecessor, begin);
                                    value = buildValue(value, phiType);
                                    gen.resumeBlock(currentBlock);
                                }
                            }
                            LLVMBasicBlockRef parentBlock = gen.getBlockEnd(predecessor, begin);

                            forwardPhis.add(value);
                            forwardBlocks.add(parentBlock);
                        } else {
                            hasBackwardIncomingEdges = true;
                        }
                    }

                    LLVMValueRef[] incomingValues = forwardPhis.toArray(new LLVMValueRef[0]);
                    LLVMBasicBlockRef[] incomingBlocks = forwardBlocks.toArray(new LLVMBasicBlockRef[0]);
                    LLVMValueRef phi = builder.buildPhi(phiType, incomingValues, incomingBlocks);

                    if (hasBackwardIncomingEdges) {
                        backwardsPhi.put(phiNode, phi);
                    }

                    setResult(phiNode, phi);
                }
            } else {
                assert block.getPredecessorCount() == 1;
            }
        }

        gen.getDebugInfoPrinter().printBlock(block);

        for (Node node : blockMap.get(block)) {
            if (node instanceof ValueNode) {
                /*
                 * There can be cases in which the result of an instruction is already set before by
                 * other instructions.
                 */
                if (!valueMap.containsKey(node)) {
                    ValueNode valueNode = (ValueNode) node;
                    try {
                        gen.getDebugInfoPrinter().printNode(valueNode);
                        emitNode(valueNode);
                    } catch (GraalError e) {
                        throw GraalGraphError.transformAndAddContext(e, valueNode);
                    } catch (Throwable e) {
                        throw new GraalGraphError(e).addContext(valueNode);
                    }
                }
            }
        }

        if (builder.blockTerminator(gen.getBlockEnd(block)) == null) {
            NodeIterable<Node> successors = block.getEndNode().successors();
            assert successors.count() == block.getSuccessorCount();
            if (block.getSuccessorCount() != 1) {
                /*
                 * If we have more than one successor, we cannot just use the first one. Since
                 * successors are unordered, this would be a random choice.
                 */
                throw new GraalError("Block without BlockEndOp: " + block.getEndNode());
            }
            builder.buildBranch(gen.getBlock(block.getFirstSuccessor()));
        }

        processedBlocks.add(block);
    }

    private boolean verifyPredecessors(HIRBlock block) {
        for (int i = 0; i < block.getPredecessorCount(); i++) {
            HIRBlock pred = block.getPredecessorAt(i);
            assert block.isLoopHeader() && pred.isLoopEnd() || processedBlocks.contains(pred) : "Predecessor not yet processed " + pred;
        }
        return true;
    }

    private void emitNode(ValueNode node) {
        DebugContext debug = node.getDebug();
        debug.log("Visiting %s", node);
        if (node.getDebug().isLogEnabled() && node.stamp(NodeView.DEFAULT).isEmpty()) {
            node.getDebug().log("This node has an empty stamp, we are emitting dead code(?): %s", node);
        }
        if (node instanceof LIRLowerable) {
            ((LIRLowerable) node).generate(this);
        } else {
            throw shouldNotReachHere("node is not LIRLowerable: " + node); // ExcludeFromJacocoGeneratedReport
        }
        debug.log("Operand for %s = %s", node, operand(node));
    }

    void finish() {
        cGlobals.forEach((symbolName, reference) -> gen.getCompilationResult().recordDataPatchWithNote(0, reference, symbolName));
    }

    /* Control flow nodes */

    @Override
    public void emitIf(IfNode i) {
        LLVMValueRef condition = emitCondition(i.condition());
        LLVMBasicBlockRef thenBlock = gen.getBlock(i.trueSuccessor());
        LLVMBasicBlockRef elseBlock = gen.getBlock(i.falseSuccessor());
        LLVMValueRef instr = builder.buildIf(condition, thenBlock, elseBlock);

        int trueProbability = expandProbability(i.getTrueSuccessorProbability());
        int falseProbability = expandProbability(1 - i.getTrueSuccessorProbability());
        LLVMValueRef branchWeights = builder.branchWeights(builder.constantInt(trueProbability), builder.constantInt(falseProbability));
        builder.setMetadata(instr, "prof", branchWeights);
    }

    private LLVMValueRef emitCondition(LogicNode condition) {
        if (condition instanceof IsNullNode) {
            return builder.buildIsNull(llvmOperand(((IsNullNode) condition).getValue()));
        }
        if (condition instanceof LogicConstantNode) {
            return builder.constantBoolean(((LogicConstantNode) condition).getValue());
        }
        if (condition instanceof CompareNode) {
            CompareNode compareNode = (CompareNode) condition;
            return gen.emitCompare(compareNode.condition().asCondition(), llvmOperand(compareNode.getX()), llvmOperand(compareNode.getY()), compareNode.unorderedIsTrue());
        }
        if (condition instanceof IntegerTestNode) {
            IntegerTestNode integerTestNode = (IntegerTestNode) condition;
            LLVMValueRef and = builder.buildAnd(llvmOperand(integerTestNode.getX()), llvmOperand(integerTestNode.getY()));
            return builder.buildIsNull(and);
        }
        if (condition instanceof SafepointCheckNode) {
            LLVMValueRef threadData = gen.buildInlineGetRegister(ReservedRegisters.singleton().getThreadRegister().name);
            threadData = builder.buildIntToPtr(threadData, builder.rawPointerType());
            LLVMValueRef safepointCounterAddr = builder.buildGEP(threadData, builder.constantInt(SafepointCheckCounter.getThreadLocalOffset()));
            LLVMValueRef safepointCount = builder.buildLoad(safepointCounterAddr, builder.intType());
            if (RecurringCallbackSupport.isEnabled()) {
                safepointCount = builder.buildSub(safepointCount, builder.constantInt(1));
                builder.buildStore(safepointCount, builder.buildBitcast(safepointCounterAddr, builder.pointerType(builder.intType())));
            }
            return builder.buildICmp(Condition.LE, safepointCount, builder.constantInt(0));
        }
        throw shouldNotReachHere("logic node: " + condition.getClass().getName()); // ExcludeFromJacocoGeneratedReport
    }

    @Override
    public void emitConditional(ConditionalNode conditional) {
        Value trueValue = operand(conditional.trueValue());
        Value falseValue = operand(conditional.falseValue());
        LogicNode condition = conditional.condition();

        Variable conditionalValue;
        if (condition instanceof IsNullNode) {
            IsNullNode isNullNode = (IsNullNode) condition;
            conditionalValue = gen.emitIsNullMove(operand(isNullNode.getValue()), trueValue, falseValue);
        } else if (condition instanceof CompareNode) {
            CompareNode compare = (CompareNode) condition;
            conditionalValue = gen.emitConditionalMove(null, operand(compare.getX()), operand(compare.getY()), compare.condition().asCondition(), compare.unorderedIsTrue(), trueValue, falseValue);
        } else if (condition instanceof LogicConstantNode) {
            conditionalValue = gen.emitMove(((LogicConstantNode) condition).getValue() ? trueValue : falseValue);
        } else if (condition instanceof IntegerTestNode) {
            IntegerTestNode test = (IntegerTestNode) condition;
            conditionalValue = gen.emitIntegerTestMove(operand(test.getX()), operand(test.getY()), trueValue, falseValue);
        } else {
            throw unimplemented(condition.toString()); // ExcludeFromJacocoGeneratedReport
        }
        setResult(conditional, conditionalValue);
    }

    @Override
    public void emitSwitch(SwitchNode switchNode) {
        if (switchNode instanceof TypeSwitchNode) {
            emitTypeSwitch((TypeSwitchNode) switchNode);
            return;
        }

        int numCases = switchNode.keyCount();
        LLVMValueRef[] values = new LLVMValueRef[numCases];
        LLVMBasicBlockRef[] blocks = new LLVMBasicBlockRef[numCases];
        LLVMValueRef[] weights = new LLVMValueRef[numCases + 1];
        int defaultProbability = expandProbability(switchNode.probability(switchNode.defaultSuccessor()));
        weights[0] = builder.constantInt(defaultProbability);

        for (int i = 0; i < numCases; ++i) {
            JavaConstant key = (JavaConstant) switchNode.keyAt(i);
            values[i] = builder.constantInt(key.asInt());
            blocks[i] = gen.getBlock(switchNode.keySuccessor(i));
            int keyProbability = expandProbability(switchNode.probability(switchNode.keySuccessor(i)));
            weights[i + 1] = builder.constantInt(keyProbability);
        }

        LLVMValueRef switchInstr = builder.buildSwitch(llvmOperand(switchNode.value()), gen.getBlock(switchNode.defaultSuccessor()), values, blocks);

        LLVMValueRef branchWeights = builder.branchWeights(weights);
        builder.setMetadata(switchInstr, "prof", branchWeights);
    }

    private void emitTypeSwitch(TypeSwitchNode switchNode) {
        int numCases = switchNode.keyCount();
        LLVMValueRef value = llvmOperand(switchNode.value());
        LLVMBasicBlockRef defaultSuccessor = gen.getBlock(switchNode.defaultSuccessor());
        switch (numCases) {
            case 0:
                builder.buildBranch(defaultSuccessor);
                break;
            case 1:
                LLVMValueRef hub = gen.emitLLVMConstant(builder.objectType(false), (JavaConstant) switchNode.keyAt(0));
                LLVMValueRef cond = builder.buildCompare(Condition.EQ, value, hub, false);
                builder.buildIf(cond, gen.getBlock(switchNode.keySuccessor(0)), defaultSuccessor);
                break;
            default:
                throw shouldNotReachHereUnexpectedValue(numCases); // ExcludeFromJacocoGeneratedReport
        }
    }

    private static int expandProbability(double probability) {
        return (int) (probability * Integer.MAX_VALUE);
    }

    @Override
    public void visitMerge(AbstractMergeNode i) {
        /* Handled in doBlock */
    }

    @Override
    public void visitEndNode(AbstractEndNode i) {
        LLVMBasicBlockRef nextBlock = gen.getBlock(i.merge());
        builder.buildBranch(nextBlock);
    }

    @Override
    public void visitLoopEnd(LoopEndNode i) {
        LLVMBasicBlockRef[] basicBlocks = new LLVMBasicBlockRef[]{gen.getBlockEnd((HIRBlock) gen.getCurrentBlock(), i.merge())};

        assert gen.getCurrentBlock().getSuccessorCount() == 1;

        for (ValuePhiNode phiNode : i.merge().valuePhis()) {
            LLVMValueRef phi = backwardsPhi.get(phiNode);

            LLVMTypeRef phiType = getLLVMType(phiNode);
            LLVMValueRef value = buildValue(llvmOperand(phiNode.valueAt(i)), phiType);
            LLVMValueRef[] values = new LLVMValueRef[]{value};
            builder.addIncoming(phi, values, basicBlocks);
        }
    }

    /* Invoke */

    @Override
    public void emitInvoke(Invoke i) {
        LoweredCallTargetNode callTarget = (LoweredCallTargetNode) i.callTarget();
        ResolvedJavaMethod targetMethod = callTarget.targetMethod();
        NodeInputList<ValueNode> arguments = callTarget.arguments();
        LIRFrameState state = state(i);
        state.initDebugInfo();
        DebugInfo debugInfo = state.debugInfo();

        LLVMValueRef callee;
        boolean isVoid;
        LLVMValueRef[] args = getCallArguments(arguments);
        long patchpointId = LLVMGenerator.nextPatchpointId.getAndIncrement();
        if (callTarget instanceof DirectCallTargetNode) {
            callee = gen.getFunction(targetMethod);
            isVoid = gen.isVoidReturnType(gen.getLLVMFunctionReturnType(targetMethod, false));
            gen.getCompilationResult().recordCall(NumUtil.safeToInt(patchpointId), 0, targetMethod, debugInfo, true);
        } else if (callTarget instanceof IndirectCallTargetNode) {
            ValueNode computedAddressNode = ((IndirectCallTargetNode) callTarget).computedAddress();
            LLVMValueRef computedAddress = llvmOperand(computedAddressNode);
            computedAddress = convertMethodOffsetToPointer(callTarget, targetMethod, computedAddressNode, computedAddress);
            Pair<LLVMValueRef, Boolean> calleeAndReturnType = getCalleeAndReturnType(targetMethod, callTarget, args, computedAddress, patchpointId, debugInfo);
            callee = calleeAndReturnType.getLeft();
            isVoid = calleeAndReturnType.getRight();
        } else if (callTarget instanceof ComputedIndirectCallTargetNode) {
            ComputedIndirectCallTargetNode computedIndirectCallTargetNode = (ComputedIndirectCallTargetNode) callTarget;
            LLVMValueRef computedAddress = llvmOperand(computedIndirectCallTargetNode.getAddressBase());

            for (var computation : computedIndirectCallTargetNode.getAddressComputation()) {
                SharedField field;
                if (computation instanceof ComputedIndirectCallTargetNode.FieldLoad) {
                    field = (SharedField) ((ComputedIndirectCallTargetNode.FieldLoad) computation).getField();
                    computedAddress = loadComputedIndirectField(computedAddress, field);
                } else if (computation instanceof ComputedIndirectCallTargetNode.FieldLoadIfZero) {
                    JavaConstant object = ((ComputedIndirectCallTargetNode.FieldLoadIfZero) computation).getObject();
                    field = (SharedField) ((ComputedIndirectCallTargetNode.FieldLoadIfZero) computation).getField();

                    LLVMValueRef objectAddress = gen.emitLLVMConstant(builder.objectType(false), object);
                    LLVMValueRef computedAddressIfNull = loadComputedIndirectField(objectAddress, field);

                    LLVMValueRef cond = builder.buildCompare(Condition.NE, builder.constantLong(0), builder.buildPtrToInt(computedAddress), true);
                    computedAddress = builder.buildSelect(cond, computedAddress, computedAddressIfNull);
                } else {
                    throw VMError.shouldNotReachHere("Computation is not supported yet: " + computation.getClass().getTypeName());
                }
            }

            computedAddress = convertMethodOffsetToPointer(callTarget, targetMethod, null, computedAddress);
            Pair<LLVMValueRef, Boolean> calleeAndReturnType = getCalleeAndReturnType(targetMethod, callTarget, args, computedAddress, patchpointId, debugInfo);
            callee = calleeAndReturnType.getLeft();
            isVoid = calleeAndReturnType.getRight();
        } else {
            throw shouldNotReachHereUnexpectedValue(callTarget); // ExcludeFromJacocoGeneratedReport
        }

        args = buildValues(args, getCallArgumentTypes(callee));
        LLVMValueRef call = emitCall(i, callTarget, callee, patchpointId, debugInfo, args);

        if (!isVoid) {
            setResult(i.asNode(), call);
        }
    }

    private LLVMValueRef loadComputedIndirectField(LLVMValueRef base, SharedField field) {
        LLVMValueRef address = builder.buildGEP(base, builder.constantInt(field.getOffset()));
        if (field.getStorageKind() == JavaKind.Object) {
            int referenceSize = ObjectLayout.singleton().getReferenceSize();
            LLVMTypeRef referenceMemoryType = getReferenceMemoryType(referenceSize);
            LLVMValueRef loadedBits = builder.buildAlignedLoad(address, referenceMemoryType, referenceSize);
            LLVMValueRef loadedReference = builder.buildIntToPtr(gen.buildIntegerResize(loadedBits, LLVMIRBuilder.integerTypeWidth(builder.wordType())),
                            builder.objectType(true));
            return gen.buildReferenceValue(loadedReference, builder.objectType(false), false);
        }
        return builder.buildLoad(address, builder.objectType(false));
    }

    private LLVMTypeRef getReferenceMemoryType(int referenceSize) {
        return switch (referenceSize) {
            case Integer.BYTES -> builder.intType();
            case Long.BYTES -> builder.longType();
            default -> throw shouldNotReachHere("Unsupported reference size: " + referenceSize); // ExcludeFromJacocoGeneratedReport
        };
    }

    private LLVMValueRef convertMethodOffsetToPointer(LoweredCallTargetNode callTarget, ResolvedJavaMethod targetMethod, ValueNode addressNode, LLVMValueRef address) {
        boolean nativeABI = ((SubstrateCallingConventionType) callTarget.callType()).nativeABI();
        boolean methodOffset = addressNode != null && addressNode.stamp(NodeView.DEFAULT) instanceof SubstrateMethodRefStamp stamp && stamp.isOffset();
        if (SubstrateOptions.useRelativeCodePointers() && (methodOffset || (addressNode == null && targetMethod != null && !nativeABI))) {
            LLVMValueRef codeBase = gen.buildInlineGetRegister(ReservedRegisters.singleton().getCodeBaseRegister().name);
            return builder.buildAdd(address, codeBase);
        }
        return address;
    }

    private Pair<LLVMValueRef, Boolean> getCalleeAndReturnType(ResolvedJavaMethod targetMethod, LoweredCallTargetNode callTarget, LLVMValueRef[] args, LLVMValueRef computedAddress, long patchpointId,
                    DebugInfo debugInfo) {
        LLVMValueRef callee;
        boolean isVoid;
        LLVMTypeRef functionType;
        if (targetMethod != null) {
            functionType = gen.getLLVMFunctionPointerType(targetMethod);
            isVoid = gen.isVoidReturnType(gen.getLLVMFunctionReturnType(targetMethod, false));
        } else {
            LLVMTypeRef returnType = getUnknownCallReturnType(callTarget);
            isVoid = gen.isVoidReturnType(returnType);
            LLVMTypeRef[] argTypes = getUnknownCallArgumentTypes(callTarget);
            assert args.length == argTypes.length;
            functionType = builder.functionPointerType(returnType, argTypes);
        }

        if (LLVMIRBuilder.isObjectType(LLVMIRBuilder.typeOf(computedAddress))) {
            callee = builder.buildBitcast(builder.buildAddrSpaceCast(computedAddress, builder.rawPointerType()), functionType);
        } else {
            callee = builder.buildIntToPtr(computedAddress, functionType);
        }
        gen.getCompilationResult().recordCall(NumUtil.safeToInt(patchpointId), 0, targetMethod, debugInfo, false);

        gen.getDebugInfoPrinter().printIndirectCall(targetMethod, callee);
        return Pair.create(callee, isVoid);
    }

    @Override
    public void emitForeignCall(ForeignCall i) {
        ForeignCallLinkage linkage = gen.getForeignCalls().lookupForeignCall(i.getDescriptor());
        LIRFrameState state = state(i);
        Value[] args = i.operands(this);

        Value result = null;
        if (i instanceof ForeignCallNode) {
            result = gen.emitForeignCall(linkage, state, args);
        } else if (i instanceof ForeignCallWithExceptionNode) {
            ForeignCallWithExceptionNode foreignCallWithExceptionNode = (ForeignCallWithExceptionNode) i;
            result = gen.emitForeignCall(linkage, state, foreignCallWithExceptionNode.next(), foreignCallWithExceptionNode.exceptionEdge(), args);
        } else {
            throw shouldNotReachHereUnexpectedValue(i); // ExcludeFromJacocoGeneratedReport
        }

        if (result != null) {
            setResult(i.asNode(), result);
        }
    }

    private LLVMValueRef emitCall(Invoke invoke, LoweredCallTargetNode callTarget, LLVMValueRef callee, long patchpointId, DebugInfo debugInfo, LLVMValueRef... args) {
        boolean nativeABI = ((SubstrateCallingConventionType) callTarget.callType()).nativeABI();
        if (!SubstrateBackend.hasJavaFrameAnchor(callTarget)) {
            assert SubstrateBackend.getNewThreadStatus(callTarget) == VMThreads.StatusSupport.STATUS_ILLEGAL;
            return emitCallInstruction(invoke, nativeABI, callee, patchpointId, args);
        }
        assert VMThreads.StatusSupport.isValidStatus(SubstrateBackend.getNewThreadStatus(callTarget));
        VMError.guarantee(!(invoke instanceof InvokeWithExceptionNode), "JavaFrameAnchor calls must not have exception edges.");

        LLVMValueRef anchor = llvmOperand(SubstrateBackend.getJavaFrameAnchor(callTarget));
        anchor = builder.buildIntToPtr(anchor, builder.rawPointerType());

        if (!nativeABI) {
            int anchorPatchpointId = NumUtil.safeToInt(LLVMGenerator.nextPatchpointId.getAndIncrement());
            gen.getCompilationResult().recordCall(anchorPatchpointId, 0, null, debugInfo, false);
            gen.recordJavaFrameAnchorReferenceMapSource(anchorPatchpointId, NumUtil.safeToInt(patchpointId));

            LLVMValueRef lastIPAddr = builder.buildGEP(anchor, builder.constantInt(KnownOffsets.singleton().getJavaFrameAnchorLastIPOffset()));
            LLVMValueRef callIP = gen.buildJavaFrameAnchorIP(anchorPatchpointId);
            LLVMValueRef castedLastIPAddr = builder.buildBitcast(lastIPAddr, builder.pointerType(builder.rawPointerType()));
            builder.buildStore(callIP, castedLastIPAddr);
        }

        LLVMValueRef lastSPAddr = builder.buildGEP(anchor, builder.constantInt(KnownOffsets.singleton().getJavaFrameAnchorLastSPOffset()));
        Register stackPointer = gen.getRegisterConfig().getFrameRegister();
        builder.buildStore(builder.buildReadRegister(builder.register(stackPointer.name)), builder.buildBitcast(lastSPAddr, builder.pointerType(builder.wordType())));

        LLVMValueRef newThreadStatus = builder.constantInt(SubstrateBackend.getNewThreadStatus(callTarget));

        if (!nativeABI) {
            LLVMValueRef threadLocalArea = gen.buildInlineGetRegister(ReservedRegisters.singleton().getThreadRegister().name);
            LLVMValueRef statusIndex = builder.constantInt(KnownOffsets.singleton().getVMThreadStatusOffset());
            LLVMValueRef statusAddress = builder.buildGEP(builder.buildIntToPtr(threadLocalArea, builder.rawPointerType()), statusIndex);
            builder.buildVolatileStore(newThreadStatus, builder.buildBitcast(statusAddress, builder.pointerType(builder.intType())), Integer.BYTES);
            return emitCallInstruction(invoke, false, callee, patchpointId, args);
        } else {
            LLVMValueRef wrapper = gen.createJNIWrapper(callee, true, args.length, KnownOffsets.singleton().getJavaFrameAnchorLastIPOffset(), KnownOffsets.singleton().getVMThreadStatusOffset());

            LLVMValueRef[] newArgs = new LLVMValueRef[args.length + 3];
            newArgs[0] = anchor;
            newArgs[1] = callee;
            newArgs[2] = newThreadStatus;
            System.arraycopy(args, 0, newArgs, 3, args.length);
            LLVMValueRef wrapperCall = emitCallInstruction(invoke, true, wrapper, patchpointId, newArgs);
            builder.setInstructionCallingConvention(wrapperCall, LLVMIRBuilder.LLVMCallingConvention.GraalCallingConvention);
            return wrapperCall;
        }
    }

    private LLVMValueRef emitCallInstruction(Invoke invoke, boolean nativeABI, LLVMValueRef callee, long patchpointId, LLVMValueRef... args) {
        LLVMValueRef call;
        if (invoke instanceof InvokeWithExceptionNode) {
            InvokeWithExceptionNode invokeWithExceptionNode = (InvokeWithExceptionNode) invoke;
            AbstractBeginNode successorBegin = invokeWithExceptionNode.next();
            AbstractBeginNode handlerBegin = invokeWithExceptionNode.exceptionEdge();
            LLVMBasicBlockRef successor = gen.getBlock(successorBegin);
            LLVMBasicBlockRef handler = gen.getBlock(handlerBegin);

            call = gen.buildStatepointInvoke(callee, nativeABI, successorBegin, handlerBegin, successor, handler, patchpointId, args);
        } else {
            call = gen.buildStatepointCall(callee, nativeABI, patchpointId, args);
        }

        return call;
    }

    private LLVMValueRef[] getCallArguments(NodeInputList<ValueNode> arguments) {
        return arguments.stream().map(this::llvmOperand).toArray(LLVMValueRef[]::new);
    }

    private static LLVMTypeRef[] getCallArgumentTypes(LLVMValueRef callee) {
        return LLVMIRBuilder.getParamTypes(LLVMIRBuilder.getElementType(LLVMIRBuilder.typeOf(callee)));
    }

    private LLVMTypeRef getUnknownCallReturnType(LoweredCallTargetNode callTarget) {
        LLVMTypeRef returnType = gen.getLLVMType(callTarget.returnStamp().getTrustedStamp());
        return LLVMIRBuilder.isObjectType(returnType) ? builder.objectType(false) : returnType;
    }

    private LLVMTypeRef[] getUnknownCallArgumentTypes(LoweredCallTargetNode callTarget) {
        return Arrays.stream(callTarget.signature()).map(argType -> gen.getLLVMStackType(argType.resolve(null), false)).toArray(LLVMTypeRef[]::new);
    }

    /* Other nodes */

    @Override
    public void emitReadExceptionObject(ValueNode node) {
        LLVMValueRef retrieveExceptionFunction = gen.getFunction(LLVMExceptionUnwind.getRetrieveExceptionMethod(gen.getMetaAccess()));
        LLVMValueRef[] args = new LLVMValueRef[0];
        SubstrateCallingConventionKind.Java.toType(true);
        LLVMValueRef exception = gen.buildStatepointCall(retrieveExceptionFunction, false, LLVMGenerator.nextPatchpointId.getAndIncrement(), args);
        setResult(node, exception);
    }

    @Override
    public void visitBreakpointNode(BreakpointNode i) {
        gen.getDebugInfoPrinter().printBreakpoint();
        builder.buildDebugtrap();
    }

    private final Map<String, CGlobalDataDirectReference> cGlobals = new HashMap<>();

    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public void emitCGlobalDataLoadAddress(CGlobalDataLoadAddressNode node) {
        CGlobalDataInfo dataInfo = node.getDataInfo();

        String symbolName = (dataInfo.getData().symbolName != null) ? dataInfo.getData().symbolName : "global_" + gen.getFunctionName() + "#" + nextCGlobalId++;
        CGlobalDataDirectReference reference = new CGlobalDataDirectReference(dataInfo);
        if (cGlobals.containsKey(symbolName)) {
            /*
             * This global was defined both as a symbol name and a defined value. We only register
             * the defined value as it contains all the necessary information.
             */
            assert reference.getDataInfo().isSymbolReference() != cGlobals.get(symbolName).getDataInfo().isSymbolReference();
            if (!reference.getDataInfo().isSymbolReference()) {
                cGlobals.put(symbolName, reference);
            }
        } else {
            cGlobals.put(symbolName, reference);
        }

        setResult(node, builder.buildPtrToInt(builder.getExternalSymbol(symbolName)));
    }

    @Override
    public Variable emitReadReturnAddress() {
        LLVMValueRef returnAddress = builder.buildReturnAddress(builder.constantInt(0));
        return new LLVMVariable(returnAddress);
    }

    @Override
    public LIRFrameState state(DeoptimizingNode deopt) {
        if (!deopt.canDeoptimize()) {
            return null;
        }

        FrameState state;
        if (deopt instanceof DeoptimizingNode.DeoptBefore) {
            assert !(deopt instanceof DeoptimizingNode.DeoptDuring || deopt instanceof DeoptimizingNode.DeoptAfter);
            state = ((DeoptimizingNode.DeoptBefore) deopt).stateBefore();
        } else if (deopt instanceof DeoptimizingNode.DeoptDuring) {
            assert !(deopt instanceof DeoptimizingNode.DeoptAfter);
            state = ((DeoptimizingNode.DeoptDuring) deopt).stateDuring();
        } else {
            assert deopt instanceof DeoptimizingNode.DeoptAfter;
            state = ((DeoptimizingNode.DeoptAfter) deopt).stateAfter();
        }
        assert state != null;
        return debugInfoBuilder.build(deopt, state, null, null, null);
    }

    /* Unsupported */

    @Override
    public void visitSafepointNode(SafepointNode i) {
        throw unimplemented("the LLVM backend doesn't support deoptimization"); // ExcludeFromJacocoGeneratedReport
    }

    @Override
    public void visitFullInfopointNode(FullInfopointNode i) {
        /*
         * FullInfopointNodes only record source-level debug infopoints. The LLVM backend does not
         * emit this debug information, so there is no runtime code to lower here.
         */
    }

    @Override
    public void emitOverflowCheckBranch(AbstractBeginNode overflowSuccessor, AbstractBeginNode next, Stamp compareStamp, double probability) {
        LLVMValueRef overflowFlag = gen.getAndClearPendingOverflowFlag();
        VMError.guarantee(overflowFlag != null, "Missing overflow flag for exact arithmetic split.");
        LLVMValueRef instr = builder.buildIf(overflowFlag, gen.getBlock(overflowSuccessor), gen.getBlock(next));

        int overflowProbability = expandProbability(probability);
        int nextProbability = expandProbability(1 - probability);
        LLVMValueRef branchWeights = builder.branchWeights(builder.constantInt(overflowProbability), builder.constantInt(nextProbability));
        builder.setMetadata(instr, "prof", branchWeights);
    }

    /* Value map */

    @Override
    public Value operand(Node node) {
        return (Value) valueMap.get(node);
    }

    private LLVMValueRef llvmOperand(Node node) {
        assert hasOperand(node);
        return valueMap.get(node).get();
    }

    @Override
    public boolean hasOperand(Node node) {
        return valueMap.containsKey(node);
    }

    private void setResult(ValueNode node, LLVMValueRef operand) {
        setResult(node, new LLVMVariable(operand));
    }

    @Override
    public Value setResult(ValueNode node, Value operand) {
        LLVMValueWrapper llvmOperand;
        boolean typeOverride = false;
        if (operand instanceof LLVMValueWrapper) {
            llvmOperand = (LLVMValueWrapper) operand;
        } else if (operand instanceof ConstantValue) {
            /* This only happens when emitting null or illegal object constants */
            PlatformKind kind = operand.getPlatformKind();
            if (kind instanceof LLVMKind) {
                llvmOperand = new LLVMVariable(builder.constantNull(((LLVMKind) kind).get()));
            } else {
                assert kind == ValueKind.Illegal.getPlatformKind();
                llvmOperand = new LLVMVariable(builder.getUndef());
            }
        } else if (operand instanceof LLVMAddressValue addressValue) {
            Value wrappedBase = addressValue.getBase();
            Value index = addressValue.getIndex();

            if (LIRValueUtil.isVariable(wrappedBase) && LIRValueUtil.asVariable(wrappedBase) instanceof LLVMPendingSpecialRegisterRead pendingRead) {
                if (index != null && !index.equals(Value.ILLEGAL)) {
                    pendingRead = new LLVMPendingSpecialRegisterRead(pendingRead, addressValue.getIndex());
                }
                typeOverride = true;
                llvmOperand = pendingRead;
            } else {
                LLVMValueRef base = LLVMUtils.getVal(wrappedBase);
                LLVMTypeRef baseType = LLVMIRBuilder.typeOf(base);
                if (LLVMIRBuilder.isWordType(baseType)) {
                    base = builder.buildIntToPtr(base, builder.rawPointerType());
                } else if (LLVMIRBuilder.isObjectType(baseType)) {
                    typeOverride = true;
                } else {
                    throw shouldNotReachHere(LLVMUtils.dumpValues("unsupported base for address", base)); // ExcludeFromJacocoGeneratedReport
                }

                LLVMValueRef intermediate;
                if (index == null || index.equals(Value.ILLEGAL)) {
                    intermediate = base;
                } else {
                    intermediate = builder.buildGEP(base, LLVMUtils.getVal(index));
                }

                typeOverride = true;
                LLVMVariable addressVariable = new LLVMVariable(addressValue.getValueKind());
                addressVariable.set(intermediate);
                llvmOperand = addressVariable;
            }
        } else if (operand instanceof RegisterValue) {
            RegisterValue registerValue = (RegisterValue) operand;
            llvmOperand = (LLVMValueWrapper) gen.emitReadRegister(registerValue.getRegister(), registerValue.getValueKind());
        } else {
            throw shouldNotReachHere("unknown operand: " + operand.toString()); // ExcludeFromJacocoGeneratedReport
        }

        LLVMTypeRef nodeType = getLLVMType(node);
        LLVMTypeRef operandType = llvmOperand.getType();
        if (!typeOverride && LLVMIRBuilder.isIntegerType(nodeType) && LLVMIRBuilder.isPointerType(operandType)) {
            llvmOperand = new LLVMVariable(buildIntegerResize(builder.buildPtrToInt(llvmOperand.get()), LLVMIRBuilder.integerTypeWidth(nodeType)));
        } else if (!typeOverride && LLVMIRBuilder.isObjectType(nodeType) && LLVMIRBuilder.isObjectType(operandType) && LLVMIRBuilder.isCompressedPointerType(nodeType) != LLVMIRBuilder
                        .isCompressedPointerType(operandType)) {
            llvmOperand = new LLVMVariable(buildValue(llvmOperand.get(), nodeType));
        }

        assert typeOverride || LLVMIRBuilder.compatibleTypes(nodeType, llvmOperand.getType()) : LLVMUtils.dumpValues(
                        "value type doesn't match node stamp (" + node.stamp(NodeView.DEFAULT).toString() + ")", llvmOperand.get());

        gen.getDebugInfoPrinter().setValueName(llvmOperand, node);
        valueMap.put(node, llvmOperand);
        return operand;
    }

    private LLVMValueRef buildIntegerResize(LLVMValueRef value, int toBits) {
        int fromBits = LLVMIRBuilder.integerTypeWidth(LLVMIRBuilder.typeOf(value));
        if (fromBits == toBits) {
            return value;
        } else if (fromBits < toBits) {
            return builder.buildZExt(value, toBits);
        } else {
            return builder.buildTrunc(value, toBits);
        }
    }

    @Override
    public ValueNode valueForOperand(Value value) {
        throw unimplementedOverride(); // ExcludeFromJacocoGeneratedReport
    }

    @Override
    public void emitStartRecordingThreadedSwitch() {
    }
}
