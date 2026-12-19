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
package com.oracle.svm.hosted.pgo.profiles;

import java.io.StringReader;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.pgo.IprofFormat;
import com.oracle.svm.hosted.pgo.IprofParser;
import com.oracle.svm.hosted.pgo.IprofParser.IprofFormatException;
import com.oracle.svm.hosted.pgo.IprofParser.ParsedIprofProfile;

import jdk.vm.ci.code.BytecodePosition;

/**
 * Unit tests for the {@code callCountProfiles} section: how the parser reads it and how the lookup
 * resolves and answers it.
 */
public class CallCountProfileResolutionTest {
    /**
     * A profile up to the value of its {@code callCountProfiles} section. It declares the methods
     * {@code bar} (id 7) and {@code caller} (id 8).
     */
    private static final String PREFIX = "{\"version\":\"1.1.0\",\"types\":[{\"id\":1,\"name\":\"com.example.Foo\"},{\"id\":2,\"name\":\"void\"},{\"id\":3,\"name\":\"int\"}]," +
                    "\"methods\":[{\"id\":7,\"name\":\"bar\",\"signature\":[1,2,3]},{\"id\":8,\"name\":\"caller\",\"signature\":[1,2,3]}],\"conditionalProfiles\":[],\"callCountProfiles\":";

    /** Parses a profile whose {@code callCountProfiles} section is the array {@code entries}. */
    private static ParsedIprofProfile parse(String entries) throws Exception {
        return new IprofParser().parse(new StringReader(PREFIX + entries + "}"));
    }

    /** The descriptor of {@code caller}, method id 8. */
    private static final String CALLER_DESC = "Lcom/example/Foo;.caller(I)V";

    /** The position of the call to {@code bar} at bci 4 of {@code caller}. */
    private static BytecodePosition barCalledFromCaller() {
        return new BytecodePosition(new BytecodePosition(null, IprofProfileResolverTest.mockMethod("caller"), 4), IprofProfileResolverTest.mockBarMethod(), 0);
    }

    @Test
    public void parsesResolvesAndAggregatesContexts() throws Exception {
        ParsedIprofProfile parsed = parse("[{\"ctx\":\"7:0<8:4\",\"records\":[3]},{\"ctx\":\"7:0<8:4\",\"records\":[4]}]");
        Assert.assertEquals(2, parsed.callCountEntries().size());
        IprofProfilesLookup lookup = IprofProfileResolverTest.buildLookup(parsed, Set.of(IprofProfileResolverTest.BAR_DESC, CALLER_DESC));
        Assert.assertTrue(lookup.profileCategoryRecorded(IprofFormat.CALL_COUNT_PROFILES));
        Assert.assertEquals(Long.valueOf(7), lookup.getContextCallCount(barCalledFromCaller()).orElseThrow());
        Assert.assertTrue(lookup.getContextCallCount(new BytecodePosition(null, IprofProfileResolverTest.mockBarMethod(), 5)).isEmpty());
        Assert.assertEquals(Long.valueOf(7), lookup.methodCallCount(IprofProfileResolverTest.BAR_DESC).orElseThrow().value());
        /* The statistics count the call-edge lookups that found a count and the ones that found none. */
        Assert.assertEquals(1, lookup.contextCallCountMisses());
        Assert.assertEquals(1, lookup.contextCallCountHits());
        Assert.assertEquals(2, lookup.diagnostics().callCount().resolvedEntries());
        Assert.assertEquals(7, lookup.diagnostics().callCount().resolvedCalls());

        lookup.setUseCallCounts(false);
        Assert.assertFalse(lookup.profileCategoryRecorded(IprofFormat.CALL_COUNT_PROFILES));
        Assert.assertTrue(lookup.getContextCallCount(barCalledFromCaller()).isEmpty());
    }

