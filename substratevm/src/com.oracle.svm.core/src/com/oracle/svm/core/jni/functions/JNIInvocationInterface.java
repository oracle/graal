/*
 * Copyright (c) 2017, 2018, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.jni.functions;

import java.io.PrintStream;

import org.graalvm.nativeimage.LogHandler;
import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.VMRuntime;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.function.CEntryPoint.Publish;
import org.graalvm.nativeimage.c.struct.SizeOf;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CCharPointerPointer;
import org.graalvm.nativeimage.c.type.CIntPointer;
import org.graalvm.nativeimage.c.type.WordPointer;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.Isolates;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.guest.staging.core.headers.LibC;
import com.oracle.svm.core.jfr.events.ShutdownEvent;
import com.oracle.svm.core.jfr.events.ThreadStartEvent;
import com.oracle.svm.core.jni.JNIJavaVMList;
import com.oracle.svm.core.jni.JNIObjectHandles;
import com.oracle.svm.core.jni.JNIThreadLocalEnvironment;
import com.oracle.svm.core.jni.JNIThreadLocalPendingException;
import com.oracle.svm.core.jni.JNIThreadOwnedMonitors;
import com.oracle.svm.core.jni.functions.JNIFunctions.Support.JNIDetachThreadOrDestroyVMPrologue;
import com.oracle.svm.core.jni.functions.JNIFunctions.Support.JNIJavaVMEnterAttachThreadManualJavaThreadPrologue;
import com.oracle.svm.core.jni.functions.JNIInvocationInterface.Support.JNIGetEnvPrologue;
import com.oracle.svm.core.jni.headers.JNIEnvironmentPointer;
import com.oracle.svm.core.jni.headers.JNIErrors;
import com.oracle.svm.core.jni.headers.JNIJavaVM;
import com.oracle.svm.core.jni.headers.JNIJavaVMAttachArgs;
import com.oracle.svm.core.jni.headers.JNIJavaVMInitArgs;
import com.oracle.svm.core.jni.headers.JNIJavaVMInitArgsJDK1_1;
import com.oracle.svm.core.jni.headers.JNIJavaVMOption;
import com.oracle.svm.core.jni.headers.JNIJavaVMPointer;
import com.oracle.svm.core.jni.headers.JNIVersion;
import com.oracle.svm.core.jvmti.JvmtiEnvs;
import com.oracle.svm.core.jvmti.headers.JvmtiExternalEnv;
import com.oracle.svm.core.jvmti.headers.JvmtiVersion;
import com.oracle.svm.core.log.FunctionPointerLogHandler;
import com.oracle.svm.core.monitor.MonitorInflationCause;
import com.oracle.svm.core.monitor.MonitorSupport;
import com.oracle.svm.core.snippets.ImplicitExceptions;
import com.oracle.svm.core.thread.JavaThreads;
import com.oracle.svm.core.thread.PlatformThreads;
import com.oracle.svm.core.thread.RecurringCallbackSupport;
import com.oracle.svm.guest.staging.SubstrateGuestOptions;
import com.oracle.svm.guest.staging.c.CGlobalData;
import com.oracle.svm.guest.staging.c.CGlobalDataFactory;
import com.oracle.svm.guest.staging.c.function.CEntryPointActions;
import com.oracle.svm.guest.staging.c.function.CEntryPointCreateIsolateParameters;
import com.oracle.svm.guest.staging.c.function.CEntryPointErrors;
import com.oracle.svm.guest.staging.c.function.CEntryPointOptions;
import com.oracle.svm.guest.staging.c.function.CEntryPointOptions.NoEpilogue;
import com.oracle.svm.guest.staging.c.function.CEntryPointOptions.NoPrologue;
import com.oracle.svm.guest.staging.c.function.CEntryPointSetup.LeaveDetachThreadEpilogue;
import com.oracle.svm.guest.staging.c.function.CEntryPointSetup.LeaveTearDownIsolateEpilogue;
import com.oracle.svm.guest.staging.core.UnmanagedMemoryUtil;
import com.oracle.svm.guest.staging.core.memory.UntrackedNullableNativeMemory;
import com.oracle.svm.guest.staging.jdk.RuntimeSupport;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.util.BasedOnJDKFile;
import com.oracle.svm.shared.util.Utf8;

/**
 * Implementation of the JNI invocation API for interacting with a Java VM without having an
 * existing context and without linking against the Java VM library beforehand.
 *
 * @see <a href="http://docs.oracle.com/javase/8/docs/technotes/guides/jni/spec/invocation.html">
 *      Java Native Interface Specification: The Invocation API</a>
 */
