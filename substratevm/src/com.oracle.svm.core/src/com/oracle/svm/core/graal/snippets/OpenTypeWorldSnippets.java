/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.snippets;

import static com.oracle.svm.core.graal.snippets.SubstrateIntrinsics.loadHub;
import static com.oracle.svm.core.graal.snippets.SubstrateIntrinsics.loadHubOrNull;
import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;
import static jdk.graal.compiler.core.common.GraalOptions.TypeCheckMaxHints;
import static jdk.graal.compiler.core.common.GraalOptions.TypeCheckMinProfileHitProbability;
import static jdk.graal.compiler.core.common.spi.ForeignCallDescriptor.CallSideEffect.NO_SIDE_EFFECT;
import static jdk.graal.compiler.nodes.extended.BranchProbabilityNode.LIKELY_PROBABILITY;
import static jdk.graal.compiler.nodes.extended.BranchProbabilityNode.NOT_FREQUENT_PROBABILITY;
import static jdk.graal.compiler.nodes.extended.BranchProbabilityNode.probability;
import static jdk.graal.compiler.nodes.extended.BranchProbabilityNode.unknownProbability;

import java.nio.ByteOrder;
import java.util.Map;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.word.impl.ObjectAccess;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.core.config.ObjectLayoutCompilerSupport;
import com.oracle.svm.core.graal.meta.SubstrateForeignCallsProvider;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.jvmci.shared.meta.SharedType;
import com.oracle.svm.core.snippets.SnippetRuntime;
import com.oracle.svm.core.snippets.SnippetRuntime.SubstrateForeignCallDescriptor;
import com.oracle.svm.guest.staging.core.graal.meta.DynamicHubOffsets;
import com.oracle.svm.guest.staging.hub.HubType;
import com.oracle.svm.guest.staging.snippets.SubstrateForeignCallTarget;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.DuplicatedInNativeCode;

import jdk.graal.compiler.api.directives.GraalDirectives;
import jdk.graal.compiler.api.replacements.Fold;
import jdk.graal.compiler.api.replacements.Snippet;
import jdk.graal.compiler.core.common.spi.ForeignCallDescriptor;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.common.type.TypeReference;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.Node.ConstantNodeParameter;
import jdk.graal.compiler.graph.Node.NodeIntrinsic;
import jdk.graal.compiler.nodes.NamedLocationIdentity;
import jdk.graal.compiler.nodes.PiNode;
import jdk.graal.compiler.nodes.SnippetAnchorNode;
import jdk.graal.compiler.nodes.TypeCheckHints;
import jdk.graal.compiler.nodes.calc.FloatingNode;
import jdk.graal.compiler.nodes.extended.BranchProbabilityNode;
import jdk.graal.compiler.nodes.extended.ForeignCallNode;
import jdk.graal.compiler.nodes.extended.GuardingNode;
import jdk.graal.compiler.nodes.java.ClassIsAssignableFromNode;
import jdk.graal.compiler.nodes.java.InstanceOfDynamicNode;
import jdk.graal.compiler.nodes.java.InstanceOfNode;
import jdk.graal.compiler.nodes.spi.LoweringTool;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.util.Providers;
import jdk.graal.compiler.replacements.InstanceOfSnippetsTemplates;
import jdk.graal.compiler.replacements.ReplacementsUtil;
import jdk.graal.compiler.replacements.SnippetTemplate;
import jdk.graal.compiler.replacements.Snippets;
import jdk.graal.compiler.replacements.nodes.ExplodeLoopNode;
import jdk.vm.ci.meta.Assumptions;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaTypeProfile;

/**
 * GR-51603 Once this snippet logic reaches a steady-state merge with {@link TypeSnippets}.
 */
public class OpenTypeWorldSnippets extends SubstrateTemplates implements Snippets {
    private static final SubstrateForeignCallDescriptor OUTLINED_ITERATIVE_INTERFACE_TYPE_CHECK = SnippetRuntime.findForeignCall(
                    OpenTypeWorldSnippets.class, "outlinedIterativeInterfaceTypeCheck", NO_SIDE_EFFECT);
    private static final SubstrateForeignCallDescriptor OUTLINED_INTERFACE_ARRAY_TYPE_CHECK = SnippetRuntime.findForeignCall(
                    OpenTypeWorldSnippets.class, "outlinedInterfaceArrayTypeCheck", NO_SIDE_EFFECT);

