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

import java.lang.foreign.SymbolLookup;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Configures a native isolate that uses the Panama transport, available on JDK 22 or later.
 * <p>
 * An optional library lookup can be supplied to reuse an already loaded isolate library.
 * <p>
 * The caller retains ownership of the supplied lookup and its backing resources. If the lookup is
 * backed by an arena, that arena must remain alive until all isolates using the lookup have been
 * torn down. Supplying a lookup does not transfer ownership of its arena to the native bridge.
 *
 * @see NativeIsolateConfig
 * @see Builder#libraryLookup(SymbolLookup)
 */
public final class PanamaNativeIsolateConfig extends NativeIsolateConfig {

    private final SymbolLookup libraryLookup;

    PanamaNativeIsolateConfig(Path isolateLibrary,
                    Map<String, Object> nativeIsolateHandlerOptions,
                    Supplier<ThreadLocal<NativeIsolateThread>> threadLocalFactory,
                    Consumer<? super NativeIsolate> onIsolateTearDown,
                    SymbolLookup libraryLookup) {
        super(isolateLibrary, nativeIsolateHandlerOptions, threadLocalFactory, onIsolateTearDown);
        this.libraryLookup = libraryLookup;
    }

    /**
     * Returns the caller-supplied lookup for resolving symbols in the isolate library.
     *
     * @return the supplied {@link SymbolLookup}, or {@code null} if none was
     *         configured
     */
    public SymbolLookup getLibraryLookup() {
        return libraryLookup;
    }

    /**
     * Creates a builder for an isolate that uses the Panama transport.
     *
     * @param isolateLibrary the path to the isolate library
     * @return a new builder
     * @throws IllegalStateException if the current JDK is older than JDK 22
     * @throws NullPointerException if {@code isolateLibrary} is {@code null}
     */
    public static Builder newBuilder(Path isolateLibrary) {
        if (Runtime.version().feature() < 22) {
            throw new IllegalStateException("Not supported on JDK older than JDK-22");
        }
        return new Builder(isolateLibrary);
    }

    /**
     * Builds a Panama isolate configuration with an optional caller-owned library lookup.
     */
    public static final class Builder extends NativeIsolateConfig.Builder {

        private SymbolLookup libraryLookup;

        Builder(Path isolateLibrary) {
            super(isolateLibrary);
        }

        /**
         * Sets the lookup used to resolve symbols in the isolate library.
         * <p>
         * The caller retains ownership of the lookup and must keep its backing resources alive until all isolates using it have
         * been torn down.
         *
         * @param lookup the non-null library lookup
         * @return this builder
         * @throws NullPointerException if {@code lookup} is {@code null}
         */
        public Builder libraryLookup(SymbolLookup lookup) {
            Objects.requireNonNull(lookup, "Lookup must be non-null");
            this.libraryLookup = lookup;
            return this;
        }

        /**
         * Builds a configuration for the Panama transport.
         *
         * @return the new configuration
         */
        @Override
        public PanamaNativeIsolateConfig build() {
            return new PanamaNativeIsolateConfig(isolateLibrary, nativeIsolateHandlerOptions,
                            threadLocalFactory, isolateTearDownHandler, libraryLookup);
        }
    }
}
