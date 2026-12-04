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

import javax.lang.model.element.Element;
import javax.lang.model.type.DeclaredType;
import java.util.ArrayList;
import java.util.List;

abstract class CompositeParser extends AbstractBridgeParser {

    final List<? extends AbstractBridgeParser> delegates;

    CompositeParser(NativeBridgeProcessor processor,
                    NativeBridgeTypeCache types,
                    DeclaredType handledAnnotation,
                    List<? extends AbstractBridgeParser> delegates) {
        super(processor, types, handledAnnotation);
        this.delegates = delegates;
    }

    @Override
    DefinitionData parseElement(Element element) {
        if (delegates.size() == 1) {
            return delegates.get(0).parse(element);
        } else {
            List<DefinitionData> results = new ArrayList<>();
            for (AbstractBridgeParser delegate : delegates) {
                DefinitionData delegateResult = delegate.parse(element);
                if (delegateResult == null) {
                    results = null;
                } else if (results != null) {
                    results.add(delegateResult);
                }
            }
            return results != null ? createCompositeDefinition(results) : null;
        }
    }

    abstract DefinitionData createCompositeDefinition(List<DefinitionData> results);

    @Override
    AbstractBridgeGenerator createGenerator(DefinitionData definitionData) {
        if (delegates.size() == 1) {
            if (definitionData instanceof CompositeDefinition) {
                throw new IllegalArgumentException("Expected a single definition data for single parser");
            }
            return delegates.get(0).createGenerator(definitionData);
        } else {
            if (!(definitionData instanceof CompositeDefinition compositeFactoryDefinition)) {
                throw new IllegalArgumentException("Expected composite definition data for multiple parsers");
            }
            List<? extends DefinitionData> definitionDelegates = compositeFactoryDefinition.getDelegates();
            if (delegates.size() != definitionDelegates.size()) {
                throw new IllegalArgumentException("Expected " + delegates.size() + " definitions for parsers " + delegates + ", got " + definitionDelegates);
            }
            List<AbstractBridgeGenerator> results = new ArrayList<>();
            for (int i = 0; i < delegates.size(); i++) {
                results.add(delegates.get(i).createGenerator(definitionDelegates.get(i)));
            }
            return CompositeBridgeGenerator.create(definitionData, results);
        }
    }
}
