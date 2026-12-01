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
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Types;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.graalvm.nativebridge.processor.HotSpotToNativeJNIFactoryParser.HotSpotToNativeJNIFactoryDefinitionData;

public abstract class AbstractHotSpotToNativeFactoryGenerator extends AbstractFactoryGenerator {

    AbstractHotSpotToNativeFactoryGenerator(AbstractBridgeParser parser, HotSpotToNativeJNIFactoryDefinitionData definitionData, NativeTypeCache typeCache) {
        super(parser, definitionData, typeCache);
    }

    @Override
    NativeTypeCache getTypeCache() {
        return (NativeTypeCache) super.getTypeCache();
    }

    @Override
    HotSpotToNativeJNIFactoryParser.HotSpotToNativeJNIFactoryDefinitionData getDefinition() {
        return (HotSpotToNativeJNIFactoryParser.HotSpotToNativeJNIFactoryDefinitionData) super.getDefinition();
    }

    final void generateCEntryPointAnnotation(CodeBuilder builder, CharSequence entryPointName, String builtin) {
        Map<String, Object> centryPointAttrs = new LinkedHashMap<>();
        centryPointAttrs.put("name", entryPointName);
        if (builtin != null) {
            VariableElement enumConstant = null;
            for (VariableElement field : ElementFilter.fieldsIn(getTypeCache().builtin.asElement().getEnclosedElements())) {
                if (builtin.contentEquals(field.getSimpleName())) {
                    enumConstant = field;
                }
            }
            assert enumConstant != null : "Builtin " + builtin + " does not exist in " + Utilities.getTypeName(getTypeCache().builtin);
            centryPointAttrs.put("builtin", enumConstant);
        }
        DeclaredType centryPointPredicate = getDefinition().centryPointPredicate;
        if (centryPointPredicate != null) {
            centryPointAttrs.put("include", centryPointPredicate);
        }
        builder.lineStart().annotationWithAttributes(getTypeCache().centryPoint, centryPointAttrs).lineEnd("");
    }

    abstract static class IsolateHandlerSnippet {

        final Types types;
        final String defaultFactoryStartPointName;
        final NativeTypeCache typeCache;

        IsolateHandlerSnippet(String defaultFactoryStartPointName, NativeTypeCache typeCache, Types types) {
            this.defaultFactoryStartPointName = defaultFactoryStartPointName;
            this.types = types;
            this.typeCache = typeCache;
        }

        abstract CharSequence newIsolateHandler(CodeBuilder builder, CharSequence isolateConfigVar);

        final CharSequence defaultStartPointName() {
            return defaultFactoryStartPointName;
        }

        /**
         * Creates an expression instantiating the custom native isolate {@code handler}. A factory
         * taking the {@code NativeIsolateConfig} is preferred over a no-argument one.
         */
        final CharSequence newCustomIsolateHandler(CodeBuilder builder, DeclaredType handler, CharSequence configVar) {
            List<TypeMirror> parameterTypes = findHandlerParameterTypes(handler);
            List<CharSequence> parameters = parameterTypes.isEmpty() ? List.of() : List.of(configVar);
            return createCustomObject(builder, types, handler, parameterTypes, parameters);
        }

        private List<TypeMirror> findHandlerParameterTypes(DeclaredType handlerType) {
            List<TypeMirror> parameterTypes = List.of(typeCache.nativeIsolateConfig);
            if (Utilities.findCustomObjectFactory(handlerType, parameterTypes, types) == null) {
                parameterTypes = List.of();
            }
            return parameterTypes;
        }

        static boolean isCompatibleIsolateHandler(Types types, DeclaredType hotSpotIsolateHandler, DeclaredType nativeIsolateHandler) {
            if (hotSpotIsolateHandler != null && nativeIsolateHandler != null) {
                return types.isSameType(hotSpotIsolateHandler, nativeIsolateHandler);
            }
            return hotSpotIsolateHandler == null && nativeIsolateHandler == null;
        }
    }
}
