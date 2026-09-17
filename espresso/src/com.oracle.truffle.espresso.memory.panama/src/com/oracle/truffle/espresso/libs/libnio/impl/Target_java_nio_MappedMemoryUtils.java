/*
 * Copyright (c) 2020, 2021, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.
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
package com.oracle.truffle.espresso.libs.libnio.impl;

import java.io.FileDescriptor;
import java.io.IOException;
import java.lang.foreign.MemorySegment;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.espresso.ffi.memory.GuestMemoryMap;
import com.oracle.truffle.espresso.io.Throw;
import com.oracle.truffle.espresso.libs.libnio.LibNio;
import com.oracle.truffle.espresso.runtime.EspressoContext;
import com.oracle.truffle.espresso.runtime.staticobject.StaticObject;
import com.oracle.truffle.espresso.substitutions.EspressoSubstitutions;
import com.oracle.truffle.espresso.substitutions.Inject;
import com.oracle.truffle.espresso.substitutions.JavaType;
import com.oracle.truffle.espresso.substitutions.Substitution;
import com.oracle.truffle.espresso.substitutions.Throws;

@EspressoSubstitutions(group = LibNio.class)
public final class Target_java_nio_MappedMemoryUtils {

    @Substitution
    @TruffleBoundary
    public static boolean isLoaded0(long address, long length, @SuppressWarnings("unused") long pageCount, @Inject EspressoContext ctx) {
        MemorySegment segment = getSegmentOrNull(address, length, ctx);
        if (segment != null) {
            return segment.isLoaded();
        }
        // edge case for fallback memory allocations
        return false;
    }

    @Substitution
    @TruffleBoundary
    public static void load0(long address, long length, @Inject EspressoContext ctx) {
        MemorySegment segment = getSegmentOrNull(address, length, ctx);
        if (segment != null) {
            segment.load();
        }
        // nop for fallback memory allocations
    }

    @Substitution
    @TruffleBoundary
    public static void unload0(long address, long length, @Inject EspressoContext ctx) {
        MemorySegment segment = getSegmentOrNull(address, length, ctx);
        if (segment != null) {
            segment.unload();
        }
        // nop for fallback memory allocations
    }

    @Substitution
    @TruffleBoundary
    @Throws(IOException.class)
    public static void force0(@SuppressWarnings("unused") @JavaType(FileDescriptor.class) StaticObject fd,
                    long address, long length, @Inject EspressoContext ctx) {
        MemorySegment segment = getSegmentOrNull(address, length, ctx);
        if (segment != null) {
            segment.force();
        }
        // nop for fallback memory allocations
    }

    @Substitution
    public static void registerNatives() {
        // nop
    }

    /**
     * Returns a memory segment view of the mapped guest address range,
     * or {@code null} if the mapping uses a fallback memory allocation.
     * Throws a guest IllegalArgumentException if the range is not mapped.
     */
    @TruffleBoundary
    public static MemorySegment getSegmentOrNull(long address, long length, EspressoContext ctx) {
        GuestMemoryMap guestMemoryMap = ctx.getLibsState().getGuestMemoryMap(address, length);
        if (guestMemoryMap == null) {
            throw Throw.throwIllegalArgumentException("Address and length must refer to a mappedMemory region!", ctx);
        }
        if (guestMemoryMap.isFallback()) {
            return null;
        }

        MemorySegment registeredSeg = guestMemoryMap.asGuestView(MemorySegment.class);
        return registeredSeg.asSlice(address - guestMemoryMap.getGuestAddress(), length);
    }
}
