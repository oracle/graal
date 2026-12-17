/*
 * Copyright (c) 2014, 2026, Oracle and/or its affiliates. All rights reserved.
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

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Isolate;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.c.function.CLibrary;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.word.ComparableWord;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.guest.staging.core.thread.OSThreadLocals;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.graal.isolated.IsolatedCompileClient;
import com.oracle.svm.core.graal.isolated.IsolatedCompileContext;
import com.oracle.svm.guest.staging.core.heap.Heap;
import com.oracle.svm.guest.staging.core.headers.LibC;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.guest.staging.core.graal.MemoryBarriers;
import com.oracle.svm.guest.staging.core.graal.MemoryBarriers.BarrierKind;
import com.oracle.svm.guest.staging.core.jdk.UninterruptibleUtils.AtomicWord;
import com.oracle.svm.guest.staging.core.locks.VMLockSupport;
import com.oracle.svm.guest.staging.core.locks.VMMutex;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.guest.staging.core.memory.UntrackedNullableNativeMemory;
import com.oracle.svm.guest.staging.core.stack.StackOverflowCheck;
import com.oracle.svm.core.threadlocal.VMThreadLocalSupport;
import com.oracle.svm.shared.util.UnsignedUtils;
import com.oracle.svm.guest.staging.c.function.CEntryPointErrors;
import com.oracle.svm.guest.staging.c.function.CFunctionOptions;
import com.oracle.svm.guest.staging.core.thread.OSThreadHandle;
import com.oracle.svm.guest.staging.core.thread.OSThreadId;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocal;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalBoolean;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalFactory;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalInt;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalWord;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.RuntimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.SingleLayer;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredInstallationKind.InitialLayerOnly;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.replacements.ReplacementsUtil;
import jdk.graal.compiler.replacements.nodes.AssertionNode;

/**
 * Utility methods for the manipulation and iteration of {@link IsolateThread}s.
 * <p>
 * This class also stores references to a few of the most important VM-internal locks. If a single
 * thread needs to acquire multiple VM-internal locks, keep in mind that the acquisition order is
 * relevant to prevent deadlocks (see {@link ThreadsLock} for deadlock examples):
 * <ol>
 * <li>VM operation mutex, see {@link VMOperationControl}.</li>
 * <li>Threads lock, see {@link ThreadsLock}.</li>
 * <li>Safepoint mutex, see {@link #SAFEPOINT_MUTEX}.</li>
 * </ol>
 */
public abstract class VMThreads {

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static VMThreads singleton() {
        return ImageSingletons.lookup(VMThreads.class);
    }

    /**
     * This mutex is used when requesting a {@link Safepoint}. The VM operation thread (either
     * temporary or dedicated) may acquire this mutex at any time. All other threads may only hold
     * this mutex temporarily, while they are in fully {@link Uninterruptible} code.
     */
    protected static final VMMutex SAFEPOINT_MUTEX = new VMMutex("safepoint");

    /**
     * The first element in the linked list of {@link IsolateThread}s. Protected by
     * {@link ThreadsLock}. Note that this value can change at any time if a thread only holds the
     * {@link ThreadsLock} with read access.
     */
    private static IsolateThread head;
    /**
     * The number of attached threads. Protected by {@link ThreadsLock}. Note that this value can
     * change at any time if a thread only holds the {@link ThreadsLock} with read access.
     */
    private static int numAttachedThreads = 0;
    /**
     * This field is used to guarantee that all isolate threads that were started by SVM have exited
     * on the operating system level before tearing down an isolate. This is necessary to prevent
     * the case that a shared library native image is unloaded while there are still running
     * threads.
     *
     * If a thread is referenced by this field, then it was started by the current isolate and has
     * already finished execution on the Java-level. However, without checking explicitly, we can't
     * say for sure if a thread has exited on the operating system level as well.
     */
    private static final AtomicWord<OSThreadHandle> detachedOsThreadToCleanup = new AtomicWord<>();

    /**
     * The next element in the linked list of {@link IsolateThread}s. A thread points to itself with
     * this field after being removed from the linked list.
     */
    public static final FastThreadLocalWord<IsolateThread> nextTL = FastThreadLocalFactory.createWord("VMThreads.nextTL");
    public static final FastThreadLocalWord<Isolate> IsolateTL = FastThreadLocalFactory.createWord("VMThreads.IsolateTL");
    /** Cached for native entry paths that have not restored the code base register yet. */
    public static final FastThreadLocalWord<Pointer> CodeBaseTL = FastThreadLocalFactory.createWord("VMThreads.CodeBaseTL");
    /** The highest stack address. 0 if not available on this platform. */
    public static final FastThreadLocalWord<UnsignedWord> StackBase = FastThreadLocalFactory.createWord("VMThreads.StackBase");
    /**
     * The lowest stack address. Note that this value does not necessarily match the value that is
     * used for the stack overflow check.
     */
    public static final FastThreadLocalWord<UnsignedWord> StackEnd = FastThreadLocalFactory.createWord("VMThreads.StackEnd");
    /**
     * Tracks whether this thread was started by the current isolate or if it was an externally
     * started thread which was attached to the isolate. This distinction determines the teardown
     * process for the thread.
     */
    private static final FastThreadLocalBoolean StartedByCurrentIsolate = FastThreadLocalFactory.createBoolean("VMThreads.StartedByCurrentIsolate");

    private static final int STATE_UNINITIALIZED = 0;
    private static final int STATE_FAILED = 1;
    private static final int STATE_INITIALIZED = 2;
    private static final int STATE_TEARING_DOWN = 3;
    private static volatile int initializationState = STATE_UNINITIALIZED;

