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

import javax.lang.model.element.VariableElement;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;

final class HotSpotToNativePanamaServiceParser extends HotSpotToNativeJNIServiceParser {

    HotSpotToNativePanamaServiceParser(NativeBridgeProcessor processor, PanamaTypeCache typeCache) {
        super(processor, typeCache,
                        new HotSpotToNativePanamaEndPointMethodProvider(processor.typeUtils(), typeCache),
                        createConfiguration(processor.typeUtils(), typeCache), NativeToHotSpotPanamaServiceParser.createConfiguration(typeCache));
    }

    @Override
    PanamaTypeCache getTypeCache() {
        return (PanamaTypeCache) super.getTypeCache();
    }

    @Override
    AbstractBridgeGenerator createGenerator(DefinitionData definitionData) {
        return new HotSpotToNativePanamaServiceGenerator(this, getTypeCache(), (HotSpotToNativeServiceDefinitionData) definitionData);
    }

    @Override
    String validateMethodParameter(VariableElement parameter, MarshallerData marshallerData) {
        return validateMethodParameterImpl(parameter, marshallerData);
    }

    static String validateMethodParameterImpl(VariableElement parameter, MarshallerData marshaller) {
        TypeMirror type = parameter.asType();
        if (type.getKind() == TypeKind.ARRAY && marshaller.in != null && marshaller.out != null && !marshaller.in.hasSameRange(marshaller.out)) {
            return String.format("The @In and @Out ranges for '%s' must use the same arrayOffsetParameter and arrayLengthParameter for a Panama bridge.", parameter.getSimpleName());
        }
        return null;
    }

    static Configuration createConfiguration(Types types, PanamaTypeCache typeCache) {
        return new Configuration(typeCache.generateHSToNativeBridge, Set.of(typeCache.generateHSToNativeFactory),
                        typeCache.panamaNativePeer,
                        List.of(CodeBuilder.newParameter(typeCache.panamaNativeIsolate, "isolate"), CodeBuilder.newParameter(types.getPrimitiveType(TypeKind.LONG), "handle")));
    }

    static final class HotSpotToNativePanamaEndPointMethodProvider extends AbstractEndPointMethodProvider {

        private final Types types;
        private final PanamaTypeCache typeCache;

        HotSpotToNativePanamaEndPointMethodProvider(Types types, PanamaTypeCache typeCache) {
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
            return getSignature(methodData, hasCustomDispatch, this::getEntryPointMethodParameterType);
        }

        @Override
        TypeMirror getEndPointMethodParameterType(MarshallerData marshaller, TypeMirror type) {
            TypeMirror startPointType = getEntryPointMethodParameterType(marshaller, type);
            if (startPointType.getKind().isPrimitive() || startPointType.getKind() == TypeKind.VOID) {
                return startPointType;
            } else if (types.isSameType(typeCache.memorySegment, startPointType)) {
                return marshaller.isReference() ? typeCache.cLongPointer : typeCache.cCharPointer;
            } else {
                throw new UnsupportedOperationException("Not supported for " + startPointType.getKind());
            }
        }

        @Override
        String getEndPointMethodName(MethodData methodData) {
            return methodData.element.getSimpleName().toString();
        }

        @Override
        List<TypeMirror> getEndPointSignature(MethodData methodData, TypeMirror serviceType, boolean hasCustomDispatch) {
            return getSignature(methodData, hasCustomDispatch, this::getEndPointMethodParameterType);
        }

        private List<TypeMirror> getSignature(MethodData methodData, boolean hasCustomDispatch, BiFunction<MarshallerData, TypeMirror, TypeMirror> typeMapper) {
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
                    TypeMirror nativeMethodParameter = typeMapper.apply(marshallerData, parameterType);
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
        CharSequence getSymbolOverloadSuffix(MethodData methodData, boolean hasCustomDispatch) {
            if (methodData.hasOverload()) {
                return "$" + methodData.overloadId;
            } else {
                return "";
            }
        }
    }
}
