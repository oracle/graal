/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.meta;

import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.EconomicSet;
import org.graalvm.collections.MapCursor;
import org.graalvm.collections.Pair;
import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.graal.pointsto.meta.BaseLayerType;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.graal.snippets.OpenTypeWorldDispatchTableSnippets;
import com.oracle.svm.core.graal.snippets.OpenTypeWorldSnippets;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.hub.DynamicHubSupport;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.hosted.DeadlockWatchdog;
import com.oracle.svm.hosted.OpenTypeWorldFeature;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.core.common.calc.UnsignedMath;
import jdk.graal.compiler.debug.Assertions;
import jdk.vm.ci.meta.JavaType;

/**
 * This class assigns each type an id, determines stamp metadata, and generates the information
 * needed to perform type checks.
 *
 * <p>
 * Within this class are two versions of metadata generated depending on whether we are operating on
 * an open- or closed-type world assumption.
 *
 * <h3>Closed-World Type Information</h3>
 * <p>
 * With a closed-world type world assumption, Native image type checks are performed by a range
 * check (see {@link com.oracle.svm.core.graal.snippets.TypeSnippets} for specific implementation
 * details).
 *
 * <p>
 * For the class hierarchy, assigning each type a unique id compatible with a range check can be
 * accomplished by assigning ids via a preorder traversal of the hierarchy graph. However, because
 * classes/interfaces may implement multiple interfaces, there might not be a single graph traversal
 * which accurately encapsulates all needed range checks. Therefore, instead of a type having a
 * single id, each type has an array of ids, where each index represents the type's id in the
 * specific subset of range checks the index covers.
 *
 * <p>
 * In our implementation, we separately handle type checks for class and interface types: class
 * checks are assigned via a preorder graph traversal, while interface checks are assigned by
 * finding maximal subsets of the required range checks which satisfy the consecutive ones property
 * (C1P).
 *
 * <p>
 * Given a matrix of boolean values, the consecutive ones property holds if the columns of the
 * matrix can be reordered so that, within each row, all set columns are contiguous. When mapping
 * type checks to a boolean matrix, the columns/rows are the types against which the check will be
 * performed. A row-column entry is true if row.isAssignableFrom(column) should be true. If an
 * ordering can be found which ensures all set columns are contiguous, then it is possible to assign
 * ids in a way which satisfies all encapsulated range checks.
 *
 * <p>
 * For determining whether a given subset of the range checks satisfies C1P, we use the algorithm
 * described in "A Simple Test for the Consecutive Ones Property" by Wen-Lain Hsu. In this work, the
 * author is able to simplify the process of determining whether C1P is satisfied by determining
 * which rows <i>strictly overlap</i>. Two rows strictly overlap iff:
 * <ol>
 * <li>There is at least one matching column set in both rows</li>
 * <li>One row is not a subset of the other</li>
 * </ol>
 *
 * <p>
 * Identifying strictly overlapping relations allows the C1P problem to be decomposed and solved in
 * an incremental manner.
 *
 * <h3>Open-World Type Information</h3>
 * <p>
 * Under the open-world type strategy, new (currently unknown) subtypes may be created at a later
 * point; therefore, the range check implementation described above is not possible to use. Instead,
 * when checking against an instance class we can use a
 * <a href="https://dl.acm.org/doi/10.1145/115372.115297">Cohen display</a> to limit the
 * computational overhead. For checks against interfaces, depending on the value of
 * {@link SubstrateOptions#useInterfaceHashing()}, a perfect-hashing-based approach or an iterative
 * approach based on an interface list in the dynamic hub is used.
 *
 * <h4>Without Interface Hashing</h4>
 * <p>
 * {@link DynamicHub#getOpenTypeWorldTypeCheckSlots() openTypeWorldTypeCheckSlots} contain two
 * entries per interface after the class-display prefix, one for the interface ID and one
 * for the itable byte offset:
 *
 * <pre>
 * checkSlots = [...typeIDs... ; interfaceID_0 ; itableOffset_0 ; ...]
 * </pre>
 *
 * <h4>With Interface Hashing</h4>
 * <p>
 * Non-array interfaces with IDs at most {@link SubstrateOptions#interfaceHashingMaxId()} are represented in
 * a hash table. Remaining interfaces retain their pairs in
 * {@link DynamicHub#getOpenTypeWorldTypeCheckSlots() openTypeWorldTypeCheckSlots}. If all interfaces
 * are hashed, only the class-display prefix remains:
 *
 * <pre>
 * checkSlots = [ ... ; parent.typeID ; this.typeID]
 * </pre>
 * <p>
 * The hash table is computed from the implemented interfaces. Each entry combines an interface
 * ID with its itable byte offset:
 *
 * <pre>
 * hashTable[hash(interfaceID)] = ((long) iTableOffset << {@link DynamicHubUtils#HASHING_ITABLE_SHIFT}) | interfaceID
 * </pre>
 *
 * Interface IDs are positive, so zero denotes an empty bucket. Each long entry stores the
 * interface ID in its low 32 bits and the full byte offset in its upper 32 bits. Hashing remains
 * limited to unsigned 16-bit IDs, so bits 16 through 31 are zero. This encoding is shared by
 * image-built and runtime-loaded hubs.
 *
 * <h4>Interface Arrays</h4>
 * <p>
 * Interface-array targets are checked structurally using the rank and elemental type stored in each hub.
 * Equal ranks reduce to an elemental-interface check; a higher source rank can match a target
 * rooted at Cloneable or Serializable. Interface-array memberships are omitted from both hash
 * tables and iterative entries.
 * For example, {@code C[][]} is assignable to {@code I[][]} if {@code C} implements {@code I}.
 * A remaining source array can implement an elemental marker-interface target, such as
 * {@code int[][]} being assignable to {@code Cloneable[]}. Concrete-array targets continue to use
 * the class display.
 *
 * <h4>Hash Function</h4>
 * <p>
 * The hashing function is chosen once during image building, including for runtime-loaded hubs.
 * With {@link SubstrateOptions#usePextInterfaceHashing()}, selected bits of the interface ID are
 * packed contiguously using PEXT, and the table has {@code 1 << Integer.bitCount(mask)} entries.
 * This is enabled by default on AMD64 targets whose required CPU features include BMI2. Otherwise,
 * the hash parameter encodes a shift and a mask, and the table has {@code mask + 1} entries. Both
 * formats reserve every possible index, including empty buckets for absent interfaces. See
 * {@link DynamicHubUtils#hash(int, int)} and {@link DynamicHubUtils#hashParam(int[])}.
 * <p>
 * The implementation of the open-world typechecks can be found in {@link OpenTypeWorldSnippets},
 * the loading of interface methods can be found in {@link OpenTypeWorldDispatchTableSnippets}. The
 * type check data for dynamic hubs is computed in
 * {@link DynamicHubUtils#computeOpenTypeWorldTypeCheckData} with the hashing function being defined
 * in {@link DynamicHubUtils#hash}.
 */
public final class TypeCheckBuilder {
    public static final int UNINITIALIZED_TYPECHECK_SLOTS = -1;

    private static final int SLOT_CAPACITY = 1 << 16;

    private final HostedType objectType;
    private final HostedType cloneableType;
    private final HostedType serializableType;
    private final Collection<HostedType> allTypes;

    /**
     * We only generate information for Types which are needed according to
     * {@link #shouldIncludeType}.
     */
    private final LinkedHashSet<HostedType> allIncludedTypes;

    /**
     * Within the type graph, roots are types without a super type (i.e. {@link Object} and
     * primitives).
     */
    private final List<HostedType> allIncludedRoots;

    /**
     * All included types in sorted order based on the type's height within the type graph.
     */
    private final List<HostedType> heightOrderedTypes;

    private int numTypeCheckSlots = UNINITIALIZED_TYPECHECK_SLOTS;

    /**
     * Map created to describe the type hierarchy graph.
     */
    private final Map<HostedType, List<HostedType>> subtypeMap;

    /**
     * We use a custom comparator which checks that there is never a match.
     */
    public static final Comparator<HostedType> TYPECHECK_COMPARATOR = (o1, o2) -> {
        int result = HostedUniverse.TYPE_COMPARATOR.compare(o1, o2);
        /*
         * We should be only using this to compare unequal types.
         */
        VMError.guarantee(result != 0, "Unexpected match of types %s %s", o1, o2);
        return result;
    };
    private final boolean isClosedTypeWorld;

    public record StartingTypeIDs(int startingTypeID, int startingInterfaceID) {
    }

    public static int buildTypeMetadata(HostedUniverse hUniverse, Collection<HostedType> types, HostedType objectType, HostedType cloneableType, HostedType serializableType) {
        var builder = new TypeCheckBuilder(types, objectType, cloneableType, serializableType, hUniverse.hostVM().isClosedTypeWorld());
        if (SubstrateOptions.useClosedTypeWorldHubLayout()) {
            builder.buildTypeInformation(hUniverse, 0, 1);
            builder.calculateClosedTypeWorldTypeMetadata();
            return builder.getNumTypeCheckSlots();
        } else {
            var startingTypeIDs = OpenTypeWorldFeature.loadTypeInfo(builder.heightOrderedTypes);
            builder.buildTypeInformation(hUniverse, startingTypeIDs.startingTypeID, startingTypeIDs.startingInterfaceID);
            builder.calculateOpenTypeWorldTypeMetadata();
            // GR-64324 re-enable once type duplicates get assigned the same typecheckID
            // assert OpenTypeWorldFeature.validateTypeInfo(builder.heightOrderedTypes);
            return UNINITIALIZED_TYPECHECK_SLOTS;
        }
    }

    private TypeCheckBuilder(Collection<HostedType> types, HostedType objectType, HostedType cloneableType, HostedType serializableType, boolean isClosedTypeWorld) {
        this.allTypes = types;
        this.objectType = objectType;
        this.cloneableType = cloneableType;
        this.serializableType = serializableType;

        allIncludedTypes = new LinkedHashSet<>();

        allTypes.stream().filter(TypeCheckBuilder::shouldIncludeType).sorted(TYPECHECK_COMPARATOR).forEachOrdered(allIncludedTypes::add);

        subtypeMap = computeSubtypeInformation();

        /* Finding subtype graph roots. */
        EconomicSet<HostedType> hasParent = EconomicSet.create();
        subtypeMap.forEach((_, subtypes) -> hasParent.addAll(subtypes));
        allIncludedRoots = allIncludedTypes.stream().filter(t -> !hasParent.contains(t)).toList();

        heightOrderedTypes = generateHeightOrder(allIncludedRoots, subtypeMap);
        this.isClosedTypeWorld = isClosedTypeWorld;
    }

    private int getNumTypeCheckSlots() {
        assert numTypeCheckSlots != UNINITIALIZED_TYPECHECK_SLOTS;
        return numTypeCheckSlots;
    }

    private void setNumTypeCheckSlots(int num) {
        assert numTypeCheckSlots == UNINITIALIZED_TYPECHECK_SLOTS;
        numTypeCheckSlots = num;
    }

