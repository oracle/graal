/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.truffle.api.strings;

import static com.oracle.truffle.api.strings.TStringInternalNodes.CodePointIndexToRaw.codePointIndexToRaw;
import static com.oracle.truffle.api.strings.TStringUnsafe.byteArrayBaseOffset;

import java.lang.ref.Reference;
import java.util.Arrays;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.NeverDefault;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.api.strings.TruffleString.AsTruffleStringNode;
import com.oracle.truffle.api.strings.TruffleString.Encoding;

/**
 * Represents a mutable variant of a {@link TruffleString}. This class also accepts all operations
 * of TruffleString. This class is not thread-safe and allows overwriting bytes in its internal byte
 * array or native pointer via {@link WriteByteNode}. The internal array or native pointer may also
 * be modified externally, but the corresponding MutableTruffleString must be notified of this via
 * {@link #notifyExternalMutation()}. MutableTruffleString is not a Truffle interop type, and must
 * be converted to an immutable {@link TruffleString} via {@link AsTruffleStringNode} before passing
 * a language boundary.
 *
 * @see TruffleString
 * @since 22.1
 */
public final class MutableTruffleString extends AbstractTruffleString {

    private MutableTruffleString(Object data, int offset, int length, int stride, int codePointLength, Encoding encoding) {
        super(data, offset, length, stride, encoding, 0, codePointLength, TSCodeRange.getUnknownCodeRangeForEncoding(encoding.id), 0);
        assert data instanceof byte[] || data instanceof NativePointer;
    }

    private static MutableTruffleString create(Object data, int offset, int length, Encoding encoding) {
        final int codePointLength;
        if (encoding.isFixedWidth()) {
            codePointLength = encoding.isSupported() ? length : length / JCodings.getInstance().minLength(encoding);
        } else {
            codePointLength = -1;
        }
        MutableTruffleString string = new MutableTruffleString(data, offset, length, encoding.naturalStride, codePointLength, encoding);
        if (AbstractTruffleString.DEBUG_ALWAYS_CREATE_JAVA_STRING) {
            string.toJavaStringUncached();
        }
        return string;
    }

    void invalidateCachedAttributes() {
        boolean isFixedWidth = Encoding.isFixedWidth(encoding());
        if (!isFixedWidth) {
            invalidateCodePointLength();
        }
        invalidateCodeRange();
        invalidateContentDependentAttributes();
    }

    /**
     * Invalidates the cached attributes which depend on the exact contents of the string, and so
     * must be invalidated on every write, even if the code range and the code point length are
     * known to be unaffected by it.
     */
    void invalidateContentDependentAttributes() {
        invalidateHashCode();
        if (data() instanceof NativePointer) {
            ((NativePointer) data()).invalidateCachedByteArray();
        }
    }

    /**
     * Notify this mutable string of an external modification of its internal content. This method
     * must be called after every direct write (not via {@link WriteByteNode}) to the byte array or
     * native pointer the string is using as internal storage. Exemplary usage scenario: Suppose a
     * {@link MutableTruffleString} was created by wrapping a native pointer via
     * {@link FromNativePointerNode}. If the native pointer is passed to a native function that may
     * modify the pointer's contents, this method must be called afterwards, to ensure consistency.
     *
     * @since 22.1
     */
    public void notifyExternalMutation() {
        invalidateCachedAttributes();
    }

    /**
     * Node to create a new {@link MutableTruffleString} from a byte array. See
     * {@link #execute(byte[], int, int, TruffleString.Encoding, boolean)} for details.
     *
     * @since 22.1
     */
    public abstract static class FromByteArrayNode extends AbstractPublicNode {

        FromByteArrayNode() {
        }

        /**
         * Creates a new {@link MutableTruffleString} from a byte array. The array content is
         * assumed to be encoded in the given encoding already. This operation allows non-copying
         * string creation, i.e. the array parameter can be used directly by passing
         * {@code copy = false}. If the array is modified after non-copying string creation, the
         * string must be notified of this via {@link MutableTruffleString#notifyExternalMutation()}
         * .
         *
         * @since 22.1
         */
        public abstract MutableTruffleString execute(byte[] value, int byteOffset, int byteLength, Encoding encoding, boolean copy);

        @Specialization
        static MutableTruffleString fromByteArray(byte[] value, int byteOffset, int byteLength, Encoding enc, boolean copy) {
            checkArrayRange(value, byteOffset, byteLength);
            checkByteLength(byteLength, enc);
            final byte[] array;
            final int offset;
            if (copy) {
                array = Arrays.copyOfRange(value, byteOffset, byteOffset + byteLength);
                offset = 0;
            } else {
                array = value;
                offset = byteOffset;
            }
            return MutableTruffleString.create(array, offset, byteLength >> enc.naturalStride, enc);
        }

