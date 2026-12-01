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
package jdk.graal.compiler.core.test.ea;

import java.util.Arrays;
import java.util.Collections;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.EconomicSet;
import org.graalvm.collections.Equivalence;

import org.junit.Assert;
import org.junit.Test;

import jdk.graal.compiler.core.common.GraalOptions;
import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.test.GraalCompilerTest;
import jdk.graal.compiler.core.test.TestPhase;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.debug.DebugOptions;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.graph.Node.Input;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.AbstractStateSplit;
import jdk.graal.compiler.nodes.StructuredGraph;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.extended.StateSplitProxyNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins;
import jdk.graal.compiler.nodes.java.NewInstanceNode;
import jdk.graal.compiler.nodes.spi.VirtualizerTool;
import jdk.graal.compiler.nodes.spi.Virtualizable;
import jdk.graal.compiler.nodes.virtual.VirtualInstanceNode;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.common.HighTierLoweringPhase;
import jdk.graal.compiler.phases.tiers.Suites;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

public class PartialEscapeIdReuseTest extends GraalCompilerTest {
    public static final class Cell {
        public int x;
        public int y;
        public Cell next;

        Cell(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    public static volatile int bound = 2;
    public static volatile Cell escaped;

    public static Cell allocate() {
        return new Cell(0, 0);
    }

    public static Cell allocateFresh() {
        return new Cell(0, 0);
    }

    public static int statefulHelper(int value) {
        return value;
    }

    public static int eagerHelperBeforeSnippet(int seed, boolean deoptimize) {
        Cell anchor = new Cell(seed, seed + 1);
        int value = statefulHelper(seed);
        for (int i = 0; i < bound; i++) {
            for (int j = 0; j < bound; j++) {
                Cell cell = allocate();
                cell.x = value;
                escaped = cell;
                anchor.x++;
            }
        }
        if (deoptimize) {
            GraalDirectives.deoptimize();
        }
        return anchor.x + anchor.y + escaped.x;
    }

    public static int eagerHelperAfterSnippet(int seed, boolean deoptimize) {
        Cell anchor = new Cell(seed, seed + 1);
        for (int i = 0; i < bound; i++) {
            for (int j = 0; j < bound; j++) {
                Cell cell = allocateFresh();
                cell.x = seed;
                escaped = cell;
                anchor.x++;
            }
        }
        int value = statefulHelper(seed);
        for (int i = 0; i < bound; i++) {
            for (int j = 0; j < bound; j++) {
                Cell cell = allocate();
                cell.x = value;
                escaped = cell;
                anchor.x++;
            }
        }
        if (deoptimize) {
            GraalDirectives.deoptimize();
        }
        return anchor.x + anchor.y + escaped.x;
    }

    public static int descriptorSnippet(int seed) {
        Cell anchor = new Cell(0, 0);
        for (int i = 0; i < bound; i++) {
            for (int j = 0; j < bound; j++) {
                Cell value = allocate();
                value.x = seed;
                escaped = value;
                anchor.x++;
            }
        }
        return anchor.x + escaped.x;
    }

    /** Ordinary allocations exercise reuse independently of the test virtualizer. */
    public static long nestedSnippet(int seed) {
        Cell a = new Cell(seed & 7, 0);
        Cell b = new Cell(1, seed);
        Cell c = new Cell(0, 1);
        Cell anchor = new Cell(0, 0);
        long sum = 0;
        int n = seed & 3;
        int m = 1 + ((seed >>> 2) & 3);
        int p = 1 + ((seed >>> 4) & 3);
        for (int i = 0; i < n; i++) {
            anchor.x += c.x + 1;
            if (c.next != null) {
                c.y += c.next.x;
            }
            for (int j = 0; j < m; j++) {
                Cell old = c;
                c = new Cell(1, old.y);
                c.next = old;
                c = (c.y & 1) == 0 ? a : new Cell(c.y, seed);
                a = new Cell(a.y, a.x + 1);
                sum = sum * 31 + b.x * 7L + a.y;
                for (int k = 0; k < p; k++) {
                    if ((c.x & 3) == (anchor.x & 3)) {
                        c = new Cell(0, c.y + 1);
                    }
                    if ((c.x & 3) == 2) {
                        b.next = null;
                    }
                }
                anchor.y += a.x + b.y;
            }
            if (b.next != null) {
                b.y += b.next.x;
            }
            Cell t = a;
            a = c;
            c = t;
        }
        return sum * 31 + a.x * 17L + a.y * 13L + b.x * 11L + b.y * 7L + c.x * 5L + c.y * 3L + anchor.x + anchor.y;
    }

    private enum DescriptorMode {
        MIXED,
        STABLE,
        MULTIPLE,
        CACHED_MULTIPLE,
        UNWIND,
        LAYOUT
    }

    private static DescriptorMode mode;

    private static final class DescriptorSequence {
        VirtualInstanceNode first;
        int calls;
        boolean checkedState;

        VirtualInstanceNode next(ResolvedJavaType type, boolean alwaysFresh) {
            calls++;
            if (alwaysFresh || mode == DescriptorMode.MULTIPLE) {
                return new VirtualInstanceNode(type, true);
            }
            if (mode == DescriptorMode.LAYOUT) {
                var fields = type.getInstanceFields(true).clone();
                if ((calls & 1) == 0) {
                    int x = -1;
                    int y = -1;
                    for (int i = 0; i < fields.length; i++) {
                        if (fields[i].getName().equals("x")) {
                            x = i;
                        } else if (fields[i].getName().equals("y")) {
                            y = i;
                        }
                    }
                    Assert.assertTrue(x >= 0 && y >= 0);
                    var field = fields[x];
                    fields[x] = fields[y];
                    fields[y] = field;
                }
                return new VirtualInstanceNode(type, fields, true);
            }
            if (first == null) {
                first = new VirtualInstanceNode(type, true);
            }
            return (mode == DescriptorMode.MIXED || mode == DescriptorMode.UNWIND) && calls == 2 ? new VirtualInstanceNode(type, true) : first;
        }
    }

    @NodeInfo(nameTemplate = "DescriptorAllocation")
    public static final class DescriptorAllocationNode extends NewInstanceNode {
        public static final NodeClass<DescriptorAllocationNode> TYPE = NodeClass.create(DescriptorAllocationNode.class);
        private static final EconomicMap<DescriptorAllocationNode, DescriptorSequence> SEQUENCES = EconomicMap.create(Equivalence.IDENTITY);
        private final boolean alwaysFresh;

        protected DescriptorAllocationNode(ResolvedJavaType type) {
            this(type, false);
        }

        protected DescriptorAllocationNode(ResolvedJavaType type, boolean alwaysFresh) {
            super(TYPE, type, true, null);
            this.alwaysFresh = alwaysFresh;
        }

        @Override
        public void virtualize(VirtualizerTool tool) {
            DescriptorSequence descriptors = SEQUENCES.get(this);
            if (descriptors == null) {
                descriptors = new DescriptorSequence();
                SEQUENCES.put(this, descriptors);
            }
            VirtualInstanceNode descriptor = descriptors.next(instanceClass(), alwaysFresh);
            create(tool, descriptor);
            if (!alwaysFresh && mode == DescriptorMode.UNWIND && descriptors.calls == 2) {
                tool.setVirtualEntry(descriptor, xIndex(descriptor), ConstantNode.forInt(42, graph()));
                boolean returned = false;
                try {
                    create(tool, descriptors.first);
                    returned = true;
                } finally {
                    if (!returned) {
                        assertMarker(tool, descriptor);
                        descriptors.checkedState = true;
                    }
                }
            }
            if (!alwaysFresh && (mode == DescriptorMode.MULTIPLE || mode == DescriptorMode.CACHED_MULTIPLE)) {
                descriptor = new VirtualInstanceNode(instanceClass(), true);
                create(tool, descriptor);
            }
            tool.replaceWithVirtual(descriptor);
        }

        private static int xIndex(VirtualInstanceNode descriptor) {
            return descriptor.fieldIndex(Arrays.stream(descriptor.getFields()).filter(field -> field.getName().equals("x")).findFirst().orElseThrow());
        }

        private static void assertMarker(VirtualizerTool tool, VirtualInstanceNode descriptor) {
            Assert.assertEquals("The retained virtual object's field must survive", 42, tool.getEntry(descriptor, xIndex(descriptor)).asJavaConstant().asInt());
        }

        private void create(VirtualizerTool tool, VirtualInstanceNode descriptor) {
            ValueNode[] entries = new ValueNode[descriptor.entryCount()];
            for (int i = 0; i < entries.length; i++) {
                entries[i] = ConstantNode.defaultForKind(descriptor.field(i).getJavaKind(), graph());
            }
            tool.createVirtualObject(descriptor, entries, Collections.emptyList(), getNodeSourcePosition(), false);
        }
    }

    /** Retains a stateful helper across traversals, as a virtualizer is permitted to do. */
    @NodeInfo(nameTemplate = "EagerStatefulHelper")
    public static final class EagerStatefulHelperNode extends AbstractStateSplit implements Virtualizable {
        public static final NodeClass<EagerStatefulHelperNode> TYPE = NodeClass.create(EagerStatefulHelperNode.class);
        private static final EconomicMap<EagerStatefulHelperNode, StateSplitProxyNode> HELPERS = EconomicMap.create(Equivalence.IDENTITY);
        @Input ValueNode value;

        protected EagerStatefulHelperNode(ValueNode value) {
            super(TYPE, StampFactory.forKind(JavaKind.Int));
            this.value = value;
        }

        @Override
        public void virtualize(VirtualizerTool tool) {
            StateSplitProxyNode helper = HELPERS.get(this);
            if (helper == null) {
                helper = new StateSplitProxyNode(stateAfter());
                HELPERS.put(this, helper);
            }
            try {
                tool.ensureAdded(helper);
            } catch (RuntimeException declined) {
                // A failed speculative tool operation may be handled by the virtualizer.
                return;
            }
            tool.replaceWithValue(value);
        }
    }

    private boolean verifyEagerHelpers;

    @Override
    protected Suites createSuites(OptionValues options) {
        Suites suites = super.createSuites(options);
        suites.getHighTier().insertBeforePhase(HighTierLoweringPhase.class, new TestPhase() {
            @Override
            protected void run(StructuredGraph graph) {
                if (verifyEagerHelpers) {
                    boolean found = false;
                    for (StateSplitProxyNode helper : EagerStatefulHelperNode.HELPERS.getValues()) {
                        if (helper.isAlive() && helper.graph() == graph) {
                            Assert.assertNotNull("The retained helper must be inserted", helper.predecessor());
                            Assert.assertNotNull(helper.stateAfter());
                            Assert.assertFalse("The helper must have virtual frame-state mappings", helper.stateAfter().virtualObjectMappings().isEmpty());
                            found = true;
                        }
                    }
                    Assert.assertTrue("The helper must survive until high-tier lowering", found);
                }
            }
        });
        return suites;
    }

    @Override
    protected void registerInvocationPlugins(InvocationPlugins plugins) {
        super.registerInvocationPlugins(plugins);
        plugins.register(PartialEscapeIdReuseTest.class, new InvocationPlugin("allocate") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod target, Receiver receiver) {
                b.addPush(JavaKind.Object, new DescriptorAllocationNode(b.getMetaAccess().lookupJavaType(Cell.class)));
                return true;
            }
        });
        plugins.register(PartialEscapeIdReuseTest.class, new InvocationPlugin("allocateFresh") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod target, Receiver receiver) {
                b.addPush(JavaKind.Object, new DescriptorAllocationNode(b.getMetaAccess().lookupJavaType(Cell.class), true));
                return true;
            }
        });
        plugins.register(PartialEscapeIdReuseTest.class, new InvocationPlugin("statefulHelper", int.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod target, Receiver receiver, ValueNode value) {
                b.addPush(JavaKind.Int, new EagerStatefulHelperNode(value));
                return true;
            }
        });
    }

    private final EconomicSet<DebugContext> debugContexts = EconomicSet.create(Equivalence.IDENTITY);

    @Override
    protected DebugContext getDebugContext(OptionValues options, String id, ResolvedJavaMethod method) {
        DebugContext debug = super.getDebugContext(options, id, method);
        debugContexts.add(debug);
        return debug;
    }

    private long count(String name) {
        long total = 0;
        for (DebugContext debug : debugContexts) {
            total += DebugContext.counter(name).getCurrentValue(debug);
        }
        return total;
    }

    private static OptionValues options(boolean reuse) {
        return new OptionValues(getInitialOptions(), GraalOptions.EscapeAnalysisReuseVirtualObjectIds, reuse, DebugOptions.Counters, "");
    }

    @Test
    public void testNestedAllocations() {
        OptionValues options = options(true);
        for (int seed : new int[]{0, 7, 63, 255}) {
            test(options, "nestedSnippet", seed);
        }
        Assert.assertTrue("Ordinary allocations must exercise ID reuse", count("VirtualObjectIdsReused") > 0);
        Assert.assertEquals(0, count("VirtualObjectIdReuseRestarts"));
    }

    @Test
    public void testFreshIds() {
        test(options(false), "nestedSnippet", 63);
        Assert.assertEquals(0, count("VirtualObjectIdsReused"));
        Assert.assertEquals(0, count("VirtualObjectIdReuseRestarts"));
    }

    private void testDescriptors(DescriptorMode descriptorMode, boolean retry) {
        resetCache();
        mode = descriptorMode;
        DescriptorAllocationNode.SEQUENCES.clear();
        test(options(true), "descriptorSnippet", 7);
        if (retry) {
            Assert.assertTrue("The returning descriptor must follow an actual reuse", count("VirtualObjectIdsReused") > 0);
            Assert.assertTrue("A retired descriptor must trigger a fresh-ID traversal", count("VirtualObjectIdReuseRestarts") > 0);
        } else {
            Assert.assertEquals(0, count("VirtualObjectIdsReused"));
            Assert.assertEquals(0, count("VirtualObjectIdReuseRestarts"));
        }
    }

    @Test
    public void testReturningDescriptor() {
        testDescriptors(DescriptorMode.MIXED, true);
    }

    private void testRetainedState(DescriptorMode descriptorMode, boolean reuse) {
        resetCache();
        mode = descriptorMode;
        DescriptorAllocationNode.SEQUENCES.clear();
        test(options(reuse), "descriptorSnippet", 7);
        for (DescriptorSequence sequence : DescriptorAllocationNode.SEQUENCES.getValues()) {
            if (sequence.checkedState) {
                return;
            }
        }
        Assert.fail("The test must exercise the retained state for " + descriptorMode);
    }

    @Test
    public void testRetainedDuringUnwind() {
        testRetainedState(DescriptorMode.UNWIND, true);
        Assert.assertTrue(count("VirtualObjectIdReuseRestarts") > 0);
    }

    @Test
    public void testCachedAndFreshDescriptorsPerVisit() {
        testDescriptors(DescriptorMode.CACHED_MULTIPLE, false);
    }

    @Test
    public void testStableDescriptor() {
        testDescriptors(DescriptorMode.STABLE, false);
    }

    @Test
    public void testMultipleDescriptorsPerVisit() {
        testDescriptors(DescriptorMode.MULTIPLE, false);
    }

    private void testEagerHelper(String snippet, boolean reuse, boolean after) {
        resetCache();
        mode = DescriptorMode.MIXED;
        DescriptorAllocationNode.SEQUENCES.clear();
        EagerStatefulHelperNode.HELPERS.clear();
        verifyEagerHelpers = true;
        try {
            test(options(reuse), snippet, 7, false);
            test(options(reuse), snippet, 7, true);
        } finally {
            verifyEagerHelpers = false;
        }
        if (reuse && after) {
            Assert.assertTrue(count("VirtualObjectIdsReused") > 0);
            Assert.assertTrue(count("VirtualObjectIdReuseRestarts") > 0);
        } else {
            Assert.assertEquals(0, count("VirtualObjectIdsReused"));
            Assert.assertEquals(0, count("VirtualObjectIdReuseRestarts"));
        }
    }

    @Test
    public void testEagerHelperBeforeReuseWithFreshIds() {
        testEagerHelper("eagerHelperBeforeSnippet", false, false);
    }

    @Test
    public void testEagerHelperBeforeReuse() {
        testEagerHelper("eagerHelperBeforeSnippet", true, false);
    }

    @Test
    public void testEagerHelperAfterReuseWithFreshIds() {
        testEagerHelper("eagerHelperAfterSnippet", false, true);
    }

    @Test
    public void testEagerHelperAfterReuse() {
        testEagerHelper("eagerHelperAfterSnippet", true, true);
    }

    @Test
    public void testDifferentLayoutsWithFreshIds() {
        resetCache();
        mode = DescriptorMode.LAYOUT;
        DescriptorAllocationNode.SEQUENCES.clear();
        test(options(false), "descriptorSnippet", 7);
        Assert.assertEquals(0, count("VirtualObjectIdsReused"));
    }

    @Test
    public void testDifferentLayouts() {
        testDescriptors(DescriptorMode.LAYOUT, false);
    }
}
