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
package com.oracle.svm.interpreter.ristretto.meta;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.function.Function;

import org.graalvm.nativeimage.c.function.CFunctionPointer;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.deopt.DeoptimizedFrame.DeoptTargetTier;
import com.oracle.svm.core.hub.registry.SymbolsSupport;
import com.oracle.svm.graal.meta.SubstrateInstalledCodeImpl;
import com.oracle.svm.graal.meta.SubstrateMethod;
import com.oracle.svm.graal.meta.SubstrateType;
import com.oracle.svm.interpreter.metadata.BytecodeStream;
import com.oracle.svm.interpreter.metadata.Bytecodes;
import com.oracle.svm.interpreter.metadata.CremaMethodAccess;
import com.oracle.svm.interpreter.metadata.InterpreterConstantPool;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;
import com.oracle.svm.interpreter.metadata.InterpreterUnresolvedSignature;
import com.oracle.svm.interpreter.metadata.profile.MethodProfile;
import com.oracle.svm.interpreter.ristretto.RistrettoConstants;
import com.oracle.svm.interpreter.ristretto.RistrettoOptions;
import com.oracle.svm.interpreter.ristretto.RistrettoUtils;
import com.oracle.svm.interpreter.ristretto.compile.RistrettoSpeculationLog;
import com.oracle.svm.interpreter.ristretto.profile.RistrettoCompilationRequest;
import com.oracle.svm.interpreter.ristretto.profile.RistrettoDiagnostics;
import com.oracle.svm.interpreter.ristretto.profile.RistrettoProfileSupport;
import com.oracle.svm.interpreter.ristretto.profile.RistrettoProfilingInfo;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.nodes.PauseNode;
import jdk.vm.ci.meta.ConstantPool;
import jdk.vm.ci.meta.DeoptimizationReason;
import jdk.vm.ci.meta.ExceptionHandler;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaMethod;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.LineNumberTable;
import jdk.vm.ci.meta.LocalVariableTable;
import jdk.vm.ci.meta.DefaultProfilingInfo;
import jdk.vm.ci.meta.ProfilingInfo;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.Signature;
import jdk.vm.ci.meta.SpeculationLog;
import jdk.vm.ci.meta.TriState;

/**
 * JVMCI representation of a {@link jdk.vm.ci.meta.ResolvedJavaMethod} used by Ristretto for
 * compilation. Exists once per {@link InterpreterResolvedJavaMethod}. Allocated before the start of
 * a runtime compilation by {@link RistrettoUtils}. Acts as the major connection link between
 * substrate's JVMCI world and the interpreter's JVMCI world.
 * <p>
 * Additionally, holds necessary information for profiling and runtime compilation code management.
 * See {@link com.oracle.svm.interpreter.ristretto.profile.RistrettoCompilationManager} and
 * {@link com.oracle.svm.interpreter.ristretto.profile.RistrettoProfileSupport} for details.
 * <p>
 * Life cycle: lives until the referencing {@link InterpreterResolvedJavaMethod} is gc-ed.
 */
public final class RistrettoMethod extends SubstrateMethod {
    public static final int NO_OSR_COMPILATION_REQUEST = RistrettoOSRBackedgeState.NO_COMPILATION_REQUEST;

    private final InterpreterResolvedJavaMethod interpreterMethod;
    private RistrettoConstantPool ristrettoConstantPool;
    /**
     * Cached exception handlers for this method. Propagated the first time
     * {@link #getExceptionHandlers()} is called.
     */
    private volatile ExceptionHandler[] rHandlers;

    /**
     * Link to the original SubstrateMethod built at image-build time, if it exists. Can be
     * {@code null}.
     */
    private volatile SubstrateMethod originalRuntimeMethod;

    // JIT COMPILER SUPPORT START
    /** Lazily allocated profiling data for this method. */
    private volatile MethodProfile profile;
    private final boolean hasProfiledBytecodes;
    /** Number of profiled method invocations since the last reset. */
    private volatile long invocationCount;
    /**
     * State-machine for compilation handling of this crema method. Every methods starts in a
     * NEVER_COMPILED state and than can cycle through different states.
     * <p>
     * TODO expand docs once this becomes more sophisticated.
     */
    public volatile int compilationState = RistrettoConstants.COMPILE_STATE_INIT_VAL;

    /**
     * Number of invocation-entry compilation claims made for this method.
     *
     * The counter is incremented when a caller wins the compilation-state transition, before the
     * compilation is submitted, and is not reset by compilation failure or code invalidation. Xcomp
     * may force only the first claim; later compilation attempts are driven by ordinary interpreter
     * profiling. OSR compilation attempts are tracked separately per backedge.
     */
    private volatile int compilationAttempts;

    /**
     * Pointer to the current runtime-compiled code for this method.
     *
     * Stale invalidation requests must claim this field atomically before mutating method-global
     * state so older installed-code objects cannot clobber newer compilations.
     */
    public volatile SubstrateInstalledCodeImpl installedCode;

    /**
     * Request that won the invocation-entry compilation claim for this method.
     *
     * The winner first changes the compilation state to {@code COMPILE_STATE_SUBMITTED} and then
     * publishes this reference through {@link #setInvocationCompilationRequest(RistrettoCompilationRequest)}.
     * During that short publication window, a caller that loses the claim spins until the request
     * is published or the compilation state changes, instead of submitting duplicate work. Once
     * published, it obtains the request through {@link #getInvocationCompilationRequest()} and waits
     * for its completion. Completion clears the reference through
     * {@link #clearInvocationCompilationRequest(RistrettoCompilationRequest)}. The compare-and-set
     * prevents an older request from clearing a newer retry.
     */
    private volatile RistrettoCompilationRequest invocationCompilationRequest;

    /** Serializes invocation-entry code publication with invalidation of the published code. */
    private final Object invocationPublicationLock = new Object();

    private static final InvokeLayoutTable NO_INVOKE_LAYOUTS = new InvokeLayoutTable(new int[0], new InvokeLayout[0]);

