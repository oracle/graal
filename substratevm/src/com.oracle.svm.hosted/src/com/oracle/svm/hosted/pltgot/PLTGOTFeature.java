/*
 * Copyright (c) 2023, 2024, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.pltgot;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Set;

import org.graalvm.collections.EconomicSet;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;

import com.oracle.graal.pointsto.reports.ReportUtils;
import com.oracle.objectfile.BasicProgbitsSectionImpl;
import com.oracle.objectfile.ObjectFile;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.graal.RuntimeCompilation;
import com.oracle.svm.core.pltgot.GOTAccess;
import com.oracle.svm.core.pltgot.GOTHeapSupport;
import com.oracle.svm.core.pltgot.PLTGOTConfiguration;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.hosted.FeatureImpl.AfterAbstractImageCreationAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.AfterCompilationAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeAnalysisAccessImpl;
import com.oracle.svm.hosted.FeatureImpl.BeforeCompilationAccessImpl;
import com.oracle.svm.hosted.image.MethodRefTargetProvider;
import com.oracle.svm.hosted.image.NativeImage;
import com.oracle.svm.hosted.meta.HostedMetaAccess;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.pltgot.aarch64.AArch64HostedPLTGOTConfiguration;
import com.oracle.svm.hosted.pltgot.amd64.AMD64HostedPLTGOTConfiguration;
import com.oracle.svm.jvmci.shared.meta.SharedMethod;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.BuildtimeAccessOnly;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.DisallowLayered;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.NoLayeredCallbacks;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;
import com.oracle.svm.shared.util.VMError;

/**
 * Uses PLT/GOT to resolve compiled Java method addresses at runtime.
 *
 * To create a custom method address resolver, a user needs to:
 * <ol>
 * <li>Implement the {@link MethodAddressResolutionSupport} resolver support class.</li>
 * <li>Create a feature that enables the {@link PLTGOTOptions#EnablePLTGOT} option and calls
 * {@link HostedPLTGOTConfiguration#initializeMethodAddressResolutionSupport} in
 * {@link #afterRegistration} to initialize the resolver support.</li>
 * </ol>
 * For an example resolver and feature, see
 * {@link com.oracle.svm.core.pltgot.IdentityMethodAddressResolver} and
 * {@link IdentityMethodAddressResolverFeature}.
 * Code compression uses this mechanism to call compressed methods. A call to a compressed method's
 * PLT stub can trigger decompressing that method (and other methods) in the resolver, also updating
 * their GOT entries.
 *
 * From an implementation point of view, this feature and the supporting classes implement
 * <a href="https://maskray.me/blog/2021-09-19-all-about-procedure-linkage-table">the PLT (Procedure
 * Linkage Table) and GOT (Global Offset Table)</a> mechanism used by the Linux dynamic linker to
 * enable lazy binding.
 *
 * Native Image constructs the GOT during the image build by assigning each eligible method an entry
 * into the GOT. At runtime, the GOT is represented as an array of pointers mapped before the heap
 * base. Multiple isolates all see the same GOT. Direct calls of eligible methods are replaced with
 * indirect calls that load the method's address from the GOT.
 *
 * For each eligible method, Native Image constructs a PLT stub. Each GOT entry initially points to
 * the resolver entry point within that stub, or directly to the target method if marked for
 * {@link #markForDirectGOTInitialization direct initialization}. Vtable entries of eligible methods
 * point to the PLT stub and remain unchanged when the GOT entry changes.
 * (However, with code compression, decompressing a cluster of code updates GOT entries for all methods in that cluster.
 * A method can therefore bypass the resolver on its first call after another method triggered decompression of the cluster.)
 *
 * There are two kinds of calls on the native level:
 * <ol>
 * <li>Direct calls</li>
 * <li>Indirect calls</li>
 * </ol>
 * Native image emits direct calls as IP relative calls. If a method is directly called and requires
 * the PLT/GOT, these calls are instead emitted as indirect calls where the address of the method to
 * call is located at HEAP_BASE_REGISTER - ((METHOD_GOT_ENTRY_NO + 1) * WORD_SIZE). Indirect calls, used
 * for virtual calls, are unchanged. Vtable method references that permit PLT rewriting and whose
 * targets have GOT entries point to the corresponding PLT stubs. These vtable entries remain
 * unchanged during program execution. Therefore, such virtual calls have two levels of indirection.
 *
 * A couple of implementation notes:
 * <ul>
 * <li>The GOT is always mapped relative to the image heap of an isolate and is backed by the same
 * memory across isolates. This means that modifications made to the GOT by one isolate are visible
 * to all other isolates. Mapping the GOT at a fixed offset from the image heap avoids having
 * relocations in compressed methods, which is necessary because compressed methods do not go
 * through the standard linking process.
 * </li>
 * <li>Virtual calls now have two levels of indirection instead of one. The vtables contain
 * addresses of PLT stubs corresponding to the virtual methods. A PLT stub either resolves the
 * address of the actual method and writes it to the GOT, or it reads the previously resolved method
 * address from the GOT, before finally jumping into the target method. The vtables themselves are
 * never modified so that the relocatable section of the image heap can remain read-only.</li>
 *
 * If the PLT/GOT mechanism is used for all eligible methods, the additional indirections that are
 * now present in calls can result in a slowdown that ranges from just a few percent to up to 20%
 * depending on the workload for the default configuration.
 * </ul>
 */
