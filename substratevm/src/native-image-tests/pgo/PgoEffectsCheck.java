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
package pgoworkload;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.graalvm.collections.EconomicMap;

import jdk.graal.compiler.graphio.parsing.BinaryReader;
import jdk.graal.compiler.graphio.parsing.ModelBuilder;
import jdk.graal.compiler.graphio.parsing.StreamSource;
import jdk.graal.compiler.graphio.parsing.model.Folder;
import jdk.graal.compiler.graphio.parsing.model.FolderElement;
import jdk.graal.compiler.graphio.parsing.model.GraphDocument;
import jdk.graal.compiler.graphio.parsing.model.InputEdge;
import jdk.graal.compiler.graphio.parsing.model.InputGraph;
import jdk.graal.compiler.graphio.parsing.model.InputNode;
import jdk.graal.compiler.nodes.extended.BranchProbabilityNode;
import jdk.graal.compiler.util.json.JsonParser;
import jdk.vm.ci.code.BytecodeFrame;

/**
 * Checks what PGO did to the compiled graphs of {@link PgoWorkload}, from the graph dumps a build
 * wrote with {@code -H:Dump=:1} (the instrumented build with
 * {@code -H:Dump=:1,ProfileInstrumentation:3}) and a method filter that covers the workload. The
 * gate in {@code mx_substratevm.py} ({@code pgo_e2e_test_task}) compiles this class against the
 * compiler's graph-file reader and runs it once per checked build. Modes:
 *
 * <ul>
 * <li>{@code profiled <dumpDir> <iprof> <name>=<count>...}: every branch
 * probability the compiler marked as profiled equals what the profile file records for that
 * branch (through the same context lookup that a {@code --pgo} build performs); the profile file
 * itself records exactly the branch, switch, receiver, and call-edge counts the program reports;
 * the monomorphic interface call is guarded and then called directly or inlined; and both
 * workload switches carry their recorded distributions.</li>
 * <li>{@code profiled-receivers-disabled}, {@code profiled-switches-disabled} and
 * {@code profiled-branches-disabled}, with the same arguments: the use of one profile kind is off,
 * so that kind shows no effect while the others still show theirs.</li>
 * <li>{@code unprofiled <dumpDir>}: no branch or switch carries a profiled probability, and the
 * interface call is not devirtualized to one implementation: it stays an interface call, or the
 * inliner dispatches over every implementation.</li>
 * <li>{@code instrumented <dumpDir>}: right after the last instrumentation phase that runs before
 * the inliner, the graphs carry the counter nodes.</li>
 * </ul>
 * <p>
 * The {@code name=count} arguments are what the program printed for the training input, so the
 * profile is checked against ground truth without repeating how the workload computes them.
 */
public final class PgoEffectsCheck {
    /** Largest difference between two probabilities that still counts as equal. */
    private static final double TOLERANCE = 1e-6;
    /** The dumped {@code profileData} of an {@code IfNode}; group 1 is the profile source. */
    private static final Pattern BRANCH_PROBABILITY = Pattern.compile("^(\\w+) designatedSuccessorProbability: (\\S+)$");
    /** The dumped {@code profileData} of a switch; group 1 is the profile source. */
    private static final Pattern SWITCH_KEY_PROBABILITIES = Pattern.compile("^(\\w+) keyProbabilities: \\[(.*)\\]$");
    /** {@code pkg.Class.method(File.java:12) [bci:34]}; a frame of a node source position. */
    private static final Pattern FRAME = Pattern.compile("^(\\S+)\\(.*\\) \\[bci:(-?\\d+)\\]$");
    /** A frame of an inlined {@code area()} implementation; group 1 is the shape type. */
    private static final Pattern AREA_FRAME = Pattern.compile("^pgoworkload\\.PgoWorkload\\$(\\w+)\\.area:-?\\d+$");
    /**
     * Instrumentation runs before the inliner and later phases add and fold branches, so the
     * instrumented image is checked right after its last instrumentation phase. The gate dumps the
     * instrumentation phases at level 3 ({@code -H:Dump=:1,ProfileInstrumentation:3}).
     */
    private static final String AFTER_INSTRUMENTATION = "After phase CallCountProfileInstrumentation";
    /** The failed checks; the program exits with status 1 when any is recorded. */
    private final List<String> failures = new ArrayList<>();
    /** How many times each kind of check ran, printed so that a check that never ran is visible. */
    private final Map<String, Integer> checked = new TreeMap<>();

    /**
     * Runs the checks of one mode and exits with status 1 if any fails.
     *
     * @param args the mode, the dump directory and, for the {@code profiled} modes, the profile
     *            file and the {@code name=count} pairs the training run printed
     * @throws IOException if a dump or the profile file cannot be read
     */
    public static void main(String[] args) throws IOException {
        PgoEffectsCheck check = new PgoEffectsCheck();
        String mode = args[0];
        Map<String, InputGraph> graphs = check.loadGraphs(Path.of(args[1]), mode.equals("instrumented") ? AFTER_INSTRUMENTATION : "After high tier");
        switch (mode) {
            case "profiled" -> check.checkProfiled(args, graphs, true, true);
            case "profiled-receivers-disabled" -> check.checkProfiled(args, graphs, false, true);
            case "profiled-switches-disabled" -> check.checkProfiled(args, graphs, true, false);
            case "profiled-branches-disabled" -> check.checkBranchesDisabled(args, graphs);
            case "unprofiled" -> {
                check.checkNoProfiledControlSplits(graphs);
                check.checkDevirtualized(graphs, false);
            }
            case "instrumented" -> check.checkInstrumentation(graphs);
            case "different-graphs" -> check.checkGraphDifference(graphs, check.loadGraphs(Path.of(args[2]), "After high tier"), args[3]);
            default -> throw new IllegalArgumentException("unknown mode " + mode);
        }
        System.out.println("PGO effects (" + mode + "): checked " + check.checked);
        if (!check.failures.isEmpty()) {
            System.out.println(check.failures.size() + " check(s) failed:");
            check.failures.forEach(f -> System.out.println("  " + f));
            System.exit(1);
        }
    }

    private void fail(String message) {
        failures.add(message);
    }

    /** Records that a check of kind {@code what} ran. */
    private void count(String what) {
        checked.merge(what, 1, Integer::sum);
    }

    /** The counts the training run printed, passed by the gate as {@code name=count} arguments. */
    private static final class TrainingCounts {
        /** The printed value of each name. */
        private final Map<String, String> values = new HashMap<>();

        /**
         * Parses the {@code name=count} arguments.
         *
         * @param args the program arguments
         * @param first the index of the first {@code name=count} argument
         * @throws IllegalArgumentException if an argument has no name
         */
        private TrainingCounts(String[] args, int first) {
            for (int i = first; i < args.length; i++) {
                int separator = args[i].indexOf('=');
                if (separator <= 0) {
                    throw new IllegalArgumentException("expected name=count, got " + args[i]);
                }
                values.put(args[i].substring(0, separator), args[i].substring(separator + 1));
            }
        }