    /**
     * Immutable call-site layouts indexed by bytecode BCI.
     *
     * <p>
     * Lazy-deoptimization stub selection reads this table while the callee's raw return register is
     * not yet represented by a managed object reference. Consequently, the lookup cannot parse a
     * descriptor, allocate, resolve a method, link an {@code invokedynamic} site, or reach a
     * safepoint. Constructing the complete table together with this method reduces that critical
     * operation to a bounds check and array load.
     *
     * <p>
     * The table is derived from symbolic call-site descriptors rather than linked target methods.
     * This distinction is essential: a compiler plugin can replace an invoke without performing a
     * constant-pool method lookup, and signature-polymorphic or {@code invokedynamic} linkage can
     * introduce adapter/appendix parameters that are not operands of the original bytecode. A
     * deoptimization frame describes the original bytecode operand stack, so its return kind and
     * consumed argument slots must come from the symbolic descriptor at that BCI.
     *
     * <p>
     * A shared empty table avoids per-method storage for methods without invokes. Methods with
     * invokes retain sorted parallel arrays whose size is proportional to the number of invokes,
     * not the bytecode length. This matters for runtime-loaded input: retaining a code-length
     * reference array for a large method with one invoke would allow a small amount of executable
     * metadata to pin disproportionate heap space. Lookup uses an allocation-free binary search,
     * which preserves the pre-root safety contract without that sparse-memory exposure.
     * No table is built when Ristretto deoptimization is disabled; the hosted option is folded, so
     * configurations that cannot consume this metadata pay neither the descriptor-conversion cost
     * nor the retained-memory cost.
     * Final-field publication makes the arrays and their immutable elements visible before any
     * runtime-compiled code associated with this method can execute.
     */
    private final InvokeLayoutTable deoptInvokeLayouts;

    private static final AtomicIntegerFieldUpdater<RistrettoMethod> COMPILATION_ATTEMPTS_UPDATER = AtomicIntegerFieldUpdater.newUpdater(RistrettoMethod.class, "compilationAttempts");

    private static final VarHandle INVOCATION_COUNT_HANDLE = ReflectionUtil.unreflectField(RistrettoMethod.class, "invocationCount", MethodHandles.lookup());

    private static final AtomicReferenceFieldUpdater<RistrettoMethod, SubstrateInstalledCodeImpl> INSTALLED_CODE_UPDATER = AtomicReferenceFieldUpdater.newUpdater(RistrettoMethod.class,
                    SubstrateInstalledCodeImpl.class, "installedCode");

    private static final AtomicReferenceFieldUpdater<RistrettoMethod, RistrettoCompilationRequest> INVOCATION_COMPILATION_REQUEST_UPDATER = AtomicReferenceFieldUpdater.newUpdater(
                    RistrettoMethod.class, RistrettoCompilationRequest.class, "invocationCompilationRequest");

    /*
     * The speculation log belongs to the RistrettoMethod, not to one RistrettoInstalledCode object.
     * Each compilation snapshots the current failed speculations from this log, while deoptimization
     * appends newly failed speculations back into the same method-level log before invalidating the
     * installed code. Reprofiling may reset interpreter profile counters, but it must not clear this
     * log because later installed-code objects for the same method still need those failures.
     */
    private final RistrettoSpeculationLog speculationLog = new RistrettoSpeculationLog();

    /**
     * Compact OSR trigger table for this method.
     *
     * The interpreter can only enter OSR at loop backedge targets that are known from the bytecodes.
     * We compute that target set once while creating the Ristretto method and store the hot state in
     * side-by-side arrays:
     *
     * <pre>
     * targetBCIs[i]  -> bytecode index reached by a backward branch
     * entries[i]     -> submit state and installed code
     * </pre>
     *
     * Backedge counters live in {@link MethodProfile}. This table avoids allocating map entries or
     * hashing on every interpreted backedge. Dynamic targets such as {@code ret} are not in the
     * table, so they are not OSR entry candidates.
     */
    private final RistrettoOSRBackedgeTable osrBackedges;
    // JIT COMPILER SUPPORT END

    private RistrettoMethod(InterpreterResolvedJavaMethod interpreterMethod) {
        super(0, null, 0, null, 0, null);
        this.interpreterMethod = interpreterMethod;
        byte[] code = interpreterMethod.getCode();
        boolean useDeoptimization = RistrettoOptions.useDeoptimization();
        MethodProfile.BytecodeProfileInfo profileInfo = MethodProfile.inspectBytecodes(code, useDeoptimization);
        this.hasProfiledBytecodes = profileInfo.hasBytecodeProfiles();
        this.deoptInvokeLayouts = useDeoptimization ? createDeoptInvokeLayouts(interpreterMethod, code, profileInfo.invokeCount()) : NO_INVOKE_LAYOUTS;
        this.declaringClass = RistrettoType.getOrCreate(interpreterMethod.getDeclaringClass());
        this.signature = new RistrettoUnresolvedSignature(interpreterMethod.getSignature());
        /*
         * TODO GR-34928 / GR-70938 - Setup indirectCallTarget for miranda and overpass methods.
         */
        this.indirectCallTarget = this;
        this.vTableIndex = interpreterMethod.getVTableIndex();
        this.osrBackedges = RistrettoOSRBackedgeTable.create(profileInfo.backedgeTargets());
    }

    @Override
    public boolean hasImageCodeOffset() {
        return RistrettoUtils.wasAOTCompiled(interpreterMethod);
    }

    @Override
    public InterpreterResolvedJavaMethod getInterpreterMethod() {
        return interpreterMethod;
    }

    @Override
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public boolean hasInterpreterMethod() {
        return true;
    }

    @Override
    public boolean needSafepointCheck() {
        /*
         * Ristretto methods are runtime-created bytecode methods, so they do not pass through the
         * hosted SubstrateMethod constructor that encodes the safepoint-check flag.
         */
        return true;
    }

