{
  local c = (import '../../../ci/ci_common/common.jsonnet'),
  local utils = (import '../../../ci/ci_common/common-utils.libsonnet'),
  local bc = (import '../../../ci/ci_common/bench-common.libsonnet'),
  local config = (import '../../../ci/repo-configuration.libsonnet'),
  local cc = (import 'compiler-common.libsonnet'),

  local _suite_key(a) = a['suite'],
  local unique_suites(arr) = std.set(arr, keyF=_suite_key),

  // convenient sets of benchmark suites for easy reuse
  groups:: {
    open_suites:: unique_suites([$.awfy, $.dacapo, $.scala_dacapo, $.renaissance, $.barista]),
    spec_suites:: unique_suites([$.specjvm2008, $.specjbb2015]),
    jmh_micros_suites:: unique_suites([$.micros_graal_dist]),
    graal_internals_suites:: unique_suites([$.micros_graal_whitebox]),

    main_suites:: unique_suites([$.specjvm2008] + self.open_suites),
    all_suites:: unique_suites(self.main_suites + self.spec_suites + self.jmh_micros_suites),

    weekly_forks_suites:: self.main_suites,
    all_but_main_suites:: std.setDiff(self.all_suites, self.main_suites, keyF=_suite_key),
  },

  // The adapter selects iteration counts and scoring windows per benchmark.
  interpreter_workload:: {
    suite_run_args:: ["--iteration-policy=interpreter"],
    suite:: super.suite + "-small",
  },

  // suite definitions
  // *****************
  awfy_template(capture_crema_libjvm_size=false, iterations=null):: cc.compiler_benchmark + c.heap.small + bc.bench_max_threads + {
    local is_interpreter_only = std.objectHasAll(self.environment, "JVM_CONFIG") &&
                    (utils.contains(self.environment["JVM_CONFIG"], "xint") || utils.contains(self.environment["JVM_CONFIG"], "no-profiling")),
    // Required for Havlak in interpreter mode to avoid a stack overflow.
    local awfy_vm_args = self.extra_vm_args + (if is_interpreter_only then ["-Xss16m"] else []),
    local awfy_run_args = if is_interpreter_only then ["--", "-i", "5"]
                         else if iterations != null then ["--", "--iterations", std.toString(iterations)]
                         else [],
    local crema_libjvm_file_size_run = if capture_crema_libjvm_size then [self.crema_libjvm_file_size_cmd] else [],
    suite:: "awfy",
    run+: [
      self.benchmark_cmd + [self.suite + ":*", "--"] + awfy_vm_args + awfy_run_args
    ] + crema_libjvm_file_size_run,
    timelimit: "1:00:00",
    forks_batches:: null,
    forks_timelimit:: null,
    min_jdk_version:: 8,
    max_jdk_version:: null
  },

  awfy: self.awfy_template(),

  dacapo: cc.compiler_benchmark + c.heap.default + bc.bench_max_threads + {
    suite:: "dacapo",
    suite_benchmarks:: "*",
    suite_run_args:: [],
    run+: [
      self.benchmark_cmd + [self.suite + ":" + self.suite_benchmarks, "--"] + self.extra_vm_args +
      (if self.suite_run_args == [] then [] else ["--"] + self.suite_run_args)
    ],
    logs+: [
        "%s/*/scratch/%s" % [config.compiler.compiler_suite, file]
        for file in [
            "biojava.out",
            "pmd-report.txt",
        ] + [
            "lusearch.out%d" % n
            # only capture the files used for output validation; defined in lusearch.cnf
            for n in [0, 1, 2, 3, 4, 5, 6, 7, 265, 511, 767, 1023, 1279, 1535, 1791, 2047]
        ]
    ],
    timelimit: "1:30:00",
    forks_batches:: 2,
    bench_forks_per_batch:: 3,
    forks_timelimit:: "3:00:00",
    min_jdk_version:: 8,
    max_jdk_version:: null
  },

  scala_dacapo: cc.compiler_benchmark + c.heap.default + bc.bench_max_threads + {
    suite:: "scala-dacapo",
    suite_benchmarks:: "*",
    suite_run_args:: [],
    run+: [
      self.benchmark_cmd + [self.suite + ":" + self.suite_benchmarks, "--"] + self.extra_vm_args +
      (if self.suite_run_args == [] then [] else ["--"] + self.suite_run_args)
    ],
    timelimit: "01:30:00",
    forks_batches:: 2,
    bench_forks_per_batch:: 3,
    forks_timelimit:: "02:30:00",
    min_jdk_version:: 8,
    max_jdk_version:: null
  },

  renaissance_template(suite_version=null, suite_name="renaissance", max_jdk_version=null):: cc.compiler_benchmark + c.heap.default + bc.bench_max_threads + {
    suite:: suite_name,
    local suite_version_args = if suite_version != null then ["--bench-suite-version=" + suite_version] else [],
    run+: [
      self.benchmark_cmd + [self.suite + ":*"] + suite_version_args + ["--"] + self.extra_vm_args
    ],
    timelimit: "2:30:00",
    forks_batches:: 4,
    bench_forks_per_batch:: 2,
    forks_timelimit:: "4:00:00",
    min_jdk_version:: 8,
    max_jdk_version:: max_jdk_version
  },

  renaissance: self.renaissance_template(),

  barista_template(suite_version=null, suite_name="barista", max_jdk_version=null, cmd_app_prefix=["hwloc-bind --cpubind node:0.core:0-3.pu:0 --membind node:0"], non_prefix_barista_args=[]):: cc.compiler_benchmark + {
    suite:: suite_name,
    local barista_version = "0.8.3",
    local barista_archive_version = "0.8.3",
    local suite_version_args = if suite_version != null then ["--bench-suite-version=" + suite_version] else [],
    barista_app_prefix_args:: if std.length(cmd_app_prefix) > 0 then [std.format("--cmd-app-prefix=%s", std.join(" ", cmd_app_prefix))] else [],
    suite_benchmarks:: "*",
    barista_grouped_benchmarks:: self.suite_benchmarks,
    suite_run_args:: non_prefix_barista_args,
    // Run each interpreter workload at its configured request rate.
    local benchmarks = if std.objectHasAll(self, "barista_latency_rates") then std.objectFields(self.barista_latency_rates) else [self.barista_grouped_benchmarks],
    local all_barista_args = self.barista_app_prefix_args + self.suite_run_args,
    local barista_args_with_separator = if std.length(all_barista_args) > 0 then ["--"] + all_barista_args else [],
    downloads+: {
      "WRK": { "name": "wrk", "version": "a211dd5", platformspecific: true},
      "WRK2": { "name": "wrk2", "version": "2.2", platformspecific: true},
      "BARISTA_BENCHMARKS": { "name": "barista", "version": barista_archive_version}
    },
    packages+: {
      maven: "==3.8.6",
      "pip:toml": "==0.10.2"
    },
    setup: [
      ["set-export", "PATH", "$WRK:$PATH"],
      ["set-export", "PATH", "$WRK2:$PATH"],
      ["git", "clone", "--depth", "1", "--branch", barista_version, ["mx", "urlrewrite", "https://github.com/graalvm/barista-suite.git"], "$BARISTA_HOME"],
      ["cp", "-r", "$BARISTA_BENCHMARKS/*", "$BARISTA_HOME"] // copy the prebuilt jar/nib files
    ] + super.setup,
    run+: [
      self.benchmark_cmd + (if i == 0 then [] else ["--append-results"]) +
      [self.suite + ":" + benchmarks[i]] + suite_version_args + ["--"] + self.extra_vm_args + barista_args_with_separator +
      (if std.objectHasAll(self, "barista_latency_rates") then ["--latency-rate=" + self.barista_latency_rates[benchmarks[i]]] else [])
      for i in std.range(0, std.length(benchmarks) - 1)
    ],
    notify_emails+: ["andrija.kolic@oracle.com"],
    timelimit: "2:00:00",
    should_use_hwloc: false, // hwloc-bind is passed to barista with '--cmd-app-prefix'
    environment+: self.ci_resources.repository_environment.maven_wrapper
                + self.ci_resources.repository_environment.gradle + {
      BARISTA_HOME: "$BUILD_DIR/barista",
      XMX: "500m"
    },
    min_jdk_version:: 8,
    max_jdk_version:: max_jdk_version,
    forks_batches:: 3,
    bench_forks_per_batch:: 4,
    forks_timelimit:: "5:30:00"
  },

  barista: self.barista_template(),

  barista_interpreter_workload(extra_exclusions=[]):: {
    // GR-82893: Interpreted similarity requests exceed the load-generator timeout,
    // and Barista clamps throughput below 1 op/s to 1.
    local excluded = ["micronaut-similarity"] + extra_exclusions,
    suite_benchmarks:: "~[" + std.join(",", excluded) + "]",
    // Use the same offered load on HotSpot and Crema interpreters.
    local rates = {
      "dropwizard-hello-world": "150",
      "helidon-hello-world": "1000",
      "ktor-hello-world": "150",
      "micronaut-hello-world": "250",
      "micronaut-shopcart": "450",
      "play-scala-hello-world": "90",
      "quarkus-hello-world": "300",
      "quarkus-tika": "50",
      "spring-hello-world": "225",
      "spring-petclinic": "45",
      "vanilla-hello-world": "900",
      "vertx-hello-world": "400",
    },
    barista_latency_rates:: {
      [b]: rates[b]
      for b in std.objectFields(rates)
      if !std.member(excluded, b)
    },
    suite_run_args+: ["--latency-iteration-count=3", "--latency-duration=60"],
  },

  specjbb2015: cc.compiler_benchmark + c.heap.large_with_large_young_gen + bc.bench_no_thread_cap + {
    suite:: "specjbb2015",
    downloads+: {
      "SPECJBB2015": { name: "specjbb2015", version: "1.04" }
    },
    run+: [
      self.benchmark_cmd + ["specjbb2015", "--"] + self.extra_vm_args
    ],
    timelimit: "5:00:00",
    forks_batches:: null,
    forks_timelimit:: null,
    min_jdk_version:: 8,
    max_jdk_version:: null
  },

  specjvm2008: cc.compiler_benchmark + c.heap.default + bc.bench_max_threads + {
    suite:: "specjvm2008",
    downloads+: {
      "SPECJVM2008": { name: "specjvm2008", version: "1.01" }
    },
    run+: [
      self.benchmark_cmd + [self.suite + ":*", "--"] + self.extra_vm_args + ["--", "-ikv", "-it", "30s", "-wt", "30s"]
    ],
    timelimit: "1:15:00",
    forks_batches:: 3,
    bench_forks_per_batch:: 1,
    forks_timelimit:: "1:15:00",
    min_jdk_version:: 8,
    max_jdk_version:: null
  },

  // JMH microbenchmarks
  micros_graal_whitebox: cc.compiler_benchmark + c.heap.default + bc.bench_max_threads + {
    suite:: "micros-graal-whitebox",
    run+: [
      self.benchmark_cmd + ["jmh-whitebox:*", "--"] + self.extra_vm_args + ["--", "jdk.graal.compiler"]
    ],
    timelimit: "6:00:00",
    min_jdk_version:: 8,
    max_jdk_version:: null
  },

  micros_graal_dist: cc.compiler_benchmark + c.heap.default + bc.bench_max_threads + {
    suite:: "micros-graal-dist",
    run+: [
      self.benchmark_cmd + ["jmh-dist:GRAAL_COMPILER_MICRO_BENCHMARKS", "--"] + self.extra_vm_args
    ],
    timelimit: "5:00:00",
    min_jdk_version:: 8,
    max_jdk_version:: null
  },

  // Benchmark mixins that run metric-collecting variants of the benchmark suite they're applied to.
  // For example, dacapo-timing is a variant of the dacapo benchmark which collects phase times and other compiler timers in its results.

  timing: {
    suite+: "-timing",
    forks_batches:: null,
    forks_timelimit:: null,
  },

  mem_use: {
    suite+: "-mem-use",
    forks_batches:: null,
    forks_timelimit:: null,
  }
}
