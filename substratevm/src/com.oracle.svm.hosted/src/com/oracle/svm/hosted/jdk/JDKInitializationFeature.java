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
package com.oracle.svm.hosted.jdk;

import java.security.CodeSource;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.impl.InternalPlatform;
import com.oracle.svm.util.JVMCIRuntimeClassInitializationSupport;

import com.oracle.graal.pointsto.meta.AnalysisField;
import com.oracle.graal.pointsto.meta.AnalysisMetaAccess;
import com.oracle.svm.core.FutureDefaultsOptions;
import com.oracle.svm.core.OS;
import com.oracle.svm.core.ParsingReason;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.hub.RuntimeClassLoading;
import com.oracle.svm.core.jdk.JNIRegistrationUtil;
import com.oracle.svm.guest.staging.jdk.ProtectionDomainSupport;
import com.oracle.svm.hosted.FeatureImpl;
import com.oracle.svm.hosted.classinitialization.ClassInitializationSupport;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.util.GuestAccess;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.dynamicaccess.JVMCIRuntimeJNIAccess;

import jdk.graal.compiler.nodes.ValueNode;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderConfiguration;
import jdk.graal.compiler.nodes.graphbuilderconf.GraphBuilderContext;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugin;
import jdk.graal.compiler.nodes.graphbuilderconf.InvocationPlugins;
import jdk.graal.compiler.nodes.util.ConstantFoldUtil;
import jdk.graal.compiler.phases.util.Providers;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;

@AutomaticallyRegisteredFeature
public class JDKInitializationFeature extends JNIRegistrationUtil implements InternalFeature {
    private static final String JDK_CLASS_REASON = "Core JDK classes are initialized at build time";

