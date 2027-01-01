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

import com.oracle.svm.hosted.FeatureImpl.BeforeCompilationAccessImpl;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.test.api.NativeImageBuildArgs;

import jdk.graal.compiler.nodes.EncodedGraph;
import jdk.vm.ci.meta.JavaMethodProfile;

/**
 * Checks that the methods in the static profile of a call are ordered by class, and not in the
 * order in which the static analysis found them.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.MethodProfileOrderTest$TestFeature")
public class MethodProfileOrderTest {

    public static class TestFeature implements Feature {
        @Override
        public void beforeCompilation(BeforeCompilationAccess a) {
            try {
                HostedMethod caller = ((BeforeCompilationAccessImpl) a).getMetaAccess().lookupJavaMethod(MethodProfileOrderTypes.class.getDeclaredMethod("call", MethodProfileOrderTypes.Base[].class));
                EncodedGraph graph = caller.getWrapped().getAnalyzedGraph();
                List<List<String>> profiles = new ArrayList<>();
                for (Object object : graph.getObjects()) {
                    if (object instanceof JavaMethodProfile profile) {
                        List<String> classes = new ArrayList<>();
                        for (JavaMethodProfile.ProfiledMethod method : profile.getMethods()) {
                            classes.add(method.getMethod().getDeclaringClass().toJavaName(false));
                        }
                        profiles.add(classes);
                    }
                }
                Assert.assertEquals("Method profiles", List.of(List.of("MethodProfileOrderTypes$A", "MethodProfileOrderTypes$B", "MethodProfileOrderTypes$C",
                                "MethodProfileOrderTypes$D", "MethodProfileOrderTypes$E", "MethodProfileOrderTypes$F")), profiles);
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
        }
    }

    @Test
    public void testDispatch() {
        Assert.assertEquals(123456, MethodProfileOrderTypes.call(MethodProfileOrderTypes.create()));
    }
}

/** The implementations are not created in the order of their names. */
final class MethodProfileOrderTypes {

    abstract static class Base {
        abstract int m(int value);
    }

    static final class A extends Base {
        @Override
        int m(int value) {
            return value * 10 + 1;
        }
    }

    static final class B extends Base {
        @Override
        int m(int value) {
            return value * 10 + 2;
        }
    }

    static final class C extends Base {
        @Override
        int m(int value) {
            return value * 10 + 3;
        }
    }

    static final class D extends Base {
        @Override
        int m(int value) {
            return value * 10 + 4;
        }
    }

    static final class E extends Base {
        @Override
        int m(int value) {
            return value * 10 + 5;
        }
    }

    static final class F extends Base {
        @Override
        int m(int value) {
            return value * 10 + 6;
        }
    }

    static Base[] create() {
        Base[] result = new Base[6];
        result[5] = new F();
        result[1] = new B();
        result[4] = new E();
        result[0] = new A();
        result[3] = new D();
        result[2] = new C();
        return result;
    }

    @NeverInline("Must be a separate method with one call")
    static int call(Base[] receivers) {
        int result = 0;
        for (Base receiver : receivers) {
            result = receiver.m(result);
        }
        return result;
    }
}
