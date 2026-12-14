/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.guest.staging.core.locks;

import java.util.Comparator;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.guest.staging.util.AbstractImageHeapList;
import com.oracle.svm.guest.staging.util.ImageHeapList;
import com.oracle.svm.shared.BuilderInvoked;
import com.oracle.svm.shared.imagelayer.LayeredGuestFoldResolver;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.meta.GuestFold;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.SingleLayer;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredInstallationKind.InitialLayerOnly;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;

/**
 * Registry and lifecycle owner for VM-level locking primitives that are reachable in an image.
 * <p>
 * During image build, {@link VMMutex}, {@link VMCondition}, and {@link VMSemaphore} objects are
 * created as hosted placeholders. Those placeholders are then replaced with runtime implementations
 * that are backed by platform-specific state.
 */
@SingletonTraits(access = AllAccess.class, layeredCallbacks = SingleLayer.class, layeredInstallationKind = InitialLayerOnly.class)
public final class VMLockSupport {
    /** All mutexes, so that we can initialize them at run time when the VM starts. */
    private final AbstractImageHeapList<VMMutex> mutexes = ImageHeapList.create(VMMutex.class, Comparator.comparing(VMMutex::getName));
    /** All conditions, so that we can initialize them at run time when the VM starts. */
    private final AbstractImageHeapList<VMCondition> conditions = ImageHeapList.create(VMCondition.class, Comparator.comparing(VMCondition::getName));
    /** All semaphores, so that we can initialize them at run time when the VM starts. */
    private final AbstractImageHeapList<VMSemaphore> semaphores = ImageHeapList.create(VMSemaphore.class, Comparator.comparing(VMSemaphore::getName));

    /** Creates the guest-owned registry before analysis starts. */
    @Platforms(Platform.HOSTED_ONLY.class)
    public VMLockSupport() {
    }

    /** Returns the guest-owned VM lock registry. */
    @GuestFold(resolver = LayeredGuestFoldResolver.INITIAL_LAYER)
    public static VMLockSupport singleton() {
        return ImageSingletons.lookup(VMLockSupport.class);
    }

    /** Creates the runtime mutex that replaces {@code source}. */
    @BuilderInvoked
    @Platforms(Platform.HOSTED_ONLY.class)
    public static VMMutex createRuntimeMutex(VMMutex source) {
        return new RuntimeVMMutex(source.getName());
    }

    /** Creates the replacement for {@code source} using {@code runtimeMutex}. */
    @BuilderInvoked
    @Platforms(Platform.HOSTED_ONLY.class)
    public static VMCondition createRuntimeCondition(VMCondition source, VMMutex runtimeMutex) {
        return new RuntimeVMCondition((RuntimeVMMutex) runtimeMutex, source.getName());
    }

    /** Creates the runtime semaphore that replaces {@code source}. */
    @BuilderInvoked
    @Platforms(Platform.HOSTED_ONLY.class)
    public static VMSemaphore createRuntimeSemaphore(VMSemaphore source) {
        return new RuntimeVMSemaphore(source.getName());
    }

    @BuilderInvoked
    @Platforms(Platform.HOSTED_ONLY.class)
    public void registerRuntimeMutex(VMMutex mutex) {
        mutexes.add(mutex);
    }

    @BuilderInvoked
    @Platforms(Platform.HOSTED_ONLY.class)
    public void registerRuntimeCondition(VMCondition condition) {
        conditions.add(condition);
    }

    @BuilderInvoked
    @Platforms(Platform.HOSTED_ONLY.class)
    public void registerRuntimeSemaphore(VMSemaphore semaphore) {
        semaphores.add(semaphore);
    }

    /**
     * Initializes all {@link VMMutex}, {@link VMCondition}, and {@link VMSemaphore} objects.
     *
     * @return {@code true} if the initialization was successful, {@code false} if an error
     *         occurred.
     */
    @Uninterruptible(reason = "Too early for safepoints.")
    public boolean initialize() {
        for (int i = 0; i < mutexes.size(); i++) {
            if (mutexes.get(i).initialize() != 0) {
                return false;
            }
        }
        for (int i = 0; i < conditions.size(); i++) {
            if (conditions.get(i).initialize() != 0) {
                return false;
            }
        }
        for (int i = 0; i < semaphores.size(); i++) {
            if (semaphores.get(i).initialize() != 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Destroys all {@link VMMutex}, {@link VMCondition}, and {@link VMSemaphore} objects.
     */
    @Uninterruptible(reason = "The isolate teardown is in progress.")
    public void destroy() {
        for (int i = 0; i < semaphores.size(); i++) {
            int code = semaphores.get(i).destroy();
            VMError.guarantee(code == 0, "VMSemaphore.destroy() failed.");
        }
        for (int i = 0; i < conditions.size(); i++) {
            int code = conditions.get(i).destroy();
            VMError.guarantee(code == 0, "VMCondition.destroy() failed.");
        }
        for (int i = 0; i < mutexes.size(); i++) {
            int code = mutexes.get(i).destroy();
            VMError.guarantee(code == 0, "VMMutex.destroy() failed.");
        }
    }

    /** Prints the runtime mutex ownership state without allocating. */
    @RestrictHeapAccess(access = RestrictHeapAccess.Access.NO_ALLOCATION, reason = "Must not allocate while printing diagnostics.")
    public void printDiagnostics(Log log) {
        log.string("VM mutexes:").indent(true);
        for (int i = 0; i < mutexes.size(); i++) {
            VMMutex mutex = mutexes.get(i);
            IsolateThread owner = mutex.owner;
            log.string("mutex \"").string(mutex.getName()).string("\" ");
            if (owner.isNull()) {
                log.string("is unlocked.");
            } else {
                log.string("is locked by ");
                if (owner.equal(VMMutex.UNSPECIFIED_OWNER)) {
                    log.string("an unspecified thread.");
                } else {
                    log.string("thread ").zhex(owner);
                }
            }
            log.newline();
        }
        log.indent(false);
    }
}
