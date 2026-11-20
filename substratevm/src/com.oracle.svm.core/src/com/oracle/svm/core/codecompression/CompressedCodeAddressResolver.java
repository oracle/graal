/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.codecompression;

import org.graalvm.nativeimage.c.function.CodePointer;
import org.graalvm.nativeimage.c.type.WordPointer;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.os.VirtualMemoryProvider;
import com.oracle.svm.core.os.VirtualMemoryProvider.Access;
import com.oracle.svm.core.pltgot.GOTAccess;
import com.oracle.svm.core.pltgot.MethodAddressResolver;
import com.oracle.svm.guest.staging.c.CGlobalData;
import com.oracle.svm.guest.staging.c.CGlobalDataFactory;
import com.oracle.svm.guest.staging.c.function.CEntryPointErrors;
import com.oracle.svm.guest.staging.core.locks.PlatformLockingSupport;
import com.oracle.svm.guest.staging.core.locks.PlatformLockingSupport.PlatformMutex;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.NumUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.nodes.PauseNode;

/**
 * Handles runtime decompression and installation of compressed code, shared read-only data, and CodeInfo object. See
 * {@code CodeCompressionFeature} for more details.
 */
@SingletonTraits(access = BuiltinTraits.AllAccess.class, layeredCallbacks = BuiltinTraits.NoLayeredCallbacks.class)
public final class CompressedCodeAddressResolver implements MethodAddressResolver {
    /**
     * The single {@code .svm_zcode} section contains independently compressed cluster streams,
     * followed by shared compilation data for compressed methods, not general image data.
     * The first compressed call installs this data before publishing its cluster's method addresses.
     * Installed data pages are read-only; installed code pages are executable.
     */
    public static final String COMPRESSED_CODE_SECTION_ADDR_SYMBOL_NAME = "svm_zcode";
    public static final String COMPRESSED_CODE_SECTION_END_SYMBOL_NAME = COMPRESSED_CODE_SECTION_ADDR_SYMBOL_NAME + "_end";
    public static final String COMPRESSED_CODE_SECTION_BEGIN_SYMBOL_NAME = COMPRESSED_CODE_SECTION_ADDR_SYMBOL_NAME + "_begin";

    private static final CGlobalData<Pointer> COMPRESSED_CODE_SECTION_BEGIN = CGlobalDataFactory.forSymbol(COMPRESSED_CODE_SECTION_BEGIN_SYMBOL_NAME);
    private static final CGlobalData<Pointer> RUNTIME_CODE_BUFFER = CGlobalDataFactory.createWord();
    /* Initialization reserves address space. The first compressed call installs shared data under the resolver mutex. */
    private static final CGlobalData<Pointer> RUNTIME_DATA_READY = CGlobalDataFactory.createWord();

    private static final CGlobalData<Pointer> CLUSTER_INSTALL_STATES = CGlobalDataFactory.createBytes(
                    () -> CodeCompressionSupport.singleton().getClusterCount() * SubstrateTarget.getWordSize());

    private static final UnsignedWord UNINITIALIZED = Word.zero();
    private static final UnsignedWord INITIALIZATION_IN_PROGRESS = Word.unsigned(1);
    private static final UnsignedWord INITIALIZED = Word.unsigned(2);
    private static final CGlobalData<Pointer> RESOLVER_INITIALIZATION_STATE = CGlobalDataFactory.createWord();

    private static final CGlobalData<PlatformMutex> RESOLVER_LOCK = CGlobalDataFactory.createBytes(() -> PlatformLockingSupport.singleton().mutexSize());

