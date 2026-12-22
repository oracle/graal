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
package pgoworkload;

import java.util.concurrent.TimeUnit;

import org.graalvm.nativeimage.Threading;

/**
 * The workload of the recurring-callback check of the PGO gate. The first argument is what the
 * image must do, {@code supported} or {@code unsupported}: an instrumented image supports
 * recurring callbacks only for its stack sampler. The workload fails, with an exit code other than
 * 0 and a stack trace, when registering a callback does not behave as the argument says. It also
 * prints the outcome, which the gate task compares as a second check.
 */
public final class RecurringCallbackWorkload {
    @SuppressWarnings("deprecation")
    public static void main(String[] args) {
        boolean expectSupported = args[0].equals("supported");
        boolean supported;
        try {
            Threading.registerRecurringCallback(10, TimeUnit.MILLISECONDS, _ -> {
            });
            Threading.registerRecurringCallback(10, TimeUnit.MILLISECONDS, null);
            supported = true;
        } catch (UnsupportedOperationException e) {
            supported = false;
        }
        System.out.println("recurring callbacks: " + (supported ? "supported" : "unsupported"));
        if (supported != expectSupported) {
            throw new AssertionError("expected recurring callbacks to be " + args[0] + " in this image");
        }
    }
}
