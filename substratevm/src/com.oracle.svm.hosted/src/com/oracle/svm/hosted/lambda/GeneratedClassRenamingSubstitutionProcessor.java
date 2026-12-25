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

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import com.oracle.graal.pointsto.infrastructure.SubstitutionProcessor;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.graal.pointsto.meta.BaseLayerType;
import com.oracle.svm.util.OriginalClassProvider;

import jdk.graal.compiler.java.LambdaUtils;
import jdk.graal.compiler.util.Digest;
import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Gives the hidden classes that {@link java.lang.runtime.SwitchBootstraps} and
 * {@link java.lang.invoke.StringConcatFactory} generate a name that does not change between image
 * builds. The host VM ends their names with the address of the class.
 * <ul>
 * <li>A type switch class is named after the {@code invokedynamic} site it was generated for. The
 * labels are not enough, because switches with the same labels in one class have the same code. If
 * the site cannot be found, for example because the bootstrap method was called directly, the class
 * keeps its name.</li>
 * <li>A string concatenation class is named after the signatures of its methods, which determine
 * its code: the constants of the recipe are passed to its constructor. The JDK can also be
 * configured to generate classes that contain the constants. They keep their name.</li>
 * </ul>
 * Layered images match types by name, so two classes with different code must never get the same
 * name.
 */
public class GeneratedClassRenamingSubstitutionProcessor extends SubstitutionProcessor {
    static final String TYPE_SWITCH_CLASS_NAME_SUBSTRING = "$$TypeSwitch";
    private static final String STRING_CONCAT_CLASS_NAME = "Ljava/lang/String$$StringConcat";
    private static final String STRING_CONCAT_BASE_CLASS_NAME = "Ljava/lang/StringConcatHelper$StringConcatBase;";

    private final ConcurrentHashMap<ResolvedJavaType, ResolvedJavaType> typeSubstitutions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> nameCounts = new ConcurrentHashMap<>();

    @Override
    public ResolvedJavaType lookup(ResolvedJavaType type) {
        if (type instanceof GeneratedClassSubstitutionType || type instanceof BaseLayerType || !(isTypeSwitchType(type) || isStringConcatType(type))) {
            return type;
        }
        return typeSubstitutions.computeIfAbsent(type, this::getSubstitution);
    }

    /** Checks if the name of the type was assigned by this processor. */
    public static boolean isRenamedType(ResolvedJavaType type) {
        ResolvedJavaType wrapped = type instanceof AnalysisType analysisType ? analysisType.getWrapped() : type;
        return wrapped instanceof GeneratedClassSubstitutionType;
    }

    private static boolean isTypeSwitchType(ResolvedJavaType type) {
        return isHiddenClassNamed(type, TYPE_SWITCH_CLASS_NAME_SUBSTRING);
    }

    static boolean isStringConcatType(ResolvedJavaType type) {
        return isHiddenClassNamed(type, STRING_CONCAT_CLASS_NAME) && type.getSuperclass().getName().equals(STRING_CONCAT_BASE_CLASS_NAME);
    }

    private static boolean isHiddenClassNamed(ResolvedJavaType type, String name) {
        return type.getName().contains(name + LambdaUtils.ADDRESS_PREFIX) && !type.isArray() && type.isHidden();
    }

    private ResolvedJavaType getSubstitution(ResolvedJavaType original) {
        String key;
        if (isTypeSwitchType(original)) {
            key = LambdaParser.findTypeSwitchCaptureSite(OriginalClassProvider.getJavaClass(original));
            if (key == null) {
                return original;
            }
        } else {
            key = Arrays.stream(original.getDeclaredMethods(false)).map(method -> method.format("%R %n(%P)")).sorted().collect(Collectors.joining(";"));
        }
        String name = original.getName();
        String prefix = name.substring(0, name.lastIndexOf(LambdaUtils.ADDRESS_PREFIX) + LambdaUtils.ADDRESS_PREFIX.length());
        return new GeneratedClassSubstitutionType(original, uniqueName(prefix + Digest.digestAsHex(key)));
    }

    /**
     * Types need distinct names even if they have the same key. This is the case for the switches of
     * same-named classes from different class loaders, and for string concatenation classes that the
     * JDK generated again because its cache only holds them softly. The number depends on the order
     * in which the types are found.
     */
    private String uniqueName(String baseName) {
        int index = nameCounts.computeIfAbsent(baseName, _ -> new AtomicInteger()).getAndIncrement();
        return index == 0 ? baseName + ";" : baseName + "_" + index + ";";
    }
}
