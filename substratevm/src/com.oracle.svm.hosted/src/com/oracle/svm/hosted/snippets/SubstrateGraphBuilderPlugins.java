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
package com.oracle.svm.hosted.snippets;

import java.io.ObjectInputFilter;
import java.lang.ref.Reference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLongFieldUpdater;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.stream.Stream;

import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.StackValue;
import org.graalvm.nativeimage.c.function.CodePointer;
import org.graalvm.nativeimage.c.struct.SizeOf;
import org.graalvm.nativeimage.hosted.RuntimeProxyCreation;
import org.graalvm.nativeimage.hosted.RuntimeSerialization;
import org.graalvm.word.Pointer;
import org.graalvm.word.PointerBase;
import org.graalvm.word.UnsignedWord;

import com.oracle.graal.pointsto.AbstractAnalysisEngine;
import com.oracle.graal.pointsto.infrastructure.UniverseMetaAccess;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.svm.core.ArenaIntrinsics;
import com.oracle.svm.core.AssertionsSupport;
import com.oracle.svm.core.MissingRegistrationSupport;
import com.oracle.svm.core.ParsingReason;
import com.oracle.svm.core.StaticFieldsSupport;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.classinitialization.EnsureClassInitializedNode;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.core.config.ObjectLayoutCompilerSupport;
import com.oracle.svm.core.encoder.SymbolEncoder;
import com.oracle.svm.core.graal.nodes.DeoptEntryNode;
import com.oracle.svm.core.graal.nodes.FarReturnNode;
import com.oracle.svm.core.graal.nodes.FieldOffsetNode;
import com.oracle.svm.core.graal.nodes.ReadCallerStackPointerNode;
import com.oracle.svm.core.graal.nodes.ReadReturnAddressNode;
import com.oracle.svm.core.graal.nodes.SubstrateCompressionNode;
import com.oracle.svm.core.graal.nodes.SubstrateNarrowOopStamp;
import com.oracle.svm.core.graal.nodes.SubstrateReflectionGetCallerClassNode;
import com.oracle.svm.core.graal.nodes.TestDeoptimizeNode;
import com.oracle.svm.core.graal.nodes.WriteCurrentVMThreadNode;
import com.oracle.svm.core.graal.snippets.SubstrateSharedGraphBuilderPlugins;
import com.oracle.svm.core.graal.stackvalue.LateStackValueNode;
import com.oracle.svm.core.graal.stackvalue.StackValueNode;
import com.oracle.svm.core.heap.ReferenceAccessImpl;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.core.imagelayer.AccessImageSingletonFactory;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.jdk.SimdSortSupport;
import com.oracle.svm.core.jdk.SimdSortSupport.Variant;
import com.oracle.svm.core.jdk.proxy.DynamicProxyRegistry;
import com.oracle.svm.core.nodes.CodeSynchronizationNode;
import com.oracle.svm.core.nodes.foreign.MemoryArenaValidInScopeNode;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.guest.staging.core.graal.MemoryBarriers;
import com.oracle.svm.guest.staging.core.graal.MemoryBarriers.BarrierKind;
import com.oracle.svm.guest.staging.core.graal.stackvalue.UnsafeLateStackValue;
import com.oracle.svm.guest.staging.core.graal.stackvalue.UnsafeStackValue;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.DynamicHubProvider;
import com.oracle.svm.guest.staging.core.jdk.UninterruptibleUtils;
import com.oracle.svm.guest.staging.util.UnsignedMath;
import com.oracle.svm.hosted.AbstractAnalysisMetadataTrackingNode;
import com.oracle.svm.hosted.ImageClassLoader;
import com.oracle.svm.hosted.ReachabilityCallbackNode;
import com.oracle.svm.hosted.SharedArenaSupport;
import com.oracle.svm.hosted.c.NativeLibraries;
import com.oracle.svm.hosted.classinitialization.ClassInitializationSupport;
import com.oracle.svm.hosted.code.SubstrateCompilationDirectives;
import com.oracle.svm.hosted.dynamicaccessinference.DynamicAccessInferenceLog;
import com.oracle.svm.hosted.dynamicaccessinference.StrictDynamicAccessInferenceFeature;
import com.oracle.svm.hosted.imagelayer.HostedImageLayerBuildingSupport;
import com.oracle.svm.hosted.nodes.DeoptProxyNode;
import com.oracle.svm.hosted.nodes.ReadReservedRegister;
import com.oracle.svm.hosted.substitute.AnnotationSubstitutionProcessor;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.shared.SharedIntrinsics;
import com.oracle.svm.shared.option.HostedOptionKey;
import com.oracle.svm.shared.singletons.LayeredImageSingletonSupport;
import com.oracle.svm.shared.singletons.traits.LayeredInstallationKindSingletonTrait;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredInstallationKind;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.GuestAnnotationAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.OriginalClassProvider;
import com.oracle.svm.util.dynamicaccess.JVMCIRuntimeReflection;

import jdk.graal.compiler.core.common.CompressEncoding;
import jdk.graal.compiler.core.common.NativeImageSupport;
import jdk.graal.compiler.core.common.calc.Condition;
import jdk.graal.compiler.core.common.type.AbstractObjectStamp;
import jdk.graal.compiler.core.common.type.IntegerStamp;
import jdk.graal.compiler.core.common.type.StampFactory;
import jdk.graal.compiler.core.common.type.TypeReference;
import jdk.graal.compiler.java.BytecodeParser;
import jdk.graal.compiler.java.LambdaUtils;
import jdk.graal.compiler.nodes.AbstractBeginNode;
import jdk.graal.compiler.nodes.BeginNode;
import jdk.graal.compiler.nodes.CallTargetNode.InvokeKind;
import jdk.graal.compiler.nodes.ConstantNode;
import jdk.graal.compiler.nodes.DynamicPiNode;
import jdk.graal.compiler.nodes.FieldLocationIdentity;
import jdk.graal.compiler.nodes.FixedNode;
import jdk.graal.compiler.nodes.FixedWithNextNode;
import jdk.graal.compiler.nodes.FullInfopointNode;
import jdk.graal.compiler.nodes.LogicNode;
import jdk.graal.compiler.nodes.NodeView;
import jdk.graal.compiler.nodes.PauseNode;
import jdk.graal.compiler.nodes.PiNode;
import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.calc.NarrowNode;
import jdk.graal.compiler.nodes.calc.ZeroExtendNode;
import jdk.graal.compiler.nodes.extended.BytecodeExceptionNode;
import jdk.graal.compiler.nodes.extended.LoadHubNode;
import jdk.graal.compiler.nodes.extended.MembarNode;
import jdk.graal.compiler.nodes.extended.MembarNode.FenceKind;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugin.OptionalInvocationPlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugin.Receiver;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugin.RequiredInlineOnlyInvocationPlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugin.RequiredInvocationPlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins.Registration;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins.TypeSymbol;
import jdk.graal.compiler.nodes.java.ArrayLengthNode;
import jdk.graal.compiler.nodes.java.DynamicNewInstanceNode;
import jdk.graal.compiler.nodes.java.DynamicNewInstanceWithExceptionNode;
import jdk.graal.compiler.nodes.java.FinalFieldBarrierNode;
import jdk.graal.compiler.nodes.java.InstanceOfDynamicNode;
import jdk.graal.compiler.nodes.java.NewArrayNode;
import jdk.graal.compiler.nodes.java.StoreIndexedNode;
import jdk.graal.compiler.nodes.spi.ArrayLengthProvider;
import jdk.graal.compiler.nodes.type.NarrowOopStamp;
import jdk.graal.compiler.nodes.type.StampTool;
import jdk.graal.compiler.nodes.util.GraphUtil;
import jdk.graal.compiler.nodes.virtual.AllocatedObjectNode;
import jdk.graal.compiler.nodes.virtual.CommitAllocationNode;
import jdk.graal.compiler.nodes.virtual.VirtualArrayNode;
import jdk.graal.compiler.nodes.virtual.VirtualObjectNode;
import jdk.graal.compiler.options.LibGraalSupport;
import jdk.graal.compiler.options.Option;
import jdk.graal.compiler.replacements.StandardGraphBuilderPlugins;
import jdk.graal.compiler.replacements.StandardGraphBuilderPlugins.AllocateUninitializedArrayPlugin;
import jdk.graal.compiler.replacements.StandardGraphBuilderPlugins.IntegerPolynomialAssignPlugin;
import jdk.graal.compiler.replacements.StandardGraphBuilderPlugins.IntegerPolynomialP256MontgomeryMultPlugin;
import jdk.graal.compiler.replacements.StandardGraphBuilderPlugins.Poly1305ProcessBlocksPlugin;
import jdk.graal.compiler.replacements.StandardGraphBuilderPlugins.ReachabilityFencePlugin;
import jdk.graal.compiler.replacements.ReplacementsUtil;
import jdk.graal.compiler.replacements.nodes.AESNode;
import jdk.graal.compiler.replacements.nodes.CountLeadingZerosNode;
import jdk.graal.compiler.replacements.nodes.CountTrailingZerosNode;
import jdk.graal.compiler.replacements.nodes.MacroNode.MacroParams;
import jdk.graal.compiler.word.WordCastNode;
import jdk.internal.foreign.MemorySessionImpl;
import jdk.vm.ci.code.Architecture;
import jdk.vm.ci.meta.DeoptimizationAction;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.Local;
import jdk.vm.ci.meta.LocalVariableTable;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

public class SubstrateGraphBuilderPlugins {

    /**
     * Collection of debug options for SubstrateGraphBuilderPlugins.
     */
    public static class Options {
        @Option(help = "Enable trace logging for dynamic proxy.")//
        public static final HostedOptionKey<Boolean> DynamicProxyTracing = new HostedOptionKey<>(false);
    }

