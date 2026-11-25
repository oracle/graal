/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.vector.lir.aarch64;

import java.util.function.Predicate;

import jdk.graal.compiler.asm.aarch64.AArch64ASIMDAssembler.ElementSize;
import jdk.graal.compiler.core.aarch64.AArch64NodeMatchRules;
import jdk.graal.compiler.core.aarch64.AArch64PointerAddNode;
import jdk.graal.compiler.core.common.LIRKind;
import jdk.graal.compiler.core.common.type.Stamp;
import jdk.graal.compiler.core.match.ComplexMatchResult;
import jdk.graal.compiler.core.match.MatchRule;
import jdk.graal.compiler.core.match.MatchableNode;
import jdk.graal.compiler.debug.GraalError;
import jdk.graal.compiler.lir.aarch64.AArch64ArithmeticOp;
import jdk.graal.compiler.lir.aarch64.AArch64PermuteOp;
import jdk.graal.compiler.lir.gen.LIRGeneratorTool;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.IfNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.BinaryNode;
import jdk.graal.compiler.nodes.calc.IntegerConvertNode;
import jdk.graal.compiler.nodes.calc.IntegerLessThanNode;
import jdk.graal.compiler.nodes.calc.LeftShiftNode;
import jdk.graal.compiler.nodes.calc.MulNode;
import jdk.graal.compiler.nodes.calc.RightShiftNode;
import jdk.graal.compiler.nodes.calc.SignExtendNode;
import jdk.graal.compiler.nodes.calc.UnaryNode;
import jdk.graal.compiler.nodes.calc.UnsignedRightShiftNode;
import jdk.graal.compiler.nodes.calc.ZeroExtendNode;
import jdk.graal.compiler.vector.lir.VectorLIRGeneratorTool;
import jdk.graal.compiler.vector.nodes.aarch64.AArch64PermuteNode;
import jdk.graal.compiler.vector.nodes.simd.SimdBlendWithConstantMaskNode;
import jdk.graal.compiler.vector.nodes.simd.SimdStamp;
import jdk.vm.ci.aarch64.AArch64Kind;
import jdk.vm.ci.code.CodeUtil;
import jdk.vm.ci.meta.JavaConstant;

@MatchableNode(nodeClass = SimdBlendWithConstantMaskNode.class, inputs = {"x", "y"}, ignoresSideEffects = true)
@MatchableNode(nodeClass = AArch64PermuteNode.class, inputs = {"value"}, ignoresSideEffects = true)
public class AArch64VectorNodeMatchRules extends AArch64NodeMatchRules {
    public AArch64VectorNodeMatchRules(LIRGeneratorTool gen) {
        super(gen);
        assert gen.getArithmetic() instanceof VectorLIRGeneratorTool : gen.getArithmetic();
    }

