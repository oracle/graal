/*
 * Copyright (c) 2017, 2026, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.polyglot;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.invoke.MethodHandles;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Type;
import java.net.URI;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.AccessController;
import java.security.PrivilegedAction;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.Level;

import org.graalvm.home.HomeFinder;
import org.graalvm.home.Version;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.c.type.WordPointer;
import org.graalvm.options.OptionDescriptor;
import org.graalvm.options.OptionDescriptors;
import org.graalvm.polyglot.HostAccess.MutableTargetMapping;
import org.graalvm.polyglot.HostAccess.TargetMappingPrecedence;
import org.graalvm.polyglot.PolyglotException.StackFrame;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.AbstractContextDispatch;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.AbstractEngineDispatch;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.AbstractExceptionDispatch;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.AbstractInstrumentDispatch;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.AbstractLanguageDispatch;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.AbstractSourceDispatch;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.AbstractSourceSectionDispatch;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.AbstractStackFrameImpl;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.AbstractValueDispatch;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.IOAccessor;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl.ManagementAccess;
import org.graalvm.polyglot.io.ByteSequence;
import org.graalvm.polyglot.io.FileSystem;
import org.graalvm.polyglot.io.IOAccess;
import org.graalvm.polyglot.io.MessageTransport;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyDate;
import org.graalvm.polyglot.proxy.ProxyDuration;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyHashMap;
import org.graalvm.polyglot.proxy.ProxyInstant;
import org.graalvm.polyglot.proxy.ProxyInstantiable;
import org.graalvm.polyglot.proxy.ProxyIterable;
import org.graalvm.polyglot.proxy.ProxyIterator;
import org.graalvm.polyglot.proxy.ProxyNativeObject;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.graalvm.polyglot.proxy.ProxyTime;
import org.graalvm.polyglot.proxy.ProxyTimeZone;

/**
 * An execution engine for Graal {@linkplain Language guest languages} that allows to inspect the
 * the installed {@link #getLanguages() guest languages}, {@link #getInstruments() instruments} and
 * their available options.
 * <p>
 * By default every context creates its own {@link Engine engine} instance implicitly when
 * {@link Context.Builder#build() instantiated}. Multiple contexts can use an
 * {@link Context.Builder#engine(Engine) explicit engine} when using a context builder. If contexts
 * share the same engine instance then they share instruments and their configuration.
 * <p>
 * It can be useful to {@link Engine#create() create} an engine instance without a context to only
 * access meta-data for installed languages, instruments and their available options.
 *
 * @since 19.0
 */
public final class Engine implements AutoCloseable {

    private static volatile Throwable initializationException;
    private static volatile boolean shutdownHookInitialized;
    private static final Set<CleanableReference<Engine>> ENGINES = Collections.synchronizedSet(new HashSet<>());

    final AbstractEngineDispatch dispatch;
    final Object receiver;
    final Engine currentAPI;
    /**
     * Strong reference to the creator {@link Engine} to prevent it from being garbage collected and
     * closed while API {@link Engine} is still reachable.
     */
    final Engine creatorEngine;

    @SuppressWarnings("unchecked")
    <T> Engine(AbstractEngineDispatch dispatch, T receiver) {
        this.dispatch = dispatch;
        this.receiver = receiver;
        this.currentAPI = new Engine(this);
        this.creatorEngine = this;
    }

    @SuppressWarnings("unchecked")
    private <T> Engine(Engine engine) {
        this.dispatch = engine.dispatch;
        this.receiver = engine.receiver;
        this.currentAPI = null;
        this.creatorEngine = engine;
    }

    private static final class ImplHolder {
        private static AbstractPolyglotImpl IMPL = initEngineImpl();

        /**
         * Performs context pre-initialization.
         *
         * NOTE: this method is called reflectively by downstream projects
         * (com.oracle.svm.truffle.TruffleBaseFeature).
         */
        @SuppressWarnings("unused")
        private static void preInitializeEngine() {
            IMPL.preInitializeEngine();
        }

        /**
         * Clears the pre-initialized engine.
         *
         * NOTE: this method is called reflectively by downstream projects
         * (com.oracle.svm.truffle.TruffleBaseFeature).
         */
        @SuppressWarnings("unused")
        private static void resetPreInitializedEngine() {
            IMPL.resetPreInitializedEngine();
        }

        /**
         * Support for Context pre-initialization debugging in HotSpot.
         */
        private static void debugContextPreInitialization() {
            if (!ImageInfo.inImageCode() && System.getProperty("polyglot.image-build-time.PreinitializeContexts") != null) {
                IMPL.preInitializeEngine();
            }
        }

        static {
            debugContextPreInitialization();
        }
    }

    /**
     * Gets a map of all installed languages with the language id as key and the language object as
     * value. The returned map is unmodifiable and might be used from multiple threads.
     *
     * @since 19.0
     */
    @SuppressWarnings("unchecked")
    public Map<String, Language> getLanguages() {
        try {
            return (Map<String, Language>) (Map<String, ?>) dispatch.getLanguages(receiver);
        } finally {
            Reference.reachabilityFence(creatorEngine);
        }
    }

    /**
     * Gets all installed instruments of this engine. An instrument alters and/or monitors the
     * execution of guest language source code. Common examples for instruments are debuggers,
     * profilers, or monitoring tools. Instruments are enabled via {@link Instrument#getOptions()
     * options} passed to the {@link Builder#option(String, String) engine} when the engine or
     * context is constructed.
     *
     * @since 19.0
     */
    @SuppressWarnings("unchecked")
    public Map<String, Instrument> getInstruments() {
        try {
            return (Map<String, Instrument>) (Map<String, ?>) dispatch.getInstruments(receiver);
        } finally {
            Reference.reachabilityFence(creatorEngine);
        }
    }

    /**
     * Returns all options available for the engine. The engine offers options with the following
     * {@link OptionDescriptor#getKey() groups}:
     * <ul>
     * <li><b>engine</b>: options to configure the behavior of this engine.
     * <li><b>compiler</b>: options to configure the behavior of the compiler.
     * </ul>
     * The language and instrument specific options need to be retrieved using
     * {@link Instrument#getOptions()} or {@link Language#getOptions()}.
     *
     * @see Language#getOptions() To get a list of options for a language.
     * @see Instrument#getOptions() To get a list of options for an instrument.
     * @see Builder#option(String, String) To set an option for an engine, language, or instrument.
     * @see Context.Builder#option(String, String) To set an option for a context.
     *
     * @since 19.0
     */
    public OptionDescriptors getOptions() {
        try {
            return dispatch.getOptions(receiver);
        } finally {
            Reference.reachabilityFence(creatorEngine);
        }
    }

    /**
     * Gets the version string of the engine in an unspecified format.
     *
     * @since 19.0
     */
    @SuppressWarnings("static-method")
    public String getVersion() {
        return dispatch.getVersion(receiver);
    }

    /**
     * Closes this engine and frees up allocated native resources. If there are still open context
     * instances that were created using this engine and they are currently not being executed then
     * they will be closed automatically. If an attempt to close an engine was successful then
     * consecutive calls to close have no effect. If a context is cancelled then the currently
     * executing thread will throw a {@link PolyglotException}. The exception indicates that it was
     * {@link PolyglotException#isCancelled() cancelled}.
     *
     * @param cancelIfExecuting if <code>true</code> then currently executing contexts will be
     *            cancelled, else an {@link IllegalStateException} is thrown.
     * @since 19.0
     */
    public void close(boolean cancelIfExecuting) {
        if (currentAPI == null) {
            throw new IllegalStateException("Engine instances that were indirectly received using Context.getCurrent() cannot be closed.");
        }
        dispatch.close(receiver, this, cancelIfExecuting);
        Reference.reachabilityFence(creatorEngine);
    }

    /**
     * Closes this engine and frees up allocated native resources. If there are still open context
     * instances that were created using this engine and they are currently not being executed then
     * they will be closed automatically. If an attempt to close the engine was successful then
     * consecutive calls to close have no effect.
     *
     * @throws IllegalStateException if there currently executing open context instances.
     * @see #close(boolean)
     * @see Engine#close()
     * @since 19.0
     */
    @Override
    public void close() {
        close(false);
    }

    /**
     * Stores the auxiliary engine cache to the targetFile without cancellation.
     *
     * @see #storeCache(Path, WordPointer)
     * @see #persistCache(CancellationCallback)
     * @throws UnsupportedOperationException if this engine or the host virtual machine does not
     *             support storing the cache.
     * @since 25.0
     */
    public boolean storeCache(Path targetFile) throws UnsupportedOperationException {
        return dispatch.storeCache(receiver, targetFile, 0L);
    }

    /**
     * Stores the auxiliary engine cache to the {@code targetFile}. If it already exists, the file
     * will be overwritten. The option <code>engine.CacheStoreEnabled</code> must be set to
     * <code>true</code> to use this feature. Stored caches may be loaded by specifying the path
     * using the <code>engine.CacheLoad</code> option.
     * <p>
     * Note that this feature is experimental and only supported on native-image hosts built with
     * auxiliary engine caching enabled.
     * </p>
     *
     * <h3>Basic Usage:</h3>
     *
     * <pre>
     * // Store the engine cache into a file
     * Path store = Files.createTempFile("cache", "engine");
     * try (Engine e = Engine.newBuilder().allowExperimentalOptions(true).option("engine.CacheStoreEnabled", "true").build()) {
     *     try (Context c = Context.newBuilder().engine(e).build()) {
     *         // Evaluate sources, run application
     *     }
     *     e.storeCache(store);
     * }
     *
     * // Load the engine cache from a file
     * try (Engine e = Engine.newBuilder().allowExperimentalOptions(true).option("engine.CacheLoad", store.toAbsolutePath().toString()).build()) {
     *     try (Context c = Context.newBuilder().engine(e).build()) {
     *         // The context should be able to use
     *         // the existing code cache.
     *     }
     * }
     * </pre>
     *
     * <p>
     * See the <a href=
     * "https://github.com/oracle/graal/blob/master/truffle/docs/AuxiliaryEngineCaching.md">
     * documentation</a> on auxiliary engine caching for further details.
     * </p>
     *
     * @param targetFile the file to which the cache is stored
     * @param cancelledWord a native pointer; if set to a non-zero value, the operation is
     *            cancelled. Allows cancellation of the cache store operation through a
     *            <code>cancelled</code> control word. The memory {@code address} pointing to the
     *            control word is polled periodically during storage without guaranteed frequency
     *            and may be delayed by safepoints such as garbage collection. A control word value
     *            of zero must be maintained for the duration of the operation. If a non-zero value
     *            is detected, the operation will be cancelled. A non-null provided pointer must
     *            remain accessible during the entire operation. Providing an invalid or
     *            inaccessible pointer may result in a VM crash.
     * @return <code>true</code> if the file was written; otherwise, <code>false</code>
     * @throws CancellationException if the storeCache operation was cancelled via the
     *             <code>cancelled</code> pointer
     * @throws UnsupportedOperationException if this engine or host virtual machine does not support
     *             cache storage
     * @since 25.0
     */
    public boolean storeCache(Path targetFile, WordPointer cancelledWord) throws CancellationException, UnsupportedOperationException {
        return dispatch.storeCache(receiver, targetFile, cancelledWord.rawValue());
    }

