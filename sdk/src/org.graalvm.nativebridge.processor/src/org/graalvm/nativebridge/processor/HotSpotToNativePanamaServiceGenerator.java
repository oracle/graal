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
import org.graalvm.nativebridge.processor.AbstractServiceParser.CacheData;
import org.graalvm.nativebridge.processor.AbstractServiceParser.MethodData;
import org.graalvm.nativebridge.processor.CodeBuilder.Parameter;
import org.graalvm.nativebridge.processor.HotSpotToNativeJNIServiceParser.HotSpotToNativeServiceDefinitionData;

import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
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

final class HotSpotToNativePanamaServiceGenerator extends AbstractPanamaServiceGenerator {

    static final String START_POINT = "HSToNativePanamaStartPoint";
    static final String END_POINT = "HSToNativePanamaEndPoint";
    private static final String ISOLATE_THREAD_PARAMETER = "isolateThread";
    private static final String ISOLATED_ACCESS_FIELD = "isolatedAccess";
    private static final String HOTSPOT_RESULT_VARIABLE = "hsResult";

    private boolean hasOtherHotSpotToNative;

    HotSpotToNativePanamaServiceGenerator(AbstractServiceParser parser, PanamaTypeCache typeCache,
                    HotSpotToNativeServiceDefinitionData definitionData) {
        this(parser, typeCache, definitionData, START_POINT, END_POINT);
    }

    HotSpotToNativePanamaServiceGenerator(AbstractServiceParser parser, PanamaTypeCache typeCache,
                    HotSpotToNativeServiceDefinitionData definitionData,
                    String startPointName, String endPointName) {
        super(parser, typeCache, definitionData, resolveFactoryMethod(definitionData, parser.types, FACTORY_METHOD_NAME, startPointName, endPointName));
        this.hasOtherHotSpotToNative = false;
    }

    @Override
    HotSpotToNativeServiceDefinitionData getDefinition() {
        return (HotSpotToNativeServiceDefinitionData) super.getDefinition();
    }

    @Override
    void configureMultipleDefinitions(List<AbstractBridgeParser.DefinitionData> otherDefinitions) {
        hasOtherHotSpotToNative = otherDefinitions.stream().anyMatch((d) -> d.as(HotSpotToNativeServiceDefinitionData.class) != null);
    }

    @Override
    void generateAPI(CodeBuilder builder, CharSequence targetClassSimpleName) {
        /*
         * For classes with custom dispatch, the factory method is shared with all other isolate
         * based implementations and generated in `NativeBridgeProcessor`. For classes generated
         * with both HotSpotToNative and NativeToNative, the factory methods are created by
         * NativeToNativeBridgeGenerator.
         */
        if (!getDefinition().hasCustomDispatch() && !hasOtherHotSpotToNative) {
            builder.lineEnd("");
            generateStartPointFactory(builder, factoryMethod);
        }
    }

    @Override
    void generateImpl(CodeBuilder builder, CharSequence targetClassSimpleName) {
        List<GeneratedMethodInfo> methodInfos = computeGeneratedMethodInfos(builder);
        builder.lineEnd("");
        generateStartPoint(builder, targetClassSimpleName, methodInfos);
        builder.lineEnd("");
        generateEndPoint(builder, targetClassSimpleName, methodInfos);
    }

    @Override
    boolean supportsCommonFactory() {
        return !hasOtherHotSpotToNative;
    }

    @Override
    HotSpotToNativePanamaMarshallerSnippet marshallerSnippets(AbstractBridgeParser.MarshallerData marshallerData) {
        return HotSpotToNativePanamaMarshallerSnippet.forData(this, marshallerData);
    }

    @Override
    void generateCommonCustomDispatchFactoryReturn(CodeBuilder builder) {
        builder.lineStart("return ").newInstance(factoryMethod.startPointSimpleName, parameterNames(factoryMethod.constructorParameters)).lineEnd(";");
    }

    @Override
    List<Parameter> endPointImplicitParameters(CodeBuilder builder) {
        CodeBuilder isolateAnnotationBuilder = new CodeBuilder(builder);
        isolateAnnotationBuilder.annotation(typeCache.isolateThreadContext, null);
        return List.of(CodeBuilder.newParameter(types.getPrimitiveType(TypeKind.LONG), ISOLATE_THREAD_PARAMETER, isolateAnnotationBuilder.build()),
                        CodeBuilder.newParameter(types.getPrimitiveType(TypeKind.LONG), OBJECT_ID_PARAMETER));
    }

    @Override
    TypeMirror endPointBufferType() {
        return typeCache.cCharPointer;
    }

    @Override
    TypeMirror endPointOutLengthType() {
        return typeCache.cIntPointer;
    }

    @Override
    CharSequence endPointArrayLocal(CharSequence parameterName) {
        return arrayAddressLocal(parameterName);
    }

    private void generateStartPoint(CodeBuilder builder, CharSequence targetClassSimpleName, List<GeneratedMethodInfo> methodInfos) {
        CacheSnippet cacheSnippets = cacheSnippets();
        builder.lineStart().annotation(typeCache.suppressWarnings, "restricted").lineEnd("");
        builder.classStart(EnumSet.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL), factoryMethod.startPointSimpleName,
                        getDefinition().annotatedType, Collections.emptyList());
        builder.indent();
        builder.lineEnd("");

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

        generateForeignMethods(builder, targetClassSimpleName);

        if (!getDefinition().hasCustomDispatch()) {
            generatePeerField(builder, getDefinition().peerType, PEER_FIELD);
            builder.lineStart().writeModifiers(Set.of(Modifier.PRIVATE, Modifier.FINAL)).space().write(FOREIGN_METHODS).space().write(FOREIGN_METHODS_FIELD).lineEnd(";");
            builder.lineStart().annotation(typeCache.suppressWarnings, "unused").space().writeModifiers(Set.of(Modifier.PRIVATE, Modifier.FINAL)).space().write(
                            typeCache.panamaIsolateAccess).space().write(ISOLATED_ACCESS_FIELD).lineEnd(";");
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
            generateForeignMethodsInit(builder, PEER_FIELD, "nativeIsolate", true, false);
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
        builder.classEnd();
    }

