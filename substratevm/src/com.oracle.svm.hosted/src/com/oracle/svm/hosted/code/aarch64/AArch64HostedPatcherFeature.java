/*
 * Copyright (c) 2019, 2023, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.code.aarch64;

import java.util.function.Consumer;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.objectfile.ObjectFile.RelocationKind;
import com.oracle.svm.core.graal.code.MethodRefPLTOffsetCodeAnnotation;
import com.oracle.svm.core.graal.code.MethodRefPLTStubReference;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.graal.code.CGlobalDataDirectReference;
import com.oracle.svm.core.graal.code.CGlobalDataIndirectReference;
import com.oracle.svm.core.graal.code.PatchConsumerFactory;
import com.oracle.svm.guest.staging.meta.MethodPointer;
import com.oracle.svm.core.meta.SubstrateMethodPointerConstant;
import com.oracle.svm.hosted.code.HostedPatcher;
import com.oracle.svm.hosted.image.RelocatableBuffer;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.ClassUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.asm.Assembler.CodeAnnotation;
import jdk.graal.compiler.asm.aarch64.AArch64Assembler.PatcherUtil;
import jdk.graal.compiler.asm.aarch64.AArch64Assembler.SingleInstructionAnnotation;
import jdk.graal.compiler.asm.aarch64.AArch64MacroAssembler;
import jdk.graal.compiler.asm.aarch64.AArch64MacroAssembler.MovSequenceAnnotation.MovAction;
import jdk.graal.compiler.code.CompilationResult;
import jdk.vm.ci.code.site.ConstantReference;
import jdk.vm.ci.code.site.DataSectionReference;
import jdk.vm.ci.code.site.Reference;
import jdk.vm.ci.meta.VMConstant;

@AutomaticallyRegisteredFeature
@Platforms({Platform.AARCH64.class})
public class AArch64HostedPatcherFeature implements InternalFeature {
    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        ImageSingletons.add(PatchConsumerFactory.HostedPatchConsumerFactory.class, new AArch64HostedPatchConsumerFactory());
    }

    @SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class)
    private static final class AArch64HostedPatchConsumerFactory extends PatchConsumerFactory.HostedPatchConsumerFactory {
        @Override
        public Consumer<CodeAnnotation> newConsumer(CompilationResult compilationResult) {
            return new Consumer<>() {
                @Override
                public void accept(CodeAnnotation annotation) {
                    if (annotation instanceof SingleInstructionAnnotation) {
                        compilationResult.addAnnotation(new SingleInstructionHostedPatcher((SingleInstructionAnnotation) annotation));
                    } else if (annotation instanceof AArch64MacroAssembler.MovSequenceReferenceAnnotation refAnnotation) {
                        if (refAnnotation.getReference() instanceof MethodRefPLTStubReference reference) {
                            compilationResult.addAnnotation(new AArch64PLTOffsetCodeAnnotation(refAnnotation, reference));
                        } else if (refAnnotation.getReference() instanceof CGlobalDataIndirectReference reference) {
                            compilationResult.recordDataPatch(refAnnotation.getInstructionPosition(), reference);
                            compilationResult.addAnnotation(new AArch64HostedCGlobalDataIndirectReferencePatcher(refAnnotation, reference));
                        } else {
                            throw VMError.shouldNotReachHere("Unexpected reference annotation: " + refAnnotation.getReference());
                        }
                    } else if (annotation instanceof AArch64MacroAssembler.MovSequenceAnnotation) {
                        compilationResult.addAnnotation(new MovSequenceHostedPatcher((AArch64MacroAssembler.MovSequenceAnnotation) annotation));
                    } else if (annotation instanceof AArch64MacroAssembler.AdrpLdrMacroInstruction) {
                        compilationResult.addAnnotation(new AdrpLdrMacroInstructionHostedPatcher((AArch64MacroAssembler.AdrpLdrMacroInstruction) annotation));
                    } else if (annotation instanceof AArch64MacroAssembler.AdrpAddMacroInstruction) {
                        compilationResult.addAnnotation(new AdrpAddMacroInstructionHostedPatcher((AArch64MacroAssembler.AdrpAddMacroInstruction) annotation));
                    }
                }
            };
        }
    }
}

class SingleInstructionHostedPatcher extends CompilationResult.CodeAnnotation implements HostedPatcher {
    private final SingleInstructionAnnotation annotation;

    SingleInstructionHostedPatcher(SingleInstructionAnnotation annotation) {
        super(annotation.instructionPosition);
        this.annotation = annotation;
    }

    @Override
    public void relocate(Reference ref, RelocatableBuffer codeBuffer, int compStart) {
        /*
         * Right now relocations need to have the ability to access a value via a PC-relative 32 bit
         * immediate, which is too big for a single instruction. Instead, either adrp/ldr, adrp/add,
         * or a sequence of moves should be used.
         */
        throw VMError.shouldNotReachHere("Currently relocations must use either adrp/ldp, adrp/add, or a sequence of moves");
    }

    @Uninterruptible(reason = ".")
    @Override
    public void patch(int compStart, int relative, byte[] code) {
        long startAddress = ((long) compStart) + annotation.instructionPosition;
        annotation.patch(startAddress, relative, code);
    }

    @Override
    public boolean equals(Object obj) {
        return obj == this;
    }

    @Override
    public String toString() {
        return ClassUtil.getUnqualifiedName(getClass()) + "{annotation=" + annotation + '}';
    }
}