    @Override
    @Uninterruptible(reason = "Called during isolate initialization before thread setup.")
    public int initialize() {
        CodeCompressionSupport support = CodeCompressionSupport.singleton();
        if (support.getClusterCount() == 0) {
            return CEntryPointErrors.NO_ERROR;
        }
        Pointer state = RESOLVER_INITIALIZATION_STATE.get();
        if (state.logicCompareAndSwapWord(0, UNINITIALIZED, INITIALIZATION_IN_PROGRESS, LocationIdentity.ANY_LOCATION)) {
            int result = initialize(support);
            state.writeWordVolatile(0, result == CEntryPointErrors.NO_ERROR ? INITIALIZED : Word.signed(-result));
        } else {
            while (state.<Word> readWordVolatile(0, LocationIdentity.ANY_LOCATION).equal(INITIALIZATION_IN_PROGRESS)) {
                PauseNode.pause();
            }
        }
        Word result = state.readWordVolatile(0, LocationIdentity.ANY_LOCATION);
        if (result.notEqual(INITIALIZED)) {
            return (int) -result.rawValue();
        }
        Pointer runtimeCodeBuffer = RUNTIME_CODE_BUFFER.get().readWord(0);
        ImageCompressedCodeInfo.prepareCompressedCodeInfo((CodePointer) runtimeCodeBuffer);
        return CEntryPointErrors.NO_ERROR;
    }

    @Uninterruptible(reason = "Called during isolate initialization before thread setup.")
    private static int initialize(CodeCompressionSupport support) {
        if (PlatformLockingSupport.singleton().initializeMutex(RESOLVER_LOCK.get()) != 0) {
            return CEntryPointErrors.ISOLATE_INITIALIZATION_FAILED;
        }

        Pointer runtimeCodeBuffer = reserveRuntimeCodeBuffer(support);
        if (runtimeCodeBuffer.isNull()) {
            PlatformLockingSupport.singleton().destroyMutex(RESOLVER_LOCK.get());
            return CEntryPointErrors.ALLOCATION_FAILED;
        }

        RUNTIME_CODE_BUFFER.get().writeWord(0, runtimeCodeBuffer);
        return CEntryPointErrors.NO_ERROR;
    }

    @Override
    @Uninterruptible(reason = "Must be fully uninterruptible.")
    public long resolveMethodWithGOTEntry(long gotEntry) {
        int gotEntryNo = NumUtil.safeToInt(gotEntry);
        CodeCompressionSupport support = CodeCompressionSupport.singleton();
        if (!support.isCompressed(gotEntryNo)) {
            return GOTAccess.readFromGOTEntry(gotEntryNo).rawValue();
        }
        installCompressedCodeCluster(support, gotEntryNo);
        UnsignedWord address = GOTAccess.readFromGOTEntry(gotEntryNo);
        return address.rawValue();
    }