    /**
     * Persists the auxiliary engine cache into an in-memory buffer. The option
     * <code>engine.CacheStoreEnabled</code> must be set to <code>true</code> to use this feature.
     * The returned buffer contains the cache image bytes and can be written to a file by the
     * caller.
     * <p>
     * Note that this feature is experimental and only supported on native-image hosts built with
     * auxiliary engine caching enabled.
     * <p>
     * If {@code callback} is non-null, it is polled periodically to request cancellation.
     * Cancellation support during the low-level auxiliary image persistence phase is only available
     * on hosts that support it; otherwise callback cancellation is limited to the
     * compilation-preparation phase. Implementations that cannot support the callback semantics may
     * throw {@link UnsupportedOperationException}.
     *
     * @param callback callback used to request cancellation, or {@code null} for no cancellation
     * @return a buffer containing the persisted cache image, or {@code null} if no image was
     *         produced, for example because the configured maximum image size was exceeded
     * @throws CancellationException if the persist operation was cancelled via the callback
     * @throws UnsupportedOperationException if this engine or host virtual machine does not support
     *             in-memory cache persistence
     * @since 25.1
     */
    public ByteBuffer persistCache(CancellationCallback callback) {
        return dispatch.persistCache(receiver, callback);
    }

    /**
     * Gets a human-readable name of the polyglot implementation (for example, "Default Truffle
     * Engine" or "Graal Truffle Engine"). The returned value may change without notice. The value
     * is never <code>null</code>.
     *
     * @since 19.0
     */
    public String getImplementationName() {
        return dispatch.getImplementationName(receiver);
    }

    /**
     * {@inheritDoc}
     *
     * @since 25.3
     */
    @Override
    public String toString() {
        try {
            return dispatch.toString(receiver, System.identityHashCode(this), null);
        } finally {
            Reference.reachabilityFence(creatorEngine);
        }
    }

    /**
     * Creates a new engine instance with default configuration. This method is a shortcut for
     * {@link #newBuilder(String...) newBuilder().build()}.
     *
     * @see Context#create(String...) to create a new execution context.
     * @since 19.0
     */
    public static Engine create() {
        return newBuilder().build();
    }

    /**
     * Creates a new engine instance with default configuration with a set of permitted languages.
     * This method is a shortcut for {@link #newBuilder(String...)
     * newBuilder(permittedLanguages).build()}.
     *
     * @see Context#create(String...) to create a new execution context.
     * @since 21.3
     */
    public static Engine create(String... permittedLanguages) {
        return newBuilder(permittedLanguages).build();
    }

    /**
     * Creates a new engine builder that allows to configure an engine instance. This method is
     * equivalent to calling {@link #newBuilder(String...)} with an empty set of permitted
     * languages.
     *
     * @since 21.3
     */
    public static Builder newBuilder() {
        return EMPTY.new Builder(new String[0]);
    }

    /**
     * Creates a new engine builder that allows to configure an engine instance.
     *
     * @param permittedLanguages names of languages permitted in the engine. If no languages are
     *            provided, then all installed languages will be permitted. All contexts created
     *            with this engine will inherit the set of permitted languages.
     * @return a builder that can create a context
     * @since 21.3
     */
    public static Builder newBuilder(String... permittedLanguages) {
        Objects.requireNonNull(permittedLanguages);
        return EMPTY.new Builder(permittedLanguages);
    }

    /**
     * Creates a new engine builder that consumes the given prepared state when
     * {@link Builder#build()} is called. The builder inherits the permitted languages and sandbox
     * policy used to prepare the state. A prepared state can create only one engine. Calling
     * {@code build()} consumes the state even if building the engine fails.
     * <p>
     * Runtime options must be compatible with the prepared state. The options
     * {@code engine.SpecializationStatistics} and {@code engine.AssertProbes}, and the options of
     * retained instruments, must match the preparation configuration. For retained instruments,
     * this includes which options were explicitly set. The experimental-option policy uses the
     * consuming builder's {@link Builder#allowExperimentalOptions(boolean) configuration}.
     *
     * @param state the prepared state to consume
     * @return a builder that can create an engine
     * @throws NullPointerException if {@code state} is {@code null}
     * @since 25.7
     */
    public static Builder newBuilder(Preinitialized state) {
        return EMPTY.new Builder(Objects.requireNonNull(state, "Preinitialized state must not be null."));
    }

    /**
     * Finds the GraalVM home folder.
     *
     * This is equivalent to {@link HomeFinder#getHomeFolder()} which should be preferred.
     *
     * @return the path to a folder containing the GraalVM or {@code null} if it cannot be found
     * @since 19.0
     */
    public static Path findHome() {
        return HomeFinder.getInstance().getHomeFolder();
    }

    /**
     * Returns the sources previously cached by this engine. Only sources may be returned that allow
     * {@link Source.Builder#cached(boolean) caching} (default on). The source cache of the engine
     * is using weak references to refer to the source objects. Calling this method will result in a
     * strong reference to all cached sources of this engine until the returned set is no longer
     * referenced. This method is useful to find out which sources very already evaluated by this
     * engine. This method only returns sources that were evaluated using
     * {@link Context#eval(Source)}. Sources evaluated by the guest application will not be
     * returned. The return set is never <code>null</code> and not modifiable.
     *
     * @since 20.3
     */
    @SuppressWarnings("unchecked")
    public Set<Source> getCachedSources() {
        try {
            return (Set<Source>) (Set<?>) dispatch.getCachedSources(receiver);
        } finally {
            Reference.reachabilityFence(creatorEngine);
        }
    }

    /**
     * Unpacks the language or instrument internal resources specified by the {@code components}
     * into the {@code targetFolder} directory.
     * <p>
     * During execution, the internal resource cache location can be overridden by the following
     * system properties:
     * <ul>
     * <li>{@code polyglot.engine.resourcePath}: Sets the cache location to the given path. The
     * expected folder structure is the structure generated by this method.</li>
     * <li>{@code polyglot.engine.resourcePath.<component>}: Retains the default cache folder but
     * overrides caches for the specified component with the given path. The expected folder
     * structure is {@code targetFolder/<component>}.</li>
     * <li>{@code polyglot.engine.resourcePath.<component>.<resource-id>} : Retains the default
     * cache folder but overrides caches for the specified resource within the component with the
     * given path. The expected folder structure is
     * {@code targetFolder/<component>/<resource-id>}.</li>
     * </ul>
     *
     * @param targetFolder the folder to unpack resources into
     * @param components names of languages or instruments whose resources should be unpacked. If no
     *            languages or instruments are provided, then all installed languages and
     *            instruments are used
     * @return {@code true} if at least one of the {@code components} has associated resources that
     *         were unpacked into {@code targetFolder}
     * @throws IllegalArgumentException if the {@code components} list contains an id of a language
     *             or instrument that is not installed
     * @throws IOException in case of an IO error
     * @since 23.1
     */
    public static boolean copyResources(Path targetFolder, String... components) throws IOException {
        return getImpl().copyResources(targetFolder, components);
    }

    /**
     * Returns whether the current runtime supports optimizing guest language execution.
     * <p>
     * When this method returns {@code false}, guest code runs on the fallback runtime unless a
     * polyglot isolate is used. Embedders can use this method to decide whether to enable isolate
     * execution, for example with
     * {@code Context.newBuilder().spawnIsolate(!Engine.supportsCompilation())}.
     *
     * @return {@code true} if guest language execution can be optimized at run time;
     *         {@code false} if only the fallback runtime is available
     * @since 25.1
     */
    public static boolean supportsCompilation() {
        return getImpl().supportsCompilation();
    }

    static AbstractPolyglotImpl getImpl() {
        try {
            return ImplHolder.IMPL;
        } catch (NoClassDefFoundError e) {
            // Workaround for https://bugs.openjdk.java.net/browse/JDK-8048190
            Throwable cause = initializationException;
            if (cause != null && e.getCause() == null) {
                e.initCause(cause);
            }
            throw e;
        } catch (Throwable e) {
            initializationException = e;
            throw e;
        }
    }

    /*
     * Used internally to load language specific classes.
     */
    static Class<?> loadLanguageClass(String className) {
        return getImpl().loadLanguageClass(className);
    }

    /*
     * Used internally to find all active engines. Do not hold on to the returned collection
     * permanently as this may cause memory leaks.
     */
    @SuppressWarnings("unchecked")
    static Collection<Engine> findActiveEngines() {
        synchronized (ENGINES) {
            List<Engine> result = new ArrayList<>(ENGINES.size());
            for (Reference<Engine> engineRef : ENGINES) {
                Engine engine = engineRef.get();
                if (engine != null) {
                    result.add(engine);
                }
            }
            return result;
        }
    }

    static void validateSandboxPolicy(SandboxPolicy previous, SandboxPolicy policy) {
        Objects.requireNonNull(policy, "The set policy must not be null.");
        if (previous != null && previous.isStricterThan(policy)) {
            throw new IllegalArgumentException(
                            String.format("The sandbox policy %s was set for this builder and the newly set policy %s is less restrictive than the previous policy. " +
                                            "Only equal or more strict policies are allowed. ",
                                            previous, policy));
        }
    }

    static boolean isSystemStream(InputStream in) {
        return System.in == in;
    }

    static boolean isSystemStream(OutputStream out) {
        return System.out == out || System.err == out;
    }

    private static final Engine EMPTY = new Engine(null, null);

