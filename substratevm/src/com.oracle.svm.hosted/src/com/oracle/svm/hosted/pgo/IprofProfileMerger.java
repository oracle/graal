/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.pgo;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import com.oracle.svm.core.pgo.IprofFormat;
import com.oracle.svm.hosted.pgo.IprofParser.CallCountEntry;
import com.oracle.svm.hosted.pgo.IprofParser.ConditionalEntry;
import com.oracle.svm.hosted.pgo.IprofParser.ContextFrame;
import com.oracle.svm.hosted.pgo.IprofParser.IprofFormatException;
import com.oracle.svm.hosted.pgo.IprofParser.MonitorEntry;
import com.oracle.svm.hosted.pgo.IprofParser.ParsedIprofProfile;
import com.oracle.svm.hosted.pgo.IprofParser.ProfileMethod;
import com.oracle.svm.hosted.pgo.IprofParser.SamplingEntry;
import com.oracle.svm.hosted.pgo.IprofParser.VirtualInvokeEntry;
import com.oracle.svm.hosted.pgo.profiles.SamplingHotness;

/**
 * Merges several parsed iprof files into one, the way {@code llvm-profdata merge} and
 * {@code gcov-tool merge} combine training runs: type and method ids of every input are remapped
 * into one namespace by their canonical identity, and the counts of entries with the same identity
 * are added, each input scaled by its weight.
 * <p>
 * Counts add correctly only across runs of the same instrumented image (or images whose contexts
 * still resolve); entries that no longer resolve are dropped by the resolver as for a single file.
 * The relative importance of each input is proportional to its counts, so a longer training run
 * weighs more; weights let the caller rebalance (a workload run for a quarter of the time of
 * another gets weight 4 to count the same).
 * <p>
 * Only the ratios of the weights matter: they are divided by the smallest weight, so the lightest
 * input keeps its counts as recorded and no input is scaled down. A count of 1 thus never becomes
 * 0, and the counts of a branch keep their ratio as well as integers can. The scaled counts of each
 * merged entry are added exactly and rounded once. If the counts of a merged section would then add
 * up to more than a long holds, which large counts with very different weights can do, every count
 * of that section is divided by the same factor first: they keep their ratios, and a count that is
 * not zero stays at least 1 (see {@link #sectionDivisor}).
 */
final class IprofProfileMerger {

    /**
     * The most that the counts of a merged section add up to: half of what a long holds, so that
     * what rounding adds to the counts cannot make their total overflow.
     */
    private static final BigDecimal SECTION_LIMIT = BigDecimal.valueOf(Long.MAX_VALUE / 2);

    /**
     * One input of a merge: a parsed profile and the factor applied to all of its counts.
     *
     * @param profile the parsed profile
     * @param weight the factor its counts are multiplied by; finite and positive
     */
    record WeightedProfile(ParsedIprofProfile profile, double weight) {
        /**
         * Checks the weight.
         *
         * @param profile the parsed profile
         * @param weight the factor its counts are multiplied by
         * @throws IllegalArgumentException if {@code weight} is not finite or not positive
         */
        WeightedProfile {
            if (!Double.isFinite(weight) || !(weight > 0.0)) {
                throw new IllegalArgumentException("Profile weight must be finite and positive: " + weight);
            }
        }
    }

    /**
     * The identity of a method across files: the names of its declaring class, return type and
     * parameter types, and its name. Ids differ between files; this identity does not.
     *
     * @param declaringType the name of the declaring class
     * @param name the method's name
     * @param returnType the name of the return type
     * @param parameterTypes the names of the parameter types, in order
     */
    private record MethodIdentity(String declaringType, String name, String returnType, List<String> parameterTypes) {
    }