    public static void registerInvocationPlugins(AnnotationSubstitutionProcessor annotationSubstitutions,
                    ImageClassLoader loader,
                    InvocationPlugins plugins,
                    ParsingReason parsingReason,
                    boolean supportsStubBasedPlugins) {

        // register the substratevm plugins
        registerArenaPlugins(plugins);
        registerSystemPlugins(plugins);
        registerReflectionPlugins(plugins);
        registerImageInfoPlugins(plugins);
        registerProxyPlugins(annotationSubstitutions, plugins, parsingReason);
        registerSerializationPlugins(loader, plugins, parsingReason);
        registerAtomicUpdaterPlugins(plugins);
        registerObjectPlugins(plugins);
        registerSharedIntrinsicsPlugins(plugins);
        registerUnsafePlugins(plugins);
        registerKnownIntrinsicsPlugins(plugins);
        registerDynamicHubUtilsPlugins(plugins);
        registerMemoryBarriersPlugins(plugins);
        registerUninterruptibleUtilsPlugins(plugins);
        registerStackValuePlugins(plugins);
        registerArrayPlugins(plugins);
        registerClassPlugins(plugins);
        registerVMConfigurationPlugins(plugins);
        registerPlatformPlugins(plugins);
        registerSizeOfPlugins(plugins);
        registerReferencePlugins(plugins, parsingReason);
        registerReferenceAccessPlugins(plugins);
        registerGuestUnsignedMathPlugins(plugins);
        registerDualPivotQuicksortPlugins(plugins, parsingReason);
        if (supportsStubBasedPlugins) {
            registerAESPlugins(plugins);
            registerArraysSupportPlugins(plugins);
            registerPoly1305Plugin(plugins);
            registerIntegerPolynomialPlugins(plugins);
        }
    }

