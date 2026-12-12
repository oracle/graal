/*
 * Copyright (c) 2015, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.genscavenge;

import static com.oracle.svm.core.graal.snippets.SubstrateAllocationSnippets.TLAB_END_IDENTITY;
import static com.oracle.svm.core.graal.snippets.SubstrateAllocationSnippets.TLAB_START_IDENTITY;
import static com.oracle.svm.core.graal.snippets.SubstrateAllocationSnippets.TLAB_TOP_IDENTITY;
import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.c.struct.RawField;
import org.graalvm.nativeimage.c.struct.RawFieldOffset;
import org.graalvm.nativeimage.c.struct.RawStructure;
import org.graalvm.nativeimage.c.struct.SizeOf;
import org.graalvm.nativeimage.c.struct.UniqueLocationIdentity;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;
import org.graalvm.word.PointerBase;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.guest.staging.SubstrateGCOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.c.BooleanPointer;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.core.genscavenge.UnalignedHeapChunk.UnalignedHeader;
import com.oracle.svm.core.genscavenge.graal.GenScavengeAllocationSupport;
import com.oracle.svm.core.genscavenge.graal.nodes.FormatArrayNode;
import com.oracle.svm.core.genscavenge.graal.nodes.FormatObjectNode;
import com.oracle.svm.core.genscavenge.graal.nodes.FormatPodNode;
import com.oracle.svm.core.genscavenge.graal.nodes.FormatStoredContinuationNode;
import com.oracle.svm.core.heap.OutOfMemoryUtil;
import com.oracle.svm.guest.staging.core.heap.Pod;
import com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess;
import com.oracle.svm.guest.staging.core.heap.StoredContinuation;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.LayoutEncoding;
import com.oracle.svm.core.jfr.HasJfrSupport;
import com.oracle.svm.core.jfr.JfrTicks;
import com.oracle.svm.core.jfr.SubstrateJVM;
import com.oracle.svm.core.jfr.events.JfrAllocationEvents;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.core.thread.ContinuationSupport;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocal;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalBytes;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalFactory;
import com.oracle.svm.guest.staging.core.threadlocal.FastThreadLocalWord;
import com.oracle.svm.shared.util.UnsignedUtils;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.BasedOnJDKFile;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.replacements.AllocationSnippets.FillContent;

/**
 * Implements the thread-local allocation logic for serial and epsilon GC.
 * <p>
 * Multiple threads may execute the methods in this class concurrently. All code transitively
 * reachable from these methods can be executed as a side effect of any Java heap allocation. To
 * prevent hard to debug transient issues, we execute as little code as possible in these methods.
 * <p>
 * Executing complex logic in the allocation slow path can modify shared global state, causing
 * issues that look similar to race conditions but that can even happen in single-threaded
 * environments. For example:
 *
 * <pre>
 * {@code
 * private static Object singleton;
 *
 * private static synchronized Object createSingleton() {
 *     if (singleton == null) {
 *         Object o = new Object();
 *         // If the allocation above enters the slow path, and if that slow
 *         // path executes code that calls createSingleton() as well, then
 *         // the assertion below will fail because the singleton already
 *         // got initialized by the same thread in the meanwhile.
 *         assert singleton == null;
 *         singleton = o;
 *     }
 *     return singleton;
 * }
 * }
 * </pre>
 *
 * The allocation fast-path emits prefetch instructions. Those instructions may try to access memory
 * that is outside the TLAB and therefore not necessarily accessible. At the moment, this is not an
 * issue as we only support architectures where prefetch instructions never cause segfaults, even if
 * they access memory that is not accessible.
 * <p>
 * {@link PinnedAllocation} shares much of the allocation protocol of this class and may need
 * corresponding updates when it changes.
 */
public final class ThreadLocalAllocation {
    @RawStructure
    public interface Descriptor extends PointerBase {

        @RawField
        Word getAlignedAllocationStart(LocationIdentity topIdentity);

