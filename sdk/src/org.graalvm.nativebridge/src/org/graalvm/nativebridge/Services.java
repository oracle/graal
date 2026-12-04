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
package org.graalvm.nativebridge;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Lists the services exchanged with an {@link Isolate} created by the factory generated for the
 * annotated type. The annotation is required on every type registering a factory, that is a type
 * annotated by {@link GenerateHotSpotToNativeFactory}, {@link GenerateNativeToNativeFactory} or
 * {@link GenerateProcessToProcessFactory}; a type missing it is rejected by the native bridge
 * processor.
 * <p>
 * A single list is shared by all factory registrations on the type, so every transport exports the
 * same services under the same ids. This is why the services are declared by a separate annotation
 * rather than by an attribute of each factory annotation, where the lists could drift apart.
 *
 * @see GenerateHotSpotToNativeFactory
 * @see GenerateNativeToNativeFactory
 * @see GenerateProcessToProcessFactory
 */
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.TYPE)
public @interface Services {

    /**
     * Defines services that can be invoked within the created {@link Isolate}.
     * <p>
     * Every listed service must be annotated by the service annotation matching the factory
     * registration, such as {@link GenerateHotSpotToNativeBridge}, and that annotation's
     * {@code factory} attribute must refer back to the annotated type.
     * <p>
     * The {@code initialService} of a factory registration does not need to be listed, it is added
     * automatically when absent.
     */
    Class<?>[] value();
}