    private static final Function<InterpreterResolvedJavaMethod, ResolvedJavaMethod> RISTRETTO_METHOD_FUNCTION = RistrettoMethod::new;

    public static RistrettoMethod getOrCreate(InterpreterResolvedJavaMethod interpreterMethod) {
        return (RistrettoMethod) interpreterMethod.getRistrettoMethod(RISTRETTO_METHOD_FUNCTION);
    }

    private void transitionToInterpreted() {
        int oldState = RistrettoProfileSupport.COMPILATION_STATE_UPDATER.get(this);
        do {
            switch (oldState) {
                case RistrettoConstants.COMPILE_STATE_INIT_VAL:
                case RistrettoConstants.COMPILE_STATE_SUBMITTED:
                case RistrettoConstants.COMPILE_STATE_INTERPRETED:
                case RistrettoConstants.COMPILE_STATE_PERMANENT_BAILOUT:
                case RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS_REACHED:
                    return;
                case RistrettoConstants.COMPILE_STATE_COMPILED:
                    int nextState = compilationAttempts >= RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS ? RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS_REACHED
                                    : RistrettoConstants.COMPILE_STATE_INTERPRETED;
                    if (RistrettoProfileSupport.COMPILATION_STATE_UPDATER.compareAndSet(this, RistrettoConstants.COMPILE_STATE_COMPILED, nextState)) {
                        RistrettoProfileSupport.trace(RistrettoOptions.JITTraceCompilationQueuing, "[Ristretto Method]Transitioned to state %s from COMPILED for %s%n", nextState, this);
                        return;
                    }
                    PauseNode.pause();
                    break;
                case RistrettoConstants.COMPILE_STATE_INITIALIZING:
                    throw GraalError.shouldNotReachHere("Can never go back to initialization");
                default:
                    throw VMError.shouldNotReachHere("Unknown state " + oldState);
            }
            oldState = RistrettoProfileSupport.COMPILATION_STATE_UPDATER.get(this);
        } while (true);
    }

    /**
     * Atomically claims the right to submit one invocation-entry compilation for this method.
     */
    public boolean claimInvocationEntryCompilation() {
        return claimInvocationEntryCompilation(RistrettoConstants.COMPILE_STATE_INTERPRETED, false);
    }

    /// Atomically claims the right to submit an Xcomp invocation-entry compilation.
    public boolean claimXCompCompilation() {
        int state = RistrettoProfileSupport.COMPILATION_STATE_UPDATER.get(this);
        if (state != RistrettoConstants.COMPILE_STATE_INIT_VAL && state != RistrettoConstants.COMPILE_STATE_INTERPRETED) {
            return false;
        }
        if (compilationAttempts != 0) {
            return false;
        }
        TestingBackdoor.runBeforeXCompCompilationClaim();
        return claimInvocationEntryCompilation(state, true);
    }

    private boolean claimInvocationEntryCompilation(int expectedState, boolean firstAttemptOnly) {
        if (compilationAttempts >= RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS) {
            if (RistrettoProfileSupport.COMPILATION_STATE_UPDATER.compareAndSet(this, expectedState,
                            RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS_REACHED)) {
                RistrettoProfileSupport.trace(RistrettoOptions.JITTraceCompilationQueuing,
                                "[Ristretto Method]Invocation-entry compilation retry limit reached for %s after %s attempts%n", this, compilationAttempts);
            }
            return false;
        }
        if (RistrettoProfileSupport.COMPILATION_STATE_UPDATER.compareAndSet(this, expectedState,
                        RistrettoConstants.COMPILE_STATE_SUBMITTED)) {
            /*
             * The state transition gives this caller exclusive claim ownership. Revalidate the
             * first-attempt condition here to close an ABA window: another caller may have claimed,
             * failed, and reopened INTERPRETED after this caller's initial check. No request has
             * been published yet, so a stale Xcomp claimant can safely restore the state without
             * consuming another attempt.
             */
            if (firstAttemptOnly && compilationAttempts != 0) {
                VMError.guarantee(RistrettoProfileSupport.COMPILATION_STATE_UPDATER.compareAndSet(this, RistrettoConstants.COMPILE_STATE_SUBMITTED, expectedState),
                                "Only the Xcomp claim owner can reopen an unpublished compilation state");
                return false;
            }
            COMPILATION_ATTEMPTS_UPDATER.incrementAndGet(this);
            return true;
        }
        return false;
    }

    /// Records the request currently compiling this method's invocation entry.
    public void setInvocationCompilationRequest(RistrettoCompilationRequest request) {
        INVOCATION_COMPILATION_REQUEST_UPDATER.set(this, request);
    }

    /// Returns the request currently compiling this method's invocation entry, or `null`.
    public RistrettoCompilationRequest getInvocationCompilationRequest() {
        return invocationCompilationRequest;
    }

    /// Clears invocation-entry ownership only when `request` is still the current owner.
    public void clearInvocationCompilationRequest(RistrettoCompilationRequest request) {
        INVOCATION_COMPILATION_REQUEST_UPDATER.compareAndSet(this, request, null);
    }

    public int getCompilationAttempts() {
        return compilationAttempts;
    }

    public static final class TestingBackdoor {
        private static final AtomicReference<Runnable> beforeXCompCompilationClaim = new AtomicReference<>();

        private TestingBackdoor() {
        }

        /** Installs a hook immediately before an Xcomp caller attempts to claim compilation state. */
        public static void installBeforeXCompCompilationClaimHook(Runnable hook) {
            if (!beforeXCompCompilationClaim.compareAndSet(null, hook)) {
                throw new IllegalStateException("A before-Xcomp-claim hook is already installed.");
            }
        }

        public static void clearBeforeXCompCompilationClaimHook() {
            beforeXCompCompilationClaim.set(null);
        }

        private static void runBeforeXCompCompilationClaim() {
            Runnable hook = beforeXCompCompilationClaim.get();
            if (hook != null) {
                hook.run();
            }
        }
    }

