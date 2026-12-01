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
package com.oracle.truffle.api.impl;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Map;
import java.util.Set;

import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.SandboxPolicy;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.ThreadScope;
import org.graalvm.polyglot.io.FileSystem;
import org.graalvm.polyglot.io.MessageTransport;
import org.graalvm.polyglot.io.ProcessHandler;

final class DefaultPolyglotIsolateSupport extends Accessor.PolyglotIsolateSupport {

    DefaultPolyglotIsolateSupport() {
        super(true);
    }

    @Override
    public boolean isSupported() {
        return false;
    }

    @Override
    public boolean isIsolateGuest() {
        return false;
    }

    @Override
    public boolean isIsolateHost() {
        return false;
    }

    @Override
    public boolean hasIsolateLibraryForLanguages(Set<String> languageIds) {
        return false;
    }

    @Override
    public Collection<Set<String>> getAvailableIsolatedLanguages() {
        return Set.of();
    }

    @Override
    public Engine buildIsolatedEngine(AbstractPolyglotImpl polyglot, Engine localEngine, String[] isolateLanguages, String[] permittedLanguages, SandboxPolicy sandboxPolicy,
                    OutputStream out, OutputStream err, InputStream in, Map<String, String> options, Map<String, String> systemPropertiesOptions, boolean useSystemProperties,
                    boolean allowExperimentalOptions, boolean boundEngine, MessageTransport messageInterceptor, boolean registerInActiveEngines, boolean externalProcess, long stackHeadRoom,
                    String isolateLibrary, String isolateLauncher) {
        throw unavailable();
    }

    @Override
    public ThreadScope createThreadScope(AbstractPolyglotImpl polyglot) {
        throw unavailable();
    }

    @Override
    public boolean isInCurrentEngineHostCallback(Object engine) {
        throw unavailable();
    }

    @Override
    public boolean isDefaultProcessHandler(ProcessHandler processHandler) {
        throw unavailable();
    }

    @Override
    public boolean isInternalFileSystem(FileSystem fileSystem) {
        throw unavailable();
    }

    @Override
    public <T extends Throwable> T mergeHostStackTrace(Throwable forException, T hostException) {
        throw unavailable();
    }

    @Override
    public Object getEmbedderExceptionStackTrace(Object engine, Throwable exception, boolean fromHost) {
        throw unavailable();
    }

    @Override
    public Object getIsolate(Object engine) {
        throw unavailable();
    }

    @Override
    public void invokeCleaners() {
        throw unavailable();
    }

    @Override
    public void triggerIsolateGC(Object engine) {
        throw unavailable();
    }

    @Override
    public Path dumpIsolateHeap(Object engine, Path folder) {
        throw unavailable();
    }

    @Override
    public long getHostStackHeadRoom(Object engine) {
        throw unavailable();
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("Polyglot isolate support requires JDK 22 or later and the org.graalvm.truffle:truffle-isolate artifact.");
    }
}