    @Uninterruptible(reason = "Called from uninterruptible code. Too early for safepoints.")
    public static boolean isInitialized() {
        return initializationState >= STATE_INITIALIZED;
    }

    /** Is threading being torn down? */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean isTearingDown() {
        return initializationState >= STATE_TEARING_DOWN;
    }

    /** Note that threading is being torn down. */
    static void setTearingDown() {
        initializationState = STATE_TEARING_DOWN;
    }

    /** Called once per isolate. */
    @Uninterruptible(reason = "Called from uninterruptible code. Too early for safepoints.")
    public static boolean initialize() {
        boolean result = singleton().initializeOnce();
        if (result) {
            initializationState = STATE_INITIALIZED;
        } else {
            initializationState = STATE_FAILED;
        }
        return result;
    }

    /**
     * Invoked exactly once early during the startup of an isolate. Subclasses can perform
     * initialization of native OS resources.
     */
    @Uninterruptible(reason = "Called from uninterruptible code. Too early for safepoints.")
    protected boolean initializeOnce() {
        return VMLockSupport.singleton().initialize();
    }

    /**
     * Must be called once during isolate teardown. Subclasses can perform destroying of native OS
     * resources.
     */
    @Uninterruptible(reason = "The isolate teardown is in progress.")
    public void destroy() {
        VMLockSupport.singleton().destroy();
    }

    /*
     * Stores the unaligned memory address returned by calloc, so that we can properly free the
     * memory again.
     */
    private static final FastThreadLocalWord<Pointer> unalignedIsolateThreadMemoryTL = FastThreadLocalFactory.createWord("VMThreads.unalignedIsolateThreadMemoryTL");

    /**
     * Allocate zeroed native memory for a {@link IsolateThread} and initialize its metadata. The
     * current isolate's base registers must already be initialized.
     */
    @Uninterruptible(reason = "Thread state not set up.")
    public IsolateThread allocateIsolateThread() {
        int isolateThreadSize = VMThreadLocalSupport.singleton().sizeOfIsolateThread();

        /*
         * We prefer to have the IsolateThread aligned on cache-line boundary, to avoid false
         * sharing with native memory allocated before it. But until we have the real cache line
         * size from the OS, we just use a hard-coded best guess. Using an inaccurate value does not
         * lead to correctness problems.
         */
        UnsignedWord alignment = Word.unsigned(64);
        UnsignedWord memorySize = Word.unsigned(isolateThreadSize).add(alignment.subtract(1));
        Pointer memory = UntrackedNullableNativeMemory.calloc(memorySize);
        if (memory.isNull()) {
            return Word.nullPointer();
        }

        IsolateThread isolateThread = (IsolateThread) UnsignedUtils.roundUp(memory, alignment);
        unalignedIsolateThreadMemoryTL.set(isolateThread, memory);
        if (SubstrateOptions.useRelativeCodePointers()) {
            CodeBaseTL.set(isolateThread, KnownIntrinsics.codeBase());
        }

        /* Initialize the data structures for thread-local handshakes. */
        if (!ThreadLocalHandshake.initializeThreadLocalData(isolateThread)) {
            UntrackedNullableNativeMemory.free(memory);
            return Word.nullPointer();
        }

        /* Set to the sentinel value denoting the thread is detached. */
        nextTL.set(isolateThread, isolateThread);
        return isolateThread;
    }

    @Uninterruptible(reason = "Thread state not set up.")
    public void initializeNewlyStartedThread(IsolateThread thread, Isolate isolate) {
        assert StatusSupport.isStatusCreated(thread) : "Status should be initialized on creation.";
        IsolateTL.set(thread, isolate);
        StartedByCurrentIsolate.set(thread, true);
    }

    @Uninterruptible(reason = "Thread state no longer set up.")
    public void freeCurrentIsolateThread() {
        freeIsolateThread(CurrentIsolate.getCurrentThread());
        KnownIntrinsics.writeCurrentVMThread(Word.nullPointer());
    }

    /** Free the native memory allocated by {@link #allocateIsolateThread}. */
    @Uninterruptible(reason = "Thread state no longer set up.")
    protected void freeIsolateThread(IsolateThread thread) {
        ThreadLocalHandshake.destroyThreadLocalData(thread);
        Pointer memory = unalignedIsolateThreadMemoryTL.get(thread);
        UntrackedNullableNativeMemory.free(memory);
    }

    /**
     * Report a fatal error to the user and exit. This method must not return.
     */
    @Uninterruptible(reason = "Thread state not set up.")
    public void failFatally(int code, CCharPointer message) {
        printFatalError(message, code);
        LibC.exit(code);
    }

    @CLibrary(value = "libchelper", requireStatic = true, dependsOn = "java")
    @CFunction(transition = CFunction.Transition.NO_TRANSITION)
    private static native void printFatalError(CCharPointer message, int code);

