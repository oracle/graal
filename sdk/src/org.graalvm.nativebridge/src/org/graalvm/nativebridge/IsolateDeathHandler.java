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
package org.graalvm.nativebridge;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Specifies how generated bridge code maps an {@link IsolateDeathException} to a domain-specific
 * exception.
 * <p>
 * Without a handler, generated bridge code propagates the {@link IsolateDeathException}. An
 * annotation on a bridge type supplies the default handler for its generated methods; an annotation
 * on a method overrides that default.
 * <p>
 * The specified class must declare a static method named {@code handleIsolateDeath} that is
 * accessible from the generated bridge code. Its declared return type must be
 * {@link RuntimeException}. The method must accept the following two parameters, in
 * order:
 * <ul>
 * <li>The receiver of the failed operation (the {@link ForeignObject} instance). The parameter type
 * must accept the annotated bridge type, for example {@link Object}.</li>
 * <li>The {@link IsolateDeathException} that was caught.</li>
 * </ul>
 * <p>
 * On normal return, the handler must return a non-null exception, which the generated bridge code
 * throws using {@code throw Handler.handleIsolateDeath(receiver, exception)}. Alternatively, the
 * handler may throw an unchecked exception or an {@link Error} directly. It may also declare and
 * throw checked exceptions, but each such exception must appear in the {@code throws} clause of
 * every bridged method that uses the handler. The return type enables generated code to express
 * this unconditional throw even when the handler always throws rather than returns.
 * <p>
 * Example:
 *
 * <pre>{@code
 * final class CancelOnIsolateDeath {
 *     static RuntimeException handleIsolateDeath(Object receiver, IsolateDeathException ex) {
 *         throw new CancelExecutionException();
 *     }
 * }
 * }</pre>
 *
 * @see IsolateDeathException
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.SOURCE)
public @interface IsolateDeathHandler {

    /**
     * Returns the class declaring the isolate death handler method.
     */
    Class<?> value();
}
