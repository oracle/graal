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
import org.graalvm.nativebridge.processor.AbstractServiceParser.MethodData;
import org.graalvm.nativebridge.processor.AbstractServiceParser.ServiceDefinitionData;

import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;

final class NativeToHotSpotPanamaServiceGenerator extends AbstractPanamaServiceGenerator {

    static final String START_POINT = "NativeToHSPanamaStartPoint";
    static final String END_POINT = "NativeToHSPanamaEndPoint";
    private static final String CACHE_FIELD = "cache_";
    private static final String HOST_ACCESS_FIELD = "hostAccess";
    private static final String SERVICE_ID_FIELD = "SERVICE_ID";
    private static final String NATIVE_RESULT_VARIABLE = "hsResult";
    private static final String NATIVE_ISOLATE_VARIABLE = "nativeIsolate";
    private static final String ISOLATE_ADDRESS_PARAMETER = "isolateAddress";

    NativeToHotSpotPanamaServiceGenerator(AbstractServiceParser parser, PanamaTypeCache typeCache, ServiceDefinitionData definitionData) {
        super(parser, typeCache, definitionData, resolveFactoryMethod(definitionData, parser.types, FACTORY_METHOD_NAME, START_POINT, END_POINT));
    }

    @Override
    void generateAPI(CodeBuilder builder, CharSequence targetClassSimpleName) {
        if (!getDefinition().hasCustomDispatch()) {
            builder.lineEnd("");
            generateStartPointFactory(builder, factoryMethod);
        }
    }

    @Override
    void generateImpl(CodeBuilder builder, CharSequence targetClassSimpleName) {
        List<GeneratedMethodInfo> methodInfos = computeGeneratedMethodInfos(builder);
        builder.lineEnd("");
        generateEndPointHandlesAccessor(builder);
        builder.lineEnd("");
        generateStartPoint(builder, methodInfos);
        builder.lineEnd("");
        generateEndPoint(builder, methodInfos);
    }

    @Override
    PanamaMarshallerSnippet marshallerSnippets(MarshallerData marshallerData) {
        return NativeToHotSpotPanamaMarshallerSnippet.forData(this, marshallerData);
    }

    @Override
    void generateCommonFactoryReturn(CodeBuilder builder, List<CharSequence> parameters) {
        generateIncludePredicateGuardedCommonFactoryReturn(builder, parameters, () -> {
            super.generateCommonFactoryReturn(builder, parameters);
        });
    }

    @Override
    void generateCommonCustomDispatchFactoryReturn(CodeBuilder builder) {
        builder.lineStart("return ").newInstance(factoryMethod.startPointSimpleName, parameterNames(factoryMethod.constructorParameters)).lineEnd(";");
    }

    @Override
    List<CodeBuilder.Parameter> endPointImplicitParameters(CodeBuilder builder) {
        return List.of(CodeBuilder.newParameter(types.getPrimitiveType(TypeKind.LONG), ISOLATE_ADDRESS_PARAMETER),
                        CodeBuilder.newParameter(types.getPrimitiveType(TypeKind.LONG), OBJECT_ID_PARAMETER));
    }

    @Override
    TypeMirror endPointBufferType() {
        return typeCache.memorySegment;
    }

    @Override
    TypeMirror endPointOutLengthType() {
        return typeCache.memorySegment;
    }

    @Override
    CharSequence endPointArrayLocal(CharSequence parameterName) {
        return arraySegmentLocal(parameterName);
    }

    private void generateEndPointHandlesAccessor(CodeBuilder builder) {
        builder.methodStart(Set.of(Modifier.STATIC), HotSpotToNativePanamaFactoryGenerator.ENDPOINT_HANDLES_METHOD, types.getArrayType(typeCache.methodHandle), List.of(), List.of());
        builder.indent();
        builder.lineStart("return ").memberSelect(factoryMethod.endPointSimpleName, HotSpotToNativePanamaFactoryGenerator.ENDPOINT_HANDLES, false).lineEnd(";");
        builder.dedent();
        builder.line("}");
    }

    private void generateStartPoint(CodeBuilder builder, List<GeneratedMethodInfo> methodInfos) {
        CacheSnippet cacheSnippets = cacheSnippets();
        builder.lineStart().annotation(typeCache.suppressWarnings, "restricted").lineEnd("");
        builder.classStart(EnumSet.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL), factoryMethod.startPointSimpleName,
                        getDefinition().annotatedType, Collections.emptyList());
        builder.indent();
        builder.lineEnd("");

        generateServiceId(builder);

        generateMarshallerFields(builder, false, Modifier.PRIVATE, Modifier.FINAL, Modifier.STATIC);
        builder.line("");

        if (!getDefinition().getUserCustomMarshallers().isEmpty()) {
            builder.methodStart(EnumSet.of(Modifier.STATIC), null,
                            null, Collections.emptyList(), Collections.emptyList());
            builder.indent();
            builder.lineStart().write(typeCache.marshallerConfig).write(" marshallerConfig = ").invokeStatic(getDefinition().marshallerConfig, "getInstance").lineEnd(";");
            generateMarshallerLookups(builder, false);
            builder.dedent();
            builder.line("}");
            builder.line("");
        }

        generateMethodHandles(builder, methodInfos);

        generateForeignMethods(builder);

        if (!getDefinition().hasCustomDispatch()) {
            generatePeerField(builder, getDefinition().peerType, PEER_FIELD);
            Set<Modifier> modifiers = EnumSet.of(Modifier.PRIVATE);
            if (!getDefinition().mutable) {
                modifiers.add(Modifier.FINAL);
            }
            builder.lineStart().writeModifiers(modifiers).space().write(FOREIGN_METHODS).space().write(FOREIGN_METHODS_FIELD).lineEnd(";");
            builder.line("");
        }

        if (generateCacheFields(builder, cacheSnippets)) {
            builder.lineEnd("");
        }

        builder.methodStart(Collections.emptySet(), factoryMethod.startPointSimpleName, null,
                        factoryMethod.constructorParameters, Collections.emptyList());
        builder.indent();
        builder.lineStart().call("super", parameterNames(factoryMethod.superCallParameters)).lineEnd(";");
        if (!getDefinition().hasCustomDispatch()) {
            builder.lineStart().memberSelect("this", PEER_FIELD, false).write(" = ").write(PEER_FIELD).lineEnd(";");
            generateForeignMethodsInit(builder, PEER_FIELD, false);
        }
        generateCacheFieldsInit(builder, cacheSnippets);
        builder.dedent();
        builder.line("}");

        if (!getDefinition().hasCustomDispatch()) {
            builder.line("");
            generateGetPeerMethod(builder, getDefinition().peerType, PEER_FIELD);
            builder.line("");
            generateSetPeerMethod(builder, getDefinition().peerType, PEER_FIELD);
        }

        for (GeneratedMethodInfo methodInfo : methodInfos) {
            generateStartMethod(builder, cacheSnippets, methodInfo);
        }

