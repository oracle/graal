/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.core.test;

import java.lang.reflect.Proxy;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.common.spi.JavaConstantFieldProvider;
import jdk.graal.compiler.test.AddModules;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaField;

@AddModules("jdk.incubator.vector")
public class JavaConstantFieldProviderTest extends GraalCompilerTest {

    private static final class TestProvider extends JavaConstantFieldProvider {
        TestProvider(MetaAccessProvider metaAccess) {
            super(metaAccess);
        }

        boolean isImplicitStable(ResolvedJavaField field) {
            return isWellKnownImplicitStableField(field);
        }

        boolean isBoxingCache(ResolvedJavaField field) {
            return isPrimitiveBoxingCacheField(field);
        }
    }

    private static final class UnrelatedHolder {
        @SuppressWarnings("unused") private final Object[] cache = {};
    }

    @Test
    public void testUnrelatedFieldDoesNotReadName() throws NoSuchFieldException {
        TestProvider provider = new TestProvider(getMetaAccess());
        ResolvedJavaField field = getMetaAccess().lookupJavaField(UnrelatedHolder.class.getDeclaredField("cache"));
        ResolvedJavaField withoutName = (ResolvedJavaField) Proxy.newProxyInstance(ResolvedJavaField.class.getClassLoader(), new Class<?>[]{ResolvedJavaField.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "equals" -> proxy == args[0];
                            case "getName" -> throw new AssertionError("Unexpected name lookup for an unrelated field");
                            default -> method.invoke(field, args);
                        });
        Assert.assertFalse(provider.isImplicitStable(withoutName));
        Assert.assertFalse(provider.isBoxingCache(withoutName));
    }

    @Test
    public void testWellKnownFields() throws ReflectiveOperationException {
        TestProvider provider = new TestProvider(getMetaAccess());
        Assert.assertTrue(provider.isImplicitStable(getMetaAccess().lookupJavaField(String.class.getDeclaredField("value"))));
        Class<?> integerCache = Class.forName("java.lang.Integer$IntegerCache");
        Assert.assertTrue(provider.isBoxingCache(getMetaAccess().lookupJavaField(integerCache.getDeclaredField("cache"))));
        Assert.assertTrue(provider.isImplicitStable(vectorField("VectorOperators$ImplCache", "cache")));
        Assert.assertTrue(provider.isImplicitStable(vectorField("AbstractSpecies", "dummyVector")));
        Assert.assertTrue(provider.isImplicitStable(vectorField("LaneType", "asIntegral")));
        Assert.assertTrue(provider.isImplicitStable(vectorField("LaneType", "asFloating")));
    }

    private ResolvedJavaField vectorField(String className, String fieldName) throws ReflectiveOperationException {
        Class<?> holder = Class.forName("jdk.incubator.vector." + className, false, ClassLoader.getPlatformClassLoader());
        return getMetaAccess().lookupJavaField(holder.getDeclaredField(fieldName));
    }
}
