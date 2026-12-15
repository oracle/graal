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
package org.graalvm.nativebridge.processor.test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongBinaryOperator;

import org.graalvm.nativebridge.BinaryMarshaller;
import org.graalvm.nativebridge.Isolate;
import org.graalvm.nativebridge.MarshallerConfig;
import org.graalvm.nativebridge.MarshallingBuffers;
import org.graalvm.nativebridge.NativeIsolate;
import org.graalvm.nativebridge.NativeIsolateConfig;
import org.graalvm.nativebridge.NativePeer;
import org.graalvm.nativebridge.PanamaIsolateAccess;
import org.graalvm.nativebridge.PanamaNativeIsolate;
import org.graalvm.nativebridge.PanamaNativeIsolateConfig;
import org.graalvm.nativebridge.PanamaNativeIsolateThread;
import org.graalvm.nativebridge.PanamaNativePeer;
import org.graalvm.nativebridge.Peer;
import org.junit.Assert;
import org.junit.Test;

public class PeerTest {

    private static final AtomicLong NEXT_ISOLATE_ID = new AtomicLong(Long.MIN_VALUE);
    private static final long HANDLE = 42L;
    private static final long ISOLATE_THREAD = 1L;

    @Test
    public void testJNIPeer() {
        verifyPeer(false, false);
        verifyPeer(false, true);
    }

    @Test
    public void testPanamaPeer() {
        verifyPeer(true, false);
        verifyPeer(true, true);
    }

    @Test
    public void testRegistryGrowthAndRemoval() {
        NativeIsolate[] isolates = new NativeIsolate[32];
        try {
            for (int i = 0; i < isolates.length; i++) {
                isolates[i] = createMockIsolate(false, new AtomicInteger());
            }
            for (int i = 0; i < isolates.length; i += 2) {
                long id = isolates[i].getIsolateId();
                Assert.assertTrue(isolates[i].shutdown());
                isolates[i] = null;
                Assert.assertThrows(IllegalStateException.class, () -> NativeIsolate.get(id));
            }
            for (int i = 1; i < isolates.length; i += 2) {
                assertRegistered(isolates[i]);
            }
        } finally {
            for (NativeIsolate isolate : isolates) {
                if (isolate != null) {
                    isolate.shutdown();
                }
            }
        }
    }

    @Test
    @SuppressWarnings("unused")
    public void testRegistryAddressReuse() {
        long id = NEXT_ISOLATE_ID.getAndIncrement();
        NativeIsolateConfig config = NativeIsolateConfig.newBuilder(Path.of("unused-peer-test-library")).build();
        NativeIsolate[] replacement = new NativeIsolate[1];
        LongBinaryOperator tearDown = (address, thread) -> {
            // Reuse the address before the old isolate finishes unregistering itself.
            replacement[0] = NativeIsolate.create(address, config, a -> ISOLATE_THREAD, t -> 0L, (a, t) -> 0L, (t, h) -> 0L);
            return 0L;
        };
        NativeIsolate original = NativeIsolate.create(id, config, a -> ISOLATE_THREAD, t -> 0L, tearDown, (t, h) -> 0L);
        try {
            Assert.assertThrows(IllegalStateException.class, () -> NativeIsolate.create(id, config, a -> ISOLATE_THREAD, t -> 0L, tearDown, (t, h) -> 0L));
            assertRegistered(original);
            Assert.assertTrue(original.shutdown());
            assertRegistered(replacement[0]);
        } finally {
            original.shutdown();
            if (replacement[0] != null) {
                replacement[0].shutdown();
            }
        }
    }

    private static void assertRegistered(NativeIsolate isolate) {
        var thread = isolate.enter();
        try {
            Assert.assertSame(isolate, NativeIsolate.get(isolate.getIsolateId()));
        } finally {
            thread.leave();
        }
    }

