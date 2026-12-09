/*
 * Copyright (c) 2015, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.code;

import static com.oracle.svm.core.code.CodeInfoDecoder.FrameInfoState.NO_SUCCESSOR_INDEX_MARKER;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.EconomicSet;
import org.graalvm.collections.Equivalence;
import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.svm.core.CalleeSavedRegisters;
import com.oracle.svm.core.ReservedRegisters;
import com.oracle.svm.guest.staging.core.c.NonmovableArray;
import com.oracle.svm.core.c.NonmovableArrays;
import com.oracle.svm.core.code.CodeInfoEncoder.Counters;
import com.oracle.svm.core.code.CodeInfoEncoder.Encoders;
import com.oracle.svm.core.code.FrameInfoDecoder.ConstantAccess;
import com.oracle.svm.core.code.FrameInfoQueryResult.ValueInfo;
import com.oracle.svm.core.code.FrameInfoQueryResult.ValueType;
import com.oracle.svm.guest.staging.core.code.CodeInfo;
import com.oracle.svm.guest.staging.core.hub.LayoutEncoding;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.core.config.ObjectLayoutCompilerSupport;
import com.oracle.svm.core.encoder.SymbolEncoder;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.jvmci.shared.meta.SharedField;
import com.oracle.svm.jvmci.shared.meta.SharedMethod;
import com.oracle.svm.jvmci.shared.meta.SharedType;
import com.oracle.svm.guest.staging.core.nmt.NmtCategory;
import com.oracle.svm.core.util.ByteArrayReader;
import com.oracle.svm.core.util.HostedStringDeduplication;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAnnotationAccess;

import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.common.LIRKind;
import jdk.graal.compiler.core.common.NumUtil;
import jdk.graal.compiler.core.common.type.CompressibleConstant;
import jdk.graal.compiler.core.common.util.FrequencyEncoder;
import jdk.graal.compiler.core.common.util.TypeConversion;
import jdk.graal.compiler.core.common.util.UnsafeArrayTypeWriter;
import jdk.graal.compiler.debug.Assertions;
import jdk.graal.compiler.nodes.FrameState;
import jdk.internal.vm.annotation.Hidden;
import jdk.vm.ci.code.BytecodeFrame;
import jdk.vm.ci.code.DebugInfo;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.code.RegisterValue;
import jdk.vm.ci.code.StackLockValue;
import jdk.vm.ci.code.StackSlot;
import jdk.vm.ci.code.ValueUtil;
import jdk.vm.ci.code.VirtualObject;
import jdk.vm.ci.code.site.Infopoint;
import jdk.vm.ci.meta.AllocatableValue;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaValue;
import jdk.vm.ci.meta.ResolvedJavaMethod;

public class FrameInfoEncoder {

    /**
     * Specifies which local values and operand-stack values must survive compilation for runtime
     * frame consumers. Retention is decided per Java slot using the frame's method and immediate
     * inlined caller. Local and operand-stack indices are relative to their respective regions;
     * values of kind long or double occupy two slots. Monitor values are always retained
     * independently of this policy.
     */
    public interface ValueRetentionPolicy {
        ValueRetentionPolicy ALL = new ValueRetentionPolicy() {
            @Override
            public boolean retainLocalValue(ResolvedJavaMethod method, ResolvedJavaMethod caller, int localIndex) {
                return true;
            }

            @Override
            public boolean retainStackOperand(ResolvedJavaMethod method, ResolvedJavaMethod caller, int stackIndex) {
                return true;
            }
        };

        /**
         * Determines whether to retain the value in a local-variable slot.
         *
         * @param method the method whose frame contains the local
         * @param caller the immediate inlined caller, or {@code null} for the compilation root
         * @param localIndex the zero-based Java local-variable slot index
         * @return {@code true} if the local value must be retained
         */
        boolean retainLocalValue(ResolvedJavaMethod method, ResolvedJavaMethod caller, int localIndex);

        /**
         * Determines whether to retain the value in an operand-stack slot.
         *
         * @param method the method whose frame contains the operand
         * @param caller the immediate inlined caller, or {@code null} for the compilation root
         * @param stackIndex the zero-based Java slot index from the bottom of the operand stack,
         *            excluding local-variable slots
         * @return {@code true} if the stack operand must be retained
         */
        boolean retainStackOperand(ResolvedJavaMethod method, ResolvedJavaMethod caller, int stackIndex);

        /**
         * Determines whether to retain an entry in {@link BytecodeFrame#values}. Entries are ordered
         * as local-variable slots, operand-stack slots, then monitor values. Monitors are always
         * retained.
         *
         * @param frame the frame containing the value
         * @param valueIndex the index in {@link BytecodeFrame#values}
         * @return {@code true} if the value must be retained
         */
        default boolean retainValue(BytecodeFrame frame, int valueIndex) {
            if (valueIndex < frame.numLocals) {
                return retainLocalValue(frame.getMethod(), frame.caller() == null ? null : frame.caller().getMethod(), valueIndex);
            }
            return valueIndex >= frame.numLocals + frame.numStack ||
                            retainStackOperand(frame.getMethod(), frame.caller() == null ? null : frame.caller().getMethod(), valueIndex - frame.numLocals);
        }
    }

    public abstract static class Customization {

        /**
         * Hook for when a frame is registered for encoding.
         */
        @SuppressWarnings("unused")
        protected void recordFrame(ResolvedJavaMethod method, Infopoint infopoint, boolean isDeoptEntry) {

        }

        /**
         * Returns true if the method's deoptimization target should be saved within the debugInfo.
         */
        protected abstract boolean storeDeoptTargetMethod();

        /**
         * Returns true if the debugInfo should carry value information. The separate
         * {@link #getValueRetentionPolicy} contract specifies which locals and operand-stack values survive
         * compilation.
         *
         * @param method The method that contains the debugInfo.
         * @param infopoint The infopoint whose debugInfo that is considered for inclusion.
         * @param isDeoptEntry whether this infopoint is tied to a deoptimization entrypoint.
         */
        protected abstract boolean includeLocalValues(ResolvedJavaMethod method, Infopoint infopoint, boolean isDeoptEntry);

        /**
         * Returns the retention policy for the infopoint's entire inlined frame chain. Compilation
         * must apply this policy before register allocation; encoding only asserts that values
         * excluded by the policy have been removed. The default policy retains all values.
         *
         * @param method the compilation root containing the infopoint
         * @param infopoint the infopoint whose frame values are being encoded
         * @param isDeoptEntry whether the infopoint is a deoptimization entry point
         */
        @SuppressWarnings("unused")
        protected ValueRetentionPolicy getValueRetentionPolicy(ResolvedJavaMethod method, Infopoint infopoint, boolean isDeoptEntry) {
            return ValueRetentionPolicy.ALL;
        }

        /**
         * Returns true if the given debugInfo is a valid entry point for deoptimization (and not
         * just frame information for the purpose of debugging).
         *
         * @param method The method that contains the debugInfo.
         * @param compilation method compilation this infopoint is within.
         * @param infopoint The infopoint whose debugInfo that is considered for inclusion.
         */
        protected abstract boolean isDeoptEntry(ResolvedJavaMethod method, CompilationResult compilation, Infopoint infopoint);

        /**
         * Fills the FrameInfoQueryResult.source* fields.
         */
        protected abstract void fillSourceFields(ResolvedJavaMethod method, FrameInfoQueryResult resultFrameInfo);
    }

    public abstract static class SourceFieldsFromMethod extends Customization {
        private final HostedStringDeduplication stringTable = HostedStringDeduplication.singleton();
        private final SymbolEncoder encoder = SymbolEncoder.singleton();

        @Override
        protected void fillSourceFields(ResolvedJavaMethod method, FrameInfoQueryResult resultFrameInfo) {
            // The method table is built during encoding and the method id will be assigned then.
            resultFrameInfo.setSourceMethod(method);

            StackTraceElement source = method.asStackTraceElement(resultFrameInfo.getBci());
            resultFrameInfo.sourceLineNumber = source.getLineNumber();

            Class<?> sourceClass = getDeclaringJavaClass(method);
            /*
             * There is no need to have method names as interned strings. But at least sometimes the
             * StackTraceElement contains interned strings, so we un-intern these strings and
             * perform our own de-duplication.
             */
            boolean isHidden = isHiddenMethod(method);
            boolean isLambdaFormCompiled = ((SharedMethod) method).isLambdaFormCompiled();
            int sourceMethodFlags = computeSourceMethodFlags(method, isHidden, isLambdaFormCompiled);
            String methodSignature = method.getSignature().toMethodDescriptor();
            String sourceMethodName = stringTable.deduplicate(encoder.encodeMethod(source.getMethodName(), method.getDeclaringClass()), true);
            String sourceMethodSignature = CodeInfoEncoder.shouldEncodeMethodSignatureAndModifiers() ? stringTable.deduplicate(methodSignature, true) : methodSignature;
            resultFrameInfo.setSourceFields(sourceClass, sourceMethodName, sourceMethodSignature, sourceMethodFlags);
        }

        /**
         * Returns whether the encoded source frame should be hidden from stack walks. Subclasses
         * can extend the standard Java hidden-method test for generated methods that cannot carry
         * a {@link Hidden} annotation themselves.
         */
        protected boolean isHiddenMethod(ResolvedJavaMethod method) {
            return method.getDeclaringClass().isHidden() || GuestAnnotationAccess.isAnnotationPresent(method, Hidden.class);
        }

        /**
         * Computes the modifiers and internal flags stored for {@code method}. Subclasses may
         * override this to attach method-kind metadata needed when decoding frame information.
         */
        protected int computeSourceMethodFlags(ResolvedJavaMethod method, boolean isHidden, boolean isLambdaFormCompiled) {
            return FrameSourceInfo.MethodFlags.computeSourceMethodFlags(method.getModifiers(), isHidden, isLambdaFormCompiled);
        }

        protected abstract Class<?> getDeclaringJavaClass(ResolvedJavaMethod method);
    }

    public abstract static class SourceFieldsFromImage extends Customization {
        @Override
        protected void fillSourceFields(ResolvedJavaMethod method, FrameInfoQueryResult resultFrameInfo) {
            final int deoptOffsetInImage = ((SharedMethod) method).getImageCodeDeoptOffset();
            if (deoptOffsetInImage != 0) {
                CodeInfo codeInfo = CodeInfoTable.getImageCodeInfo((SharedMethod) method);
                CodeInfoQueryResult targetCodeInfo = CodeInfoTable.lookupDeoptimizationEntrypoint(codeInfo, deoptOffsetInImage, resultFrameInfo.encodedBci);
                if (targetCodeInfo != null) {
                    FrameInfoQueryResult targetFrameInfo = targetCodeInfo.getFrameInfo();
                    resultFrameInfo.sourceMethodId = targetFrameInfo.sourceMethodId;
                    resultFrameInfo.sourceLineNumber = targetFrameInfo.sourceLineNumber;
                }
            } else {
                /*
                 * GR-6000: Make this a hard error once all frame states are covered by
                 * DeoptEntries.
                 */
            }
        }
    }

    abstract static sealed class FrameData {
        protected long encodedFrameInfoIndex;
        protected final boolean isDefaultFrameData;
        protected final boolean isDeoptEntry;

        FrameData(boolean isDefaultFrameData, boolean isDeoptEntry) {
            this.isDefaultFrameData = isDefaultFrameData;
            this.isDeoptEntry = isDeoptEntry;
        }
    }

    /** References a source-only frame slice without retaining the temporary frame tree or compilation. */
    static final class CompactFrameData extends FrameData {
        final int frameSliceIndex;

        CompactFrameData(int frameSliceIndex, boolean isDefaultFrameData, boolean isDeoptEntry) {
            super(isDefaultFrameData, isDeoptEntry);
            assert frameSliceIndex >= 0;
            this.frameSliceIndex = frameSliceIndex;
        }
    }

    /** Construction state, retained through encoding only for frames with local values. */
    static final class FullFrameData extends FrameData {
        protected final DebugInfo debugInfo;
        protected final int totalFrameSize;
        protected final ValueInfo[][] virtualObjects;
        protected final FrameInfoQueryResult frame;

        FullFrameData(DebugInfo debugInfo, int totalFrameSize, ValueInfo[][] virtualObjects, boolean isDefaultFrameData, boolean isDeoptEntry) {
            super(isDefaultFrameData, isDeoptEntry);
            assert debugInfo != null || virtualObjects == null : debugInfo;
            this.debugInfo = debugInfo;
            this.totalFrameSize = totalFrameSize;
            this.virtualObjects = virtualObjects;
            this.frame = new FrameInfoQueryResult();
        }
    }

    /** Describes one source-only frame within a compressed frame slice. */
    record CompressedFrameData(
                    int methodId,
                    ResolvedJavaMethod sourceMethod, // for when methodId is not yet known (== 0)
                    Class<?> sourceClass,
                    String sourceMethodName,
                    String sourceMethodSignature,
                    int sourceMethodFlags,
                    int sourceLineNumber,
                    long encodedBci,
                    boolean isSliceEnd) {
    }

    /**
     * When the local values are not needed to be saved within the frame encoding, there can be
     * significant space savings via using an alternative encoding.
     *
     * Within the "compressed" encoding, only the following three values are saved for each frame:
     * <ol>
     * <li>index to source class</li>
     * <li>index to method name</li>
     * <li>source line number</li>
     * </ol>
     *
     * Due to inlining, multiple frames may represent a given {@link Infopoint}. Hence, for each
     * Infopoint, we call the frame(s) representing it a *frame slice*. During decoding, within the
     * compressed encoding the last frame of a given frame slice is indicated by reading a negative
     * source line number.
     *
     * Additional space is saved when multiple Infopoints' share frames and/or frame slices. First,
     * all Infopoints with identical frame slice information will point to the same compressed frame
     * encoding. In addition, if a frame is part of multiple (deduplicated) frame slices, then each
     * frame slice will hold a pointer to a *shared frame* instead of directly encode that frame's
     * information. Finally, if within all frame slices a shared frame always has the same successor
     * (i.e., a *unique successor*), then this information will be encoded within the shared frame
     * as an additional value. Shared frames which also contain a unique successor encode the method
     * name index as a negative value.
     *
     * Within the encoded frame metadata, frame slices stored in both the compressed and the
     * original (i.e., *uncompressed*) frame encoding can coexist. To differentiate between
     * compressed and uncompressed frame slices, uncompressed frame slices start with the
     * {@link FrameInfoDecoder#UNCOMPRESSED_FRAME_SLICE_MARKER}.
     */
    static final class CompressedFrameInfoEncodingMetadata {
        final List<CompressedFrameData> framesToEncode = new ArrayList<>();
        final EconomicMap<CompressedFrameData, Integer> framesToEncodeIndexMap = EconomicMap.create(Equivalence.DEFAULT);
        final List<List<CompressedFrameData>> frameSlices = new ArrayList<>();
        final EconomicMap<List<CompressedFrameData>, Integer> frameSliceIndexMap = EconomicMap.create(Equivalence.DEFAULT);
        final FrequencyEncoder<Integer> sliceFrequency = FrequencyEncoder.createEqualityEncoder();
        final Map<CompressedFrameData, Integer> frameSliceFrequency = new HashMap<>();
        final Map<CompressedFrameData, EconomicSet<CompressedFrameData>> frameSuccessorMap = new HashMap<>();
        final Map<CompressedFrameData, Integer> frameMaxHeight = new HashMap<>();

        boolean sealed = false;
        long[] encodedSliceIndexes;

        CompactFrameData addFrameSlice(FullFrameData data, List<CompressedFrameData> slice) {
            assert !sealed : "already sealed";
            assert !data.frame.hasLocalValueInfo() : "Only source-only frames may be compacted";
            assert data.virtualObjects == null : "Local-value metadata must remain available for encoding and verification";
            List<CompressedFrameData> frameSliceToEncode = new ArrayList<>();
            for (CompressedFrameData curFrame : slice) {
                if (!framesToEncodeIndexMap.containsKey(curFrame)) {
                    int frameIndex = framesToEncode.size();
                    framesToEncode.add(curFrame);
                    framesToEncodeIndexMap.put(curFrame, frameIndex);
                }
                CompressedFrameData frame = framesToEncode.get(framesToEncodeIndexMap.get(curFrame));
                frameSliceToEncode.add(frame);
            }
            if (!frameSliceIndexMap.containsKey(frameSliceToEncode)) {
                int frameSliceIndex = frameSlices.size();
                frameSlices.add(frameSliceToEncode);
                frameSliceIndexMap.put(frameSliceToEncode, frameSliceIndex);
                /*
                 * Since this is a newly introduced frame slice, the frameSliceFrequency,
                 * frameSuccessorMap, and frameMaxHeight metadata must be updated.
                 */
                CompressedFrameData prevFrame = null;
                int height = 0;
                for (CompressedFrameData frame : frameSliceToEncode) {
                    frameSliceFrequency.merge(frame, 1, Integer::sum);
                    if (prevFrame != null) {
                        frameSuccessorMap.compute(prevFrame, (_, v) -> {
                            EconomicSet<CompressedFrameData> callers;
                            if (v == null) {
                                callers = EconomicSet.create();
                            } else {
                                callers = v;
                            }
                            callers.add(frame);
                            return callers;
                        });
                    }
                    prevFrame = frame;
                    frameMaxHeight.put(frame, Integer.max(height, frameMaxHeight.getOrDefault(frame, 0)));
                    height++;
                }
            }
            Integer frameSliceIndex = frameSliceIndexMap.get(frameSliceToEncode);
            /* Verify canonical selection, not just conversion to the temporary slice. */
            assert verifyFrameSlice(data.frame, frameSlices.get(frameSliceIndex));
            sliceFrequency.addObject(frameSliceIndex);
            /* One small replacement lets the long-lived entry omit all full-frame fields. */
            return new CompactFrameData(frameSliceIndex, data.isDefaultFrameData, data.isDeoptEntry);
        }

        void encodeCompressedData(Runnable recordActivity, UnsafeArrayTypeWriter encodingBuffer, Encoders encoders) {
            assert !sealed : "already sealed";
            sealed = true;

            /*
             * First encode all shared frames.
             */
            EconomicMap<CompressedFrameData, Long> sharedEncodedFrameIndexMap = EconomicMap.create(Equivalence.DEFAULT);
            framesToEncode.stream().filter((f) -> frameSliceFrequency.get(f) > 1).sorted(
                            /*
                             * We want frames which are referenced frequently to be encoded first.
                             * If two frames have the same frequency, then the frame with the
                             * greater height is encoded first; this allows all unique shared frame
                             * successor values to be directly encoded in one pass.
                             */
                            (f1, f2) -> {
                                int result = -Integer.compare(frameSliceFrequency.get(f1), frameSliceFrequency.get(f2));
                                if (result == 0) {
                                    result = -Integer.compare(frameMaxHeight.get(f1), frameMaxHeight.get(f2));
                                }
                                recordActivity.run();
                                return result;
                            }).forEachOrdered((sharedFrame) -> {
                                assert !sharedEncodedFrameIndexMap.containsKey(sharedFrame) : sharedFrame;
                                sharedEncodedFrameIndexMap.put(sharedFrame, encodingBuffer.getBytesWritten());

                                // Determining the frame's unique successor index (if any).
                                final int uniqueSuccessorIndex;
                                CompressedFrameData uniqueSuccessor = getUniqueSuccessor(sharedFrame);
                                if (uniqueSuccessor != null) {
                                    // The unique successor is always encoded first due to sorting
                                    // by height.
                                    assert sharedEncodedFrameIndexMap.containsKey(uniqueSuccessor) : uniqueSuccessor;
                                    uniqueSuccessorIndex = NumUtil.safeToInt(sharedEncodedFrameIndexMap.get(uniqueSuccessor));
                                } else {
                                    uniqueSuccessorIndex = NO_SUCCESSOR_INDEX_MARKER;
                                }
                                encodeCompressedFrame(encodingBuffer, encoders, sharedFrame, uniqueSuccessorIndex);
                                recordActivity.run();
                            });

            /*
             * Next encode all frame slices. Frames which are shared by multiple slices will be
             * represented by pointers, while frames unique to this frame slice will be directly
             * encoded here.
             */
            encodedSliceIndexes = new long[frameSlices.size()];
            Arrays.fill(encodedSliceIndexes, -1);
            Integer[] sliceOrder = sliceFrequency.encodeAll(new Integer[sliceFrequency.getLength()]);
            for (Integer sliceIdx : sliceOrder) {
                recordActivity.run();
                assert encodedSliceIndexes[sliceIdx] == -1 : sliceIdx;

                List<CompressedFrameData> slice = frameSlices.get(sliceIdx);
                assert slice.size() > 0 : sliceIdx;
                /*
                 * If there does not need to be any unique slice state, i.e., all of the slice's
                 * state is walkable within the shared frame state, then the slice's initial shared
                 * frame can be directly pointed to.
                 */
                boolean directlyPointToSharedFrame = true;
                for (CompressedFrameData frame : slice) {
                    EconomicSet<CompressedFrameData> frameSuccessors = frameSuccessorMap.get(frame);
                    if (!sharedEncodedFrameIndexMap.containsKey(frame) || (frameSuccessors != null && frameSuccessors.size() != 1)) {
                        directlyPointToSharedFrame = false;
                        break;
                    }
                }
                if (directlyPointToSharedFrame) {
                    CompressedFrameData frame = slice.getFirst();
                    assert sharedEncodedFrameIndexMap.containsKey(frame) : frame;
                    encodedSliceIndexes[sliceIdx] = sharedEncodedFrameIndexMap.get(frame);
                } else {
                    /* Need to encode unique frames and pointers to shared frames. */
                    encodedSliceIndexes[sliceIdx] = encodingBuffer.getBytesWritten();
                    CompressedFrameData prevFrame = null;
                    boolean prevShared = false;
                    for (CompressedFrameData frame : slice) {
                        boolean sharedFrame = sharedEncodedFrameIndexMap.containsKey(frame);
                        if (prevShared && getUniqueSuccessor(prevFrame) != null) {
                            /*
                             * This shared frame is directly pointed for by the prior frame's unique
                             * shared frame successor. Therefore, we don't need to encode anything
                             * here.
                             */
                        } else {
                            if (sharedFrame) {
                                // Encode pointer to shared frame
                                int framePointer = NumUtil.safeToInt(sharedEncodedFrameIndexMap.get(frame));
                                encodingBuffer.putSV(encodeCompressedFirstEntry(framePointer, false));
                            } else {
                                // Encode unique frame
                                encodeCompressedFrame(encodingBuffer, encoders, frame, NO_SUCCESSOR_INDEX_MARKER);
                            }
                        }
                        prevShared = sharedFrame;
                        prevFrame = frame;
                    }
                }
            }
        }

        /**
         * @return frame's single successor, or {@code null} if the frame has either 0 or >1
         *         successor.
         */
        private CompressedFrameData getUniqueSuccessor(CompressedFrameData frame) {
            EconomicSet<CompressedFrameData> frameSuccessors = frameSuccessorMap.get(frame);
            if (frameSuccessors != null && frameSuccessors.size() == 1) {
                return frameSuccessors.iterator().next();
            }
            return null;
        }

        private static void encodeCompressedFrame(UnsafeArrayTypeWriter encodingBuffer, Encoders encoders, CompressedFrameData frame, int uniqueSuccessorIndex) {
            int methodId = frame.methodId;
            if (frame.sourceMethod != null) {
                assert methodId == 0;
                methodId = encoders.findMethodIndex(frame.sourceMethod, frame.sourceClass, frame.sourceMethodName, frame.sourceMethodSignature, frame.sourceMethodFlags, false);
            }

            encodingBuffer.putSV(encodeCompressedFirstEntry(methodId, true));
            boolean encodeUniqueSuccessor = uniqueSuccessorIndex != NO_SUCCESSOR_INDEX_MARKER;
            encodingBuffer.putSV(encodeCompressedSourceLineNumber(frame.sourceLineNumber, frame.isSliceEnd));
            encodingBuffer.putSV(encodeCompressedEncodedBci(frame.encodedBci, encodeUniqueSuccessor));
            if (encodeUniqueSuccessor) {
                encodingBuffer.putSV(uniqueSuccessorIndex);
            }
        }

        long getEncodingOffset(int sliceIndex) {
            assert sealed : this;
            assert encodedSliceIndexes[sliceIndex] != -1 : sliceIndex;
            return encodedSliceIndexes[sliceIndex];
        }

        /* Verifies encoding and decoding against the already-verified compressed representation. */
        boolean verifyCompressedFrameEncoding(CompactFrameData expectedData, FrameInfoQueryResult actualTopFrame, CodeInfo info, Encoders encoders) {
            List<CompressedFrameData> expectedSlice = frameSlices.get(expectedData.frameSliceIndex);
            int methodIdAddend = CodeInfoAccess.getMethodTableFirstId(info);
            FrameInfoQueryResult actualFrame = actualTopFrame;
            for (int i = 0; i < expectedSlice.size(); i++) {
                CompressedFrameData expectedFrame = expectedSlice.get(i);
                assert actualFrame != null : expectedFrame;
                assert !actualFrame.hasLocalValueInfo() : actualFrame;
                assert actualFrame.isDeoptEntry() == expectedData.isDeoptEntry : actualFrame;

                int expectedMethodId = expectedFrame.methodId();
                if (expectedFrame.sourceMethod() != null) {
                    assert expectedMethodId == 0 : expectedFrame;
                    expectedMethodId = encoders.findMethodIndex(expectedFrame.sourceMethod(),
                                    expectedFrame.sourceClass(),
                                    expectedFrame.sourceMethodName(),
                                    expectedFrame.sourceMethodSignature(),
                                    expectedFrame.sourceMethodFlags(),
                                    false);
                }
                assert expectedMethodId == (actualFrame.getSourceMethodId() - methodIdAddend) : actualFrame;
                assert expectedFrame.sourceLineNumber() == actualFrame.getSourceLineNumber() : actualFrame;
                assert expectedFrame.encodedBci() == actualFrame.getEncodedBci() : actualFrame;
                assert expectedFrame.isSliceEnd() == (i == expectedSlice.size() - 1) : expectedFrame;

                actualFrame = actualFrame.caller;
            }
            assert actualFrame == null : actualFrame;
            return true;
        }
    }

    private final Customization customization;

    private final List<FrameData> allDebugInfos;
    private final Encoders encoders;
    private final CompressedFrameInfoEncodingMetadata frameMetadata;
    private final ConstantAccess constantAccess;

    private final CalleeSavedRegisters calleeSavedRegisters;

    /** Verifies the conversion from the original frame tree to the compressed representation. */
    static boolean verifyFrameSlice(FrameInfoQueryResult topFrame, List<CompressedFrameData> slice) {
        int curIdx = 0;
        for (FrameInfoQueryResult cur = topFrame; cur != null; cur = cur.caller) {
            assert !cur.hasLocalValueInfo() : "Local values are not represented by a compressed frame slice";
            assert cur == topFrame || !cur.isDeoptEntry : "Deoptimization entry information for caller frames is not persisted";
            boolean isSliceEnd = (cur.caller == null);
            CompressedFrameData expected = new CompressedFrameData(cur.sourceMethodId, cur.getSourceMethod(), cur.getSourceClass(), cur.getSourceMethodName(),
                            cur.getSourceMethodSignature(), cur.getSourceMethodFlags(), cur.sourceLineNumber, cur.encodedBci, isSliceEnd);
            assert curIdx < slice.size() && expected.equals(slice.get(curIdx)) : expected;
            curIdx++;
        }
        assert slice.size() == curIdx : curIdx;
        return true;
    }

    protected FrameInfoEncoder(Customization customization, Encoders encoders, ConstantAccess constantAccess) {
        this.customization = customization;
        this.encoders = encoders;
        this.allDebugInfos = new ArrayList<>();
        this.frameMetadata = new CompressedFrameInfoEncodingMetadata();
        this.constantAccess = constantAccess;

        if (CalleeSavedRegisters.supportedByPlatform()) {
            calleeSavedRegisters = CalleeSavedRegisters.singleton();
        } else {
            calleeSavedRegisters = null;
        }
    }

    public ConstantAccess getConstantAccess() {
        return constantAccess;
    }

    protected FrameData addDebugInfo(ResolvedJavaMethod method, CompilationResult compilation, Infopoint infopoint, int totalFrameSize) {
        boolean isDeoptEntry = customization.isDeoptEntry(method, compilation, infopoint);
        customization.recordFrame(method, infopoint, isDeoptEntry);
        boolean includeLocalValues = customization.includeLocalValues(method, infopoint, isDeoptEntry);

        DebugInfo debugInfo = infopoint.debugInfo;
        ValueInfo[][] virtualObjects = includeLocalValues ? new ValueInfo[countVirtualObjects(debugInfo)][] : null;
        FullFrameData data = new FullFrameData(debugInfo, totalFrameSize, virtualObjects, false, isDeoptEntry);
        initializeFrameInfo(data.frame, data, debugInfo.frame(), isDeoptEntry, includeLocalValues, customization.getValueRetentionPolicy(method, infopoint, isDeoptEntry));

        List<CompressedFrameData> frameSlice = includeLocalValues ? null : new ArrayList<>();
        BytecodeFrame bytecodeFrame = debugInfo.frame();
        for (FrameInfoQueryResult resultFrame = data.frame; resultFrame != null; resultFrame = resultFrame.caller) {
            assert bytecodeFrame != null;
            customization.fillSourceFields(bytecodeFrame.getMethod(), resultFrame);

            if (resultFrame.getSourceMethod() != null) {
                assert resultFrame.sourceMethodId == 0;
                encoders.addMethod(resultFrame.getSourceMethod(), resultFrame.getSourceClass(), resultFrame.getSourceMethodName(), resultFrame.getSourceMethodSignature(),
                                resultFrame.getSourceMethodFlags());
            }

            // save encoding metadata
            assert resultFrame.hasLocalValueInfo() == includeLocalValues : resultFrame;
            if (!includeLocalValues) {
                CompressedFrameData frame = new CompressedFrameData(resultFrame.sourceMethodId, resultFrame.getSourceMethod(), resultFrame.getSourceClass(), resultFrame.getSourceMethodName(),
                                resultFrame.getSourceMethodSignature(), resultFrame.getSourceMethodFlags(), resultFrame.sourceLineNumber, resultFrame.encodedBci, (resultFrame.caller == null));
                frameSlice.add(frame);
            }

            bytecodeFrame = bytecodeFrame.caller();
        }
        /* Registration verifies the canonical slice before the temporary full entry is discarded. */
        FrameData result = includeLocalValues ? data : frameMetadata.addFrameSlice(data, frameSlice);
        allDebugInfos.add(result);
        return result;
    }

    FrameData addDefaultDebugInfo(ResolvedJavaMethod method, int totalFrameSize) {
        FullFrameData data = new FullFrameData(null, totalFrameSize, null, true, false);
        data.frame.encodedBci = FrameInfoEncoder.encodeBci(0, FrameState.StackState.BeforePop);
        customization.fillSourceFields(method, data.frame);
        // invalidate source line number
        data.frame.sourceLineNumber = -1;

        if (data.frame.getSourceMethod() != null) {
            assert data.frame.sourceMethodId == 0;
            encoders.addMethod(data.frame.getSourceMethod(), data.frame.getSourceClass(), data.frame.getSourceMethodName(), data.frame.getSourceMethodSignature(),
                            data.frame.getSourceMethodFlags());
        }

        // save encoding metadata
        CompressedFrameData frame = new CompressedFrameData(data.frame.sourceMethodId, data.frame.getSourceMethod(), data.frame.getSourceClass(), data.frame.getSourceMethodName(),
                        data.frame.getSourceMethodSignature(), data.frame.getSourceMethodFlags(), data.frame.sourceLineNumber, data.frame.encodedBci, true);
        CompactFrameData result = frameMetadata.addFrameSlice(data, List.of(frame));

        allDebugInfos.add(result);
        return result;
    }

    private static int countVirtualObjects(DebugInfo debugInfo) {
        /*
         * We want to know the highest virtual object id in use in this DebugInfo. For that, we have
         * to recursively visit all VirtualObject in all frames.
         */
        BitSet visitedVirtualObjects = new BitSet();
        for (BytecodeFrame frame = debugInfo.frame(); frame != null; frame = frame.caller()) {
            countVirtualObjects(frame.values, visitedVirtualObjects);
        }
        /* The highest set bit in the bitset is the maximum virtual object ID. */
        return visitedVirtualObjects.length();
    }

    private static void countVirtualObjects(JavaValue[] values, BitSet visitedVirtualObjects) {
        for (JavaValue value : values) {
            if (value instanceof VirtualObject virtualObject) {
                if (!visitedVirtualObjects.get(virtualObject.getId())) {
                    visitedVirtualObjects.set(virtualObject.getId());
                    countVirtualObjects(virtualObject.getValues(), visitedVirtualObjects);
                }
            }
        }
    }

    private void initializeFrameInfo(FrameInfoQueryResult frameInfo, FullFrameData data, BytecodeFrame frame, boolean isDeoptEntry, boolean needLocalValues, ValueRetentionPolicy retention) {
        if (frame.caller() != null) {
            assert !isDeoptEntry : "Deoptimization entry point information for caller frames is not encoded";
            frameInfo.caller = new FrameInfoQueryResult();
            initializeFrameInfo(frameInfo.caller, data, frame.caller(), false, needLocalValues, retention);
        }
        frameInfo.virtualObjects = data.virtualObjects;
        frameInfo.encodedBci = encodeBci(frame.getBCI(), FrameState.StackState.of(frame));
        frameInfo.isDeoptEntry = isDeoptEntry;

        ValueInfo[] valueInfos = null;
        SharedMethod method = (SharedMethod) frame.getMethod();

        if (needLocalValues) {
            frameInfo.deoptMethodOffset = method.getImageCodeDeoptOffset();
            if (customization.storeDeoptTargetMethod() && (frameInfo.deoptMethodOffset != 0 || method.getInterpreterMethod() != null)) {
                /*
                 * Runtime-compiled methods that resume in the interpreter do not have an AOT deopt
                 * target, but stack walking still needs the method object for Ristretto source
                 * reconstruction.
                 */
                frameInfo.deoptMethod = method;
                encoders.objectConstants.addObject(constantAccess.forObject(method, false));
            }
            /*
             * Runtime frame-info customization requests method retention, and an interpreter
             * counterpart is precisely what makes a runtime-installed frame eligible to resume in
             * Ristretto. Make that producer contract explicit here: the lazy-deoptimization stub
             * selector must never have to guess a return-register root kind from an anonymous
             * AfterPop frame. General AOT encodings remain allowed to omit this optional field.
             */
            if (customization.storeDeoptTargetMethod() && method.getInterpreterMethod() != null) {
                VMError.guarantee(method.equals(frameInfo.deoptMethod), "Runtime interpreter frame metadata must retain its deoptimization method");
            }

            frameInfo.numLocals = frame.numLocals;
            frameInfo.numStack = frame.numStack;
            frameInfo.numLocks = frame.numLocks;

            JavaValue[] values = frame.values;
            assert verifyValueRetention(frame, retention);
            int numValues = 0;
            for (int i = values.length; --i >= 0;) {
                if (!ValueUtil.isIllegalJavaValue(values[i])) {
                    // Found the last non-illegal value, i.e., the last value we have to encode.
                    numValues = i + 1;
                    break;
                }
            }

            valueInfos = new ValueInfo[numValues];
            for (int i = 0; i < numValues; i++) {
                valueInfos[i] = makeValueInfo(data, getFrameValueKind(frame, i), values[i], isDeoptEntry);
            }
        }
        frameInfo.valueInfos = valueInfos;

        ImageSingletons.lookup(Counters.class).frameCount.inc();
    }

    private static boolean verifyValueRetention(BytecodeFrame frame, ValueRetentionPolicy retention) {
        for (int i = 0; i < frame.values.length; i++) {
            assert retention.retainValue(frame, i) || ValueUtil.isIllegalJavaValue(frame.values[i]) : "Unexpected retained frame value: " + frame + " at " + i;
        }
        return true;
    }

    public static JavaKind getFrameValueKind(BytecodeFrame frame, int valueIndex) {
        if (valueIndex < frame.numLocals) {
            return frame.getLocalValueKind(valueIndex);
        } else if (valueIndex - frame.numLocals < frame.numStack) {
            return frame.getStackValueKind(valueIndex - frame.numLocals);
        } else {
            assert valueIndex - frame.numLocals - frame.numStack < frame.numLocks : frame;
            return JavaKind.Object;
        }
    }

    private ValueInfo makeValueInfo(FullFrameData data, JavaKind kind, JavaValue v, boolean isDeoptEntry) {
        JavaValue value = v;

        ValueInfo result = new ValueInfo();
        result.kind = kind;

        if (value instanceof StackLockValue lock) {
            assert ValueUtil.isIllegal(lock.getSlot()) : value;
            if (isDeoptEntry && lock.isEliminated()) {
                throw VMError.shouldNotReachHere("Cannot have an eliminated monitor in a deoptimization entry point: value " + value + " in method " +
                                data.debugInfo.getBytecodePosition().getMethod().format("%H.%n(%p)"));
            }

            result.isEliminatedMonitor = lock.isEliminated();
            value = lock.getOwner();
        }

        if (ValueUtil.isIllegalJavaValue(value)) {
            result.type = ValueType.Illegal;
            assert result.kind == JavaKind.Illegal : value;

        } else if (value instanceof StackSlot stackSlot) {
            result.type = ValueType.StackSlot;
            result.data = stackSlot.getOffset(data.totalFrameSize);
            // TODO BS GR-42085 The first check is needed when safe-point sampling is on. Is this
            // OK?
            // e.g. stackSlot -> stack:32|V128_SINGLE,
            // stackSlot.getPlatformKind() -> V128_SINGLE,
            // stackSlot.getPlatformKind().getVectorLength() -> 4
            result.isCompressedReference = stackSlot.getPlatformKind().getVectorLength() == 1 && isCompressedReference(stackSlot);
            ImageSingletons.lookup(Counters.class).stackValueCount.inc();

        } else if (ReservedRegisters.singleton().isAllowedInFrameState(value)) {
            RegisterValue register = (RegisterValue) value;
            result.type = ValueType.ReservedRegister;
            result.data = ValueUtil.asRegister(register).number;
            result.isCompressedReference = isCompressedReference(register);
            ImageSingletons.lookup(Counters.class).registerValueCount.inc();

        } else if (calleeSavedRegisters != null && value instanceof RegisterValue registerValue) {
            if (isDeoptEntry) {
                throw VMError.shouldNotReachHere("Cannot encode registers in deoptimization entry point: value " + value + " in method " +
                                data.debugInfo.getBytecodePosition().getMethod().format("%H.%n(%p)"));
            }

            Register register = ValueUtil.asRegister(registerValue);
            if (!calleeSavedRegisters.calleeSaveable(register)) {
                throw VMError.shouldNotReachHere("Register is not calleeSaveable: register " + registerValue + " in method " + data.debugInfo.getBytecodePosition().getMethod().format("%H.%n(%p)"));
            }
            result.type = ValueType.Register;
            result.data = calleeSavedRegisters.getOffsetInFrame(register);
            // TODO BS GR-42085 The first check is needed when safe-point sampling is on. Is this
            // OK?
            // e.g. registerValue -> xmm0|V128_SINGLE,
            // registerValue.getPlatformKind() -> V128_SINGLE,
            // registerValue.getPlatformKind().getVectorLength() -> 4
            result.isCompressedReference = registerValue.getPlatformKind().getVectorLength() == 1 && isCompressedReference(registerValue);
            ImageSingletons.lookup(Counters.class).registerValueCount.inc();

        } else if (value instanceof JavaConstant constant) {
            result.value = constant;
            if (constant instanceof CompressibleConstant) {
                result.isCompressedReference = ((CompressibleConstant) constant).isCompressed();
            }
            if (constant.isDefaultForKind()) {
                result.type = ValueType.DefaultConstant;
            } else {
                result.type = ValueType.Constant;
                if (constant.getJavaKind() == JavaKind.Object) {
                    /*
                     * Collect all Object constants, which will be stored in a separate Object[]
                     * array so that the GC can visit them.
                     */
                    encoders.objectConstants.addObject(constant);
                }
            }
            ImageSingletons.lookup(Counters.class).constantValueCount.inc();

        } else if (ValueUtil.isVirtualObject(value)) {
            VirtualObject virtualObject = (VirtualObject) value;
            result.type = ValueType.VirtualObject;
            result.isAutoBoxedPrimitive = virtualObject.isAutoBox();
            result.data = virtualObject.getId();
            makeVirtualObject(data, virtualObject, isDeoptEntry);
        } else {
            throw VMError.shouldNotReachHereUnexpectedInput(value); // ExcludeFromJacocoGeneratedReport
        }
        return result;
    }

    private static boolean isCompressedReference(AllocatableValue value) {
        assert value.getPlatformKind().getVectorLength() == 1 : "Only scalar types supported";
        return value.getValueKind(LIRKind.class).isCompressedReference(0);
    }

    private static final ValueInfo[] MARKER = new ValueInfo[0];

    private void makeVirtualObject(FullFrameData data, VirtualObject virtualObject, boolean isDeoptEntry) {
        int id = virtualObject.getId();
        if (data.virtualObjects[id] != null) {
            return;
        }
        /* Install a non-null value to support recursive VirtualObjects. */
        data.virtualObjects[id] = MARKER;

        ArrayList<ValueInfo> valueList = new ArrayList<>(virtualObject.getValues().length + 4);
        SharedType type = (SharedType) virtualObject.getType();
        /* The first element is the hub of the virtual object. */
        valueList.add(makeValueInfo(data, JavaKind.Object, constantAccess.forObject(DynamicHubUtils.getHub(type), false), isDeoptEntry));

        ObjectLayout objectLayout = ObjectLayout.singleton();
        assert type.isArray() == LayoutEncoding.isArray(DynamicHubUtils.getHub(type).getLayoutEncoding()) : "deoptimization code uses layout encoding to determine if type is an array";
        if (type.isArray()) {
            /* We do not know the final length yet, so add a placeholder. */
            valueList.add(null);
            int length = 0;

            JavaKind kind = ((SharedType) type.getComponentType()).getStorageKind();
            int i = 0;
            while (i < virtualObject.getValues().length) {
                JavaValue value = virtualObject.getValues()[i];
                JavaKind valueKind = virtualObject.getSlotKind(i);
                if (ObjectLayoutCompilerSupport.sizeInBytes(objectLayout, kind) == 4 && ObjectLayoutCompilerSupport.sizeInBytes(objectLayout, valueKind) == 8) {
                    /*
                     * Truffle uses arrays in a non-standard way: it declares an int[] array and
                     * uses it to also store long and double values. These values span two array
                     * elements - so we have to write this element with the actual value kind and
                     * add 2 to the length.
                     */
                    valueList.add(makeValueInfo(data, valueKind, value, isDeoptEntry));
                    length += 2;

                } else {
                    if (kind == JavaKind.Byte) {
                        /* Escape analysis of byte arrays needs special care. */
                        int byteCount = restoreByteArrayEntryByteCount(virtualObject, i);
                        valueKind = restoreByteArrayEntryValueKind(valueKind, byteCount);
                        valueList.add(makeValueInfo(data, valueKind, value, isDeoptEntry));
                        length += byteCount;
                        i += byteCount - /* loop increment */ 1;
                    } else {
                        assert ObjectLayoutCompilerSupport.sizeInBytes(objectLayout, valueKind.getStackKind()) <= ObjectLayoutCompilerSupport.sizeInBytes(objectLayout, kind
                                        .getStackKind()) : valueKind + ", " + kind;
                        valueList.add(makeValueInfo(data, kind, value, isDeoptEntry));
                        length++;
                    }
                }

                i++;
                assert ObjectLayoutCompilerSupport.getArrayElementOffset(objectLayout, kind, length) == ObjectLayoutCompilerSupport.getArrayBaseOffset(objectLayout, kind) + computeOffset(valueList,
                                2) : valueList;
            }

            assert valueList.get(1) == null;
            valueList.set(1, makeValueInfo(data, JavaKind.Int, JavaConstant.forInt(length), isDeoptEntry));

        } else {
            /*
             * We must add filling constants for padding, so that values are contiguous. The
             * deoptimization code does not have access to field information.
             */
            SharedField[] fields = (SharedField[]) type.getInstanceFields(true);

            long curOffset = objectLayout.getFirstFieldOffset();
            int fieldIdx = 0;
            int valueIdx = 0;
            while (valueIdx < virtualObject.getValues().length) {
                SharedField field = fields[fieldIdx];
                fieldIdx += 1;
                JavaValue value = virtualObject.getValues()[valueIdx];
                JavaKind valueKind = virtualObject.getSlotKind(valueIdx);
                valueIdx += 1;

                JavaKind kind = field.getStorageKind();
                if (ObjectLayoutCompilerSupport.sizeInBytes(objectLayout, kind) == 4 && ObjectLayoutCompilerSupport.sizeInBytes(objectLayout, valueKind) == 8) {
                    /*
                     * Truffle uses fields in a non-standard way: it declares a couple of
                     * (consecutive) int fields, and uses them to also store long and double values.
                     * These values span two fields - so we have to ignore a field.
                     */
                    kind = valueKind;
                    assert fields[fieldIdx].getJavaKind() == field.getJavaKind() : field;
                    fieldIdx++;
                }

                if (field.getLocation() >= 0) {
                    assert curOffset <= field.getLocation() : Assertions.errorMessage(field, curOffset);
                    while (curOffset + 7 < field.getLocation()) {
                        valueList.add(makeValueInfo(data, JavaKind.Long, JavaConstant.LONG_0, isDeoptEntry));
                        curOffset += 8;
                    }
                    if (curOffset + 3 < field.getLocation()) {
                        valueList.add(makeValueInfo(data, JavaKind.Int, JavaConstant.INT_0, isDeoptEntry));
                        curOffset += 4;
                    }
                    if (curOffset + 1 < field.getLocation()) {
                        valueList.add(makeValueInfo(data, JavaKind.Short, JavaConstant.forShort((short) 0), isDeoptEntry));
                        curOffset += 2;
                    }
                    if (curOffset < field.getLocation()) {
                        valueList.add(makeValueInfo(data, JavaKind.Byte, JavaConstant.forByte((byte) 0), isDeoptEntry));
                        curOffset += 1;
                    }
                    assert curOffset == field.getLocation() : field;
                    assert curOffset - objectLayout.getFirstFieldOffset() == computeOffset(valueList, 1) : field;

                    valueList.add(makeValueInfo(data, kind, value, isDeoptEntry));
                    curOffset += ObjectLayoutCompilerSupport.sizeInBytes(objectLayout, kind);
                }
            }
        }

        data.virtualObjects[id] = valueList.toArray(new ValueInfo[0]);
        ImageSingletons.lookup(Counters.class).virtualObjectsCount.inc();
    }

    /**
     * Virtualized byte arrays might look like:
     * <p>
     * [b1, b2, INT, ILLEGAL, ILLEGAL, ILLEGAL, b7, b8]
     * <p>
     * This indicates that an int was written over 4 slots of a byte array, and this write was
     * escape analysed.
     *
     * The written int should write over the 3 illegals, and we can then simply ignore them
     * afterwards.
     */
    private static int restoreByteArrayEntryByteCount(VirtualObject vObject, int curIdx) {
        int pos = curIdx + 1;
        while (pos < vObject.getValues().length &&
                        vObject.getSlotKind(pos) == JavaKind.Illegal) {
            pos++;
        }
        return pos - curIdx;
    }

    /**
     * Returns a correctly-sized kind to write at once in the array. Uses the declared kind to
     * decide on whether the kind should be a numeric float (This should not matter).
     */
    private static JavaKind restoreByteArrayEntryValueKind(JavaKind kind, int byteCount) {
        switch (byteCount) {
            case 1:
                return JavaKind.Byte;
            case 2:
                return JavaKind.Short;
            case 4:
                if (kind.isNumericFloat()) {
                    return JavaKind.Float;
                }
                return JavaKind.Int;
            case 8:
                if (kind.isNumericFloat()) {
                    return JavaKind.Double;
                }
                return JavaKind.Long;
            default:
                throw VMError.shouldNotReachHereUnexpectedInput(byteCount); // ExcludeFromJacocoGeneratedReport
        }
    }

    private static int computeOffset(ArrayList<ValueInfo> valueInfos, int startIndex) {
        int result = 0;
        for (int i = startIndex; i < valueInfos.size(); i++) {
            result += ObjectLayoutCompilerSupport.sizeInBytes(ObjectLayout.singleton(), valueInfos.get(i).kind);
        }
        return result;
    }

    byte[] encodeAll(Runnable recordActivity) {
        return NonmovableArrays.heapCopyOfByteArray(encodeFrameDatas(recordActivity));
    }

    protected void encodeAllAndInstall(CodeInfo target, Runnable recordActivity) {
        NonmovableArray<Byte> frameInfoEncodings = encodeFrameDatas(recordActivity);
        install(target, frameInfoEncodings);
    }

    @Uninterruptible(reason = "Nonmovable object arrays are not visible to GC until installed in target.")
    static void install(CodeInfo target, NonmovableArray<Byte> frameInfoEncodings) {
        CodeInfoAccess.setFrameInfo(target, frameInfoEncodings);
        afterInstallation(target);
    }

    @Uninterruptible(reason = "Safe for GC, but called from uninterruptible code.", calleeMustBe = false)
    private static void afterInstallation(CodeInfo info) {
        ImageSingletons.lookup(Counters.class).frameInfoSize.add(
                        ObjectLayoutCompilerSupport.getArrayElementOffset(ObjectLayout.singleton(), JavaKind.Byte, NonmovableArrays.lengthOf(CodeInfoAccess.getFrameInfoEncodings(info))) +
                                        ObjectLayoutCompilerSupport.getArrayElementOffset(ObjectLayout.singleton(), JavaKind.Object, NonmovableArrays.lengthOf(CodeInfoAccess.getObjectConstants(
                                                        info))));
    }

    private NonmovableArray<Byte> encodeFrameDatas(Runnable recordActivity) {
        UnsafeArrayTypeWriter encodingBuffer = UnsafeArrayTypeWriter.create(ByteArrayReader.supportsUnalignedMemoryAccess());
        frameMetadata.encodeCompressedData(recordActivity, encodingBuffer, encoders);
        for (FrameData data : allDebugInfos) {
            switch (data) {
                case FullFrameData full -> {
                    data.encodedFrameInfoIndex = encodingBuffer.getBytesWritten();
                    encodeUncompressedFrameData(full.frame, encodingBuffer, encoders, constantAccess);
                }
                case CompactFrameData compact -> data.encodedFrameInfoIndex = frameMetadata.getEncodingOffset(compact.frameSliceIndex);
            }
            recordActivity.run();
        }
        NonmovableArray<Byte> frameInfoEncodings = NonmovableArrays.createByteArray(TypeConversion.asS4(encodingBuffer.getBytesWritten()), NmtCategory.Code);
        encodingBuffer.toByteBuffer(NonmovableArrays.asByteBuffer(frameInfoEncodings));
        return frameInfoEncodings;
    }

    /**
     * Encodes an uncompressed frame slice from prepared frame metadata. Object constants must
     * already have indices in {@code encoders}.
     */
    static void encodeUncompressedFrameData(FrameInfoQueryResult frame, UnsafeArrayTypeWriter encodingBuffer, Encoders encoders, ConstantAccess constantAccess) {
        encodingBuffer.putSV(FrameInfoDecoder.UNCOMPRESSED_FRAME_SLICE_MARKER);

        for (FrameInfoQueryResult cur = frame; cur != null; cur = cur.caller) {
            assert cur.encodedBci != FrameInfoDecoder.ENCODED_BCI_NO_CALLER : "used as the end marker during decoding";
            assert cur.hasLocalValueInfo() : "Compressed frame info must be used when no local values are needed";
            assert cur == frame || !cur.isDeoptEntry : "Deoptimization entry information for caller frames is not persisted";

            encodingBuffer.putUV(cur.encodedBci);
            encodingBuffer.putUV(cur.numLocks);
            encodingBuffer.putUV(cur.numLocals);
            encodingBuffer.putUV(cur.numStack);

            int deoptMethodIndex;
            if (cur.deoptMethod != null) {
                deoptMethodIndex = -1 - encoders.objectConstants.getIndex(constantAccess.forObject(cur.deoptMethod, false));
                assert deoptMethodIndex < 0 : cur;
                assert cur.getDeoptMethodOffset() == cur.deoptMethod.getImageCodeDeoptOffset() : cur;
            } else {
                deoptMethodIndex = cur.deoptMethodOffset;
                assert deoptMethodIndex >= 0 : cur;
            }
            encodingBuffer.putSV(deoptMethodIndex);
            // No need to encode cur.deoptMethodImageCodeInfo: decoding can get it from context

            encodeValues(cur.valueInfos, encodingBuffer, encoders);

            if (cur == frame) {
                // Write virtual objects only for first frame.
                encodingBuffer.putUV(cur.virtualObjects.length);
                for (ValueInfo[] virtualObject : cur.virtualObjects) {
                    encodeValues(virtualObject, encodingBuffer, encoders);
                }
            }

            if (cur.getSourceMethod() != null) {
                assert cur.sourceMethodId == 0;
                cur.sourceMethodId = encoders.findMethodIndex(cur.getSourceMethod(), cur.getSourceClass(), cur.getSourceMethodName(), cur.getSourceMethodSignature(), cur.getSourceMethodFlags(),
                                false);
            }

            encodingBuffer.putSV(cur.sourceMethodId);
            encodingBuffer.putSV(cur.sourceLineNumber);
        }
        encodingBuffer.putUV(FrameInfoDecoder.ENCODED_BCI_NO_CALLER);
    }

    private static void encodeValues(ValueInfo[] valueInfos, UnsafeArrayTypeWriter encodingBuffer, Encoders encoders) {
        encodingBuffer.putUV(valueInfos.length);
        for (ValueInfo valueInfo : valueInfos) {
            if (valueInfo.type == ValueType.Constant) {
                if (valueInfo.kind == JavaKind.Object) {
                    valueInfo.data = encoders.objectConstants.getIndex(valueInfo.value);
                } else {
                    valueInfo.data = encodePrimitiveConstant(valueInfo.value);
                }
            }

            encodingBuffer.putU1(encodeFlags(valueInfo));
            if (valueInfo.type.hasData) {
                encodingBuffer.putSV(valueInfo.data);
            }
        }
    }

    protected static long encodePrimitiveConstant(JavaConstant constant) {
        return switch (constant.getJavaKind()) {
            case Float -> Float.floatToRawIntBits(constant.asFloat());
            case Double -> Double.doubleToRawLongBits(constant.asDouble());
            default -> constant.asLong();
        };
    }

    private static int encodeFlags(ValueInfo valueInfo) {
        int encodedType = valueInfo.getType().ordinal() << FrameInfoDecoder.TYPE_SHIFT;
        int encodedJavaKind = convertJavaKindToInt(valueInfo) << FrameInfoDecoder.KIND_SHIFT;
        int isCompressedReference = (valueInfo.isCompressedReference() ? 1 : 0) << FrameInfoDecoder.IS_COMPRESSED_REFERENCE_SHIFT;
        return encodedType | encodedJavaKind | isCompressedReference;
    }

    private static int convertJavaKindToInt(ValueInfo valueInfo) {
        if (valueInfo.isEliminatedMonitor()) {
            assert valueInfo.getKind() == JavaKind.Object;
            assert !valueInfo.isAutoBoxedPrimitive();
            return FrameInfoDecoder.ELIMINATED_MONITOR_KIND_INDEX;
        } else if (valueInfo.isAutoBoxedPrimitive()) {
            assert valueInfo.getKind() == JavaKind.Object;
            return FrameInfoDecoder.AUTOBOXED_PRIMITIVE_KIND_INDEX;
        } else {
            return valueInfo.getKind().ordinal();
        }
    }

    /**
     * Encodes the BCI and the duringCall- and rethrowException flags into a single value.
     */
    public static long encodeBci(int bci, FrameState.StackState stackState) {
        long result = (((long) bci + FrameInfoDecoder.ENCODED_BCI_ADDEND) << FrameInfoDecoder.ENCODED_BCI_SHIFT) |
                        (stackState.duringCall ? FrameInfoDecoder.ENCODED_BCI_DURING_CALL_MASK : 0) |
                        (stackState.rethrowException ? FrameInfoDecoder.ENCODED_BCI_RETHROW_EXCEPTION_MASK : 0);
        VMError.guarantee(result >= 0, "encoded bci is stored as an unsigned value");
        VMError.guarantee(result != FrameInfoDecoder.ENCODED_BCI_NO_CALLER, "Encoding must not return marker value");
        return result;
    }

    /**
     * Encode first value within a compressed frame. This may be either a method id, or a pointer to
     * a shared frame.
     *
     * @param isMethodId whether this value is a method id, i.e. an index into the method table
     */
    private static int encodeCompressedFirstEntry(int value, boolean isMethodId) {
        VMError.guarantee(value >= 0);
        int encodedValue = isMethodId ? value : -(value + FrameInfoDecoder.COMPRESSED_FRAME_POINTER_ADDEND);

        VMError.guarantee(encodedValue != FrameInfoDecoder.UNCOMPRESSED_FRAME_SLICE_MARKER);
        return encodedValue;
    }

    /**
     * Compress an encoded bci for a compressed frame. If this frame also has a unique shared frame
     * successor, then the resulting value is negative.
     */
    private static long encodeCompressedEncodedBci(long encodedBci, boolean hasUniqueSharedFrameSuccessor) {
        VMError.guarantee(encodedBci >= 0);
        if (!hasUniqueSharedFrameSuccessor) {
            return encodedBci;
        } else {
            return -(encodedBci + FrameInfoDecoder.COMPRESSED_UNIQUE_SUCCESSOR_ADDEND);
        }
    }

    /**
     * The source line number also encodes whether the is it the end of or a frame slice or not. The
     * original value is incremented to guarantee all source line numbers are greater than 0.
     */
    private static int encodeCompressedSourceLineNumber(int sourceLineNumber, boolean isSliceEnd) {
        int lineNumberWithAddend = sourceLineNumber + FrameInfoDecoder.COMPRESSED_SOURCE_LINE_ADDEND;
        VMError.guarantee(lineNumberWithAddend > 0);
        return isSliceEnd ? -(lineNumberWithAddend) : (lineNumberWithAddend);
    }

    /* Invoked only from the assertion-guarded code-info verification path. */
    void verifyEncoding(CodeInfo info) {
        for (FrameData expectedData : allDebugInfos) {
            ReusableTypeReader reader = new ReusableTypeReader(CodeInfoAccess.getFrameInfoEncodings(info), expectedData.encodedFrameInfoIndex);
            FrameInfoQueryResult actualFrame = FrameInfoDecoder.decodeFrameInfo(expectedData.isDeoptEntry, reader, info, constantAccess);
            switch (expectedData) {
                case CompactFrameData compact -> {
                    assert frameMetadata.verifyCompressedFrameEncoding(compact, actualFrame, info, encoders);
                }
                case FullFrameData full -> {
                    assert full.frame.hasLocalValueInfo() : full;
                    FrameInfoVerifier.verifyFrames(full, full.frame, actualFrame, info);
                }
            }
        }
    }
}

