/*
 * Copyright (c) 2023, 2023, Oracle and/or its affiliates. All rights reserved.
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

import java.lang.module.ModuleDescriptor;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.hosted.Feature;

import com.oracle.svm.core.encoder.SymbolEncoder;
import com.oracle.svm.shared.singletons.AutomaticallyRegisteredImageSingleton;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.PartiallyLayerAware;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.shared.util.ReflectionUtil;

import jdk.internal.module.ServicesCatalog;

@AutomaticallyRegisteredImageSingleton
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class, other = PartiallyLayerAware.class)
@Platforms(Platform.HOSTED_ONLY.class)
public class ServiceCatalogSupport {
    final ConcurrentHashMap<String, Set<String>> omittedServiceProviders = new ConcurrentHashMap<>();
    boolean sealed;

    public static ServiceCatalogSupport singleton() {
        return ImageSingletons.lookup(ServiceCatalogSupport.class);
    }

    public void seal() {
        sealed = true;
    }

    public void removeServicesFromServicesCatalog(String serviceProvider, Set<String> services) {
        VMError.guarantee(!sealed,
                        "Removing services from a catalog is allowed only before analysis. ServiceCatalogSupport.removeServicesFromServicesCatalog called during or after analysis. ");
        omittedServiceProviders.put(serviceProvider, services);
    }

    @SuppressWarnings("unchecked")
    public void enableServiceCatalogMapTransformer(Feature.BeforeAnalysisAccess access) {
        access.registerFieldValueTransformer(ReflectionUtil.lookupField(ServicesCatalog.class, "map"), (_, original) -> {
            VMError.guarantee(sealed);
            return createRuntimeCatalog((Map<String, List<ServicesCatalog.ServiceProvider>>) original, omittedServiceProviders);
        });
        access.registerFieldValueTransformer(ReflectionUtil.lookupField(ModuleDescriptor.Provides.class, "providers"), (receiver, original) -> {
            VMError.guarantee(sealed, "Service provider detector must be registered before the analysis starts");
            List<String> providers = (List<String>) original;
            String service = ((ModuleDescriptor.Provides) receiver).service();
            if (omittedServiceProviders.containsKey(service)) {
                var omittedProviders = omittedServiceProviders.get(service);
                providers = providers.stream().filter(p -> !omittedProviders.contains(p)).toList();
            }
            SymbolEncoder encoder = SymbolEncoder.singleton();
            return providers.stream().map(encoder::encodeClass).toList();
        });
        registerModuleDescriptorSetTransformer(access, ModuleDescriptor.class, "requires");
        registerModuleDescriptorSetTransformer(access, ModuleDescriptor.class, "exports");
        registerModuleDescriptorSetTransformer(access, ModuleDescriptor.class, "opens");
        registerModuleDescriptorSetTransformer(access, ModuleDescriptor.class, "provides");
        registerModuleDescriptorSetTransformer(access, ModuleDescriptor.class, "packages");
    }

    /**
     * Creates the run-time copy of a services catalog, without the omitted providers.
     *
     * The JDK fills the catalog module by module, and the order of the modules differs between two
     * runs of the image builder. The order of the providers is visible at run time because
     * {@link ServiceLoader} iterates them in this order, and the order in which the services are
     * inserted determines the layout of the map. Therefore, sort the services by name and their
     * providers by module name. Providers of the same module stay in declaration order.
     */
    static ConcurrentHashMap<String, List<ServicesCatalog.ServiceProvider>> createRuntimeCatalog(Map<String, List<ServicesCatalog.ServiceProvider>> catalog,
                    Map<String, Set<String>> omittedProviders) {
        ConcurrentHashMap<String, List<ServicesCatalog.ServiceProvider>> result = new ConcurrentHashMap<>();
        for (String service : new TreeSet<>(catalog.keySet())) {
            Set<String> omitted = omittedProviders.getOrDefault(service, Set.of());
            List<ServicesCatalog.ServiceProvider> providers = catalog.get(service).stream() //
                            .filter(provider -> !omitted.contains(provider.providerName())) //
                            .sorted(Comparator.comparing(ServiceCatalogSupport::moduleName, Comparator.nullsFirst(Comparator.naturalOrder()))) //
                            .toList();
            /* The JDK uses the same kind of list. */
            result.put(service, new CopyOnWriteArrayList<>(providers));
        }
        return result;
    }

    private static String moduleName(ServicesCatalog.ServiceProvider provider) {
        return provider.module().getName();
    }

    @SuppressWarnings("unchecked")
    private static void registerModuleDescriptorSetTransformer(Feature.BeforeAnalysisAccess access, Class<?> clazz, String fieldName) {
        access.registerAsInHeap(Set.of().getClass());
        access.registerAsInHeap(Set.of("", "x").getClass());
        access.registerFieldValueTransformer(ReflectionUtil.lookupField(clazz, fieldName), (_, original) -> {
            Set<Object> set = (Set<Object>) original;
            return Set.copyOf(set);
        });
    }
}
