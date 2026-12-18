/*
 * Copyright (c) 2013, 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.lir.aarch64;

import static jdk.graal.compiler.asm.aarch64.AArch64Address.isImmediateScaled;
import static jdk.graal.compiler.asm.aarch64.AArch64Address.AddressingMode.IMMEDIATE_SIGNED_UNSCALED;
import static jdk.graal.compiler.asm.aarch64.AArch64Address.AddressingMode.IMMEDIATE_UNSIGNED_SCALED;
import static jdk.graal.compiler.asm.aarch64.AArch64Address.AddressingMode.REGISTER_OFFSET;

import java.util.EnumSet;

import jdk.graal.compiler.asm.aarch64.AArch64Address;
import jdk.graal.compiler.asm.aarch64.AArch64Address.AddressingMode;
import jdk.graal.compiler.asm.aarch64.AArch64Assembler.ExtendType;
import jdk.graal.compiler.asm.aarch64.AArch64Assembler.ShiftType;
import jdk.graal.compiler.asm.aarch64.AArch64MacroAssembler;
import jdk.graal.compiler.debug.Assertions;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.lir.CompositeValue;
import jdk.graal.compiler.lir.InstructionValueConsumer;
import jdk.graal.compiler.lir.InstructionValueProcedure;
import jdk.graal.compiler.lir.LIRInstruction;
import jdk.vm.ci.aarch64.AArch64;
import jdk.vm.ci.code.Register;
import jdk.vm.ci.code.RegisterValue;
import jdk.vm.ci.meta.AllocatableValue;
import jdk.vm.ci.meta.Value;
import jdk.vm.ci.meta.ValueKind;

public final class AArch64AddressValue extends CompositeValue {
    private static final EnumSet<LIRInstruction.OperandFlag> flags = EnumSet.of(LIRInstruction.OperandFlag.REG, LIRInstruction.OperandFlag.ILLEGAL);

    @Component({LIRInstruction.OperandFlag.REG, LIRInstruction.OperandFlag.ILLEGAL}) protected AllocatableValue base;
    @Component({LIRInstruction.OperandFlag.REG, LIRInstruction.OperandFlag.ILLEGAL}) protected AllocatableValue offset;
    private final int bitMemoryTransferSize;
    private final int displacement;

    /**
     * How the offset or displacement should be scaled.
     */
    private final int scaleFactor;
    private final AddressingMode addressingMode;

    /**
     * Extension applied to a 32-bit {@link #offset} before it is added to the base, or null when the
     * offset is already 64 bits wide. Only used by addresses that {@link #needsScratchRegister()}.
     */
    private final ExtendType offsetExtend;
    /** Left shift applied to the (extended) {@link #offset}; see {@link #needsScratchRegister()}. */
    private final int offsetShift;

    public AArch64AddressValue(ValueKind<?> kind, int bitMemoryTransferSize, AllocatableValue base, AllocatableValue offset, int displacement, int scaleFactor, AddressingMode addressingMode) {
        this(kind, bitMemoryTransferSize, base, offset, displacement, scaleFactor, addressingMode, null, 0);
    }

    public AArch64AddressValue(ValueKind<?> kind, int bitMemoryTransferSize, AllocatableValue base, AllocatableValue offset, int displacement, int scaleFactor, AddressingMode addressingMode,
                    ExtendType offsetExtend, int offsetShift) {
        super(kind);

        // A composite address uses its base as an input; it cannot express writeback to it.
        assert addressingMode == AddressingMode.BASE_REGISTER_ONLY || addressingMode == IMMEDIATE_SIGNED_UNSCALED || addressingMode == IMMEDIATE_UNSIGNED_SCALED ||
                        addressingMode == REGISTER_OFFSET || addressingMode == AddressingMode.EXTENDED_REGISTER_OFFSET : addressingMode;

        /* If scale factor is present, it must be equal to the memory operation size. */
        assert scaleFactor == 1 || bitMemoryTransferSize / Byte.SIZE == scaleFactor : Assertions.errorMessage(scaleFactor, bitMemoryTransferSize);
        assert offsetExtend == null && offsetShift == 0 || addressingMode == REGISTER_OFFSET && displacement != 0 && scaleFactor == 1 : Assertions.errorMessage(addressingMode, displacement,
                        offsetExtend, offsetShift);
        assert offsetShift >= 0 && offsetShift <= 4 : offsetShift;

        this.bitMemoryTransferSize = bitMemoryTransferSize;
        this.base = base;
        this.offset = offset;
        this.displacement = displacement;
        this.scaleFactor = scaleFactor;
        this.addressingMode = addressingMode;
        this.offsetExtend = offsetExtend;
        this.offsetShift = offsetShift;
    }

    /**
     * Generates an AArch64AddressValue of the form {@code base}.
     */
    public static AArch64AddressValue makeAddress(ValueKind<?> kind, int bitMemoryTransferSize, AllocatableValue base) {
        return makeAddress(kind, bitMemoryTransferSize, base, 0);
    }

    /**
     * Generates an AArch64AddressValue of the form {@code base + displacement}.
     *
     * Will fail if displacement cannot be represented directly as an immediate address.
     */
    public static AArch64AddressValue makeAddress(ValueKind<?> kind, int bitMemoryTransferSize, AllocatableValue base, int displacement) {
        assert displacement == 0 || bitMemoryTransferSize == 8 || bitMemoryTransferSize == 16 || bitMemoryTransferSize == 32 || bitMemoryTransferSize == 64 ||
                        bitMemoryTransferSize == 128 : Assertions.errorMessage(displacement, bitMemoryTransferSize, base);

        if (displacement == 0) {
            return new AArch64AddressValue(kind, bitMemoryTransferSize, base, Value.ILLEGAL, 0, 1, AddressingMode.BASE_REGISTER_ONLY);

        } else {
            AddressingMode mode = selectImmediateAddressingMode(bitMemoryTransferSize, displacement);
            if (AArch64Address.isValidImmediateAddress(bitMemoryTransferSize, mode, displacement)) {
                int scalingFactor = isImmediateScaled(mode) ? bitMemoryTransferSize / Byte.SIZE : 1;
                return new AArch64AddressValue(kind, bitMemoryTransferSize, base, Value.ILLEGAL, displacement, scalingFactor, mode);
            } else {
                throw GraalError.shouldNotReachHere("Could not create AddressValue with requested displacement."); // ExcludeFromJacocoGeneratedReport
            }
        }
    }

    /**
     * Returns whether {@code displacement}, in bytes, can be represented directly by
     * {@link #makeAddress(ValueKind, int, AllocatableValue, int)}.
     */
    public static boolean canMakeImmediateAddress(int bitMemoryTransferSize, int displacement) {
        return displacement == 0 || AArch64Address.isValidImmediateAddress(bitMemoryTransferSize,
                        selectImmediateAddressingMode(bitMemoryTransferSize, displacement), displacement);
    }

    private static AddressingMode selectImmediateAddressingMode(int bitMemoryTransferSize, int displacement) {
        /* Addresses using IMMEDIATE_UNSIGNED_SCALED must be non-negative and shiftable. */
        boolean canScale = displacement >= 0 && AArch64Address.isOffsetAligned(bitMemoryTransferSize, displacement);
        return canScale ? IMMEDIATE_UNSIGNED_SCALED : IMMEDIATE_SIGNED_UNSCALED;
    }

    private static Register toRegister(AllocatableValue value) {
        if (value.equals(Value.ILLEGAL)) {
            return AArch64.zr;
        } else {
            return ((RegisterValue) value).getRegister();
        }
    }

    public AllocatableValue getBase() {
        return base;
    }

    public AllocatableValue getOffset() {
        return offset;
    }

    public int getDisplacement() {
        return displacement;
    }

    public int getScaleFactor() {
        return scaleFactor;
    }

    public AddressingMode getAddressingMode() {
        return addressingMode;
    }

    public int getBitMemoryTransferSize() {
        return bitMemoryTransferSize;
    }

    /**
     * An address of the form {@code base + (extend(offset) << shift) + displacement} has no
     * AArch64 addressing mode. It is emitted as an add into a scratch register followed by an
     * immediate access from that register, see {@link #toAddress(AArch64MacroAssembler, Register)},
     * so that the intermediate pointer into the object never outlives the instruction and never
     * has to be described in a reference map.
     */
    public boolean needsScratchRegister() {
        return addressingMode == REGISTER_OFFSET && displacement != 0;
    }

    /**
     * Emits the index addition of an address that {@link #needsScratchRegister()} into
     * {@code scratch} and returns the immediate address to use for the access. For every other
     * address this is {@link #toAddress()}.
     */
    public AArch64Address toAddress(AArch64MacroAssembler masm, Register scratch) {
        if (!needsScratchRegister()) {
            return toAddress();
        }
        Register baseReg = toRegister(base);
        Register offsetReg = toRegister(offset);
        if (offsetExtend != null) {
            masm.add(64, scratch, baseReg, offsetReg, offsetExtend, offsetShift);
        } else if (offsetShift != 0) {
            masm.add(64, scratch, baseReg, offsetReg, ShiftType.LSL, offsetShift);
        } else {
            masm.add(64, scratch, baseReg, offsetReg);
        }
        AddressingMode immediateMode = displacement >= 0 && AArch64Address.isOffsetAligned(bitMemoryTransferSize, displacement) &&
                        AArch64Address.isValidImmediateAddress(bitMemoryTransferSize, IMMEDIATE_UNSIGNED_SCALED, displacement) ? IMMEDIATE_UNSIGNED_SCALED : IMMEDIATE_SIGNED_UNSCALED;
        return AArch64Address.createImmediateAddress(bitMemoryTransferSize, immediateMode, scratch, displacement);
    }

    public AArch64Address toAddress() {
        assert addressingMode != AddressingMode.EXTENDED_REGISTER_OFFSET : addressingMode;
        GraalError.guarantee(!needsScratchRegister(), "address needs a scratch register: %s", this);
        Register baseReg = toRegister(base);
        Register offsetReg = toRegister(offset);
        boolean registerOffsetScaled = addressingMode == REGISTER_OFFSET && scaleFactor > 1;
        return AArch64Address.createAddress(bitMemoryTransferSize, addressingMode, baseReg, offsetReg, displacement / scaleFactor, registerOffsetScaled, null);
    }

    @Override
    public CompositeValue forEachComponent(LIRInstruction inst, LIRInstruction.OperandMode mode, InstructionValueProcedure proc) {
        AllocatableValue newBase = (AllocatableValue) proc.doValue(inst, base, mode, flags);
        AllocatableValue newOffset = (AllocatableValue) proc.doValue(inst, offset, mode, flags);
        if (!base.identityEquals(newBase) || !offset.identityEquals(newOffset)) {
            return new AArch64AddressValue(getValueKind(), bitMemoryTransferSize, newBase, newOffset, displacement, scaleFactor, addressingMode, offsetExtend, offsetShift);
        }
        return this;
    }

    @Override
    protected void visitEachComponent(LIRInstruction inst, LIRInstruction.OperandMode mode, InstructionValueConsumer proc) {
        proc.visitValue(inst, base, mode, flags);
        proc.visitValue(inst, offset, mode, flags);
    }

    @Override
    public String toString() {
        return String.format("{base: %s, offset: %s} bitMemoryTransferSize: %s displacement: %s scaleFactor: %s addressingMode: %s%s",
                        base, offset, bitMemoryTransferSize, displacement, scaleFactor, addressingMode,
                        needsScratchRegister() ? String.format(" offsetExtend: %s offsetShift: %s (scratch)", offsetExtend, offsetShift) : "");
    }
}