    /**
     * Prepared engine state that can be consumed by one {@link Builder#build() engine build}.
     * Prepared state is useful for retaining initialized languages and cached code in a native
     * image. It may also be used on HotSpot to test preparation and consumption behavior, but does
     * not provide an image-startup benefit there.
     * <p>
     * A prepared state is thread-safe and one-shot. A call to {@link Builder#build()} consumes the
     * state even if building the engine fails. An unused state should be {@linkplain #close()
     * closed} to release its resources.
     * <p>
     * To persist prepared state in a native image, store it in a static field of a class initialized
     * at image build time. For example:
     *
     * <pre>
     * static final Engine.Preinitialized PREINITIALIZED =
     *                 Engine.newBuilder("js").preinitialize(1, engine -&gt; {
     *                     try (Context context = Context.newBuilder("js").engine(engine).build()) {
     *                         context.eval("js", "42");
     *                     }
     *                 });
     *
     * Engine engine = Engine.newBuilder(PREINITIALIZED).build();
     * </pre>
     *
     * The holder class must be configured using
     * {@code --initialize-at-build-time=<holder-class>}. Preparing state at native-image run time is
     * not supported.
     *
     * @since 25.7
     */
    public static final class Preinitialized implements AutoCloseable {

        final String[] permittedLanguages;
        final SandboxPolicy sandboxPolicy;
        private Engine engine;

        private Preinitialized(Engine engine, String[] permittedLanguages, SandboxPolicy sandboxPolicy) {
            this.engine = engine;
            this.permittedLanguages = permittedLanguages;
            this.sandboxPolicy = sandboxPolicy;
        }

        /**
         * Returns an immutable snapshot of the sources cached in this prepared state.
         *
         * @return an immutable set of cached sources
         * @throws IllegalStateException if this state has been consumed or closed
         * @since 25.7
         */
        public synchronized Set<Source> getCachedSources() {
            checkAvailable();
            return Collections.unmodifiableSet(engine.getCachedSources());
        }

        /**
         * Releases this prepared state if it has not been consumed. Closing or consuming the
         * state is final, even if it fails. Subsequent calls to this method have no effect.
         *
         * @since 25.7
         */
        @Override
        public void close() {
            Engine engineToClose;
            synchronized (this) {
                engineToClose = engine;
                engine = null;
            }
            if (engineToClose != null) {
                engineToClose.close();
            }
        }

        <T> T consume(Function<Engine, T> build) {
            Engine prepared = take();
            try {
                return build.apply(prepared);
            } catch (RuntimeException | Error failure) {
                try {
                    prepared.close();
                } catch (RuntimeException | Error closeFailure) {
                    if (failure != closeFailure) {
                        failure.addSuppressed(closeFailure);
                    }
                }
                throw failure;
            }
        }

        private synchronized Engine take() {
            checkAvailable();
            Engine result = engine;
            engine = null;
            return result;
        }

        private void checkAvailable() {
            if (engine == null) {
                throw new IllegalStateException("The preinitialized engine state is not available.");
            }
        }
    }

    /**
     *
     * @since 19.0
     */
    @SuppressWarnings("hiding")
    public final class Builder {

        /**
         * The value of the system property for enabling experimental options must be read before
         * the first engine is created and cached so that languages cannot affect its value. It
         * cannot be a final value because an Engine is initialized at image build time.
         */
        private static final AtomicReference<Boolean> allowExperimentalOptionSystemPropertyValue = new AtomicReference<>();

        private OutputStream out = System.out;
        private OutputStream err = System.err;
        private InputStream in = null;
        private Map<String, String> options = new HashMap<>();
        private boolean allowExperimentalOptions = false;
        private boolean useSystemProperties = true;
        private boolean boundEngine;
        private MessageTransport messageTransport;
        private Consumer<PolyglotException> exceptionHandler;
        private Object customLogHandler;
        private String[] permittedLanguages;
        private SandboxPolicy sandboxPolicy;
        private Boolean spawnIsolate;
        private Preinitialized preinitialized;

        Builder(String[] permittedLanguages) {
            sandboxPolicy = SandboxPolicy.TRUSTED;
            Objects.requireNonNull(permittedLanguages);
            for (String language : permittedLanguages) {
                Objects.requireNonNull(language);
            }
            this.permittedLanguages = permittedLanguages;
        }

        Builder(Preinitialized preinitialized) {
            this(preinitialized.permittedLanguages);
            this.sandboxPolicy = preinitialized.sandboxPolicy;
            this.preinitialized = preinitialized;
        }

        Builder setBoundEngine(boolean boundEngine) {
            this.boundEngine = boundEngine;
            return this;
        }

        /**
         * Sets the standard output stream to be used for this engine. Every context that uses this
         * engine will inherit the configured output stream if it is not specified in the context.
         * If not set then the system output stream will be used.
         *
         * @since 19.0
         */
        public Builder out(OutputStream out) {
            Objects.requireNonNull(out);
            this.out = out;
            return this;
        }

        /**
         * Sets the standard error stream to be used for this engine. Every context that uses this
         * engine will inherit the configured error stream if it is not specified in the context. If
         * not set then the system error stream will be used.
         *
         * @since 19.0
         */
        public Builder err(OutputStream err) {
            Objects.requireNonNull(err);
            this.err = err;
            return this;
        }

        /**
         * Sets the standard input stream to be used for this engine. Every context that uses this
         * engine will inherit the configured input stream if it is not specified in the context. If
         * not set then the system input stream will be used.
         *
         * @since 19.0
         */
        public Builder in(InputStream in) {
            Objects.requireNonNull(in);
            this.in = in;
            return this;
        }

        /**
         * Allow experimental options to be used for instruments and engine options. Do not use
         * experimental options in production environments. If set to {@code false} (the default),
         * then passing an experimental option results in an {@link IllegalArgumentException} when
         * the context is built.
         *
         * @since 19.0
         */
        public Builder allowExperimentalOptions(boolean enabled) {
            this.allowExperimentalOptions = enabled;
            return this;
        }

        /**
         * Specifies whether the engine should use {@link System#getProperty(String) system
         * properties} if no explicit option is {@link #option(String, String) set}. The default
         * value is <code>true</code> indicating that the system properties should be used. System
         * properties are looked up with the prefix <i>"polyglot"</i> in order to disambiguate
         * existing system properties. For example, for the option with the key
         * <code>"js.ECMACompatibility"</code>, the system property
         * <code>"polyglot.js.ECMACompatibility"</code> is read. Invalid options specified using
         * system properties will cause the {@link #build() build} method to fail using an
         * {@link IllegalArgumentException}. System properties are read once when the engine is
         * built and are never updated after that.
         *
         * @param enabled if <code>true</code> system properties will be used as options.
         * @see #option(String, String) To specify option values directly.
         * @see #build() To build the engine instance.
         * @since 19.0
         */
        public Builder useSystemProperties(boolean enabled) {
            useSystemProperties = enabled;
            return this;
        }

        /**
         * Sets an option for an {@link Engine#getOptions() engine}, {@link Language#getOptions()
         * language} or {@link Instrument#getOptions() instrument}.
         * <p>
         * If one of the set option keys or values is invalid then an
         * {@link IllegalArgumentException} is thrown when the engine is {@link #build() built}. The
         * given key and value must not be <code>null</code>.
         * <p>
         * See {@link Engine#getOptions()} to list all available options for engines.
         * <p>
         * See {@link Language#getOptions()} to list all available options for a {@link Language
         * language}.
         * <p>
         * See {@link Instrument#getOptions()} to list all available options for an
         * {@link Instrument instrument}.
         *
         * @since 19.0
         */
        public Builder option(String key, String value) {
            Objects.requireNonNull(key, "Key must not be null.");
            Objects.requireNonNull(value, "Value must not be null.");
            options.put(key, value);
            return this;
        }

        /**
         * Sets a code sandbox policy to an engine. By default, the engine's sandbox policy is
         * {@link SandboxPolicy#TRUSTED}, there are no restrictions to the engine configuration.
         *
         * @see SandboxPolicy
         * @since 23.0
         */
        public Builder sandbox(SandboxPolicy policy) {
            validateSandboxPolicy(this.sandboxPolicy, policy);
            this.sandboxPolicy = policy;
            return this;
        }

        /**
         * Shortcut for setting multiple {@link #option(String, String) options} using a map. All
         * values of the provided map must be non-null.
         *
         * @param options a map options.
         * @see #option(String, String) To set a single option.
         * @since 19.0
         */
        public Builder options(Map<String, String> options) {
            for (String key : options.keySet()) {
                Objects.requireNonNull(options.get(key), "All option values must be non-null.");
            }
            this.options.putAll(options);
            return this;
        }

        /**
         * Take over transport of message communication with a server peer. Provide an
         * implementation of {@link MessageTransport} to virtualize a transport of messages to a
         * server endpoint.
         * {@link MessageTransport#open(java.net.URI, org.graalvm.polyglot.io.MessageEndpoint)}
         * corresponds to accept of a server socket.
         *
         * @param serverTransport an implementation of message transport interceptor
         * @see MessageTransport
         * @since 19.0
         */
        public Builder serverTransport(final MessageTransport serverTransport) {
            Objects.requireNonNull(serverTransport, "MessageTransport must be non null.");
            this.messageTransport = serverTransport;
            return this;
        }

