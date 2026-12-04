/*
 * Copyright (c) 2024, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * The Universal Permissive License (UPL), Version 1.0
 *
 * Subject to the condition set forth below, permission is hereby granted to any
 * person obtaining a copy of this software, associated documentation and/or
 * data (collectively the "Software"), free of charge and under any and all
 * copyright rights in the Software, and any and all patent rights owned or
 * freely licensable by each licensor hereunder covering either (i) the
 * unmodified Software as contributed to or provided by such licensor, or (ii)
 * the Larger Works (as defined below), to deal in both
 *
 * (a) the Software, and
 *
 * (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
 * one is included with the Software each a "Larger Work" to which the Software
 * is contributed by such licensors),
 *
 * without restriction, including without limitation the rights to copy, create
 * derivative works of, display, perform, and distribute the Software and make,
 * use, sell, offer for sale, import, export, have made, and have sold the
 * Software and the Larger Work(s), and to sublicense the foregoing rights on
 * either these or other terms.
 *
 * This license is subject to the following condition:
 *
 * The above copyright notice and either this complete permission notice or at a
 * minimum a reference to the UPL must be included in all copies or substantial
 * portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package org.graalvm.nativebridge.processor.test.marshaller;

import org.graalvm.nativebridge.ForeignObject;
import org.graalvm.nativebridge.GenerateHotSpotToNativeBridge;
import org.graalvm.nativebridge.GenerateNativeToHotSpotBridge;
import org.graalvm.nativebridge.GenerateNativeToNativeBridge;
import org.graalvm.nativebridge.GenerateProcessToProcessBridge;
import org.graalvm.nativebridge.In;
import org.graalvm.nativebridge.Out;

@GenerateProcessToProcessBridge(factory = ForeignServiceFactory.class)
@GenerateHotSpotToNativeBridge(factory = ForeignServiceFactory.class)
@GenerateNativeToNativeBridge(factory = ForeignServiceFactory.class)
@GenerateNativeToHotSpotBridge(factory = ForeignServiceFactory.class)
abstract class ForeignPointTest implements PointTest, ForeignObject {

    @Override
    public abstract int[] reverse(@Out(arrayOffsetParameter = "from", arrayLengthParameter = "len") int[] args, int from, int len);

    @Override
    public abstract int updateRange(
                    @In(arrayOffsetParameter = "offset", arrayLengthParameter = "count") @Out(arrayOffsetParameter = "offset", arrayLengthParameter = "count", trimToResult = true) int[] data,
                    int offset, int count);

    @Override
    public abstract Point in(Point point);

    @Override
    public abstract Point out(Point point);

    @Override
    public abstract Point inout(@In @Out Point point);

    @Override
    public abstract Point[] arrin(Point[] points);

    @Override
    public abstract Point[] arrinLen(@In(arrayLengthParameter = "len") Point[] points, int len);

    @Override
    public abstract Point[] arrinRange(@In(arrayOffsetParameter = "index", arrayLengthParameter = "length") Point[] points, int index, int length);

    @Override
    public abstract Point[] arrout(@Out Point[] points);

    @Override
    public abstract Point[] arroutLen(@Out(arrayLengthParameter = "len") Point[] point, int len);

    @Override
    public abstract Point[] arroutRange(@Out(arrayOffsetParameter = "index", arrayLengthParameter = "length") Point[] points, int index, int length);

    @Override
    public abstract Point[] arrinout(@In @Out Point[] point);

    @Override
    public abstract Point[] arrinoutRange(@In(arrayOffsetParameter = "index", arrayLengthParameter = "length") @Out(arrayOffsetParameter = "index", arrayLengthParameter = "length") Point[] points,
                    int index, int length);

    @Override
    public abstract int arroutres(@Out(trimToResult = true) Point[] points);
}
