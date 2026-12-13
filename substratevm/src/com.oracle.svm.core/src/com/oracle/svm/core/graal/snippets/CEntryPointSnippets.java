/*
 * Copyright (c) 2012, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.graal.snippets;

import static com.oracle.svm.core.graal.nodes.WriteCodeBaseNode.writeCurrentVMCodeBase;
import static com.oracle.svm.core.graal.nodes.WriteCurrentVMThreadNode.writeCurrentVMThread;
import static com.oracle.svm.core.graal.nodes.WriteHeapBaseNode.writeCurrentVMHeapBase;
import static com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess.Access.NO_ALLOCATION;
import static com.oracle.svm.shared.NeverInline.CALLER_CATCHES_IMPLICIT_EXCEPTIONS;
import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;
import static com.oracle.svm.shared.util.VMError.shouldNotReachHereUnexpectedInput;
import static jdk.graal.compiler.core.common.spi.ForeignCallDescriptor.CallSideEffect.HAS_SIDE_EFFECT;

import java.util.Map;

import org.graalvm.nativeimage.CurrentIsolate;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Isolate;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.c.function.CodePointer;
import org.graalvm.nativeimage.c.struct.SizeOf;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CLongPointer;
import org.graalvm.nativeimage.c.type.WordPointer;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;
import org.graalvm.word.PointerBase;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.guest.staging.core.thread.OSThreadLocals;
import com.oracle.svm.core.AssertionsSupport;
import com.oracle.svm.core.CPUFeatureAccess;
import com.oracle.svm.core.IsolateListenerSupport;
import com.oracle.svm.core.Isolates;
import com.oracle.svm.core.SubstrateDiagnostics;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateSegfaultHandler;
import com.oracle.svm.core.c.BooleanPointer;
import com.oracle.svm.core.c.NonmovableArrays;
import com.oracle.svm.core.c.function.CEntryPointNativeFunctions;
import com.oracle.svm.core.c.locale.LocaleSupport;
import com.oracle.svm.core.code.CodeInfoTable;
import com.oracle.svm.core.code.ImageCodeInfo;
import com.oracle.svm.core.graal.meta.SubstrateForeignCallsProvider;
import com.oracle.svm.core.graal.nodes.CEntryPointEnterNode;
import com.oracle.svm.core.graal.nodes.CEntryPointLeaveNode;
import com.oracle.svm.core.graal.nodes.CEntryPointUtilityNode;
import com.oracle.svm.guest.staging.core.heap.Heap;
import com.oracle.svm.core.heap.PhysicalMemory;
import com.oracle.svm.core.heap.ReferenceHandler;
import com.oracle.svm.core.heap.ReferenceHandlerThread;
import com.oracle.svm.core.heap.ReferenceInternals;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.imagelayer.ImageLayerRuntimeSupport;
import com.oracle.svm.core.imagelayer.ImageLayerSection;
import com.oracle.svm.core.jdk.PlatformNativeLibrarySupport;
import com.oracle.svm.core.jdk.SignalHandlerSupport;
import com.oracle.svm.core.os.CommittedMemoryProvider;
import com.oracle.svm.core.os.MemoryProtectionProvider;
import com.oracle.svm.core.os.VirtualMemoryProvider;
import com.oracle.svm.core.pltgot.PLTGOTConfiguration;
import com.oracle.svm.core.snippets.SnippetRuntime;
import com.oracle.svm.core.snippets.SnippetRuntime.SubstrateForeignCallDescriptor;
import com.oracle.svm.guest.staging.snippets.SubstrateForeignCallTarget;
import com.oracle.svm.guest.staging.core.stack.StackOverflowCheck;
import com.oracle.svm.core.thread.IsolateThreadCache;
import com.oracle.svm.core.thread.PlatformThreads;
import com.oracle.svm.core.thread.RecurringCallbackSupport;
import com.oracle.svm.core.thread.ThreadListenerSupport;
import com.oracle.svm.core.thread.ThreadStatusTransition;
import com.oracle.svm.core.thread.VMOperationControl;
import com.oracle.svm.core.thread.VMThreads;
import com.oracle.svm.core.thread.VMThreads.SafepointBehavior;
import com.oracle.svm.guest.staging.ArgsSupport;
import com.oracle.svm.guest.staging.IsolateArgumentParser;
import com.oracle.svm.guest.staging.IsolateArguments;
import com.oracle.svm.guest.staging.JavaMainSupport;
import com.oracle.svm.guest.staging.SubstrateGuestOptions;
import com.oracle.svm.guest.staging.c.CGlobalData;
import com.oracle.svm.guest.staging.c.CGlobalDataFactory;
import com.oracle.svm.guest.staging.c.function.CEntryPointActions;
import com.oracle.svm.guest.staging.c.function.CEntryPointCreateIsolateParameters;
import com.oracle.svm.guest.staging.c.function.CEntryPointErrors;
import com.oracle.svm.guest.staging.core.UnmanagedMemoryUtil;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.guest.staging.core.graal.stackvalue.UnsafeStackValue;
import com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess;
import com.oracle.svm.guest.staging.jdk.RuntimeSupport;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.guest.staging.option.RuntimeOptionParser;
import com.oracle.svm.guest.staging.option.RuntimeOptionValues;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.singletons.MultiLayeredImageSingleton;
import com.oracle.svm.shared.util.UnsignedUtils;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.graal.compiler.api.replacements.Snippet;
import jdk.graal.compiler.core.common.spi.ForeignCallDescriptor;
import jdk.graal.compiler.graph.Node;
import jdk.graal.compiler.graph.Node.ConstantNodeParameter;
import jdk.graal.compiler.graph.Node.NodeIntrinsic;
import jdk.graal.compiler.nodes.PauseNode;
import jdk.graal.compiler.nodes.extended.ForeignCallNode;
import jdk.graal.compiler.nodes.spi.LoweringTool;
import jdk.graal.compiler.options.OptionValues;
import jdk.graal.compiler.phases.util.Providers;
import jdk.graal.compiler.replacements.SnippetTemplate;
import jdk.graal.compiler.replacements.SnippetTemplate.Arguments;
import jdk.graal.compiler.replacements.SnippetTemplate.SnippetInfo;
import jdk.graal.compiler.replacements.Snippets;
import jdk.internal.misc.Unsafe;

/**
 * Snippets for calling from C to Java. See {@link CEntryPointActions} and
 * {@link CEntryPointNativeFunctions} for descriptions of the different ways of entering Java, and
 * later returning to C. This class is the inverse of {@link CFunctionSnippets}.
 *
 * This code transitions thread states, handles when a safepoint is in progress, sets the thread
 * register (if multi-threaded), and sets the heap base register.
 */
public final class CEntryPointSnippets extends SubstrateTemplates implements Snippets {