    /**
     * Builds the deoptimization layout for every invoke directly from the compiler-visible
     * bytecodes and their symbolic constant-pool descriptors.
     *
     * <p>
     * This is deliberately independent of compilation. Graph parsing is not an exhaustive source
     * of invoke metadata: an intrinsic or invocation plugin can consume a call before the Ristretto
     * constant-pool wrapper exposes a linked target, while an unresolved call can leave a valid
     * deoptimization state without ever linking. Scanning bytecodes during construction makes the
     * table complete for all of those paths and also keeps repeated compilation attempts from
     * mutating metadata. The initial bytecode inspection supplies the invoke count so the retained
     * arrays can be allocated at their exact compact size before filling their symbolic layouts.
     * The method object itself is created once before its first runtime compilation, and this
     * helper is folded out entirely when deoptimization support is disabled.
     *
     * <p>
     * Ordinary invoke descriptors use their two-byte CPI. The stable compiler view of a
     * runtime-loaded {@code invokedynamic} stores the real CPI in the upper half of its four-byte
     * operand and an encoded call-site BCI in the lower half; only the real CPI identifies the
     * symbolic descriptor. Receiver slots are properties of the bytecode opcode, not of a linked
     * adapter: virtual, special, and interface calls consume a receiver, whereas static and dynamic
     * calls do not.
     */
    private static InvokeLayoutTable createDeoptInvokeLayouts(InterpreterResolvedJavaMethod method, byte[] code, int invokeCount) {
        if (invokeCount == 0) {
            return NO_INVOKE_LAYOUTS;
        }

        InterpreterConstantPool constantPool = method.getConstantPool();
        int[] invokeBCIs = new int[invokeCount];
        InvokeLayout[] layouts = new InvokeLayout[invokeCount];
        int invokeIndex = 0;
        for (int bci = 0; bci < BytecodeStream.endBCI(code); bci = BytecodeStream.nextBCI(code, bci)) {
            int opcode = BytecodeStream.opcode(code, bci);
            int cpi;
            boolean hasReceiver;
            switch (opcode) {
                case Bytecodes.INVOKEVIRTUAL, Bytecodes.INVOKESPECIAL, Bytecodes.INVOKEINTERFACE -> {
                    cpi = BytecodeStream.readCPI2(code, bci);
                    hasReceiver = true;
                }
                case Bytecodes.INVOKESTATIC -> {
                    cpi = BytecodeStream.readCPI2(code, bci);
                    hasReceiver = false;
                }
                case Bytecodes.INVOKEDYNAMIC -> {
                    cpi = BytecodeStream.readCPI4(code, bci) >>> 16;
                    hasReceiver = false;
                }
                default -> {
                    continue;
                }
            }

            VMError.guarantee(cpi != 0, "Ristretto invoke bytecode must have a symbolic CPI");
            InvokeLayout layout;
            if (opcode != Bytecodes.INVOKEDYNAMIC) {
                Signature signature;
                if (constantPool.hasSymbolicMemberNameAndType(cpi)) {
                    signature = CremaMethodAccess.toJVMCI(constantPool.methodSignature(cpi), SymbolsSupport.getTypes());
                } else {
                    JavaMethod cachedMethod = constantPool.peekCachedMethod(cpi);
                    VMError.guarantee(cachedMethod != null, "Ristretto member invoke without symbolic name-and-type or cached method");
                    /*
                     * Method-body-only AOT metadata can retain either a resolved target or an
                     * unresolved JVMCI method while omitting the symbolic MemberRef payload.
                     * Reuse its published signature without initiating resolution or linkage.
                     */
                    signature = cachedMethod.getSignature();
                }
                layout = new InvokeLayout(signature.getReturnKind(), parameterSlots(signature, hasReceiver));
            } else {
                JavaMethod cachedInvoker = constantPool.peekCachedMethod(cpi);
                if (cachedInvoker instanceof InterpreterResolvedJavaMethod hostedInvoker) {
                    /*
                     * A hosted preserved call site stores its pre-linked invoker as a METHOD_REF,
                     * not a structural INVOKEDYNAMIC entry. Interpreter execution appends the
                     * separately hydrated appendix before invoking this static adapter, so recover
                     * the original bytecode layout by removing exactly that trailing object slot.
                     */
                    Signature invokerSignature = hostedInvoker.getSignature();
                    int parameterCount = invokerSignature.getParameterCount(false);
                    VMError.guarantee(hostedInvoker.isStatic() && parameterCount > 0 && invokerSignature.getParameterKind(parameterCount - 1) == JavaKind.Object,
                                    "Hosted invokedynamic invoker must be static and end with its object appendix");
                    layout = new InvokeLayout(invokerSignature.getReturnKind(), parameterSlots(invokerSignature, false) - JavaKind.Object.getSlotCount());
                } else {
                    InterpreterUnresolvedSignature signature = CremaMethodAccess.toJVMCI(constantPool.invokeDynamicSignature(cpi), SymbolsSupport.getTypes());
                    layout = new InvokeLayout(signature.getReturnKind(), signature.slotsForParameters(false));
                }
            }
            invokeBCIs[invokeIndex] = bci;
            layouts[invokeIndex] = layout;
            invokeIndex++;
        }
        VMError.guarantee(invokeIndex == invokeCount, "Ristretto invoke metadata count must remain stable while scanning bytecodes");
        return new InvokeLayoutTable(invokeBCIs, layouts);
    }

    /**
     * Computes the JVM stack slots consumed by one invocation, including the receiver when the
     * invocation is not static.
     */
    private static int parameterSlots(Signature signature, boolean hasReceiver) {
        int slots = hasReceiver ? 1 : 0;
        for (int parameterIndex = 0; parameterIndex < signature.getParameterCount(false); parameterIndex++) {
            slots += signature.getParameterKind(parameterIndex).getSlotCount();
        }
        return slots;
    }

