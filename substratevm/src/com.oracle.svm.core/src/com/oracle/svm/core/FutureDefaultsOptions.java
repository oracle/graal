/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.graalvm.collections.EconomicMap;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.core.hub.registry.ClassRegistries;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.shared.option.APIOption;
import com.oracle.svm.shared.option.AccumulatingLocatableMultiOptionValue;
import com.oracle.svm.shared.option.FutureDefaultsOptionsSupport;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.option.LocatableMultiOptionValue;
import com.oracle.svm.shared.option.SubstrateOptionsParser;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.LogUtils;
import com.oracle.svm.shared.util.StringUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;

import jdk.graal.compiler.options.Option;
import jdk.graal.compiler.options.OptionKey;
import jdk.graal.compiler.options.OptionType;
import jdk.graal.compiler.options.OptionValues;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Enables the --future-defaults=value flag that is used for evolution of Native Image semantics.
 * Each enabled future default also sets a build-time, and run-time property named
 * <code>'{@value #SYSTEM_PROPERTY_PREFIX}{@literal <property-name>}'</code> to <code>true</code>.
 * That property can be used by the community to adjust their code to work both with the previous
 * and with the new behavior of Native Image.
 * </p>
 * Note 1: What makes it into the future-defaults must not be an experimental feature that can be
 * rolled back. The changes must be aligning native image with the Java spec and must be thoroughly
 * reviewed.
 * </p>
 * Note 2: future defaults can depend on each other. For example, if some functionality depends on
 * <code>run-time-security-providers</code> it can enable it similarly to <code>all</code> that
 * enables all future defaults.
 * </p>
 * Note 3: future defaults can not be simply removed as user code can depend on the system property
 * values that are set by the option. When removing a future-default option, one has to leave the
 * system property both a build time and at run time set to <code>true</code>.
 */
public class FutureDefaultsOptions {
    private static final String OPTION_NAME = "future-defaults";

    private static final String ALL_NAME = "all";
    private static final String RUN_TIME_INITIALIZE_JDK = "run-time-initialize-jdk";
    private static final String NONE_NAME = "none";
    /**
     * Macro commands: They enable or disable other defaults, but they are not future defaults
     * themselves.
     */
    private static final List<String> ALL_COMMANDS = List.of(ALL_NAME, NONE_NAME, RUN_TIME_INITIALIZE_JDK);

    private static final String RUN_TIME_INITIALIZE_SECURITY_PROVIDERS = "run-time-initialize-security-providers";
    private static final String RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS = "run-time-initialize-file-system-providers";
    private static final String RUN_TIME_INITIALIZE_RESOURCE_BUNDLES = "run-time-initialize-resource-bundles";
    private static final String RUN_TIME_INITIALIZE_XML = "run-time-initialize-xml";
    private static final String CLASS_FOR_NAME_RESPECTS_CLASS_LOADER = "class-for-name-respects-class-loader";
    private static final String EXACT_REFLECTION = "exact-reflection";
    public static final String EXPLICIT_FEATURE_SINGLETON_REGISTRATION = "explicit-feature-singleton-registration";
    public static final String PREDICTABLE_BUILD_TIME_INITIALIZATION = "predictable-build-time-initialization";
    private static final List<String> ALL_FUTURE_DEFAULTS = List.of(CLASS_FOR_NAME_RESPECTS_CLASS_LOADER, EXACT_REFLECTION, RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS,
                    RUN_TIME_INITIALIZE_SECURITY_PROVIDERS, RUN_TIME_INITIALIZE_RESOURCE_BUNDLES, RUN_TIME_INITIALIZE_XML, EXPLICIT_FEATURE_SINGLETON_REGISTRATION,
                    PREDICTABLE_BUILD_TIME_INITIALIZATION);

    private static final String COMPLETE_REFLECTION_TYPES = "complete-reflection-types";
    private static final List<String> RETIRED_FUTURE_DEFAULTS = List.of(COMPLETE_REFLECTION_TYPES);

