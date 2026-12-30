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

package com.oracle.svm.test.junit.nativeimage;

import static org.junit.Assert.assertEquals;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.junit.Test;

import com.oracle.svm.shared.NeverInline;

/**
 * Checks that a value read from a {@code final} instance field after it is mutated through a
 * reflective back door is the mutated value, not the value the field held at construction time.
 * With {@code -H:+TrustFinalInstanceFields} the compiler may keep such loads across calls and float
 * them early, so every field written through one of these paths must have been taken out of the
 * trusted set during analysis (reflection and handles mark the field unsafe-accessed; JNI registers
 * a non-initializing write). Each test must produce the same value a plain JVM produces.
 */
public class TrustedFinalFieldTest {

    static final class ReflectivelyWritten {
        final int value;

        ReflectivelyWritten(int value) {
            this.value = value;
        }
    }

    static final class UnsafeWritten {
        final int value;

        UnsafeWritten(int value) {
            this.value = value;
        }
    }

    static final class HandleWritten {
        final int value;

        HandleWritten(int value) {
            this.value = value;
        }
    }

    static final class PlainFinal {
        final int value;

        PlainFinal(int value) {
            this.value = value;
        }
    }

    /**
     * A constructor that publishes {@code this} before writing its final field, and reads the field
     * back through the escaped reference. A plain JVM sees the default value 0 on that read, because
     * the write has not happened yet. Trusting the final must not let the read float above the write.
     */
    static final class EscapingThis {
        final int value;
        int observedBeforeWrite;

        EscapingThis(AtomicReference<EscapingThis> sink, int value) {
            sink.set(this);
            this.observedBeforeWrite = sink.get().value;
            this.value = value;
        }
    }

    public static class TestFeature implements Feature {
        @Override
        public void beforeAnalysis(BeforeAnalysisAccess access) {
            /*
             * Registering these fields for reflective access marks them unsafe-accessed during
             * analysis, which is what takes them out of the trusted-final set. This mirrors the
             * configuration a real image needs for the reflection, Unsafe, method-handle and
             * var-handle writes below to work at run time.
             */
            RuntimeReflection.register(ReflectivelyWritten.class);
            RuntimeReflection.register(ReflectivelyWritten.class.getDeclaredFields());
            RuntimeReflection.register(UnsafeWritten.class);
            RuntimeReflection.register(UnsafeWritten.class.getDeclaredFields());
            RuntimeReflection.register(HandleWritten.class);
            RuntimeReflection.register(HandleWritten.class.getDeclaredFields());
        }
    }

    /** A call the compiler does not inline, so the field load would survive it if it were trusted. */
    private static int readValueAcrossCall(ReflectivelyWritten holder) {
        int before = holder.value;
        consume(before);
        int after = holder.value;
        return before + after;
    }

    /** An opaque non-inlined sink the compiler must treat as a possible memory writer. */
    private static int consume(int value) {
        return value;
    }

    /*
     * The compiler rewires the load of a trusted final only when the holder is a parameter of the
     * compiled method. The readers below therefore take the holder as a parameter and are never
     * inlined: each reads the field, lets a writer that is never inlined change it, and reads it
     * again. If the field were wrongly trusted, the second read could return the first value.
     */

    @NeverInline("Keeps the holder a parameter of a separately compiled method.")
    private static int readAcrossReflectiveWrite(ReflectivelyWritten holder, Field field, int newValue) throws IllegalAccessException {
        int before = holder.value;
        writeReflectively(holder, field, newValue);
        return before * 1000 + holder.value;
    }

    @NeverInline("A writer compiled on its own.")
    private static void writeReflectively(Object holder, Field field, int newValue) throws IllegalAccessException {
        field.setInt(holder, newValue);
    }

    @NeverInline("Keeps the holder a parameter of a separately compiled method.")
    private static int readAcrossUnsafeWrite(UnsafeWritten holder, int newValue) throws ReflectiveOperationException {
        int before = holder.value;
        writeWithUnsafe(holder, newValue);
        return before * 1000 + holder.value;
    }

    @NeverInline("A writer compiled on its own.")
    private static void writeWithUnsafe(Object holder, int newValue) throws ReflectiveOperationException {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        long offset = (long) unsafeClass.getMethod("objectFieldOffset", Field.class).invoke(unsafe, UnsafeWritten.class.getDeclaredField("value"));
        unsafeClass.getMethod("putInt", Object.class, long.class, int.class).invoke(unsafe, holder, offset, newValue);
    }

    @NeverInline("Keeps the holder a parameter of a separately compiled method.")
    private static int readAcrossHandleWrite(HandleWritten holder, MethodHandle setter, int newValue) throws Throwable {
        int before = holder.value;
        writeWithHandle(holder, setter, newValue);
        return before * 1000 + holder.value;
    }

