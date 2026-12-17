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
package com.oracle.svm.core.pgo;

import java.util.concurrent.atomic.AtomicBoolean;

import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Isolate;
import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.function.CEntryPointLiteral;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.c.type.WordPointer;
import org.graalvm.word.WordBase;
import org.graalvm.word.impl.Word;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.thread.PlatformThreads;
import com.oracle.svm.core.thread.ThreadListenerSupport;
import com.oracle.svm.core.thread.VMThreads;
import com.oracle.svm.guest.staging.c.function.CEntryPointActions;
import com.oracle.svm.guest.staging.c.function.CEntryPointErrors;
import com.oracle.svm.guest.staging.c.function.CEntryPointOptions;
import com.oracle.svm.guest.staging.core.thread.OSThreadHandle;
import com.oracle.svm.guest.staging.core.thread.ThreadListener;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.SubstrateUtil;

/**
 * Tests of the profile snapshot of a {@code --pgo-instrument} image: it is one consistent cut
 * through the recorders while another thread counts, and it holds the counts of a thread that
 * detached without ever having a {@link Thread} object.
 * <p>
 * The tests count under counter and site indexes far above any the image gives out, and under
 * the branch site that the profile leaves out, so that the image's own instrumented code does not
 * count with them. They reach package-private and private code through {@link Alias} declarations,
 * because the test classes are in another runtime package than the classes they test.
 */
public class ProfileSnapshotNativeTest {
    /** Counter and site index of the consistent-cut test. */
    private static final int CUT_TEST_INDEX = 1_950_000_000;
    /** Counter and site index of the test of the thread without a {@link Thread} object. */
    private static final int DETACH_TEST_INDEX = 1_960_000_000;
    /** Type id the tests count receivers of. */
    private static final int TEST_TYPE_ID = 1;
    /** Snapshots the consistent-cut test takes while its thread counts. */
    private static final int CUT_SNAPSHOTS = 200;
    /** Events of each recorder that the thread without a {@link Thread} object counts. */
    private static final int DETACH_TEST_EVENTS = 10_000;

    private static final CEntryPointLiteral<CFunctionPointer> COUNT_WITHOUT_THREAD_OBJECT = CEntryPointLiteral.create(ProfileSnapshotNativeTest.class, "countWithoutThreadObject",
                    Isolate.class);
    private static final CEntryPointLiteral<CFunctionPointer> ATTACH_AND_COUNT_ONCE = CEntryPointLiteral.create(ProfileSnapshotNativeTest.class, "attachAndCountOnce", Isolate.class);
    /** Counter and site index of the test of the tables allocated at the first event. */
    private static final int FIRST_EVENT_TEST_INDEX = 1_970_000_000;
    /** What {@link #attachAndCountOnce} saw: 0 = it had no tables after it attached and both after its first event. */
    private static final int TABLES_AT_FIRST_EVENT = 0;
    private static final int TABLE_AFTER_ATTACH = 1;
    private static final int NO_TABLE_AFTER_EVENT = 2;
    private static volatile int firstEventResult = -1;
    private static final CEntryPointLiteral<CFunctionPointer> COUNT_AND_STAY_ATTACHED = CEntryPointLiteral.create(ProfileSnapshotNativeTest.class, "countAndStayAttached", Isolate.class);
    /** Counter and site index of the test of the thread that is still attached at tear-down. */
    private static final int TEARDOWN_TEST_INDEX = 1_980_000_000;
    /** How long the test waits for the thread that stays attached, in milliseconds. */
    private static final long STAY_ATTACHED_WAIT_MILLIS = 60_000;
    /** Time the thread that stays attached is given to enter its blocking native call, in milliseconds. */
    private static final long STAY_ATTACHED_NATIVE_MILLIS = 1_000;
    /** Set by the thread that stays attached once it counted its events, just before its blocking native call. */
    private static volatile boolean stayingAttached;

    @Before
    public void requireInstrumentedImage() {
        Assume.assumeTrue(ImageInfo.inImageCode());
        Assume.assumeTrue("only a --pgo-instrument image records", BranchProfileRecorder.isEnabled() && CallCountProfileRecorder.isEnabled() && TypeProfileRecorder.isEnabled());
    }

