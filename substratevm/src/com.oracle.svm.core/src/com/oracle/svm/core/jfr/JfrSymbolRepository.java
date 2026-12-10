/*
 * Copyright (c) 2019, 2021, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.jfr;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import com.oracle.svm.guest.staging.core.headers.LibC;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.word.Pointer;
import org.graalvm.word.PointerBase;
import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.c.struct.RawField;
import org.graalvm.nativeimage.c.struct.RawStructure;
import org.graalvm.nativeimage.c.struct.SizeOf;
import org.graalvm.word.UnsignedWord;

import org.graalvm.word.impl.Word;

import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.core.collections.AbstractUninterruptibleHashtable;
import com.oracle.svm.core.collections.UninterruptibleEntry;
import com.oracle.svm.guest.staging.core.heap.Heap;
import com.oracle.svm.core.jdk.UninterruptibleUtils;
import com.oracle.svm.core.jdk.UninterruptibleUtils.CharReplacer;
import com.oracle.svm.core.jdk.UninterruptibleUtils.ReplaceDotWithSlash;
import com.oracle.svm.core.jfr.traceid.JfrEpoch;
import com.oracle.svm.guest.staging.core.locks.VMMutex;
import com.oracle.svm.guest.staging.core.memory.NullableNativeMemory;
import com.oracle.svm.guest.staging.core.nmt.NmtCategory;

import jdk.graal.compiler.core.common.SuppressFBWarnings;

/**
 * In Native Image, we use {@link java.lang.String} objects that live in the image heap as symbols.
 */
public class JfrSymbolRepository implements JfrRepository {
    private final VMMutex mutex;
    private final JfrSymbolEpochData epochData0;
    private final JfrSymbolEpochData epochData1;
    private final CharReplacer dotWithSlash;
    private static final int STACK_STRING_BUFFER_SIZE = 256;

    @Platforms(Platform.HOSTED_ONLY.class)
    public JfrSymbolRepository() {
        this.mutex = new VMMutex("jfrSymbolRepository");
        this.epochData0 = new JfrSymbolEpochData();
        this.epochData1 = new JfrSymbolEpochData();
        this.dotWithSlash = new ReplaceDotWithSlash();
    }

    public void teardown() {
        epochData0.teardown();
        epochData1.teardown();
    }

    public void reset() {
        epochData0.clear(false);
        epochData1.clear(false);
    }

    @Uninterruptible(reason = "Result is only valid until epoch changes.", callerMustBe = true)
    public long getSymbolId(String imageHeapString, boolean previousEpoch) {
        return getSymbolId(imageHeapString, previousEpoch, false);
    }

