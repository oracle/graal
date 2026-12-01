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
package jdk.graal.compiler.nodes.test;

import static jdk.graal.compiler.nodeinfo.NodeCycles.CYCLES_IGNORED;
import static jdk.graal.compiler.nodeinfo.NodeSize.SIZE_IGNORED;

import org.graalvm.word.LocationIdentity;
import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.memory.MemoryAnchorNode;
import jdk.graal.compiler.nodes.memory.MemoryKill;
import jdk.graal.compiler.nodes.memory.MultiMemoryKill;

public class MemoryKillNoLocationTest {
    @Test
    public void multiKillRequiresARealLocation() {
        LocationIdentity noLocation = MemoryKill.NO_LOCATION;
        LocationIdentity realLocation = LocationIdentity.any();
        Assert.assertFalse(MemoryKill.isMemoryKill(new MemoryAnchorNode()));
        Assert.assertFalse(MemoryKill.isMemoryKill(new MemoryAnchorNode(noLocation)));
        Assert.assertTrue(MemoryKill.isMemoryKill(new MemoryAnchorNode(realLocation)));
    }

    @NodeInfo(cycles = CYCLES_IGNORED, size = SIZE_IGNORED)
    private static final class TestMultiMemoryKillNode extends FixedWithNextNode implements MultiMemoryKill {
        public static final NodeClass<TestMultiMemoryKillNode> TYPE = NodeClass.create(TestMultiMemoryKillNode.class);
        private final LocationIdentity[] locations;

        protected TestMultiMemoryKillNode(LocationIdentity... locations) {
            super(TYPE, StampFactory.forVoid());
            this.locations = locations;
        }

        @Override
        public LocationIdentity[] getKilledLocationIdentities() {
            return locations;
        }
    }

    @Test
    public void classificationChecksEveryLocation() {
        LocationIdentity noLocation = MemoryKill.NO_LOCATION;
        Assert.assertFalse("two NO_LOCATION entries must not count as a kill", MemoryKill.isMemoryKill(new TestMultiMemoryKillNode(noLocation, noLocation)));
        Assert.assertTrue("a real location must count as a kill", MemoryKill.isMemoryKill(new TestMultiMemoryKillNode(noLocation, LocationIdentity.any())));
    }

    @Test
    public void compositeAnchorRequiresRealLocations() {
        LocationIdentity noLocation = MemoryKill.NO_LOCATION;
        LocationIdentity realLocation = LocationIdentity.any();
        Assert.assertThrows(GraalError.class, () -> new MemoryAnchorNode(realLocation, noLocation));
        Assert.assertThrows(GraalError.class, () -> new MemoryAnchorNode(noLocation, realLocation));
        Assert.assertThrows(GraalError.class, () -> new MemoryAnchorNode(noLocation, noLocation));
    }
}
