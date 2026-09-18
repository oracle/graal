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
package com.oracle.svm.interpreter.hosted;

import static jdk.graal.compiler.nodeinfo.NodeCycles.CYCLES_0;
import static jdk.graal.compiler.nodeinfo.NodeSize.SIZE_0;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.word.Pointer;
import org.graalvm.word.WordBase;

import com.oracle.graal.pointsto.meta.AnalysisMetaAccess;
import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.svm.core.InvalidMethodPointerHandler;
import com.oracle.svm.core.ParsingReason;
import com.oracle.svm.core.UninterruptibleAnnotationUtils;
import com.oracle.svm.core.UninterruptibleGuestValue;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.graal.aarch64.AArch64InterpreterStubs;
import com.oracle.svm.core.graal.amd64.AMD64InterpreterStubs;
import com.oracle.svm.core.graal.code.InterpreterAccessStubData;
import com.oracle.svm.core.graal.code.StubCallingConvention;
import com.oracle.svm.core.interpreter.InterpreterHostedSupport;
import com.oracle.svm.core.interpreter.InterpreterSupport;
import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.guest.staging.meta.MethodRef;
import com.oracle.svm.core.stack.ThreadStackPrinter;
import com.oracle.svm.core.thread.ThreadListenerSupport;
import com.oracle.svm.espresso.shared.meta.SignaturePolymorphicIntrinsic;
import com.oracle.svm.guest.staging.core.heap.RestrictHeapAccess;
import com.oracle.svm.hosted.BytecodeHandlerFeature;
import com.oracle.svm.hosted.FeatureImpl;
import com.oracle.svm.hosted.code.RestrictHeapAccessCalleesImpl;
import com.oracle.svm.hosted.code.SubstrateCompilationDirectives;
import com.oracle.svm.hosted.image.NativeImageCodeCache;
import com.oracle.svm.hosted.meta.HostedMetaAccess;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.pltgot.GOTEntryAllocator;
import com.oracle.svm.interpreter.Interpreter;
import com.oracle.svm.interpreter.InterpreterDirectives;
import com.oracle.svm.interpreter.InterpreterDirectivesSupport;
import com.oracle.svm.interpreter.InterpreterDirectivesSupportImpl;
import com.oracle.svm.interpreter.InterpreterFrame;
import com.oracle.svm.interpreter.InterpreterFrameAccess;
import com.oracle.svm.interpreter.InterpreterKnownCompiledEntryPoints;
import com.oracle.svm.interpreter.InterpreterStubSection;
import com.oracle.svm.interpreter.InterpreterSupportImpl;
import com.oracle.svm.interpreter.ThreadListenerThreadLocalHandlesAllocator;
import com.oracle.svm.interpreter.debug.DebuggerEventsFeature;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.DisallowLayered;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.LogUtils;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAnnotationAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.graph.NodeClass;
import jdk.graal.compiler.nodeinfo.NodeInfo;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.calc.FloatingNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins.Registration;
import jdk.graal.compiler.nodes.spi.Lowerable;
import jdk.graal.compiler.nodes.spi.LoweringTool;
import jdk.graal.compiler.phases.util.Providers;
import jdk.vm.ci.code.BytecodeFrame;
import jdk.vm.ci.code.DebugInfo;
import jdk.vm.ci.code.site.Call;
import jdk.vm.ci.code.site.Infopoint;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.Local;
import jdk.vm.ci.meta.LocalVariableTable;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.MethodHandleAccessProvider.IntrinsicMethod;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.Signature;

@Platforms(Platform.HOSTED_ONLY.class)
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class, other = DisallowLayered.class)
public class InterpreterFeature implements InternalFeature {
    private AnalysisMethod leaveStub;
    private AnalysisMethod nativeDowncallStub;

    static boolean assertionsEnabled() {
        boolean enabled = false;
        assert (enabled = true) == true : "Enabling assertions";
        return enabled;
    }