    /** The merged {@code types} table: merged type id by type name, in order of first use. */
    private final Map<String, Integer> typeIds = new LinkedHashMap<>();
    /** Merged method id by method identity, ids given in order of first use. */
    private final Map<MethodIdentity, Integer> methodIds = new LinkedHashMap<>();
    /** The merged {@code methods} table, with merged type ids in the signatures. */
    private final Map<Integer, ProfileMethod> methodsById = new LinkedHashMap<>();
    /** The merged {@code conditionalProfiles}: scaled count of each arm, by merged context. */
    private final Map<List<ContextFrame>, Map<Arm, BigDecimal>> conditionalCounts = new LinkedHashMap<>();
    /** The merged {@code callCountProfiles}: scaled count by merged context. */
    private final Map<List<ContextFrame>, BigDecimal> callCounts = new LinkedHashMap<>();
    /**
     * The merged {@code virtualInvokeProfiles}: scaled count by merged receiver type id, by merged
     * context.
     */
    private final Map<List<ContextFrame>, Map<Integer, BigDecimal>> receiverCounts = new LinkedHashMap<>();
    /** The merged {@code samplingProfiles}: scaled sample count by merged stack. */
    private final Map<List<ContextFrame>, BigDecimal> sampleCounts = new LinkedHashMap<>();
    /** Like {@link #sampleCounts}, for the stacks that continue beyond their outermost frame. */
    private final Map<List<ContextFrame>, BigDecimal> truncatedSampleCounts = new LinkedHashMap<>();
    /** Monitor enters by merged type id, scaled and summed over the inputs. */
    private final Map<Integer, BigDecimal> monitorCounts = new LinkedHashMap<>();
    /** Whether every input has a {@code monitorProfiles} section; only then does the merge have one. */
    private boolean monitorProfilesRecorded = true;
    /** The iprof version of the first input, which every other input must have too. */
    private String version;

    private IprofProfileMerger() {
    }

    /**
     * The similarity of the sampling data of the given profiles, pair by pair. The overlap of two
     * profiles is in [0, 1], as {@code gcov-tool overlap} defines it for arc counters: the sum over
     * all methods of {@code min(a_i / sum(a), b_i / sum(b))} where {@code a_i} is the inclusive
     * sample count of method {@code i}. 1 means the two runs spent their time in the same methods in
     * the same proportions; values well below 1 mean the runs exercise different code and the
     * merged profile is a compromise between them. The overlap is {@link Double#NaN} if either
     * profile has no stack samples, because it is not defined then. Idle samples, which
     * {@link SamplingHotness} discards, are not counted. The overlaps are computed on request, so
     * that the object holds the sample counts of the profiles and no matrix of pairs.
     */
    static final class SamplingOverlaps {
        private final List<Map<MethodIdentity, Long>> samplesByMethod;

        /**
         * @param profiles the profiles to compare
         * @param names the names of the profiles, in the same order, for error messages
         * @throws IprofFormatException if a stack sample refers to a method the methods table of
         *             its profile cannot name; the message names that profile
         */
        SamplingOverlaps(List<ParsedIprofProfile> profiles, List<String> names) {
            List<Map<MethodIdentity, Long>> samples = new ArrayList<>(profiles.size());
            for (int i = 0; i < profiles.size(); i++) {
                try {
                    samples.add(inclusiveSamplesByMethod(profiles.get(i)));
                } catch (IprofFormatException exception) {
                    throw namingInput(names.get(i), exception);
                }
            }
            this.samplesByMethod = samples;
        }

        /** The number of profiles. */
        int size() {
            return samplesByMethod.size();
        }

        /**
         * The overlap of profiles {@code i} and {@code j}; it is symmetric and 1 for {@code i == j},
         * or {@link Double#NaN} if either profile has no stack samples.
         */
        double overlap(int i, int j) {
            return IprofProfileMerger.overlap(samplesByMethod.get(i), samplesByMethod.get(j));
        }
    }

