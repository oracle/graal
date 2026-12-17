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
package com.oracle.svm.hosted.pgo.profiles;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.ObjIntConsumer;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;

import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.svm.hosted.cai.PrefixTree;
import com.oracle.svm.hosted.meta.HostedMethod;

import jdk.graal.compiler.graph.NodeSourcePosition;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.vm.ci.meta.ResolvedJavaMethod;

/**
 * Method-rooted view of the {@code samplingProfiles} stacks.
 * <p>
 * {@link PrefixTree} organizes samples as a calling-context tree whose entry points are the
 * outermost frames, and hands the inliner a {@code PrefixTree.Cursor} for each compilation root.
 * Selecting compilation roots per calling context is not available here, so every method that
 * appears in a sampled stack becomes its own entry point: for each stack and each frame in it, the
 * suffix starting at that frame is added to the tree rooted at that frame's method. The resulting
 * per-method tree merges all contexts the method was seen in, which is what a context-insensitive
 * compilation unit needs (callee hotness relative to the compilation root, and which callees were
 * observed at an indirect call) while remaining context-sensitive below the root.
 * <p>
 * Self time is the share of non-idle samples whose innermost frame is in the method; a method is a
 * hot caller if it appears anywhere in a sampled stack that does not end in an idle leaf.
 * <p>
 * A stack's innermost frame is the innermost inlined frame of the training build, so the self time of
 * a method does not include the time in callees that were inlined into it there, and a root whose hot
 * loop is an inlined library call reads as cold. A compilation unit's time is therefore measured
 * per unit by {@link #unitSelfTimeShare}, which counts the samples inside the code that the
 * consuming build inlined into the unit.
 */
public final class SamplingHotness {

    /**
     * Leaf frames that consume no processor time. A sampler that walks every thread also samples
     * threads parked in these, and a thread that waits for the whole run is sampled as often as one
     * that works. Leaving those samples in the denominator lowers every method's reported self
     * time, which is the signal the compiler uses to decide what counts as globally hot code, so
     * they are excluded. The blocking primitives are matched by declaring class as well as name, so
     * an application method that happens to be called {@code sleep} still counts.
     */
    private static final Set<String> IDLE_LEAF_CLASSES = Set.of(
                    "com.oracle.svm.core.thread.PlatformThreads",
                    "com.oracle.svm.core.thread.JavaThreads",
                    "java.lang.Object",
                    "java.lang.Thread",
                    "jdk.internal.misc.Unsafe",
                    "sun.misc.Unsafe",
                    "java.util.concurrent.locks.LockSupport");
    /** Names of the idle leaf methods in {@link #IDLE_LEAF_CLASSES}. */
    private static final Set<String> IDLE_LEAF_METHODS = Set.of("sleep", "sleep0", "sleepNanos", "sleepNanos0", "beforeSleep", "afterSleep",
                    "park", "park0", "parkNanos", "parkUntil", "parkCurrentPlatformOrCarrierThread", "wait", "wait0", "onSpinWait", "yield", "yield0");
    /** One entry point per sampled method, with every non-idle stack suffix that starts in it. */
    private final PrefixTree methodRootedTree;
    /** Non-idle samples per innermost method. */
    private final Map<AnalysisMethod, Long> selfSamples;
    /** Non-idle samples with the method anywhere on the stack, counted once per sample. */
    private final Map<AnalysisMethod, Long> inclusiveSamples;
    /** Samples whose innermost frame is not an idle leaf. */
    private final long nonIdleSamples;
    /** Samples whose innermost frame is an idle leaf; they count toward no method. */
    private final long idleSamples;
    /** Samples of stacks that continue beyond their outermost frame, which is not an entry point for them. */
    private final long truncatedStackSamples;
    /** The compilation roots that {@link #cursorFor} was asked about that have samples. */
    private final Set<AnalysisMethod> sampledRoots = ConcurrentHashMap.newKeySet();
    /** The compilation roots that {@link #cursorFor} was asked about that have no samples. */
    private final Set<AnalysisMethod> unsampledRoots = ConcurrentHashMap.newKeySet();
    /** The compilation roots whose {@link #unitSelfTimeShare} is larger than their {@link #selfTimeShare}. */
    private final Set<AnalysisMethod> raisedRoots = ConcurrentHashMap.newKeySet();

