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

package com.oracle.svm.core.jdk;

import static com.oracle.svm.core.invoke.MethodHandleUtils.JLI_PACKAGE;
import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import java.lang.StackWalker.Option;
import java.lang.StackWalker.StackFrame;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.Spliterator;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.c.function.CodePointer;
import org.graalvm.nativeimage.impl.InternalPlatform;
import org.graalvm.word.Pointer;
import org.graalvm.word.impl.Word;

import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Delete;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.guest.staging.core.code.CodeInfo;
import com.oracle.svm.core.code.CodeInfoAccess;
import com.oracle.svm.core.code.CodeInfoQueryResult;
import com.oracle.svm.core.code.CodeInfoTable;
import com.oracle.svm.core.code.FrameInfoQueryResult;
import com.oracle.svm.core.code.FrameSourceInfo;
import com.oracle.svm.guest.staging.core.code.UntetheredCodeInfo;
import com.oracle.svm.core.code.UntetheredCodeInfoAccess;
import com.oracle.svm.core.deopt.DeoptimizedFrame;
import com.oracle.svm.core.deopt.Deoptimizer;
import com.oracle.svm.core.deopt.VirtualFrame;
import com.oracle.svm.guest.staging.core.graal.stackvalue.UnsafeStackValue;
import com.oracle.svm.guest.staging.core.heap.StoredContinuation;
import com.oracle.svm.core.interpreter.InterpreterFrameSourceInfo;
import com.oracle.svm.core.interpreter.InterpreterSupport;
import com.oracle.svm.core.interpreter.InterpreterSupport.InterpretedFrameData;
import com.oracle.svm.core.interpreter.InterpreterSupport.StackWalkState;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.core.stack.JavaFrame;
import com.oracle.svm.core.stack.JavaFrames;
import com.oracle.svm.core.stack.JavaStackFrameVisitor;
import com.oracle.svm.core.stack.JavaStackWalk;
import com.oracle.svm.core.stack.JavaStackWalker;
import com.oracle.svm.core.thread.ContinuationInternals;
import com.oracle.svm.core.thread.ContinuationSupport;
import com.oracle.svm.core.thread.JavaThreads;
import com.oracle.svm.core.thread.VMThreads;
import com.oracle.svm.core.thread.Target_java_lang_VirtualThread;
import com.oracle.svm.core.thread.Target_jdk_internal_vm_Continuation;
import com.oracle.svm.core.thread.Target_jdk_internal_vm_ContinuationScope;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.BasedOnJDKClass;
import com.oracle.svm.shared.util.VMError;

import jdk.internal.reflect.ConstructorAccessor;
import jdk.internal.reflect.MethodAccessor;

@TargetClass(value = java.lang.StackWalker.class)
@Platforms(InternalPlatform.NATIVE_ONLY.class)
final class Target_java_lang_StackWalker {

    /**
     * Current continuation that the stack walker is on.
     */
    @Alias //
    Target_jdk_internal_vm_Continuation continuation;

    /**
     * Target continuation scope if we're iterating a {@link Target_jdk_internal_vm_Continuation}.
     */
    @Alias //
    Target_jdk_internal_vm_ContinuationScope contScope;

    @Alias Set<Option> options;
    @Alias boolean retainClassRef;

    @Substitute
    @NeverInline("Starting a stack walk in the caller frame")
    private void forEach(Consumer<? super StackFrame> action) {
        if (ContinuationSupport.isSupported() && continuation != null) {
            walk(stream -> {
                stream.forEach(action);
                return null;
            });
            return;
        }

        Pointer startSP = KnownIntrinsics.readCallerStackPointer();
        Pointer endSP = Word.nullPointer();
        if (ContinuationSupport.isSupported() && contScope != null) {
            var top = Target_jdk_internal_vm_Continuation.getCurrentContinuation(contScope);
            if (top != null) {
                /* Has a delimitation scope, so we need to stop the stack walk correctly. */
                endSP = ContinuationInternals.getBaseSP(top);
            }
        }

        boolean showHiddenFrames = options.contains(StackWalker.Option.SHOW_HIDDEN_FRAMES);
        boolean showReflectFrames = showHiddenFrames || options.contains(StackWalker.Option.SHOW_REFLECT_FRAMES);

        JavaStackWalker.walkCurrentThread(startSP, endSP, new JavaStackFrameVisitor() {
            @Override
            public boolean visitFrame(FrameSourceInfo frameInfo, Pointer sp) {
                if (!StackWalkerUtil.skipFrame(frameInfo, !showHiddenFrames, !showReflectFrames, false)) {
                    action.accept(new StackFrameImpl(frameInfo));
                }
                return true;
            }
        });
    }