    /**
     * Identifies the MethodHandle dispatches that retained adapter calls can hydrate as
     * concrete-signature interpreter intrinsics. The analysis provider unwraps hosted aliases
     * before consulting the VM's intrinsic ID; symbolic holder and method names are insufficient.
     */
    public static boolean isInterpreterMethodHandleIntrinsic(AnalysisMethod method) {
        IntrinsicMethod intrinsic = method.getUniverse().getBigbang().getConstantReflectionProvider().getMethodHandleAccess().lookupMethodHandleIntrinsic(method);
        return intrinsic != null;
    }

    public static boolean executableByInterpreter(AnalysisMethod m) {
        if (RestrictHeapAccessCalleesImpl.heapAccessRestriction(m) != RestrictHeapAccess.Access.UNRESTRICTED) {
            return false;
        }
        if (GuestAnnotationAccess.isAnnotationPresent(m, CFunction.class)) {
            return false;
        }
        if (GuestAnnotationAccess.isAnnotationPresent(m, CEntryPoint.class)) {
            return false;
        }
        UninterruptibleGuestValue uninterruptible = UninterruptibleAnnotationUtils.getAnnotation(m);
        if (uninterruptible != null) {
            if (uninterruptible.mayBeInlined() && !uninterruptible.callerMustBe()) {
                /*
                 * this method was only annotated with @Uninterruptible so that it can be called
                 * from uninterruptible code, not because it has to be uninterruptible itself.
                 */
            } else {
                return false;
            }
        }
        if (StubCallingConvention.Utils.hasStubCallingConvention(m)) {
            /*
             * enterstub can only deal with the internal Java calling convention of SVM. If ever
             * needed, the enterstub can be adapted.
             */
            return false;
        }

        return true;
    }

    public static boolean callableByInterpreter(ResolvedJavaMethod m, MetaAccessProvider metaAccess) {
        if (GuestAnnotationAccess.isAnnotationPresent(m, Fold.class)) {
            /*
             * GR-55052: For now @Fold methods are considered not callable. The problem is that such
             * methods are reachability cut-offs, so we would need to roll our own reachability
             * analysis to have all the relevant methods available at run-time. Instead we should
             * replace the call-site with the constant according to SVM semantics.
             */
            return false;
        }

        ResolvedJavaType wordBaseType = metaAccess.lookupJavaType(WordBase.class);

        if (wordBaseType.isAssignableFrom(m.getDeclaringClass())) {
            return false;
        }

        Signature signature = m.getSignature();
        if (wordBaseType.isAssignableFrom(signature.getReturnType(m.getDeclaringClass()).resolve(m.getDeclaringClass()))) {
            return false;
        }

        for (int i = 0; i < signature.getParameterCount(false); i++) {
            if (wordBaseType.isAssignableFrom(signature.getParameterType(i, null).resolve(m.getDeclaringClass()))) {
                return false;
            }
        }

        return true;
    }

    @Override
    public List<Class<? extends Feature>> getRequiredFeatures() {
        return Arrays.asList(DebuggerEventsFeature.class, BytecodeHandlerFeature.class);
    }