    /**
     * Builds the method-rooted trees and the self-time counts.
     *
     * @param stackSamples the resolved {@code samplingProfiles}: each stack, with the outermost
     *            frame at its head, mapped to its sample count
     */
    public SamplingHotness(Map<NodeSourcePosition, Long> stackSamples) {
        this(stackSamples, Map.of());
    }

    /**
     * Builds the method-rooted trees and the self-time counts. The outermost frame of a stack that
     * continues beyond it is not an entry point of that stack: the stack is added only under the
     * methods of its inner frames. The samples still count toward the self and inclusive times.
     *
     * @param stackSamples the resolved {@code samplingProfiles}: each stack, with the outermost
     *            frame at its head, mapped to its sample count
     * @param truncatedStackSamples of those samples, the ones of stacks that continue beyond their
     *            outermost frame, by stack
     */
    public SamplingHotness(Map<NodeSourcePosition, Long> stackSamples, Map<NodeSourcePosition, Long> truncatedStackSamples) {
        Map<List<NodeSourcePosition>, Long> stacks = new HashMap<>();
        Map<List<NodeSourcePosition>, Long> truncatedStacks = new HashMap<>();
        for (Map.Entry<NodeSourcePosition, Long> entry : truncatedStackSamples.entrySet()) {
            List<NodeSourcePosition> outermostFirst = new ArrayList<>();
            for (NodeSourcePosition position : entry.getKey()) {
                outermostFirst.add(position);
            }
            truncatedStacks.merge(List.copyOf(outermostFirst), entry.getValue(), Long::sum);
        }
        for (Map.Entry<NodeSourcePosition, Long> entry : stackSamples.entrySet()) {
            List<NodeSourcePosition> outermostFirst = new ArrayList<>();
            /*
             * The resolver builds each stack as a chain whose head is the outermost frame, so this
             * loop, which follows getCaller(), goes from the outermost frame inward.
             */
            for (NodeSourcePosition position : entry.getKey()) {
                outermostFirst.add(position);
            }
            stacks.put(List.copyOf(outermostFirst), entry.getValue());
        }

        SampleAccounting<AnalysisMethod> accounting = accountSamples(stacks, frame -> (AnalysisMethod) frame.getMethod(), SamplingHotness::isIdle);
        selfSamples = accounting.selfSamples();
        inclusiveSamples = accounting.inclusiveSamples();
        nonIdleSamples = accounting.nonIdleSamples();
        idleSamples = accounting.idleSamples();

        Map<NodeSourcePosition, Long> suffixes = new HashMap<>();
        long truncatedSamples = 0;
        for (Map.Entry<List<NodeSourcePosition>, Long> entry : stacks.entrySet()) {
            List<NodeSourcePosition> outermostFirst = entry.getKey();
            if (isIdle(outermostFirst.getLast())) {
                continue;
            }
            long count = entry.getValue();
            long truncatedCount = Math.min(truncatedStacks.getOrDefault(outermostFirst, 0L), count);
            truncatedSamples += truncatedCount;
            /*
             * Every frame's suffix (that frame down to the leaf) is a stack rooted at that frame, so
             * the stack's count is added once per frame; ParsedIprofProfile makes sure such sums fit.
             * The chain of a suffix links its first frame to the suffix of the next frame, so each
             * suffix is one new position on top of the next one.
             */
            SamplingHotness.<NodeSourcePosition, NodeSourcePosition> forEachSuffix(outermostFirst, (frame, inner) -> new NodeSourcePosition(inner, frame.getMethod(), frame.getBCI()), (suffix,
                            start) -> {
                long weight = suffixWeight(start, count, truncatedCount);
                if (weight != 0) {
                    suffixes.merge(suffix, weight, Long::sum);
                }
            });
        }
        this.truncatedStackSamples = truncatedSamples;
        methodRootedTree = new PrefixTree(suffixes);
    }

    /**
     * Result of {@link #accountSamples}.
     *
     * @param <M> the method type
     * @param selfSamples non-idle samples per innermost method
     * @param inclusiveSamples non-idle samples per method anywhere on the stack, counted once per
     *            sample
     * @param nonIdleSamples samples whose innermost frame is not an idle leaf
     * @param idleSamples samples whose innermost frame is an idle leaf
     */
    record SampleAccounting<M>(Map<M, Long> selfSamples, Map<M, Long> inclusiveSamples, long nonIdleSamples, long idleSamples) {
    }

