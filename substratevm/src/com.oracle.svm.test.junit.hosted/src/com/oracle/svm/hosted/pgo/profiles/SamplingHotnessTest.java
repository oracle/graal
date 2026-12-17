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

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.pgo.IprofFormat;

import jdk.graal.compiler.graph.NodeSourcePosition;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Unit tests for {@link SamplingHotness}: how it counts the self samples of methods from sampled
 * stacks, which stacks it treats as idle, and the per-frame suffixes it builds.
 */
public class SamplingHotnessTest {
    @Test
    public void countsSelfAndInclusiveSamplesAndExcludesIdleStacks() {
        SamplingHotness.SampleAccounting<String> accounting = SamplingHotness.accountSamples(Map.of(
                        List.of("outer", "recursive", "recursive", "leaf"), 6L,
                        List.of("outer", "otherLeaf"), 4L,
                        List.of("outer", "idle"), 10L),
                        frame -> frame, "idle"::equals);

        Assert.assertEquals(10, accounting.nonIdleSamples());
        Assert.assertEquals(10, accounting.idleSamples());
        Assert.assertEquals(Map.of("leaf", 6L, "otherLeaf", 4L), accounting.selfSamples());
        Assert.assertEquals(Map.of("outer", 10L, "recursive", 6L, "leaf", 6L, "otherLeaf", 4L), accounting.inclusiveSamples());
    }

    /** A suffix as a chain: its first frame and the suffix that starts at the next frame. */
    private record Link(String frame, Link inner) {
        List<String> frames() {
            List<String> frames = new ArrayList<>();
            for (Link link = this; link != null; link = link.inner()) {
                frames.add(link.frame());
            }
            return frames;
        }
    }

    @Test
    public void buildsOneSuffixPerFrameAndPreservesRecursion() {
        List<String> stack = List.of("outer", "recursive", "recursive", "leaf");
        List<Link> suffixes = new ArrayList<>();
        List<Integer> starts = new ArrayList<>();
        SamplingHotness.forEachSuffix(stack, Link::new, (Link suffix, int start) -> {
            suffixes.add(suffix);
            starts.add(start);
        });

        Assert.assertEquals(List.of(3, 2, 1, 0), starts);
        Assert.assertEquals(List.of(
                        List.of("leaf"),
                        List.of("recursive", "leaf"),
                        List.of("recursive", "recursive", "leaf"),
                        List.of("outer", "recursive", "recursive", "leaf")), suffixes.stream().map(Link::frames).toList());
    }

    /**
     * Each suffix is one new link on top of the suffix of the next frame, so a stack of the deepest
     * depth that a profile may hold costs one link per frame.
     */
    @Test
    public void suffixesShareTheirInnerFrames() {
        List<String> stack = new ArrayList<>();
        for (int i = 0; i < IprofFormat.MAX_SAMPLED_STACK_DEPTH; i++) {
            stack.add("frame" + i);
        }
        List<Link> suffixes = new ArrayList<>();
        SamplingHotness.forEachSuffix(stack, Link::new, (Link suffix, int _) -> suffixes.add(suffix));

        Assert.assertEquals(IprofFormat.MAX_SAMPLED_STACK_DEPTH, suffixes.size());
        for (int i = 1; i < suffixes.size(); i++) {
            Assert.assertSame(suffixes.get(i - 1), suffixes.get(i).inner());
        }
        Assert.assertEquals(stack, suffixes.getLast().frames());
    }