    public static void registerForeignCalls(SubstrateForeignCallsProvider foreignCalls) {
        foreignCalls.register(OUTLINED_ITERATIVE_INTERFACE_TYPE_CHECK);
        foreignCalls.register(OUTLINED_INTERFACE_ARRAY_TYPE_CHECK);
    }

    @NodeIntrinsic(ForeignCallNode.class)
    private static native boolean callOutlinedIterativeInterfaceTypeCheck(@ConstantNodeParameter ForeignCallDescriptor descriptor, int interfaceID, Object checkedHub);

    @NodeIntrinsic(ForeignCallNode.class)
    private static native boolean callOutlinedInterfaceArrayTypeCheck(@ConstantNodeParameter ForeignCallDescriptor descriptor, Object type, Object checkedHub);

    @Snippet
    protected static SubstrateIntrinsics.Any typeEqualitySnippet(
                    Object object,
                    SubstrateIntrinsics.Any trueValue,
                    SubstrateIntrinsics.Any falseValue,
                    @Snippet.ConstantParameter boolean allowsNull,
                    @Snippet.NonNullParameter DynamicHub exactType) {
        if (allowsNull) {
            if (probability(NOT_FREQUENT_PROBABILITY, object == null)) {
                return trueValue;
            }
            GuardingNode guard = SnippetAnchorNode.anchor();
            Object nonNullObject = PiNode.piCastNonNull(object, guard);
            DynamicHub nonNullHub = loadHub(nonNullObject);
            if (probability(NOT_FREQUENT_PROBABILITY, nonNullHub != exactType)) {
                return falseValue;
            }
            return trueValue;
        } else {
            Object hubOrNull = loadHubOrNull(object);
            if (probability(NOT_FREQUENT_PROBABILITY, hubOrNull != exactType)) {
                return falseValue;
            }
            return trueValue;
        }
    }

    /**
     * Performs a subtype-aware check for a non-exact target type, using any exact-hub profile hints
     * before the generic open-world check.
     */
    @Snippet
    protected static SubstrateIntrinsics.Any instanceOfSnippet(
                    @Snippet.VarargsParameter DynamicHub[] hints,
                    @Snippet.VarargsParameter boolean[] hintIsPositive,
                    Object object,
                    SubstrateIntrinsics.Any trueValue,
                    SubstrateIntrinsics.Any falseValue,
                    @Snippet.ConstantParameter boolean allowsNull,
                    @Snippet.ConstantParameter int typeID,
                    @Snippet.ConstantParameter int typeIDDepth,
                    @Snippet.ConstantParameter boolean useInterfaceHashing,
                    @Snippet.ConstantParameter int interfaceID,
                    @Snippet.ConstantParameter DynamicHub interfaceArrayType,
                    @Snippet.ConstantParameter int interfaceArrayDimensions,
                    @Snippet.ConstantParameter int componentHubOffset) {
        if (probability(NOT_FREQUENT_PROBABILITY, object == null)) {
            if (allowsNull) {
                return trueValue;
            }
            return falseValue;
        }
        GuardingNode guard = SnippetAnchorNode.anchor();
        Object nonNullObject = PiNode.piCastNonNull(object, guard);
        DynamicHub nonNullHub = loadHub(nonNullObject);
        ExplodeLoopNode.explodeLoop();
        for (int i = 0; i < hints.length; i++) {
            boolean positive = hintIsPositive[i];
            if (probability(LIKELY_PROBABILITY, nonNullHub == hints[i])) {
                return unknownProbability(positive) ? trueValue : falseValue;
            }
        }
        if (typeIDDepth >= 0) {
            return classTypeCheck(typeID, typeIDDepth, nonNullHub, trueValue, falseValue);
        }
        DynamicHub sourceHub = nonNullHub;
        if (interfaceArrayDimensions > 0) {
            // Limit unrolling so a high-dimensional target does not produce a large snippet.
            if (interfaceArrayDimensions > 2) {
                return callOutlinedInterfaceArrayTypeCheck(OUTLINED_INTERFACE_ARRAY_TYPE_CHECK, interfaceArrayType, nonNullHub) ? trueValue : falseValue;
            }
            ExplodeLoopNode.explodeLoop();
            for (int i = 0; i < interfaceArrayDimensions; i++) {
                if (sourceHub.getHubType() != HubType.OBJECT_ARRAY) {
                    return falseValue;
                }
                sourceHub = loadComponentHub(sourceHub, componentHubOffset);
            }
        }
        return interfaceTypeCheckHelper(interfaceID, sourceHub, trueValue, falseValue, useInterfaceHashing);
    }

