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

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.hosted.pgo.IprofParser;
import com.oracle.svm.hosted.pgo.IprofParser.ConditionalEntry;
import com.oracle.svm.hosted.pgo.IprofParser.ParsedIprofProfile;

public class IprofWriterTest {

    @Test
    public void emittedProfileRoundTripsThroughParser() throws Exception {
        BranchProfileKey key = BranchProfileRecorder.create(
                        context(new String[]{"Lexample/WriterTest;.run(I[Ljava/lang/String;)V", "Lexample/WriterTestRoot;.main([Ljava/lang/String;)V"},
                                        new int[]{11, 29}), 17, 23, "IntegerEqualsNode", 0L);
        BranchProfileRecorder.incrementHosted(key.getCounterIndex(), true);
        BranchProfileRecorder.incrementHosted(key.getCounterIndex(), true);
        BranchProfileRecorder.incrementHosted(key.getCounterIndex(), true);
        BranchProfileRecorder.incrementHosted(key.getCounterIndex(), false);

        Written written = writeBranches(List.of(key));
        ParsedIprofProfile parsed = written.parse();

        Assert.assertEquals("1.1.0", parsed.version());
        Assert.assertFalse(parsed.monitorProfilesRecorded());
        Assert.assertEquals(2, parsed.methodsById().size());
        Assert.assertEquals(5, parsed.typeNamesById().size());
        Assert.assertEquals(1, parsed.conditionalEntries().size());
        ConditionalEntry entry = parsed.conditionalEntries().getFirst();
        Assert.assertEquals(2, entry.context().size());
        Assert.assertArrayEquals(new long[]{17, 0, 3, 23, 1, 1}, entry.records());
        Assert.assertEquals(1, written.statistics().conditionalProfiles());
        Assert.assertEquals(4, written.statistics().branchEvents());
        /* Without samples, call counts, receivers or monitors the file has only the base sections. */
        Assert.assertFalse(written.json().contains("\"samplingProfiles\""));
    }

    /* A loop header's peeled guard and its in-loop exit are two physical copies of one bytecode branch. */
    @Test
    public void sameSuccessorPhysicalCopiesSumIntoOneEntry() throws Exception {
        String[] methods = {"Lexample/LoopTest;.scan()V"};
        int[] bcis = {27};
        BranchProfileKey guard = BranchProfileRecorder.create(context(methods, bcis), 71, 30, "IntegerLessThanNode", 5L);
        BranchProfileKey loopExit = BranchProfileRecorder.create(context(methods, bcis), 71, 30, "IntegerLessThanNode", 6L);
        BranchProfileKey negated = BranchProfileRecorder.create(context(methods, bcis), 30, 71, "IntegerLessThanNode", 7L);
        BranchProfileRecorder.incrementHosted(guard.getCounterIndex(), false);           // entered once (71 = exit, 30 = body)
        for (int i = 0; i < 9; i++) {
            BranchProfileRecorder.incrementHosted(loopExit.getCounterIndex(), false);  // 9 more iterations
        }
        BranchProfileRecorder.incrementHosted(loopExit.getCounterIndex(), true);       // 1 exit
        BranchProfileRecorder.incrementHosted(negated.getCounterIndex(), true);        // swapped successors: true = body

        Written written = writeBranches(List.of(guard, loopExit, negated));
        ParsedIprofProfile parsed = written.parse();

        Assert.assertEquals(1, written.statistics().conditionalProfiles());
        long[] records = parsed.conditionalEntries().getFirst().records();
        java.util.Map<Long, Long> countByBci = java.util.Map.of(records[0], records[2], records[3], records[5]);
        Assert.assertEquals(Long.valueOf(1), countByBci.get(71L));
        Assert.assertEquals(Long.valueOf(11), countByBci.get(30L));
    }

