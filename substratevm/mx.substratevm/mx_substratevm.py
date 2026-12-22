#
# Copyright (c) 2018, 2026, Oracle and/or its affiliates. All rights reserved.
# DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
#
# This code is free software; you can redistribute it and/or modify it
# under the terms of the GNU General Public License version 2 only, as
# published by the Free Software Foundation.  Oracle designates this
# particular file as subject to the "Classpath" exception as provided
# by Oracle in the LICENSE file that accompanied this code.
#
# This code is distributed in the hope that it will be useful, but WITHOUT
# ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
# FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
# version 2 for more details (a copy is included in the LICENSE file that
# accompanied this code).
#
# You should have received a copy of the GNU General Public License version
# 2 along with this work; if not, write to the Free Software Foundation,
# Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
#
# Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
# or visit www.oracle.com if you need additional information or have any
# questions.
#

import filecmp
import gzip
import json
import os
import pathlib
import platform
import re
import shutil
import tempfile
import textwrap
import zlib
from glob import glob
from contextlib import contextmanager
from itertools import islice
import importlib
from os.path import join, exists, dirname
import shlex
from argparse import ArgumentParser, ArgumentTypeError, SUPPRESS
import fnmatch
import collections
from abc import ABC, abstractmethod
from io import StringIO

import mx
import mx_compiler
import mx_gate
import mx_unittest
import mx_sdk
import mx_sdk_vm
import mx_sdk_vm_impl
import mx_javamodules
import mx_subst
import mx_util
import mx_substratevm_docs
from mx import is_linux
from mx_compiler import GraalArchiveParticipant
from mx_gate import Task
from mx_sdk_vm_impl import svm_experimental_options
from mx_unittest import _run_tests, _VMLauncher

import sys

# re-export custom mx project classes, so they can be used from suite.py

importlib.import_module('mx_substratevm_benchmark')
importlib.import_module('mx_substratevm_namespace')
import mx_substratevm_graalos_support # pylint: disable=unused-import
from mx_sdk_shaded import ShadedLibraryProject # pylint: disable=unused-import
suite = mx.suite('substratevm')
svmSuites = [suite]

def get_jdk():
    return mx.get_jdk(tag='default')

def graal_compiler_flags():
    version_tag = get_jdk().javaCompliance.value
    compiler_flags = mx.dependency('substratevm:svm-compiler-flags-builder').compute_graal_compiler_flags_map()
    if str(version_tag) not in compiler_flags:
        missing_flags_message = 'Missing graal-compiler-flags for {0}.\n Did you forget to run "mx build"?'
        mx.abort(missing_flags_message.format(version_tag))
    def adjusted_exports(line):
        """
        Turns e.g.
        --add-exports=jdk.internal.vm.ci/jdk.vm.ci.code.stack=jdk.graal.compiler,org.graalvm.nativeimage.builder
        into:
        --add-exports=jdk.internal.vm.ci/jdk.vm.ci.code.stack=ALL-UNNAMED
        """
        if line.startswith('--add-exports='):
            before, sep, _ = line.rpartition('=')
            return before + sep + 'ALL-UNNAMED'
        else:
            return line

    return [adjusted_exports(line) for line in compiler_flags[str(version_tag)]]

def classpath(args, extra_excludes=None):
    if not args:
        return [] # safeguard against mx.classpath(None) behaviour

    transitive_excludes = set()
    def include_in_excludes(dep, dep_edge):
        # We need to exclude on the granularity of mx.Project entries so that classpath()
        # can also give us a builder-free classpath if args contains mx.Project entries.
        if dep.isJavaProject() or dep.isDistribution():
            transitive_excludes.add(dep)

    excludes = mx_sdk_vm_impl.NativePropertiesBuildTask.implicit_excludes
    if extra_excludes:
        excludes += extra_excludes
    implicit_excludes_deps = [mx.dependency(entry) for entry in excludes]
    mx.walk_deps(implicit_excludes_deps, visit=include_in_excludes)
    cpEntries = mx.classpath_entries(names=args, includeSelf=True, preferProjects=False, excludes=transitive_excludes)
    return mx._entries_to_classpath(cpEntries=cpEntries, resolve=True, includeBootClasspath=False, jdk=mx_compiler.jdk, unique=False, ignoreStripped=False)

def platform_name():
    return mx.get_os() + "-" + mx.get_arch()

def svm_suite():
    return svmSuites[-1]

def svmbuild_dir(suite=None):
    if not suite:
        suite = svm_suite()
    out_root = suite.get_output_root()
    return join(out_root, 'svmbuild')


def _abort_if_skills_are_not_synchronized():
    repo_root = pathlib.Path(suite.dir).parent.resolve()
    substrate_skills_dir = pathlib.Path(os.path.join(suite.dir, 'skills')).resolve()
    docs_skills_dir = pathlib.Path(os.path.join(suite.dir, '..', 'docs', 'reference-manual', 'native-image', 'assets', 'skills')).resolve()

    missing_dirs = [str(path) for path in (substrate_skills_dir, docs_skills_dir) if not path.is_dir()]
    if missing_dirs:
        mx.abort('Could not verify synchronized skills directories:\n  ' + '\n  '.join(missing_dirs))

    def _relative_files(root):
        return {path.relative_to(root).as_posix() for path in root.rglob('*') if path.is_file()}

    substrate_files = _relative_files(substrate_skills_dir)
    docs_files = _relative_files(docs_skills_dir)

    only_in_substrate = sorted(substrate_files - docs_files)
    only_in_docs = sorted(docs_files - substrate_files)
    mismatched_files = sorted(
        rel_path for rel_path in substrate_files & docs_files
        if not filecmp.cmp(substrate_skills_dir / rel_path, docs_skills_dir / rel_path, shallow=False)
    )

    if only_in_substrate or only_in_docs or mismatched_files:
        substrate_skills_rel = os.path.relpath(substrate_skills_dir, repo_root)
        docs_skills_rel = os.path.relpath(docs_skills_dir, repo_root)
        details = []
        if only_in_substrate:
            details.append(f'Only in {substrate_skills_rel}:\n  ' + '\n  '.join(only_in_substrate))
        if only_in_docs:
            details.append(f'Only in {docs_skills_rel}:\n  ' + '\n  '.join(only_in_docs))
        if mismatched_files:
            details.append('Different file contents:\n  ' + '\n  '.join(mismatched_files))
        mx.abort(
            'The skills shipped with Graal must stay synchronized with the Native Image reference manual assets.\n'
            'Sync these directories:\n'
            f'  {substrate_skills_dir}\n'
            f'  {docs_skills_dir}\n'
            + '\n'.join(details)
        )

def is_musl_supported():
    jdk = get_jdk()
    if mx.is_linux() and mx.get_arch() == "amd64" and jdk.javaCompliance == '11':
        musl_library_path = join(jdk.home, 'lib', 'static', 'linux-amd64', 'musl')
        return exists(musl_library_path)
    return False


def build_native_image_agent(native_image):
    agentfile = mx_subst.path_substitutions.substitute('<lib:native-image-agent>')
    agentname = join(svmbuild_dir(), agentfile.rsplit('.', 1)[0])  # remove platform-specific file extension
    native_image(['--macro:native-image-agent-library', '-o', agentname])
    return svmbuild_dir() + '/' + agentfile


class GraalVMConfig(collections.namedtuple('GraalVMConfig', 'primary_suite_dir, dynamicimports, exclude_components, native_images')):
    @classmethod
    def build(cls, primary_suite_dir=None, dynamicimports=None,
              exclude_components=None, native_images=None):
        dynamicimports = list(dynamicimports or [])
        for x, _ in mx.get_dynamic_imports():
            if x not in dynamicimports:
                dynamicimports.append(x)
        new_config = cls(primary_suite_dir, tuple(dynamicimports),
                         tuple(exclude_components or ()), tuple(native_images or ()))
        return new_config

    def mx_args(self):
        args = []
        if self.dynamicimports:
            args += ['--dynamicimports', ','.join(self.dynamicimports)]
        if self.exclude_components:
            args += ['--exclude-components=' + ','.join(self.exclude_components)]
        if self.native_images:
            args += ['--native-images=' + ','.join(self.native_images)]
        else:
            args += ['--native-images=false']
        return args


def _run_graalvm_cmd(cmd_args, config, nonZeroIsFatal=True, out=None, err=None, timeout=None, env=None, quiet=False):
    if config:
        config_args = config.mx_args()
        primary_suite_dir = config.primary_suite_dir
    else:
        config_args = []
        if not mx_sdk_vm_impl._jlink_libraries():
            config_args += ['--no-jlinking']
        native_images = mx_sdk_vm_impl._parse_cmd_arg('native_images')
        if native_images:
            config_args += ['--native-images=' + ','.join(native_images)]
        components = mx_sdk_vm_impl._components_include_list()
        if components:
            config_args += ['--components=' + ','.join(c.name for c in components)]
        dynamic_imports = [('/' if subdir else '') + di for di, subdir in mx.get_dynamic_imports()]
        if dynamic_imports:
            config_args += ['--dynamicimports=' + ','.join(dynamic_imports)]
        primary_suite_dir = mx.primary_suite().dir

    args = config_args + cmd_args
    suite = primary_suite_dir or svm_suite().dir
    return mx.run_mx(args, suite=suite, nonZeroIsFatal=nonZeroIsFatal, out=out, err=err, timeout=timeout, env=env, quiet=quiet)


_vm_homes = {}


def _vm_home(config):
    if config not in _vm_homes:
        if config is None:
            result = mx_sdk_vm.graalvm_home(fatalIfMissing=False)
        else:
            # get things initialized (e.g., cloning)
            _run_graalvm_cmd(['graalvm-home'], config, out=mx.OutputCapture())
            capture = mx.OutputCapture()
            _run_graalvm_cmd(['graalvm-home'], config, out=capture, quiet=True)
            result = capture.data.strip()
        _vm_homes[config] = result
    return _vm_homes[config]


def locale_US_args():
    return ['-Duser.country=US', '-Duser.language=en']


class Tags(set):
    def __getattr__(self, name):
        if name in self:
            return name
        raise AttributeError

GraalTags = Tags([
    'helloworld',
    'terminus',
    'debuginfotest',
    'standalone_pointsto_unittests',
    'hosted_unittests',
    'native_unittests',
    'generic_field_type',
    'runtime_assertions',
    'all_native_unittests',
    'java_desktop_integration',
    'build',
    'benchmarktest',
    "nativeimagehelp",
    'hellomodule',
    'condconfig',
    'truffle_unittests',
    'check_libcontainer_annotations',
    'check_libcontainer_namespace',
    'check_svm_invariants',
    'java_agent',
    'pgo',
    'pgo_unittests'
])

NATIVE_UNITTEST_CUSTOM_BATCHES = ('1/2', '2/2')

def vm_native_image_path(config=None):
    return vm_executable_path('native-image', config)


def vm_executable_path(executable, config=None):
    if mx.get_os() == 'windows':
        executable += '.cmd'  # links are `.cmd` on windows
    return join(_vm_home(config), 'bin', executable)


def _escape_for_args_file(arg):
    if not (arg.startswith('\\Q') and arg.endswith('\\E')):
        arg = arg.replace('\\', '\\\\')
        if ' ' in arg:
            arg = '\"' + arg + '\"'
    return arg


def _maybe_convert_to_args_file(args):
    total_command_line_args_length = sum(len(arg) for arg in args)
    if total_command_line_args_length < 80:
        # Do not use argument file when total command line length is reasonable,
        # so that both code paths are exercised on all platforms
        return args
    else:
        # Use argument file to avoid exceeding the command line length limit on Windows
        with tempfile.NamedTemporaryFile(delete=False, mode='w', encoding='utf-8', prefix='ni_args_', suffix='.args') as args_file:
            args_file.write('\n'.join([_escape_for_args_file(a) for a in args]))
        return ['@' + args_file.name]


@contextmanager
def native_image_context(common_args=None, hosted_assertions=True, native_image_cmd='', config=None, build_if_missing=False):
    common_args = [] if common_args is None else common_args
    base_args = [
        '-H:+ReportExceptionStackTraces',
    ] + svm_experimental_options([
        '-H:+EnforceMaxRuntimeCompileMethods',
        '-H:Path=' + svmbuild_dir(),
    ])
    if mx.get_opts().verbose:
        base_args += ['--verbose']
    if mx.get_opts().very_verbose:
        base_args += ['--verbose']
    if hosted_assertions:
        base_args += native_image_context.hosted_assertions
    if native_image_cmd:
        if not exists(native_image_cmd):
            mx.abort('Given native_image_cmd does not exist')
    else:
        native_image_cmd = vm_native_image_path(config)

    if not exists(native_image_cmd):
        mx.log('Building GraalVM for config ' + str(config) + ' ...')
        _run_graalvm_cmd(['build'], config)
        native_image_cmd = vm_native_image_path(config)
        if not exists(native_image_cmd):
            mx.abort('The built GraalVM for config ' + str(config) + ' does not contain a native-image command')

    def _native_image(args, **kwargs):
        return mx.run([native_image_cmd] + _maybe_convert_to_args_file(args), **kwargs)

    def is_launcher(launcher_path):
        with open(launcher_path, 'rb') as fp:
            first_two_bytes = fp.read(2)
            first_two_bytes_launcher = b'::' if mx.is_windows() else b'#!'
            return first_two_bytes == first_two_bytes_launcher
        return False

    if build_if_missing and is_launcher(native_image_cmd):
        mx.log('Building image from launcher ' + native_image_cmd + ' ...')
        verbose_image_build_option = ['--verbose'] if mx.get_opts().verbose else []
        _native_image(verbose_image_build_option + ['--macro:native-image-launcher'])

    def query_native_image(all_args):
        stdoutdata = []
        def stdout_collector(x):
            stdoutdata.append(x.rstrip())
        stderrdata = []
        def stderr_collector(x):
            stderrdata.append(x.rstrip())
        # mx decodes captured output as UTF-8, including Unicode names printed by the JVM driver.
        query_env = os.environ.copy()
        query_env['JAVA_TOOL_OPTIONS'] = query_env.get('JAVA_TOOL_OPTIONS', '') + ' -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8'
        exit_code = _native_image(['--dry-run', '--verbose'] + all_args, nonZeroIsFatal=False, out=stdout_collector, err=stderr_collector, env=query_env)
        if exit_code != 0:
            for line in stdoutdata:
                print(line)
            for line in stderrdata:
                print(line)
            mx.abort('Failed to query native-image.')

        def remove_quotes(val):
            if len(val) >= 2 and val.startswith("'") and val.endswith("'"):
                return val[1:-1].replace("\\'", "'")
            else:
                return val

        path_regex = re.compile(r'^-H:Path(@[^=]*)?=')
        name_regex = re.compile(r'^-H:Name(@[^=]*)?=')
        path = name = None
        for line in stdoutdata:
            arg = remove_quotes(line.rstrip('\\').strip())
            path_matcher = path_regex.match(arg)
            if path_matcher:
                path = arg[path_matcher.end():]
            name_matcher = name_regex.match(arg)
            if name_matcher:
                name = arg[name_matcher.end():]

        assert path is not None and name is not None
        return path, name

    def native_image_func(args, **kwargs):
        return_exit_code = kwargs.pop('_return_exit_code', False)
        all_args = base_args + common_args + args
        # Information-only options terminate before an image path is available.
        info_only_options = {
            '--help',
            '--help-extra',
            '--version',
            '--print-options',
            '--expert-options',
            '--expert-options-all',
            '--expert-options-detail',
        }
        if any(
                arg in info_only_options
                or arg.startswith('--print-options=')
                or arg.startswith('--expert-options-detail=')
                for arg in all_args
        ):
            return _native_image(all_args, **kwargs)
        path, name = query_native_image(all_args)
        image = join(path, name)
        exit_code = _native_image(all_args, **kwargs)
        return exit_code if return_exit_code else image

    yield native_image_func

native_image_context.hosted_assertions = ['-J-ea', '-J-esa']
# Features added here are loaded into the shared `svmjunit` image used by unrelated native unit
# tests as well. Keep them limited to generic test support; do not register product-specific global
# state or ImageSingleton markers here (for example anything that makes `svmjunit` look like a
# `libjvm` image).
_native_unittest_features = '--features=' + ','.join(('com.oracle.svm.test.junit.nativeimage.ImageInfoTest$TestFeature',
                                                      'com.oracle.svm.test.junit.nativeimage.services.ServiceLoaderTest$TestFeature',
                                                      'com.oracle.svm.test.junit.nativeimage.services.SecurityServiceTest$TestFeature',
                                                      'com.oracle.svm.test.junit.nativeimage.ReflectionRegistrationTest$TestFeature',
                                                      'com.oracle.svm.test.junit.nativeimage.foreign.ForeignTests$TestFeature',
                                                      'com.oracle.svm.test.junit.nativeimage.BootstrapMethodTest$TestFeature'))

IMAGE_ASSERTION_FLAGS = svm_experimental_options(['-H:+VerifyGraalGraphs', '-H:+VerifyPhases'])
RUNTIME_CLASSLOADERS_INIT_ARG = '--initialize-at-run-time=jdk.internal.loader.ClassLoaders'


def image_demo_task(extra_image_args=None, flightrecorder=True):
    image_args = ['--output-path', svmbuild_dir()]
    if extra_image_args is not None:
        image_args += extra_image_args
    javac_image(image_args)
    javac_command = ['--javac-command', ' '.join(javac_image_command(svmbuild_dir()))]
    helloworld(image_args + javac_command)
    if '--static' not in image_args:
        helloworld(image_args + ['--shared'])  # Build and run helloworld as shared library
    if flightrecorder and not mx.is_windows():
        helloworld(image_args + ['-J-XX:StartFlightRecording=dumponexit=true'])  # Build and run helloworld with FlightRecorder at image build time
    if '--static' not in image_args:
        cinterfacetutorial(extra_image_args)
    clinittest(extra_image_args)


def truffle_args(extra_build_args):
    assert isinstance(extra_build_args, list)
    build_args = [
        '--build-args', '--macro:truffle', '--language:nfi',
        '--add-exports=java.base/jdk.internal.module=ALL-UNNAMED',
        '-H:MaxRuntimeCompileMethods=5000',
    ]
    run_args = ['--run-args', '--very-verbose', '--enable-timing']
    return build_args + extra_build_args + run_args


def truffle_unittest_task(extra_build_args=None):
    extra_build_args = extra_build_args or []
    # White Box Truffle compilation tests that need access to compiler graphs.
    if '-Ob' not in extra_build_args:
        tests = [
            # GR-44492
            'jdk.graal.compiler.truffle.test.ContextLookupCompilationTest',
            # Verify that native-image folds ConstantOptionKey#getConstantValue
            'jdk.graal.compiler.truffle.test.ConstantOptionKeyPartialEvaluationTest',
            # GR-75881
            'jdk.graal.compiler.truffle.test.GR75881Test',
        ]
        test_build_args = (extra_build_args +
                           svm_experimental_options(['-H:-SupportCompileInIsolates']) +
                           ['-Dpolyglot.ConstantOptionKeyPartialEvaluationLanguage.ConstantOption1=true'])
        native_unittest(tests + truffle_args(test_build_args))

    with tempfile.NamedTemporaryFile(mode='w', delete=False) as logfile:
        logfile_name = logfile.name
    success = False
    try:
        native_unittest(['com.oracle.truffle.sl.test.SLFactorialTest'] + truffle_args(extra_build_args) +[
                    '-Dpolyglot.engine.AllowExperimentalOptions=true',
                    '-Dpolyglot.engine.CompileImmediately=true',
                    '-Dpolyglot.engine.BackgroundCompilation=false',
                    f'-Dpolyglot.log.file={logfile_name}',
                    '-Djdk.graal.PrintCompilation=true'
        ])
        compilation_pattern = re.compile(r"^SubstrateCompilation-.*root_eval.*allocated start=0x([0-9a-f]*)$")
        with open(logfile_name, encoding='utf-8') as f:
            for line in f:
                match = compilation_pattern.match(line)
                if match and int(match.group(1), 16) != 0:
                    success = True
                    break
        if not success:
            mx.abort(f"Failed to find expected PrintCompilation output in log file: {logfile_name}.")
    finally:
        if success:
            os.unlink(logfile_name)


def _gate_runs_tag(tag):
    """
    Whether this gate surely runs the tasks tagged `tag`: it selects them by tag, or it selects
    every task. A task filter, an excluded tag or a tag range gives no such certainty, so the
    answer is then no, which at worst runs a task twice.
    """
    if Task.filters or Task.strict_filters or Task.startAtFilter:
        return False
    if Task.tags is None:
        return True
    return not Task.tagsExclude and tag in Task.tags and tag not in Task.tags_range # pylint: disable=unsupported-membership-test


def svm_gate_body(args, tasks):
    with Task('module build demo', tasks, tags=[GraalTags.hellomodule]) as t:
        if t:
            hellomodule(args.extra_image_builder_arguments)
            hellomodule(args.extra_image_builder_arguments + svm_experimental_options(['-H:+StrictRuntimeJavaOptions']))
            hellomodule(args.extra_image_builder_arguments + svm_experimental_options(['-H:+ClassForNameRespectsClassLoader', '-H:+StrictRuntimeJavaOptions']))
            hellomodule(args.extra_image_builder_arguments + svm_experimental_options(['-H:+RuntimeClassLoading', '-H:+AllowJRTFileSystem', '-H:+StrictRuntimeJavaOptions']))
            sqlmoduletest(args.extra_image_builder_arguments)
            smalljdktest(args.extra_image_builder_arguments)

    with Task('image demos', tasks, tags=[GraalTags.helloworld]) as t:
        if t:
            with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
                image_demo_task(args.extra_image_builder_arguments)
                helloworld(svm_experimental_options(['-H:+RunMainInNewThread']) + args.extra_image_builder_arguments)
                # GR-81380: primitive tracking without predicates must preserve void returns.
                helloworld(['--build-only'] + svm_experimental_options(['-H:+TrackPrimitiveValues', '-H:-UsePredicates']) + args.extra_image_builder_arguments)
                # GR-74135: Instantiate the configured concrete class when its instance main is
                # inherited from an abstract superclass.
                helloworld(['--variant', 'inheritedInstance'] + args.extra_image_builder_arguments)
                # GR-82520: Run-time class loading in an image without foreign function support must
                # not touch its foreign-functions singleton when the analysis did not reach it.
                helloworld(svm_experimental_options(['-H:+RuntimeClassLoading', '-H:-ForeignAPISupport']) + args.extra_image_builder_arguments)

    with Task('terminus helloworld', tasks, tags=[GraalTags.terminus]) as t:
        if t: _run_terminus_gate(args)

    with Task('image debuginfotest', tasks, tags=[GraalTags.debuginfotest]) as t:
        if t:
            if mx.is_windows():
                mx.warn('debuginfotest does not work on Windows')
            else:
                with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
                    debuginfotest(['--output-path', svmbuild_dir()] + args.extra_image_builder_arguments)

    with Task('image layereddebuginfotest', tasks, tags=[GraalTags.debuginfotest]) as t:
        if t:
            if mx.is_windows():
                mx.warn('layereddebuginfotest does not work on Windows')
            elif mx.is_darwin() and platform.machine() == "arm64":
                mx.warn('layered images do not currently work on ARM macOS')
            # Running debuginfotest with layers does not work for static builds
            elif '--static' not in args.extra_image_builder_arguments:
                with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
                    layereddebuginfotest(['--output-path', svmbuild_dir()] + args.extra_image_builder_arguments)

    with Task('image debughelpertest', tasks, tags=[GraalTags.debuginfotest]) as t:
        if t:
            if mx.is_windows():
                mx.warn('debughelpertest does not work on Windows')
            else:
                with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
                    gdbdebughelperstest(['--output-path', svmbuild_dir()] + args.extra_image_builder_arguments)

    with Task('standalone pointsto unittests', tasks, tags=[GraalTags.standalone_pointsto_unittests]) as t:
        if t:
            if '--static' in args.extra_image_builder_arguments:
                mx.warn('Skipping standalone pointsto unittests if --static.')
            elif mx.is_windows():
                mx.warn('Skipping standalone pointsto unittests on Windows.')
            else:
                standalone_pointsto_unittest(['espresso'])
                standalone_pointsto_unittest(['host'])

    with Task('Hosted unit tests', tasks, tags=[GraalTags.hosted_unittests]) as t:
        if t:
            # This scan runs separately under the check_svm_invariants tag.
            _hosted_unittests(exclude_tests=['com.oracle.svm.test.junit.hosted.CheckSVMInvariants'])

    with Task('native unittests', tasks, tags=[GraalTags.native_unittests, GraalTags.all_native_unittests]) as t:
        if t:
            with native_image_context(IMAGE_ASSERTION_FLAGS):
                native_unittests_task(args.extra_image_builder_arguments)

    generic_field_type_tags = [GraalTags.native_unittests, GraalTags.all_native_unittests, GraalTags.generic_field_type]
    with Task('generic field type', tasks, tags=generic_field_type_tags) as t:
        if t:
            generic_field_type_test_task(args.extra_image_builder_arguments)

    runtime_assertions_tags = [GraalTags.runtime_assertions, GraalTags.native_unittests, GraalTags.all_native_unittests]
    with Task('runtime assertions', tasks, tags=runtime_assertions_tags) as t:
        if t:
            runtime_assertions_test_task(args.extra_image_builder_arguments)

    # The tasks with the pgo tag below that build --pgo-instrument images skip Windows, where such images are not tested.
    with Task('pgo end-to-end', tasks, tags=[GraalTags.pgo]) as t:
        if t:
            if mx.is_windows():
                mx.warn('Skipping the PGO end-to-end check on Windows.')
            else:
                pgo_e2e_test_task(args.extra_image_builder_arguments)

    with Task('pgo super calls', tasks, tags=[GraalTags.pgo]) as t:
        if t:
            if mx.is_windows():
                mx.warn('Skipping the PGO super call check on Windows.')
            else:
                pgo_super_calls_task(args.extra_image_builder_arguments)

    with Task('pgo unit tests', tasks, tags=[GraalTags.pgo]) as t:
        if t:
            if _gate_runs_tag(GraalTags.hosted_unittests):
                mx.log('Skipping the PGO unit tests: the hosted unit tests of this gate run them.')
            else:
                _hosted_unittests(['com.oracle.svm.core.pgo', 'com.oracle.svm.hosted.pgo', 'com.oracle.svm.hosted.phases.priorityinline'])

    with Task('pgo recorder native tests', tasks, tags=[GraalTags.pgo]) as t:
        if t:
            if mx.is_windows():
                mx.warn('Skipping the PGO recorder native tests on Windows.')
            else:
                with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
                    pgo_recorder_native_tests_task(native_image, args.extra_image_builder_arguments)

    with Task('pgo profile counts', tasks, tags=[GraalTags.pgo]) as t:
        if t:
            if mx.is_windows():
                mx.warn('Skipping the PGO profile counts check on Windows.')
            else:
                pgo_profile_counts_task(args.extra_image_builder_arguments)

    with Task('pgo dump file', tasks, tags=[GraalTags.pgo]) as t:
        if t:
            if mx.is_windows():
                mx.warn('Skipping the PGO dump file check on Windows.')
            else:
                pgo_dump_file_task(args.extra_image_builder_arguments)

    with Task('pgo recurring callbacks', tasks, tags=[GraalTags.pgo]) as t:
        if t:
            if mx.is_windows():
                mx.warn('Skipping the PGO recurring callbacks check on Windows.')
            else:
                pgo_recurring_callbacks_task(args.extra_image_builder_arguments)

    with Task('pgo native unittests', tasks, tags=[GraalTags.pgo_unittests]) as t:
        if t:
            pgo_native_unittests_task(args.extra_image_builder_arguments)

    with Task('runtime classpath resource lookup', tasks, tags=[GraalTags.native_unittests]) as t:
        if t:
            with native_image_context(IMAGE_ASSERTION_FLAGS):
                runtime_classpath_resource_test_task(args.extra_image_builder_arguments)

    # Keep the shared native_unittests gate aligned with GitHub Actions and other low-cost presubmits.
    # The internal all_native_unittests tag opts into the more expensive custom @NativeImageBuildArgs
    # image groups without changing the behavior of existing public gate consumers. Separate Task
    # instances allow the standard mx gate --partial mechanism to distribute the custom groups.
    for custom_batch in NATIVE_UNITTEST_CUSTOM_BATCHES:
        with Task(f'all_native_unittests {custom_batch}', tasks, tags=[GraalTags.all_native_unittests]) as t:
            if t:
                with native_image_context(IMAGE_ASSERTION_FLAGS):
                    native_unittests_task(
                        args.extra_image_builder_arguments,
                        include_custom_test_groups=True,
                        include_default_test_group=False,
                        custom_batch=custom_batch,
                    )

    with Task('SVM invariants', tasks, tags=[GraalTags.check_svm_invariants]) as t:
        if t:
            jvm_unittest(["-Dsvm.invariants.VerifyReflectionUsage.mode=check_exclude_list", "CheckSVMInvariants"])

    with Task('java.desktop integration tests', tasks, tags=[GraalTags.java_desktop_integration]) as t:
        if t:
            if '--static' in args.extra_image_builder_arguments:
                mx.warn('java.desktop integration tests do not run for static images')
            else:
                with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
                    java_desktop_integration_task(native_image, args.extra_image_builder_arguments)

    with Task('conditional configuration tests', tasks, tags=[GraalTags.condconfig]) as t:
        if t:
            with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
                conditional_config_task(native_image)

    with Task('Run Truffle Compiler unittests with SVM image', tasks, tags=[GraalTags.truffle_unittests]) as t:
        if t:
            with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
                truffle_unittest_task(args.extra_image_builder_arguments)

    with Task('Run Truffle NFI unittests with SVM image', tasks, tags=[GraalTags.truffle_unittests]) as t:
        if t:
            with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
                if '--static' in args.extra_image_builder_arguments:
                    mx.warn('NFI unittests use dlopen and thus do not work with statically linked executables')
                else:
                    testlib = mx_subst.path_substitutions.substitute('-Dnative.test.path=<path:truffle:TRUFFLE_TEST_NATIVE>')
                    native_unittest_args = ['com.oracle.truffle.nfi.test', '--build-args',
                                            '--macro:truffle',
                                            '--language:nfi',
                                            '--add-exports=java.base/jdk.internal.module=ALL-UNNAMED',
                                            '-H:MaxRuntimeCompileMethods=2000',] + args.extra_image_builder_arguments + [
                                            '--run-args', testlib, '--very-verbose', '--enable-timing']
                    native_unittest(native_unittest_args)

    with Task('Check mx native-image --help', tasks, tags=[GraalTags.nativeimagehelp]) as t:
        if t:
            mx.log('Running mx native-image --help output check.')
            # This check works by scanning stdout for the 'Usage' keyword. If that keyword does not appear, it means something broke mx native-image --help.
            def help_stdout_check(output):
                if 'Usage' in output:
                    help_stdout_check.found_usage = True

            help_stdout_check.found_usage = False
            # mx native-image --help is definitely broken if a non zero code is returned.
            mx.run(['mx', 'native-image', '--help'], out=help_stdout_check, nonZeroIsFatal=True)
            if not help_stdout_check.found_usage:
                mx.abort('mx native-image --help does not seem to output the proper message. This can happen if you add extra arguments the mx native-image call without checking if an argument was --help or --help-extra.')

            mx.log('mx native-image --help output check detected no errors.')

    with Task('Check BuildOptions.md table is up-to-date', tasks, tags=[GraalTags.nativeimagehelp]) as t:
        if t:
            mx_substratevm_docs.verify_build_options_table()

    with Task('Check ContainerLibrary annotations', tasks, tags=[GraalTags.check_libcontainer_annotations]) as t:
        if t:
            mx.command_function("check-libcontainer-annotations")([])
    with Task('Check libsvm_container namespace', tasks, tags=[GraalTags.check_libcontainer_namespace]) as t:
        if t:
            # verify that removing and reapplying the libcontainer namespaces does not lead to a diff
            mx.command_function(LIBCONTAINER_NAMESPACE)(["remove"])
            mx.command_function(LIBCONTAINER_NAMESPACE)(["add"])
            git_output = suite.vc.git_command(suite.vc_dir, ["status", "--untracked-files=no", "--porcelain"])
            if git_output != "":
                mx.log_error(f"mx {LIBCONTAINER_NAMESPACE} remove/add modified files:")
                mx.log_error(mx.colorize(git_output, color="magenta", bright=True, stream=sys.stderr))
                mx.abort(textwrap.dedent(f"""
                    This means a change broke the automated libsvm_container namespace handling.
                    Be sure that this is intentional.

                    You can resolve this by
                      * reverting the change that causes the diff
                      * adopting mx {LIBCONTAINER_NAMESPACE} to handle the new case
                      * disable this gate if there is a good reason for it
                    """))

    with Task('Validate JSON build info', tasks, tags=[GraalTags.helloworld]) as t:
        if t:
            json_and_schema_file_pairs = [
                ('build-artifacts.json', 'build-artifacts-schema-v0.9.0.json'),
                ('build-output.json', 'build-output-schema-v0.9.4.json'),
            ]

            build_output_file = join(svmbuild_dir(), 'build-output.json')
            helloworld(['--output-path', svmbuild_dir()] + svm_experimental_options([f'-H:BuildOutputJSONFile={build_output_file}', '-H:+GenerateBuildArtifactsFile']))

            schemas_dir = os.path.join(suite.dir, '..', 'docs', 'reference-manual', 'native-image', 'assets')
            mx_sdk.validate_dir_files_with_file_schema_pairs(schemas_dir, svmbuild_dir(), json_and_schema_file_pairs)

    with Task('Validate synchronized skills assets', tasks, tags=[GraalTags.helloworld]) as t:
        if t:
            _abort_if_skills_are_not_synchronized()

    with Task('java agent tests', tasks, tags=[GraalTags.java_agent]) as t:
        if t:
            java_agent_test(args.extra_image_builder_arguments)