    private static void registerSharedIntrinsicsPlugins(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, new TypeSymbol(GuestAccess.get().lookupType(SharedIntrinsics.class)));
        r.register(new RequiredInlineOnlyInvocationPlugin("inIntrinsic") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                b.addPush(JavaKind.Boolean, ConstantNode.forBoolean(b.parsingIntrinsic()));
                return true;
            }
        });

        r.register(new RequiredInlineOnlyInvocationPlugin("dynamicAssert", boolean.class, String.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode condition, ValueNode message) {
                if (!b.parsingIntrinsic()) {
                    return false;
                }
                ResolvedJavaMethod dynamicAssertMethod = b.getMetaAccess().lookupJavaMethod(
                                ReflectionUtil.lookupMethod(ReplacementsUtil.class, "dynamicAssert", boolean.class, String.class));
                b.handleReplacedInvoke(InvokeKind.Static, dynamicAssertMethod, new ValueNode[]{condition, message}, true);
                return true;
            }
        });
    }

    private static void registerUninterruptibleUtilsPlugins(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, UninterruptibleUtils.Integer.class);
        r.register(new RequiredInlineOnlyInvocationPlugin("numberOfLeadingZeros", int.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode value) {
                b.addPush(JavaKind.Int, CountLeadingZerosNode.create(value));
                return true;
            }
        });

        r = new Registration(plugins, UninterruptibleUtils.Long.class);
        r.register(new RequiredInlineOnlyInvocationPlugin("countTrailingZeros", long.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode value) {
                b.addPush(JavaKind.Int, CountTrailingZerosNode.create(value));
                return true;
            }
        });
    }

    private static void registerGuestUnsignedMathPlugins(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, UnsignedMath.class);
        r.register(new StandardGraphBuilderPlugins.UnsignedMathPlugin(Condition.AE, "aboveOrEqual", int.class, int.class));
    }

    private static void registerArenaPlugins(InvocationPlugins plugins) {
        if (SharedArenaSupport.isAvailable()) {
            Registration r = new Registration(plugins, ArenaIntrinsics.class);
            r.register(new RequiredInlineOnlyInvocationPlugin("checkArenaValidInScope", MemorySessionImpl.class, Object.class, long.class) {
                @Override
                public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode session, ValueNode ptrOne, ValueNode ptrTwo) {
                    b.setIsParsingScopedMemoryMethod(session);
                    MemoryArenaValidInScopeNode result = new MemoryArenaValidInScopeNode(session,
                                    new FieldLocationIdentity(b.getMetaAccess().lookupJavaField(MemoryArenaValidInScopeNode.STATE_FIELD)));
                    b.addPush(JavaKind.Long, result);
                    result.addScopeAssociatedValue(ptrOne);
                    result.addScopeAssociatedValue(ptrTwo);
                    return true;
                }
            });
        }
    }

    private static void registerSerializationPlugins(ImageClassLoader loader, InvocationPlugins plugins, ParsingReason reason) {
        if (reason.duringAnalysis() && reason != ParsingReason.JITCompilation) {
            Registration serializationFilter = new Registration(plugins, ObjectInputFilter.Config.class);
            serializationFilter.register(new RequiredInvocationPlugin("createFilter", String.class) {
                @Override
                public boolean isDecorator() {
                    return true;
                }

                @Override
                public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode patternNode) {
                    String pattern = asConstantObject(b, String.class, patternNode);
                    if (pattern != null) {
                        b.add(ReachabilityCallbackNode.create(() -> parsePatternAndRegister(loader, pattern), reason));
                        return true;
                    }
                    return false;
                }
            });

            if (JVMCIReflectionUtil.bootModuleLayer().findModule("jdk.unsupported").isPresent()) {
                Registration customConstructor = new Registration(plugins, loader.findClassOrFail("sun.reflect.ReflectionFactory"));
                customConstructor.register(new RequiredInvocationPlugin("newConstructorForSerialization", Receiver.class, Class.class) {
                    @Override
                    public boolean isDecorator() {
                        return true;
                    }

                    @Override
                    public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode clazzNode) {
                        Class<?> clazz = asConstantObject(b, Class.class, clazzNode);
                        if (clazz != null) {
                            b.add(ReachabilityCallbackNode.create(() -> RuntimeSerialization.register(clazz), reason));
                            return true;
                        }
                        return false;
                    }
                });

                customConstructor.register(new RequiredInvocationPlugin("newConstructorForSerialization", Receiver.class, Class.class, Constructor.class) {
                    @Override
                    public boolean isDecorator() {
                        return true;
                    }

                    @Override
                    public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode clazzNode, ValueNode constructorNode) {
                        var clazz = asConstantObject(b, Class.class, clazzNode);
                        var constructor = asConstantObject(b, Constructor.class, constructorNode);
                        if (clazz != null && constructor != null) {
                            b.add(ReachabilityCallbackNode.create(() -> RuntimeSerialization.register(clazz), reason));
                            return true;
                        }
                        return false;
                    }
                });
            }
        }
    }

    public static <T> T asConstantObject(GraphBuilderContext b, Class<T> type, ValueNode node) {
        return StandardGraphBuilderPlugins.asConstantObject(b, type, node);
    }

    public static ResolvedJavaType asConstantType(GraphBuilderContext b, ValueNode node) {
        if (node instanceof ConstantNode constantNode && constantNode.getValue() instanceof JavaConstant javaConstant && javaConstant.isNonNull()) {
            return b.getConstantReflection().asJavaType(javaConstant);
        }
        return null;
    }

    public static int asConstantIntegerOrMinusOne(ValueNode node) {
        if (node instanceof ConstantNode constantNode && constantNode.getValue() instanceof JavaConstant javaConstant) {
            return javaConstant.asInt();
        }
        return -1;
    }

    private static boolean isLimitPattern(String pattern) {
        int eqNdx = pattern.indexOf('=');
        // not a limit pattern
        return eqNdx >= 0;
    }

    /**
     * Extract the target class name from the <code>pattern</code>. We support two formats:
     * <ul>
     * <li>A concrete class name (pattern doesn't end with .* or .**), e.g.:
     * <code>com.foo.Bar</code>. In this case we register the concrete class for
     * serialization/deserialization.</li>
     * <li>A concrete class name that ends with a <code>$$Lambda$*</code>. In this case, we register
     * all lambdas that originate in the methods of the target class for
     * serialization/deserialization.</li>
     * </ul>
     */
    private static void parsePatternAndRegister(ImageClassLoader loader, String pattern) {
        String[] patterns = pattern.split(";");
        for (String p : patterns) {
            int nameLen = p.length();
            if (nameLen == 0) {
                continue;
            }
            if (isLimitPattern(p)) {
                continue;
            }
            boolean negate = p.charAt(0) == '!';
            int poffset = negate ? 1 : 0;

            // isolate module name, if any
            int slash = p.indexOf('/', poffset);
            if (slash == poffset) {
                continue; // Module name is missing.
            }
            poffset = (slash >= 0) ? slash + 1 : poffset;

            if (p.endsWith("*")) {
                // Wildcard cases
                if (!(p.endsWith(".*") || p.endsWith(".**"))) {
                    // Pattern is a classname (possibly empty) with a trailing wildcard
                    final String className = p.substring(poffset, nameLen - 1);
                    if (!negate) {
                        if (className.endsWith(LambdaUtils.SERIALIZATION_TEST_LAMBDA_CLASS_SUBSTRING)) {
                            String lambdaHolderName = LambdaUtils.capturingClass(className);
                            // If the class cannot be loaded, there will be no registration
                            loader.findClass(lambdaHolderName).ifPresent(RuntimeSerialization::registerLambdaCapturingClass);
                        }
                    }
                }
            } else {
                String name = p.substring(poffset);
                if (name.isEmpty()) {
                    return;
                }
                // Pattern is a class name
                if (!negate) {
                    /* Support arrays of non-primitive types */
                    if (name.startsWith("[") && name.contains("[L") && !name.endsWith(";")) {
                        name += ";";
                    }
                    // If the class cannot be loaded, there will be no registration
                    loader.findClass(name).ifPresent(RuntimeSerialization::register);
                }
            }
        }
    }

    private static void registerSystemPlugins(InvocationPlugins plugins) {
        SubstrateSharedGraphBuilderPlugins.registerSystemPlugins(plugins);
    }

    private static void registerReflectionPlugins(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, "jdk.internal.reflect.Reflection");
        r.register(new RequiredInlineOnlyInvocationPlugin("getCallerClass") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                b.addPush(JavaKind.Object, new SubstrateReflectionGetCallerClassNode(MacroParams.of(b, targetMethod)));
                return true;
            }
        });
    }

    static final class ImageInfoPlugin extends RequiredInvocationPlugin {

        private final JavaConstant returnValue;

        ImageInfoPlugin(String name, JavaConstant returnValue) {
            super(name);
            this.returnValue = returnValue;
        }

        @Override
        public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
            b.push(JavaKind.Boolean, ConstantNode.forConstant(returnValue, b.getMetaAccess(), b.getGraph()));
            return true;
        }
    }

    /**
     * @see ImageInfo#inImageCode()
     * @see ImageInfo#inImageRuntimeCode()
     * @see ImageInfo#inImageBuildtimeCode()
     * @see NativeImageSupport#inBuildtimeCode()
     * @see NativeImageSupport#inRuntimeCode()
     * @see LibGraalSupport#inLibGraalRuntime()
     */
    private static void registerImageInfoPlugins(InvocationPlugins plugins) {
        Registration registration = new Registration(plugins, ImageInfo.class);
        registration.register(new ImageInfoPlugin("inImageCode", JavaConstant.TRUE));
        registration.register(new ImageInfoPlugin("inImageBuildtimeCode", JavaConstant.FALSE));
        registration.register(new ImageInfoPlugin("inImageRuntimeCode", JavaConstant.TRUE));

        registration = new Registration(plugins, NativeImageSupport.class);
        registration.register(new ImageInfoPlugin("inBuildtimeCode", JavaConstant.FALSE));
        registration.register(new ImageInfoPlugin("inRuntimeCode", JavaConstant.TRUE));

        if (!SubstrateOptions.LibGraalClassLoader.getValue().isEmpty()) {
            registration = new Registration(plugins, LibGraalSupport.class);
            registration.register(new ImageInfoPlugin("inLibGraalRuntime", JavaConstant.TRUE));
        }
    }

    private static void registerProxyPlugins(AnnotationSubstitutionProcessor annotationSubstitutions, InvocationPlugins plugins, ParsingReason reason) {
        if (StrictDynamicAccessInferenceFeature.isEnforced() && reason == ParsingReason.PointsToAnalysis) {
            return;
        }
        DynamicAccessInferenceLog inferenceLog = DynamicAccessInferenceLog.singletonOrNull();
        Registration proxyRegistration = new Registration(plugins, Proxy.class);
        registerProxyPlugin(proxyRegistration, annotationSubstitutions, reason, inferenceLog, "getProxyClass", ClassLoader.class, Class[].class);
        registerProxyPlugin(proxyRegistration, annotationSubstitutions, reason, inferenceLog, "newProxyInstance", ClassLoader.class, Class[].class, InvocationHandler.class);
    }

    private static void registerProxyPlugin(Registration proxyRegistration, AnnotationSubstitutionProcessor annotationSubstitutions, ParsingReason reason,
                    DynamicAccessInferenceLog inferenceLog, String name, Class<?>... parameterTypes) {
        proxyRegistration.register(new RequiredInvocationPlugin(name, parameterTypes) {
            @Override
            public boolean isDecorator() {
                return true;
            }

            @Override
            public boolean defaultHandler(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode... args) {
                Runnable proxyRegistrationRunnable = interceptProxyInterfaces(b, targetMethod, annotationSubstitutions, args[1]);
                if (proxyRegistrationRunnable != null) {
                    Class<?> callerClass = OriginalClassProvider.getJavaClass(b.getMethod().getDeclaringClass());
                    boolean callerInScope = MissingRegistrationSupport.singleton().reportMissingRegistrationErrors(callerClass);
                    if (callerInScope && reason.duringAnalysis() && reason != ParsingReason.JITCompilation) {
                        b.add(ReachabilityCallbackNode.create(proxyRegistrationRunnable, reason));
                        if (inferenceLog != null) {
                            Object ignore = DynamicAccessInferenceLog.ignoreArgument();
                            Class<?>[] interfaces = extractClassArray(b, annotationSubstitutions, args[1]);
                            Object[] logArguments = targetMethod.getParameters().length == 3
                                            ? new Object[]{ignore, interfaces, ignore}
                                            : new Object[]{ignore, interfaces};
                            inferenceLog.logRegistration(b, reason, targetMethod, null, logArguments);
                        }
                        return true;
                    }

                    proxyRegistrationRunnable.run();
                    return false;
                }
                return false;
            }
        });
    }

    /**
     * Try to intercept proxy interfaces passed in as literal constants, and register the interfaces
     * in the {@link DynamicProxyRegistry}.
     */
    private static Runnable interceptProxyInterfaces(GraphBuilderContext b, ResolvedJavaMethod targetMethod, AnnotationSubstitutionProcessor annotationSubstitutions, ValueNode interfacesNode) {
        Class<?>[] interfaces = extractClassArray(b, annotationSubstitutions, interfacesNode);
        if (interfaces != null) {
            var caller = b.getGraph().method();

            return () -> {
                /* The interfaces array can be empty. The java.lang.reflect.Proxy API allows it. */
                RuntimeProxyCreation.register(interfaces);
                if (Options.DynamicProxyTracing.getValue()) {
                    System.out.println("Successfully determined constant value for interfaces argument of call to " + targetMethod.format("%H.%n(%p)") +
                                    " reached from " + caller.format("%H.%n(%p)") + ". " + "Registered proxy class for " + Arrays.toString(interfaces) + ".");
                }
            };
        }
        if (Options.DynamicProxyTracing.getValue() && !b.parsingIntrinsic()) {
            System.out.println("Could not determine constant value for interfaces argument of call to " + targetMethod.format("%H.%n(%p)") +
                            " reached from " + b.getGraph().method().format("%H.%n(%p)") + ".");
        }
        return null;
    }

    /**
     * Try to extract a Class array from a ValueNode. It does not guarantee that the array content
     * will not change.
     */
    static Class<?>[] extractClassArray(GraphBuilderContext b, AnnotationSubstitutionProcessor annotationSubstitutions, ValueNode arrayNode) {
        Class<?>[] classes = extractClassArray(b, annotationSubstitutions, arrayNode, false);
        /*
         * If any of the element is null just bailout, this is probably a situation where the array
         * will be filled in later and we don't track that.
         */
        return classes == null ? null : Stream.of(classes).allMatch(Objects::nonNull) ? classes : null;
    }

    /**
     * Try to extract a Class array from a ValueNode. There are two situations:
     * <p>
     * 1. The node is a ConstantNode. Then we get its initial value. However, since Java doesn't
     * have immutable arrays this method cannot guarantee that the array content will not change.
     * Therefore, if <code>exact</code> is set to true we return null.
     * <p>
     * 2. The node is a NewArrayNode. Then we track the stores in the array as long as all are
     * constants and there is no control flow split. If the content of the array cannot be
     * determined a null value is returned.
     */
    static Class<?>[] extractClassArray(GraphBuilderContext b, AnnotationSubstitutionProcessor annotationSubstitutions, ValueNode arrayNode, boolean exact) {
        /* Use the original value in case we are in a deopt target method. */
        ValueNode originalArrayNode = getDeoptProxyOriginalValue(arrayNode);
        if (originalArrayNode.isJavaConstant() && !exact) {
            /*
             * The array is a constant, however that doesn't make the array immutable, i.e., its
             * elements can still be changed. We assume that will not happen.
             */
            return b.getSnippetReflection().asObject(Class[].class, originalArrayNode.asJavaConstant());

        } else if (originalArrayNode instanceof AllocatedObjectNode allocatedObjectNode && StampTool.isAlwaysArray(originalArrayNode)) {
            if (!allocatedObjectNode.getVirtualObject().type().equals(b.getMetaAccess().lookupJavaType(Class[].class))) {
                /* Not allocating a Class[] array. */
                return null;
            }
            CommitAllocationNode commitAllocationNode = allocatedObjectNode.getCommit();
            if (skipNonInterferingNodes(commitAllocationNode.next()) != null) {
                /* Nodes after the array materialization could interfere with the array. */
                return null;
            }

            int objectStartIndex = 0;
            for (VirtualObjectNode virtualObject : commitAllocationNode.getVirtualObjects()) {
                if (virtualObject == allocatedObjectNode.getVirtualObject()) {
                    /* We found the begin of the object we were looking for. */
                    assert virtualObject instanceof VirtualArrayNode : virtualObject;

                    Class<?>[] result = new Class<?>[virtualObject.entryCount()];
                    for (int i = 0; i < result.length; i++) {
                        JavaConstant valueConstant = commitAllocationNode.getValues().get(objectStartIndex + i).asJavaConstant();
                        if (!storeClassArrayConstant(b, result, i, valueConstant, annotationSubstitutions)) {
                            return null;
                        }
                    }
                    return result;
                }
                objectStartIndex += virtualObject.entryCount();
            }
            throw VMError.shouldNotReachHere("Must have found the virtual object");

        } else if (originalArrayNode instanceof NewArrayNode newArray) {
            /*
             * Find the elements written to the array. If the array length is a constant, all
             * written elements are constants and all array elements are filled then return the
             * array elements.
             */
            if (!newArray.elementType().equals(b.getMetaAccess().lookupJavaType(Class.class))) {
                /* Not allocating a Class[] array. */
                return null;
            }
            ValueNode newArrayLengthNode = newArray.length();
            if (!newArrayLengthNode.isJavaConstant()) {
                /*
                 * If the array size is not a constant we bail out early since we cannot check that
                 * all array elements are filled.
                 */
                return null;
            }
            assert newArrayLengthNode.asJavaConstant().getJavaKind() == JavaKind.Int;
            int newArrayLength = newArrayLengthNode.asJavaConstant().asInt();

            /*
             * Walk down the control flow successor as long as we find StoreIndexedNode. Those are
             * values written in the array.
             */
            Class<?>[] result = new Class<?>[newArrayLength];
            FixedNode successor = unwrapNode(newArray.next());
            while (successor instanceof StoreIndexedNode store) {
                if (getDeoptProxyOriginalValue(store.array()).equals(newArray)) {
                    if (!store.index().isJavaConstant()) {
                        return null;
                    }
                    int index = store.index().asJavaConstant().asInt();
                    JavaConstant valueConstant = store.value().asJavaConstant();
                    if (!storeClassArrayConstant(b, result, index, valueConstant, annotationSubstitutions)) {
                        return null;
                    }
                }
                successor = unwrapNode(store.next());
            }

            if (successor != null && exact) {
                /* Nodes after the array store could interfere with the array. */
                return null;
            }
            return result;
        }
        return null;
    }

    private static boolean storeClassArrayConstant(GraphBuilderContext b, Class<?>[] result, int index, JavaConstant valueConstant, AnnotationSubstitutionProcessor annotationSubstitutions) {
        if (valueConstant == null || valueConstant.getJavaKind() != JavaKind.Object) {
            return false;
        }
        if (valueConstant.isNull()) {
            result[index] = null;
        } else {
            Class<?> clazz = b.getSnippetReflection().asObject(Class.class, valueConstant);
            if (clazz == null) {
                return false;
            }
            /*
             * It is possible that the returned class is a substitution class, e.g., DynamicHub
             * returned for a Class.class constant. Get the target class of the substitution class.
             */
            result[index] = annotationSubstitutions == null ? clazz
                            : OriginalClassProvider.getJavaClass(annotationSubstitutions.getTargetType(GuestAccess.get().lookupType(clazz)));
        }
        return true;
    }

    /**
     * The graph decoding used for inlining before static analysis creates unnecessary block
     * {@link BeginNode}s. Similarly, {@link FullInfopointNode}s are inserted for debugging. We can
     * just ignore them.
     */
    private static FixedNode skipNonInterferingNodes(FixedNode node) {
        FixedNode cur = node;
        while (cur instanceof AbstractBeginNode || cur instanceof FullInfopointNode || cur instanceof AbstractAnalysisMetadataTrackingNode) {
            cur = ((FixedWithNextNode) cur).next();
        }
        return cur;
    }

    private static ValueNode getDeoptProxyOriginalValue(ValueNode node) {
        ValueNode original = node;
        while (original instanceof DeoptProxyNode) {
            original = ((DeoptProxyNode) original).getOriginalNode();
        }
        return original;
    }

    /**
     * Ignore nodes in the control flow graph that are not important for the Class[] elements
     * analysis.
     */
    private static FixedNode unwrapNode(FixedNode node) {
        FixedNode successor = node;
        while (true) {
            if (successor instanceof EnsureClassInitializedNode) {
                successor = ((EnsureClassInitializedNode) successor).next();
            } else if (successor instanceof FullInfopointNode) {
                successor = ((FullInfopointNode) successor).next();
            } else if (successor instanceof DeoptEntryNode) {
                assert SubstrateCompilationDirectives.isDeoptTarget(successor.graph().method());
                successor = ((DeoptEntryNode) successor).next();
            } else if (successor instanceof AbstractBeginNode) {
                /* Useless block begins can occur during parsing or graph decoding. */
                successor = ((AbstractBeginNode) successor).next();
            } else if (successor instanceof AbstractAnalysisMetadataTrackingNode) {
                successor = ((AbstractAnalysisMetadataTrackingNode) successor).next();
            } else {
                return successor;
            }
        }
    }

    private static void registerAtomicUpdaterPlugins(InvocationPlugins plugins) {
        Registration referenceUpdaterRegistration = new Registration(plugins, AtomicReferenceFieldUpdater.class);
        referenceUpdaterRegistration.register(new RequiredInvocationPlugin("newUpdater", Class.class, Class.class, String.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode tclassNode, ValueNode vclassNode, ValueNode fieldNameNode) {
                interceptUpdaterInvoke(b, tclassNode, fieldNameNode);
                /* Always return false; the call is not replaced. */
                return false;
            }
        });

        Registration integerUpdaterRegistration = new Registration(plugins, AtomicIntegerFieldUpdater.class);
        integerUpdaterRegistration.register(new RequiredInvocationPlugin("newUpdater", Class.class, String.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode tclassNode, ValueNode fieldNameNode) {
                interceptUpdaterInvoke(b, tclassNode, fieldNameNode);
                /* Always return false; the call is not replaced. */
                return false;
            }
        });

        Registration longUpdaterRegistration = new Registration(plugins, AtomicLongFieldUpdater.class);
        longUpdaterRegistration.register(new RequiredInvocationPlugin("newUpdater", Class.class, String.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode tclassNode, ValueNode fieldNameNode) {
                interceptUpdaterInvoke(b, tclassNode, fieldNameNode);
                /* Always return false; the call is not replaced. */
                return false;
            }
        });
    }

    /**
     * Intercept the invoke to newUpdater. If the holder class and field name are constant register
     * them for reflection/unsafe access.
     */
    private static void interceptUpdaterInvoke(GraphBuilderContext b, ValueNode tclassNode, ValueNode fieldNameNode) {
        ResolvedJavaType type = asConstantType(b, tclassNode);
        String fieldName = asConstantObject(b, String.class, fieldNameNode);
        if (type != null && fieldName != null) {
            try {
                ResolvedJavaField field = JVMCIReflectionUtil.getUniqueDeclaredField(type, fieldName);
                /*
                 * Register the holder class and the field for reflection. This also registers the
                 * field for unsafe access.
                 */
                JVMCIRuntimeReflection.register(type);
                JVMCIRuntimeReflection.register(field);
            } catch (NoSuchFieldError e) {
                /*
                 * Ignore the exception. If the field does not exist, there will be an error at run
                 * time. That is then the same behavior as on HotSpot. The allocation of the
                 * AtomicReferenceFieldUpdater could be in a never-executed path, in which case, if
                 * we threw the exception during image building, we would wrongly prohibit image
                 * generation.
                 */
            }
        }
    }

    private static void registerObjectPlugins(InvocationPlugins plugins) {
        SubstrateSharedGraphBuilderPlugins.registerObjectPlugins(plugins);
    }

    private static void registerUnsafePlugins(InvocationPlugins plugins) {
        registerUnsafePlugins(new Registration(plugins, "sun.misc.Unsafe"), true);
        Registration r = new Registration(plugins, "jdk.internal.misc.Unsafe");
        registerUnsafePlugins(r, false);

        r.register(new RequiredInvocationPlugin("objectFieldOffset", Receiver.class, Class.class, String.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode classNode, ValueNode nameNode) {
                ResolvedJavaType type = asConstantType(b, classNode);
                String fieldName = asConstantObject(b, String.class, nameNode);
                if (type != null && fieldName != null) {
                    ResolvedJavaField targetField = JVMCIReflectionUtil.getUniqueDeclaredField(false, type, fieldName);
                    if (targetField != null) {
                        return processFieldOffset(b, receiver, false, targetField);
                    }
                }
                /* A NullPointerException will be thrown at run time for this call. */
                return false;
            }
        });
        // We intrinsify allocateUninitializedArray instead of the
        // HotSpotIntrinsicCandidate-annotated method allocateUninitializedArray0, because when
        // intrinsifying the latter, the Class argument is never a compile-time constant without
        // method inlining, while allocateUninitializedArray is too large and not inlined before
        // static analysis.
        r.register(new AllocateUninitializedArrayPlugin("allocateUninitializedArray", true));
    }

    private static void registerUnsafePlugins(Registration r, boolean isSunMiscUnsafe) {
        r.register(new RequiredInvocationPlugin("staticFieldOffset", Receiver.class, Field.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode fieldNode) {
                Field targetField = asConstantObject(b, Field.class, fieldNode);
                if (targetField != null) {
                    ResolvedJavaField resolvedJavaField = b.getMetaAccess().lookupJavaField(targetField);
                    return processFieldOffset(b, receiver, isSunMiscUnsafe, resolvedJavaField);
                }
                /* A NullPointerException will be thrown at run time for this call. */
                return false;
            }
        });
        r.register(new RequiredInvocationPlugin("staticFieldBase", Receiver.class, Field.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode fieldNode) {
                Field targetField = asConstantObject(b, Field.class, fieldNode);
                if (targetField != null) {
                    return processStaticFieldBase(b, receiver, targetField, isSunMiscUnsafe);
                }
                return false;

            }
        });
        r.register(new RequiredInvocationPlugin("objectFieldOffset", Receiver.class, Field.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode fieldNode) {
                Field targetField = asConstantObject(b, Field.class, fieldNode);
                if (targetField == null) {
                    /* The field is either null or unknown at build time. */
                    return false;
                }
                if (Modifier.isStatic(targetField.getModifiers())) {
                    /* Let objectFieldOffset(Field) reject the static field. */
                    return false;
                }
                ResolvedJavaField resolvedJavaField = b.getMetaAccess().lookupJavaField(targetField);
                return processFieldOffset(b, receiver, isSunMiscUnsafe, resolvedJavaField);
            }
        });
        SubstrateSharedGraphBuilderPlugins.registerUnsafeAllocateInstancePlugin(r);
    }

    private static boolean processFieldOffset(GraphBuilderContext b, Receiver receiver, boolean isSunMiscUnsafe, ResolvedJavaField resolvedJavaField) {
        if (!isValidField(resolvedJavaField, isSunMiscUnsafe)) {
            return false;
        }

        /* Emits a null-check for the otherwise unused receiver. */
        receiver.get(true);
        /*
         * The static analysis registers the field for unsafe access if the node remains in the
         * graph until then.
         */
        b.addPush(JavaKind.Long, FieldOffsetNode.create(JavaKind.Long, resolvedJavaField));
        return true;
    }

    private static boolean isValidField(ResolvedJavaField targetField, boolean isSunMiscUnsafe) {
        /*
         * sun.misc.Unsafe performs a few more checks than jdk.internal.misc.Unsafe to explicitly
         * disallow hidden classes and records.
         */
        return !isSunMiscUnsafe || (!targetField.getDeclaringClass().isRecord() && !targetField.getDeclaringClass().isHidden());
    }

    private static boolean processStaticFieldBase(GraphBuilderContext b, Receiver receiver, Field targetField, boolean isSunMiscUnsafe) {
        if (targetField == null) {
            /* A NullPointerException will be thrown at run time for this call. */
            return false;
        }
        ResolvedJavaField resolvedJavaField = b.getMetaAccess().lookupJavaField(targetField);
        if (!isValidField(resolvedJavaField, isSunMiscUnsafe)) {
            return false;
        }

        /* Emits a null-check for the otherwise unused receiver. */
        receiver.get(true);
        b.addPush(JavaKind.Object, StaticFieldsSupport.createStaticFieldBaseNode(resolvedJavaField));
        return true;
    }

    private static void registerArrayPlugins(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, Array.class).setAllowOverwrite(true);
        r.register(new RequiredInvocationPlugin("newInstance", Class.class, int[].class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode clazzNode, ValueNode dimensionsNode) {
                /*
                 * There is no Graal node for dynamic multi array allocation, and it is also not
                 * necessary for performance reasons. But when the arguments are constant, we can
                 * register the array types as instantiated so that the allocation succeeds at run
                 * time without manual registration.
                 */
                Class<?> clazz = asConstantObject(b, Class.class, clazzNode);
                int dimensionCount = asConstantIntegerOrMinusOne(GraphUtil.arrayLength(dimensionsNode, ArrayLengthProvider.FindLengthMode.SEARCH_ONLY, b.getConstantReflection()));
                /* void.class has no corresponding array type, so leave it to the regular method implementation. */
                if (clazz != null && clazz != void.class && dimensionCount > 0) {
                    AnalysisType type = (AnalysisType) b.getMetaAccess().lookupJavaType(clazz);
                    for (int i = 0; i < dimensionCount && type.getArrayDimension() < 255; i++) {
                        type = type.getArrayClass();
                        type.registerAsInstantiated(AbstractAnalysisEngine.sourcePosition(clazzNode));
                    }
                }
                return false;
            }
        });
    }

    private static void registerKnownIntrinsicsPlugins(InvocationPlugins plugins) {
        registerPiCastNonNullPlugin(plugins);
        Registration r = new Registration(plugins, KnownIntrinsics.class);
        r.register(new RequiredInvocationPlugin("heapBase") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                b.addPush(JavaKind.Object, ReadReservedRegister.createReadHeapBaseNode(b.getGraph()));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("codeBase") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                b.addPush(JavaKind.Object, ReadReservedRegister.createReadCodeBaseNode(b.getGraph()));
                return true;
            }
        });
        r.register(new RequiredInlineOnlyInvocationPlugin("readArrayLikeLength", Object.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode object) {
                return ArrayLengthNode.intrinsify(b, object);
            }
        });
        r.register(new RequiredInlineOnlyInvocationPlugin("ensureClassInitialized", Class.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode clazz) {
                return EnsureClassInitializedNode.intrinsify(b, clazz);
            }
        });
        r.register(new RequiredInvocationPlugin("readHub", Object.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode object) {
                ValueNode nonNullObject = b.nullCheckedValue(object);
                b.addPush(JavaKind.Object, new LoadHubNode(b.getStampProvider(), nonNullObject));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("nonNullPointer", Pointer.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode object) {
                b.addPush(JavaKind.Object, new PiNode(object, nonZeroWord()));
                return true;
            }
        });

        r.register(new RequiredInvocationPlugin("readStackPointer") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                b.addPush(JavaKind.Object, ReadReservedRegister.createReadStackPointerNode(b.getGraph()));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("readCallerStackPointer") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                checkNeverInline(b);
                b.addPush(JavaKind.Object, new ReadCallerStackPointerNode());
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("readReturnAddress") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                checkNeverInline(b);
                b.addPush(JavaKind.Object, new ReadReturnAddressNode());
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("farReturn", Object.class, Pointer.class, CodePointer.class, boolean.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode result, ValueNode sp, ValueNode ip,
                            ValueNode fromMethodWithCalleeSavedRegisters) {

                if (!fromMethodWithCalleeSavedRegisters.isConstant()) {
                    throw b.bailout("parameter fromMethodWithCalleeSavedRegisters is not a compile time constant for call to " +
                                    targetMethod.format("%H.%n(%p)") + " in " + b.getMethod().asStackTraceElement(b.bci()));
                }
                b.add(new FarReturnNode(result, sp, ip, fromMethodWithCalleeSavedRegisters.asJavaConstant().asInt() != 0));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("testDeoptimize") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                if (!SubstrateCompilationDirectives.isDeoptTarget(b.getMethod())) {
                    b.add(new TestDeoptimizeNode());
                }
                return true;
            }
        });

        r.register(new RequiredInvocationPlugin("isDeoptimizationTarget") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                b.addPush(JavaKind.Boolean, ConstantNode.forBoolean(SubstrateCompilationDirectives.isDeoptTarget(b.getGraph().method())));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("unvalidatedAllocateInstance", Class.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode clazz) {
                ValueNode clazzNonNull = b.nullCheckedValue(clazz, DeoptimizationAction.None);
                if (b.currentBlockCatchesOOME()) {
                    b.addPush(JavaKind.Object, new DynamicNewInstanceWithExceptionNode(clazzNonNull, true));
                } else {
                    b.addPush(JavaKind.Object, new DynamicNewInstanceNode(clazzNonNull, true));
                }
                return true;
            }
        });
        r.register(StandardGraphBuilderPlugins.newArrayPlugin("unvalidatedNewArray"));
        r.register(new RequiredInvocationPlugin("pause") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                b.add(new PauseNode());
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("writeCurrentVMThread", IsolateThread.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode thread) {
                b.add(new WriteCurrentVMThreadNode(thread));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("synchronizeCode") {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver) {
                b.add(new CodeSynchronizationNode());
                return true;
            }
        });

        registerCastExact(r);
    }

    /** Registers the invocation plugin for {@link KnownIntrinsics#piCastNonNull}. */
    private static void registerPiCastNonNullPlugin(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, KnownIntrinsics.class);
        r.register(new RequiredInvocationPlugin("piCastNonNull", Object.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode value) {
                b.addPush(JavaKind.Object, PiNode.create(value, (ValueNode) null));
                return true;
            }
        });
    }

    private static void registerDynamicHubUtilsPlugins(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, DynamicHubUtils.class);
        r.register(new RequiredInvocationPlugin("asInterpreterType", DynamicHubProvider.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode value) {
                var type = TypeReference.createTrustedWithoutAssumptions(b.getMetaAccess().lookupJavaType(ResolvedJavaType.class));
                b.addPush(JavaKind.Object, PiNode.create(value, StampFactory.object(type)));
                return true;
            }
        });
    }

    /** Registers the guest-facing memory-barrier intrinsics. */
    private static void registerMemoryBarriersPlugins(InvocationPlugins plugins) {
        assert verifyEnumMapping(FenceKind.class, GuestAccess.get().lookupType(BarrierKind.class));
        Registration r = new Registration(plugins, MemoryBarriers.class);
        r.register(new RequiredInvocationPlugin("memoryBarrier", BarrierKind.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode kindNode) {
                if (!kindNode.isConstant()) {
                    throw b.bailout("parameter kind is not a compile time constant for call to " + targetMethod.format("%H.%n(%p)") + " in " +
                                    b.getMethod().asStackTraceElement(b.bci()));
                }
                JavaConstant kindConstant = kindNode.asJavaConstant();
                if (kindConstant.isNull()) {
                    throw b.bailout("parameter kind is null for call to " + targetMethod.format("%H.%n(%p)") + " in " +
                                    b.getMethod().asStackTraceElement(b.bci()));
                }
                FenceKind fenceKind;
                try {
                    fenceKind = asBuilderEnum(b, kindConstant, FenceKind.class);
                } catch (IllegalArgumentException ex) {
                    throw b.bailout("parameter kind is invalid for call to " + targetMethod.format("%H.%n(%p)") + " in " +
                                    b.getMethod().asStackTraceElement(b.bci()) + ": " + ex.getMessage());
                }
                b.add(new MembarNode(fenceKind));
                return true;
            }
        });
        r.register(new RequiredInlineOnlyInvocationPlugin("finalFieldBarrier", Object.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode object) {
                b.add(new FinalFieldBarrierNode(object));
                return true;
            }
        });
    }

    /**
     * Converts {@code guestValue} to an instance of {@code builderEnum}. Although the
     * constant semantically represents a guest enum value, its representation belongs to the
     * current {@link GraphBuilderContext} provider stack. It must therefore be inspected through
     * that context rather than through {@link GuestAccess}.
     */
    private static <B extends Enum<B>> B asBuilderEnum(GraphBuilderContext b, JavaConstant guestValue, Class<B> builderEnum) {
        ResolvedJavaType enumType = b.getMetaAccess().lookupJavaType(guestValue);
        if (!enumType.isEnum()) {
            throw new IllegalArgumentException("Guest value does not represent enum " + builderEnum);
        }
        ResolvedJavaField nameField = JVMCIReflectionUtil.getUniqueDeclaredField(enumType.getSuperclass(), "name");
        JavaConstant nameConstant = b.getConstantReflection().readFieldValue(nameField, guestValue);
        if (nameConstant == null) {
            throw new IllegalArgumentException("Cannot read the name of guest enum " + enumType.toJavaName());
        }
        String name = b.getSnippetReflection().asObject(String.class, nameConstant);
        if (name == null) {
            throw new IllegalArgumentException("Cannot convert the name of guest enum " + enumType.toJavaName());
        }
        return Enum.valueOf(builderEnum, name);
    }

    /**
     * Verifies that every constant in {@code guestEnum} has an exact-name counterpart in
     * {@code builderEnum}. Values and names from {@code guestEnum} are obtained exclusively through
     * JVMCI.
     */
    private static <B extends Enum<B>> boolean verifyEnumMapping(Class<B> builderEnum, ResolvedJavaType guestEnum) {
        assert guestEnum.isEnum() : "Guest type is not an enum: " + guestEnum.toJavaName();
        GuestAccess access = GuestAccess.get();
        ResolvedJavaMethod valuesMethod = access.lookupMethod(guestEnum, "values");
        assert valuesMethod != null : "Cannot find values() for guest enum " + guestEnum.toJavaName();
        ResolvedJavaMethod nameMethod = access.elements.java_lang_Enum_name;
        JavaConstant guestValues = access.invokeStatic(valuesMethod);
        var constantReflection = access.getProviders().getConstantReflection();
        Integer length = constantReflection.readArrayLength(guestValues);
        assert length != null : "Cannot read constants of guest enum " + guestEnum.toJavaName();
        for (int i = 0; i < length; i++) {
            JavaConstant guestValue = constantReflection.readArrayElement(guestValues, i);
            assert guestValue != null : "Cannot read constant " + i + " of guest enum " + guestEnum.toJavaName();
            String name = access.asHostString(access.invoke(nameMethod, guestValue));
            try {
                Enum.valueOf(builderEnum, name);
            } catch (IllegalArgumentException ex) {
                assert false : "Guest enum " + guestEnum.toJavaName() + " constant " + name + " has no counterpart in builder enum " + builderEnum.getName();
            }
        }
        return true;
    }

    public static void registerCastExact(Registration r) {
        r.register(new RequiredInvocationPlugin("castExact", Object.class, Class.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode object, ValueNode javaClass) {
                ValueNode nullCheckedClass = b.nullCheckedValue(javaClass);
                LogicNode condition = b.append(InstanceOfDynamicNode.create(b.getAssumptions(), b.getConstantReflection(), nullCheckedClass, object, true, true));
                AbstractBeginNode guard = b.emitBytecodeExceptionCheck(condition, true, BytecodeExceptionNode.BytecodeExceptionKind.CLASS_CAST, object, nullCheckedClass);
                if (guard != null) {
                    b.addPush(JavaKind.Object, DynamicPiNode.create(b.getAssumptions(), b.getConstantReflection(), object, guard, nullCheckedClass, true, true));
                } else {
                    b.addPush(JavaKind.Object, object);
                }
                return true;
            }
        });
    }

    private static void checkNeverInline(GraphBuilderContext b) {
        if (!GuestAnnotationAccess.isAnnotationPresent(b.getMethod(), NeverInline.class)) {
            throw VMError.shouldNotReachHere("Accessing the stack pointer or instruction pointer of the caller frame is only safe and deterministic if the method is not inlined. " +
                            "Therefore, the method " + b.getMethod().format("%H.%n(%p)") + " must be annotated with @" + NeverInline.class.getSimpleName());
        }
    }

    private static IntegerStamp nonZeroWord() {
        return StampFactory.forUnsignedInteger(64, 1, 0xffffffffffffffffL);
    }

    private static void registerStackValuePlugins(InvocationPlugins plugins) {
        registerStackValuePlugins(new Registration(plugins, StackValue.class), true);
        Registration unsafeStackValue = new Registration(plugins, UnsafeStackValue.class);
        registerStackValuePlugins(unsafeStackValue, false);
        unsafeStackValue.register(new RequiredInvocationPlugin("getShared", int.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode sizeNode) {
                long size = longValue(b, targetMethod, sizeNode, "size");
                b.addPush(JavaKind.Object, StackValueNode.createShared(1, size, b, false));
                return true;
            }
        });

        Registration unsafeLateStackValue = new Registration(plugins, UnsafeLateStackValue.class);
        unsafeLateStackValue.register(new RequiredInvocationPlugin("get", int.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode sizeNode) {
                b.addPush(JavaKind.Object, LateStackValueNode.create(sizeNode, b.getGraph().method(), b.bci(), false));
                return true;
            }
        });
    }

    private static void registerStackValuePlugins(Registration r, boolean disallowVirtualThread) {
        r.register(new RequiredInvocationPlugin("get", int.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode sizeNode) {
                long size = longValue(b, targetMethod, sizeNode, "size");
                b.addPush(JavaKind.Object, StackValueNode.create(1, size, b, disallowVirtualThread));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("get", Class.class) {
            @SuppressWarnings("unchecked")
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode classNode) {
                Class<? extends PointerBase> clazz = constantObjectParameter(b, targetMethod, 0, Class.class, classNode);
                int size = SizeOf.get(clazz);
                b.addPush(JavaKind.Object, StackValueNode.create(1, size, b, disallowVirtualThread));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("get", int.class, int.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode numElementsNode, ValueNode elementSizeNode) {
                long numElements = longValue(b, targetMethod, numElementsNode, "numElements");
                long elementSize = longValue(b, targetMethod, elementSizeNode, "elementSize");
                b.addPush(JavaKind.Object, StackValueNode.create(numElements, elementSize, b, disallowVirtualThread));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("get", int.class, Class.class) {
            @SuppressWarnings("unchecked")
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode numElementsNode, ValueNode classNode) {
                long numElements = longValue(b, targetMethod, numElementsNode, "numElements");
                Class<? extends PointerBase> clazz = constantObjectParameter(b, targetMethod, 0, Class.class, classNode);
                int size = SizeOf.get(clazz);
                b.addPush(JavaKind.Object, StackValueNode.create(numElements, size, b, disallowVirtualThread));
                return true;
            }
        });
    }

    private static void registerClassPlugins(InvocationPlugins plugins) {
        SymbolEncoder encoder = SymbolEncoder.singleton();
        SubstrateSharedGraphBuilderPlugins.registerClassPlugins(plugins, encoder::encodeClass, SubstrateGraphBuilderPlugins::hostedDesiredAssertionStatus);
    }

    /// Gets a hosted assertion status only when the class status is fixed during image building.
    private static Boolean hostedDesiredAssertionStatus(Object clazzOrHub) {
        Class<?> clazz;
        if (clazzOrHub instanceof Class<?> javaClass) {
            clazz = javaClass;
        } else if (clazzOrHub instanceof DynamicHub hub) {
            clazz = hub.getHostedJavaClass();
        } else {
            return null;
        }
        if (clazz == null) {
            return null;
        }
        ResolvedJavaType type = GuestAccess.get().lookupType(clazz);
        return ClassInitializationSupport.singleton().shouldFoldAssertionStatus(type) ? AssertionsSupport.singleton().desiredAssertionStatus(type) : null;
    }

    protected static long longValue(GraphBuilderContext b, ResolvedJavaMethod targetMethod, ValueNode node, String name) {
        if (!node.isConstant()) {
            throw b.bailout("parameter " + name + " is not a compile time constant for call to " + targetMethod.format("%H.%n(%p)") + " in " + b.getMethod().asStackTraceElement(b.bci()));
        }
        return node.asJavaConstant().asLong();
    }

    private static void registerVMConfigurationPlugins(InvocationPlugins plugins) {
        // captured values to reduce the number of dynamic singleton lookups
        boolean imageLayer = ImageLayerBuildingSupport.buildingImageLayer();
        boolean sharedLayer = ImageLayerBuildingSupport.buildingSharedLayer();
        boolean extensionLayer = ImageLayerBuildingSupport.buildingExtensionLayer();
        LayeredImageSingletonSupport layeredSingletonSupport = LayeredImageSingletonSupport.singleton();

        // GR-83041: Resolve guest-owned singletons in the guest registry for both contains and lookup.
        // These plugins run in the builder, whose registry is separate in isolated builds.
        Registration r = new Registration(plugins, ImageSingletons.class);
        r.register(new RequiredInvocationPlugin("contains", Class.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode classNode) {
                Class<?> key = constantObjectParameter(b, targetMethod, 0, Class.class, classNode);
                boolean present = ImageSingletons.contains(key);
                var installationKind = getLayeredInstallationKind(key, present, imageLayer, layeredSingletonSupport);

                if (sharedLayer && installationKind == SingletonLayeredInstallationKind.APP_LAYER_ONLY) {
                    /*
                     * Emit a runtime check against the application-layer singleton table.
                     * Creating the node also reserves the singleton slot for the application layer.
                     */
                    b.addPush(JavaKind.Boolean, AccessImageSingletonFactory.containsApplicationOnlyImageSingleton(key));
                    return true;
                }

                if (!present) {
                    if (installationKind == SingletonLayeredInstallationKind.MULTI_LAYER) {
                        /*
                         * The array representation of a MultiLayeredImageSingleton will only be
                         * created in the final layer. However, we assume they exist in all
                         * layers. If lookup/getAllLayers is called on this key, then our
                         * infrastructure will ensure it is either created in the application
                         * layer or produce a buildtime error.
                         */
                        present = true;
                    } else if (extensionLayer && installationKind == SingletonLayeredInstallationKind.INITIAL_LAYER_ONLY) {
                        /*
                         * Initial layer only image singletons are installed in the initial
                         * layer, but can be accessed from all extension layers.
                         */
                        present = true;
                    }
                }
                b.addPush(JavaKind.Boolean, ConstantNode.forBoolean(present));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("lookup", Class.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode classNode) {
                Class<?> key = constantObjectParameter(b, targetMethod, 0, Class.class, classNode);
                boolean present = ImageSingletons.contains(key);
                var installationKind = getLayeredInstallationKind(key, present, imageLayer, layeredSingletonSupport);

                if (sharedLayer && installationKind == SingletonLayeredInstallationKind.APP_LAYER_ONLY) {
                    /* See the corresponding ImageSingletons.contains plugin above. */
                    b.addPush(JavaKind.Object, AccessImageSingletonFactory.loadApplicationOnlyImageSingleton(key, b.getMetaAccess()));
                    return true;
                }
                if (!present && extensionLayer && installationKind == SingletonLayeredInstallationKind.INITIAL_LAYER_ONLY) {
                    /*
                     * This singleton is only installed in the initial layer heap. When
                     * allowed, all other layers lookups refer to this singleton.
                     */
                    var loader = HostedImageLayerBuildingSupport.singleton().getSingletonLoader();
                    JavaConstant initialSingleton = loader.loadInitialLayerOnlyImageSingleton(key);
                    b.addPush(JavaKind.Object, ConstantNode.forConstant(initialSingleton, b.getMetaAccess(), b.getGraph()));
                    return true;
                }

                Object singleton = layeredSingletonSupport.lookup(key, true, false);
                b.addPush(JavaKind.Object, ConstantNode.forConstant(b.getSnippetReflection().forObject(singleton), b.getMetaAccess()));
                return true;
            }
        });
    }

    /** Resolves the layered handling needed for an ImageSingletons access. */
    private static SingletonLayeredInstallationKind getLayeredInstallationKind(Class<?> key, boolean present, boolean imageLayer, LayeredImageSingletonSupport singletonSupport) {
        if (!imageLayer) {
            return null;
        }

        if (present) {
            /* An installed hosted value needs special treatment only when it is APP_LAYER_ONLY. */
            return singletonSupport.getKeysWithTrait(SingletonLayeredInstallationKind.APP_LAYER_ONLY).contains(key) ? SingletonLayeredInstallationKind.APP_LAYER_ONLY : null;
        }

        var trait = singletonSupport.getTraitForUninstalledSingleton(key, LayeredInstallationKindSingletonTrait.class);
        return trait == null ? null : trait.metadata();
    }

    /** Folds platform-group membership using the original guest types, without materializing a builder Class. */
    private static void registerPlatformPlugins(InvocationPlugins plugins) {
        ResolvedJavaType targetPlatform = GuestAccess.get().lookupType(ImageSingletons.lookup(Platform.class).getClass());
        Registration r = new Registration(plugins, Platform.class);
        r.register(new RequiredInvocationPlugin("includedIn", Class.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode classNode) {
                checkParameterUsage(classNode.isConstant(), b, targetMethod, 0, "parameter is not a compile time constant");
                ResolvedJavaType group = asConstantType(b, classNode);
                checkParameterUsage(group != null, b, targetMethod, 0, "parameter is null");
                boolean result = OriginalClassProvider.getOriginalType(group).isAssignableFrom(targetPlatform);
                b.addPush(JavaKind.Boolean, ConstantNode.forBoolean(result));
                return true;
            }
        });
    }

    private static void registerSizeOfPlugins(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, SizeOf.class);
        r.register(new RequiredInvocationPlugin("get", Class.class) {
            @SuppressWarnings("unchecked")
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode classNode) {
                Class<? extends PointerBase> clazz = constantObjectParameter(b, targetMethod, 0, Class.class, classNode);
                int result = SizeOf.get(clazz);
                b.addPush(JavaKind.Int, ConstantNode.forInt(result));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("unsigned", Class.class) {
            @SuppressWarnings("unchecked")
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver unused, ValueNode classNode) {
                Class<? extends PointerBase> clazz = constantObjectParameter(b, targetMethod, 0, Class.class, classNode);
                UnsignedWord result = SizeOf.unsigned(clazz);
                b.addPush(JavaKind.Object, ConstantNode.forConstant(b.getSnippetReflection().forObject(result), b.getMetaAccess()));
                return true;
            }
        });
    }

    private static void registerReferencePlugins(InvocationPlugins plugins, ParsingReason parsingReason) {
        Registration r = new Registration(plugins, Reference.class);
        r.register(new ReachabilityFencePlugin() {
            @Override
            protected boolean useExplicitReachabilityFence(GraphBuilderContext b) {
                return parsingReason != ParsingReason.JITCompilation;
            }
        });
    }

    private static void registerReferenceAccessPlugins(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, ReferenceAccessImpl.class);
        r.register(new RequiredInvocationPlugin("getCompressedRepresentation", Receiver.class, Object.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode objectNode) {
                receiver.get(true);
                ValueNode compressedObj = SubstrateCompressionNode.compress(b.getGraph(), objectNode, ImageSingletons.lookup(CompressEncoding.class));
                JavaKind compressedIntKind = JavaKind.fromWordSize(ObjectLayout.singleton().getReferenceSize());
                ValueNode compressedValue = b.add(WordCastNode.narrowOopToUntrackedWord(compressedObj, compressedIntKind));
                b.addPush(JavaKind.Object, ZeroExtendNode.convertUnsigned(compressedValue, SubstrateTarget.getWordStamp(), NodeView.DEFAULT));
                return true;
            }
        });
        r.register(new RequiredInvocationPlugin("uncompressReference", Receiver.class, UnsignedWord.class) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode wordNode) {
                receiver.get(true);
                CompressEncoding encoding = ImageSingletons.lookup(CompressEncoding.class);
                JavaKind compressedIntKind = JavaKind.fromWordSize(ObjectLayout.singleton().getReferenceSize());
                NarrowOopStamp compressedStamp = (NarrowOopStamp) SubstrateNarrowOopStamp.compressed((AbstractObjectStamp) StampFactory.object(), encoding);
                ValueNode narrowNode = b.add(NarrowNode.convertUnsigned(wordNode, StampFactory.forKind(compressedIntKind), NodeView.DEFAULT));
                WordCastNode compressedObj = b.add(WordCastNode.wordToNarrowObject(narrowNode, compressedStamp));
                b.addPush(JavaKind.Object, SubstrateCompressionNode.uncompress(b.getGraph(), compressedObj, encoding));
                return true;
            }
        });
    }

    private static void registerArraysSupportPlugins(InvocationPlugins plugins) {
        InvocationPlugins.Registration r = new InvocationPlugins.Registration(plugins, "jdk.internal.util.ArraysSupport");
        r.register(new StandardGraphBuilderPlugins.VectorizedMismatchInvocationPlugin());
        r.register(new StandardGraphBuilderPlugins.VectorizedHashCodeInvocationPlugin());
    }

    private static void registerDualPivotQuicksortPlugins(InvocationPlugins plugins, ParsingReason parsingReason) {
        if (parsingReason != ParsingReason.PointsToAnalysis && parsingReason != ParsingReason.AOTCompilation) {
            return;
        }
        Variant variant = SimdSortSupport.getSupportedVariant();
        if (variant == Variant.NONE || !NativeLibraries.singleton().hasStaticLibrary("simdsort")) {
            return;
        }

        GuestAccess guestAccess = GuestAccess.get();
        ResolvedJavaType simdSortSupport = guestAccess.lookupType(SimdSortSupport.class);
        ResolvedJavaMethod sortWrapper = guestAccess.lookupMethod(simdSortSupport, variant.sortWrapperName(), Object.class, int.class, int.class, int.class, Object.class);
        ResolvedJavaMethod partitionWrapper = guestAccess.lookupMethod(simdSortSupport, variant.partitionWrapperName(), Object.class, int.class, int.class, int.class, int.class, int.class,
                        Object.class);

        Registration r = new Registration(plugins, "java.util.DualPivotQuicksort");
        r.register(new OptionalInvocationPlugin("sort", Class.class, Object.class, long.class, int.class, int.class,
                        new TypeSymbol("java.util.DualPivotQuicksort$SortOperation")) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode elementType, ValueNode array,
                            ValueNode offset, ValueNode low, ValueNode high, ValueNode sortOperation) {
                JavaKind elementKind = getSimdSortElementKind(b, variant, elementType, offset);
                if (elementKind == null) {
                    return false;
                }
                ValueNode arrayNonNull = b.nullCheckedValue(array);
                ValueNode jvmType = b.add(ConstantNode.forInt(SimdSortSupport.toJVMType(elementKind)));
                ResolvedJavaMethod wrapper = lookupInCurrentUniverse(b.getMetaAccess(), sortWrapper);
                b.handleReplacedInvoke(InvokeKind.Static, wrapper, new ValueNode[]{arrayNonNull, jvmType, low, high, sortOperation}, false);
                return true;
            }
        });
        r.register(new OptionalInvocationPlugin("partition", Class.class, Object.class, long.class, int.class, int.class, int.class, int.class,
                        new TypeSymbol("java.util.DualPivotQuicksort$PartitionOperation")) {
            @Override
            public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode elementType, ValueNode array,
                            ValueNode offset, ValueNode low, ValueNode high, ValueNode pivotIndex1, ValueNode pivotIndex2, ValueNode partitionOperation) {
                JavaKind elementKind = getSimdSortElementKind(b, variant, elementType, offset);
                if (elementKind == null) {
                    return false;
                }
                ValueNode arrayNonNull = b.nullCheckedValue(array);
                ValueNode jvmType = b.add(ConstantNode.forInt(SimdSortSupport.toJVMType(elementKind)));
                ResolvedJavaMethod wrapper = lookupInCurrentUniverse(b.getMetaAccess(), partitionWrapper);
                b.handleReplacedInvoke(InvokeKind.Static, wrapper, new ValueNode[]{arrayNonNull, jvmType, low, high, pivotIndex1, pivotIndex2, partitionOperation}, false);
                return true;
            }
        });
    }

    private static ResolvedJavaMethod lookupInCurrentUniverse(MetaAccessProvider metaAccess, ResolvedJavaMethod method) {
        if (metaAccess instanceof UniverseMetaAccess universeMetaAccess) {
            ResolvedJavaMethod wrappedMethod = lookupInCurrentUniverse(universeMetaAccess.getWrapped(), method);
            return universeMetaAccess.getUniverse().lookup(wrappedMethod);
        }
        return method;
    }

    private static JavaKind getSimdSortElementKind(GraphBuilderContext b, Variant variant, ValueNode elementType, ValueNode offset) {
        if (!elementType.isConstant()) {
            return null;
        }
        JavaKind elementKind = SimdSortSupport.getSupportedJavaKind(variant, b.getConstantReflection().asJavaType(elementType.asJavaConstant()));
        if (elementKind == null) {
            return null;
        }
        if (!offset.isJavaConstant() || offset.asJavaConstant().asLong() != ObjectLayoutCompilerSupport.getArrayBaseOffset(ObjectLayout.singleton(), elementKind)) {
            /* The native routines expect indices relative to the first array element. */
            return null;
        }
        return elementKind;
    }

    private static void registerPoly1305Plugin(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, "com.sun.crypto.provider.Poly1305");
        r.register(new Poly1305ProcessBlocksPlugin());
    }

    private static void registerIntegerPolynomialPlugins(InvocationPlugins plugins) {
        Registration r = new Registration(plugins, "sun.security.util.math.intpoly.MontgomeryIntegerPolynomialP256");
        r.register(new IntegerPolynomialP256MontgomeryMultPlugin());

        r = new Registration(plugins, "sun.security.util.math.intpoly.IntegerPolynomial");
        r.register(new IntegerPolynomialAssignPlugin());
    }

    public static class SubstrateCipherBlockChainingCryptPlugin extends StandardGraphBuilderPlugins.CipherBlockChainingCryptPlugin {

        public SubstrateCipherBlockChainingCryptPlugin(AESNode.CryptMode mode) {
            super(mode);
        }

        @Override
        protected boolean canApply(GraphBuilderContext b) {
            return b instanceof BytecodeParser;
        }

        @Override
        protected ResolvedJavaType getTypeAESCrypt(MetaAccessProvider metaAccess, ResolvedJavaType context) throws ClassNotFoundException {
            Class<?> classAESCrypt = ReflectionUtil.lookupClass("com.sun.crypto.provider.AESCrypt");
            return metaAccess.lookupJavaType(classAESCrypt);
        }
    }

    public static class SubstrateElectronicCodeBookCryptPlugin extends StandardGraphBuilderPlugins.ElectronicCodeBookCryptPlugin {

        public SubstrateElectronicCodeBookCryptPlugin(AESNode.CryptMode mode) {
            super(mode);
        }

        @Override
        protected boolean canApply(GraphBuilderContext b) {
            return b instanceof BytecodeParser;
        }

        @Override
        protected ResolvedJavaType getTypeAESCrypt(MetaAccessProvider metaAccess, ResolvedJavaType context) throws ClassNotFoundException {
            Class<?> classAESCrypt = ReflectionUtil.lookupClass("com.sun.crypto.provider.AESCrypt");
            return metaAccess.lookupJavaType(classAESCrypt);
        }
    }

    public static class SubstrateGaloisCounterModeCryptPlugin extends StandardGraphBuilderPlugins.GaloisCounterModeCryptPlugin {

        @Override
        protected boolean canApply(GraphBuilderContext b) {
            return b instanceof BytecodeParser;
        }

        @Override
        protected ResolvedJavaType getTypeAESCrypt(MetaAccessProvider metaAccess, ResolvedJavaType context) throws ClassNotFoundException {
            Class<?> classAESCrypt = ReflectionUtil.lookupClass("com.sun.crypto.provider.AESCrypt");
            return metaAccess.lookupJavaType(classAESCrypt);
        }

        @Override
        protected ResolvedJavaType getTypeGCTR(MetaAccessProvider metaAccess, ResolvedJavaType context) throws ClassNotFoundException {
            Class<?> classGCTR = ReflectionUtil.lookupClass("com.sun.crypto.provider.GCTR");
            return metaAccess.lookupJavaType(classGCTR);
        }

        @Override
        protected ResolvedJavaType getTypeGHASH(MetaAccessProvider metaAccess, ResolvedJavaType context) throws ClassNotFoundException {
            Class<?> classGHASH = ReflectionUtil.lookupClass("com.sun.crypto.provider.GHASH");
            return metaAccess.lookupJavaType(classGHASH);
        }

        @Override
        public boolean isRuntimeChecked(Architecture arch) {
            return false;
        }
    }

    private static void registerAESPlugins(InvocationPlugins plugins) {
        // These plugins may generate fallback invocations and thus cannot be used in runtime
        // compilation
        Registration r = new Registration(plugins, "com.sun.crypto.provider.CounterMode");
        r.register(new StandardGraphBuilderPlugins.CounterModeCryptPlugin() {
            @Override
            protected boolean canApply(GraphBuilderContext b) {
                return b instanceof BytecodeParser;
            }

            @Override
            protected ValueNode getFieldOffset(GraphBuilderContext b, ResolvedJavaField field) {
                return FieldOffsetNode.create(JavaKind.Long, field);
            }

            @Override
            protected ResolvedJavaType getTypeAESCrypt(MetaAccessProvider metaAccess, ResolvedJavaType context) {
                Class<?> classAESCrypt = ReflectionUtil.lookupClass("com.sun.crypto.provider.AESCrypt");
                return metaAccess.lookupJavaType(classAESCrypt);
            }

            @Override
            public boolean isRuntimeChecked(Architecture arch) {
                return false;
            }
        });

        r = new Registration(plugins, "com.sun.crypto.provider.CipherBlockChaining");
        r.register(new SubstrateCipherBlockChainingCryptPlugin(AESNode.CryptMode.ENCRYPT) {
            @Override
            public boolean isRuntimeChecked(Architecture arch) {
                return false;
            }
        });
        r.register(new SubstrateCipherBlockChainingCryptPlugin(AESNode.CryptMode.DECRYPT) {
            @Override
            public boolean isRuntimeChecked(Architecture arch) {
                return false;
            }
        });

        r = new Registration(plugins, "com.sun.crypto.provider.ElectronicCodeBook");
        r.register(new SubstrateElectronicCodeBookCryptPlugin(AESNode.CryptMode.ENCRYPT) {
            @Override
            public boolean isRuntimeChecked(Architecture arch) {
                return false;
            }
        });
        r.register(new SubstrateElectronicCodeBookCryptPlugin(AESNode.CryptMode.DECRYPT) {
            @Override
            public boolean isRuntimeChecked(Architecture arch) {
                return false;
            }
        });

        r = new Registration(plugins, "com.sun.crypto.provider.GaloisCounterMode");
        r.register(new SubstrateGaloisCounterModeCryptPlugin());
    }

    private static <T> T constantObjectParameter(GraphBuilderContext b, ResolvedJavaMethod targetMethod, int parameterIndex, Class<T> declaredType, ValueNode classNode) {
        checkParameterUsage(classNode.isConstant(), b, targetMethod, parameterIndex, "parameter is not a compile time constant");
        T result = b.getSnippetReflection().asObject(declaredType, classNode.asJavaConstant());
        checkParameterUsage(result != null, b, targetMethod, parameterIndex, "parameter is null");
        return result;
    }

    public static void checkParameterUsage(boolean condition, GraphBuilderContext b, ResolvedJavaMethod targetMethod, int parameterIndex, String message) {
        if (condition) {
            return;
        }

        String parameterName = null;
        LocalVariableTable variableTable = targetMethod.getLocalVariableTable();
        if (variableTable != null) {
            Local variable = variableTable.getLocal(parameterIndex, 0);
            if (variable != null) {
                parameterName = variable.getName();
            }
        }
        if (parameterName == null) {
            /* Fall back to parameter number if no name is available. */
            parameterName = String.valueOf(parameterIndex);
        }

        throw UserError.abort("%s: parameter %s of call to %s in %s", message, parameterName, targetMethod, b.getMethod().asStackTraceElement(b.bci()));
    }

}
