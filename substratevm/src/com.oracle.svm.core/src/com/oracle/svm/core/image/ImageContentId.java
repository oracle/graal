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
package com.oracle.svm.core.image;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.guest.staging.c.CGlobalDataFactory;
import com.oracle.svm.shared.singletons.AutomaticallyRegisteredImageSingleton;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;

/**
 * An identifier that is computed from the contents of the image. Images with different contents
 * have different identifiers (except for hash collisions), and identical builds have the same
 * identifier. {@code SubstrateOptions#getImageBuildID()} is not sufficient for this, because it
 * depends only on the arguments of the build by default.
 */
@AutomaticallyRegisteredImageSingleton
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
@Platforms(Platform.HOSTED_ONLY.class)
public final class ImageContentId {
    private long id;

    /**
     * Returns the identifier as a word that is never zero. It is only available after the contents of
     * all sections are written, so use it with {@link CGlobalDataFactory#deferredBytes}.
     */
    public static byte[] getBytes() {
        long id = ImageSingletons.lookup(ImageContentId.class).id;
        VMError.guarantee(id != 0, "The contents of the image are not written yet");
        return ByteBuffer.allocate(Long.BYTES).order(ByteOrder.nativeOrder()).putLong(id).array();
    }

    /** Sets the identifier from the contents of the image sections. */
    public void initialize(byte[]... sections) {
        VMError.guarantee(id == 0, "The identifier is already computed");
        id = compute(sections);
    }

    static long compute(byte[]... sections) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (byte[] section : sections) {
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(section.length).array());
                digest.update(section);
            }
            long result = ByteBuffer.wrap(digest.digest()).getLong();
            return result == 0 ? 1 : result;
        } catch (NoSuchAlgorithmException e) {
            throw VMError.shouldNotReachHere(e);
        }
    }
}