# THIS IS THE EXPECTED FAILURE STACK TRACE FOR TERMINUS HELLO WORLD MVP (GR-72797).
# Whitespaces are stripped and line numbers are replaced with a placeholder to account for line changes.
TERMINUS_HELLO_WORLD_EXPECTED_FAILURE = """
    Internal exception: com.oracle.svm.core.util.UserError$UserException: Class parameter com.oracle.svm.guest.staging.core.code.CodeInfoImpl of call to SizeOf is not an annotated C interface type
    at org.graalvm.nativeimage.builder/com.oracle.svm.core.util.UserError.abort(UserError.java:55)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.c.SizeOfSupportImpl.sizeof(SizeOfSupportImpl.java:63)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.c.SizeOfSupportImpl.sizeof(SizeOfSupportImpl.java:52)
    at org.graalvm.nativeimage/org.graalvm.nativeimage.c.struct.SizeOf.get(SizeOf.java:68)
    at org.graalvm.nativeimage.builder/com.oracle.svm.core.code.ImageCodeInfoStorage.<init>(ImageCodeInfoStorage.java:63)
    at org.graalvm.nativeimage.builder/com.oracle.svm.core.code.ImageCodeInfoStorageFeature.duringSetup(ImageCodeInfoStorage.java:87)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.NativeImageGenerator.lambda$setupNativeImage$2(NativeImageGenerator.java:1273)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.FeatureHandler.forEachFeature(FeatureHandler.java:94)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.NativeImageGenerator.setupNativeImage(NativeImageGenerator.java:1273)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.NativeImageGenerator.doRun(NativeImageGenerator.java:668)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.NativeImageGenerator.run(NativeImageGenerator.java:621)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.NativeImageGeneratorRunner.buildImage(NativeImageGeneratorRunner.java:657)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.NativeImageGeneratorRunner.build(NativeImageGeneratorRunner.java:845)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.NativeImageGeneratorRunner.start(NativeImageGeneratorRunner.java:185)
    at org.graalvm.nativeimage.builder/com.oracle.svm.hosted.NativeImageGeneratorRunner.main(NativeImageGeneratorRunner.java:131)
"""


def _run_terminus_gate(args):
    # check for the espresso compiler stub suite
    espresso_compiler_stub = 'espresso-compiler-stub'
    if not mx.suite(espresso_compiler_stub, fatalIfMissing=False):
        mx.abort(f'The {espresso_compiler_stub} suite is require for running terminus.\n' +
                 f'Use `mx --dy /{espresso_compiler_stub}` to dynamically import it.')

    # we need to wrap the native_image command to inject the output capture and ignore non-zero return values
    out = mx.LinesOutputCapture()
    def _native_image_wrapper(native_image_func):
        def _native_image_with_out(*args, **kwargs):
            kwargs.update(out=mx.TeeOutputCapture(out), nonZeroIsFatal=False)
            native_image_func(*args, **kwargs)
        return _native_image_with_out

    # running with --build-only since for now there won't be anything to execute
    run_helloworld_command(
        ['--build-only'] + svm_experimental_options(['-H:+RunMainInNewThread']) + [
            '-Dorg.graalvm.nativeimage.vmaccess.name=espresso',
        ] + args.extra_image_builder_arguments,
        config=None, command_name="helloworld", native_image_wrapper=_native_image_wrapper
    )

    # pattern to remove line number from the end of the stack trace
    line_number_pattern = re.compile(r':\d+\)$')
    def _strip_line_numbers(lines):
        return [line_number_pattern.sub(':xxx)', s.strip()) for s in lines if s.strip()]

    # split and strip
    expected_lines = _strip_line_numbers(TERMINUS_HELLO_WORLD_EXPECTED_FAILURE.splitlines())
    actual_lines = _strip_line_numbers(out.lines)

    # sanity check
    if len(actual_lines) < len(expected_lines):
        mx.log_error(f"Actual output too short. Expected {len(expected_lines)} lines, got {len(actual_lines)}.")
        mx.log_error("Expected output:")
        mx.log_error("\n".join(expected_lines))
        mx.abort("Truncated output.")

    # Anchor at the bottom of the expected stack so appended diagnostics do not affect the match.
    try:
        actual_idx = actual_lines.index(expected_lines[-1])
    except ValueError:
        mx.abort(f"Could not find the bottom of the expected stack trace:\n{expected_lines[-1]}")

    if actual_idx < len(expected_lines) - 1:
        mx.abort(
            f"Not enough output before the bottom of the expected stack trace. Expected at least {len(expected_lines) - 1} lines, got {actual_idx}."
        )

    # Compare expected and actual from bottom to top.
    for expected_idx in range(len(expected_lines) - 1, -1, -1):
        expected_line = expected_lines[expected_idx]
        actual_line = actual_lines[actual_idx]

        if expected_line != actual_line:
            mx.log_error("Actual output does not match expected:")

            # print lines before mismatch
            for s in expected_lines[:expected_idx]:
                mx.log_error(" " + s)

            # print mismatching line in diff style
            mx.log_error(mx.colorize(f"+{actual_line}", color="green"))
            mx.log_error(mx.colorize(f"-{expected_line}", color="red"))

            # print lines after mismatch
            for s in expected_lines[expected_idx + 1:]:
                mx.log_error(" " + s)

            mx.abort("Please update TERMINUS_HELLO_WORLD_EXPECTED_FAILURE in mx_substrate.py")

        actual_idx -= 1

    mx.log(mx.colorize("Detected the expected failure pattern!", color="green"))


def _native_unittest_resource_args():
    # add resources that are not in jar but in the separate directory
    cp_entry_name = join(svmbuild_dir(), 'cpEntryDir')
    resources_from_dir = join(cp_entry_name, 'resourcesFromDir')
    simple_dir = join(cp_entry_name, 'simpleDir')
    micronaut_style_cp_entry_a = join(svmbuild_dir(), 'micronautStyleServicesA')
    micronaut_style_cp_entry_b = join(svmbuild_dir(), 'micronautStyleServicesB')
    micronaut_style_service_root = join('META-INF', 'native-image-resource-test')

    mx_util.ensure_dir_exists(resources_from_dir)
    mx_util.ensure_dir_exists(simple_dir)

    # Create/overwrite simple resource files (idempotent content write)
    for i in range(4):
        with open(join(resources_from_dir, f'cond-resource{i}.txt'), 'w', encoding='utf-8') as out:
            out.write(f"Conditional file{i}\n")
        with open(join(simple_dir, f'simple-resource{i}.txt'), 'w', encoding='utf-8') as out:
            out.write(f"Simple file{i}\n")

    def write_micronaut_style_service_entries(cp_entry, service_name, implementation_names):
        service_dir = join(cp_entry, micronaut_style_service_root, service_name)
        mx_util.ensure_dir_exists(service_dir)
        for implementation_name in implementation_names:
            with open(join(service_dir, implementation_name), 'w', encoding='utf-8') as out:
                out.write(implementation_name + '\n')

    write_micronaut_style_service_entries(micronaut_style_cp_entry_a, 'com.oracle.svm.test.ServiceA', [
        'com.oracle.svm.test.impl.ServiceAImpl1',
        'com.oracle.svm.test.impl.ServiceAImplShared',
    ])
    write_micronaut_style_service_entries(micronaut_style_cp_entry_a, 'com.oracle.svm.test.ServiceB', [
        'com.oracle.svm.test.impl.ServiceBImpl',
    ])
    write_micronaut_style_service_entries(micronaut_style_cp_entry_b, 'com.oracle.svm.test.ServiceA', [
        'com.oracle.svm.test.impl.ServiceAImpl2',
        'com.oracle.svm.test.impl.ServiceAImplShared',
    ])
    write_micronaut_style_service_entries(micronaut_style_cp_entry_b, 'com.oracle.svm.test.ServiceC', [
        'com.oracle.svm.test.impl.ServiceCImpl',
    ])

    return svm_experimental_options([
        '-cp', os.pathsep.join([cp_entry_name, micronaut_style_cp_entry_a, micronaut_style_cp_entry_b])
    ])


def _svm_unittest_feature_args():
    return [_native_unittest_features] + svm_experimental_options([
        '--add-exports=org.graalvm.nativeimage.builder/com.oracle.svm.core.jdk=ALL-UNNAMED',
        '--add-exports=org.graalvm.nativeimage.builder/com.oracle.svm.core.libjvm=ALL-UNNAMED',
        '--add-exports=org.graalvm.nativeimage.builder/com.oracle.svm.core.properties=ALL-UNNAMED',
        '--add-opens=org.graalvm.nativeimage.builder/com.oracle.svm.core.jdk=ALL-UNNAMED',
        '-H:AdditionalSecurityProviders=com.oracle.svm.test.junit.nativeimage.services.SecurityServiceTest$NoOpProvider,sun.security.pkcs11.SunPKCS11',
        '-H:AdditionalSecurityServiceTypes=com.oracle.svm.test.junit.nativeimage.services.SecurityServiceTest$JCACompliantNoOpService',
    ])


# Do not inline this, it's used from the enterprise repository.
def native_unittests_task(
        extra_build_args=None,
        include_custom_test_groups=False,
        include_default_test_group=True,
        custom_batch=None):
    computed = ['--build-args'] + (extra_build_args or [])
    if not include_custom_test_groups:
        computed = computed + ['--exclude-custom']
    if not include_default_test_group:
        computed = computed + ['--custom-only']
    native_image_context_run(
        lambda native_image, native_unittest_args: _native_unittest(
            native_image,
            native_unittest_args,
            custom_batch=custom_batch,
            configure_svm_tests=True,
        ),
        computed,
    )


def generic_field_type_test_task(extra_build_args=None):
    test_dir = join(suite.dir, 'src', 'native-image-tests', 'generic-field-type')
    output_dir = join(svmbuild_dir(), 'generic-field-type-test')
    if exists(output_dir):
        mx.rmtree(output_dir)
    mx_util.ensure_dir_exists(output_dir)

    sources = [
        join(test_dir, 'GenericFieldTypeReproducer.java'),
    ]
    mx.run([mx.get_jdk().javac, '-d', output_dir] + sources)

    with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
        field_build_args = svm_experimental_options([
            '-H:ReflectionConfigurationFiles=' + join(test_dir, 'reflect-config.json'),
        ]) + [
            '-cp', output_dir,
            '-o', join(output_dir, 'generic-field-type-reproducer'),
            'GenericFieldTypeReproducer',
        ]
        if extra_build_args is not None:
            field_build_args += extra_build_args
        field_image = native_image(field_build_args)

        field_output = []
        mx.run([field_image, 'referent', 'discovered', 'queue', 'next'], out=lambda line: field_output.append(line.rstrip()))
        expected_field_output = [
            'referent: T',
            'discovered: java.lang.ref.Reference<?>',
            'queue: java.lang.ref.ReferenceQueue<? super T>',
            'next: java.lang.ref.Reference',
        ]
        if field_output != expected_field_output:
            mx.abort('Unexpected generic field types: ' + str(field_output) + ' != ' + str(expected_field_output))


# The node classes that IntrinsicInliningPolicy.isInlineable accepts: the array and string intrinsics, and ArrayFillNode on AArch64.
INLINEABLE_INTRINSICS = {'ArrayCompareToNode', 'ArrayCopyWithConversionsNode', 'ArrayCopyWithConversionsSingleKillNode', 'ArrayEqualsNode', 'ArrayIndexOfNode', 'ArrayRegionCompareToNode',
                         'ArrayRegionEqualsNode', 'ArrayRegionEqualsWithMaskNode', 'CalcStringAttributesNode', 'CountPositivesNode', 'EncodeArrayNode', 'IndexOfZeroNode',
                         'StringCodepointIndexToByteIndexNode', 'StringLatin1InflateNode', 'StringUTF16CompressNode', 'VectorizedHashCodeNode', 'VectorizedMismatchNode', 'ArrayFillNode'}
# The ones that the workload's string operations (indexOf, hashCode, equals) reach.
INLINE_STRING_INTRINSICS = {'ArrayIndexOfNode', 'VectorizedHashCodeNode', 'ArrayEqualsNode'}
# The compiler's debug counters of the graphs with a profile that method duplication skipped as cold, ran on, and completed.
DUPLICATION_COUNTERS = ['MethodDuplication_ProfiledColdSkipped', 'MethodDuplication_ProfiledHotRun', 'MethodDuplication_ProfiledCompleted']


def pgo_e2e_test_task(extra_image_args=None):
    """
    Instrument, train, optimize and run a deterministic workload end to end, under hosted assertions
    and graph verification. Every optimized variant must print exactly what the JDK and the
    instrumented image print, on the training input and on an input the profile never saw; the
    build summaries must show that the profile resolved completely and that the optional mechanisms
    did engage; and the graph dumps of the instrumented, unprofiled and profiled builds must show
    the effects PGO is supposed to have (PgoEffectsCheck: counters on every branch and indirect
    call, profiled probabilities equal to the recorded counts on the right successor, recorded
    counts equal to what the program itself counted, the monomorphic interface call devirtualized,
    the switch distribution applied, and nothing profiled without a profile). The profile-guided
    optimizations must show their effect in the counters of -H:+PGOPrintStatistics and in the compiler's
    method duplication counters, and none when they are switched off: the code layout, intrinsics emitted
    inline in hot roots (the array and string intrinsics only, not the Base64 and CRC32 stubs that the
    workload also runs), the hot-root inlining boost, method duplication skipped in cold code (which
    must also change the graphs) and monitor fields omitted for types no training run locked. Last,
    builds that cannot work must fail with a user error that names the cause: a merge of profiles
    one of which has a methods table that the merge cannot read (the error names that file), an
    instrumented layered image, --pgo-monitor-fields without --pgo, and tuning options out of range.
    """
    test_dir = join(suite.dir, 'src', 'native-image-tests', 'pgo')
    output_dir = join(svmbuild_dir(), 'pgo-e2e-test')
    if exists(output_dir):
        mx.rmtree(output_dir)
    mx_util.ensure_dir_exists(output_dir)
    mx.run([mx.get_jdk().javac, '-d', output_dir, join(test_dir, 'PgoWorkload.java')])
    main_class = 'pgoworkload.PgoWorkload'
    # The effects checker reads graph dumps with the compiler's own graph-file reader.
    checker_classpath = mx.classpath(['compiler:GRAAL_IGVUTIL', 'compiler:GRAAL'], unique=True)
    checker_dir = join(output_dir, 'effects-check')
    mx_util.ensure_dir_exists(checker_dir)
    # The checker uses compile-time constants of the compiler and of JVMCI, whose module is not visible to it by default.
    mx.run([mx.get_jdk().javac, '--add-modules=jdk.internal.vm.ci', '--add-exports=jdk.internal.vm.ci/jdk.vm.ci.code=ALL-UNNAMED', '-cp', checker_classpath, '-d', checker_dir,
            join(test_dir, 'PgoEffectsCheck.java')])

    train_a = ['1', '200000']
    train_b = ['2', '200000']
    # An odd record count sends the other receiver through the monomorphic site's guard fallback.
    unseen = ['3', '70001']
    inputs = [train_a, train_b, unseen]

    def dump_options(name, levels=':1'):
        """The options that dump the workload's graphs at `levels` into the dump directory of build `name`."""
        # At -O3 the optimized build inlines main into the Native Image method that calls it; dump that method too.
        return svm_experimental_options(['-H:Dump=' + levels, '-H:MethodFilter=PgoWorkload.*,PgoWorkload$Reader.*,JavaMainWrapper.*,IsolateEnterStub.*',
                                         '-H:DumpPath=' + join(output_dir, 'dump-' + name), '-H:PrintGraph=File'])

    def check_effects(mode, name, *checker_args):
        """Runs PgoEffectsCheck in `mode` on the graph dumps of build `name`, passing it `checker_args`."""
        mx.run_java(['-cp', checker_classpath + os.pathsep + checker_dir, 'pgoworkload.PgoEffectsCheck', mode, join(output_dir, 'dump-' + name)] + list(checker_args), jdk=mx.get_jdk())

    def check_effects_between(left, right, description):
        """Runs PgoEffectsCheck to check that the graph dumps of builds `left` and `right` differ in at least one method."""
        mx.run_java(['-cp', checker_classpath + os.pathsep + checker_dir, 'pgoworkload.PgoEffectsCheck', 'different-graphs',
                     join(output_dir, 'dump-' + left), join(output_dir, 'dump-' + right), description], jdk=mx.get_jdk())

    def run_lines(cmd, args):
        """Runs `cmd` with the workload arguments `args` and returns its output lines."""
        lines = []
        mx.run(cmd + args, out=lambda line: lines.append(line.rstrip()))
        return lines

    def outputs_of(cmd):
        """The output lines of `cmd` for each of the inputs, keyed by the input as a tuple."""
        return {tuple(a): run_lines(cmd, a) for a in inputs}

    expected = outputs_of([mx.get_jdk().java, '-cp', output_dir, main_class])
    for args, lines in expected.items():
        if len(lines) != 4 or not lines[0].startswith('records=' + args[1] + ' '):
            mx.abort('PGO workload reference output is malformed for ' + str(args) + ': ' + str(lines))

    def check_output(name, cmd):
        """Aborts unless `cmd`, called `name` in messages, prints what the JDK prints on every input."""
        actual = outputs_of(cmd)
        for args in expected:
            if actual[args] != expected[args]:
                mx.abort(name + ' differs from the JDK on input ' + ' '.join(args) + ':\n  ' + '\n  '.join(actual[args]) + '\nexpected:\n  ' + '\n  '.join(expected[args]))
        mx.log(name + ': output identical to the JDK on ' + str(len(inputs)) + ' inputs')

    with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
        def counters_file(name):
            """The file to which the build of the image `name` writes the debug counters that it turns on."""
            return join(output_dir, name + '-counters.txt')

        def counter(name, key):
            """The debug counter `key` of the build of `name`; 0 if it has none, as the compiler writes no file when every counter is 0."""
            if exists(counters_file(name)):
                with open(counters_file(name), encoding='utf-8') as fp:
                    for line in fp:
                        if line.startswith(key + '='):
                            return int(line.strip()[len(key) + 1:])
            return 0

        def build(name, image_args, cwd=None):
            """
            Builds the workload image `name` with `image_args` in the working directory `cwd`,
            adding the PGO statistics and the counters of the profile-guided optimizations for an
            optimized build; the debug counters go to `counters_file(name)`. Returns the image path
            and the build output lines.
            """
            build_log = []
            build_args = ['-cp', output_dir, '-o', join(output_dir, name)] + image_args + [main_class]
            if any(arg == '--pgo' or arg.startswith('--pgo=') for arg in image_args):
                build_args += svm_experimental_options(['-H:+PGOPrintStatistics', '-H:Counters=' + ','.join(DUPLICATION_COUNTERS), '-H:AggregatedMetricsFile=' + counters_file(name)])
            if extra_image_args is not None:
                build_args += extra_image_args
            native_image(build_args, out=lambda line: build_log.append(line.rstrip()), nonZeroIsFatal=False, cwd=cwd)
            image = join(output_dir, name)
            if not exists(image):
                mx.abort('building ' + name + ' failed:\n' + '\n'.join(build_log))
            return image, build_log

        def summary(build_log, needle):
            """The last line of `build_log` that contains `needle`; aborts when there is none."""
            found = [line for line in build_log if needle in line]
            if not found:
                mx.abort('build summary lacks "' + needle + '":\n' + '\n'.join(build_log[-40:]))
            return found[-1]

        def summary_int(line, pattern):
            """The number that the first group of `pattern` matches in `line`, spaces removed; aborts on no match."""
            match = re.search(pattern, line)
            if not match:
                mx.abort('cannot parse "' + pattern + '" from: ' + line)
            return int(match.group(1).replace(' ', ''))

        def expect(condition, message):
            """Aborts the check with `message` unless `condition` holds."""
            if not condition:
                mx.abort('PGO end-to-end check failed: ' + message)

        # 1. Instrumented images. The default one trains on two inputs, the variants on one.
        # These builds also check the producer's own options (stack sampling, branch and monitor
        # recording switched off, monitor recording on its own, %p/%t dump paths, samples from
        # joined and live threads), because those checks need the same training runs as the
        # optimized builds below.
        # Instrumented images write a profile on every run; functional runs direct it to a scratch file.
        scratch_profile = '-XX:ProfilesDumpFile=' + join(output_dir, 'scratch.iprof')
        lifecycle_options = svm_experimental_options(['-H:NeverInline=' + main_class + '.threadedBranch,' + main_class + '.liveSnapshotBranch,' + main_class +
                                                      '.threadedReceiver,' + main_class + '.sampleJoinedThread,' + main_class + '.sampleLiveThread'])
        # The effects checker reads the graphs right after the instrumentation phases (level 3).
        instrumented, _ = build('pgo-instrumented', ['--pgo-instrument'] + lifecycle_options + dump_options('instrumented', ':1,ProfileInstrumentation:3'))
        check_output('instrumented image', [instrumented, scratch_profile])
        check_effects('instrumented', 'instrumented')
        profile_a = join(output_dir, 'train-a.iprof')
        profile_b = join(output_dir, 'train-b.iprof')
        training_output = []
        training_log = []
        mx.run([instrumented, '-XX:ProfilesDumpFile=' + profile_a] + train_a,
               out=lambda line: training_output.append(line.rstrip()), err=lambda line: training_log.append(line.rstrip()))
        mx.run([instrumented, '-XX:ProfilesDumpFile=' + profile_b] + train_b, out=lambda _: None)
        for telemetry_prefix in ('stack samples=', 'dynamic type profiles:', 'call counts:'):
            line = next((entry for entry in training_log if telemetry_prefix in entry), None)
            expect(line is not None, 'training run lacks ' + telemetry_prefix + ' telemetry: ' + str(training_log))
            expect(summary_int(line, r'dropped=(\d+)') == 0, 'training run dropped recorder events: ' + line)
            if telemetry_prefix == 'stack samples=':
                expect(summary_int(line, r'threads=(\d+)') >= 10, 'sampler did not sample the joined and live lifecycle threads: ' + line)
                expect(summary_int(line, r'stack samples=(\d+)') > 0, 'sampler recorded no runtime stacks: ' + line)
        pattern_dir = join(output_dir, 'pattern-profiles')
        mx_util.ensure_dir_exists(pattern_dir)
        pattern_output = run_lines([instrumented, '-XX:ProfilesDumpFile=' + join(pattern_dir, '%p', 'run-%t.iprof')], train_a)
        expect(pattern_output == training_output, 'patterned profile dump changed workload output')
        patterned_profiles = glob(join(pattern_dir, '*', 'run-*.iprof'))
        expect(len(patterned_profiles) == 1 and re.fullmatch(r'\d+', os.path.basename(os.path.dirname(patterned_profiles[0]))) and
               re.fullmatch(r'run-\d+\.iprof', os.path.basename(patterned_profiles[0])),
               'runtime did not create and expand nested %p/%t profile path: ' + str(patterned_profiles))
        with open(patterned_profiles[0], encoding='utf-8') as fp:
            patterned_data = json.load(fp)
        expect(len(patterned_data.get('conditionalProfiles', [])) > 0, 'pattern-expanded profile is empty or malformed')
        profile_dir = join(output_dir, 'profile-directory')
        mx_util.ensure_dir_exists(profile_dir)
        shutil.copyfile(profile_a, join(profile_dir, 'a.iprof'))
        shutil.copyfile(profile_b, join(profile_dir, 'b.iprof'))
        # A --pgo without a value reads default.iprof in the working directory, as in Oracle GraalVM.
        bare_pgo_dir = join(output_dir, 'bare-pgo')
        mx_util.ensure_dir_exists(bare_pgo_dir)
        shutil.copyfile(profile_a, join(bare_pgo_dir, 'default.iprof'))
        # What the program counted while training, passed to the effects checker as name=count; the
        # profile must record exactly these.
        effect_counts = [name + '=' + value for name, value in re.findall(r'(\w+)=(\S+)', training_output[-1])]
        expect(effect_counts, 'the training run did not print its counts: ' + str(training_output))
        sampling_disabled, _ = build('pgo-instrumented-without-sampling', ['--pgo-instrument'] + svm_experimental_options(['-H:-PGOSampleStacks']))
        check_output('sampling-disabled instrumented image', [sampling_disabled, scratch_profile])
        profile_without_sampling = join(output_dir, 'train-without-sampling.iprof')
        sampling_disabled_log = []
        mx.run([sampling_disabled, '-XX:ProfilesDumpFile=' + profile_without_sampling] + train_a, out=lambda _: None,
               err=lambda line: sampling_disabled_log.append(line.rstrip()))
        with open(profile_without_sampling, encoding='utf-8') as fp:
            sampling_disabled_data = json.load(fp)
        expect('samplingProfiles' not in sampling_disabled_data, '-H:-PGOSampleStacks still emitted samplingProfiles')
        expect(not any('[PGO] stack samples=' in line for line in sampling_disabled_log), '-H:-PGOSampleStacks still reported stack sampling activity')
        # Without branch instrumentation the image still records every other kind, switches included.
        branches_disabled, branches_disabled_build_log = build('pgo-instrumented-without-branches',
                                                               ['--pgo-instrument'] + svm_experimental_options(['-H:-PGOProfileBranches']))
        branches_disabled_instrumentation = summary(branches_disabled_build_log, 'IfNodes instrumented')
        expect(summary_int(branches_disabled_instrumentation, r'(\d+) IfNodes instrumented') == 0 and
               summary_int(branches_disabled_instrumentation, r'branch sites=(\d+)') == 0,
               '-H:-PGOProfileBranches still instrumented branches: ' + branches_disabled_instrumentation)
        check_output('branch-disabled instrumented image', [branches_disabled, scratch_profile])
        branches_disabled_log = []
        mx.run([branches_disabled, '-XX:ProfilesDumpFile=' + join(output_dir, 'train-without-branches.iprof')] + train_a, out=lambda _: None,
               err=lambda line: branches_disabled_log.append(line.rstrip()))
        branches_disabled_dump = summary(branches_disabled_log, 'wrote profile')
        branches_disabled_switches = summary_int(branches_disabled_dump, r'switch contexts=(\d+)')
        expect(summary_int(branches_disabled_dump, r'branch events=(\d+)') == 0, '-H:-PGOProfileBranches still counted branches: ' + branches_disabled_dump)
        expect(summary_int(branches_disabled_dump, r'conditional contexts=(\d+)') == branches_disabled_switches and branches_disabled_switches > 0,
               '-H:-PGOProfileBranches wrote branch entries or lost the switch entries: ' + branches_disabled_dump)
        expect(summary_int(branches_disabled_dump, r'call-count contexts=(\d+)') > 0 and summary_int(branches_disabled_dump, r'receiver contexts=(\d+)') > 0,
               '-H:-PGOProfileBranches also dropped other profiles: ' + branches_disabled_dump)
        # An instrumented image that compiles the workload's interface-call wrappers standalone
        # records their receivers under a one-frame context; optimized images inline the wrappers,
        # so the same sites are queried under deeper contexts and exercise the context fallback.
        shallow_options = svm_experimental_options(['-H:NeverInline=' + main_class + '.areaOf', '-H:NeverInline=' + main_class + '.kindOf', '-H:-PGOProfileMonitors'])
        shallow_instrumented, _ = build('pgo-instrumented-shallow', ['--pgo-instrument'] + shallow_options)
        check_output('shallow instrumented image', [shallow_instrumented, scratch_profile])
        profile_shallow = join(output_dir, 'train-shallow.iprof')
        mx.run([shallow_instrumented, '-XX:ProfilesDumpFile=' + profile_shallow] + train_a, out=lambda _: None)
        for profile in (profile_a, profile_b, profile_shallow):
            expect(exists(profile) and os.path.getsize(profile) > 1000, 'profile not written: ' + profile)
        with open(profile_a, encoding='utf-8') as fp:
            default_profile_data = json.load(fp)
        expect(len(default_profile_data.get('samplingProfiles', [])) > 0, 'default --pgo-instrument profile lacks runtime stack samples')
        expect('monitorProfiles' in default_profile_data, 'default --pgo-instrument profile lacks monitorProfiles')
        sampled_method_names = {entry['id']: entry['name'] for entry in default_profile_data['methods']}
        sampled_frames = {sampled_method_names.get(int(frame.split(':', 1)[0]))
                          for entry in default_profile_data['samplingProfiles'] for frame in entry['ctx'].split('<')}
        expect('sampleJoinedThread' in sampled_frames, 'stack profile contains no sample from a joined lifecycle worker: ' + str(sorted(str(name) for name in sampled_frames)))
        expect('sampleLiveThread' in sampled_frames, 'stack profile contains no sample from the live daemon worker: ' + str(sorted(str(name) for name in sampled_frames)))
        call_count_only_profile = join(output_dir, 'train-call-count-only.iprof')
        call_count_only_data = dict(default_profile_data)
        call_count_only_data.pop('samplingProfiles', None)
        with open(call_count_only_profile, 'w', encoding='utf-8') as fp:
            json.dump(call_count_only_data, fp, separators=(',', ':'))
        monitor_missing_profile = join(output_dir, 'train-without-monitors.iprof')
        monitor_missing_data = dict(default_profile_data)
        monitor_missing_data.pop('monitorProfiles', None)
        with open(monitor_missing_profile, 'w', encoding='utf-8') as fp:
            json.dump(monitor_missing_data, fp, separators=(',', ':'))
        with open(profile_shallow, encoding='utf-8') as fp:
            monitor_opt_out_data = json.load(fp)
        expect('monitorProfiles' not in monitor_opt_out_data, '-H:-PGOProfileMonitors did not omit monitorProfiles')
        # Train the monitor producer on its own, on an even record count: the workload then locks
        # ProfiledLock but never FallbackLock. The optimized image later runs an odd input, which
        # locks FallbackLock through the secondary monitor map, to check that this stays correct.
        monitor_instrumented, monitor_build_log = build('pgo-instrumented-monitors', ['--pgo-instrument'] + svm_experimental_options(['-H:+PGOProfileMonitors', '-H:-PGOProfileReceivers']))
        monitor_instrumentation = summary(monitor_build_log, 'monitor enters=')
        expect(summary_int(monitor_instrumentation, r'monitor enters=(\d+)') > 0, 'monitor producer instrumented no monitor enters: ' + monitor_instrumentation)
        check_output('monitor-instrumented image', [monitor_instrumented, scratch_profile])
        monitor_profile = join(output_dir, 'train-monitor.iprof')
        monitor_run_log = []
        mx.run([monitor_instrumented, '-XX:ProfilesDumpFile=' + monitor_profile] + train_a, out=lambda _: None, err=lambda line: monitor_run_log.append(line.rstrip()))
        expect(exists(monitor_profile) and os.path.getsize(monitor_profile) > 1000, 'monitor profile not written: ' + monitor_profile)
        with open(monitor_profile, encoding='utf-8') as fp:
            monitor_data = json.load(fp)
        monitor_entries = monitor_data.get('monitorProfiles')
        expect(isinstance(monitor_entries, list) and len(monitor_entries) == 1, 'producer did not emit one global monitorProfiles entry')
        expect(monitor_entries[0].get('ctx') == '0:0', 'monitorProfiles does not use the standard global 0:0 context')
        monitor_records = monitor_entries[0].get('records', [])
        expect(len(monitor_records) > 0 and len(monitor_records) % 2 == 0, 'monitorProfiles records are not non-empty type/count pairs')
        monitor_type_names = {entry['id']: entry['name'] for entry in monitor_data['types']}
        monitor_counts = {monitor_type_names[monitor_records[i]]: monitor_records[i + 1] for i in range(0, len(monitor_records), 2)}
        profiled_lock = main_class + '$ProfiledLock'
        fallback_lock = main_class + '$FallbackLock'
        expect(monitor_counts.get(profiled_lock, 0) > 0, 'producer did not observe ProfiledLock: ' + str(monitor_counts))
        expect(fallback_lock not in monitor_counts, 'producer observed unexecuted FallbackLock: ' + str(monitor_counts))
        monitor_dump = summary(monitor_run_log, 'monitor types=')
        expect(summary_int(monitor_dump, r'monitor events=(\d+)') > 0, 'producer reported no monitor events: ' + monitor_dump)
        missing_monitors_image, missing_monitors_log = build('pgo-monitor-fields-missing', ['--pgo=' + monitor_missing_profile, '--pgo-monitor-fields'])
        missing_warning = '--pgo-monitor-fields requested but the profile contains no monitorProfiles'
        expect(any(missing_warning in line for line in missing_monitors_log), 'profile without monitorProfiles did not trigger the fail-safe warning')
        expect(not any('monitor profiles:' in line for line in missing_monitors_log), 'incomplete monitor profile unexpectedly enabled field omission')
        check_output('missing-monitor-metadata image', [missing_monitors_image])

        # 2. Reference without a profile.
        plain, _ = build('pgo-none', dump_options('none'))
        check_output('image without profile', [plain])
        check_effects('unprofiled', 'none')

        # 3. Optimized variants. Each must resolve the whole profile and reproduce the JDK output.
        variants = [
            ('pgo-default', ['--pgo=' + profile_a] + dump_options('default'), {'effects': 'profiled', 'intrinsics': True, 'affinity': True, 'conditional_hits': True, 'raised_roots': True}),
            ('pgo-bare', ['--pgo'], {'cwd': bare_pgo_dir, 'conditional_hits': True}),
            ('pgo-receivers-disabled', ['--pgo=' + profile_a] + svm_experimental_options(['-H:-PGOUseReceiverProfiles', '-H:-PGOSamplingMethodProfiles']) +
             dump_options('receivers-disabled'), {'effects': 'profiled-receivers-disabled', 'receivers': False}),
            ('pgo-switches-disabled', ['--pgo=' + profile_a] + svm_experimental_options(['-H:-PGOUseSwitchProfiles']) + dump_options('switches-disabled'),
             {'effects': 'profiled-switches-disabled'}),
            ('pgo-branches-disabled', ['--pgo=' + profile_a] + svm_experimental_options(['-H:-PGOUseBranchProfiles']) + dump_options('branches-disabled'),
             {'effects': 'profiled-branches-disabled'}),
            # Without the stack samples the build behaves as for a profile without them: no hot roots,
            # no intrinsics policy, and the code layout uses the call counts alone.
            ('pgo-samples-disabled', ['--pgo=' + profile_a] + svm_experimental_options(['-H:-PGOUseStackSamples']),
             {'samples': False, 'hot_root': False, 'intrinsics': False, 'layout': 'call-count'}),
            ('pgo-merged', ['--pgo=' + profile_a + ',' + profile_b + ':2'], {}),
            ('pgo-directory', ['--pgo=' + profile_dir], {'merged_profile_count': 2}),
            # A profile with call counts but no stack samples orders the code by the call counts.
            ('pgo-call-layout', ['--pgo=' + call_count_only_profile], {'layout': 'call-count'}),
            ('pgo-intrinsics-disabled', ['--pgo=' + profile_a] + svm_experimental_options(['-H:-PGOInlineIntrinsicsInHotRoots']), {'intrinsics': False}),
            ('pgo-shallow-fallback', ['--pgo=' + profile_shallow], {'receiver_fallback': True}),
            ('pgo-shallow-no-fallback', ['--pgo=' + profile_shallow] + svm_experimental_options(['-H:-PGOReceiverContextFallback']), {'receiver_fallback': False}),
            ('pgo-hot-root-boost', ['--pgo=' + profile_a] + svm_experimental_options(['-H:PGOHotRootInliningBoost=16']), {'hot_root': True}),
            ('pgo-hot-root-disabled', ['--pgo=' + profile_a] + svm_experimental_options(['-H:PGOHotRootInliningBoost=1']), {'hot_root': False}),
            # At -O3 the duplication phase still runs on the hot roots but changes no dumped graph;
            # the pair compares at -O2 (given after --pgo, so it wins), where it does.
            ('pgo-duplication', ['--pgo=' + profile_a] + svm_experimental_options(['-H:+OptMethodDuplication']) + dump_options('duplication') + ['-O2'], {'duplication': True}),
            ('pgo-no-duplication', ['--pgo=' + profile_a] + svm_experimental_options(['-H:-OptMethodDuplication']) + dump_options('no-duplication') + ['-O2'], {'duplication': False}),
            # A profile without stack samples gives no self time. Duplication, which skips a unit whose self time is
            # known to be small, then still runs on every unit, so that the pair differs in its graphs.
            ('pgo-call-duplication', ['--pgo=' + call_count_only_profile] + svm_experimental_options(['-H:+OptMethodDuplication']) + dump_options('call-duplication') + ['-O2'], {}),
            ('pgo-call-no-duplication', ['--pgo=' + call_count_only_profile] + svm_experimental_options(['-H:-OptMethodDuplication']) + dump_options('call-no-duplication') + ['-O2'], {}),
            ('pgo-monitor-fields', ['--pgo=' + monitor_profile, '--pgo-monitor-fields'] + svm_experimental_options(['-H:+PGOReportMonitorFields']), {'monitors': True}),
        ]
        for name, image_args, checks in variants:
            image, build_log = build(name, image_args, checks.get('cwd'))
            conditional_resolution = summary(build_log, 'iprof conditionalProfiles')
            expect(summary_int(conditional_resolution, r'(\d+) unresolved') == 0, name + ': unresolved conditional contexts: ' + conditional_resolution)
            if checks.get('merged_profile_count'):
                merge_summary = summary(build_log, 'merging ' + str(checks['merged_profile_count']) + ' profiles')
                expect('sampling overlap' in merge_summary, name + ': directory profiles were not merged with overlap diagnostics: ' + merge_summary)
            if checks.get('samples') is False:
                expect(any('not used, as options say:' in line and 'stack samples' in line for line in build_log), name + ': the build does not report the unused stack samples')
            if checks.get('conditional_hits'):
                conditional_application = [line for line in build_log if re.search(r'PGO: branches and switches: \d+ queries, \d+ hits', line)]
                expect(len(conditional_application) == 1, name + ': missing branch and switch application summary: ' + str(conditional_application))
                expect(summary_int(conditional_application[0], r'\d+ queries, (\d+) hits') > 0,
                       name + ': no branch or switch profile matched a compiler query: ' + conditional_application[0])
            if checks.get('raised_roots'):
                raised = summary(build_log, 'roots whose self time counts inlined callees')
                expect(summary_int(raised, r'(\d+) roots whose self time counts inlined callees') > 0,
                       name + ': no compilation unit has a self time that counts its inlined callees: ' + raised)
            if checks.get('affinity'):
                layout = summary(build_log, 'PGO: layout:')
                expect(summary_int(layout, r'affinity placements=(\d+)') > 0, name + ': sampled-hot callers pulled no direct callees into final layout: ' + layout)
            if checks.get('layout'):
                layout = summary(build_log, 'PGO: layout:')
                expect('samples=false' in layout and 'call-counts=true' in layout, name + ': layout did not use call counts alone: ' + layout)
                expect(summary_int(layout, r'positions changed=(\d+)') > 0, name + ': call-count profile changed no final code positions: ' + layout)
            if 'duplication' in checks:
                cold_skipped, hot_run, completed = (counter(name, key) for key in DUPLICATION_COUNTERS)
                duplication = 'profiled-cold skipped=' + str(cold_skipped) + ', profiled-hot run=' + str(hot_run) + ', completed=' + str(completed)
                if checks['duplication']:
                    expect(cold_skipped > 0 and hot_run > 0 and completed > 0,
                           name + ': sampling profile did not gate and complete actual duplication transformations: ' + duplication)
                else:
                    expect(cold_skipped == 0 and hot_run == 0 and completed == 0, name + ': disabled duplication phase still executed: ' + duplication)
            if 'hot_root' in checks:
                hot_root = summary(build_log, 'hot-root policy:')
                boosted = summary_int(hot_root, r'hot-root policy: (\d+) boosted')
                if checks['hot_root']:
                    expect(boosted > 0, name + ': enabled hot-root policy boosted no actual inlining decisions: ' + hot_root)
                else:
                    expect(boosted == 0, name + ': disabled hot-root policy still boosted inlining decisions: ' + hot_root)
            if 'intrinsics' in checks:
                intrinsics = summary(build_log, 'intrinsic inlining:')
                queries = summary_int(intrinsics, r'intrinsic inlining: (\d+) hosted roots queried')
                selected = summary_int(intrinsics, r'(\d+) selected for inline emission')
                kinds = summary(build_log, 'intrinsic inlining kinds:')
                queried_kinds = set(re.search(r'queried=\[([^\]]*)\]', kinds).group(1).split(', ')) - {''}
                selected_kinds = set(re.search(r'selected=\[([^\]]*)\]', kinds).group(1).split(', ')) - {''}
                if checks['intrinsics']:
                    expect(queries > 0 and selected > 0, name + ': sampled-hot intrinsic policy changed no backend emission decisions: ' + intrinsics)
                    # The backend asks the policy only about the intrinsics that the shared rule accepts. The workload's
                    # hot roots also run the Base64 and CRC32 stub intrinsics, which must keep calling their stubs.
                    expect(INLINE_STRING_INTRINSICS & selected_kinds, name + ': no string intrinsic was emitted inline in a hot root: ' + kinds)
                    expect(selected_kinds <= INLINEABLE_INTRINSICS, name + ': the backend emitted intrinsics outside the shared rule inline: ' + kinds)
                    expect(queried_kinds <= INLINEABLE_INTRINSICS, name + ': the backend asked the policy about intrinsics outside the shared rule: ' + kinds)
                else:
                    expect(queries == 0 and selected == 0, name + ': disabled intrinsic policy was still consulted: ' + intrinsics)
            # The monitor profile was trained without receiver recording.
            if not checks.get('monitors'):
                virtual_invoke_lines = [line for line in build_log if 'virtual invokes:' in line]
                expect(virtual_invoke_lines, name + ': build emitted no receiver-profile summary')
                virtual_invoke_hits = max(summary_int(line, r'(\d+) hits') for line in virtual_invoke_lines)
                virtual_invoke_shortened_hits = max(summary_int(line, r'\((\d+) via shortened context') for line in virtual_invoke_lines)
                virtual_invoke_summary = '; '.join(virtual_invoke_lines)
                if checks.get('receivers', True):
                    expect(virtual_invoke_hits > 0, name + ': no receiver profile was applied: ' + virtual_invoke_summary)
                else:
                    expect(virtual_invoke_hits == 0, name + ': receiver profile applied although consumption is disabled: ' + virtual_invoke_summary)
                receiver_fallback = checks.get('receiver_fallback')
                if receiver_fallback is True:
                    expect(virtual_invoke_shortened_hits > 0, name + ': the receiver context fallback never engaged: ' + virtual_invoke_summary)
                elif receiver_fallback is False:
                    expect(virtual_invoke_shortened_hits == 0, name + ': fallback disabled but shortened-context hits reported: ' + virtual_invoke_summary)
            if checks.get('monitors'):
                monitors = summary(build_log, 'monitor profiles:')
                expect(summary_int(monitors, r'observed types=(\d+)') >= 1, name + ': produced observed monitor types missing: ' + monitors)
                expect(summary_int(monitors, r'retained fields=(\d+)') > 0, name + ': no observed monitor field retained: ' + monitors)
                expect(summary_int(monitors, r'omitted fields=(\d+)') > 0, name + ': no unobserved monitor field omitted: ' + monitors)
                # The default report line, and the list behind -H:+PGOReportMonitorFields.
                report_line = summary(build_log, 'PGO: monitor fields: omitted for')
                expect(summary_int(report_line, r'omitted for (\d+) of') == summary_int(monitors, r'omitted fields=(\d+)'), name + ': report line and statistics disagree: ' + report_line)
                report_files = list(pathlib.Path(output_dir, 'reports').glob('pgo_monitor_fields_*.txt'))
                expect(len(report_files) == 1, name + ': expected one monitor field report, found ' + str(report_files))
                with open(report_files[0], encoding='utf-8') as fp:
                    omitted_part, kept_part = fp.read().split('Types that keep it because')
                # FallbackLock is locked only outside training and has no special status: it loses its field.
                # FallbackFailure is thrown only outside training, but the runtime locks every Throwable: it keeps its field.
                expect(main_class + '$FallbackLock' in omitted_part, name + ': FallbackLock not in the omitted list')
                expect(main_class + '$FallbackFailure' not in omitted_part, name + ': FallbackFailure lost its monitor field')
                expect(main_class + '$FallbackFailure' in kept_part, name + ': FallbackFailure not in the runtime-locked list')
            check_output(name, [image])
            effects_mode = checks.get('effects')
            if effects_mode:
                check_effects(effects_mode, name.replace('pgo-', ''), profile_a, *effect_counts)

        check_effects_between('duplication', 'no-duplication', 'profile-gated method duplication')
        check_effects_between('call-duplication', 'call-no-duplication', 'method duplication of a profile without stack samples')

        # 4. Builds that must fail with a user error, not with an internal error.
        def build_error(name, image_args, message):
            """Builds `name` with `image_args`, which must fail with a user error that contains `message`."""
            build_log = []
            exit_code = native_image(['-o', join(output_dir, name)] + image_args + (extra_image_args or []), out=lambda line: build_log.append(line.rstrip()),
                                     err=lambda line: build_log.append(line.rstrip()), nonZeroIsFatal=False, _return_exit_code=True)
            expect(exit_code != 0, name + ': the build succeeded')
            expect(any(line.startswith('Error: ') and message in line for line in build_log) and not any(line.startswith('Fatal error') for line in build_log),
                   name + ': the build did not fail with a user error that says "' + message + '":\n' + '\n'.join(build_log[-40:]))
            mx.log(name + ': the build fails with a user error: ' + message)

        # The parser accepts a method whose declaring type is not in the types table; the merge cannot name it. On a stack
        # sample, the sampling overlap of the merged inputs, which the merge reports before it merges, reads it first.
        bad_methods_profile = join(output_dir, 'bad-methods-table.iprof')
        bad_methods_data = json.loads(json.dumps(default_profile_data))
        undeclared_type = max(t['id'] for t in bad_methods_data['types']) + 1
        bad_method = max(m['id'] for m in bad_methods_data['methods']) + 1
        bad_methods_data['methods'].append({'id': bad_method, 'name': 'undeclared', 'signature': [undeclared_type, undeclared_type]})
        bad_methods_data['samplingProfiles'].append({'ctx': str(bad_method) + ':0', 'records': [1]})
        with open(bad_methods_profile, 'w', encoding='utf-8') as fp:
            json.dump(bad_methods_data, fp, separators=(',', ':'))
        build_error('pgo-bad-methods-table', ['-cp', output_dir, '--pgo=' + profile_a + ',' + bad_methods_profile, main_class],
                    'cannot be merged: ' + bad_methods_profile + ': Method table refers to undeclared type id ' + str(undeclared_type))
        build_error('libpgo-instrumented-layer', ['--pgo-instrument'] + svm_experimental_options(['-H:LayerCreate=libpgo-instrumented-layer.nil,module=java.base']),
                    '--pgo-instrument cannot be used to build a layered image')
        build_error('pgo-monitor-fields-without-profile', ['-cp', output_dir, '--pgo-monitor-fields', main_class], '--pgo-monitor-fields requires --pgo')
        # The tuning options reject values outside their range.
        for option, value in [('PGOHotInliningBonus', '-1'), ('PGOEscapeInlineMaxCodeSize', '-1'), ('PGOReceiverSpecializationMinProbability', '1.5')]:
            build_error('pgo-invalid-' + option, ['-cp', output_dir, '--pgo=' + profile_a] + svm_experimental_options(['-H:' + option + '=' + value]) + [main_class],
                        "Invalid option '-H:" + option + '=' + value + "'")