        /**
         * Create a new {@link FromByteArrayNode}.
         *
         * @since 22.1
         */
        @NeverDefault
        public static FromByteArrayNode create() {
            return MutableTruffleStringFactory.FromByteArrayNodeGen.create();
        }

        /**
         * Get the uncached version of {@link FromByteArrayNode}.
         *
         * @since 22.1
         */
        public static FromByteArrayNode getUncached() {
            return MutableTruffleStringFactory.FromByteArrayNodeGen.getUncached();
        }
    }

    /**
     * Shorthand for calling the uncached version of {@link FromByteArrayNode}.
     *
     * @since 22.1
     */
    @TruffleBoundary
    public static MutableTruffleString fromByteArrayUncached(byte[] value, int byteOffset, int byteLength, Encoding encoding, boolean copy) {
        return FromByteArrayNode.getUncached().execute(value, byteOffset, byteLength, encoding, copy);
    }

    /**
     * Node to create a new {@link MutableTruffleString} from an interop object representing a
     * native pointer. See {@link #execute(Object, int, int, TruffleString.Encoding, boolean)} for
     * details.
     *
     * @since 22.1
     */
    public abstract static class FromNativePointerNode extends AbstractPublicNode {

        FromNativePointerNode() {
        }

        /**
         * Create a new {@link MutableTruffleString} from an interop object representing a native
         * pointer ({@code isPointer(pointerObject)} must return {@code true}). The pointer is
         * immediately unboxed with ({@code asPointer(pointerObject)}) and saved until the end of
         * the string's lifetime, i.e. {@link MutableTruffleString} assumes that the pointer address
         * does not change. The pointer's content is assumed to be encoded in the given encoding
         * already. If {@code copy} is {@code false}, the native pointer is used directly as the new
         * string's backing storage. Caution: If the pointer's content is modified after string
         * creation, the string must be notified of this via
         * {@link MutableTruffleString#notifyExternalMutation()}.
         *
         * <p>
         * <b>WARNING:</b> {@link MutableTruffleString} cannot reason about the lifetime of the
         * native pointer, so it is up to the user to <b>make sure that the native pointer is valid
         * to access and not freed as long the {@code pointerObject} is alive</b> (if {@code copy}
         * is {@code false}). To help with this the MutableTruffleString keeps a reference to the
         * given {@code pointerObject}, so the {@code pointerObject} is kept alive at least as long
         * as the MutableTruffleString is used. In order to be able to use the string past the
         * native pointer's life time, convert it to a managed string via
         * {@link MutableTruffleString.AsManagedNode} <b>before the native pointer is freed</b>.
         * </p>
         *
         * <p>
         * Since GraalVM version 25.1, the native pointer may also be passed as a boxed long value
         * in place of {@code pointerObject}. Note that in this case, the resulting
         * {@link MutableTruffleString} cannot keep a reference an associated object for life-time
         * tracking. The user is responsible for making sure the native buffer is not freed as long
         * as the {@link MutableTruffleString} object is alive.
         * </p>
         *
         * <p>
         * If {@code copy} is {@code true}, the pointer's contents are copied to a Java byte array,
         * and the pointer can be freed safely after the operation completes.
         * </p>
         * This operation requires native access permissions
         * ({@code TruffleLanguage.Env#isNativeAccessAllowed()}).
         *
         * @since 22.1
         */
        public abstract MutableTruffleString execute(Object pointerObject, int byteOffset, int byteLength, Encoding encoding, boolean copy);

        @Specialization
        MutableTruffleString fromNativePointer(Object pointerObject, int byteOffset, int byteLength, Encoding enc, boolean copy,
                        @Cached(value = "createInteropLibrary()", uncached = "getUncachedInteropLibrary()") Node interopLibrary,
                        @Cached InlinedConditionProfile rawPointerProfile,
                        @Cached InlinedBranchProfile outOfMemoryProfile) {
            checkByteLength(byteLength, enc);
            if (Integer.compareUnsigned(byteLength, TStringConstants.MAX_ARRAY_SIZE) > 0) {
                outOfMemoryProfile.enter(this);
                throw InternalErrors.outOfMemory();
            }
            NativePointer nativePointer = NativePointer.create(this, pointerObject, interopLibrary, rawPointerProfile);
            final Object data;
            final int offset;
            if (copy) {
                data = TStringOps.arraycopyOfWithStride(this, null, nativePointer.pointer + byteOffset, byteLength, 0, byteLength, 0);
                offset = 0;
            } else {
                data = nativePointer;
                offset = byteOffset;
            }
            return MutableTruffleString.create(data, offset, byteLength >> enc.naturalStride, enc);
        }

