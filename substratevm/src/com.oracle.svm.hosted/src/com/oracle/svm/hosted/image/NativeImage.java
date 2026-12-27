/*
 * Copyright (c) 2022, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.hosted.image;

import static com.oracle.svm.shared.util.SubstrateUtil.mangleName;
import static com.oracle.svm.shared.util.VMError.shouldNotReachHere;

import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.lang.invoke.MethodType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.oracle.svm.core.code.DynamicMethodAddressResolutionHeapSupport;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import org.graalvm.collections.EconomicSet;
import org.graalvm.collections.Pair;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.c.CHeader;
import org.graalvm.nativeimage.c.CHeader.Header;
import org.graalvm.nativeimage.c.function.CEntryPoint.Publish;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.c.type.CConst;

import com.oracle.graal.pointsto.meta.AnalysisMethod;
import com.oracle.graal.pointsto.meta.AnalysisType;
import com.oracle.objectfile.BasicProgbitsSectionImpl;
import com.oracle.objectfile.BuildDependency;
import com.oracle.objectfile.LayoutDecision;
import com.oracle.objectfile.LayoutDecisionMap;
import com.oracle.objectfile.ObjectFile;
import com.oracle.objectfile.ObjectFile.Element;
import com.oracle.objectfile.ObjectFile.ProgbitsSectionImpl;
import com.oracle.objectfile.ObjectFile.RelocationKind;
import com.oracle.objectfile.ObjectFile.Section;
import com.oracle.objectfile.SectionName;
import com.oracle.objectfile.elf.ELFObjectFile;
import com.oracle.svm.core.BuildArtifacts;
import com.oracle.svm.core.BuildArtifacts.ArtifactType;
import com.oracle.svm.core.BuilderUtil;
import com.oracle.svm.guest.staging.c.function.FunctionPointerHolder;
import com.oracle.svm.core.InvalidMethodPointerHandler;
import com.oracle.svm.core.Isolates;
import com.oracle.svm.core.OS;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.c.function.GraalIsolateHeader;
import com.oracle.svm.hosted.TemporaryBuildDirectoryProvider;
import com.oracle.svm.shared.config.ObjectLayout;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.graal.code.CGlobalDataBasePointer;
import com.oracle.svm.core.graal.code.CGlobalDataDirectReference;
import com.oracle.svm.core.graal.code.CGlobalDataInfo;
import com.oracle.svm.core.graal.nodes.TLABObjectHeaderConstant;
import com.oracle.svm.guest.staging.core.heap.Heap;
import com.oracle.svm.core.image.ImageContentId;
import com.oracle.svm.core.image.ImageHeapLayoutInfo;
import com.oracle.svm.core.imagelayer.DynamicImageLayerInfo;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.jni.access.JNIAccessibleMethod;
import com.oracle.svm.guest.staging.meta.MethodOffset;
import com.oracle.svm.guest.staging.meta.MethodPointer;
import com.oracle.svm.guest.staging.meta.MethodRef;
import com.oracle.svm.core.meta.MethodRefSupport;
import com.oracle.svm.core.os.ImageHeapProvider;
import com.oracle.svm.core.pltgot.PLTGOTConfiguration;
import com.oracle.svm.core.reflect.SubstrateAccessor;
import com.oracle.svm.core.util.ByteFormattingUtil;
import com.oracle.svm.core.util.UserError;
import com.oracle.svm.guest.staging.c.CGlobalDataImpl;
import com.oracle.svm.hosted.CHeaderGuestValue;
import com.oracle.svm.hosted.DeadlockWatchdog;
import com.oracle.svm.hosted.FeatureImpl;
import com.oracle.svm.hosted.NativeImageOptions;
import com.oracle.svm.hosted.c.CGlobalDataFeature;
import com.oracle.svm.hosted.c.NativeLibraries;
import com.oracle.svm.hosted.c.codegen.CSourceCodeWriter;
import com.oracle.svm.hosted.code.CEntryPointCallStubMethod;
import com.oracle.svm.hosted.code.CEntryPointCallStubSupport;
import com.oracle.svm.hosted.code.CEntryPointData;
import com.oracle.svm.hosted.image.NativeImageHeap.ObjectInfo;
import com.oracle.svm.hosted.image.RelocatableBuffer.Info;
import com.oracle.svm.hosted.imagelayer.HostedDynamicLayerInfo;
import com.oracle.svm.hosted.imagelayer.HostedImageLayerBuildingSupport;
import com.oracle.svm.hosted.imagelayer.ImageLayerSectionFeature;
import com.oracle.svm.hosted.imagelayer.LayeredDispatchTableFeature;
import com.oracle.svm.hosted.meta.HostedMetaAccess;
import com.oracle.svm.hosted.meta.HostedMethod;
import com.oracle.svm.hosted.meta.HostedType;
import com.oracle.svm.hosted.meta.HostedUniverse;
import com.oracle.svm.hosted.pltgot.HostedPLTGOTConfiguration;
import com.oracle.svm.hosted.pltgot.PLTSupport;
import com.oracle.svm.hosted.util.CPUTypeAMD64;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.option.SubstrateOptionsParser;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.ReflectionUtil.ReflectionUtilError;
import com.oracle.svm.shared.util.VMError;
import com.oracle.svm.util.OriginalClassProvider;

import jdk.graal.compiler.asm.aarch64.AArch64Assembler;
import jdk.graal.compiler.code.CompilationResult;
import jdk.graal.compiler.core.common.CompressEncoding;
import jdk.graal.compiler.core.common.NumUtil;
import jdk.graal.compiler.debug.DebugContext;
import jdk.graal.compiler.debug.Indent;
import jdk.vm.ci.aarch64.AArch64;
import jdk.vm.ci.amd64.AMD64;
import jdk.vm.ci.code.Architecture;
import jdk.vm.ci.code.site.ConstantReference;
import jdk.vm.ci.code.site.DataSectionReference;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaMethod.Parameter;

public abstract class NativeImage extends AbstractImage {
    public static final long RWDATA_CGLOBALS_PARTITION_OFFSET = 0;

    private final ObjectFile objectFile;
    private final SubstrateTarget targetDescription;
    private final int wordSize;
    private final Set<HostedMethod> uniqueEntryPoints = new HashSet<>(); // noEconomicSet(streaming)
    private final MethodRefTargetProvider methodRefTargetProvider;
    private final long textSectionSize;

    // The sections of the native image.
    private Section textSection;
    private Section roDataSection;
    private Section rwDataSection;
    private Section heapSection;

    protected final PECOFFLayerForwardReferenceSupport pecoffForwardRefs;

    public NativeImage(NativeImageKind k, HostedUniverse universe, HostedMetaAccess metaAccess, NativeLibraries nativeLibs, NativeImageHeap heap, ImageHeapLayoutInfo heapLayout,
                    NativeImageCodeCache codeCache, List<HostedMethod> entryPoints, ClassLoader imageClassLoader) {
        super(k, universe, metaAccess, nativeLibs, heap, heapLayout, codeCache, entryPoints, imageClassLoader);

        int codeCacheSize = codeCache.getCodeCacheSize();
        if (PLTGOTConfiguration.isEnabled()) {
            PLTSupport pltSupport = HostedPLTGOTConfiguration.singleton().getPLTSupport();
            textSectionSize = pltSupport.reserveTextSectionSpace(codeCacheSize);
        } else {
            textSectionSize = codeCacheSize;
        }

        uniqueEntryPoints.addAll(entryPoints);
        methodRefTargetProvider = MethodRefTargetProvider.singleton();

        int pageSize = SubstrateOptions.getPageSize();
        targetDescription = SubstrateTarget.singleton();
        wordSize = targetDescription.wordSize;
        objectFile = ObjectFileFactory.singleton().newObjectFile(pageSize, ImageSingletons.lookup(TemporaryBuildDirectoryProvider.class).getTemporaryBuildDirectory(), universe.getBigBang());
        objectFile.setByteOrder(targetDescription.arch.getByteOrder());
        assert objectFile.getWordSizeInBytes() == wordSize;
        assert objectFile.getPageSize() == heapLayout.getPageSize();

        pecoffForwardRefs = PECOFFLayerForwardReferenceSupport.isEnabled(objectFile) ? new PECOFFLayerForwardReferenceSupport(objectFile) : null;
    }

    @Override
    public abstract String[] makeLaunchCommand(NativeImageKind k, String imageName, Path binPath, Path workPath);

    protected final void write(DebugContext context, Path outputFile) {
        try {
            Path outFileParent = outputFile.normalize().getParent();
            if (outFileParent != null) {
                Files.createDirectories(outFileParent);
            }
            addELFGNUPropertyNote();
            try {
                objectFile.write(context, outputFile);
            } catch (InternalError ex) {
                String message = String.format("An internal error occurred while writing the image file. This can indicate that the file system is out of space. File path: %s", outputFile);
                throw shouldNotReachHere(message, ex);
            }
        } catch (Exception ex) {
            throw shouldNotReachHere(ex);
        }
        debugInfoSize = 0;
        if (!OS.DARWIN.isCurrent()) { // debug info not available on Darwin
            for (Element e : objectFile.getElements()) {
                String name = e.getName();
                if (name.contains(".debug") && !name.startsWith(".rela")) {
                    debugInfoSize += e.getMemSize(objectFile.getDecisionsByElement());
                }
            }
        }
        if (NativeImageOptions.PrintImageElementSizes.getValue()) {
            for (Element e : objectFile.getElements()) {
                System.out.printf("PrintImageElementSizes:  size: %15d  name: %s%n", e.getMemSize(objectFile.getDecisionsByElement()), e.getElementName());
            }
        }
    }

    private void addELFGNUPropertyNote() {
        if (!OS.LINUX.isCurrent() || !(targetDescription.arch instanceof AMD64) || !(objectFile instanceof ELFObjectFile elfObjectFile)) {
            return;
        }
        int x86ISAValue = CPUTypeAMD64.getSelectedFeaturesGNUPropertyValue();
        if (x86ISAValue == 0) {
            return;
        }
        String sectionName = ".note.gnu.property";
        if (elfObjectFile.elementForName(sectionName) != null) {
            return;
        }
        elfObjectFile.newNoteSection(sectionName, 4, new BasicProgbitsSectionImpl(createELFGNUPropertyNote(x86ISAValue)) {
            @Override
            public boolean isLoadable() {
                return false;
            }
        });
    }

    private byte[] createELFGNUPropertyNote(int x86ISAValue) {
        final int ntGNUPropertyType0 = 5;
        final int gnuPropertyX86ISA1Needed = 0xc0008002;

        byte[] name = "GNU\0".getBytes(StandardCharsets.US_ASCII);
        ByteBuffer buffer = ByteBuffer.allocate(32).order(objectFile.getByteOrder());
        buffer.putInt(name.length);
        buffer.putInt(16);
        buffer.putInt(ntGNUPropertyType0);
        buffer.put(name);
        buffer.putInt(gnuPropertyX86ISA1Needed);
        buffer.putInt(Integer.BYTES);
        buffer.putInt(x86ISAValue);
        buffer.putInt(0);
        assert !buffer.hasRemaining();
        return buffer.array();
    }

    void writeHeaderFiles(Path outputDir, String imageName, boolean dynamic) {
        /* Group methods by header files. */
        Map<? extends Class<? extends Header>, List<HostedMethod>> hostedMethods = uniqueEntryPoints.stream() //
                        .filter(this::shouldWriteHeader) //
                        .map(m -> Pair.create(cHeader(m), m)) //
                        .collect(Collectors.groupingBy(Pair::getLeft, Collectors.mapping(Pair::getRight, Collectors.toList())));

        hostedMethods.forEach((headerClass, methods) -> {
            methods.sort(NativeImage::sortMethodsByFileNameAndPosition);
            Header header = headerClass == Header.class ? defaultCHeaderAnnotation(imageName) : instantiateCHeader(headerClass);
            writeHeaderFile(outputDir, header, methods, dynamic);
        });
    }

    private void writeHeaderFile(Path outDir, Header header, List<HostedMethod> methods, boolean dynamic) {
        CSourceCodeWriter writer = new CSourceCodeWriter(outDir);
        String imageHeaderGuard = "__" + header.name().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_") + "_H";
        String dynamicSuffix = dynamic ? "_dynamic.h" : ".h";

        writer.appendln("#ifndef " + imageHeaderGuard);
        writer.appendln("#define " + imageHeaderGuard);

        writer.appendln();

        writer.writeCStandardHeaders();

        List<String> dependencies = header.dependsOn().stream() //
                        .map(NativeImage::instantiateCHeader) //
                        .map(depHeader -> "<" + depHeader.name() + dynamicSuffix + ">").collect(Collectors.toList());
        writer.includeFiles(dependencies);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        PrintWriter printWriter = new PrintWriter(baos);
        header.writePreamble(printWriter);
        printWriter.flush();
        for (String line : baos.toString().split("\\r?\\n")) {
            writer.appendln(line);
        }

        if (!methods.isEmpty()) {
            writer.appendln();
            writer.appendln("#if defined(__cplusplus)");
            writer.appendln("extern \"C\" {");
            writer.appendln("#endif");
            writer.appendln();

            methods.forEach(m -> writeMethodHeader(m, writer, dynamic));

            writer.appendln("#if defined(__cplusplus)");
            writer.appendln("}");
            writer.appendln("#endif");
        }

        writer.appendln("#endif");

        Path headerFile = writer.writeFile(header.name() + dynamicSuffix);
        BuildArtifacts.singleton().add(ArtifactType.C_HEADER, headerFile);
    }

    /**
     * Looks up the corresponding {@link CHeader} annotation for the {@link HostedMethod}. Returns
     * {@code null} if no annotation was found.
     * <p>
     * GR-78934: Header generation still instantiates {@link Header} in the builder. Remove
     * this conversion when header callbacks execute in the guest context.
     */
    @SuppressWarnings("unchecked")
    private static Class<? extends CHeader.Header> cHeader(HostedMethod entryPointStub) {
        /* check if method is annotated */
        AnalysisMethod entryPoint = CEntryPointCallStubSupport.singleton().getMethodForStub((CEntryPointCallStubMethod) entryPointStub.wrapped.wrapped);
        CHeaderGuestValue methodAnnotation = CHeaderGuestValue.get(entryPoint);
        if (methodAnnotation != null) {
            return (Class<? extends CHeader.Header>) OriginalClassProvider.getJavaClass(methodAnnotation.value());
        }

        /* check if enclosing classes are annotated */
        AnalysisType enclosingType = entryPoint.getDeclaringClass();
        while (enclosingType != null) {
            CHeaderGuestValue enclosing = CHeaderGuestValue.get(enclosingType);
            if (enclosing != null) {
                return (Class<? extends CHeader.Header>) OriginalClassProvider.getJavaClass(enclosing.value());
            }
            enclosingType = enclosingType.getEnclosingType();
        }

        return CHeader.Header.class;
    }

    private static Header instantiateCHeader(Class<? extends CHeader.Header> header) {
        try {
            return ReflectionUtil.newInstance(header);
        } catch (ReflectionUtilError ex) {
            throw UserError.abort(ex.getCause(), "CHeader %s cannot be instantiated. Please make sure that it has a nullary constructor and is not abstract.", header.getName());
        }
    }

    private static CHeader.Header defaultCHeaderAnnotation(String defaultHeaderName) {
        return new CHeader.Header() {
            @Override
            public String name() {
                return defaultHeaderName;
            }

            @Override
            public List<Class<? extends Header>> dependsOn() {
                return Collections.singletonList(GraalIsolateHeader.class);
            }
        };
    }

    private static int sortMethodsByFileNameAndPosition(HostedMethod stub1, HostedMethod stub2) {
        ResolvedJavaMethod rm1 = CEntryPointCallStubSupport.singleton().getMethodForStub((CEntryPointCallStubMethod) stub1.wrapped.wrapped).wrapped;
        ResolvedJavaMethod rm2 = CEntryPointCallStubSupport.singleton().getMethodForStub((CEntryPointCallStubMethod) stub2.wrapped.wrapped).wrapped;

        int fileComparison = rm1.getDeclaringClass().getSourceFileName().compareTo(rm2.getDeclaringClass().getSourceFileName());
        if (fileComparison != 0) {
            return fileComparison;
        }
        int rm1Line = rm1.getLineNumberTable() != null ? rm1.getLineNumberTable().getLineNumber(0) : -1;
        int rm2Line = rm2.getLineNumberTable() != null ? rm2.getLineNumberTable().getLineNumber(0) : -1;
        return rm1Line - rm2Line;
    }

    private void writeMethodHeader(HostedMethod stubMethod, CSourceCodeWriter writer, boolean dynamic) {
        assert Modifier.isStatic(stubMethod.getModifiers()) : "Published methods that go into the header must be static.";

        /*
         * Get the target method that will be invoked by the stub. We need its signature because the
         * stub signature has different types (primitive instead of object types) and no metadata.
         */
        HostedMethod targetMethod = metaAccess.lookupJavaMethod(getMethod(stubMethod));

        CEntryPointData cEntryPointData = (CEntryPointData) stubMethod.getWrapped().getNativeEntryPointData();
        String docComment = cEntryPointData.getDocumentation();
        if (docComment != null && !docComment.isEmpty()) {
            writer.appendln("/*");
            Arrays.stream(docComment.split("\n")).forEach(l -> writer.appendln(" * " + l));
            writer.appendln(" */");
        }

        if (dynamic) {
            writer.append("typedef ");
        }

        var signature = targetMethod.getSignature();
        writer.append(CSourceCodeWriter.toCTypeName(targetMethod, signature.getReturnType(), getAnnotatedReturnType(stubMethod), false, metaAccess, nativeLibs));
        writer.append(" ");

        String symbolName = cEntryPointData.getSymbolName();
        assert !symbolName.isEmpty();
        if (dynamic) {
            writer.append("(*").append(symbolName).append("_fn_t)");
        } else {
            writer.append(symbolName);
        }
        writer.append("(");

        /* Write the signature. */
        int numParams = signature.getParameterCount(false);
        AnnotatedType[] annotatedTypes = getAnnotatedParameterTypes(stubMethod);
        Parameter[] parameters = targetMethod.getParameters();
        assert annotatedTypes.length == numParams;
        assert parameters.length == numParams;

        for (int i = 0; i < numParams; i++) {
            if (i > 0) {
                writer.append(", ");
            }

            boolean isConst = annotatedTypes[i].isAnnotationPresent(CConst.class);
            writer.append(CSourceCodeWriter.toCTypeName(targetMethod, signature.getParameterType(i), annotatedTypes[i], isConst, metaAccess, nativeLibs));
            if (parameters[i].isNamePresent()) {
                writer.append(" ");
                writer.append(parameters[i].getName());
            }
        }
        writer.appendln(");");
        writer.appendln();
    }

    /** Workaround for lack of `Method.getAnnotatedReturnType` in the JVMCI API (GR-9241). */
    private AnnotatedType getAnnotatedReturnType(HostedMethod hostedMethod) {
        return getMethod(hostedMethod).getAnnotatedReturnType();
    }

    /** Workaround for lack of `Method.getAnnotatedParameterTypes` in the JVMCI API (GR-9241). */
    private AnnotatedType[] getAnnotatedParameterTypes(HostedMethod hostedMethod) {
        return getMethod(hostedMethod).getAnnotatedParameterTypes();
    }

    private Method getMethod(HostedMethod hostedMethod) {
        AnalysisMethod entryPoint = CEntryPointCallStubSupport.singleton().getMethodForStub(((CEntryPointCallStubMethod) hostedMethod.wrapped.wrapped));
        try {
            return OriginalClassProvider.getJavaClass(entryPoint.getDeclaringClass()).getDeclaredMethod(entryPoint.getName(),
                            MethodType.fromMethodDescriptorString(entryPoint.getSignature().toMethodDescriptor(), imageClassLoader).parameterArray());
        } catch (NoSuchMethodException e) {
            throw shouldNotReachHere(e);
        }
    }

    private boolean shouldWriteHeader(HostedMethod method) {
        Object data = method.getWrapped().getNativeEntryPointData();
        return data instanceof CEntryPointData && ((CEntryPointData) data).getPublishAs() == Publish.SymbolAndHeader;
    }

    private void defineDataSymbol(String name, Element section, long position) {
        boolean global = SubstrateOptions.InternalSymbolsAreGlobal.getValue();
        objectFile.createDefinedSymbol(name, section, position, wordSize, false, global, global);
    }

    public void markCGlobalDataSymbolReferenceRelocation(long position, String symbolName) {
        String dataSectionName = SectionName.DATA.getFormatDependentName(objectFile.getFormat());
        Section dataSection = (Section) objectFile.elementForName(dataSectionName);
        if (objectFile.getOrCreateSymbolTable().getSymbol(symbolName) == null) {
            objectFile.createUndefinedSymbol(symbolName, true);
        }
        ProgbitsSectionImpl dataSectionImpl = (ProgbitsSectionImpl) dataSection.getImpl();
        int offsetInSection = Math.toIntExact(RWDATA_CGLOBALS_PARTITION_OFFSET + position);
        dataSectionImpl.markRelocationSite(offsetInSection, RelocationKind.getDirect(objectFile.getWordSizeInBytes()), symbolName, 0L);
        if (pecoffForwardRefs != null) {
            pecoffForwardRefs.maybeRecordCGlobalForwardReference(rwDataSection, offsetInSection, symbolName);
        }
    }

    public static String getTextSectionStartSymbol() {
        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            return String.format("__svm_layer_code_section_%s", DynamicImageLayerInfo.getCurrentLayerNumber());
        } else {
            return "__svm_code_section";
        }
    }

    public static String getTextSectionEndSymbol() {
        return "__svm_text_end";
    }

    /**
     * Create the image sections for code, constants, and the heap.
     */
    @Override
    public void build(String imageName, DebugContext debug) {
        try (DebugContext.Scope _ = debug.scope("NativeImage.build")) {
            final CGlobalDataFeature cGlobals = CGlobalDataFeature.singleton();

            long roSectionSize = codeCache.getAlignedConstantsSize();
            long rwSectionSize = ObjectLayout.singleton().alignUp(cGlobals.getSize());
            int pageSize = objectFile.getPageSize();

            if (ImageLayerBuildingSupport.buildingImageLayer()) {
                ImageSingletons.lookup(ImageLayerSectionFeature.class).createSection(objectFile, heapLayout);
                if (ImageLayerBuildingSupport.buildingSharedLayer()) {
                    HostedImageLayerBuildingSupport.singleton().getWriter().setEndOffset(heapLayout.getEndOffset());
                }
            }

            // Text section (code)
            final RelocatableBuffer textBuffer = new RelocatableBuffer(textSectionSize, objectFile.getByteOrder());
            final NativeTextSectionImpl textImpl = NativeTextSectionImpl.factory(textBuffer, objectFile, codeCache);
            textSection = objectFile.newProgbitsSection(SectionName.TEXT.getFormatDependentName(objectFile.getFormat()), pageSize, false, true, textImpl);

            // Read-only data section
            final RelocatableBuffer roDataBuffer = new RelocatableBuffer(roSectionSize, objectFile.getByteOrder());
            final ProgbitsSectionImpl roDataImpl = new BasicProgbitsSectionImpl(roDataBuffer.getBackingArray());
            roDataSection = objectFile.newProgbitsSection(SectionName.RODATA.getFormatDependentName(objectFile.getFormat()), pageSize, false, false, roDataImpl);

            // Read-write data section
            final RelocatableBuffer rwDataBuffer = new RelocatableBuffer(rwSectionSize, objectFile.getByteOrder());
            final ProgbitsSectionImpl rwDataImpl = new BasicProgbitsSectionImpl(rwDataBuffer.getBackingArray());
            rwDataSection = objectFile.newProgbitsSection(SectionName.DATA.getFormatDependentName(objectFile.getFormat()), pageSize, true, false, rwDataImpl);

            // Define symbols for the sections.
            if (codeCache.definesTextSectionBoundarySymbols()) {
                objectFile.createDefinedSymbol(textSection.getName(), textSection, 0, 0, false, false, false);
                if (ImageLayerBuildingSupport.buildingImageLayer() || SubstrateOptions.DeleteLocalSymbols.getValue() || DynamicMethodAddressResolutionHeapSupport.isEnabled()) {
                    /* add a dummy function symbol at the start of the code section */
                    objectFile.createDefinedSymbol(getTextSectionStartSymbol(), textSection, 0, 0, true, true, true);
                }
                boolean internalSymbolsAreGlobal = SubstrateOptions.InternalSymbolsAreGlobal.getValue();
                objectFile.createDefinedSymbol(getTextSectionEndSymbol(), textSection, textSectionSize, 0, false, internalSymbolsAreGlobal, internalSymbolsAreGlobal);
            } else {
                objectFile.createUndefinedSymbol(getTextSectionStartSymbol(), true);
                objectFile.createUndefinedSymbol(getTextSectionEndSymbol(), false);
            }
            objectFile.createDefinedSymbol(roDataSection.getName(), roDataSection, 0, 0, false, false, false);
            objectFile.createDefinedSymbol(rwDataSection.getName(), rwDataSection, 0, 0, false, false, false);

            if (pecoffForwardRefs != null) {
                pecoffForwardRefs.createFixupSectionIfNeeded(pageSize);
            }

            NativeImageHeapWriter writer = new NativeImageHeapWriter(heap, heapLayout);
            // Write the section contents and record relocations.
            // - The code goes in the text section, by itself.
            textImpl.writeTextSection(debug, textSection, entryPoints);
            // - The constants go at the beginning of the read-only data section.
            codeCache.writeConstants(writer, roDataBuffer);
            // - Non-heap global data goes at the beginning of the read-write data section.
            cGlobals.writeData(rwDataBuffer,
                            (offset, symbolName, isGlobalSymbol, isHiddenSymbol) -> {
                                boolean global = isGlobalSymbol || SubstrateOptions.InternalSymbolsAreGlobal.getValue();
                                objectFile.createDefinedSymbol(symbolName, rwDataSection, offset + RWDATA_CGLOBALS_PARTITION_OFFSET, wordSize, false, global, global && !isHiddenSymbol);
                            },
                            (offset, symbolName, _, _) -> markCGlobalDataSymbolReferenceRelocation(offset, symbolName));

            // - Write the heap to its own section.
            long imageHeapSize = getImageHeapSize();
            RelocatableBuffer heapSectionBuffer = new RelocatableBuffer(imageHeapSize, objectFile.getByteOrder());

            VMError.guarantee(NumUtil.isInt(imageHeapSize),
                            "The size of the image heap is %s and therefore too large. It must be smaller than %s. This can happen when very large resource files are included in the image or a build time initialized class creates a large cache.",
                            ByteFormattingUtil.bytesToHuman(imageHeapSize),
                            ByteFormattingUtil.bytesToHuman(Integer.MAX_VALUE));
            ProgbitsSectionImpl heapSectionImpl = new BasicProgbitsSectionImpl(heapSectionBuffer.getBackingArray());
            // Note: On isolate startup the read only part of the heap will be set up as such.
            heapSection = objectFile.newProgbitsSection(SectionName.SVM_HEAP.getFormatDependentName(objectFile.getFormat()), pageSize, true, false, heapSectionImpl);
            objectFile.createDefinedSymbol(heapSection.getName(), heapSection, 0, 0, false, false, false);

            long sectionOffsetOfARelocatablePointer = writer.writeHeap(debug, heapSectionBuffer);

            // - The deferred global data can depend on the contents of all sections.
            ImageSingletons.lookup(ImageContentId.class).initialize(textBuffer.getBackingArray(), roDataBuffer.getBackingArray(), rwDataBuffer.getBackingArray(),
                            heapSectionBuffer.getBackingArray());
            cGlobals.writeDeferredData(rwDataBuffer);

            if (!ImageLayerBuildingSupport.buildingImageLayer()) {
                if (heapLayout.getReadOnlyRelocatableSize() == 0) {
                    /*
                     * When there isn't a read only relocation section, the value of the relocatable
                     * pointer does not matter. We place it at the beginning of the empty
                     * relocatable section.
                     */
                    assert sectionOffsetOfARelocatablePointer == -1 : sectionOffsetOfARelocatablePointer;
                    sectionOffsetOfARelocatablePointer = heapLayout.getReadOnlyRelocatableOffset() - heapLayout.getStartOffset();

                } else {
                    /*
                     * During isolate startup this value is read to see if the relocation has
                     * already been performed; hence, this startup process is contingent on the heap
                     * value initially being set to 0.
                     */
                    assert heapSectionBuffer.getByteBuffer().getLong((int) sectionOffsetOfARelocatablePointer) == 0L;
                }
            }
            assert ImageLayerBuildingSupport.buildingSharedLayer() || heapLayout.getWritablePatchedSize() == 0 : "The writable patched section is used only in shared layers";

            defineDataSymbol(Isolates.IMAGE_HEAP_BEGIN_SYMBOL_NAME, heapSection, 0);
            defineDataSymbol(Isolates.IMAGE_HEAP_END_SYMBOL_NAME, heapSection, imageHeapSize);
            defineDataSymbol(Isolates.IMAGE_HEAP_RELOCATABLE_BEGIN_SYMBOL_NAME, heapSection, heapLayout.getReadOnlyRelocatableOffset() - heapLayout.getStartOffset());
            defineDataSymbol(Isolates.IMAGE_HEAP_RELOCATABLE_END_SYMBOL_NAME, heapSection,
                            heapLayout.getReadOnlyRelocatableOffset() + heapLayout.getReadOnlyRelocatableSize() - heapLayout.getStartOffset());
            if (!ImageLayerBuildingSupport.buildingImageLayer()) {
                /* Layered native-image builds do not use this symbol. */
                defineDataSymbol(Isolates.IMAGE_HEAP_A_RELOCATABLE_POINTER_SYMBOL_NAME, heapSection, sectionOffsetOfARelocatablePointer);
            }
            defineDataSymbol(Isolates.IMAGE_HEAP_WRITABLE_BEGIN_SYMBOL_NAME, heapSection, heapLayout.getWritableOffset() - heapLayout.getStartOffset());
            defineDataSymbol(Isolates.IMAGE_HEAP_WRITABLE_END_SYMBOL_NAME, heapSection, heapLayout.getWritableOffset() + heapLayout.getWritableSize() - heapLayout.getStartOffset());
            defineDataSymbol(Isolates.IMAGE_HEAP_WRITABLE_PATCHED_BEGIN_SYMBOL_NAME, heapSection, heapLayout.getWritablePatchedOffset() - heapLayout.getStartOffset());
            defineDataSymbol(Isolates.IMAGE_HEAP_WRITABLE_PATCHED_END_SYMBOL_NAME, heapSection,
                            heapLayout.getWritablePatchedOffset() + heapLayout.getWritablePatchedSize() - heapLayout.getStartOffset());

            /*
             * PE/COFF DLLs cannot leave ordinary prior-layer method symbols unresolved. Delayed
             * method pointers are handled through explicit import symbols at their relocation
             * sites, so defining this generic set would only introduce unresolved externals.
             */
            if (ImageLayerBuildingSupport.buildingExtensionLayer() && objectFile.getFormat() != ObjectFile.Format.PECOFF) {
                HostedDynamicLayerInfo.singleton().defineSymbolsForPriorLayerMethods(objectFile);
            }
            if (ImageLayerBuildingSupport.buildingImageLayer()) {
                LayeredDispatchTableFeature.singleton().defineDispatchTableSlotSymbols(objectFile, textSection, codeCache, metaAccess);
            }
            if (ImageLayerBuildingSupport.buildingApplicationLayer()) {
                HostedDynamicLayerInfo.singleton().checkMissingDelayedMethods();
            }

            /*
             * Mark locations that depend on the memory address of code (text), data, or the heap at
             * runtime. These typically generate relocation entries which are processed by the
             * dynamic linker. Additional such locations might be marked somewhere else.
             */
            markRelocationSitesFromBuffer(textBuffer, textImpl);
            markRelocationSitesFromBuffer(roDataBuffer, roDataImpl);
            markRelocationSitesFromBuffer(rwDataBuffer, rwDataImpl);
            markRelocationSitesFromBuffer(heapSectionBuffer, heapSectionImpl);

            if (pecoffForwardRefs != null) {
                pecoffForwardRefs.populateFixupSection();
            }

            // We print the heap statistics after the heap was successfully written because this
            // could modify objects that will be part of the image heap.
            HeapHistogramPrinter.print(heap, heap.getLayouter().getPartitions());
            heap.dumpMetadata(heapLayout);
        }
    }

    public void markRelocationSitesFromBuffer(RelocatableBuffer buffer, ProgbitsSectionImpl sectionImpl) {
        buffer.forEachRelocation((info, offset) -> {
            assert targetDescription.arch instanceof AArch64 || checkEmbeddedOffset(sectionImpl, offset, info);

            Object target = info.getTargetObject();
            if (target instanceof CFunctionPointer || target instanceof MethodOffset) {
                markSiteOfRelocationToCode(sectionImpl, offset, info);
            } else {
                if (sectionImpl.getElement() == textSection) {
                    markDataRelocationSiteFromText(buffer, sectionImpl, offset, info);
                } else if (target instanceof CGlobalDataBasePointer) {
                    assert info.getAddend() == 0 : "addressing from base not intended";
                    sectionImpl.markRelocationSite(offset, info.getRelocationKind(), rwDataSection.getName(), RWDATA_CGLOBALS_PARTITION_OFFSET);
                } else {
                    final JavaConstant targetConstant = (JavaConstant) target;
                    final ObjectInfo targetObjectInfo = heap.getConstantInfo(targetConstant);
                    markHeapReferenceRelocationSite(sectionImpl, offset, info, targetObjectInfo);
                }
            }
        });
    }

    private static boolean checkEmbeddedOffset(ProgbitsSectionImpl sectionImpl, final int offset, final RelocatableBuffer.Info info) {
        final ByteBuffer dataBuf = ByteBuffer.wrap(sectionImpl.getContent()).order(sectionImpl.getElement().getOwner().getByteOrder());
        if (info.getRelocationSize() == Long.BYTES) {
            long value = dataBuf.getLong(offset);
            assert value == 0 || value == 0xDEADDEADDEADDEADL : String.format("unexpected embedded offset: 0x%x, info: %s", value, info);
        } else if (info.getRelocationSize() == Integer.BYTES) {
            int value = dataBuf.getInt(offset);
            assert value == 0 || value == 0xDEADDEAD : "unexpected embedded offset";
        } else {
            shouldNotReachHere("unsupported relocation size: " + info.getRelocationSize());
        }
        return true;
    }

    private static void validateNoDirectRelocationsInTextSection(RelocatableBuffer.Info info) {
        if (SubstrateOptions.NoDirectRelocationsInText.getValue() && RelocationKind.isDirect(info.getRelocationKind())) {
            String message = "%nFound direct relocation in text section. This means that the resulting generated image will have relocations present within the text section. If this is okay, you can skip this check by setting the flag %s";
            throw VMError.shouldNotReachHere(message, SubstrateOptionsParser.commandArgument(SubstrateOptions.NoDirectRelocationsInText, "-"));
        }
    }

    private boolean checkCodeRelocationKind(Info info) {
        int relocationSize = info.getRelocationSize();
        RelocationKind relocationKind = info.getRelocationKind();

        return (relocationSize == wordSize && RelocationKind.isDirect(relocationKind)) || (relocationSize == 4 && RelocationKind.isPCRelative(relocationKind));
    }

    /**
     * Mark a location that needs to be patched by the dynamic linker at runtime to reflect the
     * address where code has been loaded.
     *
     * {@linkplain DynamicHub Virtual dispatch tables} typically make up the vast majority of such
     * locations. Frequent other locations to patch are in {@linkplain SubstrateAccessor reflection
     * accessors}, {@linkplain JNIAccessibleMethod JNI accessors} and in
     * {@link FunctionPointerHolder}.
     * {@link MethodPointer}s that permit PLT rewriting can be changed to refer to their target
     * method's PLT stub instead.
     *
     * With {@link SubstrateOptions#useRelativeCodePointers()}, virtual dispatch tables contain
     * offsets relative to a code base address and so do not need to be patched at runtime, which
     * also avoids the cost of private copies of memory pages with the patched values.
     *
     * With code offsets and layered images, however, the code base refers only to the initial
     * layer's code section, so we patch offsets to code from other layers to become relative to
     * that code base ourselves at runtime. We do so in our own code without using the dynamic
     * linker. See {@link LayeredDispatchTableFeature} which gathers these locations and
     * {@link ImageLayerSectionFeature} which provides them for patching in the
     * {@link ImageHeapProvider} at runtime.
     *
     * {@link NativeImageHeap#isRelocatableValue} and {@link NativeImageHeapWriter#writeConstant}
     * determine (for the image heap) whether a code reference requires a linker relocation here.
     */
    private void markSiteOfRelocationToCode(final ProgbitsSectionImpl sectionImpl, final int offset, final RelocatableBuffer.Info info) {
        Object targetObject = info.getTargetObject();
        assert targetObject instanceof MethodRef : "Wrong type for code relocation: " + targetObject.toString();

        if (sectionImpl.getElement() == textSection) {
            validateNoDirectRelocationsInTextSection(info);
        }

        ResolvedJavaMethod method = MethodRefSupport.getMethod((MethodRef) targetObject);
        HostedMethod hMethod = (method instanceof HostedMethod) ? (HostedMethod) method : heap.hUniverse.lookup(method);
        boolean injectedNotCompiled = isInjectedNotCompiled(hMethod);
        HostedMethod target = replaceMethodRefTargetIfNotCompiled(metaAccess, hMethod);

        if (pecoffForwardRefs != null) {
            if (PECOFFLayerForwardReferenceSupport.shouldRecordMethodForwardReference(info.getRelocationKind())) {
                String localTargetSymbol = NativeImage.localSymbolNameForMethod(target);
                String relocationSymbol = LayeredDispatchTableFeature.singleton().getSymbolName((MethodRef) targetObject, target, injectedNotCompiled);
                pecoffForwardRefs.maybeRecordMethodForwardReference(sectionImpl, offset, info.getRelocationKind(), localTargetSymbol, relocationSymbol);
            }
        }

        assert checkCodeRelocationKind(info);
        if (targetObject instanceof MethodOffset methodOffset) {
            VMError.guarantee(injectedNotCompiled, "offset of a method compiled in this image does not require relocation entry");
            methodRefTargetProvider.markMethodOffsetRelocation(sectionImpl, offset, info.getRelocationKind(), target, info.getAddend(), methodOffset, injectedNotCompiled);
        } else {
            methodRefTargetProvider.markMethodPointerRelocation(sectionImpl, offset, info.getRelocationKind(), target, info.getAddend(), (MethodPointer) targetObject, injectedNotCompiled);
        }
    }

    /**
     * Whether a method has not been compiled in the current image build, and with layered images,
     * not in a prior layer, but might be compiled in a future layer.
     */
    static boolean isInjectedNotCompiled(HostedMethod target) {
        return !target.isCompiled() && !target.isCompiledInPriorLayer();
    }

    public static HostedMethod replaceMethodRefTargetIfNotCompiled(HostedMetaAccess metaAccess, HostedMethod method) {
        if (isInjectedNotCompiled(method)) {
            return metaAccess.lookupJavaMethod(InvalidMethodPointerHandler.METHOD_POINTER_NOT_COMPILED_HANDLER_METHOD);
        }
        return method;
    }

    private static boolean isAddendAligned(Architecture arch, long addend, RelocationKind kind) {
        if (arch instanceof AMD64) {
            return true; // AMD64 addends do not have to be aligned
        }

        // for scaled str/ldr, must confirm addend will not be truncated
        switch (kind) {
            case AARCH64_R_AARCH64_LDST16_ABS_LO12_NC:
                return (addend & 0x1) == 0;
            case AARCH64_R_AARCH64_LDST32_ABS_LO12_NC:
                return (addend & 0x3) == 0;
            case AARCH64_R_AARCH64_LDST64_ABS_LO12_NC:
                return (addend & 0x7) == 0;
            case AARCH64_R_AARCH64_LDST128_ABS_LO12_NC:
                return (addend & 0xF) == 0;
        }
        return true;
    }

    /** Mark a relocation site for the location of an image heap object. */
    private void markHeapReferenceRelocationSite(ProgbitsSectionImpl sectionImpl, int offset, RelocatableBuffer.Info info, ObjectInfo targetObjectInfo) {
        assert targetDescription.arch instanceof AArch64 || info.getRelocationSize() == 4 || info.getRelocationSize() == 8 : "AMD64 Data relocation size should be 4 or 8 bytes.";
        String targetSectionName = heapSection.getName();
        long relocationAddend = targetObjectInfo.getOffset() + info.getAddend();
        sectionImpl.markRelocationSite(offset, info.getRelocationKind(), targetSectionName, relocationAddend);
    }

    private void markDataRelocationSiteFromText(RelocatableBuffer buffer, final ProgbitsSectionImpl sectionImpl, final int offset, final Info info) {
        Architecture arch = targetDescription.arch;
        assert arch instanceof AArch64 || ((info.getRelocationSize() == 4) || (info.getRelocationSize() == 8)) : "AMD64 Data relocation size should be 4 or 8 bytes. Got size: " +
                        info.getRelocationSize();
        Object target = info.getTargetObject();
        if (target instanceof DataSectionReference) {
            validateNoDirectRelocationsInTextSection(info);

            long addend = ((DataSectionReference) target).getOffset() - info.getAddend();
            assert isAddendAligned(arch, addend, info.getRelocationKind()) : "improper addend alignment";
            sectionImpl.markRelocationSite(offset, info.getRelocationKind(), roDataSection.getName(), addend);
        } else if (target instanceof CGlobalDataDirectReference ref) {
            validateNoDirectRelocationsInTextSection(info);

            CGlobalDataInfo dataInfo = ref.getDataInfo();
            CGlobalDataImpl<?> data = dataInfo.getData();
            if (pecoffForwardRefs == null || !pecoffForwardRefs.markImportAddressTableRelocation(dataInfo, data, sectionImpl, offset, info)) {
                long addend = RWDATA_CGLOBALS_PARTITION_OFFSET + dataInfo.getOffset() - info.getAddend();
                assert isAddendAligned(arch, addend, info.getRelocationKind()) : "improper addend alignment";
                sectionImpl.markRelocationSite(offset, info.getRelocationKind(), rwDataSection.getName(), addend);
                if (dataInfo.isSymbolReference()) { // create relocation for referenced symbol
                    markCGlobalDataSymbolReferenceRelocation(dataInfo.getOffset(), data.symbolName);
                }
            }
        } else if (target instanceof ConstantReference cr) {
            markConstantReference(buffer, offset, info, cr, arch, heap);
        } else {
            throw shouldNotReachHere("Unsupported target object for relocation in text section");
        }
    }

    public static void markConstantReference(RelocatableBuffer buffer, int offset, Info info, ConstantReference cr, Architecture arch, NativeImageHeap heap) {
        JavaConstant constant = (JavaConstant) cr.getConstant();
        long targetValue;
        if (constant.getJavaKind() == JavaKind.Object) {
            // Direct object reference in code that must be patched (not a linker relocation)
            long address = heap.getConstantInfo(constant).getOffset();
            int encShift = ImageSingletons.lookup(CompressEncoding.class).getShift();
            targetValue = address >>> encShift;
            assert (targetValue << encShift) == address : "Reference compression shift discards non-zero bits: " + Long.toHexString(address);
        } else {
            // The value of the hub pointer in the header of an object
            VMError.guarantee(constant instanceof TLABObjectHeaderConstant, "must be an EncodedHubPointerConstant: %s", constant);
            TLABObjectHeaderConstant hpc = (TLABObjectHeaderConstant) constant;
            JavaConstant hub = hpc.hub();
            long hubOffsetFromHeapBase = heap.getConstantInfo(hub).getOffset();
            VMError.guarantee(hubOffsetFromHeapBase != 0, "hub must be non-null: %s", hub);
            targetValue = Heap.getHeap().getObjectHeader().encodeAsTLABObjectHeader(hubOffsetFromHeapBase);
            VMError.guarantee(hpc.getJavaKind() == JavaKind.Long || NumUtil.isUInt(targetValue), "constant does not fit %d", targetValue);
        }

        ByteBuffer bufferBytes = buffer.getByteBuffer();
        if (arch instanceof AMD64) {
            assert (info.getRelocationKind() == RelocationKind.DIRECT_4) || (info.getRelocationKind() == RelocationKind.DIRECT_8);
            if (info.getRelocationSize() == Long.BYTES) {
                bufferBytes.putLong(offset, targetValue);
            } else if (info.getRelocationSize() == Integer.BYTES) {
                bufferBytes.putInt(offset, NumUtil.safeToUInt(targetValue));
            } else {
                throw shouldNotReachHere("Unsupported object reference size: " + info.getRelocationSize());
            }
        } else if (arch instanceof AArch64) {
            int patchValue;
            switch (info.getRelocationKind()) {
                case AARCH64_R_MOVW_UABS_G0:
                case AARCH64_R_MOVW_UABS_G0_NC:
                    patchValue = (int) targetValue & 0xFFFF;
                    break;
                case AARCH64_R_MOVW_UABS_G1:
                case AARCH64_R_MOVW_UABS_G1_NC:
                    patchValue = (int) (targetValue >> 16) & 0xFFFF;
                    break;
                case AARCH64_R_MOVW_UABS_G2:
                case AARCH64_R_MOVW_UABS_G2_NC:
                    patchValue = (int) (targetValue >> 32) & 0xFFFF;
                    break;
                case AARCH64_R_MOVW_UABS_G3:
                    patchValue = (int) (targetValue >> 48) & 0xFFFF;
                    break;
                default:
                    throw shouldNotReachHere("Unsupported AArch64 relocation kind: " + info.getRelocationKind());
            }
            // validating patched value does not overflow operand
            switch (info.getRelocationKind()) {
                case AARCH64_R_MOVW_UABS_G0:
                    assert (targetValue & 0xFFFF_FFFF_FFFF_0000L) == 0 : "value to patch does not fit";
                    break;
                case AARCH64_R_MOVW_UABS_G1:
                    assert (targetValue & 0xFFFF_FFFF_0000_0000L) == 0 : "value to patch does not fit";
                    break;
                case AARCH64_R_MOVW_UABS_G2:
                    assert (targetValue & 0xFFFF_0000_0000_0000L) == 0 : "value to patch does not fit";
                    break;
            }
            int originalInst = bufferBytes.getInt(offset);
            int newInst = AArch64Assembler.PatcherUtil.patchMov(originalInst, patchValue);
            bufferBytes.putInt(offset, newInst);
        }
    }

    private static String getUniqueShortName(ResolvedJavaMethod sm) {
        String name;
        if (sm instanceof HostedMethod hMethod) {
            if (hMethod.isCompiledInPriorLayer()) {
                // ensure we use a consistent symbol name across layers
                name = HostedDynamicLayerInfo.loadMethodNameInfo(hMethod.getWrapped()).uniqueShortName();
            } else {
                name = hMethod.getUniqueShortName();
            }
        } else {
            name = BuilderUtil.uniqueShortName(sm);
        }

        return name;
    }

    /**
     * Given a {@link ResolvedJavaMethod}, compute what symbol name of its start address (if any) in
     * the image. The symbol name returned is the one that would be used for local references (e.g.
     * for relocation), so is guaranteed to exist if the method is in the image. However, it is not
     * necessarily visible for linking from other objects.
     *
     * @param sm a SubstrateMethod
     * @return its symbol name as it would appear in the image (regardless of whether it actually
     *         does)
     */
    public static String localSymbolNameForMethod(ResolvedJavaMethod sm) {
        return SubstrateOptions.ImageSymbolsPrefix.getValue() + getUniqueShortName(sm);
    }

    /**
     * Given a java.lang.reflect.Method, compute the symbol name of its entry point (if any) in the
     * image. The symbol name returned is one that would be used for external references (e.g. for
     * linking) and for method lookup by signature. If multiple methods with the same signature are
     * present in the image, the returned symbol name is not guaranteed to resolve to the method
     * being passed.
     *
     * @param m a java.lang.reflect.Method
     * @return its symbol name as it would appear in the image (regardless of whether it actually
     *         does)
     */
    public static String globalSymbolNameForMethod(java.lang.reflect.Method m) {
        return mangleName(BuilderUtil.uniqueShortName(m));
    }

    /**
     * Given a {@link ResolvedJavaMethod}, compute what symbol name of its entry point (if any) in
     * the image. The symbol name returned is one that would be used for external references (e.g.
     * for linking) and for method lookup by signature. If multiple methods with the same signature
     * are present in the image, the returned symbol name is not guaranteed to resolve to the method
     * being passed.
     *
     * @param sm a SubstrateMethod
     * @return its symbol name as it would appear in the image (regardless of whether it actually
     *         does)
     */
    public static String globalSymbolNameForMethod(ResolvedJavaMethod sm) {
        return mangleName(getUniqueShortName(sm));
    }

    @Override
    public long getImageHeapSize() {
        return heapLayout.getSize();
    }

    @Override
    public long getCodeSize() {
        return textSectionSize;
    }

    @Override
    public ObjectFile getObjectFile() {
        assert objectFile != null : "objectFile accessed before set";
        return objectFile;
    }

    /**
     * Returns whether code-emission state must remain available while the object file is written.
     * Debug-info generation consumes compilation data during object-file writing. Windows unwind
     * metadata uses its own snapshot captured before code emission.
     */
    public static boolean isCodeEmissionStateRequiredForImageWrite() {
        return SubstrateOptions.useDebugInfoGeneration();
    }

    public abstract static class NativeTextSectionImpl extends BasicProgbitsSectionImpl {
        DeadlockWatchdog watchdog = DeadlockWatchdog.singleton();

        public static NativeTextSectionImpl factory(RelocatableBuffer relocatableBuffer, ObjectFile objectFile, NativeImageCodeCache codeCache) {
            return codeCache.getTextSectionImpl(relocatableBuffer, objectFile, codeCache);
        }

        private Element getRodataSection() {
            return getElement().getOwner().elementForName(SectionName.RODATA.getFormatDependentName(getElement().getOwner().getFormat()));
        }

        @Override
        public EconomicSet<BuildDependency> getDependencies(Map<Element, LayoutDecisionMap> decisions) {
            EconomicSet<BuildDependency> deps = ObjectFile.minimalDependencies(decisions, getElement());
            LayoutDecision ourContent = decisions.get(getElement()).getDecision(LayoutDecision.Kind.CONTENT);
            LayoutDecision ourVaddr = decisions.get(getElement()).getDecision(LayoutDecision.Kind.VADDR);
            LayoutDecision rodataVaddr = decisions.get(getRodataSection()).getDecision(LayoutDecision.Kind.VADDR);
            deps.add(BuildDependency.createOrGet(ourContent, ourVaddr));
            deps.add(BuildDependency.createOrGet(ourContent, rodataVaddr));

            return deps;
        }

        @Override
        public byte[] getOrDecideContent(Map<Element, LayoutDecisionMap> alreadyDecided, byte[] contentHint) {
            return getContent();
        }

        protected abstract void defineMethodSymbol(String name, boolean global, boolean exported, Element section, HostedMethod method, CompilationResult result);

        protected void writeTextSection(DebugContext debug, final Section textSection, final List<HostedMethod> entryPoints) {
            try (Indent _ = debug.logAndIndent("TextImpl.writeTextSection")) {
                /*
                 * Define method symbols before patching and writing code into the text buffer.
                 * Patching records the relocations needed by object-file writing. Once a
                 * compilation has been written, its code-emission state can be released unless
                 * native debug-info generation still needs it. Platform unwind inputs have already
                 * been captured before this step.
                 */

                /*
                 * Symbols for defined functions: for all methods in our image, define a symbol. In
                 * fact, we define multiple symbols per method.
                 *
                 * 1. the fully-qualified mangled name method name
                 *
                 * 2. the same, but omitting the return type, for the "canonical" method of that
                 * signature (noting that covariant return types cause us to emit multiple methods
                 * with the same signature; we choose the covariant version, i.e. the more
                 * specific).
                 *
                 * 3. the linkage names given by @CEntryPoint
                 */

                final Map<String, HostedMethod> methodsBySignature = new HashMap<>();
                // 1. fq with return type

                boolean buildingSharedLayer = ImageLayerBuildingSupport.buildingSharedLayer();
                boolean buildingApplicationLayer = ImageLayerBuildingSupport.buildingApplicationLayer();
                HostedDynamicLayerInfo hostedDynamicLayerInfo = buildingApplicationLayer ? HostedDynamicLayerInfo.singleton() : null;

                for (Pair<HostedMethod, CompilationResult> pair : codeCache.getCompilationsWithSymbols()) {
                    HostedMethod current = pair.getLeft();
                    final String symName = localSymbolNameForMethod(current);
                    final String signatureString = current.getUniqueShortName();
                    boolean globalForApplicationLayer = buildingApplicationLayer && hostedDynamicLayerInfo.forceGlobalMethodSymbol(symName);
                    boolean global = buildingSharedLayer || globalForApplicationLayer;
                    boolean exported = globalForApplicationLayer;
                    defineMethodSymbol(textSection, current, methodsBySignature, signatureString, symName, global, exported, pair.getRight());
                    watchdog.recordActivity();
                }
                // 2. fq without return type -- only for entry points!
                for (Map.Entry<String, HostedMethod> ent : methodsBySignature.entrySet()) {
                    HostedMethod method = ent.getValue();
                    Object data = method.getWrapped().getNativeEntryPointData();
                    CEntryPointData cEntryData = (data instanceof CEntryPointData) ? (CEntryPointData) data : null;
                    if (cEntryData != null && cEntryData.getPublishAs() == Publish.NotPublished) {
                        continue;
                    }

                    final int entryPointIndex = entryPoints.indexOf(method);
                    if (entryPointIndex != -1) {
                        final String mangledSignature = mangleName(ent.getKey());
                        assert mangledSignature.equals(globalSymbolNameForMethod(method));
                        defineMethodSymbol(mangledSignature, true, true, textSection, method, null);

                        // 3. Also create @CEntryPoint linkage names in this case
                        if (cEntryData != null) {
                            assert !cEntryData.getSymbolName().isEmpty();
                            // no need for mangling: name must already be a valid external name
                            defineMethodSymbol(cEntryData.getSymbolName(), true, true, textSection, method, codeCache.compilationResultFor(method));
                        }
                    }
                    watchdog.recordActivity();
                }

                // Write the text contents.
                // -- what did we embed in the bytes? currently nothing
                // -- to what symbol are we referring? always .rodata + something

                // the map starts out empty...
                assert !textBuffer.hasRelocations();
                codeCache.patchAndWriteCode(debug, textBuffer, objectFile, !isCodeEmissionStateRequiredForImageWrite());
                // but now may be populated
                if (PLTGOTConfiguration.isEnabled()) {
                    PLTSupport pltSupport = HostedPLTGOTConfiguration.singleton().getPLTSupport();
                    pltSupport.writeToTextSection(textBuffer, objectFile, textSection);
                }
            }
        }

        private void defineMethodSymbol(Section textSection, HostedMethod current, Map<String, HostedMethod> methodsBySignature,
                        String signatureString, String symName, boolean global, boolean exported, CompilationResult compilationResult) {
            final HostedMethod existing = methodsBySignature.get(signatureString);
            if (existing != null) {
                /*
                 * We've hit a signature with multiple methods. Choose the "more specific" of the
                 * two methods, i.e. the overriding covariant signature.
                 */
                HostedType existingReturnType = existing.getSignature().getReturnType();
                HostedType currentReturnType = current.getSignature().getReturnType();
                if (existingReturnType.isAssignableFrom(currentReturnType)) {
                    /* current is more specific than existing */
                    final HostedMethod replaced = methodsBySignature.put(signatureString, current);
                    assert replaced.equals(existing);
                }
            } else {
                methodsBySignature.put(signatureString, current);
            }
            defineMethodSymbol(symName, global, exported, textSection, current, compilationResult);
        }

        protected NativeTextSectionImpl(RelocatableBuffer relocatableBuffer, ObjectFile objectFile, NativeImageCodeCache codeCache) {
            // TODO: Do not separate the byte[] from the RelocatableBuffer.
            super(relocatableBuffer.getBackingArray());
            this.textBuffer = relocatableBuffer;
            this.objectFile = objectFile;
            this.codeCache = codeCache;
        }

        protected final RelocatableBuffer textBuffer;
        protected final ObjectFile objectFile;
        protected final NativeImageCodeCache codeCache;
    }
}

