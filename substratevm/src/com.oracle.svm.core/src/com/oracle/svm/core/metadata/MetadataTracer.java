/*
 * Copyright (c) 2025, 2025, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package com.oracle.svm.core.metadata;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.graalvm.collections.EconomicMap;
import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.svm.configure.ConfigurationTypeDescriptor;
import com.oracle.svm.configure.JsonFileWriter;
import com.oracle.svm.configure.NamedConfigurationTypeDescriptor;
import com.oracle.svm.configure.ProxyConfigurationTypeDescriptor;
import com.oracle.svm.configure.UnresolvedAccessCondition;
import com.oracle.svm.configure.config.ConfigurationFileCollection;
import com.oracle.svm.configure.config.ConfigurationMemberInfo;
import com.oracle.svm.configure.config.ConfigurationSet;
import com.oracle.svm.configure.config.ConfigurationType;
import com.oracle.svm.core.MissingRegistrationUtils;
import com.oracle.svm.guest.staging.configure.RuntimeDynamicAccessMetadata;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.guest.staging.jdk.RuntimeSupport;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.guest.staging.option.RuntimeOptionKey;
import com.oracle.svm.core.thread.VMOperation;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.option.OptionUtils;
import com.oracle.svm.shared.option.SubstrateOptionsParser;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.DisallowLayered;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.StringUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.options.Option;
import jdk.graal.compiler.options.OptionStability;

/**
 * Implements reachability metadata tracing during native image execution. Enabling
 * {@link Options#MetadataTracingSupport} at build time will generate code to trace selected
 * accesses of reachability metadata, and then the run-time option {@link Options#TraceMetadata}
 * enables tracing.
 */
@SingletonTraits(access = AllAccess.class, layeredCallbacks = NoLayeredCallbacks.class, other = DisallowLayered.class)
public final class MetadataTracer {

    public static class Options {
        @Option(help = "Generate an image that supports reachability metadata access tracing. " +
                        "When tracing is supported, use the -XX:TraceMetadata option to enable tracing at run time.")//
        public static final HostedOptionKey<Boolean> MetadataTracingSupport = new HostedOptionKey<>(false);

        static final String TRACE_METADATA_HELP = """
                        Enables metadata tracing at run time. This option is only supported if -H:+MetadataTracingSupport is set when building the image.
                        The tracer emits only metadata that was preserved with -H:Preserve, or metadata that is missing completely.
                        The value of this option is a comma-separated list of arguments specified as key-value pairs. The following arguments are supported:

                        - path=<trace-output-directory> (required): Specifies the directory to write traced metadata to.
                        - merge=<boolean> (optional): Specifies whether to merge or overwrite metadata with existing files at the output path (default: true).
                        - debug-log=<path> (optional): Specifies a path to write debug output to. This option is meant for debugging; the option name and its
                          output format may change at any time.

                        Example usage:
                            -XX:TraceMetadata=path=trace_output_directory
                            -XX:TraceMetadata=path=trace_output_directory,merge=false
                        """;

        @Option(help = TRACE_METADATA_HELP, stability = OptionStability.EXPERIMENTAL)//
        public static final RuntimeOptionKey<String> TraceMetadata = new RuntimeOptionKey<>(null);

        @Option(help = """
                        Specifies a comma-separated list of package prefixes used to condition traced metadata.
                        If specified, traced metadata is conditional on the first class on the call stack whose name starts with one of the package prefixes.
                        Trace events without a matching stack class are ignored. This option only has an effect when -XX:TraceMetadata is set.
                        """, stability = OptionStability.EXPERIMENTAL)//
        public static final RuntimeOptionKey<String> TraceMetadataConditionPackages = new RuntimeOptionKey<>(null);
    }

    private TraceOptions options;
    private List<String> conditionPackagePrefixes;
    private StackWalker conditionStackWalker;
    private JsonFileWriter debugWriter;
    private final ThreadLocal<String> disableTracingReason = new ThreadLocal<>();

    /**
     * The configuration set to trace with. Do not read this field directly when tracing; instead
     * use {@link #getConfigurationSetForTracing()} to acquire it.
     */
    private volatile ConfigurationSet config;