    @Snippet
    protected static SubstrateIntrinsics.Any instanceOfDynamicSnippet(
                    @Snippet.NonNullParameter DynamicHub type,
                    Object object,
                    SubstrateIntrinsics.Any trueValue,
                    SubstrateIntrinsics.Any falseValue,
                    @Snippet.ConstantParameter boolean allowsNull,
                    @Snippet.ConstantParameter boolean useInterfaceHashing,
                    @Snippet.ConstantParameter int componentHubOffset) {
        if (probability(NOT_FREQUENT_PROBABILITY, object == null)) {
            if (allowsNull) {
                return trueValue;
            }
            return falseValue;
        }
        GuardingNode guard = SnippetAnchorNode.anchor();
        Object nonNullObject = PiNode.piCastNonNull(object, guard);
        DynamicHub nonNullHub = loadHub(nonNullObject);
        int typeIDDepth = type.getTypeIDDepth();
        if (unknownProbability(typeIDDepth >= 0)) {
            int typeIDToMatch = type.getTypeID();
            return classTypeCheck(typeIDToMatch, typeIDDepth, nonNullHub, trueValue, falseValue);
        } else {
            return dynamicInterfaceTypeCheck(type, typeIDDepth, nonNullHub, trueValue, falseValue, useInterfaceHashing, false, componentHubOffset);
        }
    }

    @Snippet
    protected static SubstrateIntrinsics.Any classIsAssignableFromSnippet(
                    @Snippet.NonNullParameter DynamicHub type,
                    @Snippet.NonNullParameter DynamicHub checkedHub,
                    SubstrateIntrinsics.Any trueValue,
                    SubstrateIntrinsics.Any falseValue,
                    @Snippet.ConstantParameter boolean useInterfaceHashing,
                    @Snippet.ConstantParameter boolean outlineSecondary,
                    @Snippet.ConstantParameter int componentHubOffset) {
        int typeIDDepth = type.getTypeIDDepth();
        if (unknownProbability(typeIDDepth >= 0)) {
            int typeID = type.getTypeID();
            return classTypeCheck(typeID, typeIDDepth, checkedHub, trueValue, falseValue);
        } else {
            return dynamicInterfaceTypeCheck(type, typeIDDepth, checkedHub, trueValue, falseValue, useInterfaceHashing, outlineSecondary, componentHubOffset);
        }
    }

    /**
     * Shares the final interface lookup between ordinary interfaces and one-dimensional interface
     * arrays. Deeper component traversal is outlined to limit snippet size.
     */
    private static SubstrateIntrinsics.Any dynamicInterfaceTypeCheck(DynamicHub type, int typeIDDepth, DynamicHub checkedHub,
                    SubstrateIntrinsics.Any trueValue, SubstrateIntrinsics.Any falseValue, boolean useInterfaceHashing, boolean outlineSecondary, int componentHubOffset) {
        DynamicHub interfaceType = type;
        DynamicHub source = checkedHub;
        if (unknownProbability(typeIDDepth == DynamicHub.INTERFACE_ARRAY_TYPE_ID_DEPTH)) {
            if (checkedHub.getHubType() != HubType.OBJECT_ARRAY) {
                return falseValue;
            }
            interfaceType = loadComponentHub(type, componentHubOffset);
            source = loadComponentHub(checkedHub, componentHubOffset);
            if (interfaceType.isArray()) {
                return callOutlinedInterfaceArrayTypeCheck(OUTLINED_INTERFACE_ARRAY_TYPE_CHECK, interfaceType, source) ? trueValue : falseValue;
            }
        }
        return interfaceTypeCheckHelper(interfaceType.getInterfaceID(), source, trueValue, falseValue, useInterfaceHashing, outlineSecondary);
    }

