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
package com.oracle.svm.hosted.pgo;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.Arrays;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.pgo.IprofFormat;
import com.oracle.svm.hosted.pgo.IprofParser.ConditionalEntry;
import com.oracle.svm.hosted.pgo.IprofParser.ContextFrame;
import com.oracle.svm.hosted.pgo.IprofParser.IprofFormatException;
import com.oracle.svm.hosted.pgo.IprofParser.ParsedIprofProfile;

/**
 * Unit tests for {@link IprofParser}: the sections it reads, the sections it skips, and the
 * malformed input it rejects.
 */
public class IprofParserTest {

    /**
     * The {@code types} and {@code methods} sections that the test profiles share. It ends with a
     * comma so that another section can follow.
     */
    private static final String TYPES_AND_METHODS = "\"types\":[" +
                    "{\"id\":4,\"name\":\"int\"}," +
                    "{\"id\":9,\"name\":\"java.lang.Object\"}," +
                    "{\"id\":8,\"name\":\"void\"}," +
                    "{\"id\":100,\"name\":\"com.example.Foo\"}," +
                    "{\"id\":101,\"name\":\"java.lang.String\"}" +
                    "]," +
                    "\"methods\":[" +
                    "{\"id\":1001,\"name\":\"bar\",\"signature\":[100,8,4]}," +
                    "{\"id\":1002,\"name\":\"baz\",\"signature\":[100,4,101]}" +
                    "],";

    private static ParsedIprofProfile parse(String json) throws IOException {
        return new IprofParser().parse(new StringReader(json));
    }

    /**
     * A profile of version {@code version} whose {@code conditionalProfiles} section holds the
     * entries {@code conditionalProfiles}.
     */
    private static String conditionalProfileJson(String version, String conditionalProfiles) {
        return "{\"version\":\"" + version + "\"," + TYPES_AND_METHODS + "\"conditionalProfiles\":[" + conditionalProfiles + "]}";
    }

    /**
     * A version 1.1.0 profile whose only profile section is {@code section}, such as
     * {@code samplingProfiles}, holding the entries {@code entries}.
     */
    private static String sectionJson(String section, String entries) {
        return "{\"version\":\"1.1.0\"," + TYPES_AND_METHODS + "\"" + section + "\":[" + entries + "]}";
    }

    @Test
    public void parsesSingleFrameConditionalContext() throws IOException {
        ParsedIprofProfile parsed = parse(conditionalProfileJson("1.0.0", "{\"ctx\":\"1001:9\",\"records\":[20,0,10,53,1,1]}"));

        Assert.assertEquals("1.0.0", parsed.version());
        Assert.assertEquals(1, parsed.conditionalEntries().size());
        ConditionalEntry entry = parsed.conditionalEntries().get(0);
        Assert.assertEquals(List.of(new ContextFrame(1001, 9)), entry.context());
        Assert.assertArrayEquals(new long[]{20, 0, 10, 53, 1, 1}, entry.records());
    }

    @Test
    public void parsesInlinedConditionalContextInnermostFirst() throws IOException {
        ParsedIprofProfile parsed = parse(conditionalProfileJson("1.0.0", "{\"ctx\":\"1001:9<1002:1<1003:6<1004:2\",\"records\":[12,0,6,14,1,0]}"));

        ConditionalEntry entry = parsed.conditionalEntries().get(0);
        Assert.assertEquals(
                        List.of(new ContextFrame(1001, 9), new ContextFrame(1002, 1), new ContextFrame(1003, 6), new ContextFrame(1004, 2)),
                        entry.context());
    }

    @Test
    public void acceptsVersion110() throws IOException {
        ParsedIprofProfile parsed = parse(conditionalProfileJson("1.1.0", "{\"ctx\":\"1001:9\",\"records\":[20,0,10,53,1,1]}"));
        Assert.assertEquals("1.1.0", parsed.version());
    }

    @Test
    public void parsesTypeAndMethodTables() throws IOException {
        ParsedIprofProfile parsed = parse(conditionalProfileJson("1.0.0", "{\"ctx\":\"1001:9\",\"records\":[20,0,10,53,1,1]}"));

        Assert.assertEquals("com.example.Foo", parsed.typeNamesById().get(100));
        Assert.assertEquals("bar", parsed.methodsById().get(1001).name());
        Assert.assertEquals(100, parsed.methodsById().get(1001).declaringTypeId());
        Assert.assertEquals(8, parsed.methodsById().get(1001).returnTypeId());
        Assert.assertArrayEquals(new int[]{4}, parsed.methodsById().get(1001).parameterTypeIds());
    }