    /**
     * Returns true if any of the arguments have a SimdStamp.
     */
    private static boolean hasSimdStamp(ValueNode... values) {
        for (ValueNode value : values) {
            if (value.stamp(NodeView.DEFAULT) instanceof SimdStamp) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSimdStamp(ValueNode value) {
        return value.stamp(NodeView.DEFAULT) instanceof SimdStamp;
    }

    private static String stampString(ValueNode... values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            sb.append(values[i]).append("=").append(values[i].stamp(NodeView.DEFAULT));
            sb.append(System.lineSeparator());
        }
        return sb.toString();
    }

    /**
     * Checks whether either all values have a SimdStamp or none of them have a SimdStamp.
     */
    private static boolean allOrNoSimdStamps(ValueNode... values) {
        boolean hasSimd = values[0].stamp(NodeView.DEFAULT) instanceof SimdStamp;
        for (int i = 1; i < values.length; i++) {
            if (hasSimd != values[i].stamp(NodeView.DEFAULT) instanceof SimdStamp) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks whether all values have SimdStamp, and, if so, if the SimdStamp components satisfy the
     * provided condition.
     */
    private static boolean simdComponentStampCheck(Predicate<Stamp> condition, ValueNode... values) {
        for (ValueNode value : values) {
            Stamp stamp = value.stamp(NodeView.DEFAULT);
            if (stamp instanceof SimdStamp) {
                SimdStamp simd = (SimdStamp) stamp;
                /*
                 * Because all components of a SimdStamp must map to the same ops, for the checks
                 * were are performing right now it is suffice to only check one component.
                 */
                if (!condition.test(simd.getComponent(0))) {
                    return false;
                }
            } else {
                return false;
            }
        }
        return true;

    }

    @Override
    protected boolean isNumericInteger(ValueNode... values) {
        /* Add logic for checking SimdStamps. */
        if (hasSimdStamp(values)) {
            return simdComponentStampCheck((stamp) -> stamp.getStackKind().isNumericInteger(), values);
        } else {
            return super.isNumericInteger(values);
        }
    }

    @Override
    protected boolean isNumericFloat(ValueNode... values) {
        /* Add logic for checking SimdStamps. */
        if (hasSimdStamp(values)) {
            return simdComponentStampCheck((stamp) -> stamp.getStackKind().isNumericFloat(), values);
        } else {
            return super.isNumericFloat(values);
        }
    }

    /* No NEON equivalent for {@code A +- (shifted B)}. */
    @Override
    public ComplexMatchResult mergeSignExtendByShiftIntoAddSub(BinaryNode op, LeftShiftNode lshift, ValueNode ext, ValueNode x, ValueNode y) {
        assert allOrNoSimdStamps(op, lshift, ext, x, y) : "All or no simd stamp failed " + stampString(op, lshift, ext, x, y);
        if (isSimdStamp(op)) {
            return null;
        } else {
            return super.mergeSignExtendByShiftIntoAddSub(op, lshift, ext, x, y);
        }
    }

    /* Don't think this is possible. */
    @Override
    public ComplexMatchResult mergeShiftDowncastIntoAddSub(BinaryNode op, LeftShiftNode lshift, ConstantNode constant, ValueNode x, ValueNode y) {
        assert allOrNoSimdStamps(op, lshift, x, y, constant) : "All or no simd stamp failed " + stampString(op, lshift, x, y, constant);
        if (isSimdStamp(op)) {
            return null;
        } else {
            return super.mergeShiftDowncastIntoAddSub(op, lshift, constant, x, y);
        }
    }

    // GR-31745 TODO add support
    /*
     * May be possible to use a s(add|sub)l, s(add|sub)w.
     */
    @Override
    public ComplexMatchResult mergePairShiftIntoAddSub(BinaryNode op, RightShiftNode signExt, ValueNode x, ValueNode y) {
        assert allOrNoSimdStamps(op, signExt, x, y) : "All or no simd stamp failed " + stampString(op, x, y);
        if (isSimdStamp(op)) {
            return null;
        } else {
            return super.mergePairShiftIntoAddSub(op, signExt, x, y);
        }
    }

    /* No NEON equivalent for {@code A +- (shifted B)}. */
    @Override
    public ComplexMatchResult mergeShiftedPairShiftIntoAddSub(BinaryNode op, LeftShiftNode outerShift, RightShiftNode signExt, ValueNode x, ValueNode y) {
        assert allOrNoSimdStamps(op, outerShift, signExt, x, y) : "All or no simd stamp failed " + stampString(op, signExt, x, y);
        if (isSimdStamp(op)) {
            return null;
        } else {
            return super.mergeShiftedPairShiftIntoAddSub(op, outerShift, signExt, x, y);
        }
    }

    // GR-32744 Re-evaluate once object vectorization support is enabled
    /* Shouldn't be vectorized until at least objects are supported. */
    @Override
    public ComplexMatchResult extendedPointerAddShift(AArch64PointerAddNode addP) {
        if (isSimdStamp(addP)) {
            throw GraalError.shouldNotReachHere("Simd stamp expected: " + addP); // ExcludeFromJacocoGeneratedReport
        }
        return super.extendedPointerAddShift(addP);
    }

    // GR-31745 TODO add support
    /*
     * Need to make my own logic.
     */
    @Override
    public ComplexMatchResult unsignedBitField(BinaryNode shift, ValueNode value, ConstantNode a) {
        assert allOrNoSimdStamps(shift, value, a) : "All or no simd stamp failed " + stampString(shift, value, a);
        if (isSimdStamp(shift)) {
            return null;
        } else {
            return super.unsignedBitField(shift, value, a);
        }
    }

    // GR-31745 TODO add support
    /*
     * Need to make my own logic.
     */
    @Override
    public ComplexMatchResult unsignedExtBitField(ZeroExtendNode extend, BinaryNode shift, ValueNode value, ConstantNode a) {
        assert allOrNoSimdStamps(extend, shift, value, a) : "All or no simd stamp failed " + stampString(extend, shift, value, a);
        if (isSimdStamp(extend)) {
            return null;
        } else {
            return super.unsignedExtBitField(extend, shift, value, a);
        }
    }

    // GR-31745 TODO add support
    /*
     * Need to make my own logic.
     */
    @Override
    public ComplexMatchResult signedBitField(LeftShiftNode shift, ValueNode value) {
        assert allOrNoSimdStamps(shift, value) : "All or no simd stamp failed " + stampString(shift, value);
        if (isSimdStamp(shift)) {
            return null;
        } else {
            return super.signedBitField(shift, value);
        }
    }

    // GR-31745 TODO add support
    /*
     * Looks like it should just be a shift in the end. Think I need my own logic.
     */
    @Override
    public ComplexMatchResult bitFieldMove(BinaryNode rshift, LeftShiftNode lshift, ValueNode value) {
        assert allOrNoSimdStamps(rshift, lshift, value) : "All or no simd stamp failed " + stampString(rshift, lshift, value);
        if (isSimdStamp(rshift)) {
            return null;
        } else {
            return super.bitFieldMove(rshift, lshift, value);
        }
    }

    /// Complementary shifts of the same lanes form a rotate. For lanes at least 16 bits wide,
    /// a half-lane rotate swaps the halves in one instruction (`REV32 .8h` for four 32-bit lanes).
    ///
    /// Otherwise `SLI` inserts the wrapped bits into the result of `USHR`. For example, to rotate
    /// each 64-bit lane of `v1` right by 24 bits:
    ///
    /// - `ushr v0.2d, v1.2d, #24` shifts the high 40 bits into the low 40 bits of `v0`.
    /// - `sli v0.2d, v1.2d, #40` fills the high 24 bits of `v0` with the low 24 bits of `v1`.
    @Override
    public ComplexMatchResult rotationConstant(ValueNode op, ValueNode x, ValueNode y, ValueNode src) {
        assert allOrNoSimdStamps(op, x, y, src) : "All or no simd stamp failed " + stampString(op, x, y, src);
        if (!isSimdStamp(op)) {
            return super.rotationConstant(op, x, y, src);
        }
        LeftShiftNode lshift = x instanceof LeftShiftNode left ? left : (LeftShiftNode) y;
        UnsignedRightShiftNode rshift = x instanceof UnsignedRightShiftNode right ? right : (UnsignedRightShiftNode) y;
        if (!(lshift.getY().isJavaConstant() && rshift.getY().isJavaConstant())) {
            return null;
        }
        LIRKind kind = gen.getLIRKind(src.stamp(NodeView.DEFAULT));
        AArch64Kind srcKind = (AArch64Kind) kind.getPlatformKind();
        int bytes = srcKind.getSizeInBytes();
        if (!((bytes == 8 || bytes == 16) && srcKind.getScalar().isInteger() && srcKind.getVectorLength() > 1)) {
            return null;
        }
        int laneBits = ElementSize.fromKind(srcKind).bits();
        int lshiftAmount = lshift.getConstantShiftAmount();
        int rshiftAmount = rshift.getConstantShiftAmount();
        if (!(rshiftAmount > 0 && rshiftAmount < laneBits && lshiftAmount == laneBits - rshiftAmount)) {
            return null;
        }
        return builder -> {
            var result = gen.newVariable(kind);
            var input = gen.asAllocatable(operand(src));
            if (rshiftAmount * 2 == laneBits && laneBits >= Short.SIZE) {
                AArch64ArithmeticOp reverse = switch (laneBits) {
                    case Short.SIZE -> AArch64ArithmeticOp.REV16;
                    case Integer.SIZE -> AArch64ArithmeticOp.REV32;
                    case Long.SIZE -> AArch64ArithmeticOp.REV64;
                    default -> throw GraalError.shouldNotReachHereUnexpectedValue(laneBits);
                };
                gen.append(new AArch64ArithmeticOp.ASIMDUnaryOp(reverse, ElementSize.fromSize(rshiftAmount), result, input));
            } else {
                var shifted = gen.newVariable(input.getValueKind());
                gen.append(new AArch64ArithmeticOp.ASIMDBinaryConstOp(AArch64ArithmeticOp.LSR, shifted, input, JavaConstant.forInt(rshiftAmount)));
                gen.append(new AArch64ArithmeticOp.ASIMDShiftLeftInsertOp(result, shifted, input, lshiftAmount));
            }
            return result;
        };
    }

    /*
     * Don't think there is a NEON equivalent for ROR.
     */
    @Override
    public ComplexMatchResult rotationExpander(ValueNode src, ValueNode shiftAmount, ValueNode x, ValueNode y) {
        assert allOrNoSimdStamps(src, x) : "All or no simd stamp failed " + stampString(src, x);
        if (isSimdStamp(src)) {
            return null;
        } else {
            assert !isSimdStamp(shiftAmount) : shiftAmount + " " + shiftAmount.stamp(NodeView.DEFAULT);
            assert !isSimdStamp(y) : y + " " + y.stamp(NodeView.DEFAULT);
            return super.rotationExpander(src, shiftAmount, x, y);
        }
    }

    /** No NEON equivalent for {@code A +- (shifted B)}. */
    @Override
    public ComplexMatchResult addSubShift(BinaryNode binary, ValueNode a, BinaryNode shift) {
        assert allOrNoSimdStamps(binary, a, shift) : "All or no simd stamp failed " + stampString(binary, a, shift);
        if (isSimdStamp(binary)) {
            return null;
        } else {
            return super.addSubShift(binary, a, shift);
        }
    }

    /* No NEON equivalent for {@code A binaryOp (shifted B)}. */
    @Override
    public ComplexMatchResult logicShift(BinaryNode binary, ValueNode a, BinaryNode shift) {
        assert allOrNoSimdStamps(binary, a, shift) : "All or no simd stamp failed " + stampString(binary, a, shift);
        if (isSimdStamp(binary)) {
            return null;
        } else {
            return super.logicShift(binary, a, shift);
        }
    }

    /* No NEON equivalent for {@code NEG (shift a)}. */
    @Override
    public ComplexMatchResult negShift(BinaryNode shift, ValueNode a, ConstantNode b) {
        assert allOrNoSimdStamps(shift, a) : "All or no simd stamp failed " + stampString(shift, a);
        assert !isSimdStamp(b) : b;
        if (isSimdStamp(shift)) {
            return null;
        } else {
            return super.negShift(shift, a, b);
        }
    }

    /* Neon instructions exist: can use parent logic. */
    // public ComplexMatchResult bitwiseLogicNot(BinaryNode logic, NotNode not);

    /* No NEON instruction for EON. */
    @Override
    public ComplexMatchResult bitwiseNotXor(ValueNode value1, ValueNode value2) {
        assert allOrNoSimdStamps(value1, value2) : "All or no simd stamp failed " + stampString(value1, value2);
        if (isSimdStamp(value1)) {
            return null;
        } else {
            return super.bitwiseNotXor(value1, value2);
        }
    }

    // GR-31745 TODO add support
    /*
     * Need different logic than parent (need to know input length and pick between mls, smlsl, mla,
     * smlal), but should be able to do this.
     */
    @Override
    public ComplexMatchResult signedMultiplyAddSubLong(BinaryNode binary, MulNode mul, ValueNode a, ValueNode b, ValueNode c) {
        assert allOrNoSimdStamps(binary, mul, a, b, c) : "All or no simd stamp failed " + stampString(binary, mul, a, b, c);
        if (isSimdStamp(binary)) {
            return null;
        } else {
            return super.signedMultiplyAddSubLong(binary, mul, a, b, c);
        }
    }

    // GR-31745 TODO add support
    /*
     * Need different logic than parent (need to know input length and pick between mls, smlsl), but
     * should be able to do this.
     */
    @Override
    public ComplexMatchResult signedMultiplyNegLong(MulNode mul, SignExtendNode ext1, SignExtendNode ext2, ValueNode a, ValueNode b) {
        assert allOrNoSimdStamps(mul, ext1, ext2, a, b) : "All or no simd stamp failed " + stampString(mul, ext1, ext2, a, b);
        if (isSimdStamp(mul)) {
            return null;
        } else {
            return super.signedMultiplyNegLong(mul, ext1, ext2, a, b);
        }
    }

    /// Folds two sign extensions (`SMULL`) or two zero extensions (`UMULL`) into a widening
    /// multiply. Both instructions read the low 64 bits of each input and produce a 128-bit
    /// result with twice the input lane width. For example, `smull v0.4s, v1.4h, v2.4h` multiplies
    /// four pairs of signed 16-bit integers to produce four 32-bit products.
    @Override
    protected ComplexMatchResult multiplyLong(MulNode mul, ValueNode a, ValueNode b, AArch64ArithmeticOp op) {
        assert allOrNoSimdStamps(mul, a, b) : "All or no simd stamp failed " + stampString(mul, a, b);
        if (!(mul.stamp(NodeView.DEFAULT) instanceof SimdStamp stamp)) {
            return super.multiplyLong(mul, a, b, op);
        }
        IntegerConvertNode<?> x = (IntegerConvertNode<?>) mul.getX();
        IntegerConvertNode<?> y = (IntegerConvertNode<?>) mul.getY();
        int inputBits = x.getInputBits();
        int resultBits = x.getResultBits();
        if (!(inputBits == y.getInputBits() && resultBits == y.getResultBits() &&
                        (inputBits == Byte.SIZE || inputBits == Short.SIZE || inputBits == Integer.SIZE) &&
                        resultBits == 2 * inputBits && stamp.getVectorLength() * resultBits == 128)) {
            return null;
        }
        return builder -> {
            var result = gen.newVariable(gen.getLIRKind(stamp));
            gen.append(AArch64ArithmeticOp.generateASIMDBinaryInstruction(op, result, gen.asAllocatable(operand(a)), gen.asAllocatable(operand(b))));
            return result;
        };
    }

    /// Tries to replace `blend(permute(a), permute(b))` with one `EXT`, `ZIP`, `UZP`, or `TRN` on
    /// the original inputs. For example, taking even lanes from `[a0, a0, a1, a1]` and odd lanes
    /// from `[b0, b0, b1, b1]` produces `[a0, b0, a1, b1]`, or `ZIP1(a, b)`.
    @MatchRule("(SimdBlendWithConstantMask=blend (AArch64Permute=x a) (AArch64Permute=y b))")
    public ComplexMatchResult permuteFromPair(SimdBlendWithConstantMaskNode blend, AArch64PermuteNode x, ValueNode a, AArch64PermuteNode y, ValueNode b) {
        return matchPairShuffle(blend, x, a, y, b);
    }

    /// Tries to replace `blend(permute(a), b)` with one shuffle. Each selected lane of `b` stays in
    /// place. For example, taking even lanes from `[a1, a1, a3, a3]` and odd lanes from `b`
    /// produces `[a1, b1, a3, b3]`, or `TRN2(a, b)`.
    @MatchRule("(SimdBlendWithConstantMask=blend (AArch64Permute=x a) b)")
    public ComplexMatchResult permuteFromLeft(SimdBlendWithConstantMaskNode blend, AArch64PermuteNode x, ValueNode a, ValueNode b) {
        return matchPairShuffle(blend, x, a, null, b);
    }

    /// Tries to replace `blend(a, permute(b))` with one shuffle. Each selected lane of `a` stays in
    /// place. For example, taking even lanes from `a` and odd lanes from `[b0, b0, b2, b2]`
    /// produces `[a0, b0, a2, b2]`, or `TRN1(a, b)`.
    @MatchRule("(SimdBlendWithConstantMask=blend a (AArch64Permute=y b))")
    public ComplexMatchResult permuteFromRight(SimdBlendWithConstantMaskNode blend, ValueNode a, AArch64PermuteNode y, ValueNode b) {
        return matchPairShuffle(blend, null, a, y, b);
    }

    /* No NEON equivalent. */
    @Override
    public ComplexMatchResult mergeDowncastIntoAddSub(BinaryNode op, ValueNode x, ValueNode y, ConstantNode constant) {
        assert allOrNoSimdStamps(op, x, y, constant) : "All or no simd stamp failed " + stampString(op, x, y, constant);
        if (isSimdStamp(op)) {
            return null;
        } else {
            return super.mergeDowncastIntoAddSub(op, x, y, constant);
        }
    }

    // GR-31745 TODO add support
    /*
     * Should be able to use SADDL, SSUBL to implement some cases.
     */
    @Override
    public ComplexMatchResult mergeSignExtendIntoAddSub(BinaryNode op, UnaryNode ext, ValueNode x, ValueNode y) {
        assert allOrNoSimdStamps(op, ext, x, y) : "All or no simd stamp failed " + stampString(op, ext, x, y);
        if (isSimdStamp(op)) {
            return null;
        } else {
            return super.mergeSignExtendIntoAddSub(op, ext, x, y);
        }
    }

    /* Neon instructions exist: can use parent logic. However, probably is not too beneficial. */
    // public ComplexMatchResult multiplyNegate(ValueNode a, ValueNode b);

    /* Neon instructions exist: can use parent logic. */
    // public ComplexMatchResult multiplyAddSub(BinaryNode binary, ValueNode a, ValueNode b,
    // ValueNode c);

    /* This pattern is not vectorizable. */
    @Override
    public ComplexMatchResult testBitAndBranch(IfNode root, ValueNode value, ConstantNode a) {
        assert allOrNoSimdStamps(root, value, a) : "All or no simd stamp failed " + stampString(root, value, a);
        if (isSimdStamp(root)) {
            throw GraalError.shouldNotReachHereUnexpectedValue(root); // ExcludeFromJacocoGeneratedReport
        } else {
            return super.testBitAndBranch(root, value, a);
        }
    }

    /* This pattern is not vectorizable. */
    @Override
    public ComplexMatchResult checkNegativeAndBranch(IfNode root, IntegerLessThanNode lessNode, ValueNode x, ConstantNode y) {
        assert allOrNoSimdStamps(root, lessNode, x, y) : "All or no simd stamp failed " + stampString(root, lessNode, x, y);
        if (isSimdStamp(root)) {
            throw GraalError.shouldNotReachHereUnexpectedValue(root); // ExcludeFromJacocoGeneratedReport
        } else {
            return super.checkNegativeAndBranch(root, lessNode, x, y);
        }
    }

    /* Neon instructions exist: can use parent logic. */
    // public ComplexMatchResult floatSqrt(FloatConvertNode a, FloatConvertNode b, ValueNode c);

    /// Tries to replace a constant blend and its input permutations with a single shuffle. The
    /// selector chooses `x(a)` for false (`F`) and `y(b)` for true (`T`). Only the selected
    /// lanes matter. For example, with four 32-bit lanes per input (`-` marks an unselected lane):
    ///
    /// | Output lane | 0 | 1 | 2 | 3 |
    /// | --- | --- | --- | --- | --- |
    /// | `x(a)` | a2 | a3 | - | - |
    /// | `y(b)` | - | - | b0 | b1 |
    /// | Selector | F | F | T | T |
    /// | Result | a2 | a3 | b0 | b1 |
    ///
    /// The input supplying lane zero is the first instruction operand. Try `EXT` first: it takes
    /// consecutive lanes from the concatenated inputs, switching inputs exactly when the lane
    /// index wraps to zero. Here `[a2, a3, b0, b1]` matches `EXT(a, b, #8)` because lane 2 starts
    /// at byte offset `2 * 4 = 8`. Reversing the inputs produces `EXT(b, a, #8)` for
    /// `[b2, b3, a0, a1]`.
    ///
    /// Otherwise, the initial run of lanes from one input narrows down the candidates. A run of
    /// half a vector suggests `UZP`; a shorter power-of-two run suggests `ZIP` or `TRN`:
    ///
    /// - `[F, F, T, T]` with `[a0, a2, b0, b2]` matches `UZP1(a, b)`.
    /// - `[F, T, F, T]` with `[a0, b0, a1, b1]` matches `ZIP1(a, b)`.
    /// - `[F, T, F, T]` with `[a0, b0, a2, b2]` matches `TRN1(a, b)`.
    ///
    /// Every selected lane must match: `[a0, b0, a1, b2]` matches neither `ZIP1` nor `TRN1`.
    ///
    /// @param blend constant blend selecting `x(a)` for `false` and `y(b)` for `true`
    /// @param x permutation applied to `a`, or `null` for the identity
    /// @param a source vector for the false arm
    /// @param y permutation applied to `b`, or `null` for the identity
    /// @param b source vector for the true arm
    /// @return the matched instruction, or `null` if no single instruction matches
    private ComplexMatchResult matchPairShuffle(SimdBlendWithConstantMaskNode blend, AArch64PermuteNode x, ValueNode a, AArch64PermuteNode y, ValueNode b) {
        boolean[] selector = blend.getSelector();
        int lanes = selector.length;
        Stamp stamp = blend.stamp(NodeView.DEFAULT);
        LIRKind kind = gen.getLIRKind(stamp);
        int bytes = kind.getPlatformKind().getSizeInBytes();
        if (!((bytes == 8 || bytes == 16) && kind.isValue() && kind.getPlatformKind().getVectorLength() == lanes &&
                        stamp.isCompatible(a.stamp(NodeView.DEFAULT)) && stamp.isCompatible(b.stamp(NodeView.DEFAULT)))) {
            return null;
        }
        int run = 1;
        while (run < lanes && selector[run] == selector[0]) {
            run++;
        }
        if (run == lanes) {
            return null;
        }
        ValueNode firstInput = selector[0] ? b : a;
        ValueNode secondInput = selector[0] ? a : b;
        int elementBytes = bytes / lanes;
        int first = sourceLane(selector[0] ? y : x, 0);
        if (first == lanes - run && isExtract(selector, x, y, first)) {
            return builder -> {
                var result = gen.newVariable(kind);
                gen.append(new AArch64PermuteOp.ExtractOp(result, gen.asAllocatable(operand(firstInput)), gen.asAllocatable(operand(secondInput)), first * elementBytes));
                return result;
            };
        }
        if (!CodeUtil.isPowerOf2(run) || run > lanes / 2) {
            return null;
        }
        if (run == lanes / 2) {
            // UZP1/2: [a0, a2, b0, b2] or [a1, a3, b1, b3]. Lane width is not fixed by the mask.
            for (int group = 1; group <= run; group *= 2) {
                if ((first == 0 || first == group) && matchesGroups(selector, x, y, run, group, first, 2 * group)) {
                    return emitPairPermute(first == 0 ? AArch64PermuteOp.UNZIPEVEN : AArch64PermuteOp.UNZIPODD, kind, group * elementBytes, firstInput, secondInput);
                }
            }
        } else {
            // ZIP1/2: [a0, b0, a1, b1] or [a2, b2, a3, b3].
            // TRN1/2: [a0, b0, a2, b2] or [a1, b1, a3, b3].
            int stride = sourceLane(selector[2 * run] ? y : x, 2 * run) - first;
            AArch64PermuteOp op = AArch64PermuteNode.zipOrTranspose(lanes, run, first, stride);
            if (op != null && matchesGroups(selector, x, y, run, run, first, stride)) {
                return emitPairPermute(op, kind, run * elementBytes, firstInput, secondInput);
            }
        }
        return null;
    }

    /**
     * Builds a match result that emits one two-input NEON shuffle in the matched operand order.
     *
     * @param op matched {@code ZIP}, {@code UZP}, or {@code TRN} operation
     * @param kind LIR kind of the blend result
     * @param laneBytes width in bytes of one instruction lane, which may span several blend lanes
     * @param a first instruction operand, supplying output lane zero
     * @param b second instruction operand
     */
    private ComplexMatchResult emitPairPermute(AArch64PermuteOp op, LIRKind kind, int laneBytes, ValueNode a, ValueNode b) {
        return builder -> {
            var result = gen.newVariable(kind);
            gen.append(new AArch64PermuteOp.ASIMDBinaryOp(op, ElementSize.fromSize(laneBytes * Byte.SIZE), result, gen.asAllocatable(operand(a)), gen.asAllocatable(operand(b))));
            return result;
        };
    }

    /** A missing permute leaves the source lane in its destination position. */
    private static int sourceLane(AArch64PermuteNode permute, int destinationLane) {
        return permute == null ? destinationLane : permute.sourceLane(destinationLane);
    }

    /** A slice of concatenated inputs switches sources exactly when the lane index wraps. */
    private static boolean isExtract(boolean[] selector, AArch64PermuteNode x, AArch64PermuteNode y, int first) {
        int lanes = selector.length;
        assert first > 0 && first < lanes : first;
        for (int i = 1; i < lanes; i++) {
            int lane = first + i;
            boolean fromY = lane < lanes ? selector[0] : !selector[0];
            if (selector[i] != fromY || sourceLane(fromY ? y : x, i) != lane % lanes) {
                return false;
            }
        }
        return true;
    }

    /**
     * Each input supplies alternating runs of output elements. Within the subsequence from either
     * input, copy {@code group} consecutive elements and advance by {@code stride}.
     */
    private static boolean matchesGroups(boolean[] selector, AArch64PermuteNode x, AArch64PermuteNode y, int run, int group, int first, int stride) {
        assert CodeUtil.isPowerOf2(run) && run <= selector.length / 2 : run;
        assert CodeUtil.isPowerOf2(group) && group <= run : group;
        assert stride == group || stride == 2 * group : stride;
        AArch64PermuteNode firstPermute = selector[0] ? y : x;
        AArch64PermuteNode secondPermute = selector[0] ? x : y;
        for (int i = 0; i < selector.length / 2; i++) {
            int dst = i / run * (2 * run) + i % run;
            int src = first + i / group * stride + i % group;
            if (selector[dst] != selector[0] || selector[dst + run] == selector[0] ||
                            sourceLane(firstPermute, dst) != src || sourceLane(secondPermute, dst + run) != src) {
                return false;
            }
        }
        return true;
    }
}