    /**
     * Component hubs are immutable after publication. Match the final-location read used by
     * array-component-hub lowering so snippet expansion preserves the type check's memory dependencies.
     * Lowering supplies the offset as a constant snippet parameter because reads from
     * {@link DynamicHubOffsets} can remain unfolded when building an image layer.
     */
    private static DynamicHub loadComponentHub(DynamicHub hub, int componentHubOffset) {
        Object componentHub = ObjectAccess.readObject(hub, componentHubOffset, NamedLocationIdentity.FINAL_LOCATION);
        return GraalDirectives.uncheckedCast(componentHub, DynamicHub.class);
    }

    /**
     * Removes matching array dimensions, then checks the remaining source type against the
     * target's elemental interface. A remaining source array can implement Cloneable or
     * Serializable; a primitive component cannot implement an interface.
     */
    @DuplicatedInNativeCode
    @Uninterruptible(reason = "Only reads immutable type-check metadata.", calleeMustBe = false)
    @SubstrateForeignCallTarget(stubCallingConvention = false, fullyUninterruptible = true)
    private static boolean outlinedInterfaceArrayTypeCheck(Object type, Object checkedHub) {
        DynamicHub target = GraalDirectives.uncheckedCast(type, DynamicHub.class);
        DynamicHub source = GraalDirectives.uncheckedCast(checkedHub, DynamicHub.class);
        do {
            if (source.getHubType() != HubType.OBJECT_ARRAY) {
                return false;
            }
            target = target.getComponentHub();
            source = source.getComponentHub();
        } while (target.isArray());
        int interfaceID = target.getInterfaceID();
        if (SubstrateOptions.useInterfaceHashing() && interfaceID <= SubstrateOptions.interfaceHashingMaxId()) {
            return hashedInterfaceTypeCheck(interfaceID, source);
        }
        return iterativeInterfaceTypeCheck(interfaceID, source);
    }

    @DuplicatedInNativeCode
    protected static SubstrateIntrinsics.Any classTypeCheck(
                    int typeID,
                    int typeIDDepth,
                    DynamicHub checkedHub,
                    SubstrateIntrinsics.Any trueValue,
                    SubstrateIntrinsics.Any falseValue) {
        int numClassTypes = checkedHub.getNumClassTypes();
        if (typeIDDepth >= numClassTypes) {
            return falseValue;
        }
        int[] checkedTypeIds = checkedHub.getOpenTypeWorldTypeCheckSlots();
        // int checkedClassId = checkedTypeIds[typeIDDepth];
        int offset = (int) ObjectLayoutCompilerSupport.getArrayElementOffset(ImageSingletons.lookup(ObjectLayout.class), JavaKind.Int, typeIDDepth);
        // GR-51603 can make a floating read
        int checkedClassId = ObjectAccess.readInt(checkedTypeIds, offset, NamedLocationIdentity.FINAL_LOCATION);
        if (checkedClassId == typeID) {
            return trueValue;
        }

        return falseValue;
    }

    /**
     * Dispatches to either the iterative interface type check or the hashing based interface type
     * check for an ordinary interface target. The configured interface ID limit selects the
     * representation. Constant targets fold this choice during snippet specialization.
     */
    @DuplicatedInNativeCode
    private static SubstrateIntrinsics.Any interfaceTypeCheckHelper(
                    int interfaceID,
                    DynamicHub checkedHub,
                    SubstrateIntrinsics.Any trueValue,
                    SubstrateIntrinsics.Any falseValue,
                    boolean useInterfaceHashing) {
        return interfaceTypeCheckHelper(interfaceID, checkedHub, trueValue, falseValue, useInterfaceHashing, false);
    }

    private static SubstrateIntrinsics.Any interfaceTypeCheckHelper(
                    int interfaceID,
                    DynamicHub checkedHub,
                    SubstrateIntrinsics.Any trueValue,
                    SubstrateIntrinsics.Any falseValue,
                    boolean useInterfaceHashing,
                    boolean outlineIterativeTypeCheck) {
        if (useInterfaceHashing && probability(BranchProbabilityNode.FAST_PATH_PROBABILITY, interfaceID <= SubstrateOptions.interfaceHashingMaxId())) {
            ReplacementsUtil.dynamicAssert(interfaceID > 0 && interfaceID <= DynamicHubUtils.MAX_HASHED_INTERFACE_ID, "Interface ID must be in the supported hashing range.");
            return hashedInterfaceTypeCheck(interfaceID, checkedHub) ? trueValue : falseValue;
        }
        if (outlineIterativeTypeCheck) {
            return callOutlinedIterativeInterfaceTypeCheck(OUTLINED_ITERATIVE_INTERFACE_TYPE_CHECK, interfaceID, checkedHub) ? trueValue : falseValue;
        } else {
            return iterativeInterfaceTypeCheck(interfaceID, checkedHub) ? trueValue : falseValue;
        }
    }