        /**
         * Create a new {@link FromNativePointerNode}.
         *
         * @since 22.1
         */
        @NeverDefault
        public static FromNativePointerNode create() {
            return MutableTruffleStringFactory.FromNativePointerNodeGen.create();
        }

        /**
         * Get the uncached version of {@link FromNativePointerNode}.
         *
         * @since 22.1
         */
        public static FromNativePointerNode getUncached() {
            return MutableTruffleStringFactory.FromNativePointerNodeGen.getUncached();
        }
    }

    /**
     * Shorthand for calling the uncached version of {@link FromNativePointerNode}.
     *
     * @since 22.1
     */
    @TruffleBoundary
    public static MutableTruffleString fromNativePointerUncached(Object pointerObject, int byteOffset, int byteLength, Encoding encoding, boolean copy) {
        return FromNativePointerNode.getUncached().execute(pointerObject, byteOffset, byteLength, encoding, copy);
    }

    /**
     * Node to get a {@link AbstractTruffleString} as a {@link MutableTruffleString}. See
     * {@link #execute(AbstractTruffleString, TruffleString.Encoding)} for details.
     *
     * @since 22.1
     */
    public abstract static class AsMutableTruffleStringNode extends AbstractPublicNode {

        AsMutableTruffleStringNode() {
        }

        /**
         * If the given string is already a {@link MutableTruffleString}, return it. If it is a
         * {@link TruffleString}, create a new {@link MutableTruffleString}, copying the immutable
         * string's contents.
         *
         * @since 22.1
         */
        public abstract MutableTruffleString execute(AbstractTruffleString a, Encoding expectedEncoding);

        @Specialization
        static MutableTruffleString mutable(MutableTruffleString a, Encoding expectedEncoding) {
            a.checkEncoding(expectedEncoding);
            return a;
        }

        @Specialization
        static MutableTruffleString fromTruffleString(TruffleString a, Encoding expectedEncoding,
                        @Bind Node node,
                        @Cached InlinedConditionProfile managedProfileA,
                        @Cached InlinedConditionProfile nativeProfileA,
                        @Cached InlinedBranchProfile outOfMemoryProfile) {
            return createCopying(node, a, expectedEncoding, managedProfileA, nativeProfileA, outOfMemoryProfile);
        }

        /**
         * Create a new {@link AsMutableTruffleStringNode}.
         *
         * @since 22.1
         */
        @NeverDefault
        public static AsMutableTruffleStringNode create() {
            return MutableTruffleStringFactory.AsMutableTruffleStringNodeGen.create();
        }

        /**
         * Get the uncached version of {@link AsMutableTruffleStringNode}.
         *
         * @since 22.1
         */
        public static AsMutableTruffleStringNode getUncached() {
            return MutableTruffleStringFactory.AsMutableTruffleStringNodeGen.getUncached();
        }
    }

    /**
     * Node to get the given {@link AbstractTruffleString} as a managed
     * {@link MutableTruffleString}, meaning that the resulting string's backing memory is not a
     * native pointer. See {@link #execute(AbstractTruffleString, TruffleString.Encoding)} for
     * details.
     *
     * @since 22.1
     */
    public abstract static class AsManagedNode extends AbstractPublicNode {

        AsManagedNode() {
        }

        /**
         * If the given string is already a managed (i.e. not backed by a native pointer) string,
         * return it. Otherwise, copy the string's native pointer content into a Java byte array and
         * return a new string backed by the byte array.
         *
         * @since 22.1
         */
        public abstract MutableTruffleString execute(AbstractTruffleString a, Encoding expectedEncoding);

        @Specialization(guards = "!a.isNative()")
        static MutableTruffleString mutable(MutableTruffleString a, Encoding expectedEncoding) {
            a.checkEncoding(expectedEncoding);
            return a;
        }

        @Specialization(guards = "a.isNative() || a.isImmutable()")
        static MutableTruffleString fromTruffleString(AbstractTruffleString a, Encoding expectedEncoding,
                        @Bind Node node,
                        @Cached InlinedConditionProfile managedProfileA,
                        @Cached InlinedConditionProfile nativeProfileA,
                        @Cached InlinedBranchProfile outOfMemoryProfile) {
            return createCopying(node, a, expectedEncoding, managedProfileA, nativeProfileA, outOfMemoryProfile);
        }

