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

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Types;
import java.util.List;

final class HotSpotToNativePanamaFactoryParser extends HotSpotToNativeJNIFactoryParser {

    HotSpotToNativePanamaFactoryParser(NativeBridgeProcessor processor,
                    PanamaTypeCache typeCache,
                    DeclaredType factoryAnnotationType,
                    DeclaredType serviceAnnotationType) {
        super(processor, typeCache, factoryAnnotationType, serviceAnnotationType);
    }

    @Override
    PanamaTypeCache getTypeCache() {
        return (PanamaTypeCache) super.getTypeCache();
    }

    @Override
    FactoryDefinitionData createDefinition(DeclaredType annotatedType, AnnotationMirror annotation, DeclaredType initialService, DeclaredType implementation, DeclaredType marshallerConfig,
                    MarshallerData throwableMarshaller) {
        DeclaredType centryPointPredicate = (DeclaredType) getAnnotationValue(annotation, "include");
        DeclaredType nativeIsolateHandler = getNativeIsolateHandler(this, getTypeCache(), types, annotatedType, annotation);
        verifyPanamaNativeIsolateHandler(this, getTypeCache(), types, annotatedType, annotation, nativeIsolateHandler);
        List<DeclaredType> services = getServices(annotatedType, initialService);
        return new HotSpotToNativePanamaFactoryDefinitionData(annotatedType, initialService, implementation, marshallerConfig, throwableMarshaller, centryPointPredicate, nativeIsolateHandler,
                        services);
    }

    /**
     * Verifies that a custom native isolate handler can be used by the Panama transport, which
     * passes the isolate library symbol lookup to the handler.
     */
    static void verifyPanamaNativeIsolateHandler(AbstractFactoryParser parser, PanamaTypeCache typeCache, Types types, DeclaredType annotatedType, AnnotationMirror annotation,
                    DeclaredType nativeIsolateHandler) {
        if (nativeIsolateHandler != null && !types.isSubtype(nativeIsolateHandler, typeCache.panamaNativeIsolateHandler)) {
            CharSequence handlerName = Utilities.getTypeName(nativeIsolateHandler);
            CharSequence panamaHandlerName = Utilities.getTypeName(typeCache.panamaNativeIsolateHandler);
            parser.emitError(annotatedType.asElement(), annotation,
                            "The native isolate handler `%s` must implement `%s` to be used with the Panama transport.%n" +
                                            "The Panama transport passes the isolate library `SymbolLookup` to `createIsolate` and `tearDownIsolate`.%n" +
                                            "To resolve this, make `%s` implement `%s`.",
                            handlerName, panamaHandlerName, handlerName, panamaHandlerName);
        }
    }

    @Override
    AbstractBridgeGenerator createGenerator(DefinitionData definitionData) {
        return new HotSpotToNativePanamaFactoryGenerator(this, (HotSpotToNativePanamaFactoryDefinitionData) definitionData, getTypeCache(),
                        HotSpotToNativePanamaFactoryGenerator.START_POINT, HotSpotToNativePanamaFactoryGenerator.END_POINT);
    }

    @Override
    boolean isHandWritten(Element service) {
        return isHandWrittenService(types, getTypeCache(), service);
    }

    /**
     * Returns {@code true} if the {@code service} provides hand-written native-to-HotSpot end points,
     * that is, it declares a static {@code MethodHandle[] panamaEndPointHandles()} method. A service
     * with a generated native-to-HotSpot bridge gets this method in its generated class.
     */
    static boolean isHandWrittenService(Types types, PanamaTypeCache typeCache, Element service) {
        TypeMirror methodHandleArray = types.getArrayType(typeCache.methodHandle);
        for (ExecutableElement method : ElementFilter.methodsIn(service.getEnclosedElements())) {
            if (HotSpotToNativePanamaFactoryGenerator.ENDPOINT_HANDLES_METHOD.contentEquals(method.getSimpleName()) && method.getModifiers().contains(Modifier.STATIC) &&
                            method.getParameters().isEmpty() && types.isSameType(method.getReturnType(), methodHandleArray)) {
                return true;
            }
        }
        return false;
    }

    static final class HotSpotToNativePanamaFactoryDefinitionData extends HotSpotToNativeJNIFactoryDefinitionData {

        final List<DeclaredType> services;
        boolean generateServiceIds;

        HotSpotToNativePanamaFactoryDefinitionData(DeclaredType annotatedType, DeclaredType initialService, DeclaredType implementation, DeclaredType marshallerConfig,
                        MarshallerData throwableMarshaller,
                        DeclaredType centryPointPredicate, DeclaredType nativeIsolateHandler, List<DeclaredType> services) {
            super(annotatedType, initialService, implementation, marshallerConfig, throwableMarshaller, centryPointPredicate, nativeIsolateHandler);
            this.services = services;
            this.generateServiceIds = true;
        }

        @Override
        boolean shouldGenerateServiceIds() {
            return generateServiceIds;
        }
    }
}