# The native tests of the recorders, which skip the checks that need recording in an image without --pgo-instrument.
PGO_RECORDER_NATIVE_TESTS = ['com.oracle.svm.core.pgo.RecorderTableNativeTest', 'com.oracle.svm.core.pgo.ProfileRecordingIsolateNativeTest',
                             'com.oracle.svm.core.pgo.ProfileSnapshotNativeTest', 'com.oracle.svm.core.pgo.StackSamplerNativeTest',
                             'com.oracle.svm.core.thread.RecurringCallbackTakeoverNativeTest']


def pgo_super_calls_task(extra_image_args=None):
    """
    Builds SuperCallProbe and InterfaceSuperCallProbe, whose super.run2(x) and I.super.run2(x) run
    on receivers of two subclasses that override run2, as --pgo-instrument images, trains each with
    receivers of one subclass only, and builds each again with its profile. That build specializes
    the super call for the trained subclass, and the other subclass must still run the method that
    the super call names: given receivers of both subclasses, the optimized image must print what
    the JDK prints.
    """
    test_dir = join(suite.dir, 'src', 'native-image-tests', 'pgo')
    output_dir = join(svmbuild_dir(), 'pgo-super-calls')
    if exists(output_dir):
        mx.rmtree(output_dir)
    mx_util.ensure_dir_exists(output_dir)
    probes = ['SuperCallProbe', 'InterfaceSuperCallProbe']
    mx.run([mx.get_jdk().javac, '-d', output_dir] + [join(test_dir, probe + '.java') for probe in probes])
    # One subclass only, and long enough for the loop to be a hot root in the stack samples.
    training = ['0', '3000000', '10']
    both_subclasses = ['1', '1000', '1']

    def output_lines(cmd):
        """The output lines of `cmd`."""
        lines = []
        mx.run(cmd, out=lambda line: lines.append(line.rstrip()))
        return lines

    with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
        for probe in probes:
            main_class = 'pgosupercalls.' + probe
            instrumented = join(output_dir, probe + '-instrumented')
            optimized = join(output_dir, probe + '-optimized')
            profile = join(output_dir, probe + '.iprof')
            native_image(['-cp', output_dir, '-o', instrumented, '--pgo-instrument', main_class] + (extra_image_args or []))
            mx.run([instrumented, '-XX:ProfilesDumpFile=' + profile] + training, out=lambda _: None)
            native_image(['-cp', output_dir, '-o', optimized, '--pgo=' + profile, main_class] + (extra_image_args or []))
            expected = output_lines([mx.get_jdk().java, '-cp', output_dir, main_class] + both_subclasses)
            actual = output_lines([optimized] + both_subclasses)
            if actual != expected:
                mx.abort('PGO super call check failed: ' + probe + ' built with its profile prints ' + str(actual) + ', the JDK prints ' + str(expected))
            mx.log(probe + ': the image built with its profile prints what the JDK prints')


def pgo_native_unittests_task(extra_image_args=None):
    """
    Runs the native unit test corpus three times: as a plain image, as a --pgo-instrument image
    (which also trains), and as an image optimized with the profile of that training run. PGO must
    not change which tests pass: the instrumented and the optimized image may fail only tests the
    plain image fails too. Then runs the recorder native tests (RecorderTableNativeTest,
    ProfileRecordingIsolateNativeTest, ProfileSnapshotNativeTest, StackSamplerNativeTest and
    RecurringCallbackTakeoverNativeTest) the same three ways,
    with a safepoint promptness limit; they must pass in all three images.
    """
    output_dir = join(svmbuild_dir(), 'pgo-native-unittests')
    if exists(output_dir):
        mx.rmtree(output_dir)
    mx_util.ensure_dir_exists(output_dir)
    profile = join(output_dir, 'tests.iprof')

    def run_corpus(name, build_args, run_args, selectors=None):
        """
        Runs the native unit tests chosen by `selectors` (all when None) in an image built with
        `build_args` and run with `run_args`, and returns the Class#method names of the failing
        tests. `name` labels the run in messages. Aborts when no tests ran, when the failures
        cannot all be named, or when the run failed without failing tests. Tests with custom
        @NativeImageBuildArgs are left out, because each set of those arguments builds one more image.
        """
        lines = []
        # One --build-args group: native-unittest keeps only the last one, which would drop the PGO option.
        all_build_args = build_args + (extra_image_args or [])
        cmd = ['native-unittest', '--exclude-custom'] + (selectors or []) + (['--build-args'] + all_build_args if all_build_args else []) + (['--run-args'] + run_args if run_args else [])
        exit_code = mx.run_mx(cmd, suite=suite, nonZeroIsFatal=False, out=lambda line: lines.append(line.rstrip()), err=lambda line: lines.append(line.rstrip()))
        summaries = []
        for line in lines:
            failed_summary = re.match(r'Tests run: (\d+),\s+Failures: (\d+)', line)
            passed_summary = re.match(r'OK \((\d+) tests?\)', line)
            if failed_summary:
                summaries.append((int(failed_summary.group(1)), int(failed_summary.group(2))))
            elif passed_summary:
                summaries.append((int(passed_summary.group(1)), 0))
        if not summaries:
            mx.abort(name + ': the native unit tests did not run:\n' + '\n'.join(lines[-60:]))
        failure_identities = [m.group(1) for m in (re.match(r'\d+\) ([\w.$]+#[\w$]+)', line) for line in lines) if m]
        reported_failures = sum(failures for _, failures in summaries)
        if len(failure_identities) != reported_failures:
            mx.abort(name + ': parsed ' + str(len(failure_identities)) + ' Class#method identities for ' + str(reported_failures) +
                     ' reported failures; refusing a partial failure set:\n' + '\n'.join(lines[-80:]))
        failed = set(failure_identities)
        if exit_code != 0 and reported_failures == 0:
            mx.abort(name + ': native unit tests exited nonzero without reporting test failures:\n' + '\n'.join(lines[-60:]))
        tests_run = sum(tests for tests, _ in summaries)
        mx.log(name + ': ' + str(tests_run) + ' tests run, ' + str(reported_failures) + ' failing tests' + (': ' + ', '.join(sorted(failed)) if failed else ''))
        return failed

    plain = run_corpus('plain image', [], [])
    instrumented = run_corpus('instrumented image', ['--pgo-instrument'], ['-XX:ProfilesDumpFile=' + profile])
    if not exists(profile):
        mx.abort('the instrumented test image wrote no profile to ' + profile)
    optimized = run_corpus('optimized image', ['--pgo=' + profile], [])

    regressions = instrumented - plain
    if regressions:
        mx.abort('tests that pass in the plain image fail in the instrumented image: ' + ', '.join(sorted(regressions)))
    regressions = optimized - plain
    if regressions:
        mx.abort('tests that pass in the plain image fail in the profile-optimized image: ' + ', '.join(sorted(regressions)))
    fixed = plain - optimized
    if fixed:
        mx.log('note: tests failing in the plain image but passing with the profile: ' + ', '.join(sorted(fixed)))

    recorder_selector = PGO_RECORDER_NATIVE_TESTS
    recorder_profile = join(output_dir, 'recorder-tables.iprof')
    # A snapshot that holds a lock across a safepoint hangs the image; a safepoint that takes more than a minute fails the run instead.
    promptness = ['-XX:SafepointPromptnessFailureNanos=60000000000']
    recorder_plain = run_corpus('recorder tables plain image', [], promptness, recorder_selector)
    recorder_instrumented = run_corpus('recorder tables instrumented image', ['--pgo-instrument'], promptness + ['-XX:ProfilesDumpFile=' + recorder_profile], recorder_selector)
    if not exists(recorder_profile):
        mx.abort('the instrumented recorder-table image wrote no profile to ' + recorder_profile)
    recorder_optimized = run_corpus('recorder tables optimized image', ['--pgo=' + recorder_profile], promptness, recorder_selector)
    if recorder_plain or recorder_instrumented or recorder_optimized:
        mx.abort('recorder native tests must pass in plain, instrumented, and optimized images')


def pgo_recorder_native_tests_task(native_image, extra_build_args=None):
    """
    Runs the recorder native tests in a --pgo-instrument image, where every thread has its recorder
    tables and the stack sampler runs: RecorderTableNativeTest, ProfileRecordingIsolateNativeTest,
    ProfileSnapshotNativeTest, StackSamplerNativeTest and RecurringCallbackTakeoverNativeTest. A snapshot that holds a lock
    across a safepoint hangs
    the image, so a safepoint that takes more than a minute fails the run instead.
    """
    _native_unittest(native_image, PGO_RECORDER_NATIVE_TESTS + ['--build-args', '--pgo-instrument'] + (extra_build_args or []) +
                     ['--run-args', '-XX:SafepointPromptnessFailureNanos=60000000000', '--verbose'])
    # With sampling off, no thread, the main thread included, may allocate a sample table.
    _native_unittest(native_image, ['com.oracle.svm.core.pgo.StackSamplerOffNativeTest', '--build-args', '--pgo-instrument'] + (extra_build_args or []) +
                     ['--run-args', '-XX:PGOSamplingIntervalMillis=0', '--verbose'])


def pgo_profile_counts_task(extra_image_args=None):
    """
    Builds ProfileCountsWorkload as a --pgo-instrument image, runs it once and checks that the
    profile holds exactly what the program counted itself: both outcomes of a branch, of a loop
    condition and of a branch that only a second thread runs, every successor of a switch, two
    call edges, the receiver types of an interface call for each calling context, and the types of
    the locked objects. It checks that the types and methods tables spell the signature of every
    workload method as its bytecode does, and that the stack samples show the sampled call chain,
    with the right call sites, on both threads, and a spin in a loop over an int range, whose
    safepoint polls a sampling image keeps. It also checks what the profile must not hold: entries
    in the collector other than on the System.gc path, where at most one event per full collection
    is allowed, a stack sample inside ProfileDumper, or a profiled type of com.oracle.svm.core.pgo,
    which only the dump puts into JDK collections.

    It then does the same for SmallMainWorkload, whose main is so small that Native Image inlines it
    into its caller in JavaMainWrapper, which is Native Image code: the profile must hold the
    branches and the call of main, and the entries of the callee, which is a compilation root.

    The workload's own ProfileCountsWorkload.Bytecode reads its class file and tells the check the
    descriptor and the calls of each method and which counter the code at each successor of a branch
    or switch updates, so the check does not depend on how javac lays out the code. The stack samples
    of a spin depend on how much time the machine gives it, so a run with too few is repeated, up to
    three runs; the other counts are exact.
    """
    test_dir = join(suite.dir, 'src', 'native-image-tests', 'pgo')
    output_dir = join(svmbuild_dir(), 'pgo-profile-counts')
    if exists(output_dir):
        mx.rmtree(output_dir)
    mx_util.ensure_dir_exists(output_dir)
    mx.run([mx.get_jdk().javac, '-d', output_dir, join(test_dir, 'ProfileCountsWorkload.java'), join(test_dir, 'SmallMainWorkload.java')])
    workload = 'pgocounts.ProfileCountsWorkload'
    image = join(output_dir, 'profile-counts')
    profile_path = join(output_dir, 'profile-counts.iprof')
    small_main = 'pgocounts.SmallMainWorkload'
    small_main_image = join(output_dir, 'small-main')
    small_main_profile_path = join(output_dir, 'small-main.iprof')

    def fail(message):
        mx.abort('PGO profile counts check failed: ' + message)

    # The workload's methods as its class file has them: each descriptor, the bcis of the calls to each method of the same class,
    # and, by the bci of each branch and switch, the counter that the code at each of its successors updates first.
    bytecode = {}
    successor_counters = {}

    def bytecode_line(line):
        parts = line.split()
        if not parts:
            return
        if parts[0] == 'method':
            bytecode[parts[1]] = {'descriptor': parts[2], 'calls': {}}
        elif parts[0] == 'call':
            bytecode[parts[1]]['calls'].setdefault(parts[2], []).append(int(parts[3]))
        elif parts[0] == 'successor':
            successor_counters.setdefault(parts[1], {}).setdefault(int(parts[2]), {})[int(parts[3])] = parts[4]
    mx.run([mx.get_jdk().java, '-cp', output_dir, workload + '$Bytecode'], out=bytecode_line)

    def small_main_successor_line(line, result):
        parts = line.split()
        if parts and parts[0] == 'successor':
            result.setdefault(parts[1], {}).setdefault(int(parts[2]), {})[int(parts[3])] = parts[4]

    with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
        native_image(['-cp', output_dir, '-o', image, '--pgo-instrument', workload] + (extra_image_args or []))
        # Never inlining the callee and the printing keeps main small, and makes the callee a compilation root.
        native_image(['-cp', output_dir, '-o', small_main_image, '--pgo-instrument'] +
                     svm_experimental_options(['-H:NeverInline=' + small_main + '.work,' + small_main + '.report']) + [small_main] + (extra_image_args or []))

    def samples_in_spins(profile):
        """The stack samples of each spin by name, whatever their callers: in sampleLeaf under main and under threadWork, and in spinIntLoop."""
        type_names = {t['id']: t['name'] for t in profile['types']}
        names = {m['id']: m['name'] for m in profile['methods'] if type_names.get(m['signature'][0]) == workload}
        samples = {'main': 0, 'threadWork': 0, 'spinIntLoop': 0}
        for entry in profile.get('samplingProfiles', []):
            frame_names = [names.get(int(frame.split(':')[0])) for frame in entry['ctx'].split('<')]
            if 'spinIntLoop' in frame_names:
                samples['spinIntLoop'] += entry['records'][0]
            elif 'sampleLeaf' in frame_names:
                samples['threadWork' if 'threadWork' in frame_names else 'main'] += entry['records'][0]
        return samples

    # One sample a millisecond would give each spin spinMillis samples, but a busy machine runs a spin for less time than that.
    # Two samples are enough: a spin in a loop without safepoint polls gets at most one, at the first poll after the loop.
    # A run whose spins have fewer is repeated, up to three runs, and the checks below read the profile of the last run.
    minimum = 2
    runs = 3
    for run in range(1, runs + 1):
        lines = []
        # Sampling every millisecond gives the spin many samples, and makes a dump that samples itself show up.
        mx.run([image, '-XX:ProfilesDumpFile=' + profile_path, '-XX:PGOSamplingIntervalMillis=1'], out=lines.append)
        counted = {parts[1]: int(parts[2]) for parts in (line.split() for line in lines) if len(parts) == 3 and parts[0] == 'count'}
        with open(profile_path, encoding='utf-8') as fp:
            profile = json.load(fp)
        spins = samples_in_spins(profile)
        if min(spins.values()) >= minimum:
            break
        mx.log('pgo profile counts: run ' + str(run) + ' of ' + str(runs) + ' has fewer than ' + str(minimum) + ' stack samples in a spin: ' + str(spins))

    def expect(what, found, expected):
        if found != expected:
            fail(what + ': the profile has ' + str(found) + ', the program counted ' + str(expected))
        mx.log('pgo profile counts: ' + what + ': ' + str(found))

    types = {t['id']: t['name'] for t in profile['types']}
    if len(types) != len(profile['types']) or len(set(types.values())) != len(types):
        fail('the types table repeats an id or a name')
    monitor_records = [record for entry in profile.get('monitorProfiles', []) for record in entry['records']]
    used_type_ids = {type_id for m in profile['methods'] for type_id in m['signature']}
    used_type_ids.update(type_id for entry in profile['virtualInvokeProfiles'] for type_id in entry['records'][0::2])
    used_type_ids.update(monitor_records[0::2])
    expect('type ids missing from the types table', sorted(used_type_ids - set(types)), [])
    methods = {m['id']: (types[m['signature'][0]], m['name']) for m in profile['methods']}
    if len(methods) != len(profile['methods']):
        fail('the methods table repeats an id')

    primitive_names = {'Z': 'boolean', 'B': 'byte', 'C': 'char', 'S': 'short', 'I': 'int', 'J': 'long', 'F': 'float', 'D': 'double', 'V': 'void'}

    def descriptor_types(descriptor):
        """The return type, then the parameter types, of a method descriptor, named as the types table names them."""
        def split(part):
            tokens = []
            index = 0
            while index < len(part):
                start = index
                while part[index] == '[':
                    index += 1
                index = part.index(';', index) + 1 if part[index] == 'L' else index + 1
                tokens.append(part[start:index])
            return tokens

        def name(token):
            if token.startswith('['):
                return token.replace('/', '.')
            return token[1:-1].replace('/', '.') if token.startswith('L') else primitive_names[token]
        parameters, result = descriptor[1:].split(')')
        return [name(token) for token in split(result) + split(parameters)]

    signatures = {m['name']: [types[type_id] for type_id in m['signature']] for m in profile['methods'] if types[m['signature'][0]] == workload}
    expect('signatures of the workload methods in the methods table', signatures,
           {name: [workload] + descriptor_types(bytecode[name]['descriptor']) for name in signatures if name in bytecode})

    def frames(entry):
        """The calling context of a profile entry, innermost frame first, as ((type, method), bci) pairs."""
        result = []
        for frame in entry['ctx'].split('<'):
            method_id, bci = frame.split(':')
            result.append((methods[int(method_id)], int(bci)))
        return result

    def readable(context):
        return ' <- '.join(type_name.rsplit('.', 1)[-1] + '.' + name + ':' + str(bci) for (type_name, name), bci in context)

    def workload_method(name):
        return (workload, name)

    def only_conditional(name):
        """The one branch or switch of a workload method: its bci, and the count of each successor bci summed over all calling contexts."""
        sites = {}
        for entry in profile['conditionalProfiles']:
            (method, bci) = frames(entry)[0]
            if method == workload_method(name):
                successors = sites.setdefault(bci, {})
                records = entry['records']
                for i in range(0, len(records), 3):
                    successors[records[i]] = successors.get(records[i], 0) + records[i + 2]
        if len(sites) != 1:
            fail(name + ' must have one profiled branch or switch, the profile has ' + str(sites))
        return next(iter(sites.items()))

    def counts_by_counter(name):
        """The counts of the one branch or switch of a workload method, by the counter that the code at each successor updates first."""
        bci, successors = only_conditional(name)
        counters = successor_counters.get(name, {}).get(bci, {})
        if set(successors) != set(counters) or len(set(counters.values())) != len(counters):
            fail(name + ': the profile has successors ' + str(successors) + ' at bci ' + str(bci) + ', the bytecode has ' + str(successor_counters.get(name)))
        return {counters[successor]: count for successor, count in successors.items()}

    def counted_runs(*counters):
        return {counter: counted[counter] for counter in counters}

    expect('branch, then and else', counts_by_counter('branch'), counted_runs('thenRuns', 'elseRuns'))
    expect('branch on the second thread, then and else', counts_by_counter('threadBranch'), counted_runs('threadThenRuns', 'threadElseRuns'))
    # The exit of the loop updates no counter: it leaves the method, once per call.
    expect('loop condition, body and exit', counts_by_counter('loop'), {**counted_runs('loopBodyRuns'), '-': counted['loopCalls']})
    expect('switch successors', counts_by_counter('choose'), counted_runs('case0Runs', 'case1Runs', 'case2Runs', 'defaultRuns'))

    calls = {}
    for entry in profile['callCountProfiles']:
        context = frames(entry)
        if len(context) >= 2 and context[0] == (workload_method('callee'), 0) and context[1][0] == workload_method('caller'):
            calls[context[1][1]] = calls.get(context[1][1], 0) + entry['records'][0]
    expect('calls of callee from its two call sites', [calls[bci] for bci in sorted(calls)], [counted['firstSiteCalls'], counted['secondSiteCalls']])

    # Where countSides is inlined, its receiver profile names the caller; where it is not, it holds the receivers of every such caller.
    expected_receivers = {
        'sidesOfFirstCaller': {workload + '$Circle': counted['firstCallerCircles'], workload + '$Square': counted['firstCallerSquares']},
        'sidesOfSecondCaller': {workload + '$Circle': counted['secondCallerCircles'], workload + '$Square': counted['secondCallerSquares'],
                                workload + '$Triangle': counted['secondCallerTriangles']},
    }
    receivers = {}
    for entry in profile['virtualInvokeProfiles']:
        context = frames(entry)
        if context[0][0] == workload_method('countSides'):
            caller = context[1][0][1] if len(context) > 1 and context[1][0][0] == workload else None
            if caller is not None and caller not in expected_receivers:
                fail('the receiver profile of countSides has an unknown caller: ' + readable(context))
            counts = receivers.setdefault(caller, {})
            records = entry['records']
            for i in range(0, len(records), 2):
                counts[types[records[i]]] = counts.get(types[records[i]], 0) + records[i + 1]
    for caller, expected in expected_receivers.items():
        if caller in receivers:
            expect('receiver types of countSides inlined into ' + caller, receivers[caller], expected)
    not_inlined = {}
    for caller, expected in expected_receivers.items():
        if caller not in receivers:
            for type_name, count in expected.items():
                not_inlined[type_name] = not_inlined.get(type_name, 0) + count
    expect('receiver types of countSides where it was not inlined', receivers.get(None, {}), not_inlined)

    locked = {types[monitor_records[i]]: monitor_records[i + 1] for i in range(0, len(monitor_records), 2)}
    expect('locked-object types', {name: count for name, count in locked.items() if name.startswith(workload)},
           {workload + '$FirstLock': counted['firstLocks'], workload + '$SecondLock': counted['secondLocks']})

    def calls_to(method, target):
        bcis = bytecode.get(method, {}).get('calls', {}).get(target, [])
        if len(bcis) != 1:
            fail(method + ' must call ' + target + ' once, its bytecode calls it at ' + str(bcis))
        return bcis[0]

    # Every sample in sampleLeaf must show its callers at their call sites: sampleMiddle, sampleOuter, then main or threadWork.
    chain = [(workload_method('sampleMiddle'), calls_to('sampleMiddle', 'sampleLeaf')), (workload_method('sampleOuter'), calls_to('sampleOuter', 'sampleMiddle'))]
    roots = {name: (workload_method(name), calls_to(name, 'sampleOuter')) for name in ('main', 'threadWork')}
    spin_samples = dict.fromkeys(roots, 0)
    for entry in profile.get('samplingProfiles', []):
        context = frames(entry)
        leaf = next((index for index, (method, _) in enumerate(context) if method == workload_method('sampleLeaf')), None)
        if leaf is None:
            continue
        root = next((name for name, frame in roots.items() if context[leaf + 3:leaf + 4] == [frame]), None)
        if context[leaf + 1:leaf + 3] != chain or root is None:
            fail('a stack sample in sampleLeaf has the wrong callers: ' + readable(context))
        spin_samples[root] += entry['records'][0]
    if any(samples < minimum for samples in spin_samples.values()):
        fail('the spin has ' + str(spin_samples) + ' stack samples with its full call chain, fewer than ' + str(minimum) + ' on a thread')
    mx.log('pgo profile counts: stack samples of the spin with its full call chain: ' + str(spin_samples))

    # A sampling image keeps the safepoint polls of loops over an int range, so the spin in spinIntLoop is sampled there.
    int_loop_caller = (workload_method('main'), calls_to('main', 'spinIntLoop'))
    int_loop_samples = 0
    for entry in profile.get('samplingProfiles', []):
        context = frames(entry)
        frame = next((index for index, (method, _) in enumerate(context) if method == workload_method('spinIntLoop')), None)
        if frame is None:
            continue
        if context[frame + 1:frame + 2] != [int_loop_caller]:
            fail('a stack sample in spinIntLoop has the wrong caller: ' + readable(context))
        int_loop_samples += entry['records'][0]
    if int_loop_samples < minimum:
        fail('the spin in an int-range loop has ' + str(int_loop_samples) + ' stack samples, fewer than ' + str(minimum))
    mx.log('pgo profile counts: stack samples of the spin in an int-range loop: ' + str(int_loop_samples))

    # A collection runs in Native Image code, which is not instrumented. Its frames may show up only where the program
    # calls the collector (System.gc, with the collector's entry inlined), at most once per collection.
    collector = 'com.oracle.svm.core.genscavenge.'
    system_gc = (('java.lang.System', 'gc'), ('java.lang.Runtime', 'gc'))
    collector_entries = []
    for section, events in (('conditionalProfiles', lambda records: sum(records[2::3])), ('callCountProfiles', lambda records: records[0]),
                            ('virtualInvokeProfiles', lambda records: sum(records[1::2]))):
        for entry in profile.get(section, []):
            context = frames(entry)
            if any(method[0].startswith(collector) for method, _ in context):
                collector_entries.append((section, readable(context), events(entry['records']), any(method in system_gc for method, _ in context)))
    expect('entries in the collector after ' + str(counted['collections']) + ' full collections, other than once per System.gc call',
           [entry for entry in collector_entries if not entry[3] or entry[2] > counted['collections']], [])
    mx.log('pgo profile counts: entries on the System.gc path into the collector: ' + str([entry[:3] for entry in collector_entries]))

    profiled_types = set(locked)
    for entry in profile['virtualInvokeProfiles']:
        profiled_types.update(types[type_id] for type_id in entry['records'][0::2])
    expect('profiled types of the profiler itself', sorted(name for name in profiled_types if name.startswith('com.oracle.svm.core.pgo.')), [])
    dumper = 'com.oracle.svm.core.pgo.ProfileDumper'
    expect('stack samples inside the dump', [readable(frames(entry)) for entry in profile.get('samplingProfiles', []) if any(method[0] == dumper for method, _ in frames(entry))], [])

    small_main_lines = []
    mx.run([small_main_image, '-XX:ProfilesDumpFile=' + small_main_profile_path], out=lambda line: small_main_lines.append(line.rstrip()))
    small_main_counted = {parts[1]: int(parts[2]) for parts in (line.split() for line in small_main_lines) if len(parts) == 3 and parts[0] == 'count'}
    with open(small_main_profile_path, encoding='utf-8') as fp:
        small_main_profile = json.load(fp)
    small_main_types = {t['id']: t['name'] for t in small_main_profile['types']}
    small_main_methods = {m['id']: (small_main_types[m['signature'][0]], m['name']) for m in small_main_profile['methods']}

    def small_main_frames(entry):
        """Like frames, for an entry of the profile of SmallMainWorkload."""
        return [(small_main_methods[int(method_id)], int(bci)) for method_id, bci in (frame.split(':') for frame in entry['ctx'].split('<'))]

    main = (small_main, 'main')
    main_sites = {}
    main_callers = set()
    for entry in small_main_profile['conditionalProfiles']:
        context = small_main_frames(entry)
        if context[0][0] == main:
            successors = main_sites.setdefault(context[0][1], {})
            records = entry['records']
            for i in range(0, len(records), 3):
                successors[records[i]] = successors.get(records[i], 0) + records[i + 2]
            main_callers.update(type_name for (type_name, _), _ in context[1:])
    if not main_sites:
        fail('the profile holds no branch of the main of ' + small_main + ', so main was not instrumented')
    # The check covers instrumentation under a runtime root only if main was inlined into Native Image code.
    if not any(type_name.startswith('com.oracle.svm.') for type_name in main_callers):
        fail('the main of ' + small_main + ' was not inlined into Native Image code, so its check does not cover the instrumentation of code that a '
             'Native Image compilation root inlines; its callers in the profile are ' + str(sorted(main_callers)))
    # The class file of SmallMainWorkload tells which counter the code at each successor of a branch updates first, so the check does not depend on
    # how javac lays out the code. The loop body starts with a branch and updates no counter first (-), and the exit of the loop calls report, once.
    small_main_successors = {}
    mx.run([mx.get_jdk().java, '-cp', output_dir, workload + '$Bytecode', 'SmallMainWorkload'], out=lambda line: small_main_successor_line(line, small_main_successors))
    small_main_counts = []
    for bci, successors in sorted(main_sites.items()):
        counters = small_main_successors.get('main', {}).get(bci, {})
        if set(successors) != set(counters) or len(set(counters.values())) != len(counters):
            fail('main of ' + small_main + ': the profile has successors ' + str(successors) + ' at bci ' + str(bci) + ', the bytecode has ' + str(counters))
        small_main_counts.append({counters[successor]: count for successor, count in successors.items()})
    expect('loop condition and branch of the small main inlined into Native Image code, by the counter that each successor updates',
           sorted(small_main_counts, key=sorted),
           sorted([{'-': small_main_counted['loopTrips'], 'call:report': 1}, {'thenRuns': small_main_counted['thenRuns'], 'elseRuns': small_main_counted['elseRuns']}],
                  key=sorted))
    work = ((small_main, 'work'), 0)
    work_contexts = [(small_main_frames(entry), entry['records'][0]) for entry in small_main_profile['callCountProfiles']]
    expect('calls of work from the small main inlined into Native Image code', sum(count for context, count in work_contexts if len(context) >= 2 and context[0] == work and
                                                                                    context[1][0] == main), small_main_counted['workCalls'])
    # A one-frame context counts the entries of a compilation root.
    expect('entries of work, a compilation root', sum(count for context, count in work_contexts if context == [work]), small_main_counted['workCalls'])


