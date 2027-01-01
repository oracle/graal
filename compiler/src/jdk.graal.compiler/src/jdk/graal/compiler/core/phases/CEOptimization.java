/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.core.phases;

import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.duplication.phases.DeDuplicationPhase;
import jdk.graal.compiler.duplication.phases.PullThroughPhiPhase;
import jdk.graal.compiler.duplication.phases.simulation.DuplicationPhase;
import jdk.graal.compiler.graph.Node.ValueNumberable;
import jdk.graal.compiler.guards.GuardRangeGroupingPhase;
import jdk.graal.compiler.guards.optimistic.memory.OptimisticAliasingAnalysisPhase;
import jdk.graal.compiler.guards.optimistic.SpeculativeStoreChecksPhase;
import jdk.graal.compiler.loop.phases.ConvertDeoptimizeToGuardPhase;
import jdk.graal.compiler.loop.phases.AggressivePartialUnrollPhase;
import jdk.graal.compiler.loop.phases.CountedStripMiningPhase;
import jdk.graal.compiler.loop.phases.InjectLoopCounterStampsPhase;
import jdk.graal.compiler.loop.phases.LoopFullUnrollPhase;
import jdk.graal.compiler.loop.phases.LoopInversionPhase;
import jdk.graal.compiler.loop.phases.LoopPeelingPhase;
import jdk.graal.compiler.loop.phases.LoopRotationPhase;
import jdk.graal.compiler.loop.phases.LoopPredicationPhase;
import jdk.graal.compiler.loop.phases.LoopRangeCheckVersioningPhase;
import jdk.graal.compiler.loop.phases.OptimizeLoopAccessesPhase;
import jdk.graal.compiler.loop.phases.RangeCheckEliminationPhase;
import jdk.graal.compiler.loop.phases.LoopSafepointEliminationPhase;
import jdk.graal.compiler.loop.phases.NonCountedStripMiningPhase;
import jdk.graal.compiler.loop.phases.LoopUnswitchingPhase;
import jdk.graal.compiler.loop.phases.SpeculativeGuardMovementPhase;
import jdk.graal.compiler.loop.phases.SimpleLoopPartialUnrollPhase;
import jdk.graal.compiler.nodes.memory.MemoryMap;
import jdk.graal.compiler.nodes.spi.Canonicalizable;
import jdk.graal.compiler.nodes.spi.CanonicalizerTool;
import jdk.graal.compiler.nodes.spi.Simplifiable;
import jdk.graal.compiler.nodes.spi.SimplifierTool;
import jdk.graal.compiler.options.OptionKey;
import jdk.graal.compiler.phases.BasePhase;
import jdk.graal.compiler.phases.common.BreakChainedPhisPhase;
import jdk.graal.compiler.phases.common.BoxNodeOptimizationPhase;
import jdk.graal.compiler.phases.common.CanonicalizerPhase;
import jdk.graal.compiler.phases.common.ConditionalEliminationPhase;
import jdk.graal.compiler.phases.common.DeadCodeEliminationPhase;
import jdk.graal.compiler.phases.common.DeoptimizationGroupingPhase;
import jdk.graal.compiler.phases.common.EarlyExpandCheckCastPhase;
import jdk.graal.compiler.phases.common.FloatingReadPhase;
import jdk.graal.compiler.phases.common.LateLockEliminationPhase;
import jdk.graal.compiler.phases.common.LockEliminationPhase;
import jdk.graal.compiler.phases.common.OptimizeDivPhase;
import jdk.graal.compiler.phases.common.OptimizeExactArithmeticPhase;
import jdk.graal.compiler.phases.common.ReassociationPhase;
import jdk.graal.compiler.phases.common.UseTrappingNullChecksPhase;
import jdk.graal.compiler.phases.common.writesinking.WriteSinkingPhase;
import jdk.graal.compiler.phases.common.inlining.InliningPhase;
import jdk.graal.compiler.phases.common.priorityinline.PriorityInliningPhase;
import jdk.graal.compiler.phases.constantblinding.ConstantBlindingPhase;
import jdk.graal.compiler.phases.constantblinding.ConstantBlindingPhase.Options;
import jdk.graal.compiler.phases.schedule.PartialRedundancySchedulePhase;
import jdk.graal.compiler.phases.schedule.SchedulePhase;
import jdk.graal.compiler.vector.nodes.SimplifiableVectorNode;
import jdk.graal.compiler.vector.nodes.SimplifiableVectorNode.VectorSimplifier;
import jdk.graal.compiler.vector.nodes.consumer.VectorConsumer;
import jdk.graal.compiler.vector.phases.ConditionalMoveOptimizationPhase;
import jdk.graal.compiler.vector.phases.LoopVectorizationPhase;
import jdk.graal.compiler.vector.phases.NodeVectorizationPhase;
import jdk.graal.compiler.vector.phases.OptimizeAddressesInLoopsPhase;
import jdk.graal.compiler.vector.phases.RemoveEmptyLoopsPhase;
import jdk.graal.compiler.vector.phases.SimdifyVectorPhase;
import jdk.graal.compiler.vector.phases.VectorConsumerPhase;
import jdk.graal.compiler.vector.phases.VectorLoweringPhase;
import jdk.graal.compiler.vector.phases.VectorMaterializationPhase;
import jdk.graal.compiler.vector.phases.VectorSimplificationPhase;
import jdk.graal.compiler.vector.replacements.VectorIntrinsics;
import jdk.graal.compiler.vector.replacements.vectorapi.VectorAPIExpansionPhase;
import jdk.graal.compiler.vector.replacements.vectorapi.VectorAPIIntrinsics;
import jdk.graal.compiler.virtual.phases.ea.PartialEscapePhase;
import jdk.graal.compiler.virtual.phases.ea.ReadEliminationPhase;