class FrameInfoVerifier {
    protected static void verifyFrames(FrameInfoEncoder.FullFrameData expectedData, FrameInfoQueryResult expectedTopFrame, FrameInfoQueryResult actualTopFrame, CodeInfo info) {
        FrameInfoQueryResult expectedFrame = expectedTopFrame;
        FrameInfoQueryResult actualFrame = actualTopFrame;
        int methodIdAddend = CodeInfoAccess.getMethodTableFirstId(info);
        while (expectedFrame != null) {
            assert actualFrame != null;
            assert expectedFrame.isDeoptEntry() == actualFrame.isDeoptEntry() : actualFrame;
            assert expectedFrame.hasLocalValueInfo() == actualFrame.hasLocalValueInfo() : actualFrame;
            if (expectedFrame.hasLocalValueInfo()) {
                assert expectedFrame.getEncodedBci() == actualFrame.getEncodedBci() : actualFrame;
                assert expectedFrame.getDeoptMethod() == null && actualFrame.getDeoptMethod() == null ||
                                (expectedFrame.getDeoptMethod() != null && expectedFrame.getDeoptMethod().equals(actualFrame.getDeoptMethod())) : actualFrame;
                assert expectedFrame.getDeoptMethodOffset() == actualFrame.getDeoptMethodOffset() : actualFrame;
                assert expectedFrame.getNumLocals() == actualFrame.getNumLocals() : actualFrame;
                assert expectedFrame.getNumStack() == actualFrame.getNumStack() : actualFrame;
                assert expectedFrame.getNumLocks() == actualFrame.getNumLocks() : actualFrame;

                verifyValues(expectedFrame.getValueInfos(), actualFrame.getValueInfos());
                assert expectedFrame.getVirtualObjects() == expectedTopFrame.getVirtualObjects() : actualFrame;
                assert actualFrame.getVirtualObjects() == actualTopFrame.getVirtualObjects() : actualFrame;
            }

            assert expectedFrame.getSourceMethodId() == (actualFrame.getSourceMethodId() - methodIdAddend) : actualFrame;
            assert expectedFrame.getSourceLineNumber() == actualFrame.getSourceLineNumber() : actualFrame;

            expectedFrame = expectedFrame.caller;
            actualFrame = actualFrame.caller;
        }
        assert actualFrame == null;

        if (actualTopFrame.hasLocalValueInfo()) {
            assert expectedData.virtualObjects.length == actualTopFrame.virtualObjects.length : actualTopFrame;
            for (int i = 0; i < expectedData.virtualObjects.length; i++) {
                verifyValues(expectedData.virtualObjects[i], actualTopFrame.virtualObjects[i]);
            }
        }
    }

