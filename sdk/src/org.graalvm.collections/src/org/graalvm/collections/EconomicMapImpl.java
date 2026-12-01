/*
 * Copyright (c) 2017, 2026, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.collections;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Implementation of a map with a memory-efficient structure that always preserves insertion order
 * when iterating over keys. Particularly efficient when number of entries is 0 or smaller equal
 * {@link #INITIAL_CAPACITY} or smaller 256.
 * <p>
 * The key/value pairs are kept in an expanding flat object array with keys at even indices and
 * values at odd indices. If the map has smaller or equal to {@link #HASH_THRESHOLD} entries, there
 * is no additional hash data structure and comparisons are done via linear checking of the
 * key/value pairs. For the case where the equality check is particularly cheap (e.g., just an
 * object identity comparison), this limit below which the map is without an actual hash table is
 * higher and configured at {@link #HASH_THRESHOLD_IDENTITY_COMPARE}.
 * <p>
 * When the hash table needs to be constructed, the field {@link #hashArray} becomes a new hash
 * array where an entry of 0 means no hit and otherwise denotes the entry number in the
 * {@link #entries} array. The hash array uses one-byte, two-byte, three-byte, or four-byte
 * packed indices depending on the entry array capacity.
 * <p>
 * Hash collisions are handled by chaining a linked list of {@link CollisionLink} objects that take
 * the place of the values in the {@link #entries} array.
 * <p>
 * Removing entries will put {@code null} into the {@link #entries} array. If the occupation of the
 * map falls below a specific threshold, the map will be compressed via the
 * {@link #maybeCompress(int)} method.
 */
final class EconomicMapImpl<K, V> implements EconomicMap<K, V>, EconomicSet<K> {

    /**
     * Initial number of key/value pair entries that is allocated in the first entries array.
     */
    private static final int INITIAL_CAPACITY = 4;

    /**
     * Maximum number of entries that are moved linearly forward if a key is removed.
     */
    private static final int COMPRESS_IMMEDIATE_CAPACITY = 8;

    /**
     * Minimum number of key/value pair entries added when the entries array is increased in size.
     */
    private static final int MIN_CAPACITY_INCREASE = 8;

    /**
     * Number of entries above which a hash table is created.
     */
    private static final int HASH_THRESHOLD = 4;

    /**
     * Number of entries above which a hash table is created when equality can be checked with
     * object identity.
     */
    private static final int HASH_THRESHOLD_IDENTITY_COMPARE = 8;

    /**
     * Maximum number of entries allowed in the map.
     */
    private static final int MAX_ELEMENT_COUNT = Integer.MAX_VALUE >> 1;

    /**
     * Number of entries above which more than 1 byte is necessary for the hash index.
     */
    private static final int LARGE_HASH_THRESHOLD = ((1 << Byte.SIZE) << 1);

    /**
     * Number of entries above which more than 2 bytes are necessary for the hash index.
     */
    private static final int VERY_LARGE_HASH_THRESHOLD = (LARGE_HASH_THRESHOLD << Byte.SIZE);

    /**
     * Number of entries above which more than 3 bytes are necessary for the hash index.
     */
    private static final int HUGE_HASH_THRESHOLD = (VERY_LARGE_HASH_THRESHOLD << Byte.SIZE);

    /**
     * Dummy value to associate with an object when used as set.
     */
    private static final Object SET_PRESENT = new Object();

    /**
     * Total number of entries (actual entries plus deleted entries).
     */
    private int totalEntries;

    /**
     * Number of deleted entries.
     */
    private int deletedEntries;

    /**
     * Entries array with even indices storing keys and odd indices storing values.
     */
    private Object[] entries;

    /**
     * Hash array that is interpreted either as byte or short or int array depending on number of
     * map entries.
     */
    private byte[] hashArray;

    /**
     * The strategy used for comparing keys or {@code null} for denoting special strategy
     * {@link Equivalence#IDENTITY}.
     */
    private final Equivalence strategy;

