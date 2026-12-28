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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.graalvm.nativeimage.hosted.Feature;
import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.jfr.HasJfrSupport;
import com.oracle.svm.core.jfr.JfrJavaEvents;
import com.oracle.svm.core.jfr.traceid.JfrTraceId;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.test.api.NativeImageBuildArgs;
import com.oracle.svm.test.junit.nativeimage.jfr.events.ClassEvent;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;

/**
 * Checks that the JFR data in the image heap does not depend on the order in which the image builder
 * loads classes or registers events.
 */
@NativeImageBuildArgs("--features=com.oracle.svm.test.junit.nativeimage.jfr.TestJfrBuildOrder$TestFeature")
public class TestJfrBuildOrder extends JfrRecordingTest {

    private static final Runnable FIRST_LAMBDA = () -> System.out.println("first");
    private static final Runnable SECOND_LAMBDA = () -> System.out.println("second");

    public static class TestFeature implements Feature {
        @Override
        public void afterAnalysis(AfterAnalysisAccess access) {
            if (!HasJfrSupport.get()) {
                return;
            }
            Class<?> typeLibrary = ReflectionUtil.lookupClass("jdk.jfr.internal.TypeLibrary");
            Class<?> type = ReflectionUtil.lookupClass("jdk.jfr.internal.Type");
            Map<Long, ?> types = ReflectionUtil.readStaticField(typeLibrary, "types");
            List<String> names = new ArrayList<>();
            for (Object t : types.values()) {
                names.add(ReflectionUtil.readField(type, "name", t));
            }
            Assert.assertTrue("Java-level events must be registered", names.contains("com.jfr.Class"));
            Assert.assertEquals(names.stream().sorted().toList(), names);

            List<Class<?>> eventClasses = ReflectionUtil.readStaticField(JfrJavaEvents.class, "EVENT_CLASSES");
            List<String> classNames = eventClasses.stream().map(Class::getName).toList();
            Assert.assertTrue(classNames.contains(ClassEvent.class.getName()));
            Assert.assertEquals(classNames.stream().sorted().toList(), classNames);
        }
    }

    @Test
    public void testHiddenClasses() throws Throwable {
        Class<?> first = FIRST_LAMBDA.getClass();
        Class<?> second = SECOND_LAMBDA.getClass();
        assertTrue(first.isHidden() && second.isHidden());
        assertNotEquals(JfrTraceId.getTraceId(first), JfrTraceId.getTraceId(second));

        Recording recording = startRecording(new String[]{"com.jfr.Class"});
        for (Class<?> clazz : List.of(first, second)) {
            ClassEvent event = new ClassEvent();
            event.clazz = clazz;
            event.commit();
        }
        stopRecording(recording, events -> validateEvents(events, List.of(recordedName(first), recordedName(second))));
    }

    private static String recordedName(Class<?> hiddenClass) {
        /* JFR uses a dot instead of the slash in the names of hidden classes. */
        return hiddenClass.getName().replace('/', '.');
    }

    private static void validateEvents(List<RecordedEvent> events, List<String> expectedNames) {
        List<String> names = new ArrayList<>();
        for (RecordedEvent event : events) {
            RecordedClass recordedClass = event.getValue("clazz");
            names.add(recordedClass.getName());
        }
        assertEquals(expectedNames, names);
    }
}
