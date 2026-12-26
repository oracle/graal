/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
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

import java.util.Vector;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.core.jdk.JNIRegistrationUtil;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.util.JVMCIReflectionUtil;
import com.oracle.svm.util.dynamicaccess.JVMCIRuntimeJNIAccess;

import jdk.vm.ci.meta.ResolvedJavaType;

/**
 * Registers the Java elements that {@code libjsound}, the native part of {@code javax.sound},
 * accesses via JNI. The accesses are all in the native code that the platforms share.
 */
@Platforms({Platform.WINDOWS.class, Platform.LINUX.class, Platform.DARWIN.class})
@AutomaticallyRegisteredFeature
class JNIRegistrationSound extends JNIRegistrationUtil implements InternalFeature {

    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return JVMCIReflectionUtil.bootModuleLayer().findModule("java.desktop").isPresent();
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess a) {
        a.registerReachabilityHandler(JNIRegistrationSound::registerMidiUnavailableException,
                        method(a, "com.sun.media.sound.MidiInDevice", "nOpen", int.class),
                        method(a, "com.sun.media.sound.MidiInDevice", "nStart", long.class),
                        method(a, "com.sun.media.sound.MidiOutDevice", "nOpen", int.class));
        a.registerReachabilityHandler(JNIRegistrationSound::registerMidiInDeviceGetMessages,
                        method(a, "com.sun.media.sound.MidiInDevice", "nGetMessages", long.class));
        a.registerReachabilityHandler(JNIRegistrationSound::registerNewDirectAudioDeviceInfo,
                        method(a, "com.sun.media.sound.DirectAudioDeviceProvider", "nNewDirectAudioDeviceInfo", int.class));
        a.registerReachabilityHandler(JNIRegistrationSound::registerDirectAudioDeviceGetFormats,
                        method(a, "com.sun.media.sound.DirectAudioDevice", "nGetFormats", int.class, int.class, boolean.class, Vector.class));
        a.registerReachabilityHandler(JNIRegistrationSound::registerNewPortMixerInfo,
                        method(a, "com.sun.media.sound.PortMixerProvider", "nNewPortMixerInfo", int.class));
        a.registerReachabilityHandler(JNIRegistrationSound::registerPortMixerGetControls,
                        method(a, "com.sun.media.sound.PortMixer", "nGetControls", long.class, int.class, Vector.class));
    }

    private static void registerMidiUnavailableException(DuringAnalysisAccess a) {
        if (isRunOnce(JNIRegistrationSound::registerMidiUnavailableException)) {
            return; /* Already registered. */
        }
        registerForThrowNew(a, "javax.sound.midi.MidiUnavailableException");
    }

    private static void registerMidiInDeviceGetMessages(DuringAnalysisAccess a) {
        JVMCIRuntimeJNIAccess.register(method(a, "com.sun.media.sound.MidiInDevice", "callbackShortMessage", int.class, long.class));
        JVMCIRuntimeJNIAccess.register(method(a, "com.sun.media.sound.MidiInDevice", "callbackLongMessage", byte[].class, long.class));
    }

    private static void registerNewDirectAudioDeviceInfo(DuringAnalysisAccess a) {
        JVMCIRuntimeJNIAccess.register(constructor(a, "com.sun.media.sound.DirectAudioDeviceProvider$DirectAudioDeviceInfo",
                        int.class, int.class, int.class, String.class, String.class, String.class, String.class));
    }

    private static void registerDirectAudioDeviceGetFormats(DuringAnalysisAccess a) {
        JVMCIRuntimeJNIAccess.register(method(a, "com.sun.media.sound.DirectAudioDevice", "addFormat",
                        Vector.class, int.class, int.class, int.class, float.class, int.class, boolean.class, boolean.class));
    }

    private static void registerNewPortMixerInfo(DuringAnalysisAccess a) {
        JVMCIRuntimeJNIAccess.register(constructor(a, "com.sun.media.sound.PortMixerProvider$PortMixerInfo",
                        int.class, String.class, String.class, String.class, String.class));
    }

    private static void registerPortMixerGetControls(DuringAnalysisAccess a) {
        JVMCIRuntimeJNIAccess.register(method(a, "java.util.Vector", "addElement", Object.class));
        JVMCIRuntimeJNIAccess.register(constructor(a, "com.sun.media.sound.PortMixer$BoolCtrl", long.class, String.class));
        JVMCIRuntimeJNIAccess.register(constructor(a, "com.sun.media.sound.PortMixer$FloatCtrl",
                        long.class, String.class, float.class, float.class, float.class, String.class));
        JVMCIRuntimeJNIAccess.register(constructor(a, "com.sun.media.sound.PortMixer$FloatCtrl",
                        long.class, int.class, float.class, float.class, float.class, String.class));

        /* A compound control gets its member controls in an array allocated from native code. */
        ResolvedJavaType control = type(a, "javax.sound.sampled.Control");
        JVMCIRuntimeJNIAccess.register(control, control.getArrayClass());
        JVMCIRuntimeJNIAccess.register(JVMCIReflectionUtil.getDeclaredConstructor(type(a, "com.sun.media.sound.PortMixer$CompCtrl"),
                        type(a, "java.lang.String"), control.getArrayClass()));
    }
}