        @RawField
        void setAlignedAllocationStart(Pointer start, LocationIdentity topIdentity);

        /**
         * List of unaligned chunks which have been allocated by the current thread (since the last
         * collection, typically).
         */
        @RawField
        @UniqueLocationIdentity
        UnalignedHeader getUnalignedChunk();

        @RawField
        @UniqueLocationIdentity
        void setUnalignedChunk(UnalignedHeader chunk);

        @RawField
        Word getAllocationTop(LocationIdentity topIdentity);

        @RawField
        void setAllocationTop(Pointer top, LocationIdentity topIdentity);

        @RawFieldOffset
        static int offsetOfAllocationTop() {
            // replaced
            throw VMError.shouldNotReachHereAtRuntime(); // ExcludeFromJacocoGeneratedReport
        }

        @RawField
        Word getAllocationEnd(LocationIdentity endIdentity);

        @RawField
        void setAllocationEnd(Pointer end, LocationIdentity endIdentity);

        @RawFieldOffset
        static int offsetOfAllocationEnd() {
            // replaced
            throw VMError.shouldNotReachHereAtRuntime(); // ExcludeFromJacocoGeneratedReport
        }
    }

    /*
     * Stores the number of bytes that this thread allocated in the past in aligned chunks on the
     * Java heap. This excludes allocations that were done in the latest not yet retired TLAB.
     */
    static final FastThreadLocalWord<UnsignedWord> allocatedAlignedBytes = FastThreadLocalFactory.createWord("ThreadLocalAllocation.allocatedAlignedBytes");

    /*
     * Stores the number of bytes that this thread allocated in unaligned chunks in the past on the
     * Java heap.
     */
    private static final FastThreadLocalWord<UnsignedWord> allocatedUnalignedBytes = FastThreadLocalFactory.createWord("ThreadLocalAllocation.allocatedUnalignedBytes");

    /**
     * Don't read this value directly, use the {@link Uninterruptible} accessor methods instead.
     * This is necessary to avoid races between the GC and code that accesses or modifies the TLAB.
     */
    private static final FastThreadLocalBytes<Descriptor> regularTLAB = FastThreadLocalFactory.createBytes(ThreadLocalAllocation::getTlabDescriptorSize, "ThreadLocalAllocation.regularTLAB")
                    .setMaxOffset(FastThreadLocal.BYTE_OFFSET);