    /**
     * Looks up the immutable layout for one deoptimization BCI without parsing bytecodes,
     * allocating, or consulting the interpreter linkage cache. The table is sorted because it is
     * populated in bytecode order, so a manual binary search keeps the uninterruptible call graph
     * self-contained and avoids depending on library search helpers.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public InvokeLayout lookupDeoptInvokeLayout(int bci) {
        return deoptInvokeLayouts.lookup(bci);
    }

    /** Compact immutable mapping from sorted invoke BCIs to their symbolic layouts. */
    private static final class InvokeLayoutTable {
        private final int[] invokeBCIs;
        private final InvokeLayout[] layouts;

        private InvokeLayoutTable(int[] invokeBCIs, InvokeLayout[] layouts) {
            VMError.guarantee(invokeBCIs.length == layouts.length, "Ristretto invoke metadata arrays must have equal length");
            this.invokeBCIs = invokeBCIs;
            this.layouts = layouts;
        }

        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        private boolean isEmpty() {
            return invokeBCIs.length == 0;
        }

        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        private InvokeLayout lookup(int bci) {
            int low = 0;
            int high = invokeBCIs.length - 1;
            while (low <= high) {
                int middle = (low + high) >>> 1;
                int middleBci = invokeBCIs[middle];
                if (middleBci < bci) {
                    low = middle + 1;
                } else if (middleBci > bci) {
                    high = middle - 1;
                } else {
                    return layouts[middle];
                }
            }
            return null;
        }
    }

    /**
     * Symbolic call-site facts required to reconstruct the operand stack at an invoke boundary.
     * These are intentionally the bytecode-level facts, not a linked adapter's effective calling
     * convention.
     */
    public static final class InvokeLayout {
        private final JavaKind returnKind;
        private final int argumentSlotCount;

        private InvokeLayout(JavaKind returnKind, int argumentSlotCount) {
            this.returnKind = returnKind;
            this.argumentSlotCount = argumentSlotCount;
        }

        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        public JavaKind getReturnKind() {
            return returnKind;
        }

        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        public int getArgumentSlotCount() {
            return argumentSlotCount;
        }
    }

    public boolean isCompilationAttemptLimitReached() {
        return compilationAttempts >= RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS ||
                        compilationState == RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS_REACHED;
    }

    /**
     * Publishes a freshly compiled installed-code object and advances the method state to
     * {@code COMPILED}.
     *
     * The installed-code pointer is published before the state transition so interpreter dispatch
     * never observes a compiled state without a current code object.
     *
     * @param code the newly compiled code object
     * @param installCode whether the current test configuration wants to publish {@code code}
     *            through {@link #installedCode}
     */
    public boolean onCompilationSuccess(SubstrateInstalledCodeImpl code, boolean installCode) {
        synchronized (invocationPublicationLock) {
            if (installCode && !code.isValid()) {
                return false;
            }
            if (installCode) {
                INSTALLED_CODE_UPDATER.set(this, code);
            }
            /*
             * Retire this request before publishing COMPILED: invalidation can reopen compilation
             * before manager completion, and a retry must not expose the old request. Callers that
             * already captured it still wait for its completion.
             */
            INVOCATION_COMPILATION_REQUEST_UPDATER.set(this, null);
            if (!RistrettoProfileSupport.COMPILATION_STATE_UPDATER.compareAndSet(this, RistrettoConstants.COMPILE_STATE_SUBMITTED,
                            RistrettoConstants.COMPILE_STATE_COMPILED)) {
                if (installCode) {
                    INSTALLED_CODE_UPDATER.compareAndSet(this, code, null);
                }
                throw GraalError.shouldNotReachHere(
                                String.format("Only a single compile of %s should ever reach the compile queue, it cannot be that we reach here with a different state but did %s",
                                                this, RistrettoProfileSupport.COMPILATION_STATE_UPDATER.get(this)));
            }
            return true;
        }
    }

    /**
     * Restores interpreter profiling after compilation-request preparation or a queued compilation
     * failed.
     *
     * Failed submission preparation and background compilations must not leave the method stuck in
     * {@code COMPILE_STATE_SUBMITTED}, otherwise profiling would stop permanently.
     */
    public void onCompilationFailure() {
        onCompilationFailure(null);
    }

    /**
     * Restores interpreter profiling after a retryable failure from {@code request}.
     *
     * <p>
     * A request-aware caller clears only its own ownership record before reopening the state. The
     * no-argument form is also used when submission preparation fails before a request is
     * published, and remains available for white-box state-machine tests that intentionally do not
     * create a request object.
     */
    public void onCompilationFailure(RistrettoCompilationRequest request) {
        int nextState = compilationAttempts >= RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS ? RistrettoConstants.COMPILE_STATE_MAX_ATTEMPTS_REACHED
                        : RistrettoConstants.COMPILE_STATE_INTERPRETED;
        while (RistrettoProfileSupport.COMPILATION_STATE_UPDATER.get(this) == RistrettoConstants.COMPILE_STATE_SUBMITTED) {
            if (request != null && getInvocationCompilationRequest() != request) {
                return;
            }
            /*
             * Remove this epoch's owner before reopening compilation. Otherwise a retry can publish
             * SUBMITTED while an Xcomp caller still observes this completed request from the prior
             * epoch and returns before the retry has finished.
             */
            if (request != null) {
                clearInvocationCompilationRequest(request);
            }
            if (RistrettoProfileSupport.COMPILATION_STATE_UPDATER.compareAndSet(this, RistrettoConstants.COMPILE_STATE_SUBMITTED, nextState)) {
                return;
            }
            PauseNode.pause();
        }
    }

    /**
     * Records that invocation-entry compilation hit a bailout that Graal declared non-retryable.
     *
     * Future profiling must not enqueue another invocation-entry compile for the same method; otherwise
     * the compile queue would repeatedly spend work on the same known-bailing graph.
     */
    public void onInvocationEntryPermanentBailout() {
        while (RistrettoProfileSupport.COMPILATION_STATE_UPDATER.get(this) == RistrettoConstants.COMPILE_STATE_SUBMITTED) {
            if (RistrettoProfileSupport.COMPILATION_STATE_UPDATER.compareAndSet(this, RistrettoConstants.COMPILE_STATE_SUBMITTED, RistrettoConstants.COMPILE_STATE_PERMANENT_BAILOUT)) {
                return;
            }
            PauseNode.pause();
        }
    }

