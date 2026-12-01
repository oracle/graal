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

import java.util.List;

import org.graalvm.nativebridge.processor.AbstractBridgeParser.BaseTypeCache;
import org.graalvm.nativebridge.processor.AbstractBridgeParser.DefinitionData;
import org.graalvm.nativebridge.processor.NativeBridgeProcessor.CompilationUnitFactory;

final class CompositeBridgeGenerator extends AbstractBridgeGenerator {

    private final List<AbstractBridgeGenerator> delegates;

    CompositeBridgeGenerator(AbstractBridgeParser parser,
                    DefinitionData definitionData,
                    BaseTypeCache typeCache,
                    List<AbstractBridgeGenerator> delegates) {
        super(parser, definitionData, typeCache);
        this.delegates = delegates;
    }

    static CompositeBridgeGenerator create(DefinitionData definitionData,
                    List<AbstractBridgeGenerator> delegates) {
        AbstractBridgeGenerator delegate = delegates.get(0);
        return new CompositeBridgeGenerator(delegate.getParser(), definitionData, delegate.getTypeCache(), delegates);
    }

    @Override
    List<AbstractBridgeGenerator> unwrap() {
        return delegates;
    }

    @Override
    void configureMultipleDefinitions(List<DefinitionData> otherDefinitions) {
        for (AbstractBridgeGenerator delegate : delegates) {
            delegate.configureMultipleDefinitions(otherDefinitions);
        }
    }

    /**
     * Returns {@link CompilationUnitFactory} from the first generator.
     * All delegates must share the same {@link CompilationUnitFactory}.
     */
    @Override
    CompilationUnitFactory getCompilationUnitFactory() {
        return delegates.get(0).getCompilationUnitFactory();
    }

    @Override
    void generateFields(CodeBuilder builder, CharSequence targetClassSimpleName) {
        for (AbstractBridgeGenerator delegate : delegates) {
            delegate.generateFields(builder, targetClassSimpleName);
        }
    }

    @Override
    void generateAPI(CodeBuilder builder, CharSequence targetClassSimpleName) {
        boolean first = true;
        for (AbstractBridgeGenerator delegate : delegates) {
            if (first) {
                first = false;
            } else {
                builder.emptyLine();
            }
            delegate.generateAPI(builder, targetClassSimpleName);
        }
    }

    @Override
    void generateImpl(CodeBuilder builder, CharSequence targetClassSimpleName) {
        boolean first = true;
        for (AbstractBridgeGenerator delegate : delegates) {
            if (first) {
                first = false;
            } else {
                builder.emptyLine();
            }
            delegate.generateImpl(builder, targetClassSimpleName);
        }
    }
}