/**
 * This class enumerates the most important platform-independent optimizations in the GraalVM CE
 * compiler. It contains summaries of the optimizations with links to their sources and the options
 * to enable them. The linked sources typically contain detailed examples and motivation for the
 * optimizations.
 */
@SuppressWarnings("unused")
public enum CEOptimization {

    /**
     * {@link CanonicalizerPhase} is a compound optimization phase grouping together several
     * independent optimizations that are mostly "local" to a node and its directly connected nodes.
     * Optimizations include constant folding, strength reduction, algebraic simplifications and so
     * on.
     *
     * This phase is unconditionally enabled.
     *
     * @see Canonicalizable#canonical(CanonicalizerTool)
     * @see Simplifiable#simplify(SimplifierTool)
     * @see ValueNumberable
     *
     */
    Canonicalization(null, CanonicalizerPhase.class),

    /// [PriorityInliningPhase] explores the call tree in priority order and is the default
    /// inlining algorithm.
    PriorityInlining(PriorityInliningPhase.Options.UsePriorityInlining, PriorityInliningPhase.class),

    /// [InliningPhase] is a less aggressive inlining algorithm used when priority
    /// inlining is disabled. Inlining as a whole can be disabled with [HighTier.Options#Inline].
    Inlining(HighTier.Options.Inline, InliningPhase.class),

    /// [DeDuplicationPhase] can reduce code size by moving equal statements and expressions from
    /// incoming branches to their shared merge.
    ///
    /// This phase is enabled by default and can be disabled with
    /// [DeDuplicationPhase.Options#OptDeDuplication].
    DeDuplicationOptimization(DeDuplicationPhase.Options.OptDeDuplication, DeDuplicationPhase.class),

    /// [PullThroughPhiPhase] heuristically duplicates floating operations at control flow merges.
    /// The duplicated operations can then be specialized based on the types and values of the
    /// preceding branches.
    ///
    /// This phase is enabled by default and can be disabled with
    /// [PullThroughPhiPhase.Options#OptPullThroughPhi].
    PullThroughPhi(PullThroughPhiPhase.Options.OptPullThroughPhi, PullThroughPhiPhase.class),

    /// [DuplicationPhase] uses simulation to evaluate the optimization effects of tail
    /// duplication while balancing the expected performance benefit against the code size cost.
    ///
    /// This phase is enabled by default and can be disabled with [GraalOptions#OptDuplication].
    Duplication(GraalOptions.OptDuplication, DuplicationPhase.class),

    /**
     * {@link DeadCodeEliminationPhase} tries to remove unused (i.e., "dead") code from a program.
     * Program code is considered dead if it is proven to be never executed at runtime. This often
     * arises as the result of preceding optimizations.
     *
     * This phase is unconditionally enabled.
     */
    DeadCodeElimination(null, DeadCodeEliminationPhase.class),

