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
import org.graalvm.nativebridge.processor.AbstractBridgeParser.MarshallerData;
import org.graalvm.nativebridge.processor.AbstractServiceParser.ServiceDefinitionData;

import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import java.util.Collection;
import java.util.List;
import java.util.Set;

final class CompositeServiceDefinition extends ServiceDefinitionData implements CompositeDefinition {

    final List<ServiceDefinitionData> delegates;

    private CompositeServiceDefinition(DeclaredType annotatedType, DeclaredType serviceType, DeclaredType peerType,
                    DeclaredType factory, boolean mutable,
                    Collection<AbstractServiceParser.MethodData> toGenerate,
                    List<? extends VariableElement> annotatedTypeConstructorParams,
                    List<? extends CodeBuilder.Parameter> peerConstructorParams,
                    ExecutableElement customDispatchAccessor,
                    ExecutableElement customReceiverAccessor,
                    DeclaredType marshallerConfig, MarshallerData throwableMarshaller,
                    Set<DeclaredType> ignoreAnnotations, Set<DeclaredType> marshallerAnnotations,
                    List<ServiceDefinitionData> delegates) {
        super(annotatedType, serviceType, peerType, factory, mutable, toGenerate, annotatedTypeConstructorParams,
                        peerConstructorParams, customDispatchAccessor, customReceiverAccessor, marshallerConfig, throwableMarshaller,
                        ignoreAnnotations, marshallerAnnotations);
        this.delegates = delegates;
    }

    @Override
    public List<? extends DefinitionData> getDelegates() {
        return delegates;
    }

    @Override
    <T extends DefinitionData> T as(Class<T> clazz) {
        T result = super.as(clazz);
        if (result == null) {
            for (ServiceDefinitionData delegate : delegates) {
                result = delegate.as(clazz);
                if (result != null) {
                    break;
                }
            }
        }
        return result;
    }

    static CompositeServiceDefinition create(List<ServiceDefinitionData> delegates) {
        ServiceDefinitionData delegate = delegates.get(0);
        return new CompositeServiceDefinition(delegate.annotatedType, delegate.serviceType, delegate.peerType,
                        delegate.factory, delegate.mutable, delegate.toGenerate, delegate.annotatedTypeConstructorParams,
                        delegate.peerConstructorParams, delegate.customDispatchAccessor, delegate.customReceiverAccessor, delegate.marshallerConfig,
                        delegate.throwableMarshaller, delegate.ignoreAnnotations, delegate.marshallerAnnotations, delegates);
    }
}