    /**
     * Counts the samples of each innermost method, apart from idle ones. Generic in the frame type
     * so that tests can use plain strings.
     *
     * @param <F> the frame type
     * @param <M> the method type
     * @param stackSamples sampled stacks, each ordered outermost frame to leaf, with their counts
     * @param method gives the method of a frame
     * @param idleLeaf tells whether a leaf frame is idle
     * @return the counts
     * @throws IllegalArgumentException if a stack is empty
     */
    static <F, M> SampleAccounting<M> accountSamples(Map<List<F>, Long> stackSamples, Function<F, M> method, Predicate<F> idleLeaf) {
        Map<M, Long> self = new HashMap<>();
        Map<M, Long> inclusive = new HashMap<>();
        long nonIdle = 0;
        long idle = 0;
        for (Map.Entry<List<F>, Long> entry : stackSamples.entrySet()) {
            List<F> stack = entry.getKey();
            if (stack.isEmpty()) {
                throw new IllegalArgumentException("Sampled stack must not be empty");
            }
            long count = entry.getValue();
            F leaf = stack.getLast();
            if (idleLeaf.test(leaf)) {
                idle += count;
                continue;
            }
            nonIdle += count;
            self.merge(method.apply(leaf), count, Long::sum);
            Set<M> onStack = new HashSet<>();
            for (F frame : stack) {
                M frameMethod = method.apply(frame);
                if (onStack.add(frameMethod)) {
                    inclusive.merge(frameMethod, count, Long::sum);
                }
            }
        }
        return new SampleAccounting<>(Map.copyOf(self), Map.copyOf(inclusive), nonIdle, idle);
    }

    /**
     * Builds every suffix of a sampled stack, one per frame, so a method that recurs gets one per
     * occurrence. The suffixes are built in one pass from the leaf outward, each from its first
     * frame and the suffix that starts at the next frame, so a stack of {@code n} frames costs
     * {@code n} links instead of {@code n * (n + 1) / 2}.
     *
     * @param <F> the frame type
     * @param <S> the suffix type
     * @param outermostFirst the stack, outermost frame first
     * @param link makes the suffix that starts at a frame from that frame and the suffix that starts
     *            at the next frame, {@code null} for the leaf
     * @param suffixConsumer receives each suffix with the index of its first frame, the leaf alone
     *            first and the whole stack last
     */
    static <F, S> void forEachSuffix(List<F> outermostFirst, BiFunction<F, S, S> link, ObjIntConsumer<S> suffixConsumer) {
        S suffix = null;
        for (int start = outermostFirst.size() - 1; start >= 0; start--) {
            suffix = link.apply(outermostFirst.get(start), suffix);
            suffixConsumer.accept(suffix, start);
        }
    }

    /**
     * The samples that a stack adds to the suffix that starts at frame {@code start}. Only the
     * samples of complete stacks start at the outermost frame, because that frame is not an entry
     * point of a stack that continues beyond it.
     *
     * @param start the index of the suffix's first frame in the stack, outermost frame first
     * @param count the samples of the stack
     * @param truncatedCount of those, the samples of the stack as it continues beyond its outermost frame
     * @return the samples that the suffix gets
     */
    static long suffixWeight(int start, long count, long truncatedCount) {
        return start == 0 ? count - truncatedCount : count;
    }

    /**
     * Cursor for a compilation unit rooted at {@code method}. The inlining provider asks once per
     * decision, so the root is recorded in a set.
     *
     * @param method the compilation root
     * @return the root of the method's tree, or {@code null} if the method was never sampled
     */
    PrefixTree.Cursor cursorFor(HostedMethod method) {
        PrefixTree.Node node = methodRootedTree.entryPoints().get(method.getWrapped());
        (node == null ? unsampledRoots : sampledRoots).add(method.getWrapped());
        return node;
    }

    /**
     * Whether {@code method} is on a non-idle sampled stack.
     *
     * @param method the method
     * @return {@code true} if the method has a tree
     */
    public boolean isSampled(HostedMethod method) {
        return methodRootedTree.hasMethod(method);
    }

    /**
     * Inclusive time of {@code method}: the share of busy processor time spent in the method or in
     * its callees.
     *
     * @param method the method
     * @return the fraction in [0, 1] of all non-idle samples that have the method somewhere on
     *         their stack
     */
    public double inclusiveTimeShare(HostedMethod method) {
        if (nonIdleSamples == 0) {
            return 0.0;
        }
        return (double) inclusiveSamples.getOrDefault(method.getWrapped(), 0L) / nonIdleSamples;
    }