    @Uninterruptible(reason = "Locking without transition and result is only valid until epoch changes.", callerMustBe = true)
    public long getSymbolId(String imageHeapString, boolean previousEpoch, boolean replaceDotWithSlash) {
        if (imageHeapString == null) {
            return 0;
        }

        assert Heap.getHeap().isInImageHeap(imageHeapString);
        int encodedLength = UninterruptibleUtils.String.utf8Length(imageHeapString, replaceDotWithSlash ? dotWithSlash : null);
        if (encodedLength <= STACK_STRING_BUFFER_SIZE) {
            Pointer buffer = StackValue.get(STACK_STRING_BUFFER_SIZE);
            UninterruptibleUtils.String.toUTF8(imageHeapString, imageHeapString.length(), buffer, buffer.add(encodedLength), replaceDotWithSlash ? dotWithSlash : null);
            return getSymbolIdFromTemporaryBuffer(buffer, Word.unsigned(encodedLength), previousEpoch);
        }

        Pointer buffer = NullableNativeMemory.malloc(encodedLength, NmtCategory.JFR);
        if (buffer.isNull()) {
            return 0;
        }
        UninterruptibleUtils.String.toUTF8(imageHeapString, imageHeapString.length(), buffer, buffer.add(encodedLength), replaceDotWithSlash ? dotWithSlash : null);

        return getSymbolId(buffer, Word.unsigned(encodedLength), previousEpoch);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static int computeHash(Pointer buffer, UnsignedWord length) {
        int hash = 0;
        for (int i = 0; length.aboveThan(i); i++) {
            hash = 31 * hash + buffer.readByte(i);
        }
        return hash;
    }

    /**
     * Gets the symbol id for a UTF-8 byte sequence that lives in the C heap. If an identical symbol
     * is already present, this method frees {@code buffer}; otherwise the repository takes
     * ownership of it.
     */
    @Uninterruptible(reason = "Locking without transition and result is only valid until epoch changes.", callerMustBe = true)
    public long getSymbolId(Pointer buffer, UnsignedWord length, boolean previousEpoch) {
        assert buffer.isNonNull();
        JfrSymbol symbol = StackValue.get(JfrSymbol.class);
        initializeSymbol(symbol, buffer, length);

        /*
         * Get an existing entry from the hashtable or insert a new entry. This needs to be atomic
         * to avoid races as this method can be executed by multiple threads concurrently. For every
         * inserted entry, a unique id is generated that is then used as the JFR trace id.
         */
        mutex.lockNoTransition();
        try {
            JfrSymbolEpochData epochData = getEpochData(previousEpoch);
            JfrSymbol existingEntry = (JfrSymbol) epochData.table.get(symbol);
            if (existingEntry.isNonNull()) {
                NullableNativeMemory.free(symbol.getUtf8());
                return existingEntry.getId();
            }

            return addNewSymbol(epochData, symbol);
        } finally {
            mutex.unlock();
        }
    }

    @Uninterruptible(reason = "Locking without transition and result is only valid until epoch changes.", callerMustBe = true)
    private long getSymbolIdFromTemporaryBuffer(Pointer buffer, UnsignedWord length, boolean previousEpoch) {
        assert buffer.isNonNull();
        JfrSymbol symbol = StackValue.get(JfrSymbol.class);
        initializeSymbol(symbol, buffer, length);

        mutex.lockNoTransition();
        try {
            JfrSymbolEpochData epochData = getEpochData(previousEpoch);
            JfrSymbol existingEntry = (JfrSymbol) epochData.table.get(symbol);
            if (existingEntry.isNonNull()) {
                return existingEntry.getId();
            }

            Pointer nativeBuffer = NullableNativeMemory.malloc(length, NmtCategory.JFR);
            if (nativeBuffer.isNull()) {
                return 0L;
            }
            LibC.memcpy(nativeBuffer, buffer, length);
            symbol.setUtf8(nativeBuffer);
            return addNewSymbol(epochData, symbol);
        } finally {
            mutex.unlock();
        }
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static void initializeSymbol(JfrSymbol symbol, Pointer buffer, UnsignedWord length) {
        symbol.setUtf8(buffer);
        symbol.setLength(length);
        symbol.setHash(computeHash(buffer, length));
    }

    @Uninterruptible(reason = "Locking without transition requires that the whole critical section is uninterruptible.")
    private static long addNewSymbol(JfrSymbolEpochData epochData, JfrSymbol symbol) {
        JfrSymbol newEntry = (JfrSymbol) epochData.table.putNew(symbol);
        if (newEntry.isNull()) {
            NullableNativeMemory.free(symbol.getUtf8());
            return 0L;
        }

        /* New entry, so serialize it to the buffer. */
        if (epochData.buffer.isNull()) {
            epochData.buffer = JfrBufferAccess.allocate(JfrBufferType.C_HEAP);
        }

        JfrNativeEventWriterData data = StackValue.get(JfrNativeEventWriterData.class);
        JfrNativeEventWriterDataAccess.initialize(data, epochData.buffer);

        JfrNativeEventWriter.putLong(data, newEntry.getId());
        JfrNativeEventWriter.putString(data, newEntry.getUtf8(), (int) newEntry.getLength().rawValue());
        if (!JfrNativeEventWriter.commit(data)) {
            epochData.table.remove(symbol);
            return 0L;
        }

        epochData.unflushedEntries++;
        /* The buffer may have been replaced with a new one. */
        epochData.buffer = data.getJfrBuffer();
        return newEntry.getId();
    }

    @Override
    @Uninterruptible(reason = "Locking without transition requires that the whole critical section is uninterruptible.")
    public int write(JfrChunkWriter writer, boolean flushpoint) {
        mutex.lockNoTransition();
        try {
            JfrSymbolEpochData epochData = getEpochData(!flushpoint);
            int count = epochData.unflushedEntries;
            if (count != 0) {
                writer.writeCompressedLong(JfrType.Symbol.getId());
                writer.writeCompressedLong(count);
                writer.write(epochData.buffer);
            }
            epochData.clear(flushpoint);
            return count == 0 ? EMPTY : NON_EMPTY;
        } finally {
            mutex.unlock();
        }
    }

    @Uninterruptible(reason = "Result is only valid until epoch changes.", callerMustBe = true)
    private JfrSymbolEpochData getEpochData(boolean previousEpoch) {
        boolean epoch = previousEpoch ? JfrEpoch.getInstance().previousEpoch() : JfrEpoch.getInstance().currentEpoch();
        return epoch ? epochData0 : epochData1;
    }

    @RawStructure
    private interface JfrSymbol extends UninterruptibleEntry {
        @RawField
        long getId();

        @RawField
        void setId(long value);

        @RawField
        void setLength(UnsignedWord value);

        @RawField
        UnsignedWord getLength();

        @RawField
        void setUtf8(PointerBase value);

        @RawField
        Pointer getUtf8();
    }

    private static class JfrSymbolHashtable extends AbstractUninterruptibleHashtable {
        private static long nextId;

        @Platforms(Platform.HOSTED_ONLY.class)
        JfrSymbolHashtable() {
            super(NmtCategory.JFR);
        }

        @Override
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        protected JfrSymbol[] createTable(int size) {
            return new JfrSymbol[size];
        }

        @Override
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        public JfrSymbol[] getTable() {
            return (JfrSymbol[]) super.getTable();
        }

        @SuppressFBWarnings(value = "ES_COMPARING_STRINGS_WITH_EQ", justification = "image heap pointer comparison")
        @Override
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        protected boolean isEqual(UninterruptibleEntry v0, UninterruptibleEntry v1) {
            JfrSymbol a = (JfrSymbol) v0;
            JfrSymbol b = (JfrSymbol) v1;
            return a.getLength().equal(b.getLength()) && LibC.memcmp(a.getUtf8(), b.getUtf8(), a.getLength()) == 0;
        }

        @Override
        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        protected UninterruptibleEntry copyToHeap(UninterruptibleEntry symbolOnStack) {
            JfrSymbol result = (JfrSymbol) copyToHeap(symbolOnStack, SizeOf.unsigned(JfrSymbol.class));
            if (result.isNonNull()) {
                result.setId(++nextId);
            }
            return result;
        }

        @Override
        @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
        protected void free(UninterruptibleEntry entry) {
            JfrSymbol symbol = (JfrSymbol) entry;
            /* The base method will free only the entry itself, not actual utf8 data. */
            NullableNativeMemory.free(symbol.getUtf8());
            super.free(entry);
        }
    }

    private static class JfrSymbolEpochData {
        private final JfrSymbolHashtable table;
        private int unflushedEntries;
        private JfrBuffer buffer;

        @Platforms(Platform.HOSTED_ONLY.class)
        JfrSymbolEpochData() {
            this.table = new JfrSymbolHashtable();
            this.unflushedEntries = 0;
        }

        @Uninterruptible(reason = "May write current epoch data.")
        void clear(boolean flushpoint) {
            if (!flushpoint) {
                table.clear();
            }
            unflushedEntries = 0;
            JfrBufferAccess.reinitialize(buffer);
        }

        void teardown() {
            table.teardown();
            unflushedEntries = 0;
            JfrBufferAccess.free(buffer);
            buffer = Word.nullPointer();
        }
    }
}
