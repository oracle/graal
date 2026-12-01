/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.polyglot.isolate;

import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.c.function.InvokeCFunctionPointer;
import org.graalvm.word.WordFactory;

final class PanamaIsolatePlatform implements PolyglotIsolateGuestSupport.Platform {

    private final long hostIsolate;
    private final long getCurrentHostThreadAddress;
    private final long detachHostThreadAddress;

    PanamaIsolatePlatform(PolyglotHostServices polyglotHostServices) {
        this.hostIsolate = polyglotHostServices.getHostIsolate();
        this.getCurrentHostThreadAddress = hostIsolate == 0L ? 0L : polyglotHostServices.getCurrentHostThreadAddress();
        this.detachHostThreadAddress = hostIsolate == 0L ? 0L : polyglotHostServices.getDetachHostThreadAddress();
        if (hostIsolate != 0L && (getCurrentHostThreadAddress == 0L || detachHostThreadAddress == 0L)) {
            throw new IllegalStateException("Missing host thread entry points.");
        }
    }

    @Override
    public boolean isCurrentThreadAttached() {
        return hostIsolate == 0L || getCurrentHostThread(hostIsolate) != 0L;
    }

    @Override
    public boolean attachCurrentThread() {
        // The first FFM upcall attaches the thread if necessary.
        return hostIsolate == 0L || getCurrentHostThread(hostIsolate) == 0L;
    }

    /**
     * Explicitly detaches an owned native-image host attachment using the {@link HostIsolate} C entry
     * points. HotSpot performs thread-termination cleanup automatically. See {@link HostIsolate} for
     * why Native Image needs this workaround.
     */
    @Override
    public void detachCurrentThread(boolean detachFromHost) {
        if (detachFromHost && hostIsolate != 0L) {
            long isolateThread = getCurrentHostThread(hostIsolate);
            if (isolateThread != 0L) {
                detachHostThread(isolateThread);
            }
        }
    }

    private long getCurrentHostThread(long isolate) {
        GetCurrentHostThread function = WordFactory.pointer(getCurrentHostThreadAddress);
        return function.invoke(isolate);
    }

    private void detachHostThread(long isolateThread) {
        DetachHostThread function = WordFactory.pointer(detachHostThreadAddress);
        int result = function.invoke(isolateThread);
        if (result != 0) {
            throw new IllegalStateException("Failed to detach thread from host isolate: " + result);
        }
    }

    private interface GetCurrentHostThread extends CFunctionPointer {
        @InvokeCFunctionPointer
        long invoke(long isolate);
    }

    private interface DetachHostThread extends CFunctionPointer {
        @InvokeCFunctionPointer
        int invoke(long isolateThread);
    }
}
