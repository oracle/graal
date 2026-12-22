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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.oracle.svm.core.Isolates;
import com.oracle.svm.core.thread.RecurringCallbackSupport;
import com.oracle.svm.guest.staging.jdk.RuntimeSupport;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.guest.staging.option.RuntimeOptionKey;
import com.oracle.svm.shared.util.TimeUtils;

import jdk.graal.compiler.options.Option;

/**
 * Writes the profile of a {@code --pgo-instrument} image when the application exits.
 * <p>
 * The teardown hook takes a snapshot of every enabled recorder (branches, switches, receiver and
 * monitor types, call counts and stack samples), writes all of them into one iprof file with
 * {@link IprofWriter} and, unless {@code -XX:-ProfilesDumpStatistics} is given, prints what the file
 * contains and what each recorder saw. It stops sampling in every thread and takes the snapshots
 * before it runs any instrumented code, so the file holds none of the dump's own work.
 * <p>
 * The recorders keep their shared counters and tables in global data of the process, so only the
 * first isolate of a process records and dumps a profile (see {@link ProfileRecordingIsolate}).
 */
public final class ProfileDumper {

    /** The run-time options of the profile dump. */
    public static final class Options {
        @Option(help = "File path for the profile produced by a --pgo-instrument image. %p is replaced by the process id and %t by the time of the dump in " +
                        "milliseconds, so that training runs with different process ids, or that end in different milliseconds, can write into one " +
                        "directory without overwriting each other. --pgo=<directory> merges every .iprof file in that directory. In containers every run " +
                        "may get the same process id, so use %t or a path per container there. A file that another process wrote after this process " +
                        "started is never replaced: the profile then goes to <name>-<pid>.iprof next to it, and the dump prints where. Only the first isolate " +
                        "of a process is profiled and writes a profile; a later isolate warns when it starts and records nothing.")//
        public static final RuntimeOptionKey<String> ProfilesDumpFile = new RuntimeOptionKey<>(IprofFormat.DEFAULT_FILE_NAME);

        @Option(help = "Print what the profile dump wrote, and what the stack sampler, the type recorder and the call-count recorder saw.")//
        public static final RuntimeOptionKey<Boolean> ProfilesDumpStatistics = new RuntimeOptionKey<>(true);
    }

    /**
     * Share of the stack samples, in percent, above which the dump warns that samples were dropped:
     * then the samples under-represent what the application ran after the tables filled up.
     */
    private static final int DROPPED_SAMPLES_WARNING_PERCENT = 1;

    private ProfileDumper() {
    }

    /**
     * The hook that writes the profile when the isolate tears down.
     *
     * @return a teardown hook that dumps the profile, for
     *         {@link RuntimeSupport#addTearDownHook(RuntimeSupport.Hook)}
     */
    public static RuntimeSupport.Hook getTeardownHook() {
        return _ -> dump();
    }

    /**
     * The time from which on a profile file counts as written by another process that ran while
     * this one did, which the dump must not replace: the start of this isolate, the first of the
     * process, rounded down to a whole second, since some file systems keep modification times in
     * whole seconds only. A profile written in the second before this process started counts as
     * such a profile too, so it is kept as well.
     */
    private static long freshSinceMillis() {
        long start = Isolates.getInitDoneTimeMillis();
        return start - start % 1000;
    }

    /** Replaces {@code %p} with the process id and {@code %t} with the current time in milliseconds. */
    static String expandDumpFilePattern(String pattern) {
        if (pattern.indexOf('%') < 0) {
            return pattern;
        }
        return pattern.replace("%p", Long.toString(ProcessHandle.current().pid())).replace("%t", Long.toString(TimeUtils.currentTimeMillis()));
    }

