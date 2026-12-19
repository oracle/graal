/*
 * Copyright (c) 2013, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.runtime;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.function.Supplier;
import java.util.logging.Level;

import org.graalvm.options.OptionKey;
import org.graalvm.options.OptionValues;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.HostCompilerDirectives;
import com.oracle.truffle.api.OptimizationFailedException;
import com.oracle.truffle.api.ReplaceObserver;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.TruffleLogger;
import com.oracle.truffle.api.TruffleOptions;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.exception.AbstractTruffleException;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.impl.FrameWithoutBoxing;
import com.oracle.truffle.api.impl.RuntimeCallTarget;
import com.oracle.truffle.api.nodes.BlockNode;
import com.oracle.truffle.api.nodes.ControlFlowException;
import com.oracle.truffle.api.nodes.EncapsulatingNodeReference;
import com.oracle.truffle.api.nodes.ExecutionSignature;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.NodeUtil;
import com.oracle.truffle.api.nodes.NodeVisitor;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.compiler.TruffleCompilable;
import com.oracle.truffle.runtime.OptimizedBlockNode.PartialBlockRootNode;
import com.oracle.truffle.runtime.OptimizedRuntimeOptions.ExceptionAction;
import com.oracle.truffle.runtime.OptimizedTruffleRuntime.CompilationActivityMode;

import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.SpeculationLog;

/**
 * Call target that is optimized by Graal upon surpassing a specific invocation threshold. That is,
 * this is a Truffle AST that can be optimized via partial evaluation and compiled to machine code.
 *
 * Note: {@code PartialEvaluator} looks up this class and a number of its methods by name.
 *
 * The end-goal of executing a {@link OptimizedCallTarget} is executing its root node. The following
 * call-graph shows all the paths that can be taken from calling a call target (through all the
 * public <code>call*</code> methods) to the
 * {@linkplain #executeRootNode(VirtualFrame, CompilationState) execution of the root node}
 * depending on the type of call.
 *
 * <pre>
 *              OptimizedRuntimeSupport#callProfiled                    OptimizedRuntimeSupport#callInlined
 *                                |                                               |
 *                                |                                               V
 *  PUBLIC   call -> callIndirect | callOSR   callDirect &lt;================> callInlined
 *                           |  +-+    |           |             ^                |
 *                           |  |  +---+           |     substituted by the       |
 *                           V  V  V               |     compiler if inlined      |
 *  PROTECTED               doInvoke &lt;-------------+                              |
 *                             |                                                  |
 *                             | &lt;= Jump to installed code                        |
 *                             V                                                  |
 *  PROTECTED              callBoundary                                           |
 *                             |                                                  |
 *                             | &lt;= Tail jump to installed code in Int.           |
 *                             V                                                  |
 *  PROTECTED           profiledPERoot                                            |
 *                             |                                                  |
 *  PRIVATE                    +----------> executeRootNode &lt;---------------------+
 *                                                 |
 *                                                 V
 *                                         rootNode.execute()
 * </pre>
 */
@SuppressWarnings({"hiding"})
public abstract class OptimizedCallTarget extends RuntimeCallTarget implements TruffleCompilable, ReplaceObserver {

    private static final String NODE_REWRITING_ASSUMPTION_NAME = "nodeRewritingAssumption";
    private static final String VALID_ROOT_ASSUMPTION_NAME = "validRootAssumption";
    static final String EXECUTE_ROOT_NODE_METHOD_NAME = "executeRootNode";
    private static final AtomicReferenceFieldUpdater<OptimizedCallTarget, SpeculationLog> SPECULATION_LOG_UPDATER = AtomicReferenceFieldUpdater.newUpdater(OptimizedCallTarget.class,
                    SpeculationLog.class, "speculationLog");
    private static final AtomicReferenceFieldUpdater<OptimizedCallTarget, Assumption> NODE_REWRITING_ASSUMPTION_UPDATER = AtomicReferenceFieldUpdater.newUpdater(OptimizedCallTarget.class,
                    Assumption.class, "nodeRewritingAssumption");
    private static final AtomicReferenceFieldUpdater<OptimizedCallTarget, Assumption> VALID_ROOT_ASSUMPTION_UPDATER = //
                    AtomicReferenceFieldUpdater.newUpdater(OptimizedCallTarget.class, Assumption.class, "validRootAssumption");
    private static final AtomicReferenceFieldUpdater<OptimizedCallTarget, ArgumentsProfile> ARGUMENTS_PROFILE_UPDATER = AtomicReferenceFieldUpdater.newUpdater(
                    OptimizedCallTarget.class, ArgumentsProfile.class, "argumentsProfile");
    private static final AtomicReferenceFieldUpdater<OptimizedCallTarget, ReturnProfile> RETURN_PROFILE_UPDATER = AtomicReferenceFieldUpdater.newUpdater(
                    OptimizedCallTarget.class, ReturnProfile.class, "returnProfile");
    private static final WeakReference<OptimizedDirectCallNode> NO_CALL = new WeakReference<>(null);
    private static final WeakReference<OptimizedDirectCallNode> MULTIPLE_CALLS = null;
    private static final String SPLIT_LOG_FORMAT = "[poly-event] %-70s %s";
    private static final int MAX_PROFILED_ARGUMENTS = 256;

    /** The AST to be executed when this call target is called. */
    private final RootNode rootNode;

    /** Whether this call target was cloned, compiled or called. */
    @CompilationFinal protected volatile boolean initialized;
    @CompilationFinal private volatile boolean loaded;

    /**
     * The call threshold is counted up for each real call until it reaches a
     * {@link OptimizedRuntimeOptions#FirstTierCompilationThreshold first tier} or
     * {@link OptimizedRuntimeOptions#LastTierCompilationThreshold second tier} compilation
     * threshold, and triggers a {@link #compile(boolean) compilation}. It is incremented for each
     * real call to the call target.
     */
    private int callCount;

    /**
     * The call and loop threshold is counted up for each real call until it reaches a
     * {@link OptimizedRuntimeOptions#FirstTierCompilationThreshold first tier} or
     * {@link OptimizedRuntimeOptions#LastTierCompilationThreshold second tier} compilation
     * threshold, and triggers a {@link #compile(boolean) compilation}. It is incremented for each
     * real call to the call target.
     */
    private int callAndLoopCount;
    private int highestCompiledTier = 0;

    final void compiledTier(int tier) {
        highestCompiledTier = Math.max(highestCompiledTier, tier);
    }

    public final int highestCompiledTier() {
        return highestCompiledTier;
    }

    /*
     * Profiling information (types and Assumption) are kept in 2-final-fields objects to ensure to
     * always observe consistent types and assumption. This also enables using atomic operations to
     * update the profiles safely. It is of utmost importance to never use profiled types without
     * checking the Assumption, as otherwise it could cast objects to a different and incorrect
     * type, which would crash.
     *
     * The profiled types are either an exact Class, or if it does not match then the profile type
     * goes directly to null which means unprofiled. This is necessary because checking and casting
     * is done in separate methods (in caller and callee respectively for arguments profiles, and
     * the reverse for return profile). Therefore, we need two reads from the profile field, which
     * means we could get a newer ArgumentsProfile, which would be invalid for the value passed in
     * the CallTarget, except that the newer profile can only be less precise (= more null) and so
     * will end up not casting at all the argument indices that did not match the profile.
     *
     * These fields are initially null, and once they become non-null they never become null again.
     */
    @CompilationFinal private volatile ArgumentsProfile argumentsProfile;
    @CompilationFinal private volatile ReturnProfile returnProfile;
    @CompilationFinal private byte exceptionProfile;

    /**
     * Was the target already dequeued due to inlining. We keep track of this to prevent
     * continuously dequeuing the target for single caller when the single caller itself has
     * multiple callers.
     */
    private volatile boolean dequeueInlined;
    private volatile boolean aotInitialized;

    public static final class ArgumentsProfile {
        private static final String ARGUMENT_TYPES_ASSUMPTION_NAME = "Profiled Argument Types";
        private static final Class<?>[] EMPTY_ARGUMENT_TYPES = new Class<?>[0];
        private static final ArgumentsProfile INVALID = new ArgumentsProfile();

        // Invariant to simplify conditions: types is non-null if assumption is valid
        final OptimizedAssumption assumption;
        @CompilationFinal(dimensions = 1) final Class<?>[] types;

        private ArgumentsProfile() {
            this.assumption = (OptimizedAssumption) Assumption.NEVER_VALID;
            this.types = null;
        }

        private ArgumentsProfile(Class<?>[] types, String assumptionName) {
            assert types != null;
            this.assumption = (OptimizedAssumption) Assumption.create(assumptionName);
            this.types = types;
        }

        public OptimizedAssumption getAssumption() {
            return assumption;
        }

        /**
         * The returned array is read-only.
         */
        public Class<?>[] getTypes() {
            return types;
        }
    }

    public static final class ReturnProfile {
        private static final String RETURN_TYPE_ASSUMPTION_NAME = "Profiled Return Type";
        private static final ReturnProfile INVALID = new ReturnProfile();

        // Invariant to simplify conditions: type is non-null if assumption is valid
        final OptimizedAssumption assumption;
        final Class<?> type;

        private ReturnProfile() {
            this.assumption = (OptimizedAssumption) Assumption.NEVER_VALID;
            this.type = null;
        }

        private ReturnProfile(Class<?> type) {
            assert type != null;
            this.assumption = (OptimizedAssumption) Assumption.create(RETURN_TYPE_ASSUMPTION_NAME);
            this.type = type;
        }

        public OptimizedAssumption getAssumption() {
            return assumption;
        }