def pgo_recurring_callbacks_task(extra_image_args=None):
    """
    Checks that a --pgo-instrument image supports recurring callbacks only if it samples stacks: the
    sampler is their only user in such an image, and supporting them makes every safepoint poll
    update a counter. With -H:-PGOSampleStacks, Threading.registerRecurringCallback must fail.
    """
    test_dir = join(suite.dir, 'src', 'native-image-tests', 'pgo')
    output_dir = join(svmbuild_dir(), 'pgo-recurring-callbacks')
    if exists(output_dir):
        mx.rmtree(output_dir)
    mx_util.ensure_dir_exists(output_dir)
    mx.run([mx.get_jdk().javac, '-cp', mx.classpath(['sdk:NATIVEIMAGE'], unique=True), '-d', output_dir, join(test_dir, 'RecurringCallbackWorkload.java')])
    expected = {'sampling': 'supported', 'without-sampling': 'unsupported'}
    sampling_args = {'sampling': [], 'without-sampling': svm_experimental_options(['-H:-PGOSampleStacks'])}
    with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
        for name, args in sampling_args.items():
            native_image(['-cp', output_dir, '-o', join(output_dir, name), '--pgo-instrument'] + args + ['pgoworkload.RecurringCallbackWorkload'] + (extra_image_args or []))
    for name in sampling_args:
        lines = []
        # The workload fails on its own, with a nonzero exit code, when the image does not behave as expected[name] says.
        mx.run([join(output_dir, name), '-XX:ProfilesDumpFile=' + join(output_dir, name + '.iprof'), expected[name]], out=lambda line, lines=lines: lines.append(line.rstrip()))
        if lines != ['recurring callbacks: ' + expected[name]]:
            mx.abort('PGO recurring callbacks check failed: the instrumented image ' + name + ' printed ' + str(lines) + ', expected recurring callbacks ' + expected[name])


def pgo_dump_file_task(extra_image_args=None):
    """
    Checks where a --pgo-instrument image writes its profile. Without -XX:ProfilesDumpFile it writes
    default.iprof in the working directory, through a temporary file that it moves over the target.
    Four processes that run at the same time in one directory must keep four profiles: one in
    default.iprof and one in default-<pid>.iprof for each of the others, which each print where they
    wrote. A default.iprof of an earlier run is replaced; one newer than the process is kept, and the
    profile goes to default-<pid>.iprof. A %p in -XX:ProfilesDumpFile is still the process id.
    """
    import subprocess
    import time
    test_dir = join(suite.dir, 'src', 'native-image-tests', 'pgo')
    output_dir = join(svmbuild_dir(), 'pgo-dump-file')
    if exists(output_dir):
        mx.rmtree(output_dir)
    mx_util.ensure_dir_exists(output_dir)
    mx.run([mx.get_jdk().javac, '-d', output_dir, join(test_dir, 'DumpFileWorkload.java')])
    image = join(output_dir, 'dump-file')
    with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
        native_image(['-cp', output_dir, '-o', image, '--pgo-instrument', 'pgoworkload.DumpFileWorkload'] + (extra_image_args or []))
    processes_at_once = 4
    moved = 'wrote the profile to'

    def fail(message):
        mx.abort('PGO dump file check failed: ' + message)

    def run_directory(name):
        directory = join(output_dir, name)
        mx_util.ensure_dir_exists(directory)
        return directory

    def start(directory, index, options=None):
        return subprocess.Popen([image] + (options or []) + [join(directory, 'started-' + str(index)), join(directory, 'go')], cwd=directory,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)

    def finish(processes):
        """Waits for the processes and returns their process ids and outputs."""
        results = []
        for process in processes:
            output, _ = process.communicate(timeout=600)
            pid = re.search(r'^pid (\d+)$', output, re.MULTILINE)
            if process.returncode != 0 or not pid:
                fail('a workload process failed with exit code ' + str(process.returncode) + ':\n' + output)
            results.append((pid.group(1), output))
        return results

    def run_one(directory, options=None):
        with open(join(directory, 'go'), 'w', encoding='utf-8'):
            pass
        return finish([start(directory, 0, options)])[0]

    def profiles(directory):
        return sorted(name for name in os.listdir(directory) if name.endswith('.iprof'))

    def is_profile(path):
        with open(path, encoding='utf-8') as fp:
            return 'version' in json.load(fp)

    def set_modification_time(path, seconds_from_now):
        when = time.time() + seconds_from_now
        os.utime(path, (when, when))

    # Processes that run at the same time keep one profile each.
    concurrent = run_directory('concurrent')
    processes = [start(concurrent, index) for index in range(processes_at_once)]
    deadline = time.time() + 600
    while sum(exists(join(concurrent, 'started-' + str(index))) for index in range(processes_at_once)) < processes_at_once:
        if time.time() > deadline or any(process.poll() is not None for process in processes):
            fail('the workload processes did not all start')
        time.sleep(0.01)
    with open(join(concurrent, 'go'), 'w', encoding='utf-8'):
        pass
    results = finish(processes)
    moved_pids = sorted(pid for pid, output in results if moved in output)
    if len(moved_pids) != processes_at_once - 1:
        fail(str(len(moved_pids)) + ' of ' + str(processes_at_once) + ' processes that dumped at the same time said that they wrote to another file, not ' +
             str(processes_at_once - 1) + ':\n' + '\n'.join(output for _, output in results))
    expected = sorted(['default.iprof'] + ['default-' + pid + '.iprof' for pid in moved_pids])
    if profiles(concurrent) != expected:
        fail('processes that dumped at the same time left ' + str(profiles(concurrent)) + ', not ' + str(expected))
    for name in expected:
        if not is_profile(join(concurrent, name)):
            fail(name + ' is not a complete profile')
    if [name for name in os.listdir(concurrent) if name.endswith('.tmp')]:
        fail('temporary files left: ' + str(os.listdir(concurrent)))

    # The profile of an earlier run is replaced.
    earlier = run_directory('earlier-run')
    with open(join(earlier, 'default.iprof'), 'w', encoding='utf-8') as fp:
        fp.write('{}')
    set_modification_time(join(earlier, 'default.iprof'), -3600)
    _, output = run_one(earlier)
    if profiles(earlier) != ['default.iprof'] or not is_profile(join(earlier, 'default.iprof')) or moved in output:
        fail('the profile of an earlier run was not replaced: ' + str(profiles(earlier)) + '\n' + output)

    # A profile newer than the process is kept.
    newer = run_directory('newer')
    with open(join(newer, 'default.iprof'), 'w', encoding='utf-8') as fp:
        fp.write('newer')
    set_modification_time(join(newer, 'default.iprof'), 3600)
    pid, output = run_one(newer)
    with open(join(newer, 'default.iprof'), encoding='utf-8') as fp:
        kept = fp.read()
    if kept != 'newer' or profiles(newer) != sorted(['default.iprof', 'default-' + pid + '.iprof']) or moved not in output:
        fail('a profile newer than the process was not kept: ' + str(profiles(newer)) + '\n' + output)

    # %p is the process id.
    pattern = run_directory('pattern')
    pid, _ = run_one(pattern, ['-XX:ProfilesDumpFile=%p.iprof'])
    if profiles(pattern) != [pid + '.iprof']:
        fail('-XX:ProfilesDumpFile=%p.iprof wrote ' + str(profiles(pattern)) + ', not ' + pid + '.iprof')


def runtime_assertions_test_task(extra_image_args=None):
    test_dir = join(suite.dir, 'src', 'native-image-tests', 'runtime-assertions')
    output_dir = join(svmbuild_dir(), 'runtime-assertions-test')
    if exists(output_dir):
        mx.rmtree(output_dir)
    mx_util.ensure_dir_exists(output_dir)

    sources = [
        join(test_dir, 'RuntimeAssertions.java'),
        join(test_dir, 'RuntimeLoadedAssertions.java'),
    ]
    mx.run([mx.get_jdk().javac, '-d', output_dir] + sources)

    test_class = 'runtimeassertions.RuntimeAssertions'
    with native_image_context(IMAGE_ASSERTION_FLAGS) as native_image:
        def build_assertion_image(name, assertion_args, image_options, main_class=test_class, classpath=output_dir, output_root=output_dir):
            build_args = []
            if classpath is not None:
                build_args += ['-cp', classpath]
            build_args += assertion_args + [
                '-o', join(output_root, name),
            ] + svm_experimental_options(image_options)
            if main_class is not None:
                build_args.append(main_class)
            if extra_image_args is not None:
                build_args += extra_image_args
            return native_image(build_args)

        assertion_image = build_assertion_image('runtime-assertions', [
            '-ea',
            '-esa',
        ], [
            '-H:+StrictRuntimeJavaOptions',
        ])

        # Each execution starts with fresh runtime assertion directives.
        test_cases = [
            [],
            ['-ea'],
            ['-ea', '-da'],
            ['-ea:runtimeassertions.ClassEnabled'],
            ['-ea:runtimeassertions...', '-da:runtimeassertions.ClassDisabled'],
            ['-ea', '-da:runtimeassertions...', '-ea:runtimeassertions.ClassEnabled'],
            ['-esa'],
            ['-esa', '-dsa'],
            ['-enableassertions:runtimeassertions.ClassEnabled', '-enablesystemassertions'],
            ['-enableassertions', '-disableassertions', '-enablesystemassertions', '-disablesystemassertions'],
        ]
        for runtime_args in test_cases:
            scenario = " ".join(runtime_args)
            mx.run([assertion_image] + runtime_args + ['--', scenario])

        legacy_assertion_image = build_assertion_image('runtime-assertions-legacy', [
            '-ea',
        ], [
            '-H:-StrictRuntimeJavaOptions',
        ])
        mx.run([legacy_assertion_image, 'legacy-build-time-status'])

        runtime_loaded_excluded_image = build_assertion_image('runtime-assertions-runtime-loaded-excluded', [
            '-ea',
        ], [
            '-H:IncludeResources=runtimeassertions/RuntimeLoadedAssertions.class',
            '-H:+StrictRuntimeJavaOptions',
            '-H:+RuntimeClassLoading',
        ])
        # Runtime-loaded classes must remain controlled by runtime directives even when image assertion code is excluded.
        runtime_loaded_test_cases = [
            ([], False),
            (['-ea'], True),
            (['-ea:runtimeassertions...'], True),
            (['-ea', '-da:runtimeassertions...'], False),
            (['-ea:runtimeassertions...', '-da:runtimeassertions.RuntimeLoadedAssertions'], False),
        ]
        for runtime_args, expected in runtime_loaded_test_cases:
            scenario = 'runtime-loaded:' + str(expected).lower()
            mx.run([runtime_loaded_excluded_image] + runtime_args + ['--', scenario])

        default_assertion_image = build_assertion_image('runtime-assertions-default', [], ['-H:-StrictRuntimeJavaOptions'])
        mx.run([default_assertion_image, 'code-excluded'])


@mx.command(suite.name, 'runtime-assertionstest', 'Builds and tests runtime assertion options in a native image.')
def runtime_assertionstest(args):
    runtime_assertions_test_task(args)


def runtime_classpath_resource_test_task(extra_build_args=None):
    svm_tests_jar = mx.distribution('substratevm:SVM_NATIVE_UNITTESTS').path
    build_args = svm_experimental_options(['-H:+ClassForNameRespectsClassLoader']) + [
        RUNTIME_CLASSLOADERS_INIT_ARG,
    ]
    if extra_build_args is not None:
        build_args += extra_build_args

    # First exercise the regular embedded-resource tests with loader-aware resource lookup enabled.
    # This keeps their expected resource: URL semantics independent from the runtime classpath jar.
    native_unittest([
        'com.oracle.svm.test.junit.nativeimage.NativeImageResourceTest',
        '--build-args',
    ] + build_args)

    runtime_classpath_build_args = build_args + [
        '-Dsvm.test.expectRuntimeClassPathResource=true',
    ]
    # Then exercise runtime classpath lookup in isolation. The SVM tests jar is intentionally added
    # only to this image run, because it changes URL/resource behavior for embedded-resource tests.
    native_unittest([
        'com.oracle.svm.test.junit.nativeimage.NativeImageRuntimeClassPathResourceTest',
        '--build-args',
    ] + runtime_classpath_build_args + [
        '--run-args',
        '--verbose',
        '-Dsvm.test.expectRuntimeClassPathResource=true',
        '-Djava.class.path=' + svm_tests_jar,
    ])


_java_desktop_junit_project = 'com.oracle.svm.test.junit.desktop'


def java_desktop_integration_task(native_image, extra_build_args=None):
    build_args = _native_unittest_resource_args() + (extra_build_args or [])
    build_args += svm_experimental_options(['-H:Preserve=module=java.desktop'])
    _native_unittest(native_image, [
        '--test-classes-per-run', '1',
        _java_desktop_junit_project + '.',
        '--build-args',
    ] + build_args)


def conditional_config_task(native_image):
    agent_path = build_native_image_agent(native_image)
    run_agent_jar_url_protocol_config_test(agent_path)
    conditional_config_filter_path = join(svmbuild_dir(), 'conditional-config-filter.json')
    with open(conditional_config_filter_path, 'w', encoding='utf-8') as conditional_config_filter:
        conditional_config_filter.write('''
{
   "rules": [
        {"includeClasses": "com.oracle.svm.configure.test.conditionalconfig.**"}
   ]
}
''')
    run_agent_conditional_config_test(agent_path, conditional_config_filter_path)
    run_nic_conditional_config_test(agent_path, conditional_config_filter_path)


def run_agent_jar_url_protocol_config_test(agent_path):
    config_dir = join(svmbuild_dir(), 'jar-url-protocol-agent-test-config')
    if exists(config_dir):
        mx.rmtree(config_dir)

    generator_class = 'com.oracle.svm.configure.test.config.ClassPathJarResourceAgentTest'
    verifier_class = 'com.oracle.svm.configure.test.config.ClassPathJarResourceAgentVerifierTest'
    agent_opts = ['config-output-dir=' + config_dir]
    jvm_unittest(['-agentpath:' + agent_path + '=' + ','.join(agent_opts),
                  '-D' + generator_class + '.generator.enabled=true'] +
                 _configure_test_jvmci_exports() +
                 [generator_class + '#accessBuiltInClassPathJarResource'])
    jvm_unittest(['-D' + verifier_class + '.verifier.enabled=true',
                  '-D' + verifier_class + '.configpath=' + config_dir] +
                 _configure_test_jvmci_exports() +
                 [verifier_class + '#verifyJarUrlHandlerMetadataWasNotGenerated'])

    explicit_config_dir = join(svmbuild_dir(), 'explicit-jar-url-protocol-agent-test-config')
    if exists(explicit_config_dir):
        mx.rmtree(explicit_config_dir)
    agent_opts = ['config-output-dir=' + explicit_config_dir]
    jvm_unittest(['-agentpath:' + agent_path + '=' + ','.join(agent_opts),
                  '-D' + generator_class + '.generator.enabled=true'] +
                 _configure_test_jvmci_exports() +
                 [generator_class + '#accessBuiltInClassPathJarResourceThenExplicitJarURL'])
    jvm_unittest(['-D' + verifier_class + '.verifier.enabled=true',
                  '-D' + verifier_class + '.configpath=' + explicit_config_dir] +
                 _configure_test_jvmci_exports() +
                 [verifier_class + '#verifyJarUrlHandlerMetadataWasGenerated'])

    url_class_loader_config_dir = join(svmbuild_dir(), 'url-class-loader-jar-url-protocol-agent-test-config')
    if exists(url_class_loader_config_dir):
        mx.rmtree(url_class_loader_config_dir)
    agent_opts = ['config-output-dir=' + url_class_loader_config_dir]
    jvm_unittest(['-agentpath:' + agent_path + '=' + ','.join(agent_opts),
                  '-D' + generator_class + '.generator.enabled=true'] +
                 _configure_test_jvmci_exports() +
                 [generator_class + '#accessURLClassLoaderJarResource'])
    jvm_unittest(['-D' + verifier_class + '.verifier.enabled=true',
                  '-D' + verifier_class + '.configpath=' + url_class_loader_config_dir] +
                 _configure_test_jvmci_exports() +
                 [verifier_class + '#verifyJarUrlHandlerMetadataWasGenerated'])

    config_dir = join(svmbuild_dir(), 'jrt-url-protocol-agent-test-config')
    if exists(config_dir):
        mx.rmtree(config_dir)
    agent_opts = ['config-output-dir=' + config_dir]
    jvm_unittest(['-agentpath:' + agent_path + '=' + ','.join(agent_opts),
                  '-D' + generator_class + '.generator.enabled=true'] +
                 _configure_test_jvmci_exports() +
                 [generator_class + '#accessJDKModuleResource'])
    jvm_unittest(['-D' + verifier_class + '.verifier.enabled=true',
                  '-D' + verifier_class + '.configpath=' + config_dir] +
                 _configure_test_jvmci_exports() +
                 [verifier_class + '#verifyJrtUrlHandlerMetadataWasNotGenerated'])

    explicit_config_dir = join(svmbuild_dir(), 'explicit-jrt-url-protocol-agent-test-config')
    if exists(explicit_config_dir):
        mx.rmtree(explicit_config_dir)
    agent_opts = ['config-output-dir=' + explicit_config_dir]
    jvm_unittest(['-agentpath:' + agent_path + '=' + ','.join(agent_opts),
                  '-D' + generator_class + '.generator.enabled=true'] +
                 _configure_test_jvmci_exports() +
                 [generator_class + '#accessJDKModuleResourceThenExplicitJrtURL'])
    jvm_unittest(['-D' + verifier_class + '.verifier.enabled=true',
                  '-D' + verifier_class + '.configpath=' + explicit_config_dir] +
                 _configure_test_jvmci_exports() +
                 [verifier_class + '#verifyJrtUrlHandlerMetadataWasGenerated'])


def _configure_test_jvmci_exports():
    return [
        '--add-exports=jdk.internal.vm.ci/jdk.vm.ci.meta=ALL-UNNAMED',
        '--add-exports=jdk.internal.vm.ci/jdk.vm.ci.meta.annotation=ALL-UNNAMED',
        '--add-exports=jdk.internal.vm.ci/jdk.vm.ci.meta.annotation=jdk.graal.compiler.vmaccess',
        '--add-exports=jdk.internal.vm.ci/jdk.vm.ci.code=ALL-UNNAMED',
    ]


def run_nic_conditional_config_test(agent_path, conditional_config_filter_path):
    """
    Invoke ConfigurationGenerator test methods across multiple runs to produce multiple partial traces,
    use native-image-utils to compute the conditional configuration, then compare against the expected
    configuration.
    """
    test_cases = [
        "createConfigPartOne",
        "createConfigPartTwo",
        "createConfigPartThree",
        "createConfigPartFour",
    ]
    config_directories = []
    nic_test_dir = join(svmbuild_dir(), 'nic-cond-config-test')
    if exists(nic_test_dir):
        mx.rmtree(nic_test_dir)
    for test_case in test_cases:
        config_dir = join(nic_test_dir, test_case)
        config_directories.append(config_dir)

        agent_opts = ['config-output-dir=' + config_dir,
                      'experimental-conditional-config-part']
        jvm_unittest(['-agentpath:' + agent_path + '=' + ','.join(agent_opts),
                      '-Dcom.oracle.svm.configure.test.conditionalconfig.PartialConfigurationGenerator.enabled=true'] +
                     _configure_test_jvmci_exports() +
                     ['com.oracle.svm.configure.test.conditionalconfig.PartialConfigurationGenerator#' + test_case])
    config_output_dir = join(nic_test_dir, 'config-output')
    nic_exe = mx.cmd_suffix(join(mx.JDKConfig(home=mx_sdk_vm_impl.graalvm_output()).home, 'bin', 'native-image-utils'))
    nic_command = [nic_exe, 'generate-conditional',
                   '--user-code-filter=' + conditional_config_filter_path,
                   '--class-name-filter=' + conditional_config_filter_path,
                   '--output-dir=' + config_output_dir] \
                  + ['--input-dir=' + config_dir for config_dir in config_directories]
    mx.run(nic_command)
    jvm_unittest(
        ['-Dcom.oracle.svm.configure.test.conditionalconfig.ConfigurationVerifier.configpath=' + config_output_dir,
         "-Dcom.oracle.svm.configure.test.conditionalconfig.ConfigurationVerifier.enabled=true"] +
        _configure_test_jvmci_exports() +
        ['com.oracle.svm.configure.test.conditionalconfig.ConfigurationVerifier'])


def run_agent_conditional_config_test(agent_path, conditional_config_filter_path):
    config_dir = join(svmbuild_dir(), 'cond-config-test-config')
    if exists(config_dir):
        mx.rmtree(config_dir)

    agent_opts = ['config-output-dir=' + config_dir,
                  'experimental-conditional-config-filter-file=' + conditional_config_filter_path,
                  'conditional-config-class-filter-file=' + conditional_config_filter_path]
    # This run generates the configuration from different test cases
    jvm_unittest(['-agentpath:' + agent_path + '=' + ','.join(agent_opts),
                  '-Dcom.oracle.svm.configure.test.conditionalconfig.ConfigurationGenerator.enabled=true'] +
                 _configure_test_jvmci_exports() +
                 ['com.oracle.svm.configure.test.conditionalconfig.ConfigurationGenerator'])
    # This run verifies that the generated configuration matches the expected one
    jvm_unittest(['-Dcom.oracle.svm.configure.test.conditionalconfig.ConfigurationVerifier.configpath=' + config_dir,
                  '-Dcom.oracle.svm.configure.test.conditionalconfig.ConfigurationVerifier.enabled=true'] +
                 _configure_test_jvmci_exports() +
                 ['com.oracle.svm.configure.test.conditionalconfig.ConfigurationVerifier'])


def javac_image_command(javac_path):
    return [join(javac_path, 'javac'), '-proc:none'] + (
        # We need to set java.home as com.sun.tools.javac.file.Locations.<clinit> can't handle `null`.
        # However, the actual value isn't important because we won't use system classes from JDK jimage,
        # but from JDK jmods that we will pass as app modules.
        ['-Djava.home=', '--system', 'none', '-p', join(mx_compiler.jdk.home, 'jmods')]
    )


# replace with itertools.batched once python 3.12 is supported.
def batched(iterable, n):
    if n < 1:
        raise ValueError('n must be at least one')
    it = iter(iterable)
    while batch := tuple(islice(it, n)):
        yield batch


def _native_junit(
        native_image,
        unittest_args,
        candidates,
        build_args=None,
        run_args=None,
        exclude_list=None,
        include_list=None,
        preserve_image=False,
        test_classes_per_run=None,
        include_custom_test_groups=True,
        include_default_test_group=True,
        custom_batch=None,
        configure_svm_test_features=False):
    """
    Builds and runs native JUnit images for the selected tests.

    Selected tests are grouped by their effective @NativeImageBuildArgs, and each group is built
    into its own image. All groups run by default. --exclude-custom selects the default group,
    and --custom-only selects the custom groups.
    """
    build_args = build_args or []
    for key, value in get_java_properties().items():
        build_args.append("-D" + key + "=" + value)

    build_args.append('--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED')
    build_args.append('--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED')
    run_args = run_args or ['--verbose']
    junit_native_dir = join(svmbuild_dir(), platform_name(), 'junit')
    mx_util.ensure_dir_exists(junit_native_dir)
    # NativeImageBuildArgs grouping can place multiple image-specific subdirectories under this root.
    junit_root_dir = junit_native_dir if preserve_image else tempfile.mkdtemp(dir=junit_native_dir)
    try:
        unittest_file = join(junit_root_dir, 'svmjunit.tests')
        # An empty selection produces no file. Discard any selection from a preserved image.
        pathlib.Path(unittest_file).unlink(missing_ok=True)
        _run_tests(unittest_args, lambda *_: None, _VMLauncher('dummy_launcher', None, mx_compiler.jdk), ['@Test', '@Parameters'], unittest_file, exclude_list, include_list, None, None)
        if not exists(unittest_file):
            mx.abort('No matching unit tests found. Skip image build and execution.')
        # mx filters the test list but reports dependencies from before filtering.
        with open(unittest_file, encoding='utf-8') as f:
            selected_tests = f.read().splitlines()
        test_deps = {test: candidates[test.partition('#')[0]] for test in selected_tests}
        unittest_deps = list(dict.fromkeys(test_deps.values()))
        # The Java helper inspects the selected test classes and emits a grouped manifest so the
        # Python side only needs to decide which groups to build and run.
        test_groups, skipped_custom_tests = _partition_native_unittest_groups(
            _collect_native_unittest_groups(unittest_deps, unittest_file),
            include_custom_test_groups,
            include_default_test_group
        )
        if skipped_custom_tests:
            mx.log('Skipping tests that require custom @NativeImageBuildArgs because --exclude-custom was requested. '
                   'Run without --exclude-custom to include them: ' + ' '.join(skipped_custom_tests))
        if not test_groups:
            mx.abort('No tests remain after applying native-unittest group filters.')
        if not include_default_test_group:
            selected_batch = custom_batch or os.environ.get('MX_NATIVE_UNITTEST_CUSTOM_BATCH')
            test_groups = _native_unittest_batch(test_groups, custom_batch)
            if not test_groups:
                mx.log(f"No custom native-unittest groups are assigned to batch {selected_batch}.")
                return
        exclude_names = mx_sdk_vm_impl.NativePropertiesBuildTask.implicit_excludes
        failures = []
        for group_index, (group_build_args, group_tests) in enumerate(test_groups.items()):
            group_dir = _native_junit_group_dir(junit_root_dir, len(test_groups), group_index, len(group_build_args) != 0)
            group_unittest_file = join(group_dir, 'svmjunit.tests')
            with open(group_unittest_file, 'w', encoding='utf-8') as f:
                for test_class in group_tests:
                    print(test_class, file=f)
            mx.log('Building junit image for matching: ' + ' '.join(group_tests))
            group_deps = list(dict.fromkeys(test_deps[test] for test in group_tests))
            extra_image_args = mx.get_runtime_jvm_args(group_deps, jdk=mx_compiler.jdk, exclude_names=exclude_names)
            # Other groups and transitive dependencies must not enable SVM security providers in this image.
            feature_args = []
            if configure_svm_test_features and mx.distribution('substratevm:SVM_NATIVE_UNITTESTS') in group_deps:
                feature_args = _svm_unittest_feature_args()
            group_image_args = ['-ea', '-esa'] + feature_args + build_args + list(group_build_args) + extra_image_args + ['--macro:junit=' + group_unittest_file] + svm_experimental_options(['-H:Path=' + group_dir])
            unittest_image = native_image(group_image_args)
            image_pattern_replacement = unittest_image + ".exe" if mx.is_windows() else unittest_image
            # Keep failed recordings outside the temporary image directory and within CI log collection.
            failure_directory = join(mx.primary_suite().dir, 'graal_dumps', 'jfr')
            group_run_args = ['-Dtest.jfr.failureDirectory=' + failure_directory] + [arg.replace('${unittest.image}', image_pattern_replacement) for arg in run_args]
            mx.log('Running: ' + ' '.join(map(shlex.quote, [unittest_image] + group_run_args)))

            effective_test_classes_per_run = test_classes_per_run if test_classes_per_run else sys.maxsize
            for classes in batched(group_tests, effective_test_classes_per_run):
                # Run the tests with the working directory set to the image-specific directory so
                # artifacts created with default filenames stay under the suite output and do not
                # clash with other native-unittest image groups.
                ret = mx.run(
                    [unittest_image] + group_run_args + [arg for c in classes for arg in ['--run-explicit', c]],
                    nonZeroIsFatal=False,
                    cwd=group_dir
                )
                if ret != 0:
                    failures.append((ret, classes))
        if len(failures) != 0:
            fail_descs = (f"> Test run of the following classes failed with exit code {ret}: {', '.join(classes)}" for ret, classes in failures)
            mx.log('Some test runs failed:\n' + '\n'.join(fail_descs))
            mx.abort(1)
    finally:
        if not preserve_image:
            mx.rmtree(junit_root_dir)


def _native_unittest_helper_jdk(config=None):
    helper_jdk_home = _vm_home(config)
    java_executable = join(helper_jdk_home, 'bin', mx.exe_suffix('java'))
    if not exists(java_executable):
        _run_graalvm_cmd(['build'], config)
        helper_jdk_home = _vm_home(config)
    return mx.JDKConfig(home=helper_jdk_home)


def _collect_native_unittest_groups(unittest_deps, unittest_file):
    helper_deps = list(unittest_deps) + [mx.dependency('substratevm:JUNIT_SUPPORT')]
    helper_jdk = _native_unittest_helper_jdk()
    vm_args = mx.get_runtime_jvm_args(helper_deps, jdk=helper_jdk, include_system_properties=False)
    # The helper inspects selected test classes reflectively. Enable preview on the helper JVM so
    # preview-compiled tests remain loadable without forcing preview on the native-image build.
    vm_args = ['--enable-preview'] + vm_args
    manifest_file = unittest_file + '.build-args-groups.json'
    mx.run_java(vm_args + ['com.oracle.svm.junit.NativeImageBuildArgsSupport', unittest_file, manifest_file], jdk=helper_jdk)
    with open(manifest_file, encoding='utf-8') as fp:
        manifest = json.load(fp)
    return [(tuple(group['buildArgs']), group['tests']) for group in manifest]


