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

import org.graalvm.nativeimage.ImageInfo;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

/**
 * Runs only with {@code -XX:PGOSamplingIntervalMillis=0} in a {@code --pgo-instrument} image,
 * where the sampler must allocate no sample table, also for the main thread, which attaches
 * before the runtime options are parsed.
 */
public class StackSamplerOffNativeTest {

    @Test
    public void samplingOffAllocatesNoTable() throws InterruptedException {
        Assume.assumeTrue(ImageInfo.inImageCode());
        Assume.assumeTrue("a --pgo-instrument image that samples stacks", StackSampleRecorder.isPresent());
        Assume.assumeTrue("run with -XX:PGOSamplingIntervalMillis=0", StackSampleRecorder.Options.PGOSamplingIntervalMillis.getValue() == 0);
        Assert.assertTrue("this thread has a table", StackSampleRecorder.currentTableForTesting().isNull());
        Thread thread = new Thread(() -> Assert.assertTrue("a new thread has a table", StackSampleRecorder.currentTableForTesting().isNull()));
        thread.start();
        thread.join();
        Assert.assertEquals("tables allocated", 0, StackSampleRecorder.tableCountForTesting());
        Assert.assertEquals("bytes of tables", 0, StackSampleRecorder.tableBytesForTesting());
        Assert.assertEquals("threads with a table", 0, StackSampleRecorder.statistics(0).threads());
    }
}
