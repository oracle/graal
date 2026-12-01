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
package com.oracle.svm.test.junit.hosted.objectfile;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.objectfile.BasicProgbitsSectionImpl;
import com.oracle.objectfile.LayoutDecision;
import com.oracle.objectfile.LayoutDecisionMap;
import com.oracle.objectfile.ObjectFile.Element;
import com.oracle.objectfile.ObjectFile.RelocationKind;
import com.oracle.objectfile.SymbolTable;
import com.oracle.objectfile.elf.ELFMachine;
import com.oracle.objectfile.elf.ELFObjectFile;
import com.oracle.objectfile.elf.ELFSymtab;

public class ELFRelocationSectionTest {
    private static final long R_X86_64_64 = 1;
    private static final long R_X86_64_PC32 = 2;
    private static final long R_X86_64_32 = 10;
    private static final int RELA_ENTRY_SIZE = 24;

    private record Relocation(long offset, long info, long addend) {
    }

    private final ELFObjectFile objectFile = new ELFObjectFile(4096, ELFMachine.X86_64);
    private final BasicProgbitsSectionImpl data = new BasicProgbitsSectionImpl(new byte[64]);

    public ELFRelocationSectionTest() {
        objectFile.newProgbitsSection(".data", 8, true, false, data);
        objectFile.createDefinedSymbol("a", data.getElement(), 0, 8, false, true, false);
        objectFile.createDefinedSymbol("b", data.getElement(), 8, 8, false, true, false);
    }

    @Test
    public void ascendingOffsetsAreWrittenInOrder() {
        data.markRelocationSite(0, RelocationKind.DIRECT_8, "a", 1);
        data.markRelocationSite(8, RelocationKind.PC_RELATIVE_4, "b", -4);
        data.markRelocationSite(16, RelocationKind.DIRECT_4, "a", 0);

        List<Relocation> written = write(".rela.data");
        Assert.assertEquals(List.of(relocation(0, "a", R_X86_64_64, 1), relocation(8, "b", R_X86_64_PC32, -4), relocation(16, "a", R_X86_64_32, 0)), written);
    }

    @Test
    public void outOfOrderOffsetsAreWrittenInAscendingOrder() {
        data.markRelocationSite(8, RelocationKind.DIRECT_8, "a", 1);
        data.markRelocationSite(24, RelocationKind.DIRECT_4, "a", 3);
        data.markRelocationSite(16, RelocationKind.PC_RELATIVE_4, "b", 4);
        data.markRelocationSite(0, RelocationKind.DIRECT_8, "b", 2);

        List<Relocation> written = write(".rela.data");
        Assert.assertEquals(List.of(relocation(0, "b", R_X86_64_64, 2), relocation(8, "a", R_X86_64_64, 1), relocation(16, "b", R_X86_64_PC32, 4), relocation(24, "a", R_X86_64_32, 3)),
                        written);
    }

    @Test
    public void firstRelocationAtAnOffsetIsKept() {
        data.markRelocationSite(16, RelocationKind.DIRECT_8, "a", 1);
        data.markRelocationSite(16, RelocationKind.DIRECT_4, "b", 2);
        data.markRelocationSite(8, RelocationKind.DIRECT_4, "a", 3);
        data.markRelocationSite(8, RelocationKind.DIRECT_8, "b", 4);
        data.markRelocationSite(24, RelocationKind.DIRECT_8, "a", 5);
        data.markRelocationSite(16, RelocationKind.PC_RELATIVE_4, "b", 6);

        List<Relocation> written = write(".rela.data");
        Assert.assertEquals(List.of(relocation(8, "a", R_X86_64_32, 3), relocation(16, "a", R_X86_64_64, 1), relocation(24, "a", R_X86_64_64, 5)), written);
    }

    @Test
    public void symbolsCanBeDefinedAfterRelocationsAreMarked() {
        data.markRelocationSite(8, RelocationKind.DIRECT_8, "a", 0);
        objectFile.createUndefinedSymbol("c", false);
        data.markRelocationSite(0, RelocationKind.DIRECT_8, "c", 0);

        List<Relocation> written = write(".rela.data");
        Assert.assertEquals(List.of(relocation(0, "c", R_X86_64_64, 0), relocation(8, "a", R_X86_64_64, 0)), written);
    }

    @Test
    public void relocationsMarkedWhileContentIsDecidedAreWritten() {
        BasicProgbitsSectionImpl debugInfo = new BasicProgbitsSectionImpl(new byte[64]) {
            @Override
            public byte[] getOrDecideContent(Map<Element, LayoutDecisionMap> alreadyDecided, byte[] contentHint) {
                markRelocationSite(8, RelocationKind.DIRECT_4, "b", 2);
                markRelocationSite(0, RelocationKind.DIRECT_8, "a", 1);
                return super.getOrDecideContent(alreadyDecided, contentHint);
            }
        };
        objectFile.newProgbitsSection(".debug_info", 1, false, false, debugInfo);
        debugInfo.getOrCreateRelocationElement(0);

        List<Relocation> written = write(".rela.debug_info");
        Assert.assertEquals(List.of(relocation(0, "a", R_X86_64_64, 1), relocation(8, "b", R_X86_64_32, 2)), written);
    }

    private List<Relocation> write(String relocationSectionName) {
        List<Element> elements = new ArrayList<>();
        ByteBuffer file = ByteBuffer.allocate(objectFile.bake(elements)).order(objectFile.getByteOrder());
        objectFile.writeBuffer(elements, file);
        LayoutDecisionMap decisions = objectFile.getDecisionsByElement().get(objectFile.elementForName(relocationSectionName));
        int start = (int) decisions.getDecidedValue(LayoutDecision.Kind.OFFSET);
        int size = (int) decisions.getDecidedValue(LayoutDecision.Kind.SIZE);
        Assert.assertEquals(0, size % RELA_ENTRY_SIZE);
        List<Relocation> relocations = new ArrayList<>();
        for (int position = start; position < start + size; position += RELA_ENTRY_SIZE) {
            relocations.add(new Relocation(file.getLong(position), file.getLong(position + 8), file.getLong(position + 16)));
        }
        return relocations;
    }

    private Relocation relocation(long offset, String symbolName, long type, long addend) {
        SymbolTable symtab = objectFile.getSymbolTable();
        long symbolIndex = ((ELFSymtab) symtab).indexOf(symtab.getSymbol(symbolName));
        return new Relocation(offset, (symbolIndex << 32) | type, addend);
    }
}
