/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.pltgot;

import java.lang.reflect.Method;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.function.CFunction;

import com.oracle.svm.core.ExplicitCallingConventionGuestValue;
import com.oracle.objectfile.ObjectFile;
import com.oracle.objectfile.SectionName;
import com.oracle.svm.core.graal.code.StubCallingConvention;
import com.oracle.svm.jvmci.shared.code.SubstrateCallingConventionKind;
import com.oracle.svm.jvmci.shared.meta.SharedMethod;
import com.oracle.svm.core.pltgot.MethodAddressResolutionPolicy;
import com.oracle.svm.core.pltgot.PLTGOTConfiguration;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.guest.staging.snippets.SubstrateForeignCallTarget;
import com.oracle.svm.hosted.meta.HostedMetaAccess;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.util.GuestAnnotationAccess;
import com.oracle.svm.util.GuestAccess;

import jdk.vm.ci.code.Register;
import jdk.vm.ci.code.RegisterConfig;

public abstract class HostedPLTGOTConfiguration extends PLTGOTConfiguration {
    public static final SectionName SVM_GOT_SECTION = new SectionName.ProgbitsSectionName("svm_got");

    protected MethodAddressResolutionSupport methodAddressResolutionSupport;
    private final GOTEntryAllocator gotEntryAllocator = new GOTEntryAllocator();

    private final PLTSupport pltSupport;
    private HostedMethod resolverHostedMethod;

    @SuppressWarnings("this-escape")
    public HostedPLTGOTConfiguration() {
        this.pltSupport = new PLTSupport(createArchSpecificPLTStubGenerator());
    }

    public static HostedPLTGOTConfiguration singleton() {
        return (HostedPLTGOTConfiguration) ImageSingletons.lookup(PLTGOTConfiguration.class);
    }

    /**
     * Tests whether the target's calling convention conflicts with PLT/GOT resolution on AMD64.
     * Methods which calling convention conflicts with PLT/GOT resolution can't be called through
     * this mechanism.
     */
    public static boolean conflictsWithPLTGOTCallingConvention(SharedMethod method) {
        ExplicitCallingConventionGuestValue ecc = ExplicitCallingConventionGuestValue.get(method);
        /*
         * Methods that use ForwardReturnValue calling convention can't be resolved with PLT/GOT
         * on AMD64 because AMD64MethodAddressResolutionDispatcher.resolveMethodAddress uses the
         * same calling convention, and we can't save the callers value of the `rax` register on
         * AMD64 without spilling it.
         */
        return Platform.includedIn(Platform.AMD64.class) && ecc != null && ecc.value().equals(SubstrateCallingConventionKind.ForwardReturnValue);
    }

    /**
     * The PLT/GOT calls use image heap base register to read GOT table and because of that those calls must not
     * and happen before image heap base register is initialized.
     * <p>
     * This method checks whether a {@code callee} is possibly called before image heap is initialized
     * by checking whether it contains annotations that methods that are used in early isolate initialisation
     * have, such as {@link com.oracle.svm.shared.Uninterruptible} or {@link SubstrateForeignCallTarget}.
     * <p>
     * A resolver can decide to redirect a callee containing such annotation through PLT/GOT for call-sites
     * that happen after the image heap has been initialized if they don't {@link #conflictsWithPLTGOTCallingConvention(SharedMethod)}.
    */
    public static boolean calledBeforeHeapBaseIsInitialized(SharedMethod callee) {
        // GR-74938 Refine this annotation heuristic using caller context and reachability analysis.
        if (GuestAnnotationAccess.isAnnotationPresent(callee, CEntryPoint.class)) {
            return true;
        }
        if (GuestAnnotationAccess.isAnnotationPresent(callee, CFunction.class)) {
            return true;
        }
        if (GuestAnnotationAccess.isAnnotationPresent(callee, StubCallingConvention.class)) {
            return true;
        }
        if (GuestAnnotationAccess.isAnnotationPresent(callee, GuestAccess.elements().Uninterruptible)) {
            return true;
        }
        if (GuestAnnotationAccess.isAnnotationPresent(callee, SubstrateForeignCallTarget.class)) {
            return true;
        }
        if (GuestAnnotationAccess.isAnnotationPresent(callee.getDeclaringClass(), GuestAccess.elements().InternalVMMethod)) {
            return true;
        }
        return false;
    }

    /**
     * A general check of whether a target method {@code callee} can be called via PLT/GOT
     * across all possible caller contexts.
     */
    public static boolean canCallViaPLTGOT(SharedMethod callee) {
        return !conflictsWithPLTGOTCallingConvention(callee) && !calledBeforeHeapBaseIsInitialized(callee);
    }

    public abstract Method getArchSpecificResolverAsMethod();

    public abstract Register getGOTPassingRegister(RegisterConfig registerConfig);

    public abstract PLTStubGenerator createArchSpecificPLTStubGenerator();

    public void initializeArchSpecificResolverMethod(HostedMetaAccess metaAccess) {
        assert resolverHostedMethod == null : "The field archSpecificResolverMethod can't be set twice.";
        resolverHostedMethod = metaAccess.lookupJavaMethod(getArchSpecificResolverAsMethod());
    }

    public void initializeMethodAddressResolutionSupport(MethodAddressResolutionSupport support) {
        if (methodAddressResolutionSupport != null) {
            throw UserError.abort("Cannot register method address resolver support %s: %s is already registered.",
                            support.getClass().getName(), methodAddressResolutionSupport.getClass().getName());
        }
        methodAddressResolutionSupport = support;
        methodAddressResolver = support.createMethodAddressResolver();
    }

    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public MethodAddressResolutionPolicy getMethodAddressResolutionPolicy() {
        return getMethodAddressResolutionSupport();
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public MethodAddressResolutionSupport getMethodAddressResolutionSupport() {
        assert methodAddressResolutionSupport != null : "Must call initializeMethodAddressResolutionSupport before calling getMethodAddressResolutionSupport";
        return methodAddressResolutionSupport;
    }

    public PLTSupport getPLTSupport() {
        return pltSupport;
    }

    public HostedMethod getArchSpecificResolverAsHostedMethod() {
        assert resolverHostedMethod != null : "Must initialize archSpecificResolverMethod before calling getArchSpecificResolverAsHostedMethod";
        return resolverHostedMethod;
    }

    public GOTEntryAllocator getGOTEntryAllocator() {
        return gotEntryAllocator;
    }

    @Override
    @Platforms(Platform.HOSTED_ONLY.class)
    public int getOrAddMethodGOTEntry(SharedMethod method) {
        return gotEntryAllocator.getOrAddMethodGOTEntry(method);
    }

    record GOTSectionExtent(long endOffset, long bufferSize) {
        static GOTSectionExtent forEntries(long entryCount, int entrySize, ObjectFile.Format format) {
            long endOffset = Math.multiplyExact(entryCount, entrySize);
            long bufferSize = endOffset;
            if (format == ObjectFile.Format.MACH_O && endOffset == 0) {
                assert HostedPLTGOTConfiguration.singleton().gotEntryAllocator.getGOT().length == 0 : "GOT table should be empty when padding GOT section size on Mach-O";
                /*
                 * Mach-O rejects symbols defined in zero-sized sections. Pad an empty section to
                 * one entry of the specified size without moving the section end symbol.
                 */
                bufferSize = entrySize;
            }
            return new GOTSectionExtent(endOffset, bufferSize);
        }
    }
}