    /**
     * A thread counts a call, then a branch, then a receiver type, over and over, while the test
     * takes snapshots. In each snapshot the three counts may differ by at most the one iteration
     * that the safepoint interrupted, which holds only if all recorders are read at one safepoint.
     */
    @Test
    public void snapshotIsOneCutWhileAThreadCounts() throws InterruptedException {
        int branch = Branches.REACHABILITY_PLACEHOLDER.getCounterIndex();
        long[] before = snapshot(branch, CUT_TEST_INDEX, true);
        AtomicBoolean stop = new AtomicBoolean();
        Thread counting = new Thread(() -> {
            while (!stop.get()) {
                countOneOfEach(CUT_TEST_INDEX, branch, true);
            }
        });
        counting.start();
        long[] last = before;
        try {
            for (int i = 0; i < CUT_SNAPSHOTS; i++) {
                last = snapshot(branch, CUT_TEST_INDEX, true);
                long calls = last[0] - before[0];
                long branches = last[1] - before[1];
                long types = last[2] - before[2];
                String counts = "snapshot " + i + ": calls " + calls + ", branches " + branches + ", receiver types " + types;
                Assert.assertTrue(counts, calls - branches >= 0 && calls - branches <= 1);
                Assert.assertTrue(counts, branches - types >= 0 && branches - types <= 1);
            }
        } finally {
            stop.set(true);
            counting.join();
        }
        Assert.assertTrue("the thread counted nothing while the snapshots were taken", last[0] > before[0]);
    }

    /**
     * A thread that attaches without a {@link Thread} object, as a JNI {@code AttachCurrentThread}
     * that fails does, counts and detaches. It gets no {@code afterThreadExit}, and its counts must
     * still be in the next snapshot: the recorders fold its tables into the shared ones, and free
     * them, when it detaches.
     */
    @Test
    public void threadWithoutThreadObjectKeepsItsCounts() {
        int branch = Branches.REACHABILITY_PLACEHOLDER.getCounterIndex();
        long[] before = snapshot(branch, DETACH_TEST_INDEX, false);
        Assume.assumeTrue("the test joins the thread with pthread_join", Platform.includedIn(Platform.LINUX.class) || Platform.includedIn(Platform.DARWIN.class));
        OSThreadHandle thread = PlatformThreads.singleton().startThreadUnmanaged(COUNT_WITHOUT_THREAD_OBJECT.getFunctionPointer(), CurrentIsolate.getIsolate(), 0, false);
        Assert.assertTrue("could not start the thread", thread.isNonNull());
        WordPointer exitStatus = StackValue.get(WordPointer.class);
        if (Platform.includedIn(Platform.LINUX.class) || Platform.includedIn(Platform.DARWIN.class)) {
            /* In native state, so that safepoints, which the thread's attach and detach may wait for, go on while this thread waits. */
            Assert.assertEquals(0, pthreadJoin(thread, exitStatus));
        }
        Assert.assertEquals("attach result plus one", CEntryPointErrors.NO_ERROR + 1, exitStatus.read().rawValue());
        long[] after = snapshot(branch, DETACH_TEST_INDEX, false);
        Assert.assertEquals("call counts", DETACH_TEST_EVENTS, after[0] - before[0]);
        Assert.assertEquals("branch counts", DETACH_TEST_EVENTS, after[1] - before[1]);
        Assert.assertEquals("receiver types", DETACH_TEST_EVENTS, after[2] - before[2]);
    }