    private static void dump() {
        if (!ProfileRecordingIsolate.records()) {
            return;
        }
        /*
         * The dump runs instrumented JDK code (collections, sorting, string building), which the
         * recorders count like application code. So before any of it runs, sampling stops in every
         * thread and every recorder takes its snapshot, all at one safepoint, so that the sections
         * of the profile agree with each other.
         */
        try {
            ProfileSnapshotOperation.takeForDump();
        } catch (Throwable exception) {
            /* Out of memory, for example; the isolate still tears down, without a profile. */
            Log.log().string("[PGO] could not take the profile snapshot: ").exception(exception).newline();
            return;
        }

        String fileName = Options.ProfilesDumpFile.getValue();
        if (fileName == null || fileName.isEmpty()) {
            fileName = IprofFormat.DEFAULT_FILE_NAME;
        }
        fileName = expandDumpFilePattern(fileName);
        try {
            List<BranchProfileKey> branchKeys = BranchProfileRecorder.isEnabled() ? BranchProfileRecorder.getKeys() : List.of();
            List<SwitchProfileKey> switchKeys = SwitchProfileRecorder.isEnabled() ? SwitchProfileRecorder.getKeys() : List.of();
            List<CallCountProfileKey> callCountKeys = CallCountProfileRecorder.isEnabled() ? CallCountProfileRecorder.getKeys() : List.of();
            List<StackSampleRecorder.DecodedSample> stackSamples = decodeStackSamples();
            List<TypeProfileRecorder.DecodedReceiverProfile> receiverProfiles = List.of();
            /*
             * Null, not an empty map, while monitor profiling is off. The writer then leaves
             * monitorProfiles out of the file, whereas an empty map writes an empty section, which
             * says that monitors were recorded and none was entered. For receivers no such
             * difference exists: the writer leaves virtualInvokeProfiles out when the list is empty.
             */
            Map<String, Long> monitorProfiles = null;
            if (TypeProfileRecorder.isEnabled()) {
                TypeProfileRecorder.DecodedTypeProfiles profiles = TypeProfileRecorder.decodeProfiles();
                receiverProfiles = profiles.receiverProfiles();
                if (TypeProfileRecorder.monitorProfilesEnabled()) {
                    monitorProfiles = profiles.monitorProfiles();
                }
            }

            Path profilePath = Path.of(fileName);
            Path parent = profilePath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            IprofWriter.WrittenProfile written = IprofWriter.write(profilePath, freshSinceMillis(), branchKeys, stackSamples, receiverProfiles, callCountKeys,
                            switchKeys, monitorProfiles);
            IprofWriter.DumpStatistics statistics = written.statistics();
            if (!written.path().equals(profilePath)) {
                Log.log().string("[PGO] '").string(fileName).string("' holds a profile that another process wrote after this one started; wrote the profile to '")
                                .string(written.path().toString()).string("' instead").newline();
            }
            if (Options.ProfilesDumpStatistics.getValue()) {
                printStatistics(written.path().toString(), statistics, stackSamples.size());
            }
            printWarnings(statistics, stackSamples.size());
        } catch (Throwable exception) {
            /* The writer replaces the previous profile only with a complete one, so that one is still in place. */
            Log.log().string("[PGO] could not write profile '").string(fileName).string("': ").exception(exception).newline();
        }
    }

    /**
     * The decoded stack samples. A failure, such as running out of memory, loses the stack samples
     * only, not the other sections of the profile; the decoding already contains a failure to one
     * table and counts it, so this catches what is left, in the merge and the sort.
     */
    private static List<StackSampleRecorder.DecodedSample> decodeStackSamples() {
        try {
            return StackSampleRecorder.hasSamples() ? StackSampleRecorder.decodeSamples() : List.of();
        } catch (Throwable exception) {
            Log.log().string("[PGO] warning: could not decode the stack samples, the profile has none: ").exception(exception).newline();
            return List.of();
        }
    }

