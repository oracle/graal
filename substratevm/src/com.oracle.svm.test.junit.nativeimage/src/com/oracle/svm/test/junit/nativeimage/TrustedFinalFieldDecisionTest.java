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

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

import org.graalvm.nativeimage.hosted.Feature;
import org.junit.Test;

import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.svm.hosted.FeatureImpl.BeforeAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeCompilationAccessImpl;

import jdk.vm.ci.meta.ResolvedJavaField;

/**
 * Checks, at image build time, which fields {@code SharedConstantFieldProvider.isTrustedFinal}
 * reports as trusted: a final instance field that is written only in the constructor of its
 * declaring class is trusted, and a field that is not final, or that is also written by a path other
 * than the constructor, is not. The expectations assume the default
 * {@code -H:+TrustFinalInstanceFields}; with {@code -H:-TrustFinalInstanceFields} the first two
 * checks fail, so the image build fails. The decisions are read from the constant field provider the
 * compiler uses, in {@code Feature.beforeCompilation}, so a mismatch fails the image build with the
 * field name in the message. The JUnit method only confirms that the checks ran.
 */
public class TrustedFinalFieldDecisionTest {

    /** Final field of a primitive kind, written only in the constructor. */
    static final class ConstructorOnlyPrimitive {
        final int value;

        ConstructorOnlyPrimitive(int value) {
            this.value = value;
        }
    }

    /** Final field of an object kind, written only in the constructor. */
    static final class ConstructorOnlyObject {
        final Object value;

        ConstructorOnlyObject(Object value) {
            this.value = value;
        }
    }

    /** Field that is not final, written in the constructor. */
    static final class NotFinal {
        int value;

        NotFinal(int value) {
            this.value = value;
        }
    }

    /** Final field that the Feature registers as unsafe-accessed, like reflection or Unsafe do. */
    static final class UnsafeAccessed {
        final int value;

        UnsafeAccessed(int value) {
            this.value = value;
        }
    }

    /** Final field that the Feature registers as written without a bytecode position, like JNI. */
    static final class WrittenWithoutPosition {
        final int value;

        WrittenWithoutPosition(int value) {
            this.value = value;
        }
    }

    public static class TestFeature implements Feature {
        @Override
        public void beforeAnalysis(BeforeAnalysisAccess access) {
            BeforeAnalysisAccessImpl impl = (BeforeAnalysisAccessImpl) access;
            try {
                impl.registerAsUnsafeAccessed(UnsafeAccessed.class.getDeclaredField("value"));
                AnalysisField noPosition = impl.getMetaAccess().lookupJavaField(WrittenWithoutPosition.class.getDeclaredField("value"));
                noPosition.registerAsWritten("TrustedFinalFieldDecisionTest: write without a bytecode position");
            } catch (NoSuchFieldException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        public void beforeCompilation(BeforeCompilationAccess access) {
            BeforeCompilationAccessImpl impl = (BeforeCompilationAccessImpl) access;
            var provider = impl.getProviders().getConstantFieldProvider();
            Map<String, Boolean> expected = new LinkedHashMap<>();
            expected.put("ConstructorOnlyPrimitive", true);
            expected.put("ConstructorOnlyObject", true);
            expected.put("NotFinal", false);
            expected.put("UnsafeAccessed", false);
            expected.put("WrittenWithoutPosition", false);
            for (Map.Entry<String, Boolean> entry : expected.entrySet()) {
                ResolvedJavaField field = lookup(impl, entry.getKey());
                if (provider.isTrustedFinal(null, field) != entry.getValue()) {
                    throw new AssertionError("isTrustedFinal(" + field.format("%H.%n") + ") should be " + entry.getValue());
                }
            }
        }

        private static ResolvedJavaField lookup(BeforeCompilationAccessImpl impl, String className) {
            try {
                Field reflected = Class.forName(TrustedFinalFieldDecisionTest.class.getName() + "$" + className).getDeclaredField("value");
                ResolvedJavaField field = impl.getMetaAccess().lookupJavaField(reflected);
                if (field == null) {
                    throw new AssertionError(className + ".value is not in the image universe");
                }
                return field;
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
    }

    /**
     * Reads every checked field, so that each is reachable and present in the image. The values only
     * show that the classes work at run time; the decisions themselves are checked at build time.
     */
    @Test
    public void decisionsWereCheckedAtBuildTime() {
        assertEquals(1, new ConstructorOnlyPrimitive(1).value);
        assertEquals("a", new ConstructorOnlyObject("a").value);
        assertEquals(3, new NotFinal(3).value);
        assertEquals(4, new UnsafeAccessed(4).value);
        assertEquals(5, new WrittenWithoutPosition(5).value);
    }
}
