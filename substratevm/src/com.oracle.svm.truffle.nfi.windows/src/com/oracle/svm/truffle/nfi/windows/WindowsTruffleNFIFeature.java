/*
 * Copyright (c) 2019, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.truffle.nfi.windows;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.UnmanagedMemory;
import org.graalvm.nativeimage.c.CContext;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CIntPointer;
import org.graalvm.nativeimage.c.type.CTypeConversion;
import org.graalvm.nativeimage.c.type.WordPointer;
import org.graalvm.word.PointerBase;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.jdk.PlatformNativeLibrarySupport;
import com.oracle.svm.guest.staging.core.windows.WindowsUtils;
import com.oracle.svm.guest.staging.core.windows.headers.LibLoaderAPI;
import com.oracle.svm.guest.staging.core.windows.headers.Process;
import com.oracle.svm.guest.staging.core.windows.headers.WinBase.HANDLE;
import com.oracle.svm.guest.staging.core.windows.headers.WinBase.HMODULE;
import com.oracle.svm.guest.staging.core.windows.headers.WindowsDirectives;
import com.oracle.svm.guest.staging.core.windows.headers.WindowsLibC;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.DisallowLayered;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.RuntimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.truffle.nfi.Target_com_oracle_truffle_nfi_backend_libffi_NFIUnsatisfiedLinkError;
import com.oracle.svm.truffle.nfi.TruffleNFIFeature;
import com.oracle.svm.truffle.nfi.TruffleNFISupport;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.exception.AbstractTruffleException;

public final class WindowsTruffleNFIFeature implements InternalFeature {

    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return ImageSingletons.contains(TruffleNFIFeature.class) && Platform.includedIn(Platform.WINDOWS.class);
    }

    @Override
    public void duringSetup(DuringSetupAccess access) {
        WindowsTruffleNFISupport.initialize();
    }
}

@SingletonTraits(access = RuntimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class, other = DisallowLayered.class)
final class WindowsTruffleNFISupport extends TruffleNFISupport {
    static void initialize() {
        ImageSingletons.add(TruffleNFISupport.class, new WindowsTruffleNFISupport());
    }

    private WindowsTruffleNFISupport() {
        super("_errno");
    }

    @Override
    protected CCharPointer strdupImpl(CCharPointer src) {
        return WindowsLibC.strdup(src);
    }

    @Override
    protected long loadLibraryImpl(long nativeContext, String name, int flags) {
        String dllPath = name;
        HMODULE dlhandle;
        try (WindowsUtils.WCharPointerHolder dllpathPin = WindowsUtils.toWideCString(dllPath)) {
            dlhandle = LibLoaderAPI.LoadLibraryExW(dllpathPin.get(), Word.nullPointer(), flags);
        }
        if (dlhandle.isNull()) {
            CompilerDirectives.transferToInterpreter();
            throw SubstrateUtil.cast(new Target_com_oracle_truffle_nfi_backend_libffi_NFIUnsatisfiedLinkError(WindowsUtils.lastErrorString(dllPath)), AbstractTruffleException.class);
        }
        return dlhandle.rawValue();
    }

    @Override
    protected void freeLibraryImpl(long library) {
        LibLoaderAPI.FreeLibrary(Word.pointer(library));
    }

    @Override
    protected long lookupImpl(long nativeContext, long library, String name) {
        // clear previous error
        // Dlfcn.dlerror();
        PlatformNativeLibrarySupport nativeLibrarySupport = PlatformNativeLibrarySupport.singleton();

        PointerBase ret;
        if (library == 0) {
            /*
             * The "default" library: mirror dlsym(RTLD_DEFAULT, ...) over the whole process, like
             * the JNI implementation in lookup_win32.c. findBuiltinSymbol only searches the image
             * executable's own export table.
             */
            ret = nativeLibrarySupport.findBuiltinSymbol(name);
            if (ret.isNull()) {
                ret = lookupInLoadedModules(name);
            }
        } else {
            try (CTypeConversion.CCharPointerHolder symbol = CTypeConversion.toCString(name)) {
                ret = LibLoaderAPI.GetProcAddress(Word.pointer(library), symbol.get());
            }
        }

        if (ret.isNull()) {
            CompilerDirectives.transferToInterpreter();
            throw SubstrateUtil.cast(new Target_com_oracle_truffle_nfi_backend_libffi_NFIUnsatisfiedLinkError(WindowsUtils.lastErrorString(name)), AbstractTruffleException.class);
        }
        return ret.rawValue();
    }

    /** Initial capacity of the module handle buffer; grown once if the process has more. */
    private static final int INITIAL_MODULE_CAPACITY = 128;

    /** Size of an {@code HMODULE}. Native image supports only 64-bit Windows. */
    private static final int HMODULE_SIZE = Long.BYTES;

    private static PointerBase lookupInLoadedModules(String name) {
        HANDLE process = Process.NoTransitions.GetCurrentProcess();
        CIntPointer needed = StackValue.get(CIntPointer.class);
        int capacity = INITIAL_MODULE_CAPACITY * HMODULE_SIZE;
        for (int attempt = 0; attempt < 2; attempt++) {
            WordPointer modules = UnmanagedMemory.malloc(capacity);
            try {
                if (Psapi.K32EnumProcessModules(process, modules, capacity, needed) == 0) {
                    return Word.nullPointer();
                }
                int written = needed.read();
                if (written > capacity && attempt == 0) {
                    /* More modules than fit the buffer. Retry once with an exactly sized one. */
                    capacity = written;
                    continue;
                }
                /*
                 * A concurrent load may have grown the set since the call; only trust what was
                 * written.
                 */
                int count = Math.min(written, capacity) / HMODULE_SIZE;
                try (CTypeConversion.CCharPointerHolder symbol = CTypeConversion.toCString(name)) {
                    for (int i = 0; i < count; i++) {
                        HMODULE module = modules.read(i);
                        PointerBase ret = LibLoaderAPI.GetProcAddress(module, symbol.get());
                        if (ret.isNonNull()) {
                            return ret;
                        }
                    }
                }
                return Word.nullPointer();
            } finally {
                UnmanagedMemory.free(modules);
            }
        }
        return Word.nullPointer();
    }
}

/**
 * {@code EnumProcessModules} is declared in psapi.h, but kernel32.dll exports it as
 * {@code K32EnumProcessModules} on Windows 7 and later, so binding that name needs no extra import
 * library.
 */
@Platforms(Platform.WINDOWS.class)
@CContext(WindowsDirectives.class)
final class Psapi {
    // Checkstyle: stop
    @CFunction
    static native int K32EnumProcessModules(HANDLE hProcess, WordPointer lphModule, int cb, CIntPointer lpcbNeeded);
    // Checkstyle: resume
}