    /**
     * {@link ConvertDeoptimizeToGuardPhase} analyzes the control flow graph of a program and tries
     * to find patterns of the form
     *
     * <pre>
     * if (...) deoptimize
     * </pre>
     *
     * It rewrites such a pattern to a single IR <em>guard</em> node that can be optimized better
     * than fixed control flow. This can improve program performance since guards can move freely
     * around in the program and be scheduled at points which have a lower execution probability
     * resulting in less instructions being executed at runtime.
     *
     * This phase is enabled by default and can be disabled with
     * {@link GraalOptions#OptConvertDeoptsToGuards}.
     */
    DeoptimizeToGuard(GraalOptions.OptConvertDeoptsToGuards, ConvertDeoptimizeToGuardPhase.class),

    /**
     * {@link ConditionalEliminationPhase} is a control-flow sensitive implementation of a
     * conditional elimination algorithm. It combines flow-sensitive type and value information and
     * removes conditional operations for which the associated condition can be proven {@code true}
     * or {@code false}.
     *
     * This phase is enabled by default and can be disabled with
     * {@link GraalOptions#ConditionalElimination}.
     */
    ConditionalElimination(GraalOptions.ConditionalElimination, ConditionalEliminationPhase.class),

    /// [GuardRangeGroupingPhase] replaces multiple integer based guards with a single
    /// [jdk.graal.compiler.nodes.extended.MultiGuardNode] covering the low and high bounds implied
    /// by the guards' conjunction. For example:
    ///
    /// ```
    /// if (x < 10 || x < 50 || x > 100 || x > 1000) {
    /// deopt();
    /// }
    /// ```
    ///
    /// is transformed to:
    ///
    /// ```
    /// if (x < 50 || x > 100) {
    /// deopt();
    /// }
    /// ```
    ///
    /// This phase is enabled by default and can be disabled with
    /// [MidTier.Options#OptGuardRangeGrouping].
    GuardRangeGrouping(MidTier.Options.OptGuardRangeGrouping, GuardRangeGroupingPhase.class),

    /**
     * {@link EarlyExpandCheckCastPhase} is an optimization that expands {@code checkcast} bytecodes
     * early in the compilation pipeline: it makes both the null check and typecheck portion of a
     * check cast amenable for other optimizations by exposing it as control flow.
     *
     * This optimization is enabled per default and can be disabled with
     * {@link GraalOptions#EarlyExpandCheckCast}.
     *
     */
    EarlyExpandCheckCast(GraalOptions.EarlyExpandCheckCast, EarlyExpandCheckCastPhase.class),

    /**
     * {@link SpeculativeStoreChecksPhase} tries to remove array store checks by speculating that
     * the <b>declared</b> type of the array is actually its <b>exact</b> type. This can improve
     * program performance since less type checks are necessary.
     *
     * This phase is enabled by default and can be disabled with
     * {@link GraalOptions#SpeculativeStoreCheck}.
     */
    SpeculativeStoreChecks(GraalOptions.SpeculativeStoreCheck, SpeculativeStoreChecksPhase.class),

    /**
     * {@link PartialRedundancySchedulePhase} is Graal's implementation of partial redundancy
     * elimination. An optimization that tries to improve program performance by removing
     * (partially) redundant operations along branches.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.phases.schedule.PartialRedundancySchedulePhase.Options#PartialRedundancyScheduling}.
     */
    PartialRedundancyElimination(PartialRedundancySchedulePhase.Options.PartialRedundancyScheduling, PartialRedundancySchedulePhase.class),

    /**
     * {@link SchedulePhase} is Graal's implementation of an instruction scheduling algorithm for
     * the compiler IR. <a href="http://ssw.jku.at/General/Staff/GD/APPLC-2013-paper_12.pdf">Graal
     * IR</a> is a graph-based intermediate representation loosely based on the idea of the
     * "sea-of-nodes" IR. In the IR, side-effect free operations are represented with so-called
     * "floating" nodes that can freely move around in the compiler IR until code emission where the
     * final position of a node in the generated program is solely dependent on its input (data
     * dependencies) and usages.
     *
     * This phase is unconditionally enabled (it's required for correct code generation).
     */
    InstructionScheduling(null, SchedulePhase.class),

