/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.jdk.resources;

import static org.junit.Assert.assertEquals;

import java.util.List;
import java.util.Set;

import org.junit.Test;

import com.oracle.svm.core.jdk.resources.CompressedGlobTrie.CompressedGlobTrie;
import com.oracle.svm.core.jdk.resources.CompressedGlobTrie.CompressedGlobTrie.CompressedGlobTrieBuilder;
import com.oracle.svm.core.jdk.resources.CompressedGlobTrie.CompressedGlobTrie.GlobWithInfo;
import com.oracle.svm.core.jdk.resources.CompressedGlobTrie.GlobTrieNode;

/**
 * Tests that glob patterns which share a node in the {@link CompressedGlobTrie} are matched
 * independently of each other.
 */
public class CompressedGlobTrieTest {

    /**
     * The leading star of {@code *.json} is stored in the same node as the first level of
     * {@code *&#47;*&#47;libfoo-*so}.
     */
    @Test
    public void testStarIsWholeLevelAndLevelPrefix() {
        GlobTrieNode<String> trie = build("*.json", "dir/*.json", "*/*/libfoo-*so");
        assertMatchedBy(trie, "root.json", "*.json");
        assertMatchedBy(trie, "dir/nested.json", "dir/*.json");
        assertMatchedBy(trie, "linux/amd64/libfoo-1.so", "*/*/libfoo-*so");
        assertMatchedBy(trie, "root.xml");
    }

    @Test
    public void testLiteralPrefixIsSharedAcrossLevels() {
        GlobTrieNode<String> trie = build("foo*.json", "foo*/x.txt");
        assertMatchedBy(trie, "foo1.json", "foo*.json");
        assertMatchedBy(trie, "foo1/x.txt", "foo*/x.txt");
        assertMatchedBy(trie, "foo1");
    }

    /**
     * Patterns with {@code **} are added to the trie first, so here the shared node is created by
     * the pattern that continues on the same level.
     */
    @Test
    public void testLevelPrefixIsAddedBeforeWholeLevel() {
        GlobTrieNode<String> trie = build("*.d/**", "*/x.txt");
        assertMatchedBy(trie, "a/x.txt", "*/x.txt");
        assertMatchedBy(trie, "conf.d/a/b.txt", "*.d/**");
        assertMatchedBy(trie, "conf.d/x.txt", "*.d/**", "*/x.txt");
    }

    /**
     * {@code a*} continues the first level of {@code *a*} and must not match the second level of a
     * path whose first level is matched by {@code *}.
     */
    @Test
    public void testSameLevelContinuationDoesNotMatchNextLevel() {
        GlobTrieNode<String> trie = build("*", "*a*");
        assertMatchedBy(trie, "b/a");
        assertMatchedBy(trie, "b", "*");
        assertMatchedBy(trie, "bab", "*", "*a*");
    }

    private static GlobTrieNode<String> build(String... globs) {
        return CompressedGlobTrieBuilder.build(List.of(globs).stream().map(glob -> new GlobWithInfo<>(glob, glob)).toList());
    }

    private static void assertMatchedBy(GlobTrieNode<String> trie, String path, String... expectedGlobs) {
        List<String> matchedGlobs = CompressedGlobTrie.getHostedOnlyContentIfMatched(trie, path);
        assertEquals(path, Set.of(expectedGlobs), matchedGlobs == null ? Set.of() : Set.copyOf(matchedGlobs));
        assertEquals(path, expectedGlobs.length > 0, CompressedGlobTrie.match(trie, path));
    }
}