public final class JNIInvocationInterface {

    // Checkstyle: stop

    public static class Exports {
        /*
         * jint JNI_GetCreatedJavaVMs(JavaVM **vmBuf, jsize bufLen, jsize *nVMs);
         */

        @CEntryPoint(name = "JNI_GetCreatedJavaVMs", include = CEntryPoint.NotIncludedAutomatically.class, publishAs = Publish.SymbolOnly)
        @CEntryPointOptions(prologue = NoPrologue.class, epilogue = NoEpilogue.class)
        @Uninterruptible(reason = "No Java context.")
        static int JNI_GetCreatedJavaVMs(JNIJavaVMPointer vmBuf, int bufLen, CIntPointer nVMs) {
            JNIJavaVMList.gather(vmBuf, bufLen, nVMs);
            return JNIErrors.JNI_OK();
        }

        /*
         * jint JNI_CreateJavaVM(JavaVM **p_vm, void **p_env, void *vm_args);
         */

        static class JNICreateJavaVMPrologue implements CEntryPointOptions.Prologue {
            @Uninterruptible(reason = "prologue")
            static int enter(JNIJavaVMPointer vmBuf, JNIEnvironmentPointer penv, JNIJavaVMInitArgs vmArgs) {
                boolean hasSpecialVmOptions = false;
                CEntryPointCreateIsolateParameters params = Word.nullPointer();
                CCharPointerPointer errorstr = Word.nullPointer();
                if (vmArgs.isNonNull()) {
                    int vmArgc = vmArgs.getNOptions();
                    if (vmArgc > 0) {
                        UnsignedWord size = SizeOf.unsigned(CCharPointerPointer.class).multiply(vmArgc + 1);
                        CCharPointerPointer argv = UntrackedNullableNativeMemory.malloc(size);
                        if (argv.isNull()) {
                            return JNIErrors.JNI_ENOMEM();
                        }

                        // The first argument is reserved for the name of the binary. We use null
                        // when we are called via JNI.
                        int argc = 0;
                        argv.addressOf(argc).write(Word.nullPointer());
                        argc++;

                        Pointer p = (Pointer) vmArgs.getOptions();
                        for (int i = 0; i < vmArgc; i++) {
                            JNIJavaVMOption option = (JNIJavaVMOption) p.add(i * SizeOf.get(JNIJavaVMOption.class));
                            CCharPointer optionString = option.getOptionString();
                            if (optionString.isNonNull()) {
                                // Filter all special VM options as those must be parsed differently
                                // after the isolate creation.
                                if (LibC.strcmp(optionString, Support.CREATEVM_ERRORSTR_OPTION.get()) == 0) {
                                    errorstr = (CCharPointerPointer) option.getExtraInfo();
                                } else if (Support.isSpecialVMOption(optionString)) {
                                    hasSpecialVmOptions = true;
                                } else {
                                    argv.addressOf(argc).write(optionString);
                                    argc++;
                                }
                            }
                        }

                        params = StackValue.get(CEntryPointCreateIsolateParameters.class);
                        UnmanagedMemoryUtil.fill((Pointer) params, SizeOf.unsigned(CEntryPointCreateIsolateParameters.class), (byte) 0);
                        params.setVersion(4);
                        params.setArgc(argc);
                        params.setArgv(argv);
                        params.setIgnoreUnrecognizedArgs(vmArgs.getIgnoreUnrecognized());
                        params.setForJavaMainCall(false);
                    }
                }

                int code = CEntryPointActions.enterCreateIsolate(params);
                if (params.isNonNull()) {
                    UntrackedNullableNativeMemory.free(params.getArgv());
                    params = Word.nullPointer();
                }

                if (code == CEntryPointErrors.NO_ERROR) {
                    // The isolate was created successfully, so we can finish the initialization.
                    int result = Support.finishInitialization(vmBuf, penv, vmArgs, hasSpecialVmOptions);
                    if (result != JNIErrors.JNI_OK()) {
                        // A failed prologue skips the epilogue, so it must release its own isolate.
                        CEntryPointActions.leaveTearDownIsolate();
                        return result;
                    }
                    return result;
                }

                if (errorstr.isNonNull()) {
                    CCharPointer msg = CEntryPointErrors.getDescriptionAsCString(code);
                    CCharPointer msgCopy = msg.isNonNull() ? LibC.strdup(msg) : Word.nullPointer();
                    errorstr.write(msgCopy);
                }
                return JNIFunctions.Support.convertCEntryPointErrorToJNIError(code, true);
            }
        }