    /**
     * A thread gets its call-count and type tables at its first event, not when it attaches, so
     * that a thread that records nothing costs no table and its attach allocates nothing. The
     * thread attaches without a {@link Thread} object, so that no instrumented code runs before
     * the test reads its tables, counts one event of each and detaches.
     */
    @Test
    public void threadGetsItsTablesAtItsFirstEvent() {
        long before = CallCountProfileRecorder.getCount(FIRST_EVENT_TEST_INDEX);
        Assume.assumeTrue("the test joins the thread with pthread_join", Platform.includedIn(Platform.LINUX.class) || Platform.includedIn(Platform.DARWIN.class));
        OSThreadHandle thread = PlatformThreads.singleton().startThreadUnmanaged(ATTACH_AND_COUNT_ONCE.getFunctionPointer(), CurrentIsolate.getIsolate(), 0, false);
        Assert.assertTrue("could not start the thread", thread.isNonNull());
        WordPointer exitStatus = StackValue.get(WordPointer.class);
        if (Platform.includedIn(Platform.LINUX.class) || Platform.includedIn(Platform.DARWIN.class)) {
            Assert.assertEquals(0, pthreadJoin(thread, exitStatus));
        }
        Assert.assertEquals("attach result plus one", CEntryPointErrors.NO_ERROR + 1, exitStatus.read().rawValue());
        Assert.assertNotEquals("the thread had a table right after it attached", TABLE_AFTER_ATTACH, firstEventResult);
        Assert.assertNotEquals("the thread had no table after its first event", NO_TABLE_AFTER_EVENT, firstEventResult);
        Assert.assertEquals(TABLES_AT_FIRST_EVENT, firstEventResult);
        Snapshots.take(new long[Branches.registeredSlots()], true, true);
        Assert.assertEquals("the event of the thread", before + 1, CallCountProfileRecorder.getCount(FIRST_EVENT_TEST_INDEX));
    }