    /**
     * {@link BreakChainedPhisPhase} is an optimization that optimizes chains of loop phis by using
     * rematerialization on the HIR level.
     *
     * This phase is enabled by default and can be disabled with
     * {@link LowTier.Options#BreakChainedPhis}.
     */
    BreakChainedPhisPhase(LowTier.Options.BreakChainedPhis, BreakChainedPhisPhase.class),

    /**
     * {@link FloatingReadPhase} rewrites fixed memory read nodes to floating read nodes that can
     * move more freely (see {@link #InstructionScheduling}). It builds a {@linkplain MemoryMap
     * memory graph} which allows better optimization of memory related instructions.
     *
     * This phase is enabled by default and can be disabled with
     * {@link GraalOptions#OptFloatingReads}.
     */
    FloatingReads(GraalOptions.OptFloatingReads, FloatingReadPhase.class),

    /**
     * {@link WriteSinkingPhase} moves eligible writes out of loops when no intervening read needs
     * the value written in the loop body.
     *
     * This phase is enabled by default and can be disabled with
     * {@link LowTier.Options#OptWriteSinking}.
     */
    WriteSinking(LowTier.Options.OptWriteSinking, WriteSinkingPhase.class),

    /**
     * {@link ReadEliminationPhase} removes redundant memory access operations using a control-flow
     * sensitive analysis. In addition to field reads, it handles indexed array accesses, reads from
     * initialized arrays, and array clone operations.
     *
     * This phase is enabled by default and can be disabled with
     * {@link GraalOptions#OptReadElimination}.
     */
    ReadElimination(GraalOptions.OptReadElimination, ReadEliminationPhase.class),

    /**
     * {@link PartialEscapePhase} is a control flow sensitive algorithm that can replace object and
     * array allocation with use of stack slots and registers in the hot parts of a graph. Unlike
     * non-partial escape analysis, it can perform this transformation by allowing an object
     * allocation to be deferred to cold paths that exit the compilation unit.
     *
     * This optimization has a non-trivial impact on compilation time and so might be worth
     * disabling for workloads that do not perform much allocation.
     *
     * Object allocations are expensive thus partial escape analysis can greatly improve performance
     * of an application by reducing the number of allocations. This reduces interaction with the
     * memory manager on the allocation path and also reduces work done during garbage collection.
     *
     * This phase is enabled by default and can be disabled with
     * {@link GraalOptions#PartialEscapeAnalysis}.
     */
    PartialEscapeAnalysis(GraalOptions.PartialEscapeAnalysis, PartialEscapePhase.class),

    /**
     * {@link LockEliminationPhase} and {@link LateLockEliminationPhase} try to reduce Java monitor
     * enter/exit overhead of an application. Java {@code synchronized} blocks mark critical regions
     * which can only be entered if a thread acquires an object monitor (enter operation). A monitor
     * is held until the region is exited (monitor exit). Lock elimination (also known as lock
     * coarsening) tries to merge synchronized regions into larger ones by removing redundant
     * unlock-lock operations. The late phase can coarsen locks across simple control flow and
     * eliminate nested locking of the same object.
     *
     * This phase is unconditionally enabled.
     */
    LockElimination(null, LockEliminationPhase.class),

    /**
     * {@link OptimizeDivPhase} tries to simplify expensive division operations.
     *
     * This phase is enabled by default and can be disabled with
     * {@link GraalOptions#OptimizeDiv}.
     */
    DivisionOptimization(GraalOptions.OptimizeDiv, OptimizeDivPhase.class),

    /**
     * {@link OptimizeExactArithmeticPhase} rewrites exact integer additions to normal additions
     * when loop overflow can be handled by the loop limit deoptimization.
     */
    ExactMathOptimization(MidTier.Options.OptExactArithmetic, OptimizeExactArithmeticPhase.class),

