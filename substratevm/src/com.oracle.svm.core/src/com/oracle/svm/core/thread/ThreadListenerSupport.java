/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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

import java.util.Arrays;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.core.imagelayer.LayeredFoldResolver;
import com.oracle.svm.guest.staging.core.thread.ThreadListener;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.singletons.AutomaticallyRegisteredImageSingleton;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.SingleLayer;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredInstallationKind.InitialLayerOnly;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.api.replacements.Fold;

@AutomaticallyRegisteredImageSingleton
@SingletonTraits(access = AllAccess.class, layeredCallbacks = SingleLayer.class, layeredInstallationKind = InitialLayerOnly.class)
public class ThreadListenerSupport {
    private ThreadListener[] listeners;
    /** Whether {@link #registerFirst} was called, which is allowed once. */
    @Platforms(Platform.HOSTED_ONLY.class) private boolean hasFirstListener;

    @Platforms(Platform.HOSTED_ONLY.class)
    public ThreadListenerSupport() {
        listeners = new ThreadListener[0];
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public synchronized void register(ThreadListener listener) {
        assert listener != null;
        int oldLength = listeners.length;
        // We expect a very small number of listeners, so only increase the size by 1.
        listeners = Arrays.copyOf(listeners, oldLength + 1);
        listeners[oldLength] = listener;
    }

    /**
     * Registers a listener that is called before every listener registered so far, and before every
     * listener registered later, for the callbacks that run in registration order (such as
     * {@link ThreadListener#afterThreadAttach}); the callbacks that run in reverse order call it
     * last. Use it for a listener whose per-thread state instrumented code reads without checking
     * that it exists, such as the PGO counter block: no other listener's callback can then run
     * instrumented code before the state is set up. Listeners are called in an array order without
     * any check, so this is the only way to have that order guaranteed.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    public synchronized void registerFirst(ThreadListener listener) {
        assert listener != null;
        /* A second listener registered first would run before the first one, which relies on running first. */
        VMError.guarantee(!hasFirstListener, "Only one thread listener can be registered first");
        hasFirstListener = true;
        ThreadListener[] newListeners = new ThreadListener[listeners.length + 1];
        newListeners[0] = listener;
        System.arraycopy(listeners, 0, newListeners, 1, listeners.length);
        listeners = newListeners;
    }

    @Fold(resolver = LayeredFoldResolver.InitialLayer.class)
    public static ThreadListenerSupport get() {
        return ImageSingletons.lookup(ThreadListenerSupport.class);
    }

    @Uninterruptible(reason = "Force that all listeners are uninterruptible.")
    public void afterThreadAttach(IsolateThread isolateThread) {
        for (ThreadListener listener : listeners) {
            listener.afterThreadAttach(isolateThread);
        }
    }

    @Uninterruptible(reason = "Force that all listeners are uninterruptible.")
    public void afterThreadStart(IsolateThread isolateThread, Thread javaThread) {
        for (ThreadListener listener : listeners) {
            listener.afterThreadStart(isolateThread, javaThread);
        }
    }

    public void beforeThreadRun() {
        for (ThreadListener listener : listeners) {
            listener.beforeThreadRun();
        }
    }

    @Uninterruptible(reason = "Force that all listeners are uninterruptible.")
    public void afterThreadRun() {
        for (int i = listeners.length - 1; i >= 0; i--) {
            try {
                listeners[i].afterThreadRun();
            } catch (Throwable e) {
                throw VMError.shouldNotReachHere(e);
            }
        }
    }

    @Uninterruptible(reason = "Force that all listeners are uninterruptible.")
    public void afterThreadExit(IsolateThread isolateThread, Thread javaThread) {
        for (int i = listeners.length - 1; i >= 0; i--) {
            try {
                listeners[i].afterThreadExit(isolateThread, javaThread);
            } catch (Throwable e) {
                throw VMError.shouldNotReachHere(e);
            }
        }
    }

    @Uninterruptible(reason = "Force that all listeners are uninterruptible.")
    public void beforeThreadDetach(IsolateThread isolateThread) {
        for (int i = listeners.length - 1; i >= 0; i--) {
            try {
                listeners[i].beforeThreadDetach(isolateThread);
            } catch (Throwable e) {
                throw VMError.shouldNotReachHere(e);
            }
        }
    }
}