        /**
         * Create a new {@link AsManagedNode}.
         *
         * @since 22.1
         */
        @NeverDefault
        public static AsManagedNode create() {
            return MutableTruffleStringFactory.AsManagedNodeGen.create();
        }

        /**
         * Get the uncached version of {@link AsManagedNode}.
         *
         * @since 22.1
         */
        public static AsManagedNode getUncached() {
            return MutableTruffleStringFactory.AsManagedNodeGen.getUncached();
        }
    }

    /**
     * Node to write a byte into a mutable string.
     *
     * @since 22.1
     */
    public abstract static class WriteByteNode extends AbstractPublicNode {

        WriteByteNode() {
        }

        /**
         * Writes a byte into the given mutable string.
         *
         * @since 22.1
         */
        public abstract void execute(MutableTruffleString a, int byteIndex, byte value, Encoding expectedEncoding);

        @Specialization
        void writeByte(MutableTruffleString a, int byteIndex, byte value, Encoding expectedEncoding,
                        @Cached InlinedConditionProfile managedProfileA,
                        @Cached InlinedConditionProfile keepCodeRangeProfile) {
            a.checkEncoding(expectedEncoding);
            Object dataA = a.data();
            try {
                final byte[] arrayA;
                final long addOffsetA;
                if (managedProfileA.profile(this, dataA instanceof byte[])) {
                    arrayA = (byte[]) dataA;
                    addOffsetA = byteArrayBaseOffset();
                } else {
                    arrayA = null;
                    addOffsetA = NativePointer.unwrap(dataA);
                }
                final long offsetA = a.offset() + addOffsetA;
                final int lengthA = a.length();
                final int strideA = a.stride();
                int byteLength = lengthA << strideA;
                TruffleString.boundsCheckI(byteIndex, byteLength);
                TStringOps.writeS0(arrayA, offsetA, byteLength, byteIndex, value);
                if (keepCodeRangeProfile.profile(this, strideA == 0 && TSCodeRange.is7Bit(a.codeRange()) && value >= 0)) {
                    // The string remains 7-bit, so the code range and the code point length are
                    // still valid, but all other cached attributes depend on the contents.
                    a.invalidateContentDependentAttributes();
                } else {
                    a.invalidateCachedAttributes();
                }
            } finally {
                Reference.reachabilityFence(dataA);
            }
        }

        /**
         * Create a new {@link WriteByteNode}.
         *
         * @since 22.1
         */
        @NeverDefault
        public static WriteByteNode create() {
            return MutableTruffleStringFactory.WriteByteNodeGen.create();
        }

        /**
         * Get the uncached version of {@link WriteByteNode}.
         *
         * @since 22.1
         */
        public static WriteByteNode getUncached() {
            return MutableTruffleStringFactory.WriteByteNodeGen.getUncached();
        }
    }

    /**
     * Shorthand for calling the uncached version of {@link WriteByteNode}.
     *
     * @since 22.1
     */
    @TruffleBoundary
    public void writeByteUncached(int byteIndex, byte value, Encoding expectedEncoding) {
        WriteByteNode.getUncached().execute(this, byteIndex, value, expectedEncoding);
    }

    /**
     * Node to create a new {@link MutableTruffleString} by concatenating two strings.
     *
     * @since 22.1
     */
    public abstract static class ConcatNode extends AbstractPublicNode {

        ConcatNode() {
        }

        /**
         * Creates a new {@link MutableTruffleString} by concatenating two strings. The
         * concatenation is performed eagerly since return value is mutable.
         *
         * @since 22.1
         */
        public abstract MutableTruffleString execute(AbstractTruffleString a, AbstractTruffleString b, Encoding expectedEncoding);