    /**
     * Returns the singleton object, which is only available if tracing is enabled at build time.
     * <p>
     * We use {@code @AlwaysInline} and not {@code @Fold} because the latter eagerly evaluates the
     * method, which fails when the singleton is unavailable.
     */
    @AlwaysInline("avoid null check on singleton")
    public static MetadataTracer singleton() {
        return ImageSingletons.lookup(MetadataTracer.class);
    }

    private void initialize(TraceOptions parsedOptions) {
        this.options = parsedOptions;
        this.conditionPackagePrefixes = initializeConditionPackagePrefixes();
        this.conditionStackWalker = conditionPackagePrefixes.isEmpty() ? null : StackWalker.getInstance();
        this.debugWriter = initializeDebugWriter(parsedOptions);
        this.config = initializeConfigurationSet(parsedOptions);
    }

    private void shutdown() {
        ConfigurationSet finalConfig = this.config;
        this.config = null; // clear config so that shutdown actions are not traced.

        if (finalConfig != null) {
            try {
                finalConfig.writeConfiguration(configFile -> this.options.path().resolve(configFile.getFileName()));
            } catch (IOException ex) {
                Log log = Log.log();
                log.string("Failed to write out reachability metadata to directory ").string(this.options.path().toString());
                log.string(":").string(ex.getMessage());
                log.newline();
            }
        }

        if (debugWriter != null) {
            debugWriter.close();
            debugWriter = null;
        }
    }

    /**
     * Returns whether tracing is enabled. Tracing code should be guarded by this condition.
     * <p>
     * This condition is force-inlined so that when tracing support is not included at build time
     * the condition folds to false and the tracing code itself will fold away.
     */
    @AlwaysInline("tracing should fold away when disabled")
    public static boolean enabled() {
        return Options.MetadataTracingSupport.getValue() && singleton().enabledAtRunTime();
    }

    /**
     * Returns whether an access to the provided metadata should be traced. The tracer emits
     * metadata only for image contents brought in by {@code -H:Preserve}, or for accesses with no
     * matching metadata at all.
     */
    public static boolean shouldTraceMetadata(RuntimeDynamicAccessMetadata dynamicAccessMetadata) {
        return dynamicAccessMetadata == null || dynamicAccessMetadata.isPreserved();
    }

    public static boolean shouldTraceMetadata(boolean metadataMissing, boolean metadataPreserved) {
        return metadataMissing || metadataPreserved;
    }

    /**
     * Returns whether tracing is enabled at run time (using {@code -XX:TraceMetadata}).
     */
    private boolean enabledAtRunTime() {
        VMError.guarantee(Options.MetadataTracingSupport.getValue());
        return options != null;
    }

    /**
     * Returns the configuration set to trace with. Returns {@code null} if tracing should not be
     * performed for some reason.
     */
    private ConfigurationSet getConfigurationSetForTracing() {
        if (disableTracingReason.get() != null || VMOperation.isInProgress()) {
            // Do not trace when tracing is disabled or during VM operations.
            return null;
        }
        return config;
    }

    /**
     * Marks the type with the given name as reachable from reflection.
     */
    public void traceReflectionType(String typeName) {
        traceReflectionTypeImpl(new NamedConfigurationTypeDescriptor(typeName));
    }

    /**
     * Marks the given type as reachable from reflection.
     */
    public void traceReflectionType(Class<?> clazz) {
        traceReflectionTypeImpl(ConfigurationTypeDescriptor.fromClass(clazz));
    }

    public void traceReflectionArrayType(Class<?> componentClazz) {
        traceReflectionArrayType(componentClazz, 1);
    }

    public void traceReflectionArrayType(Class<?> componentClazz, int dimensions) {
        ConfigurationTypeDescriptor typeDescriptor = ConfigurationTypeDescriptor.fromClass(componentClazz);
        if (typeDescriptor instanceof NamedConfigurationTypeDescriptor(String name)) {
            traceReflectionType(name + "[]".repeat(dimensions));
        } else {
            debug("array type not registered for reflection (component type is not a named type)", typeDescriptor);
        }
    }

