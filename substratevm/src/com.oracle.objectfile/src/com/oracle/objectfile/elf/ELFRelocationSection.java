/*
 * Copyright (c) 2013, 2020, Oracle and/or its affiliates. All rights reserved.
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
import java.util.Comparator;
import java.util.EnumSet;
import java.util.Map;

import org.graalvm.collections.EconomicSet;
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

        // used by getWrittenSize
        EntryStruct() {
        }

        EntryStruct(long offset, long info, long addend) {
            this.offset = offset;
            this.info = info;
            if (withExplicitAddends) {
                this.addend = addend;
            }
        }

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

    private static final int INITIAL_RELOCS_CAPACITY = 16;

    private final boolean withExplicitAddends;
    private final ELFSection relocated;
    private final ELFSymtab syms;
    /*
     * The relocation records, in columnar form. A relocation section can hold millions
     * of records. Columnar storage uses a small fraction of the space that map nodes,
     * boxed primitives, and record-like objects would require. Records are kept sorted
     * by offset; for equal offsets only the first added record is kept.
     */
    private int count = 0;
    private long[] offsets = new long[INITIAL_RELOCS_CAPACITY];
    private long[] addends = new long[INITIAL_RELOCS_CAPACITY];
    private ELFSection[] sections;
    private ELFRelocationMethod[] methods = new ELFRelocationMethod[INITIAL_RELOCS_CAPACITY];
    private ELFSymtab.Entry[] symbols = new ELFSymtab.Entry[INITIAL_RELOCS_CAPACITY];
    /** True if the records are sorted by offset and have unique offsets. */
    private boolean sorted = true;

    ELFRelocationSection(ELFObjectFile owner, String name, ELFSection relocated, ELFSymtab syms, boolean withExplicitAddends) {
        owner.super(name, owner.getWordSizeInBytes(), withExplicitAddends ? SectionType.RELA : SectionType.REL, EnumSet.noneOf(ELFSectionFlag.class), -1);
        this.withExplicitAddends = withExplicitAddends;
        this.syms = syms;
        this.sections = syms != null && isDynamic() ? new ELFSection[INITIAL_RELOCS_CAPACITY] : null;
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
        if (count == offsets.length) {
            int newLength = count * 2;
            offsets = Arrays.copyOf(offsets, newLength);
            addends = Arrays.copyOf(addends, newLength);
            if (sections != null) {
                sections = Arrays.copyOf(sections, newLength);
            }
            methods = Arrays.copyOf(methods, newLength);
            symbols = Arrays.copyOf(symbols, newLength);
        }
        if (count > 0 && offset <= offsets[count - 1]) {
            sorted = false;
        }
        offsets[count] = offset;
        addends[count] = addend;
        if (sections != null) {
            sections[count] = s;
        }
        methods[count] = t;
        symbols[count] = sym;
        count++;
    }

    /** Returns the record indices ordered by offset, ties by index (i.e., a stable order). */
    private int[] sortedOrder() {
        int[] order = new int[count];
        long maxOffset = 0;
        for (int i = 0; i < count; i++) {
            maxOffset = Math.max(maxOffset, offsets[i]);
        }
        int indexBits = 64 - Long.numberOfLeadingZeros(Math.max(count - 1, 1));
        if (maxOffset >= 0 && 64 - Long.numberOfLeadingZeros(maxOffset) + indexBits < 63) {
            /* Pack offset and index into one long to sort primitives without boxing. */
            long[] keys = new long[count];
            for (int i = 0; i < count; i++) {
                keys[i] = (offsets[i] << indexBits) | i;
            }
            Arrays.sort(keys);
            long indexMask = (1L << indexBits) - 1;
            for (int k = 0; k < count; k++) {
                order[k] = (int) (keys[k] & indexMask);
            }
        } else {
            Integer[] boxed = new Integer[count];
            for (int i = 0; i < count; i++) {
                boxed[i] = i;
            }
            Arrays.sort(boxed, Comparator.comparingLong((Integer i) -> offsets[i]).thenComparingInt(i -> i));
            for (int k = 0; k < count; k++) {
                order[k] = boxed[k];
            }
        }
        return order;
    }

    /**
     * Sorts the records by offset (stable) and removes records whose offset was already used by an
     * earlier record, matching the semantics of a map keyed by offset with put-if-absent.
     */
    private void ensureSorted() {
        if (sorted) {
            return;
        }
        int[] order = sortedOrder();
        long[] newOffsets = new long[count];
        long[] newAddends = new long[count];
        ELFSection[] newSections = sections != null ? new ELFSection[count] : null;
        ELFRelocationMethod[] newMethods = new ELFRelocationMethod[count];
        ELFSymtab.Entry[] newSymbols = new ELFSymtab.Entry[count];
        int n = 0;
        for (int k = 0; k < count; k++) {
            int i = order[k];
            if (n > 0 && newOffsets[n - 1] == offsets[i]) {
                continue;
            }
            newOffsets[n] = offsets[i];
            newAddends[n] = addends[i];
            if (newSections != null) {
                newSections[n] = sections[i];
            }
            newMethods[n] = methods[i];
            newSymbols[n] = symbols[i];
            n++;
        }
        offsets = newOffsets;
        addends = newAddends;
        sections = newSections;
        methods = newMethods;
        symbols = newSymbols;
        count = n;
        sorted = true;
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
        }

        if (isDynamic()) {
            EconomicSet<ELFSection> referenced = EconomicSet.create();
            for (int i = 0; i < count; i++) {
                referenced.add(sections[i]);
            }
            for (ELFSection es : referenced) {
                deps.add(BuildDependency.createOrGet(ourContent, decisions.get(es).getDecision(LayoutDecision.Kind.VADDR)));
            }
        }

        return deps;
    }

    @Override
    public byte[] getOrDecideContent(Map<Element, LayoutDecisionMap> alreadyDecided, byte[] contentHint) {
        /* We blat out our list of relocation records. */
        ensureSorted();
        OutputAssembler oa = AssemblyBuffer.createOutputAssembler(ByteBuffer.allocate(count * new EntryStruct().getWrittenSize()).order(getOwner().getByteOrder()));
        for (int i = 0; i < count; i++) {
            long offset = !isDynamic() ? offsets[i] : (int) alreadyDecided.get(sections[i]).getDecidedValue(LayoutDecision.Kind.VADDR) + offsets[i];
            long info;
            int symIndex = syms.indexOf(symbols[i]);
            assert symIndex >= 0 : "symbol not found";
            switch (getOwner().getFileClass()) {
                case ELFCLASS32:
                    info = ((symIndex << 8) & 0xffffffffL) + (methods[i].toLong() & 0xffL);
                    break;
                case ELFCLASS64:
                    info = (((long) symIndex) << 32) + (methods[i].toLong() & 0xffffffffL);
                    break;
                default:
                    throw new RuntimeException(getOwner().getFileClass().toString());
            }
            new EntryStruct(offset, info, addends[i]).write(oa);
        }
        ByteBuffer buffer = oa.getBuffer();
        assert !buffer.hasRemaining();
        return buffer.array();
    }

    @Override
    public int getOrDecideOffset(Map<Element, LayoutDecisionMap> alreadyDecided, int offsetHint) {
        return ObjectFile.defaultGetOrDecideOffset(alreadyDecided, this, offsetHint);
    }

    @Override
    public int getOrDecideSize(Map<Element, LayoutDecisionMap> alreadyDecided, int sizeHint) {
        ensureSorted();
        return count * (new EntryStruct().getWrittenSize());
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
