/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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

.section .far_branch.caller,"ax",%progbits
.globl far_branch_caller
.hidden far_branch_caller
.type far_branch_caller,%function
far_branch_caller:
    hint #34 // bti c for the indirect call from the ELF loader
    b far_branch_target

.section .far_branch.padding,"ax",%nobits
// Keep the target beyond the signed 26-bit branch range without storing the padding in the object.
.skip 128 * 1024 * 1024

.section .far_branch.target,"ax",%progbits
.global far_branch_target
.hidden far_branch_target
.type far_branch_target,%function
far_branch_target:
    ret

.section .init_array,"aw",%init_array
.xword far_branch_caller

.section .note.GNU-stack,"",%progbits
