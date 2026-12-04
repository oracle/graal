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

import org.graalvm.nativebridge.processor.HotSpotToNativePanamaFactoryParser.HotSpotToNativePanamaFactoryDefinitionData;
import org.graalvm.nativebridge.processor.HotSpotToNativePanamaFactoryGenerator.PanamaIsolateHandlerSnippet;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static org.graalvm.nativebridge.processor.HotSpotToNativePanamaFactoryGenerator.isCompatibleImplementation;

final class NativeToNativePanamaFactoryGenerator extends AbstractFactoryGenerator {

    static final String END_POINT = "NativeToNativePanamaFactoryEndPoint";

    private HotSpotToNativePanamaFactoryGenerator delegateGenerator;
    private HotSpotToNativePanamaFactoryDefinitionData hotSpotToNativeDefinition;
    private boolean sharedImplementationWithHotSpotToNative;

    NativeToNativePanamaFactoryGenerator(AbstractBridgeParser parser,
                    HotSpotToNativePanamaFactoryDefinitionData definitionData,
                    PanamaTypeCache typeCache) {
        super(parser, definitionData, typeCache);
        this.delegateGenerator = new HotSpotToNativePanamaFactoryGenerator(parser, definitionData, typeCache, HotSpotToNativePanamaFactoryGenerator.START_POINT, END_POINT);
    }

    @Override
    HotSpotToNativePanamaFactoryDefinitionData getDefinition() {
        return (HotSpotToNativePanamaFactoryDefinitionData) super.getDefinition();
    }

    @Override
    NativeToNativePanamaFactoryParser getParser() {
        return (NativeToNativePanamaFactoryParser) super.getParser();
    }

    @Override
    PanamaTypeCache getTypeCache() {
        return (PanamaTypeCache) super.getTypeCache();
    }

    @Override
    void configureMultipleDefinitions(List<AbstractBridgeParser.DefinitionData> otherDefinitions) {
        Optional<HotSpotToNativePanamaFactoryDefinitionData> otherHotSpotToNative = otherDefinitions.stream().//
                        map((d) -> d.as(HotSpotToNativePanamaFactoryDefinitionData.class)).//
                        filter(Objects::nonNull).//
                        findAny();
        boolean hasOtherHotSpotToNative = otherHotSpotToNative.isPresent();
        hotSpotToNativeDefinition = otherHotSpotToNative.orElse(null);
        sharedImplementationWithHotSpotToNative = hasOtherHotSpotToNative && isCompatibleImplementation(types, getDefinition(), hotSpotToNativeDefinition);
        String factoryStartPointName = HotSpotToNativePanamaFactoryGenerator.START_POINT;
        String factoryEndPointName;
        if (sharedImplementationWithHotSpotToNative) {
            factoryEndPointName = HotSpotToNativePanamaFactoryGenerator.END_POINT;
        } else {
            factoryEndPointName = END_POINT;
        }
        delegateGenerator = new HotSpotToNativePanamaFactoryGenerator(getParser(), getDefinition(), getTypeCache(), factoryStartPointName, factoryEndPointName);
        boolean otherGeneratesServiceIds = otherDefinitions.stream().anyMatch((d) -> d instanceof AbstractFactoryParser.FactoryDefinitionData fd && fd.shouldGenerateServiceIds());
        if (otherGeneratesServiceIds) {
            getDefinition().generateServiceIds = false;
        }
    }

    @Override
    void generateFields(CodeBuilder builder, CharSequence targetClassSimpleName) {
        if (hotSpotToNativeDefinition == null) {
            delegateGenerator.generateFields(builder, targetClassSimpleName);
        }
    }

    @Override
    void generateAPI(CodeBuilder builder, CharSequence targetClassSimpleName) {
    }

    @Override
    void generateImpl(CodeBuilder builder, CharSequence targetClassSimpleName) {
        if (!sharedImplementationWithHotSpotToNative) {
            delegateGenerator.generateFactoryClassesToInitializeIsolate(builder, targetClassSimpleName,
                            hotSpotToNativeDefinition == null);
        }
        builder.lineEnd("");
        delegateGenerator.generateStartPointFactory(builder, targetClassSimpleName, createIsolateHandlerSnippet());
    }

    private PanamaIsolateHandlerSnippet createIsolateHandlerSnippet() {
        PanamaIsolateHandlerSnippet isolateHandlerSnippet;
        if (hotSpotToNativeDefinition != null) {
            isolateHandlerSnippet = PanamaIsolateHandlerSnippet.composite(
                            sharedImplementationWithHotSpotToNative ? HotSpotToNativePanamaFactoryGenerator.END_POINT : END_POINT,
                            getTypeCache(), types,
                            hotSpotToNativeDefinition,
                            getDefinition());
        } else {
            isolateHandlerSnippet = PanamaIsolateHandlerSnippet.single(END_POINT, getTypeCache(), types, getDefinition());
        }
        return isolateHandlerSnippet;
    }
}