    /**
     * Self time of {@code method}.
     *
     * @param method the method
     * @return the fraction in [0, 1] of all non-idle samples whose innermost frame lies in it
     */
    public double selfTimeShare(HostedMethod method) {
        if (nonIdleSamples == 0) {
            return 0.0;
        }
        return (double) selfSamples.getOrDefault(method.getWrapped(), 0L) / nonIdleSamples;
    }

    /**
     * Self time of a compilation unit: the share of non-idle samples that are inside the unit's own
     * code or inside a callee that the unit inlines. {@link #selfTimeShare} counts only the samples
     * whose innermost frame is in {@code root}, and the training build may have inlined the hot callee
     * into {@code root}, in which case the frame of {@code root} is not the innermost one.
     * <p>
     * A sample counts if its stack has a frame of {@code root} such that every frame inside it, down
     * to the innermost, is in a method of {@code unitMethods} or is {@code root}. A callee that is
     * inlined at one call site of the unit and called at another counts at both, so the share is an
     * upper bound of the unit's own time, and it is at most 1.
     *
     * @param root the compilation root
     * @param unitMethods the methods inlined into the root's graph, such as
     *            {@link StructuredGraph#getInlinedMethods()}
     * @return the fraction in [0, 1] of all non-idle samples spent in the unit, 0 if the root was
     *         never sampled
     */
    public double unitSelfTimeShare(HostedMethod root, Collection<? extends ResolvedJavaMethod> unitMethods) {
        if (nonIdleSamples == 0) {
            return 0.0;
        }
        PrefixTree.Node tree = methodRootedTree.entryPoints().get(root.getWrapped());
        if (tree == null) {
            return 0.0;
        }
        Set<AnalysisMethod> unit = new HashSet<>();
        unit.add(root.getWrapped());
        for (ResolvedJavaMethod method : unitMethods) {
            if (method instanceof HostedMethod hosted) {
                unit.add(hosted.getWrapped());
            } else if (method instanceof AnalysisMethod analysis) {
                unit.add(analysis);
            }
        }
        long samples = samplesInUnit(tree, PrefixTree.Node::getMethod, node -> node.getChildren().values().stream().flatMap(List::stream).toList(), PrefixTree.Node::getCount, unit::contains);
        double share = Math.min(1.0, (double) samples / nonIdleSamples);
        if (share > selfTimeShare(root)) {
            raisedRoots.add(root.getWrapped());
        }
        return share;
    }

