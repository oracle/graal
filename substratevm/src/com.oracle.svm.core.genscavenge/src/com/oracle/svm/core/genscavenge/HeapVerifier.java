/*
 * Copyright (c) 2013, 2021, Oracle and/or its affiliates. All rights reserved.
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

import java.lang.ref.Reference;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.SubstrateDiagnostics;
import com.oracle.svm.core.genscavenge.AlignedHeapChunk.AlignedHeader;
import com.oracle.svm.core.genscavenge.StackVerifier.VerifyFrameReferencesVisitor;
import com.oracle.svm.core.genscavenge.UnalignedHeapChunk.UnalignedHeader;
import com.oracle.svm.core.genscavenge.compacting.CompactingAlignedChunkAccess;
import com.oracle.svm.core.genscavenge.metaspace.MetaspaceImpl;
import com.oracle.svm.core.genscavenge.remset.RememberedSet;
import com.oracle.svm.core.heap.DerivedReferenceSupport;
import com.oracle.svm.guest.staging.core.heap.Heap;
import com.oracle.svm.guest.staging.core.heap.ObjectHeader;
import com.oracle.svm.guest.staging.core.heap.ObjectReferenceVisitor;
import com.oracle.svm.guest.staging.core.heap.ObjectVisitor;
import com.oracle.svm.core.heap.ReferenceAccess;
import com.oracle.svm.core.heap.ReferenceInternals;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.core.hub.InteriorObjRefWalker;
import com.oracle.svm.core.imagelayer.LayeredFoldResolver;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.LayoutEncoding;
import com.oracle.svm.guest.staging.core.metaspace.Metaspace;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.SingleLayer;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredInstallationKind.InitialLayerOnly;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;

import jdk.graal.compiler.api.replacements.Fold;

@SingletonTraits(access = AllAccess.class, layeredCallbacks = SingleLayer.class, layeredInstallationKind = InitialLayerOnly.class)
public class HeapVerifier {
    private static final ObjectVerifier OBJECT_VERIFIER = new ObjectVerifier();
    private static final ObjectReferenceVerifier REFERENCE_VERIFIER = new ObjectReferenceVerifier();

    @Platforms(Platform.HOSTED_ONLY.class)
    public HeapVerifier() {
    }

    @Fold(resolver = LayeredFoldResolver.InitialLayer.class)
    public static HeapVerifier singleton() {
        return ImageSingletons.lookup(HeapVerifier.class);
    }

    public boolean verify(Occasion occasion) {
        boolean success = true;
        success &= verifyImageHeap();
        success &= verifyMetaspace();
        success &= verifyYoungGeneration(occasion);
        success &= verifyOldGeneration();
        success &= verifyRememberedSets();
        return success;
    }

    protected boolean verifyImageHeap() {
        boolean success = true;
        for (ImageHeapInfo info : HeapImpl.getImageHeapInfos()) {
            success &= verifyAlignedChunks(null, info.getFirstWritableAlignedChunk());
            success &= verifyUnalignedChunks(null, info.getFirstWritableUnalignedChunk(), info.getLastWritableUnalignedChunk());
        }
        return success;
    }

    private static boolean verifyMetaspace() {
        if (!Metaspace.isSupported()) {
            return true;
        }
        return MetaspaceImpl.singleton().verify();
    }

    private static boolean verifyYoungGeneration(Occasion occasion) {
        boolean success = true;
        YoungGeneration youngGeneration = HeapImpl.getHeapImpl().getYoungGeneration();
        if (occasion == Occasion.During || occasion == Occasion.After) {
            Space eden = youngGeneration.getEden();
            if (!eden.isEmpty()) {
                Log.log().string("Eden contains chunks after a collection: firstAlignedChunk: ").zhex(eden.getFirstAlignedHeapChunk()).string(", firstUnalignedChunk: ")
                                .zhex(eden.getFirstUnalignedHeapChunk()).newline();
                success = false;
            }
        }

        success &= verifySpace(youngGeneration.getEden());

        for (int i = 0; i < youngGeneration.getMaxSurvivorSpaces(); i++) {
            Space fromSpace = youngGeneration.getSurvivorFromSpaceAt(i);
            Space toSpace = youngGeneration.getSurvivorToSpaceAt(i);

            if (!toSpace.isEmpty()) {
                Log.log().string("Survivor to-space ").signed(i).string(" contains chunks: firstAlignedChunk: ").zhex(toSpace.getFirstAlignedHeapChunk()).string(", firstUnalignedChunk: ")
                                .zhex(toSpace.getFirstUnalignedHeapChunk()).newline();
                success = false;
            }

            success &= verifySpace(fromSpace);
            success &= verifySpace(toSpace);
        }

        return success;
    }

    private static boolean verifyOldGeneration() {
        return HeapImpl.getHeapImpl().getOldGeneration().verifySpaces();
    }

    private static boolean verifyRememberedSets() {
        /*
         * After we are done with all other verifications, it is guaranteed that the heap is in a
         * reasonable state. Now, we can verify the remembered sets without having to worry about
         * basic heap consistency.
         *
         * It would be nice to assert that all cards in the image heap and old generation are clean
         * after a garbage collection. For the image heap, it is pretty much impossible to do that
         * as the GC itself dirties the card table. For the old generation, it is also not possible
         * at the moment because the reference handling may result in dirty cards.
         */
        boolean success = true;
        RememberedSet rememberedSet = RememberedSet.get();

        for (ImageHeapInfo info : HeapImpl.getImageHeapInfos()) {
            success &= rememberedSet.verify(info.getFirstWritableAlignedChunk());
            success &= rememberedSet.verify(info.getFirstWritableUnalignedChunk(), info.getLastWritableUnalignedChunk());
        }

        if (Metaspace.isSupported()) {
            success &= MetaspaceImpl.singleton().verifyRememberedSets();
        }

        success &= HeapImpl.getHeapImpl().getOldGeneration().verifyRememberedSets();
        return success;
    }

    public static boolean verifyRememberedSet(Space space) {
        boolean success = true;
        success &= RememberedSet.get().verify(space.getFirstAlignedHeapChunk());
        success &= RememberedSet.get().verify(space.getFirstUnalignedHeapChunk());
        return success;
    }

    public static boolean verifySpace(Space space) {
        boolean success = true;
        success &= verifyChunkList(space, "aligned", space.getFirstAlignedHeapChunk(), space.getLastAlignedHeapChunk());
        success &= verifyChunkList(space, "unaligned", space.getFirstUnalignedHeapChunk(), space.getLastUnalignedHeapChunk());
        success &= verifyAlignedChunks(space, space.getFirstAlignedHeapChunk());
        success &= verifyUnalignedChunks(space, space.getFirstUnalignedHeapChunk());
        return success;
    }

    private static boolean verifyChunkList(Space space, String kind, HeapChunk.Header<?> firstChunk, HeapChunk.Header<?> lastChunk) {
        boolean result = true;
        HeapChunk.Header<?> current = firstChunk;
        HeapChunk.Header<?> previous = Word.nullPointer();
        while (current.isNonNull()) {
            HeapChunk.Header<?> previousOfCurrent = HeapChunk.getPrevious(current);
            if (previousOfCurrent.notEqual(previous)) {
                Log.log().string("Verification failed for the doubly-linked list that holds ").string(kind).string(" chunks: space: ").string(space.getName()).string(", current: ").zhex(current)
                                .string(", current.previous: ").zhex(previousOfCurrent).string(", previous: ").zhex(previous).newline();
                result = false;
            }
            previous = current;
            current = HeapChunk.getNext(current);
        }

        if (previous.notEqual(lastChunk)) {
            Log.log().string("Verification failed for the doubly-linked list that holds ").string(kind).string(" chunks: space: ").string(space.getName()).string(", previous: ").zhex(previous)
                            .string(", lastChunk: ").zhex(lastChunk).newline();
            result = false;
        }
        return result;
    }

    private static boolean verifyAlignedChunks(Space space, AlignedHeader firstAlignedHeapChunk) {
        boolean success = true;

        AlignedHeader aChunk = firstAlignedHeapChunk;
        while (aChunk.isNonNull()) {
            if (space != aChunk.getSpace()) {
                Log.log().string("Space ").string(space.getName()).string(" contains aligned chunk ").zhex(aChunk).string(" but the chunk does not reference the correct space: ")
                                .zhex(Word.objectToUntrackedPointer(aChunk.getSpace())).newline();
                success = false;
            }

            if (SerialGCOptions.useCompactingOldGen()) {
                if (!CompactingAlignedChunkAccess.verifyChunkHeaderNotMarkedUncommitted(aChunk)) {
                    Log.log().string("Chunk header for aligned chunk ").zhex(aChunk).string(" is marked as being in uncommitted memory.").newline();
                    success = false;
                }

                if (!CompactingAlignedChunkAccess.verifyMinimumUncommitSize(aChunk, AlignedChunkPartialUncommitter.MINIMUM_UNCOMMIT_SIZE)) {
                    Log.log().string("Aligned chunk ").zhex(aChunk).string(" has an uncommitted range smaller than the minimum uncommit size.").newline();
                    success = false;
                }
            }

            OBJECT_VERIFIER.initialize(aChunk, Word.nullPointer());
            AlignedHeapChunk.walkObjects(aChunk, OBJECT_VERIFIER);
            aChunk = HeapChunk.getNext(aChunk);
            success &= OBJECT_VERIFIER.result;
        }
        return success;
    }

    private static boolean verifyUnalignedChunks(Space space, UnalignedHeader firstUnalignedHeapChunk) {
        return verifyUnalignedChunks(space, firstUnalignedHeapChunk, Word.nullPointer());
    }

    private static boolean verifyUnalignedChunks(Space space, UnalignedHeader firstUnalignedHeapChunk, UnalignedHeader lastUnalignedHeapChunk) {
        boolean success = true;

        UnalignedHeader uChunk = firstUnalignedHeapChunk;
        while (uChunk.isNonNull()) {
            if (space != uChunk.getSpace()) {
                Log.log().string("Space ").string(space.getName()).string(" contains unaligned chunk ").zhex(uChunk).string(" but the chunk does not reference the correct space: ")
                                .zhex(Word.objectToUntrackedPointer(uChunk.getSpace())).newline();
                success = false;
            }

            OBJECT_VERIFIER.initialize(Word.nullPointer(), uChunk);
            UnalignedHeapChunk.walkObjects(uChunk, OBJECT_VERIFIER);
            success &= OBJECT_VERIFIER.result;

            if (uChunk.equal(lastUnalignedHeapChunk)) {
                break;
            }
            uChunk = HeapChunk.getNext(uChunk);
        }
        return success;
    }

    // This method is executed exactly once per object in the heap.
    private static boolean verifyObject(Object obj, AlignedHeader aChunk, UnalignedHeader uChunk) {
        Pointer ptr = Word.objectToUntrackedPointer(obj);
        if (ptr.isNull()) {
            Log.log().string("Encounter a null pointer while walking the heap objects.").newline();
            return false;
        }

        int objectAlignment = ObjectLayout.singleton().getAlignment();
        if (ptr.unsignedRemainder(objectAlignment).notEqual(0)) {
            Log.log().string("Object ").zhex(ptr).string(" is not properly aligned to ").signed(objectAlignment).string(" bytes.").newline();
            return false;
        }

        ObjectHeader oh = Heap.getHeap().getObjectHeader();
        Word header = oh.readHeaderFromPointer(ptr);
        if (ObjectHeaderImpl.isProducedHeapChunkZapped(header) || ObjectHeaderImpl.isConsumedHeapChunkZapped(header)) {
            Log.log().string("Object ").zhex(ptr).string(" has a zapped header: ").zhex(header).newline();
            return false;
        }

        if (ObjectHeaderImpl.isForwardedHeader(header)) {
            Log.log().string("Object ").zhex(ptr).string(" has a forwarded header: ").zhex(header).newline();
            return false;
        }

        if (!HeapImpl.getHeap().getObjectHeader().isEncodedObjectHeader(header)) {
            Log.log().string("Object ").zhex(ptr).string(" does not have a valid hub: ").zhex(header).newline();
            return false;
        }

        if (ObjectHeaderImpl.isMarkedHeader(header)) {
            Log.log().string("Object ").zhex(ptr).string(" has a marked header: ").zhex(header).newline();
            return false;
        }

        assert aChunk.isNonNull() ^ uChunk.isNonNull();
        HeapChunk.Header<?> chunk = aChunk.isNonNull() ? aChunk : uChunk;
        HeapChunk.Header<?> enclosingHeapChunk = HeapChunk.getEnclosingHeapChunk(obj);
        if (chunk.notEqual(enclosingHeapChunk)) {
            Log.log().string("Object ").zhex(ptr).string(" should have ").zhex(chunk).string(" as its enclosing chunk but getEnclosingHeapChunk returned ").zhex(enclosingHeapChunk).newline();
            return false;
        }

        Pointer chunkStart = HeapChunk.asPointer(chunk);
        Pointer chunkTop = HeapChunk.getTopPointer(chunk);
        if (chunkStart.aboveOrEqual(ptr) || chunkTop.belowOrEqual(ptr)) {
            Log.log().string("Object ").zhex(ptr).string(" is not within the allocated part of the chunk: ").zhex(chunkStart).string(" - ").zhex(chunkTop).string("").newline();
            return false;
        }

        if (aChunk.isNonNull()) {
            if (!ObjectHeaderImpl.isAlignedHeader(header)) {
                Log.log().string("Header of object ").zhex(ptr).string(" is not marked as aligned: ").zhex(header).newline();
                return false;
            }
        } else {
            assert uChunk.isNonNull();
            if (!ObjectHeaderImpl.isUnalignedHeader(header)) {
                Log.log().string("Header of object ").zhex(ptr).string(" is not marked as unaligned: ").zhex(header).newline();
                return false;
            }
        }

        Space space = chunk.getSpace();
        if (space == null) {
            if (!HeapImpl.getHeapImpl().isInImageHeap(obj)) {
                Log.log().string("Object ").zhex(ptr).string(" is not an image heap object even though the space of the parent chunk ").zhex(chunk).string(" is null.").newline();
                return false;
            }
            // Not all objects in the image heap have the remembered set bit in the header, so
            // we can't verify that this bit is set.

        } else if (space.isOldSpace() || space.isMetaspace()) {
            if (SerialGCOptions.useRememberedSet() && !RememberedSet.get().hasRememberedSet(header)) {
                Log.log().string("Object ").zhex(ptr).string(" is in ").string(space.getName()).string(" chunk ").zhex(chunk).string(" but does not have a remembered set.").newline();
                return false;
            }
        } else if (space.isYoungSpace()) {
            if (SerialGCOptions.useRememberedSet() && RememberedSet.get().hasRememberedSet(header)) {
                Log.log().string("Object ").zhex(ptr).string(" is in ").string(space.getName()).string(" chunk ").zhex(chunk).string(" but has a remembered set.").newline();
                return false;
            }
        }

        return verifyReferences(obj);
    }

    // This method is executed exactly once per object in the heap.
    private static boolean verifyReferences(Object obj) {
        if (!SerialGCOptions.VerifyReferences.getValue() && !SerialGCOptions.VerifyReferencesPointIntoValidChunk.getValue()) {
            return true;
        }

        REFERENCE_VERIFIER.initialize();
        InteriorObjRefWalker.walkObject(obj, REFERENCE_VERIFIER);

        boolean success = REFERENCE_VERIFIER.result;
        DynamicHub hub = KnownIntrinsics.readHub(obj);
        if (hub.isReferenceInstanceClass()) {
            // The referent field of java.lang.Reference is excluded from the reference map, so we
            // need to verify it separately.
            Reference<?> ref = (Reference<?>) obj;
            success &= verifyReferent(ref);
        }
        return success;
    }

    private static boolean verifyReferent(Reference<?> ref) {
        return verifyReference(ref, ReferenceInternals.getReferentFieldAddress(ref), ReferenceInternals.getReferentPointer(ref));
    }

    public static boolean verifyReference(Object parentObject, Pointer objRef, boolean compressed) {
        Pointer ptr = ReferenceAccess.singleton().readObjectAsUntrackedPointer(objRef, compressed);
        return verifyReference(parentObject, objRef, ptr);
    }

    public static boolean verifyDerivedReference(Object parentObject, Pointer baseObjRef, Pointer derivedObjRef, boolean compressed) {
        Pointer base = DerivedReferenceSupport.readReferenceAsPointer(baseObjRef, compressed);
        Pointer derived = DerivedReferenceSupport.readReferenceAsPointer(derivedObjRef, compressed);
        if (derived.isNull()) {
            return true;
        }

        if (base.isNull()) {
            Log.log().string("Derived object reference at ").zhex(derivedObjRef).string(" is non-null but the base reference at ").zhex(baseObjRef).string(" is null: ").zhex(derived).string(". ");
            printParent(parentObject);
            return false;
        }

        if (!verifyReference(parentObject, baseObjRef, base)) {
            return false;
        }

        Object baseObject = base.toObject();
        Pointer baseEnd = base.add(LayoutEncoding.getSizeFromObjectInGC(baseObject));
        if (derived.belowThan(base) || derived.aboveOrEqual(baseEnd)) {
            Log.log().string("Derived object reference at ").zhex(derivedObjRef).string(" points outside its base object: derived=").zhex(derived).string(", base=").zhex(base)
                            .string(", baseEnd=").zhex(baseEnd).string(". ");
            printParent(parentObject);
            return false;
        }

        return true;
    }

    // This method is executed exactly once for each object reference in the heap and on the stack.
    private static boolean verifyReference(Object parentObject, Pointer reference, Pointer referencedObject) {
        if (referencedObject.isNull()) {
            return true;
        }

        if (SerialGCOptions.VerifyReferencesPointIntoValidChunk.getValue() && !HeapImpl.getHeapImpl().isInHeapSlow(referencedObject)) {
            Log.log().string("Object reference at ").zhex(reference).string(" points outside the Java heap: ").zhex(referencedObject).string(". ");
            printParent(parentObject);
            return false;
        }

        ObjectHeader oh = Heap.getHeap().getObjectHeader();
        Word header = oh.readHeaderFromPointer(referencedObject);
        if (!ObjectHeaderImpl.getObjectHeaderImpl().isEncodedObjectHeader(header)) {
            Log.log().string("Object reference at ").zhex(reference).string(" does not point to a Java object or the object header of the Java object is invalid: ").zhex(referencedObject)
                            .string(". ");
            printParent(parentObject);
            return false;
        }

        if (ObjectHeaderImpl.isAlignedHeader(header)) {
            AlignedHeader chunk = AlignedHeapChunk.getEnclosingChunkFromObjectPointer(referencedObject);
            if (referencedObject.belowThan(AlignedHeapChunk.getObjectsStart(chunk)) || referencedObject.aboveOrEqual(HeapChunk.getTopPointer(chunk))) {
                Log.log().string("Object reference at ").zhex(reference).string(" points to ").zhex(referencedObject).string(", which is outside the usable part of the corresponding aligned chunk. ");
                printParent(parentObject);
                return false;
            }
        } else {
            assert ObjectHeaderImpl.isUnalignedHeader(header);
            UnalignedHeader chunk = UnalignedHeapChunk.getEnclosingChunkFromObjectPointer(referencedObject);
            if (referencedObject != UnalignedHeapChunk.getObjectStart(chunk)) {
                Log.log().string("Object reference at ").zhex(reference).string(" points to ").zhex(referencedObject)
                                .string(", which is outside the usable part of the corresponding unaligned chunk. ");
                printParent(parentObject);
                return false;
            }
        }

        return true;
    }

    private static void printParent(Object parentObject) {
        if (parentObject instanceof VerifyFrameReferencesVisitor visitor) {
            Log.log().string("The invalid reference is on the stack:").indent(true);
            Log.log().string("isolate thread: ").zhex(visitor.getIsolateThread()).newline();
            Log.log().string("sp=").zhex(visitor.getSP()).newline();

            Log.log().string("ip=").zhex(visitor.getIP()).string(" (");
            SubstrateDiagnostics.printLocationInfo(Log.log(), (UnsignedWord) visitor.getIP(), true, false);
            Log.log().string(")").indent(false);
        } else {
            assert parentObject != null;
            Log.log().string("The object that contains the invalid reference is of type ").string(parentObject.getClass().getName()).newline();
        }
    }

    private static class ObjectVerifier implements ObjectVisitor {
        protected boolean result;
        private AlignedHeader aChunk;
        private UnalignedHeader uChunk;

        @Platforms(Platform.HOSTED_ONLY.class)
        ObjectVerifier() {
        }

        @SuppressWarnings("hiding")
        void initialize(AlignedHeader aChunk, UnalignedHeader uChunk) {
            this.result = true;
            this.aChunk = aChunk;
            this.uChunk = uChunk;
        }

        @Override
        public void visitObject(Object object) {
            result &= verifyObject(object, aChunk, uChunk);
        }
    }

    private static class ObjectReferenceVerifier implements ObjectReferenceVisitor {
        private boolean result;

        @Platforms(Platform.HOSTED_ONLY.class)
        ObjectReferenceVerifier() {
        }

        public void initialize() {
            this.result = true;
        }

        @Override
        public void visitObjectReferences(Pointer firstObjRef, boolean compressed, int referenceSize, Object holderObject, int count) {
            Pointer pos = firstObjRef;
            Pointer end = firstObjRef.add(Word.unsigned(count).multiply(referenceSize));
            while (pos.belowThan(end)) {
                visitObjectReference(pos, compressed, holderObject);
                pos = pos.add(referenceSize);
            }
        }

        private void visitObjectReference(Pointer objRef, boolean compressed, Object holderObject) {
            result &= verifyReference(holderObject, objRef, compressed);
        }

        @Override
        public void visitDerivedReference(Pointer baseObjRef, Pointer derivedObjRef, boolean compressed, Object holderObject) {
            result &= verifyDerivedReference(holderObject, baseObjRef, derivedObjRef, compressed);
        }
    }

    public enum Occasion {
        Before,
        During,
        After
    }
}
