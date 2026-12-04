;;
;; Copyright (c) 2023, Oracle and/or its affiliates. All rights reserved.
;; DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
;;
;; The Universal Permissive License (UPL), Version 1.0
;;
;; Subject to the condition set forth below, permission is hereby granted to any
;; person obtaining a copy of this software, associated documentation and/or
;; data (collectively the "Software"), free of charge and under any and all
;; copyright rights in the Software, and any and all patent rights owned or
;; freely licensable by each licensor hereunder covering either (i) the
;; unmodified Software as contributed to or provided by such licensor, or (ii)
;; the Larger Works (as defined below), to deal in both
;;
;; (a) the Software, and
;;
;; (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
;; one is included with the Software each a "Larger Work" to which the Software
;; is contributed by such licensors),
;;
;; without restriction, including without limitation the rights to copy, create
;; derivative works of, display, perform, and distribute the Software and make,
;; use, sell, offer for sale, import, export, have made, and have sold the
;; Software and the Larger Work(s), and to sublicense the foregoing rights on
;; either these or other terms.
;;
;; This license is subject to the following condition:
;;
;; The above copyright notice and either this complete permission notice or at a
;; minimum a reference to the UPL must be included in all copies or substantial
;; portions of the Software.
;;
;; THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
;; IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
;; FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
;; AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
;; LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
;; OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
;; SOFTWARE.
;;
(module
    (import "wasi_snapshot_preview1" "path_filestat_get" (func $path_filestat_get (param i32 i32 i32 i32 i32) (result i32)))
    (import "wasi_snapshot_preview1" "path_filestat_set_times" (func $path_filestat_set_times (param i32 i32 i32 i32 i64 i64 i32) (result i32)))
    (memory 1)
    (data (i32.const 0) "file.txt")
    (export "memory" (memory 0))
    ;; Positive results identify syscall failures: set errno or 100 + get errno.
    ;; Negative results identify an unexpected access time (-1) or modification time (-2).
    (func $check_times (result i32) (local $ret i32)

        ;; set times
        (call $path_filestat_set_times
            (i32.const 3) ;; pre-opened "test" directory fd
            (i32.const 0) ;; lookup flags
            (i32.const 0) ;; pointer to file "file.txt"
            (i32.const 8) ;; path length
            (i64.const 1675928482000000000) ;; Thursday, February 9, 2023 7:41:22 AM
            (i64.const 1675928482000000000) ;; Thursday, February 9, 2023 7:41:22 AM
            (i32.const 5) ;; fst flags
        )

        local.tee $ret
        if
            local.get $ret
            return
        end

        ;; Check that times were set correctly
        (call $path_filestat_get
            (i32.const 3) ;; pre-opened "test" directory fd
            (i32.const 0) ;; lookupflags
            (i32.const 0) ;; pointer to path "file.txt"
            (i32.const 8) ;; path length
            (i32.const 8) ;; filestat address
        )

        local.tee $ret
        if
            (return (i32.add (i32.const 100) (local.get $ret)))
        end

        (if (i64.ne (i64.load offset=40 (i32.const 8)) (i64.const 1675928482000000000))
            (then (return (i32.const -1))))
        (if (i64.ne (i64.load offset=48 (i32.const 8)) (i64.const 1675928482000000000))
            (then (return (i32.const -2))))
        i32.const 0
    )

    (func (export "_main") (result i32)
        call $check_times
        ;; Leave the result on the stack, but clear filestat even on failure for snapshot comparisons.
        (memory.fill (i32.const 8) (i32.const 0) (i32.const 64))
    )
)