    @NeverInline("A writer compiled on its own.")
    private static void writeWithHandle(HandleWritten holder, MethodHandle setter, int newValue) throws Throwable {
        setter.invoke(holder, newValue);
    }

    @NeverInline("Keeps the holder a parameter of a separately compiled method.")
    private static int readAcrossCall(PlainFinal holder) {
        int before = holder.value;
        consumeOutOfLine(before);
        return before * 1000 + holder.value;
    }

    @NeverInline("A call the compiler must assume can write memory.")
    private static void consumeOutOfLine(int value) {
        lastConsumed = value;
    }

    private static volatile int lastConsumed;

    @Test
    public void reflectiveWriteSeenThroughParameter() throws Exception {
        Field field = ReflectivelyWritten.class.getDeclaredField("value");
        field.setAccessible(true);
        assertEquals(1099, readAcrossReflectiveWrite(new ReflectivelyWritten(1), field, 99));
    }

    @Test
    public void unsafeWriteSeenThroughParameter() throws Exception {
        assertEquals(1099, readAcrossUnsafeWrite(new UnsafeWritten(1), 99));
    }

    @Test
    public void methodHandleWriteSeenThroughParameter() throws Throwable {
        Field field = HandleWritten.class.getDeclaredField("value");
        field.setAccessible(true);
        MethodHandle setter = MethodHandles.lookup().unreflectSetter(field);
        assertEquals(1099, readAcrossHandleWrite(new HandleWritten(1), setter, 99));
    }

    @Test
    public void plainFinalThroughParameter() {
        assertEquals(5005, readAcrossCall(new PlainFinal(5)));
        assertEquals(5, lastConsumed);
    }

    @Test
    public void plainFinalReadAcrossCall() {
        ReflectivelyWritten holder = new ReflectivelyWritten(21);
        /* No write, so both reads see 21: 21 + 21 == 42. */
        assertEquals(42, readValueAcrossCall(holder));
    }

    @Test
    public void reflectiveWriteAfterSetAccessible() throws Exception {
        ReflectivelyWritten holder = new ReflectivelyWritten(1);
        int first = holder.value;
        Field field = ReflectivelyWritten.class.getDeclaredField("value");
        field.setAccessible(true);
        field.setInt(holder, 99);
        int second = holder.value;
        assertEquals(1, first);
        assertEquals(99, second);
    }

    @Test
    public void unsafeWrite() throws Exception {
        UnsafeWritten holder = new UnsafeWritten(1);
        int first = holder.value;
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Field valueField = UnsafeWritten.class.getDeclaredField("value");
        long offset = (long) unsafeClass.getMethod("objectFieldOffset", Field.class).invoke(unsafe, valueField);
        unsafeClass.getMethod("putInt", Object.class, long.class, int.class).invoke(unsafe, holder, offset, 99);
        int second = holder.value;
        assertEquals(1, first);
        assertEquals(99, second);
    }

    @Test
    public void varHandleOnFinalFieldCannotSet() throws Exception {
        HandleWritten holder = new HandleWritten(1);
        VarHandle handle = MethodHandles.privateLookupIn(HandleWritten.class, MethodHandles.lookup())
                        .findVarHandle(HandleWritten.class, "value", int.class);
        /* A VarHandle to a final field is read-only; set throws, so it is not a write path. */
        try {
            handle.set(holder, 99);
            throw new AssertionError("expected UnsupportedOperationException setting a final field through a VarHandle");
        } catch (UnsupportedOperationException expected) {
            // expected
        }
        assertEquals(1, holder.value);
    }

    @Test
    public void methodHandleWrite() throws Throwable {
        HandleWritten holder = new HandleWritten(1);
        int first = holder.value;
        Field field = HandleWritten.class.getDeclaredField("value");
        field.setAccessible(true);
        MethodHandle setter = MethodHandles.lookup().unreflectSetter(field);
        setter.invoke(holder, 99);
        int second = holder.value;
        assertEquals(1, first);
        assertEquals(99, second);
    }

    @Test
    public void escapingThisReadsDefaultBeforeWrite() {
        AtomicReference<EscapingThis> sink = new AtomicReference<>();
        EscapingThis instance = new EscapingThis(sink, 7);
        /* The field was read through the escaped reference before being written, so 0, not 7. */
        assertEquals(0, instance.observedBeforeWrite);
        /* After construction the field holds its final value. */
        assertEquals(7, instance.value);
    }

    @Test
    public void plainFinalIsStillConstantAfterCall() {
        PlainFinal holder = new PlainFinal(5);
        int before = holder.value;
        consume(before);
        int after = holder.value;
        assertEquals(before, after);
        assertEquals(5, after);
    }
}