        /**
         * This method supports the non-standard option strings detailed in the table below.
         *
         * <pre>
         | optionString       |                         meaning                                                   |
         |====================|===================================================================================|
         | _log               | extraInfo is a pointer to a "void(const char *buf, size_t count)" function.       |
         |                    | Formatted low level log messages are sent to this function.                       |
         |                    | If present, then _flush_log is also required to be present.                       |
         |--------------------|-----------------------------------------------------------------------------------|
         | _fatal_log         | extraInfo is a pointer to a "void(const char *buf, size_t count)" function.       |
         |                    | Formatted low level log messages are sent to this function.                       |
         |                    | This log function is used for logging fatal crash data.                           |
         |--------------------|-----------------------------------------------------------------------------------|
         | _flush_log         | extraInfo is a pointer to a "void()" function.                                    |
         |                    | This function is called when the low level log stream should be flushed.          |
         |                    | If present, then _log is also required to be present.                             |
         |--------------------|-----------------------------------------------------------------------------------|
         | _fatal             | extraInfo is a pointer to a "void()" function.                                    |
         |                    | This function is called when a non-recoverable, fatal error occurs.               |
         |--------------------|-----------------------------------------------------------------------------------|
         | _createvm_errorstr | extraInfo is a "const char**" value.                                              |
         |                    | If CreateJavaVM returns non-zero, then extraInfo is assigned a newly malloc'ed    |
         |                    | 0-terminated C string describing the error if a description is available,         |
         |                    | otherwise extraInfo is set to null.                                               |
         |--------------------|-----------------------------------------------------------------------------------|
         | _javavm_id         | extraInfo is a "jlong*" value.                                                    |
         |                    | An identifier for the current isolate that is guaranteed to be unique for         |
         |                    | the first 2^64 - 1 isolates in the process is returned in *value.                 |
         |--------------------|-----------------------------------------------------------------------------------|
         * </pre>
         *
         * @see LogHandler
         * @see "https://docs.oracle.com/en/java/javase/14/docs/specs/jni/invocation.html#jni_createjavavm"
         */
        @CEntryPoint(name = "JNI_CreateJavaVM", include = CEntryPoint.NotIncludedAutomatically.class, publishAs = Publish.SymbolOnly)
        @CEntryPointOptions(prologue = JNICreateJavaVMPrologue.class)
        static int JNI_CreateJavaVM(@SuppressWarnings("unused") JNIJavaVMPointer vmBuf, @SuppressWarnings("unused") JNIEnvironmentPointer penv, @SuppressWarnings("unused") JNIJavaVMInitArgs vmArgs) {
            return JNIErrors.JNI_OK();
        }