def _partition_native_unittest_groups(grouped_test_specs, include_custom_test_groups, include_default_test_group):
    grouped_tests = collections.OrderedDict()
    skipped_custom_tests = []
    for group_key, test_classes in grouped_test_specs:
        is_default_group = len(group_key) == 0
        if (is_default_group and include_default_test_group) or (not is_default_group and include_custom_test_groups):
            grouped_tests[group_key] = test_classes
        elif not is_default_group:
            skipped_custom_tests.extend(test_classes)
    return grouped_tests, skipped_custom_tests


def _native_unittest_batch(test_groups, batch=None):
    if batch is None:
        batch = os.environ.get('MX_NATIVE_UNITTEST_CUSTOM_BATCH')
    if batch is None:
        return test_groups

    match = re.fullmatch(r'([1-9][0-9]*)/([1-9][0-9]*)', batch)
    if match is None:
        mx.abort(f"MX_NATIVE_UNITTEST_CUSTOM_BATCH must have the form '<batch>/<batch-count>', got: {batch}")
    batch_index, batch_count = map(int, match.groups())
    if batch_index > batch_count:
        mx.abort(f"MX_NATIVE_UNITTEST_CUSTOM_BATCH has a batch number greater than its batch count: {batch}")

    return collections.OrderedDict(
        (build_args, tests)
        for group_index, (build_args, tests) in enumerate(test_groups.items())
        if group_index % batch_count == batch_index - 1
    )


def _native_junit_group_dir(junit_root_dir, total_groups, group_index, has_custom_build_args):
    if total_groups == 1:
        return junit_root_dir
    group_name = f'group-{group_index + 1}'
    if not has_custom_build_args:
        group_name += '-default'
    mx_util.ensure_dir_exists(join(junit_root_dir, group_name))
    return join(junit_root_dir, group_name)

_mask_str = '$mask$'


def _mask(arg, arg_list):
    if arg in (arg_list + ['-h', '--help', '--']):
        return arg
    else:
        return arg.replace('-', _mask_str)


def unmask(args):
    return [arg.replace(_mask_str, '-') for arg in args]


def _read_native_unittest_filter(masked_path):
    path = unmask([masked_path])[0]
    try:
        with open(path, encoding='utf-8') as fp:
            return [re.compile(fnmatch.translate(line.rstrip())) for line in fp if not line.startswith('#')]
    except OSError as error:
        raise ArgumentTypeError(str(error)) from error
    except UnicodeDecodeError as error:
        raise ArgumentTypeError(f'{path}: {error}') from error


def _accepts_legacy_unittest_list_options():
    primary_suite = mx.primary_suite()
    return primary_suite is None or primary_suite.getMxCompatibility().accepts_legacy_unittest_list_options()


def _parse_native_unittest_args(cmdline_args):
    parser = ArgumentParser(prog='mx native-unittest', description='Run unittests as native image.')
    # Leave legacy options unmasked so argparse can reject them when compatibility disables them.
    all_args = ['--build-args', '--run-args', '--include-list', '--exclude-list', '--blacklist', '--whitelist',
                '-p', '--preserve-image', '--test-classes-per-run', '--all', '--exclude-custom', '--custom-only']
    cmdline_args = [_mask(arg, all_args) for arg in cmdline_args]
    parser.add_argument(all_args[0], metavar='ARG', nargs='*', default=[])
    parser.add_argument(all_args[1], metavar='ARG', nargs='*', default=[])
    parser.add_argument('--include-list', help='run testcases specified in <file> only', metavar='<file>', type=_read_native_unittest_filter)
    parser.add_argument('--exclude-list', help='run all testcases not specified in <file>', metavar='<file>', type=_read_native_unittest_filter)
    if _accepts_legacy_unittest_list_options():
        parser.add_argument('--whitelist', dest='include_list', help=SUPPRESS, metavar='<file>', type=_read_native_unittest_filter)
        parser.add_argument('--blacklist', dest='exclude_list', help=SUPPRESS, metavar='<file>', type=_read_native_unittest_filter)
    parser.add_argument('-p', '--preserve-image', help='do not delete the generated native image', action='store_true')
    parser.add_argument('--test-classes-per-run', help='run N test classes per image run, instead of all tests at once', nargs=1, type=int)
    group_selection = parser.add_mutually_exclusive_group()
    # Retain --all for compatibility with commands written before all groups ran by default.
    group_selection.add_argument('--all', help='run all selected build-argument groups (the default)', action='store_true')
    group_selection.add_argument('--exclude-custom', help='run only tests without custom @NativeImageBuildArgs', action='store_true')
    group_selection.add_argument('--custom-only', help='run only tests with custom @NativeImageBuildArgs', action='store_true')
    parser.add_argument('unittest_args', metavar='TEST_ARG', nargs='*')
    return parser.parse_args(cmdline_args)


def _native_unittest(native_image, cmdline_args, custom_batch=None, configure_svm_tests=False):
    return _run_native_unittest(native_image, _parse_native_unittest_args(cmdline_args), custom_batch=custom_batch, configure_svm_tests=configure_svm_tests)


_default_native_only_junit_projects = ['com.oracle.svm.test.junit.nativeimage', 'com.oracle.svm.with.space.test']


def _run_native_unittest(native_image, pargs, custom_batch=None, configure_svm_tests=False):
    build_args = unmask(pargs.build_args)
    if configure_svm_tests:
        build_args = _native_unittest_resource_args() + build_args
    exclude_list = list(pargs.exclude_list or [])
    include_list = pargs.include_list
    test_classes_per_run = pargs.test_classes_per_run[0] if pargs.test_classes_per_run else None

    unittest_args = unmask(pargs.unittest_args)
    vm_args, selectors = mx.extract_VM_args(unittest_args)
    candidates = mx_unittest.find_test_candidates(['@Test', '@Parameters'], None, mx_compiler.jdk)
    if selectors:
        # The truffle_unittests gate relies on explicit selectors to run tests from other suites.
        # Exclude the hosted tests and tracing-agent fixtures because they run on the JVM.
        excluded_tests = _junit_project_classes(candidates, ['com.oracle.svm.test.junit.hosted', 'com.oracle.svm.configure.test'])
        exclude_list.extend(re.compile(re.escape(c) + r'(?:#|$)') for c in excluded_tests)
    else:
        test_classes = _junit_project_classes(candidates, _default_native_only_junit_projects + ['com.oracle.svm.test.junit.shared'])
        if include_list:
            test_classes = [c for c in test_classes if any(pattern.match(c) for pattern in include_list)]
        unittest_args = vm_args
        include_list = [re.compile(_junit_test_pattern(sorted(test_classes)))]
    _native_junit(
        native_image,
        unittest_args,
        candidates,
        build_args,
        unmask(pargs.run_args),
        exclude_list,
        include_list,
        pargs.preserve_image,
        test_classes_per_run,
        include_custom_test_groups=not pargs.exclude_custom,
        include_default_test_group=not pargs.custom_only,
        custom_batch=custom_batch,
        configure_svm_test_features=configure_svm_tests,
    )


@mx.command(suite.name, 'unittest', usage_msg='[unittest options] [--] [VM options] [filters...]')
def unittest(args):
    """Run JUnit tests from the hosted and shared projects on HotSpot."""
    # Apply this restriction only when substratevm is the primary suite so importing suites
    # keep their own test selection.
    if mx.primary_suite() != suite or '-h' in args or '--help' in args:
        return _unittest_on_hotspot(args)

    return _hosted_unittests(args)


def _hosted_unittests(args=(), *, exclude_tests=()):
    return _project_unittests(['com.oracle.svm.test.junit.hosted', 'com.oracle.svm.test.junit.shared'], args, exclude_tests=exclude_tests)


def _project_unittests(project_names, args, *, exclude_tests=()):
    candidates = mx_unittest.find_test_candidates(['@Theory', '@Test', '@Parameters'], None, get_jdk())
    allowed = _junit_project_classes(candidates, project_names)
    allowed.difference_update(exclude_tests)
    if not allowed:
        mx.abort('No matching unit tests found. Did you forget to run "mx build"?')
    # Exclude tests outside the selected projects so user filters can only narrow the selection.
    return jvm_unittest(args, excluded_test_classes=sorted(candidates.keys() - allowed))


def _junit_test_classes(project_names, annotations=('@Theory', '@Test', '@Parameters')):
    candidates = mx_unittest.find_test_candidates(list(annotations), suite, get_jdk())
    return sorted(_junit_project_classes(candidates, project_names))


def _junit_project_classes(candidates, project_names):
    output_dirs = [mx.project(name).output_dir() for name in project_names]
    # Use class files to identify the owning project because test packages can differ
    # from project names and several projects can share one distribution.
    return {c for c in candidates if any(exists(join(output_dir, c.replace('.', os.sep) + '.class')) for output_dir in output_dirs)}


def _junit_test_pattern(test_classes):
    if not test_classes:
        # Match nothing so the native JUnit runner reports its usual empty-selection error.
        return r'(?!)'
    return r'^(?:' + '|'.join(re.escape(c) for c in test_classes) + r')$'


def jvm_unittest(args, *, excluded_test_classes=None):
    args = ['--suite', 'substratevm'] + list(args)
    if excluded_test_classes is None:
        return mx_unittest.unittest(args)
    return _unittest_on_hotspot(args, excluded_test_classes=excluded_test_classes)


def _unittest_on_hotspot(args, *, excluded_test_classes=None):
    if '-h' in args or '--help' in args:
        return mx_unittest.unittest(args)

    # Only parse runner options. Arguments after '--' belong to the VM and test selectors.
    delimiter = args.index('--') if '--' in args else len(args)
    parser = ArgumentParser(add_help=False)
    parser.add_argument('--exclude-list')
    if _accepts_legacy_unittest_list_options():
        parser.add_argument('--blacklist', dest='exclude_list', help=SUPPRESS)
    if excluded_test_classes is not None:
        parser.add_argument('--json-results')
    parsed, remaining = parser.parse_known_args(args[:delimiter])
    remaining += args[delimiter:]

    excluded_tests = excluded_test_classes
    if excluded_tests is None:
        excluded_tests = _junit_test_classes(_default_native_only_junit_projects + [_java_desktop_junit_project])
    with tempfile.TemporaryDirectory(prefix='svm-unittest-') as directory:
        exclude_list = join(directory, 'excluded-tests.txt')
        with open(exclude_list, 'w', encoding='utf-8') as output:
            if parsed.exclude_list:
                with open(parsed.exclude_list, encoding='utf-8') as user_exclude_list:
                    output.write(user_exclude_list.read())
                output.write('\n')
            for test_class in excluded_tests:
                output.write(test_class + '\n')
                # mx retains the method suffix when applying exclusion patterns.
                output.write(test_class + '#*\n')
        unittest_args = ['--exclude-list', exclude_list] + remaining
        if excluded_test_classes is None:
            return mx_unittest.unittest(unittest_args)

        # mx can succeed when filters leave no tests. Always request a fresh
        # report to verify that this invocation ran tests.
        report_path = parsed.json_results
        # mx writes gzip-compressed JSON when the --json-results filename ends in .gz.
        # Use the same suffix for the temporary file because we copy the report byte for byte.
        results_file = join(directory, 'results.json.gz' if report_path and report_path.endswith('.gz') else 'results.json')
        try:
            result = mx_unittest.unittest(['--json-results', results_file] + unittest_args)
        except BaseException:
            # A failed test produces a report. An interrupted JVM can leave a partial file.
            if report_path and exists(results_file):
                try:
                    _finish_junit_report(results_file, report_path)
                except (OSError, EOFError, ValueError, zlib.error) as report_error:
                    mx.warn(f'Could not publish JUnit report to {report_path}: {report_error}')
            raise
        if not _finish_junit_report(results_file, report_path):
            mx.abort('No tests executed. Check the test selectors, filters, project restrictions, and skipped tests.')
        return result


def _finish_junit_report(results_file, report_path):
    open_results = gzip.open if results_file.endswith('.gz') else open
    if not exists(results_file):
        # mx returns without starting JUnit when its filters remove all tests.
        if report_path:
            with open_results(report_path, 'wt', encoding='utf-8') as results:
                json.dump([], results)
        return False

    with open_results(results_file, 'rt', encoding='utf-8') as results:
        executed_tests = any(test['status'] != 'IGNORED' for test in json.load(results))
    if report_path:
        with open(results_file, 'rb') as source, open(report_path, 'wb') as target:
            shutil.copyfileobj(source, target)
    return executed_tests


@mx.command(suite_name=suite.name, command_name='standalone-pointsto-unittest', usage_msg='[host|espresso] [test-spec] [analysis-option ...]')
def standalone_pointsto_unittest(args):
    def espresso_vmargs():
        if not mx.suite('espresso-compiler-stub', fatalIfMissing=False):
            mx.abort('The espresso-compiler-stub suite is required for standalone pointsto tests.\n' +
                     'Use `mx --dy /espresso-compiler-stub standalone-pointsto-unittest espresso`.')

        # Mirror the terminus-style guest-context setup for Espresso-backed VMAccess tests.
        guest_modulepath_entries = [
            # Required or Espresso fails with: FindException: Module org.graalvm.nativeimage.guest.staging not found.
            'substratevm:SVM_GUEST_STAGING',
        ]
        guest_modulepath = mx.classpath(guest_modulepath_entries, unique=True)
        upgrade_modulepath = mx.classpath(['compiler:GRAAL'], unique=True)
        graaljdk_home = mx_compiler.get_graaljdk().home

        return [
            '-Dcom.oracle.graal.pointsto.standalone.vmaccess.modulepath=' + guest_modulepath,
            '-Dcom.oracle.graal.pointsto.standalone.vmaccess.upgrade.modulepath=' + upgrade_modulepath,
            '-Dcom.oracle.graal.pointsto.standalone.vmaccess.java.home=' + graaljdk_home,
        ]

    common_pool_factory_property = '-Djava.util.concurrent.ForkJoinPool.common.threadFactory=com.oracle.graal.pointsto.standalone.StandaloneCommonPoolWorkerThreadFactory'

    requested_vmaccess = 'espresso'
    requested_test_spec = 'com.oracle.graal.pointsto.standalone.test'
    external_analysis_args = []
    remaining_args = list(args)

    if remaining_args and remaining_args[0] in ('host', 'espresso'):
        requested_vmaccess = remaining_args.pop(0)
    if remaining_args and not remaining_args[0].startswith('-H:'):
        requested_test_spec = remaining_args.pop(0)
    if any(not arg.startswith('-H:') for arg in remaining_args):
        mx.abort('Usage: mx standalone-pointsto-unittest [host|espresso] [test-spec] [analysis-option ...]')
    external_analysis_args = remaining_args

    unittest_args = [
        common_pool_factory_property,
        '-Dcom.oracle.graal.pointsto.standalone.vmaccess.name=' + requested_vmaccess,
    ]
    unittest_args.extend('-Dcom.oracle.graal.pointsto.standalone.test.analysis.option.' + str(i) + '=' + option for i, option in enumerate(external_analysis_args))
    unittest_args.append('-Dcom.oracle.graal.pointsto.standalone.test.analysis.option.count=' + str(len(external_analysis_args)))
    unittest_args.append(requested_test_spec)
    if requested_vmaccess == 'espresso':
        unittest_args = espresso_vmargs() + unittest_args
    return _project_unittests(['com.oracle.graal.pointsto.standalone.test'], unittest_args)


def js_image_test(jslib, bench_location, name, warmup_iterations, iterations, timeout=None, bin_args=None, pre_args=None):
    bin_args = bin_args if bin_args is not None else []
    pre_args = pre_args if pre_args is not None else []
    jsruncmd = pre_args + [get_js_launcher(jslib)] + bin_args + [join(bench_location, 'harness.js'), '--', join(bench_location, name + '.js'),
                                      '--', '--warmup-time=' + str(15_000),
                                      '--warmup-iterations=' + str(warmup_iterations),
                                      '--iterations=' + str(iterations)]
    mx.log(' '.join(jsruncmd))

    passing = []

    stdoutdata = []
    def stdout_collector(x):
        stdoutdata.append(x)
        mx.log(x.rstrip())
    stderrdata = []
    def stderr_collector(x):
        stderrdata.append(x)
        mx.warn(x.rstrip())

    returncode = mx.run(jsruncmd, cwd=bench_location, out=stdout_collector, err=stderr_collector, nonZeroIsFatal=False, timeout=timeout)

    if returncode == mx.ERROR_TIMEOUT:
        print(f'INFO: TIMEOUT (> {timeout}): {name}')
    elif returncode >= 0:
        matches = 0
        for line in stdoutdata:
            if re.match(r'^\S+: *\d+(\.\d+)?\s*$', line):
                matches += 1
        if matches > 0:
            passing = stdoutdata

    if not passing:
        mx.abort('JS benchmark ' + name + ' failed')

def build_js_lib(native_image):
    return mx.add_lib_suffix(native_image(['--macro:jsvm-library']))

def get_js_launcher(jslib):
    return os.path.join(os.path.dirname(jslib), "..", "bin", "js")

def test_js(js, benchmarks, bin_args=None, pre_args=None):
    bench_location = join(suite.dir, '..', '..', 'js-benchmarks')
    for benchmark_name, warmup_iterations, iterations, timeout in benchmarks:
        js_image_test(js, bench_location, benchmark_name, warmup_iterations, iterations, timeout, bin_args=bin_args, pre_args=pre_args)

def test_run(cmds, expected_stdout, timeout=10, env=None):
    stdoutdata = []
    def stdout_collector(x):
        stdoutdata.append(x)
        mx.log(x.rstrip())
    stderrdata = []
    def stderr_collector(x):
        stderrdata.append(x)
        mx.warn(x.rstrip())
    returncode = mx.run(cmds, out=stdout_collector, err=stderr_collector, nonZeroIsFatal=False, timeout=timeout, env=env)
    if ''.join(stdoutdata) != expected_stdout:
        mx.abort('Error: stdout does not match expected_stdout')
    return (returncode, stdoutdata, stderrdata)

mx_gate.add_gate_runner(suite, svm_gate_body)
mx_gate.add_gate_argument('--extra-image-builder-arguments', action=mx_compiler.ShellEscapedStringAction, help='adds image builder arguments to gate tasks where applicable', default=[])


def _cinterfacetutorial(native_image, args=None):
    """Build and run the tutorial for the C interface"""

    args = [] if args is None else args
    tutorial_proj = mx.dependency('com.oracle.svm.tutorial')
    c_source_dir = join(tutorial_proj.dir, 'native')
    build_dir = join(svmbuild_dir(), tutorial_proj.name, 'build')

    # clean / create output directory
    if exists(build_dir):
        mx.rmtree(build_dir)
    mx_util.ensure_dir_exists(build_dir)

    # Build the shared library from Java code
    native_image(['--shared', '-o', join(build_dir, 'libcinterfacetutorial'), '-Dcom.oracle.svm.tutorial.headerfile=' + join(c_source_dir, 'mydata.h'),
                  '-H:CLibraryPath=' + tutorial_proj.dir, '-cp', tutorial_proj.output_dir()] + args)

    # Build the C executable
    if mx.get_os() != 'windows':
        mx.run(['cc', '-g', join(c_source_dir, 'cinterfacetutorial.c'),
                '-I.', '-L.', '-lcinterfacetutorial',
                '-ldl', '-Wl,-rpath,' + build_dir,
                '-o', 'cinterfacetutorial'],
               cwd=build_dir)
    else:
        mx.run(['cl', '-MD', join(c_source_dir, 'cinterfacetutorial.c'),
                '-I.', 'libcinterfacetutorial.lib'],
               cwd=build_dir)

    # Start the C executable
    mx.run([join(build_dir, 'cinterfacetutorial')])


_helloworld_variants = {
    'traditional': '''
public class HelloWorld {
    public static void main(String[] args) {
        System.out.println(System.getenv("%s"));
    }
}
''',
    'noArgs': '''
public class HelloWorld {
    static void main() {
        System.out.println(System.getenv("%s"));
    }
}
''',
    'instance': '''
class HelloWorld {
    void main(String[] args) {
        System.out.println(System.getenv("%s"));
    }
}
''',
    'instanceNoArgs': '''
class HelloWorld {
    void main() {
        System.out.println(System.getenv("%s"));
    }
}
''',
    'inheritedInstance': '''
abstract class AbstractMain {
    protected void main(String[] args) {
        System.out.println(System.getenv("%s"));
    }
}

class HelloWorld extends AbstractMain {
}
''',
    'unnamedClass': '''
void main() {
    IO.println(System.getenv("%s"));
}
''',
}


def get_java_properties():
    javaProperties = {}
    for dist in suite.dists:
        if isinstance(dist, mx.ClasspathDependency):
            for cpEntry in mx.classpath_entries(dist):
                if hasattr(cpEntry, "getJavaProperties"):
                    for key, value in cpEntry.getJavaProperties().items():
                        javaProperties[key] = value
    return javaProperties


def _helloworld(native_image, javac_command, path, build_only, args, variant=list(_helloworld_variants.keys())[0]):
    mx_util.ensure_dir_exists(path)
    hello_file = os.path.join(path, 'HelloWorld.java')
    envkey = 'HELLO_WORLD_MESSAGE'
    output = 'Hello from native-image!'
    with open(hello_file, 'w', encoding='utf-8') as fp:
        fp.write(_helloworld_variants[variant] % envkey)
        fp.flush()
    mx.run(javac_command + [hello_file])

    for key, value in get_java_properties().items():
        args.append("-D" + key + "=" + value)

    binary_path = join(path, "helloworld")
    native_image(["--native-image-info", "-o", binary_path,] +
                 svm_experimental_options(['-H:+VerifyNamingConventions']) +
                 ['-cp', path, 'HelloWorld'] + args)

    if not build_only:
        expected_output = [(output + os.linesep).encode()]
        actual_output = []
        if '--shared' in args:
            # If helloword got built into a shared library we use python to load the shared library
            # and call its `run_main`. We are capturing the stdout during the call into an unnamed
            # pipe so that we can use it in the actual vs. expected check below.
            stdout = None
            pout = None
            pin = None
            try:
                import ctypes
                so_name = mx.add_lib_suffix('helloworld')
                lib = ctypes.CDLL(join(path, so_name))
                stdout = os.dup(1)  # save original stdout
                pout, pin = os.pipe()
                os.dup2(pin, 1)  # connect stdout to pipe
                os.environ[envkey] = output
                argc = 1
                argv = (ctypes.c_char_p * argc)(b'dummy')
                lib.run_main(argc, argv)  # call run_main of shared lib
                call_stdout = os.read(pout, 120)  # get pipe contents
                actual_output.append(call_stdout)
                os.dup2(stdout, 1)  # restore original stdout
                mx.log(f'Stdout from calling run_main in shared object {so_name}:')
                mx.log(call_stdout)
            finally:
                # Clean up defensively: any of the steps above (e.g. loading the shared library)
                # may fail before 'envkey' or the pipe fds were set up. Unconditional cleanup here
                # would raise a secondary KeyError/NameError that masks the real failure.
                if stdout is not None:
                    os.dup2(stdout, 1)  # ensure original stdout is restored
                    os.close(stdout)
                os.environ.pop(envkey, None)
                if pin is not None:
                    os.close(pin)
                if pout is not None:
                    os.close(pout)
        else:
            env = os.environ.copy()
            env[envkey] = output
            def _collector(x):
                actual_output.append(x.encode())
                mx.log(x)
            mx.run([binary_path], out=_collector, env=env)

        if actual_output != expected_output:
            raise RuntimeError('Unexpected output: ' + str(actual_output) + "  !=  " + str(expected_output))

def _debuginfotest(native_image, path, build_only, args):
    sourcepath = mx.project('com.oracle.svm.test.debug').source_dirs()[0]
    # the header file for foreign types resides at the root of the
    # com.oracle.svm.test.debug source tree
    cincludepath = sourcepath
    for key, value in get_java_properties().items():
        args.append("-D" + key + "=" + value)

    native_image_args = (
            testhello_ni_args(cincludepath, sourcepath) +
            svm_experimental_options(['-H:+VerifyNamingConventions']) +
            args
    )

    def build_debug_test(variant_name, image_name, extra_args):
        per_build_path = join(path, variant_name)
        mx_util.ensure_dir_exists(per_build_path)
        build_args = native_image_args + extra_args + [
            '-o', join(per_build_path, image_name)
        ]
        mx.log(f'native_image {build_args}')
        return native_image(build_args)

    env = os.environ.copy()
    if '--libc=musl' in args:
        env['debuginfotest_musl'] = 'yes'

    # this is a non-layered build
    env['debuginfotest_layered'] = 'no'

    testhello_py = join(sourcepath, 'gdb-tests', 'testhello.py')
    testhello_args = [
        # We do not want to step into class initializer, so initialize everything at build time.
        '--initialize-at-build-time=hello',
        'hello.Hello'
    ]
    if mx.get_os() == 'linux' and not build_only:
        env['debuginfotest_arch'] = mx.get_arch()

    hello_binary = build_debug_test('default', 'hello_image', testhello_args)
    if mx.get_os() == 'linux' and not build_only:
        mx.run(gdb_base_command() + ['-x', testhello_py, hello_binary], env=env)


def _layereddebuginfotest(native_image, output_path, skip_base_layer, args):
    sourcepath = mx.project('com.oracle.svm.test.debug').source_dirs()[0]
    cincludepath = sourcepath

    for key, value in get_java_properties().items():
        args.append("-D" + key + "=" + value)

    # fetch arguments used in all layers
    testhello_args = testhello_ni_args(cincludepath, sourcepath) + args

    def build_layer(layer_path, layer_args):
        # clean / create layer output directory
        if exists(layer_path):
            mx.rmtree(layer_path)
        mx_util.ensure_dir_exists(layer_path)
        # build layer
        return native_image(testhello_args + layer_args)

    base_layer_path = join(output_path, 'base-layer')
    base_layer_name = 'libbase'
    # Build base layer if missing or not skipped.
    if not (skip_base_layer and exists(join(base_layer_path, base_layer_name + '.nil'))):
        build_layer(base_layer_path, [
            '-o', join(base_layer_path, base_layer_name),
        ] + svm_experimental_options([
            f'-H:LayerCreate={base_layer_name}.nil,module=java.base'
        ]))

    app_layer_path = join(output_path, 'app-layer')
    app_layer_name = 'hello_image'
    # build app layer
    app_layer = build_layer(app_layer_path, [
        '-o', join(app_layer_path, app_layer_name),
        # We do not want to step into class initializer, so initialize everything at build time.
        '--initialize-at-build-time=hello',
        'hello.Hello',
    ] + svm_experimental_options([
        f'-H:LayerUse={join(base_layer_path, base_layer_name)}.nil',
        f'-H:LinkerRPath={base_layer_path}'
    ]))

    # prepare environment
    env = os.environ.copy()
    env['debuginfotest_layered'] = 'yes'

    # fetch python test file
    testhello_py = join(sourcepath, 'gdb-tests', 'testhello.py')

    # run gdb
    mx.run(gdb_base_command() + ['-x', testhello_py, app_layer], cwd=app_layer_path, env=env)


def gdb_logging_command(logfile, autoload_path):
    return gdb_base_command() + [
        '-iex', 'set logging redirect on',
        '-iex', 'set logging overwrite off',
        '-iex', f"set logging file {logfile}",
        '-iex', 'set logging enabled on',
        '-iex', f"set auto-load safe-path {autoload_path}",
    ]

def gdb_base_command():
    return [
        os.environ.get('GDB_BIN', 'gdb'),
        '--nx',
        '-q',  # do not print the introductory and copyright messages
        '-iex', 'set pagination off',  # messages from enabling logging could already cause pagination, so this must be done first
    ]

def testhello_ni_args(cincludepath, sourcepath):
    return [
        '-J-ea', '-J-esa',
        '-g',
        '--native-compiler-options=-I' + cincludepath,
        '-H:CLibraryPath=' + sourcepath,
        '--native-image-info',
        '-cp', classpath('com.oracle.svm.test.debug'),
        '-Djdk.graal.LogFile=graal.log',
        '-DbuildDebugInfoTestExample=true',  # set property controlling inclusion of foreign struct header
    ] + svm_experimental_options([
        '-H:+SourceLevelDebug',
        '-H:DebugInfoSourceSearchPath=' + sourcepath,
    ])

def _gdbdebughelperstest(native_image, path, args):

    # ====== check gdb version ======
    # gdb-debughelperstests are designed for GDB 14 and higher with the GDB Python API enabled
    # abort if we encounter a version lower than 14 or the GDB Python API is not available
    gdb_version = mx.run([
        os.environ.get('GDB_BIN', 'gdb'), '--nx', '-q',
        '-ex', 'py gdb.execute("quit " + gdb.VERSION.split(".")[0])',  # try to get GDB version via Python API
        '-ex', 'quit 0'  # fallback GDB exit
        ]
        , nonZeroIsFatal=False)
    if gdb_version < 14:
        mx.abort('gdb-debughelpers test requires at least GDB version 14 with the GDB Python API enabled, ' +
                 ('GDB Python API is not available.' if gdb_version == 0 else f'found GDB version {gdb_version}.'))
    # ===============================

    test_proj = mx.dependency('com.oracle.svm.test.debug')
    test_source_path = test_proj.source_dirs()[0]
    tutorial_proj = mx.dependency('com.oracle.svm.tutorial')
    tutorial_c_source_dir = join(tutorial_proj.dir, 'native')
    tutorial_source_path = tutorial_proj.source_dirs()[0]

    test_python_source_dir = join(test_source_path, 'gdb-tests')
    test_pretty_printer_py = join(test_python_source_dir, 'test_pretty_printer.py')
    test_cinterface_py = join(test_python_source_dir, 'test_cinterface.py')
    test_class_loader_py = join(test_python_source_dir, 'test_class_loader.py')
    test_settings_py = join(test_python_source_dir, 'test_settings.py')
    test_svm_util_py = join(test_python_source_dir, 'test_svm_util.py')

    test_pretty_printer_args = [
        '-cp', classpath('com.oracle.svm.test.debug'),
        # We do not want to step into class initializer, so initialize everything at build time.
        '--initialize-at-build-time=com.oracle.svm.test.debug.helper',
        'com.oracle.svm.test.debug.helper.PrettyPrinterTest'
    ]
    test_cinterface_args = [
        '--shared',
        '-Dcom.oracle.svm.tutorial.headerfile=' + join(tutorial_c_source_dir, 'mydata.h'),
        '-cp', tutorial_proj.output_dir()
    ]
    test_class_loader_args = [
        '-cp', classpath('com.oracle.svm.test.debug'),
        '-Dcom.oracle.svm.test.debug.missing.classes=' + classpath('com.oracle.svm.test.debug.missing.classes'),
        '--initialize-at-build-time=com.oracle.svm.test.debug.helper',
        # We need the static initializer of the ClassLoaderTest to run at image build time
        '--initialize-at-build-time=com.oracle.svm.test.debug.missing.classes',
        'com.oracle.svm.test.debug.helper.ClassLoaderTest'
    ]

    def run_debug_test(image_name: str, testfile: str, source_path: str, build_cinterfacetutorial: bool = False, extra_args: list = None,
                       skip_build: bool = False) -> int:
        extra_args = [] if extra_args is None else extra_args
        build_dir = join(path, image_name)

        if not skip_build:
            # clean / create output directory
            if exists(build_dir):
                mx.rmtree(build_dir)
            mx_util.ensure_dir_exists(build_dir)

            build_args = args + [
                '-H:CLibraryPath=' + source_path,
                '--native-image-info',
                '-Djdk.graal.LogFile=graal.log',
                '-g',
            ] + svm_experimental_options([
                '-H:+VerifyNamingConventions',
                '-H:+SourceLevelDebug',
                '-H:+IncludeDebugHelperMethods',
                '-H:DebugInfoSourceSearchPath=' + source_path,
            ]) + extra_args

            if '--shared' in extra_args:
                build_args = [arg for arg in build_args if arg not in ['--libc=musl', '--static']]

            if build_cinterfacetutorial:
                build_args += ['-o', join(build_dir, 'lib' + image_name)]
            else:
                build_args += ['-o', join(build_dir, image_name)]

            mx.log(f"native-image {' '.join(build_args)}")
            native_image(build_args)

            if build_cinterfacetutorial:
                if mx.get_os() != 'windows':
                    c_command = ['cc', '-g', join(tutorial_c_source_dir, 'cinterfacetutorial.c'),
                                 '-I.', '-L.', '-lcinterfacetutorial',
                                 '-ldl', '-Wl,-rpath,' + build_dir,
                                 '-o', 'cinterfacetutorial']

                else:
                    c_command = ['cl', '-MD', join(tutorial_c_source_dir, 'cinterfacetutorial.c'), '-I.',
                                 'libcinterfacetutorial.lib']
                mx.run(c_command, cwd=build_dir)
        if mx.get_os() == 'linux':
            logfile = join(path, pathlib.Path(testfile).stem + '.log')
            os.environ.update({'gdb_logfile': logfile})
            gdb_command = gdb_logging_command(logfile, join(build_dir, 'gdb-debughelpers.py')) + [
                '-x', testfile, join(build_dir, image_name)
            ]
            # unittest may result in different exit code, nonZeroIsFatal ensures that we can go on with other test
            return mx.run(gdb_command, cwd=build_dir, nonZeroIsFatal=False)
        return 0

    status = 0
    status |= run_debug_test('prettyPrinterTest', test_pretty_printer_py, test_source_path,
                             extra_args=test_pretty_printer_args)
    status |= run_debug_test('prettyPrinterTest', test_settings_py, test_source_path,
                             extra_args=test_pretty_printer_args, skip_build=True)
    status |= run_debug_test('prettyPrinterTest', test_svm_util_py, test_source_path,
                             extra_args=test_pretty_printer_args, skip_build=True)

    status |= run_debug_test('cinterfacetutorial', test_cinterface_py, tutorial_source_path,
                             build_cinterfacetutorial=True,
                             extra_args=test_cinterface_args)

    status |= run_debug_test('classLoaderTest', test_class_loader_py, test_source_path,
                             extra_args=test_class_loader_args)

    if status != 0:
        mx.abort(status)


