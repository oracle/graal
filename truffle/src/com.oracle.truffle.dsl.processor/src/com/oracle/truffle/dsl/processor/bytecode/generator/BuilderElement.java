/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * The Universal Permissive License (UPL), Version 1.0
 *
 * Subject to the condition set forth below, permission is hereby granted to any
 * person obtaining a copy of this software, associated documentation and/or
 * data (collectively the "Software"), free of charge and under any and all
 * copyright rights in the Software, and any and all patent rights owned or
 * freely licensable by each licensor hereunder covering either (i) the
 * unmodified Software as contributed to or provided by such licensor, or (ii)
 * the Larger Works (as defined below), to deal in both
 *
 * (a) the Software, and
 *
 * (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
 * one is included with the Software each a "Larger Work" to which the Software
 * is contributed by such licensors),
 *
 * without restriction, including without limitation the rights to copy, create
 * derivative works of, display, perform, and distribute the Software and make,
 * use, sell, offer for sale, import, export, have made, and have sold the
 * Software and the Larger Work(s), and to sublicense the foregoing rights on
 * either these or other terms.
 *
 * This license is subject to the following condition:
 *
 * The above copyright notice and either this complete permission notice or at a
 * minimum a reference to the UPL must be included in all copies or substantial
 * portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.oracle.truffle.dsl.processor.bytecode.generator;

import static com.oracle.truffle.dsl.processor.bytecode.generator.BytecodeRootNodeElement.SourceInfoTable.emitDecodeVarintEntry;
import static com.oracle.truffle.dsl.processor.bytecode.generator.BytecodeRootNodeElement.SourceInfoTable.emitInitCompressedSourceIterationVariables;
import static com.oracle.truffle.dsl.processor.bytecode.generator.ElementHelpers.addField;
import static com.oracle.truffle.dsl.processor.bytecode.generator.ElementHelpers.arrayOf;
import static com.oracle.truffle.dsl.processor.bytecode.generator.ElementHelpers.generic;
import static com.oracle.truffle.dsl.processor.generator.GeneratorUtils.createConstructorUsingFields;
import static com.oracle.truffle.dsl.processor.generator.GeneratorUtils.mergeSuppressWarnings;
import static javax.lang.model.element.Modifier.FINAL;
import static javax.lang.model.element.Modifier.PRIVATE;
import static javax.lang.model.element.Modifier.PUBLIC;
import static javax.lang.model.element.Modifier.STATIC;

import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOError;
import java.io.IOException;
import java.lang.ref.SoftReference;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.IntBinaryOperator;
import java.util.stream.Collectors;

import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;

import com.oracle.truffle.dsl.processor.ProcessorContext;
import com.oracle.truffle.dsl.processor.bytecode.generator.BytecodeRootNodeElement.SourceInfoTable;
import com.oracle.truffle.dsl.processor.bytecode.generator.InstructionRewriterElement.StepMethod;
import com.oracle.truffle.dsl.processor.bytecode.model.BytecodeDSLModel;
import com.oracle.truffle.dsl.processor.bytecode.model.ConstantOperandModel;
import com.oracle.truffle.dsl.processor.bytecode.model.CustomOperationModel;
import com.oracle.truffle.dsl.processor.bytecode.model.DFABuilder.DFAModel;
import com.oracle.truffle.dsl.processor.bytecode.model.DFABuilder.RewriteRuleState;
import com.oracle.truffle.dsl.processor.bytecode.model.DynamicOperandModel;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionModel;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionModel.FixedImmediateValue;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionModel.ImmediateKind;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionModel.ImmediateWidth;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionModel.InstructionEncoding;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionModel.InstructionImmediate;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionModel.InstructionImmediateEncoding;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionModel.InstructionKind;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionPatternModel;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionRewriteRuleModel;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionRewriteRuleModel.ImmediateReference;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionRewriteRuleModel.ResolvedBinding;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionRewriteRuleModel.ResolvedImmediate;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionRewriteRuleModel.ResolvedInstructionPatternModel;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionRewriteRuleModel.ResolvedLiteral;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionRewriteRuleModel.ResolvedWildcard;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionRewriteRuleModel.RewriteKind;
import com.oracle.truffle.dsl.processor.bytecode.model.InstructionRewriteRuleModel.RewriteSection;
import com.oracle.truffle.dsl.processor.bytecode.model.OperationModel;
import com.oracle.truffle.dsl.processor.bytecode.model.OperationModel.OperationArgument;
import com.oracle.truffle.dsl.processor.bytecode.model.OperationModel.OperationKind;
import com.oracle.truffle.dsl.processor.bytecode.model.ShortCircuitInstructionModel;
import com.oracle.truffle.dsl.processor.bytecode.model.Signature.Operand;
import com.oracle.truffle.dsl.processor.bytecode.model.SourceSectionKind;
import com.oracle.truffle.dsl.processor.generator.GeneratorUtils;
import com.oracle.truffle.dsl.processor.java.ElementUtils;
import com.oracle.truffle.dsl.processor.java.model.CodeExecutableElement;
import com.oracle.truffle.dsl.processor.java.model.CodeTree;
import com.oracle.truffle.dsl.processor.java.model.CodeTreeBuilder;
import com.oracle.truffle.dsl.processor.java.model.CodeTypeElement;
import com.oracle.truffle.dsl.processor.java.model.CodeTypeMirror.ArrayCodeTypeMirror;
import com.oracle.truffle.dsl.processor.java.model.CodeVariableElement;

final class BuilderElement extends AbstractElement {
    private static final String UNINIT = "UNINITIALIZED";

    private final CodeVariableElement uninitialized = add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(byte.class), UNINIT));
    private final RootStackElement rootStackElement = add(new RootStackElement());
    private final OperationStackElement operationStack = add(new OperationStackElement());

    private final BytecodeLocalImplElement bytecodeLocalImpl = add(new BytecodeLocalImplElement());
    private final StackValueImplElement stackValueImpl = add(new StackValueImplElement());
    private final BytecodeLabelImplElement bytecodeLabelImpl = add(new BytecodeLabelImplElement());

    private final BytecodeDSLModel model;

    private InstructionRewriterElement instructionRewriterElement;

    SerializationRootNodeElement serializationRootNode;
    private SerializationLocalElement serializationLocal;
    private SerializationStackValueElement serializationStackValue;
    private SerializationLabelElement serializationLabel;
    private SerializationStateElement serializationElements;
    private DeserializationStateElement deserializationElement;
    private CodeVariableElement serialization;

    private CodeExecutableElement validateLocalScope;
    private CodeExecutableElement validateMaterializedLocalScope;
    private CodeExecutableElement validateStackValueScope;
    private CodeExecutableElement validateBindStackValueOwner;

    private final BuilderSourceInfoTable builderSourceInfoTable = new BuilderSourceInfoTable();
    private OperationFields operationFields;

    BuilderElement(BytecodeRootNodeElement parent) {
        super(parent, Set.of(PUBLIC, STATIC, FINAL), ElementKind.CLASS, null, "Builder");
        this.model = parent.model;
    }

    void lazyInit() {
        BytecodeRootNodeElement.addJavadoc(this, """
                        Builder class to generate bytecode. An interpreter can invoke this class with its {@link com.oracle.truffle.api.bytecode.BytecodeParser} to generate bytecode.
                        """);
        this.setSuperClass(parent.abstractBuilderType);
        this.setEnclosingElement(parent);

        if (model.enableInstructionRewriting) {
            this.instructionRewriterElement = this.add(
                            new InstructionRewriterElement(context, model.getTemplateType(), model.instructionRewriterModel, parent.instructionsElement::getConstant));
            this.instructionRewriterElement.getModifiers().add(Modifier.STATIC);
        }

        this.uninitialized.createInitBuilder().string(-1).end();

        this.operationFields = new OperationFields();
        this.operationStack.lazyInit(operationFields);
        this.builderSourceInfoTable.lazyInit();
        this.rootStackElement.lazyInit();
        this.bytecodeLocalImpl.lazyInit();
        this.stackValueImpl.lazyInit();
        this.bytecodeLabelImpl.lazyInit();

        this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), model.languageClass, "language"));
        this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), parent.bytecodeRootNodesImpl.asType(), "nodes"));
        this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(CharSequence.class), "reparseReason"));
        this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(boolean.class), "parseBytecodes"));
        this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "tags"));
        this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "instrumentations"));
        this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(boolean.class), "parseSources"));
        if (parent.model.sourceContentSupplier != null) {
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(boolean.class), "parseSourceContent"));
        }
        this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), generic(ArrayList.class, parent.asType()), "builtNodes"));
        this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), generic(ArrayList.class, types.Source), "sources"));
        this.add(new CodeVariableElement(Set.of(PRIVATE), rootStackElement.asType(), "state"));
        this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "numRoots"));

        if (model.enableSerialization) {
            this.serializationRootNode = this.add(new SerializationRootNodeElement());
            this.serializationLocal = this.add(new SerializationLocalElement());
            this.serializationStackValue = this.add(new SerializationStackValueElement());
            this.serializationLabel = this.add(new SerializationLabelElement());
            this.serializationElements = this.add(new SerializationStateElement());
            this.deserializationElement = this.add(new DeserializationStateElement());
            this.serialization = this.add(new CodeVariableElement(Set.of(PRIVATE), serializationElements.asType(), "serialization"));
        }

        this.add(createParseConstructor());
        this.add(createReparseConstructor());

        this.add(createCreateLocal());
        this.add(createCreateLocalAllParameters());
        this.add(createCreateLabel());

        for (OperationModel operation : model.getOperations()) {
            if (omitBuilderMethods(operation)) {
                continue;
            }

            if (operation.hasChildren()) {
                this.add(createBegin(operation));
                this.add(createEnd(operation));
            } else {
                this.add(createEmit(operation));
            }
        }
        this.add(createMarkReachable());
        this.add(createResolveReachable());

        this.add(createBeginOperation());
        this.add(createEndOperation());
        this.add(createVerifyOperation());
        this.add(createValidateRootOperationBegin());
        this.add(createGetCurrentRootOperationData());
        this.add(createCheckReparsedConstantsLength());
        this.add(createBeforeChild());
        this.add(createAfterChild());
        this.add(createValidateSourceSection());
        this.add(createSafeCastShort());
        this.add(createSafeCastUnsignedShort());
        this.add(createEncodeRelativeBytecodeIndex());
        this.add(createCheckOverflowShort());
        this.add(createCheckOverflowInt());
        this.add(createCheckBci());

        if (model.hasCustomVariadic) {
            this.add(createDoEmitVariadicBeforeChild());
            this.add(createDoEmitVariadicEnd());
            if (model.hasVariadicReturn) {
                this.add(createIsVariadicReturn());
            }
        }

        if (model.enableTagInstrumentation) {
            this.add(createFindOuterTag());
        }

        this.add(createDoEmitFinallyHandler());

        this.add(createFinish());
        this.add(createBeforeEmitBranch());
        this.addAll(createBeforeEmitReturn());
        if (model.hasYieldOperation()) {
            if (model.enableTagInstrumentation) {
                if (model.tagYieldInstruction != null) {
                    this.add(createDoEmitTagYield(model.tagYieldInstruction));
                }
                if (model.tagYieldNullInstruction != null) {
                    this.add(createDoEmitTagYield(model.tagYieldNullInstruction));
                }
                this.add(createDoEmitTagResume());
            }
        }

        if (model.enableSerialization) {
            this.add(createSerialize());
            this.add(createSerializeFinallyGenerator());
            this.add(createDeserialize());
        }

        if (model.enableInstructionTracing) {
            this.add(createFindOrCreateInstructionTracer());
            this.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "INSTRUCTION_TRACER_CONSTANT_INDEX")).createInitBuilder().string("0");
        }

        this.add(createToString());

        this.rootStackElement.lateInit();
    }

    private CodeExecutableElement createReparseConstructor() {
        CodeExecutableElement ctor = new CodeExecutableElement(Set.of(PRIVATE), null, "Builder");
        ctor.addParameter(new CodeVariableElement(parent.bytecodeRootNodesImpl.asType(), "nodes"));
        ctor.addParameter(new CodeVariableElement(type(boolean.class), "parseBytecodes"));
        ctor.addParameter(new CodeVariableElement(type(int.class), "tags"));
        ctor.addParameter(new CodeVariableElement(type(int.class), "instrumentations"));
        ctor.addParameter(new CodeVariableElement(type(boolean.class), "parseSources"));
        if (parent.model.sourceContentSupplier != null) {
            ctor.addParameter(new CodeVariableElement(type(boolean.class), "parseSourceContent"));
        }
        ctor.addParameter(new CodeVariableElement(type(CharSequence.class), "reparseReason"));

        CodeTreeBuilder javadoc = ctor.createDocBuilder();
        javadoc.startJavadoc();
        javadoc.string("Constructor for reparsing.");
        javadoc.newLine();
        javadoc.end();

        CodeTreeBuilder b = ctor.createBuilder();
        b.startStatement().startSuperCall().staticReference(parent.bytecodeRootNodesImpl.asType(), "VISIBLE_TOKEN").end().end();
        b.statement("this.language = nodes.getLanguage()");
        b.statement("this.nodes = nodes");
        b.statement("this.reparseReason = reparseReason");
        b.statement("this.parseBytecodes = parseBytecodes");
        b.statement("this.tags = tags");
        b.statement("this.instrumentations = instrumentations");
        b.statement("this.parseSources = parseSources");
        if (parent.model.sourceContentSupplier != null) {
            b.statement("this.parseSourceContent = parseSourceContent");
        }
        b.statement("this.builtNodes = new ArrayList<>()");
        b.statement("this.sources = parseSources ? new ArrayList<>(4) : null");

        b.startAssign("this.state").startStaticCall(rootStackElement.asType(), "acquire").end().end();
        b.statement("this.state.instrumentations = instrumentations");
        b.statement("this.state.tags = tags");
        b.statement("this.state.parseSources = parseSources");

        return ctor;
    }

    private CodeExecutableElement createParseConstructor() {
        CodeExecutableElement ctor = new CodeExecutableElement(Set.of(PRIVATE), null, "Builder");
        ctor.addParameter(new CodeVariableElement(model.languageClass, "language"));
        ctor.addParameter(new CodeVariableElement(parent.bytecodeRootNodesImpl.asType(), "nodes"));
        ctor.addParameter(new CodeVariableElement(type(long.class), "configEncoding"));

        CodeTreeBuilder javadoc = ctor.createDocBuilder();
        javadoc.startJavadoc();
        javadoc.string("Constructor for initial parses.");
        javadoc.newLine();
        javadoc.end();

        CodeTreeBuilder b = ctor.createBuilder();
        b.startStatement().startSuperCall().staticReference(parent.bytecodeRootNodesImpl.asType(), "VISIBLE_TOKEN").end().end();
        b.statement("this.language = language");
        b.statement("this.nodes = nodes");
        b.statement("this.reparseReason = null");
        b.statement("long encoding = configEncoding");
        BytecodeConfigEncoderImplElement configEncoder = parent.configEncoder;
        b.startAssign("this.tags").string(configEncoder.decodeTags("encoding")).end();
        b.startAssign("this.instrumentations").string(configEncoder.decodeInstrumentations("encoding")).end();
        b.startAssign("this.parseSources").string(configEncoder.checkSourceBit("encoding")).end();
        if (parent.model.sourceContentSupplier != null) {
            b.startAssign("this.parseSourceContent").string(configEncoder.checkSourceContentBit("encoding")).end();
        }
        b.statement("this.parseBytecodes = true");
        b.statement("this.sources = parseSources ? new ArrayList<>(4) : null");
        b.statement("this.builtNodes = new ArrayList<>()");

        b.startAssign("this.state").startStaticCall(rootStackElement.asType(), "acquire").end().end();
        b.statement("this.state.instrumentations = instrumentations");
        b.statement("this.state.tags = tags");
        b.statement("this.state.parseSources = parseSources");
        return ctor;
    }

    private boolean needsStableBciRemappings() {
        return model.needsStableBciRemappings();
    }

    private boolean omitBuilderMethods(OperationModel operation) {
        // These operations are emitted automatically. The builder methods are unnecessary.
        return (model.prolog != null && model.prolog.operation == operation) ||
                        (model.epilogExceptional != null && model.epilogExceptional.operation == operation);
    }

    private CodeExecutableElement createMarkReachable() {
        CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE),
                        type(void.class), "markReachable");
        method.addParameter(new CodeVariableElement(type(boolean.class), "newReachable"));
        BytecodeRootNodeElement.addJavadoc(method, List.of(
                        "Sets state.reachable and records the same value in the active reachability field on the operation stack.",
                        "Used at control-flow merge points and when emitting operations that make subsequent code reachable or unreachable."));
        CodeTreeBuilder b = method.createBuilder();
        b.statement("state.reachable = newReachable");
        b.startTryBlock();

        // walk the stack (including FinallyHandler)
        b.startFor().string("int i = state.operationSp - 1; i >= state.rootOperationSp; i--").end().startBlock();
        b.declaration(operationStack.asType(), "operation", "state.operationStack[i]");
        b.startSwitch().string("operation.operation").end().startBlock();
        for (OperationModel op : model.getOperations()) {
            switch (op.kind) {
                case ROOT:
                case FINALLY_HANDLER:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startCaseBlock();
                    b.tree(operationStack.write(op, operationFields.reachable, "newReachable"));
                    b.statement("return");
                    b.end();
                    break;
                case IF_THEN:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startCaseBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.lineComment("Unreachable condition branch makes the if and enclosing operation unreachable.");
                    b.tree(operationStack.write(op, operationFields.thenReachable, "newReachable"));
                    b.statement("continue");
                    b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.thenReachable, "newReachable"));
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Do nothing here; the end method will report a useful error later.");
                    b.end();
                    b.statement("return");
                    b.end();
                    break;
                case IF_THEN_ELSE:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startCaseBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.lineComment("Unreachable condition branch makes the if, then and enclosing operation unreachable.");
                    b.tree(operationStack.write(op, operationFields.thenReachable, "newReachable"));
                    b.tree(operationStack.write(op, operationFields.elseReachable, "newReachable"));
                    b.statement("continue");
                    b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.thenReachable, "newReachable"));
                    b.end().startElseIf().string("operation.childCount == 2").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.elseReachable, "newReachable"));
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Do nothing here; the end method will report a useful error later.");
                    b.end();
                    b.statement("return");
                    b.end();
                    break;
                case CONDITIONAL:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startCaseBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.lineComment("Unreachable condition branch makes the if, then and enclosing operation unreachable.");
                    b.tree(operationStack.write(op, operationFields.thenReachable, "newReachable"));
                    b.tree(operationStack.write(op, operationFields.elseReachable, "newReachable"));
                    b.statement("continue");
                    b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.thenReachable, "newReachable"));
                    b.end().startElseIf().string("operation.childCount == 2").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.elseReachable, "newReachable"));
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Do nothing here; the end method will report a useful error later.");
                    b.end();
                    b.statement("return");
                    b.end();
                    break;
                case TRY_CATCH:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startCaseBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.tryReachable, "newReachable"));
                    b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.catchReachable, "newReachable"));
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Do nothing here; the end method will report a useful error later.");
                    b.end();
                    b.statement("return");
                    b.end();
                    break;
                case WHILE:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startCaseBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.bodyReachable, "newReachable"));
                    b.statement("continue");
                    b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.bodyReachable, "newReachable"));
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Do nothing here; the end method will report a useful error later.");
                    b.end();
                    b.statement("return");
                    b.end();
                    break;
                case TRY_FINALLY:
                case TRY_CATCH_OTHERWISE:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startCaseBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.tryReachable, "newReachable"));
                    if (op.kind == OperationKind.TRY_CATCH_OTHERWISE) {
                        b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                        b.tree(operationStack.write(op, operationFields.catchReachable, "newReachable"));
                    }
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Do nothing here; the end method will report a useful error later.");
                    b.end();
                    b.statement("return");
                    b.end();
                    break;
            }
        }
        b.end(); // switch
        b.end(); // for

        b.end().startFinallyBlock();
        b.startAssert().string("resolveReachable() == state.reachable : ").doubleQuote("Reachability should be stable after markReachable.").end();
        b.end();

        return method;
    }

    private CodeExecutableElement createResolveReachable() {
        CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE),
                        type(boolean.class), "resolveReachable");
        BytecodeRootNodeElement.addJavadoc(method, List.of(
                        "Reads the reachability of the current logical operation. This method can be used to determine the",
                        "reachability of a new control-flow block whose reachability may differ from the previous block,",
                        "such as entering a then/else/catch block or a new block after a control flow operation ends."));

        CodeTreeBuilder b = method.createBuilder();
        // walk the stack (including FinallyHandler)
        b.startFor().string("int i = state.operationSp - 1; i >= state.rootOperationSp; i--").end().startBlock();
        b.declaration(operationStack.asType(), "operation", "state.operationStack[i]");
        b.startSwitch().string("operation.operation").end().startBlock();
        for (OperationModel op : model.getOperations()) {
            switch (op.kind) {
                case ROOT:
                case FINALLY_HANDLER:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startBlock();
                    b.startReturn().string(operationStack.read(op, operationFields.reachable)).end();
                    b.end();
                    break;
                case IF_THEN:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.statement("continue");
                    b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                    b.startReturn().string(operationStack.read(op, operationFields.thenReachable)).end();
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Just return the current reachability here; the end method will report a useful error later.");
                    b.statement("return state.reachable");
                    b.end();
                    b.end();
                    break;
                case IF_THEN_ELSE:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.lineComment("Reachability of the condition is tracked in the enclosing operation.");
                    b.statement("continue");
                    b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                    b.startReturn().string(operationStack.read(op, operationFields.thenReachable)).end();
                    b.end().startElseIf().string("operation.childCount == 2").end().startBlock();
                    b.startReturn().string(operationStack.read(op, operationFields.elseReachable)).end();
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Just return the current reachability here; the end method will report a useful error later.");
                    b.statement("return state.reachable");
                    b.end();
                    b.end();
                    break;
                case CONDITIONAL:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.lineComment("Reachability of the condition is tracked in the enclosing operation.");
                    b.statement("continue");
                    b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                    b.startReturn().string(operationStack.read(op, operationFields.thenReachable)).end();
                    b.end().startElseIf().string("operation.childCount == 2").end().startBlock();
                    b.startReturn().string(operationStack.read(op, operationFields.elseReachable)).end();
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Just return the current reachability here; the end method will report a useful error later.");
                    b.statement("return state.reachable");
                    b.end();
                    b.end();
                    break;
                case TRY_CATCH:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.startReturn().string(operationStack.read(op, operationFields.tryReachable)).end();
                    b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                    b.startReturn().string(operationStack.read(op, operationFields.catchReachable)).end();
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Just return the current reachability here; the end method will report a useful error later.");
                    b.statement("return state.reachable");
                    b.end();
                    b.end();
                    break;
                case WHILE:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.lineComment("Reachability of the condition is tracked in the enclosing operation.");
                    b.statement("continue");
                    b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                    b.startReturn().string(operationStack.read(op, operationFields.bodyReachable)).end();
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Just return the current reachability here; the end method will report a useful error later.");
                    b.statement("return state.reachable");
                    b.end();
                    b.end();
                    break;
                case TRY_FINALLY:
                case TRY_CATCH_OTHERWISE:
                    b.startCase().tree(parent.createOperationConstant(op)).end().startBlock();
                    b.startIf().string("operation.childCount == 0").end().startBlock();
                    b.startReturn().string(operationStack.read(op, operationFields.tryReachable)).end();
                    if (op.kind == OperationKind.TRY_CATCH_OTHERWISE) {
                        b.end().startElseIf().string("operation.childCount == 1").end().startBlock();
                        b.startReturn().string(operationStack.read(op, operationFields.catchReachable)).end();
                    }
                    b.end().startElseBlock();
                    b.lineComment("Invalid child index. Just return the current reachability here; the end method will report a useful error later.");
                    b.statement("return state.reachable");
                    b.end();
                    b.end();
                    break;
            }
        }

        b.end(); // switch

        b.end(); // for

        b.statement("return state.reachable");
        return method;
    }

    private CodeExecutableElement createSerialize() {
        CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE),
                        type(void.class), "serialize");
        method.addParameter(new CodeVariableElement(type(DataOutput.class), "buffer"));
        method.addParameter(new CodeVariableElement(types.BytecodeSerializer, "callback"));

        // When serializing existing BytecodeRootNodes, we want to use their field values rather
        // than the ones that get stored on the dummy root nodes during the reparse.
        TypeMirror nodeList = generic(List.class, model.getTemplateType().asType());
        CodeVariableElement existingNodes = new CodeVariableElement(nodeList, "existingNodes");
        method.addParameter(existingNodes);

        method.addThrownType(type(IOException.class));
        CodeTreeBuilder b = method.createBuilder();

        b.startAssign("this", serialization).startNew(serializationElements.asType()).string("buffer").string("callback").end(2);

        b.startTryBlock();

        if (model.serializedFields.size() == 0) {
            // Simplify generated code: just one call
            b.startStatement().startCall("nodes.getParserImpl()", "parse").string("this").end(2);
            serializationElements.writeShort(b, serializationElements.codeEndSerialize);
        } else {
            b.lineComment("1. Serialize the root nodes and their constants.");
            b.startStatement().startCall("nodes.getParserImpl()", "parse").string("this").end(2);

            b.lineComment("2. Serialize the fields stored on each root node. If existingNodes is provided, serialize those fields instead of the new root nodes' fields.");

            b.declaration(nodeList, "nodesToSerialize", "existingNodes != null ? existingNodes : serialization.builtNodes");

            b.statement("int[][] nodeFields = new int[nodesToSerialize.size()][]");
            b.startFor().string("int i = 0; i < nodeFields.length; i ++").end().startBlock();
            b.declaration(model.getTemplateType().asType(), "node", "nodesToSerialize.get(i)");
            b.statement("int[] fields = nodeFields[i] = new int[" + model.serializedFields.size() + "]");
            for (int i = 0; i < model.serializedFields.size(); i++) {
                VariableElement var = model.serializedFields.get(i);
                b.startStatement();
                b.string("fields[").string(i).string("] = ");
                b.startCall("serialization.serializeObject");
                b.startGroup();
                b.string("node.").string(var.getSimpleName().toString());
                b.end();
                b.end();
                b.end();
            }
            b.end();
            serializationElements.writeShort(b, serializationElements.codeEndSerialize);

            b.lineComment("3. Encode the constant pool indices for each root node's fields.");
            b.startFor().string("int i = 0; i < nodeFields.length; i++").end().startBlock();
            b.statement("int[] fields = nodeFields[i]");

            for (int i = 0; i < model.serializedFields.size(); i++) {
                serializationElements.writeInt(b, "fields[" + i + "]");
            }
            b.end();
        }

        b.end().startFinallyBlock();
        b.startAssign("this", serialization).string("null").end();
        b.end();

        return method;

    }

    private CodeExecutableElement createSerializeFinallyGenerator() {
        CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), type(short.class), "serializeFinallyGenerator");
        method.addParameter(new CodeVariableElement(declaredType(Runnable.class), "finallyGenerator"));
        method.addThrownType(declaredType(IOException.class));

        CodeTreeBuilder b = method.getBuilder();

        b.startDeclaration(declaredType(ByteArrayOutputStream.class), "baos");
        b.startNew(declaredType(ByteArrayOutputStream.class)).end();
        b.end();
        b.declaration(serializationElements.asType(), "outerSerialization", "serialization");

        b.startTryBlock();
        b.startAssign("serialization").startNew(serializationElements.asType());
        b.startNew(declaredType(DataOutputStream.class)).string("baos").end();
        b.string("serialization");
        b.end(2);
        b.statement("finallyGenerator.run()");
        serializationElements.writeShort(b, serializationElements.codeEndFinallyGenerator);
        b.end(); // try

        b.startFinallyBlock();
        b.statement("serialization = outerSerialization");
        b.end(); // finally

        b.declaration(arrayOf(type(byte.class)), "bytes", "baos.toByteArray()");
        serializationElements.writeShort(b, serializationElements.codeCreateFinallyGenerator);
        serializationElements.writeInt(b, "bytes.length");
        serializationElements.writeBytes(b, "bytes");
        b.startReturn().string(BytecodeRootNodeElement.safeCastShort("serialization.finallyGeneratorCount++")).end();

        return method;
    }

    private CodeExecutableElement createFindOrCreateInstructionTracer() {
        CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE),
                        parent.instructionTracerAccessImplElement.asType(), "findOrCreateInstructionTracer");
        CodeTreeBuilder b = method.createBuilder();

        b.declaration(parent.instructionTracerAccessImplElement.asType(), "tracer", "null");
        b.startIf().string("reparseReason != null").end().startBlock();
        b.startDeclaration(arrayOf(type(Object.class)), "previousConstants");
        b.string("((").type(parent.abstractBytecodeNode.asType()).string(") nodes.getNode(numRoots - 1).getBytecodeNode()).constants");
        b.end();
        b.startIf().string("INSTRUCTION_TRACER_CONSTANT_INDEX < previousConstants.length && previousConstants[INSTRUCTION_TRACER_CONSTANT_INDEX] instanceof ").type(
                        parent.instructionTracerAccessImplElement.asType()).string(
                                        " t").end().startBlock();
        b.statement("tracer = t");
        b.end(); // if constant
        b.end(); // if reparse

        b.startIf().string("tracer == null").end().startBlock();
        b.startAssign("tracer").startNew(parent.instructionTracerAccessImplElement.asType()).string("language").end().end();
        b.end();

        b.statement("return tracer");
        return method;
    }

    private void emitValidateDeserializedConstant(CodeTreeBuilder b) {
        b.startAssert();
        if (!model.additionalAssertions) {
            b.string("!").staticReference(types.TruffleOptions, "DetailedAssertions").string(" || ");
        }
        b.string("context.validateConstant()").end();
    }

    private CodeExecutableElement createDeserialize() {
        CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE),
                        type(void.class), "deserialize");
        mergeSuppressWarnings(method, "hiding");

        method.addParameter(new CodeVariableElement(type(DataInput.class), "buffer"));
        method.addParameter(new CodeVariableElement(types.BytecodeDeserializer, "callback"));
        method.addParameter(new CodeVariableElement(deserializationElement.asType(), "outerContext"));

        CodeTreeBuilder b = method.createBuilder();

        b.startTryBlock();

        b.startDeclaration(deserializationElement.asType(), "context");
        b.startNew(deserializationElement.asType()).string("outerContext").end();
        b.end();

        b.startWhile().string("true").end().startBlock();

        b.declaration(type(short.class), "code", "buffer.readShort()");

        b.startSwitch().string("code").end().startBlock();

        b.startCase().staticReference(serializationElements.codeCreateLabel).end().startBlock();
        b.statement("context.labels.add(createLabel())");
        b.statement("break");
        b.end(); // create label

        b.startCase().staticReference(serializationElements.codeCreateLocal).end().startBlock();
        b.statement("int nameId = buffer.readInt()");
        b.statement("Object name = null");
        b.startIf().string("nameId != -1").end().startBlock();
        b.statement("name = context.consts.get(nameId)");
        b.end();
        b.statement("int infoId = buffer.readInt()");
        b.statement("Object info = null");
        b.startIf().string("infoId != -1").end().startBlock();
        b.statement("info = context.consts.get(infoId)");
        b.end();
        b.statement("context.locals.add(createLocal(name, info))");
        b.statement("break");
        b.end(); // create local

        b.startCase().staticReference(serializationElements.codeCreateNull).end().startBlock();
        b.startStatement();
        b.startCall("context.consts.add");
        b.string("null");
        b.end();
        b.end();
        emitValidateDeserializedConstant(b);
        b.statement("break");
        b.end(); // create object

        b.startCase().staticReference(serializationElements.codeCreateObject).end().startBlock();
        b.startStatement();
        b.startCall("context.consts.add");
        b.startStaticCall(type(Objects.class), "requireNonNull");
        b.string("callback.deserialize(context, buffer)");
        b.end();
        b.end();
        b.end();
        emitValidateDeserializedConstant(b);
        b.statement("break");
        b.end(); // create object

        b.startCase().staticReference(serializationElements.codeCreateOuterObject).end().startBlock();
        b.startDeclaration(deserializationElement.asType(), "objectContext").string("context.getContext(buffer.readShort())").end();
        b.statement("context.consts.add(objectContext.consts.get(buffer.readInt()))");
        emitValidateDeserializedConstant(b);
        b.statement("break");
        b.end(); // create outer object

        b.startCase().staticReference(serializationElements.codeCreateFinallyGenerator).end().startBlock();
        b.statement("byte[] finallyGeneratorBytes = new byte[buffer.readInt()]");
        b.statement("buffer.readFully(finallyGeneratorBytes)");

        b.startStatement().startCall("context.finallyGenerators.add");
        b.startGroup().string("() -> ").startCall("deserialize");
        b.startStaticCall(types.SerializationUtils, "createByteBufferDataInput");
        b.startStaticCall(declaredType(ByteBuffer.class), "wrap").string("finallyGeneratorBytes").end();
        b.end();
        b.string("callback");
        b.string("context");
        b.end(2); // lambda
        b.end(2);
        b.statement("break");
        b.end(); // create finally generator

        b.startCase().staticReference(serializationElements.codeEndFinallyGenerator).end().startBlock();
        b.statement("return");
        b.end(); // end finally generator

        b.startCase().staticReference(serializationElements.codeEndSerialize).end().startBlock();

        if (model.serializedFields.size() != 0) {
            b.startFor().string("int i = 0; i < this.builtNodes.size(); i++").end().startBlock();
            b.declaration(parent.asType(), "node", "this.builtNodes.get(i)");
            for (int i = 0; i < model.serializedFields.size(); i++) {
                VariableElement var = model.serializedFields.get(i);
                b.startStatement();
                b.string("node.").string(var.getSimpleName().toString());
                b.string(" = ");
                TypeMirror fieldType = var.asType();
                if (ElementUtils.needsCastTo(type(Object.class), fieldType)) {
                    emitCastWithSuppression(method, b, fieldType);
                }
                b.string("context.consts.get(buffer.readInt())");
                b.end();
            }
            b.end();
        }

        b.returnStatement();
        b.end();

        final boolean hasTags = !model.getProvidedTags().isEmpty();
        for (OperationModel operation : model.getUserOperations()) {
            // create begin/emit code
            b.startCase().staticReference(serializationElements.codeBegin[operation.id]).end().startBlock();

            if (operation.kind == OperationKind.TAG && !hasTags) {
                b.startThrow().startNew(type(IllegalStateException.class));
                b.doubleQuote(String.format("Cannot deserialize instrument tag. The language does not specify any tags with a @%s annotation.",
                                ElementUtils.getSimpleName(types.ProvidedTags)));
                b.end().end();
                b.end(); // switch block
                continue;
            }

            if (operation.kind == OperationKind.ROOT) {
                b.statement("context.builtNodes.add(null)");
            }

            for (OperationArgument beginArgument : operation.operationBeginArguments) {
                buildDeserializeOperationArgument(b, beginArgument);
            }

            b.startStatement();
            if (operation.hasChildren()) {
                b.startCall("begin" + operation.builderName);
            } else {
                b.startCall("emit" + operation.builderName);
            }

            for (int i = 0; i < operation.operationBeginArguments.length; i++) {
                b.string(operation.getOperationBeginArgumentName(i));
            }

            b.end(2); // statement, call

            b.statement("break");

            b.end(); // case block

            if (operation.hasChildren()) {
                b.startCase().staticReference(serializationElements.codeEnd[operation.id]).end().startBlock();

                for (OperationArgument endArgument : operation.operationEndArguments) {
                    buildDeserializeOperationArgument(b, endArgument);
                }

                if (operation.kind == OperationKind.ROOT) {
                    b.startStatement();
                    b.type(model.getTemplateType().asType()).string(" node = ").string("end" + operation.builderName + "()");
                    b.end();

                    b.declaration(type(int.class), "serializedContextDepth", "buffer.readInt()");
                    b.startIf().string("context.").variable(deserializationElement.depth).string(" != serializedContextDepth").end().startBlock();
                    b.startThrow().startNew(type(AssertionError.class));
                    b.startGroup();
                    b.doubleQuote("Invalid context depth. Expected ").string(" + context.").variable(deserializationElement.depth).string(" + ");
                    b.doubleQuote(" but got ").string(" + serializedContextDepth");
                    b.end(); // group
                    b.end(2); // throw
                    b.end(); // if

                    b.startStatement().startCall("context.builtNodes.set").string("buffer.readInt()").string("node").end().end();
                } else if (operation.kind == OperationKind.BIND_STACKVALUE) {
                    b.startStatement().startCall("context.stackValues.add");
                    b.startCall("end" + operation.builderName);
                    for (int i = 0; i < operation.operationEndArguments.length; i++) {
                        b.string(operation.getOperationEndArgumentName(i));
                    }
                    b.end(3);
                } else {
                    b.startStatement().startCall("end" + operation.builderName);
                    for (int i = 0; i < operation.operationEndArguments.length; i++) {
                        b.string(operation.getOperationEndArgumentName(i));
                    }
                    b.end(2);
                }
                b.statement("break");

                b.end();
            }
        }

        b.caseDefault().startBlock();
        b.startThrow().startNew(type(AssertionError.class));
        b.startGroup();
        b.doubleQuote("Unknown operation code ").string(" + code");
        b.end();
        b.end().end();

        b.end(); // switch block
        b.end();

        b.end(); // switch
        b.end(); // while block

        b.end().startCatchBlock(type(IOException.class), "ex");
        b.startThrow().startNew(type(IOError.class)).string("ex").end(2);
        b.end();

        return method;

    }

    static void emitCastWithSuppression(CodeExecutableElement ex, CodeTreeBuilder b, TypeMirror type) {
        TypeElement element = ElementUtils.castTypeElement(type);
        if (element != null && !element.getTypeParameters().isEmpty()) {
            GeneratorUtils.mergeSuppressWarnings(ex, "unchecked");
        }
        b.cast(type);
    }

    private void buildSerializeOperationArgument(CodeTreeBuilder before, CodeTreeBuilder after, OperationArgument argument) {
        String argumentName = argument.name();
        switch (argument.kind()) {
            case LOCAL:
                String serializationLocalCls = serializationLocal.getSimpleName().toString();
                serializationElements.writeShort(after, BytecodeRootNodeElement.safeCastShort(String.format("((%s) %s).contextDepth", serializationLocalCls, argumentName)));
                serializationElements.writeShort(after, BytecodeRootNodeElement.safeCastUnsignedShort(String.format("((%s) %s).localIndex", serializationLocalCls, argumentName)));
                break;
            case LOCAL_ARRAY:
                serializationElements.writeShort(after, BytecodeRootNodeElement.safeCastShort(argumentName + ".length"));
                // Emit the depth once then assert that all locals have the same depth.
                String depth = argumentName + "Depth";
                after.startIf().string(argumentName, ".length > 0").end().startBlock();
                after.startDeclaration(type(short.class), depth);
                after.startCall("safeCastShort");
                after.startGroup();
                after.startParentheses().cast(serializationLocal.asType()).string(argumentName, "[0]").end();
                after.string(".contextDepth");
                after.end(3);

                serializationElements.writeShort(after, depth);

                after.startFor().string("int i = 0; i < " + argumentName + ".length; i++").end().startBlock();
                after.startDeclaration(serializationLocal.asType(), "localImpl");
                after.cast(serializationLocal.asType()).string(argumentName, "[i]");
                after.end();

                after.startAssert().string(depth, " == ", BytecodeRootNodeElement.safeCastShort("localImpl.contextDepth")).end();
                serializationElements.writeShort(after, BytecodeRootNodeElement.safeCastUnsignedShort("localImpl.localIndex"));

                after.end(); // for
                after.end(); // if
                break;
            case STACK_VALUE:
                String serializationStackValueCls = serializationStackValue.getSimpleName().toString();
                serializationElements.writeShort(after, BytecodeRootNodeElement.safeCastShort(String.format("((%s) %s).contextDepth", serializationStackValueCls, argumentName)));
                serializationElements.writeShort(after, BytecodeRootNodeElement.safeCastShort(String.format("((%s) %s).stackValueIndex", serializationStackValueCls, argumentName)));
                break;
            case LABEL:
                String serializationLabelCls = serializationLabel.getSimpleName().toString();
                serializationElements.writeShort(after, BytecodeRootNodeElement.safeCastShort(String.format("((%s) %s).contextDepth", serializationLabelCls, argumentName)));
                serializationElements.writeShort(after, BytecodeRootNodeElement.safeCastShort(String.format("((%s) %s).labelIndex", serializationLabelCls, argumentName)));
                break;
            case TAGS:
                serializationElements.writeInt(after, "encodedTags");
                break;
            case SHORT:
                serializationElements.writeShort(after, argumentName);
                break;
            case INTEGER:
                serializationElements.writeInt(after, argumentName);
                break;
            case CONSTANT: {
                if (argument.constantOperand().isPresent()) {
                    ConstantOperandModel constantOperand = argument.constantOperand().get();
                    if (constantOperand.kind() != ImmediateKind.CONSTANT) {
                        // Special case: inlined constant operands.
                        buildSerializeInlinedConstant(after, constantOperand.kind(), argument);
                        break;
                    }
                }
                String index = argumentName + "_index";
                before.startDeclaration(type(int.class), index);
                before.startCall("serialization.serializeObject").string(argumentName).end();
                before.end();
                serializationElements.writeInt(after, index);
                break;
            }
            case FINALLY_GENERATOR: {
                String index = "finallyGeneratorIndex";
                before.startDeclaration(type(short.class), index);
                before.startCall("serializeFinallyGenerator");
                before.string(argumentName);
                before.end(2);
                serializationElements.writeShort(after, "serialization.depth");
                serializationElements.writeShort(after, index);
                break;
            }
            default:
                throw new AssertionError("unexpected argument kind " + argument.kind());
        }
    }

    private void buildSerializeInlinedConstant(CodeTreeBuilder b, ImmediateKind kind, OperationArgument argument) {
        String encoded = BytecodeRootNodeElement.encodeInlinedConstant(kind, argument.name());
        switch (kind.width) {
            case LONG -> serializationElements.writeLong(b, encoded);
            case INT -> serializationElements.writeInt(b, encoded);
            case SHORT -> serializationElements.writeShort(b, encoded);
            case BYTE -> serializationElements.writeByte(b, encoded);
        }
    }

    private void buildDeserializeOperationArgument(CodeTreeBuilder b, OperationArgument argument) {
        TypeMirror argType = argument.builderType();
        String argumentName = argument.name();
        switch (argument.kind()) {
            case LOCAL:
                b.declaration(argType, argumentName, "context.getContext(buffer.readShort()).locals.get(buffer.readUnsignedShort())");
                break;
            case STACK_VALUE:
                b.declaration(argType, argumentName, "context.getContext(buffer.readShort()).stackValues.get(buffer.readShort())");
                break;
            case LABEL:
                b.declaration(argType, argumentName, "context.getContext(buffer.readShort()).labels.get(buffer.readShort())");
                break;
            case TAGS:
                b.declaration(argType, argumentName, "TAG_MASK_TO_TAGS.computeIfAbsent(buffer.readInt(), (v) -> mapTagMaskToTagsArray(v))");
                break;
            case SHORT:
                b.declaration(argType, argumentName, "buffer.readShort()");
                break;
            case INTEGER:
                b.declaration(argType, argumentName, "buffer.readInt()");
                break;
            case LOCAL_ARRAY:
                b.startDeclaration(argType, argumentName).startNewArray(arrayOf(types.BytecodeLocal), CodeTreeBuilder.singleString("buffer.readShort()")).end().end();
                b.startIf().string(argumentName, ".length != 0").end().startBlock();
                b.declaration(deserializationElement.asType(), "setterContext", "context.getContext(buffer.readShort())");
                b.startFor().string("int i = 0; i < ", argumentName, ".length; i++").end().startBlock();
                b.statement(argumentName, "[i] = setterContext.locals.get(buffer.readUnsignedShort())");
                b.end(); // if
                b.end();
                break;
            case CONSTANT:
                b.startDeclaration(argType, argumentName);
                if (argument.constantOperand().isPresent() && argument.constantOperand().get().kind() != ImmediateKind.CONSTANT) {
                    // Special case: inlined constant operands.
                    buildDeserializeInlinedConstant(b, argument.constantOperand().get().kind());
                } else {
                    if (!ElementUtils.isObject(argType)) {
                        b.cast(argType);
                    }
                    b.string("context.consts.get(buffer.readInt())");
                }
                b.end(); // declaration
                break;
            case FINALLY_GENERATOR:
                b.startDeclaration(argType, argumentName);
                b.string("context.getContext(buffer.readShort()).finallyGenerators.get(buffer.readShort())");
                b.end();
                break;
            default:
                throw new AssertionError("unexpected argument kind " + argument.kind());
        }
    }

    private void buildDeserializeInlinedConstant(CodeTreeBuilder b, ImmediateKind kind) {
        CodeTree read = CodeTreeBuilder.singleString(switch (kind.width) {
            case NONE -> throw new AssertionError("Non-encoded immediates cannot be deserialized.");
            case BYTE -> "buffer.readByte()";
            case SHORT -> "buffer.readShort()";
            case INT -> "buffer.readInt()";
            case LONG -> "buffer.readLong()";
        });
        b.tree(parent.decodeInlinedConstant(kind, read));
    }

    private CodeExecutableElement createFinish() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "finish");
        ex.addParameter(new CodeVariableElement(type(boolean.class), "registerNodes"));
        CodeTreeBuilder b = ex.createBuilder();

        b.startIf().string("state.operationSp != 0").end().startBlock();
        b.startThrow().startCall("state.failState").doubleQuote("Unexpected parser end - there are still operations on the stack. Did you forget to end them?").end().end();
        b.end();

        b.startAssert() //
                        .string("!").staticReference(types.TruffleOptions, "DetailedAssertions").string(" || ") //
                        .startStaticCall(parent.bytecodeRootNodesImpl.asType(), "validate").string("builtNodes").end(2);
        b.startIf().string("registerNodes && !nodes.isParsed()").end().startBlock();
        b.startStatement().string("nodes.setNodes(builtNodes.toArray(new ").type(parent.asType()).string("[0]))").end();
        b.end();

        b.startStatement().startStaticCall(rootStackElement.asType(), "release").string("state").end().end();
        b.lineComment("make sure its no longer used");
        b.statement("this.state = null");

        return ex;
    }

    private CodeExecutableElement createCreateLocal() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), types.BytecodeLocal, "createLocal");

        BytecodeRootNodeElement.addJavadoc(ex, "Creates a new local. Uses default values for the local's metadata.");

        CodeTreeBuilder b = ex.createBuilder();

        b.startReturn().startCall("createLocal");
        b.string("null"); // name
        b.string("null"); // info
        b.end(2);

        return ex;
    }

    private CodeExecutableElement createCreateLocalAllParameters() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), types.BytecodeLocal, "createLocal");
        ex.addParameter(new CodeVariableElement(type(Object.class), "name"));
        ex.addParameter(new CodeVariableElement(type(Object.class), "info"));

        BytecodeRootNodeElement.addJavadoc(ex, """
                        Creates a new local. Uses the given {@code name} and {@code info} in its local metadata.

                        @param name the name assigned to the local's slot.
                        @param info the info assigned to the local's slot.
                        @see BytecodeNode#getLocalNames
                        @see BytecodeNode#getLocalInfos
                        """);

        CodeTreeBuilder b = ex.createBuilder();

        if (model.enableSerialization) {
            b.startIf().string("serialization != null").end().startBlock();
            serializationWrapException(b, () -> {
                b.declaration(type(int.class), "nameId");
                b.startIf().string("name != null").end().startBlock();
                b.statement("nameId = serialization.serializeObject(name)");
                b.end().startElseBlock();
                b.statement("nameId = -1");
                b.end();

                b.declaration(type(int.class), "infoId");
                b.startIf().string("info != null").end().startBlock();
                b.statement("infoId = serialization.serializeObject(info)");
                b.end().startElseBlock();
                b.statement("infoId = -1");
                b.end();

                serializationElements.writeShort(b, serializationElements.codeCreateLocal);
                serializationElements.writeInt(b, "nameId");
                serializationElements.writeInt(b, "infoId");
            });
            b.startReturn().startNew(serializationLocal.asType());
            b.string("serialization.depth");
            b.string("serialization.localCount++");
            b.end(2);
            b.end();
        }

        if (model.enableBlockScoping) {
            b.declaration(operationStack.asType(), "scope", "state.getCurrentScope()");
            b.declaration(type(short.class), "localIndex", "state.allocateBytecodeLocal() /* unique global index */");
            b.declaration(type(short.class), "frameIndex",
                            BytecodeRootNodeElement.safeCastUnsignedShort("USER_LOCALS_START_INDEX + scope.getFrameOffset() + scope.getNumLocals()") + " /* location in frame */");
            b.startDeclaration(type(int.class), "tableIndex").startCall("state.doEmitLocal");
            b.string("state.bci");
            b.string("-1 /* will be patched at end of block */");
            b.string("Short.toUnsignedInt(localIndex)");
            b.string("Short.toUnsignedInt(frameIndex)");
            b.string("name");
            b.string("info");
            b.end().end();
            b.statement("scope.registerLocal(tableIndex)");
        } else {
            b.declaration(type(short.class), "localIndex", "state.allocateBytecodeLocal() /* unique global index */");
            b.declaration(type(short.class), "frameIndex", BytecodeRootNodeElement.safeCastUnsignedShort("USER_LOCALS_START_INDEX + Short.toUnsignedInt(localIndex)") + " /* location in frame */");
            b.statement("state.doEmitLocal(name, info)");
        }

        b.startDeclaration(bytecodeLocalImpl.asType(), "local");

        b.startNew(bytecodeLocalImpl.asType()).string("frameIndex");
        b.string("localIndex");
        b.string(operationStack.read(model.rootOperation, "state.operationStack[state.rootOperationSp]", operationFields.index));
        if (model.enableBlockScoping) {
            b.string("scope");
            b.string("scope.sequenceNumber");
        }

        b.end(); // new

        b.end();
        b.startReturn().string("local").end();
        return ex;
    }

    private void serializationWrapException(CodeTreeBuilder b, Runnable r) {
        b.startTryBlock();
        r.run();
        b.end().startCatchBlock(type(IOException.class), "ex");
        b.startThrow().startNew(type(IOError.class)).string("ex").end(2);
        b.end();
    }

    private CodeExecutableElement createCreateLabel() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), types.BytecodeLabel, "createLabel");

        BytecodeRootNodeElement.addJavadoc(ex, "Creates a new label. The result should be {@link #emitLabel emitted} and can be {@link #emitBranch branched to}.");

        CodeTreeBuilder b = ex.createBuilder();

        if (model.enableSerialization) {
            b.startIf().string("serialization != null").end().startBlock();
            serializationWrapException(b, () -> {
                serializationElements.writeShort(b, serializationElements.codeCreateLabel);
            });

            b.startReturn().startNew(serializationLabel.asType());
            b.string(serialization.getName(), ".", serializationElements.depth.getName());
            b.string(serialization.getName(), ".", serializationElements.labelCount.getName(), "++");
            b.end(2);
            b.end();
        }

        /**
         * To keep control flow reasonable, emitBranch checks that branches target labels defined in
         * the same operation or an enclosing one. The check is thwarted if the user directly
         * defines a label in a branching control structure (e.g., TryCatch(emitLabel(lbl),
         * branch(lbl)) is unreasonable but passes the check). Requiring labels to be defined in
         * Root or Block operations prevents this edge case.
         */
        b.declaration(operationStack.asType(), "operationStack", "state.peekOperation()");
        b.startIf();
        b.string("operationStack == null || (operationStack.operation != ").tree(parent.createOperationConstant(model.blockOperation));
        b.string(" && operationStack.operation != ").tree(parent.createOperationConstant(model.rootOperation)).string(")");
        b.end().startBlock();
        b.startThrow().startCall("state.failState").doubleQuote("Labels must be created inside either Block or Root operations.").end().end();
        b.end();

        b.startAssign("BytecodeLabel result").startNew(bytecodeLabelImpl.asType());
        b.string("state.numLabels++");
        b.string(UNINIT);
        b.string("operationStack.sequenceNumber");
        b.end(2);

        b.statement("operationStack.addDeclaredLabel(result)");

        b.startReturn().string("result").end();

        return ex;
    }

    private static String getBuilderMethodJavadocHeader(String action, OperationModel operation) {
        StringBuilder sb = new StringBuilder(action);

        if (operation.isCustom()) {
            sb.append(" a custom ");
            switch (operation.kind) {
                case CUSTOM:
                case CUSTOM_YIELD:
                case CUSTOM_RETURN:
                case CUSTOM_INSTRUMENTATION:
                    CustomOperationModel customOp = operation.parent.getCustomOperationForOperation(operation);
                    sb.append("{@link ");
                    sb.append(customOp.getTemplateType().getQualifiedName());
                    sb.append(" ");
                    sb.append(operation.name);
                    sb.append("}");
                    break;
                case CUSTOM_SHORT_CIRCUIT:
                    // short-circuit ops don't have a defining class
                    sb.append(operation.name);
                    break;
                default:
                    throw new AssertionError("Unexpected operation kind for operation " + operation);
            }
        } else {
            sb.append(" a built-in ");
            sb.append(operation.name);
        }
        sb.append(" operation.");
        return sb.toString();
    }

    private static String getOperationSignatureJavadoc(OperationModel operation) {
        StringBuilder result = new StringBuilder();
        result.append("Signature: ");
        result.append(operation.name);
        result.append("(");

        boolean first = true;
        for (DynamicOperandModel dynamicOperand : operation.dynamicOperands) {
            if (!first) {
                result.append(", ");
            }
            first = false;

            boolean firstOperandName = true;
            for (String operandName : dynamicOperand.names()) {
                if (!firstOperandName) {
                    result.append("|");
                }
                firstOperandName = false;
                result.append(operandName);
            }

            if (dynamicOperand.isVariadic()) {
                result.append("...");
            }
        }
        result.append(")");

        if (operation.kind == OperationKind.ROOT) {
            // do nothing
        } else if (operation.isSourceOnly()) {
            result.append(" -> n/a (metadata-only)");
        } else if (operation.forwardsChildResult) {
            result.append(" -> void/Object");
        } else if (operation.isVoid || operation.kind == OperationKind.RETURN) {
            result.append(" -> void");
        } else if (operation.isCustom()) {
            result.append(" -> ");
            result.append(ElementUtils.getSimpleName(
                            operation.instructions.getFirst().signature.returnType()));
        } else {
            result.append(" -> Object");
        }

        return result.toString();
    }

    private static void addBeginOrEmitOperationDoc(OperationModel operation, CodeExecutableElement ex) {
        List<String> lines = new ArrayList<>(1);

        if (operation.hasChildren()) {
            lines.add(getBuilderMethodJavadocHeader("Begins", operation));
        } else {
            lines.add(getBuilderMethodJavadocHeader("Emits", operation));
        }

        lines.add("<p>");
        lines.add(getOperationSignatureJavadoc(operation));

        if (operation.javadoc != null && !operation.javadoc.isBlank()) {
            lines.add("<p>");
            for (String line : operation.javadoc.strip().split("\n")) {
                lines.add(line);
            }
        }

        if (operation.hasChildren()) {
            lines.add("<p>");
            lines.add("A corresponding call to {@link #end" + operation.name + "} is required to end the operation.");
        }

        if (operation.operationBeginArguments.length != 0) {
            lines.add(" ");
            for (OperationArgument argument : operation.operationBeginArguments) {
                lines.add(argument.toJavadocParam());
            }
        }

        BytecodeRootNodeElement.addJavadoc(ex, lines);
    }

    private static void addEndOperationDoc(OperationModel operation, CodeExecutableElement ex) {
        if (!operation.hasChildren()) {
            throw new AssertionError("tried generating end method for operation with no children");
        }

        List<String> lines = new ArrayList<>(1);
        lines.add(getBuilderMethodJavadocHeader("Ends", operation));
        lines.add("<p>");
        lines.add(getOperationSignatureJavadoc(operation));

        if (operation.kind == OperationKind.TAG) {
            lines.add("<p>");
            lines.add("The tags passed to this method should match the ones used in the corresponding {@link #beginTag} call.");
        }

        lines.add(" ");
        if (operation.operationEndArguments.length != 0) {
            for (OperationArgument argument : operation.operationEndArguments) {
                lines.add(argument.toJavadocParam());
            }
        }
        lines.add("@see #begin" + operation.name);

        BytecodeRootNodeElement.addJavadoc(ex, lines);
    }

    private void addBeginRootOperationDoc(OperationModel rootOperation, CodeExecutableElement ex) {
        if (rootOperation.kind != OperationKind.ROOT) {
            throw new AssertionError("tried generating beginRoot doc for non-root operation");
        }

        List<String> lines = new ArrayList<>(2);
        lines.add("Begins a new root node.");
        lines.add("<p>");
        lines.add(getOperationSignatureJavadoc(rootOperation));
        lines.add("<p>");
        for (String line : rootOperation.javadoc.strip().split("\n")) {
            lines.add(line);
        }

        lines.add(" ");
        for (OperationArgument operationArgument : rootOperation.operationBeginArguments) {
            lines.add(operationArgument.toJavadocParam());
        }
        if (model.prolog != null && model.prolog.operation.operationBeginArguments.length != 0) {
            for (OperationArgument operationArgument : model.prolog.operation.operationBeginArguments) {
                lines.add(operationArgument.toJavadocParam());
            }
        }

        BytecodeRootNodeElement.addJavadoc(ex, lines);
    }

    private CodeExecutableElement createBegin(OperationModel operation) {
        if (operation.kind == OperationKind.ROOT) {
            return createBeginRoot(operation);
        }
        Modifier visibility = operation.isPrivate ? PRIVATE : PUBLIC;
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(visibility), type(void.class), "begin" + operation.builderName);

        for (OperationArgument arg : operation.operationBeginArguments) {
            ex.addParameter(arg.toVariableElement());
        }
        addBeginOrEmitOperationDoc(operation, ex);

        CodeTreeBuilder b = ex.createBuilder();

        if (operation.kind == OperationKind.TAG) {
            ex.setVarArgs(true);
            b.startIf().string("newTags.length == 0").end().startBlock();
            b.startThrow().startCall("state.failArgument").doubleQuote("The tags parameter for beginTag must not be empty. Please specify at least one tag.").end().end();
            b.end();
            b.startIf().string("this.tags == 0").end().startBlock();
            b.returnStatement();
            b.end();

            b.startDeclaration(type(int.class), "encodedTags").startStaticCall(parent.configEncoder.asType(), "encodeTags").string("newTags").end().end();
            b.startIf().string("(encodedTags & this.tags) == 0").end().startBlock();
            b.returnStatement();
            b.end();
        } else if (operation.isSourceOnly()) {
            b.startIf().string("!parseSources").end().startBlock();
            b.returnStatement();
            b.end();
        }

        if (model.enableSerialization && !operation.isInternal) {
            b.startIf().string("serialization != null").end().startBlock();
            createSerializeBegin(operation, b);
            b.statement("return");
            b.end();
        }

        if (operation.requiresRootOperation()) {
            b.startStatement().startCall("validateRootOperationBegin").end(2);
        }

        if (operation.hasConstantOperands()) {
            int index = 0;
            for (ConstantOperandModel operand : operation.constantOperands.before()) {
                buildConstantOperandValidation(b, operand.type(), operation.getOperationBeginArgumentName(index++));
            }
        }

        List<String> constantOperandValues = emitConstantBeginOperands(b, operation);

        if (operation.kind == OperationKind.CUSTOM_INSTRUMENTATION) {
            b.startIf().string(parent.configEncoder.checkInstrumentationDisabled("instrumentations", operation)).end().startBlock();
            b.returnStatement();
            b.end();
        }

        if (operation.isCustom() && !operation.customModel.implicitTags.isEmpty()) {
            VariableElement tagConstants = lookupTagConstant(operation.customModel.implicitTags);
            if (tagConstants != null) {
                buildBegin(b, model.tagOperation, tagConstants.getSimpleName().toString());
            }
        }

        switch (operation.kind) {
            case BLOCK:
                if (model.enableBlockScoping) {
                    b.declaration(operationStack.asType(), "parentScope", "state.getCurrentScope()");
                }
                break;
            case STORE_LOCAL: /* LOAD_LOCAL, CLEAR_LOCAL handled by createEmit */
            case STORE_LOCAL_MATERIALIZED:
            case LOAD_LOCAL_MATERIALIZED:
                emitValidateLocalScope(b, operation);
                break;
            case STORE_STACKVALUE: /* LOAD_STACKVALUE handled by createEmit */
                emitValidateStackValueScope(b, operation);
                break;
            case BIND_STACKVALUE:
                b.declaration(type(int.class), "stackValueOwnerSp", UNINIT);
                b.startFor().string("int i = state.operationSp - 1; i >= state.rootOperationSp; i--").end().startBlock();
                b.startSwitch().string("state.operationStack[i].operation").end().startBlock();
                b.startCase().tree(parent.createOperationConstant(model.sourceOperation)).end();
                b.startCase().tree(parent.createOperationConstant(model.sourceSectionPrefixOperation)).end();
                b.startCase().tree(parent.createOperationConstant(model.sourceSectionSuffixOperation)).end();
                b.startCaseBlock();
                b.lineComment("skip source operations");
                b.statement("continue");
                b.end();
                b.end();
                b.statement("stackValueOwnerSp = i");
                b.statement("break");
                b.end();
                b.startStatement().startCall(getValidateBindStackValueOwner().getSimpleName().toString()).string("stackValueOwnerSp").end().end();
                b.declaration(operationStack.asType(), "stackValueOwner", "state.operationStack[stackValueOwnerSp]");
                break;
        }

        if (operation.kind != OperationKind.FINALLY_HANDLER && !operation.isSourceOnly()) {
            b.startStatement().startCall("beforeChild").string("state.operationSp").end(2);
        }

        if (operation.kind == OperationKind.TAG) {
            b.declaration(parent.tagNode.asType(), "node", "new TagNode(encodedTags & this.tags, state.bci)");
            b.startIf().string("state.tagNodes == null").end().startBlock();
            b.statement("state.tagNodes = new ArrayList<>()");
            b.end();
            b.declaration(type(int.class), "nodeId", "state.tagNodes.size()");
            b.statement("state.tagNodes.add(node)");
        }

        /*
         * NB: initOperationBeginData is side-effecting: it can emit declarations that are
         * referenced by the returned CodeTree. We have to call it before we start the
         * beginOperation call.
         */
        Map<OperationField, String> initValues = initOperationBeginData(b, operation, constantOperandValues);
        b.startDeclaration(operationStack.asType(), "operation").startCall("beginOperation");
        b.tree(parent.createOperationConstant(operation));
        b.end(2);
        b.tree(operationStack.createInitialize(operation, "operation", initValues));

        switch (operation.kind) {
            case BLOCK:
                if (model.enableBlockScoping) {
                    b.tree(operationStack.write(operation, operationFields.frameOffset, "parentScope.getFrameOffset() + parentScope.getNumLocals()"));
                }
                break;
            case TAG:
                buildEmitInstruction(b, null, model.tagEnterInstruction, "nodeId");
                break;
        }

        return ex;
    }

    private CodeExecutableElement getValidateLocalScope(boolean materialized) {
        if (materialized) {
            if (validateMaterializedLocalScope == null) {
                validateMaterializedLocalScope = createValidateLocalScope(true);
                this.add(validateMaterializedLocalScope);
            }
            return validateMaterializedLocalScope;
        } else {
            if (validateLocalScope == null) {
                validateLocalScope = createValidateLocalScope(false);
                this.add(validateLocalScope);
            }
            return validateLocalScope;
        }
    }

    private CodeExecutableElement createValidateLocalScope(boolean materialized) {
        String name = materialized ? "validateMaterializedLocalScope" : "validateLocalScope";
        CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), name);
        method.addParameter(new CodeVariableElement(types.BytecodeLocal, "local"));

        CodeTreeBuilder b = method.createBuilder();

        b.startDeclaration(bytecodeLocalImpl.asType(), "localImpl");
        b.cast(bytecodeLocalImpl.asType()).string("local");
        b.end();

        if (model.enableBlockScoping) {
            b.startIf().string("localImpl.scope.sequenceNumber != localImpl.scopeSequenceNumber || !localImpl.scope.getValid()").end().startBlock();
            b.startThrow().startCall("state.failArgument").doubleQuote("Local variable scope of this local is no longer valid.").end().end();
            b.end();
        }

        if (materialized) {
            // Local must belong to the current root node or an outer root node.
            if (model.enableBlockScoping) {
                // The scope check above suffices to check nesting.
            } else {
                // Otherwise, ensure the local's root is on the stack.
                b.declaration(rootStackElement.asType(), "currentState", "this.state");
                b.startWhile().string("currentState != null").end().startBlock();
                buildOperationStackWalk(b, "0", () -> {
                    b.startSwitch().string("operation.operation").end().startBlock();
                    b.startCase().tree(parent.createOperationConstant(model.rootOperation)).end();
                    b.startCaseBlock();
                    b.startIf().string(operationStack.read(model.rootOperation, "operation", operationFields.index), " == localImpl.rootIndex").end().startBlock();
                    b.lineComment("root node found");
                    b.statement("return");
                    b.end();
                    b.end(); // case root
                    b.end(); // switch
                }, "currentState");
                b.statement("currentState = currentState.parent");
                b.end();

                b.startThrow().startCall("state.failArgument").doubleQuote(
                                "Local variables used in materialized accesses must belong to the current root node or an outer root node.").end().end();
            }
        } else {
            // Local must belong to the current root node.
            b.declaration(operationStack.asType(), "rootOperation", "getCurrentRootOperationData()");
            b.startIf().string(operationStack.read(model.rootOperation, "rootOperation", operationFields.index), " != localImpl.rootIndex").end().startBlock();

            String materializedAccessAdvice = "Consider using materialized local accesses (i.e., LoadLocalMaterialized/StoreLocalMaterialized or MaterializedLocalAccessor) to access locals from an outer root node.";
            if (!model.enableMaterializedLocalAccesses) {
                materializedAccessAdvice += " Materialized local accesses are currently disabled and can be enabled using the enableMaterializedLocalAccesses field of @GenerateBytecode.";
            }

            b.startThrow().startCall("state.failArgument").doubleQuote("Local variable must belong to the current root node. " + materializedAccessAdvice).end().end();
            b.end();
        }

        return method;
    }

    private void emitValidateLocalScope(CodeTreeBuilder b, OperationModel operation) {
        boolean materialized = operation.instruction().kind.isLocalVariableMaterializedAccess();
        emitValidateLocalScope(b, materialized, operation.getOperationBeginArgumentName(0));
    }

    private void emitValidateLocalScope(CodeTreeBuilder b, boolean materialized, String localName) {
        b.startStatement().startCall(getValidateLocalScope(materialized).getSimpleName().toString()).string(localName).end().end();
    }

    private CodeExecutableElement getValidateStackValueScope() {
        if (validateStackValueScope == null) {
            validateStackValueScope = createValidateStackValueScope();
            this.add(validateStackValueScope);
        }
        return validateStackValueScope;
    }

    private CodeExecutableElement createValidateStackValueScope() {
        CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "validateStackValueScope");
        method.addParameter(new CodeVariableElement(types.StackValue, "stackValue"));

        CodeTreeBuilder b = method.createBuilder();

        b.startDeclaration(stackValueImpl.asType(), "stackValueImpl");
        b.cast(stackValueImpl.asType()).string("stackValue");
        b.end();

        b.declaration(operationStack.asType(), "rootOperation", "getCurrentRootOperationData()");
        b.startIf().string(operationStack.read(model.rootOperation, "rootOperation", operationFields.index), " != stackValueImpl.rootIndex").end().startBlock();
        b.startThrow().startCall("state.failArgument").doubleQuote("Stack value must belong to the current root node.").end().end();
        b.end();

        b.startIf().string("stackValueImpl.declaringOperationSp >= state.operationSp").end().startBlock();
        b.startThrow().startCall("state.failArgument").doubleQuote("Stack value must belong to an active custom operation or Block in the current root node.").end().end();
        b.end();

        b.declaration(operationStack.asType(), "operation", "state.operationStack[stackValueImpl.declaringOperationSp]");
        b.startIf().string("operation.sequenceNumber != stackValueImpl.declaringOp").end().startBlock();
        b.startThrow().startCall("state.failArgument").doubleQuote("Stack value must belong to an active custom operation or Block in the current root node.").end().end();
        b.end();

        return method;
    }

    private void emitValidateStackValueScope(CodeTreeBuilder b, OperationModel operation) {
        b.startStatement().startCall(getValidateStackValueScope().getSimpleName().toString()).string(operation.getOperationBeginArgumentName(0)).end().end();
    }

    private CodeExecutableElement getValidateBindStackValueOwner() {
        if (validateBindStackValueOwner == null) {
            validateBindStackValueOwner = createValidateBindStackValueOwner();
            this.add(validateBindStackValueOwner);
        }
        return validateBindStackValueOwner;
    }

    private CodeExecutableElement createValidateBindStackValueOwner() {
        CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "validateBindStackValueOwner");
        method.addParameter(new CodeVariableElement(type(int.class), "stackValueOwnerSp"));
        CodeTreeBuilder b = method.createBuilder();

        record ValidateBindStackValueOwnerGroup(boolean allowed, int customVariadicIndex)
                        implements
                            Comparable<ValidateBindStackValueOwnerGroup> {
            @Override
            public int compareTo(ValidateBindStackValueOwnerGroup other) {
                int result = Boolean.compare(allowed, other.allowed);
                return result != 0 ? result : Integer.compare(customVariadicIndex, other.customVariadicIndex);
            }
        }

        TreeMap<ValidateBindStackValueOwnerGroup, List<OperationModel>> operationsByGroup = model.getOperations().stream().collect(Collectors.groupingBy(
                        op -> {
                            boolean allowed = switch (op.kind) {
                                case BLOCK, CUSTOM, CUSTOM_RETURN, CUSTOM_YIELD -> true;
                                default -> false;
                            };
                            int customVariadicIndex = op.isCustomVariadic() ? op.numDynamicOperands() - 1 : -1;
                            return new ValidateBindStackValueOwnerGroup(allowed, customVariadicIndex);
                        }, TreeMap::new, Collectors.toList()));

        b.declaration(operationStack.asType(), "stackValueOwner", "state.operationStack[stackValueOwnerSp]");
        b.startSwitch().string("stackValueOwner.operation").end().startBlock();

        for (var entry : operationsByGroup.entrySet()) {
            ValidateBindStackValueOwnerGroup group = entry.getKey();
            if (group.allowed && group.customVariadicIndex == -1) {
                // Operation always supports stack value binding.
                continue;
            }

            for (OperationModel operation : entry.getValue()) {
                b.startCase().tree(parent.createOperationConstant(operation)).end();
            }
            b.startCaseBlock();
            if (!group.allowed) {
                // Operation does not support stack value binding.
                b.startThrow().startCall("state.failState").doubleQuote("BindStackValue can only be used in a custom operation or Block.").end().end();
            } else if (group.customVariadicIndex == 0) {
                // Operand is always in variadic position.
                b.startThrow().startCall("state.failState").doubleQuote("BindStackValue cannot be used in variadic operand position.").end().end();
            } else {
                // Operation may be in variadic position.
                b.startIf().string("stackValueOwner.childCount >= ").string(group.customVariadicIndex).end().startBlock();
                b.startThrow().startCall("state.failState").doubleQuote("BindStackValue cannot be used in variadic operand position.").end().end();
                b.end();
                b.statement("break");
            }
            b.end();
        }
        b.end();

        return method;
    }

    private CodeExecutableElement createBeginRoot(OperationModel rootOperation) {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), type(void.class), "beginRoot");
        if (model.prolog != null && model.prolog.operation.operationBeginArguments.length != 0) {
            for (OperationArgument operationArgument : model.prolog.operation.operationBeginArguments) {
                ex.addParameter(operationArgument.toVariableElement());
            }
        }
        addBeginRootOperationDoc(rootOperation, ex);

        CodeTreeBuilder b = ex.getBuilder();

        if (model.enableSerialization) {
            b.startIf().string("serialization != null").end().startBlock();
            createSerializeBegin(rootOperation, b);
            b.statement("return");
            b.end();
        }

        if (model.prolog != null) {
            for (OperationArgument operationArgument : model.prolog.operation.operationBeginArguments) {
                buildConstantOperandValidation(b, operationArgument.builderType(), operationArgument.name());
            }
        }

        b.startIf().string("state.rootOperationSp != -1").end().startBlock(); // {
        b.statement("state = state.getNext()");
        b.end(); // }
        b.statement("state.rootOperationSp = state.operationSp");
        b.statement("state.instrumentations = instrumentations");
        b.statement("state.tags = tags");
        b.statement("state.parseSources = parseSources");
        emitRequestLeaderBci(b, "Reset the rewriter");

        Map<OperationField, String> initValues = new HashMap<>();
        initValues.put(operationFields.index, "checkOverflowInt(numRoots++, \"Root node count\")");
        b.startDeclaration(operationStack.asType(), "operation").startCall("beginOperation");
        b.tree(parent.createOperationConstant(rootOperation));
        b.end(2);
        b.tree(operationStack.createInitialize(rootOperation, "operation", initValues));
        b.end();

        if (model.enableInstructionTracing) {
            b.startIf().string(parent.configEncoder.checkInstructionTracingEnabled("instrumentations")).end().startBlock();
            b.statement("int constantIndex = state.addConstant(findOrCreateInstructionTracer())");
            b.statement("assert constantIndex == INSTRUCTION_TRACER_CONSTANT_INDEX");
            b.end();
        }

        b.startIf().string("reparseReason == null").end().startBlock();
        b.statement("builtNodes.add(null)");
        b.end();

        if (model.enableBlockScoping) {
            b.tree(operationStack.write(rootOperation, operationFields.frameOffset, "state.numLocals"));
        }

        if (needsGranularRootOperations()) {
            if (model.enableRootTagging) {
                buildBegin(b, model.tagOperation, lookupTagConstant(types.StandardTags_RootTag).getSimpleName().toString());
            }

            // If prolog defined, emit prolog before Root's child.
            if (model.prolog != null) {
                if (model.prolog.operation.operationEndArguments.length != 0) {
                    // If the prolog has end constants, we'll need to patch them in endRoot.
                    b.tree(operationStack.write(rootOperation, operationFields.prologBci, "state.bci"));
                }

                Map<ConstantOperandModel, String> constantOperandValues = emitConstantOperands(b, model.prolog.operation);
                buildEmitOperationInstruction(b, model.prolog.operation, model.prolog.operation.instruction(), constantOperandValues, null);
            }
            if (model.epilogReturn != null) {
                buildBegin(b, model.epilogReturn.operation);
            }

            if (model.enableRootBodyTagging) {
                buildBegin(b, model.tagOperation, lookupTagConstant(types.StandardTags_RootBodyTag).getSimpleName().toString());
            }
        } else {
            VariableElement tagConstants = getAllRootTagConstants();
            if (tagConstants != null) {
                buildBegin(b, model.tagOperation, tagConstants.getSimpleName().toString());
            }
        }

        buildBegin(b, model.blockOperation);

        return ex;
    }

    void emitThrowEncodingException(CodeTreeBuilder b, String reason) {
        b.startThrow().startStaticCall(types.BytecodeEncodingException, "create");
        b.string(reason);
        b.end(2);
    }

    private boolean needsGranularRootOperations() {
        // Prolog/epilog emission, if necessary, needs to be interleaved with tag emission.
        return model.prolog != null || model.epilogExceptional != null || model.epilogReturn != null;
    }

    private VariableElement getAllRootTagConstants() {
        if (model.enableRootTagging && model.enableRootBodyTagging) {
            return lookupTagConstant(types.StandardTags_RootTag, types.StandardTags_RootBodyTag);
        } else if (model.enableRootTagging) {
            return lookupTagConstant(types.StandardTags_RootTag);
        } else if (model.enableRootBodyTagging) {
            return lookupTagConstant(types.StandardTags_RootBodyTag);
        } else {
            return null;
        }
    }

    private VariableElement lookupTagConstant(TypeMirror... tags) {
        return lookupTagConstant(List.of(tags));
    }

    private VariableElement lookupTagConstant(List<TypeMirror> tags) {
        String name = "TAGS";
        for (TypeMirror type : tags) {
            name += "_" + ElementUtils.createConstantName(ElementUtils.getSimpleName(type));
        }
        VariableElement existing = this.findField(name);
        if (existing != null) {
            return existing;
        }

        CodeVariableElement newVariable = new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), arrayOf(type(Class.class)), name);
        CodeTreeBuilder b = newVariable.createInitBuilder();
        b.string("new Class<?>[]{").startCommaGroup();
        for (TypeMirror type : tags) {
            b.typeLiteral(type);
        }
        b.end().string("}");

        this.add(newVariable);
        return newVariable;

    }

    private void createSerializeBegin(OperationModel operation, CodeTreeBuilder b) {
        serializationWrapException(b, () -> {

            if (operation.kind == OperationKind.ROOT) {
                b.startDeclaration(serializationRootNode.asType(), "node");
                b.startNew(serializationRootNode.asType());
                b.startStaticCall(types.FrameDescriptor, "newBuilder").end();
                b.string("serialization.depth");
                b.startCall("checkOverflowInt").string("serialization.rootCount++").doubleQuote("Root node count").end();
                b.end();
                b.end(); // declaration
                b.statement("serialization.rootStack.push(node)");
                b.statement("serialization.builtNodes.add(node)");
            }

            CodeTreeBuilder afterOperation = CodeTreeBuilder.createBuilder();
            for (OperationArgument argument : operation.operationBeginArguments) {
                buildSerializeOperationArgument(b, afterOperation, argument);
            }
            serializationElements.writeShort(b, serializationElements.codeBegin[operation.id]);
            b.tree(afterOperation.build());
        });
    }

    private Map<OperationField, String> initOperationBeginData(CodeTreeBuilder b, OperationModel operation, List<String> constantOperandValues) {
        Map<OperationField, String> values = new HashMap<>();
        switch (operation.kind) {
            case ROOT:
                throw new AssertionError("should not reach here");
            case STORE_LOCAL:
            case STORE_LOCAL_MATERIALIZED:
            case LOAD_LOCAL_MATERIALIZED:
            case LOAD_LOCAL:
            case CLEAR_LOCAL:
                values.put(operationFields.local, "(BytecodeLocalImpl)" + operation.getOperationBeginArgumentName(0));
                break;
            case STORE_STACKVALUE:
                values.put(operationFields.stackValue, "(StackValueImpl)" + operation.getOperationBeginArgumentName(0));
                break;
            case BIND_STACKVALUE:
                values.put(operationFields.declaringOp, "stackValueOwner.sequenceNumber");
                values.put(operationFields.declaringOperationSp, "stackValueOwnerSp");
                break;
            case IF_THEN:
                values.put(operationFields.thenReachable, "state.reachable");
                break;
            case IF_THEN_ELSE:
            case CONDITIONAL:
                values.put(operationFields.thenReachable, "state.reachable");
                values.put(operationFields.elseReachable, "state.reachable");
                break;
            case WHILE:
                values.put(operationFields.whileStartBci, requestLeaderBci("while loop header"));
                values.put(operationFields.bodyReachable, "state.reachable");
                break;
            case TRY_CATCH:
                values.put(operationFields.handlerId, "++state.numHandlers");
                values.put(operationFields.stackHeight, "state.currentStackHeight");
                values.put(operationFields.tryStartBci, "state.bci");
                values.put(operationFields.operationReachable, "state.reachable");
                values.put(operationFields.tryReachable, "state.reachable");
                values.put(operationFields.catchReachable, "state.reachable");
                break;
            case TRY_FINALLY:
                values.put(operationFields.handlerId, "++state.numHandlers");
                values.put(operationFields.stackHeight, "state.currentStackHeight");
                values.put(operationFields.finallyGenerator, operation.getOperationBeginArgumentName(0));
                values.put(operationFields.tryStartBci, "state.bci");
                values.put(operationFields.operationReachable, "state.reachable");
                values.put(operationFields.tryReachable, "state.reachable");
                values.put(operationFields.catchReachable, "false");
                break;
            case TRY_CATCH_OTHERWISE:
                values.put(operationFields.handlerId, "++state.numHandlers");
                values.put(operationFields.stackHeight, "state.currentStackHeight");
                values.put(operationFields.finallyGenerator, operation.getOperationBeginArgumentName(0));
                values.put(operationFields.tryStartBci, "state.bci");
                values.put(operationFields.operationReachable, "state.reachable");
                values.put(operationFields.tryReachable, "state.reachable");
                values.put(operationFields.catchReachable, "state.reachable");
                break;
            case FINALLY_HANDLER:
                values.put(operationFields.finallyOperationSp, "finallyOperationSp");
                break;
            case CUSTOM:
            case CUSTOM_YIELD:
            case CUSTOM_RETURN:
            case CUSTOM_INSTRUMENTATION:
                if (operation.hasConstantOperands()) {
                    List<OperationField> fields = operationFields.getConstants(operation.constantOperands.before(), false);
                    if (fields.size() != constantOperandValues.size()) {
                        throw new AssertionError("Expected %d constant operands but %d values were provided.".formatted(fields.size(), constantOperandValues.size()));
                    }
                    for (int i = 0; i < fields.size(); i++) {
                        values.put(fields.get(i), constantOperandValues.get(i));
                    }
                }
                break;
            case CUSTOM_SHORT_CIRCUIT:
            case RETURN:
                break;
            case TAG:
                values.put(operationFields.nodeId, "nodeId");
                values.put(operationFields.operationReachable, "state.reachable");
                values.put(operationFields.startStackHeight, "state.currentStackHeight");
                values.put(operationFields.node, "node");
                break;
            case BLOCK:
                values.put(operationFields.startStackHeight, "state.currentStackHeight");
                values.put(operationFields.numStackValues, "0");
                break;
            case SOURCE:
                String source = operation.getOperationBeginArgumentName(0);
                if (model.sourceContentSupplier != null) {
                    b.declaration(types.Source, "newSource", source);
                    source = "newSource";
                }
                b.startIf().string(source + ".hasBytes()").end().startBlock();
                b.startThrow().startCall("state.failArgument").doubleQuote("Byte-based sources are not supported.").end(2);
                b.end();

                if (model.sourceContentSupplier != null) {
                    b.startIf().string("parseSourceContent && !").string(source).string(".hasCharacters()").end().startBlock();
                    b.startAssign(source).startStaticCall(model.sourceContentSupplier).string("language").string(source).end(2);
                    b.startIf().string(source).string(" == null").end().startBlock();
                    b.startThrow().startNew(type(IllegalStateException.class)).doubleQuote("Source character supplier cannot return null.").end(2);
                    b.end().startElseIf().string(source + ".hasBytes()").end().startBlock();
                    b.startThrow().startNew(type(IllegalStateException.class)).doubleQuote(
                                    "Source character supplier returned a byte-based source, but only character-based sources are supported.").end(2);
                    b.end();
                    b.end();
                }

                b.statement("int index = sources.indexOf(", source, ")");
                b.startIf().string("index == -1").end().startBlock();
                b.statement("index = sources.size()");
                b.statement("sources.add(", source, ")");
                b.end();

                values.put(operationFields.sourceIndex, "index");
                break;

            case SOURCE_SECTION:
                b.declaration(type(int.class), "foundSourceIndex", "-1");
                b.declaration(rootStackElement.asType(), "currentState", "this.state");
                b.startWhile().string("currentState != null").end().startBlock();
                b.string("loop: ");
                // NB: walk entire operation stack, not just until root operation.
                buildOperationStackWalk(b, "0", () -> {
                    b.startSwitch().string("currentState.operationStack[i].operation").end().startBlock();

                    b.startCase().tree(parent.createOperationConstant(model.sourceOperation)).end();
                    b.startCaseBlock();
                    emitCastOperationData(b, model.sourceOperation, "i", "sourceData", "currentState", false);
                    b.statement("foundSourceIndex = ", operationStack.read(model.sourceOperation, "sourceData", operationFields.sourceIndex));
                    b.statement("break loop");
                    b.end(); // case epilog
                    b.end(); // switch
                }, "currentState");
                b.statement("currentState = currentState.parent");
                b.end();

                b.startIf().string("foundSourceIndex == -1").end().startBlock();
                b.startThrow().startCall("state.failState").doubleQuote("No enclosing Source operation found - each SourceSection must be enclosed in a Source operation.").end().end();
                b.end();

                b.declaration(type(int.class), "startBci");
                b.startIf().string("state.rootOperationSp == -1").end().startBlock();
                b.lineComment("not in a root yet");
                b.statement("startBci = 0");
                b.end().startElseBlock();
                b.statement("startBci = state.bci");
                b.end();

                values.put(operationFields.sourceIndex, "foundSourceIndex");
                values.put(operationFields.startBci, "startBci");

                /*
                 * Operation sequence numbers are local to a root stack element. The enclosing root
                 * index distinguishes source sections belonging to nested root states.
                 */
                String enclosingRootIndex = "state.rootOperationSp == -1 ? " + UNINIT + " : " +
                                operationStack.read(model.rootOperation, "state.operationStack[state.rootOperationSp]", operationFields.index);
                values.put(operationFields.sourceSectionRootIndex, enclosingRootIndex);

                if (operation == model.sourceSectionPrefixOperation) {
                    emitValidateSourceSection(b, operation.operationBeginArguments);

                    int i = 0;
                    for (OperationField field : operationFields.sourceSectionPrefixAttrs) {
                        values.put(field, operation.getOperationBeginArgumentName(i++));
                    }
                    values.put(operationFields.sourceSectionTag, operation.getOperationBeginArgumentName(i));
                }
                break;
        }
        return values;
    }

    private CodeExecutableElement createBeginOperation() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), operationStack.asType(), "beginOperation");
        ex.addParameter(new CodeVariableElement(type(int.class), "id"));
        CodeTreeBuilder b = ex.createBuilder();
        b.statement("return state.pushOperation(id)");
        return ex;
    }

    private CodeExecutableElement createEndOperation() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), operationStack.asType(), "endOperation");
        ex.addParameter(new CodeVariableElement(type(int.class), "id"));

        CodeTreeBuilder b = ex.createBuilder();
        b.statement("verifyOperation(id)");
        b.statement("return state.popOperation()");

        return ex;
    }

    private CodeExecutableElement createVerifyOperation() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), operationStack.asType(), "verifyOperation");
        ex.addParameter(new CodeVariableElement(type(int.class), "id"));

        CodeTreeBuilder b = ex.createBuilder();

        b.declaration(operationStack.asType(), "entry", "state.peekOperation()");
        b.startIf().string("entry == null").end().startBlock(); // {
        b.startThrow().startCall("state.failState");
        b.doubleQuote("Unexpected operation end - there are no operations on the stack. Did you forget a beginRoot()?");
        b.end(2);
        b.end(); // }

        b.startElseIf().string("entry.operation != id").end().startBlock(); // {
        b.startThrow().startCall("state.failState");
        b.doubleQuote("Unexpected operation end, expected end%s, but got end%s.");
        b.startStaticCall(parent.operationsElement.asType(), "getName").string("entry.operation").end();
        b.startStaticCall(parent.operationsElement.asType(), "getName").string("id").end();
        b.end(2); // throw, call
        b.end(); // }

        b.statement("return entry ");

        return ex;
    }

    private CodeExecutableElement createEnd(OperationModel operation) {
        if (operation.kind == OperationKind.ROOT) {
            // endRoot is handled specially.
            return createEndRoot(operation);
        }

        Modifier visibility = operation.isPrivate ? PRIVATE : PUBLIC;
        TypeMirror returnType = operation.kind == OperationKind.BIND_STACKVALUE ? types.StackValue : type(void.class);
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(visibility), returnType, "end" + operation.builderName);

        if (operation.kind == OperationKind.TAG) {
            ex.setVarArgs(true);
            ex.addParameter(new CodeVariableElement(arrayOf(context.getDeclaredType(Class.class)), "newTags"));
        } else {
            for (OperationArgument arg : operation.operationEndArguments) {
                ex.addParameter(arg.toVariableElement());
            }
        }

        addEndOperationDoc(operation, ex);
        CodeTreeBuilder b = ex.createBuilder();

        /*
         * Step 1 (Validation): Check that the operation is well-formed, that arguments are appropriate, etc.
         * Return early if the operation is not enabled by the current parse config.
         */
        if (operation.kind == OperationKind.TAG) {
            b.startIf().string("newTags.length == 0").end().startBlock();
            b.startThrow().startCall("state.failArgument").doubleQuote("The tags parameter for endTag must not be empty. Please specify at least one tag.").end().end();
            b.end();
            b.startIf().string("this.tags == 0").end().startBlock();
            b.returnStatement();
            b.end();
            b.startDeclaration(type(int.class), "encodedTags").startStaticCall(parent.configEncoder.asType(), "encodeTags").string("newTags").end().end();
            b.startIf().string("(encodedTags & this.tags) == 0").end().startBlock();
            b.returnStatement();
            b.end();
        } else if (operation.isSourceOnly()) {
            b.startIf().string("!parseSources").end().startBlock();
            b.returnStatement();
            b.end();
        }

        if (model.enableSerialization && !operation.isInternal) {
            b.startIf().string("serialization != null").end().startBlock();
            createSerializeEnd(operation, b);
            if (operation.kind == OperationKind.BIND_STACKVALUE) {
                b.startReturn().startNew(serializationStackValue.asType());
                b.string("serialization.depth");
                b.string("serialization.stackValueCount++");
                b.end(2);
            } else {
                b.statement("return");
            }
            b.end();
        }

        if (operation.hasConstantOperands()) {
            int index = 0;
            for (ConstantOperandModel operand : operation.constantOperands.after()) {
                buildConstantOperandValidation(b, operand.type(), operation.getOperationEndArgumentName(index++));
            }
        }

        Map<ConstantOperandModel, String> constantOperandValues = emitConstantOperands(b, operation);

        if (operation.kind == OperationKind.CUSTOM_INSTRUMENTATION) {
            b.startIf().string(parent.configEncoder.checkInstrumentationDisabled("instrumentations", operation)).end().startBlock();
            b.returnStatement();
            b.end();
        }

        if (operation.kind == OperationKind.SOURCE || operation.kind == OperationKind.FINALLY_HANDLER) {
            // These operations don't require any validation/completion code. Return early.
            b.startStatement().startCall("endOperation");
            b.tree(parent.createOperationConstant(operation));
            b.end(2);
            return ex;
        }
        // Keep the entry on the stack. It should be popped later.
        b.startDeclaration(operationStack.asType(), "operation").startCall("verifyOperation");
        b.tree(parent.createOperationConstant(operation));
        b.end(2);

        if (operation.kind == OperationKind.CUSTOM_SHORT_CIRCUIT) {
            // Short-circuiting operations should have at least one child.
            b.startIf().string("operation.childCount == 0").end().startBlock();
            b.startThrow().startCall("state.failState").string("\"Operation " + operation.name + " expected at least " + childString(1) +
                            ", but \" + operation.childCount + \" provided. This is probably a bug in the parser.\"").end().end();
            b.end();
        } else if (operation.isVariadic && operation.numDynamicOperands() > 1) {
            // The variadic child is included in numChildren, so the operation requires
            // numChildren - 1 children at minimum.
            b.startIf().string("operation.childCount < " + (operation.numDynamicOperands() - 1)).end().startBlock();
            b.startThrow().startCall("state.failState").string("\"Operation " + operation.name + " expected at least " + childString(operation.numDynamicOperands() - 1) +
                            ", but \" + operation.childCount + \" provided. This is probably a bug in the parser.\"").end().end();
            b.end();
        } else if (!operation.isVariadic) {
            b.startIf().string("operation.childCount != " + operation.numDynamicOperands()).end().startBlock();
            b.startThrow().startCall("state.failState").string("\"Operation " + operation.name + " expected exactly " + childString(operation.numDynamicOperands()) +
                            ", but \" + operation.childCount + \" provided. This is probably a bug in the parser.\"").end().end();
            b.end();
        }

        /*
         * Step 2 (Completion): Emit code to complete the operation, emitting instructions, patching table entries, etc.
         */
        String operationBci = "-1";
        switch (operation.kind) {
            case TAG:
                emitCompleteEndTag(b, operation);
                // Completion and cleanup are interleaved by emitCompleteEndTag. No more work to do.
                return ex;
            case CUSTOM_SHORT_CIRCUIT:
                InstructionModel shortCircuitInstruction = operation.instruction();
                if (shortCircuitInstruction.shortCircuitModel.returnConvertedBoolean()) {
                    /*
                     * All operands except the last are automatically converted when testing the
                     * short circuit condition. For the last operand we need to insert a conversion.
                     */
                    buildEmitBooleanConverterInstruction(b, shortCircuitInstruction, "booleanConverterBci");
                    operationBci = "booleanConverterBci";
                }
                // Go through the work list and fill in the branch target for each branch.

                b.declaration(type(int[].class), "branchFixupBcis", operationStack.read(operation, operationFields.branchFixupBcis));
                b.declaration(type(int.class), "numBranchFixupBcis", operationStack.read(operation, operationFields.numBranchFixupBcis));
                b.declaration(type(int.class), "endBci", requestLeaderBci("short-circuit merge point"));
                b.startFor().string("int i = 0; i < numBranchFixupBcis; i++").end().startBlock();
                b.statement(BytecodeRootNodeElement.writeInt("state.bc", "branchFixupBcis[i]", "endBci"));
                b.end();

                break;
            case SOURCE_SECTION:
                if (operation == parent.model.sourceSectionSuffixOperation) {
                    emitValidateSourceSection(b, operation.operationEndArguments);

                    b.startStatement().startCall("state.doPatchSourceInfo");
                    b.string("this.builtNodes");
                    b.string(operationStack.read(operation, operationFields.sourceSectionSuffixNodeId));
                    b.string(operationStack.read(operation, operationFields.sourceSectionSuffixPatchIndex));
                    for (int i = 0; i < operation.operationEndArguments.length; i++) {
                        b.string(operation.getOperationEndArgumentName(i));
                    }
                    b.string(operationStack.read(operation, operationFields.sourceSectionRootIndex));
                    b.string("operation.sequenceNumber");
                    b.end(2);

                    b.startStatement().startCall("state.doEmitSourceInfo");
                    b.string(operationStack.read(operation, operationFields.sourceIndex));
                    b.string(operationStack.read(operation, operationFields.startBci));
                    b.string("state.bci");
                    for (int i = 0; i < operation.operationEndArguments.length; i++) {
                        b.string(operation.getOperationEndArgumentName(i));
                    }
                    b.string(operationStack.read(operation, operationFields.sourceSectionRootIndex));
                    b.string("operation.sequenceNumber");
                    b.end(2);
                } else {
                    emitPrefixSourceInfo(b, "operation", operationStack.read(operation, operationFields.startBci), "state.bci");
                }
                break;
            case CONDITIONAL:
                b.startDeclaration(type(boolean.class), "reachable");
                b.string(operationStack.read(operation, operationFields.thenReachable), " || ", operationStack.read(operation, operationFields.elseReachable));
                b.end();
                b.statement("state.reachable = reachable");
                if (model.usesBoxingElimination()) {
                    buildEmitInstruction(b, "operationBci", operation.instruction(), emitMergeConditionalArguments(operation.instruction()));
                    operationBci = "operationBci";
                }
                break;
            case TRY_FINALLY:
                emitFinallyHandlersAfterTry(b, operation);
                emitPatchBranchFixupBci(b, operation, operationFields.endBranchFixupBci, "finally handler branch target");
                break;
            case RETURN:
                String bci = "-1";
                if (model.usesBoxingElimination()) {
                    bci = operationStack.read(operation, operationFields.childBci);
                }
                emitBeforeEmitReturn(b, bci, operation, null);
                buildEmitOperationInstruction(b, operation, operation.instruction(), constantOperandValues, null);
                break;
            case CUSTOM_RETURN:
                int resultOperandIndex = operation.customModel.getResultOperandIndex();
                String resultChildBci = "-1";
                String beforeEmitReturnBci = null;
                if (needsChildBciOperationField(operation, operation.instruction().signature.dynamicOperands().get(resultOperandIndex))) {
                    // We track the result child BCI in the operation stack. Load it for beforeEmitReturn.
                    b.declaration(type(int.class), "resultChildBci",
                                    operationStack.read(operation, operationFields.getChildBci(resultOperandIndex, false)));
                    resultChildBci = "resultChildBci";
                    if (operation.instruction().findChildBciImmediate(resultOperandIndex) != null) {
                        /*
                         * beforeEmitReturn can emit instructions that intercept the return result and
                         * replace its child BCI. If this custom return instruction encodes the result
                         * operand's child BCI as an immediate, use beforeEmitReturn's result for the
                         * immediate instead of the child BCI remembered on the operation stack.
                         */
                        beforeEmitReturnBci = resultChildBci;
                    }
                }
                emitBeforeEmitReturn(b, resultChildBci, operation, beforeEmitReturnBci);
                buildEmitOperationInstruction(b, operation, operation.instruction(), constantOperandValues, beforeEmitReturnBci);
                break;
            case BLOCK:
                b.declaration(type(int.class), "numStackValues", operationStack.read(operation, operationFields.numStackValues));
                b.startIf().string("!operation.validateDeclaredLabels()").end().startBlock();
                b.startThrow().startCall("state.failState");
                b.string("\"Operation Block ended without emitting one or more declared labels.\"");
                b.end(2); // throw, call
                b.end();

                b.declaration(type(int.class), "cleanupCount", "numStackValues");
                b.startIf().string(operationStack.read(operation, operationFields.producedValue), " && state.currentStackHeight == ",
                                operationStack.read(operation, operationFields.startStackHeight), " + numStackValues").end().startBlock();
                b.lineComment("Special case: the block result is the last bound stack value.");
                b.statement("cleanupCount--");
                b.end();

                b.startIf().string("cleanupCount > 0").end().startBlock();
                b.startIf().string(operationStack.read(operation, operationFields.producedValue)).end().startBlock();
                if (model.usesBoxingElimination()) {
                    // store.stackvalue expects object. prevent return-type BE of the producing instruction.
                    b.tree(operationStack.write(operation, operationFields.childBci, UNINIT));
                }
                buildEmitInstruction(b, null, model.storeStackValueInstruction, BytecodeRootNodeElement.safeCastShort("cleanupCount"));
                b.statement("cleanupCount--");
                b.end();
                b.startFor().string("int i = 0; i < cleanupCount; i++").end().startBlock();
                buildEmitInstruction(b, null, model.popInstruction, emitPopArguments("-1"));
                b.end();
                b.end();

                if (model.enableBlockScoping) {
                    // local table entries are emitted at the end of the block.
                    emitEndBlockScope(b, operation);
                }

                break;
            case BIND_STACKVALUE:
                b.startDeclaration(operationStack.asType(), "stackValueOwner");
                b.string("state.operationStack[");
                b.string(operationStack.read(operation, operationFields.declaringOperationSp));
                b.string("]");
                b.end();
                b.startAssert().string("stackValueOwner.sequenceNumber == ", operationStack.read(operation, operationFields.declaringOp)).end();

                b.startDeclaration(types.StackValue, "result").startNew(stackValueImpl.asType());
                b.string(operationStack.read(model.rootOperation, "state.operationStack[state.rootOperationSp]", operationFields.index));
                b.string(operationStack.read(operation, operationFields.declaringOp));
                b.string(operationStack.read(operation, operationFields.declaringOperationSp));
                b.string("state.currentStackHeight - 1");
                b.end().end();

                b.startIf().string("stackValueOwner.operation == ").tree(parent.createOperationConstant(model.blockOperation)).end().startBlock();
                b.tree(operationStack.write(model.blockOperation, "stackValueOwner", operationFields.numStackValues,
                                operationStack.read(model.blockOperation, "stackValueOwner", operationFields.numStackValues) + " + 1"));
                b.end();
                break;
            case YIELD, CUSTOM_YIELD:
                if (model.enableTagInstrumentation) {
                    emitDoEmitTagYield(b, operation);
                }
                buildEmitOperationInstructionAndDeclareBci(b, "continuationBci", operation, operation.instruction(), constantOperandValues, null);
                operationBci = "continuationBci";

                if (model.enableTagInstrumentation) {
                    b.declaration(type(int.class), "tagResumeBci", "doEmitTagResume()");
                }
                break;
            default:
                if (model.epilogReturn != null && operation == model.epilogReturn.operation) {
                    InstructionModel epilogInstruction = model.epilogReturn.operation.instructions.stream() //
                                    .filter(i -> {
                                        FixedImmediateValue offset = getFixedResultStackOffset(i);
                                        if (offset == null) {
                                            throw new AssertionError("Missing return epilog result stack offset: " + i);
                                        }
                                        return offset.value().equals(1);
                                    }) //
                                    .findFirst() //
                                    .orElseThrow(() -> new AssertionError("no epilog return with stack offset 1"));
                    buildEmitOperationInstruction(b, model.epilogReturn.operation, epilogInstruction, constantOperandValues, null);
                } else if (operation.hasInstruction()) {
                    buildEmitOperationInstructionAndDeclareBci(b, "operationBci", operation, operation.instruction(), constantOperandValues, null);
                    operationBci = "operationBci";
                }
                break;
        }

        /*
         * Step 3 (Cleanup): pop the completed operation from the stack and update metadata of the parent operation.
         */
        b.statement("state.popOperation()");
        switch (operation.kind) {
            case IF_THEN_ELSE:
                b.statement("markReachable(", operationStack.read(operation, operationFields.thenReachable), " || ", operationStack.read(operation, operationFields.elseReachable),
                                ")");
                break;
            case IF_THEN:
            case WHILE:
                b.lineComment("Control flow merged. Set state.reachable to the enclosing operation's reachability.");
                b.statement("state.reachable = resolveReachable()");
                break;
            case CONDITIONAL:
                // reachable is declared in step 2
                b.statement("markReachable(reachable)");
                break;
            case TRY_CATCH:
            case TRY_CATCH_OTHERWISE:
                b.statement("markReachable(", operationStack.read(operation, operationFields.tryReachable), " || ", operationStack.read(operation, operationFields.catchReachable),
                                ")");
                break;
            case TRY_FINALLY:
                b.statement("markReachable(", operationStack.read(operation, operationFields.tryReachable), ")");
                break;
            case RETURN:
            case CUSTOM_RETURN:
                b.statement("markReachable(false)");
                break;
            default:
                break;
        }

        if (operation.isSourceOnly()) {
            // Source operations are metadata-only and do not produce a child for their parent.
        } else if (operation.forwardsChildResult) {
            // Forward the operation's child result to its parent.
            String bci = null;
            if (model.usesBoxingElimination()) {
                bci = operationStack.read(operation, operationFields.childBci);
            }
            emitCallAfterChild(b, operation, operationStack.read(operation, operationFields.producedValue), bci);
        } else if (operation.kind == OperationKind.BIND_STACKVALUE) {
            emitCallAfterChild(b, operation, "true", "-1");
            b.startReturn().string("result").end();
        } else if (operation.kind == OperationKind.CUSTOM_SHORT_CIRCUIT) {
            b.declaration(type(int.class), "nextBci");
            b.startIf().string("operation.childCount <= 1").end().startBlock();
            b.lineComment("Single child -> boxing elimination possible");
            b.startStatement().string("nextBci = ");
            ShortCircuitInstructionModel shortCircuitModel = operation.instruction().shortCircuitModel;
            if (shortCircuitModel.returnConvertedBoolean()) {
                // We emit a boolean converter instruction above. Use its bci.
                b.string(operationBci);
            } else {
                // The child bci points to the instruction producing this last value.
                String childBci = "-1";
                if (model.usesBoxingElimination()) {
                    childBci = operationStack.read(operation, operationFields.childBci);
                }
                b.string(childBci);
            }
            b.end();  // statement
            b.end(); // if block

            b.startElseBlock();
            // BE not supported for short-circuit ops with multiple children.
            b.statement("nextBci = -1");
            b.end();

            emitCallAfterChild(b, operation, "true", "nextBci");
        } else if (model.enableTagInstrumentation && (operation.kind == OperationKind.YIELD || operation.kind == OperationKind.CUSTOM_YIELD)) {
            // We don't BE yields/tag.resume.
            emitCallAfterChild(b, operation, "true", "-1");
        } else {
            emitCallAfterChild(b, operation, String.valueOf(!operation.isVoid), operationBci);
        }

        if (operation.isCustom() && !operation.customModel.implicitTags.isEmpty()) {
            VariableElement tagConstants = lookupTagConstant(operation.customModel.implicitTags);
            if (tagConstants != null) {
                buildEnd(b, model.tagOperation, tagConstants.getSimpleName().toString());
            }
        }

        return ex;
    }

    private void emitCompleteEndTag(CodeTreeBuilder b, OperationModel operation) {
        b.declaration(parent.tagNode.asType(), "tagNode", operationStack.read(operation, operationFields.node));

        b.startIf().string("(encodedTags & this.tags) != tagNode.tags").end().startBlock();
        BytecodeRootNodeElement.emitThrowIllegalArgumentException(b, "The tags provided to endTag do not match the tags provided to the corresponding beginTag call.");
        b.end();

        b.lineComment("If this tag operation is nested in another, add it to the outer tag tree. Otherwise, it becomes a tag root.");
        b.declaration(operationStack.asType(), "outerTag", "findOuterTag(state.operationSp - 2)");

        // Otherwise, this tag is the root of a tag tree.
        b.startIf().string("outerTag == null").end().startBlock();
        b.startIf().string("state.tagRoots == null").end().startBlock();
        b.statement("state.tagRoots = new ArrayList<>(3)");
        b.end();
        b.statement("state.tagRoots.add(tagNode)");
        b.end().startElseBlock(); // if !outerTagFound

        b.startIf().string(operationStack.read(model.tagOperation, "outerTag", operationFields.tagChildren), " == null").end().startBlock();
        b.tree(operationStack.write(model.tagOperation, "outerTag", operationFields.tagChildren, "new ArrayList<>(3)"));
        b.end();
        b.statement(operationStack.read(model.tagOperation, "outerTag", operationFields.tagChildren), ".add(tagNode)");

        b.end();

        b.declaration(arrayOf(parent.tagNode.asType()), "children");
        b.declaration(generic(type(List.class), parent.tagNode.asType()), "operationChildren", operationStack.read(operation, operationFields.tagChildren));

        // Set the children array and adopt children.
        b.startIf().string("operationChildren == null").end().startBlock();
        b.statement("children = TagNode.EMPTY_ARRAY");
        b.end().startElseBlock();
        b.statement("children = new TagNode[operationChildren.size()]");
        b.startFor().string("int i = 0; i < children.length; i++").end().startBlock();
        b.statement("children[i] = tagNode.insert(operationChildren.get(i))");
        b.end();
        b.end();

        b.statement("tagNode.children = children");
        b.statement("tagNode.returnBci = state.bci");

        b.startIf().string(operationStack.read(operation, operationFields.producedValue)).end().startBlock();
        String tagLeaveChildBci = model.tagLeaveValueInstruction.getImmediate(ImmediateKind.RELATIVE_BYTECODE_INDEX) == null ? null : operationStack.read(operation, operationFields.childBci);
        String[] args = buildTagLeaveArguments(model.tagLeaveValueInstruction, tagLeaveChildBci, "(short) 1");
        b.declaration(type(int.class), "operationBci");

        b.startIf().string(operationStack.read(operation, operationFields.operationReachable)).end().startBlock();
        /*
         * The tag leave is always reachable, because probes may decide to return at any
         * point and we need a point where we can continue.
         */
        b.statement("markReachable(true)");
        buildEmitInstructionWithStackEffect(b, "operationBci", false, model.tagLeaveValueInstruction, String.valueOf(model.tagLeaveValueInstruction.getStackEffect()), args);
        b.statement(doCreateExceptionHandler(operationStack.read(operation, operationFields.handlerStartBci), "state.bci", "HANDLER_TAG_EXCEPTIONAL",
                        operationStack.read(operation, operationFields.nodeId),
                        operationStack.read(operation, operationFields.startStackHeight)));
        b.end().startElseBlock();
        buildEmitInstructionWithStackEffect(b, "operationBci", false, model.tagLeaveValueInstruction, String.valueOf(model.tagLeaveValueInstruction.getStackEffect()), args);
        b.end();

        b.statement("state.popOperation()");
        emitCallAfterChild(b, operation, "true", "operationBci");

        b.end().startElseBlock();

        b.startIf().string(operationStack.read(operation, operationFields.operationReachable)).end().startBlock();
        /*
         * The tag leave is always reachable, because probes may decide to return at any
         * point and we need a point where we can continue.
         */
        b.statement("markReachable(true)");
        buildEmitInstruction(b, null, model.tagLeaveVoidInstruction, operationStack.read(operation, operationFields.nodeId));
        b.statement(doCreateExceptionHandler(operationStack.read(operation, operationFields.handlerStartBci), "state.bci", "HANDLER_TAG_EXCEPTIONAL",
                        operationStack.read(operation, operationFields.nodeId),
                        operationStack.read(operation, operationFields.startStackHeight)));
        b.end().startElseBlock();
        buildEmitInstruction(b, null, model.tagLeaveVoidInstruction, operationStack.read(operation, operationFields.nodeId));
        b.end();

        b.statement("state.popOperation()");
        emitCallAfterChild(b, operation, "false", "-1");

        b.end();
    }

    private static String childString(int numChildren) {
        return numChildren + ((numChildren == 1) ? " child" : " children");
    }

    private static CodeTree doCreateExceptionHandler(String startBci, String endBci, String handlerKind, String handlerBci, String handlerSp) {
        CodeTreeBuilder b = CodeTreeBuilder.createBuilder();
        b.startCall("state.doCreateExceptionHandler");
        b.string(startBci);
        b.string(endBci);
        b.string(handlerKind);
        b.string(handlerBci);
        b.string(handlerSp);
        b.end();
        return b.build();
    }

    private CodeExecutableElement createFindOuterTag() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), operationStack.asType(), "findOuterTag");
        ex.addParameter(new CodeVariableElement(type(int.class), "topOperationSp"));
        CodeTreeBuilder b = ex.createBuilder();
        buildOperationStackWalk(b, "topOperationSp", "state.rootOperationSp", () -> {
            b.startIf().string("operation.operation == ").tree(parent.createOperationConstant(model.tagOperation)).end().startBlock();
            b.statement("return operation");
            b.end(); // if tag operation
        }, "state");

        b.statement("return null");

        return ex;
    }

    private CodeExecutableElement createValidateSourceSection() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "validateSourceSection");
        for (OperationArgument arg : model.sourceSectionPrefixOperation.operationBeginArguments) {
            ex.addParameter(arg.toVariableElement());
        }
        VariableElement tag = ex.getParameters().getLast();
        if (!tag.getSimpleName().contentEquals("tag")) {
            throw new AssertionError();
        }
        List<VariableElement> attrs = ex.getParameters().subList(0, ex.getParameters().size() - 1);

        CodeTreeBuilder b = ex.createBuilder();
        b.startSwitch().variable(tag).end().startBlock();

        for (SourceSectionKind kind : SourceSectionKind.values()) {
            b.startCase().variable(builderSourceInfoTable.tags.get(kind)).end().startCaseBlock();

            if (kind.attributes.length != 0) {
                // All -1's is treated as unavailable.
                b.startIf();
                for (int i = 0; i < kind.attributes.length; i++) {
                    if (i != 0) {
                        b.string(" && ");
                    }
                    b.variable(attrs.get(i)).string(" == ", UNINIT);
                }
                b.end().startBlock();
                b.lineComment("unavailable section");
                b.end();
            }
            switch (kind) {
                case UNAVAILABLE -> {
                    b.statement("break");
                }
                case LINE -> {
                    VariableElement line = attrs.get(0);
                    emitCheckSourceSectionAttr(b, line, "line", () -> b.variable(line).string(" <= 0"));
                    b.statement("break");
                }
                case INDEX_LENGTH -> {
                    VariableElement index = attrs.get(0);
                    VariableElement length = attrs.get(1);
                    emitCheckSourceSectionAttr(b, index, "charIndex", () -> b.variable(index).string(" < 0"));
                    emitCheckSourceSectionAttr(b, length, "length", () -> b.variable(length).string(" < 0"));
                    b.statement("break");
                }
                case LINE_COL_LENGTH -> {
                    VariableElement startLine = attrs.get(0);
                    VariableElement startCol = attrs.get(1);
                    VariableElement length = attrs.get(2);
                    emitCheckSourceSectionAttr(b, startLine, "startLine", () -> b.variable(startLine).string(" <= 0"));
                    emitCheckSourceSectionAttr(b, startCol, "startColumn", () -> b.variable(startCol).string(" <= 0"));
                    emitCheckSourceSectionAttr(b, length, "length", () -> b.variable(length).string(" < 0"));
                    b.statement("break");
                }

                case LINE_COL_LINE_COL -> {
                    VariableElement startLine = attrs.get(0);
                    VariableElement startCol = attrs.get(1);
                    VariableElement endLine = attrs.get(2);
                    VariableElement endCol = attrs.get(3);
                    emitCheckSourceSectionAttr(b, startLine, "startLine", () -> b.variable(startLine).string(" <= 0"));
                    emitCheckSourceSectionAttr(b, startCol, "startColumn", () -> b.variable(startCol).string(" <= 0 && ").variable(startCol).string(" != -1"));
                    emitCheckSourceSectionAttr(b, endLine, "endLine", () -> b.variable(endLine).string(" <= 0"));
                    emitCheckSourceSectionAttr(b, endCol, "endColumn", () -> b.variable(endCol).string(" <= 0 && ").variable(endCol).string(" != -1"));
                    b.statement("break");
                }
            }
            b.end();
        }

        b.caseDefault().startCaseBlock();
        b.startThrow().startNew(type(AssertionError.class)).startGroup().doubleQuote("Unexpected tag ").string(" + ").variable(tag).end(3);
        b.end();

        b.end();

        return ex;
    }

    private void emitCheckSourceSectionAttr(CodeTreeBuilder b, VariableElement attr, String attrName, Runnable conditionGenerator) {
        b.startElseIf();
        conditionGenerator.run();
        b.end().startBlock();
        b.startThrow().startNew(type(IllegalArgumentException.class));
        b.startGroup().doubleQuote("Invalid " + attrName + " provided: ").string(" + ").variable(attr).end();
        b.end(2);
        b.end();
    }

    private void emitValidateSourceSection(CodeTreeBuilder b, OperationArgument[] operationArguments) {
        if (operationArguments.length != 1 + operationFields.sourceSectionPrefixAttrs.length) {
            throw new AssertionError();
        }
        b.startStatement().startCall("validateSourceSection");
        for (OperationArgument operationArgument : operationArguments) {
            b.variable(operationArgument.toVariableElement());
        }
        b.end(2);
    }

    private void emitCallAfterChild(CodeTreeBuilder b, OperationModel op, String producedValue, String childBci) {
        b.startStatement().startCall("afterChild");
        b.string("state.operationSp");
        b.tree(parent.createOperationConstant(op));
        b.string(producedValue);
        if (model.usesBoxingElimination()) {
            b.string(childBci);
        }
        b.end(2);
    }

    /**
     * Returns an expression computing the current bci and marking it as a leader bci (if rewriting
     * is enabled).
     * <p>
     * This helper should be used when the current bci is a basic block boundary.
     */
    private String requestLeaderBci(String reason) {
        return requestLeaderBci("state", reason);
    }

    private String requestLeaderBci(String receiver, String reason) {
        Objects.requireNonNull(reason);
        String result;
        if (model.enableInstructionRewriting) {
            result = CodeTreeBuilder.createBuilder().startCall(receiver, rootStackElement.requestLeaderBci).end().build().toString();
        } else if (receiver == null) {
            result = "bci";
        } else {
            result = receiver + ".bci";
        }
        result += " /* " + reason + " */";
        return result;
    }

    /**
     * Emits a statement requesting a leader bci. Unlike {@link #requestLeaderBci(String)} this
     * helper is for statements where the leader bci is not accessed, but must be requested for
     * correctness reasons (e.g., on block entry/exit).
     */
    private void emitRequestLeaderBci(CodeTreeBuilder b, String reason) {
        emitRequestLeaderBci(b, "state", reason);
    }

    private void emitRequestLeaderBci(CodeTreeBuilder b, String receiver, String reason) {
        if (model.enableInstructionRewriting) {
            b.startStatement();
            b.startCall(receiver, rootStackElement.requestLeaderBci).end();
            b.string(" ").startComment().string(" ", reason, " ").end();
            b.end();
        }
    }

    private void createSerializeEnd(OperationModel operation, CodeTreeBuilder b) {
        serializationWrapException(b, () -> {
            CodeTreeBuilder afterCode = CodeTreeBuilder.createBuilder();
            for (OperationArgument argument : operation.operationEndArguments) {
                buildSerializeOperationArgument(b, afterCode, argument);
            }
            serializationElements.writeShort(b, serializationElements.codeEnd[operation.id]);
            b.tree(afterCode.build());
        });
    }

    private void emitEndBlockScope(CodeTreeBuilder b, OperationModel operation) {
        b.startIf().string(operationStack.read(operation, operationFields.numLocals), " > 0").end().startBlock();

        b.statement("state.maxLocals = Math.max(state.maxLocals, ", operationStack.read(operation, operationFields.frameOffset), " + ",
                        operationStack.read(operation, operationFields.numLocals), ")");
        String localTableIndices = operationStack.read(operation, operationFields.locals);
        if (model.enableInstructionRewriting || operation.kind == OperationKind.BLOCK) {
            b.declaration(arrayOf(type(int.class)), "localTableIndices", localTableIndices);
            localTableIndices = "localTableIndices";
        }
        b.startFor().string("int index = 0; index < ", operationStack.read(operation, operationFields.numLocals), "; index++").end().startBlock();

        b.statement("state.locals[", localTableIndices, "[index] + LOCALS_OFFSET_END_BCI] = state.bci");
        if (model.enableInstructionRewriting) {
            b.statement("state.minLocalsTableFixupIndex = Math.min(state.minLocalsTableFixupIndex, ", localTableIndices, "[index])");
        }
        if (operation.kind == OperationKind.BLOCK) {
            buildEmitInstruction(b, null, model.clearLocalInstruction,
                            BytecodeRootNodeElement.safeCastUnsignedShort("state.locals[" + localTableIndices + "[index] + LOCALS_OFFSET_FRAME_INDEX]"));
        }
        b.end(); // for
        b.end(); // block
        b.tree(operationStack.write(operation, operationFields.valid, "false"));
    }

    private CodeExecutableElement createCheckReparsedConstantsLength() {
        CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE, STATIC), type(boolean.class), "checkReparsedConstantsLength");
        method.addParameter(new CodeVariableElement(type(int.class), "oldLength"));
        method.addParameter(new CodeVariableElement(type(int.class), "newLength"));
        CodeTreeBuilder b = method.createBuilder();
        b.startIf().string("oldLength != newLength").end().startBlock();
        b.startThrow().startNew(type(AssertionError.class)).startGroup();
        b.doubleQuote("Constant pool size changed from ").string(" + oldLength + ");
        b.doubleQuote(" to ").string(" + newLength + ");
        String message = " after reparsing. This can happen if the builder is not idempotent.";
        if (model.enableSerialization) {
            message += " It can also happen if deserialization returns equal values for constants that were previously distinct. " +
                            "Enable -ea -Dtruffle.DetailedAssertions=true to identify which constants became equal when loading serialized bytecode, before a later reparse fails.";
        }
        b.doubleQuote(message).end(3);
        b.end();
        b.statement("return true");
        return method;
    }

    private CodeExecutableElement createEndRoot(OperationModel rootOperation) {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), model.templateType.asType(), "endRoot");
        String javadoc = """
                        Finishes generating bytecode for the current root node.
                        <p>
                        """;

        javadoc += getOperationSignatureJavadoc(rootOperation) + "\n\n";
        if (model.prolog != null) {
            for (OperationArgument operationArgument : model.prolog.operation.operationEndArguments) {
                ex.addParameter(operationArgument.toVariableElement());
                javadoc += operationArgument.toJavadocParam() + "\n";
            }
        }

        javadoc += "@returns the root node with generated bytecode.\n";
        BytecodeRootNodeElement.addJavadoc(ex, javadoc);

        CodeTreeBuilder b = ex.getBuilder();

        if (model.enableSerialization) {
            b.startIf().string("serialization != null").end().startBlock();
            serializationWrapException(b, () -> {
                serializationElements.writeShort(b, serializationElements.codeEnd[rootOperation.id]);
                b.startDeclaration(serializationRootNode.asType(), "result");
                b.string("serialization.", serializationElements.rootStack.getSimpleName().toString(), ".pop()");
                b.end();
                serializationElements.writeInt(b, CodeTreeBuilder.singleString("result.contextDepth"));
                serializationElements.writeInt(b, CodeTreeBuilder.singleString("result.rootIndex"));
                b.statement("return result");
            });
            b.end();
        }

        emitCastOperationData(b, model.blockOperation, "state.operationSp - 1", "blockOperation");
        b.startIf().string("!", operationStack.read(model.blockOperation, "blockOperation", operationFields.producedValue)).end().startBlock();
        buildEmit(b, model.loadNullOperation);
        b.end();
        buildEnd(b, model.blockOperation);
        emitCastOperationData(b, model.rootOperation, "state.rootOperationSp");

        b.startIf().string("!state.operationStack[state.rootOperationSp].validateDeclaredLabels()").end().startBlock();
        b.startThrow().startCall("state.failState");
        b.string("\"Operation Root ended without emitting one or more declared labels.\"");
        b.end(2); // throw, call
        b.end();

        if (needsGranularRootOperations()) {
            if (model.prolog != null) {
                // Patch the end constants.
                OperationModel prologOperation = model.prolog.operation;
                List<ConstantOperandModel> after = prologOperation.constantOperands.after();
                if (prologOperation.operationEndArguments.length != after.size()) {
                    throw new AssertionError("The prolog operation has %d arguments, but there are %d constant operands specified at the end.".formatted(
                                    prologOperation.operationEndArguments.length, after.size()));
                }
                for (OperationArgument operationArgument : prologOperation.operationEndArguments) {
                    buildConstantOperandValidation(b, operationArgument.builderType(), operationArgument.name());
                }
                for (int i = 0; i < prologOperation.operationEndArguments.length; i++) {
                    String constantOperandValue = emitConstantOperand(b, prologOperation.operationEndArguments[i]);
                    InstructionImmediate immediate = prologOperation.instruction().constantOperandImmediates.get(after.get(i));
                    b.statement(BytecodeRootNodeElement.writeImmediate("state.bc", operationStack.read(rootOperation, operationFields.prologBci), constantOperandValue, immediate.encoding()));
                }
            }

            if (model.enableRootBodyTagging) {
                buildEnd(b, model.tagOperation, lookupTagConstant(types.StandardTags_RootBodyTag).getSimpleName().toString());
            }

            if (model.epilogReturn != null) {
                buildEnd(b, model.epilogReturn.operation);
            }

            if (model.epilogExceptional != null) {
                b.lineComment("Emit epilog special exception handler");
                b.statement(doCreateExceptionHandler("0", "state.bci", "HANDLER_EPILOG_EXCEPTIONAL", "-1", "-1"));
            }

            if (model.enableRootTagging) {
                buildEnd(b, model.tagOperation, lookupTagConstant(types.StandardTags_RootTag).getSimpleName().toString());
            }
        } else {
            VariableElement tagConstants = getAllRootTagConstants();
            if (tagConstants != null) {
                buildEnd(b, model.tagOperation, tagConstants.getSimpleName().toString());
            }
        }

        buildEmitOperationInstruction(b, model.returnOperation, model.returnOperation.instruction(), null, null);

        b.startStatement().startCall("endOperation");
        b.tree(parent.createOperationConstant(rootOperation));
        b.end(2);

        if (model.enableBlockScoping) {
            emitEndBlockScope(b, rootOperation);
        }

        for (VariableElement e : ElementFilter.fieldsIn(parent.abstractBytecodeNode.getEnclosedElements())) {
            b.defaultDeclaration(e.asType(), e.getSimpleName().toString() + "_");
        }
        b.startAssign("configEncoding_").tree(parent.configEncoder.encode("parseSources", "parseSourceContent", "instrumentations", "tags", "state.continuationsIndex != 0")).end();

        b.statement("doEmitRootSourceInfo(", operationStack.read(model.rootOperation, operationFields.index), ")");
        b.startIf().string("parseSources").end().startBlock();
        b.startAssign("sourceInfo_").startCall("finalizeSourceInfoTable").string("state.sourceInfo").string("state.sourceInfoIndex").end(2);
        b.statement("sources_ = sources");
        b.end();

        b.startIf().string("parseBytecodes").end().startBlock();

        b.startAssign("bytecodes_").startStaticCall(type(Arrays.class), "copyOf").string("state.bc").string("state.bci").end().end();
        b.startAssign("constants_").string("state.toConstants()").end();
        if (model.enableBlockScoping) {
            b.statement("state.finalizeExceptionHandlerLocalCounts()");
        }
        b.startAssign("handlers_");
        b.string("state.handlerTableSize == 0 ? " + BytecodeRootNodeElement.EMPTY_INT_ARRAY + " : ");
        b.startStaticCall(type(Arrays.class), "copyOf").string("state.handlerTable").string("state.handlerTableSize").end();
        b.end();
        b.startAssign("numNodes_").string("state.numNodes").end();
        b.startAssign("locals_");
        b.string("state.localsTableIndex == 0 ? " + BytecodeRootNodeElement.EMPTY_INT_ARRAY + " : ");
        b.startStaticCall(type(Arrays.class), "copyOf").string("state.locals").string("state.localsTableIndex").end();
        b.end();
        if (needsStableBciRemappings()) {
            b.startAssign("stableBciDeltas_");
            b.string("state.stableBciDeltasIndex == 0 ? null : ");
            b.startStaticCall(type(Arrays.class), "copyOf");
            b.string("state.stableBciDeltas");
            b.string("state.stableBciDeltasIndex");
            b.end().end();
        }
        b.end().startElseBlock();
        b.statement("state.toConstants()");
        b.end();

        if (model.enableTagInstrumentation) {
            b.startIf().string("tags != 0 && state.tagNodes != null").end().startBlock();
            b.startDeclaration(arrayOf(parent.tagNode.asType()), "tagNodes_").string("state.tagNodes.toArray(TagNode.EMPTY_ARRAY)").end();

            b.declaration(parent.tagNode.asType(), "tagTree_");

            b.startAssert().string("!state.tagRoots.isEmpty()").end();
            b.startIf().string("state.tagRoots.size() == 1").end().startBlock();
            b.startAssign("tagTree_").string("state.tagRoots.get(0)").end();
            b.end().startElseBlock();
            b.startAssign("tagTree_").startNew(parent.tagNode.asType());
            b.string("0").string("-1");
            b.end().end();
            b.statement("tagTree_.children = tagTree_.insert(state.tagRoots.toArray(TagNode.EMPTY_ARRAY))");
            b.end();

            b.startAssign("tagRoot_");
            b.startNew(parent.tagRootNode.asType());
            b.string("tagTree_");
            b.string("tagNodes_");
            b.end();
            b.end();

            b.end();
        }

        b.declaration(parent.asType(), "result", (CodeTree) null);

        if (model.hasYieldOperation()) {
            b.declaration(type(int[].class), "continuations", "state.continuations");
            b.declaration(type(int.class), "continuationsIndex", "state.continuationsIndex");
        }

        b.startIf().string("reparseReason != null").end().startBlock(); // {
        b.statement("result = builtNodes.get(", operationStack.read(model.rootOperation, operationFields.index), ")");

        CodeTree frameSizeTree = frameSize();

        b.startIf().string("parseBytecodes").end().startBlock();
        b.declaration(parent.abstractBytecodeNode.asType(), "oldBytecodeNode", "result.bytecode");
        b.statement("assert result.stackBase == " + stackBase());
        b.statement("assert result.nodes == this.nodes");
        b.startAssert();
        b.string("result.getFrameDescriptor().getNumberOfSlots() == ");
        b.tree(frameSizeTree);
        b.end();

        String oldConstantCount = "oldBytecodeNode.constants.length";
        String newConstantCount = "constants_.length";
        if (model.enableInstructionTracing) {
            b.declaration(type(int.class), "oldConstantOffset", "oldBytecodeNode.isInstructionTracingEnabled() ? 1 : 0");
            b.startDeclaration(type(int.class), "newConstantOffset");
            b.string(parent.configEncoder.checkInstructionTracingEnabled("this.instrumentations")).string(" ? 1 : 0");
            b.end(); // declaration
            oldConstantCount = "oldBytecodeNode.constants.length - oldConstantOffset";
            newConstantCount = "constants_.length - newConstantOffset";
        }
        b.startAssert().startCall("checkReparsedConstantsLength").string(oldConstantCount).string(newConstantCount).end(2);

        if (model.hasYieldOperation()) {
            /*
             * Copy ContinuationRootNodes into new constant array *before* we update the new
             * bytecode, otherwise a racy thread may read it as null
             */
            b.lineComment("Patch the existing continuation roots into the new constant pool.");
            b.startFor().string("int i = 0; i < continuationsIndex; i = i + CONTINUATION_LENGTH").end().startBlock();
            b.declaration(type(int.class), "constantPoolIndex", "continuations[i + CONTINUATION_OFFSET_CPI]");
            if (model.enableInstructionTracing) {
                b.lineComment("The constant pool layout can change when tracing is enabled. See INSTRUCTION_TRACER_CONSTANT_INDEX.");
                b.declaration(type(int.class), "oldConstantPoolIndex", "constantPoolIndex - newConstantOffset + oldConstantOffset");
                b.statement("continuations[i + CONTINUATION_OFFSET_OLD_CPI] = oldConstantPoolIndex");
                b.startDeclaration(parent.continuationRootNodeImpl.asType(), "continuationRootNode");
                b.cast(parent.continuationRootNodeImpl.asType()).string("oldBytecodeNode.constants[oldConstantPoolIndex]");
                b.end();
            } else {
                b.startDeclaration(parent.continuationRootNodeImpl.asType(), "continuationRootNode");
                b.cast(parent.continuationRootNodeImpl.asType()).string("oldBytecodeNode.constants[constantPoolIndex]");
                b.end();
            }

            b.startStatement().startCall("ACCESS.writeObject");
            b.string("constants_");
            b.string("constantPoolIndex");
            b.string("continuationRootNode");
            b.end(2);
            b.end();
        }

        b.end();

        if (model.hasYieldOperation()) {
            b.startDeclaration(parent.abstractBytecodeNode.asType(), "bytecodeNode");
        } else {
            b.startStatement();
        }
        b.startCall("result", "updateBytecode");
        for (VariableElement e : ElementFilter.fieldsIn(parent.abstractBytecodeNode.getEnclosedElements())) {
            b.string(e.getSimpleName().toString() + "_");
        }
        b.string("this.reparseReason");
        if (model.hasYieldOperation()) {
            b.string("continuations");
            b.string("continuationsIndex");
        }
        b.end();
        b.end();

        b.startAssert().string("result.buildIndex == ", operationStack.read(model.rootOperation, operationFields.index)).end();

        b.end().startElseBlock(); // } {

        parent.emitInitializeFrameDescriptorBuilder(b, "frameDescriptorBuilder", frameSizeTree);

        b.startAssign("result").startNew(parent.asType());
        b.string("language");
        b.string("frameDescriptorBuilder");
        b.string("nodes"); // BytecodeRootNodesImpl
        b.string(stackBase());
        b.tree(frameSizeTree);
        if (model.usesBoxingElimination()) {
            b.string("state.numLocals");
        }
        b.string(operationStack.read(model.rootOperation, operationFields.index));

        for (VariableElement e : ElementFilter.fieldsIn(parent.abstractBytecodeNode.getEnclosedElements())) {
            b.string(e.getSimpleName().toString() + "_");
        }
        b.end(2);

        if (model.hasYieldOperation()) {
            b.declaration(types.BytecodeNode, "bytecodeNode", "result.getBytecodeNode()");

            b.startFor().string("int i = 0; i < continuationsIndex; i = i + CONTINUATION_LENGTH").end().startBlock();
            b.declaration(type(int.class), "constantPoolIndex", "continuations[i + CONTINUATION_OFFSET_CPI]");
            b.declaration(type(int.class), "continuationBci", "continuations[i + CONTINUATION_OFFSET_BCI]");
            // Convert the relative sp to an absolute index in the frame.
            b.declaration(type(int.class), "continuationSp", "continuations[i + CONTINUATION_OFFSET_SP] + " + stackBase());

            b.declaration(types.BytecodeLocation, "location");
            b.startIf().string("continuationBci == -1").end().startBlock();
            b.statement("location = null");
            b.end().startElseBlock();
            b.startAssign("location").string("bytecodeNode.getBytecodeLocation(continuationBci)").end();
            b.end(); // block

            b.startDeclaration(parent.continuationRootNodeImpl.asType(), "continuationRootNode").startNew(parent.continuationRootNodeImpl.asType());
            b.string("language");
            b.string("result");
            b.string("continuationSp");
            b.string("location");
            b.end(2);

            b.startStatement().startCall("ACCESS.writeObject");
            b.string("constants_");
            b.string("constantPoolIndex");
            b.string("continuationRootNode");
            b.end(2);

            b.end();
        }

        b.startAssert().string(operationStack.read(model.rootOperation, operationFields.index), " <= numRoots").end();
        b.statement("builtNodes.set(", operationStack.read(model.rootOperation, operationFields.index), ", result)");

        b.end(); // }

        b.statement("state.reset()");

        b.startIf().string("state.parent != null").end().startBlock(); // {
        b.statement("state = state.parent");
        b.end();

        b.startReturn().string("result").end();
        return ex;
    }

    private CodeTree frameSize() {
        return CodeTreeBuilder.createBuilder().string("state.maxStackHeight + ").string(stackBase()).build();
    }

    private String stackBase() {
        if (model.enableBlockScoping) {
            return "state.maxLocals + USER_LOCALS_START_INDEX";
        } else {
            return "state.numLocals + USER_LOCALS_START_INDEX";
        }
    }

    private static void buildBegin(CodeTreeBuilder b, OperationModel operation, String... args) {
        b.startStatement().startCall("begin" + operation.builderName);
        for (String arg : args) {
            b.string(arg);
        }
        b.end(2);
    }

    private static void buildEnd(CodeTreeBuilder b, OperationModel operation, String... args) {
        b.startStatement().startCall("end" + operation.builderName);
        for (String arg : args) {
            b.string(arg);
        }
        b.end(2);
    }

    private static void buildEmit(CodeTreeBuilder b, OperationModel operation, String... args) {
        b.startStatement().startCall("emit" + operation.builderName);
        for (String arg : args) {
            b.string(arg);
        }
        b.end(2);
    }

    /**
     * Generates code to walk the "logical" operation stack. If we're currently emitting a finally
     * handler (marked by a FinallyHandler operation), skips past the TryFinally/TryCatchOtherwise
     * operation.
     *
     * The supplied Runnable contains the loop body and can use "i" to reference the current index.
     *
     * Note: lowerLimit is inclusive (iteration will include lowerLimit).
     */
    private void buildOperationStackWalk(CodeTreeBuilder b, String lowerLimit, Runnable r) {
        buildOperationStackWalk(b, lowerLimit, r, "state");
    }

    private void buildOperationStackWalk(CodeTreeBuilder b, String lowerLimit, Runnable r, String state) {
        buildOperationStackWalk(b, state + ".operationSp - 1", lowerLimit, r, state);
    }

    private void buildOperationStackWalk(CodeTreeBuilder b, String upperLimit, String lowerLimit, Runnable r, String state) {
        b.startFor().string("int i = ", upperLimit, "; i >= ", lowerLimit, "; i--").end().startBlock();
        b.declaration(operationStack.asType(), "operation", state + ".operationStack[i]");
        b.startIf().string("operation.operation == ").tree(parent.createOperationConstant(model.finallyHandlerOperation)).end().startBlock();
        b.startAssign("i").string(operationStack.read(List.of(model.finallyHandlerOperation), operationFields.finallyOperationSp)).end();
        b.statement("continue");
        b.end(); // if

        r.run();

        b.end(); // for
    }

    /**
     * Common case for a operation stack walks; walks until we hit the current root operation.
     */
    private void buildOperationStackWalk(CodeTreeBuilder b, Runnable r) {
        buildOperationStackWalk(b, "state.rootOperationSp", r);
    }

    /**
     * Like {@link #buildOperationStackWalk(CodeTreeBuilder, String, Runnable)}, but walks from the
     * bottom of the operation stack. Uses the {@code finallyHandlerSp} field on
     * {@code TryFinallyData} to skip "try" operations when a finally handler is being emitted
     * in-line.
     *
     * Note: lowerLimit is inclusive (iteration will start from lowerLimit).
     */
    private void buildOperationStackWalkFromBottom(CodeTreeBuilder b, String lowerLimit, Runnable r) {
        b.startFor().string("int i = ", lowerLimit, "; i < state.operationSp; i++").end().startBlock();
        b.declaration(operationStack.asType(), "operation", "state.operationStack[i]");
        b.startSwitch().string("operation.operation").end().startBlock();
        b.startCase().tree(parent.createOperationConstant(model.tryFinallyOperation)).end();
        b.startCase().tree(parent.createOperationConstant(model.tryCatchOtherwiseOperation)).end();
        b.startCaseBlock();
        b.declaration(type(int.class), "finallyHandlerSp", operationStack.read(List.of(model.tryFinallyOperation, model.tryFinallyOperation), operationFields.finallyHandlerSp));
        b.startIf().string("finallyHandlerSp != ", UNINIT).end().startBlock();
        b.statement("i = finallyHandlerSp - 1");
        b.statement("continue");
        b.end(); // if finallyHandlerSp set

        b.statement("break");

        b.end(); // case block
        b.caseDefault().startCaseBlock();
        b.statement("break");
        b.end();

        b.end(); // switch

        r.run();

        b.end(); // for
    }

    private void emitCastOperationData(CodeTreeBuilder b, OperationModel operation, String sp) {
        emitCastOperationData(b, operation, sp, "operation");
    }

    private void emitCastOperationData(CodeTreeBuilder b, OperationModel operation, String sp, String localName) {
        emitCastOperationData(b, operation, sp, localName, "state", true);
    }

    private void emitCastOperationData(CodeTreeBuilder b, OperationModel operation, String sp, String localName, String stateName, boolean checkOperation) {
        b.startDeclaration(operationStack.asType(), localName);
        b.string(stateName, ".operationStack[", sp, "]");
        b.end();
        if (checkOperation) {
            b.startAssert().string(localName, ".operation == ").tree(parent.createOperationConstant(operation)).end();
        }
    }

    /**
     * Produces code to emit finally handler(s) after the try block. Expects the finally operation
     * be on the top of the operation stack (at operationSp - 1).
     *
     * For TryFinally, emits both regular and exceptional handlers; for TryCatchOtherwise, just
     * emits the regular handler.
     *
     * NB: each call to doEmitFinallyHandler must happen regardless of reachability so that the
     * frame and constant pool layouts are consistent across reparses.
     */
    private void emitFinallyHandlersAfterTry(CodeTreeBuilder b, OperationModel op) {
        b.declaration(type(int.class), "handlerSp", "state.currentStackHeight + 1 /* reserve space for the exception */");
        b.statement("state.updateMaxStackHeight(handlerSp)");
        b.declaration(type(int.class), "exHandlerIndex", UNINIT);
        String exceptionHandlerKind = op.kind == OperationKind.TRY_FINALLY ? "HANDLER_FINALLY" : "HANDLER_CATCH";

        b.startIf().string(operationStack.read(op, operationFields.operationReachable)).end().startBlock();
        b.lineComment("register exception table entry");
        b.startAssign("exHandlerIndex");
        b.tree(doCreateExceptionHandler(operationStack.read(op, operationFields.tryStartBci),
                        "state.bci",
                        exceptionHandlerKind,
                        "-" + operationStack.read(op, operationFields.handlerId),
                        "handlerSp"));
        b.end();
        b.end();
        b.lineComment("emit handler for normal completion case");
        b.declaration(type(boolean.class), "finallyHandlerReachable", "doEmitFinallyHandler(operation, state.operationSp - 1)");
        b.lineComment("try is reachable if neither it nor the finally handler exited early.");
        b.tree(operationStack.write(op, operationFields.tryReachable, operationStack.read(op, operationFields.tryReachable) + " && finallyHandlerReachable"));
        b.lineComment("a finally handler can revive reachability even if the try is not reachable");
        b.lineComment("restore normal-path reachability before calling the branch emitter unconditionally");
        b.statement("state.reachable = ", operationStack.read(op, operationFields.tryReachable));

        buildEmitInstruction(b, "branchTargetBci", model.branchInstruction, new String[]{UNINIT});
        b.startIf().string("branchTargetBci != -1").end().startBlock();
        b.tree(operationStack.write(op, operationFields.endBranchFixupBci,
                        "branchTargetBci + " + model.branchInstruction.findImmediate(ImmediateKind.BYTECODE_INDEX, "branch_target").offset()));
        b.end();

        String handlerKind = switch (op.kind) {
            case TRY_FINALLY -> "finally";
            case TRY_CATCH_OTHERWISE -> "otherwise";
            default -> throw new AssertionError("Unexpected operation " + op);
        };
        emitRequestLeaderBci(b, "start of " + handlerKind + " handler");

        b.startIf().string(operationStack.read(op, operationFields.operationReachable)).end().startBlock();
        b.lineComment("update exception table; force handler code to be reachable");
        b.statement("state.reachable = true");
        b.declaration(type(int.class), "handlerBci", "state.bci");

        b.startStatement().startCall("state.patchHandlerTable");
        b.string(operationStack.read(op, operationFields.extraTableEntriesStart));
        b.string(operationStack.read(op, operationFields.extraTableEntriesEnd));
        b.string(operationStack.read(op, operationFields.handlerId));
        b.string(exceptionHandlerKind);
        b.string("handlerBci");
        b.string("handlerSp");
        b.end(2);

        b.startIf().string("exHandlerIndex != ", UNINIT).end().startBlock();
        b.statement("state.handlerTable[exHandlerIndex + EXCEPTION_HANDLER_OFFSET_HANDLER_BCI] = handlerBci");
        b.end();
        b.end(); // if operationReachable

        if (op.kind != OperationKind.TRY_CATCH_OTHERWISE) {
            b.lineComment("emit handler for exceptional case");
            b.statement("state.currentStackHeight = handlerSp");
            b.statement("doEmitFinallyHandler(operation, state.operationSp - 1)");
            buildEmitInstruction(b, null, model.throwInstruction);
        }
    }

    /**
     * Produces code to patch a branch fixup BCI to the current BCI.
     */
    private void emitPatchBranchFixupBci(CodeTreeBuilder b, OperationModel op, OperationField fixupField, String reason) {
        b.statement("int toUpdate = ", operationStack.read(op, fixupField));
        b.startIf().string("toUpdate != ", UNINIT).end().startBlock();
        b.statement(BytecodeRootNodeElement.writeInt("state.bc", "toUpdate", requestLeaderBci(reason)));
        b.end();
    }

    /**
     * Emits an instruction without capturing its bci.
     * @see #buildEmitInstruction(CodeTreeBuilder, String, InstructionModel, String...)
     */
    private void buildEmitOperationInstruction(CodeTreeBuilder b, OperationModel operation, InstructionModel instruction,
                    Map<ConstantOperandModel, String> constantOperandValues, String customChildBci) {
        buildEmitOperationInstruction(b, null, false, operation, instruction, constantOperandValues, customChildBci);
    }

    /**
     * Emits an instruction and assigns its bci to an existing local {@code emittedBciLocal}.
     * @see #buildEmitInstruction
     */
    private void buildEmitOperationInstructionAndAssignBci(CodeTreeBuilder b, String emittedBciLocal, OperationModel operation, InstructionModel instruction,
                    Map<ConstantOperandModel, String> constantOperandValues, String customChildBci) {
        buildEmitOperationInstruction(b, emittedBciLocal, false, operation, instruction, constantOperandValues, customChildBci);
    }

    /**
     * Emits an instruction and assigns its bci to a newly declared local {@code emittedBciLocal}.
     * @see #buildEmitInstruction
     */
    private void buildEmitOperationInstructionAndDeclareBci(CodeTreeBuilder b, String emittedBciLocal, OperationModel operation, InstructionModel instruction,
                    Map<ConstantOperandModel, String> constantOperandValues, String customChildBci) {
        buildEmitOperationInstruction(b, emittedBciLocal, true, operation, instruction, constantOperandValues, customChildBci);
    }

    /**
     * Emits the instruction associated with the given operation.
     * {@code customChildBci} is passed to buildCustomInitializer to communicate child bci's for exceptional cases with custom operations where the child bci is not in the operation stack.
     */
    private void buildEmitOperationInstruction(CodeTreeBuilder b, String emittedBciLocal, boolean declareEmittedBci, OperationModel operation, InstructionModel instruction,
                    Map<ConstantOperandModel, String> constantOperandValues, String customChildBci) {
        String[] args = switch (operation.kind) {
            case LOAD_LOCAL -> {
                List<String> immediates = new ArrayList<>();
                immediates.add("((BytecodeLocalImpl) " + operation.getOperationBeginArgumentName(0) + ").frameIndex");
                if (model.localAccessesNeedLocalIndex()) {
                    immediates.add("((BytecodeLocalImpl) " + operation.getOperationBeginArgumentName(0) + ").localIndex");
                }
                yield immediates.toArray(String[]::new);
            }
            case STORE_LOCAL -> {
                List<String> immediates = new ArrayList<>();
                immediates.add(operationStack.read(operation, operationFields.local) + ".frameIndex");
                if (model.localAccessesNeedLocalIndex()) {
                    immediates.add(operationStack.read(operation, operationFields.local) + ".localIndex");
                }
                if (model.usesBoxingElimination()) {
                    immediates.add(encodeRelativeBytecodeIndexArgument(operationStack.read(operation, operationFields.childBci)));
                }
                yield immediates.toArray(String[]::new);
            }
            case CLEAR_LOCAL -> new String[]{"((BytecodeLocalImpl) " + operation.getOperationBeginArgumentName(0) + ").frameIndex"};
            case STORE_LOCAL_MATERIALIZED -> {
                List<String> immediates = new ArrayList<>();
                immediates.add(operationStack.read(operation, operationFields.local) + ".rootIndex");
                immediates.add(operationStack.read(operation, operationFields.local) + ".frameIndex");
                if (model.materializedLocalAccessesNeedLocalIndex()) {
                    immediates.add(operationStack.read(operation, operationFields.local) + ".localIndex");
                }
                if (model.usesBoxingElimination()) {
                    immediates.add(encodeRelativeBytecodeIndexArgument(operationStack.read(operation, operationFields.childBci)));
                }
                yield immediates.toArray(String[]::new);
            }
            case LOAD_LOCAL_MATERIALIZED -> {
                List<String> immediates = new ArrayList<>();
                immediates.add(operationStack.read(operation, operationFields.local) + ".rootIndex");
                immediates.add(operationStack.read(operation, operationFields.local) + ".frameIndex");
                if (model.materializedLocalAccessesNeedLocalIndex()) {
                    immediates.add(operationStack.read(operation, operationFields.local) + ".localIndex");
                }
                yield immediates.toArray(String[]::new);
            }
            case RETURN, LOAD_NULL -> new String[]{};
            case LOAD_ARGUMENT -> new String[]{BytecodeRootNodeElement.safeCastShort(operation.getOperationBeginArgumentName(0))};
            case LOAD_CONSTANT -> new String[]{"state.addConstant(" + operation.getOperationBeginArgumentName(0) + ")"};
            case LOAD_STACKVALUE, STORE_STACKVALUE -> {
                b.startDeclaration(stackValueImpl.asType(), "stackValueImpl");
                if (operation.kind == OperationKind.LOAD_STACKVALUE) {
                    b.cast(stackValueImpl.asType()).string(operation.getOperationBeginArgumentName(0));
                } else {
                    b.string(operationStack.read(operation, operationFields.stackValue));
                }
                b.end();
                yield new String[]{BytecodeRootNodeElement.safeCastShort("state.currentStackHeight - 1 - stackValueImpl.stackHeight")};
            }
            case YIELD -> {
                b.declaration(type(int.class), "constantPoolIndex", "state.allocateContinuationConstant()");
                yield new String[]{"constantPoolIndex"};
            }
            case CUSTOM, CUSTOM_YIELD, CUSTOM_RETURN, CUSTOM_INSTRUMENTATION -> buildCustomInitializer(b, operation, instruction, customChildBci, constantOperandValues);
            case CUSTOM_SHORT_CIRCUIT -> throw new AssertionError("Tried to emit a short circuit instruction directly. These operations should only be emitted implicitly.");
            default -> throw new AssertionError("Reached an operation " + operation.name + " that cannot be initialized. This is a bug in the Bytecode DSL processor.");
        };

        switch (operation.kind) {
            case CUSTOM_YIELD:
            case YIELD:
                if (emittedBciLocal == null) {
                    throw new AssertionError("caller should supply a local name to store the continuation bci");
                }
                buildEmitInstructionWithStackEffect(b, emittedBciLocal, declareEmittedBci, instruction, String.valueOf(instruction.getStackEffect()), args);
                b.startStatement().startCall("state.doEmitContinuation");
                b.string("constantPoolIndex").string(emittedBciLocal + " != -1 ? state.bci : -1");
                b.string("state.currentStackHeight");
                b.end(2); // statement + call
                emitRequestLeaderBci(b, "start of continuation resume block");
                break;
            case LOAD_STACKVALUE:
                if (declareEmittedBci) {
                    b.declaration(type(int.class), emittedBciLocal);
                }
                // Special case: instead of load.stackvalue(0), emit dup.
                b.startIf().string("state.currentStackHeight == stackValueImpl.stackHeight + 1").end().startBlock();
                buildEmitInstructionWithStackEffect(b, emittedBciLocal, false, model.dupInstruction, String.valueOf(model.dupInstruction.getStackEffect()));
                b.end().startElseBlock();
                buildEmitInstructionWithStackEffect(b, emittedBciLocal, false, instruction, String.valueOf(instruction.getStackEffect()), args);
                b.end();
                break;
            default:
                buildEmitInstructionWithStackEffect(b, emittedBciLocal, declareEmittedBci, instruction, String.valueOf(instruction.getStackEffect()), args);
                break;
        }

    }

    private void buildEmitLabel(CodeTreeBuilder b, OperationModel operation) {
        b.startAssign("BytecodeLabelImpl labelImpl").string("(BytecodeLabelImpl) " + operation.getOperationBeginArgumentName(0)).end();

        b.startIf().string("labelImpl.isDefined()").end().startBlock();
        b.startThrow().startCall("state.failState").doubleQuote("BytecodeLabel already emitted. Each label must be emitted exactly once.").end().end();
        b.end();

        b.startIf().string("labelImpl.declaringOp != state.peekOperation().sequenceNumber").end().startBlock();
        b.startThrow().startCall("state.failState").doubleQuote("BytecodeLabel must be emitted inside the same operation it was created in.").end().end();
        b.end();

        b.declaration(operationStack.asType(), "operation", "state.peekOperation()");
        b.declaration(type(int.class), "stackValueCount");

        b.startIf().string("operation.operation == ").tree(parent.createOperationConstant(model.blockOperation)).end().startBlock();
        b.startAssign("stackValueCount").string(operationStack.read(model.blockOperation, "operation", operationFields.numStackValues)).end();
        b.startAssert().string("state.currentStackHeight == ", operationStack.read(model.blockOperation, "operation", operationFields.startStackHeight), " + ",
                        "stackValueCount").end();
        b.end().startElseBlock();
        b.startAssert().string("operation.operation == ").tree(parent.createOperationConstant(model.rootOperation)).end();
        b.startAssert().string("state.currentStackHeight == 0").end();
        b.statement("stackValueCount = 0");
        b.end();

        b.startStatement().startCall("state.resolveUnresolvedLabel");
        b.string("labelImpl");
        b.string("stackValueCount");
        b.end(2);
    }

    private void buildEmitBranch(CodeTreeBuilder b, OperationModel operation) {
        b.startAssign("BytecodeLabelImpl labelImpl").string("(BytecodeLabelImpl) " + operation.getOperationBeginArgumentName(0)).end();

        b.declaration(type(int.class), "declaringOperationSp", UNINIT);
        buildOperationStackWalk(b, () -> {
            b.startIf().string("operation.sequenceNumber == labelImpl.declaringOp").end().startBlock();
            b.statement("declaringOperationSp = i");
            b.statement("break");
            b.end();
        });

        /**
         * To keep branches reasonable, require them to target a label defined in the same operation
         * or an enclosing one.
         */
        b.startIf().string("declaringOperationSp == ", UNINIT).end().startBlock();
        b.startThrow().startCall("state.failState").doubleQuote(
                        "Branch must be targeting a label that is declared in an enclosing operation of the current root. Jumps into other operations are not permitted.").end().end();
        b.end();

        b.startIf().string("labelImpl.isDefined()").end().startBlock();
        b.startThrow().startCall("state.failState").doubleQuote("Backward branches are unsupported. Use a While operation to model backward control flow.").end().end();
        b.end();

        b.declaration(type(int.class), "targetStackHeight");

        b.declaration(operationStack.asType(), "operation", "state.operationStack[declaringOperationSp]");

        b.declaration(type(int.class), "targetStackValueCount");
        b.startIf().string("operation.operation == ").tree(parent.createOperationConstant(model.blockOperation)).end().startBlock();
        b.startAssign("targetStackValueCount").string(operationStack.read(model.blockOperation, "operation", operationFields.numStackValues)).end();
        b.startAssign("targetStackHeight").string(operationStack.read(model.blockOperation, "operation", operationFields.startStackHeight), " + targetStackValueCount").end();
        b.end().startElseBlock();
        b.startAssert().string("operation.operation == ").tree(parent.createOperationConstant(model.rootOperation)).end();
        b.statement("targetStackValueCount = 0");
        b.startAssign("targetStackHeight").string("0").end();
        b.end();

        b.statement("beforeEmitBranch(declaringOperationSp)");

        /**
         * If the label sp doesn't match the current sp, we need to pop before branching.
         */
        b.lineComment("Pop any extra values off the stack before branching.");
        b.declaration(type(int.class), "stackHeightBeforeBranch", "state.currentStackHeight");
        b.startWhile().string("targetStackHeight != state.currentStackHeight").end().startBlock();
        buildEmitInstruction(b, null, model.popInstruction, emitPopArguments("-1"));
        b.end();
        b.lineComment("If the branch is not taken (e.g., control branches over it) the values are still on the stack.");
        b.statement("state.currentStackHeight = stackHeightBeforeBranch");

        buildEmitInstruction(b, "branchTargetBci", model.branchInstruction, UNINIT);
        b.startIf().string("branchTargetBci != -1").end().startBlock();
        /**
         * Mark the branch target as uninitialized. Add this location to a work list to be processed
         * once the label is defined.
         */
        b.startStatement().startCall("state.registerUnresolvedLabel");
        b.string("labelImpl");
        b.string("branchTargetBci + " + model.branchInstruction.getImmediate(ImmediateKind.BYTECODE_INDEX).offset());
        b.string("targetStackValueCount");
        b.end(2);
        emitRequestLeaderBci(b, "branch marks end of current basic block");
        b.end();
    }

    private void buildEmitLoadException(CodeTreeBuilder b, OperationModel operation, String emittedBciLocal) {
        b.declaration(type(int.class), "exceptionStackHeight", UNINIT);
        b.string("loop: ");
        buildOperationStackWalk(b, () -> {
            b.startSwitch().string("operation.operation").end().startBlock();
            b.startCase().tree(parent.createOperationConstant(model.tryCatchOperation)).end();
            b.startCaseBlock();
            b.startIf().string("operation.childCount == 1").end().startBlock();
            b.statement("exceptionStackHeight = ", operationStack.read(model.tryCatchOperation, operationFields.stackHeight));
            b.statement("break loop");
            b.end();
            b.statement("break");
            b.end(); // case TryCatch

            b.startCase().tree(parent.createOperationConstant(model.tryCatchOtherwiseOperation)).end();
            b.startCaseBlock();
            b.startIf().string("operation.childCount == 1").end().startBlock();
            b.statement("exceptionStackHeight = ", operationStack.read(model.tryCatchOtherwiseOperation, operationFields.stackHeight));
            b.statement("break loop");
            b.end();
            b.statement("break");
            b.end(); // case TryCatchOtherwise

            b.end(); // switch
        });

        b.startIf().string("exceptionStackHeight == ", UNINIT).end().startBlock();
        b.startThrow().startCall("state.failState").doubleQuote("LoadException can only be used in the catch operation of a TryCatch/TryCatchOtherwise operation in the current root.").end().end();
        b.end();

        buildEmitInstruction(b, emittedBciLocal, operation.instruction(), "safeCastShort(exceptionStackHeight)");
    }

    private CodeExecutableElement createValidateRootOperationBegin() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "validateRootOperationBegin");

        CodeTreeBuilder b = ex.createBuilder();

        b.startIf().string("state.rootOperationSp == -1").end().startBlock(); // {
        b.startThrow().startCall("state.failState");
        b.doubleQuote("Unexpected operation emit - no root operation present. Did you forget a beginRoot()?");
        b.end(2);
        b.end(); // }

        return ex;
    }

    private CodeExecutableElement createGetCurrentRootOperationData() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), operationStack.asType(), "getCurrentRootOperationData");
        CodeTreeBuilder b = ex.createBuilder();
        b.startStatement().startCall("validateRootOperationBegin").end(2);
        b.statement("return state.operationStack[state.rootOperationSp]");
        return ex;
    }

    private CodeExecutableElement createEmit(OperationModel operation) {
        Modifier visibility = operation.isPrivate ? PRIVATE : PUBLIC;
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(visibility), type(void.class), "emit" + operation.builderName);

        for (OperationArgument arg : operation.operationBeginArguments) {
            ex.addParameter(arg.toVariableElement());
        }
        if (operation.operationEndArguments.length != 0) {
            throw new AssertionError("operation with no children has end arguments. they should all be at the beginning");
        }

        addBeginOrEmitOperationDoc(operation, ex);

        CodeTreeBuilder b = ex.createBuilder();

        if (model.enableSerialization && !operation.isInternal) {
            b.startIf().string("serialization != null").end().startBlock();
            createSerializeBegin(operation, b);
            b.statement("return");
            b.end();
        }

        if (operation.requiresRootOperation()) {
            b.startStatement().startCall("validateRootOperationBegin").end(2);
        }

        if (operation.kind == OperationKind.LOAD_CONSTANT) {
            String constantArgument = operation.operationBeginArguments[0].name();
            b.startIf().string(constantArgument, " == null").end().startBlock();
            b.startThrow().startCall("state.failArgument").doubleQuote("The " + constantArgument + " parameter must not be null. Use emitLoadNull() instead for null values.").end().end();
            b.end();
            b.startIf();
            b.instanceOf(constantArgument, types.Node).string(" && ");
            b.string("!").startParentheses().instanceOf(constantArgument, types.RootNode).end();
            b.end().startBlock();
            b.startThrow().startCall("state.failArgument").doubleQuote("Nodes cannot be used as constants.").end().end();
            b.end();
        }

        if (operation.hasConstantOperands()) {
            int index = 0;
            for (ConstantOperandModel operand : operation.constantOperands.before()) {
                buildConstantOperandValidation(b, operand.type(), operation.getOperationBeginArgumentName(index++));
            }
            index = 0;
            for (ConstantOperandModel operand : operation.constantOperands.after()) {
                buildConstantOperandValidation(b, operand.type(), operation.getOperationEndArgumentName(index++));
            }
        }

        Map<ConstantOperandModel, String> constantOperandValues = emitConstantOperands(b, operation);

        if (operation.kind == OperationKind.CUSTOM_INSTRUMENTATION) {
            b.startIf().string(parent.configEncoder.checkInstrumentationDisabled("instrumentations", operation)).end().startBlock();
            b.returnStatement();
            b.end();
        }

        if (operation.isCustom() && !operation.customModel.implicitTags.isEmpty()) {
            VariableElement tagConstants = lookupTagConstant(operation.customModel.implicitTags);
            if (tagConstants != null) {
                buildBegin(b, model.tagOperation, tagConstants.getSimpleName().toString());
            }
        }

        b.startStatement().startCall("beforeChild").string("state.operationSp").end(2);

        if (operation.kind == OperationKind.LOAD_LOCAL || operation.kind == OperationKind.CLEAR_LOCAL) {
            emitValidateLocalScope(b, operation);
        } else if (operation.kind == OperationKind.LOAD_STACKVALUE) {
            emitValidateStackValueScope(b, operation);
        }

        String operationBci = "-1";
        // emit the instruction
        switch (operation.kind) {
            case LABEL -> buildEmitLabel(b, operation);
            case BRANCH -> buildEmitBranch(b, operation);
            case LOAD_EXCEPTION -> {
                buildEmitLoadException(b, operation, "operationBci");
                operationBci = "operationBci";
            }
            case CUSTOM_YIELD -> {
                if (operation.instruction().signature.dynamicOperandCount() != 0) {
                    throw new AssertionError("expected custom yield to have 0 dynamic operands: " + operation.instruction());
                }

                if (model.enableTagInstrumentation) {
                    b.statement("doEmitTagYieldNull()");
                }
                buildEmitOperationInstructionAndDeclareBci(b, "continuationBci", operation, operation.instruction(), constantOperandValues, null);
                operationBci = "continuationBci";
                if (model.enableTagInstrumentation) {
                    b.statement("doEmitTagResume()");
                }
            }
            default -> {
                if (!operation.hasInstruction()) {
                    throw new AssertionError("operation did not have instruction");
                }
                buildEmitOperationInstructionAndDeclareBci(b, "operationBci", operation, operation.instruction(), constantOperandValues, null);
                operationBci = "operationBci";
            }
        }

        // update reachability
        switch (operation.kind) {
            case BRANCH:
                b.statement("markReachable(false)");
                break;
            case LABEL:
                b.statement("markReachable(true)");
                break;
        }

        emitCallAfterChild(b, operation, String.valueOf(!operation.isVoid), operationBci);

        if (operation.isCustom() && !operation.customModel.implicitTags.isEmpty()) {
            VariableElement tagConstants = lookupTagConstant(operation.customModel.implicitTags);
            if (tagConstants != null) {
                buildEnd(b, model.tagOperation, tagConstants.getSimpleName().toString());
            }
        }

        return ex;
    }

    private void buildConstantOperandValidation(CodeTreeBuilder b, TypeMirror type, String name) {
        /*
         * Reference constants may be null. They share one constant-pool slot via ConstantsBuffer.add(null).
         * Local accessors are handles, so null is still rejected before scope validation.
         */
        boolean localAccessor = ElementUtils.typeEquals(type, types.LocalAccessor);
        boolean localRangeAccessor = ElementUtils.typeEquals(type, types.LocalRangeAccessor);
        boolean materializedLocalAccessor = ElementUtils.typeEquals(type, types.MaterializedLocalAccessor);
        if (localAccessor || localRangeAccessor || materializedLocalAccessor) {
            b.startIf().string(name, " == null").end().startBlock();
            b.startThrow().startCall("state.failArgument").doubleQuote("The " + name + " parameter must not be null.").end().end();
            b.end();
        }

        if (localAccessor) {
            emitValidateLocalScope(b, false, name);
        } else if (localRangeAccessor) {
            String element = name + "Element";
            b.startFor().type(types.BytecodeLocal).string(" " + element + " : " + name).end().startBlock();
            emitValidateLocalScope(b, false, element);
            b.end();
        } else if (materializedLocalAccessor) {
            emitValidateLocalScope(b, true, name);
        }
    }

    /**
     * Helper to emit declarations for each constant operand inside a begin method.
     *
     * This method should be called before any early exit checks (e.g., checking whether an
     * instrumentation is enabled) so that the constant pool is stable. However, it should be called
     * *after* the serialization check (there is no constant pool for serialization).
     *
     * Returns the names of the declared variables for later use in code gen.
     */
    private List<String> emitConstantBeginOperands(CodeTreeBuilder b, OperationModel operation) {
        if (!operation.hasInstruction()) {
            return List.of();
        }

        List<String> result = new ArrayList<>(operation.constantOperands.before().size());
        for (OperationArgument argument : operation.operationBeginArguments) {
            if (argument.constantOperand().isPresent()) {
                result.add(emitConstantOperand(b, argument));
            }
        }
        return result;
    }

    /**
     * Helper to emit declarations for each constant operand inside an emit/end method.
     *
     * This method should be called before any early exit checks (e.g., checking whether an
     * instrumentation is enabled) so that the constant pool is stable. However, it should be called
     * *after* the serialization check (there is no constant pool for serialization).
     *
     * Returns the names of the declared variables for later use in code gen.
     */
    private Map<ConstantOperandModel, String> emitConstantOperands(CodeTreeBuilder b, OperationModel operation) {
        if (!operation.hasInstruction()) {
            return Map.of();
        }
        List<ConstantOperandModel> before = operation.constantOperands.before();
        List<ConstantOperandModel> after = operation.constantOperands.after();
        if (before.isEmpty() && after.isEmpty()) {
            return Map.of();
        }

        boolean inEmit = !operation.hasChildren();
        Map<ConstantOperandModel, String> resultMap = new IdentityHashMap<>();
        if (inEmit) {
            for (OperationArgument argument : operation.operationBeginArguments) {
                argument.constantOperand().ifPresent(constantOperand -> resultMap.put(constantOperand, emitConstantOperand(b, argument)));
            }
        } else {
            List<OperationField> fields = operationFields.getConstants(before, false);
            for (int i = 0; i < before.size(); i++) {
                resultMap.put(before.get(i), operationStack.read(operation, fields.get(i)));
            }
        }
        for (int i = 0; i < after.size(); i++) {
            if (model.prolog != null && operation == model.prolog.operation) {
                /*
                 * Special case: when emitting the prolog in beginRoot, end constants are not yet
                 * known. They will be patched in endRoot.
                 */
                resultMap.put(after.get(i), UNINIT);
            } else {
                resultMap.put(after.get(i), emitConstantOperand(b, operation.operationEndArguments[i]));
            }

        }
        return resultMap;
    }

    private String[] buildCustomInitializer(CodeTreeBuilder b, OperationModel operation, InstructionModel instruction, String customChildBci, Map<ConstantOperandModel, String> constantOperandValues) {
        if (operation.kind == OperationKind.CUSTOM_SHORT_CIRCUIT) {
            throw new AssertionError("short circuit operations should not be emitted directly.");
        }

        if (customChildBci != null) {
            if (operation.kind == OperationKind.CUSTOM_RETURN) {
                /*
                 * beforeEmitReturn can emit result-intercepting instructions (tag.leave, epilog return),
                 * so we use customChildBci for the "return result" childBci. Other childBcis are read from the
                 * operation stack as usual.
                 */
            } else if (operation.numDynamicOperands() > 1) {
                throw new AssertionError("customChildBci can only be used with a single child.");
            }
        }

        if (operation.isVariadic) {
            b.declaration(type(int.class), "variadicCount", "operation.childCount - " + (operation.instruction().signature.dynamicOperandCount() - 1));

            b.declaration(type(int.class), "createVariadicBci", operationStack.read(operation, operationFields.createVariadicBci));
            b.startIf().string("createVariadicBci != -1").end().startBlock();
            b.startAssert().tree(BytecodeRootNodeElement.readInstruction("state.bc", "createVariadicBci")).string(" == ") //
                            .tree(parent.createInstructionConstant(model.createVariadicInstruction)).end();
            int countOffset = model.createVariadicInstruction.findImmediate(ImmediateKind.INTEGER, "count").offset();
            b.statement(BytecodeRootNodeElement.writeInt("state.bc", formatBciOffset("createVariadicBci", countOffset), "variadicCount"));
            b.end();

            b.startStatement().startCall("doEmitVariadicEnd");
            if (model.maximumVariadicOffset > 0) {
                b.string(operation.variadicOffset);
            }
            b.string("variadicCount");
            if (model.hasVariadicReturn) {
                b.string(operationStack.read(operation, operationFields.variadicReturnIndices));
                b.string(operationStack.read(operation, operationFields.numVariadicReturnIndices));
            }
            b.end().end();
        }

        List<InstructionImmediate> immediates = instruction.getEncodedImmediates();
        String[] args = new String[immediates.size()];

        for (int i = 0; i < immediates.size(); i++) {
            InstructionImmediate immediate = immediates.get(i);
            if (immediate.dynamic()) {
                args[i] = ElementUtils.defaultValue(immediate.encoding().width().toType(context));
                continue;
            }
            args[i] = switch (immediate.kind()) {
                case RELATIVE_BYTECODE_INDEX -> {
                    if (customChildBci != null) {
                        if (operation.kind == OperationKind.CUSTOM_RETURN) {
                            int dynamicOperandIndex = instruction.resolveDynamicOperandIndex(immediate).orElseThrow();
                            if (dynamicOperandIndex == operation.customModel.getResultOperandIndex()) {
                                // customChildBci has the result operand's childBci.
                                yield encodeRelativeBytecodeIndexArgument(customChildBci);
                            }
                            // fall through, other childBci's are resolved from the operation stack.
                        } else {
                            yield encodeRelativeBytecodeIndexArgument(customChildBci);
                        }
                    }

                    Operand operand = instruction.resolveOperand(immediate).orElseThrow(
                                    () -> new AssertionError("Instruction immediate is missing a linked operand: " + immediate));
                    if (!operand.isDynamic()) {
                        throw new AssertionError("Expected a dynamic operand for child bci immediate: " + immediate);
                    }
                    String childBci = getChildBciName(operand.dynamicIndex());
                    b.declaration(type(int.class), childBci, operationStack.read(operation, operationFields.getChildBci(operand.dynamicIndex(), false)));
                    yield encodeRelativeBytecodeIndexArgument(childBci);
                }
                case CONSTANT -> {
                    ConstantOperandModel constantOperand = instruction.resolveConstantOperand(immediate).orElse(null);
                    if (constantOperand != null) {
                        String value = constantOperandValues.get(constantOperand);
                        if (value == null) {
                            throw new AssertionError("Missing constant operand value for " + constantOperand + ".");
                        }
                        yield value;
                    } else if (operation.kind == OperationKind.CUSTOM_YIELD) {
                        // The continuation root is the last constant, after constant operands.
                        b.declaration(type(int.class), "constantPoolIndex", "state.allocateContinuationConstant()");
                        yield "constantPoolIndex";
                    } else {
                        throw new AssertionError("Instruction immediate is missing an associated constant operand: " + immediate);
                    }
                }
                case CONSTANT_LONG, CONSTANT_DOUBLE, CONSTANT_INT, CONSTANT_FLOAT, CONSTANT_SHORT, CONSTANT_CHAR, CONSTANT_BOOL, CONSTANT_BYTE -> {
                    ConstantOperandModel constantOperand = instruction.resolveConstantOperand(immediate).orElseThrow(
                                    () -> new AssertionError("Instruction immediate is missing an associated constant operand: " + immediate));
                    String value = constantOperandValues.get(constantOperand);
                    if (value == null) {
                        throw new AssertionError("Missing constant operand value for " + constantOperand + ".");
                    }
                    yield value;
                }
                case NODE_PROFILE -> "state.allocateNode()";
                case TAG_NODE -> "node";
                case BYTECODE_INDEX, FRAME_INDEX, LOCAL_INDEX, SHORT, STATE_PROFILE, LOCAL_ROOT, INTEGER, BRANCH_PROFILE, STACK_POINTER -> throw new AssertionError("Operation " + operation.name +
                                " takes an immediate " + immediate.name() + " with unexpected kind " + immediate.kind() + ". This is a bug in the Bytecode DSL processor.");
            };
        }

        return args;
    }

    private String emitConstantOperand(CodeTreeBuilder b, OperationArgument argument) {
        ConstantOperandModel constantOperand = argument.constantOperand().orElseThrow(() -> new AssertionError("Operation argument " + argument + " did not have a constant operand."));
        if (constantOperand.kind() == ImmediateKind.CONSTANT) {
            /*
             * Eagerly allocate space for the constants. Even if the node is not emitted (e.g., it's
             * a disabled instrumentation), we need the constant pool to be stable.
             */
            String constantPoolIndex = argument.logicalName() + "Index";
            b.startDeclaration(type(int.class), constantPoolIndex);
            b.startCall("state.addConstant");
            if (ElementUtils.typeEquals(argument.builderType(), constantOperand.type())) {
                b.string(argument.name());
            } else {
                b.startStaticCall(constantOperand.type(), "constantOf");
                if (ElementUtils.typeEquals(constantOperand.type(), types.MaterializedLocalAccessor)) {
                    // Materialized accessors also need the root index.
                    b.startGroup();
                    b.startParentheses().cast(bytecodeLocalImpl.asType()).string(argument.name()).end();
                    b.string(".rootIndex");
                    b.end();
                }
                b.string(argument.name());
                b.end();
            }
            b.end();
            b.end();
            return constantPoolIndex;
        } else {
            return BytecodeRootNodeElement.encodeInlinedConstant(constantOperand.kind(), argument.name());
        }
    }

    private CodeExecutableElement createBeforeChild() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "beforeChild");
        ex.addParameter(new CodeVariableElement(type(int.class), "operationSp"));
        CodeTreeBuilder p = ex.createBuilder();

        Map<EqualityCodeTree, List<OperationModel>> caseGrouping = EqualityCodeTree.group(p, model.getOperationsWithChildren(), (OperationModel op, CodeTreeBuilder b) -> {
            switch (op.kind) {
                case BLOCK -> {
                    b.startIf().string(operationStack.read(op, operationFields.producedValue), " && state.currentStackHeight > ",
                                    operationStack.read(op, operationFields.startStackHeight), " + ", operationStack.read(op, operationFields.numStackValues)).end().startBlock();

                    String childBci = "-1";
                    if (model.usesBoxingElimination()) {
                        childBci = operationStack.read(op, operationFields.childBci);
                    }

                    buildEmitInstruction(b, null, model.popInstruction, emitPopArguments(childBci));
                    b.end();
                    b.statement("break");
                }
                case SOURCE -> {
                    b.startStatement().startCall("beforeChild").string("operationSp - 1").end(2);
                    b.statement("break");
                }
                case SOURCE_SECTION -> {
                    emitCloseSourceSection(b, op, "operation");
                    b.startStatement().startCall("beforeChild").string("operationSp - 1").end(2);
                    b.tree(operationStack.write(op, "operation", operationFields.startBci, "state.bci"));
                    b.statement("break");
                }
                case CUSTOM_SHORT_CIRCUIT -> {
                    ShortCircuitInstructionModel shortCircuitModel = op.instruction().shortCircuitModel;

                    // Only emit the boolean check between consecutive children.
                    b.startIf().string("childIndex != 0").end().startBlock();

                    // If this operation has a converter, convert the value.
                    if (shortCircuitModel.convertsOperands()) {
                        /*
                         * If the operation doesn't produce a boolean, it must DUP the operand so it
                         * can pass it to the converter and also produce it as a result.
                         */
                        if (!shortCircuitModel.producesBoolean()) {
                            buildEmitInstruction(b, null, model.dupInstruction);
                        }
                        buildEmitBooleanConverterInstruction(b, op.instruction(), null);
                    }

                    // Emit the boolean check.
                    buildEmitInstruction(b, "shortCircuitBci", op.instruction(), emitShortCircuitArguments(op.instruction()));

                    if (model.usesBoxingElimination()) {
                        b.tree(operationStack.write(op, operationFields.shortCircuitBci, "shortCircuitBci"));
                    }

                    emitRequestLeaderBci(b, "start of short-circuit fall-through block");

                    // Remember the short circuit instruction's bci so we can patch the branch bci.
                    b.startIf().string("shortCircuitBci != -1").end().startBlock();

                    b.declaration(type(int[].class), "branchFixupBcis", operationStack.read(op, operationFields.branchFixupBcis));
                    b.declaration(type(int.class), "numBranchFixupBcis", operationStack.read(op, operationFields.numBranchFixupBcis));
                    b.startIf().string("numBranchFixupBcis >= branchFixupBcis.length").end().startBlock();
                    b.startAssign("branchFixupBcis").startStaticCall(type(Arrays.class), "copyOf").string("branchFixupBcis").string("branchFixupBcis.length * 2").end().end();
                    b.tree(operationStack.write(op, operationFields.branchFixupBcis, "branchFixupBcis"));
                    b.end();
                    b.statement("branchFixupBcis[numBranchFixupBcis] = shortCircuitBci + " + op.instruction().getImmediate("branch_target").offset());
                    b.tree(operationStack.write(op, operationFields.numBranchFixupBcis, "numBranchFixupBcis + 1"));

                    b.end(); // reachable

                    b.end(); // childIndex != 0

                    b.statement("break");
                }
                case IF_THEN_ELSE, IF_THEN, CONDITIONAL -> {
                    b.startIf().string("childIndex >= 1").end().startBlock();
                    b.lineComment("Entering new block. Set state.reachable to the new block's reachability.");
                    b.statement("state.reachable = resolveReachable()");
                    b.end();
                    b.statement("break");
                }
                case TRY_CATCH, TRY_CATCH_OTHERWISE -> {
                    b.startIf().string("childIndex == 1").end().startBlock();
                    b.lineComment("Entering the catch block. Set state.reachable using the catch block's reachability.");
                    b.statement("state.reachable = resolveReachable()");
                    b.lineComment("The exception dispatch logic pushes the exception onto the stack.");
                    b.statement("state.currentStackHeight = state.currentStackHeight + 1");
                    b.statement("state.updateMaxStackHeight(state.currentStackHeight)");
                    b.end(); // if
                    b.statement("break");
                }
                default -> {
                    if (op.isCustomVariadic()) {
                        // Before emitting a variadic instruction, we need to emit instructions
                        // to merge all of the operands on the stack into one array.
                        if (op.instruction().signature.dynamicOperandCount() == 1) {
                            // only argument is variadic
                            b.startDeclaration(type(int.class), "createVariadicBci").startCall("doEmitVariadicBeforeChild");
                            if (model.maximumVariadicOffset > 0) {
                                b.string(op.variadicOffset);
                            }
                            b.string("childIndex");
                            b.end().end();
                            b.startIf().string("createVariadicBci != -1").end().startBlock();

                            b.tree(operationStack.write(op, operationFields.createVariadicBci, "createVariadicBci"));
                            b.end();
                        } else {
                            b.startIf().string("childIndex >= " + (op.instruction().signature.dynamicOperandCount() - 1)).end().startBlock();
                            b.startDeclaration(type(int.class), "createVariadicBci").startCall("doEmitVariadicBeforeChild");
                            if (model.maximumVariadicOffset > 0) {
                                b.string(op.variadicOffset);
                            }
                            b.string("childIndex - " + (op.instruction().signature.dynamicOperandCount() - 1));
                            b.end().end();
                            b.startIf().string("createVariadicBci != -1").end().startBlock();
                            b.tree(operationStack.write(op, operationFields.createVariadicBci, "createVariadicBci"));
                            b.end();
                            b.end();
                        }

                        b.statement("break");
                    } else {
                        b.statement("break");
                    }
                }
            }
        });
        CodeTreeBuilder b = p;
        b.startIf().string("operationSp == 0").end().startBlock();
        b.statement("return");
        b.end();

        b.declaration(operationStack.asType(), "operation", "state.operationStack[operationSp - 1]");
        b.statement("int childIndex = operation.childCount");

        b.startSwitch().string("operation.operation").end().startBlock();
        for (var group : caseGrouping.entrySet()) {
            EqualityCodeTree key = group.getKey();
            for (OperationModel op : group.getValue()) {
                b.startCase().tree(parent.createOperationConstant(op)).end();
            }
            b.startBlock();
            b.tree(key.getTree());
            b.end();
        }
        b.caseDefault();
        b.startCaseBlock();
        BytecodeRootNodeElement.emitThrowAssertionError(b, "\"beforeChild should not be called on an operation with no children.\"");
        b.end();
        b.end(); // switch

        return ex;
    }

    private void emitCloseSourceSection(CodeTreeBuilder b, OperationModel sourceSectionOperation, String operationName) {
        if (sourceSectionOperation == model.sourceSectionPrefixOperation) {
            emitPrefixSourceInfo(b, operationName, operationStack.read(sourceSectionOperation, operationName, operationFields.startBci), "state.bci");
        } else if (sourceSectionOperation == model.sourceSectionSuffixOperation) {
            emitUnresolvedSuffixSourceInfo(b, operationName,
                            operationStack.read(sourceSectionOperation, operationName, operationFields.startBci), "state.bci", UNINIT);
        } else {
            throw new AssertionError("Expected a source section operation.");
        }
    }

    private void emitPrefixSourceInfo(CodeTreeBuilder b, String operationName, String startBci, String endBci) {
        OperationModel operation = model.sourceSectionPrefixOperation;
        b.startStatement().startCall("state.doEmitSourceInfo");
        b.string(operationStack.read(operation, operationName, operationFields.sourceIndex));
        b.string(startBci);
        b.string(endBci);
        for (OperationField attr : operationFields.sourceSectionPrefixAttrs) {
            b.string(operationStack.read(operation, operationName, attr));
        }
        b.string(operationStack.read(operation, operationName, operationFields.sourceSectionTag));
        b.string(operationStack.read(operation, operationName, operationFields.sourceSectionRootIndex));
        b.string(operationName + ".sequenceNumber");
        b.end(2);
    }

    private void emitUnresolvedSuffixSourceInfo(CodeTreeBuilder b, String operationName, String startBci, String endBci, String patchNodeId) {
        OperationModel operation = model.sourceSectionSuffixOperation;
        b.startAssign("int sourceTablePatchIndex").startCall("state.doEmitSourceInfo");
        b.string(operationStack.read(operation, operationName, operationFields.sourceIndex));
        b.string(startBci);
        b.string(endBci);
        b.string(operationStack.read(operation, operationName, operationFields.sourceSectionSuffixNodeId));
        b.string(operationStack.read(operation, operationName, operationFields.sourceSectionSuffixPatchIndex));
        for (int i = 2; i < SourceInfoTable.NUM_ATTRIBUTES; i++) {
            // pad remaining attributes
            b.variable(parent.sourceInfoTable.unspecifiedAttribute);
        }
        b.variable(builderSourceInfoTable.sourceSectionSuffixTag);
        b.string(operationStack.read(operation, operationName, operationFields.sourceSectionRootIndex));
        b.string(operationName + ".sequenceNumber");
        b.end(2);

        b.startIf().string("sourceTablePatchIndex != -1").end().startBlock();
        b.tree(operationStack.write(operation, operationName, operationFields.sourceSectionSuffixNodeId, patchNodeId));
        b.tree(operationStack.write(operation, operationName, operationFields.sourceSectionSuffixPatchIndex, "sourceTablePatchIndex"));
        b.end();
    }

    private void buildEmitBooleanConverterInstruction(CodeTreeBuilder b, InstructionModel shortCircuitInstruction, String emittedBciLocal) {
        InstructionModel booleanConverter = shortCircuitInstruction.shortCircuitModel.booleanConverterInstruction();

        List<InstructionImmediate> immediates = booleanConverter.getImmediates();
        String[] args = new String[immediates.size()];
        for (int i = 0; i < args.length; i++) {
            InstructionImmediate immediate = immediates.get(i);
            if (immediate.dynamic()) {
                args[i] = ElementUtils.defaultValue(immediate.encoding().width().toType(context));
                continue;
            }
            args[i] = switch (immediate.kind()) {
                case RELATIVE_BYTECODE_INDEX -> {
                    if (shortCircuitInstruction.shortCircuitModel.producesBoolean()) {
                        b.statement("int childBci = ", operationStack.read(shortCircuitInstruction.operation, operationFields.childBci));
                    } else {
                        b.lineComment("Boxing elimination not supported for converter operations if the value is returned.");
                        b.statement("int childBci = -1");
                    }

                    yield encodeRelativeBytecodeIndexArgument("childBci");
                }
                case NODE_PROFILE -> "state.allocateNode()";
                default -> throw new AssertionError(String.format("Boolean converter instruction had unexpected encoding: %s", immediates));
            };
        }
        buildEmitInstruction(b, emittedBciLocal, booleanConverter, args);
    }

    private CodeExecutableElement createAfterChild() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "afterChild");
        ex.addParameter(new CodeVariableElement(type(int.class), "operationSp"));
        ex.addParameter(new CodeVariableElement(type(int.class), "operationCode"));
        ex.addParameter(new CodeVariableElement(type(boolean.class), "producedValue"));
        if (model.usesBoxingElimination()) {
            ex.addParameter(new CodeVariableElement(type(int.class), "childBci"));
        }
        CodeTreeBuilder p = ex.createBuilder();

        Map<EqualityCodeTree, List<OperationModel>> caseGrouping = EqualityCodeTree.group(p, model.getOperationsWithChildren(), (OperationModel op, CodeTreeBuilder b) -> {
            if (op.forwardsChildResult()) {
                b.tree(operationStack.write(op, operationFields.producedValue, "producedValue"));
                if (model.usesBoxingElimination()) {
                    b.tree(operationStack.write(op, operationFields.childBci, "childBci"));
                }
                b.statement("break");
                return;
            } else if (op.kind != OperationKind.ROOT && !op.isSourceOnly()) {
                // Check non-void children are value-producing and pop any results of void children.
                List<Integer> valueChildren = new ArrayList<>();
                List<Integer> nonValueChildren = new ArrayList<>();
                for (int i = 0; i < op.dynamicOperands.length; i++) {
                    if (!op.dynamicOperands[i].voidAllowed()) {
                        valueChildren.add(i);
                    } else {
                        nonValueChildren.add(i);
                    }
                }
                if (nonValueChildren.isEmpty()) {
                    // Simplification: each child should be value producing.
                    b.startIf().string("!producedValue").end().startBlock();
                    b.startThrow().startCall("state.failState");
                    b.doubleQuote("Operation %s expected a value-producing child at position %s, but a void one was provided.");
                    b.startStaticCall(parent.operationsElement.asType(), "getName").string("operation.operation").end();
                    b.string("childIndex");
                    b.end().end(); // throw, call
                    b.end(); // if
                } else if (valueChildren.isEmpty()) {
                    // Simplification: each child should not be value producing.
                    b.startIf().string("producedValue").end().startBlock();
                    buildEmitInstruction(b, null, model.popInstruction, emitPopArguments("childBci"));
                    b.end();
                } else {
                    // Otherwise, partition by value/not value producing.
                    b.startIf();
                    b.string("(");
                    for (int i = 0; i < valueChildren.size(); i++) {
                        if (i != 0) {
                            b.string(" || ");
                        }
                        String operator = (op.isVariadic && valueChildren.get(i) == op.dynamicOperands.length - 1) ? ">=" : "==";
                        b.string("childIndex " + operator + " " + valueChildren.get(i));
                    }
                    b.string(") && !producedValue");
                    b.end().startBlock();

                    b.startThrow().startCall("state.failState");
                    b.doubleQuote("Operation %s expected a value-producing child at position %s, but a void one was provided.");
                    b.startStaticCall(parent.operationsElement.asType(), "getName").string("operation.operation").end();
                    b.string("childIndex");
                    b.end().end(); // throw, call
                    b.end(); // block

                    b.startElseIf();
                    b.string("(");
                    for (int i = 0; i < nonValueChildren.size(); i++) {
                        if (i != 0) {
                            b.string(" || ");
                        }
                        String operator;
                        if (op.isVariadic && nonValueChildren.get(i) == op.dynamicOperands.length - 1) {
                            operator = ">=";
                        } else {
                            operator = "==";
                        }
                        b.string("childIndex " + operator + " " + nonValueChildren.get(i));
                    }
                    b.string(") && producedValue");
                    b.end().startBlock();
                    buildEmitInstruction(b, null, model.popInstruction, emitPopArguments("childBci"));
                    b.end();
                }
            }

            switch (op.kind) {
                case RETURN:
                    if (model.usesBoxingElimination()) {
                        b.tree(operationStack.write(op, operationFields.childBci, "childBci"));
                    }
                    break;
                case IF_THEN:
                    b.startIf().string("childIndex == 0").end().startBlock();

                    buildEmitInstruction(b, "branchFalseBci", model.branchFalseInstruction, emitBranchFalseArguments(model.branchFalseInstruction));
                    b.startIf().string("branchFalseBci != -1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.falseBranchFixupBci,
                                    "branchFalseBci + " + model.branchFalseInstruction.findImmediate(ImmediateKind.BYTECODE_INDEX, "branch_target").offset()));
                    emitRequestLeaderBci(b, "start of then block");
                    b.end();

                    b.end().startElseBlock();
                    emitPatchBranchFixupBci(b, op, operationFields.falseBranchFixupBci, "if/then merge point");
                    b.end();
                    break;
                case IF_THEN_ELSE:
                    b.startIf().string("childIndex == 0").end().startBlock();
                    buildEmitInstruction(b, "branchFalseBci", model.branchFalseInstruction, emitBranchFalseArguments(model.branchFalseInstruction));
                    b.startIf().string("branchFalseBci != -1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.falseBranchFixupBci,
                                    "branchFalseBci + " + model.branchFalseInstruction.findImmediate(ImmediateKind.BYTECODE_INDEX, "branch_target").offset()));
                    emitRequestLeaderBci(b, "start of then block");
                    b.end();
                    b.end().startElseIf().string("childIndex == 1").end().startBlock();
                    buildEmitInstruction(b, "branchBci", model.branchInstruction, new String[]{UNINIT});
                    b.startIf().string("branchBci != -1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.endBranchFixupBci, "branchBci + " + model.branchInstruction.getImmediate(ImmediateKind.BYTECODE_INDEX).offset()));
                    b.end();
                    emitPatchBranchFixupBci(b, op, operationFields.falseBranchFixupBci, "start of else block");
                    b.end().startElseBlock();
                    emitPatchBranchFixupBci(b, op, operationFields.endBranchFixupBci, "if/else merge point");
                    b.end();
                    break;
                case CONDITIONAL:
                    b.startIf().string("childIndex == 0").end().startBlock();
                    if (model.usesBoxingElimination()) {
                        buildEmitInstruction(b, null, model.dupInstruction);
                    }
                    buildEmitInstruction(b, "branchFalseBci", model.branchFalseInstruction, emitBranchFalseArguments(model.branchFalseInstruction));
                    b.startIf().string("branchFalseBci != -1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.falseBranchFixupBci,
                                    "branchFalseBci + " + model.branchFalseInstruction.findImmediate(ImmediateKind.BYTECODE_INDEX, "branch_target").offset()));
                    emitRequestLeaderBci(b, "start of true block");
                    b.end();

                    b.end().startElseIf().string("childIndex == 1").end().startBlock();
                    if (model.usesBoxingElimination()) {
                        b.tree(operationStack.write(op, operationFields.getChildBci(0, false), "childBci"));
                    }
                    buildEmitInstruction(b, "branchBci", model.branchInstruction, new String[]{UNINIT});
                    b.startIf().string("branchBci != -1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.endBranchFixupBci, "branchBci + " + model.branchInstruction.getImmediate(ImmediateKind.BYTECODE_INDEX).offset()));
                    b.end();
                    // we have to adjust the stack for the third child
                    b.statement("state.currentStackHeight -= 1");

                    emitPatchBranchFixupBci(b, op, operationFields.falseBranchFixupBci, "start of false block");
                    b.end().startElseBlock();
                    if (model.usesBoxingElimination()) {
                        b.tree(operationStack.write(op, operationFields.getChildBci(1, false), "childBci"));
                    }
                    emitPatchBranchFixupBci(b, op, operationFields.endBranchFixupBci, "conditional merge point");
                    b.end();
                    break;
                case WHILE:
                    InstructionImmediate branchTarget = model.branchFalseInstruction.findImmediate(ImmediateKind.BYTECODE_INDEX, "branch_target");
                    b.startIf().string("childIndex == 0").end().startBlock();
                    buildEmitInstruction(b, "branchFalseBci", model.branchFalseInstruction, emitBranchFalseArguments(model.branchFalseInstruction));
                    b.startIf().string("branchFalseBci != -1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.endBranchFixupBci, "branchFalseBci + " + branchTarget.offset()));
                    emitRequestLeaderBci(b, "start of while body");
                    b.end();
                    b.end().startElseBlock();
                    b.statement("int toUpdate = ", operationStack.read(op, operationFields.endBranchFixupBci));
                    /**
                     * To emit a branch.backward, we need the branch profile from the branch.false
                     * instruction. Since we have the offset of the branch target (toUpdate) we can
                     * obtain the branch profile with a bit of offset math.
                     */
                    InstructionImmediate branchProfile = model.branchFalseInstruction.findImmediate(ImmediateKind.BRANCH_PROFILE, "branch_profile");
                    int offset = branchProfile.offset() - branchTarget.offset();
                    if (ImmediateKind.BRANCH_PROFILE.width != ImmediateWidth.INT) {
                        throw new AssertionError("branch profile width changed");
                    }
                    String readBranchProfile = BytecodeRootNodeElement.readInt("state.bc", "toUpdate + " + offset + " /* loop branch profile */");
                    buildEmitInstruction(b, null, model.branchBackwardInstruction,
                                    new String[]{operationStack.read(op, operationFields.whileStartBci), "toUpdate != " + UNINIT + " ? " + readBranchProfile + " : -1"});
                    b.startIf().string("toUpdate != ", UNINIT).end().startBlock();
                    b.statement(BytecodeRootNodeElement.writeInt("state.bc", "toUpdate", requestLeaderBci("while loop exit")));
                    b.end();
                    b.end();
                    break;
                case TRY_CATCH:
                    b.startIf().string("childIndex == 0").end().startBlock();
                    b.declaration(type(int.class), "tryEndBci", "state.bci");
                    buildEmitInstruction(b, "branchBci", model.branchInstruction, new String[]{UNINIT});
                    b.startIf().string("branchBci != -1").end().startBlock();
                    b.tree(operationStack.write(op, operationFields.endBranchFixupBci, "branchBci + " + model.branchInstruction.getImmediate(ImmediateKind.BYTECODE_INDEX).offset()));
                    b.end();

                    b.startIf().string(operationStack.read(op, operationFields.operationReachable)).end().startBlock();
                    b.declaration(type(int.class), "handlerSp", "state.currentStackHeight + 1");
                    b.startDeclaration(type(int.class), "handlerBci");
                    b.string(requestLeaderBci("start of catch block"));
                    b.end();
                    b.startStatement().startCall("state.patchHandlerTable");
                    b.string(operationStack.read(op, operationFields.extraTableEntriesStart));
                    b.string(operationStack.read(op, operationFields.extraTableEntriesEnd));
                    b.string(operationStack.read(op, operationFields.handlerId));
                    b.string("HANDLER_CATCH");
                    b.string("handlerBci");
                    b.string("handlerSp");
                    b.end(2);
                    b.statement(doCreateExceptionHandler(operationStack.read(op, operationFields.tryStartBci), "tryEndBci", "HANDLER_CATCH", "handlerBci", "handlerSp"));

                    b.end(); // if operationReachable
                    b.end();

                    b.startElseIf().string("childIndex == 1").end().startBlock();
                    b.lineComment("pop the exception");
                    buildEmitInstruction(b, null, model.popInstruction, emitPopArguments("-1"));
                    emitPatchBranchFixupBci(b, op, operationFields.endBranchFixupBci, "try/catch merge point");
                    b.end();
                    break;
                case TRY_CATCH_OTHERWISE:
                    b.startIf().string("childIndex == 0").end().startBlock();
                    emitFinallyHandlersAfterTry(b, op);
                    b.end().startElseBlock();
                    b.lineComment("pop the exception");
                    buildEmitInstruction(b, null, model.popInstruction, emitPopArguments("-1"));
                    emitPatchBranchFixupBci(b, op, operationFields.endBranchFixupBci, "otherwise handler branch target");
                    b.end();
                    break;
                case STORE_LOCAL:
                case STORE_LOCAL_MATERIALIZED:
                    if (model.usesBoxingElimination()) {
                        b.tree(operationStack.write(op, operationFields.childBci, "childBci"));
                    } else {
                        // no operand to encode
                    }
                    break;
                case SOURCE:
                    b.startStatement().startCall("afterChild");
                    b.string("operationSp - 1");
                    b.string("operationCode");
                    b.string("producedValue");
                    if (model.usesBoxingElimination()) {
                        b.string("childBci");
                    }
                    b.end(2);
                    break;
                case SOURCE_SECTION:
                    emitCloseSourceSection(b, op, "operation");
                    b.startStatement().startCall("afterChild");
                    b.string("operationSp - 1");
                    b.string("operationCode");
                    b.string("producedValue");
                    if (model.usesBoxingElimination()) {
                        b.string("childBci");
                    }
                    b.end(2);
                    b.tree(operationStack.write(op, "operation", operationFields.startBci, "state.bci"));
                    break;
                case CUSTOM:
                case CUSTOM_YIELD:
                case CUSTOM_RETURN:
                case CUSTOM_INSTRUMENTATION:
                    boolean elseIf = false;

                    for (Operand operand : op.instructions.getFirst().signature.dynamicOperands()) {
                        if (needsChildBciOperationField(op, operand)) {
                            elseIf = b.startIf(elseIf);
                            b.string("childIndex == " + operand.dynamicIndex()).end().startBlock();

                            b.tree(operationStack.write(op, operationFields.getChildBci(operand.dynamicIndex(), false), "childBci"));
                            b.end();
                        }
                    }

                    if (op.isVariadic && model.hasVariadicReturn) {
                        if (op.instruction().signature.dynamicOperandCount() > 1) {
                            b.startIf().string("childIndex > ").string(op.instruction().signature.dynamicOperandCount() - 2).end().startBlock();
                        }

                        b.startIf().string("isVariadicReturn(operationCode)").end().startBlock();

                        b.declaration(type(int[].class), "variadicReturnIndices", operationStack.read(op, operationFields.variadicReturnIndices));
                        b.declaration(type(int.class), "numVariadicReturnIndices", operationStack.read(op, operationFields.numVariadicReturnIndices));

                        b.startIf().string("numVariadicReturnIndices >= variadicReturnIndices.length").end().startBlock();
                        b.startAssign("variadicReturnIndices").startStaticCall(type(Arrays.class), "copyOf").string("variadicReturnIndices").string(
                                        "variadicReturnIndices.length * 2").end().end();
                        b.tree(operationStack.write(op, operationFields.variadicReturnIndices, "variadicReturnIndices"));
                        b.end();
                        if (op.instruction().signature.dynamicOperandCount() > 1) {
                            b.statement("variadicReturnIndices[numVariadicReturnIndices] = childIndex - " + (op.instruction().signature.dynamicOperandCount() - 1));
                        } else {
                            b.statement("variadicReturnIndices[numVariadicReturnIndices] = childIndex");
                        }
                        b.tree(operationStack.write(op, operationFields.numVariadicReturnIndices, "numVariadicReturnIndices + 1"));

                        b.end(); // if isVariadicReturn

                        if (op.instruction().signature.dynamicOperandCount() > 1) {
                            b.end();
                        }
                    }

                    break;
                case CUSTOM_SHORT_CIRCUIT:
                    if (model.usesBoxingElimination()) {
                        b.tree(operationStack.write(op, operationFields.childBci, "childBci"));
                    }
                    break;
            }
            b.statement("break");
        });
        CodeTreeBuilder b = p;
        b.startIf().string("operationSp == 0").end().startBlock();
        b.statement("return");
        b.end();

        b.declaration(operationStack.asType(), "operation", "state.operationStack[operationSp - 1]");
        b.statement("int childIndex = operation.childCount");

        b.startSwitch().string("operation.operation").end().startBlock();
        for (var group : caseGrouping.entrySet()) {
            EqualityCodeTree key = group.getKey();
            for (OperationModel op : group.getValue()) {
                b.startCase().tree(parent.createOperationConstant(op)).end();
            }
            b.startBlock();
            b.tree(key.getTree());
            b.end();
        }
        b.end(); // switch

        b.statement("operation.childCount = childIndex + 1");

        return ex;
    }

    private static String[] emitShortCircuitArguments(InstructionModel instruction) {
        List<InstructionImmediate> immedates = instruction.getImmediates();
        String[] branchArguments = new String[immedates.size()];
        for (int index = 0; index < branchArguments.length; index++) {
            InstructionImmediate immediate = immedates.get(index);
            branchArguments[index] = switch (immediate.kind()) {
                case BYTECODE_INDEX -> UNINIT;
                case BRANCH_PROFILE -> "state.allocateBranchProfile()";
                default -> throw new AssertionError("Unexpected immediate: " + immediate);
            };
        }
        return branchArguments;
    }

    private static String[] emitBranchFalseArguments(InstructionModel instruction) {
        List<InstructionImmediate> immediates = instruction.getImmediates();
        String[] branchArguments = new String[immediates.size()];
        for (int index = 0; index < branchArguments.length; index++) {
            InstructionImmediate immediate = immediates.get(index);
            branchArguments[index] = switch (immediate.kind()) {
                case BYTECODE_INDEX -> {
                    if (index != 0) {
                        throw new AssertionError("branch target should be first");
                    } else {
                        yield UNINIT;
                    }
                }
                case RELATIVE_BYTECODE_INDEX -> encodeRelativeBytecodeIndexArgument("childBci");
                case BRANCH_PROFILE -> "state.allocateBranchProfile()";
                default -> throw new AssertionError("Unexpected immediate: " + immediate);
            };
        }
        return branchArguments;
    }

    private String[] emitMergeConditionalArguments(InstructionModel instr) {
        List<InstructionImmediate> immediates = instr.getImmediates();
        String[] branchArguments = new String[immediates.size()];
        for (int index = 0; index < branchArguments.length; index++) {
            InstructionImmediate immediate = immediates.get(index);
            branchArguments[index] = switch (immediate.kind()) {
                case RELATIVE_BYTECODE_INDEX -> {
                    String readChildBci = operationStack.read(instr.operation, operationFields.getChildBci(index, false));
                    if (index == 0) {
                        readChildBci = operationStack.read(instr.operation, operationFields.thenReachable) + " ? " + readChildBci + " : -1";
                    } else {
                        readChildBci = operationStack.read(instr.operation, operationFields.elseReachable) + " ? " + readChildBci + " : -1";
                    }
                    yield encodeRelativeBytecodeIndexArgument(readChildBci);
                }
                default -> throw new AssertionError("Unexpected immediate: " + immediate);
            };
        }
        return branchArguments;
    }

    private String[] emitPopArguments(String childBciName) {
        List<InstructionImmediate> immediates = model.popInstruction.getImmediates();
        String[] branchArguments = new String[immediates.size()];
        for (int index = 0; index < branchArguments.length; index++) {
            InstructionImmediate immediate = immediates.get(index);
            branchArguments[index] = switch (immediate.kind()) {
                case RELATIVE_BYTECODE_INDEX -> encodeRelativeBytecodeIndexArgument(childBciName);
                default -> throw new AssertionError("Unexpected immediate: " + immediate);
            };
        }
        return branchArguments;
    }

    private static String getChildBciName(int childIndex) {
        return "child" + childIndex + "Bci";
    }

    private static String encodeRelativeBytecodeIndexArgument(String childBciExpression) {
        return "encodeRelativeBytecodeIndex(" + childBciExpression + ", " + "state.bci" + ")";
    }

    private CodeExecutableElement createSafeCastShort() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE, STATIC), type(short.class), "safeCastShort");
        ex.addParameter(new CodeVariableElement(type(int.class), "num"));
        CodeTreeBuilder b = ex.createBuilder();
        b.startIf().string("Short.MIN_VALUE <= num && num <= Short.MAX_VALUE").end().startBlock();
        b.startReturn().string("(short) num").end();
        b.end();
        emitThrowEncodingException(b, "\"Value \" + num + \" cannot be encoded as a short.\"");
        return ex;
    }

    private CodeExecutableElement createSafeCastUnsignedShort() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE, STATIC), type(short.class), "safeCastUnsignedShort");
        ex.addParameter(new CodeVariableElement(type(int.class), "num"));
        CodeTreeBuilder b = ex.createBuilder();
        b.startIf().string("0 <= num && num <= 0xffff").end().startBlock();
        b.startReturn().string("(short) num").end();
        b.end();
        emitThrowEncodingException(b, "\"Value \" + num + \" cannot be encoded as an unsigned short.\"");
        return ex;
    }

    private CodeExecutableElement createEncodeRelativeBytecodeIndex() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(byte.class), "encodeRelativeBytecodeIndex");
        ex.addParameter(new CodeVariableElement(type(int.class), "childBci"));
        ex.addParameter(new CodeVariableElement(type(int.class), "parentBci"));
        CodeTreeBuilder b = ex.createBuilder();

        b.startIf().string("childBci == -1 || !state.reachable").end().startBlock();
        b.startReturn().string("(byte) 0xff").end();
        b.end();

        b.declaration(type(int.class), "delta", "parentBci - childBci");

        if (model.enableInstructionTracing) {
            b.lineComment("account for trace.instruction");
            b.statement("delta += (" + parent.configEncoder.checkInstructionTracingEnabled("state.instrumentations") + " ? " + model.traceInstruction.getInstructionLength() + " : 0)");
        }

        b.startAssert().string("delta > 0").end();
        b.startAssert().string("(delta & 1) == 0").end();
        b.declaration(type(int.class), "shortDelta", "delta >> 1");
        b.startIf().string("0 <= shortDelta && shortDelta < 0xff").end().startBlock();
        b.startReturn().string("(byte) shortDelta").end();
        b.end();
        b.startReturn().string("(byte) 0xff").end();
        return ex;
    }

    private CodeExecutableElement createCheckOverflowShort() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE, STATIC), type(short.class), "checkOverflowShort");
        ex.addParameter(new CodeVariableElement(type(short.class), "num"));
        ex.addParameter(new CodeVariableElement(context.getDeclaredType(String.class), "valueName"));
        CodeTreeBuilder b = ex.createBuilder();
        b.startIf().string("num < 0").end().startBlock();
        emitThrowEncodingException(b, "valueName + \" overflowed.\"");
        b.end();
        b.statement("return num");

        return ex;
    }

    private CodeExecutableElement createCheckOverflowInt() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE, STATIC), type(int.class), "checkOverflowInt");
        ex.addParameter(new CodeVariableElement(type(int.class), "num"));
        ex.addParameter(new CodeVariableElement(context.getDeclaredType(String.class), "valueName"));
        CodeTreeBuilder b = ex.createBuilder();
        b.startIf().string("num < 0").end().startBlock();
        emitThrowEncodingException(b, "valueName + \" overflowed.\"");
        b.end();
        b.statement("return num");

        return ex;
    }

    private CodeExecutableElement createCheckBci() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE, STATIC), type(int.class), "checkBci");
        ex.addParameter(new CodeVariableElement(type(int.class), "newBci"));
        CodeTreeBuilder b = ex.createBuilder();
        b.startReturn().startCall("checkOverflowInt");
        b.string("newBci");
        b.doubleQuote("Bytecode index");
        b.end(2);
        return ex;
    }

    private CodeExecutableElement createDoEmitVariadicEnd() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "doEmitVariadicEnd");
        if (model.maximumVariadicOffset > 0) {
            ex.addParameter(new CodeVariableElement(type(int.class), "offset"));
        }
        ex.addParameter(new CodeVariableElement(type(int.class), "count"));
        if (model.hasVariadicReturn) {
            ex.addParameter(new CodeVariableElement(type(int[].class), "dynamicArguments"));
            ex.addParameter(new CodeVariableElement(type(int.class), "dynamicArgumentsLength"));
        }

        CodeTreeBuilder b = ex.createBuilder();

        if (model.maximumVariadicOffset == 0) {
            b.declaration(type(int.class), "offset", "0");
        }

        if (model.hasVariadicReturn) {
            b.declaration(type(int.class), "mergeCount", "0");
            b.startIf().string("dynamicArgumentsLength > 0").end().startBlock();
            b.startFor().string("int i = dynamicArgumentsLength - 1; i >= 0; i--").end().startBlock();
            b.startIf().string("mergeCount < count && dynamicArguments[i] == count - 1 - mergeCount").end().startBlock();
            b.statement("mergeCount++");
            b.end().startElseBlock();
            b.statement("break");
            b.end(); // else block
            b.end(); // for
            b.end(); // if dynamicArguments != null
        }

        b.startIf().string("offset == 0 && count == 0").end().startBlock();
        if (model.hasVariadicReturn) {
            b.statement("assert dynamicArgumentsLength == 0");
        }
        buildEmitInstruction(b, null, model.emptyVariadicInstruction);

        b.end().startElseIf().string("count <= VARIADIC_STACK_LIMIT").end().startBlock();

        if (model.hasVariadicReturn) {
            b.startIf().string("offset == 0 && count == 1 && mergeCount == 1").end().startBlock();
            b.lineComment("pass dynamic variadics directly");
            b.returnDefault();
            b.end();
        }

        buildEmitInstructionWithStackEffect(b, null, true, model.createVariadicInstruction, "-count + 1", createCreateVariadicArguments("offset", "(short)count", "(short)mergeCount"));

        b.end().startElseBlock();

        b.declaration(type(int.class), "stackCount", "count % VARIADIC_STACK_LIMIT");
        b.startIf().string("stackCount == 0").end().startBlock();
        b.statement("stackCount = VARIADIC_STACK_LIMIT");
        b.end();

        if (model.hasVariadicReturn) {
            b.startIf().string("mergeCount > stackCount").end().startBlock();
            b.lineComment("if we can't merge in one go, splat is almost always more efficient");
            b.statement("mergeCount = 0");
            b.end();
        }

        buildEmitInstructionWithStackEffect(b, null, true, model.loadVariadicInstruction, "-stackCount",
                        createLoadVariadicArguments("offset + count - stackCount", "(short)(stackCount)", "(short)mergeCount"));

        if (model.hasVariadicReturn) {
            b.end();
        }

        b.end();

        if (model.hasVariadicReturn) {
            b.startIf().string("dynamicArgumentsLength > 0").end().startBlock();
            b.declaration(type(int.class), "prev", "-1");
            b.declaration(type(int.class), "length", "0");
            b.startFor().string("int i = dynamicArgumentsLength - 1 - mergeCount; i >= 0; i--").end().startBlock();
            b.declaration(type(int.class), "index", "dynamicArguments[i]");

            b.startIf().string("prev == -1 ").end().startBlock();
            b.lineComment("first element");
            b.statement("length++");
            b.end().startElseIf().string("prev == index + 1").end().startBlock();
            b.lineComment("continuous range");
            b.statement("length++");
            b.end().startElseBlock();
            b.lineComment("range not continuous");
            buildEmitInstruction(b, null, model.splatVariadicInstruction, "offset + prev", "length");
            b.statement("length = 1");
            b.end();
            b.statement("prev = index");

            b.end();
            b.startIf().string("length > 0").end().startBlock();
            b.lineComment("emit last range");
            b.statement("assert prev != -1");
            buildEmitInstruction(b, null, model.splatVariadicInstruction, "offset + prev", "length");
            b.end();

            b.end(); // dynamicArguments != null
        }

        return ex;
    }

    private static String formatBciOffset(String base, int offset) {
        if (offset == 0) {
            return base;
        } else if (offset < 0) {
            return base + " - " + (-offset);
        } else {
            return base + " + " + offset;
        }
    }

    private CodeExecutableElement createDoEmitVariadicBeforeChild() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "doEmitVariadicBeforeChild");
        BytecodeRootNodeElement.addJavadoc(ex, List.of(
                        "Emits variadic merge instructions before a child.",
                        "Returns the bci of a pending create.variadic instruction whose count must be patched, or -1 if no patch is needed."));

        if (model.maximumVariadicOffset > 0) {
            ex.addParameter(new CodeVariableElement(type(int.class), "offset"));
        }
        ex.addParameter(new CodeVariableElement(type(int.class), "count"));

        CodeTreeBuilder b = ex.createBuilder();
        b.startIf().string("count == 0").end().startBlock();
        b.startReturn().string("-1").end();
        b.end();

        b.declaration(type(int.class), "stackCount", "count % VARIADIC_STACK_LIMIT");
        b.startIf().string("stackCount != 0").end().startBlock();
        b.lineComment("nothing to emit yet");
        b.startReturn().string("-1").end();
        b.end();

        b.startIf().string("count <= VARIADIC_STACK_LIMIT").end().startBlock();
        buildEmitInstructionWithStackEffect(b, "createVariadicBci", true, model.createVariadicInstruction, "-VARIADIC_STACK_LIMIT + 1",
                        createCreateVariadicArguments("offset", "VARIADIC_STACK_LIMIT", "(short) 0"));
        b.startReturn().string("createVariadicBci").end();
        b.end().startElseBlock();
        String offset;
        if (model.maximumVariadicOffset > 0) {
            offset = "offset + count - VARIADIC_STACK_LIMIT";
        } else {
            offset = "count - VARIADIC_STACK_LIMIT";
        }
        buildEmitInstructionWithStackEffect(b, null, true, model.loadVariadicInstruction, "-VARIADIC_STACK_LIMIT",
                        createLoadVariadicArguments(offset, "(short)VARIADIC_STACK_LIMIT", "(short) 0"));
        b.startReturn().string("-1").end();
        b.end();

        return ex;
    }

    private CodeExecutableElement createIsVariadicReturn() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(boolean.class), "isVariadicReturn");
        ex.addParameter(new CodeVariableElement(type(int.class), "op"));

        CodeTreeBuilder b = ex.createBuilder();
        b.startSwitch().string("op").end().startBlock();

        for (OperationModel op : model.getOperations()) {
            if (op.variadicReturn) {
                b.startCase().tree(parent.createOperationConstant(op)).end();
            }
        }
        b.startCaseBlock();
        b.returnTrue();
        b.end();

        b.end(); // switch block
        b.returnFalse();
        return ex;
    }

    private String[] createCreateVariadicArguments(String offset, String count, String mergeCount) throws AssertionError {
        List<InstructionImmediate> immediates = model.createVariadicInstruction.getImmediates();
        String[] createArguments = new String[immediates.size()];
        for (int i = 0; i < immediates.size(); i++) {
            createArguments[i] = switch (immediates.get(i).name()) {
                case "offset" -> offset;
                case "count" -> count;
                case "merge_count" -> mergeCount;
                default -> {
                    throw new AssertionError("invalid immediate " + immediates.get(i));
                }
            };
        }
        return createArguments;
    }

    private String[] createLoadVariadicArguments(String offset, String count, String mergeCount) throws AssertionError {
        List<InstructionImmediate> immediates = model.loadVariadicInstruction.getImmediates();
        String[] createArguments = new String[immediates.size()];
        for (int i = 0; i < immediates.size(); i++) {
            createArguments[i] = switch (immediates.get(i).name()) {
                case "offset" -> offset;
                case "count" -> count;
                case "merge_count" -> mergeCount;
                default -> {
                    throw new AssertionError("invalid immediate " + immediates.get(i));
                }
            };
        }
        return createArguments;
    }

    private void buildEmitInstruction(CodeTreeBuilder b, String localName, InstructionModel instr, String... arguments) {
        buildEmitInstructionWithStackEffect(b, localName, true, instr, String.valueOf(instr.getStackEffect()), arguments);
    }

    private void buildEmitInstructionWithStackEffect(CodeTreeBuilder b, String localName, boolean declareLocal, InstructionModel instr, String stackEffect, String... arguments) throws AssertionError {
        CodeExecutableElement doEmitInstruction = rootStackElement.ensureDoEmitInstructionCreated(instr);
        if (localName != null) {
            if (declareLocal) {
                b.startDeclaration(type(int.class), localName);
            } else {
                b.startAssign(localName);
            }
        } else {
            b.startStatement();
        }
        b.startCall("state", doEmitInstruction.getSimpleName().toString());
        b.tree(parent.createInstructionConstant(instr));
        b.string(stackEffect);
        int argumentsLength = arguments != null ? arguments.length : 0;
        List<InstructionImmediate> immediates = instr.getEncodedImmediates();
        if (argumentsLength != immediates.size()) {
            throw new AssertionError(
                            "Invalid number of immediates for instruction " + instr.getName() + ". Expected " + immediates.size() + " but got " + argumentsLength + ". Immediates: " +
                                            (arguments != null ? String.join(", ", arguments) : null));
        }

        if (arguments != null) {
            for (String argument : arguments) {
                b.string(argument);
            }
        }

        b.end(2);
    }

    private CodeExecutableElement createDoEmitFinallyHandler() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(boolean.class), "doEmitFinallyHandler");
        ex.addParameter(new CodeVariableElement(operationStack.asType(), "tryFinallyData"));
        ex.addParameter(new CodeVariableElement(type(int.class), "finallyOperationSp"));

        CodeTreeBuilder b = ex.createBuilder();

        b.startAssert();
        b.string("state.operationStack[finallyOperationSp].operation", " == ").tree(parent.createOperationConstant(model.tryFinallyOperation));
        b.string(" || state.operationStack[finallyOperationSp].operation", " == ").tree(parent.createOperationConstant(model.tryCatchOtherwiseOperation));
        b.end();
        b.startAssert().string(operationStack.read(model.tryFinallyOperation, "tryFinallyData", operationFields.finallyHandlerSp), " == ", UNINIT).end();
        b.startTryBlock();
        b.tree(operationStack.write(model.tryFinallyOperation, "tryFinallyData", operationFields.finallyHandlerSp, "state.operationSp"));
        buildBegin(b, model.finallyHandlerOperation, BytecodeRootNodeElement.safeCastShort("finallyOperationSp"));
        b.statement(operationStack.read(model.tryFinallyOperation, "tryFinallyData", operationFields.finallyGenerator), ".run()");
        b.declaration(type(boolean.class), "finallyHandlerReachable", "state.peekOperation().getReachable()");
        buildEnd(b, model.finallyHandlerOperation);
        b.startReturn().string("finallyHandlerReachable").end();
        b.end().startFinallyBlock();
        b.tree(operationStack.write(model.tryFinallyOperation, "tryFinallyData", operationFields.finallyHandlerSp, UNINIT));
        b.end();

        return ex;
    }

    private CodeExecutableElement createToString() {
        CodeExecutableElement ex = GeneratorUtils.override(declaredType(Object.class), "toString");
        CodeTreeBuilder b = ex.createBuilder();

        b.startDeclaration(type(StringBuilder.class), "b").startNew(type(StringBuilder.class)).end().end();
        b.startStatement().startCall("b.append").startGroup().typeLiteral(parent.asType()).string(".getSimpleName()").end().end().end();
        b.statement("b.append('.')");
        b.startStatement().startCall("b.append").startGroup().typeLiteral(this.asType()).string(".getSimpleName()").end().end().end();
        b.startStatement().startCall("b.append").doubleQuote("[").end().end();
        b.startStatement().startCall("b.append").doubleQuote("mode=").end().end();

        boolean elseIf = false;
        if (model.enableSerialization) {
            b.startIf().string("serialization != null").end().startBlock();
            b.startStatement().startCall("b.append").doubleQuote("serializing").end().end();
            b.end();
            elseIf = true;
        }

        elseIf = b.startIf(elseIf);
        b.string("reparseReason != null").end().startBlock();
        b.startStatement().startCall("b.append").doubleQuote("reparsing").end().end();
        b.end();

        b.startElseBlock();
        b.startStatement().startCall("b.append").doubleQuote("default").end().end();
        b.end();

        b.startStatement().startCall("b.append").doubleQuote(", bytecodeIndex=").end().startCall(".append").string("state.bci").end().end();
        b.startStatement().startCall("b.append").doubleQuote(", stackPointer=").end().startCall(".append").string("state.currentStackHeight").end().end();
        b.startStatement().startCall("b.append").doubleQuote(", bytecodes=").end().startCall(".append").string("parseBytecodes").end().end();
        b.startStatement().startCall("b.append").doubleQuote(", sources=").end().startCall(".append").string("parseSources").end().end();

        if (!model.getInstrumentations().isEmpty()) {
            b.startStatement().startCall("b.append").doubleQuote(", instruments=[").end().end();
            b.declaration(type(String.class), "sep", "\"\"");
            for (CustomOperationModel customOp : model.getInstrumentations()) {
                OperationModel operation = customOp.operation;
                b.startIf().string(parent.configEncoder.checkInstrumentationEnabled("instrumentations", operation)).end().startBlock();
                b.startStatement().startCall("b.append").string("sep").end().end();
                b.startStatement().startCall("b.append").doubleQuote(operation.name).end().end();
                b.startAssign("sep").doubleQuote(",").end();
                b.end(); // block
            }
            b.startStatement().startCall("b.append").doubleQuote("]").end().end();
        }

        if (model.enableTagInstrumentation) {
            b.startStatement().startCall("b.append").doubleQuote(", tags=").end().end();
            b.declaration(type(String.class), "sepTag", "\"\"");
            b.startFor().string("Class<? extends Tag> tag : mapTagMaskToTagsArray(tags)").end().startBlock();
            b.startStatement().startCall("b.append").string("sepTag").end().end();
            b.startStatement().startCall("b.append").startStaticCall(types.Tag, "getIdentifier").string("tag").end().end().end();
            b.startAssign("sepTag").doubleQuote(",").end();
            b.end();
        }

        b.startStatement().startCall("b.append").doubleQuote(",").end().end();
        b.startStatement().startCall("b.append").string("System.lineSeparator()").end().end();
        b.startStatement().startCall("b.append").doubleQuote("  current=").end().end();
        b.startStatement().startCall("b.append").string("state.toString()").end().end();
        b.startStatement().startCall("b.append").doubleQuote("]").end().end();

        b.statement("return b.toString()");
        return ex;
    }

    /**
     * Before emitting a branch, we may need to emit instructions to "resolve" pending operations
     * (like finally handlers). We may also need to close and reopen certain bytecode ranges, like
     * exception handlers, which should not apply to those emitted instructions.
     */
    private CodeExecutableElement createBeforeEmitBranch() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "beforeEmitBranch");
        ex.addParameter(new CodeVariableElement(type(int.class), "declaringOperationSp"));
        emitStackWalksBeforeEarlyExit(ex, OperationKind.BRANCH, "branch", "declaringOperationSp + 1");
        return ex;
    }

    /**
     * Before emitting a return, we may need to emit instructions to "resolve" pending operations
     * (like finally handlers). We may also need to close and reopen certain bytecode ranges, like
     * exception handlers, which should not apply to those emitted instructions.
     */
    private List<CodeExecutableElement> createBeforeEmitReturn() {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "beforeEmitReturn");
        ex.addParameter(new CodeVariableElement(type(int.class), "parentBci"));
        if (usesBeforeEmitReturnResultStackOffset()) {
            ex.addParameter(new CodeVariableElement(type(short.class), "resultStackOffset"));
        }
        emitStackWalksBeforeEarlyExit(ex, OperationKind.RETURN, "return", "state.rootOperationSp + 1");
        ex.getBuilder().statement("return childBci");

        if (model.epilogReturn != null && model.enableTagInstrumentation && model.enableRootTagging) {
            return List.of(ex, createDoEmitEpilogReturnTableEntries("state.rootOperationSp + 1"));
        } else {
            return List.of(ex);
        }
    }

    /**
     * If {@code beforeEmitReturn} can emit instructions between the return epilog and the return, it may need to
     * emit special source/local table entries covering only the epilog instruction.
     */
    private CodeExecutableElement createDoEmitEpilogReturnTableEntries(String lowestOperationIndex) {
        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "doEmitEpilogReturnTableEntries");
        ex.addParameter(new CodeVariableElement(type(int.class), "epilogBci"));
        CodeTreeBuilder b = ex.createBuilder();
        int epilogInstructionLength = model.epilogReturn.operation.instructions.getFirst().getInstructionLength();

        // Walk source sections top-to-bottom (emit more specific sections first).
        buildOperationStackWalk(b, lowestOperationIndex, () -> {
            b.startSwitch().string("operation.operation").end().startBlock();

            b.startCase().tree(parent.createOperationConstant(model.sourceSectionPrefixOperation)).end();
            b.startBlock();
            emitPrefixSourceInfo(b, "operation", "epilogBci", "epilogBci + " + epilogInstructionLength);
            b.statement("break");
            b.end(); // case source section

            b.startCase().tree(parent.createOperationConstant(model.sourceSectionSuffixOperation)).end();
            b.startBlock();
            emitUnresolvedSuffixSourceInfo(b, "operation", "epilogBci", "epilogBci + " + epilogInstructionLength, UNINIT);
            b.statement("break");
            b.end();

            b.end(); // switch

        });

        if (model.enableBlockScoping) {
            // Walk blocks from bottom-to-top (emit locals entries in declaration order).
            buildOperationStackWalkFromBottom(b, lowestOperationIndex, () -> {
                b.startIf().string("operation.operation == ").tree(parent.createOperationConstant(model.blockOperation)).end().startBlock();
                b.startFor().string("int epilogLocalIndex = 0; epilogLocalIndex < ", operationStack.read(model.blockOperation, operationFields.numLocals), "; epilogLocalIndex++").end().startBlock();
                b.declaration(type(int.class), "prevTableIndex", operationStack.read(model.blockOperation, operationFields.locals) + "[epilogLocalIndex]");
                b.startStatement().startCall("state.doEmitLocal");
                b.string("epilogBci");
                b.string("epilogBci + " + epilogInstructionLength);
                b.string("state.locals[prevTableIndex + LOCALS_OFFSET_LOCAL_INDEX]");
                b.string("state.locals[prevTableIndex + LOCALS_OFFSET_FRAME_INDEX]");
                b.string("state.locals[prevTableIndex + LOCALS_OFFSET_NAME]");
                b.string("state.locals[prevTableIndex + LOCALS_OFFSET_INFO]");
                b.end(2);
                b.end(); // for
                b.end(); // if block
            });
        }

        return ex;
    }

    private boolean needsChildBciOperationField(OperationModel operation, Operand operand) {
        if (!model.usesBoxingElimination()) {
            return false;
        }
        if (operation.instructions.getFirst().needsChildBciForBoxingElimination(model, operand)) {
            return true;
        }

        if (operation.kind == OperationKind.CUSTOM_RETURN && operand.dynamicIndex() == operation.customModel.getResultOperandIndex()) {
            // Even if a custom return doesn't BE its parameters, the operand could be intercepted by epilog/tag instructions.
            if (model.epilogReturn != null) {
                InstructionModel returnEpilogInstruction = model.epilogReturn.operation.instructions.getFirst();
                if (returnEpilogInstruction.needsChildBciForBoxingElimination(model, returnEpilogInstruction.signature.dynamicOperands().get(0))) {
                    return true;
                }
            }
            return model.enableTagInstrumentation;
        }

        return false;
    }

    private boolean usesBeforeEmitReturnResultStackOffset() {
        return usesTagLeaveResultStackOffsetImmediate() || usesReturnEpilogResultStackOffset();
    }

    private boolean usesTagLeaveResultStackOffsetImmediate() {
        return model.enableTagInstrumentation && getFixedResultStackOffset(model.tagLeaveValueInstruction) == null;
    }

    private boolean usesReturnEpilogResultStackOffset() {
        return model.epilogReturn != null && model.epilogReturn.operation.instructions.size() > 1;
    }

    private boolean usesTagYieldResultStackOffsetImmediate() {
        return model.enableTagInstrumentation && getFixedResultStackOffset(model.tagYieldInstruction) == null;
    }

    private static FixedImmediateValue getFixedResultStackOffset(InstructionModel instruction) {
        if (instruction == null) {
            return null;
        }
        InstructionImmediate immediate = instruction.findImmediate(ImmediateKind.SHORT, "result_stack_offset");
        if (immediate == null || immediate.isEncoded()) {
            return null;
        }
        return immediate.fixedValue().orElseThrow();
    }

    private void emitBeforeEmitReturn(CodeTreeBuilder b, String parentBci, OperationModel operation, String localName) {
        if (localName == null) {
            b.startStatement();
        } else {
            b.startAssign(localName);
        }
        b.startCall("beforeEmitReturn");
        b.string(parentBci);
        if (usesBeforeEmitReturnResultStackOffset()) {
            b.string("(short) ", String.valueOf(model.getReturnResultStackOffset(operation)));
        }
        b.end();
        b.end();
    }

    private void emitDoEmitTagYield(CodeTreeBuilder b, OperationModel operation) {
        b.startStatement().startCall("doEmitTagYield");
        if (usesTagYieldResultStackOffsetImmediate()) {
            b.string("(short) ", String.valueOf(model.getYieldResultStackOffset(operation)));
        }
        b.end(2);
    }

    /**
     * Before emitting a yield, we may need to emit additional instructions for tag instrumentation.
     */
    private CodeExecutableElement createDoEmitTagYield(InstructionModel instr) {
        if (!model.enableTagInstrumentation || !model.hasYieldOperation()) {
            throw new AssertionError("cannot produce method");
        }

        String methodName = switch (instr.kind) {
            case TAG_YIELD -> "doEmitTagYield";
            case TAG_YIELD_NULL -> "doEmitTagYieldNull";
            default -> throw new AssertionError("Unexpected tag yield instruction " + instr);
        };

        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), methodName);
        boolean hasStackOffsetImmediate = instr.kind == InstructionKind.TAG_YIELD && usesTagYieldResultStackOffsetImmediate();
        if (hasStackOffsetImmediate) {
            ex.addParameter(new CodeVariableElement(type(short.class), "resultStackOffset"));
        }

        CodeTreeBuilder b = ex.createBuilder();
        b.startIf().string("tags == 0").end().startBlock();
        b.returnDefault();
        b.end();

        buildOperationStackWalk(b, () -> {
            b.startSwitch().string("operation.operation").end().startBlock();

            OperationModel op = model.findOperation(OperationKind.TAG);
            b.startCase().tree(parent.createOperationConstant(op)).end();
            b.startBlock();
            if (hasStackOffsetImmediate) {
                buildEmitInstruction(b, null, instr, operationStack.read(op, operationFields.nodeId), "resultStackOffset");
            } else {
                buildEmitInstruction(b, null, instr, operationStack.read(op, operationFields.nodeId));
            }
            b.statement("break");
            b.end(); // case tag

            b.end(); // switch
        });

        return ex;
    }

    /**
     * Before emitting a yield, we may need to emit additional instructions for tag instrumentation.
     */
    private CodeExecutableElement createDoEmitTagResume() {
        if (!model.enableTagInstrumentation || !model.hasYieldOperation()) {
            throw new AssertionError("cannot produce method");
        }

        CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "doEmitTagResume");
        CodeTreeBuilder b = ex.createBuilder();
        b.declaration(type(int.class), "tagResumeBci", "-1");

        b.startIf().string("tags == 0").end().startBlock();
        b.startReturn().string("tagResumeBci").end();
        b.end();

        buildOperationStackWalkFromBottom(b, "state.rootOperationSp", () -> {
            b.startSwitch().string("operation.operation").end().startBlock();
            OperationModel op = model.findOperation(OperationKind.TAG);
            b.startCase().tree(parent.createOperationConstant(op)).end();
            b.startBlock();
            b.startAssign("tagResumeBci").string("state.bci").end();
            buildEmitInstruction(b, null, model.tagResumeInstruction, operationStack.read(op, operationFields.nodeId));
            b.statement("break");
            b.end(); // case tag

            b.end(); // switch
        });
        b.startReturn().string("tagResumeBci").end();

        return ex;
    }

    /**
     * Generates code to walk the operation stack and emit any "exit" instructions before a
     * branch/return. Also closes and reopens bytecode ranges that should not apply to those emitted
     * instructions.
     */
    private void emitStackWalksBeforeEarlyExit(CodeExecutableElement ex, OperationKind operationKind, String friendlyInstructionName, String lowestOperationIndex) {
        BytecodeRootNodeElement.addJavadoc(ex, "Walks the operation stack, emitting instructions for any operations that need to complete before the " + friendlyInstructionName +
                        " (and fixing up bytecode ranges to exclude these instructions).");
        CodeTreeBuilder b = ex.createBuilder();

        emitUnwindBeforeEarlyExit(b, operationKind, lowestOperationIndex);
        emitRewindBeforeEarlyExit(b, operationKind, lowestOperationIndex);
    }

    /**
     * Generates code to walk the operation stack and emit exit instructions. Also closes exception
     * ranges for exception handlers where necessary.
     */
    private void emitUnwindBeforeEarlyExit(CodeTreeBuilder b, OperationKind operationKind, String lowestOperationIndex) {
        b.startJavadoc();
        b.string("Emit \"exit\" instructions for any pending operations, and close any bytecode ranges that should not apply to the emitted instructions.").newLine();
        b.end();
        if (operationKind == OperationKind.RETURN) {
            // Remember the bytecode index for boxing elimination.
            b.declaration(type(int.class), "childBci", "parentBci");
            if (model.epilogReturn != null) {
                b.declaration(type(int.class), "epilogBci", "-1");
            }
        }

        b.declaration(type(boolean.class), "needsRewind", "false");
        buildOperationStackWalk(b, lowestOperationIndex, () -> {
            b.startSwitch().string("operation.operation").end().startBlock();

            if (model.enableTagInstrumentation) {
                b.startCase().tree(parent.createOperationConstant(model.tagOperation)).end();
                b.startBlock();
                if (operationKind == OperationKind.RETURN) {
                    buildEmitInstructionWithStackEffect(b, "childBci", false, model.tagLeaveValueInstruction,
                                    String.valueOf(model.tagLeaveValueInstruction.getStackEffect()),
                                    buildTagLeaveArguments(model.tagLeaveValueInstruction, "childBci", "resultStackOffset"));
                } else {
                    if (operationKind != OperationKind.BRANCH) {
                        throw new AssertionError("unexpected operation kind used for unwind code generation.");
                    }
                    buildEmitInstruction(b, null, model.tagLeaveVoidInstruction, operationStack.read(model.tagOperation, operationFields.nodeId));
                }
                b.startStatement().tree(doCreateExceptionHandler(
                                operationStack.read(model.tagOperation, operationFields.handlerStartBci),
                                "state.bci",
                                "HANDLER_TAG_EXCEPTIONAL",
                                operationStack.read(model.tagOperation, operationFields.nodeId),
                                operationStack.read(model.tagOperation, operationFields.startStackHeight)));
                b.end();

                b.statement("needsRewind = true");
                b.statement("break");
                b.end(); // case tag
            }

            if (operationKind == OperationKind.RETURN && model.epilogReturn != null) {
                b.startCase().tree(parent.createOperationConstant(model.epilogReturn.operation)).end();
                b.startBlock();
                b.statement("epilogBci = state.bci");
                emitReturnEpilogInstruction(b, "childBci", "resultStackOffset");
                b.statement("break");
                b.end(); // case epilog
            }

            for (OperationKind finallyOpKind : List.of(OperationKind.TRY_FINALLY, OperationKind.TRY_CATCH_OTHERWISE)) {
                OperationModel op = model.findOperation(finallyOpKind);
                b.startCase().tree(parent.createOperationConstant(op)).end();
                b.startBlock();
                b.startIf().string("operation.childCount == 0 /* still in try */").end().startBlock();
                emitExtraExceptionTableEntry(b, op);
                b.statement("needsRewind = true");
                b.statement("doEmitFinallyHandler(operation, i)");
                b.end(); // if in try
                b.statement("break");
                b.end(); // case finally
            }

            OperationModel tryCatch = model.findOperation(OperationKind.TRY_CATCH);
            b.startCase().tree(parent.createOperationConstant(model.findOperation(OperationKind.TRY_CATCH))).end();
            b.startBlock();
            b.startIf().string("operation.childCount == 0 /* still in try */").end().startBlock();
            emitExtraExceptionTableEntry(b, tryCatch);
            b.statement("needsRewind = true");
            b.end(); // if in try
            b.statement("break");
            b.end(); // case trycatch

            b.startCase().tree(parent.createOperationConstant(model.sourceSectionPrefixOperation)).end();
            b.startBlock();
            emitPrefixSourceInfo(b, "operation", operationStack.read(model.sourceSectionPrefixOperation, operationFields.startBci), "state.bci");
            b.statement("needsRewind = true");
            b.statement("break");
            b.end(); // case source section

            b.startCase().tree(parent.createOperationConstant(model.sourceSectionSuffixOperation)).end();
            b.startBlock();
            emitUnresolvedSuffixSourceInfo(b, "operation",
                            operationStack.read(model.sourceSectionSuffixOperation, operationFields.startBci), "state.bci", UNINIT);
            b.statement("needsRewind = true");
            b.statement("break");
            b.end();

            if (model.enableBlockScoping) {
                b.startCase().tree(parent.createOperationConstant(model.blockOperation)).end();
                b.startBlock();
                b.declaration(type(int.class), "blockEndBci", "state.bci");
                String blockLocalTableIndices = operationStack.read(model.blockOperation, operationFields.locals);
                if (model.enableInstructionRewriting || operationKind == OperationKind.BRANCH) {
                    b.declaration(arrayOf(type(int.class)), "blockLocalTableIndices", blockLocalTableIndices);
                    blockLocalTableIndices = "blockLocalTableIndices";
                }
                b.startFor().string("int j = 0; j < ", operationStack.read(model.blockOperation, operationFields.numLocals), "; j++").end().startBlock();
                b.statement("state.locals[", blockLocalTableIndices, "[j] + LOCALS_OFFSET_END_BCI] = blockEndBci");
                if (model.enableInstructionRewriting) {
                    b.statement("state.minLocalsTableFixupIndex = Math.min(state.minLocalsTableFixupIndex, ", blockLocalTableIndices, "[j])");
                }
                if (operationKind == OperationKind.BRANCH) {
                    buildEmitInstruction(b, null, model.clearLocalInstruction,
                                    BytecodeRootNodeElement.safeCastUnsignedShort(
                                                    "state.locals[" + blockLocalTableIndices + "[j] + LOCALS_OFFSET_FRAME_INDEX]"));
                }
                b.statement("needsRewind = true");
                b.end(); // for
                b.statement("break");
                b.end(); // case block
            }

            b.end(); // switch
        });
    }

    private void emitExtraExceptionTableEntry(CodeTreeBuilder b, OperationModel op) {
        String exceptionHandlerKind = op.kind == OperationKind.TRY_FINALLY ? "HANDLER_FINALLY" : "HANDLER_CATCH";
        b.startDeclaration(type(int.class), "handlerTableIndex");
        b.string("state.doCreateExceptionHandler(", operationStack.read(op, operationFields.tryStartBci), ", state.bci, ", exceptionHandlerKind, ", -",
                        operationStack.read(op, operationFields.handlerId), ", ", UNINIT, " /* stack height */)");
        b.end();
        b.startIf().string("handlerTableIndex != ", UNINIT).end().startBlock();
        b.startIf().string(operationStack.read(op, operationFields.extraTableEntriesStart), " == ", UNINIT).end().startBlock();
        b.tree(operationStack.write(op, operationFields.extraTableEntriesStart, "handlerTableIndex"));
        b.end();
        b.tree(operationStack.write(op, operationFields.extraTableEntriesEnd, "handlerTableIndex + EXCEPTION_HANDLER_LENGTH"));
        b.end();
    }

    /**
     * Generates code to reopen bytecode ranges after "exiting" the parent operations.
     */
    private void emitRewindBeforeEarlyExit(CodeTreeBuilder b, OperationKind operationKind, String lowestOperationIndex) {
        b.startJavadoc();
        b.string("Now that all \"exit\" instructions have been emitted, reopen bytecode ranges.").newLine();
        b.end();
        b.startIf().string("needsRewind").end().startBlock();

        final String sourceAndLocalRangeStartBci;
        if (operationKind == OperationKind.RETURN && model.epilogReturn != null) {
            /*
             * When there is an epilogReturn, the instruction stream will be [..., epilogReturn, return].
             * To give epilogReturn the same source/local metadata as the return, we reopen the source/local
             * ranges using epilogBci instead of returnBci.
             *
             * Exception: if instructions are emitted between the epilog and the return, we don't want to
             * associate the metadata to the intervening instructions, so we should directly emit table
             * entries covering only the epilog, then reopen the source/local ranges using returnBci as usual.
             * At the moment, this exception only happens with tag.leave[Root].
             */
            if (model.enableTagInstrumentation && model.enableRootTagging) {
                sourceAndLocalRangeStartBci = "sourceAndLocalRangeStartBci";
                b.declaration(type(int.class), sourceAndLocalRangeStartBci);
                b.statement("assert epilogBci != -1");
                b.startIf().string("epilogBci + " + model.epilogReturn.operation.instructions.getFirst().getInstructionLength(), " == state.bci").end().startBlock();
                b.lineComment("The last instruction was the epilog.");
                b.lineComment("Reopen source/local tables with epilogBci so the epilog instruction gets precise source/local metadata.");
                b.startAssign(sourceAndLocalRangeStartBci).string("epilogBci").end();
                b.end().startElseBlock();
                b.lineComment("An instruction was emitted after the epilog, so reopening with epilogBci would associate incorrect metadata with that instruction.");
                b.lineComment("Instead, emit individual table entries covering the epilog instruction and reopen with state.bci as usual.");
                b.startStatement().startCall("doEmitEpilogReturnTableEntries").string("epilogBci").end(2);
                b.startAssign(sourceAndLocalRangeStartBci).string("state.bci").end();
                b.end();
            } else {
                b.lineComment("The last instruction was the epilog.");
                b.lineComment("Reopen source/local tables with epilogBci so the epilog instruction gets precise source/local metadata.");
                b.statement("assert epilogBci != -1");
                sourceAndLocalRangeStartBci = "epilogBci";
            }
        } else {
            // No return epilog. Reopen source/local ranges with the current bci.
            sourceAndLocalRangeStartBci = "state.bci";
        }

        buildOperationStackWalkFromBottom(b, lowestOperationIndex, () -> {
            b.startSwitch().string("operation.operation").end().startBlock();

            if (model.enableTagInstrumentation) {
                b.startCase().tree(parent.createOperationConstant(model.tagOperation)).end();
                b.startCaseBlock();
                b.tree(operationStack.write(model.tagOperation, operationFields.handlerStartBci, "state.bci"));
                b.statement("break");
                b.end();
            }

            b.startCase().tree(parent.createOperationConstant(model.findOperation(OperationKind.TRY_FINALLY))).end();
            b.startCase().tree(parent.createOperationConstant(model.findOperation(OperationKind.TRY_CATCH_OTHERWISE))).end();
            b.startCaseBlock();
            b.startIf().string("operation.childCount == 0 /* still in try */").end().startBlock();
            b.tree(operationStack.write(model.findOperation(OperationKind.TRY_FINALLY), operationFields.tryStartBci, "state.bci"));
            b.end(); // if
            b.statement("break");
            b.end(); // case finally

            b.startCase().tree(parent.createOperationConstant(model.findOperation(OperationKind.TRY_CATCH))).end();
            b.startCaseBlock();
            b.startIf().string("operation.childCount == 0 /* still in try */").end().startBlock();
            b.tree(operationStack.write(model.tryCatchOperation, operationFields.tryStartBci, "state.bci"));
            b.end(); // if
            b.statement("break");
            b.end(); // case trycatch

            b.startCase().tree(parent.createOperationConstant(model.sourceSectionPrefixOperation)).end();
            b.startCaseBlock();
            b.tree(operationStack.write(model.sourceSectionPrefixOperation, operationFields.startBci, sourceAndLocalRangeStartBci));
            b.statement("break");
            b.end(); // case source section

            b.startCase().tree(parent.createOperationConstant(model.sourceSectionSuffixOperation)).end();
            b.startCaseBlock();
            b.tree(operationStack.write(model.sourceSectionPrefixOperation, operationFields.startBci, sourceAndLocalRangeStartBci));
            b.statement("break");
            b.end(); // case source section

            if (model.enableBlockScoping) {
                b.startCase().tree(parent.createOperationConstant(model.blockOperation)).end();
                b.startCaseBlock();
                b.declaration(arrayOf(type(int.class)), "blockLocalTableIndices", operationStack.read(model.blockOperation, operationFields.locals));
                b.startFor().string("int j = 0; j < ", operationStack.read(model.blockOperation, operationFields.numLocals), "; j++").end().startBlock();
                b.declaration(type(int.class), "prevTableIndex", "blockLocalTableIndices[j]");

                /*
                 * We need to emit multiple local ranges if instructions were emitted after
                 * unwinding the block (i.e., instructions at which the local is not live).
                 * Otherwise, we can reuse the same local table entry. We cannot reuse the entry
                 * after a branch because we emit a clear.local instruction when unwinding.
                 */
                if (operationKind != OperationKind.BRANCH) {
                    b.declaration(type(int.class), "endBci", "state.locals[prevTableIndex + LOCALS_OFFSET_END_BCI]");
                    b.startIf().string("endBci == ", sourceAndLocalRangeStartBci).end().startBlock();
                    b.lineComment("No need to split. Reuse the existing entry.");
                    b.statement("state.locals[prevTableIndex + LOCALS_OFFSET_END_BCI] = ", UNINIT);
                    if (model.enableInstructionRewriting) {
                        b.statement("state.minLocalsTableFixupIndex = Math.min(state.minLocalsTableFixupIndex, prevTableIndex)");
                    }
                    b.statement("continue");
                    b.end();
                }

                b.lineComment("Create a new table entry with a new bytecode range and the same metadata.");
                b.declaration(type(int.class), "localIndex", "state.locals[prevTableIndex + LOCALS_OFFSET_LOCAL_INDEX]");
                b.declaration(type(int.class), "frameIndex", "state.locals[prevTableIndex + LOCALS_OFFSET_FRAME_INDEX]");
                b.declaration(type(int.class), "nameIndex", "state.locals[prevTableIndex + LOCALS_OFFSET_NAME]");
                b.declaration(type(int.class), "infoIndex", "state.locals[prevTableIndex + LOCALS_OFFSET_INFO]");
                b.startAssign("blockLocalTableIndices[j]").startCall("state.doEmitLocal");
                b.string(sourceAndLocalRangeStartBci);
                b.string("-1 /* will be patched at end of block */");
                b.string("localIndex");
                b.string("frameIndex");
                b.string("nameIndex");
                b.string("infoIndex");
                b.end().end();
                b.end(); // for
                b.end(); // case block
            }

            b.end(); // switch
        });
        b.end(); // if
    }

    private void emitReturnEpilogInstruction(CodeTreeBuilder b, String childBci, String resultStackOffset) {
        List<InstructionModel> epilogReturnInstructions = model.epilogReturn.operation.instructions;
        if (epilogReturnInstructions.size() == 1) {
            InstructionModel instruction = epilogReturnInstructions.get(0);
            buildEmitOperationInstructionAndAssignBci(b, childBci, model.epilogReturn.operation, instruction, null, childBci);
            return;
        }

        // Dynamically select the correct epilog instruction using resultStackOffset.
        b.startSwitch().string(resultStackOffset).end().startBlock();
        for (InstructionModel instruction : epilogReturnInstructions) {
            FixedImmediateValue offset = getFixedResultStackOffset(instruction);
            if (offset == null) {
                throw new AssertionError("Missing return epilog result stack offset: " + instruction);
            }
            b.startCase().tree(offset.tree()).end().startCaseBlock();
            buildEmitOperationInstructionAndAssignBci(b, childBci, model.epilogReturn.operation, instruction, null, childBci);
            b.statement("break");
            b.end();
        }
        b.caseDefault().startCaseBlock();
        b.startThrow().startNew(type(AssertionError.class)).startGroup().doubleQuote("Unexpected return epilog result stack offset ").string(" + ").string(resultStackOffset).end(3);
        b.end(); // default
        b.end(); // switch
    }

    private String[] buildTagLeaveArguments(InstructionModel instr, String childBci, String resultStackOffset) {
        List<String> args = new ArrayList<>();
        for (InstructionImmediate immediate : instr.getImmediates()) {
            switch (immediate.kind()) {
                case TAG_NODE:
                    args.add(operationStack.read(instr.operation, operationFields.nodeId));
                    break;
                case SHORT:
                    if (!immediate.name().equals("result_stack_offset")) {
                        throw new AssertionError("Unexpected tag.leave short immediate: " + immediate);
                    }
                    if (immediate.isEncoded()) {
                        args.add(resultStackOffset);
                    }
                    break;
                case RELATIVE_BYTECODE_INDEX:
                    if (childBci == null) {
                        throw new AssertionError("tag.leave child BCI immediate is present, but no child BCI was provided.");
                    }
                    args.add(encodeRelativeBytecodeIndexArgument(childBci));
                    break;
                default:
                    throw new AssertionError("Unexpected tag.leave immediate: " + immediate);
            }
        }
        return args.toArray(String[]::new);
    }

    record DoEmitInstructionKey(InstructionEncoding encoding, boolean instrumentation) implements Comparable<DoEmitInstructionKey> {

        @Override
        public int compareTo(DoEmitInstructionKey other) {
            int compare = Boolean.compare(instrumentation, other.instrumentation);
            if (compare != 0) {
                return compare;
            }
            return encoding.compareTo(other.encoding);
        }
    }

    final class RootStackElement extends CodeTypeElement {
        static final String NAME = "RootStackElement";

        final Map<DoEmitInstructionKey, CodeExecutableElement> doEmitInstructionMethods = new TreeMap<>();
        final Map<InstructionEncoding, CodeExecutableElement> doRewriteStepMethods = new TreeMap<>();
        final Map<InstructionRewriteRuleModel, CodeExecutableElement> applyRewriteRuleMethods = new LinkedHashMap<>();
        final Map<InstructionRewriteRuleModel, CodeExecutableElement> remapBciMethods = new LinkedHashMap<>();
        private CodeVariableElement instructionRewriteState;
        private CodeVariableElement leaderBci;
        private CodeVariableElement minLocalsTableFixupIndex;
        private CodeVariableElement minHandlerTableFixupIndex;
        private CodeExecutableElement requestLeaderBci;
        private CodeExecutableElement recordStableBciDelta;
        private CodeExecutableElement replayFromLeaderBciMethod;
        private CodeExecutableElement fixBuilderStateBeforeRewriteMethod;
        private CodeExecutableElement fixExceptionHandlersBeforeRewriteMethod;
        private CodeExecutableElement fixLocalsBeforeRewriteMethod;
        private CodeExecutableElement fixSourcesBeforeRewriteMethod;
        private CodeExecutableElement fixOperationStackBeforeRewriteMethod;
        private CodeExecutableElement fixStableBciDeltasBeforeRewriteMethod;

        RootStackElement() {
            super(Set.of(PRIVATE, STATIC, FINAL), ElementKind.CLASS, null, NAME);

            TypeMirror referenceType = generic(SoftReference.class, this.asType());
            TypeMirror deque = generic(type(ThreadLocal.class), referenceType);
            this.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), deque, "THREAD_LOCAL")).createInitBuilder().string("new ThreadLocal<>()");

            this.add(createAcquire());
            this.add(createRelease());
            this.add(createGetNext());
            this.add(createCleanup());
        }

        void lazyInit() {
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), rootStackElement.asType(), "parent"));
            CodeExecutableElement ctor = this.add(createConstructorUsingFields(Set.of(), this, null));
            this.add(new CodeVariableElement(Set.of(PRIVATE), rootStackElement.asType(), "next"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(boolean.class), "needsClean"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), generic(SoftReference.class, this.asType()), "reference")).createInitBuilder().startNew(
                            generic(SoftReference.class, this.asType())).string("this").end();

            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "operationSequenceNumber"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), new ArrayCodeTypeMirror(operationStack.asType()), "operationStack"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "operationSp"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "rootOperationSp"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(boolean.class), "reachable")).createInitBuilder().string("true");
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(byte[].class), "bc"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "bci"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "numLocals"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "numLabels"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "numNodes"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "numHandlers"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "numConditionalBranches"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "currentStackHeight"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "maxStackHeight"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int[].class), "sourceInfo"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "sourceInfoIndex"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int[].class), "handlerTable"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "handlerTableSize"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), arrayOf(type(int.class)), "locals"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "localsTableIndex"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), types.BytecodeSupport_ConstantsBuffer, "constants"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "instrumentations"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "tags"));
            this.add(new CodeVariableElement(Set.of(PRIVATE), type(boolean.class), "parseSources"));

            if (needsStableBciRemappings()) {
                CodeVariableElement stableBciDeltas = new CodeVariableElement(Set.of(PRIVATE), type(int[].class), "stableBciDeltas");
                BytecodeRootNodeElement.addJavadoc(stableBciDeltas, List.of(
                                "Sorted {@code (physicalBci, delta)} pairs used to map physical BCI space to stable BCI space.",
                                "Each positive delta accounts for ordinary instructions omitted at that physical BCI or for deleted rewrite sections."));
                this.add(stableBciDeltas);
                this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "stableBciDeltasIndex"));
                this.recordStableBciDelta = createRecordStableBciDelta();
            }

            if (model.enableInstructionRewriting) {
                this.instructionRewriteState = this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "rewriteState"));
                this.leaderBci = this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "leaderBci"));
                /*
                 * On rewrite, we need to walk the handler/locals table to remap bci's that can
                 * change due to the rewrite. We maintain a minimum fix-up index for each table to
                 * reduce the number of entries to process. This index tracks the earliest entry
                 * that could possibly contain a remappable bci.
                 *
                 * We maintain each fix-up index in two ways:
                 *
                 * 1) In requestLeaderBci(), initialize to the current table size. Rewrites cannot
                 * occur before the current bci, and emitted table entries don't contain remappable
                 * bci's greater than the current bci, so no existing entry needs fixing.
                 *
                 * 2) When writing a remappable bci into an existing table entry, we may update an
                 * entry before the current fix-up index, so we set the fix-up index to min(fix-up
                 * index, table index).
                 */
                this.minHandlerTableFixupIndex = new CodeVariableElement(Set.of(PRIVATE), type(int.class), "minHandlerTableFixupIndex");
                BytecodeRootNodeElement.addJavadoc(this.minHandlerTableFixupIndex, List.of(
                                "Lower bound on the handler table entries that may need bci remapping on rewrite.",
                                "Entries before this index are stable for the current leader bci and can be skipped."));
                this.add(this.minHandlerTableFixupIndex);
                if (model.enableBlockScoping) {
                    this.minLocalsTableFixupIndex = new CodeVariableElement(Set.of(PRIVATE), type(int.class), "minLocalsTableFixupIndex");
                    BytecodeRootNodeElement.addJavadoc(this.minLocalsTableFixupIndex, List.of(
                                    "Lower bound on the locals table entries that may need bci remapping on rewrite.",
                                    "Entries before this index are stable for the current leader bci and can be skipped."));
                    this.add(this.minLocalsTableFixupIndex);
                }
                // add rewriter helpers in lateInit to co-locate them with the rewrite methods
                this.requestLeaderBci = createRequestLeaderBci();
                this.replayFromLeaderBciMethod = createReplayFromLeaderBci();
                if (model.enableBlockScoping) {
                    this.fixLocalsBeforeRewriteMethod = createFixLocalsBeforeRewrite();
                }
                if (model.instructionRewriterModel.rules.length != 0) {
                    this.fixExceptionHandlersBeforeRewriteMethod = createFixExceptionHandlersBeforeRewrite();
                    this.fixSourcesBeforeRewriteMethod = builderSourceInfoTable.createFixSourcesBeforeRewriteMethod();
                    this.fixOperationStackBeforeRewriteMethod = createFixOperationStackBeforeRewrite();
                    this.fixStableBciDeltasBeforeRewriteMethod = createFixStableBciDeltasBeforeRewrite();
                    this.fixBuilderStateBeforeRewriteMethod = createFixBuilderStateBeforeRewrite();
                }
                for (var rule : model.instructionRewriterModel.rules) {
                    if (rule.getRewriteKind() == RewriteKind.SECTIONED) {
                        remapBciMethods.put(rule, createRemapBciMethod(rule));
                    }
                    DFAModel.DFAState acceptingState = model.instructionRewriterModel.dfa.getAcceptingState(rule);
                    applyRewriteRuleMethods.put(rule, createApplyRewriteRule(rule, acceptingState));
                }
            }

            if (model.hasYieldOperation()) {
                /*
                 * Invariant: Continuation locations are sorted by bci, which means we can iterate
                 * over the bytecodes and continuation locations in lockstep (i.e., the i-th yield
                 * instruction uses the i-th continuation location).
                 */
                this.add(new CodeVariableElement(Set.of(PRIVATE), type(int[].class), "continuations"));
                this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "continuationsIndex"));
            }

            if (model.enableBlockScoping) {
                this.add(new CodeVariableElement(Set.of(PRIVATE), type(int.class), "maxLocals"));
            }

            if (model.enableTagInstrumentation) {
                this.add(new CodeVariableElement(Set.of(PRIVATE), generic(type(List.class), parent.tagNode.asType()), "tagRoots"));
                this.add(new CodeVariableElement(Set.of(PRIVATE), generic(type(List.class), parent.tagNode.asType()), "tagNodes"));
            }

            CodeTreeBuilder b = ctor.createBuilder();

            /*
             * We initialize the fields declared on builderState here when beginRoot is called.
             */
            b.statement("this.parent = parent");
            b.statement("this.operationSequenceNumber = 0");
            b.statement("this.rootOperationSp = -1");
            b.startAssign("this.operationStack").startNewArray(arrayOf(operationStack.asType()), CodeTreeBuilder.singleString("32")).end().end();
            b.startFor().string("int i = 0; i < this.operationStack.length; i++").end().startBlock();
            b.startAssign("this.operationStack[i]").startNew(operationStack.asType()).end().end();
            b.end();

            b.statement("this.reachable = true");
            if (model.enableTagInstrumentation) {
                b.statement("this.tagRoots = null");
                b.statement("this.tagNodes = null");
            }
            b.statement("this.numLocals = 0");
            if (model.enableBlockScoping) {
                b.statement("this.maxLocals = numLocals");
            }
            b.statement("this.numLabels = 0");
            b.statement("this.numNodes = 0");
            b.statement("this.numHandlers = 0");
            b.statement("this.numConditionalBranches = 0");
            b.startAssign("this.constants").startNew(types.BytecodeSupport_ConstantsBuffer).end().end();
            b.statement("this.bc = new byte[512]");
            b.statement("this.bci = 0");
            b.statement("this.currentStackHeight = 0");
            b.statement("this.maxStackHeight = 0");
            b.statement("this.handlerTable = new int[8 * EXCEPTION_HANDLER_LENGTH]");
            b.statement("this.handlerTableSize = 0");
            b.statement("this.locals = null");
            b.statement("this.localsTableIndex = 0");
            if (model.hasYieldOperation()) {
                b.statement("this.continuations = new int[4 * CONTINUATION_LENGTH]");
                b.statement("this.continuationsIndex = 0");
            }
            b.startStatement().string("this.sourceInfo = new int[16 * ").variable(builderSourceInfoTable.entryLengthVariable).string("]").end();
            b.statement("this.sourceInfoIndex = 0");
            b.statement("this.instrumentations = 0");
            b.statement("this.tags = 0");
            if (needsStableBciRemappings()) {
                b.statement("this.stableBciDeltas = null");
                b.statement("this.stableBciDeltasIndex = 0");
            }
            if (model.enableInstructionRewriting) {
                emitRequestLeaderBci(b, "this", "Initialize the rewriter");
            }

            this.add(createReset());
            this.add(createPushOperation());
            this.add(createPopOperation());
            this.add(createPeekOperation());
            this.add(createUpdateMaxStackHeight());
            this.add(createEnsureBytecodeCapacity());
            this.add(createAddConstant());
            this.add(createAllocateConstantSlot());
            this.add(createToConstants());
            this.add(createAllocateNode());
            this.add(createAllocateBytecodeLocal());
            this.add(createAllocateBranchProfile());

            if (model.hasYieldOperation()) {
                this.add(createAllocateContinuationConstant());
                this.add(createDoEmitContinuation());
            }

            this.add(createDoEmitLocal());
            this.add(createDoEmitLocalConstantIndices());
            this.add(createAllocateLocalsTableEntry());
            this.add(createPatchHandlerTable());
            this.add(createDoCreateExceptionHandler());
            if (model.enableBlockScoping) {
                this.add(createFinalizeExceptionHandlerLocalCounts());
            }
            this.add(createRegisterUnresolvedLabel());
            this.add(createResolveUnresolvedLabel());

            this.add(createFailState());
            this.add(createFailArgument());
            this.add(createDumpAt());

            if (model.enableBlockScoping) {
                this.add(createGetCurrentScope());
            }

            if (model.enableInstructionTracing) {
                this.add(createDoEmitTraceInstruction());
            }
        }

        void lateInit() {
            // we do this late to ensure that all instruction methods are known.
            this.addAll(doEmitInstructionMethods.values());
            if (needsStableBciRemappings()) {
                this.add(recordStableBciDelta);
            }
            if (model.enableInstructionRewriting) {
                this.addAll(doRewriteStepMethods.values());
                this.addAll(applyRewriteRuleMethods.values());
                this.add(replayFromLeaderBciMethod);
                this.addAll(remapBciMethods.values());
                this.add(requestLeaderBci);
                this.addOptional(fixBuilderStateBeforeRewriteMethod);
                this.addOptional(fixExceptionHandlersBeforeRewriteMethod);
                this.addOptional(fixLocalsBeforeRewriteMethod);
                this.addOptional(fixSourcesBeforeRewriteMethod);
                this.addOptional(fixOperationStackBeforeRewriteMethod);
                this.addOptional(fixStableBciDeltasBeforeRewriteMethod);
            }
            this.add(createToString());
        }

        private CodeExecutableElement createReset() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "reset");
            CodeTreeBuilder doc = ex.createDocBuilder();
            doc.startJavadoc();
            doc.string("Resets all internal state to be usable for the next root.");
            doc.newLine();
            doc.end();
            CodeTreeBuilder b = ex.createBuilder();

            b.statement("this.rootOperationSp = -1");
            b.statement("this.reachable = true");
            if (model.enableTagInstrumentation) {
                b.statement("this.tagRoots = null");
                b.statement("this.tagNodes = null");
            }
            b.statement("this.numLocals = 0");
            if (model.enableBlockScoping) {
                b.statement("this.maxLocals = 0");
            }
            b.statement("this.numLabels = 0");
            b.statement("this.numNodes = 0");
            b.statement("this.numHandlers = 0");
            b.statement("this.numConditionalBranches = 0");
            b.statement("this.bci = 0");
            b.statement("this.currentStackHeight = 0");
            b.statement("this.maxStackHeight = 0");
            b.statement("this.handlerTableSize = 0");
            b.statement("this.localsTableIndex = 0");
            if (model.hasYieldOperation()) {
                b.statement("this.continuationsIndex = 0");
            }
            b.statement("this.sourceInfoIndex = 0");
            b.statement("this.instrumentations = 0");
            b.statement("this.tags = 0");
            b.statement("this.needsClean = true");
            if (needsStableBciRemappings()) {
                b.statement("this.stableBciDeltasIndex = 0");
            }
            if (model.enableInstructionRewriting) {
                emitRequestLeaderBci(b, "this", "Reset the rewriter");
            }

            return ex;
        }

        private CodeExecutableElement createAcquire() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(STATIC), asType(), "acquire");
            CodeTreeBuilder b = ex.createBuilder();
            TypeMirror referenceType = generic(SoftReference.class, this.asType());
            b.declaration(referenceType, "ref", "THREAD_LOCAL.get()");
            b.startIf().string("ref != null").end().startBlock();
            b.statement("THREAD_LOCAL.set(null)");
            b.declaration(asType(), "obj", "ref.get()");
            b.startIf().string("obj != null").end().startBlock();
            b.statement("return obj");
            b.end();
            b.end();

            b.startReturn().startNew(asType()).string("null").end().end();
            return ex;
        }

        private CodeExecutableElement createRelease() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(STATIC), type(void.class), "release");
            ex.addParameter(new CodeVariableElement(asType(), "obj"));
            CodeTreeBuilder b = ex.createBuilder();
            b.statement("obj.cleanup()");
            b.startStatement().startCall("THREAD_LOCAL.set").string("obj.reference");
            b.end().end();
            return ex;
        }

        private CodeExecutableElement createGetNext() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), asType(), "getNext");
            CodeTreeBuilder b = ex.createBuilder();
            b.startIf().string("this.next == null").end().startBlock();
            b.startStatement().string("this.next = ").startNew(asType()).string("this").end().end();
            b.end();
            b.statement("return this.next");
            return ex;
        }

        private CodeExecutableElement createCleanup() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "cleanup");
            CodeTreeBuilder doc = ex.createDocBuilder();
            doc.startJavadoc();
            doc.string("Cleans up all object references before releasing it to the shared cache.");
            doc.newLine();
            doc.end();

            CodeTreeBuilder b = ex.createBuilder();

            b.startIf().string("!needsClean").end().startBlock();
            b.statement("return");
            b.end();

            b.lineComment("Only reset this for each set of root nodes.");
            b.statement("this.operationSequenceNumber = 0");
            b.lineComment("clear references to potentially expensive references");
            b.statement("this.constants.clear()");

            b.startIf().string("this.next != null").end().startBlock();
            b.statement("this.next.cleanup()");
            b.end();
            b.statement("needsClean = false");

            return ex;
        }

        private CodeExecutableElement createFailState() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(RuntimeException.class), "failState");
            ex.addParameter(new CodeVariableElement(type(String.class), "message"));
            ex.addParameter(new CodeVariableElement(type(Object[].class), "args"));
            ex.setVarArgs(true);
            CodeTreeBuilder b = ex.createBuilder();

            b.startThrow().startNew(type(IllegalStateException.class));
            b.startGroup();
            b.doubleQuote("Invalid builder usage: ");
            b.string(" + ");
            b.startStaticCall(type(String.class), "format");
            b.string("message");
            b.string("args");
            b.end();
            b.string(" + ").doubleQuote(" Operation stack: ").string(" + dumpAt()");
            b.end().end().end();

            return ex;
        }

        private CodeExecutableElement createFailArgument() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(RuntimeException.class), "failArgument");
            ex.addParameter(new CodeVariableElement(type(String.class), "message"));

            CodeTreeBuilder b = ex.createBuilder();
            b.startThrow().startNew(type(IllegalArgumentException.class));
            b.startGroup();
            b.doubleQuote("Invalid builder operation argument: ");
            b.string(" + ").string("message").string(" + ").doubleQuote(" Operation stack: ").string(" + dumpAt()");
            b.end().end().end();

            return ex;
        }

        private CodeExecutableElement createDumpAt() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(String.class), "dumpAt");
            CodeTreeBuilder b = ex.createBuilder();

            b.startTryBlock();
            b.statement("return toString()");
            b.end().startCatchBlock(type(Exception.class), "e");
            b.startReturn().doubleQuote("<invalid-location>").end();
            b.end();

            return ex;
        }

        private CodeExecutableElement createPushOperation() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), operationStack.asType(), "pushOperation");
            ex.addParameter(new CodeVariableElement(type(int.class), "operation"));

            CodeTreeBuilder b = ex.createBuilder();

            b.declaration(type(int.class), "sp", "this.operationSp");
            b.declaration(arrayOf(operationStack.asType()), "stack", "this.operationStack");
            b.startIf().string("sp == stack.length").end().startBlock(); // {
            b.startAssign("stack = this.operationStack").startStaticCall(type(Arrays.class), "copyOf");
            b.string("stack");
            b.string("stack.length * 2");
            b.end(2);
            b.startFor().string("int i = sp; i < stack.length; i++").end().startBlock();
            b.startAssign("stack[i]").startNew(operationStack.asType()).end().end();
            b.end();
            b.end();

            b.declaration(operationStack.asType(), "entry", "stack[sp]");
            b.statement("entry.operation = operation");
            b.statement("entry.sequenceNumber = this.operationSequenceNumber++");
            b.statement("entry.childCount = 0");
            b.statement("this.operationSp = sp + 1");

            b.statement("return entry");

            return ex;
        }

        private CodeExecutableElement createPeekOperation() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), operationStack.asType(), "peekOperation");
            CodeTreeBuilder b = ex.createBuilder();
            b.startIf().string("this.operationSp <= 0").end().startBlock();
            b.statement("return null");
            b.end();
            b.statement("return this.operationStack[this.operationSp - 1]");
            return ex;
        }

        private CodeExecutableElement createPopOperation() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), operationStack.asType(), "popOperation");
            CodeTreeBuilder b = ex.createBuilder();
            b.statement("return this.operationStack[--this.operationSp]");
            return ex;
        }

        private CodeExecutableElement createUpdateMaxStackHeight() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "updateMaxStackHeight");
            ex.addParameter(new CodeVariableElement(type(int.class), "stackHeight"));
            CodeTreeBuilder b = ex.createBuilder();
            b.statement("this.maxStackHeight = Math.max(this.maxStackHeight, stackHeight)");

            b.startIf().string("this.maxStackHeight > Short.MAX_VALUE").end().startBlock();
            emitThrowEncodingException(b, "\"Maximum stack height exceeded.\"");
            b.end();
            b.end(2);
            return ex;
        }

        private CodeExecutableElement createEnsureBytecodeCapacity() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "ensureBytecodeCapacity");
            ex.addParameter(new CodeVariableElement(type(int.class), "size"));
            CodeTreeBuilder b = ex.createBuilder();
            b.startIf().string("size > this.bc.length").end().startBlock();
            b.startAssign("this.bc").startStaticCall(type(Arrays.class), "copyOf");
            b.string("this.bc");
            b.string("Math.max(size, this.bc.length * 2)");
            b.end(2); // assign, static call
            b.end(); // if block
            return ex;
        }

        private CodeExecutableElement createAddConstant() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class),
                            "addConstant");
            ex.addParameter(new CodeVariableElement(type(Object.class), "constant"));

            CodeTreeBuilder b = ex.createBuilder();
            b.statement("return constants.add(constant)");

            return ex;
        }

        private CodeExecutableElement createAllocateConstantSlot() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class),
                            "allocateConstantSlot");
            CodeTreeBuilder doc = ex.createDocBuilder();
            doc.startJavadoc();
            doc.string("Allocates a slot for a constant which will be manually added to the constant pool later.");
            doc.newLine();
            doc.end();

            CodeTreeBuilder b = ex.createBuilder();
            b.statement("return constants.addNull()");
            return ex;
        }

        private CodeExecutableElement createToConstants() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), new ArrayCodeTypeMirror(type(Object.class)), "toConstants");

            CodeTreeBuilder b = ex.createBuilder();
            b.statement("return constants.materialize()");

            return ex;
        }

        private CodeExecutableElement createAllocateNode() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "allocateNode");
            CodeTreeBuilder b = ex.createBuilder();
            b.startIf().string("!this.reachable").end().startBlock();
            b.statement("return -1");
            b.end();

            b.startReturn().startCall("checkOverflowInt");
            b.string("this.numNodes++");
            b.doubleQuote("Node counter");
            b.end(2);

            return ex;
        }

        private CodeExecutableElement createAllocateBytecodeLocal() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(short.class), "allocateBytecodeLocal");
            CodeTreeBuilder b = ex.createBuilder();

            b.startReturn().startCall("safeCastUnsignedShort");
            b.string("this.numLocals++");
            b.end(2);

            return ex;
        }

        private CodeExecutableElement createAllocateBranchProfile() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "allocateBranchProfile");
            CodeTreeBuilder b = ex.createBuilder();

            b.startIf().string("!this.reachable").end().startBlock();
            b.statement("return -1");
            b.end();

            b.startReturn().startCall("checkOverflowInt");
            b.string("this.numConditionalBranches++");
            b.doubleQuote("Number of branch profiles");
            b.end(2);

            return ex;
        }

        private CodeExecutableElement createAllocateContinuationConstant() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "allocateContinuationConstant");
            CodeTreeBuilder b = ex.createBuilder();

            /**
             * NB: We need to allocate constant pool slots for continuations regardless of
             * reachability in order to keep the constant pool consistent. In rare scenarios,
             * reparsing can make a previously unreachable yield reachable (e.g., reparsing with
             * tags)
             */
            b.startReturn();
            b.string("allocateConstantSlot()");
            b.end();

            return ex;
        }

        private CodeExecutableElement createDoEmitLocal() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "doEmitLocal");
            if (model.enableBlockScoping) {
                ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
                ex.addParameter(new CodeVariableElement(type(int.class), "endBci"));
                ex.addParameter(new CodeVariableElement(type(int.class), "localIndex"));
                ex.addParameter(new CodeVariableElement(type(int.class), "frameIndex"));
            }
            ex.addParameter(new CodeVariableElement(type(Object.class), "name"));
            ex.addParameter(new CodeVariableElement(type(Object.class), "info"));
            CodeTreeBuilder b = ex.createBuilder();

            b.declaration(type(int.class), "nameIndex", "-1");
            b.startIf().string("name != null").end().startBlock();
            b.statement("nameIndex = this.addConstant(name)");
            b.end();

            b.declaration(type(int.class), "infoIndex", "-1");
            b.startIf().string("info != null").end().startBlock();
            b.statement("infoIndex = this.addConstant(info)");
            b.end();

            b.startReturn().startCall("doEmitLocal");
            if (model.enableBlockScoping) {
                b.string("startBci");
                b.string("endBci");
                b.string("localIndex");
                b.string("frameIndex");
            }
            b.string("nameIndex");
            b.string("infoIndex");
            b.end(2);
            return ex;
        }

        private CodeExecutableElement createPatchHandlerTable() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "patchHandlerTable");
            ex.addParameter(new CodeVariableElement(type(int.class), "tableStart"));
            ex.addParameter(new CodeVariableElement(type(int.class), "tableEnd"));
            ex.addParameter(new CodeVariableElement(type(int.class), "handlerId"));
            ex.addParameter(new CodeVariableElement(type(int.class), "handlerKind"));
            ex.addParameter(new CodeVariableElement(type(int.class), "handlerBci"));
            ex.addParameter(new CodeVariableElement(type(int.class), "handlerSp"));

            BytecodeRootNodeElement.addJavadoc(ex, """
                            Iterates the handler table, searching for unresolved entries corresponding to the given handlerId.
                            Patches them with the handlerBci and handlerSp now that those values are known.
                            """);

            CodeTreeBuilder b = ex.createBuilder();

            b.startFor().string("int i = tableStart; i < tableEnd; i += EXCEPTION_HANDLER_LENGTH").end().startBlock();

            b.startIf().string("this.handlerTable[i + EXCEPTION_HANDLER_OFFSET_KIND] != handlerKind").end().startBlock();
            b.statement("continue");
            b.end();
            b.startIf().string("this.handlerTable[i + EXCEPTION_HANDLER_OFFSET_HANDLER_BCI] != -handlerId").end().startBlock();
            b.statement("continue");
            b.end();

            b.statement("this.handlerTable[i + EXCEPTION_HANDLER_OFFSET_HANDLER_BCI] = handlerBci");
            b.statement("this.handlerTable[i + EXCEPTION_HANDLER_OFFSET_HANDLER_SP] = handlerSp");
            b.end();

            return ex;
        }

        private CodeExecutableElement createDoEmitLocalConstantIndices() {
            if (model.enableBlockScoping) {
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "LOCALS_OFFSET_START_BCI")).createInitBuilder().string("0");
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "LOCALS_OFFSET_END_BCI")).createInitBuilder().string("1");
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "LOCALS_OFFSET_LOCAL_INDEX")).createInitBuilder().string("2");
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "LOCALS_OFFSET_FRAME_INDEX")).createInitBuilder().string("3");
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "LOCALS_OFFSET_NAME")).createInitBuilder().string("4");
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "LOCALS_OFFSET_INFO")).createInitBuilder().string("5");
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "LOCALS_LENGTH")).createInitBuilder().string("6");
            } else {
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "LOCALS_OFFSET_NAME")).createInitBuilder().string("0");
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "LOCALS_OFFSET_INFO")).createInitBuilder().string("1");
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "LOCALS_LENGTH")).createInitBuilder().string("2");
            }

            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "doEmitLocal");
            if (model.enableBlockScoping) {
                ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
                ex.addParameter(new CodeVariableElement(type(int.class), "endBci"));
                ex.addParameter(new CodeVariableElement(type(int.class), "localIndex"));
                ex.addParameter(new CodeVariableElement(type(int.class), "frameIndex"));
            }
            ex.addParameter(new CodeVariableElement(type(int.class), "nameIndex"));
            ex.addParameter(new CodeVariableElement(type(int.class), "infoIndex"));
            CodeTreeBuilder b = ex.createBuilder();

            b.declaration(type(int.class), "tableIndex", "allocateLocalsTableEntry()");

            if (model.enableBlockScoping) {
                b.statement("assert frameIndex - USER_LOCALS_START_INDEX >= 0");
                if (model.enableInstructionRewriting) {
                    b.statement("this.minLocalsTableFixupIndex = Math.min(this.minLocalsTableFixupIndex, tableIndex)");
                }
                b.statement("this.locals[tableIndex + LOCALS_OFFSET_START_BCI] = startBci");
                b.statement("this.locals[tableIndex + LOCALS_OFFSET_END_BCI] = endBci");
                b.statement("this.locals[tableIndex + LOCALS_OFFSET_LOCAL_INDEX] = localIndex");
                b.statement("this.locals[tableIndex + LOCALS_OFFSET_FRAME_INDEX] = frameIndex");
            }
            b.statement("this.locals[tableIndex + LOCALS_OFFSET_NAME] = nameIndex");
            b.statement("this.locals[tableIndex + LOCALS_OFFSET_INFO] = infoIndex");

            b.statement("return tableIndex");
            return ex;
        }

        private CodeExecutableElement createAllocateLocalsTableEntry() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "allocateLocalsTableEntry");
            CodeTreeBuilder b = ex.createBuilder();
            b.statement("int result = this.localsTableIndex");
            b.startIf().string("this.locals == null").end().startBlock();
            b.startAssert().string("result == 0").end();
            b.startAssign("this.locals").startNewArray(arrayOf(type(int.class)), CodeTreeBuilder.singleString("LOCALS_LENGTH * 8")).end().end();
            b.end().startElseIf().string("result + LOCALS_LENGTH > this.locals.length").end().startBlock();
            b.startAssign("this.locals").startStaticCall(type(Arrays.class), "copyOf");
            b.string("this.locals");
            b.string("Math.max(result + LOCALS_LENGTH, this.locals.length * 2)");
            b.end(2); // assign, static call
            b.end(); // if block
            b.statement("this.localsTableIndex += LOCALS_LENGTH");
            b.statement("return result");
            return ex;
        }

        private CodeExecutableElement createDoEmitContinuation() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "doEmitContinuation");
            ex.addParameter(new CodeVariableElement(type(int.class), "cpi"));
            ex.addParameter(new CodeVariableElement(type(int.class), "continuationBci"));
            ex.addParameter(new CodeVariableElement(type(int.class), "sp"));

            CodeTreeBuilder b = ex.createBuilder();

            b.declaration(type(int[].class), "table", "this.continuations");
            b.declaration(type(int.class), "index", "this.continuationsIndex");
            b.startIf().string("index + CONTINUATION_LENGTH >= table.length").end().startBlock();
            b.statement("table = this.continuations = Arrays.copyOf(this.continuations, this.continuations.length * 2)");
            b.end();

            b.statement("table[index + CONTINUATION_OFFSET_BCI] = continuationBci");
            b.statement("table[index + CONTINUATION_OFFSET_SP] = sp");
            b.statement("table[index + CONTINUATION_OFFSET_CPI] = cpi");
            if (model.enableInstructionTracing) {
                /*
                 * The old class pool index is the same unless tracing was newly enabled. In such a
                 * case, it will be patched in endRoot.
                 */
                b.statement("table[index + CONTINUATION_OFFSET_OLD_CPI] = cpi");
            }

            int offset = 0;
            parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "CONTINUATION_OFFSET_BCI")).createInitBuilder().string(Integer.toString(offset++));
            parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "CONTINUATION_OFFSET_SP")).createInitBuilder().string(Integer.toString(offset++));
            parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "CONTINUATION_OFFSET_CPI")).createInitBuilder().string(Integer.toString(offset++));
            if (model.enableInstructionTracing) {
                CodeVariableElement continuationOldCpiOffset = parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "CONTINUATION_OFFSET_OLD_CPI"));
                BytecodeRootNodeElement.addJavadoc(continuationOldCpiOffset,
                                "The corresponding constant pool index for this continuation in the old bytecode (only used during reparsing).");
                continuationOldCpiOffset.createInitBuilder().string(Integer.toString(offset++));
            }
            parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "CONTINUATION_LENGTH")).createInitBuilder().string(Integer.toString(offset));

            b.statement("this.continuationsIndex += CONTINUATION_LENGTH");

            return ex;
        }

        private CodeExecutableElement createDoCreateExceptionHandler() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "doCreateExceptionHandler");
            ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
            ex.addParameter(new CodeVariableElement(type(int.class), "endBci"));
            ex.addParameter(new CodeVariableElement(type(int.class), "handlerKind"));
            ex.addParameter(new CodeVariableElement(type(int.class), "handlerBci"));
            ex.addParameter(new CodeVariableElement(type(int.class), "handlerSp"));

            CodeTreeBuilder b = ex.createBuilder();

            b.startAssert().string("startBci <= endBci").end();

            b.lineComment("Don't create empty handler ranges.");
            b.startIf().string("startBci == endBci").end().startBlock();
            b.startReturn().string(UNINIT).end();
            b.end();

            b.lineComment("If the previous entry is for the same handler and the ranges are contiguous, combine them.");
            b.startIf().string("this.handlerTableSize > 0").end().startBlock();
            b.declaration(type(int.class), "previousEntry", "this.handlerTableSize - EXCEPTION_HANDLER_LENGTH");
            b.declaration(type(int.class), "previousEndBci", "this.handlerTable[previousEntry + EXCEPTION_HANDLER_OFFSET_END_BCI]");
            b.declaration(type(int.class), "previousKind", "this.handlerTable[previousEntry + EXCEPTION_HANDLER_OFFSET_KIND]");
            b.declaration(type(int.class), "previousHandlerBci", "this.handlerTable[previousEntry + EXCEPTION_HANDLER_OFFSET_HANDLER_BCI]");
            b.startIf().string("previousEndBci == startBci && previousKind == handlerKind && previousHandlerBci == handlerBci").end().startBlock();
            b.statement("this.handlerTable[previousEntry + EXCEPTION_HANDLER_OFFSET_END_BCI] = endBci");
            if (model.enableInstructionRewriting) {
                b.statement("this.minHandlerTableFixupIndex = Math.min(this.minHandlerTableFixupIndex, previousEntry)");
            }
            b.startReturn().string(UNINIT).end();
            b.end(); // if same handler and contiguous
            b.end(); // if table non-empty

            b.startIf().string("this.handlerTable.length <= this.handlerTableSize + EXCEPTION_HANDLER_LENGTH").end().startBlock();
            b.statement("this.handlerTable = Arrays.copyOf(this.handlerTable, this.handlerTable.length * 2)");
            b.end();

            b.statement("int result = this.handlerTableSize");
            b.statement("this.handlerTable[result + EXCEPTION_HANDLER_OFFSET_START_BCI] = startBci");
            b.statement("this.handlerTable[result + EXCEPTION_HANDLER_OFFSET_END_BCI] = endBci");
            b.statement("this.handlerTable[result + EXCEPTION_HANDLER_OFFSET_KIND] = handlerKind");
            b.statement("this.handlerTable[result + EXCEPTION_HANDLER_OFFSET_HANDLER_BCI] = handlerBci");
            b.statement("this.handlerTable[result + EXCEPTION_HANDLER_OFFSET_HANDLER_SP] = handlerSp");
            if (model.enableInstructionRewriting) {
                b.statement("this.minHandlerTableFixupIndex = Math.min(this.minHandlerTableFixupIndex, result)");
            }
            b.statement("this.handlerTableSize += EXCEPTION_HANDLER_LENGTH");

            b.statement("return result");

            int handlerEntryLength = 0;
            parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "EXCEPTION_HANDLER_OFFSET_START_BCI")).createInitBuilder().string(Integer.toString(
                            handlerEntryLength++));
            parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "EXCEPTION_HANDLER_OFFSET_END_BCI")).createInitBuilder().string(Integer.toString(handlerEntryLength++));
            parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "EXCEPTION_HANDLER_OFFSET_KIND")).createInitBuilder().string(Integer.toString(handlerEntryLength++));
            parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "EXCEPTION_HANDLER_OFFSET_HANDLER_BCI")).createInitBuilder().string(Integer.toString(
                            handlerEntryLength++));
            parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "EXCEPTION_HANDLER_OFFSET_HANDLER_SP")).createInitBuilder().string(Integer.toString(
                            handlerEntryLength++));
            if (model.enableBlockScoping) {
                parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "EXCEPTION_HANDLER_OFFSET_HANDLER_LOCAL_COUNT")).createInitBuilder().string(Integer.toString(
                                handlerEntryLength++));
            }
            parent.add(new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "EXCEPTION_HANDLER_LENGTH")).createInitBuilder().string(Integer.toString(handlerEntryLength));

            return ex;
        }

        private CodeExecutableElement createFinalizeExceptionHandlerLocalCounts() {
            assert model.enableBlockScoping;

            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "finalizeExceptionHandlerLocalCounts");
            CodeTreeBuilder b = ex.createBuilder();
            b.startFor().string("int handlerIndex = 0; handlerIndex < handlerTableSize; handlerIndex += EXCEPTION_HANDLER_LENGTH").end().startBlock();
            b.startIf().string("handlerTable[handlerIndex + EXCEPTION_HANDLER_OFFSET_KIND] != HANDLER_CATCH && ",
                            "handlerTable[handlerIndex + EXCEPTION_HANDLER_OFFSET_KIND] != HANDLER_FINALLY").end().startBlock();
            b.statement("continue");
            b.end();
            b.declaration(type(int.class), "handlerBci", "handlerTable[handlerIndex + EXCEPTION_HANDLER_OFFSET_HANDLER_BCI]");
            b.startAssert().string("handlerBci >= 0").end();
            b.declaration(type(int.class), "localCount", "0");
            b.startFor().string("int localIndex = 0; localIndex < localsTableIndex; localIndex += LOCALS_LENGTH").end().startBlock();
            b.declaration(type(int.class), "localStartBci", "locals[localIndex + LOCALS_OFFSET_START_BCI]");
            b.declaration(type(int.class), "localEndBci", "locals[localIndex + LOCALS_OFFSET_END_BCI]");
            b.startIf().string("handlerBci >= localStartBci && handlerBci < localEndBci").end().startBlock();
            b.statement("localCount++");
            b.end();
            b.end();
            b.statement("handlerTable[handlerIndex + EXCEPTION_HANDLER_OFFSET_HANDLER_LOCAL_COUNT] = localCount");
            b.end();
            return ex;
        }

        private CodeExecutableElement ensureDoEmitInstructionCreated(InstructionModel instruction) {
            DoEmitInstructionKey key = new DoEmitInstructionKey(instruction.getInstructionEncoding(), instruction.isInstrumentation());
            return doEmitInstructionMethods.computeIfAbsent(key, (e) -> createDoEmitInstruction(e.encoding(), e.instrumentation()));
        }

        private CodeExecutableElement createGetCurrentScope() {
            TypeMirror scopeType = operationStack.asType();
            CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), scopeType, "getCurrentScope");
            CodeTreeBuilder b = method.createBuilder();
            buildOperationStackWalk(b, "rootOperationSp", () -> {
                b.startSwitch().string("operation.operation").end().startBlock();
                b.startCase().tree(parent.createOperationConstant(model.rootOperation)).end();
                b.startCase().tree(parent.createOperationConstant(model.blockOperation)).end();
                b.startCaseBlock();
                b.statement("return operation");
                b.end();
                b.end();
            }, "this");
            b.startThrow().startCall("failState").doubleQuote("Invalid scope for local variable.").end().end();
            return method;
        }

        private CodeExecutableElement createDoEmitTraceInstruction() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "doEmitTraceInstruction");

            CodeTreeBuilder b = ex.createBuilder();
            b.declaration(type(int.class), "newBci", "checkBci(this.bci + 2)");
            b.startIf().string("newBci > this.bc.length").end().startBlock();
            b.statement("this.ensureBytecodeCapacity(newBci)");
            b.end();

            b.statement(BytecodeRootNodeElement.writeInstruction("this.bc", "this.bci", parent.createInstructionConstant(model.traceInstruction)));
            b.statement("this.bci = newBci");

            return ex;

        }

        /**
         * Returns a doEmitInstruction method name unique to each instruction encoding.
         */
        private static String getDoEmitInstructionName(InstructionEncoding encoding, boolean instrumentation) {
            StringBuilder methodName = new StringBuilder(instrumentation ? "doEmitInstrumentationInstruction" : "doEmitInstruction");
            for (InstructionImmediateEncoding immediate : encoding.immediates()) {
                methodName.append(immediate.width().toEncodedName());
            }
            return methodName.toString();
        }

        private CodeExecutableElement createDoEmitInstruction(InstructionEncoding encoding, boolean instrumentation) {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), getDoEmitInstructionName(encoding, instrumentation));
            ex.addParameter(new CodeVariableElement(type(short.class), "instruction"));
            ex.addParameter(new CodeVariableElement(type(int.class), "stackEffect"));

            List<CodeVariableElement> dataParams = new ArrayList<>();
            for (int i = 0; i < encoding.immediates().size(); i++) {
                InstructionImmediateEncoding immediate = encoding.immediates().get(i);
                CodeVariableElement param = new CodeVariableElement(immediate.width().toType(context), "data" + i);
                dataParams.add(param);
                ex.addParameter(param);
            }

            CodeTreeBuilder b = ex.createBuilder();

            b.startIf().string("stackEffect != 0").end().startBlock();
            b.statement("this.currentStackHeight += stackEffect");
            b.startAssert().string("this.currentStackHeight >= 0").end();
            b.end();

            b.startIf().string("stackEffect > 0").end().startBlock();
            b.statement("this.updateMaxStackHeight(this.currentStackHeight)");
            b.end();

            b.startIf().string("!this.reachable").end().startBlock();
            if (needsStableBciRemappings() && !instrumentation) {
                b.startStatement().startCall(null, recordStableBciDelta);
                b.string("this.bci");
                b.string(Integer.toString(encoding.length()));
                b.end(2);
            }
            b.statement("return -1");
            b.end();

            if (model.enableInstructionTracing) {
                b.startIf().string(parent.configEncoder.checkInstructionTracingEnabled("this.instrumentations")).end().startBlock();
                b.statement("doEmitTraceInstruction()");
                b.end();
            }

            b.declaration(type(int.class), "instructionBci", "this.bci");
            b.declaration(type(int.class), "newBci", "checkBci(instructionBci + " + encoding.length() + ")");
            b.startIf().string("newBci > this.bc.length").end().startBlock();
            b.statement("this.ensureBytecodeCapacity(newBci)");
            b.end();

            b.end();

            b.statement(BytecodeRootNodeElement.writeInstruction("this.bc", "this.bci + 0", "instruction"));

            int byteImmediateCount = 0;
            for (int i = 0; i < encoding.immediates().size(); i++) {
                InstructionImmediateEncoding immediateEncoding = encoding.immediates().get(i);
                if (immediateEncoding.width() == ImmediateWidth.BYTE) {
                    byteImmediateCount++;
                }
                CodeVariableElement dataParam = dataParams.get(i);
                b.statement(BytecodeRootNodeElement.writeImmediate("this.bc", "this.bci", dataParam.getName(), immediateEncoding));
            }
            if (byteImmediateCount % 2 == 1) {
                b.lineComment("padding");
                b.statement("this.bc[this.bci + " + (encoding.length() - 1) + "] = (byte) 0xff");
            }

            b.statement("this.bci = newBci");

            if (model.enableInstructionRewriting && !instrumentation) {
                InstructionRewriterElement.StepMethod step = instructionRewriterElement.getStepMethod(encoding);
                if (step == null) {
                    b.startStatement();
                    // reset the rewrite state.
                    b.startAssign(instructionRewriteState);
                    b.staticReference(instructionRewriterElement.startState);
                    b.string(" ").startComment().string(" no instructions participate in rewrites ").end();
                    b.end();
                    b.statement("return instructionBci");
                } else if (!step.canRewrite()) {
                    // update the rewrite state.
                    b.startAssign(instructionRewriteState).startStaticCall(step.method());
                    b.variable(instructionRewriteState);
                    b.string("instruction");
                    b.end(2);
                    b.statement("return instructionBci");
                } else {
                    CodeExecutableElement doRewriteStep = ensureDoRewriteStepCreated(encoding, step);
                    b.startReturn().startCall(null, doRewriteStep);
                    b.string("instruction");
                    b.string("instructionBci");
                    b.end(2);
                }
            } else {
                b.statement("return instructionBci");
            }

            return ex;
        }

        private CodeExecutableElement ensureDoRewriteStepCreated(InstructionEncoding encoding, InstructionRewriterElement.StepMethod stepMethod) {
            if (!(model.enableInstructionRewriting && stepMethod.canRewrite())) {
                throw new AssertionError();
            }
            return doRewriteStepMethods.computeIfAbsent(encoding, (e) -> createDoRewriteStep(e, stepMethod));
        }

        private CodeExecutableElement createDoRewriteStep(InstructionEncoding encoding, InstructionRewriterElement.StepMethod stepMethod) {
            StringBuilder methodName = new StringBuilder("doRewriteStep");
            for (InstructionImmediateEncoding immediate : encoding.immediates()) {
                methodName.append(immediate.width().toEncodedName());
            }
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), methodName.toString());
            ex.addParameter(new CodeVariableElement(type(short.class), "instruction"));
            ex.addParameter(new CodeVariableElement(type(int.class), "oldInstructionBci"));

            CodeTreeBuilder b = ex.createBuilder();

            b.startDeclaration(type(int.class), "newRewriteState");
            b.startStaticCall(stepMethod.method()).variable(instructionRewriteState).string("instruction").end();
            b.end();

            b.startSwitch().string("newRewriteState").end().startBlock();
            for (RewriteRuleState rewriteState : stepMethod.rewriteStates()) {
                if (!rewriteState.leadsToAcceptingState()) {
                    continue;
                }
                InstructionRewriteRuleModel rule = rewriteState.rule();
                DFAModel.DFAState acceptingState = model.instructionRewriterModel.dfa.getAcceptingState(rule);
                b.startCase();
                b.staticReference(instructionRewriterElement.stateConstants.get(acceptingState));
                b.string(" /* " + rule + " */");
                b.end().startCaseBlock();
                CodeExecutableElement applyRewriteRule = applyRewriteRuleMethods.get(rule);
                if (applyRewriteRule == null) {
                    throw new AssertionError("Expected apply rewrite helper for rewrite rule " + rule);
                }
                b.startReturn().startCall(null, applyRewriteRule).string("oldInstructionBci").end(2);
                b.end();
            }
            b.caseDefault().startCaseBlock();
            b.lineComment("No rewrite performed. Update the rewrite state and continue.");
            b.startAssign(instructionRewriteState).string("newRewriteState").end();
            b.startReturn().string("oldInstructionBci").end();
            b.end();

            b.end(); // switch

            return ex;
        }

        private CodeExecutableElement createRemapBciMethod(InstructionRewriteRuleModel rewriteRule) {
            if (rewriteRule.getRewriteKind() != RewriteKind.SECTIONED) {
                throw new AssertionError("Unsupported rewrite rule kind: " + rewriteRule.getRewriteKind());
            }
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE, STATIC), type(int.class), "remapBciRule" + rewriteRule.getIndex());
            ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
            ex.addParameter(new CodeVariableElement(type(int.class), "bci"));
            BytecodeRootNodeElement.addJavadoc(ex, List.of(
                            "BCI remap for rewrite rule:",
                            rewriteRule.toString()));

            CodeTreeBuilder b = ex.createBuilder();
            b.lineComment("Before the rewritten range.");
            b.startIf().string("bci < startBci").end().startBlock();
            b.startReturn().string("bci").end();
            b.end();

            int oldOffset = 0;
            int newOffset = 0;
            for (RewriteSection section : rewriteRule.getSections()) {
                int oldSectionLength = getRewriteSectionLength(section);
                int newSectionLength = getRewriteSectionReplacementLength(section);
                int oldSectionEnd = oldOffset + oldSectionLength;
                String sectionText = formatRewriteSection(section.patterns());
                switch (section.kind()) {
                    case IDENTITY -> {
                        b.lineComment("In `" + sectionText + "` (kept).");
                        b.startIf().string("bci < startBci + " + oldSectionEnd).end().startBlock();
                        b.startReturn().string(formatBciOffset("bci", newOffset - oldOffset)).end();
                        b.end();
                    }
                    case REPLACE -> {
                        String replacementText = formatRewriteSection(section.replacementPatterns());
                        b.lineComment("At start of `" + sectionText + "` (replaced by `" + replacementText + "`).");
                        b.startIf().string("bci == ", formatBciOffset("startBci", oldOffset)).end().startBlock();
                        b.startReturn().string(formatBciOffset("startBci", newOffset)).end();
                        b.end();
                        b.lineComment("In `" + sectionText + "` (replaced by `" + replacementText + "`).");
                        b.startIf().string("bci < startBci + " + oldSectionEnd).end().startBlock();
                        b.startThrow().startNew(type(AssertionError.class)).doubleQuote("Cannot remap bci inside replaced rewrite section.").end().end();
                        b.end();
                    }
                    case DELETE -> {
                        b.lineComment("In `" + sectionText + "` (deleted).");
                        b.startIf().string("bci < startBci + " + oldSectionEnd).end().startBlock();
                        b.startReturn().string(formatBciOffset("startBci", newOffset)).end();
                        b.end();
                    }
                }
                oldOffset += oldSectionLength;
                newOffset += newSectionLength;
            }

            b.lineComment("After the rewritten range.");
            b.startReturn().string(formatBciOffset("bci", newOffset - oldOffset)).end();
            return ex;
        }

        private CodeExecutableElement createApplyRewriteRule(InstructionRewriteRuleModel rewriteRule, DFAModel.DFAState acceptingState) {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "applyRewriteRule" + rewriteRule.getIndex());
            ex.addParameter(new CodeVariableElement(type(int.class), "oldInstructionBci"));
            CodeTreeBuilder doc = ex.createDocBuilder();
            doc.startJavadoc().string("Applies the following rewrite rule:").newLine();
            doc.string(rewriteRule.toString()).newLine();
            doc.end();

            CodeTreeBuilder b = ex.createBuilder();

            b.startIf().string("this.instrumentations != 0 || this.tags != 0").end().startBlock();
            b.lineComment("Rewriting is disabled when instrumentations or tags are used.");
            b.startAssign(instructionRewriteState);
            b.staticReference(instructionRewriterElement.stateConstants.get(acceptingState));
            b.end();
            b.startReturn().string("oldInstructionBci").end();
            b.end();

            b.declaration(type(int.class), "startBci", "bci - " + getRewritePatternLength(rewriteRule));
            // Step 1 (optional): Assert that the instruction stream matches the LHS.
            if (model.additionalAssertions) {
                for (int i = 0; i < rewriteRule.lhs.length; i++) {
                    emitAssertInstruction(b, rewriteRule.lhs[i].instruction(), "startBci", getInstructionOffsetInPattern(rewriteRule, i));
                }
            }

            // Step 2: Load immediates needed for constraint checking and for the RHS.
            Map<String, ImmediateReference> immediatesToLoad = getImmediatesToLoad(rewriteRule);
            Map<String, CodeVariableElement> immediateLocals = new HashMap<>();
            immediatesToLoad.entrySet().stream().sorted(Comparator.comparing(Map.Entry::getValue)).forEach(entry -> {
                String localName = entry.getKey();
                ImmediateReference immediateReference = entry.getValue();
                ResolvedImmediate immediateToLoad = rewriteRule.resolveImmediateReference(immediateReference);
                CodeVariableElement immediateLocal = new CodeVariableElement(immediateToLoad.immediate().kind().toDeclaredType(context), localName);

                b.startDeclaration(immediateLocal.getType(), immediateLocal.getName());
                b.tree(BytecodeRootNodeElement.readImmediateWithOffset("bc", "startBci", immediateToLoad.immediate(), getImmediateOffsetInPattern(rewriteRule, immediateReference)));
                b.end();

                immediateLocals.put(localName, immediateLocal);
            });

            // Step 3: Check rewrite conditions.
            if (rewriteRule.hasImmediateConstraints()) {
                b.startIf();
                List<CodeTree> conditions = new ArrayList<>();
                for (int i = 0; i < rewriteRule.lhs.length; i++) {
                    ResolvedInstructionPatternModel resolvedPattern = rewriteRule.lhs[i];
                    for (int j = 0; j < resolvedPattern.immediates().length; j++) {
                        ResolvedImmediate resolvedImmediate = resolvedPattern.immediates()[j];
                        CodeTree condition = createImmediateConstraintCondition(rewriteRule, immediateLocals, resolvedImmediate, new ImmediateReference(i, j));
                        if (condition != null) {
                            conditions.add(condition);
                        }
                    }
                }
                if (conditions.isEmpty()) {
                    throw new AssertionError("Expected at least one immediate constraint for rewrite rule " + rewriteRule);
                }

                boolean firstCondition = true;
                for (CodeTree condition : conditions) {
                    if (!firstCondition) {
                        b.string(" || ");
                    }
                    firstCondition = false;
                    b.tree(condition);
                }

                b.end().startBlock();
                b.lineComment("No rewrite performed. Update the rewrite state and continue.");
                b.startAssign(instructionRewriteState);
                b.staticReference(instructionRewriterElement.stateConstants.get(acceptingState));
                b.end();
                b.startReturn().string("oldInstructionBci").end();
                b.end();
            }

            // Step 4: Undo LHS.
            if (rewriteRule.getRewriteKind() == RewriteKind.SECTIONED) {
                CodeExecutableElement remapBciMethod = remapBciMethods.get(rewriteRule);
                if (remapBciMethod == null) {
                    throw new AssertionError("Expected bci remap helper for rewrite rule.");
                }
                String remapMethodReference = RootStackElement.class.getSimpleName() + "::" + remapBciMethod.getSimpleName();
                b.startStatement().startCall(null, fixBuilderStateBeforeRewriteMethod).string("startBci").string(remapMethodReference).end(2);
                int rewrittenLength = 0;
                for (RewriteSection section : rewriteRule.getSections()) {
                    int oldSectionLength = getRewriteSectionLength(section);
                    int newSectionLength = getRewriteSectionReplacementLength(section);
                    int delta = oldSectionLength - newSectionLength;
                    if (delta != 0) {
                        b.startStatement().startCall(null, recordStableBciDelta);
                        b.string(formatBciOffset("startBci", rewrittenLength + newSectionLength));
                        b.string(Integer.toString(delta));
                        b.end(2);
                    }
                    rewrittenLength += newSectionLength;
                }
            } else {
                throw new AssertionError("Unsupported rewrite rule kind: " + rewriteRule.getRewriteKind());
            }

            /*
             * Note: The lhs and rhs usually have the same net stack effect, but one side may use
             * more temporary stack space. The builder must allocate enough stack space for either
             * instruction sequence to ensure a stable frame size.
             *
             * In other words, even if the rhs uses less stack space than the lhs, we cannot
             * "shrink" the maxStackHeight when rewriting, because this rewrite is not guaranteed to
             * happen on reparse (e.g., an added instrumentation could prevent rewriting). It is
             * also expensive to determine whether the lhs actually caused the stack size to grow.
             *
             * If the rhs uses more stack space, doEmitInstruction will update maxStackHeight (if
             * needed) when emitting the rhs instructions.
             */
            int stackEffect = rewriteRule.stackEffect();
            if (stackEffect != 0) {
                b.startStatement().string("currentStackHeight");
                if (stackEffect > 0) {
                    b.string(" -= ").string(stackEffect);
                } else {
                    b.string(" += ").string(-stackEffect);
                }
                b.end();
            }

            // Step 5: Emit RHS.
            // First, reset to leader bci and replay instruction DFA to startBci.
            b.startStatement().startCall(null, replayFromLeaderBciMethod).string("startBci").end(2);

            // Then, emit each instruction on the RHS.
            for (int i = 0; i < rewriteRule.rhs.length; i++) {
                ResolvedInstructionPatternModel resolvedPattern = rewriteRule.rhs[i];
                boolean isLastInstruction = i == rewriteRule.rhs.length - 1;
                int emittedStackEffect = resolvedPattern.instruction().getStackEffect();

                if (isLastInstruction && rewriteRule.endsWithReturn() && rewriteRule.lhsStackEffect() != rewriteRule.rhsStackEffect()) {
                    int valuesLeftOnStack = rewriteRule.rhsStackEffect() - rewriteRule.lhsStackEffect();
                    emittedStackEffect -= valuesLeftOnStack;
                    b.lineComment("The rewrite leaves " + valuesLeftOnStack + " value(s) on the stack, which is OK since the sequence ends in a return.");
                    b.lineComment("Use a stack effect of " + emittedStackEffect + " to restore the stack height expected by the builder.");
                }

                if (isLastInstruction && rewriteRule.returnFinalInstructionBci()) {
                    b.startReturn(); // return final instruction bci
                } else {
                    b.startStatement();
                }

                // The doEmitInstruction method may not exist yet; just reference it by name.
                b.startCall(getDoEmitInstructionName(resolvedPattern.instruction().getInstructionEncoding(), false));
                b.tree(parent.createInstructionConstant(resolvedPattern.instruction()));
                b.string(Integer.toString(emittedStackEffect));
                for (var resolvedImmediate : resolvedPattern.immediates()) {
                    if (resolvedImmediate instanceof ResolvedBinding binding) {
                        CodeVariableElement immediateLocal = immediateLocals.get(binding.name());
                        if (resolvedImmediate.immediate().kind().isUnsigned()) {
                            b.string(BytecodeRootNodeElement.safeCastUnsignedShort(immediateLocal.getName()));
                        } else {
                            b.variable(immediateLocal);
                        }
                    } else if (resolvedImmediate instanceof ResolvedLiteral literal) {
                        b.string(formatImmediateLiteral(literal));
                    } else {
                        throw new AssertionError("Only bound immediates are supported on the rhs of rewrite rules.");
                    }
                }
                b.end(2);

                b.end(); // return / statement
            }
            if (!rewriteRule.returnFinalInstructionBci()) {
                b.startReturn().string("-1").end();
            }

            return ex;
        }

        private static int getRewriteSectionLength(RewriteSection section) {
            return getInstructionPatternLength(section.patterns());
        }

        private static int getRewriteSectionReplacementLength(RewriteSection section) {
            return switch (section.kind()) {
                case DELETE -> 0;
                case IDENTITY -> getRewriteSectionLength(section);
                case REPLACE -> getInstructionPatternLength(section.replacementPatterns());
            };
        }

        private static int getInstructionPatternLength(InstructionPatternModel[] patterns) {
            int length = 0;
            for (var pattern : patterns) {
                length += pattern.instruction().getInstructionLength();
            }
            return length;
        }

        private static String formatRewriteSection(InstructionPatternModel[] patterns) {
            StringBuilder result = new StringBuilder();
            for (int i = 0; i < patterns.length; i++) {
                if (i != 0) {
                    result.append(' ');
                }
                result.append(patterns[i]);
            }
            return result.toString();
        }

        private CodeExecutableElement createRequestLeaderBci() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "requestLeaderBci");
            BytecodeRootNodeElement.addJavadoc(ex, List.of(
                            "Returns the current bci and marks it as the new leader bci. ",
                            "The leader bci marks the start of the current basic block. ",
                            "The rewriter will not rewrite instructions preceding the current bci, so this call serves as a rewriter boundary."));

            CodeTreeBuilder b = ex.createBuilder();

            b.startAssign(instructionRewriteState).staticReference(instructionRewriterElement.startState).end();
            b.startAssign(minHandlerTableFixupIndex).string("handlerTableSize").end();
            if (model.enableBlockScoping) {
                b.startAssign(minLocalsTableFixupIndex).string("localsTableIndex").end();
            }
            b.startReturn().variable(leaderBci).string(" = bci").end();

            return ex;
        }

        private CodeExecutableElement createRecordStableBciDelta() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "recordStableBciDelta");
            ex.addParameter(new CodeVariableElement(type(int.class), "physicalBci"));
            ex.addParameter(new CodeVariableElement(type(int.class), "delta"));
            BytecodeRootNodeElement.addJavadoc(ex, List.of(
                            "Records a {@code (physicalBci, delta)} pair for the physical-to-stable BCI mapping.",
                            "Entries must be emitted in non-decreasing physical-BCI order.",
                            "During translation, each pair at or before the searched physical BCI adds {@code delta} to the cumulative stable-BCI offset.",
                            "Adjacent omitted instructions or rewrites can produce the same physical BCI; in that case the positive deltas are coalesced."));

            CodeTreeBuilder b = ex.createBuilder();
            b.startIf().string("delta == 0").end().startBlock();
            b.statement("return");
            b.end();

            b.startIf().string("stableBciDeltasIndex != 0").end().startBlock();
            b.declaration(type(int.class), "lastEntry", "stableBciDeltasIndex - 2");
            b.startIf().string("stableBciDeltas[lastEntry] == physicalBci").end().startBlock();
            b.lineComment("Adjacent gaps can start at the same physical BCI.");
            b.lineComment("Coalesce them so the table stays sorted and sparse.");
            b.statement("stableBciDeltas[lastEntry + 1] += delta");
            b.statement("return");
            b.end();
            b.startAssert().string("stableBciDeltas[lastEntry] < physicalBci").end();
            b.end();

            b.startIf().string("stableBciDeltas == null").end().startBlock();
            b.statement("stableBciDeltas = new int[8]");
            b.end().startElseIf().string("stableBciDeltas.length < stableBciDeltasIndex + 2").end().startBlock();
            b.statement("stableBciDeltas = Arrays.copyOf(stableBciDeltas, stableBciDeltas.length * 2)");
            b.end();

            b.statement("stableBciDeltas[stableBciDeltasIndex++] = physicalBci");
            b.statement("stableBciDeltas[stableBciDeltasIndex++] = delta");

            return ex;
        }

        private CodeExecutableElement createReplayFromLeaderBci() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "replayFromLeaderBci");
            ex.addParameter(new CodeVariableElement(type(int.class), "toBci"));
            BytecodeRootNodeElement.addJavadoc(ex, List.of(
                            "Replays the instruction rewriter on the bytecode range between the leader bci and toBci.",
                            "This helper should be called when applying a rewrite rule to obtain the rewrite state prior to the LHS."));

            CodeTreeBuilder b = ex.createBuilder();

            b.startAssign("bci").variable(leaderBci).end();
            b.startAssign(instructionRewriteState).staticReference(instructionRewriterElement.startState).end();

            List<InstructionModel> replayableInstructions = model.getInstructions().stream()//
                            .filter(i -> !i.isQuickening() && i.kind != InstructionKind.INVALIDATE && i.kind != InstructionKind.TRACE_INSTRUCTION)//
                            .toList();

            Map<EqualityCodeTree, List<InstructionModel>> caseGrouping = EqualityCodeTree.group(b, replayableInstructions, (InstructionModel instr, CodeTreeBuilder group) -> {
                group.startAssign(instructionRewriteState);
                InstructionEncoding encoding = instr.getInstructionEncoding();
                StepMethod step = instructionRewriterElement.getStepMethod(encoding);
                if (step == null) {
                    // No transitions for instructions with this encoding. Reset the state.
                    group.staticReference(instructionRewriterElement.startState);
                } else {
                    group.startStaticCall(step.method()).variable(instructionRewriteState).string("instruction").end();
                }
                group.end();

                group.statement("bci += " + encoding.length());
                group.statement("break");
            });

            b.startWhile().string("bci < toBci").end().startBlock();
            b.declaration(type(short.class), "instruction", BytecodeRootNodeElement.readInstruction("bc", "bci"));
            b.startSwitch().string("instruction").end().startBlock();

            for (var group : caseGrouping.entrySet()) {
                EqualityCodeTree key = group.getKey();
                for (InstructionModel instruction : group.getValue()) {
                    b.startCase().tree(parent.createInstructionConstant(instruction)).end();
                }
                b.startCaseBlock();
                b.tree(key.getTree());
                b.end();
            }

            b.end(); // switch
            b.end(); // while
            b.startAssert().string("bci == toBci").end();

            return ex;
        }

        private CodeExecutableElement createFixLocalsBeforeRewrite() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "fixLocalsBeforeRewrite");
            ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
            ex.addParameter(new CodeVariableElement(type(IntBinaryOperator.class), "remapBci"));
            BytecodeRootNodeElement.addJavadoc(ex, List.of(
                            "Fix up local table ranges that overlap or follow the rewritten range."));

            CodeTreeBuilder b = ex.createBuilder();
            b.startFor().string("int tableIndex = minLocalsTableFixupIndex; tableIndex < localsTableIndex; tableIndex += LOCALS_LENGTH").end().startBlock();
            b.declaration(type(int.class), "localStartBci", "locals[tableIndex + LOCALS_OFFSET_START_BCI]");
            b.startIf().string("startBci < localStartBci").end().startBlock();
            b.statement("locals[tableIndex + LOCALS_OFFSET_START_BCI] = remapBci.applyAsInt(startBci, localStartBci)");
            b.end();
            b.declaration(type(int.class), "localEndBci", "locals[tableIndex + LOCALS_OFFSET_END_BCI]");
            b.startIf().string("localEndBci != " + UNINIT + " && startBci < localEndBci").end().startBlock();
            b.statement("locals[tableIndex + LOCALS_OFFSET_END_BCI] = remapBci.applyAsInt(startBci, localEndBci)");
            b.end();
            b.end();

            return ex;
        }

        private CodeExecutableElement createFixExceptionHandlersBeforeRewrite() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "fixExceptionHandlersBeforeRewrite");
            ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
            ex.addParameter(new CodeVariableElement(type(IntBinaryOperator.class), "remapBci"));
            BytecodeRootNodeElement.addJavadoc(ex, List.of(
                            "Fix up emitted exception handler ranges that overlap or follow the rewritten range."));

            CodeTreeBuilder b = ex.createBuilder();
            b.startFor().string("int tableIndex = minHandlerTableFixupIndex; tableIndex < handlerTableSize; tableIndex += EXCEPTION_HANDLER_LENGTH").end().startBlock();
            b.declaration(type(int.class), "entryStartBci", "handlerTable[tableIndex + EXCEPTION_HANDLER_OFFSET_START_BCI]");
            b.startIf().string("startBci < entryStartBci").end().startBlock();
            b.statement("handlerTable[tableIndex + EXCEPTION_HANDLER_OFFSET_START_BCI] = remapBci.applyAsInt(startBci, entryStartBci)");
            b.end();
            b.declaration(type(int.class), "entryEndBci", "handlerTable[tableIndex + EXCEPTION_HANDLER_OFFSET_END_BCI]");
            b.startIf().string("startBci < entryEndBci").end().startBlock();
            b.statement("handlerTable[tableIndex + EXCEPTION_HANDLER_OFFSET_END_BCI] = remapBci.applyAsInt(startBci, entryEndBci)");
            b.end();
            b.end();

            return ex;
        }

        private CodeExecutableElement createFixOperationStackBeforeRewrite() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "fixOperationStackBeforeRewrite");
            ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
            ex.addParameter(new CodeVariableElement(type(IntBinaryOperator.class), "remapBci"));
            BytecodeRootNodeElement.addJavadoc(ex, List.of(
                            "Fix up operation stack entries with bcis that overlap or follow the rewritten range."));

            CodeTreeBuilder b = ex.createBuilder();

            buildOperationStackWalk(b, "rootOperationSp", () -> {
                Map<EqualityCodeTree, List<OperationModel>> caseGrouping = EqualityCodeTree.group(b, model.getOperations(), (OperationModel operation, CodeTreeBuilder group) -> {
                    emitRemapOperationBcis(group, operation);
                    group.statement("break");
                });

                b.startSwitch().string("operation.operation").end().startBlock();
                for (var entry : caseGrouping.entrySet()) {
                    for (OperationModel operation : entry.getValue()) {
                        b.startCase().tree(parent.createOperationConstant(operation)).end();
                    }
                    b.startBlock();
                    b.tree(entry.getKey().getTree());
                    b.end();
                }
                b.end(); // switch
            }, "this");

            return ex;
        }

        private void emitRemapOperationBcis(CodeTreeBuilder b, OperationModel operation) {
            if (operation == model.tryFinallyOperation || operation == model.tryCatchOtherwiseOperation || operation == model.tryCatchOperation) {
                b.startIf().string("operation.childCount == 0 /* still in try */").end().startBlock();
                b.declaration(type(int.class), "tryStartBci", operationStack.read(operation, operationFields.tryStartBci));
                b.startIf().string("startBci < tryStartBci").end().startBlock();
                b.tree(operationStack.write(operation, operationFields.tryStartBci, "remapBci.applyAsInt(startBci, tryStartBci)"));
                b.end();
                b.end();
            } else if (operation == model.sourceSectionPrefixOperation || operation == model.sourceSectionSuffixOperation) {
                b.declaration(type(int.class), "sourceStartBci", operationStack.read(operation, operationFields.startBci));
                b.startIf().string("startBci < sourceStartBci").end().startBlock();
                b.tree(operationStack.write(operation, operationFields.startBci, "remapBci.applyAsInt(startBci, sourceStartBci)"));
                b.end();
            } else if (operation.isCustomVariadic()) {
                b.declaration(type(int.class), "createVariadicBci", operationStack.read(operation, operationFields.createVariadicBci));
                b.startIf().string("createVariadicBci != ", UNINIT, " && startBci < createVariadicBci").end().startBlock();
                b.tree(operationStack.write(operation, operationFields.createVariadicBci, "remapBci.applyAsInt(startBci, createVariadicBci)"));
                b.end();
            }
            for (OperationField childBciField : operationStack.variables.operationToField.get(operation).stream().filter((field) -> field.childBci).toList()) {
                String childBciName = childBciField.name + "ToRemap";
                b.declaration(type(int.class), childBciName, operationStack.read(operation, childBciField));
                b.startIf().string(childBciName, " != ", UNINIT, " && ", childBciName, " != -1 && startBci < ", childBciName).end().startBlock();
                b.tree(operationStack.write(operation, childBciField, "remapBci.applyAsInt(startBci, " + childBciName + ")"));
                b.end();
            }
        }

        private CodeExecutableElement createFixStableBciDeltasBeforeRewrite() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "fixStableBciDeltasBeforeRewrite");
            ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
            ex.addParameter(new CodeVariableElement(type(IntBinaryOperator.class), "remapBci"));
            BytecodeRootNodeElement.addJavadoc(ex, List.of(
                            "Fix up previously-recorded rewritten BCI delta entries that overlap or follow the rewritten range."));

            CodeTreeBuilder b = ex.createBuilder();

            b.declaration(type(int.class), "firstAffected", "stableBciDeltasIndex");
            b.lineComment("Entries are sorted; scan backward to find the affected suffix.");
            b.startFor().string("int i = stableBciDeltasIndex - 2; i >= 0; i -= 2").end().startBlock();
            b.startIf().string("stableBciDeltas[i] <= startBci").end().startBlock();
            b.statement("break");
            b.end();
            b.statement("firstAffected = i");
            b.end();

            b.startIf().string("firstAffected == stableBciDeltasIndex").end().startBlock();
            b.returnStatement();
            b.end();

            b.declaration(type(int.class), "writeIndex", "firstAffected");
            b.lineComment("Remap entries from low-to-high.");
            b.startFor().string("int readIndex = firstAffected; readIndex < stableBciDeltasIndex; readIndex += 2").end().startBlock();
            b.declaration(type(int.class), "newPhysicalBci", "remapBci.applyAsInt(startBci, stableBciDeltas[readIndex])");
            b.declaration(type(int.class), "delta", "stableBciDeltas[readIndex + 1]");
            b.startIf().string("writeIndex > 0 && stableBciDeltas[writeIndex - 2] == newPhysicalBci").end().startBlock();
            b.lineComment("If entry maps to the same bci as the previous entry, combine them.");
            b.statement("stableBciDeltas[writeIndex - 1] += delta");
            b.end().startElseBlock();
            b.lineComment("Else, emit new entry.");
            b.statement("stableBciDeltas[writeIndex] = newPhysicalBci");
            b.statement("stableBciDeltas[writeIndex + 1] = delta");
            b.statement("writeIndex += 2");
            b.end();
            b.end();

            b.statement("stableBciDeltasIndex = writeIndex");

            return ex;
        }

        private CodeExecutableElement createFixBuilderStateBeforeRewrite() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "fixBuilderStateBeforeRewrite");
            ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
            ex.addParameter(new CodeVariableElement(type(IntBinaryOperator.class), "remapBci"));
            BytecodeRootNodeElement.addJavadoc(ex, List.of("Remaps builder state that may contain bci values invalidated by rewriting."));

            CodeTreeBuilder b = ex.createBuilder();

            b.startStatement().startCall(null, fixExceptionHandlersBeforeRewriteMethod).string("startBci").string("remapBci").end(2);
            if (model.enableBlockScoping) {
                b.startStatement().startCall(null, fixLocalsBeforeRewriteMethod).string("startBci").string("remapBci").end(2);
            }
            b.startStatement().startCall(null, fixSourcesBeforeRewriteMethod).string("startBci").string("remapBci").end(2);
            b.startStatement().startCall(null, fixStableBciDeltasBeforeRewriteMethod).string("startBci").string("remapBci").end(2);
            b.startStatement().startCall(null, fixOperationStackBeforeRewriteMethod).string("startBci").string("remapBci").end(2);

            return ex;
        }

        private void emitAssertInstruction(CodeTreeBuilder b, InstructionModel instruction, String startBci, int offset) {
            if (offset < 0) {
                throw new AssertionError("Invalid offset");
            }
            b.startAssert();
            String opcodeBci = (offset == 0) ? startBci : startBci + " + " + offset;
            b.string(BytecodeRootNodeElement.readShortSafe("bc", opcodeBci)).string(" == ").tree(parent.createInstructionConstant(instruction));
            b.end();
        }

        private int getRewritePatternLength(InstructionRewriteRuleModel rewriteRule) {
            ResolvedInstructionPatternModel lastInstruction = rewriteRule.lhs[rewriteRule.lhs.length - 1];
            return lastInstruction.offset() + lastInstruction.instruction().getInstructionLength();
        }

        private int getInstructionOffsetInPattern(InstructionRewriteRuleModel rewriteRule, int instructionIndex) {
            ResolvedInstructionPatternModel instruction = rewriteRule.lhs[instructionIndex];
            return instruction.offset();
        }

        private int getImmediateOffsetInPattern(InstructionRewriteRuleModel rewriteRule, ImmediateReference immediateReference) {
            ResolvedInstructionPatternModel containingInstruction = rewriteRule.lhs[immediateReference.instructionIndex()];
            ResolvedImmediate immediate = containingInstruction.immediates()[immediateReference.immediateIndex()];
            return getInstructionOffsetInPattern(rewriteRule, immediateReference.instructionIndex()) + immediate.offset();
        }

        private CodeTree createImmediateConstraintCondition(InstructionRewriteRuleModel rewriteRule, Map<String, CodeVariableElement> immediateLocals, ResolvedImmediate resolvedImmediate,
                        ImmediateReference immediateReference) {
            CodeTreeBuilder b = CodeTreeBuilder.createBuilder();
            if (resolvedImmediate instanceof ResolvedBinding binding && binding.constraint() != null) {
                b.variable(immediateLocals.get(binding.name()));
            } else if (resolvedImmediate instanceof ResolvedLiteral literal) {
                b.string(formatImmediateLiteral(literal));
            } else {
                return null;
            }
            CodeTree readImmediate = BytecodeRootNodeElement.readImmediateWithOffset("bc", "startBci", resolvedImmediate.immediate(), getImmediateOffsetInPattern(rewriteRule, immediateReference));
            b.string(" != ").tree(readImmediate);
            return b.build();
        }

        private static String formatImmediateLiteral(ResolvedLiteral literal) {
            long value = literal.value();
            ImmediateWidth width = literal.immediate().encoding().width();
            return switch (width) {
                case NONE -> throw new AssertionError("Non-encoded immediates cannot be used in instruction patterns.");
                case BYTE -> "(byte) " + value;
                case SHORT -> "(short) " + value;
                case INT -> Long.toString(value);
                case LONG -> value + "L";
            };
        }

        private Map<String, ImmediateReference> getImmediatesToLoad(InstructionRewriteRuleModel rewriteRule) {
            Map<String, ImmediateReference> result = new HashMap<>();
            for (ResolvedInstructionPatternModel instructionPattern : rewriteRule.lhs) {
                for (ResolvedImmediate immediatePattern : instructionPattern.immediates()) {
                    if (immediatePattern instanceof ResolvedBinding binding && binding.constraint() != null) {
                        result.put(binding.name(), binding.constraint());
                    }
                }
            }
            for (ResolvedInstructionPatternModel instructionPattern : rewriteRule.rhs) {
                for (ResolvedImmediate immediatePattern : instructionPattern.immediates()) {
                    if (immediatePattern instanceof ResolvedWildcard) {
                        throw new AssertionError("All immediates on the rhs of a rewrite rule should be bound.");
                    }
                    if (immediatePattern instanceof ResolvedBinding binding) {
                        if (binding.constraint() == null) {
                            throw new AssertionError("All immediate bindings on the rhs of a rewrite rule should be bound.");
                        }
                        result.put(binding.name(), binding.constraint());
                    }
                }
            }
            return result;
        }

        private CodeExecutableElement createRegisterUnresolvedLabel() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "registerUnresolvedLabel");
            ex.addParameter(new CodeVariableElement(types.BytecodeLabel, "label"));
            ex.addParameter(new CodeVariableElement(type(int.class), "immediateBci"));
            ex.addParameter(new CodeVariableElement(type(int.class), "stackValueCount"));

            CodeTreeBuilder b = ex.createBuilder();
            b.statement("BytecodeLabelImpl impl = (BytecodeLabelImpl) label");

            b.startIf().string("impl.unresolved0 == -1").end().startBlock();
            b.statement("impl.numStackValuesAtFirstBranch = stackValueCount");
            b.statement("impl.unresolved0 = immediateBci");
            b.statement("return");
            b.end();

            b.startAssert().string("impl.numStackValuesAtFirstBranch <= stackValueCount").end();

            b.startIf().string("impl.unresolved1 == -1").end().startBlock();
            b.statement("impl.unresolved1 = immediateBci");
            b.statement("return");
            b.end();

            b.declaration(type(int.class), "index", "impl.unresolvedCount++");
            b.declaration(type(int[].class), "array", "impl.unresolvedArray");
            b.startIf().string("array == null").end().startBlock();
            b.statement("array = impl.unresolvedArray = new int[4]");
            b.end().startElseIf().string("index >= array.length").end().startBlock();
            b.statement("array = impl.unresolvedArray = Arrays.copyOf(array, array.length * 2)");
            b.end();
            b.statement("array[index] = immediateBci");
            return ex;
        }

        private CodeExecutableElement createResolveUnresolvedLabel() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "resolveUnresolvedLabel");
            ex.addParameter(new CodeVariableElement(types.BytecodeLabel, "label"));
            ex.addParameter(new CodeVariableElement(type(int.class), "stackValueCount"));

            CodeTreeBuilder b = ex.createBuilder();
            b.statement("BytecodeLabelImpl impl = (BytecodeLabelImpl) label");
            b.statement("assert !impl.isDefined()");
            b.statement("impl.bci = ", requestLeaderBci("this", "label definition"));

            b.startIf().string("impl.unresolved0 != -1").end().startBlock();
            b.startIf().string("impl.numStackValuesAtFirstBranch < stackValueCount").end().startBlock();
            b.startThrow().startCall("failState");
            b.doubleQuote("Cannot branch to a label with more live stack values than at the branch. The branch at bytecode index %d has %d live stack values, but the label has %d.");
            b.string(formatBciOffset("impl.unresolved0", -model.branchInstruction.getImmediate(ImmediateKind.BYTECODE_INDEX).offset()));
            b.string("impl.numStackValuesAtFirstBranch");
            b.string("stackValueCount");
            b.end().end();
            b.end();
            b.statement(BytecodeRootNodeElement.writeInt("this.bc", "impl.unresolved0", "impl.bci"));
            b.end();

            b.startIf().string("impl.unresolved1 != -1").end().startBlock();
            b.statement(BytecodeRootNodeElement.writeInt("this.bc", "impl.unresolved1", "impl.bci"));
            b.end();

            b.startFor().string("int i = 0; i < impl.unresolvedCount; i++").end().startBlock();
            b.statement(BytecodeRootNodeElement.writeInt("this.bc", "impl.unresolvedArray[i]", "impl.bci"));
            b.end();

            return ex;
        }

        private CodeExecutableElement createToString() {
            CodeExecutableElement ex = GeneratorUtils.override(declaredType(Object.class), "toString");
            CodeTreeBuilder b = ex.createBuilder();

            b.startDeclaration(type(StringBuilder.class), "b").startNew(type(StringBuilder.class)).end().end();
            b.startStatement().startCall("b.append").startGroup().typeLiteral(this.asType()).string(".getSimpleName()").end().end().end();
            b.startStatement().startCall("b.append").doubleQuote("[").end().end();
            b.startStatement().startCall("b.append").doubleQuote("bytecodeIndex=").end().startCall(".append").string("this.bci").end().end();
            b.startStatement().startCall("b.append").doubleQuote(", stackPointer=").end().startCall(".append").string("this.currentStackHeight").end().end();
            b.startStatement().startCall("b.append").doubleQuote(", operations=").end().end();
            b.startStatement().startCall("b.append").string("System.lineSeparator()").end().end();

            // for operation stacks
            b.startFor().string("int i = this.operationSp - 1; i >= 0; i--").end().startBlock();
            b.startStatement().startCall("b.append").doubleQuote("    [").end().end();

            b.startStatement().startCall("b.append").string("String.format(\"%03d\", i)").end().end();
            b.startStatement().startCall("b.append").doubleQuote("] ").end().end();
            b.startStatement().startCall("b.append").string("this.operationStack[i].toString()").end().end();
            b.startStatement().startCall("b.append").string("System.lineSeparator()").end().end();
            b.end(); // for

            b.startStatement().startCall("b.append").doubleQuote("    instructions=").end().end();
            b.startStatement().startCall("b.append").string("System.lineSeparator()").end().end();

            b.declaration(type(Object[].class), "tempConstants", "constants.create()");
            b.declaration(type(byte[].class), "tempBytecodes", "Arrays.copyOf(this.bc, this.bci)");
            b.startFor().string("int currentBci = 0; currentBci < bci; ").end().startBlock();
            b.declaration(type(int.class), "opcode", BytecodeRootNodeElement.readInstruction("this.bc", "currentBci"));
            b.startStatement().startCall("b.append").doubleQuote("       ").end().end();
            b.startStatement().startCall("b.append").startNew(parent.instructionImpl.asType()).string("null").string("currentBci").string("opcode").string("tempBytecodes").string(
                            "tempConstants").end().end().end();
            b.startStatement().startCall("b.append").string("System.lineSeparator()").end().end();
            b.startAssign("currentBci").string("currentBci + ").tree(parent.instructionsElement.call("getLength", "opcode")).end();

            b.end(); // for

            b.startIf().string("parent != null").end().startBlock();
            b.startStatement().startCall("b.append").doubleQuote("  parent=").end().end();
            b.startStatement().startCall("b.append").string("parent.toString()").end().end();

            b.end();

            b.statement("return b.toString()");
            return ex;
        }
    }

    final class BuilderSourceInfoTable {
        // Builder methods for SourceSection take attributes + a tag.
        private static final int BUILDER_METHOD_PARAM_COUNT = 1 + SourceInfoTable.NUM_ATTRIBUTES;
        private static final int SUFFIX_NEXT_NODE_ID_ATTRIBUTE = 0;
        private static final int SUFFIX_NEXT_PATCH_INDEX_ATTRIBUTE = 1;
        private static final int MAX_COMPRESSED_SOURCE_INFO_ENTRY_LENGTH = 1 + (3 + SourceInfoTable.NUM_ATTRIBUTES) * 5;

        private final CodeVariableElement sourceSectionSuffixTag;
        private final Map<SourceSectionKind, CodeVariableElement> tags;
        private CodeVariableElement tagOffset;
        private CodeVariableElement rootIndexOffset;
        private CodeVariableElement sequenceNumberOffset;
        private CodeVariableElement entryLengthVariable;

        BuilderSourceInfoTable() {
            // Identifies builder table entries that need to be patched.
            this.sourceSectionSuffixTag = addConstant("TAG_SUFFIX", -2);
            this.tags = new EnumMap<>(SourceSectionKind.class);
            for (SourceSectionKind kind : SourceSectionKind.values()) {
                tags.put(kind, addConstant("TAG_" + kind, tags.size() + 1));
            }
        }

        void lazyInit() {
            int offset = parent.sourceInfoTable.entryLength;
            // Builder entries carry metadata that is stripped by finalizeSourceInfoTable.
            this.tagOffset = addConstant("OFFSET_TAG", offset++);
            this.rootIndexOffset = addConstant("OFFSET_ROOT_INDEX", offset++);
            this.sequenceNumberOffset = addConstant("OFFSET_SEQUENCE_NUMBER", offset++);
            this.entryLengthVariable = addConstant("ENTRY_LENGTH", offset);

            for (SourceSectionKind kind : SourceSectionKind.values()) {
                if (kind == SourceSectionKind.UNAVAILABLE) {
                    BuilderElement.this.addAll(createUnavailableSourceSectionBuilderMethods());
                } else {
                    BuilderElement.this.addAll(createSourceSectionKindBuilderMethods(kind));
                }
            }
            BuilderElement.this.addAll(createEndPrefixBeginSuffixBuilderMethods());

            if (model.enableCompressedSources) {
                BuilderElement.this.add(createAppendVarint());
            }
            BuilderElement.this.add(createFinalizeSourceInfoTable());
            BuilderElement.this.add(createDoEmitRootSourceInfo());
            rootStackElement.add(createDoEmitSourceInfo());
            rootStackElement.add(createDoPatchSourceInfo());
            rootStackElement.add(createSourceInfoMatches());
        }

        private CodeVariableElement addConstant(String name, int value) {
            CodeVariableElement result = new CodeVariableElement(Set.of(PRIVATE, STATIC, FINAL), type(int.class), "BUILDER_SOURCE_INFO_" + name);
            result.createInitBuilder().string(value);
            BuilderElement.this.add(result);
            return result;
        }

        public List<CodeExecutableElement> createUnavailableSourceSectionBuilderMethods() {
            String operationName = parent.model.sourceSectionPrefixOperation.builderName;
            if (model.sourceSectionPrefixOperation.operationBeginArguments.length != BUILDER_METHOD_PARAM_COUNT) {
                throw new AssertionError();
            }

            CodeExecutableElement begin = new CodeExecutableElement(Set.of(PUBLIC), type(void.class), "beginSourceSectionUnavailable");
            BytecodeRootNodeElement.addJavadoc(begin, """
                            Begins a built-in SourceSection operation with an {@link Source#createUnavailableSection() unavailable} source section.

                            @see #begin%s(%s)
                            @see #endSourceSectionUnavailable()
                            """.formatted(operationName, nIntParams(BUILDER_METHOD_PARAM_COUNT)));
            begin.createBuilder().tree(callSourceSectionBuilderMethod("begin" + operationName, SourceSectionKind.UNAVAILABLE, List.of()));

            CodeExecutableElement end = new CodeExecutableElement(Set.of(PUBLIC), type(void.class), "endSourceSectionUnavailable");
            BytecodeRootNodeElement.addJavadoc(end, """
                            Ends a built-in SourceSection operation with an {@link Source#createUnavailableSection() unavailable} source section.

                            @see #end%s()
                            @see #beginSourceSectionUnavailable()
                            """.formatted(operationName));
            end.createBuilder().startStatement().startCall("end" + operationName).end(2);

            return List.of(begin, end);
        }

        private List<CodeExecutableElement> createSourceSectionKindBuilderMethods(SourceSectionKind kind) {
            if (model.sourceSectionPrefixOperation.operationBeginArguments.length != BUILDER_METHOD_PARAM_COUNT) {
                throw new AssertionError();
            }
            if (model.sourceSectionSuffixOperation.operationEndArguments.length != BUILDER_METHOD_PARAM_COUNT) {
                throw new AssertionError();
            }

            String paramSpec = nIntParams(kind.attributes.length);
            List<CodeVariableElement> params = new ArrayList<>();
            for (String attribute : kind.attributes) {
                params.add(new CodeVariableElement(type(int.class), attribute));
            }

            CodeExecutableElement begin = new CodeExecutableElement(Set.of(PUBLIC), type(void.class), "beginSourceSection");
            begin.getParameters().addAll(params);
            BytecodeRootNodeElement.addJavadoc(begin, """
                            Begins a built-in SourceSection prefix operation. The parameter(s) are passed as arguments to {@link Source#createSection(%s)}.

                            @see #beginSourceSectionPrefix(%s)
                            @see #endSourceSection()
                            """.formatted(paramSpec, nIntParams(BUILDER_METHOD_PARAM_COUNT)));
            begin.createBuilder().tree(callSourceSectionBuilderMethod("beginSourceSectionPrefix", kind, params));

            CodeExecutableElement end = new CodeExecutableElement(Set.of(PUBLIC), type(void.class), "endSourceSection");
            end.getParameters().addAll(params);
            BytecodeRootNodeElement.addJavadoc(end, """
                            Ends a built-in SourceSection suffix operation. The parameter(s) are passed as arguments to {@link Source#createSection(%s)}.

                            @see #endSourceSectionSuffix(%s)
                            @see #beginSourceSection()
                            """.formatted(paramSpec, nIntParams(BUILDER_METHOD_PARAM_COUNT)));
            end.createBuilder().tree(callSourceSectionBuilderMethod("endSourceSectionSuffix", kind, params));

            return List.of(begin, end);
        }

        private List<CodeExecutableElement> createEndPrefixBeginSuffixBuilderMethods() {
            List<String> relatedBegins = new ArrayList<>();
            List<String> relatedEnds = new ArrayList<>();
            for (SourceSectionKind kind : SourceSectionKind.values()) {
                if (kind == SourceSectionKind.UNAVAILABLE) {
                    continue;
                }
                String paramSpec = nIntParams(kind.attributes.length);
                relatedBegins.add("@see #beginSourceSection(" + paramSpec + ")");
                relatedEnds.add("@see #endSourceSection(" + paramSpec + ")");
            }

            CodeExecutableElement begin = new CodeExecutableElement(Set.of(PUBLIC), type(void.class), "beginSourceSection");
            BytecodeRootNodeElement.addJavadoc(begin, """
                            Begins a built-in SourceSection suffix operation.

                            @see #beginSourceSectionSuffix()
                            %s
                            """.formatted(String.join("\n", relatedEnds)));
            begin.createBuilder().statement("beginSourceSectionSuffix()");

            CodeExecutableElement end = new CodeExecutableElement(Set.of(PUBLIC), type(void.class), "endSourceSection");
            BytecodeRootNodeElement.addJavadoc(end, """
                            Ends a built-in SourceSection prefix operation.

                            @see #endSourceSectionPrefix()
                            %s
                            """.formatted(String.join("\n", relatedBegins)));
            end.createBuilder().statement("endSourceSectionPrefix()");

            return List.of(begin, end);
        }

        private CodeExecutableElement createDoEmitSourceInfo() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "doEmitSourceInfo");
            BytecodeRootNodeElement.addJavadoc(ex, List.of(
                            "Emits source information, coalescing it with the previous entry when possible.",
                            "The result should only be used to add newly emitted entries to suffix SourceSection patch lists.",
                            "@return the index of the newly emitted entry, or {@code -1} if no entry needs to be patched"));
            ex.addParameter(new CodeVariableElement(type(int.class), "sourceIndex"));
            ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
            ex.addParameter(new CodeVariableElement(type(int.class), "endBci"));
            List<CodeVariableElement> attrParams = new ArrayList<>();
            for (int i = 0; i < SourceInfoTable.NUM_ATTRIBUTES; i++) {
                CodeVariableElement param = new CodeVariableElement(type(int.class), "attr" + (i + 1));
                attrParams.add(param);
                ex.addParameter(param);
            }
            ex.addParameter(new CodeVariableElement(type(int.class), "tag"));
            CodeVariableElement rootIndex = new CodeVariableElement(type(int.class), "rootIndex");
            CodeVariableElement sequenceNumber = new CodeVariableElement(type(int.class), "sequenceNumber");
            ex.addParameter(rootIndex);
            ex.addParameter(sequenceNumber);

            CodeTreeBuilder b = ex.createBuilder();

            b.startIf().string("this.rootOperationSp == -1 || startBci == endBci").end().startBlock();
            b.statement("return -1");
            b.end();

            b.declaration(type(int.class), "index", "this.sourceInfoIndex");
            b.startDeclaration(type(int.class), "prevIndex");
            b.string("index - ").variable(entryLengthVariable);
            b.end();

            b.startIf().string("prevIndex >= 0").end().startBlock();
            b.lineComment("We may be able to reuse the last entry. Check if they're compatible.");
            b.declaration(type(int.class), "prevStartBci", SourceInfoTable.loadElement("this.sourceInfo", "prevIndex", parent.sourceInfoTable.startBciOffset));
            b.declaration(type(int.class), "prevEndBci", SourceInfoTable.loadElement("this.sourceInfo", "prevIndex", parent.sourceInfoTable.endBciOffset));

            CodeTree checkSourceInfoMatches = CodeTreeBuilder.createBuilder() //
                            .startCall("sourceInfoMatches") //
                            .string("this.sourceInfo").string("prevIndex").variable(rootIndex).variable(sequenceNumber).end() //
                            .build();
            b.startIf();
            b.string("startBci == prevStartBci && endBci == prevEndBci && ").tree(checkSourceInfoMatches).end().startBlock();
            b.lineComment("duplicate entry");
            b.statement("return -1");
            b.end();
            b.startElseIf().string("startBci == prevEndBci && ").tree(checkSourceInfoMatches).end().startBlock();
            b.lineComment("contiguous entry");
            b.startStatement().tree(SourceInfoTable.loadElement("this.sourceInfo", "prevIndex", parent.sourceInfoTable.endBciOffset)).string(" = endBci").end();
            b.statement("return -1");
            b.end();

            b.end();

            b.startIf().string("index >= this.sourceInfo.length").end().startBlock();
            b.statement("this.sourceInfo = Arrays.copyOf(this.sourceInfo, this.sourceInfo.length * 2)");
            b.end();

            b.statement(writeElement("this.sourceInfo", "index", parent.sourceInfoTable.startBciOffset, "startBci"));
            b.statement(writeElement("this.sourceInfo", "index", parent.sourceInfoTable.endBciOffset, "endBci"));
            b.statement(writeElement("this.sourceInfo", "index", parent.sourceInfoTable.sourceOffset, "sourceIndex"));
            for (int i = 0; i < SourceInfoTable.NUM_ATTRIBUTES; i++) {
                b.statement(writeElement("this.sourceInfo", "index", parent.sourceInfoTable.attributeOffsets.get(i), attrParams.get(i)));
            }
            b.statement(writeElement("this.sourceInfo", "index", tagOffset, "tag"));
            b.statement(writeElement("this.sourceInfo", "index", rootIndexOffset, rootIndex));
            b.statement(writeElement("this.sourceInfo", "index", sequenceNumberOffset, sequenceNumber));
            b.startAssign("this.sourceInfoIndex").string("index + ").variable(entryLengthVariable).end();

            b.statement("return index");

            return ex;
        }

        // @formatter:off
        // The current encoding for compressed sources looks like:
        // +-------------+------+--------------------------------------------------------+
        // | Field       | Size | Meaning                                                |
        // +-------------+------+--------------------------------------------------------+
        // | entryLength | 1    | byte length of this whole entry, including this byte   |
        // | startBci    | var  | unsigned start BCI                                     |
        // | endBci      | var  | unsigned(endBci - startBci)                            |
        // | sourceIndex | var  | unsigned index                                         |
        // | attr1       | var  | unsigned(attr1 + 2)                                    |
        // | attr2       | var  | unsigned(attr2 + 2)                                    |
        // | ...                                                                         |
        // | attrN       | var  | unsigned(attrN + 2)                                    |
        // +-------------+------+--------------------------------------------------------+
        // Entries start at index 0 and each entry is prefixed by a one-byte length for the entire entry.
        // Nonempty tables end with a one-byte footer containing the last entry's length (excluding the footer).
        // Empty tables have no footer.
        // Varints are written most-significant 7-bit group first; the high bit marks continuation.
        // Additionally, attributes use -1 to indicate unavailable info and -2 to indicate unspecified attributes.
        // Thus, zero encodes -2, one encodes -1, and the value of every attribute is shifted by 2.
        // @formatter:on
        private CodeExecutableElement createFinalizeSourceInfoTable() {
            if (!model.enableCompressedSources) {
                CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), arrayOf(type(int.class)), "finalizeSourceInfoTable");
                ex.addParameter(new CodeVariableElement(arrayOf(type(int.class)), "builderSourceInfo"));
                ex.addParameter(new CodeVariableElement(type(int.class), "builderTableLength"));
                BytecodeRootNodeElement.addJavadoc(ex, "Converts the builder source info table into a source info table that can be used by the bytecode interpreter.");

                CodeTreeBuilder b = ex.createBuilder();

                b.startAssert().string("builderTableLength % ").variable(entryLengthVariable).string(" == 0").end();
                b.startIf().string("builderTableLength == 0").end().startBlock();
                b.startReturn().string(BytecodeRootNodeElement.EMPTY_INT_ARRAY).end();
                b.end();

                b.startDeclaration(type(int.class), "length");
                b.startParentheses().string("builderTableLength / ").variable(entryLengthVariable).end().string(" * ").variable(parent.sourceInfoTable.entryLengthVariable);
                b.end();

                b.startDeclaration(arrayOf(type(int.class)), "sourceInfo");
                b.startNewArray(arrayOf(type(int.class)), CodeTreeBuilder.singleString("length")).end();
                b.end();

                b.declaration(type(int.class), "i", "0");
                b.declaration(type(int.class), "j", "0");

                b.startWhile().string("i < builderTableLength").end().startBlock();
                b.startStatement().startStaticCall(type(System.class), "arraycopy");
                b.string("builderSourceInfo").string("i");
                b.string("sourceInfo").string("j");
                b.variable(parent.sourceInfoTable.entryLengthVariable);
                b.end(2);
                b.startStatement().string("i += ").variable(entryLengthVariable).end();
                b.startStatement().string("j += ").variable(parent.sourceInfoTable.entryLengthVariable).end();
                b.end();

                b.startReturn().string("sourceInfo").end();

                return ex;
            }

            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), arrayOf(type(byte.class)), "finalizeSourceInfoTable");
            ex.addParameter(new CodeVariableElement(arrayOf(type(int.class)), "sourceInfo"));
            ex.addParameter(new CodeVariableElement(type(int.class), "builderTableLength"));
            BytecodeRootNodeElement.addJavadoc(ex, "Converts the builder source info table into a compressed source info table that can be used by the bytecode interpreter.");

            CodeTreeBuilder b = ex.createBuilder();

            b.startAssert().string("builderTableLength % ").variable(entryLengthVariable).string(" == 0").end();
            b.startIf().string("builderTableLength == 0").end().startBlock();
            b.startReturn().string(BytecodeRootNodeElement.EMPTY_BYTE_ARRAY).end();
            b.end();

            b.declaration(arrayOf(type(byte.class)), "compressedSourceInfo", "new byte[Math.max(16, builderTableLength)]");
            b.declaration(type(int.class), "compressedSourceInfoIndex", "0");
            b.declaration(type(int.class), "lastEntryLength", "0");
            b.declaration(type(int.class), "maxCompressedSourceInfoEntryLength", Integer.toString(MAX_COMPRESSED_SOURCE_INFO_ENTRY_LENGTH));
            b.startFor().string("int entryIndex = 0; entryIndex < builderTableLength; entryIndex += ").variable(entryLengthVariable).end().startBlock();
            b.startIf().string("compressedSourceInfoIndex + maxCompressedSourceInfoEntryLength + ").variable(parent.sourceInfoTable.footerLengthVariable).string(
                            " > compressedSourceInfo.length").end().startBlock();
            b.startAssign("compressedSourceInfo").startStaticCall(type(Arrays.class), "copyOf");
            b.string("compressedSourceInfo");
            b.startStaticCall(type(Math.class), "max").string("compressedSourceInfo.length * 2");
            b.startGroup().string("compressedSourceInfoIndex + maxCompressedSourceInfoEntryLength + ").variable(parent.sourceInfoTable.footerLengthVariable).end();
            b.end();
            b.end(2);
            b.end();
            b.declaration(type(int.class), "entryStartIndex", "compressedSourceInfoIndex");
            b.declaration(type(int.class), "entryLengthIndex", "compressedSourceInfoIndex++");
            b.declaration(type(int.class), "startBci", SourceInfoTable.loadElement("sourceInfo", "entryIndex", parent.sourceInfoTable.startBciOffset));
            b.declaration(type(int.class), "endBci", SourceInfoTable.loadElement("sourceInfo", "entryIndex", parent.sourceInfoTable.endBciOffset));
            emitAppendCompressedSourceInfoElement(b, "startBci", false);
            b.declaration(type(int.class), "endBciDelta", "endBci - startBci");
            emitAppendCompressedSourceInfoElement(b, "endBciDelta", false);
            emitAppendCompressedSourceInfoElement(b, SourceInfoTable.loadElement("sourceInfo", "entryIndex", parent.sourceInfoTable.sourceOffset).toString(), false);
            b.declaration(type(int.class), "attrStart", "compressedSourceInfoIndex");
            for (int i = 0; i < SourceInfoTable.NUM_ATTRIBUTES; i++) {
                emitAppendCompressedSourceInfoElement(b, SourceInfoTable.loadElement("sourceInfo", "entryIndex", parent.sourceInfoTable.attributeOffsets.get(i)).toString(), true);
            }

            b.startIf().tree(SourceInfoTable.loadElement("sourceInfo", "entryIndex", tagOffset)).string(" == ").variable(sourceSectionSuffixTag).end().startBlock();
            b.startAssert().string("entryIndex + ").variable(entryLengthVariable).string(" == builderTableLength").end();
            b.lineComment("Reserve the maximum attribute encoding size for this suffix entry, which may be patched later.");
            b.statement("compressedSourceInfoIndex = attrStart + " + SourceInfoTable.NUM_ATTRIBUTES * 5);
            b.end();
            b.declaration(type(int.class), "entryLength", "compressedSourceInfoIndex - entryStartIndex");
            b.startAssert().string("entryLength <= 0xFF").end();
            b.statement("compressedSourceInfo[entryLengthIndex] = (byte) entryLength");
            b.statement("lastEntryLength = entryLength");
            b.end();
            b.statement("compressedSourceInfo[compressedSourceInfoIndex] = (byte) lastEntryLength");
            b.startStatement().string("compressedSourceInfoIndex += ").variable(parent.sourceInfoTable.footerLengthVariable).end();
            b.startReturn().startStaticCall(type(Arrays.class), "copyOf").string("compressedSourceInfo").string("compressedSourceInfoIndex").end().end();

            return ex;
        }

        private CodeExecutableElement createAppendVarint() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE, STATIC), type(int.class), "appendVarint");
            ex.addParameter(new CodeVariableElement(arrayOf(type(byte.class)), "info"));
            ex.addParameter(new CodeVariableElement(type(int.class), "index"));
            ex.addParameter(new CodeVariableElement(type(int.class), "encoded"));
            CodeTreeBuilder b = ex.createBuilder();
            b.declaration(type(int.class), "writeIndex", "index");
            b.declaration(type(int.class), "encodedBytes", "1");
            b.startFor().string("int remaining = encoded >>> 7; remaining != 0; remaining >>>= 7").end().startBlock();
            b.statement("encodedBytes++");
            b.end();
            b.startFor().string("int shift = (encodedBytes - 1) * 7; shift > 0; shift -= 7").end().startBlock();
            b.statement("info[writeIndex++] = (byte) (((encoded >>> shift) & 0x7F) | 0x80)");
            b.end();
            b.statement("info[writeIndex++] = (byte) (encoded & 0x7F)");
            b.startReturn().string("writeIndex").end();
            return ex;
        }

        private void emitAppendCompressedSourceInfoElement(CodeTreeBuilder b, String value, boolean needsAttributeOffset) {
            String encoded = needsAttributeOffset ? "(" + value + " + 2)" : value;
            b.statement("compressedSourceInfoIndex = appendVarint(compressedSourceInfo, compressedSourceInfoIndex, " + encoded + ")");
        }

        private CodeExecutableElement createDoEmitRootSourceInfo() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE),
                            type(void.class), "doEmitRootSourceInfo");
            ex.addParameter(new CodeVariableElement(type(int.class), "nodeId"));
            CodeTreeBuilder b = ex.createBuilder();

            b.startIf().string("!parseSources").end().startBlock();
            b.lineComment("Nothing to do here without sources");
            b.statement("return");
            b.end();

            /**
             * Walk the entire operation stack (past any root operations) and find enclosing source
             * sections. The entire root node's bytecode range is covered by the source section.
             */
            b.declaration(rootStackElement.asType(), "currentState", "state");
            b.startWhile().string("currentState != null").end().startBlock();
            buildOperationStackWalk(b, "0", () -> {
                b.startSwitch().string("operation.operation").end().startBlock();

                b.startCase().tree(parent.createOperationConstant(model.sourceSectionPrefixOperation)).end();
                b.startBlock();
                emitPrefixSourceInfo(b, "operation", "0", "state.bci");
                b.statement("return");
                b.end();

                b.startCase().tree(parent.createOperationConstant(model.sourceSectionSuffixOperation)).end();
                b.startBlock();
                emitUnresolvedSuffixSourceInfo(b, "operation", "0", "state.bci", "nodeId");
                b.statement("return");
                b.end();

                b.end(); // switch
            }, "currentState");
            b.statement("currentState = currentState.parent");
            b.end();

            return ex;
        }

        private CodeExecutableElement createDoPatchSourceInfo() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "doPatchSourceInfo");
            ex.addParameter(new CodeVariableElement(generic(ArrayList.class, parent.asType()), "nodes"));
            ex.addParameter(new CodeVariableElement(type(int.class), "initialNodeId"));
            ex.addParameter(new CodeVariableElement(type(int.class), "initialPatchIndex"));
            CodeVariableElement tag = new CodeVariableElement(type(int.class), "tag");
            List<CodeVariableElement> dataParams = new ArrayList<>();
            for (int i = 0; i < SourceInfoTable.NUM_ATTRIBUTES; i++) {
                CodeVariableElement param = new CodeVariableElement(type(int.class), "data" + (i + 1));
                dataParams.add(param);
                ex.addParameter(param);
            }
            ex.addParameter(tag);
            ex.addParameter(new CodeVariableElement(type(int.class), "expectedRootIndex"));
            ex.addParameter(new CodeVariableElement(type(int.class), "expectedSequenceNumber"));

            CodeTreeBuilder b = ex.createBuilder();

            b.declaration(type(int.class), "nodeId", "initialNodeId");
            b.declaration(type(int.class), "patchIndex", "initialPatchIndex");

            b.startWhile().string("patchIndex != ", UNINIT).end().startBlock();

            b.declaration(type(int.class), "nextNodeId");
            b.declaration(type(int.class), "nextPatchIndex");

            b.startIf().string("nodeId == ", UNINIT).end().startBlock();
            b.lineComment("Patch current node's builder source info table.");
            b.declaration(type(int[].class), "info", "this.sourceInfo");

            b.declaration(type(int.class), "entryTag", SourceInfoTable.loadElement("info", "patchIndex", tagOffset));
            b.startIf().string("entryTag != ").variable(sourceSectionSuffixTag).end().startBlock();
            b.startThrow().startNew(type(AssertionError.class)).doubleQuote("Tried to patch non-suffix source table entry.").end(2);
            b.end();

            b.startAssign("nextNodeId").tree(SourceInfoTable.loadElement("info", "patchIndex", parent.sourceInfoTable.attributeOffsets.get(SUFFIX_NEXT_NODE_ID_ATTRIBUTE))).end();
            b.startAssign("nextPatchIndex").tree(SourceInfoTable.loadElement("info", "patchIndex", parent.sourceInfoTable.attributeOffsets.get(SUFFIX_NEXT_PATCH_INDEX_ATTRIBUTE))).end();
            b.startAssert().tree(SourceInfoTable.loadElement("info", "patchIndex", rootIndexOffset)) //
                            .string(" == expectedRootIndex").end();
            b.startAssert().tree(SourceInfoTable.loadElement("info", "patchIndex", sequenceNumberOffset)) //
                            .string(" == expectedSequenceNumber").end();
            for (int i = 0; i < SourceInfoTable.NUM_ATTRIBUTES; i++) {
                b.statement(writeElement("info", "patchIndex", parent.sourceInfoTable.attributeOffsets.get(i), dataParams.get(i)));
            }
            b.statement(writeElement("info", "patchIndex", tagOffset, "tag"));

            b.end().startElseBlock();
            if (!model.enableCompressedSources) {
                b.lineComment("Patch already-built root node's source info table.");
                b.declaration(type(int[].class), "info", "nodes.get(nodeId).bytecode.sourceInfo");

                b.startAssert().string("patchIndex % ").variable(entryLengthVariable).string(" == 0").end();
                b.startDeclaration(type(int.class), "finalizedPatchIndex");
                b.string("(patchIndex / ").variable(entryLengthVariable).string(") * ").variable(parent.sourceInfoTable.entryLengthVariable);
                b.end();

                if (SourceInfoTable.NUM_ATTRIBUTES < 2) {
                    throw new AssertionError("need at least 2 attributes in the source info table to patch suffix source sections.");
                }
                b.startAssign("nextNodeId").tree(SourceInfoTable.loadElement("info", "finalizedPatchIndex", parent.sourceInfoTable.attributeOffsets.get(0))).end();
                b.startAssign("nextPatchIndex").tree(SourceInfoTable.loadElement("info", "finalizedPatchIndex", parent.sourceInfoTable.attributeOffsets.get(1))).end();
                for (int i = 0; i < SourceInfoTable.NUM_ATTRIBUTES; i++) {
                    b.statement(writeElement("info", "finalizedPatchIndex", parent.sourceInfoTable.attributeOffsets.get(i), dataParams.get(i)));
                }
            } else {
                b.lineComment("Patch already-built root node's compressed source info table.");
                b.declaration(parent.asType(), "patchedNode", "nodes.get(nodeId)");
                b.declaration(type(byte[].class), "info", "patchedNode.bytecode.sourceInfo");

                b.startDeclaration(type(int.class), "entryEnd").string("info.length - ").variable(parent.sourceInfoTable.footerLengthVariable).end();
                b.declaration(type(int.class), "finalizedPatchIndex", "entryEnd - (info[entryEnd] & 0xFF)");

                emitInitCompressedSourceIterationVariables(b, type(int.class), "index", "finalizedPatchIndex + 1");
                emitDecodeVarintEntry(b, "info", "index");
                emitDecodeVarintEntry(b, "info", "index");
                emitDecodeVarintEntry(b, "info", "index");
                b.declaration(type(int.class), "payloadStart", "index");

                if (SourceInfoTable.NUM_ATTRIBUTES < 2) {
                    throw new AssertionError("need at least 2 attributes in the source info table to patch suffix source sections.");
                }
                emitDecodeVarintEntry(b, "info", "index");
                b.statement("nextNodeId = (int) decoded - 2");
                CodeTree decodedPatchIndex = emitDecodeVarintEntry(b, "info", "index", null);
                b.startAssign("nextPatchIndex").tree(decodedPatchIndex).string(" - 2").end();
                b.declaration(type(int.class), "writeIndex", "payloadStart");
                for (int i = 0; i < SourceInfoTable.NUM_ATTRIBUTES; i++) {
                    emitWriteCompressedPatchAttribute(b, "info", "writeIndex", dataParams.get(i).getSimpleName().toString());
                }
                b.startAssert().string("writeIndex <= entryEnd").end();
            }

            b.end();

            b.statement("nodeId = nextNodeId");
            b.statement("patchIndex = nextPatchIndex");
            b.end();

            return ex;
        }

        private void emitWriteCompressedPatchAttribute(CodeTreeBuilder b, String array, String indexVar, String value) {
            emitWriteCompressedPatchValue(b, array, indexVar, value, true);
        }

        private void emitWriteCompressedPatchValue(CodeTreeBuilder b, String array, String indexVar, String value, boolean offsetAttribute) {
            b.startBlock();
            b.declaration(type(int.class), "encodedValue", offsetAttribute ? "(" + value + " + 2)" : value);
            b.declaration(type(int.class), "encodedBytes", "1");
            b.startFor().string("int remaining = encodedValue >>> 7; remaining != 0; remaining >>>= 7").end().startBlock();
            b.statement("encodedBytes++");
            b.end();
            b.startAssert().string(indexVar + " + encodedBytes <= " + array + ".length").end();
            b.startFor().string("int shift = (encodedBytes - 1) * 7; shift > 0; shift -= 7").end().startBlock();
            b.statement(array + "[" + indexVar + "++] = (byte) (((encodedValue >>> shift) & 0x7F) | 0x80)");
            b.end();
            b.statement(array + "[" + indexVar + "++] = (byte) (encodedValue & 0x7F)");
            b.end();
        }

        private CodeExecutableElement createSourceInfoMatches() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE, STATIC), type(boolean.class), "sourceInfoMatches");
            ex.addParameter(new CodeVariableElement(type(int[].class), "sourceInfo"));
            ex.addParameter(new CodeVariableElement(type(int.class), "prevIndex"));
            ex.addParameter(new CodeVariableElement(type(int.class), "rootIndex"));
            ex.addParameter(new CodeVariableElement(type(int.class), "sequenceNumber"));

            CodeTreeBuilder b = ex.createBuilder();
            b.startReturn();
            b.string("rootIndex == ").tree(SourceInfoTable.loadElement("sourceInfo", "prevIndex", rootIndexOffset));
            b.startIndention().newLine().string("&& ");
            b.string("sequenceNumber == ").tree(SourceInfoTable.loadElement("sourceInfo", "prevIndex", sequenceNumberOffset));
            b.end(2); // indent, return

            return ex;
        }

        /*
         * The generated remapper is monotonic, so it preserves the relative ordering and hierarchy
         * of source table entries, which lets us remap each bci independently while keeping the
         * overall table shape valid.
         */
        private CodeExecutableElement createFixSourcesBeforeRewriteMethod() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(void.class), "fixSourcesBeforeRewrite");
            ex.addParameter(new CodeVariableElement(type(int.class), "startBci"));
            ex.addParameter(new CodeVariableElement(type(IntBinaryOperator.class), "remapBci"));
            BytecodeRootNodeElement.addJavadoc(ex, List.of(
                            "Fix up source table ranges that overlap or follow the rewritten range."));

            CodeTreeBuilder b = ex.createBuilder();

            b.startIf().string("!parseSources").end().startBlock();
            b.returnStatement();
            b.end();

            b.startFor().string("int i = sourceInfoIndex - ").variable(entryLengthVariable) //
                            .string("; i >= 0; i -= ").variable(entryLengthVariable).end().startBlock();

            b.declaration(type(int.class), "entryEndBci", SourceInfoTable.loadElement("sourceInfo", "i", parent.sourceInfoTable.endBciOffset));
            b.startIf().string("entryEndBci <= startBci").end().startBlock();
            b.lineComment("All remaining entries in the table were emitted before the rewritten range.");
            b.statement("break");
            b.end();

            b.declaration(type(int.class), "entryStartBci", SourceInfoTable.loadElement("sourceInfo", "i", parent.sourceInfoTable.startBciOffset));
            b.declaration(type(int.class), "newStartBci", "remapBci.applyAsInt(startBci, entryStartBci)");
            b.declaration(type(int.class), "newEndBci", "remapBci.applyAsInt(startBci, entryEndBci)");

            b.startIf().string("newStartBci == newEndBci && sourceInfoIndex == i + ").variable(entryLengthVariable).end().startBlock();
            b.lineComment("This is the last entry in the table. Delete it.");
            b.statement("sourceInfoIndex = i");
            b.end().startElseBlock();
            b.statement(writeElement("sourceInfo", "i", parent.sourceInfoTable.startBciOffset, "newStartBci"));
            b.statement(writeElement("sourceInfo", "i", parent.sourceInfoTable.endBciOffset, "newEndBci"));
            b.end();

            b.end(); // for

            return ex;
        }

        private CodeTree callSourceSectionBuilderMethod(String methodName, SourceSectionKind kind, List<CodeVariableElement> params) {
            CodeTreeBuilder b = CodeTreeBuilder.createBuilder();
            b.startStatement().startCall(methodName);
            b.variables(params);
            for (int i = params.size(); i < SourceInfoTable.NUM_ATTRIBUTES; i++) {
                b.variable(parent.sourceInfoTable.unspecifiedAttribute);
            }
            b.variable(tags.get(kind));
            b.end(2);
            return b.build();
        }

        private static String nIntParams(int n) {
            return String.join(", ", Collections.nCopies(n, "int"));
        }

        public static CodeTree writeElement(String sourceInfo, String index, CodeVariableElement offset, CodeVariableElement value) {
            return writeElement(sourceInfo, index, offset, value.getSimpleName().toString());
        }

        public static CodeTree writeElement(String sourceInfo, String index, CodeVariableElement offset, String value) {
            CodeTreeBuilder b = CodeTreeBuilder.createBuilder();
            b.startGroup().tree(SourceInfoTable.loadElement(sourceInfo, index, offset)).string(" = ").string(value).end();
            return b.build();
        }
    }

    final class OperationFields {

        private final OperationField index = field(type(int.class), "index").asFinal();
        private final OperationField producedValue = field(type(boolean.class), "producedValue").withInitializer("false");
        private final OperationField childBci = field(type(int.class), "childBci").withInitializer(UNINIT).asChildBci();
        private final OperationField shortCircuitBci = field(type(int.class), "shortCircuitBci").withInitializer(UNINIT);
        private final OperationField reachable = field(type(boolean.class), "reachable").withInitializer("true");
        private final OperationField prologBci = field(type(int.class), "prologBci").withInitializer(UNINIT);
        private final OperationField nodeId = field(type(int.class), "nodeId").asFinal();
        private final OperationField startStackHeight = field(type(int.class), "startStackHeight").asFinal();
        private final OperationField operationReachable = field(type(boolean.class), "operationReachable").asFinal();
        private final OperationField node = parent.tagNode != null ? field(parent.tagNode.asType(), "node").asFinal() : null;
        private final OperationField handlerStartBci = field(type(int.class), "handlerStartBci").withInitializer("node.enterBci");
        private final OperationField tagChildren = parent.tagNode != null ? field(generic(type(List.class), parent.tagNode.asType()), "children").withInitializer("null") : null;

        private final OperationField startBci = field(type(int.class), "startBci");
        private final OperationField sourceIndex = field(type(int.class), "sourceIndex").asFinal();
        private final OperationField sourceSectionTag = field(type(int.class), "sourceSectionTag");
        private final OperationField[] sourceSectionPrefixAttrs;
        private final OperationField sourceSectionSuffixNodeId = field(type(int.class), "sourceSectionSuffixNodeId").withInitializer(UNINIT) //
                        .withDoc("Encodes the id of the root node to patch (or -1 for the current node).");
        private final OperationField sourceSectionSuffixPatchIndex = field(type(int.class), "sourceSectionSuffixPatchIndex").withInitializer(UNINIT) //
                        .withDoc("Encodes the index of the next entry in the table to be patched. Table entries form a linked list using this field.");
        private final OperationField sourceSectionRootIndex = field(type(int.class), "sourceSectionRootIndex").asFinal() //
                        .withDoc("Encodes the index of the root enclosing this source section (or -1 if there is no enclosing root).");

        private final OperationField local = field(bytecodeLocalImpl.asType(), "local");
        private final OperationField stackValue = field(stackValueImpl.asType(), "stackValue");
        private final OperationField declaringOp = field(type(int.class), "declaringOp").asFinal();
        private final OperationField declaringOperationSp = field(type(int.class), "declaringOperationSp").asFinal();

        private final OperationField thenReachable = field(type(boolean.class), "thenReachable");
        private final OperationField elseReachable = field(type(boolean.class), "elseReachable");
        private final OperationField falseBranchFixupBci = field(type(int.class), "falseBranchFixupBci").withInitializer(UNINIT);
        private final OperationField endBranchFixupBci = field(type(int.class), "endBranchFixupBci").withInitializer(UNINIT);

        private final OperationField whileStartBci = field(type(int.class), "whileStartBci").asFinal();
        private final OperationField bodyReachable = field(type(boolean.class), "bodyReachable");

        private final OperationField handlerId = field(type(int.class), "handlerId").asFinal();
        private final OperationField stackHeight = field(type(int.class), "stackHeight").asFinal();
        private final OperationField tryStartBci = field(type(int.class), "tryStartBci");
        private final OperationField tryReachable = field(type(boolean.class), "tryReachable");
        private final OperationField catchReachable = field(type(boolean.class), "catchReachable");

        private final OperationField extraTableEntriesStart = field(type(int.class), "extraTableEntriesStart").withInitializer(UNINIT);
        private final OperationField extraTableEntriesEnd = field(type(int.class), "extraTableEntriesEnd").withInitializer(UNINIT);

        private final OperationField finallyGenerator = field(context.getDeclaredType(Runnable.class), "finallyGenerator").asFinal();
        private final OperationField finallyHandlerSp = field(type(int.class), "finallyHandlerSp").withInitializer(UNINIT).withDoc(
                        """
                                        The index of the finally handler operation on the operation stack.
                                        This value is uninitialized unless a finally handler is being emitted, and allows us to
                                        walk the operation stack from bottom to top.
                                        """);
        private final OperationField finallyOperationSp = field(type(int.class), "finallyOperationSp").asFinal().withDoc(
                        """
                                        The index of the corresponding finally operation (TryFinally/TryCatchOtherwise) on the
                                        operation stack. This index can be used to skip over the "try" body operations when walking
                                        the operation stack from top to bottom.
                                        """);

        private final OperationField createVariadicBci = field(type(int.class), "createVariadicBci").withInitializer(UNINIT);
        private final OperationField numVariadicReturnIndices = field(type(int.class), "numVariadicReturnIndices").withInitializer("0");
        private final OperationField variadicReturnIndices = field(type(int[].class), "variadicReturnIndices") //
                        .skipInitialization(true).dynamicType(false).withStaticInitializer("new int[16]").lengthField(numVariadicReturnIndices);
        private final OperationField numBranchFixupBcis = field(type(int.class), "numBranchFixupBcis").withInitializer("0");
        private final OperationField branchFixupBcis = field(type(int[].class), "branchFixupBcis").//
                        skipInitialization(true).//
                        dynamicType(false).//
                        withStaticInitializer("new int[16]").//
                        lengthField(numBranchFixupBcis);

        private final OperationField frameOffset = field(type(int.class), "frameOffset").withInitializer("0");
        private final OperationField numLocals = field(type(int.class), "numLocals").withInitializer("0");
        private final OperationField numStackValues = field(type(int.class), "numStackValues");
        private final OperationField locals = field(type(int[].class), "locals").//
                        skipInitialization(true).//
                        dynamicType(false).//
                        withStaticInitializer("new int[16]").//
                        lengthField(numLocals);
        private final OperationField valid = field(type(boolean.class), "valid").withInitializer("true");
        private final OperationField declaredLabels = field(generic(context.getDeclaredType(ArrayList.class), types.BytecodeLabel), "declaredLabels").withInitializer("null");

        private final List<OperationField> childBcis = new ArrayList<>();
        private final Map<ImmediateWidth, List<OperationField>> constants = new HashMap<>();

        OperationFields() {
            this.sourceSectionPrefixAttrs = new OperationField[SourceInfoTable.NUM_ATTRIBUTES];
            for (int i = 0; i < sourceSectionPrefixAttrs.length; i++) {
                this.sourceSectionPrefixAttrs[i] = field(type(int.class), "sourceSectionPrefixAttr" + (i + 1));
            }
        }

        /**
         * This is the core method where fields are assigned to operations. This method determines
         * whether fields are needed at all, as all operations that are part of the model are
         * visited. So if an operation is not in the model it won't get mapped and we won't allocate
         * fields form them.
         *
         * See {@link OperationVariables} for how fields get mapped to instance fields in the
         * operation stack element.
         */
        public List<OperationField> mapFieldsToOperation(OperationModel operation) {
            List<OperationField> fields = new ArrayList<>(5);
            switch (operation.kind) {
                case ROOT:
                    fields.add(index); // init
                    fields.add(reachable);
                    if (model.prolog != null && model.prolog.operation.operationEndArguments.length != 0) {
                        fields.add(prologBci);
                    }

                    // scope
                    if (model.enableBlockScoping) {
                        fields.add(frameOffset);
                        fields.add(locals);
                        fields.add(numLocals);
                        fields.add(valid);
                    }

                    fields.add(declaredLabels);
                    break;
                case BLOCK:
                    fields.add(startStackHeight); // init
                    fields.add(numStackValues); // init
                    fields.add(producedValue);
                    if (model.usesBoxingElimination()) {
                        fields.add(childBci);
                    }

                    // scope
                    if (model.enableBlockScoping) {
                        fields.add(frameOffset);
                        fields.add(locals);
                        fields.add(numLocals);
                        fields.add(valid);
                    }

                    fields.add(declaredLabels);
                    break;
                case TAG:
                    fields.add(nodeId); // init
                    fields.add(operationReachable); // init
                    fields.add(startStackHeight); // init
                    fields.add(node); // init
                    fields.add(handlerStartBci);
                    if (model.usesBoxingElimination()) {
                        fields.add(childBci);
                    }
                    fields.add(producedValue);
                    fields.add(tagChildren);
                    break;
                case SOURCE_SECTION:
                    fields.add(sourceIndex); // init
                    fields.add(startBci); // init
                    fields.add(sourceSectionRootIndex); // init
                    if (operation == model.sourceSectionPrefixOperation) {
                        fields.add(sourceSectionTag); // init
                        fields.addAll(Arrays.asList(sourceSectionPrefixAttrs)); // init
                    } else {
                        fields.add(sourceSectionSuffixNodeId);
                        fields.add(sourceSectionSuffixPatchIndex);
                    }
                    break;
                case SOURCE:
                    fields.add(sourceIndex); // init
                    break;
                case RETURN:
                    if (model.usesBoxingElimination()) {
                        fields.add(childBci);
                    }
                    break;
                case STORE_LOCAL:
                case STORE_LOCAL_MATERIALIZED:
                case LOAD_LOCAL:
                case LOAD_LOCAL_MATERIALIZED:
                    fields.add(local); // init
                    if (model.usesBoxingElimination()) {
                        fields.add(childBci);
                    }
                    break;
                case STORE_STACKVALUE:
                    fields.add(stackValue); // init
                    break;
                case BIND_STACKVALUE:
                    fields.add(declaringOp); // init
                    fields.add(declaringOperationSp); // init
                    break;
                case CLEAR_LOCAL:
                    fields.add(local); // init
                    break;
                case IF_THEN:
                    fields.add(thenReachable); // init
                    fields.add(falseBranchFixupBci);
                    break;
                case IF_THEN_ELSE:
                    fields.add(thenReachable); // init
                    fields.add(elseReachable); // init
                    fields.add(falseBranchFixupBci);
                    fields.add(endBranchFixupBci);
                    break;
                case CONDITIONAL:
                    fields.add(thenReachable); // init
                    fields.add(elseReachable); // init
                    fields.add(falseBranchFixupBci);
                    fields.add(endBranchFixupBci);
                    if (model.usesBoxingElimination()) {
                        fields.add(getChildBci(0, true));
                        fields.add(getChildBci(1, true));
                    }
                    break;
                case WHILE:
                    fields.add(whileStartBci); // init
                    fields.add(bodyReachable); // init
                    fields.add(endBranchFixupBci);
                    break;
                case TRY_CATCH:
                    fields.add(handlerId); // init
                    fields.add(stackHeight); // init
                    fields.add(tryStartBci); // init
                    fields.add(operationReachable); // init
                    fields.add(tryReachable); // init
                    fields.add(catchReachable); // init
                    fields.add(endBranchFixupBci);
                    fields.add(extraTableEntriesStart);
                    fields.add(extraTableEntriesEnd);
                    break;
                case TRY_FINALLY, TRY_CATCH_OTHERWISE:
                    fields.add(handlerId); // init
                    fields.add(stackHeight); // init
                    fields.add(finallyGenerator); // init
                    fields.add(tryStartBci); // init
                    fields.add(operationReachable); // init
                    fields.add(tryReachable); // init
                    fields.add(catchReachable); // init
                    fields.add(endBranchFixupBci);
                    fields.add(extraTableEntriesStart);
                    fields.add(extraTableEntriesEnd);
                    fields.add(finallyHandlerSp);
                    break;
                case FINALLY_HANDLER:
                    fields.add(finallyOperationSp); // init
                    fields.add(reachable); // init
                    break;
                case CUSTOM, CUSTOM_YIELD, CUSTOM_RETURN, CUSTOM_INSTRUMENTATION:
                    fields.addAll(getConstants(operation.constantOperands.before(), true));
                    if (model.usesBoxingElimination()) {
                        for (Operand operand : operation.instructions.getFirst().signature.dynamicOperands()) {
                            if (needsChildBciOperationField(operation, operand)) {
                                fields.add(getChildBci(operand.dynamicIndex(), true));
                            }
                        }
                    }
                    if (operation.isVariadic) {
                        fields.add(createVariadicBci);
                        if (model.hasVariadicReturn) {
                            fields.add(variadicReturnIndices);
                            fields.add(numVariadicReturnIndices);
                        }
                    }
                    break;
                case CUSTOM_SHORT_CIRCUIT:
                    if (model.usesBoxingElimination()) {
                        fields.add(childBci);
                        fields.add(shortCircuitBci);
                    }
                    fields.add(branchFixupBcis);
                    fields.add(numBranchFixupBcis);
                    break;
            }
            return fields;
        }

        OperationField getChildBci(int childIndex, boolean create) {
            // ensure child bcis created
            if (create) {
                for (int i = childBcis.size(); i < childIndex + 1; i++) {
                    childBcis.add(field(type(int.class), getChildBciName(i)).withInitializer(UNINIT).asChildBci());
                }
            }
            return childBcis.get(childIndex);
        }

        List<OperationField> getConstants(List<ConstantOperandModel> operands, boolean create) {
            List<OperationField> result = new ArrayList<>(operands.size());
            // Allocate separate fields for each immediate width.
            Map<ImmediateWidth, Integer> constantCountsByWidth = new HashMap<>();
            for (ConstantOperandModel constantOperand : operands) {
                ImmediateWidth requestedWidth = constantOperand.kind().width;
                int fieldIndex = constantCountsByWidth.compute(requestedWidth, (k, v) -> (v == null) ? 0 : v + 1);
                if (create) {
                    List<OperationField> fields = constants.computeIfAbsent(requestedWidth, e -> new ArrayList<>());
                    for (int i = fields.size(); i < fieldIndex + 1; i++) {
                        fields.add(field(requestedWidth.toType(context), "constant" + requestedWidth.toEncodedName() + i));
                    }
                }
                result.add(constants.get(requestedWidth).get(fieldIndex));
            }

            return result;
        }

        private OperationField field(TypeMirror type, String name) {
            return new OperationField(type, name);
        }
    }

    final class OperationStackElement extends CodeTypeElement {

        private OperationVariables variables;
        private final Map<OperationField, GetterAndSetter> gettersSetters = new LinkedHashMap<>();

        OperationStackElement() {
            super(Set.of(PRIVATE, STATIC, FINAL), ElementKind.CLASS, null, "OperationStackElement");

        }

        private void lazyInit(OperationFields fields) {
            this.variables = new OperationVariables((m) -> fields.mapFieldsToOperation(m));

            CodeExecutableElement constructor = createConstructorUsingFields(Set.of(), this, null);
            CodeTreeBuilder b = constructor.appendBuilder();
            Map<CodeVariableElement, String> staticInitializer = new LinkedHashMap<>();
            for (OperationField field : variables.fieldToVariable.keySet()) {
                if (field.staticInitializer != null) {
                    CodeVariableElement var = variables.fieldToVariable.get(field);
                    String prev = staticInitializer.put(var, field.staticInitializer);
                    if (prev != null && !prev.equals(field.staticInitializer)) {
                        /*
                         * This is not a hard limitation, but we want all buffers statically
                         * allocated the same way otherwise we can't allocate them to the same
                         * field.
                         */
                        throw new AssertionError("Buffer variables must have the same initializer. Expected " + field.initializer + " but got " + prev);
                    }
                }
            }
            for (var entry : staticInitializer.entrySet()) {
                CodeVariableElement variable = entry.getKey();
                String initializer = entry.getValue();
                b.startStatement();
                b.string("this.", variable.getSimpleName().toString());
                b.string(" = ");
                b.string(initializer);
                b.end();
            }

            this.add(constructor);

            this.add(new CodeVariableElement(Set.of(), type(int.class), "operation"));
            this.add(new CodeVariableElement(Set.of(), type(int.class), "sequenceNumber"));
            this.add(new CodeVariableElement(Set.of(), type(int.class), "childCount"));
            this.addAll(this.variables.variables());

            // we collect all operations for each variable per field
            // we need it later to assert the operations when we create the getters and setters
            for (var entry : variables.fieldToOperation.entrySet()) {
                OperationField field = entry.getKey();
                Collection<OperationModel> operations = entry.getValue();
                CodeVariableElement variable = variables.fieldToVariable.get(field);
                GetterAndSetter methods = new GetterAndSetter(
                                createGetField(operations, field, variable),
                                createSetField(operations, field, variable));
                this.add(methods.getter);
                this.add(methods.setter);
                gettersSetters.put(field, methods);
            }

            if (model.additionalAssertions) {
                this.add(createIsOperation());
            }

            this.add(createValidateDeclaredLabels());
            this.add(createAddDeclaredLabel());

            if (model.enableBlockScoping) {
                this.add(createRegisterLocal());
            }
            this.add(createToString());
        }

        CodeTree createInitialize(OperationModel operation, String local, Map<OperationField, String> originalValues) {
            CodeTreeBuilder b = CodeTreeBuilder.createBuilder();
            boolean first = true;
            Map<OperationField, String> values = new HashMap<>(originalValues);
            for (OperationField field : variables.operationToField.get(operation)) {
                if (field.skipInitialization) {
                    continue;
                }
                String value;
                if (field.initializer == null) {
                    // needs init value
                    value = values.remove(field);
                    if (value == null) {
                        throw new AssertionError("Operation init value not specified: " + field.name + " operation " + operation);
                    }
                } else {
                    value = field.initializer;
                }
                if (first) {
                    b.lineComment("Initialize operation " + operation.name);
                    first = false;
                }
                b.tree(write(operation, local, field, CodeTreeBuilder.singleString(value), true));
            }

            if (!values.isEmpty()) {
                throw new AssertionError("Too many operation init fields specified: " + values + " operation " + operation);
            }

            return b.build();
        }

        String read(OperationModel operation, String local, OperationField field) {
            return read(List.of(operation), local, field);
        }

        String read(OperationModel operation, OperationField field) {
            return read(operation, "operation", field);
        }

        String read(Collection<OperationModel> operation, OperationField field) {
            return read(operation, "operation", field);
        }

        String read(Collection<OperationModel> operations, String local, OperationField field) {
            validateField(operations, field);
            ExecutableElement getter = this.gettersSetters.get(field).getter();
            return local + "." + getter.getSimpleName() + "()";

        }

        CodeTree write(OperationModel operation, OperationField field, String value) {
            return write(operation, "operation", field, CodeTreeBuilder.singleString(value), false);
        }

        CodeTree write(OperationModel operation, String local, OperationField field, String value) {
            return write(operation, local, field, CodeTreeBuilder.singleString(value), false);
        }

        CodeTree write(OperationModel operation, String local, OperationField field, CodeTree value, boolean init) {
            return write(List.of(operation), local, field, value, init);
        }

        CodeTree write(Collection<OperationModel> operations, String local, OperationField field, CodeTree value, boolean init) {
            validateField(operations, field);
            if (!init && field.isFinal) {
                throw new AssertionError("Field " + field + " is final and cannot be written after init.");
            }

            ExecutableElement setter = this.gettersSetters.get(field).setter();
            CodeTreeBuilder b = CodeTreeBuilder.createBuilder();
            b.startStatement();
            b.startCall(local, setter.getSimpleName().toString());
            b.tree(value);
            b.end();
            b.end();
            return b.build();
        }

        private void validateField(Collection<OperationModel> operations, OperationField field) throws AssertionError {
            for (OperationModel operation : operations) {
                if (!variables.operationToField.get(operation).contains(field)) {
                    throw new AssertionError("Invalid field " + field + " used for operation " + operation.name + ". Available fields: " + variables.operationToField.get(operation));
                }
            }
        }

        private CodeExecutableElement createIsOperation() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PRIVATE), type(boolean.class), "isOperation");
            ex.addParameter(new CodeVariableElement(type(int[].class), "ops"));
            ex.setVarArgs(true);
            CodeTreeBuilder b = ex.createBuilder();
            b.declaration("int", "currentOp", "this.operation");
            b.startFor().string("int op : ops").end().startBlock();
            b.startIf().string("currentOp == op").end().startBlock();
            b.returnTrue();
            b.end();
            b.end();
            b.returnFalse();
            return ex;
        }

        private CodeExecutableElement createSetField(Collection<OperationModel> operations, OperationField f, CodeVariableElement var) {
            String name = "set" + ElementUtils.firstLetterUpperCase(f.name);
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(), type(void.class), name);
            ex.addParameter(new CodeVariableElement(f.type, "value"));
            if (f.doc != null) {
                BytecodeRootNodeElement.addJavadoc(ex, f.doc);
            }
            CodeTreeBuilder b = ex.createBuilder();

            if (model.additionalAssertions) {
                b.startAssert().startCall("isOperation");
                for (OperationModel operation : operations) {
                    b.tree(parent.createOperationConstant(operation));
                }
                b.end().end();
            }

            b.statement("this.", var.getName(), " = value");
            return ex;
        }

        private CodeExecutableElement createGetField(Collection<OperationModel> operations, OperationField f, CodeVariableElement var) {
            String name = "get" + ElementUtils.firstLetterUpperCase(f.name);
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(), f.type, name);
            if (f.doc != null) {
                BytecodeRootNodeElement.addJavadoc(ex, f.doc);
            }
            CodeTreeBuilder b = ex.createBuilder();

            if (model.additionalAssertions) {
                b.startAssert().startCall("isOperation");
                for (OperationModel operation : operations) {
                    b.tree(parent.createOperationConstant(operation));
                }
                b.end().end();
            }

            b.startReturn();
            if (f.dynamicType) {
                emitCastWithSuppression(ex, b, f.type);
            }
            b.string(var.getName());
            b.end();
            return ex;
        }

        private CodeExecutableElement createValidateDeclaredLabels() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(FINAL), type(boolean.class), "validateDeclaredLabels");

            CodeTreeBuilder b = ex.createBuilder();
            b.declaration("var", "labels", "getDeclaredLabels()");
            b.startIf().string("labels != null").end().startBlock();
            b.startFor().string("BytecodeLabel label : labels").end().startBlock();
            b.statement("BytecodeLabelImpl impl = (BytecodeLabelImpl) label");
            b.startIf().string("!impl.isDefined()").end().startBlock();
            b.statement("return false");
            b.end(3);
            b.statement("return true");

            return ex;
        }

        private CodeExecutableElement createRegisterLocal() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(), type(void.class), "registerLocal");
            ex.addParameter(new CodeVariableElement(type(int.class), "tableIndex"));

            CodeTreeBuilder b = ex.createBuilder();

            b.declaration(type(int.class), "localTableIndex", "getNumLocals()");
            b.statement("setNumLocals(localTableIndex + 1)");

            b.declaration(type(int[].class), "localsTable", "getLocals()");

            b.startIf().string("localsTable == null").end().startBlock();
            b.startAssign("localsTable").startNewArray(arrayOf(type(int.class)), CodeTreeBuilder.singleString("8")).end().end();
            b.statement("setLocals(localsTable)");
            b.end();
            b.startElseIf().string("localTableIndex >= localsTable.length").end().startBlock();
            b.startAssign("localsTable").startStaticCall(type(Arrays.class), "copyOf");
            b.string("localsTable");
            b.string("localsTable.length * 2");
            b.end(2); // assign, static call
            b.statement("setLocals(localsTable)");
            b.end(); // if block
            b.statement("localsTable[localTableIndex] = tableIndex");

            return ex;
        }

        private CodeExecutableElement createAddDeclaredLabel() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(FINAL), type(void.class), "addDeclaredLabel");
            ex.addParameter(new CodeVariableElement(types.BytecodeLabel, "label"));

            CodeTreeBuilder b = ex.createBuilder();

            b.declaration("var", "labels", "getDeclaredLabels()");

            b.startIf().string("labels == null").end().startBlock();
            b.statement("labels = new ArrayList<>(8)");
            b.statement("setDeclaredLabels(labels)");
            b.end();

            b.statement("labels.add(label)");

            return ex;
        }

        private CodeExecutableElement createToString() {
            CodeExecutableElement ex = GeneratorUtils.override(declaredType(Object.class), "toString");

            CodeTreeBuilder p = ex.createBuilder();

            Map<EqualityCodeTree, List<OperationModel>> caseGrouping = EqualityCodeTree.group(p, model.getOperationsWithChildren(), (OperationModel op, CodeTreeBuilder b) -> {
                var iterator = this.variables.operationToField.get(op).stream().filter((f) -> !f.isLengthField).toList().iterator();
                while (iterator.hasNext()) {
                    OperationField field = iterator.next();

                    b.startStatement();
                    b.startCall("b.append").doubleQuote(field.name + "(").end();
                    b.startCall(".append");
                    if (field.type.getKind() == TypeKind.ARRAY) {
                        b.startStaticCall(type(Arrays.class), "toString");

                        if (field.lengthField != null) {
                            b.startStaticCall(type(Arrays.class), "copyOf");
                            b.string(operationStack.read(op, "this", field));
                            b.string(operationStack.read(op, "this", field.lengthField));
                            b.end();
                        } else {
                            b.string(operationStack.read(op, "this", field));
                        }

                        b.end();
                    } else {
                        b.string(operationStack.read(op, "this", field));
                    }

                    b.end(); // append call
                    b.startCall(".append").doubleQuote(")").end();
                    if (iterator.hasNext()) {
                        b.startCall(".append").doubleQuote(" ").end();
                    }
                    b.end();
                }
                b.statement("break");
            });

            CodeTreeBuilder b = p;

            b.startDeclaration(type(StringBuilder.class), "b").startNew(type(StringBuilder.class)).end().end();

            b.startStatement().startCall("b.append");
            b.startStaticCall(type(String.class), "format");
            b.doubleQuote("%-15s");
            b.startStaticCall(parent.operationsElement.asType(), "getName").string("operation").end();
            b.end();
            b.end().end();

            b.startStatement().startCall("b.append").doubleQuote(" ").end().end();

            b.startSwitch().string("operation").end().startBlock();
            for (var group : caseGrouping.entrySet()) {
                EqualityCodeTree key = group.getKey();
                for (OperationModel op : group.getValue()) {
                    b.startCase().tree(parent.createOperationConstant(op)).end();
                }
                b.startCaseBlock();
                b.tree(key.getTree());
                b.end();
            }
            b.end(); // switch

            b.statement("return b.toString()");
            return ex;
        }

        record GetterAndSetter(ExecutableElement getter, ExecutableElement setter) {
        }

    }

    /**
     * Class that manages allocation of operation fields to variables / instance fields in the stack
     * element class. The specification of concrete fields can be found in OperationFields.
     */
    final class OperationVariables {

        final Map<OperationModel, LinkedHashSet<OperationField>> operationToField = new LinkedHashMap<>();
        final Map<TypeMirror, List<CodeVariableElement>> typeToVariables = new LinkedHashMap<>();
        final Map<OperationField, CodeVariableElement> fieldToVariable = new LinkedHashMap<>();
        final Map<OperationField, LinkedHashSet<OperationModel>> fieldToOperation = new LinkedHashMap<>();

        OperationVariables(Function<OperationModel, List<OperationField>> mapping) {
            for (OperationModel operation : model.getOperations()) {
                List<OperationField> fields = mapping.apply(operation);
                this.operationToField.put(operation, new LinkedHashSet<>(fields));
                fields.addAll(fields);
                for (OperationField field : fields) {
                    fieldToOperation.computeIfAbsent(field, (f) -> new LinkedHashSet<>()).add(operation);
                }
            }

            Map<String, Set<OperationField>> variableToFields = new LinkedHashMap<>();

            /*
             * This mapping represents the allocation of operation fields to OperationStackElement
             * fields ("variables"). Each operation has allocation lists for each variable type. We
             * represent allocation with a boolean list where a "true" value at index i means
             * variable i has been allocated.
             */
            final Map<OperationModel, Map<TypeMirror, List<Boolean>>> operationToFieldAllocation = new LinkedHashMap<>();
            /*
             * In this allocation strategy we allocate fields with most usages first. This ensures
             * that the most contested fields are allocated early.
             */
            for (var entry : fieldToOperation.entrySet().stream().sorted((e1, e2) -> Integer.compare(e2.getValue().size(), e1.getValue().size())).toList()) {
                OperationField field = entry.getKey();
                Collection<OperationModel> operations = entry.getValue();

                TypeMirror fieldType;
                if (field.dynamicType) {
                    fieldType = ProcessorContext.getInstance().getType(Object.class);
                } else {
                    fieldType = field.type;
                }

                // first try to allocate the field for all operations until an index is found
                // where it's the same for all operations
                int fieldIndex = 0;
                restart: while (true) {
                    for (OperationModel operation : operations) {
                        List<Boolean> availableList = operationToFieldAllocation.//
                                        computeIfAbsent(operation, (k) -> new LinkedHashMap<>()).//
                                        computeIfAbsent(fieldType, (k) -> new ArrayList<>());

                        if (fieldIndex >= availableList.size()) {
                            // fits
                            continue;
                        }
                        if (!availableList.get(fieldIndex)) {
                            // fits
                            continue;
                        }

                        // we failed to allocate for this operation
                        // now we find the next best possible index and restart
                        // the entire allocation for this field until
                        // we find an index that fits all operations.
                        for (int i = fieldIndex; i < availableList.size(); i++) {
                            if (!availableList.get(i)) {
                                // retry with unallocated index
                                fieldIndex = i;
                                continue restart;
                            }
                        }
                        // all indices have been allocated. increase the number of variables and
                        // retry
                        fieldIndex = Math.max(fieldIndex, availableList.size());
                        continue restart;
                    }
                    break;
                }

                // now we mark the field being used
                for (OperationModel operation : operations) {
                    List<Boolean> availableList = operationToFieldAllocation.//
                                    computeIfAbsent(operation, (k) -> new LinkedHashMap<>()).//
                                    computeIfAbsent(fieldType, (k) -> new ArrayList<>());
                    while (fieldIndex >= availableList.size()) {
                        availableList.add(Boolean.FALSE);
                    }
                    // lets make sure we actually did properly allocate the index
                    if (availableList.get(fieldIndex)) {
                        throw new AssertionError("Field allocation invariant failed");
                    }
                    availableList.set(fieldIndex, Boolean.TRUE);
                }

                List<CodeVariableElement> variables = typeToVariables.computeIfAbsent(fieldType, (k) -> new ArrayList<>());
                CodeVariableElement var;
                if (fieldIndex < variables.size()) {
                    var = variables.get(fieldIndex);
                } else if (fieldIndex == variables.size()) {
                    String prefix = ElementUtils.firstLetterLowerCase(ElementUtils.getTypeSimpleId(fieldType));
                    var = new CodeVariableElement(Set.of(PRIVATE), fieldType, prefix + fieldIndex);
                    variables.add(var);
                } else {
                    throw new AssertionError("fieldIndex %d exceeds variable size %d".formatted(fieldIndex, variables.size()));
                }

                this.fieldToVariable.put(field, var);
                variableToFields.computeIfAbsent(var.getName(), (k) -> new LinkedHashSet<>()).add(field);
            }

            // generate some useful javadoc comments with the field allocation
            for (var entry : this.typeToVariables.values()) {
                for (CodeVariableElement variable : entry) {
                    CodeTreeBuilder doc = variable.createDocBuilder();

                    doc.startJavadoc();
                    doc.string("Field mappings:");
                    for (OperationField field : variableToFields.get(variable.getName())) {

                        doc.newLine().string("    ").string(field.name).string(" : ").type(field.type);
                        if (field.doc != null) {
                            for (String line : field.doc.split("\n")) {
                                doc.newLine();
                                doc.string("      ");
                                if (line.isBlank()) {
                                    doc.string(" ");
                                } else {
                                    doc.string(line);
                                }
                            }
                        }

                        int count = 0;
                        for (OperationModel operation : fieldToOperation.get(field)) {
                            if (count % 8 == 0) {
                                doc.newLine().string("        ");
                            }
                            doc.string(operation.getConstantName()).string(", ");
                            count++;
                        }
                    }

                    doc.newLine();
                    doc.end();
                }
            }
        }

        public List<CodeVariableElement> variables() {
            List<CodeVariableElement> variables = new ArrayList<>();
            /*
             * We sort variables by size. It is recommended to have bigger types first in a Java
             * class and smaller primitives last.
             *
             * Reference types are always sorted last, so they end up at the end of the class.
             */
            for (TypeMirror type : typeToVariables.keySet().stream().sorted((e1, e2) -> {
                return Integer.compare(getFieldSize(e2), getFieldSize(e1));
            }).toList()) {
                variables.addAll(typeToVariables.get(type));
            }
            return variables;
        }

        private int getFieldSize(TypeMirror e1) {
            switch (e1.getKind()) {
                case BOOLEAN:
                case BYTE:
                    return 1;
                case SHORT:
                case CHAR:
                    return 2;
                case INT:
                case FLOAT:
                    return 4;
                case LONG:
                case DOUBLE:
                    return 8;
                default:
                    // this makes reference fields always
                    // be last, this is good for an
                    // efficient field layout
                    return -1;
            }
        }

    }

    static final class OperationField {
        final TypeMirror type;
        final String name;
        boolean isFinal;
        // If initializer is null, the field value is required as a constructor parameter
        String initializer;
        // Invoked when the operation stack element is instantiated
        String staticInitializer;
        String doc;

        boolean skipInitialization;
        boolean dynamicType;
        boolean childBci;

        OperationField lengthField;
        boolean isLengthField;

        OperationField(TypeMirror type, String name) {
            this.type = type;
            this.name = name;
            this.dynamicType = !ElementUtils.isPrimitive(type);
        }

        public OperationField lengthField(OperationField field) {
            this.lengthField = field;
            field.isLengthField = true;
            return this;
        }

        /**
         * Field cannot be written after initialization.
         */
        OperationField asFinal() {
            this.isFinal = true;
            return this;
        }

        OperationField asChildBci() {
            this.childBci = true;
            return this;
        }

        /**
         * Initializer that is invoked when the operation is initialized with
         * OperationStackElement#createInitialize.
         */
        OperationField withInitializer(String newInitializer) {
            this.initializer = newInitializer;
            return this;
        }

        /**
         * Static initializer that is invoked on initialization of the operation data class object.
         */
        OperationField withStaticInitializer(String newInitializer) {
            this.staticInitializer = newInitializer;
            return this;
        }

        OperationField withDoc(String newDoc) {
            this.doc = newDoc;
            return this;
        }

        /**
         * If set to true skips initialization of this field. This is useful for buffers that should
         * not be reset every time an operation is allocated.
         */
        OperationField skipInitialization(boolean value) {
            this.skipInitialization = value;
            return this;
        }

        /**
         * Dynamically typed fields use Object to represent their value. This makes the field better
         * reusable. Setting dynamic type to <code>false</code> makes the type of the field used in
         * the variable directly.
         */
        OperationField dynamicType(boolean value) {
            this.dynamicType = value;
            return this;
        }

        @Override
        public String toString() {
            return "DataClassField[" + name + "]";
        }
    }

    final class BytecodeLocalImplElement extends CodeTypeElement {

        BytecodeLocalImplElement() {
            super(Set.of(PRIVATE, STATIC, FINAL), ElementKind.CLASS, null, "BytecodeLocalImpl");
        }

        void lazyInit() {
            this.setSuperClass(types.BytecodeLocal);

            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(short.class), "frameIndex"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(short.class), "localIndex"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "rootIndex"));

            if (model.enableBlockScoping) {
                this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), operationStack.asType(), "scope"));
                this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "scopeSequenceNumber"));
            }

            CodeExecutableElement constructor = this.add(createConstructorUsingFields(Set.of(), this, null));
            CodeTree tree = constructor.getBodyTree();
            CodeTreeBuilder b = constructor.createBuilder();
            b.startStatement().startSuperCall().staticReference(parent.bytecodeRootNodesImpl.asType(), "VISIBLE_TOKEN").end().end();
            b.tree(tree);

            this.add(createGetLocalOffset());
            this.add(createGetLocalIndex());
            this.add(createToString());
        }

        private CodeExecutableElement createGetLocalOffset() {
            CodeExecutableElement ex = GeneratorUtils.override(types.BytecodeLocal, "getLocalOffset");
            CodeTreeBuilder b = ex.createBuilder();
            b.startReturn().string("Short.toUnsignedInt(frameIndex) - USER_LOCALS_START_INDEX").end();
            return ex;
        }

        private CodeExecutableElement createGetLocalIndex() {
            CodeExecutableElement ex = GeneratorUtils.override(types.BytecodeLocal, "getLocalIndex");
            CodeTreeBuilder b = ex.createBuilder();
            b.startReturn().string("Short.toUnsignedInt(localIndex)").end();
            return ex;
        }

        private CodeExecutableElement createToString() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), type(String.class), "toString");
            CodeTreeBuilder b = ex.createBuilder();

            b.startReturn().doubleQuote("BytecodeLocal[localOffset=");
            b.string(" + this.getLocalOffset() + ");
            b.doubleQuote(", localIndex=");
            b.string(" + this.getLocalIndex() + ");
            b.doubleQuote(", rootIndex=");
            b.string(" + rootIndex + ");
            b.doubleQuote("]");
            b.end();
            return ex;
        }
    }

    final class StackValueImplElement extends CodeTypeElement {

        StackValueImplElement() {
            super(Set.of(PRIVATE, STATIC, FINAL), ElementKind.CLASS, null, "StackValueImpl");
        }

        void lazyInit() {
            this.setSuperClass(types.StackValue);

            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "rootIndex"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "declaringOp"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "declaringOperationSp"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "stackHeight"));

            CodeExecutableElement constructor = this.add(createConstructorUsingFields(Set.of(), this, null));
            CodeTree tree = constructor.getBodyTree();
            CodeTreeBuilder b = constructor.createBuilder();
            b.startStatement().startSuperCall().staticReference(parent.bytecodeRootNodesImpl.asType(), "VISIBLE_TOKEN").end().end();
            b.tree(tree);

            this.add(createToString());
        }

        private CodeExecutableElement createToString() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), type(String.class), "toString");
            CodeTreeBuilder b = ex.createBuilder();

            b.startReturn().doubleQuote("StackValue[stackHeight=");
            b.string(" + stackHeight + ");
            b.doubleQuote(", declaringOp=");
            b.string(" + declaringOp + ");
            b.doubleQuote(", rootIndex=");
            b.string(" + rootIndex + ");
            b.doubleQuote("]");
            b.end();
            return ex;
        }
    }

    final class BytecodeLabelImplElement extends CodeTypeElement {

        BytecodeLabelImplElement() {
            super(Set.of(PRIVATE, STATIC, FINAL), ElementKind.CLASS, null, "BytecodeLabelImpl");
        }

        void lazyInit() {
            this.setSuperClass(types.BytecodeLabel);

            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "id"));
            this.add(new CodeVariableElement(type(int.class), "bci"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "declaringOp"));

            CodeExecutableElement constructor = createConstructorUsingFields(Set.of(), this, null);
            this.add(new CodeVariableElement(type(int.class), "unresolved0")).createInitBuilder().string("-1");
            this.add(new CodeVariableElement(type(int.class), "unresolved1")).createInitBuilder().string("-1");
            CodeVariableElement numStackValuesAtFirstBranch = this.add(new CodeVariableElement(type(int.class), "numStackValuesAtFirstBranch"));
            BytecodeRootNodeElement.addJavadoc(numStackValuesAtFirstBranch, List.of(
                            "The declaring operation cannot bind stack values between branch and label emission (if the branch is taken, the stack values would be uninitialized).",
                            "We record the number of stack values at the first branch and report an error if the number of stack values at label emission exceeds it.",
                            "We only need to track the count of the first branch since stack value counts grow monotonically."));
            this.add(new CodeVariableElement(type(int.class), "unresolvedCount"));
            this.add(new CodeVariableElement(type(int[].class), "unresolvedArray"));

            CodeTree tree = constructor.getBodyTree();
            CodeTreeBuilder b = constructor.createBuilder();
            b.startStatement().startSuperCall().staticReference(parent.bytecodeRootNodesImpl.asType(), "VISIBLE_TOKEN").end().end();
            b.tree(tree);
            this.add(constructor);

            this.add(createIsDefined());
            this.add(createEquals());
            this.add(createHashCode());
            this.add(createToString());
        }

        private CodeExecutableElement createIsDefined() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), type(boolean.class), "isDefined");
            CodeTreeBuilder b = ex.createBuilder();
            b.startReturn().string("bci != -1").end();
            return ex;
        }

        private CodeExecutableElement createEquals() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), type(boolean.class), "equals");
            ex.addParameter(new CodeVariableElement(type(Object.class), "other"));

            CodeTreeBuilder b = ex.createBuilder();
            b.startIf().string("!(other instanceof BytecodeLabelImpl)").end().startBlock();
            b.returnFalse();
            b.end();

            b.startReturn().string("this.id == ((BytecodeLabelImpl) other).id").end();
            return ex;
        }

        private CodeExecutableElement createHashCode() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), type(int.class), "hashCode");
            CodeTreeBuilder b = ex.createBuilder();

            b.startReturn().string("this.id").end();
            return ex;
        }

        private CodeExecutableElement createToString() {
            CodeExecutableElement ex = new CodeExecutableElement(Set.of(PUBLIC), type(String.class), "toString");
            CodeTreeBuilder b = ex.createBuilder();

            b.startReturn().doubleQuote("BytecodeLabel[id=");
            b.string(" + this.id + ");
            b.string("(!isDefined() ? ");
            b.doubleQuote(", undefined");
            b.string(" : ");
            b.doubleQuote(", bci=");
            b.string(" + this.bci");
            b.string(") + ");
            b.doubleQuote("]");
            b.end();
            return ex;
        }
    }

    final class SerializationRootNodeElement extends CodeTypeElement {

        SerializationRootNodeElement() {
            super(Set.of(PRIVATE, STATIC, FINAL), ElementKind.CLASS, null, "SerializationRootNode");
            this.setSuperClass(model.templateType.asType());

            List<CodeVariableElement> fields = List.of(
                            new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "contextDepth"),
                            new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "rootIndex"));
            this.addAll(fields);
            this.add(createConstructor(this, fields));
        }

        private CodeExecutableElement createConstructor(CodeTypeElement serializationRoot, List<CodeVariableElement> fields) {
            CodeExecutableElement ctor = new CodeExecutableElement(Set.of(PRIVATE), null, serializationRoot.getSimpleName().toString());
            ctor.addParameter(new CodeVariableElement(types.FrameDescriptor_Builder, "builder"));
            for (CodeVariableElement field : fields) {
                ctor.addParameter(new CodeVariableElement(field.asType(), field.getName().toString()));
            }
            CodeTreeBuilder b = ctor.getBuilder();

            // super call
            b.startStatement().startCall("super");
            b.string("null"); // language not needed for serialization
            if (model.fdBuilderConstructor != null) {
                b.string("builder");
            } else {
                b.string("builder.build()");
            }
            b.end(2);

            for (CodeVariableElement field : fields) {
                b.startAssign("this", field).variable(field).end();
            }

            return ctor;
        }
    }

    final class SerializationLocalElement extends CodeTypeElement {

        SerializationLocalElement() {
            super(Set.of(PRIVATE, STATIC, FINAL), ElementKind.CLASS, null, "SerializationLocal");
            this.setSuperClass(types.BytecodeLocal);
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "contextDepth"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "localIndex"));

            CodeExecutableElement constructor = this.add(createConstructorUsingFields(Set.of(), this, null));
            CodeTree tree = constructor.getBodyTree();
            CodeTreeBuilder b = constructor.createBuilder();
            b.startStatement().startSuperCall().staticReference(parent.bytecodeRootNodesImpl.asType(), "VISIBLE_TOKEN").end().end();
            b.tree(tree);

            this.add(createGetLocalOffset());
            this.add(createGetLocalIndex());
        }

        private CodeExecutableElement createGetLocalOffset() {
            CodeExecutableElement ex = GeneratorUtils.override(types.BytecodeLocal, "getLocalOffset");
            CodeTreeBuilder b = ex.createBuilder();
            BytecodeRootNodeElement.emitThrowIllegalStateException(ex, b, null);
            return ex;
        }

        private CodeExecutableElement createGetLocalIndex() {
            CodeExecutableElement ex = GeneratorUtils.override(types.BytecodeLocal, "getLocalIndex");
            CodeTreeBuilder b = ex.createBuilder();
            BytecodeRootNodeElement.emitThrowIllegalStateException(ex, b, null);
            return ex;
        }
    }

    final class SerializationStackValueElement extends CodeTypeElement {
        SerializationStackValueElement() {
            super(Set.of(PRIVATE, STATIC, FINAL), ElementKind.CLASS, null, "SerializationStackValue");
            this.setSuperClass(types.StackValue);
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "contextDepth"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "stackValueIndex"));

            CodeExecutableElement constructor = this.add(createConstructorUsingFields(Set.of(), this, null));
            CodeTree tree = constructor.getBodyTree();
            CodeTreeBuilder b = constructor.createBuilder();
            b.startStatement().startSuperCall().staticReference(parent.bytecodeRootNodesImpl.asType(), "VISIBLE_TOKEN").end().end();
            b.tree(tree);
        }
    }

    final class SerializationLabelElement extends CodeTypeElement {
        SerializationLabelElement() {
            super(Set.of(PRIVATE, STATIC, FINAL), ElementKind.CLASS, null, "SerializationLabel");
            this.setSuperClass(types.BytecodeLabel);
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "contextDepth"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "labelIndex"));

            CodeExecutableElement constructor = this.add(createConstructorUsingFields(Set.of(), this, null));
            CodeTree tree = constructor.getBodyTree();
            CodeTreeBuilder b = constructor.createBuilder();
            b.startStatement().startSuperCall().staticReference(parent.bytecodeRootNodesImpl.asType(), "VISIBLE_TOKEN").end().end();
            b.tree(tree);
        }
    }

    final class SerializationStateElement extends CodeTypeElement implements ElementHelpers {

        private final CodeVariableElement codeCreateLabel = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class, "CODE_$CREATE_LABEL", "-2");
        private final CodeVariableElement codeCreateLocal = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class, "CODE_$CREATE_LOCAL", "-3");
        private final CodeVariableElement codeCreateObject = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class, "CODE_$CREATE_OBJECT", "-4");
        private final CodeVariableElement codeCreateNull = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class, "CODE_$CREATE_NULL", "-5");
        private final CodeVariableElement codeCreateFinallyGenerator = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class, "CODE_$CREATE_FINALLY_GENERATOR", "-6");
        private final CodeVariableElement codeEndFinallyGenerator = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class, "CODE_$END_FINALLY_GENERATOR", "-7");
        private final CodeVariableElement codeEndSerialize = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class, "CODE_$END", "-8");
        private final CodeVariableElement codeCreateOuterObject = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class, "CODE_$CREATE_OUTER_OBJECT", "-9");
        private static final int MAX_OBJECT_BYTES = 65536;

        private final CodeVariableElement buffer = addField(this, Set.of(PRIVATE, FINAL), DataOutput.class, "buffer");
        private final CodeVariableElement callback = addField(this, Set.of(PRIVATE, FINAL), types.BytecodeSerializer, "callback");
        private final CodeVariableElement outer = addField(this, Set.of(PRIVATE, FINAL), this.asType(), "outer");
        private final CodeVariableElement depth = addField(this, Set.of(PRIVATE, FINAL), type(int.class), "depth");
        private final CodeVariableElement objects = addField(this, Set.of(PRIVATE, FINAL),
                        generic(HashMap.class, Object.class, Integer.class), "objects");
        private final CodeVariableElement builtNodes = addField(this, Set.of(PRIVATE, FINAL), generic(ArrayList.class, model.getTemplateType().asType()), "builtNodes");
        private final CodeVariableElement rootStack = addField(this, Set.of(PRIVATE, FINAL), generic(ArrayDeque.class, serializationRootNode.asType()), "rootStack");
        private final CodeVariableElement labelCount = addField(this, Set.of(PRIVATE), int.class, "labelCount");
        private final CodeVariableElement referencedDepth = addField(this, Set.of(PRIVATE), int.class, "referencedDepth");
        /**
         * Reused scratch buffer for object payloads that may be hoisted to an outer context.
         * Discarded once an object exceeds {@link #MAX_OBJECT_BYTES}, so one large constant does
         * not pin the array.
         */
        private final CodeVariableElement objectBytes = addField(this, Set.of(PRIVATE), declaredType(ByteArrayOutputStream.class), "objectBytes");
        private final CodeVariableElement maxObjectBytes = addField(this, Set.of(PRIVATE, STATIC, FINAL), int.class, "MAX_OBJECT_BYTES", String.valueOf(MAX_OBJECT_BYTES));

        private final CodeVariableElement[] codeBegin;
        private final CodeVariableElement[] codeEnd;

        SerializationStateElement() {
            super(Set.of(PRIVATE, STATIC), ElementKind.CLASS, null, "SerializationState");
            this.getImplements().add(types.BytecodeSerializer_SerializerContext);

            objects.createInitBuilder().startNew("HashMap<>").end();
            builtNodes.createInitBuilder().startNew("ArrayList<>").end();
            rootStack.createInitBuilder().startNew("ArrayDeque<>").end();

            addField(this, Set.of(PRIVATE), int.class, "localCount");
            addField(this, Set.of(PRIVATE), int.class, "stackValueCount");
            addField(this, Set.of(PRIVATE), int.class, "rootCount");
            addField(this, Set.of(PRIVATE), int.class, "finallyGeneratorCount");

            codeBegin = new CodeVariableElement[model.getOperations().size() + 1];
            codeEnd = new CodeVariableElement[model.getOperations().size() + 1];

            // Only allocate serialization codes for non-internal operations.
            for (OperationModel o : model.getUserOperations()) {
                if (o.hasChildren()) {
                    codeBegin[o.id] = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class,
                                    "CODE_BEGIN_" + ElementUtils.createConstantName(o.name), String.valueOf(o.id) + " << 1");
                    codeEnd[o.id] = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class,
                                    "CODE_END_" + ElementUtils.createConstantName(o.name), "(" + String.valueOf(o.id) + " << 1) | 0b1");
                } else {
                    codeBegin[o.id] = addField(this, Set.of(PRIVATE, STATIC, FINAL), short.class,
                                    "CODE_EMIT_" + ElementUtils.createConstantName(o.name), String.valueOf(o.id) + " << 1");
                }
            }

            this.add(createConstructor());
            this.add(createPushConstructor());

            this.add(createSerializeObject());
            this.add(createSerializeOuterObject());
            this.add(createWriteBytecodeNode());
        }

        private CodeExecutableElement createConstructor() {
            CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), null, this.getSimpleName().toString());
            method.addParameter(new CodeVariableElement(buffer.getType(), buffer.getName()));
            method.addParameter(new CodeVariableElement(callback.getType(), callback.getName()));

            CodeTreeBuilder b = method.createBuilder();

            b.startAssign("this", buffer).variable(buffer).end();
            b.startAssign("this", callback).variable(callback).end();
            b.startAssign("this", outer).string("null").end();
            b.startAssign("this", depth).string("0").end();

            return method;
        }

        private CodeExecutableElement createPushConstructor() {
            CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), null, this.getSimpleName().toString());
            method.addParameter(new CodeVariableElement(buffer.getType(), buffer.getName()));
            method.addParameter(new CodeVariableElement(this.asType(), outer.getName()));

            CodeTreeBuilder b = method.createBuilder();

            b.startAssign("this", buffer).variable(buffer).end();
            b.startAssign("this", callback).field(outer.getName(), callback).end();
            b.startAssign("this", outer).variable(outer).end();
            b.startAssign("this", depth).startCall("safeCastShort").startGroup().field(outer.getName(), depth).string(" + 1").end(3);

            return method;
        }

        private CodeExecutableElement createWriteBytecodeNode() {
            CodeExecutableElement ex = GeneratorUtils.override(types.BytecodeSerializer_SerializerContext, "writeBytecodeNode", new String[]{"buffer", "node"});
            mergeSuppressWarnings(ex, "hiding");
            CodeTreeBuilder b = ex.createBuilder();
            b.startDeclaration(serializationRootNode.asType(), "serializationRoot");
            b.cast(serializationRootNode.asType()).string("node");
            b.end();
            b.statement("buffer.writeInt(serializationRoot.contextDepth)");
            b.statement("buffer.writeInt(serializationRoot.rootIndex)");
            b.startAssign("this", referencedDepth).startStaticCall(type(Math.class), "max").field("this", referencedDepth).string("serializationRoot.contextDepth").end(2);

            return ex;
        }

        /**
         * Each serialization context (the root parse and each finally generator) has its own object
         * table, but an object is created only once: in the outermost context whose root nodes it
         * references. Inner contexts refer to that table entry with
         * {@code CODE_$CREATE_OUTER_OBJECT}.
         */
        private CodeExecutableElement createSerializeObject() {
            CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "serializeObject");
            method.addParameter(new CodeVariableElement(type(Object.class), "object"));
            method.addThrownType(type(IOException.class));
            CodeTreeBuilder b = method.createBuilder();

            b.startDeclaration(type(Object.class), "key").startCall("ACCESS.getSerializationKey").string("object").end(2);
            b.startDeclaration(declaredType(Integer.class), "index").startCall(objects, "get").string("key").end(2);
            b.startIf().string("index != null").end().startBlock();
            b.startReturn().string("index").end();
            b.end();

            b.startFor().type(this.asType()).string(" s = ").variable(outer).string("; s != null; s = ").field("s", outer).end().startBlock();
            b.startDeclaration(declaredType(Integer.class), "outerIndex").startCall("s." + objects.getName(), "get").string("key").end(2);
            b.startIf().string("outerIndex != null").end().startBlock();
            b.startReturn().startCall("serializeOuterObject").string("key").string("s").string("outerIndex").end(2);
            b.end();
            b.end();

            b.startIf().string("object == null").end().startBlock();
            b.startAssign("index").startCall(objects, "size").end(2);
            b.startStatement().startCall(objects, "put").string("null").string("index").end(2);
            b.startStatement().startCall(buffer, "writeShort").staticReference(codeCreateNull).end(2);
            b.startReturn().string("index").end();
            b.end();

            b.startIf().variable(outer).string(" == null").end().startBlock();
            b.startAssign("index").startCall(objects, "size").end(2);
            b.startStatement().startCall(objects, "put").string("key").string("index").end(2);
            b.startStatement().startCall(buffer, "writeShort").staticReference(codeCreateObject).end(2);
            b.startStatement().startCall(callback, "serialize").string("this").variable(buffer).string("object").end(2);
            b.startReturn().string("index").end();
            b.end();

            b.lineComment("Serialize to a reusable buffer, then write bytes to the outermost context that can create the object.");
            b.startIf().variable(objectBytes).string(" == null || ").startCall(objectBytes, "size").end().string(" > ").staticReference(maxObjectBytes).end().startBlock();
            b.startAssign(objectBytes).startNew(declaredType(ByteArrayOutputStream.class)).end(2);
            b.end().startElseBlock();
            b.startStatement().startCall(objectBytes, "reset").end(2);
            b.end();
            b.startAssign("this", referencedDepth).string("0").end();
            b.startStatement().startCall(callback, "serialize").string("this");
            b.startNew(declaredType(DataOutputStream.class)).variable(objectBytes).end();
            b.string("object");
            b.end(2);
            b.declaration(this.asType(), "target", "this");
            b.startWhile().field("target", depth).string(" > ").field("this", referencedDepth).end().startBlock();
            b.startAssign("target").field("target", outer).end();
            b.end();
            b.startDeclaration(type(int.class), "targetIndex").startCall("target." + objects.getName(), "size").end(2);
            b.startStatement().startCall("target." + objects.getName(), "put").string("key").string("targetIndex").end(2);
            b.startStatement().startCall("target." + buffer.getName(), "writeShort").staticReference(codeCreateObject).end(2);
            b.startStatement().startCall("target." + buffer.getName(), "write").startCall(objectBytes, "toByteArray").end(3);
            b.startIf().startCall(objectBytes, "size").end().string(" > ").staticReference(maxObjectBytes).end().startBlock();
            b.startAssign(objectBytes).string("null").end();
            b.end();
            b.startIf().string("target == this").end().startBlock();
            b.startReturn().string("targetIndex").end();
            b.end();
            b.startReturn().startCall("serializeOuterObject").string("key").string("target").string("targetIndex").end(2);
            return method;
        }

        private CodeExecutableElement createSerializeOuterObject() {
            CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), type(int.class), "serializeOuterObject");
            method.addParameter(new CodeVariableElement(type(Object.class), "key"));
            method.addParameter(new CodeVariableElement(this.asType(), "target"));
            method.addParameter(new CodeVariableElement(type(int.class), "targetIndex"));
            method.addThrownType(type(IOException.class));
            CodeTreeBuilder b = method.createBuilder();

            b.startDeclaration(type(int.class), "index").startCall(objects, "size").end(2);
            b.startStatement().startCall(objects, "put").string("key").string("index").end(2);
            b.startStatement().startCall(buffer, "writeShort").staticReference(codeCreateOuterObject).end(2);
            b.startStatement().startCall(buffer, "writeShort").string(BytecodeRootNodeElement.safeCastShort("target." + depth.getName())).end(2);
            b.startStatement().startCall(buffer, "writeInt").string("targetIndex").end(2);
            b.startReturn().string("index").end();
            return method;
        }

        void writeByte(CodeTreeBuilder b, String value) {
            writeByte(b, CodeTreeBuilder.singleString(value));
        }

        void writeByte(CodeTreeBuilder b, CodeTree value) {
            b.startStatement();
            b.string("serialization.", buffer.getName(), ".").startCall("writeByte");
            b.tree(value).end();
            b.end();
        }

        void writeShort(CodeTreeBuilder b, CodeVariableElement label) {
            writeShort(b, b.create().staticReference(label).build());
        }

        void writeShort(CodeTreeBuilder b, String value) {
            writeShort(b, CodeTreeBuilder.singleString(value));
        }

        void writeShort(CodeTreeBuilder b, CodeTree value) {
            b.startStatement();
            b.string("serialization.", buffer.getName(), ".").startCall("writeShort");
            b.tree(value).end();
            b.end();
        }

        void writeInt(CodeTreeBuilder b, String value) {
            writeInt(b, CodeTreeBuilder.singleString(value));
        }

        void writeInt(CodeTreeBuilder b, CodeTree value) {
            b.startStatement();
            b.string("serialization.", buffer.getName(), ".").startCall("writeInt");
            b.tree(value).end();
            b.end();
        }

        void writeLong(CodeTreeBuilder b, String value) {
            writeLong(b, CodeTreeBuilder.singleString(value));
        }

        void writeLong(CodeTreeBuilder b, CodeTree value) {
            b.startStatement();
            b.string("serialization.", buffer.getName(), ".").startCall("writeLong");
            b.tree(value).end();
            b.end();
        }

        void writeBytes(CodeTreeBuilder b, String value) {
            writeBytes(b, CodeTreeBuilder.singleString(value));
        }

        void writeBytes(CodeTreeBuilder b, CodeTree value) {
            b.startStatement();
            b.string("serialization.", buffer.getName(), ".").startCall("write");
            b.tree(value).end();
            b.end();
        }

    }

    final class DeserializationStateElement extends CodeTypeElement implements ElementHelpers {

        private final CodeVariableElement depth;

        DeserializationStateElement() {
            super(Set.of(PRIVATE, STATIC, FINAL), ElementKind.CLASS, null, "DeserializationState");
            this.setEnclosingElement(parent);
            this.getImplements().add(types.BytecodeDeserializer_DeserializerContext);

            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), this.asType(), "outer"));
            this.depth = this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), type(int.class), "depth"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), generic(ArrayList.class, Object.class), "consts")).//
                            createInitBuilder().startNew("ArrayList<>").end();
            this.add(new CodeVariableElement(Set.of(PRIVATE), types.BytecodeSupport_ConstantsBuffer, "validatedConstants"));
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), generic(ArrayList.class, model.getTemplateType().asType()), "builtNodes")).//
                            createInitBuilder().startNew("ArrayList<>").end();
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), generic(context.getDeclaredType(ArrayList.class), types.BytecodeLabel), "labels")).//
                            createInitBuilder().startNew("ArrayList<>").end();
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), generic(context.getDeclaredType(ArrayList.class), types.BytecodeLocal), "locals")).//
                            createInitBuilder().startNew("ArrayList<>").end();
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), generic(context.getDeclaredType(ArrayList.class), types.StackValue), "stackValues")).//
                            createInitBuilder().startNew("ArrayList<>").end();
            this.add(new CodeVariableElement(Set.of(PRIVATE, FINAL), generic(ArrayList.class, Runnable.class), "finallyGenerators")).//
                            createInitBuilder().startNew("ArrayList<>").end();
            this.add(createConstructor());
            this.add(createValidateConstant());
            this.add(createReadBytecodeNode());
            this.add(createGetContext());
        }

        private CodeExecutableElement createConstructor() {
            CodeExecutableElement constructor = new CodeExecutableElement(Set.of(PRIVATE), null, this.getSimpleName().toString());
            constructor.addParameter(new CodeVariableElement(this.asType(), "outer"));

            CodeTreeBuilder b = constructor.createBuilder();
            b.statement("this.outer = outer");
            b.statement("this.depth = (outer == null) ? 0 : outer.depth + 1");

            return constructor;
        }

        private CodeExecutableElement createValidateConstant() {
            CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), type(boolean.class), "validateConstant");
            CodeTreeBuilder b = method.createBuilder();
            b.startIf().string("validatedConstants == null").end().startBlock();
            b.startAssign("validatedConstants").startNew(types.BytecodeSupport_ConstantsBuffer).end(2);
            b.end();
            b.declaration(type(int.class), "index", "consts.size() - 1");
            b.declaration(type(Object.class), "constant", "consts.get(index)");
            b.startIf().string("constant == null").end().startBlock();
            b.statement("validatedConstants.addNull()");
            b.statement("return true");
            b.end();
            b.declaration(type(int.class), "previousIndex", "validatedConstants.add(constant)");
            b.startAssert().string("previousIndex == index : ");
            b.doubleQuote("Distinct constants at serialized object table indices ").string(" + previousIndex + ");
            b.doubleQuote(" and ").string(" + index + ").doubleQuote(" deserialized to an equal object ").string(" + constant + ");
            b.doubleQuote(". The objects were distinct during parsing but equal after deserialization. " +
                            "The deserializer must preserve distinctions between constants, or the parser must canonicalize them to match deserialization.").end();
            b.statement("return true");
            return method;
        }

        private CodeExecutableElement createReadBytecodeNode() {
            CodeExecutableElement ex = GeneratorUtils.override(types.BytecodeDeserializer_DeserializerContext, "readBytecodeNode", new String[]{"buffer"});
            CodeTreeBuilder b = ex.createBuilder();
            b.statement("return getContext(buffer.readInt()).builtNodes.get(buffer.readInt())");
            return ex;
        }

        private CodeExecutableElement createGetContext() {
            CodeExecutableElement method = new CodeExecutableElement(Set.of(PRIVATE), this.asType(), "getContext");
            method.addParameter(new CodeVariableElement(type(int.class), "targetDepth"));

            CodeTreeBuilder b = method.createBuilder();

            b.startAssert().string("targetDepth >= 0").end();

            b.declaration(this.asType(), "ctx", "this");
            b.startWhile().string("ctx.depth != targetDepth").end().startBlock();
            b.statement("ctx = ctx.outer");
            b.end();

            b.statement("return ctx");

            return method;
        }

    }
}