        /**
         * Sets an exception handler that is invoked whenever a {@link PolyglotException} is about
         * to be thrown from a engine bound value back to the host. The configured custom exception
         * handler gets inherited by all contexts created with this engine.
         * <p>
         * The handler is called on the host thread that performs the polyglot operation, for
         * example when invoking {@link Value} methods, executing guest code, or initializing a
         * language. It receives the {@link PolyglotException} that would normally be thrown to the
         * caller.
         * <p>
         * The handler can inspect the exception, perform additional logging or metrics, or
         * translate the {@link PolyglotException} into a different exception type. If the handler
         * throws an exception, that exception is propagated to the caller instead of the original
         * {@link PolyglotException}. If the handler returns normally, the original
         * {@link PolyglotException} is thrown as usual.
         * <p>
         * A common use case is to unwrap and rethrow host runtime exceptions so that calling code
         * can handle them directly:
         *
         * <pre>
         * static void rethrowHostRuntimeException(PolyglotException e) {
         *     if (e.isHostException()) {
         *         Throwable t = e.asHostException();
         *         if (t instanceof RuntimeException rt) {
         *             // rethrow the original host runtime exception
         *             throw rt;
         *         }
         *     }
         *     // fall through, the PolyglotException will be thrown
         * }
         *
         * try (Context c = Context.newBuilder()
         *                 .exceptionHandler(MyHost::rethrowHostRuntimeException)
         *                 .build()) {
         *     try {
         *         // Without an exception handler, this would throw a PolyglotException
         *         // wrapping the IllegalStateException as a host exception.
         *         c.asValue(new IllegalStateException("test")).throwException();
         *     } catch (IllegalStateException e) {
         *         // The handler rethrew the original host exception.
         *         assert "test".equals(e.getMessage());
         *     }
         * }
         * </pre>
         *
         * In this example, {@link Value#throwException()} would normally throw a
         * {@link PolyglotException}. Because the handler rethrows the underlying host
         * {@link RuntimeException}, the caller observes {@code IllegalStateException} directly
         * instead of {@link PolyglotException}.
         * <p>
         * Handlers should be written carefully, because any host call into the context can then
         * appear to throw additional exception types. In particular, translating guest exceptions
         * into unrelated runtime exceptions can make APIs harder to reason about and should only be
         * done with care.
         *
         * @param handler the handler to invoke before a {@link PolyglotException} is thrown to the
         *            host, or {@code null} to disable custom handling
         *
         * @see Context.Builder#exceptionHandler(Consumer)
         * @since 25.1
         */
        public Builder exceptionHandler(Consumer<PolyglotException> handler) {
            this.exceptionHandler = handler;
            return this;
        }

        /**
         * Installs a new logging {@link Handler}. The logger's {@link Level} configuration is done
         * using the {@link #options(java.util.Map) Engine's options}. The level option key has the
         * following format: {@code log.languageId.loggerName.level} or
         * {@code log.instrumentId.loggerName.level}. The value is either the name of pre-defined
         * {@link Level} constant or a numeric {@link Level} value. If not explicitly set in options
         * the level is inherited from the parent logger.
         * <p>
         * <b>Examples</b> of setting log level options:<br>
         * {@code builder.option("log.level","FINE");} sets the {@link Level#FINE FINE level} to all
         * {@code TruffleLogger}s.<br>
         * {@code builder.option("log.js.level","FINE");} sets the {@link Level#FINE FINE level} to
         * JavaScript {@code TruffleLogger}s.<br>
         * {@code builder.option("log.js.com.oracle.truffle.js.parser.JavaScriptLanguage.level","FINE");}
         * sets the {@link Level#FINE FINE level} to {@code TruffleLogger} for the
         * {@code JavaScriptLanguage} class.<br>
         *
         * @param logHandler the {@link Handler} to use for logging in engine's {@link Context}s.
         *            The passed {@code logHandler} is closed when the engine is
         *            {@link Engine#close() closed}.
         * @return the {@link Builder}
         * @since 19.0
         */
        public Builder logHandler(final Handler logHandler) {
            Objects.requireNonNull(logHandler, "Handler must be non null.");
            this.customLogHandler = logHandler;
            return this;
        }

        /**
         * Installs a new logging {@link Handler} using given {@link OutputStream}. The logger's
         * {@link Level} configuration is done using the {@link #options(java.util.Map) Engine's
         * options}. The level option key has the following format:
         * {@code log.languageId.loggerName.level} or {@code log.instrumentId.loggerName.level}. The
         * value is either the name of pre-defined {@link Level} constant or a numeric {@link Level}
         * value. If not explicitly set in options the level is inherited from the parent logger.
         * <p>
         * <b>Examples</b> of setting log level options:<br>
         * {@code builder.option("log.level","FINE");} sets the {@link Level#FINE FINE level} to all
         * {@code TruffleLogger}s.<br>
         * {@code builder.option("log.js.level","FINE");} sets the {@link Level#FINE FINE level} to
         * JavaScript {@code TruffleLogger}s.<br>
         * {@code builder.option("log.js.com.oracle.truffle.js.parser.JavaScriptLanguage.level","FINE");}
         * sets the {@link Level#FINE FINE level} to {@code TruffleLogger} for the
         * {@code JavaScriptLanguage} class.<br>
         *
         * @param logOut the {@link OutputStream} to use for logging in engine's {@link Context}s.
         *            The passed {@code logOut} stream is closed when the engine is
         *            {@link Engine#close() closed}.
         * @return the {@link Builder}
         * @since 19.0
         */
        public Builder logHandler(final OutputStream logOut) {
            Objects.requireNonNull(logOut, "LogOut must be non null.");
            this.customLogHandler = logOut;
            return this;
        }

        /**
         * Specifies whether this engine should run guest languages in a polyglot isolate.
         * <p>
         * A polyglot isolate executes guest languages with an isolated heap. This can be useful for
         * sandboxing and for running guest languages as native images when the current runtime does
         * not support optimizing guest language execution. If enabled, all languages permitted by
         * this engine are run in the isolate. If {@code value} is {@code true}, this builder must
         * have been created with an explicit permitted languages list, for example using
         * {@code Engine.newBuilder("js")}.
         * <p>
         * This setting is equivalent to setting the {@code engine.SpawnIsolate} engine option to
         * {@code true} or {@code false}. If both are set to conflicting values, {@link #build()}
         * fails with {@link IllegalArgumentException}.
         *
         * @param value {@code true} to spawn a polyglot isolate
         * @see Context.Builder#spawnIsolate(boolean)
         * @see Engine#supportsCompilation()
         * @see <a href="https://www.graalvm.org/latest/reference-manual/embed-languages/#polyglot-isolates">
         *      Polyglot Isolates documentation</a>
         * @since 25.1
         */
        public Builder spawnIsolate(boolean value) {
            spawnIsolate = value;
            return this;
        }

        /**
         * Prepares engine state using this builder's configuration. This is a terminal operation,
         * like {@link #build()}.
         * <p>
         * The {@code initializer} is invoked once with a temporary explicit engine. It may create
         * ordinary contexts using that engine to initialize languages and cache parsed or evaluated
         * sources. All such contexts must be closed before the callback returns. The temporary
         * engine must not be closed. Neither it nor callback contexts or context-bound values
         * may be retained after the callback returns. All guest execution and background work
         * started by the callback must have finished by then. Preparation calls must not overlap
         * or be nested. After the callback, {@code contextCount} clean contexts are preinitialized
         * for later use by an engine built with {@link Engine#newBuilder(Preinitialized)}.
         * Each prepared context is used at most once. Once the pool is exhausted, new contexts
         * are created normally.
         * <p>
         * Preparation requires exactly one sharing layer containing only languages that support
         * context-independent code with {@code ContextPolicy.SHARED}. All callback contexts must
         * therefore use compatible language options. Engine persistence, polyglot isolates and
         * custom server transports are not supported. Custom file systems are not supported by
         * callback contexts or contexts using the resulting engine. Callback code may read files
         * and create sources, but must not retain live file handles from callback contexts. Sources
         * retain their contents, and source paths within language homes or internal resources are
         * relocated at native image run time.
         * Initialized instruments must explicitly support retaining their state in a preinitialized
         * engine. Instruments that do not support preinitialization cause this operation to fail.
         * <p>
         * This method is intended primarily for preparing state while building a native image. It
         * can also be used on HotSpot to test the lifecycle and compatibility of prepared state,
         * without providing native-image startup benefits. During a native-image build, unrelated
         * Truffle execution must not run concurrently with this operation.
         * <p>
         * To persist prepared state in a native image, store it in a static field of a class
         * initialized at image build time. For example:
         *
         * <pre>
         * static final Engine.Preinitialized PREINITIALIZED =
         *                 Engine.newBuilder("js").preinitialize(1, engine -&gt; {
         *                     try (Context context = Context.newBuilder("js").engine(engine).build()) {
         *                         context.eval("js", "42");
         *                     }
         *                 });
         *
         * Engine engine = Engine.newBuilder(PREINITIALIZED).build();
         * </pre>
         *
         * The holder class must be configured using
         * {@code --initialize-at-build-time=<holder-class>}. Preparing state at native-image run
         * time is not supported.
         *
         * @param contextCount the number of clean contexts to preinitialize; zero prepares only
         *            engine state and cached code
         * @param initializer callback that prepares the temporary engine
         * @return one-shot prepared engine state
         * @throws IllegalArgumentException if {@code contextCount} is negative or the configuration
         *             cannot be prepared
         * @throws IllegalStateException if callback contexts remain open, do not form exactly one
         *             compatible sharing layer, or retain unsupported instrument state
         * @throws NullPointerException if {@code initializer} is {@code null}
         * @since 25.7
         */
        public Preinitialized preinitialize(int contextCount, Consumer<Engine> initializer) {
            return preinitialize(contextCount, initializer, false);
        }

        /**
         * Prepares one clean context and its bound engine. The initializer runs under the same
         * conditions as {@link #preinitialize(int, Consumer)}. After it returns, the engine reserves
         * the warmed code for a single context. Languages can then enable single-context
         * optimizations before creating the clean context.
         * <p>
         * Unlike a shared engine with a pool of one, the result can only be used to build one
         * context. Closing that context also closes the engine.
         *
         * @param initializer callback that warms up the temporary engine
         * @return state for {@link Context#newBuilder(Context.Preinitialized)}
         * @since 25.7
         */
        public Context.Preinitialized preinitializeContext(Consumer<Engine> initializer) {
            return new Context.Preinitialized(preinitialize(1, initializer, true));
        }

        private Preinitialized preinitialize(int contextCount, Consumer<Engine> initializer, boolean bound) {
            if (preinitialized != null) {
                throw new IllegalStateException("A builder configured to consume preinitialized state cannot prepare another state.");
            }
            if (contextCount < 0) {
                throw new IllegalArgumentException("Context count must not be negative.");
            }
            Objects.requireNonNull(initializer, "Initializer must not be null.");
            AbstractPolyglotImpl polyglot = getPolyglotImpl();
            EngineConfig config = new EngineConfig(polyglot);
            String[] preinitializedLanguages = permittedLanguages.clone();
            Engine preinitializedEngine = polyglot.preinitializeEngine(preinitializedLanguages, sandboxPolicy, out, err, config.in, options, config.systemPropertiesOptions,
                            useSystemProperties, config.allowExperimentalOptions, spawnIsolate, messageTransport, config.logHandler, config.hostLanguage,
                            exceptionHandler, contextCount, initializer, bound);
            return new Preinitialized(preinitializedEngine, preinitializedLanguages, sandboxPolicy);
        }

