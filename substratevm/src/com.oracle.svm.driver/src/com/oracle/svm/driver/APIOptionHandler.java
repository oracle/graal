/*
 * Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.driver;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.EconomicSet;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.hosted.Feature;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.driver.APIOptionHandler.HostedOptionInfo;
import com.oracle.svm.driver.NativeImage.ArgumentQueue;
import com.oracle.svm.hosted.option.HostedOptionParser;
import com.oracle.svm.shared.option.APIOption;
import com.oracle.svm.shared.option.APIOption.APIOptionKind;
import com.oracle.svm.shared.option.APIOptionGroup;
import com.oracle.svm.shared.option.BundleMember;
import com.oracle.svm.shared.option.CommonOptionParser;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.option.IntentionallyUnsupportedOptions;
import com.oracle.svm.shared.option.LocatableOption;
import com.oracle.svm.shared.option.MultiOptionValue;
import com.oracle.svm.shared.option.OptionOrigin;
import com.oracle.svm.shared.option.OptionUtils;
import com.oracle.svm.shared.option.SubstrateOptionsParser;
import com.oracle.svm.shared.util.LogUtils;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.ReflectionUtil.ReflectionUtilError;
import com.oracle.svm.shared.util.StringUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.options.OptionDescriptor;
import jdk.graal.compiler.options.OptionDescriptors;
import jdk.graal.compiler.options.OptionStability;
import jdk.graal.compiler.options.OptionsContainer;
import jdk.graal.compiler.options.OptionsParser;

class APIOptionHandler extends NativeImage.OptionHandler<NativeImage> {
    private static final String ENTER_UNLOCK_SCOPE = SubstrateOptionsParser.commandArgument(SubstrateOptions.UnlockExperimentalVMOptions, "+");
    private static final String LEAVE_UNLOCK_SCOPE = SubstrateOptionsParser.commandArgument(SubstrateOptions.UnlockExperimentalVMOptions, "-");

    record OptionInfo(String[] variants, char[] valueSeparator, String builderOption, String defaultValue, String helpText, boolean defaultFinal, boolean booleanOption, boolean fixedValue,
                    String deprecationWarning,
                    List<Function<Object, Object>> valueTransformers, APIOptionGroup group, boolean extra, boolean launcherOption) {
        boolean isDeprecated() {
            return deprecationWarning.length() > 0;
        }
    }

    record PathsOptionInfo(String delimiter, BundleMember.Role role, String valuePrefix) {
        String rewriteEntry(String entry, Function<String, String> pathRewriter) {
            if (!entry.startsWith(valuePrefix) || entry.length() == valuePrefix.length()) {
                return entry;
            }
            String path = pathRewriter.apply(entry.substring(valuePrefix.length()));
            if (!delimiter.isEmpty() && path.contains(delimiter)) {
                throw NativeImage.showError("Rewritten path '" + path + "' contains the path list delimiter '" + delimiter + "'.");
            }
            return valuePrefix + path;
        }
    }

    private final SortedMap<String, OptionInfo> apiOptions;
    private final Map<String, GroupInfo> groupInfos;
    private final Map<String, PathsOptionInfo> pathOptions;

    record HostedOptionInfo(Boolean isStable, Boolean isBoolean) {
    }

    private final HostedOptionInfo[] injectedKnownHostedRegularOptionInfo = {new HostedOptionInfo(true, false), new HostedOptionInfo(false, false)};
    private final HostedOptionInfo[] injectedKnownHostedBooleanOptionInfo = {new HostedOptionInfo(true, true), new HostedOptionInfo(false, true)};

    private final Map<String, HostedOptionInfo> allOptionNames;

    private int numberOfActiveUnlockExperimentalVMOptions = 0;
    private EconomicSet<String> illegalExperimentalOptions = EconomicSet.create(0);

    APIOptionHandler(NativeImage nativeImage) {
        super(nativeImage);
        if (ImageInfo.inImageRuntimeCode()) {
            APIOptionSupport support = ImageSingletons.lookup(APIOptionSupport.class);
            groupInfos = support.groupInfos();
            pathOptions = support.pathOptions();
            allOptionNames = support.allOptionNames();
            apiOptions = support.options();
        } else {
            groupInfos = new HashMap<>();
            pathOptions = new HashMap<>();
            allOptionNames = new HashMap<>();
            ClassLoader cl = nativeImage.getClass().getClassLoader();
            apiOptions = extractOptions(OptionsContainer.getDiscoverableOptions(cl), groupInfos, pathOptions, allOptionNames);
        }
    }

    APIOptionHandler() {
        super(null);
        groupInfos = new HashMap<>();
        pathOptions = new HashMap<>();
        allOptionNames = new HashMap<>();
        apiOptions = new TreeMap<>();
    }

    static SortedMap<String, OptionInfo> extractOptions(Iterable<OptionDescriptors> optionDescriptors, Map<String, GroupInfo> groupInfos, Map<String, PathsOptionInfo> pathOptions,
                    Map<String, HostedOptionInfo> allOptionNames) {
        EconomicMap<String, OptionDescriptor> hostedOptions = EconomicMap.create();
        EconomicMap<String, OptionDescriptor> runtimeOptions = EconomicMap.create();
        HostedOptionParser.collectOptions(optionDescriptors, hostedOptions, runtimeOptions);
        SortedMap<String, OptionInfo> apiOptions = new TreeMap<>();
        Map<Class<? extends APIOptionGroup>, APIOptionGroup> groupInstances = new HashMap<>();
        hostedOptions.getValues().forEach(o -> {
            extractOption(NativeImage.oH, o, apiOptions, groupInfos, groupInstances, allOptionNames);
            extractPathOption(NativeImage.oH, o, pathOptions);
        });
        runtimeOptions.getValues().forEach(o -> extractOption(NativeImage.oR, o, apiOptions, groupInfos, groupInstances, allOptionNames));
        groupInfos.forEach((groupName, groupInfo) -> {
            if (groupInfo.defaultValues.size() > 1) {
                VMError.shouldNotReachHere(String.format("APIOptionGroup %s must only have a single default (but has: %s)",
                                groupName, String.join(", ", groupInfo.defaultValues)));
            }
        });
        return apiOptions;
    }

    private static void extractOption(String optionPrefix, OptionDescriptor optionDescriptor, SortedMap<String, OptionInfo> apiOptions,
                    Map<String, GroupInfo> groupInfos, Map<Class<? extends APIOptionGroup>, APIOptionGroup> groupInstances, Map<String, HostedOptionInfo> allOptionNames) {

        Class<?> optionValueType = optionDescriptor.getOptionValueType();
        boolean isBooleanOption = optionValueType.equals(Boolean.class);

        for (APIOption apiAnnotation : OptionUtils.getAnnotationsByType(optionDescriptor, APIOption.class)) {
            String builderOption = optionPrefix;
            if (apiAnnotation.name().length <= 0) {
                VMError.shouldNotReachHere(String.format("APIOption for %s does not provide a name entry", optionDescriptor.getLocation()));
            }
            String apiOptionName = APIOption.Utils.optionName(apiAnnotation.name()[0]);
            String rawOptionName = optionDescriptor.getName();
            APIOptionGroup group = null;
            String defaultValue = null;

            if (optionValueType.isArray()) {
                VMError.guarantee(optionDescriptor.getOptionKey() instanceof HostedOptionKey, "Only HostedOptionKeys are allowed to have array type key values.");
                optionValueType = optionValueType.getComponentType();
            }
            boolean hasFixedValue = apiAnnotation.fixedValue().length > 0;
            if (isBooleanOption) {
                if (!apiAnnotation.group().equals(APIOption.NullGroup.class)) {
                    try {
                        Class<? extends APIOptionGroup> groupClass = apiAnnotation.group();
                        APIOptionGroup g = group = groupInstances.computeIfAbsent(groupClass, ReflectionUtil::newInstance);
                        String groupName = APIOption.Utils.groupName(group);
                        GroupInfo groupInfo = groupInfos.computeIfAbsent(groupName, _ -> new GroupInfo(g));
                        if (group.helpText() == null || group.helpText().isEmpty()) {
                            VMError.shouldNotReachHere(String.format("APIOptionGroup %s(%s) needs to provide help text", groupClass.getName(), group.name()));
                        }
                        String groupMember = apiAnnotation.name()[0];
                        groupInfo.supportedValues.add(groupMember);

                        apiOptionName = groupName + groupMember;

                        Boolean isEnabled = (Boolean) optionDescriptor.getOptionKey().getDefaultValue();
                        if (isEnabled) {
                            groupInfo.defaultValues.add(groupMember);
                            /* Use OptionInfo.defaultValue to remember group default value */
                            defaultValue = groupMember;
                        }
                    } catch (ReflectionUtilError ex) {
                        throw VMError.shouldNotReachHere(
                                        "Class specified as group for @APIOption " + apiOptionName + " cannot be loaded or instantiated: " + apiAnnotation.group().getTypeName(), ex.getCause());
                    }
                }
                if (apiAnnotation.defaultValue().length > 0) {
                    VMError.shouldNotReachHere(String.format("Boolean APIOption %s(%s) cannot use APIOption.defaultValue", apiOptionName, rawOptionName));
                }
                if (hasFixedValue) {
                    VMError.shouldNotReachHere(String.format("Boolean APIOption %s(%s) cannot use APIOption.fixedValue", apiOptionName, rawOptionName));
                }
                builderOption += apiAnnotation.kind().equals(APIOptionKind.Negated) ? "-" : "+";
                builderOption += rawOptionName;
            } else {
                if (!apiAnnotation.group().equals(APIOption.NullGroup.class)) {
                    VMError.shouldNotReachHere(String.format("Using @APIOption.group not supported for non-boolean APIOption %s(%s)", apiOptionName, rawOptionName));
                }
                if (apiAnnotation.kind().equals(APIOptionKind.Negated)) {
                    VMError.shouldNotReachHere(String.format("Non-boolean APIOption %s(%s) cannot use APIOptionKind.Negated", apiOptionName, rawOptionName));
                }
                if (apiAnnotation.defaultValue().length > 1) {
                    VMError.shouldNotReachHere(String.format("APIOption %s(%s) cannot have more than one APIOption.defaultValue", apiOptionName, rawOptionName));
                }
                if (apiAnnotation.fixedValue().length > 1) {
                    VMError.shouldNotReachHere(String.format("APIOption %s(%s) cannot have more than one APIOption.fixedValue", apiOptionName, rawOptionName));
                }
                if (hasFixedValue && apiAnnotation.defaultValue().length > 0) {
                    VMError.shouldNotReachHere(String.format("APIOption %s(%s) APIOption.defaultValue and APIOption.fixedValue cannot be combined", apiOptionName, rawOptionName));
                }
                if (apiAnnotation.defaultValue().length > 0) {
                    defaultValue = apiAnnotation.defaultValue()[0];
                }
                if (hasFixedValue) {
                    defaultValue = apiAnnotation.fixedValue()[0];
                }

                builderOption += rawOptionName;
                builderOption += "=";
            }

            String helpText = optionDescriptor.getHelp().getFirst();
            if (!apiAnnotation.customHelp().isEmpty()) {
                helpText = apiAnnotation.customHelp();
            }
            if (helpText == null || helpText.isEmpty()) {
                VMError.shouldNotReachHere(String.format("APIOption %s(%s) needs to provide help text", apiOptionName, rawOptionName));
            }
            if (group == null) {
                /* Regular help text needs to start with lower-case letter */
                helpText = startLowerCase(helpText);
            }

            List<Function<Object, Object>> valueTransformers = new ArrayList<>(apiAnnotation.valueTransformer().length);
            for (Class<? extends Function<Object, Object>> transformerClass : apiAnnotation.valueTransformer()) {
                try {
                    valueTransformers.add(ReflectionUtil.newInstance(transformerClass));
                } catch (ReflectionUtilError ex) {
                    throw VMError.shouldNotReachHere(
                                    "Class specified as valueTransformer for @APIOption " + apiOptionName + " cannot be loaded or instantiated: " + transformerClass.getTypeName(), ex.getCause());
                }
            }
            if (apiAnnotation.valueSeparator().length == 0) {
                throw VMError.shouldNotReachHere(String.format("APIOption %s(%s) does not specify any valueSeparator", apiOptionName, rawOptionName));
            }
            for (char valueSeparator : apiAnnotation.valueSeparator()) {
                if (valueSeparator == APIOption.WHITESPACE_SEPARATOR) {
                    String msgTail = " cannot use APIOption.WHITESPACE_SEPARATOR as value separator";
                    if (isBooleanOption) {
                        throw VMError.shouldNotReachHere(String.format("Boolean APIOption %s(%s)" + msgTail, apiOptionName, rawOptionName));
                    }
                    if (hasFixedValue) {
                        VMError.shouldNotReachHere(String.format("APIOption %s(%s) with fixed value" + msgTail, apiOptionName, rawOptionName));
                    }
                    if (defaultValue != null) {
                        VMError.shouldNotReachHere(String.format("APIOption %s(%s) with default value" + msgTail, apiOptionName, rawOptionName));
                    }
                }
            }
            boolean defaultFinal = isBooleanOption || hasFixedValue;
            apiOptions.put(apiOptionName,
                            new APIOptionHandler.OptionInfo(apiAnnotation.name(), apiAnnotation.valueSeparator(), builderOption, defaultValue, helpText,
                                            defaultFinal, isBooleanOption, hasFixedValue, apiAnnotation.deprecated(), valueTransformers, group, apiAnnotation.extra(), apiAnnotation.launcherOption()));
        }

        if (!IntentionallyUnsupportedOptions.contains(optionDescriptor.getOptionKey())) {
            allOptionNames.put(optionDescriptor.getName(), new HostedOptionInfo(optionDescriptor.getStability() == OptionStability.STABLE, isBooleanOption));
        }
    }

    private static void extractPathOption(String optionPrefix, OptionDescriptor optionDescriptor, Map<String, PathsOptionInfo> pathOptions) {
        Object defaultValue = optionDescriptor.getOptionKey().getDefaultValue();
        if (defaultValue instanceof MultiOptionValue) {
            var multiOptionDefaultValue = ((MultiOptionValue<?>) defaultValue);
            BundleMember.Role role = BundleMember.Role.Ignore;
            String valuePrefix = "";
            String delimiter = multiOptionDefaultValue.getDelimiter();
            for (BundleMember bundleMember : OptionUtils.getAnnotationsByType(optionDescriptor, BundleMember.class)) {
                role = bundleMember.role();
                valuePrefix = bundleMember.valuePrefix();
                if (!bundleMember.delimiter().isEmpty()) {
                    delimiter = bundleMember.delimiter();
                }
            }
            if (Path.class.isAssignableFrom(multiOptionDefaultValue.getValueType()) || !valuePrefix.isEmpty()) {
                String builderOption = optionPrefix + optionDescriptor.getName();
                pathOptions.put(builderOption, new PathsOptionInfo(delimiter, role, valuePrefix));
            }
        }
    }

    private static String startLowerCase(String str) {
        return str.substring(0, 1).toLowerCase(Locale.ROOT) + str.substring(1);
    }

    void injectKnownHostedOption(String optionName) {
        int variant;
        String baseOptionName;
        if (optionName.startsWith("$")) {
            variant = 0; // stable
            baseOptionName = optionName.substring(1);
        } else {
            variant = 1; // unstable
            baseOptionName = optionName;
        }
        HostedOptionInfo[] injectedKnownHostedOptionInfo;
        if (baseOptionName.endsWith("=")) {
            baseOptionName = baseOptionName.substring(0, baseOptionName.length() - 1);
            injectedKnownHostedOptionInfo = injectedKnownHostedRegularOptionInfo;
        } else {
            injectedKnownHostedOptionInfo = injectedKnownHostedBooleanOptionInfo;
        }
        allOptionNames.put(baseOptionName, injectedKnownHostedOptionInfo[variant]);
    }

    @Override
    boolean consume(ArgumentQueue args) {
        String headArg = args.peek();
        String translatedOption = translateOption(args);
        if (translatedOption != null) {
            args.poll();
            nativeImage.addPlainImageBuilderArg(translatedOption, args.argumentOrigin + OptionOrigin.isAPISuffix);
            return true;
        }
        if (ENTER_UNLOCK_SCOPE.equals(headArg)) {
            if (args.numberOfFirstObservedActiveUnlockExperimentalVMOptions < 0) {
                /*
                 * Remember numberOfExperimentalOptionsUnlocks per ArgumentQueue for verification
                 * purposes only. Each queue cannot lock more than it unlocks.
                 */
                args.numberOfFirstObservedActiveUnlockExperimentalVMOptions = numberOfActiveUnlockExperimentalVMOptions;
            }
            numberOfActiveUnlockExperimentalVMOptions++;
        } else if (LEAVE_UNLOCK_SCOPE.equals(headArg)) {
            if (numberOfActiveUnlockExperimentalVMOptions <= 0 || numberOfActiveUnlockExperimentalVMOptions <= args.numberOfFirstObservedActiveUnlockExperimentalVMOptions) {
                throw VMError.shouldNotReachHere("Unlocking of experimental options in inconsistent state: trying to lock more scopes than exist or allowed.");
            }
            numberOfActiveUnlockExperimentalVMOptions--;
        } else if (!OptionOrigin.isAPI(args.argumentOrigin) && headArg.startsWith(NativeImage.oH)) {
            validateHostedOption(headArg, args.argumentOrigin);
        }
        for (Entry<String, GroupInfo> entry : groupInfos.entrySet()) {
            String groupNameAndSeparator = entry.getKey();
            if (headArg.startsWith(groupNameAndSeparator)) {
                GroupInfo groupInfo = entry.getValue();
                String groupName = APIOption.Utils.optionName(groupInfo.group.name());
                NativeImage.showError("In " + args.argumentOrigin + " '" + headArg.substring(groupNameAndSeparator.length()) + "' is not a valid value for the option " + groupName +
                                ". Supported values are " + StringUtil.joinSingleQuoted(groupInfo.supportedValues) + ".");
            }
        }
        return false;
    }

    private void validateHostedOption(String hostedOptionArg, String argumentOrigin) {
        String optionName = hostedOptionArg.substring(NativeImage.oH.length()).split("=", 2)[0].split("@", 2)[0];
        char booleanPrefix = 0;
        if (!optionName.isEmpty()) {
            char first = optionName.charAt(0);
            if (first == '+' || first == '-') {
                optionName = optionName.substring(1);
                booleanPrefix = first;
            }
        }
        HostedOptionInfo info = allOptionNames.get(optionName);
        if (info == null) {
            List<String> matches = new ArrayList<>();
            OptionsParser.collectFuzzyMatches(() -> allOptionNames.keySet().iterator(), optionName, matches, Function.identity());
            StringBuilder msg = new StringBuilder("Unrecognized option ");
            msg.append(optionDescription(optionName, booleanPrefix, argumentOrigin)).append('.');
            if (!matches.isEmpty()) {
                msg.append(" Did you mean one of these:");
                for (var match : matches) {
                    msg.append(' ').append('\'').append(NativeImage.oH);
                    boolean matchIsBoolean = allOptionNames.get(match).isBoolean;
                    if (matchIsBoolean) {
                        msg.append(CommonOptionParser.PLUS_MINUS_BOOLEAN_OPTION_PREFIX);
                    }
                    msg.append(match);
                    if (!matchIsBoolean) {
                        msg.append("=...");
                    }
                    msg.append('\'');
                }
                msg.append('.');
            }
            msg.append(" Use '--expert-options' (see also '--help-extra') to list all available options.");
            throw NativeImage.showError(msg.toString());
        }
        if ((booleanPrefix != 0) != info.isBoolean()) {
            var optionDescription = optionDescription(optionName, booleanPrefix, argumentOrigin);
            if (info.isBoolean()) {
                throw NativeImage.showError(CommonOptionParser.MISMATCH_BOOLEAN_OPTION.formatted(optionDescription, optionName));
            } else {
                throw NativeImage.showError(CommonOptionParser.MISMATCH_NON_BOOLEAN_OPTION.formatted(optionDescription, optionName));
            }
        }
        if (numberOfActiveUnlockExperimentalVMOptions == 0 && !info.isStable()) {
            illegalExperimentalOptions.add(hostedOptionArg);
        }
    }

    private static String optionDescription(String optionName, char booleanPrefix, String argumentOrigin) {
        var result = new StringBuilder("'" + NativeImage.oH);
        if (booleanPrefix != 0) {
            result.append(booleanPrefix);
        }
        result.append(optionName);
        if (booleanPrefix == 0) {
            result.append("=...");
        }
        result.append("' from ").append(OptionOrigin.from(argumentOrigin));
        return result.toString();
    }

    String translateOption(ArgumentQueue argQueue) {
        OptionInfo option = null;
        boolean whitespaceSeparated = false;
        String[] optionNameAndOptionValue = null;
        String argumentOriginString = OptionOrigin.from(argQueue.argumentOrigin).toString();
        if (nativeImage.useBundle()) {
            argumentOriginString = nativeImage.bundleSupport.cleanupBuilderOutput(argumentOriginString);
        }
        found: for (OptionInfo optionInfo : apiOptions.values()) {
            for (String variant : optionInfo.variants) {
                String optionName;
                if (optionInfo.group == null) {
                    optionName = APIOption.Utils.optionName(variant);
                } else if (optionInfo.group.multiValueOption() != null) {
                    String headArg = argQueue.peek();
                    if (!headArg.startsWith(APIOption.Utils.groupName(optionInfo.group))) {
                        continue;
                    }

                    return headArg.replace(APIOption.Utils.optionName(optionInfo.group.name()), NativeImage.oH + optionInfo.group.multiValueOption().getName());
                } else {
                    optionName = APIOption.Utils.groupName(optionInfo.group) + variant;
                }
                String headArg = argQueue.peek();
                if ((optionInfo.defaultFinal || optionInfo.defaultValue != null) && headArg.equals(optionName)) {
                    option = optionInfo;
                    optionNameAndOptionValue = new String[]{optionName};
                    break found;
                }
                for (char valueSeparator : optionInfo.valueSeparator) {
                    if (valueSeparator == APIOption.WHITESPACE_SEPARATOR && headArg.equals(optionName)) {
                        argQueue.poll();
                        String optionValue = argQueue.peek();
                        if (optionValue == null) {
                            NativeImage.showError(headArg + " from " + argumentOriginString + " requires option argument");
                        }
                        option = optionInfo;
                        optionNameAndOptionValue = new String[]{headArg, optionValue};
                        whitespaceSeparated = true;
                        break found;
                    } else {
                        String optionNameWithSeparator = optionName + APIOption.Utils.valueSeparatorToString(valueSeparator);
                        if (headArg.startsWith(optionNameWithSeparator)) {
                            option = optionInfo;
                            int length = optionNameWithSeparator.length();
                            optionNameAndOptionValue = new String[]{headArg.substring(0, length), headArg.substring(length)};
                            break found;
                        }
                    }
                }
            }
        }
        if (option != null) {
            if (!option.deprecationWarning.isEmpty()) {
                LogUtils.warning("Using a deprecated option " + optionNameAndOptionValue[0] + " from " + argumentOriginString + ". " + option.deprecationWarning);
            }
            String builderOption = option.builderOption;
            /* If option is in group, defaultValue has different use */
            String optionValue = option.group != null ? null : option.defaultValue;
            if (optionNameAndOptionValue.length == 2) {
                if (option.defaultFinal) {
                    NativeImage.showError("Passing values to option " + optionNameAndOptionValue[0] + " from " + argumentOriginString + " is not supported.");
                }
                optionValue = optionNameAndOptionValue[1];
            }
            if (optionValue != null) {
                Object transformed = optionValue;
                for (Function<Object, Object> transformer : option.valueTransformers) {
                    transformed = transformer.apply(transformed);
                }

                builderOption += transformed.toString();
            }

            if (nativeImage.useBundle() && option.launcherOption) {
                if (whitespaceSeparated) {
                    nativeImage.bundleSupport.bundleLauncherArgs.addAll(List.of(optionNameAndOptionValue));
                } else {
                    nativeImage.bundleSupport.bundleLauncherArgs.add(argQueue.peek());
                }
            }

            return builderOption;
        }
        return null;
    }

    String transformBuilderArgument(String builderArgument, BiFunction<Path, BundleMember.Role, Path> transformFunction) {
        BuilderArgumentParts argumentParts = BuilderArgumentParts.from(builderArgument);
        if (argumentParts.optionValue == null) {
            /* Option has no value that could need transforming -> early exit */
            return builderArgument;
        }
        PathsOptionInfo pathsOptionInfo = pathOptions.get(argumentParts.option.name);
        if (pathsOptionInfo == null || pathsOptionInfo.role == BundleMember.Role.Ignore) {
            /* Not an option that request value-transforming -> early exit */
            return builderArgument;
        }

        if (!pathsOptionInfo.valuePrefix.isEmpty() && !nativeImage.useBundle()) {
            return builderArgument;
        }

        /*
         * Option requests value-transformations, first split value aggregate into individual values
         */
        List<String> rawEntries;
        String delimiter = pathsOptionInfo.delimiter;
        if (delimiter.isEmpty()) {
            rawEntries = List.of(argumentParts.optionValue);
        } else {
            rawEntries = List.of(StringUtil.split(argumentParts.optionValue, delimiter));
        }

        /* Perform value-transformation on individual values with given transformFunction */
        try {
            String transformedOptionValue = rawEntries.stream()
                            .filter(s -> !s.isEmpty() || !pathsOptionInfo.valuePrefix.isEmpty())
                            .map(entry -> pathsOptionInfo.rewriteEntry(entry, path -> transformFunction.apply(builderPath(path, pathsOptionInfo.role, argumentParts.option.origin),
                                            pathsOptionInfo.role).toString()))
                            .collect(Collectors.joining(delimiter));
            /* Update argumentParts with transformed aggregate value and return as string */
            argumentParts.optionValue = transformedOptionValue;
            return argumentParts.toString();
        } catch (BundleSupport.BundlePathSubstitutionError error) {
            String originStr = argumentParts.option.origin;
            Object optionOrigin = OptionOrigin.from(originStr, false);
            if (optionOrigin == null && originStr != null) {
                /* If we cannot get an OptionOrigin, fallback to the raw originStr */
                optionOrigin = originStr;
            }
            String fromPart = optionOrigin != null ? " from '" + optionOrigin + "'" : "";
            throw NativeImage.showError("Failed to prepare path entry '" + error.origPath + "' of option " + argumentParts.option.name + fromPart + " for bundle inclusion.", error);
        }
    }

    String rewriteBundleHostedOptionArgument(String builderArgument, BiFunction<String, BundleMember.Role, String> pathRewriter) {
        BuilderArgumentParts argumentParts = BuilderArgumentParts.from(builderArgument);
        if (argumentParts.optionValue == null) {
            return builderArgument;
        }
        PathsOptionInfo pathsOptionInfo = pathOptions.get(argumentParts.option.name);
        if (pathsOptionInfo == null || pathsOptionInfo.role == BundleMember.Role.Ignore) {
            return builderArgument;
        }
        argumentParts.optionValue = rewritePathAggregate(argumentParts.optionValue, pathsOptionInfo, pathRewriter);
        return argumentParts.toString();
    }

    /**
     * Rewrites path-valued API options as they appear in bundle replay input.
     *
     * <p>
     * The returned value preserves the original argument shape: either a single rewritten argument
     * or the original option head plus a rewritten following value.
     * </p>
     */
    List<String> rewriteBundleAPIOptionArgument(ArrayDeque<String> args, BiFunction<String, BundleMember.Role, String> pathRewriter) {
        // Inspect the current head argument without consuming it so non-matches leave the queue
        // untouched.
        String headArg = args.peek();
        if (headArg == null) {
            return null;
        }
        for (OptionInfo optionInfo : apiOptions.values()) {
            PathsOptionInfo pathsOptionInfo = pathOptions.get(rawBuilderOptionName(optionInfo.builderOption));
            if (pathsOptionInfo == null || pathsOptionInfo.role == BundleMember.Role.Ignore) {
                continue;
            }
            for (String variant : optionInfo.variants) {
                String optionName = optionInfo.group == null ? APIOption.Utils.optionName(variant) : APIOption.Utils.groupName(optionInfo.group) + variant;
                for (char valueSeparator : optionInfo.valueSeparator) {
                    if (valueSeparator == APIOption.WHITESPACE_SEPARATOR) {
                        if (headArg.equals(optionName) && args.size() > 1) {
                            // Consume the matched API option head before normalizing its following
                            // value.
                            args.poll();
                            // Consume the separate value argument owned by this
                            // whitespace-separated option.
                            String nextArg = args.poll();
                            return List.of(headArg, rewritePathAggregate(nextArg, pathsOptionInfo, pathRewriter));
                        }
                    } else {
                        String optionNameWithSeparator = optionName + APIOption.Utils.valueSeparatorToString(valueSeparator);
                        if (headArg.startsWith(optionNameWithSeparator)) {
                            // Consume the matched inline API option before rewriting the embedded
                            // value.
                            args.poll();
                            String optionValue = headArg.substring(optionNameWithSeparator.length());
                            String rewrittenValue = rewritePathAggregate(optionValue, pathsOptionInfo, pathRewriter);
                            return List.of(optionNameWithSeparator + rewrittenValue);
                        }
                    }
                }
            }
        }
        return null;
    }

    static final class BuilderArgumentParts {

        final LocatableOption option;
        String optionValue;

        private BuilderArgumentParts(LocatableOption option, String optionValue) {
            this.option = option;
            this.optionValue = optionValue;
        }

        static BuilderArgumentParts from(String builderArgument) {
            String[] nameAndValue = StringUtil.split(builderArgument, "=", 2);
            String optionValue = nameAndValue.length != 2 ? null : nameAndValue[1];
            return new BuilderArgumentParts(LocatableOption.from(nameAndValue[0]), optionValue);
        }

        @Override
        public String toString() {
            String optionName = option.rawName();
            return optionValue == null ? optionName : optionName + "=" + optionValue;
        }
    }

    private Path builderPath(String path, BundleMember.Role role, String origin) {
        if (role == BundleMember.Role.InputReference && nativeImage.useBundle()) {
            OptionOrigin optionOrigin = OptionOrigin.from(origin, false);
            if (optionOrigin != null && optionOrigin.container() != null) {
                var bundle = nativeImage.bundleSupport;
                var container = bundle.originalPortablePath(Path.of(optionOrigin.container()));
                if (container != null) {
                    // The captured configuration still spells its paths in the source platform's syntax.
                    var source = BundlePathMap.PortablePath.parseSource(container.style(), path);
                    Path captured = bundle.resolveSubstitutedPath(source);
                    if (captured != null) {
                        return captured;
                    }
                    if (!container.style().isCurrent()) {
                        return bundle.resolveUnsubstitutedPath(bundle.pathCanonicalizations.getOrDefault(source, source));
                    }
                }
            }
        }
        return tryCanonicalize(path);
    }

    private Path tryCanonicalize(String path) {
        Path origPath = Paths.get(path);
        try {
            return nativeImage.canonicalize(origPath);
        } catch (NativeImage.NativeImageError e) {
            /* Allow features to handle the path string. */
            return origPath;
        }
    }

    private static String rawBuilderOptionName(String builderOption) {
        return builderOption.endsWith("=") ? builderOption.substring(0, builderOption.length() - 1) : builderOption;
    }

    private static String rewritePathAggregate(String value, PathsOptionInfo info, BiFunction<String, BundleMember.Role, String> pathRewriter) {
        return rewritePathAggregate(value, info.delimiter::isEmpty, info.delimiter, info.delimiter, entry -> info.rewriteEntry(entry, path -> pathRewriter.apply(path, info.role)));
    }

    static String rewritePathAggregate(String value, BooleanSupplier isSingleValue, String splitDelimiter, String joinDelimiter, Function<String, String> pathRewriter) {
        if (isSingleValue.getAsBoolean()) {
            return pathRewriter.apply(value);
        }
        return Arrays.stream(value.split(Pattern.quote(splitDelimiter), -1)).map(pathRewriter).collect(Collectors.joining(joinDelimiter));
    }

    void printOptions(Consumer<String> println, boolean extra) {
        SortedMap<String, List<OptionInfo>> optionInfo = new TreeMap<>();
        apiOptions.forEach((optionName, option) -> {
            if (option.isDeprecated() || option.extra != extra) {
                return;
            }
            String groupOrOptionName = option.group != null ? APIOption.Utils.groupName(option.group) : optionName;
            if (optionInfo.containsKey(groupOrOptionName)) {
                List<OptionInfo> options = optionInfo.get(groupOrOptionName);
                if (options.size() == 1) {
                    /* Switch from singletonList to ArrayList */
                    options = new ArrayList<>(options);
                    optionInfo.put(groupOrOptionName, options);
                }
                options.add(option);
            } else {
                /* Start with space efficient singletonList */
                optionInfo.put(groupOrOptionName, List.of(option));
            }
        });
        optionInfo.forEach((optionName, options) -> {
            if (options.size() == 1) {
                OptionInfo singleOption = options.get(0);
                if (singleOption.group == null) {
                    SubstrateOptionsParser.printOption(println, optionName, singleOption.helpText, 4, 22, 66);
                } else {
                    /*
                     * Only print option group with single entry if not enabled by default anyway.
                     */
                    if (!Arrays.asList(singleOption.variants).contains(singleOption.defaultValue)) {
                        printGroupOption(println, optionName, options);
                    }
                }
            } else {
                printGroupOption(println, optionName, options);
            }
        });
    }

    void printComprehensiveOptions(Consumer<String> println, String format) {
        ComprehensiveOptions.printOptions(println, format, apiOptions, groupInfos);
    }

    private static void printGroupOption(Consumer<String> println, String groupName, List<OptionInfo> options) {
        APIOptionGroup group = options.get(0).group;
        assert group != null;
        StringBuilder sb = new StringBuilder();

        sb.append(startLowerCase(group.helpText()));
        if (!group.helpText().endsWith(".")) {
            sb.append(".");
        }
        sb.append(" Allowed options for <value>:");
        SubstrateOptionsParser.printOption(println, groupName + "<value>", sb.toString(), 4, 22, 66);

        for (OptionInfo groupEntry : options) {
            assert groupEntry.group == group;
            sb.setLength(0);

            boolean first = true;
            boolean isDefault = false;
            for (String variant : groupEntry.variants) {
                if (variant.equals(groupEntry.defaultValue)) {
                    isDefault = true;
                }
                if (first) {
                    first = false;
                } else {
                    sb.append(" | ");
                }
                sb.append("'").append(variant).append("'");
            }
            sb.append(": ").append(groupEntry.helpText);
            if (isDefault) {
                sb.append(" (default)");
            }
            SubstrateOptionsParser.printOption(println, "", sb.toString(), 4, 22, 66);
        }
    }

    public void ensureConsistentUnlockScopes(ArgumentQueue queue) {
        boolean inUnlockScope = false;
        for (String arg : queue.snapshot()) {
            if (ENTER_UNLOCK_SCOPE.equals(arg)) {
                if (inUnlockScope) {
                    LogUtils.warning("'" + ENTER_UNLOCK_SCOPE + "' was used repeatedly. " +
                                    "Please check your build arguments, for example with '--verbose', and ensure experimental options are not unlocked more than once. " +
                                    "Use '" + LEAVE_UNLOCK_SCOPE + "' to lock access to experimental options again.");
                }
                inUnlockScope = true;
            } else if (LEAVE_UNLOCK_SCOPE.equals(arg)) {
                if (!inUnlockScope) {
                    throw NativeImage.showError("'" + LEAVE_UNLOCK_SCOPE + "' was used but experimental options are not unlocked via '" + ENTER_UNLOCK_SCOPE + "'. " +
                                    "Please check your build arguments, for example with '--verbose', and ensure access to experimental options is only locked after it has been unlocked.");
                }
                inUnlockScope = false;
            }
        }
        /* Make sure any unlock scope is closed in the queue. */
        if (inUnlockScope) {
            queue.add(LEAVE_UNLOCK_SCOPE);
        }
    }

    public void validateExperimentalOptions() {
        if (illegalExperimentalOptions.isEmpty()) {
            return;
        }

        for (var illegalOption : illegalExperimentalOptions) {
            LogUtils.warning("The option '" + illegalOption + "' is experimental and must be enabled via '" + ENTER_UNLOCK_SCOPE + "' in the future.");
        }
        LogUtils.warning("Please re-evaluate whether any experimental option is required, and either remove or unlock it. " +
                        "The build output lists all active experimental options, including where they come from and possible alternatives. " +
                        "If you think an experimental option should be considered as stable, please file an issue.");

        if ("true".equalsIgnoreCase(System.getenv().get("NATIVE_IMAGE_EXPERIMENTAL_OPTIONS_ARE_FATAL"))) {
            throw NativeImage.showError("Not all experimental options were unlocked.");
        }
    }
}

