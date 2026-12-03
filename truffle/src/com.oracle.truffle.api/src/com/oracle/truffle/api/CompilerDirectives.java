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
package com.oracle.truffle.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Objects;
import java.util.concurrent.Callable;

import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.ExplodeLoop.LoopExplosionKind;

/**
 * Directives that influence the optimizations of the Truffle compiler. All of the operations have
 * no effect when executed in the Truffle interpreter.
 *
 * @since 0.8 or earlier
 */
public final class CompilerDirectives {

    private CompilerDirectives() {
    }

    /** @since 0.8 or earlier */
    public static final double LIKELY_PROBABILITY = 0.75;
    /** @since 0.8 or earlier */
    public static final double UNLIKELY_PROBABILITY = 1.0 - LIKELY_PROBABILITY;
    /** @since 0.8 or earlier */
    public static final double SLOWPATH_PROBABILITY = 0.0001;
    /** @since 0.8 or earlier */
    public static final double FASTPATH_PROBABILITY = 1.0 - SLOWPATH_PROBABILITY;

    /**
     * Directive for the compiler to discontinue compilation at this code position and instead
     * insert a transfer to the interpreter.
     *
     * @since 0.8 or earlier
     */
    public static void transferToInterpreter() {
        /*
         * We unconditionally call into the runtime as the runtime needs to know where these
         * transferToInterpreter calls happen e.g. for analysis during host compilation.
         */
        Truffle.getRuntime().notifyTransferToInterpreter();
    }

    /**
     * Directive for the compiler to discontinue compilation at this code position and instead
     * insert a transfer to the interpreter, invalidating the currently executing machine code.
     *
     * @since 0.8 or earlier
     */
    public static void transferToInterpreterAndInvalidate() {
        /*
         * We unconditionally call into the runtime as the runtime needs to know where these
         * transferToInterpreter calls happen e.g. for analysis during host compilation.
         */
        Truffle.getRuntime().notifyTransferToInterpreter();
    }

    /**
     * Returns a boolean value indicating whether the method is executed in the interpreter.
     *
     * @return {@code true} when executed in the interpreter, {@code false} in compiled code.
     * @since 0.8 or earlier
     */
    public static boolean inInterpreter() {
        return true;
    }

    /**
     * Returns a boolean value indicating whether the method is executed in a compilation tier which
     * can be replaced with a higher tier (e.g. interpretation tier can be replaced by a first tier,
     * a first tier by a second tier compilation).
     *
     * @return {@code true} when executed in the first tier Truffle compilation, {@code false}
     *         otherwise.
     * @since 22.0.0
     */
    public static boolean hasNextTier() {
        return true;
    }

    /**
     * Returns a boolean value indicating whether the method is executed in the compiled code.
     *
     * @return {@code false} when executed in the interpreter, {@code true} in compiled code.
     * @since 0.8 or earlier
     */
    public static boolean inCompiledCode() {
        return false;
    }

    /**
     * Inserts a state-split marker at this program point so deoptimization restores frame state for
     * the current bytecode location.
     * <p>
     * This is intended for bytecode interpreters that need reliable transfer-to-interpreter
     * transition reporting at specific program points.
     *
     * @since 25.1
     */
    public static void preserveFrameStateHere() {
    }

    /**
     * Returns a boolean value indicating whether the method is executed in the root of a Truffle
     * compilation.
     *
     * @return {@code false} when executed in the interpreter or in an inlined {@link CallTarget},
     *         {@code true} when in non-inlined compiled code.
     * @since 0.28 or earlier
     */
    public static boolean inCompilationRoot() {
        return false;
    }

    /**
     * Returns a boolean indicating whether or not a given value is seen as constant in optimized
     * code. If this method is called in the interpreter this method will always return
     * <code>true</code>.
     *
     * Note that optimizations that a compiler will apply to code that is conditional on
     * <code>isCompilationConstant</code> may be limited. For this reason
     * <code>isCompilationConstant</code> is not recommended for use to select between alternate
     * implementations of functionality depending on whether a value is constant. Instead, it is
     * intended for use as a diagnostic mechanism.
     *
     * @param value
     * @return {@code true} when given value is seen as compilation constant, {@code false} if not
     *         compilation constant.
     * @since 0.8 or earlier
     */
    public static boolean isCompilationConstant(Object value) {
        return CompilerDirectives.inInterpreter();
    }

