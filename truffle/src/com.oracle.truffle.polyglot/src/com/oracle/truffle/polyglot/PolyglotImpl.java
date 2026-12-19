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
package com.oracle.truffle.polyglot;

import static com.oracle.truffle.api.CompilerDirectives.shouldNotReachHere;
import static com.oracle.truffle.api.source.Source.CONTENT_NONE;
import static com.oracle.truffle.polyglot.EngineAccessor.INSTRUMENT;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.lang.ref.Reference;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.net.URI;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.stream.Collectors;

import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.options.OptionDescriptor;
import org.graalvm.options.OptionDescriptors;
import org.graalvm.options.OptionKey;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess.TargetMappingPrecedence;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.SandboxPolicy;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.Value.StringEncoding;
import org.graalvm.polyglot.impl.AbstractPolyglotImpl;
import org.graalvm.polyglot.io.ByteSequence;
import org.graalvm.polyglot.io.FileSystem;
import org.graalvm.polyglot.io.FileSystem.Selector;
import org.graalvm.polyglot.io.MessageTransport;
import org.graalvm.polyglot.proxy.Proxy;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.TruffleFile;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.impl.DefaultTruffleRuntime;
import com.oracle.truffle.api.impl.DispatchOutputStream;
import com.oracle.truffle.api.impl.TruffleVersions;
import com.oracle.truffle.api.interop.TruffleObject;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.api.strings.TruffleString;
import com.oracle.truffle.api.strings.TruffleString.Encoding;
import com.oracle.truffle.polyglot.EngineAccessor.AbstractClassLoaderSupplier;
import com.oracle.truffle.polyglot.PolyglotEngineImpl.CancelExecution;
import com.oracle.truffle.polyglot.PolyglotEngineImpl.LogConfig;
import com.oracle.truffle.polyglot.PolyglotEngineOptions.IsolatePolicy;
import com.oracle.truffle.polyglot.PolyglotEngineOptions.UntrustedCodeMitigationPolicy;
import com.oracle.truffle.polyglot.PolyglotLoggers.EngineLoggerProvider;

/*
 * This class is exported to the GraalVM SDK. Keep that in mind when changing its class or package name.
 */
/**
 * Internal service implementation of the polyglot API.
 */
public final class PolyglotImpl extends AbstractPolyglotImpl {

    static final String[] EMPTY_LANGUAGES = new String[0];

    /*
     * Used to prevent implementations of accessible API classes.
     */
    static final Object SECRET = new Object();
    static final Object[] EMPTY_ARGS = new Object[0];

    /*
     * Accessed reflectively by TruffleBaseFeature.
     */
    static final String TRUFFLE_VERSION = TruffleVersions.TRUFFLE_API_VERSION == null ? null : TruffleVersions.TRUFFLE_API_VERSION.toString();

    /*
     * Populated during native-image generation to preconfigure polyglot option defaults captured at
     * image build time.
     */
    volatile Map<String, String> presetOptions = Map.of();

    private final PolyglotSourceDispatch sourceDispatch = new PolyglotSourceDispatch(this);
    private final PolyglotSourceSectionDispatch sourceSectionDispatch = new PolyglotSourceSectionDispatch(this);
    private final PolyglotExecutionListenerDispatch executionListenerDispatch = new PolyglotExecutionListenerDispatch(this);
    private final PolyglotExecutionEventDispatch executionEventDispatch = new PolyglotExecutionEventDispatch(this);
    final PolyglotEngineDispatch engineDispatch = new PolyglotEngineDispatch(this);
    final PolyglotContextDispatch contextDispatch = new PolyglotContextDispatch(this);
    private final PolyglotExceptionDispatch exceptionDispatch = new PolyglotExceptionDispatch(this);
    final PolyglotInstrumentDispatch instrumentDispatch = new PolyglotInstrumentDispatch(this);
    final PolyglotLanguageDispatch languageDispatch = new PolyglotLanguageDispatch(this);

    private final AtomicReference<PolyglotEngineImpl> preInitializedEngineRef = new AtomicReference<>();

    private final Map<Class<?>, PolyglotValueDispatch> primitiveValues = new HashMap<>();
    Object hostNull; // effectively final
    private PolyglotValueDispatch disconnectedHostValue;
    private PolyglotValueDispatch disconnectedBigIntegerHostValue;
    private volatile Object defaultFileSystemContext;

    /**
     * Internal method do not use.
     */
    public PolyglotImpl() {
    }

    private static AbstractPolyglotImpl findImpl() {
        try {
            Method f = org.graalvm.polyglot.Engine.class.getDeclaredMethod("getImpl");
            f.setAccessible(true);
            return (AbstractPolyglotImpl) f.invoke(null);
        } catch (Exception e) {
            throw new InternalError(e);
        }
    }

    /*
     * Note: do not call this unless you know what you are doing. Always use the polyglot impl that
     * you get passed. The only valid use-cases for this are for creating a fallback engine.
     */
    static PolyglotImpl findInstance() {
        AbstractPolyglotImpl polyglot = findImpl();
        if (polyglot instanceof PolyglotImpl polyglotImpl) {
            return polyglotImpl;
        } else {
            throw new AssertionError(String.format("%s not found or installed but required.", PolyglotImpl.class.getSimpleName()));
        }
    }

    PolyglotEngineImpl getPreinitializedEngine() {
        return preInitializedEngineRef.get();
    }

    @Override
    public void initialize() {
        super.initialize();
        this.hostNull = getAPIAccess().newValue(PolyglotValueDispatch.createHostNull(this), null, EngineAccessor.HOST.getHostNull(), null);
        this.disconnectedHostValue = new PolyglotValueDispatch.HostValue(this);
        this.disconnectedBigIntegerHostValue = new PolyglotValueDispatch.BigIntegerHostValue(this);
        PolyglotValueDispatch.createDefaultValues(this, null, primitiveValues);
    }

    @Override
    public Object buildLimits(long statementLimit, Predicate<Object> statementLimitSourceFilter,
                    Consumer<Object> onLimit) {
        try {
            return new PolyglotLimits(statementLimit, statementLimitSourceFilter, onLimit);
        } catch (Throwable t) {
            throw PolyglotImpl.guestToHostException(this, t);
        }
    }

    /**
     * Internal method do not use.
     */
    @SuppressWarnings("static-method")
    AbstractSourceDispatch getSourceDispatch() {
        return sourceDispatch;
    }

    /**
     * Internal method do not use.
     */
    AbstractSourceSectionDispatch getSourceSectionDispatch() {
        return sourceSectionDispatch;
    }

    /**
     * Internal method do not use.
     */
    AbstractExecutionListenerDispatch getExecutionListenerDispatch() {
        return executionListenerDispatch;
    }

    /**
     * Internal method do not use.
     */
    AbstractExecutionEventDispatch getExecutionEventDispatch() {
        return executionEventDispatch;
    }

    /**
     * Internal method do not use.
     */
    @Override
    public Object getCurrentContext() {
        PolyglotContextImpl context = PolyglotFastThreadLocals.getContext(null);
        try {
            if (context == null) {
                throw PolyglotEngineException.illegalState(
                                "No current context is available. Make sure the Java method is invoked by a Graal guest language or a context is entered using Context.enter().");
            }
            return context.getContextAPI();
        } catch (Throwable t) {
            if (context != null) {
                throw PolyglotImpl.guestToHostException(context, t);
            } else {
                throw PolyglotImpl.guestToHostException(this, t);
            }
        }
    }