        /*
         * jint JNI_GetDefaultJavaVMInitArgs(void *vm_args);
         */
        @CEntryPoint(name = "JNI_GetDefaultJavaVMInitArgs", include = CEntryPoint.NotIncludedAutomatically.class, publishAs = Publish.SymbolOnly)
        @CEntryPointOptions(prologue = NoPrologue.class, epilogue = NoEpilogue.class)
        @Uninterruptible(reason = "No Java context")
        @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-25+22/src/hotspot/share/prims/jni.cpp#L3506-L3526")
        static int JNI_GetDefaultJavaVMInitArgs(JNIJavaVMInitArgs vmArgs) {
            int version = vmArgs.getVersion();
            int ret = JNIVersion.isSupported(version, false) && version != JNIVersion.JNI_VERSION_1_1()
                            ? JNIErrors.JNI_OK()
                            : JNIErrors.JNI_ERR();
            if (version == JNIVersion.JNI_VERSION_1_1()) {
                /*
                 * Support the protocol used by the java launcher to query the stack size
                 * for the main thread before creating the VM.
                 */
                JNIJavaVMInitArgsJDK1_1 jdk11Args = (JNIJavaVMInitArgsJDK1_1) vmArgs;
                jdk11Args.setVersion(JNIVersion.JNI_VERSION_1_2());

                /*
                 * The only known caller that reads the stack size is the java launcher
                 * in the case where `-Xss` is not specified. In this case, the launcher
                 * wants to use the default stack size for the main thread.
                 */
                long stackSize = PlatformThreads.getDefaultStackSize();
                if (stackSize != 0) {
                    stackSize = PlatformThreads.addStackOverflowGuardZones(stackSize);
                }
                assert stackSize <= Integer.MAX_VALUE : "javaStackSize is int in arguments structure";
                jdk11Args.setJavaStackSize((int) stackSize);
            }
            return ret;
        }

    }

    /*
     * jint AttachCurrentThread(JavaVM *vm, void **p_env, void *thr_args);
     */
    @CEntryPoint(include = CEntryPoint.NotIncludedAutomatically.class, exceptionHandler = JNIFunctions.Support.JNIExceptionHandlerDetachAndReturnJniErr.class, publishAs = Publish.NotPublished)
    @CEntryPointOptions(prologue = JNIJavaVMEnterAttachThreadManualJavaThreadPrologue.class, epilogue = NoEpilogue.class)
    @Uninterruptible(reason = "Permits omitting an epilogue so we can detach in the exception handler.", calleeMustBe = false)
    static int AttachCurrentThread(JNIJavaVM vm, JNIEnvironmentPointer penv, JNIJavaVMAttachArgs args) {
        Support.attachCurrentThread(vm, penv, args, false);
        CEntryPointActions.leave();
        return JNIErrors.JNI_OK();
    }

    /*
     * jint AttachCurrentThreadAsDaemon(JavaVM *vm, void **p_env, void *thr_args);
     */
    @CEntryPoint(include = CEntryPoint.NotIncludedAutomatically.class, exceptionHandler = JNIFunctions.Support.JNIExceptionHandlerDetachAndReturnJniErr.class, publishAs = Publish.NotPublished)
    @CEntryPointOptions(prologue = JNIJavaVMEnterAttachThreadManualJavaThreadPrologue.class, epilogue = NoEpilogue.class)
    @Uninterruptible(reason = "Permits omitting an epilogue so we can detach in the exception handler.", calleeMustBe = false)
    static int AttachCurrentThreadAsDaemon(JNIJavaVM vm, JNIEnvironmentPointer penv, JNIJavaVMAttachArgs args) {
        Support.attachCurrentThread(vm, penv, args, true);
        CEntryPointActions.leave();
        return JNIErrors.JNI_OK();
    }

    /*
     * jint DetachCurrentThread(JavaVM *vm);
     */
    @CEntryPoint(include = CEntryPoint.NotIncludedAutomatically.class, publishAs = Publish.NotPublished)
    @CEntryPointOptions(prologue = JNIDetachThreadOrDestroyVMPrologue.class, epilogue = LeaveDetachThreadEpilogue.class)
    static int DetachCurrentThread(@SuppressWarnings("unused") JNIJavaVM vm) {
        // The epilogue will detach the current thread even if an error is returned here.
        // For that reason, we perform additional checks in the prologue and can return early there.

        Throwable throwable = JNIThreadLocalPendingException.get();
        if (throwable != null) {
            JavaThreads.dispatchUncaughtException(Thread.currentThread(), throwable);
        }

        // JNI specification requires releasing all owned monitors
        Support.releaseCurrentThreadOwnedMonitors();
        return JNIErrors.JNI_OK();
    }