    @Test
    public void rejectsUnsupportedVersion() {
        assertRejected(() -> parse(conditionalProfileJson("2.0.0", "{\"ctx\":\"1001:9\",\"records\":[20,0,10,53,1,1]}")), "version");
    }

    @Test
    public void rejectsConditionalRecordsNotMultipleOfThree() {
        assertRejected(() -> parse(conditionalProfileJson("1.0.0", "{\"ctx\":\"1001:9\",\"records\":[20,0,10,53]}")), "multiple of");
    }

    @Test
    public void rejectsEmptyConditionalRecords() {
        assertRejected(() -> parse(conditionalProfileJson("1.0.0", "{\"ctx\":\"1001:9\",\"records\":[]}")), "multiple of");
    }

    @Test
    public void rejectsMalformedContextFrame() {
        assertRejected(() -> parse(conditionalProfileJson("1.0.0", "{\"ctx\":\"1001\",\"records\":[20,0,10,53,1,1]}")), "context frame");
    }

    @Test
    public void parsesAbsentConditionalProfilesAsEmpty() throws IOException {
        // The profile sections are optional; an absent conditionalProfiles section parses as an
        // empty conditional-entry list rather than being rejected as malformed.
        ParsedIprofProfile parsed = parse("{\"version\":\"1.0.0\"," + TYPES_AND_METHODS.substring(0, TYPES_AND_METHODS.length() - 1) + "}");
        Assert.assertEquals("1.0.0", parsed.version());
        Assert.assertTrue(parsed.conditionalEntries().isEmpty());
        // Required sections remain populated.
        Assert.assertEquals("com.example.Foo", parsed.typeNamesById().get(100));
        Assert.assertEquals("bar", parsed.methodsById().get(1001).name());
    }

    @Test
    public void parsesEmptyConditionalProfilesArrayAsEmpty() throws IOException {
        ParsedIprofProfile parsed = parse(conditionalProfileJson("1.0.0", ""));
        Assert.assertTrue(parsed.conditionalEntries().isEmpty());
    }

    @Test
    public void rejectsConditionalProfilesThatIsNotAnArray() {
        // Present-but-wrong-type must still be rejected even though the section is optional.
        String json = "{\"version\":\"1.0.0\"," + TYPES_AND_METHODS + "\"conditionalProfiles\":\"nope\"}";
        assertRejected(() -> parse(json), "conditionalProfiles");
    }

    @Test
    public void rejectsEmptyTypeName() {
        // version/types/methods stay strict: an empty type name is malformed input.
        String json = "{\"version\":\"1.0.0\"," +
                        "\"types\":[{\"id\":100,\"name\":\"\"}]," +
                        "\"methods\":[]," +
                        "\"conditionalProfiles\":[]}";
        assertRejected(() -> parse(json), "Empty type name");
    }

    @Test
    public void rejectsMissingVersionSection() {
        String json = "{" + TYPES_AND_METHODS + "\"conditionalProfiles\":[]}";
        assertRejected(() -> parse(json), "version");
    }

    @Test
    public void rejectsMissingTypesSection() {
        String json = "{\"version\":\"1.0.0\",\"methods\":[],\"conditionalProfiles\":[]}";
        assertRejected(() -> parse(json), "types");
    }

    @Test
    public void rejectsMissingMethodsSection() {
        String json = "{\"version\":\"1.0.0\",\"types\":[],\"conditionalProfiles\":[]}";
        assertRejected(() -> parse(json), "methods");
    }

    @Test
    public void rejectsTruncatedJson() {
        assertRejected(() -> parse("{\"version\":\"1.1.0\"," + TYPES_AND_METHODS + "\"conditionalProfiles\":["), "Not valid JSON");
    }

    /**
     * Rejects record values that a {@code --pgo} build cannot use safely: a successor index
     * outside the record count, a negative count, a successor BCI outside the {@code int} range,
     * and counts of one context whose sum overflows a {@code long}.
     */
    @Test
    public void rejectsUnsafeConditionalRecordValues() {
        assertRejected(() -> parse(conditionalProfileJson("1.1.0", "{\"ctx\":\"1001:9\",\"records\":[20,-1,1,53,1,1]}")), "successor index");
        assertRejected(() -> parse(conditionalProfileJson("1.1.0", "{\"ctx\":\"1001:9\",\"records\":[20,2,1,53,1,1]}")), "successor index");
        assertRejected(() -> parse(conditionalProfileJson("1.1.0", "{\"ctx\":\"1001:9\",\"records\":[20,0,-1,53,1,1]}")), "negative count");
        assertRejected(() -> parse(conditionalProfileJson("1.1.0", "{\"ctx\":\"1001:9\",\"records\":[2147483648,0,1,53,1,1]}")), "integer range");
        assertRejected(() -> parse(conditionalProfileJson("1.1.0", "{\"ctx\":\"1001:9\",\"records\":[20,0,9223372036854775807,53,1,1]}")), "overflow");
    }