def _runtimedebuginfotest(native_image, output_path, args=None):
    """Build and run the runtimedebuginfotest"""

    args = [] if args is None else args

    test_proj = mx.dependency('com.oracle.svm.test.debug')
    test_source_path = test_proj.source_dirs()[0]

    test_python_source_dir = join(test_source_path, 'gdb-tests')
    test_runtime_compilation_py = join(test_python_source_dir, 'test_runtime_compilation.py')
    test_runtime_deopt_py = join(test_python_source_dir, 'test_runtime_deopt.py')
    testdeopt_js = join(test_python_source_dir, 'testdeopt.js')

    # clean / create output directory
    if exists(output_path):
        mx.rmtree(output_path)
    mx_util.ensure_dir_exists(output_path)

    # Build the native image from Java code
    build_args = [
        '-g',
        # set property controlling inclusion of foreign struct header
        '-DbuildDebugInfoTestExample=true',
        '--native-compiler-options=-I' + test_source_path,
        '-o', join(output_path, 'runtimedebuginfotest'),
        '-cp', classpath('com.oracle.svm.test.debug'),
        # We do not want to step into class initializer, so initialize everything at build time.
        '--initialize-at-build-time=com.oracle.svm.test.debug.helper',
        # We need access to ModuleSupport
        '--add-exports=org.graalvm.nativeimage.shared/com.oracle.svm.shared.util=ALL-UNNAMED',
        '--features=com.oracle.svm.test.debug.helper.RuntimeCompileDebugInfoTest$RegisterMethodsFeature',
        'com.oracle.svm.test.debug.helper.RuntimeCompileDebugInfoTest',
    ] + svm_experimental_options([
        '-H:DebugInfoSourceSearchPath=' + test_source_path,
        '-H:+SourceLevelDebug',
        '-H:+RuntimeDebugInfo',
        # We rely on '-H:RuntimeDebugInfoFormat' to default to 'objfile', which is required for this test
    ]) + args

    mx.log(f"native-image {' '.join(build_args)}")
    runtime_compile_binary = native_image(build_args)

    logfile = join(output_path, 'test_runtime_compilation.log')
    os.environ.update({'gdb_logfile': logfile})
    gdb_command = gdb_logging_command(logfile, join(output_path, 'gdb-debughelpers.py')) + [
        '-x', test_runtime_compilation_py, runtime_compile_binary
    ]
    # unittest may result in different exit code, nonZeroIsFatal ensures that we can go on with other test
    status = mx.run(gdb_command, cwd=output_path, nonZeroIsFatal=False)

    def run_js_test(eager: bool = False):
        jslib = mx.add_lib_suffix(native_image(
            args +
            svm_experimental_options([
                '-H:+SourceLevelDebug',
                '-H:+RuntimeDebugInfo',
                '-H:-LazyDeoptimization' if eager else '-H:+LazyDeoptimization',
                # We rely on '-H:RuntimeDebugInfoFormat' to default to 'objfile', which is required for this test
            ]) +
            ['-g', '--macro:jsvm-library']
        ))
        js_launcher = get_js_launcher(jslib)
        logfile = join(output_path, 'test_runtime_deopt_' + ('eager' if eager else 'lazy') + '.log')
        os.environ.update({'gdb_logfile': logfile})
        gdb_command = gdb_logging_command(logfile, join(output_path, 'gdb-debughelpers.py')) + [
            '-x', test_runtime_deopt_py, '--args', js_launcher, testdeopt_js
        ]
        # unittest may result in different exit code, nonZeroIsFatal ensures that we can go on with other test
        return mx.run(gdb_command, cwd=output_path, nonZeroIsFatal=False)

    # G1 does not work for the jsvm library
    # avoid complications with '-H:+ProtectionKeys' which is not compatible with '-H:-UseCompressedReferences'
    if '--gc=G1' not in args and '-H:-UseCompressedReferences' not in args:
        status |= run_js_test()
        status |= run_js_test(True)

    if status != 0:
        mx.abort(status)


def _javac_image(native_image, path, args=None):
    args = [] if args is None else args
    mx_util.ensure_dir_exists(path)

    # Build an image for the javac compiler, so that we test and gate-check javac all the time.
    # Dynamic class loading code is reachable (used by the annotation processor), so -H:+ReportUnsupportedElementsAtRuntime is a necessary option
    native_image(["-o", join(path, "javac"), "com.sun.tools.javac.Main", "javac"] + svm_experimental_options([
                  "-H:+ReportUnsupportedElementsAtRuntime",
                  "-H:IncludeResourceBundles=com.sun.tools.javac.resources.compiler,com.sun.tools.javac.resources.javac,com.sun.tools.javac.resources.version"]) + args)


orig_command_benchmark = mx.command_function('benchmark')


@mx.command(suite.name, 'benchmark')
def benchmark(args):
    # if '--jsvm=substratevm' in args:
    #     truffle_language_ensure('js')
    return orig_command_benchmark(args)

def mx_post_parse_cmd_line(opts):
    for dist in suite.dists:
        if dist.isJARDistribution():
            dist.set_archiveparticipant(GraalArchiveParticipant(dist, isTest=dist.name.endswith('_TEST')))
    # Compilation of module-info.java classes need upgrade-module path arguments to
    # when javac is invoked. This is in particular needed when the base JDK includes no
    # JMODs.
    if opts.no_jlinking:
        all_jar_dists = set()
        for p in suite.projects_recursive():
            if p.isJavaProject():
                jd = p.get_declaring_module_distribution()
                if jd:
                    all_jar_dists.add(jd)
        for d in all_jar_dists:
            d.add_module_info_compilation_participant(NoJlinkModuleInfoCompilationParticipant(d, "jdk.graal.compiler").__process__)


def native_image_context_run(func, func_args=None, config=None, build_if_missing=False):
    func_args = [] if func_args is None else func_args
    with native_image_context(config=config, build_if_missing=build_if_missing) as native_image:
        func(native_image, func_args)

svm = mx_sdk_vm.GraalVmJreComponent(
    suite=suite,
    name='SubstrateVM',
    short_name='svm',
    license_files=[],
    third_party_license_files=[],
    # Use short name for Truffle Runtime SVM to select by priority
    dependencies=['GraalVM compiler', 'SubstrateVM Static Libraries', 'Graal SDK Native Image', 'svmt'],
    # Note that SVM_GUEST_STAGING is loaded by the guest (`jar_distributions`) and the builder (`builder_jar_distributions`).
    # It is a transitional module will be merged to SVM_GUEST once all dependencies from the builder are removed.
    # On the other hand, SVM_SHARED contains code that is shared between the guest and the builder. Conceptually, the
    # module is loaded twice, once in the guest and once in the builder. Thus, it can not be used for data sharing,
    # e.g., via static fields. It is only for sharing implementation for functionality that is used in both.
    # ESPRESSO_SVM is a dependency of SVM_SHARED, so it must be available in both the guest and
    # the builder.
    jar_distributions=[
        'substratevm:LIBRARY_SUPPORT',
        'substratevm:SVM_GUEST',
        'substratevm:SVM_GUEST_STAGING',
        'substratevm:SVM_SHARED',
        'substratevm:SVM_JVMCI_GUEST',
        'substratevm:SVM_JVMCI_GUEST_STAGING',
        'substratevm:SVM_JVMCI_SHARED',
        'espresso-shared:ESPRESSO_SVM',
        'sdk:VMACCESS_GUEST',
    ],
    builder_jar_distributions=[
        'substratevm:SVM',
        'substratevm:SVM_CONFIGURE',
        'substratevm:SVM_GUEST_STAGING',
        'substratevm:SVM_SHARED',
        'substratevm:SVM_JVMCI_GUEST_STAGING',
        'substratevm:SVM_JVMCI_SHARED',
        'espresso-shared:ESPRESSO_SVM',
        'substratevm:OBJECTFILE',
        'substratevm:POINTSTO',
        'substratevm:SVM_CAPNPROTO_RUNTIME',
        'substratevm:NATIVE_IMAGE_BASE',
        'compiler:VMACCESS',
        'sdk:VMACCESS_GUEST',  # required by HOSTVMACCESS
        'compiler:HOSTVMACCESS',
    ] + (['substratevm:SVM_FOREIGN'] if mx_sdk_vm.base_jdk().javaCompliance >= '22' else []),
    support_distributions=['substratevm:SVM_GRAALVM_SUPPORT'],
    extra_native_targets=['linux-default-glibc', 'linux-default-musl'] if mx.is_linux() and not mx.get_arch() == 'riscv64' else None,
    stability="earlyadopter",
    jlink=False,
)
mx_sdk_vm.register_graalvm_component(svm)

svm_nfi = mx_sdk_vm.GraalVmLanguage(
    suite=suite,
    name='SVM Truffle NFI Support',
    short_name='svmnfi',
    dir_name='nfi',
    license_files=[],
    third_party_license_files=[],
    dependencies=['SubstrateVM', 'Truffle NFI'],
    truffle_jars=[],
    builder_jar_distributions=[],
    support_distributions=['substratevm:SVM_NFI_GRAALVM_SUPPORT'],
)
mx_sdk_vm.register_graalvm_component(svm_nfi)

svm_static_libs = mx_sdk_vm.GraalVmJreComponent(
    suite=suite,
    name='SubstrateVM Static Libraries',
    short_name='svmsl',
    dir_name=False,
    license_files=[],
    third_party_license_files=[],
    support_distributions=['substratevm:SVM_STATIC_LIBRARIES_SUPPORT'],
)
mx_sdk_vm.register_graalvm_component(svm_static_libs)

def _native_image_launcher_main_class():
    """
    Gets the name of the entry point for running com.oracle.svm.driver.NativeImage.
    """
    return "com.oracle.svm.driver.NativeImage"


def _native_image_launcher_extra_jvm_args():
    """
    Gets the extra JVM args needed for running com.oracle.svm.driver.NativeImage.
    """
    # Support for running as Java module
    res = [f'-XX:{max_heap_size_flag}']
    if not mx_sdk_vm.jdk_enables_jvmci_by_default(get_jdk()):
        res.extend(['-XX:+UnlockExperimentalVMOptions', '-XX:+EnableJVMCI'])
    # Graal should not be used as the JIT compiler since SVM specific compiler extensions
    # are put on the module path which can cause problems when running Graal as a HotSpot JIT.
    res.append('-XX:-UseJVMCICompiler')
    return res

driver_build_args = [
    '--features=com.oracle.svm.driver.APIOptionFeature',
    '--initialize-at-build-time=com.oracle.svm.driver',
    '--link-at-build-time=com.oracle.svm.driver,com.oracle.svm.driver.metainf',
]

max_heap_size_flag = f"MaxHeapSize={round(0.8 * 256 * 1024 * 1024)}" # 80% of 256MB

driver_exe_build_args = driver_build_args + svm_experimental_options([
    '-H:+AllowJRTFileSystem',
    '-H:IncludeResources=com/oracle/svm/driver/launcher/.*',
    '-H:-ParseRuntimeOptions',
    f'-R:{max_heap_size_flag}',
]) + [
    '--initialize-at-run-time=com.oracle.svm.shared.util.LogUtils',
]

additional_ni_dependencies = []

native_image = mx_sdk_vm.GraalVmJreComponent(
    suite=suite,
    name='Native Image',
    short_name='ni',
    dir_name='svm',
    license_files=[],
    third_party_license_files=[],
    dependencies=['SubstrateVM', 'nil'] + additional_ni_dependencies,
    provided_executables=[],
    support_distributions=[],
    launcher_configs=[
        mx_sdk_vm.LauncherConfig(
            use_modules='image',
            main_module="org.graalvm.nativeimage.driver",
            destination="bin/<exe:native-image>",
            jar_distributions=["substratevm:SVM_DRIVER"],
            main_class=_native_image_launcher_main_class(),
            build_args=driver_exe_build_args,
            extra_jvm_args=_native_image_launcher_extra_jvm_args(),
            home_finder=False,
        ),
    ],
    library_configs=[
        mx_sdk_vm.LibraryConfig(
            use_modules='image',
            destination="<lib:native-image-agent>",
            jvm_library=True,
            jar_distributions=[
                'substratevm:SVM_CONFIGURE',
                'substratevm:JVMTI_AGENT_BASE',
                'substratevm:SVM_AGENT',
            ],
            build_args=driver_build_args + [
                '--features=com.oracle.svm.agent.NativeImageAgent$RegistrationFeature',
                '--enable-url-protocols=jar',
            ] + svm_experimental_options([
                '-H:+TreatAllTypeReachableConditionsAsTypeReached',
            ]),
            headers=False,
            home_finder=False,
        ),
        mx_sdk_vm.LibraryConfig(
            use_modules='image',
            destination="<lib:native-image-diagnostics-agent>",
            jvm_library=True,
            jar_distributions=[
                'substratevm:JVMTI_AGENT_BASE',
                'substratevm:SVM_DIAGNOSTICS_AGENT',
            ],
            build_args=driver_build_args + [
                '--features=com.oracle.svm.diagnosticsagent.NativeImageDiagnosticsAgent$RegistrationFeature',
            ],
            headers=False,
            home_finder=False,
        ),
    ],
    stability="earlyadopter",
    jlink=False,
)
mx_sdk_vm.register_graalvm_component(native_image)

mx_sdk_vm.register_graalvm_component(mx_sdk_vm.GraalVmJreComponent(
    suite=suite,
    name='Native Image licence files',
    short_name='nil',
    dir_name='svm',
    license_files=['LICENSE_NATIVEIMAGE.txt'],
    third_party_license_files=[],
    dependencies=[],
    support_distributions=['substratevm:NATIVE_IMAGE_LICENSE_GRAALVM_SUPPORT'],
    priority=1,
    stability="earlyadopter",
    jlink=False,
))

ce_llvm_backend = mx_sdk_vm.GraalVmSvmTool(
    suite=suite,
    name='Native Image LLVM Backend',
    short_name='svml',
    dir_name='llvm-backend',
    license_files=[],
    third_party_license_files=[],
    dependencies=[
        'SubstrateVM',
        'LLVM.org toolchain',
    ],
    builder_jar_distributions=[
        'substratevm:SVM_LLVM',
        'substratevm:LLVM_WRAPPER_SHADOWED',
        'substratevm:JAVACPP_SHADOWED',
        'substratevm:LLVM_PLATFORM_SPECIFIC_SHADOWED',
        'substratevm:JAVACPP_PLATFORM_SPECIFIC_SHADOWED',
    ],
    support_distributions=['substratevm:SVM_LLVM_GRAALVM_SUPPORT'],
    stability="experimental-earlyadopter",
    jlink=False,
)
# GR-34811
llvm_supported = not (mx.is_windows() or (mx.is_darwin() and mx.get_arch() == "aarch64"))
if llvm_supported:
    mx_sdk_vm.register_graalvm_component(ce_llvm_backend)

# Legacy Truffle Macro
mx_sdk_vm.register_graalvm_component(mx_sdk_vm.GraalVMSvmMacro(
    suite=suite,
    name='Truffle Macro',
    short_name='tflm',
    dir_name='truffle',
    license_files=[],
    third_party_license_files=[],
    dependencies=['tfl', 'tflllm'],
    support_distributions=['substratevm:TRUFFLE_GRAALVM_SUPPORT'],
    stability="supported",
))

# Legacy Language Library Macro
mx_sdk_vm.register_graalvm_component(mx_sdk_vm.GraalVMSvmMacro(
    suite=suite,
    name='Community Truffle Language Library Macro',
    short_name='tflllm',
    dir_name='truffle-language-library-community',
    license_files=[],
    third_party_license_files=[],
    dependencies=[],
    support_distributions=['substratevm:TRUFFLE_LANGUAGE_LIBRARY_COMMUNITY_GRAALVM_SUPPORT'],
    stability="supported",
))


# Truffle Unchained SVM Macro
mx_sdk_vm.register_graalvm_component(mx_sdk_vm.GraalVMSvmMacro(
    suite=suite,
    name='Truffle SVM Macro',
    short_name='tflsm',
    dir_name='truffle-svm',
    license_files=[],
    third_party_license_files=[],
    dependencies=['svmt'],
    priority=0,
    support_distributions=['substratevm:TRUFFLE_SVM_GRAALVM_SUPPORT', 'substratevm:SVM_TRUFFLE_RUNTIME_GRAALVM_SUPPORT'],
    stability="supported",
))

truffle_runtime_svm = mx_sdk_vm.GraalVmTruffleLibrary(
    suite=suite,
    name='Truffle Runtime SVM',
    short_name='svmt',
    dir_name='truffle',
    license_files=[],
    third_party_license_files=[],
    dependencies=[],
    builder_jar_distributions=[
        'substratevm:TRUFFLE_RUNTIME_SVM',
    ],
    support_distributions=[],
    stability="supported",
    jlink=False,
)
mx_sdk_vm.register_graalvm_component(truffle_runtime_svm)

mx_sdk_vm.register_graalvm_component(mx_sdk_vm.GraalVMSvmMacro(
    suite=suite,
    name='Native Image JUnit',
    short_name='nju',
    dir_name='junit',
    license_files=[],
    third_party_license_files=[],
    dependencies=['SubstrateVM'],
    jar_distributions=['substratevm:JUNIT_SUPPORT', 'mx:JUNIT_TOOL', 'mx:JUNIT', 'mx:HAMCREST'],
    support_distributions=['substratevm:NATIVE_IMAGE_JUNIT_SUPPORT'],
    jlink=False,
))

# Jars copied to the <graalvm-home>/lib/graalvm of the libgraal GraalVM that
# are also added to the value of the `-imagecp` Native Image option when
# building libgraal.
libgraal_jar_distributions = [
    'sdk:JNIUTILS',
    'compiler:LIBGRAAL',
    'compiler:LIBGRAAL_LOADER']

def allow_build_path_in_libgraal():
    """
    Determines if the ALLOW_ABSOLUTE_PATHS_IN_OUTPUT env var is any other value than ``false``.
    """
    return mx.get_env('ALLOW_ABSOLUTE_PATHS_IN_OUTPUT', None) != 'false'

def prevent_build_path_in_libgraal():
    """
    If `allow_build_path_in_libgraal() == False`, returns linker
    options to prevent the build path from showing up in a string in libgraal.
    """
    if not allow_build_path_in_libgraal():
        if mx.is_linux():
            return ['-H:NativeLinkerOption=-Wl,-soname=libjvmcicompiler.so']
        if mx.is_darwin():
            return [
                '-H:NativeLinkerOption=-Wl,-install_name,@rpath/libjvmcicompiler.dylib',

                # native-image doesn't support generating debug info on Darwin
                # but the helper C libraries are built with debug info which
                # can include the build path. Use the -S to strip the debug info
                # info from the helper C libraries to avoid these paths.
                '-H:NativeLinkerOption=-Wl,-S'
            ]
        if mx.is_windows():
            return ['-H:NativeLinkerOption=-pdbaltpath:%_PDB%']
    return []

libgraal_build_args = [
    '--features=jdk.graal.compiler.libgraal.LibGraalFeature',

    # Need jdk.internal.module.Modules to do exporting
    '-J--add-exports=java.base/jdk.internal.module=ALL-UNNAMED',

    # This is the truffle:TRUFFLE_COMPILER dependency that defines
    # the Truffle compiler API.
    '--initialize-at-build-time=com.oracle.truffle.compiler',

    '-H:+ReportExceptionStackTraces',

    # Set minimum based on libgraal-ee-pgo
    '-J-Xms7g'
] + ([
    # If building on the console, use as many cores as available
    f'--parallelism={mx.cpu_count()}',
] if mx.is_interactive() else []) + svm_experimental_options([
    "-H:LibGraalClassLoader=jdk.graal.compiler.libgraal.loader.HostedLibGraalClassLoader",
    "-Dlibgraal.module.path=${.}/../../../graalvm/libgraal.jar",
    '-H:-UseServiceLoaderFeature',
    '-H:+AllowFoldMethods',
    '-Dtruffle.TruffleRuntime=',
    '-H:+JNIEnhancedErrorCodes',
    '-H:InitialCollectionPolicy=LibGraal',

    # Libgraal receives its final runtime option values from HotSpot after JNI_CreateJavaVM
    # returns, so startup hooks must wait for the later explicit VMRuntime.initialize() call.
    '-H:-InitializeVM',

    # A libgraal image contains classes with the same FQN loaded by different classloaders.
    # I.e. the SVM runtime depends on
    # - jdk.vm.ci.* classes loaded by the bootstrap classloader
    # - jdk.graal.compiler.options.* classes loaded by the platform classloader
    # - org.graalvm.collections.* classes loaded by the app classloader
    # But potentially different versions of those classes are also loaded by the
    # LibGraalClassLoader as part of the classes that libgraal consist of.
    # Thus, we cannot use the naive default ClassForName implementation that only
    # works if there are no two different classes in the image with the same FQN.
    '-H:+ClassForNameRespectsClassLoader',

    # Needed for initializing jdk.vm.ci.services.Services.IS_BUILDING_NATIVE_IMAGE.
    # Remove after JDK-8346781.
    '-Djdk.vm.ci.services.aot=true',

    # These 2 arguments provide walkable call stacks for a crash in libgraal.
    # In the context of hs_err logs:
    # - On Linux and Mac, stack walking relies on -H:+PreserveFramePointer, and symbol
    #   resolution relies on the presence of local symbols in the symbol table
    #   (-H:-DeleteLocalSymbols), so no debug info is needed.
    # - On Windows, stack walking relies on unwind info (GR-49517), while symbol
    #   resolution relies on PDBs, so debug info is needed for usable stack traces.
    '-H:+PreserveFramePointer',
    '-H:-DeleteLocalSymbols',

    # Configure -Djdk.graal.internal.HeapDumpOnOutOfMemoryError=true
    '--enable-monitoring=heapdump',
    '-H:HeapDumpDefaultFilenamePrefix=libgraal_pid',

    # Do not cripple exceptions in libgraal
    '-H:-ReduceImplicitExceptionStackTraceInformation',

    # Generate a .bgv dump upon compilation failure
    '-H:+DumpOnError',

    # No VM-internal threads may be spawned for libgraal and the reference handling is executed manually.
    '-H:-AllowVMInternalThreads',
    '-R:-AutomaticReferenceHandling',

    # URLClassLoader causes considerable increase of the libgraal image size and should be excluded.
    '-H:ReportAnalysisForbiddenType=java.net.URLClassLoader',

    # No need for container support in libgraal as HotSpot already takes care of it
    '-H:-UseContainerSupport',

    # Reduce image size by outlining all write barriers.
    # Benchmarking showed no performance degradation.
    '-H:WriteBarrierOutlining=Always',

    # Libgraal must not change the process-wide locale settings.
    '-H:-UseSystemLocale',
] + ([
    # Force page size to support libgraal on AArch64 machines with a page size up to 64K.
    '-H:PageSize=64K'
] if mx.get_arch() == 'aarch64' else []) + ([
    # Build libgraal with 'Full RELRO' to prevent GOT overwriting exploits on Linux (GR-46838)
    '-H:NativeLinkerOption=-Wl,-z,relro,-z,now',
] if mx.is_linux() else [])) + prevent_build_path_in_libgraal()

libgraal = mx_sdk_vm.GraalVmJreComponent(
    suite=suite,
    name='LibGraal',
    short_name='lg',
    dir_name=False,
    license_files=[],
    third_party_license_files=[],
    dependencies=[],
    jar_distributions=[],
    builder_jar_distributions=[],
    support_distributions=[],
    priority=0,
    library_configs=[
        mx_sdk_vm.LibraryConfig(
            destination="<lib:jvmcicompiler>",
            jvm_library=True,
            jar_distributions=libgraal_jar_distributions,
            build_args=libgraal_build_args,
            add_to_module='java.base',
            headers=False,
            home_finder=False,
        ),
    ],
    support_libraries_distributions=[],
    stability="supported",
    jlink=False,
)
mx_sdk_vm.register_graalvm_component(libgraal)

libsvmjdwp_build_args = [
    "-H:+UnlockExperimentalVMOptions",
    "-H:+IncludeDebugHelperMethods",
    "-H:-DeleteLocalSymbols",
    "-H:+PreserveFramePointer",
]

libsvmjdwp_lib_config = mx_sdk_vm.LibraryConfig(
    destination="<lib:svmjdwp>",
    jvm_library=True,
    use_modules='image',
    jar_distributions=['substratevm:SVM_JDWP_SERVER'],
    build_args=libsvmjdwp_build_args + [
        '--features=com.oracle.svm.jdwp.server.ServerJDWPFeature,com.oracle.svm.hosted.classloading.SymbolsFeature',
    ],
    headers=False,
)

libsvmjdwp = mx_sdk_vm.GraalVmJreComponent(
    suite=suite,
    name='SubstrateVM JDWP Debugger',
    short_name='svmjdwp',
    dir_name="svm",
    license_files=[],
    third_party_license_files=[],
    dependencies=[],
    jar_distributions=[],
    builder_jar_distributions=[],
    support_distributions=[],
    priority=1,
    library_configs=[libsvmjdwp_lib_config],
    stability="experimental",
    jlink=False,
)

mx_sdk_vm.register_graalvm_component(libsvmjdwp)

# Only add packages here to work around the fact that libjvm currently splits AOT and dynamically
# loaded JDK code at class granularity, not at method or field granularity. Packages get added as
# needed based on partial-class errors such as "Trying to dispatch to compiled code for AOT method
# ..." or "Cannot load undefined field: ...". This list must not be used for optimization.
lib_jvm_preserved_packages = [
    'com.sun.jmx.remote.util',
    'com.sun.jndi.url.rmi',
    'java.awt',
    'java.awt.datatransfer',
    'java.io',
    'java.lang',
    'java.lang.annotation',
    'java.lang.classfile',
    'java.lang.classfile.attribute',
    'java.lang.classfile.constantpool',
    'java.lang.classfile.instruction',
    'java.lang.constant',
    'java.lang.foreign',
    'java.lang.instrument',
    'java.lang.invoke',
    'java.lang.module',
    'java.lang.ref',
    'java.lang.reflect',
    'java.lang.runtime',
    'java.math',
    'java.net',
    'java.net.spi',
    'java.nio',
    'java.nio.charset',
    'java.nio.channels',
    'java.nio.channels.spi',
    'java.nio.file',
    'java.rmi',
    'java.security',
    'java.security.cert',
    'java.security.spec',
    'java.text',
    'java.text.spi',
    'java.time',
    'java.time.chrono',
    'java.time.format',
    'java.time.temporal',
    'java.util',
    'java.util.concurrent',
    'java.util.concurrent.atomic',
    'java.util.concurrent.locks',
    'java.util.function',
    'java.util.jar',
    'java.util.logging',
    'java.util.regex',
    'java.util.spi',
    'java.util.stream',
    'java.util.zip',
    'javax.lang.model.element',
    'javax.lang.model.util',
    'javax.naming',
    'javax.net',
    'javax.crypto.spec',
    'javax.management.remote.rmi',
    'javax.security.auth.x500',
    'javax.security.auth.kerberos',
    'javax.security.sasl',
    'jdk.internal.access',
    'jdk.internal.classfile.impl',
    'jdk.internal.constant',
    'jdk.internal.logger',
    'jdk.internal.misc',
    'jdk.internal.util',
    'jdk.jfr',
    'org.ietf.jgss',
    'sun.invoke.util',
    'sun.jvmstat',
    'sun.jvmstat.monitor',
    'sun.jvmstat.monitor.event',
    'sun.jvmstat.monitor.remote',
    'sun.jvmstat.perfdata.monitor',
    'sun.jvmstat.perfdata.monitor.protocol.file',
    'sun.jvmstat.perfdata.monitor.protocol.local',
    'sun.jvmstat.perfdata.monitor.protocol.rmi',
    'sun.jvmstat.perfdata.monitor.v1_0',
    'sun.jvmstat.perfdata.monitor.v2_0',
    'sun.misc',
    'sun.nio.cs.ext',
    'sun.security.util',
    'sun.util',
    'sun.util.locale',
    'sun.util.locale.provider',
]

lib_jvm_preserved_modules = [
    'java.base',
    'java.compiler',
    'java.datatransfer',
    'java.desktop',
    'java.instrument',
    'java.management',
    'java.management.rmi',
    'java.naming',
    'java.security.jgss',
    'java.security.sasl',
    'jdk.naming.rmi',
    'java.prefs',
    'java.rmi',
    'java.xml',
    'java.xml.crypto',
    'jdk.charsets',
]

# Keep 'resource' available for application filesystem providers.
lib_jvm_experimental_build_args = (['-H:ResourceProtocol=org.graalvm.nativeimage.libjvm.resource',
                                    '-H:-PreserveIncludesJNI'] +
                                   ['-H:Preserve=module=' + module for module in lib_jvm_preserved_modules] +
                                   ['-H:Preserve=package=' + pkg for pkg in lib_jvm_preserved_packages])
if mx.is_linux():
    lib_jvm_experimental_build_args += [
        '-H:ExportedSymbolsVersion=SUNWprivate_1.1',
    ]

# Resolve JVMStat provider modules so their preserved protocol packages are available for runtime loading.
lib_jvm_build_args = (
    ['--add-modules=jdk.internal.jvmstat,jdk.jstatd'] +
    ['--link-at-build-time=module=' + module for module in lib_jvm_preserved_modules] +
    ['--link-at-build-time=package=' + pkg for pkg in lib_jvm_preserved_packages] +
    svm_experimental_options(lib_jvm_experimental_build_args)
)
if mx.is_linux():
    lib_jvm_build_args += [
        '-H:NativeLinkerOption=-Wl,-soname=libjvm.so'
    ]
elif mx.is_darwin():
    lib_jvm_build_args += [
        '-H:NativeLinkerOption=-Wl,-install_name,@rpath/libjvm.dylib',
        '-H:NativeLinkerOption=-Wl,-rpath,@loader_path/.',
        '-H:NativeLinkerOption=-Wl,-rpath,@loader_path/..',
        '-H:NativeLinkerOption=-Wl,-current_version,1.0.0',
        '-H:NativeLinkerOption=-Wl,-compatibility_version,1.0.0',
    ]

# Keep libjvm -H:Preserve selectors with the image builder metadata instead of
# native-image.properties so they use the same origin path as explicit builder arguments.
mx_sdk_vm.register_graalvm_component(mx_sdk_vm.GraalVmJreComponent(
    suite=suite,
    name='SubstrateVM java',
    short_name='svmjava',
    dir_name='svm',
    license_files=[],
    third_party_license_files=[],
    dependencies=[],
    jar_distributions=[],
    builder_jar_distributions=[],
    support_distributions=[],
    priority=0,
    library_configs=[
        mx_sdk_vm.LibraryConfig(
            use_modules='image',
            # Keep the library in the per-VM directory used by the JDK launcher.
            destination='svm/<lib:jvm>',
            jar_distributions=['substratevm:SVM_LIBJVM'],
            build_args=lib_jvm_build_args,
            jvm_library=True,
            headers=False,
            home_finder=False,
        ),
    ],
    jvm_configs=[{
        'configs': ['-svm KNOWN'],
        'priority': 3,  # 0 is invalid; < 0 prepends to the default configs; > 0 appends
    }],
    support_libraries_distributions=[],
    stability="experimental",
    jlink=False,
))

if os.environ.get('LIBJVM_IMAGE_AS_DEFAULT') == 'true':
    mx_sdk_vm.register_graalvm_component(mx_sdk_vm.GraalVmJreComponent(
        suite=suite,
        name='SubstrateVM java as default',
        short_name='svmjavad',
        dir_name='svm',
        license_files=[],
        third_party_license_files=[],
        dependencies=[],
        jar_distributions=[],
        builder_jar_distributions=[],
        support_distributions=[],
        priority=0,
        jvm_configs=[{
            'configs': ['-svm KNOWN'],
            'priority': -1,  # 0 is invalid; < 0 prepends to the default configs; > 0 appends
        }],
        support_libraries_distributions=[],
        stability="experimental",
        jlink=False,
    ))

def _native_image_utils_extra_jvm_args():
    packages = ['jdk.graal.compiler/jdk.graal.compiler.phases.common', 'jdk.internal.vm.ci/jdk.vm.ci.meta', 'jdk.internal.vm.ci/jdk.vm.ci.services', 'jdk.graal.compiler/jdk.graal.compiler.core.common.util']
    args = ['--add-exports=' + packageName + '=ALL-UNNAMED' for packageName in packages]
    if not mx_sdk_vm.jdk_enables_jvmci_by_default(get_jdk()):
        args.extend(['-XX:+UnlockExperimentalVMOptions', '-XX:+EnableJVMCI'])
    return args

mx_sdk_vm.register_graalvm_component(mx_sdk_vm.GraalVmJreComponent(
    suite=suite,
    name='Native Image Configure Tool',
    short_name='nic',
    dir_name='svm',
    license_files=[],
    third_party_license_files=[],
    dependencies=['ni'],
    support_distributions=[],
    launcher_configs=[
        mx_sdk_vm.LauncherConfig(
            use_modules='image',
            main_module='org.graalvm.nativeimage.configure',
            destination='bin/<exe:native-image-utils>',
            links=['bin/<exe:native-image-configure>'], # retain the previous name as a symlink
            jar_distributions=['substratevm:SVM_CONFIGURE'],
            main_class='com.oracle.svm.configure.ConfigurationTool',
            build_args=svm_experimental_options([
                '-H:-ParseRuntimeOptions',
                '-H:+TreatAllTypeReachableConditionsAsTypeReached',
            ]),
            extra_jvm_args=_native_image_utils_extra_jvm_args(),
            home_finder=False,
        )
    ],
    jlink=False,
    priority=10,
))


def run_helloworld_command(args, config, command_name, native_image_wrapper=None):
    parser = ArgumentParser(prog='mx ' + command_name)
    all_args = ['--output-path', '--javac-command', '--build-only', '--variant', '--list']
    masked_args = [_mask(arg, all_args) for arg in args]
    default_variant = list(_helloworld_variants.keys())[0]
    parser.add_argument(all_args[0], metavar='<output-path>', nargs=1, help='Path of the generated image', default=[svmbuild_dir(suite)])
    parser.add_argument(all_args[1], metavar='<javac-command>', help='A javac command to be used', default=mx.get_jdk().javac)
    parser.add_argument(all_args[2], action='store_true', help='Only build the native image')
    parser.add_argument(all_args[3], choices=_helloworld_variants.keys(), default=default_variant, help=f'The Hello World source code variant to use (default: {default_variant})')
    parser.add_argument(all_args[4], action='store_true', help='Print the Hello World source and exit')
    parser.add_argument('image_args', nargs='*', default=[])
    parsed = parser.parse_args(masked_args)
    javac_command = unmask(parsed.javac_command.split())
    output_path = unmask(parsed.output_path)[0]
    build_only = parsed.build_only
    image_args = unmask(parsed.image_args)
    if parsed.list:
        mx.log(_helloworld_variants[parsed.variant])
        return
    native_image_context_run(
        lambda native_image, a:
        _helloworld(native_image_wrapper(native_image) if native_image_wrapper else native_image, javac_command, output_path, build_only, a, variant=parsed.variant), unmask(image_args),
        config=config,
    )


