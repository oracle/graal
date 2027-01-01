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
package com.oracle.svm.test.junit.nativeimage;

import java.util.UUID;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Tests that the {@code native-image} driver does not replace an image build ID that is set
 * explicitly.
 */
@NativeImageBuildArgs("-H:ImageBuildID=" + ImageBuildIDTest.IMAGE_BUILD_ID)
public class ImageBuildIDTest {

    static final String IMAGE_BUILD_ID = "123e4567-e89b-12d3-a456-426614174000";

    @Test
    public void testExplicitValue() {
        Assert.assertEquals(UUID.fromString(IMAGE_BUILD_ID), SubstrateOptions.getImageBuildID());
    }
}