    /* Sampled stacks are written innermost first; hidden-class names round-trip through the binary name form. */
    @Test
    public void samplingProfilesRoundTripIncludingHiddenClassNames() throws Exception {
        BranchProfileKey key = BranchProfileRecorder.create(context(new String[]{"Lexample/SampleTest;.work()V"}, new int[]{3}), 5, 9, "IntegerEqualsNode", 0L);
        BranchProfileRecorder.incrementHosted(key.getCounterIndex(), true);
        String lambdaRun = "Lexample/SampleTest$$Lambda.0xabc123;.run()V";
        StackSampleRecorder.DecodedSample sample = new StackSampleRecorder.DecodedSample(
                        context(new String[]{"Lexample/SampleTest;.work()V", lambdaRun}, new int[]{12, 4}), 77);

        Written written = write(List.of(key), List.of(sample), List.of(), List.of(), List.of(), null);
        String json = written.json();
        Assert.assertTrue(json.contains("\"samplingProfiles\""));
        Assert.assertTrue("binary name uses a slash inside the hidden class name", json.contains("example.SampleTest$$Lambda/0xabc123"));

        ParsedIprofProfile parsed = written.parse();
        Assert.assertEquals(1, parsed.samplingEntries().size());
        IprofParser.SamplingEntry entry = parsed.samplingEntries().getFirst();
        Assert.assertEquals(77, entry.count());
        Assert.assertEquals(2, entry.context().size());
        Assert.assertEquals(12, entry.context().get(0).bci());
        IprofParser.ProfileMethod caller = parsed.methodsById().get(entry.context().get(1).methodId());
        Assert.assertEquals(lambdaRun, com.oracle.svm.hosted.pgo.profiles.IprofProfileResolver.descriptorForProfileMethod(caller, parsed.typeNamesById()));
    }

    /* A stack the sampler cut is written with "truncated": true, a complete one without the key. */
    @Test
    public void truncatedSamplesAreMarked() throws Exception {
        BranchProfileKey key = BranchProfileRecorder.create(context(new String[]{"Lexample/SampleTest;.work()V"}, new int[]{3}), 5, 9, "IntegerEqualsNode", 0L);
        BranchProfileRecorder.incrementHosted(key.getCounterIndex(), true);
        StackSampleRecorder.DecodedSample cut = new StackSampleRecorder.DecodedSample(context(new String[]{"Lexample/SampleTest;.work()V", "Lexample/SampleTest;.run()V"}, new int[]{12, 4}), 7, true);
        StackSampleRecorder.DecodedSample complete = new StackSampleRecorder.DecodedSample(context(new String[]{"Lexample/SampleTest;.work()V"}, new int[]{12}), 3);

        Written written = write(List.of(key), List.of(cut, complete), List.of(), List.of(), List.of(), null);
        ParsedIprofProfile parsed = written.parse();

        Assert.assertEquals(1, written.json().split("\"truncated\"", -1).length - 1);
        Assert.assertEquals(2, parsed.samplingEntries().size());
        Assert.assertTrue(parsed.samplingEntries().stream().filter(e -> e.context().size() == 2).findFirst().orElseThrow().truncated());
        Assert.assertFalse(parsed.samplingEntries().stream().filter(e -> e.context().size() == 1).findFirst().orElseThrow().truncated());
    }

    /* Copies routed to different successors are not the same branch anymore; the context is left out. */
    @Test
    public void conflictingPhysicalSitesAreOmitted() throws Exception {
        String[] methods = {"Lexample/CollisionTest;.branch()V"};
        int[] bcis = {12};
        BranchProfileKey first = BranchProfileRecorder.create(context(methods, bcis), 20, 40, "IntegerEqualsNode", 11L);
        BranchProfileKey second = BranchProfileRecorder.create(context(methods, bcis), 30, 50, "IntegerEqualsNode", 22L);
        BranchProfileRecorder.incrementHosted(first.getCounterIndex(), true);
        BranchProfileRecorder.incrementHosted(second.getCounterIndex(), false);

        Written written = writeBranches(List.of(first, second));
        ParsedIprofProfile parsed = written.parse();

        Assert.assertEquals(0, written.statistics().conditionalProfiles());
        Assert.assertTrue(parsed.conditionalEntries().isEmpty());
    }

    @Test
    public void differentConditionsWithUnknownSuccessorsGetNoEntry() throws Exception {
        /* Branches inside an inlined intrinsic: the successors carry no bytecode position. */
        String[] methods = {"Ljava/lang/String;.equals(Ljava/lang/Object;)Z", "Lexample/UnknownSuccessorTest;.parse()V"};
        int[] bcis = {-1, 300};
        BranchProfileKey lengthCheck = BranchProfileRecorder.create(context(methods, bcis), -1, -1, "IntegerEqualsNode", 1L);
        BranchProfileKey nullCheck = BranchProfileRecorder.create(context(methods, bcis), -1, -1, "IsNullNode", 2L);
        for (int i = 0; i < 3; i++) {
            BranchProfileRecorder.incrementHosted(lengthCheck.getCounterIndex(), true);
            BranchProfileRecorder.incrementHosted(nullCheck.getCounterIndex(), false);
        }

        Written written = writeBranches(List.of(lengthCheck, nullCheck));
        ParsedIprofProfile parsed = written.parse();

        /* Summing them would say 3:3 for a branch that is really 3:0 and another that is 0:3. */
        Assert.assertEquals(0, written.statistics().conditionalProfiles());
        Assert.assertTrue(parsed.conditionalEntries().isEmpty());
    }

