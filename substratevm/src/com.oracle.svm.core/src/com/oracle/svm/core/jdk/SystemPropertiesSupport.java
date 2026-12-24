/*
 * Copyright (c) 2015, 2025, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.core.jdk;

import static jdk.graal.compiler.options.LibGraalSupport.LIBGRAAL_SETTING_PROPERTY_PREFIX;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.graalvm.nativeimage.ImageInfo;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.ProcessProperties;
import org.graalvm.nativeimage.hosted.RuntimeSystemProperties;
import org.graalvm.nativeimage.impl.ProcessPropertiesSupport;
import org.graalvm.nativeimage.impl.RuntimeSystemPropertiesSupport;

import com.oracle.svm.core.FutureDefaultsOptions;
import com.oracle.svm.core.OS;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.SubstrateTarget;
import com.oracle.svm.core.VM;
import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.c.locale.LocaleSupport;
import com.oracle.svm.core.hub.registry.ClassRegistries;
import com.oracle.svm.core.imagelayer.ImageLayerBuildingSupport;
import com.oracle.svm.core.imagelayer.LayeredFoldResolver;
import com.oracle.svm.core.jdk.localization.DefaultCharsetSingleton;
import com.oracle.svm.core.jdk.localization.LocalizationSupport;
import com.oracle.svm.core.libjvm.LibJVMSupport;
import com.oracle.svm.guest.staging.core.graal.KnownIntrinsics;
import com.oracle.svm.shared.NeverInline;
import com.oracle.svm.guest.staging.log.Log;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.graal.compiler.api.replacements.Fold;
import jdk.graal.compiler.options.LibGraalSupport;

/**
 * This class maintains the system properties at run time.
 *
 * Some of the standard system properties can just be taken from the image generator, see
 * {@link #HOSTED_PROPERTIES}. Other system properties need to be computed at run time. However, we
 * want to do the computation lazily to reduce the startup cost. For example, getting the current
 * working directory is quite expensive. We initialize such a property either when it is explicitly
 * accessed, or when all properties are accessed.
 */
public abstract class SystemPropertiesSupport implements RuntimeSystemPropertiesSupport {

    private static final String FILE_ENCODING = "file.encoding";
    private static final String NATIVE_ENCODING = "native.encoding";
    private static final String SUN_JNU_ENCODING = "sun.jnu.encoding";
    private static final String FILE_ENCODING_COMPAT = "COMPAT";

    /** System properties that are taken from the VM hosting the image generator. */
    @Platforms(Platform.HOSTED_ONLY.class) //
    private static final String[] HOSTED_PROPERTIES = {
                    "java.version",
                    "java.version.date",
                    "java.class.version",
                    "java.runtime.version",
                    "java.specification.name",
                    "java.specification.vendor",
                    "java.specification.version",
                    "java.specification.maintenance.version",
                    "java.vm.specification.name",
                    "java.vm.specification.vendor",
                    "java.vm.specification.version",
                    /*
                     * We do not support cross-compilation for now. Separators might also be cached
                     * in other classes, so changing them would be tricky.
                     */
                    "line.separator",
                    "path.separator",
                    "file.separator",
                    /* Platform Unicode byte order. */
                    "sun.io.unicode.encoding",
                    /* For our convenience for now. */
                    FILE_ENCODING,
                    SUN_JNU_ENCODING,
                    NATIVE_ENCODING,
                    "stdout.encoding",
                    "stderr.encoding",
                    "stdin.encoding",
    };

    /** System properties that are computed at run time on first access. */
    private final Map<String, LazySystemProperty> lazySystemProperties = new HashMap<>();
    /**
     * Initial system property values after parsing command line options at run time. Changes by the
     * application (e.g., via {@link System#setProperties}) do not affect this map. Note that this
     * map must not contain any null values (see usages on the libgraal-side).
     */
    private final Map<String, String> initialProperties = new ConcurrentHashMap<>();
    /** Read-only wrapper for the initial system property values. */
    private final Map<String, String> readOnlyInitialProperties = Collections.unmodifiableMap(initialProperties);

    private Properties currentProperties = new Properties();
    private boolean allPropertiesInitialized;
    private volatile boolean runtimeEncodingInitialized;
    private volatile String runtimeNativeEncoding;

    @Fold(resolver = LayeredFoldResolver.InitialLayer.class)
    public static SystemPropertiesSupport singleton() {
        return ImageSingletons.lookup(SystemPropertiesSupport.class);
    }

