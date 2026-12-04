/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.polyglot.isolate;

import com.oracle.truffle.polyglot.isolate.PolyglotMarshallerConfig.FileAttributeMap;
import com.oracle.truffle.polyglot.isolate.PolyglotMarshallerConfig.FileAttributeValue;

import org.graalvm.nativebridge.AlwaysByRemoteReference;
import org.graalvm.nativebridge.ByLocalReference;
import org.graalvm.nativebridge.ByRemoteReference;
import org.graalvm.nativebridge.ForeignObject;
import org.graalvm.nativebridge.GenerateNativeToHotSpotBridge;
import org.graalvm.nativebridge.GenerateProcessToProcessBridge;
import org.graalvm.nativebridge.IsolateDeathHandler;
import org.graalvm.nativebridge.ReceiverMethod;
import org.graalvm.polyglot.io.FileSystem;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.DirectoryStream.Filter;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.util.Map;
import java.util.Set;

@AlwaysByRemoteReference(type = Path.class, startPointClass = ForeignPath.class)
@GenerateNativeToHotSpotBridge(factory = PolyglotIsolateForeignFactory.class)
@GenerateProcessToProcessBridge(factory = PolyglotIsolateForeignFactory.class)
@IsolateDeathHandler(IsolateDeathHandlerSupport.AsCancelledException.class)
abstract class ForeignFileSystem implements ForeignObject, FileSystem {

    @Override
    @ByRemoteReference(ForeignDirectoryStream.class)
    public abstract DirectoryStream<Path> newDirectoryStream(Path dir, @ByLocalReference(ForeignDirectoryStreamFilter.class) Filter<? super Path> filter) throws IOException;

    @Override
    @ByRemoteReference(ForeignSeekableByteChannel.class)
    public abstract SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs) throws IOException;

    @Override
    public abstract void setAttribute(Path path, String attribute, @FileAttributeValue Object value, LinkOption... options) throws IOException;

    @Override
    @FileAttributeMap
    public abstract Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) throws IOException;

    /*
     * parse(String) conflicts with parse(URI) in panama end-pint.
     * Both parameters are serialized.
     */
    @Override
    public final Path parsePath(URI uri) {
        return parsePathFromURI(uri);
    }

    @ReceiverMethod("parsePath")
    abstract Path parsePathFromURI(URI uri);
}