    /*
     * NOTE: this implementation could be optimized by an intrinsic constant-folding operation in
     * case deep enough method inlining has happened.
     */
    @Substitute
    @NeverInline("Starting a stack walk in the caller frame")
    private Class<?> getCallerClass() {
        if (!retainClassRef) {
            throw new UnsupportedOperationException("This stack walker does not have RETAIN_CLASS_REFERENCE access");
        }
        if (continuation != null) {
            throw new UnsupportedOperationException("This stack walker walks a continuation");
        }

        /*
         * It is intentional that the StackWalker.options is ignored. The specification JavaDoc of
         * StackWalker.getCallerClass states:
         *
         * This method filters reflection frames, MethodHandle, and hidden frames regardless of the
         * SHOW_REFLECT_FRAMES and SHOW_HIDDEN_FRAMES options this StackWalker has been configured
         * with.
         */

        Pointer startSP = KnownIntrinsics.readCallerStackPointer();
        StackWalkerGetCallerClassVisitor visitor = new StackWalkerGetCallerClassVisitor();
        JavaStackWalker.walkCurrentThread(startSP, visitor);
        Class<?> result = visitor.result;
        if (result == null) {
            throw new IllegalCallerException("No calling frame");
        }
        return result;
    }

    @Substitute
    @NeverInline("Starting a stack walk in the caller frame")
    private <T> T walk(Function<? super Stream<StackFrame>, ? extends T> function) {
        JavaStackWalk stackWalk = UnsafeStackValue.get(JavaStackWalker.sizeOfJavaStackWalk());
        AbstractStackFrameSpliterator spliterator;
        if (ContinuationSupport.isSupported() && continuation != null) {
            /* Walk a yielded continuation. */
            spliterator = new ContinuationSpliterator(stackWalk, CurrentIsolate.getCurrentThread(), contScope, continuation);
        } else {
            /* Walk the stack of the current thread. */
            IsolateThread isolateThread = CurrentIsolate.getCurrentThread();
            Pointer sp = KnownIntrinsics.readCallerStackPointer();
            Pointer endSP = Word.nullPointer();
            if (ContinuationSupport.isSupported() && (contScope != null || JavaThreads.isCurrentThreadVirtual())) {
                var scope = (contScope != null) ? contScope : Target_java_lang_VirtualThread.continuationScope();
                var top = Target_jdk_internal_vm_Continuation.getCurrentContinuation(scope);
                if (top != null) {
                    /* Has a delimitation scope, so we need to stop the stack walk correctly. */
                    endSP = ContinuationInternals.getBaseSP(top);
                }
            }

            spliterator = new StackFrameSpliterator(stackWalk, isolateThread, sp, endSP);
        }

        try {
            return function.apply(StreamSupport.stream(spliterator, false));
        } finally {
            spliterator.invalidate();
        }
    }

    /**
     * The core stack-walking logic in this class must have the same behavior as
     * {@link JavaStackFrameVisitor}.
     */
    private abstract class AbstractStackFrameSpliterator implements Spliterator<StackFrame> {
        protected JavaStackWalk walk;
        protected final IsolateThread walkerThread;
        protected VirtualFrame deoptimizedVFrame;
        protected FrameInfoQueryResult vmLevelVFrame;
        protected FrameSourceInfo sourceLevelVFrame;
        protected final StackWalkState interpreterStackWalkState = new StackWalkState();

        AbstractStackFrameSpliterator(JavaStackWalk walk, IsolateThread walkerThread) {
            assert walk.isNonNull();
            assert walkerThread.isNonNull();
            this.walk = walk;
            this.walkerThread = walkerThread;
        }