    private static final Unsafe UNSAFE = Unsafe.getUnsafe();

    public static final SubstrateForeignCallDescriptor CREATE_ISOLATE = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "createIsolate",
                    HAS_SIDE_EFFECT, LocationIdentity.any());
    public static final SubstrateForeignCallDescriptor INITIALIZE_ISOLATE = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "initializeIsolate",
                    HAS_SIDE_EFFECT, LocationIdentity.any());
    public static final SubstrateForeignCallDescriptor ATTACH_THREAD = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "attachThread",
                    HAS_SIDE_EFFECT, LocationIdentity.any());
    public static final SubstrateForeignCallDescriptor ATTACH_NEWLY_STARTED_THREAD = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "attachNewlyStartedThread",
                    HAS_SIDE_EFFECT, LocationIdentity.any());
    public static final SubstrateForeignCallDescriptor ENSURE_JAVA_THREAD = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "ensureJavaThread",
                    HAS_SIDE_EFFECT, LocationIdentity.any());
    public static final SubstrateForeignCallDescriptor PROTECT_YELLOW_ZONE = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "protectYellowZone",
                    HAS_SIDE_EFFECT, LocationIdentity.any());

    public static final SubstrateForeignCallDescriptor ENTER_BY_ISOLATE = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "enterByIsolate",
                    HAS_SIDE_EFFECT, LocationIdentity.any());

    public static final SubstrateForeignCallDescriptor DETACH_CURRENT_THREAD = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "detachCurrentThread",
                    HAS_SIDE_EFFECT, LocationIdentity.any());

    public static final SubstrateForeignCallDescriptor REPORT_EXCEPTION = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "reportException",
                    HAS_SIDE_EFFECT, LocationIdentity.any());
    public static final SubstrateForeignCallDescriptor TEAR_DOWN_ISOLATE = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "tearDownIsolate",
                    HAS_SIDE_EFFECT, LocationIdentity.any());
    public static final SubstrateForeignCallDescriptor IS_ATTACHED = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "isAttached", HAS_SIDE_EFFECT, LocationIdentity.any());
    public static final SubstrateForeignCallDescriptor FAIL_FATALLY = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "failFatally", HAS_SIDE_EFFECT, LocationIdentity.any());
    public static final SubstrateForeignCallDescriptor VERIFY_ISOLATE_THREAD = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "verifyIsolateThread", HAS_SIDE_EFFECT,
                    LocationIdentity.any());
    public static final SubstrateForeignCallDescriptor INIT_CODE_BASE = SnippetRuntime.findForeignCall(CEntryPointSnippets.class, "initCodeBase", HAS_SIDE_EFFECT, LocationIdentity.any());

    public static final SubstrateForeignCallDescriptor[] FOREIGN_CALLS = {CREATE_ISOLATE, INITIALIZE_ISOLATE, ATTACH_THREAD, ATTACH_NEWLY_STARTED_THREAD, ENSURE_JAVA_THREAD, PROTECT_YELLOW_ZONE,
                    ENTER_BY_ISOLATE, DETACH_CURRENT_THREAD, REPORT_EXCEPTION, TEAR_DOWN_ISOLATE, IS_ATTACHED, FAIL_FATALLY, VERIFY_ISOLATE_THREAD, INIT_CODE_BASE};

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native int runtimeCall(@ConstantNodeParameter ForeignCallDescriptor descriptor, CEntryPointCreateIsolateParameters parameters);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native int runtimeCall(@ConstantNodeParameter ForeignCallDescriptor descriptor, Isolate isolate, BooleanPointer wasAlreadyAttachedPtr);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native int runtimeCall(@ConstantNodeParameter ForeignCallDescriptor descriptor, IsolateThread thread);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native int runtimeCall(@ConstantNodeParameter ForeignCallDescriptor descriptor, Isolate isolate);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native int runtimeCall(@ConstantNodeParameter ForeignCallDescriptor descriptor);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native int runtimeCall(@ConstantNodeParameter ForeignCallDescriptor descriptor, boolean wasAlreadyAttached);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native int runtimeCall(@ConstantNodeParameter ForeignCallDescriptor descriptor, Throwable exception);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native int runtimeCallInitializeIsolate(@ConstantNodeParameter ForeignCallDescriptor descriptor, CEntryPointCreateIsolateParameters parameters);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native boolean runtimeCallIsAttached(@ConstantNodeParameter ForeignCallDescriptor descriptor, Isolate isolate);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native void runtimeCallVerifyThread(@ConstantNodeParameter ForeignCallDescriptor descriptor, IsolateThread thread, boolean foundInThreadList);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native void runtimeCallFailFatally(@ConstantNodeParameter ForeignCallDescriptor descriptor, int code, CCharPointer message);

    @NodeIntrinsic(value = ForeignCallNode.class)
    public static native void runtimeCallInitCodeBase(@ConstantNodeParameter ForeignCallDescriptor descriptor);

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    private static void setHeapBase(PointerBase heapBase) {
        writeCurrentVMHeapBase(heapBase);
        if (MemoryProtectionProvider.isAvailable()) {
            MemoryProtectionProvider.singleton().unlockCurrentIsolate();
        }
    }

    /**
     * Initializes the code base register, which accesses the heap using the heap base register. To
     * prevent the compiler from moving reads from this method to before the heap base register is
     * initialized in a caller, this method is a foreign call target that does not get inlined.
     */
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    @Uninterruptible(reason = "Thread state not yet set up.")
    private static void initCodeBase() {
        CodePointer codeBase;
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            /* Layered ImageSingleton handling is not ready yet at this point. */
            Pointer initialLayerSection = ImageLayerSection.getInitialLayerSection().get();
            int codeStartEntry = ImageLayerSection.getEntryOffset(ImageLayerSection.SectionEntries.CODE_START);
            codeBase = initialLayerSection.readWord(codeStartEntry);
        } else {
            ImageCodeInfo imageCodeInfo = MultiLayeredImageSingleton.getForLayer(ImageCodeInfo.class, MultiLayeredImageSingleton.INITIAL_LAYER_NUMBER);
            codeBase = imageCodeInfo.getCodeStart();
        }
        writeCurrentVMCodeBase(codeBase);
    }

    /**
     * Use {@link #initBaseRegisters} instead. Calling this method is not necessary unless
     * heap-relative addressing is needed before the heap is fully set up.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static void earlyInitHeapBase(PointerBase heapBase) {
        setHeapBase(heapBase);
    }

    /**
     * Sets the heap base register to the provided value. If the code base register is in use,
     * initializes it to contain the code base address.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static void initBaseRegisters(PointerBase heapBase) {
        setHeapBase(heapBase);
        if (SubstrateOptions.useRelativeCodePointers()) {
            runtimeCallInitCodeBase(INIT_CODE_BASE);
        }
    }

    /** Initializes the reserved registers from an initialized isolate thread without a foreign call. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static void initReservedRegisters(IsolateThread thread) {
        writeCurrentVMThread(thread);
        setHeapBase(Isolates.getHeapBase(VMThreads.IsolateTL.get(thread)));
        if (SubstrateOptions.useRelativeCodePointers()) {
            writeCurrentVMCodeBase(VMThreads.CodeBaseTL.get(thread));
        }
    }

    /** Sets the heap base register, and if in use, the code base register, to the given values. */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static void initBaseRegisters(PointerBase heapBase, PointerBase codeBase) {
        setHeapBase(heapBase);
        if (SubstrateOptions.useRelativeCodePointers()) {
            writeCurrentVMCodeBase(codeBase);
        }
    }

    @Snippet(allowMissingProbabilities = true)
    public static int createIsolateSnippet(CEntryPointCreateIsolateParameters parameters) {
        writeCurrentVMThread(Word.nullPointer());

        int result = runtimeCall(CREATE_ISOLATE, parameters);
        if (result != CEntryPointErrors.NO_ERROR) {
            return result;
        }

        ThreadStatusTransition.fromNativeToJava(false);
        return runtimeCallInitializeIsolate(INITIALIZE_ISOLATE, parameters);
    }

    /**
     * After parsing the isolate arguments in {@link IsolateArgumentParser#parse} the
     * {@code providedParameters} should no longer be used. Instead {@link IsolateArguments}
     * contains the correct values.
     * <p>
     * This method is called via the {@code runtimeCall} in {@link #createIsolateSnippet}.
     */
    @Uninterruptible(reason = "Thread state not yet set up.")
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    private static int createIsolate(CEntryPointCreateIsolateParameters providedParameters) {
        /*
         * Check if the CPU provides all features that were used during the image build. This must
         * be checked before any other code is executed.
         */
        if (CPUFeatureAccess.singleton().verifyHostSupportsArchitectureEarly() != 0) {
            return CEntryPointErrors.CPU_FEATURE_CHECK_FAILED;
        }

        /* Check if the run-time page size is compatible with the build-time page size. */
        UnsignedWord runtimePageSize = VirtualMemoryProvider.get().getGranularity();
        UnsignedWord imagePageSize = Word.unsigned(SubstrateOptions.getPageSize());
        UnsignedWord minimumPageSize = Word.unsigned(SubstrateOptions.MINIMUM_PAGE_SIZE);
        boolean validPageSize = UnsignedUtils.isAMultiple(imagePageSize, runtimePageSize) && UnsignedUtils.isAMultiple(runtimePageSize, minimumPageSize);
        if (!validPageSize) {
            return CEntryPointErrors.PAGE_SIZE_CHECK_FAILED;
        }

        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            /*
             * Prepare early runtime state needed by image layers. Layer-forward CGlobalData must
             * not be read before this point because the preparation may patch its symbol
             * references.
             */
            ImageLayerRuntimeSupport.singleton().patchForwardSymbolReferences();
        }

        /* Initialize process-wide state such as the locale support. */
        EarlyProcessWideState.initialize();

        /* Parse isolate arguments. */
        CEntryPointCreateIsolateParameters parameters = providedParameters;
        if (parameters.isNull() || parameters.version() < 1) {
            parameters = StackValue.get(CEntryPointCreateIsolateParameters.class);
            parameters.setReservedSpaceSize(Word.zero());
            parameters.setVersion(1);
        }

        IsolateArguments arguments = StackValue.get(IsolateArguments.class);
        UnmanagedMemoryUtil.fill((Pointer) arguments, SizeOf.unsigned(IsolateArguments.class), (byte) 0);
        CLongPointer parsedArgs = StackValue.get(IsolateArgumentParser.getParsedArgsSize());
        arguments.setParsedArgs(parsedArgs);

        IsolateArgumentParser.parse(parameters, arguments);

        /* Create the isolate and map the image heap. */
        WordPointer isolatePtr = StackValue.get(WordPointer.class);
        int error = Isolates.create(isolatePtr, arguments);
        if (error != CEntryPointErrors.NO_ERROR) {
            IsolateArgumentParser.tearDown(arguments);
            return error;
        }

        /* Initialize all base registers. */
        Isolate isolate = isolatePtr.read();
        initBaseRegisters(Isolates.getHeapBase(isolate));

        /* Finish isolate creation and attach the current thread. */
        error = createIsolate0(isolate, arguments);
        if (error != CEntryPointErrors.NO_ERROR) {
            IsolateArgumentParser.tearDown(arguments);
        }
        return error;
    }

    @Uninterruptible(reason = "Thread state not yet set up.")
    @NeverInline("Base registers are set in caller, prevent reads from floating before that.")
    private static int createIsolate0(Isolate isolate, IsolateArguments arguments) {
        assert Heap.getHeap().verifyImageHeapMapping();
        IsolateArgumentParser.singleton().persistOptions(arguments);
        IsolateListenerSupport.singleton().afterCreateIsolate(isolate);

        /* Try to install important signal handlers as early as possible. */
        if (SubstrateGuestOptions.installSignalHandlersEarly()) {
            SubstrateSegfaultHandler.singleton().tryInstall();
            SignalHandlerSupport.singleton().tryInstallHandlersForIgnoredSignals();
        }

        CodeInfoTable.prepareImageCodeInfo();
        if (PLTGOTConfiguration.isEnabled()) {
            int error = PLTGOTConfiguration.singleton().getMethodAddressResolver().initialize();
            if (error != CEntryPointErrors.NO_ERROR) {
                return error;
            }
        }
        if (!VMThreads.initialize()) {
            return CEntryPointErrors.THREADING_INITIALIZATION_FAILED;
        }

        int error = enterAttachThread0(isolate, true, false, Word.nullPointer());
        if (error != CEntryPointErrors.NO_ERROR) {
            return error;
        }

        PlatformThreads.singleton().assignMainThreadObject();
        StackOverflowCheck.singleton().protectYellowZone();
        return CEntryPointErrors.NO_ERROR;
    }

    /** States for {@link #FIRST_ISOLATE_INIT_STATE}. */
    private static final class FirstIsolateInitStates {
        static final int UNINITIALIZED = 0;
        static final int IN_PROGRESS = 1;
        static final int SUCCESSFUL = 2;

        static final int FAILED = -1;
    }

    /// Certain initialization tasks must be done exactly once per process, by the isolate that
    /// claims process initialization. This variable coordinates that claim and its completion.
    private static final CGlobalData<PointerBase> FIRST_ISOLATE_INIT_STATE = CGlobalDataFactory.createWord();

    private static boolean isolateInitialized;

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean isIsolateInitialized() {
        return isolateInitialized;
    }

    /// Initializes the isolate and tears it down on failure.
    @Uninterruptible(reason = "Thread state is not set up after leaveTearDownIsolate().")
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    private static int initializeIsolate(CEntryPointCreateIsolateParameters parameters) {
        int result = initializeIsolateInterruptibly(parameters);
        if (result != CEntryPointErrors.NO_ERROR) {
            if (Isolates.isCurrentFirst()) {
                /*
                 * Publish an unfinished initialization's failure before teardown discards the image
                 * heap. Failures after successful process initialization must preserve SUCCESSFUL.
                 */
                UNSAFE.compareAndSetInt(null, FIRST_ISOLATE_INIT_STATE.get().rawValue(), FirstIsolateInitStates.IN_PROGRESS, FirstIsolateInitStates.FAILED);
            }
            CEntryPointActions.leaveTearDownIsolate();
            /* Keep the return directly after teardown for CEntryPointLeaveNode validation. */
            return result;
        }
        return result;
    }

    @Uninterruptible(reason = "Used as a transition between uninterruptible and interruptible code", calleeMustBe = false)
    private static int initializeIsolateInterruptibly(CEntryPointCreateIsolateParameters parameters) {
        return initializeIsolateInterruptibly0(parameters);
    }

    private static int initializeIsolateInterruptibly0(CEntryPointCreateIsolateParameters parameters) {
        try {
            return initializeIsolateInterruptibly1(parameters);
        } catch (Throwable t) {
            Log.log().string("Uncaught exception while initializing isolate: ").exception(t).newline();
            return CEntryPointErrors.ISOLATE_INITIALIZATION_FAILED;
        }
    }

    @NeverInline(CALLER_CATCHES_IMPLICIT_EXCEPTIONS)
    private static int initializeIsolateInterruptibly1(CEntryPointCreateIsolateParameters parameters) {
        /* Initialize the isolate id (the id is needed for isolate teardown). */
        long initStateAddr = FIRST_ISOLATE_INIT_STATE.get().rawValue();
        boolean firstIsolate = UNSAFE.compareAndSetInt(null, initStateAddr, FirstIsolateInitStates.UNINITIALIZED, FirstIsolateInitStates.IN_PROGRESS);
        Isolates.assignIsolateId(firstIsolate);

        /*
         * Initialize the physical memory size. This must be done as early as possible because we
         * must not trigger a GC before PhysicalMemory is initialized.
         */
        PhysicalMemory.initialize();

        /*
         * The VM operation thread must be started early as no VM operations can be scheduled before
         * this thread is fully started. The isolate teardown may also use VM operations.
         */
        if (VMOperationControl.useDedicatedVMOperationThread()) {
            VMOperationControl.startVMOperationThread();
        }

        /*
         * Before this point, only limited error handling is possible because the isolate is not
         * sufficiently initialized (i.e., we can't tear it down properly).
         */
        Isolates.assignStartTime();
        LocaleSupport.checkForError();

        if (!firstIsolate) {
            /*
             * Always do a volatile read so that memory barriers are emitted. Together with volatile
             * publication by the owner, this guarantees that subsequently created isolates see
             * consistent values for the process-global state initialized by the first isolate.
             */
            int state;
            while (true) {
                state = UNSAFE.getIntVolatile(null, initStateAddr);
                if (state == FirstIsolateInitStates.SUCCESSFUL || state == FirstIsolateInitStates.FAILED) {
                    break;
                }
                PauseNode.pause();
            }
            if (state == FirstIsolateInitStates.FAILED) {
                return CEntryPointErrors.ISOLATE_INITIALIZATION_FAILED;
            }
        }

        /*
         * The reference handler thread must also be started early. Otherwise, it could happen that
         * the GC publishes pending references but there is no thread to process them. This could
         * result in deadlocks if ReferenceInternals.waitForReferenceProcessing() is called.
         */
        if (ReferenceHandler.useDedicatedThread()) {
            ReferenceInternals.initializeLocking();
            ReferenceHandlerThread.start();
        }

        /*
         * After starting all the necessary threads, we can finally execute complex JDK code or code
         * that allocates a significant amount of memory.
         */
        RuntimeOptionValues.singleton().copyBuildTimeValuesToCache();
        IsolateArgumentParser.singleton().copyToRuntimeOptions();

        if (parameters.isNonNull() && parameters.version() >= 3 && parameters.getArgv().isNonNull()) {
            boolean forJavaMainCall = false;
            boolean ignoreUnrecognized = false;
            if (parameters.version() >= 4) {
                ignoreUnrecognized = parameters.getIgnoreUnrecognizedArgs();
                forJavaMainCall = parameters.getForJavaMainCall();
            }

            String[] initialArgs = ArgsSupport.convertCToJavaArgs(parameters.getArgc(), parameters.getArgv());
            ArgsSupport.singleton().setInitialArgs(initialArgs);
            try {
                if (forJavaMainCall) {
                    if (ImageSingletons.contains(JavaMainSupport.class)) {
                        JavaMainSupport javaMainSupport = ImageSingletons.lookup(JavaMainSupport.class);
                        javaMainSupport.mainArgs = RuntimeOptionParser.parseAndConsumeJavaMainOptions(initialArgs, ignoreUnrecognized);
                    } else {
                        throw VMError.shouldNotReachHereAtRuntime();
                    }
                } else {
                    String[] remainingArgs = RuntimeOptionParser.parseAndConsumeAllOptions(initialArgs, ignoreUnrecognized);
                    if (!ignoreUnrecognized && remainingArgs.length != 0) {
                        if (SubstrateOptions.StrictRuntimeJavaOptions.getValue()) {
                            Log.logStream().println("Error: Unrecognized option: " + remainingArgs[0]);
                            return CEntryPointErrors.ARGUMENT_PARSING_FAILED;
                        } else {
                            /*
                             * GR-73367: Failing here would be disruptive to existing/legacy code.
                             *
                             * (Note: such options are passed as args to a Java main method above)
                             */
                        }
                    }
                }
            } catch (IllegalArgumentException e) {
                Log.logStream().println("Error: " + e.getMessage());
                if (forJavaMainCall) {
                    System.exit(1);
                } else {
                    return CEntryPointErrors.ARGUMENT_PARSING_FAILED;
                }
            }
        }

        if (!PlatformNativeLibrarySupport.singleton().initializeLibrariesDuringIsolateInit()) {
            return CEntryPointErrors.ISOLATE_INITIALIZATION_FAILED;
        }

        if (firstIsolate) { // let other isolates (if any) initialize now
            /* Do a volatile write to ensure that other threads see a consistent state. */
            UNSAFE.putIntVolatile(null, initStateAddr, FirstIsolateInitStates.SUCCESSFUL);
        }

        /* Adjust stack overflow boundary of main thread. */
        StackOverflowCheck.singleton().updateMainThreadStackOverflowBoundary();

        assert !isolateInitialized;
        isolateInitialized = true;

        /* Run isolate initialization hooks. */
        try {
            RuntimeSupport.executeInitializationHooks();
        } catch (Throwable t) {
            // Checkstyle: allow System.err (run time code expected to print to stderr)
            System.err.println("Uncaught exception while running isolate initialization hooks:");
            t.printStackTrace(System.err);
            // Checkstyle: disallow System.err
            return CEntryPointErrors.ISOLATE_INITIALIZATION_FAILED;
        }

        /* The isolate is now initialized, so we can finally finish initializing the main thread. */
        try {
            ThreadListenerSupport.get().beforeThreadRun();
        } catch (Throwable t) {
            // Checkstyle: allow System.err (run time code expected to print to stderr)
            System.err.println("Uncaught exception in beforeThreadRun():");
            t.printStackTrace(System.err);
            // Checkstyle: disallow System.err
            return CEntryPointErrors.ISOLATE_INITIALIZATION_FAILED;
        }

        return CEntryPointErrors.NO_ERROR;
    }

    @Snippet(allowMissingProbabilities = true)
    public static int attachThreadSnippet(Isolate isolate, boolean ensureJavaThread) {
        writeCurrentVMThread(Word.nullPointer());

        BooleanPointer wasAlreadyAttachedPtr = UnsafeStackValue.getShared(SizeOf.get(BooleanPointer.class));
        int error = runtimeCall(ATTACH_THREAD, isolate, wasAlreadyAttachedPtr);
        if (error != CEntryPointErrors.NO_ERROR) {
            return error;
        }

        ThreadStatusTransition.fromNativeToJava(false);

        boolean wasAlreadyAttached = wasAlreadyAttachedPtr.read();
        if (ensureJavaThread) {
            error = runtimeCall(ENSURE_JAVA_THREAD, wasAlreadyAttached);
            if (error != CEntryPointErrors.NO_ERROR) {
                /* Error handling already detached and freed the IsolateThread. */
                return error;
            }
        }

        if (!wasAlreadyAttached) {
            /*
             * When the thread got attached, its yellow zone was made available to prevent stack
             * overflow checks and recurring callback execution. Now that the thread is fully set up,
             * protect the yellow zone again.
             */
            runtimeCall(PROTECT_YELLOW_ZONE);
        }
        return CEntryPointErrors.NO_ERROR;
    }

    @Snippet(allowMissingProbabilities = true)
    public static int attachNewlyStartedThreadSnippet(IsolateThread thread) {
        writeCurrentVMThread(Word.nullPointer());

        int error = runtimeCall(ATTACH_NEWLY_STARTED_THREAD, thread);
        if (error != CEntryPointErrors.NO_ERROR) {
            return error;
        }

        ThreadStatusTransition.fromNativeToJava(false);
        return CEntryPointErrors.NO_ERROR;
    }

    @Uninterruptible(reason = "Thread state not yet set up.")
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    private static int attachThread(Isolate isolate, BooleanPointer wasAlreadyAttachedPtr) {
        return enterAttachThread0(isolate, true, false, wasAlreadyAttachedPtr);
    }

    @Uninterruptible(reason = "Thread state not yet set up.")
    private static int enterAttachThread0(Isolate isolate, boolean allowAttach, boolean inCrashHandler, BooleanPointer wasAlreadyAttachedPtr) {
        int error = Isolates.checkIsolate(isolate);
        if (error != CEntryPointErrors.NO_ERROR) {
            return error;
        }

        initBaseRegisters(Isolates.getHeapBase(isolate));
        return enterAttachThread1(isolate, allowAttach, inCrashHandler, wasAlreadyAttachedPtr);
    }

    @Uninterruptible(reason = "Thread state not set up yet.")
    @NeverInline("Base registers are set in caller, prevent reads from floating before that.")
    private static int enterAttachThread1(Isolate isolate, boolean allowAttach, boolean inCrashHandler, BooleanPointer wasAlreadyAttachedPtr) {
        if (!VMThreads.isInitialized()) {
            return CEntryPointErrors.UNINITIALIZED_ISOLATE;
        }

        IsolateThread thread = VMThreads.singleton().findIsolateThreadToEnterCurrentOSThread(inCrashHandler);
        if (wasAlreadyAttachedPtr.isNonNull()) {
            wasAlreadyAttachedPtr.write(thread.isNonNull());
        }

        if (thread.isNull()) { // not attached
            if (!allowAttach) {
                return CEntryPointErrors.UNATTACHED_THREAD;
            }
            assert !inCrashHandler;
            return attachUnattachedThread(isolate);
        } else {
            writeCurrentVMThread(thread);
            if (runtimeAssertionsEnabled() || SubstrateOptions.CheckIsolateThreadAtEntry.getValue()) {
                verifyIsolateThread(thread, true);
            }
        }
        return CEntryPointErrors.NO_ERROR;
    }

    @Uninterruptible(reason = "Thread state not yet set up.")
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    private static int attachNewlyStartedThread(IsolateThread thread) {
        if (thread.isNull()) {
            return CEntryPointErrors.NULL_ARGUMENT;
        }

        Isolate isolate = VMThreads.IsolateTL.get(thread);
        int error = Isolates.checkIsolate(isolate);
        if (error != CEntryPointErrors.NO_ERROR) {
            return error;
        }

        initReservedRegisters(thread);
        return enterAttachNewlyStartedThread1();
    }

    @Uninterruptible(reason = "Thread state not set up yet.")
    @NeverInline("Base registers are set in caller, prevent reads from floating before that.")
    private static int enterAttachNewlyStartedThread1() {
        if (!VMThreads.isInitialized()) {
            return CEntryPointErrors.UNINITIALIZED_ISOLATE;
        }
        assert VMThreads.singleton().findIsolateThreadToEnterCurrentOSThread(false).isNull();
        return VMThreads.singleton().attachCurrentThread(true);
    }

    @Uninterruptible(reason = "Thread state not yet set up.")
    private static int attachUnattachedThread(Isolate isolate) {
        IsolateThread thread = VMThreads.singleton().allocateIsolateThread();
        if (thread.isNull()) {
            return CEntryPointErrors.ALLOCATION_FAILED;
        }

        writeCurrentVMThread(thread);

        int error = VMThreads.singleton().attachCurrentThread(false);
        if (error != CEntryPointErrors.NO_ERROR) {
            VMThreads.singleton().freeCurrentIsolateThread();
            return error;
        }

        VMThreads.IsolateTL.set(thread, isolate);
        return CEntryPointErrors.NO_ERROR;
    }

    @Uninterruptible(reason = "Thread state not yet set up.")
    public static int enterFromCrashHandler(Isolate isolate) {
        return enterAttachThread0(isolate, false, true, Word.nullPointer());
    }

    @Uninterruptible(reason = "Thread state not yet set up.")
    public static void initializeIsolateThreadForCrashHandler(Isolate isolate, IsolateThread thread) {
        initBaseRegisters(Isolates.getHeapBase(isolate));
        writeCurrentVMThread(thread);
        initializeIsolateThreadForCrashHandler0(isolate, thread);
    }

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE)
    @NeverInline("Base registers are set in caller, prevent reads from floating before that.")
    private static void initializeIsolateThreadForCrashHandler0(Isolate isolate, IsolateThread thread) {
        VMThreads.StatusSupport.setStatusNative();
        VMThreads.IsolateTL.set(thread, isolate);
        if (SubstrateOptions.useRelativeCodePointers()) {
            VMThreads.CodeBaseTL.set(thread, KnownIntrinsics.codeBase());
        }
        SubstrateDiagnostics.setOnlyAttachedForCrashHandler(thread);
        StackOverflowCheck.singleton().disableStackOverflowChecksForFatalError();
    }

    @Uninterruptible(reason = "Thread is no longer attached in error case.", calleeMustBe = false)
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    private static int ensureJavaThread(boolean wasAlreadyAttached) {
        if (PlatformThreads.isCurrentAssigned()) {
            /*
             * A nested native callback may enter with an almost exhausted stack. Avoid calling
             * interruptible thread initialization code when the Thread object already exists:
             * even a no-op call could fail its stack overflow check and detach this thread.
             */
            return CEntryPointErrors.NO_ERROR;
        }
        VMError.guarantee(!wasAlreadyAttached, "thread was already attached but does not have a Thread object and we would assign one");

        try {
            PlatformThreads.ensureCurrentThreadHasThreadObject(null, null, true);
            return CEntryPointErrors.NO_ERROR;
        } catch (Throwable e) {
            int result = CEntryPointErrors.UNCAUGHT_EXCEPTION;
            if (e instanceof OutOfMemoryError) {
                result = CEntryPointErrors.ALLOCATION_FAILED;
            }
            CEntryPointActions.leaveDetachThread();
            return result;
        }
    }

    @Uninterruptible(reason = "Thread is not fully set up yet.")
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    private static int protectYellowZone() {
        StackOverflowCheck.singleton().protectYellowZone();
        return CEntryPointErrors.NO_ERROR;
    }

    @Snippet(allowMissingProbabilities = true)
    public static int detachCurrentThreadSnippet() {
        return runtimeCall(DETACH_CURRENT_THREAD);
    }

    @SubstrateForeignCallTarget(stubCallingConvention = false)
    @Uninterruptible(reason = "Thread state going away.")
    private static int detachCurrentThread() {
        try {
            VMThreads.singleton().detachCurrentThread();
        } catch (Throwable t) {
            return CEntryPointErrors.UNCAUGHT_EXCEPTION;
        }
        return CEntryPointErrors.NO_ERROR;
    }

    @Snippet(allowMissingProbabilities = true)
    public static int tearDownIsolateSnippet() {
        return runtimeCall(TEAR_DOWN_ISOLATE);
    }

    @SubstrateForeignCallTarget(stubCallingConvention = false)
    @Uninterruptible(reason = "Tear-down in progress - may still execute interruptible Java code in the beginning.")
    private static int tearDownIsolate() {
        try {
            /* Execute interruptible code. */
            initiateTearDownIsolateInterruptibly();

            /* After threadExit(), only uninterruptible code may be executed. */
            RecurringCallbackSupport.suspendCallbackTimer("Execution of arbitrary code is prohibited during the last teardown steps.");

            /* Wait until the reference handler thread detaches (it was already stopped earlier). */
            if (ReferenceHandler.useDedicatedThread()) {
                ReferenceHandlerThread.waitInNativeUntilDetached();
            }

            /* Shut down VM operation thread last. */
            if (VMOperationControl.useDedicatedVMOperationThread()) {
                VMOperationControl.shutdownAndDetachVMOperationThread();
            }

            /* Wait until all other threads exited on the OS-level. */
            VMThreads.singleton().waitUntilDetachedThreadsExitedOnOSLevel();

            IsolateThread currentThread = CurrentIsolate.getCurrentThread();
            VMError.guarantee(VMThreads.firstThreadUnsafe().equal(currentThread));
            VMError.guarantee(VMThreads.nextThread(VMThreads.firstThreadUnsafe()).isNull());

            /* Now that we are truly single-threaded, notify listeners about isolate teardown. */
            IsolateListenerSupport.singleton().onIsolateTeardown();

            /* Free the native resources of the last thread. */
            IsolateThreadCache.clear();
            PlatformThreads.detach(currentThread);
            PlatformThreads.singleton().closeOSThreadHandle(OSThreadLocals.getOSThreadHandle(currentThread));

            /* Free VM-internal native memory and tear down the Java heap. */
            CodeInfoTable.tearDown();
            NonmovableArrays.tearDown();
            Heap.getHeap().tearDown();
            VMThreads.singleton().destroy();
            IsolateArgumentParser.singleton().tearDown();

            /* Tear down the heap address space, including the image heap. */
            int code = CommittedMemoryProvider.get().tearDown();
            if (code != CEntryPointErrors.NO_ERROR) {
                return code;
            }

            /* Free the last thread. */
            VMThreads.singleton().freeCurrentIsolateThread();
            return CEntryPointErrors.NO_ERROR;
        } catch (Throwable t) {
            return CEntryPointErrors.UNCAUGHT_EXCEPTION;
        }
    }

    @Uninterruptible(reason = "Tear-down in progress - still safe to execute interruptible Java code.", callerMustBe = true, calleeMustBe = false)
    private static void initiateTearDownIsolateInterruptibly() {
        RuntimeSupport.executeTearDownHooks();
        PlatformThreads.tearDownOtherThreads();
        /*
         * At this point, only the current thread, the VM operation thread, and the reference
         * handler thread are still running.
         */
        if (ReferenceHandler.useDedicatedThread()) {
            ReferenceHandlerThread.initiateStop();
        }

        VMThreads.singleton().threadExit();
        /* After threadExit(), only uninterruptible code may be executed. */
    }

    @Snippet(allowMissingProbabilities = true)
    public static int enterByIsolateSnippet(Isolate isolate) {
        writeCurrentVMThread(Word.nullPointer());

        int result = runtimeCall(ENTER_BY_ISOLATE, isolate);
        if (result == CEntryPointErrors.NO_ERROR && VMThreads.StatusSupport.isStatusNativeOrSafepoint()) {
            ThreadStatusTransition.fromNativeToJava(false);
        }
        return result;
    }

    @Uninterruptible(reason = "Thread state not set up yet")
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    private static int enterByIsolate(Isolate isolate) {
        int error = Isolates.checkIsolate(isolate);
        if (error != CEntryPointErrors.NO_ERROR) {
            return error;
        }

        initBaseRegisters(Isolates.getHeapBase(isolate));
        return enterByIsolate0();
    }

    @Uninterruptible(reason = "Thread state not set up yet.")
    @NeverInline("Base registers are set in caller, prevent reads from floating before that.")
    private static int enterByIsolate0() {
        if (!VMThreads.isInitialized()) {
            return CEntryPointErrors.UNINITIALIZED_ISOLATE;
        }

        IsolateThread thread = VMThreads.singleton().findIsolateThreadToEnterCurrentOSThread(false);
        if (thread.isNull()) {
            return CEntryPointErrors.UNATTACHED_THREAD;
        }

        writeCurrentVMThread(thread);
        if (runtimeAssertionsEnabled() || SubstrateOptions.CheckIsolateThreadAtEntry.getValue()) {
            verifyIsolateThread(thread, true);
        }
        return CEntryPointErrors.NO_ERROR;
    }

    @Snippet(allowMissingProbabilities = true)
    public static int enterSnippet(IsolateThread thread) {
        if (thread.isNull()) {
            return CEntryPointErrors.NULL_ARGUMENT;
        }

        initReservedRegisters(thread);

        if (runtimeAssertionsEnabled() || SubstrateOptions.CheckIsolateThreadAtEntry.getValue()) {
            /*
             * Verification must happen before the thread state transition. It acquires the
             * ThreadsLock, so the thread must still be invisible to the safepoint master.
             */
            runtimeCallVerifyThread(VERIFY_ISOLATE_THREAD, thread, false);
        }
        ThreadStatusTransition.fromNativeToJava(false);
        return CEntryPointErrors.NO_ERROR;
    }

    @Fold
    static boolean runtimeAssertionsEnabled() {
        return AssertionsSupport.singleton().desiredAssertionStatus(CEntryPointSnippets.class);
    }

    /**
     * Verify that the {@link IsolateThread} provided by the user is correct, i.e., the same
     * {@link IsolateThread} that would be used by a C entry point providing only the
     * {@link Isolate}. This is a slow check and therefore only done when assertions are enabled.
     */
    @Uninterruptible(reason = "Thread state not set up yet")
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    private static void verifyIsolateThread(IsolateThread thread, boolean foundInThreadList) {
        VMError.guarantee(CurrentIsolate.getCurrentThread() == thread, "Threads must match for the call below");
        if (!VMThreads.singleton().verifyIsCurrentThread(thread)) {
            if (foundInThreadList) {
                /*-
                 * The IsolateThread that we found in the thread list doesn't belong to the current
                 * thread. This can for example happen in the following scenario:
                 * - thread A exits while it is still attached to isolate X
                 * - thread B starts after thread A already exited
                 * - thread B reuses the OS thread identifier of thread A
                 * - thread B attaches to isolate X
                 * - thread B finds the IsolateThread of thread A (matching OS thread identifier)
                 */
                throw VMError.shouldNotReachHere("Mismatch between the current OS thread and its cached IsolateThread. " +
                                "This error can occur if a thread terminated while it was still attached to an isolate. " +
                                "Please ensure that threads detach from all isolates before they terminate.");
            } else {
                throw VMError.shouldNotReachHere("A call from native code to Java code provided a JNI environment or IsolateThread that is either corrupt or belongs to a different OS thread. " +
                                "The JNI environment / IsolateThread is a thread-local data structure and must not be shared between threads.");
            }
        } else if (!VMThreads.isAttached(thread)) {
            if (foundInThreadList) {
                throw VMError.shouldNotReachHere("Found a detached thread in the thread list.");
            } else {
                throw VMError.shouldNotReachHere("A call from native code to Java code provided a JNI environment or IsolateThread that is either corrupt or belongs to a detached thread. " +
                                "The JNI environment / IsolateThread is a thread-local data structure and must not be shared between threads.");
            }
        }
    }

    @Snippet(allowMissingProbabilities = true)
    public static int reportExceptionSnippet(Throwable exception) {
        return runtimeCall(REPORT_EXCEPTION, exception);
    }

    @Uninterruptible(reason = "Avoid StackOverflowError and safepoints until they are disabled permanently", calleeMustBe = false)
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    @RestrictHeapAccess(access = NO_ALLOCATION, reason = "Must not allocate in fatal error handling.")
    private static int reportException(Throwable exception) {
        SafepointBehavior.preventSafepoints();
        StackOverflowCheck.singleton().disableStackOverflowChecksForFatalError();

        reportExceptionInterruptibly(exception);
        return CEntryPointErrors.UNSPECIFIED; // unreachable
    }

    private static void reportExceptionInterruptibly(Throwable exception) {
        logException(exception);
        throw VMError.shouldNotReachHere("Unhandled exception");
    }

    @RestrictHeapAccess(access = NO_ALLOCATION, reason = "Must not allocate in fatal error handling.")
    private static void logException(Throwable exception) {
        try {
            Log.log().string("Unhandled exception: ");
            Log.log().exception(exception).newline().newline();
        } catch (Throwable ex) {
            /* Logging failed, so there is nothing we can do anymore to log. */
        }
    }

    @Snippet(allowMissingProbabilities = true)
    public static int returnFromJavaToCSnippet() {
        ThreadStatusTransition.fromJavaToNative();
        return CEntryPointErrors.NO_ERROR;
    }

    @Snippet(allowMissingProbabilities = true)
    public static boolean isAttachedSnippet(Isolate isolate) {
        return runtimeCallIsAttached(IS_ATTACHED, isolate);
    }

    @Uninterruptible(reason = "Thread state not yet set up.")
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    private static boolean isAttached(Isolate isolate) {
        if (Isolates.checkIsolate(isolate) != CEntryPointErrors.NO_ERROR) {
            return false;
        }

        initBaseRegisters(Isolates.getHeapBase(isolate));
        return isAttached0();
    }

    @Uninterruptible(reason = "Thread state not yet set up.")
    @NeverInline("Base registers are set in caller, prevent reads from floating before that.")
    private static boolean isAttached0() {
        return VMThreads.isInitialized() && VMThreads.singleton().findIsolateThreadToEnterCurrentOSThread(false).isNonNull();
    }

    @Snippet(allowMissingProbabilities = true)
    public static void failFatallySnippet(int code, CCharPointer message) {
        runtimeCallFailFatally(FAIL_FATALLY, code, message);
    }

    @Uninterruptible(reason = "Unknown thread state.")
    @SubstrateForeignCallTarget(stubCallingConvention = false)
    private static void failFatally(int code, CCharPointer message) {
        VMThreads.singleton().failFatally(code, message);
    }

    public static void registerForeignCalls(SubstrateForeignCallsProvider foreignCalls) {
        foreignCalls.register(FOREIGN_CALLS);
    }

    @SuppressWarnings("unused")
    public static void registerLowerings(OptionValues options, Providers providers, Map<Class<? extends Node>, NodeLoweringProvider<?>> lowerings) {
        new CEntryPointSnippets(options, providers, lowerings);
    }

    private final SnippetInfo createIsolate;
    private final SnippetInfo attachThread;
    private final SnippetInfo attachNewlyStartedThread;
    private final SnippetInfo enter;
    private final SnippetInfo enterByIsolate;

    private final SnippetInfo returnFromJavaToC;
    private final SnippetInfo detachCurrentThread;
    private final SnippetInfo reportException;
    private final SnippetInfo tearDownIsolate;

    private final SnippetInfo isAttached;
    private final SnippetInfo failFatally;

    private CEntryPointSnippets(OptionValues options, Providers providers, Map<Class<? extends Node>, NodeLoweringProvider<?>> lowerings) {
        super(options, providers);

        this.createIsolate = snippet(providers, CEntryPointSnippets.class, "createIsolateSnippet");
        this.attachThread = snippet(providers, CEntryPointSnippets.class, "attachThreadSnippet");
        this.attachNewlyStartedThread = snippet(providers, CEntryPointSnippets.class, "attachNewlyStartedThreadSnippet");
        this.enter = snippet(providers, CEntryPointSnippets.class, "enterSnippet");
        this.enterByIsolate = snippet(providers, CEntryPointSnippets.class, "enterByIsolateSnippet");

        this.returnFromJavaToC = snippet(providers, CEntryPointSnippets.class, "returnFromJavaToCSnippet");
        this.detachCurrentThread = snippet(providers, CEntryPointSnippets.class, "detachCurrentThreadSnippet");
        this.reportException = snippet(providers, CEntryPointSnippets.class, "reportExceptionSnippet");
        this.tearDownIsolate = snippet(providers, CEntryPointSnippets.class, "tearDownIsolateSnippet");

        this.isAttached = snippet(providers, CEntryPointSnippets.class, "isAttachedSnippet");
        this.failFatally = snippet(providers, CEntryPointSnippets.class, "failFatallySnippet");

        lowerings.put(CEntryPointEnterNode.class, new EnterLowering());
        lowerings.put(CEntryPointLeaveNode.class, new LeaveLowering());
        lowerings.put(CEntryPointUtilityNode.class, new UtilityLowering());
    }

    protected class EnterLowering implements NodeLoweringProvider<CEntryPointEnterNode> {
        @Override
        public void lower(CEntryPointEnterNode node, LoweringTool tool) {
            if (tool.getLoweringStage() != LoweringTool.StandardLoweringStage.LOW_TIER) {
                return;
            }
            Arguments args;
            switch (node.getEnterAction()) {
                case CreateIsolate:
                    args = new Arguments(createIsolate, node.graph(), tool.getLoweringStage());
                    args.add("parameters", node.getParameter());
                    break;
                case AttachThread:
                    args = new Arguments(attachThread, node.graph(), tool.getLoweringStage());
                    args.add("isolate", node.getParameter());
                    args.add("ensureJavaThread", node.getEnsureJavaThread());
                    break;
                case AttachNewlyStartedThread:
                    args = new Arguments(attachNewlyStartedThread, node.graph(), tool.getLoweringStage());
                    args.add("thread", node.getParameter());
                    break;
                case EnterByIsolate:
                    args = new Arguments(enterByIsolate, node.graph(), tool.getLoweringStage());
                    args.add("isolate", node.getParameter());
                    break;
                case Enter:
                    args = new Arguments(enter, node.graph(), tool.getLoweringStage());
                    assert node.getParameter() != null;
                    args.add("thread", node.getParameter());
                    break;
                default:
                    throw shouldNotReachHereUnexpectedInput(node.getEnterAction()); // ExcludeFromJacocoGeneratedReport
            }
            SnippetTemplate template = template(tool, node, args);
            template.setMayRemoveLocation(true);
            template.instantiate(tool.getMetaAccess(), node, SnippetTemplate.DEFAULT_REPLACER, args);
        }
    }

    protected class LeaveLowering implements NodeLoweringProvider<CEntryPointLeaveNode> {
        @Override
        public void lower(CEntryPointLeaveNode node, LoweringTool tool) {
            if (tool.getLoweringStage() != LoweringTool.StandardLoweringStage.LOW_TIER) {
                return;
            }
            Arguments args;
            switch (node.getLeaveAction()) {
                case Leave:
                    args = new Arguments(returnFromJavaToC, node.graph(), tool.getLoweringStage());
                    break;
                case DetachThread:
                    args = new Arguments(detachCurrentThread, node.graph(), tool.getLoweringStage());
                    break;
                case TearDownIsolate:
                    args = new Arguments(tearDownIsolate, node.graph(), tool.getLoweringStage());
                    break;
                case ExceptionAbort:
                    args = new Arguments(reportException, node.graph(), tool.getLoweringStage());
                    args.add("exception", node.getException());
                    break;
                default:
                    throw shouldNotReachHereUnexpectedInput(node.getLeaveAction()); // ExcludeFromJacocoGeneratedReport
            }
            SnippetTemplate template = template(tool, node, args);
            /*
             * Leaving Java changes the thread status, and assertions checking the transition's
             * precondition may first read the current status. Allow these reads even though the
             * replacee has no memory input for the status location.
             */
            template.setMayRemoveLocation(true);
            template.instantiate(tool.getMetaAccess(), node, SnippetTemplate.DEFAULT_REPLACER, args);
        }

    }

    protected class UtilityLowering implements NodeLoweringProvider<CEntryPointUtilityNode> {
        @Override
        public void lower(CEntryPointUtilityNode node, LoweringTool tool) {
            if (tool.getLoweringStage() != LoweringTool.StandardLoweringStage.LOW_TIER) {
                return;
            }
            Arguments args;
            switch (node.getUtilityAction()) {
                case IsAttached:
                    args = new Arguments(isAttached, node.graph(), tool.getLoweringStage());
                    args.add("isolate", node.getParameter0());
                    break;
                case FailFatally:
                    args = new Arguments(failFatally, node.graph(), tool.getLoweringStage());
                    args.add("code", node.getParameter0());
                    args.add("message", node.getParameter1());
                    break;
                default:
                    throw shouldNotReachHereUnexpectedInput(node.getUtilityAction()); // ExcludeFromJacocoGeneratedReport
            }
            template(tool, node, args).instantiate(tool.getMetaAccess(), node, SnippetTemplate.DEFAULT_REPLACER, args);
        }
    }
}
