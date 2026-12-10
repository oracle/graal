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

import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.graalvm.nativebridge.processor.AbstractBridgeParser.DefinitionData;
import org.graalvm.nativebridge.processor.AbstractFactoryParser.FactoryDefinitionData;
import org.graalvm.nativebridge.processor.HotSpotToNativePanamaFactoryParser.HotSpotToNativePanamaFactoryDefinitionData;

final class HotSpotToNativePanamaFactoryGenerator extends AbstractHotSpotToNativeFactoryGenerator {

    static final String PANAMA_FACTORY_METHOD_NAME = "createPanama";
    static final String ENDPOINT_HANDLES = "PANAMA_ENDPOINT_HANDLES";
    static final String ENDPOINT_HANDLES_METHOD = "panamaEndPointHandles";
    static final String START_POINT = "PanamaFactoryStartPoint";
    static final String END_POINT = "HSToNativePanamaFactoryEndPoint";
    private static final String THROWABLE_MARSHALLER = "THROWABLE_MARSHALLER";
    private static final String CREATE_ISOLATE = "CREATE_ISOLATE";
    private static final String GET_ISOLATE = "GET_ISOLATE";
    private static final String ATTACH_ISOLATE = "ATTACH_ISOLATE";
    private static final String INIT_ISOLATE = "INITIALIZE_ISOLATE";
    private static final String DETACH_ISOLATE = "DETACH_ISOLATE";
    private static final String TEAR_DOWN_ISOLATE = "TEAR_DOWN_ISOLATE";
    private static final String RELEASE_HANDLE = "RELEASE_HANDLE";

    private final String startPointName;
    private final String endPointName;
    private HotSpotToNativePanamaFactoryDefinitionData otherDefinition;

    HotSpotToNativePanamaFactoryGenerator(AbstractBridgeParser parser,
                    HotSpotToNativePanamaFactoryDefinitionData definitionData,
                    PanamaTypeCache typeCache,
                    String startPointName,
                    String endPointName) {
        super(parser, definitionData, typeCache);
        this.startPointName = startPointName;
        this.endPointName = endPointName;
    }

    @Override
    HotSpotToNativePanamaFactoryDefinitionData getDefinition() {
        return (HotSpotToNativePanamaFactoryDefinitionData) super.getDefinition();
    }

    @Override
    AbstractFactoryParser getParser() {
        return (AbstractFactoryParser) super.getParser();
    }

    @Override
    PanamaTypeCache getTypeCache() {
        return (PanamaTypeCache) super.getTypeCache();
    }

    @Override
    void configureMultipleDefinitions(List<DefinitionData> otherDefinitions) {
        otherDefinition = otherDefinitions.stream().map(d -> d.as(HotSpotToNativePanamaFactoryDefinitionData.class)).filter(Objects::nonNull).findFirst().orElse(null);
        boolean otherGeneratesServiceIds = otherDefinitions.stream().anyMatch((d) -> d instanceof FactoryDefinitionData fd && fd.shouldGenerateServiceIds());
        if (otherGeneratesServiceIds) {
            getDefinition().generateServiceIds = false;
        }
    }

