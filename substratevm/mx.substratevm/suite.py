# pylint: disable=line-too-long
suite = {
    "mxversion": "7.89.0",
    "name": "substratevm",
    "version_from" : "compiler",
    "release_from" : "compiler",
    "url" : "https://github.com/oracle/graal/tree/master/substratevm",

    "groupId" : "org.graalvm.nativeimage",
    "developer": {
        "name": "GraalVM Development",
        "email": "graalvm-dev@oss.oracle.com",
        "organization": "Oracle Corporation",
        "organizationUrl": "http://www.graalvm.org/",
    },
    "scm" : {
        "url" : "https://github.com/oracle/graal",
        "read" : "https://github.com/oracle/graal.git",
        "write" : "git@github.com:oracle/graal.git",
    },

    "defaultLicense" : "GPLv2-CPE",

    "versionConflictResolution": "latest",

    "javac.lint.overrides": "-path",

    "imports": {
        "suites": [
            {
                "name": "compiler",
                "subdir": True,
            },
            {
                "name": "espresso-shared",
                "subdir": True,
            },
        ]
    },

    "libraries" : {
        "RENAISSANCE_HARNESS_v0.9" : {
            "urls" : ["https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/renaissance/renaissance-harness_v0.9.0.tar.gz"],
            "digest" : "sha512:068207adf6bbd0a934429f7d6ddba8810e55992d06e131479658a7933bb352ea892d4304f745806dc342a6f7187a434ff2f106c6f8a6ee35ee696ea4fc998f7b",
            "packedResource": True,
        },
        "RENAISSANCE_HARNESS_v0.10" : {
            "urls" : ["https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/renaissance/renaissance-harness_v0.10.0.tar.gz"],
            "digest" : "sha512:f19f858ee491b61f4537126336b80c901896ecba6fdb1ce052c4f61d3249cc84730f8f44b77c679faceeee92a3874343ae596f0d91017d4fd215f90f9f33f31b",
            "packedResource": True,
        },
        "RENAISSANCE_HARNESS_v0.11" : {
            "urls" : ["https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/renaissance/renaissance-harness_v0.11.0.tar.gz"],
            "digest" : "sha512:23b40b3507f3af124a769d1f91b129ab3a3f4790eb615ad988578f2d21f78454f356c1289f3217cf569cb6d04d88fc37de1eb3dbc3122381328adbcd17de597a",
            "packedResource": True,
        },
        "RENAISSANCE_HARNESS_v0.12" : {
            "urls" : ["https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/renaissance/renaissance-harness_v0.12.0.tar.gz"],
            "digest" : "sha512:4592b04fa10e8dc41a2423c62118b4740e4ae35ffc6a87b4b0de2764b41b5139cc04e9ea67144f5df09bd87262dcf24d693c2a296f94c83004e7513232ef3a1a",
            "packedResource": True,
        },
        "RENAISSANCE_HARNESS_v0.13" : {
            "urls" : ["https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/renaissance/renaissance-harness_v0.13.0.tar.gz"],
            "digest" : "sha512:11b1c1effbca954948e8b51657c36aed60a806e4e5ded8a7eac8247cd217d05b6d0b761f6341438d137dfc18e16546e01e687f70a1a8cedbfbbc44e917dbf3aa",
            "packedResource": True,
        },
        "SPARK_BREEZE_PATCHED" : {
            "urls" : ["https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/breeze_2.11-0.11.2-patched.jar"],
            "digest" : "sha512:754c06ddd1be0938d421ff332328e05ab754ea8fe95620c5d387fdf4bda6193455498ab82c6b449abadb7ca4aea4defc42ed00deb71fc40dfc619644b40990c3",
        },
        "XERCES_IMPL" : {
            "digest" : "sha512:abc3cc088fba82c3ad02e18f8664c1aebed018cf39b835824ec2ff2eb9bf9ca4521d805ddfcb112cdfbd0e2ac093a7be1261e7c3d99560d30f8888da4ab0cc85",
            "maven" : {
                "groupId" : "xerces",
                "artifactId" : "xercesImpl",
                "version" : "2.6.2-jaxb-1.0.6",
           },
        },
        "LLVM_WRAPPER_SHADOWED": {
            "digest" : "sha512:bcb73fed249ef14e61b7be4153cede889de7aba4344884a54a84fc2d78f59a0b56b5045f390c378ffb727f454f26e48f92d2f6d4bad8a94ff05ad3949335c7f6",
            "sourceDigest" : "sha512:31796d30a17df22e6624300f360cef39ce4a8ab06605d31fa4809f16ce347ebfa94e87e2ddedaf4d6e7b7682fa3192d8561bb056d797f09b27c101a9a0d98cde",
            "dependencies" : ["JAVACPP_SHADOWED"],
            "urlbase": "https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/native-image",
            "urls": ["{urlbase}/llvm-shadowed-13.0.1-1.5.7.jar"],
            "sourceUrls": ["{urlbase}/llvm-shadowed-13.0.1-1.5.7-sources.jar"],
            "license" : "GPLv2-CPE",
            "moduleName" : "com.oracle.svm.shadowed.org.bytedeco.llvm"
        },
        "JAVACPP_SHADOWED": {
            "digest" : "sha512:2b1d23f4c00f1ee04546aee4467622f78b0cca8d231e9bcb77e507ad6a3afb8bdad31a956d7a8bed801eae44c6f70215bf8f891156521768d9ee9726b3fd860f",
            "sourceDigest" : "sha512:b84f22e2bd85407eb60fb6923d708d1928249064e2e405954558392f295fcb167738d095f4c926c4a470068409cb1db45d2da7729d1650769a68aa237492793f",
            "urlbase": "https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/native-image",
            "urls": ["{urlbase}/javacpp-shadowed-1.5.7.jar"],
            "sourceUrls": ["{urlbase}/javacpp-shadowed-1.5.7-sources.jar"],
            "license" : "GPLv2-CPE",
            "moduleName" : "com.oracle.svm.shadowed.org.bytedeco.javacpp"
        },
        "LLVM_PLATFORM_SPECIFIC_SHADOWED": {
            "urlbase": "https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/native-image",
            "os_arch": {
                "linux": {
                    "amd64": {
                        "digest": "sha512:5cb593fe98d73fa7e40f10d4b4fb3dcb0a86dc23248089660ea48bb2fab5bb905ca6826eac3b3a9d1abaa41567b55ca809e4466f2b03721ecc6110ab460d5ae3",
                        "urls": ["{urlbase}/llvm-shadowed-13.0.1-1.5.7_1-linux-x86_64.jar"],
                        "moduleName" : "com.oracle.svm.shadowed.org.bytedeco.llvm.linux.x86_64"
                    },
                    "aarch64": {
                        "digest": "sha512:ea31991151c21a2b74f88efa977cde4f3ff06a1501be9998b424e18a3e95d6f708fb95b1bc412050a7884a304ecb960663d5bd5265baee6a18b51d86d2d9940d",
                        "urls": ["{urlbase}/llvm-shadowed-13.0.1-1.5.7_2-linux-arm64.jar"],
                        "moduleName" : "com.oracle.svm.shadowed.org.bytedeco.llvm.linux.arm64"
                    },
                    "riscv64": {
                        "digest": "sha512:e5bd006664ffadc7ef4c90fbc783a649e3a973ae2a10e76f0b8c2dd5363822ac0b120fd8639b22adf0dd9a3fc190cefa319854bdb2175cb30d6ac76aac358d8e",
                        "urls": ["{urlbase}/llvm-shadowed-13.0.1-1.5.7-linux-riscv64.jar"],
                        "moduleName" : "com.oracle.svm.shadowed.org.bytedeco.llvm.linux.riscv64"
                    },
                    "<others>": {
                        "optional": True,
                    },
                },
                "darwin": {
                    "amd64": {
                        "digest": "sha512:e4ffea5a9f10a79b33b0981cc5e1ee84aa3200118ec4848b09c04ca882ad45fe8e30a495fcd57f829a2eb79a4e81930bfd137d12601df34b0d289d1883e471b8",
                        "urls": ["{urlbase}/llvm-shadowed-13.0.1-1.5.7_1-macosx-x86_64.jar"],
                        "moduleName" : "com.oracle.svm.shadowed.org.bytedeco.llvm.macosx.x86_64"
                    },
                    "aarch64": {
                        "digest": "sha512:c16b112ad4418e02336840fd3b87983a30dd1ddf24a45a6bac40d4ba5c471c2837c7556b014c06564aa389c094aba1030daea44181fb340eea1f352ffb111c2a",
                        "urls": ["{urlbase}/llvm-shadowed-13.0.1-1.5.7-macosx-arm64.jar"],
                    },
                },
                "<others>": {
                    "<others>": {
                        "optional": True,
                    }
                }
            },
        },
        "JAVACPP_PLATFORM_SPECIFIC_SHADOWED": {
            "urlbase": "https://lafo.ssw.uni-linz.ac.at/pub/graal-external-deps/native-image",
            "os_arch": {
                "linux": {
                    "amd64": {
                        "digest": "sha512:07b6e40e256ccd9905834c8cfad0fbd1bf351944332d15aaea309a830475c48f4ddb2133bbd4ce9c0322fd951ead097b9aac6ede4c6b798f4a71eee7e6983202",
                        "urls": ["{urlbase}/javacpp-shadowed-1.5.7_1-linux-x86_64.jar"],
                        "moduleName" : "com.oracle.svm.shadowed.org.bytedeco.javacpp.linux.x86_64"
                    },
                    "aarch64": {
                        "digest": "sha512:621799f844d327114a2a1e3aaf80ea2ac972914ae2caf53e8e9b47beb8712de3164fc3ec83b0a3e8352dcda4e2684d3253aa9bb8c1772bca6dba248cfbc2ab1e",
                        "urls": ["{urlbase}/javacpp-shadowed-1.5.7_2-linux-arm64.jar"],
                        "moduleName" : "com.oracle.svm.shadowed.org.bytedeco.javacpp.linux.arm64"
                    },
                    "riscv64": {
                        "digest": "sha512:95b1a2648ae2325fb581dfcc0d8ca86b0de5ef7471d733c6da84c739df4ce32555591b529192639086130a93bab32b771df4ee9317357101bf0b123b67af2764",
                        "urls": ["{urlbase}/javacpp-shadowed-1.5.7-linux-riscv64.jar"],
                        "moduleName" : "com.oracle.svm.shadowed.org.bytedeco.javacpp.linux.riscv64"
                    },
                    "<others>": {
                        "optional": True,
                    },
                },
                "darwin": {
                    "amd64": {
                        "digest": "sha512:5d10565ab3139fb25708a1791cdbcaa0ad24ef03cdce15902f4ad1e1c4dd7e326d7232a3a08332c60bd66c0e1c9e45261080ddf51dda49bbf4ebb2f36f0b1d87",
                        "urls": ["{urlbase}/javacpp-shadowed-1.5.7_1-macosx-x86_64.jar"],
                        "moduleName" : "com.oracle.svm.shadowed.org.bytedeco.javacpp.macosx.x86_64"
                    },
                    "aarch64": {
                        "digest": "sha512:7c8631137616f4a29d4a692a99673c551137b0ff2f251909a2ab6468484accbc8f1ccfa6ead2c30b0c425f824b37d68e0a350ac23882f9fcc75d9ed7dd4b08a6",
                        "urls": ["{urlbase}/javacpp-shadowed-1.5.7-macosx-arm64.jar"],
                    },
                },
                "<others>": {
                    "<others>": {
                        "optional": True,
                    }
                }
            },
        },
        "LLVM_LLD_STANDALONE": {
            "license" : "Apache-2.0-LLVM",
            "version" : "22.1.8-4-g1d96596a53-bg6891668b1e",
            "host" : "https://lafo.ssw.uni-linz.ac.at/pub/llvm",
            "os_arch": {
                "darwin": {
                    "aarch64": {
                        "urls" : ["{host}/llvm-lldonly-{version}-darwin-aarch64.tar.gz"],
                        "digest" : "sha512:c0ab25d5b090dc1a83105751d9cb447720443925523b793c0547fe20404ac45d9355f9b971f73c6cf5ee73ec401b6a07be0be597183d197b3750dd331c70e64f",
                    },
                    "<others>": {
                        "optional": True,
                    },
                },
                "<others>": {
                    "<others>": {
                        "optional": True,
                    }
                }
            }
        },
        "SVM_TEST_RESOURCE_WITH_SPACE": {
            # This jar only contains a resource with a space in its path.
            # We cannot have folder with spaces in the source tree, as it
            # does not work well with certain build tools, for example
            # make. [GR-50375]
            "path": "mx.substratevm/jar-with-space-in-resource-dir.jar",
            "digest": "sha512:270bffd158c92b04b16db147f4ef336dcb4d830bf3503cc25be1227b351597a3254544b3c4a5183dcc53f2f3ab10b282722dbf7f1b5e9d9a2741878a7057eb40",
        },

        "CAPNPROTO_RUNTIME": {
            "digest" : "sha512:94a7776511c344da60a1acdc346c133522a43c239d067d0d5d86c21291e0252a19bd4fa74e4b1d3a93e75dadd41af6557a5d118a1584e39d34c092485ce065b2",
            "sourceDigest" : "sha512:a458654e16c4a723508130dfd33d2d410a1d346949fc2f8203b3188f78c01c1850b334394f654536652f9ea6d73b8ce0d308d46f877a944208c3a248249fba77",
            "maven" : {
                "groupId" : "org.capnproto",
                "artifactId" : "runtime",
                "version" : "0.1.16",
            },
        },
    },

    "projects": {
        "com.oracle.svm.util": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "sdk:NATIVEIMAGE",
                "sdk:NATIVEIMAGE_LIBGRAAL",
                "compiler:GRAAL",
                "compiler:VMACCESS",
                "SVM_SHARED",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.loader",
                    "jdk.internal.module"
                ],
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.runtime"
                ]
            },
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
            ],
            "checkstyle": "com.oracle.svm.core",
            "workingSets": "SVM",
            "jacoco" : "include",
        },

        "com.oracle.svm.sdk": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "sdk:NATIVEIMAGE",
                "sdk:NATIVEIMAGE_LIBGRAAL",
                "compiler:GRAAL",
                "compiler:VMACCESS",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                ]
            },
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
            ],
            "checkstyle": "com.oracle.svm.core",
            "workingSets": "SVM",
            "jacoco" : "include",
        },

        "com.oracle.svm.common": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "sdk:NATIVEIMAGE",
                "sdk:NATIVEIMAGE_LIBGRAAL",
                "compiler:GRAAL",
                "compiler:VMACCESS",
                "SVM_SHARED",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ]
            },
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
            ],
            "checkstyle": "com.oracle.svm.core",
            "workingSets": "SVM",
            "jacoco" : "include",
        },

        # Shade Cap'n Proto Runtime
        "com.oracle.svm.shaded.org.capnproto": {
            "subDir" : "src",
            "sourceDirs" : ["src"],
            "javaCompliance" : "17+",
            "shadedDependencies" : [
                "CAPNPROTO_RUNTIME",
            ],
            "class" : "ShadedLibraryProject",
            "shade" : {
                "packages" : {
                    "org.capnproto" : "com.oracle.svm.shaded.org.capnproto",
                },
                "exclude" : [
                    "META-INF/MANIFEST.MF",
                    "**/package.html",
                ],
            },
            "description" : "Capn Proto Runtime library shaded for Native Image.",
            "forceJavac" : "true",
            "javac.lint.overrides" : "none",
            "jacoco" : "exclude",
            "graalCompilerSourceEdition": "ignore",
        },

        "com.oracle.svm.processor" : {
            "subDir" : "src",
            "sourceDirs" : ["src"],
            "dependencies" : [
                "compiler:GRAAL_PROCESSOR"
            ],
            "requires" : [
                "java.compiler", # javax.annotation.processing.*
                "jdk.compiler", # com.sun.source.util.*
            ],
            "javaCompliance" : "21+",
            "checkstyle" : "com.oracle.svm.core",
            "workingSets" : "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.core": {
            "subDir": "src",
            "sourceDirs": [
                "src",
                "headers",
            ],
            "dependencies": [
                "com.oracle.objectfile",
                "SVM_CONFIGURE",
                "SVM_GUEST_STAGING",
                "SVM_SHARED",
                "SVM_JVMCI_SHARED",
            ],
            "requires" : [
                "java.compiler",
                "jdk.jfr",
                "jdk.management",
                "jdk.zipfs",
                "java.instrument",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "com.sun.crypto.provider",
                    "sun.invoke.util",
                    "sun.net",
                    "sun.net.www",
                    "sun.net.www.protocol.file",
                    "sun.net.www.protocol.ftp",
                    "sun.net.www.protocol.http",
                    "sun.net.www.protocol.https",
                    "sun.net.www.protocol.jar",
                    "sun.net.www.protocol.jmod",
                    "sun.net.www.protocol.jrt",
                    "sun.net.www.protocol.mailto",
                    "sun.nio.ch",
                    "sun.reflect.annotation",
                    "sun.reflect.generics.factory",
                    "sun.reflect.generics.reflectiveObjects",
                    "sun.reflect.generics.repository",
                    "sun.reflect.generics.tree",
                    "sun.security.jca",
                    "sun.security.provider",
                    "sun.security.rsa",
                    "sun.security.ssl",
                    "sun.security.util",
                    "sun.text.spi",
                    "sun.util",
                    "sun.util.locale",
                    "sun.util.calendar",
                    "sun.util.locale.provider",
                    "sun.util.resources",
                    "jdk.internal.foreign",
                    "jdk.internal.access",
                    "jdk.internal.event",
                    "jdk.internal.loader",
                    "jdk.internal.logger",
                    "jdk.internal.misc",
                    "jdk.internal.module",
                    "jdk.internal.perf",
                    "jdk.internal.platform",
                    "jdk.internal.ref",
                    "jdk.internal.reflect",
                    "jdk.internal.vm",
                    "jdk.internal.vm.annotation",
                    "jdk.internal.util",
                ],
                "java.management": [
                    "com.sun.jmx.mbeanserver",
                    "sun.management",
                ],
                "jdk.management": [
                    "com.sun.management.internal"
                ],
                "jdk.jfr": [
                    "jdk.jfr.events",
                    "jdk.jfr.internal",
                    "jdk.jfr.internal.event",
                    "jdk.jfr.internal.jfc",
                    "jdk.jfr.internal.settings",
                    "jdk.jfr.internal.tracing",
                ],
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.aarch64",
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.code.site",
                    "jdk.vm.ci.code.stack",
                    "jdk.vm.ci.common",
                    "jdk.vm.ci.riscv64",
                    "jdk.vm.ci.runtime",
                    "jdk.vm.ci.services"
                ],
            },
            "javaCompliance" : "24+",
            "checkstyleVersion" : "10.21.0",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.core.auximage": {
            "subDir": "src",
            "sourceDirs": [
                "src",
            ],
            "dependencies": [
                "com.oracle.svm.core.genscavenge",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.core.genscavenge": {
            "subDir": "src",
            "sourceDirs": [
                "src",
            ],
            "dependencies": [
                "com.oracle.svm.core",
            ],
            "requires" : [
                "jdk.management",
            ],
            "requiresConcealed" : {
                "java.base": [
                    "jdk.internal.misc",
                    "sun.nio.ch",
                ],
                "java.management": [
                    "sun.management",
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.core.g1": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.core.windows",
                "OBJECTFILE",
                "com.oracle.svm.core.posix",
            ],
            "requires" : [
                "jdk.management",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets" : "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.core.graal.amd64": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.core.genscavenge",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code.site",
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },
        "com.oracle.svm.core.graal.aarch64": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.core",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code.site",
                    "jdk.vm.ci.aarch64",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },
        "com.oracle.svm.core.graal.riscv64": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.core",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code.site",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.riscv64"
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
        },
        "com.oracle.svm.core.graal.llvm": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.hosted",
                "LLVM_WRAPPER_SHADOWED",
                "LLVM_PLATFORM_SPECIFIC_SHADOWED",
                "JAVACPP_PLATFORM_SPECIFIC_SHADOWED",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.misc",
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.code.site",
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.core.posix": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.hosted",
                "com.oracle.svm.core.graal.aarch64",
                "com.oracle.svm.core.graal.riscv64",
                # GR-73521: Remove once PosixPlatformThreads moves to guest-owned code.
                "SVM_GUEST_STAGING",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.misc",
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.aarch64",
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.riscv64"
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.core.windows": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.hosted",
                "SVM_GUEST_STAGING",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.amd64"
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.graal.pointsto": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.common",
                "com.oracle.svm.sdk",
                "com.oracle.svm.util",
            ],
            "requires" : [
                "jdk.internal.vm.ci"
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.misc"
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.common",
                    "jdk.vm.ci.runtime"
                ]
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "include",
        },

        "com.oracle.graal.pointsto.standalone": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.graal.pointsto",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.misc"
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.hotspot",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation"
                ]
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.graal.pointsto.standalone.test": {
            "description": "Tests for the standalone points-to analysis, run with mx standalone-pointsto-unittest.",
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.graal.pointsto.standalone.test.classes",
                "mx:JUNIT_TOOL",
                "sdk:NATIVEIMAGE",
                "STANDALONE_POINTSTO",
                # Dependency required by GuestElements:
                "SVM_GUEST_STAGING",
            ],
            "requires": [
                "jdk.unsupported",
                "java.compiler",
            ],
            "requiresConcealed": {
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ]
            },
            "checkstyle": "com.oracle.svm.test",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
            ],
            "javaCompliance" : "21+",
            "jacoco" : "exclude",
        },

        "com.oracle.graal.pointsto.standalone.test.classes": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "compiler:GRAAL",
            ],
            "checkstyle": "com.oracle.svm.test",
            "workingSets": "SVM,Test",
            "annotationProcessors": [],
            "javaCompliance" : "21+",
            "testProject": True,
            "jacoco" : "exclude",
        },

        "com.oracle.graal.reachability": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.graal.pointsto",
            ],
            "requiresConcealed": {
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                ]
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude", # experimental code not used in production
        },

        "com.oracle.svm.hosted": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.graal.reachability",
                "com.oracle.svm.core.graal.amd64",
                "com.oracle.svm.shaded.org.capnproto",
                "SVM_CONFIGURE",
            ],
            "requires" : [
                "jdk.jfr",
                "jdk.management",
                "java.instrument",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal",
                    "jdk.internal.access",
                    "jdk.internal.event",
                    "jdk.internal.loader",
                    "jdk.internal.misc",
                    "jdk.internal.vm",
                    "jdk.internal.vm.annotation",
                    "jdk.internal.foreign",
                    "sun.net.www",
                    "sun.reflect.annotation",
                    "sun.security.jca",
                    "sun.security.provider",
                    "sun.security.x509",
                    "sun.util.locale.provider",
                    "sun.util.resources",
                    "jdk.internal.module",
                    "sun.text.spi",
                    "jdk.internal.reflect",
                    "sun.nio.ch",
                    "sun.util.cldr",
                    "sun.util.locale",
                    "sun.util.spi",
                    "sun.invoke.util",
                ],
                "java.management": [
                    "com.sun.jmx.mbeanserver", # Needed for javadoc links (MXBeanIntrospector,DefaultMXBeanMappingFactory, MXBeanProxy)
                    "sun.management", # Needed for javadoc links (MappedMXBeanType)
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.code.site",
                    "jdk.vm.ci.hotspot",
                    "jdk.vm.ci.runtime",
                    "jdk.vm.ci.aarch64",
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.common",
                    "jdk.vm.ci.riscv64"
                ],
                "jdk.management": [
                    "com.sun.management.internal"
                ],
                "jdk.jfr": [
                    "jdk.jfr.internal",
                    "jdk.jfr.internal.event",
                    "jdk.jfr.internal.jfc",
                ],
            },
            "javaCompliance" : "24+",
            "checkstyleVersion": "10.21.0",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "include",
            "jacocoExcludePackage": [
                "com.oracle.svm.hosted.dashboard",
            ],
        },

        "com.oracle.svm.core.foreign": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.core"
            ],
            "requiresConcealed": {
                "java.base": [
                    "jdk.internal.misc",
                    "jdk.internal.util",
                    "jdk.internal.access.foreign",
                    "jdk.internal.vm.vector",
                    "jdk.internal.foreign",
                    "jdk.internal.foreign.abi",
                    "jdk.internal.foreign.abi.x64",
                    "jdk.internal.foreign.abi.x64.sysv",
                    "jdk.internal.foreign.abi.x64.windows",
                    "jdk.internal.foreign.abi.aarch64",
                    "jdk.internal.foreign.abi.aarch64.macos",
                    "jdk.internal.foreign.abi.aarch64.linux",
                    "jdk.internal.foreign.layout",
                    "jdk.internal.loader",
                    "jdk.internal.reflect",
                    "jdk.internal.vm.annotation",
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.aarch64",
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation"
                ],
            },
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "checkstyle": "com.oracle.svm.core",
            "workingSets": "SVM",
            # disable coverage as long it cannot run on JDK latest [GR-59586]
            "jacoco" : "exclude",
        },

        "com.oracle.svm.hosted.foreign": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.hosted",
                "com.oracle.svm.configure",
                "com.oracle.svm.core.foreign"
            ],
            "distDependencies": [
                "SVM_CONFIGURE"
            ],
            "requiresConcealed": {
                "java.base": [
                    "jdk.internal.misc",
                    "jdk.internal.util",
                    "jdk.internal.foreign",
                    "jdk.internal.foreign.abi",
                    "jdk.internal.foreign.abi.x64.windows",
                    "jdk.internal.foreign.abi.x64.sysv",
                    "jdk.internal.foreign.abi.aarch64",
                    "jdk.internal.foreign.abi.aarch64.macos",
                    "jdk.internal.foreign.abi.aarch64.linux",
                    "jdk.internal.foreign.layout",
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.aarch64",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.amd64",
                ],
            },
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "checkstyle": "com.oracle.svm.hosted",
            "workingSets": "SVM",
            # disable coverage as long it cannot run on JDK latest [GR-59586]
            "jacoco" : "exclude",
        },

        # Native libraries below explicitly set _FORTIFY_SOURCE to 0. This constant controls how glibc handles some
        # functions that can cause a stack overflow like snprintf. If set to 1 or 2, it causes glibc to use internal
        # functions with extra checking that are not available in all libc implementations. Different distros use
        # different defaults for this constant (e.g., gcc on Ubuntu 18.04 sets it to 2), so we set it to 0 here.
        "com.oracle.svm.native.libchelper": {
            "subDir": "src",
            "native": "static_lib",
            "multitarget": {
                "libc": ["glibc", "musl", "default"],
            },
            "os": {
                "solaris": {
                    "ignore": "solaris is not supported",
                },
                "windows": {
                    "cflags": ["-Zi", "-O2", "-D_LITTLE_ENDIAN"],
                },
                "linux": {
                    "cflags": ["-g", "-gdwarf-5", "-fPIC", "-O2", "-D_LITTLE_ENDIAN", "-ffunction-sections", "-fdata-sections", "-fvisibility=hidden", "-D_FORTIFY_SOURCE=0"],
                },
                "<others>": {
                    "cflags": ["-g", "-gdwarf-5", "-fPIC", "-O2", "-D_LITTLE_ENDIAN", "-ffunction-sections", "-fdata-sections", "-fvisibility=hidden", "-D_FORTIFY_SOURCE=0"],
                },
            },
            "jacoco" : "exclude",
        },

        "com.oracle.svm.native.reporterchelper": {
            "subDir": "src",
            "native": "shared_lib",
            "deliverable": "reporterchelper",
            "platformDependent": True,
            "use_jdk_headers": True,
            "os_arch": {
                "windows": {
                    "<others>": {
                        "cflags": ["-g", "-O2", "-Wall"]
                    }
                },
                "<others>": {
                    "<others>": {
                        "cflags": ["-g", "-O2", "-Wall", "-Werror"],
                    },
                },
            },
            "jacoco" : "exclude",
        },

        "com.oracle.svm.native.darwin": {
            "subDir": "src",
            "native": "static_lib",
            "os_arch": {
                "darwin": {
                    "<others>": {
                        "cflags": ["-ObjC", "-fPIC", "-O1", "-D_LITTLE_ENDIAN", "-ffunction-sections", "-fdata-sections", "-fvisibility=hidden", "-D_FORTIFY_SOURCE=0"],
                    },
                },
                "<others>": {
                    "<others>": {
                        "ignore": "only needed on darwin",
                    },
                },
            },
            "jacoco" : "exclude",
        },

        "com.oracle.svm.native.jvm.posix": {
            "subDir": "src",
            "native": "static_lib",
            "deliverable" : "jvm",
            "use_jdk_headers" : True,
            "multitarget": {
                "libc": ["glibc", "musl", "default"],
            },
            "os" : {
                "darwin": {
                    "cflags": ["-g", "-fPIC", "-O2", "-ffunction-sections", "-fdata-sections", "-fvisibility=hidden"],
                },
                "linux": {
                    "cflags": ["-g", "-gdwarf-5", "-fPIC", "-O2", "-ffunction-sections", "-fdata-sections", "-fvisibility=hidden", "-D_FORTIFY_SOURCE=0", "-D_GNU_SOURCE"],
                },
                "<others>": {
                    "ignore": "only darwin and linux are supported",
                },
            },
            "dependencies": [
                "svm-jvmfuncs-fallback-builder",
            ],
            "jacoco" : "exclude",
        },

        "com.oracle.svm.native.jvm.windows": {
            "subDir": "src",
            "native": "static_lib",
            "deliverable" : "jvm",
            "use_jdk_headers" : True,
            "os_arch" : {
                "windows": {
                    "amd64" : {
                        "cflags": ["-MD", "-Zi", "-O2", "-DJNIEXPORT="],
                    },
                },
                "<others>": {
                    "<others>": {
                        "ignore": "only windows is supported",
                    },
                },
            },
            "dependencies": [
                "svm-jvmfuncs-fallback-builder",
            ],
            "jacoco" : "exclude",
        },

        "com.oracle.svm.native.libcontainer": {
            "subDir": "src",
            "native": "static_lib",
            "multitarget": {
                "libc": ["glibc", "musl", "default"],
            },
            "deliverable" : "svm_container",
            "os_arch": {
                "linux": {
                    "<others>": {
                        "cflags": ["-O2", "-fno-rtti", "-fno-exceptions", "-fvisibility=hidden", "-fPIC",
                                   # defines
                                   "-DNATIVE_IMAGE", "-DLINUX", "-DINCLUDE_SUFFIX_COMPILER=_gcc",
                                   # uncomment to enable debugging
                                   # Note: -O0 might run into linker error because it does not purge unused symbols,
                                   # e.g., '__cxa_pure_virtual'. -O1 or higher avoids the problem.
                                   # "-DASSERT", "-DPRINT_WARNINGS", "-g", "-O1", "-DLOG_LEVEL=6",
                                   # include dirs
                                   "-I<path:com.oracle.svm.native.libcontainer>/src/java.base/share/native/include",
                                   "-I<path:com.oracle.svm.native.libcontainer>/src/java.base/unix/native/include",
                                   "-I<path:com.oracle.svm.native.libcontainer>/src/hotspot",
                                   "-I<path:com.oracle.svm.native.libcontainer>/src/hotspot/share",
                                   "-I<path:com.oracle.svm.native.libcontainer>/src/hotspot/os/linux",
                                   "-I<path:com.oracle.svm.native.libcontainer>/src/hotspot/os/posix",
                                   "-I<path:com.oracle.svm.native.libcontainer>/src/hotspot/os/posix/include",
                                   "-I<path:com.oracle.svm.native.libcontainer>/src/svm",
                                   "-I<path:com.oracle.svm.native.libcontainer>/src/svm/share",
                                   # HotSpot standard flags
                                   # See https://github.com/openjdk/jdk/blob/master/make/autoconf/flags-cflags.m4
                                   # C++ standard
                                   "-std=c++14",
                                   # Always enable optional macros
                                   "-D__STDC_FORMAT_MACROS", "-D__STDC_LIMIT_MACROS", "-D__STDC_CONSTANT_MACROS",
                        ],
                        "ldflags": ["-Wl,-z,noexecstack"],
                    },
                },
                "<others>": {
                    "<others>": {
                        "ignore": "only needed on linux",
                    },
                },
            },
            "jacoco" : "exclude",
        },

        "svm-jvmfuncs-fallback-builder": {
            "class" : "SubstrateJvmFuncsFallbacksBuilder",
        },

        "com.oracle.svm.driver": {
            "subDir": "src",
            "sourceDirs": [
                "src",
                "resources"
            ],
            "dependencies": [
                "com.oracle.svm.hosted",
                "com.oracle.svm.driver.launcher",
            ],
            "requires" : [
                "jdk.management",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.jimage",
                ],
                "jdk.jfr": [
                    "jdk.jfr.internal",
                ],
            },
            "checkstyle": "com.oracle.svm.hosted",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "24+",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.driver.launcher": {
            "subDir": "src",
            "sourceDirs": [
                "src",
                "resources"
            ],
            "checkstyle": "com.oracle.svm.hosted",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "21+",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.test.junit.hosted": {
            "description": "JUnit tests that run on HotSpot with mx unittest, including tests for the Native Image builder and driver.",
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "mx:JUNIT_TOOL",
                "SVM",
                "SVM_DRIVER",
                "SVM_CONFIGURE",
                "SVM_FOREIGN",
                "compiler:GRAAL_TEST",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.module",
                ],
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ]
            },
            "checkstyle": "com.oracle.svm.test",
            "workingSets": "SVM,Test",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance": "24+",
            "jacoco": "exclude",
            "testProject": True,
        },

        "com.oracle.svm.libjvm": {
            "subDir": "src",
            "sourceDirs": [
                "src",
                "resources"
            ],
            "dependencies": [
                "com.oracle.svm.core",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code.stack",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "checkstyle": "com.oracle.svm.hosted",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "24+",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.junit": {
            "subDir": "src",
            "sourceDirs": [
                "src",
                "resources",
            ],
            "dependencies": [
                "SVM_SHARED",
                "mx:JUNIT_TOOL",
            ],
            "checkstyle": "com.oracle.svm.core",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "24+",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.test": {
            "description": "Standalone Java agent and class-initialization tests, run with mx javaagenttest and mx clinittest.",
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "mx:JUNIT",
                "sdk:NATIVEIMAGE",
                "SVM",
            ],
            "requires": [
                "java.instrument",
            ],
            "requiresConcealed": {
                "java.base": ["jdk.internal.misc"],
            },
            "checkstyle": "com.oracle.svm.test",
            "checkstyleVersion" : "10.21.0",
            "javaCompliance": "24+",
            "workingSets": "SVM,Test",
            "testProject": True,
            "jacoco": "exclude",
        },

        "com.oracle.svm.test.api": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [],
            "checkstyle": "com.oracle.svm.test",
            "javaCompliance": "24+",
            "workingSets": "SVM,Test",
            "testProject": True,
            "jacoco": "exclude",
        },

        "com.oracle.svm.test.junit.nativeimage": {
            "description": "Native Image-specific JUnit tests that run with mx native-unittest.",
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "mx:JUNIT_TOOL",
                "sdk:NATIVEIMAGE",
                "SVM",
                "SVM_TEST_API",
            ],
            "requires": [
                "java.compiler",
                "java.desktop",
                "jdk.jfr",
                "java.xml",
                "java.management",
                "jdk.management.jfr",
                "java.rmi",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.loader",
                    "jdk.internal.misc",
                    "jdk.internal.reflect",
                    "jdk.internal.vm",
                    "sun.security.jca",
                ],
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation"
                ]
            },
            "checkstyle": "com.oracle.svm.test",
            "workingSets": "SVM",
            "testProject": True,
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "24+",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.test.junit.shared": {
            "description": "JUnit tests that run on HotSpot with mx unittest and in Native Image with mx native-unittest.",
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "mx:JUNIT",
                "SVM",
                "SVM_CONFIGURE",
                "SVM_TEST_API",
            ],
            "requires": [
                "java.management",
            ],
            "requiresConcealed": {
                "jdk.internal.vm.ci": ["jdk.vm.ci.meta"],
            },
            "checkstyle": "com.oracle.svm.test",
            "javaCompliance": "24+",
            "workingSets": "SVM,Test",
            "testProject": True,
            "jacoco": "exclude",
        },

        "com.oracle.svm.test.junit.desktop": {
            "description": "JUnit tests for java.desktop and native library linkage. Run them with mx gate --tags java_desktop_integration.",
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "mx:JUNIT",
                "sdk:NATIVEIMAGE",
                "SVM",
                "SVM_TEST_API",
            ],
            "requires": ["java.desktop"],
            "checkstyle": "com.oracle.svm.test",
            "workingSets": "SVM,Test",
            "testProject": True,
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance": "24+",
            "jacoco": "exclude",
        },

        "com.oracle.svm.test.debug": {
            "description": "Standalone tests for Native Image debug information and GDB support.",
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "sdk:NATIVEIMAGE",
                "SVM",
            ],
            "requiresConcealed": {
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "checkstyle": "com.oracle.svm.test",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance": "21+",
            "jacoco": "exclude",
            "testProject": True,
        },

        "com.oracle.svm.test.debug.missing.classes": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
            ],
            "checkstyle": "com.oracle.svm.test",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance": "21+",
            "jacoco": "exclude",
            "testProject": True,
        },

        "com.oracle.svm.with.space.test": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "mx:JUNIT_TOOL",
                "sdk:NATIVEIMAGE",
            ],
            "checkstyle": "com.oracle.svm.test",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "21+",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.configure.test": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "mx:JUNIT_TOOL",
                "sdk:NATIVEIMAGE",
                "com.oracle.svm.configure",
                "SVM_TEST_API",
            ],
            "checkstyle": "com.oracle.svm.test",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "24+",
            "testProject": True,
            "jacoco" : "exclude",
        },

        "com.oracle.svm.tutorial" : {
            "subDir": "src",
            "sourceDirs" : ["src"],
            "dependencies" : ["sdk:NATIVEIMAGE"],
            "checkstyle" : "com.oracle.svm.hosted",
            "javaCompliance" : "21+",
            "workingSets" : "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.objectfile" : {
            "subDir": "src",
            "sourceDirs" : ["src"],
            "dependencies" : [
                "compiler:GRAAL",
                "sdk:NATIVEIMAGE",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.misc",
                    "jdk.internal.ref",
                    "sun.nio.ch",
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.aarch64",
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "checkstyle" : "com.oracle.svm.hosted",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets" : "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.graal": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.hosted",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.misc",
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.aarch64",
                    "jdk.vm.ci.code.site",
                    "jdk.vm.ci.runtime",
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.code.stack",
                    "jdk.vm.ci.hotspot",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation"
                ],
            },
            "checkstyle": "com.oracle.svm.hosted",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "jacoco" : "include",
            "jacocoExcludePackages": [
                "com.oracle.svm.graal.meta",
                "com.oracle.svm.graal.substitutions",
            ],
        },

        "com.oracle.svm.graalos": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "SVM_SHARED",
            ],
            "requiresConcealed": {
                "java.base": [
                    "jdk.internal.misc",
                    "jdk.internal.util",
                    "sun.nio.fs",
                ],
            },
            "javaCompliance": "24+",
            "workingSets": "graalos-support",
            "annotationProcessors": [
                "SVM_PROCESSOR",
            ],
            "checkPackagePrefix": False,
        },

        # This is a transitional project that can be referenced from both the guest module and the builder
        # module. It is intended as a staging place for code that eventually should go into the guest, but
        # is currently still referenced in the builder. Eventually, all content of this project should move
        # into `com.oracle.svm.guest`. It is important that this project only depends on content that
        # should be in the guest. In particular, there should be no dependencies on builder code.
        "com.oracle.svm.guest.staging": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "sdk:NATIVEIMAGE",
                "SVM_SHARED",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.access",
                    "jdk.internal.misc",
                    "jdk.internal.reflect",
                    "sun.reflect.annotation",
                    "sun.reflect.generics.factory",
                    "sun.reflect.generics.repository",
                    "jdk.internal.vm.annotation",
                    "sun.security.util",
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        # Keep the platform dependency boundaries even though these projects ship in the same module.
        "com.oracle.svm.guest.staging.core.posix": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.guest.staging",
                "sdk:NATIVEIMAGE",
                "SVM_SHARED",
            ],
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.guest.staging.core.windows": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.guest.staging",
                "sdk:NATIVEIMAGE",
                "SVM_SHARED",
            ],
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.jvmci.guest.staging": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.shared": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "sdk:NATIVEIMAGE",
                "sdk:COLLECTIONS",
                "compiler:GRAAL_OPTIONS",
                "espresso-shared:ESPRESSO_SVM",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.module",
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.jvmci.shared": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "sdk:NATIVEIMAGE",
                "SVM_SHARED",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.meta",
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.guest": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "sdk:NATIVEIMAGE",
                "SVM_GUEST_STAGING",
                "SVM_SHARED",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.misc"
                ],
            },
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.jvmci.guest": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.bench": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "sdk:NATIVEIMAGE",
            ],
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "21+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.truffle": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.core.auximage",
                "com.oracle.svm.graal",
                "truffle:TRUFFLE_API",
                "truffle:TRUFFLE_ISOLATE",
                "truffle:TRUFFLE_RUNTIME",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.misc",
                ],
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.aarch64",
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.code.stack"
                ]
            },
            "checkstyle": "com.oracle.svm.hosted",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
                "truffle:TRUFFLE_DSL_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.truffle.nfi.none": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "javaCompliance" : "21+",
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.truffle.nfi": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.truffle",
            ],
            "checkstyle": "com.oracle.svm.hosted",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
                "truffle:TRUFFLE_DSL_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.truffle.nfi.posix": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.truffle.nfi",
            ],
            "checkstyle": "com.oracle.svm.hosted",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
                "truffle:TRUFFLE_DSL_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.truffle.nfi.windows": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.truffle.nfi",
            ],
            "checkstyle": "com.oracle.svm.hosted",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
                "truffle:TRUFFLE_DSL_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.polyglot": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "dependencies": [
                "sdk:NATIVEIMAGE"
            ],
            "checkstyle": "com.oracle.svm.core",
            "javaCompliance" : "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.configure": {
            "subDir": "src",
            "sourceDirs": [
                "src",
                "resources",
            ],
            "dependencies": [
                "com.oracle.svm.util",
                "compiler:GRAAL",
                "sdk:NATIVEIMAGE",
                "sdk:COLLECTIONS",
            ],
            "requiresConcealed": {
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ]
            },
            "checkstyle": "com.oracle.svm.hosted",
            "workingSets": "SVM",
            "annotationProcessors": [
            ],
            "javaCompliance" : "24+",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.jvmtiagentbase": {
            "subDir": "src",
            "sourceDirs": [
                "src",
            ],
            "dependencies": [
                "com.oracle.svm.core",
            ],
            "checkstyle": "com.oracle.svm.hosted",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "24+",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.agent": {
            "subDir": "src",
            "sourceDirs": [
                "src",
                "resources"
            ],
            "dependencies": [
                "JVMTI_AGENT_BASE",
                "com.oracle.svm.configure",
                "com.oracle.svm.driver",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ]
            },
            "checkstyle": "com.oracle.svm.hosted",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "24+",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.diagnosticsagent": {
            "subDir": "src",
            "sourceDirs": [
                "src",
                "resources"
            ],
            "dependencies": [
                "JVMTI_AGENT_BASE",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.loader",
                ],
            },
            "checkstyle": "com.oracle.svm.hosted",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "24+",
            "jacoco" : "exclude",
        },

        "com.oracle.svm.truffle.tck" : {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.hosted",
                "truffle:TRUFFLE_RUNTIME",
                "sdk:NATIVEIMAGE",
                "sdk:NATIVEBRIDGE",
            ],
            "requiresConcealed": {
                "jdk.internal.vm.ci": [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.common",
                ]
            },
            "checkstyle" : "com.oracle.svm.hosted",
            "workingSets": "SVM",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "SVM_PROCESSOR",
            ],
            "javaCompliance" : "24+",
            "jacoco" : "exclude",
            "graalCompilerSourceEdition": "ignore",
        },

        "com.oracle.svm.interpreter.metadata": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.core",
                "com.oracle.graal.pointsto",
            ],
            "requiresConcealed" : {
                "java.base" : [
                    "jdk.internal.misc", # Unsafe
                    "jdk.internal.vm.annotation",
                ],
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.common",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "checkstyle": "com.oracle.svm.interpreter",
            "javaCompliance": "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "substratevm:SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco": "exclude",
        },

        "com.oracle.svm.interpreter": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.interpreter.metadata",
                "com.oracle.svm.core.graal.aarch64",
                "com.oracle.svm.graal",
            ],
            "requires" : [
                "java.base"
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.code.site",
                ],
                "java.base" : [
                    "jdk.internal.misc", # Unsafe
                ],
            },
            "checkstyleVersion" : "10.21.0",
            "javaCompliance": "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "substratevm:SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco": "exclude",
        },

        "com.oracle.svm.interpreter.hosted": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.interpreter",
                "com.oracle.svm.interpreter.metadata",
                "com.oracle.svm.hosted",
                "com.oracle.graal.pointsto",
                "com.oracle.svm.core.graal.aarch64",
                "com.oracle.svm.graal",
                "compiler:GRAAL",
            ],
            "requires" : [
                "java.base"
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.code.site",
                ],
                "java.base" : [
                    "jdk.internal.misc", # Unsafe
                ],
            },
            "checkstyle": "com.oracle.svm.interpreter",
            "javaCompliance": "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "substratevm:SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco": "exclude",
        },

        "com.oracle.svm.interpreter.ristretto": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.interpreter",
                "com.oracle.svm.interpreter.metadata",
                "com.oracle.svm.core.graal.aarch64",
                "com.oracle.svm.graal",
                "compiler:GRAAL",
            ],
            "requires" : [
                "java.base"
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.code.site",
                ],
            },
            "checkstyle": "com.oracle.svm.interpreter",
            "javaCompliance": "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "substratevm:SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco": "exclude",
        },

        # Common project both jdwp.server and jdwp.resident.
        "com.oracle.svm.jdwp.bridge": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "SVM_GUEST_STAGING",
                "SVM_SHARED",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
            },
            "checkstyle": "com.oracle.svm.interpreter",
            "javaCompliance": "24+",
            "annotationProcessors": [
                "compiler:GRAAL_PROCESSOR",
                "substratevm:SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco": "exclude",
        },

        # JDWP server, should run on HotSpot and as a shared library e.g. libsvmjdwp.so
        "com.oracle.svm.jdwp.server": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.interpreter.metadata",
                "com.oracle.svm.jdwp.bridge",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                ],
                "java.base" : [
                    "jdk.internal.misc", # Signal
                ],
            },
            "checkstyle": "com.oracle.svm.interpreter",
            "javaCompliance": "24+",
            "annotationProcessors": [
                "substratevm:SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco": "exclude",
        },

        # JDWP implementation bits that are included in the application.
        "com.oracle.svm.jdwp.resident": {
            "subDir": "src",
            "sourceDirs": ["src"],
            "dependencies": [
                "com.oracle.svm.interpreter",
                "com.oracle.svm.jdwp.bridge",
            ],
            "requiresConcealed" : {
                "jdk.internal.vm.ci" : [
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.meta.annotation",
                    "jdk.vm.ci.code",
                ],
                "java.base" : [
                    "jdk.internal.misc", # Signal
                ],
            },
            "checkstyle": "com.oracle.svm.interpreter",
            "javaCompliance": "24+",
            "annotationProcessors": [
                "substratevm:SVM_PROCESSOR",
            ],
            "workingSets": "SVM",
            "jacoco": "exclude",
        },
    },

    "distributions": {
        #
        # External Distributions
        #
        "SVM_PROCESSOR" : {
            "subDir": "src",
            "dependencies" : [
                "com.oracle.svm.processor",
             ],
            "distDependencies": [
                "compiler:GRAAL_PROCESSOR",
            ],
            "maven": False,
        },

        "SVM": {
            "subDir": "src",
            "description" : "SubstrateVM image builder components",
            "dependencies": [
                "com.oracle.svm.graal",
                "com.oracle.svm.hosted",
                "com.oracle.svm.core",
                "com.oracle.svm.core.graal.amd64",
                "com.oracle.svm.core.graal.aarch64",
                "com.oracle.svm.core.graal.riscv64",
                "com.oracle.svm.core.posix",
                "com.oracle.svm.core.windows",
                "com.oracle.svm.core.auximage",
                "com.oracle.svm.core.genscavenge",
                "com.oracle.svm.core.g1",
                "com.oracle.svm.jdwp.resident",
                "com.oracle.svm.interpreter.ristretto",
            ],
            "distDependencies": [
                "sdk:NATIVEIMAGE",
                "OBJECTFILE",
                "POINTSTO",
                "SVM_CAPNPROTO_RUNTIME",
                "compiler:GRAAL",
                "NATIVE_IMAGE_BASE",
                "SVM_CONFIGURE",
                "SVM_GUEST_STAGING",
                "SVM_SHARED",
                "SVM_JVMCI_GUEST_STAGING",
                "SVM_JVMCI_SHARED",
                "compiler:HOSTVMACCESS",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.builder",
                "exports" : [
                    "com.oracle.svm.hosted                        to java.base",
                    """* to org.graalvm.nativeimage.base,
                            jdk.graal.compiler,
                            org.graalvm.nativeimage.driver,
                            org.graalvm.nativeimage.libjvm,
                            org.graalvm.nativeimage.librarysupport,
                            org.graalvm.nativeimage.junitsupport,
                            org.graalvm.nativeimage.llvm,
                            org.graalvm.nativeimage.agent.jvmtibase,
                            org.graalvm.nativeimage.agent.tracing,
                            org.graalvm.nativeimage.agent.diagnostics,
                            org.graalvm.nativeimage.enterprise.builder.test,
                            org.graalvm.nativeimage.enterprise.testrunner,
                            com.oracle.svm.svm_enterprise,
                            com.oracle.svm.svm_enterprise.llvm,
                            com.oracle.svm_enterprise.ml_dataset,
                            org.graalvm.extraimage.builder,
                            org.graalvm.extraimage.librarysupport,
                            com.oracle.svm.extraimage_enterprise,
                            org.graalvm.nativeimage.foreign,
                            com.oracle.svm.jdwp.server,
                            org.graalvm.truffle.runtime.svm,
                            com.oracle.truffle.enterprise.svm""",
                    "com.oracle.svm.hosted.c.libc to com.oracle.graal.sandbox",
                    "com.oracle.svm.jdwp.bridge                        to com.oracle.svm.jdwp.server",
                    "com.oracle.svm.jdwp.bridge.nativebridge           to com.oracle.svm.jdwp.server",
                    "com.oracle.svm.jdwp.bridge.jniutils               to com.oracle.svm.jdwp.server",
                    "com.oracle.svm.interpreter.metadata               to com.oracle.svm.jdwp.server",
                    "com.oracle.svm.interpreter.metadata.serialization to com.oracle.svm.jdwp.server",
                ],
                "opens" : [
                    "com.oracle.svm.core                          to jdk.graal.compiler",
                    "com.oracle.svm.core.nodes                    to jdk.graal.compiler",
                    "com.oracle.svm.core.graal.amd64              to jdk.graal.compiler",
                    "com.oracle.svm.core.graal.nodes              to jdk.graal.compiler",
                    "com.oracle.svm.core.graal.snippets           to jdk.graal.compiler",
                    "com.oracle.svm.hosted.fieldfolding           to jdk.graal.compiler",
                    "com.oracle.svm.hosted.phases                 to jdk.graal.compiler",
                    "com.oracle.svm.hosted.reflect                to jdk.graal.compiler",
                ],
                "requires": [
                    "java.management",
                    "jdk.management",
                    "transitive org.graalvm.nativeimage",
                    "transitive org.graalvm.nativeimage.base",
                    "transitive org.graalvm.nativeimage.objectfile",
                    "transitive org.graalvm.nativeimage.pointsto",
                    "transitive org.graalvm.nativeimage.guest.staging",
                    "transitive org.graalvm.nativeimage.shared",
                    "transitive org.graalvm.nativeimage.jvmci.shared",
                    "org.graalvm.nativeimage.jvmci.guest.staging",
                    "org.graalvm.collections",
                    "org.graalvm.truffle.compiler",
                    "org.graalvm.nativeimage.configure",
                    "org.graalvm.nativeimage.libgraal",
                    "org.graalvm.espresso.shared.svm",
                    "jdk.graal.compiler.vmaccess",
                ],
                "uses" : [
                    "org.graalvm.nativeimage.Platform",
                    "jdk.graal.compiler.options.OptionDescriptors",
                    "com.oracle.svm.hosted.NativeImageClassLoaderPostProcessing",
                    "com.oracle.svm.hosted.NativeImageGeneratorRunnerProvider",
                    "java.util.spi.ResourceBundleControlProvider",
                    "com.oracle.svm.core.feature.AutomaticallyRegisteredFeatureServiceRegistration",
                    "com.oracle.svm.core.singleton.AutomaticallyRegisteredImageSingletonServiceRegistration",
                ],
                "requiresConcealed": {
                    "jdk.internal.vm.ci": [
                        "jdk.vm.ci.common",
                        "jdk.vm.ci.meta",
                        "jdk.vm.ci.meta.annotation",
                        "jdk.vm.ci.code",
                        "jdk.vm.ci.services",
                        "jdk.vm.ci.runtime",
                        "jdk.vm.ci.amd64",
                        "jdk.vm.ci.aarch64",
                        "jdk.vm.ci.hotspot",
                    ],
                    "java.base": [
                        "sun.reflect.annotation",
                        "sun.reflect.generics.reflectiveObjects",
                        "sun.reflect.generics.repository",
                        "sun.reflect.generics.tree",
                        "sun.reflect.generics.scope",
                        "sun.util.calendar",
                        "sun.util.locale",
                        "sun.security.jca",
                        "sun.security.util",
                        "sun.security.provider",
                        "sun.security.ssl",
                        "com.sun.crypto.provider",
                        "sun.reflect.generics.repository",
                        "sun.util.locale.provider",
                        "sun.util.cldr",
                        "sun.util.resources",
                        "sun.invoke.util",
                        "sun.net",
                    ],
                    "java.management": [
                        "sun.management",
                    ],
                },
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "SVM_GRAALOS_SUPPORT": {
            "subDir": "src",
            "dependencies": [
                "com.oracle.svm.graalos",
            ],
            "distDependencies": [
                "SVM_SHARED",
            ],
            "maven": False,
        },

        "SVM_SHARED": {
            "subDir": "src",
            "description" : "Module for sharing code that is used in both, the builder and the guest context",
            "dependencies": [
                "com.oracle.svm.shared",
            ],
            "distDependencies": [
                "sdk:NATIVEIMAGE",
                "sdk:COLLECTIONS",
                "compiler:GRAAL_OPTIONS",
                "espresso-shared:ESPRESSO_SVM",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.shared",
                "exports" : [
                    "com.oracle.svm.shared.util to svm.graalos.support",
                    """* to
                            com.oracle.svm.extraimage_enterprise,
                            com.oracle.svm.jdwp.server,
                            com.oracle.svm.svm_enterprise,
                            com.oracle.svm.svm_enterprise.llvm,
                            com.oracle.svm_enterprise.ml_dataset,
                            com.oracle.truffle.enterprise.svm,
                            org.graalvm.extraimage.builder,
                            org.graalvm.extraimage.librarysupport,
                            org.graalvm.nativeimage.agent.diagnostics,
                            org.graalvm.nativeimage.agent.jvmtibase,
                            org.graalvm.nativeimage.agent.tracing,
                            org.graalvm.nativeimage.base,
                            org.graalvm.nativeimage.builder,
                            org.graalvm.nativeimage.configure,
                            org.graalvm.nativeimage.driver,
                            org.graalvm.nativeimage.enterprise.builder.test,
                            org.graalvm.nativeimage.enterprise.testrunner,
                            org.graalvm.nativeimage.foreign,
                            org.graalvm.nativeimage.guest,
                            org.graalvm.nativeimage.guest.staging,
                            org.graalvm.nativeimage.jvmci.shared,
                            org.graalvm.nativeimage.junitsupport,
                            org.graalvm.nativeimage.llvm,
                            org.graalvm.nativeimage.pointsto,
                            org.graalvm.truffle.runtime.svm""",
                ],
                "opens" : [],
                "requires": [
                    "transitive org.graalvm.nativeimage",
                    "transitive org.graalvm.espresso.shared.svm",
                ],
                "uses" : [
                    "org.graalvm.nativeimage.Platform",
                ],
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "SVM_JVMCI_SHARED": {
            "subDir": "src",
            "description" : "Module for sharing JVMCI contracts between the builder and guest overlays",
            "dependencies": [
                "com.oracle.svm.jvmci.shared",
            ],
            "distDependencies": [
                "sdk:NATIVEIMAGE",
                "SVM_SHARED",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.jvmci.shared",
                "exports" : [
                    """com.oracle.svm.jvmci.shared.code to
                            jdk.graal.compiler,
                            com.oracle.svm.svm_enterprise,
                            org.graalvm.truffle.runtime.svm,
                            org.graalvm.extraimage.builder,
                            org.graalvm.nativeimage.builder,
                            org.graalvm.nativeimage.foreign,
                            org.graalvm.nativeimage.jvmci.guest,
                            org.graalvm.nativeimage.jvmci.guest.staging,
                            org.graalvm.nativeimage.llvm""",
                    """com.oracle.svm.jvmci.shared.meta to
                            com.oracle.svm.svm_enterprise,
                            org.graalvm.truffle.runtime.svm,
                            org.graalvm.extraimage.builder,
                            org.graalvm.nativeimage.builder,
                            org.graalvm.nativeimage.jvmci.guest,
                            org.graalvm.nativeimage.jvmci.guest.staging,
                            org.graalvm.nativeimage.llvm""",
                ],
                "opens" : [],
                "requires": [
                    "transitive org.graalvm.nativeimage",
                    "transitive org.graalvm.nativeimage.shared",
                    "transitive jdk.internal.vm.ci",
                ],
                "requiresConcealed": {
                    "jdk.internal.vm.ci": [
                        "jdk.vm.ci.code",
                        "jdk.vm.ci.meta",
                    ],
                },
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "SVM_JVMCI_GUEST_STAGING": {
            "subDir": "src",
            "description" : "Transitional JVMCI guest staging module",
            "dependencies": [
                "com.oracle.svm.jvmci.guest.staging",
            ],
            "distDependencies": [
                "SVM_JVMCI_SHARED",
                "SVM_GUEST_STAGING",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.jvmci.guest.staging",
                "exports" : [],
                "opens" : [],
                "requires": [
                    "transitive org.graalvm.nativeimage.jvmci.shared",
                    "transitive org.graalvm.nativeimage.guest.staging",
                ],
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "SVM_GUEST_STAGING": {
            "subDir": "src",
            "description" : "Transitional module that is loaded in the builder and the guest context",
            "dependencies": [
                "com.oracle.svm.guest.staging",
                "com.oracle.svm.guest.staging.core.posix",
                "com.oracle.svm.guest.staging.core.windows",
            ],
            "distDependencies": [
                "sdk:NATIVEIMAGE",
                "SVM_SHARED",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.guest.staging",
                "exports" : [
                    """* to org.graalvm.nativeimage.builder,
                            org.graalvm.nativeimage.llvm,
                            org.graalvm.extraimage.builder,
                            org.graalvm.nativeimage.guest,
                            org.graalvm.nativeimage.foreign,
                            org.graalvm.truffle.runtime.svm,
                            org.graalvm.nativeimage.agent.jvmtibase,
                            org.graalvm.nativeimage.enterprise.testrunner,
                            com.oracle.truffle.enterprise.svm,
                            com.oracle.svm.svm_enterprise""",
                ],
                "opens" : [],
                "requires": [
                    "transitive org.graalvm.nativeimage",
                    "jdk.graal.compiler.options",
                ],
                "uses" : [
                    "org.graalvm.nativeimage.Platform",
                ],
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "SVM_GUEST": {
            "subDir": "src",
            "description" : "SubstrateVM image guest context components",
            "dependencies": [
                "com.oracle.svm.guest",
            ],
            "distDependencies": [
                "sdk:NATIVEIMAGE",
                "SVM_GUEST_STAGING",
                "SVM_SHARED",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.guest",
                "exports" : [],
                "opens" : [],
                "requires": [
                    "transitive org.graalvm.nativeimage",
                    "transitive org.graalvm.nativeimage.guest.staging",
                ],
                "requiresConcealed": {
                    "java.base": [
                        "jdk.internal.misc",
                    ],
                },
                "uses" : [
                    "org.graalvm.nativeimage.Platform",
                ],
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "SVM_JVMCI_GUEST": {
            "subDir": "src",
            "description" : "JVMCI guest context components",
            "dependencies": [
                "com.oracle.svm.jvmci.guest",
            ],
            "distDependencies": [
                "SVM_JVMCI_GUEST_STAGING",
                "SVM_GUEST",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.jvmci.guest",
                "exports" : [],
                "opens" : [],
                "requires": [
                    "transitive org.graalvm.nativeimage.jvmci.guest.staging",
                    "transitive org.graalvm.nativeimage.guest",
                ],
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "SVM_CAPNPROTO_RUNTIME" : {
            "subDir" : "src",
            "description" : "Capn Proto Runtime shaded module.",
            "sourceDirs" : ["src"],
            "javaCompliance" : "17+",
            "dependencies" : [
                "com.oracle.svm.shaded.org.capnproto",
            ],
             "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.shaded.capnproto",
                 "exports" : [
                    "com.oracle.svm.shaded.org.capnproto",
                 ]
            },
            "allowsJavadocWarnings" : True,
            "noMavenJavadoc": True,
            "maven": False,
        },

        "JVMTI_AGENT_BASE": {
            "subDir": "src",
            "description": "Base framework for creating a JVMTI agent.",
            "dependencies": [
                "com.oracle.svm.jvmtiagentbase",
            ],
            "distDependencies": [
                "SVM",
                "SVM_DRIVER",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.agent.jvmtibase",
                "exports" : [
                    "com.oracle.svm.jvmtiagentbase",
                    "com.oracle.svm.jvmtiagentbase.jvmti",
                ],
                "requires": [
                  "org.graalvm.nativeimage.builder",
                ],
            },
            "maven": False,
        },

        "LIBRARY_SUPPORT": {
            "subDir": "src",
            "description" : "Native Image feature-based support for important non-JDK languages (e.g. Groovy)",
            "dependencies": [
                "com.oracle.svm.polyglot",
            ],
            "distDependencies": [
                "sdk:NATIVEIMAGE",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.librarysupport",
                "exports" : [
                    "* to org.graalvm.nativeimage.builder",
                ],
                "requires": [
                  "jdk.graal.compiler",
                ],
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "JUNIT_SUPPORT": {
            "subDir": "src",
            "description" : "SubstrateVM support for building JUnit test into image",
            "dependencies": [
                "com.oracle.svm.junit",
            ],
            "distDependencies": [
                "sdk:NATIVEIMAGE",
                "SVM",
                "compiler:GRAAL",
                "mx:JUNIT_TOOL",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.junitsupport",
                "exports" : [
                    "* to org.graalvm.nativeimage.builder,org.graalvm.nativeimage.base,org.graalvm.nativeimage.pointsto"
                ],
                "requires" : [
                    "static com.oracle.mxtool.junit",
                    "static junit",
                    "static hamcrest",
                    "org.graalvm.collections",
                ]
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "OBJECTFILE": {
            "subDir": "src",
            "description" : "SubstrateVM object file writing library",
            "dependencies": [
                "com.oracle.objectfile"
            ],
            "distDependencies": [
                "sdk:NATIVEIMAGE",
                "compiler:GRAAL",
            ],
            "moduleInfo" : {
              "name" : "org.graalvm.nativeimage.objectfile",
              "exports" : [
                "com.oracle.objectfile",
                "com.oracle.objectfile.io",
                "com.oracle.objectfile.debuginfo",
                "com.oracle.objectfile.debugentry",
                "com.oracle.objectfile.debugentry.range",
                "com.oracle.objectfile.macho",
                "com.oracle.objectfile.elf",
              ],

              "requiresConcealed" : {
                "java.base" : [
                  "sun.nio.ch",
                  "jdk.internal.ref",
                ],
              },
              "requires": [
                "org.graalvm.collections",
              ],
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "TRUFFLE_RUNTIME_SVM_VERSION": {
            "type": "dir",
            "platformDependent": False,
            "layout": {
                "META-INF/graalvm/org.graalvm.truffle.runtime.svm/version": "dependency:sdk:VERSION/version",
            },
            "description": "SVM Runtime for Truffle version.",
            "maven": False,
        },

        "TRUFFLE_RUNTIME_SVM": {
            "subDir": "src",
            "description" : "SVM Runtime for Truffle languages.",
            "dependencies": [
                "com.oracle.svm.truffle",
                "com.oracle.svm.truffle.nfi",
                "com.oracle.svm.truffle.nfi.posix",
                "com.oracle.svm.truffle.nfi.windows",
                "TRUFFLE_RUNTIME_SVM_VERSION",
            ],
            "distDependencies": [
                "SVM",
                "OBJECTFILE",
                "POINTSTO",
                "truffle:TRUFFLE_RUNTIME",
                "truffle:TRUFFLE_ISOLATE",
            ],
            "optionalDependencies": [
                "truffle:TRUFFLE_ISOLATE",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.truffle.runtime.svm",
                "exports" : [
                    "com.oracle.svm.truffle.api to org.graalvm.truffle",
                    "* to org.graalvm.truffle.runtime.svm,com.oracle.truffle.enterprise.svm",
                ],
                "opens" : [
                    "com.oracle.svm.truffle to org.graalvm.nativeimage.builder,jdk.graal.compiler",
                    "com.oracle.svm.truffle.nfi to org.graalvm.nativeimage.builder,jdk.graal.compiler",
                    "com.oracle.svm.truffle.nfi.windows to org.graalvm.nativeimage.builder,jdk.graal.compiler",
                    "com.oracle.svm.truffle.nfi.posix to org.graalvm.nativeimage.builder,jdk.graal.compiler",
                    "com.oracle.svm.truffle.api to org.graalvm.nativeimage.builder,jdk.graal.compiler",
                    "com.oracle.svm.truffle.isolated to org.graalvm.nativeimage.builder,jdk.graal.compiler",
                ],
                "requires": [
                    "java.management",
                    "jdk.management",
                    # the runtime might not be available at runtime
                    # the module can still be used with the TruffleBaseFeature
                    "static org.graalvm.truffle.runtime",
                    "static org.graalvm.truffle.isolate",
                    "static org.graalvm.jniutils",
                    "static org.graalvm.nativebridge",
                    "jdk.graal.compiler",
                    "org.graalvm.collections",
                    "org.graalvm.polyglot",
                    "org.graalvm.truffle.compiler",
                ],
                "requiresConcealed": {
                    "jdk.internal.vm.ci": [
                        "jdk.vm.ci.common",
                        "jdk.vm.ci.meta",
                        "jdk.vm.ci.meta.annotation",
                        "jdk.vm.ci.code",
                        "jdk.vm.ci.services",
                        "jdk.vm.ci.runtime",
                        "jdk.vm.ci.amd64",
                        "jdk.vm.ci.aarch64",
                        "jdk.vm.ci.hotspot",
                    ],
                    "java.management": [
                        "sun.management",
                    ],
                },
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "TRUFFLE_GRAALVM_SUPPORT" : {
          "native" : True,
          "description" : "Truffle support distribution for SVM",
          "layout" : {
            "native-image.properties" : "file:mx.substratevm/macro-truffle.properties",
          },
          "maven" : False,
        },

        "TRUFFLE_SVM_GRAALVM_SUPPORT" : {
          "native" : True,
          "description" : "Truffle support distribution for SVM",
          "layout" : {
            "native-image.properties" : "file:mx.substratevm/macro-truffle-svm.properties",
          },
          "maven" : False,
        },

        #
        # Native Projects
        #
        "SVM_HOSTED_NATIVE": {
            "native": True,
            "platformDependent" : True,
            "platforms" : [
                "linux-amd64",
                "darwin-amd64",
                "windows-amd64",
            ],
            "os": {
                "linux": {
                    "layout": {
                        # on linux we want os-arch/libc directory structure
                        "./": [
                            "dependency:com.oracle.svm.native.libchelper/*",
                            "dependency:com.oracle.svm.native.jvm.posix/*",
                            "dependency:svm-static-library-symbols/*",
                            "dependency:com.oracle.svm.native.libcontainer/*",
                            "file:debug/include",
                            "file:src/com.oracle.svm.core/src/com/oracle/svm/core/gc/shared/include",
                        ],
                    },
                },
                "<others>": {
                    "layout": {
                        "./": [
                            "file:src/com.oracle.svm.core/src/com/oracle/svm/core/gc/shared/include",
                        ],
                        # on all other os's we don't want libc specific subdirectories
                        "include/": [
                            "dependency:com.oracle.svm.native.libchelper/include/*",
                            "file:debug/include/*",
                        ],
                        "<os>-<arch>/": [
                            "dependency:com.oracle.svm.native.libchelper/<os>-<arch>/default/*",
                            "dependency:com.oracle.svm.native.jvm.posix/<os>-<arch>/default/*",
                            "dependency:svm-static-library-symbols/<os>-<arch>/default/*",
                            "dependency:com.oracle.svm.native.darwin/*",
                            "dependency:com.oracle.svm.native.jvm.windows/*",
                        ],
                    },
                },
            },
            "description" : "SubstrateVM image builder native components",
            "noMavenJavadoc": True,
            "maven": False,
        },

        #
        # Internal Distributions
        #
        "SVM_DRIVER": {
            "subDir": "src",
            "description" : "SubstrateVM native-image building tool",
            "mainClass": "com.oracle.svm.driver.NativeImage",
            "dependencies": [
                "com.oracle.svm.driver",
                "com.oracle.svm.driver.launcher",
                "svm-compiler-flags-builder",
            ],
            "distDependencies": [
                "SVM",
            ],
            "moduleInfo" : {
              "name" : "org.graalvm.nativeimage.driver",
              "exports" : [
                "com.oracle.svm.driver",
                "com.oracle.svm.driver.metainf",
              ],
              "uses" : [
                "jdk.graal.compiler.options.OptionDescriptors",
              ],
              "requires" : [
                "org.graalvm.nativeimage.configure",
                "org.graalvm.nativeimage.builder",
                "java.management",
                "jdk.management",
                "jdk.graal.compiler",
                "org.graalvm.collections",
              ],
            },
            "maven": False,
        },

        "SVM_AGENT": {
            "subDir": "src",
            "description" : "SubstrateVM native-image-agent library",
            "dependencies": [
                "com.oracle.svm.agent",
            ],
            "distDependencies": [
                "JVMTI_AGENT_BASE",
                "SVM",
                "SVM_DRIVER",
                "SVM_CONFIGURE",
                "NATIVE_IMAGE_BASE",
                "compiler:GRAAL",
                "sdk:NATIVEIMAGE",
                "sdk:COLLECTIONS",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.agent.tracing",
                "exports" : [
                    "com.oracle.svm.agent",
                ],
                "requiresConcealed" : {
                    "jdk.internal.vm.ci" : [
                        "jdk.vm.ci.meta",
                        "jdk.vm.ci.meta.annotation",
                    ],
                },
                "requires": [
                  "jdk.graal.compiler",
                  "org.graalvm.collections",
                  "org.graalvm.nativeimage.builder",
                  "org.graalvm.nativeimage.configure",
                ],
            },
            # vm: included as binary, tool descriptor intentionally not copied
            "maven": False,
        },

        "SVM_DIAGNOSTICS_AGENT": {
            "subDir": "src",
            "description" : "Native-image diagnostics agent",
            "dependencies": [
                "com.oracle.svm.diagnosticsagent",
            ],
            "distDependencies": [
                "JVMTI_AGENT_BASE",
                "SVM",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.agent.diagnostics",
                "exports" : [
                    "com.oracle.svm.diagnosticsagent",
                ],
                "requires": [
                  "org.graalvm.collections",
                  "org.graalvm.nativeimage.builder",
                ],
            },
            "maven": False,
        },

        "SVM_CONFIGURE": {
            "subDir": "src",
            "description" : "SubstrateVM native-image configuration tool",
            "mainClass": "com.oracle.svm.configure.ConfigurationTool",
            "dependencies": [
                "com.oracle.svm.configure",
            ],
            "distDependencies": [
                "NATIVE_IMAGE_BASE",
                "SVM_SHARED",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.configure",
                "exports" : [
                    "* to org.graalvm.nativeimage.agent.tracing",
                    "com.oracle.svm.configure",
                    "com.oracle.svm.configure.config",
                    "com.oracle.svm.configure.config.conditional",
                    "com.oracle.svm.configure.command",
                ],
                "requires": [
                  "jdk.graal.compiler",
                  "org.graalvm.collections",
                ],
            },
            "maven": False,
        },

        "SVM_LIBJVM" : {
            "subDir": "src",
            "description" : "SubstrateVM based libjvm",
            "dependencies": [
                "com.oracle.svm.libjvm",
            ],
            "distDependencies": [
                "SVM",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.libjvm",
                "exports" : [
                    "com.oracle.svm.libjvm.buildtime",
                ],
                "requires" : [
                    "org.graalvm.nativeimage.builder",
                ],
            },
            "maven": False,
        },

        "NATIVE_IMAGE_BASE": {
            "subDir": "src",
            "description" : "Native Image base that can be shared by native image building and pointsto.",
            "dependencies": [
                "com.oracle.svm.common",
                "com.oracle.svm.util",
                "com.oracle.svm.sdk",
            ],
            "distDependencies": [
                "compiler:GRAAL",
                "compiler:VMACCESS",
                "compiler:HOSTVMACCESS",
                "sdk:NATIVEIMAGE",
                "sdk:NATIVEIMAGE_LIBGRAAL",
                "SVM_SHARED",
            ],
            "exclude": [
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.base",
                "requires" : [
                    # workaround for GR-47773 on the module-path which requires java.sql (like truffle) or java.xml.
                    # They are only needed if something else needs them: a small JDK without them must be able to
                    # run the image builder (see `mx smalljdktest`).
                    "static java.sql",
                    "static java.xml",
                    "org.graalvm.collections",
                ],
                "exports" : [
                    """com.oracle.svm.util* to org.graalvm.nativeimage.pointsto,
                           org.graalvm.nativeimage.builder,
                           org.graalvm.nativeimage.configure,
                           org.graalvm.nativeimage.librarysupport,
                           org.graalvm.nativeimage.driver,
                           org.graalvm.nativeimage.libjvm,
                           org.graalvm.nativeimage.llvm,
                           org.graalvm.nativeimage.agent.jvmtibase,
                           org.graalvm.nativeimage.agent.tracing,
                           org.graalvm.nativeimage.agent.diagnostics,
                           org.graalvm.nativeimage.junitsupport,
                           com.oracle.svm.svm_enterprise,
                           com.oracle.svm_enterprise.ml_dataset,
                           org.graalvm.extraimage.builder,
                           com.oracle.svm.extraimage_enterprise,
                           org.graalvm.extraimage.librarysupport,
                           org.graalvm.nativeimage.foreign,
                           org.graalvm.truffle.runtime.svm,
                           com.oracle.truffle.enterprise.svm,
                           org.graalvm.nativeimage.enterprise.testrunner""",
                    """com.oracle.svm.common.meta to org.graalvm.nativeimage.pointsto,
                           org.graalvm.nativeimage.builder,
                           org.graalvm.nativeimage.llvm,
                           org.graalvm.extraimage.builder,
                           org.graalvm.nativeimage.foreign,
                           org.graalvm.truffle.runtime.svm,
                           com.oracle.truffle.enterprise.svm""",
                    """com.oracle.svm.sdk.staging.hosted.layeredimage to org.graalvm.nativeimage.pointsto,
                           org.graalvm.nativeimage.builder""",
                    """com.oracle.svm.sdk.staging.layeredimage to org.graalvm.nativeimage.pointsto,
                           org.graalvm.nativeimage.builder""",
                ],
                "uses" : [
                    "jdk.graal.compiler.vmaccess.VMAccess.Builder"
                ]
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "POINTSTO": {
            "subDir": "src",
            "description" : "SubstrateVM static analysis to find reachable code for ahead-of-time compilation",
            "dependencies": [
                "com.oracle.svm.util",
                "com.oracle.graal.pointsto",
            ],
            "distDependencies": [
                "compiler:GRAAL",
                "NATIVE_IMAGE_BASE",
                "SVM_SHARED",
            ],
            "exclude": [
            ],
            "moduleInfo" : {
              "name" : "org.graalvm.nativeimage.pointsto",
              "exports" : [
                "com.oracle.graal.pointsto",
                "com.oracle.graal.pointsto.api",
                "com.oracle.graal.pointsto.heap",
                "com.oracle.graal.pointsto.heap.value",
                "com.oracle.graal.pointsto.reports",
                "com.oracle.graal.pointsto.constraints",
                "com.oracle.graal.pointsto.util",
                "com.oracle.graal.pointsto.meta",
                "com.oracle.graal.pointsto.flow",
                "com.oracle.graal.pointsto.flow.builder",
                "com.oracle.graal.pointsto.nodes",
                "com.oracle.graal.pointsto.phases",
                "com.oracle.graal.pointsto.results",
                "com.oracle.graal.pointsto.typestate",
                "com.oracle.graal.pointsto.infrastructure",
                "com.oracle.graal.pointsto.flow.context.object",
                "com.oracle.graal.pointsto.flow.context.bytecode",
              ],
              "requires": [
                "java.management",
                "jdk.management",
                "org.graalvm.collections",
                "org.graalvm.nativeimage",
                "jdk.graal.compiler.vmaccess",
              ],
              "requiresConcealed" : {
                "java.management": [
                  "sun.management",
                ],
                "jdk.internal.vm.ci" : [
                  "jdk.vm.ci.meta",
                  "jdk.vm.ci.meta.annotation",
                  "jdk.vm.ci.common",
                  "jdk.vm.ci.code",
                  "jdk.vm.ci.runtime",
                ],
              }
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "STANDALONE_POINTSTO": {
            "subDir": "src",
            "description" : "A standalone version of SubstrateVM static analysis to use for general pointsto analysis",
            "dependencies": [
                "com.oracle.graal.pointsto.standalone",
            ],
            "distDependencies": [
                "compiler:GRAAL",
                "NATIVE_IMAGE_BASE",
                "SVM_SHARED",
                "POINTSTO",
                "compiler:HOSTVMACCESS"
            ],
            "exclude": [
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.pointsto.standalone",
                "exports" : [
                    "com.oracle.graal.pointsto.standalone",
                    "com.oracle.graal.pointsto.standalone.plugins",
                ],
                "requires": [
                    "java.management",
                    "jdk.management",
                    "org.graalvm.collections",
                    "jdk.graal.compiler.vmaccess",
                    "org.graalvm.nativeimage",
                ],
                "requiresConcealed" : {
                    "java.management": [
                        "sun.management",
                    ],
                    "jdk.internal.vm.ci" : [
                        "jdk.vm.ci.meta",
                        "jdk.vm.ci.meta.annotation",
                        "jdk.vm.ci.common",
                        "jdk.vm.ci.code",
                        "jdk.vm.ci.runtime",
                    ]
                }
            },
            "noMavenJavadoc": True,
            "maven": False,
        },

        "STANDALONE_POINTSTO_TESTS" : {
            "subDir": "src",
            "relpath" : True,
            "dependencies" : [
                "com.oracle.graal.pointsto.standalone.test",
            ],
            "unittestConfig" : "standalone-pointsto-unittest",
            "distDependencies": [
                "mx:JUNIT_TOOL",
                "sdk:NATIVEIMAGE",
                "STANDALONE_POINTSTO",
                "SVM_GUEST_STAGING",
            ],
            "testDistribution" : True,
        },

        "SVM_HOSTED_TESTS" : {
          "subDir": "src",
          "relpath" : True,
          "dependencies" : [
            "com.oracle.svm.test.junit.hosted",
            "com.oracle.svm.configure.test",
          ],
          "unittestConfig" : "svm-hosted-tests",
          "distDependencies": [
            "mx:JUNIT_TOOL",
            "SVM",
            "SVM_DRIVER",
            "SVM_CONFIGURE",
            "SVM_FOREIGN",
            "SVM_TEST_API",
            "compiler:GRAAL_TEST",
          ],
          "testDistribution" : True,
        },

        "SVM_TEST_API": {
            "subDir": "src",
            "description": "Shared declarations for Native Image tests",
            "dependencies": [
                "com.oracle.svm.test.api",
            ],
            "moduleInfo": {
                "name": "org.graalvm.nativeimage.test.api",
                "exports": [
                    "com.oracle.svm.test.api",
                ],
            },
            "maven": False,
            "testDistribution": True,
        },

        "SVM_NATIVE_UNITTESTS" : {
          "subDir": "src",
          "relpath" : True,
          "dependencies" : [
            "com.oracle.svm.test.junit.desktop",
            "com.oracle.svm.test.junit.nativeimage",
            "com.oracle.svm.test.junit.shared",
            "SVM_TEST_RESOURCE_WITH_SPACE",
          ],
          "distDependencies": [
            "mx:JUNIT_TOOL",
            "sdk:NATIVEIMAGE",
            "SVM",
            "SVM_CONFIGURE",
            "SVM_TEST_API",
          ],
          "testDistribution" : True,
        },

        # Special test distribution used for testing inclusion of resources from jar files with a space in their name.
        # The space in the distribution name is intentional.
        "SVM_TESTS WITH SPACE" : {
            "subDir": "src",
            "relpath" : True,
            "dependencies" : [
                "com.oracle.svm.with.space.test",
            ],
            "distDependencies": [
                "sdk:NATIVEIMAGE",
                "mx:JUNIT_TOOL",
            ],
            "testDistribution" : True,
        },

        "SVM_GRAALVM_SUPPORT" : {
            "native" : True,
            "platformDependent" : True,
            "description" : "SubstrateVM support distribution for the GraalVM",
            "layout" : {
                "debug/": ["file:debug/gdbpy/gdb-debughelpers.py"],
                "clibraries/" : ["extracted-dependency:substratevm:SVM_HOSTED_NATIVE"],
                "builder/clibraries/" : ["extracted-dependency:substratevm:SVM_HOSTED_NATIVE"],
                "builder/lib/" : ["dependency:com.oracle.svm.native.reporterchelper"],
                "schemas/reachability-metadata-schema.json" : ["file:schemas/reachability-metadata-schema-v1.2.0.json"],
                "skills/" : ["file:skills/*"],
                # Note: `ld64.lld` is a symlink to `lld`, but it is dereferenced here.
                "bin/" : ["extracted-dependency:LLVM_LLD_STANDALONE/bin/ld64.lld"],
            },
        },

        "SVM_NFI_NONE_JAR" : {
            "description" : "Almost empty jar for the none NFI backend",
            "subDir": "src",
            "dependencies": [
                "com.oracle.svm.truffle.nfi.none", # to avoid `MX_BUILD_EXPLODED=true mx build` failing
            ],
            "maven": False
        },

        "SVM_NFI_GRAALVM_SUPPORT" : {
            "native" : True,
            "platformDependent" : True,
            "description" : "Native libraries and headers for SubstrateVM NFI support",
            "layout" : {
                "native-image.properties": "file:mx.substratevm/language-nfi.properties",
                "builder/clibraries-libffi/" : [
                    "extracted-dependency:truffle:LIBFFI_DIST"
                ],
                "builder/clibraries-libffi/include/" : [
                    "file:src/com.oracle.svm.libffi/include/svm_libffi.h",
                    "extracted-dependency:truffle:TRUFFLE_NFI_GRAALVM_SUPPORT/include/trufflenfi.h",
                ],
                # The following files are intentionally left empty. The "none" backend is actually nothing, but we still
                # need some files so native-image doesn't complain about missing files on the classpath.
                "truffle-nfi-none.jar" : "dependency:SVM_NFI_NONE_JAR",
                "builder/svm-none.jar" : "dependency:SVM_NFI_NONE_JAR",
                "builder/clibraries-none/.empty.h" : "file:src/com.oracle.svm.libffi/include/empty.h",
            },
        },

        "SVM_TRUFFLE_RUNTIME_GRAALVM_SUPPORT" : {
            "native" : True,
            "platformDependent" : True,
            "description" : "Native libraries and headers for SubstrateVM NFI support",
            "layout" : {
                "builder/include/" : [
                    "file:src/com.oracle.svm.libffi/include/svm_libffi.h",
                    "extracted-dependency:truffle:TRUFFLE_NFI_GRAALVM_SUPPORT/include/trufflenfi.h",
                ],
                "builder/" : [
                    "extracted-dependency:truffle:LIBFFI_DIST"
                ],
            },
        },

        "NATIVE_IMAGE_LICENSE_GRAALVM_SUPPORT" : {
            "native" : True,
            "platformDependent" : False,
            "description" : "Native Image support distribution for the GraalVM",
            "layout" : {
                "LICENSE_NATIVEIMAGE.txt" : "file:LICENSE",
            },
        },

        "NATIVE_IMAGE_JUNIT_SUPPORT" : {
            "native" : True,
            "description" : "Native-image based junit testing support",
            "layout" : {
                "native-image.properties" : "file:mx.substratevm/macro-junit.properties",
                "svm-junit.packages" : "file:mx.substratevm/svm-junit.packages",
            },
        },

        "SVM_FOREIGN": {
            "subDir": "src",
            "description" : "SubstrateVM support for the Foreign API",
            "dependencies": [
                "com.oracle.svm.hosted.foreign",
            ],
            "distDependencies": [
                "compiler:GRAAL",
                "SVM"
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.foreign",
                "opens" : [
                    "com.oracle.svm.core.foreign                  to org.graalvm.nativeimage.builder"
                ],
                "requires" : [
                    "org.graalvm.nativeimage.builder",
                    "org.graalvm.nativeimage.configure",
                    "org.graalvm.collections",
                ],
                "exports" : [
                    "* to org.graalvm.nativeimage.builder",
                    "com.oracle.svm.hosted.foreign to jdk.graal.compiler"
                ],
                "requiresConcealed": {
                    "jdk.internal.vm.ci" : [
                        "jdk.vm.ci.meta",
                        "jdk.vm.ci.meta.annotation",
                        "jdk.vm.ci.code",
                        "jdk.vm.ci.amd64",
                        "jdk.vm.ci.aarch64",
                    ],
                    "java.base": [
                        "jdk.internal.misc",
                        "jdk.internal.util",
                        "jdk.internal.foreign",
                        "jdk.internal.foreign.abi",
                        "jdk.internal.foreign.abi.x64",
                        "jdk.internal.foreign.abi.x64.sysv",
                        "jdk.internal.foreign.abi.x64.windows",
                        "jdk.internal.foreign.abi.aarch64",
                        "jdk.internal.foreign.abi.aarch64.macos",
                        "jdk.internal.foreign.abi.aarch64.linux",
                    ],
                },
            },
            "maven" : False,
        },

        "SVM_LLVM" : {
            "subDir" : "src",
            "description" : "LLVM backend for Native Image",
            "dependencies" : ["com.oracle.svm.core.graal.llvm"],
            "distDependencies" : [
                "SVM",
                "sdk:LLVM_TOOLCHAIN"
            ],
            "javaProperties": {
                "llvm.bin.dir": "<path:LLVM_TOOLCHAIN>/bin/",
            },
            "exclude": [
                "LLVM_WRAPPER_SHADOWED",
                "LLVM_PLATFORM_SPECIFIC_SHADOWED",
                "JAVACPP_PLATFORM_SPECIFIC_SHADOWED",
            ],
            "moduleInfo" : {
                "name" : "org.graalvm.nativeimage.llvm",
                "exports" : [
                    "* to org.graalvm.nativeimage.builder,org.graalvm.nativeimage.base",
                ],
                "requires" : [
                    "transitive org.graalvm.nativeimage.builder",
                    "transitive jdk.graal.compiler",
                    "transitive org.graalvm.collections",
                ],
            },
            "maven" : False,
        },

        "SVM_LLVM_GRAALVM_SUPPORT": {
            "native": True,
            "description": "LLVM backend support distribution for SVM",
            "layout": {
                "native-image.properties": "file:mx.substratevm/tool-llvm.properties",
            },
            "maven": False,
        },

        "SVM_TRUFFLE_TCK" : {
            "subDir" : "src",
            "description" : "Truffle TCK",
            "dependencies" : ["com.oracle.svm.truffle.tck"],
            "distDependencies" : [
                "SVM",
                "sdk:NATIVEBRIDGE",
                "truffle:TRUFFLE_RUNTIME"
            ],
            "noMavenJavadoc": True,
            "maven": False,
        },

        "SVM_JDWP_SERVER": {
            "subDir": "src",
            "dependencies": [
                "com.oracle.svm.jdwp.server",
            ],
            "distDependencies": [
                "sdk:COLLECTIONS",
                "substratevm:SVM",
            ],
            "moduleInfo" : {
                "name" : "com.oracle.svm.jdwp.server",
            },
            "maven" : False,
        },

        "TRUFFLE_LANGUAGE_LIBRARY_COMMUNITY_GRAALVM_SUPPORT" : {
            "native" : True,
            "description" : "Community Truffle language library support distribution for the GraalVM",
            "layout" : {
                "native-image.properties" : "file:mx.substratevm/macro-truffle-language-library.properties",
            },
            "maven" : False,
        },

    },
}