        public Class<?> getType() {
            return type;
        }
    }

    /**
     * Set if compilation failed or was ignored. Reset by TruffleFeature after image generation.
     */
    private volatile boolean compilationFailed;
    /**
     * Unset if compilation failed. Reset by TruffleFeature to true after image generation.
     */
    private volatile boolean canBeInlined = true;
    /**
     * Whether the call profile was preinitialized with a fixed set of type classes. In such a case
     * the arguments will be cast using unsafe and the arguments array for calls is not checked
     * against the profile, only asserted.
     */
    @CompilationFinal private boolean callProfiled;

    /**
     * Timestamp when the call target was initialized e.g. used the first time. Reset by
     * TruffleFeature after image generation.
     */
    private volatile long initializedTimestamp;

    /**
     * When this field is not null, this {@link OptimizedCallTarget} is
     * {@linkplain #isSubmittedForCompilation() submited for compilation}.<br/>
     *
     * It is only set to non-null in {@link #compile(boolean)} in a synchronized block.
     *
     * It is only {@linkplain #resetCompilationTask() set to null} by the
     * {@linkplain CompilationTask task} itself when: 1) The task is canceled before the compilation
     * has started, or 2) The compilation has finished (successfully or not). Canceling the task
     * after the compilation has started does not reset the task until the compilation finishes.
     */
    private volatile CompilationTask compilationTask;

    private int successfulCompilationsCount;

    private volatile boolean needsSplit;

    /**
     * The engine data associated with this call target. Used to cache option lookups and to gather
     * engine specific statistics.
     */
    public final EngineData engine;

    /**
     * Only set for a source CallTarget, when
     * {@code rootNode.isCloningAllowed() && !rootNode.isCloneUninitializedSupported()}.
     */
    private volatile RootNode uninitializedRootNode;

    /**
     * Source CallTarget if this target is a split CallTarget, null if this target is a source
     * CallTarget.
     */
    private final OptimizedCallTarget sourceCallTarget;

    /**
     * The speculation log to keep track of assumptions taken and failed for previous compilations.
     */
    protected volatile SpeculationLog speculationLog;

    /**
     * When this call target is inlined, the inlining InstalledCode registers this assumption. It
     * gets invalidated when a node rewrite in this call target is performed. This ensures that all
     * compiled methods that inline this call target are properly invalidated.
     */
    /*
     * Accessed reflectively by the Truffle compiler. See KnownTruffleTypes.
     */
    private volatile Assumption nodeRewritingAssumption;

    /**
     * When this call target is compiled, the resulting InstalledCode registers this assumption. It
     * gets invalidated when this call target is invalidated.
     */
    /*
     * Accessed reflectively by the Truffle compiler. See KnownTruffleTypes.
     */
    private volatile Assumption validRootAssumption;

    /**
     * Traversing the AST to cache non trivial nodes is expensive so we don't want to repeat it only
     * if the AST changes.
     */
    private volatile int cachedNonTrivialNodeCount = -1;

    /**
     * Number of known direct call sites of this call target. Used in splitting and inlinig
     * heuristics.
     */
    private volatile int callSitesKnown;

    private volatile String nameCache;
    private final int uninitializedNodeCount;

    private volatile WeakReference<OptimizedDirectCallNode> singleCallNode = NO_CALL;
    volatile List<OptimizedCallTarget> blockCompilations;
    public final long id;
    private static final AtomicLong ID_COUNTER = new AtomicLong(0);

    @SuppressWarnings("this-escape")
    protected OptimizedCallTarget(OptimizedCallTarget sourceCallTarget, RootNode rootNode) {
        assert sourceCallTarget == null || sourceCallTarget.sourceCallTarget == null : "Cannot create a clone of a cloned CallTarget";
        this.sourceCallTarget = sourceCallTarget;
        /*
         * Don't share the source's speculation log. Different splits of the same call target can be
         * very different. Moreover, the signatures used for speculations of the deopt cycle
         * detection algorithm don't include call target ids, so two same compilations of two
         * different splits of the same call target would produce a false positive if the
         * speculation log was shared.
         */
        this.speculationLog = null;
        this.rootNode = rootNode;
        this.engine = OptimizedTVMCI.getEngineData(rootNode);
        this.resetCompilationProfile();
        // Do not adopt children of OSRRootNodes; we want to preserve the parent of the child
        // node(s).
        this.uninitializedNodeCount = uninitializedNodeCount(rootNode);
        id = ID_COUNTER.getAndIncrement();
    }

    protected OptimizedCallTarget(EngineData engine) {
        this.speculationLog = null;
        this.rootNode = null;
        this.engine = engine;
        this.resetCompilationProfile();
        this.uninitializedNodeCount = 0;
        this.sourceCallTarget = null;
        // Do not adopt children of OSRRootNodes; we want to preserve the parent of the child
        // node(s).
        id = ID_COUNTER.getAndIncrement();
    }

    private int uninitializedNodeCount(RootNode rootNode) {
        if (isOSR()) {
            return -1;
        }
        int childrenCount = OptimizedRuntimeAccessor.NODES.adoptChildrenAndCount(rootNode);
        int size = OptimizedRuntimeAccessor.NODES.computeSize(rootNode);
        return size > 0 ? size : childrenCount;
    }

    @Override
    public boolean prepareForCompilation(boolean rootCompilation, int compilationTier, boolean lastTier) {
        RootNode root = this.rootNode;
        if (root == null) {
            throw CompilerDirectives.shouldNotReachHere("Initialization call targets cannot be compiled.");
        }

        if (!initialized && !isOSR() && !isPartialBlock()) {
            /*
             * We must not compile a method that was not yet initialized, as they may likely
             * deoptimize and their instrumentation is not yet attached. OSR and partial blocks do
             * not need initialization.
             */
            return false;
        }

        TruffleLanguage<?> language = engine.getLanguage(this);
        Object previous = language == null ? null : engine.enterLanguage(language);
        try {
            boolean result = OptimizedRuntimeAccessor.NODES.prepareForCompilation(root, rootCompilation, compilationTier, lastTier);
            if (result) {
                if (nodeRewritingAssumption == null) {
                    initializeNodeRewritingAssumption();
                }
                if (validRootAssumption == null) {
                    initializeValidRootAssumption();
                }
            }
            return result;
        } finally {
            if (language != null) {
                engine.leaveLanguage(language, previous);
            }
        }
    }

    @Override
    public boolean isTrivial() {
        return OptimizedRuntimeAccessor.NODES.isTrivial(rootNode);
    }

    private FrameDescriptor getParentFrameDescriptor() {
        return OptimizedRuntimeAccessor.NODES.getParentFrameDescriptor(rootNode);
    }

    /**
     * We intentionally do not synchronize here since as it's not worth the sync costs.
     */
    public final void dequeueInlined() {
        if (!dequeueInlined) {
            dequeueInlined = true;
            cancelCompilation("Target inlined into only caller");
        }
    }

    /**
     * @return an existing or the newly initialized node rewriting assumption.
     */
    private Assumption initializeNodeRewritingAssumption() {
        return initializeAssumption(NODE_REWRITING_ASSUMPTION_UPDATER, NODE_REWRITING_ASSUMPTION_NAME);
    }

    private Assumption initializeAssumption(AtomicReferenceFieldUpdater<OptimizedCallTarget, Assumption> updater, String name) {
        Assumption newAssumption = runtime().createAssumption(!getOptionValue(OptimizedRuntimeOptions.TraceAssumptions) ? name : name + " of " + rootNode);
        if (updater.compareAndSet(this, null, newAssumption)) {
            return newAssumption;
        } else { // if CAS failed, assumption is already initialized; cannot be null after that.
            return Objects.requireNonNull(updater.get(this));
        }
    }

    /** Invalidate node rewriting assumption iff it has been initialized. */
    private void invalidateNodeRewritingAssumption() {
        invalidateAssumption(NODE_REWRITING_ASSUMPTION_UPDATER, "");
    }

    private boolean invalidateAssumption(AtomicReferenceFieldUpdater<OptimizedCallTarget, Assumption> updater, CharSequence reason) {
        Assumption oldAssumption = updater.getAndUpdate(this, prev -> (prev == null) ? null : runtime().createAssumption(prev.getName()));
        if (oldAssumption == null) {
            return false;
        }
        oldAssumption.invalidate((reason != null) ? reason.toString() : "");
        return true;
    }

    /** @return an existing or the newly initialized valid root assumption. */
    private Assumption initializeValidRootAssumption() {
        return initializeAssumption(VALID_ROOT_ASSUMPTION_UPDATER, VALID_ROOT_ASSUMPTION_NAME);
    }

    /** Invalidate valid root assumption iff it has been initialized. */
    private boolean invalidateValidRootAssumption(CharSequence reason) {
        return invalidateAssumption(VALID_ROOT_ASSUMPTION_UPDATER, reason);
    }

    @Override
    public final RootNode getRootNode() {
        return rootNode;
    }

    public final void resetCompilationProfile() {
        this.callCount = 0;
        this.callAndLoopCount = 0;
        this.successfulCompilationsCount = 0;
    }

    @Override
    public final Object call(Object... args) {
        // Use the encapsulating node as call site and clear it inside as we cross the call boundary
        EncapsulatingNodeReference encapsulating = EncapsulatingNodeReference.getCurrent();
        Node location = encapsulating.set(null);
        try {
            if (CompilerDirectives.isPartialEvaluationConstant(this)) {
                return callDirect(location, -1, args);
            } else {
                return callIndirect(location, -1, args);
            }
        } catch (Throwable t) {
            Throwable profiled = profileExceptionType(t);
            OptimizedRuntimeAccessor.LANGUAGE.addStackFrameInfo(location, null, profiled, null);
            throw OptimizedCallTarget.rethrow(profiled);
        } finally {
            encapsulating.set(location);
        }
    }