    /*
     * jint DestroyJavaVM(JavaVM *vm);
     */
    @CEntryPoint(include = CEntryPoint.NotIncludedAutomatically.class, publishAs = Publish.NotPublished)
    @CEntryPointOptions(prologue = JNIDetachThreadOrDestroyVMPrologue.class, epilogue = LeaveTearDownIsolateEpilogue.class)
    @SuppressWarnings("unused")
    static int DestroyJavaVM(JNIJavaVM vm) {
        // The epilogue will tear down the isolate even if an error is returned here.
        // For that reason, we perform additional checks in the prologue and can return early there.

        /* Keep this shutdown logic in sync with the shutdown logic in JavaMainWrapper. */
        RecurringCallbackSupport.suspendCallbackTimer("Recurring callbacks can't be executed during shutdown.");

        PlatformThreads.singleton().joinAllNonDaemonsInNative();
        ShutdownEvent.emit("No remaining non-daemon Java threads", false);

        try {
            VMRuntime.shutdown();
            /* Teardown hooks are executed by the epilogue. */
        } catch (Throwable ignored) {
        }
        return JNIErrors.JNI_OK();
    }

    /*
     * jint GetEnv(JavaVM *vm, void **env, jint version);
     */
    @CEntryPoint(include = CEntryPoint.NotIncludedAutomatically.class, publishAs = Publish.NotPublished)
    @CEntryPointOptions(prologue = JNIGetEnvPrologue.class)
    @SuppressWarnings("unused")
    static int GetEnv(JNIJavaVM vm, WordPointer env, int version) {
        if (SubstrateOptions.JVMTI.getValue() && JvmtiVersion.isSupported(version)) {
            JvmtiExternalEnv jvmtiEnv = JvmtiEnvs.singleton().create();
            env.write(jvmtiEnv);
            return JNIErrors.JNI_OK();
        } else if (JNIVersion.isSupported(version, false)) {
            env.write(JNIThreadLocalEnvironment.getAddress());
            return JNIErrors.JNI_OK();
        } else {
            env.write(Word.nullPointer());
            return JNIErrors.JNI_EVERSION();
        }
    }

    // Checkstyle: resume

    /**
     * Helper code for JNI invocation API functions. This is an inner class because the outer
     * methods must match JNI invocation API functions.
     */
    static class Support {

        private static final CGlobalData<CCharPointer> JAVA_VM_ID_OPTION = CGlobalDataFactory.createCString("_javavm_id");
        private static final CGlobalData<CCharPointer> CREATEVM_ERRORSTR_OPTION = CGlobalDataFactory.createCString("_createvm_errorstr");

        static class JNIGetEnvPrologue implements CEntryPointOptions.Prologue {
            @Uninterruptible(reason = "prologue")
            static int enter(JNIJavaVM vm, WordPointer env) {
                if (vm.isNull() || env.isNull()) {
                    return JNIErrors.JNI_ERR();
                }
                if (!CEntryPointActions.isCurrentThreadAttachedTo(vm.getFunctions().getIsolate())) {
                    env.write(Word.nullPointer());
                    return JNIErrors.JNI_EDETACHED();
                }
                if (CEntryPointActions.enterByIsolate(vm.getFunctions().getIsolate()) != 0) {
                    return JNIErrors.JNI_ERR();
                }
                return JNIErrors.JNI_OK();
            }
        }

        static void attachCurrentThread(JNIJavaVM vm, JNIEnvironmentPointer penv, JNIJavaVMAttachArgs args, boolean asDaemon) {
            if (penv.isNull() || vm.notEqual(JNIFunctionTables.singleton().getGlobalJavaVM())) {
                throw ImplicitExceptions.CACHED_ILLEGAL_ARGUMENT_EXCEPTION;
            }

            penv.write(JNIThreadLocalEnvironment.getAddress());
            ThreadGroup group = null;
            String name = null;
            if (args.isNonNull() && args.getVersion() != JNIVersion.JNI_VERSION_1_1()) {
                group = JNIObjectHandles.getObject(args.getGroup());
                name = Utf8.utf8ToString(args.getName());
            }

            /*
             * Ignore if a Thread object has already been assigned: "If the thread has already been
             * attached via either AttachCurrentThread or AttachCurrentThreadAsDaemon, this routine
             * simply sets the value pointed to by penv to the JNIEnv of the current thread. In this
             * case neither AttachCurrentThread nor this routine have any effect on the daemon
             * status of the thread."
             */
            PlatformThreads.ensureCurrentThreadHasThreadObject(name, group, asDaemon);
        }