    /**
     * {@link LoopSafepointEliminationPhase} tries to reduce the number of safepoint checks in the
     * generated machine code. Safepoints in Java are program locations where mutator threads
     * (application threads) are at a well defined point with respect to the Java heap. This means
     * at a safepoint the GC can safely manipulate the Java heap. Typical safepoint operations are
     * garbage collections, class redefinition, lock unbiasing, and monitor deflation. As the
     * safepoint protocol is a cooperative mechanism, it requires code generated by the compiler to
     * periodically poll (i.e., read) a well known memory location. These polls can incur
     * performance overheads in very tight loops. Thus, Graal removes safepoint polls in loops
     * heuristically to improve performance.
     *
     * This phase is unconditionally enabled.
     */
    SafepointElimination(null, LoopSafepointEliminationPhase.class),

    /**
     * {@link InjectLoopCounterStampsPhase} tries to inject more precise value and type information
     * into the counter of a loop to better reason about its iteration boundaries. This can improve
     * performance as later optimization can better reason about the semantic of a loop.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.loop.phases.InjectLoopCounterStampsPhase.Options#OptLoopPhiStamps}
     */
    LoopPhiOptimization(InjectLoopCounterStampsPhase.Options.OptLoopPhiStamps, InjectLoopCounterStampsPhase.class),

    /**
     * {@link CountedStripMiningPhase} is an optimization that tiles the iteration space of counted
     * loops to enable the removal of safepoints inside counted loops. Additionally, strip-mining
     * long counted loops enables range check elimination of 64bit integer range checks. See
     * {@link SpeculativeGuardMovementPhase} for details.
     *
     * Strip mining is the default policy to reduce safepoints in counted loops. Graal does not
     * remove safepoints from loops since that can increase the time-to-safepoint and cause a
     * throughput problem for applications by stalling a GC. Instead Graal uses strip mining to tile
     * the iteration space and perform a safepoint poll after every such tile.
     *
     * This phase is enabled by default and can be disabled with
     * {@link MidTier.Options#StripMineCountedLoops}.
     */
    CountedStripMining(MidTier.Options.StripMineCountedLoops, CountedStripMiningPhase.class),

    /**
     * {@link RangeCheckEliminationPhase} is an optimization that tries to rewrite 64bit integer
     * range checks (in general guards) to semantically equivalent 32bit range guards in order to
     * make them amenable to other optimizations like {@link SpeculativeGuardMovementPhase}. This
     * optimization is enabled when {@link CountedStripMiningPhase} is enabled. It can be disabled
     * selectively with
     * {@link jdk.graal.compiler.loop.phases.RangeCheckEliminationPhase.Options#RangeCheckElimination}.
     */
    RangeCheckElimination(RangeCheckEliminationPhase.Options.RangeCheckElimination, RangeCheckEliminationPhase.class),

    /**
     * {@link NonCountedStripMiningPhase} is an optimization that tiles the iteration space of
     * non-counted loops by adding artificial loop counters to enable the removal of safepoints
     * inside non-counted loops.
     *
     * This phase is enabled by default and can be disabled with
     * {@link MidTier.Options#StripMineNonCountedLoops}.
     */
    NonCountedStripMining(MidTier.Options.StripMineNonCountedLoops, NonCountedStripMiningPhase.class),

    /**
     * {@link LoopInversionPhase} tries to transform a {@code while} loop to an {@code if} block
     * containing a {@code do..while} loop. This can improve performance due to instruction
     * pipelining. It also provides a location for hoisting loop-invariant code outside a loop where
     * said code must only be executed if the loop is executed at least once.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.loop.phases.LoopInversionPhase.Options#LoopInversion}.
     */
    LoopInversion(LoopInversionPhase.Options.LoopInversion, LoopInversionPhase.class),

    /**
     * {@link LoopRotationPhase} tries to transform non-counted loops into counted ones by applying
     * code duplication on parts of the loop body. This can enable more counted loops which makes
     * them amendable for unrolling, vectorization and safepoint removal.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.loop.phases.LoopRotationPhase.Options#LoopRotation}.
     */
    LoopRotation(LoopRotationPhase.Options.LoopRotation, LoopRotationPhase.LoopRotationPhaseWitness.class),

    /**
     * {@link ReassociationPhase} implements expression reassociation. It re-orders operations and
     * their operands to create more potential for constant folding and loop invariant code motion.
     *
     * This phase is enabled by default and can be disabled with
     * {@link GraalOptions#ReassociateExpressions}.
     */
    ExpressionReassociation(GraalOptions.ReassociateExpressions, ReassociationPhase.class),