    /** A stack that continues beyond its outermost frame adds its samples to every suffix but the one that starts at that frame. */
    @Test
    public void truncatedSamplesDoNotStartAtTheOutermostFrame() {
        long samples = 10;
        long noTruncatedSamples = 0;
        /* The stack continues beyond its outermost frame in 3 of the 10 samples. */
        long truncatedSamples = 3;
        int outermostFrame = 0;
        int innerFrame = 1;
        int secondInnerFrame = 2;
        Assert.assertEquals(samples - truncatedSamples, SamplingHotness.suffixWeight(outermostFrame, samples, truncatedSamples));
        Assert.assertEquals(0, SamplingHotness.suffixWeight(outermostFrame, samples, samples));
        Assert.assertEquals(samples, SamplingHotness.suffixWeight(innerFrame, samples, truncatedSamples));
        Assert.assertEquals(samples, SamplingHotness.suffixWeight(secondInnerFrame, samples, samples));
        Assert.assertEquals(samples, SamplingHotness.suffixWeight(outermostFrame, samples, noTruncatedSamples));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsEmptySampledStack() {
        SamplingHotness.accountSamples(Map.of(List.of(), 1L), frame -> frame, _ -> false);
    }

    /**
     * A thread parked in {@code Object.wait} uses no processor time. The resolver matches the
     * sampler's frame name {@code waitSubst} to {@code Object.wait}, so such stacks end in
     * {@code Object.wait}, and they must not count as self time.
     */
    @Test
    public void countsObjectWaitAsIdle() {
        ResolvedJavaType object = jvmciProxy(ResolvedJavaType.class, Map.of("getName", "Ljava/lang/Object;"));
        /* BytecodePosition accepts any bci for a code size of 0. */
        ResolvedJavaMethod wait = jvmciProxy(ResolvedJavaMethod.class, Map.of("getName", "wait", "getDeclaringClass", object, "getCodeSize", 0));
        SamplingHotness hotness = new SamplingHotness(Map.of(new NodeSourcePosition(null, wait, 2), 4L));

        Assert.assertEquals(4, hotness.idleSamples());
        Assert.assertEquals(0, hotness.nonIdleSamples());
    }

    /**
     * A profile without stack samples has no self time, which is unknown, not 0. A self time of 0
     * makes the duplication phase skip every unit as profiled cold.
     */
    @Test
    public void selfTimeIsUnknownWithoutNonIdleSamples() {
        double unknown = StructuredGraph.GlobalProfileProvider.GLOBAL_PROFILE_PROVIDER_DISABLED;
        Assert.assertEquals(unknown, SamplingHotness.globalSelfTime(true, 0, () -> 0.0), 0.0);
        /* A profile whose samples are all idle has none either. */
        ResolvedJavaType object = jvmciProxy(ResolvedJavaType.class, Map.of("getName", "Ljava/lang/Object;"));
        ResolvedJavaMethod wait = jvmciProxy(ResolvedJavaMethod.class, Map.of("getName", "wait", "getDeclaringClass", object, "getCodeSize", 0));
        SamplingHotness idleOnly = new SamplingHotness(Map.of(new NodeSourcePosition(null, wait, 2), 4L));
        Assert.assertEquals(unknown, SamplingHotness.globalSelfTime(true, idleOnly.nonIdleSamples(), () -> 0.0), 0.0);
        SamplingHotness noSamples = new SamplingHotness(Map.of());
        Assert.assertEquals(unknown, SamplingHotness.globalSelfTime(true, noSamples.nonIdleSamples(), () -> 0.0), 0.0);
        /* With samples, a unit that has none is known to be cold; with the option off, every unit is unknown. */
        Assert.assertEquals(0.0, SamplingHotness.globalSelfTime(true, 10, () -> 0.0), 0.0);
        Assert.assertEquals(0.25, SamplingHotness.globalSelfTime(true, 10, () -> 0.25), 0.0);
        Assert.assertEquals(unknown, SamplingHotness.globalSelfTime(false, 10, () -> 0.25), 0.0);
    }

    /** A node of a method-rooted tree for {@link #unitSamples}: a method, the samples that end in it, and its callees. */
    private record Node(String method, long samples, List<Node> callees) {
    }

    private static long unitSamples(Node root, Set<String> unit) {
        return SamplingHotness.samplesInUnit(root, Node::method, Node::callees, Node::samples, unit::contains);
    }

    /**
     * The training build inlined the hot library call {@code lib} into {@code root}, so the samples
     * of that loop end in {@code lib}, and the root's own count is small. The unit counts them only
     * if this build inlines {@code lib} into the root as well.
     */
    @Test
    public void unitSelfTimeCountsTheSamplesOfInlinedCallees() {
        Node deeper = new Node("deeper", 9, List.of());
        Node lib = new Node("lib", 80, List.of(deeper));
        Node other = new Node("other", 6, List.of());
        Node root = new Node("root", 5, List.of(lib, other));

        /* The root alone: only the samples whose innermost frame is the root. */
        Assert.assertEquals(5, unitSamples(root, Set.of("root")));
        /* The loop inlined: the root reads as hot though its own count is 5. */
        Assert.assertEquals(85, unitSamples(root, Set.of("root", "lib")));
        Assert.assertEquals(94, unitSamples(root, Set.of("root", "lib", "deeper")));
        Assert.assertEquals(100, unitSamples(root, Set.of("root", "lib", "deeper", "other")));
        /* A callee below a call that stays a call is not in the unit, though it is in the unit's methods. */
        Assert.assertEquals(5, unitSamples(root, Set.of("root", "deeper")));
        Assert.assertEquals(11, unitSamples(root, Set.of("root", "other")));
    }

    /** Recursion in the tree is walked once per node, and the walk of a deep tree does not overflow the stack. */
    @Test
    public void unitSamplesWalkDeepTrees() {
        Node chain = new Node("m", 1, List.of());
        for (int i = 0; i < 100_000; i++) {
            chain = new Node("m", 1, List.of(chain));
        }
        Assert.assertEquals(100_001, unitSamples(chain, Set.of("m")));
    }

    /**
     * A mock of the JVMCI interface {@code type} whose methods named in {@code answers} return the
     * given values. Default methods, such as {@code toJavaName()}, run their JVMCI code.
     */
    private static <T> T jvmciProxy(Class<T> type, Map<String, Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (instance, method, arguments) -> {
            if (answers.containsKey(method.getName())) {
                return answers.get(method.getName());
            }
            return switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(instance);
                case "equals" -> instance == arguments[0];
                default -> InvocationHandler.invokeDefault(instance, method, arguments);
            };
        }));
    }
}