        @Override
        public boolean tryAdvance(Consumer<? super StackFrame> action) {
            checkState();

            boolean showHiddenFrames = options.contains(StackWalker.Option.SHOW_HIDDEN_FRAMES);
            boolean showReflectFrames = showHiddenFrames || options.contains(StackWalker.Option.SHOW_REFLECT_FRAMES);

            FrameSourceInfo vFrame = null;
            while (true) {
                if (sourceLevelVFrame != null) {
                    vFrame = sourceLevelVFrame;
                    sourceLevelVFrame = sourceLevelVFrame.getCaller();
                } else if (deoptimizedVFrame != null) {
                    vFrame = translateToSourceLevelVFrames(deoptimizedVFrame.getFrameInfo(), true);
                    deoptimizedVFrame = deoptimizedVFrame.getCaller();
                } else if (vmLevelVFrame != null) {
                    vFrame = translateToSourceLevelVFrames(vmLevelVFrame, false);
                    vmLevelVFrame = vmLevelVFrame.getCaller();
                } else if (!advancePhysically()) {
                    /* No more physical frames, we are done. */
                    invalidate();
                    return false;
                }

                if (vFrame != null && !StackWalkerUtil.skipFrame(vFrame, !showHiddenFrames, !showReflectFrames, false)) {
                    action.accept(new StackFrameImpl(vFrame));
                    return true;
                }
            }
        }

        /**
         * Translates a VM-level frame to source-level frames and remembers any remaining translated
         * caller frames in {@link #sourceLevelVFrame}. The {@code deoptimizedFrame} flag identifies
         * virtual frames from a {@link DeoptimizedFrame}; those frames do not have their own
         * physical stack pointer, so implementations must avoid using the current physical frame SP
         * for them. Regular VM-level frames pass {@code false} and may use their current physical
         * frame SP.
         */
        private FrameSourceInfo translateToSourceLevelVFrames(FrameInfoQueryResult vFrame, boolean deoptimizedFrame) {
            if (InterpreterSupport.isEnabled()) {
                FrameSourceInfo sourceVFrame = getSourceLevelVFrames(vFrame, deoptimizedFrame);
                if (vFrame != sourceVFrame) {
                    this.sourceLevelVFrame = sourceVFrame == null ? null : sourceVFrame.getCaller();
                    return sourceVFrame;
                }
            }
            return vFrame;
        }

        @Override
        public Spliterator<StackFrame> trySplit() {
            return null;
        }

        @Override
        public long estimateSize() {
            return Long.MAX_VALUE;
        }

        @Override
        public int characteristics() {
            return Spliterator.IMMUTABLE | Spliterator.NONNULL | Spliterator.ORDERED;
        }

        @Uninterruptible(reason = "Wraps the now safe call to query frame information.", calleeMustBe = false)
        protected static CodeInfoQueryResult queryCodeInfoInterruptibly(CodeInfo info, CodePointer ip) {
            return CodeInfoTable.lookupCodeInfoQueryResult(info, ip);
        }

        protected void invalidate() {
            walk = Word.nullPointer();
        }

        protected void checkState() {
            if (walk.isNull()) {
                throw new IllegalStateException("Stack traversal no longer valid");
            } else if (walkerThread != CurrentIsolate.getCurrentThread() || !isWalkWithinCurrentStack()) {
                throw new IllegalStateException("Invalid thread");
            }
        }

        private boolean isWalkWithinCurrentStack() {
            Pointer walkPointer = (Pointer) walk;
            Pointer stackPointer = KnownIntrinsics.readStackPointer();
            var stackBase = VMThreads.StackBase.get();
            return walkPointer.aboveOrEqual(stackPointer) && (stackBase.equal(0) || walkPointer.belowThan(stackBase));
        }

        protected abstract boolean advancePhysically();

        protected abstract FrameSourceInfo getSourceLevelVFrames(FrameInfoQueryResult vFrame, boolean deoptimizedFrame);
    }

    final class ContinuationSpliterator extends AbstractStackFrameSpliterator {
        private final Target_jdk_internal_vm_ContinuationScope contScope;

        private boolean initialized;
        private Target_jdk_internal_vm_Continuation continuation;
        private StoredContinuation stored;
        private final InterpretedFrameData interpretedFrameData = new InterpretedFrameData();

        ContinuationSpliterator(JavaStackWalk walk, IsolateThread walkerThread, Target_jdk_internal_vm_ContinuationScope contScope, Target_jdk_internal_vm_Continuation continuation) {
            super(walk, walkerThread);
            this.contScope = contScope;
            this.continuation = continuation;
        }