    /**
     * Checks whether this type should be included.
     * <p>
     * Currently, all types are included; however, in the future, only reachable types should be
     * included.
     */
    private static boolean shouldIncludeType(HostedType type) {
        assert type != null;
        return true;
    }

    /**
     * Checks whether the given type is present within allIncludedTypes.
     */
    private boolean isTypePresent(HostedType type) {
        return type != null && allIncludedTypes.contains(type);
    }

    /**
     * For type checking purposes, arrays with an interface element type should also be considered
     * as interfaces.
     */
    private static boolean isInterfaceOrInterfaceArray(HostedType type) {
        return type.isInterface() || (type.isArray() && type.getBaseType().isInterface());
    }

    /**
     * Returns the short equivalent of the integer value while ensuring the value does not exceed
     * the slot capacity.
     */
    private static short getShortValue(int intValue) {
        assert intValue < (1 << 16);
        return (short) intValue;
    }

    /**
     * Calculating a sorted list based on the height of each node. This allows one to compute many
     * graph traits in one iteration of the nodes. When height are same, elements of list are sorted
     * by name.
     */
    private static List<HostedType> generateHeightOrder(List<HostedType> roots, Map<HostedType, List<HostedType>> subtypeMap) {

        Set<HostedType> allTypes = subtypeMap.keySet();
        /* Set initial height of all nodes to an impossible height. */
        Map<HostedType, Integer> heightMap = new HashMap<>();
        allTypes.forEach(t -> heightMap.put(t, Integer.MIN_VALUE));

        /* Find the height of each tree. */
        for (HostedType root : roots) {
            generateHeightOrderHelper(0, root, subtypeMap, heightMap, allTypes);
        }

        /* Create a sorted array from this information. */
        Comparator<HostedType> comparator = Comparator.<HostedType> comparingInt(heightMap::get).thenComparing(TYPECHECK_COMPARATOR);
        return allTypes.stream().sorted(comparator).toList();
    }

    /**
     * Helper method to assist with determining the height of each node.
     */
    private static void generateHeightOrderHelper(int depth, HostedType type, Map<HostedType, List<HostedType>> subtypeMap, Map<HostedType, Integer> heightMap, Set<HostedType> allTypes) {
        assert allTypes.contains(type);

        Integer currentHeight = heightMap.get(type);
        if (depth > currentHeight) {
            heightMap.put(type, depth);
            for (HostedType subtype : subtypeMap.get(type)) {
                generateHeightOrderHelper(depth + 1, subtype, subtypeMap, heightMap, allTypes);
            }
        }
    }

    /**
     * Generates a list of immediate subtypes for each included type.
     * <p>
     * Because potentially not all parent array types are present, a type parent map is initially
     * calculated for the element types. Then, for each dimension, each present array type is linked
     * to its nearest reachable parent.
     * <p>
     * This method assumes that the entire type hierarchy is included for element types, but not for
     * array types.
     */
    private Map<HostedType, List<HostedType>> computeSubtypeInformation() {
        Map<HostedType, EconomicSet<HostedType>> subtypes = new HashMap<>();

        /* Creating an element parent map, where each element type points to its parents. */
        List<HostedType> allElementTypes = allTypes.stream().filter(t -> !t.isArray()).toList();
        Map<HostedType, List<HostedType>> elementParentMap = computeElementParentMap(allElementTypes);

        /* Finding the roots of the parent map. */
        EconomicSet<HostedType> hasSubtype = EconomicSet.create();
        elementParentMap.forEach((_, parents) -> hasSubtype.addAll(parents));
        List<HostedType> elementParentMapRoots = allElementTypes.stream().filter(t -> !hasSubtype.contains(t)).toList();

        List<HostedType> heightOrderedElements = generateHeightOrder(elementParentMapRoots, elementParentMap);

        /* Finding the included subtype information for each array depth. */
        int dimension = 0;
        boolean typePresent;
        do {
            typePresent = addDimensionSubtypeEntries(dimension, subtypes, elementParentMap, heightOrderedElements);

            dimension++;
        } while (typePresent);

        /* Convert values into a sorted list. */
        Map<HostedType, List<HostedType>> result = new HashMap<>();
        subtypes.forEach((k, v) -> result.put(k, v.toHashSet().stream().sorted(TYPECHECK_COMPARATOR).toList()));

        return result;
    }

    /**
     * Compute parents of each element type. A type's parents is its superclass and all interfaces
     * the type implements.
     */
    private Map<HostedType, List<HostedType>> computeElementParentMap(List<HostedType> allElementTypes) {
        Map<HostedType, List<HostedType>> result = new HashMap<>();

        for (HostedType type : allElementTypes) {
            ArrayList<HostedType> parents = new ArrayList<>();

            if (type.getSuperclass() != null) {
                parents.add(type.getSuperclass());
            }
            if (type.isInterface() && type.getInterfaces().length == 0) {
                parents.add(objectType);
            }
            for (HostedInterface interf : type.getInterfaces()) {
                parents.add(interf);
            }

            result.put(type, parents);
        }

        return result;
    }

    /**
     * This method adds to the {@link #subtypeMap} all links for the requested dimension. Because
     * potentially not all parent array types are included within {@link #allIncludedTypes}, each
     * included array type must be linked to its nearest included parent. This is accomplished by
     * iterating through the element parent map, determining which types are included, and assigning
     * included subtypes to their first included parents.
     */
    private boolean addDimensionSubtypeEntries(int dimension,
                    Map<HostedType, EconomicSet<HostedType>> subtypes,
                    Map<HostedType, List<HostedType>> elementParentMap,
                    List<HostedType> heightOrderedElements) {

        /* Whether any type of this dimension was found. */
        boolean typePresent = false;

        /*
         * The subtype map. For each type, it holds the either a) if a type's array subtype is
         * included, then the array subtype b) otherwise, it holds the subtype's first included
         * array subtypes.
         */
        Map<HostedType, EconomicSet<HostedType>> includedArraySubtypesMap = new HashMap<>();
        heightOrderedElements.forEach(t -> includedArraySubtypesMap.put(t, EconomicSet.create()));

        for (HostedType type : heightOrderedElements) {
            EconomicSet<HostedType> includedArraySubtypes;
            HostedType arrayType = type.getArrayClass(dimension);
            if (isTypePresent(arrayType)) {
                /* Since this array type is included, it's parents should point to it. */
                includedArraySubtypes = EconomicSet.create(1);
                includedArraySubtypes.add(arrayType);
                typePresent = true;
            } else {
                /*
                 * Since this type is not included, it's parents should point to this type's
                 * subtypes which are included.
                 */
                includedArraySubtypes = includedArraySubtypesMap.get(type);
            }

            for (HostedType parent : elementParentMap.get(type)) {
                includedArraySubtypesMap.get(parent).addAll(includedArraySubtypes);
            }
        }

        /* If no type found, then don't need to add any subtype information */
        if (typePresent) {

            /* Filtering out types which are not included and converting keys to array types. */
            Map<HostedType, EconomicSet<HostedType>> filteredArraySubtypesMap = new HashMap<>();
            includedArraySubtypesMap.forEach((k, v) -> {
                HostedType arrayType = k.getArrayClass(dimension);
                if (isTypePresent(arrayType)) {
                    filteredArraySubtypesMap.put(arrayType, v);
                }
            });

            if (dimension > 0) {
                /*
                 * Array type roots need to added as subtypes to the appropriate Object,
                 * Serializable, and Cloneable parent types links
                 */

                /* Getting filteredArraySubtypesMap roots. */
                EconomicSet<HostedType> typesWithSubtypes = EconomicSet.create();
                filteredArraySubtypesMap.forEach((_, v) -> typesWithSubtypes.addAll(v));
                List<HostedType> roots = filteredArraySubtypesMap.keySet().stream().filter(t -> !typesWithSubtypes.contains(t)).toList();

                HostedType parentObjectType = getHighestDimArrayType(objectType, dimension - 1);
                HostedType parentCloneableType = getHighestDimArrayType(cloneableType, dimension - 1);
                HostedType parentSerializableType = getHighestDimArrayType(serializableType, dimension - 1);
                subtypes.get(parentObjectType).addAll(roots);
                subtypes.get(parentCloneableType).addAll(roots);
                subtypes.get(parentSerializableType).addAll(roots);
            }

            /* Passing included entries to the subtypeMap. */
            filteredArraySubtypesMap.forEach((k, v) -> {
                assert isTypePresent(k);
                subtypes.put(k, v);
            });
        }

        return typePresent;
    }

    /**
     * Retrieves the highest dimensioned array for the provided type in the range [0, dimMax].
     */
    private HostedType getHighestDimArrayType(HostedType type, int dimMax) {
        assert type != null;
        int dim = dimMax;
        HostedType result;
        do {
            result = type.getArrayClass(dim);
            dim--;
        } while (!isTypePresent(result));

        return result;
    }