        static void releaseCurrentThreadOwnedMonitors() {
            JNIThreadOwnedMonitors.forEach((obj, depth) -> {
                for (int i = 0; i < depth; i++) {
                    MonitorSupport.singleton().monitorExit(obj, MonitorInflationCause.VM_INTERNAL);
                }
                assert !Thread.holdsLock(obj);
            });
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        static boolean isSpecialVMOption(CCharPointer str) {
            // NOTE: could check version, extra options (-verbose etc.), hooks etc.
            return FunctionPointerLogHandler.isJniVMOption(str) || isJavaVmId(str);
        }

        @Uninterruptible(reason = "Called from uninterruptible code.", mayBeInlined = true)
        static boolean isJavaVmId(CCharPointer str) {
            return LibC.strcmp(str, JAVA_VM_ID_OPTION.get()) == 0;
        }

        @Uninterruptible(reason = "Called after creating the isolate, so there is no need to be uninterruptible.", calleeMustBe = false)
        static int finishInitialization(JNIJavaVMPointer vmBuf, JNIEnvironmentPointer penv, JNIJavaVMInitArgs vmArgs, boolean hasSpecialVmOptions) {
            return finishInitialization0(vmBuf, penv, vmArgs, hasSpecialVmOptions);
        }

        private static int finishInitialization0(JNIJavaVMPointer vmBuf, JNIEnvironmentPointer penv, JNIJavaVMInitArgs vmArgs, boolean hasSpecialVmOptions) {
            WordPointer javaVmIdPointer = Word.nullPointer();
            if (hasSpecialVmOptions) {
                javaVmIdPointer = parseVMOptions(vmArgs);
            }
            if (SubstrateGuestOptions.InitializeVM.getValue()) {
                /*
                 * `JNI_CreateJavaVM` reaches this point only after all JNI VM options have been
                 * applied, so startup hooks can safely observe the final launcher configuration
                 * before any libjvm-backed Crema main dispatch begins.
                 */
                try {
                    VMRuntime.initialize();
                } catch (Exception | Error e) {
                    PrintStream log = Log.logStream();
                    log.println("Error occurred during initialization of boot layer");
                    printErrorWithoutStackTrace(log, e);
                    return JNIErrors.JNI_ERR();
                }
            }

            JNIJavaVM javaVm = JNIFunctionTables.singleton().getGlobalJavaVM();
            JNIJavaVMList.addJavaVM(javaVm);
            if (javaVmIdPointer.isNonNull()) {
                long javaVmId = Isolates.getIsolateId();
                javaVmIdPointer.write(Word.pointer(javaVmId));
            }
            RuntimeSupport.getRuntimeSupport().addTearDownHook(new RuntimeSupport.Hook() {
                @Override
                public void execute(boolean isFirstIsolate) {
                    JNIJavaVMList.removeJavaVM(javaVm);
                }
            });
            vmBuf.write(javaVm);
            penv.write(JNIThreadLocalEnvironment.getAddress());
            ThreadStartEvent.emit(Thread.currentThread(), null);
            return JNIErrors.JNI_OK();
        }

        private static void printErrorWithoutStackTrace(PrintStream log, Throwable error) {
            // Match the launcher-style boot-layer diagnostics without volatile Java stack frames.
            Throwable current = error;
            while (current != null) {
                if (current == error) {
                    log.println(current);
                } else {
                    log.println("Caused by: " + current);
                }
                current = current.getCause();
            }
        }

        static WordPointer parseVMOptions(JNIJavaVMInitArgs vmArgs) {
            WordPointer javaVmIdPointer = Word.nullPointer();
            Pointer p = (Pointer) vmArgs.getOptions();
            int vmArgc = vmArgs.getNOptions();
            for (int i = 0; i < vmArgc; i++) {
                JNIJavaVMOption option = (JNIJavaVMOption) p.add(i * SizeOf.get(JNIJavaVMOption.class));
                CCharPointer optionString = option.getOptionString();
                if (isJavaVmId(optionString)) {
                    javaVmIdPointer = option.getExtraInfo();
                } else {
                    FunctionPointerLogHandler.parseJniVMOption(optionString, option.getExtraInfo());
                }
            }
            FunctionPointerLogHandler.afterParsingJniVMOptions();
            return javaVmIdPointer;
        }
    }
}