    @Override
    public void duringSetup(DuringSetupAccess access) {
        initializeAtRunTime(access, "java.util.zip.Inflater", "java.util.zip.Deflater");
        /* These classes have class initializers that lazily load the zip library. */
        initializeAtRunTime(access, "java.util.zip.Adler32", "java.util.zip.CRC32");
        initializeAtRunTime(access, "sun.net.www.protocol.jar.JarFileFactory", "sun.net.www.protocol.jar.JarURLConnection");
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        JVMCIRuntimeClassInitializationSupport rci = JVMCIRuntimeClassInitializationSupport.singleton();
        rci.initializeAtBuildTime("com.sun.java.util.jar.pack", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("com.sun.management", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("com.sun.naming.internal", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("com.sun.net.ssl", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("com.sun.nio.file", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("com.sun.nio.sctp", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("com.sun.nio.zipfs", JDK_CLASS_REASON);

        rci.initializeAtBuildTime("java.io", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("java.lang", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("java.math", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("java.net", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("java.nio", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("java.text", JDK_CLASS_REASON);
        if (FutureDefaultsOptions.resourceBundlesInitializedAtRunTime()) {
            rci.initializeAtRunTime("java.text.BreakIterator", FutureDefaultsOptions.RUN_TIME_INITIALIZE_RESOURCE_BUNDLES_REASON);
            rci.initializeAtRunTime("java.text.BreakIterator$BreakIteratorCache", FutureDefaultsOptions.RUN_TIME_INITIALIZE_RESOURCE_BUNDLES_REASON);
        }
        rci.initializeAtBuildTime("java.time", JDK_CLASS_REASON);
        // see HijrahChronologyFeature for more details
        rci.initializeAtBuildTime("java.time.chrono.HijrahChronology", "Needs to be fully initialized at build time");
        rci.initializeAtBuildTime("java.util", JDK_CLASS_REASON);
        rci.initializeAtRunTime("java.util.concurrent.SubmissionPublisher", "Executor service must be recomputed");

        rci.initializeAtBuildTime("java.beans.Introspector", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("java.beans.Introspector$1", JDK_CLASS_REASON);

        rci.initializeAtBuildTime("javax.annotation.processing", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("javax.lang.model", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("javax.management", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("javax.naming", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("javax.net", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("javax.tools", JDK_CLASS_REASON);

        rci.initializeAtBuildTime("jdk.management.jfr.internal.FlightRecorderMXBeanProvider$SingleMBeanComponent", "Ends up in the image heap with -H:Preserve=all");

        rci.initializeAtBuildTime("jdk.internal", JDK_CLASS_REASON);
        // FileSystemImpl loads management_agent in its static initializer.
        rci.initializeAtRunTime("jdk.internal.agent.FileSystemImpl", "Loads the management_agent library at run time");
        rci.initializeAtBuildTime("jdk.jfr", "Needed for Native Image substitutions");
        rci.initializeAtRunTime("jdk.jfr.snippets.Snippets$HelloWorld", "Fails build-time initialization");
        rci.initializeAtRunTime("jdk.jfr.snippets.Snippets$HTTPPostRequest", "Fails build-time initialization");
        rci.initializeAtRunTime("jdk.jfr.snippets.Snippets$TransactionBlocked", "Fails build-time initialization");
        rci.initializeAtRunTime("jdk.jfr.snippets.Snippets$HTTPGetRequest", "Fails build-time initialization");
        rci.initializeAtBuildTime("jdk.net", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("jdk.nio", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("jdk.vm.ci", "Native Image classes are always initialized at build time");

        rci.initializeAtBuildTime("sun.invoke", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.launcher", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.management", JDK_CLASS_REASON);
        rci.initializeAtRunTime("sun.management.ManagementFactoryHelper$PlatformLoggingImpl", "Holds instances of LoggingMXBeanAccess");
        rci.initializeAtBuildTime("sun.misc", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.net", JDK_CLASS_REASON);

        rci.initializeAtBuildTime("sun.nio", JDK_CLASS_REASON);
        if (OS.WINDOWS.isCurrent()) {
            rci.initializeAtRunTime("sun.nio.ch.PipeImpl", "Contains SecureRandom reference, therefore can't be included in the image heap");
        } else {
            rci.initializeAtRunTime("sun.nio.ch.UnixAsynchronousSocketChannelImpl", "Runtime-loaded asynchronous sockets need runtime native-dispatcher state");
        }
        rci.initializeAtRunTime("sun.nio.ch.AsynchronousChannelGroupImpl", "Default asynchronous channel group state is runtime process specific");

        rci.initializeAtRunTime("sun.net.PortConfig", "Calls PortConfig.getLower0() and PortConfig.getUpper0()");

        /*
         * In the cases that java.io.ObjectInputFilter$Config#serialFilter field is needed, this
         * class needs to be initialized. Field is initialized in the static block of the Config
         * class in runtime, so we need to initialize class at run time. This change also makes us
         * create substitution for jdkSerialFilterFactory in the
         * com.oracle.svm.core.jdk.Target_jdk_internal_util_StaticProperty.
         */
        rci.initializeAtRunTime("java.io.ObjectInputFilter$Config", "Field filter have to be initialized at runtime");

        rci.initializeAtRunTime("sun.nio.ch.DevPollArrayWrapper", "Calls IOUtil.fdLimit()");
        rci.initializeAtRunTime("sun.nio.ch.EPoll", "Calls EPoll.eventSize(), EPoll.eventsOffset() and EPoll.dataOffset()");
        rci.initializeAtRunTime("sun.nio.ch.EPollSelectorImpl", "Calls IOUtil.fdLimit()");
        rci.initializeAtRunTime("sun.nio.ch.EventPortSelectorImpl", "Calls IOUtil.fdLimit()");
        rci.initializeAtRunTime("sun.nio.fs.LinuxWatchService$Poller", "LinuxWatchService.eventSize() and LinuxWatchService.eventOffsets()");

        rci.initializeAtBuildTime("sun.reflect", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.mscapi", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.text", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.util", JDK_CLASS_REASON);
        if (FutureDefaultsOptions.resourceBundlesInitializedAtRunTime()) {
            if (RuntimeClassLoading.isSupported()) {
                /*
                 * Without runtime class loading, PropertyResourceBundle is covered by the existing
                 * java.util build-time initialization policy and by statically registered bundle
                 * metadata. Runtime class loading can execute the JDK PropertyResourceBundle path
                 * for classes loaded after image build, so only those images need its cache state in
                 * the runtime process.
                 */
                rci.initializeAtRunTime("java.util.PropertyResourceBundle", FutureDefaultsOptions.RUN_TIME_INITIALIZE_RESOURCE_BUNDLES_REASON);
                rci.initializeAtRunTime("com.sun.org.apache.xerces.internal.dom.DOMMessageFormatter", "Holds java.util.PropertyResourceBundle which might not be initialized at build-time");
            }
            rci.initializeAtRunTime("sun.util.locale.provider.LocaleProviderAdapter", FutureDefaultsOptions.RUN_TIME_INITIALIZE_RESOURCE_BUNDLES_REASON);
            rci.initializeAtRunTime("sun.util.locale.provider.LocaleServiceProviderPool", FutureDefaultsOptions.RUN_TIME_INITIALIZE_RESOURCE_BUNDLES_REASON);
            rci.initializeAtRunTime("sun.util.locale.provider.LocaleServiceProviderPool$AllAvailableLocales", FutureDefaultsOptions.RUN_TIME_INITIALIZE_RESOURCE_BUNDLES_REASON);
        }

        /* Minor fixes to make the list work */
        rci.initializeAtRunTime("com.sun.naming.internal.ResourceManager$AppletParameter", "Initializes AWT");
        rci.initializeAtBuildTime("java.awt.font.TextAttribute", "Required for sun.text.bidi.BidiBase.NumericShapings");
        rci.initializeAtBuildTime("java.awt.font.NumericShaper", "Required for sun.text.bidi.BidiBase.NumericShapings");
        rci.initializeAtBuildTime("java.awt.font.JavaAWTFontAccessImpl", "Required for sun.text.bidi.BidiBase.NumericShapings");
        rci.initializeAtRunTime("sun.awt.X11.XDragAndDropProtocols", "Initializes X11 peer state");
        rci.initializeAtRunTime("sun.awt.X11.XRootWindow$LazyHolder", "Initializes the X11 root window");
        rci.initializeAtRunTime("sun.awt.screencast.ScreencastHelper", "Loads native libraries and initializes AWT");
        rci.initializeAtRunTime("sun.awt.screencast.ScreencastHelper$TimerHolder", "Starts a timer thread");
        rci.initializeAtRunTime("sun.awt.screencast.TokenStorage", "Creates a file watcher and captures host-specific token storage");
        rci.initializeAtRunTime("sun.font.HBShaper", "Contains native memory segments");

        /* FileSystemProviders related */
        if (FutureDefaultsOptions.fileSystemProvidersInitializedAtRunTime()) {
            rci.initializeAtRunTime("java.nio.file.spi", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);
            rci.initializeAtRunTime("sun.nio.fs", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);
            /* Extended*Option need to be registered at run time. */
            rci.initializeAtRunTime("com.sun.nio.file", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);
            /* Static references to ExtendedOptions. Needs to be run-time initialized. */
            rci.initializeAtRunTime("jdk.internal.misc.FileSystemOption", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);

            rci.initializeAtRunTime("java.nio.file.FileSystems", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);
            rci.initializeAtRunTime("java.nio.file.FileSystems$DefaultFileSystemHolder", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);

            rci.initializeAtRunTime("java.util.zip.ZipFile$Source", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);
            rci.initializeAtRunTime("java.util.zip.ZipFile$Source", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);

            rci.initializeAtRunTime("java.io.FileSystem", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);
            rci.initializeAtRunTime("java.io.FileSystem$CurrentWorkingDirectoryHolder", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);
            rci.initializeAtRunTime("java.io.UnixFileSystem", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);
            rci.initializeAtRunTime("java.io.WindowsFileSystem", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);

            /* Holder for the default file system. */
            rci.initializeAtRunTime("com.oracle.svm.core.jdk.runtimeinit.DefaultFileSystemHolder", FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON);

            /*
             * The following need to be build-time initialized because they can end up in the image
             * heap. There are substitutions to patch the links to run-time initialized classes like
             * FileSystem or FileSystemProvider.
             */

            /*
             * Require explicit initializeAtBuildTime because the sun.nio.fs is registered for
             * run-time initialization.
             */
            rci.initializeAtBuildTime("sun.nio.fs.UnixPath", "Allow UnixPath objects in the image heap (" + FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON + ")");
            rci.initializeAtBuildTime("sun.nio.fs.WindowsPath", "Allow WindowsPath objects in the image heap (" + FutureDefaultsOptions.RUN_TIME_INITIALIZE_FILE_SYSTEM_PROVIDERS_REASON + ")");
        }

        /* XML-related */
        if (FutureDefaultsOptions.xmlInitializedAtRunTime()) {
            /*
             * The java.xml and java.xml.crypto classes are initialized at run time by default, with
             * three exceptions. The JDK built-in catalog is loaded from a jrt: URL that images
             * cannot open at run time (see JRTSupport), so it is built at image build time together
             * with the javax.xml.catalog classes of the objects it holds, and it takes its catalog
             * features from the image build. The XResourceBundle array wrappers below are the
             * second. The XMLDSigRI security provider is the third: it stays initialized at build
             * time as long as the security providers are (see
             * Target_sun_security_ssl_TrustStoreManager).
             */
            String catalogReason = "The JDK built-in XML catalog is loaded from a jrt: URL that images cannot open at run time";
            rci.initializeAtBuildTime("javax.xml.catalog", catalogReason);
            /* Parsing the catalog consults the builder's JAXP limits. Defer it until needed. */
            ClassInitializationSupport.singleton().initializeAtBuildTimeWhenReached("jdk.xml.internal.JdkXmlConfig$CatalogHolder", catalogReason);
            /*
             * The contents of resource bundles are stored in the image heap, and the XResourceBundle
             * family holds these stateless array wrappers.
             */
            String bundleContentReason = "Stored in the image heap as contents of the java.xml XResourceBundle resource bundles";
            rci.initializeAtBuildTime("com.sun.org.apache.xml.internal.utils.res.CharArrayWrapper", bundleContentReason);
            rci.initializeAtBuildTime("com.sun.org.apache.xml.internal.utils.res.IntArrayWrapper", bundleContentReason);
            rci.initializeAtBuildTime("com.sun.org.apache.xml.internal.utils.res.LongArrayWrapper", bundleContentReason);
            rci.initializeAtBuildTime("com.sun.org.apache.xml.internal.utils.res.StringArrayWrapper", bundleContentReason);
        } else {
            rci.initializeAtBuildTime("jdk.xml", JDK_CLASS_REASON);

            /* Legacy Java EE APIs use javax.xml.bind, rpc, soap, and ws, but are not part of the JDK. */
            rci.initializeAtBuildTime("javax.xml.XMLConstants", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("javax.xml.catalog", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("javax.xml.crypto", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("javax.xml.datatype", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("javax.xml.namespace", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("javax.xml.parsers", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("javax.xml.stream", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("javax.xml.transform", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("javax.xml.validation", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("javax.xml.xpath", JDK_CLASS_REASON);

            /*
             * The XML classes have cyclic class initializer dependencies, and class initialization
             * can deadlock/fail when initialization is started at the "wrong part" of the cycle.
             * Force-initializing the correct class of the cycle here, in addition to the
             * "whole package" initialization above, breaks the cycle because it triggers immediate
             * initilalization here before the static analysis is started.
             */
            rci.initializeAtBuildTime("jdk.xml.internal.JdkXmlUtils", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("com.sun.org.apache", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("com.sun.org.slf4j.internal", JDK_CLASS_REASON);
            rci.initializeAtRunTime("com.sun.org.apache.xml.internal.serialize.HTMLdtd", "Fails build-time initialization");

            /* com.sun.xml.bind, ws, etc. are third-party packages and shouldn't be initialized at build-time */
            rci.initializeAtBuildTime("com.sun.xml.internal", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("org.xml.sax", JDK_CLASS_REASON);
        }

        /* Security services */
        rci.initializeAtBuildTime("com.sun.crypto.provider", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("com.sun.security.auth", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("com.sun.security.jgss", JDK_CLASS_REASON);
        rci.initializeAtRunTime("sun.security.jgss.wrapper.Krb5Util", "Holds the cleaner thread");
        rci.initializeAtBuildTime("com.sun.security.cert.internal.x509", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("com.sun.security.ntlm", JDK_CLASS_REASON);

        rci.initializeAtBuildTime("java.security", JDK_CLASS_REASON);
        rci.initializeAtRunTime("sun.security.pkcs11.P11Util", "Cleaner reference");

        rci.initializeAtBuildTime("javax.crypto", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("javax.security.auth", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("javax.security.cert", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("javax.security.sasl", JDK_CLASS_REASON);

        rci.initializeAtBuildTime("sun.security.action", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.ec", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.internal.interfaces", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.internal.spec", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.jca", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.jgss", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("org.ietf.jgss.Oid", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("org.ietf.jgss.GSSException", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("org.ietf.jgss.GSSName", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.krb5", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.pkcs", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.pkcs10", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.pkcs12", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.provider", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.rsa", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.ssl", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.timestamp", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.tools", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.util", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.validator", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("sun.security.x509", JDK_CLASS_REASON);
        rci.initializeAtBuildTime("com.sun.jndi", JDK_CLASS_REASON);
        if (FutureDefaultsOptions.securityProvidersInitializedAtRunTime()) {
            rci.initializeAtRunTime("sun.security.ssl.SSLContextImpl", JDK_CLASS_REASON);
            rci.initializeAtRunTime("sun.security.ssl.SSLAlgorithmConstraints", JDK_CLASS_REASON);
        } else {
            rci.initializeAtBuildTime("sun.security.pkcs11", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("sun.security.smartcardio", JDK_CLASS_REASON);
            rci.initializeAtBuildTime("com.sun.security.sasl", JDK_CLASS_REASON);
        }
        if (OS.DARWIN.isCurrent()) {
            rci.initializeAtBuildTime("apple.security", JDK_CLASS_REASON);
        }

        rci.initializeAtBuildTime("sun.rmi.transport.GC", "Loaded an unneeded library (rmi) in static initializer.");
        rci.initializeAtBuildTime("sun.rmi.transport.GC$LatencyLock", "Loaded an unneeded library (rmi) in static initializer.");

        rci.initializeAtRunTime("com.sun.jndi.dns.DnsClient", "Contains Random references, therefore can't be included in the image heap.");
        rci.initializeAtRunTime("sun.net.www.protocol.http.DigestAuthentication$Parameters", "Contains Random references, therefore can't be included in the image heap.");
        rci.initializeAtRunTime("sun.security.krb5.KrbServiceLocator", "Contains Random references, therefore can't be included in the image heap.");
        rci.initializeAtRunTime("com.sun.jndi.ldap.ServiceLocator", "Contains Random references, therefore can't be included in the image heap.");

        /*
         * The random number provider classes should be initialized at run time to reset their
         * values properly. Otherwise the numbers generated will be fixed for each generated image.
         */
        rci.initializeAtRunTime("java.lang.Math$RandomNumberGeneratorHolder", "Contains random seeds");
        rci.initializeAtRunTime("java.lang.StrictMath$RandomNumberGeneratorHolder", "Contains random seeds");

        rci.initializeAtRunTime("java.lang.ProcessImpl", "launchMechanism and helperpath for jspawnhelper should be computed at run-time");

        rci.initializeAtRunTime("jdk.internal.misc.InnocuousThread", "Contains a thread group INNOCUOUSTHREADGROUP.");
        rci.initializeAtRunTime("jdk.internal.util.StaticProperty", "Contains run time specific values.");

        rci.initializeAtRunTime("sun.nio.ch.Poller", "Contains an InnocuousThread.");
        rci.initializeAtRunTime("jdk.internal.jimage", "Pulls in direct byte buffers");

        rci.initializeAtRunTime("sun.net.www.protocol.jrt.JavaRuntimeURLConnection", "Pulls in jimage reader");

        rci.initializeAtRunTime("sun.launcher.LauncherHelper", "Pulls in jimage reader");

        rci.initializeAtRunTime("jdk.internal.foreign.abi.fallback.LibFallback$NativeConstants", "Fails build-time initialization");
        rci.initializeAtRunTime("jdk.internal.foreign.abi.fallback.FFIType", "Fails build-time initialization");
        rci.initializeAtRunTime("jdk.internal.foreign.abi.fallback.FFIABI", "Fails build-time initialization");
        rci.initializeAtRunTime("sun.reflect.misc.Trampoline", "Fails build-time initialization");

        rci.initializeAtRunTime("sun.security.ssl.SSLContextImpl$DefaultSSLContextHolder", "Stores secure random");
        rci.initializeAtRunTime("sun.security.ssl.SSLSocketFactoryImpl", "Stores secure random");
        rci.initializeAtRunTime("sun.security.provider.certpath.ssl.SSLServerCertStore", "Stores secure random");

        rci.initializeAtRunTime("jdk.internal.foreign.SystemLookup$WindowsFallbackSymbols", "Does not work on non-Windows modular images");

        rci.initializeAtRunTime("jdk.internal.logger.LoggerFinderLoader", "Contains a static field with a FilePermission value");

        rci.initializeAtRunTime("jdk.internal.markdown.MarkdownTransformer", "Contains a static field with a DocTreeScanner which is initialized at run time");

        rci.initializeAtRunTime("jdk.internal.org.jline.terminal.impl.ffm", "Contains multiple classes with static fields referencing native memory segments");

        /* Ensure "enhanced exception messages" are initialized (JDK 25+26, JDK-8348986). */
        var exceptionsClass = GuestAccess.get().lookupType("jdk.internal.util.Exceptions");
        var exceptionsSetup = JVMCIReflectionUtil.getUniqueDeclaredMethod(exceptionsClass, "setup");
        GuestAccess.get().invokeStatic(exceptionsSetup);

        /*
         * The local class Holder in FallbackLinker#getInstance fails the build time initialization
         * starting JDK 22. There is no way to obtain a list of local classes using reflection. They
         * are thus accessed by name. According to the code in Check.localClassName, the identifier
         * in the name should be continuous.
         */
        int i = 1;
        GuestAccess guestAccess = GuestAccess.get();
        ResolvedJavaType currentHolderClass = guestAccess.lookupType("jdk.internal.foreign.abi.fallback.FallbackLinker$%dHolder".formatted(i));
        while (currentHolderClass != null) {
            rci.initializeAtRunTime(currentHolderClass.toJavaName(), "Fails build-time initialization");
            currentHolderClass = guestAccess.lookupType("jdk.internal.foreign.abi.fallback.FallbackLinker$%dHolder".formatted(i++));
        }
    }

    @Override
    public void registerInvocationPlugins(Providers providers, GraphBuilderConfiguration.Plugins plugins, ParsingReason reason) {
        InvocationPlugins.Registration r = new InvocationPlugins.Registration(plugins.getInvocationPlugins(), "java.lang.Module$EnableNativeAccess");
        r.register(new ModuleEnableNativeAccessPlugin());
    }

    /**
     * For modules in the image heap, {@code Module#enableNativeAccess} is fixed at build time. We
     * want to fold native access checks for build time modules to avoid run-time overheads as well
     * as pulling in the error handling code unnecessarily. For example: not folding this would
     * increase the size of hello worlds by 2x.
     * <p>
     * Why does this field impact the number of reachable methods so much?
     * {@link ProtectionDomainSupport} and related {@code ProtectionDomainFeature} have a
     * reachability handler for {@link CodeSource#getLocation}, which is not reachable by default in
     * helloworld, but becomes reachable if {@code Module#enableNativeAccess} is not folded. The
     * difference comes from {@code PosixNativeLibrarySupport#initializeBuiltinLibraries}, which
     * transitively calls into {@code Module#ensureNativeAccess} and if {@code enableNativeAccess}
     * is folded, the call to {@link CodeSource#getLocation} inside
     * {@code Module#ensureNativeAccess} can be removed as dead code during inlining before
     * analysis.
     * <p>
     * The modules for which this folding matters are {@code java.base} and
     * {@code org.graalvm.nativeimage.builder}), both of which have {@code enableNativeAccess}
     * already set by the time the builder starts running.
     */
    @Override
    public void beforeAnalysis(BeforeAnalysisAccess a) {
        var access = (FeatureImpl.BeforeAnalysisAccessImpl) a;
        access.allowStableFieldFoldingBeforeAnalysis(ModuleEnableNativeAccessPlugin.ENABLE_NATIVE_ACCESS_FIELD);

        // We force all Enum.hash fields to be eagerly computed.
        GuestAccess guestAccess = GuestAccess.get();
        access.allowStableFieldFoldingBeforeAnalysis(JVMCIReflectionUtil.getUniqueDeclaredField(guestAccess.lookupType(Enum.class), "hash"));

        // The fields below are initialized in their static initializers or as a part of vm startup.
        access.allowStableFieldFoldingBeforeAnalysis(JVMCIReflectionUtil.getUniqueDeclaredField(guestAccess.lookupType(ModuleLayer.class), "EMPTY_LAYER"));
        ResolvedJavaType systemClass = guestAccess.lookupType(System.class);
        access.allowStableFieldFoldingBeforeAnalysis(JVMCIReflectionUtil.getUniqueDeclaredField(systemClass, "initialIn"));
        access.allowStableFieldFoldingBeforeAnalysis(JVMCIReflectionUtil.getUniqueDeclaredField(systemClass, "initialErr"));
        access.allowStableFieldFoldingBeforeAnalysis(JVMCIReflectionUtil.getUniqueDeclaredField(guestAccess.lookupType("java.util.jar.Attributes$Name"), "KNOWN_NAMES"));

        if (Platform.includedIn(InternalPlatform.PLATFORM_JNI.class)) {
            a.registerReachabilityHandler(JDKInitializationFeature::registerInflaterInitIDs, method(a, "java.util.zip.Inflater", "initIDs"));
        }
    }

    private static void registerInflaterInitIDs(DuringAnalysisAccess a) {
        JVMCIRuntimeJNIAccess.register(fields(a, "java.util.zip.Inflater", "inputConsumed", "outputConsumed"));
    }

    /**
     * Inlines calls to {@code Module$EnableNativeAccess#isNativeAccessEnabled()} if and only if
     * {@code Module#enableNativeAccess} is true. This is ok because the field is {@code @Stable},
     * meaning that a non-default value (i.e., {@code true}, will never change again. Thus, we can
     * constant-fold the call to enable optimizations, most importantly dead code elimination.
     */
    private static final class ModuleEnableNativeAccessPlugin extends InvocationPlugin.InlineOnlyInvocationPlugin {

        private static final ResolvedJavaField ENABLE_NATIVE_ACCESS_FIELD = JVMCIReflectionUtil.getUniqueDeclaredField(true, GuestAccess.get().lookupType(Module.class), "enableNativeAccess");

        ModuleEnableNativeAccessPlugin() {
            super("isNativeAccessEnabled", Module.class);
        }

        /**
         * See {@code java.lang.Module$EnableNativeAccess#isNativeAccessEnabled(Module target)}.
         */
        @Override
        public boolean apply(GraphBuilderContext b, ResolvedJavaMethod targetMethod, Receiver receiver, ValueNode targetNode) {
            JavaConstant moduleConstant = targetNode.asJavaConstant();
            if (moduleConstant != null) {
                if (ENABLE_NATIVE_ACCESS_FIELD != null) {
                    AnalysisField enableNativeAccessField = ((AnalysisMetaAccess) b.getMetaAccess()).getUniverse().lookup(ENABLE_NATIVE_ACCESS_FIELD);
                    var constant = ConstantFoldUtil.tryConstantFold(b.getConstantFieldProvider(), b.getConstantReflection(), b.getMetaAccess(),
                                    enableNativeAccessField, moduleConstant, b.getOptions(), targetMethod);
                    /*
                     * ConstantFoldUtil.tryConstantFold adheres to the @Stable field semantics,
                     * i.e., it only constant folds if the field has a non-default value (in this
                     * case `true`). See
                     * jdk.graal.compiler.core.common.spi.JavaConstantFieldProvider#
                     * readConstantField. In other words, if the field is `false`, `constant` would
                     * be null.
                     */
                    if (constant != null) {
                        /*
                         * Booleans are represented as int on the VM level so checking for int 1
                         * instead of boolean true.
                         */
                        assert constant.isJavaConstant() && constant.asJavaConstant().asInt() == 1 : "Must not constant fold if enableNativeAccess is false (@Stable semantics)";
                        b.push(JavaKind.Boolean, b.add(constant));
                        return true;
                    }
                }
            }
            return false;
        }
    }
}
