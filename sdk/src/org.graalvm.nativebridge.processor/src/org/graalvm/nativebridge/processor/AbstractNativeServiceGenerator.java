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
package org.graalvm.nativebridge.processor;

import org.graalvm.nativebridge.processor.AbstractServiceParser.MethodData;
import org.graalvm.nativebridge.processor.AbstractServiceParser.ServiceDefinitionData;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

abstract class AbstractNativeServiceGenerator extends AbstractServiceGenerator {

    static final String MARSHALLED_DATA_PARAMETER = "marshalledData";
    static final String INCLUDE_NATIVE_TO_HOTSPOT = "INCLUDE_NATIVE_TO_HOTSPOT";
    static final String INCLUDE_NATIVE_TO_NATIVE = "INCLUDE_NATIVE_TO_NATIVE";
    private static final int BYTES_PER_PARAMETER = 256;

    FactoryMethodInfo factoryMethod;

    AbstractNativeServiceGenerator(AbstractServiceParser parser, NativeTypeCache typeCache, ServiceDefinitionData definitionData,
                    FactoryMethodInfo factoryMethod) {
        super(parser, typeCache, definitionData);
        this.factoryMethod = factoryMethod;
    }

    @Override
    NativeTypeCache getTypeCache() {
        return (NativeTypeCache) super.getTypeCache();
    }

    final void generateCEntryPointAnnotation(CodeBuilder builder, MethodData methodData, DeclaredType centryPointPredicate,
                    CharSequence symbolPrefix, CharSequence targetClassSimpleName) {
        String entryPointName = cMethodSymbol(methodData, symbolPrefix, targetClassSimpleName);
        Map<String, Object> centryPointAttrs = new LinkedHashMap<>();
        centryPointAttrs.put("name", entryPointName);
        if (centryPointPredicate != null) {
            centryPointAttrs.put("include", centryPointPredicate);
        }
        builder.lineStart().annotationWithAttributes(getTypeCache().centryPoint, centryPointAttrs).lineEnd("");
    }

    final void generateIncludePredicateGuardedCommonFactoryReturn(CodeBuilder builder, List<CharSequence> parameters, Runnable generator) {
        NativeTypeCache typeCache = getTypeCache();
        DeclaredType hotSpotToNativePredicate = lookupIncludePredicate(typeCache.generateHSToNativeFactory);
        DeclaredType nativeToNativePredicate = lookupIncludePredicate(typeCache.generateNativeToNativeFactory);
        if (types.isSameType(hotSpotToNativePredicate, typeCache.alwaysIncluded) || types.isSameType(nativeToNativePredicate, typeCache.alwaysIncluded)) {
            generator.run();
        } else if (types.isSameType(hotSpotToNativePredicate, typeCache.notIncludedAutomatically) && types.isSameType(nativeToNativePredicate, typeCache.notIncludedAutomatically)) {
            generateThrowNotIncludedInImageException(builder, parameters);
        } else {
            CodeBuilder hotSpotToNativeIncluded = hasIncludeField(hotSpotToNativePredicate) ? new CodeBuilder(builder).invoke(INCLUDE_NATIVE_TO_HOTSPOT, "getAsBoolean") : null;
            CodeBuilder nativeToNativeIncluded = !types.isSameType(hotSpotToNativePredicate, nativeToNativePredicate) && hasIncludeField(nativeToNativePredicate)
                            ? new CodeBuilder(builder).invoke(INCLUDE_NATIVE_TO_NATIVE, "getAsBoolean")
                            : null;
            builder.lineStart("if (");
            if (hotSpotToNativeIncluded != null) {
                builder.write(hotSpotToNativeIncluded.build());
                if (nativeToNativeIncluded != null) {
                    builder.write(" || ");
                }
            }
            if (nativeToNativeIncluded != null) {
                builder.write(nativeToNativeIncluded.build());
            }
            builder.lineEnd(") {");
            builder.indent();
            generator.run();
            builder.dedent();
            builder.line("} else {");
            builder.indent();
            generateThrowNotIncludedInImageException(builder, parameters);
            builder.dedent();
            builder.line("}");
        }
    }

    private void generateThrowNotIncludedInImageException(CodeBuilder builder, List<CharSequence> parameters) {
        CharSequence hsPeerVar = parameters.getLast();
        NativeTypeCache typeCache = getTypeCache();
        CharSequence message = new CodeBuilder(builder).invokeStatic(typeCache.string, "format",
                        "\"Invalid peer: `%s`, native to hotspot start points are disabled by the factory include attribute.\"", hsPeerVar).build();
        builder.lineStart("throw ").newInstance(typeCache.illegalArgumentException, message).lineEnd(";");
    }

    final DeclaredType lookupIncludePredicate(DeclaredType forFactoryAnnotation) {
        Element factory = getDefinition().factory.asElement();
        AbstractServiceParser parser = getParser();
        AnnotationMirror mirror = parser.processor.getAnnotation(factory, forFactoryAnnotation);
        return (DeclaredType) parser.getAnnotationValueWithDefaults(mirror, "include");
    }

    final boolean hasIncludeField(DeclaredType predicate) {
        NativeTypeCache typeCache = getTypeCache();
        return !types.isSameType(predicate, typeCache.alwaysIncluded) && !types.isSameType(predicate, typeCache.notIncludedAutomatically);
    }

    final boolean isOutParameter(AbstractBridgeParser.MarshallerData marshaller, TypeMirror type) {
        return getParser().endPointMethodProvider.isBinaryMarshallable(marshaller, type) && marshaller.out != null;
    }

    static int getStaticBufferSize(int marshalledParametersCount, boolean marshalledResult, boolean hasOutParameter) {
        int slots = marshalledParametersCount != 0 ? marshalledParametersCount : marshalledResult ? 1 : 0;
        if (hasOutParameter) {
            slots++;
        }
        return slots * BYTES_PER_PARAMETER;
    }

    final String cMethodSymbol(MethodData methodData, CharSequence symbolPrefix, CharSequence targetClassSimpleName) {
        String packageName = Utilities.getEnclosingPackageElement(getDefinition().annotatedElement).getQualifiedName().toString();
        String classSimpleName = targetClassSimpleName + "$" + factoryMethod.startPointSimpleName;
        StringBuilder dylibSymbol = new StringBuilder(symbolPrefix);
        dylibSymbol.append("_");
        dylibSymbol.append(Utilities.cSymbol(packageName));
        dylibSymbol.append("_");
        dylibSymbol.append(Utilities.cSymbol(classSimpleName));
        dylibSymbol.append("_");
        dylibSymbol.append(Utilities.cSymbol(getParser().endPointMethodProvider.getEntryPointMethodName(methodData)));
        dylibSymbol.append(getParser().endPointMethodProvider.getSymbolOverloadSuffix(methodData, getDefinition().hasCustomDispatch()));
        return dylibSymbol.toString();
    }

    final CharSequence generateStaticBuffer(CodeBuilder builder, int staticBufferSize) {
        if (staticBufferSize > 0) {
            NativeTypeCache typeCache = getTypeCache();
            CharSequence staticMarshallBufferVar = "staticMarshallBuffer";
            builder.lineStart().write(typeCache.cCharPointer).space().write(staticMarshallBufferVar).write(" = ").invokeStatic(typeCache.stackValue, "get", Integer.toString(staticBufferSize)).lineEnd(
                            ";");
            return staticMarshallBufferVar;
        } else {
            return null;
        }
    }
}