    private static void verifyValues(ValueInfo[] expectedValues, ValueInfo[] actualValues) {
        assert expectedValues.length == actualValues.length : expectedValues.length + "!=" + actualValues.length;
        for (int i = 0; i < expectedValues.length; i++) {
            ValueInfo expectedValue = expectedValues[i];
            ValueInfo actualValue = actualValues[i];

            assert expectedValue.type == actualValue.type : actualValue;
            assert expectedValue.kind.equals(actualValue.kind) : actualValue;
            assert expectedValue.isCompressedReference == actualValue.isCompressedReference : actualValue;
            assert expectedValue.isEliminatedMonitor == actualValue.isEliminatedMonitor : actualValue;
            assert expectedValue.isAutoBoxedPrimitive == actualValue.isAutoBoxedPrimitive : actualValue;
            assert expectedValue.data == actualValue.data : actualValue;
            verifyConstant(expectedValue.value, actualValue.value);
        }
    }

    protected static void verifyConstant(JavaConstant expectedConstant, JavaConstant actualConstant) {
        if (expectedConstant != null && expectedConstant.getJavaKind().isPrimitive()) {
            /* During compilation, the kind of a smaller-than-int constant is often Int. */
            assert FrameInfoEncoder.encodePrimitiveConstant(expectedConstant) == FrameInfoEncoder.encodePrimitiveConstant(actualConstant) : actualConstant;
        } else {
            assert Objects.equals(expectedConstant, actualConstant) : " Constants are not equal: expected=" + expectedConstant + " actual=" + actualConstant;
        }
    }
}