    /**
     * This method set's the universe's orderedType collection, and for each HostedType, sets the
     * following fields:
     * <ul>
     * <li>typeID</li>
     * <li>subTypes</li>
     * <li>strengthenStampType</li>
     * <li>uniqueConcreteImplementation</li>
     * </ul>
     * <p>
     * The stamps are calculated by performing a dataflow analysis of the {@link #subtypeMap}.
     */
    public void buildTypeInformation(HostedUniverse hUniverse, int startingTypeID, int startingInterfaceID) {
        assert startingInterfaceID > 0 : "InterfaceID must not be 0 to be distinct from empty hash table entries when using interface hashing";
        hUniverse.orderedTypes = heightOrderedTypes;

        UnmodifiableEconomicMap<JavaType, Integer> interfaceIdLookup = rankInterfacesByImplementors();

        int nextInterfaceID = startingInterfaceID + interfaceIdLookup.size();
        int nextTypeID = startingTypeID;

        for (HostedType type : heightOrderedTypes) {
            if (type.typeID != -1) {
                assert type.loadedFromPriorLayer && type.typeID < startingTypeID && type.interfaceID < startingInterfaceID : "Type initialized multiple times: " + type;
            } else {
                type.typeID = nextTypeID++;
                if (type.isInterface()) {
                    if (interfaceIdLookup.containsKey(type)) {
                        type.interfaceID = interfaceIdLookup.get(type);
                    } else {
                        type.interfaceID = nextInterfaceID++;
                    }
                } else {
                    type.interfaceID = DynamicHub.NO_INTERFACE_ID;
                }
            }
            VMError.guarantee(type.subTypes == null, "Type initialized multiple times: %s", type);
            type.subTypes = subtypeMap.get(type).toArray(HostedType.EMPTY_ARRAY);
        }

        DynamicHubSupport.currentLayer().setMaxTypeIds(nextTypeID, nextInterfaceID);

        /*
         * Search through list in reverse order so that all of a type's subtypes are traversed
         * before itself.
         */
        for (int i = heightOrderedTypes.size() - 1; i >= 0; i--) {
            HostedType type = heightOrderedTypes.get(i);

            if (!type.isLeaf() && !isClosedTypeWorld) {
                /*
                 * With an open type world analysis we have to assume that a non-final type can have
                 * multiple instantiated subtypes.
                 */
                type.strengthenStampType = type;
                type.uniqueConcreteImplementation = null;
                continue;
            }

            HostedType subtypeStampType = null;
            for (HostedType child : subtypeMap.get(type)) {
                VMError.guarantee(child.strengthenStampType != HostedType.UNINITIALIZED);
                if (child.strengthenStampType != null) {
                    if (subtypeStampType != null && !subtypeStampType.equals(child.strengthenStampType)) {
                        /* The join of instantiated subtypes is this type. */
                        subtypeStampType = type;
                        break;
                    } else {
                        subtypeStampType = (HostedType) child.strengthenStampType;
                    }
                }
            }

            boolean isInstantiated = type.getWrapped().isInstantiated();
            assert !isInstantiated ||
                            ((type.isInstanceClass() &&
                                            !Modifier.isAbstract(type.getModifiers())) || type.isArray());

            if (subtypeStampType == null) {
                /* Type has no instantiated subtypes. */
                if (isInstantiated) {
                    type.strengthenStampType = type;
                    /*
                     * We exclude Word types, since all implementations that we might see during
                     * native image generation are not present at run time.
                     */
                    type.uniqueConcreteImplementation = type.isWordType() ? null : type;
                } else {
                    /*
                     * A final type has no future subtypes, but application code can still create
                     * its first instance in a later layer. The type may be known only through a method
                     * signature and need not yet be reachable. Only core types have a closed set of
                     * allocations in an open type world.
                     */
                    boolean mayBeInstantiatedLater = !isClosedTypeWorld && type.getStorageKind().isObject() && !type.getWrapped().getUniverse().hostVM().isCoreType(type.getWrapped());
                    type.strengthenStampType = mayBeInstantiatedLater ? type : null;
                    type.uniqueConcreteImplementation = null;
                }
            } else if (subtypeStampType.equals(type)) {
                /* Type has multiple instantiated subtypes. */
                type.strengthenStampType = type;
                type.uniqueConcreteImplementation = null;
            } else {
                /*
                 * Type has a single instantiated child type which covers all instantiated subtypes.
                 */
                if (isInstantiated) {
                    type.strengthenStampType = type;
                    type.uniqueConcreteImplementation = null;
                } else {
                    type.strengthenStampType = subtypeStampType;
                    VMError.guarantee(subtypeStampType.uniqueConcreteImplementation != HostedType.UNINITIALIZED);
                    type.uniqueConcreteImplementation = subtypeStampType.uniqueConcreteImplementation;
                }
            }
        }
    }

    /**
     * Calculates all of the needed type check id information and stores it in the HostedTypes.
     */
    public boolean calculateClosedTypeWorldTypeMetadata() {
        ClassIDBuilder classBuilder = new ClassIDBuilder(objectType, allIncludedRoots, heightOrderedTypes, subtypeMap);
        classBuilder.computeSlots();
        InterfaceIDBuilder interfaceBuilder = new InterfaceIDBuilder(classBuilder.numClassSlots, heightOrderedTypes, subtypeMap);
        interfaceBuilder.computeSlots();
        generateClosedTypeWorldTypeMetadata(classBuilder, interfaceBuilder);
        assert ClosedTypeWorldTypeCheckValidator.compareTypeIDResults(heightOrderedTypes);
        return true;
    }

    /**
     * Combines the class and interface slots array into one array of shorts and sets this
     * information in the hosted type.
     */
    private void generateClosedTypeWorldTypeMetadata(ClassIDBuilder classBuilder, InterfaceIDBuilder interfaceBuilder) {
        int numClassSlots = classBuilder.numClassSlots;
        int numSlots = numClassSlots + interfaceBuilder.numInterfaceSlots;
        setNumTypeCheckSlots(numSlots);
        for (HostedType type : allIncludedTypes) {
            short[] typeCheckSlots = new short[numSlots];

            int[] slots = classBuilder.classSlotIDMap.get(type);
            for (int i = 0; i < slots.length; i++) {
                typeCheckSlots[i] = getShortValue(slots[i]);
                assert typeCheckSlots[i] < SLOT_CAPACITY;
            }

            slots = interfaceBuilder.interfaceSlotIDMap.get(type);
            if (slots != null) {
                for (int i = 0; i < slots.length; i++) {
                    typeCheckSlots[numClassSlots + i] = getShortValue(slots[i]);
                    assert typeCheckSlots[numClassSlots + i] < SLOT_CAPACITY;
                }
            }

            type.setClosedTypeWorldTypeCheckSlots(typeCheckSlots);
        }
    }

    /**
     * Contains all logic needed to assign the class slot ids.
     */
    private static final class ClassIDBuilder {
        final HostedType objectType;
        final List<HostedType> allIncludedRoots;
        final List<HostedType> heightOrderedTypes;
        final Map<HostedType, List<HostedType>> subtypeMap;

        final Map<HostedType, int[]> classSlotIDMap = new HashMap<>();
        int numClassSlots = -1;

        private static final class TypeState {
            final int reservedID;
            final int slotNum;
            final int assignedID;
            final int maxSubtypeID;

            private TypeState(int reservedID, int slotNum, int assignedID, int maxSubtypeID) {
                this.reservedID = reservedID;
                this.slotNum = slotNum;
                this.assignedID = assignedID;
                this.maxSubtypeID = maxSubtypeID;
            }
        }

        ClassIDBuilder(HostedType objectType, List<HostedType> allIncludedRoots, List<HostedType> heightOrderedTypes, Map<HostedType, List<HostedType>> subtypeMap) {
            this.objectType = objectType;
            this.heightOrderedTypes = heightOrderedTypes;
            this.allIncludedRoots = allIncludedRoots;
            this.subtypeMap = subtypeMap;
        }

        void computeSlots() {
            Map<HostedType, Integer> numClassDescendantsMap = computeNumClassDescendants();
            calculateIDs(numClassDescendantsMap);
        }

        Map<HostedType, Integer> computeNumClassDescendants() {
            Map<HostedType, Integer> numClassDescendantsMap = new HashMap<>();
            for (int i = heightOrderedTypes.size() - 1; i >= 0; i--) {
                HostedType type = heightOrderedTypes.get(i);
                if (isInterfaceOrInterfaceArray(type)) {
                    continue;
                }
                int numDescendants = 0;
                for (HostedType child : subtypeMap.get(type)) {
                    if (isInterfaceOrInterfaceArray(child)) {
                        continue;
                    }
                    /* Adding child and its descendants. */
                    numDescendants += 1 + numClassDescendantsMap.get(child);
                }
                numClassDescendantsMap.put(type, numDescendants);
            }
            return numClassDescendantsMap;
        }

        /**
         * This method calculates the information needed to complete a type check against a
         * non-interface type. Due to Java's single inheritance property, the superclass type
         * hierarchy forms a tree. As pointed out in "Determining type, part, color and time
         * relationships" by Schubert et al., by assigning IDs via a preorder graph traversal, all
         * of a class type's subtype IDs are grouped together.
         * <p>
         * In our algorithm, in order to guarantee ID information can fit into two bytes, the type
         * ids are spread out into multiple slots when the two byte capacity is exceeded. To do so,
         * the concept of a reservedID is introduced. ReservedIDs are assigned backwards from the
         * slot's capacity and are used to guarantee subtyping works correct when a type's subtypes
         * will overfill the current slot.
         */
        void calculateIDs(Map<HostedType, Integer> numClassDescendantsMap) {
            ArrayList<Integer> currentIDs = new ArrayList<>();
            ArrayList<Integer> numReservedIDs = new ArrayList<>();
            currentIDs.add(0);
            numReservedIDs.add(0);
            for (HostedType root : allIncludedRoots) {
                assignID(root, numClassDescendantsMap, currentIDs, numReservedIDs);
            }

            /* Recording the number of slots reserved for class IDs. */
            assert numClassSlots == -1;
            numClassSlots = currentIDs.size();

            /* Setting class slot for interfaces to be the same as the object type. */
            for (HostedType type : heightOrderedTypes) {
                if (isInterfaceOrInterfaceArray(type)) {
                    int dim = type.getArrayDimension();
                    assert !classSlotIDMap.containsKey(type);
                    classSlotIDMap.put(type, classSlotIDMap.get(objectType.getArrayClass(dim)));
                }
            }
        }

        /**
         * This method assigns ids to class types. Interfaces are performed using the information
         * calculated in {@link InterfaceIDBuilder}.
         */
        void assignID(HostedType type, Map<HostedType, Integer> numClassDescendantsMap, ArrayList<Integer> currentIDs, ArrayList<Integer> numReservedIDs) {
            assert !isInterfaceOrInterfaceArray(type);

            int numClassDescendants = numClassDescendantsMap.get(type);
            TypeState state = generateTypeState(numClassDescendants, currentIDs, numReservedIDs);
            int reservedID = state.reservedID;
            int slotNum = state.slotNum;
            int assignedID = state.assignedID;
            int maxSubtypeID = state.maxSubtypeID;

            assert !classSlotIDMap.containsKey(type);
            classSlotIDMap.put(type, currentIDs.stream().mapToInt(n -> n).toArray());

            /* Now assigning IDs to children. */
            for (HostedType subtype : subtypeMap.get(type)) {
                if (isInterfaceOrInterfaceArray(subtype)) {

                    /*
                     * Only iterate through the class hierarchy.
                     */
                    continue;
                }
                assignID(subtype, numClassDescendantsMap, currentIDs, numReservedIDs);

                assert currentIDs.get(slotNum) >= assignedID; // IDs should always be increasing.
            }

            /* Validating calculation of maxSubtypeID. */
            assert currentIDs.get(slotNum) == maxSubtypeID;

            /* Record type's slot and range. */
            type.setTypeCheckSlot(getShortValue(slotNum));
            type.setTypeCheckRange(getShortValue(assignedID), getShortValue(maxSubtypeID - assignedID + 1));
            if (reservedID != 0) {
                /* Must distinguish subsequent ID assignments from this type. */
                assert numReservedIDs.get(slotNum) == reservedID;
                int newNumReservedIDs = reservedID - 1;
                numReservedIDs.set(slotNum, newNumReservedIDs);
                currentIDs.set(slotNum, newNumReservedIDs == 0 ? 0 : SLOT_CAPACITY - newNumReservedIDs);
            }
        }

