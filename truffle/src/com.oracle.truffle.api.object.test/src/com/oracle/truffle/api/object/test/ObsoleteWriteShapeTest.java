/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.api.object.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.lang.invoke.MethodHandles;

import org.junit.Test;

import com.oracle.truffle.api.object.DynamicObject;
import com.oracle.truffle.api.object.Shape;
import com.oracle.truffle.api.test.ReflectionUtils;
import com.oracle.truffle.api.test.SubprocessTestUtils;

/** Checks that cached writes stop migrating new objects after a transition is generalized. */
public class ObsoleteWriteShapeTest {

    @Test
    public void testPutGeneralizedOutputShape() throws Exception {
        SubprocessTestUtils.newBuilder(getClass(), () -> {
            for (Object value : new Object[]{0.5, 1L << 40, "value"}) {
                for (boolean flags : new boolean[]{false, true}) {
                    checkRepeatedInitialization(value, flags, false);
                }
            }
        }).prefixVmOption("-Dtruffle.object.DebugCounters=true", "-Dtruffle.object.DumpDebugCounters=false").run();
    }

    @Test
    public void testPutAllGeneralizedOutputShape() throws Exception {
        SubprocessTestUtils.newBuilder(getClass(), () -> {
            checkRepeatedInitialization(0.5, false, true);
        }).prefixVmOption("-Dtruffle.object.DebugCounters=true", "-Dtruffle.object.DumpDebugCounters=false").run();
    }

    private static void checkRepeatedInitialization(Object value, boolean withFlags, boolean bulk) {
        Shape root = Shape.newBuilder().layout(TestDynamicObjectDefault.class, MethodHandles.lookup()).allowImplicitCastIntToDouble(true).allowImplicitCastIntToLong(true).build();
        DynamicObject.PutNode initialize = DynamicObject.PutNode.create();
        DynamicObject.PutAllNode initializeAll = DynamicObject.PutAllNode.create();
        DynamicObject.PutNode assign = DynamicObject.PutNode.create();
        Object[] keys = {"x", "y"};
        Object[] values = {0, 42};
        DynamicObject.GetNode get = DynamicObject.GetNode.getUncached();
        // The first few objects establish the generalized transition and refresh the cache.
        for (int i = 0; i < 4; i++) {
            initialize(root, initialize, initializeAll, assign, keys, values, value, withFlags, bulk, get);
        }
        long before = reshapeCount();
        for (int i = 0; i < 100; i++) {
            initialize(root, initialize, initializeAll, assign, keys, values, value, withFlags, bulk, get);
        }
        assertEquals("Fresh objects must use the generalized transition without reshaping", before, reshapeCount());
    }

    private static void initialize(Shape root, DynamicObject.PutNode initialize, DynamicObject.PutAllNode initializeAll,
                    DynamicObject.PutNode assign, Object[] keys, Object[] values, Object value, boolean withFlags, boolean bulk, DynamicObject.GetNode get) {
        DynamicObject object = new TestDynamicObjectDefault(root);
        if (bulk) {
            initializeAll.execute(object, keys, values);
            assertEquals(42, get.execute(object, "y", null));
        } else if (withFlags) {
            initialize.executeWithFlags(object, "x", 0, 42);
        } else {
            initialize.execute(object, "x", 0);
        }
        assertEquals(0, ((Number) get.execute(object, "x", null)).intValue());
        assign.execute(object, "x", value);
        assertEquals(value, get.execute(object, "x", null));
        assertEquals(withFlags ? 42 : 0, object.getShape().getProperty("x").getFlags());
        assertTrue(object.getShape().isValid());
    }

    private static long reshapeCount() {
        Class<?> strategy = ReflectionUtils.loadRelative(DynamicObject.class, "ObsolescenceStrategy");
        Object counter = ReflectionUtils.getStaticField(strategy, "reshapeCount");
        return (long) ReflectionUtils.invoke(counter, "get");
    }
}