    public static <K, V> EconomicMapImpl<K, V> create(Equivalence strategy) {
        return new EconomicMapImpl<>(strategy);
    }

    public static <K, V> EconomicMapImpl<K, V> create(Equivalence strategy, int initialCapacity) {
        return new EconomicMapImpl<>(strategy, initialCapacity);
    }

    public static <K, V> EconomicMapImpl<K, V> create(Equivalence strategy, UnmodifiableEconomicMap<K, V> other) {
        return new EconomicMapImpl<>(strategy, other);
    }

    public static <K, V> EconomicMapImpl<K, V> create(Equivalence strategy, UnmodifiableEconomicSet<K> other) {
        return new EconomicMapImpl<>(strategy, other);
    }

    private EconomicMapImpl(Equivalence strategy) {
        if (strategy == Equivalence.IDENTITY) {
            this.strategy = null;
        } else {
            this.strategy = strategy;
        }
    }

    private EconomicMapImpl(Equivalence strategy, int initialCapacity) {
        this(strategy);
        init(initialCapacity);
    }

    private EconomicMapImpl(Equivalence strategy, UnmodifiableEconomicMap<K, V> other) {
        this(strategy);
        if (!initFrom(other)) {
            init(other.size());
            putAll(other);
        }
    }

    private EconomicMapImpl(Equivalence strategy, UnmodifiableEconomicSet<K> other) {
        this(strategy);
        if (!initFrom(other)) {
            init(other.size());
            addAll(other);
        }
    }

    @SuppressWarnings("unchecked")
    private boolean initFrom(Object o) {
        if (o instanceof EconomicMapImpl) {
            EconomicMapImpl<K, V> otherMap = (EconomicMapImpl<K, V>) o;
            // We are only allowed to directly copy if the strategies of the two maps are the same.
            if (strategy == otherMap.strategy) {
                totalEntries = otherMap.totalEntries;
                deletedEntries = otherMap.deletedEntries;
                if (otherMap.entries != null) {
                    entries = otherMap.entries.clone();
                }
                if (otherMap.hashArray != null) {
                    hashArray = otherMap.hashArray.clone();
                }
                return true;
            }
        }
        return false;
    }

    private void init(int size) {
        if (size > INITIAL_CAPACITY) {
            entries = new Object[size << 1];
        }
    }

    /**
     * Links the collisions. Needs to be immutable class for allowing efficient shallow copy from
     * other map on construction.
     *
     * @param next Index plus one of the next entry in the collision link chain.
     */
    private record CollisionLink(Object value, int next) {
    }

    @Override
    public V get(K key) {
        return get(key, null);
    }

    @SuppressWarnings("unchecked")
    @Override
    public V get(K key, V defaultValue) {
        checkNonNull(key);

        int index = find(key);
        if (index != -1) {
            return (V) getValue(index);
        }
        return defaultValue;
    }

    private int find(K key) {
        if (hasHashArray()) {
            return findHash(key);
        } else {
            return findLinear(key);
        }
    }

    private int findLinear(K key) {
        for (int i = 0; i < totalEntries; i++) {
            Object entryKey = getKey(i);
            if (entryKey != null && compareKeys(key, entryKey)) {
                return i;
            }
        }
        return -1;
    }

    private boolean compareKeys(Object key, Object entryKey) {
        if (key == entryKey) {
            return true;
        }
        if (strategy != null && strategy != Equivalence.IDENTITY_WITH_SYSTEM_HASHCODE) {
            if (strategy == Equivalence.DEFAULT) {
                return key.equals(entryKey);
            } else {
                return strategy.equals(key, entryKey);
            }
        }
        return false;
    }

    private int findHash(K key) {
        return findHash(key, getHash(key));
    }

    private int findHash(K key, int hash) {
        int index = getHashArrayByHash(hash) - 1;
        if (index != -1) {
            Object entryKey = getKey(index);
            if (compareKeys(key, entryKey)) {
                return index;
            } else {
                Object entryValue = getRawValue(index);
                if (entryValue instanceof CollisionLink collisionLink) {
                    return findWithCollision(key, collisionLink);
                }
            }
        }

        return -1;
    }