        static TypeState generateTypeState(int numClassDescendants, ArrayList<Integer> currentIDs, ArrayList<Integer> numReservedIDs) {
            /*
             * A reserved ID is assigned when this type's slot will overflow while assigning IDs to
             * its subtypes.
             */
            int reservedID = 0;
            int slotNum = currentIDs.size() - 1;
            /* first trying to assign next sequential id. */
            int assignedID = currentIDs.get(slotNum) + 1;
            /* Number of slot currently reserved. This effectively lowers the slot's capacity. */
            int currentNumReservedIDs = numReservedIDs.get(slotNum);
            int currentCapacity = SLOT_CAPACITY - currentNumReservedIDs;
            assert assignedID <= currentCapacity;

            if (assignedID == currentCapacity) {
                /*
                 * No more space left. Assigning overflowed slot appropriate "end" value.
                 */
                currentIDs.set(slotNum, currentNumReservedIDs == 0 ? 0 : SLOT_CAPACITY - currentNumReservedIDs);
                slotNum++;
                currentIDs.add(0);
                currentNumReservedIDs = 0;
                currentCapacity = SLOT_CAPACITY;
                numReservedIDs.add(currentNumReservedIDs);
                assignedID = 1;
            }
            int maxSubtypeID = assignedID + numClassDescendants;
            if (maxSubtypeID >= currentCapacity) {
                /*
                 * Means this types descendants will overfill this slot. In this case, need to
                 * reserved an ID and force all descendants to have values between the current
                 * assignable and the reserved ID (inclusive). Non-descendants are then assigned the
                 * next ID (mod capacity).
                 */
                if (assignedID + 1 == currentCapacity) {
                    /*
                     * Not enough space to add a reserved slot at end of the list, so must move to
                     * next slot.
                     */
                    currentIDs.set(slotNum, currentNumReservedIDs == 0 ? 0 : SLOT_CAPACITY - currentNumReservedIDs);
                    slotNum++;
                    currentIDs.add(0);
                    currentNumReservedIDs = 0;
                    currentCapacity = SLOT_CAPACITY;
                    numReservedIDs.add(currentNumReservedIDs);
                    assignedID = 1;
                    maxSubtypeID = assignedID + numClassDescendants;
                }

                /*
                 * Have to recheck whether a reservedID is needed since a new slot may have been
                 * added.
                 */
                if (maxSubtypeID >= currentCapacity) {
                    currentNumReservedIDs++;
                    reservedID = currentNumReservedIDs;
                    maxSubtypeID = SLOT_CAPACITY - reservedID;
                    numReservedIDs.set(slotNum, currentNumReservedIDs);
                }
            }

            currentIDs.set(slotNum, assignedID);

            return new TypeState(reservedID, slotNum, assignedID, maxSubtypeID);
        }

    }

    /**
     * Contains all logic needed to assign the interface slot ids.
     */
    private static final class InterfaceIDBuilder {
        final List<HostedType> heightOrderedTypes;
        final Map<HostedType, List<HostedType>> subtypeMap;
        final int startingSlotNum;

        final Map<HostedType, int[]> interfaceSlotIDMap = new HashMap<>();
        int numInterfaceSlots = -1;

        /**
         * This class is used to represent a type which is part of the interface graph
         * ({@link Graph}).
         */
        private static final class Node {
            static final Node[] EMPTY_ARRAY = new Node[0];

            /**
             * A link to all interfaces a node implements, including itself if {@link #isInterface}.
             * This information is used for identifying nodes which can be merged.
             */
            Node[] sortedAncestors;
            Node[] sortedDescendants;

            int id;
            final HostedType type;
            final boolean isInterface;

            EconomicSet<HostedType> duplicates;

            Node(int id, HostedType type, boolean isInterface) {
                this.id = id;
                this.type = type;
                this.isInterface = isInterface;
            }
        }

        /**
         * This is the "interface graph" used to represent interface subtyping dependencies. Within
         * this graph, each node has a direct edge to all of the interfaces it implements.
         */
        private static class Graph {
            Node[] nodes;
            Node[] interfaceNodes;

            Graph(Node[] nodes) {
                this.nodes = nodes;
            }

            /*
             * This method tries to merge classes which implement the same interfaces into a single
             * node.
             *
             * Because typechecks against interfaces is partitioned from typechecks against class
             * types, it is possible for multiple classes to be represented by the same interface
             * node, provided they implement the same interfaces. Merging these "duplicate" classes
             * into a single node has many benefits, including improving build-time performance and
             * potentially reducing the number of interface slots.
             */
            void mergeDuplicates() {
                Map<Integer, ArrayList<Node>> interfaceHashMap = new HashMap<>();
                Map<Integer, ArrayList<Node>> classHashMap = new HashMap<>();
                Map<Node, EconomicSet<HostedType>> duplicateMap = new HashMap<>();

                /*
                 * First group each node based on a hash of its ancestors. This hashing reduces the
                 * number of nodes which need to be checked against for duplicates.
                 */
                for (Node node : nodes) {
                    Node[] ancestors = node.sortedAncestors;

                    int length = ancestors.length;
                    assert length != 0;

                    boolean isNodeInterface = node.isInterface;
                    if (length == 1) {
                        /*
                         * If a node has a single interface, and it is a class, then it should be
                         * merged into the interface.
                         */
                        if (!isNodeInterface) {
                            Node ancestor = ancestors[0];
                            recordDuplicateRelation(duplicateMap, ancestor, node);
                            nodes[node.id] = null;
                        }
                    } else {
                        int hash = getDuplicateHash(ancestors);
                        /*
                         * Have separate maps for interfaces and classes so that, when possible,
                         * classes are merged into the appropriate interface node. Note that it is
                         * not possible to merge interfaces into each other.
                         */
                        Map<Integer, ArrayList<Node>> destinationMap = isNodeInterface ? interfaceHashMap : classHashMap;
                        destinationMap.computeIfAbsent(hash, _ -> new ArrayList<>()).add(node);
                    }
                }

                /* First trying to merge classes into a matching interface. */
                for (Map.Entry<Integer, ArrayList<Node>> entry : interfaceHashMap.entrySet()) {
                    ArrayList<Node> interfaces = entry.getValue();
                    ArrayList<Node> classes = classHashMap.get(entry.getKey());
                    if (classes == null) {
                        /*
                         * Not guaranteed any classes will exist which can be merged into this
                         * interface.
                         */
                        continue;
                    }
                    for (Node interfaceNode : interfaces) {
                        for (int i = 0; i < classes.size(); i++) {
                            Node classNode = classes.get(i);
                            if (classNode == null) {
                                /*
                                 * It is possible for this class to have already been merged into
                                 * another interface.
                                 */
                                continue;
                            }
                            if (tryMergeNodes(duplicateMap, interfaceNode, classNode)) {
                                classes.set(i, null);
                            }
                        }
                    }
                }

                /* Next, trying to merge classes into one another. */
                for (Map.Entry<Integer, ArrayList<Node>> entry : classHashMap.entrySet()) {
                    ArrayList<Node> classes = entry.getValue();
                    int numClasses = classes.size();
                    for (int i = 0; i < numClasses - 1; i++) {
                        Node classNode = classes.get(i);
                        if (classNode == null) {
                            /* Class may have been already merged. */
                            continue;
                        }
                        for (int j = i + 1; j < numClasses; j++) {
                            Node duplicateCandidate = classes.get(j);
                            if (duplicateCandidate == null) {
                                /* Class may have been already merged. */
                                continue;
                            }
                            if (tryMergeNodes(duplicateMap, classNode, duplicateCandidate)) {
                                classes.set(j, null);
                            }
                        }
                    }
                }

                /* Recording all duplicates within the merged node. */
                for (Map.Entry<Node, EconomicSet<HostedType>> entry : duplicateMap.entrySet()) {
                    entry.getKey().duplicates = entry.getValue();
                }

                /* Removing all empty nodes from the array. */
                ArrayList<Node> compactedNodeArray = new ArrayList<>();
                for (Node node : nodes) {
                    if (node == null) {
                        continue;
                    }
                    /* Have to recalculate the ids. */
                    node.id = compactedNodeArray.size();
                    compactedNodeArray.add(node);
                }
                nodes = compactedNodeArray.toArray(Node.EMPTY_ARRAY);
            }

            /**
             * This hash is used to help quickly identify potential duplicates within the graph.
             */
            static int getDuplicateHash(Node[] ancestors) {
                int length = ancestors.length;
                return (length << 16) + Arrays.stream(ancestors).mapToInt(n -> n.id * n.id).sum();
            }

            boolean tryMergeNodes(Map<Node, EconomicSet<HostedType>> duplicateMap, Node node, Node duplicateCandidate) {
                if (areDuplicates(node, duplicateCandidate)) {
                    /* removing node b and marking it as a duplicate of node a */
                    recordDuplicateRelation(duplicateMap, node, duplicateCandidate);

                    int duplicateIdx = duplicateCandidate.id;
                    assert !nodes[duplicateIdx].isInterface; // shouldn't be removing interfaces
                    /* removing the node from the map */
                    nodes[duplicateIdx] = null;
                    return true;
                }
                return false;
            }

            /**
             * Two nodes are duplicates if their ancestors exactly match.
             */
            static boolean areDuplicates(Node a, Node b) {
                Node[] aAncestors = a.sortedAncestors;
                Node[] bAncestors = b.sortedAncestors;
                if (aAncestors.length != bAncestors.length) {
                    return false;
                }
                for (int i = 0; i < aAncestors.length; i++) {
                    if (aAncestors[i] != bAncestors[i]) {
                        return false;
                    }
                }
                return true;
            }

            /**
             * Recording duplicate information which later will be placed into the merged nodes.
             */
            static void recordDuplicateRelation(Map<Node, EconomicSet<HostedType>> duplicateMap, Node node, Node duplicate) {
                assert !duplicateMap.containsKey(duplicate) : "By removing this node, duplicate records are being lost.";
                duplicateMap.computeIfAbsent(node, _ -> EconomicSet.create(1)).add(duplicate.type);
            }

            /**
             * Computing the descendants for each node of interface type. This information is needed
             * to determine which nodes must be assigned contiguous type ids.
             */
            void generateDescendantIndex() {
                Map<Node, Set<Node>> descendantMap = new HashMap<>();
                Node[] emptyDescendant = Node.EMPTY_ARRAY;
                ArrayList<Node> interfaceList = new ArrayList<>();

                // iterating through children before parents
                for (int i = nodes.length - 1; i >= 0; i--) {
                    Node node = nodes[i];
                    if (node.isInterface) {
                        // recording descendant information
                        Set<Node> descendants = descendantMap.computeIfAbsent(node, _ -> new HashSet<>()); // noEconomicSet
                        descendants.add(node);
                        Node[] descendantArray = descendants.toArray(Node.EMPTY_ARRAY);
                        Arrays.sort(descendantArray, Comparator.comparingInt(n -> n.id));
                        node.sortedDescendants = descendantArray;
                        interfaceList.add(node);

                    } else {
                        // non-interface nodes don't have any requirements
                        node.sortedDescendants = emptyDescendant;
                    }
                    /*
                     * Relaying descendants to ancestors, but only need to add oneself, not all
                     * ancestors, due to the guarantees about the interface graph
                     */
                    for (Node ancestor : node.sortedAncestors) {
                        descendantMap.computeIfAbsent(ancestor, _ -> new HashSet<>()).add(node); // noEconomicSet
                    }
                }
                this.interfaceNodes = interfaceList.toArray(Node.EMPTY_ARRAY);
            }

