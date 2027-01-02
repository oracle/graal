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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import org.graalvm.nativeimage.ImageSingletons;
import org.junit.Test;

import com.oracle.svm.core.monitor.MonitorSupport;
import com.oracle.svm.core.monitor.MultiThreadedMonitorSupport;

/**
 * Tests the striped secondary monitor map of {@link MultiThreadedMonitorSupport}. Arrays never have
 * a monitor slot, so synchronizing on an array always uses the secondary map.
 */
public class StripedMonitorMapTest {

    private static final long TIMEOUT_SECONDS = 30;

    /**
     * Returns the monitor support of the image.
     *
     * @return the {@link MultiThreadedMonitorSupport} singleton
     */
    private static MultiThreadedMonitorSupport support() {
        return (MultiThreadedMonitorSupport) ImageSingletons.lookup(MonitorSupport.class);
    }

    /**
     * Returns the stripe of an object.
     *
     * @param obj the object
     * @return the stripe index of the object
     */
    private static int stripeOf(Object obj) {
        return MultiThreadedMonitorSupport.stripeIndex(System.identityHashCode(obj));
    }

    /**
     * Allocates a slot-less object (an array) that maps to a stripe selected by the predicate.
     *
     * @param forbiddenStripe the stripe the object must not map to, or -1 for no restriction
     * @param requiredStripe the stripe the object must map to, or -1 for no restriction
     * @return an array that satisfies both restrictions
     */
    private static byte[] arrayInStripe(int forbiddenStripe, int requiredStripe) {
        for (int i = 0; i < 100_000; i++) {
            byte[] candidate = new byte[1];
            int stripe = stripeOf(candidate);
            if (stripe != forbiddenStripe && (requiredStripe < 0 || stripe == requiredStripe)) {
                return candidate;
            }
        }
        throw new AssertionError("no array found for the requested stripe");
    }

