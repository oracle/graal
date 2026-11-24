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
package com.oracle.svm.core.graal.copying;

import static jdk.graal.compiler.core.common.spi.ForeignCallDescriptor.CallSideEffect.HAS_SIDE_EFFECT;

import org.graalvm.word.LocationIdentity;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.snippets.SnippetRuntime;
import com.oracle.svm.core.snippets.SnippetRuntime.SubstrateForeignCallDescriptor;
import com.oracle.svm.guest.staging.snippets.SubstrateForeignCallTarget;
import com.oracle.svm.shared.Uninterruptible;

import jdk.graal.compiler.core.common.spi.ForeignCallDescriptor;
import jdk.vm.ci.meta.JavaKind;

public final class RawMemCopyForeignCalls {
    private static final SubstrateForeignCallDescriptor COPY_PRIMITIVE_DISJOINT = findDescriptor("copyPrimitiveDisjoint");
    private static final SubstrateForeignCallDescriptor COPY_PRIMITIVE_CONJOINT = findDescriptor("copyPrimitiveConjoint");
    private static final SubstrateForeignCallDescriptor COPY_REFERENCES_DISJOINT = findDescriptor("copyReferencesDisjoint");
    private static final SubstrateForeignCallDescriptor COPY_REFERENCES_CONJOINT = findDescriptor("copyReferencesConjoint");

    public static final SubstrateForeignCallDescriptor[] FOREIGN_CALLS = new SubstrateForeignCallDescriptor[]{COPY_PRIMITIVE_DISJOINT, COPY_PRIMITIVE_CONJOINT, COPY_REFERENCES_DISJOINT,
                    COPY_REFERENCES_CONJOINT};

    private static SubstrateForeignCallDescriptor findDescriptor(String name) {
        return SnippetRuntime.findForeignCall(RawMemCopyForeignCalls.class, name, HAS_SIDE_EFFECT, LocationIdentity.any());
    }

    static ForeignCallDescriptor lookupPrimitiveRawMemCopyDescriptor(boolean disjoint, LocationIdentity killedLocation) {
        assert killedLocation != null && killedLocation.isAny();
        return disjoint ? COPY_PRIMITIVE_DISJOINT : COPY_PRIMITIVE_CONJOINT;
    }

    static ForeignCallDescriptor lookupRawObjectMemCopyDescriptor(boolean disjoint, LocationIdentity killedLocation) {
        assert killedLocation != null && killedLocation.isAny();
        return disjoint ? COPY_REFERENCES_DISJOINT : COPY_REFERENCES_CONJOINT;
    }

    @SubstrateForeignCallTarget(stubCallingConvention = false, fullyUninterruptible = true)
    @Uninterruptible(reason = "Raw memory reads and writes.")
    private static void copyPrimitiveDisjoint(Word sourceAddress, Word destinationAddress, Word size) {
        RawMemCopyNode.copyRawMemory(JavaKind.Byte, true, sourceAddress, destinationAddress, size);
    }

    @SubstrateForeignCallTarget(stubCallingConvention = false, fullyUninterruptible = true)
    @Uninterruptible(reason = "Raw memory reads and writes.")
    private static void copyPrimitiveConjoint(Word sourceAddress, Word destinationAddress, Word size) {
        RawMemCopyNode.copyRawMemory(JavaKind.Byte, false, sourceAddress, destinationAddress, size);
    }

    @SubstrateForeignCallTarget(stubCallingConvention = false, fullyUninterruptible = true)
    @Uninterruptible(reason = "Raw memory reads and writes.")
    private static void copyReferencesDisjoint(Object fromArray, long fromOffset, Object toArray, long toOffset, long size) {
        RawObjectMemCopyNode.copyRawObjects(true, fromArray, fromOffset, toArray, toOffset, size);
    }

    @SubstrateForeignCallTarget(stubCallingConvention = false, fullyUninterruptible = true)
    @Uninterruptible(reason = "Raw memory reads and writes.")
    private static void copyReferencesConjoint(Object fromArray, long fromOffset, Object toArray, long toOffset, long size) {
        RawObjectMemCopyNode.copyRawObjects(false, fromArray, fromOffset, toArray, toOffset, size);
    }
}
