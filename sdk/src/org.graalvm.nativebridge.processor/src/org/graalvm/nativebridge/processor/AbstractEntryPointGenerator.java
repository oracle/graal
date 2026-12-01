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

import org.graalvm.nativebridge.processor.AbstractEntryPointParser.TypeCache;
import org.graalvm.nativebridge.processor.AbstractBridgeParser.DefinitionData;

import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import java.util.EnumSet;
import java.util.List;

abstract class AbstractEntryPointGenerator extends AbstractBridgeGenerator {

    private final String generatedClassNameSuffix;
    private final DeclaredType serviceInterface;

    AbstractEntryPointGenerator(AbstractBridgeParser parser, DefinitionData definition, TypeCache typeCache,
                    String generatedClassNameSuffix, DeclaredType serviceInterface) {
        super(parser, definition, typeCache);
        this.generatedClassNameSuffix = generatedClassNameSuffix;
        this.serviceInterface = serviceInterface;
    }

    @Override
    final TypeCache getTypeCache() {
        return (TypeCache) super.getTypeCache();
    }

    @Override
    final AbstractEntryPointParser.EntryPointDefinitionData getDefinition() {
        return (AbstractEntryPointParser.EntryPointDefinitionData) super.getDefinition();
    }

    @Override
    final void configureMultipleDefinitions(List<DefinitionData> otherDefinitions) {
        if (!getDefinition().excluded) {
            for (DefinitionData otherDefinition : otherDefinitions) {
                AbstractEntryPointParser.EntryPointDefinitionData entryPointDefinitionData = otherDefinition.as(AbstractEntryPointParser.EntryPointDefinitionData.class);
                if (entryPointDefinitionData != null) {
                    entryPointDefinitionData.excluded = true;
                }
            }
        }
    }

    @Override
    void generateAPI(CodeBuilder builder, CharSequence targetClassSimpleName) {
    }

    @Override
    NativeBridgeProcessor.CompilationUnitFactory getCompilationUnitFactory() {
        return new NativeBridgeProcessor.CompilationUnitFactory() {
            @Override
            public NativeBridgeProcessor.CompilationUnit createCompilationUnit(NativeBridgeProcessor processor, TypeElement annotatedElement) {
                PackageElement owner = Utilities.getEnclosingPackageElement(annotatedElement);
                CodeBuilder builder = new CodeBuilder(owner, processor.typeUtils(), getTypeCache());
                String name = "";
                for (Element current = annotatedElement; current.getKind().isClass() || current.getKind().isInterface(); current = current.getEnclosingElement()) {
                    String simpleName = current.getSimpleName().toString();
                    if (name.isEmpty()) {
                        name = simpleName;
                    } else {
                        name = simpleName + name;
                    }
                }
                name = name + generatedClassNameSuffix;
                builder.classStart(EnumSet.of(Modifier.PUBLIC, Modifier.FINAL), name, null, List.of(serviceInterface));
                builder.indent();
                String service = Utilities.getQualifiedName(serviceInterface);
                /*
                 * Write a per-provider registration file under META-INF/nativebridge-entry-points/ instead
                 * of directly into META-INF/services/. Each file is named after the provider class
                 * and contains the service interface it implements.
                 *
                 * During archiving, NativeBridgeArchiveParticipant (mx_sdk.py) collects all files
                 * from META-INF/nativebridge-entry-points/ and merges them into the canonical
                 * META-INF/services/ entries.
                 *
                 * The indirection is required for correctness under incremental compilation.
                 */
                processor.createRegistrationFile("nativebridge-entry-points", owner.getQualifiedName() + "." + name, service, annotatedElement);
                return new NativeBridgeProcessor.CompilationUnit(processor, builder, annotatedElement, name);
            }
        };
    }
}