    /**
     * {@link DeoptimizationGroupingPhase} tries to reduce the meta-data the compiler needs to
     * preserve in the generated machine code for deoptimization purposes. This optimization can
     * reduce the size of the generated machine code at runtime.
     *
     * This phase is enabled by default and can be disabled with
     * {@link GraalOptions#OptDeoptimizationGrouping}.
     */
    DeoptimizationGrouping(GraalOptions.OptDeoptimizationGrouping, DeoptimizationGroupingPhase.class),

    /**
     * {@link UseTrappingNullChecksPhase} exploits modern processors abilities to throw signals for
     * invalid memory accesses to remove explicit null check operations and replace them with
     * implicit checks. This optimization removes explicit null checks. If a null memory location is
     * accessed by the generated code, hardware memory protection will raise a SIGSEGV signal. The
     * VM catches this signal, maps it to the program location of an implicit null check and throws
     * a regular {@link NullPointerException} at that location. This optimization can improve the
     * performance of generated code by removing an explicit null check before memory reads.
     *
     * This phase is unconditionally enabled.
     */
    TrappingNullChecks(null, UseTrappingNullChecksPhase.class),

    /**
     * {@link LoopFullUnrollPhase} is a special form of loop unrolling that processes loops with a
     * constant number of iterations. Based on heuristics which include but are not exclusively
     * based on the number of iterations, this phase will either completely unroll a loop or not
     * transform it at all. That is, it is an "all or nothing" phase.
     *
     * Unrolling a loop can improve performance by removing the loop control and jump overhead. It
     * also produces larger basic blocks and thus more scope for other optimizations to apply. Full
     * loop unrolling will generally increase code size which can decrease performance. For this
     * reason, the decision of whether or not it is applied for a given loop takes into account
     * factors beyond the constant iteration count such as current code size.
     *
     * This phase is enabled by default and can be disabled with {@link GraalOptions#FullUnroll}.
     */
    FullLoopUnrolling(GraalOptions.FullUnroll, LoopFullUnrollPhase.class),

    /**
     * {@link SpeculativeGuardMovementPhase} tries to move a loop invariant guard (e.g., an array
     * bounds check) inside a loop to outside of the loop. This can improve performance since the
     * body of the loop is simplified.
     *
     * This phase is enabled by default and can be disabled with
     * {@link GraalOptions#SpeculativeGuardMovement}.
     */
    SpeculativeGuardMovement(GraalOptions.SpeculativeGuardMovement, SpeculativeGuardMovementPhase.class),

    /**
     * {@link LoopPredicationPhase} performs a more limited form of hoisting array bounds checks out
     * of loops than {@link #SpeculativeGuardMovement}.
     *
     * If {@link #SpeculativeGuardMovement} is disabled, this phase is enabled by default and can be
     * disabled with {@link GraalOptions#LoopPredication}.
     */
    LoopPredication(GraalOptions.LoopPredication, LoopPredicationPhase.class),

    /**
     * {@link LoopRangeCheckVersioningPhase} removes array bounds checks and loop-invariant checks
     * from counted loops in code that cannot deoptimize, for example code compiled ahead of time
     * by Native Image. It duplicates the loop: a version without the checks runs if tests in front
     * of the loop prove that none of them fails, otherwise the original loop runs.
     *
     * This phase is enabled by default if loop vectorization is enabled
     * ({@link jdk.graal.compiler.vector.phases.LoopVectorizationPhase.Options#VectorizeLoops}) and
     * can be disabled with
     * {@link jdk.graal.compiler.loop.phases.LoopRangeCheckVersioningPhase.Options#LoopRangeCheckVersioning}.
     */
    LoopRangeCheckVersioning(LoopRangeCheckVersioningPhase.Options.LoopRangeCheckVersioning, LoopRangeCheckVersioningPhase.class),

    /// [OptimizeLoopAccessesPhase] replaces eligible reads from loop memory phis with value phis,
    /// allowing the read to move out of the loop.
    ///
    /// This phase is enabled by default and can be disabled with
    /// [MidTier.Options#OptimizeLoopAccesses].
    LoopAccess(MidTier.Options.OptimizeLoopAccesses, OptimizeLoopAccessesPhase.class),

