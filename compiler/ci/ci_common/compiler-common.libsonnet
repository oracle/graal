{
  local common = import "../../../ci/ci_common/common.jsonnet",
  local bench_common = import "../../../ci/ci_common/bench-common.libsonnet",
  local config = import "../../../ci/repo-configuration.libsonnet",
  local ci_resources = import "../../../ci/ci_common/ci-resources.libsonnet",

  enable_profiling:: {
    should_upload_results:: false,
    environment+: {
      "MX_PROFILER" : "JFR,async"
    },
    logs+: [
      "*.jfr", "**/*.jfr",
      "*.svg", "**/*.svg",
    ]
  },

  footprint_tracking:: {
    should_upload_results:: false,
    python_version: 3,
    packages+: {
      "pip:psrecord": "==1.2",
      "pip:matplotlib": "==3.3.4",
      "pip:psutil": "==5.9.0"
    },
    environment+: {
      "MX_TRACKER" : "psrecord",
      "MX_PROFILER" : ""
    },
    logs+: [
      "ps_*.png", "**/ps_*.png",
      "ps_*.txt", "**/ps_*.txt",
    ]
  },

  energy_tracking:: {
    python_version: 3,
    environment+: {
      "MX_TRACKER" : "energy"
    },
    packages+: {
      "powerstat": "==0.04.03"
    },
    docker: {
      "image": "buildslave_ol8_podman",
    },
  },

  product_jdks:: [
     common["labsjdk-ee-latest"],
  ],

  compiler_benchmarks_notifications:: {
    notify_groups:: ["compiler_bench"],
  },

  compiler_benchmark:: bench_common.bench_base + self.compiler_benchmarks_notifications + {
    # The extra steps and mx arguments to be applied to build libgraal with PGO
    local is_libgraal = std.objectHasAll(self, "platform") && std.findSubstr("libgraal", self.platform) != [],
    local with_profiling = !std.objectHasAll(self, "disable_profiling") || !self.disable_profiling,
    local libgraal_only(value) = if is_libgraal then value else [],
    local libgraal_profiling_only(value) = if is_libgraal && with_profiling then value else [],
    local collect_libgraal_profile = libgraal_profiling_only(config.compiler.collect_libgraal_profile()),
    local use_libgraal_profile = libgraal_profiling_only(config.compiler.use_libgraal_profile),
    local is_crema_pgo = std.objectHasAll(self, "crema_pgo") && self.crema_pgo,
    local collect_crema_profiles = if is_crema_pgo then config.compiler.collect_crema_profiles(self.crema_pgo_variant) else [],
    local use_crema_profile = if is_crema_pgo then self.crema_pgo_profile else [],
    local measure_libgraal_size = libgraal_profiling_only([
      self.plain_benchmark_cmd + ["file-size:*", "--"] + self.extra_vm_args,
    ] + self._maybe_bench_upload()),

    crema_pgo_training_args:: [],
    job_prefix:: "bench-compiler",
    tags+: {opt_post_merge+: ["bench-compiler"]},
    python_version : "3",
    packages+: common.deps.svm.packages,
    environment+: {
      BENCH_RESULTS_FILE_PATH : "bench-results.json"
    },
    default_fork_count::1,
    plain_benchmark_cmd::
      ["mx",
      "--kill-with-sigquit",
      "benchmark",
      "--default-fork-count=" + self.default_fork_count,
      "--fork-count-file=${FORK_COUNT_FILE}",
      "--results-file",
      "${BENCH_RESULTS_FILE_PATH}",
      "--machine-name=${MACHINE_NAME}"] +
      (if std.objectHasAll(self.environment, 'MX_TRACKER') then ["--tracker=" + self.environment['MX_TRACKER']] else []),
    crema_libjvm_file_size_cmd::
      ["mx",
      "--kill-with-sigquit",
      "benchmark",
      "--results-file",
      "${BENCH_RESULTS_FILE_PATH}",
      "--append-results",
      "--machine-name=${MACHINE_NAME}",
      "--tracker=none",
      "file-size:lib:jvm",
      "--",
      "--jvm=${JVM}",
      "--jvm-config=${JVM_CONFIG}"],
    restrict_threads:: null,  # can be overridden to restrict the benchmark to the given number of threads. If null, will use one full NUMA node
    benchmark_cmd:: if self.should_use_hwloc then bench_common.hwloc_cmd(self.plain_benchmark_cmd, self.restrict_threads, self.default_numa_node, self.hyperthreading, self.threads_per_node) else self.plain_benchmark_cmd,
    min_heap_size:: if std.objectHasAll(self.environment, 'XMS') then ["-Xms${XMS}"] else [],
    max_heap_size:: if std.objectHasAll(self.environment, 'XMX') then ["-Xmx${XMX}"] else [],
    diagnostic_vm_args:: if std.objectHasAll(self.environment, "JVM") && self.environment["JVM"] == "crema" then [
      "-Djdk.graal.CompilationFailureAction=Diagnose",
      // TODO GR-75784: These diagnostic options are not supported by Crema yet.
      // "-XX:+PrintConcurrentLocks",
      // "-XX:+CITime",
    ] else [
      "-XX:+PrintConcurrentLocks",
      "-Djdk.graal.CompilationFailureAction=Diagnose",
      "-XX:+CITime",
    ],
    extra_vm_args::
      ["--profiler=${MX_PROFILER}",
      "--jvm=${JVM}",
      "--jvm-config=${JVM_CONFIG}"] +
      self.diagnostic_vm_args +
      self.min_heap_size +
      self.max_heap_size,
    should_mx_build:: true,
    setup+: [
      ["cd", "./" + config.compiler.compiler_suite],
    ]
    + if self.should_mx_build then collect_libgraal_profile + [cmd + self.crema_pgo_training_args for cmd in collect_crema_profiles] + [
      ["mx", "hsdis", "||", "true"],
      ["mx"] + use_libgraal_profile + use_crema_profile + ["build"],
    ] + measure_libgraal_size else [],
    should_upload_results:: true,
    _bench_upload(filename="${BENCH_RESULTS_FILE_PATH}"):: ["bench-uploader.py", filename],
    _maybe_bench_upload(filename="${BENCH_RESULTS_FILE_PATH}"):: if self.should_upload_results then [
      self._bench_upload(filename)
    ] else [],
    teardown+: self._maybe_bench_upload()
  },

  // JVM configurations
  // ******************
  c1:: {
    platform:: "c1",
    environment+: {
      "JVM": "client",
      "JVM_CONFIG": "default"
    }
  },

  c2:: {
    platform:: "c2",
    environment+: {
      "JVM": "server",
      "JVM_CONFIG": "default"
    }
  },

  hotspot_interpreter:: {
    platform:: "xint",
    environment+: {
      "JVM": "server",
      "JVM_CONFIG": "xint"
    }
  },

  jargraal:: {
    platform:: "jargraal",
    environment+: {
      "JVM": "server",
      "JVM_CONFIG": config.compiler.default_jvm_config
    }
  },

  libgraal:: {
    platform:: "libgraal",
    environment+: {
      "JVM": "server",
      "JVM_CONFIG": config.compiler.libgraal_jvm_config(true),
      "MX_PRIMARY_SUITE_PATH": "../" + config.compiler.vm_suite,
      "MX_ENV_PATH": config.compiler.libgraal_env_file
    }
  },

  crema:: {
    notify_groups+:: ["crema"],
    local edition = config.graalvm_edition,
    local mx_env_path = if edition == "ce" then "ce-next" else "crema-" + edition,
    platform:: "crema-" + edition,
    tags+: {opt_post_merge: ["bench-crema"]},
    environment+: {
      "JVM": "crema",
      "JVM_CONFIG": "default-" + edition,
      "MX_PRIMARY_SUITE_PATH": "../" + config.compiler.vm_suite,
      "MX_ENV_PATH": mx_env_path
    }
  },

  crema_xint:: self.crema + {
    local edition = config.graalvm_edition,
    platform:: "crema-xint-" + edition,
    environment+: {
      "JVM_CONFIG": "xint-" + edition
    }
  },

  crema_xint_with_profiles:: self.crema + {
    local edition = config.graalvm_edition,
    platform:: "crema-xint-with-profiles-" + edition,
    environment+: {
      "JVM_CONFIG": "xint-with-profiles-" + edition
    }
  },

  crema_pgo:: self.crema + {
    local edition = config.graalvm_edition,
    local mx_env_path = "crema-" + edition + "-pgo",
    crema_pgo:: true,
    crema_pgo_variant:: "ristretto",
    crema_pgo_profile:: config.compiler.use_crema_profile,
    platform:: "crema-pgo-" + edition,
    timelimit: "3:00:00",
    environment+: {
      "JVM_CONFIG": "pgo-" + edition,
      "MX_ENV_PATH": mx_env_path,
    },
  },

  crema_xint_pgo:: self.crema_xint + {
    local edition = config.graalvm_edition,
    local mx_env_path = "crema-xint-pgo-" + edition,
    crema_pgo:: true,
    crema_pgo_variant:: "xint",
    crema_pgo_profile:: config.compiler.use_crema_xint_profile,
    platform:: "crema-xint-pgo-" + edition,
    timelimit: "3:00:00",
    environment+: {
      "JVM_CONFIG": "xint-pgo-" + edition,
      "MX_ENV_PATH": mx_env_path,
    },
  },

  crema_no_profiling:: self.crema + {
    local edition = config.graalvm_edition,
    local mx_env_path = "crema-no-profiling-" + edition,
    platform+:: "-no-profiling",
    diagnostic_vm_args:: [],
    environment+: {
      // Build lib:jvm with Ristretto disabled. The interpreter profiling branches are guarded by
      // SubstrateOptions.useRistretto(), so this removes profiling at image build time.
      "JVM_CONFIG": "no-profiling-" + edition,
      "MX_ENV_PATH": mx_env_path,
    },
  },

  crema_preserve_java_base:: self.crema + {
    local edition = config.graalvm_edition,
    local mx_env_path = if edition == "ce" then "ce-next-preserve-java-base" else "crema-" + edition + "-preserve-java-base",
    platform+:: "-preserve-java-base",
    environment+: {
      "JVM_CONFIG": "default-" + edition + "-preserve-java-base",
      "MX_ENV_PATH": mx_env_path,
    },
  },

  economy_mode:: {
    platform+:: "-economy",
    environment+: {
      "JVM_CONFIG"+: "-economy",
    }
  },

  no_tiered_comp:: {
    platform+:: "-no-tiered-comp",
    environment+: {
      "JVM_CONFIG"+: "-no-tiered-comp",
    }
  },

  no_profile_info:: {
    platform+:: "-no-profile-info",
    environment+: {
      "JVM_CONFIG"+: "-no-profile-info",
    }
  },

  avx2_mode:: {
    platform+:: "-avx2",
    environment+: {
      "JVM_CONFIG"+: "-avx2",
    }
  },

  avx3_mode:: {
    platform+:: "-avx3",
    environment+: {
      "JVM_CONFIG"+: "-avx3",
    }
  },

  zgc_mode:: {
    platform+:: "-zgc",
    environment+: {
      "JVM_CONFIG"+: "-zgc",
    }
  },

  shenandoah_mode:: {
    platform+:: "-shenandoah",
    environment+: {
      "JVM_CONFIG"+: "-shenandoah",
    }
  },

  serialgc_mode:: {
    platform+:: "-serialgc",
    environment+: {
      "JVM_CONFIG"+: "-serialgc",
    }
  },

  pargc_mode:: {
    platform+:: "-pargc",
    environment+: {
      "JVM_CONFIG"+: "-pargc",
    }
  }
}
