/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.api.dsl;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.regex.Pattern;

import com.oracle.truffle.api.nodes.Node;

/**
 * Uses a parameter's type as the base of the generated {@link Specialization specialization data
 * class}. The DSL invokes an accessible constructor with the specified expressions and adds
 * ordinary cached fields and specialization bookkeeping to the same object.
 * <p>
 * The type must extend {@link Node} and be {@linkplain Node#isAdoptable() adoptable}. It must
 * not be final or sealed or require implementation of abstract methods. If it is a member
 * class, it must be static. Declared and inherited field names must not end with an underscore
 * ({@code _}), which is reserved for generated fields.
 * <p>
 * At most one cache entry is permitted per specialization. It must follow the frame, if present,
 * and the inputs, and precede any {@link Cached},
 * {@code @CachedLibrary}, or {@link Bind} parameters. Initializers for those parameters may
 * reference the entry. The entry parameter cannot use {@link Cached.Shared @Shared}; ordinary
 * cached parameters may still use it.
 * <p>
 * An explicit specialization guard must reference the entry. The DSL adopts the candidate before
 * evaluating that guard so it can access its AST ancestry. After looking up existing entries,
 * the DSL may check the limit before constructing a candidate. Limit getters should be
 * idempotent. If the limit depends on the entry or a cached or bound parameter, the constructor
 * may run even when the cache is full. The DSL links the candidate only after the guards and
 * limit check succeed.
 * A specialization with a cache entry cannot reach {@link Fallback}; declare a more generic
 * specialization before the fallback.
 * <p>
 * Multi-instance specializations with assumptions require an accessible copy constructor taking
 * the entry type. The constructor must preserve the entry's payload and must not declare checked
 * exceptions. Entry identity is not stable; do not keep references as handles to specialization
 * instances.
 * <p>
 * For example, a property read can keep its shape, key, and getter private in a custom
 * specialization data class. The constructor resolves the getter once per entry. The specialization
 * calls the entry's guard and read methods without accessing those fields directly. The copy
 * constructor reuses the getter if assumption invalidation causes the DSL to reconstruct an
 * entry. A replacing specialization handles reads beyond the cache limit. For brevity, the
 * example delegates to a cached {@code DynamicObject.GetNode}; ideally, the replacement uses an
 * indirect lookup without rebuilding the same inline cache.
 *
 * <pre>{@code
 * @GenerateInline(false)
 * abstract class ReadPropertyNode extends Node {
 *     abstract Object execute(DynamicObject receiver, Object key, Object defaultValue);
 *
 *     @Specialization(guards = "entry.accepts(receiver, key)", assumptions = "entry.shapeAssumption()", limit = "3")
 *     static Object readCached(DynamicObject receiver, Object key, Object defaultValue,
 *                     @CacheEntry({"receiver.getShape()", "key"}) ReadEntry entry) {
 *         return entry.read(receiver, defaultValue);
 *     }
 *
 *     @Specialization(replaces = "readCached")
 *     static Object readGeneric(DynamicObject receiver, Object key, Object defaultValue,
 *                     @Cached DynamicObject.GetNode getNode) {
 *         return getNode.execute(receiver, key, defaultValue);
 *     }
 *
 *     abstract static class ReadEntry extends Node {
 *         private final Shape shape;
 *         private final Object key;
 *         private final PropertyGetter getter;
 *
 *         protected ReadEntry(Shape shape, Object key) {
 *             this.shape = shape;
 *             this.key = key;
 *             this.getter = shape.makePropertyGetter(key);
 *         }
 *
 *         protected ReadEntry(ReadEntry original) {
 *             this.shape = original.shape;
 *             this.key = original.key;
 *             this.getter = original.getter;
 *         }
 *
 *         final Assumption shapeAssumption() {
 *             return shape.getValidAssumption();
 *         }
 *
 *         @NonIdempotent
 *         final boolean accepts(DynamicObject receiver, Object requestedKey) {
 *             return receiver.getShape() == shape && requestedKey == key;
 *         }
 *
 *         final Object read(DynamicObject receiver, Object defaultValue) {
 *             return getter == null ? defaultValue : getter.get(receiver);
 *         }
 *     }
 * }
 * }</pre>
 *
 * @since 25.7
 */
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.PARAMETER)
public @interface CacheEntry {

    /**
     * Expressions passed to the entry's constructor, in declaration order. They use the same
     * syntax as {@link Cached} initializers and may reference inputs and available special symbols
     * such as {@code $frame} or {@code $bytecodeIndex}, but not the entry itself or parameters
     * annotated with {@link Cached}, {@code @CachedLibrary}, or {@link Bind}. Supply one
     * array-typed expression for a varargs parameter.
     *
     * @return the constructor argument expressions
     * @since 25.7
     */
    String[] value() default {};

    /**
     * A boolean expression to widen an installed entry. During interpreter slow-path lookup,
     * the DSL checks each eligible entry's guard first. If that guard fails, it evaluates this
     * expression before trying the next entry or checking the cache limit. The fast path never
     * invokes this expression.
     * <p>
     * The specialization must have one explicit guard that binds the entry. The expression
     * must also bind the entry. It may use inputs and special symbols as in {@link #value()},
     * but not {@link Cached}, {@code @CachedLibrary}, or {@link Bind} parameters.
     * <p>
     * {@code true} reuses the entry, which must accept both new and previous inputs and keep other
     * cached values valid. The DSL does not reevaluate {@link Bind} expressions used by the guard
     * after widening. Their values must remain valid for the specialization body.
     * {@code false} must leave the entry unchanged. Do not modify DSL-owned cache links or
     * bookkeeping.
     * <p>
     * For example, widening from string identity to equality lets the entry reuse a compiled
     * {@link Pattern}.
     *
     * <pre>{@code
     * @GenerateInline(false)
     * abstract class CompileRegexNode extends Node {
     *     abstract Pattern execute(String regex);
     *
     *     @Specialization(guards = "entry.accepts(regex)", limit = "2")
     *     static Pattern compileCached(String regex,
     *                     @CacheEntry(value = "regex", widen = "entry.tryWiden(regex)") RegexEntry entry) {
     *         return entry.pattern;
     *     }
     *
     *     abstract static class RegexEntry extends Node {
     *         private final String regex;
     *         private final Pattern pattern;
     *         @CompilationFinal private volatile boolean matchByContents;
     *
     *         protected RegexEntry(String regex) {
     *             this.regex = regex;
     *             this.pattern = Pattern.compile(regex);
     *         }
     *
     *         @NonIdempotent
     *         final boolean accepts(String other) {
     *             return regex == other || (matchByContents && regex.equals(other));
     *         }
     *
     *         final boolean tryWiden(String other) {
     *             if (!regex.equals(other)) {
     *                 return false;
     *             }
     *             matchByContents = true;
     *             return true;
     *         }
     *     }
     * }
     * }</pre>
     *
     * @return the expression for widening an existing entry
     * @since 25.7
     */
    String widen() default "";
}