    private int findWithCollision(K key, CollisionLink initialEntryValue) {
        int index;
        Object entryKey;
        CollisionLink entryValue = initialEntryValue;
        while (true) {
            CollisionLink collisionLink = entryValue;
            index = collisionLink.next;
            entryKey = getKey(index);
            if (compareKeys(key, entryKey)) {
                return index;
            } else {
                Object value = getRawValue(index);
                if (value instanceof CollisionLink thisCollisionLink) {
                    entryValue = thisCollisionLink;
                } else {
                    return -1;
                }
            }
        }
    }

    /**
     * Combines {@link #getHashIndex(int)} and {@link #getHashArray(int)} so that the hash table
     * entry width is determined only once. Equivalent to {@code getHashArray(getHashIndex(hash))}.
     *
     * @param hash the mixed key hash returned by {@link #getHash(Object)}
     * @return the bucket's head entry index plus one, or zero if the bucket is empty
     */
    private int getHashArrayByHash(int hash) {
        if (entries.length < LARGE_HASH_THRESHOLD) {
            int hashTableSize = hashArray.length;
            int index = hash & (hashTableSize - 1);
            return (hashArray[index] & 0xFF);
        } else if (entries.length < VERY_LARGE_HASH_THRESHOLD) {
            int hashTableSize = hashArray.length >> 1;
            int index = hash & (hashTableSize - 1);
            int adjustedIndex = index << 1;
            return (hashArray[adjustedIndex] & 0xFF) | ((hashArray[adjustedIndex + 1] & 0xFF) << 8);
        } else if (entries.length < HUGE_HASH_THRESHOLD) {
            int hashTableSize = hashArray.length / 3;
            int index = hash & (hashTableSize - 1);
            int adjustedIndex = index * 3;
            return (hashArray[adjustedIndex] & 0xFF) | ((hashArray[adjustedIndex + 1] & 0xFF) << 8) | ((hashArray[adjustedIndex + 2] & 0xFF) << 16);
        } else {
            int hashTableSize = hashArray.length >> 2;
            int index = hash & (hashTableSize - 1);
            int adjustedIndex = index << 2;
            return (hashArray[adjustedIndex] & 0xFF) | ((hashArray[adjustedIndex + 1] & 0xFF) << 8) | ((hashArray[adjustedIndex + 2] & 0xFF) << 16) | ((hashArray[adjustedIndex + 3] & 0xFF) << 24);
        }
    }

    /**
     * Reads the encoded head entry index stored in a hash table bucket.
     *
     * @param index the bucket index returned by {@link #getHashIndex(int)}
     * @return the bucket's head entry index plus one, or zero if the bucket is empty
     */
    private int getHashArray(int index) {
        if (entries.length < LARGE_HASH_THRESHOLD) {
            return (hashArray[index] & 0xFF);
        } else if (entries.length < VERY_LARGE_HASH_THRESHOLD) {
            int adjustedIndex = index << 1;
            return (hashArray[adjustedIndex] & 0xFF) | ((hashArray[adjustedIndex + 1] & 0xFF) << 8);
        } else if (entries.length < HUGE_HASH_THRESHOLD) {
            int adjustedIndex = index * 3;
            return (hashArray[adjustedIndex] & 0xFF) | ((hashArray[adjustedIndex + 1] & 0xFF) << 8) | ((hashArray[adjustedIndex + 2] & 0xFF) << 16);
        } else {
            int adjustedIndex = index << 2;
            return (hashArray[adjustedIndex] & 0xFF) | ((hashArray[adjustedIndex + 1] & 0xFF) << 8) | ((hashArray[adjustedIndex + 2] & 0xFF) << 16) | ((hashArray[adjustedIndex + 3] & 0xFF) << 24);
        }
    }