    /**
     * The overlap that {@link SamplingOverlaps} defines, of two profiles given as inclusive sample
     * counts by method, or {@link Double#NaN} if either has no samples.
     */
    private static double overlap(Map<MethodIdentity, Long> firstSamples, Map<MethodIdentity, Long> secondSamples) {
        double firstTotal = firstSamples.values().stream().mapToLong(Long::longValue).sum();
        double secondTotal = secondSamples.values().stream().mapToLong(Long::longValue).sum();
        if (firstTotal == 0 || secondTotal == 0) {
            return Double.NaN;
        }
        double result = 0.0;
        for (Map.Entry<MethodIdentity, Long> entry : firstSamples.entrySet()) {
            Long other = secondSamples.get(entry.getKey());
            if (other != null) {
                result += Math.min(entry.getValue() / firstTotal, other / secondTotal);
            }
        }
        return result;
    }

    /**
     * The inclusive sample count of each method of {@code profile}: the samples of every stack the
     * method is on, counted once per stack even when the method is on it more than once (as in
     * recursion). Frames whose method id is not in the {@code methods} table are skipped.
     */
    private static Map<MethodIdentity, Long> inclusiveSamplesByMethod(ParsedIprofProfile profile) {
        Map<MethodIdentity, Long> samplesByMethod = new HashMap<>();
        for (SamplingEntry entry : profile.samplingEntries()) {
            if (isIdleStack(profile, entry)) {
                continue;
            }
            Set<Integer> seen = new HashSet<>();
            for (ContextFrame frame : entry.context()) {
                if (seen.add(frame.methodId())) {
                    ProfileMethod method = profile.methodsById().get(frame.methodId());
                    if (method != null) {
                        samplesByMethod.merge(methodIdentity(profile, method), entry.count(), IprofProfileMerger::addCounts);
                    }
                }
            }
        }
        return samplesByMethod;
    }

    /**
     * Whether the innermost frame of the stack is an idle leaf by the rule of {@link SamplingHotness},
     * which discards such samples.
     */
    private static boolean isIdleStack(ParsedIprofProfile profile, SamplingEntry entry) {
        ProfileMethod leaf = profile.methodsById().get(entry.context().getFirst().methodId());
        return leaf != null && SamplingHotness.isIdleLeaf(typeName(profile, leaf.declaringTypeId()), leaf.name());
    }

    /** The identity of {@code method}, with the type names that {@code profile} declares. */
    private static MethodIdentity methodIdentity(ParsedIprofProfile profile, ProfileMethod method) {
        return new MethodIdentity(typeName(profile, method.declaringTypeId()), method.name(), typeName(profile, method.returnTypeId()),
                        Arrays.stream(method.parameterTypeIds()).mapToObj(id -> typeName(profile, id)).toList());
    }

    /**
     * Merges the profiles into one, each count scaled by the weight of its profile divided by the
     * smallest weight (see the class comment). A single profile is returned as it is.
     *
     * @param profiles the profiles to merge, at least one
     * @param names the names of the profiles, in the same order, for error messages
     * @return the merged profile
     * @throws IllegalArgumentException if {@code profiles} is empty
     * @throws IprofFormatException if the profiles have different versions or refer to undeclared
     *             ids, which the message names the profile of
     */
    static ParsedIprofProfile merge(List<WeightedProfile> profiles, List<String> names) {
        if (profiles.isEmpty()) {
            throw new IllegalArgumentException("At least one profile is required");
        }
        if (profiles.size() == 1) {
            return profiles.get(0).profile();
        }
        double smallestWeight = profiles.stream().mapToDouble(WeightedProfile::weight).min().getAsDouble();
        IprofProfileMerger merger = new IprofProfileMerger();
        for (int i = 0; i < profiles.size(); i++) {
            WeightedProfile weighted = profiles.get(i);
            /*
             * The weights are taken as the decimals the user wrote, so that 1 / 0.4 is 2.5. The
             * quotient is at least 1, and rounding it to 34 digits keeps it so.
             */
            BigDecimal factor = weighted.weight() == smallestWeight ? BigDecimal.ONE
                            : BigDecimal.valueOf(weighted.weight()).divide(BigDecimal.valueOf(smallestWeight), MathContext.DECIMAL128);
            try {
                merger.addProfile(weighted.profile(), factor);
            } catch (IprofFormatException exception) {
                throw namingInput(names.get(i), exception);
            }
        }
        return merger.mergedProfile();
    }