    /**
     * Every count fits in a long, but the counts of the section do not when added up. A
     * {@code --pgo} build adds up counts of one section in many places, such as the calls of a
     * method over its contexts, so such a file is rejected.
     */
    @Test
    public void rejectsSectionsWhoseCountsOverflowWhenAddedUp() {
        String half = "5000000000000000000";
        assertRejected(() -> parse(conditionalProfileJson("1.1.0", "{\"ctx\":\"1001:9\",\"records\":[20,0," + half + ",53,1,0]},{\"ctx\":\"1001:12\",\"records\":[20,0," + half + ",53,1,0]}")),
                        "section 'conditionalProfiles'");
        assertRejected(() -> parse(sectionJson("callCountProfiles", "{\"ctx\":\"1001:0\",\"records\":[" + half + "]},{\"ctx\":\"1002:0\",\"records\":[" + half + "]}")),
                        "section 'callCountProfiles'");
        assertRejected(() -> parse(sectionJson("virtualInvokeProfiles", "{\"ctx\":\"1001:3\",\"records\":[100," + half + ",101," + half + "]}")), "section 'virtualInvokeProfiles'");
        assertRejected(() -> parse(sectionJson("samplingProfiles", "{\"ctx\":\"1001:3\",\"records\":[" + half + "]},{\"ctx\":\"1002:3\",\"records\":[" + half + "]}")),
                        "section 'samplingProfiles'");
        /* A sample counts once per frame of its stack: 4 frames of 3 * 10^18 samples are 1.2 * 10^19. */
        assertRejected(() -> parse(sectionJson("samplingProfiles", "{\"ctx\":\"1001:3<1002:5<1001:7<1002:9\",\"records\":[3000000000000000000]}")), "once per frame");
        assertRejected(() -> parse(sectionJson("monitorProfiles", "{\"ctx\":\"0:0\",\"records\":[100," + half + ",101," + half + "]}")), "section 'monitorProfiles'");
    }

    @Test
    public void skipsSectionsItDoesNotRead() throws IOException {
        /* A section the parser does not know is skipped, even if malformed. */
        String json = "{\"version\":\"1.1.0\"," + TYPES_AND_METHODS +
                        "\"conditionalProfiles\":[{\"ctx\":\"1001:9\",\"records\":[20,0,10,53,1,1]}]," +
                        "\"unknownProfiles\":[{\"ctx\":\"not a context\",\"records\":[-1]}]}";
        ParsedIprofProfile parsed = parse(json);
        Assert.assertEquals(1, parsed.conditionalEntries().size());
        Assert.assertArrayEquals(new long[]{20, 0, 10, 53, 1, 1}, parsed.conditionalEntries().getFirst().records());
    }

    @Test
    public void parsesMonitorProfilesAndDistinguishesAbsentFromEmpty() throws IOException {
        String withProfiles = "{\"version\":\"1.1.0\"," + TYPES_AND_METHODS +
                        "\"conditionalProfiles\":[],\"monitorProfiles\":[{\"ctx\":\"0:0\",\"records\":[100,7,101,3]}]}";
        ParsedIprofProfile parsed = parse(withProfiles);
        Assert.assertTrue(parsed.monitorProfilesRecorded());
        Assert.assertEquals(1, parsed.monitorEntries().size());
        Assert.assertArrayEquals(new long[]{100, 7, 101, 3}, parsed.monitorEntries().getFirst().records());

        ParsedIprofProfile empty = parse("{\"version\":\"1.1.0\"," + TYPES_AND_METHODS + "\"conditionalProfiles\":[],\"monitorProfiles\":[]}");
        Assert.assertTrue(empty.monitorProfilesRecorded());
        Assert.assertTrue(empty.monitorEntries().isEmpty());

        ParsedIprofProfile absent = parse(conditionalProfileJson("1.1.0", ""));
        Assert.assertFalse(absent.monitorProfilesRecorded());
        Assert.assertTrue(absent.monitorEntries().isEmpty());
    }