    @Override
    public void registerInvocationPlugins(Providers providers, GraphBuilderConfiguration.Plugins plugins, ParsingReason reason) {
        Registration r = new Registration(plugins.getInvocationPlugins(), InterpreterDirectives.class);

        r.register(new InvocationPlugin.RequiredInvocationPlugin("inInterpreter") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                /* Dummy node so that analysis will not be able to "see through it". */
                b.addPush(JavaKind.Boolean, new InInterpreterNode());
                return true;
            }
        });
    }

    @NodeInfo(cycles = CYCLES_0, size = SIZE_0)
    public static final class InInterpreterNode extends FloatingNode implements Lowerable {
        public static final NodeClass<InInterpreterNode> TYPE = NodeClass.create(InInterpreterNode.class);

        public InInterpreterNode() {
            super(TYPE, StampFactory.forKind(JavaKind.Boolean));
        }

        @Override
        public void lower(LoweringTool tool) {
            replaceAtUsagesAndDelete(graph().unique(ConstantNode.forBoolean(false)));
        }
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        ThreadListenerSupport.get().register(new ThreadListenerThreadLocalHandlesAllocator());
    }

    @Override
    public void duringSetup(DuringSetupAccess access) {
        if (Platform.includedIn(Platform.AARCH64.class)) {
            ImageSingletons.add(InterpreterStubSectionBuilder.class, new AArch64InterpreterStubSection());
            ImageSingletons.add(InterpreterAccessStubData.class, new AArch64InterpreterStubs.AArch64InterpreterAccessStubData());
        } else if (Platform.includedIn(Platform.AMD64.class)) {
            ImageSingletons.add(InterpreterStubSectionBuilder.class, new AMD64InterpreterStubSection());
            ImageSingletons.add(InterpreterAccessStubData.class, new AMD64InterpreterStubs.AMD64InterpreterAccessStubData());
        } else {
            throw VMError.unsupportedFeature("Platform not supported yet: " + ImageSingletons.lookup(Platform.class));
        }
        int vTableStubSize = ImageSingletons.lookup(InterpreterStubSectionBuilder.class).getVTableStubSize();
        ImageSingletons.add(InterpreterStubSection.class, new InterpreterStubSection(vTableStubSize));
    }

    private static int findLocalSlotByName(String localName, Local[] locals) {
        for (Local local : locals) {
            if (localName.equals(local.getName())) {
                return local.getSlot();
            }
        }
        throw new NoSuchElementException(localName);
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        FeatureImpl.BeforeAnalysisAccessImpl accessImpl = (FeatureImpl.BeforeAnalysisAccessImpl) access;

        BuildTimeInterpreterUniverse.freshSingletonInstance();
        InterpreterHostedSupportImpl hostedSupport = new InterpreterHostedSupportImpl();
        ImageSingletons.add(InterpreterHostedSupport.class, hostedSupport);
        AnalysisMetaAccess metaAccess = accessImpl.getMetaAccess();

        AnalysisMethod interpreterRoot = (AnalysisMethod) getExecuteBodyFromBCIMethod(metaAccess);
        assert interpreterRoot.hasNeverInlineDirective();

        LocalVariableTable interpreterVariableTable = interpreterRoot.getLocalVariableTable();
        int interpreterMethodSlot = findLocalSlotByName("method", interpreterVariableTable.getLocalsAt(0)); // parameter
        int interpreterFrameSlot = findLocalSlotByName("incomingFrame", interpreterVariableTable.getLocalsAt(0)); // parameter
        /*
         * Stack walking can observe executeBodyFromBCI after the root frame exists but before
         * curBCI has been written into it, e.g. on a stack-overflow edge through the interpreter
         * prologue. Preserve startBCI as well so reporting can still recover the bytecode entry
         * point for that root frame.
         */
        int interpreterStartBCISlot = findLocalSlotByName("startBCI", interpreterVariableTable.getLocalsAt(0)); // parameter
        // Local variable, search all locals.
        int bciSlot = findLocalSlotByName("curBCI", interpreterVariableTable.getLocals());

        AnalysisMethod intrinsicRoot = (AnalysisMethod) getExecuteIntrinsicMethod(metaAccess);
        assert intrinsicRoot.hasNeverInlineDirective();

        LocalVariableTable intrinsicVariableTable = intrinsicRoot.getLocalVariableTable();
        int intrinsicMethodSlot = findLocalSlotByName("method", intrinsicVariableTable.getLocalsAt(0)); // parameter
        int intrinsicFrameSlot = findLocalSlotByName("frame", intrinsicVariableTable.getLocalsAt(0)); // parameter

        AnalysisMethod interpreterJNIDowncallRoot = (AnalysisMethod) getJNIDowncallMethod(metaAccess);
        assert interpreterJNIDowncallRoot.hasNeverInlineDirective();
        LocalVariableTable interpreterJNIDowncallVariableTable = interpreterJNIDowncallRoot.getLocalVariableTable();
        int interpreterJNIDowncallMethodSlot = findLocalSlotByName("seedMethod", interpreterJNIDowncallVariableTable.getLocalsAt(0)); // parameter

        InterpreterFrameAccess frameAccess = InterpreterSupportImpl.createHeapFrameAccess();
        ImageSingletons.add(InterpreterFrameAccess.class, frameAccess);
        ImageSingletons.add(InterpreterSupport.class, new InterpreterSupportImpl(bciSlot, interpreterStartBCISlot, interpreterMethodSlot, interpreterFrameSlot, intrinsicMethodSlot, intrinsicFrameSlot,
                        interpreterJNIDowncallMethodSlot, frameAccess, GOTEntryAllocator.GOT_NO_ENTRY));
        ImageSingletons.add(InterpreterDirectivesSupport.class, new InterpreterDirectivesSupportImpl());

        MethodRef methodNotCompiledFtnPtr = InterpreterResolvedJavaMethod.createMethodRef(metaAccess.lookupJavaMethod(InvalidMethodPointerHandler.METHOD_POINTER_NOT_COMPILED_HANDLER_METHOD));
        ImageSingletons.add(InterpreterKnownCompiledEntryPoints.class,
                        InterpreterKnownCompiledEntryPoints.create(methodNotCompiledFtnPtr,
                                        (m, s) -> {
                                            accessImpl.registerAsRoot(m, false, s);
                                            return InterpreterResolvedJavaMethod.createMethodRef(metaAccess.lookupJavaMethod(m));
                                        }));
        // Locals must be available at runtime to retrieve BCI, interpreted method and interpreter
        // frame.
        SubstrateCompilationDirectives.singleton().registerFrameInformationRequired(interpreterRoot);
        SubstrateCompilationDirectives.singleton().registerFrameInformationRequired(intrinsicRoot);
        SubstrateCompilationDirectives.singleton().registerFrameInformationRequired(interpreterJNIDowncallRoot);

        Method leaveMethod = ReflectionUtil.lookupMethod(InterpreterStubSection.class, "leaveInterpreterStub", CFunctionPointer.class, Pointer.class, long.class, boolean.class);
        leaveStub = metaAccess.lookupJavaMethod(leaveMethod);
        accessImpl.registerAsRoot(leaveStub, true, "low level entry point");

        Method nativeDowncallMethod = ReflectionUtil.lookupMethod(InterpreterStubSection.class, "leaveInterpreterForNativeDowncallStub", CFunctionPointer.class, Pointer.class, long.class, byte.class);
        nativeDowncallStub = metaAccess.lookupJavaMethod(nativeDowncallMethod);
        accessImpl.registerAsRoot(nativeDowncallStub, true, "low level native downcall entry point");

    }

    @Override
    public void beforeCompilation(BeforeCompilationAccess access) {
        FeatureImpl.BeforeCompilationAccessImpl accessImpl = (FeatureImpl.BeforeCompilationAccessImpl) access;
        accessImpl.registerAsImmutable(InterpreterSupport.singleton());
    }

    /**
     * Must be called by all features that depend on InterpreterFeature in
     * {@link #beforeCompilation(BeforeCompilationAccess)}.
     */
    public static void prepareSignatures() {
        InterpreterSupport interpreterSingleton = InterpreterSupport.singleton();
        for (InterpreterResolvedJavaMethod interpreterMethod : BuildTimeInterpreterUniverse.singleton().getMethods()) {
            interpreterMethod.setPreparedSignature(interpreterSingleton.prepareSignature(interpreterMethod));
        }
    }

    private static boolean verifyPreparedSignatures() {
        for (InterpreterResolvedJavaMethod interpreterMethod : BuildTimeInterpreterUniverse.singleton().getMethods()) {
            assert interpreterMethod.getPreparedSignature() != null;
        }
        return true;
    }

    @Override
    public void afterCompilation(AfterCompilationAccess access) {
        assert verifyPreparedSignatures();

        FeatureImpl.AfterCompilationAccessImpl accessImpl = (FeatureImpl.AfterCompilationAccessImpl) access;

        HostedMethod hLeaveStub = accessImpl.getUniverse().lookup(leaveStub);
        int leaveStubLength = accessImpl.getCompilations().get(hLeaveStub).result.getTargetCodeSize();

        InterpreterSupport.setLeaveStubPointer(MethodRefSupport.createMethodPointer(hLeaveStub), leaveStubLength);

        HostedMethod hNativeDowncallStub = accessImpl.getUniverse().lookup(nativeDowncallStub);
        int nativeDowncallStubLength = accessImpl.getCompilations().get(hNativeDowncallStub).result.getTargetCodeSize();

        InterpreterSupport.setNativeDowncallStubPointer(MethodRefSupport.createMethodPointer(hNativeDowncallStub), nativeDowncallStubLength);
        /*
         * This check reads infopoint DebugInfo. Run it in afterCompilation before
         * NativeImageCodeCache clears that payload after all feature callbacks have completed.
         */
        checkPreAllocatedValueInfos(accessImpl.getMetaAccess(), accessImpl.getCodeCache());
    }

    private static ResolvedJavaMethod getExecuteBodyFromBCIMethod(MetaAccessProvider metaAccess) {
        ResolvedJavaType interpreterRootType = metaAccess.lookupJavaType(Interpreter.Root.class);
        return JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, interpreterRootType, "executeBodyFromBCI",
                        InterpreterFrame.class, InterpreterResolvedJavaMethod.class, int.class, int.class, boolean.class, byte[].class);
    }

    private static ResolvedJavaMethod getExecuteIntrinsicMethod(MetaAccessProvider metaAccess) {
        ResolvedJavaType intrinsicRootType = metaAccess.lookupJavaType(Interpreter.IntrinsicRoot.class);
        return JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, intrinsicRootType, "execute",
                        InterpreterFrame.class, InterpreterResolvedJavaMethod.class, SignaturePolymorphicIntrinsic.class, boolean.class);
    }

    private static ResolvedJavaMethod getJNIDowncallMethod(MetaAccessProvider metaAccess) {
        ResolvedJavaType jniDowncallRootType = metaAccess.lookupJavaType(Interpreter.JNIDowncallRoot.class);
        return JVMCIReflectionUtil.getUniqueDeclaredMethod(metaAccess, jniDowncallRootType, "execute", InterpreterResolvedJavaMethod.class, Object[].class);
    }

    private static void checkPreAllocatedValueInfos(HostedMetaAccess metaAccess, NativeImageCodeCache codeCache) {
        HostedMethod interpreterRoot = (HostedMethod) getExecuteBodyFromBCIMethod(metaAccess);
        assert interpreterRoot.hasNeverInlineDirective();
        checkPreAllocatedValueInfos(codeCache, interpreterRoot);
        HostedMethod intrinsicRoot = (HostedMethod) getExecuteIntrinsicMethod(metaAccess);
        assert intrinsicRoot.hasNeverInlineDirective();
        // This method might not be compiled (e.g., with the debugger enabled but crema disabled)
        if (intrinsicRoot.isCompiled()) {
            checkPreAllocatedValueInfos(codeCache, intrinsicRoot);
        }
    }

    private static void checkPreAllocatedValueInfos(NativeImageCodeCache codeCache, HostedMethod root) {
        CompilationResult interpreterRootCompilation = codeCache.compilationResultFor(root);
        int maxValues = 0;
        Infopoint maxValuesInfopoint = null;
        for (Infopoint infopoint : interpreterRootCompilation.getInfopoints()) {
            DebugInfo debugInfo = infopoint.debugInfo;
            if (debugInfo == null || !(infopoint instanceof Call)) {
                continue;
            }
            BytecodeFrame frame = debugInfo.frame();
            while (frame.caller() != null) {
                // we need values for the root method
                frame = frame.caller();
            }
            if (maxValues < frame.values.length) {
                maxValues = frame.values.length;
                maxValuesInfopoint = infopoint;
            }
        }
        if (maxValues > ThreadStackPrinter.NUM_INTERPRETER_PREALLOCATED_VALUE_INFO) {
            String message = "NUM_PREALLOCATED_VALUE_INFO is too small (" + ThreadStackPrinter.NUM_INTERPRETER_PREALLOCATED_VALUE_INFO + "): " +
                            interpreterRootCompilation + " contains a Call site with " + maxValues + " values (" + maxValuesInfopoint + ")";
            if (assertionsEnabled()) {
                throw VMError.shouldNotReachHere(message);
            } else {
                LogUtils.warning(message);
            }
        }
    }
}
