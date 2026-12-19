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
package com.oracle.svm.core.pgo;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Drives the static recorder state of {@link TypeProfileRecorder} on the host. The recorder has no
 * reset, so each test saves the static fields it changes and puts them back after it, so that the
 * tests and other tests that run in the same VM do not see each other's sites, counts, type
 * descriptors and snapshots.
 */
public class TypeProfileRecorderTest {
    /** The maps of {@link TypeProfileRecorder} that the tests change: sites, counts and type descriptors. */
    private static final String[] MAPS = {"KEYS", "HOSTED_COUNTS", "TYPE_DESCRIPTORS_BY_ID"};
    /** The fields of {@link TypeProfileRecorder} that a snapshot sets. */
    private static final String[] SNAPSHOT_FIELDS = {"hostedSnapshotKeys", "hostedSnapshotCounts", "snapshotTaken", "snapshotTotal", "snapshotDropped"};

    private final Map<String, Map<Object, Object>> savedMaps = new HashMap<>();
    private final Map<String, Object> savedFields = new HashMap<>();
    private int savedNextSite;

    @Before
    public void saveRecorderState() throws ReflectiveOperationException {
        for (String name : MAPS) {
            savedMaps.put(name, new HashMap<>(recorderMap(name)));
        }
        for (String name : SNAPSHOT_FIELDS) {
            savedFields.put(name, recorderField(name).get(null));
        }
        savedNextSite = nextSite().get();
    }

    @After
    public void restoreRecorderState() throws ReflectiveOperationException {
        for (String name : MAPS) {
            Map<Object, Object> map = recorderMap(name);
            map.clear();
            map.putAll(savedMaps.get(name));
        }
        for (String name : SNAPSHOT_FIELDS) {
            recorderField(name).set(null, savedFields.get(name));
        }
        nextSite().set(savedNextSite);
    }

    private static Field recorderField(String name) throws NoSuchFieldException {
        Field field = TypeProfileRecorder.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> recorderMap(String name) throws ReflectiveOperationException {
        return (Map<Object, Object>) recorderField(name).get(null);
    }

    private static AtomicInteger nextSite() throws ReflectiveOperationException {
        return (AtomicInteger) recorderField("NEXT_SITE").get(null);
    }

    @Test
    public void aggregatesPhysicalSitesAndReceiverTypesByContext() {
        ProfileFrame[] context = {new ProfileFrame("Lexample/ReceiverRecorderTest;.call()V", 11)};
        TypeProfileKey first = TypeProfileRecorder.createReceiverKey(context, new int[]{7, 9}, new String[]{"Ljava/lang/String;", "Ljava/lang/Integer;"});
        TypeProfileKey second = TypeProfileRecorder.createReceiverKey(context, new int[]{7, 9}, new String[]{"Ljava/lang/String;", "Ljava/lang/Integer;"});

        TypeProfileRecorder.recordType(first.siteIndex(), 7);
        TypeProfileRecorder.recordType(first.siteIndex(), 7);
        TypeProfileRecorder.recordType(first.siteIndex(), 9);
        TypeProfileRecorder.recordType(second.siteIndex(), 7);

        TypeProfileRecorder.prepareSnapshot();
        List<TypeProfileRecorder.DecodedReceiverProfile> profiles = TypeProfileRecorder.decodeProfiles().receiverProfiles();
        TypeProfileRecorder.DecodedReceiverProfile profile = profiles.stream()
                        .filter(candidate -> candidate.context()[0].methodDescriptor().contains("ReceiverRecorderTest"))
                        .findFirst().orElseThrow(() -> new AssertionError("no decoded receiver profile has a call site in ReceiverRecorderTest"));
        Assert.assertEquals(Long.valueOf(3), profile.countsByTypeDescriptor().get("Ljava/lang/String;"));
        Assert.assertEquals(Long.valueOf(1), profile.countsByTypeDescriptor().get("Ljava/lang/Integer;"));
    }

    @Test
    public void namesReceiversOutsideTheStaticProfileThroughTheTypeTable() {
        ProfileFrame[] context = {new ProfileFrame("Lexample/ReceiverRecorderTest;.saturated()V", 23)};
        /* A site whose static type profile was absent or saturated carries no pre-named receivers. */
        TypeProfileKey key = TypeProfileRecorder.createReceiverKey(context, new int[0], new String[0]);
        TypeProfileRecorder.registerTypeDescriptor(4201, "Lexample/Impl;");

        TypeProfileRecorder.recordType(key.siteIndex(), 4201);
        TypeProfileRecorder.recordType(key.siteIndex(), 4201);
        TypeProfileRecorder.recordType(key.siteIndex(), 4202);

        TypeProfileRecorder.prepareSnapshot();
        TypeProfileRecorder.DecodedReceiverProfile profile = TypeProfileRecorder.decodeProfiles().receiverProfiles().stream()
                        .filter(candidate -> candidate.context()[0].methodDescriptor().contains("saturated"))
                        .findFirst().orElseThrow(() -> new AssertionError("no decoded receiver profile has the call site of the saturated type profile"));
        Assert.assertEquals(Long.valueOf(2), profile.countsByTypeDescriptor().get("Lexample/Impl;"));
        Assert.assertEquals("the unregistered type id stays unknown", 1, profile.countsByTypeDescriptor().size());
    }
}
