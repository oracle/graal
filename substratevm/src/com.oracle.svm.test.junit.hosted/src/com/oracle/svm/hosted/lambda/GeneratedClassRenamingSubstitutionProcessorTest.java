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
package com.oracle.svm.hosted.lambda;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.StringConcatFactory;
import java.lang.reflect.Method;
import java.lang.runtime.SwitchBootstraps;

import org.junit.Test;

import com.oracle.graal.pointsto.infrastructure.SubstitutionProcessor;
import com.oracle.svm.util.GuestAccess;

import jdk.graal.compiler.bytecode.BytecodeStream;
import jdk.graal.compiler.bytecode.Bytecodes;
import jdk.graal.compiler.nodes.spi.CoreProviders;
import jdk.vm.ci.meta.ConstantPool.BootstrapMethodInvocation;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

public class GeneratedClassRenamingSubstitutionProcessorTest {
    private static final String STABLE_SUFFIX = "\\.0x[0-9a-f]{32}";

    public enum Color {
        RED,
        GREEN
    }

    /** Loaded by several class loaders, so that the JDK generates its switch classes repeatedly. */
    public static class Switches {
        public static int first(Object value) {
            return switch (value) {
                case String _ -> 1;
                case Integer _ -> 2;
                default -> 3;
            };
        }

        /** Has the same labels as {@link #first}, and therefore the same generated code. */
        public static int second(Object value) {
            return switch (value) {
                case String _ -> 10;
                case Integer _ -> 20;
                default -> 30;
            };
        }

        /** The enum constants are bound to the handle of the generated method. */
        public static int boundLabels(Object value) {
            return switch (value) {
                case Color color when color == Color.RED -> 1;
                case Color.GREEN -> 2;
                default -> 3;
            };
        }

        /** The JDK does not generate a class for switches that only have enum constants. */
        public static int firstEnum(Object value) {
            return switch (value instanceof Color color ? color : null) {
                case null -> 0;
                case RED -> 1;
                case GREEN -> 2;
            };
        }

        public static int secondEnum(Object value) {
            return switch (value instanceof Color color ? color : null) {
                case null -> 0;
                case RED -> 10;
                case GREEN -> 20;
            };
        }
    }

    private static final class SwitchesLoader extends ClassLoader {
        SwitchesLoader() {
            super(GeneratedClassRenamingSubstitutionProcessorTest.class.getClassLoader());
        }

        Class<?> load() throws IOException {
            String name = Switches.class.getName();
            try (InputStream stream = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                byte[] bytes = stream.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            }
        }
    }

    @Test
    public void typeSwitchNamesDependOnTheSite() throws Exception {
        Class<?> host = new SwitchesLoader().load();
        Class<?> otherHost = new SwitchesLoader().load();
        assertNull(switchClass(host, "firstEnum"));
        assertNull(switchClass(host, "secondEnum"));
        SubstitutionProcessor processor = new GeneratedClassRenamingSubstitutionProcessor();
        SubstitutionProcessor otherProcessor = new GeneratedClassRenamingSubstitutionProcessor();

        String previous = null;
        for (String method : new String[]{"first", "second", "boundLabels"}) {
            Class<?> switchClass = switchClass(host, method);
            Class<?> otherSwitchClass = switchClass(otherHost, method);
            assertNotEquals(switchClass.getName(), otherSwitchClass.getName());
            assertTrue(method, LambdaParser.findTypeSwitchCaptureSite(switchClass).contains("." + method + "("));

            String name = stableName(processor, switchClass);
            assertTrue(name, name.matches("L.*\\$Switches\\$\\$TypeSwitch" + STABLE_SUFFIX + ";"));
            assertEquals("The name must not depend on the address of the class", name, stableName(otherProcessor, otherSwitchClass));
            assertNotEquals("Switches with the same labels need different names", previous, name);
            previous = name;
        }
    }

    @Test
    public void typesWithTheSameKeyGetDistinctNames() throws Exception {
        SubstitutionProcessor processor = new GeneratedClassRenamingSubstitutionProcessor();
        Class<?> switchClass = switchClass(new SwitchesLoader().load(), "first");
        String name = stableName(processor, switchClass);
        String duplicate = stableName(processor, switchClass(new SwitchesLoader().load(), "first"));
        assertEquals(name.replace(";", "_1;"), duplicate);
        assertEquals("The name of a type must not change", name, stableName(processor, switchClass));
    }

