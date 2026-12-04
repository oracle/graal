/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.nativebridge.processor;

import org.graalvm.nativebridge.processor.AbstractBridgeParser.MarshallerData;
import org.graalvm.nativebridge.processor.AbstractServiceParser.AbstractEndPointMethodProvider;
import org.graalvm.nativebridge.processor.AbstractServiceParser.MethodData;
import org.graalvm.nativebridge.processor.AbstractServiceParser.ServiceDefinitionData;

import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

abstract class AbstractPanamaServiceGenerator extends AbstractNativeServiceGenerator {

    static final String MARSHALLED_LENGTH_PARAMETER = "marshalledLength";
    static final String OBJECT_ID_PARAMETER = "objectId";
    static final String FOREIGN_METHODS = "ForeignMethods";
    static final String FOREIGN_METHODS_FIELD = "foreignMethods";

    final PanamaTypeCache typeCache;

    AbstractPanamaServiceGenerator(AbstractServiceParser parser, PanamaTypeCache typeCache,
                    ServiceDefinitionData definitionData, FactoryMethodInfo factoryMethodInfo) {
        super(parser, typeCache, definitionData, factoryMethodInfo);
        this.typeCache = typeCache;
    }

    /**
     * Describes a generated start point method together with the end point method it calls. The
     * start point downcall descriptor, the start point invocation, the end point method and, for
     * end points called by upcalls, the end point method handle lookup are all derived from this
     * single description, so they cannot get out of sync.
     *
     * @param methodData the bridged method
     * @param endPointName the end point method name, including the overload suffix
     * @param startPointReturnType the return type of the start point downcall
     * @param startPointParameters the explicit parameters of the start point downcall. The implicit
     *            isolate and object handle parameters are not included.
     * @param endPointReturnType the return type of the end point method
     * @param endPointParameters all parameters of the end point method, including the implicit
     *            isolate and object handle parameters
     */
    record GeneratedMethodInfo(MethodData methodData,
                    CharSequence endPointName,
                    TypeMirror startPointReturnType,
                    List<CodeBuilder.Parameter> startPointParameters,
                    TypeMirror endPointReturnType,
                    List<CodeBuilder.Parameter> endPointParameters,
                    List<MarshalledParameter> binaryMarshalledParameters,
                    List<MarshalledParameter> marshalledOutParameters,
                    List<MarshalledParameter> referenceOutParameters,
                    List<MarshalledParameter> arrayParameters,
                    boolean hasReferenceParameters,
                    boolean hasBinaryMarshalledResult,
                    boolean hasLengthOutParameter) {

        List<MarshalledParameter> ownedHandleArrays() {
            return arrayParameters.stream().filter(array -> createsArrayHandles(array.marshallerData)).toList();
        }

        boolean hasMarshalledData() {
            return !binaryMarshalledParameters.isEmpty();
        }
    }

    /**
     * Returns the implicit leading parameters of an end point method, the isolate (thread) and the
     * object handle.
     */
    abstract List<CodeBuilder.Parameter> endPointImplicitParameters(CodeBuilder builder);

    /**
     * Returns the end point type of the marshalled data buffer.
     */
    abstract TypeMirror endPointBufferType();

    /**
     * Returns the end point type of the marshalled length out parameter.
     */
    abstract TypeMirror endPointOutLengthType();

    /**
     * Returns the name of an end point parameter holding an array or the marshalled length.
     */
    abstract CharSequence endPointArrayLocal(CharSequence parameterName);

    final List<GeneratedMethodInfo> computeGeneratedMethodInfos(CodeBuilder builder) {
        List<GeneratedMethodInfo> result = new ArrayList<>(getDefinition().toGenerate.size());
        for (MethodData methodData : getDefinition().toGenerate) {
            result.add(computeGeneratedMethodInfo(builder, methodData));
        }
        return result;
    }