    @DuplicatedInNativeCode
    private static boolean iterativeInterfaceTypeCheck(int interfaceID, DynamicHub checkedHub) {
        int numClassTypes = checkedHub.getNumClassTypes();
        int numInterfaceTypes = checkedHub.getNumIterableInterfaceTypes();
        int[] checkedTypeIds = checkedHub.getOpenTypeWorldTypeCheckSlots();
        for (int i = 0; i < numInterfaceTypes * 2; i += 2) {
            // int checkedInterfaceId = checkedTypeIds[numClassTypes + i];
            int offset = (int) ObjectLayoutCompilerSupport.getArrayElementOffset(ImageSingletons.lookup(ObjectLayout.class), JavaKind.Int, numClassTypes + i);
            // GR-51603 can make a floating read
            int checkedInterfaceId = ObjectAccess.readInt(checkedTypeIds, offset, NamedLocationIdentity.FINAL_LOCATION);
            if (checkedInterfaceId == interfaceID) {
                return true;
            }
        }
        return false;
    }

    @Uninterruptible(reason = "Only calls accessors that read immutable type-check metadata.", calleeMustBe = false)
    @SubstrateForeignCallTarget(stubCallingConvention = false, fullyUninterruptible = true)
    private static boolean outlinedIterativeInterfaceTypeCheck(int interfaceID, Object checkedHub) {
        return iterativeInterfaceTypeCheck(interfaceID, GraalDirectives.uncheckedCast(checkedHub, DynamicHub.class));
    }

    /**
     * If {@link SubstrateOptions#useInterfaceHashing()} is enabled, interfaceIDs and itable
     * starting offsets are stored in a hash table (see TypeCheckBuilder for a general
     * documentation). This snippet does a hash table lookup and returns true if the provided
     * interfaceID matches the interfaceID in the hash table, false otherwise. See
     * {@link DynamicHubUtils#hash(int, int)} for the image-wide choice between shift-and-mask and
     * PEXT hashing.
     */
    @DuplicatedInNativeCode
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static boolean hashedInterfaceTypeCheck(
                    int interfaceID,
                    DynamicHub checkedHub) {
        int hashParam = checkedHub.getOpenTypeWorldInterfaceHashParam();
        long[] hashTable = checkedHub.getOpenTypeWorldInterfaceHashTable();

        int hash = DynamicHubUtils.hash(interfaceID, hashParam);
        long offset = interfaceIdArrayBaseOffset() + (long) hash * Long.BYTES;
        // Keep the long-entry stride, but read only the low 32-bit ID used by this check.
        int storedInterfaceID = ObjectAccess.readInt(hashTable, Word.signed(offset), NamedLocationIdentity.FINAL_LOCATION);

        return storedInterfaceID == interfaceID;
    }

    /** Byte offset of the first low 32-bit interface ID in a long hash-table array. */
    @Fold
    static int interfaceIdArrayBaseOffset() {
        int wordOffset = SubstrateTarget.getArchitecture().getByteOrder() == ByteOrder.LITTLE_ENDIAN ? 0 : Integer.BYTES;
        return ObjectLayoutCompilerSupport.getArrayBaseOffset(ImageSingletons.lookup(ObjectLayout.class), JavaKind.Long) + wordOffset;
    }

    public void registerLowerings(Map<Class<? extends Node>, NodeLoweringProvider<?>> lowerings, Providers providers) {
        lowerings.put(InstanceOfNode.class, new InstanceOfLowering(options, providers));
        lowerings.put(InstanceOfDynamicNode.class, new InstanceOfDynamicLowering(options, providers));
        lowerings.put(ClassIsAssignableFromNode.class, new ClassIsAssignableFromLowering(options, providers));
    }

    final SnippetTemplate.SnippetInfo instanceOf;
    final SnippetTemplate.SnippetInfo instanceOfDynamic;
    final SnippetTemplate.SnippetInfo typeEquality;
    final SnippetTemplate.SnippetInfo assignableTypeCheck;