        @Override
        protected boolean advancePhysically() {
            assert continuation != null;

            do {
                if (contScope != null) {
                    /* Navigate to the continuation that matches the scope. */
                    while (continuation != null && continuation.getScope() != contScope) {
                        continuation = continuation.getParent();
                    }
                }

                if (continuation == null) {
                    return false;
                }

                /*
                 * Store the StoredContinuation object in a field to avoid problems in case that the
                 * continuation continues execution in another thread in the meanwhile. Capture it
                 * only once per continuation so resuming and yielding again cannot replace the
                 * snapshot while the walk still contains pointers into its original frames.
                 */
                if (!initialized) {
                    stored = ContinuationInternals.getStoredContinuation(continuation);
                }
                if (stored == null) {
                    return false;
                }

                if (advancePhysically0()) {
                    return true;
                } else {
                    /*
                     * We reached the end of the current continuation. Try to continue in the
                     * parent.
                     */
                    continuation = continuation.getParent();
                    initialized = false;
                    stored = null;
                }
            } while (continuation != null);

            return false;
        }

        @Uninterruptible(reason = "Prevent GC while in this method.")
        private boolean advancePhysically0() {
            if (initialized) {
                /*
                 * Because we are interruptible in between walking frames, pointers into the stored
                 * continuation become invalid if a garbage collection moves the object. So, we need
                 * to update all cached stack pointer values before we can continue the walk.
                 */
                JavaStackWalker.updateStackPointerForContinuation(walk, stored);
            } else {
                initialized = true;
                JavaStackWalker.initializeForContinuation(walk, stored);
            }

            if (!JavaStackWalker.advanceForContinuation(walk, stored)) {
                return false;
            }

            JavaFrame frame = getCurrentFrame();
            UntetheredCodeInfo untetheredInfo = frame.getIPCodeInfo();
            VMError.guarantee(UntetheredCodeInfoAccess.isAOTImageCode(untetheredInfo));

            Object tether = CodeInfoAccess.acquireTether(untetheredInfo);
            try {
                CodeInfo info = CodeInfoAccess.convert(untetheredInfo, tether);
                /* This interruptible call might trigger a GC that moves continuation objects. */
                CodeInfoQueryResult physicalFrame = queryCodeInfoInterruptibly(info, frame.getIP());
                vmLevelVFrame = physicalFrame.getFrameInfo();
            } finally {
                CodeInfoAccess.releaseTether(untetheredInfo, tether);
            }
            return true;
        }

        @Override
        protected void invalidate() {
            super.invalidate();
            continuation = null;
            stored = null;
        }

        @Override
        protected FrameSourceInfo getSourceLevelVFrames(FrameInfoQueryResult vFrame, boolean deoptimizedFrame) {
            assert InterpreterSupport.isEnabled();

            captureInterpreterStackWalkData(vFrame);
            FrameSourceInfo result = JavaStackFrameVisitor.getSourceLevelVFrames(vFrame, Word.nullPointer(), interpretedFrameData, interpreterStackWalkState);
            interpretedFrameData.clear();
            return result;
        }

        /**
         * Captures stack-walking-related data for the given VM-level virtual frame. Root data is
         * stored in {@link #interpretedFrameData}, while threaded-handler state is stored in
         * {@link #interpreterStackWalkState}. This needs to be done while in
         * {@link Uninterruptible} code because a raw stack pointer is used to access the
         * {@link StoredContinuation}.
         */
        @Uninterruptible(reason = "StoredContinuation must not move.")
        private void captureInterpreterStackWalkData(FrameInfoQueryResult vFrame) {
            assert InterpreterSupport.isEnabled();
            if (vFrame == null) {
                return;
            }

            /* Update the SP as the stored continuation object may have moved. */
            JavaStackWalker.updateStackPointerForContinuation(walk, stored);
            Pointer sp = getCurrentFrame().getSP();

            InterpreterSupport.singleton().captureStackWalkFrameData(vFrame, sp, interpretedFrameData, interpreterStackWalkState);
        }

        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        private JavaFrame getCurrentFrame() {
            JavaFrame frame = JavaStackWalker.getCurrentFrame(walk);
            VMError.guarantee(!JavaFrames.isEntryPoint(frame), "Entry point frames are not supported");
            VMError.guarantee(!JavaFrames.isUnknownFrame(frame), "Stack walk must not encounter unknown frame");
            VMError.guarantee(!Deoptimizer.checkIsDeoptimized(frame), "Deoptimized frames are not supported");
            return frame;
        }
    }

