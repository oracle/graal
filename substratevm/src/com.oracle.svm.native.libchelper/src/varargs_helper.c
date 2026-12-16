/*
 * Copyright (c) 2023, 2024, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation. Oracle designates this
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

#ifndef _WIN64

#ifdef __linux__
#define _GNU_SOURCE
#include <sys/mman.h>
#endif

#include <stdio.h>
#include <fcntl.h>
#include <unistd.h>

/* On some platforms the varargs calling convention doesn't match regular calls
 * (e.g. darwin-aarch64 or linux-riscv). Instead of implementing varargs
 * support for @CFunction we add C helpers so that the C compiler resolves the
 * ABI specifics for us.
 */

/* open(2) has a variadic signature on POSIX:
 *
 *    int open(const char *path, int oflag, ...);
 */
int openSII(const char *pathname, int flags, int mode)
{
    return open(pathname, flags, mode);
}

int openatISII(int dirfd, const char *pathname, int flags, int mode)
{
    return openat(dirfd, pathname, flags, mode);
}

#ifdef __linux__
void *mremapP(void *old_address, size_t old_size, size_t new_size, int flags, void *new_address) {
    return mremap(old_address, old_size, new_size, flags, new_address);
}
#endif

#endif

#ifdef _WIN64
#include <stdio.h>
#include <windows.h>
#endif

void printFatalError(const char *message, int code)
{
    char buffer[4096];
    /* Keep this fatal path allocation-free and leave room for CRLF if the message is truncated. */
    size_t maxFormatted = sizeof(buffer) - 2;
    int length;
    if (message == NULL) {
        length = snprintf(buffer, maxFormatted, "Fatal error (code %d)", code);
    } else {
        int suffixLength = snprintf(NULL, 0, " (code %d)", code);
        if (suffixLength < 0 || (size_t) suffixLength >= maxFormatted - sizeof("Fatal error: ")) {
            return;
        }
        int maxMessageLength = (int) (maxFormatted - sizeof("Fatal error: ") - (size_t) suffixLength);
        length = snprintf(buffer, maxFormatted, "Fatal error: %.*s (code %d)", maxMessageLength, message, code);
    }
    if (length < 0) {
        return;
    }
    if ((size_t) length >= maxFormatted) {
        length = (int) maxFormatted - 1;
    }
#ifdef _WIN64
    buffer[length++] = '\r';
#endif
    buffer[length++] = '\n';

#ifdef _WIN64
    /* The CRT stderr stream may be in Unicode mode, so write the formatted bytes directly. */
    HANDLE stderrHandle = GetStdHandle(STD_ERROR_HANDLE);
    if (stderrHandle != NULL && stderrHandle != INVALID_HANDLE_VALUE) {
        DWORD written;
        WriteFile(stderrHandle, buffer, (DWORD) length, &written, NULL);
    }
#else
    (void) write(STDERR_FILENO, buffer, (size_t) length);
#endif
}