    /** {@code exception} with its message prefixed by {@code name}, the input it is about. */
    private static IprofFormatException namingInput(String name, IprofFormatException exception) {
        IprofFormatException named = new IprofFormatException(name + ": " + exception.getMessage());
        named.initCause(exception);
        return named;
    }

    /**
     * Adds {@code profile} to the merge: gives its types and methods merged ids, and adds its
     * counts, scaled by {@code weight}, to those of the same merged context (and arm or receiver
     * type).
     */
    private void addProfile(ParsedIprofProfile profile, BigDecimal weight) {
        if (version == null) {
            version = profile.version();
        } else if (!version.equals(profile.version())) {
            throw new IprofFormatException("Cannot merge iprof versions " + version + " and " + profile.version());
        }
        Map<Integer, Integer> inputToMergedTypeId = new HashMap<>();
        for (Map.Entry<Integer, String> type : profile.typeNamesById().entrySet()) {
            inputToMergedTypeId.put(type.getKey(), typeIds.computeIfAbsent(type.getValue(), _ -> typeIds.size()));
        }
        Map<Integer, Integer> inputToMergedMethodId = new HashMap<>();
        for (ProfileMethod method : profile.methodsById().values()) {
            MethodIdentity identity = methodIdentity(profile, method);
            Integer id = methodIds.get(identity);
            if (id == null) {
                id = methodIds.size();
                methodIds.put(identity, id);
                methodsById.put(id, new ProfileMethod(id, method.name(), inputToMergedTypeId.get(method.declaringTypeId()), inputToMergedTypeId.get(method.returnTypeId()),
                                Arrays.stream(method.parameterTypeIds()).map(inputToMergedTypeId::get).toArray()));
            }
            inputToMergedMethodId.put(method.methodId(), id);
        }
        for (ConditionalEntry entry : profile.conditionalEntries()) {
            addConditionalRecords(conditionalCounts.computeIfAbsent(remap(entry.context(), inputToMergedMethodId), _ -> new LinkedHashMap<>()), entry.records(), weight);
        }
        for (CallCountEntry entry : profile.callCountEntries()) {
            callCounts.merge(remap(entry.context(), inputToMergedMethodId), scale(entry.count(), weight), BigDecimal::add);
        }
        for (VirtualInvokeEntry entry : profile.virtualInvokeEntries()) {
            Map<Integer, BigDecimal> typeCounts = receiverCounts.computeIfAbsent(remap(entry.context(), inputToMergedMethodId), _ -> new LinkedHashMap<>());
            long[] records = entry.records();
            for (int i = 0; i + 1 < records.length; i += IprofFormat.VIRTUAL_INVOKE_RECORD_SIZE) {
                typeCounts.merge(inputToMergedTypeId.get((int) records[i]), scale(records[i + 1], weight), BigDecimal::add);
            }
        }
        for (SamplingEntry entry : profile.samplingEntries()) {
            (entry.truncated() ? truncatedSampleCounts : sampleCounts).merge(remap(entry.context(), inputToMergedMethodId), scale(entry.count(), weight), BigDecimal::add);
        }
        /*
         * Absence means that input did not record monitor behavior, not that it observed zero
         * monitor operations. Only an all-instrumented input set is safe for field omission.
         */
        monitorProfilesRecorded &= profile.monitorProfilesRecorded();
        for (MonitorEntry entry : profile.monitorEntries()) {
            long[] records = entry.records();
            for (int i = 0; i + 1 < records.length; i += 2) {
                monitorCounts.merge(inputToMergedTypeId.get((int) records[i]), scale(records[i + 1], weight), BigDecimal::add);
            }
        }
    }