    private GeneratedMethodInfo computeGeneratedMethodInfo(CodeBuilder builder, MethodData methodData) {
        AbstractEndPointMethodProvider endPointMethodProvider = getParser().endPointMethodProvider;
        TypeMirror intType = types.getPrimitiveType(TypeKind.INT);
        List<? extends VariableElement> formalParameters = methodData.element.getParameters();
        List<? extends TypeMirror> formalParameterTypes = methodData.type.getParameterTypes();
        List<CodeBuilder.Parameter> startParams = new ArrayList<>();
        List<CodeBuilder.Parameter> endParams = new ArrayList<>(endPointImplicitParameters(builder));
        List<MarshalledParameter> binaryMarshalledParameters = new ArrayList<>();
        List<MarshalledParameter> marshalledOutParameters = new ArrayList<>();
        List<MarshalledParameter> referenceOutParameters = new ArrayList<>();
        List<MarshalledParameter> arrayParameters = new ArrayList<>();
        boolean hasReferenceParameters = false;
        int nonReceiverParameterStart = getDefinition().hasCustomDispatch() ? 1 : 0;
        for (int i = nonReceiverParameterStart; i < formalParameters.size(); i++) {
            MarshallerData marshallerData = methodData.getParameterMarshaller(i);
            CharSequence parameterName = formalParameters.get(i).getSimpleName();
            TypeMirror parameterType = formalParameterTypes.get(i);
            if (endPointMethodProvider.isBinaryMarshallable(marshallerData, parameterType)) {
                binaryMarshalledParameters.add(new MarshalledParameter(parameterName, parameterType, false, marshallerData));
            } else {
                TypeMirror startType = endPointMethodProvider.getEntryPointMethodParameterType(marshallerData, parameterType);
                TypeMirror endType = endPointMethodProvider.getEndPointMethodParameterType(marshallerData, parameterType);
                boolean array = parameterType.getKind() == TypeKind.ARRAY;
                if ((marshallerData.isReference() || marshallerData.isValue()) && array) {
                    startParams.add(CodeBuilder.newParameter(startType, arraySegmentLocal(parameterName)));
                    endParams.add(CodeBuilder.newParameter(endType, endPointArrayLocal(parameterName)));
                    if (!hasDirectionLength(marshallerData)) {
                        startParams.add(CodeBuilder.newParameter(intType, arrayLengthLocal(parameterName)));
                        endParams.add(CodeBuilder.newParameter(intType, arrayLengthLocal(parameterName)));
                    }
                    if (marshallerData.isReference() && marshallerData.out != null) {
                        referenceOutParameters.add(new MarshalledParameter(parameterName, parameterType, false, marshallerData));
                    }
                    arrayParameters.add(new MarshalledParameter(parameterName, parameterType, false, marshallerData));
                } else if (marshallerData.isReference() || marshallerData.isPeerReference()) {
                    startParams.add(CodeBuilder.newParameter(startType, handleLocal(parameterName)));
                    endParams.add(CodeBuilder.newParameter(endType, handleLocal(parameterName)));
                } else {
                    startParams.add(CodeBuilder.newParameter(startType, parameterName));
                    endParams.add(CodeBuilder.newParameter(endType, parameterName));
                }
                hasReferenceParameters |= marshallerData.isReference() || marshallerData.isPeerReference();
            }
            if (isOutParameter(marshallerData, parameterType)) {
                marshalledOutParameters.add(new MarshalledParameter(parameterName, parameterType, false, marshallerData));
            }
        }
        TypeMirror receiverMethodReturnType = methodData.type.getReturnType();
        MarshallerData returnTypeMarshaller = methodData.getReturnTypeMarshaller();
        boolean marshalledResult = endPointMethodProvider.isBinaryMarshallable(returnTypeMarshaller, receiverMethodReturnType);
        boolean arrayResult = receiverMethodReturnType.getKind() == TypeKind.ARRAY;
        boolean hasBinaryMarshalledResult = marshalledResult || !marshalledOutParameters.isEmpty();
        boolean hasLengthOutParameter = hasBinaryMarshalledResult || arrayResult;
        if (!binaryMarshalledParameters.isEmpty()) {
            startParams.add(CodeBuilder.newParameter(typeCache.memorySegment, MARSHALLED_DATA_PARAMETER));
            endParams.add(CodeBuilder.newParameter(endPointBufferType(), MARSHALLED_DATA_PARAMETER));
        }
        if (hasLengthOutParameter) {
            startParams.add(CodeBuilder.newParameter(typeCache.memorySegment, arraySegmentLocal(MARSHALLED_LENGTH_PARAMETER)));
            endParams.add(CodeBuilder.newParameter(endPointOutLengthType(), endPointArrayLocal(MARSHALLED_LENGTH_PARAMETER)));
        } else if (!binaryMarshalledParameters.isEmpty()) {
            startParams.add(CodeBuilder.newParameter(intType, MARSHALLED_LENGTH_PARAMETER));
            endParams.add(CodeBuilder.newParameter(intType, MARSHALLED_LENGTH_PARAMETER));
        }
        TypeMirror startReturnType;
        TypeMirror endReturnType;
        if (marshalledOutParameters.isEmpty()) {
            startReturnType = endPointMethodProvider.getEntryPointMethodParameterType(returnTypeMarshaller, receiverMethodReturnType);
            endReturnType = endPointMethodProvider.getEndPointMethodParameterType(returnTypeMarshaller, receiverMethodReturnType);
        } else {
            startReturnType = typeCache.memorySegment;
            endReturnType = endPointBufferType();
        }
        CharSequence endPointName;
        if (methodData.hasOverload()) {
            endPointName = String.format("%s$%d", methodData.element.getSimpleName(), methodData.overloadId);
        } else {
            endPointName = methodData.element.getSimpleName();
        }
        return new GeneratedMethodInfo(methodData, endPointName, startReturnType, startParams, endReturnType, endParams,
                        binaryMarshalledParameters, marshalledOutParameters, referenceOutParameters,
                        arrayParameters, hasReferenceParameters, hasBinaryMarshalledResult, hasLengthOutParameter);
    }