    private void setHashArray(int index, int value) {
        if (entries.length < LARGE_HASH_THRESHOLD) {
            hashArray[index] = (byte) value;
        } else if (entries.length < VERY_LARGE_HASH_THRESHOLD) {
            int adjustedIndex = index << 1;
            hashArray[adjustedIndex] = (byte) value;
            hashArray[adjustedIndex + 1] = (byte) (value >> 8);
        } else if (entries.length < HUGE_HASH_THRESHOLD) {
            int adjustedIndex = index * 3;
            hashArray[adjustedIndex] = (byte) value;
            hashArray[adjustedIndex + 1] = (byte) (value >> 8);
            hashArray[adjustedIndex + 2] = (byte) (value >> 16);
        } else {
            int adjustedIndex = index << 2;
            hashArray[adjustedIndex] = (byte) value;
            hashArray[adjustedIndex + 1] = (byte) (value >> 8);
            hashArray[adjustedIndex + 2] = (byte) (value >> 16);
            hashArray[adjustedIndex + 3] = (byte) (value >> 24);
        }
    }

    private int findAndRemoveHash(Object key) {
        int hashIndex = getHashIndex(getHash(key));
        int index = getHashArray(hashIndex) - 1;
        if (index != -1) {
            Object entryKey = getKey(index);
            Object entryValue = getRawValue(index);
            if (compareKeys(key, entryKey)) {
                int nextIndex = -1;
                if (entryValue instanceof CollisionLink collisionLink) {
                    nextIndex = collisionLink.next;
                }
                setHashArray(hashIndex, nextIndex + 1);
                return index;
            } else {
                if (entryValue instanceof CollisionLink collisionLink) {
                    return findAndRemoveWithCollision(key, collisionLink, index);
                }
            }
        }

        return -1;
    }

    private int findAndRemoveWithCollision(Object key, CollisionLink initialEntryValue, int initialIndexValue) {
        int index;
        Object entryKey;
        CollisionLink entryValue = initialEntryValue;
        int lastIndex = initialIndexValue;
        while (true) {
            CollisionLink collisionLink = entryValue;
            index = collisionLink.next;
            entryKey = getKey(index);
            Object value = getRawValue(index);
            if (compareKeys(key, entryKey)) {
                if (value instanceof CollisionLink thisCollisionLink) {
                    setRawValue(lastIndex, new CollisionLink(collisionLink.value, thisCollisionLink.next));
                } else {
                    setRawValue(lastIndex, collisionLink.value);
                }
                return index;
            } else {
                if (value instanceof CollisionLink thisCollisionLink) {
                    entryValue = thisCollisionLink;
                    lastIndex = index;
                } else {
                    return -1;
                }
            }
        }
    }

    private int getHash(Object key) {
        int hash;
        if (strategy != null && strategy != Equivalence.DEFAULT) {
            if (strategy == Equivalence.IDENTITY_WITH_SYSTEM_HASHCODE) {
                hash = System.identityHashCode(key);
            } else {
                hash = strategy.hashCode(key);
            }
        } else {
            hash = key.hashCode();
        }
        return hash ^ (hash >>> 16);
    }

    private int getHashIndex(int hash) {
        return hash & (getHashTableSize() - 1);
    }

    @SuppressWarnings("unchecked")
    @Override
    public V put(K key, V value) {
        checkNonNull(key);
        int hash = 0;
        int index;
        if (hasHashArray()) {
            hash = getHash(key);
            index = findHash(key, hash);
        } else {
            index = findLinear(key);
        }
        if (index != -1) {
            return (V) setValue(index, value);
        }

        putNewEntry(key, value, hash);
        return null;
    }

