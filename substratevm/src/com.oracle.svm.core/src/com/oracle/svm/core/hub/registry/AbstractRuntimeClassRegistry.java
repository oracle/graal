/*
 * Copyright (c) 2024, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.hub.registry;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.graalvm.nativeimage.impl.ClassLoading;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.core.hub.RuntimeClassLoading;
import com.oracle.svm.core.hub.crema.CremaSupport;
import com.oracle.svm.core.hub.registry.SVMSymbols.SVMTypes;
import com.oracle.svm.core.jdk.ModuleNative;
import com.oracle.svm.core.jdk.Target_java_lang_ClassLoader;
import com.oracle.svm.core.thread.JavaThreads;
import com.oracle.svm.espresso.classfile.ClassfileParser;
import com.oracle.svm.espresso.classfile.ClassfileStream;
import com.oracle.svm.espresso.classfile.ParserException;
import com.oracle.svm.espresso.classfile.ParserKlass;
import com.oracle.svm.espresso.classfile.attributes.Attribute;
import com.oracle.svm.espresso.classfile.descriptors.ByteSequence;
import com.oracle.svm.espresso.classfile.descriptors.ParserSymbols.ParserNames;
import com.oracle.svm.espresso.classfile.descriptors.Symbol;
import com.oracle.svm.espresso.classfile.descriptors.Type;
import com.oracle.svm.espresso.classfile.descriptors.TypeSymbols;
import com.oracle.svm.espresso.classfile.descriptors.ValidationException;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.hub.ClassDefinitionInfo;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.shared.util.BasedOnJDKFile;
import com.oracle.svm.shared.util.ReflectionUtil;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;
import jdk.internal.loader.ClassLoaders;
import jdk.vm.ci.meta.MetaUtil;
import jdk.vm.ci.meta.ResolvedJavaType;

/// VM-side class loading state for one defining or initiating loader. Parallel-capable Java
/// loaders provide their own synchronization in loadClass; the VM must not acquire their Java
/// name locks before invoking that code. Bootstrap loads and final definitions use short-lived
/// VM claims. Supertype resolution is tracked separately so another loading thread can repeat
/// the resolution and detect circularity before it blocks on a loader or a VM claim.
@BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jvmci-25.6-b27/src/hotspot/share/classfile/systemDictionary.cpp#L420-L723")
public abstract sealed class AbstractRuntimeClassRegistry extends AbstractClassRegistry permits BootClassRegistry, UserDefinedClassRegistry {
    private static final Class<?>[] EMPTY_CLASS_ARRAY = new Class<?>[0];
    private static final ClassLoader bootLoader;

    static {
        Method method = ReflectionUtil.lookupMethod(ClassLoaders.class, "bootLoader");
        bootLoader = ReflectionUtil.invokeMethod(method, null);
    }
    /**
     * Strong hidden classes must be referenced by the class loader data to prevent them from being
     * reclaimed, while not appearing in the actual registry. This field simply keeps those hidden
     * classes strongly reachable from the class registry.
     */
    private final Collection<Class<?>> strongHiddenClasses = new ArrayList<>();

    /// Guards pending claims and atomic publication; never held across parsing, I/O or Java callbacks.
    private final Object loadingLock = new Object();

    AbstractRuntimeClassRegistry() {
        super(new ConcurrentHashMap<>());
    }

    @Override
    public final Class<?> loadClass(Symbol<Type> name) throws ClassNotFoundException {
        Class<?> aotClass = findAOTLoadedClass(name);
        if (aotClass != null) {
            return aotClass;
        }
        Class<?> loaded = getLoadedClass(name);
        if (loaded != null) {
            return loaded;
        }
        if (getClassLoader() == null) {
            return loadBootstrapClass(name);
        }
        if (isParallelClassLoader()) {
            return loadClassInner(name);
        }
        synchronized (getClassLoader()) {
            return loadClassInner(name);
        }
    }

    private Class<?> loadClassInner(Symbol<Type> name) throws ClassNotFoundException {
        Class<?> existing = getLoadedClass(name);
        if (existing != null) {
            return existing;
        }
        checkForClassCircularityBeforeWaiting(name);
        RuntimeClassLoading.guaranteeClassLoadingAllowed(name);
        Class<?> result = doLoadClass(name);
        if (result != null) {
            registerClass(result, name, null);
        }
        return result;
    }

    private Class<?> loadBootstrapClass(Symbol<Type> name) throws ClassNotFoundException {
        checkForClassCircularityBeforeWaiting(name);
        Thread current = Thread.currentThread();
        boolean interrupted = false;
        Placeholder claimedPlaceholder = null;
        try {
            synchronized (loadingLock) {
                while (true) {
                    // The class may have been published since the first lookup or the last wait.
                    Object entry = runtimeClasses.get(name);
                    Class<?> loaded = loadedClassOrNull(entry);
                    if (loaded != null) {
                        return loaded;
                    }
                    if (entry instanceof Placeholder placeholder) {
                        // A recursive request for a load this thread already owns is circular.
                        if (placeholder.loadingThread == current) {
                            throw new ClassCircularityError(name.toString());
                        }

                        // Wait for the active load or pending supertype resolutions to make progress, then recheck.
                        if (placeholder.loadingThread != null || !placeholder.superLoads.isEmpty()) {
                            RuntimeClassLoading.guaranteeClassLoadingAllowed(name);
                            try {
                                loadingLock.wait();
                            } catch (InterruptedException ignored) {
                                // Restore the interrupt status when this method exits.
                                interrupted = true;
                            }
                            continue;
                        }
                    }

                    // Claim the name under loadingLock, then perform the load outside it.
                    claimedPlaceholder = getOrCreatePlaceholder(name);
                    claimedPlaceholder.loadingThread = current;
                    break;
                }
            }
            return loadClassInner(name);
        } finally {
            if (claimedPlaceholder != null) {
                synchronized (loadingLock) {
                    assert claimedPlaceholder.loadingThread == current;
                    claimedPlaceholder.loadingThread = null;
                    removeUnusedState(name, claimedPlaceholder);
                    loadingLock.notifyAll();
                }
            }
            if (interrupted) {
                // Ensure callers can observe interrupts received while waiting for the load claim.
                JavaThreads.restoreCurrentThreadInterrupt();
            }
        }
    }

    /// If two threads are defining `A extends B` and `B extends A`, each could wait for
    /// the class the other is defining. Following the pending supertype load for `name`
    /// before waiting on a Java loader's class-loading lock or a bootstrap claim lets the
    /// current thread encounter the same class name twice in {@link #loadSuperType} and
    /// throw {@link ClassCircularityError}.
    ///
    /// The check also handles longer cycles, such as `A -> B -> C` and `C -> D -> A`,
    /// because each recursive load can follow the next pending supertype in the chain.
    ///
    /// If competing definitions are resolving different supertypes of the same name, prefer
    /// the dependency that leads back to the current thread. Look at pending edges under
    /// `loadingLock`, then repeat the selected resolution outside it. The actual load still
    /// decides whether the dependency is circular, since it can call Java loader code.
    private void checkForClassCircularityBeforeWaiting(Symbol<Type> name) {
        Symbol<Type> next = null;
        synchronized (loadingLock) {
            Object entry = runtimeClasses.get(name);
            if (loadedClassOrNull(entry) == null && entry instanceof Placeholder state && !state.superLoads.isEmpty()) {
                next = state.superLoads.values().iterator().next();
                if (state.superLoads.size() > 1) {
                    next = selectPendingSupertype(state, next);
                }
            }
        }
        if (next != null) {
            RuntimeClassLoading.guaranteeClassLoadingAllowed(name);
            loadSuperType(name, next);
        }
    }

    private Symbol<Type> selectPendingSupertype(Placeholder state, Symbol<Type> fallback) {
        assert Thread.holdsLock(loadingLock);
        Thread current = Thread.currentThread();
        if (state.superLoads.containsKey(current)) {
            return fallback;
        }
        var visited = new IdentityHashMap<Symbol<Type>, Boolean>();
        var pending = new ArrayDeque<Symbol<Type>>();
        for (Symbol<Type> candidate : state.superLoads.values()) {
            pending.add(candidate);
            while (!pending.isEmpty()) {
                Symbol<Type> dependency = pending.removeLast();
                if (visited.put(dependency, Boolean.TRUE) == null && findAOTLoadedClass(dependency) == null) {
                    Object entry = runtimeClasses.get(dependency);
                    if (entry instanceof Placeholder other && other.loadedClass == null) {
                        if (other.superLoads.containsKey(current)) {
                            return candidate;
                        }
                        pending.addAll(other.superLoads.values());
                    }
                }
            }
        }
        return fallback;
    }

    protected boolean isParallelClassLoader() {
        return isParallelClassLoader(getClassLoader());
    }

    private static boolean isParallelClassLoader(ClassLoader loader) {
        if (loader == null) {
            // The boot class loader is always considered parallel
            return true;
        }
        return SubstrateUtil.cast(loader, Target_java_lang_ClassLoader.class).parallelLockMap != null;
    }

    protected abstract Class<?> doLoadClass(Symbol<Type> type) throws ClassNotFoundException;

    protected abstract boolean loaderIsBootOrPlatform();

    public final Class<?> defineClass(Symbol<Type> typeOrNull, byte[] b, int off, int len, ClassDefinitionInfo info) {
        return defineClass(typeOrNull, b, off, len, info, null);
    }

    final Class<?> defineClass(Symbol<Type> typeOrNull, byte[] b, int off, int len, ClassDefinitionInfo info, String packageLocation) {
        RuntimeClassLoading.guaranteeClassLoadingAllowed(typeOrNull);
        if (getClassLoader() != null && !isParallelClassLoader()) {
            synchronized (getClassLoader()) {
                return defineClassInner(typeOrNull, b, off, len, info, packageLocation);
            }
        }
        return defineClassInner(typeOrNull, b, off, len, info, packageLocation);
    }

    private Class<?> defineClassInner(Symbol<Type> typeOrNull, byte[] b, int off, int len, ClassDefinitionInfo info, String packageLocation) {
        ParserKlass parsed = parseClass(typeOrNull, info, b, off, len);
        Symbol<Type> type = typeOrNull == null ? parsed.getType() : typeOrNull;
        assert typeOrNull == null || type == parsed.getType() || info.isHidden() : typeOrNull + " vs. " + parsed.getType();
        checkProhibitedPackage(parsed);
        if (info.addedToRegistry()) {
            checkDuplicateDefinition(type, parsed, info);
        }
        int typeID = TypeIDs.singleton().nextTypeId();
        if (info.isHidden()) {
            parsed = ParserKlass.forHiddenClass(parsed, typeOrNull, typeID, ClassRegistries.getParsingContext());
        }

        // Loading supertypes can invoke arbitrary Java code. Complete it before taking the define claim.
        // Track circularity by the original type, which hidden class supertypes can still reference.
        ResolvedSuperTypes superTypes = resolveSuperTypes(parsed, type);
        if (info.addedToRegistry()) {
            beginDefinition(type);
        }
        try {
            if (info.addedToRegistry()) {
                checkDuplicateDefinition(type, parsed, info);
            }
            Class<?> clazz;
            try {
                clazz = createClass(parsed, info, type, typeID, superTypes);
            } catch (ParserException.ClassFormatError error) {
                throw new ClassFormatError(error.getMessage());
            }
            if (info.addedToRegistry()) {
                registerClass(clazz, type, packageLocation);
            } else if (info.isStrongHidden()) {
                registerStrongHiddenClass(clazz);
            }
            traceDefine(info, getClassLoader(), clazz);
            return clazz;
        } finally {
            if (info.addedToRegistry()) {
                endDefinition(type);
            }
        }
    }

    private void checkDuplicateDefinition(Symbol<Type> type, ParserKlass parsed, ClassDefinitionInfo info) {
        if (findLoadedClass(type) != null) {
            String kind = Modifier.isInterface(parsed.getFlags()) ? "interface" : Modifier.isAbstract(parsed.getFlags()) ? "abstract class" : "class";
            throw new LinkageError("Loader " + ClassRegistries.loaderNameAndId(getClassLoader()) + " attempted duplicate " + kind + " definition for " + getExternalName(parsed, info) + ".");
        }
    }

    @BasedOnJDKFile("https://github.com/graalvm/labs-openjdk/blob/jvmci-25.6-b27/src/hotspot/share/classfile/systemDictionary.cpp#L1413-L1475")
    private void beginDefinition(Symbol<Type> type) {
        Thread current = Thread.currentThread();
        boolean interrupted = false;
        try {
            synchronized (loadingLock) {
                while (true) {
                    Placeholder state = getOrCreatePlaceholder(type);
                    if (state.definingThread == null) {
                        state.definingThread = current;
                        return;
                    }
                    if (state.definingThread == current) {
                        throw new ClassCircularityError(type.toString());
                    }
                    try {
                        loadingLock.wait();
                    } catch (InterruptedException ignored) {
                        interrupted = true;
                    }
                }
            }
        } finally {
            if (interrupted) {
                // Ensure callers can observe interrupts received while waiting for the definition claim.
                JavaThreads.restoreCurrentThreadInterrupt();
            }
        }
    }

    private void endDefinition(Symbol<Type> type) {
        synchronized (loadingLock) {
            Placeholder state = (Placeholder) runtimeClasses.get(type);
            assert state.definingThread == Thread.currentThread();
            state.definingThread = null;
            removeUnusedState(type, state);
            loadingLock.notifyAll();
        }
    }

    private void checkProhibitedPackage(ParserKlass parsed) {
        if (!loaderIsBootOrPlatform() && parsed.getName().toString().startsWith("java/")) {
            throw new SecurityException("Define class in prohibited package name: " + parsed.getName());
        }
    }

    private ParserKlass parseClass(Symbol<Type> typeOrNull, ClassDefinitionInfo info, byte[] b, int off, int len) {
        byte[] data = b;
        if (off != 0 || b.length != len) {
            if (len < 0) {
                throw new ArrayIndexOutOfBoundsException("Length " + len + " is negative");
            }
            if (off < 0 || off > b.length - len) {
                throw new ArrayIndexOutOfBoundsException("Array region " + off + ".." + ((long) off + len) + " out of bounds for length " + len);
            }
            data = Arrays.copyOfRange(data, off, off + len);
        }
        return parseClass(typeOrNull, info, data);
    }

    private ParserKlass parseClass(Symbol<Type> typeOrNull, ClassDefinitionInfo info, byte[] data) {
        boolean verifiable = RuntimeClassLoading.Options.ClassVerification.getValue().needsVerification(getClassLoader());
        try {
            return ClassfileParser.parse(ClassRegistries.getParsingContext(), new ClassfileStream(data, null), verifiable, loaderIsBootOrPlatform(), typeOrNull, info.isHidden(),
                            info.forceAllowVMAnnotations(), verifiable);
        } catch (ValidationException | ParserException.ClassFormatError validationOrBadFormat) {
            throw new ClassFormatError(validationOrBadFormat.getMessage());
        } catch (ParserException.UnsupportedClassVersionError unsupportedClassVersionError) {
            throw new UnsupportedClassVersionError(unsupportedClassVersionError.getMessage());
        } catch (ParserException.NoClassDefFoundError noClassDefFoundError) {
            throw new NoClassDefFoundError(noClassDefFoundError.getMessage());
        } catch (ParserException parserException) {
            throw VMError.shouldNotReachHere("Not a validation nor parser exception", parserException);
        }
    }

    private record ResolvedSuperTypes(Class<?> superClass, Class<?>[] superInterfaces) {
    }

    private ResolvedSuperTypes resolveSuperTypes(ParserKlass parsed, Symbol<Type> type) {
        Symbol<Type> superKlassType = parsed.getSuperKlass();
        assert superKlassType != null; // j.l.Object is always AOT
        // Load direct super interfaces
        Symbol<Type>[] superInterfacesTypes = parsed.getSuperInterfaces();
        Class<?>[] superInterfaces = superInterfacesTypes.length == 0 ? EMPTY_CLASS_ARRAY : new Class<?>[superInterfacesTypes.length];
        for (int i = 0; i < superInterfacesTypes.length; ++i) {
            superInterfaces[i] = loadSuperType(type, superInterfacesTypes[i]);
            if (!superInterfaces[i].isInterface()) {
                throw new IncompatibleClassChangeError("Class " + parsed.getType() + " cannot implement " + superInterfaces[i] + ", because it is not an interface");
            }
        }

        Class<?> superClass = loadSuperType(type, superKlassType);
        if (superClass.isInterface()) {
            throw new IncompatibleClassChangeError("Class " + parsed.getType() + " has interface " + superKlassType + " as super class");
        }
        if (Modifier.isFinal(superClass.getModifiers())) {
            throw new IncompatibleClassChangeError("Class " + parsed.getType() + " is a subclass of final class " + superKlassType);
        }
        return new ResolvedSuperTypes(superClass, superInterfaces);
    }

    private Class<?> createClass(ParserKlass parsed, ClassDefinitionInfo info, Symbol<Type> type, int typeID, ResolvedSuperTypes superTypes) {
        checkNotHybrid(parsed);
        Class<?> superClass = superTypes.superClass();
        Class<?>[] superInterfaces = superTypes.superInterfaces();
        ClassLoader classLoader = getClassLoader();
        ByteSequence pkgString = TypeSymbols.getRuntimePackage(type);
        Module module = findModule(pkgString);
        String externalName = getExternalName(parsed, info);
        CremaSupport.singleton().verifySuperAccesses(externalName, parsed.getName(), parsed.getFlags(), getClassLoader(), pkgString, module, superClass, superInterfaces);
        DynamicHub hub = CremaSupport.singleton().createHub(parsed, info, typeID, externalName, module, classLoader, superClass, superInterfaces);
        return DynamicHub.toClass(hub);
    }

    private Module findModule(ByteSequence pkgString) {
        ClassLoader classLoader = getClassLoader();
        Module module = ModuleNative.findModule(classLoader, pkgString.toString().replace('/', '.'));
        if (module == null) {
            if (classLoader == null) {
                return bootLoader.getUnnamedModule();
            } else {
                return classLoader.getUnnamedModule();
            }
        }
        return module;
    }

    private static void checkNotHybrid(ParserKlass parsed) {
        Attribute attribute = parsed.getAttribute(ParserNames.RuntimeVisibleAnnotations);
        if (attribute == null) {
            return;
        }
        ClassfileStream stream = new ClassfileStream(attribute.getData(), null);
        int count = stream.readU2();
        for (int j = 0; j < count; j++) {
            int typeIndex = ClassfileParser.parseAnnotation(stream);
            Symbol<?> annotType = parsed.getConstantPool().utf8At(typeIndex, "annotation type");
            if (SVMTypes.com_oracle_svm_guest_staging_hub_Hybrid.equals(annotType)) {
                throw new ClassFormatError("Cannot load @Hybrid classes at runtime");
            }
        }

    }

    private static String getExternalName(ParserKlass parsed, ClassDefinitionInfo info) {
        String externalName = MetaUtil.internalNameToJava(parsed.getType().toString(), true, true);
        if (info.isHidden()) {
            int idx = externalName.lastIndexOf('+');
            char[] chars = externalName.toCharArray();
            chars[idx] = '/';
            externalName = new String(chars);
        }
        return externalName;
    }

    public final Class<?> loadSuperType(Symbol<Type> name, Symbol<Type> superName) {
        Thread current = Thread.currentThread();
        synchronized (loadingLock) {
            Placeholder state = getOrCreatePlaceholder(name);
            if (state.superLoads.containsKey(current)) {
                throw new ClassCircularityError(name.toString());
            }
            state.superLoads.put(current, superName);
        }
        try (var _ = ClassLoading.allowArbitraryClassLoading()) {
            Class<?> superType = loadClass(superName);
            if (superType == null) {
                throw new NoClassDefFoundError(superName.toString());
            }
            return superType;
        } catch (ClassNotFoundException e) {
            NoClassDefFoundError error = new NoClassDefFoundError(superName.toString());
            error.initCause(e);
            throw error;
        } finally {
            synchronized (loadingLock) {
                Placeholder state = (Placeholder) runtimeClasses.get(name);
                Symbol<Type> previous = state.superLoads.remove(current);
                assert previous == superName;
                removeUnusedState(name, state);
                loadingLock.notifyAll();
            }
        }
    }

    private void registerClass(Class<?> clazz, Symbol<Type> type, String packageLocation) {
        synchronized (loadingLock) {
            Object entry = runtimeClasses.get(type);
            Class<?> previous = loadedClassOrNull(entry);
            if (previous != null && previous != clazz) {
                throw new LinkageError("Loader " + ClassRegistries.loaderNameAndId(getClassLoader()) + " initiated loading of different classes for " + type);
            }
            CremaSupport.singleton().recordLoadingConstraint(type, DynamicHub.fromClass(clazz), getClassLoader());
            if (packageLocation != null) {
                // Commit the package source in the same order as the definitions that supply it.
                recordPackageLocation(type, packageLocation);
            }
            if (entry instanceof Placeholder placeholder) {
                placeholder.loadedClass = clazz;
            } else {
                runtimeClasses.put(type, clazz);
            }
        }
    }

    /// Records a package source before publishing the class, while holding the registry lock.
    void recordPackageLocation(Symbol<Type> type, String location) {
        throw VMError.shouldNotReachHere("Unexpected package location " + location + " for class " + type);
    }

    private Placeholder getOrCreatePlaceholder(Symbol<Type> type) {
        assert Thread.holdsLock(loadingLock);
        Object entry = runtimeClasses.get(type);
        if (entry instanceof Placeholder placeholder) {
            return placeholder;
        }
        Placeholder placeholder = new Placeholder();
        placeholder.loadedClass = (Class<?>) entry;
        runtimeClasses.put(type, placeholder);
        return placeholder;
    }

    private void removeUnusedState(Symbol<Type> type, Placeholder state) {
        assert Thread.holdsLock(loadingLock);
        assert runtimeClasses.get(type) == state;
        if (state.loadingThread == null && state.definingThread == null && state.superLoads.isEmpty()) {
            if (state.loadedClass == null) {
                runtimeClasses.remove(type);
            } else {
                runtimeClasses.put(type, state.loadedClass);
            }
        }
    }

    private void registerStrongHiddenClass(Class<?> clazz) {
        synchronized (strongHiddenClasses) {
            strongHiddenClasses.add(clazz);
        }
    }

    private static void traceDefine(ClassDefinitionInfo info, ClassLoader loader, Class<?> clazz) {
        if (RuntimeClassLoading.Options.TraceClassLoading.getValue()) {
            DynamicHub hub = DynamicHub.fromClass(clazz);
            ResolvedJavaType interpreterType = DynamicHubUtils.getInterpreterType(hub);
            String className = interpreterType.toJavaName();
            String source = info.source;
            source = source == null ? "<unknown>" : source;
            Log.log().string(traceMessage(className, loader, source, "load")).newline();
        }
        if (RuntimeClassLoading.Options.LogClassLoadingCauseFor.getValue() != null) {
            String className = DynamicHubUtils.getInterpreterType(DynamicHub.fromClass(clazz)).toJavaName();
            String pattern = RuntimeClassLoading.Options.LogClassLoadingCauseFor.getValue();
            if (pattern.equals("*") || className.contains(pattern)) {
                Log.log().string("[class,load,cause] Java stack when loading ").string(className).newline();
                StackTraceElement[] stackTrace = getCurrentStackTrace();
                for (StackTraceElement stackTraceElement : stackTrace) {
                    Log.log().string("[class,load,cause]   at ").string(stackTraceElement.toString()).newline();
                }
            }
        }
    }

    private static StackTraceElement[] getCurrentStackTrace() {
        return new Throwable().getStackTrace();
    }

    public static String traceMessage(String className, ClassLoader loader, String source, String... prefixes) {
        boolean includeSource = source != null && !source.isEmpty();
        // Note: This already wraps the name in single quotation mark (').
        String loaderDesc = ClassRegistries.loaderNameAndId(loader);
        return "[class," + String.join(",", prefixes) + "] " + className + " loader=" + loaderDesc + (includeSource ? " source='" + source + "'" : "");
    }

    /// Retains loading state until all loads, definitions and superclass resolutions finish.
    /// Publication can happen before that cleanup: loadedClass is volatile for registry readers
    /// that do not acquire loadingLock. All other fields are guarded by loadingLock.
    static final class Placeholder {
        volatile Class<?> loadedClass;
        private Thread loadingThread;
        private Thread definingThread;
        private final Map<Thread, Symbol<Type>> superLoads = new IdentityHashMap<>();
    }
}