        /**
         * The value printed for {@code name}.
         *
         * @param name the printed name
         * @return the value as text
         * @throws IllegalArgumentException if the training run did not print {@code name}
         */
        private String text(String name) {
            String value = values.get(name);
            if (value == null) {
                throw new IllegalArgumentException("the training run did not print " + name + "; it printed " + values.keySet());
            }
            return value;
        }

        /**
         * The value printed for {@code name}, as a number.
         *
         * @param name the printed name
         * @return the value
         * @throws IllegalArgumentException if the training run did not print {@code name}
         * @throws NumberFormatException if the value is not a number
         */
        private long count(String name) {
            return Long.parseLong(text(name));
        }
    }

    /**
     * Checks the {@code graphs} of a build with the profile {@code args[2]}, trained on the input
     * that printed the counts in {@code args[3..]}. {@code expectReceiverEffects} and
     * {@code expectSwitchEffects} say whether the build applies receiver and switch profiles.
     */
    private void checkProfiled(String[] args, Map<String, InputGraph> graphs, boolean expectReceiverEffects, boolean expectSwitchEffects) throws IOException {
        Profile profile = Profile.read(Path.of(args[2]));
        TrainingCounts counts = new TrainingCounts(args, 3);
        checkProfiledBranches(graphs, profile);
        checkGroundTruth(profile, counts);
        checkDistributionBranches(graphs, counts);
        checkDevirtualized(graphs, expectReceiverEffects);
        if (expectSwitchEffects) {
            checkSwitch(graphs, profile);
        } else {
            checkNoProfiledSwitches(graphs);
        }
    }

