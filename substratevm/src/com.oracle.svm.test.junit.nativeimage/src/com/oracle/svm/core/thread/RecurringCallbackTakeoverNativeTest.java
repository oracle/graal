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
package com.oracle.svm.core.thread;

import java.util.concurrent.TimeUnit;

import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.IsolateThread;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.thread.RecurringCallbackSupport.RecurringCallbackTimer;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalObject;
import com.oracle.svm.shared.util.SubstrateUtil;

/**
 * Tests that a recurring callback timer that loses the thread's callback slot while its callback
 * runs leaves {@link SafepointCheckCounter} to the timer that holds the slot afterwards. Otherwise
 * that timer's statistics count more checks than it requested, and its assertion fails. It also
 * tests that a background timer gets its counter back when a suspension of every callback ends
 * while regular callbacks stay suspended. Recurring callbacks are on in a sampling
 * {@code --pgo-instrument} image, whose stack sampler also installs the background callback that
 * {@link #backgroundTimerStartsOverWhenTheTimerBeforeItGoes} needs.
 * <p>
 * The tests reach package-private and private code through {@link Alias} declarations, because
 * the test classes are in another runtime package than the classes they test. The alias of the
 * background timer's thread-local stays final: Native Image accesses a thread-local only through
 * a compile-time constant.
 */
public class RecurringCallbackTakeoverNativeTest {
    /** The interval of the test timers: so long that only {@link #makeDue} lets them run. */
    private static final long HOUR_NANOS = TimeUnit.HOURS.toNanos(1);

    @Before
    public void requireRecurringCallbacks() {
        Assume.assumeTrue(ImageInfo.inImageCode());
        Assume.assumeTrue("recurring callbacks are on in a sampling --pgo-instrument image", RecurringCallbackSupport.isEnabled());
    }

    /** Runs {@code timer} as a safepoint check whose counter ran out would. */
    private static void evaluate(RecurringCallbackTimer timer) {
        SubstrateUtil.cast(timer, Timer.class).evaluate();
    }

    /**
     * Lets {@code timer} run at its next evaluation. A high check rate makes the counter that it
     * computes for its next run, an hour later, as large as the counter can be.
     */
    private static void makeDue(RecurringCallbackTimer timer) {
        Timer fields = SubstrateUtil.cast(timer, Timer.class);
        fields.lastCallbackExecutionNanos = 0;
        fields.ewmaChecksPerNano = 1.0;
    }

    private static int requestedChecks(RecurringCallbackTimer timer) {
        return SubstrateUtil.cast(timer, Timer.class).requestedChecks;
    }

    /** A timer installed while another timer's callback runs keeps its own counter. */
    @Test
    public void timerThatTakesOverKeepsItsCounter() {
        IsolateThread thread = CurrentIsolate.getCurrentThread();
        RecurringCallbackTimer replacement = RecurringCallbackSupport.createCallbackTimer(HOUR_NANOS, _ -> {
        });
        /* A lambda cannot capture a word value such as thread; the callback runs on this thread. */
        RecurringCallbackTimer running = RecurringCallbackSupport.createCallbackTimer(HOUR_NANOS, _ -> {
            RecurringCallbackSupport.uninstallCallback();
            RecurringCallbackSupport.installCallback(CurrentIsolate.getCurrentThread(), replacement);
        });
        makeDue(running);
        RecurringCallbackSupport.installCallback(thread, running);
        try {
            evaluate(running);
            Assert.assertTrue(SafepointCheckCounter.TestingBackdoor.getValue() <= requestedChecks(replacement));
        } finally {
            RecurringCallbackSupport.uninstallCallback(thread);
        }
    }

    /**
     * A timer that uninstalls itself while its callback runs gives the slot back to the background
     * timer, which starts over: its statistics count from now, and the counter is its own.
     */
    @Test
    public void backgroundTimerStartsOverWhenTheTimerBeforeItGoes() {
        RecurringCallbackTimer background = Support.backgroundTimerTL.get();
        Assume.assumeTrue("the stack sampler installs a background callback on each thread", background != null);
        IsolateThread thread = CurrentIsolate.getCurrentThread();
        RecurringCallbackTimer running = RecurringCallbackSupport.createCallbackTimer(HOUR_NANOS, _ -> RecurringCallbackSupport.uninstallCallback());
        makeDue(running);
        RecurringCallbackSupport.installCallback(thread, running);
        long before = System.nanoTime();
        try {
            evaluate(running);
            Assert.assertSame(background, Support.backgroundTimerTL.get());
            Assert.assertTrue(SafepointCheckCounter.TestingBackdoor.getValue() <= requestedChecks(background));
            Assert.assertTrue(SubstrateUtil.cast(background, Timer.class).lastCaptureNanos >= before);
        } finally {
            RecurringCallbackSupport.uninstallCallback(thread);
        }
    }

