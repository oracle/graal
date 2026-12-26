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
package com.oracle.svm.core.jdk;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.Assert;
import org.junit.Test;

import jdk.internal.module.ServicesCatalog.ServiceProvider;

/**
 * Checks that the run-time services catalog does not depend on the order in which the JDK
 * registered the modules in the catalog of the image builder.
 */
public class ServiceCatalogOrderTest {

    /** Three names with the same hash code, so that they are in the same bucket of a map. */
    private static final List<String> SERVICES = List.of("service.an.an", "service.an.c0", "service.c0.an");

    private static final List<String> MODULES = List.of("java.base", "java.logging", "java.xml");

    /** Registers two providers per module for each service. */
    private static ConcurrentHashMap<String, List<ServiceProvider>> catalog(List<String> services, List<String> modules) {
        ConcurrentHashMap<String, List<ServiceProvider>> catalog = new ConcurrentHashMap<>();
        for (String moduleName : modules) {
            Module module = ModuleLayer.boot().findModule(moduleName).orElseThrow();
            for (String service : services) {
                List<ServiceProvider> providers = catalog.computeIfAbsent(service, _ -> new ArrayList<>());
                providers.add(new ServiceProvider(module, moduleName + ".Second"));
                providers.add(new ServiceProvider(module, moduleName + ".First"));
            }
        }
        return catalog;
    }

    private static List<String> providerNames(List<ServiceProvider> providers) {
        return providers.stream().map(ServiceProvider::providerName).toList();
    }

    @Test
    public void testOrderOfServicesAndProviders() {
        Assert.assertEquals("Number of hash codes", 1, SERVICES.stream().map(String::hashCode).distinct().count());

        var expected = ServiceCatalogSupport.createRuntimeCatalog(catalog(SERVICES, MODULES), Map.of());
        var actual = ServiceCatalogSupport.createRuntimeCatalog(catalog(SERVICES.reversed(), MODULES.reversed()), Map.of());

        Assert.assertEquals("Order of the services", SERVICES, List.copyOf(expected.keySet()));
        Assert.assertEquals("Order of the services", SERVICES, List.copyOf(actual.keySet()));
        for (String service : SERVICES) {
            /* Providers of the same module stay in declaration order. */
            List<String> names = List.of("java.base.Second", "java.base.First", "java.logging.Second", "java.logging.First", "java.xml.Second", "java.xml.First");
            Assert.assertEquals("Order of the providers", names, providerNames(expected.get(service)));
            Assert.assertEquals("Order of the providers", names, providerNames(actual.get(service)));
        }
    }

    @Test
    public void testOmittedProviders() {
        var catalog = catalog(SERVICES, MODULES);
        var actual = ServiceCatalogSupport.createRuntimeCatalog(catalog, Map.of(SERVICES.getFirst(), Set.of("java.base.First", "java.xml.Second")));

        Assert.assertEquals(List.of("java.base.Second", "java.logging.Second", "java.logging.First", "java.xml.First"), providerNames(actual.get(SERVICES.getFirst())));
        Assert.assertEquals("Other services keep all providers", 6, actual.get(SERVICES.getLast()).size());
        Assert.assertEquals("The catalog of the image builder must not change", 6, catalog.get(SERVICES.getFirst()).size());
    }
}