    public static final String RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON = "Initialize JDK classes at run time (--" + OPTION_NAME + " includes " + CLASS_FOR_NAME_RESPECTS_CLASS_LOADER +
                    ")";
    public static final String RUN_TIME_INITIALIZE_SECURITY_PROVIDERS_REASON = "Initialize JDK classes at run time (--" + OPTION_NAME + " includes " + RUN_TIME_INITIALIZE_SECURITY_PROVIDERS + ")";
    public static final String RUN_TIME_INITIALIZE_RESOURCE_BUNDLES_REASON = "Initialize JDK classes at run time (--" + OPTION_NAME + " includes " + RUN_TIME_INITIALIZE_RESOURCE_BUNDLES + ")";
    private static final String DEFAULT_NAME = "<default-value>";
    public static final String SYSTEM_PROPERTY_PREFIX = ImageInfo.PROPERTY_NATIVE_IMAGE_PREFIX + OPTION_NAME + ".";

    private static String futureDefaultsAllValues() {
        return StringUtil.joinSingleQuoted(getAllValues());
    }

    private static LinkedHashSet<String> getAllValues() {
        LinkedHashSet<String> result = new LinkedHashSet<>(ALL_FUTURE_DEFAULTS.size() + ALL_COMMANDS.size());
        result.addAll(ALL_COMMANDS);
        result.addAll(ALL_FUTURE_DEFAULTS);
        return result;
    }

