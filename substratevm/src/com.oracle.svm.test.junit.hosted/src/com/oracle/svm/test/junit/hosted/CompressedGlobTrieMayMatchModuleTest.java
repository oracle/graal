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
package com.oracle.svm.test.junit.hosted;

import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.jdk.resources.CompressedGlobTrie.CompressedGlobTrie;
import com.oracle.svm.core.jdk.resources.CompressedGlobTrie.GlobTrieNode;
import com.oracle.svm.util.GlobUtils;

/**
 * Tests {@link CompressedGlobTrie#mayMatchModule}, the pre-check that lets missing-resource lookups
 * skip {@link CompressedGlobTrie#match} for modules no glob is registered for. The pre-check may
 * say "maybe" too often, but it must never say "no" when the full match would succeed.
 */
public class CompressedGlobTrieMayMatchModuleTest {

    /** Globs with their module, as they come from reachability metadata (null: no module). */
    private static final String[][] GLOBS = {
                    {null, "META-INF/services/*"},
                    {null, "LogFormat.json"},
                    {null, "com/example/**/*.properties"},
                    {null, "**/logging.xml"},
                    {null, "a*/b"},
                    {"java.base", "java/lang/uniName.dat"},
                    {"java.base", "sun/net/www/content-types.properties"},
                    {"jdk.internal.vm.ci", "**"},
                    {"my.app", "conf/*.yaml"},
    };

    private static final String[] MODULES = {null, "", "java.base", "java.xml", "java", "jdk.internal.vm.ci", "jdk.internal.vm", "jdk.internal", "my.app",
                    "my.app.extra", "my", "other.mod"};

    private static final String[] RESOURCES = {"META-INF/services/foo.Bar", "META-INF/services/x/y", "LogFormat.json", "com/example/a/b/c.properties",
                    "com/example/c.properties", "deep/nested/logging.xml", "logging.xml", "ab/b", "a/b", "java/lang/uniName.dat",
                    "sun/net/www/content-types.properties", "jdk/vm/ci/Anything.class", "conf/app.yaml", "conf/app.json", "app/conf/app.yaml", "vm/ci/X.class", "missing.txt"};

    private static GlobTrieNode<String> buildFinalized(List<String> triePatterns) {
        List<CompressedGlobTrie.GlobWithInfo<String>> patterns = new ArrayList<>();
        for (String p : triePatterns) {
            patterns.add(new CompressedGlobTrie.GlobWithInfo<>(p, p));
        }
        GlobTrieNode<String> root = CompressedGlobTrie.CompressedGlobTrieBuilder.build(patterns);
        CompressedGlobTrie.finalize(root);
        return root;
    }

    private static GlobTrieNode<String> metadataTrie() {
        List<String> triePatterns = new ArrayList<>();
        for (String[] g : GLOBS) {
            triePatterns.add(GlobUtils.transformToTriePath(g[1], g[0]));
        }
        return buildFinalized(triePatterns);
    }

    /** Whenever the full match succeeds, the pre-check must have said "maybe". */
    private static void assertSound(GlobTrieNode<String> root) {
        for (String module : MODULES) {
            boolean may = CompressedGlobTrie.mayMatchModule(root, module);
            for (String resource : RESOURCES) {
                boolean matches = CompressedGlobTrie.match(root, GlobUtils.transformToTriePath(resource, module));
                if (matches) {
                    Assert.assertTrue("pre-check rejected module " + module + " but " + resource + " matches", may);
                }
            }
        }
    }

    @Test
    public void neverRejectsAMatch() {
        assertSound(metadataTrie());
    }

    @Test
    public void rejectsModulesWithoutGlobs() {
        GlobTrieNode<String> root = metadataTrie();
        Assert.assertFalse(CompressedGlobTrie.mayMatchModule(root, "java.xml"));
        Assert.assertFalse(CompressedGlobTrie.mayMatchModule(root, "other.mod"));
    }

    @Test
    public void acceptsModuleThatIsAPrefixOfAGlobModule() {
        /*
         * The trie path does not mark where the module ends: module "my" with resource
         * "app/conf/x.yaml" has the same path as module "my.app" with "conf/x.yaml", and the full
         * match accepts it. So the pre-check must say "maybe" for "my".
         */
        GlobTrieNode<String> root = metadataTrie();
        Assert.assertTrue(CompressedGlobTrie.match(root, GlobUtils.transformToTriePath("app/conf/x.yaml", "my")));
        Assert.assertTrue(CompressedGlobTrie.mayMatchModule(root, "my"));
    }

    @Test
    public void acceptsModulesWithGlobs() {
        GlobTrieNode<String> root = metadataTrie();
        Assert.assertTrue("no module", CompressedGlobTrie.mayMatchModule(root, null));
        Assert.assertTrue("empty module", CompressedGlobTrie.mayMatchModule(root, ""));
        Assert.assertTrue(CompressedGlobTrie.mayMatchModule(root, "java.base"));
        Assert.assertTrue(CompressedGlobTrie.mayMatchModule(root, "jdk.internal.vm.ci"));
        Assert.assertTrue(CompressedGlobTrie.mayMatchModule(root, "my.app"));
    }

    @Test
    public void wildcardInModuleLevelsIsAccepted() {
        /* Raw trie paths with wildcards where module levels are, to exercise the conservative branch. */
        GlobTrieNode<String> root = buildFinalized(List.of("java/*/x.txt", "**/y.txt", "lib/my*/z.txt"));
        Assert.assertTrue(CompressedGlobTrie.mayMatchModule(root, "anything.at.all"));
        GlobTrieNode<String> noRootWildcard = buildFinalized(List.of("java/*/x.txt", "lib/my*/z.txt"));
        Assert.assertTrue(CompressedGlobTrie.mayMatchModule(noRootWildcard, "java.base"));
        Assert.assertTrue(CompressedGlobTrie.mayMatchModule(noRootWildcard, "lib.mylib"));
        Assert.assertFalse(CompressedGlobTrie.mayMatchModule(noRootWildcard, "other.mod"));
        assertSound(root);
        assertSound(noRootWildcard);
    }

    @Test
    public void emptyTrieRejectsEveryModule() {
        GlobTrieNode<String> root = buildFinalized(List.of());
        for (String module : MODULES) {
            Assert.assertFalse(String.valueOf(module), CompressedGlobTrie.mayMatchModule(root, module));
        }
    }
}