    /**
     * Usually called for starting an iteration over all currently attached {@link IsolateThread}s.
     * {@link ThreadsLock} must be held at least with read access while iterating the thread list
     * (otherwise, the returned {@link IsolateThread} could detach and free its data structure in
     * the meanwhile).
     *
     * Use the following pattern to iterate over all attached threads. It is allocation free and can
     * therefore also be used during a GC:
     *
     * <pre>
     * for (VMThread thread = VMThreads.firstThread(); thread.isNonNull(); thread = VMThreads.nextThread(thread)) {
     * </pre>
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static IsolateThread firstThread() {
        VMError.guarantee(ThreadsLock.hasReadAccess(), "Must hold the ThreadsLock when accessing/iterating the thread list.");
        return firstThreadUnsafe();
    }

    /**
     * Like {@link #firstThread()} but without the check that {@link ThreadsLock} is held by the
     * current thread. Only use this method if absolutely necessary (e.g., for printing diagnostics
     * on a fatal error). Without proper locking, there is a risk that the returned
     * {@link IsolateThread} could detach and free its data structure at any time.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static IsolateThread firstThreadUnsafe() {
        return head;
    }

    /**
     * Iteration of all {@link IsolateThread}s that are currently running. See
     * {@link #firstThread()} for details.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static IsolateThread nextThread(IsolateThread cur) {
        return nextTL.get(cur);
    }

    /** Adds the given {@link IsolateThread} to the list of running threads. */
    @Uninterruptible(reason = "Thread is initially not attached yet. After attaching, it has STATUS_IN_NATIVE.")
    @NeverInline("Thread register is set in caller, prevent reads from floating before that.")
    public int attachCurrentThread(boolean startedByCurrentIsolate) {
        IsolateThread currentThread = CurrentIsolate.getCurrentThread();
        assert StatusSupport.isStatusCreated(currentThread) : "Status should be initialized on creation.";

        /* Try to initialize the stack boundaries. */
        if (!StackOverflowCheck.singleton().initialize()) {
            return CEntryPointErrors.UNKNOWN_STACK_BOUNDARIES;
        }

        /* Set well-known thread-local values before publishing the thread. */
        StartedByCurrentIsolate.set(startedByCurrentIsolate);
        OSThreadLocals.OSThreadIdTL.set(getCurrentOSThreadId());
        OSThreadLocals.OSThreadHandleTL.set(getCurrentOSThreadHandle());

        /* Set initial safepoint counter value before publishing the thread. */
        assert !RecurringCallbackSupport.isCallbackInstalled(currentThread);
        SafepointCheckCounter.setVolatile(SafepointCheckCounter.MAX_VALUE);

        /*
         * Enable the yellow zone. This ensures that we don't do any stack overflow checks or execute
         * any recurring callbacks until the thread is fully set up.
         */
        StackOverflowCheck.singleton().makeYellowZoneAvailable();

        /*
         * Acquire the ThreadsLock with non-exclusive write access so that concurrent readers are
         * still allowed, while it is guaranteed that VM operations at safepoints see a consistent
         * thread list. Having concurrent readers is safe because newly started threads are added at
         * the start of the thread list.
         */
        ThreadsLock.lockWriteNonExclusiveNoTransition();
        try {
            nextTL.set(currentThread, head);

            /* Make sure that concurrent readers see consistent data. */
            MemoryBarriers.memoryBarrier(BarrierKind.STORE_STORE);
            head = currentThread;

            /* Adjust thread counts. */
            numAttachedThreads++;
            assert numAttachedThreads > 0;

            if (wasStartedByCurrentIsolate(currentThread)) {
                PlatformThreads.decrementUnattachedStartedThreads();
            } else {
                /* Treat attached threads as non-daemon threads until we know better. */
                PlatformThreads.incrementNonDaemonThreads();
            }

            Heap.getHeap().attachThread(currentThread);

            /* On the initial transition to STATUS_IN_JAVA, this thread should synchronize. */
            ActionOnTransitionToJavaSupport.setSynchronizeCode(currentThread);
            StatusSupport.setStatusNative();

            ThreadsLock.broadcastChange();
        } finally {
            ThreadsLock.unlockWriteNonExclusive();
        }

        /*
         * Be aware: the current thread has STATUS_IN_NATIVE and no longer holds the ThreadsLock, so
         * the VM can start a safepoint at any time.
         */
        IsolateThreadCache.set(currentThread);
        /*
         * Listeners that set up per-thread state for instrumented code, such as the PGO counter
         * tables, must run before the thread executes any Java code, because instrumented code uses
         * that state without checking whether it exists. This runs once the thread is registered,
         * before it has run any Java code; only the handshake of a thread that this isolate started
         * follows. Java code runs as soon as this method returns (the caller then creates or sets up
         * the Thread object, which can run class initializers), and every later listener callback
         * comes after it.
         */
        ThreadListenerSupport.get().afterThreadAttach(currentThread);

        if (startedByCurrentIsolate) {
            ThreadLocalHandshake.blockForHandshake();
        }
        return CEntryPointErrors.NO_ERROR;
    }

    /**
     * Detaches the current thread from the isolate and frees the {@link IsolateThread} data
     * structure.
     * <p>
     * Once this method returns, the current operating-system thread is no longer attached to the
     * isolate: the thread-local isolate-thread cache is clear, the current VM thread register is
     * null, and only code that does not require an isolate thread may execute.
     */
    @Uninterruptible(reason = "IsolateThread will be freed.")
    public void detachCurrentThread() {
        threadExit();
        /* Also for a thread without a Thread object, for which threadExit() notifies no listener. */
        ThreadListenerSupport.get().beforeThreadDetach(CurrentIsolate.getCurrentThread());
        IsolateThreadCache.clear();
        detachThread(CurrentIsolate.getCurrentThread());
        KnownIntrinsics.writeCurrentVMThread(Word.nullPointer());
    }