    @APIOption(name = OPTION_NAME, defaultValue = DEFAULT_NAME) //
    @Option(help = "file:doc-files/FutureDefaultsHelp.txt", type = OptionType.User) //
    public static final HostedOptionKey<AccumulatingLocatableMultiOptionValue.Strings> FutureDefaults = new HostedOptionKey<>(
                    AccumulatingLocatableMultiOptionValue.Strings.buildWithCommaDelimiter()) {
        @Override
        protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, AccumulatingLocatableMultiOptionValue.Strings oldValue, AccumulatingLocatableMultiOptionValue.Strings newValue) {
            super.onValueUpdate(values, oldValue, newValue);
            if (computeFutureDefaults(newValue.getValuesWithOrigins()).contains(CLASS_FOR_NAME_RESPECTS_CLASS_LOADER)) {
                ClassRegistries.Options.ClassForNameRespectsClassLoader.update(values, true);
            }
        }
    };

    private static String getOptionHelpText() {
        Objects.requireNonNull(FutureDefaultsOptions.FutureDefaults.getDescriptor(), "This must be called after the options are processed.");
        return FutureDefaultsOptions.FutureDefaults.getDescriptor().getHelp().stream()
                        .collect(Collectors.joining(System.lineSeparator()));
    }

    private static void verifyOptionDescription() {
        var optionHelpText = getOptionHelpText();
        VMError.guarantee(getAllValues().stream().allMatch(futureDefaultsAllValues()::contains), "A value is missing in the user-facing help text");
        for (String optionValue : getAllValues()) {
            if (!optionHelpText.contains(optionValue + "' -")) {
                throw VMError.shouldNotReachHere("Must mention all options in the list of options. Missing option: " + optionValue);
            }
        }
        if (!optionHelpText.contains(futureDefaultsAllValues())) {
            throw VMError.shouldNotReachHere("Must mention all options in a comma-separated in the exact order: " + futureDefaultsAllValues());
        }

        /* Ensure retired future-defaults are not mentioned in user-facing help text */
        for (String retired : RETIRED_FUTURE_DEFAULTS) {
            if (optionHelpText.contains("'" + retired + "'")) {
                throw VMError.shouldNotReachHere("Must not mention retired options in the help text. Retired option: " + retired);
            }
        }
    }

    private static Set<String> futureDefaults;

    @Platforms(Platform.HOSTED_ONLY.class)
    public static void parseAndVerifyOptions() {
        verifyOptionDescription();
        var valuesWithOrigin = FutureDefaults.getValue().getValuesWithOrigins();
        futureDefaults = computeFutureDefaults(valuesWithOrigin);
        /* Set build-time properties for user features */
        for (String futureDefault : getFutureDefaults()) {
            setSystemProperty(futureDefault);
        }

        for (String retiredFutureDefault : RETIRED_FUTURE_DEFAULTS) {
            setSystemProperty(retiredFutureDefault);
        }
        FutureDefaultsOptionsSupportImpl.init();
    }

    private static LinkedHashSet<String> computeFutureDefaults(Stream<LocatableMultiOptionValue.ValueWithOrigin<String>> valuesWithOrigin) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        valuesWithOrigin.forEach(valueWithOrigin -> {
            String value = valueWithOrigin.value();
            if (DEFAULT_NAME.equals(value)) {
                throw UserError.abort("The '%s' from %s is forbidden. It can only contain: %s.%n%nUsage:%n%n%s",
                                SubstrateOptionsParser.commandArgument(FutureDefaults, DEFAULT_NAME),
                                valueWithOrigin.origin(),
                                futureDefaultsAllValues(),
                                getOptionHelpText());
            }

            if (RETIRED_FUTURE_DEFAULTS.contains(value)) {
                LogUtils.warning("The '%s' option from %s contains the value '%s' which is enabled by default in this GraalVM release (%s) and can be removed.",
                                SubstrateOptionsParser.commandArgument(FutureDefaults, value),
                                valueWithOrigin.origin(),
                                value,
                                VM.getVersion());
                return;
            }

            if (!getAllValues().contains(value)) {
                throw UserError.abort("The '%s' option from %s contains invalid value '%s'. It can only contain: %s.%n%nUsage:%n%n%s",
                                SubstrateOptionsParser.commandArgument(FutureDefaults, value),
                                valueWithOrigin.origin(),
                                value,
                                futureDefaultsAllValues(),
                                getOptionHelpText());
            }

            if (value.equals(NONE_NAME)) {
                if (!valueWithOrigin.origin().commandLineLike()) {
                    throw UserError.abort("The '%s' option can only be used from the command line. Detected usage from %s.",
                                    SubstrateOptionsParser.commandArgument(FutureDefaults, NONE_NAME),
                                    valueWithOrigin.origin());
                }
                result.clear();
            }

            if (value.equals(ALL_NAME)) {
                result.addAll(ALL_FUTURE_DEFAULTS);
            } else if (value.equals(RUN_TIME_INITIALIZE_JDK)) {
                result.addAll(List.of(RUN_TIME_INITIALIZE_SECURITY_PROVIDERS, RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS, RUN_TIME_INITIALIZE_RESOURCE_BUNDLES, RUN_TIME_INITIALIZE_XML));
            } else if (value.equals(PREDICTABLE_BUILD_TIME_INITIALIZATION)) {
                result.addAll(List.of(PREDICTABLE_BUILD_TIME_INITIALIZATION, RUN_TIME_INITIALIZE_XML));
            } else {
                result.add(value);
            }
        });
        return result;
    }

    private static void setSystemProperty(String futureDefault) {
        System.setProperty(FutureDefaultsOptions.SYSTEM_PROPERTY_PREFIX + futureDefault, Boolean.toString(true));
    }

    public static Set<String> getFutureDefaults() {
        return Collections.unmodifiableSet(Objects.requireNonNull(futureDefaults, "must be initialized before usage"));
    }

    public static List<String> getRetiredFutureDefaults() {
        return RETIRED_FUTURE_DEFAULTS;
    }

    /**
     * @see FutureDefaultsOptions#FutureDefaults
     */
    public static boolean allFutureDefaults() {
        return getFutureDefaults().containsAll(ALL_FUTURE_DEFAULTS);
    }

    /**
     * @see FutureDefaultsOptions#FutureDefaults
     */
    public static boolean securityProvidersInitializedAtRunTime() {
        return getFutureDefaults().contains(RUN_TIME_INITIALIZE_SECURITY_PROVIDERS);
    }

    /**
     * @see FutureDefaultsOptions#FutureDefaults
     */
    public static boolean fileSystemProvidersInitializedAtRunTime() {
        return getFutureDefaults().contains(RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS);
    }

    /**
     * @see FutureDefaultsOptions#FutureDefaults
     */
    public static boolean resourceBundlesInitializedAtRunTime() {
        return getFutureDefaults().contains(RUN_TIME_INITIALIZE_RESOURCE_BUNDLES);
    }

    /**
     * @see FutureDefaultsOptions#FutureDefaults
     */
    public static boolean xmlInitializedAtRunTime() {
        return getFutureDefaults().contains(RUN_TIME_INITIALIZE_XML);
    }

    /**
     * @see FutureDefaultsOptions#FutureDefaults
     */
    public static boolean exactReflection() {
        return getFutureDefaults().contains(EXACT_REFLECTION);
    }

    /**
     * @see FutureDefaultsOptions#FutureDefaults
     */
    public static boolean explicitFeatureSingletonRegistration() {
        return getFutureDefaults().contains(EXPLICIT_FEATURE_SINGLETON_REGISTRATION);
    }

    public static boolean predictableBuildTimeInitialization() {
        return getFutureDefaults().contains(PREDICTABLE_BUILD_TIME_INITIALIZATION);
    }

    /**
     * Returns the option value that enabled predictable build-time initialization, or {@code null}
     * if it is not enabled.
     */
    public static LocatableMultiOptionValue.ValueWithOrigin<String> predictableBuildTimeInitializationOrigin(OptionValues hostedValues) {
        var values = (AccumulatingLocatableMultiOptionValue.Strings) hostedValues.getMap().get(FutureDefaults, FutureDefaults.getDefaultValue());
        LocatableMultiOptionValue.ValueWithOrigin<String> result = null;
        for (var valueWithOrigin : values.getValuesWithOrigins().toList()) {
            String value = valueWithOrigin.value();
            if (NONE_NAME.equals(value)) {
                result = null;
            } else if (ALL_NAME.equals(value) || PREDICTABLE_BUILD_TIME_INITIALIZATION.equals(value)) {
                result = valueWithOrigin;
            }
        }
        return result;
    }

    /** Keep in sync with the static query methods from {@link #allFutureDefaults()} to the end of this class. */
    @SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
    @Platforms(Platform.HOSTED_ONLY.class)
    private static final class FutureDefaultsOptionsSupportImpl implements FutureDefaultsOptionsSupport {

        private static void init() {
            FutureDefaultsOptionsSupportImpl support = new FutureDefaultsOptionsSupportImpl();
            GuestAccess access = GuestAccess.get();
            ResolvedJavaType key = access.lookupType(FutureDefaultsOptionsSupport.class);
            JavaConstant hostProxy = access.createHostProxy(support, key);
            GuestImageSingletonSupport.add(key, hostProxy);
        }

        @Override
        public boolean allFutureDefaults() {
            return FutureDefaultsOptions.allFutureDefaults();
        }

        @Override
        public boolean securityProvidersInitializedAtRunTime() {
            return FutureDefaultsOptions.securityProvidersInitializedAtRunTime();
        }

        @Override
        public boolean fileSystemProvidersInitializedAtRunTime() {
            return FutureDefaultsOptions.fileSystemProvidersInitializedAtRunTime();
        }

        @Override
        public boolean resourceBundlesInitializedAtRunTime() {
            return FutureDefaultsOptions.resourceBundlesInitializedAtRunTime();
        }

        @Override
        public boolean xmlInitializedAtRunTime() {
            return FutureDefaultsOptions.xmlInitializedAtRunTime();
        }

        @Override
        public boolean exactReflection() {
            return FutureDefaultsOptions.exactReflection();
        }

        @Override
        public boolean explicitFeatureSingletonRegistration() {
            return FutureDefaultsOptions.explicitFeatureSingletonRegistration();
        }

        @Override
        public boolean predictableBuildTimeInitialization() {
            return FutureDefaultsOptions.predictableBuildTimeInitialization();
        }
    }
}
