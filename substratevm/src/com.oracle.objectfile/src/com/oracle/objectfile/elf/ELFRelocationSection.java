/*
 * Copyright (c) 2013, 2026, Oracle and/or its affiliates. All rights reserved.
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

package com.oracle.objectfile.elf;

import static java.lang.Math.toIntExact;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;

import com.oracle.objectfile.BuildDependency;
import com.oracle.objectfile.ElementImpl;
import com.oracle.objectfile.LayoutDecision;
import com.oracle.objectfile.LayoutDecisionMap;
import com.oracle.objectfile.ObjectFile;
import com.oracle.objectfile.ObjectFile.Element;
import com.oracle.objectfile.ObjectFile.RelocationMethod;
import com.oracle.objectfile.elf.ELFObjectFile.ELFSection;
import com.oracle.objectfile.elf.ELFObjectFile.ELFSectionFlag;
import com.oracle.objectfile.elf.ELFObjectFile.SectionType;
import com.oracle.objectfile.io.AssemblyBuffer;
import com.oracle.objectfile.io.OutputAssembler;
import org.graalvm.collections.EconomicSet;

public class ELFRelocationSection extends ELFSection {

    @Override
    public ElementImpl getImpl() {
        return this;
    }

    /* Mirrors the on-disk representation of an ELF relocation record */
    class EntryStruct {

        long offset; // location at which the relocation should be applied
        long info; // relocation type and symbol index
        long addend; // we only use this if we're a rela section, i.e. if withExplicitAddends

        void write(OutputAssembler oa) {
            switch (getOwner().getFileClass()) {
                case ELFCLASS32:
                    oa.write4Byte(toIntExact(offset));
                    oa.write4Byte(toIntExact(info));
                    if (withExplicitAddends) {
                        oa.write4Byte(toIntExact(addend));
                    }
                    break;
                case ELFCLASS64:
                    oa.write8Byte(offset);
                    oa.write8Byte(info);
                    if (withExplicitAddends) {
                        oa.write8Byte(addend);
                    }
                    break;
                default:
                    throw new RuntimeException(getOwner().getFileClass().toString());
            }
        }

        int getWrittenSize() {
            ByteBuffer bb = ByteBuffer.allocate(24);
            write(AssemblyBuffer.createOutputAssembler(bb));
            return bb.position();
        }
    }

    interface ELFRelocationMethod extends RelocationMethod {

        /*
         * For now, ELF relocations are always using explicit addends. This can change in the
         * future.
         */

        default boolean canUseImplicitAddend() {
            return false;
        }

        default boolean canUseExplicitAddend() {
            return true;
        }

        long toLong();
    }

    /**
     * Append-only storage for relocation records in fixed-size chunks of parallel arrays, so that
     * no object is allocated per record and a full chunk is never copied. A record is a key
     * {@code (offset << 32) | type}, an addend and a symbol.
     */
    private static final class RecordStore {
        private static final int CHUNK_SHIFT = 12;
        private static final int CHUNK_SIZE = 1 << CHUNK_SHIFT;
        private static final int CHUNK_MASK = CHUNK_SIZE - 1;

        private long[][] keys = new long[0][];
        private long[][] addends = new long[0][];
        private ELFSymtab.Entry[][] symbols = new ELFSymtab.Entry[0][];
        private int size;

        int size() {
            return size;
        }

        void add(long key, long addend, ELFSymtab.Entry symbol) {
            int index = size;
            if (index == Integer.MAX_VALUE) {
                throw new IllegalStateException("Too many relocation records");
            }
            int chunk = index >>> CHUNK_SHIFT;
            if (chunk == keys.length) {
                int newLength = Math.max(4, keys.length * 2);
                keys = Arrays.copyOf(keys, newLength);
                addends = Arrays.copyOf(addends, newLength);
                symbols = Arrays.copyOf(symbols, newLength);
            }
            if (keys[chunk] == null) {
                keys[chunk] = new long[CHUNK_SIZE];
                addends[chunk] = new long[CHUNK_SIZE];
                symbols[chunk] = new ELFSymtab.Entry[CHUNK_SIZE];
            }
            int slot = index & CHUNK_MASK;
            keys[chunk][slot] = key;
            addends[chunk][slot] = addend;
            symbols[chunk][slot] = symbol;
            size = index + 1;
        }

        long key(int index) {
            return keys[index >>> CHUNK_SHIFT][index & CHUNK_MASK];
        }

        long addend(int index) {
            return addends[index >>> CHUNK_SHIFT][index & CHUNK_MASK];
        }

        ELFSymtab.Entry symbol(int index) {
            return symbols[index >>> CHUNK_SHIFT][index & CHUNK_MASK];
        }

        /** Binary search; only valid if the offsets of this store are strictly ascending. */
        boolean containsOffset(long offset) {
            int low = 0;
            int high = size - 1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                long midOffset = keyOffset(key(mid));
                if (midOffset < offset) {
                    low = mid + 1;
                } else if (midOffset > offset) {
                    high = mid - 1;
                } else {
                    return true;
                }
            }
            return false;
        }
    }

    private static long keyOffset(long key) {
        return key >>> 32;
    }

    private static long keyType(long key) {
        return key & 0xffffffffL;
    }

    private final boolean withExplicitAddends;
    private final ELFSection relocated;
    private final ELFSymtab syms;

    /*
     * Relocation records, emitted in ascending offset order; for a repeated offset the first record
     * wins. Records whose offset is above every earlier offset go to main, which therefore stays
     * sorted. Records below main's last offset go to late, in arrival order, until freeze() replaces
     * late by its sorted records minus the repeated ones, when the size or the content of this
     * section is first requested. A record at main's last offset is a repeat and is dropped at once.
     */
    private final RecordStore main = new RecordStore();
    private RecordStore late = new RecordStore();
    private long mainLastOffset = -1;
    private boolean frozen;

    ELFRelocationSection(ELFObjectFile owner, String name, ELFSection relocated, ELFSymtab syms, boolean withExplicitAddends) {
        owner.super(name, owner.getWordSizeInBytes(), withExplicitAddends ? SectionType.RELA : SectionType.REL, EnumSet.noneOf(ELFSectionFlag.class), -1);
        this.withExplicitAddends = withExplicitAddends;
        this.syms = syms;
        this.relocated = relocated; // may be null for rel(a?).dyn
        if (relocated == null) {
            assert syms == null || syms.isDynamic();
            flags.add(ELFSectionFlag.ALLOC); // rel.dyn sections are allocated
        } else {
            assert name.equals((withExplicitAddends ? ".rela" : ".rel") + relocated.getName());
        }
    }

    void addEntry(ELFSection s, long offset, ELFRelocationMethod t, ELFSymtab.Entry sym, long addend) {
        if (ELFObjectFile.useExplicitAddend(addend)) {
            if (!t.canUseExplicitAddend()) {
                throw new IllegalArgumentException("Cannot use relocation method " + t + " with explicit addends");
            }
            if (!withExplicitAddends) {
                throw new IllegalStateException("Cannot create relocation with addend in .rel section");
            }
        } else {
            // use implicit addend
            if (!t.canUseImplicitAddend()) {
                throw new IllegalArgumentException("Cannot use relocation method " + t + " with implicit addends");
            }
            if (withExplicitAddends) {
                throw new IllegalStateException("Cannot create relocation without addend in .rela section");
            }
        }
        /* Records do not store the section: it is always the one we relocate. */
        assert s == relocated : "relocation for section " + s.getName() + " added to " + getName();
        if (frozen) {
            throw new IllegalStateException("Relocation added to " + getName() + " after its size or content was decided");
        }
        if (offset < 0 || offset > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Relocation offset out of range: " + offset);
        }
        /* Only the low 32 bits of the type are ever written (see getOrDecideContent). */
        long key = (offset << 32) | (t.toLong() & 0xffffffffL);
        if (offset > mainLastOffset) {
            main.add(key, addend, sym);
            mainLastOffset = offset;
        } else if (offset < mainLastOffset) {
            late.add(key, addend, sym);
        }
        /* else: same offset as the last record of main, which came first and wins. */
    }

    /**
     * Replaces late by its records in ascending offset order, keeping for each offset only the
     * first record, and none if main has a record at that offset: main's record was added earlier,
     * because late only receives offsets below an offset that main already holds. The records that
     * are not emitted become garbage. If this fails, the table is left as it was.
     */
    private void freeze() {
        if (frozen) {
            return;
        }
        int lateSize = late.size();
        if (lateSize == 0) {
            frozen = true;
            return;
        }
        long[] order = new long[lateSize];
        for (int i = 0; i < lateSize; i++) {
            order[i] = (keyOffset(late.key(i)) << 32) | i;
        }
        Arrays.sort(order);
        RecordStore sorted = new RecordStore();
        long previousOffset = -1;
        for (long sortKey : order) {
            long offset = sortKey >>> 32;
            if (offset == previousOffset) {
                continue;
            }
            previousOffset = offset;
            if (!main.containsOffset(offset)) {
                int index = (int) sortKey;
                sorted.add(late.key(index), late.addend(index), late.symbol(index));
            }
        }
        late = sorted;
        frozen = true;
    }

    private int recordCount() {
        freeze();
        return Math.addExact(main.size(), late.size());
    }

    public boolean isDynamic() {
        return syms.isDynamic();
    }

    @Override
    public ELFSection getLinkedSection() {
        return syms; // as per ELF spec
    }

    @Override
    public long getLinkedInfo() {
        return (relocated == null) ? 0 : getOwner().getIndexForSection(relocated); // ELF spec'd
    }

    @Override
    public int getEntrySize() {
        return (new EntryStruct()).getWrittenSize();
    }

    @Override
    public Iterable<BuildDependency> getDependencies(Map<Element, LayoutDecisionMap> decisions) {
        /* We use minimal deps because our size doesn't depend on our bytewise content. */
        EconomicSet<BuildDependency> deps = ObjectFile.minimalDependencies(decisions, this);
        /*
         * Our content depends on the content of our symtab. WHY? it's only the abstract content,
         * not the physical content. Try removing this one.
         */
        LayoutDecision ourContent = decisions.get(this).getDecision(LayoutDecision.Kind.CONTENT);
        // LayoutDecision symtabContent =
        // decisions.get(syms).getDecision(LayoutProperty.Kind.CONTENT);
        // deps.add(BuildDependency.createOrGet(ourContent, symtabContent));
        /* If we're dynamic, it also depends on the vaddr of all referenced sections. */

        // our content depends on the content of the section being relocated
        // (because entries only get registered during generation)
        if (relocated != null) {
            LayoutDecision relocatedSectionContent = decisions.get(relocated).getDecision(LayoutDecision.Kind.CONTENT);
            deps.add(BuildDependency.createOrGet(ourContent,
                            relocatedSectionContent));
            // so does our size: the first size request fixes the set of records (see freeze)
            deps.add(BuildDependency.createOrGet(decisions.get(this).getDecision(LayoutDecision.Kind.SIZE), relocatedSectionContent));
        }

        if (isDynamic() && relocated != null && (main.size() != 0 || late.size() != 0)) {
            deps.add(BuildDependency.createOrGet(ourContent, decisions.get(relocated).getDecision(LayoutDecision.Kind.VADDR)));
        }

        return deps;
    }

    @Override
    public byte[] getOrDecideContent(Map<Element, LayoutDecisionMap> alreadyDecided, byte[] contentHint) {
        /* We blat out our list of relocation records. */
        int count = recordCount();
        byte[] content = new byte[Math.multiplyExact(count, new EntryStruct().getWrittenSize())];
        OutputAssembler oa = AssemblyBuffer.createOutputAssembler(ByteBuffer.wrap(content).order(getOwner().getByteOrder()));
        long offsetBase = 0;
        if (count > 0 && isDynamic()) {
            offsetBase = (int) alreadyDecided.get(relocated).getDecidedValue(LayoutDecision.Kind.VADDR);
        }
        EntryStruct record = new EntryStruct();
        int mainSize = main.size();
        int lateSize = late.size();
        int mainIndex = 0;
        int lateIndex = 0;
        while (mainIndex < mainSize || lateIndex < lateSize) {
            /* Both stores are ascending and their offsets are distinct. */
            RecordStore store;
            int index;
            if (lateIndex == lateSize || (mainIndex < mainSize && main.key(mainIndex) < late.key(lateIndex))) {
                store = main;
                index = mainIndex++;
            } else {
                store = late;
                index = lateIndex++;
            }
            long key = store.key(index);
            int symIndex = syms.indexOf(store.symbol(index));
            assert symIndex >= 0 : "symbol not found";
            switch (getOwner().getFileClass()) {
                case ELFCLASS32:
                    record.info = ((symIndex << 8) & 0xffffffffL) + (keyType(key) & 0xffL);
                    break;
                case ELFCLASS64:
                    record.info = (((long) symIndex) << 32) + keyType(key);
                    break;
                default:
                    throw new RuntimeException(getOwner().getFileClass().toString());
            }
            record.offset = offsetBase + keyOffset(key);
            record.addend = store.addend(index);
            record.write(oa);
        }
        if (oa.pos() != content.length) {
            /* The assembler would have moved to a new array if we had written past the end. */
            throw new IllegalStateException("Wrote " + oa.pos() + " bytes of relocations into " + content.length + " for " + getName());
        }
        /* Unlike AssemblyBuffer.getBlob(), this does not copy the encoded records. */
        return content;
    }

    @Override
    public int getOrDecideOffset(Map<Element, LayoutDecisionMap> alreadyDecided, int offsetHint) {
        return ObjectFile.defaultGetOrDecideOffset(alreadyDecided, this, offsetHint);
    }

    @Override
    public int getOrDecideSize(Map<Element, LayoutDecisionMap> alreadyDecided, int sizeHint) {
        return Math.multiplyExact(recordCount(), new EntryStruct().getWrittenSize());
    }

    @Override
    public int getOrDecideVaddr(Map<Element, LayoutDecisionMap> alreadyDecided, int vaddrHint) {
        return ObjectFile.defaultGetOrDecideVaddr(alreadyDecided, this, vaddrHint);
    }

    @Override
    public LayoutDecisionMap getDecisions(LayoutDecisionMap copyingIn) {
        return ObjectFile.defaultDecisions(this, copyingIn);
    }
}