    /**
     * A context of the method alone counts the entries of its compiled code. It is not a call edge.
     * A method that the training run entered only through calls without an exact edge, such as a
     * virtual call that was not devirtualized, has entries and no edge count, and is not unexecuted.
     */
    @Test
    public void singleFrameContextsCountEntries() throws Exception {
        ParsedIprofProfile parsed = parse("[{\"ctx\":\"7:0\",\"records\":[3]},{\"ctx\":\"7:0\",\"records\":[4]}]");
        IprofProfilesLookup lookup = IprofProfileResolverTest.buildLookup(parsed, Set.of(IprofProfileResolverTest.BAR_DESC));
        Assert.assertTrue(lookup.profileCategoryRecorded(IprofFormat.CALL_COUNT_PROFILES));
        Assert.assertEquals(7, lookup.getEntryCountOrZero(IprofProfileResolverTest.mockBarMethod()));
        Assert.assertTrue(lookup.getContextCallCount(new BytecodePosition(null, IprofProfileResolverTest.mockBarMethod(), 0)).isEmpty());
        Assert.assertEquals(Long.valueOf(7), lookup.methodCallCount(IprofProfileResolverTest.BAR_DESC).orElseThrow().value());
        Assert.assertEquals(2, lookup.diagnostics().callCount().resolvedEntries());
        Assert.assertEquals(0, lookup.diagnostics().callCount().resolvedCalls());

        lookup.setUseCallCounts(false);
        Assert.assertEquals(0, lookup.getEntryCountOrZero(IprofProfileResolverTest.mockBarMethod()));
        Assert.assertTrue(lookup.methodCallCount(IprofProfileResolverTest.BAR_DESC).isEmpty());
    }

    /**
     * The call count of a method is the larger of its call edges' sum and its entries: calls that
     * were inlined into the method's callers have edges but no entry, and calls through a
     * non-exact edge have entries but no edge.
     */
    @Test
    public void methodCallCountIsTheLargerOfEdgesAndEntries() throws Exception {
        IprofProfilesLookup moreEntries = IprofProfileResolverTest.buildLookup(parse("[{\"ctx\":\"7:0<8:4\",\"records\":[5]},{\"ctx\":\"7:0\",\"records\":[9]}]"),
                        Set.of(IprofProfileResolverTest.BAR_DESC, CALLER_DESC));
        Assert.assertEquals(Long.valueOf(9), moreEntries.methodCallCount(IprofProfileResolverTest.BAR_DESC).orElseThrow().value());
        IprofProfilesLookup moreEdges = IprofProfileResolverTest.buildLookup(parse("[{\"ctx\":\"7:0<8:4\",\"records\":[12]},{\"ctx\":\"7:0\",\"records\":[3]}]"),
                        Set.of(IprofProfileResolverTest.BAR_DESC, CALLER_DESC));
        Assert.assertEquals(Long.valueOf(12), moreEdges.methodCallCount(IprofProfileResolverTest.BAR_DESC).orElseThrow().value());
        /* A method the profile does not mention has no count, as before. */
        Assert.assertTrue(moreEdges.methodCallCount(CALLER_DESC).isEmpty());
    }

    /**
     * The outer frame {@code caller} is not in the image, so the entry does not resolve as a call
     * edge. Its count still adds to the call count of {@code bar}, which is in the image.
     */
    @Test
    public void missingOuterFrameDoesNotUndercountPresentMethod() throws Exception {
        ParsedIprofProfile parsed = parse("[{\"ctx\":\"7:0<8:4\",\"records\":[9]}]");
        IprofProfilesLookup lookup = IprofProfileResolverTest.buildLookup(parsed, Set.of(IprofProfileResolverTest.BAR_DESC));
        Assert.assertEquals(0, lookup.diagnostics().callCount().resolvedEntries());
        Assert.assertEquals(1, lookup.diagnostics().callCount().unresolvedEntries());
        Assert.assertTrue(lookup.profileCategoryRecorded(IprofFormat.CALL_COUNT_PROFILES));
        Assert.assertEquals(Long.valueOf(9), lookup.methodCallCount(IprofProfileResolverTest.BAR_DESC).orElseThrow().value());
    }

    /** A call count belongs to a method's entry, so its innermost frame must be at BCI 0. */
    @Test(expected = IprofFormatException.class)
    public void rejectsNonEntryBci() throws Exception {
        parse("[{\"ctx\":\"7:1\",\"records\":[1]}]");
    }

    @Test(expected = IprofFormatException.class)
    public void rejectsMultipleRecords() throws Exception {
        parse("[{\"ctx\":\"7:0\",\"records\":[1,2]}]");
    }
}