            /*
             * Given the set of included types ordered by maximum height, this method creates the
             * appropriate interface graph.
             */
            static Graph buildInterfaceGraph(List<HostedType> heightOrderedTypes, Map<HostedType, List<HostedType>> subtypeMap) {
                Map<HostedType, EconomicSet<Node>> interfaceAncestors = new HashMap<>();

                /* By the time a node is reached, it will have all needed parent information. */
                ArrayList<Node> nodes = new ArrayList<>();
                for (HostedType type : heightOrderedTypes) {

                    boolean isTypeInterface = isInterfaceOrInterfaceArray(type);
                    EconomicSet<Node> ancestors = interfaceAncestors.computeIfAbsent(type, _ -> isTypeInterface ? EconomicSet.create() : null);
                    if (ancestors == null) {
                        /* This node does not need to be part of the interface graph */
                        continue;
                    }

                    int id = nodes.size();
                    Node newNode = new Node(id, type, isTypeInterface);
                    nodes.add(newNode);

                    if (isTypeInterface) {
                        ancestors.add(newNode);
                    }
                    Node[] sortedAncestors = ancestors.toArray(new Node[ancestors.size()]);
                    Arrays.sort(sortedAncestors, Comparator.comparingInt(n -> n.id));
                    newNode.sortedAncestors = sortedAncestors;

                    /* Passing ancestor information to children. */
                    for (HostedType child : subtypeMap.get(type)) {
                        interfaceAncestors.computeIfAbsent(child, _ -> EconomicSet.create()).addAll(ancestors);
                    }
                }

                return new Graph(nodes.toArray(Node.EMPTY_ARRAY));
            }

        }

        /**
         * This class represents a single ordering constraint. For range type checks to be possible,
         * all nodes contained within a contiguous group must have contiguous type ids.
         */
        private static final class ContiguousGroup {
            final int[] sortedGroupIds;

            PrimeMatrix primeMatrix;

            /* Using a timestamp to limit the number of times each group is checked. */
            int lastTimeStamp = -1; // hasn't been checked yet

            ContiguousGroup(int[] sortedGroupIds) {
                this.sortedGroupIds = sortedGroupIds;
            }
        }

        /**
         * This class manages a single slot and its constraints.
         */
        private static final class InterfaceSlot {

            enum AddGroupingResult {
                CAPACITY_OVERFLOW,
                INVALID_C1P,
                SUCCESS,
            }

            /**
             * This slot's index.
             */
            final int id;
            int currentTimeStamp;

            /**
             * The number of IDs currently needed to cover the type checks contained within this
             * slot.
             */
            int numReservedIDs;

            /**
             * The prime matrices currently associated with this slot. See {@link PrimeMatrix} for
             * its definition.
             */
            Set<PrimeMatrix> matrices = new HashSet<>(); // noEconomicSet(streaming)
            /**
             * A map from an id to all of the ContiguousGroups which contain that id.
             */
            Map<Integer, EconomicSet<ContiguousGroup>> columnToGroupingMap = new HashMap<>();

            InterfaceSlot(int id) {
                this.id = id;
                currentTimeStamp = 0;
                /* Initially, one id is reserved for nodes not utilizing this slot. */
                numReservedIDs = 1;
            }

            /**
             * Attempts to add an interface's constraints to this slot. If it can't, then the
             * internal state is unchanged.
             *
             * @return whether the interface's constraints were added to this slot
             */
            AddGroupingResult tryAddGrouping(Node interfaceNode) {
                // first, create new grouping requirement representing this node
                int[] sortedGroupIds = Arrays.stream(interfaceNode.sortedDescendants).mapToInt(n -> n.id).toArray();
                ContiguousGroup newGrouping = new ContiguousGroup(sortedGroupIds);

                /*
                 * Next, determining which, if any, primeMatrices this new grouping links together.
                 */
                int timestamp = ++currentTimeStamp;
                ArrayList<ContiguousGroup> edges = new ArrayList<>();
                Set<PrimeMatrix> linkedPrimeMatrices = new HashSet<>(); // noEconomicSet(streaming)

                for (int column : sortedGroupIds) {
                    EconomicSet<ContiguousGroup> groupings = columnToGroupingMap.get(column);
                    if (groupings != null) {
                        for (ContiguousGroup existingGrouping : groupings) {
                            // only check group if it hasn't been checked already during this phase
                            if (existingGrouping.lastTimeStamp != timestamp) {
                                existingGrouping.lastTimeStamp = timestamp;
                                // seeing if the two groups strictly overlap
                                boolean strictlyOverlap = strictlyOverlaps(newGrouping, existingGrouping);
                                if (strictlyOverlap) {
                                    edges.add(existingGrouping);
                                    linkedPrimeMatrices.add(existingGrouping.primeMatrix);
                                }
                            }
                        }
                    }
                }

                /* Creating new prime matrix to represent the new connected subgraph. */
                PrimeMatrix newPrimeMatrix = new PrimeMatrix(newGrouping);
                newGrouping.primeMatrix = newPrimeMatrix;

                /*
                 * Link in connected prime matrices and check if new prime matrix satisfies
                 * consecutive ones property
                 */
                boolean satisfiesC1P = newPrimeMatrix.incorporateMatrices(linkedPrimeMatrices, edges);
                if (!satisfiesC1P) {
                    // Not successful: do not add any of this information.
                    return AddGroupingResult.INVALID_C1P;
                }

                // check the number of IDs needed still fit within the given capacity
                int numIDsDelta = newPrimeMatrix.c1POrdering.size() - linkedPrimeMatrices.stream().mapToInt(n -> n.c1POrdering.size()).sum();
                assert numIDsDelta >= 0; // new constraints cannot reduce number of IDs.
                int newNumReservedIDs = numReservedIDs + numIDsDelta;
                if (newNumReservedIDs > SLOT_CAPACITY) {
                    // too large -- cannot add this constraint.
                    return AddGroupingResult.CAPACITY_OVERFLOW;
                }

                /* Was successful -> need to update metadata. */
                // update size
                numReservedIDs = newNumReservedIDs;

                // add new prime matrix
                matrices.add(newPrimeMatrix);

                /*
                 * Remove invalidated prime matrices and update primeMatrix links in existing
                 * ContiguousGroups
                 */
                for (PrimeMatrix removedMatrix : linkedPrimeMatrices) {
                    // removing old matrix from set
                    matrices.remove(removedMatrix);
                    for (ContiguousGroup grouping : removedMatrix.containedGroups) {
                        grouping.primeMatrix = newPrimeMatrix;
                    }
                }

                // add new relation to proper columnToGroupingMap keys
                for (int connection : sortedGroupIds) {
                    columnToGroupingMap.computeIfAbsent(connection, _ -> EconomicSet.create()).add(newGrouping);
                }

                return AddGroupingResult.SUCCESS;
            }

            /**
             * This method is used to determine whether the two groups "strictly overlap", meaning:
             * <ol>
             * <li>There is a least one overlapping value</li>
             * <li>One group is not a subset of the other</li>
             * </ol>
             *
             * <p>
             * Note this method is assuming a and b are sorted, are not identical, and there is at
             * least one element of overlap.
             */
            static boolean strictlyOverlaps(ContiguousGroup a, ContiguousGroup b) {
                int[] aArray = a.sortedGroupIds;
                int[] bArray = b.sortedGroupIds;
                int aLength = aArray.length;
                int bLength = bArray.length;
                int aIdx = 0;
                int bIdx = 0;
                int numMatches = 0;
                while (aIdx < aLength && bIdx < bLength) {
                    int aValue = aArray[aIdx];
                    int bValue = bArray[bIdx];
                    if (aValue == bValue) {
                        numMatches++;
                        aIdx++;
                        bIdx++;
                    } else if (aValue < bValue) {
                        aIdx++;
                    } else {
                        /* aValue > bValue */
                        bIdx++;
                    }
                }
                int minLength = Math.min(aLength, bLength);
                /* Must have at least one element of overlap. */
                assert numMatches != 0 && numMatches <= minLength;
                /* The groups shouldn't be exactly the same, or else they could have been merged. */
                assert !(aLength == bLength && numMatches == aLength);
                return numMatches != minLength;
            }

            /**
             * Getting a valid C1P order for all nodes within this slot. Nodes part of the same set
             * can be assigned the same ID value.
             */
            List<BitSet> getC1POrder() {
                /*
                 * Order prime matrices based on the # of nodes, in decreasing order.
                 *
                 * By doing so, each retrieved matrix ordering will either be:
                 *
                 * 1. Non-intersecting with the previously added nodes. In this case the matrix's
                 * C1P ordering can be added to the end.
                 *
                 * 2. A subset of one set previously added nodes contains all of the matrix's nodes.
                 * In this case, that set can be split and the new C1P ordering can be added in this
                 * spot.
                 *
                 * When there are an equal number of nodes then we order the matrices by the ids of
                 * the contained nodes.
                 */
                Comparator<PrimeMatrix> comparator = Comparator.comparingInt((PrimeMatrix n) -> -1 * n.containedNodes.cardinality()).thenComparing((o1, o2) -> {
                    BitSet bitSet1 = o1.containedNodes;
                    BitSet bitSet2 = o2.containedNodes;
                    assert bitSet1.cardinality() != 0 && bitSet1.cardinality() == bitSet2.cardinality();
                    int idx1 = bitSet1.nextSetBit(0);
                    int idx2 = bitSet2.nextSetBit(0);
                    while (idx1 != -1 && idx2 != -1) {
                        if (idx1 != idx2) {
                            return Integer.compare(idx1, idx2);
                        }
                        idx1 = bitSet1.nextSetBit(idx1 + 1);
                        idx2 = bitSet2.nextSetBit(idx2 + 1);
                    }
                    throw VMError.shouldNotReachHere("Unable to differentiate between two Prime Matrices.");
                });

                List<PrimeMatrix> sizeOrderedMatrices = matrices.stream().sorted(comparator).toList();

                List<BitSet> c1POrdering = new ArrayList<>();
                BitSet coveredNodes = new BitSet();
                for (PrimeMatrix matrix : sizeOrderedMatrices) {

                    /* The new ordering constraints which must be applied. */
                    List<BitSet> newOrderingConstraints = matrix.c1POrdering;

                    assert !matrix.containedNodes.isEmpty(); // can't have an empty matrix

                    /*
                     * Because either all or not nodes will be contained, it is sufficient to check
                     * against one node.
                     */
                    int matrixRepresentativeIndex = matrix.containedNodes.nextSetBit(0);
                    boolean hasOverlap = coveredNodes.get(matrixRepresentativeIndex);
                    if (!hasOverlap) {
                        assert !coveredNodes.intersects(matrix.containedNodes);
                        /* No overlap -> just add nodes to end of the list. */
                        c1POrdering.addAll(newOrderingConstraints);
                        coveredNodes.or(matrix.containedNodes);

                    } else {
                        /*
                         * when there is overlap, all overlapping nodes will be in one set in the
                         * current list.
                         */
                        BitSet testBitSet = (BitSet) coveredNodes.clone();
                        testBitSet.and(matrix.containedNodes);
                        boolean result = testBitSet.equals(matrix.containedNodes);
                        assert result;

                        assert verifyC1POrderingProperty(c1POrdering, matrix);

                        for (int i = 0; i < c1POrdering.size(); i++) {
                            BitSet item = c1POrdering.get(i);
                            /* It is enough to use one node to find where the overlap is. */
                            hasOverlap = item.get(matrixRepresentativeIndex);
                            if (hasOverlap) {
                                item.andNot(matrix.containedNodes);
                                c1POrdering.addAll(i + 1, newOrderingConstraints);
                                if (item.isEmpty()) {
                                    c1POrdering.remove(i);
                                }
                                break;
                            }
                        }
                    }
                }

                return c1POrdering;
            }