    @Override
    public final Object call(Node location, Object... args) {
        try {
            if (CompilerDirectives.isPartialEvaluationConstant(this)) {
                return callDirect(location, -1, args);
            } else {
                return callIndirect(location, -1, args);
            }
        } catch (Throwable t) {
            Throwable profiled = profileExceptionType(t);
            OptimizedRuntimeAccessor.LANGUAGE.addStackFrameInfo(location, null, profiled, null);
            throw OptimizedCallTarget.rethrow(profiled);
        }
    }

    @Override
    public final Object call(Node location, int bytecodeIndex, Object[] args) {
        try {
            if (CompilerDirectives.isPartialEvaluationConstant(this)) {
                return callDirect(location, bytecodeIndex, args);
            } else {
                return callIndirect(location, bytecodeIndex, args);
            }
        } catch (Throwable t) {
            Throwable profiled = profileExceptionType(t);
            OptimizedRuntimeAccessor.LANGUAGE.addStackFrameInfo(location, null, profiled, null, bytecodeIndex);
            throw OptimizedCallTarget.rethrow(profiled);
        }
    }

    @Override
    public final Object callRoot(Node location, int bytecodeIndex, RootNode root, Object[] arguments) {
        FrameWithoutBoxing frame = null;
        assert root == rootNode;
        if (!HostCompilerDirectives.inInterpreterFastPath() || isValid()) {
            try {
                return call(location, bytecodeIndex, arguments);
            } finally {
                // reachability fences keep the values available to frame iteration
                Reference.reachabilityFence(location);
                Reference.reachabilityFence(root);
                /*
                 * Even this null local must remain available to stack walking: it marks the regular
                 * call-target path, whose guest frame is already recorded by executeRootNode.
                 */
                Reference.reachabilityFence(frame);
                reachabilityFence(bytecodeIndex);
            }
        }
        if (TruffleOptions.AOT) {
            ensureStackSpace(engine.interpreterCallStackHeadRoom);
        }
        ensureInitialized();
        profileArguments(arguments);
        int intCallCount = this.callCount;
        this.callCount = intCallCount == Integer.MAX_VALUE ? intCallCount : ++intCallCount;
        int intLoopCallCount = this.callAndLoopCount;
        this.callAndLoopCount = intLoopCallCount == Integer.MAX_VALUE ? intLoopCallCount : ++intLoopCallCount;
        if (shouldCompileImpl(intCallCount, intLoopCallCount)) {
            compileQueuedByHotness(!engine.multiTier);
        }
        frame = createFrame(root.getFrameDescriptor(), arguments);
        try {
            Object result;
            try {
                result = executeRootNode(root, frame);
            } finally {
                TruffleSafepoint.poll(root);
            }
            profileReturnValue(result);
            return result;
        } catch (Throwable t) {
            throw handleException(frame, t, location, bytecodeIndex);
        } finally {
            // reachability fences keep the values available to frame iteration
            Reference.reachabilityFence(location);
            Reference.reachabilityFence(root);
            Reference.reachabilityFence(frame);
            reachabilityFence(bytecodeIndex);
        }
    }

    // A guest stack marker must identify execution, not callRoot's regular call-target path.
    private static Object executeRootNode(RootNode root, FrameWithoutBoxing frame) {
        return root.execute(frame);
    }

    private static void reachabilityFence(@SuppressWarnings("unused") int local) {
    }

    // Note: {@code PartialEvaluator} looks up this method by name and signature.
    public final Object callIndirect(Node location, int bytecodeIndex, Object[] args) {
        /*
         * Indirect calls should not invalidate existing compilations of the callee, and the callee
         * should still be able to use profiled arguments until an incompatible argument is passed.
         * So we profile arguments for indirect calls too, but behind a truffle boundary.
         * Stack walking reads bytecodeIndex from this host Java frame, not the Truffle frame.
         */
        profileIndirectArguments(args);
        try {
            return doInvoke(args);
        } finally {
            Reference.reachabilityFence(location);
            reachabilityFence(bytecodeIndex);
        }
    }

    /**
     * In compiled code, this is only used if the callee is <i>not</i> inlined. If the callee is
     * inlined, {@link #callInlined(Node, int, Object[])} is used instead, which does not profile
     * arguments, as it is estimated redundant. See the docs of {@link OptimizedCallTarget}.
     */
    // Note: {@code PartialEvaluator} looks up this method by name and signature.
    public final Object callDirect(Node location, int bytecodeIndex, Object[] args) {
        // Stack walking reads bytecodeIndex from this host Java frame, not the Truffle frame.
        CompilerAsserts.partialEvaluationConstant(this);
        try {
            profileArguments(args);
            Object result = doInvoke(args);
            if (CompilerDirectives.inCompiledCode()) {
                result = injectReturnValueProfile(result);
            }
            return result;
        } finally {
            Reference.reachabilityFence(location);
            reachabilityFence(bytecodeIndex);
        }
    }

    // Note: {@code PartialEvaluator} looks up this method by name and signature.
    public final Object callInlined(Node location, int bytecodeIndex, Object[] arguments) {
        CompilerAsserts.partialEvaluationConstant(this);
        try {
            ensureInitialized();
            return executeRootNode(createFrame(getRootNode().getFrameDescriptor(), arguments), getTier());
        } finally {
            // this is needed to keep the values from being cleared as non-live locals
            Reference.reachabilityFence(location);
            reachabilityFence(bytecodeIndex);
        }
    }

    private static CompilationState getTier() {
        if (CompilerDirectives.inCompiledCode()) {
            if (CompilerDirectives.hasNextTier()) {
                if (CompilerDirectives.inCompilationRoot()) {
                    return CompilationState.FIRST_TIER_ROOT;
                } else {
                    return CompilationState.FIRST_TIER_INLINED;
                }
            } else {
                if (CompilerDirectives.inCompilationRoot()) {
                    return CompilationState.LAST_TIER_ROOT;
                } else {
                    return CompilationState.LAST_TIER_INLINED;
                }
            }
        } else {
            return CompilationState.INTERPRETED;
        }
    }

    // This call method is hidden from stack traces.
    public final Object callOSR(Object... args) {
        return doInvoke(args);
    }

    /**
     * Overridden by SVM.
     */
    protected Object doInvoke(Object[] args) {
        return callBoundary(args);
    }

    @TruffleCallBoundary
    @HostCompilerDirectives.InliningRoot
    protected final Object callBoundary(Object[] args) {
        /*
         * Note this method compiles without any inlining or other optimizations. It is therefore
         * important that this method stays small. It is compiled as a special stub that calls into
         * the optimized code or if the call target is not yet optimized calls into profiledPERoot
         * directly. In order to avoid deoptimizations in this method it has optimizations disabled.
         * Any additional code here will likely have significant impact on the interpreter call
         * performance.
         */
        if (interpreterCall()) {
            return doInvoke(args);
        }
        return profiledPERoot(args);
    }

    @SuppressWarnings("unused")
    private static void ensureStackSpace(long stackSpace) {
        /*
         * Intentionally empty. It does nothing on HotSpot. On SVM it is substituted by a method
         * that actually does a stack space check.
         */
    }

    private boolean interpreterCall() {
        if (TruffleOptions.AOT) {
            ensureStackSpace(engine.interpreterCallStackHeadRoom);
        }
        boolean bypassedInstalledCode = false;
        if (isValid()) {
            // Native entry stubs were deoptimized => reinstall.
            runtime().bypassedInstalledCode(this);
            bypassedInstalledCode = true;
        }
        ensureInitialized();

        // Branchless saturating increment. If the increment overflows, the sign-extension term
        // wraps the counter back to Integer.MAX_VALUE and avoids exception-based overflow handling.
        int intCallCount = this.callCount;
        intCallCount = (intCallCount + 1) + ((intCallCount + 1) >> 31);
        int intLoopCallCount = this.callAndLoopCount;
        intLoopCallCount = (intLoopCallCount + 1) + ((intLoopCallCount + 1) >> 31);
        this.callCount = intCallCount;
        this.callAndLoopCount = intLoopCallCount;

        // Check if call target is hot enough to compile
        if (shouldCompileImpl(intCallCount, intLoopCallCount)) {
            boolean isCompiled = compileQueuedByHotness(!engine.multiTier);
            /*
             * If we bypassed the installed code chances are high that the code is currently being
             * debugged. This means that returning true for the interpreter call will retry the call
             * boundary. If the call boundary is retried and debug stepping would invalidate the
             * entry stub again then this leads to an inconvenient stack overflow error. In order to
             * avoid this we just do not return true and wait for the second execution to jump to
             * the optimized code. In practice the installed code should rarely be bypassed.
             *
             * This is only important for HotSpot. We can safely ignore this behavior for SVM as
             * there is no regular JDWP debugging supported.
             */
            return isCompiled && (TruffleOptions.AOT || !bypassedInstalledCode);
        }
        return false;
    }

    private boolean shouldCompileImpl(int intCallCount, int intLoopCallCount) {
        return !compilationFailed //
                        && !isSubmittedForCompilation() //
                        /*
                         * Compilation of OSR loop nodes is managed separately.
                         */
                        && !isOSR() //
                        && intCallCount >= engine.callThresholdInInterpreter //
                        && intLoopCallCount >= scaledThreshold(engine.callAndLoopThresholdInInterpreter); //
    }