    final class StackFrameSpliterator extends AbstractStackFrameSpliterator {
        private final Pointer startSP;
        private final Pointer endSP;

        private boolean initialized;

        StackFrameSpliterator(JavaStackWalk walk, IsolateThread walkerThread, Pointer startSP, Pointer endSP) {
            super(walk, walkerThread);
            this.initialized = false;
            this.startSP = startSP;
            this.endSP = endSP;
        }

        @Override
        @Uninterruptible(reason = "Prevent deoptimization of stack frames while in this method.")
        protected boolean advancePhysically() {
            if (!initialized) {
                initialized = true;
                JavaStackWalker.initialize(walk, walkerThread, startSP, endSP);
            }

            if (!JavaStackWalker.advance(walk, walkerThread)) {
                return false;
            }

            JavaFrame frame = getCurrentFrame();
            DeoptimizedFrame deoptimizedFrame = Deoptimizer.checkEagerDeoptimized(frame);
            if (deoptimizedFrame != null) {
                this.deoptimizedVFrame = deoptimizedFrame.getTopFrame();
            } else {
                UntetheredCodeInfo untetheredInfo = frame.getIPCodeInfo();
                Object tether = CodeInfoAccess.acquireTether(untetheredInfo);
                try {
                    CodeInfo info = CodeInfoAccess.convert(untetheredInfo, tether);
                    CodeInfoQueryResult physicalFrame = queryCodeInfoInterruptibly(info, frame.getIP());
                    vmLevelVFrame = physicalFrame.getFrameInfo();
                } finally {
                    CodeInfoAccess.releaseTether(untetheredInfo, tether);
                }
            }

            return true;
        }

        @Override
        protected FrameSourceInfo getSourceLevelVFrames(FrameInfoQueryResult vFrame, boolean deoptimizedFrame) {
            assert InterpreterSupport.isEnabled();

            /*
             * A deoptimized virtual frame does not have its own physical stack pointer. The current
             * physical frame SP belongs to the deopt stub frame, so pass the null sentinel and fail
             * loudly if source-frame translation tries to use it.
             */
            Pointer sp = deoptimizedFrame ? Word.nullPointer() : getCurrentFrame().getSP();
            return JavaStackFrameVisitor.getSourceLevelVFrames(vFrame, sp, null, interpreterStackWalkState);
        }

        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        private JavaFrame getCurrentFrame() {
            JavaFrame frame = JavaStackWalker.getCurrentFrame(walk);
            VMError.guarantee(!JavaFrames.isUnknownFrame(frame), "Stack walk must not encounter unknown frame");
            return frame;
        }
    }

    final class StackFrameImpl implements StackWalker.StackFrame {
        private final FrameSourceInfo frameInfo;
        private StackTraceElement ste;

        StackFrameImpl(FrameSourceInfo frameInfo) {
            this.frameInfo = frameInfo;
        }

        @Override
        public String getClassName() {
            return frameInfo.getSourceClassName();
        }

        @Override
        public String getMethodName() {
            return frameInfo.getSourceMethodName();
        }

        @Override
        public MethodType getMethodType() {
            if (!retainClassRef) {
                throw new UnsupportedOperationException("This stack walker does not have RETAIN_CLASS_REFERENCE access");
            }
            return MethodType.fromMethodDescriptorString(getDescriptor(), DynamicHub.fromClass(getDeclaringClass()).getClassLoader());
        }

        @Override
        public String getDescriptor() {
            if (frameInfo instanceof FrameInfoQueryResult frameInfoQueryResult) {
                String descriptor = frameInfoQueryResult.getSourceMethodSignature();
                if (descriptor == null) {
                    throw new UnsupportedOperationException("Method descriptor metadata is not available for this stack frame");
                }
                return descriptor;
            }
            if (InterpreterSupport.isEnabled() && frameInfo instanceof InterpreterFrameSourceInfo interpreterFrameSourceInfo) {
                return interpreterFrameSourceInfo.getInterpretedMethod().getSignature().toMethodDescriptor();
            }
            throw VMError.shouldNotReachHere("Unknown frame source info type: " + frameInfo.getClass().getName());
        }

        @Override
        public Class<?> getDeclaringClass() {
            if (!retainClassRef) {
                throw new UnsupportedOperationException("This stack walker does not have RETAIN_CLASS_REFERENCE access");
            }
            return frameInfo.getSourceClass();
        }

