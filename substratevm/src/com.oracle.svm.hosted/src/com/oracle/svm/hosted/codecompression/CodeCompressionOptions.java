/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.codecompression;

import org.graalvm.collections.EconomicMap;
import org.graalvm.nativeimage.Platform;

import com.oracle.svm.core.util.UserError;
import com.oracle.svm.hosted.pltgot.PLTGOTOptions;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.option.SubstrateOptionsParser;

import jdk.graal.compiler.options.Option;
import jdk.graal.compiler.options.OptionKey;
import jdk.graal.compiler.options.OptionStability;
import jdk.graal.compiler.options.OptionType;

public final class CodeCompressionOptions {
    private static final int DEFAULT_CLUSTER_RUNTIME_SIZE_BYTES = 512 * 1024;

    public static final class ConcealedOptions {
        @Option(help = "Compresses part of the code to reduce image size. " +
                        "By default, considers all methods; profile-guided optimization limits selection to cold methods. " +
                        "May increase runtime memory use and startup time.", type = OptionType.Expert, stability = OptionStability.EXPERIMENTAL)//
        public static final HostedOptionKey<Boolean> EnableCodeCompression = new HostedOptionKey<>(false) {
            @Override
            protected void onValueUpdate(EconomicMap<OptionKey<?>, Object> values, Boolean oldValue, Boolean newValue) {
                super.onValueUpdate(values, oldValue, newValue);
                if (newValue) {
                    /* Code compression relies on the PLT/GOT feature so we turn it on automatically. */
                    PLTGOTOptions.EnablePLTGOT.update(values, true);
                }
            }
        };

        @Option(help = "Prints a code compression report with image layout and per-method code compression diagnostics.", type = OptionType.Debug)//
        public static final HostedOptionKey<Boolean> PrintCodeCompressionReport = new HostedOptionKey<>(false, optionKey -> {
            if (optionKey.hasBeenSet() && optionKey.getValue() && !EnableCodeCompression.getValue()) {
                throw UserError.invalidOptionValue(optionKey, optionKey.getValue(),
                                String.format("Requires %s", SubstrateOptionsParser.commandArgument(CodeCompressionOptions.ConcealedOptions.EnableCodeCompression, "+")));
            }
        });

        @Option(help = "Target uncompressed runtime size in bytes for compressed-code clusters. Use 0 to group all compressed methods into a single cluster.", type = OptionType.Expert, stability = OptionStability.EXPERIMENTAL)//
        public static final HostedOptionKey<Integer> CodeCompressionClusterUncompressedSize = new HostedOptionKey<>(DEFAULT_CLUSTER_RUNTIME_SIZE_BYTES,
                        CodeCompressionOptions::validateClusterSizeOption);
    }

    static boolean isCodeCompressionReportEnabled() {
        return ConcealedOptions.PrintCodeCompressionReport.getValue();
    }

    public static boolean isCodeCompressionEnabled() {
        return ConcealedOptions.EnableCodeCompression.getValue();
    }

    static int getClusterUncompressedSize() {
        return ConcealedOptions.CodeCompressionClusterUncompressedSize.getValue();
    }

    static boolean isPlatformSupported() {
        return Platform.includedIn(Platform.LINUX_AMD64.class) || Platform.includedIn(Platform.LINUX_AARCH64.class);
    }

    private static void validateClusterSizeOption(HostedOptionKey<?> optionKey) {
        if (optionKey.hasBeenSet() && !ConcealedOptions.EnableCodeCompression.getValue()) {
            throw UserError.invalidOptionValue(optionKey, (Number) optionKey.getValue(),
                            String.format("To specify compressed cluster size you must use %s", SubstrateOptionsParser.commandArgument(ConcealedOptions.EnableCodeCompression, "+")));
        }
        int value = ConcealedOptions.CodeCompressionClusterUncompressedSize.getValue();
        if (value < 0) {
            throw UserError.invalidOptionValue(optionKey, (Number) optionKey.getValue(), "The value must be greater than or equal to 0.");
        }
    }
}