    /** The name {@code profile} declares for {@code typeId}; an undeclared id is a format error. */
    private static String typeName(ParsedIprofProfile profile, int typeId) {
        String name = profile.typeNamesById().get(typeId);
        if (name == null) {
            throw new IprofFormatException("Method table refers to undeclared type id " + typeId);
        }
        return name;
    }

    /**
     * Rewrites the method ids of {@code context} from input ids to merged ids with
     * {@code inputToMergedMethodId}; an undeclared method id is a format error.
     */
    private static List<ContextFrame> remap(List<ContextFrame> context, Map<Integer, Integer> inputToMergedMethodId) {
        List<ContextFrame> result = new ArrayList<>(context.size());
        for (ContextFrame frame : context) {
            Integer methodId = inputToMergedMethodId.get(frame.methodId());
            if (methodId == null) {
                throw new IprofFormatException("Context refers to undeclared method id " + frame.methodId());
            }
            result.add(new ContextFrame(methodId, frame.bci()));
        }
        return result;
    }

    /**
     * A branch or switch arm of a conditional record: its successor bci and successor index.
     *
     * @param successorBci the BCI of the successor
     * @param successorIndex the index of the successor among those of the branch or switch
     */
    private record Arm(long successorBci, long successorIndex) {
    }

    /**
     * Adds conditional records, {@code [successorBci, successorIndex, count]} triples, to
     * {@code target} by arm, each count scaled by {@code weight}.
     */
    private static void addConditionalRecords(Map<Arm, BigDecimal> target, long[] records, BigDecimal weight) {
        for (int i = 0; i + 2 < records.length; i += IprofFormat.CONDITIONAL_RECORD_SIZE) {
            target.merge(new Arm(records[i], records[i + 1]), scale(records[i + 2], weight), BigDecimal::add);
        }
    }

    /**
     * The arm counts as conditional records, one triple per arm in insertion order, each count
     * divided by {@code divisor} (see {@link #toCount}).
     */
    private static long[] toConditionalRecords(Map<Arm, BigDecimal> armCounts, BigDecimal divisor) {
        long[] result = new long[armCounts.size() * IprofFormat.CONDITIONAL_RECORD_SIZE];
        int i = 0;
        for (Map.Entry<Arm, BigDecimal> entry : armCounts.entrySet()) {
            result[i++] = entry.getKey().successorBci();
            result[i++] = entry.getKey().successorIndex();
            result[i++] = toCount(entry.getValue(), divisor);
        }
        return result;
    }

    /**
     * The factor by which every count of a merged section is divided so that the counts add up to
     * at most {@link #SECTION_LIMIT}: 1 if they do already, as they do unless the weights scale
     * large counts up. Dividing every count of the section by the same factor keeps their ratios,
     * which is all that {@code --pgo} reads from the counts of one section.
     *
     * @param counts the merged scaled counts of the section, a stack sample's count taken once per
     *            frame of its stack as {@link ParsedIprofProfile} counts it
     * @return the divisor, at least 1
     */
    private static BigDecimal sectionDivisor(Stream<BigDecimal> counts) {
        BigDecimal total = counts.reduce(BigDecimal.ZERO, BigDecimal::add);
        return total.compareTo(SECTION_LIMIT) > 0 ? total.divide(SECTION_LIMIT, MathContext.DECIMAL128) : BigDecimal.ONE;
    }

    /** {@code count} times {@code weight}, exactly. */
    private static BigDecimal scale(long count, BigDecimal weight) {
        return BigDecimal.valueOf(count).multiply(weight);
    }

