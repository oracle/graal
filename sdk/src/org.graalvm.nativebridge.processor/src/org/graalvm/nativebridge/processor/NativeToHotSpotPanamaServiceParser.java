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
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

final class NativeToHotSpotPanamaServiceParser extends NativeToHotSpotJNIServiceParser {

    NativeToHotSpotPanamaServiceParser(NativeBridgeProcessor processor, PanamaTypeCache typeCache) {
        super(processor, typeCache, new NativeToHotSpotPanamaEndPointMethodProvider(processor.typeUtils(), typeCache),
                        createConfiguration(typeCache),
                        HotSpotToNativePanamaServiceParser.createConfiguration(processor.typeUtils(), typeCache));
    }

    @Override
    PanamaTypeCache getTypeCache() {
        return (PanamaTypeCache) super.getTypeCache();
    }

    @Override
    ServiceDefinitionData createDefinitionData(DeclaredType annotatedType, AnnotationMirror annotation,
                    DeclaredType serviceType, DeclaredType peerType, DeclaredType factoryClass, boolean mutable,
                    Collection<MethodData> toGenerate, List<? extends VariableElement> annotatedTypeConstructorParams,
                    List<? extends CodeBuilder.Parameter> peerConstructorParams, ExecutableElement customDispatchAccessor,
                    ExecutableElement customReceiverAccessor, DeclaredType marshallerConfig, MarshallerData throwableMarshaller,
                    Set<DeclaredType> annotationsToIgnore, Set<DeclaredType> annotationsForMarshallerLookup) {
        // Panama start points address the host end points by the service id assigned by the factory
        verifyFactoryClass(annotatedType, annotation, factoryClass);
        return super.createDefinitionData(annotatedType, annotation, serviceType, peerType, factoryClass, mutable, toGenerate, annotatedTypeConstructorParams,
                        peerConstructorParams, customDispatchAccessor, customReceiverAccessor, marshallerConfig, throwableMarshaller, annotationsToIgnore,
                        annotationsForMarshallerLookup);
    }

    @Override
    AbstractBridgeGenerator createGenerator(DefinitionData definitionData) {
        return new NativeToHotSpotPanamaServiceGenerator(this, getTypeCache(), (ServiceDefinitionData) definitionData);
    }

    @Override
    String validateMethodParameter(VariableElement parameter, MarshallerData marshallerData) {
        return HotSpotToNativePanamaServiceParser.validateMethodParameterImpl(parameter, marshallerData);
    }

    static Configuration createConfiguration(PanamaTypeCache typeCache) {
        return new Configuration(typeCache.generateNativeToHSBridge, Set.of(typeCache.generateHSToNativeFactory, typeCache.generateNativeToNativeFactory),
                        typeCache.panamaHSPeer,
                        List.of(CodeBuilder.newParameter(typeCache.jniEnv, "env"), CodeBuilder.newParameter(typeCache.jObject, "handle")));
    }

    static final class NativeToHotSpotPanamaEndPointMethodProvider extends AbstractEndPointMethodProvider {

        private final Types types;
        private final PanamaTypeCache typeCache;

        NativeToHotSpotPanamaEndPointMethodProvider(Types types, PanamaTypeCache typeCache) {
            this.types = types;
            this.typeCache = typeCache;
        }

        @Override
        boolean isBinaryMarshallable(MarshallerData marshaller, TypeMirror type) {
            if (marshaller.isCustom()) {
                // Custom type is always marshalled
                return true;
            } else if (marshaller.isValue() && types.isSameType(type, typeCache.string)) {
                // Strings are marshalled
                return true;
            } else {
                return false;
            }
        }

        @Override
        TypeMirror getEntryPointMethodParameterType(MarshallerData marshaller, TypeMirror type) {
            return switch (marshaller.kind) {
                case CUSTOM -> typeCache.memorySegment;
                case PEER_REFERENCE -> types.getPrimitiveType(TypeKind.LONG);
                case VALUE -> {
                    if (types.isSameType(typeCache.string, type)) {
                        yield typeCache.memorySegment;
                    } else if (type.getKind() == TypeKind.ARRAY) {
                        yield typeCache.memorySegment;
                    } else {
                        yield type;
                    }
                }
                case REFERENCE -> {
                    if (type.getKind() == TypeKind.ARRAY) {
                        yield typeCache.memorySegment;
                    } else {
                        yield types.getPrimitiveType(TypeKind.LONG);
                    }
                }
            };
        }

        @Override
        String getEntryPointMethodName(MethodData methodData) {
            return methodData.element.getSimpleName().toString();
        }

        @Override
        List<TypeMirror> getEntryPointSignature(MethodData methodData, boolean hasCustomDispatch) {
            List<TypeMirror> params = new ArrayList<>();
            PrimitiveType longType = types.getPrimitiveType(TypeKind.LONG);
            PrimitiveType intType = types.getPrimitiveType(TypeKind.INT);
            params.add(longType);
            params.add(longType);
            int nonReceiverParameterStart = hasCustomDispatch ? 1 : 0;
            List<? extends TypeMirror> parameterTypes = methodData.type.getParameterTypes();
            boolean hasMarshallerData = false;
            boolean outMarshalled = false;
            for (int i = nonReceiverParameterStart; i < parameterTypes.size(); i++) {
                MarshallerData marshallerData = methodData.getParameterMarshaller(i);
                TypeMirror parameterType = parameterTypes.get(i);
                if (isBinaryMarshallable(marshallerData, parameterType)) {
                    hasMarshallerData = true;
                    if (marshallerData.out != null) {
                        outMarshalled = true;
                    }
                } else {
                    TypeMirror nativeMethodParameter = getEntryPointMethodParameterType(marshallerData, parameterType);
                    params.add(nativeMethodParameter);
                    if (parameterType.getKind() == TypeKind.ARRAY) {
                        params.add(intType);
                    }
                }
            }
            boolean hasOutLen = outMarshalled || methodData.getReturnTypeMarshaller().isCustom() || methodData.type.getReturnType().getKind() == TypeKind.ARRAY;
            if (hasMarshallerData) {
                params.add(typeCache.memorySegment);
            }
            if (hasOutLen) {
                params.add(typeCache.memorySegment);
            } else if (hasMarshallerData) {
                params.add(types.getPrimitiveType(TypeKind.LONG));
            }
            return params;
        }

        @Override
        TypeMirror getEndPointMethodParameterType(MarshallerData marshaller, TypeMirror type) {
            return getEntryPointMethodParameterType(marshaller, type);
        }

        @Override
        String getEndPointMethodName(MethodData methodData) {
            return methodData.element.getSimpleName().toString();
        }

        @Override
        List<TypeMirror> getEndPointSignature(MethodData methodData, TypeMirror serviceType, boolean hasCustomDispatch) {
            return getEntryPointSignature(methodData, hasCustomDispatch);
        }

        @Override
        CharSequence getSymbolOverloadSuffix(MethodData methodData, boolean hasCustomDispatch) {
            if (methodData.hasOverload()) {
                return "$" + methodData.overloadId;
            } else {
                return "";
            }
        }
    }
}
