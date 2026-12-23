/*
 * Copyright (c) 2015, 2023, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.guest.staging.core.code;

import org.graalvm.nativeimage.c.function.CodePointer;
import org.graalvm.nativeimage.c.struct.RawField;
import org.graalvm.nativeimage.c.struct.RawFieldOffset;
import org.graalvm.nativeimage.c.struct.RawStructure;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.guest.staging.core.c.NonmovableArray;
import com.oracle.svm.guest.staging.core.c.NonmovableObjectArray;
import com.oracle.svm.guest.staging.core.heap.RuntimeCodeInfoGCSupport;
import com.oracle.svm.shared.util.DuplicatedInNativeCode;
import com.oracle.svm.shared.util.VMError;

/**
 * The internal state of a {@link CodeInfo} object. This separate interface groups the internal
 * fields of a code info. Only the methods on {@code CodeInfoAccess} and
 * {@code UntetheredCodeInfoAccess} should be used for accessing {@link CodeInfo} data.
 * <p>
 * The interface is public while it still has callers outside this package. Once those callers
 * move into this guest package or stop referring to this interface directly, make it package-private
 * again.
 * <p>
 * As {@link CodeInfo} objects have a complicated life-cycle that also involves the GC, it is
 * crucial that all places that access or use this data observe the following rules:
 * <ul>
 * <li>{@link CodeInfo} objects use native memory and store references to Java heap objects in that
 * native-memory. The VM must notify the GC about all Java heap references (see
 * {@link RuntimeCodeInfoGCSupport}) so that the GC can update the references when it moves objects.
 * Once the VM notified the GC about a Java heap reference in native memory, the VM must no longer
 * overwrite, null-out, or free that memory (only the GC is allowed to do that during code unloading
 * at a safepoint).</li>
 * <li><b>NEVER</b> do a direct cast from {@link UntetheredCodeInfo} or {@link CodeInfo} to
 * {@link CodeInfoImpl}. For more details, refer to the {@code CodeInfoAccess} documentation.</li>
 * </ul>
 */
@RawStructure
public interface CodeInfoImpl extends CodeInfo {
    int FIRST_STRONGLY_REFERENCED_OBJFIELD = 0;

    /**
     * Index of element in {@link #getObjectFields}: Once the tether object is no longer referenced
     * from anywhere else, the memory of this {@link CodeInfoImpl} will be released during garbage
     * collection. Note that the object is not pinned, so this field must not be accessed during
     * garbage collection.
     */
    @DuplicatedInNativeCode //
    int TETHER_OBJFIELD = FIRST_STRONGLY_REFERENCED_OBJFIELD;

    /**
     * Index of element of type {@link String} in {@link #getObjectFields}: the
     * name of the {@code InstalledCode}. Stored here so it remains
     * available even after the code is no longer available. Note that the String is not pinned, so
     * this field must not be accessed during garbage collection.
     */
    @DuplicatedInNativeCode //
    int NAME_OBJFIELD = TETHER_OBJFIELD + 1;

    @DuplicatedInNativeCode //
    int FIRST_WEAKLY_REFERENCED_OBJFIELD = NAME_OBJFIELD + 1;

    /**
     * Index of element of type {@code SubstrateInstalledCode} in {@link #getObjectFields}: The
     * handle to the compiled code for the outside world. We only have a weak reference to it, to
     * avoid keeping code alive. Note that both the InstalledCode and the weak reference are not
     * pinned, so this field must not be accessed during garbage collection.
     */
    int INSTALLEDCODE_OBJFIELD = FIRST_WEAKLY_REFERENCED_OBJFIELD;

    /** The size of the array in {@link #getObjectFields}. */
    int OBJFIELDS_COUNT = INSTALLEDCODE_OBJFIELD + 1;

    int STRONGLY_REFERENCED_OBJFIELD_COUNT = FIRST_WEAKLY_REFERENCED_OBJFIELD - FIRST_STRONGLY_REFERENCED_OBJFIELD;
    int WEAKLY_REFERENCED_OBJFIELD_COUNT = OBJFIELDS_COUNT - FIRST_WEAKLY_REFERENCED_OBJFIELD;