@SingletonTraits(access = BuildtimeAccessOnly.class, layeredCallbacks = NoLayeredCallbacks.class, other = DisallowLayered.class)
public class PLTGOTFeature implements InternalFeature {

    private EconomicSet<SharedMethod> methodsForDirectGOTInitialization = EconomicSet.create();

    public static PLTGOTFeature singleton() {
        return ImageSingletons.lookup(PLTGOTFeature.class);
    }

    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return PLTGOTOptions.EnablePLTGOT.getValue();
    }

    @Override
    public void onRegistration(OnRegistrationAccess access) {
        ImageSingletons.add(PLTGOTFeature.class, this);
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        VMError.guarantee(Platform.includedIn(Platform.LINUX.class) || Platform.includedIn(Platform.DARWIN.class) || Platform.includedIn(Platform.WINDOWS.class),
                        "PLT and GOT is currently only supported on Linux, Darwin and Windows.");
        VMError.guarantee(Platform.includedIn(Platform.AARCH64.class) || Platform.includedIn(Platform.AMD64.class), "PLT and GOT is currently only supported on AArch64 and AMD64.");
        UserError.guarantee(!RuntimeCompilation.isEnabled(),
                        "Dynamic method address resolution (PLT/GOT) is currently not supported for applications that compile code at run time, including applications using Truffle languages " +
                                        "such as GraalPy or the Ristretto runtime. Disable the feature that enabled dynamic method address resolution to build this application.");
        VMError.guarantee("lir".equals(SubstrateOptions.CompilerBackend.getValue()), "PLT and GOT cannot work with a custom compiler backend.");

        ImageSingletons.add(PLTGOTConfiguration.class, createConfiguration());
    }

    private static PLTGOTConfiguration createConfiguration() {
        if (Platform.includedIn(Platform.AMD64.class)) {
            return new AMD64HostedPLTGOTConfiguration();
        } else if (Platform.includedIn(Platform.AARCH64.class)) {
            return new AArch64HostedPLTGOTConfiguration();
        } else {
            throw VMError.shouldNotReachHere("PLT and GOT is currently only supported on AArch64 and AMD64.");
        }
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        Method resolver = HostedPLTGOTConfiguration.singleton().getArchSpecificResolverAsMethod();
        ((BeforeAnalysisAccessImpl) access).registerAsRoot(resolver, false, "PLT GOT support, registered in " + PLTGOTFeature.class);
    }

    @Override
    public void beforeCompilation(BeforeCompilationAccess access) {
        HostedPLTGOTConfiguration.singleton().initializeArchSpecificResolverMethod(((BeforeCompilationAccessImpl) access).getMetaAccess());
    }

    @Override
    public void afterCompilation(AfterCompilationAccess a) {
        AfterCompilationAccessImpl access = (AfterCompilationAccessImpl) a;
        HostedPLTGOTConfiguration configuration = HostedPLTGOTConfiguration.singleton();

        MethodAddressResolutionSupport methodAddressResolutionSupport = configuration.getMethodAddressResolutionSupport();
        GOTEntryAllocator gotEntryAllocator = configuration.getGOTEntryAllocator();
        SharedMethod[] got = gotEntryAllocator.reserveAndLayout(access.getCompilations().keySet(), methodAddressResolutionSupport);

        ImageSingletons.add(MethodRefTargetProvider.class, new PLTGOTMethodRefTargetProvider(configuration.getPLTSupport(), Set.of(got)::contains));

        /*
         * Generate the PLT before GOT is initialized. Space for it in the code section is
         * reserved later during image writing, and the actual bytes are written when the code
         * buffer is written.
         */
        PLTSupport pltSupport = configuration.getPLTSupport();
        pltSupport.generatePLT(got, access.getRuntimeConfiguration().getBackendForNormalMethod());
    }

    @Override
    public void afterAbstractImageCreation(AfterAbstractImageCreationAccess a) {
        var access = (AfterAbstractImageCreationAccessImpl) a;
        ObjectFile imageObjectFile = access.getImage().getObjectFile();
        HostedPLTGOTConfiguration configuration = HostedPLTGOTConfiguration.singleton();
        SharedMethod[] got = configuration.getGOTEntryAllocator().getGOT();
        createGOTSection(got, imageObjectFile, configuration.getPLTSupport(), access.getMetaAccess());
        configuration.getMethodAddressResolutionSupport().augmentImage(access.getImage());
    }

    private void createGOTSection(SharedMethod[] got, ObjectFile objectFile, PLTSupport pltSupport, HostedMetaAccess metaAccess) {
        int wordSize = SubstrateTarget.getWordSize();
        HostedPLTGOTConfiguration.GOTSectionExtent gotSectionExtent = HostedPLTGOTConfiguration.GOTSectionExtent.forEntries(got.length, Integer.BYTES,
                        objectFile.getFormat());
        int gotEndOffset = Math.toIntExact(gotSectionExtent.endOffset());
        int gotBufferSize = Math.toIntExact(gotSectionExtent.bufferSize());
        ByteBuffer gotBuffer = ByteBuffer.allocate(gotBufferSize).order(objectFile.getByteOrder());
        ObjectFile.ProgbitsSectionImpl gotBufferImpl = new BasicProgbitsSectionImpl(gotBuffer.array());
        String name = HostedPLTGOTConfiguration.SVM_GOT_SECTION.getFormatDependentName(objectFile.getFormat());
        ObjectFile.Section gotSection = objectFile.newProgbitsSection(name, objectFile.getPageSize(), false, false, gotBufferImpl);

        for (int gotEntryNo = 0; gotEntryNo < got.length; ++gotEntryNo) {
            var method = got[gotEntryNo];
            int methodGOTEntryOffsetInSection = gotEndOffset - (gotEntryNo + 1) * Integer.BYTES;
            int codeSectionOffset = methodsForDirectGOTInitialization.contains(method)
                            ? getMethodCodeSectionOffset(method, metaAccess)
                            : pltSupport.getMethodPLTResolverEntryOffset(method);
            gotBuffer.putInt(methodGOTEntryOffsetInSection, codeSectionOffset);
        }
        // Prevent methods from being marked for direct initialization after the initial values have
        // already been written.
        methodsForDirectGOTInitialization = null;

        objectFile.createDefinedSymbol(gotSection.getName(), gotSection, 0, 0, false, false, false);
        boolean internalSymbolsAreGlobal = SubstrateOptions.InternalSymbolsAreGlobal.getValue();
        objectFile.createDefinedSymbol(GOTHeapSupport.IMAGE_GOT_BEGIN_SYMBOL_NAME, gotSection, 0, wordSize, false, internalSymbolsAreGlobal, internalSymbolsAreGlobal);
        objectFile.createDefinedSymbol(GOTHeapSupport.IMAGE_GOT_END_SYMBOL_NAME, gotSection, gotSectionExtent.endOffset(), wordSize, false, internalSymbolsAreGlobal, internalSymbolsAreGlobal);

        if (PLTGOTOptions.PrintGOT.getValue()) {
            ReportUtils.report("GOT Section contents", SubstrateOptions.reportsPath(), "got", "txt", writer -> {
                writer.println("GOT Entry No | GOT Entry Offset From Heap Base Register | Method Name");
                for (int i = 0; i < got.length; ++i) {
                    writer.printf("%5X %5X %s%n", i, -GOTAccess.getGOTEntryOffsetFromHeapRegister(i), got[i].toString());
                }
            });
        }
    }

    private static int getMethodCodeSectionOffset(SharedMethod method, HostedMetaAccess metaAccess) {
        HostedMethod targetMethod = NativeImage.replaceMethodRefTargetIfNotCompiled(metaAccess, (HostedMethod) method);
        return targetMethod.getCodeAddressOffset();
    }

    /**
     * Marks methods whose GOT entries are initialized directly to the corresponding method instead
     * of its PLT stub. Initializing these GOT entries directly bypasses the
     * {@link com.oracle.svm.core.pltgot.MethodAddressResolutionDispatcher}.
     * Code compression uses this to bypass the PLT stub and method resolver for non-compressed
     * methods. Compressed code cannot use direct calls to non-compressed code, so this reduces
     * indirection.
     */
    public void markForDirectGOTInitialization(Set<? extends SharedMethod> methods) {
        assert methodsForDirectGOTInitialization != null : "It is not possible to mark methods for direct GOT initialization once the initial values have already been written.";
        verifyGOTEntryValues(methods);
        methodsForDirectGOTInitialization.addAll(methods);
    }

    private static void verifyGOTEntryValues(Set<? extends SharedMethod> methods) {
        GOTEntryAllocator gotEntryAllocator = HostedPLTGOTConfiguration.singleton().getGOTEntryAllocator();
        List<String> methodsWithoutGOTEntry = methods.stream()
                        .filter(method -> gotEntryAllocator.queryGOTEntry(method) == GOTEntryAllocator.GOT_NO_ENTRY)
                        .map(method -> method.format("%H.%n(%p)"))
                        .toList();
        assert methodsWithoutGOTEntry.isEmpty() : String.format("Trying to mark methods for build-time resolution that are not called via GOT table: %s", methodsWithoutGOTEntry);
    }
}
