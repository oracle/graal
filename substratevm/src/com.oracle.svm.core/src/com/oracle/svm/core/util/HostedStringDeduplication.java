/*
 * Copyright (c) 2015, 2018, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.util;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.shared.singletons.AutomaticallyRegisteredImageSingleton;
import com.oracle.svm.core.jdk.strings.StringInternSupport;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.util.GuestAccess;

import jdk.graal.compiler.core.common.SuppressFBWarnings;
import jdk.vm.ci.meta.JavaConstant;

/**
 * Performs de-duplication of String without using {@link String#intern}. Calling
 * {@link String#intern} has negative side effects on the image size because all interned strings
 * must be maintained in an array in the image heap, see {@link StringInternSupport}.
 * <p>
 * {@code GR-82215} tracks migrating the remaining builder-string callers so this class only
 * deduplicates guest strings represented as {@link JavaConstant} values.
 */
@AutomaticallyRegisteredImageSingleton
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
@Platforms(Platform.HOSTED_ONLY.class)
public class HostedStringDeduplication {

    public static HostedStringDeduplication singleton() {
        return ImageSingletons.lookup(HostedStringDeduplication.class);
    }

    /**
     * This could really be a {@link Set} instead of a {@link Map}, but we rely on
     * {@link ConcurrentMap#putIfAbsent}. The key and value are always the same.
     */
    private final ConcurrentMap<String, String> deduplicatedStrings = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, JavaConstant> deduplicatedGuestStrings = new ConcurrentHashMap<>();

    HostedStringDeduplication() {
    }

    /**
     * De-duplicates the provided string.
     *
     * The handling of interned strings depends on the "unintern" parameter: if it is false, then no
     * de-duplication is performed and the interned string is returned; if it is true, then
     * de-duplication is performed on a non-interned copy of the string, i.e., the result is always
     * a non-interned string.
     */
    public String deduplicate(String s, boolean unintern) {
        if (s == null) {
            return null;
        }
        if (!unintern && isInternedString(s)) {
            /*
             * Do not process interned strings because the result might not be interned, i.e., the
             * de-duplication could "de-intern" the argument.
             */
            return s;
        }
        /*
         * Always use a copy with its own value array. The argument of the first caller can also be
         * reachable in other ways, and which caller comes first depends on the thread scheduling.
         */
        String result = deduplicatedStrings.computeIfAbsent(s, HostedStringDeduplication::copy);

        assert !isInternedString(result);
        return result;
    }

    /**
     * Returns a shared, non-interned guest string constant, or {@link JavaConstant#NULL_POINTER}
     * for a null input. Use the canonical builder string as the key so equal text is transferred
     * to the guest only once.
     */
    public JavaConstant deduplicateGuestString(String s) {
        if (s == null) {
            return JavaConstant.NULL_POINTER;
        }
        return deduplicatedGuestStrings.computeIfAbsent(deduplicate(s, true), text -> {
            GuestAccess access = GuestAccess.get();
            if (!access.isFullyIsolated()) {
                return access.getSnippetReflection().forObject(text);
            }
            /* Make a fresh guest String even if the transfer returns an interned one. */
            return access.invoke(access.elements.java_lang_String_init_String, null, access.asGuestString(text));
        });
    }

    /**
     * Returns true if the provided {@link String} is interned.
     */
    @SuppressFBWarnings(value = "ES", justification = "Reference equality check needed to detect intern status")
    public static boolean isInternedString(String str) {
        /*
         * Check if we have a string that is interned in the host VM.
         *
         * We cannot just check that "str.intern() == str": if the string was not interned before,
         * then intern() returns the original object and the comparison will succeed. Instead we
         * first make a copy of the string and intern that. If the result of interning the copy
         * returns the original String, then the original String was interned before this.
         *
         * Calling intern during image generation has a side effect on the hosting HotSpot VM: the
         * string is put into the string intern table. But it does not have a side effect on the
         * generated image: We do not put all strings that are interned by HotSpot into the image
         * heap. We cannot even do that, because that would require access to HotSpot's internal
         * string table. As long as the interned string is not reachable otherwise, there is no
         * problem.
         */
        return copy(str).intern() == str;
    }

    /**
     * Returns a new string that does not share its value array with the argument. If the string is
     * not interned yet, {@link #isInternedString} adds the copy to the string table of the image
     * builder. Such a string can end up in the image heap later.
     */
    private static String copy(String str) {
        return new String(str.toCharArray());
    }
}