    @Override
    void generateFields(CodeBuilder builder, CharSequence targetClassSimpleName) {
        HotSpotToNativePanamaFactoryDefinitionData definition = getDefinition();
        PanamaTypeCache typeCache = getTypeCache();
        DeclaredType throwableMarshaller = types.getDeclaredType((TypeElement) typeCache.binaryMarshaller.asElement(), typeCache.throwable);
        CodeBuilder marshallerConfig = new CodeBuilder(builder).invokeStatic(definition.marshallerConfig, "getInstance");
        CodeBuilder throwableClz = new CodeBuilder(builder).classLiteral(typeCache.throwable);
        builder.lineEnd("");
        builder.lineStart().writeModifiers(Set.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)).//
                        space().write(throwableMarshaller).space().write(THROWABLE_MARSHALLER).write(" = ").//
                        invoke(marshallerConfig.build(), "lookupMarshaller", throwableClz.build()).lineEnd(";");
    }

    @Override
    void generateAPI(CodeBuilder builder, CharSequence targetClassSimpleName) {
    }

    @Override
    void generateImpl(CodeBuilder builder, CharSequence targetClassSimpleName) {
        generateFactoryClassesToInitializeIsolate(builder, targetClassSimpleName, true);
        if (otherDefinition == null) {
            /*
             * When both GenerateHotSpotToNativeFactory and GenerateNativeToNativeFactory annotations
             * are used the createPanama method must be generated by NativeToNative generator.
             */
            builder.lineEnd("");
            PanamaIsolateHandlerSnippet snippet = PanamaIsolateHandlerSnippet.single(END_POINT, getTypeCache(), types, getDefinition());
            generateStartPointFactory(builder, targetClassSimpleName, snippet);
        }
    }

    void generateFactoryClassesToInitializeIsolate(CodeBuilder builder, CharSequence targetClassSimpleName, boolean completeDefinition) {
        HotSpotToNativePanamaFactoryDefinitionData definition = getDefinition();
        if (definition.generateServiceIds) {
            builder.lineEnd("");
            generateServiceIds(builder, null, definition.services);
        }
        if (completeDefinition) {
            builder.lineEnd("");
            generateEndPointHandles(builder);
            builder.lineEnd("");
            generateStartPoint(builder);
        }
        builder.lineEnd("");
        generateEndPoint(builder, targetClassSimpleName, completeDefinition);
    }

    private void generateEndPointHandles(CodeBuilder builder) {
        HotSpotToNativePanamaFactoryDefinitionData definition = getDefinition();
        AbstractFactoryParser parser = getParser();
        PanamaTypeCache typeCache = getTypeCache();
        CharSequence serviceIdVar = "serviceId";
        List<CodeBuilder.Parameter> params = List.of(CodeBuilder.newParameter(types.getPrimitiveType(TypeKind.INT), serviceIdVar));
        builder.methodStart(Set.of(Modifier.STATIC), ENDPOINT_HANDLES_METHOD, types.getArrayType(typeCache.methodHandle), params, List.of());
        builder.indent();
        List<CharSequence> cases = new ArrayList<>();
        int index = 1;
        for (DeclaredType service : definition.services) {
            CharSequence targetClass;
            if (parser.hasBridgeAnnotation(service.asElement(), typeCache.generateNativeToHSBridge, definition.annotatedType)) {
                targetClass = new CodeBuilder(builder).write(service).write("Gen").build();
            } else if (parser.isHandWritten(service.asElement())) {
                targetClass = new CodeBuilder(builder).write(service).build();
            } else {
                targetClass = null;
            }
            if (targetClass != null) {
                cases.add(new CodeBuilder(builder).write("case ").write(Integer.toString(index)).write(" -> ").invoke(targetClass, ENDPOINT_HANDLES_METHOD).write(";").build());
            }
            index++;
        }
        CharSequence message = "\"No native-to-HotSpot end points for service \" + " + serviceIdVar + " + '.'";
        CharSequence throwUnknownService = new CodeBuilder(builder).write("throw ").newInstance(typeCache.illegalArgumentException, message).write(";").build();
        if (cases.isEmpty()) {
            builder.line(throwUnknownService);
        } else {
            builder.lineStart("return switch (").write(serviceIdVar).lineEnd(") {");
            builder.indent();
            for (CharSequence c : cases) {
                builder.line(c);
            }
            builder.lineStart("default -> ").write(throwUnknownService).lineEnd("");
            builder.dedent();
            builder.line("};");
        }
        builder.dedent();
        builder.line("}");
    }

    private static boolean needsDefaultLifecycle(HotSpotToNativePanamaFactoryDefinitionData definition, HotSpotToNativePanamaFactoryDefinitionData other) {
        return definition.nativeIsolateHandler == null || (other != null && other.nativeIsolateHandler == null);
    }

    private void generateStartPoint(CodeBuilder builder) {
        PanamaTypeCache typeCache = getTypeCache();
        boolean needsDefaultLifecycle = needsDefaultLifecycle(getDefinition(), otherDefinition);
        builder.lineStart().annotation(typeCache.suppressWarnings, "restricted").lineEnd("");
        builder.classStart(Set.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL), startPointName, null, List.of());
        builder.indent();
        builder.lineEnd("");
        if (needsDefaultLifecycle) {
            generateMethodHandleField(builder, CREATE_ISOLATE);
        }
        generateMethodHandleField(builder, GET_ISOLATE);
        generateMethodHandleField(builder, ATTACH_ISOLATE);
        generateMethodHandleField(builder, INIT_ISOLATE);
        generateMethodHandleField(builder, DETACH_ISOLATE);
        if (needsDefaultLifecycle) {
            generateMethodHandleField(builder, TEAR_DOWN_ISOLATE);
        }
        generateMethodHandleField(builder, RELEASE_HANDLE);
        builder.lineEnd("");
        builder.line("static {");
        builder.indent();
        CharSequence linker = "linker";
        builder.lineStart().write(typeCache.linker).space().write(linker).write(" = ").invokeStatic(typeCache.linker, "nativeLinker").lineEnd(";");
        TypeMirror jlong = types.getPrimitiveType(TypeKind.LONG);
        TypeMirror jint = types.getPrimitiveType(TypeKind.INT);
        TypeMirror addr = typeCache.memorySegment;
        if (needsDefaultLifecycle) {
            generateMethodHandleInit(builder, linker, CREATE_ISOLATE, jlong);
        }
        generateMethodHandleInit(builder, linker, GET_ISOLATE, jlong, jlong);
        generateMethodHandleInit(builder, linker, ATTACH_ISOLATE, jlong, jlong);
        generateMethodHandleInit(builder, linker, INIT_ISOLATE, jlong, jlong, addr, addr, addr, jint);
        generateMethodHandleInit(builder, linker, DETACH_ISOLATE, jint, jlong);
        if (needsDefaultLifecycle) {
            generateMethodHandleInit(builder, linker, TEAR_DOWN_ISOLATE, jint, jlong);
        }
        generateMethodHandleInit(builder, linker, RELEASE_HANDLE, jint, jlong, jlong);
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.line("}");
    }

    private void generateMethodHandleField(CodeBuilder builder, String fieldName) {
        PanamaTypeCache typeCache = getTypeCache();
        builder.lineStart().writeModifiers(Set.of(Modifier.STATIC, Modifier.FINAL)).space().write(typeCache.methodHandle).space().write(fieldName).lineEnd(";");
    }

    private void generateMethodHandleInit(CodeBuilder builder, CharSequence linker, CharSequence fieldName, TypeMirror returnType, TypeMirror... parameterTypes) {
        PanamaTypeCache typeCache = getTypeCache();
        Deque<CharSequence> parameters = new ArrayDeque<>();
        for (TypeMirror parameterType : parameterTypes) {
            parameters.addLast(new CodeBuilder(builder).memberSelect(typeCache.valueLayout, layoutFor(parameterType), false).build());
        }
        CodeBuilder fncDescriptor;
        if (returnType.getKind() == TypeKind.VOID) {
            fncDescriptor = new CodeBuilder(builder).invokeStatic(typeCache.functionDescriptor, "ofVoid", parameters.toArray(new CharSequence[0]));
        } else {
            parameters.addFirst(new CodeBuilder(builder).memberSelect(typeCache.valueLayout, layoutFor(returnType), false).build());
            fncDescriptor = new CodeBuilder(builder).invokeStatic(typeCache.functionDescriptor, "of", parameters.toArray(new CharSequence[0]));
        }
        builder.lineStart().write(fieldName).write(" = ").invoke(linker, "downcallHandle", fncDescriptor.build()).lineEnd(";");
    }

    private String layoutFor(TypeMirror type) {
        return switch (type.getKind()) {
            case LONG -> "JAVA_LONG";
            case INT -> "JAVA_INT";
            case DECLARED -> {
                if (types.isSameType(type, getTypeCache().memorySegment)) {
                    yield "ADDRESS";
                } else {
                    throw new IllegalArgumentException("Unsupported type: " + type);
                }
            }
            default -> throw new IllegalArgumentException("Unsupported type: " + type);
        };
    }

    private void generateEndPoint(CodeBuilder builder, CharSequence targetClassSimpleName, boolean completeDefinition) {
        PanamaTypeCache typeCache = getTypeCache();
        HotSpotToNativePanamaFactoryDefinitionData definition = getDefinition();
        TypeMirror longType = types.getPrimitiveType(TypeKind.LONG);
        TypeMirror intType = types.getPrimitiveType(TypeKind.INT);
        CodeBuilder.Parameter isolateThreadParameter = CodeBuilder.newParameter(longType, "isolateThread", new CodeBuilder(builder).annotation(getTypeCache().isolateThreadContext, null).build());
        CodeBuilder.Parameter isolateParameter = CodeBuilder.newParameter(longType, "isolate", new CodeBuilder(builder).annotation(getTypeCache().isolateContext, null).build());
        String packageName = Utilities.getEnclosingPackageElement(definition.annotatedElement).getQualifiedName().toString();
        String className = targetClassSimpleName + "$" + endPointName;
        String symbolBase = String.format("Panama_%s_%s_", Utilities.cSymbol(packageName), Utilities.cSymbol(className));

        builder.lineStart().annotation(getTypeCache().suppressWarnings, "unused").lineEnd("");
        builder.classStart(Set.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL), endPointName, null, List.of());
        builder.indent();
        builder.lineEnd("");

        if (completeDefinition) {
            if (needsDefaultLifecycle(definition, otherDefinition)) {
                generateCEntryPointAnnotation(builder, symbolBase + "createIsolate", "CREATE_ISOLATE");
                builder.methodStart(Set.of(Modifier.STATIC, Modifier.NATIVE), "createIsolate", longType, List.of(), List.of());
                builder.lineEnd("");
            }

            generateCEntryPointAnnotation(builder, symbolBase + "getIsolate", "GET_ISOLATE");
            builder.methodStart(Set.of(Modifier.STATIC, Modifier.NATIVE), "getIsolate", longType, List.of(isolateThreadParameter), List.of());
            builder.lineEnd("");

            generateCEntryPointAnnotation(builder, symbolBase + "attachIsolate", "ATTACH_THREAD");
            builder.methodStart(Set.of(Modifier.STATIC, Modifier.NATIVE), "attachIsolate", longType, List.of(isolateParameter), List.of());
            builder.lineEnd("");
        }

        generateCEntryPointAnnotation(builder, symbolBase + "initializeIsolate", null);
        CodeBuilder.Parameter hostLookupMethodHandlesAddress = CodeBuilder.newParameter(longType, "hostLookupMethodHandlesAddress");
        CodeBuilder.Parameter setPendingExceptionAddress = CodeBuilder.newParameter(longType, "setPendingExceptionAddress");
        CodeBuilder.Parameter releaseObjectHandleAddress = CodeBuilder.newParameter(longType, "releaseObjectHandleAddress");
        CodeBuilder.Parameter stackProbeRequired = CodeBuilder.newParameter(intType, "stackProbeRequired");
        List<CodeBuilder.Parameter> parameters = List.of(isolateThreadParameter,
                        hostLookupMethodHandlesAddress,
                        setPendingExceptionAddress,
                        releaseObjectHandleAddress,
                        stackProbeRequired);
        builder.methodStart(Set.of(Modifier.STATIC), "initializeIsolate", longType, parameters, List.of());
        builder.indent();
        builder.line("try {");
        builder.indent();
        CodeBuilder hostLookupMethodHandlesSegment = new CodeBuilder(builder).invokeStatic(typeCache.memorySegment, "ofAddress", hostLookupMethodHandlesAddress.name);
        CodeBuilder setPendingExceptionSegment = new CodeBuilder(builder).invokeStatic(typeCache.memorySegment, "ofAddress", setPendingExceptionAddress.name);
        CodeBuilder releaseObjectHandleSegment = new CodeBuilder(builder).invokeStatic(typeCache.memorySegment, "ofAddress", releaseObjectHandleAddress.name);
        CharSequence hostAccess = new CodeBuilder(builder).newInstance(typeCache.panamaHostAccess, THROWABLE_MARSHALLER,
                        hostLookupMethodHandlesSegment.build(), setPendingExceptionSegment.build(), releaseObjectHandleSegment.build(),
                        stackProbeRequired.name + " != 0").build();
        builder.lineStart().invokeStatic(typeCache.panamaHSIsolate, "create", hostAccess).lineEnd(";");
        CharSequence object = createCustomObject(builder, types, definition.implementation, List.of(), List.of());
        builder.lineStart("return ").invokeStatic(getTypeCache().referenceHandles, "create", object).lineEnd(";");
        builder.dedent();
        builder.lineStart("} catch (").write(getTypeCache().throwable).space().write("throwable").lineEnd(") {");
        builder.indent();
        builder.line("return 0;");
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.line("}");

        if (completeDefinition) {
            builder.lineEnd("");
            generateCEntryPointAnnotation(builder, symbolBase + "detachIsolate", "DETACH_THREAD");
            builder.methodStart(Set.of(Modifier.STATIC, Modifier.NATIVE), "detachIsolate", intType, List.of(isolateThreadParameter), List.of());
            builder.lineEnd("");

            if (needsDefaultLifecycle(definition, otherDefinition)) {
                generateCEntryPointAnnotation(builder, symbolBase + "tearDownIsolate", "TEAR_DOWN_ISOLATE");
                builder.methodStart(Set.of(Modifier.STATIC, Modifier.NATIVE), "tearDownIsolate", intType, List.of(isolateThreadParameter), List.of());
                builder.lineEnd("");
            }

            CodeBuilder.Parameter handleParameter = CodeBuilder.newParameter(longType, "handle");
            generateCEntryPointAnnotation(builder, symbolBase + "releaseObjectHandle", null);
            builder.methodStart(Set.of(Modifier.STATIC), "releaseObjectHandle", intType, List.of(isolateThreadParameter, handleParameter), List.of());
            builder.indent();
            builder.line("try {");
            builder.indent();
            builder.lineStart().invokeStatic(getTypeCache().referenceHandles, "remove", handleParameter.name).lineEnd(";");
            builder.line("return 0;");
            builder.dedent();
            builder.lineStart("} catch (").write(getTypeCache().throwable).space().write("throwable").lineEnd(") {");
            builder.indent();
            builder.line("return -1;");
            builder.dedent();
            builder.line("}");
            builder.dedent();
            builder.line("}");
        }

        builder.dedent();
        builder.line("}");
    }

    void generateStartPointFactory(CodeBuilder builder, CharSequence targetClassSimpleName, PanamaIsolateHandlerSnippet isolateHandlerSnippet) {
        PanamaTypeCache typeCache = getTypeCache();
        HotSpotToNativePanamaFactoryDefinitionData definition = getDefinition();
        CharSequence configVar = "config";
        CharSequence arenaVar = "arena";
        CharSequence providedLookupVar = "providedLookup";
        CharSequence lookupVar = "lookup";
        CharSequence createIsolateVar = "createIsolate";
        CharSequence getIsolateVar = "getIsolate";
        CharSequence attachIsolateVar = "attachIsolate";
        CharSequence initializeIsolateVar = "initializeIsolate";
        CharSequence detachIsolateVar = "detachIsolate";
        CharSequence tearDownIsolateVar = "tearDownIsolate";
        CharSequence releaseObjectHandleVar = "releaseObjectHandle";
        CharSequence lookupEndPointStubVar = "lookupEndPointStub";
        CharSequence setIsolatePendingExceptionStubVar = "setIsolatePendingExceptionStub";
        CharSequence releaseObjectHandleStubVar = "releaseObjectHandleStub";
        CharSequence stackProbeRequiredVar = "stackProbeRequired";
        CharSequence isolateAddressVar = "isolateAddress";
        CharSequence isolateThreadAddrVar = "isolateThreadAddress";
        CharSequence handleVar = "handle";
        CharSequence attachIsolateCallbackVar = "attachIsolateCallback";
        CharSequence detachIsolateCallbackVar = "detachIsolateCallback";
        CharSequence tearDownIsolateCallbackVar = "tearDownIsolateCallback";
        CharSequence rawTearDownIsolateCallbackVar = "rawTearDownIsolateCallback";
        CharSequence tearDownForCleanupVar = "tearDownForCleanup";
        CharSequence releaseHandleCallbackVar = "releaseHandleCallback";
        CharSequence nativeIsolateVar = "nativeIsolate";
        CharSequence nativeIsolateThreadVar = "nativeIsolateThread";
        CharSequence exceptionVar = "exception";
        CharSequence cleanupExceptionVar = "cleanupException";
        CharSequence initialServiceVar = "initialService";
        CharSequence nativeIsolateHandlerVar = "nativeIsolateHandler";

        TypeMirror jint = types.getPrimitiveType(TypeKind.INT);
        TypeMirror jlong = types.getPrimitiveType(TypeKind.LONG);

        String packageName = Utilities.getEnclosingPackageElement(definition.annotatedElement).getQualifiedName().toString();
        String className = targetClassSimpleName + "$" + isolateHandlerSnippet.defaultFactoryEndPointName;
        String symbolBase = String.format("Panama_%s_%s_", Utilities.cSymbol(packageName), Utilities.cSymbol(className));
        boolean needsDefaultLifecycle = needsDefaultLifecycle(isolateHandlerSnippet.defaultDefinition, isolateHandlerSnippet.nativeDefinitionOverride);
        builder.lineStart().annotation(typeCache.suppressWarnings, "restricted").lineEnd("");
        builder.methodStart(Set.of(Modifier.PRIVATE, Modifier.STATIC), PANAMA_FACTORY_METHOD_NAME, definition.initialService,
                        List.of(CodeBuilder.newParameter(typeCache.panamaNativeIsolateConfig, configVar)), List.of(typeCache.isolateCreateException));
        builder.indent();
        CharSequence isolateHandlerInstance = isolateHandlerSnippet.newIsolateHandler(builder, configVar);
        if (isolateHandlerInstance != null) {
            builder.lineStart().write(typeCache.panamaNativeIsolateHandler).space().write(nativeIsolateHandlerVar).write(" = ").write(isolateHandlerInstance).lineEnd(";");
        }
        builder.lineStart().write(typeCache.panamaNativeIsolate).space().write(nativeIsolateVar).lineEnd(" = null;");
        builder.lineStart().write(jlong).space().write(isolateThreadAddrVar).lineEnd(" = 0L;");
        builder.lineStart().write(jlong).space().write(isolateAddressVar).lineEnd(" = 0L;");
        builder.lineStart().write(typeCache.longBinaryOperator).space().write(tearDownForCleanupVar).lineEnd(" = null;");
        builder.lineStart().write(typeCache.arena).space().write(arenaVar).write(" = ").invokeStatic(typeCache.arena, "ofShared").lineEnd(";");
        builder.line("try {");
        builder.indent();
        builder.lineStart().write(typeCache.symbolLookup).space().write(providedLookupVar).write(" = ").invoke(configVar, "getLibraryLookup").lineEnd(";");
        CodeBuilder getLibrary = new CodeBuilder(builder).invoke(configVar, "getIsolateLibrary");
        builder.lineStart().write(typeCache.symbolLookup).space().write(lookupVar).write(" = ").write(providedLookupVar).write(" != null ? ").//
                        write(providedLookupVar).write(" : ").//
                        invokeStatic(typeCache.symbolLookup, "libraryLookup", getLibrary.build(), arenaVar).lineEnd(";");
        if (needsDefaultLifecycle) {
            generateSymbolLookup(builder, lookupVar, symbolBase, createIsolateVar);
        }
        generateSymbolLookup(builder, lookupVar, symbolBase, getIsolateVar);
        generateSymbolLookup(builder, lookupVar, symbolBase, attachIsolateVar);
        builder.lineStart().write(typeCache.memorySegment).space().write(initializeIsolateVar).write(" = ").write(isolateHandlerSnippet.lookupInitializeIsolateSymbol(builder, targetClassSimpleName,
                        lookupVar)).lineEnd(";");
        generateSymbolLookup(builder, lookupVar, symbolBase, detachIsolateVar);
        if (needsDefaultLifecycle) {
            generateSymbolLookup(builder, lookupVar, symbolBase, tearDownIsolateVar);
        }
        generateSymbolLookup(builder, lookupVar, symbolBase, releaseObjectHandleVar);
        builder.lineStart().write(typeCache.memorySegment).space().write(lookupEndPointStubVar).write(" = ").invokeStatic(typeCache.panamaHostAccess, "lookupEndPointsStub", arenaVar).lineEnd(";");
        builder.lineStart().write(typeCache.memorySegment).space().write(setIsolatePendingExceptionStubVar).write(" = ").invokeStatic(typeCache.panamaHostAccess, "setIsolatePendingExceptionStub",
                        arenaVar).lineEnd(";");
        builder.lineStart().write(typeCache.memorySegment).space().write(releaseObjectHandleStubVar).write(" = ").invokeStatic(typeCache.panamaHostAccess, "releaseObjectHandleStub", arenaVar).lineEnd(
                        ";");
        builder.lineStart().write(jint).space().write(stackProbeRequiredVar).write(" = ").invokeStatic(typeCache.panamaHostAccess, "isUpcallStackProbeRequired").write(" ? 1 : 0").lineEnd(";");
        builder.lineStart().write(typeCache.longUnaryOperator).space().write(attachIsolateCallbackVar).lineEnd(" = (ia) -> {");
        builder.indent();
        builder.line("try {");
        builder.indent();
        CodeBuilder selectHandle = new CodeBuilder(builder).memberSelect(isolateHandlerSnippet.defaultStartPointName(), ATTACH_ISOLATE, false);
        CodeBuilder callHandle = new CodeBuilder(builder).invoke(selectHandle.build(), "invokeExact", attachIsolateVar, "ia");
        builder.lineStart("return ").cast(jlong, callHandle.build()).lineEnd(";");
        builder.dedent();
        generateRethrowMethodHandleExceptions(builder, typeCache);
        builder.dedent();
        builder.line("};");

        builder.lineStart().write(typeCache.longUnaryOperator).space().write(detachIsolateCallbackVar).lineEnd(" = (ita) -> {");
        builder.indent();
        builder.line("try {");
        builder.indent();
        selectHandle = new CodeBuilder(builder).memberSelect(isolateHandlerSnippet.defaultStartPointName(), DETACH_ISOLATE, false);
        callHandle = new CodeBuilder(builder).invoke(selectHandle.build(), "invokeExact", detachIsolateVar, "ita");
        builder.lineStart("return ").cast(jint, callHandle.build()).lineEnd(";");
        builder.dedent();
        generateRethrowMethodHandleExceptions(builder, typeCache);
        builder.dedent();
        builder.line("};");

        isolateHandlerSnippet.generateRawTearDownHandler(builder, rawTearDownIsolateCallbackVar, nativeIsolateHandlerVar, lookupVar, tearDownIsolateVar);
        builder.lineStart().write(tearDownForCleanupVar).write(" = ").write(rawTearDownIsolateCallbackVar).lineEnd(";");
        builder.lineStart().write(typeCache.longBinaryOperator).space().write(tearDownIsolateCallbackVar).lineEnd(" = (ia, ita) -> {");
        builder.indent();
        CharSequence resVar = "res";
        builder.lineStart().write(jlong).space().write(resVar).write(" = ").invoke(rawTearDownIsolateCallbackVar, "applyAsLong", "ia", "ita").lineEnd(";");
        generateArenaClose(builder, arenaVar, resVar);
        builder.lineStart("return ").write(resVar).lineEnd(";");
        builder.dedent();
        builder.line("};");

        builder.lineStart().write(typeCache.longBinaryOperator).space().write(releaseHandleCallbackVar).lineEnd(" = (ita, h) -> {");
        builder.indent();
        builder.line("try {");
        builder.indent();
        selectHandle = new CodeBuilder(builder).memberSelect(isolateHandlerSnippet.defaultStartPointName(), RELEASE_HANDLE, false);
        callHandle = new CodeBuilder(builder).invoke(selectHandle.build(), "invokeExact", releaseObjectHandleVar, "ita", "h");
        builder.lineStart("return ").cast(jint, callHandle.build()).lineEnd(";");
        builder.dedent();
        generateRethrowMethodHandleExceptions(builder, typeCache);
        builder.dedent();
        builder.line("};");
        isolateHandlerSnippet.generateCreateIsolate(builder, isolateThreadAddrVar, nativeIsolateHandlerVar, lookupVar, configVar, createIsolateVar);
        builder.lineStart("if (").write(isolateThreadAddrVar).write(" == 0L").lineEnd(") {");
        builder.indent();
        builder.lineStart("throw ").newInstance(typeCache.isolateCreateException, "\"Failed to create an isolate\"").lineEnd(";");
        builder.dedent();
        builder.line("}");
        builder.line("try {");
        builder.indent();
        selectHandle = new CodeBuilder(builder).memberSelect(isolateHandlerSnippet.defaultStartPointName(), GET_ISOLATE, false);
        callHandle = new CodeBuilder(builder).invoke(selectHandle.build(), "invokeExact", getIsolateVar, isolateThreadAddrVar);
        builder.lineStart().write(isolateAddressVar).write(" = ").cast(jlong, callHandle.build()).lineEnd(";");
        builder.dedent();
        generateRethrowMethodHandleExceptions(builder, typeCache);
        builder.lineStart("if (").write(isolateAddressVar).write(" == 0L").lineEnd(") {");
        builder.indent();
        builder.lineStart("throw ").newInstance(typeCache.isolateCreateException, "\"Failed to create an isolate\"").lineEnd(";");
        builder.dedent();
        builder.line("}");
        CharSequence endPointHandlesFunction = new CodeBuilder(builder).write(targetClassSimpleName).write("::").write(ENDPOINT_HANDLES_METHOD).build();
        CharSequence accessFactory = new CodeBuilder(builder).write("isolate -> ").newInstance(typeCache.panamaIsolateAccess, "isolate", arenaVar, lookupVar, endPointHandlesFunction,
                        THROWABLE_MARSHALLER).build();
        builder.lineStart().write(nativeIsolateVar).write(" = ").invokeStatic(typeCache.panamaNativeIsolate, "create",
                        isolateAddressVar, configVar, THROWABLE_MARSHALLER, attachIsolateCallbackVar, detachIsolateCallbackVar, tearDownIsolateCallbackVar, releaseHandleCallbackVar,
                        accessFactory).lineEnd(";");
        builder.lineStart().write(typeCache.panamaNativeIsolateThread).space().write(nativeIsolateThreadVar).write(" = ").invoke(nativeIsolateVar, "enter").lineEnd(";");
        builder.line("try {");
        builder.indent();
        builder.lineStart().write(jlong).space().write(handleVar).lineEnd(";");
        builder.line("try {");
        builder.indent();
        CodeBuilder getIsolateThreadId = new CodeBuilder(builder).invoke(nativeIsolateThreadVar, "getIsolateThreadId");
        selectHandle = new CodeBuilder(builder).memberSelect(isolateHandlerSnippet.defaultStartPointName(), INIT_ISOLATE, false);
        callHandle = new CodeBuilder(builder).invoke(selectHandle.build(), "invokeExact", initializeIsolateVar, getIsolateThreadId.build(), lookupEndPointStubVar, setIsolatePendingExceptionStubVar,
                        releaseObjectHandleStubVar, stackProbeRequiredVar);
        builder.lineStart().write(handleVar).write(" = ").cast(jlong, callHandle.build()).lineEnd(";");
        builder.dedent();
        generateRethrowMethodHandleExceptions(builder, typeCache);
        builder.lineStart("if (").write(handleVar).lineEnd(" == 0L) {");
        builder.indent();
        CodeBuilder exceptionMessage = new CodeBuilder(builder).stringLiteral("Failed to initialize an isolate 0x").write(" + ").invokeStatic(getTypeCache().boxedLong, "toHexString",
                        isolateAddressVar);
        builder.lineStart("throw ").newInstance(typeCache.isolateCreateException, exceptionMessage.build()).lineEnd(";");
        builder.dedent();
        builder.line("}");
        CodeBuilder peer = new CodeBuilder(builder).invokeStatic(getTypeCache().peer, "create", nativeIsolateVar, handleVar);
        builder.lineStart().write(definition.initialService).space().write(initialServiceVar).write(" = ").invoke(Utilities.getGenClassName(definition.initialService), "create",
                        peer.build()).lineEnd(";");
        builder.lineStart("return ").write(initialServiceVar).lineEnd(";");
        builder.dedent();
        builder.line("} finally {");
        builder.indent();
        builder.lineStart().invoke(nativeIsolateThreadVar, "leave").lineEnd(";");
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.lineStart("} catch (").write(typeCache.throwable).space().write(exceptionVar).lineEnd(") {");
        builder.indent();
        builder.line("try {");
        builder.indent();
        builder.lineStart("if (").write(nativeIsolateVar).lineEnd(" != null) {");
        builder.indent();
        builder.lineStart().invoke(nativeIsolateVar, "shutdown").lineEnd(";");
        builder.dedent();
        builder.lineStart("} else if (").write(isolateThreadAddrVar).write(" == 0L || ").invoke(tearDownForCleanupVar, "applyAsLong", isolateAddressVar, isolateThreadAddrVar).lineEnd(" == 0L) {");
        builder.indent();
        builder.lineStart().invoke(arenaVar, "close").lineEnd(";");
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.lineStart("} catch (").write(typeCache.throwable).space().write(cleanupExceptionVar).lineEnd(") {");
        builder.indent();
        builder.lineStart("if (").write(cleanupExceptionVar).write(" != ").write(exceptionVar).lineEnd(") {");
        builder.indent();
        builder.lineStart().invoke(exceptionVar, "addSuppressed", cleanupExceptionVar).lineEnd(";");
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.line("}");
        builder.lineStart("throw ").write(exceptionVar).lineEnd(";");
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.line("}");
    }

    private static void generateRethrowMethodHandleExceptions(CodeBuilder builder, PanamaTypeCache typeCache) {
        CharSequence errorVar = "exception";
        builder.lineStart("} catch (").write(typeCache.throwable).space().write(errorVar).lineEnd(") {");
        builder.indent();
        builder.lineStart("throw ").invokeStatic(typeCache.panamaUtil, "handleInvokeException", errorVar).lineEnd(";");
        builder.dedent();
        builder.line("}");
    }

    private void generateSymbolLookup(CodeBuilder builder, CharSequence lookupVariable, CharSequence symbolBase, CharSequence method) {
        PanamaTypeCache typeCache = getTypeCache();
        CodeBuilder sym = new CodeBuilder(builder).stringLiteral(symbolBase.toString() + method);
        builder.lineStart().write(typeCache.memorySegment).space().write(method).write(" = ").invokeStatic(typeCache.panamaUtil, "findSymbol", lookupVariable, sym.build()).lineEnd(";");
    }

    static boolean isCompatibleImplementation(Types types, HotSpotToNativePanamaFactoryDefinitionData configuration1, HotSpotToNativePanamaFactoryDefinitionData configuration2) {
        return types.isSameType(configuration1.implementation, configuration2.implementation) && isSameTypeOrNull(types, configuration1.centryPointPredicate, configuration2.centryPointPredicate);
    }

    private static boolean isSameTypeOrNull(Types types, TypeMirror t1, TypeMirror t2) {
        if (t1 != null && t2 != null) {
            return types.isSameType(t1, t2);
        }
        return t1 == null && t2 == null;
    }

    private static void generateArenaClose(CodeBuilder builder, CharSequence arena, CharSequence res) {
        builder.lineStart("if (").write(res).lineEnd(" == 0) {");
        builder.indent();
        builder.lineStart().invoke(arena, "close").lineEnd(";");
        builder.dedent();
        builder.line("}");
    }

    abstract static class PanamaIsolateHandlerSnippet extends IsolateHandlerSnippet {

        private final String defaultFactoryEndPointName;
        private final String nativeFactoryEndPointNameOverride;
        private final HotSpotToNativePanamaFactoryDefinitionData defaultDefinition;
        private final HotSpotToNativePanamaFactoryDefinitionData nativeDefinitionOverride;

        private PanamaIsolateHandlerSnippet(String defaultFactoryEndPointName,
                        String nativeFactoryEndPointNameOverride,
                        PanamaTypeCache typeCache, Types types,
                        HotSpotToNativePanamaFactoryDefinitionData defaultDefinition,
                        HotSpotToNativePanamaFactoryDefinitionData nativeDefinitionOverride) {
            super(START_POINT, typeCache, types);
            this.defaultFactoryEndPointName = defaultFactoryEndPointName;
            this.nativeFactoryEndPointNameOverride = nativeFactoryEndPointNameOverride;
            this.defaultDefinition = defaultDefinition;
            this.nativeDefinitionOverride = nativeDefinitionOverride;
        }

        DeclaredType defaultIsolateHandler() {
            return defaultDefinition.nativeIsolateHandler;
        }

        DeclaredType nativeIsolateHandlerOverride() {
            return nativeDefinitionOverride != null ? nativeDefinitionOverride.nativeIsolateHandler : null;
        }

        abstract void generateCreateIsolate(CodeBuilder builder, CharSequence isolateThreadAddrVar, CharSequence isolateHandler, CharSequence lookup, CharSequence config,
                        CharSequence createIsolate);

        abstract void generateRawTearDownHandler(CodeBuilder builder, CharSequence tearDownIsolateCallBackVariable,
                        CharSequence isolateHandler, CharSequence lookup, CharSequence tearDownIsolate);

        final CharSequence lookupInitializeIsolateSymbol(CodeBuilder builder, CharSequence targetClassSimpleName, CharSequence symbolLookup) {
            PanamaTypeCache panamaTypes = (PanamaTypeCache) typeCache;
            String packageName = Utilities.getEnclosingPackageElement(defaultDefinition.annotatedElement).getQualifiedName().toString();
            if (nativeDefinitionOverride == null || isCompatibleImplementation(types, defaultDefinition, nativeDefinitionOverride)) {
                String className = targetClassSimpleName + "$" + defaultFactoryEndPointName;
                CodeBuilder symbol = new CodeBuilder(builder).stringLiteral(String.format("Panama_%s_%s_initializeIsolate", Utilities.cSymbol(packageName), Utilities.cSymbol(className)));
                return new CodeBuilder(builder).invokeStatic(panamaTypes.panamaUtil, "findSymbol", symbolLookup, symbol.build()).build();
            } else {
                String className = targetClassSimpleName + "$" + defaultFactoryEndPointName;
                CodeBuilder symbol = new CodeBuilder(builder).stringLiteral(String.format("Panama_%s_%s_initializeIsolate", Utilities.cSymbol(packageName), Utilities.cSymbol(className)));
                CodeBuilder hsSymbol = new CodeBuilder(builder).invokeStatic(panamaTypes.panamaUtil, "findSymbol", symbolLookup, symbol.build());
                className = targetClassSimpleName + "$" + nativeFactoryEndPointNameOverride;
                symbol = new CodeBuilder(builder).stringLiteral(String.format("Panama_%s_%s_initializeIsolate", Utilities.cSymbol(packageName), Utilities.cSymbol(className)));
                CodeBuilder nativeSymbol = new CodeBuilder(builder).invokeStatic(panamaTypes.panamaUtil, "findSymbol", symbolLookup, symbol.build());
                return new CodeBuilder(builder).invokeStatic(panamaTypes.imageInfo, "inImageCode").write(" ? ").write(nativeSymbol.build()).write(" : ").write(hsSymbol.build()).build();
            }
        }

        final void generateDefaultCreateIsolate(CodeBuilder builder, CharSequence isolateThreadAddrVar, CharSequence createIsolate) {
            builder.line("try {");
            builder.indent();
            CodeBuilder selectHandle = new CodeBuilder(builder).memberSelect(defaultStartPointName(), CREATE_ISOLATE, false);
            CodeBuilder callHandle = new CodeBuilder(builder).invoke(selectHandle.build(), "invokeExact", createIsolate);
            builder.lineStart().write(isolateThreadAddrVar).write(" = ").cast(types.getPrimitiveType(TypeKind.LONG), callHandle.build()).lineEnd(";");
            builder.dedent();
            generateRethrowMethodHandleExceptions(builder, (PanamaTypeCache) typeCache);
        }

        final void generateDefaultTearDownIsolate(CodeBuilder builder, CharSequence resVar, CharSequence tearDownIsolate) {
            builder.line("try {");
            builder.indent();
            CodeBuilder selectHandle = new CodeBuilder(builder).memberSelect(defaultFactoryStartPointName, TEAR_DOWN_ISOLATE, false);
            CodeBuilder callHandle = new CodeBuilder(builder).invoke(selectHandle.build(), "invokeExact", tearDownIsolate, "ita");
            builder.lineStart(resVar).write(" = ").cast(types.getPrimitiveType(TypeKind.INT), callHandle.build()).lineEnd(";");
            builder.dedent();
            generateRethrowMethodHandleExceptions(builder, (PanamaTypeCache) typeCache);
        }

        static PanamaIsolateHandlerSnippet single(String endPoint,
                        PanamaTypeCache typeCache, Types types,
                        HotSpotToNativePanamaFactoryDefinitionData defaultDefinition) {
            return new Single(endPoint, endPoint, typeCache, types, defaultDefinition, null);
        }

        static PanamaIsolateHandlerSnippet composite(String nativeFactoryEndPointNameOverride,
                        PanamaTypeCache typeCache, Types types,
                        HotSpotToNativePanamaFactoryDefinitionData defaultDefinition,
                        HotSpotToNativePanamaFactoryDefinitionData nativeDefinitionOverride) {
            if (isCompatibleIsolateHandler(types, defaultDefinition.nativeIsolateHandler, nativeDefinitionOverride.nativeIsolateHandler)) {
                return new Single(END_POINT, nativeFactoryEndPointNameOverride, typeCache, types, defaultDefinition, nativeDefinitionOverride);
            } else {
                return new Composite(END_POINT, nativeFactoryEndPointNameOverride, typeCache, types, defaultDefinition, nativeDefinitionOverride);
            }
        }

        private static final class Single extends PanamaIsolateHandlerSnippet {

            private final PanamaTypeCache typeCache;

            private Single(String defaultFactoryEndPointName,
                            String nativeFactoryEndPointNameOverride,
                            PanamaTypeCache typeCache, Types types,
                            HotSpotToNativePanamaFactoryDefinitionData defaultDefinition,
                            HotSpotToNativePanamaFactoryDefinitionData nativeDefinitionOverride) {
                super(defaultFactoryEndPointName, nativeFactoryEndPointNameOverride, typeCache, types, defaultDefinition, nativeDefinitionOverride);
                this.typeCache = typeCache;
            }

            @Override
            CharSequence newIsolateHandler(CodeBuilder builder, CharSequence isolateConfigVar) {
                if (defaultIsolateHandler() != null) {
                    return newCustomIsolateHandler(builder, defaultIsolateHandler(), isolateConfigVar);
                } else {
                    return null;
                }
            }

            @Override
            void generateCreateIsolate(CodeBuilder builder, CharSequence isolateThreadAddrVar, CharSequence nativeIsolateHandler, CharSequence lookup,
                            CharSequence config, CharSequence createIsolate) {
                if (defaultIsolateHandler() != null) {
                    builder.lineStart().write(isolateThreadAddrVar).write(" = ").invoke(nativeIsolateHandler, "createIsolate", config, lookup).lineEnd(";");
                } else {
                    generateDefaultCreateIsolate(builder, isolateThreadAddrVar, createIsolate);
                }
            }

            @Override
            void generateRawTearDownHandler(CodeBuilder builder, CharSequence tearDownIsolateCallBackVariable,
                            CharSequence nativeIsolateHandler, CharSequence lookup, CharSequence tearDownIsolate) {
                TypeMirror jint = types.getPrimitiveType(TypeKind.INT);
                TypeMirror jlong = types.getPrimitiveType(TypeKind.LONG);
                CharSequence resVar = "res";
                builder.lineStart().write(typeCache.longBinaryOperator).space().write(tearDownIsolateCallBackVariable).write(" = (").annotation(typeCache.suppressWarnings, "unused").//
                                space().write(jlong).space().write("ia, ").write(jlong).space().lineEnd("ita) -> {");
                builder.indent();
                builder.lineStart("").write(jint).space().write(resVar).lineEnd(";");
                if (defaultIsolateHandler() == null) {
                    generateDefaultTearDownIsolate(builder, resVar, tearDownIsolate);
                } else {
                    builder.lineStart(resVar).write(" = ").invoke(nativeIsolateHandler, "tearDownIsolate", lookup, "ia", "ita").lineEnd(";");
                }
                builder.lineStart("return ").write(resVar).lineEnd(";");
                builder.dedent();
                builder.line("};");
            }
        }

        private static final class Composite extends PanamaIsolateHandlerSnippet {

            private final PanamaTypeCache typeCache;

            Composite(String defaultFactoryEndPointName,
                            String nativeFactoryEndPointNameOverride,
                            PanamaTypeCache typeCache, Types types,
                            HotSpotToNativePanamaFactoryDefinitionData defaultDefinition,
                            HotSpotToNativePanamaFactoryDefinitionData nativeDefinitionOverride) {
                super(defaultFactoryEndPointName, nativeFactoryEndPointNameOverride, typeCache, types, defaultDefinition, nativeDefinitionOverride);
                this.typeCache = typeCache;
            }

            @Override
            CharSequence newIsolateHandler(CodeBuilder builder, CharSequence isolateConfigVar) {
                if (defaultIsolateHandler() != null) {
                    if (nativeIsolateHandlerOverride() != null) {
                        CharSequence nativeCustomObject = newCustomIsolateHandler(builder, nativeIsolateHandlerOverride(), isolateConfigVar);
                        CharSequence hsCustomObject = newCustomIsolateHandler(builder, defaultIsolateHandler(), isolateConfigVar);
                        return new CodeBuilder(builder).invokeStatic(typeCache.imageInfo, "inImageCode").write(" ? ").//
                                        write(nativeCustomObject).write(" : ").//
                                        write(hsCustomObject).build();
                    } else {
                        return newCustomIsolateHandler(builder, defaultIsolateHandler(), isolateConfigVar);
                    }
                } else {
                    assert nativeIsolateHandlerOverride() != null;
                    return newCustomIsolateHandler(builder, nativeIsolateHandlerOverride(), isolateConfigVar);
                }
            }

            @Override
            void generateCreateIsolate(CodeBuilder builder, CharSequence isolateThreadAddrVar, CharSequence isolateHandler, CharSequence lookup,
                            CharSequence config, CharSequence createIsolate) {
                CodeBuilder invokeCreateIsolate = new CodeBuilder(builder).invoke(isolateHandler, "createIsolate", config, lookup);
                if (defaultIsolateHandler() == null) {
                    builder.lineStart("if (").invokeStatic(typeCache.imageInfo, "inImageCode").lineEnd(") {");
                    builder.indent();
                    builder.lineStart(isolateThreadAddrVar).write(" = ").write(invokeCreateIsolate.build()).lineEnd(";");
                    builder.dedent();
                    builder.line("} else {");
                    builder.indent();
                    generateDefaultCreateIsolate(builder, isolateThreadAddrVar, createIsolate);
                    builder.dedent();
                    builder.line("}");
                } else if (nativeIsolateHandlerOverride() == null) {
                    builder.lineStart("if (").invokeStatic(typeCache.imageInfo, "inImageCode").lineEnd(") {");
                    builder.indent();
                    generateDefaultCreateIsolate(builder, isolateThreadAddrVar, createIsolate);
                    builder.dedent();
                    builder.line("} else {");
                    builder.indent();
                    builder.lineStart(isolateThreadAddrVar).write(" = ").write(invokeCreateIsolate.build()).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                } else {
                    builder.lineStart(isolateThreadAddrVar).write(" = ").write(invokeCreateIsolate.build()).lineEnd(";");
                }
            }

            @Override
            void generateRawTearDownHandler(CodeBuilder builder, CharSequence tearDownIsolateCallBackVariable,
                            CharSequence isolateHandler, CharSequence lookup, CharSequence tearDownIsolate) {
                CodeBuilder invokeTearDownIsolate = new CodeBuilder(builder).invoke(isolateHandler, "tearDownIsolate", lookup, "ia", "ita");

                TypeMirror jint = types.getPrimitiveType(TypeKind.INT);
                TypeMirror jlong = types.getPrimitiveType(TypeKind.LONG);
                CharSequence resVar = "res";
                builder.lineStart().write(typeCache.longBinaryOperator).space().write(tearDownIsolateCallBackVariable).write(" = (").annotation(typeCache.suppressWarnings, "unused").//
                                space().write(jlong).space().write("ia, ").write(jlong).space().lineEnd("ita) -> {");
                builder.indent();
                builder.lineStart("").write(jint).space().write(resVar);
                if (defaultIsolateHandler() == null) {
                    builder.lineEnd(";");
                    builder.lineStart("if (").invokeStatic(typeCache.imageInfo, "inImageCode").lineEnd(") {");
                    builder.indent();
                    builder.lineStart(resVar).write(" = ").write(invokeTearDownIsolate.build()).lineEnd(";");
                    builder.dedent();
                    builder.line("} else {");
                    builder.indent();
                    generateDefaultTearDownIsolate(builder, resVar, tearDownIsolate);
                    builder.dedent();
                    builder.line("}");
                } else if (nativeIsolateHandlerOverride() == null) {
                    builder.lineEnd(";");
                    builder.lineStart("if (").invokeStatic(typeCache.imageInfo, "inImageCode").lineEnd(") {");
                    builder.indent();
                    generateDefaultTearDownIsolate(builder, resVar, tearDownIsolate);
                    builder.dedent();
                    builder.line("} else {");
                    builder.indent();
                    builder.lineStart(resVar).write(" = ").write(invokeTearDownIsolate.build()).lineEnd(";");
                    builder.dedent();
                    builder.line("}");
                } else {
                    builder.write(" = ").write(invokeTearDownIsolate.build()).lineEnd(";");
                }
                builder.lineStart("return ").write(resVar).lineEnd(";");
                builder.dedent();
                builder.line("};");
            }
        }
    }
}