    /**
     * Detaches a thread from the isolate and frees the {@link IsolateThread} data structure.
     *
     * When modifying this method, please double-check if the handling of the last isolate thread
     * needs to be modified as well, see
     * {@link com.oracle.svm.core.graal.snippets.CEntryPointSnippets#tearDownIsolate}.
     */
    @Uninterruptible(reason = "IsolateThread will be freed. Holds the ThreadsLock with exclusive write access.")
    protected void detachThread(IsolateThread thread) {
        boolean isCurrentThread = (thread == CurrentIsolate.getCurrentThread());
        assert isCurrentThread && !ThreadsLock.hasAccess() || ThreadsLock.hasExclusiveWriteAccess();

        OSThreadHandle threadToCleanup = Word.nullPointer();
        if (isCurrentThread) {
            ThreadsLock.lockWriteExclusive();
        }
        try {
            removeFromThreadList(thread);
            PlatformThreads.detach(thread);

            /* Record the thread's allocated bytes before heap detachment releases its allocation buffers. */
            PlatformThreads.recordAllocatedBytesOfDetachedThread(thread);
            Heap.getHeap().detachThread(thread);

            /*
             * After detaching from the heap and removing the thread from the thread list, this
             * thread may only access image heap objects. It also must not execute any write
             * barriers.
             */
            OSThreadHandle threadHandle = OSThreadLocals.getOSThreadHandle(thread);
            if (wasStartedByCurrentIsolate(thread)) {
                /* Some other thread will close the thread handle of this thread. */
                threadToCleanup = detachedOsThreadToCleanup.getAndSet(threadHandle);
            } else {
                /* Attached threads always close their own thread handle right away. */
                PlatformThreads.singleton().closeOSThreadHandle(threadHandle);
            }
        } finally {
            if (isCurrentThread) {
                ThreadsLock.unlockWriteExclusive();
            }
        }

        /*
         * After releasing the ThreadsLock, only threads that were started by the current isolate
         * may still access the image heap (we guarantee that the image heap is not unmapped as long
         * as such threads are alive on the OS-level). Also note that the GC won't visit the stack
         * of this thread anymore.
         */
        cleanupExitedOsThread(threadToCleanup);
        freeIsolateThread(thread);
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static boolean wasStartedByCurrentIsolate(IsolateThread thread) {
        return StartedByCurrentIsolate.get(thread);
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    protected void cleanupExitedOsThreads() {
        OSThreadHandle threadToCleanup = detachedOsThreadToCleanup.getAndSet(Word.nullPointer());
        cleanupExitedOsThread(threadToCleanup);
    }

    /**
     * This builds a dependency chain: if the current thread (n) exits, then it is guaranteed that
     * the previous thread (n-1) exited on the operating-system level as well (because thread n
     * joins thread n-1).
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    private void cleanupExitedOsThread(OSThreadHandle threadToCleanup) {
        if (threadToCleanup.isNonNull()) {
            joinNoTransition(threadToCleanup);
        }
    }

    @Uninterruptible(reason = "Thread is detaching and holds the ThreadsLock with exclusive write access.")
    private static void removeFromThreadList(IsolateThread thread) {
        assert ThreadsLock.hasExclusiveWriteAccess();

        IsolateThread previous = Word.nullPointer();
        IsolateThread current = head;
        while (current.isNonNull()) {
            IsolateThread next = nextTL.get(current);
            if (current == thread) {
                // Splice the current element out of the list.
                if (previous.isNull()) {
                    head = next;
                } else {
                    nextTL.set(previous, next);
                }
                // Set to the sentinel value denoting the thread is detached
                nextTL.set(thread, thread);
                numAttachedThreads--;
                assert numAttachedThreads >= 0;
                break;
            } else {
                previous = current;
                current = next;
            }
        }

        ThreadsLock.broadcastChange();
    }

    /**
     * Marks the current Java {@link Thread} as exited and notifies thread-exit listeners while the
     * current {@link IsolateThread} is still valid.
     * <p>
     * This method completes the Java-level thread lifecycle only. Callers remain responsible for
     * detaching the {@link IsolateThread} from the isolate and freeing its native data structure
     * after this method returns.
     */
    @Uninterruptible(reason = "Called from uninterruptible code, but still safe at this point.", calleeMustBe = false)
    public void threadExit() {
        Thread javaThread = PlatformThreads.currentThread.get();
        if (javaThread != null) {
            PlatformThreads.exit(javaThread);
            /* Only uninterruptible code may be executed from now on. */
            IsolateThread thread = CurrentIsolate.getCurrentThread();
            ThreadListenerSupport.get().afterThreadExit(thread, javaThread);
        }
    }

    /**
     * Waits until the given thread is detached and therefore no longer executing any Java code.
     * <p>
     * This method may only be used during isolate teardown. Otherwise, races like the following can
     * happen:
     * <ul>
     * <li>Thread A detaches.</li>
     * <li>Thread B attaches and reuses the native memory of {@link IsolateThread} A for its own
     * {@link IsolateThread} data structure.</li>
     * <li>Thread C waits until thread A detaches, sees {@link IsolateThread} B in the thread list,
     * and assumes that it is thread A.</li>
     * </ul>
     */
    @Uninterruptible(reason = "Acquires the ThreadsLock with non-exclusive write access.")
    public static void waitInNativeUntilDetached(IsolateThread thread) {
        assert thread.isNonNull();
        assert thread != CurrentIsolate.getCurrentThread();
        assert isTearingDown();

        ThreadsLock.lockWriteNonExclusive();
        try {
            while (contains(thread)) {
                ThreadsLock.waitForChangeInNative();
            }
        } finally {
            ThreadsLock.unlockWriteNonExclusive();
        }
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static boolean contains(IsolateThread thread) {
        assert ThreadsLock.hasReadAccess();
        for (IsolateThread t = VMThreads.firstThread(); t.isNonNull(); t = VMThreads.nextThread(t)) {
            if (t == thread) {
                return true;
            }
        }
        return false;
    }

    @Uninterruptible(reason = "Only uninterruptible code may be executed after VMThreads#threadExit.")
    public void waitUntilDetachedThreadsExitedOnOSLevel() {
        cleanupExitedOsThreads();
    }

    /**
     * Detaches all manually attached native threads, but not those threads that were launched from
     * Java, which must be notified to individually exit in the immediately following tear-down.
     *
     * We cannot clean up the threads we detach here because cleanup code needs to run in the
     * detaching thread itself. We assume that this is tolerable considering the immediately
     * following tear-down.
     */
    @Uninterruptible(reason = "Acquires the ThreadsLock with exclusive write access.")
    public static void detachAllExternallyStartedThreadsWithoutCleanupForTearDown() {
        /*
         * Acquire the ThreadsLock with exclusive write access, so that the current thread can
         * modify the thread list. This also prevents the VM from entering a safepoint.
         */
        ThreadsLock.lockWriteExclusive();
        try {
            IsolateThread thread = firstThread();
            while (thread.isNonNull()) {
                IsolateThread next = nextThread(thread);
                if (thread.notEqual(CurrentIsolate.getCurrentThread()) && !wasStartedByCurrentIsolate(thread)) {
                    /*
                     * Unlike detachCurrentThread(), this does not call VMThreads.threadExit(). We
                     * assume that this is tolerable considering the immediately following
                     * tear-down. The listeners that fold and free per-thread state, such as the PGO
                     * counter tables, are notified though, as in detachCurrentThread(): the
                     * tear-down hooks that follow, such as the profile dump, read that state from
                     * the shared totals, and it is freed with the thread only here.
                     */
                    ThreadListenerSupport.get().beforeThreadDetach(thread);
                    VMThreads.singleton().detachThread(thread);
                }
                thread = next;
            }
        } finally {
            ThreadsLock.unlockWriteExclusive();
        }
    }

    /**
     * Executes a non-multithreading-safe low-level (i.e., non-Java-level) join operation on the
     * given native thread. If the thread hasn't yet exited on the operating system level, this
     * method blocks until the thread exits on the operating system level. After successfully
     * joining a thread, the operating system may free resources and recycle/reuse the given thread
     * id for other newly started threads.
     *
     * As this method is marked as uninterruptible, it may only be used for joining threads that
     * were already detached from SVM. Otherwise, this could result in deadlocks.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    protected abstract void joinNoTransition(OSThreadHandle osThreadHandle);

    /**
     * Returns a platform-specific handle to the current thread. This handle can for example be used
     * for joining a thread. Depending on the platform, it can be necessary to explicitly free the
     * handle when it is no longer used. To avoid leaking resources, this method should therefore
     * only be called by {@link #attachCurrentThread}. All other places should access the thread
     * local {@link OSThreadLocals#OSThreadHandleTL} instead.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    protected abstract OSThreadHandle getCurrentOSThreadHandle();

    /**
     * Returns a unique identifier for the current thread.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    protected abstract OSThreadId getCurrentOSThreadId();

    /**
     * Puts this thread to sleep on the operating-system level and does not care about Java
     * semantics. May only be used in very specific situations, e.g., when printing diagnostics.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public void nativeSleep(@SuppressWarnings("unused") int milliseconds) {
        throw VMError.shouldNotReachHereAtRuntime(); // ExcludeFromJacocoGeneratedReport
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public void yield() {
        throw VMError.shouldNotReachHereAtRuntime(); // ExcludeFromJacocoGeneratedReport
    }

    // Should not be implemented and will be removed with GR-34388.
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public boolean supportsNativeYieldAndSleep() {
        return false;
    }

    /**
     * Be careful with this method. Usually, the {@link IsolateThread} will be freed once the thread
     * detaches (so, its memory can contain garbage or might not be accessible at all).
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static boolean isAttached(IsolateThread thread) {
        /* For a detached thread, next points to itself. */
        return nextThread(thread) != thread;
    }

    /**
     * Verify that the thread's OS information matches the information that is cached in the
     * {@link IsolateThread}.
     */
    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public boolean verifyIsCurrentThread(IsolateThread thread) {
        OSThreadHandle osThreadHandle = getCurrentOSThreadHandle();
        OSThreadId osThreadId = getCurrentOSThreadId();
        return OSThreadLocals.OSThreadHandleTL.get(thread) == osThreadHandle && OSThreadLocals.OSThreadIdTL.get(thread) == osThreadId;
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static boolean matchesCurrentOSThread(IsolateThread thread) {
        ThreadLookup threadLookup = ImageSingletons.lookup(ThreadLookup.class);
        return threadLookup.matchesThread(thread, threadLookup.getThreadIdentifier());
    }

    @Uninterruptible(reason = "Thread state not set up yet.")
    public IsolateThread findIsolateThreadToEnterCurrentOSThread(boolean inCrashHandler) {
        // In general, it is not safe to read an unmanaged thread-local value in signal handlers.
        if (!inCrashHandler) {
            IsolateThread cachedThread = IsolateThreadCache.get();
            if (cachedThread.isNonNull()) {
                assert matchesCurrentOSThread(cachedThread);
                assert findIsolateThreadToEnterCurrentOSThreadSlowPath(false, false) == cachedThread;
                return cachedThread;
            }
        }
        boolean shouldUpdateCache = !inCrashHandler;
        return findIsolateThreadToEnterCurrentOSThreadSlowPath(inCrashHandler, shouldUpdateCache);
    }

    @Uninterruptible(reason = "Thread state not set up yet.")
    private static IsolateThread findIsolateThreadToEnterCurrentOSThreadSlowPath(boolean inCrashHandler, boolean shouldUpdateCache) {
        assert !(inCrashHandler && shouldUpdateCache);
        /*
         * This code can execute during the prologue of a crash handler for a thread that already
         * owns the lock. Trying to reacquire the lock here would result in a deadlock.
         */
        boolean needsLock = !inCrashHandler;
        if (needsLock) {
            ThreadsLock.lockReadNoTransitionUnspecifiedOwner();
        }
        try {
            IsolateThread thread = firstThreadUnsafe();
            while (thread.isNonNull() && !matchesCurrentOSThread(thread)) {
                thread = nextThread(thread);
            }
            if (shouldUpdateCache && thread.isNonNull()) {
                IsolateThreadCache.set(thread);
            }
            return thread;
        } finally {
            if (needsLock) {
                ThreadsLock.unlockReadNoTransitionUnspecifiedOwner();
            }
        }
    }

    public static boolean printLocationInfo(Log log, UnsignedWord value, boolean allowUnsafeOperations) {
        if (!allowUnsafeOperations && !VMOperation.isInProgressAtSafepoint()) {
            /*
             * Iterating the threads or accessing thread locals of other threads is unsafe if we are
             * outside a VM operation because the IsolateThread data structure could be freed at any
             * time (we can't use any locking to prevent races).
             */
            return false;
        }

        for (IsolateThread thread = firstThreadUnsafe(); thread.isNonNull(); thread = nextThread(thread)) {
            if (thread.equal(value)) {
                log.string("is a thread");
                return true;
            }

            UnsignedWord stackBase = StackBase.get(thread);
            UnsignedWord stackEnd = StackEnd.get(thread);
            if (value.belowThan(stackBase) && value.aboveOrEqual(stackEnd)) {
                log.string("points into the stack for thread ").zhex(thread);
                return true;
            }

            int sizeOfThreadLocals = VMThreadLocalSupport.singleton().sizeOfThreadLocals();
            UnsignedWord endOfThreadLocals = ((UnsignedWord) thread).add(sizeOfThreadLocals);
            if (value.aboveOrEqual((UnsignedWord) thread) && value.belowThan(endOfThreadLocals)) {
                log.string("points into the thread locals for thread ").zhex(thread);
                return true;
            }
        }
        return false;
    }

    /** A thread-local enum giving the thread status of a VMThread. And supporting methods. */
    public static class StatusSupport {

        /** The status of a {@link IsolateThread}. */
        public static final FastThreadLocalInt statusTL = FastThreadLocalFactory.createInt("StatusSupport.status").setMaxOffset(FastThreadLocal.FIRST_CACHE_LINE);

        /** An illegal thread state for places where we need to pass a value. */
        public static final int STATUS_ILLEGAL = -1;
        /**
         * {@link IsolateThread} memory has been allocated for the thread, but the thread is not on
         * the VMThreads list yet.
         */
        public static final int STATUS_CREATED = 0;
        /** The thread is running in Java code. */
        public static final int STATUS_IN_JAVA = STATUS_CREATED + 1;
        /** The thread has been requested to stop at a safepoint. */
        public static final int STATUS_IN_SAFEPOINT = STATUS_IN_JAVA + 1;
        /** The thread is running in native code. */
        public static final int STATUS_IN_NATIVE = STATUS_IN_SAFEPOINT + 1;
        /** The thread is running in trusted native code that was linked into the image. */
        public static final int STATUS_IN_VM = STATUS_IN_NATIVE + 1;
        private static final int MAX_STATUS = STATUS_IN_VM;

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        private static String statusToString(int status) {
            switch (status) {
                case STATUS_CREATED:
                    return "STATUS_CREATED";
                case STATUS_IN_JAVA:
                    return "STATUS_IN_JAVA";
                case STATUS_IN_SAFEPOINT:
                    return "STATUS_IN_SAFEPOINT";
                case STATUS_IN_NATIVE:
                    return "STATUS_IN_NATIVE";
                case STATUS_IN_VM:
                    return "STATUS_IN_VM";
                default:
                    return "STATUS error";
            }
        }

        /* Access methods to treat VMThreads.statusTL as a volatile int. */

        /** For debugging. */
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static String getStatusString(IsolateThread vmThread) {
            return statusToString(statusTL.getVolatile(vmThread));
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static int getStatusVolatile(IsolateThread vmThread) {
            return statusTL.getVolatile(vmThread);
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static int getStatusVolatile() {
            return statusTL.getVolatile();
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static void setStatusNative() {
            statusTL.setVolatile(STATUS_IN_NATIVE);
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static void setStatusNative(IsolateThread vmThread) {
            statusTL.setVolatile(vmThread, STATUS_IN_NATIVE);
        }

        /** There is no unguarded change to safepoint. */
        public static boolean compareAndSetNativeToSafepoint(IsolateThread vmThread) {
            return statusTL.compareAndSet(vmThread, STATUS_IN_NATIVE, STATUS_IN_SAFEPOINT);
        }

        /** An <em>unguarded</em> transition to Java. */
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static void setStatusJavaUnguarded() {
            statusTL.setVolatile(STATUS_IN_JAVA);
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static void setStatusVM() {
            statusTL.setVolatile(STATUS_IN_VM);
        }

        /** A guarded transition from native to another status. */
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static boolean compareAndSetNativeToNewStatus(int newStatus) {
            return statusTL.compareAndSet(STATUS_IN_NATIVE, newStatus);
        }

        /*
         * When querying and checking the thread status, be careful that the status is read only
         * once. Reading the status multiple times is prone to race conditions. For example, the
         * condition 'isStatusSafepoint() || isStatusNative()' could return false if another thread
         * requests a safepoint after the first check was already executed. The condition
         * 'isStatusNative() || isStatusSafepoint()' could return false if the safepoint is released
         * after the first condition was checked.
         */
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static boolean isStatusCreated(IsolateThread vmThread) {
            return (statusTL.getVolatile(vmThread) == STATUS_CREATED);
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static boolean isStatusNativeOrSafepoint(IsolateThread vmThread) {
            int status = statusTL.getVolatile(vmThread);
            return status == STATUS_IN_NATIVE || status == STATUS_IN_SAFEPOINT;
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static boolean isStatusNativeOrSafepoint() {
            int status = statusTL.getVolatile();
            return status == STATUS_IN_NATIVE || status == STATUS_IN_SAFEPOINT;
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static boolean isStatusVM() {
            return statusTL.getVolatile() == STATUS_IN_VM;
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static boolean isStatusJava() {
            return statusTL.getVolatile() == STATUS_IN_JAVA;
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static void assertStatusJava() {
            String msg = "Thread status must be 'Java'.";
            if (GraalDirectives.inIntrinsic()) {
                if (ReplacementsUtil.REPLACEMENTS_ASSERTIONS_ENABLED) {
                    AssertionNode.dynamicAssert(isStatusJava(), msg);
                }
            } else {
                assert isStatusJava() : msg;
            }
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static void assertStatusNativeOrSafepoint() {
            String msg = "Thread status must be 'native' or 'safepoint'.";
            if (GraalDirectives.inIntrinsic()) {
                if (ReplacementsUtil.REPLACEMENTS_ASSERTIONS_ENABLED) {
                    AssertionNode.dynamicAssert(isStatusNativeOrSafepoint(), msg);
                }
            } else {
                assert isStatusNativeOrSafepoint() : msg;
            }
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static void assertStatusVM() {
            String msg = "Thread status must be 'VM'.";
            if (GraalDirectives.inIntrinsic()) {
                if (ReplacementsUtil.REPLACEMENTS_ASSERTIONS_ENABLED) {
                    AssertionNode.dynamicAssert(isStatusVM(), msg);
                }
            } else {
                assert isStatusVM() : msg;
            }
        }

        public static boolean isValidStatus(int status) {
            return status > STATUS_ILLEGAL && status <= MAX_STATUS;
        }

        public static int getNewThreadStatus(CFunction.Transition transition) {
            switch (transition) {
                case NO_TRANSITION:
                    return StatusSupport.STATUS_ILLEGAL;
                case TO_NATIVE:
                    return StatusSupport.STATUS_IN_NATIVE;
                default:
                    throw VMError.shouldNotReachHere("Unknown transition type " + transition);
            }
        }

        public static int getNewThreadStatus(CFunctionOptions.Transition transition) {
            switch (transition) {
                case TO_VM:
                    return StatusSupport.STATUS_IN_VM;
                default:
                    throw VMError.shouldNotReachHere("Unknown transition type " + transition);
            }
        }
    }

    public static class SafepointBehavior {
        /** Determines how this thread interacts with the safepoint handling. */
        private static final FastThreadLocalInt safepointBehaviorTL = FastThreadLocalFactory.createInt("StatusSupport.safepointBehaviorTL");

        /** The thread will freeze as soon as possible if a safepoint is requested. */
        public static final int ALLOW_SAFEPOINT = 0;

        /**
         * The thread won't freeze at a safepoint, and will actively prevent the VM from reaching a
         * safepoint (regardless of the thread status).
         */
        public static final int PREVENT_VM_FROM_REACHING_SAFEPOINT = 1;

        /**
         * The thread won't freeze at a safepoint and the safepoint handling will ignore the thread.
         * So, the VM will be able to reach a safepoint regardless of the status of this thread.
         */
        public static final int THREAD_CRASHED = 2;

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static boolean ignoresSafepoints() {
            return safepointBehaviorTL.getVolatile() != ALLOW_SAFEPOINT;
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static boolean ignoresSafepoints(IsolateThread vmThread) {
            return safepointBehaviorTL.getVolatile(vmThread) != ALLOW_SAFEPOINT;
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static int getSafepointBehaviorVolatile(IsolateThread vmThread) {
            return safepointBehaviorTL.getVolatile(vmThread);
        }

        /**
         * Changes the safepoint behavior so that this thread won't freeze at a safepoint. The
         * thread will also actively prevent the VM from reaching a safepoint (regardless of its
         * thread status).
         *
         * NOTE: Be careful with this method and make sure that this thread does not allocate any
         * Java objects as this could result deadlocks. This method will only prevent safepoints
         * reliably if it is called from a thread with {@link StatusSupport#STATUS_IN_JAVA}.
         */
        @Uninterruptible(reason = "May only be called from uninterruptible code to prevent races with the safepoint handling.", callerMustBe = true)
        public static void preventSafepoints() {
            // It would be nice if we could retire the TLAB but that wouldn't work reliably.
            safepointBehaviorTL.setVolatile(PREVENT_VM_FROM_REACHING_SAFEPOINT);
        }

        /**
         * Marks the thread as crashed. This method may only be used in places where it is not
         * possible to safely detach a thread.
         *
         * Changes the safepoint behavior so that this thread won't freeze at a safepoint. The
         * safepoint handling will ignore the thread so that the VM can reach a safepoint regardless
         * of the status of this thread.
         *
         * NOTE: Be careful with this. If a thread is ignored by the safepoint handling, it means
         * that it can continue executing while a safepoint (and therefore a GC) is in progress. So,
         * make sure that this thread does not allocate or access any movable heap objects (even
         * executing write barriers can already cause issues).
         */
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static void markThreadAsCrashed() {
            if (SubstrateOptions.SupportCompileInIsolates.getValue()) {
                /*
                 * Threads that are used for isolated compilation may be attached to both the main
                 * and a compilation isolate. So, mark it as crashed in both isolates.
                 */
                IsolatedCompileContext compileContext = IsolatedCompileContext.get();
                if (compileContext != null) {
                    safepointBehaviorTL.setVolatile(compileContext.getClient(), THREAD_CRASHED);
                }

                IsolatedCompileClient compileClient = IsolatedCompileClient.get();
                if (compileClient != null) {
                    safepointBehaviorTL.setVolatile(compileClient.getCompiler(), THREAD_CRASHED);
                }
            }

            /* It would be nice if we could retire the TLAB here but that wouldn't work reliably. */
            safepointBehaviorTL.setVolatile(THREAD_CRASHED);
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static boolean isCrashedThread(IsolateThread thread) {
            return safepointBehaviorTL.getVolatile(thread) == THREAD_CRASHED;
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static String toString(int safepointBehavior) {
            switch (safepointBehavior) {
                case ALLOW_SAFEPOINT:
                    return "ALLOW_SAFEPOINT";
                case PREVENT_VM_FROM_REACHING_SAFEPOINT:
                    return "PREVENT_VM_FROM_REACHING_SAFEPOINT";
                case THREAD_CRASHED:
                    return "THREAD_CRASHED";
                default:
                    return "Invalid safepoint behavior";
            }
        }
    }

    /**
     * A thread-local enum conveying any actions needed before thread begins executing Java code. At
     * the moment, only used on aarch64 where it is necessary to issue an ISB (instruction
     * synchronization barrier) if new code was made executable (see
     * <a href="https://developer.arm.com/documentation/ddi0487/latest">ARM Architecture Reference
     * Manual</a> Section B2.2.5).
     *
     * <pre>
     * For example, assume there are 4 cores and 2 Java threads:
     * - Thread A runs on core 0
     * - Thread B runs on core 1 and installs code. We initiate a safepoint and force all Java
     *   threads to call ISB
     * - After the safepoint, thread A still runs on core 0 and executes ISB
     * - If the OS switches thread A to core 2, the context switch also executes an appropriate
     *   instruction
     * </pre>
     */
    public static class ActionOnTransitionToJavaSupport {

        /** The actions to be performed. */
        private static final FastThreadLocalInt actionTL = FastThreadLocalFactory.createInt("ActionOnTransitionToJavaSupport.actionTL");

        /** The thread does not need to take any action. */
        private static final int NO_ACTION = 0;
        /** Code synchronization should be performed due to newly installed code. */
        private static final int SYNCHRONIZE_CODE = NO_ACTION + 1;

        /**
         * Checks whether an action is pending for the current thread.
         * <p>
         * This method uses a non-volatile read for performance reasons, even though the value may
         * be updated concurrently by other threads. Callers may therefore need to use additional
         * memory barriers or synchronization to see the latest values.
         */
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static boolean isActionPending() {
            if (!Platform.includedIn(Platform.AARCH64.class)) {
                return false;
            }
            return actionTL.get() != NO_ACTION;
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static void runPendingActions() {
            if (!Platform.includedIn(Platform.AARCH64.class) || !ActionOnTransitionToJavaSupport.isActionPending()) {
                return;
            }

            assert actionTL.get() == SYNCHRONIZE_CODE;
            KnownIntrinsics.synchronizeCode();
            actionTL.set(NO_ACTION);
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public static void setSynchronizeCode(IsolateThread vmThread) {
            if (!Platform.includedIn(Platform.AARCH64.class)) {
                return;
            }

            assert StatusSupport.isStatusCreated(vmThread) || VMOperation.isInProgressAtSafepoint() : "Invariant to avoid races between setting and clearing.";
            actionTL.set(vmThread, SYNCHRONIZE_CODE);
        }

        public static void requestAllThreadsSynchronizeCode() {
            assert Platform.includedIn(Platform.AARCH64.class);

            final IsolateThread myself = CurrentIsolate.getCurrentThread();
            for (IsolateThread vmThread = VMThreads.firstThread(); vmThread.isNonNull(); vmThread = VMThreads.nextThread(vmThread)) {
                if (myself == vmThread) {
                    continue;
                }
                setSynchronizeCode(vmThread);
            }
        }
    }

    @SingletonTraits(access = RuntimeAccessOnly.class, layeredCallbacks = SingleLayer.class, layeredInstallationKind = InitialLayerOnly.class)
    public static class ThreadLookup {
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public ComparableWord getThreadIdentifier() {
            return VMThreads.singleton().getCurrentOSThreadId();
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public boolean matchesThread(IsolateThread thread, ComparableWord identifier) {
            return OSThreadLocals.OSThreadIdTL.get(thread).equal(identifier);
        }
    }
}

@AutomaticallyRegisteredFeature
class ThreadLookupFeature implements InternalFeature {
    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        if (ImageLayerBuildingSupport.firstImageBuild() && !ImageSingletons.contains(VMThreads.ThreadLookup.class)) {
            ImageSingletons.add(VMThreads.ThreadLookup.class, new VMThreads.ThreadLookup());
        }
    }
}