    @Test
    public void testOverlappingMarshallingBuffers() {
        PanamaNativeIsolate isolate = (PanamaNativeIsolate) createMockIsolate(true, new AtomicInteger());
        MarshallingBuffers cached;
        try {
            PanamaNativeIsolateThread thread = isolate.enter();
            try {
                cached = thread.acquireMarshallingBuffers();
                try {
                    cached.getMarshallingBuffer().set(ValueLayout.JAVA_BYTE, 0, (byte) 42);
                    cached.getMarshallingResultLength().set(ValueLayout.JAVA_INT, 0, 1234);
                    for (int i = 0; i < 2; i++) {
                        MarshallingBuffers nested = thread.acquireMarshallingBuffers();
                        try {
                            nested.getMarshallingBuffer().set(ValueLayout.JAVA_BYTE, 0, (byte) 0);
                            nested.getMarshallingResultLength().set(ValueLayout.JAVA_INT, 0, 0);
                        } finally {
                            thread.releaseMarshallingBuffers(nested);
                        }
                        Assert.assertFalse(nested.getMarshallingBuffer().scope().isAlive());
                        Assert.assertFalse(nested.getMarshallingResultLength().scope().isAlive());
                    }
                    Assert.assertEquals(42, cached.getMarshallingBuffer().get(ValueLayout.JAVA_BYTE, 0));
                    Assert.assertEquals(1234, cached.getMarshallingResultLength().get(ValueLayout.JAVA_INT, 0));
                } finally {
                    thread.releaseMarshallingBuffers(cached);
                }
                MarshallingBuffers reused = thread.acquireMarshallingBuffers();
                try {
                    Assert.assertSame(cached, reused);
                } finally {
                    thread.releaseMarshallingBuffers(reused);
                }
            } finally {
                thread.leave();
            }
        } finally {
            Assert.assertTrue(isolate.shutdown());
        }
        Assert.assertFalse(cached.getMarshallingBuffer().scope().isAlive());
    }

    @Test
    public void testJNIFactoryRejectsPanamaIsolate() {
        AtomicInteger releases = new AtomicInteger();
        NativeIsolate isolate = createMockIsolate(true, releases);
        try {
            Assert.assertThrows(IllegalArgumentException.class, () -> Peer.create(isolate, HANDLE));
            Assert.assertEquals(0, releases.get());
        } finally {
            Assert.assertTrue(isolate.shutdown());
        }
    }

    private static void verifyPeer(boolean panama, boolean genericFactory) {
        AtomicInteger releases = new AtomicInteger();
        NativeIsolate isolate = createMockIsolate(panama, releases);
        try {
            Peer peer;
            if (genericFactory) {
                peer = Peer.create((Isolate<?>) isolate, HANDLE);
            } else if (panama) {
                PanamaNativePeer panamaPeer = Peer.create((PanamaNativeIsolate) isolate, HANDLE);
                peer = panamaPeer;
            } else {
                NativePeer nativePeer = Peer.create(isolate, HANDLE);
                peer = nativePeer;
            }
            Assert.assertEquals(panama ? PanamaNativePeer.class : NativePeer.class, peer.getClass());
            Assert.assertSame(isolate, peer.getIsolate());
            Assert.assertEquals(HANDLE, peer.getHandle());
            Assert.assertEquals(0, releases.get());
            peer.release();
            Assert.assertEquals(1, releases.get());
            peer.release();
            Assert.assertEquals(1, releases.get());
        } finally {
            Assert.assertTrue(isolate.shutdown());
        }
    }

    @SuppressWarnings("unused")
    private static NativeIsolate createMockIsolate(boolean panama, AtomicInteger releases) {
        Path libraryPath = Path.of("unused-peer-test-library");
        NativeIsolateConfig config;
        if (panama) {
            config = PanamaNativeIsolateConfig.newBuilder(libraryPath).build();
        } else {
            config = NativeIsolateConfig.newBuilder(libraryPath).build();
        }
        long isolateId = NEXT_ISOLATE_ID.getAndIncrement();
        LongBinaryOperator release = (thread, handle) -> {
            Assert.assertEquals(ISOLATE_THREAD, thread);
            Assert.assertEquals(HANDLE, handle);
            releases.incrementAndGet();
            return 0L;
        };
        if (panama) {
            BinaryMarshaller<Throwable> throwableMarshaller = MarshallerConfig.newBuilder().build().lookupMarshaller(Throwable.class);
            // Peer operations use the release callback, not the native entry points.
            return PanamaNativeIsolate.create(isolateId, config, throwableMarshaller, id -> ISOLATE_THREAD, thread -> 0L, (id, thread) -> 0L, release,
                            isolate -> new PanamaIsolateAccess(isolate, Arena.global(), name -> Optional.of(MemorySegment.NULL), serviceId -> {
                                throw new AssertionError("Unexpected service lookup");
                            }, throwableMarshaller));
        } else {
            return NativeIsolate.create(isolateId, config, id -> ISOLATE_THREAD, thread -> 0L, (id, thread) -> 0L, release);
        }
    }
}