    /** Warns about what makes the profile less accurate, whether or not the statistics are printed. */
    private static void printWarnings(IprofWriter.DumpStatistics statistics, int decodedStacks) {
        if (statistics.skippedEntries() > 0) {
            Log.log().string("[PGO] warning: left out ").signed(statistics.skippedEntries()).string(" profile entries whose calling contexts hold a method with a malformed descriptor")
                            .newline();
        }
        if (StackSampleRecorder.hasSamples()) {
            StackSampleRecorder.Statistics sampling = StackSampleRecorder.statistics(decodedStacks);
            if (sampling.dropped() * 100 > sampling.samples() * DROPPED_SAMPLES_WARNING_PERCENT) {
                Log.log().string("[PGO] warning: dropped ").signed(sampling.dropped()).string(" of ").signed(sampling.samples()).string(" stack samples (")
                                .signed(sampling.dropped() * 100 / sampling.samples()).string("%) because the sample tables of their threads were full; ")
                                .string("the samples under-represent what ran after that").newline();
            }
        }
        if (StackSampleRecorder.failedTables() > 0) {
            Log.log().string("[PGO] warning: could not decode the stack samples of ").signed(StackSampleRecorder.failedTables())
                            .string(" sample tables, so those samples are missing from the profile").newline();
        }
        if (RecurringCallbackSupport.isBackgroundCallbackDisplaced() && StackSampleRecorder.isPresent()) {
            Log.log().string("[PGO] warning: another recurring callback (JFR execution sampling or Threading.registerRecurringCallback) took the callback slot of the stack sampler on some threads, ")
                            .string(StackSampleRecorder.hasSamples() ? "so their samples are missing" : "so the profile has no stack samples").newline();
        }
        if (StackSampleRecorder.threadsWithoutTable() > 0) {
            Log.log().string("[PGO] warning: ").signed(StackSampleRecorder.threadsWithoutTable())
                            .string(" threads took no stack samples because no native memory was left for their sample table").newline();
        }
        if (BranchProfileRecorder.isEnabled() && BranchProfileThreadCounters.threadsWithoutBlock() > 0) {
            Log.log().string("[PGO] warning: ").signed(BranchProfileThreadCounters.threadsWithoutBlock())
                            .string(" threads counted branches in the shared counters because no native memory was left for their own; those counts can be too low").newline();
        }
    }

    /** Prints what the profile file holds, then what each enabled recorder saw while the application ran. */
    private static void printStatistics(String fileName, IprofWriter.DumpStatistics statistics, int decodedStacks) {
        Log.log().string("[PGO] wrote profile '").string(fileName).string("': conditional contexts=").signed(statistics.conditionalProfiles())
                        .string(", receiver contexts=").signed(statistics.receiverProfiles())
                        .string(", call-count contexts=").signed(statistics.callCountProfiles())
                        .string(", switch contexts=").signed(statistics.switchProfiles())
                        .string(", monitor types=").signed(statistics.monitorTypes())
                        .string(", monitor events=").signed(statistics.monitorEvents())
                        .string(", methods=").signed(statistics.methods())
                        .string(", types=").signed(statistics.types())
                        .string(", branch events=").signed(statistics.branchEvents()).newline();
        if (StackSampleRecorder.hasSamples()) {
            StackSampleRecorder.Statistics sampling = StackSampleRecorder.statistics(decodedStacks);
            Log.log().string("[PGO] stack samples=").signed(sampling.samples()).string(", threads=").signed(sampling.threads())
                            .string(", decoded stacks=").signed(sampling.decodedStacks()).string(", truncated=").signed(sampling.truncated())
                            .string(", dropped=").signed(sampling.dropped()).string(", unresolved addresses=").signed(sampling.unresolvedAddresses())
                            .string(", cut at code outside the image=").signed(sampling.cutSamples()).string(", discarded=").signed(sampling.discardedSamples())
                            .string(", threads without table=").signed(sampling.threadsWithoutTable())
                            .string(", tables not decoded=").signed(sampling.failedTables()).newline();
        }
        if (TypeProfileRecorder.isEnabled()) {
            TypeProfileRecorder.Statistics types = TypeProfileRecorder.statistics();
            Log.log().string("[PGO] dynamic type profiles: receiver sites=").signed(types.receiverSites())
                            .string(", receiver events=").signed(types.receiverEvents())
                            .string(", monitor events=").signed(types.monitorEvents())
                            .string(", total events=").signed(types.events())
                            .string(", dropped=").signed(types.dropped())
                            .string(", unknown receivers=").signed(types.unknownReceivers())
                            .string(", unknown monitors=").signed(types.unknownMonitors()).newline();
        }
        if (CallCountProfileRecorder.isEnabled()) {
            CallCountProfileRecorder.Statistics calls = CallCountProfileRecorder.statistics();
            Log.log().string("[PGO] call counts: call edges=").signed(calls.callEdges()).string(", events=").signed(calls.events())
                            .string(", attributed=").signed(calls.attributedEvents()).string(", keys=").signed(calls.keys()).string(", mapped keys=").signed(calls.mappedKeys())
                            .string(", dropped=").signed(calls.dropped()).newline();
        }
    }
}