    @Platforms(Platform.HOSTED_ONLY.class)
    private ThreadLocalAllocation() {
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    private static int getTlabDescriptorSize() {
        return SizeOf.get(Descriptor.class);
    }

    public static Word getTlabAddress() {
        Pointer tlabAddress = (Pointer) regularTLAB.getAddress();
        return (Word) tlabAddress;
    }

    @Uninterruptible(reason = "Accesses TLAB", callerMustBe = true)
    public static Descriptor getTlab(IsolateThread vmThread) {
        return regularTLAB.getAddress(vmThread);
    }

    @Uninterruptible(reason = "Accesses TLAB", callerMustBe = true)
    static Descriptor getTlab() {
        return regularTLAB.getAddress();
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static UnsignedWord getAllocatedBytes(IsolateThread thread) {
        return allocatedAlignedBytes.getVolatile(thread).add(allocatedUnalignedBytes.getVolatile(thread));
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static UnsignedWord getAlignedAllocatedBytes(IsolateThread thread) {
        return allocatedAlignedBytes.getVolatile(thread);
    }

    public static Object slowPathNewInstance(Word objectHeader) {
        DynamicHub hub = ObjectHeaderImpl.getObjectHeaderImpl().dynamicHubFromObjectHeader(objectHeader);

        UnsignedWord size = LayoutEncoding.getPureInstanceAllocationSize(hub.getLayoutEncoding());
        Object result = allocateInstanceInCurrentTlab(hub, size);
        if (result == null) {
            GCImpl.getPolicy().ensureSizeParametersInitialized();
            result = slowPathNewInstanceWithoutAllocating(hub, size);
            sampleSlowPathAllocation(result, size, Integer.MIN_VALUE);
        }
        return result;
    }

    @RestrictHeapAccess(access = RestrictHeapAccess.Access.NO_ALLOCATION, reason = "Must not allocate in the implementation of allocation.")
    private static Object slowPathNewInstanceWithoutAllocating(DynamicHub hub, UnsignedWord size) {
        HeapImpl.exitIfAllocationDisallowed("ThreadLocalAllocation.slowPathNewInstanceWithoutAllocating", hub);
        GCImpl.getGCImpl().maybeCollectOnAllocation(size);

        try {
            return slowPathNewInstanceWithoutAllocation0(hub, size);
        } catch (HeapChunkAllocationException e) {
            throw OutOfMemoryUtil.reportOutOfMemoryError(e.getOutOfMemoryError());
        }
    }

    @Uninterruptible(reason = "Possible use of StackValue in virtual thread.")
    private static Object slowPathNewInstanceWithoutAllocation0(DynamicHub hub, UnsignedWord size) {
        long jfrStartTicks = JfrTicks.elapsedTicks();

        BooleanPointer jfrAllocatedOutsideTlab = Word.nullPointer();
        if (HasJfrSupport.get()) {
            jfrAllocatedOutsideTlab = StackValue.get(BooleanPointer.class);
            jfrAllocatedOutsideTlab.write(false);
        }

        Object result = allocateInstanceSlow(hub, size, jfrAllocatedOutsideTlab);
        if (HasJfrSupport.get()) {
            JfrAllocationEvents.emit(jfrStartTicks, hub, size, getTlabSize(), jfrAllocatedOutsideTlab.read());
        }
        return result;
    }

    public static Object slowPathNewArrayLikeObject(Word objectHeader, int length, byte[] podReferenceMap) {
        if (length < 0) { // must be done before allocation-restricted code
            throw reportNegativeArraySize();
        }

        DynamicHub hub = ObjectHeaderImpl.getObjectHeaderImpl().dynamicHubFromObjectHeader(objectHeader);
        UnsignedWord size = LayoutEncoding.getArrayAllocationSize(hub.getLayoutEncoding(), length);
        checkArrayLikeObjectSizeBeforeAllocation(size);

        Object result = slowPathNewArrayLikeObjectWithoutAllocating(hub, length, size, podReferenceMap);
        sampleSlowPathAllocation(result, size, length);
        return result;
    }

    /**
     * Check if the array is too big. This is an optimistic check because the heap probably has
     * other objects in it, and the next collection could throw an OutOfMemoryError if this object
     * is allocated and survives.
     */
    static void checkArrayLikeObjectSizeBeforeAllocation(UnsignedWord sizeInBytes) {
        GCImpl.getPolicy().ensureSizeParametersInitialized();
        if (GCImpl.getPolicy().isOutOfMemory(sizeInBytes) && !GCImpl.shouldIgnoreOutOfMemory()) {
            throw reportArrayAllocationTooLarge();
        }
    }

    @NeverInline("Keep exception allocation out of allocation slow paths.")
    private static NegativeArraySizeException reportNegativeArraySize() {
        throw new NegativeArraySizeException();
    }

    @NeverInline("Keep error allocation and reporting out of allocation slow paths.")
    private static OutOfMemoryError reportArrayAllocationTooLarge() {
        OutOfMemoryError outOfMemoryError = new OutOfMemoryError("Array allocation too large.");
        return OutOfMemoryUtil.reportOutOfMemoryError(outOfMemoryError);
    }

    @RestrictHeapAccess(access = RestrictHeapAccess.Access.NO_ALLOCATION, reason = "Must not allocate in the implementation of allocation.")
    private static Object slowPathNewArrayLikeObjectWithoutAllocating(DynamicHub hub, int length, UnsignedWord size, byte[] podReferenceMap) {
        HeapImpl.exitIfAllocationDisallowed("ThreadLocalAllocation.slowPathNewArrayLikeObjectWithoutAllocating", hub);
        GCImpl.getGCImpl().maybeCollectOnAllocation(size);

        try {
            return slowPathNewArrayLikeObjectWithoutAllocation0(hub, length, size, podReferenceMap);
        } catch (HeapChunkAllocationException e) {
            throw OutOfMemoryUtil.reportOutOfMemoryError(e.getOutOfMemoryError());
        }
    }

    @Uninterruptible(reason = "Possible use of StackValue in virtual thread.")
    private static Object slowPathNewArrayLikeObjectWithoutAllocation0(DynamicHub hub, int length, UnsignedWord size, byte[] podReferenceMap) {
        SubstrateUtil.guaranteeRuntimeOnly();
        long jfrStartTicks = JfrTicks.elapsedTicks();
        UnsignedWord jfrTlabSize = Word.zero();

        BooleanPointer jfrAllocatedOutsideTlab = Word.nullPointer();
        if (HasJfrSupport.get()) {
            jfrAllocatedOutsideTlab = StackValue.get(BooleanPointer.class);
            jfrAllocatedOutsideTlab.write(false);
        }

        Object array;
        if (!GenScavengeAllocationSupport.shouldAllocateInAlignedChunk(size)) {
            /*
             * Large arrays go into their own unaligned chunk.
             *
             * Instance objects with object reference fields, including hybrid objects such as pods,
             * must not be allocated in unaligned chunks because field write barriers assume an
             * aligned chunk.
             */
            int layoutEncoding = hub.getLayoutEncoding();
            if (!LayoutEncoding.isArray(layoutEncoding) && !StoredContinuation.class.isAssignableFrom(DynamicHub.toClass(hub))) {
                throw VMError.shouldNotReachHere("Only arrays and StoredContinuation may be allocated in an unaligned chunk. " +
                                "Hybrid objects such as pods must be small enough to be allocated in an aligned chunk.");
            }

            boolean needsZeroing = !HeapChunkProvider.areUnalignedChunksZeroed();
            UnalignedHeapChunk.UnalignedHeader newTlabChunk = HeapImpl.getChunkProvider().produceUnalignedChunk(size);
            if (HasJfrSupport.get()) {
                jfrTlabSize = HeapChunk.getSize(newTlabChunk);
            }
            array = allocateLargeArrayLikeObjectInNewTlab(hub, length, size, newTlabChunk, needsZeroing, podReferenceMap);
        } else {
            /*
             * Small arrays go into the regular aligned chunk. We might have allocated in the caller
             * and acquired a TLAB with enough space already (but we need to check in an
             * uninterruptible method to be safe).
             */
            array = allocateSmallArrayLikeObjectInCurrentTlab(hub, length, size, podReferenceMap);
            if (array == null) {
                array = allocateArraySlow(hub, length, size, podReferenceMap, jfrAllocatedOutsideTlab);
            }
            if (HasJfrSupport.get()) {
                jfrTlabSize = getTlabSize();
            }
        }

        if (HasJfrSupport.get()) {
            JfrAllocationEvents.emit(jfrStartTicks, hub, size, jfrTlabSize, jfrAllocatedOutsideTlab.read());
        }
        return array;
    }

    @Uninterruptible(reason = "Holds uninitialized memory.")
    private static Object allocateInstanceInCurrentTlab(DynamicHub hub, UnsignedWord size) {
        if (!fitsInTlab(getTlab(), size)) {
            return null;
        }
        assert size.equal(LayoutEncoding.getPureInstanceAllocationSize(hub.getLayoutEncoding()));
        Pointer memory = allocateRawMemoryInTlab(size, getTlab());
        return FormatObjectNode.formatObject(memory, DynamicHub.toClass(hub), false, FillContent.WITH_ZEROES, true);
    }

    @Uninterruptible(reason = "Holds uninitialized memory.")
    private static Object allocateInstanceSlow(DynamicHub hub, UnsignedWord size, BooleanPointer jfrAllocatedOutsideTlab) {
        assert size.equal(LayoutEncoding.getPureInstanceAllocationSize(hub.getLayoutEncoding()));
        Pointer memory = allocateRawMemory(size, jfrAllocatedOutsideTlab);
        return FormatObjectNode.formatObject(memory, DynamicHub.toClass(hub), false, FillContent.WITH_ZEROES, true);
    }

    @Uninterruptible(reason = "Holds uninitialized memory.")
    private static Object allocateSmallArrayLikeObjectInCurrentTlab(DynamicHub hub, int length, UnsignedWord size, byte[] podReferenceMap) {
        if (!fitsInTlab(getTlab(), size)) {
            return null;
        }
        Pointer memory = allocateRawMemoryInTlab(size, getTlab());
        return formatArrayLikeObject(memory, hub, length, false, FillContent.WITH_ZEROES, podReferenceMap);
    }

    @Uninterruptible(reason = "Holds uninitialized memory.")
    private static Object allocateArraySlow(DynamicHub hub, int length, UnsignedWord size, byte[] podReferenceMap, BooleanPointer jfrAllocatedOutsideTlab) {
        Pointer memory = allocateRawMemory(size, jfrAllocatedOutsideTlab);
        return formatArrayLikeObject(memory, hub, length, false, FillContent.WITH_ZEROES, podReferenceMap);
    }

    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-23-ga/src/hotspot/share/gc/shared/memAllocator.cpp#L333-L341")
    @Uninterruptible(reason = "Holds uninitialized memory.")
    private static Pointer allocateRawMemory(UnsignedWord size, BooleanPointer jfrAllocatedOutsideTlab) {
        Pointer memory = TlabSupport.allocateRawMemoryInTlabSlow(size);
        if (memory.isNonNull()) {
            return memory;
        }
        return allocateRawMemoryOutsideTlab(size, jfrAllocatedOutsideTlab);
    }

    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-25+25/src/hotspot/share/gc/shared/memAllocator.cpp#L239-L251")
    @Uninterruptible(reason = "Holds uninitialized memory.")
    private static Pointer allocateRawMemoryOutsideTlab(UnsignedWord size, BooleanPointer jfrAllocatedOutsideTlab) {
        if (HasJfrSupport.get()) {
            jfrAllocatedOutsideTlab.write(true);
        }
        Pointer memory = YoungGeneration.getEdenAllocation().allocateOutsideTlab(size);
        allocatedAlignedBytes.set(allocatedAlignedBytes.get().add(size));
        return memory;
    }

    @Uninterruptible(reason = "Holds uninitialized memory, modifies TLAB")
    private static Object allocateLargeArrayLikeObjectInNewTlab(DynamicHub hub, int length, UnsignedWord size, UnalignedHeader newTlabChunk, boolean needsZeroing, byte[] podReferenceMap) {
        ThreadLocalAllocation.Descriptor tlab = getTlab();

        HeapChunk.setNext(newTlabChunk, tlab.getUnalignedChunk());
        tlab.setUnalignedChunk(newTlabChunk);

        allocatedUnalignedBytes.set(allocatedUnalignedBytes.get().add(size));
        HeapImpl.getAccounting().increaseEdenUsedBytes(HeapChunk.getSize(newTlabChunk));

        Pointer memory = UnalignedHeapChunk.getObjectStart(newTlabChunk);

        if (!needsZeroing && SubstrateGCOptions.VerifyHeap.getValue()) {
            guaranteeZeroed(memory, size);
        }

        /*
         * Install the DynamicHub and length and zero the elements if necessary. If the memory is
         * already pre-zeroed, we need to ensure that the snippet code does not fill the memory in
         * any way.
         */
        FillContent fillKind = needsZeroing ? FillContent.WITH_ZEROES : FillContent.DO_NOT_FILL;
        return formatArrayLikeObject(memory, hub, length, true, fillKind, podReferenceMap);
    }

    @Uninterruptible(reason = "Holds uninitialized memory")
    private static Object formatArrayLikeObject(Pointer memory, DynamicHub hub, int length, boolean unaligned, FillContent fillContent, byte[] podReferenceMap) {
        Class<?> clazz = DynamicHub.toClass(hub);
        if (ContinuationSupport.isSupported() && clazz == StoredContinuation.class) {
            return FormatStoredContinuationNode.formatStoredContinuation(memory, clazz, length, false, unaligned, true);
        } else if (Pod.RuntimeSupport.isPresent() && podReferenceMap != null) {
            return FormatPodNode.formatPod(memory, clazz, length, podReferenceMap, false, unaligned, fillContent, true);
        }
        return FormatArrayNode.formatArray(memory, clazz, length, false, unaligned, fillContent, true);
    }

    @Uninterruptible(reason = "Returns uninitialized memory, modifies TLAB", callerMustBe = true)
    private static Pointer allocateRawMemoryInTlab(UnsignedWord size, Descriptor tlab) {
        assert fitsInTlab(tlab, size) : "Not enough TLAB space for allocation";

        // The (uninterruptible) caller has ensured that we have a TLAB.
        Pointer top = KnownIntrinsics.nonNullPointer(tlab.getAllocationTop(TLAB_TOP_IDENTITY));
        tlab.setAllocationTop(top.add(size), TLAB_TOP_IDENTITY);
        return top;
    }

    @Uninterruptible(reason = "Accesses TLAB")
    private static boolean fitsInTlab(Descriptor tlab, UnsignedWord size) {
        Pointer top = tlab.getAllocationTop(TLAB_TOP_IDENTITY);
        Pointer end = tlab.getAllocationEnd(TLAB_END_IDENTITY);
        assert top.belowOrEqual(end);

        Pointer newTop = top.add(size);
        return newTop.belowOrEqual(end);
    }

    @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
    private static void guaranteeZeroed(Pointer memory, UnsignedWord size) {
        int wordSize = SubstrateTarget.getWordSize();
        VMError.guarantee(UnsignedUtils.isAMultiple(size, Word.unsigned(wordSize)));

        Pointer pos = memory;
        Pointer end = memory.add(size);
        while (pos.belowThan(end)) {
            Word v = pos.readWord(0);
            VMError.guarantee(v.equal(0));
            pos = pos.add(wordSize);
        }
    }

    private static void sampleSlowPathAllocation(Object obj, UnsignedWord allocatedSize, int arrayLength) {
        if (HasJfrSupport.get()) {
            SubstrateJVM.getOldObjectProfiler().sample(obj, allocatedSize, arrayLength);
        }
    }

    @Uninterruptible(reason = "Accesses TLAB")
    private static UnsignedWord getTlabSize() {
        Descriptor tlab = getTlab();
        UnsignedWord allocationEnd = tlab.getAllocationEnd(TLAB_END_IDENTITY);
        UnsignedWord allocationStart = tlab.getAlignedAllocationStart(TLAB_START_IDENTITY);

        assert allocationStart.belowThan(allocationEnd) || (allocationStart.equal(0) && allocationEnd.equal(0));
        UnsignedWord tlabSize = allocationEnd.subtract(allocationStart);

        assert UnsignedUtils.isAMultiple(tlabSize, Word.unsigned(ObjectLayout.singleton().getAlignment()));
        return tlabSize;
    }

    /**
     * While pinned allocation is not thread-local, its allocations should still be counted towards
     * the allocating thread for reporting and profiling.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static void trackPinnedAlignedAllocationOutsideTlab(UnsignedWord size) {
        allocatedAlignedBytes.set(allocatedAlignedBytes.get().add(size));
    }
}