    @Test
    public void sameConditionCopiesWithUnknownSuccessorsStillSum() throws Exception {
        String[] methods = {"Ljava/lang/String;.equals(Ljava/lang/Object;)Z", "Lexample/UnknownSuccessorTest;.scan()V"};
        int[] bcis = {-1, 44};
        BranchProfileKey first = BranchProfileRecorder.create(context(methods, bcis), -1, -1, "IntegerEqualsNode", 7L);
        BranchProfileKey copy = BranchProfileRecorder.create(context(methods, bcis), -1, -1, "IntegerEqualsNode", 7L);
        BranchProfileRecorder.incrementHosted(first.getCounterIndex(), true);
        BranchProfileRecorder.incrementHosted(copy.getCounterIndex(), true);
        BranchProfileRecorder.incrementHosted(copy.getCounterIndex(), false);

        Written written = writeBranches(List.of(first, copy));
        ParsedIprofProfile parsed = written.parse();

        Assert.assertEquals(1, written.statistics().conditionalProfiles());
        Assert.assertEquals(1, parsed.conditionalEntries().size());
    }

    @Test
    public void identicalPhysicalSitesAggregateDeterministically() throws Exception {
        String[] methods = {"Lexample/AggregateTest;.branch()V"};
        int[] bcis = {7};
        BranchProfileKey first = BranchProfileRecorder.create(context(methods, bcis), 10, 20, "IntegerLessThanNode", 33L);
        BranchProfileKey second = BranchProfileRecorder.create(context(methods, bcis), 10, 20, "IntegerLessThanNode", 33L);
        BranchProfileRecorder.incrementHosted(first.getCounterIndex(), true);
        BranchProfileRecorder.incrementHosted(second.getCounterIndex(), true);
        BranchProfileRecorder.incrementHosted(second.getCounterIndex(), false);

        Written written = writeBranches(List.of(first, second));
        ParsedIprofProfile parsed = written.parse();

        Assert.assertEquals(1, written.statistics().conditionalProfiles());
        Assert.assertArrayEquals(new long[]{10, 0, 2, 20, 1, 1}, parsed.conditionalEntries().getFirst().records());
    }

    @Test
    public void outputIsDeterministicAndOmitsUnexecutedCounters() throws Exception {
        BranchProfileKey active = BranchProfileRecorder.create(
                        context(new String[]{"Lexample/DeterminismTest;.active()I"}, new int[]{7}), 10, 20, "IntegerEqualsNode", 0L);
        BranchProfileKey inactive = BranchProfileRecorder.create(
                        context(new String[]{"Lexample/DeterminismTest;.inactive()I"}, new int[]{8}), 30, 40, "IntegerEqualsNode", 0L);
        BranchProfileRecorder.incrementHosted(active.getCounterIndex(), false);

        Written first = writeBranches(List.of(inactive, active));
        Written second = writeBranches(List.of(inactive, active));

        Assert.assertEquals(first.json(), second.json());
        Assert.assertEquals(1, first.statistics().conditionalProfiles());
        ParsedIprofProfile parsed = first.parse();
        Assert.assertEquals(1, parsed.conditionalEntries().size());
        Assert.assertArrayEquals(new long[]{10, 0, 0, 20, 1, 1}, parsed.conditionalEntries().getFirst().records());
    }

    @Test
    public void monitorProfilesRoundTripThroughParser() throws Exception {
        Written written = write(List.of(), List.of(), List.of(), List.of(), List.of(), Map.of("Ljava/lang/String;", 7L, "Ljava/lang/Integer;", 3L));
        ParsedIprofProfile parsed = written.parse();

        Assert.assertTrue(parsed.monitorProfilesRecorded());
        Assert.assertEquals(1, parsed.monitorEntries().size());
        IprofParser.MonitorEntry entry = parsed.monitorEntries().getFirst();
        Map<String, Long> counts = new java.util.HashMap<>();
        for (int i = 0; i < entry.records().length; i += 2) {
            counts.put(parsed.typeNamesById().get((int) entry.records()[i]), entry.records()[i + 1]);
        }
        Assert.assertEquals(Map.of("java.lang.String", 7L, "java.lang.Integer", 3L), counts);
        Assert.assertEquals(2, written.statistics().monitorTypes());
        Assert.assertEquals(10, written.statistics().monitorEvents());
    }

