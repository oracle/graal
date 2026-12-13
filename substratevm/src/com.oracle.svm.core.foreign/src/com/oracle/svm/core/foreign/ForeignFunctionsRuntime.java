/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.foreign;

import static jdk.graal.compiler.core.common.spi.ForeignCallDescriptor.CallSideEffect.HAS_SIDE_EFFECT;

import java.io.IOException;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DirectMethodHandleDesc.Kind;
import java.lang.constant.MethodHandleDesc;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.MemorySegment.Scope;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.BiConsumer;
import java.util.function.Function;

import org.graalvm.collections.EconomicMap;
import org.graalvm.collections.EconomicSet;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.MissingForeignRegistrationError;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.c.type.CIntPointer;
import org.graalvm.nativeimage.impl.InternalPlatform.NATIVE_ONLY;
import org.graalvm.nativeimage.impl.InternalPlatform.PLATFORM_JNI;
import org.graalvm.word.LocationIdentity;
import org.graalvm.word.Pointer;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.ForeignSupport;
import com.oracle.svm.core.GuestImageSingletonSupport;
import com.oracle.svm.core.GuestLibCSupport;
import com.oracle.svm.guest.staging.c.function.FunctionPointerHolder;
import com.oracle.svm.core.MissingRegistrationUtils;
import com.oracle.svm.core.OS;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.guest.staging.c.function.InvokeJavaFunctionPointer;
import com.oracle.svm.guest.staging.core.headers.LibC;
import com.oracle.svm.core.foreign.AbiUtils.TrampolineTemplate;
import com.oracle.svm.core.foreign.phases.SubstrateOptimizeSharedArenaAccessPhase.OptimizeSharedArenaConfig;
import com.oracle.svm.core.graal.code.PreparedSignature;
import com.oracle.svm.core.graal.code.PreparedSignature.ArgumentAdaptation;
import com.oracle.svm.core.graal.code.SubstrateBackendWithAssembler;
import com.oracle.svm.guest.staging.core.headers.WindowsAPIs;
import com.oracle.svm.guest.staging.core.headers.WindowsAPIsSupport;
import com.oracle.svm.core.image.DisallowedImageHeapObjects.DisallowedObjectReporter;
import com.oracle.svm.core.imagelayer.LayeredFoldResolver;
import com.oracle.svm.core.interpreter.InterpreterForeignFunctionsSupport;
import com.oracle.svm.core.interpreter.InterpreterForeignFunctionsSupport.ForeignDowncallPlan;
import com.oracle.svm.core.interpreter.InterpreterForeignFunctionsSupport.ForeignUpcallData;
import com.oracle.svm.core.interpreter.InterpreterForeignFunctionsSupport.ForeignUpcallPlan;
import com.oracle.svm.core.methodhandles.Target_java_lang_invoke_BoundMethodHandle;
import com.oracle.svm.core.snippets.SnippetRuntime;
import com.oracle.svm.guest.staging.snippets.SubstrateForeignCallTarget;
import com.oracle.svm.guest.staging.util.ImageHeapMap;
import com.oracle.svm.shared.AlwaysInline;
import com.oracle.svm.shared.BuildPhaseProvider;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.PartiallyLayerAware;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredInstallationKind.Duplicable;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.BasedOnJDKFile;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.graal.compiler.core.common.NumUtil;
import jdk.graal.compiler.util.json.JsonPrintable;
import jdk.graal.compiler.util.json.JsonWriter;
import jdk.internal.foreign.MemorySessionImpl;
import jdk.internal.foreign.abi.CapturableState;
import jdk.internal.foreign.abi.LinkerOptions;
import jdk.internal.foreign.abi.VMStorage;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

@SingletonTraits(access = AllAccess.class, layeredCallbacks = NoLayeredCallbacks.class, layeredInstallationKind = Duplicable.class, other = PartiallyLayerAware.class)
public class ForeignFunctionsRuntime implements ForeignSupport, OptimizeSharedArenaConfig {
    @Fold
    public static ForeignFunctionsRuntime singleton() {
        return ImageSingletons.lookup(ForeignFunctionsRuntime.class);
    }

    private final AbiUtils abiUtils;
    private final AbiUtils.TrampolineTemplate trampolineTemplate;