    /**
     * Marks the given field as accessible from reflection.
     */
    public void traceFieldAccess(Class<?> declaringClass, String fieldName, ConfigurationMemberInfo.ConfigurationMemberDeclaration declaration) {
        ConfigurationTypeDescriptor typeDescriptor = ConfigurationTypeDescriptor.fromClass(declaringClass);
        ConfigurationType type = traceReflectionTypeImpl(typeDescriptor);
        if (type != null) {
            debugField(typeDescriptor, fieldName);
            type.addField(fieldName, declaration, false);
        }
    }

    /**
     * Marks the given method as accessible from reflection.
     */
    public void traceMethodAccess(Class<?> declaringClass, String methodName, String internalSignature, ConfigurationMemberInfo.ConfigurationMemberDeclaration declaration) {
        ConfigurationTypeDescriptor typeDescriptor = ConfigurationTypeDescriptor.fromClass(declaringClass);
        ConfigurationType type = traceReflectionTypeImpl(typeDescriptor);
        if (type != null) {
            debugMethod(typeDescriptor, methodName, internalSignature);
            type.addMethod(methodName, internalSignature, declaration, ConfigurationMemberInfo.ConfigurationMemberAccessibility.ACCESSED);
        }
    }

    /**
     * Marks the given type as unsafely allocated.
     */
    public void traceUnsafeAllocatedType(Class<?> clazz) {
        ConfigurationTypeDescriptor typeDescriptor = ConfigurationTypeDescriptor.fromClass(clazz);
        ConfigurationType type = traceReflectionTypeImpl(typeDescriptor);
        if (type != null) {
            debug("type marked as unsafely allocated", clazz.getTypeName());
            type.setUnsafeAllocated();
        }
    }

    /**
     * Marks the given proxy type as reachable from reflection.
     */
    public void traceProxyType(Class<?>[] interfaces) {
        String[] interfaceNames = new String[interfaces.length];
        for (int i = 0; i < interfaces.length; i++) {
            interfaceNames[i] = interfaces[i].getTypeName();
        }
        ProxyConfigurationTypeDescriptor descriptor = new ProxyConfigurationTypeDescriptor(Arrays.asList(interfaceNames));
        traceReflectionTypeImpl(descriptor);
    }

    private ConfigurationType traceReflectionTypeImpl(ConfigurationTypeDescriptor typeDescriptor) {
        assert enabledAtRunTime();
        if (isInternal(typeDescriptor)) {
            debug("type not registered for reflection (uses an internal interface)", typeDescriptor);
            return null;
        }
        ConfigurationSet configurationSet = getConfigurationSetForTracing();
        if (configurationSet != null) {
            UnresolvedAccessCondition condition = traceCondition();
            if (condition != null) {
                debugReflectionType(condition, typeDescriptor, configurationSet);
                return configurationSet.getReflectionConfiguration().getOrCreateType(condition, typeDescriptor);
            }
        }
        return null;
    }

