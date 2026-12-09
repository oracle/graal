/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.nativebridge;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.util.NoSuchElementException;
import java.util.Objects;

import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.c.CContext;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.c.type.WordPointer;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;

/**
 * Utilities shared by generated Panama bridges and handwritten foreign-call support.
 */
public final class PanamaUtil {

    /**
     * Size of the stack region below the caller's frame that {@link #prepareStackForUpcall()}
     * commits. It covers the default HotSpot stack shadow zone (8 pages on Windows AMD64, 12 pages
     * in debug builds) and the frames between the caller and the first Java frame of the upcall. A
     * shadow zone enlarged with {@code -XX:StackShadowPages} beyond 12 pages is not fully covered.
     */
    private static final int UPCALL_STACK_SIZE = 64 * 1024;

    /**
     * Stride of the stack probes, the Windows page size.
     */
    private static final int STACK_PROBE_STRIDE = 4096;

    /**
     * Size of the region at the end of the thread stack that the probe must not touch: the largest
     * guard region HotSpot allows on Windows AMD64. HotSpot places its red, yellow and reserved
     * zones at the end of the stack. Their flags {@code -XX:StackRedPages},
     * {@code -XX:StackYellowPages} and {@code -XX:StackReservedPages} are limited to at most 3, 8
     * and 10 pages of 4 KB, so the guard region never exceeds 84 KB whatever their values.
     */
    private static final int STACK_GUARD_SIZE = (3 + 8 + 10) * 4096;

    private PanamaUtil() {
    }

    /**
     * Prepares the stack of the current thread for an upcall into the host. Called in the isolate
     * immediately before each upcall stub invocation. Does nothing on platforms other than Windows.
     * <p>
     * Windows reserves a thread stack up front but commits it lazily, one page at a time. The page
     * just below the committed part is a guard page. Touching the guard page commits it, moves the
     * guard page one page down, and updates the stack limit recorded in the thread environment
     * block. Touching any page further down faults, so the stack must be touched in order, from
     * the top down.
     * <p>
     * Java code compiled by HotSpot does not touch the stack in order. On method entry it bangs the
     * stack once, a whole shadow zone below the stack pointer, and relies on the pages in between
     * being committed already. If they are not, the bang skips the guard page and faults. HotSpot
     * handles the fault by committing the memory directly, which does not update the stack limit
     * in the thread environment block. Windows then does not dispatch any later fault raised in a
     * frame below that limit to the exception handler of HotSpot, and the process is terminated.
     * <p>
     * A JNI upcall enters Java through {@code JavaCalls::call_helper}, which prevents this, while a
     * Panama upcall stub enters Java directly and does not. Before calling into Java,
     * {@code JavaCalls::call_helper} checks that the shadow zone fits on the stack and calls
     * {@code os::map_stack_shadow_pages}, which on Windows touches every page of the shadow zone
     * from the top down, so that Windows commits them through the guard page.
     * <p>
     * This method does the same for a Panama upcall: it touches the pages below the caller's frame
     * from the top down.
     * <p>
     * The stack overflow check of the caller's frame does not cover the touched pages, so this
     * method checks first that they fit on the stack above the HotSpot guard zones. If they do
     * not, there is not enough stack left for the upcall, and this method throws a
     * {@link StackOverflowError} in the isolate before touching any page.
     * <p>
     * TODO: GR-76181, JDK-8394484
     *
     * @throws StackOverflowError if there is not enough stack space for the upcall
     */
    public static void prepareStackForUpcall() {
        touchStackForUpcall(true);
    }

    /**
     * Best-effort variant of {@link #prepareStackForUpcall()} for the upcall that reports an
     * exception escaping an entry point to the host. It never throws: if the probe does not fit on
     * the stack, it touches only the pages that do. Unlike an ordinary upcall, the report has no
     * shallower frame to unwind to, and failing to deliver it terminates the process, so attempting
     * the upcall is never worse than giving up.
     */
    static void prepareStackForExceptionUpcall() {
        touchStackForUpcall(false);
    }