    public static int scaledThreshold(int callAndLoopThresholdInInterpreter) {
        return FixedPointMath.multiply(runtime().compilationThresholdScale(), callAndLoopThresholdInInterpreter);
    }

    public final boolean shouldCompile() {
        return !isValid() && shouldCompileImpl(this.callCount, this.callAndLoopCount);
    }

    public final boolean wasExecuted() {
        return this.callCount > 0 || this.callAndLoopCount > 0;
    }

    // Note: {@code PartialEvaluator} looks up this method by name and signature.
    @HostCompilerDirectives.InliningCutoff
    protected final Object profiledPERoot(Object[] originalArguments) {
        Object[] args = originalArguments;
        if (!CompilerDirectives.inInterpreter() && CompilerDirectives.hasNextTier()) {
            firstTierCall();
        }
        args = injectArgumentsProfile(originalArguments);
        Object result = executeRootNode(createFrame(getRootNode().getFrameDescriptor(), args), getTier());
        profileReturnValue(result);
        return result;
    }

    private boolean firstTierCall() {
        // this is partially evaluated so the second part should fold to a constant.
        // Branchless saturating increment. If the increment overflows, the sign-extension term
        // wraps the counter back to Integer.MAX_VALUE and avoids exception-based overflow handling.
        int firstTierCallCount = this.callCount;
        firstTierCallCount = (firstTierCallCount + 1) + ((firstTierCallCount + 1) >> 31);
        int firstTierLoopCallCount = this.callAndLoopCount;
        firstTierLoopCallCount = (firstTierLoopCallCount + 1) + ((firstTierLoopCallCount + 1) >> 31);
        this.callCount = firstTierCallCount;
        this.callAndLoopCount = firstTierLoopCallCount;
        if (firstTierCallCount >= engine.callThresholdInFirstTier //
                        && firstTierLoopCallCount >= scaledThreshold(engine.callAndLoopThresholdInFirstTier) //
                        && !compilationFailed //
                        && !isSubmittedForCompilation()) {
            return lastTierCompile();
        }
        return false;
    }

    @TruffleBoundary
    private boolean lastTierCompile() {
        return compileQueuedByHotness(true);
    }

    @HostCompilerDirectives.InliningCutoff
    private boolean compileQueuedByHotness(boolean lastTierCompilation) {
        return compile(lastTierCompilation, CompilationTask.SubmissionReason.HOTNESS);
    }

    private void propagateCallAndLoopCount() {
        WeakReference<OptimizedDirectCallNode> currentSingleCallNode = this.singleCallNode;
        // Since getParentFrameDescriptor is expensive we do these checks before that call
        if (!engine.propagateCallAndLoopCount || currentSingleCallNode == MULTIPLE_CALLS || currentSingleCallNode == NO_CALL) {
            return;
        }
        final FrameDescriptor parentFrameDescriptor = getParentFrameDescriptor();
        if (parentFrameDescriptor == null) {
            return;
        }
        int depth = 0;
        do {
            OptimizedDirectCallNode callerCallNode = currentSingleCallNode.get();
            if (callerCallNode == null) {
                return;
            }
            RootNode callerRootNode = callerCallNode.getRootNode();
            if (callerRootNode == null) {
                return;
            }
            OptimizedCallTarget callerCallTarget = (OptimizedCallTarget) callerRootNode.getCallTarget();
            // Recursive
            if (this.isSameOrSplit(callerCallTarget)) {
                return;
            }
            if (callerCallTarget.frameDescriptorEquals(parentFrameDescriptor)) {
                callerCallNode.forceInlining();
                int oldLoopCallCount = callerCallTarget.callAndLoopCount;
                int newLoopCallCount = oldLoopCallCount + this.callAndLoopCount;
                callerCallTarget.callAndLoopCount = newLoopCallCount >= oldLoopCallCount ? newLoopCallCount : Integer.MAX_VALUE;
                return;
            }
            currentSingleCallNode = callerCallTarget.singleCallNode;
            depth++;
        } while (depth < engine.propagateCallAndLoopCountMaxDepth &&
                        currentSingleCallNode != NO_CALL &&
                        currentSingleCallNode != MULTIPLE_CALLS);
    }

    private boolean frameDescriptorEquals(FrameDescriptor parentFrameDescriptor) {
        assert parentFrameDescriptor != null;
        if (parentFrameDescriptor.equals(rootNode.getFrameDescriptor())) {
            return true;
        }
        if (isSplit()) {
            RootNode sourceRootNode = sourceCallTarget.getRootNode();
            return parentFrameDescriptor.equals(sourceRootNode.getFrameDescriptor());
        }
        return false;
    }

    private Object executeRootNode(VirtualFrame frame, CompilationState tier) {
        try {
            try {
                return rootNode.execute(frame);
            } finally {
                TruffleSafepoint.poll(rootNode);
            }
        } catch (Throwable t) {
            throw handleException(frame, t);
        } finally {
            if (CompilerDirectives.inInterpreter() && tier != CompilationState.INTERPRETED) {
                notifyDeoptimized(frame);
            }
            // reachability fence is needed to keep the values from being cleared as non-live locals
            Reference.reachabilityFence(frame);
            Reference.reachabilityFence(this);
            Reference.reachabilityFence(tier);
        }
    }

    private RuntimeException handleException(VirtualFrame frame, Throwable t) {
        return handleException(frame, t, null, -1);
    }

    private RuntimeException handleException(VirtualFrame frame, Throwable t, Node location, int bytecodeIndex) {
        Throwable profiledT = profileExceptionType(t);
        VirtualFrame effectiveFrame = frame;
        if (rootNode instanceof BaseOSRRootNode osrRootNode) {
            effectiveFrame = osrRootNode.getFrame(frame);
        }
        OptimizedRuntimeAccessor.LANGUAGE.addStackFrameInfo(location, this, profiledT, effectiveFrame, bytecodeIndex);
        throw rethrow(profiledT);
    }

    protected void notifyDeoptimized(VirtualFrame frame) {
        runtime().getListener().onCompilationDeoptimized(this, frame, null);
    }

    protected static OptimizedTruffleRuntime runtime() {
        return (OptimizedTruffleRuntime) Truffle.getRuntime();
    }