        /**
         * {@inheritDoc}
         *
         * @since 25.3
         */
        @Override
        public String toString() {
            StringBuilder b = new StringBuilder("Engine.newBuilder(");
            if (preinitialized != null) {
                b.append(preinitialized);
            } else {
                String separator = "";
                for (String language : permittedLanguages) {
                    b.append(separator);
                    b.append(ToStringSupport.quote(language));
                    separator = ", ";
                }
            }
            b.append(')');
            if (out != System.out) {
                ToStringSupport.appendCall(b, "out", out);
            }
            if (err != System.err) {
                ToStringSupport.appendCall(b, "err", err);
            }
            if (in != null) {
                ToStringSupport.appendCall(b, "in", in);
            }
            for (Map.Entry<String, String> entry : options.entrySet()) {
                ToStringSupport.appendCall(b, "option", ToStringSupport.quote(entry.getKey()), ToStringSupport.quote(entry.getValue()));
            }
            if (allowExperimentalOptions) {
                ToStringSupport.appendCall(b, "allowExperimentalOptions", true);
            }
            if (!useSystemProperties) {
                ToStringSupport.appendCall(b, "useSystemProperties", false);
            }
            if (sandboxPolicy != SandboxPolicy.TRUSTED) {
                ToStringSupport.appendCall(b, "sandbox", "SandboxPolicy." + sandboxPolicy);
            }
            if (messageTransport != null) {
                ToStringSupport.appendCall(b, "serverTransport", messageTransport);
            }
            if (exceptionHandler != null) {
                ToStringSupport.appendCall(b, "exceptionHandler", exceptionHandler);
            }
            if (customLogHandler != null) {
                ToStringSupport.appendCall(b, "logHandler", customLogHandler);
            }
            if (spawnIsolate != null) {
                ToStringSupport.appendCall(b, "spawnIsolate", spawnIsolate);
            }
            return b.toString();
        }

        /**
         * Creates a new engine instance from the configuration provided in the builder. The same
         * engine builder can be used to create multiple engine instances unless it was created
         * with {@link Engine#newBuilder(Preinitialized) prepared state}, which can be consumed only
         * once.
         *
         * @throws IllegalStateException if configured prepared state is unavailable
         * @since 19.0
         */
        public Engine build() {
            return preinitialized == null ? build(null) : preinitialized.consume(this::build);
        }

        Engine build(Engine prepared) {
            AbstractPolyglotImpl polyglot = getPolyglotImpl();
            EngineConfig config = new EngineConfig(polyglot);
            return polyglot.buildEngine(permittedLanguages, sandboxPolicy, out, err, config.in, options, config.systemPropertiesOptions, useSystemProperties,
                            config.allowExperimentalOptions, boundEngine, spawnIsolate, messageTransport, config.logHandler, config.hostLanguage, false, true, null, exceptionHandler,
                            prepared);
        }

        private AbstractPolyglotImpl getPolyglotImpl() {
            AbstractPolyglotImpl polyglot = getImpl();
            if (polyglot == null) {
                throw new IllegalStateException("The Polyglot API implementation failed to load.");
            }
            return polyglot;
        }

        private final class EngineConfig {

            final InputStream in;
            final Object logHandler;
            final Map<String, String> systemPropertiesOptions;
            final boolean allowExperimentalOptions;
            final Object hostLanguage;

            EngineConfig(AbstractPolyglotImpl polyglot) {
                validateSandbox();
                InputStream configuredIn = Builder.this.in;
                if (configuredIn == null) {
                    configuredIn = switch (sandboxPolicy) {
                        case TRUSTED -> System.in;
                        case CONSTRAINED, ISOLATED, UNTRUSTED -> InputStream.nullInputStream();
                        default -> throw new IllegalArgumentException(String.valueOf(sandboxPolicy));
                    };
                }
                this.in = configuredIn;
                this.logHandler = customLogHandler != null ? polyglot.newLogHandler(customLogHandler) : null;
                this.systemPropertiesOptions = readOptionsFromSystemProperties();
                this.allowExperimentalOptions = Builder.this.allowExperimentalOptions || readAllowExperimentalOptionsFromSystemProperties();
                this.hostLanguage = polyglot.createHostLanguage(polyglot.createHostAccess());
            }
        }

        static Map<String, String> readOptionsFromSystemProperties() {
            Properties properties = System.getProperties();
            Map<String, String> newOptions = null;
            String systemPropertyPrefix = "polyglot.";
            synchronized (properties) {
                for (Object systemKey : properties.keySet()) {
                    String key = (String) systemKey;
                    if ("polyglot.engine.AllowExperimentalOptions".equals(key) || key.equals("polyglot.engine.resourcePath") || key.startsWith("polyglot.engine.resourcePath.") ||
                                    key.equals("polyglot.engine.userResourceCache") || key.equals("polyglot.engine.allowUnsupportedPlatform")) {
                        continue;
                    }
                    if (key.startsWith(systemPropertyPrefix)) {
                        final String optionKey = key.substring(systemPropertyPrefix.length());
                        // Image build time options are not set in runtime options
                        if (!optionKey.startsWith("image-build-time")) {
                            // system properties cannot override existing options
                            if (newOptions == null) {
                                newOptions = new HashMap<>();
                            }
                            newOptions.put(optionKey, System.getProperty(key));
                        }
                    }
                }
            }
            if (newOptions == null) {
                return Map.of();
            } else {
                return newOptions;
            }
        }

        private static boolean readAllowExperimentalOptionsFromSystemProperties() {
            if (ImageInfo.inImageBuildtimeCode()) {
                // Do not persist the image builder's property value in the runtime cache.
                return Boolean.getBoolean("polyglot.engine.AllowExperimentalOptions");
            }
            Boolean res = allowExperimentalOptionSystemPropertyValue.get();
            if (res == null) {
                res = Boolean.getBoolean("polyglot.engine.AllowExperimentalOptions");
                Boolean old = allowExperimentalOptionSystemPropertyValue.compareAndExchange(null, res);
                if (old != null) {
                    res = old;
                }
            }
            return res;
        }

        /**
         * Validates configured sandbox policy constrains.
         *
         * @throws IllegalArgumentException if the engine configuration is not compatible with the
         *             requested sandbox policy.
         */
        private void validateSandbox() {
            if (sandboxPolicy == SandboxPolicy.TRUSTED) {
                return;
            }
            if (permittedLanguages.length == 0) {
                throw throwSandboxException(sandboxPolicy, "Builder does not have a list of permitted languages.",
                                String.format("create a Builder with a list of permitted languages, for example, %s.newBuilder(\"js\")", boundEngine ? "Context" : "Engine"));
            }
            if (isSystemStream(in)) {
                throw throwSandboxException(sandboxPolicy, "Builder uses the standard input stream, but the input must be redirected.",
                                "do not set Builder.in(InputStream) to use InputStream.nullInputStream() or redirect it to other stream than System.in");
            }
            if (isSystemStream(out)) {
                throw throwSandboxException(sandboxPolicy, "Builder uses the standard output stream, but the output must be redirected.",
                                "set Builder.out(OutputStream)");
            }
            if (isSystemStream(err)) {
                throw throwSandboxException(sandboxPolicy, "Builder uses the standard error stream, but the error output must be redirected.",
                                "set Builder.err(OutputStream)");
            }
            if (messageTransport != null) {
                throw throwSandboxException(sandboxPolicy, "Builder.serverTransport(MessageTransport) is set, but must not be set.",
                                "do not set Builder.serverTransport(MessageTransport)");
            }
        }

        static IllegalArgumentException throwSandboxException(SandboxPolicy sandboxPolicy, String reason, String fix) {
            Objects.requireNonNull(sandboxPolicy);
            Objects.requireNonNull(reason);
            Objects.requireNonNull(fix);
            String spawnIsolateHelp;
            if (sandboxPolicy.isStricterOrEqual(SandboxPolicy.ISOLATED)) {
                spawnIsolateHelp = " If you switch to a less strict sandbox policy you can still spawn an isolate with an isolated heap using Builder.spawnIsolate(true).";
            } else {
                spawnIsolateHelp = "";
            }
            String message = String.format("The validation for the given sandbox policy %s failed. %s " +
                            "In order to resolve this %s or switch to a less strict sandbox policy using Builder.sandbox(SandboxPolicy).%s",
                            sandboxPolicy, reason, fix, spawnIsolateHelp);
            throw new IllegalArgumentException(message);
        }
    }

    static class APIAccessImpl extends AbstractPolyglotImpl.APIAccess {

        private static final APIAccessImpl INSTANCE = new APIAccessImpl();

        APIAccessImpl() {
        }

        @Override
        public Context newContext(AbstractContextDispatch dispatch, Object receiver, Engine engine, boolean registerInActiveContexts) {
            Context context = new Context(dispatch, receiver, null, engine);
            Reference<Context> apiReference;
            if (registerInActiveContexts) {
                apiReference = new ContextReference(context, dispatch, receiver);
            } else {
                /*
                 * A decorated context that is not exposed to the embedder, such as the host context
                 * in the isolated enterprise polyglot.
                 */
                apiReference = new WeakReference<>(context);
            }
            dispatch.setContextAPIReference(receiver, apiReference);
            return context;
        }

        @Override
        public Context newInnerContext(AbstractContextDispatch dispatch, Object receiver, Context parentContext, Engine engine) {
            Context innerContext = new Context(dispatch, receiver, parentContext, engine);
            Reference<Context> apiReference = new ContextReference(innerContext, dispatch, receiver);
            dispatch.setContextAPIReference(receiver, apiReference);
            return innerContext;
        }

        @Override
        public Engine newEngine(AbstractEngineDispatch dispatch, Object receiver, boolean registerInActiveEngines) {
            Engine engine = new Engine(dispatch, receiver);
            Reference<Engine> apiReference;
            if (registerInActiveEngines) {
                if (!shutdownHookInitialized) {
                    synchronized (ENGINES) {
                        if (!shutdownHookInitialized) {
                            shutdownHookInitialized = true;
                            try {
                                Runtime.getRuntime().addShutdownHook(new Thread(new EngineShutDownHook()));
                            } catch (IllegalStateException e) {
                                // shutdown already in progress
                                // catching the exception is the only way to detect this.
                            }
                        }
                    }
                }
                EngineReference cleanableReference = new EngineReference(engine, dispatch, receiver);
                ENGINES.add(cleanableReference);
                apiReference = cleanableReference;
            } else {
                /*
                 * A decorated engine that is not exposed to the embedder, such as the host engine
                 * in the enterprise polyglot.
                 */
                apiReference = new WeakReference<>(engine);
            }
            dispatch.setEngineAPIReference(receiver, apiReference);
            return engine;
        }