    static boolean createsArrayHandles(MarshallerData data) {
        return data.isReference() && !data.sameDirection && (data.in != null || data.out == null);
    }

    final void generateHandleRollbackDeclarations(CodeBuilder builder, List<MarshalledParameter> ownedArrays, boolean onHotSpot) {
        if (ownedArrays.isEmpty()) {
            return;
        }
        for (MarshalledParameter array : ownedArrays) {
            if (onHotSpot) {
                builder.lineStart().write(typeCache.memorySegment).space().write(arraySegmentLocal(array.parameterName)).lineEnd(" = null;");
            } else {
                builder.lineStart("long[] ").write(handlesArrayLocal(array.parameterName)).lineEnd(" = null;");
            }
        }
        builder.line("boolean handlesTransferred = false;");
    }

    final void generateHandleRollback(CodeBuilder builder, List<MarshalledParameter> ownedArrays, boolean onHotSpot) {
        if (ownedArrays.isEmpty()) {
            return;
        }
        builder.line("if (!handlesTransferred) {");
        builder.indent();
        for (MarshalledParameter array : ownedArrays) {
            CharSequence storage = onHotSpot ? arraySegmentLocal(array.parameterName) : handlesArrayLocal(array.parameterName);
            builder.lineStart().invokeStatic(typeCache.panamaUtil, "releaseUntransferredHandles", storage).lineEnd(";");
        }
        builder.dedent();
        builder.line("}");
    }

    final void generateHandleTransfer(CodeBuilder builder, CharSequence[] invokeParams) {
        builder.lineStart().write(typeCache.memorySegment).write(" downcallAddress = ").write(invokeParams[0]).lineEnd(";");
        builder.lineStart("long downcallIsolate = ").write(invokeParams[1]).lineEnd(";");
        builder.lineStart("long downcallReceiver = ").write(invokeParams[2]).lineEnd(";");
        invokeParams[0] = "downcallAddress";
        invokeParams[1] = "downcallIsolate";
        invokeParams[2] = "downcallReceiver";
        builder.line("handlesTransferred = true;");
    }