class AdrpLdrMacroInstructionHostedPatcher extends CompilationResult.CodeAnnotation implements HostedPatcher {
    private final AArch64MacroAssembler.AdrpLdrMacroInstruction macroInstruction;

    AdrpLdrMacroInstructionHostedPatcher(AArch64MacroAssembler.AdrpLdrMacroInstruction macroInstruction) {
        super(macroInstruction.instructionPosition);
        this.macroInstruction = macroInstruction;
    }

    @Override
    public void relocate(Reference ref, RelocatableBuffer codeBuffer, int compStart) {
        int siteOffset = compStart + macroInstruction.instructionPosition;

        codeBuffer.addRelocationWithoutAddend(siteOffset, RelocationKind.AARCH64_R_AARCH64_ADR_PREL_PG_HI21, ref);
        siteOffset += 4;
        RelocationKind secondRelocation;
        switch (macroInstruction.srcSize) {
            case 128:
                secondRelocation = RelocationKind.AARCH64_R_AARCH64_LDST128_ABS_LO12_NC;
                break;
            case 64:
                secondRelocation = RelocationKind.AARCH64_R_AARCH64_LDST64_ABS_LO12_NC;
                break;
            case 32:
                secondRelocation = RelocationKind.AARCH64_R_AARCH64_LDST32_ABS_LO12_NC;
                break;
            case 16:
                secondRelocation = RelocationKind.AARCH64_R_AARCH64_LDST16_ABS_LO12_NC;
                break;
            case 8:
                secondRelocation = RelocationKind.AARCH64_R_AARCH64_LDST8_ABS_LO12_NC;
                break;
            default:
                throw VMError.shouldNotReachHere("Unknown macro instruction src size of " + macroInstruction.srcSize);
        }
        codeBuffer.addRelocationWithoutAddend(siteOffset, secondRelocation, ref);
    }

    @Uninterruptible(reason = ".")
    @Override
    public void patch(int compStart, int relative, byte[] code) {
        long startAddress = ((long) compStart) + macroInstruction.instructionPosition;
        macroInstruction.patch(startAddress, relative, code);
    }

    @Override
    public boolean equals(Object obj) {
        return this == obj;
    }

    @Override
    public String toString() {
        return ClassUtil.getUnqualifiedName(getClass()) + "{macroInstruction=" + macroInstruction + '}';
    }
}

class AdrpAddMacroInstructionHostedPatcher extends CompilationResult.CodeAnnotation implements HostedPatcher {
    private final AArch64MacroAssembler.AdrpAddMacroInstruction macroInstruction;

    AdrpAddMacroInstructionHostedPatcher(AArch64MacroAssembler.AdrpAddMacroInstruction macroInstruction) {
        super(macroInstruction.instructionPosition);
        this.macroInstruction = macroInstruction;
    }