    @SuppressWarnings("this-escape")
    protected OpenTypeWorldSnippets(OptionValues options, Providers providers) {
        super(options, providers);

        this.instanceOf = snippet(providers, OpenTypeWorldSnippets.class, "instanceOfSnippet");
        this.instanceOfDynamic = snippet(providers, OpenTypeWorldSnippets.class, "instanceOfDynamicSnippet");
        this.typeEquality = snippet(providers, OpenTypeWorldSnippets.class, "typeEqualitySnippet");
        this.assignableTypeCheck = snippet(providers, OpenTypeWorldSnippets.class, "classIsAssignableFromSnippet");
    }

    protected class InstanceOfLowering extends InstanceOfSnippetsTemplates implements NodeLoweringProvider<FloatingNode> {

        public InstanceOfLowering(OptionValues options, Providers providers) {
            super(options, providers);
        }

        @Override
        public void lower(FloatingNode node, LoweringTool tool) {
            if (tool.getLoweringStage() != LoweringTool.StandardLoweringStage.MID_TIER) {
                return;
            }
            super.lower(node, tool);
        }

        @Override
        protected SnippetTemplate.Arguments makeArguments(InstanceOfUsageReplacer replacer, LoweringTool tool) {
            InstanceOfNode node = (InstanceOfNode) replacer.instanceOf;
            TypeReference typeReference = node.type();
            SharedType type = (SharedType) typeReference.getType();
            DynamicHub hub = DynamicHubUtils.getHub(type);

            SnippetTemplate.Arguments args;
            if (typeReference.isExact()) {
                args = new SnippetTemplate.Arguments(typeEquality, node.graph(), tool.getLoweringStage());
                args.add("object", node.getValue());
                args.add("trueValue", replacer.trueValue);
                args.add("falseValue", replacer.falseValue);
                args.add("allowsNull", node.allowsNull());
                args.add("exactType", hub);
            } else {
                args = makeArgumentsForInexactType(replacer, tool, node, hub);
            }
            return args;
        }

        /// Builds a general type check. A sole runtime implementor does not imply an exact type when
        /// hierarchy assumptions are unavailable.
        protected SnippetTemplate.Arguments makeArgumentsForInexactType(InstanceOfUsageReplacer replacer, LoweringTool tool, InstanceOfNode node, DynamicHub hub) {
            SnippetTemplate.Arguments args = new SnippetTemplate.Arguments(instanceOf, node.graph(), tool.getLoweringStage());
            TypeSnippets.Hints hints = createHints(node);
            args.addVarargs("hints", DynamicHub.class, StampFactory.forKind(JavaKind.Object), hints.hubs());
            args.addVarargs("hintIsPositive", boolean.class, StampFactory.forKind(JavaKind.Boolean), hints.isPositive());
            args.add("object", node.getValue());
            args.add("trueValue", replacer.trueValue);
            args.add("falseValue", replacer.falseValue);
            args.add("allowsNull", node.allowsNull());
            args.add("typeID", hub.getTypeID());
            args.add("typeIDDepth", hub.getTypeIDDepth());
            args.add("useInterfaceHashing", SubstrateOptions.useInterfaceHashing());
            DynamicHub interfaceType = hub;
            int arrayDimensions = 0;
            if (hub.getTypeIDDepth() < 0) {
                while (interfaceType.hubIsArray()) {
                    arrayDimensions++;
                    interfaceType = interfaceType.getComponentHub();
                }
            }
            args.add("interfaceID", interfaceType.getInterfaceID());
            args.add("interfaceArrayType", hub);
            args.add("interfaceArrayDimensions", arrayDimensions);
            args.add("componentHubOffset", DynamicHubOffsets.singleton().getComponentTypeOffset());
            return args;
        }

        /** Creates exact-hub hints for a type check, or an empty set if no profile is available. */
        private TypeSnippets.Hints createHints(InstanceOfNode node) {
            if (node.profile() == null) {
                return new TypeSnippets.Hints(new DynamicHub[0], new boolean[0]);
            }
            JavaTypeProfile profile = node.profile();
            OptionValues optionValues = node.getOptions();
            Assumptions assumptions = node.graph().getAssumptions();
            int maxHints = getTypeCheckMaxHints(node.getCheckedStamp().type().isInterface(), optionValues);
            TypeCheckHints hintInfo = new TypeCheckHints(node.type(), profile, assumptions, getTypeCheckMinProfileHitProbability(optionValues), maxHints);
            return TypeSnippets.createHints(hintInfo, false);
        }
    }