    private static boolean isInternal(ConfigurationTypeDescriptor typeDescriptor) {
        if (typeDescriptor instanceof NamedConfigurationTypeDescriptor(String name)) {
            return isInternal(name);
        } else if (typeDescriptor instanceof ProxyConfigurationTypeDescriptor proxyType) {
            for (String interfaceName : proxyType.interfaceNames()) {
                if (isInternal(interfaceName)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isInternal(String typeName) {
        // The guest package prefix also covers com.oracle.svm.guest.staging.
        return typeName.startsWith("com.oracle.svm.core") || typeName.startsWith("com.oracle.svm.guest.") || typeName.startsWith("com.oracle.svm.shared.");
    }

    /**
     * Marks the type with the given name as reachable from JNI.
     */
    public void traceJNIType(String typeName) {
        traceJNITypeImpl(new NamedConfigurationTypeDescriptor(typeName));
    }

    /**
     * Marks the given type as reachable from JNI.
     */
    public void traceJNIType(Class<?> clazz) {
        traceJNITypeImpl(ConfigurationTypeDescriptor.fromClass(clazz));
    }

    /**
     * Marks the given field and its declaring type as accessible from JNI.
     */
    public void traceJNIFieldAccess(Class<?> declaringClass, String fieldName) {
        traceJNIType(declaringClass);
        traceFieldAccess(declaringClass, fieldName, ConfigurationMemberInfo.ConfigurationMemberDeclaration.DECLARED);
    }

    /**
     * Marks the given method and its declaring type as accessible from JNI.
     */
    public void traceJNIMethodAccess(Class<?> declaringClass, String methodName, String signature) {
        traceJNIType(declaringClass);
        traceMethodAccess(declaringClass, methodName, signature, ConfigurationMemberInfo.ConfigurationMemberDeclaration.DECLARED);
    }

    private void traceJNITypeImpl(ConfigurationTypeDescriptor typeDescriptor) {
        assert enabledAtRunTime();
        ConfigurationType type = traceReflectionTypeImpl(typeDescriptor);
        if (type != null && !type.isJniAccessible()) {
            debug("type registered for jni", typeDescriptor);
            type.setJniAccessible();
        }
    }

    /**
     * Marks the given resource within the given (optional) module as reachable. Use this method to
     * trace resource lookups covered by image metadata (including negative queries).
     */
    public void traceResource(String resourceName, String moduleName) {
        assert enabledAtRunTime();
        ConfigurationSet configurationSet = getConfigurationSetForTracing();
        if (configurationSet != null) {
            UnresolvedAccessCondition condition = traceCondition();
            if (condition != null) {
                debugResourceGlob(resourceName, moduleName);
                configurationSet.getResourceConfiguration().addGlobPattern(condition, resourceName, moduleName);
            }
        }
    }

    /**
     * Marks the given resource bundle within the given locale as reachable.
     */
    public void traceResourceBundle(String baseName) {
        assert enabledAtRunTime();
        ConfigurationSet configurationSet = getConfigurationSetForTracing();
        if (configurationSet != null) {
            UnresolvedAccessCondition condition = traceCondition();
            if (condition != null) {
                debug("resource bundle registered", baseName);
                configurationSet.getResourceConfiguration().addBundle(condition, baseName, List.of());
            }
        }
    }

    /**
     * Marks the given type as serializable.
     */
    public void traceSerializationType(Class<?> clazz) {
        assert enabledAtRunTime();
        ConfigurationTypeDescriptor typeDescriptor = ConfigurationTypeDescriptor.fromClass(clazz);
        ConfigurationType result = traceReflectionTypeImpl(typeDescriptor);
        if (result != null && !result.isSerializable()) {
            debug("type registered for serialization", typeDescriptor);
            result.setSerializable();
        }
    }

    /**
     * Main entrypoint for debug logging. Emits a JSON object to the debug log with the given
     * message and element.
     */
    private void debug(String message, Object element) {
        if (debugWriter == null) {
            return;
        }
        assert enabledAtRunTime();
        try (var _ = new DisableTracingImpl("debug logging")) {
            EconomicMap<String, Object> entry = EconomicMap.create();
            entry.put("message", message);
            entry.put("element", element);
            entry.put("stacktrace", debugStackTrace());
            debugWriter.printObject(entry);
        }
    }

    private static StackTraceElement[] debugStackTrace() {
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        // Trim the prefix containing "getStackTrace" and the various "debug" methods.
        int i = 0;
        while (i < trace.length && (trace[i].getMethodName().contains("getStackTrace") || trace[i].getMethodName().startsWith("debug"))) {
            i++;
        }
        return Arrays.copyOfRange(trace, i, trace.length);
    }

    /**
     * Debug helper for resource globs. Avoids glob name computations if debug logging is disabled.
     */
    private void debugResourceGlob(String resourceName, String moduleName) {
        if (debugWriter == null) {
            return;
        }
        String element = (moduleName == null) ? resourceName : String.format("%s:%s", moduleName, resourceName);
        debug("resource glob registered", element);
    }

    /**
     * Debug helper for reflective type accesses. Avoids "type is already registered" check if debug
     * logging is disabled.
     */
    private void debugReflectionType(UnresolvedAccessCondition condition, ConfigurationTypeDescriptor typeDescriptor, ConfigurationSet configurationSet) {
        if (debugWriter == null) {
            return;
        }
        if (configurationSet.getReflectionConfiguration().get(condition, typeDescriptor) == null) {
            debug("type registered for reflection", typeDescriptor);
        }
    }

    private UnresolvedAccessCondition traceCondition() {
        if (conditionPackagePrefixes.isEmpty()) {
            return UnresolvedAccessCondition.unconditional();
        }
        try (var _ = new DisableTracingImpl("condition stack trace")) {
            /*
             * Stack walking can perform internal dynamic accesses. They are implementation details
             * and must neither be traced nor reported as missing metadata.
             */
            return MissingRegistrationUtils.runIgnoringMissingRegistrations(() -> conditionStackWalker.walk(stackFrames -> stackFrames
                            .map(StackWalker.StackFrame::getClassName)
                            .filter(this::matchesConditionPackagePrefix)
                            .findFirst()
                            .map(className -> UnresolvedAccessCondition.create(NamedConfigurationTypeDescriptor.fromTypeName(className))))
                            .orElse(null));
        }
    }

    private boolean matchesConditionPackagePrefix(String className) {
        for (String conditionPackagePrefix : conditionPackagePrefixes) {
            if (className.startsWith(conditionPackagePrefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Debug helper for fields. Avoids field name computations if debug logging is disabled.
     */
    private void debugField(ConfigurationTypeDescriptor typeDescriptor, String fieldName) {
        if (debugWriter == null) {
            return;
        }
        debug("field registered for reflection", typeDescriptor + "." + fieldName);
    }

    /**
     * Debug helper for methods. Avoids method name computations if debug logging is disabled.
     */
    private void debugMethod(ConfigurationTypeDescriptor typeDescriptor, String methodName, String internalSignature) {
        if (debugWriter == null) {
            return;
        }
        debug("method registered for reflection", typeDescriptor + "." + methodName + internalSignature);
    }

    /**
     * Disables tracing on the current thread from instantiation until {@link DisableTracing#close}.
     * Should be used in a try-with-resources block.
     */
    public static DisableTracing disableTracing(String reason) {
        if (Options.MetadataTracingSupport.getValue() && singleton().enabledAtRunTime()) {
            return singleton().new DisableTracingImpl(reason);
        } else {
            // Fallback implementation when tracing is not enabled at build time.
            return DisableTracingNoOp.INSTANCE;
        }
    }

    private static void initializeSingleton(String recordMetadataValue) {
        assert Options.MetadataTracingSupport.getValue();
        MetadataTracer.singleton().initialize(TraceOptions.parse(recordMetadataValue));
    }

    private static JsonFileWriter initializeDebugWriter(TraceOptions options) {
        if (options.debugLog() == null) {
            return null;
        }
        try {
            Path parentDir = options.debugLog().getParent();
            if (parentDir == null) {
                throw new IllegalArgumentException("Invalid debug-log path '" + options.debugLog() + "'.");
            }
            Files.createDirectories(parentDir);
            return new JsonFileWriter(options.debugLog());
        } catch (IOException ex) {
            throw new IllegalArgumentException("Exception occurred preparing the debug log file (" + options.debugLog() + ")", ex);
        }
    }

    private static List<String> initializeConditionPackagePrefixes() {
        if (!Options.TraceMetadataConditionPackages.hasBeenSet()) {
            return List.of();
        }
        return TraceConditionPackagePrefixes.parse(Options.TraceMetadataConditionPackages.getValue());
    }

    private static ConfigurationSet initializeConfigurationSet(TraceOptions options) {
        try {
            Files.createDirectories(options.path());
        } catch (IOException ex) {
            throw new IllegalArgumentException("Exception occurred creating the output directory for tracing (" + options.path() + ")", ex);
        }

        if (options.merge() && Files.exists(options.path())) {
            ConfigurationFileCollection mergeConfigs = new ConfigurationFileCollection();
            mergeConfigs.addDirectory(options.path());
            try {
                return mergeConfigs.loadConfigurationSet(ioexception -> ioexception, null, null);
            } catch (Exception ex) {
                // suppress and fall back on empty configuration set.
                Log.log().string("An exception occurred when loading merge metadata from path " + options.path() + ". ")
                                .string("Any existing metadata may be overwritten.").newline()
                                .string("Exception: ").exception(ex).newline();
            }
        }
        return new ConfigurationSet();
    }

    private static void shutdownSingleton() {
        assert Options.MetadataTracingSupport.getValue();
        MetadataTracer.singleton().shutdown();
    }

    static RuntimeSupport.Hook initializeMetadataTracingHook() {
        return isFirstIsolate -> {
            if (!isFirstIsolate) {
                return;
            }
            VMError.guarantee(Options.MetadataTracingSupport.getValue());
            if (Options.TraceMetadata.hasBeenSet()) {
                initializeSingleton(Options.TraceMetadata.getValue());
            }
        };
    }

    static RuntimeSupport.Hook shutDownMetadataTracingHook() {
        return isFirstIsolate -> {
            if (!isFirstIsolate) {
                return;
            }
            VMError.guarantee(Options.MetadataTracingSupport.getValue());
            if (Options.TraceMetadata.hasBeenSet()) {
                shutdownSingleton();
            }
        };
    }

    static RuntimeSupport.Hook checkImproperOptionUsageHook() {
        // Compute argument at build time (hosted option should not be reached in image code)
        String hostedOptionCommandArgument = SubstrateOptionsParser.commandArgument(Options.MetadataTracingSupport, "+");

        return isFirstIsolate -> {
            if (!isFirstIsolate) {
                return;
            }
            VMError.guarantee(!Options.MetadataTracingSupport.getValue());
            if (Options.TraceMetadata.hasBeenSet() || Options.TraceMetadataConditionPackages.hasBeenSet()) {
                throw new IllegalArgumentException(
                                "The options " + Options.TraceMetadata.getName() + " and " + Options.TraceMetadataConditionPackages.getName() +
                                                " can only be used if metadata tracing is enabled at build time (using " +
                                                hostedOptionCommandArgument + ").");
            }
        };
    }

    /**
     * Disables tracing on the current thread from instantiation until {@link #close}.
     */
    public sealed interface DisableTracing extends AutoCloseable {
        @Override
        void close();
    }

    private final class DisableTracingImpl implements DisableTracing {
        final String oldReason;

        private DisableTracingImpl(String reason) {
            this.oldReason = disableTracingReason.get();
            disableTracingReason.set(reason);
        }

        @Override
        public void close() {
            disableTracingReason.set(oldReason);
        }
    }

    private static final class DisableTracingNoOp implements DisableTracing {
        private static final DisableTracingNoOp INSTANCE = new DisableTracingNoOp();

        @Override
        public void close() {
            // do nothing
        }
    }
}

record TraceOptions(Path path, boolean merge, Path debugLog) {

    private static final int ARGUMENT_PARTS = 2;

    static TraceOptions parse(String traceMetadataValue) {
        if (traceMetadataValue.isEmpty()) {
            throw printHelp("Option " + MetadataTracer.Options.TraceMetadata.getName() + " cannot be empty.");
        } else if (traceMetadataValue.equals("help")) {
            throw printHelp("Option " + MetadataTracer.Options.TraceMetadata.getName() + " value is 'help'. Printing a description and aborting.");
        }

        Map<String, String> parsedArguments = new HashMap<>();
        Set<String> allArguments = new LinkedHashSet<>(List.of("path", "merge", "debug-log"));
        for (String argument : traceMetadataValue.split(",")) {
            String[] parts = StringUtil.split(argument, "=", ARGUMENT_PARTS);
            if (parts.length != ARGUMENT_PARTS) {
                throw badArgumentError(argument, "Argument should be a key-value pair separated by '='");
            } else if (!allArguments.contains(parts[0])) {
                throw badArgumentError(argument, "Argument key should be one of " + allArguments);
            } else if (parsedArguments.containsKey(parts[0])) {
                throw badArgumentError(argument, "Argument '" + parts[0] + "' was already specified with value '" + parsedArguments.get(parts[0]) + "'");
            } else if (parts[1].isEmpty()) {
                throw badArgumentError(argument, "Value cannot be empty");
            }
            parsedArguments.put(parts[0], parts[1]);
        }

        Path path = requiredArgument(parsedArguments, "path", PATH_PARSER);
        boolean merge = optionalArgument(parsedArguments, "merge", true, BOOLEAN_PARSER);
        Path debugLog = optionalArgument(parsedArguments, "debug-log", null, PATH_PARSER);
        return new TraceOptions(path, merge, debugLog);
    }

    private static IllegalArgumentException printHelp(String errorMessage) {
        throw new IllegalArgumentException("""
                        %s

                        %s description:

                        %s
                        """.formatted(errorMessage, MetadataTracer.Options.TraceMetadata.getName(), MetadataTracer.Options.TRACE_METADATA_HELP));
    }

    private static IllegalArgumentException parseError(String message) {
        return new IllegalArgumentException(message + ". For more information (including usage examples), pass 'help' as an argument to " + MetadataTracer.Options.TraceMetadata.getName() + ".");
    }

    private static IllegalArgumentException badArgumentError(String argument, String message) {
        throw parseError("Bad argument provided for " + MetadataTracer.Options.TraceMetadata.getName() + ": '" + argument + "'. " + message);
    }

    private static IllegalArgumentException badArgumentValueError(String argumentKey, String argumentValue, String message) {
        throw badArgumentError(argumentKey + "=" + argumentValue, message);
    }

    private interface ArgumentParser<T> {
        T parse(String argumentKey, String argumentValue);
    }

    private static final ArgumentParser<Path> PATH_PARSER = ((_, argumentValue) -> Paths.get(argumentValue).toAbsolutePath());
    private static final ArgumentParser<Boolean> BOOLEAN_PARSER = ((argumentKey, argumentValue) -> switch (argumentValue) {
        case "true" -> true;
        case "false" -> false;
        default -> throw badArgumentValueError(argumentKey, argumentValue, "Value must be a literal 'true' or 'false'");
    });

    private static <T> T requiredArgument(Map<String, String> arguments, String key, ArgumentParser<T> parser) {
        if (arguments.containsKey(key)) {
            return parser.parse(key, arguments.get(key));
        }
        throw parseError(MetadataTracer.Options.TraceMetadata.getName() + " missing required argument '" + key + "'");
    }

    private static <T> T optionalArgument(Map<String, String> options, String key, T defaultValue, ArgumentParser<T> parser) {
        if (options.containsKey(key)) {
            return parser.parse(key, options.get(key));
        }
        return defaultValue;
    }
}

final class TraceConditionPackagePrefixes {
    private static final String SEPARATOR = ",";

    private TraceConditionPackagePrefixes() {
    }

    static List<String> parse(String optionValue) {
        if (optionValue == null || optionValue.isEmpty()) {
            throw new IllegalArgumentException("Option " + MetadataTracer.Options.TraceMetadataConditionPackages.getName() + " cannot be empty.");
        }
        List<String> packages = Arrays.asList(StringUtil.split(optionValue, SEPARATOR));
        if (packages.stream().anyMatch(packageName -> packageName.isEmpty() || !OptionUtils.isValidPackageOrClassName(packageName))) {
            throw new IllegalArgumentException("Option " + MetadataTracer.Options.TraceMetadataConditionPackages.getName() +
                            " must contain package prefixes separated by '" + SEPARATOR + "'.");
        }
        return packages.stream().map(packageName -> packageName + ".").toList();
    }
}

@AutomaticallyRegisteredFeature
class MetadataTracerFeature implements InternalFeature {
    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return ImageLayerBuildingSupport.firstImageBuild();
    }

    @Override
    public void duringSetup(DuringSetupAccess access) {
        /* GR-72843: Unconditionally include the hooks within the initial layer. */
        if (MetadataTracer.Options.MetadataTracingSupport.getValue()) {
            ImageSingletons.add(MetadataTracer.class, new MetadataTracer());
            RuntimeSupport.getRuntimeSupport().addInitializationHook(MetadataTracer.initializeMetadataTracingHook());
            RuntimeSupport.getRuntimeSupport().addTearDownHook(MetadataTracer.shutDownMetadataTracingHook());
        } else {
            RuntimeSupport.getRuntimeSupport().addInitializationHook(MetadataTracer.checkImproperOptionUsageHook());
        }
    }
}