    @Platforms(Platform.HOSTED_ONLY.class)
    @SuppressWarnings("this-escape")
    protected SystemPropertiesSupport(boolean compatibilityMode) {
        for (String key : HOSTED_PROPERTIES) {
            String value = System.getProperty(key);
            if (value != null) {
                initializeProperty(key, value);
            }
        }

        initializeProperty("java.runtime.name", "GraalVM Runtime Environment");

        VM vm = ImageSingletons.lookup(VM.class);
        initializeProperty("java.vendor", vm.vendor);
        initializeProperty("java.vendor.url", vm.vendorUrl);
        initializeProperty("java.vendor.version", vm.vendorVersion);
        assert vm.info.equals(vm.info.toLowerCase(Locale.ROOT)) : "java.vm.info should not contain uppercase characters: " + vm.info;
        initializeProperty("java.vm.info", vm.info);
        initializeProperty("java.vm.name", "Substrate VM");
        initializeProperty("java.vm.vendor", vm.vendor);
        initializeProperty("java.vm.version", vm.version);

        initializeProperty("java.class.path", "");

        initializeProperty("sun.arch.data.model", Integer.toString(SubstrateTarget.getWordKind().getBitCount()));

        ArrayList<LazySystemProperty> lazyProperties = new ArrayList<>();
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.NAME, this::userNameValue));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.HOME, this::userHomeValue));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.DIR, this::userDirValue));
        lazyProperties.add(new LazySystemProperty("java.home", this::javaHomeValue));
        lazyProperties.add(new LazySystemProperty("java.io.tmpdir", this::javaIoTmpdirValue));
        lazyProperties.add(new LazySystemProperty("java.library.path", this::javaLibraryPathValue));
        lazyProperties.add(new LazySystemProperty("sun.boot.library.path", this::sunBootLibraryPathValue));
        lazyProperties.add(new LazySystemProperty("os.version", this::osVersionValue));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.LANGUAGE, () -> LocaleSupport.singleton().getLocale().language()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.LANGUAGE_DISPLAY, () -> LocaleSupport.singleton().getLocale().displayLanguage()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.LANGUAGE_FORMAT, () -> LocaleSupport.singleton().getLocale().formatLanguage()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.SCRIPT, () -> LocaleSupport.singleton().getLocale().script()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.SCRIPT_DISPLAY, () -> LocaleSupport.singleton().getLocale().displayScript()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.SCRIPT_FORMAT, () -> LocaleSupport.singleton().getLocale().formatScript()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.COUNTRY, () -> LocaleSupport.singleton().getLocale().country()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.COUNTRY_DISPLAY, () -> LocaleSupport.singleton().getLocale().displayCountry()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.COUNTRY_FORMAT, () -> LocaleSupport.singleton().getLocale().formatCountry()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.VARIANT, () -> LocaleSupport.singleton().getLocale().variant()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.VARIANT_DISPLAY, () -> LocaleSupport.singleton().getLocale().displayVariant()));
        lazyProperties.add(new LazySystemProperty(UserSystemProperty.VARIANT_FORMAT, () -> LocaleSupport.singleton().getLocale().formatVariant()));

        if (!compatibilityMode) {
            initializeNonStandardProperties(lazyProperties);
        }

        String targetName = System.getProperty("svm.targetName");
        if (targetName != null) {
            initializeProperty("os.name", targetName);
        } else {
            lazyProperties.add(new LazySystemProperty("os.name", this::osNameValue));
        }

        String targetArch = System.getProperty("svm.targetArch");
        if (targetArch != null) {
            initializeProperty("os.arch", targetArch);
        } else if (Platform.includedIn(Platform.DARWIN.class)) {
            /* On Darwin, we need to use the hosted value to be consistent with HotSpot. */
            initializeProperty("os.arch", System.getProperty("os.arch"));
        } else {
            initializeProperty("os.arch", ImageSingletons.lookup(Platform.class).getArchitecture());
        }

        /* Register all lazy properties. */
        for (LazySystemProperty property : lazyProperties) {
            assert !initialProperties.containsKey(property.getKey());
            assert !currentProperties.containsKey(property.getKey());

            lazySystemProperties.put(property.getKey(), property);
        }
    }

    private void initializeNonStandardProperties(ArrayList<LazySystemProperty> lazyProperties) {
        initializeProperty(ImageInfo.PROPERTY_IMAGE_CODE_KEY, ImageInfo.PROPERTY_IMAGE_CODE_VALUE_RUNTIME);

        for (String futureDefault : FutureDefaultsOptions.getFutureDefaults()) {
            initializeProperty(FutureDefaultsOptions.SYSTEM_PROPERTY_PREFIX + futureDefault, Boolean.TRUE.toString());
        }
        for (String futureDefault : FutureDefaultsOptions.getRetiredFutureDefaults()) {
            initializeProperty(FutureDefaultsOptions.SYSTEM_PROPERTY_PREFIX + futureDefault, Boolean.TRUE.toString());
        }

        if (ImageLayerBuildingSupport.buildingImageLayer()) {
            lazyProperties.add(new LazySystemProperty(ImageInfo.PROPERTY_IMAGE_KIND_KEY, () -> ImageKindInfoSingleton.singleton().getImageKindInfoProperty()));
        } else {
            initializeProperty(ImageInfo.PROPERTY_IMAGE_KIND_KEY, System.getProperty(ImageInfo.PROPERTY_IMAGE_KIND_KEY));
        }
    }

    /**
     * Initializes a system property at build-time or during VM startup from external input (e.g.,
     * command line arguments).
     */
    @Override
    public void initializeProperty(String key, String value) {
        VMError.guarantee(key != null, "The key for a system property must not be null.");
        VMError.guarantee(value != null, "System property must have a non-null value.");

        if (runtimeEncodingInitialized && (NATIVE_ENCODING.equals(key) || SUN_JNU_ENCODING.equals(key))) {
            return;
        }

        String normalizedValue = normalizeInitialPropertyValue(key, value);

        initialProperties.put(key, normalizedValue);
        currentProperties.setProperty(key, normalizedValue);

        /*
         * If there is a lazy system property, then mark it as initialized to ensure that the lazy
         * initialization code is not executed at run-time.
         */
        LazySystemProperty property = lazySystemProperties.get(key);
        if (property != null) {
            property.markAsInitialized();
        }
    }

    private String normalizeInitialPropertyValue(String key, String value) {
        if (FILE_ENCODING.equals(key) && FILE_ENCODING_COMPAT.equals(value)) {
            if (SubstrateUtil.HOSTED) {
                return value;
            }

            initializeRuntimeEncoding();
            Charset charset = LocalizationSupport.lookupCharset(runtimeNativeEncoding);
            VMError.guarantee(charset != null, "The selected native encoding must be available in the image.");
            DefaultCharsetSingleton.singleton().setDefaultCharset(charset);
            return runtimeNativeEncoding;
        }
        return value;
    }

    /**
     * Selects the native encoding for the execution environment when file.encoding=COMPAT is
     * requested during runtime option parsing. The locale has already been initialized, and static
     * JDK properties and JNI encoding support have not been initialized yet.
     */
    private synchronized void initializeRuntimeEncoding() {
        if (runtimeEncodingInitialized) {
            return;
        }

        String expectedEncoding = LocaleSupport.getNativeEncoding();
        Charset selectedCharset = LocalizationSupport.lookupCharset(expectedEncoding);
        boolean useDetectedEncoding = selectedCharset != null;
        if (!useDetectedEncoding) {
            selectedCharset = DefaultCharsetSingleton.singleton().getDefaultCharset();
            if (expectedEncoding != null) {
                // Checkstyle: Allow raw info or warning printing - begin
                Log log = Log.log().string("Warning: The expected native.encoding '").string(expectedEncoding)
                                .string("' is unavailable in this image. Using '").string(selectedCharset.name()).string("' instead.").newline();
                log.string("If this encoding is supported by the JDK, rebuild with -H:DefaultCharset=").string(expectedEncoding)
                                .string(" or -H:+AddAllCharsets.").newline();
                // Checkstyle: Allow raw info or warning printing - end
            }
        }

        runtimeNativeEncoding = useDetectedEncoding ? expectedEncoding : selectedCharset.name();
        initializeProperty(NATIVE_ENCODING, runtimeNativeEncoding);
        initializeProperty(SUN_JNU_ENCODING, runtimeNativeEncoding);
        runtimeEncodingInitialized = true;
    }

    public Map<String, String> getInitialProperties() {
        ensureAllPropertiesInitialized();
        return readOnlyInitialProperties;
    }

    public String getInitialProperty(String key) {
        return getInitialProperty(key, true);
    }

    public String getInitialProperty(String key, boolean initializeLazyProperty) {
        if (initializeLazyProperty) {
            ensurePropertyInitialized(key);
        }
        return initialProperties.get(key);
    }

    public String getInitialProperty(String key, String defaultValue) {
        String value = getInitialProperty(key);
        return value != null ? value : defaultValue;
    }

    public Properties getCurrentProperties() {
        ensureAllPropertiesInitialized();
        return currentProperties;
    }

    public void setCurrentProperties(Properties props) {
        ensureAllPropertiesInitialized();
        if (props == null) {
            /* Reset to initial values. */
            Properties newProps = new Properties();
            for (Map.Entry<String, String> e : initialProperties.entrySet()) {
                String value = e.getValue();
                newProps.setProperty(e.getKey(), value);
            }
            currentProperties = newProps;
        } else {
            currentProperties = props;
        }
    }

    protected String getCurrentProperty(String key) {
        ensurePropertyInitialized(key);
        return currentProperties.getProperty(key);
    }

    protected String getCurrentProperty(String key, String defaultValue) {
        String value = getCurrentProperty(key);
        return value != null ? value : defaultValue;
    }

    /// Reads the configured value for VM operations that cannot call an application-supplied
    /// Properties override. Follow the stored defaults just as Properties.getProperty does.
    String getCurrentPropertyWithoutOverrides(String key) {
        ensurePropertyInitialized(key);
        Properties properties = currentProperties;
        var seen = new IdentityHashMap<Properties, Boolean>();
        while (properties != null && seen.put(properties, Boolean.TRUE) == null) {
            var stored = SubstrateUtil.cast(properties, Target_java_util_Properties.class);
            Object value = stored.map.get(key);
            if (value instanceof String stringValue) {
                return stringValue;
            }
            properties = stored.defaults;
        }
        return null;
    }

    public String setCurrentProperty(String key, String value) {
        ensurePropertyInitialized(key);
        return (String) currentProperties.setProperty(key, value);
    }

    public String clearCurrentProperty(String key) {
        ensurePropertyInitialized(key);
        return (String) currentProperties.remove(key);
    }

    private void ensureAllPropertiesInitialized() {
        if (!allPropertiesInitialized) {
            initializeAllProperties();
        }
    }

    private synchronized void initializeAllProperties() {
        if (allPropertiesInitialized) {
            return;
        }

        for (var entry : lazySystemProperties.entrySet()) {
            LazySystemProperty property = entry.getValue();
            initializeProperty(property);
        }

        /*
         * No memory barrier is needed here (same reasoning as for
         * LazySystemProperty.markAsInitialized()).
         */
        allPropertiesInitialized = true;
    }

    /**
     * If the current image being built is libgraal, sets a runtime system property used to describe
     * some aspect of the libgraal image configuration.
     *
     * @see LibGraalSupport#LIBGRAAL_SETTING_PROPERTY_PREFIX
     */
    public void setLibGraalRuntimeProperty(String name, String value) {
        if (!SubstrateOptions.LibGraalClassLoader.getValue().isEmpty()) {
            RuntimeSystemProperties.register(LIBGRAAL_SETTING_PROPERTY_PREFIX + name, value);
        }
    }

    private void ensurePropertyInitialized(String key) {
        if (allPropertiesInitialized) {
            return;
        }

        LazySystemProperty property = lazySystemProperties.get(key);
        if (property != null && !property.isInitialized()) {
            initializeProperty(property);
        }
    }

    private synchronized void initializeProperty(LazySystemProperty property) {
        if (property.isInitialized()) {
            return;
        }

        String key = property.getKey();
        String value = property.computeValue();
        if (value != null) {
            currentProperties.put(key, value);
            initialProperties.put(key, value);
        }

        /* Publish the value. */
        property.markAsInitialized();
    }

    // Platform-specific subclasses compute the actual values lazily at run time.

    protected abstract String userNameValue();

    protected abstract String userHomeValue();

    protected abstract String userDirValue();

    protected abstract String osNameValue();

    protected abstract String osVersionValue();

    @NeverInline("Reads the return address.")
    private String javaHomeValue() {
        if (!ImageSingletons.contains(LibJVMSupport.class)) {
            return null;
        }
        if (!SubstrateOptions.SharedLibrary.getValue()) {
            throw VMError.shouldNotReachHere("Invalid " + jvmLibName() + " image. Not a shared library image.");
        }
        var objectFileStr = ImageSingletons.lookup(ProcessPropertiesSupport.class).getObjectFile(KnownIntrinsics.readReturnAddress());
        if (objectFileStr == null) {
            throw VMError.shouldNotReachHere("Unable to get path to " + jvmLibName() + " image.");
        }
        if (!pathEndsWithName(objectFileStr, jvmLibName())) {
            throw VMError.shouldNotReachHere("Invalid name for a " + jvmLibName() + " image: " + objectFileStr);
        }
        /*
         * Avoid java.io.File / java.nio.file.Path here. Initializing those classes needs system
         * properties that can recursively query java.home. The path comes from the loaded libjvm
         * object file on the current platform, so the platform separator is enough.
         */
        String svmDirectory = parentPath(objectFileStr); // <java.home>/{lib|bin}/svm
        String libDirectory = parentPath(svmDirectory); // <java.home>/{lib|bin}
        String javaHome = parentPath(libDirectory); // <java.home>
        if (javaHome == null) {
            throw VMError.shouldNotReachHere("Unable to determine java.home for " + objectFileStr);
        }
        return javaHome;
    }

    private String sunBootLibraryPathValue() {
        if (!ClassRegistries.respectClassLoader()) {
            return null;
        }
        return getBootLibraryPath();
    }

    /**
     * Returns the directory containing the current image's run-time libraries. This is independent
     * of whether the image respects class-loader hierarchy because it is also needed to load a
     * dynamically linked {@code libjava} during isolate startup.
     */
    @NeverInline("Reads the return address.")
    String getBootLibraryPath() {
        /*
         * Avoid java.io.File / java.nio.file.Path here. Initializing those classes needs system
         * properties that can recursively query java.home. The path comes from the loaded libjvm
         * object file on the current platform, so the platform separator is enough.
         */
        String objectFileStr = !SubstrateOptions.SharedLibrary.getValue() ? ProcessProperties.getExecutableName()
                        : ImageSingletons.lookup(ProcessPropertiesSupport.class).getObjectFile(KnownIntrinsics.readReturnAddress());
        if (objectFileStr == null) {
            return null;
        }
        if (!ImageSingletons.contains(LibJVMSupport.class)) {
            // This is not libjvm, use the image directory
            return parentPath(objectFileStr);
        }
        if (!pathEndsWithName(objectFileStr, jvmLibName())) {
            throw VMError.shouldNotReachHere("Invalid name for a " + jvmLibName() + " image: " + objectFileStr);
        }
        String svmDirectory = parentPath(objectFileStr); // <java.home>/{lib|bin}/svm
        String libDirectory = parentPath(svmDirectory); // <java.home>/{lib|bin}
        if (libDirectory == null) {
            throw VMError.shouldNotReachHere("Unable to determine sun.boot.library.path for " + objectFileStr);
        }
        return libDirectory;
    }

    protected String jvmLibName() {
        throw VMError.shouldNotReachHere("System property java.home is not supported in this configuration");
    }

    private static boolean pathEndsWithName(String path, String name) {
        int nameStart = path.lastIndexOf(pathSeparator()) + 1;
        return path.regionMatches(nameStart, name, 0, name.length()) && nameStart + name.length() == path.length();
    }

    private static String parentPath(String path) {
        if (path == null) {
            return null;
        }
        char separator = pathSeparator();
        int separatorIndex = path.lastIndexOf(separator);
        if (separatorIndex < 0) {
            return null;
        }
        boolean isRoot = separatorIndex == 0 || (separator == '\\' && separatorIndex == 2 && path.charAt(1) == ':');
        return path.substring(0, separatorIndex + (isRoot ? 1 : 0));
    }

    static String joinPath(String directory, String file) {
        if (directory.endsWith(String.valueOf(pathSeparator()))) {
            return directory + file;
        }
        return directory + pathSeparator() + file;
    }

    private static char pathSeparator() {
        return OS.getCurrent() == OS.WINDOWS ? '\\' : '/';
    }

    protected abstract String javaIoTmpdirValue();

    protected abstract String javaLibraryPathValue();

    private static class LazySystemProperty {
        private final String key;
        private final Supplier<String> supplier;

        private boolean initialized;

        @Platforms(Platform.HOSTED_ONLY.class)
        LazySystemProperty(String key, Supplier<String> supplier) {
            this.key = key;
            this.supplier = supplier;
        }

        public String getKey() {
            return key;
        }

        public boolean isInitialized() {
            return initialized;
        }

        public String computeValue() {
            return supplier.get();
        }

        /**
         * No memory barrier is needed here because the involved maps ({@link #initialProperties}
         * and {@link #currentProperties}) already use acquire/release semantics when a value is
         * added or accessed.
         */
        public void markAsInitialized() {
            initialized = true;
        }
    }
}

@TargetClass(Properties.class)
final class Target_java_util_Properties {
    @Alias volatile ConcurrentHashMap<Object, Object> map;
    @Alias volatile Properties defaults;
}