    @SuppressWarnings("unchecked")
    @Override
    public V putIfAbsent(K key, V value) {
        checkNonNull(key);
        int hash = 0;
        int index;
        if (hasHashArray()) {
            hash = getHash(key);
            index = findHash(key, hash);
        } else {
            index = findLinear(key);
        }
        if (index != -1) {
            Object oldValue = getValue(index);
            if (oldValue == null) {
                setValue(index, value);
            }
            return (V) oldValue;
        }

        putNewEntry(key, value, hash);
        return null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public V computeIfAbsent(K key, Function<? super K, ? extends V> mappingFunction) {
        Objects.requireNonNull(mappingFunction);
        checkNonNull(key);
        int hash = 0;
        int index;
        if (hasHashArray()) {
            hash = getHash(key);
            index = findHash(key, hash);
        } else {
            index = findLinear(key);
        }
        if (index != -1) {
            V oldValue = (V) getValue(index);
            if (oldValue != null) {
                return oldValue;
            }
        }

        V value = mappingFunction.apply(key);
        assert find(key) == index && (index < 0 || getValue(index) == null) : "Mapping function invalidated the lookup";
        assert !hasHashArray() || hash == getHash(key) : "Mapping function invalidated the cached hash";

        if (value != null) {
            if (index != -1) {
                setValue(index, value);
            } else {
                putNewEntry(key, value, hash);
            }
        }
        return value;
    }

    private void putNewEntry(K key, V value, int hash) {
        int nextEntryIndex = totalEntries;
        if (entries == null) {
            entries = new Object[INITIAL_CAPACITY << 1];
        } else if (entries.length == nextEntryIndex << 1) {
            grow();

            assert entries.length > totalEntries << 1;
            // Can change if grow is actually compressing.
            nextEntryIndex = totalEntries;
        }

        setKey(nextEntryIndex, key);
        setRawValue(nextEntryIndex, value);
        totalEntries++;

        if (hasHashArray()) {
            // Rehash on collision if hash table is more than two thirds full.
            boolean rehashOnCollision = (getHashTableSize() < (size() + (size() >> 1)));
            // The table was already present during lookup, so the hash has been computed.
            putHashEntry(hash, nextEntryIndex, rehashOnCollision);
        } else if (totalEntries > getHashThreshold()) {
            createHash();
        }
    }

    /**
     * Number of entries above which a hash table should be constructed.
     */
    private int getHashThreshold() {
        if (strategy == null || strategy == Equivalence.IDENTITY_WITH_SYSTEM_HASHCODE) {
            return HASH_THRESHOLD_IDENTITY_COMPARE;
        } else {
            return HASH_THRESHOLD;
        }
    }

    private void grow() {
        int entriesLength = entries.length;
        int newSize = (entriesLength >> 1) + Math.max(MIN_CAPACITY_INCREASE, entriesLength >> 2);
        if (newSize > MAX_ELEMENT_COUNT) {
            throw new UnsupportedOperationException("map grown too large!");
        }
        Object[] newEntries = new Object[newSize << 1];
        System.arraycopy(entries, 0, newEntries, 0, entriesLength);
        entries = newEntries;
        if ((entriesLength < LARGE_HASH_THRESHOLD && newEntries.length >= LARGE_HASH_THRESHOLD) ||
                        (entriesLength < VERY_LARGE_HASH_THRESHOLD && newEntries.length >= VERY_LARGE_HASH_THRESHOLD) ||
                        (entriesLength < HUGE_HASH_THRESHOLD && newEntries.length >= HUGE_HASH_THRESHOLD)) {
            // Rehash in order to change number of bits reserved for hash indices.
            createHash();
        }
    }

    /**
     * Compresses the graph if there is a large number of deleted entries and returns the translated
     * new next index.
     */
    private int maybeCompress(int nextIndex) {
        if (entries.length != INITIAL_CAPACITY << 1 && deletedEntries >= (totalEntries >> 1) + (totalEntries >> 2)) {
            return compressLarge(nextIndex);
        }
        return nextIndex;
    }

    /**
     * Compresses the graph and returns the translated new next index.
     */
    private int compressLarge(int nextIndex) {
        int size = INITIAL_CAPACITY;
        int remaining = totalEntries - deletedEntries;

        while (size <= remaining) {
            size += Math.max(MIN_CAPACITY_INCREASE, size >> 1);
        }

        Object[] newEntries = new Object[size << 1];
        int z = 0;
        int newNextIndex = remaining;
        for (int i = 0; i < totalEntries; ++i) {
            Object key = getKey(i);
            if (i == nextIndex) {
                newNextIndex = z;
            }
            if (key != null) {
                newEntries[z << 1] = key;
                newEntries[(z << 1) + 1] = getValue(i);
                z++;
            }
        }

        this.entries = newEntries;
        totalEntries = z;
        deletedEntries = 0;
        if (z <= getHashThreshold()) {
            this.hashArray = null;
        } else {
            createHash();
        }
        return newNextIndex;
    }

    @Override
    public void trimToSize() {
        int remaining = size();
        if (remaining == 0) {
            clear();
            return;
        }
        int compactEntriesLength = remaining << 1;
        if (deletedEntries == 0 && entries.length == compactEntriesLength) {
            return;
        }

        Object[] newEntries = new Object[compactEntriesLength];
        int next = 0;
        for (int i = 0; i < totalEntries; i++) {
            Object key = getKey(i);
            if (key != null) {
                newEntries[next << 1] = key;
                newEntries[(next << 1) + 1] = getValue(i);
                next++;
            }
        }

        entries = newEntries;
        totalEntries = next;
        deletedEntries = 0;
        if (next <= getHashThreshold()) {
            hashArray = null;
        } else {
            createHash();
        }
    }

    private int getHashTableSize() {
        if (entries.length < LARGE_HASH_THRESHOLD) {
            return hashArray.length;
        } else if (entries.length < VERY_LARGE_HASH_THRESHOLD) {
            return hashArray.length >> 1;
        } else if (entries.length < HUGE_HASH_THRESHOLD) {
            return hashArray.length / 3;
        } else {
            return hashArray.length >> 2;
        }
    }

    private void createHash() {
        int entryCount = size();

        // Calculate smallest 2^n that is greater number of entries.
        int size = getHashThreshold();
        while (size <= entryCount) {
            size <<= 1;
        }

        // Give extra size to avoid collisions.
        size <<= 1;

        if (this.entries.length >= HUGE_HASH_THRESHOLD) {
            // Every entry has 4 bytes.
            size <<= 2;
        } else if (this.entries.length >= VERY_LARGE_HASH_THRESHOLD) {
            // Every entry has 3 bytes.
            size *= 3;
        } else if (this.entries.length >= LARGE_HASH_THRESHOLD) {
            // Every entry has 2 bytes.
            size <<= 1;
        } else {
            // Entries are very small => give extra size to further reduce collisions.
            size <<= 1;
        }

        hashArray = new byte[size];
        for (int i = 0; i < totalEntries; i++) {
            Object entryKey = getKey(i);
            if (entryKey != null) {
                putHashEntry(getHash(entryKey), i, false);
            }
        }
    }

    private void putHashEntry(int hash, int entryIndex, boolean rehashOnCollision) {
        int hashIndex = getHashIndex(hash);
        int oldIndex = getHashArray(hashIndex) - 1;
        if (oldIndex != -1 && rehashOnCollision) {
            this.createHash();
            return;
        }
        setHashArray(hashIndex, entryIndex + 1);
        Object value = getRawValue(entryIndex);
        if (oldIndex != -1) {
            if (entryIndex == oldIndex) {
                throw new InternalError("endless collision link cycle, most likely due to unsynchronized concurrent access");
            }
            if (value instanceof CollisionLink collisionLink) {
                setRawValue(entryIndex, new CollisionLink(collisionLink.value, oldIndex));
            } else {
                setRawValue(entryIndex, new CollisionLink(value, oldIndex));
            }
        } else {
            if (value instanceof CollisionLink collisionLink) {
                setRawValue(entryIndex, collisionLink.value);
            }
        }
    }

    @Override
    public int size() {
        return totalEntries - deletedEntries;
    }

    @Override
    public boolean containsKey(K key) {
        EconomicMapImpl.checkNonNull(key);
        return find(key) != -1;
    }

    @Override
    public void clear() {
        entries = null;
        hashArray = null;
        totalEntries = deletedEntries = 0;
    }

    private boolean hasHashArray() {
        return hashArray != null;
    }

    @SuppressWarnings("unchecked")
    @Override
    public V removeKey(K key) {
        checkNonNull(key);
        int index;
        if (hasHashArray()) {
            index = this.findAndRemoveHash(key);
        } else {
            index = this.findLinear(key);
        }

        if (index != -1) {
            Object value = getValue(index);
            remove(index);
            return (V) value;
        }
        return null;
    }

    static void checkNonNull(Object key) {
        if (key == null) {
            throw new UnsupportedOperationException("null not supported");
        }
    }

    /**
     * Removes the element at the specific index and returns the index of the next element. This can
     * be a different value if graph compression was triggered.
     */
    private int remove(int indexToRemove) {
        int index = indexToRemove;
        int entriesAfterIndex = totalEntries - index - 1;
        int result = index + 1;

        // Without hash array, compress immediately.
        if (entriesAfterIndex <= COMPRESS_IMMEDIATE_CAPACITY && !hasHashArray()) {
            while (index < totalEntries - 1) {
                setKey(index, getKey(index + 1));
                setRawValue(index, getRawValue(index + 1));
                index++;
            }
            result--;
        }

        setKey(index, null);
        setRawValue(index, null);
        if (index == totalEntries - 1) {
            // Make sure last element is always non-null.
            totalEntries--;
            while (index > 0 && getKey(index - 1) == null) {
                totalEntries--;
                deletedEntries--;
                index--;
            }
        } else {
            deletedEntries++;
            result = maybeCompress(result);
        }

        return result;
    }

    private abstract class SparseMapIterator<E> implements Iterator<E> {

        protected int current;

        /**
         * Resume position returned by the last successful {@link #remove()}, adjusted for
         * compaction. This is where the next scan starts, not the index of the removed entry; it
         * may be a gap or past the end. A successful {@link Iterator#next()} advances
         * {@link #current} past this marker, allowing another removal. Initially zero, like
         * {@code current}, to reject removal before the first successful {@code next()}.
         */
        private int lastRemoveCursor;

        @Override
        public boolean hasNext() {
            return current < totalEntries;
        }

        @Override
        public void remove() {
            if (current == lastRemoveCursor || current > totalEntries) {
                throw new IllegalStateException();
            }
            if (hasHashArray()) {
                EconomicMapImpl.this.findAndRemoveHash(getKey(current - 1));
            }
            current = EconomicMapImpl.this.remove(current - 1);
            lastRemoveCursor = current;
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Override
    public Iterable<V> getValues() {
        return () -> new SparseMapIterator<>() {
            @SuppressWarnings("unchecked")
            @Override
            public V next() {
                Object result;
                while (true) {
                    if (current >= totalEntries) {
                        throw new NoSuchElementException();
                    }
                    result = getValue(current);
                    if (result == null && getKey(current) == null) {
                        // values can be null, double-check if key is also null
                        current++;
                    } else {
                        current++;
                        break;
                    }
                }
                return (V) result;
            }
        };
    }

    @Override
    public Iterable<K> getKeys() {
        return this;
    }

    @Override
    public boolean isEmpty() {
        return this.size() == 0;
    }

    @Override
    public MapCursor<K, V> getEntries() {
        return new MapCursor<>() {
            int current = -1;

            @Override
            public boolean advance() {
                current++;
                if (current >= totalEntries) {
                    return false;
                } else {
                    while (EconomicMapImpl.this.getKey(current) == null) {
                        // Skip over null entries
                        current++;
                    }
                    return true;
                }
            }

            @SuppressWarnings("unchecked")
            @Override
            public K getKey() {
                return (K) EconomicMapImpl.this.getKey(current);
            }

            @SuppressWarnings("unchecked")
            @Override
            public V getValue() {
                return (V) EconomicMapImpl.this.getValue(current);
            }

            @Override
            public void remove() {
                if (hasHashArray()) {
                    EconomicMapImpl.this.findAndRemoveHash(EconomicMapImpl.this.getKey(current));
                }
                current = EconomicMapImpl.this.remove(current) - 1;
            }

            @SuppressWarnings("unchecked")
            @Override
            public V setValue(V newValue) {
                return (V) EconomicMapImpl.this.setValue(current, newValue);
            }
        };
    }

    @SuppressWarnings("unchecked")
    @Override
    public void replaceAll(BiFunction<? super K, ? super V, ? extends V> function) {
        for (int i = 0; i < totalEntries; i++) {
            Object entryKey = getKey(i);
            if (entryKey != null) {
                Object newValue = function.apply((K) entryKey, (V) getValue(i));
                setValue(i, newValue);
            }
        }
    }

    private Object getKey(int index) {
        return entries[index << 1];
    }

    private void setKey(int index, Object newValue) {
        entries[index << 1] = newValue;
    }

    private Object setValue(int index, Object newValue) {
        Object oldValue = getRawValue(index);
        if (oldValue instanceof CollisionLink collisionLink) {
            setRawValue(index, new CollisionLink(newValue, collisionLink.next));
            return collisionLink.value;
        } else {
            setRawValue(index, newValue);
            return oldValue;
        }
    }

    private void setRawValue(int index, Object newValue) {
        entries[(index << 1) + 1] = newValue;
    }

    private Object getRawValue(int index) {
        return entries[(index << 1) + 1];
    }

    private Object getValue(int index) {
        Object object = getRawValue(index);
        if (object instanceof CollisionLink collisionLink) {
            return collisionLink.value;
        }
        return object;
    }

    @Override
    public String toString() {
        return toString(size(), getEntries());
    }

    static <K, V> String toString(int size, MapCursor<K, V> cursor) {
        StringBuilder builder = new StringBuilder();
        builder.append("(size=").append(size).append(", {");
        String sep = "";
        int isSet = -1;
        while (cursor.advance()) {
            builder.append(sep);
            if (isSet == -1) {
                isSet = cursor.getValue() == SET_PRESENT ? 1 : 0;
            }
            if (isSet == 1) {
                builder.append(cursor.getKey());
            } else {
                builder.append("(").append(cursor.getKey()).append(",").append(cursor.getValue()).append(")");
            }
            sep = ",";
        }
        builder.append("})");
        return builder.toString();
    }

    private final class KeyIterator extends SparseMapIterator<K> {
        @SuppressWarnings("unchecked")
        @Override
        public K next() {
            if (current >= totalEntries) {
                throw new NoSuchElementException();
            }
            Object result;
            while ((result = getKey(current++)) == null) {
                // skip null entries
            }
            return (K) result;
        }

        private boolean traverses(EconomicMapImpl<?, ?> map) {
            return EconomicMapImpl.this == map;
        }
    }

    @Override
    public Iterator<K> iterator() {
        return new KeyIterator();
    }

    @Override
    public void removeAll(Iterator<K> iterator) {
        /*
         * An iterator returned by this set's own iterator() is drained through its remove(), which
         * keeps it valid across compaction. Any other iterator, including one of another set, is
         * consumed element by element as before.
         */
        if (iterator instanceof EconomicMapImpl<?, ?>.KeyIterator keys && keys.traverses(this)) {
            while (keys.hasNext()) {
                keys.next();
                keys.remove();
            }
        } else {
            EconomicSet.super.removeAll(iterator);
        }
    }

    @Override
    public boolean contains(K element) {
        return containsKey(element);
    }

    @SuppressWarnings("unchecked")
    @Override
    public boolean add(K element) {
        return putIfAbsent(element, (V) SET_PRESENT) == null;
    }

    @Override
    public void remove(K element) {
        removeKey(element);
    }

    @Override
    public Equivalence getEquivalenceStrategy() {
        if (strategy == null) {
            return Equivalence.IDENTITY;
        }
        return strategy;
    }
}
