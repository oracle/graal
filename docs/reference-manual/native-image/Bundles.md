---
layout: docs
toc_group: build-overview
link_title: Native Image Bundles
permalink: /reference-manual/native-image/overview/Bundles/
---

# Native Image Bundles

Native Image provides a feature that enables users to build native executables from a self-contained _bundle_. 
In contrast to regular `native-image` building, this mode of operation takes only a single _*.nib_ file as input.
The file contains everything required to build a native executable (or a native shared library).
This can be useful when large applications consisting of many input files (JAR files, configuration files, auto-generated files, downloaded files) need to be rebuilt at a later point in time without worrying whether all files are still available.
Often complex builds involve downloading many libraries that are not guaranteed to remain accessible later in time.
Using Native Image bundles is a safe solution to encapsulate all this input required for building into a single file.

> Note: The feature is experimental.

### Table of Contents

* [Creating Bundles](#creating-bundles)
* [Building with Bundles](#building-with-bundles)
* [Capturing Environment Variables](#capturing-environment-variables)
* [Creating New Bundles from Existing Bundles](#combining-bundle-create-and-bundle-apply)
* [Executing a Bundled Application](#executing-a-bundled-application)
* [Bundle File Format](#bundle-file-format)

## Creating Bundles

To create a bundle, pass the `--bundle-create` option along with the other arguments for a specific `native-image` command line invocation.
This will cause `native-image` to create a _*.nib_ file in addition to the actual image.

Here is the option description:
```
--bundle-create[=new-bundle.nib][,dry-run][,container[=<container-tool>][,dockerfile=<Dockerfile>]]
                      in addition to image building, create a Native Image bundle file (*.nib
                      file) that allows rebuilding of that image again at a later point. If a
                      bundle-file gets passed, the bundle will be created with the given
                      name. Otherwise, the bundle-file name is derived from the image name.
                      Note both bundle options can be extended with ",dry-run" and ",container"
                      * 'dry-run': only perform the bundle operations without any actual image building.
                      * 'container': sets up a container image for image building and performs image building
                        from inside that container. Requires podman or rootless docker to be installed.
                        If available, 'podman' is preferred and rootless 'docker' is the fallback. Specifying
                        one or the other as '=<container-tool>' forces the use of a specific tool.
                      * 'dockerfile=<Dockerfile>': Use a user provided 'Dockerfile' instead of the default based on
                        Oracle Linux 8 base images for GraalVM (see https://github.com/graalvm/container)
```

### Creating Bundles with Maven

Assuming a Java application is built with Maven, pass the `--bundle-create` as a build argument in the [Maven plugin for Native Image building configuration](https://graalvm.github.io/native-build-tools/latest/maven-plugin.html#configuration-options):
```xml
<plugin>
  <groupId>org.graalvm.buildtools</groupId>
  <artifactId>native-maven-plugin</artifactId>
  <configuration>
      <buildArgs combine.children="append">
          <buildArg>--bundle-create</buildArg>
      </buildArgs>
  </configuration>
</plugin>
```

Then, run the Maven package command:
```shell
./mvnw -Pnative native:compile
```
> Note: The command to create a native executable with Maven for a Micronaut project is: `./mvnw package -Dpackaging=native-image`.

You get the following build artifacts:
```
Finished generating 'application' in 2m 0s.

Native Image Bundles: Bundle build output written to /application/target/application.output
Native Image Bundles: Bundle written to /application/target/application.nib
```

This output indicates that you have created a native executable, `application`, and a bundle, _application.nib_.
The bundle file is created in the _target/_ directory.
It should be copied to some safe place where it can be found if the native executable needs to be rebuilt later.

### Creating Bundles with Gradle

Assuming a Java application is built with Gradle, pass the `--bundle-create` as a build argument in the [Gradle plugin for Native Image building configuration](https://graalvm.github.io/native-build-tools/latest/gradle-plugin.html#_native_image_options):

```shell
graalvmNative {
    binaries {
        main {
            buildArgs.add("--bundle-create")
        }
    }
}
```

Then, run the Gradle build command:
```shell
./gradlew nativeCompile
```

You get the following build artifacts:
```
Finished generating 'application' in 2m 0s.

Native Image Bundles: Bundle build output written to /application/build/native/nativeCompile/application.output
Native Image Bundles: Bundle written to /application/build/native/nativeCompile/application.nib
```

This output indicates that you have created a native executable, `application`, and a bundle, _application.nib_.
The bundle file is created in the _build/native/nativeCompile/_ directory.

### Bundle File and Output Directory

Obviously, a bundle file can be large because it contains all input files as well as the executable itself (the executable is compressed within the bundle). 
Having the native image inside the bundle allows comparing a native executable rebuilt from the bundle against the original one.

A bundle is just a JAR file with a specific layout. 
This is explained in detail [below](#bundle-file-format).
To see what is inside a bundle, run:
```shell
jar tf application.nib
```

Next to the bundle, you can also find the output directory: _application.output_.
It contains the native executable and all other files that were created as part of the build. 
Since you did not specify any options that would produce extra output (for example, `-g` to generate debugging information or `--diagnostics-mode`), only the executable can be found there.

### Combining --bundle-create with dry-run

As mentioned in the `--bundle-create` option description, it is also possible to let `native-image` build a bundle but not actually create the image.
This might be useful if a user wants to move the bundle to a more powerful machine and build the image there.
Modify the `--bundle-create` argument in the Maven / Gradle Native Image plugin configuration above to `<buildArg>--bundle-create,dry-run</buildArg>`.
Then building a project takes only seconds and the created bundle is much smaller. 
For example, check the contents of _target/application.nib_ and notice that the executable is not included:
```shell
jar tf application.nib
META-INF/MANIFEST.MF
META-INF/nibundle.properties
...
```

Note that this time you do not see the following message in the Maven output:
```
Native Image Bundles: Bundle build output written to /application/target/application.output
```
Since no executable is created, no bundle build output is available.

## Building with Bundles

Assuming that the native executable is used in production and once in a while, an unexpected exception is thrown at run time.
Since you still have the bundle that was used to create the executable, it is trivial to build a variant of that executable with debugging support.
Use `--bundle-apply=application.nib` like this:
```shell
native-image --bundle-apply=application.nib -g
```

After running this command, the executable is rebuilt from the bundle with debug info enabled.

When replaying a stored `-o` argument, Native Image uses only its source-platform filename because bundle processing redirects the output directory.
This applies to both absolute and relative output paths.

Bundle path substitution preserves an input recorded as unavailable when you apply the bundle or create a derived bundle, even if a file later appears at its original location.
This also applies to uncaptured inputs recorded as identity substitutions in bundle formats older than 1.0, and to missing manifest dependencies.
The Native Image driver represents these inputs with guaranteed-missing paths instead of consulting their original locations.

For an input without a recorded substitution, replay uses its recorded canonical location when one is available.
On a platform with the same path syntax, the original path retains its root semantics.
On a platform with different path syntax, an uncaptured rooted path, such as a Windows drive path replayed on Linux, is represented by a guaranteed-missing path inside the bundle.
This lets missing class path and module path entries remain ignorable without accidentally selecting unrelated files on the replay machine.

Manifest `Class-Path` entries are resolved as URI references against the original JAR location, using its source platform's file URI semantics.
Entries that cannot be converted to filesystem paths are ignored without preventing later entries from being processed.

The full option help of `--bundle-apply` shows a more advanced use case that will be discussed [later](#combining---bundle-create-and---bundle-apply) in detail:
```
--bundle-apply=some-bundle.nib[,dry-run][,container[=<container-tool>][,dockerfile=<Dockerfile>]]
                      an image will be built from the given bundle file with the exact same
                      arguments and files that have been passed to native-image originally
                      to create the bundle. Note that if an extra --bundle-create gets passed
                      after --bundle-apply, a new bundle will be written based on the given
                      bundle arguments plus any additional arguments that have been passed
                      afterwards. For example:
                      > native-image --bundle-apply=app.nib --bundle-create=app_dbg.nib -g
                      creates a new bundle app_dbg.nib based on the given app.nib bundle.
                      Both bundles are the same except the new one also uses the -g option.
```


### Building in a Container

Another addition to the `--bundle-create` and `--bundle-apply` options is to perform image building inside a container image.
This ensures that during the image build `native-image` can not access any resources that were not explicitly specified via the class path or module path.

Modify the `--bundle-create` argument in the Maven / Gradle Native Image plugin configuration above to `<buildArg>--bundle-create,container<buildArg>`.
This still creates the same bundle as before. 
However, a container image is built and then used for building the native executable.

If the container image is newly created, you can also see the build output from the container tool. 
The name of the container image is the hash of the used Dockerfile.
If the container image already exists you will see the following line in the build output instead:

```
Native Image Bundles: Reusing container image c253ca50f50b380da0e23b168349271976d57e4e.
```

For building in a container you require either _podman_ or _rootless docker_ to be available on your system.

> Building in a container is currently only supported for Linux. Using any other OS native image will not create and use a container image.

The container tool used for running the image build can be specified with `<buildArg>--bundle-create,container=podman<buildArg>` or `<buildArg>--bundle-create,container=docker<buildArg>`.
If not specified, `native-image` uses one of the supported tools. 
If available, `podman` is preferred and rootless `docker` is the fallback.

The Dockerfile used to build the container image may also be explicitly specified with `--bundle-create,container,dockerfile=<path-to-dockerfile>`.
If no Dockerfile was specified, a default Dockerfile is used, which is based on the Oracle Linux 8 container images for GraalVM from [here](https://github.com/graalvm/container).
Whichever Dockerfile is finally used to build the container image is stored in the bundle.
Even if you do not use the `container` option, `native-image` creates a Dockerfile and stores it in the bundle.

Other than creating a container image on the host system, building inside a container does not create any additional build output.
However, the created bundle contains some additional files:
```shell
jar tf application.nib
META-INF/MANIFEST.MF
META-INF/nibundle.properties
...
input/stage/path_substitutions.json
input/stage/path_canonicalizations.json
input/stage/build.json
input/stage/run.json
input/stage/environment.json
input/stage/Dockerfile
input/stage/container.json
```
The bundle contains the Dockerfile used for building the container image and stores the used container tool, its version and the name of the container image in `container.json`. For example:
```json
{
    "containerTool":"podman",
    "containerToolVersion":"podman version 3.4.4",
    "containerImage":"c253ca50f50b380da0e23b168349271976d57e4e"
}
```

The `container` option may also be combined with `dry-run`, in this case `native-image` does neither create an executable nor a container image.
It does not even check if the selected container tool is available.
In this case, _container.json_ is omitted, or, if you explicitly specified a container tool, just contains the _containerTool_ field without any additional information.

Containerized builds are sticky, which means that if a bundle was created with `--bundle-create,container` the bundle is marked as a container build.
If you now use `--bundle-apply` with this bundle, it is automatically built in a container again.
However, this does not apply to [executing a bundle](#executing-the-bundled-application), a bundled application is still executed outside a container by default.

The extended command line interface for containerized builds is shown in the option help texts for `--bundle-create` and `--bundle-apply` above.

## Capturing Environment Variables

Before bundle support was added, all environment variables were visible to the  `native-image` builder.
This approach does not work well with bundles and is problematic for image building without bundles.
Consider having an environment variable that holds sensitive information from your build machine.
Due to Native Image's ability to run code at build time that can create data to be available at run time, it is very easy to build an image where you accidentally leak the contents of such variables.

Passing environment variables to `native-image` now requires explicit arguments.

Suppose a user wants to use an environment variable (for example, `KEY_STORAGE_PATH`) from the environment in which the `native-image` tool is invoked, in the class initializer that is set to be initialized at build time.
To allow accessing the variable in the class initializer (with `java.lang.System.getenv`), pass the option `-EKEY_STORAGE_PATH` to the builder.

To make an environment variable accessible to build time, use:
```
-E<env-var-key>[=<env-var-value>]
                      allow native-image to access the given environment variable during
                      image build. If the optional <env-var-value> is not given, the value
                      of the environment variable will be taken from the environment
                      native-image was invoked from.
```

Using `-E` works as expected with bundles.
Any environment variable specified with `-E` will be captured in the bundle.
For variables where the optional `<env-var-value>` is not given, the bundle would capture the value the variable had at the time the bundle was created.
The prefix `-E` was chosen to make the option look similar to the related `-D<java-system-property-key>=<java-system-property-value>` option (which makes Java system properties available at build time).

## Combining --bundle-create and --bundle-apply

As already mentioned in [Building with Bundles](#building-with-bundles), it is possible to create a new bundle based on an existing one.
The `--bundle-apply` help message has a simple example.
A more interesting example arises if an existing bundle is used to create a new bundle that builds a PGO-optimized version of the original application.

Assuming you have already built your application into a bundle named _application.nib_.
To produce a PGO-optimized variant of that bundle, first build a variant of the native executable that generates PGO profiling information at run time (you will use it later):
```shell
native-image --bundle-apply=application.nib --pgo-instrument
```

Now run the generated executable so that profile information is collected:
```shell
./target/application
```

Once completed, stop the application.

Looking into the current working directory, you can find a new file, _default.iprof_. 
It contains the profiling information that was created because you ran the application from the executable built with `--pgo-instrument`.
Now you can create a new optimized bundle out of the existing one:
```shell
native-image --bundle-apply=application.nib --bundle-create=application-pgo-optimized.nib,dry-run --pgo
```

Now take a look how _application-pgo-optimized.nib_ is different from _application.nib_:
```shell
$ ls -lh *.nib
-rw-r--r-- 1 testuser testuser  20M Mar 28 11:12 application.nib
-rw-r--r-- 1 testuser testuser  23M Mar 28 15:02 application-pgo-optimized.nib
```

The new bundle should be larger than the original.
The reason, as can be guessed, is that now the bundle contains the _default.iprof_ file.
Using a tool to compare directories, you can inspect the differences in detail.

The bundle _application-pgo-optimized.nib_ contains _default.iprof_ beneath a numbered directory in _input/auxiliary_, and there are also changes in other files.
The contents of _META-INF/nibundle.properties_, _input/stage/path_substitutions.json_ and _input/stage/path_canonicalizations.json_ will be explained [later](#bundle-file-format). 
Creating _application-pgo-optimized.nib_ on Linux AMD64 adds the following argument group to _build.json_:
```json
{
  "platform": "linux-amd64",
  "args": ["--pgo"]
}
```

As expected, the new bundle contains the `--pgo` option that you passed to `native-image` to build an optimized bundle.
Building a native executable from this new bundle generates a PGO-optimized executable out of the box (see `PGO: on` in build output):
```shell
native-image --bundle-apply=application-pgo-optimized.nib
```

## Executing a Bundled Application

As described later in [Bundle File Format](#bundle-file-format), a bundle file is a JAR file with a contained launcher for launching the bundled application.
This means you can use a native image bundle with any JDK and execute it as a JAR file with `<jdk>/bin/java -jar [bundle-file.nib]`.
The launcher uses the command line arguments stored in _run.json_ and adds the captured entries recorded in _path_substitutions.json_ under _input/classes/cp/_ and _input/classes/p/_ to the class path and module path, respectively.

The launcher also comes with a separate command-line interface described in its help text:
```
This native image bundle can be used to launch the bundled application.

Usage: java -jar bundle-file [options] [bundle-application-options]

where options include:

    --with-native-image-agent[,update-bundle[=<new-bundle-name>]]
                runs the application with a native-image-agent attached
                'update-bundle' adds the agents output to the bundle-files class path.
                '=<new-bundle-name>' creates a new bundle with the agent output instead.
                Note 'update-bundle' requires native-image to be installed

    --container[=<container-tool>][,dockerfile=<Dockerfile>]
                sets up a container image for execution and executes the bundled application
                from inside that container. Requires podman or rootless docker to be installed.
                If available, 'podman' is preferred and rootless 'docker' is the fallback. Specifying
                one or the other as '=<container-tool>' forces the use of a specific tool.
                'dockerfile=<Dockerfile>': Use a user provided 'Dockerfile' instead of the Dockerfile
                bundled with the application

    --verbose   enable verbose output
    --help      print this help message
```

Running the bundled application with the `--with-native-image-agent` argument requires a `native-image-agent` library to be available.
The output of the `native-image-agent` is written to _<bundle-name>.output/launcher/META-INF/native-image/<bundle-name>-agent_.
If native image agents output should be inserted into the bundle with `,update-bundle`, the launcher then also requires `native-image`.
The `update-bundle` option executes the command `native-image --bundle-apply=<bundle-name>.nib --bundle-create=<bundle-name>.nib -cp <bundle-name>.output/launcher` after executing the bundled application with the `native-image-agent` attached.

The `container` option realizes a similar behavior to [containerized image builds](#building-in-a-container).
However, the only exception is that in this case the application is executed inside the container instead of `native-image`.
Every bundle contains a Dockerfile which is used for executing the bundled application in a container.
However, this Dockerfile can be overwritten by adding `,dockerfile=<path-to-dockerfile>` to the `--container` argument.

The bundle launcher only consumes options it knows, all other arguments are passed on to the bundled application.
If the bundle launcher parses `--` without a specified option, the launcher stops parsing arguments.
All remaining arguments are then also passed on to the bundled application.

## Bundle File Format

A bundle file is a JAR file with a well-defined internal layout.
Inside a bundle you can find the following inner structure:

```text
[bundle-file.nib]
├── META-INF
│   ├── MANIFEST.MF
│   └── nibundle.properties <- Contains build bundle version info:
│                              * Bundle format version (BundleFileVersion{Major,Minor})
│                              * Platform and architecture the bundle was created on 
│                              * GraalVM / Native-image version used for bundle creation
├── com.oracle.svm.driver.launcher <- launcher for executing the bundled application
├── input <- All information required to rebuild the image
│   ├── auxiliary <- Contains auxiliary files passed to native-image via arguments
│   │                (for example, external `config-*.json` files or PGO `*.iprof`-files)
│   │   └── 0
│   │       └── config.json
│   ├── classes   <- Contains all class-path and module-path entries passed to the builder
│   │   ├── cp
│   │   │   ├── 0
│   │   │   │   └── application.jar
│   │   │   └── 1
│   │   │       └── classes <- Captured class directory
│   │   │           └── example
│   │   │               └── Main.class
│   │   └── p
│   │       └── 0
│   │           └── module.jar
│   └── stage
│       ├── build.json          <- Full native-image command line (minus --bundle options)
│       ├── container.json            <- Containerization tool, tool version and container
│       │                                image name (not available information is omitted)
│       ├── Dockerfile                 <- Dockerfile used for building the container image
│       ├── environment.json              <- Environment variables used in the image build
│       ├── path_canonicalizations.json  <- Record of path-canonicalizations that happened
│       │                                       during bundle creation for the input files
│       ├── path_substitutions.json          <- Record of path-substitutions that happened
│       │                                       during bundle creation for the input files                                        
│       └── run.json            <- Full command line for executing the bundled application
│                                                        (minus class path and module path)
└── output
    ├── default
    │   ├── myimage         <- Created image and other output created by the image builder 
    │   ├── myimage.debug
    |   └── sources
    └── other      <- Other output created by the builder (not relative to image location)
        └── build-output.json
```
### META-INF

The bundle format version covers both the directory layout and the JSON representation of paths and build arguments.
Two properties in _META-INF/nibundle.properties_ declare the format version of a bundle.
Native Image writes the following bundle format version:

```properties
BundleFileVersionMajor=3
BundleFileVersionMinor=0
```

The properties file also records the producer's `NativeImageVersion`, `NativeImageVendor`, and `NativeImagePlatform`.
The bundle format version is independent of the GraalVM version.

### Format Version History

The following table lists format changes and the GraalVM versions that introduced them:

| Bundle Format | Introduced In | Changes |
| --- | --- | --- |
| 3.0 | GraalVM 25.6 (internal version 25.6.5) | Added numbered directories for captured inputs and Windows filename materialization. Output destinations are allocated independently of input substitutions. |
| 2.0 | GraalVM 25.5 (internal version 25.5.5) | Added explicit path root kinds, source-platform groups for build arguments, and unavailable-input markers. |
| 1.0 | [GraalVM 25.1.3](https://www.graalvm.org/release-notes/25.1/); also backported to [Oracle GraalVM 25.0.4](https://docs.oracle.com/en/graalvm/jdk/25/docs/release-notes/) | Added portable path maps with path style information for replay across platforms. |
| 0.9 | [GraalVM for JDK 17](https://www.graalvm.org/release-notes/JDK_17/) and [GraalVM for JDK 20](https://www.graalvm.org/release-notes/JDK_20/), internal version 23.0.0 | Initial bundle format. |

### Compatibility

Newer Native Image versions can read and use bundles created with older bundle formats.
Native Image reads both the untyped path maps used before format 1.0 and the portable path objects without `kind` used in format 1.0.
It also reads the flat build argument arrays used before format 2.0, interpreting their paths using the bundle's recorded platform.
Flat input layouts from formats through 2.0 remain supported when you apply or derive a bundle.

Native Image rejects a bundle whose major format version is newer than the version it supports.
A higher minor version within the same major version produces a warning, after which Native Image attempts to read the bundle.

Support for older file formats does not restore removed build modes or make obsolete build options compatible with a newer Native Image version.
In particular, bundles containing the retired `-H:LayerCreate=@file` syntax require regeneration or migration of their captured properties and argument files to ordinary argument-file syntax.
Applying and deriving an unchanged bundle does not migrate that embedded syntax automatically.
Bundles with `BuilderOnClasspath=true` are permanently unsupported because running the image builder on the class path has been removed.
This mode will not be restored.
Application and dependency compatibility with the JDK used for rebuilding must also be considered.

When you combine `--bundle-apply` and `--bundle-create`, the new bundle uses the format written by the Native Image version creating it.
It does not retain the original bundle's format version.

### Input Data

This directory contains all input data that gets passed to the `native-image` builder. 
The file _input/stage/build.json_ holds the original command line that was passed to `native-image` when the bundle was created.
Starting with format 2.0, this file contains an ordered array of argument groups.
Each group has a `platform` string and an `args` array of argument strings.
When you create a new bundle from an existing one, additional arguments form a new group with the platform on which you added them.
The group order preserves the command line order, and each platform determines how paths and path list separators in that group are interpreted.
The file _input/stage/run.json_ continues to store a flat array of argument strings.

Parameters that make no sense to get reapplied in a bundle-build are already filtered out.
These include:
* `--bundle-{create,apply}`
* `--verbose`
* `--dry-run`

The state of environment variables that are relevant for the build are captured in _input/stage/environment.json_.
For every `-E` argument that was seen when the bundle was created, a snapshot of its key-value pair is recorded in the file.
The remaining files _path_canonicalizations.json_ and _path_substitutions.json_ record source-path canonicalizations and substitutions for captured or unavailable inputs, respectively.
Each file contains an array of mappings with `src` and `dst` paths.
Starting with format 2.0, available paths have a `style`, a `kind`, and a `text` field.
The `style` identifies Unix, Windows, or bundle-relative path syntax.
The `kind` identifies the root semantics, including absolute and relative paths, Windows drive paths, and Windows network share paths.
The `text` holds the path payload.
For example, a captured JAR can have the following substitution:
```json
[
  {
    "src": {"style": "Unix", "kind": "Absolute", "text": "work/application.jar"},
    "dst": {"style": "BundleRelative", "kind": "Relative", "text": "input/classes/cp/0/application.jar"}
  }
]
```

An unavailable input has a destination with `style: BundleRelative`, `kind: Unavailable`, and no `text` field in _path_substitutions.json_.
The unavailable marker is valid only as a substitution destination:
```json
{"style": "BundleRelative", "kind": "Unavailable"}
```
This marker preserves the input's absence across replay and derivation without storing a replay-specific placeholder path.

### Output Data

If a native executable is built as part of building the bundle (for example, the `dry-run` option was not used), you also have an _output_ directory in the bundle.
It contains the executable that was built along with any other files that were generated as part of building.
Most output files are located in the directory _output/default_ (the executable, its debug info, and debug sources).
Builder output files, that would have been written to arbitrary absolute paths if the executable had not been built in the bundle mode, can be found in _output/other_.
Auxiliary outputs are placed directly beneath _output/other_.
They retain their basenames when those names are available; otherwise, a numeric suffix is added before the extension, such as _report_1.json_.
When you apply a bundle, output locations are allocated again from the saved output options.

### Numbered Entries

Bundle format 3.0 stores each captured class-path, module-path, or auxiliary input in a separate numbered directory, preserving its original basename.
When replaying on Windows, literal backslashes within filenames become U+FFFD replacement characters (`�`).
Each category has an independent sequence:

| Category | Bundle Path |
| --- | --- |
| Class path | `input/classes/cp/<number>/<basename>` |
| Module path | `input/classes/p/<number>/<basename>` |
| Auxiliary input | `input/auxiliary/<number>/<basename>` |

Different inputs with the same basename receive different numbers.
A captured directory occupies one numbered entry, with its contents preserved beneath it.
Repeated `-cp` or `-p` options continue the corresponding sequence, and dependencies discovered through JAR manifest `Class-Path` attributes use the class-path sequence.
The default image output directory remains _output/default_.

The saved path substitutions retain each path's assigned location across replay and derivation.
New inputs receive unused numbers, including when a previously assigned directory is empty.
Derived bundles can contain both flat entries retained from older bundles and new numbered entries.
The launcher supports both layouts.

### Related Documentation

* [Native Image Build Configuration](BuildConfiguration.md)
* [Native Image Build Output](BuildOutput.md)
