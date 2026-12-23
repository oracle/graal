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
package com.oracle.svm.hosted.codecompression;

import com.oracle.svm.core.codecompression.CompressedBytes;
import com.oracle.svm.core.codecompression.CodeCompressionSupport;
import com.oracle.svm.hosted.ProgressReporter;
import com.oracle.svm.hosted.ProgressReporterJsonHelper;
import com.oracle.svm.hosted.ProgressReporterJsonHelper.JsonMetric;

/**
 * Compressed code and data size and runtime reservation size in bytes. The reservation includes
 * executable code, shared data, and alignment padding.
 *
 * These metrics are currently not part of the build-output JSON schema and violate strict checks
 * against that schema.
 */
record CodeCompressionImageMetrics(long compressedBytesSize, long decompressedBytesSize) {

    private static final String CODE_COMPRESSION_BUCKET = "code_compression";

    static CodeCompressionImageMetrics from(CompressedBytes compressedBytes, CodeCompressionSupport support) {
        return new CodeCompressionImageMetrics(compressedBytes.getSizeInBytes(), support.getTotalDecompressedSize());
    }

    void record(ProgressReporter reporter) {
        reporter.recordJsonMetric(Metric.COMPRESSED_BYTES_SIZE, compressedBytesSize);
        reporter.recordJsonMetric(Metric.DECOMPRESSED_BYTES_SIZE, decompressedBytesSize);
    }

    private enum Metric implements JsonMetric {
        COMPRESSED_BYTES_SIZE(CODE_COMPRESSION_BUCKET, "compressed_bytes_size"),
        DECOMPRESSED_BYTES_SIZE(CODE_COMPRESSION_BUCKET, "decompressed_bytes_size");

        private final String bucket;
        private final String jsonKey;

        Metric(String bucket, String key) {
            this.bucket = bucket;
            this.jsonKey = key;
        }

        @Override
        public Object getValue(ProgressReporterJsonHelper helper) {
            return helper.getImageDetails(bucket, null, jsonKey);
        }

        @Override
        public boolean containsValue(ProgressReporterJsonHelper helper) {
            return helper.containsImageDetails(bucket, null, jsonKey);
        }

        @Override
        public void record(ProgressReporterJsonHelper helper, Object value) {
            helper.putImageDetails(bucket, null, jsonKey, value);
        }
    }
}