    /**
     * Returns the mutable OSR trigger state for a precomputed loop backedge target.
     *
     * @param targetBCI bytecode index reached by a backward branch
     * @return the state for {@code targetBCI}, or {@code null} when this BCI is not an OSR entry
     *         candidate for the method
     */
    public RistrettoOSRBackedgeState getOSRBackedgeState(int targetBCI) {
        return osrBackedges.lookup(targetBCI);
    }

    /**
     * Atomically claims the right to submit one OSR compilation for {@code targetBCI}.
     *
     * @param targetBCI bytecode index reached by a backward branch
     * @return {@code true} for the single caller that may enqueue compilation; {@code false} for all
     *         concurrent or already-compiled attempts
     */
    public boolean claimOSRCompilation(int targetBCI) {
        return requireOSRBackedgeState(targetBCI).claimCompilation();
    }

    /**
     * Claims an OSR compilation and returns the request id that must be supplied by the eventual
     * completion callback.
     */
    public int claimOSRCompilationRequest(int targetBCI) {
        return requireOSRBackedgeState(targetBCI).claimCompilationRequest();
    }

    /**
     * Returns the current live OSR entry point for {@code targetBCI}, or a null pointer when no
     * installed code is ready to enter.
     */
    public CFunctionPointer getOSRInstalledCodeEntryPointIfLive(int targetBCI) {
        return requireOSRBackedgeState(targetBCI).installedCodeEntryPointIfLive();
    }

    /**
     * Attempts the final OSR-state publication. The compile/install caller owns rejected-code
     * invalidation after it releases the runtime-assumption monitor.
     */
    public boolean tryPublishOSRCompilation(int targetBCI, int requestId, SubstrateInstalledCodeImpl code, boolean installCode) {
        boolean published = requireOSRBackedgeState(targetBCI).onCompilationSuccess(this, requestId, code, installCode);
        if (published && installCode) {
            getOrCreateProfile().resetOSRBackedgeProcessing(targetBCI);
        }
        return published;
    }

    public void onOSRCompilationFailure(int targetBCI, int requestId) {
        if (requireOSRBackedgeState(targetBCI).onCompilationFailure(requestId)) {
            getOrCreateProfile().resetOSRBackedgeProcessing(targetBCI);
        }
    }

    public void onOSRPermanentCompilationFailure(int targetBCI, int requestId) {
        requireOSRBackedgeState(targetBCI).onPermanentCompilationFailure(requestId);
    }

    public int getOSRCompilationAttempts(int targetBCI) {
        return requireOSRBackedgeState(targetBCI).compilationAttempts();
    }

    public boolean isOSRCompilationAttemptLimitReached(int targetBCI) {
        return requireOSRBackedgeState(targetBCI).isCompilationAttemptLimitReached();
    }

    /**
     * Returns the currently published installed code for an OSR backedge target.
     *
     * @param targetBCI bytecode index used as the OSR entry point
     * @return installed code for {@code targetBCI}, or {@code null} when no code is published
     */
    public SubstrateInstalledCodeImpl getOSRInstalledCode(int targetBCI) {
        return requireOSRBackedgeState(targetBCI).installedCode();
    }

    /**
     * Checks whether an OSR backedge target has live installed code with a non-zero entry point.
     *
     * @param targetBCI bytecode index used as the OSR entry point
     * @return {@code true} when OSR can enter compiled code for {@code targetBCI}
     */
    public boolean hasOSRInstalledCode(int targetBCI) {
        SubstrateInstalledCodeImpl code = getOSRInstalledCode(targetBCI);
        return code != null && code.getEntryPoint() != 0;
    }

    /**
     * Invalidates all OSR installed-code entries owned by this method.
     */
    public void invalidateOSRInstalledCode() {
        osrBackedges.invalidateAll();
        MethodProfile currentProfile = profile;
        if (currentProfile != null) {
            currentProfile.resetOSRBackedgeProfiles();
        }
    }

    /**
     * Looks up an OSR backedge state and fails loudly when callers use a non-OSR BCI.
     *
     * @param targetBCI bytecode index reached by a backward branch
     * @return the existing OSR state for {@code targetBCI}
     */
    private RistrettoOSRBackedgeState requireOSRBackedgeState(int targetBCI) {
        RistrettoOSRBackedgeState state = getOSRBackedgeState(targetBCI);
        if (state == null) {
            throw VMError.shouldNotReachHere("No OSR backedge state for " + this + "@" + targetBCI);
        }
        return state;
    }

    /**
     * Invalidates the method-global runtime-compilation state only if {@code expectedInstalledCode}
     * is still the current installed code for this method.
     *
     * This keeps stale invalidations and reprofiling requests from older code objects from
     * resetting the profile or compile state of a newer compilation.
     *
     * @param expectedInstalledCode the installed-code object that triggered invalidation
     * @param reprofile whether the invalidation should also reset interpreter profiling
     */
    public void invalidateInstalledCode(SubstrateInstalledCodeImpl expectedInstalledCode, boolean reprofile) {
        boolean invalidatedInvocationCode;
        synchronized (invocationPublicationLock) {
            invalidatedInvocationCode = INSTALLED_CODE_UPDATER.compareAndSet(this, expectedInstalledCode, null);
            if (invalidatedInvocationCode) {
                RistrettoDiagnostics.InvalidatedCode.getAndIncrement();
                if (reprofile && usesInterpreterProfile()) {
                    RistrettoDiagnostics.ReprofileRequested.getAndIncrement();
                    reprofileInterpreterProfile();
                }
                transitionToInterpreted();
            }
        }
        if (!invalidatedInvocationCode) {
            invalidateOSRInstalledCode(expectedInstalledCode, reprofile);
        }
    }