    @Override
    public void relocate(Reference ref, RelocatableBuffer codeBuffer, int compStart) {
        Object relocVal = ref;
        if (ref instanceof ConstantReference constantRef) {
            VMConstant constant = constantRef.getConstant();
            if (constant instanceof SubstrateMethodPointerConstant methodPointerConstant) {
                MethodPointer pointer = methodPointerConstant.getMethodRef();
                HostedMethod hMethod = (HostedMethod) methodPointerConstant.getMethod();
                VMError.guarantee(!hMethod.isCompiledInPriorLayer(), "Method %s was compiled in a prior layer", hMethod);
                VMError.guarantee(hMethod.isCompiled(), "Method %s is not compiled although there is a method pointer constant created for it.", hMethod);
                relocVal = pointer;
            }
        } else {
            VMError.guarantee(ref instanceof DataSectionReference || ref instanceof CGlobalDataDirectReference, "Unexpected reference: %s", ref);
        }

        int siteOffset = compStart + macroInstruction.instructionPosition;
        codeBuffer.addRelocationWithoutAddend(siteOffset, RelocationKind.AARCH64_R_AARCH64_ADR_PREL_PG_HI21, relocVal);

        siteOffset += 4;
        codeBuffer.addRelocationWithoutAddend(siteOffset, RelocationKind.AARCH64_R_AARCH64_ADD_ABS_LO12_NC, relocVal);
    }

    @Uninterruptible(reason = ".")
    @Override
    public void patch(int compStart, int relative, byte[] code) {
        long startAddress = ((long) compStart) + macroInstruction.instructionPosition;
        macroInstruction.patch(startAddress, relative, code);
    }

    @Override
    public boolean equals(Object obj) {
        return this == obj;
    }

    @Override
    public String toString() {
        return ClassUtil.getUnqualifiedName(getClass()) + "{macroInstruction=" + macroInstruction + '}';
    }
}

class AArch64HostedCGlobalDataIndirectReferencePatcher extends CompilationResult.CodeAnnotation implements HostedPatcher {
    private final AArch64MacroAssembler.MovSequenceReferenceAnnotation annotation;
    private final CGlobalDataIndirectReference reference;

    AArch64HostedCGlobalDataIndirectReferencePatcher(AArch64MacroAssembler.MovSequenceReferenceAnnotation annotation, CGlobalDataIndirectReference reference) {
        super(annotation.getInstructionPosition());
        this.annotation = annotation;
        this.reference = reference;
    }

    @Override
    public void relocate(Reference ref, RelocatableBuffer codeBuffer, int compStart) {
        throw VMError.shouldNotReachHere("Indirect CGlobalData access through image heap should be patched during image generation.");
    }

    @Override
    public void patch(int compStart, int relative, byte[] code) {
        assert compStart == -1 && relative == -1 : "We do not need compStart and relative arguments when patching CGlobalDataReference object";
        int offset = reference.getDataInfo().getOffset();
        int siteOffset = 0;
        for (MovAction include : annotation.getIncludeSet()) {
            int value = offset & 0xFFFF;
            offset >>>= 16;
            switch (include) {
                case USED:
                    int instOffset = annotation.getInstructionPosition() + siteOffset;
                    int originalInst = PatcherUtil.readInstruction(code, instOffset);
                    int newInst = PatcherUtil.patchMov(originalInst, value);
                    PatcherUtil.writeInstruction(code, instOffset, newInst);
                    siteOffset += 4;
                    break;
                case SKIPPED:
                    VMError.guarantee(value == 0, "Unable to patch skipped MOV chunk with non-zero value %s.", value);
                    break;
                case NEGATED:
                    throw VMError.shouldNotReachHere("Negated MOV chunks are not used for indirect CGlobalData offsets.");
            }
        }
        VMError.guarantee(offset == 0, "CGlobalData offset does not fit in the annotated MOV sequence.");
    }

    @Override
    public boolean equals(Object obj) {
        return this == obj;
    }