        @Override
        public int getByteCodeIndex() {
            return frameInfo.getBci();
        }

        @Override
        public String getFileName() {
            return frameInfo.getSourceFileName();
        }

        @Override
        public int getLineNumber() {
            return frameInfo.getSourceLineNumber();
        }

        @Override
        public boolean isNativeMethod() {
            return frameInfo.isNativeMethod();
        }

        @Override
        public StackTraceElement toStackTraceElement() {
            if (ste == null) {
                ste = frameInfo.getSourceReference();
            }
            return ste;
        }

        @Override
        public String toString() {
            return toStackTraceElement().toString();
        }
    }
}

@TargetClass(className = "java.lang.StackFrameInfo")
@Delete
final class Target_java_lang_StackFrameInfo {
}

@TargetClass(className = "java.lang.StackStreamFactory")
@Delete
final class Target_java_lang_StackStreamFactory {
}

final class StackWalkerUtil {
    /// Implements the frame skipping semantics required for [StackWalker] which are different from
    /// the ones used in other stack walking mechanisms (e.g., different from
    /// [jdk.internal.reflect.Reflection#getCallerClass()]).
    ///
    /// In particular what is considered a "reflection" frame is different.
    /// * [StackWalker] considers all methods from [Method], [Constructor], [MethodAccessor] and its
    /// subclasses, [ConstructorAccessor] and its subclasses;
    /// * while [jdk.internal.reflect.Reflection#getCallerClass()] only considers
    /// [Method#invoke(Object, Object...)] and methods from the JDK's internal [MethodAccessor]
    /// implementations.
    static boolean skipFrame(FrameSourceInfo frameSourceInfo, boolean skipHiddenFrames, boolean skipReflectFrames, boolean skipMethodHandleFrames) {
        if (!StackTraceUtils.shouldShowFrame(frameSourceInfo, !skipHiddenFrames)) {
            return true;
        }
        Class<?> clazz = frameSourceInfo.getSourceClass();
        if (skipReflectFrames && isReflectionFrame(clazz)) {
            return true;
        }
        if (skipMethodHandleFrames && isMethodHandleFrame(clazz)) {
            return true;
        }
        return false;
    }

    private static boolean isMethodHandleFrame(Class<?> c) {
        return c.getPackageName().equals(JLI_PACKAGE);
    }

    private static boolean isReflectionFrame(Class<?> c) {
        return c == Method.class ||
                        c == Constructor.class ||
                        MethodAccessor.class.isAssignableFrom(c) ||
                        ConstructorAccessor.class.isAssignableFrom(c);
    }
}

/// This visitor finds the caller class as required for [StackWalker#getCallerClass()]. Note
/// that this is different from the semantics of [jdk.internal.reflect.Reflection#getCallerClass()].
///
/// The expected frame layout is:
/// ```
/// StackWalker::getCallerClass method
/// 0: caller-sensitive method
/// 1: caller class
/// ```
///
/// However, during the walk the following frames are ignored:
/// * [jdk.internal.vm.annotation.Hidden] frames (currently approximated in this implementation)
/// * Any frame from the `java.lang.invoke` package
/// * Any frame from the following reflection classes:
/// * [Method]
/// * [Constructor]
/// * [MethodAccessor] or its subtypes
/// * [ConstructorAccessor] or its subtypes
///
/// See `java.lang.StackStreamFactory.CallerClassFinder`.
@BasedOnJDKClass(className = "java.lang.StackStreamFactory", innerClass = "CallerClassFinder")
class StackWalkerGetCallerClassVisitor extends JavaStackFrameVisitor {
    /// This is used to skip the caller-sensitive method
    private boolean ignoreFirst;
    Class<?> result;

    StackWalkerGetCallerClassVisitor() {
        this.ignoreFirst = true;
    }

    @Override
    public boolean visitFrame(FrameSourceInfo frameSourceInfo, Pointer sp) {
        if (skipFrame(frameSourceInfo)) {
            return true;
        }
        if (ignoreFirst) {
            // this should be the caller-sensitive frame.
            ignoreFirst = false;
            return true;
        } else {
            // Found the caller frame, remember it and end the stack walk.
            result = frameSourceInfo.getSourceClass();
            return false;
        }
    }

    private static boolean skipFrame(FrameSourceInfo frameSourceInfo) {
        return StackWalkerUtil.skipFrame(frameSourceInfo, true, true, true);
    }
}
