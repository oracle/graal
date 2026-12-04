/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.nativebridge.processor.test.process;

import org.graalvm.nativebridge.ForeignObject;
import org.graalvm.nativebridge.GenerateProcessToProcessBridge;
import org.graalvm.nativebridge.GenerateProcessToProcessFactory;
import org.graalvm.nativebridge.Services;
import org.graalvm.nativebridge.processor.test.ExpectError;
import org.graalvm.nativebridge.processor.test.LocalService;
import org.graalvm.nativebridge.processor.test.Service;
import org.graalvm.nativebridge.processor.test.TestMarshallerConfig;

@ExpectError({"`InvalidServices3Service` is listed in `@Services`, but its `@GenerateProcessToProcessBridge.factory` does not refer to `InvalidServices3Factory1`.%n" +
                "To resolve this, set `@GenerateProcessToProcessBridge.factory = InvalidServices3Factory1` on `InvalidServices3Service`.",
                "Invalid initial service registration: The `@GenerateProcessToProcessBridge.factory` of initial service `InvalidServices3Service` does not refer to `InvalidServices3Factory1`.%n" +
                                "To resolve this, set `@GenerateProcessToProcessBridge.factory = InvalidServices3Factory1` on `InvalidServices3Service`."
})
@GenerateProcessToProcessFactory(marshallers = TestMarshallerConfig.class, initialService = InvalidServices3Service.class)
@Services(InvalidServices3Service.class)
final class InvalidServices3Factory1 {
}

@GenerateProcessToProcessFactory(marshallers = TestMarshallerConfig.class, initialService = InvalidServices3Service.class)
final class InvalidServices3Factory2 {
}

@ExpectError("Invalid initial service registration: The `@GenerateProcessToProcessBridge.factory` of initial service `InvalidServices3Service` does not refer to `InvalidServices3Factory3`.%n" +
                "To resolve this, set `@GenerateProcessToProcessBridge.factory = InvalidServices3Factory3` on `InvalidServices3Service`.")
@GenerateProcessToProcessFactory(marshallers = TestMarshallerConfig.class, initialService = InvalidServices3Service.class)
final class InvalidServices3Factory3 {
}

@GenerateProcessToProcessBridge(factory = InvalidServices3Factory2.class, implementation = LocalService.class)
abstract class InvalidServices3Service implements ForeignObject, Service {

}

/*
 * In Mx JavaProjects, a class must share its name with the Java source file to allow correct
 * up-to-date status checking.
 */
public class InvalidServices3 {
}