    private final EconomicMap<NativeEntryPointInfo, FunctionPointerHolder> downcallStubs = ImageHeapMap.create("downcallStubs");
    private final EconomicMap<MethodType, FunctionPointerHolder> downcallStubInvokers = ImageHeapMap.create("downcallStubInvokers");
    private final EconomicMap<DirectUpcallKey, FunctionPointerHolder> directUpcallStubs = ImageHeapMap.create("directUpcallStubs");
    private final EconomicMap<JavaEntryPointInfo, FunctionPointerHolder> upcallStubs = ImageHeapMap.create("upcallStubs");
    private final EconomicSet<ResolvedJavaType> neverAccessesSharedArenaTypes = EconomicSet.create();
    private final EconomicSet<ResolvedJavaMethod> neverAccessesSharedArenaMethods = EconomicSet.create();

    @Platforms(Platform.HOSTED_ONLY.class) //
    private final Function<NativeEntryPointInfo, CFunctionPointer> ensureDowncallStubCreated;

    @Platforms(Platform.HOSTED_ONLY.class) //
    private final Function<MethodType, CFunctionPointer> ensureDowncallStubInvokerCreated;

    /**
     * A thread-safe stack of currently performed link requests (i.e. creating a downcall handle or
     * an upcall stub). This stack is used to generate a helpful error message if the link request
     * fails because of a missing stub. Since link requests may be created concurrently, we need to
     * use a thread-safe collection.
     */
    private final Deque<LinkRequest> currentLinkRequests = new ConcurrentLinkedDeque<>();

    private final Map<Long, TrampolineSet> trampolines = new HashMap<>();
    private TrampolineSet currentTrampolineSet;

    // for testing: callback if direct upcall lookup succeeded
    private BiConsumer<Long, DirectMethodHandleDesc> usingSpecializedUpcallListener;