        @Override
        public void processReferenceQueue() {
            CleanableReference.processReferenceQueue();
        }

        @Override
        public void engineClosed(Reference<Engine> engineReference) {
            ENGINES.remove(engineReference);
            if (engineReference.get() != null) {
                engineReference.clear();
            }
        }

        @Override
        public void contextClosed(Reference<Context> contextReference) {
            /*
             * A decorated context that is not exposed to the embedder, such as the host context in
             * the isolated enterprise polyglot uses ordinary WeakReference.
             */
            if (contextReference instanceof ContextReference) {
                /*
                 * In the case of an inner context, the Context may become weakly reachable while
                 * the TruffleContext remains strongly reachable. When the inner context is closed
                 * via the TruffleContext, it is desirable to reset the receiver, ensuring that it
                 * does not retain a reference to the PolyglotContextImpl until the reference queue
                 * has been processed.
                 */
                ((ContextReference) contextReference).receiver = null;
            }
            if (contextReference.get() != null) {
                contextReference.clear();
                /*
                 * Invoke `contextClosed` only for non-collected contexts. Otherwise, reference
                 * queue processing turns from a loop into recursion.
                 */
                CleanableReference.processReferenceQueue();
            }
        }

        @Override
        public Language newLanguage(AbstractLanguageDispatch dispatch, Object receiver, Engine engine) {
            return new Language(dispatch, receiver, engine);
        }

        @Override
        public Instrument newInstrument(AbstractInstrumentDispatch dispatch, Object receiver, Engine engine) {
            return new Instrument(dispatch, receiver, engine);
        }

        @Override
        public Object getInstrumentReceiver(Object instrument) {
            return ((Instrument) instrument).receiver;
        }

        @Override
        public Object getValueContext(Object value) {
            return ((Value) value).context;
        }

        @Override
        public Value newValue(AbstractValueDispatch dispatch, Object context, Object receiver, Context creatorContext) {
            return new Value(dispatch, context, receiver, creatorContext);
        }

        @Override
        public Source newSource(AbstractSourceDispatch dispatch, Object receiver) {
            return new Source(dispatch, receiver);
        }

        @Override
        public Object getLanguageReceiver(Object language) {
            return ((Language) language).receiver;
        }

        @Override
        public Object newSourceSection(Object source, AbstractSourceSectionDispatch dispatch, Object receiver) {
            return new SourceSection((Source) source, dispatch, receiver);
        }

        @Override
        public Object getSourceSectionSource(Object sourceSection) {
            return ((SourceSection) sourceSection).getSource();
        }

        @Override
        public AbstractValueDispatch getValueDispatch(Object value) {
            return ((Value) value).dispatch;
        }

        @Override
        public AbstractInstrumentDispatch getInstrumentDispatch(Object value) {
            return ((Instrument) value).dispatch;
        }

        @Override
        public AbstractContextDispatch getContextDispatch(Object context) {
            return ((Context) context).dispatch;
        }

        @Override
        public AbstractEngineDispatch getEngineDispatch(Object engine) {
            return ((Engine) engine).dispatch;
        }

        @Override
        public AbstractSourceDispatch getSourceDispatch(Object source) {
            return ((Source) source).dispatch;
        }

        @Override
        public AbstractSourceSectionDispatch getSourceSectionDispatch(Object sourceSection) {
            return ((SourceSection) sourceSection).dispatch;
        }

        @Override
        public Object newResourceLimitsEvent(Object context) {
            return new ResourceLimitEvent((Context) context);
        }

        @Override
        public AbstractLanguageDispatch getLanguageDispatch(Object value) {
            return ((Language) value).dispatch;
        }

        @Override
        public Object getResourceLimitsReceiver(Object value) {
            return ((ResourceLimits) value).receiver;
        }

        @Override
        public Object getSourceReceiver(Object source) {
            return ((Source) source).receiver;
        }

        @Override
        public Object getSourceSectionReceiver(Object sourceSection) {
            return ((SourceSection) sourceSection).receiver;
        }

        @Override
        public PolyglotException newLanguageException(String message, AbstractExceptionDispatch dispatch, Object receiver, Object anchor) {
            return new PolyglotException(message, dispatch, receiver, anchor);
        }

        @Override
        public AbstractStackFrameImpl getStackFrameDispatch(Object value) {
            return ((StackFrame) value).impl;
        }

        @Override
        public Object getValueReceiver(Object value) {
            return ((Value) value).receiver;
        }

        @Override
        public Object getContextReceiver(Object context) {
            return ((Context) context).receiver;
        }

        @Override
        public Object getEngineReceiver(Object engine) {
            return ((Engine) engine).receiver;
        }

        @Override
        public Object getPolyglotExceptionReceiver(RuntimeException polyglot) {
            return ((PolyglotException) polyglot).impl;
        }

        @Override
        public StackFrame newPolyglotStackTraceElement(AbstractStackFrameImpl dispatch, RuntimeException receiver) {
            return ((PolyglotException) receiver).new StackFrame(dispatch);
        }

        @Override
        public boolean allowsAccess(Object access, AnnotatedElement element) {
            return ((HostAccess) access).allowsAccess(element);
        }

        @Override
        public boolean allowsPublicAccess(Object access, AnnotatedElement element) {
            return ((HostAccess) access).allowsPublicAccess(element);
        }

        @Override
        public boolean allowsImplementation(Object access, Class<?> type) {
            return ((HostAccess) access).allowsImplementation(type);
        }

        @Override
        public boolean isMethodScopingEnabled(Object access) {
            return ((HostAccess) access).isMethodScopingEnabled();
        }

        @Override
        public boolean isMethodScoped(Object access, Executable e) {
            return ((HostAccess) access).isMethodScoped(e);
        }

        @Override
        public MutableTargetMapping[] getMutableTargetMappings(Object access) {
            return ((HostAccess) access).getMutableTargetMappings();
        }

        @Override
        public List<Object> getTargetMappings(Object hostAccess) {
            return ((HostAccess) hostAccess).getTargetMappings();
        }

        @Override
        public boolean isArrayAccessible(Object access) {
            return ((HostAccess) access).allowArrayAccess;
        }

        @Override
        public boolean isListAccessible(Object access) {
            return ((HostAccess) access).allowListAccess;
        }

        @Override
        public boolean isBufferAccessible(Object access) {
            return ((HostAccess) access).allowBufferAccess;
        }

        @Override
        public boolean isIterableAccessible(Object access) {
            return ((HostAccess) access).allowIterableAccess;
        }

        @Override
        public boolean isIteratorAccessible(Object access) {
            return ((HostAccess) access).allowIteratorAccess;
        }

        @Override
        public boolean isMapAccessible(Object access) {
            return ((HostAccess) access).allowMapAccess;
        }

        @Override
        public boolean isBigIntegerAccessibleAsNumber(Object access) {
            return ((HostAccess) access).allowBigIntegerNumberAccess;
        }

        @Override
        public boolean hasPublicAccess(Object access) {
            return ((HostAccess) access).hasPublicAccess();
        }

        @Override
        public boolean allowsPublicAccess(Object access) {
            return ((HostAccess) access).allowsAllPublicAccess();
        }

        @Override
        public boolean allowsAccessInheritance(Object access) {
            return ((HostAccess) access).allowAccessInheritance;
        }

        @Override
        public Object getHostAccessImpl(Object access) {
            return ((HostAccess) access).impl;
        }

        @Override
        public MethodHandles.Lookup getMethodLookup(Object access) {
            return ((HostAccess) access).methodLookup;
        }

        @Override
        public void setHostAccessImpl(Object access, Object impl) {
            ((HostAccess) access).impl = impl;
        }

        @Override
        public Set<String> getEvalAccess(Object access, String language) {
            return ((PolyglotAccess) access).getEvalAccess(language);
        }

        @Override
        public Map<String, Set<String>> getEvalAccess(Object access) {
            return ((PolyglotAccess) access).getEvalAccess();
        }

        @Override
        public Set<String> getBindingsAccess(Object access) {
            return ((PolyglotAccess) access).getBindingsAccess();
        }

        @Override
        public String validatePolyglotAccess(Object access, Set<String> languages) {
            return ((PolyglotAccess) access).validate(languages);
        }

        @Override
        public Map<String, String> readOptionsFromSystemProperties() {
            return Builder.readOptionsFromSystemProperties();
        }

        @Override
        public boolean isByteSequence(Object origin) {
            return origin instanceof ByteSequence;
        }

        @Override
        public ByteSequence asByteSequence(Object origin) {
            return (ByteSequence) origin;
        }

        @Override
        public Object toByteSequence(Object origin) {
            return Engine.getImpl().asByteSequence(origin);
        }

        @Override
        public int byteSequenceLength(Object origin) {
            return ((ByteSequence) origin).length();
        }

        @Override
        public byte byteSequenceByteAt(Object origin, int index) {
            return ((ByteSequence) origin).byteAt(index);
        }

        @Override
        public Object byteSequenceSubSequence(Object origin, int index, int length) {
            return ((ByteSequence) origin).subSequence(index, index + length);
        }

        @Override
        public byte[] byteSequenceToByteArray(Object origin) {
            return ((ByteSequence) origin).toByteArray();
        }

        @Override
        public boolean isInstrument(Object instrument) {
            return instrument instanceof Instrument;
        }

        @Override
        public boolean isLanguage(Object language) {
            return language instanceof Language;
        }

        @Override
        public boolean isEngine(Object engine) {
            return engine instanceof Engine;
        }

        @Override
        public boolean isContext(Object context) {
            return context instanceof Context;
        }

        @Override
        public boolean isPolyglotException(Object exception) {
            return exception instanceof PolyglotException;
        }

        @Override
        public boolean isValue(Object value) {
            return value instanceof Value;
        }

        @Override
        public boolean isSource(Object value) {
            return value instanceof Source;
        }

        @Override
        public boolean isSourceSection(Object value) {
            return value instanceof SourceSection;
        }

        @Override
        public AbstractStackFrameImpl getStackFrameReceiver(Object value) {
            return ((StackFrame) value).impl;
        }