            /**
             * Verifying assumption that all of the overlap will be confined to one set within the
             * current c1POrdering.
             */
            static boolean verifyC1POrderingProperty(List<BitSet> c1POrdering, PrimeMatrix matrix) {
                ArrayList<Integer> overlappingSets = new ArrayList<>();
                var watchdog = DeadlockWatchdog.singleton();
                for (int i = 0; i < c1POrdering.size(); i++) {
                    watchdog.recordActivity();
                    BitSet item = c1POrdering.get(i);
                    boolean hasOverlap = item.intersects(matrix.containedNodes);
                    if (hasOverlap) {
                        overlappingSets.add(i);
                    }
                }
                return overlappingSets.size() == 1;
            }
        }

        /**
         * Within consecutive one property (C1P) testing literature, in a graph where each
         * {@link ContiguousGroup} is a node and edges are between nodes that "strictly overlap",
         * the graph can be decomposed into connected subgraphs, known as prime matrices.
         * <p>
         * Once the graph's prime matrices have been identified, it is sufficient to test each prime
         * matrix individually for the C1P property.
         */
        private static class PrimeMatrix {

            final ContiguousGroup initialGroup;
            List<ContiguousGroup> containedGroups;

            /* all of the strictly ordered edges within this prime matrix */
            Map<ContiguousGroup, EconomicSet<ContiguousGroup>> edgeMap;

            /**
             * To verify the consecutive ones property (C1P), two data structures are needed, the
             * current ordering (c1POrdering) and another keeping track of all of the nodes
             * contained in the current ordering (containedNodes).
             */
            List<BitSet> c1POrdering;
            BitSet containedNodes;

            PrimeMatrix(ContiguousGroup initialGroup) {
                this.initialGroup = initialGroup;
                containedGroups = new ArrayList<>();
                containedGroups.add(initialGroup);
                edgeMap = new HashMap<>();
            }

            void initializeC1PInformation() {
                this.containedNodes = new BitSet();
                this.c1POrdering = new ArrayList<>();
            }

            void copyC1PInformation(PrimeMatrix src) {
                this.containedNodes = (BitSet) src.containedNodes.clone();
                this.c1POrdering = new ArrayList<>();
                for (BitSet entry : src.c1POrdering) {
                    this.c1POrdering.add((BitSet) entry.clone());
                }
            }

            /**
             * Adding in other prime matrices which strictly overlap the {@link #initialGroup}. All
             * of these prime matrices need to be combined into a single matrix, provided that an
             * ordering can be created where all of the contained groups satisfy the consecutive one
             * property.
             *
             * @param matrices the other prime matrices which need to be combined into this matrix
             * @param edges the links between the {@link #initialGroup} and groups within the other
             *            prime matrices
             */
            boolean incorporateMatrices(Set<PrimeMatrix> matrices, List<ContiguousGroup> edges) {
                assert containedGroups.size() == 1 : "Matrices can only be combined once";

                /*
                 * Finding the prime matrix being combined with the most ContainedGroups. By placing
                 * this prime matrix at the front of the spanning tree, it does not need to be
                 * rechecked for the consecutive ones property.
                 */
                PrimeMatrix largestMatrix = null;
                int largestMatrixSize = Integer.MIN_VALUE;
                for (PrimeMatrix matrix : matrices) {

                    int matrixSize = matrix.containedGroups.size();
                    assert matrixSize > 0;
                    if (matrixSize > largestMatrixSize) {
                        largestMatrixSize = matrixSize;
                        largestMatrix = matrix;
                    }
                }

                /* initializing the consecutive one property information */
                if (largestMatrix != null) {
                    copyC1PInformation(largestMatrix);
                } else {
                    initializeC1PInformation();
                }
                PrimeMatrix finalLargestMatrix = largestMatrix;

                /*
                 * To verify the C1P for the combined prime matrix, each ContiguousGroup requirement
                 * must be added, one by one, in the order of a travel of the matrix's spanning tree
                 * to see if a valid ordering can be created.
                 */
                List<ContiguousGroup> spanningTree = computeSpanningTree(edges, largestMatrix);
                int expectedNumNodes = 1 + matrices.stream().filter(n -> n != finalLargestMatrix).mapToInt(n -> n.containedGroups.size()).sum();
                assert spanningTree.size() == expectedNumNodes;
                for (ContiguousGroup grouping : spanningTree) {
                    if (!addGroupAndCheckC1P(grouping)) {
                        return false;
                    }
                }

                /*
                 * At this point the consecutive ones property has been satisfied for the combined
                 * matrix.
                 */

                /* Updating the contained groups and adding the connected prime matrix's edges. */
                for (PrimeMatrix matrix : matrices) {
                    List<ContiguousGroup> otherGroup = matrix.containedGroups;
                    assert otherGroup.stream().noneMatch(containedGroups::contains) : "the intersection between all prime matrices should be null";
                    containedGroups.addAll(otherGroup);

                    Map<ContiguousGroup, EconomicSet<ContiguousGroup>> otherEdgeMap = matrix.edgeMap;
                    for (Map.Entry<ContiguousGroup, EconomicSet<ContiguousGroup>> entry : otherEdgeMap.entrySet()) {
                        ContiguousGroup key = entry.getKey();
                        edgeMap.computeIfAbsent(key, _ -> EconomicSet.create()).addAll(entry.getValue());
                    }
                }

                /*
                 * Adding the edges between the initialGroup and ContiguousGroups within the other
                 * prime matrices.
                 */
                edgeMap.put(initialGroup, EconomicSet.create());
                for (ContiguousGroup edge : edges) {
                    edgeMap.get(initialGroup).add(edge);
                    edgeMap.computeIfAbsent(edge, _ -> EconomicSet.create()).add(initialGroup);
                }

                return true;
            }

            /**
             * Computing the combined matrix's spanning tree for all groups which are not part of
             * the largest matrix.
             *
             * @param edges Connections from the {@link #initialGroup} to relationships in other
             *            matrices.
             */
            List<ContiguousGroup> computeSpanningTree(List<ContiguousGroup> edges, PrimeMatrix largestMatrix) {
                List<ContiguousGroup> list = new ArrayList<>();
                /*
                 * adding initial group first since it is the only relation which has cross-matrix
                 * edges
                 */
                list.add(initialGroup);

                EconomicSet<PrimeMatrix> coveredMatrices = EconomicSet.create();
                if (largestMatrix != null) {
                    coveredMatrices.add(largestMatrix);
                }
                /* Appending spanning tree for each uncovered matrix. */
                for (ContiguousGroup edge : edges) {
                    PrimeMatrix matrix = edge.primeMatrix;
                    if (!coveredMatrices.contains(matrix)) {
                        coveredMatrices.add(matrix);
                        list.addAll(matrix.getSpanningTree(edge));
                    }
                }
                return list;
            }

            /**
             * Creating spanning for matrix starting from the provided node.
             * <p>
             * Note by virtue of the prime matrix graph property, all nodes are connected, i.e., are
             * reachable from any given node within the matrix.
             */
            List<ContiguousGroup> getSpanningTree(ContiguousGroup startingNode) {
                EconomicSet<ContiguousGroup> seenNodes = EconomicSet.create();
                List<ContiguousGroup> list = new ArrayList<>();
                getSpanningTreeHelper(startingNode, list, seenNodes);
                return list;
            }

            void getSpanningTreeHelper(ContiguousGroup node, List<ContiguousGroup> list, EconomicSet<ContiguousGroup> seenNodes) {
                list.add(node);
                seenNodes.add(node);
                EconomicSet<ContiguousGroup> edges = this.edgeMap.get(node);
                if (edges != null) {
                    for (ContiguousGroup edge : edges) {
                        if (!seenNodes.contains(edge)) {
                            getSpanningTreeHelper(edge, list, seenNodes);
                        }
                    }
                }
            }

            /**
             * When trying to find a valid c1POrdering, a "color" is assigned to each set based on
             * the new set of grouping constraints being added.
             */
            enum SetColor {
                EMPTY, // no nodes in the set are colored
                PARTIAL, // some nodes in the set are colored
                FULL; // all nodes in the set are colored

                /**
                 * Return the color of the provide set, based on what is "colored" by the colored
                 * set.
                 */
                private static SetColor getSetColor(BitSet set, BitSet coloredSet) {
                    if (!set.intersects(coloredSet)) {
                        return SetColor.EMPTY;
                    } else {
                        BitSet intersection = (BitSet) set.clone();
                        intersection.and(coloredSet);
                        if (intersection.equals(set)) {
                            return SetColor.FULL;
                        } else {
                            return SetColor.PARTIAL;
                        }
                    }
                }

                /**
                 * Removes all nodes from the provided set and returns them as a new set.
                 *
                 * @return Set of colored nodes from original set.
                 */
                private static BitSet splitOffColored(BitSet set, BitSet coloredSet) {
                    BitSet coloredNodes = (BitSet) set.clone();
                    coloredNodes.and(coloredSet);
                    set.andNot(coloredNodes);
                    /* Assuming that this is invoked on a partially colored set. */
                    assert !coloredNodes.isEmpty() && !set.isEmpty();

                    return coloredNodes;
                }
            }

