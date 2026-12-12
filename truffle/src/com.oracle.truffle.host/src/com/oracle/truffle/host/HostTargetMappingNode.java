/*
 * Copyright (c) 2019, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.host;

import java.util.function.Function;
import java.util.function.Predicate;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.host.HostTargetMappingNodeGen.SingleMappingNodeGen;

@GenerateUncached
@GenerateInline
@GenerateCached
abstract class HostTargetMappingNode extends Node {

    public static final Object NO_RESULT = new Object();

    abstract Object execute(Node node, Object value, Class<?> targetType, HostContext hostContext, InteropLibrary interop, boolean checkOnly, int startPriority, int endPriority);

    @SuppressWarnings("unused")
    @Specialization(guards = "targetType != null", excludeForUncached = true)
    @ExplodeLoop
    protected Object doCached(Object operand, Class<?> targetType, HostContext context, InteropLibrary interop, boolean checkOnly, int startPriority, int endPriority,
                    @Cached(value = "getMappings(context, targetType)", dimensions = 1, neverDefault = true) HostTargetMapping[] mappings,
                    @Cached(value = "createMappingNodes(mappings)", neverDefault = true) SingleMappingNode[] mappingNodes) {
        assert startPriority <= endPriority;
        Object result = NO_RESULT;
        if (mappingNodes != null) {
            /*
             * The operand converted to the source type of a mapping is the same for all mappings
             * of that source type, so it is converted only once for consecutive ones.
             */
            Class<?> sourceType = null;
            Object sourceValue = NO_RESULT;
            for (int i = 0; i < mappingNodes.length; i++) {
                HostTargetMapping mapping = mappings[i];
                if (mapping.hostPriority < startPriority) {
                    continue; // skip
                } else if (mapping.hostPriority > endPriority) {
                    break; // break because mappings are ordered by hostPriority
                }
                if (mapping.sourceType != sourceType) {
                    sourceType = mapping.sourceType;
                    sourceValue = mappingNodes[i].execute(operand, mapping, context, interop, checkOnly);
                }
                if (sourceValue != NO_RESULT) {
                    result = applyMapping(context, mapping, sourceValue, checkOnly);
                    if (result != NO_RESULT) {
                        break;
                    }
                }
            }
        }
        if (result == null && targetType.isPrimitive()) {
            throw HostInteropErrors.nullCoercion(context, HostObject.NULL, targetType);
        }
        return result;
    }

    @Specialization(replaces = "doCached")
    @SuppressWarnings("unused")
    @TruffleBoundary
    protected Object doUncached(Object operand, Class<?> targetType, HostContext hostContext, InteropLibrary interop, boolean checkOnly, int startPriority, int endPriority) {
        assert startPriority <= endPriority;
        Object result = NO_RESULT;
        HostTargetMapping[] mappings = getMappings(hostContext, targetType);
        if (mappings != null) {
            SingleMappingNode uncachedNode = SingleMappingNodeGen.getUncached();
            Class<?> sourceType = null;
            Object sourceValue = NO_RESULT;
            for (int i = 0; i < mappings.length; i++) {
                HostTargetMapping mapping = mappings[i];
                if (mapping.hostPriority < startPriority) {
                    continue; // skip
                } else if (mapping.hostPriority > endPriority) {
                    break; // break because mappings are ordered by hostPriority
                }
                if (mapping.sourceType != sourceType) {
                    sourceType = mapping.sourceType;
                    sourceValue = uncachedNode.execute(operand, mapping, hostContext, interop, checkOnly);
                }
                if (sourceValue != NO_RESULT) {
                    result = applyMapping(hostContext, mapping, sourceValue, checkOnly);
                    if (result != NO_RESULT) {
                        break;
                    }
                }
            }
        }
        if (result == null && targetType.isPrimitive()) {
            throw HostInteropErrors.nullCoercion(hostContext, HostObject.NULL, targetType);
        }
        return result;
    }

    @TruffleBoundary
    static HostTargetMapping[] getMappings(HostContext hostContext, Class<?> targetType) {
        if (hostContext == null) {
            return HostClassCache.EMPTY_MAPPINGS;
        }
        return hostContext.getHostClassCache().getMappings(targetType);
    }

    @TruffleBoundary
    static SingleMappingNode[] createMappingNodes(HostTargetMapping[] mappings) {
        if (mappings == null) {
            return null;
        }
        SingleMappingNode[] nodes = new SingleMappingNode[mappings.length];
        for (int i = 0; i < nodes.length; i++) {
            nodes[i] = SingleMappingNodeGen.create();
        }
        return nodes;
    }

    /**
     * Applies a mapping to an operand that was converted to the source type of the mapping.
     *
     * @return {@link #NO_RESULT} if the mapping does not accept the value, else the converted
     *         value, or {@link Boolean#TRUE} if {@code checkOnly}
     */
    static Object applyMapping(HostContext context, HostTargetMapping mapping, Object sourceValue, boolean checkOnly) {
        if (mapping.accepts != null && !checkPredicate(context, sourceValue, mapping.accepts)) {
            return NO_RESULT;
        }
        if (checkOnly) {
            return Boolean.TRUE;
        } else {
            return convert(context, mapping.converter, sourceValue);
        }
    }

    @TruffleBoundary
    private static Object convert(HostContext context, Function<Object, Object> converter, Object value) {
        try {
            return converter.apply(value);
        } catch (ClassCastException t) {
            // we allow class cast exceptions
            throw HostEngineException.classCast(context.access, t.getMessage());
        } catch (Throwable t) {
            throw context.hostToGuestException(t);
        }
    }

    @TruffleBoundary
    private static boolean checkPredicate(HostContext context, Object convertedValue, Predicate<Object> predicate) {
        try {
            return predicate.test(convertedValue);
        } catch (Throwable t) {
            throw context.hostToGuestException(t);
        }
    }

    static HostTargetMappingNode create() {
        return HostTargetMappingNodeGen.create();
    }

    static HostTargetMappingNode getUncached() {
        return HostTargetMappingNodeGen.getUncached();
    }

    /**
     * Converts an operand to the source type of a mapping.
     */
    @GenerateUncached
    @SuppressWarnings("unchecked")
    @GenerateInline(false) // cannot be inlined
    abstract static class SingleMappingNode extends Node {

        /**
         * A value that is not {@link #NO_RESULT}, for an operand that can be converted and whose
         * converted value is not needed.
         */
        private static final Object CONVERTIBLE = new Object();

        /**
         * @return {@link #NO_RESULT} if the operand cannot be converted to the source type of the
         *         mapping, else the converted value
         */
        abstract Object execute(Object receiver, HostTargetMapping targetMapping, HostContext context, InteropLibrary interop, boolean checkOnly);

        @Specialization
        protected static Object doDefault(Object receiver, @SuppressWarnings("unused") HostTargetMapping cachedMapping,
                        HostContext context, InteropLibrary interop, boolean checkOnly,
                        @Bind Node node,
                        @Cached InlinedConditionProfile acceptsProfile,
                        @Cached(value = "allowsImplementation(context, cachedMapping.sourceType)", allowUncached = true) Boolean allowsImplementation,
                        @Cached(inline = true) HostToTypeNode toHostRecursive) {
            CompilerAsserts.partialEvaluationConstant(checkOnly);
            if (acceptsProfile.profile(node, HostToTypeNode.canConvert(node, receiver, cachedMapping.sourceType, cachedMapping.sourceType,
                            allowsImplementation, context, HostToTypeNode.LOWEST, interop, null))) {
                if (!checkOnly || cachedMapping.accepts != null) {
                    return toHostRecursive.execute(node, context, receiver, cachedMapping.sourceType, cachedMapping.sourceType, false);
                } else {
                    // a mapping without a predicate accepts every value of its source type
                    return CONVERTIBLE;
                }
            } else {
                return NO_RESULT;
            }
        }

        static boolean allowsImplementation(HostContext context, Class<?> type) {
            return HostToTypeNode.allowsImplementation(context, type);
        }
    }

}