    /**
     * A thread that attached from native code, without a {@link Thread} object, counts and then
     * blocks in native code, still attached, as a JNI thread does when the embedder tears the isolate
     * down with {@code detachAllThreadsAndTearDownIsolate}. The bulk detach of such threads must fold
     * the thread's tables into the shared ones and free them like {@code detachCurrentThread} does,
     * because the profile is dumped by a tear-down hook that runs after it, when the thread is no
     * longer in the thread list that a snapshot reads. The test calls the bulk detach itself. The
     * thread never runs again, as the contract of the bulk detach says, and ends with the process.
     */
    @Test
    public void threadStillAttachedAtTearDownKeepsItsCounts() throws InterruptedException {
        Assume.assumeTrue("the thread blocks in sleep", Platform.includedIn(Platform.LINUX.class) || Platform.includedIn(Platform.DARWIN.class));
        int branch = Branches.REACHABILITY_PLACEHOLDER.getCounterIndex();
        long[] before = snapshot(branch, TEARDOWN_TEST_INDEX, false);
        OSThreadHandle thread = PlatformThreads.singleton().startThreadUnmanaged(COUNT_AND_STAY_ATTACHED.getFunctionPointer(), CurrentIsolate.getIsolate(), 0, false);
        Assert.assertTrue("could not start the thread", thread.isNonNull());
        long deadline = System.nanoTime() + STAY_ATTACHED_WAIT_MILLIS * 1_000_000L;
        while (!stayingAttached && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        Assert.assertTrue("the thread did not count and block", stayingAttached);
        /* It sets the flag in Java code; it must be blocked in native code, where it cannot reach a safepoint check, before it is detached. */
        Thread.sleep(STAY_ATTACHED_NATIVE_MILLIS);
        VMThreads.detachAllExternallyStartedThreadsWithoutCleanupForTearDown();
        long[] after = snapshot(branch, TEARDOWN_TEST_INDEX, false);
        Assert.assertEquals("call counts", DETACH_TEST_EVENTS, after[0] - before[0]);
        Assert.assertEquals("branch counts", DETACH_TEST_EVENTS, after[1] - before[1]);
        Assert.assertEquals("receiver types", DETACH_TEST_EVENTS, after[2] - before[2]);
    }

    /**
     * The routine of the thread of {@link #threadStillAttachedAtTearDownKeepsItsCounts}: attaches
     * without a {@link Thread} object, counts, and blocks in native code without detaching.
     */
    @Uninterruptible(reason = "Thread state not set up yet.", calleeMustBe = false)
    @CEntryPoint(include = CEntryPoint.NotIncludedAutomatically.class, publishAs = CEntryPoint.Publish.NotPublished)
    @CEntryPointOptions(prologue = CEntryPointOptions.NoPrologue.class, epilogue = CEntryPointOptions.NoEpilogue.class)
    private static WordBase countAndStayAttached(Isolate isolate) {
        int code = CEntryPointActions.enterAttachThread(isolate, false);
        if (code != CEntryPointErrors.NO_ERROR) {
            return Word.signed(code + 1L);
        }
        countTearDownTestEvents();
        stayAttached();
        return Word.signed(CEntryPointErrors.NO_ERROR + 1L);
    }

    private static void countTearDownTestEvents() {
        int branch = Branches.REACHABILITY_PLACEHOLDER.getCounterIndex();
        for (int i = 0; i < DETACH_TEST_EVENTS; i++) {
            countOneOfEach(TEARDOWN_TEST_INDEX, branch, false);
        }
    }

    /** Blocks for a day in native code; the isolate is gone, as far as this thread is concerned, long before it ends. */
    @NeverInline("Keeps the control flow of the entry point simple.")
    private static void stayAttached() {
        stayingAttached = true;
        sleep(24 * 60 * 60);
    }

    @CFunction(value = "sleep")
    private static native int sleep(int seconds);

    /**
     * The listener that allocates the branch counters of a thread runs before every other
     * listener, so that no listener's {@code afterThreadAttach} can run instrumented code before the
     * thread has its counter block: instrumented code increments the block without a null check.
     */
    @Test
    public void counterBlockListenerRunsBeforeTheOtherListeners() {
        ThreadListener[] listeners = SubstrateUtil.cast(ThreadListenerSupport.get(), Listeners.class).listeners;
        Assert.assertTrue("no listener is registered", listeners.length > 0);
        Assert.assertTrue("the first listener is " + listeners[0].getClass().getName(), listeners[0] instanceof BranchProfileThreadCounters);
    }

    /**
     * The routine of the thread of {@link #threadGetsItsTablesAtItsFirstEvent}: attaches to
     * {@code isolate} without a {@link Thread} object, reads its tables, counts one call and one
     * receiver type, reads them again and detaches. Stores what it saw in {@link #firstEventResult}
     * and returns the attach result plus one.
     */
    @Uninterruptible(reason = "Thread state not set up yet.", calleeMustBe = false)
    @CEntryPoint(include = CEntryPoint.NotIncludedAutomatically.class, publishAs = CEntryPoint.Publish.NotPublished)
    @CEntryPointOptions(prologue = CEntryPointOptions.NoPrologue.class, epilogue = CEntryPointOptions.NoEpilogue.class)
    private static WordBase attachAndCountOnce(Isolate isolate) {
        int code = CEntryPointActions.enterAttachThread(isolate, false);
        if (code != CEntryPointErrors.NO_ERROR) {
            return Word.signed(code + 1L);
        }
        observeFirstEvent();
        CEntryPointActions.leaveDetachThread();
        return Word.signed(CEntryPointErrors.NO_ERROR + 1L);
    }

    /**
     * Reads the thread's tables, counts one event of each and reads them again. Uninterruptible
     * code has no counters, so the first read comes before any instrumented code of the thread.
     */
    @Uninterruptible(reason = "Reads the tables before any instrumented code runs.", calleeMustBe = false)
    @NeverInline("Keeps the control flow of the entry point simple.")
    private static void observeFirstEvent() {
        boolean tableAfterAttach = CallCountProfileRecorder.currentTableForTesting().isNonNull() || TypeProfileRecorder.currentTableForTesting().isNonNull();
        countOnce();
        boolean tablesAfterEvent = CallCountProfileRecorder.currentTableForTesting().isNonNull() && TypeProfileRecorder.currentTableForTesting().isNonNull();
        firstEventResult = tableAfterAttach ? TABLE_AFTER_ATTACH : tablesAfterEvent ? TABLES_AT_FIRST_EVENT : NO_TABLE_AFTER_EVENT;
    }

    private static void countOnce() {
        if (CallCountProfileRecorder.isEnabled()) {
            CallCountProfileRecorder.increment(FIRST_EVENT_TEST_INDEX);
        }
        if (TypeProfileRecorder.isEnabled()) {
            TypeProfileRecorder.recordKnownType(FIRST_EVENT_TEST_INDEX, TEST_TYPE_ID);
        }
    }

    @CFunction(value = "pthread_join")
    private static native int pthreadJoin(WordBase thread, WordPointer threadReturn);

    /**
     * The routine of the thread without a {@link Thread} object: attaches to {@code isolate}
     * without creating one, counts and detaches. Returns the attach result plus one.
     */
    @Uninterruptible(reason = "Thread state not set up yet.", calleeMustBe = false)
    @CEntryPoint(include = CEntryPoint.NotIncludedAutomatically.class, publishAs = CEntryPoint.Publish.NotPublished)
    @CEntryPointOptions(prologue = CEntryPointOptions.NoPrologue.class, epilogue = CEntryPointOptions.NoEpilogue.class)
    private static WordBase countWithoutThreadObject(Isolate isolate) {
        int code = CEntryPointActions.enterAttachThread(isolate, false);
        if (code != CEntryPointErrors.NO_ERROR) {
            return Word.signed(code + 1L);
        }
        countDetachTestEvents();
        CEntryPointActions.leaveDetachThread();
        return Word.signed(CEntryPointErrors.NO_ERROR + 1L);
    }

    private static void countDetachTestEvents() {
        int branch = Branches.REACHABILITY_PLACEHOLDER.getCounterIndex();
        for (int i = 0; i < DETACH_TEST_EVENTS; i++) {
            countOneOfEach(DETACH_TEST_INDEX, branch, false);
        }
    }

    /**
     * Counts a call of counter {@code index}, then a branch of {@code branch}, then a receiver type
     * at site {@code index}. The checks of whether each recorder is enabled keep the counting code
     * out of an image without {@code --pgo-instrument}, which has no slow paths for it.
     */
    private static void countOneOfEach(int index, int branch, boolean trueSuccessor) {
        if (CallCountProfileRecorder.isEnabled()) {
            CallCountProfileRecorder.increment(index);
        }
        if (BranchProfileRecorder.isEnabled()) {
            BranchProfileRecorder.increment(branch, trueSuccessor);
        }
        if (TypeProfileRecorder.isEnabled()) {
            TypeProfileRecorder.recordKnownType(index, TEST_TYPE_ID);
        }
    }

    /**
     * Takes the snapshots of the branch, call-count and type recorders at one safepoint, as the
     * dump does, and returns the count of counter {@code index}, the true or false count of
     * {@code branch} and the count of type {@link #TEST_TYPE_ID} at site {@code index}.
     */
    private static long[] snapshot(int branch, int index, boolean trueSuccessor) {
        long[] branchCounts = new long[Branches.registeredSlots()];
        Snapshots.take(branchCounts, true, true);
        long typeKey = ((long) (index + 1) << 32) | TEST_TYPE_ID;
        long types = 0;
        for (int bucket = 0; bucket < Types.snapshotBuckets(); bucket++) {
            if (Types.snapshotKey(bucket) == typeKey) {
                types += Types.snapshotCount(bucket);
            }
        }
        long branchCount = branchCounts[branch * Branches.COUNTERS_PER_BRANCH + (trueSuccessor ? Branches.TRUE_OFFSET : Branches.FALSE_OFFSET)];
        return new long[]{CallCountProfileRecorder.getCount(index), branchCount, types};
    }

    @TargetClass(ThreadListenerSupport.class)
    static final class Listeners {
        // Checkstyle: stop
        @Alias //
        ThreadListener[] listeners;
        // Checkstyle: resume
    }

    @TargetClass(className = "com.oracle.svm.core.pgo.ProfileSnapshotOperation")
    static final class Snapshots {
        @Alias
        static native void take(long[] branchCounts, boolean callCounts, boolean types);
    }

    @TargetClass(BranchProfileRecorder.class)
    static final class Branches {
        // Checkstyle: stop
        @Alias //
        static int COUNTERS_PER_BRANCH;
        @Alias //
        static int TRUE_OFFSET;
        @Alias //
        static int FALSE_OFFSET;
        @Alias @RecomputeFieldValue(kind = RecomputeFieldValue.Kind.None, isFinal = true) //
        static BranchProfileKey REACHABILITY_PLACEHOLDER;
        // Checkstyle: resume

        @Alias
        static native int registeredSlots();
    }

    @TargetClass(TypeProfileRecorder.class)
    static final class Types {
        @Alias
        static native int snapshotBuckets();

        @Alias
        static native long snapshotKey(int index);

        @Alias
        static native long snapshotCount(int index);
    }
}