    private static void touchStackForUpcall(boolean failIfNotFit) {
        if (ImageInfo.inImageRuntimeCode() && Platform.includedIn(Platform.WINDOWS.class)) {
            /*
             * This probe assumes its starting page is already committed or is the Windows guard
             * page. If a large Native Image frame has skipped the guard page, probing downward from
             * that frame cannot repair the gap (see GR-76181).
             * Volatile reads are neither removed nor reordered by the compiler, and unlike writes
             * they cannot corrupt live stack data when this method is inlined into a caller with a
             * large frame.
             */
            Pointer probeStart = StackValue.get(Long.BYTES);
            WordPointer stackLowLimit = StackValue.get(WordPointer.class);
            WordPointer stackHighLimit = StackValue.get(WordPointer.class);
            Kernel32.getCurrentThreadStackLimits(stackLowLimit, stackHighLimit);
            Pointer stackEnd = stackLowLimit.read();
            Pointer safeEnd = stackEnd.add(STACK_GUARD_SIZE);
            int probeSize = UPCALL_STACK_SIZE;
            if (probeStart.subtract(UPCALL_STACK_SIZE).belowThan(safeEnd)) {
                if (failIfNotFit) {
                    throw new StackOverflowError("Not enough stack space for an upcall into the host.");
                }
                probeSize = probeStart.aboveThan(safeEnd) ? (int) probeStart.subtract(safeEnd).rawValue() : -1;
            }
            for (int offset = 0; offset <= probeSize; offset += STACK_PROBE_STRIDE) {
                probeStart.readWordVolatile(-offset, LocationIdentity.ANY_LOCATION);
            }
        }
    }

    /**
     * Windows API functions used by {@link #prepareStackForUpcall()}.
     */
    @CContext(Kernel32.Directives.class)
    @Platforms(Platform.WINDOWS.class)
    private static final class Kernel32 {

        /**
         * Retrieves the boundaries of the stack reservation of the current thread. The function
         * neither blocks nor calls back to Java, so it is called without a thread state
         * transition.
         */
        @CFunction(value = "GetCurrentThreadStackLimits", transition = CFunction.Transition.NO_TRANSITION)
        static native void getCurrentThreadStackLimits(WordPointer lowLimit, WordPointer highLimit);

        static final class Directives implements CContext.Directives {

            @Override
            public boolean isInConfiguration() {
                return Platform.includedIn(Platform.WINDOWS.class);
            }
        }
    }

    /**
     * Creates an owned reference-array handle in a previously unused slot. If storing fails, the
     * handle is not visible to the caller's rollback scan and must be released here instead.
     */
    public static void storeNewHandle(MemorySegment handles, int index, Object value) {
        long handle = ReferenceHandles.create(value);
        try {
            handles.setAtIndex(ValueLayout.JAVA_LONG, index, handle);
        } catch (Throwable failure) {
            if (handle != 0L) {
                ReferenceHandles.remove(handle);
            }
            throw failure;
        }
    }

    /**
     * Releases the caller-owned handles in a partially populated, zero-initialized argument
     * segment. Used only on failure before transfer to the peer.
     */
    public static void releaseUntransferredHandles(MemorySegment handles) {
        if (handles != null) {
            long count = handles.byteSize() / Long.BYTES;
            for (long i = 0; i < count; i++) {
                long handle = handles.getAtIndex(ValueLayout.JAVA_LONG, i);
                if (handle != 0L) {
                    ReferenceHandles.remove(handle);
                }
            }
        }
    }

    /**
     * Releases the caller-owned handles in a partially populated argument array before transfer.
     */
    public static void releaseUntransferredHandles(long[] handles) {
        if (handles != null) {
            for (long handle : handles) {
                if (handle != 0L) {
                    ReferenceHandles.remove(handle);
                }
            }
        }
    }

    /**
     * Resolves a required native symbol in an isolate library.
     *
     * @param lookup the lookup used to resolve the symbol
     * @param name the native symbol name
     * @return the segment representing the symbol's address
     * @throws NoSuchElementException if the lookup does not resolve the symbol
     */
    public static MemorySegment findSymbol(SymbolLookup lookup, String name) {
        return lookup.find(name).orElseThrow(() -> new NoSuchElementException(String.format("Symbol %s not found in the isolate library.", name)));
    }

    /**
     * Allocates a segment containing the array's values using one {@link ValueLayout#JAVA_BOOLEAN}
     * per element. The allocator controls the lifetime of the returned segment.
     *
     * @param allocator the allocator for the segment
     * @param source the array to copy
     * @return the newly allocated segment
     * @throws NullPointerException if either argument is null
     */
    public static MemorySegment allocateFrom(SegmentAllocator allocator, boolean[] source) {
        MemorySegment segment = allocator.allocate(ValueLayout.JAVA_BOOLEAN, source.length);
        copy(source, 0, segment, 0, source.length);
        return segment;
    }