        @Specialization
        final MutableTruffleString concat(AbstractTruffleString a, AbstractTruffleString b, Encoding expectedEncoding,
                        @Cached InlinedConditionProfile managedProfileA,
                        @Cached InlinedConditionProfile nativeProfileA,
                        @Cached InlinedConditionProfile managedProfileB,
                        @Cached InlinedConditionProfile nativeProfileB,
                        @Cached InlinedBranchProfile outOfMemoryProfile) {
            a.checkEncoding(expectedEncoding);
            b.checkEncoding(expectedEncoding);

            Object dataA = a.data();
            Object dataB = b.data();
            try {
                final byte[] arrayA;
                final byte[] arrayB;
                final long addOffsetA;
                final long addOffsetB;
                if (managedProfileA.profile(this, dataA instanceof byte[])) {
                    arrayA = (byte[]) dataA;
                    addOffsetA = byteArrayBaseOffset();
                } else if (nativeProfileA.profile(this, dataA instanceof NativePointer)) {
                    arrayA = null;
                    addOffsetA = NativePointer.unwrap(dataA);
                } else {
                    arrayA = a.materializeLazy(this, dataA);
                    addOffsetA = byteArrayBaseOffset();
                }
                final long offsetA = a.offset() + addOffsetA;
                final int lengthA = a.length();
                final int strideA = a.stride();
                if (managedProfileB.profile(this, dataB instanceof byte[])) {
                    arrayB = (byte[]) dataB;
                    addOffsetB = byteArrayBaseOffset();
                } else if (nativeProfileB.profile(this, dataB instanceof NativePointer)) {
                    arrayB = null;
                    addOffsetB = NativePointer.unwrap(dataB);
                } else {
                    arrayB = b.materializeLazy(this, dataB);
                    addOffsetB = byteArrayBaseOffset();
                }
                final long offsetB = b.offset() + addOffsetB;
                final int lengthB = b.length();
                final int strideB = b.stride();

                int length = TruffleString.ConcatNode.addByteLengths(this, lengthA, lengthB, expectedEncoding.naturalStride, outOfMemoryProfile);
                int offset = 0;
                byte[] array = TStringInternalNodes.concatMaterializeBytes(this,
                                arrayA, offsetA, lengthA, strideA,
                                arrayB, offsetB, lengthB, strideB, expectedEncoding, length, expectedEncoding.naturalStride);
                return MutableTruffleString.create(array, offset, length, expectedEncoding);
            } finally {
                Reference.reachabilityFence(dataA);
                Reference.reachabilityFence(dataB);
            }
        }

        /**
         * Create a new {@link ConcatNode}.
         *
         * @since 22.1
         */
        @NeverDefault
        public static ConcatNode create() {
            return MutableTruffleStringFactory.ConcatNodeGen.create();
        }

        /**
         * Get the uncached version of {@link ConcatNode}.
         *
         * @since 22.1
         */
        public static ConcatNode getUncached() {
            return MutableTruffleStringFactory.ConcatNodeGen.getUncached();
        }
    }

    /**
     * Shorthand for calling the uncached version of {@link ConcatNode}.
     *
     * @since 22.1
     */
    @TruffleBoundary
    public MutableTruffleString concatUncached(AbstractTruffleString b, Encoding expectedEncoding) {
        return ConcatNode.getUncached().execute(this, b, expectedEncoding);
    }

    /**
     * Node to create a new mutable substring of a string. See
     * {@link #execute(AbstractTruffleString, int, int, TruffleString.Encoding)} for details.
     *
     * @since 22.1
     */
    public abstract static class SubstringNode extends AbstractPublicNode {

        SubstringNode() {
        }

        /**
         * Create a new mutable substring of {@code a}, starting from {@code fromIndex}, with length
         * {@code length}. The substring is performed eagerly since return value is mutable.
         *
         * @since 22.1
         */
        public abstract MutableTruffleString execute(AbstractTruffleString a, int fromIndex, int length, Encoding expectedEncoding);

