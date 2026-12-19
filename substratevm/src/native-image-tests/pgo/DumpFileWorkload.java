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
package pgoworkload;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The workload of the dump-file check of the PGO gate: several instrumented processes that run at
 * the same time and dump their profiles into one directory. Each one creates the file named by its
 * first argument to say that it runs, waits until the file named by its second argument exists,
 * and prints its process id. So all of them run before any of them dumps.
 */
public final class DumpFileWorkload {
    public static void main(String[] args) throws Exception {
        Files.createFile(Path.of(args[0]));
        Path go = Path.of(args[1]);
        while (!Files.exists(go)) {
            Thread.sleep(5);
        }
        System.out.println("pid " + ProcessHandle.current().pid());
    }
}