    /**
     * Invalidates a single OSR installed-code object if it is still published by this method.
     *
     * <pre>
     * for each precomputed backedge entry:
     *     if entry.installedCode == expectedInstalledCode:
     *         clear that entry's installed code and submit state
     *         optionally reset the method profile, otherwise reset only this OSR backedge profile
     *         report that the invalidation was consumed
     * </pre>
     *
     * This keeps stale invalidations from one OSR target from clearing unrelated OSR compilations for
     * other loop backedges in the same method.
     */
    private boolean invalidateOSRInstalledCode(SubstrateInstalledCodeImpl expectedInstalledCode, boolean reprofile) {
        int invalidatedTargetBCI = osrBackedges.invalidateInstalledCode(expectedInstalledCode);
        if (invalidatedTargetBCI >= 0) {
            RistrettoDiagnostics.InvalidatedCode.getAndIncrement();
            if (reprofile) {
                RistrettoDiagnostics.ReprofileRequested.getAndIncrement();
                reprofileInterpreterProfile();
            }
            getOrCreateProfile().resetOSRBackedgeProfile(invalidatedTargetBCI);
            return true;
        }
        return false;
    }

    public void invalidate() {
        RistrettoDiagnostics.InvalidatedCode.getAndIncrement();
        // directly go back to interpreted if possible
        transitionToInterpreted();
        INSTALLED_CODE_UPDATER.set(this, null);
        invalidateOSRInstalledCode();
    }

    @Override
    public void reprofile() {
        RistrettoDiagnostics.ReprofileRequested.getAndIncrement();
        if (!usesInterpreterProfile()) {
            transitionToInterpreted();
            return;
        }
        // Reset profiling hotness before allowing new invocation-entry compilation claims.
        reprofileInterpreterProfile();
        transitionToInterpreted();
    }

    /** Resets the invocation count and profile maturity without clearing the collected profiling data. */
    private void reprofileInterpreterProfile() {
        invocationCount = 0;
        MethodProfile currentProfile = profile;
        if (currentProfile != null) {
            currentProfile.reprofile();
        }
    }

    /** Atomically increments the invocation count and returns the new value. */
    @AlwaysInline("Keep invocation counting on the method-entry fast path")
    public long incrementInvocationCount() {
        return (long) INVOCATION_COUNT_HANDLE.getAndAdd(this, 1L) + 1;
    }

    public long getInvocationCount() {
        return invocationCount;
    }

    /** Returns null if the method has no bytecodes to profile. */
    public MethodProfile getOrCreateProfileIfNeeded() {
        return hasProfiledBytecodes ? getOrCreateProfile() : null;
    }

    /** Returns the existing profile, or null if it has not been initialized. */
    public MethodProfile getProfile() {
        return profile;
    }

    /** Returns this method's profile, creating it if necessary. */
    public MethodProfile getOrCreateProfile() {
        MethodProfile currentProfile = profile;
        if (currentProfile == null) {
            return initializeProfile();
        }
        return currentProfile;
    }

    @Override
    public ProfilingInfo getProfilingInfo() {
        if (!usesInterpreterProfile()) {
            /*
             * TODO GR-74222: use image PGO profiles for Ristretto bytecodes preserved for runtime
             * inlining when the image was built with PGO.
             */
            return DefaultProfilingInfo.get(TriState.UNKNOWN);
        }
        return new RistrettoProfilingInfo(this);
    }

    @Override
    public ProfilingInfo getProfilingInfo(boolean includeNormal, boolean includeOSR) {
        // TODO GR-71494 - OSR support
        return getProfilingInfo();
    }

    @Override
    public SpeculationLog getSpeculationLog() {
        return speculationLog;
    }

    public RistrettoSpeculationLog getSubstrateSpeculationLog() {
        return speculationLog;
    }

    public void recordDeoptimization(DeoptimizationReason reason) {
        getOrCreateProfile().recordDeoptimization(reason);
    }

    /**
     * Allocate the profile once per method. Apart from test scenarios the profile is never set to
     * null again. Thus, the heavy locking code below is normally not run in a fast path.
     */
    @NeverInline("Keep profile allocation and locking out of the method-entry fast path")
    private synchronized MethodProfile initializeProfile() {
        if (profile == null) {
            profile = new MethodProfile(this, osrBackedges.targetBCIs());
        }
        return profile;
    }

    /** Resets all profiling state for tests; guest execution must be quiescent. */
    public synchronized void resetProfileForTesting() {
        invocationCount = 0;
        profile = null;
    }

    /**
     * Resets root and OSR compile-attempt state for runtime tests that reuse JVMCI method objects.
     */
    public void resetCompilationStateForTesting() {
        compilationState = RistrettoConstants.COMPILE_STATE_INIT_VAL;
        COMPILATION_ATTEMPTS_UPDATER.set(this, 0);
        osrBackedges.resetCompilationStateForTesting();
    }

    /**
     * Returns whether this method can use execution counters collected by the interpreter rather
     * than an AOT compilation profile.
     */
    private boolean usesInterpreterProfile() {
        return !RistrettoUtils.wasAOTCompiled(this) && RistrettoUtils.runtimeBytecodesAvailable(this);
    }

    @Override
    public boolean shouldBeInlined() {
        // TODO GR-74452: preserve AOT ForceInline-annotated methods.
        // TODO GR-74415: interpreter methods do not preserve ForceInline.
        return false;
    }

    @Override
    public boolean canBeInlined() {
        InterpreterResolvedJavaMethod interpreter = this.getInterpreterMethod();
        boolean bytecodesAvailable = RistrettoUtils.runtimeBytecodesAvailable(interpreter);
        if (RistrettoUtils.wasAOTCompiled(interpreter)) {
            return RistrettoUtils.canInlineAOT(interpreter) || bytecodesAvailable && interpreter.hasRuntimeCompilationBytecodesPreserved();
        }
        // until GR-71589 is fixed we assume every other method can be inlined
        return bytecodesAvailable;
    }