    @Test
    public void typeSwitchWithoutSiteKeepsItsName() throws Throwable {
        MethodType type = MethodType.methodType(int.class, Object.class, int.class);
        MethodHandle target = SwitchBootstraps.typeSwitch(MethodHandles.lookup(), "typeSwitch", type, String.class).getTarget();
        Class<?> switchClass = MethodHandles.lookup().revealDirect(target).getDeclaringClass();
        assertTrue(switchClass.getName(), switchClass.getName().contains("$$TypeSwitch/0x"));

        assertNull(LambdaParser.findTypeSwitchCaptureSite(switchClass));
        ResolvedJavaType original = lookupType(switchClass);
        assertSame(original, new GeneratedClassRenamingSubstitutionProcessor().lookup(original));
    }

    @Test
    public void stringConcatNamesDependOnTheSignature() throws Throwable {
        SubstitutionProcessor processor = new GeneratedClassRenamingSubstitutionProcessor();
        Class<?> concatClass = concatClass("\1:\1", String.class, int.class);
        String name = stableName(processor, concatClass);
        assertTrue(name, name.matches("Ljava/lang/String\\$\\$StringConcat" + STABLE_SUFFIX + ";"));
        assertEquals(name, stableName(new GeneratedClassRenamingSubstitutionProcessor(), concatClass));
        assertEquals("The JDK passes the constants to the constructor", concatClass, concatClass("\1-\1", String.class, int.class));
        assertNotEquals(name, stableName(processor, concatClass("\1:\1", String.class, long.class)));
    }

    private static ResolvedJavaType lookupType(Class<?> clazz) {
        return GuestAccess.get().getProviders().getMetaAccess().lookupJavaType(clazz);
    }

    private static String stableName(SubstitutionProcessor processor, Class<?> clazz) {
        assertTrue(clazz.getName(), clazz.isHidden());
        ResolvedJavaType original = lookupType(clazz);
        ResolvedJavaType substitution = processor.lookup(original);
        assertTrue(GeneratedClassRenamingSubstitutionProcessor.isRenamedType(substitution));
        assertFalse(GeneratedClassRenamingSubstitutionProcessor.isRenamedType(original));
        assertSame(substitution, processor.lookup(original));
        assertSame(substitution, processor.lookup(substitution));
        return substitution.getName();
    }

    /**
     * Executes the switch in the given method and returns the class that was generated for it, or
     * {@code null} if there is none.
     */
    private static Class<?> switchClass(Class<?> host, String methodName) throws ReflectiveOperationException {
        Method method = host.getMethod(methodName, Object.class);
        method.invoke(null, "value");
        ResolvedJavaMethod javaMethod = GuestAccess.get().getProviders().getMetaAccess().lookupJavaMethod(method);
        for (BytecodeStream stream = new BytecodeStream(javaMethod.getCode()); stream.currentBCI() < stream.endBCI(); stream.next()) {
            if (stream.currentBC() == Bytecodes.INVOKEDYNAMIC) {
                BootstrapMethodInvocation invocation = javaMethod.getConstantPool().lookupBootstrapMethodInvocation(stream.readCPI4(), Bytecodes.INVOKEDYNAMIC);
                return LambdaParser.getTypeSwitchClass(invocation, invocation.lookup());
            }
        }
        throw new AssertionError("No switch in " + method);
    }

    private static Class<?> concatClass(String recipe, Class<?>... parameterTypes) throws Throwable {
        MethodType type = MethodType.methodType(String.class, parameterTypes);
        Class<?> concatClass = boundConcatClass(StringConcatFactory.makeConcatWithConstants(MethodHandles.lookup(), "concat", type, recipe).getTarget());
        assertNotNull(concatClass);
        return concatClass;
    }

    /** Returns the class of the generated object that is bound to the handle. */
    private static Class<?> boundConcatClass(Object value) {
        if (!(value instanceof MethodHandle)) {
            return value.getClass().getName().startsWith("java.lang.String$$StringConcat/") ? value.getClass() : null;
        }
        CoreProviders providers = GuestAccess.get().getProviders();
        JavaConstant handle = providers.getSnippetReflection().forObject(value);
        for (ResolvedJavaField field : providers.getMetaAccess().lookupJavaType(handle).getInstanceFields(true)) {
            if (field.getName().startsWith("argL")) {
                Class<?> result = boundConcatClass(providers.getSnippetReflection().asObject(Object.class, providers.getConstantReflection().readFieldValue(field, handle)));
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }
}