        @Override
        public Object callProxyExecutableExecute(Object proxy, Object[] objects) {
            return ((ProxyExecutable) proxy).execute((Value[]) objects);
        }

        @Override
        public Object callProxyNativeObjectAsPointer(Object proxy) {
            return ((ProxyNativeObject) proxy).asPointer();
        }

        @Override
        public Object callProxyInstantiableNewInstance(Object proxy, Object[] objects) {
            return ((ProxyInstantiable) proxy).newInstance((Value[]) objects);
        }

        @Override
        public Object callProxyArrayGet(Object proxy, long index) {
            return ((ProxyArray) proxy).get(index);
        }

        @Override
        public void callProxyArraySet(Object proxy, long index, Object value) {
            ((ProxyArray) proxy).set(index, (Value) value);
        }

        @Override
        public boolean callProxyArrayRemove(Object proxy, long index) {
            return ((ProxyArray) proxy).remove(index);
        }

        @Override
        public Object callProxyArraySize(Object proxy) {
            return ((ProxyArray) proxy).getSize();
        }

        private static final ProxyArray EMPTY_PROXY_ARRAY = new ProxyArray() {

            public void set(long index, Value value) {
                throw new ArrayIndexOutOfBoundsException();
            }

            public long getSize() {
                return 0;
            }

            public Object get(long index) {
                throw new ArrayIndexOutOfBoundsException();
            }
        };

        @Override
        public Object callProxyObjectMemberKeys(Object proxy) {
            Object result = ((ProxyObject) proxy).getMemberKeys();
            if (result == null) {
                result = EMPTY_PROXY_ARRAY;
            }
            return result;
        }

        @Override
        public Object callProxyObjectGetMember(Object proxy, String member) {
            return ((ProxyObject) proxy).getMember(member);
        }

        @Override
        public void callProxyObjectPutMember(Object proxy, String member, Object value) {
            ((ProxyObject) proxy).putMember(member, (Value) value);
        }

        @Override
        public boolean callProxyObjectRemoveMember(Object proxy, String member) {
            return ((ProxyObject) proxy).removeMember(member);
        }

        @Override
        public Object callProxyObjectHasMember(Object proxy, String member) {
            return ((ProxyObject) proxy).hasMember(member);
        }

        @Override
        public ZoneId callProxyTimeZoneAsTimeZone(Object proxy) {
            return ((ProxyTimeZone) proxy).asTimeZone();
        }

        @Override
        public LocalDate callProxyDateAsDate(Object proxy) {
            return ((ProxyDate) proxy).asDate();
        }

        @Override
        public LocalTime callProxyTimeAsTime(Object proxy) {
            return ((ProxyTime) proxy).asTime();
        }

        @Override
        public Instant callProxyInstantAsInstant(Object proxy) {
            return ((ProxyInstant) proxy).asInstant();
        }

        @Override
        public Duration callProxyDurationAsDuration(Object proxy) {
            return ((ProxyDuration) proxy).asDuration();
        }

        @Override
        public Object callProxyIterableGetIterator(Object proxy) {
            return ((ProxyIterable) proxy).getIterator();
        }

        @Override
        public Object callProxyIteratorHasNext(Object proxy) {
            return ((ProxyIterator) proxy).hasNext();
        }

        @Override
        public Object callProxyIteratorGetNext(Object proxy) {
            return ((ProxyIterator) proxy).getNext();
        }

        @Override
        public Object callProxyHashMapHasHashEntry(Object proxy, Object key) {
            return ((ProxyHashMap) proxy).hasHashEntry((Value) key);
        }

        @Override
        public Object callProxyHashMapGetHashSize(Object proxy) {
            return ((ProxyHashMap) proxy).getHashSize();
        }

        @Override
        public Object callProxyHashMapGetHashValue(Object proxy, Object key) {
            return ((ProxyHashMap) proxy).getHashValue((Value) key);
        }

        @Override
        public void callProxyHashMapPutHashEntry(Object proxy, Object key, Object value) {
            ((ProxyHashMap) proxy).putHashEntry((Value) key, (Value) value);
        }

        @Override
        public Object callProxyHashMapRemoveHashEntry(Object proxy, Object key) {
            return ((ProxyHashMap) proxy).removeHashEntry((Value) key);
        }

        @Override
        public Object callProxyHashMapGetEntriesIterator(Object proxy) {
            return ((ProxyHashMap) proxy).getHashEntriesIterator();
        }

        @Override
        public Object getIOAccessNone() {
            return IOAccess.NONE;
        }

        @Override
        public Object getEnvironmentAccessNone() {
            return EnvironmentAccess.NONE;
        }

        @Override
        public Object getEnvironmentAccessInherit() {
            return EnvironmentAccess.INHERIT;
        }

        @Override
        public Object getPolyglotAccessNone() {
            return PolyglotAccess.NONE;
        }

        @Override
        public Object getPolyglotAccessAll() {
            return PolyglotAccess.ALL;
        }

        @Override
        public Object createPolyglotAccess(Set<String> bindingsAccess, Map<String, Set<String>> evalAccess) {
            PolyglotAccess.Builder builder = PolyglotAccess.newBuilder();
            for (String lang : bindingsAccess) {
                builder.allowBindingsAccess(lang);
            }
            for (Map.Entry<String, Set<String>> e : evalAccess.entrySet()) {
                String from = e.getKey();
                for (String to : e.getValue()) {
                    builder.allowEval(from, to);
                }
            }
            return builder.build();
        }

        @Override
        public Object getHostAccessNone() {
            return HostAccess.NONE;
        }

        @Override
        public Object getIOAccessAll() {
            return IOAccess.ALL;
        }

        @Override
        public Object[] newValueArray(int size) {
            return new Value[size];
        }

        @Override
        public Class<?> getValueClass() {
            return Value.class;
        }

        @Override
        public <T> T callValueAs(Object delegateBindings, Class<T> targetType) {
            return ((Value) delegateBindings).as(targetType);
        }

        @Override
        public <T> T callValueAs(Object delegateBindings, Class<T> rawType, Type type) {
            Value v = (Value) delegateBindings;
            return v.dispatch.asTypeLiteral(v.context, v.receiver, rawType, type);
        }

        @Override
        public Object callValueGetMetaObject(Object delegateBindings) {
            return ((Value) delegateBindings).getMetaObject();
        }

        @Override
        public long callValueGetArraySize(Object value) {
            return ((Value) value).getArraySize();
        }

        @Override
        public Object callValueGetArrayElement(Object value, int i) {
            return ((Value) value).getArrayElement(i);
        }

        @Override
        public boolean callValueIsString(Object value) {
            return ((Value) value).isString();
        }

        @Override
        public String callValueAsString(Object value) {
            return ((Value) value).asString();
        }

        @Override
        public Object contextAsValue(Object context, Object hostValue) {
            return ((Context) context).asValue(hostValue);
        }

        @Override
        public void contextClose(Object context, boolean cancelIfClosing) {
            ((Context) context).close(cancelIfClosing);
        }

        @Override
        public void contextEnter(Object context) {
            ((Context) context).enter();
        }

        @Override
        public void contextLeave(Object context) {
            ((Context) context).leave();
        }

        @Override
        public Class<?> getPolyglotExceptionClass() {
            return PolyglotException.class;
        }

        @Override
        public Engine getPolyglotExceptionAPIEngine(RuntimeException polyglotException) {
            Object anchor = ((PolyglotException) polyglotException).anchor;
            if (anchor instanceof Context context) {
                return context.engine;
            } else if (anchor instanceof Engine engine) {
                return engine;
            }
            return null;
        }

        @Override
        public Context getPolyglotExceptionAPIContext(RuntimeException polyglotException) {
            Object anchor = ((PolyglotException) polyglotException).anchor;
            if (anchor instanceof Context context) {
                return context;
            }
            return null;
        }

        @Override
        public Class<?> getByteSequenceClass() {
            return ByteSequence.class;
        }

        @Override
        public Object callContextAsValue(Object current, Object classOverrides) {
            return ((Context) current).asValue(classOverrides);
        }

        @Override
        public Object callContextGetCurrent() {
            return Context.getCurrent();
        }
    }

    private static AbstractPolyglotImpl validateAndInitializePolyglot(AbstractPolyglotImpl polyglot) {
        /*
         * Verifies the Polyglot and Truffle API versions before sorting polyglot implementations.
         * This is necessary because AbstractPolyglotImpl#getPriority, which is used during sorting,
         * may already depend on compatible API versions and could trigger incompatibility issues.
         */
        if (!Boolean.getBoolean("polyglotimpl.DisableVersionChecks")) {
            Version polyglotVersion = getPolyglotVersion();
            String truffleVersionString = polyglot.getTruffleVersion();
            Version truffleVersion = truffleVersionString != null ? Version.parse(truffleVersionString) : Version.create(23, 1, 1);
            if (!polyglotVersion.equals(truffleVersion)) {
                StringBuilder errorMessage = new StringBuilder(String.format("""
                                Polyglot version compatibility check failed.
                                The polyglot version '%s' is not compatible to the used Truffle version '%s'.
                                """, polyglotVersion, truffleVersion));
                if (polyglotVersion.compareTo(truffleVersion) < 0) {
                    errorMessage.append(String.format("""
                                    The polyglot version is older than the Truffle or language version in use.
                                    The polygot and truffle version must always match.
                                    Update the org.graalvm.polyglot versions to '%s' to resolve this.
                                    """, truffleVersion));
                } else {
                    errorMessage.append((String.format("""
                                    The Truffle or language version is older than the polyglot version in use.
                                    The polygot and truffle version must always match.
                                    Update the Truffle or language versions to '%s' to resolve this.
                                    """, polyglotVersion)));
                }
                errorMessage.append("""
                                To disable this version check the '-Dpolyglotimpl.DisableVersionChecks=true' system property can be used.
                                It is not recommended to disable version checks.
                                """);
                throw new IllegalStateException(errorMessage.toString());
            }
        }
        try {
            polyglot.setConstructors(APIAccessImpl.INSTANCE);

            Field ioAccess = Class.forName("org.graalvm.polyglot.io.IOHelper").getDeclaredField("ACCESS");
            ioAccess.setAccessible(true);
            polyglot.setIO((IOAccessor) ioAccess.get(null));

            Field managementAccess = Class.forName("org.graalvm.polyglot.management.Management").getDeclaredField("ACCESS");
            managementAccess.setAccessible(true);
            polyglot.setMonitoring((ManagementAccess) managementAccess.get(null));
        } catch (ReflectiveOperationException e) {
            throw new InternalError(e);
        }
        polyglot.initialize();
        return polyglot;
    }