    /**
     * Adds up the samples of the nodes of a method-rooted tree that are reachable from the root
     * through methods of the unit only. A node's count is the samples whose innermost frame is the
     * node.
     *
     * @param <N> the node type
     * @param <M> the method type
     * @param root the entry point of the compilation root, which is always counted
     * @param methodOf gives the method of a node
     * @param childrenOf gives the callees of a node
     * @param countOf gives the samples that end in a node
     * @param inUnit tells whether a method is inlined into the unit
     * @return the samples in the unit
     */
    static <N, M> long samplesInUnit(N root, Function<N, M> methodOf, Function<N, List<N>> childrenOf, ToLongFunction<N> countOf, Predicate<M> inUnit) {
        long samples = 0;
        Deque<N> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            N node = pending.pop();
            samples += countOf.applyAsLong(node);
            for (N child : childrenOf.apply(node)) {
                if (inUnit.test(methodOf.apply(child))) {
                    pending.push(child);
                }
            }
        }
        return samples;
    }

    /** Whether the method of {@code leaf} is one of the idle leaf methods. */
    private static boolean isIdle(NodeSourcePosition leaf) {
        ResolvedJavaMethod method = leaf.getMethod();
        return isIdleLeaf(method.getDeclaringClass().toJavaName(), method.getName());
    }

    /**
     * Whether a leaf frame in the method {@code methodName} of the class {@code declaringClass} is
     * idle, so that its sample is discarded.
     *
     * @param declaringClass the Java name of the declaring class, such as {@code java.lang.Thread}
     * @param methodName the name of the method
     * @return whether the sampled thread was parked or waiting
     */
    public static boolean isIdleLeaf(String declaringClass, String methodName) {
        return IDLE_LEAF_METHODS.contains(methodName) && IDLE_LEAF_CLASSES.contains(declaringClass);
    }

    /**
     * Samples discarded because the sampled thread was parked in a method that uses no processor
     * time.
     *
     * @return the number of idle samples
     */
    public long idleSamples() {
        return idleSamples;
    }

    /**
     * Non-idle samples of stacks that continue beyond their outermost frame.
     *
     * @return the number of such samples
     */
    public long truncatedStackSamples() {
        return truncatedStackSamples;
    }

    /**
     * Samples that count toward self time.
     *
     * @return the number of non-idle samples
     */
    public long nonIdleSamples() {
        return nonIdleSamples;
    }

    /**
     * Methods on non-idle sampled stacks.
     *
     * @return the number of method-rooted trees
     */
    public int sampledMethodCount() {
        return methodRootedTree.entryPoints().size();
    }

    /**
     * Compilation roots the inliner asked about that have stack samples.
     *
     * @return the number of distinct such roots
     */
    public int sampledRootCount() {
        return sampledRoots.size();
    }

    /**
     * Compilation roots whose unit self time counted inlined callees and so exceeds their self time.
     *
     * @return the number of distinct such roots
     */
    public int raisedRootCount() {
        return raisedRoots.size();
    }

    /**
     * Compilation roots the inliner asked about that have no stack samples.
     *
     * @return the number of distinct such roots
     */
    public int unsampledRootCount() {
        return unsampledRoots.size();
    }

    /**
     * The self time that the provider gives a graph. Without non-idle samples, as for a profile of
     * call counts only, the self time of every unit is unknown, not 0: the phases skip optimizing a
     * unit whose self time is known to be small, which must not happen to every unit then.
     *
     * @param enabled whether {@code PGOSamplingSelfTime} is on
     * @param nonIdleSamples the non-idle samples of the profile
     * @param share gives the unit's share of those samples
     * @return the share, or
     *         {@link jdk.graal.compiler.nodes.StructuredGraph.GlobalProfileProvider#GLOBAL_PROFILE_PROVIDER_DISABLED}
     *         if it is unknown
     */
    static double globalSelfTime(boolean enabled, long nonIdleSamples, DoubleSupplier share) {
        return enabled && nonIdleSamples > 0 ? share.getAsDouble() : StructuredGraph.GlobalProfileProvider.GLOBAL_PROFILE_PROVIDER_DISABLED;
    }

    /**
     * Per-graph provider. {@code hotCaller} lets the inliner devirtualize hot callees and apply
     * profiles while it expands callees; self time gives hot code larger budgets in the phases that
     * ask {@code GlobalProfilesOptimizationUtility}, such as duplication and loop unrolling.
     * <p>
     * The self time is that of the unit ({@link #unitSelfTimeShare}) as the graph is when it is
     * asked, so that it counts the callees the inliner has inlined by then. It is unknown, not 0,
     * when the profile has no stack samples, as for a profile of call counts only.
     *
     * @param method the compilation root
     * @param graph the root's graph, whose inlined methods the self time counts
     * @return the provider for the root's graph
     */
    public StructuredGraph.GlobalProfileProvider providerFor(HostedMethod method, StructuredGraph graph) {
        boolean selfTimeOption = ProfiledInliningProvider.Options.PGOSamplingSelfTime.getValue();
        boolean hot = ProfiledInliningProvider.Options.PGOSamplingHotCaller.getValue() && isSampled(method);
        return new StructuredGraph.GlobalProfileProvider() {
            /** The share for the number of inlined methods that the graph had when it was computed. */
            private volatile UnitShare cached = new UnitShare(-1, 0.0);

            @Override
            public double getGlobalSelfTimePercent() {
                List<ResolvedJavaMethod> inlined = graph.getInlinedMethods();
                UnitShare share = cached;
                if (share.inlinedMethods() != inlined.size()) {
                    share = new UnitShare(inlined.size(), globalSelfTime(selfTimeOption, nonIdleSamples, () -> unitSelfTimeShare(method, inlined)));
                    cached = share;
                }
                return share.share();
            }

            @Override
            public boolean hotCaller() {
                return hot;
            }
        };
    }

    /**
     * A unit self time and the number of inlined methods of the graph that it was computed for.
     */
    private record UnitShare(int inlinedMethods, double share) {
    }
}