    /**
     * Copies a segment into a new boolean array, interpreting each byte using
     * {@link ValueLayout#JAVA_BOOLEAN}. Null array handling is the caller's responsibility;
     * a zero-sized segment produces an empty array.
     *
     * @param source the sized segment to copy
     * @return an array containing the segment's boolean values
     * @throws NullPointerException if {@code source} is null
     * @throws ArithmeticException if the segment's size exceeds {@link Integer#MAX_VALUE}
     * @throws IllegalStateException if a memory access fails because the segment's scope is closed
     * @throws WrongThreadException if a memory access is attempted from a thread that cannot access
     *             the segment
     */
    public static boolean[] toBooleanArray(MemorySegment source) {
        boolean[] array = new boolean[Math.toIntExact(source.byteSize())];
        copy(source, 0, array, 0, array.length);
        return array;
    }

    /**
     * Copies boolean array elements into a segment using {@link ValueLayout#JAVA_BOOLEAN}. Both
     * ranges are checked before copying any elements.
     *
     * @param source the source array
     * @param sourceIndex the source element index
     * @param destination the destination segment
     * @param destinationOffset the destination byte offset
     * @param length the number of boolean elements to copy
     * @throws NullPointerException if the array or segment is null
     * @throws IndexOutOfBoundsException if either range is out of bounds or {@code length} is negative
     * @throws IllegalArgumentException if the destination is read-only
     * @throws IllegalStateException if a memory access fails because the segment's scope is closed
     * @throws WrongThreadException if a memory access is attempted from a thread that cannot access
     *             the segment
     */
    public static void copy(boolean[] source, int sourceIndex, MemorySegment destination, long destinationOffset, int length) {
        Objects.checkFromIndexSize(sourceIndex, length, source.length);
        Objects.checkFromIndexSize(destinationOffset, length, destination.byteSize());
        if (destination.isReadOnly()) {
            throw new IllegalArgumentException("Destination segment is read-only");
        }
        for (int i = 0; i < length; i++) {
            destination.set(ValueLayout.JAVA_BOOLEAN, destinationOffset + i, source[sourceIndex + i]);
        }
    }

    /**
     * Copies segment contents into a boolean array using {@link ValueLayout#JAVA_BOOLEAN}. Both
     * ranges are checked before copying any elements.
     *
     * @param source the source segment
     * @param sourceOffset the source byte offset
     * @param destination the destination array
     * @param destinationIndex the destination element index
     * @param length the number of boolean elements to copy
     * @throws NullPointerException if the array or segment is null
     * @throws IndexOutOfBoundsException if either range is out of bounds or {@code length} is negative
     * @throws IllegalStateException if a memory access fails because the segment's scope is closed
     * @throws WrongThreadException if a memory access is attempted from a thread that cannot access
     *             the segment
     */
    public static void copy(MemorySegment source, long sourceOffset, boolean[] destination, int destinationIndex, int length) {
        Objects.checkFromIndexSize(destinationIndex, length, destination.length);
        Objects.checkFromIndexSize(sourceOffset, length, source.byteSize());
        for (int i = 0; i < length; i++) {
            destination[destinationIndex + i] = source.get(ValueLayout.JAVA_BOOLEAN, sourceOffset + i);
        }
    }

    /**
     * Rethrows an unchecked foreign invocation failure or wraps a checked failure in an
     * {@link AssertionError}.
     * <p>
     * Runtime exceptions and errors are rethrown unchanged. This method never returns normally; its
     * return type allows callers to use {@code throw handleInvokeException(exception)}.
     *
     * @param exception the failure caught when invoking a foreign method handle
     * @return never returns normally
     * @throws RuntimeException if {@code exception} is a runtime exception
     * @throws Error if {@code exception} is an error
     * @throws AssertionError if {@code exception} is neither a runtime exception nor an error
     */
    public static RuntimeException handleInvokeException(Throwable exception) {
        if (exception instanceof RuntimeException runtimeException) {
            throw runtimeException;
        } else if (exception instanceof Error error) {
            throw error;
        } else {
            throw new AssertionError("Unexpected checked exception from foreign MethodHandle invoke.", exception);
        }
    }
}
