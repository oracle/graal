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
import javax.lang.model.type.DeclaredType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Verifies the {@code @Services} registration of a factory. The listed services are shared by all
 * factory annotations on the type, so the registration is verified once here instead of by each
 * factory parser. The parser produces no definition and no code.
 */
final class ServicesParser extends AbstractBridgeParser {

    static final String SERVICES_ANNOTATION = "org.graalvm.nativebridge.Services";

    private final List<DeclaredType> factoryAnnotationTypes;
    private final List<DeclaredType> bridgeAnnotationTypes;
    /**
     * Factory parsers used only to recognize services with a hand-written implementation of their
     * direction.
     */
    private final List<AbstractFactoryParser> handWrittenServiceParsers;

    private ServicesParser(NativeBridgeProcessor processor, NativeBridgeTypeCache typeCache, List<AbstractFactoryParser> handWrittenServiceParsers) {
        super(processor, typeCache, typeCache.services);
        this.factoryAnnotationTypes = List.of(
                        processor.getDeclaredType(HotSpotToNativeFactoryParser.GENERATE_HOTSPOT_TO_NATIVE_ANNOTATION),
                        processor.getDeclaredType(NativeToNativeFactoryParser.GENERATE_NATIVE_TO_NATIVE_ANNOTATION),
                        processor.getDeclaredType(ProcessToProcessFactoryParser.GENERATE_FOREIGN_PROCESS_ANNOTATION));
        this.bridgeAnnotationTypes = List.of(
                        processor.getDeclaredType(HotSpotToNativeServiceParser.GENERATE_HOTSPOT_TO_NATIVE_ANNOTATION),
                        processor.getDeclaredType(NativeToNativeServiceParser.GENERATE_NATIVE_TO_NATIVE_ANNOTATION),
                        processor.getDeclaredType(NativeToHotSpotServiceParser.GENERATE_NATIVE_TO_HOTSPOT_ANNOTATION),
                        processor.getDeclaredType(ProcessToProcessServiceParser.GENERATE_FOREIGN_PROCESS_ANNOTATION));
        this.handWrittenServiceParsers = handWrittenServiceParsers;
    }

    static ServicesParser create(NativeBridgeProcessor processor) {
        List<AbstractFactoryParser> handWrittenServiceParsers = new ArrayList<>();
        handWrittenServiceParsers.add(ProcessToProcessFactoryParser.create(processor));
        if (processor.supportsPanama()) {
            PanamaTypeCache panamaTypeCache = new PanamaTypeCache(processor);
            handWrittenServiceParsers.add(new HotSpotToNativePanamaFactoryParser(processor, panamaTypeCache, panamaTypeCache.generateHSToNativeFactory,
                            panamaTypeCache.generateHSToNativeBridge));
        }
        return new ServicesParser(processor, new NativeBridgeTypeCache(processor), handWrittenServiceParsers);
    }

    @Override
    NativeBridgeTypeCache getTypeCache() {
        return (NativeBridgeTypeCache) super.getTypeCache();
    }

    @Override
    DefinitionData parseElement(Element element) {
        DeclaredType factory = (DeclaredType) element.asType();
        AnnotationMirror servicesAnnotation = processor.getAnnotation(element, handledAnnotationType);
        CharSequence servicesName = Utilities.getTypeName(handledAnnotationType);
        CharSequence factoryName = Utilities.getTypeName(factory);
        if (factoryAnnotationTypes.stream().noneMatch((a) -> processor.getAnnotation(element, a) != null)) {
            emitError(element, servicesAnnotation, "The `@%s` annotation is supported only on a factory.%n" +
                            "To resolve this, annotate `%s` with `@%s`, `@%s`, or `@%s`.", servicesName, factoryName,
                            Utilities.getTypeName(factoryAnnotationTypes.get(0)), Utilities.getTypeName(factoryAnnotationTypes.get(1)), Utilities.getTypeName(factoryAnnotationTypes.get(2)));
            return null;
        }
        Set<String> duplicates = new HashSet<>();
        for (DeclaredType service : AbstractProcessor.getAnnotationValueList(servicesAnnotation, "value", DeclaredType.class)) {
            String serviceQualifiedName = Utilities.getQualifiedName(service);
            if (!duplicates.add(serviceQualifiedName)) {
                emitError(element, servicesAnnotation, "Duplicate entry `%s` found in `@%s` for `%s` registration.%n" +
                                "To resolve this, remove the duplicate.", serviceQualifiedName, servicesName, factoryName);
                continue;
            }
            Element serviceElement = service.asElement();
            if (isHandWritten(serviceElement)) {
                continue;
            }
            DeclaredType presentBridgeAnnotationType = null;
            boolean registered = false;
            for (DeclaredType bridgeAnnotationType : bridgeAnnotationTypes) {
                if (processor.getAnnotation(serviceElement, bridgeAnnotationType) != null) {
                    if (presentBridgeAnnotationType == null) {
                        presentBridgeAnnotationType = bridgeAnnotationType;
                    }
                    registered |= hasBridgeAnnotation(serviceElement, bridgeAnnotationType, factory);
                }
            }
            CharSequence serviceSimpleName = Utilities.getSimpleName(service);
            if (presentBridgeAnnotationType == null) {
                emitError(element, servicesAnnotation, "`%s` is listed in `@%s`, but has no bridge annotation.%n" +
                                "To resolve this, annotate `%s` with `@%s`, `@%s`, `@%s`, or `@%s` referring to `%s`.",
                                serviceSimpleName, servicesName, serviceSimpleName,
                                Utilities.getTypeName(bridgeAnnotationTypes.get(0)), Utilities.getTypeName(bridgeAnnotationTypes.get(1)),
                                Utilities.getTypeName(bridgeAnnotationTypes.get(2)), Utilities.getTypeName(bridgeAnnotationTypes.get(3)), factoryName);
            } else if (!registered) {
                CharSequence bridgeName = Utilities.getTypeName(presentBridgeAnnotationType);
                emitError(element, servicesAnnotation, "`%s` is listed in `@%s`, but its `@%s.factory` does not refer to `%s`.%n" +
                                "To resolve this, set `@%s.factory = %s` on `%s`.",
                                serviceSimpleName, servicesName, bridgeName, factoryName, bridgeName, factoryName, serviceSimpleName);
            }
        }
        // Nothing to generate, the services are generated by the factory parsers.
        return null;
    }

    private boolean isHandWritten(Element service) {
        for (AbstractFactoryParser parser : handWrittenServiceParsers) {
            if (parser.isHandWritten(service)) {
                return true;
            }
        }
        return false;
    }

    @Override
    AbstractBridgeGenerator createGenerator(DefinitionData definitionData) {
        throw new UnsupportedOperationException("Should not reach here");
    }
}
