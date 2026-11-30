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

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import org.graalvm.nativeimage.Isolate;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;
import org.graalvm.word.PointerBase;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.IsolateListenerSupport.IsolateListener;
import com.oracle.svm.guest.staging.c.CGlobalData;
import com.oracle.svm.guest.staging.c.CGlobalDataFactory;
import com.oracle.svm.guest.staging.jdk.RuntimeSupport;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.shared.Uninterruptible;

/**
 * Lets only the first isolate of a process record a profile. The recorders keep their shared
 * counters and tables in global data of the process, so the counts of a later isolate would end up
 * in the profile of the first one. A later isolate therefore records nothing: its threads count into
 * their own blocks and tables, which are freed without being merged, it takes no stack samples and
 * writes no profile, and it warns once when it starts.
 */
public final class ProfileRecordingIsolate implements IsolateListener {

    /** The first isolate created in the process; set once and never cleared. */
    private static final CGlobalData<Pointer> RECORDING_ISOLATE = CGlobalDataFactory.createWord();

    /**
     * Whether this isolate records. True at build time, so that hosted code paths record; each
     * isolate sets it before its first thread attaches.
     */
    private static boolean records = true;

    @Override
    @Uninterruptible(reason = "Thread state not yet set up.")
    public void afterCreateIsolate(Isolate isolate) {
        PointerBase first = RECORDING_ISOLATE.get().compareAndSwapWord(0, Word.zero(), isolate, LocationIdentity.ANY_LOCATION);
        records = first.isNull();
    }

    /**
     * Whether this isolate records the profile.
     *
     * @return {@code false} only in an isolate that another isolate of the process preceded
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean records() {
        return records;
    }

    /** The isolate initialization hook that tells a later isolate that it is not profiled. */
    public static RuntimeSupport.Hook getInitializationHook() {
        return _ -> warnIfNotRecording();
    }

    private static void warnIfNotRecording() {
        if (!records) {
            Log.log().string("[PGO] warning: another isolate of this process records the profile, so this isolate is not profiled").newline();
        }
    }
}