    private void generateForeignMethods(CodeBuilder builder, CharSequence targetClassSimpleName) {
        builder.classStart(Set.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL), FOREIGN_METHODS, null, List.of());
        builder.indent();
        builder.emptyLine();
        builder.lineStart().writeModifiers(EnumSet.of(Modifier.FINAL)).space().write(typeCache.panamaIsolateAccess).space().write(ISOLATED_ACCESS_FIELD).lineEnd(";");
        for (MethodData method : getDefinition().toGenerate) {
            CharSequence name = methodAddressName(method);
            builder.lineStart().writeModifiers(EnumSet.of(Modifier.FINAL)).space().write(typeCache.memorySegment).space().write(name).lineEnd(";");
        }
        builder.emptyLine();
        Parameter isolate = CodeBuilder.newParameter(types.getDeclaredType((TypeElement) typeCache.isolate.asElement(), types.getWildcardType(null, null)), "isolate");
        builder.methodStart(Set.of(), FOREIGN_METHODS, null, List.of(isolate), List.of());
        builder.indent();
        CharSequence lookupVar = "lookup";
        CodeBuilder panamaNativeIsolate = new CodeBuilder(builder).cast(typeCache.panamaNativeIsolate, isolate.name, true);
        builder.lineStart().write(ISOLATED_ACCESS_FIELD).write(" = ").invoke(panamaNativeIsolate.build(), "getIsolateAccess").lineEnd(";");
        builder.lineStart().write(typeCache.symbolLookup).space().write(lookupVar).write(" = ").invoke(ISOLATED_ACCESS_FIELD, "getSymbolLookup").lineEnd(";");
        for (MethodData method : getDefinition().toGenerate) {
            CharSequence name = methodAddressName(method);
            CharSequence sym = cMethodSymbol(method, "Panama", targetClassSimpleName);
            CodeBuilder symbolLiteral = new CodeBuilder(builder).stringLiteral(sym);
            builder.lineStart().write(name).write(" = ").invokeStatic(typeCache.panamaUtil, "findSymbol", lookupVar, symbolLiteral.build()).lineEnd(";");
        }
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.line("}");
        builder.emptyLine();
    }

    private void generateStartMethod(CodeBuilder builder, CacheSnippet cacheSnippets, GeneratedMethodInfo methodInfo) {
        MethodData methodData = methodInfo.methodData();
        builder.line("");
        overrideMethod(builder, methodData);
        builder.indent();

        CharSequence receiver;
        CharSequence receiverNativePeer;
        CharSequence isolateVar = "nativeIsolate";
        CharSequence isolateThreadVar = "nativeIsolateThread";
        CharSequence arenaVar = "marshallingArena";
        CharSequence cachedBufferVar = "cachedMarshallingBuffer";
        CharSequence marshalledOutputVar = "marshalledParametersOutput";
        CharSequence peerResultVar = "endPointResult";
        CharSequence marshalledInputVar = "marshalledResultInput";

        int nonReceiverParameterStart;
        if (getDefinition().hasCustomDispatch()) {
            receiver = methodData.element.getParameters().get(0).getSimpleName();
            receiverNativePeer = "nativePeer";
            nonReceiverParameterStart = 1;
        } else {
            receiver = "this";
            receiverNativePeer = PEER_FIELD;
            nonReceiverParameterStart = 0;
        }

        List<? extends VariableElement> formalParameters = methodData.element.getParameters();
        List<? extends TypeMirror> formalParameterTypes = methodData.type.getParameterTypes();
        List<Parameter> params = methodInfo.startPointParameters();
        List<MarshalledParameter> binaryMarshalledParameters = methodInfo.binaryMarshalledParameters();
        List<MarshalledParameter> marshalledOutParameters = methodInfo.marshalledOutParameters();
        boolean hasBinaryMarshalledResult = methodInfo.hasBinaryMarshalledResult();
        boolean hasLengthOutParameter = methodInfo.hasLengthOutParameter();
        CharSequence buffersVar = hasLengthOutParameter || !binaryMarshalledParameters.isEmpty() ? "marshallingBuffers" : null;
        boolean needsArena = !methodInfo.arrayParameters().isEmpty();
        List<MarshalledParameter> ownedArrays = methodInfo.ownedHandleArrays();
        MarshallerData returnTypeMarshaller = methodData.getReturnTypeMarshaller();
        boolean needsIsolate = returnTypeMarshaller.isCustom() ||
                        returnTypeMarshaller.isReference() || returnTypeMarshaller.isPeerReference() ||
                        !marshalledOutParameters.isEmpty() || !methodInfo.referenceOutParameters().isEmpty();

        CacheData cacheData = methodData.cachedData;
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
                generateGetExplicitReceiverPeer(builder, typeCache.panamaNativePeer, receiverNativePeer, receiver);
                generateForeignMethodsInit(builder, receiverNativePeer, isolateVar, hasLengthOutParameter, true);
            }
            generateIsolateDeathHandlerBlockStart(builder, methodData);
            generateMemorySegmentBinaryOutputDeclaration(builder, marshalledOutputVar, needsArena, binaryMarshalledParameters);
            generateEnter(builder, isolateVar, isolateThreadVar, buffersVar, needsArena ? arenaVar : null, receiverNativePeer, getDefinition().hasCustomDispatch(), needsIsolate);
            generateBuffers(builder, buffersVar, isolateThreadVar, cachedBufferVar, arraySegmentLocal(MARSHALLED_LENGTH_PARAMETER), hasLengthOutParameter, binaryMarshalledParameters);
            generateMemorySegmentBinaryOutputInit(builder, methodData, marshalledOutputVar, needsArena ? arenaVar : null, cachedBufferVar, binaryMarshalledParameters, false);
            generateHandleRollbackStart(builder, ownedArrays);
            generateMarshallParameters(builder, methodData, arenaVar, marshalledOutputVar, !binaryMarshalledParameters.isEmpty(), hasLengthOutParameter);
            generateInvoke(builder, methodData, methodInfo.startPointReturnType(), hasLengthOutParameter, peerResultVar, isolateThreadVar, receiverNativePeer, params, !ownedArrays.isEmpty());
            generateUnmarshallResult(builder, methodData, peerResultVar, resVar, isolateVar, hasBinaryMarshalledResult ? marshalledInputVar : null);
            builder.lineStart().write(cacheSnippets.writeCache(builder, cacheFieldName, receiver, resVar)).lineEnd(";");
            generateForeignMemoryCleanUp(builder, hasLengthOutParameter, !binaryMarshalledParameters.isEmpty() ? MARSHALLED_DATA_PARAMETER : null, peerResultVar);
            generateHandleRollbackEnd(builder, ownedArrays);
            generateLeave(builder, isolateThreadVar, buffersVar);
            generateMemorySegmentBinaryOutputClose(builder, marshalledOutputVar, needsArena, binaryMarshalledParameters);
            generateIsolateDeathHandlerBlockEnd(builder, methodData, receiver);
            builder.dedent();
            builder.line("}");
            builder.lineStart("return ").write(resVar).lineEnd(";");
        } else {
            if (getDefinition().hasCustomDispatch()) {
                generateGetExplicitReceiverPeer(builder, typeCache.panamaNativePeer, receiverNativePeer, receiver);
                generateForeignMethodsInit(builder, receiverNativePeer, isolateVar, hasLengthOutParameter, true);
            }
            generateIsolateDeathHandlerBlockStart(builder, methodData);
            generateMemorySegmentBinaryOutputDeclaration(builder, marshalledOutputVar, needsArena, binaryMarshalledParameters);
            generateEnter(builder, isolateVar, isolateThreadVar, buffersVar, needsArena ? arenaVar : null, receiverNativePeer, getDefinition().hasCustomDispatch(), needsIsolate);
            generateBuffers(builder, buffersVar, isolateThreadVar, cachedBufferVar, arraySegmentLocal(MARSHALLED_LENGTH_PARAMETER), hasLengthOutParameter, binaryMarshalledParameters);
            generateMemorySegmentBinaryOutputInit(builder, methodData, marshalledOutputVar, needsArena ? arenaVar : null, cachedBufferVar, binaryMarshalledParameters,
                            !marshalledOutParameters.isEmpty());
            generateHandleRollbackStart(builder, ownedArrays);
            generateMarshallParameters(builder, methodData, arenaVar, marshalledOutputVar, !binaryMarshalledParameters.isEmpty(), hasLengthOutParameter);
            generateInvoke(builder, methodData, methodInfo.startPointReturnType(), hasLengthOutParameter, peerResultVar, isolateThreadVar, receiverNativePeer, params, !ownedArrays.isEmpty());
            CharSequence actualResult = generateUnmarshallResult(builder, methodData, peerResultVar, null, isolateVar, hasBinaryMarshalledResult ? marshalledInputVar : null);

            for (int i = nonReceiverParameterStart; i < formalParameters.size(); i++) {
                HotSpotToNativePanamaMarshallerSnippet marshallerSnippets = marshallerSnippets(methodData.getParameterMarshaller(i));
                marshallerSnippets.unmarshallOutParameter(builder, formalParameterTypes.get(i), formalParameters.get(i).getSimpleName(), isolateVar, marshalledInputVar, actualResult);
            }

            if (methodData.type.getReturnType().getKind() != TypeKind.VOID) {
                builder.lineStart("return ").write(actualResult).lineEnd(";");
            }
            generateForeignMemoryCleanUp(builder, hasLengthOutParameter, !binaryMarshalledParameters.isEmpty() ? MARSHALLED_DATA_PARAMETER : null, peerResultVar);
            generateHandleRollbackEnd(builder, ownedArrays);
            generateLeave(builder, isolateThreadVar, buffersVar);
            generateMemorySegmentBinaryOutputClose(builder, marshalledOutputVar, needsArena, binaryMarshalledParameters);
            generateIsolateDeathHandlerBlockEnd(builder, methodData, receiver);
        }

        builder.dedent();
        builder.line("}");
    }

    private void generateHandleRollbackStart(CodeBuilder builder, List<MarshalledParameter> ownedArrays) {
        if (!ownedArrays.isEmpty()) {
            generateHandleRollbackDeclarations(builder, ownedArrays, true);
            builder.line("try {");
            builder.indent();
        }
    }

    private void generateHandleRollbackEnd(CodeBuilder builder, List<MarshalledParameter> ownedArrays) {
        if (!ownedArrays.isEmpty()) {
            builder.dedent();
            builder.line("} finally {");
            builder.indent();
            generateHandleRollback(builder, ownedArrays, true);
            builder.dedent();
            builder.line("}");
        }
    }

    private void generateMemorySegmentBinaryOutputDeclaration(CodeBuilder builder, CharSequence marshalledOutputVar, boolean needsArena, List<MarshalledParameter> binaryMarshalledParameters) {
        if (!binaryMarshalledParameters.isEmpty() && !needsArena) {
            builder.lineStart().write(typeCache.memorySegmentBinaryOutput).space().write(marshalledOutputVar).write(" = null").lineEnd(";");
            builder.line("try {");
            builder.indent();
        }
    }

    private void generateMemorySegmentBinaryOutputInit(CodeBuilder builder, MethodData methodData, CharSequence marshalledOutputVar,
                    CharSequence arenaVar, CharSequence cachedBufferVar,
                    List<MarshalledParameter> binaryMarshalledParameters,
                    boolean reserveSpaceForResult) {
        CharSequence sizeEstimateVar = generateSizeEstimate(builder, methodData, binaryMarshalledParameters, reserveSpaceForResult);
        if (sizeEstimateVar != null) {
            builder.lineStart();
            if (arenaVar != null) {
                builder.write(typeCache.memorySegmentBinaryOutput).space();
            }
            CodeBuilder bufferSize = new CodeBuilder(builder).invoke(cachedBufferVar, "byteSize");
            CharSequence arena = arenaVar != null ? arenaVar : new CodeBuilder(builder).invokeStatic(typeCache.arena, "ofConfined").build();
            CharSequence arenaOrProvider = arenaVar != null ? arenaVar : new CodeBuilder(builder).write(typeCache.arena).write("::").write("ofConfined").build();
            builder.write(marshalledOutputVar).write(" = ").write(sizeEstimateVar).write(" > ").write(bufferSize.build()).write(" ? ").//
                            invokeStatic(typeCache.memorySegmentBinaryOutput, "create", arena, sizeEstimateVar).write(" : ").//
                            invokeStatic(typeCache.memorySegmentBinaryOutput, "create", arenaOrProvider, cachedBufferVar).lineEnd(";");
        }
    }

    private void generateBuffers(CodeBuilder builder, CharSequence buffersVar, CharSequence isolateThreadVar,
                    CharSequence cachedBufferVar, CharSequence outLenVar,
                    boolean hasLengthOutParameter, List<MarshalledParameter> binaryMarshalledParameters) {
        if (buffersVar != null) {
            builder.lineStart().write(buffersVar).write(" = ").invoke(isolateThreadVar, "acquireMarshallingBuffers").lineEnd(";");
            if (!binaryMarshalledParameters.isEmpty()) {
                builder.lineStart().write(typeCache.memorySegment).space().write(cachedBufferVar).write(" = ").invoke(buffersVar, "getMarshallingBuffer").lineEnd(";");
            }
            if (hasLengthOutParameter) {
                builder.lineStart().write(typeCache.memorySegment).space().write(outLenVar).write(" = ").invoke(buffersVar, "getMarshallingResultLength").lineEnd(";");
            }
        }
    }

    private void generateMemorySegmentBinaryOutputClose(CodeBuilder builder, CharSequence marshalledOutputVar, boolean needsArena, List<MarshalledParameter> binaryMarshalledParameters) {
        CharSequence allocatorVar = "marshallingAllocator";
        if (!binaryMarshalledParameters.isEmpty() && !needsArena) {
            builder.dedent();
            builder.line("} finally {");
            builder.indent();
            builder.lineStart("if (").write(marshalledOutputVar).write(" != null) ").lineEnd("{");
            builder.indent();
            builder.lineStart().write(typeCache.segmentAllocator).space().write(allocatorVar).write(" = ").invoke(marshalledOutputVar, "getAllocator").lineEnd(";");
            builder.lineStart("if (").write(allocatorVar).write(" instanceof ").write(typeCache.arena).lineEnd(") {");
            builder.indent();
            CodeBuilder arena = new CodeBuilder(builder).cast(typeCache.arena, allocatorVar, true);
            builder.lineStart().invoke(arena.build(), "close").lineEnd(";");
            builder.dedent();
            builder.line("}");
            builder.dedent();
            builder.line("}");
            builder.dedent();
            builder.line("}");
        }
    }

    private void generateEnter(CodeBuilder builder, CharSequence isolateVar, CharSequence isolateThreadVar, CharSequence buffersVar,
                    CharSequence arenaVar, CharSequence peerVar, boolean isolateAlreadyDeclared, boolean needsIsolate) {
        CodeBuilder isolate;
        if (isolateAlreadyDeclared) {
            isolate = new CodeBuilder(builder).write(isolateVar);
        } else {
            isolate = new CodeBuilder(builder).invoke(peerVar, "getIsolate");
            if (needsIsolate) {
                builder.lineStart().write(typeCache.panamaNativeIsolate).space().write(isolateVar).write(" = ").write(isolate.build()).lineEnd(";");
                isolate = new CodeBuilder(builder).write(isolateVar);
            }
        }
        if (buffersVar != null) {
            builder.lineStart().write(typeCache.marshallingBuffers).space().write(buffersVar).lineEnd(" = null;");
        }
        builder.lineStart().write(typeCache.panamaNativeIsolateThread).space().write(isolateThreadVar).write(" = ").invoke(isolate.build(), "enter").lineEnd(";");
        builder.lineStart("try ");
        if (arenaVar != null) {
            builder.write("(").write(typeCache.arena).space().write(arenaVar).write(" = ").invokeStatic(typeCache.arena, "ofConfined").write(") ");
        }
        builder.lineEnd("{");
        builder.indent();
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
            builder.lineStart().write(typeCache.memorySegment).space().write(MARSHALLED_DATA_PARAMETER).write(" = ").invoke(marshalledOutputVar, "getMemorySegment").lineEnd(";");
            if (hasLengthOutParameter) {
                CharSequence lenSeg = arraySegmentLocal(MARSHALLED_LENGTH_PARAMETER);
                CharSequence intLayout = valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.INT));
                CodeBuilder position = new CodeBuilder(builder).invoke(marshalledOutputVar, "getCapacity");
                builder.lineStart().invoke(lenSeg, "set", intLayout, "0", position.build()).lineEnd(";");
            } else {
                builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(MARSHALLED_LENGTH_PARAMETER).write(" = ").invoke(marshalledOutputVar, "getPosition").lineEnd(";");
            }
        }
    }

    private void generateInvoke(CodeBuilder builder, MethodData method, TypeMirror startPointReturnType, boolean needsForeignMemoryCleanUp,
                    CharSequence target, CharSequence isolateThreadVar, CharSequence peerVar, List<Parameter> params, boolean transfersHandles) {
        CharSequence exceptionVar = "invokeException";
        TypeMirror returnType = startPointReturnType.getKind() == TypeKind.VOID ? null : startPointReturnType;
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
        CharSequence[] invokeHandleParams = new CharSequence[3 + params.size()];
        invokeHandleParams[0] = new CodeBuilder(builder).memberSelect(FOREIGN_METHODS_FIELD, methodAddressName(method), false).build();
        invokeHandleParams[1] = new CodeBuilder(builder).invoke(isolateThreadVar, "getIsolateThreadId").build();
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
        builder.lineStart().invoke(isolateThreadVar, "rethrowIsolatePendingException").lineEnd(";");
    }

    private static void generateForeignMemoryCleanUp(CodeBuilder builder, boolean needsForeignMemoryCleanUp, CharSequence inSegmentVar, CharSequence outSegmentVar) {
        if (needsForeignMemoryCleanUp) {
            builder.dedent();
            builder.line("} finally {");
            builder.indent();

            if (inSegmentVar != null) {
                builder.lineStart("if (").invoke(inSegmentVar, "address").write(" != ").invoke(outSegmentVar, "address").lineEnd(") {");
                builder.indent();
            }
            builder.lineStart().invoke(ISOLATED_ACCESS_FIELD, "freeForeignSegment", outSegmentVar).lineEnd(";");
            if (inSegmentVar != null) {
                builder.dedent();
                builder.line("}");
            }
            builder.dedent();
            builder.line("}");
        }
    }

    private static void generateLeave(CodeBuilder builder, CharSequence isolateThreadVar, CharSequence buffersVar) {
        builder.dedent();
        builder.line("} finally {");
        builder.indent();
        if (buffersVar != null) {
            builder.line("try {");
            builder.indent();
            builder.lineStart("if (").write(buffersVar).lineEnd(" != null) {");
            builder.indent();
            builder.lineStart().invoke(isolateThreadVar, "releaseMarshallingBuffers", buffersVar).lineEnd(";");
            builder.dedent();
            builder.line("}");
            builder.dedent();
            builder.line("} finally {");
            builder.indent();
        }
        builder.lineStart().invoke(isolateThreadVar, "leave").lineEnd(";");
        if (buffersVar != null) {
            builder.dedent();
            builder.line("}");
        }
        builder.dedent();
        builder.line("}");
    }

    private void generateForeignMethodsInit(CodeBuilder builder, CharSequence source, CharSequence isolateVar, boolean needsAccess, boolean declare) {
        CodeBuilder isolate = new CodeBuilder(builder).invoke(source, "getIsolate");
        builder.lineStart().write(typeCache.panamaNativeIsolate).space().write(isolateVar).write(" = ").write(isolate.build()).lineEnd(";");
        CodeBuilder fmClass = new CodeBuilder(builder).memberSelect(FOREIGN_METHODS, "class", false);
        CodeBuilder fmReference = new CodeBuilder(builder).write(FOREIGN_METHODS).write("::new");
        builder.lineStart();
        if (declare) {
            builder.write(FOREIGN_METHODS).space();
        }
        builder.write(FOREIGN_METHODS_FIELD).write(" = ").invoke(isolateVar, "getSingleton", fmClass.build(), fmReference.build()).lineEnd(";");
        if (needsAccess) {
            builder.lineStart();
            if (declare) {
                builder.write(typeCache.panamaIsolateAccess).space();
            }
            builder.write(ISOLATED_ACCESS_FIELD).write(" = ").memberSelect(FOREIGN_METHODS_FIELD, ISOLATED_ACCESS_FIELD, false).lineEnd(";");
        }
    }

    private void generateEndPoint(CodeBuilder builder, CharSequence targetClassSimpleName, List<GeneratedMethodInfo> methodInfos) {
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

        boolean first = true;
        for (GeneratedMethodInfo methodInfo : methodInfos) {
            if (first) {
                first = false;
            } else {
                builder.emptyLine();
            }
            generateEndMethod(builder, methodInfo, targetClassSimpleName);
        }

        builder.dedent();
        builder.classEnd();
    }

    private void generateEndMethod(CodeBuilder builder, GeneratedMethodInfo methodInfo, CharSequence targetClassSimpleName) {
        MethodData methodData = methodInfo.methodData();
        CharSequence marshalledParametersInputVar = "marshalledParametersInput";
        CharSequence isolateVar = "hsIsolate";

        generateCEntryPointAnnotation(builder, methodData, getDefinition().centryPointPredicate, "Panama", targetClassSimpleName);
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
        int marshalledDataCount = methodInfo.binaryMarshalledParameters().size();
        List<MarshalledParameter> marshalledOutParameters = methodInfo.marshalledOutParameters();
        TypeMirror receiverMethodReturnType = methodData.type.getReturnType();
        boolean hasBinaryMarshalledResult = methodInfo.hasBinaryMarshalledResult();
        boolean hasLengthOutParameter = methodInfo.hasLengthOutParameter();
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
            CharSequence nativePeer = "nativePeer";
            resolvedDispatch = "resolvedDispatch";
            builder.lineStart().write(receiverType).space().write(nativePeer).write(" = ").invokeStatic(typeCache.referenceHandles, "resolve", "objectId", classLiteralBuilder.build()).lineEnd(
                            ";");
            builder.lineStart().write(getDefinition().serviceType).space().write(resolvedDispatch).write(" = ").invokeStatic(getDefinition().annotatedType,
                            getDefinition().customDispatchAccessor.getSimpleName(),
                            nativePeer).lineEnd(
                                            ";");
            builder.lineStart().write(typeCache.object).space().write("receiverObject").write(" = ").invokeStatic(getDefinition().annotatedType, getDefinition().customReceiverAccessor.getSimpleName(),
                            nativePeer).lineEnd(
                                            ";");
        } else {
            resolvedDispatch = "receiverObject";
            CodeBuilder classLiteralBuilder = new CodeBuilder(builder).classLiteral(getDefinition().serviceType);
            builder.lineStart().write(getDefinition().serviceType).write(" receiverObject = ").invokeStatic(typeCache.referenceHandles, "resolve", "objectId", classLiteralBuilder.build()).lineEnd(
                            ";");
        }

        // Generate common locals
        if (hasLengthOutParameter && marshalledDataCount > 0) {
            builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(MARSHALLED_LENGTH_PARAMETER).write(" = ").invoke(arrayAddressLocal(MARSHALLED_LENGTH_PARAMETER),
                            "read").lineEnd(";");
        }
        if (marshalledDataCount > 0) {
            builder.lineStart().write(typeCache.binaryInput).space().write(marshalledParametersInputVar).write(" = ").invokeStatic(typeCache.binaryInput, "create",
                            MARSHALLED_DATA_PARAMETER, MARSHALLED_LENGTH_PARAMETER).lineEnd(";");
        }
        if (marshalledDataCount > 0 || methodInfo.hasReferenceParameters()) {
            builder.lineStart().write(typeCache.panamaHSIsolate).space().write(isolateVar).write(" = ").invokeStatic(typeCache.panamaHSIsolate, "get").lineEnd(";");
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

        // Create binary output for marshalled result and out variables
        CharSequence marshalledOutputVar = null;
        if (hasBinaryMarshalledResult) {
            List<MarshalledParameter> marshallers = new ArrayList<>();
            if (!voidReceiverMethod) {
                marshallers.add(new MarshalledParameter(endPointResultVariable, receiverMethodReturnType, true, methodData.getReturnTypeMarshaller()));
            }
            marshallers.addAll(marshalledOutParameters);
            marshalledOutputVar = "marshalledResultOutput";
            generateCCharPointerBinaryOutputInit(builder, marshalledOutputVar, "marshalledResultSizeEstimate", MARSHALLED_LENGTH_PARAMETER, MARSHALLED_DATA_PARAMETER,
                            marshalledDataCount > 0, true, true, marshallers);
            builder.line("try {");
            builder.indent();
        }

        // Do result marshalling for non-void methods
        CharSequence marshalledResultVariable = null;
        if (!voidReceiverMethod) {
            if (hasBinaryMarshalledResult) {
                marshallerSnippets(methodData.getReturnTypeMarshaller()).writeResult(builder, receiverMethodReturnType, endPointResultVariable, marshalledOutputVar);
            } else {
                marshalledResultVariable = marshallerSnippets(methodData.getReturnTypeMarshaller()).marshallResult(builder, receiverMethodReturnType, endPointResultVariable, null,
                                marshalledOutputVar, marshalledDataCount > 0 ? MARSHALLED_DATA_PARAMETER : null);
            }
        }

        // Generate post unmarshall statements.
        for (int i = nonReceiverParameterStart; i < methodParameters.size(); i++) {
            HotSpotToNativePanamaMarshallerSnippet marshallerSnippets = marshallerSnippets(methodData.getParameterMarshaller(i));
            marshallerSnippets.marshallOutParameter(builder, methodParameterTypes.get(i), methodParameters.get(i).getSimpleName(), marshalledOutputVar, endPointResultVariable);
        }

        // Write marshalled data length out parameter
        // Catch marshaller exception and free allocated memory
        if (hasBinaryMarshalledResult) {
            CodeBuilder position = new CodeBuilder(builder).invoke(marshalledOutputVar, "getPosition");
            builder.lineStart().invoke(arrayAddressLocal(MARSHALLED_LENGTH_PARAMETER), "write", position.build()).lineEnd(";");
            builder.dedent();
            CharSequence marshallerExceptionVar = "marshallerException";
            builder.lineStart("} catch (").write(typeCache.throwable).space().write(marshallerExceptionVar).lineEnd(") {");
            builder.indent();
            builder.lineStart().invoke(marshalledOutputVar, "close").lineEnd(";");
            builder.lineStart("throw ").write(marshallerExceptionVar).lineEnd(";");
            builder.dedent();
            builder.line("}");
        }

        // Generate return statement
        if (!voidEndMethod) {
            if (hasBinaryMarshalledResult) {
                builder.lineStart("return ").invoke(marshalledOutputVar, "getAddress").lineEnd(";");
            } else {
                builder.lineStart("return ").write(marshalledResultVariable).lineEnd(";");
            }
        }
        builder.dedent();
        builder.line("} catch (Throwable e) {");
        builder.indent();
        builder.lineStart().invokeStatic(typeCache.panamaHostAccess, "endPointException", "e").lineEnd(";");
        if (!voidEndMethod) {
            if (types.isAssignable(endMethodReturnType, typeCache.pointerBase)) {
                builder.lineStart("return ").invokeStatic(typeCache.wordFactory, "nullPointer").lineEnd(";");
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

    private abstract static class HotSpotToNativePanamaMarshallerSnippet extends PanamaMarshallerSnippet {

        HotSpotToNativePanamaMarshallerSnippet(HotSpotToNativePanamaServiceGenerator generator, MarshallerData marshallerData) {
            super(generator, marshallerData);
        }

        static HotSpotToNativePanamaMarshallerSnippet forData(HotSpotToNativePanamaServiceGenerator generator, MarshallerData marshallerData) {
            return switch (marshallerData.kind) {
                case VALUE -> new DirectSnippet(generator, marshallerData);
                case REFERENCE -> new ReferenceSnippet(generator, marshallerData);
                case PEER_REFERENCE -> new PeerReferenceSnippet(generator, marshallerData);
                case CUSTOM -> new CustomSnippet(generator, marshallerData);
            };
        }

        private static final class DirectSnippet extends HotSpotToNativePanamaMarshallerSnippet {

            DirectSnippet(HotSpotToNativePanamaServiceGenerator generator, MarshallerData marshallerData) {
                super(generator, marshallerData);
            }

            @Override
            void marshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter,
                            CharSequence arenaVar, CharSequence binaryOutputVar) {
                if (parameterType.getKind() == TypeKind.ARRAY) {
                    CharSequence segVar = arraySegmentLocal(formalParameter);
                    CharSequence lenVar = arrayLengthLocal(formalParameter);
                    builder.lineStart().write(typeCache.memorySegment).space().write(segVar).lineEnd(";");
                    if (!hasDirectionLength(marshallerData)) {
                        builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(lenVar).lineEnd(";");
                    }

                    builder.lineStart("if (").write(formalParameter).write(" == null) ").lineEnd("{");
                    builder.indent();
                    CodeBuilder nullSegment = new CodeBuilder(builder).memberSelect(typeCache.memorySegment, "NULL", false);
                    builder.lineStart().write(segVar).write(" = ").write(nullSegment.build()).lineEnd(";");
                    if (!hasDirectionLength(marshallerData)) {
                        builder.lineStart().write(lenVar).write(" = 0").lineEnd(";");
                    }
                    builder.dedent();
                    builder.line("} else { ");
                    builder.indent();
                    TypeMirror componentType = ((ArrayType) parameterType).getComponentType();
                    if (marshallerData.in != null || marshallerData.out == null) {
                        CharSequence arrayLength = marshallerData.in != null ? marshallerData.in.lengthParameter : null;
                        CharSequence arrayOffset = marshallerData.in != null ? marshallerData.in.offsetParameter : null;
                        if (arrayLength == null && arrayOffset == null) {
                            builder.lineStart().write(segVar).write(" = ").write(allocateArrayFrom(builder, componentType, arenaVar, formalParameter)).lineEnd(";");
                            builder.lineStart().write(lenVar).write(" = ").memberSelect(formalParameter, "length", false).lineEnd(";");
                        } else {
                            if (arrayLength == null) {
                                CodeBuilder len = new CodeBuilder(builder).memberSelect(formalParameter, "length", false).write(" - ").write(arrayOffset);
                                builder.lineStart().write(lenVar).write(" = ").write(len.build()).lineEnd(";");
                                arrayLength = len.build();
                            }
                            builder.lineStart().write(segVar).write(" = ").invoke(arenaVar, "allocate", valueLayoutForJavaType(
                                            builder, types, typeCache, componentType), arrayLength).lineEnd(";");
                            if (arrayOffset == null) {
                                arrayOffset = "0";
                            }
                            copyArrayToSegment(builder, componentType, formalParameter, arrayOffset, segVar, "0", arrayLength);
                        }
                    } else {
                        CharSequence arrayLength = marshallerData.out.lengthParameter;
                        CharSequence arrayOffset = marshallerData.out.offsetParameter;
                        if (arrayLength == null) {
                            CodeBuilder len = new CodeBuilder(builder).memberSelect(formalParameter, "length", false);
                            if (arrayOffset != null) {
                                len.write(" - ").write(arrayOffset);
                            }
                            builder.lineStart().write(lenVar).write(" = ").write(len.build()).lineEnd(";");
                            arrayLength = len.build();
                        }
                        builder.lineStart().write(segVar).write(" = ").invoke(arenaVar, "allocate", valueLayoutForJavaType(builder,
                                        types, typeCache, componentType), arrayLength).lineEnd(";");
                    }
                    builder.dedent();
                    builder.line("}");
                } else if (types.isSameType(typeCache.string, parameterType)) {
                    builder.lineStart().invoke(binaryOutputVar, "writeString", formalParameter).lineEnd(";");
                }
            }

            @Override
            void unmarshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence isolateVar, CharSequence binaryInputVar) {
                if (parameterType.getKind() == TypeKind.ARRAY) {
                    CharSequence addressVar = arrayAddressLocal(formalParameter);
                    CharSequence segmentVar = arraySegmentLocal(formalParameter);
                    boolean isInParameter = marshallerData.in != null || marshallerData.out == null;
                    if (isInParameter) {
                        builder.lineStart().write(typeCache.memorySegment).space().write(segmentVar).write(" = null").lineEnd(";");
                    }
                    builder.lineStart().write(parameterType).space().write(formalParameter).lineEnd(";");
                    builder.lineStart("if (").invoke(addressVar, "isNonNull").write(") ").lineEnd("{");
                    builder.indent();
                    TypeMirror componentType = ((ArrayType) parameterType).getComponentType();
                    if (isInParameter) {
                        CharSequence arrayLengthParameter = marshallerData.in != null ? marshallerData.in.lengthParameter : null;
                        if (arrayLengthParameter == null) {
                            arrayLengthParameter = arrayLengthLocal(formalParameter);
                        }
                        CodeBuilder size = new CodeBuilder(builder).write(arrayLengthParameter);
                        int cs = sizeOfJavaType(componentType);
                        if (cs > 1) {
                            size.write(" * ").write(cs + "L");
                        }
                        CodeBuilder segment = memorySegmentForAddressAndSize(builder, typeCache, addressVar, size.build());
                        if (marshallerData.out != null) {
                            builder.lineStart().write(segmentVar).write(" = ").write(segment.build()).lineEnd(";");
                            segment = new CodeBuilder(builder).write(segmentVar);
                        }
                        builder.lineStart().write(formalParameter).write(" = ").write(arrayFromSegment(builder, componentType, segment.build())).lineEnd(";");
                    } else {
                        CharSequence arrayLengthParameter = marshallerData.out.lengthParameter;
                        if (arrayLengthParameter == null) {
                            arrayLengthParameter = arrayLengthLocal(formalParameter);
                        }
                        builder.lineStart().write(formalParameter).write(" = ").newArray(((ArrayType) parameterType).getComponentType(), arrayLengthParameter).lineEnd(";");
                    }
                    builder.dedent();
                    builder.line("} else {");
                    builder.indent();
                    builder.lineStart().write(formalParameter).write(" = null").lineEnd(";");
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
                    CharSequence arrayLengthSnippet;
                    boolean trimToResult = marshallerData.out.trimToResult;
                    CharSequence arrayLengthParameter = marshallerData.out.lengthParameter;
                    if (trimToResult) {
                        arrayLengthSnippet = resultVariable;
                    } else if (arrayLengthParameter != null) {
                        arrayLengthSnippet = arrayLengthParameter;
                    } else {
                        arrayLengthSnippet = arrayLengthLocal(parameterName);
                    }
                    CodeBuilder size = new CodeBuilder(builder).write(arrayLengthSnippet);
                    int cs = sizeOfJavaType(componentType);
                    if (cs > 1) {
                        size.write(" * ").write(cs + "L");
                    }

                    CodeBuilder trimCondition;
                    if (trimToResult) {
                        trimCondition = new CodeBuilder(builder).write(" && ").write(resultVariable).write(" > 0");
                    } else {
                        trimCondition = new CodeBuilder(builder);
                    }
                    CharSequence addressVar = arrayAddressLocal(parameterName);
                    builder.lineStart("if (").invoke(addressVar, "isNonNull").write(trimCondition.build()).write(") ").lineEnd("{");
                    builder.indent();
                    CharSequence segmentVar = arraySegmentLocal(parameterName);
                    if (marshallerData.in == null) {
                        CodeBuilder segment = memorySegmentForAddressAndSize(builder, typeCache, addressVar, size.build());
                        builder.lineStart().write(typeCache.memorySegment).space().write(segmentVar).write(" = ").write(segment.build()).lineEnd(";");
                    }
                    copyArrayToSegment(builder, componentType, parameterName, "0", segmentVar, "0", arrayLengthSnippet);
                    builder.dedent();
                    builder.line("}");
                }
            }

            @Override
            void unmarshallOutParameter(CodeBuilder builder, TypeMirror type, CharSequence parameterName, CharSequence isolateVar, CharSequence marshalledInputVar, CharSequence resultVariable) {
                if (isArrayWithDirectionModifiers(type) && marshallerData.out != null) {
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    CharSequence offset = resolveOffset(marshallerData.out);
                    offset = offset != null ? offset : "0";
                    CharSequence length = updateLengthSnippet(builder, parameterName, resultVariable);
                    if (marshallerData.out.lengthParameter == null && marshallerData.out.offsetParameter != null && !marshallerData.out.trimToResult) {
                        length = new CodeBuilder(builder).write(length).write(" - ").write(offset).build();
                    }
                    CharSequence segmentVar = arraySegmentLocal(parameterName);
                    builder.lineStart("if (").write(parameterName).write(" != null");
                    if (marshallerData.out.trimToResult) {
                        builder.write(" && ").write(resultVariable).write(" > 0");
                    }
                    builder.lineEnd(") {");
                    builder.indent();
                    copySegmentToArray(builder, componentType, segmentVar, "0", parameterName, offset, length);
                    builder.dedent();
                    builder.line("}");
                }
            }

            @Override
            CharSequence marshallResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence arenaVar, CharSequence marshalledOutputVar,
                            CharSequence marshalledDataVar) {
                if (type.getKind() == TypeKind.ARRAY) {
                    CharSequence resultAddressVar = "resultAddress";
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
                    builder.lineStart().write(typeCache.cCharPointer).space().write(resultAddressVar).lineEnd(";");
                    CharSequence nullValue = new CodeBuilder(builder).invokeStatic(typeCache.wordFactory, "nullPointer").build();
                    Consumer<CharSequence> writeArray = (byteSizeVar) -> {
                        CharSequence marshalledDataAddress = marshalledDataVar != null ? new CodeBuilder(builder).invoke(marshalledDataVar, "rawValue").build() : null;
                        Runnable allocateArraySegment = () -> builder.lineStart().write(resultAddressVar).write(" = ").invokeStatic(typeCache.unmanagedMemory, "malloc", byteSizeVar).lineEnd(";");
                        generateArrayResultStorage(builder, resultAddressVar, byteSizeVar, cs, marshalledDataVar, marshalledDataAddress, marshalledDataVar, allocateArraySegment);
                        CodeBuilder segment = memorySegmentForAddressAndSize(builder, typeCache, resultAddressVar, byteSizeVar);
                        copyArrayToSegment(builder, componentType, result, "0", segment.build(), "0", length.build());
                    };
                    Consumer<CharSequence> writeLen = (byteLength) -> {
                        builder.lineStart().invoke(arrayAddressLocal(MARSHALLED_LENGTH_PARAMETER), "write", byteLength).lineEnd(";");
                    };
                    generateArrayResult(builder, result, resultAddressVar, nullValue, size.build(), writeArray, writeLen);
                    return resultAddressVar;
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
                        useResultVar = HOTSPOT_RESULT_VARIABLE;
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
                    useResultVar = HOTSPOT_RESULT_VARIABLE;
                } else {
                    useResultVar = existingMethodResultVar;
                }
                if (type.getKind() == TypeKind.ARRAY) {
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    if (existingMethodResultVar == null) {
                        builder.lineStart().write(type).space().write(useResultVar).lineEnd(";");
                    }
                    CharSequence lenVar = arrayLengthLocal(HOTSPOT_RESULT_VARIABLE);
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

        private static final class ReferenceSnippet extends HotSpotToNativePanamaMarshallerSnippet {

            ReferenceSnippet(HotSpotToNativePanamaServiceGenerator generator, MarshallerData marshallerData) {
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
            void marshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter,
                            CharSequence arenaVar, CharSequence binaryOutputVar) {
                if (parameterType.getKind() == TypeKind.ARRAY) {
                    if (!createsArrayHandles(marshallerData)) {
                        builder.lineStart().write(typeCache.memorySegment).space().write(arraySegmentLocal(formalParameter)).lineEnd(";");
                    }
                    if (getDirectionLength(marshallerData) == null) {
                        builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(arrayLengthLocal(formalParameter)).lineEnd(";");
                    }
                    boolean pureOutParameter = marshallerData.out != null && marshallerData.in == null;
                    WriteArrayPolicy readArrayPolicy = pureOutParameter ? WriteArrayPolicy.IGNORE : WriteArrayPolicy.STORE;
                    writeReferenceArrayInHotSpot(builder, parameterType, readArrayPolicy, formalParameter, arenaVar);
                } else {
                    CharSequence snippet;
                    if (marshallerData.sameDirection) {
                        snippet = marshallNativeToHotSpotProxyInHotSpot(builder, formalParameter);
                    } else {
                        snippet = marshallHotSpotToNativeProxyInHotSpot(builder, formalParameter);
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
                        unmarshallReferenceArrayInNative(builder, parameterType, readArrayPolicy, formalParameter);
                    } else {
                        unmarshallProxyArrayForIsolateInNative(builder, parameterType, readArrayPolicy, isolateVar, formalParameter);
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
                    CharSequence addressVar = arrayAddressLocal(parameterName);
                    builder.lineStart("if (").write(parameterName).write(" != null) ").lineEnd("{");
                    builder.indent();
                    CharSequence indexVariable = parameterName + "Index";
                    builder.lineStart().forLoop(List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(indexVariable).write(" = 0").build()),
                                    new CodeBuilder(builder).write(indexVariable).write(" < ").write(arrayLengthSnippet).build(),
                                    List.of(new CodeBuilder(builder).write(indexVariable).write("++").build())).lineEnd(" {");
                    builder.indent();
                    CharSequence element = new CodeBuilder(builder).arrayElement(parameterName, indexVariable).build();
                    builder.lineStart().invoke(addressVar, "write", indexVariable, marshallProxyInNative(builder, element)).lineEnd(";");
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
                    CharSequence segmentVar = arraySegmentLocal(parameterName);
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
                    builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(handleVar).write(" = ").//
                                    invoke(segmentVar, "getAtIndex", valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.LONG)), indexVariable).//
                                    lineEnd(";");
                    CharSequence element = unmarshallProxyInHotSpot(builder, componentType, handleVar, isolateVar);
                    builder.lineStart().arrayElement(parameterName, targetIndex.build()).write(" = ").write(element).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                    builder.dedent();
                    builder.line("}");
                }
            }

            @Override
            CharSequence marshallResult(CodeBuilder builder, TypeMirror resultType, CharSequence invocationSnippet, CharSequence arenaVar,
                            CharSequence marshalledResultOutput, CharSequence marshalledDataVar) {
                CharSequence marshalledResult = "marshalledResult";
                if (resultType.getKind() == TypeKind.ARRAY) {
                    CharSequence length = new CodeBuilder(builder).memberSelect(invocationSnippet, "length", false).build();
                    builder.lineStart().write(typeCache.cLongPointer).space().write(marshalledResult).lineEnd(";");
                    // The marshalled length is an int, fail on overflow rather than pass a wrong size
                    CodeBuilder size = new CodeBuilder(builder).invokeStatic(typeCache.math, "multiplyExact", length, new CodeBuilder(builder).memberSelect(typeCache.boxedLong, "BYTES",
                                    false).build());
                    CharSequence nullValue = new CodeBuilder(builder).invokeStatic(typeCache.wordFactory, "nullPointer").build();
                    Consumer<CharSequence> writeReferences = (byteSizeVar) -> {
                        CharSequence marshalledDataAddress = null;
                        CharSequence reuseValue = null;
                        if (marshalledDataVar != null) {
                            marshalledDataAddress = new CodeBuilder(builder).invoke(marshalledDataVar, "rawValue").build();
                            reuseValue = new CodeBuilder(builder).invokeStatic(typeCache.wordFactory, "pointer", marshalledDataAddress).build();
                        }
                        Runnable allocateArraySegment = () -> builder.lineStart().write(marshalledResult).write(" = ").invokeStatic(typeCache.unmanagedMemory, "malloc", byteSizeVar).lineEnd(";");
                        generateArrayResultStorage(builder, marshalledResult, byteSizeVar, Long.BYTES, marshalledDataVar, marshalledDataAddress, reuseValue, allocateArraySegment);
                        CharSequence indexVariable = marshalledResult + "Index";
                        builder.lineStart().forLoop(List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(indexVariable).write(" = 0").build()),
                                        new CodeBuilder(builder).write(indexVariable).write(" < ").write(length).build(),
                                        List.of(new CodeBuilder(builder).write(indexVariable).write("++").build())).lineEnd(" {");
                        builder.indent();
                        CharSequence arrayElement = new CodeBuilder(builder).arrayElement(invocationSnippet, indexVariable).build();
                        CharSequence value = marshallProxyInNative(builder, arrayElement);
                        builder.lineStart().invoke(marshalledResult, "write", indexVariable, value).lineEnd(";");
                        builder.dedent();
                        builder.line("}");
                    };
                    Consumer<CharSequence> writeLen = (byteLength) -> {
                        builder.lineStart().invoke(arrayAddressLocal(MARSHALLED_LENGTH_PARAMETER), "write", byteLength).lineEnd(";");
                    };
                    generateArrayResult(builder, invocationSnippet, marshalledResult, nullValue, size.build(), writeReferences, writeLen);
                    return marshalledResult;
                } else {
                    CharSequence snippet;
                    if (marshallerData.sameDirection) {
                        snippet = marshallHotSpotToNativeProxyInNative(builder, invocationSnippet);
                    } else {
                        snippet = marshallNativeToHotSpotProxyInNative(builder, invocationSnippet);
                    }
                    builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(marshalledResult).write(" = ").write(snippet).lineEnd(";");
                    return marshalledResult;
                }
            }

            @Override
            CharSequence unmarshallResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar) {
                CharSequence useResultVar;
                if (existingMethodResultVar == null) {
                    useResultVar = HOTSPOT_RESULT_VARIABLE;
                } else {
                    useResultVar = existingMethodResultVar;
                }
                if (type.getKind() == TypeKind.ARRAY) {
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    if (existingMethodResultVar == null) {
                        builder.lineStart().write(type).space().write(useResultVar).lineEnd(";");
                    }
                    CharSequence lenVar = generateArrayResultCheckStart(builder, types, typeCache, useResultVar);
                    CharSequence limitVar = arrayLengthLocal(HOTSPOT_RESULT_VARIABLE);
                    CharSequence segmentVar = arraySegmentLocal(HOTSPOT_RESULT_VARIABLE);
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
                    CharSequence proxy = unmarshallProxyInHotSpot(builder, componentType, handle.build(), isolateVar);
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
                    builder.write(useResultVar).write(" = ").write(unmarshallProxyInHotSpot(builder, type, endPointResult, isolateVar)).lineEnd(";");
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
                    CharSequence value = marshallProxyInNative(builder, arrayElement);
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
                    builder.lineStart().invoke(marshalledOutputVar, "writeLong", marshallProxyInNative(builder, result)).lineEnd(";");
                }
            }

            @Override
            CharSequence readResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar, CharSequence marshalledInputVar) {
                CharSequence useResultVar;
                if (existingMethodResultVar == null) {
                    useResultVar = HOTSPOT_RESULT_VARIABLE;
                } else {
                    useResultVar = existingMethodResultVar;
                }
                if (type.getKind() == TypeKind.ARRAY) {
                    TypeMirror componentType = ((ArrayType) type).getComponentType();
                    if (existingMethodResultVar == null) {
                        builder.lineStart().write(type).space().write(useResultVar).lineEnd(";");
                    }
                    CharSequence lenVar = arrayLengthLocal(HOTSPOT_RESULT_VARIABLE);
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
                    CharSequence proxy = unmarshallProxyInHotSpot(builder, type, handle.build(), isolateVar);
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
                    builder.write(useResultVar).write(" = ").write(unmarshallProxyInHotSpot(builder, type, handle.build(), isolateVar)).lineEnd(";");
                }
                return useResultVar;
            }

            CharSequence marshallProxyInNative(CodeBuilder builder, CharSequence result) {
                if (marshallerData.sameDirection) {
                    return marshallHotSpotToNativeProxyInNative(builder, result);
                } else {
                    return marshallNativeToHotSpotProxyInNative(builder, result);
                }
            }

            CharSequence unmarshallProxyInHotSpot(CodeBuilder builder, TypeMirror returnType, CharSequence result, CharSequence isolateVar) {
                if (marshallerData.sameDirection) {
                    return createProxyForIsolate(builder, isolateVar, result);
                } else {
                    return resolveReference(builder, returnType, result);
                }
            }

            private void unmarshallReferenceArrayInNative(CodeBuilder builder, TypeMirror type, WriteArrayPolicy writeArrayPolicy, CharSequence parameter) {
                TypeMirror componentType = ((ArrayType) type).getComponentType();
                readReferenceArrayInNative(builder, type, writeArrayPolicy, parameter, (e) -> resolveReference(builder, componentType, e));
            }

            private void unmarshallProxyArrayForIsolateInNative(CodeBuilder builder, TypeMirror type, WriteArrayPolicy writeArrayPolicy, CharSequence isolateVar, CharSequence parameter) {
                readReferenceArrayInNative(builder, type, writeArrayPolicy, parameter, (e) -> createProxyForIsolate(builder, isolateVar, e));
            }

            private void readReferenceArrayInNative(CodeBuilder builder, TypeMirror type, WriteArrayPolicy writeArrayPolicy, CharSequence parameter,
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
                CharSequence addressVar = arrayAddressLocal(parameter);
                builder.lineStart("if (").invoke(addressVar, "isNonNull").write(") ").lineEnd("{");
                builder.indent();
                builder.lineStart(parameter).write(" = ").newArray(componentType, paramLenVar).lineEnd(";");
                if (writeArrayPolicy == WriteArrayPolicy.STORE) {
                    CharSequence arrayIndexVariable = parameter + "Index";
                    builder.lineStart().forLoop(
                                    List.of(new CodeBuilder(builder).write(types.getPrimitiveType(TypeKind.INT)).space().write(arrayIndexVariable).write(" = 0").build()),
                                    new CodeBuilder(builder).write(arrayIndexVariable).write(" < ").write(paramLenVar).build(),
                                    List.of(new CodeBuilder(builder).write(arrayIndexVariable).write("++").build())).lineEnd(" {");
                    builder.indent();
                    CharSequence handleVariable = parameter + "Element";
                    builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(handleVariable).write(" = ").invoke(addressVar, "read", arrayIndexVariable).lineEnd(";");
                    builder.lineStart().arrayElement(parameter, arrayIndexVariable).write(" = ").write(createProxy.apply(handleVariable)).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                }
                builder.dedent();
                builder.line("} else {");
                builder.indent();
                builder.lineStart().write(parameter).write(" = ").write("null").lineEnd(";");
                builder.dedent();
                builder.line("}");
            }

            private void writeReferenceArrayInHotSpot(CodeBuilder builder, TypeMirror type, WriteArrayPolicy writeArrayPolicy, CharSequence parameter,
                            CharSequence arenaVar) {
                assert writeArrayPolicy == WriteArrayPolicy.STORE || writeArrayPolicy == WriteArrayPolicy.IGNORE;
                CharSequence arrayLengthParameter = getDirectionLength(marshallerData);
                CharSequence arrayOffsetVar = marshallerData.in != null ? marshallerData.in.offsetParameter : null;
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
                CharSequence longLayout = valueLayoutForJavaType(builder, types, typeCache, types.getPrimitiveType(TypeKind.LONG));
                builder.lineStart().write(segmentVar).write(" = ").invoke(arenaVar, "allocate", longLayout, lenSnippet).lineEnd(";");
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
                    if (createsArrayHandles(marshallerData)) {
                        builder.lineStart().invokeStatic(typeCache.panamaUtil, "storeNewHandle", segmentVar, arrayIndexVariable, elementVariable).lineEnd(";");
                    } else {
                        CharSequence borrowedHandle = marshallNativeToHotSpotProxyInHotSpot(builder, elementVariable);
                        builder.lineStart().invoke(segmentVar, "setAtIndex", longLayout, arrayIndexVariable, borrowedHandle).lineEnd(";");
                    }
                    builder.dedent();
                    builder.line("}");
                }
                builder.dedent();
                builder.line("} else {");
                builder.indent();
                CodeBuilder nullSegment = new CodeBuilder(builder).memberSelect(typeCache.memorySegment, "NULL", false);
                builder.lineStart().write(segmentVar).write(" = ").write(nullSegment.build()).lineEnd(";");
                if (arrayLengthParameter == null) {
                    builder.lineStart().write(lenSnippet).write(" = 0").lineEnd(";");
                }
                builder.dedent();
                builder.line("}");
            }
        }

        private static final class PeerReferenceSnippet extends HotSpotToNativePanamaMarshallerSnippet {

            PeerReferenceSnippet(HotSpotToNativePanamaServiceGenerator generator, MarshallerData marshallerData) {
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
            void marshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter,
                            CharSequence arenaVar, CharSequence binaryOutputVar) {
                CharSequence handle = marshallPeerInHotSpot(builder, formalParameter);
                builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(handleLocal(formalParameter)).write(" = ").write(handle).lineEnd(";");
            }

            @Override
            void unmarshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter, CharSequence isolateVar, CharSequence binaryInputVar) {
                CharSequence proxy = unmarshallPeerInNative(builder, parameterType, formalParameter, isolateVar);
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
                CharSequence snippet = marshallPeerInNative(builder, result);
                builder.lineStart().write(types.getPrimitiveType(TypeKind.LONG)).space().write(marshalledResult).write(" = ").write(snippet).lineEnd(";");
                return marshalledResult;
            }

            @Override
            CharSequence unmarshallResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar) {
                CharSequence useResultVar;
                if (existingMethodResultVar == null) {
                    builder.lineStart().write(type).space();
                    useResultVar = HOTSPOT_RESULT_VARIABLE;
                } else {
                    builder.lineStart();
                    useResultVar = existingMethodResultVar;
                }
                CharSequence proxy = unmarshallPeerInHotSpot(builder, type, endPointResult, isolateVar);
                builder.write(useResultVar).write(" = ").write(proxy).lineEnd(";");
                return useResultVar;
            }

            private CharSequence marshallPeerInNative(CodeBuilder builder, CharSequence result) {
                if (marshallerData.sameDirection) {
                    return new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "create", result).build();
                } else {
                    CharSequence value = new CodeBuilder(builder).cast(typeCache.panamaHSPeer, result, true).build();
                    return new CodeBuilder(builder).invoke(value, "getHandle").build();
                }
            }

            private CharSequence marshallPeerInHotSpot(CodeBuilder builder, CharSequence result) {
                if (marshallerData.sameDirection) {
                    CodeBuilder value = new CodeBuilder(builder).cast(typeCache.panamaNativePeer, result, true);
                    return new CodeBuilder(builder).invoke(value.build(), "getHandle").build();
                } else {
                    return new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "create", result).build();
                }
            }

            private CharSequence unmarshallPeerInNative(CodeBuilder builder, TypeMirror paramterType, CharSequence formalParameter, CharSequence isolateVar) {
                if (marshallerData.sameDirection) {
                    CharSequence typeLiteral = new CodeBuilder(builder).classLiteral(paramterType).build();
                    return new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "resolve", handleLocal(formalParameter), typeLiteral).build();
                } else {
                    return new CodeBuilder(builder).invokeStatic(typeCache.peer, "create", isolateVar, handleLocal(formalParameter)).build();
                }
            }

            private CharSequence unmarshallPeerInHotSpot(CodeBuilder builder, TypeMirror returnType, CharSequence result, CharSequence isolateVar) {
                if (marshallerData.sameDirection) {
                    return new CodeBuilder(builder).invokeStatic(typeCache.peer, "create", isolateVar, result).build();
                } else {
                    CharSequence typeLiteral = new CodeBuilder(builder).classLiteral(returnType).build();
                    return new CodeBuilder(builder).invokeStatic(typeCache.referenceHandles, "resolve", result, typeLiteral).build();
                }
            }

            @Override
            void writeResult(CodeBuilder builder, TypeMirror type, CharSequence result, CharSequence marshalledOutputVar) {
                builder.lineStart().invoke(marshalledOutputVar, "writeLong", marshallPeerInNative(builder, result));
            }

            @Override
            CharSequence readResult(CodeBuilder builder, TypeMirror type, CharSequence endPointResult, CharSequence existingMethodResultVar, CharSequence isolateVar, CharSequence marshalledInputVar) {
                CharSequence useResultVar;
                if (existingMethodResultVar == null) {
                    builder.lineStart().write(type).space();
                    useResultVar = HOTSPOT_RESULT_VARIABLE;
                } else {
                    builder.lineStart();
                    useResultVar = existingMethodResultVar;
                }
                CodeBuilder handle = new CodeBuilder(builder).invoke(marshalledInputVar, "readLong");
                CharSequence proxy = unmarshallPeerInHotSpot(builder, type, handle.build(), isolateVar);
                builder.write(useResultVar).write(" = ").write(proxy).lineEnd(";");
                return useResultVar;
            }
        }

        private static final class CustomSnippet extends HotSpotToNativePanamaMarshallerSnippet {

            CustomSnippet(HotSpotToNativePanamaServiceGenerator generator, MarshallerData marshallerData) {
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
            void marshallParameter(CodeBuilder builder, TypeMirror parameterType, CharSequence formalParameter,
                            CharSequence arenaVar, CharSequence binaryOutputVar) {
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
                CharSequence useResultVar = existingMethodResultVar != null ? existingMethodResultVar : HOTSPOT_RESULT_VARIABLE;
                readCustomObject(builder, type, useResultVar, isolateVar, marshalledInputVar, existingMethodResultVar == null);
                return useResultVar;
            }
        }
    }
}
