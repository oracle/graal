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

import org.graalvm.nativebridge.processor.AbstractBridgeParser.DefinitionData;
import org.graalvm.nativebridge.processor.AbstractEntryPointParser.TypeCache;

import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

final class PanamaEntryPointGenerator extends AbstractEntryPointGenerator {

    PanamaEntryPointGenerator(AbstractBridgeParser parser, DefinitionData definition, TypeCache typeCache) {
        super(parser, definition, typeCache, "PanamaProvider", typeCache.panamaEntryPointProvider);
    }

    @Override
    void generateImpl(CodeBuilder builder, CharSequence targetClassSimpleName) {
        AbstractEntryPointParser.EntryPointDefinitionData definition = getDefinition();
        if (definition.excluded) {
            return;
        }
        builder.lineStart().annotation(getTypeCache().override, null).lineEnd("");
        TypeMirror methodHandles = types.getArrayType(getTypeCache().methodHandle);
        builder.methodStart(EnumSet.of(Modifier.PUBLIC), "getEntryPoints", methodHandles, List.of(), List.of());
        builder.indent();
        builder.line("try {");
        builder.indent();
        CharSequence annotatedTypeBinaryName = getParser().processor.env().getElementUtils().getBinaryName(definition.annotatedElement);
        builder.lineStart().write(getTypeCache().clazz).space().write("entryPointClass = ").invokeStatic(getTypeCache().clazz, "forName",
                        new CodeBuilder(builder).stringLiteral(annotatedTypeBinaryName).build(), "false", "getClass().getClassLoader()").lineEnd(";");
        CharSequence lookup = new CodeBuilder(builder).invokeStatic(getTypeCache().methodHandles, "lookup").build();
        builder.lineStart().write(getTypeCache().methodHandlesLookup).space().write("lookup = ").invokeStatic(getTypeCache().methodHandles, "privateLookupIn", "entryPointClass", lookup).lineEnd(";");
        builder.lineStart("return ").newArray(getTypeCache().methodHandle, "").lineEnd(" {");
        builder.indent();
        List<ExecutableElement> entryPoints = ElementFilter.methodsIn(definition.annotatedElement.getEnclosedElements()).stream().filter((method) -> getParser().processor.getAnnotation(method,
                        getTypeCache().panamaEntryPoint) != null).toList();
        for (ExecutableElement entryPoint : entryPoints) {
            List<CharSequence> signature = new ArrayList<>(entryPoint.getParameters().size() + 1);
            signature.add(new CodeBuilder(builder).classLiteral(entryPoint.getReturnType()).build());
            entryPoint.getParameters().stream().map((parameter) -> new CodeBuilder(builder).classLiteral(parameter.asType()).build()).forEach(signature::add);
            CharSequence methodType = new CodeBuilder(builder).invokeStatic(getTypeCache().methodType, "methodType", signature.toArray(new CharSequence[0])).build();
            CharSequence methodName = new CodeBuilder(builder).stringLiteral(entryPoint.getSimpleName()).build();
            builder.lineStart().invoke("lookup", "findStatic", "entryPointClass", methodName, methodType).lineEnd(",");
        }
        builder.dedent();
        builder.line("};");
        builder.dedent();
        builder.lineStart("} catch (").write(getTypeCache().reflectiveOperationException).space().write("reflectiveException").lineEnd(") {");
        builder.indent();
        builder.lineStart("throw ").newInstance(getTypeCache().runtimeException, "reflectiveException").lineEnd(";");
        builder.dedent();
        builder.line("}");
        builder.dedent();
        builder.line("}");
    }
}
