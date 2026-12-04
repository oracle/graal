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

import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import java.util.List;
import java.util.Set;

abstract class AbstractFactoryGenerator extends AbstractBridgeGenerator {

    private static final String SERVICE_ORDERING_FIELD = "SERVICE_ORDERING";

    AbstractFactoryGenerator(AbstractBridgeParser parser, AbstractBridgeParser.DefinitionData definitionData, NativeBridgeTypeCache typeCache) {
        super(parser, definitionData, typeCache);
    }

    @Override
    NativeBridgeTypeCache getTypeCache() {
        return (NativeBridgeTypeCache) super.getTypeCache();
    }

    final void generateServiceIds(CodeBuilder builder, CharSequence startPointFactoryName, List<DeclaredType> services) {
        generateServicesMap(builder, startPointFactoryName, services);
        builder.emptyLine();
        generateLookupServiceId(builder);
    }

    private void generateServicesMap(CodeBuilder builder, CharSequence startPointFactoryName, List<DeclaredType> services) {
        DeclaredType classType = types.getDeclaredType((TypeElement) getTypeCache().clazz.asElement(), types.getWildcardType(null, null));
        DeclaredType integerType = (DeclaredType) types.boxedClass(types.getPrimitiveType(TypeKind.INT)).asType();
        DeclaredType mapType = types.getDeclaredType((TypeElement) getTypeCache().map.asElement(), classType, integerType);
        builder.lineStart().writeModifiers(Set.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)).space().write(mapType).space().write(SERVICE_ORDERING_FIELD).lineEnd(";");
        builder.lineEnd("");
        builder.line("static {");
        builder.indent();
        builder.lineStart(SERVICE_ORDERING_FIELD).write(" = ").newInstance((DeclaredType) types.erasure(getTypeCache().hashMap), List.of()).lineEnd(";");
        int index = 0;
        if (startPointFactoryName != null) {
            builder.lineStart().invoke(SERVICE_ORDERING_FIELD, "put", startPointFactoryName + ".class", Integer.toString(index)).lineEnd(";");
        }
        index++;
        for (DeclaredType service : services) {
            CharSequence serviceClassLiteral = new CodeBuilder(builder).classLiteral(service).build();
            builder.lineStart().invoke(SERVICE_ORDERING_FIELD, "put", serviceClassLiteral, Integer.toString(index++)).lineEnd(";");
        }
        builder.dedent();
        builder.line("}");
    }

    private void generateLookupServiceId(CodeBuilder builder) {
        DeclaredType foreignObjectClass = types.getDeclaredType((TypeElement) getTypeCache().clazz.asElement(), types.getWildcardType(null, null));
        CharSequence foreignObjectVar = "foreignObject";
        CodeBuilder.Parameter[] params = new CodeBuilder.Parameter[]{CodeBuilder.newParameter(foreignObjectClass, foreignObjectVar)};
        builder.methodStart(Set.of(Modifier.STATIC), "lookupServiceId", types.getPrimitiveType(TypeKind.INT), List.of(params), List.of());
        builder.indent();
        CharSequence idVar = "id";
        builder.lineStart().write(types.getPrimitiveType(TypeKind.INT)).space().write(idVar).write(" = ").invoke(SERVICE_ORDERING_FIELD, "getOrDefault", foreignObjectVar, "-1").lineEnd(";");
        builder.lineStart("if (").write(idVar).lineEnd(" == -1) {");
        builder.indent();
        CharSequence message = new CodeBuilder(builder).stringLiteral("Unregistered foreign object ").write(" + ").write(foreignObjectVar).write(" + ").stringLiteral(
                        ". Add the class into @GenerateProcessToProcessFactory.services in the " + Utilities.getSimpleName(getDefinition().annotatedType) + " registration.").build();
        builder.lineStart("throw ").newInstance(getTypeCache().illegalArgumentException, message).lineEnd(";");
        builder.dedent();
        builder.line("}");
        builder.lineStart("return ").write(idVar).lineEnd(";");
        builder.dedent();
        builder.line("}");
    }
}