    @Test
    public void rejectsMalformedMonitorProfiles() {
        String prefix = "{\"version\":\"1.1.0\"," + TYPES_AND_METHODS + "\"conditionalProfiles\":[],\"monitorProfiles\":[{\"ctx\":\"0:0\",\"records\":";
        assertRejected(() -> parse(prefix + "[100]}]}"), "not a multiple");
        assertRejected(() -> parse(prefix + "[999,1]}]}"), "undeclared type id");
        assertRejected(() -> parse(prefix + "[4,1]}]}"), "primitive type");
        assertRejected(() -> parse(prefix + "[100,-1]}]}"), "Negative monitor count");
        assertRejected(() -> parse("{\"version\":\"1.1.0\"," + TYPES_AND_METHODS + "\"conditionalProfiles\":[],\"monitorProfiles\":null}"), "must be a JSON array");
        assertRejected(() -> parse("{\"version\":\"1.1.0\"," + TYPES_AND_METHODS + "\"conditionalProfiles\":[],\"monitorProfiles\":[{\"ctx\":\"1001:0\",\"records\":[100,1]}]}"),
                        "global sentinel");
        assertRejected(() -> parse("{\"version\":\"1.1.0\"," + TYPES_AND_METHODS +
                        "\"conditionalProfiles\":[],\"monitorProfiles\":[{\"ctx\":\"0:0\",\"records\":[100,1]},{\"ctx\":\"0:0\",\"records\":[101,1]}]}"),
                        "at most one");
    }

    /** A context string of {@code depth} frames of the method {@code bar}, innermost at BCI 0. */
    private static String deepContext(int depth) {
        StringBuilder ctx = new StringBuilder("1001:0");
        for (int i = 1; i < depth; i++) {
            ctx.append("<1001:").append(i);
        }
        return ctx.toString();
    }

    /** A branch context may have up to MAX_CONTEXT_DEPTH frames; one more is rejected. */
    @Test
    public void boundsConditionalContextDepth() throws IOException {
        String atLimit = conditionalProfileJson("1.1.0", "{\"ctx\":\"" + deepContext(IprofFormat.MAX_CONTEXT_DEPTH) + "\",\"records\":[20,0,1,53,1,2]}");
        Assert.assertEquals(IprofFormat.MAX_CONTEXT_DEPTH, parse(atLimit).conditionalEntries().getFirst().context().size());
        String tooDeep = conditionalProfileJson("1.1.0", "{\"ctx\":\"" + deepContext(IprofFormat.MAX_CONTEXT_DEPTH + 1) + "\",\"records\":[20,0,1,53,1,2]}");
        assertRejected(() -> parse(tooDeep), "has " + (IprofFormat.MAX_CONTEXT_DEPTH + 1) + " frames");
    }

    /** Call count and receiver contexts share the bound of branch contexts. */
    @Test
    public void boundsCallCountAndReceiverContextDepth() {
        String deep = deepContext(IprofFormat.MAX_CONTEXT_DEPTH + 1);
        assertRejected(() -> parse(sectionJson("callCountProfiles", "{\"ctx\":\"" + deep + "\",\"records\":[1]}")), "'callCountProfiles' has");
        assertRejected(() -> parse(sectionJson("virtualInvokeProfiles", "{\"ctx\":\"" + deep + "\",\"records\":[101,1]}")), "'virtualInvokeProfiles' has");
    }

    /** A sampled stack may be deeper than a branch context, up to MAX_SAMPLED_STACK_DEPTH frames. */
    @Test
    public void boundsSampledStackDepth() throws IOException {
        String atLimit = sectionJson("samplingProfiles", "{\"ctx\":\"" + deepContext(IprofFormat.MAX_SAMPLED_STACK_DEPTH) + "\",\"records\":[1]}");
        Assert.assertEquals(IprofFormat.MAX_SAMPLED_STACK_DEPTH, parse(atLimit).samplingEntries().getFirst().context().size());
        String tooDeep = sectionJson("samplingProfiles", "{\"ctx\":\"" + deepContext(IprofFormat.MAX_SAMPLED_STACK_DEPTH + 1) + "\",\"records\":[1]}");
        assertRejected(() -> parse(tooDeep), "has " + (IprofFormat.MAX_SAMPLED_STACK_DEPTH + 1) + " frames");
    }