    @Platforms(Platform.HOSTED_ONLY.class)
    public ForeignFunctionsRuntime(AbiUtils abiUtils,
                    Function<NativeEntryPointInfo, CFunctionPointer> ensureDowncallStubCreated,
                    Function<MethodType, CFunctionPointer> ensureDowncallStubInvokerCreated) {
        this.abiUtils = abiUtils;
        this.trampolineTemplate = new TrampolineTemplate(new byte[abiUtils.trampolineSize()]);
        this.ensureDowncallStubCreated = ensureDowncallStubCreated;
        this.ensureDowncallStubInvokerCreated = ensureDowncallStubInvokerCreated;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void generateTrampolineTemplate(SubstrateBackendWithAssembler<?> backend) {
        abiUtils.generateTrampolineTemplate(backend, this.trampolineTemplate);
    }

    @Fold(resolver = LayeredFoldResolver.InitialLayer.class)
    public static boolean isLibcSupported() {
        VMError.guarantee(BuildPhaseProvider.isSetupFinished());
        return GuestLibCSupport.isSupported();
    }

    @Fold(resolver = LayeredFoldResolver.InitialLayer.class)
    public static boolean isWindowsApiSupported() {
        VMError.guarantee(BuildPhaseProvider.isSetupFinished());
        return GuestImageSingletonSupport.contains(WindowsAPIsSupport.class);
    }

    @Fold
    public static boolean areFunctionCallsSupported() {
        VMError.guarantee(BuildPhaseProvider.isFeatureRegistrationFinished());
        return Platform.includedIn(PLATFORM_JNI.class) && Platform.includedIn(NATIVE_ONLY.class);
    }

    public static RuntimeException functionCallsUnsupported() {
        assert SubstrateOptions.isForeignAPIEnabled();
        throw VMError.unsupportedFeature("Calling foreign functions is currently not supported on platform: " +
                        (OS.getCurrent().className + "-" + SubstrateUtil.getArchitectureName()).toLowerCase(Locale.ROOT));
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean downcallStubExists(NativeEntryPointInfo nep) {
        return downcallStubs.containsKey(nep);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean downcallStubInvokerExists(MethodType methodType) {
        return downcallStubInvokers.containsKey(methodType);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public int getDowncallStubsCount() {
        return downcallStubs.size();
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean upcallStubExists(JavaEntryPointInfo jep) {
        return upcallStubs.containsKey(jep);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean addDowncallStubInvokerPointer(MethodType methodType, CFunctionPointer ptr) {
        return downcallStubInvokers.putIfAbsent(methodType, new FunctionPointerHolder(ptr)) == null;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public int getUpcallStubsCount() {
        return upcallStubs.size();
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean directUpcallStubExists(DirectMethodHandleDesc desc, JavaEntryPointInfo jep, FunctionDescriptor functionDescriptor) {
        return directUpcallStubs.containsKey(new DirectUpcallKey(desc, jep, functionDescriptor));
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public int getDirectUpcallStubsCount() {
        return directUpcallStubs.size();
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean addDowncallStubPointer(NativeEntryPointInfo nep, CFunctionPointer ptr) {
        return downcallStubs.putIfAbsent(nep, new FunctionPointerHolder(ptr)) == null;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean addUpcallStubPointer(JavaEntryPointInfo jep, CFunctionPointer ptr) {
        return upcallStubs.putIfAbsent(jep, new FunctionPointerHolder(ptr)) == null;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public boolean addDirectUpcallStubPointer(DirectMethodHandleDesc desc, JavaEntryPointInfo jep, FunctionDescriptor functionDescriptor, CFunctionPointer ptr) {
        var key = new DirectUpcallKey(desc, jep, functionDescriptor);
        return directUpcallStubs.putIfAbsent(key, new FunctionPointerHolder(ptr)) == null;
    }

    /*
     * Direct stubs embed the argument bindings of their registered descriptor. The native calling
     * convention alone does not distinguish bindings such as pointers with different target layouts.
     * Function descriptors must have their layout names stripped, as in AbstractLinker.upcallStub.
     */
    private record DirectUpcallKey(DirectMethodHandleDesc target, JavaEntryPointInfo jep, FunctionDescriptor functionDescriptor) {
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void registerSafeArenaAccessorClass(ResolvedJavaType type) {
        neverAccessesSharedArenaTypes.add(type);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    public void registerSafeArenaAccessorMethod(ResolvedJavaMethod method) {
        neverAccessesSharedArenaMethods.add(method);
    }

    public CFunctionPointer getDowncallStubPointer(NativeEntryPointInfo nep) {
        return getDowncallStubPointer(nep, true);
    }

    public CFunctionPointer getDowncallStubPointer(NativeEntryPointInfo nep, boolean reportMissingDowncalls) {
        FunctionPointerHolder holder = downcallStubs.get(nep);
        if (holder != null) {
            return holder.functionPointer;
        }
        if (reportMissingDowncalls) {
            throw reportMissingDowncall(nep);
        }
        return Word.nullPointer();
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    CFunctionPointer ensureDowncallStubCreated(NativeEntryPointInfo nep) {
        return ensureDowncallStubCreated.apply(nep);
    }

    public CFunctionPointer getDowncallStubInvokerPointer(MethodType methodType) {
        FunctionPointerHolder holder = downcallStubInvokers.get(methodType);
        if (holder == null) {
            throw reportMissingDowncall(methodType);
        }
        return holder.functionPointer;
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    CFunctionPointer ensureDowncallStubInvokerCreated(MethodType methodType) {
        return ensureDowncallStubInvokerCreated.apply(methodType);
    }

    Pointer registerForUpcall(MethodHandle methodHandle, JavaEntryPointInfo jep) {
        if (!areFunctionCallsSupported()) {
            throw functionCallsUnsupported();
        }
        /*
         * Look up the upcall stub pointer first to avoid unnecessary allocation and synchronization
         * if it doesn't exist.
         */
        FunctionPointerHolder holder = upcallStubs.get(jep);
        CFunctionPointer upcallStubPointer;
        Object runtimeArgument;
        if (holder != null) {
            upcallStubPointer = holder.functionPointer;
            runtimeArgument = methodHandle;
        } else if (InterpreterForeignFunctionsSupport.isAvailable()) {
            upcallStubPointer = InterpreterForeignFunctionsSupport.singleton().getUpcallStubPointer();
            VMError.guarantee(upcallStubPointer.isNonNull(), "Crema FFM upcall stub was not initialized");
            runtimeArgument = new InterpreterUpcallData(methodHandle, createInterpreterUpcallPlan(abiUtils, jep));
        } else {
            throw reportMissingUpcall(jep);
        }
        synchronized (trampolines) {
            if (currentTrampolineSet == null || !currentTrampolineSet.hasFreeTrampolines()) {
                currentTrampolineSet = new TrampolineSet(trampolineTemplate);
                trampolines.put(currentTrampolineSet.base().rawValue(), currentTrampolineSet);
            }
            return currentTrampolineSet.assignTrampoline(runtimeArgument, upcallStubPointer);
        }
    }

    private record InterpreterUpcallData(MethodHandle target, ForeignUpcallPlan plan) implements ForeignUpcallData {
    }

    /**
     * Updates the stub address in the upcall trampoline with the address of a direct upcall stub.
     * The trampoline is identified by the given native address and the direct upcall stub is
     * identified by the method handle descriptor and the original native callback descriptor.
     * <p>
     * Further, if the method handle is a bound method handle that binds a direct method handle to
     * an object, it will also unwrap the direct method handle.
     */
    void patchForDirectUpcall(long trampolineAddress, MethodHandle target, FunctionDescriptor functionDescriptor, LinkerOptions options) {
        /*
         * Unwrap bound method handles with two fields where the first field is again a method
         * handle and the second field is some object. This is commonly the result when the receiver
         * argument of a direct method handle has been bound.
         */
        MethodHandle crackableCandidate = target;
        Object boundArgument = null;
        if (Target_java_lang_invoke_BoundMethodHandle.class.isInstance(target)) {
            Target_java_lang_invoke_BoundMethodHandle bmh = SubstrateUtil.cast(target, Target_java_lang_invoke_BoundMethodHandle.class);
            if (bmh.fieldCount() == 2 && bmh.arg(0) instanceof MethodHandle dmh) {
                crackableCandidate = dmh;
                boundArgument = bmh.arg(1);
            }
        }

        /*
         * If the method handle is crackable, we can likely use a direct upcall stub. In case of a
         * bound method handle, this is only possible for instance methods because only then the
         * direct upcall stub knows that it needs to inject the receiver (i.e. the bound argument).
         */
        DirectMethodHandleDesc desc;
        Optional<MethodHandleDesc> methodHandleDesc = crackableCandidate.describeConstable();
        if (methodHandleDesc.isPresent() && methodHandleDesc.get() instanceof DirectMethodHandleDesc dmhd && isSupportedInvocationForDirectUpcall(dmhd.kind(), boundArgument)) {
            desc = dmhd;
        } else {
            return;
        }

        JavaEntryPointInfo jep = AbiUtils.singleton().makeJavaEntryPoint(functionDescriptor, options);
        FunctionPointerHolder functionPointerHolder = directUpcallStubs.get(new DirectUpcallKey(desc, jep, functionDescriptor));
        if (functionPointerHolder == null) {
            return;
        }

        Pointer trampolinePointer = Word.pointer(trampolineAddress);
        Pointer trampolineSetBase = TrampolineSet.getAllocationBase(trampolinePointer);
        TrampolineSet trampolineSet = trampolines.get(trampolineSetBase.rawValue());
        if (trampolineSet == null) {
            return;
        }
        /*
         * Synchronizing on 'trampolineSet' is not necessary at this point since we are still in the
         * call context of 'Linker.upcallStub' and the allocated trampoline is owned by the
         * allocating thread until it returns from the call. Also, the trampoline cannot be free'd
         * between allocation and patching because the associated arena is still on the stack.
         */
        trampolineSet.prepareTrampolineForDirectUpcall(trampolinePointer, functionPointerHolder.functionPointer, boundArgument);
        /*
         * If we reach this point, everything went fine and the trampoline was patched with the
         * specialized upcall stub's address. For testing, now report that the lookup and patching
         * succeeded.
         */
        if (usingSpecializedUpcallListener != null) {
            usingSpecializedUpcallListener.accept(trampolineAddress, desc);
        }
    }

    private static boolean isSupportedInvocationForDirectUpcall(Kind kind, Object boundArgument) {
        return switch (kind) {
            /*
             * Only stubs for non-static direct upcalls are able to pass a bound argument. The stub
             * does not know that it would need to pass the argument.
             */
            case STATIC -> boundArgument == null;
            case VIRTUAL, SPECIAL -> boundArgument != null;
            default -> false;
        };
    }

    public void setUsingSpecializedUpcallListener(BiConsumer<Long, DirectMethodHandleDesc> listener) {
        usingSpecializedUpcallListener = listener;
    }

    void freeTrampoline(long addr) {
        synchronized (trampolines) {
            long base = TrampolineSet.getAllocationBase(Word.pointer(addr)).rawValue();
            TrampolineSet trampolineSet = trampolines.get(base);
            if (trampolineSet.freeTrampoline(Word.pointer(addr))) {
                trampolines.remove(base);
            }
        }
    }

    /**
     * Looks for the corresponding {@link #currentLinkRequests link request} by creating a
     * {@link NativeEntryPointInfo} for each currently existing link request and comparing to the
     * given one. The matching link request then contains the {@link FunctionDescriptor} and
     * {@link LinkerOptions} that are required to produce a helpful error message for the user.
     */
    private MissingForeignRegistrationError reportMissingDowncall(NativeEntryPointInfo nep) {
        LinkRequest currentLinkRequest = null;
        for (LinkRequest linkRequest : currentLinkRequests) {
            if (!Thread.currentThread().equals(linkRequest.requester)) {
                continue;
            }
            NativeEntryPointInfo nativeEntryPointInfo = abiUtils.makeNativeEntrypoint(linkRequest.functionDescriptor, linkRequest.linkerOptions);
            if (nep.equals(nativeEntryPointInfo)) {
                currentLinkRequest = linkRequest;
                break;
            }
        }
        throw MissingForeignRegistrationUtils.report(false, currentLinkRequest, nep.methodType());
    }

    /**
     * Similar to {@link #reportMissingDowncall(NativeEntryPointInfo)} but only matches the
     * requested {@link MethodType}.
     */
    private MissingForeignRegistrationError reportMissingDowncall(MethodType methodType) {
        LinkRequest currentLinkRequest = null;
        for (LinkRequest linkRequest : currentLinkRequests) {
            if (methodType.equals(linkRequest.functionDescriptor.toMethodType())) {
                currentLinkRequest = linkRequest;
                break;
            }
        }
        throw MissingForeignRegistrationUtils.report(false, currentLinkRequest, methodType);
    }

    /**
     * Similar to {@link #reportMissingDowncall} but for upcalls.
     */
    private MissingForeignRegistrationError reportMissingUpcall(JavaEntryPointInfo jep) {
        LinkRequest currentLinkRequest = null;
        for (LinkRequest linkRequest : currentLinkRequests) {
            JavaEntryPointInfo javaEntryPointInfo = abiUtils.makeJavaEntryPoint(linkRequest.functionDescriptor, linkRequest.linkerOptions);
            if (jep.equals(javaEntryPointInfo)) {
                currentLinkRequest = linkRequest;
                break;
            }
        }
        throw MissingForeignRegistrationUtils.report(true, currentLinkRequest, jep.handleType());
    }

    public static class MissingForeignRegistrationUtils extends MissingRegistrationUtils {
        private static void report(MissingForeignRegistrationError exception) {
            StackTraceElement responsibleClass = getResponsibleClass(exception, foreignEntryPoints);
            MissingRegistrationUtils.report(exception, responsibleClass);
        }

        private static MissingForeignRegistrationError report(boolean upcall, LinkRequest linkRequest, MethodType methodType) {
            String json = linkRequest != null ? elementToJSON(linkRequest) : "";
            String failedAction = upcall ? "upcall" : "downcall";
            String message = registrationMessage("perform " + failedAction + " with leaf type", methodType.toString(), json, "", "foreign", "foreign-function-and-memory-api");
            MissingForeignRegistrationError mfre = new MissingForeignRegistrationError(message);
            report(mfre);
            throw mfre;
        }

        private static final Map<String, Set<String>> foreignEntryPoints = Map.of(
                        "jdk.internal.foreign.abi.AbstractLinker", Set.of(
                                        "downcallHandle",
                                        "upcallStub"));
    }

    record LinkRequest(boolean upcall, FunctionDescriptor functionDescriptor, LinkerOptions linkerOptions, Thread requester) implements AutoCloseable, JsonPrintable {

        static LinkRequest create(boolean upcall, FunctionDescriptor functionDescriptor, LinkerOptions linkerOptions) {
            LinkRequest linkRequest = new LinkRequest(upcall, functionDescriptor, linkerOptions, Thread.currentThread());
            ForeignFunctionsRuntime.singleton().currentLinkRequests.push(linkRequest);
            return linkRequest;
        }

        @Override
        public boolean equals(Object obj) {
            return this == obj;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }

        @Override
        public void close() {
            ForeignFunctionsRuntime.singleton().currentLinkRequests.remove(this);
        }

        @Override
        public void printJson(JsonWriter writer) throws IOException {
            writer.printValue(upcall ? "upcalls" : "downcalls").appendFieldSeparator().appendArrayStart();
            SubstrateForeignUtil.linkRequestToJsonPrintable(this).printJson(writer);
            writer.appendArrayEnd();
        }
    }

    /**
     * Arguments follow the same structure as described in {@link NativeEntryPointInfo}, with an
     * additional {@link Target_jdk_internal_foreign_abi_NativeEntryPoint} (NEP) as the last
     * argument, i.e.
     *
     * <pre>
     * {@code
     *      [return buffer address] <call address> [capture state address] <actual arg 1> <actual arg 2> ... <NEP>
     * }
     * </pre>
     *
     * where <actual arg i>s are the arguments which end up being passed to the C native function
     */
    @Override
    public Object linkToNative(Object... args) throws Throwable {
        Target_jdk_internal_foreign_abi_NativeEntryPoint nep = (Target_jdk_internal_foreign_abi_NativeEntryPoint) args[args.length - 1];
        if (InterpreterForeignFunctionsSupport.isAvailable()) {
            ForeignDowncallPlan plan = nep.interpreterDowncallPlan;
            if (plan != null) {
                VMError.guarantee(args.length == nep.type().parameterCount() + 1,
                                "The trailing NativeEntryPoint argument is not part of the downcall method type");
                return InterpreterForeignFunctionsSupport.singleton().linkToNative(plan, args, nep.captureMask);
            }
        }
        StubInvokerPointer invoker = (StubInvokerPointer) nep.downcallInvokerPointer;
        CFunctionPointer stub = nep.downcallStubPointer;
        /* The nep argument will be dropped in the invoked downcall stub */
        return invoker.invoke(stub, args);
    }

    static ForeignUpcallPlan createInterpreterUpcallPlan(AbiUtils abi, JavaEntryPointInfo jep) {
        var storages = jep.parametersAssignment();
        VMError.guarantee(storages.length == jep.handleType().parameterCount());

        boolean hasReturnBuffer = false;
        int[] preparedArgumentTypes = new int[storages.length];
        for (int i = 0; i < storages.length; i++) {
            JavaKind kind = JavaKind.fromJavaClass(jep.handleType().parameterType(i));
            int preparedType = abi.toPreparedSignatureLocation(storages[i], kind, false, ArgumentAdaptation.NONE);
            if (PreparedSignature.isStubLocation(preparedType)) {
                VMError.guarantee(PreparedSignature.getStubLocation(preparedType) == PreparedSignature.STUB_LOCATION_RETURN_BUFFER && !hasReturnBuffer,
                                "Unexpected stub location for a foreign upcall argument");
                hasReturnBuffer = true;
            }
            preparedArgumentTypes[i] = preparedType;
        }

        VMError.guarantee(jep.buffersReturn() == hasReturnBuffer, "Unexpected foreign upcall return buffer");
        if (hasReturnBuffer) {
            VMError.guarantee(jep.returnBufferSize() <= ForeignUpcallPlan.MAX_RETURN_BUFFER_SIZE,
                            "FFM upcall return buffer exceeds the universal interpreter stub capacity");
        }

        PreparedSignature signature = new PreparedSignature(JavaKind.fromJavaClass(jep.cMethodType().returnType()), preparedArgumentTypes,
                        PreparedSignature.UNKNOWN_STACK_SIZE);
        int[] preparedReturns = computePreparedReturns(abi, jep.returnAssignment(), jep.buffersReturn());
        return new ForeignUpcallPlan(signature, preparedReturns);
    }

    ForeignDowncallPlan createInterpreterDowncallPlan(NativeEntryPointInfo nep) {
        AbiUtils abi = abiUtils;
        var storages = nep.parametersAssignment();
        VMError.guarantee(storages.length == nep.methodType().parameterCount());
        int[] preparedArgumentTypes = new int[storages.length];
        Arrays.fill(preparedArgumentTypes, PreparedSignature.SKIPPED_ARGUMENT_TYPE);

        boolean hasReturnBuffer = false;
        boolean hasCallTarget = false;
        boolean hasCaptureAddress = false;
        int stackSize = abi.outgoingStackArgumentBaseOffset();
        int i = 0;
        while (i < storages.length) {
            var storage = storages[i];
            VMError.guarantee(storage != null, "Unexpected unconsumed null storage in foreign downcall ABI");
            int argumentSource = i;
            ArgumentAdaptation argumentAdaptation = ArgumentAdaptation.NONE;
            JavaKind sourceKind = JavaKind.fromJavaClass(nep.methodType().parameterType(i));
            JavaKind locationKind = sourceKind;

            /*
             * A null storage is the offset half of the Object + long segment pair. The
             * pair becomes one address-valued argument and both arguments are consumed.
             */
            if (i + 1 < storages.length && storages[i + 1] == null) {
                VMError.guarantee(nep.allowHeapAccess() && sourceKind == JavaKind.Object &&
                                JavaKind.fromJavaClass(nep.methodType().parameterType(i + 1)) == JavaKind.Long);
                argumentAdaptation = ArgumentAdaptation.HEAP_ADDRESS;
                locationKind = JavaKind.Long;
                i += 2;
            } else {
                i++;
            }

            int preparedType = abi.toPreparedSignatureLocation(storage, locationKind, false, argumentAdaptation);
            if (PreparedSignature.isStubLocation(preparedType)) {
                int stubLocation = PreparedSignature.getStubLocation(preparedType);
                if (stubLocation == PreparedSignature.STUB_LOCATION_TARGET_ADDRESS) {
                    VMError.guarantee(argumentAdaptation == ArgumentAdaptation.NONE && !hasCallTarget);
                    hasCallTarget = true;
                } else if (stubLocation == PreparedSignature.STUB_LOCATION_RETURN_BUFFER) {
                    VMError.guarantee(argumentAdaptation == ArgumentAdaptation.NONE && !hasReturnBuffer);
                    hasReturnBuffer = true;
                } else if (stubLocation == PreparedSignature.STUB_LOCATION_CAPTURED_STATE_BUFFER) {
                    VMError.guarantee(!hasCaptureAddress);
                    VMError.guarantee(nep.allowHeapAccess() == (argumentAdaptation == ArgumentAdaptation.HEAP_ADDRESS),
                                    "Unexpected foreign downcall captured-state buffer representation");
                    hasCaptureAddress = true;
                } else {
                    throw VMError.shouldNotReachHere("Unexpected foreign downcall stub location");
                }
            } else if (PreparedSignature.isStackSlot(preparedType)) {
                stackSize = Math.max(stackSize, PreparedSignature.getStackOffset(preparedType) + Long.BYTES);
            }
            preparedArgumentTypes[argumentSource] = preparedType;
        }

        VMError.guarantee(hasCallTarget, "Missing foreign downcall target address");
        VMError.guarantee(nep.needsReturnBuffer() == hasReturnBuffer, "Unexpected foreign downcall return buffer");
        VMError.guarantee(nep.capturesCallState() == hasCaptureAddress, "Unexpected foreign downcall captured-state buffer");

        stackSize = NumUtil.roundUp(stackSize, SubstrateTarget.singleton().stackAlignment);
        PreparedSignature signature = new PreparedSignature(JavaKind.fromJavaClass(nep.methodType().returnType()),
                        preparedArgumentTypes, stackSize);

        int[] preparedReturns = computePreparedReturns(abi, nep.returnsAssignment(), nep.needsReturnBuffer());
        return new ForeignDowncallPlan(signature, preparedReturns, nep.skipsTransition());
    }

    private static int[] computePreparedReturns(AbiUtils abi, VMStorage[] returnStorages, boolean needsReturnBuffer) {
        if (!needsReturnBuffer) {
            return null;
        }
        VMError.guarantee(returnStorages.length > 1);
        int[] preparedReturns = new int[returnStorages.length];
        for (int i = 0; i < returnStorages.length; i++) {
            int preparedReturn = abi.toPreparedSignatureLocation(returnStorages[i], JavaKind.Void, true, ArgumentAdaptation.NONE);
            VMError.guarantee(preparedReturn >= 0 && PreparedSignature.isRegister(preparedReturn),
                            "A buffered return must be assigned to registers");
            preparedReturns[i] = preparedReturn;
        }
        return preparedReturns;
    }

    @Override
    public void onMemorySegmentReachable(Object memorySegmentObj, DisallowedObjectReporter reporter) {
        VMError.guarantee(memorySegmentObj instanceof MemorySegment);

        MemorySegment memorySegment = (MemorySegment) memorySegmentObj;
        if (memorySegment.isNative() && !MemorySegment.NULL.equals(memorySegment)) {
            throw reporter.raise("Detected a native MemorySegment in the image heap. " +
                            "A native MemorySegment has a pointer to unmanaged C memory, and C memory from the image generator is not available at image runtime.", memorySegment,
                            "Try avoiding to initialize the class that called 'MemorySegment.ofAddress'.");
        }
    }

    @Override
    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-25+21/src/java.base/share/classes/java/lang/foreign/MemorySegment.java#L2708")
    public void onScopeReachable(Object scopeObj, DisallowedObjectReporter reporter) {
        VMError.guarantee(scopeObj instanceof Scope);

        /*
         * We never allow memory sessions with state 'OPEN' to be included in the image heap because
         * native memory may be associated with them which will be attempted to be free'd if the
         * session is closed. Non-closable or closed sessions are allowed.
         *
         * Note: This assumes that there is only one implementor of interface Scope which is
         * MemorySessionImpl. If JDK's class hierarchy changes, we need to adapt this as well.
         */
        if (scopeObj instanceof MemorySessionImpl memorySessionImpl && memorySessionImpl.isAlive() && memorySessionImpl.isCloseable()) {
            throw reporter.raise("Detected an open but closable MemorySegment.Scope in the image heap. " +
                            "A MemorySegment.Scope may have associated unmanaged C memory that will be attempted to be free'd if the scope is closed. " +
                            "However, C memory from the image generator is no longer available at image runtime.", memorySessionImpl,
                            "Try avoiding to initialize the class that called 'Arena.ofConfined/ofShared'.");
        }
    }

    @AlwaysInline("method handle interpreter performance")
    @Override
    public MethodType getMethodTypeFromNativeEntryPoint(Object nativeEntryPoint) {
        return ((Target_jdk_internal_foreign_abi_NativeEntryPoint) nativeEntryPoint).type();
    }

    /**
     * Workaround for CapturableState.maskFromName(String) being interruptible.
     */
    @Fold
    static int getMask(String state) {
        return CapturableState.maskFromName(state);
    }

    @Fold
    static boolean isWindows() {
        return OS.WINDOWS.isCurrent();
    }

    @Override
    @Uninterruptible(reason = ForeignSupport.CAPTURE_CALL_STATE_REASON)
    public void captureCallStateFromInterpreter(int statesToCapture, CIntPointer captureBuffer) {
        captureCallState(statesToCapture, captureBuffer);
    }

    /**
     * Note that the states must be captured in the same order as in the JDK: GET_LAST_ERROR,
     * WSA_GET_LAST_ERROR, ERRNO.
     *
     * Violation of the assertions should have already been caught in
     * {@link AbiUtils#checkLibrarySupport()}, which is called in
     * {@link Target_jdk_internal_foreign_abi_NativeEntryPoint#make}.
     */
    @Uninterruptible(reason = ForeignSupport.CAPTURE_CALL_STATE_REASON)
    @SubstrateForeignCallTarget(stubCallingConvention = false, fullyUninterruptible = true)
    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jdk-25+22/src/hotspot/share/prims/downcallLinker.cpp")
    public static void captureCallState(int statesToCapture, CIntPointer captureBuffer) {
        assert statesToCapture != 0;
        assert captureBuffer.isNonNull();

        int i = 0;
        if (isWindows()) {
            VMError.guarantee(ForeignFunctionsRuntime.isWindowsApiSupported(), "Cannot capture call state without Windows API support");

            if ((statesToCapture & getMask("GetLastError")) != 0) {
                captureBuffer.write(i, WindowsAPIs.getLastError());
            }
            ++i;
            if ((statesToCapture & getMask("WSAGetLastError")) != 0) {
                captureBuffer.write(i, WindowsAPIs.wsaGetLastError());
            }
            ++i;
        }

        VMError.guarantee(ForeignFunctionsRuntime.isLibcSupported(), "Cannot capture call state without libc support");
        if ((statesToCapture & getMask("errno")) != 0) {
            captureBuffer.write(i, LibC.errno());
        }
        ++i;
    }

    @Platforms(Platform.HOSTED_ONLY.class)//
    public static final SnippetRuntime.SubstrateForeignCallDescriptor CAPTURE_CALL_STATE = SnippetRuntime.findForeignCall(ForeignFunctionsRuntime.class,
                    "captureCallState", HAS_SIDE_EFFECT, LocationIdentity.any());

    @Override
    public boolean isSafeCallee(ResolvedJavaMethod method) {
        if (neverAccessesSharedArenaMethods.contains(method)) {
            return true;
        }
        if (neverAccessesSharedArenaTypes.contains(method.getDeclaringClass())) {
            return true;
        }
        return false;
    }
}

/** Invoke interface for {@code com.oracle.svm.hosted.foreign.DowncallStubInvoker}. */
interface StubInvokerPointer extends CFunctionPointer {
    @InvokeJavaFunctionPointer
    Object invoke(CFunctionPointer downcallStub, Object... args);
}
