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

import java.util.ArrayList;
import java.util.List;

import org.graalvm.nativeimage.hosted.Feature;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.FeatureImpl.BeforeAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeCompilationAccessImpl;
import com.oracle.svm.hosted.meta.HostedMetaAccess;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.test.api.NativeImageBuildArgs;

/**
 * Checks that only types that can be the receiver of a call contribute to the implementations of a
 * method. A type that is known to the static analysis but never instantiated must not add an
 * implementation, because the analysis can create such types incidentally.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.MethodImplementationsTest$TestFeature")
public class MethodImplementationsTest {

    public static class TestFeature implements Feature {
        @Override
        public void beforeAnalysis(BeforeAnalysisAccess a) {
            /* Only creates the type, does not make it reachable. */
            ((BeforeAnalysisAccessImpl) a).getMetaAccess().lookupJavaType(MethodImplementationsTypes.NeverInstantiated.class);
        }

        @Override
        public void beforeCompilation(BeforeCompilationAccess a) {
            HostedMetaAccess metaAccess = ((BeforeCompilationAccessImpl) a).getMetaAccess();
            Assert.assertEquals("Without an unused type", List.of(MethodImplementationsTypes.UsedWithoutUnusedType.class),
                            implementationClasses(metaAccess, MethodImplementationsTypes.WithoutUnusedType.class));
            Assert.assertEquals("With an unused type", List.of(MethodImplementationsTypes.UsedWithUnusedType.class),
                            implementationClasses(metaAccess, MethodImplementationsTypes.WithUnusedType.class));
            Assert.assertEquals("With an abstract base class", List.of(MethodImplementationsTypes.ConcreteChild.class),
                            implementationClasses(metaAccess, MethodImplementationsTypes.AbstractBase.class));
        }

        private static List<Class<?>> implementationClasses(HostedMetaAccess metaAccess, Class<?> clazz) {
            try {
                HostedMethod method = metaAccess.lookupJavaMethod(clazz.getDeclaredMethod("m"));
                List<Class<?>> result = new ArrayList<>();
                for (HostedMethod implementation : method.getImplementations()) {
                    result.add(implementation.getDeclaringClass().getJavaClass());
                }
                return result;
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
        }
    }

    @Test
    public void testDispatch() {
        Assert.assertEquals(2, MethodImplementationsTypes.call(new MethodImplementationsTypes.WithUnusedType[]{new MethodImplementationsTypes.UsedWithUnusedType()}));
        Assert.assertEquals(2, MethodImplementationsTypes.call(new MethodImplementationsTypes.WithoutUnusedType[]{new MethodImplementationsTypes.UsedWithoutUnusedType()}));
        Assert.assertEquals(2, MethodImplementationsTypes.call(new MethodImplementationsTypes.AbstractBase[]{new MethodImplementationsTypes.ConcreteChild()}));
    }
}

/**
 * The types are not nested in the test class so that registering the test class for reflection does
 * not affect them.
 */
final class MethodImplementationsTypes {

    interface WithUnusedType {
        int m();
    }

    interface DefaultWithUnusedType extends WithUnusedType {
        @Override
        @NeverInline("Must be a separate method in the analysis")
        default int m() {
            return 1;
        }
    }

    static final class UsedWithUnusedType implements DefaultWithUnusedType {
        @Override
        public int m() {
            return DefaultWithUnusedType.super.m() + 1;
        }
    }

    /** Inherits the default method, but is never instantiated. */
    static final class NeverInstantiated implements DefaultWithUnusedType {
    }

    interface WithoutUnusedType {
        int m();
    }

    interface DefaultWithoutUnusedType extends WithoutUnusedType {
        @Override
        @NeverInline("Must be a separate method in the analysis")
        default int m() {
            return 1;
        }
    }

    static final class UsedWithoutUnusedType implements DefaultWithoutUnusedType {
        @Override
        public int m() {
            return DefaultWithoutUnusedType.super.m() + 1;
        }
    }

    abstract static class AbstractBase {
        @NeverInline("Must be a separate method in the analysis")
        int m() {
            return 1;
        }
    }

    static final class ConcreteChild extends AbstractBase {
        @Override
        int m() {
            return super.m() + 1;
        }
    }

    static int call(WithUnusedType[] receivers) {
        int result = 0;
        for (WithUnusedType receiver : receivers) {
            result += receiver.m();
        }
        return result;
    }

    static int call(WithoutUnusedType[] receivers) {
        int result = 0;
        for (WithoutUnusedType receiver : receivers) {
            result += receiver.m();
        }
        return result;
    }

    static int call(AbstractBase[] receivers) {
        int result = 0;
        for (AbstractBase receiver : receivers) {
            result += receiver.m();
        }
        return result;
    }
}