    @Override
    public boolean canBeStaticallyBound() {
        return interpreterMethod.canBeStaticallyBound();
    }

    @Override
    public String getName() {
        return interpreterMethod.getName();
    }

    @Override
    public byte[] getCode() {
        return interpreterMethod.getCode();
    }

    @Override
    public int getCodeSize() {
        return interpreterMethod.getCodeSize();
    }

    @Override
    public int getMaxStackSize() {
        return interpreterMethod.getMaxStackSize();
    }

    @Override
    public int getMaxLocals() {
        return interpreterMethod.getMaxLocals();
    }

    @Override
    public ConstantPool getConstantPool() {
        if (ristrettoConstantPool == null) {
            ristrettoConstantPool = RistrettoConstantPool.create(this);
        }
        return ristrettoConstantPool;
    }

    @Override
    public LineNumberTable getLineNumberTable() {
        return interpreterMethod.getLineNumberTable();
    }

    @Override
    public StackTraceElement asStackTraceElement(int bci) {
        return interpreterMethod.asStackTraceElement(bci);
    }

    @Override
    public LocalVariableTable getLocalVariableTable() {
        return interpreterMethod.getLocalVariableTable();
    }

    @Override
    public ExceptionHandler[] getExceptionHandlers() {
        if (rHandlers == null) {
            synchronized (this) {
                if (rHandlers == null) {
                    ExceptionHandler[] iHandlers = interpreterMethod.getExceptionHandlers();
                    ExceptionHandler[] effectiveRHandlers = new ExceptionHandler[iHandlers.length];
                    for (int i = 0; i < iHandlers.length; i++) {
                        final ExceptionHandler iHandler = iHandlers[i];
                        final JavaType catchType = iHandler.getCatchType();
                        if (catchType instanceof ResolvedJavaType) {
                            assert catchType instanceof InterpreterResolvedJavaType;
                            InterpreterResolvedJavaType iCatchType = (InterpreterResolvedJavaType) catchType;
                            RistrettoType rType = RistrettoType.getOrCreate(iCatchType);
                            effectiveRHandlers[i] = new ExceptionHandler(iHandler.getStartBCI(), iHandler.getEndBCI(), iHandler.getHandlerBCI(), iHandler.catchTypeCPI(), rType);
                        } else {
                            effectiveRHandlers[i] = iHandler;
                        }
                    }
                    rHandlers = effectiveRHandlers;
                }
            }
        }
        return rHandlers;
    }

    @Override
    public Signature getSignature() {
        return new RistrettoUnresolvedSignature(interpreterMethod.getSignature());
    }

    @Override
    public String toString() {
        return "RistrettoMethod{super=" + super.toString() + ", interpreterMethod=" + interpreterMethod + "}";
    }

    @Override
    public SubstrateType getDeclaringClass() {
        return RistrettoType.getOrCreate(interpreterMethod.getDeclaringClass());
    }

    @Override
    public int getModifiers() {
        return interpreterMethod.getModifiers();
    }

    @Override
    public boolean isVarArgs() {
        return interpreterMethod.isVarArgs();
    }

    @Override
    public boolean isInterface() {
        return interpreterMethod.isInterface();
    }

    @Override
    public boolean isSynchronized() {
        return interpreterMethod.isSynchronized();
    }

    @Override
    public boolean isStatic() {
        return interpreterMethod.isStatic();
    }

    @Override
    public boolean isConstructor() {
        return interpreterMethod.isConstructor();
    }

    @Override
    public boolean isFinalFlagSet() {
        return interpreterMethod.isFinalFlagSet();
    }

    @Override
    public boolean isPublic() {
        return interpreterMethod.isPublic();
    }

    @Override
    public boolean isPackagePrivate() {
        return interpreterMethod.isPackagePrivate();
    }

    @Override
    public boolean isPrivate() {
        return interpreterMethod.isPrivate();
    }

    @Override
    public boolean isProtected() {
        return interpreterMethod.isProtected();
    }

    @Override
    public boolean isTransient() {
        return interpreterMethod.isTransient();
    }

    @Override
    public boolean isStrict() {
        return interpreterMethod.isStrict();
    }

    @Override
    public boolean isVolatile() {
        return interpreterMethod.isVolatile();
    }

    @Override
    public boolean isNative() {
        return interpreterMethod.isNative();
    }

    @Override
    public boolean isAbstract() {
        return interpreterMethod.isAbstract();
    }

    @Override
    public boolean isConcrete() {
        return interpreterMethod.isConcrete();
    }

    @Override
    public boolean isLambdaFormCompiled() {
        return interpreterMethod.isLambdaFormCompiled();
    }

    @Override
    public CFunctionPointer getAOTEntrypoint() {
        assert !SubstrateUtil.HOSTED;
        assert SubstrateOptions.useRistretto();
        assert interpreterMethod.hasNativeEntryPoint();
        return interpreterMethod.getNativeEntryPoint();
    }

    public SubstrateMethod getOriginalRuntimeMethod() {
        return originalRuntimeMethod;
    }

    public void setOriginalRuntimeMethod(SubstrateMethod sMethod) {
        assert originalRuntimeMethod == null || originalRuntimeMethod == sMethod;
        if (originalRuntimeMethod == null) {
            synchronized (this) {
                if (originalRuntimeMethod == null) {
                    originalRuntimeMethod = sMethod;
                }
            }
        }
    }

    /**
     * Methods with runtime bytecodes can resume in the interpreter. AOT methods without retained
     * bytecodes keep the normal baseline-style deopt target.
     */
    @Override
    public DeoptTargetTier getDeoptTargetTier() {
        assert !SubstrateUtil.HOSTED && SubstrateOptions.useRistretto();
        return RistrettoOptions.useDeoptimization() && RistrettoUtils.runtimeBytecodesAvailable(this) ? DeoptTargetTier.Interpreter : DeoptTargetTier.BaselineCompiledCode;
    }

}