@mx.command(suite_name=suite.name, command_name='debuginfotest', usage_msg='[options]')
def debuginfotest(args, config=None):
    """
    builds a debuginfo Hello native image and tests it with gdb.
    """
    parser = ArgumentParser(prog='mx debuginfotest')
    all_args = ['--output-path', '--build-only']
    masked_args = [_mask(arg, all_args) for arg in args]
    parser.add_argument(all_args[0], metavar='<output-path>', nargs=1, help='Path of the generated image', default=[svmbuild_dir()])
    parser.add_argument(all_args[1], action='store_true', help='Only build the native image')
    parser.add_argument('image_args', nargs='*', default=[])
    parsed = parser.parse_args(masked_args)
    output_path = unmask(parsed.output_path)[0]
    build_only = parsed.build_only
    native_image_context_run(
        lambda native_image, a:
            _debuginfotest(native_image, output_path, build_only, a), unmask(parsed.image_args),
        config=config
    )

@mx.command(suite_name=suite.name, command_name='layereddebuginfotest', usage_msg='[options]')
def layereddebuginfotest(args, config=None):
    """
    Builds a layered native image and tests it with gdb.
    Base layer: java.base
    App Layer: hello.Hello
    """
    parser = ArgumentParser(prog='mx layereddebuginfotest')
    all_args = ['--output-path', '--skip-base-layer']
    masked_args = [_mask(arg, all_args) for arg in args]
    parser.add_argument(all_args[0], metavar='<output-path>', nargs=1, help='Path of the generated image', default=[join(svmbuild_dir(), "layereddebuginfotest")])
    parser.add_argument(all_args[1], action='store_true', help='Skip building the base layer if it already exists')
    parser.add_argument('image_args', nargs='*', default=[])
    parsed = parser.parse_args(masked_args)
    output_path = unmask(parsed.output_path)[0]
    skip_base_layer = parsed.skip_base_layer
    native_image_context_run(
        lambda native_image, a:
        _layereddebuginfotest(native_image, output_path, skip_base_layer, a), unmask(parsed.image_args),
        config=config
    )

@mx.command(suite_name=suite.name, command_name='debuginfotestshared', usage_msg='[options]')
def debuginfotestshared(args, config=None):
    """
    builds a debuginfo ctutorial image but does not yet test it with gdb"
    """
    # set an explicit path to the source tree for the tutorial code
    sourcepath = mx.project('com.oracle.svm.tutorial').source_dirs()[0]
    all_args = svm_experimental_options(['-H:GenerateDebugInfo=1', '-H:+SourceLevelDebug', '-H:DebugInfoSourceSearchPath=' + sourcepath, '-H:-DeleteLocalSymbols']) + args
    # build and run the native image using debug info
    # ideally we ought to script a gdb run
    native_image_context_run(_cinterfacetutorial, all_args)

@mx.command(suite_name=suite.name, command_name='gdbdebughelperstest', usage_msg='[options]')
def gdbdebughelperstest(args, config=None):
    """
    builds and tests gdb-debughelpers.py with multiple native images with debuginfo
    """
    parser = ArgumentParser(prog='mx gdbdebughelperstest')
    all_args = ['--output-path']
    masked_args = [_mask(arg, all_args) for arg in args]
    parser.add_argument(all_args[0], metavar='<output-path>', nargs=1, help='Path of the generated image', default=[join(svmbuild_dir(), "gdbdebughelperstest")])
    parser.add_argument('image_args', nargs='*', default=[])
    parsed = parser.parse_args(masked_args)
    output_path = unmask(parsed.output_path)[0]
    native_image_context_run(
        lambda native_image, a:
            _gdbdebughelperstest(native_image, output_path, a), unmask(parsed.image_args),
        config=config
    )


@mx.command(suite.name, 'runtimedebuginfotest', 'Runs the runtime debuginfo generation test')
def runtimedebuginfotest(args, config=None):
    """
    runs a native image that compiles code and creates debug info at runtime.
    """
    parser = ArgumentParser(prog='mx runtimedebuginfotest')
    all_args = ['--output-path']
    masked_args = [_mask(arg, all_args) for arg in args]
    parser.add_argument(all_args[0], metavar='<output-path>', nargs=1, help='Path of the generated image', default=[join(svmbuild_dir(), "runtimedebuginfotest")])
    parser.add_argument('image_args', nargs='*', default=[])
    parsed = parser.parse_args(masked_args)
    output_path = unmask(parsed.output_path)[0]
    native_image_context_run(
        lambda native_image, a:
        _runtimedebuginfotest(native_image, output_path, a), unmask(parsed.image_args),
        config=config
    )


@mx.command(suite_name=suite.name, command_name='helloworld', usage_msg='[options]')
def helloworld(args, config=None):
    """
    builds a Hello, World! native image.
    """
    run_helloworld_command(args, config, "helloworld")


@mx.command(suite_name=suite.name, command_name='hellomodule')
def hellomodule(args):
    """
    builds a Hello, World! native image from a Java module.
    """

    def _bool_option_value(name, defaults):
        on = f"-H:+{name}"
        off = f"-H:-{name}"
        values = [arg for arg in args if arg in (on, off)]
        return values[-1] == on if values else defaults[name]

    def _assert_runtime_option_rejected(image, option):
        stdout = mx.LinesOutputCapture()
        stderr = mx.LinesOutputCapture()
        returncode = mx.run([image, option], out=stdout, err=stderr, nonZeroIsFatal=False)
        if returncode == 0:
            mx.abort(f"Expected {option} to be rejected by the non-Crema image")
        output = '\n'.join(stdout.lines + stderr.lines)
        expected = f"The option '{option}' is not supported by Native Image without runtime class loading"
        if expected not in output:
            mx.abort(f"Expected substring in output for {option} was not found:\nsubstring: {expected}\noutput: {output}")

    def _hosted_boolean_option_defaults(native_image):
        """
        Parses output of `--expert-options-all` to collect the defaults for each boolean hosted option.
        """
        defaults = {}
        lines = mx.LinesOutputCapture()
        # Force UTF-8 stream encodings so mx can decode the ± boolean marker on Windows.
        native_image(['-J-Dfile.encoding=UTF-8', '-J-Dstdout.encoding=UTF-8', '-J-Dstderr.encoding=UTF-8', '--expert-options-all'], out=lines, err=lines)
        option_pattern = re.compile(r'^\s*-H:±([A-Za-z0-9_]+)\b')
        default_pattern = re.compile(r'.* Default: ([+\-]) ')
        current_option = None
        for line in lines.lines:
            option_match = option_pattern.match(line)
            if option_match:
                current_option = option_match.group(1)
            default_match = default_pattern.search(line)
            if current_option and default_match:
                defaults[current_option] = default_match.group(1) == '+'
                current_option = None
        return defaults


    # Build a helloworld Java module with maven
    module_path = []
    proj_dir = join(suite.dir, 'src', 'native-image-module-tests', 'hello.lib')
    mx.run_maven(['-e', 'install'], cwd=proj_dir)
    module_path.append(join(proj_dir, 'target', 'hello-lib-1.0-SNAPSHOT.jar'))
    proj_dir = join(suite.dir, 'src', 'native-image-module-tests', 'hello.app')
    mx.run_maven(['-e', 'install'], cwd=proj_dir)
    module_path.append(join(proj_dir, 'target', 'hello-app-1.0-SNAPSHOT.jar'))
    runtime_module_path = list(module_path)
    proj_dir = join(suite.dir, 'src', 'native-image-module-tests', 'hello.runtime')
    mx.run_maven(['-e', 'install'], cwd=proj_dir)
    runtime_module_path.append(join(proj_dir, 'target', 'hello-runtime-1.0-SNAPSHOT.jar'))
    with native_image_context(hosted_assertions=False) as native_image:
        boolean_option_defaults = _hosted_boolean_option_defaults(native_image)
        module_path_sep = ';' if mx.is_windows() else ':'
        runtime_class_loading = _bool_option_value('RuntimeClassLoading', boolean_option_defaults)
        strict_runtime_java_options = _bool_option_value('StrictRuntimeJavaOptions', boolean_option_defaults)

        def moduletest_args(modules, *, on_jvm, extra_args=None):
            return (['-ea'] if on_jvm or not strict_runtime_java_options else []) + (extra_args or []) + [
                '--add-exports=moduletests.hello.lib_\u00fc/hello.privateLib=moduletests.hello.app',
                '--add-opens=moduletests.hello.lib_\u00fc/hello.privateLib2=moduletests.hello.app',
                '-p', module_path_sep.join(modules), '-m', 'moduletests.hello.app'
            ]

        moduletest_run_args = moduletest_args(module_path, on_jvm=True)
        mx.log('Running module-tests on JVM:')
        build_dir = join(svmbuild_dir(), 'hellomodule')
        mx.run([
            # On Windows, java is always an .exe, never a .cmd symlink
            join(_vm_home(None), 'bin', mx.exe_suffix('java')),
            ] + moduletest_run_args)
        if runtime_class_loading:
            mx.log('Running module-tests on JVM with runtime module path:')
            runtime_module_path_jvm_args = ['-Dsvm.test.expectRuntimeModulePathFallback=true']
            if runtime_class_loading:
                runtime_module_path_jvm_args.append('-Dsvm.test.expectRuntimeDefinedModuleLayer=true')
            mx.run([
                # On Windows, java is always an .exe, never a .cmd symlink
                join(_vm_home(None), 'bin', mx.exe_suffix('java')),
                ] + moduletest_args(runtime_module_path, on_jvm=True, extra_args=runtime_module_path_jvm_args))

        # Build module into native image
        moduletest_run_args = moduletest_args(module_path, on_jvm=False)
        mx.log('Building image from java modules: ' + str(module_path))
        moduletest_build_args = list(moduletest_run_args)
        if runtime_class_loading:
            # Assert that QName is loaded from the runtime JRT filesystem by
            # runtime-loaded code, not made AOT-reachable in the image build.
            moduletest_build_args = svm_experimental_options(['-H:AbortOnTypeReachable=javax.xml.namespace.QName']) + moduletest_build_args
        built_image = native_image(
            ['--verbose'] + svm_experimental_options(['-H:Path=' + build_dir]) + args + moduletest_build_args
        )
        mx.log('Running image ' + built_image + ' built from module without runtime module path:')
        runtime_ea = ["-ea"] if "-ea" not in moduletest_build_args else []
        mx.run([built_image] + runtime_ea)
        if runtime_class_loading:
            mx.log('Running image ' + built_image + ' built from module with runtime module path:')
            runtime_module_path_args = [built_image] + runtime_ea + ['-Dsvm.test.expectRuntimeModulePathFallback=true']
            runtime_module_path_args.append('-Dsvm.test.expectRuntimeDefinedModuleLayer=true')
            runtime_module_path_args.append('-Djava.home=' + _vm_home(None))
            runtime_module_path_args.append('--module-path=' + module_path_sep.join(runtime_module_path))
            mx.run(runtime_module_path_args)
        elif _bool_option_value('StrictRuntimeJavaOptions', boolean_option_defaults):
            # Verify that Crema-only runtime options fail clearly in a non-Crema image.
            _assert_runtime_option_rejected(built_image, '--module-path=unused')
            _assert_runtime_option_rejected(built_image, '-Xbootclasspath/a:unused')


@mx.command(suite.name, 'cinterfacetutorial', 'Runs the ')
def cinterfacetutorial(args):
    """
    runs all tutorials for the C interface.
    """
    native_image_context_run(_cinterfacetutorial, args)


# The platform and Graal modules of a small JDK that can run the image builder: no java.se and no
# java.sql, which is what a distribution that ships a slimmed-down JDK (rather than a full one)
# would leave out. jlink adds whatever these require.
_small_jdk_modules = [
    'java.base',
    'java.compiler',
    'java.instrument',
    'java.logging',
    'java.management',
    'jdk.graal.compiler',
    'jdk.graal.compiler.management',
    'jdk.graal.compiler.options',
    'jdk.internal.vm.ci',
    'jdk.jfr',
    'jdk.management',
    'jdk.management.jfr',
    'jdk.zipfs',
    'org.graalvm.collections',
    'org.graalvm.nativeimage',
    'org.graalvm.nativeimage.libgraal',
    'org.graalvm.polyglot',
    'org.graalvm.truffle.compiler',
    'org.graalvm.word',
]


def _build_small_jdk(vm_home, output_dir, modules):
    """
    Builds a small JDK that can run native-image, from the GraalVM at vm_home: a jlink image of the
    given modules, plus the native-image launcher and the lib directories the launcher needs. The
    builder's own modules stay on their module path in lib/svm/builder, as in the GraalVM, and are
    resolved against the small JDK when native-image starts. lib/truffle is copied too: the driver
    adds the Truffle runtime to the builder module path if it is there.
    """
    if exists(output_dir):
        mx.rmtree(output_dir)
    mx_util.ensure_dir_exists(dirname(output_dir))
    mx.run([join(vm_home, 'bin', mx.exe_suffix('jlink')),
            '--module-path', join(vm_home, 'jmods'),
            '--add-modules', ','.join(modules),
            '--output', output_dir])
    for lib_dir in ('graalvm', 'svm', 'static', 'truffle'):
        source = join(vm_home, 'lib', lib_dir)
        if exists(source):
            shutil.copytree(source, join(output_dir, 'lib', lib_dir), symlinks=False)
    # Preserve the relative symlink on Unix or the .cmd wrapper on Windows.
    launcher = mx.cmd_suffix('native-image')
    shutil.copy2(join(vm_home, 'bin', launcher), join(output_dir, 'bin', launcher), follow_symlinks=False)
    return output_dir


def _smalljdktest(args):
    """
    Builds a small JDK without java.sql from the GraalVM, and builds and runs a hello world image
    with the native-image of that small JDK. The image builder must not need java.sql.
    """
    vm_home = _vm_home(None)
    small_jdk = _build_small_jdk(vm_home, join(svmbuild_dir(), 'small-jdk'), _small_jdk_modules)

    listed = mx.OutputCapture()
    mx.run([join(small_jdk, 'bin', mx.exe_suffix('java')), '--list-modules'], out=listed)
    modules = [line.split('@')[0] for line in listed.data.splitlines()]
    for excluded in ('java.sql', 'java.xml'):
        if excluded in modules:
            mx.abort('The small JDK contains ' + excluded + ', so it does not test that the builder can do without it.')

    build_dir = join(svmbuild_dir(), 'small-jdk-hello')
    if exists(build_dir):
        mx.rmtree(build_dir)
    mx_util.ensure_dir_exists(build_dir)
    with open(join(build_dir, 'HelloWorld.java'), 'w', encoding='utf-8') as source:
        source.write('public class HelloWorld { public static void main(String[] args) { System.out.println("Hello from a small JDK"); } }\n')
    mx.run([join(vm_home, 'bin', mx.exe_suffix('javac')), '-d', build_dir, join(build_dir, 'HelloWorld.java')])

    with native_image_context(hosted_assertions=False, native_image_cmd=join(small_jdk, 'bin', mx.cmd_suffix('native-image'))) as native_image:
        native_image(['-cp', build_dir, '-o', join(build_dir, 'helloworld'), 'HelloWorld'] + args)
    output = mx.OutputCapture()
    mx.run([join(build_dir, mx.exe_suffix('helloworld'))], out=output)
    if output.data.strip() != 'Hello from a small JDK':
        mx.abort('Unexpected output of the image built with the small JDK: ' + output.data)


@mx.command(suite.name, 'smalljdktest', 'Runs native-image from a small JDK without java.sql')
def smalljdktest(args):
    """
    builds a small JDK without java.sql from the GraalVM and builds a hello world image with it.
    """
    _smalljdktest(args)


def _sqlmoduletest(native_image, args=None):
    """
    Builds and runs an application module that requires java.sql, with the native-image of the
    GraalVM. java.sql is a system module that the image builder itself does not require (see
    `smalljdktest`), so the driver has to add it to the builder's boot layer for the application.
    """
    args = [] if args is None else args
    build_dir = join(svmbuild_dir(), 'sql-module')
    if exists(build_dir):
        mx.rmtree(build_dir)
    module_dir = join(build_dir, 'src', 'sqlapp')
    package_dir = join(module_dir, 'example')
    mx_util.ensure_dir_exists(package_dir)
    with open(join(module_dir, 'module-info.java'), 'w', encoding='utf-8') as source:
        source.write('module sqlapp {\n    requires java.sql;\n}\n')
    with open(join(package_dir, 'Main.java'), 'w', encoding='utf-8') as source:
        source.write('package example;\n'
                     'public class Main {\n'
                     '    public static void main(String[] args) {\n'
                     '        System.out.println(java.sql.Date.valueOf("2026-09-24").toLocalDate());\n'
                     '    }\n'
                     '}\n')
    modules_dir = join(build_dir, 'modules')
    mx_util.ensure_dir_exists(modules_dir)
    mx.run([join(_vm_home(None), 'bin', mx.exe_suffix('javac')), '-d', join(modules_dir, 'sqlapp'),
            join(module_dir, 'module-info.java'), join(package_dir, 'Main.java')])

    image = join(build_dir, 'sqlapp')
    native_image(['--module-path', modules_dir, '--module', 'sqlapp/example.Main', '-o', image] + args)
    output = mx.OutputCapture()
    mx.run([image], out=output)
    if output.data.strip() != '2026-09-24':
        mx.abort('Unexpected output of the image built from the module that requires java.sql: ' + output.data)


@mx.command(suite.name, 'sqlmoduletest', 'Builds an image from an application module that requires java.sql')
def sqlmoduletest(args):
    """
    builds and runs an image from an application module that requires java.sql.
    """
    native_image_context_run(_sqlmoduletest, args)


@mx.command(suite.name, 'javaagenttest', 'Runs tests for java agent with native image')
def java_agent_test(args):
    def build_and_run(args, binary_path, native_image, agents, agents_arg):
        test_cp = os.pathsep.join([classpath('com.oracle.svm.test')] + agents)
        native_agent_premain_options = ['-XXpremain:com.oracle.svm.test.javaagent.agent1.TestJavaAgent1:test.agent1=true', '-XXpremain:com.oracle.svm.test.javaagent.agent2.TestJavaAgent2:test.agent2=true']
        image_args = ['-cp', test_cp, '-J-ea', '-J-esa', '-H:+ReportExceptionStackTraces', '-H:Class=com.oracle.svm.test.javaagent.AgentTest']
        native_image(image_args + svm_experimental_options(['-H:PremainClasses=' + agents_arg]) + ['-o', binary_path] + args)
        mx.run([binary_path] + native_agent_premain_options)

    def build_and_test_java_agent_image(native_image, args):
        args = [] if args is None else args
        build_dir = join(svmbuild_dir(), 'javaagenttest')

        # clean / create output directory
        if exists(build_dir):
            mx.rmtree(build_dir)
        mx_util.ensure_dir_exists(build_dir)
        with mx.TempDir() as tmp_dir:
            test_classpath = mx.dependency('com.oracle.svm.test').classpath_repr()
            # Create agent jar files
            # Note: we are not using MX here to avoid polluting the suite.py and requiring extra build flags
            mx.log("Building agent jars from " + test_classpath)
            agents = []
            for i in range(1, 2):
                agent = join(tmp_dir, f"testagent{i}.jar")
                agent_test_classpath = join(test_classpath, 'com', 'oracle', 'svm', 'test', 'javaagent', 'agent' + str(i))
                class_list = [join(test_classpath, 'com', 'oracle', 'svm', 'test', 'javaagent', 'agent' + str(i), f) for f in os.listdir(agent_test_classpath) if os.path.isfile(os.path.join(agent_test_classpath, f)) and f.endswith(".class")]
                mx.run([mx.get_jdk().jar, 'cmf', join(test_classpath, 'resources', 'javaagent' + str(i), 'MANIFEST.MF'), agent] + class_list, cwd = tmp_dir)
                agents.append(agent)

            mx.log("Building images with different agent orders ")
            build_and_run(args, join(tmp_dir, 'agenttest1'), native_image, agents,'com.oracle.svm.test.javaagent.agent1.TestJavaAgent1,com.oracle.svm.test.javaagent.agent2.TestJavaAgent2')

            # Switch the premain sequence of agent1 and agent2
            build_and_run(args, join(tmp_dir, 'agenttest2'), native_image, agents, 'com.oracle.svm.test.javaagent.agent2.TestJavaAgent2,com.oracle.svm.test.javaagent.agent1.TestJavaAgent1')

    native_image_context_run(build_and_test_java_agent_image, args)


@mx.command(suite.name, 'clinittest', 'Runs the ')
def clinittest(args):
    def build_and_test_clinittest_image(native_image, args):
        args = [] if args is None else args
        test_cp = classpath('com.oracle.svm.test')
        build_dir = join(svmbuild_dir(), 'clinittest')

        # clean / create output directory
        if exists(build_dir):
            mx.rmtree(build_dir)
        mx_util.ensure_dir_exists(build_dir)

        # Build and run the example
        binary_path = join(build_dir, 'clinittest')
        native_image([
                '-cp', test_cp,
                '-J--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED',
                '-J-ea', '-J-esa',
                '-o', binary_path,
                '-H:+ReportExceptionStackTraces',
                '-H:Class=com.oracle.svm.test.clinit.TestClassInitialization',
                '--initialize-at-run-time=com.oracle.svm.test.clinit',
                '-H:ConfigurationFileDirectories=' + join(suite.dir, 'src', 'com.oracle.svm.test', 'src', 'com', 'oracle', 'svm', 'test', 'clinit', 'typereached'),
                '--features=com.oracle.svm.test.clinit.TestClassInitializationFeature',
            ] + svm_experimental_options([
                '-H:+PrintClassInitialization',
            ]) + args)
        mx.run([binary_path])

        # Check the reports for initialized classes
        def check_class_initialization(classes_file_name):
            classes_file = os.path.join(build_dir, 'reports', classes_file_name)
            wrongly_initialized_lines = []

            def checkLine(line, marker, init_kind, msg, wrongly_initialized_lines):
                if marker + "," in line and not ((init_kind + ",") in line and msg in line):
                    wrongly_initialized_lines += [(line,
                                                   "Classes marked with " + marker + " must have init kind " + init_kind + " and message " + msg)]
            with open(classes_file, encoding='utf-8') as f:
                for line in f:
                    checkLine(line, "MustBeSimulated", "SIMULATED", "classes are initialized at run time by default", wrongly_initialized_lines)
                    checkLine(line, "MustBeDelayed", "RUN_TIME", "classes are initialized at run time by default", wrongly_initialized_lines)

                if len(wrongly_initialized_lines) > 0:
                    msg = ""
                    for (line, error) in wrongly_initialized_lines:
                        msg += "In line \n" + line + error + "\n"
                    mx.abort("Error in initialization reporting:\n" + msg)

        reports = os.listdir(os.path.join(build_dir, 'reports'))
        all_classes_file = next(report for report in reports if report.startswith('class_initialization_report'))

        check_class_initialization(all_classes_file)

    native_image_context_run(build_and_test_clinittest_image, args)

class NoJlinkModuleInfoCompilationParticipant:

    def __init__(self, dist, module_name):
        self.dist = dist
        self.module_name = module_name

    # Upgrade module path for compilation of module-info.java files when not using jmods from the JDK
    def __process__(self, module_desc):
        """
        :param module_desc: The JavaModuleDescriptor for this distribution
        :rtype: list of strings with extra javac arguments
        """
        def safe_path_arg(p):
            r"""
            Return `p` with all `\` characters replaced with `\\`, all spaces replaced
            with `\ ` and the result enclosed in double quotes.
            """
            return '"' + p.replace('\\', '\\\\').replace(' ', '\\ ')  + '"'
        graal_mod = None
        for m in module_desc.modulepath:
            if m.name == self.module_name:
                graal_mod = m
                break
        if graal_mod:
            return [ '--upgrade-module-path=' + safe_path_arg(graal_mod.jarpath) ]
        return []


class SubstrateJvmFuncsFallbacksBuilder(mx.Project):
    def __init__(self, suite, name, deps, workingSets, theLicense, **kwArgs):
        mx.Project.__init__(self, suite, name, None, [], deps, workingSets, suite.dir, theLicense, **kwArgs)

    def getBuildTask(self, args):
        return JvmFuncsFallbacksBuildTask(self, args, 1)

class JvmFuncsFallbacksBuildTask(mx.BuildTask):
    def __init__(self, subject, args, parallelism):
        super().__init__(subject, args, parallelism)

        libjvm = mx.dependency('substratevm:com.oracle.svm.native.jvm.' + ('windows' if mx.is_windows() else 'posix'))

        try:
            # Remove any remaining leftover src_gen subdirs in native_project_dir
            native_project_src_gen_dir = join(libjvm.dir, 'src', 'src_gen')
            if exists(native_project_src_gen_dir):
                mx.rmtree(native_project_src_gen_dir)
        except OSError:
            pass

        self.jvm_funcs_path = join(libjvm.dir, 'src', 'JvmFuncs.c')
        self.jvm_fallbacks_path = join(self.subject.get_output_root(), 'gensrc', 'JvmFuncsFallbacks.c')
        self.register_in_libjvm(libjvm)

        staticlib_path = ['lib', 'static', mx.get_os() + '-' + mx.get_arch()]
        if mx.is_linux():
            libc = mx.get_os_variant()
            # Assume we are running under glibc by default for now.
            staticlib_path = staticlib_path + [libc if libc else 'glibc']
        # Allow older labsjdk versions to work
        if not exists(join(mx_compiler.jdk.home, *staticlib_path)):
            staticlib_path = ['lib']

        staticlib_wildcard = staticlib_path + [mx_subst.path_substitutions.substitute('<staticlib:*>')]
        staticlib_wildcard_path = join(mx_compiler.jdk.home, *staticlib_wildcard)

        self.staticlibs = glob(staticlib_wildcard_path)

    # Needed because SubstrateJvmFuncsFallbacksBuilder.getBuildTask gets called from mx.clean and mx.build
    registered_in_libjvm = False

    def register_in_libjvm(self, libjvm):
        if not JvmFuncsFallbacksBuildTask.registered_in_libjvm:
            JvmFuncsFallbacksBuildTask.registered_in_libjvm = True
            # Ensure generated JvmFuncsFallbacks.c will be part of the generated libjvm
            libjvm.c_files.append(self.jvm_fallbacks_path)

    def newestOutput(self):
        return mx.TimeStampFile(self.jvm_fallbacks_path)

    def needsBuild(self, newestInput):
        sup = super().needsBuild(newestInput)
        if sup[0]:
            return sup

        outfile = self.newestOutput()
        if not outfile.timestamp:
            return True, outfile.path + ' does not exist'

        if not self.staticlibs:
            mx.abort('Please use a JDK that contains static JDK libraries.\n'
                     + 'See: https://github.com/oracle/graal/tree/master/substratevm#quick-start')

        infile = mx.TimeStampFile.newest([self.jvm_funcs_path] + self.staticlibs)
        needs_build = infile.isNewerThan(outfile)
        return needs_build, infile.path + ' is newer than ' + outfile.path

    def build(self):

        def collect_missing_symbols():
            symbols = set()

            def collect_symbols_fn(symbol_prefix):
                def collector(line):
                    if not line or line.isspace():
                        return
                    try:
                        mx.logvv('Processing line: ' + line.rstrip())
                        line_tokens = line.split()
                        if mx.is_windows():
                            # Windows dumpbin /SYMBOLS output
                            # 030 00000000 UNDEF  notype ()    External     | JVM_GetArrayLength
                            found_undef = line_tokens[2] == 'UNDEF'
                        elif mx.is_darwin():
                            # Darwin nm
                            #                  U _JVM_InitStackTraceElement
                            found_undef = line_tokens[0].upper() == 'U'
                        else:
                            # Linux objdump objdump --wide --syms
                            # 0000000000000000         *UND*	0000000000000000 JVM_InitStackTraceElement
                            found_undef = line_tokens[1] == '*UND*'
                        if found_undef:
                            symbol_candiate = line_tokens[-1]
                            mx.logvv('Found undefined symbol: ' + symbol_candiate)
                            platform_prefix = '_' if mx.is_darwin() else ''
                            if symbol_candiate.startswith(platform_prefix + symbol_prefix):
                                mx.logv('Pick symbol: ' + symbol_candiate)
                                symbols.add(symbol_candiate[len(platform_prefix):])
                    except:
                        mx.logvv('Skipping line: ' + line.rstrip())
                return collector

            symbol_dump_command = ''
            if mx.is_windows():
                symbol_dump_command = 'dumpbin /SYMBOLS'
            elif mx.is_darwin():
                symbol_dump_command = 'nm'
            elif mx.is_linux():
                symbol_dump_command = 'objdump --wide --syms'
            else:
                mx.abort('gen_fallbacks not supported on ' + sys.platform)

            seen_gnu_property_type_5_warnings = False
            def suppress_gnu_property_type_5_warnings(line):
                nonlocal seen_gnu_property_type_5_warnings
                if 'unsupported GNU_PROPERTY_TYPE (5)' not in line:
                    mx.log_error(line.rstrip())
                elif not seen_gnu_property_type_5_warnings:
                    mx.log_error(line.rstrip())
                    mx.log_error('(suppressing all further warnings about "unsupported GNU_PROPERTY_TYPE (5)")')
                    seen_gnu_property_type_5_warnings = True

            for staticlib_path in self.staticlibs:
                mx.logv('Collect from : ' + staticlib_path)
                mx.run(symbol_dump_command.split() + [staticlib_path], out=collect_symbols_fn('JVM_'), err=suppress_gnu_property_type_5_warnings)

            if len(symbols) == 0:
                mx.abort('Could not find any unresolved JVM_* symbols in static JDK libraries')
            return symbols

        def collect_implementations():
            impls = set()

            def collect_impls_fn(symbol_prefix):
                def collector(line):
                    if not line or line.isspace():
                        return
                    mx.logvv('Processing line: ' + line.rstrip())
                    # JNIEXPORT void JNICALL JVM_DefineModule(JNIEnv *env, jobject module, jboolean is_open, jstring version
                    tokens = line.split()
                    try:
                        index = tokens.index('JNICALL')
                        name_part = tokens[index + 1]
                        if name_part.startswith(symbol_prefix):
                            impl_name = name_part.split('(')[0].rstrip()
                            mx.logv('Found matching implementation: ' + impl_name)
                            impls.add(impl_name)
                    except:
                        mx.logvv('Skipping line: ' + line.rstrip())
                return collector

            with open(self.jvm_funcs_path, encoding='utf-8') as f:
                collector = collect_impls_fn('JVM_')
                for line in f:
                    collector(line)

            if len(impls) == 0:
                mx.abort('Could not find any implementations for JVM_* symbols in JvmFuncs.c')
            return impls

        def write_fallbacks(required_fallbacks, jvm_fallbacks_path):
            try:
                new_fallback = StringIO()
                new_fallback.write('/* Fallback implementations autogenerated by mx_substratevm.py */\n\n')
                new_fallback.write('#include <stdlib.h>\n')
                new_fallback.write('#include <jni.h>\n')
                jnienv_function_stub = '''
JNIEXPORT jobject JNICALL {0}(JNIEnv *env) {{
    (*env)->FatalError(env, "{0} called:  Unimplemented");
    return NULL;
}}
'''
                plain_function_stub = '''
JNIEXPORT void JNICALL {0}() {{
    fprintf(stderr, "{0} called:  Unimplemented\\n");
    abort();
}}
'''
                noJNIEnvParam = [
                    'JVM_GC',
                    'JVM_ActiveProcessorCount',
                    'JVM_GetInterfaceVersion',
                    'JVM_GetManagement',
                    'JVM_IsSupportedJNIVersion',
                    'JVM_MaxObjectInspectionAge',
                    'JVM_NativePath',
                    'JVM_ReleaseUTF',
                    'JVM_SupportsCX8',
                    'JVM_BeforeHalt', 'JVM_Halt',
                    'JVM_LoadLibrary', 'JVM_UnloadLibrary', 'JVM_FindLibraryEntry',
                    'JVM_FindSignal', 'JVM_RaiseSignal', 'JVM_RegisterSignal',
                    'JVM_FreeMemory', 'JVM_MaxMemory', 'JVM_TotalMemory',
                    'JVM_RawMonitorCreate', 'JVM_RawMonitorDestroy', 'JVM_RawMonitorEnter', 'JVM_RawMonitorExit'
                ]

                for name in required_fallbacks:
                    function_stub = plain_function_stub if name in noJNIEnvParam else jnienv_function_stub
                    new_fallback.write(function_stub.format(name))

                same_content = False
                if exists(jvm_fallbacks_path):
                    with open(jvm_fallbacks_path, encoding='utf-8') as old_fallback:
                        if old_fallback.read() == new_fallback.getvalue():
                            same_content = True
                if same_content:
                    mx.TimeStampFile(jvm_fallbacks_path).touch()
                else:
                    mx_util.ensure_dir_exists(dirname(jvm_fallbacks_path))
                    with open(jvm_fallbacks_path, mode='w', encoding='utf-8') as new_fallback_file:
                        new_fallback_file.write(new_fallback.getvalue())
                        mx.log('Updated ' + jvm_fallbacks_path)
            finally:
                if new_fallback:
                    new_fallback.close()

        required_fallbacks = collect_missing_symbols() - collect_implementations()
        write_fallbacks(sorted(required_fallbacks), self.jvm_fallbacks_path)

    def clean(self, forBuild=False):
        gen_src_dir = dirname(self.jvm_fallbacks_path)
        if exists(gen_src_dir):
            mx.rmtree(gen_src_dir)

    def __str__(self):
        return f'JvmFuncsFallbacksBuildTask {self.subject}'


class StaticLibrarySymbolsBuilder(mx.ArchivableProject, ABC):
    def __init__(self, suite, name, deps, workingSets, theLicense, **kwArgs):
        mx.ArchivableProject.__init__(self, suite, name, deps, workingSets, theLicense, **kwArgs)

    def archive_prefix(self):
        return ''

    def output_dir(self):
        return self.get_output_root()

    def isPlatformDependent(self):
        return True

    @abstractmethod
    def _static_lib_root(self):
        pass

    def _static_libs(self, recursive=True):
        static_lib_root = self._static_lib_root()
        if not exists(static_lib_root):
            return []
        pattern = mx.add_lib_prefix('*') + mx.add_static_lib_suffix('')
        if recursive:
            pattern = join('**', pattern)
        return sorted(glob(join(static_lib_root, pattern), recursive=recursive))

    def _dependency_static_libs(self):
        return self._static_libs()

    @abstractmethod
    def _manifest_path(self, static_lib):
        pass

    def _static_lib_root_file(self):
        return join(self.get_output_root(), 'static_lib_root')

    def getResults(self):
        return [self._manifest_path(static_lib) for static_lib in self._static_libs()]

    def getBuildTask(self, args):
        return StaticLibrarySymbolsBuildTask(self, args)

    def _dynamic_lib(self, static_lib):
        """Return the dynamic counterpart used to derive dependencies, if one exists."""
        return None

    def _require_dynamic_lib_for_symbols(self):
        """Whether JNI symbols are invalid when no dynamic counterpart can be found."""
        return False

    def _validate_dependencies(self, dependencies):
        """Validate dependencies before they are written to the manifest."""

    def _symbol_prefixes(self, static_lib):
        return ('JNI_OnLoad_', 'JNI_OnUnload_', 'Java_')