    @Uninterruptible(reason = "Must be fully uninterruptible.")
    private static Pointer reserveRuntimeCodeBuffer(CodeCompressionSupport support) {
        UnsignedWord decompressedBufferSize = Word.unsigned(support.getTotalDecompressedSize());
        VirtualMemoryProvider memoryProvider = VirtualMemoryProvider.get();
        return memoryProvider.reserve(decompressedBufferSize, Word.unsigned(SubstrateOptions.getPageSize()), true);
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static boolean isDataInstalled() {
        return RUNTIME_DATA_READY.get().readWordVolatile(0, LocationIdentity.ANY_LOCATION).rawValue() != 0;
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    public static boolean isClusterInstalled(int clusterIndex) {
        Pointer clusterState = CLUSTER_INSTALL_STATES.get();
        return clusterState.<WordPointer> readWordVolatile(clusterIndex * SubstrateTarget.getWordSize(), LocationIdentity.ANY_LOCATION).notEqual(Word.zero());
    }

    @Uninterruptible(reason = "The complete installation critical section must be uninterruptible because it uses no-transition locking.")
    private static void installCompressedCodeCluster(CodeCompressionSupport support, int gotEntryNo) {
        int clusterIndex = support.getClusterIndex(gotEntryNo);
        if (isClusterInstalled(clusterIndex)) {
            return;
        }
        try {
            PlatformLockingSupport.singleton().lockMutexNoTransition(RESOLVER_LOCK.get());
            if (!isClusterInstalled(clusterIndex)) {
                if (support.getDecompressedDataSize() != 0 && !isDataInstalled()) {
                    installCompressedDataWhileLocked(support);
                }
                installCompressedCodeClusterWhileLocked(support, clusterIndex);
                Pointer flags = CLUSTER_INSTALL_STATES.get();
                flags.writeWordVolatile(clusterIndex * SubstrateTarget.getWordSize(), Word.unsigned(1));
            }
        } finally {
            PlatformLockingSupport.singleton().unlockMutex(RESOLVER_LOCK.get());
        }
    }

    @Uninterruptible(reason = "Must be fully uninterruptible.")
    private static void installCompressedDataWhileLocked(CodeCompressionSupport support) {
        VirtualMemoryProvider memoryProvider = VirtualMemoryProvider.get();
        Pointer runtimeCodeBuffer = RUNTIME_CODE_BUFFER.get().readWord(0);
        Pointer runtimeData = runtimeCodeBuffer.add(support.getRuntimeDecompressedDataOffset());
        UnsignedWord decompressedDataSize = Word.unsigned(support.getDecompressedDataSize());
        if (memoryProvider.commit(runtimeData, decompressedDataSize, Access.READ | Access.WRITE).isNull()) {
            throw VMError.shouldNotReachHere("Failed to commit memory for compressed compilation data.");
        }
        Pointer compressedData = COMPRESSED_CODE_SECTION_BEGIN.get().add(support.getCompressedDataOffset());
        UnsignedWord compressedDataSize = Word.unsigned(support.getCompressedDataSize());
        if (CodeDecompressor.singleton().decompress(compressedData, compressedDataSize, runtimeData,
                        decompressedDataSize) != CodeDecompressor.DECOMPRESS_SUCCESS_CODE) {
            throw VMError.shouldNotReachHere("Failed to decompress compressed compilation data into the runtime buffer.");
        }
        if (memoryProvider.protect(runtimeData, decompressedDataSize, Access.READ) != 0) {
            throw VMError.shouldNotReachHere("Failed to change compressed compilation data protection to READ.");
        }
        RUNTIME_DATA_READY.get().writeWordVolatile(0, Word.unsigned(1));
    }

    @Uninterruptible(reason = "Must be fully uninterruptible.")
    private static void installCompressedCodeClusterWhileLocked(CodeCompressionSupport support, int clusterIndex) {
        Pointer runtimeCodeBuffer = RUNTIME_CODE_BUFFER.get().readWord(0);
        VirtualMemoryProvider memoryProvider = VirtualMemoryProvider.get();
        Pointer clusterRuntimeCode = runtimeCodeBuffer.add(support.getClusterRuntimeCodeOffset(clusterIndex));
        UnsignedWord clusterRuntimeCodeSize = Word.unsigned(support.getClusterRuntimeCodeSize(clusterIndex));
        if (memoryProvider.commit(clusterRuntimeCode, clusterRuntimeCodeSize, Access.READ | Access.WRITE | Access.FUTURE_EXECUTE).isNull()) {
            throw VMError.shouldNotReachHere("Failed to commit memory that was mapped for a compressed code cluster.");
        }

        Pointer compressedClusterStart = COMPRESSED_CODE_SECTION_BEGIN.get().add(support.getClusterCompressedSectionOffset(clusterIndex));
        UnsignedWord compressedClusterSize = Word.unsigned(support.getClusterCompressedCodeSize(clusterIndex));
        if (CodeDecompressor.singleton().decompress(compressedClusterStart, compressedClusterSize, clusterRuntimeCode,
                        clusterRuntimeCodeSize) != CodeDecompressor.DECOMPRESS_SUCCESS_CODE) {
            throw VMError.shouldNotReachHere("Failed to decompress a compressed code cluster into the runtime buffer.");
        }

        if (memoryProvider.protect(clusterRuntimeCode, clusterRuntimeCodeSize, Access.READ | Access.EXECUTE) != 0) {
            throw VMError.shouldNotReachHere("Failed to change protection to READ|EXECUTE for memory that was mapped for a compressed code cluster.");
        }

        /* Resolve the addresses of the newly decompressed and installed methods. */
        int[] gotEntries = support.getClusterGOTEntries(clusterIndex);
        int[] methodRuntimeOffsets = support.getClusterMethodRuntimeOffsets(clusterIndex);
        GOTAccess.writeToGOTEntries(gotEntries, methodRuntimeOffsets, runtimeCodeBuffer);
    }
}
