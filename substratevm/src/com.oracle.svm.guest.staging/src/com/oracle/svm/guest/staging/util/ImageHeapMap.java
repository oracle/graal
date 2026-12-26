/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.guest.staging.util;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.BiFunction;
import java.util.function.Function;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.EconomicMapWrap;
import org.graalvm.collections.Equivalence;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.guest.staging.BuilderImageLayerBuildingSupport;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.collections.ConcurrentIdentityHashMap;
import com.oracle.svm.shared.util.VMError;

/**
 * A thread-safe map implementation that optimizes its run time representation for space efficiency.
 * <p>
 * At image build time the map is implemented as a {@link ConcurrentHashMap} or
 * {@link ConcurrentIdentityHashMap} wrapped into an {@link EconomicMapWrap}. The
 * {@code ImageHeapCollectionSupport} object replacer intercepts each build time map and transforms
 * it into an actual memory-efficient {@link EconomicMap} backed by a flat object array during
 * analysis. The later image building stages see only the {@link EconomicMap}.
 * <p>
 * Additionally, in layered builds, at run time this map can be part of a
 * {@link LayeredImageHeapMap} structure, i.e., conceptually a linked list of {@link EconomicMap}s
 * that spans across multiple layers.
 * <p>
 * This map implementation allows thread-safe collection of data at image build time and storing it
 * into a space efficient data structure at run time.
 * <p>
 * We support <b>append-only</b> semantics. Once added, the elements should never be removed.
 * Changing the contents of the map via {key, value, entry} iterators is <b>not supported</b>. We
 * have deliberately chosen this design to limit the number of analysis rescans needed.
 */
@Platforms(Platform.HOSTED_ONLY.class) //
public final class ImageHeapMap {

    private ImageHeapMap() {
    }

    /**
     * In non-layered builds this creates a regular {@link ImageHeapMap} (see above).
     * <p>
     * In layered builds this creates a map that expands across layers. During the current layer
     * build this is a {@link ConcurrentHashMap} wrapped by an {@link EconomicMapWrap}. At run time
     * it is part of a {@link LayeredImageHeapMap} structure, i.e., conceptually a linked list of
     * {@link EconomicMap}s that spans across multiple layers.
     */
    @Platforms(Platform.HOSTED_ONLY.class) //
    public static <K, V> EconomicMap<K, V> create(String key) {
        return create(Equivalence.DEFAULT, key);
    }

    /**
     * Same as {@link #create(String)}, but if the {@code strategy} is {@link Equivalence#IDENTITY}
     * the hosted map is a {@link ConcurrentIdentityHashMap}.
     */
    @Platforms(Platform.HOSTED_ONLY.class) //
    public static <K, V> EconomicMap<K, V> create(Equivalence strategy, String key) {
        return create(strategy, key, null);
    }

    /**
     * Same as {@link #create(Equivalence, String)}, but the entries of the image heap map are in the
     * given order of the keys. This is necessary if the string representation of the keys is not the
     * same in every build. If {@code keyOrder} is {@code null}, the default order is used, see
     * {@link #sortedKeys}.
     */
    @Platforms(Platform.HOSTED_ONLY.class) //
    public static <K, V> EconomicMap<K, V> create(Equivalence strategy, String key, Comparator<? super K> keyOrder) {
        assert key != null : "The key should not be null if the map needs to be automatically layered";
        VMError.guarantee(!BuildPhaseProvider.isAnalysisFinished(), "Trying to create an ImageHeapMap after analysis.");
        return HostedImageHeapMap.create(strategy, key, true, keyOrder);
    }

    /**
     * Create an {@link ImageHeapMap}. At build time it is a {@link ConcurrentHashMap} wrapped into
     * an {@link EconomicMapWrap}. At run time this will be an actual memory-efficient
     * {@link EconomicMap} backed by a flat object array.
     */
    @Platforms(Platform.HOSTED_ONLY.class) //
    public static <K, V> EconomicMap<K, V> createNonLayeredMap() {
        return createNonLayeredMap(Equivalence.DEFAULT);
    }

    /**
     * Same as {@link #createNonLayeredMap()}, but if the {@code strategy} is
     * {@link Equivalence#IDENTITY} the hosted map is a {@link ConcurrentIdentityHashMap}.
     */
    @Platforms(Platform.HOSTED_ONLY.class) //
    public static <K, V> EconomicMap<K, V> createNonLayeredMap(Equivalence strategy) {
        VMError.guarantee(!BuildPhaseProvider.isAnalysisFinished(), "Trying to create an ImageHeapMap after analysis.");
        return HostedImageHeapMap.create(strategy, null, false, null);
    }