class GroupInfo {
    APIOptionGroup group;
    ArrayList<String> defaultValues;
    ArrayList<String> supportedValues;

    GroupInfo(APIOptionGroup group) {
        this.group = group;
        this.defaultValues = new ArrayList<>();
        this.supportedValues = new ArrayList<>();
    }
}

record APIOptionSupport(Map<String, GroupInfo> groupInfos, SortedMap<String, APIOptionHandler.OptionInfo> options, Map<String, APIOptionHandler.PathsOptionInfo> pathOptions,
                Map<String, HostedOptionInfo> allOptionNames) {
}

final class APIOptionFeature implements Feature {

    @Override
    public void duringSetup(DuringSetupAccess access) {
        Map<String, GroupInfo> groupInfos = new HashMap<>();
        Map<String, APIOptionHandler.PathsOptionInfo> pathOptions = new HashMap<>();
        Map<String, HostedOptionInfo> allOptionNames = new HashMap<>();
        Iterable<OptionDescriptors> optionDescriptors = OptionsContainer.getDiscoverableOptions(access.getApplicationClassLoader());
        SortedMap<String, APIOptionHandler.OptionInfo> options = APIOptionHandler.extractOptions(optionDescriptors, groupInfos, pathOptions, allOptionNames);
        ImageSingletons.add(APIOptionSupport.class, new APIOptionSupport(groupInfos, options, pathOptions, allOptionNames));
    }
}