    /**
     * The depth is checked while the context is scanned, before its frames are parsed: a context
     * that is too deep and also malformed fails on its depth, in every section. A context of millions
     * of frames fails the same way, without a list of frames being built.
     */
    @Test
    public void checksTheDepthBeforeParsingTheFrames() {
        String malformedDeep = deepContext(IprofFormat.MAX_CONTEXT_DEPTH) + "<not-a-frame";
        assertRejected(() -> parse(conditionalProfileJson("1.1.0", "{\"ctx\":\"" + malformedDeep + "\",\"records\":[20,0,1,53,1,2]}")), "has " + (IprofFormat.MAX_CONTEXT_DEPTH + 1) + " frames");
        assertRejected(() -> parse(sectionJson("callCountProfiles", "{\"ctx\":\"" + malformedDeep + "\",\"records\":[1]}")), "'callCountProfiles' has");
        assertRejected(() -> parse(sectionJson("virtualInvokeProfiles", "{\"ctx\":\"" + malformedDeep + "\",\"records\":[101,1]}")), "'virtualInvokeProfiles' has");
        String malformedSampled = deepContext(IprofFormat.MAX_SAMPLED_STACK_DEPTH) + "<not-a-frame";
        assertRejected(() -> parse(sectionJson("samplingProfiles", "{\"ctx\":\"" + malformedSampled + "\",\"records\":[1]}")), "'samplingProfiles' has");
        int frames = 3_000_000;
        String huge = "1001:0" + "<1001:0".repeat(frames - 1);
        assertRejected(() -> parse(sectionJson("samplingProfiles", "{\"ctx\":\"" + huge + "\",\"records\":[1]}")), "has " + frames + " frames");
    }

    /** A section that is present must be an array: an explicit null is not an empty section. */
    @Test
    public void rejectsAnExplicitNullSection() {
        for (String section : List.of("conditionalProfiles", "callCountProfiles", "virtualInvokeProfiles", "samplingProfiles")) {
            assertRejected(() -> parse("{\"version\":\"1.1.0\"," + TYPES_AND_METHODS + "\"" + section + "\":null}"), "'" + section + "' must be a JSON array");
        }
    }

    /** A document of exactly the size limit parses; one character more is rejected. */
    @Test
    public void boundsDocumentSize() throws IOException {
        String json = conditionalProfileJson("1.1.0", "{\"ctx\":\"1001:9\",\"records\":[20,0,10,53,1,1]}");
        Assert.assertEquals(1, new IprofParser().parse(new StringReader(json), json.length()).conditionalEntries().size());
        assertRejected(() -> new IprofParser().parse(new StringReader(json), json.length() - 1), "more than " + (json.length() - 1) + " characters");
    }

    /**
     * The default size limit applies to {@link IprofParser#parse(Reader)}: a document of
     * MAX_DOCUMENT_CHARS + 1 spaces fails on its size, without being held in memory.
     */
    @Test
    public void defaultParseBoundsDocumentSize() {
        Reader endless = new Reader() {
            /** The spaces still to be returned. */
            private long remaining = IprofFormat.MAX_DOCUMENT_CHARS + 1;

            @Override
            public int read(char[] buffer, int offset, int length) {
                if (remaining == 0) {
                    return -1;
                }
                int n = (int) Math.min(length, remaining);
                Arrays.fill(buffer, offset, offset + n, ' ');
                remaining -= n;
                return n;
            }

            @Override
            public void close() {
            }
        };
        assertRejected(() -> new IprofParser().parse(endless), "more than " + IprofFormat.MAX_DOCUMENT_CHARS + " characters");
    }

    /** A parse call that may throw, so that {@link #assertRejected} can run it. */
    private interface ThrowingParse {
        /**
         * Runs the parse.
         *
         * @throws IOException if the parse fails
         */
        void run() throws IOException;
    }

    /**
     * Checks that {@code parse} throws an {@link IprofFormatException} whose message contains
     * {@code expectedFragment}, and fails the test on success or on any other {@link IOException}.
     */
    private static void assertRejected(ThrowingParse parse, String expectedFragment) {
        try {
            parse.run();
            Assert.fail("expected IprofFormatException containing '" + expectedFragment + "'");
        } catch (IprofFormatException e) {
            Assert.assertTrue("message '" + e.getMessage() + "' should contain '" + expectedFragment + "'", e.getMessage().contains(expectedFragment));
        } catch (IOException e) {
            Assert.fail("unexpected IOException: " + e.getMessage());
        }
    }
}
