/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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

package jdk.graal.compiler.core.test;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.extended.LoadHubOrNullNode;

/**
 * Exercises nullable hub lookups on different refinements of the same receiver.
 */
public class LoadHubOrNullPiTest extends GraalCompilerTest {

    private static final class A extends Parent {
    }

    private static class Base extends Parent {
    }

    private static final class B extends Base {
    }

    public static int exactTypeChecksSnippet(Object object) {
        if (object instanceof A) {
            return 1;
        }
        if (object == null) {
            return 2;
        }
        Base refined = (Base) object;
        return refined instanceof B ? 3 : 4;
    }

    @Test
    public void exactTypeChecks() {
        test("exactTypeChecksSnippet", new A());
        test("exactTypeChecksSnippet", (Object) null);
        test("exactTypeChecksSnippet", new B());
        test("exactTypeChecksSnippet", new Base());
        test("exactTypeChecksSnippet", new Object());
    }

    private static class Parent {
    }

    public static int piChainSnippet(Object receiver, Class<? extends Parent> type) {
        if (!(receiver instanceof Parent parent)) {
            return 0;
        }
        if (parent instanceof A) {
            return 1;
        }
        if (!type.isInstance(parent)) {
            return 2;
        }
        return type.cast(parent) instanceof B ? 3 : 4;
    }

    @Test
    public void piChain() {
        test("piChainSnippet", null, Base.class);
        test("piChainSnippet", new Object(), Base.class);
        test("piChainSnippet", new A(), Parent.class);
        test("piChainSnippet", new Parent(), Base.class);
        test("piChainSnippet", new B(), Base.class);
        test("piChainSnippet", new Base(), Parent.class);
    }

    @Override
    protected void checkMidTierGraph(StructuredGraph graph) {
        super.checkMidTierGraph(graph);
        Assert.assertEquals("Exact type checks should share the nullable hub lookup", 1, graph.getNodes().filter(LoadHubOrNullNode.class).count());
    }
}