    /** Returns the minimum useful profile hit probability for open-world type checks. */
    public static double getTypeCheckMinProfileHitProbability(OptionValues options) {
        /* Same default as on HotSpot. */
        return TypeCheckMinProfileHitProbability.getValue(options);
    }

    /** Returns the maximum number of exact-hub hints for an open-world type check. */
    public static int getTypeCheckMaxHints(boolean isInterface, OptionValues options) {
        if (!TypeCheckMaxHints.hasBeenSet(options)) {
            /*
             * Benchmarks have shown that it is better to use the generic type check if more than
             * two hub checks need to be performed. For interface checks, this number increases to
             * three.
             */
            return isInterface ? 3 : 2;
        }
        /* Same default as on HotSpot. */
        return TypeCheckMaxHints.getValue(options);
    }

    protected class InstanceOfDynamicLowering extends InstanceOfSnippetsTemplates implements NodeLoweringProvider<FloatingNode> {

        public InstanceOfDynamicLowering(OptionValues options, Providers providers) {
            super(options, providers);
        }

        @Override
        public void lower(FloatingNode node, LoweringTool tool) {
            if (tool.getLoweringStage() != LoweringTool.StandardLoweringStage.MID_TIER) {
                return;
            }
            super.lower(node, tool);
        }

        @Override
        protected SnippetTemplate.Arguments makeArguments(InstanceOfUsageReplacer replacer, LoweringTool tool) {
            InstanceOfDynamicNode node = (InstanceOfDynamicNode) replacer.instanceOf;

            if (node.isExact()) {
                SnippetTemplate.Arguments args = new SnippetTemplate.Arguments(typeEquality, node.graph(), tool.getLoweringStage());
                args.add("object", node.getObject());
                args.add("trueValue", replacer.trueValue);
                args.add("falseValue", replacer.falseValue);
                args.add("allowsNull", node.allowsNull());
                args.add("exactType", node.getMirrorOrHub());
                return args;

            } else {
                SnippetTemplate.Arguments args = new SnippetTemplate.Arguments(instanceOfDynamic, node.graph(), tool.getLoweringStage());
                args.add("type", node.getMirrorOrHub());
                args.add("object", node.getObject());
                args.add("trueValue", replacer.trueValue);
                args.add("falseValue", replacer.falseValue);
                args.add("allowsNull", node.allowsNull());
                args.add("useInterfaceHashing", SubstrateOptions.useInterfaceHashing());
                args.add("componentHubOffset", DynamicHubOffsets.singleton().getComponentTypeOffset());
                return args;
            }
        }
    }

    protected class ClassIsAssignableFromLowering extends InstanceOfSnippetsTemplates implements NodeLoweringProvider<FloatingNode> {

        public ClassIsAssignableFromLowering(OptionValues options, Providers providers) {
            super(options, providers);
        }

        @Override
        public void lower(FloatingNode node, LoweringTool tool) {
            if (tool.getLoweringStage() != LoweringTool.StandardLoweringStage.MID_TIER) {
                return;
            }
            super.lower(node, tool);
        }

        @Override
        protected SnippetTemplate.Arguments makeArguments(InstanceOfUsageReplacer replacer, LoweringTool tool) {
            ClassIsAssignableFromNode node = (ClassIsAssignableFromNode) replacer.instanceOf;

            SnippetTemplate.Arguments args = new SnippetTemplate.Arguments(assignableTypeCheck, node.graph(), tool.getLoweringStage());
            args.add("type", node.getThisClass());
            args.add("checkedHub", node.getOtherClass());
            args.add("trueValue", replacer.trueValue);
            args.add("falseValue", replacer.falseValue);
            args.add("useInterfaceHashing", SubstrateOptions.useInterfaceHashing());
            args.add("outlineSecondary", node.shouldOutlineSecondaryTypeCheck());
            args.add("componentHubOffset", DynamicHubOffsets.singleton().getComponentTypeOffset());
            return args;
        }
    }
}