    /**
     * {@link LoopPeelingPhase} is an optimization that moves first or last loop iterations outside
     * the loop. This process of moving loop iterations is called "peeling". This can improve
     * performance of the generated code when the peeled iterations have complex logic that is
     * absent from the unpeeled iterations.
     *
     * This phase is enabled by default and can be disabled with {@link GraalOptions#LoopPeeling}.
     *
     * @see "https://en.wikipedia.org/wiki/Loop_splitting#Loop_peeling"
     */
    LoopPeeling(GraalOptions.LoopPeeling, LoopPeelingPhase.class),

    /**
     * {@link LoopUnswitchingPhase} is a traditional compiler optimization dealing with loops with
     * loop invariant control flow (conditions) inside a loop's body. It "unswitches" a loop, ie.
     * pulls the invariant condition outside and duplicates a loop for the respective branches of
     * the invariant condition. This can improve performance since less instructions are evaluated
     * inside the loop's body.
     *
     * This phase is enabled by default and can be disabled with {@link GraalOptions#LoopUnswitch}.
     *
     * @see "https://en.wikipedia.org/wiki/Loop_unswitching"
     */
    LoopUnswitching(GraalOptions.LoopUnswitch, LoopUnswitchingPhase.class),

    /// [AggressivePartialUnrollPhase] is a compiler optimization unrolling the body of a loop
    /// multiple times to improve instruction-level parallelism, reduce the loop control overhead
    /// and enable other optimizations. It handles a broad range of loop shapes and uses simulation
    /// to estimate the benefit of each unrolling step.
    ///
    /// This phase is enabled by default and can be disabled with
    /// [AggressivePartialUnrollPhase.Options#AggressivePartialUnroll]. The master
    /// [GraalOptions#PartialUnroll] switch also disables this optimization.
    PartialLoopUnrolling(AggressivePartialUnrollPhase.Options.AggressivePartialUnroll, AggressivePartialUnrollPhase.class),

    /// [SimpleLoopPartialUnrollPhase] provides a restricted partial loop unrolling algorithm.
    /// It is controlled by the master [GraalOptions#PartialUnroll] switch.
    SimplePartialLoopUnrolling(GraalOptions.PartialUnroll, SimpleLoopPartialUnrollPhase.class),

    /**
     * {@link BoxNodeOptimizationPhase} is a compiler optimization for Java box operations. The
     * phase tries to re-use dominating boxed/unboxed values to avoid repetitive boxing while it
     * respects the caching behavior specified by {@link Integer#valueOf(int)}.
     *
     * This phase is enabled by default.
     */
    BoxNodeOptimization(null, BoxNodeOptimizationPhase.class),

    /**
     * {@link OptimisticAliasingAnalysisPhase} analyzes whether memory operations alias with each
     * other, i.e., whether dynamic read and write operations access the same underlying heap memory
     * areas. This information can improve performance by enabling memory optimizations including
     * loop vectorization. The alias analysis can run in either a speculative or a non-speculative
     * mode, delivering its benefits to both JIT and AOT compilations.
     *
     * This phase is enabled by default if
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization} is
     * enabled and can be disabled with {@link MidTier.Options#OptimisticAliasingAnalysis}.
     */
    AliasAnalysis(MidTier.Options.OptimisticAliasingAnalysis, OptimisticAliasingAnalysisPhase.class),

    /**
     * {@link OptimizeAddressesInLoopsPhase} tries to prepare loops for vectorization and alias
     * analysis. It does so by modifying loop induction variables to fit into a predefined pattern.
     *
     * This phase is enabled by default if
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization} is
     * enabled and can be disabled with {@link MidTier.Options#OptimisticAliasingAnalysis}.
     */
    LoopAddress(MidTier.Options.OptimisticAliasingAnalysis, OptimizeAddressesInLoopsPhase.class),

    /**
     * {@link NodeVectorizationPhase} is a vectorization optimization that transforms operations
     * with an equivalent vectorized representation, like array allocation and initialization
     * operations, into a vectorized form. This can improve performance as the emitted code for
     * these forms can utilize CPU SIMD instructions.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization}.
     */
    NodeVectorization(VectorIntrinsics.Options.Vectorization, NodeVectorizationPhase.class),