@AutomaticallyRegisteredFeature
final class MethodPointerInvalidHandlerFeature implements InternalFeature {
    @Override
    public void beforeAnalysis(BeforeAnalysisAccess a) {
        FeatureImpl.BeforeAnalysisAccessImpl access = (FeatureImpl.BeforeAnalysisAccessImpl) a;
        Method invalidCodeAddressHandler = getInvalidCodeAddressHandler();
        if (invalidCodeAddressHandler != null) {
            access.registerAsRoot(invalidCodeAddressHandler, true, "Registered in " + MethodPointerInvalidHandlerFeature.class);
        }
        access.registerAsRoot(InvalidMethodPointerHandler.METHOD_POINTER_NOT_COMPILED_HANDLER_METHOD, true, "Registered in " + MethodPointerInvalidHandlerFeature.class);
        access.registerAsRoot(InvalidMethodPointerHandler.INVALID_VTABLE_ENTRY_HANDLER_METHOD, true, "Registered in " + MethodPointerInvalidHandlerFeature.class);
    }

    static Method getInvalidCodeAddressHandler() {
        if (HostedImageLayerBuildingSupport.buildingExtensionLayer()) {
            /* Code offset 0 is in the initial layer, where the handler is already present. */
            return null;
        }
        return InvalidMethodPointerHandler.INVALID_CODE_ADDRESS_HANDLER_METHOD;
    }
}