    public final void ensureInitialized() {
        if (!initialized) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            initialize(true);
        }
    }

    public final boolean isInitialized() {
        return initialized;
    }

    synchronized void initialize(boolean validate) {
        if (!initialized) {
            if (isSourceCallTarget() && rootNode.isCloningAllowed() && !OptimizedRuntimeAccessor.NODES.isCloneUninitializedSupported(rootNode)) {
                // We are the source CallTarget, so make a copy.
                this.uninitializedRootNode = NodeUtil.cloneNode(rootNode);
            }

            assert !validate || OptimizedRuntimeAccessor.NODES.getCallTargetWithoutInitialization(rootNode) == this : "Call target out of sync.";

            OptimizedRuntimeAccessor.INSTRUMENT.onFirstExecution(getRootNode(), validate);
            this.initializedTimestamp = System.nanoTime();
            initialized = true;
        }
    }

    public final OptionValues getOptionValues() {
        return engine.getEngineOptions();
    }

    public final <T> T getOptionValue(OptionKey<T> key) {
        return getOptionValues().get(key);
    }

    /**
     * Returns <code>true</code> if this target can be compiled in principle, else
     * <code>false</code>.
     */
    final boolean acceptForCompilation() {
        // We use #toString here (rather than rootNode.getName) since that is what is printed in the
        // compilation logs
        return engine.acceptForCompilation(this);
    }

    final boolean isCompilationFailed() {
        return compilationFailed;
    }

    public boolean canBeInlined() {
        return canBeInlined;
    }

    private CompilationActivityMode getCompilationActivityMode() {
        CompilationActivityMode compilationActivityMode = runtime().getCompilationActivityMode();
        long stoppedTime = runtime().stoppedCompilationTime().get();
        if (compilationActivityMode == CompilationActivityMode.STOP_COMPILATION) {
            if (stoppedTime != 0 && System.currentTimeMillis() - stoppedTime > engine.stoppedCompilationRetryDelay) {
                runtime().stoppedCompilationTime().compareAndSet(stoppedTime, 0);
                // Try again every StoppedCompilationRetryDelay milliseconds to potentially trigger
                // a code cache sweep.
                compilationActivityMode = CompilationActivityMode.RUN_COMPILATION;
            }
        }

        switch (compilationActivityMode) {
            case RUN_COMPILATION:
                // This is the common case - compilations are not stopped.
                return CompilationActivityMode.RUN_COMPILATION;
            case STOP_COMPILATION:
                if (stoppedTime == 0) {
                    runtime().stoppedCompilationTime().compareAndSet(0, System.currentTimeMillis());
                }
                // Flush the compilations queue for now. There's still a chance that compilation
                // will be re-enabled eventually, if the hosts code cache can be cleaned up.
                Collection<OptimizedCallTarget> targets = runtime().getCompileQueue().getQueuedTargets(null);
                // If there's just a single compilation target in the queue, the chance is high that
                // it is the one we've just added after the StoppedCompilationRetryDelay ran out, so
                // keep it to potentially trigger a code cache sweep.
                if (targets.size() > 1) {
                    for (OptimizedCallTarget target : targets) {
                        target.cancelCompilation("Compilation temporary disabled due to full code cache.");
                    }
                }
                return CompilationActivityMode.STOP_COMPILATION;
            case SHUTDOWN_COMPILATION:
                // Compilation was shut down permanently because the hosts code cache ran full and
                // the host was configured without support for code cache sweeping.
                TruffleLogger logger = engine.getLogger("engine");
                // The logger can be null if the engine is closed.
                if (logger != null && engine.logShutdownCompilations().compareAndExchange(true, false)) {
                    logger.log(Level.WARNING, "Truffle compilations permanently disabled because of full code cache. " +
                                    "Increase the code cache size using '-XX:ReservedCodeCacheSize=' and/or run with '-XX:+UseCodeCacheFlushing -XX:+MethodFlushing'.");
                }
                // Flush the compilation queue and mark all methods as not compilable.
                for (OptimizedCallTarget target : runtime().getCompileQueue().getAllTargets(null)) {
                    target.cancelCompilation("Compilation permanently disabled due to full code cache.");
                    target.compilationFailed = true;
                }
                return CompilationActivityMode.SHUTDOWN_COMPILATION;
            default:
                throw CompilerDirectives.shouldNotReachHere("Invalid compilation activity mode: " + compilationActivityMode);
        }
    }

    /**
     * Returns <code>true</code> if the call target was already compiled or was compiled
     * synchronously. Returns <code>false</code> if compilation was not scheduled or is happening in
     * the background. Use {@link #isSubmittedForCompilation()} to find out whether it is submitted
     * for compilation.
     */
    public final boolean compile(boolean lastTierCompilation) {
        return compile(lastTierCompilation, CompilationTask.SubmissionReason.EXPLICIT);
    }

    private boolean compile(boolean lastTierCompilation, CompilationTask.SubmissionReason submissionReason) {
        boolean lastTier = !engine.firstTierOnly && lastTierCompilation;
        if (!needsCompile(lastTier)) {
            return true;
        }

        if (!isSubmittedForCompilation()) {
            // Warmup may still switch a language to single-context mode. Defer compilation
            // without marking the warmed target as permanently ineligible for compilation.
            Object polyglotEngine = engine.getPolyglotEngine();
            if (polyglotEngine != null && OptimizedRuntimeAccessor.ENGINE.isPreparingExplicitEngine(polyglotEngine)) {
                return false;
            }
            if (!acceptForCompilation()) {
                // do not try to compile again
                compilationFailed = true;
                return false;
            }

            CompilationActivityMode cam = getCompilationActivityMode();
            if (cam != CompilationActivityMode.RUN_COMPILATION) {
                if (cam == CompilationActivityMode.SHUTDOWN_COMPILATION) {
                    // Compilation was shut down permanently.
                    compilationFailed = true;
                }
                return false;
            }

            CompilationTask task = null;
            // Do not try to compile this target concurrently,
            // but do not block other threads if compilation is not asynchronous.
            synchronized (this) {
                if (!needsCompile(lastTier)) {
                    return true;
                }

                ensureInitialized();
                if (!isSubmittedForCompilation()) {
                    if (lastTier) {
                        propagateCallAndLoopCount();
                    }
                    if (!wasExecuted() && !engine.backgroundCompilation) {
                        prepareForAOTImpl();
                    }

                    try {
                        assert compilationTask == null;
                        if (engine.maximumCompilations >= 0 && successfulCompilationsCount >= engine.maximumCompilations) {
                            compilationFailed = true;
                            runtime().getListener().onCompilationStarted(this, new PresubmitFailureCompilationTask(engine.firstTierOnly, lastTier));
                            String failureReason = String.format("Maximum compilation count %d reached.", engine.maximumCompilations);
                            runtime().getListener().onCompilationFailed(this, failureReason, true, true,
                                            lastTier ? 2 : 1, null);
                            handleCompilationFailure(() -> failureReason, false, true, true);
                            return false;
                        }

                        if (engine.isClosed()) {
                            /*
                             * This should not happen in practice, but for testing when call targets
                             * escape the boundary of an engine this can in theory happen. So we
                             * check for this defensively.
                             */
                            return false;
                        }

                        this.compilationTask = task = runtime().submitForCompilation(this, lastTier, submissionReason);
                    } catch (RejectedExecutionException e) {
                        return false;
                    }
                }
            }
            if (task != null) {
                runtime().getListener().onCompilationQueued(this, lastTier ? 2 : 1);
                return maybeWaitForTask(task);
            }
        }
        return false;
    }

    public final boolean maybeWaitForTask(CompilationTask task) {
        boolean mayBeAsynchronous = engine.backgroundCompilation;
        runtime().finishCompilation(this, task, mayBeAsynchronous);
        // not async compile and compilation successful
        return !mayBeAsynchronous && isValid();
    }

    public final boolean needsCompile(boolean isLastTierCompilation) {
        return !isValid() || (engine.multiTier && isLastTierCompilation && !isValidLastTier());
    }

    public final boolean isSubmittedForCompilation() {
        return compilationTask != null;
    }

    public final void waitForCompilation() {
        CompilationTask task = compilationTask;
        if (task != null) {
            runtime().finishCompilation(this, task, false);
        }
    }

    boolean isCompiling() {
        return getCompilationTask() != null;
    }

    /**
     * Gets the address of the machine code for this call target. A non-zero return value denotes
     * the contiguous memory block containing the machine code but does not necessarily represent an
     * entry point for the machine code or even the address of executable instructions. This value
     * is only for informational purposes (e.g., use in a log message).
     */
    public abstract long getCodeAddress();

    /**
     * Determines if this call target has valid machine code that can be entered attached to it.
     */
    public abstract boolean isValid();

    /**
     * Determines if this call target has valid machine code attached to it, and that this code was
     * compiled in the last tier.
     */
    public abstract boolean isValidLastTier();

    /**
     * Invalidates this call target by invalidating any machine code attached to it.
     *
     * @param reason a textual description of the reason why the machine code was invalidated. May
     *            be {@code null}.
     *
     * @return imprecise: whether code has possibly been invalidated or a compilation has been
     *         cancelled. Returns {@code false} only if both are guaranteed to not have happened,
     *         {@code true} otherwise.
     */
    public final boolean invalidate(CharSequence reason) {
        cachedNonTrivialNodeCount = -1;
        boolean invalidated = invalidateValidRootAssumption(reason);
        return cancelCompilation(reason) || invalidated;
    }

    final OptimizedCallTarget cloneUninitialized() {
        assert !isSplit() : "Cannot clone a clone.";
        ensureInitialized();
        RootNode clonedRoot = OptimizedRuntimeAccessor.NODES.cloneUninitialized(this, rootNode, uninitializedRootNode);
        return (OptimizedCallTarget) clonedRoot.getCallTarget();
    }

    /**
     * Gets the speculation log used to collect all failed speculations in the compiled code for
     * this call target. Note that this may differ from the speculation log
     * {@linkplain TruffleCompilable#getCompilationSpeculationLog() used for compilation}.
     */
    public SpeculationLog getSpeculationLog() {
        if (speculationLog == null) {
            SPECULATION_LOG_UPDATER.compareAndSet(this, null, ((OptimizedTruffleRuntime) Truffle.getRuntime()).createSpeculationLog());
        }
        return speculationLog;
    }

    final void setSpeculationLog(SpeculationLog speculationLog) {
        this.speculationLog = speculationLog;
    }

    @Override
    public final JavaConstant asJavaConstant() {
        return OptimizedTruffleRuntime.getRuntime().forObject(this);
    }

    @SuppressWarnings({"unchecked"})
    static <E extends Throwable> RuntimeException rethrow(Throwable ex) throws E {
        throw (E) ex;
    }

    @Override
    public final boolean isSameOrSplit(TruffleCompilable ast) {
        if (!(ast instanceof OptimizedCallTarget)) {
            return false;
        }
        OptimizedCallTarget other = (OptimizedCallTarget) ast;
        return this == other || this == other.sourceCallTarget || other == this.sourceCallTarget ||
                        (this.sourceCallTarget != null && other.sourceCallTarget != null && this.sourceCallTarget == other.sourceCallTarget);
    }

    @Override
    public boolean cancelCompilation(CharSequence reason) {
        if (!initialized) {
            /* no cancellation necessary if the call target was initialized */
            return false;
        }

        CompilationTask task = this.compilationTask;
        if (task != null && cancelAndResetCompilationTask()) {
            runtime().getListener().onCompilationDequeued(this, null, reason, task.tier());
            return true;
        }
        return false;
    }

    private boolean cancelAndResetCompilationTask() {
        CompilationTask task;
        synchronized (this) {
            task = this.compilationTask;
            if (task != null) {
                return task.cancel();
            }
        }
        return false;
    }

    /**
     * Computes block compilation using {@link BlockNode} APIs. If no block node is used in the AST
     * or block node compilation is disabled then this method always returns <code>false</code>.
     */
    public final boolean computeBlockCompilations() {
        if (blockCompilations == null) {
            this.blockCompilations = OptimizedBlockNode.preparePartialBlockCompilations(this);
            if (!blockCompilations.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void onCompilationSuccess(int compilationTier, boolean lastTier) {
        successfulCompilationsCount++;
    }

    @Override
    public int getSuccessfulCompilationCount() {
        return successfulCompilationsCount;
    }

    @Override
    public final boolean onInvalidate(Object source, CharSequence reason, boolean wasActive) {
        cachedNonTrivialNodeCount = -1;
        if (wasActive) {
            OptimizedTruffleRuntime.getRuntime().getListener().onCompilationInvalidated(this, source, reason);
        }
        return cancelCompilation(reason) || wasActive;
    }

    @Override
    public final void onCompilationFailed(Supplier<String> serializedException, boolean silent, boolean bailout, boolean permanentBailout, boolean graphTooBig) {
        if (graphTooBig) {
            if (computeBlockCompilations()) {
                // retry compilation
                return;
            }
        }

        handleCompilationFailure(serializedException, silent, bailout, permanentBailout);
    }

    private void handleCompilationFailure(Supplier<String> serializedException, boolean silent, boolean bailout, boolean permanentBailout) {
        ExceptionAction action;
        if (bailout && !permanentBailout) {
            /*
             * Non-permanent bailouts are expected cases. A non-permanent bailout would be for
             * example class redefinition during code installation. As opposed to permanent
             * bailouts, non-permanent bailouts will trigger recompilation and are not considered a
             * failure state.
             */
            action = ExceptionAction.Silent;
        } else {
            compilationFailed = true;
            canBeInlined = false;
            action = silent ? ExceptionAction.Silent : engine.compilationFailureAction;
        }

        if (action == ExceptionAction.Throw) {
            final InternalError error = new InternalError(serializedException.get());
            throw new OptimizationFailedException(error, this);
        }
        if (action.ordinal() >= ExceptionAction.Print.ordinal()) {
            OptimizedTruffleRuntime rt = runtime();
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("AST", getNonTrivialNodeCount());
            rt.logEvent(this, 0, "opt fail", toString(), properties, serializedException.get());
            if (action == ExceptionAction.ExitVM) {
                log(String.format("Exiting VM due to %s", "engine.CompilationFailureAction=ExitVM"));
                System.exit(-1);
            }
        }
    }

    public final void log(String message) {
        runtime().log(this, message);
    }

    @Override
    public final int getKnownCallSiteCount() {
        return callSitesKnown;
    }

    public final OptimizedCallTarget getSourceCallTarget() {
        return sourceCallTarget;
    }

    @Override
    public final String getName() {
        CompilerAsserts.neverPartOfCompilation();
        String result = nameCache;
        if (result == null) {
            result = rootNode.toString();
            if (isSplit()) {
                result += " <split-" + id + ">";
            }
            nameCache = result;
        }
        return result;
    }

    @Override
    public final String toString() {
        return getName();
    }

    /**
     * Intrinsifiable compiler directive to tighten the type information for {@code args}. This
     * intrinsic only applies during runtime compilation.
     *
     * @param length the length of {@code args} that is guaranteed to be final at compile time
     */
    static final Object[] castArrayFixedLength(Object[] args, int length) {
        return args;
    }

    /**
     * Intrinsifiable compiler directive to tighten the type information for {@code value}. This
     * intrinsic only applies during runtime compilation.
     *
     * @param type the type the compiler should assume for {@code value}
     * @param condition the condition that guards the assumptions expressed by this directive
     * @param nonNull the nullness info the compiler should assume for {@code value}
     * @param exact if {@code true}, the compiler should assume exact type info
     */
    @SuppressWarnings({"unchecked"})
    static <T> T unsafeCast(Object value, Class<T> type, boolean condition, boolean nonNull, boolean exact) {
        return (T) value;
    }

    /**
     * Intrinsifiable compiler directive for creating a frame.
     */
    public static FrameWithoutBoxing createFrame(FrameDescriptor descriptor, Object[] args) {
        return new FrameWithoutBoxing(descriptor, args);
    }

    final void onLoopCount(int count) {
        assert count >= 0;
        int oldLoopCallCount = this.callAndLoopCount;
        int newLoopCallCount = oldLoopCallCount + count;
        this.callAndLoopCount = newLoopCallCount >= oldLoopCallCount ? newLoopCallCount : Integer.MAX_VALUE;
    }

    @Override
    public final boolean nodeReplaced(Node oldNode, Node newNode, CharSequence reason) {
        CompilerAsserts.neverPartOfCompilation();
        invalidate(reason);
        /*
         * Notify compiled method that have inlined this call target that the tree changed. It also
         * ensures that compiled code that might be installed by currently running compilation task
         * that can no longer be cancelled is invalidated.
         */
        invalidateNodeRewritingAssumption();
        return false;
    }

    public final void accept(NodeVisitor visitor) {
        getRootNode().accept(visitor);
    }

    @Override
    public final int getNonTrivialNodeCount() {
        if (cachedNonTrivialNodeCount == -1) {
            cachedNonTrivialNodeCount = NodeUtil.countNodes(getRootNode());
        }
        return cachedNonTrivialNodeCount;
    }

    @Override
    public final int getCallCount() {
        return callCount;
    }

    public final int getCallAndLoopCount() {
        return callAndLoopCount;
    }

    public final long getInitializedTimestamp() {
        if (!initialized) {
            return 0;
        }
        long patchTimestamp = engine.patchEpochNanos;
        return patchTimestamp > initializedTimestamp ? patchTimestamp : initializedTimestamp;
    }

    public final Map<String, Object> getDebugProperties() {
        Map<String, Object> properties = new LinkedHashMap<>();
        OptimizedTruffleRuntimeListener.addASTSizeProperty(this, properties);
        String callsThresholdInInterpreter = String.format("%7d/%5d", getCallCount(), engine.callThresholdInInterpreter);
        String loopsThresholdInInterpreter = String.format("%7d/%5d", getCallAndLoopCount(), engine.callAndLoopThresholdInInterpreter);
        if (engine.multiTier) {
            if (isValidLastTier()) {
                String callsThresholdInFirstTier = String.format("%7d/%5d", getCallCount(), engine.callThresholdInFirstTier);
                String loopsThresholdInFirstTier = String.format("%7d/%5d", getCallCount(), engine.callAndLoopThresholdInFirstTier);
                properties.put("Tier", "2");
                properties.put("Calls/Thres", callsThresholdInFirstTier);
                properties.put("CallsAndLoop/Thres", loopsThresholdInFirstTier);
            } else {
                properties.put("Tier", "1");
                properties.put("Calls/Thres", callsThresholdInInterpreter);
                properties.put("CallsAndLoop/Thres", loopsThresholdInInterpreter);
            }
        } else {
            properties.put("Calls/Thres", callsThresholdInInterpreter);
            properties.put("CallsAndLoop/Thres", loopsThresholdInInterpreter);
        }
        return properties;
    }

    private static final class DirectCallCounter implements NodeVisitor {

        int count = 0;

        @Override
        public boolean visit(Node node) {
            if (node instanceof OptimizedDirectCallNode) {
                count++;
            }
            return true;
        }

    }

    @Override
    public int countDirectCallNodes() {
        DirectCallCounter counter = new DirectCallCounter();
        getRootNode().accept(counter);
        return counter.count;
    }

    /*
     * Profiling related code.
     */

    // region Arguments profiling

    // region Manual Arguments profiling
    final void initializeExecutionSignature(ExecutionSignature signature) {
        Objects.requireNonNull(signature);
        assert argumentsProfile == null : "argument profile already initialized";
        assert returnProfile == null : "return profile already initialized";

        Class<?>[] argumentTypes = signature.getArgumentTypes();
        if (argumentTypes != null && argumentTypes.length <= MAX_PROFILED_ARGUMENTS && engine.argumentTypeSpeculation) {
            argumentsProfile = new ArgumentsProfile(argumentTypes, "Fixed execution signature");
        } else {
            argumentsProfile = ArgumentsProfile.INVALID;
        }

        Class<?> returnType = signature.getReturnType();
        returnProfile = returnType == null || returnType == Object.class ? ReturnProfile.INVALID : new ReturnProfile(returnType);
    }

    final void initializeUnsafeArgumentTypes(Class<?>[] argumentTypes) {
        CompilerAsserts.neverPartOfCompilation();
        ArgumentsProfile newProfile = new ArgumentsProfile(argumentTypes, "Custom profiled argument types");
        if (updateArgumentsProfile(null, newProfile)) {
            this.callProfiled = true;
        } else {
            transitionToInvalidArgumentsProfile();
            throw new AssertionError("Argument types already initialized. initializeArgumentTypes() must be called before any profile is initialized.");
        }
    }

    final boolean isValidArgumentProfile(Object[] args) {
        assert callProfiled;
        ArgumentsProfile argumentsProfile = this.argumentsProfile;
        return argumentsProfile.assumption.isValid() && checkProfiledArgumentTypes(args, argumentsProfile.types);
    }

    private static boolean checkProfiledArgumentTypes(Object[] args, Class<?>[] types) {
        assert types != null;
        if (args.length != types.length) {
            throw new ArrayIndexOutOfBoundsException();
        }
        // receiver type is always non-null and exact
        if (types[0] != args[0].getClass()) {
            throw new ClassCastException();
        }
        // other argument types may be inexact
        for (int j = 1; j < types.length; j++) {
            if (types[j] == null) {
                continue;
            }
            types[j].cast(args[j]);
            Objects.requireNonNull(args[j]);
        }
        return true;
    }
    // endregion

    private void transitionToInvalidArgumentsProfile() {
        while (true) { // TERMINATION ARGUMENT: busy loop
            ArgumentsProfile oldProfile = argumentsProfile;
            if (oldProfile == ArgumentsProfile.INVALID) {
                /* Profile already invalid, nothing to do. */
                return;
            }
            if (updateArgumentsProfile(oldProfile, ArgumentsProfile.INVALID)) {
                return;
            }
            /* We lost the race, try again. */
        }
    }

    private boolean updateArgumentsProfile(ArgumentsProfile oldProfile, ArgumentsProfile newProfile) {
        if (oldProfile != null) {
            /*
             * The assumption for the old profile must be invalidated before installing a new
             * profile.
             */
            oldProfile.assumption.invalidate();
        }
        return ARGUMENTS_PROFILE_UPDATER.compareAndSet(this, oldProfile, newProfile);
    }

    @TruffleBoundary
    private void profileIndirectArguments(Object[] args) {
        profileArguments(args);
    }

    private void profileArguments(Object[] args) {
        assert !callProfiled;
        ArgumentsProfile argumentsProfile = this.argumentsProfile;
        if (argumentsProfile == ArgumentsProfile.INVALID) {
            return;
        }

        if (argumentsProfile == null) {
            if (CompilerDirectives.inCompiledCode()) {
                // do not deoptimize missing argument profile
                return;
            }
        } else {
            Class<?>[] types = argumentsProfile.types;
            assert types != null : "argument types must be set at this point";
            if (types.length == args.length && areArgumentTypesValid(args, types)) {
                if (CompilerDirectives.inCompiledCode()) {
                    if (argumentsProfile.assumption.isValid()) {
                        return;
                    }
                } else {
                    // fast-path: profile valid
                    return;
                }
            }
        }
        CompilerDirectives.transferToInterpreterAndInvalidate();
        profileArgumentsSlow(argumentsProfile, args);
    }

    @ExplodeLoop
    private static boolean areArgumentTypesValid(Object[] args, Class<?>[] types) {
        // The lengths are equal. A fixed-arity caller can expose a constant args.length to the
        // host compiler so it can unroll the validation loop. Guest partial evaluation uses the
        // constant types.length from the argument profile.
        int length = CompilerDirectives.inCompiledCode() ? types.length : args.length;
        for (int i = 0; i < length; i++) {
            Class<?> type = types[i];
            Object value = args[i];
            if (type != null && (value == null || value.getClass() != type)) {
                return false;
            }
        }
        return true;
    }

    private void profileArgumentsSlow(ArgumentsProfile profile, Object[] args) {
        if (profile == null) {
            initializeProfiledArgumentTypes(args);
        } else {
            if (profile.types.length != args.length) {
                transitionToInvalidArgumentsProfile();
            } else {
                updateProfiledArgumentTypes(args, profile);
            }
        }
    }

    private void initializeProfiledArgumentTypes(Object[] args) {
        CompilerAsserts.neverPartOfCompilation();
        assert !callProfiled;
        final ArgumentsProfile newProfile;
        if (args.length <= MAX_PROFILED_ARGUMENTS && engine.argumentTypeSpeculation) {
            Class<?>[] types = args.length == 0 ? ArgumentsProfile.EMPTY_ARGUMENT_TYPES : new Class<?>[args.length];
            for (int i = 0; i < args.length; i++) {
                types[i] = classOf(args[i]);
            }
            newProfile = new ArgumentsProfile(types, ArgumentsProfile.ARGUMENT_TYPES_ASSUMPTION_NAME);
        } else {
            newProfile = ArgumentsProfile.INVALID;
        }

        if (!updateArgumentsProfile(null, newProfile)) {
            // Another thread initialized the profile, we need to check it
            profileArguments(args);
        }
    }

    private void updateProfiledArgumentTypes(Object[] args, ArgumentsProfile oldProfile) {
        CompilerAsserts.neverPartOfCompilation();
        assert !callProfiled;
        Class<?>[] oldTypes = oldProfile.types;
        Class<?>[] newTypes = new Class<?>[oldProfile.types.length];
        for (int j = 0; j < oldTypes.length; j++) {
            newTypes[j] = joinTypes(oldTypes[j], classOf(args[j]));
        }

        ArgumentsProfile newProfile = new ArgumentsProfile(newTypes, ArgumentsProfile.ARGUMENT_TYPES_ASSUMPTION_NAME);
        if (!updateArgumentsProfile(oldProfile, newProfile)) {
            // Another thread updated the profile, we need to retry
            profileArguments(args);
        }
    }

    private Object[] injectArgumentsProfile(Object[] originalArguments) {
        if (!CompilerDirectives.inCompiledCode()) {
            return originalArguments;
        }
        assert CompilerDirectives.inCompiledCode();
        ArgumentsProfile argumentsProfile = this.argumentsProfile;
        Object[] args = originalArguments;
        if (argumentsProfile != null && argumentsProfile.assumption.isValid()) {
            Class<?>[] types = argumentsProfile.types;
            args = unsafeCast(castArrayFixedLength(args, types.length), Object[].class, true, true, true);
            args = castArgumentsImpl(args, types);
        }
        return args;
    }

    @ExplodeLoop
    private Object[] castArgumentsImpl(Object[] originalArguments, Class<?>[] types) {
        Object[] castArguments = new Object[types.length];
        boolean isCallProfiled = callProfiled;
        for (int i = 0; i < types.length; i++) {
            // callProfiled: only the receiver type is exact.
            Class<?> targetType = types[i];
            boolean exact = !isCallProfiled || i == 0;
            castArguments[i] = targetType != null ? unsafeCast(originalArguments[i], targetType, true, true, exact) : originalArguments[i];
        }
        return castArguments;
    }

    protected final ArgumentsProfile getInitializedArgumentsProfile() {
        if (argumentsProfile == null) {
            /*
             * We always need an assumption. If this method is called before the profile was
             * initialized, we have to be conservative and disable profiling.
             */
            CompilerDirectives.transferToInterpreterAndInvalidate();
            updateArgumentsProfile(null, ArgumentsProfile.INVALID);
            /* It does not matter if we lost the race, any non-null profile is sufficient. */
            assert argumentsProfile != null;
        }

        return argumentsProfile;
    }

    // endregion
    // region Return value profiling

    private void profileReturnValue(Object result) {
        ReturnProfile returnProfile = this.returnProfile;
        if (returnProfile == ReturnProfile.INVALID) {
            return;
        }

        if (returnProfile == null) {
            if (CompilerDirectives.inCompiledCode()) {
                // we only profile return values in the interpreter as we don't want to deoptimize
                // for immediate compiles.
                return;
            }
        } else {
            if (result != null && returnProfile.type == result.getClass()) {
                if (CompilerDirectives.inCompiledCode()) {
                    if (returnProfile.assumption.isValid()) {
                        return;
                    }
                } else {
                    /*
                     * The interpreter check for returnProfile.type should be enough to that the
                     * assumption is valid. If the assumption is not valid then returnProfile.type
                     * will be null and therefore never match this condition.
                     */
                    return;
                }
            }
        }
        CompilerDirectives.transferToInterpreterAndInvalidate();
        specializeReturnProfile(returnProfile, result);
    }

    private void specializeReturnProfile(ReturnProfile previousProfile, Object result) {
        ReturnProfile newProfile;
        final Class<?> type = classOf(result);
        if (previousProfile == null) {
            if (type == null || !engine.returnTypeSpeculation) {
                newProfile = ReturnProfile.INVALID;
            } else {
                newProfile = new ReturnProfile(type);
            }
            if (!RETURN_PROFILE_UPDATER.compareAndSet(this, null, newProfile)) {
                // Another thread initialized the profile, we need to check it
                profileReturnValue(previousProfile);
            }
        } else if (previousProfile.assumption.isValid() && previousProfile.type != type) {
            /*
             * The assumption for the old profile must be invalidated before installing a new
             * profile.
             */
            previousProfile.assumption.invalidate();

            ReturnProfile previous = RETURN_PROFILE_UPDATER.getAndSet(this, ReturnProfile.INVALID);
            assert previous == previousProfile || previous == ReturnProfile.INVALID;
        }
    }

    private Object injectReturnValueProfile(Object result) {
        ReturnProfile returnProfile = this.returnProfile;
        if (CompilerDirectives.inCompiledCode() && returnProfile != null && returnProfile.assumption.isValid()) {
            return OptimizedCallTarget.unsafeCast(result, returnProfile.type, true, true, true);
        }
        return result;
    }

    protected final ReturnProfile getInitializedReturnProfile() {
        if (returnProfile == null) {
            /*
             * We always need an assumption. If this method is called before the profile was
             * initialized, we have to be conservative and disable profiling.
             */
            CompilerDirectives.transferToInterpreterAndInvalidate();
            RETURN_PROFILE_UPDATER.compareAndSet(this, null, ReturnProfile.INVALID);
            assert returnProfile != null;
        }

        return returnProfile;
    }

    // endregion
    // region Exception profiling
    static final byte PROFILE_UNINITIALIZED = 0;
    static final byte PROFILE_TRUFFLE_EXCEPTION = 1;
    static final byte PROFILE_CONTROL_FLOW = 2;
    static final byte PROFILE_GENERIC = 3;

    private Throwable profileExceptionType(Throwable value) {
        if (!CompilerDirectives.isPartialEvaluationConstant(this)) {
            return value;
        }
        switch (exceptionProfile) {
            case PROFILE_UNINITIALIZED:
                break;
            case PROFILE_TRUFFLE_EXCEPTION:
                if (value instanceof AbstractTruffleException e) {
                    return e;
                }
                break;
            case PROFILE_CONTROL_FLOW:
                if (value instanceof ControlFlowException e) {
                    return e;
                }
                break;
            case PROFILE_GENERIC:
                return value;
        }
        CompilerDirectives.transferToInterpreterAndInvalidate();
        specializeException(value);
        /*
         * If the target throws an exception, we can't leave the return profile uninitialized,
         * because it is needed for direct calls on SVM. If the return profile stays null, it causes
         * a deopt of the caller for direct C2C and C2I calls to the target with the uninitialized
         * return profile. If the callee keeps throwing an exception, the deopt can be repeated
         * unlimited number of times thus causing a deopt cycle for the caller.
         */
        getInitializedReturnProfile();
        return value;
    }

    private void specializeException(Throwable value) {
        if (value instanceof AbstractTruffleException) {
            this.exceptionProfile = PROFILE_TRUFFLE_EXCEPTION;
        } else if (value instanceof ControlFlowException) {
            this.exceptionProfile = PROFILE_CONTROL_FLOW;
        } else {
            this.exceptionProfile = PROFILE_GENERIC;
        }
    }

    // endregion

    private static Class<?> classOf(Object arg) {
        return arg != null ? arg.getClass() : null;
    }

    private static Class<?> joinTypes(Class<?> class1, Class<?> class2) {
        // Immediately give up for that argument, do not try to widen the type.
        // See the comment above the argumentsProfile field.
        if (class1 == class2) {
            return class1;
        } else {
            return null;
        }
    }

    /*
     * Splitting related code.
     */

    public final boolean isSourceCallTarget() {
        return sourceCallTarget == null;
    }

    public final boolean isSplit() {
        return sourceCallTarget != null;
    }

    public final OptimizedDirectCallNode getCallSiteForSplit() {
        if (isSplit()) {
            return getSingleCallNode();
        } else {
            return null;
        }
    }

    final int getUninitializedNodeCount() {
        assert uninitializedNodeCount >= 0;
        return uninitializedNodeCount;
    }

    @Override
    public final boolean equals(Object obj) {
        return obj == this;
    }

    @Override
    public final int hashCode() {
        return System.identityHashCode(this);
    }

    final CompilationTask getCompilationTask() {
        return compilationTask;
    }

    /**
     * This marks the end or cancellation of the compilation.
     *
     * Once the compilation has started it may only ever be called by the thread performing the
     * compilation, and after the compilation is completely done (either successfully or not
     * successfully).
     */
    final synchronized void resetCompilationTask() {
        /*
         * We synchronize because this is called from the compilation threads so we want to make
         * sure we have finished setting the compilationTask in #compile. Otherwise
         * `this.compilationTask = null` might run before then the field is set in #compile and this
         * will get stuck in a "compiling" state.
         */
        assert this.compilationTask != null;
        this.compilationTask = null;
    }

    @SuppressFBWarnings(value = "VO_VOLATILE_INCREMENT", justification = "All increments and decrements are synchronized.")
    final synchronized void addDirectCallNode(OptimizedDirectCallNode directCallNode) {
        Objects.requireNonNull(directCallNode);
        WeakReference<OptimizedDirectCallNode> nodeRef = singleCallNode;
        if (nodeRef != MULTIPLE_CALLS) {
            // we only remember at most one call site
            if (nodeRef == NO_CALL) {
                singleCallNode = new WeakReference<>(directCallNode);
            } else if (nodeRef.get() == directCallNode) {
                // nothing to do same call site
                return;
            } else {
                singleCallNode = MULTIPLE_CALLS;
            }
        }
        callSitesKnown++;
    }

    @SuppressFBWarnings(value = "VO_VOLATILE_INCREMENT", justification = "All increments and decrements are synchronized.")
    final synchronized void removeDirectCallNode(OptimizedDirectCallNode directCallNode) {
        Objects.requireNonNull(directCallNode);
        WeakReference<OptimizedDirectCallNode> nodeRef = singleCallNode;
        if (nodeRef != MULTIPLE_CALLS) {
            // we only remember at most one call site
            if (nodeRef == NO_CALL) {
                // nothing to do
                return;
            } else if (nodeRef.get() == directCallNode) {
                // reset if its the only call site
                singleCallNode = NO_CALL;
            } else {
                singleCallNode = MULTIPLE_CALLS;
            }
        }
        callSitesKnown--;
    }

    public final boolean isSingleCaller() {
        WeakReference<OptimizedDirectCallNode> nodeRef = singleCallNode;
        if (nodeRef != null) {
            return nodeRef.get() != null;
        }
        return false;
    }

    public final OptimizedDirectCallNode getSingleCallNode() {
        WeakReference<OptimizedDirectCallNode> nodeRef = singleCallNode;
        if (nodeRef != null) {
            return nodeRef.get();
        }
        return null;
    }

    final boolean isNeedsSplit() {
        return needsSplit;
    }

    final void polymorphicSpecialize(Node source) {
        List<Node> toDump = null;
        if (engine.splittingDumpDecisions) {
            toDump = new ArrayList<>();
            pullOutParentChain(source, toDump);
        }
        logPolymorphicEvent(0, "Polymorphic event! Source:", source);
        this.maybeSetNeedsSplit(0, toDump);
    }

    public final void resetNeedsSplit() {
        needsSplit = false;
    }

    private boolean maybeSetNeedsSplit(int depth, List<Node> toDump) {
        final OptimizedDirectCallNode onlyCaller = getSingleCallNode();
        if (depth > engine.splittingMaxPropagationDepth || needsSplit || callSitesKnown == 0 || getCallCount() == 1) {
            logEarlyReturn(depth, callSitesKnown);
            return needsSplit;
        }
        if (onlyCaller != null) {
            final RootNode callerRootNode = onlyCaller.getRootNode();
            if (callerRootNode != null && callerRootNode.getCallTarget() != null) {
                final OptimizedCallTarget callerTarget = (OptimizedCallTarget) callerRootNode.getCallTarget();
                if (engine.splittingDumpDecisions) {
                    pullOutParentChain(onlyCaller, toDump);
                }
                logPolymorphicEvent(depth, "One caller! Analysing parent.");
                if (callerTarget.maybeSetNeedsSplit(depth + 1, toDump)) {
                    logPolymorphicEvent(depth, "Set needs split to true via parent");
                    needsSplit = true;
                }
            }
        } else {
            logPolymorphicEvent(depth, "Set needs split to true");
            needsSplit = true;
        }

        logPolymorphicEvent(depth, "Return:", needsSplit);
        return needsSplit;
    }

    private void logEarlyReturn(int depth, int numberOfKnownCallNodes) {
        if (engine.splittingTraceEvents) {
            logPolymorphicEvent(depth, "Early return: " + needsSplit + " callCount: " + getCallCount() + ", numberOfKnownCallNodes: " + numberOfKnownCallNodes);
        }
    }

    private void logPolymorphicEvent(int depth, String message) {
        logPolymorphicEvent(depth, message, null);
    }

    private void logPolymorphicEvent(int depth, String message, Object arg) {
        if (engine.splittingTraceEvents) {
            final String indent = new String(new char[depth]).replace("\0", "  ");
            final String argString = (arg == null) ? "" : " " + arg;
            log(String.format(SPLIT_LOG_FORMAT, indent + message + argString, this.toString()));
        }
    }

    private static void pullOutParentChain(Node node, List<Node> toDump) {
        Node rootNode = node;
        while (rootNode.getParent() != null) {
            toDump.add(rootNode);
            rootNode = rootNode.getParent();
        }
        toDump.add(rootNode);
    }

    final void setNonTrivialNodeCount(int nonTrivialNodeCount) {
        this.cachedNonTrivialNodeCount = nonTrivialNodeCount;
    }

    final boolean isLoaded() {
        return loaded;
    }

    final void setLoaded() {
        CompilerAsserts.neverPartOfCompilation();
        this.loaded = true;
    }

    public final boolean prepareForAOT() {
        if (wasExecuted()) {
            throw new IllegalStateException("Cannot prepare for AOT if call target was already executed.");
        }
        /*
         * We do not validate the call target as we are not technically entered in any context when
         * we do AOT compilation.
         */
        initialize(false);
        return prepareForAOTImpl();
    }

    private boolean prepareForAOTImpl() {
        if (aotInitialized) {
            return false;
        }

        ExecutionSignature profile = OptimizedRuntimeAccessor.NODES.prepareForAOT(rootNode);
        if (profile == null) {
            return false;
        }
        if (callProfiled) {
            // call profile already initialized
            return true;
        }

        assert returnProfile == null : "return profile already initialized";
        assert argumentsProfile == null : "argument profile already initialized";

        Class<?>[] argumentTypes = profile.getArgumentTypes();

        ArgumentsProfile newProfile;
        if (argumentTypes != null && argumentTypes.length <= MAX_PROFILED_ARGUMENTS && engine.argumentTypeSpeculation) {
            newProfile = new ArgumentsProfile(argumentTypes, ArgumentsProfile.ARGUMENT_TYPES_ASSUMPTION_NAME);
        } else {
            newProfile = ArgumentsProfile.INVALID;
        }

        ReturnProfile returnProfile;
        Class<?> returnType = profile.getReturnType();
        if (returnType != null && returnType != Object.class) {
            returnProfile = new ReturnProfile(returnType);
        } else {
            returnProfile = ReturnProfile.INVALID;
        }

        this.returnProfile = returnProfile;
        this.argumentsProfile = newProfile;
        this.aotInitialized = true;
        return true;
    }

    final boolean isOSR() {
        return rootNode instanceof BaseOSRRootNode;
    }

    final boolean isPartialBlock() {
        return rootNode instanceof PartialBlockRootNode;
    }

    @Override
    public final long engineId() {
        return engine.id;
    }

    @Override
    public final Map<String, String> getCompilerOptions() {
        return engine.getCompilerOptions();
    }

    private static class PresubmitFailureCompilationTask extends AbstractCompilationTask {
        private final boolean firstTierOnly;
        private final boolean lastTier;

        PresubmitFailureCompilationTask(boolean firstTierOnly, boolean lastTier) {
            this.firstTierOnly = firstTierOnly;
            this.lastTier = lastTier;
        }

        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public boolean isLastTier() {
            return lastTier;
        }

        @Override
        public boolean hasNextTier() {
            if (lastTier) {
                return false;
            }
            return !firstTierOnly;
        }
    }
}