    /**
     * Strong references to the object "fields" of this structure, managed as an array for
     * simplicity.
     *
     * @see #NAME_OBJFIELD
     * @see #OBJFIELDS_COUNT
     */
    @RawField
    void setObjectFields(NonmovableObjectArray<Object> fields);

    /** @see #setObjectFields */
    @RawField
    NonmovableObjectArray<Object> getObjectFields();

    @RawField
    int getTier();

    @RawField
    void setTier(int tier);

    /** The address of the first instruction of this compiled code. */
    @RawField
    CodePointer getCodeStart();

    @RawField
    void setCodeStart(CodePointer codeStart);

    @RawField
    UnsignedWord getCodeEntryPointOffset();

    /** The size of the instructions of this compiled code. */
    @RawField
    UnsignedWord getCodeSize();

    /** The offset of this compiled code's data section from {@link #getCodeStart}. */
    @RawField
    UnsignedWord getDataOffset();

    /** The size of this compiled code's data section at {@link #getDataOffset}. */
    @RawField
    UnsignedWord getDataSize();

    /**
     * The sum of the {@linkplain #getCodeSize size of the instructions}, the
     * {@linkplain #getDataOffset size of the padding to the beginning of the data section}, and the
     * {@linkplain #getDataSize size of the data section}.
     */
    @RawField
    UnsignedWord getCodeAndDataMemorySize();

    @RawField
    NonmovableArray<Byte> getStackReferenceMapEncoding();

    @RawField
    void setStackReferenceMapEncoding(NonmovableArray<Byte> referenceMapEncoding);

    @RawField
    void setCodeSize(UnsignedWord codeSize);

    @RawField
    void setCodeEntryPointOffset(UnsignedWord offset);

    @RawField
    void setDataOffset(UnsignedWord dataOffset);

    @RawField
    void setDataSize(UnsignedWord dataSize);

    @RawField
    void setCodeAndDataMemorySize(UnsignedWord codeAndDataMemorySize);

    /**
     * The sizes that {@code RuntimeCodeInfoMemory} currently includes in its counters for this
     * code info. The sizes of a runtime-compiled code info are only known after it was added to
     * {@code RuntimeCodeInfoMemory}, so the counters must subtract exactly what they added.
     */
    @RawField
    UnsignedWord getAccountedCodeSize();

    @RawField
    void setAccountedCodeSize(UnsignedWord size);

    @RawField
    UnsignedWord getAccountedCodeAndDataMemorySize();

    @RawField
    void setAccountedCodeAndDataMemorySize(UnsignedWord size);

    @RawField
    UnsignedWord getAccountedNativeMetadataSize();

    @RawField
    void setAccountedNativeMetadataSize(UnsignedWord size);

    @RawField
    void setRelativeIPOffset(UnsignedWord offset);

    /**
     * An offset that enables us to store code in different memory regions while keeping the code
     * info encoding as if it were part of a single continuous memory region.
     * Code compression uses this offset to share a code info encoding between a {@link CodeInfo}
     * for non-compressed AOT-compiled code and one for decompressed AOT-compiled code.
     */
    @RawField
    UnsignedWord getRelativeIPOffset();

    @RawField
    NonmovableArray<Byte> getCodeInfoIndex();

    @RawField
    void setCodeInfoIndex(NonmovableArray<Byte> codeInfoIndex);

    @RawField
    NonmovableArray<Byte> getCodeInfoEncodings();

    @RawField
    void setCodeInfoEncodings(NonmovableArray<Byte> codeInfoEncodings);

    @RawField
    int getCodeInfoIndexEntriesPerBlock();

    @RawField
    void setCodeInfoIndexEntriesPerBlock(int entriesPerBlock);

    @RawField
    NonmovableArray<Byte> getCodeInfoDefaultFrameInfoIndexes();

    @RawField
    void setCodeInfoDefaultFrameInfoIndexes(NonmovableArray<Byte> codeInfoDefaultFrameInfoIndexes);

    @RawField
    NonmovableArray<Byte> getFrameInfoEncodings();

    @RawField
    void setFrameInfoEncodings(NonmovableArray<Byte> frameInfoEncodings);

