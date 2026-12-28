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

package com.oracle.svm.test.junit.nativeimage.jfr;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.jfr.utils.JfrRandom;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/** Checks that random number generators in the image heap do not contain a seed. */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.jfr.TestJfrRandom$TestFeature")
public class TestJfrRandom extends AbstractJfrTest {

    static final class BuildTimeRandom {
        static final JfrRandom RANDOM = new JfrRandom();
    }

    public static class TestFeature implements Feature {
        @Override
        public void beforeAnalysis(BeforeAnalysisAccess access) {
            RuntimeClassInitialization.initializeAtBuildTime(BuildTimeRandom.class);
        }

        @Override
        public void afterAnalysis(AfterAnalysisAccess access) {
            Assert.assertEquals(Long.valueOf(0), ReflectionUtil.readField(JfrRandom.class, "random", BuildTimeRandom.RANDOM));
        }
    }

    @Test
    public void test() {
        double first = BuildTimeRandom.RANDOM.nextUniform();
        double second = BuildTimeRandom.RANDOM.nextUniform();
        assertTrue(first >= 0 && first < 1);
        assertTrue(second >= 0 && second < 1);
        assertNotEquals(first, second, 0);

        boolean allEqual = true;
        double other = new JfrRandom().nextUniform();
        for (int i = 0; i < 100; i++) {
            allEqual &= new JfrRandom().nextUniform() == other;
        }
        assertFalse(allEqual);
    }
}