    /**
     * A merged scaled count divided by the {@link #sectionDivisor} of its section and rounded to
     * the nearest integer, halves up. A count that is not zero stays at least 1, so that dividing
     * cannot turn a branch arm, a receiver or a stack that training saw into one it never saw.
     * Since the section's counts add up to at most {@link #SECTION_LIMIT} after the division, every
     * count fits in a long, and so does the section's total with what the rounding adds.
     */
    private static long toCount(BigDecimal scaled, BigDecimal divisor) {
        BigDecimal count = divisor.compareTo(BigDecimal.ONE) == 0 ? scaled : scaled.divide(divisor, MathContext.DECIMAL128);
        long rounded = count.setScale(0, RoundingMode.HALF_UP).longValueExact();
        return rounded == 0 && scaled.signum() > 0 ? 1 : rounded;
    }

    /** {@code left + right}; a sum that overflows a long is a format error. */
    private static long addCounts(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException exception) {
            throw new IprofFormatException("Merged profile counts overflow a signed 64-bit integer");
        }
    }

    /**
     * Builds the merged profile from the merged tables, the counts of each section divided by its
     * {@link #sectionDivisor}.
     *
     * @return the merged profile
     */
    private ParsedIprofProfile mergedProfile() {
        Map<Integer, String> typeNamesById = new LinkedHashMap<>();
        typeIds.forEach((name, id) -> typeNamesById.put(id, name));
        List<ConditionalEntry> conditionalEntries = new ArrayList<>();
        BigDecimal conditionalDivisor = sectionDivisor(conditionalCounts.values().stream().flatMap(armCounts -> armCounts.values().stream()));
        conditionalCounts.forEach((context, armCounts) -> conditionalEntries.add(new ConditionalEntry(context, toConditionalRecords(armCounts, conditionalDivisor))));
        List<CallCountEntry> callCountEntries = new ArrayList<>();
        BigDecimal callCountDivisor = sectionDivisor(callCounts.values().stream());
        callCounts.forEach((context, count) -> callCountEntries.add(new CallCountEntry(context, toCount(count, callCountDivisor))));
        List<VirtualInvokeEntry> virtualInvokeEntries = new ArrayList<>();
        BigDecimal receiverDivisor = sectionDivisor(receiverCounts.values().stream().flatMap(typeCounts -> typeCounts.values().stream()));
        receiverCounts.forEach((context, typeCounts) -> {
            long[] records = new long[typeCounts.size() * IprofFormat.VIRTUAL_INVOKE_RECORD_SIZE];
            int i = 0;
            for (Map.Entry<Integer, BigDecimal> entry : typeCounts.entrySet()) {
                records[i++] = entry.getKey();
                records[i++] = toCount(entry.getValue(), receiverDivisor);
            }
            virtualInvokeEntries.add(new VirtualInvokeEntry(context, records));
        });
        List<SamplingEntry> samplingEntries = new ArrayList<>();
        BigDecimal samplingDivisor = sectionDivisor(Stream.of(sampleCounts, truncatedSampleCounts).flatMap(counts -> counts.entrySet().stream())
                        .map(entry -> entry.getValue().multiply(BigDecimal.valueOf(entry.getKey().size()))));
        sampleCounts.forEach((context, count) -> samplingEntries.add(new SamplingEntry(context, toCount(count, samplingDivisor))));
        truncatedSampleCounts.forEach((context, count) -> samplingEntries.add(new SamplingEntry(context, toCount(count, samplingDivisor), true)));
        long[] monitorRecords = new long[monitorCounts.size() * 2];
        int monitorIndex = 0;
        BigDecimal monitorDivisor = sectionDivisor(monitorCounts.values().stream());
        for (Map.Entry<Integer, BigDecimal> entry : monitorCounts.entrySet()) {
            monitorRecords[monitorIndex++] = entry.getKey();
            monitorRecords[monitorIndex++] = toCount(entry.getValue(), monitorDivisor);
        }
        List<MonitorEntry> monitorEntries = monitorProfilesRecorded ? List.of(new MonitorEntry(monitorRecords)) : List.of();
        return new ParsedIprofProfile(version, typeNamesById, methodsById, conditionalEntries, callCountEntries, virtualInvokeEntries, samplingEntries,
                        monitorEntries, monitorProfilesRecorded);
    }
}