    /**
     * {@link ConditionalMoveOptimizationPhase} tries to transform {@code if} statements to
     * conditional moves. This has a positive impact on code patterns where branch prediction is
     * difficult and can thus improve performance.
     *
     * In the community mid tier, this phase is enabled by default if
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization} is
     * enabled and can be disabled with
     * {@link jdk.graal.compiler.vector.phases.ConditionalMoveOptimizationPhase.Options#OptConditionalMoves}.
     */
    ConditionalMoveTransformation(ConditionalMoveOptimizationPhase.Options.OptConditionalMoves, ConditionalMoveOptimizationPhase.class),

    /**
     * {@link LoopVectorizationPhase} detects code patterns in loops that can take advantage of
     * <a href="https://en.wikipedia.org/wiki/SIMD">SIMD</a> (single instruction multiple data)
     * instructions for increased throughput. Loop vectorization transforms loops into a form that
     * exploits such operations to perform the computations from multiple independent loop
     * iterations in parallel. This can greatly improve the performance of the generated code.
     *
     * This phase is enabled by default if
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization} is
     * enabled and can be disabled with
     * {@link jdk.graal.compiler.vector.phases.LoopVectorizationPhase.Options#VectorizeLoops}.
     */
    LoopVectorization(LoopVectorizationPhase.Options.VectorizeLoops, LoopVectorizationPhase.class),

    /**
     * {@link RemoveEmptyLoopsPhase} tries to remove loops which do nothing apart from modifying
     * values from outside the loop where the net result of the modification can be determined by
     * the compiler and applied in one simple operation.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization}.
     */
    EmptyLoopRemoval(VectorIntrinsics.Options.Vectorization, RemoveEmptyLoopsPhase.class),

    /**
     * {@link VectorMaterializationPhase} combines array allocations and operations on arrays in a
     * vectorized form as produced by {@link NodeVectorizationPhase} and
     * {@link LoopVectorizationPhase}. It recognizes and eliminates useless array initializations
     * and operations on temporary arrays.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization}.
     */
    VectorMaterialization(VectorIntrinsics.Options.Vectorization, VectorMaterializationPhase.class),

    /**
     * {@link VectorSimplificationPhase} simplifies the representation of vector operations by
     * calling nodes' {@link VectorConsumer#simplifyTree(VectorSimplifier)} and
     * {@link SimplifiableVectorNode#simplify(VectorSimplifier)} methods.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization}.
     */
    VectorSimplification(VectorIntrinsics.Options.Vectorization, VectorSimplificationPhase.class),

    /**
     * {@link VectorLoweringPhase} computes the target specific vector lengths for vector
     * operations.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization}.
     */
    VectorLowering(VectorIntrinsics.Options.Vectorization, VectorLoweringPhase.class),

    /**
     * {@link VectorConsumerPhase} expands placeholder nodes inserted by
     * {@link VectorLoweringPhase} to the corresponding vector operations.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization}.
     */
    VectorConsumer(VectorIntrinsics.Options.Vectorization, VectorConsumerPhase.class),

    /**
     * {@link SimdifyVectorPhase} transforms vector operations into SIMD form.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.vector.replacements.VectorIntrinsics.Options#Vectorization}.
     */
    VectorSIMDIFY(VectorIntrinsics.Options.Vectorization, SimdifyVectorPhase.class),

    /**
     * {@link VectorAPIExpansionPhase} lowers Java Vector API (JEP 338) operations to corresponding
     * SIMD code for more efficent execution.
     *
     * This phase is enabled by default and can be disabled with
     * {@link jdk.graal.compiler.vector.replacements.vectorapi.VectorAPIIntrinsics.Options#OptimizeVectorAPI}.
     */
    VectorAPIOptimization(VectorAPIIntrinsics.Options.OptimizeVectorAPI, VectorAPIExpansionPhase.class),

    /**
     * {@link ConstantBlindingPhase} is a security feature that prevents user-controlled constants
     * from appearing verbatim in generated machine code.
     *
     * This phase is disabled by default and can be enabled with {@link Options#BlindConstants}.
     */
    ConstantBlinding(ConstantBlindingPhase.Options.BlindConstants, ConstantBlindingPhase.class);

    private final OptionKey<?> option;
    private final Class<? extends BasePhase<?>> optimization;

    CEOptimization(OptionKey<?> option, Class<? extends BasePhase<?>> optimization) {
        this.option = option;
        this.optimization = optimization;
    }
}