            /**
             * Attempts to add a new grouping restraint to the {@link #c1POrdering}.
             * <p>
             * The code here follows the algorithm proposed in "A Simple Test for the Consecutive
             * Ones Property" by Wen-Lain Hsu.
             *
             * @return if the new grouping constraint was able to be added.
             */
            boolean addGroupAndCheckC1P(ContiguousGroup grouping) {
                BitSet newGroup = new BitSet();
                Arrays.stream(grouping.sortedGroupIds).forEach(i -> newGroup.set(i));

                /*
                 * Nodes that are part of this grouping, but aren't part of the current c1POrdering
                 */
                BitSet uncoveredNodes = (BitSet) newGroup.clone();
                uncoveredNodes.andNot(containedNodes);

                int numSets = c1POrdering.size();
                if (numSets == 0) {
                    assert uncoveredNodes.equals(newGroup);
                    /* add the initial ordering requirement */
                    c1POrdering.add(uncoveredNodes);

                } else if (numSets == 1) {
                    /*
                     * always possible to add this constraint by computing A - (A ^ B), (A ^ B), and
                     * B - (A ^ B)
                     */
                    // nodes which are only in the original group
                    c1POrdering.get(0).andNot(newGroup);
                    // nodes which are in both groups (i.e. the intersection)
                    newGroup.and(containedNodes);
                    c1POrdering.add(newGroup);
                    // nodes which are only in the new group
                    c1POrdering.add(uncoveredNodes);

                } else {
                    /*
                     * More than one set is already present, need to use coloring to try to find a
                     * valid ordering.
                     */
                    // COLUMN-PARTITION Algorithm Step 2

                    /*
                     * Within the current ordering, recording the color of each set and which are
                     * the leftmost and rightmost colored sets
                     */
                    SetColor[] setColors = new SetColor[c1POrdering.size()];
                    int leftIntersect = Integer.MIN_VALUE;
                    int rightIntersect = Integer.MIN_VALUE;
                    for (int i = 0; i < c1POrdering.size(); i++) {
                        SetColor color = SetColor.getSetColor(c1POrdering.get(i), newGroup);
                        setColors[i] = color;
                        if (color != SetColor.EMPTY) {
                            if (leftIntersect == Integer.MIN_VALUE) {
                                leftIntersect = i;
                            }
                            rightIntersect = i;
                        }
                    }
                    /*
                     * Properties of the prime matrix and spanning tree means the new grouping must
                     * have an overlap with the current c1POrdering.
                     */
                    assert leftIntersect != Integer.MIN_VALUE && rightIntersect != Integer.MIN_VALUE;

                    // checking if all sets in between the intersections are full
                    for (int i = leftIntersect + 1; i < rightIntersect; i++) {
                        if (setColors[i] != SetColor.FULL) {
                            // C1P cannot be satisfied
                            return false;
                        }
                    }

                    SetColor rightColor = setColors[rightIntersect];
                    SetColor leftColor = setColors[leftIntersect];
                    if (uncoveredNodes.isEmpty()) {
                        /* COLUMN-PARTITION Algorithm STEP 2.1. */
                        splitColoredNodes(rightColor, newGroup, rightIntersect, rightIntersect);
                        if (leftIntersect != rightIntersect) {
                            splitColoredNodes(leftColor, newGroup, leftIntersect, leftIntersect + 1);
                        }

                    } else {
                        /*
                         * COLUMN-PARTITION Algorithm STEP 2.2 checking that either the left or
                         * right intersect are a subset of the new grouping.
                         */
                        if (leftIntersect == 0 && leftColor == SetColor.FULL) {
                            /*
                             * splitting the right intersect to make sure nodes part of this
                             * collection are on the left size
                             */
                            splitColoredNodes(rightColor, newGroup, rightIntersect, rightIntersect);
                            /* This is being added to the front of the list. */
                            c1POrdering.add(0, uncoveredNodes);
                        } else if (rightIntersect == (numSets - 1) && rightColor == SetColor.FULL) {
                            splitColoredNodes(leftColor, newGroup, leftIntersect, leftIntersect + 1);
                            /* This is being added to the end of the list. */
                            c1POrdering.add(uncoveredNodes);
                        } else {
                            /* Could not find a valid ordering. */
                            return false;
                        }
                    }
                }

                /* Recording that these nodes have been covered now. */
                containedNodes.or(uncoveredNodes);
                return true;
            }

            /**
             * If only partially colored, putting the colored nodes into a new set and inserting
             * them into a new place within the c1POrdering.
             */
            void splitColoredNodes(SetColor color, BitSet coloredSet, int srcIndex, int dstIndex) {
                assert color != SetColor.EMPTY;
                if (color != SetColor.FULL) {
                    BitSet newSet = SetColor.splitOffColored(c1POrdering.get(srcIndex), coloredSet);
                    c1POrdering.add(dstIndex, newSet);
                }
            }
        }

        InterfaceIDBuilder(int startingSlotNum, List<HostedType> heightOrderedTypes, Map<HostedType, List<HostedType>> subtypeMap) {
            this.startingSlotNum = startingSlotNum;
            this.heightOrderedTypes = heightOrderedTypes;
            this.subtypeMap = subtypeMap;
        }

        void computeSlots() {
            Graph interfaceGraph = Graph.buildInterfaceGraph(heightOrderedTypes, subtypeMap);
            interfaceGraph.mergeDuplicates();
            interfaceGraph.generateDescendantIndex();
            calculateInterfaceIDs(interfaceGraph);
        }

        void calculateInterfaceIDs(Graph graph) {
            assert graph.interfaceNodes != null;

            // initializing first slot
            ArrayList<InterfaceSlot> slots = new ArrayList<>();
            slots.add(new InterfaceSlot(slots.size()));

            /*
             * Assigning interfaces to interface slots.
             *
             * The assignment order is such that the interfaces with the most descendants will be
             * assigned first. As they will have the most conflicts, it is better to assign them
             * while the slots are more free.
             */
            Comparator<Node> comparator = Comparator.comparingInt((Node n) -> -1 * n.sortedDescendants.length).thenComparing((n) -> n.sortedAncestors.length).thenComparing((n1, n2) -> {
                int result = Integer.compare(n1.id, n2.id);
                VMError.guarantee(result != 0, "Cannot differentiate between two nodes: %s %s", n1, n2);
                return result;
            });
            List<Node> iterationOrder = Arrays.stream(graph.interfaceNodes).sorted(comparator).toList();
            DeadlockWatchdog watchdog = DeadlockWatchdog.singleton();
            for (Node node : iterationOrder) {
                watchdog.recordActivity();

                // first trying to add grouping to existing slot
                boolean foundAssignment = false;
                for (InterfaceSlot slot : slots) {
                    InterfaceSlot.AddGroupingResult result = slot.tryAddGrouping(node);
                    if (result == InterfaceSlot.AddGroupingResult.SUCCESS) {
                        foundAssignment = true;
                        node.type.setTypeCheckSlot(getShortValue(slot.id + startingSlotNum));
                        break;
                    }
                    /*
                     * Note we can check for InterfaceSlot.AddGroupingResult.CAPACITY_OVERFLOW
                     * events here and then move the full slots back to the end of the slot list.
                     * However, this should be an extremely rare event.
                     */
                }
                if (!foundAssignment) {
                    /* A new slot is needed to satisfy this grouping. */
                    InterfaceSlot newSlot = new InterfaceSlot(slots.size());
                    InterfaceSlot.AddGroupingResult result = newSlot.tryAddGrouping(node);
                    VMError.guarantee(result == InterfaceSlot.AddGroupingResult.SUCCESS, "could not find a slot");
                    node.type.setTypeCheckSlot(getShortValue(newSlot.id + startingSlotNum));
                    slots.add(newSlot);
                }
            }

            // initializing all interface slots
            int numSlots = slots.size();
            assert numInterfaceSlots == -1;
            numInterfaceSlots = numSlots;
            for (Node node : graph.nodes) {
                assert !interfaceSlotIDMap.containsKey(node.type);
                interfaceSlotIDMap.put(node.type, new int[numSlots]);
            }

            // assigning slot IDs
            for (InterfaceSlot slot : slots) {
                watchdog.recordActivity();
                List<BitSet> c1POrder = slot.getC1POrder();
                int slotId = slot.id;
                int id = 1;

                for (BitSet group : c1POrder) {
                    for (int nodeID = group.nextSetBit(0); nodeID >= 0; nodeID = group.nextSetBit(nodeID + 1)) {
                        HostedType type = graph.nodes[nodeID].type;
                        interfaceSlotIDMap.get(type)[slotId] = id;
                        if (nodeID == Integer.MAX_VALUE) {
                            break; // or (nodeID + 1) would overflow
                        }
                    }
                    id++;
                }
            }

            // now computing ranges for each interface
            for (Node interfaceNode : graph.interfaceNodes) {
                watchdog.recordActivity();
                int minId = Integer.MAX_VALUE;
                int maxId = Integer.MIN_VALUE;
                HostedType type = interfaceNode.type;
                int slotId = Short.toUnsignedInt(type.getTypeCheckSlot()) - startingSlotNum;
                for (Node descendant : interfaceNode.sortedDescendants) {
                    int id = interfaceSlotIDMap.get(descendant.type)[slotId];
                    assert id != 0;
                    minId = Integer.min(minId, id);
                    maxId = Integer.max(maxId, id);
                }
                type.setTypeCheckRange(getShortValue(minId), getShortValue(maxId - minId + 1));
            }

            // relaying information to duplicates
            for (Node node : graph.nodes) {
                if (node.duplicates != null) {
                    for (HostedType duplicate : node.duplicates) {
                        assert !interfaceSlotIDMap.containsKey(duplicate);
                        interfaceSlotIDMap.put(duplicate, interfaceSlotIDMap.get(node.type));
                    }
                }
            }
        }
    }

    private static final class ClosedTypeWorldTypeCheckValidator {

        static boolean compareTypeIDResults(List<HostedType> types) {
            if (!SubstrateOptions.DisableTypeIdResultVerification.getValue()) {
                Set<String> mismatchedTypes = ConcurrentHashMap.newKeySet();
                types.parallelStream().forEach(superType -> {
                    for (HostedType checkedType : types) {
                        boolean hostedCheck = superType.isAssignableFrom(checkedType);
                        boolean runtimeCheck = runtimeIsAssignableFrom(superType, checkedType);
                        boolean checksMatch = hostedCheck == runtimeCheck;
                        if (!checksMatch) {
                            StringBuilder message = new StringBuilder();
                            message.append(String.format("%n********Type checks do not match:********%n"));
                            message.append(String.format("super type: %s%n", superType.toString()));
                            message.append(String.format("checked type: %s%n", checkedType.toString()));
                            message.append(String.format("hosted check: %b%n", hostedCheck));
                            message.append(String.format("runtime check: %b%n", runtimeCheck));
                            mismatchedTypes.add(message.toString());
                        }
                    }
                });
                if (!mismatchedTypes.isEmpty()) {
                    mismatchedTypes.forEach(System.out::println);
                    throw new AssertionError("Verification of type assignment failed");
                }
            }
            return true;
        }

        static boolean runtimeIsAssignableFrom(HostedType superType, HostedType checkedType) {
            int typeCheckStart = Short.toUnsignedInt(superType.getTypeCheckStart());
            int typeCheckRange = Short.toUnsignedInt(superType.getTypeCheckRange());
            int typeCheckSlot = Short.toUnsignedInt(superType.getTypeCheckSlot());
            int checkedTypeID = Short.toUnsignedInt(checkedType.getClosedTypeWorldTypeCheckSlots()[typeCheckSlot]);
            return UnsignedMath.belowThan(checkedTypeID - typeCheckStart, typeCheckRange);
        }
    }

    private static final class OpenTypeWorldTypeInfo {

        /**
         * Ordinary-interface memberships, whose IDs follow the {@link #classDisplay} in hosted
         * type-check metadata. Interface-array assignability is derived from array ranks and
         * elemental types.
         */
        Set<HostedType> implementedInterfaces = new HashSet<>(); // noEconomicSet(streaming)

        /**
         * This is the <a href="https://dl.acm.org/doi/10.1145/115372.115297">Cohen display</a> used
         * to keep track of the instance class type hierarchy.
         */
        int[] classDisplay;

        /*
         * When there is no parent, then there is only a single element in the display.
         */
        private void computeClassDisplay(int typeID) {
            assert classDisplay == null;
            classDisplay = new int[]{typeID};
        }

