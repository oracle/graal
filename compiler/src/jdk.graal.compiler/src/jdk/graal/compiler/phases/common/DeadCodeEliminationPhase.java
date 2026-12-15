/*
 * Copyright (c) 2011, 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.phases.common;

import java.util.Optional;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.Equivalence;

import jdk.graal.compiler.debug.Assertions;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.NodeFlood;
import jdk.graal.compiler.nodes.AbstractEndNode;
import jdk.graal.compiler.nodes.GraphState;
import jdk.graal.compiler.nodes.GuardNode;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.options.Option;
import jdk.graal.compiler.options.OptionKey;
import jdk.graal.compiler.options.OptionType;
import jdk.graal.compiler.phases.Phase;

public class DeadCodeEliminationPhase extends Phase {

    /**
     * Usage lists at or below this size are updated immediately. Scanning a short list is cheaper
     * than recording its input for deferred cleanup.
     */
    private static final int MAX_USAGE_COUNT_FOR_DIRECT_REMOVAL = 8;

    public static class Options {

        // @formatter:off
        @Option(help = "Disable optional dead code eliminations", type = OptionType.Debug)
        public static final OptionKey<Boolean> ReduceDCE = new OptionKey<>(true);
        // @formatter:on
    }

    public enum Optionality {
        Optional,
        Required;
    }

    /**
     * Creates a dead code elimination phase that will be run irrespective of
     * {@link Options#ReduceDCE}.
     */
    public DeadCodeEliminationPhase() {
        this(Optionality.Required);
    }

    /**
     * Creates a dead code elimination phase that will be run only if it is
     * {@linkplain Optionality#Required non-optional} or {@link Options#ReduceDCE} is false.
     */
    public DeadCodeEliminationPhase(Optionality optionality) {
        this.optional = optionality == Optionality.Optional;
    }

    private final boolean optional;

    @Override
    public Optional<NotApplicable> notApplicableTo(GraphState graphState) {
        return ALWAYS_APPLICABLE;
    }

    @Override
    public void run(StructuredGraph graph) {
        if (optional && Options.ReduceDCE.getValue(graph.getOptions())) {
            return;
        }

        NodeFlood flood = graph.createNodeFlood();
        int totalNodeCount = graph.getNodeCount();
        flood.add(graph.start());
        iterateSuccessorsAndInputs(flood);
        boolean changed = false;
        for (GuardNode guard : graph.getNodes(GuardNode.TYPE)) {
            if (flood.isMarked(guard.getAnchor().asNode())) {
                flood.add(guard);
                changed = true;
            }
        }
        if (changed) {
            iterateSuccessorsAndInputs(flood);
        }
        int totalMarkedCount = flood.getTotalMarkedCount();
        if (totalNodeCount == totalMarkedCount) {
            // All nodes are live => nothing more to do.
            return;
        } else {
            // Some nodes are not marked alive and therefore dead => proceed.
            assert totalNodeCount > totalMarkedCount : Assertions.errorMessage(totalNodeCount, totalMarkedCount, flood);
        }

        deleteNodes(flood, graph);
    }

    private static void iterateSuccessorsAndInputs(NodeFlood flood) {
        Node.EdgeVisitor consumer = new Node.EdgeVisitor() {
            @Override
            public Node apply(Node n, Node succOrInput) {
                assert succOrInput.isAlive() : "dead successor or input " + succOrInput + " in " + n;
                flood.add(succOrInput);
                return succOrInput;
            }
        };

        for (Node current : flood) {
            if (current instanceof AbstractEndNode) {
                AbstractEndNode end = (AbstractEndNode) current;
                flood.add(end.merge());
            } else {
                current.applySuccessors(consumer);
                current.applyInputs(consumer);
            }
        }
    }

    /**
     * Deletes nodes not marked by {@code flood} and removes their entries from the usage lists of
     * surviving inputs. When several dead nodes share an input with a long usage list, we record
     * the input once rather than searching its list for each dead usage. For a single dead usage,
     * recording the user lets us stop the search as soon as we find it:
     *
     * <pre>
     * Dead users    Surviving input    Map entry    Cleanup after all dead users are marked
     *
     *   A ---------------> X           X -> A       X.removeUsage(A)
     *
     *   B ----+
     *         +----------> Y           Y -> Y       Y.removeDeadUsages()
     *   C ----+                                     Y.usages: [live, B, ..., C, ...]
     *                                                            | one scan removes B and C
     *                                                            v
     *                                                         [live, ...]
     * </pre>
     *
     * Short lists and single-node deletions use direct removal. We also remove usages directly
     * when a node event listener is active: a callback for the next deletion must not see usages
     * left over from an earlier deletion.
     */
    private static void deleteNodes(NodeFlood flood, StructuredGraph graph) {
        boolean batchUsages = graph.getNodeCount() - flood.getTotalMarkedCount() > 1 && !graph.hasNodeEventListeners();
        var consumer = new Node.EdgeVisitor() {
            EconomicMap<Node, Node> affectedInputs;

            @Override
            public Node apply(Node n, Node input) {
                if (input.isAlive() && flood.isMarked(input)) {
                    // Short lists are cheap to update directly, without recording the input.
                    if (!batchUsages || input.getUsageCount() <= MAX_USAGE_COUNT_FOR_DIRECT_REMOVAL) {
                        input.removeUsage(n);
                    } else {
                        if (affectedInputs == null) {
                            affectedInputs = EconomicMap.create(Equivalence.IDENTITY);
                        }
                        Node previous = affectedInputs.putIfAbsent(input, n);
                        if (previous != null && previous != input) {
                            // The live input itself marks multiple dead edges, even from the same user.
                            affectedInputs.put(input, input);
                        }
                    }
                }
                return input;
            }
        };

        for (Node node : graph.getNodes()) {
            if (!flood.isMarked(node)) {
                node.markDeleted();
                node.applyInputs(consumer);
                graph.getOptimizationLog().report(DebugContext.VERY_DETAILED_LEVEL, DeadCodeEliminationPhase.class, "NodeRemoval", node);
            }
        }
        if (consumer.affectedInputs != null) {
            var cursor = consumer.affectedInputs.getEntries();
            while (cursor.advance()) {
                Node input = cursor.getKey();
                Node usage = cursor.getValue();
                if (usage == input) {
                    input.removeDeadUsages();
                } else {
                    input.removeUsage(usage);
                }
            }
        }
    }
}