        @Specialization
        MutableTruffleString substring(AbstractTruffleString a, int fromIndex, int length, Encoding encoding,
                        @Cached InlinedConditionProfile managedProfileA,
                        @Cached InlinedConditionProfile nativeProfileA,
                        @Cached InlinedConditionProfile impreciseProfile,
                        @Cached InlinedConditionProfile calcCodePointLengthProfile,
                        @Cached InlinedConditionProfile fixedProfile,
                        @Cached InlinedConditionProfile validProfile,
                        @Cached InlinedBranchProfile outOfMemoryProfile,
                        @Cached TruffleString.CopyToByteArrayNode copyToByteArrayNode) {
            a.checkEncoding(encoding);
            Object dataA = a.data();
            try {
                final byte[] arrayA;
                final long addOffsetA;
                if (managedProfileA.profile(this, dataA instanceof byte[])) {
                    arrayA = (byte[]) dataA;
                    addOffsetA = byteArrayBaseOffset();
                } else if (nativeProfileA.profile(this, dataA instanceof NativePointer)) {
                    arrayA = null;
                    addOffsetA = NativePointer.unwrap(dataA);
                } else {
                    arrayA = a.materializeLazy(this, dataA);
                    addOffsetA = byteArrayBaseOffset();
                }
                final long offsetA = a.offset() + addOffsetA;
                final int lengthA = a.length();
                final int strideA = a.stride();

                a.boundsCheckRegion(this, arrayA, offsetA, fromIndex, length, encoding, calcCodePointLengthProfile);
                final int codeRangeA = TStringInternalNodes.getCodeRangeForIndexCalculation(this, a, arrayA, offsetA, encoding, impreciseProfile);
                int fromIndexRaw = codePointIndexToRaw(this, a, arrayA, offsetA, lengthA, strideA, codeRangeA, encoding, 0, fromIndex, length == 0, fixedProfile, validProfile);
                int lengthRaw = codePointIndexToRaw(this, a, arrayA, offsetA, lengthA, strideA, codeRangeA, encoding, fromIndexRaw, length, true, fixedProfile, validProfile);
                int stride = encoding.naturalStride;
                if (lengthRaw > (TStringConstants.MAX_ARRAY_SIZE >> stride)) {
                    outOfMemoryProfile.enter(this);
                    throw InternalErrors.outOfMemory();
                }
                return SubstringByteIndexNode.createSubstring(this, a, fromIndexRaw << stride, lengthRaw << stride, encoding, outOfMemoryProfile, copyToByteArrayNode);
            } finally {
                Reference.reachabilityFence(dataA);
            }
        }

        /**
         * Create a new {@link SubstringNode}.
         *
         * @since 22.1
         */
        @NeverDefault
        public static SubstringNode create() {
            return MutableTruffleStringFactory.SubstringNodeGen.create();
        }

        /**
         * Get the uncached version of {@link SubstringNode}.
         *
         * @since 22.1
         */
        public static SubstringNode getUncached() {
            return MutableTruffleStringFactory.SubstringNodeGen.getUncached();
        }
    }

    /**
     * Shorthand for calling the uncached version of {@link SubstringNode}.
     *
     * @since 22.1
     */
    @TruffleBoundary
    public MutableTruffleString substringUncached(int byteOffset, int byteLength, Encoding expectedEncoding) {
        return SubstringNode.getUncached().execute(this, byteOffset, byteLength, expectedEncoding);
    }

    /**
     * {@link SubstringNode}, but with byte indices.
     *
     * @since 22.1
     */
    public abstract static class SubstringByteIndexNode extends AbstractPublicNode {

        SubstringByteIndexNode() {
        }

        /**
         * {@link SubstringNode}, but with byte indices.
         *
         * @since 22.1
         */
        public abstract MutableTruffleString execute(AbstractTruffleString a, int byteOffset, int byteLength, Encoding expectedEncoding);

        @Specialization
        static MutableTruffleString substringByteIndex(AbstractTruffleString a, int byteOffset, int byteLength, Encoding expectedEncoding,
                        @Bind Node node,
                        @Cached InlinedBranchProfile outOfMemoryProfile,
                        @Cached TruffleString.CopyToByteArrayNode copyToByteArrayNode) {
            return createSubstring(node, a, byteOffset, byteLength, expectedEncoding, outOfMemoryProfile, copyToByteArrayNode);
        }

        static MutableTruffleString createSubstring(Node node, AbstractTruffleString a, int byteOffset, int byteLength, Encoding expectedEncoding,
                        InlinedBranchProfile outOfMemoryProfile, TruffleString.CopyToByteArrayNode copyToByteArrayNode) {
            a.checkEncoding(expectedEncoding);
            checkByteLength(byteLength, expectedEncoding);
            boundsCheckRawRegion(a.length(), rawIndex(byteOffset, expectedEncoding), rawIndex(byteLength, expectedEncoding));
            if (byteLength > TStringConstants.MAX_ARRAY_SIZE) {
                outOfMemoryProfile.enter(node);
                throw InternalErrors.outOfMemory();
            }
            final byte[] array = new byte[byteLength];
            copyToByteArrayNode.execute(a, byteOffset, array, 0, byteLength, expectedEncoding);
            return MutableTruffleString.create(array, 0, byteLength >> expectedEncoding.naturalStride, expectedEncoding);
        }

        /**
         * Create a new {@link SubstringByteIndexNode}.
         *
         * @since 22.1
         */
        @NeverDefault
        public static SubstringByteIndexNode create() {
            return MutableTruffleStringFactory.SubstringByteIndexNodeGen.create();
        }

