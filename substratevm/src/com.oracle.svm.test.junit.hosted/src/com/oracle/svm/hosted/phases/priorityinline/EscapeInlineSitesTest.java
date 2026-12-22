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
package com.oracle.svm.hosted.phases.priorityinline;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Assert;
import org.junit.Test;

/**
 * Escape inlining counts each call site once, however often the inliner asks whether the call is
 * force inlined.
 */
public class EscapeInlineSitesTest {

    private static final Pattern STATISTICS = Pattern.compile("loop: (\\d+), forced inline: (\\d+)");

    private static long[] statistics() {
        Matcher matcher = STATISTICS.matcher(SubstratePolicyFactory.SubstrateExpanderPolicy.escapeInlineStatistics());
        Assert.assertTrue(matcher.find());
        return new long[]{Long.parseLong(matcher.group(1)), Long.parseLong(matcher.group(2))};
    }

    @Test
    public void eachSiteCountsOnce() {
        long[] before = statistics();
        SubstratePolicyFactory.SubstrateExpanderPolicy.EscapeInlineSites sites = new SubstratePolicyFactory.SubstrateExpanderPolicy.EscapeInlineSites();
        Object forcedSite = new Object();
        Object tooBigSite = new Object();
        for (int i = 0; i < 3; i++) {
            sites.considered(forcedSite);
            Assert.assertEquals("only the first forced answer is counted and logged", i == 0, sites.forced(forcedSite));
            sites.considered(tooBigSite);
        }
        long[] after = statistics();
        Assert.assertEquals("two sites considered", 2, after[0] - before[0]);
        Assert.assertEquals("one site forced", 1, after[1] - before[1]);
        Assert.assertTrue("no more sites forced than considered", after[1] - before[1] <= after[0] - before[0]);
    }

    @Test
    public void sitesOfAnotherCompilationCountAgain() {
        long[] before = statistics();
        Object site = new Object();
        SubstratePolicyFactory.SubstrateExpanderPolicy.EscapeInlineSites first = new SubstratePolicyFactory.SubstrateExpanderPolicy.EscapeInlineSites();
        SubstratePolicyFactory.SubstrateExpanderPolicy.EscapeInlineSites second = new SubstratePolicyFactory.SubstrateExpanderPolicy.EscapeInlineSites();
        first.considered(site);
        first.forced(site);
        second.considered(site);
        second.forced(site);
        long[] after = statistics();
        Assert.assertEquals(2, after[0] - before[0]);
        Assert.assertEquals(2, after[1] - before[1]);
    }
}
