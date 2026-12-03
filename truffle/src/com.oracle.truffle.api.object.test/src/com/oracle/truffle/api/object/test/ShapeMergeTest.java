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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;

import com.oracle.truffle.api.object.DynamicObject;
import com.oracle.truffle.api.object.HiddenKey;
import com.oracle.truffle.api.object.Shape;

@RunWith(Parameterized.class)
public class ShapeMergeTest extends ParametrizedDynamicObjectTest {
    @Parameter(1) public boolean inObjectFields;
    @Parameter(2) public boolean hiddenKeys;
    @Parameter(3) public boolean reverse;

    @Parameters(name = "{0},inObjectFields={1},hiddenKeys={2},reverse={3}")
    public static List<Object[]> data() {
        List<Object[]> parameters = new ArrayList<>();
        for (TestRun run : TestRun.DISPATCHED_ONLY) {
            for (boolean fields : new boolean[]{false, true}) {
                for (boolean hidden : new boolean[]{false, true}) {
                    for (boolean reversed : new boolean[]{false, true}) {
                        parameters.add(new Object[]{run, fields, hidden, reversed});
                    }
                }
            }
        }
        return parameters;
    }

    private Shape newRootShape() {
        Shape.Builder builder = Shape.newBuilder().propertyAssumptions(true);
        if (inObjectFields) {
            builder.layout(TestDynamicObjectDefault.class, MethodHandles.lookup());
        }
        return builder.build();
    }

    private DynamicObject newObject(Shape root) {
        return inObjectFields ? new TestDynamicObjectDefault(root) : new TestDynamicObjectMinimal(root);
    }

    private Object key(String name) {
        return hiddenKeys ? new HiddenKey(name) : name;
    }

    private DynamicObject newDeclaredObject(Shape root, Object first, Object second, Object initial) {
        DynamicObject object = newObject(root);
        var library = uncachedLibrary();
        library.put(object, "marker", 0);
        library.putConstant(object, first, initial, 0);
        library.putConstant(object, second, initial, 0);
        return object;
    }

    private Shape tryMerge(DynamicObject a, DynamicObject b) {
        return reverse ? b.getShape().tryMerge(a.getShape()) : a.getShape().tryMerge(b.getShape());
    }

    @Test
    public void differentReplacementsMustNotLoseValues() {
        assertDifferentReplacementsPreserved(false);
    }

    @Test
    public void differentConstantReplacementsMustNotLoseValues() {
        assertDifferentReplacementsPreserved(true);
    }

    private void assertDifferentReplacementsPreserved(boolean constantReplacement) {
        Shape root = newRootShape();
        Object first = key("first");
        Object second = key("second");
        Object initial = new Object();
        Object firstValue = new Object();
        Object secondValue = new Object();
        DynamicObject a = newDeclaredObject(root, first, second, initial);
        DynamicObject b = newDeclaredObject(root, first, second, initial);
        var library = createLibrary();
        if (constantReplacement) {
            library.putConstant(a, first, firstValue, 0);
            assertTrue(a.getShape().getProperty(first).getLocation().isConstant());
        } else {
            library.put(a, first, firstValue);
        }
        library.put(b, second, secondValue);
        Shape aShape = a.getShape();
        Shape bShape = b.getShape();
        assertTrue(aShape.isValid());
        assertTrue(bShape.isValid());

        Shape merged = tryMerge(a, b);
        library.updateShape(a);
        library.updateShape(b);

        assertSame(firstValue, library.getOrDefault(a, first, null));
        assertSame(initial, library.getOrDefault(a, second, null));
        assertSame(initial, library.getOrDefault(b, first, null));
        assertSame(secondValue, library.getOrDefault(b, second, null));
        assertEquals(0, library.getOrDefault(a, "marker", null));
        assertEquals(0, library.getOrDefault(b, "marker", null));
        assertNull(merged);
        assertSame(aShape, a.getShape());
        assertSame(bShape, b.getShape());
        assertTrue(aShape.isValid());
        assertTrue(bShape.isValid());
    }

    @Test
    public void matchingReplacementsCanMerge() {
        Shape root = newRootShape();
        Object first = key("first");
        Object second = key("second");
        Object initial = new Object();
        Object firstA = new Object();
        Object firstB = new Object();
        Object secondB = new Object();
        DynamicObject a = newDeclaredObject(root, first, second, initial);
        DynamicObject b = newDeclaredObject(root, first, second, initial);
        var library = createLibrary();
        library.put(a, first, firstA);
        library.put(b, first, firstB);
        library.put(a, second, 42);
        library.put(b, second, secondB);
        assertTrue(a.getShape().isValid());
        assertTrue(b.getShape().isValid());

        assertNotNull(tryMerge(a, b));
        library.updateShape(a);
        library.updateShape(b);

        assertSame(a.getShape(), b.getShape());
        assertSame(firstA, library.getOrDefault(a, first, null));
        assertSame(firstB, library.getOrDefault(b, first, null));
        assertEquals(42, library.getOrDefault(a, second, null));
        assertSame(secondB, library.getOrDefault(b, second, null));
    }

    @Test
    public void constantAdditionCanMergeIntoInstanceStorage() {
        Shape root = newRootShape();
        Object first = key("first");
        Object second = key("second");
        Object firstA = new Object();
        Object firstB = new Object();
        Object secondA = new Object();
        Object secondB = new Object();
        DynamicObject a = newObject(root);
        DynamicObject b = newObject(root);
        var library = createLibrary();
        library.put(a, first, firstA);
        library.put(b, first, firstB);
        library.putConstant(a, second, secondA, 0);
        library.put(b, second, secondB);

        assertNotNull(tryMerge(a, b));
        library.updateShape(a);
        library.updateShape(b);

        assertSame(a.getShape(), b.getShape());
        assertSame(firstA, library.getOrDefault(a, first, null));
        assertSame(firstB, library.getOrDefault(b, first, null));
        assertSame(secondA, library.getOrDefault(a, second, null));
        assertSame(secondB, library.getOrDefault(b, second, null));
    }

    @Test
    public void ancestorMergeCanReplayIncompatibleSuffix() {
        Shape root = newRootShape();
        Object first = key("first");
        Object second = key("second");
        Object firstB = new Object();
        Object secondA = new Object();
        DynamicObject a = newObject(root);
        DynamicObject b = newObject(root);
        var library = createLibrary();
        library.put(a, first, 42);
        library.put(a, second, secondA);
        library.put(a, "tail", 0);
        library.put(b, first, firstB);
        library.put(b, second, 43);
        library.put(b, "tail", 0);
        // Neither complete leaf map can represent the other. The selected ancestor can.

        assertNotNull(tryMerge(a, b));
        library.updateShape(a);
        library.updateShape(b);
        assertEquals(42, library.getOrDefault(a, first, null));
        assertSame(secondA, library.getOrDefault(a, second, null));
        assertSame(firstB, library.getOrDefault(b, first, null));
        assertEquals(43, library.getOrDefault(b, second, null));

        assertNotNull(tryMerge(a, b));
        library.updateShape(a);
        library.updateShape(b);
        assertSame(a.getShape(), b.getShape());
        assertEquals(42, library.getOrDefault(a, first, null));
        assertSame(secondA, library.getOrDefault(a, second, null));
        assertSame(firstB, library.getOrDefault(b, first, null));
        assertEquals(43, library.getOrDefault(b, second, null));
        assertEquals(0, library.getOrDefault(a, "tail", null));
        assertEquals(0, library.getOrDefault(b, "tail", null));
    }
}