    /**
     * Internal method do not use.
     */
    @Override
    public Engine buildEngine(String[] permittedLanguages, SandboxPolicy sandboxPolicy, OutputStream out, OutputStream err, InputStream in,
                    Map<String, String> options, Map<String, String> systemPropertiesOptions, boolean useSystemProperties,
                    boolean allowExperimentalOptions, boolean boundEngine, Boolean useIsolatedEngine, MessageTransport messageInterceptor,
                    Object logHandler, Object hostLanguage, boolean hostLanguageOnly, boolean registerInActiveEngines,
                    Object polyglotHostService, Consumer<PolyglotException> exceptionHandler, Object preinitializedEngine) {
        Map<String, String> useOptions = applyPresetOptions(options, systemPropertiesOptions, useSystemProperties, hostLanguageOnly);
        if (EngineAccessor.ISOLATE.isIsolateHost()) {
            ValidatedOptions validatedOptions = validateIsolateOptions(sandboxPolicy, useIsolatedEngine, new HashSet<>(Arrays.asList(permittedLanguages)), useOptions, systemPropertiesOptions,
                            useSystemProperties);
            useOptions = validatedOptions.options();
            String[] spawnIsolateValue = resolveIsolatedLanguages(validatedOptions, systemPropertiesOptions, useSystemProperties);
            if (spawnIsolateValue != null) {
                if (preinitializedEngine != null) {
                    throw new IllegalArgumentException("Preinitialized engines do not support polyglot isolates.");
                }
                IsolatePolicy isolatePolicy = parseOption(PolyglotEngineOptions.IsolateMode, "engine.IsolateMode", useOptions, systemPropertiesOptions, useSystemProperties);
                OptionDescriptors engineOptionDescriptors = createEngineOptionDescriptors();
                Engine localEngine = buildLocalEngine(EMPTY_LANGUAGES, sandboxPolicy, out, err, in, PolyglotEngineOptions.filterHostOptions(engineOptionDescriptors, useOptions),
                                PolyglotEngineOptions.filterHostOptions(engineOptionDescriptors, systemPropertiesOptions), useSystemProperties,
                                allowExperimentalOptions, boundEngine, true, messageInterceptor,
                                logHandler, hostLanguage, true, false, null, exceptionHandler, null, true);
                String isolateLibrary = parseOption(PolyglotEngineOptions.IsolateLibrary, "engine.IsolateLibrary", useOptions, systemPropertiesOptions, useSystemProperties);
                String isolateLauncher = parseOption(PolyglotEngineOptions.IsolateLauncher, "engine.IsolateLauncher", useOptions, systemPropertiesOptions, useSystemProperties);
                long stackHeadRoom = parseOption(PolyglotEngineOptions.HostCallStackHeadRoom, "engine.HostCallStackHeadRoom", useOptions, systemPropertiesOptions, useSystemProperties);
                return EngineAccessor.ISOLATE.buildIsolatedEngine(this, localEngine, spawnIsolateValue, permittedLanguages, sandboxPolicy, out, err, in, useOptions,
                                systemPropertiesOptions, useSystemProperties, allowExperimentalOptions, boundEngine, messageInterceptor, registerInActiveEngines,
                                isolatePolicy == IsolatePolicy.EXTERNAL, stackHeadRoom, isolateLibrary, isolateLauncher);
            }
        } else if (!EngineAccessor.ISOLATE.isSupported()) {
            String cause = null;
            String disableAction = null;
            if (sandboxPolicy.isStricterOrEqual(SandboxPolicy.ISOLATED)) {
                cause = "Builder.sandbox(SandboxPolicy." + sandboxPolicy.name() + ")";
                disableAction = "use a less strict sandbox policy";
            }
            if (Boolean.TRUE.equals(useIsolatedEngine)) {
                cause = "Builder.spawnIsolate(true)";
                disableAction = "remove Builder.spawnIsolate(true)";
            }
            if (parseOption(PolyglotEngineOptions.SpawnIsolate, "engine.SpawnIsolate", useOptions, systemPropertiesOptions, useSystemProperties) != null) {
                cause = "the engine.SpawnIsolate option or polyglot.engine.SpawnIsolate system property";
                disableAction = "remove engine.SpawnIsolate";
            }
            if (cause != null) {
                throw new IllegalArgumentException(String.format("Polyglot isolate execution was requested by %s, but polyglot isolate support is not available on the class path or module path. " +
                                "Polyglot isolates require JDK 22 or later. To enable polyglot isolates, add the matching isolate artifact for the requested language, for example " +
                                "org.graalvm.polyglot:<language>-isolate (or <language>-isolate-community for GraalVM Community Edition). " +
                                "If isolate execution is not required, %s.",
                                cause, disableAction));
            }
            rejectIsolateSpecificOptions(options, systemPropertiesOptions, useSystemProperties);
        }

        if (useOptions == options) {
            /*
             * If useOptions still aliases the map provided by the Engine builder, copy it before
             * parsing. parseEngineOptions mutates the map, so we must not modify the builder's
             * original options.
             */
            useOptions = new HashMap<>(useOptions);
        }

        Engine temporaryEngine = (Engine) preinitializedEngine;
        PolyglotEngineImpl engine = temporaryEngine == null ? null : (PolyglotEngineImpl) getAPIAccess().getEngineReceiver(temporaryEngine);
        try {
            return buildLocalEngine(permittedLanguages, sandboxPolicy, out, err, in, useOptions, systemPropertiesOptions, useSystemProperties,
                            allowExperimentalOptions, boundEngine, Boolean.TRUE.equals(useIsolatedEngine), messageInterceptor, logHandler, hostLanguage,
                            hostLanguageOnly, registerInActiveEngines, polyglotHostService, exceptionHandler, engine, engine == null);
        } finally {
            Reference.reachabilityFence(temporaryEngine);
        }
    }