    /**
     * Many threads increment shared counters under synchronized on arrays that are spread over many
     * stripes. Lost updates would mean two threads were inside the same monitor.
     *
     * @throws InterruptedException if the test thread is interrupted
     */
    @Test
    public void mutualExclusionUnderContention() throws InterruptedException {
        int threadCount = 16;
        int lockCount = 256;
        int iterations = 20_000;
        long[][] locks = new long[lockCount][1];
        boolean[] used = new boolean[MultiThreadedMonitorSupport.STRIPE_COUNT];
        for (long[] lock : locks) {
            used[stripeOf(lock)] = true;
        }
        int usedStripes = 0;
        for (boolean u : used) {
            usedStripes += u ? 1 : 0;
        }
        assertTrue("locks must cover many stripes, covered: " + usedStripes, usedStripes > MultiThreadedMonitorSupport.STRIPE_COUNT / 2);

        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread[] threads = new Thread[threadCount];
        for (int t = 0; t < threadCount; t++) {
            int seed = t;
            threads[t] = new Thread(() -> {
                try {
                    start.await();
                    Random random = new Random(seed);
                    for (int i = 0; i < iterations; i++) {
                        long[] lock = locks[random.nextInt(lockCount)];
                        synchronized (lock) {
                            /* Non-atomic read-modify-write, only correct under mutual exclusion. */
                            long value = lock[0];
                            lock[0] = value + 1;
                        }
                    }
                } catch (Throwable e) {
                    failure.set(e);
                }
            });
            threads[t].start();
        }
        start.countDown();
        for (Thread thread : threads) {
            thread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS * 4));
            assertFalse("thread did not finish", thread.isAlive());
        }
        assertEquals(null, failure.get());
        long total = 0;
        for (long[] lock : locks) {
            total += lock[0];
        }
        assertEquals((long) threadCount * iterations, total);
    }

    /**
     * The same object always gets the same monitor, so a monitor held by one thread excludes another
     * thread, and wait/notify between two threads works.
     *
     * @throws Exception if the test fails
     */
    @Test
    public void sameMonitorAndWaitNotify() throws Exception {
        int[] lock = new int[1];
        AtomicBoolean waiting = new AtomicBoolean();
        AtomicBoolean woken = new AtomicBoolean();
        Thread waiter = new Thread(() -> {
            synchronized (lock) {
                waiting.set(true);
                lock.notifyAll();
                try {
                    while (lock[0] == 0) {
                        lock.wait();
                    }
                } catch (InterruptedException e) {
                    return;
                }
                woken.set(true);
            }
        });
        waiter.start();
        synchronized (lock) {
            while (!waiting.get()) {
                lock.wait(100);
            }
            /* The waiter released the monitor in wait(), otherwise this thread could not be here. */
            lock[0] = 1;
            lock.notifyAll();
        }
        waiter.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        assertFalse(waiter.isAlive());
        assertTrue(woken.get());

        /* A held monitor excludes a second thread; re-entering in the same thread works. */
        Object[] held = new Object[1];
        CountDownLatch entered = new CountDownLatch(1);
        Thread contender = new Thread(() -> {
            synchronized (held) {
                entered.countDown();
            }
        });
        synchronized (held) {
            synchronized (held) {
                contender.start();
                assertFalse("monitor must exclude other threads", entered.await(200, TimeUnit.MILLISECONDS));
            }
        }
        assertTrue(entered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        contender.join();
    }

    /**
     * While the current thread holds the lock of one stripe, another thread can lock an object of a
     * different stripe. No timing is involved except a generous timeout that is only reached on
     * failure. With a single lock for all objects this thread would block forever.
     *
     * @throws Exception if the test fails
     */
    @Test
    public void stripesAreIndependent() throws Exception {
        MultiThreadedMonitorSupport support = support();
        byte[] first = arrayInStripe(-1, -1);
        byte[] other = arrayInStripe(stripeOf(first), -1);
        assertNotEquals(stripeOf(first), stripeOf(other));

        ReentrantLock held = support.getStripeLock(stripeOf(first));
        CountDownLatch done = new CountDownLatch(1);
        Thread locker = new Thread(() -> {
            synchronized (other) {
                done.countDown();
            }
        });
        held.lock();
        try {
            locker.start();
            assertTrue("locking an object of another stripe must not wait for this stripe", done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } finally {
            held.unlock();
        }
        locker.join();

        /* Same stripe: the other thread must wait until the stripe lock is released. */
        byte[] sameStripe = arrayInStripe(-1, stripeOf(first));
        CountDownLatch doneSame = new CountDownLatch(1);
        Thread sameLocker = new Thread(() -> {
            synchronized (sameStripe) {
                doneSame.countDown();
            }
        });
        held.lock();
        try {
            sameLocker.start();
            assertFalse("the same stripe is guarded by the held lock", doneSame.await(300, TimeUnit.MILLISECONDS));
        } finally {
            held.unlock();
        }
        assertTrue(doneSame.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        sameLocker.join();
    }

    /**
     * The stripe index stays in range and spreads sequential and random identity hash codes
     * evenly.
     */
    @Test
    public void stripeIndexSpreadsEvenly() {
        int stripes = MultiThreadedMonitorSupport.STRIPE_COUNT;
        assertEquals(0, stripes & (stripes - 1));
        int samples = stripes * 1000;
        int[] sequential = new int[stripes];
        int[] strided = new int[stripes];
        int[] random = new int[stripes];
        Random generator = new Random(42);
        for (int i = 0; i < samples; i++) {
            sequential[MultiThreadedMonitorSupport.stripeIndex(i)]++;
            strided[MultiThreadedMonitorSupport.stripeIndex(i * 64)]++;
            random[MultiThreadedMonitorSupport.stripeIndex(generator.nextInt())]++;
        }
        for (int[] histogram : new int[][]{sequential, strided, random}) {
            for (int count : histogram) {
                /* The expected count is 1000 per stripe. */
                assertTrue("uneven stripe count " + count, count > 700 && count < 1300);
            }
        }
    }

    /**
     * Two threads nest the locking of two fresh slot-less objects. The first thread locks an object
     * of stripe s and, inside it, one of stripe t. The second thread does the same with the stripes
     * in the opposite order. Every object is new, so each lock operation inflates a monitor through
     * the stripe locks. The pairs of the two threads are disjoint, so only a stripe lock held across
     * a user monitor acquisition could make the threads wait for each other forever.
     *
     * @throws InterruptedException if the test thread is interrupted
     */
    @Test
    public void oppositeStripeOrderDoesNotDeadlock() throws InterruptedException {
        int stripeS = 3;
        int stripeT = 40;
        int iterations = 5_000;
        CountDownLatch start = new CountDownLatch(1);
        int[] counts = new int[2];
        Thread forward = new Thread(() -> nestFreshPairs(start, stripeS, stripeT, counts, 0, iterations));
        Thread backward = new Thread(() -> nestFreshPairs(start, stripeT, stripeS, counts, 1, iterations));
        forward.start();
        backward.start();
        start.countDown();
        forward.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        backward.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        assertFalse("deadlock", forward.isAlive() || backward.isAlive());
        assertEquals(iterations, counts[0]);
        assertEquals(iterations, counts[1]);
    }

    /**
     * Repeatedly locks a fresh object of the outer stripe and, nested in it, a fresh object of the
     * inner stripe.
     *
     * @param start released when both threads may begin
     * @param outerStripe the stripe of the object that is locked first
     * @param innerStripe the stripe of the object that is locked inside the first one
     * @param counts the completed iterations of each thread
     * @param slot the index in counts for this thread
     * @param iterations the number of nested lock operations
     */
    private static void nestFreshPairs(CountDownLatch start, int outerStripe, int innerStripe, int[] counts, int slot, int iterations) {
        try {
            start.await();
        } catch (InterruptedException e) {
            return;
        }
        for (int i = 0; i < iterations; i++) {
            byte[] outer = arrayInStripe(-1, outerStripe);
            byte[] inner = arrayInStripe(-1, innerStripe);
            synchronized (outer) {
                synchronized (inner) {
                    counts[slot]++;
                }
            }
        }
    }
}
