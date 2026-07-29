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
package org.graalvm.wasm.predefined;

import java.util.List;
import java.util.Objects;

import org.graalvm.collections.EconomicSet;
import org.graalvm.collections.UnmodifiableEconomicSet;
import org.graalvm.options.OptionType;
import org.graalvm.wasm.ImportDescriptor;
import org.graalvm.wasm.predefined.jsstring.JSStringBuiltinSet;

/** Registry of compile-time builtin sets recognized by this GraalWasm version. */
public final class WasmBuiltinRegistry {
    private static final List<WasmBuiltinSet> KNOWN_SETS = List.of(JSStringBuiltinSet.INSTANCE);

    public static final OptionType<UnmodifiableEconomicSet<WasmBuiltinSet>> OPTION_TYPE = new OptionType<>("BuiltinSets", WasmBuiltinRegistry::parseBuiltinSets);

    static {
        assert KNOWN_SETS.stream().map(WasmBuiltinSet::name).map(Objects::requireNonNull).distinct().count() == KNOWN_SETS.size();
    }

    private WasmBuiltinRegistry() {
    }

    /**
     * Parses the internal source option. Unknown names are intentionally ignored so that an older
     * GraalWasm can consume options produced for a newer version.
     */
    public static UnmodifiableEconomicSet<WasmBuiltinSet> parseBuiltinSets(String value) {
        if (value.isEmpty()) {
            return EconomicSet.emptySet();
        }
        EconomicSet<String> requestedNames = EconomicSet.create(List.of(value.split(",", -1)));
        EconomicSet<WasmBuiltinSet> result = EconomicSet.create();
        for (WasmBuiltinSet set : KNOWN_SETS) {
            if (requestedNames.contains(set.name())) {
                result.add(set);
            }
        }
        if (result.isEmpty()) {
            return EconomicSet.emptySet();
        }
        return result;
    }

    /** Returns the canonical option encoding for the recognized sets in {@code sets}. */
    public static String encodeBuiltinSets(UnmodifiableEconomicSet<WasmBuiltinSet> sets) {
        StringBuilder result = new StringBuilder();
        for (WasmBuiltinSet set : KNOWN_SETS) {
            if (sets.contains(set)) {
                if (!result.isEmpty()) {
                    result.append(',');
                }
                result.append(set.name());
            }
        }
        return result.toString();
    }

    public static WasmBuiltin resolveBuiltin(UnmodifiableEconomicSet<WasmBuiltinSet> enabledSets, ImportDescriptor descriptor) {
        return resolveBuiltin(enabledSets, descriptor.moduleName(), descriptor.memberName());
    }

    public static WasmBuiltin resolveBuiltin(UnmodifiableEconomicSet<WasmBuiltinSet> enabledSets, String moduleName, String memberName) {
        WasmBuiltin resolved = null;
        for (WasmBuiltinSet set : enabledSets) {
            if (!set.importModuleName().equals(moduleName)) {
                continue;
            }
            WasmBuiltin candidate = set.lookup(memberName);
            if (candidate == null) {
                continue;
            }
            if (!(candidate instanceof Enum<?>) || candidate.set() != set || !candidate.importName().equals(memberName)) {
                throw new IllegalStateException("Builtin set returned an inconsistent builtin for import " + moduleName + ":" + memberName);
            }
            if (resolved != null && resolved != candidate) {
                throw new IllegalStateException("Multiple enabled builtin sets resolve import " + moduleName + ":" + memberName);
            }
            resolved = candidate;
        }
        return resolved;
    }
}