    private static Version getPolyglotVersion() {
        InputStream in = Engine.class.getResourceAsStream("/META-INF/graalvm/org.graalvm.polyglot/version");
        if (in == null) {
            throw new InternalError("Polyglot must have a version file.");
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return Version.parse(r.readLine());
        } catch (IOException ioe) {
            throw new InternalError(ioe);
        }
    }

    @SuppressWarnings({"unchecked", "deprecation"})
    private static AbstractPolyglotImpl initEngineImpl() {
        return AccessController.doPrivileged(new PrivilegedAction<AbstractPolyglotImpl>() {

            public AbstractPolyglotImpl run() {
                AbstractPolyglotImpl polyglot;
                if (Boolean.getBoolean("graalvm.ForcePolyglotInvalid")) {
                    polyglot = createInvalidPolyglotImpl();
                } else {
                    polyglot = searchServiceLoader();
                }
                if (polyglot == null) {
                    polyglot = createInvalidPolyglotImpl();
                }
                return validateAndInitializePolyglot(polyglot);
            }

            private AbstractPolyglotImpl searchServiceLoader() throws InternalError {
                Class<AbstractPolyglotImpl> serviceClass = AbstractPolyglotImpl.class;
                Module polyglotModule = serviceClass.getModule();
                Iterable<? extends AbstractPolyglotImpl> services;
                if (polyglotModule.isNamed()) {
                    services = ServiceLoader.load(polyglotModule.getLayer(), AbstractPolyglotImpl.class);
                } else {
                    services = ServiceLoader.load(serviceClass, serviceClass.getClassLoader());
                }
                Iterator<? extends AbstractPolyglotImpl> iterator = services.iterator();
                if (!iterator.hasNext()) {
                    services = ServiceLoader.load(AbstractPolyglotImpl.class);
                    iterator = services.iterator();
                }
                if (iterator.hasNext()) {
                    AbstractPolyglotImpl found = iterator.next();
                    if (iterator.hasNext()) {
                        throw new InternalError(String.format("Multiple %s providers found", AbstractPolyglotImpl.class.getName()));
                    }
                    return found;
                }
                return null;
            }

        });
    }

    /*
     * Use static factory method with AbstractPolyglotImpl to avoid class loading of the
     * PolyglotInvalid class by the Java verifier.
     */
    static AbstractPolyglotImpl createInvalidPolyglotImpl() {
        return new PolyglotInvalid();
    }

    private static class PolyglotInvalid extends AbstractPolyglotImpl {

        PolyglotInvalid() {
        }

        @Override
        public Object getCurrentContext() {
            throw noPolyglotImplementationFound();
        }

        @Override
        public Engine buildEngine(String[] permittedLanguages, SandboxPolicy sandboxPolicy, OutputStream out, OutputStream err, InputStream in,
                        Map<String, String> options, Map<String, String> systemPropertiesOptions, boolean useSystemProperties,
                        boolean allowExperimentalOptions, boolean boundEngine, Boolean useIsolatedEngine, MessageTransport messageInterceptor, Object logHandler, Object hostLanguage,
                        boolean hostLanguageOnly, boolean registerInActiveEngines, Object polyglotHostService, Consumer<PolyglotException> exceptionHandler,
                        Object preinitializedEngine) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public Object createHostLanguage(Object access) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public Object buildLimits(long statementLimit, Predicate<Object> statementLimitSourceFilter, Consumer<Object> onLimit) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public AbstractHostAccess createHostAccess() {
            throw noPolyglotImplementationFound();
        }

        @Override
        public boolean isHostFileSystem(FileSystem fileSystem) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public boolean copyResources(Path targetFolder, String... components) {
            throw noPolyglotImplementationFound();
        }

        private static RuntimeException noPolyglotImplementationFound() {
            return new IllegalStateException("No language and polyglot implementation was found on the module-path. " +
                            "Make sure at least one language is added to the module-path. ");
        }

        @Override
        public Class<?> loadLanguageClass(String className) {
            return null;
        }

        @Override
        public void preInitializeEngine() {
        }

        @Override
        public void resetPreInitializedEngine() {
        }

        @Override
        public Object asValue(Object o) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public Value fromNativeString(long basePointer, int byteOffset, int byteLength, int encoding, boolean copy) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public Value fromByteBasedString(byte[] bytes, int offset, int length, int encoding, boolean copy) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public FileSystem newDefaultFileSystem(String hostTmpDir) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public FileSystem allowInternalResourceAccess(FileSystem fileSystem, boolean readOnlyResources) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public FileSystem newReadOnlyFileSystem(FileSystem fileSystem) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public FileSystem newNIOFileSystem(java.nio.file.FileSystem fileSystem) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public FileSystem newCompositeFileSystem(FileSystem fallbackFileSystem, FileSystem.Selector... delegates) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public FileSystem newDenyIOFileSystem() {
            throw noPolyglotImplementationFound();
        }

        @Override
        public ByteSequence asByteSequence(Object object) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public Object newLogHandler(Object logHandlerOrStream) {
            throw noPolyglotImplementationFound();
        }

        @Override
        public <S, T> Object newTargetTypeMapping(Class<S> sourceType, Class<T> targetType, Predicate<S> acceptsValue, Function<S, T> convertValue, TargetMappingPrecedence precedence) {
            return new Object();
        }

        @Override
        public Source buildSource(String language, Object origin, URI uri, String name, String mimeType, Object content, boolean interactive, boolean internal, boolean cached, Charset encoding,
                        URL url,
                        String path, Map<String, String> options)
                        throws IOException {
            throw noPolyglotImplementationFound();
        }

        @Override
        public String findLanguage(File file) throws IOException {
            return null;
        }

        @Override
        public String findLanguage(URL url) throws IOException {
            return null;
        }

        @Override
        public String findMimeType(File file) throws IOException {
            return null;
        }

        @Override
        public String findMimeType(URL url) throws IOException {
            return null;
        }

        @Override
        public String findLanguage(String mimeType) {
            return null;
        }

        @Override
        public String getTruffleVersion() {
            return getPolyglotVersion().toString();
        }

        @Override
        public boolean supportsCompilation() {
            return false;
        }
    }

    private static final class EngineShutDownHook implements Runnable {

        public void run() {
            List<Reference<Engine>> engines;
            synchronized (ENGINES) {
                engines = List.copyOf(ENGINES);
            }
            for (Reference<Engine> engineRef : engines) {
                Engine engine = engineRef.get();
                if (engine != null) {
                    engine.dispatch.shutdown(engine.receiver);
                }
            }
        }
    }

    private abstract static class CleanableReference<T> extends WeakReference<T> {

        private static final ReferenceQueue<Object> QUEUE = new ReferenceQueue<>();

        protected CleanableReference(T referent) {
            super(referent, QUEUE);
        }

        protected abstract void clean();

        static void processReferenceQueue() {
            Reference<?> ref;
            while ((ref = QUEUE.poll()) != null) {
                ((CleanableReference<?>) ref).clean();
            }
        }
    }

    private static final class EngineReference extends CleanableReference<Engine> {

        private final AbstractEngineDispatch dispatch;
        private final Object receiver;

        EngineReference(Engine engine, AbstractEngineDispatch dispatch, Object receiver) {
            super(engine);
            this.dispatch = Objects.requireNonNull(dispatch, "Dispatch must be non-null");
            this.receiver = Objects.requireNonNull(receiver, "Receiver must be non-null");
        }

        @Override
        protected void clean() {
            ENGINES.remove(this);
            dispatch.onEngineCollected(receiver);
        }
    }

    private static final class ContextReference extends CleanableReference<Context> {

        private final AbstractContextDispatch dispatch;
        private volatile Object receiver;

        ContextReference(Context context, AbstractContextDispatch dispatch, Object receiver) {
            super(context);
            this.dispatch = Objects.requireNonNull(dispatch, "Dispatch must be non-null");
            this.receiver = Objects.requireNonNull(receiver, "Receiver must be non-null");
        }

        @Override
        protected void clean() {
            Object target = receiver;
            if (target != null) {
                dispatch.onContextCollected(target);
            }
        }
    }

    /**
     * A callback that is invoked repeatedly while persisting the auxiliary engine cache.
     * <p>
     * The callback may be polled during compilation preparation. Some hosts may also support
     * low-level auxiliary image persistence cancellation for host-specific callback implementations
     * with additional runtime constraints.
     *
     * @since 25.1
     */
    @FunctionalInterface
    public interface CancellationCallback {

        /**
         * @return whether auxiliary engine cache persistence should be cancelled.
         * @since 25.1
         */
        boolean shouldCancel();
    }

    static final class ToStringSupport {

        private ToStringSupport() {
        }

        static void appendCall(StringBuilder b, String methodName, Object... arguments) {
            b.append('\n');
            b.append("  .");
            b.append(methodName);
            b.append('(');
            String separator = "";
            for (Object argument : arguments) {
                b.append(separator);
                b.append(String.valueOf(argument));
                separator = ", ";
            }
            b.append(')');
        }

        static String quote(String value) {
            if (value == null) {
                return "null";
            }
            StringBuilder b = new StringBuilder(value.length() + 2);
            b.append('"');
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '\\':
                        b.append("\\\\");
                        break;
                    case '"':
                        b.append("\\\"");
                        break;
                    case '\n':
                        b.append("\\n");
                        break;
                    case '\r':
                        b.append("\\r");
                        break;
                    case '\t':
                        b.append("\\t");
                        break;
                    case '\b':
                        b.append("\\b");
                        break;
                    case '\f':
                        b.append("\\f");
                        break;
                    default:
                        if (Character.isISOControl(c)) {
                            b.append(String.format("\\u%04x", (int) c));
                        } else {
                            b.append(c);
                        }
                }
            }
            b.append('"');
            return b.toString();
        }

        static String stringArray(String[] values) {
            StringBuilder b = new StringBuilder("new String[]{");
            String separator = "";
            for (String value : values) {
                b.append(separator);
                b.append(quote(value));
                separator = ", ";
            }
            b.append('}');
            return b.toString();
        }

        static String classLiteral(Class<?> type) {
            String name = type.getSimpleName();
            return (name.isEmpty() ? type.getName() : name) + ".class";
        }
    }
}
