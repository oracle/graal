;;
;; Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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

;; Compiled with wasm-tools because WABT does not support packed GC arrays.
;; Regenerate from wasm/:
;; wasm-tools parse src/org.graalvm.wasm.test/src/test/wasm-js-string/builtins.wat -o src/org.graalvm.wasm.test/src/test/wasm-js-string/builtins.wasm
(module
  (type $chars (array (mut i16)))
  (import "wasm:js-string" "cast" (func $cast (param externref) (result (ref extern))))
  (import "wasm:js-string" "test" (func $test (param externref) (result i32)))
  (import "wasm:js-string" "fromCharCodeArray" (func $fromCharCodeArray (param (ref null $chars) i32 i32) (result (ref extern))))
  (import "wasm:js-string" "intoCharCodeArray" (func $intoCharCodeArray (param externref (ref null $chars) i32) (result i32)))
  (import "wasm:js-string" "fromCharCode" (func $fromCharCode (param i32) (result (ref extern))))
  (import "wasm:js-string" "fromCodePoint" (func $fromCodePoint (param i32) (result (ref extern))))
  (import "wasm:js-string" "charCodeAt" (func $charCodeAt (param externref i32) (result i32)))
  (import "wasm:js-string" "codePointAt" (func $codePointAt (param externref i32) (result i32)))
  (import "wasm:js-string" "length" (func $length (param externref) (result i32)))
  (import "wasm:js-string" "concat" (func $concat (param externref externref) (result (ref extern))))
  (import "wasm:js-string" "substring" (func $substring (param externref i32 i32) (result (ref extern))))
  (import "wasm:js-string" "equals" (func $equals (param externref externref) (result i32)))
  (import "wasm:js-string" "compare" (func $compare (param externref externref) (result i32)))

  (func (export "cast") (param externref) (result (ref extern))
    local.get 0
    call $cast)
  (func (export "test") (param externref) (result i32)
    local.get 0
    call $test)
  (func (export "fromCharCodeArray") (param (ref null $chars) i32 i32) (result (ref extern))
    local.get 0
    local.get 1
    local.get 2
    call $fromCharCodeArray)
  (func (export "intoCharCodeArray") (param externref (ref null $chars) i32) (result i32)
    local.get 0
    local.get 1
    local.get 2
    call $intoCharCodeArray)
  (func (export "fromCharCode") (param i32) (result (ref extern))
    local.get 0
    call $fromCharCode)
  (func (export "fromCodePoint") (param i32) (result (ref extern))
    local.get 0
    call $fromCodePoint)
  (func (export "charCodeAt") (param externref i32) (result i32)
    local.get 0
    local.get 1
    call $charCodeAt)
  (func (export "codePointAt") (param externref i32) (result i32)
    local.get 0
    local.get 1
    call $codePointAt)
  (func (export "length") (param externref) (result i32)
    local.get 0
    call $length)
  (func (export "concat") (param externref externref) (result (ref extern))
    local.get 0
    local.get 1
    call $concat)
  (func (export "substring") (param externref i32 i32) (result (ref extern))
    local.get 0
    local.get 1
    local.get 2
    call $substring)
  (func (export "equals") (param externref externref) (result i32)
    local.get 0
    local.get 1
    call $equals)
  (func (export "compare") (param externref externref) (result i32)
    local.get 0
    local.get 1
    call $compare)

  (func (export "newArray") (param $length i32) (param $value i32) (result (ref $chars))
    local.get $value
    local.get $length
    array.new $chars)
  (func (export "arrayLength") (param (ref $chars)) (result i32)
    local.get 0
    array.len)
  (func (export "arrayGet") (param (ref $chars) i32) (result i32)
    local.get 0
    local.get 1
    array.get_u $chars)
  (func (export "arraySet") (param (ref $chars) i32 i32)
    local.get 0
    local.get 1
    local.get 2
    array.set $chars)
)