    @Override
    public String toString() {
        return ClassUtil.getUnqualifiedName(getClass()) + "{annotation=" + annotation + ", reference=" + reference + '}';
    }
}

class MovSequenceHostedPatcher extends CompilationResult.CodeAnnotation implements HostedPatcher {
    private final AArch64MacroAssembler.MovSequenceAnnotation annotation;

    MovSequenceHostedPatcher(AArch64MacroAssembler.MovSequenceAnnotation annotation) {
        super(annotation.instructionPosition);
        this.annotation = annotation;
    }

    @Override
    public void relocate(Reference ref, RelocatableBuffer codeBuffer, int compStart) {
        // The relocation site is the start of some instruction in the method.
        int siteOffset = compStart + annotation.instructionPosition;
        if (ref instanceof DataSectionReference || ref instanceof CGlobalDataDirectReference || ref instanceof ConstantReference) {
            if (ref instanceof ConstantReference constantRef) {
                VMError.guarantee(!(constantRef.getConstant() instanceof SubstrateMethodPointerConstant), "SubstrateMethodPointerConstants should not be relocated %s", constantRef);
            }
            /*
             * calculating the last mov index. This is necessary ensure the proper overflow checks
             * occur.
             */
            int lastMovIndex = -1;
            MovAction[] includeSet = annotation.includeSet;
            for (int i = 0; i < includeSet.length; i++) {
                switch (includeSet[i]) {
                    case USED:
                        lastMovIndex = i;
                        break;
                    case SKIPPED:
                        break;
                    case NEGATED:
                        throw VMError.shouldNotReachHere("Negated mov action isn't handled by relocation currently.");
                }
            }

            RelocationKind[] relocations = {RelocationKind.AARCH64_R_MOVW_UABS_G0, RelocationKind.AARCH64_R_MOVW_UABS_G1, RelocationKind.AARCH64_R_MOVW_UABS_G2, RelocationKind.AARCH64_R_MOVW_UABS_G3};
            RelocationKind[] noCheckRelocations = {RelocationKind.AARCH64_R_MOVW_UABS_G0_NC, RelocationKind.AARCH64_R_MOVW_UABS_G1_NC, RelocationKind.AARCH64_R_MOVW_UABS_G2_NC};
            for (int i = 0; i < includeSet.length; i++) {
                if (includeSet[i] == MovAction.SKIPPED) {
                    continue;
                }
                if (i == lastMovIndex) {
                    codeBuffer.addRelocationWithoutAddend(siteOffset, relocations[i], ref);
                } else {
                    codeBuffer.addRelocationWithoutAddend(siteOffset, noCheckRelocations[i], ref);
                }
                siteOffset = siteOffset + 4;
            }
        } else {
            throw VMError.shouldNotReachHere("Unknown type of reference in code");
        }
    }

    @Uninterruptible(reason = ".")
    @Override
    public void patch(int compStart, int relative, byte[] code) {
        /* Patching a move sequence would hardcode an absolute value, not a pc-relative value. */
        throw VMError.shouldNotReachHere("patching not allowed"); // ExcludeFromJacocoGeneratedReport
    }

    @Override
    public boolean equals(Object obj) {
        return obj == this;
    }

    @Override
    public String toString() {
        return ClassUtil.getUnqualifiedName(getClass()) + "{annotation=" + annotation + '}';
    }
}

final class AArch64PLTOffsetCodeAnnotation extends MethodRefPLTOffsetCodeAnnotation {
    private final AArch64MacroAssembler.MovSequenceAnnotation movSequence;

    AArch64PLTOffsetCodeAnnotation(AArch64MacroAssembler.MovSequenceReferenceAnnotation annotation, MethodRefPLTStubReference reference) {
        super(annotation.getInstructionPosition(), reference.getMethodRef());
        movSequence = new AArch64MacroAssembler.MovSequenceAnnotation(annotation.getInstructionPosition(), annotation.getIncludeSet());
    }

    @Override
    public void patch(int pltOffset, byte[] code) {
        VMError.guarantee(pltOffset >= 0, "PLT stub offset must be nonnegative: %s", pltOffset);
        movSequence.patch(0L, pltOffset, code);
    }
}