    // @formatter:off
    /**
     * Returns a boolean indicating whether a given value is seen as constant during the initial
     * partial evaluation phase. If this method is called in the interpreter this method will always
     * return <code>true</code>.
     * <p>
     * Because of that one should consider if the code guarded by this check should be run in interpreter or not.
     * If it's faster to not run the guarded code in interpreter one can use:
     * {@snippet :
     * if (CompilerDirectives.inCompiledCode() && CompilerDirectives.isPartialEvaluationConstant(value)) {
     *     // logic only run in compiled code if value is a PE constant
     * }
     * }
     * but beware that code is never run in interpreter and so might lead to subtle bugs and is harder to debug.
     * If it does not matter much whether the code runs in interpreter it's best to just:
     * {@snippet :
     * if (CompilerDirectives.isPartialEvaluationConstant(value)) {
     *     // logic run in interpreter and in compiled code if value is a PE constant
     * }
     * }
     *
     * @param value
     * @return {@code true} when given value is seen as compilation constant or in interpreter, {@code false} otherwise.
     * @since 0.8 or earlier
     */
    // @formatter:on
    public static boolean isPartialEvaluationConstant(Object value) {
        return CompilerDirectives.inInterpreter();
    }

    /**
     * Directive for the compiler that the given runnable should only be executed in the interpreter
     * and ignored in the compiled code.
     *
     * @param runnable the closure that should only be executed in the interpreter
     * @since 0.8 or earlier
     */
    public static void interpreterOnly(Runnable runnable) {
        runnable.run();
    }

    /**
     * Directive for the compiler that the given callable should only be executed in the
     * interpreter.
     *
     * @param callable the closure that should only be executed in the interpreter
     * @return the result of executing the closure in the interpreter and null in the compiled code
     * @throws Exception If the closure throws an exception when executed in the interpreter.
     * @since 0.8 or earlier
     */
    public static <T> T interpreterOnly(Callable<T> callable) throws Exception {
        return callable.call();
    }

    /**
     * Injects a probability for the given condition into the probability information of the
     * immediately succeeding branch instruction for the condition. The probability must be a value
     * between 0.0 and 1.0 (inclusive). The condition should not be a combined condition.
     *
     * Example usage immediately before an if statement (it specifies that the likelihood for a to
     * be greater than b is 90%):
     *
     * <code>
     * if (injectBranchProbability(0.9, a &gt; b)) {
     *    // ...
     * }
     * </code>
     *
     * Example usage for a combined condition (it specifies that the likelihood for a to be greater
     * than b is 90% and under the assumption that this is true, the likelihood for a being 0 is
     * 10%):
     *
     * <code>
     * if (injectBranchProbability(0.9, a &gt; b) &amp;&amp; injectBranchProbability(0.1, a == 0)) {
     *    // ...
     * }
     * </code>
     *
     * There are predefined constants for commonly used probabilities (see
     * {@link #LIKELY_PROBABILITY} , {@link #UNLIKELY_PROBABILITY}, {@link #SLOWPATH_PROBABILITY},
     * {@link #FASTPATH_PROBABILITY} ).
     *
     * For probabilities measured while executing the current program, use
     * {@link #reportBranchProbability(double, boolean)} instead.
     *
     * @param probability the probability value between 0.0 and 1.0 that should be injected
     * @since 0.8 or earlier
     */
    public static boolean injectBranchProbability(double probability, boolean condition) {
        assert probability >= 0.0 && probability <= 1.0;
        return condition;
    }

