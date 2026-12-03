/*
 * Copyright (c) 2024, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.driver;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import com.oracle.svm.hosted.imagelayer.LayerArchiveSupport;
import com.oracle.svm.shared.util.StringUtil;
import com.oracle.svm.shared.util.VMError;

public class LayerOptionsSupport extends IncludeOptionsSupport {

    private static final String ARG_FILE_REDIRECTION_ERROR = "The LayerCreate option no longer supports '@file' value redirection. " +
                    "Use an ordinary argument file containing complete options: 'native-image @layer-create.args', " +
                    "or 'Args = @layer-create.args' in native-image.properties. " +
                    "Regenerate or migrate saved bundles containing the old syntax.";

    public record LayerOption(Path fileName, ExtendedOption[] extendedOptions) {
        /**
         * Split a layer option into its components.
         */
        public static LayerOption parse(String layerOptionValue) {
            VMError.guarantee(!layerOptionValue.isEmpty());
            // Given an argument of form layer-file.nil,module=m1,package=p1
            // First get the list: [layer-file.nil, module=m1, package=p1]
            List<String> options = List.of(StringUtil.split(layerOptionValue, ","));
            if (options.stream().anyMatch(option -> option.stripLeading().startsWith("@"))) {
                throw new IllegalArgumentException(ARG_FILE_REDIRECTION_ERROR);
            }
            Stream<String> optionsStream = options.stream();
            String fileName;
            String first = options.getFirst();
            if (first.isEmpty() || first.endsWith(LayerArchiveSupport.LAYER_FILE_EXTENSION)) {
                // First entry is empty or valid filename -> skip from parsing and use as filename
                optionsStream = optionsStream.skip(1);
                fileName = first;
            } else {
                // Assume first entry holds ExtendedOption value and use empty string as fileName
                fileName = "";
            }
            ExtendedOption[] extendedOptions = optionsStream.map(ExtendedOption::parse).toArray(ExtendedOption[]::new);
            return new LayerOption(Path.of(fileName), extendedOptions);
        }
    }
}