    final void generateMethodHandles(CodeBuilder builder, List<GeneratedMethodInfo> methodInfos) {
        for (GeneratedMethodInfo methodInfo : methodInfos) {
            CharSequence name = methodHandleName(methodInfo.methodData());
            builder.lineStart().writeModifiers(EnumSet.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)).space().write(typeCache.methodHandle).space().write(name).lineEnd(";");
        }
        builder.emptyLine();
        builder.line("static {");
        builder.indent();
        CharSequence linkerVar = "linker";
        builder.lineStart().write(typeCache.linker).space().write(linkerVar).write(" = ").invokeStatic(typeCache.linker, "nativeLinker").lineEnd(";");
        for (GeneratedMethodInfo methodInfo : methodInfos) {
            CharSequence name = methodHandleName(methodInfo.methodData());
            CodeBuilder functionDescriptor = functionDescriptor(builder, methodInfo);
            builder.lineStart().write(name).write(" = ").invoke(linkerVar, "downcallHandle", functionDescriptor.build()).lineEnd(";");
        }
        builder.dedent();
        builder.line("}");
        builder.emptyLine();
    }

    private CodeBuilder functionDescriptor(CodeBuilder builder, GeneratedMethodInfo methodInfo) {
        List<CharSequence> layouts = new ArrayList<>(3 + methodInfo.startPointParameters().size());
        String method;
        if (methodInfo.startPointReturnType().getKind() == TypeKind.VOID) {
            method = "ofVoid";
        } else {
            layouts.add(valueLayoutForJavaType(builder, types, typeCache, methodInfo.startPointReturnType()));
            method = "of";
        }
        // Isolate
        layouts.add(valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.LONG)));
        // Object handle
        layouts.add(valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.LONG)));
        for (CodeBuilder.Parameter parameter : methodInfo.startPointParameters()) {
            layouts.add(valueLayoutForJavaType(builder, types, typeCache, parameter.type));
        }
        return new CodeBuilder(builder).invokeStatic(typeCache.functionDescriptor, method, layouts.toArray(new CharSequence[0]));
    }

    /**
     * Generates the end point marshalling of an array result. For a non-{@code null} result, the
     * {@code byteSize} is computed once into a local whose name is passed to {@code allocateAndWrite}
     * and {@code writeLength}.
     */
    static void generateArrayResult(CodeBuilder builder, CharSequence result, CharSequence resultVar, CharSequence nullValue, CharSequence byteSize,
                    Consumer<CharSequence> allocateAndWrite, Consumer<CharSequence> writeLength) {
        CharSequence byteSizeVar = "resultByteSize";
        builder.lineStart("if (").write(result).write(" != null) ").lineEnd("{");
        builder.indent();
        builder.lineStart("int ").write(byteSizeVar).write(" = ").write(byteSize).lineEnd(";");
        builder.lineStart("if (").memberSelect(result, "length", false).write(" > 0) ").lineEnd("{");
        builder.indent();
        allocateAndWrite.accept(byteSizeVar);
        builder.dedent();
        builder.line("} else {");
        builder.indent();
        builder.lineStart().write(resultVar).write(" = ").write(nullValue).lineEnd(";");
        builder.dedent();
        builder.line("}");
        writeLength.accept(byteSizeVar);
        builder.dedent();
        builder.line("} else {");
        builder.indent();
        builder.lineStart().write(resultVar).write(" = ").write(nullValue).lineEnd(";");
        writeLength.accept(NULL_ARRAY_LENGTH);
        builder.dedent();
        builder.line("}");
    }

    /**
     * Generates the assignment of the memory holding an array result to {@code resultVar}. When
     * {@code marshalledDataVar} is non-{@code null}, the result reuses the marshalled parameters
     * buffer if the {@code byteSize} fits into its capacity, passed by the start point in
     * {@link #MARSHALLED_LENGTH_PARAMETER}, and its {@code marshalledDataAddress} is aligned to
     * {@code elementSize}. The start point copies the array using naturally aligned value layouts,
     * which fail on a misaligned address. Otherwise {@code allocate} assigns newly allocated memory.
     *
     * @param reuseValue the expression assigned to {@code resultVar} when the buffer is reused
     */
    static void generateArrayResultStorage(CodeBuilder builder, CharSequence resultVar, CharSequence byteSize, int elementSize,
                    CharSequence marshalledDataVar, CharSequence marshalledDataAddress, CharSequence reuseValue, Runnable allocate) {
        if (marshalledDataVar == null) {
            allocate.run();
            return;
        }
        CodeBuilder condition = new CodeBuilder(builder).write(byteSize).write(" <= ").write(MARSHALLED_LENGTH_PARAMETER);
        if (elementSize > 1) {
            condition.write(" && (").write(marshalledDataAddress).write(" & ").write((elementSize - 1) + "L").write(") == 0");
        }
        builder.lineStart("if (").write(condition.build()).lineEnd(") {");
        builder.indent();
        builder.lineStart().write(resultVar).write(" = ").write(reuseValue).lineEnd(";");
        builder.dedent();
        builder.line("} else {");
        builder.indent();
        allocate.run();
        builder.dedent();
        builder.line("}");
    }

    /**
     * Generates the start point check of an array result. Reads the marshalled length written by
     * the end point, assigns {@code null} to {@code resultVar} for {@link #NULL_ARRAY_LENGTH} and
     * opens the branch reading the array, which must be closed by
     * {@link #generateArrayResultCheckEnd(CodeBuilder)}.
     *
     * @return the name of the local holding the array length in bytes
     */
    static CharSequence generateArrayResultCheckStart(CodeBuilder builder, Types types, PanamaTypeCache typeCache, CharSequence resultVar) {
        CharSequence lengthVar = MARSHALLED_LENGTH_PARAMETER;
        TypeMirror intType = types.getPrimitiveType(TypeKind.INT);
        builder.lineStart().write(intType).space().write(lengthVar).write(" = ").//
                        invoke(arraySegmentLocal(MARSHALLED_LENGTH_PARAMETER), "get", valueLayoutForJavaType(builder, types, typeCache, intType), "0").lineEnd(";");
        builder.lineStart("if (").write(lengthVar).write(" == ").write(NULL_ARRAY_LENGTH).lineEnd(") {");
        builder.indent();
        builder.lineStart().write(resultVar).write(" = null").lineEnd(";");
        builder.dedent();
        builder.line("} else {");
        builder.indent();
        return lengthVar;
    }

    static void generateArrayResultCheckEnd(CodeBuilder builder) {
        builder.dedent();
        builder.line("}");
    }

    final CharSequence generateSizeEstimate(CodeBuilder builder, MethodData methodData,
                    List<MarshalledParameter> binaryMarshalledParameters,
                    boolean reserveSpaceForResult) {
        if (!binaryMarshalledParameters.isEmpty()) {
            CharSequence sizeVar = "marshalledParametersSizeEstimate";
            List<MarshalledParameter> usedParameters;
            if (reserveSpaceForResult && methodData.type.getReturnType().getKind() != TypeKind.VOID) {
                usedParameters = new ArrayList<>(1 + binaryMarshalledParameters.size());
                usedParameters.add(new MarshalledParameter(methodData.type.getReturnType(), methodData.getReturnTypeMarshaller()));
                usedParameters.addAll(binaryMarshalledParameters);
            } else {
                usedParameters = binaryMarshalledParameters;
            }
            generateSizeEstimate(builder, sizeVar, usedParameters, true, false);
            return sizeVar;
        } else {
            return null;
        }
    }

    final void generateMemorySegmentBinaryOutputInit(CodeBuilder builder, MethodData methodData, CharSequence marshalledOutputVar,
                    CharSequence arenaVar, List<MarshalledParameter> binaryMarshalledParameters,
                    boolean reserveSpaceForResult) {
        CharSequence sizeVar = generateSizeEstimate(builder, methodData, binaryMarshalledParameters, reserveSpaceForResult);
        if (sizeVar != null) {
            builder.lineStart().write(typeCache.memorySegmentBinaryOutput).space().write(marshalledOutputVar).write(" = ").invokeStatic(typeCache.memorySegmentBinaryOutput, "create", arenaVar,
                            sizeVar).lineEnd(";");
        }
    }

    final void generateGetExplicitReceiverPeer(CodeBuilder builder, DeclaredType peerType, CharSequence targetVar, CharSequence receiverVar) {
        CodeBuilder foreignObject = new CodeBuilder(builder).cast(typeCache.foreignObject, receiverVar, true);
        CodeBuilder getPeer = new CodeBuilder(builder).invoke(foreignObject.build(), "getPeer");
        builder.lineStart().write(peerType).space().write(targetVar).//
                        write(" = ").cast(peerType, getPeer.build(), false).lineEnd(";");
    }

    final CharSequence generateUnmarshallResult(CodeBuilder builder, MethodData methodData, CharSequence endPointResultVar,
                    CharSequence existingResultVar, CharSequence isolateVar, CharSequence marshalledInputVar) {
        TypeMirror returnType = methodData.type.getReturnType();
        if (marshalledInputVar != null) {
            CodeBuilder size = new CodeBuilder(builder).invoke(arraySegmentLocal(MARSHALLED_LENGTH_PARAMETER), "get", valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(
                            TypeKind.INT)), "0");
            CodeBuilder segment = new CodeBuilder(builder).invoke(endPointResultVar, "reinterpret", size.build());
            builder.lineStart().write(typeCache.binaryInput).space().write(marshalledInputVar).write(" = ").//
                            invokeStatic(typeCache.memorySegmentBinaryInput, "create", segment.build()).lineEnd(";");
            if (returnType.getKind() != TypeKind.VOID) {
                return marshallerSnippets(methodData.getReturnTypeMarshaller()).readResult(builder, returnType, endPointResultVar, existingResultVar, isolateVar, marshalledInputVar);
            }
        } else if (returnType.getKind() != TypeKind.VOID) {
            return marshallerSnippets(methodData.getReturnTypeMarshaller()).unmarshallResult(builder, returnType, endPointResultVar, existingResultVar, isolateVar);
        }
        return null;
    }

    final void generateCCharPointerBinaryOutputInit(CodeBuilder builder, CharSequence binaryOutputVar, CharSequence sizeEstimateVar,
                    CharSequence bufferSizeVar, CharSequence bufferVar,
                    boolean hasMarshalledArgs, boolean outParametersUpdate, boolean declare,
                    List<MarshalledParameter> marshalledParameters) {
        if (hasMarshalledArgs || outParametersUpdate) {
            generateSizeEstimate(builder, sizeEstimateVar, marshalledParameters, true, outParametersUpdate);
            builder.lineStart();
            if (declare) {
                builder.write(typeCache.cCharPointerBinaryOutput).space();
            }
            if (hasMarshalledArgs) {
                builder.write(binaryOutputVar).write(" = ").//
                                write(sizeEstimateVar).write(" > ").write(bufferSizeVar).write(" ? ").//
                                invokeStatic(typeCache.cCharPointerBinaryOutput, "create", sizeEstimateVar).write(" : ").//
                                invokeStatic(typeCache.binaryOutput, "create", bufferVar, bufferSizeVar, "false").lineEnd(";");
            } else {
                builder.write(binaryOutputVar).write(" = ").invokeStatic(typeCache.cCharPointerBinaryOutput, "create", sizeEstimateVar).lineEnd(";");
            }
        }
    }

    static CodeBuilder memorySegmentForAddressAndSize(CodeBuilder builder, PanamaTypeCache cache, CharSequence addressParameter, CharSequence size) {
        CodeBuilder rawAddress = new CodeBuilder(builder).invoke(addressParameter, "rawValue");
        CodeBuilder segment = new CodeBuilder(builder).invokeStatic(cache.memorySegment, "ofAddress", rawAddress.build());
        return new CodeBuilder(builder).invoke(segment.build(), "reinterpret", size);
    }

    static CharSequence methodHandleName(MethodData methodData) {
        CharSequence methodHandleName = Utilities.javaConstantName(methodData.element.getSimpleName());
        if (methodData.hasOverload()) {
            methodHandleName = methodHandleName + "$" + methodData.overloadId;
        }
        return methodHandleName;
    }

    static CharSequence methodAddressName(MethodData methodData) {
        CharSequence methodHandleName = methodData.element.getSimpleName();
        if (methodData.hasOverload()) {
            methodHandleName = methodHandleName + "$" + methodData.overloadId;
        }
        return methodHandleName;
    }

    static CharSequence arrayAddressLocal(CharSequence parameterName) {
        return parameterName + "Address";
    }

    static CharSequence arrayLengthLocal(CharSequence parameterName) {
        return parameterName + "Length";
    }

    static CharSequence arraySegmentLocal(CharSequence parameterName) {
        return parameterName + "Segment";
    }

    static CharSequence reinterpretedSegmentLocal(CharSequence parameterName) {
        return arraySegmentLocal(parameterName) + "Reinterpreted";
    }

    static CharSequence handlesArrayLocal(CharSequence parameterName) {
        return parameterName + "Handles";
    }

    static CharSequence handleLocal(CharSequence parameterName) {
        return parameterName + "Handle";
    }

    static String getDirectionLength(MarshallerData marshallerData) {
        AbstractServiceParser.DirectionData direction = marshallerData.in;
        if (direction == null) {
            direction = marshallerData.out;
        }
        return direction != null ? direction.lengthParameter : null;
    }

    static boolean hasDirectionLength(MarshallerData marshallerData) {
        return getDirectionLength(marshallerData) != null;
    }

    static CharSequence valueLayoutForJavaType(CodeBuilder builder, Types types, PanamaTypeCache cache, TypeMirror javaType) {
        String member = switch (javaType.getKind()) {
            case BOOLEAN -> "JAVA_BOOLEAN";
            case BYTE -> "JAVA_BYTE";
            case CHAR -> "JAVA_CHAR";
            case SHORT -> "JAVA_SHORT";
            case INT -> "JAVA_INT";
            case LONG -> "JAVA_LONG";
            case FLOAT -> "JAVA_FLOAT";
            case DOUBLE -> "JAVA_DOUBLE";
            case DECLARED -> {
                if (types.isSameType(cache.memorySegment, javaType)) {
                    yield "ADDRESS";
                } else {
                    throw new IllegalArgumentException("Java type " + javaType + " is neither memory segment nor a primitive type");
                }
            }
            default -> throw new IllegalArgumentException("Java type " + javaType + " is neither memory segment nor a primitive type");
        };
        return new CodeBuilder(builder).memberSelect(cache.valueLayout, member, false).build();
    }

    abstract PanamaMarshallerSnippet marshallerSnippets(MarshallerData marshallerData);

    abstract static class PanamaMarshallerSnippet extends AbstractMarshallerSnippet {

        final PanamaTypeCache typeCache;
        final ServiceDefinitionData definitionData;

        PanamaMarshallerSnippet(AbstractPanamaServiceGenerator generator, MarshallerData marshallerData) {
            super(marshallerData, generator.types, generator.typeCache);
            this.typeCache = generator.typeCache;
            this.definitionData = generator.getDefinition();
        }

        @SuppressWarnings({"static-method", "unused"})
        Set<CharSequence> getEndPointSuppressedWarnings(CodeBuilder builder, TypeMirror type) {
            return Collections.emptySet();
        }

        final void generateArrayRangeChecks(CodeBuilder builder, CharSequence parameter) {
            CharSequence arrayLength = new CodeBuilder(builder).memberSelect(parameter, "length", false).build();
            for (AbstractServiceParser.DirectionData direction : new AbstractServiceParser.DirectionData[]{marshallerData.in, marshallerData.out}) {
                if (direction == null || (resolveOffset(direction) == null && resolveLength(direction) == null)) {
                    continue;
                }
                CharSequence offset = resolveOffset(direction);
                offset = offset != null ? offset : "0";
                CharSequence length = resolveLength(direction);
                if (length == null) {
                    length = new CodeBuilder(builder).write(arrayLength).write(" - ").write(offset).build();
                }
                builder.lineStart().invokeStatic(typeCache.objects, "checkFromIndexSize", offset, length, arrayLength).lineEnd(";");
            }
        }

        abstract void marshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter,
                        CharSequence arenaVar, CharSequence binaryOutputVar);

        abstract void unmarshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence isolateVar, CharSequence binaryInputVar);

        abstract void marshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence marshalledOutputVar, CharSequence resultVariable);

        abstract void unmarshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence isolateVar, CharSequence marshalledInputVar, CharSequence resultVariable);

        abstract CharSequence marshallResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence arenaVar, CharSequence marshalledOutputVar,
                        CharSequence marshalledDataVar);

        abstract CharSequence unmarshallResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar);

        abstract void writeResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence marshalledOutputVar);

        abstract CharSequence readResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar,
                        CharSequence marshalledInputVar);

        final CharSequence allocateArrayFrom(CodeBuilder builder, TypeMirror componentType, CharSequence allocator, CharSequence array) {
            if (componentType.getKind() == TypeKind.BOOLEAN) {
                return new CodeBuilder(builder).invokeStatic(typeCache.panamaUtil, "allocateFrom", allocator, array).build();
            } else {
                return new CodeBuilder(builder).invoke(allocator, "allocateFrom", valueLayoutForJavaType(builder, types, typeCache, componentType), array).build();
            }
        }

        final CharSequence arrayFromSegment(CodeBuilder builder, TypeMirror componentType, CharSequence segment) {
            if (componentType.getKind() == TypeKind.BOOLEAN) {
                return new CodeBuilder(builder).invokeStatic(typeCache.panamaUtil, "toBooleanArray", segment).build();
            } else {
                return new CodeBuilder(builder).invoke(segment, "toArray", valueLayoutForJavaType(builder, types, typeCache, componentType)).build();
            }
        }

        final void copyArrayToSegment(CodeBuilder builder, TypeMirror componentType, CharSequence array, CharSequence arrayIndex,
                        CharSequence segment, CharSequence segmentOffset, CharSequence length) {
            if (componentType.getKind() == TypeKind.BOOLEAN) {
                builder.lineStart().invokeStatic(typeCache.panamaUtil, "copy", array, arrayIndex, segment, segmentOffset, length).lineEnd(";");
            } else {
                builder.lineStart().invokeStatic(typeCache.memorySegment, "copy", array, arrayIndex, segment,
                                valueLayoutForJavaType(builder, types, typeCache, componentType), segmentOffset, length).lineEnd(";");
            }
        }

        final void copySegmentToArray(CodeBuilder builder, TypeMirror componentType, CharSequence segment, CharSequence segmentOffset,
                        CharSequence array, CharSequence arrayIndex, CharSequence length) {
            if (componentType.getKind() == TypeKind.BOOLEAN) {
                builder.lineStart().invokeStatic(typeCache.panamaUtil, "copy", segment, segmentOffset, array, arrayIndex, length).lineEnd(";");
            } else {
                builder.lineStart().invokeStatic(typeCache.memorySegment, "copy", segment, valueLayoutForJavaType(builder, types, typeCache, componentType),
                                segmentOffset, array, arrayIndex, length).lineEnd(";");
            }
        }

        final CharSequence marshallNativeToHotSpotProxyInNative(CodeBuilder builder, CharSequence parameterName) {
            CodeBuilder foreignObject = new CodeBuilder(builder).cast(typeCache.foreignObject, parameterName, true);
            CodeBuilder peer = new CodeBuilder(builder).invoke(foreignObject.build(), "getPeer");
            CodeBuilder hsPeer = new CodeBuilder(builder).cast(typeCache.panamaHSPeer, peer.build(), true);
            return new CodeBuilder(builder).write(parameterName).write(" != null ? ").invoke(hsPeer.build(), "getHandle").write(" : ").write("0L").build();
        }

        final CharSequence marshallNativeToHotSpotProxyInHotSpot(CodeBuilder builder, CharSequence parameterName) {
            CodeBuilder foreignObject = new CodeBuilder(builder).cast(typeCache.foreignObject, parameterName, true);
            CodeBuilder peer = new CodeBuilder(builder).invoke(foreignObject.build(), "getPeer");
            CodeBuilder nativePeer = new CodeBuilder(builder).cast(typeCache.panamaNativePeer, peer.build(), true);
            return new CodeBuilder(builder).write(parameterName).write(" != null ? ").invoke(nativePeer.build(), "getHandle").write(" : ").write("0L").build();
        }

        final CharSequence marshallHotSpotToNativeProxyInNative(CodeBuilder builder, CharSequence parameterName) {
            return new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "create", parameterName).build();
        }

        final CharSequence marshallHotSpotToNativeProxyInHotSpot(CodeBuilder builder, CharSequence parameterName) {
            return new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "create", parameterName).build();
        }

        final CharSequence createProxyForIsolate(CodeBuilder builder, CharSequence isolateVar, CharSequence handleVar) {
            List<CharSequence> args = List.of(isolateVar, handleVar);
            CharSequence proxy;
            CodeBuilder peer = new CodeBuilder(builder).invokeStatic(typeCache.peer, "create", args.toArray(new CharSequence[0]));
            if (marshallerData.customDispatchFactory != null) {
                CodeBuilder foreignObject = new CodeBuilder(builder).invokeStatic(typeCache.foreignObject, "createUnbound", peer.build());
                proxy = new CodeBuilder(builder).invokeStatic((DeclaredType) marshallerData.customDispatchFactory.getEnclosingElement().asType(),
                                marshallerData.customDispatchFactory.getSimpleName(), foreignObject.build()).build();
            } else if (types.isSameType(marshallerData.forType, typeCache.foreignObject)) {
                proxy = new CodeBuilder(builder).invokeStatic(typeCache.foreignObject, "createUnbound", peer.build()).build();
            } else {
                CharSequence generatedProxyClass = new CodeBuilder(builder).write(types.erasure(marshallerData.forType)).write("Gen").build();
                proxy = new CodeBuilder(builder).invoke(generatedProxyClass, FACTORY_METHOD_NAME, peer.build()).build();
            }
            CodeBuilder result = new CodeBuilder(builder);
            result.write(handleVar).write(" != 0L ? ").write(proxy).write(" : ").write("null");
            return result.build();
        }

        final CharSequence resolveReference(CodeBuilder builder, TypeMirror resultType, CharSequence handleVar) {
            CharSequence classLiteral = new CodeBuilder(builder).classLiteral(resultType).build();
            CharSequence result = new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "resolve", handleVar, classLiteral).build();
            if (marshallerData.useCustomReceiverAccessor) {
                result = new CodeBuilder(builder).invokeStatic(definitionData.annotatedType, definitionData.customReceiverAccessor.getSimpleName(), result).build();
            }
            return result;
        }

        static int sizeOfJavaType(TypeMirror javaType) {
            return switch (javaType.getKind()) {
                case BOOLEAN, BYTE -> Byte.BYTES;
                case CHAR -> Character.BYTES;
                case SHORT -> Short.BYTES;
                case INT -> Integer.BYTES;
                case LONG -> Long.BYTES;
                case FLOAT -> Float.BYTES;
                case DOUBLE -> Double.BYTES;
                default -> throw new IllegalArgumentException("Java type " + javaType.getKind() + " is not a primitive type");
            };
        }
    }
}