        private void computeClassDisplay(int[] parent, int typeID) {
            assert classDisplay == null;
            assert Arrays.stream(parent).noneMatch(id -> id == typeID) : Assertions.errorMessage("Redundant entry in class display", Arrays.toString(parent), typeID);
            classDisplay = new int[parent.length + 1];
            System.arraycopy(parent, 0, classDisplay, 0, parent.length);
            classDisplay[parent.length] = typeID;
        }

        private void copyClassDisplay(int[] display) {
            assert classDisplay == null;
            classDisplay = display;
        }
    }

    public void calculateOpenTypeWorldTypeMetadata() {
        Map<HostedType, OpenTypeWorldTypeInfo> typeInfoMap = new HashMap<>();

        BiFunction<HostedType, Boolean, OpenTypeWorldTypeInfo> getTypeInfo = (type, allowMissing) -> {
            if (allowMissing) {
                typeInfoMap.computeIfAbsent(type, _ -> new OpenTypeWorldTypeInfo());
            }

            OpenTypeWorldTypeInfo typeInfo = typeInfoMap.get(type);
            assert typeInfo != null;
            return typeInfo;
        };

        /*
         * Mark all root types as singleton displays.
         */
        for (HostedType type : allIncludedRoots) {
            getTypeInfo.apply(type, true).computeClassDisplay(type.typeID);
        }

        for (HostedType type : heightOrderedTypes) {
            OpenTypeWorldTypeInfo info = getTypeInfo.apply(type, false);
            if (info.classDisplay == null) {
                assert isInterfaceOrInterfaceArray(type);
                /*
                 * Interfaces are all indirectly a subtype of the object type (of the corresponding
                 * dimension).
                 *
                 * Because not all array types are available, we must inherit from the object
                 * (array) type of the closest dimension.
                 */
                int dimension = type.getArrayDimension();
                HostedType displayType = objectType.getArrayClass(dimension);
                while (displayType == null) {
                    dimension--;
                    displayType = objectType.getArrayClass(dimension);
                }
                info.copyClassDisplay(getTypeInfo.apply(displayType, false).classDisplay);
            }

            if (type.isInterface()) {
                info.implementedInterfaces.add(type);
            }

            subtypeMap.get(type).forEach(subtype -> {
                getTypeInfo.apply(subtype, true).implementedInterfaces.addAll(info.implementedInterfaces);
                if (!isInterfaceOrInterfaceArray(type)) {
                    // assign class display information to subtypes
                    getTypeInfo.apply(subtype, true).computeClassDisplay(info.classDisplay, subtype.getTypeID());
                }
            });
        }

        generateOpenTypeWorldTypeMetadata(typeInfoMap);
        assert OpenTypeWorldTypeCheckValidator.compareTypeIDResults(heightOrderedTypes);
    }

    /**
     * Stores type check information in the HostedTypes.
     */
    private static void generateOpenTypeWorldTypeMetadata(Map<HostedType, OpenTypeWorldTypeInfo> typeInfoMap) {
        for (var entry : typeInfoMap.entrySet()) {
            HostedType type = entry.getKey();
            OpenTypeWorldTypeInfo info = entry.getValue();
            int idDepth;
            if (isInterfaceOrInterfaceArray(type)) {
                idDepth = type.isArray() ? DynamicHub.INTERFACE_ARRAY_TYPE_ID_DEPTH : DynamicHub.INTERFACE_TYPE_ID_DEPTH;
            } else {
                idDepth = info.classDisplay.length - 1;
            }
            if (idDepth >= 0) {
                assert info.classDisplay[idDepth] == type.typeID : String.format("Mismatch between class display and type. idDepth: %s typeID: %s info: %s ", idDepth, type.typeID, info);
            }

            int numInterfaceTypes = info.implementedInterfaces.size();
            List<HostedType> orderedInterfaces = info.implementedInterfaces.stream()
                            .sorted(Comparator.comparingInt(HostedType::getInterfaceID)).toList();
            int[] interfaceIDs = orderedInterfaces.stream().mapToInt(t -> {
                VMError.guarantee(t.isInterface(), "Expected an interface membership: %s", t);
                return t.getInterfaceID();
            }).toArray();
            int numClassTypes = info.classDisplay.length;
            int[] typeIDSlots = new int[numClassTypes + numInterfaceTypes];
            System.arraycopy(info.classDisplay, 0, typeIDSlots, 0, numClassTypes);
            System.arraycopy(interfaceIDs, 0, typeIDSlots, numClassTypes, numInterfaceTypes);
            type.setOpenTypeWorldTypeCheckSlots(typeIDSlots);
            type.setTypeIDDepth(idDepth);
            type.setNumInterfaceTypes(numInterfaceTypes);
            type.setNumClassTypes(numClassTypes);
            type.typeCheckInterfaceOrder = orderedInterfaces.toArray(HostedType.EMPTY_ARRAY);
        }
    }

    private static final class OpenTypeWorldTypeCheckValidator {

        static String printTypeInfo(HostedType type) {
            return String.format("%s%ntypeID: %s, typeDepth: %s, numClasses: %s, numInterfaces: %s%nslots: %s", type, type.getTypeID(), type.getTypeIDDepth(), type.getNumClassTypes(),
                            type.getNumInterfaceTypes(), Arrays.toString(type.getOpenTypeWorldTypeCheckSlots()));
        }

        static boolean compareTypeIDResults(List<HostedType> types) {
            if (!SubstrateOptions.DisableTypeIdResultVerification.getValue()) {
                List<HostedType> nonBaseLayerTypes = types.stream().filter(t -> !(t.getWrapped().getWrapped() instanceof BaseLayerType)).toList();
                for (HostedType type : types) {
                    assert verifyArrayShape(type);
                }
                Set<String> mismatchedTypes = ConcurrentHashMap.newKeySet();
                nonBaseLayerTypes.parallelStream().forEach(superType -> {
                    for (HostedType checkedType : nonBaseLayerTypes) {
                        boolean hostedCheck = superType.isAssignableFrom(checkedType);
                        boolean runtimeCheck = runtimeIsAssignableFrom(superType, checkedType);
                        boolean checksMatch = hostedCheck == runtimeCheck;
                        if (!checksMatch) {
                            StringBuilder message = new StringBuilder();
                            message.append(String.format("%n********Type checks do not match:********%n"));
                            message.append(String.format("super type: %s%n", printTypeInfo(superType)));
                            message.append(String.format("checked type: %s%n", printTypeInfo(checkedType)));
                            message.append(String.format("hosted check: %s%n", hostedCheck));
                            message.append(String.format("runtime check: %s%n", runtimeCheck));
                            mismatchedTypes.add(message.toString());
                        }
                    }
                });
                if (!mismatchedTypes.isEmpty()) {
                    mismatchedTypes.forEach(System.out::println);
                    throw new AssertionError("Verification of type assignment failed");
                }
            }
            return true;
        }

        /** Validates array metadata independently of the pairwise assignability checks below. */
        private static boolean verifyArrayShape(HostedType type) {
            HostedType elementalType = type;
            int dimensions = 0;
            while (elementalType.isArray()) {
                elementalType = elementalType.getComponentType();
                dimensions++;
            }
            DynamicHub hub = type.getHub();
            assert hub.getArrayDimensions() == dimensions : type;
            assert hub.getArrayElementalHub() == (dimensions == 0 ? null : elementalType.getHub()) : type;
            return true;
        }

        static boolean runtimeIsAssignableFrom(HostedType superType, HostedType checkedType) {
            if (superType.getTypeIDDepth() == DynamicHub.INTERFACE_ARRAY_TYPE_ID_DEPTH) {
                // Mirror structural checks before consulting class or interface metadata.
                HostedType target = superType;
                HostedType source = checkedType;
                do {
                    if (!source.isArray() || source.getComponentType().isPrimitive()) {
                        return false;
                    }
                    target = target.getComponentType();
                    source = source.getComponentType();
                } while (target.isArray());
                return runtimeIsAssignableFrom(target, source);
            }
            int typeID = superType.getTypeID();
            int typeIDDepth = superType.getTypeIDDepth();
            int[] typeIDSlots = checkedType.getOpenTypeWorldTypeCheckSlots();
            int numClassTypes = checkedType.getNumClassTypes();
            if (typeIDDepth >= 0) {
                // this is a class check
                if (typeIDDepth < numClassTypes) {
                    int classID = typeIDSlots[typeIDDepth];
                    return classID == typeID;
                }
            } else {
                assert superType.isInterface() : superType;
                int targetInterfaceID = superType.getInterfaceID();
                int numInterfaceTypes = checkedType.getNumInterfaceTypes();
                for (int i = 0; i < numInterfaceTypes; i++) {
                    int interfaceID = typeIDSlots[numClassTypes + i];
                    if (interfaceID == targetInterfaceID) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    /**
     * Computes a ranking of interfaces based on their number of implementors. Lower numbers imply
     * more implementors. This is used in the context of interface hashing where smaller
     * interfaceIDs for more frequently implemented interfaces allow for a more space-efficient
     * encoding in hash tables. See {@link com.oracle.svm.hosted.meta.TypeCheckBuilder
     * TypeCheckBuilder} for more details on interface hashing.
     */
    private UnmodifiableEconomicMap<JavaType, Integer> rankInterfacesByImplementors() {
        /*
         * Currently this analysis is only computed for the base layer interfaces to avoid
         * collisions.
         */
        if (!SubstrateOptions.useInterfaceHashing() || !ImageLayerBuildingSupport.firstImageBuild()) {
            return EconomicMap.create();
        }
        EconomicMap<JavaType, Integer> ranking = EconomicMap.create();
        EconomicMap<JavaType, Integer> interfaceTypeIdToImplementors = EconomicMap.create();
        ArrayDeque<HostedType> worklist = new ArrayDeque<>();

        for (HostedType hType : allTypes) {
            if (hType != null && hType.isConcrete() && !hType.isInterface()) {
                worklist.push(hType);
                while (!worklist.isEmpty()) {
                    HostedType cur = worklist.pop();
                    if (!cur.wrapped.isTrackedAcrossLayers()) {
                        continue;
                    }
                    if (cur.isInterface()) {
                        int curVal = interfaceTypeIdToImplementors.get(cur, 0);
                        interfaceTypeIdToImplementors.put(cur, curVal + 1);
                    } else {
                        HostedType superClass = cur.getSuperclass();
                        if (superClass != null && !superClass.equals(objectType)) {
                            worklist.push(superClass);
                        }
                    }
                    for (HostedType i : cur.getInterfaces()) {
                        worklist.push(i);
                    }
                }
            }
        }

        List<Pair<JavaType, Integer>> implCnts = new ArrayList<>();
        MapCursor<JavaType, Integer> cursor = interfaceTypeIdToImplementors.getEntries();
        while (cursor.advance()) {
            Integer val = cursor.getValue();
            if (val != null && val > 0) {
                implCnts.add(Pair.create(cursor.getKey(), cursor.getValue()));
            }
        }
        implCnts.sort((p1, p2) -> p2.getRight() - p1.getRight());
        // interfaceIDs must not be 0 to be distinct from empty hash table entries
        int i = 1;
        for (var p : implCnts) {
            ranking.put(p.getLeft(), i++);
        }

        return ranking;
    }
}