    /**
     * Returns the keys in an order that does not depend on the order in which they were added: by
     * their string representation, and by hash code if that is the same.
     */
    @Platforms(Platform.HOSTED_ONLY.class)
    static <K> List<K> sortedKeys(Iterable<K> keys, Equivalence strategy) {
        record NamedKey<K>(String name, int hash, K key) {
        }
        List<NamedKey<K>> namedKeys = new ArrayList<>();
        for (K key : keys) {
            namedKeys.add(new NamedKey<>(key.toString(), strategy.hashCode(key), key));
        }
        namedKeys.sort(Comparator.comparing((NamedKey<K> key) -> key.name).thenComparingInt(key -> key.hash));
        return namedKeys.stream().map(NamedKey::key).toList();
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    private static <K> List<K> sortedKeys(Iterable<K> keys, Comparator<? super K> keyOrder) {
        List<K> result = new ArrayList<>();
        keys.forEach(result::add);
        result.sort(keyOrder);
        return result;
    }

    @Platforms(Platform.HOSTED_ONLY.class) //
    public static final class HostedImageHeapMap<K, V> extends EconomicMapWrap<K, V> {
        private final Equivalence strategy;
        /** The order of the entries in the image heap, or null for the default order. */
        private final Comparator<? super K> keyOrder;
        private final EconomicMap<Object, Object> currentLayerMap;
        private final EconomicMap<Object, Object> runtimeMap;

        /**
         * Used to signal if the wrapped map has been modified. If true, the change should be
         * propagated to the {@link #currentLayerMap} by calling {@link #update()}.
         */
        private volatile boolean modified;

        /**
         * The {code key} is only used in the Layered Image context, to link the maps across each
         * layer. If an {@link ImageHeapMap} is in a singleton that is already layer aware, there is
         * no need to use a {@link LayeredImageHeapMap}, as the singleton should already handle the
         * link across layers. In this case, {@code isAlreadyLayered} should be true and the
         * {@code key} can be {@code null}.
         */
        public HostedImageHeapMap(Map<K, V> hostedMap, Equivalence strategy, Comparator<? super K> keyOrder, EconomicMap<Object, Object> currentLayerMap,
                        EconomicMap<Object, Object> runtimeMap) {
            super(hostedMap);
            assert hostedMap instanceof ConcurrentMap<K, V> : "The implementation of HostedImageHeapMap assumes the wrapped map is thread-safe: " + hostedMap;
            this.strategy = strategy;
            this.keyOrder = keyOrder;
            this.currentLayerMap = currentLayerMap;
            this.runtimeMap = runtimeMap;
        }

        public boolean needsUpdate() {
            return modified;
        }

        /**
         * Copies the hosted entries to the {@link #currentLayerMap}, whose layout depends on the
         * insertion order. The map is rebuilt in key order, because the hosted map is filled
         * concurrently: neither its iteration order nor the entries that are present at an earlier
         * update are the same in every build.
         */
        public void update() {
            modified = false;
            List<K> keys = keyOrder == null ? sortedKeys(getKeys(), strategy) : sortedKeys(getKeys(), keyOrder);
            synchronized (currentLayerMap) {
                currentLayerMap.clear();
                for (K key : keys) {
                    currentLayerMap.put(key, get(key));
                }
            }
        }

        @Platforms(Platform.HOSTED_ONLY.class) //
        public EconomicMap<Object, Object> getCurrentLayerMap() {
            return currentLayerMap;
        }

        /**
         * Returns the run time representation of this map. In a non-layered build this is the same
         * as the {@link #currentLayerMap} object returned by {@link #getCurrentLayerMap()}, i.e.,
         * an {@link EconomicMap}. In a layered build this is a special {@link LayeredImageHeapMap}
         * object that retrieves the layered key-value pairs by accessing the
         * {@link #currentLayerMap} installed in every layer.
         */
        public EconomicMap<Object, Object> getRuntimeMap() {
            return runtimeMap;
        }

        public static <K, V> HostedImageHeapMap<K, V> create(Equivalence strategy, String key, boolean isLayeredMap, Comparator<? super K> keyOrder) {
            Map<K, V> hostedMap = (strategy == Equivalence.IDENTITY) ? new ConcurrentIdentityHashMap<>() : new ConcurrentHashMap<>();
            EconomicMap<Object, Object> currentLayerMap = EconomicMap.create(strategy);
            if (BuilderImageLayerBuildingSupport.buildingImageLayer() && isLayeredMap) {
                LayeredImageHeapMap<Object, Object> runtimeMap = new LayeredImageHeapMap<>(strategy, key);
                var previousMap = LayeredImageHeapMapStore.currentLayer().getImageHeapMapStore().put(key, currentLayerMap);
                if (previousMap != null) {
                    throw VMError.shouldNotReachHere("The LayeredImageHeapMap with key %s was added twice", key);
                }
                HostedImageHeapMap<K, V> hostedImageHeapMap = new HostedImageHeapMap<>(hostedMap, strategy, keyOrder, currentLayerMap, runtimeMap);
                LayeredHostedImageHeapMapCollector singleton = LayeredHostedImageHeapMapCollector.singleton();
                if (BuilderImageLayerBuildingSupport.buildingExtensionLayer() && singleton.isMapKeyReachableInPreviousLayer(key)) {
                    singleton.registerPreviousLayerHostedImageHeapMap(hostedImageHeapMap);
                }
                return hostedImageHeapMap;
            } else {
                return new HostedImageHeapMap<>(hostedMap, strategy, keyOrder, currentLayerMap, currentLayerMap);
            }
        }

        @Override
        public V put(K key, V value) {
            modified = true;
            return super.put(key, value);
        }

        @Override
        public V putIfAbsent(K key, V value) {
            V previous = super.putIfAbsent(key, value);
            if (previous == null) {
                /*
                 * Either there was no previous value or the previous value was null. In both cases,
                 * the map was modified.
                 */
                modified = true;
            }
            return previous;
        }

        @Override
        public V computeIfAbsent(K key, Function<? super K, ? extends V> mappingFunction) {
            Objects.requireNonNull(mappingFunction);
            return super.computeIfAbsent(key, k -> {
                V value = mappingFunction.apply(k);
                if (value != null) {
                    modified = true;
                }
                return value;
            });
        }

        @Override
        public void clear() {
            throw notSupported();
        }

        @Override
        public V removeKey(K key) {
            throw notSupported();
        }

        @Override
        public void replaceAll(BiFunction<? super K, ? super V, ? extends V> function) {
            throw notSupported();
        }

        private static UnsupportedOperationException notSupported() {
            /*
             * We have deliberately chosen to only support append-only behavior to limit the number
             * of analysis rescans needed.
             */
            throw new UnsupportedOperationException("ImageHeapMap has append-only semantics. Replacing or removing elements is forbidden.");
        }
    }
}