    /**
     * A regular timer that drove the counter for a while and is uninstalled outside its callback
     * gives the slot back to the background timer. That timer's request is stale, so it starts
     * over: its statistics count from now, and the counter is its own, not the other timer's.
     */
    @Test
    public void backgroundTimerStartsOverWhenALongLivedTimerIsUninstalled() {
        RecurringCallbackTimer background = Support.backgroundTimerTL.get();
        Assume.assumeTrue("the stack sampler installs a background callback on each thread", background != null);
        IsolateThread thread = CurrentIsolate.getCurrentThread();
        RecurringCallbackTimer longLived = RecurringCallbackSupport.createCallbackTimer(HOUR_NANOS, _ -> {
        });
        makeDue(longLived);
        RecurringCallbackSupport.installCallback(thread, longLived);
        long before = System.nanoTime();
        try {
            /* The timer runs, and its counter is now as large as a counter can be. */
            evaluate(longLived);
            Assert.assertTrue(SafepointCheckCounter.TestingBackdoor.getValue() > requestedChecks(background));
        } finally {
            RecurringCallbackSupport.uninstallCallback(thread);
        }
        Assert.assertSame(background, Support.backgroundTimerTL.get());
        Assert.assertTrue(SafepointCheckCounter.TestingBackdoor.getValue() <= requestedChecks(background));
        Assert.assertTrue(SubstrateUtil.cast(background, Timer.class).lastCaptureNanos >= before);
    }

    /**
     * A background timer whose counter was parked at its maximum while every callback was
     * suspended, as in the part of a class initialization in which the yellow zone is available,
     * gets a counter of its own again when that suspension ends, although regular callbacks stay
     * suspended, as they do in the class initializer itself. Otherwise the stack sampler takes no
     * samples on the thread until the next safepoint.
     */
    @Test
    public void backgroundTimerGetsItsCounterBackWhileRegularCallbacksStaySuspended() {
        RecurringCallbackTimer background = Support.backgroundTimerTL.get();
        Assume.assumeTrue("the stack sampler installs a background callback on each thread", background != null);
        Assume.assumeTrue("the background timer holds the callback slot", Support.timerTL.get() == background);
        Timer fields = SubstrateUtil.cast(background, Timer.class);
        long lastExecution = fields.lastCallbackExecutionNanos;
        RecurringCallbackSupport.suspendCallbackTimer("test: every callback");
        RecurringCallbackSupport.suspendRegularCallbackTimer("test: regular callbacks");
        try {
            /* Overdue while suspended: the check parks the counter at its maximum. */
            fields.lastCallbackExecutionNanos = 0;
            evaluate(background);
            Assert.assertEquals(SafepointCheckCounter.MAX_VALUE, SafepointCheckCounter.TestingBackdoor.getValue());
            RecurringCallbackSupport.resumeCallbackTimerAtNextSafepointCheck();
            int counter = SafepointCheckCounter.TestingBackdoor.getValue();
            Assert.assertTrue("counter " + counter, counter < SafepointCheckCounter.MAX_VALUE);
        } finally {
            fields.lastCallbackExecutionNanos = lastExecution;
            RecurringCallbackSupport.resumeRegularCallbackTimer();
        }
    }

    @TargetClass(RecurringCallbackSupport.class)
    static final class Support {
        @Alias @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.None, isFinal = true) //
        static FastThreadLocalObject<RecurringCallbackTimer> backgroundTimerTL;
        @Alias @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.None, isFinal = true) //
        static FastThreadLocalObject<RecurringCallbackTimer> timerTL;
    }

    @TargetClass(RecurringCallbackTimer.class)
    static final class Timer {
        @Alias //
        int requestedChecks;
        @Alias //
        double ewmaChecksPerNano;
        @Alias //
        long lastCaptureNanos;
        @Alias //
        long lastCallbackExecutionNanos;

        @Alias
        native void evaluate();
    }
}