    @Test
    public void emptyMonitorProfilesSectionPreservesRecordedCategory() throws Exception {
        Written written = write(List.of(), List.of(), List.of(), List.of(), List.of(), Map.of());
        ParsedIprofProfile parsed = written.parse();

        Assert.assertTrue(parsed.monitorProfilesRecorded());
        Assert.assertTrue(parsed.monitorEntries().isEmpty());
        Assert.assertEquals(0, written.statistics().monitorTypes());
        Assert.assertEquals(0, written.statistics().monitorEvents());
    }

    @Test
    public void typeProfileRecorderSeparatesMonitorAndInvokeTypes() {
        String method = "Lexample/RecorderSeparationTest;.invoke()V";
        int receiverTypeId = 0x6f000001;
        int monitorTypeId = 0x6f000002;
        TypeProfileKey receiverKey = TypeProfileRecorder.createReceiverKey(context(new String[]{method}, new int[]{17}), new int[]{receiverTypeId}, new String[]{"Lexample/InvokeType;"});
        TypeProfileKey monitorKey = TypeProfileRecorder.monitorKey();
        Assert.assertSame(monitorKey, TypeProfileRecorder.monitorKey());
        TypeProfileRecorder.registerTypeDescriptor(monitorTypeId, "Lexample/MonitorType;");
        TypeProfileRecorder.recordType(receiverKey.siteIndex(), receiverTypeId);
        TypeProfileRecorder.recordType(receiverKey.siteIndex(), receiverTypeId);
        TypeProfileRecorder.recordType(monitorKey.siteIndex(), monitorTypeId);
        TypeProfileRecorder.recordType(monitorKey.siteIndex(), monitorTypeId);
        TypeProfileRecorder.recordType(monitorKey.siteIndex(), monitorTypeId);

        TypeProfileRecorder.prepareSnapshot();
        TypeProfileRecorder.DecodedTypeProfiles decoded = TypeProfileRecorder.decodeProfiles();
        TypeProfileRecorder.DecodedReceiverProfile receivers = decoded.receiverProfiles().stream()
                        .filter(profile -> profile.context().length == 1 && method.equals(profile.context()[0].methodDescriptor()))
                        .findFirst().orElseThrow();
        Map<String, Long> monitors = decoded.monitorProfiles();
        Assert.assertEquals(Map.of("Lexample/InvokeType;", 2L), receivers.countsByTypeDescriptor());
        Assert.assertEquals(Long.valueOf(3), monitors.get("Lexample/MonitorType;"));
        Assert.assertFalse(receivers.countsByTypeDescriptor().containsKey("Lexample/MonitorType;"));
        Assert.assertFalse(monitors.containsKey("Lexample/InvokeType;"));
    }

    @Test
    public void receiverProfilesRoundTripThroughParser() throws Exception {
        BranchProfileKey key = BranchProfileRecorder.create(context(new String[]{"Lexample/ReceiverTest;.run()V"}, new int[]{3}), 5, 9, "IntegerEqualsNode", 0L);
        TypeProfileRecorder.DecodedReceiverProfile receivers = new TypeProfileRecorder.DecodedReceiverProfile(
                        context(new String[]{"Lexample/ReceiverTest;.run()V"}, new int[]{17}), Map.of("Ljava/lang/String;", 7L, "Ljava/lang/Integer;", 3L));

        Written written = write(List.of(key), List.of(), List.of(receivers), List.of(), List.of(), null);
        ParsedIprofProfile parsed = written.parse();

        Assert.assertEquals(1, written.statistics().receiverProfiles());
        Assert.assertEquals(1, parsed.virtualInvokeEntries().size());
        IprofParser.VirtualInvokeEntry entry = parsed.virtualInvokeEntries().getFirst();
        Map<String, Long> counts = new java.util.HashMap<>();
        for (int i = 0; i < entry.records().length; i += 2) {
            counts.put(parsed.typeNamesById().get((int) entry.records()[i]), entry.records()[i + 1]);
        }
        Assert.assertEquals(Map.of("java.lang.String", 7L, "java.lang.Integer", 3L), counts);
    }

    @Test
    public void callCountProfilesRoundTripAndAggregatePhysicalCopies() throws Exception {
        String[] methods = {"Lexample/CallCountTest;.callee()V", "Lexample/CallCountTest;.caller()V"};
        int[] bcis = {0, 14};
        CallCountProfileKey first = CallCountProfileRecorder.create(context(methods, bcis));
        CallCountProfileKey second = CallCountProfileRecorder.create(context(methods, bcis));
        CallCountProfileRecorder.incrementHosted(first.counterIndex());
        CallCountProfileRecorder.incrementHosted(second.counterIndex());
        CallCountProfileRecorder.incrementHosted(second.counterIndex());
        CallCountProfileRecorder.prepareSnapshot();

        Written written = write(List.of(), List.of(), List.of(), List.of(first, second), List.of(), null);
        ParsedIprofProfile parsed = written.parse();

        Assert.assertEquals(1, written.statistics().callCountProfiles());
        Assert.assertEquals(1, parsed.callCountEntries().size());
        Assert.assertEquals(3, parsed.callCountEntries().getFirst().count());
        Assert.assertEquals(2, parsed.callCountEntries().getFirst().context().size());
    }