        /**
         * Get the uncached version of {@link SubstringByteIndexNode}.
         *
         * @since 22.1
         */
        public static SubstringByteIndexNode getUncached() {
            return MutableTruffleStringFactory.SubstringByteIndexNodeGen.getUncached();
        }
    }

    /**
     * Shorthand for calling the uncached version of {@link SubstringByteIndexNode}.
     *
     * @since 22.1
     */
    @TruffleBoundary
    public MutableTruffleString substringByteIndexUncached(int byteOffset, int byteLength, Encoding expectedEncoding) {
        return SubstringByteIndexNode.getUncached().execute(this, byteOffset, byteLength, expectedEncoding);
    }

    /**
     * Node to get a given string in a specific encoding. See
     * {@link #execute(AbstractTruffleString, TruffleString.Encoding, TranscodingErrorHandler)} for
     * details.
     *
     * @since 22.1
     */
    public abstract static class SwitchEncodingNode extends AbstractPublicNode {

        SwitchEncodingNode() {
        }

        /**
         * Returns a version of string {@code a} that is encoded in the given encoding, which may be
         * the string itself or a converted version.
         * <p>
         * If no lossless conversion is possible, the string is converted on a best-effort basis; no
         * exception is thrown and characters which cannot be mapped in the target encoding are
         * replaced by {@code '\ufffd'} (for UTF-*) or {@code '?'}.
         *
         * @since 22.1
         */
        public final MutableTruffleString execute(AbstractTruffleString a, Encoding encoding) {
            return execute(a, encoding, TranscodingErrorHandler.DEFAULT);
        }

        /**
         * Returns a version of string {@code a} that is encoded in the given encoding, which may be
         * the string itself or a converted version. Transcoding errors are handled with
         * {@code errorHandler}.
         *
         * @since 23.1
         */
        public abstract MutableTruffleString execute(AbstractTruffleString a, Encoding encoding, TranscodingErrorHandler errorHandler);

        @SuppressWarnings("unused")
        @Specialization(guards = "a.isCompatibleToIntl(encoding)")
        static MutableTruffleString compatibleMutable(MutableTruffleString a, Encoding encoding, TranscodingErrorHandler errorHandler) {
            return a;
        }

        @Specialization(guards = "!a.isCompatibleToIntl(encoding) || a.isImmutable()")
        static MutableTruffleString transcodeAndCopy(AbstractTruffleString a, Encoding encoding, TranscodingErrorHandler errorHandler,
                        @Bind Node node,
                        @Cached TruffleString.InternalSwitchEncodingNode switchEncodingNode,
                        @Cached AsMutableTruffleStringNode asMutableTruffleStringNode) {
            TruffleString switched = switchEncodingNode.execute(node, a, encoding, errorHandler);
            return asMutableTruffleStringNode.execute(switched, encoding);
        }

        /**
         * Create a new {@link MutableTruffleString.SwitchEncodingNode}.
         *
         * @since 22.1
         */
        @NeverDefault
        public static MutableTruffleString.SwitchEncodingNode create() {
            return MutableTruffleStringFactory.SwitchEncodingNodeGen.create();
        }

        /**
         * Get the uncached version of {@link MutableTruffleString.SwitchEncodingNode}.
         *
         * @since 22.1
         */
        public static MutableTruffleString.SwitchEncodingNode getUncached() {
            return MutableTruffleStringFactory.SwitchEncodingNodeGen.getUncached();
        }
    }

    /**
     * Node to forcibly assign any encoding to a string. See
     * {@link #execute(AbstractTruffleString, TruffleString.Encoding, TruffleString.Encoding)} for
     * details.
     *
     * @since 22.1
     */
    public abstract static class ForceEncodingNode extends AbstractPublicNode {

        ForceEncodingNode() {
        }

        /**
         * Returns a version of string {@code a} assigned to the given encoding. If the string is
         * already in the given encoding, it is returned. Otherwise, a new string containing the
         * same (copied) bytes but assigned to the new encoding is returned. <b>This node does not
         * transcode the string's contents in any way, it is the "encoding-equivalent" to a C-style
         * reinterpret-cast.</b>
         *
         * @since 22.1
         */
        public abstract MutableTruffleString execute(AbstractTruffleString a, Encoding expectedEncoding, Encoding targetEncoding);

        @Specialization(guards = "a.isCompatibleToIntl(targetEncoding)")
        static MutableTruffleString compatible(MutableTruffleString a, Encoding expectedEncoding, @SuppressWarnings("unused") Encoding targetEncoding) {
            a.checkEncoding(expectedEncoding);
            return a;
        }