    /**
     * Loads, from every hosted-compilation dump file in {@code dumpDir}, the last graph whose name
     * ends with {@code graphName}; keyed by {@code Class.method}. Records a failure if none is
     * found.
     */
    private Map<String, InputGraph> loadGraphs(Path dumpDir, String graphName) throws IOException {
        Map<String, InputGraph> result = new LinkedHashMap<>();
        try (Stream<Path> files = Files.list(dumpDir)) {
            for (Path file : files.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.startsWith("SubstrateHostedCompilation-") || !name.endsWith(".bgv")) {
                    continue;
                }
                String method = name.substring(name.indexOf('[') + 1, name.indexOf('('));
                GraphDocument document = new GraphDocument();
                try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
                    new BinaryReader(new StreamSource(in), new ModelBuilder(document, null)).parse();
                }
                List<InputGraph> graphs = new ArrayList<>();
                collect(document, graphs);
                graphs.stream().filter(g -> g.getName().endsWith(graphName)).reduce((a, b) -> b).ifPresent(g -> result.put(method, g));
            }
        }
        if (result.isEmpty()) {
            fail("no '" + graphName + "' graph dumps found in " + dumpDir);
        }
        return result;
    }

    /** Adds every graph in {@code folder} and its sub-folders to {@code out}, in dump order. */
    private static void collect(Folder folder, List<InputGraph> out) {
        for (FolderElement element : folder.getElements()) {
            if (element instanceof InputGraph graph) {
                out.add(graph);
            }
            if (element instanceof Folder sub) {
                collect(sub, out);
            }
        }
    }

    /** The simple class name of {@code node}, e.g. {@code IfNode}. */
    private static String nodeClass(InputNode node) {
        String name = String.valueOf(node.getProperties().get("class"));
        return name.substring(name.lastIndexOf('.') + 1);
    }

    /** The dumped property {@code name} of {@code node} as text, or {@code null} if absent. */
    private static String property(InputNode node, String name) {
        Object value = node.getProperties().get(name);
        return value == null ? null : String.valueOf(value);
    }

    /** The {@code relativeFrequency} of {@code node}, or NaN if the dump has none. */
    private static double frequency(InputNode node) {
        String value = property(node, "relativeFrequency");
        return value == null ? Double.NaN : Double.parseDouble(value);
    }

    /**
     * The inlining context of {@code node} as {@code Class.method:bci} frames, innermost first;
     * empty without a source position.
     */
    private static List<String> context(InputNode node) {
        String position = property(node, "nodeSourcePosition");
        if (position == null) {
            return List.of();
        }
        List<String> frames = new ArrayList<>();
        for (String line : position.split("\n")) {
            Matcher matcher = FRAME.matcher(line.trim());
            if (matcher.matches()) {
                frames.add(matcher.group(1) + ":" + matcher.group(2));
            }
        }
        return frames;
    }

    /** The bci of the innermost frame of {@code node}, or MIN_VALUE without a position. */
    private static int bci(InputNode node) {
        List<String> context = context(node);
        return context.isEmpty() ? Integer.MIN_VALUE : Integer.parseInt(context.getFirst().substring(context.getFirst().lastIndexOf(':') + 1));
    }

    private static Map<Integer, InputNode> nodesById(InputGraph graph) {
        Map<Integer, InputNode> nodes = new HashMap<>();
        for (InputNode node : graph.getNodes()) {
            nodes.put(node.getId(), node);
        }
        return nodes;
    }

    /**
     * The node that {@code from}'s edge named {@code label} (e.g. {@code trueSuccessor},
     * {@code next}) leads to in {@code graph}, looked up in {@code nodes}; {@code null} if none.
     */
    private static InputNode successor(InputGraph graph, Map<Integer, InputNode> nodes, InputNode from, String label) {
        for (InputEdge edge : graph.getEdges()) {
            if (edge.getFrom() == from.getId() && edge.getLabel().equals(label)) {
                return nodes.get(edge.getTo());
            }
        }
        return null;
    }

    /**
     * The call target node that is the {@code callTarget} input of {@code invoke} in
     * {@code graph}, looked up in {@code nodes}; {@code null} if none.
     */
    private static InputNode callTarget(InputGraph graph, Map<Integer, InputNode> nodes, InputNode invoke) {
        for (InputEdge edge : graph.getEdges()) {
            if (edge.getTo() == invoke.getId() && edge.getLabel().equals("callTarget")) {
                return nodes.get(edge.getFrom());
            }
        }
        return null;
    }

    /**
     * The parts of an iprof file the checks need, with contexts as {@code Class.method:bci} chains.
     */
    private static final class Profile {
        /**
         * The {@code conditionalProfiles} section: context chain to the records of every entry
         * with that chain, each a flat array of (successor bci, successor index, count) triples.
         */
        private final Map<List<String>, List<long[]>> conditionalProfiles = new HashMap<>();
        /** The {@code virtualInvokeProfiles} section: context chain to receiver type to count. */
        private final Map<List<String>, Map<String, Long>> virtualInvokeProfiles = new HashMap<>();
        /**
         * The {@code callCountProfiles} section: call context, callee frame first, to its count,
         * summed over entries with the same context.
         */
        private final Map<List<String>, Long> callCountProfiles = new HashMap<>();

        /**
         * Reads the sections the checks need from an iprof file, with method and type ids replaced
         * by their names.
         *
         * @param file the iprof file
         * @return the profile
         * @throws IOException if the file cannot be read
         * @throws IllegalArgumentException if a {@code callCountProfiles} entry has other than one
         *             count
         */
        @SuppressWarnings("unchecked")
        private static Profile read(Path file) throws IOException {
            EconomicMap<String, Object> root = (EconomicMap<String, Object>) new JsonParser(Files.readString(file)).parse();
            Map<Long, String> types = new HashMap<>();
            for (Object type : (List<Object>) root.get("types")) {
                EconomicMap<String, Object> entry = (EconomicMap<String, Object>) type;
                types.put(((Number) entry.get("id")).longValue(), (String) entry.get("name"));
            }
            Map<Long, String> methods = new HashMap<>();
            for (Object method : (List<Object>) root.get("methods")) {
                EconomicMap<String, Object> entry = (EconomicMap<String, Object>) method;
                List<Object> signature = (List<Object>) entry.get("signature");
                String declaring = types.get(((Number) signature.getFirst()).longValue());
                methods.put(((Number) entry.get("id")).longValue(), declaring + "." + entry.get("name"));
            }
            Profile profile = new Profile();
            for (Object record : (List<Object>) root.get("conditionalProfiles")) {
                EconomicMap<String, Object> entry = (EconomicMap<String, Object>) record;
                profile.conditionalProfiles.computeIfAbsent(context(methods, (String) entry.get("ctx")), _ -> new ArrayList<>()).add(longs(entry.get("records")));
            }
            for (Object record : (List<Object>) section(root, "virtualInvokeProfiles")) {
                EconomicMap<String, Object> entry = (EconomicMap<String, Object>) record;
                long[] pairs = longs(entry.get("records"));
                Map<String, Long> byType = new HashMap<>();
                for (int i = 0; i < pairs.length; i += 2) {
                    byType.merge(types.get(pairs[i]), pairs[i + 1], Long::sum);
                }
                profile.virtualInvokeProfiles.put(context(methods, (String) entry.get("ctx")), byType);
            }
            for (Object record : (List<Object>) section(root, "callCountProfiles")) {
                EconomicMap<String, Object> entry = (EconomicMap<String, Object>) record;
                long[] counts = longs(entry.get("records"));
                if (counts.length != 1) {
                    throw new IllegalArgumentException("callCountProfiles entry must contain exactly one count");
                }
                profile.callCountProfiles.merge(context(methods, (String) entry.get("ctx")), counts[0], Math::addExact);
            }
            return profile;
        }

        /** The section {@code name} of {@code root}, or an empty list if the file has none. */
        private static Object section(EconomicMap<String, Object> root, String name) {
            Object value = root.get(name);
            return value == null ? List.of() : value;
        }

        /**
         * Turns an iprof context {@code ctx}, {@code methodId:bci} frames joined by {@code <}, into
         * {@code Class.method:bci} frames, naming each method through {@code methods}.
         */
        private static List<String> context(Map<Long, String> methods, String ctx) {
            List<String> frames = new ArrayList<>();
            for (String frame : ctx.split("<")) {
                int colon = frame.indexOf(':');
                frames.add(methods.get(Long.parseLong(frame.substring(0, colon))) + ":" + frame.substring(colon + 1));
            }
            return frames;
        }

        /** The JSON number array {@code list} as a {@code long[]}. */
        @SuppressWarnings("unchecked")
        private static long[] longs(Object list) {
            List<Object> values = (List<Object>) list;
            long[] result = new long[values.size()];
            for (int i = 0; i < result.length; i++) {
                result[i] = ((Number) values.get(i)).longValue();
            }
            return result;
        }

        /**
         * The records a {@code --pgo} build would use for this context: the exact chain, else the
         * sum of all entries whose chain starts with the longest matching part of it, outermost
         * frames dropped first (the shortened-context fallback, {@code IprofProfilesLookup}).
         *
         * @param context the query context, innermost frame first
         * @return the records of the exact entries, or one summed record for the longest prefix
         *         that has entries; {@code null} if not even the innermost frame has one
         */
        private List<long[]> conditionalFor(List<String> context) {
            List<long[]> exact = conditionalProfiles.get(context);
            if (exact != null) {
                return exact;
            }
            for (int depth = context.size(); depth >= 1; depth--) {
                List<String> prefix = context.subList(0, depth);
                /* A record is (successor bci, successor index, count); the first two identify the arm. */
                Map<List<Long>, Long> counts = new LinkedHashMap<>();
                for (Map.Entry<List<String>, List<long[]>> entry : conditionalProfiles.entrySet()) {
                    if (entry.getKey().size() < depth || !entry.getKey().subList(0, depth).equals(prefix)) {
                        continue;
                    }
                    for (long[] records : entry.getValue()) {
                        for (int i = 0; i + 2 < records.length; i += 3) {
                            counts.merge(List.of(records[i], records[i + 1]), records[i + 2], Long::sum);
                        }
                    }
                }
                if (!counts.isEmpty()) {
                    long[] sum = new long[counts.size() * 3];
                    int i = 0;
                    for (Map.Entry<List<Long>, Long> arm : counts.entrySet()) {
                        sum[i++] = arm.getKey().get(0);
                        sum[i++] = arm.getKey().get(1);
                        sum[i++] = arm.getValue();
                    }
                    return List.of(sum);
                }
            }
            return null;
        }
    }

    /**
     * The true-successor probability a {@code --pgo} build sets from {@code records}, one record
     * of (successor bci, successor index, count) triples, on a branch whose successors start at
     * {@code trueBci} and {@code falseBci}, following
     * {@code PGOApplyProfilesPhase.aggregatedProbabilities} and its caller: each record entry gets
     * its key's share of the counts, zero shares are clamped, the last entry that names a valid
     * bytecode index gives that index its key's probability, and the successors that start at a
     * profiled index are set in order, true then false. So when both successors start at one index
     * (both entries name it), the false successor's entry is applied last and the true successor
     * gets the true key's share; when one successor has no index, the other carries the profile.
     * {@code null} when no successor starts at a profiled index.
     */
    private static Double expectedTrueProbability(long[] records, int trueBci, int falseBci) {
        int entries = records.length / 3;
        Map<Long, Long> countByKey = new HashMap<>();
        Map<Long, Integer> entriesByKey = new HashMap<>();
        long total = 0;
        for (int i = 0; i < records.length; i += 3) {
            countByKey.merge(records[i + 1], records[i + 2], Long::sum);
            entriesByKey.merge(records[i + 1], 1, Integer::sum);
            total += records[i + 2];
        }
        if (total == 0) {
            return null;
        }
        double[] shares = new double[entries];
        for (int e = 0; e < entries; e++) {
            long key = records[3 * e + 1];
            shares[e] = (double) countByKey.get(key) / (entriesByKey.get(key) * total);
        }
        clampZeros(shares);
        Map<Long, Double> byKey = new HashMap<>();
        for (int e = 0; e < entries; e++) {
            byKey.merge(records[3 * e + 1], shares[e], Double::sum);
        }
        Map<Integer, Double> byBci = new HashMap<>();
        for (int e = 0; e < entries; e++) {
            if (records[3 * e] >= 0) {
                byBci.put((int) records[3 * e], byKey.get(records[3 * e + 1]));
            }
        }
        Double result = null;
        if (byBci.containsKey(trueBci)) {
            result = byBci.get(trueBci);
        }
        if (byBci.containsKey(falseBci)) {
            result = 1 - byBci.get(falseBci);
        }
        return result;
    }

    /**
     * Clamps the zero entries of {@code probabilities} to the extremely-slow-path probability and
     * scales the others down so that the sum stays the same, as a {@code --pgo} build does.
     */
    private static void clampZeros(double[] probabilities) {
        long zeros = Arrays.stream(probabilities).filter(p -> p == 0.0).count();
        if (zeros > 0) {
            double adjustment = zeros * BranchProbabilityNode.EXTREMELY_SLOW_PATH_PROBABILITY;
            double scale = 1 / (1 - (probabilities.length - zeros) * BranchProbabilityNode.EXTREMELY_SLOW_PATH_PROBABILITY);
            for (int i = 0; i < probabilities.length; i++) {
                probabilities[i] = probabilities[i] == 0.0 ? BranchProbabilityNode.EXTREMELY_SLOW_PATH_PROBABILITY
                                : probabilities[i] - adjustment * (probabilities[i] - BranchProbabilityNode.EXTREMELY_SLOW_PATH_PROBABILITY) * scale;
            }
        }
    }

    /**
     * The probability of each successor bci that a {@code --pgo} build derives from
     * {@code records}, one switch record of (successor bci, successor index, count) triples,
     * including its clamping of zero counts; empty when all counts are zero.
     */
    private static Map<Integer, Double> expectedProbabilities(long[] records) {
        Map<Integer, Long> countByBci = new LinkedHashMap<>();
        long total = 0;
        for (int i = 0; i < records.length; i += 3) {
            countByBci.merge((int) records[i], records[i + 2], Long::sum);
            total += records[i + 2];
        }
        if (total == 0) {
            return Map.of();
        }
        final long sum = total;
        double[] probabilities = countByBci.values().stream().mapToDouble(c -> (double) c / sum).toArray();
        clampZeros(probabilities);
        Map<Integer, Double> result = new LinkedHashMap<>();
        int i = 0;
        for (Integer bci : countByBci.keySet()) {
            result.put(bci, probabilities[i++]);
        }
        return result;
    }

    /**
     * Every profiled branch probability in {@code graphs} is what {@code profile} records for that
     * branch under the context lookup of a {@code --pgo} build, assigned to the right successor,
     * and there are at least 10 such branches.
     */
    private void checkProfiledBranches(Map<String, InputGraph> graphs, Profile profile) {
        for (Map.Entry<String, InputGraph> entry : graphs.entrySet()) {
            InputGraph graph = entry.getValue();
            Map<Integer, InputNode> nodes = nodesById(graph);
            for (InputNode node : graph.getNodes()) {
                if (!nodeClass(node).equals("IfNode")) {
                    continue;
                }
                Matcher matcher = BRANCH_PROBABILITY.matcher(String.valueOf(property(node, "profileData")));
                if (!matcher.matches() || !matcher.group(1).equals("PROFILED")) {
                    continue;
                }
                double probability = Double.parseDouble(matcher.group(2));
                List<String> context = context(node);
                String where = entry.getKey() + " If " + node.getId() + " at " + context;
                List<long[]> records = profile.conditionalFor(context);
                if (records == null) {
                    fail(where + ": profiled probability " + probability + " but the profile has no conditional record for this context");
                    continue;
                }
                InputNode trueSuccessor = successor(graph, nodes, node, "trueSuccessor");
                InputNode falseSuccessor = successor(graph, nodes, node, "falseSuccessor");
                int trueBci = trueSuccessor == null ? Integer.MIN_VALUE : bci(trueSuccessor);
                int falseBci = falseSuccessor == null ? Integer.MIN_VALUE : bci(falseSuccessor);
                if (trueBci < 0 && falseBci < 0) {
                    fail(where + ": profiled probability " + probability + " on a branch whose successors have no bytecode position (" + trueBci + ", " + falseBci +
                                    "); such a branch cannot be matched to a record and must keep its prior");
                    continue;
                }
                boolean matched = false;
                List<String> candidates = new ArrayList<>();
                for (long[] record : records) {
                    Double expected = expectedTrueProbability(record, trueBci, falseBci);
                    candidates.add(Arrays.toString(record) + " -> " + expected);
                    if (expected != null && Math.abs(expected - probability) <= TOLERANCE) {
                        matched = true;
                        break;
                    }
                }
                count("profiled branches matched to the profile");
                if (!matched) {
                    fail(where + ": probability " + probability + " of successor bci " + trueBci + " matches no record " + candidates);
                }
            }
        }
        if (checked.getOrDefault("profiled branches matched to the profile", 0) < 10) {
            fail("fewer than 10 profiled branches found in the workload graphs: " + checked);
        }
    }

    /**
     * {@code profile} records exactly the branch, receiver and call-edge {@code counts} the program
     * itself reports for the training run, and its switch counts.
     */
    private void checkGroundTruth(Profile profile, TrainingCounts counts) {
        long squares = counts.count("squares");
        long triangles = counts.count("triangles");
        long circlesInMixed = counts.count("mixedCircles");
        long threadTrue = counts.count("threadTrue");
        long threadFalse = counts.count("threadFalse");
        long liveTrue = counts.count("liveTrue");
        long liveFalse = counts.count("liveFalse");
        /* The last call of parseRecord finds the end of input; every earlier one returns a record. */
        long records = counts.count("parseCalls") - 1;
        expectBranchCounts(profile, "PgoWorkload.parseRecord", 1, records, "the end-of-input check: one exit after " + records + " records");
        expectBranchCounts(profile, "PgoWorkload.mixed", squares, triangles + circlesInMixed, "squares against the other shapes");
        expectBranchCounts(profile, "PgoWorkload.mixed", triangles, circlesInMixed, "triangles against circles");
        expectReceivers(profile, List.of("PgoWorkload.areaOf", "PgoWorkload.sumAreas"), Map.of("Circle", counts.count("circles"), "Square", squares, "Triangle", triangles));
        expectReceivers(profile, List.of("PgoWorkload.areaOf", "PgoWorkload.unitAreas"), Map.of(counts.text("unitReceiver"), counts.count("unitAreaCalls")));
        expectReceivers(profile, List.of("PgoWorkload.threadedReceiver"), Map.of("Square", threadTrue + threadFalse, "Circle", liveTrue + liveFalse));
        expectCallCount(profile, "PgoWorkload.splitFields", counts.count("splitCalls"));
        expectCallCount(profile, "PgoWorkload.threadedBranch", threadTrue + threadFalse);
        expectBranchCounts(profile, "PgoWorkload.threadedBranch", threadTrue, threadFalse, "short-lived thread branch outcomes merged at thread exit");
        expectCallCount(profile, "PgoWorkload.liveSnapshotBranch", liveTrue + liveFalse);
        expectBranchCounts(profile, "PgoWorkload.liveSnapshotBranch", liveTrue, liveFalse, "live daemon-thread outcomes collected by the teardown snapshot");
        expectSwitchCounts(profile, "PgoWorkload.profiledSwitch", counts.count("switchZero"), counts.count("switchOne"), counts.count("switchTwo"));
    }

    /**
     * The {@code callCountProfiles} entries of {@code profile} whose callee frame is the entry of
     * {@code method} ({@code PgoWorkload.name}) sum to {@code expected}, over all calling contexts.
     * A context of one frame counts the entries of a compilation root, not calls, so it is skipped.
     */
    private void expectCallCount(Profile profile, String method, long expected) {
        count("recorded call-edge counts equal to the program's own counts");
        long recorded = 0;
        int entries = 0;
        for (Map.Entry<List<String>, Long> entry : profile.callCountProfiles.entrySet()) {
            if (entry.getKey().size() > 1 && entry.getKey().getFirst().startsWith("pgoworkload." + method + ":0")) {
                recorded = Math.addExact(recorded, entry.getValue());
                entries++;
            }
        }
        if (entries == 0) {
            fail("no call-count record targets " + method);
        } else if (recorded != expected) {
            fail(method + " call-count records total " + recorded + " across " + entries + " contexts, but the program made " + expected + " calls");
        }
    }

    /**
     * Some conditional record of {@code profile} whose innermost frame is in {@code method} has
     * exactly the successor counts {@code expectedCounts}, in record order.
     */
    private void expectSwitchCounts(Profile profile, String method, long... expectedCounts) {
        count("recorded switch counts equal to the program's own counts");
        long[] expected = expectedCounts.clone();
        List<String> seen = new ArrayList<>();
        for (Map.Entry<List<String>, List<long[]>> entry : profile.conditionalProfiles.entrySet()) {
            if (!entry.getKey().getFirst().contains(method + ":")) {
                continue;
            }
            for (long[] records : entry.getValue()) {
                if (records.length != expected.length * 3) {
                    continue;
                }
                long[] actual = new long[expected.length];
                for (int i = 0; i < actual.length; i++) {
                    actual[i] = records[i * 3 + 2];
                }
                seen.add(Arrays.toString(actual));
                if (Arrays.equals(actual, expected)) {
                    return;
                }
            }
        }
        fail("no switch record in " + method + " has successor counts " + Arrays.toString(expected) + "; found " + seen);
    }

    /**
     * Some two-successor record of {@code profile} whose innermost frame is in {@code method} has
     * the counts {@code first} and {@code second}, in either order; {@code description} names the
     * branch in the failure message.
     */
    private void expectBranchCounts(Profile profile, String method, long first, long second, String description) {
        count("recorded counts equal to the program's own counts");
        for (Map.Entry<List<String>, List<long[]>> entry : profile.conditionalProfiles.entrySet()) {
            if (!entry.getKey().getFirst().contains(method + ":")) {
                continue;
            }
            for (long[] record : entry.getValue()) {
                if (record.length == 6 && ((record[2] == first && record[5] == second) || (record[2] == second && record[5] == first))) {
                    return;
                }
            }
        }
        fail("no record in " + method + " has the counts {" + first + ", " + second + "} (" + description + ")");
    }

    /**
     * The receiver records of {@code profile} for the call whose context starts with the methods
     * {@code frames} (innermost first) sum, per simple type name, to {@code expected}.
     */
    private void expectReceivers(Profile profile, List<String> frames, Map<String, Long> expected) {
        count("recorded receivers equal to the program's own counts");
        /*
         * The same call can be recorded under several contexts: the method holding it may also be
         * inlined into its callers, and each expansion has its own counters. What the program
         * counted is the sum over every context that starts with the call's frames.
         */
        List<String> site = null;
        Map<String, Long> recorded = new TreeMap<>();
        for (Map.Entry<List<String>, Map<String, Long>> entry : profile.virtualInvokeProfiles.entrySet()) {
            List<String> context = entry.getKey();
            if (context.size() < frames.size()) {
                continue;
            }
            boolean matches = true;
            for (int i = 0; i < frames.size(); i++) {
                matches &= context.get(i).contains(frames.get(i) + ":");
            }
            if (!matches) {
                continue;
            }
            List<String> prefix = context.subList(0, frames.size());
            if (site == null) {
                site = List.copyOf(prefix);
            } else if (!site.equals(prefix)) {
                /* Another call in the same methods. */
                continue;
            }
            entry.getValue().forEach((type, n) -> recorded.merge(type.substring(type.lastIndexOf('$') + 1), n, Long::sum));
        }
        if (site == null) {
            fail("no receiver record for the call under " + frames);
        } else if (!recorded.equals(new TreeMap<>(expected))) {
            fail("receiver records under " + site + " sum to " + recorded + ", the program built " + expected);
        }
    }

    /**
     * In {@code graphs}, the two profiled branches of the shape distribution carry the distribution
     * the program built, on the successor the source puts the squares and triangles on, and the
     * end-of-input branch carries its one exit in {@code parseCalls}; all from the training
     * {@code counts}.
     */
    private void checkDistributionBranches(Map<String, InputGraph> graphs, TrainingCounts counts) {
        long squares = counts.count("squares");
        long triangles = counts.count("triangles");
        long circlesInMixed = counts.count("mixedCircles");
        double squareShare = (double) squares / (squares + triangles + circlesInMixed);
        double triangleShare = (double) triangles / (triangles + circlesInMixed);
        expectProfiledBranch(graphs, List.of("PgoWorkload.mixed"), squareShare, "the square share of the mixed shapes");
        expectProfiledBranch(graphs, List.of("PgoWorkload.mixed"), triangleShare, "the triangle share of the non-square mixed shapes");
        /*
         * parseRecord tests for the end of input and returns Long.MIN_VALUE, which main tests
         * again. Once parseRecord is inlined into main the two tests fold into one, at either
         * position.
         */
        expectProfiledBranch(graphs, List.of("PgoWorkload.parseRecord", "PgoWorkload.main"), 1.0 / counts.count("parseCalls"), "the end-of-input exit");
    }

    /**
     * A profiled branch of one of {@code methods} has the probability {@code expected}, in its own
     * graph in {@code graphs} or in one it was inlined into; {@code description} names the branch
     * in the failure message.
     */
    private void expectProfiledBranch(Map<String, InputGraph> graphs, List<String> methods, double expected, String description) {
        count("distribution branches with the program's own probability");
        List<String> seen = new ArrayList<>();
        for (InputGraph graph : graphs.values()) {
            for (InputNode node : graph.getNodes()) {
                if (!nodeClass(node).equals("IfNode") || context(node).isEmpty()) {
                    continue;
                }
                Matcher matcher = BRANCH_PROBABILITY.matcher(String.valueOf(property(node, "profileData")));
                String innermost = context(node).getFirst();
                if (!matcher.matches() || !matcher.group(1).equals("PROFILED") || methods.stream().noneMatch(method -> innermost.startsWith("pgoworkload." + method + ":"))) {
                    continue;
                }
                double probability = Double.parseDouble(matcher.group(2));
                seen.add(Double.toString(probability));
                if (Math.abs(probability - expected) <= TOLERANCE) {
                    return;
                }
            }
        }
        fail(methods + ": no profiled branch has probability " + expected + " (" + description + "); profiled branches: " + seen);
    }

    /**
     * With a monomorphic receiver profile the interface call in the hot loop is guarded and
     * devirtualized to the recorded implementation, which is then called directly or, at
     * {@code -O3}, inlined. Without one the recorded type is not singled out: the call stays an
     * interface call, or, at {@code -O3}, the inliner dispatches over every implementation the
     * closed-world analysis allows. {@code profiled} says which of the two {@code graphs} must
     * show.
     */
    private void checkDevirtualized(Map<String, InputGraph> graphs, boolean profiled) {
        count("devirtualization of the monomorphic interface call");
        InputGraph graph = graphs.get("PgoWorkload.unitAreas");
        if (graph == null) {
            fail("no graph for PgoWorkload.unitAreas");
            return;
        }
        Map<Integer, InputNode> nodes = nodesById(graph);
        double hotInterface = 0;
        double hotDirect = 0;
        Set<String> inlinedTypes = new TreeSet<>();
        for (InputNode node : graph.getNodes()) {
            for (String frame : context(node)) {
                Matcher implementation = AREA_FRAME.matcher(frame);
                if (implementation.matches()) {
                    inlinedTypes.add(implementation.group(1));
                }
            }
            if (!nodeClass(node).startsWith("Invoke")) {
                continue;
            }
            InputNode target = callTarget(graph, nodes, node);
            String method = target == null ? "" : String.valueOf(property(target, "targetMethod"));
            String kind = target == null ? "" : String.valueOf(property(target, "invokeKind"));
            double invokeFrequency = frequency(node);
            if ((method.endsWith("Shape.area()") || method.endsWith("Square.area()") || method.endsWith("Circle.area()")) && !Double.isFinite(invokeFrequency)) {
                fail("unitAreas: invoke " + node.getId() + " of " + method + " has no finite relativeFrequency metadata");
                continue;
            }
            if (method.endsWith("Shape.area()") && kind.endsWith("Interface")) {
                hotInterface = Math.max(hotInterface, invokeFrequency);
            } else if (method.endsWith("Square.area()") || method.endsWith("Circle.area()")) {
                hotDirect = Math.max(hotDirect, invokeFrequency);
            }
        }
        if (profiled) {
            if (hotDirect < 1000 && !inlinedTypes.contains("Square") && !inlinedTypes.contains("Circle")) {
                fail("unitAreas: the recorded receiver's area() is neither called directly in the hot loop (max frequency " + hotDirect + ") nor inlined");
            }
            if (hotInterface > 1e-3) {
                fail("unitAreas: the interface call survives on a hot path (frequency " + hotInterface + ") despite a monomorphic receiver profile");
            }
        } else {
            if (hotInterface < 1000 && !inlinedTypes.containsAll(List.of("Circle", "Square", "Triangle"))) {
                fail("unitAreas: without a receiver profile the call is neither an interface call in the hot loop (max frequency " + hotInterface +
                                ") nor a dispatch over every area() implementation (inlined: " + inlinedTypes + ")");
            }
            if (hotDirect > 0) {
                fail("unitAreas: a direct call to an area() implementation (frequency " + hotDirect + ") appeared without a receiver profile");
            }
        }
    }

    /**
     * In {@code graphs}, both workload switches carry distributions derived from their exact
     * successor counts in {@code profile}.
     */
    private void checkSwitch(Map<String, InputGraph> graphs, Profile profile) {
        checkSwitch(graphs, profile, "parseStruct");
        checkSwitch(graphs, profile, "profiledSwitch");
    }

    /**
     * Every profiled {@code IntegerSwitchNode} of {@code method} in {@code graphs} has the
     * successor probabilities of one of its records in {@code profile}, and at least one does.
     * Copies whose unreachable keys were removed after the profile was applied are counted but not
     * compared.
     */
    private void checkSwitch(Map<String, InputGraph> graphs, Profile profile, String method) {
        count("profiled switch distributions");
        int matchedSwitches = 0;
        for (Map.Entry<String, InputGraph> graphEntry : graphs.entrySet()) {
            Map<Integer, InputNode> graphNodes = nodesById(graphEntry.getValue());
            for (InputNode node : graphEntry.getValue().getNodes()) {
                if (!nodeClass(node).equals("IntegerSwitchNode")) {
                    continue;
                }
                List<String> context = context(node);
                if (context.isEmpty() || !context.getFirst().startsWith("pgoworkload.PgoWorkload." + method + ":")) {
                    continue;
                }
                Matcher matcher = SWITCH_KEY_PROBABILITIES.matcher(String.valueOf(property(node, "profileData")));
                if (!matcher.matches() || !matcher.group(1).equals("PROFILED")) {
                    continue;
                }
                double[] keys = Arrays.stream(matcher.group(2).split(",\\s*")).mapToDouble(Double::parseDouble).toArray();
                List<long[]> records = profile.conditionalFor(context);
                if (records == null) {
                    fail(method + " switch " + node.getId() + " in " + graphEntry.getKey() + " is profiled but has no record at " + context);
                    continue;
                }
                /*
                 * The record counts per successor; the switch distributes a successor's share
                 * over the keys that lead to it. The dump must list the successor probabilities,
                 * and they must equal the record's shares.
                 */
                Map<Integer, Double> successors = successorProbabilities(graphEntry.getValue(), node, graphNodes);
                if (successors == null) {
                    fail(method + " switch " + node.getId() + " in " + graphEntry.getKey() + " has no successor-probability cache for target-mapped validation");
                    continue;
                }
                boolean matched = false;
                boolean pruned = false;
                for (long[] record : records) {
                    Map<Integer, Double> expected = expectedProbabilities(record);
                    matched |= sameDistribution(successors, expected);
                    pruned |= successors.size() < expected.size() && expected.keySet().containsAll(successors.keySet());
                }
                if (!matched && pruned) {
                    /*
                     * A copy, for example in an unrolled loop, in which keys that cannot occur
                     * there were removed after the profile was applied; the remaining keys keep
                     * their shares, renormalized, so the distribution is no longer the record's.
                     */
                    count("profiled switch copies with unreachable keys removed");
                    continue;
                }
                matchedSwitches++;
                if (!matched) {
                    fail(method + " switch " + node.getId() + " in " + graphEntry.getKey() + ": key probabilities " + Arrays.toString(keys) + " (successors by bci " +
                                    successors + ") do not match the record " + records.stream().map(Arrays::toString).toList());
                }
            }
        }
        if (matchedSwitches == 0) {
            fail(method + ": no switch carries a profiled distribution");
        }
    }

    /**
     * With {@code -H:-PGOUseSwitchProfiles}: {@code graphs} contain a switch of both workload
     * switch methods, and none carries a profiled distribution.
     */
    private void checkNoProfiledSwitches(Map<String, InputGraph> graphs) {
        count("disabled switch profiles leave switch distributions unprofiled");
        Map<String, Boolean> found = new HashMap<>();
        found.put("parseStruct", false);
        found.put("profiledSwitch", false);
        for (Map.Entry<String, InputGraph> graphEntry : graphs.entrySet()) {
            for (InputNode node : graphEntry.getValue().getNodes()) {
                if (!nodeClass(node).equals("IntegerSwitchNode") || context(node).isEmpty()) {
                    continue;
                }
                for (String method : found.keySet()) {
                    if (!context(node).getFirst().startsWith("pgoworkload.PgoWorkload." + method + ":")) {
                        continue;
                    }
                    found.put(method, true);
                    String data = property(node, "profileData");
                    if (data != null && data.startsWith("PROFILED")) {
                        fail(method + " switch " + node.getId() + " in " + graphEntry.getKey() + " is profiled although switch consumption is disabled: " + data);
                    }
                }
            }
        }
        found.forEach((method, present) -> {
            if (!present) {
                fail(method + ": no switch found while checking disabled switch consumption");
            }
        });
    }

    /**
     * Successor bytecode index to probability for the switch {@code node} of {@code graph}, from
     * its dumped cache {@code (id|Name,probability)}, with successors looked up in {@code nodes}.
     * The cache can keep entries for successors the switch had before it was copied or simplified;
     * only the switch's current successors count. {@code null} when the dump has no cache, a
     * current successor has no bytecode position, two successors at one bytecode index have
     * different probabilities, or no successor is left.
     */
    private static Map<Integer, Double> successorProbabilities(InputGraph graph, InputNode node, Map<Integer, InputNode> nodes) {
        String cache = property(node, "successorProbabilityCache");
        if (cache == null) {
            return null;
        }
        Set<Integer> current = new HashSet<>();
        for (InputEdge edge : graph.getEdges()) {
            if (edge.getFrom() == node.getId() && edge.getLabel().equals("successors")) {
                current.add(edge.getTo());
            }
        }
        Map<Integer, Double> byBci = new TreeMap<>();
        Matcher matcher = Pattern.compile("\\((\\d+)\\|[^,]*,([0-9.Ee+-]+)\\)").matcher(cache);
        while (matcher.find()) {
            int successorId = Integer.parseInt(matcher.group(1));
            if (!current.contains(successorId)) {
                continue;
            }
            InputNode successor = nodes.get(successorId);
            int successorBci = successor == null ? Integer.MIN_VALUE : bci(successor);
            double probability = Double.parseDouble(matcher.group(2));
            Double previous = successorBci < 0 ? null : byBci.putIfAbsent(successorBci, probability);
            if (successorBci < 0 || previous != null && Math.abs(previous - probability) > TOLERANCE) {
                return null;
            }
        }
        return byBci.isEmpty() ? null : byBci;
    }

    /** Whether {@code actual} and {@code expected} have the same keys and equal probabilities. */
    private static boolean sameDistribution(Map<Integer, Double> actual, Map<Integer, Double> expected) {
        if (!actual.keySet().equals(expected.keySet())) {
            return false;
        }
        for (Map.Entry<Integer, Double> entry : expected.entrySet()) {
            if (Math.abs(actual.get(entry.getKey()) - entry.getValue()) > TOLERANCE) {
                return false;
            }
        }
        return true;
    }

    /**
     * Fails unless at least one method has a different final high-tier graph in {@code left} than
     * in {@code right}, compared by {@link #graphSignature}.
     */
    private void checkGraphDifference(Map<String, InputGraph> left, Map<String, InputGraph> right, String description) {
        count("enabled and disabled compiler artifacts differ");
        List<String> different = new ArrayList<>();
        for (String method : left.keySet()) {
            InputGraph rightGraph = right.get(method);
            if (rightGraph != null && !graphSignature(left.get(method)).equals(graphSignature(rightGraph))) {
                different.add(method);
            }
        }
        if (different.isEmpty()) {
            fail(description + ": enabled and disabled final high-tier graphs are identical");
        }
    }

    /**
     * The node classes of {@code graph} with their counts; invokes also by target, and reads by
     * field, location and frequency.
     */
    private static Map<String, Integer> graphSignature(InputGraph graph) {
        Map<Integer, InputNode> nodes = nodesById(graph);
        Map<String, Integer> signature = new TreeMap<>();
        for (InputNode node : graph.getNodes()) {
            String element = nodeClass(node);
            if (element.startsWith("Invoke")) {
                InputNode target = callTarget(graph, nodes, node);
                element += ":" + (target == null ? "<unknown>" : property(target, "invokeKind") + ":" + property(target, "targetMethod"));
            } else if (element.contains("Read") || element.contains("LoadField")) {
                element += ":" + property(node, "field") + ":" + property(node, "locationIdentity") + ":" + property(node, "relativeFrequency");
            }
            signature.merge(element, 1, Integer::sum);
        }
        return signature;
    }

    /**
     * With {@code -H:-PGOUseBranchProfiles} no {@code IfNode} in {@code graphs} carries a profiled
     * probability, while the same build still applies the switch and receiver profiles of the
     * profile file {@code args[2]}.
     */
    private void checkBranchesDisabled(String[] args, Map<String, InputGraph> graphs) throws IOException {
        Profile profile = Profile.read(Path.of(args[2]));
        count("builds without profiled IfNode probabilities");
        int ifNodes = 0;
        for (Map.Entry<String, InputGraph> entry : graphs.entrySet()) {
            for (InputNode node : entry.getValue().getNodes()) {
                if (!nodeClass(node).equals("IfNode")) {
                    continue;
                }
                ifNodes++;
                String data = property(node, "profileData");
                if (data != null && data.startsWith("PROFILED")) {
                    fail(entry.getKey() + " If " + node.getId() + " at " + context(node) + " carries a profiled probability although branch profiles are off: " + data);
                }
            }
        }
        if (ifNodes < 10 || !hasCodeOf(graphs, "PgoWorkload.mixed")) {
            fail("branch-profile check inspected only " + ifNodes + " IfNodes or lacked the mixed graph");
        }
        checkDevirtualized(graphs, true);
        checkSwitch(graphs, profile);
    }

    /**
     * In a build without a profile, no node in {@code graphs} carries a profiled probability; the
     * graphs must hold at least 10 branches and switches and the code of {@code mixed} and
     * {@code parseRecord}.
     */
    private void checkNoProfiledControlSplits(Map<String, InputGraph> graphs) {
        count("unprofiled graphs without profiled branches");
        int controlSplits = 0;
        for (Map.Entry<String, InputGraph> entry : graphs.entrySet()) {
            for (InputNode node : entry.getValue().getNodes()) {
                if (nodeClass(node).equals("IfNode") || nodeClass(node).equals("IntegerSwitchNode")) {
                    controlSplits++;
                }
                String data = property(node, "profileData");
                if (data != null && data.startsWith("PROFILED")) {
                    fail(entry.getKey() + " node " + node.getId() + " carries a profiled probability in a build without a profile: " + data);
                }
            }
        }
        if (controlSplits < 10 || !hasCodeOf(graphs, "PgoWorkload.mixed") || !hasCodeOf(graphs, "PgoWorkload.parseRecord")) {
            fail("unprofiled check inspected only " + controlSplits + " control splits or lacked named workload graphs");
        }
    }

    /** Whether {@code method} was compiled, as its own graph in {@code graphs} or inlined. */
    private static boolean hasCodeOf(Map<String, InputGraph> graphs, String method) {
        if (graphs.containsKey(method)) {
            return true;
        }
        for (InputGraph graph : graphs.values()) {
            for (InputNode node : graph.getNodes()) {
                for (String frame : context(node)) {
                    if (frame.startsWith("pgoworkload." + method + ":")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Right after the instrumentation phases, before the inliner: every branch the producer selects
     * owns a counter at the start of each successor and no other branch has one, every indirect
     * call has one receiver counter, and every graph has at least as many call-count counters as
     * direct calls. The producer selects a branch as
     * {@code ProfilingUtilities.relevantConditionalSitesFromGraph} does: not an implicit-exception
     * check, and every frame of its position has a bytecode index. Checks every workload graph in
     * {@code graphs}, and at least 20 branch counters in total.
     */
    private void checkInstrumentation(Map<String, InputGraph> graphs) {
        int counters = 0;
        for (Map.Entry<String, InputGraph> entry : graphs.entrySet()) {
            if (!entry.getKey().startsWith("PgoWorkload")) {
                /*
                 * A Native Image runtime root, dumped because the optimized build inlines main into it; the
                 * producer skips such roots.
                 */
                continue;
            }
            InputGraph graph = entry.getValue();
            Map<Integer, InputNode> nodes = nodesById(graph);
            int branchCounters = 0;
            int siteBranches = 0;
            int receiverCounters = 0;
            int callCounters = 0;
            int indirectInvokes = 0;
            int directInvokes = 0;
            for (InputNode node : graph.getNodes()) {
                switch (nodeClass(node)) {
                    case "BranchProfileCounterNode" -> branchCounters++;
                    case "IfNode" -> {
                        InputNode trueNext = next(graph, nodes, successor(graph, nodes, node, "trueSuccessor"));
                        InputNode falseNext = next(graph, nodes, successor(graph, nodes, node, "falseSuccessor"));
                        boolean counted = isClass(trueNext, "BranchProfileCounterNode") && isClass(falseNext, "BranchProfileCounterNode");
                        boolean site = !isClass(trueNext, "BytecodeExceptionNode") && !isClass(falseNext, "BytecodeExceptionNode") && hasBytecodePositions(node);
                        if (site) {
                            siteBranches++;
                        }
                        if (site != counted) {
                            fail(entry.getKey() + " If " + node.getId() + " at " + context(node) + (site ? ": a profile site without a counter on both successors"
                                            : ": a counter on a branch the producer does not select"));
                        }
                    }
                    case "TypeProfileCounterNode" -> {
                        if (!Boolean.parseBoolean(property(node, "monitorProfile"))) {
                            receiverCounters++;
                        }
                    }
                    case "CallCountProfileCounterNode" -> callCounters++;
                    case "InvokeNode", "InvokeWithExceptionNode" -> {
                        InputNode target = callTarget(graph, nodes, node);
                        String kind = target == null ? "" : String.valueOf(property(target, "invokeKind"));
                        if (kind.endsWith("Interface") || kind.endsWith("Virtual")) {
                            indirectInvokes++;
                        } else {
                            directInvokes++;
                        }
                    }
                    default -> {
                    }
                }
            }
            counters += branchCounters;
            if (branchCounters != 2 * siteBranches) {
                fail(entry.getKey() + ": " + siteBranches + " profile-site branches but " + branchCounters + " branch counters; every site owns one per successor");
            }
            if (receiverCounters != indirectInvokes) {
                fail(entry.getKey() + ": " + indirectInvokes + " indirect calls but " + receiverCounters + " receiver counters");
            }
            if (callCounters < directInvokes) {
                fail(entry.getKey() + ": " + directInvokes + " direct calls but only " + callCounters + " call-count counters");
            }
            count("instrumented graphs");
        }
        if (counters < 20) {
            fail("only " + counters + " branch counters in all workload graphs");
        }
    }

    /** The {@code next} node of {@code node} in {@code graph}; {@code null} if either is absent. */
    private static InputNode next(InputGraph graph, Map<Integer, InputNode> nodes, InputNode node) {
        return node == null ? null : successor(graph, nodes, node, "next");
    }

    /** Whether {@code node} is present and its class has the simple name {@code simpleName}. */
    private static boolean isClass(InputNode node, String simpleName) {
        return node != null && nodeClass(node).equals(simpleName);
    }

    /**
     * Whether {@code node} has a source position in which no frame has
     * {@link BytecodeFrame#UNKNOWN_BCI} or {@link BytecodeFrame#INVALID_FRAMESTATE_BCI}; the
     * producer skips a branch with such a frame.
     */
    private static boolean hasBytecodePositions(InputNode node) {
        List<String> context = context(node);
        String unknown = String.valueOf(BytecodeFrame.UNKNOWN_BCI);
        String invalid = String.valueOf(BytecodeFrame.INVALID_FRAMESTATE_BCI);
        return !context.isEmpty() && context.stream().map(frame -> frame.substring(frame.lastIndexOf(':') + 1)).noneMatch(bci -> bci.equals(unknown) || bci.equals(invalid));
    }
}