class BaseJDKStaticLibrarySymbolsBuilder(StaticLibrarySymbolsBuilder):
    def __init__(self, project_suite=suite, name='jdk-static-library-symbols', deps=None, workingSets=None, theLicense=None, **kwArgs):
        super().__init__(project_suite, name, deps or [], workingSets, theLicense, **kwArgs)

    def _has_dedicated_static_lib_root(self):
        return exists(join(mx_sdk_vm.base_jdk().home, 'lib', 'static'))

    def _static_lib_root(self):
        jdk_lib_root = join(mx_sdk_vm.base_jdk().home, 'lib')
        static_lib_root = join(jdk_lib_root, 'static')
        return static_lib_root if self._has_dedicated_static_lib_root() else jdk_lib_root

    def _base_jdk_static_libs(self, include_jvm):
        static_libs = super()._static_libs(recursive=self._has_dedicated_static_lib_root())
        if include_jvm:
            return static_libs
        jvm_library = mx.add_static_lib_suffix(mx.add_lib_prefix('jvm'))
        return [
            static_lib
            for static_lib in static_libs
            if os.path.basename(static_lib) != jvm_library
        ]

    def _static_libs(self):
        return self._base_jdk_static_libs(include_jvm=False)

    def _dependency_static_libs(self):
        # Keep the Base JDK jvm archive visible while deriving dependency edges. Native Image
        # provides the archive that satisfies those dependencies at link time.
        return self._base_jdk_static_libs(include_jvm=True)

    def _manifest_path(self, static_lib):
        relative_path = os.path.relpath(static_lib, self._static_lib_root())
        if self._has_dedicated_static_lib_root():
            return join(self.get_output_root(), 'static', relative_path + '.symbols')
        return join(self.get_output_root(), relative_path + '.symbols')

    def _dynamic_lib_root(self):
        return mx_sdk_vm.base_jdk().home

    def _dynamic_lib(self, static_lib):
        # Convert the platform-specific static filename back to its logical library name and
        # then to the corresponding dynamic filename (for example, libjava.a -> libjava.so).
        static_name = os.path.basename(static_lib)
        prefix = mx.add_lib_prefix('')
        suffix = mx.add_static_lib_suffix('')
        assert static_name.startswith(prefix) and static_name.endswith(suffix)
        library_name = static_name[len(prefix):-len(suffix)]
        dynamic_name = mx.add_lib_suffix(mx.add_lib_prefix(library_name))
        jdk_home = self._dynamic_lib_root()
        # Unix JDK libraries normally live below lib, whereas Windows DLLs live below bin.
        # The server variants are needed for libjvm.so, libjvm.dylib, and jvm.dll.
        for directory in ('lib', join('lib', 'server'), 'bin', join('bin', 'server')):
            candidate = join(jdk_home, directory, dynamic_name)
            if os.path.isfile(candidate):
                return candidate
        return None

    def _require_dynamic_lib_for_symbols(self):
        return True

    def _symbol_prefixes(self, static_lib):
        prefixes = super()._symbol_prefixes(static_lib)
        if os.path.basename(static_lib) == mx.add_static_lib_suffix(mx.add_lib_prefix('java')):
            # These entry points are needed by JDK libraries that dynamically link against
            # libjava. When libjava is linked statically, a shim re-exports them from the image.
            prefixes += (
                'JDK_', 'JNU_', 'jio_', 'GetStringPlatformChars', 'getErrorString',
                'getEncodingFromLangID', 'getJavaIDFromLangID',
            )
        return prefixes


class SVMStaticLibrarySymbolsBuilder(StaticLibrarySymbolsBuilder):
    # The SVM libjvm archive is a Native Image replacement, not the static variant of a JDK
    # dynamic library. It intentionally has a symbol-only manifest and no matching dynamic
    # library from which dependencies could be inferred.
    def __init__(self):
        self.native_jvm_project_name = 'com.oracle.svm.native.jvm.windows' if mx.is_windows() else 'com.oracle.svm.native.jvm.posix'
        super().__init__(suite, 'svm-static-library-symbols', [self.native_jvm_project_name], None, None)

    def _static_lib_root(self):
        return mx.project(self.native_jvm_project_name).get_output_root()

    def _manifest_path(self, static_lib):
        relative_path = os.path.relpath(static_lib, self._static_lib_root())
        return join(self.get_output_root(), relative_path + '.symbols')

    def _validate_dependencies(self, dependencies):
        assert not dependencies, 'SVM static library manifests must not contain dependencies'

    def _symbol_prefixes(self, static_lib):
        # JDK dynamic libraries resolve these entry points in the SVM libjvm replacement.
        return super()._symbol_prefixes(static_lib) + ('JVM_', 'jio_')


class StaticLibrarySymbolsBuildTask(mx.ArchivableBuildTask):
    # Version 2 extends the original symbol-only files with "dependency:<library>" records.
    # Version 3 adds the JVM and Java ABI symbols needed by dynamically loaded JDK libraries.
    # Version 4 retains jvm dependency records without generating a Base JDK jvm manifest.
    # Keeping the format version in the project stamp invalidates old manifests exactly once.
    manifest_format_version = '4'
    dependency_prefix = 'dependency:'

    def __init__(self, subject, args):
        mx.ArchivableBuildTask.__init__(self, subject, args, 1)

    def __str__(self):
        return 'Building static library symbol manifests'

    def newestOutput(self):
        results = self.subject.getResults()
        if not results:
            return mx.TimeStampFile(join(self.subject.get_output_root(), 'empty'))
        return mx.TimeStampFile.newest(results)

    def buildForbidden(self):
        if isinstance(self.subject, SVMStaticLibrarySymbolsBuilder) and not self.args.native:
            return True
        return super().buildForbidden()

    def needsBuild(self, newestInput):
        static_libs = self.subject._static_libs()
        if not static_libs:
            return False, None
        static_lib_root_file = self.subject._static_lib_root_file()
        if not exists(static_lib_root_file):
            return True, static_lib_root_file + ' does not exist'
        with open(static_lib_root_file, encoding='utf-8') as root_file:
            if root_file.read() != self._static_lib_root_file_content():
                return True, 'static library root or manifest format changed'
        for static_lib in static_libs:
            manifest = self.subject._manifest_path(static_lib)
            if not exists(manifest):
                return True, manifest + ' does not exist'
            if mx.TimeStampFile(static_lib).isNewerThan(mx.TimeStampFile(manifest)):
                return True, static_lib + ' is newer than ' + manifest
            dynamic_lib = self.subject._dynamic_lib(static_lib)
            # A nonempty Base JDK manifest cannot be reused after its dynamic counterpart
            # disappears: rebuilding will either clear a non-JNI manifest or report that JNI
            # symbols exist without dependency metadata.
            if dynamic_lib is None and self.subject._require_dynamic_lib_for_symbols() and os.path.getsize(manifest) != 0:
                return True, static_lib + ' has manifest content but no matching dynamic library'
            if dynamic_lib is not None and mx.TimeStampFile(dynamic_lib).isNewerThan(mx.TimeStampFile(manifest)):
                return True, dynamic_lib + ' is newer than ' + manifest
        return False, None

    def build(self):
        output_root = self.subject.get_output_root()
        mx_util.ensure_dir_exists(output_root)
        with open(self.subject._static_lib_root_file(), mode='w', encoding='utf-8') as root_file:
            root_file.write(self._static_lib_root_file_content())
        for static_lib in self.subject._static_libs():
            self._write_manifest(static_lib, self.subject._manifest_path(static_lib))

    def _static_lib_root_file_content(self):
        return self.subject._static_lib_root() + '\n' + self.manifest_format_version

    def clean(self, forBuild=False):
        output_root = self.subject.get_output_root()
        if exists(output_root):
            mx.rmtree(output_root)

    def _write_manifest(self, static_lib, manifest):
        symbols = self._collect_symbols(static_lib)
        if os.path.basename(static_lib) == mx.add_static_lib_suffix(mx.add_lib_prefix('java')):
            # The JDK excludes these libjava exports from STATIC_BUILD. Native Image provides
            # their implementations in its static jvm library.
            symbols.update(('jio_fprintf', 'jio_snprintf'))
            if mx.is_windows():
                # Windows zip.dll imports these non-prefixed entry points from java.dll.
                symbols.update(('getPrefixed', 'handleLseek', 'handleRead'))
        elif os.path.basename(static_lib) == mx.add_static_lib_suffix(mx.add_lib_prefix('jvm')) and isinstance(self.subject, SVMStaticLibrarySymbolsBuilder):
            # These entry points are implemented by Native Image and exported through the jvm
            # shim, but they are not native symbols in Native Image's static jvm library.
            symbols.update(('JNI_CreateJavaVM', 'JNI_GetCreatedJavaVMs', 'JNI_GetDefaultJavaVMInitArgs'))
            if mx.is_windows():
                # The public entry point uses the _default implementation as an /alternatename
                # fallback. Record the public ABI name that the jvm shim must export.
                symbols.remove('JVM_FindClassFromBootLoader_default')
                symbols.add('JVM_FindClassFromBootLoader')
        dynamic_lib = self.subject._dynamic_lib(static_lib)
        if dynamic_lib is None:
            # Base JDK JNI archives must have a dynamic counterpart from which dependencies can
            # be derived. Archives without a counterpart are valid only when their manifest is
            # empty, which identifies them as non-JNI libraries for this purpose.
            if self.subject._require_dynamic_lib_for_symbols() and symbols:
                mx.abort(f'{static_lib} exports JNI symbols but has no matching dynamic library')
            dependencies = []
        else:
            dependencies = self._collect_dependencies(dynamic_lib, self.subject._dependency_static_libs())
        self.subject._validate_dependencies(dependencies)
        # Dependency records precede symbols so consumers can distinguish both record types
        # without changing the existing .symbols filename or the symbol line representation.
        content = ''.join(self.dependency_prefix + dependency + '\n' for dependency in sorted(dependencies))
        content += ''.join(symbol + '\n' for symbol in sorted(symbols))
        old_content = None
        if exists(manifest):
            with open(manifest, encoding='utf-8') as old_manifest:
                old_content = old_manifest.read()
        if old_content == content:
            mx.TimeStampFile(manifest).touch()
            return
        mx_util.ensure_dir_exists(dirname(manifest))
        with open(manifest, mode='w', encoding='utf-8') as new_manifest:
            new_manifest.write(content)
        mx.log('Updated ' + manifest)

    def _collect_symbols(self, static_lib):
        symbols = set()

        def collect_symbol(line):
            if not line or line.isspace():
                return
            tokens = line.split()
            if mx.is_windows():
                if '|' not in line or 'External' not in tokens or 'UNDEF' in tokens:
                    mx.logvv('Skipping line: ' + line.rstrip())
                    return
                symbol = line.split('|', 1)[1].strip().split()[0]
            else:
                if len(tokens) < 2 or tokens[-2] not in ('T', 'W'):
                    mx.logvv('Skipping line: ' + line.rstrip())
                    return
                symbol = tokens[-1]
                if mx.is_darwin() and symbol.startswith('_'):
                    symbol = symbol[1:]
            if any(symbol.startswith(prefix) for prefix in self.subject._symbol_prefixes(static_lib)):
                mx.logv('Pick static library symbol: ' + symbol)
                symbols.add(symbol)

        seen_gnu_property_type_5_warnings = False

        def suppress_gnu_property_type_5_warnings(line):
            nonlocal seen_gnu_property_type_5_warnings
            if 'unsupported GNU_PROPERTY_TYPE (5)' not in line:
                mx.log_error(line.rstrip())
            elif not seen_gnu_property_type_5_warnings:
                mx.log_error(line.rstrip())
                mx.log_error('(suppressing all further warnings about "unsupported GNU_PROPERTY_TYPE (5)")')
                seen_gnu_property_type_5_warnings = True

        mx.logv('Collect static library symbols from: ' + static_lib)
        if mx.is_windows():
            mx.run(['dumpbin', '/SYMBOLS', static_lib], out=collect_symbol)
        else:
            mx.run(['nm', '-g', static_lib], out=collect_symbol, err=suppress_gnu_property_type_5_warnings)
        return symbols

    @staticmethod
    def _library_name(path):
        """Normalize static and dynamic filenames to the logical linker library name."""
        name = os.path.basename(path)
        prefix = mx.add_lib_prefix('')
        if prefix and name.startswith(prefix):
            name = name[len(prefix):]
        for suffix in (mx.add_static_lib_suffix(''), mx.add_lib_suffix('')):
            if name.endswith(suffix):
                return name[:-len(suffix)]
        return name

    @staticmethod
    def _library_name_key(name):
        """Return a comparison key respecting platform library-name case sensitivity."""
        return name.lower() if mx.is_windows() or mx.is_darwin() else name

    @classmethod
    def _collect_dependencies(cls, dynamic_lib, static_libs):
        """Return dynamic dependencies for which a corresponding JDK static archive exists."""
        dependencies = set()

        def collect_dependency(line):
            line = line.strip()
            if mx.is_windows():
                # dumpbin /DEPENDENTS prints each imported DLL on a line by itself.
                if ' ' not in line and line.lower().endswith('.dll'):
                    dependencies.add(line)
            elif mx.is_darwin():
                # otool -L prints an install name followed by compatibility information.
                if line.startswith('/') or line.startswith('@'):
                    dependencies.add(line.split(' ', 1)[0])
            else:
                # readelf -d represents DT_NEEDED entries as "Shared library: [name]".
                match = re.search(r'Shared library: \[(.+)\]', line)
                if match:
                    dependencies.add(match.group(1))

        if mx.is_windows():
            command = ['dumpbin', '/DEPENDENTS', dynamic_lib]
        elif mx.is_darwin():
            command = ['otool', '-L', dynamic_lib]
        else:
            command = ['readelf', '-d', dynamic_lib]
        mx.run(command, out=collect_dependency, err=collect_dependency)

        # Ignore operating-system dependencies such as libc: the static dependency graph only
        # models libraries that are available as JDK static archives in the same distribution.
        # Also ignore the inspected library itself.
        static_library_names = {cls._library_name_key(cls._library_name(path)): cls._library_name(path) for path in static_libs}
        dynamic_library_name = cls._library_name_key(cls._library_name(dynamic_lib))
        result = set()
        for dependency in dependencies:
            dependency_name = cls._library_name(dependency)
            static_library_name = static_library_names.get(cls._library_name_key(dependency_name))
            if static_library_name is not None and cls._library_name_key(static_library_name) != dynamic_library_name:
                result.add(static_library_name)
        return result


def mx_register_dynamic_suite_constituents(register_project, register_distribution):
    register_project(SubstrateCompilerFlagsBuilder())
    register_project(BaseJDKStaticLibrarySymbolsBuilder())
    register_project(SVMStaticLibrarySymbolsBuilder())

    base_jdk_home = mx_sdk_vm.base_jdk().home
    lib_static = join(base_jdk_home, 'lib', 'static')
    jvm_library = mx.add_static_lib_suffix(mx.add_lib_prefix('jvm'))
    if exists(lib_static):
        jdk_jvm_libraries = sorted(glob(join(lib_static, '**', jvm_library), recursive=True))
        layout = {
            './': [{
                'source_type': 'file',
                'path': lib_static,
                'exclude': jdk_jvm_libraries,
            }],
        }
        layout['./'].append('dependency:jdk-static-library-symbols/*')
    else:
        lib_prefix = mx.add_lib_prefix('')
        lib_suffix = mx.add_static_lib_suffix('')
        layout = {
            './': [
                {
                    'source_type': 'file',
                    'path': join(base_jdk_home, 'lib', lib_prefix + '*' + lib_suffix),
                    'exclude': [join(base_jdk_home, 'lib', jvm_library)],
                },
                'dependency:jdk-static-library-symbols/*',
            ]
        }
    register_distribution(JDKLayoutTARDistribution(suite, 'SVM_STATIC_LIBRARIES_SUPPORT', [], layout, None, True, None))


class JDKLayoutTARDistribution(mx.LayoutTARDistribution):
    def isJDKDependent(self):
        return True


class SubstrateCompilerFlagsBuilder(mx.ArchivableProject):

    flags_build_dependencies = [
        'substratevm:SVM'
    ]

    def __init__(self):
        mx.ArchivableProject.__init__(self, suite, 'svm-compiler-flags-builder', [], None, None)
        self.buildDependencies = list(SubstrateCompilerFlagsBuilder.flags_build_dependencies)

    def config_file(self, ver):
        return 'graal-compiler-flags-' + str(ver) + '.config'

    def result_file_path(self, version):
        return join(self.output_dir(), self.config_file(version))

    def output_dir(self):
        return self.get_output_root()

    def archive_prefix(self):
        return ''

    def _computeResults(self, write_config):
        """
        Returns a tuple of the paths for the files storing the configuration managed by this
        builder and a bool denoting whether any of the files were updated as their paths were
        computed.
        """
        graal_compiler_flags_map = self.compute_graal_compiler_flags_map()
        if write_config:
            mx_util.ensure_dir_exists(self.output_dir())
        versions = sorted(graal_compiler_flags_map.keys())
        file_paths = []
        changed = self.config_file_update(self.result_file_path("versions"), versions, file_paths, write_config)
        for version in versions:
            changed = self.config_file_update(self.result_file_path(version), graal_compiler_flags_map[version], file_paths, write_config) or changed
        return file_paths, changed

    def getResults(self):
        return self._computeResults(False)[0]

    def getBuildTask(self, args):
        return SubstrateCompilerFlagsBuildTask(self, args)

    def config_file_update(self, file_path, lines, file_paths, write_config):
        changed = True
        file_contents = '\n'.join(str(line) for line in lines)
        try:
            with open(file_path, encoding='utf-8') as config_file:
                if config_file.read() == file_contents:
                    changed = False
        except:
            pass

        if write_config and changed:
            with open(file_path, 'w', encoding='utf-8') as f:
                print('Write file ' + file_path)
                f.write(file_contents)

        file_paths.append(file_path)
        return changed

    # If renaming or moving this method, please update the error message in
    # com.oracle.svm.driver.NativeImage.BuildConfiguration.getBuilderJavaArgs().
    def compute_graal_compiler_flags_map(self):
        graal_compiler_flags_map = {}

        # Packages to add-export
        distributions_transitive = mx.classpath_entries(self.buildDependencies)
        required_exports = mx_javamodules.requiredExports(distributions_transitive, get_jdk())
        exports_flags = mx_sdk_vm.AbstractNativeImageConfig.get_add_exports_list(required_exports)

        min_version = 21
        graal_compiler_flags_map[str(min_version)] = exports_flags

        feature_version = get_jdk().javaCompliance.value
        if str(feature_version) not in graal_compiler_flags_map and feature_version > min_version:
            # Unless specified otherwise, newer JDK versions use the same flags as JDK 21
            graal_compiler_flags_map[str(feature_version)] = graal_compiler_flags_map[str(min_version)]

        # DO NOT ADD ANY NEW ADD-OPENS OR ADD-EXPORTS HERE!
        #
        # Instead, provide the correct requiresConcealed entries in the moduleInfo
        # section of org.graalvm.nativeimage.builder in the substratevm suite.py.

        graal_compiler_flags_base = [
            '-XX:+UnlockExperimentalVMOptions',
            '-XX:+EnableJVMCI',
            '-Dgraalvm.locatorDisabled=true',
        ]
        if not mx_sdk_vm_impl.has_component('esvm'):
            # This should not be added when using espresso as VMAccess
            graal_compiler_flags_base += [
                '-Dtruffle.TruffleRuntime=com.oracle.truffle.api.impl.DefaultTruffleRuntime', # use truffle interpreter as fallback
                '-Dgraalvm.ForcePolyglotInvalid=true', # use PolyglotInvalid PolyglotImpl fallback (when --tool:truffle is not used)
            ]
        if mx.get_os() == 'linux':
            libc = mx.get_os_variant() if mx.get_os_variant() else 'glibc'
            graal_compiler_flags_base.append('-Dsubstratevm.HostLibC=' + libc)

        for key in graal_compiler_flags_map:
            graal_compiler_flags_map[key] = graal_compiler_flags_base + graal_compiler_flags_map[key]

        return graal_compiler_flags_map


class SubstrateCompilerFlagsBuildTask(mx.ArchivableBuildTask):
    def __init__(self, subject, args):
        mx.ArchivableBuildTask.__init__(self, subject, args, 1)

    def __str__(self):
        return 'Building SVM compiler flags'

    def needsBuild(self, newestInput):
        if self.subject._computeResults(False)[1]:
            return (True, 'SVM compiler flags configuration changed')
        return (False, None)

    def build(self):
        self.subject._computeResults(True)

    def clean(self, forBuild=False):
        output_dir = self.subject.output_dir()
        if exists(output_dir):
            mx.rmtree(output_dir)

        driver_resources_dir = join(mx.dependency('substratevm:com.oracle.svm.driver').dir, 'resources')
        ancient_config_files = glob(join(driver_resources_dir, 'graal-compiler-flags-*.config'))
        for f in ancient_config_files:
            mx.warn('Removing leftover ' + f)
            os.remove(f)


@mx.command(suite.name, 'native-image')
def native_image_on_jvm(args, **kwargs):
    executable = vm_native_image_path()
    if not exists(executable):
        mx.abort("Can not find " + executable + "\nDid you forget to build? Try `mx build`")

    if not any(arg.startswith('--help') or arg == '--version' for arg in args):
        for key, value in get_java_properties().items():
            args.append("-D" + key + "=" + value)

    jacoco_args = mx_gate.get_jacoco_agent_args(agent_option_prefix='-J')
    passedArgs = args
    if jacoco_args is not None:
        passedArgs += jacoco_args
    mx.run([executable] + _debug_args() + passedArgs, **kwargs)

@mx.command(suite.name, 'native-image-utils')
def native_image_utils_on_jvm(args, **kwargs):
    executable = vm_executable_path('native-image-utils')
    if not exists(executable):
        mx.abort("Can not find " + executable + "\nDid you forget to build? Try `mx build`")
    mx.run([executable] + _debug_args() + args, **kwargs)

def _debug_args():
    debug_args = get_jdk().debug_args
    if debug_args and not mx.is_debug_disabled():
        # prefix debug args with `--vm.` for bash launchers
        return [f'--vm.{arg[1:]}' for arg in debug_args]
    return []


@mx.command(suite.name, 'native-unittest')
def native_unittest(args):
    """Builds and runs native JUnit images, grouped by required build arguments."""
    pargs = _parse_native_unittest_args(args)
    with native_image_context() as native_image:
        _run_native_unittest(native_image, pargs, configure_svm_tests=True)

@mx.command(suite, 'javac-image', '[image-options]')
def javac_image(args):
    """builds a javac image"""
    parser = ArgumentParser(prog='mx javac-image')
    all_args = ['--output-path']
    masked_args = [_mask(arg, all_args) for arg in args]
    parser.add_argument(all_args[0], metavar='<output-path>', nargs=1, help='Path of the generated image', default=[svmbuild_dir(suite)])
    parser.add_argument('image_args', nargs='*', default=[])
    parsed = parser.parse_args(masked_args)
    output_path = unmask(parsed.output_path)[0]
    native_image_context_run(
        lambda native_image, command_args:
            _javac_image(native_image, output_path, command_args), unmask(parsed.image_args)
    )

if is_musl_supported():
    doc_string = "Runs a musl based Hello World static native-image with custom build arguments."
    @mx.command(suite.name, command_name='muslhelloworld', usage_msg='[options]', doc_function=lambda: doc_string)
    def musl_helloworld(args, config=None):
        final_args = ['--static', '--libc=musl'] + args
        run_helloworld_command(final_args, config, 'muslhelloworld')


def _get_libcontainer_files(skip_svm_specific=False):
    paths = []
    libcontainer_project = mx.project("com.oracle.svm.native.libcontainer")
    libcontainer_dir = libcontainer_project.dir
    for src_dir in libcontainer_project.source_dirs():
        for path, _, files in os.walk(src_dir):
            for name in files:
                abs_path = pathlib.PurePath(path, name)
                rel_path = abs_path.relative_to(libcontainer_dir)
                src_svm = pathlib.PurePath("src", "svm")
                if src_svm in rel_path.parents:
                    if skip_svm_specific:
                        continue
                    # replace "svm" with "hotspot"
                    stripped_path = rel_path.relative_to(src_svm)
                    if not stripped_path.as_posix().startswith("svm_container"):
                        hotspot_path = pathlib.PurePath("src", "hotspot") / stripped_path
                        paths.append(hotspot_path.as_posix())
                else:
                    paths.append(rel_path.as_posix())
    return libcontainer_dir, paths


@mx.command(suite, 'check-libcontainer-annotations')
def check_libcontainer_annotations(args):
    """Verifies that files from libcontainer that are copied from hotspot have a @BasedOnJDKFile annotation in ContainerLibrary."""

    if not is_linux():
        mx.warn("Skipping check_libcontainer_annotations because this is a Linux specific task.")
        return

    # collect paths to check
    libcontainer_dir, paths = _get_libcontainer_files()

    java_project = mx.project("com.oracle.svm.core")
    container_library = pathlib.Path(java_project.dir, "src/com/oracle/svm/core/container/ContainerLibrary.java")
    with open(container_library, encoding='utf-8') as fp:
        annotation_lines = [x for x in fp.readlines() if "@BasedOnJDKFile" in x]

    # check all files are in an annotation
    for f in paths:
        if not any(a for a in annotation_lines if f in a):
            mx.abort(f"file {f} not found in any annotation in {container_library}")

    # check all annotations refer to a file
    for a in annotation_lines:
        if not any(f for f in paths if f in a):
            mx.abort(f"annotation {a} does not match any files in {libcontainer_dir}")


reimport_libcontainer_files_cmd = "reimport-libcontainer-files"


@mx.command(suite, reimport_libcontainer_files_cmd)
def reimport_libcontainer_files(args):
    parser = ArgumentParser(prog=f"mx {reimport_libcontainer_files_cmd}")
    parser.add_argument("--jdk-repo", required=True, help="Path to the OpenJDK repo to import the files from.")
    parsed_args = parser.parse_args(args)

    mx.log(mx.colorize(f"Before reimporting libsvm_container code, the C++ namespace should be removed (`mx {LIBCONTAINER_NAMESPACE} remove).", color="cyan"))
    # We use mx.ask_question instead of mx.ask_yes_no to avoid being affected by the `-y` flag.
    if mx.ask_question("Do you want to remove libsvm_container namespaces now", '[yn]', None).startswith('y'):
        mx.command_function(LIBCONTAINER_NAMESPACE)(["remove"])
        mx.log(mx.colorize("After removing C++ namespace, the result should be committed so that the diff after reimporting is minimal.", color="cyan"))
        if not mx.ask_question("Do you want to continue with the reimport", '[yn]', None).startswith('y'):
            mx.log("Aborting")
            return

    libcontainer_dir, paths = _get_libcontainer_files(skip_svm_specific=True)

    libcontainer_path = pathlib.Path(libcontainer_dir)
    jdk_path = pathlib.Path(parsed_args.jdk_repo)

    missing = []

    for path in paths:
        jdk_file = jdk_path / path
        svm_file = libcontainer_path / path
        if jdk_file.is_file():
            if mx.ask_yes_no(f"Should I update {path}"):
                shutil.copyfile(jdk_file, svm_file)
        else:
            missing.append(jdk_file)
            mx.warn(f"File not found: {jdk_file}")
            if mx.ask_yes_no(f"Should I delete {path}"):
                svm_file.unlink()

    mx.log(mx.colorize(f"After reviewing all the changes, reapply the C++ namespace (`mx {LIBCONTAINER_NAMESPACE} add).", color="cyan"))


LIBCONTAINER_NAMESPACE = "svm_libcontainer_namespace"


@mx.command(suite, LIBCONTAINER_NAMESPACE)
def svm_libcontainer_namespace(args):
    if not is_linux():
        mx.warn("Skipping svm_libcontainer_namespace as it is a Linux specific task.")
        return
    libcontainer_project = mx.project("com.oracle.svm.native.libcontainer")
    for src_dir in  libcontainer_project.source_dirs():
        mx.command_function("svm_namespace")(args + ["--directory", src_dir , "--namespace", "svm_container"])

@mx.command(suite, 'capnp-compile', usage_msg="Compile Cap'n Proto schema files to source code.")
def capnp_compile(args):
    capnpcjava_home = os.environ.get('CAPNPROTOJAVA_HOME')
    if capnpcjava_home is None or not exists(capnpcjava_home + '/capnpc-java'):
        mx.abort('Clone and build capnproto/capnproto-java from GitHub and point CAPNPROTOJAVA_HOME to its path.')
    srcdir = 'src/com.oracle.svm.hosted/resources/'
    outdir = 'src/com.oracle.svm.hosted/src/com/oracle/svm/hosted/snapshot/capnproto/generated/'
    command = ['capnp', 'compile',
               '--import-path=' + capnpcjava_home + '/compiler/src/main/schema/',
               '--output=' + capnpcjava_home + '/capnpc-java:' + outdir,
               '--src-prefix=' + srcdir,
               srcdir + 'SharedLayerSnapshotCapnProtoSchema.capnp']
    mx.run(command)
    # Remove huge unused schema chunks from generated code
    outpath = outdir + 'SharedLayerSnapshotCapnProtoSchemaHolder.java' # name specified in schema
    with open(outpath, encoding='utf-8') as f:
        lines = f.readlines()
    with open(outpath, 'w', encoding='utf-8') as f:
        f.write(
"""/*
 * Copyright (c) 2024, 2024, Oracle and/or its affiliates. All rights reserved.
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
// @formatter:off
// Checkstyle: stop
""")
        for line in lines:
            if line.startswith("public final class "):
                f.write(
"""import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;

/**
 * This class contains the methods used by the Native Image Layers feature to communicate with the Cap'n Proto Java runtime.
 * The Native Image Layers feature uses Cap'n Proto to serialize and deserialize metadata between layered build processes.
 * This file is generated from the {@code SharedLayerSnapshotCapnProtoSchema.capnp} schema file using {@code mx capnp-compile}
 * and should not be modified manually.
*/
@Platforms(Platform.HOSTED_ONLY.class)
@SuppressWarnings("all")
""")
            if 'public static final class Schemas {' in line:
                break
            # Replace org.capnproto with com.oracle.svm.shaded.org.capnproto in generated code
            shaded = line.replace("org.capnproto", "com.oracle.svm.shaded.org.capnproto")
            f.write(shaded)
        f.write('}\n')

class StandalonePointstoUnittestsConfig(mx_unittest.MxUnittestConfig):

    def __init__(self):
        super().__init__('standalone-pointsto-unittest')

    def processDeps(self, deps):
        if mx.suite('espresso-compiler-stub', fatalIfMissing=False):
            deps.add(mx.distribution('espresso:ESPRESSO'))
            deps.add(mx.distribution('espresso:ESPRESSO_LIBS_RESOURCES'))
            deps.add(mx.distribution('espresso-compiler-stub:ESPRESSO_VMACCESS'))
            deps.add(mx.distribution('truffle:TRUFFLE_NFI_LIBFFI'))

    def apply(self, config):
        vmArgs, mainClass, mainClassArgs = config

        # need to access jdk.graal.compiler.phases.util.Providers
        vmArgs.extend(['--add-exports=jdk.graal.compiler/jdk.graal.compiler.phases.util=ALL-UNNAMED'])
        # VMAccess needs to access jdk.internal.module.Modules
        vmArgs.extend(['--add-exports=java.base/jdk.internal.module=jdk.graal.compiler.vmaccess'])
        # Espresso loads Truffle NFI from the org.graalvm.truffle module.
        vmArgs.extend(['--enable-native-access=org.graalvm.truffle'])

        # JVMCI is dynamically exported to Graal when JVMCI is initialized. This is too late
        # for the junit harness which uses reflection to find @Test methods. In addition, the
        # tests widely use JVMCI classes so JVMCI needs to also export all its packages to
        # ALL-UNNAMED.
        mainClassArgs.extend(['-JUnitOpenPackages', 'jdk.internal.vm.ci/*=jdk.graal.compiler,ALL-UNNAMED'])
        mainClassArgs.extend(['-JUnitOpenPackages', 'jdk.graal.compiler/*=ALL-UNNAMED'])
        mainClassArgs.extend(['-JUnitOpenPackages', 'org.graalvm.nativeimage/*=ALL-UNNAMED'])

        return (vmArgs, mainClass, mainClassArgs)

mx_unittest.register_unittest_config(StandalonePointstoUnittestsConfig())


class SVMHostedUnittestsConfig(mx_compiler.GraalUnittestConfig):

    def __init__(self):
        super().__init__('svm-hosted-tests')

    def apply(self, config):
        vmArgs, mainClass, mainClassArgs = super().apply(config)
        mainClassArgs.extend(['-JUnitOpenPackages', 'org.graalvm.nativeimage/*=ALL-UNNAMED'])
        mainClassArgs.extend(['-JUnitOpenPackages', 'org.graalvm.espresso.shared.svm/*=ALL-UNNAMED'])
        mainClassArgs.extend(['-JUnitOpenPackages', 'jdk.internal.vm.ci/jdk.vm.ci.meta.annotation=jdk.graal.compiler.vmaccess'])
        mainClassArgs.extend(['-JUnitOpenPackages', 'java.base/jdk.internal.module=jdk.graal.compiler.vmaccess'])
        mainClassArgs.extend(['-JUnitOpenPackages', 'java.base/jdk.internal.foreign=ALL-UNNAMED'])
        vmArgs.append('-Dsvm.test.CheckSVMInvariants.jars=' + os.pathsep.join([d.path for d in self._check_svm_invariants_jars()]))
        return (vmArgs, mainClass, mainClassArgs)

    def processDeps(self, deps):
        # Add all jars that are to be checked by CheckSVMInvariants to the classpath.
        deps.update(self._check_svm_invariants_jars())
        return deps

    def _check_svm_invariants_jars(self):
        return [d for s in svmSuites for d in s.dists if d.isJARDistribution() and not d.is_test_distribution()]


mx_unittest.register_unittest_config(SVMHostedUnittestsConfig())


@mx.command(suite, 'update-build-options-table', usage_msg='[--check] - Update or verify the BuildOptions.md table')
def update_build_options_table_command(args):
    """
    Update the BuildOptions.md table with the latest options from @Option annotations.
    If --check is provided, only verify that the table is up to date.
    """
    check_only = '--check' in args

    if check_only:
        if mx_substratevm_docs.verify_build_options_table():
            mx.log('BuildOptions.md table is up to date')
        else:
            mx.abort('BuildOptions.md table is out of sync. Run "mx update-build-options-table" to fix it.')
    else:
        if mx_substratevm_docs.update_build_options_table():
            mx.log('Successfully updated BuildOptions.md table')
        else:
            mx.log('BuildOptions.md table was already up to date')