        builder.dedent();
        builder.line("}");
    }

    @Override
    void generateSetPeerBody(CodeBuilder builder, DeclaredType type, CharSequence fieldName, CharSequence parameter) {
        builder.lineStart("if (").write(parameter).lineEnd(" == null) {");
        builder.indent();
        builder.lineStart(FOREIGN_METHODS_FIELD).lineEnd(" = null;");
        builder.lineStart().memberSelect(FOREIGN_METHODS, CACHE_FIELD, false).lineEnd(" = null;");
        builder.dedent();
        builder.lineStart("} else if (").write(FOREIGN_METHODS_FIELD).lineEnd(" == null) {");
        builder.indent();
        CharSequence newPeer = new CodeBuilder(builder).cast(type, parameter, true).build();
        generateForeignMethodsInit(builder, newPeer, false);
        builder.dedent();
        builder.line("}");
        super.generateSetPeerBody(builder, type, fieldName, parameter);
    }

    private void generateStartMethod(CodeBuilder builder, CacheSnippet cacheSnippets, GeneratedMethodInfo methodInfo) {
        MethodData methodData = methodInfo.methodData();
        builder.line("");
        overrideMethod(builder, methodData);
        builder.indent();

        CharSequence receiver;
        CharSequence receiverHsPeer;
        CharSequence isolateVar = "hsIsolate";
        CharSequence marshalledOutputVar = "marshalledParametersOutput";
        CharSequence peerResultVar = "endPointResult";
        CharSequence marshalledInputVar = "marshalledResultInput";

        int nonReceiverParameterStart;
        if (getDefinition().hasCustomDispatch()) {
            receiver = methodData.element.getParameters().get(0).getSimpleName();
            receiverHsPeer = "hsPeer";
            nonReceiverParameterStart = 1;
        } else {
            receiver = "this";
            receiverHsPeer = PEER_FIELD;
            nonReceiverParameterStart = 0;
        }

        List<? extends VariableElement> formalParameters = methodData.element.getParameters();
        List<? extends TypeMirror> formalParameterTypes = methodData.type.getParameterTypes();
        List<CodeBuilder.Parameter> params = methodInfo.startPointParameters();
        List<MarshalledParameter> binaryMarshalledParameters = methodInfo.binaryMarshalledParameters();
        List<MarshalledParameter> marshalledOutParameters = methodInfo.marshalledOutParameters();
        List<MarshalledParameter> referenceOutParamers = methodInfo.referenceOutParameters();
        List<MarshalledParameter> arrayParameters = methodInfo.arrayParameters();
        List<MarshalledParameter> ownedArrays = methodInfo.ownedHandleArrays();
        boolean hasMarshalledParameters = methodInfo.hasMarshalledData();
        boolean hasBinaryMarshalledResult = methodInfo.hasBinaryMarshalledResult();
        boolean hasLengthOutParameter = methodInfo.hasLengthOutParameter();
        TypeMirror receiverMethodReturnType = methodData.type.getReturnType();
        boolean voidReceiverMethod = receiverMethodReturnType.getKind() == TypeKind.VOID;

        AbstractServiceParser.CacheData cacheData = methodData.cachedData;
        if (cacheData != null) {
            if (!marshalledOutParameters.isEmpty()) {
                throw new IllegalStateException("Idempotent cannot be used with Out parameters.");
            }
            String cacheFieldName = cacheData.cacheFieldName;
            String resVar = cacheFieldName + "Result";
            builder.lineStart().write(cacheData.cacheEntryType).space().write(resVar).write(" = ").write(cacheSnippets.readCache(builder, cacheFieldName, receiver)).lineEnd(";");
            builder.lineStart("if (").write(resVar).lineEnd(" == null) {");
            builder.indent();
            if (getDefinition().hasCustomDispatch()) {
                generateGetExplicitReceiverPeer(builder, typeCache.panamaHSPeer, receiverHsPeer, receiver);
                generateForeignMethodsInit(builder, receiverHsPeer, true);
            }
            generateInitIsolate(builder, methodData, isolateVar, receiverHsPeer, referenceOutParamers, hasBinaryMarshalledResult, !marshalledOutParameters.isEmpty());
            generateIsolateDeathHandlerBlockStart(builder, methodData);
            int staticBufferSize = getStaticBufferSize(methodInfo.binaryMarshalledParameters().size(), false, !marshalledOutParameters.isEmpty());
            CharSequence staticBufferVar = generateStaticBuffer(builder, staticBufferSize);
            generateBinaryOutputDeclaration(builder, hasMarshalledParameters, arrayParameters, ownedArrays, marshalledOutputVar);
            generateCCharPointerBinaryOutputInit(builder, marshalledOutputVar, "marshalledParametersSizeEstimate", Integer.toString(staticBufferSize), staticBufferVar,
                            hasMarshalledParameters, false, false, binaryMarshalledParameters);
            generateMarshallParameters(builder, methodData, null, marshalledOutputVar, !binaryMarshalledParameters.isEmpty(), hasLengthOutParameter);
            generateInvoke(builder, methodData, methodInfo.startPointReturnType(), hasLengthOutParameter, peerResultVar, receiverHsPeer, params, !ownedArrays.isEmpty());
            generateUnmarshallResult(builder, methodData, peerResultVar, resVar, isolateVar, hasBinaryMarshalledResult ? marshalledInputVar : null);
            builder.lineStart().write(cacheSnippets.writeCache(builder, cacheFieldName, receiver, resVar)).lineEnd(";");
            generateUnmanagedMemoryCleanUp(builder, hasLengthOutParameter, !binaryMarshalledParameters.isEmpty() ? MARSHALLED_DATA_PARAMETER : null, peerResultVar);
            generateBinaryOutputClose(builder, hasMarshalledParameters, arrayParameters, ownedArrays, marshalledOutputVar);
            generateIsolateDeathHandlerBlockEnd(builder, methodData, receiver);
            builder.dedent();
            builder.line("}");
            builder.lineStart("return ").write(resVar).lineEnd(";");
        } else {
            if (getDefinition().hasCustomDispatch()) {
                generateGetExplicitReceiverPeer(builder, typeCache.panamaHSPeer, receiverHsPeer, receiver);
                generateForeignMethodsInit(builder, receiverHsPeer, true);
            }
            generateInitIsolate(builder, methodData, isolateVar, receiverHsPeer, referenceOutParamers, hasBinaryMarshalledResult, !marshalledOutParameters.isEmpty());
            generateIsolateDeathHandlerBlockStart(builder, methodData);
            int staticBufferSize = getStaticBufferSize(methodInfo.binaryMarshalledParameters().size(), false, !marshalledOutParameters.isEmpty());
            CharSequence staticBufferVar = generateStaticBuffer(builder, staticBufferSize);
            generateBinaryOutputDeclaration(builder, hasMarshalledParameters, arrayParameters, ownedArrays, marshalledOutputVar);
            generateCCharPointerBinaryOutputInit(builder, marshalledOutputVar, "marshalledParametersSizeEstimate", Integer.toString(staticBufferSize), staticBufferVar,
                            hasMarshalledParameters, false, false, binaryMarshalledParameters);
            generateMarshallParameters(builder, methodData, null, marshalledOutputVar, !binaryMarshalledParameters.isEmpty(), hasLengthOutParameter);
            generateInvoke(builder, methodData, methodInfo.startPointReturnType(), hasLengthOutParameter, peerResultVar, receiverHsPeer, params, !ownedArrays.isEmpty());
            CharSequence actualResult = generateUnmarshallResult(builder, methodData, peerResultVar, null, isolateVar, hasBinaryMarshalledResult ? marshalledInputVar : null);
            for (int i = nonReceiverParameterStart; i < formalParameters.size(); i++) {
                PanamaMarshallerSnippet marshallerSnippets = marshallerSnippets(methodData.getParameterMarshaller(i));
                marshallerSnippets.unmarshallOutParameter(builder, formalParameterTypes.get(i), formalParameters.get(i).getSimpleName(), isolateVar, marshalledInputVar, actualResult);
            }
            if (!voidReceiverMethod) {
                builder.lineStart("return ").write(actualResult).lineEnd(";");
            }
            generateUnmanagedMemoryCleanUp(builder, hasLengthOutParameter, !binaryMarshalledParameters.isEmpty() ? MARSHALLED_DATA_PARAMETER : null, peerResultVar);
            generateBinaryOutputClose(builder, hasMarshalledParameters, arrayParameters, ownedArrays, marshalledOutputVar);
            generateIsolateDeathHandlerBlockEnd(builder, methodData, receiver);
        }

        builder.dedent();
        builder.line("}");
    }

    private void generateServiceId(CodeBuilder builder) {
        CodeBuilder factory = new CodeBuilder(builder).write(getDefinition().factory).write("Gen");
        CodeBuilder clz = new CodeBuilder(builder).classLiteral(getDefinition().annotatedType);
        builder.lineStart().writeModifiers(Set.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)).space().write(types.getPrimitiveType(TypeKind.INT)).space().write(SERVICE_ID_FIELD).write(
                        " = ").invoke(factory.build(), "lookupServiceId", clz.build()).lineEnd(";");

    }

    private void generateForeignMethods(CodeBuilder builder) {
        builder.classStart(Set.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL), FOREIGN_METHODS, null, List.of());
        builder.indent();
        builder.emptyLine();
        builder.lineStart().writeModifiers(EnumSet.of(Modifier.STATIC)).space().write(FOREIGN_METHODS).space().write(CACHE_FIELD).lineEnd(";");
        builder.emptyLine();
        builder.lineStart().writeModifiers(EnumSet.of(Modifier.FINAL)).space().write(typeCache.panamaHostAccess).space().write(HOST_ACCESS_FIELD).lineEnd(";");
        for (MethodData method : getDefinition().toGenerate) {
            CharSequence name = methodAddressName(method);
            builder.lineStart().writeModifiers(EnumSet.of(Modifier.FINAL)).space().write(typeCache.memorySegment).space().write(name).lineEnd(";");
        }
        builder.emptyLine();
        CodeBuilder.Parameter isolate = CodeBuilder.newParameter(typeCache.panamaHSIsolate, "isolate");
        builder.methodStart(Set.of(), FOREIGN_METHODS, null, List.of(isolate), List.of());
        builder.indent();
        builder.lineStart().write(HOST_ACCESS_FIELD).write(" = ").invoke(isolate.name, "getHostAccess").lineEnd(";");
        int methodCount = getDefinition().toGenerate.size();
        CharSequence endPointsVar = "endPoints";
        CharSequence countVar = "count";
        CodeBuilder wordPointerClz = new CodeBuilder(builder).classLiteral(typeCache.wordPointer);
        builder.lineStart().write(typeCache.wordPointer).space().write(endPointsVar).write(" = ").invokeStatic(typeCache.stackValue, "get", Integer.toString(methodCount),
                        wordPointerClz.build()).lineEnd(";");
        CodeBuilder endPointSegment = memorySegmentForAddressAndSize(builder, typeCache, endPointsVar, Integer.toString(methodCount * Long.BYTES));
        builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(countVar).write(" = ").invoke(HOST_ACCESS_FIELD, "lookupEndPoints", SERVICE_ID_FIELD, endPointSegment.build(),
                        Integer.toString(methodCount)).lineEnd(";");
        builder.lineStart("if (").write(countVar).write(" != ").write(Integer.toString(methodCount)).lineEnd(") {");
        builder.indent();
        builder.lineStart("throw ").newInstance(typeCache.illegalStateException, "\"The host returned \" + " + countVar + " + \" end points, expected " + methodCount + "\"").lineEnd(";");
        builder.dedent();
        builder.line("}");
        int index = 0;
        for (MethodData method : getDefinition().toGenerate) {
            CharSequence name = methodAddressName(method);
            CodeBuilder methodAddr = new CodeBuilder(builder).invoke(endPointsVar, "read", Integer.toString(index++));
            CodeBuilder raw = new CodeBuilder(builder).invoke(methodAddr.build(), "rawValue");
            builder.lineStart().write(name).write(" = ").invokeStatic(typeCache.memorySegment, "ofAddress", raw.build()).lineEnd(";");
        }
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.line("}");
        builder.emptyLine();
    }

    private static void generateForeignMethodsInit(CodeBuilder builder, CharSequence source, boolean localOnly) {
        CharSequence localVar = localOnly ? FOREIGN_METHODS_FIELD : "local" + FOREIGN_METHODS;
        CharSequence exportVar = localOnly ? null : FOREIGN_METHODS_FIELD;
        CharSequence isolate = new CodeBuilder(builder).invoke(source, "getIsolate").build();
        builder.lineStart().write(FOREIGN_METHODS).space().write(localVar).write(" = ").memberSelect(FOREIGN_METHODS, CACHE_FIELD, false).lineEnd(";");
        builder.lineStart("if (").write(localVar).write(" == null").lineEnd(") {");
        builder.indent();
        builder.lineStart().write(localVar).write(" = ").memberSelect(FOREIGN_METHODS, CACHE_FIELD, false).write(" = ").newInstance(FOREIGN_METHODS, isolate).lineEnd(";");
        builder.dedent();
        builder.line("}");
        if (!localOnly) {
            builder.lineStart().write(exportVar).write(" = ").write(localVar).lineEnd(";");
        }
    }

    private void generateBinaryOutputDeclaration(CodeBuilder builder, boolean hasMarshalledParameters,
                    List<MarshalledParameter> arrayParameters, List<MarshalledParameter> ownedArrays, CharSequence binaryOutputVar) {
        if (hasMarshalledParameters) {
            builder.lineStart().write(typeCache.cCharPointerBinaryOutput).space().write(binaryOutputVar).write(" = null").lineEnd(";");
        }
        for (MarshalledParameter marshalledParameter : arrayParameters) {
            builder.lineStart().write(typeCache.pinnedObject).space().write(pinLocal(marshalledParameter.parameterName)).write(" = null").lineEnd(";");
        }
        generateHandleRollbackDeclarations(builder, ownedArrays, false);
        if (hasMarshalledParameters || !arrayParameters.isEmpty()) {
            builder.line("try {");
            builder.indent();
        }
    }

    private void generateBinaryOutputClose(CodeBuilder builder, boolean hasMarshalledParameters,
                    List<MarshalledParameter> arrayParameters, List<MarshalledParameter> ownedArrays, CharSequence binaryOutputVar) {
        if (hasMarshalledParameters || !arrayParameters.isEmpty()) {
            builder.dedent();
            builder.line("} finally {");
            builder.indent();
            generateHandleRollback(builder, ownedArrays, false);
            for (MarshalledParameter marshalledParameter : arrayParameters) {
                CharSequence pinVar = pinLocal(marshalledParameter.parameterName);
                builder.lineStart("if (").write(pinVar).write(" != null").lineEnd(") {");
                builder.indent();
                builder.lineStart().invoke(pinVar, "close").lineEnd(";");
                builder.dedent();
                builder.line("}");
            }
            if (hasMarshalledParameters) {
                builder.lineStart("if (").write(binaryOutputVar).write(" != null").lineEnd(") {");
                builder.indent();
                builder.lineStart().invoke(binaryOutputVar, "close").lineEnd(";");
                builder.dedent();
                builder.line("}");
            }
            builder.dedent();
            builder.line("}");
        }
    }

    private void generateMarshallParameters(CodeBuilder builder, MethodData methodData, CharSequence arenaVar,
                    CharSequence marshalledOutputVar,
                    boolean hasMarshalledData, boolean hasLengthOutParameter) {
        int nonReceiverParameterStart = getDefinition().hasCustomDispatch() ? 1 : 0;
        List<? extends VariableElement> formalParameters = methodData.element.getParameters();
        List<? extends TypeMirror> formalParameterTypes = methodData.type.getParameterTypes();
        for (int i = nonReceiverParameterStart; i < formalParameters.size(); i++) {
            marshallerSnippets(methodData.getParameterMarshaller(i)).marshallParameter(builder, formalParameterTypes.get(i), formalParameters.get(i).getSimpleName(), arenaVar, marshalledOutputVar);
        }
        if (hasMarshalledData) {
            CodeBuilder raw = new CodeBuilder(builder).invoke(marshalledOutputVar, "getAddress");
            raw = new CodeBuilder(builder).invoke(raw.build(), "rawValue");
            builder.lineStart().write(typeCache.memorySegment).space().write(MARSHALLED_DATA_PARAMETER).write(" = ").invokeStatic(typeCache.memorySegment, "ofAddress", raw.build()).lineEnd(";");
        }
        if (hasLengthOutParameter) {
            CharSequence lenAddr = arrayAddressLocal(MARSHALLED_LENGTH_PARAMETER);
            CharSequence lenSeg = arraySegmentLocal(MARSHALLED_LENGTH_PARAMETER);
            CodeBuilder cint = new CodeBuilder(builder).classLiteral(typeCache.cIntPointer);
            builder.lineStart().write(typeCache.cIntPointer).space().write(lenAddr).write(" = ").invokeStatic(typeCache.stackValue, "get", cint.build()).lineEnd(";");
            if (hasMarshalledData) {
                CodeBuilder position = new CodeBuilder(builder).invoke(marshalledOutputVar, "getCapacity");
                builder.lineStart().invoke(lenAddr, "write", position.build()).lineEnd(";");
            }
            CodeBuilder segment = memorySegmentForAddressAndSize(builder, typeCache, lenAddr, Integer.toString(Integer.BYTES));
            builder.lineStart().write(typeCache.memorySegment).space().write(lenSeg).write(" = ").write(segment.build()).lineEnd(";");
        } else if (hasMarshalledData) {
            builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(MARSHALLED_LENGTH_PARAMETER).write(" = ").invoke(marshalledOutputVar, "getPosition").lineEnd(";");
        }
    }

    private void generateInvoke(CodeBuilder builder, MethodData method, TypeMirror endPointReturnType, boolean needsForeignMemoryCleanUp,
                    CharSequence target, CharSequence peerVar, List<CodeBuilder.Parameter> params, boolean transfersHandles) {
        CharSequence exceptionVar = "invokeException";
        TypeMirror returnType = endPointReturnType.getKind() == TypeKind.VOID ? null : endPointReturnType;
        if (returnType != null) {
            builder.lineStart().write(returnType).space().write(target);
            if (needsForeignMemoryCleanUp) {
                builder.write(" = ").memberSelect(typeCache.memorySegment, "NULL", false);
            }
            builder.lineEnd(";");
        }
        if (needsForeignMemoryCleanUp) {
            builder.line("try {");
            builder.indent();
        }
        builder.line("try {");
        builder.indent();
        builder.lineStart().invokeStatic(typeCache.panamaHostAccess, "prepareStackForUpcall").lineEnd(";");
        CharSequence[] invokeHandleParams = new CharSequence[3 + params.size()];
        invokeHandleParams[0] = new CodeBuilder(builder).memberSelect(FOREIGN_METHODS_FIELD, methodAddressName(method), false).build();
        CodeBuilder currentIsolate = new CodeBuilder(builder).invokeStatic(typeCache.currentIsolate, "getIsolate");
        invokeHandleParams[1] = new CodeBuilder(builder).invoke(currentIsolate.build(), "rawValue").build();
        invokeHandleParams[2] = new CodeBuilder(builder).invoke(peerVar, "getHandle").build();
        for (int i = 0; i < params.size(); i++) {
            invokeHandleParams[3 + i] = params.get(i).name;
        }
        if (transfersHandles) {
            generateHandleTransfer(builder, invokeHandleParams);
        }
        builder.lineStart();
        if (returnType != null) {
            builder.write(target).write(" = (").write(returnType).write(") ");
        }
        builder.invoke(methodHandleName(method), "invokeExact", invokeHandleParams).lineEnd(";");
        builder.dedent();
        builder.lineStart("} catch (").write(typeCache.throwable).space().write(exceptionVar).lineEnd(") {");
        builder.indent();
        builder.lineStart("throw ").invokeStatic(typeCache.panamaUtil, "handleInvokeException", exceptionVar).lineEnd(";");
        builder.dedent();
        builder.line("}");
        CodeBuilder foreignMethods = new CodeBuilder(builder).memberSelect(FOREIGN_METHODS_FIELD, HOST_ACCESS_FIELD, false);
        builder.lineStart().invoke(foreignMethods.build(), "rethrowHostPendingException").lineEnd(";");
    }

    private void generateUnmanagedMemoryCleanUp(CodeBuilder builder, boolean needsForeignMemoryCleanUp, CharSequence inSegmentVar, CharSequence outSegmentVar) {
        if (needsForeignMemoryCleanUp) {
            builder.dedent();
            builder.line("} finally {");
            builder.indent();

            if (inSegmentVar != null) {
                builder.lineStart("if (").invoke(inSegmentVar, "address").write(" != ").invoke(outSegmentVar, "address").lineEnd(") {");
                builder.indent();
            }
            CodeBuilder addr = new CodeBuilder(builder).invoke(outSegmentVar, "address");
            addr = new CodeBuilder(builder).invokeStatic(typeCache.wordFactory, "pointer", addr.build());
            builder.lineStart().invokeStatic(typeCache.unmanagedMemory, "free", addr.build()).lineEnd(";");
            if (inSegmentVar != null) {
                builder.dedent();
                builder.line("}");
            }
            builder.dedent();
            builder.line("}");
        }
    }

    private void generateInitIsolate(CodeBuilder builder, MethodData methodData, CharSequence isolateVar, CharSequence receiverHsPeer,
                    List<MarshalledParameter> outReferences, boolean hasBinaryMarshalledResult, boolean hasBinaryMarshalledOutParameters) {
        MarshallerData m = methodData.getReturnTypeMarshaller();
        boolean createsProxy = (m.isReference() || m.isPeerReference()) && m.sameDirection;
        if (!createsProxy) {
            for (MarshalledParameter param : outReferences) {
                if (param.marshallerData.sameDirection) {
                    createsProxy = true;
                    break;
                }
            }
        }
        boolean resultReadByMarshaller = hasBinaryMarshalledResult && !types.isSameType(typeCache.string, methodData.type.getReturnType());
        if (createsProxy || resultReadByMarshaller || hasBinaryMarshalledOutParameters) {
            builder.lineStart().write(typeCache.panamaHSIsolate).space().write(isolateVar).write(" = ").invoke(receiverHsPeer, "getIsolate").lineEnd(";");
        }
    }

    private void generateEndPoint(CodeBuilder builder, List<GeneratedMethodInfo> methodInfos) {
        builder.lineStart().annotation(typeCache.suppressWarnings, new String[]{"unused", "restricted"}).lineEnd("");
        builder.classStart(EnumSet.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL), factoryMethod.endPointSimpleName, null, Collections.emptyList());
        builder.indent();
        builder.lineEnd("");

        generateMarshallerFields(builder, false, Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL);

        if (!getDefinition().getUserCustomMarshallers().isEmpty()) {
            builder.methodStart(EnumSet.of(Modifier.STATIC), null,
                            null, Collections.emptyList(), Collections.emptyList());
            builder.indent();
            builder.lineStart().write(typeCache.marshallerConfig).write(" marshallerConfig = ").invokeStatic(getDefinition().marshallerConfig, "getInstance").lineEnd(";");
            generateMarshallerLookups(builder, false);
            builder.dedent();
            builder.line("}");
            builder.line("");
        }

        generateEndPointHandles(builder, methodInfos);
        for (GeneratedMethodInfo methodInfo : methodInfos) {
            builder.emptyLine();
            generateEndMethod(builder, methodInfo);
        }

        builder.dedent();
        builder.classEnd();
    }

    private void generateEndPointHandles(CodeBuilder builder, List<GeneratedMethodInfo> methodInfos) {
        builder.lineStart().writeModifiers(Set.of(Modifier.STATIC, Modifier.FINAL)).space().write(types.getArrayType(typeCache.methodHandle)).space().write(
                        HotSpotToNativePanamaFactoryGenerator.ENDPOINT_HANDLES).lineEnd(";");
        builder.lineEnd("");
        builder.methodStart(Set.of(Modifier.STATIC), null, null, List.of(), List.of());
        builder.indent();
        CharSequence lookupVar = "lookup";
        builder.lineStart().write(typeCache.methodHandlesLookup).space().write(lookupVar).write(" = ").invokeStatic(typeCache.methodHandles, "lookup").lineEnd(";");
        builder.line("try {");
        builder.indent();
        builder.lineStart().write(HotSpotToNativePanamaFactoryGenerator.ENDPOINT_HANDLES).write(" = ").newArray(typeCache.methodHandle, "").lineEnd(" {");
        builder.indent().indent();
        CharSequence endPointLiteral = new CodeBuilder(builder).write(factoryMethod.endPointSimpleName).write(".class").build();
        for (GeneratedMethodInfo methodInfo : methodInfos) {
            CodeBuilder nameLiteral = new CodeBuilder(builder).stringLiteral(methodInfo.endPointName());
            List<CharSequence> signature = new ArrayList<>();
            signature.add(new CodeBuilder(builder).classLiteral(methodInfo.endPointReturnType()).build());
            for (CodeBuilder.Parameter parameter : methodInfo.endPointParameters()) {
                signature.add(new CodeBuilder(builder).classLiteral(parameter.type).build());
            }
            CodeBuilder methodType = new CodeBuilder(builder).invokeStatic(typeCache.methodType, "methodType", signature.toArray(new CharSequence[0]));
            builder.lineStart().invoke(lookupVar, "findStatic", endPointLiteral, nameLiteral.build(), methodType.build()).lineEnd(",");
        }
        builder.dedent().dedent();
        builder.line("};");
        builder.dedent();
        CharSequence exceptionVar = "reflectiveException";
        builder.lineStart("} catch (").write(typeCache.reflectiveOperationException).space().write(exceptionVar).lineEnd(") {");
        builder.indent();
        builder.lineStart("throw ").newInstance(typeCache.runtimeException, exceptionVar).lineEnd(";");
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.line("}");
    }

    private void generateEndMethod(CodeBuilder builder, GeneratedMethodInfo methodInfo) {
        MethodData methodData = methodInfo.methodData();
        CharSequence isolateAddressVar = ISOLATE_ADDRESS_PARAMETER;
        CharSequence marshalledDataReinterpretedVar = MARSHALLED_DATA_PARAMETER + "Reinterpreted";
        CharSequence marshalledParametersInputVar = "marshalledParametersInput";
        CharSequence isolateVar = NATIVE_ISOLATE_VARIABLE;
        CharSequence allocatorVar = "marshallingAllocator";

        List<? extends VariableElement> methodParameters = methodData.element.getParameters();
        List<? extends TypeMirror> methodParameterTypes = methodData.type.getParameterTypes();
        Set<CharSequence> warnings = new TreeSet<>(Comparator.comparing(CharSequence::toString));
        Collections.addAll(warnings, "unused");
        if (!getDefinition().hasCustomDispatch() && Utilities.isParameterizedType(getDefinition().serviceType)) {
            warnings.add("unchecked");
        }
        for (int i = 0; i < methodParameters.size(); i++) {
            warnings.addAll(marshallerSnippets(methodData.getParameterMarshaller(i)).getEndPointSuppressedWarnings(builder, methodParameterTypes.get(i)));
        }
        builder.lineStart().annotation(typeCache.suppressWarnings, warnings.toArray(new CharSequence[0])).lineEnd("");
        builder.lineStart().annotation(typeCache.panamaEntryPoint, null).lineEnd("");
        int marshalledDataCount = methodInfo.binaryMarshalledParameters().size();
        List<MarshalledParameter> marshalledOutParameters = methodInfo.marshalledOutParameters();
        TypeMirror receiverMethodReturnType = methodData.type.getReturnType();
        boolean hasBinaryMarshalledResult = methodInfo.hasBinaryMarshalledResult();
        boolean hasLengthOutParameter = methodInfo.hasLengthOutParameter();
        boolean hasIsolate = hasLengthOutParameter || marshalledDataCount > 0 || methodInfo.hasReferenceParameters();
        TypeMirror endMethodReturnType = methodInfo.endPointReturnType();
        boolean voidReceiverMethod = receiverMethodReturnType.getKind() == TypeKind.VOID;
        boolean voidEndMethod = endMethodReturnType.getKind() == TypeKind.VOID;
        builder.methodStart(EnumSet.of(Modifier.STATIC), methodInfo.endPointName(), endMethodReturnType, methodInfo.endPointParameters(), Collections.emptyList());
        builder.indent();
        builder.line("try {");
        builder.indent();

        CharSequence[] actualParameters = new CharSequence[methodParameters.size()];
        int nonReceiverParameterStart;
        if (getDefinition().hasCustomDispatch()) {
            actualParameters[0] = "receiverObject";
            nonReceiverParameterStart = 1;
        } else {
            nonReceiverParameterStart = 0;
        }
        CharSequence resolvedDispatch;
        if (getDefinition().hasCustomDispatch()) {
            TypeMirror receiverType = getDefinition().customDispatchAccessor.getParameters().get(0).asType();
            CodeBuilder classLiteralBuilder = new CodeBuilder(builder).classLiteral(receiverType);
            CharSequence hsPeer = "hsPeer";
            resolvedDispatch = "resolvedDispatch";
            builder.lineStart().write(receiverType).space().write(hsPeer).write(" = ").invokeStatic(typeCache.referenceHandles, "resolve", "objectId", classLiteralBuilder.build()).lineEnd(";");
            builder.lineStart().write(getDefinition().serviceType).space().write(resolvedDispatch).write(" = ").//
                            invokeStatic(getDefinition().annotatedType, getDefinition().customDispatchAccessor.getSimpleName(), hsPeer).lineEnd(";");
            builder.lineStart().write(typeCache.object).space().write("receiverObject").write(" = ").//
                            invokeStatic(getDefinition().annotatedType, getDefinition().customReceiverAccessor.getSimpleName(), hsPeer).lineEnd(";");
        } else {
            resolvedDispatch = "receiverObject";
            CodeBuilder classLiteralBuilder = new CodeBuilder(builder).classLiteral(getDefinition().serviceType);
            builder.lineStart().write(getDefinition().serviceType).write(" receiverObject = ").invokeStatic(typeCache.referenceHandles, "resolve", "objectId", classLiteralBuilder.build()).lineEnd(
                            ";");
        }

        // Generate common locals
        if (hasIsolate) {
            builder.lineStart().write(typeCache.panamaNativeIsolate).space().write(isolateVar).write(" = ").invokeStatic(typeCache.panamaNativeIsolate, "get", isolateAddressVar).lineEnd(";");
        }
        if (hasLengthOutParameter) {
            builder.lineStart().write(typeCache.memorySegment).space().write(reinterpretedSegmentLocal(MARSHALLED_LENGTH_PARAMETER)).write(" = ").//
                            invoke(arraySegmentLocal(MARSHALLED_LENGTH_PARAMETER), "reinterpret", Integer.toString(Integer.BYTES)).lineEnd(";");
        }
        if (hasLengthOutParameter && marshalledDataCount > 0) {
            builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(MARSHALLED_LENGTH_PARAMETER).write(" = ").//
                            invoke(reinterpretedSegmentLocal(MARSHALLED_LENGTH_PARAMETER), "get", valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.INT)), "0").lineEnd(
                                            ";");
        }
        if (marshalledDataCount > 0) {
            builder.lineStart().write(typeCache.memorySegment).space().write(marshalledDataReinterpretedVar).write(" = ").invoke(MARSHALLED_DATA_PARAMETER, "reinterpret",
                            MARSHALLED_LENGTH_PARAMETER).lineEnd(";");
            builder.lineStart().write(typeCache.memorySegmentBinaryInput).space().write(marshalledParametersInputVar).write(" = ").invokeStatic(typeCache.memorySegmentBinaryInput, "create",
                            marshalledDataReinterpretedVar).lineEnd(";");
        }
        Map<String, CharSequence> parameterValueOverrides = rangedArrayOffsetOverrides(methodData);

        // Decode arguments.
        for (int i = nonReceiverParameterStart; i < methodParameters.size(); i++) {
            CharSequence parameterName = methodParameters.get(i).getSimpleName();
            MarshallerData marshallerData = methodData.getParameterMarshaller(i);
            TypeMirror parameterType = methodParameterTypes.get(i);
            marshallerSnippets(marshallerData).unmarshallParameter(builder, parameterType, parameterName, isolateVar, marshalledParametersInputVar);
            actualParameters[i] = parameterName;
        }
        for (int i = nonReceiverParameterStart; i < methodParameters.size(); i++) {
            CharSequence parameterName = methodParameters.get(i).getSimpleName();
            CharSequence override = parameterValueOverrides.get(parameterName.toString());
            if (override != null) {
                actualParameters[i] = override;
            }
        }

        // Invoke delegate method
        CharSequence resultSnippet = new CodeBuilder(builder).invoke(resolvedDispatch, methodData.receiverMethod != null ? methodData.receiverMethod : methodData.element.getSimpleName(),
                        actualParameters).build();
        CharSequence endPointResultVariable = null;
        if (voidReceiverMethod) {
            builder.lineStart().write(resultSnippet).lineEnd(";");
        } else {
            endPointResultVariable = "endPointResult";
            builder.lineStart().write(receiverMethodReturnType).space().write(endPointResultVariable).write(" = ").write(resultSnippet).lineEnd(";");
        }

        boolean needsAllocator = hasLengthOutParameter;
        CharSequence marshalledOutputVar = null;
        CharSequence marshalledResultVariable = null;
        if (hasBinaryMarshalledResult) {
            CharSequence panamaIsolateAccessVar = "panamaIsolateAccess";
            marshalledOutputVar = "marshalledResultOutput";
            marshalledResultVariable = "marshalledResult";
            builder.lineStart().write(typeCache.panamaIsolateAccess).space().write(panamaIsolateAccessVar).write(" = ").invoke(isolateVar, "getIsolateAccess").lineEnd(
                            ";");
            builder.lineStart().write(typeCache.memorySegmentBinaryOutput).space().write(marshalledOutputVar).lineEnd(" = null;");
            builder.lineStart().write(typeCache.memorySegment).space().write(marshalledResultVariable).write(" = ").memberSelect(typeCache.memorySegment, "NULL", false).lineEnd(";");
            builder.line("try {");
            builder.indent();
            List<MarshalledParameter> marshallers = new ArrayList<>();
            if (!voidReceiverMethod) {
                marshallers.add(new MarshalledParameter(endPointResultVariable, receiverMethodReturnType, true, methodData.getReturnTypeMarshaller()));
            }
            marshallers.addAll(marshalledOutParameters);
            generateMemorySegmentBinaryOutputInit(builder, marshalledOutputVar, panamaIsolateAccessVar, marshalledDataCount > 0 ? marshalledDataReinterpretedVar : null, marshallers);
        } else if (needsAllocator) {
            builder.lineStart().write(typeCache.retainableSegmentAllocator).space().write(allocatorVar).lineEnd(" = null;");
            builder.line("try {");
            builder.indent();
        }

        // Do result marshalling for non-void methods
        if (!voidReceiverMethod) {
            if (hasBinaryMarshalledResult) {
                marshallerSnippets(methodData.getReturnTypeMarshaller()).writeResult(builder, receiverMethodReturnType, endPointResultVariable, marshalledOutputVar);
            } else {
                marshalledResultVariable = marshallerSnippets(methodData.getReturnTypeMarshaller()).marshallResult(builder, receiverMethodReturnType, endPointResultVariable, allocatorVar,
                                marshalledOutputVar, marshalledDataCount > 0 ? marshalledDataReinterpretedVar : null);
            }
        }

        // Generate post unmarshall statements.
        for (int i = nonReceiverParameterStart; i < methodParameters.size(); i++) {
            PanamaMarshallerSnippet marshallerSnippets = marshallerSnippets(methodData.getParameterMarshaller(i));
            marshallerSnippets.marshallOutParameter(builder, methodParameterTypes.get(i), methodParameters.get(i).getSimpleName(), marshalledOutputVar, endPointResultVariable);
        }

        // Write marshalled data length out parameter
        // Catch marshaller exception and free allocated memory
        if (hasBinaryMarshalledResult) {
            CodeBuilder position = new CodeBuilder(builder).invoke(marshalledOutputVar, "getPosition");
            builder.lineStart().invoke(reinterpretedSegmentLocal(MARSHALLED_LENGTH_PARAMETER), "set",
                            valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.INT)),
                            "0",
                            position.build()).lineEnd(";");
            builder.lineStart().write(marshalledResultVariable).write(" = ").invoke(marshalledOutputVar, "getMemorySegment").lineEnd(";");
        } else if (needsAllocator) {
            // Retain result memory segment
            builder.lineStart("if (").write(allocatorVar).lineEnd(" != null) {");
            builder.indent();
            builder.lineStart().invoke(allocatorVar, "retain", marshalledResultVariable).lineEnd(";");
            builder.dedent();
            builder.line("}");
        }
        // Generate return statement
        if (!voidEndMethod) {
            builder.lineStart("return ").write(marshalledResultVariable).lineEnd(";");
        }
        // Only the completed result survives closing the allocator. On failure the result is NULL.
        if (hasBinaryMarshalledResult) {
            CharSequence retainableAllocatorVar = "retainableAllocator";
            builder.dedent();
            builder.line("} finally {");
            builder.indent();
            builder.lineStart("if (").write(marshalledOutputVar).lineEnd(" != null) {");
            builder.indent();
            builder.lineStart().write(typeCache.segmentAllocator).space().write(allocatorVar).write(" = ").invoke(marshalledOutputVar, "getAllocator").lineEnd(";");
            builder.lineStart("if (").write(allocatorVar).write(" instanceof ").write(typeCache.retainableSegmentAllocator).space().write(retainableAllocatorVar).lineEnd(") {");
            builder.indent();
            builder.lineStart().invoke(retainableAllocatorVar, "retain", marshalledResultVariable).lineEnd(";");
            builder.lineStart().invoke(retainableAllocatorVar, "close").lineEnd(";");
            builder.dedent();
            builder.line("}");
            builder.dedent();
            builder.line("}");
            builder.dedent();
            builder.line("}");
        } else if (needsAllocator) {
            builder.dedent();
            builder.line("} finally {");
            builder.indent();
            builder.lineStart("if (").write(allocatorVar).lineEnd(" != null) {");
            builder.indent();
            builder.lineStart().invoke(allocatorVar, "close").lineEnd(";");
            builder.dedent();
            builder.line("}");
            builder.dedent();
            builder.line("}");
        }

        // Handle escaping exception
        builder.dedent();
        builder.line("} catch (Throwable e) {");
        builder.indent();
        builder.lineStart().invokeStatic(typeCache.panamaIsolateAccess, "endPointException", isolateAddressVar, "e").lineEnd(";");
        if (!voidEndMethod) {
            if (types.isSameType(endMethodReturnType, typeCache.memorySegment)) {
                builder.lineStart("return ").memberSelect(typeCache.memorySegment, "NULL", false).lineEnd(";");
            } else if (endMethodReturnType.getKind() == TypeKind.BOOLEAN) {
                builder.line("return false;");
            } else {
                builder.line("return 0;");
            }
        }
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.line("}");
    }

    private void generateMemorySegmentBinaryOutputInit(CodeBuilder builder, CharSequence marshalledResultOutputVar, CharSequence panamaIsolateAccessVar,
                    CharSequence initialSegmentVar, List<MarshalledParameter> marshalledParameters) {
        CharSequence sizeEstimateVar = "marshalledResultSizeEstimate";
        generateSizeEstimate(builder, sizeEstimateVar, marshalledParameters, true, true);
        CharSequence allocator = new CodeBuilder(builder).invoke(panamaIsolateAccessVar, "foreignSegmentAllocator").build();
        builder.lineStart().write(marshalledResultOutputVar).write(" = ");
        if (initialSegmentVar != null) {
            CharSequence allocatorSupplier = new CodeBuilder(builder).invoke(panamaIsolateAccessVar, "foreignSegmentAllocatorSupplier").build();
            builder.write(sizeEstimateVar).write(" > ").write(MARSHALLED_LENGTH_PARAMETER).write(" ? ").//
                            invokeStatic(typeCache.memorySegmentBinaryOutput, "create", allocator, sizeEstimateVar).write(" : ").//
                            invokeStatic(typeCache.memorySegmentBinaryOutput, "create", allocatorSupplier, initialSegmentVar);
        } else {
            builder.invokeStatic(typeCache.memorySegmentBinaryOutput, "create", allocator, sizeEstimateVar);
        }
        builder.lineEnd(";");
    }

    private static void generateForeignSegmentAllocation(CodeBuilder builder, CharSequence allocatorVar, CharSequence resultVar, CharSequence byteSize) {
        CodeBuilder isolatedAccess = new CodeBuilder(builder).invoke(NATIVE_ISOLATE_VARIABLE, "getIsolateAccess");
        builder.lineStart().write(allocatorVar).write(" = ").invoke(isolatedAccess.build(), "foreignSegmentAllocator").lineEnd(";");
        builder.lineStart().write(resultVar).write(" = ").invoke(allocatorVar, "allocate", byteSize).lineEnd(";");
    }

    private static CharSequence pinLocal(CharSequence var) {
        return var + "Pin";
    }

    private abstract static class NativeToHotSpotPanamaMarshallerSnippet extends PanamaMarshallerSnippet {

        NativeToHotSpotPanamaMarshallerSnippet(NativeToHotSpotPanamaServiceGenerator generator, MarshallerData marshallerData) {
            super(generator, marshallerData);
        }

        static NativeToHotSpotPanamaMarshallerSnippet forData(NativeToHotSpotPanamaServiceGenerator generator, MarshallerData marshallerData) {
            return switch (marshallerData.kind) {
                case VALUE -> new DirectSnippet(generator, marshallerData);
                case REFERENCE -> new ReferenceSnippet(generator, marshallerData);
                case PEER_REFERENCE -> new PeerReferenceSnippet(generator, marshallerData);
                case CUSTOM -> new CustomSnippet(generator, marshallerData);
            };
        }

        private static final class DirectSnippet extends NativeToHotSpotPanamaMarshallerSnippet {

            DirectSnippet(NativeToHotSpotPanamaServiceGenerator generator, MarshallerData marshallerData) {
                super(generator, marshallerData);
            }

            @Override
            void marshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence arenaVar, CharSequence binaryOutputVar) {
                if (parameterType.getKind() == TypeKind.ARRAY) {
                    CharSequence pinVar = pinLocal(formalParameter);
                    CharSequence segVar = arraySegmentLocal(formalParameter);
                    CharSequence lenVar = arrayLengthLocal(formalParameter);
                    builder.lineStart().write(typeCache.memorySegment).space().write(segVar).lineEnd(";");
                    if (!hasDirectionLength(marshallerData)) {
                        builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(lenVar).lineEnd(";");
                    }
                    builder.lineStart("if (").write(formalParameter).write(" == null) ").lineEnd("{");
                    builder.indent();
                    CodeBuilder nullSegment = new CodeBuilder(builder).memberSelect(typeCache.memorySegment, "NULL", false);
                    builder.lineStart().write(pinVar).write(" = null").lineEnd(";");
                    builder.lineStart().write(segVar).write(" = ").write(nullSegment.build()).lineEnd(";");
                    if (!hasDirectionLength(marshallerData)) {
                        builder.lineStart().write(lenVar).write(" = 0").lineEnd(";");
                    }
                    builder.dedent();
                    builder.line("} else { ");
                    builder.indent();
                    generateArrayRangeChecks(builder, formalParameter);
                    builder.lineStart().write(pinVar).write(" = ").invokeStatic(typeCache.pinnedObject, "create", formalParameter).lineEnd(";");
                    CodeBuilder addr = new CodeBuilder(builder).invoke(pinVar, "addressOfArrayElement", "0");
                    addr = new CodeBuilder(builder).invoke(addr.build(), "rawValue");
                    builder.lineStart().write(segVar).write(" = ").invokeStatic(typeCache.memorySegment, "ofAddress", addr.build()).lineEnd(";");
                    if (!hasDirectionLength(marshallerData)) {
                        CodeBuilder len = new CodeBuilder(builder).memberSelect(formalParameter, "length", false);
                        builder.lineStart().write(lenVar).write(" = ").write(len.build()).lineEnd(";");
                    }
                    builder.dedent();
                    builder.line("}");
                } else if (types.isSameType(typeCache.string, parameterType)) {
                    builder.lineStart().invoke(binaryOutputVar, "writeString", formalParameter).lineEnd(";");
                }
            }

            /**
             * Returns the number of elements of the array segment passed by the isolate. The isolate
             * passes the address of the first element of the whole array, so with an explicit offset
             * and length the segment must cover {@code offset + length} elements. If the array has
             * both an in and an out range, the segment covers the larger one.
             */
            private CharSequence directArrayExtent(CodeBuilder builder, CharSequence parameterName) {
                CharSequence inExtent = marshallerData.in != null ? directionExtent(builder, parameterName, marshallerData.in) : null;
                CharSequence outExtent = marshallerData.out != null ? directionExtent(builder, parameterName, marshallerData.out) : null;
                if (inExtent == null) {
                    return outExtent != null ? outExtent : arrayLengthLocal(parameterName);
                } else if (outExtent == null || inExtent.toString().equals(outExtent.toString())) {
                    return inExtent;
                } else {
                    return new CodeBuilder(builder).invokeStatic(typeCache.math, "max", inExtent, outExtent).build();
                }
            }

            /**
             * Converts an element offset into the byte offset expected by {@code java.lang.foreign.MemorySegment#copy}.
             */
            private static CharSequence byteOffset(CodeBuilder builder, CharSequence elementOffset, TypeMirror componentType) {
                if ("0".contentEquals(elementOffset)) {
                    return elementOffset;
                }
                return new CodeBuilder(builder).write(elementOffset).write(" * ").write(sizeOfJavaType(componentType) + "L").build();
            }

            private static CharSequence directionExtent(CodeBuilder builder, CharSequence parameterName, AbstractServiceParser.DirectionData direction) {
                CharSequence length = resolveLength(direction);
                if (length == null) {
                    // The isolate passes the whole array and its length
                    return arrayLengthLocal(parameterName);
                }
                CharSequence offset = resolveOffset(direction);
                return offset == null ? length : new CodeBuilder(builder).write("(").write(offset).write(" + ").write(length).write(")").build();
            }

            @Override
            void unmarshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence isolateVar, CharSequence binaryInputVar) {
                if (parameterType.getKind() == TypeKind.ARRAY) {
                    CharSequence segmentVar = arraySegmentLocal(formalParameter);
                    CharSequence segmentWithSizeVar = reinterpretedSegmentLocal(formalParameter);
                    TypeMirror componentType = ((ArrayType) parameterType).getComponentType();
                    builder.lineStart().write(parameterType).space().write(formalParameter).lineEnd(";");
                    builder.lineStart().write(typeCache.memorySegment).space().write(segmentWithSizeVar).lineEnd(";");
                    builder.lineStart("if (").invoke(segmentVar, "address").write(" != 0L) ").lineEnd("{");
                    builder.indent();
                    CodeBuilder size = new CodeBuilder(builder).write(directArrayExtent(builder, formalParameter)).write(" * ").write(sizeOfJavaType(componentType) + "L");
                    builder.lineStart().write(segmentWithSizeVar).write(" = ").invoke(segmentVar, "reinterpret", size.build()).lineEnd(";");
                    boolean isInParameter = marshallerData.in != null || marshallerData.out == null;
                    if (isInParameter) {
                        CharSequence arrayLengthParameter = marshallerData.in != null ? marshallerData.in.lengthParameter : null;
                        CharSequence arrayOffsetParameter = marshallerData.in != null ? marshallerData.in.offsetParameter : null;

                        if (arrayLengthParameter == null) {
                            arrayLengthParameter = arrayLengthLocal(formalParameter);
                            if (arrayOffsetParameter != null) {
                                arrayLengthParameter = new CodeBuilder(builder).write(arrayLengthParameter).write(" - ").write(arrayOffsetParameter).build();
                            }
                        }
                        if (arrayOffsetParameter == null) {
                            arrayOffsetParameter = "0";
                        }
                        builder.lineStart().write(formalParameter).write(" = ").newArray(componentType, arrayLengthParameter).lineEnd(";");
                        copySegmentToArray(builder, componentType, segmentWithSizeVar, byteOffset(builder, arrayOffsetParameter, componentType),
                                        formalParameter, "0", arrayLengthParameter);
                    } else {
                        CharSequence arrayLengthParameter = marshallerData.out.lengthParameter;
                        if (arrayLengthParameter == null) {
                            arrayLengthParameter = arrayLengthLocal(formalParameter);
                            if (marshallerData.out.offsetParameter != null) {
                                arrayLengthParameter = new CodeBuilder(builder).write(arrayLengthParameter).write(" - ").write(marshallerData.out.offsetParameter).build();
                            }
                        }
                        builder.lineStart().write(formalParameter).write(" = ").newArray(componentType, arrayLengthParameter).lineEnd(";");
                    }
                    builder.dedent();
                    builder.line("} else {");
                    builder.indent();
                    builder.lineStart().write(formalParameter).write(" = null").lineEnd(";");
                    builder.lineStart().write(segmentWithSizeVar).write(" = ").memberSelect(typeCache.memorySegment, "NULL", false).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                } else if (types.isSameType(typeCache.string, parameterType)) {
                    builder.lineStart().write(parameterType).space().write(formalParameter).write(" = ").invoke(binaryInputVar, "readString").lineEnd(";");
                }
            }

            @Override
            void marshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence marshalledOutputVar, CharSequence resultVariable) {
                if (isArrayWithDirectionModifiers(type) && marshallerData.out != null) {
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    CharSequence offset = resolveOffset(marshallerData.out);
                    offset = offset != null ? offset : "0";
                    CharSequence length = updateLengthSnippet(builder, parameterName, resultVariable);
                    CharSequence segmentVar = reinterpretedSegmentLocal(parameterName);

                    builder.lineStart("if (").write(parameterName).write(" != null");
                    if (marshallerData.out.trimToResult) {
                        builder.write(" && ").write(resultVariable).write(" > 0");
                    }
                    builder.lineEnd(") {");
                    builder.indent();
                    copyArrayToSegment(builder, componentType, parameterName, "0", segmentVar, byteOffset(builder, offset, componentType), length);
                    builder.dedent();
                    builder.line("}");
                }
            }

            @Override
            void unmarshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence isolateVar, CharSequence marshalledInputVar, CharSequence resultVariable) {
                // Not needed, isolates writes directly to host array.
            }

            @Override
            CharSequence marshallResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence arenaVar, CharSequence marshalledOutputVar,
                            CharSequence marshalledDataVar) {
                if (type.getKind() == TypeKind.ARRAY) {
                    CharSequence marshalledResultVar = "marshalledResult";
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    CodeBuilder length = new CodeBuilder(builder).memberSelect(result, "length", false);
                    int cs = sizeOfJavaType(componentType);
                    CodeBuilder size;
                    // The marshalled length is an int, fail on overflow rather than pass a wrong size
                    if (cs > 1) {
                        size = new CodeBuilder(builder).invokeStatic(typeCache.math, "multiplyExact", length.build(), Integer.toString(cs));
                    } else {
                        size = new CodeBuilder(builder).write(length.build());
                    }
                    builder.lineStart().write(typeCache.memorySegment).space().write(marshalledResultVar).lineEnd(";");
                    CharSequence nullValue = new CodeBuilder(builder).memberSelect(typeCache.memorySegment, "NULL", false).build();
                    Consumer<CharSequence> writeArray = (byteSizeVar) -> {
                        CharSequence marshalledDataAddress = marshalledDataVar != null ? new CodeBuilder(builder).invoke(marshalledDataVar, "address").build() : null;
                        Runnable allocateArraySegment = () -> generateForeignSegmentAllocation(builder, arenaVar, marshalledResultVar, byteSizeVar);
                        generateArrayResultStorage(builder, marshalledResultVar, byteSizeVar, cs, marshalledDataVar, marshalledDataAddress, marshalledDataVar, allocateArraySegment);
                        copyArrayToSegment(builder, componentType, result, "0", marshalledResultVar, "0", length.build());
                    };
                    Consumer<CharSequence> writeLen = (byteLength) -> {
                        builder.lineStart().invoke(reinterpretedSegmentLocal(MARSHALLED_LENGTH_PARAMETER), "set",
                                        valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.INT)), "0", byteLength).lineEnd(";");
                    };
                    generateArrayResult(builder, result, marshalledResultVar, nullValue, size.build(), writeArray, writeLen);
                    return marshalledResultVar;
                } else {
                    return result;
                }
            }

            @Override
            CharSequence unmarshallResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar) {
                if (type.getKind() == TypeKind.ARRAY) {
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    CharSequence useResultVar;
                    if (existingMethodResultVar != null) {
                        useResultVar = existingMethodResultVar;
                    } else {
                        useResultVar = NATIVE_RESULT_VARIABLE;
                    }
                    if (existingMethodResultVar == null) {
                        builder.lineStart().write(type).space().write(useResultVar).lineEnd(";");
                    }
                    CharSequence lengthVar = generateArrayResultCheckStart(builder, types, typeCache, useResultVar);
                    CodeBuilder segment = new CodeBuilder(builder).invoke(endPointResult, "reinterpret", lengthVar);
                    builder.lineStart().write(useResultVar).write(" = ").write(arrayFromSegment(builder, componentType, segment.build())).lineEnd(";");
                    generateArrayResultCheckEnd(builder);
                    return useResultVar;
                } else {
                    if (existingMethodResultVar != null) {
                        builder.lineStart().write(existingMethodResultVar).write(" = ").write(endPointResult).lineEnd(";");
                        return existingMethodResultVar;
                    } else {
                        return endPointResult;
                    }
                }
            }

            @Override
            void writeResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence marshalledOutputVar) {
                if (type.getKind() == TypeKind.ARRAY) {
                    builder.lineStart("if (").write(result).write(" != null) ").lineEnd("{");
                    builder.indent();
                    CharSequence len = new CodeBuilder(builder).memberSelect(result, "length", false).build();
                    builder.lineStart().invoke(marshalledOutputVar, "writeInt", len).lineEnd(";");
                    builder.lineStart().invoke(marshalledOutputVar, lookupDirectSnippetWriteMethod(type), result, "0", len).lineEnd(";");
                    builder.dedent();
                    builder.line("} else {");
                    builder.indent();
                    builder.lineStart().invoke(marshalledOutputVar, "writeInt", NULL_ARRAY_LENGTH).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                } else {
                    builder.lineStart().invoke(marshalledOutputVar, lookupDirectSnippetWriteMethod(type), result).lineEnd(";");
                }
            }

            @Override
            CharSequence readResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar, CharSequence marshalledInputVar) {
                CharSequence useResultVar;
                if (existingMethodResultVar == null) {
                    useResultVar = NATIVE_RESULT_VARIABLE;
                } else {
                    useResultVar = existingMethodResultVar;
                }
                if (type.getKind() == TypeKind.ARRAY) {
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    if (existingMethodResultVar == null) {
                        builder.lineStart().write(type).space().write(useResultVar).lineEnd(";");
                    }
                    CharSequence lenVar = arrayLengthLocal(NATIVE_RESULT_VARIABLE);
                    builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(lenVar).write(" = ").invoke(marshalledInputVar, "readInt").lineEnd(";");
                    builder.lineStart("if (").write(lenVar).write(" != ").write(NULL_ARRAY_LENGTH).lineEnd(") {");
                    builder.indent();
                    builder.lineStart().write(useResultVar).write(" = ").newArray(componentType, lenVar).lineEnd(";");
                    builder.lineStart().invoke(marshalledInputVar, lookupDirectSnippetReadMethod(type), useResultVar, "0", lenVar).lineEnd(";");
                    builder.dedent();
                    builder.line("} else {");
                    builder.indent();
                    builder.lineStart().write(useResultVar).write(" = null").lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                } else {
                    if (existingMethodResultVar == null) {
                        builder.lineStart().write(type).space();
                    } else {
                        builder.lineStart();
                    }
                    builder.write(useResultVar).write(" = ").invoke(marshalledInputVar, lookupDirectSnippetReadMethod(type)).lineEnd(";");
                }
                return useResultVar;
            }
        }

        private static final class ReferenceSnippet extends NativeToHotSpotPanamaMarshallerSnippet {

            ReferenceSnippet(NativeToHotSpotPanamaServiceGenerator generator, MarshallerData marshallerData) {
                super(generator, marshallerData);
            }

            @Override
            void marshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence arenaVar, CharSequence binaryOutputVar) {
                if (parameterType.getKind() == TypeKind.ARRAY) {
                    builder.lineStart().write(typeCache.memorySegment).space().write(arraySegmentLocal(formalParameter)).lineEnd(";");
                    if (!createsArrayHandles(marshallerData)) {
                        builder.lineStart().write(types.getArrayType(types.getPrimitiveType(TypeKind.LONG))).space().write(handlesArrayLocal(formalParameter)).lineEnd(";");
                    }
                    if (getDirectionLength(marshallerData) == null) {
                        builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(arrayLengthLocal(formalParameter)).lineEnd(";");
                    }
                    boolean pureOutParameter = marshallerData.out != null && marshallerData.in == null;
                    WriteArrayPolicy readArrayPolicy = pureOutParameter ? WriteArrayPolicy.IGNORE : WriteArrayPolicy.STORE;
                    if (marshallerData.sameDirection) {
                        marshallReferenceArrayInNative(builder, parameterType, readArrayPolicy, formalParameter);
                    } else {
                        marshallProxyArrayForIsolateInNative(builder, parameterType, readArrayPolicy, formalParameter);
                    }
                } else {
                    CharSequence snippet;
                    if (marshallerData.sameDirection) {
                        snippet = marshallNativeToHotSpotProxyInNative(builder, formalParameter);
                    } else {
                        snippet = marshallHotSpotToNativeProxyInNative(builder, formalParameter);
                    }
                    builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(handleLocal(formalParameter)).write(" = ").write(snippet).lineEnd(";");
                }
            }

            @Override
            void unmarshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence isolateVar, CharSequence binaryInputVar) {
                if (parameterType.getKind() == TypeKind.ARRAY) {
                    builder.lineStart().write(parameterType).space().write(formalParameter).lineEnd(";");
                    boolean pureOutParameter = marshallerData.out != null && marshallerData.in == null;
                    WriteArrayPolicy readArrayPolicy = pureOutParameter ? WriteArrayPolicy.IGNORE : WriteArrayPolicy.STORE;
                    if (marshallerData.sameDirection) {
                        unmarshallReferenceArrayInHotSpot(builder, parameterType, readArrayPolicy, formalParameter);
                    } else {
                        unmarshallProxyArrayForIsolateInHotSpot(builder, parameterType, readArrayPolicy, isolateVar, formalParameter);
                    }
                } else {
                    CharSequence object;
                    if (marshallerData.sameDirection) {
                        object = resolveReference(builder, parameterType, handleLocal(formalParameter));
                    } else {
                        object = createProxyForIsolate(builder, isolateVar, handleLocal(formalParameter));
                    }
                    builder.lineStart().write(parameterType).space().write(formalParameter).write(" = ").write(object).lineEnd(";");
                }
            }

            @Override
            void marshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence marshalledOutputVar, CharSequence resultVariable) {
                if (isArrayWithDirectionModifiers(type) && marshallerData.out != null) {
                    boolean trimToResult = marshallerData.out.trimToResult;
                    CharSequence arrayLengthParameter = marshallerData.out.lengthParameter;
                    CharSequence arrayLengthSnippet;
                    if (trimToResult) {
                        arrayLengthSnippet = resultVariable;
                    } else if (arrayLengthParameter != null) {
                        arrayLengthSnippet = arrayLengthParameter;
                    } else {
                        arrayLengthSnippet = arrayLengthLocal(parameterName);
                    }
                    CharSequence segmentVar = reinterpretedSegmentLocal(parameterName);
                    builder.lineStart("if (").write(parameterName).write(" != null");
                    if (marshallerData.out.trimToResult) {
                        builder.write(" && ").write(resultVariable).write(" > 0");
                    }
                    builder.lineEnd(") {");
                    builder.indent();
                    CharSequence indexVariable = parameterName + "Index";
                    builder.lineStart().forLoop(List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(indexVariable).write(" = 0").build()),
                                    new CodeBuilder(builder).write(indexVariable).write(" < ").write(arrayLengthSnippet).build(),
                                    List.of(new CodeBuilder(builder).write(indexVariable).write("++").build())).lineEnd(" {");
                    builder.indent();
                    CharSequence element = new CodeBuilder(builder).arrayElement(parameterName, indexVariable).build();
                    builder.lineStart().invoke(segmentVar, "setAtIndex",
                                    valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.LONG)),
                                    indexVariable, marshallProxyInHotSpot(builder, element)).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                    builder.dedent();
                    builder.line("}");
                }
            }

            @Override
            void unmarshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence isolateVar, CharSequence marshalledInputVar, CharSequence resultVariable) {
                if (isArrayWithDirectionModifiers(type) && marshallerData.out != null) {
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    CharSequence offset = resolveOffset(marshallerData.out);
                    CharSequence length = updateLengthSnippet(builder, parameterName, resultVariable);
                    // The host updated the pinned handles array in place
                    CharSequence handlesVar = handlesArrayLocal(parameterName);
                    builder.lineStart("if (").write(parameterName).write(" != null) ").lineEnd("{");
                    builder.indent();
                    CharSequence indexVariable = parameterName + "Index";
                    builder.lineStart().forLoop(List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(indexVariable).write(" = 0").build()),
                                    new CodeBuilder(builder).write(indexVariable).write(" < ").write(length).build(),
                                    List.of(new CodeBuilder(builder).write(indexVariable).write("++").build())).lineEnd(" {");
                    builder.indent();
                    CodeBuilder targetIndex;
                    if (offset != null) {
                        targetIndex = new CodeBuilder(builder).write(offset).write(" + ").write(indexVariable);
                    } else {
                        targetIndex = new CodeBuilder(builder).write(indexVariable);
                    }
                    CharSequence handleVar = handleLocal(parameterName);
                    builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(handleVar).write(" = ").arrayElement(handlesVar, indexVariable).lineEnd(";");
                    CharSequence element = unmarshallProxyInNative(builder, componentType, handleVar, isolateVar);
                    builder.lineStart().arrayElement(parameterName, targetIndex.build()).write(" = ").write(element).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                    builder.dedent();
                    builder.line("}");
                }
            }

            @Override
            CharSequence marshallResult(CodeBuilder builder, TypeMirror resultType, CharSequence invocationSnippet, CharSequence arenaVar,
                            CharSequence marshalledOutputVar, CharSequence marshalledDataVar) {
                CharSequence marshalledResult = "marshalledResult";
                if (resultType.getKind() == TypeKind.ARRAY) {
                    CharSequence length = new CodeBuilder(builder).memberSelect(invocationSnippet, "length", false).build();
                    builder.lineStart().write(typeCache.memorySegment).space().write(marshalledResult).lineEnd(";");
                    // The marshalled length is an int, fail on overflow rather than pass a wrong size
                    CodeBuilder size = new CodeBuilder(builder).invokeStatic(typeCache.math, "multiplyExact", length, new CodeBuilder(builder).memberSelect(typeCache.boxedLong, "BYTES",
                                    false).build());
                    CharSequence nullValue = new CodeBuilder(builder).memberSelect(typeCache.memorySegment, "NULL", false).build();
                    Consumer<CharSequence> writeReferences = (byteSizeVar) -> {
                        CharSequence marshalledDataAddress = marshalledDataVar != null ? new CodeBuilder(builder).invoke(marshalledDataVar, "address").build() : null;
                        Runnable allocateArraySegment = () -> generateForeignSegmentAllocation(builder, arenaVar, marshalledResult, byteSizeVar);
                        generateArrayResultStorage(builder, marshalledResult, byteSizeVar, Long.BYTES, marshalledDataVar, marshalledDataAddress, marshalledDataVar, allocateArraySegment);
                        CharSequence indexVariable = marshalledResult + "Index";
                        builder.lineStart().forLoop(List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(indexVariable).write(" = 0").build()),
                                        new CodeBuilder(builder).write(indexVariable).write(" < ").write(length).build(),
                                        List.of(new CodeBuilder(builder).write(indexVariable).write("++").build())).lineEnd(" {");
                        builder.indent();
                        CharSequence arrayElement = new CodeBuilder(builder).arrayElement(invocationSnippet, indexVariable).build();
                        CharSequence value = marshallProxyInHotSpot(builder, arrayElement);
                        builder.lineStart().invoke(marshalledResult, "setAtIndex",
                                        valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.LONG)), indexVariable, value).lineEnd(";");
                        builder.dedent();
                        builder.line("}");
                    };
                    Consumer<CharSequence> writeLen = (byteLength) -> {
                        builder.lineStart().invoke(reinterpretedSegmentLocal(MARSHALLED_LENGTH_PARAMETER), "set",
                                        valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.INT)), "0", byteLength).lineEnd(";");
                    };
                    generateArrayResult(builder, invocationSnippet, marshalledResult, nullValue, size.build(), writeReferences, writeLen);
                    return marshalledResult;
                } else {
                    CharSequence snippet;
                    if (marshallerData.sameDirection) {
                        snippet = marshallHotSpotToNativeProxyInHotSpot(builder, invocationSnippet);
                    } else {
                        snippet = marshallNativeToHotSpotProxyInHotSpot(builder, invocationSnippet);
                    }
                    builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(marshalledResult).write(" = ").write(snippet).lineEnd(";");
                    return marshalledResult;
                }
            }

            @Override
            CharSequence unmarshallResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar) {
                CharSequence useResultVar;
                if (existingMethodResultVar == null) {
                    useResultVar = NATIVE_RESULT_VARIABLE;
                } else {
                    useResultVar = existingMethodResultVar;
                }
                if (type.getKind() == TypeKind.ARRAY) {
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    if (existingMethodResultVar == null) {
                        builder.lineStart().write(type).space().write(useResultVar).lineEnd(";");
                    }
                    CharSequence lenVar = generateArrayResultCheckStart(builder, types, typeCache, useResultVar);
                    CharSequence limitVar = arrayLengthLocal(NATIVE_RESULT_VARIABLE);
                    CharSequence segmentVar = arraySegmentLocal(NATIVE_RESULT_VARIABLE);
                    builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(limitVar).write(" = ").write(lenVar).write(" / ").memberSelect(typeCache.boxedLong, "BYTES",
                                    false).lineEnd(";");
                    builder.lineStart().write(typeCache.memorySegment).space().write(segmentVar).write(" = ").invoke(endPointResult, "reinterpret", lenVar).lineEnd(";");
                    builder.lineStart().write(useResultVar).write(" = ").newArray(componentType, limitVar).lineEnd(";");
                    CharSequence indexVariable = "marshalledResultIndex";
                    builder.lineStart().forLoop(List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(indexVariable).write(" = 0").build()),
                                    new CodeBuilder(builder).write(indexVariable).write(" < ").write(limitVar).build(),
                                    List.of(new CodeBuilder(builder).write(indexVariable).write("++").build())).lineEnd(" {");
                    builder.indent();
                    CodeBuilder handle = new CodeBuilder(builder).invoke(segmentVar, "getAtIndex", valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.LONG)),
                                    indexVariable);
                    CharSequence proxy = unmarshallProxyInNative(builder, componentType, handle.build(), isolateVar);
                    builder.lineStart().arrayElement(useResultVar, indexVariable).write(" = ").write(proxy).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                    generateArrayResultCheckEnd(builder);
                } else {
                    if (existingMethodResultVar == null) {
                        builder.lineStart().write(type).space();
                    } else {
                        builder.lineStart();
                    }
                    builder.write(useResultVar).write(" = ").write(unmarshallProxyInNative(builder, type, endPointResult, isolateVar)).lineEnd(";");
                }
                return useResultVar;
            }

            @Override
            void writeResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence marshalledOutputVar) {
                if (type.getKind() == TypeKind.ARRAY) {
                    builder.lineStart("if (").write(result).write(" != null) ").lineEnd("{");
                    builder.indent();
                    CharSequence len = new CodeBuilder(builder).memberSelect(result, "length", false).build();
                    builder.lineStart().invoke(marshalledOutputVar, "writeInt", len).lineEnd(";");
                    CharSequence indexVariable = "marshalledResultIndex";
                    builder.lineStart().forLoop(List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(indexVariable).write(" = 0").build()),
                                    new CodeBuilder(builder).write(indexVariable).write(" < ").write(len).build(),
                                    List.of(new CodeBuilder(builder).write(indexVariable).write("++").build())).lineEnd(" {");
                    builder.indent();
                    CharSequence arrayElement = new CodeBuilder(builder).arrayElement(result, indexVariable).build();
                    CharSequence value = marshallProxyInHotSpot(builder, arrayElement);
                    builder.lineStart().invoke(marshalledOutputVar, "writeLong", value).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                    builder.dedent();
                    builder.line("} else {");
                    builder.indent();
                    builder.lineStart().invoke(marshalledOutputVar, "writeInt", NULL_ARRAY_LENGTH).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                } else {
                    builder.lineStart().invoke(marshalledOutputVar, "writeLong", marshallProxyInHotSpot(builder, result)).lineEnd(";");
                }
            }

            @Override
            CharSequence readResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar, CharSequence marshalledInputVar) {
                CharSequence useResultVar;
                if (existingMethodResultVar == null) {
                    useResultVar = NATIVE_RESULT_VARIABLE;
                } else {
                    useResultVar = existingMethodResultVar;
                }
                if (type.getKind() == TypeKind.ARRAY) {
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    if (existingMethodResultVar == null) {
                        builder.lineStart().write(type).space().write(useResultVar).lineEnd(";");
                    }
                    CharSequence lenVar = arrayLengthLocal(NATIVE_RESULT_VARIABLE);
                    builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(lenVar).write(" = ").invoke(isolateVar, "readInt").lineEnd(";");
                    builder.lineStart("if (").write(lenVar).write(" != ").write(NULL_ARRAY_LENGTH).lineEnd(") {");
                    builder.indent();
                    builder.lineStart().write(useResultVar).write(" = ").newArray(componentType, lenVar).lineEnd(";");
                    CharSequence indexVariable = "marshalledResultIndex";
                    builder.lineStart().forLoop(List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(indexVariable).write(" = 0").build()),
                                    new CodeBuilder(builder).write(indexVariable).write(" < ").write(lenVar).build(),
                                    List.of(new CodeBuilder(builder).write(indexVariable).write("++").build())).lineEnd(" {");
                    builder.indent();
                    CodeBuilder handle = new CodeBuilder(builder).invoke(marshalledInputVar, "readLong");
                    CharSequence proxy = unmarshallProxyInNative(builder, type, handle.build(), isolateVar);
                    builder.lineStart().arrayElement(useResultVar, indexVariable).write(" = ").write(proxy).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                    builder.dedent();
                    builder.dedent();
                    builder.line("} else {");
                    builder.indent();
                    builder.lineStart().write(useResultVar).write(" = null").lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                } else {
                    if (existingMethodResultVar == null) {
                        builder.lineStart().write(type).space();
                    } else {
                        builder.lineStart();
                    }
                    CodeBuilder handle = new CodeBuilder(builder).invoke(marshalledInputVar, "readLong");
                    builder.write(useResultVar).write(" = ").write(unmarshallProxyInNative(builder, type, handle.build(), isolateVar)).lineEnd(";");
                }
                return useResultVar;
            }

            private void marshallReferenceArrayInNative(CodeBuilder builder, TypeMirror type, WriteArrayPolicy writeArrayPolicy, CharSequence parameter) {
                writeReferenceArrayInNative(builder, type, writeArrayPolicy, parameter, (e) -> marshallNativeToHotSpotProxyInNative(builder, e));
            }

            private void marshallProxyArrayForIsolateInNative(CodeBuilder builder, TypeMirror type, WriteArrayPolicy writeArrayPolicy, CharSequence parameter) {
                writeReferenceArrayInNative(builder, type, writeArrayPolicy, parameter, (e) -> marshallHotSpotToNativeProxyInNative(builder, e));
            }

            private void writeReferenceArrayInNative(CodeBuilder builder, TypeMirror type, WriteArrayPolicy writeArrayPolicy, CharSequence parameter,
                            Function<CharSequence, CharSequence> createHandle) {
                assert writeArrayPolicy == WriteArrayPolicy.STORE || writeArrayPolicy == WriteArrayPolicy.IGNORE;
                CharSequence arrayLengthParameter = getDirectionLength(marshallerData);
                CharSequence arrayOffsetVar = marshallerData.in != null ? marshallerData.in.offsetParameter : null;
                CharSequence pinVar = pinLocal(parameter);
                CharSequence segmentVar = arraySegmentLocal(parameter);
                builder.lineStart("if (").write(parameter).write(" != null) ").lineEnd("{");
                builder.indent();
                generateArrayRangeChecks(builder, parameter);
                CharSequence lenSnippet;
                if (arrayLengthParameter == null) {
                    CodeBuilder len = new CodeBuilder(builder).memberSelect(parameter, "length", false);
                    if (arrayOffsetVar != null) {
                        len.write(" - ").write(arrayOffsetVar);
                    }
                    lenSnippet = arrayLengthLocal(parameter);
                    builder.lineStart().write(lenSnippet).write(" = ").write(len.build()).lineEnd(";");
                } else {
                    lenSnippet = arrayLengthParameter;
                }
                CharSequence handlesVar = handlesArrayLocal(parameter);
                builder.lineStart().write(handlesVar).write(" = ").newArray(types.getPrimitiveType(TypeKind.LONG), lenSnippet).lineEnd(";");
                if (writeArrayPolicy == WriteArrayPolicy.STORE) {
                    CharSequence arrayIndexVariable = parameter + "Index";
                    builder.lineStart().forLoop(
                                    List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(arrayIndexVariable).write(" = 0").build()),
                                    new CodeBuilder(builder).write(arrayIndexVariable).write(" < ").write(lenSnippet).build(),
                                    List.of(new CodeBuilder(builder).write(arrayIndexVariable).write("++").build())).lineEnd(" {");
                    builder.indent();
                    CharSequence elementVariable = parameter + "Element";
                    CodeBuilder sourcePos = new CodeBuilder(builder).write(arrayIndexVariable);
                    if (arrayOffsetVar != null) {
                        sourcePos.write(" + ").write(arrayOffsetVar);
                    }
                    builder.lineStart().write(((ArrayType) type).getComponentType()).space().write(elementVariable).write(" = ").arrayElement(parameter, sourcePos.build()).lineEnd(";");
                    CodeBuilder handle = new CodeBuilder(builder).write(createHandle.apply(elementVariable));
                    builder.lineStart().arrayElement(handlesVar, arrayIndexVariable).write(" = ").write(handle.build()).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                }
                builder.lineStart().write(pinVar).write(" = ").invokeStatic(typeCache.pinnedObject, "create", handlesVar).lineEnd(";");
                CodeBuilder addr = new CodeBuilder(builder).invoke(pinVar, "addressOfArrayElement", "0");
                addr = new CodeBuilder(builder).invoke(addr.build(), "rawValue");
                builder.lineStart().write(segmentVar).write(" = ").invokeStatic(typeCache.memorySegment, "ofAddress", addr.build()).lineEnd(";");
                builder.dedent();
                builder.line("} else {");
                builder.indent();
                CodeBuilder nullSegment = new CodeBuilder(builder).memberSelect(typeCache.memorySegment, "NULL", false);
                builder.lineStart().write(pinVar).write(" = null").lineEnd(";");
                builder.lineStart().write(segmentVar).write(" = ").write(nullSegment.build()).lineEnd(";");
                builder.lineStart().write(handlesVar).write(" = null").lineEnd(";");
                if (arrayLengthParameter == null) {
                    builder.lineStart().write(lenSnippet).write(" = 0").lineEnd(";");
                }
                builder.dedent();
                builder.line("}");
            }

            private CharSequence unmarshallProxyInNative(CodeBuilder builder, TypeMirror returnType, CharSequence result, CharSequence isolateVar) {
                if (marshallerData.sameDirection) {
                    return createProxyForIsolate(builder, isolateVar, result);
                } else {
                    return resolveReference(builder, returnType, result);
                }
            }

            private void unmarshallReferenceArrayInHotSpot(CodeBuilder builder, TypeMirror type, WriteArrayPolicy writeArrayPolicy, CharSequence parameter) {
                TypeMirror componentType = ((ArrayType) type).getComponentType();
                readReferenceArrayInHotSpot(builder, type, writeArrayPolicy, parameter, (e) -> resolveReference(builder, componentType, e));
            }

            private void unmarshallProxyArrayForIsolateInHotSpot(CodeBuilder builder, TypeMirror type, WriteArrayPolicy writeArrayPolicy, CharSequence isolateVar, CharSequence parameter) {
                readReferenceArrayInHotSpot(builder, type, writeArrayPolicy, parameter, (e) -> createProxyForIsolate(builder, isolateVar, e));
            }

            private void readReferenceArrayInHotSpot(CodeBuilder builder, TypeMirror type, WriteArrayPolicy writeArrayPolicy, CharSequence parameter,
                            Function<CharSequence, CharSequence> createProxy) {
                assert writeArrayPolicy == WriteArrayPolicy.STORE || writeArrayPolicy == WriteArrayPolicy.IGNORE;
                TypeMirror componentType = ((ArrayType) type).getComponentType();
                CharSequence paramLenVar;
                CharSequence arrayLengthParameter = getDirectionLength(marshallerData);
                if (arrayLengthParameter != null) {
                    paramLenVar = arrayLengthParameter;
                } else {
                    paramLenVar = arrayLengthLocal(parameter);
                }
                CharSequence segmentVar = arraySegmentLocal(parameter);
                CharSequence segmentWithSizeVar = reinterpretedSegmentLocal(parameter);
                builder.lineStart().write(typeCache.memorySegment).space().write(segmentWithSizeVar).lineEnd(";");
                builder.lineStart("if (").invoke(segmentVar, "address").write(" != 0L) ").lineEnd("{");
                builder.indent();
                // The isolate passes an array of exactly paramLenVar handles
                CodeBuilder size = new CodeBuilder(builder).write(paramLenVar).write(" * ").write(Long.BYTES + "L");
                builder.lineStart().write(segmentWithSizeVar).write(" = ").invoke(segmentVar, "reinterpret", size.build()).lineEnd(";");
                builder.lineStart(parameter).write(" = ").newArray(componentType, paramLenVar).lineEnd(";");
                if (writeArrayPolicy == WriteArrayPolicy.STORE) {
                    CharSequence arrayIndexVariable = parameter + "Index";
                    builder.lineStart().forLoop(
                                    List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(arrayIndexVariable).write(" = 0").build()),
                                    new CodeBuilder(builder).write(arrayIndexVariable).write(" < ").write(paramLenVar).build(),
                                    List.of(new CodeBuilder(builder).write(arrayIndexVariable).write("++").build())).lineEnd(" {");
                    builder.indent();
                    CharSequence handleVariable = parameter + "Element";
                    builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(handleVariable).write(" = ").invoke(segmentWithSizeVar, "getAtIndex",
                                    valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.LONG)), arrayIndexVariable).lineEnd(";");
                    builder.lineStart().arrayElement(parameter, arrayIndexVariable).write(" = ").write(createProxy.apply(handleVariable)).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                }
                builder.dedent();
                builder.line("} else {");
                builder.indent();
                builder.lineStart().write(parameter).write(" = ").write("null").lineEnd(";");
                builder.lineStart().write(segmentWithSizeVar).write(" = ").memberSelect(typeCache.memorySegment, "NULL", false).lineEnd(";");
                builder.dedent();
                builder.line("}");
            }

            private CharSequence marshallProxyInHotSpot(CodeBuilder builder, CharSequence result) {
                if (marshallerData.sameDirection) {
                    return marshallHotSpotToNativeProxyInHotSpot(builder, result);
                } else {
                    return marshallNativeToHotSpotProxyInHotSpot(builder, result);
                }
            }
        }

        private static final class PeerReferenceSnippet extends NativeToHotSpotPanamaMarshallerSnippet {

            PeerReferenceSnippet(NativeToHotSpotPanamaServiceGenerator generator, MarshallerData marshallerData) {
                super(generator, marshallerData);
            }

            @Override
            Set<CharSequence> getEndPointSuppressedWarnings(CodeBuilder builder, TypeMirror type) {
                if (Utilities.isParameterizedType(type)) {
                    return Collections.singleton("unchecked");
                } else {
                    return Collections.emptySet();
                }
            }

            @Override
            void marshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence arenaVar, CharSequence binaryOutputVar) {
                CharSequence handle = marshallPeerInNative(builder, formalParameter);
                builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(handleLocal(formalParameter)).write(" = ").write(handle).lineEnd(";");
            }

            @Override
            void unmarshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence isolateVar, CharSequence binaryInputVar) {
                CharSequence proxy = unmarshallPeerInHotSpot(builder, parameterType, formalParameter, isolateVar);
                builder.lineStart().write(parameterType).space().write(formalParameter).write(" = ").write(proxy).lineEnd(";");
            }

            @Override
            void marshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence marshalledOutputVar, CharSequence resultVariable) {
            }

            @Override
            void unmarshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence isolateVar, CharSequence marshalledInputVar, CharSequence resultVariable) {
            }

            @Override
            CharSequence marshallResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence arenaVar, CharSequence marshalledOutputVar,
                            CharSequence marshalledDataVar) {
                CharSequence marshalledResult = "marshalledResult";
                CharSequence snippet = marshallPeerInHotSpot(builder, result);
                builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(marshalledResult).write(" = ").write(snippet).lineEnd(";");
                return marshalledResult;
            }

            @Override
            CharSequence unmarshallResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar) {
                CharSequence useResultVar;
                if (existingMethodResultVar == null) {
                    builder.lineStart().write(type).space();
                    useResultVar = NATIVE_RESULT_VARIABLE;
                } else {
                    builder.lineStart();
                    useResultVar = existingMethodResultVar;
                }
                CharSequence proxy = unmarshallPeerInNative(builder, type, endPointResult, isolateVar);
                builder.write(useResultVar).write(" = ").write(proxy).lineEnd(";");
                return useResultVar;
            }

            @Override
            void writeResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence marshalledOutputVar) {
                builder.lineStart().invoke(marshalledOutputVar, "writeLong", marshallPeerInHotSpot(builder, result));
            }

            @Override
            CharSequence readResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar, CharSequence marshalledInputVar) {
                CharSequence useResultVar;
                if (existingMethodResultVar == null) {
                    builder.lineStart().write(type).space();
                    useResultVar = NATIVE_RESULT_VARIABLE;
                } else {
                    builder.lineStart();
                    useResultVar = existingMethodResultVar;
                }
                CodeBuilder handle = new CodeBuilder(builder).invoke(marshalledInputVar, "readLong");
                CharSequence proxy = unmarshallPeerInNative(builder, type, handle.build(), isolateVar);
                builder.write(useResultVar).write(" = ").write(proxy).lineEnd(";");
                return useResultVar;
            }

            private CharSequence marshallPeerInHotSpot(CodeBuilder builder, CharSequence result) {
                if (marshallerData.sameDirection) {
                    return new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "create", result).build();
                } else {
                    CharSequence value = new CodeBuilder(builder).cast(typeCache.panamaNativePeer, result, true).build();
                    return new CodeBuilder(builder).invoke(value, "getHandle").build();
                }
            }

            private CharSequence marshallPeerInNative(CodeBuilder builder, CharSequence result) {
                if (marshallerData.sameDirection) {
                    CharSequence value = new CodeBuilder(builder).cast(typeCache.panamaHSPeer, result, true).build();
                    return new CodeBuilder(builder).invoke(value, "getHandle").build();
                } else {
                    return new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "create", result).build();

                }
            }

            private CharSequence unmarshallPeerInHotSpot(CodeBuilder builder, TypeMirror returnType, CharSequence parameter, CharSequence isolateVar) {
                if (marshallerData.sameDirection) {
                    CharSequence typeLiteral = new CodeBuilder(builder).classLiteral(returnType).build();
                    return new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "resolve", handleLocal(parameter), typeLiteral).build();
                } else {
                    return new CodeBuilder(builder).invokeStatic(typeCache.peer, "create", isolateVar, handleLocal(parameter)).build();
                }
            }

            private CharSequence unmarshallPeerInNative(CodeBuilder builder, TypeMirror paramterType, CharSequence result, CharSequence isolateVar) {
                if (marshallerData.sameDirection) {
                    return new CodeBuilder(builder).invokeStatic(typeCache.peer, "create", isolateVar, result).build();
                } else {
                    CharSequence typeLiteral = new CodeBuilder(builder).classLiteral(paramterType).build();
                    return new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "resolve", result, typeLiteral).build();
                }
            }
        }

        private static final class CustomSnippet extends NativeToHotSpotPanamaMarshallerSnippet {

            CustomSnippet(NativeToHotSpotPanamaServiceGenerator generator, MarshallerData marshallerData) {
                super(generator, marshallerData);
            }

            @Override
            Set<CharSequence> getEndPointSuppressedWarnings(CodeBuilder builder, TypeMirror type) {
                if (Utilities.isParameterizedType(type)) {
                    return Collections.singleton("unchecked");
                } else {
                    return Collections.emptySet();
                }
            }

            @Override
            void marshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence arenaVar, CharSequence binaryOutputVar) {
                writeCustomObjectParameter(builder, parameterType, formalParameter, binaryOutputVar);
            }

            @Override
            void unmarshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence isolateVar, CharSequence binaryInputVar) {
                readCustomObject(builder, parameterType, formalParameter, isolateVar, binaryInputVar, true);
            }

            @Override
            void marshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence marshalledOutputVar, CharSequence resultVariable) {
                if (marshallerData.out != null) {
                    writeCustomObjectUpdate(builder, type, parameterName, marshalledOutputVar, resultVariable);
                }
            }

            @Override
            void unmarshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence isolateVar, CharSequence marshalledInputVar, CharSequence resultVariable) {
                if (marshallerData.out != null) {
                    CharSequence offset = resolveOffset(marshallerData.out);
                    CharSequence length = updateLengthSnippet(builder, parameterName, resultVariable);
                    readCustomObjectUpdate(builder, type, parameterName, isolateVar, marshalledInputVar, offset, length, false);
                }
            }

            @Override
            CharSequence marshallResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence arenaVar, CharSequence marshalledOutputVar,
                            CharSequence marshalledDataVar) {
                throw new UnsupportedOperationException("Not supported for CustomSnippet");
            }

            @Override
            CharSequence unmarshallResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar) {
                throw new UnsupportedOperationException("Not supported for CustomSnippet");
            }

            @Override
            void writeResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence marshalledOutputVar) {
                writeCustomObject(builder, type, result, marshalledOutputVar);
            }

            @Override
            CharSequence readResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar, CharSequence marshalledInputVar) {
                CharSequence useResultVar = existingMethodResultVar != null ? existingMethodResultVar : NATIVE_RESULT_VARIABLE;
                readCustomObject(builder, type, useResultVar, isolateVar, marshalledInputVar, existingMethodResultVar == null);
                return useResultVar;
            }
        }
    }
}