        @Specialization(guards = "!a.isCompatibleToIntl(targetEncoding) || a.isImmutable()")
        static MutableTruffleString reinterpret(AbstractTruffleString a, Encoding expectedEncoding, Encoding targetEncoding,
                        @Bind Node node,
                        @Cached InlinedConditionProfile managedProfileA,
                        @Cached InlinedConditionProfile nativeProfileA,
                        @Cached InlinedBranchProfile outOfMemoryProfile) {
            a.checkEncoding(expectedEncoding);
            Object dataA = a.data();
            try {
                final byte[] arrayA;
                final long addOffsetA;
                if (managedProfileA.profile(node, dataA instanceof byte[])) {
                    arrayA = (byte[]) dataA;
                    addOffsetA = byteArrayBaseOffset();
                } else if (nativeProfileA.profile(node, dataA instanceof NativePointer)) {
                    arrayA = null;
                    addOffsetA = NativePointer.unwrap(dataA);
                } else {
                    arrayA = a.materializeLazy(node, dataA);
                    addOffsetA = byteArrayBaseOffset();
                }
                final long offsetA = a.offset() + addOffsetA;
                final int lengthA = a.length();
                final int strideA = a.stride();
                if (lengthA > TStringConstants.MAX_ARRAY_SIZE >> expectedEncoding.naturalStride) {
                    outOfMemoryProfile.enter(node);
                    throw InternalErrors.outOfMemory();
                }
                int byteLength = lengthA << expectedEncoding.naturalStride;
                checkByteLength(byteLength, targetEncoding);
                final byte[] array = TStringOps.arraycopyOfWithStride(node, arrayA, offsetA, lengthA, strideA, byteLength >> expectedEncoding.naturalStride, expectedEncoding.naturalStride);
                return MutableTruffleString.create(array, 0, byteLength >> targetEncoding.naturalStride, targetEncoding);
            } finally {
                Reference.reachabilityFence(dataA);
            }
        }

        /**
         * Create a new {@link MutableTruffleString.ForceEncodingNode}.
         *
         * @since 22.1
         */
        @NeverDefault
        public static MutableTruffleString.ForceEncodingNode create() {
            return MutableTruffleStringFactory.ForceEncodingNodeGen.create();
        }

        /**
         * Get the uncached version of {@link MutableTruffleString.ForceEncodingNode}.
         *
         * @since 22.1
         */
        public static MutableTruffleString.ForceEncodingNode getUncached() {
            return MutableTruffleStringFactory.ForceEncodingNodeGen.getUncached();
        }
    }

    static MutableTruffleString createCopying(Node node, AbstractTruffleString a, Encoding encoding,
                    InlinedConditionProfile managedProfileA,
                    InlinedConditionProfile nativeProfileA,
                    InlinedBranchProfile outOfMemoryProfile) {
        if (a.length() > TStringConstants.MAX_ARRAY_SIZE >> encoding.naturalStride) {
            outOfMemoryProfile.enter(node);
            throw InternalErrors.outOfMemory();
        }
        return createCopying(node, a, encoding, a.byteLength(encoding), managedProfileA, nativeProfileA);
    }

    static MutableTruffleString createCopying(Node node, AbstractTruffleString a, Encoding targetEncoding, int byteLength,
                    InlinedConditionProfile managedProfileA,
                    InlinedConditionProfile nativeProfileA) {
        int strideB = targetEncoding.naturalStride;
        int lengthB = byteLength >> strideB;
        Object dataA = a.data();
        try {
            final byte[] arrayA;
            final long addOffsetA;
            if (managedProfileA.profile(node, dataA instanceof byte[])) {
                arrayA = (byte[]) dataA;
                addOffsetA = byteArrayBaseOffset();
            } else if (nativeProfileA.profile(node, dataA instanceof NativePointer)) {
                arrayA = null;
                addOffsetA = NativePointer.unwrap(dataA);
            } else {
                arrayA = a.materializeLazy(node, dataA);
                addOffsetA = byteArrayBaseOffset();
            }
            final long offsetA = a.offset() + addOffsetA;
            final int lengthA = a.length();
            final int strideA = a.stride();
            final byte[] array = TStringOps.arraycopyOfWithStride(node, arrayA, offsetA, lengthA, strideA, lengthB, strideB);
            return MutableTruffleString.create(array, 0, lengthB, targetEncoding);
        } finally {
            Reference.reachabilityFence(dataA);
        }
    }
}