    /**
     * Supplies a probability measured during execution of the current program to the compiler as
     * profile data for the branch that consumes the condition. If no measured probability is
     * available, use the condition directly instead of supplying a default.
     * <p>
     * The probability must be constant during compilation. As with
     * {@link #injectBranchProbability(double, boolean)}, pass a simple condition and use the result
     * as a branch condition.
     *
     * @param probability the measured probability that the condition is true, between 0.0 and 1.0
     *            (inclusive)
     * @param condition the condition to profile
     * @return the condition, unchanged
     * @since 25.7
     */
    public static boolean reportBranchProbability(double probability, boolean condition) {
        assert probability >= 0.0 && probability <= 1.0;
        return condition;
    }

    /**
     * Bails out of a compilation (e.g., for guest language features that should never be compiled).
     *
     * @param reason the reason for the bailout
     * @since 0.8 or earlier
     */
    public static void bailout(String reason) {
    }

    /**
     * Marks fields that should be considered final for a Truffle compilation although they are not
     * final while executing in the interpreter. If the field type is an array type, the compiler
     * considers reads with a constant index as constants.
     *
     * @since 0.8 or earlier
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.FIELD})
    public @interface CompilationFinal {
        /**
         * Specifies the number of array dimensions to be marked as compilation final.
         *
         * This value should be specified for all array-typed compilation-final fields and should be
         * left unspecified for other field types for which it has no meaning.
         *
         * The allowed range is from 0 to the number of declared array dimensions (inclusive).
         * Specifically, a {@code dimensions} value of 0 marks only the reference to the (outermost)
         * array as final but not its elements, a value of 1 marks the outermost array and all its
         * elements as final but not the elements of any nested arrays.
         *
         * For compatibility reasons, array-typed fields without an explicit {@code dimensions}
         * parameter default to the number of array dimensions declared in the field type.
         *
         * @since 0.14
         */
        int dimensions() default -1;
    }

    /**
     * Marks a method that it is considered as a boundary for Truffle partial evaluation.
     *
     * @since 0.8 or earlier
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.CONSTRUCTOR})
    public @interface TruffleBoundary {

        /**
         * Determines whether execution should be transferred to the interpreter if an exception is
         * thrown across this boundary, in which case the caller's compiled code is invalidated and
         * will not transfer to the interpreter on exceptions for this method again.
         *
         * @since 0.28
         */
        boolean transferToInterpreterOnException() default true;

        /**
         * Considers this Truffle boundary invoke as an inlining candidate.
         *
         * Partial evaluation cannot inline a boundary, but a later inlining pass can.
         *
         * @since 0.27
         */
        boolean allowInlining() default false;
    }

    /**
     * Marks classes as value types. Reference comparisons (==) between instances of those classes
     * have undefined semantics and can either return true or false.
     *
     * @since 0.8 or earlier
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE})
    public @interface ValueType {
    }

    /**
     * Marks a method or constructor as a candidate for early inlining during Truffle compilation.
     * <p>
     * Methods annotated with {@code @EarlyInline} are considered by a dedicated early inlining
     * phase before partial evaluation. This exposes the helper's control flow and state updates
     * directly in the caller so that other Truffle directives such as {@link ExplodeLoop} and
     * {@link EarlyEscapeAnalysis} can see and optimize them.
     * <p>
     * Only direct calls whose target method is annotated are considered, and normal inlining
     * preconditions still apply. Indirect calls, native methods, and methods that cannot be inlined
     * are ignored.
     *
     * <h3>Typical use cases</h3>
     * <ul>
     * <li>Inlining small branch or bytecode handlers into a
     * {@link ExplodeLoop.LoopExplosionKind#MERGE_EXPLODE merge-exploded} interpreter loop so that
     * loop explosion can merge state across the helper call.</li>
     * <li>Inlining helpers that update non-escaping state objects in methods annotated with
     * {@link EarlyEscapeAnalysis}, improving escape analysis and scalar replacement.</li>
     * </ul>
     *
     * <h3>Example: early inlining of a branch handler</h3>
     *
     * <pre>
     * {@code
     * &#64;CompilationFinal(dimensions = 1) private final byte[] bytecodes = new byte[]{0, 1, 4, 2, 3};
     *
     * &#64;ExplodeLoop(kind = LoopExplosionKind.MERGE_EXPLODE)
     * int execute(Boolean v) {
     *     byte[] bc = this.bytecodes;
     *     int bci = 0;
     *     while (true) {
     *         CompilerAsserts.partialEvaluationConstant(bci);
     *         switch (bc[bci]) {
     *             case 0:
     *                 bci++;
     *                 break;
     *             case 1:
     *                 // {@code branchTrue} is inlined before partial evaluation.
     *                 bci = branchTrue(bc, bci, v);
     *                 break;
     *             case 2:
     *                 return 41;
     *             case 3:
     *                 return 42;
     *             default:
     *                 throw CompilerDirectives.shouldNotReachHere();
     *         }
     *     }
     * }
     *
     * &#64;EarlyInline
     * private static int branchTrue(byte[] bc, int bci, Boolean v) {
     *     if (v) {
     *         return bc[bci + 1];
     *     } else {
     *         return bci + 2;
     *     }
     * }
     * }
     * </pre>
     *
     * @since 25.1
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.CONSTRUCTOR})
    public @interface EarlyInline {
    }

    /**
     * Requests the Truffle compiler to run escape analysis on this method before partial
     * evaluation.
     * <p>
     * When a method or constructor is annotated with {@code @EarlyEscapeAnalysis}, a dedicated
     * partial escape analysis phase is executed for that method before partial evaluation. This
     * allows allocations that do not escape the method to be virtualized or eliminated, and their
     * fields to be treated as partial-evaluation-time constants where possible.
     *
     * <h3>Typical use cases</h3>
     * <ul>
     * <li>Methods that allocate temporary objects whose fields are used only locally and are
     * expected to become constants after partial evaluation.</li>
     * <li>Interpreters that keep loop state in a small object (for example a bytecode index), in
     * combination with {@link ExplodeLoop} and {@link EarlyInline}, so that the state object can be
     * fully scalar replaced.</li>
     * </ul>
     *
     * <h3>Example: non-escaping temporary object</h3>
     *
     * <pre>{@code
     * &#64;EarlyEscapeAnalysis
     * private static int computeConstant() {
     *     TestEscape v = new TestEscape(42);
     *     CompilerAsserts.partialEvaluationConstant(v.value);
     *     // After early escape analysis and partial evaluation this method reduces to "return 42".
     *     return v.value;
     * }
     *
     * static final class TestEscape {
     *     int value;
     *
     *     TestEscape(int value) {
     *         this.value = value;
     *     }
     * }
     * }</pre>
     *
     * <h3>Example: loop state object in a merge-exploded interpreter</h3>
     *
     * <pre>
     * {@code
     * static final class BytecodeIndex {
     *     int bci;
     * }
     *
     * &#64;CompilationFinal(dimensions = 1) private final byte[] bytecodes = new byte[]{0, 1, 4, 2, 3};
     *
     * &#64;ExplodeLoop(kind = LoopExplosionKind.MERGE_EXPLODE)
     * &#64;EarlyEscapeAnalysis
     * int execute(Boolean v) {
     *     byte[] bc = this.bytecodes;
     *     BytecodeIndex index = new BytecodeIndex();
     *     while (true) {
     *         CompilerAsserts.partialEvaluationConstant(index.bci);
     *         switch (bc[index.bci]) {
     *             case 0:
     *                 index.bci++;
     *                 break;
     *             case 1:
     *                 // {@code branchTrue} is early inlined and sees the virtual {@code index}
     *                 // object.
     *                 branchTrue(bc, index, v);
     *                 break;
     *             case 2:
     *                 return 41;
     *             case 3:
     *                 return 42;
     *             case 4:
     *                 throw CompilerDirectives.shouldNotReachHere();
     *         }
     *     }
     * }
     *
     * @EarlyInline
     * private static void branchTrue(byte[] bc, BytecodeIndex index, Boolean v) {
     *     if (v) {
     *         index.bci = bc[index.bci + 1];
     *     } else {
     *         index.bci = index.bci + 2;
     *     }
     * }
     * }
     * </pre>
     *
     * @since 25.1
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.CONSTRUCTOR})
    public @interface EarlyEscapeAnalysis {
    }

    /**
     * Ensures that the given object is not virtual, i.e., not removed by Escape Analysis at the
     * point of this call.
     *
     * @param obj the object to exclude from Escape Analysis
     * @since 0.8 or earlier
     */
    public static void materialize(Object obj) {
    }

    /**
     * Prevents the compiler from moving an allocation, enabling precise {@link OutOfMemoryError}
     * exception locations. This intrinsic ensures the allocation's immobility and guarantees that
     * the compiler's optimizations do not eliminate the allocation. Imposing such a restriction can
     * hinder certain compiler optimizations, potentially degrading performance. If the intrinsic
     * does not find an allocation as its argument, it causes a runtime compilation failure,
     * invoking {@link CompilerDirectives#bailout(String)}.
     *
     * <b>Example usage:</b>
     *
     * <pre>{@code
     * int[] tryAllocateArray() {
     *     int[] array;
     *     try {
     *         array = CompilerDirectives.ensureAllocatedHere(new int[42]);
     *     } catch (OutOfMemoryError e) {
     *         // handle out of memory errors to maintain consistency
     *         array = null;
     *     }
     *     return array;
     * }
     * }</pre>
     *
     * @since 24.1.0
     */
    public static <T> T ensureAllocatedHere(T object) {
        return object;
    }

    /**
     * Ensures that the given object will be virtual (escape analyzed) at all points that are
     * dominated by the current position.
     *
     * @since 0.8 or earlier
     */
    public static void ensureVirtualized(@SuppressWarnings("unused") Object object) {
    }

    /**
     * Ensures that the given object will be virtual at the current position.
     *
     * @since 0.8 or earlier
     */
    public static void ensureVirtualizedHere(@SuppressWarnings("unused") Object object) {
    }

    /**
     * Consume a value, making sure the compiler doesn't optimize away the computation of this
     * value, even if it is otherwise unused. This should only be used for benchmarking purposes.
     *
     * @since 21.2
     */
    @SuppressWarnings("unused")
    public static void blackhole(boolean value) {
    }

    /**
     * Consume a value, making sure the compiler doesn't optimize away the computation of this
     * value, even if it is otherwise unused. This should only be used for benchmarking purposes.
     *
     * @since 21.2
     */
    @SuppressWarnings("unused")
    public static void blackhole(byte value) {
    }

    /**
     * Consume a value, making sure the compiler doesn't optimize away the computation of this
     * value, even if it is otherwise unused. This should only be used for benchmarking purposes.
     *
     * @since 21.2
     */
    @SuppressWarnings("unused")
    public static void blackhole(short value) {
    }

    /**
     * Consume a value, making sure the compiler doesn't optimize away the computation of this
     * value, even if it is otherwise unused. This should only be used for benchmarking purposes.
     *
     * @since 21.2
     */
    @SuppressWarnings("unused")
    public static void blackhole(char value) {
    }

    /**
     * Consume a value, making sure the compiler doesn't optimize away the computation of this
     * value, even if it is otherwise unused. This should only be used for benchmarking purposes.
     *
     * @since 21.2
     */
    @SuppressWarnings("unused")
    public static void blackhole(int value) {
    }

    /**
     * Consume a value, making sure the compiler doesn't optimize away the computation of this
     * value, even if it is otherwise unused. This should only be used for benchmarking purposes.
     *
     * @since 21.2
     */
    @SuppressWarnings("unused")
    public static void blackhole(long value) {
    }

    /**
     * Consume a value, making sure the compiler doesn't optimize away the computation of this
     * value, even if it is otherwise unused. This should only be used for benchmarking purposes.
     *
     * @since 21.2
     */
    @SuppressWarnings("unused")
    public static void blackhole(float value) {
    }

    /**
     * Consume a value, making sure the compiler doesn't optimize away the computation of this
     * value, even if it is otherwise unused. This should only be used for benchmarking purposes.
     *
     * @since 21.2
     */
    @SuppressWarnings("unused")
    public static void blackhole(double value) {
    }

    /**
     * Consume a value, making sure the compiler doesn't optimize away the computation of this
     * value, even if it is otherwise unused. This should only be used for benchmarking purposes.
     *
     * @since 21.2
     */
    @SuppressWarnings("unused")
    public static void blackhole(Object value) {
    }

    /**
     * Casts the given object to the exact class represented by {@code clazz}. The cast succeeds
     * only if {@code object == null || object.getClass() == clazz} and thus fails for any subclass.
     *
     * @param object the object to be cast
     * @param clazz the class to check against, must not be null
     * @return the object after casting
     * @throws ClassCastException if the object is non-null and not exactly of the given class
     * @throws NullPointerException if the class argument is null
     * @since 0.33
     * @see Class#cast(Object)
     */
    @SuppressWarnings("unchecked")
    public static <T> T castExact(Object object, Class<T> clazz) {
        Objects.requireNonNull(clazz);
        if (object == null || object.getClass() == clazz) {
            return (T) object;
        } else {
            throw new ClassCastException();
        }
    }

    /**
     * Checks the given object to the exact class represented by {@code clazz}. The method returns
     * <code>true</code> only if {@code object != null && object.getClass() == clazz} and thus fails
     * for any subclass.
     *
     * @param object the object to be cast
     * @param clazz the class to check against, must not be null
     * @throws NullPointerException if the class argument is null
     *
     * @since 21.1
     */
    public static boolean isExact(Object object, Class<?> clazz) {
        Objects.requireNonNull(clazz);
        if (object == null) {
            return false;
        }
        return object.getClass() == clazz;
    }

    /**
     * Indicates a code path that is not supposed to be reached during compilation or
     * interpretation. Reaching this method is considered a fatal internal error and execution
     * should not continue. Transfers to interpreter and
     * {@link CompilerDirectives#transferToInterpreterAndInvalidate() invalidates} the compiled code
     * and always throws an {@link AssertionError} when invoked.
     * <p>
     * This method returns a runtime exception to be conveniently used in combination with Java
     * throw statements, for example:
     *
     * <pre>
     * if (expectedCondition) {
     *     return 42;
     * } else {
     *     throw shouldNotReachHere();
     * }
     * </pre>
     *
     * @since 20.2
     */
    public static RuntimeException shouldNotReachHere() {
        transferToInterpreterAndInvalidate();
        throw shouldNotReachHere(null, null);
    }

    /**
     * Indicates a code path that is not supposed to be reached during compilation or
     * interpretation. Reaching this method is considered a fatal internal error and execution
     * should not continue. Transfers to interpreter and
     * {@link CompilerDirectives#transferToInterpreterAndInvalidate() invalidates} the compiled code
     * and always throws an {@link AssertionError} when invoked.
     * <p>
     * This method returns a runtime exception to be conveniently used in combination with Java
     * throw statements, for example:
     *
     * <pre>
     * if (expectedCondition) {
     *     return 42;
     * } else {
     *     throw shouldNotReachHere("Additional message");
     * }
     * </pre>
     *
     * @param message an additional message for the exception thrown.
     * @since 20.2
     */
    public static RuntimeException shouldNotReachHere(String message) {
        transferToInterpreterAndInvalidate();
        throw shouldNotReachHere(message, null);
    }

    /**
     * Indicates a code path that is not supposed to be reached during compilation or
     * interpretation. Reaching this method is considered a fatal internal error and execution
     * should not continue. Transfers to interpreter and
     * {@link CompilerDirectives#transferToInterpreterAndInvalidate() invalidates} the compiled code
     * and always throws an {@link AssertionError} when invoked.
     * <p>
     * This method returns a runtime exception to be conveniently used in combination with Java
     * throw statements, for example:
     *
     * <pre>
     * if (expectedCondition) {
     *     return 42;
     * } else {
     *     throw shouldNotReachHere("Additional message");
     * }
     * </pre>
     *
     * @param cause the cause if an exception was responsible for the unexpected case.
     * @since 20.2
     */
    public static RuntimeException shouldNotReachHere(Throwable cause) {
        transferToInterpreterAndInvalidate();
        throw shouldNotReachHere(null, cause);
    }

    /**
     * Indicates a code path that is not supposed to be reached during compilation or
     * interpretation. Reaching this method is considered a fatal internal error and execution
     * should not continue. Transfers to interpreter and
     * {@link CompilerDirectives#transferToInterpreterAndInvalidate() invalidates} the compiled code
     * and always throws an {@link AssertionError} when invoked.
     * <p>
     * This method returns a runtime exception to be conveniently used in combination with Java
     * throw statements, for example:
     *
     * <pre>
     * if (expectedCondition) {
     *     return 42;
     * } else {
     *     throw shouldNotReachHere("Additional message");
     * }
     * </pre>
     *
     * @param message an additional message for the exception thrown.
     * @param cause the cause if an exception was responsible for the unexpected case.
     *
     * @since 20.2
     */
    public static RuntimeException shouldNotReachHere(String message, Throwable cause) {
        transferToInterpreterAndInvalidate();
        throw new ShouldNotReachHere(message, cause);
    }

    @SuppressWarnings("serial")
    static final class ShouldNotReachHere extends AssertionError {

        ShouldNotReachHere(String message, Throwable cause) {
            super(message, cause);
        }

    }

    /**
     * Marks a local variable as the key used for merging loop iterations in methods annotated with
     * {@link LoopExplosionKind#MERGE_EXPLODE}. Using this outside of merge exploded methods will
     * lead to a compilation failure.
     *
     * Call this method once before the loop, preferably immediately before it, and assign the
     * return value back to the variable:
     *
     * <pre>
     * int bci = 0;
     * // ...
     * bci = CompilerDirectives.mergeExplodeKey(bci);
     * while (bci != END_BCI) {
     *     // ...
     * }
     * </pre>
     *
     * Direct adjacency is not required, but the marked value must reach the first loop header
     * unchanged and must not be consumed by an intervening merge-exploded loop. Key discovery
     * happens only at initial entry; calling this method inside the loop is too late. Later
     * iterations track the current value at the discovered location.
     * <p>
     * A nested {@code int} or {@code long} value stored in objects virtualized by
     * {@link EarlyEscapeAnalysis} can also be marked, for example {@code state.inner.key =
     * CompilerDirectives.mergeExplodeKey(state.inner.key);}. This is only supported while every
     * object on that access path remains virtual and never escapes.
     * <p>
     * Only a single variable can currently be marked with this method; marking multiple variables
     * causes a compilation failure. This restriction will be lifted in a future release.
     * <p>
     * At every iteration, the key value must be a compile-time constant {@code int} or {@code long}
     * so the compiler can create a distinct merge point for each key value and correctly handle
     * irreducibly exploded structures. If this is not upheld, a compilation failure occurs.
     * <p>
     * Other variables must have the same value at every iteration where the key matches (e.g.,
     * partial evaluate to the same constant or remain unchanged). If a non-key variable changes
     * while the key stays the same, a compilation failure occurs because the states cannot be
     * merged. A way to explicitly mark a variable as exempt from the same-value requirement is
     * planned.
     *
     * @param i the variable that should be used as the merge key.
     * @return the unchanged value
     * @since 25.5
     * @see #mergeExplodeKey(long)
     */
    public static int mergeExplodeKey(int i) {
        return i;
    }

    /**
     * Marks a {@code long} variable as the key used for merging loop iterations in methods
     * annotated with {@link LoopExplosionKind#MERGE_EXPLODE}. Using this outside of merge exploded
     * methods will lead to a compilation failure.
     * <p>
     * The usage and restrictions are the same as for {@link #mergeExplodeKey(int)}, including the
     * requirement that the key be a compile-time constant at every loop header. For irreducible
     * loops, {@code long} key values must also fit in the signed 32-bit {@code int} range. Values
     * outside of this range will cause a compilation failure.
     *
     * @param i the variable that should be used as the merge key.
     * @return the unchanged value
     * @since 25.5
     * @see #mergeExplodeKey(int)
     */
    public static long mergeExplodeKey(long i) {
        return i;
    }

}
