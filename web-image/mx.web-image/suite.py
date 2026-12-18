suite = {
    "mxversion": "7.65.0",
    "name": "web-image",
    "versionConflictResolution": "latest",
    "version": "1.0",
    "release": False,
    "groupId": "org.graalvm.webimage",
    "imports": {
        "suites": [
            {
                "name": "substratevm",
                "subdir": "true",
            },
        ]
    },
    "capture_suite_commit_info": False,
    "libraries": {
        # ------------- Libraries -------------
        "GOOGLE_CLOSURE": {
            "digest": "sha512:b7051704edccbf221054471ed3690b617d9e32b3d4ba25d702f03b664b5f4a5e2dbec05741831e1027dda593fa4a8c28ddc82cea926c946f659db77b3f327973",
            "sourceDigest": "sha512:5b0c537e8c7c26f80e4ee9aa0c10e4cfa29076947120e6bd2a7a1f9789ee809600c73aa97bf2b30a6d60b5130f367cf19bfcda6dcafdaa8f8a1529943a0f2227",
            "maven": {
                "groupId": "com.google.javascript",
                "artifactId": "closure-compiler",
                "version": "v20210907",
            },
        },
        # https://github.com/apache/netbeans-html4j
        "NET_JAVA_HTML": {
            "digest": "sha512:93f272ac3ccb89d40b95866f3dfa7856c4900d7fa7f4efe7ed08f2787d96f8a977cea2ed750e315679b8f3f73520229dbdb18f04b88f84cabaa0bba4970312b5",
            "sourceDigest": "sha512:be09bcface1b5ebb8abb27ba95450cbaca56df5c76f459ec96f0a61cdc5ffbefab7873b08cae9d9d2e0e38929bfffabe38592260127cd4a235e29463a91aa068",
            "maven": {
                "groupId": "org.netbeans.html",
                "artifactId": "net.java.html",
                "version": "1.7",
            },
        },
        "NET_JAVA_HTML_BOOT": {
            "digest": "sha512:6d6cc01ec56ce85e728e56296ae154a7fe4a38c3a7be85ae1a04671b5ac0c600b0d67940e0c4d850b9d53e987a7222598cd0f33cff2172773194da76bd176b50",
            "sourceDigest": "sha512:620a343e7641716b93ed9cd846998098a3c1bae633024900e3224868adc07df9261f2ebdcd5bf796bfd52e27f0e594bdbda274fea3df3c616e4db2b689824535",
            "maven": {
                "groupId": "org.netbeans.html",
                "artifactId": "net.java.html.boot",
                "version": "1.7",
            },
        },
        "NET_JAVA_HTML_JSON": {
            "digest": "sha512:0b3a4ecd885fffe4695758bf7712655ecb076aeebc3bb5888be031b033ae133a3e854030854f8821e6344ae0d291b872d51e740e7b0b0d150fe14800b16af356",
            "sourceDigest": "sha512:1404c5d17ed45755d0e7ca393994d430f29501d7da9b02bfe1e22841b5d43b15fac8c578cba4fdb8647f0fac1d75916e4bf870b4eed59f98fe6a33bff6132bd2",
            "maven": {
                "groupId": "org.netbeans.html",
                "artifactId": "net.java.html.json",
                "version": "1.7",
            },
        },
        "NET_JAVA_HTML_JSON_TCK": {
            "digest": "sha512:e420247f14f934d1b0abdeb50ab7ea1b8837e3e4aa5c469daf6ee1996475aaee883ef47156576d0badb44323e4a2801463aaaf0853b7be220836233d6d0a43f8",
            "sourceDigest": "sha512:7e57b8bb39c30a1931c1d6d43f2b4e48aa05e1fdca4e7c96acc4a29b7725bde565f06cf6870e6aaaf608f3a6ed286a8b7c861f533d55f225a8c87c5ce6c8fe70",
            "maven": {
                "groupId": "org.netbeans.html",
                "artifactId": "net.java.html.json.tck",
                "version": "1.7",
            },
        },
        # virtual file system that substitutes NIO and IO
        "JIMFS_BFS": {
            "digest": "sha512:eabab57f753aa904f2734f5228ed8fe3e0ee2290aa4e898e5fcb193aed496258477d43c80efb5fc1ca3ccebb43b7c67f3488b4d118abe5fc6f337a689a7a1f87",
            "sourceDigest": "sha512:65e298d6bdd1288687047256fb117513927d373f3ad2caf8d057e27204d401bcae99b2ecc2a9ea71dbeea9f549f5d2a10c3cecaa0e6f1a77ab7d993b7f4ad450",
            "urlbase": "https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/web-image",
            "urls": ["{urlbase}/jimfs-1.3.0-c7a51a6e2109ff7e391815ba34ad404ac8a375c6-shaded.jar"],
            "sourceUrls": ["{urlbase}/jimfs-1.3.0-c7a51a6e2109ff7e391815ba34ad404ac8a375c6-shaded-sources.jar"],
        },
        # Dependency of JIMFS
        "GUAVA_BFS": {
            "digest": "sha512:ef92dc2efc21f7e6a453ca3a905e25853e1fc375a5ec51b375815f55ea72248a062534a8961d756ea1de7d95f1b8d0eca5a2dc32aeaebea6f0c808e00c476c82",
            "sourceDigest": "sha512:800a171a4c6e5292d534e6c3e1fe52b040c03033065650103a8600eeacb1f0aa019651062a9c4a4c5397e49c4700eb9f3f5c5a2822c60c6e421ccfd4d28a2a9c",
            "maven": {
                "groupId": "com.google.guava",
                "artifactId": "guava",
                "version": "33.8.0-jre",
            },
        },
        "GUAVA_FAILUREACCESS": {
            "digest": "sha512:72be228e7805da5623e42bf024ded7d9147023c66b22f4dbd04ac6898201af46ee82e1f92ea51eb0595f1b49151c4b8ecb862653d4906c17609c42544ee97abf",
            "sourceDigest": "sha512:08c0ab67276f65175eff27b07ae73fa972d9ff01a30af989cb447cb677ee30381911271392254eebfac626f385fb56a342f8a44c9bc9e553ca96d4050efe29fa",
            "maven": {
                "groupId": "com.google.guava",
                "artifactId": "failureaccess",
                "version": "1.0.3",
            },
        },
        "GUAVA_JSPECIFY": {
            "digest": "sha512:8f5ca6f5c25ee353bfbe3e5e5cd9847b3b3ed1e954a14a52c9aa016c673e02bfbc2e0f9308ad576c2a58720f8bf2139ad9883c7a881050fe96a2f87e2e623711",
            "moduleName": "org.jspecify",
            "maven": {
                "groupId": "org.jspecify",
                "artifactId": "jspecify",
                "version": "1.0.1",
            },
        },
        "GUAVA_ERROR_PRONE_ANNOTATIONS": {
            "digest": "sha512:43b7708a96b064d86eb41d52370152bd76dc090ec1e010cc1ef9e8f17280cc9116c228c4de2e3d02c3302b1e01e8fded6fcaf2e2c79e8c2131d5b9dd59c342e3",
            "moduleName": "com.google.errorprone.annotations",
            "maven": {
                "groupId": "com.google.errorprone",
                "artifactId": "error_prone_annotations",
                "version": "2.52.0",
            },
        },
        "GUAVA_J2OBJC_ANNOTATIONS": {
            "digest": "sha512:34ee5aad57b0b507e89c897306f73043f80fa0eb02b453e54d9052feb0808a0d2ed835d888946211921d2bf733780b19ff636479ce19b9f48814ba6008733ce1",
            "moduleName": "com.google.j2objc.annotations",
            "maven": {
                "groupId": "com.google.j2objc",
                "artifactId": "j2objc-annotations",
                "version": "3.1",
            },
        },
    },
    # -------------    Projects  -------------
    "projects": {
        "org.graalvm.shadowed.com.google.common": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "javaCompliance": "17+",
            "requires": [
                "java.logging",
                "jdk.unsupported",
            ],
            # The annotations are needed to compile Guava's sources, while failureaccess must be shaded with Guava.
            "dependencies": [
                "GUAVA_JSPECIFY",
                "GUAVA_ERROR_PRONE_ANNOTATIONS",
                "GUAVA_J2OBJC_ANNOTATIONS",
            ],
            "shadedDependencies": [
                "GUAVA_BFS",
                "GUAVA_FAILUREACCESS",
            ],
            "class": "ShadedLibraryProject",
            "shade": {
                "packages": {
                    "com.google.common": "org.graalvm.shadowed.com.google.common",
                    "com.google.thirdparty": "org.graalvm.shadowed.com.google.thirdparty",
                },
                "include": ["META-INF/LICENSE"],
                "exclude": [
                    "META-INF/MANIFEST.MF",
                    "META-INF/maven/**",
                    "META-INF/proguard/**",
                    "module-info.java",
                    "module-info.class",
                ],
            },
            "description": "Guava shaded for Web Image.",
            "forceJavac": True,
            "javac.lint.overrides": "none",
            "jacoco": "exclude",
            "graalCompilerSourceEdition": "ignore",
        },
        # core projects
        "com.oracle.svm.webimage": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "compiler:GRAAL",
                "substratevm:SVM",
                "substratevm:SVM_CONFIGURE",
                "sdk:WEBIMAGE_PREVIEW",
                "SVM_WASM_JIMFS",
            ],
            "requires": [
                "jdk.internal.vm.ci",
                "java.logging",
            ],
            "requiresConcealed": {
                "java.base": [
                    "sun.nio.ch",
                    "sun.security.provider",
                    "sun.util.calendar",
                    "jdk.internal.misc",
                    "jdk.internal.util",
                ],
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.code.site",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.common",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "javaCompliance": "21+",
            "spotbugs": "false",  # depends on SVM which has compliance level 24 which SpotBugs does not support
            "workingSets": "web-image",
            "checkstyleVersion": "10.21.0",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "substratevm:SVM_PROCESSOR",
            ],
            "spotbugsIgnoresGenerated": True,
            "checkPackagePrefix": False,
        },
        "com.oracle.svm.webimage.tools": {
            "subDir": "src",
            "sourceDirs": [
                "src",
                "resources",
            ],
            "dependencies": [],
            "requires": ["jdk.httpserver"],
            "javaCompliance": "21+",
            "spotbugs": "false",  # depends on SVM which has compliance level 24 which SpotBugs does not support
            "workingSets": "web-image",
            "annotationProcessors": ["compiler:GRAAL_PROCESSOR"],
            "checkstyle": "com.oracle.svm.webimage",
            "spotbugsIgnoresGenerated": True,
        },
        "com.oracle.svm.webimage.driver": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "substratevm:SVM_DRIVER",
            ],
            "javaCompliance": "21+",
            "spotbugs": "false",  # depends on SVM which has compliance level 24 which SpotBugs does not support
            "workingSets": "web-image",
            "annotationProcessors": ["compiler:GRAAL_PROCESSOR"],
            "checkstyle": "com.oracle.svm.webimage",
            "spotbugsIgnoresGenerated": True,
        },
        "com.oracle.svm.webimage.jtt": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "substratevm:SVM",
                "WEBIMAGE_LIBRARY_SUPPORT",
                "mx:JUNIT",
                "mx:JUNIT-JUPITER-API",
                "NET_JAVA_HTML",
                "NET_JAVA_HTML_BOOT",
                "NET_JAVA_HTML_JSON",
                "NET_JAVA_HTML_JSON_TCK",
            ],
            "requiresConcealed": {
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.common",
                ],
            },
            "javaCompliance": "21+",
            "spotbugs": "false",  # depends on SVM which has compliance level 24 which SpotBugs does not support
            "workingSets": "web-image",
            "testProject": True,
            "checkstyle": "com.oracle.svm.webimage",
            "annotationProcessors": [
                "substratevm:SVM_PROCESSOR",
            ],
        },
        "com.oracle.svm.hosted.webimage": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "compiler:GRAAL",
                "com.oracle.svm.webimage",
                "substratevm:SVM",
                "substratevm:POINTSTO",
            ],
            "requires": [
                "jdk.internal.vm.ci",
                "java.logging",
                "java.compiler",
            ],
            "requiresConcealed": {
                "java.base": ["sun.nio.ch", "sun.security.provider", "jdk.internal.reflect"],
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.code.site",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.common",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "javaCompliance": "21+",
            "spotbugs": "false",  # depends on SVM which has compliance level 24 which SpotBugs does not support
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "substratevm:SVM_PROCESSOR",
            ],
            "workingSets": "web-image",
            "checkstyle": "com.oracle.svm.hosted",
            "spotbugsIgnoresGenerated": True,
        },
        "com.oracle.svm.hosted.webimage.closurecompiler": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "SVM_WASM",
                "WEBIMAGE_GOOGLE_CLOSURE",
            ],
            "requires": [
                "java.logging",
            ],
            "javaCompliance": "21+",
            "spotbugs": "false",  # depends on SVM which has compliance level 24 which SpotBugs does not support
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "substratevm:SVM_PROCESSOR",
            ],
            "workingSets": "web-image",
            "checkstyle": "com.oracle.svm.hosted",
            "spotbugsIgnoresGenerated": True,
        },
        "com.oracle.svm.hosted.webimage.test": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "mx:JUNIT",
                "mx:JUNIT-JUPITER-API",
                "compiler:GRAAL_TEST",
                "com.oracle.svm.webimage.jtt",
                "com.oracle.svm.hosted.webimage",
                "com.oracle.svm.webimage.driver",
            ],
            "requiresConcealed": {
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.common",
                    "jdk.vm.ci.meta",
                ],
            },
            "javaCompliance": "21+",
            "workingSets": "web-image",
            "spotbugs": "false",
            "checkstyle": "com.oracle.svm.hosted",
            "testProject": True,
        },
        "com.oracle.svm.webimage.thirdparty": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.hosted.webimage",
            ],
            "requiresConcealed": {
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "javaCompliance": "21+",
            "annotationProcessors": [
                "substratevm:SVM_PROCESSOR",
            ],
            "workingSets": "web-image",
            "spotbugs": "false",  # depends on SVM which has compliance level 24 which SpotBugs does not support
            "checkstyle": "com.oracle.svm.hosted",
            "checkPackagePrefix": False,
        },
    },
    # ------------- Distributions -------------
    "distributions": {
        "SVM_WASM": {
            "subDir": "src",
            "dependencies": [
                "com.oracle.svm.hosted.webimage",
                "compiler:GRAAL",
                "substratevm:POINTSTO",
                "substratevm:SVM",
            ],
            "distDependencies": [
                "substratevm:SVM",
                "sdk:WEBIMAGE_PREVIEW",
                "SVM_WASM_JIMFS",
            ],
            "moduleInfo": {
                "name": "org.graalvm.extraimage.builder",
                "requires": [
                    "org.graalvm.nativeimage.pointsto",
                    "org.graalvm.nativeimage.builder",
                    "org.graalvm.collections",
                ],
                "opens": [
                    "com.oracle.svm.webimage.substitute.system to org.graalvm.nativeimage.builder",
                ],
                "exports": [
                    """* to org.graalvm.extraimage.driver,
                            com.oracle.svm.extraimage_enterprise,
                            org.graalvm.nativeimage.builder,
                            jdk.graal.compiler,
                            org.graalvm.extraimage.librarysupport,
                            org.graalvm.extraimage.closurecompiler,
                            com.oracle.svm.extraimage_enterprise.closurecompiler""",
                ],
            },
            "maven": False,
        },
        "NATIVE_IMAGE_WASM_SUPPORT": {
            "native": True,
            "description": "Macro for the Native Image Wasm Backend",
            "dependencies": ["svm-wasm-macro-builder"],
            "layout": {
                "native-image.properties": "dependency:svm-wasm-macro-builder/native-image.properties",
            },
        },
        "WEBIMAGE_LIBRARY_SUPPORT": {
            "subDir": "src",
            "dependencies": [
                "com.oracle.svm.webimage.thirdparty",
            ],
            "distDependencies": [
                "SVM_WASM",
            ],
            "moduleInfo": {
                "name": "org.graalvm.extraimage.librarysupport",
                "exports": [
                    "* to org.graalvm.extraimage.builder",
                    "com.oracle.svm.webimage.thirdparty",
                ],
                "opens": [
                    "com.oracle.svm.webimage.thirdparty to org.graalvm.extraimage.builder",
                ],
                "requires": [
                    "jdk.graal.compiler",
                    "org.graalvm.nativeimage.builder",
                ],
            },
        },
        "WEBIMAGE_DRIVER": {
            "subDir": "src",
            "description": "Web image building tool",
            "mainClass": "com.oracle.svm.webimage.driver.WebImage",
            "dependencies": [
                "com.oracle.svm.webimage.driver",
            ],
            "distDependencies": [
                "substratevm:SVM_DRIVER",
            ],
            "moduleInfo": {
                "name": "org.graalvm.extraimage.driver",
            },
            "maven": False,
        },
        "WEBIMAGE_DRIVER_SUPPORT": {
            "native": True,
            "description": "Macro for the Web Image driver",
            "dependencies": ["web-image-macro-builder"],
            "layout": {
                "native-image.properties": "dependency:web-image-macro-builder/native-image.properties",
            },
        },
        "WEBIMAGE_TOOLS": {
            "subDir": "src",
            "description": "Web Image Debugging Tools",
            "mainClass": "com.oracle.svm.webimage.tools.ToolServer",
            "dependencies": [
                "com.oracle.svm.webimage.tools",
            ],
            "distDependencies": [
                "SVM_WASM",
            ],
            "moduleInfo": {"name": "org.graalvm.webimage.tools"},
            "maven": False,
        },
        "WEBIMAGE_TESTS": {
            "subDir": "src",
            "dependencies": [
                "com.oracle.svm.hosted.webimage.test",
            ],
            "distDependencies": [
                "SVM_WASM",
                "WEBIMAGE_TESTCASES",
                "WEBIMAGE_DRIVER",
                "compiler:GRAAL_TEST",
            ],
            "exclude": [
                "mx:JUNIT",
                "mx:JUNIT-JUPITER-API",
            ],
            "maven": False,
            "testDistribution": True,
            "unittestConfig": "web-image",
        },
        "WEBIMAGE_TESTCASES": {
            "subDir": "src",
            "dependencies": [
                "com.oracle.svm.webimage.jtt",
            ],
            "distDependencies": [
                "WEBIMAGE_LIBRARY_SUPPORT",
            ],
            "exclude": [
                "mx:JUNIT",
                "mx:JUNIT-JUPITER-API",
            ],
            "maven": False,
            "testDistribution": True,
        },
        "SVM_WASM_JIMFS": {
            "moduleInfo": {
                "name": "org.graalvm.wrapped.google.jimfs",
                "requires": [
                    "java.logging",
                    "org.graalvm.wrapped.google.guava",
                ],
                "exports": [
                    "org.graalvm.shadowed.com.google.common.jimfs to org.graalvm.extraimage.builder, com.oracle.svm.extraimage_enterprise",
                ],
            },
            "javaCompliance": "17+",
            "dependencies": [
                "JIMFS_BFS",
                "SVM_WASM_GUAVA",
            ],
            "maven": False,
        },
        "SVM_WASM_GUAVA": {
            "moduleInfo": {
                "name": "org.graalvm.wrapped.google.guava",
                "requires": [
                    "java.logging",
                    "static org.jspecify",
                    "static com.google.errorprone.annotations",
                    "static com.google.j2objc.annotations",
                ],
                "exports": [
                    "org.graalvm.shadowed.com.google.common.* to org.graalvm.wrapped.google.jimfs",
                ],
            },
            "javaCompliance": "17+",
            "dependencies": [
                "org.graalvm.shadowed.com.google.common",
            ],
            # Keep compile-time annotations out of the Web Image builder and its runtime classpath.
            "exclude": [
                "GUAVA_JSPECIFY",
                "GUAVA_ERROR_PRONE_ANNOTATIONS",
                "GUAVA_J2OBJC_ANNOTATIONS",
            ],
            "optionalDependencies": [
                "GUAVA_JSPECIFY",
                "GUAVA_ERROR_PRONE_ANNOTATIONS",
                "GUAVA_J2OBJC_ANNOTATIONS",
            ],
            "maven": False,
        },
        "WEBIMAGE_GOOGLE_CLOSURE": {
            # Converts the GOOGLE_CLOSURE library to a proper module with a custom module name
            "moduleInfo": {
                "name": "org.graalvm.wrapped.google.closure",
                "requires": [
                    "java.xml",
                    "java.sql",
                ],
                "exports": [
                    """com.google.javascript.* to org.graalvm.extraimage.builder,
                                                  com.oracle.svm.extraimage_enterprise,
                                                  org.graalvm.extraimage.closurecompiler,
                                                  com.oracle.svm.extraimage_enterprise.closurecompiler"""
                ],
            },
            "javaCompliance": "17+",
            "dependencies": [
                "GOOGLE_CLOSURE",
            ],
            "maven": False,
        },
        "WEBIMAGE_CLOSURE_SUPPORT": {
            "moduleInfo": {
                "name": "org.graalvm.extraimage.closurecompiler",
                "requires": [
                    "jdk.graal.compiler",
                ],
                "exports": [
                    """com.oracle.svm.hosted.webimage.closurecompiler to org.graalvm.extraimage.builder,
                                                                         com.oracle.svm.extraimage_enterprise,
                                                                         com.oracle.svm.extraimage_enterprise.closurecompiler"""
                ],
            },
            "javaCompliance": "21+",
            "dependencies": [
                "com.oracle.svm.hosted.webimage.closurecompiler",
            ],
            "distDependencies": [
                "SVM_WASM",
                "WEBIMAGE_GOOGLE_CLOSURE",
            ],
            "maven": False,
        },
    },
}