    @Override
    public Engine preinitializeEngine(String[] permittedLanguages, SandboxPolicy sandboxPolicy, OutputStream out, OutputStream err, InputStream in,
                    Map<String, String> options, Map<String, String> systemPropertiesOptions, boolean useSystemProperties,
                    boolean allowExperimentalOptions, Boolean useIsolatedEngine, MessageTransport messageInterceptor,
                    Object logHandler, Object hostLanguage, Consumer<PolyglotException> exceptionHandler, int contextCount, Consumer<Engine> initializer, boolean bound) {
        if (ImageInfo.inImageRuntimeCode()) {
            throw new IllegalStateException(
                            "Preinitialized engine state must be created during native-image generation. Initialize the holder class at build time using --initialize-at-build-time=<holder-class>.");
        }
        Map<String, String> useOptions = applyPresetOptions(options, systemPropertiesOptions, useSystemProperties, false);
        if (Boolean.TRUE.equals(useIsolatedEngine) || sandboxPolicy.isStricterOrEqual(SandboxPolicy.ISOLATED) ||
                        parseOption(PolyglotEngineOptions.SpawnIsolate, "engine.SpawnIsolate", useOptions, systemPropertiesOptions, useSystemProperties) != null) {
            throw new IllegalArgumentException("Preinitialized engines do not support polyglot isolates.");
        }
        if (messageInterceptor != null) {
            throw new IllegalArgumentException("Preinitialized engines do not support server transports.");
        }

        // Preparation must start from a fresh local engine, not a persisted or isolated engine.
        Engine temporaryEngine = buildLocalEngine(permittedLanguages, sandboxPolicy, out, err, in, useOptions == options ? new HashMap<>(options) : useOptions,
                        systemPropertiesOptions, useSystemProperties, allowExperimentalOptions, false, false, null, logHandler, hostLanguage, false, false, null, exceptionHandler, null, false);
        PolyglotEngineImpl engine = (PolyglotEngineImpl) getAPIAccess().getEngineReceiver(temporaryEngine);
        try {
            engine.preinitialization = PolyglotEngineImpl.Preinitialization.CALLBACK;
            initializer.accept(temporaryEngine);
            try {
                engine.prepareHostLanguageForPreinitialization(createHostLanguage(createHostAccess()));
                engine.completeExplicitPreinitialization(contextCount, bound);
            } catch (PolyglotEngineException e) {
                throw guestToHostException(engine, e);
            }
            engine.logLevels.clear();
            engine.logHandler.close();
            engine.logHandler = null;
            engine.exceptionHandler = null;
            return temporaryEngine;
        } catch (Throwable failure) {
            // Instrument preparation can fail after ownership of the clean context transferred.
            engine.preinitialization = engine.getPreInitializedContext() == null ? PolyglotEngineImpl.Preinitialization.NONE : PolyglotEngineImpl.Preinitialization.PREPARED;
            try {
                engine.ensureClosed(true, false);
            } catch (Throwable cleanupFailure) {
                if (failure != cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }
    }

    @SuppressWarnings("unchecked")
    private Engine buildLocalEngine(String[] permittedLanguages, SandboxPolicy sandboxPolicy, OutputStream out, OutputStream err, InputStream in,
                    Map<String, String> options, Map<String, String> systemPropertiesOptions, boolean useSystemProperties,
                    boolean allowExperimentalOptions, boolean boundEngine, boolean spawnIsolate, MessageTransport messageInterceptor, Object logHandler,
                    Object hostLanguage, boolean hostLanguageOnly, boolean registerInActiveEngines, Object polyglotHostService, Consumer<PolyglotException> exceptionHandler,
                    PolyglotEngineImpl preinitializedEngine, boolean allowEngineCache) {
        PolyglotEngineImpl impl = null;
        try {
            OutputStream resolvedOut = out == null ? System.out : out;
            OutputStream resolvedErr = err == null ? System.err : err;
            InputStream resolvedIn = in == null ? System.in : in;
            DispatchOutputStream dispatchOut = INSTRUMENT.createDispatchOutput(resolvedOut);
            DispatchOutputStream dispatchErr = INSTRUMENT.createDispatchOutput(resolvedErr);

            LogConfig logConfig = new LogConfig();

            EngineLoggerProvider loggerProvider = null;
            OptionValuesImpl engineOptions = null;
            LogHandler useHandler = null;
            try {
                engineOptions = createEngineOptions(this, options, systemPropertiesOptions, useSystemProperties, logConfig, sandboxPolicy, allowExperimentalOptions);
                useHandler = logHandler != null ? (LogHandler) logHandler : PolyglotEngineImpl.createLogHandler(logConfig, dispatchErr, sandboxPolicy);
                loggerProvider = new PolyglotLoggers.EngineLoggerProvider(useHandler, logConfig.logLevels);
            } finally {
                if (useHandler == null) {
                    useHandler = logHandler != null ? (LogHandler) logHandler : PolyglotEngineImpl.createLogHandler(logConfig, dispatchErr, sandboxPolicy);
                }
                if (loggerProvider == null) {
                    loggerProvider = new PolyglotLoggers.EngineLoggerProvider(useHandler, logConfig.logLevels);
                }
                /*
                 * Print warning even if there are errors in the options. It is common that certain
                 * options are missing if the runtime is not matching.
                 */
                logTruffleRuntimeWarning(permittedLanguages, options, systemPropertiesOptions, useSystemProperties, spawnIsolate, engineOptions, loggerProvider);
            }

            AbstractPolyglotHostService usePolyglotHostService;
            if (polyglotHostService != null) {
                usePolyglotHostService = (AbstractPolyglotHostService) polyglotHostService;
            } else {
                usePolyglotHostService = new DefaultPolyglotHostService(this);
            }

            if (!allowEngineCache && EngineAccessor.RUNTIME.isStoreEnabled(engineOptions)) {
                throw new IllegalArgumentException("Engine cache storage options cannot be combined with explicit engine preinitialization.");
            }
            if (preinitializedEngine != null) {
                preinitializedEngine.validatePreinitializedConfiguration(sandboxPolicy, spawnIsolate, messageInterceptor);
                preinitializedEngine.validatePreinitializedOptions(engineOptions, options, systemPropertiesOptions, useSystemProperties, allowExperimentalOptions);
                impl = preinitializedEngine;
            } else if (allowEngineCache) {
                impl = (PolyglotEngineImpl) EngineAccessor.RUNTIME.tryLoadCachedEngine(engineOptions, loggerProvider);
                if (impl == null && boundEngine && !hostLanguageOnly && !EngineAccessor.RUNTIME.isStoreEnabled(engineOptions)) {
                    impl = preInitializedEngineRef.getAndSet(null);
                }
            }

            if (impl != null) {
                assert hostLanguage.getClass() == impl.getHostLanguageSPI().getClass() || PreInitContextHostLanguage.isInstance(impl.hostLanguage);
                boolean patchSuccess = impl.patch(sandboxPolicy, dispatchOut,
                                dispatchErr,
                                resolvedIn,
                                engineOptions,
                                logConfig,
                                loggerProvider,
                                options,
                                systemPropertiesOptions,
                                useSystemProperties,
                                allowExperimentalOptions,
                                boundEngine,
                                useHandler,
                                (TruffleLanguage<?>) hostLanguage,
                                spawnIsolate,
                                usePolyglotHostService,
                                exceptionHandler);
                if (!patchSuccess) {
                    if (preinitializedEngine != null) {
                        throw new IllegalArgumentException("The preinitialized engine is incompatible with the runtime resource configuration.");
                    }
                    // Engine patching failed create a new engine
                    impl = null;
                }
            }
            if (impl == null) {
                impl = new PolyglotEngineImpl(this, sandboxPolicy,
                                permittedLanguages,
                                dispatchOut,
                                dispatchErr,
                                resolvedIn,
                                engineOptions,
                                logConfig.logLevels,
                                loggerProvider,
                                options,
                                systemPropertiesOptions,
                                useSystemProperties,
                                allowExperimentalOptions,
                                boundEngine, false,
                                messageInterceptor,
                                useHandler,
                                (TruffleLanguage<Object>) hostLanguage,
                                hostLanguageOnly,
                                spawnIsolate,
                                usePolyglotHostService, exceptionHandler);
            }
            Engine engineApi = getAPIAccess().newEngine(engineDispatch, impl, registerInActiveEngines);
            /*
             * When registerInActiveEngines is false, the engine is a local engine decorated by its
             * owning engine. In this case, there's no need to process the reference queue, as it
             * will be processed by the owner.
             */
            if (registerInActiveEngines) {
                getAPIAccess().processReferenceQueue();
            }
            return engineApi;
        } catch (Throwable t) {
            if (impl == null) {
                throw PolyglotImpl.guestToHostException(this, t);
            } else {
                throw PolyglotImpl.guestToHostException(impl, t);
            }
        }
    }

    private static ValidatedOptions validateIsolateOptions(SandboxPolicy sandboxPolicy, Boolean spawnIsolate, Set<String> permittedLanguages, Map<String, String> options,
                    Map<String, String> systemPropertiesOptions, boolean useSystemProperties) {
        String[] spawnIsolateOptionValue = parseOption(PolyglotEngineOptions.SpawnIsolate, "engine.SpawnIsolate", options, systemPropertiesOptions, useSystemProperties);
        IsolatePolicy isolatePolicy = parseOption(PolyglotEngineOptions.IsolateMode, "engine.IsolateMode", options, systemPropertiesOptions, useSystemProperties);
        if (spawnIsolateOptionValue != null) {
            if (Boolean.FALSE.equals(spawnIsolate)) {
                String optionValue = spawnIsolateOptionValue.length == 0 ? "true" : String.join(", ", spawnIsolateOptionValue);
                throw new IllegalArgumentException("Conflicting polyglot isolate configuration: engine.SpawnIsolate is set to " + optionValue +
                                ", but Builder.spawnIsolate(false) disables polyglot isolates. To resolve this, either remove Builder.spawnIsolate(false) " +
                                "or remove the engine.SpawnIsolate option or system property.");
            }
        } else if (hasBeenSet("engine.SpawnIsolate", options, systemPropertiesOptions, useSystemProperties)) {
            if (Boolean.TRUE.equals(spawnIsolate)) {
                throw new IllegalArgumentException("Conflicting polyglot isolate configuration: engine.SpawnIsolate is set to false, " +
                                "but Builder.spawnIsolate(true) requests a polyglot isolate. To resolve this, either remove Builder.spawnIsolate(true) " +
                                "or remove the engine.SpawnIsolate=false option or system property.");
            }
        }
        Map<String, String> optionsWithPresets;
        boolean spawnIsolatePreset = Boolean.TRUE.equals(spawnIsolate) || spawnIsolateOptionValue != null;
        if (sandboxPolicy == SandboxPolicy.TRUSTED && isolatePolicy == IsolatePolicy.INTERNAL) {
            optionsWithPresets = options;
        } else {
            optionsWithPresets = new HashMap<>(options);
            if (sandboxPolicy.isStricterOrEqual(SandboxPolicy.ISOLATED)) {
                long isolateXmx = parseOption(PolyglotEngineOptions.MaxIsolateMemory, "engine.MaxIsolateMemory", options, systemPropertiesOptions, useSystemProperties);
                if (isolateXmx == -1) {
                    throw sandboxPolicyException(sandboxPolicy, "The engine.MaxIsolateMemory option is not set, but must be set to maximum polyglot isolate heap size.",
                                    "set Builder.option(\"engine.MaxIsolateMemory\", \"<maximum isolate heap size>\")");
                }
                if (hasBeenSet("engine.HostCallStackHeadRoom", options, systemPropertiesOptions, useSystemProperties)) {
                    long stackHeadRoom = parseOption(PolyglotEngineOptions.HostCallStackHeadRoom, "engine.HostCallStackHeadRoom", options, systemPropertiesOptions, useSystemProperties);
                    if (stackHeadRoom < 128 * 1024) {
                        throw sandboxPolicyException(sandboxPolicy,
                                        String.format("The engine.HostCallStackHeadRoom option is set to %dB, but must be set to at least 128KB.", stackHeadRoom),
                                        String.format("use the default value by removing Builder.option(\"engine.HostCallStackHeadRoom\", \"%dB\") or increase its value",
                                                        stackHeadRoom));
                    }
                } else {
                    optionsWithPresets.put("engine.HostCallStackHeadRoom", "128KB");
                }
                if (!spawnIsolatePreset) {
                    if (spawnIsolate != null) {
                        throw sandboxPolicyException(sandboxPolicy,
                                        "The Builder.spawnIsolate() is set to false, but must be set to true.",
                                        "use the engine's permitted languages by removing Builder.spawnIsolate(false)");
                    } else if (hasBeenSet("engine.SpawnIsolate", options, systemPropertiesOptions, useSystemProperties)) {
                        throw sandboxPolicyException(sandboxPolicy,
                                        "The engine.SpawnIsolate option is set to false, but must be set to true or to the set of languages that should be initialized.",
                                        "use the engine's permitted languages by removing Builder.option(\"engine.SpawnIsolate\", \"false\") or set it to the set of languages that should be initialized");
                    } else {
                        spawnIsolatePreset = true;
                    }
                }
            }
            if (sandboxPolicy.isStricterOrEqual(SandboxPolicy.UNTRUSTED)) {
                boolean forceStaticObjectSafetyChecks = parseOption(PolyglotEngineOptions.ForceStaticObjectSafetyChecks, "engine.ForceStaticObjectSafetyChecks", options,
                                systemPropertiesOptions, useSystemProperties);
                if (!forceStaticObjectSafetyChecks) {
                    if (hasBeenSet("engine.ForceStaticObjectSafetyChecks", options, systemPropertiesOptions, useSystemProperties)) {
                        throw sandboxPolicyException(sandboxPolicy, "The engine.ForceStaticObjectSafetyChecks option is set to false, but must be set to true.",
                                        "use the default value (true) by removing Builder.option(\"engine.ForceStaticObjectSafetyChecks\", \"false\") or set it to true");
                    } else {
                        optionsWithPresets.put("engine.ForceStaticObjectSafetyChecks", "true");
                    }
                }
                if (hasBeenSet("sandbox.MaxASTDepth", options, systemPropertiesOptions, useSystemProperties)) {
                    OptionKey<Integer> maxASTDepthOptionKey = EngineAccessor.SANDBOX.getMaxASTDepthOption();
                    int maxASTDepth = parseOption(maxASTDepthOptionKey, "sandbox.MaxASTDepth", options, systemPropertiesOptions, useSystemProperties);
                    long minInterpreterCallStackheadRoom = PolyglotEngineOptions.getMinInterpreterCallStackHeadRoom(maxASTDepth);
                    if (hasBeenSet("engine.InterpreterCallStackHeadRoom", options, systemPropertiesOptions, useSystemProperties)) {
                        long interpreterCallStackHeadRoom = parseOption(PolyglotEngineOptions.InterpreterCallStackHeadRoom, "engine.InterpreterCallStackHeadRoom", options, systemPropertiesOptions,
                                        useSystemProperties);
                        if (interpreterCallStackHeadRoom < minInterpreterCallStackheadRoom) {
                            throw sandboxPolicyException(sandboxPolicy,
                                            "The engine.InterpreterCallStackHeadRoom option is set too low, minimum engine.InterpreterCallStackHeadRoom for sandbox.MaxASTDepth " + maxASTDepth +
                                                            " is " + minInterpreterCallStackheadRoom + " bytes.",
                                            "set engine.InterpreterCallStackHeadRoom higher, sandbox.MaxASTDepth lower, or leave engine.InterpreterCallStackHeadRoom unset and let the system figure out the right value");
                        }
                    } else {
                        optionsWithPresets.put("engine.InterpreterCallStackHeadRoom", minInterpreterCallStackheadRoom + "B");
                    }
                } else {
                    /*
                     * MaxASTDepth is mandatory for the UNTRUSTED sandbox policy, we fail later.
                     */
                }

                if (isolatePolicy != IsolatePolicy.EXTERNAL) {
                    UntrustedCodeMitigationPolicy policy = parseOption(PolyglotEngineOptions.UntrustedCodeMitigation, "engine.UntrustedCodeMitigation", options, systemPropertiesOptions,
                                    useSystemProperties);
                    if (policy == UntrustedCodeMitigationPolicy.NONE) {
                        if (hasBeenSet("engine.UntrustedCodeMitigation", options, systemPropertiesOptions, useSystemProperties)) {
                            throw sandboxPolicyException(sandboxPolicy, "The engine.UntrustedCodeMitigation option is set to none, but must be set to software.",
                                            "use the default value (software) by removing Builder.option(\"engine.UntrustedCodeMitigation\", \"none\") or set it to software");
                        } else {
                            optionsWithPresets.put("engine.UntrustedCodeMitigation", "software");
                        }
                    } else if (policy == UntrustedCodeMitigationPolicy.HARDWARE) {
                        // The memory protection key does not cover the Hotspot scenario, where the
                        // Hotspot heap lacks protection against access GR-36410,
                        // nor does it extend to the stack, given that the stack is shared between
                        // isolates and the host GR-27264.
                        throw sandboxPolicyException(sandboxPolicy, "The engine.UntrustedCodeMitigation option is set to hardware, but must be set to software.",
                                        "use the default value (software) by removing Builder.option(\"engine.UntrustedCodeMitigation\", \"hardware\") or set it to software");
                    }
                }
            }
        }
        if (!spawnIsolatePreset && // Spawn isolate not explicitly requested
                        spawnIsolate == null && !hasBeenSet("engine.SpawnIsolate", options, systemPropertiesOptions, useSystemProperties) && // Spawn isolate not explicitly disabled
                        !LanguageCache.languages().keySet().containsAll(permittedLanguages) && // languages in non-isolated form are not installed
                        // doesn't use explicit isolate library
                        parseOption(PolyglotEngineOptions.IsolateLibrary, "engine.IsolateLibrary", options, systemPropertiesOptions, useSystemProperties) == null && //
                        EngineAccessor.ISOLATE.hasIsolateLibraryForLanguages(permittedLanguages)) { // languages in isolated form are installed
            // If guest languages are available only in the polyglot isolate form force a polyglot isolate usage.
            spawnIsolatePreset = true;
        }
        if (!spawnIsolatePreset) {
            rejectIsolateSpecificOptions(optionsWithPresets, systemPropertiesOptions, useSystemProperties);
        }
        UntrustedCodeMitigationPolicy policy = parseOption(PolyglotEngineOptions.UntrustedCodeMitigation, "engine.UntrustedCodeMitigation", optionsWithPresets, systemPropertiesOptions,
                        useSystemProperties);
        if (policy == UntrustedCodeMitigationPolicy.HARDWARE) {
            boolean memoryProtectionSet = hasBeenSet("engine.IsolateMemoryProtection", optionsWithPresets, systemPropertiesOptions, useSystemProperties);
            boolean memoryProtectionValue = parseOption(PolyglotEngineOptions.IsolateMemoryProtection, "engine.IsolateMemoryProtection", optionsWithPresets, systemPropertiesOptions,
                            useSystemProperties);
            if (memoryProtectionSet && !memoryProtectionValue) {
                // Conflict in options UntrustedCodeMitigation is set to hardware and
                // IsolateMemoryProtection is set to false.
                throw new IllegalArgumentException("The engine.UntrustedCodeMitigation is set to hardware, but the engine.IsolateMemoryProtection is set to false. " +
                                "In order to resolve this remove Builder.option(\"engine.UntrustedCodeMitigation\", \"hardware\") to use the software untrusted code mitigation or remove " +
                                "Builder.option(\"engine.IsolateMemoryProtection\", \"false\") to use the hardware untrusted code mitigation");
            }
        }
        if (isolatePolicy == IsolatePolicy.EXTERNAL) {
            /*
             * These options are specific to internal (native-image) isolation and have no effect in
             * external (process) isolate mode. Remove them to avoid unnecessary overhead and
             * potential confusion.
             */
            optionsWithPresets.remove("engine.UntrustedCodeMitigation");
            optionsWithPresets.remove("engine.IsolateMemoryProtection");
        }
        return new ValidatedOptions(spawnIsolatePreset, optionsWithPresets);
    }

    private static void rejectIsolateSpecificOptions(Map<String, String> options, Map<String, String> systemPropertiesOptions, boolean useSystemProperties) {
        // If engine.SpawnIsolate is disabled, none of the isolation-specific options must be
        // set.
        String invalidOption = null;
        for (String isolateSpecificOption : PolyglotEngineOptions.ISOLATE_SPECIFIC_OPTIONS) {
            if (hasBeenSet(isolateSpecificOption, options, systemPropertiesOptions, useSystemProperties)) {
                invalidOption = isolateSpecificOption;
                break;
            }
        }
        if (invalidOption == null) {
            out: for (String key : options.keySet()) {
                for (String isolateMapOption : PolyglotEngineOptions.ISOLATE_SPECIFIC_MAP_OPTIONS) {
                    if (key.startsWith(isolateMapOption)) {
                        invalidOption = key;
                        break out;
                    }
                }
            }
        }
        if (invalidOption != null) {
            throw new IllegalArgumentException(String.format("The isolated heap is not enabled, but isolate specific option %s is set. " +
                            "In order to resolve this enable heap isolation by setting Builder.sandbox(SandboxPolicy.ISOLATED) or " +
                            "by setting the Builder.spawnIsolate(true) or remove the isolate specific option.",
                            invalidOption));
        }
    }

    private record ValidatedOptions(boolean spawnIsolate, Map<String, String> options) {
    }

    private static <T> T parseOption(OptionKey<T> key, String keyName, Map<String, String> options,
                    Map<String, String> systemPropertiesOptions, boolean useSystemProperties) {
        String value = options.get(keyName);
        if (value != null) {
            return key.getType().convert(value);
        }
        if (useSystemProperties) {
            value = systemPropertiesOptions.get(keyName);
            if (value != null) {
                return key.getType().convert(value);
            }
        }
        return key.getDefaultValue();
    }

    private static boolean hasBeenSet(String keyName, Map<String, String> options,
                    Map<String, String> systemPropertiesOptions, boolean useSystemProperties) {
        return options.containsKey(keyName) || (useSystemProperties && systemPropertiesOptions.containsKey(keyName));
    }

    /**
     * Returns an array of languages that should be spawned in the isolated engine. An empty array
     * represents all languages. The {@code null} means no isolation.
     *
     */
    private static String[] resolveIsolatedLanguages(ValidatedOptions validatedOptions, Map<String, String> systemPropertiesOptions, boolean useSystemProperties) {
        String[] spawnIsolate = parseOption(PolyglotEngineOptions.SpawnIsolate, "engine.SpawnIsolate", validatedOptions.options(), systemPropertiesOptions, useSystemProperties);
        if (spawnIsolate == null && (validatedOptions.spawnIsolate() || parseOption(PolyglotEngineOptions.UntrustedCodeMitigation, "engine.UntrustedCodeMitigation", validatedOptions.options(),
                        systemPropertiesOptions,
                        useSystemProperties) != UntrustedCodeMitigationPolicy.NONE)) {
            spawnIsolate = EMPTY_LANGUAGES;
        }
        return spawnIsolate;
    }

    private static void logTruffleRuntimeWarning(String[] permittedLanguages, Map<String, String> options, Map<String, String> systemPropertiesOptions, boolean useSystemProperties,
                    boolean spawnIsolate, OptionValuesImpl engineOptions, EngineLoggerProvider loggerProvider) {
        boolean warnInterpreterOnly;
        if (engineOptions == null) {
            warnInterpreterOnly = parseOption(PolyglotEngineOptions.WarnInterpreterOnly, "engine.WarnInterpreterOnly", options, systemPropertiesOptions, useSystemProperties);
        } else {
            warnInterpreterOnly = engineOptions.get(PolyglotEngineOptions.WarnInterpreterOnly);
        }

        if (warnInterpreterOnly && Truffle.getRuntime().getClass() == DefaultTruffleRuntime.class && !spawnIsolate) {
            DefaultTruffleRuntime runtime = (DefaultTruffleRuntime) Truffle.getRuntime();
            String reason = runtime.getFallbackReason();
            if (reason == null) {
                reason = "Unknown cause.";
            }
            String warning;
            boolean hasExplicitPermittedLanguages = permittedLanguages.length > 0;
            Collection<Set<String>> availableIsolatedLanguages;
            boolean hasAvailableIsolateLibrary;
            if (hasExplicitPermittedLanguages) {
                hasAvailableIsolateLibrary = EngineAccessor.ISOLATE.hasIsolateLibraryForLanguages(new HashSet<>(Arrays.asList(permittedLanguages)));
                availableIsolatedLanguages = hasAvailableIsolateLibrary ? List.of(new HashSet<>(Arrays.asList(permittedLanguages))) : List.of();
            } else {
                availableIsolatedLanguages = EngineAccessor.ISOLATE.getAvailableIsolatedLanguages();
                hasAvailableIsolateLibrary = !availableIsolatedLanguages.isEmpty();
            }
            /*
             * Suggest polyglot isolates only when the fallback runtime was not explicitly selected
             * by an embedder, TruffleAttach initialized successfully, and an isolate library is
             * available. If no permitted languages were specified, remind the embedder that isolate
             * execution must select languages explicitly.
             */
            if (!runtime.isExplicitlyRequested() &&
                            JDKSupport.getInitializationErrorMessage() == null &&
                            hasAvailableIsolateLibrary) {
                if (availableIsolatedLanguages.size() == 1) {
                    String permittedLanguagesParameters = formatLanguageParameters(availableIsolatedLanguages.iterator().next());
                    warning = String.format(
                                    "The polyglot engine uses a fallback runtime that does not support runtime compilation to native code.%n" +
                                                    "Execution without runtime compilation will negatively impact the guest application performance.%n" +
                                                    "The following cause was found: %s%n" +
                                                    "To enable the optimizing runtime, use one of the following options:%n" +
                                                    "- Run on a Java runtime that supports GraalVM runtime optimization. See https://www.graalvm.org/latest/reference-manual/embed-languages/#runtime-optimization-support for compatibility details.%n" +
                                                    "- Enable polyglot isolate execution for explicitly selected languages, for example Context.newBuilder(%s).spawnIsolate(!Engine.supportsCompilation()).build().%n" +
                                                    "See https://www.graalvm.org/latest/reference-manual/embed-languages/#polyglot-isolates for instructions.%n" +
                                                    "To disable this warning use the '--engine.WarnInterpreterOnly=false' option or the '-Dpolyglot.engine.WarnInterpreterOnly=false' system property.",
                                    reason, permittedLanguagesParameters);
                } else {
                    String isolateLanguageExamples = availableIsolatedLanguages.stream().//
                                    map(PolyglotImpl::formatLanguageParameters).//
                                    sorted().//
                                    map((languageParameters) -> "  Context.newBuilder(" + languageParameters + ").spawnIsolate(!Engine.supportsCompilation()).build()").//
                                    collect(Collectors.joining(System.lineSeparator()));
                    warning = String.format(
                                    "The polyglot engine uses a fallback runtime that does not support runtime compilation to native code.%n" +
                                                    "Execution without runtime compilation will negatively impact the guest application performance.%n" +
                                                    "The following cause was found: %s%n" +
                                                    "To enable the optimizing runtime, use one of the following options:%n" +
                                                    "- Run on a Java runtime that supports GraalVM runtime optimization. See https://www.graalvm.org/latest/reference-manual/embed-languages/#runtime-optimization-support for compatibility details.%n" +
                                                    "- Enable polyglot isolate execution for explicitly selected languages, for example:%n%s%n" +
                                                    "See https://www.graalvm.org/latest/reference-manual/embed-languages/#polyglot-isolates for instructions.%n" +
                                                    "To disable this warning use the '--engine.WarnInterpreterOnly=false' option or the '-Dpolyglot.engine.WarnInterpreterOnly=false' system property.",
                                    reason, isolateLanguageExamples);
                }
            } else {
                warning = String.format("""
                                The polyglot engine uses a fallback runtime that does not support runtime compilation to native code.
                                Execution without runtime compilation will negatively impact the guest application performance.
                                The following cause was found: %s
                                For more information see: https://www.graalvm.org/latest/reference-manual/embed-languages/#runtime-optimization-support.
                                To disable this warning use the '--engine.WarnInterpreterOnly=false' option or the '-Dpolyglot.engine.WarnInterpreterOnly=false' system property.""", reason);
            }
            loggerProvider.apply("engine").log(Level.WARNING, warning);
        }
    }

    private static String formatLanguageParameters(Set<String> languages) {
        return languages.stream().sorted().map((id) -> '"' + id + '"').collect(Collectors.joining(", "));
    }

    @Override
    protected OptionDescriptors createEngineOptionDescriptors() {
        return PolyglotEngineImpl.createEngineOptionDescriptors();
    }

    static OptionValuesImpl createEngineOptions(PolyglotImpl polyglot, Map<String, String> options, Map<String, String> systemPropertiesOptions, boolean useSystemProperties,
                    LogConfig logOptions, SandboxPolicy sandboxPolicy, boolean allowExperimentalOptions) {
        OptionDescriptors engineOptionDescriptors = polyglot.createEngineOptionDescriptors();
        Map<String, String> engineOptions = new HashMap<>();
        if (useSystemProperties) {
            PolyglotEngineImpl.parseEngineOptions(systemPropertiesOptions, engineOptions, logOptions);
        } else if (ImageInfo.inImageRuntimeCode()) {
            /*
             * In native-image, constant options do not need to be looked up because both constant
             * and preset options are set during the native-image build.
             */
        } else {
            /*
             * On HotSpot, when system properties are disabled, we still need to apply constant
             * options to keep values consistent between ConstantOptionKey and OptionValuesImpl.
             *
             * Since system properties are not read in this mode, we must tolerate and ignore
             * unknown option names.
             */
            Map<String, String> constantOptionCandidates = new HashMap<>();
            PolyglotEngineImpl.parseEngineOptions(systemPropertiesOptions, constantOptionCandidates, new LogConfig());
            for (var entry : constantOptionCandidates.entrySet()) {
                OptionDescriptor descriptor = engineOptionDescriptors.get(entry.getKey());
                if (descriptor != null && descriptor.isConstant()) {
                    engineOptions.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
        }
        PolyglotEngineImpl.parseEngineOptions(options, engineOptions, logOptions);
        OptionValuesImpl values = new OptionValuesImpl(engineOptionDescriptors, sandboxPolicy, true);
        values.putAll(engineOptions, allowExperimentalOptions, null);
        if (ImageInfo.inImageBuildtimeCode() && values.get(PolyglotContextOptions.RequirePreinitializedContext)) {
            throw PolyglotEngineException.illegalArgument("engine.RequirePreinitializedContext is a runtime-only testing option and cannot be enabled during native image building.");
        }
        return values;
    }

    private Map<String, String> applyPresetOptions(Map<String, String> options, Map<String, String> systemPropertiesOptions, boolean useSystemProperties, boolean hostLanguageOnly) {
        Map<String, String> defaults = presetOptions;
        if (defaults.isEmpty()) {
            return options;
        }
        if (hostLanguageOnly) {
            defaults = PolyglotEngineOptions.filterHostOptions(createEngineOptionDescriptors(), defaults);
        }
        Map<String, String> newOptions = new HashMap<>(options);
        for (String key : defaults.keySet()) {
            if (!options.containsKey(key) && !(useSystemProperties && systemPropertiesOptions.containsKey(key))) {
                newOptions.put(key, defaults.get(key));
            }
        }
        return newOptions;
    }

    /**
     * Pre-initializes a polyglot engine instance.
     */
    @Override
    @SuppressWarnings("unchecked")
    public void preInitializeEngine() {
        PolyglotEngineImpl engine = createDefaultEngine(new PreInitContextHostLanguage());
        Object apiEngine = getAPIAccess().newEngine(engineDispatch, engine, false);
        try {
            engine.preInitialize();
        } finally {
            Reference.reachabilityFence(apiEngine);
            // Reset language homes from native-image compilation time, will be recomputed in
            // image execution time
            LanguageCache.resetNativeImageCacheLanguageHomes();
            // Clear logger settings
            engine.logLevels.clear();
            engine.logHandler.close();
            engine.logHandler = null;
        }
        preInitializedEngineRef.set(engine);
    }

    /*
     * Used for preinitialized contexts and fallback engine.
     */
    PolyglotEngineImpl createDefaultEngine(TruffleLanguage<Object> hostLanguage) {
        Map<String, String> systemPropertiesOptions = getAPIAccess().readOptionsFromSystemProperties();
        Map<String, String> options = applyPresetOptions(Map.of(), systemPropertiesOptions, true, false);
        LogConfig logConfig = new LogConfig();
        SandboxPolicy sandboxPolicy = SandboxPolicy.TRUSTED;
        OptionValuesImpl engineOptions = PolyglotImpl.createEngineOptions(this, options, systemPropertiesOptions, true, logConfig, sandboxPolicy, true);
        DispatchOutputStream out = INSTRUMENT.createDispatchOutput(System.out);
        DispatchOutputStream err = INSTRUMENT.createDispatchOutput(System.err);
        LogHandler logHandler = PolyglotEngineImpl.createLogHandler(logConfig, err, sandboxPolicy);
        EngineLoggerProvider loggerProvider = new PolyglotLoggers.EngineLoggerProvider(logHandler, logConfig.logLevels);
        final PolyglotEngineImpl engine = new PolyglotEngineImpl(this, sandboxPolicy, new String[0], out, err, System.in, engineOptions, logConfig.logLevels, loggerProvider, options,
                        systemPropertiesOptions, true, true, true, true, null, logHandler, hostLanguage, false, false, new DefaultPolyglotHostService(this), null);
        getAPIAccess().newEngine(engineDispatch, engine, false);
        return engine;
    }

    @SuppressWarnings("unchecked")
    @Override
    public TruffleLanguage<Object> createHostLanguage(Object access) {
        return (TruffleLanguage<Object>) EngineAccessor.HOST.createDefaultHostLanguage(this, (AbstractHostAccess) access);
    }

    /**
     * Cleans the pre-initialized polyglot engine instance.
     */
    @Override
    public void resetPreInitializedEngine() {
        preInitializedEngineRef.set(null);
    }

    /**
     * Internal method do not use.
     */
    @Override
    public Class<?> loadLanguageClass(String className) {
        AbstractClassLoaderSupplier classLoaderSupplier = EngineAccessor.loader();
        ClassLoader loader = classLoaderSupplier.get();
        if (loader != null) {
            try {
                Class<?> clazz = loader.loadClass(className);
                if (classLoaderSupplier.accepts(clazz)) {
                    Module clazzModule = clazz.getModule();
                    JDKSupport.exportTransitivelyTo(clazzModule);
                    return clazz;
                }
            } catch (ClassNotFoundException e) {
            }
        }
        return null;
    }

    @Override
    public <S, T> Object newTargetTypeMapping(Class<S> sourceType, Class<T> targetType, Predicate<S> acceptsValue, Function<S, T> convertValue, TargetMappingPrecedence precedence) {
        return EngineAccessor.HOST.newTargetTypeMapping(sourceType, targetType, acceptsValue, convertValue, precedence);
    }

    Object asValue(PolyglotContextImpl currentContext, Object hostValue) {
        if (currentContext != null) {
            // if we are currently entered in a context just use it and bind the value to it.
            return currentContext.asValue(hostValue);
        }
        /*
         * No entered context. Try to do something reasonable.
         */
        assert !getAPIAccess().isValue(hostValue);
        Object guestValue = null;
        if (hostValue == null) {
            return hostNull;
        } else if (isGuestPrimitive(hostValue)) {
            return getAPIAccess().newValue(primitiveValues.get(hostValue.getClass()), null, hostValue, null);
        } else if (PolyglotWrapper.isInstance(hostValue)) {
            // host wrappers can nicely reuse the associated context
            PolyglotLanguageContext languageContext = PolyglotWrapper.getLanguageContext(hostValue);
            assert languageContext != null : "HostWrappers must be guaranteed to have non-null language context.";
            guestValue = PolyglotWrapper.getGuestObject(hostValue);
            return languageContext.asValue(guestValue);
        } else {
            /*
             * We currently cannot support doing interop without a context so we create our own
             * value representations wit null for this case. No interop messages are used until they
             * are unboxed in PolyglotContextImpl#toGuestValue where a context will be attached.
             */
            if (hostValue instanceof TruffleObject) {
                guestValue = hostValue;
            } else {
                if (hostValue instanceof Proxy) {
                    guestValue = EngineAccessor.HOST.toDisconnectedHostProxy(hostValue);
                } else {
                    guestValue = EngineAccessor.HOST.toDisconnectedHostObject(hostValue);
                }
            }
            return getAPIAccess().newValue(hostValue instanceof BigInteger ? disconnectedBigIntegerHostValue : disconnectedHostValue, null, guestValue, null);
        }
    }

    @Override
    @TruffleBoundary
    public Object asValue(Object hostValue) {
        PolyglotContextImpl currentContext = PolyglotFastThreadLocals.getContext(null);
        try {
            return asValue(currentContext, hostValue);
        } catch (Throwable t) {
            if (currentContext != null) {
                throw PolyglotImpl.guestToHostException(currentContext, t);
            } else {
                throw PolyglotImpl.guestToHostException(this, t);
            }
        }
    }

    @Override
    public Value fromByteBasedString(byte[] bytes, int offset, int length, int encoding, boolean copy) {
        return (Value) asValue(TruffleString.fromByteArrayUncached(bytes, offset, length, mapStringEncoding(encoding), copy));
    }

    @Override
    public Value fromNativeString(long basePointer, int byteOffset, int byteLength, int encoding, boolean copy) {
        return (Value) asValue(EngineAccessor.STRINGS.fromNativePointerEmbedder(basePointer, byteOffset, byteLength, mapStringEncoding(encoding), copy));
    }

    static Encoding mapStringEncoding(int encoding) {
        return LazyEncodings.TABLE[encoding];
    }

    @Override
    public FileSystem newDefaultFileSystem(String hostTmpDir) {
        return FileSystems.newDefaultFileSystem(hostTmpDir);
    }

    @Override
    public FileSystem allowInternalResourceAccess(FileSystem fileSystem, boolean readOnlyResources) {
        return FileSystems.allowInternalResourceAccess(fileSystem, readOnlyResources);
    }

    @Override
    public FileSystem newReadOnlyFileSystem(FileSystem fileSystem) {
        return FileSystems.newReadOnlyFileSystem(fileSystem);
    }

    @Override
    public FileSystem newNIOFileSystem(java.nio.file.FileSystem fileSystem) {
        return FileSystems.newNIOFileSystem(fileSystem);
    }

    @Override
    public FileSystem newCompositeFileSystem(FileSystem fallbackFileSystem, Selector... delegates) {
        return FileSystems.newCompositeFileSystem(fallbackFileSystem, delegates);
    }

    @Override
    public FileSystem newDenyIOFileSystem() {
        return FileSystems.newDenyIOFileSystem();
    }

    @Override
    public ByteSequence asByteSequence(Object object) {
        return (ByteSequence) object;
    }

    ThreadScope createThreadScope() {
        if (EngineAccessor.ISOLATE.isIsolateGuest()) {
            // In polyglot isolate return new scope.
            return EngineAccessor.ISOLATE.createThreadScope(this);
        } else {
            return null;
        }
    }

    @Override
    public LogHandler newLogHandler(Object logHandlerOrStream) {
        return PolyglotLoggers.asLogHandler(logHandlerOrStream);
    }

    @Override
    public AbstractHostAccess createHostAccess() {
        return new PolyglotHostAccess(this);
    }

    @Override
    public boolean isHostFileSystem(FileSystem fileSystem) {
        return FileSystems.isHostFileSystem(fileSystem);
    }

    @Override
    public boolean copyResources(Path targetFolder, String... components) throws IOException {
        return InternalResourceCache.copyResourcesForNativeImage(targetFolder, components);
    }

    @Override
    public String getTruffleVersion() {
        return TRUFFLE_VERSION;
    }

    @Override
    public boolean supportsCompilation() {
        return !(Truffle.getRuntime() instanceof DefaultTruffleRuntime);
    }

    @Override
    public String findLanguage(File file) throws IOException {
        Objects.requireNonNull(file);
        String mimeType = findMimeType(file);
        if (mimeType != null) {
            return findLanguage(mimeType);
        } else {
            return null;
        }
    }

    @Override
    public String findLanguage(URL url) throws IOException {
        String mimeType = findMimeType(url);
        if (mimeType != null) {
            return findLanguage(mimeType);
        } else {
            return null;
        }
    }

    @Override
    public String findMimeType(File file) throws IOException {
        Objects.requireNonNull(file);
        TruffleFile truffleFile;
        try {
            truffleFile = EngineAccessor.LANGUAGE.getTruffleFile(file.toPath().toString(), getDefaultFileSystemContext());
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            throw new AssertionError("Inconsistent path", e);
        }
        return truffleFile.detectMimeType();
    }

    @Override
    public String findMimeType(URL url) throws IOException {
        Objects.requireNonNull(url);
        return EngineAccessor.SOURCE.findMimeType(url, getDefaultFileSystemContext());
    }

    @Override
    public String findLanguage(String mimeType) {
        Objects.requireNonNull(mimeType);
        LanguageCache cache = LanguageCache.languageMimes().get(mimeType);
        if (cache != null) {
            return cache.getId();
        }
        return null;
    }

    @Override
    public Object buildSource(String language, Object origin, URI uri, String name, String mimeType, Object content, boolean interactive, boolean internal, boolean cached,
                    Charset encoding, URL url, String path, Map<String, String> options)
                    throws IOException {
        assert language != null;
        com.oracle.truffle.api.source.Source.SourceBuilder builder;
        APIAccess apiAccess = getAPIAccess();
        if (origin instanceof File) {
            builder = EngineAccessor.SOURCE.newBuilder(language, (File) origin);
        } else if (origin instanceof CharSequence) {
            builder = com.oracle.truffle.api.source.Source.newBuilder(language, ((CharSequence) origin), name);
        } else if (apiAccess.isByteSequence(origin)) {
            builder = com.oracle.truffle.api.source.Source.newBuilder(language, apiAccess.asByteSequence(origin), name);
        } else if (origin instanceof Reader) {
            builder = com.oracle.truffle.api.source.Source.newBuilder(language, (Reader) origin, name);
        } else if (origin instanceof URL) {
            builder = com.oracle.truffle.api.source.Source.newBuilder(language, (URL) origin);
        } else if (origin == CONTENT_NONE) {
            builder = com.oracle.truffle.api.source.Source.newBuilder(language, "", name).content(CONTENT_NONE);
        } else {
            throw shouldNotReachHere();
        }

        if (origin instanceof File || origin instanceof URL) {
            EngineAccessor.SOURCE.setFileSystemContext(builder, getDefaultFileSystemContext());
        }

        EngineAccessor.SOURCE.setEmbedderSource(builder, true);
        if (url != null) {
            EngineAccessor.SOURCE.setURL(builder, url);
        }
        if (path != null) {
            EngineAccessor.SOURCE.setPath(builder, path);
        }

        if (content instanceof CharSequence) {
            builder.content((CharSequence) content);
        } else if (apiAccess.isByteSequence(content)) {
            builder.content(apiAccess.asByteSequence(content));
        }

        builder.uri(uri);
        builder.name(name);
        builder.internal(internal);
        builder.interactive(interactive);
        builder.mimeType(mimeType);
        builder.cached(cached);
        builder.encoding(encoding);
        if (options != null) {
            builder.options(options);
        }

        try {
            return PolyglotImpl.getOrCreatePolyglotSource(this, builder.build());
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw shouldNotReachHere(e);
        }
    }

    private Object getDefaultFileSystemContext() {
        Object res = defaultFileSystemContext;
        if (res == null) {
            synchronized (this) {
                res = defaultFileSystemContext;
                if (res == null) {
                    EmbedderFileSystemContext context = new EmbedderFileSystemContext(this);
                    res = EngineAccessor.LANGUAGE.createFileSystemContext(context, context.fileSystem);
                    defaultFileSystemContext = res;
                }
            }
        }
        return res;
    }

    static final class EmbedderFileSystemContext {

        private final PolyglotImpl impl;
        final FileSystem fileSystem;

        final Map<String, LanguageCache> cachedLanguages = LanguageCache.languages();
        final Supplier<Map<String, Collection<? extends TruffleFile.FileTypeDetector>>> fileTypeDetectors = FileSystems.newFileTypeDetectorsSupplier(cachedLanguages.values());

        EmbedderFileSystemContext(PolyglotImpl impl) {
            this.impl = Objects.requireNonNull(impl);
            this.fileSystem = FileSystems.newDefaultFileSystem(null);
        }

        PolyglotImpl getImpl() {
            return impl;
        }
    }

    static Object getOrCreatePolyglotSource(PolyglotImpl polyglot, Source source) {
        return EngineAccessor.SOURCE.getOrCreatePolyglotSource(source, (t) -> polyglot.getAPIAccess().newSource(polyglot.getSourceDispatch(), t));
    }

    static Object getPolyglotSourceSection(PolyglotImpl polyglot, com.oracle.truffle.api.source.SourceSection sourceSection) {
        if (sourceSection == null) {
            return null;
        }
        Object polyglotSource = getOrCreatePolyglotSource(polyglot, sourceSection.getSource());
        return polyglot.getAPIAccess().newSourceSection(polyglotSource, polyglot.sourceSectionDispatch, sourceSection);
    }

    /**
     * Performs necessary conversions for exceptions coming from the engine and thrown to the
     * instrument API. The conversion must happen exactly once per API call, that is why this
     * coercion should only be used in the catch block at the outermost API call.
     */
    @SuppressWarnings("unchecked")
    @TruffleBoundary
    static <T extends Throwable> RuntimeException engineToLanguageException(Throwable t) throws T {
        // Note: this assertion does not trigger with unnamed to module bridge
        // the api access way to check for polyglot exception is not easily available
        assert !(t instanceof org.graalvm.polyglot.PolyglotException) : "polyglot exceptions must not be thrown to the guest language";
        PolyglotEngineException.rethrow(t);
        throw (T) t;
    }

    /**
     * Performs necessary conversions for exceptions coming from the engine and thrown to the
     * language API. The conversion must happen exactly once per API call, that is why this coercion
     * should only be used in the catch block at the outermost instrumentation API call.
     */
    @SuppressWarnings("unchecked")
    @TruffleBoundary
    static <T extends Throwable> RuntimeException engineToInstrumentException(Throwable t) throws T {
        // Note: this assertion does not trigger with unnamed to module bridge
        // the api access way to check for polyglot exception is not easily available
        assert !(t instanceof org.graalvm.polyglot.PolyglotException) : "polyglot exceptions must not be thrown to the guest instrument";
        PolyglotEngineException.rethrow(t);
        throw (T) t;
    }

    static <T extends Throwable> RuntimeException guestToHostException(PolyglotLanguageContext languageContext, T e, boolean entered) {
        PolyglotContextImpl context = languageContext != null ? languageContext.context : null;
        return guestToHostException(context, languageContext, e, entered);
    }

    static <T extends Throwable> RuntimeException guestToHostException(PolyglotContextImpl context, T e) {
        return guestToHostException(context, null, e, true);
    }

    /**
     * Performs necessary conversions for exceptions coming from the engine or language and thrown
     * to the polyglot embedding API. The conversion must happen exactly once per API call, that is
     * why this coercion should only be used in the catch block at the outermost API call.
     */
    @TruffleBoundary
    static <T extends Throwable> RuntimeException guestToHostException(PolyglotContextImpl context, PolyglotLanguageContext languageContext, T e, boolean entered) {
        PolyglotEngineException.rethrow(e);
        PolyglotException exception = translateGuestException(context, languageContext, e, entered);
        return invokeCustomExceptionHandler(context.engine, exception);
    }

    @TruffleBoundary
    static RuntimeException guestToHostExceptionInsideRoot(PolyglotLanguageContext languageContext, Throwable t, boolean entered) {
        if (t instanceof PolyglotEngineException expected) {
            return expected;
        }
        PolyglotException exception = translateGuestException(languageContext.context, languageContext, t, entered);
        try {
            return invokeCustomExceptionHandler(languageContext.getEngine(), exception);
        } catch (Throwable replacement) {
            // A handler may throw even a checked exception. Preserve it across the exit poll.
            throw new ExceptionHandlerFailure(replacement);
        }
    }

    @SuppressWarnings("serial")
    private static final class ExceptionHandlerFailure extends RuntimeException {
        ExceptionHandlerFailure(Throwable cause) {
            super(null, cause, false, false);
        }
    }

    private static PolyglotException translateGuestException(PolyglotContextImpl context, PolyglotLanguageContext languageContext, Throwable e, boolean entered) {
        assert languageContext == null || !languageContext.getAPIAccess().isPolyglotException(e) : "polyglot exceptions must not be thrown to the host: " + e;

        if (languageContext == null) {
            throw new AssertionError(e);
        }

        PolyglotExceptionImpl exceptionImpl;
        PolyglotExceptionImpl suppressedImpl = null;
        PolyglotContextImpl.State localContextState = context.state;
        PolyglotEngineImpl engine = context.engine;
        PolyglotImpl polyglot = engine.impl;
        try {
            if (localContextState.isInvalidOrClosed()) {
                exceptionImpl = new PolyglotExceptionImpl(polyglot, engine, localContextState, context.invalidResourceLimit, context.exitCode, languageContext, e, false, false);
            } else {
                try {
                    exceptionImpl = new PolyglotExceptionImpl(polyglot, engine, localContextState, false, 0, languageContext, e, true, entered);
                } catch (Throwable t) {
                    /*
                     * It is possible that we fail to produce a guest value or interop message
                     * failed. We report the original exception without using interop messages. We
                     * also convert the exception thrown from the PolyglotExceptionImpl constructor
                     * to a new PolyglotException and add it to resulting exception suppressed
                     * exceptions.
                     */
                    exceptionImpl = new PolyglotExceptionImpl(engine, localContextState, false, 0, e);
                    suppressedImpl = new PolyglotExceptionImpl(engine, localContextState, false, 0, t);
                }
            }
        } catch (CancelExecution cancelExecution) {
            /*
             * The interop protocol is used to create a PolyglotExceptionImpl. A polyglot isolate
             * always attempts to enter a context before processing an interop message. If the
             * context has been cancelled, the enter operation throws a CancelExecution exception
             * that is propagated to PolyglotExceptionImpl constructor. In such cases, the
             * CancelExecution exception is wrapped in a PolyglotException and rethrown to the
             * embedder.
             */
            exceptionImpl = new PolyglotExceptionImpl(engine, localContextState, false, 0, cancelExecution);
        }
        Context contextAPI = context.getContextAPIOrNull();
        PolyglotException polyglotException = createPolyglotException(polyglot, exceptionImpl, contextAPI);
        if (suppressedImpl != null) {
            polyglotException.addSuppressed(createPolyglotException(polyglot, suppressedImpl, contextAPI));
        }
        return polyglotException;
    }

    /**
     * Ordinary guest exceptions were already translated while the host-to-guest root had its
     * context entered. An exit safepoint can throw after the root has left the context, even
     * replacing its pending exception. Translate that failure without re-entering the context.
     */
    @TruffleBoundary
    @SuppressWarnings("unchecked")
    static <T extends Throwable> RuntimeException guestToHostExceptionExternal(PolyglotEngineImpl engine, Throwable t) throws T {
        if (engine.getAPIAccess().isPolyglotException(t)) {
            return (RuntimeException) t;
        } else if (t instanceof ExceptionHandlerFailure replacement) {
            throw (T) replacement.getCause();
        }
        return guestToHostException(engine, t);
    }

    static <T extends Throwable> RuntimeException guestToHostException(PolyglotEngineImpl engine, T e) {
        assert !(engine.getAPIAccess().isPolyglotException(e)) : "polyglot exceptions must not be thrown to the host: " + e;
        PolyglotEngineException.rethrow(e);
        PolyglotException polyglotException = createPolyglotException(engine.getImpl(), new PolyglotExceptionImpl(engine, null, false, 0, e), engine.getEngineAPIOrNull());
        invokeCustomExceptionHandler(engine, polyglotException);
        return polyglotException;
    }

    private static RuntimeException invokeCustomExceptionHandler(PolyglotEngineImpl engine, PolyglotException ex) {
        Consumer<PolyglotException> handler = engine.exceptionHandler;
        if (handler != null) {
            handler.accept(ex);
        }
        return ex;
    }

    private static PolyglotException createPolyglotException(PolyglotImpl polyglot, PolyglotExceptionImpl impl, Object anchor) {
        return polyglot.getAPIAccess().newLanguageException(impl.getMessage(), polyglot.exceptionDispatch, impl, anchor);
    }

    /**
     * Performs necessary conversions for exceptions coming from the engine or instrument and thrown
     * to the polyglot embedding API. The conversion must happen exactly once per API call, that is
     * why this coercion should only be used in the catch block at the outermost API call. Should
     * only be used when no engine is accessible.
     */
    @TruffleBoundary
    static <T extends Throwable> RuntimeException guestToHostException(PolyglotImpl polyglot, T e) {
        assert !polyglot.getAPIAccess().isPolyglotException(e) : "polyglot exceptions must not be thrown to the host: " + e;
        PolyglotEngineException.rethrow(e);
        PolyglotExceptionImpl exceptionImpl = new PolyglotExceptionImpl(polyglot, e);
        return createPolyglotException(polyglot, exceptionImpl, null);
    }

    static RuntimeException hostToGuestException(PolyglotEngineImpl engine, Throwable t) {
        return engine.polyglotHostService.hostToGuestException(engine.host, t);
    }

    static IllegalArgumentException sandboxPolicyException(SandboxPolicy sandboxPolicy, String reason, String fix) {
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
        return new IllegalArgumentException(message);
    }

    static boolean isGuestPrimitive(Object receiver) {
        return receiver instanceof Integer || receiver instanceof Double //
                        || receiver instanceof Long || receiver instanceof Float //
                        || receiver instanceof Boolean || receiver instanceof Character //
                        || receiver instanceof Byte || receiver instanceof Short //
                        || receiver instanceof String || receiver instanceof TruffleString;
    }

    /*
     * Lazy class to avoid TruffleString class init eagerly with polyglot impls.
     */
    static class LazyEncodings {

        /**
         * Mapping table to {@link StringEncoding}.value.
         */
        static final Encoding[] TABLE;
        static {
            Encoding[] table = new Encoding[5];
            table[0] = Encoding.UTF_8;
            table[1] = Encoding.UTF_16LE;
            table[2] = Encoding.UTF_16BE;
            table[3] = Encoding.UTF_32LE;
            table[4] = Encoding.UTF_32BE;
            TABLE = table;
        }

    }

    interface VMObject {

        PolyglotEngineImpl getEngine();

        PolyglotImpl getImpl();

        APIAccess getAPIAccess();

    }
}