    @Test
    public void switchSuccessorsRoundTripThroughConditionalProfiles() throws Exception {
        SwitchProfileKey key = SwitchProfileRecorder.create(context(new String[]{"Lexample/SwitchTest;.choose(I)I"}, new int[]{4}), new int[]{10, 20, 30});
        CallCountProfileRecorder.incrementHosted(key.counterIndex(0));
        CallCountProfileRecorder.incrementHosted(key.counterIndex(1));
        CallCountProfileRecorder.incrementHosted(key.counterIndex(1));
        CallCountProfileRecorder.incrementHosted(key.counterIndex(2));
        CallCountProfileRecorder.incrementHosted(key.counterIndex(2));
        CallCountProfileRecorder.incrementHosted(key.counterIndex(2));
        CallCountProfileRecorder.prepareSnapshot();

        Written written = write(List.of(), List.of(), List.of(), List.of(), List.of(key), null);
        ParsedIprofProfile parsed = written.parse();

        Assert.assertEquals(1, written.statistics().switchProfiles());
        Assert.assertEquals(1, parsed.conditionalEntries().size());
        Assert.assertArrayEquals(new long[]{10, 0, 1, 20, 1, 2, 30, 2, 3}, parsed.conditionalEntries().getFirst().records());
    }

    @Test
    public void rewiredSwitchCopiesAreOmittedAsAmbiguous() throws Exception {
        String[] methods = {"Lexample/AmbiguousSwitchTest;.choose(I)I"};
        int[] bcis = {4};
        SwitchProfileKey first = SwitchProfileRecorder.create(context(methods, bcis), new int[]{10, 20, 30});
        SwitchProfileKey rewired = SwitchProfileRecorder.create(context(methods, bcis), new int[]{10, 25, 30});
        CallCountProfileRecorder.incrementHosted(first.counterIndex(0));
        CallCountProfileRecorder.incrementHosted(rewired.counterIndex(0));
        CallCountProfileRecorder.prepareSnapshot();

        Written written = write(List.of(), List.of(), List.of(), List.of(), List.of(first, rewired), null);
        ParsedIprofProfile parsed = written.parse();

        Assert.assertEquals(0, written.statistics().switchProfiles());
        Assert.assertTrue(parsed.conditionalEntries().isEmpty());
    }

    /** What one write produced: the statistics and the text of the file. */
    private record Written(IprofWriter.DumpStatistics statistics, String json) {
        ParsedIprofProfile parse() throws IOException {
            return new IprofParser().parse(new StringReader(json));
        }
    }

    /**
     * Writes the profiles into a temporary file with {@link IprofWriter#write}, the one write the
     * profile dump uses, and reads the file back. A null monitor map omits {@code monitorProfiles}.
     */
    private static Written write(List<BranchProfileKey> branchKeys, List<StackSampleRecorder.DecodedSample> stackSamples,
                    List<TypeProfileRecorder.DecodedReceiverProfile> receiverProfiles, List<CallCountProfileKey> callCountKeys,
                    List<SwitchProfileKey> switchKeys, Map<String, Long> monitorProfiles) throws IOException {
        Path file = Files.createTempFile("iprof-writer-test", ".iprof");
        try {
            /* No file counts as written by another process that ran at the same time, so the write replaces the empty temporary file. */
            IprofWriter.WrittenProfile written = IprofWriter.write(file, Long.MAX_VALUE, branchKeys, stackSamples, receiverProfiles, callCountKeys, switchKeys, monitorProfiles);
            Assert.assertEquals(file, written.path());
            return new Written(written.statistics(), Files.readString(file));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    /** Writes branch profiles only, as an image does with every other recorder disabled. */
    private static Written writeBranches(List<BranchProfileKey> branchKeys) throws IOException {
        return write(branchKeys, List.of(), List.of(), List.of(), List.of(), null);
    }

    /** A calling context from method descriptors and BCIs, innermost frame first. */
    private static ProfileFrame[] context(String[] methods, int[] bcis) {
        ProfileFrame[] frames = new ProfileFrame[methods.length];
        for (int i = 0; i < methods.length; i++) {
            frames[i] = new ProfileFrame(methods[i], bcis[i]);
        }
        return frames;
    }
}