    /** Objects which are referenced by index from this structure and its associated data. */
    @RawField
    NonmovableObjectArray<Object> getObjectConstants();

    @RawField
    void setObjectConstants(NonmovableObjectArray<Object> objectConstants);

    /** Class objects which are referenced by index from this structure and its associated data. */
    @RawField
    NonmovableObjectArray<Class<?>> getClasses();

    @RawField
    void setClasses(NonmovableObjectArray<Class<?>> classes);

    /**
     * Member name strings which are referenced by index from this structure and its associated
     * data.
     */
    @RawField
    NonmovableObjectArray<String> getMemberNames();

    @RawField
    void setMemberNames(NonmovableObjectArray<String> memberNames);

    /**
     * Strings other than {@linkplain #getMemberNames() member names} (e.g. class names, messages)
     * which are referenced by index from this structure and its associated data.
     */
    @RawField
    NonmovableObjectArray<String> getOtherStrings();

    @RawField
    void setOtherStrings(NonmovableObjectArray<String> otherStrings);

    /**
     * Encoded information on methods. Entries are referenced by index from this structure and its
     * associated data, or globally by derived {@linkplain #getMethodTableFirstId() method ids}.
     * The table is written by {@code CodeInfoEncoder.Encoders.encodeMethodTable}.
     */
    @RawField
    NonmovableArray<Byte> getMethodTable();

    @RawField
    void setMethodTable(NonmovableArray<Byte> methods);

    /**
     * Addend to indexes in the {@linkplain #getMethodTable() method table} to get a unique method
     * id across {@linkplain #getNextImageCodeInfo() all image code}.
     */
    @RawField
    int getMethodTableFirstId();

    @RawField
    void setMethodTableFirstId(int methodId);

    @RawField
    int getMethodCount();

    @RawField
    void setMethodCount(int count);

    @RawField
    int getState();

    @RawField
    void setState(int state);

    @RawField
    NonmovableArray<Byte> getCodeConstantsReferenceMapEncoding();

    @RawField
    void setCodeConstantsReferenceMapEncoding(NonmovableArray<Byte> referenceMapEncoding);

    @RawField
    long getCodeConstantsReferenceMapIndex();

    @RawField
    void setCodeConstantsReferenceMapIndex(long objectsReferenceMapIndex);

    @RawField
    NonmovableArray<Integer> getDeoptimizationStartOffsets();

    @RawField
    void setDeoptimizationStartOffsets(NonmovableArray<Integer> deoptimizationStartOffsets);

    @RawField
    NonmovableArray<Byte> getDeoptimizationEncodings();

    @RawField
    void setDeoptimizationEncodings(NonmovableArray<Byte> deoptimizationEncodings);

    @RawField
    NonmovableObjectArray<Object> getDeoptimizationObjectConstants();

    @RawField
    void setDeoptimizationObjectConstants(NonmovableObjectArray<Object> deoptimizationObjectConstants);

    @RawField
    NonmovableArray<InstalledCodeObserverHandle> getCodeObserverHandles();

    @RawField
    void setCodeObserverHandles(NonmovableArray<InstalledCodeObserverHandle> handles);

    /** GC-specific data that may only be accessed by the GC. */
    @RawField
    Word getGCData();

    @RawFieldOffset
    static int offsetOfGCData() {
        throw VMError.intentionallyUnimplemented(); // replaced
    }

    @RawField
    void setAllObjectsAreInImageHeap(boolean value);

    @RawField
    boolean getAllObjectsAreInImageHeap();

    @RawField
    void setIsAOTImageCode(boolean value);

    /**
     * Whether this structure represents AOT-compiled image code. This also returns true for AOT-compiled decompressed code.
     */
    @RawField
    boolean getIsAOTImageCode();

    @RawField
    void setNextImageCodeInfo(CodeInfo next);

    /**
     * If this structure represents {@linkplain #getIsAOTImageCode() image code}, the successor in
     * the linked list of such structures if any, otherwise {@code null}. A successor from another
     * image layer must use higher {@linkplain #getMethodTableFirstId() method ids}. With code
     * compression, non-compressed and decompressed code share the same method table.
     */
    @RawField
    CodeInfo getNextImageCodeInfo();
}
