---
layout: docs
toc_group: build-overview
link_title: Native Image Layers
permalink: /reference-manual/native-image/overview/NativeImageLayers/
---

# Native Image Layers

The Native Image Layers feature allows splitting an application and its required libraries into separate binaries: a
thin layer executable supported by a chain of shared libraries.
In contrast to regular Native Image building, this mode of operation enables sharing common libraries and VM/JDK code
between multiple applications, resulting in reduced memory usage at run time.
Moreover, it reduces the time to build an application since shared layers are only built once.

> Note this feature is experimental and under development.

### Table of Contents

* [Native Image Layers Architecture](#native-image-layers-architecture)
* [Supported Platforms](#supported-platforms)
* [Creating Native Image Layers](#creating-native-image-layers)
* [Packaging Native Image Layers](#packaging-native-image-layers)

## Native Image Layers Architecture

When using Native Image Layers an application is logically composed of the final application executable plus one or more
supporting layers containing code that the application requires.
The supporting layers are called _shared layers_ and the application executable is referred to as either the
_application layer_ or _executable layer_.
The _initial_ or _base_ layer is a shared layer containing VM internals and core _java.base_ functionality at a minimum.
It can also contain modules specific to a certain framework that the application may be built upon.
We refer to any subsequent layer built on top of a shared layer as an _extension layer_.

At run time a shared layer is a platform-native shared library on which other intermediate layers or executable
application layers can be dependent.
Thus, the application and its supporting shared layers form a chain:

```shell
base-layer.<lib>                 # initial layer (includes VM/JDK code)
└── mid-layer.<lib>              # intermediate layer, depends on base-layer.<lib>, adds extra functionality
    └── executable-image         # final application executable, depends on mid-layer.<lib> and base-layer.<lib>
```

Here and below, `<lib>` stands for the platform-native shared-library format, for example `.so` on Linux,
`.dylib` on macOS, and `.dll` on Windows.

This architecture enables the sharing of layers between applications when the hierarchy of layers forms a tree structure.
For example, at run time there could be four applications that share one base layer and two intermediate layers:

```shell
base-layer.<lib>                 # initial layer (includes VM/JDK code)
├── executable-image-0           # final application executable, depends on base-layer.<lib>
├── mid-layer-0.<lib>            # intermediate layer, depends on base-layer.<lib>, adds extra functionality
│   ├── executable-image-00      # final application executable, depends on mid-layer-0.<lib> and base-layer.<lib>
│   └── executable-image-01      # final application executable, depends on mid-layer-0.<lib> and base-layer.<lib>
└── mid-layer-1.<lib>            # intermediate layer, depends on base-layer.<lib>, adds extra functionality
    └── executable-image-10      # final application executable, depends on mid-layer-1.<lib> and base-layer.<lib>
```

> Note: The current implementation is limited to only a base layer and an application layer.

## Supported Platforms

Native Image Layers are currently supported on:

| Operating system | Architectures |
| --- | --- |
| Linux | AMD64, AArch64 |
| macOS/Darwin | AArch64 |
| Windows | AMD64 |

Layer archives are platform-dependent. A layer built for one operating system, architecture, GraalVM version, JDK, and
native toolchain must only be used with a compatible configuration.

The current implementation supports the base-layer + application-layer topology. Multi shared-layer chains are not
generally supported yet.

## Creating Native Image Layers

> Note: The API options described in this section are experimental and not yet released.
> To interact with layers you must currently use their hosted variant: -H:LayerCreate and -H:LayerUse.

To create and use layers `native-image` accepts two options: `--layer-create` and `--layer-use`.

### Option `--layer-create` builds an image layer archive from code available on the class or module path:

```
--layer-create=[layer-file.nil][,module=<module-name>][,package=<package-name>][,path=<classpath-entry>]
              builds an image layer file from the modules and packages specified by "module" and "package" or "path".
              The file name, if specified, must be a simple file name, i.e., not contain any path separators, 
              and have the *.nil extension. Otherwise, the layer-file name is derived from the image name.
              This will generate a Native Image Layer archive file containing metadata required to build
              either another layer or a final application executable that depends on this layer.
              The archive also contains the platform-native shared library corresponding to this layer.
              If this option is specified with an empty value then it disables any prior layer creation option on the command line.
```

A layer archive file has a _.nil_ extension, acronym for **N**ative **I**mage **L**ayer.

#### `--layer-create` suboptions

The **module** and **package** and **path** suboptions of `--layer-create` are used to specify the classes and resources that should be included in the layer.
Within a `--layer-create` option argument, these suboption arguments can be specified multiple times, for example:
```
--layer-create=base-layer.nil,package=ch.qos.logback.core.hook,package=ch.qos.logback.core.html,...
```

##### `--layer-create` suboption `module=<module-name>`

With this suboption, layer creation is instructed to make all packages and all resources that are part of the given module included in the layer.
In the future we will eventually provide a solution to refine the resource inclusion for the module suboption to allow fine-grained control over the included resources.

##### `--layer-create` suboption `package=<package-name>`

Suboption `package` allows the inclusion of individual Java packages. For this kind of inclusion it does not matter if the specified package is from a classpath entry or part of a module, both are supported.
Contrary to the `module` suboption, resources are not also automatically included. If resource inclusion is needed, the usual ways can be used (`resource-config.json`, `reachability-metadata.json` or resource related Feature API).
When a given package name ends with `.*`, all packages that share the same package-prefix are registered for inclusion. E.g. `package=io.netty.*` registers all packages that start with `io.netty` for inclusion.

##### `--layer-create` suboption `path=<classpath-entry>`

This is a convenience suboption that requires a `classpath entry`. The path cannot contain a comma because commas separate suboptions.
If the provided entry is not also specified in the classpath of the given `native-image` invocation, an error message is shown.
All classes and all resources from the given classpath entry are included in the layer. Note that using this suboption might lead to larger than necessary layers. Only use this suboption for uses-cases where this is not an issue.

#### Layer Creation Argument Files

Use an ordinary [Native Image argument file](../../../../../../../../../docs/reference-manual/native-image/BuildOptions.md#argument-files) to keep a long layer creation option in a separate file.
For an embedded configuration, use the following _native-image.properties_ entry:

```properties
Args = @layer-create.args
```

The referenced file contains complete options, with the continuation directive on its first line:

```text
# native-image: value-continuations

-H:LayerCreate=...
base-layer.nil
digest-ignore
module=java.base
package=io.micronaut.*
package=io.netty.*
```

The argument file is resolved relative to _native-image.properties_, using the existing directory, JAR, or macro lookup rules and containment checks.
You can also pass a complete argument file on the command line as `native-image @layer-create.args`.
Option values such as `path=` resolve against the build working directory even when they appear in an argument file.

The former `-H:LayerCreate=@layer-create.args` value redirection is no longer supported.
Migrate both the properties entry and its referenced file as shown above.
For saved Native Image bundles, regenerate the bundle or migrate the captured configuration. Deriving a bundle alone leaves obsolete option syntax in place.

The `digest-ignore` suboption takes effect only when it originates from embedded configuration, including an argument file referenced by that configuration.
It exempts the class-path or module-path entry containing _native-image.properties_ from compatibility checks, so later layer builds can omit that entry.
A standalone argument file passed as `native-image @layer-create.args` is outside those checks. You can omit `digest-ignore` there because the file has no containing entry to exempt.

Inline `LayerCreate` `path=` selections are rewritten to captured bundle inputs when creating, applying, or deriving a bundle.
Older bundles whose LayerCreate paths were not captured as input references may require explicit path migration while the original inputs are still available.

Avoid placing other class or resource files in the same classpath/modulepath entry as the file(s) defining `--layer-create`.
These files would be excluded from compatibility checks, potentially leading to subtle, difficult-to-debug issues.

### Option `--layer-use` consumes a shared layer, and can extend it or create a final executable:

```
--layer-use=layer-file.nil
            loads the given layer archive and makes it available to the build process.
            If option --layer-create=another-layer.nil is specified this creates a new layer that depends on the loaded layer.
            If no other layer option is specified this creates a final application executable that depends on the loaded layer.
            If this option is specified with an empty value then it disables any prior layer application option on the command line.
```

Specifying each option more than once is allowed, however all but the last instance is ignored.
Passing an empty value will disable the option, overwriting any previous value.
These capabilities are useful in builds with long dependency chains where one may want to overwrite or disable layer
related options from a library dependency.

#### Example Layers Option Usage

```shell
# given an application that would usually be built like this
native-image --module-path target/AwesomeLib-1.0-SNAPSHOT.jar --another-extra-option -cp . AwesomeHelloWorld

# you can now create a base-layer.nil layer from the java.base and java.awesome.lib modules
native-image --layer-create=base-layer.nil,module=java.base,module=java.awesome.lib --module-path target/AwesomeLib-1.0-SNAPSHOT.jar

# then build the application on top of the preexisting base layer 
native-image --layer-use=base-layer.nil --module-path target/AwesomeLib-1.0-SNAPSHOT.jar --another-extra-option -cp . AwesomeHelloWorld

# extend the base layer with a mid layer that adds an extra module, chaining the layers together
native-image --layer-use=base-layer.nil --layer-create=mid-layer.nil,module=java.ultimate.io.lib --module-path target/UltimateIoLib-1.0-SNAPSHOT.jar

# create an executable based on the mid layer (and implicitly on the base layer) and using the additional UltimateAwesomeHelloWorld.class from the classpath
native-image --layer-use=mid-layer.nil --module-path target/AwesomeLib-1.0-SNAPSHOT.jar:target/UltimateIoLib-1.0-SNAPSHOT.jar -cp . UltimateAwesomeHelloWorld

# the same application can be built directly on the base-layer.nil
native-image --layer-use=base-layer.nil --module-path target/AwesomeLib-1.0-SNAPSHOT.jar:target/UltimateIoLib-1.0-SNAPSHOT.jar -cp . UltimateAwesomeHelloWorld

# again, the same application can be built without any layers
native-image --module-path target/AwesomeLib-1.0-SNAPSHOT.jar:target/UltimateIoLib-1.0-SNAPSHOT.jar -cp . UltimateAwesomeHelloWorld

# additionally a shared library can be built as a top layer containing the extra C entry points, based on a preexisting layer
native-image --layer-use=base-layer.nil --module-path target/AwesomeLib-1.0-SNAPSHOT.jar --shared

# or without the layer
native-image --module-path target/AwesomeLib-1.0-SNAPSHOT.jar --shared

```

### Invariants

1. Every image build only creates one layer.

2. The image build command used to create the application layer must work without `--layer-use` and create a standalone image.
   The standalone command must completely specify the module/classpath and all other necessary configuration options

3. The layer specified by `--layer-use` must be compatible with the standalone command line.
   The compatibility rules refer to:
    - class/jar file compatibility (`-cp`, `-p`, same JDK, same GraalVM, same libs, etc.)
    - config compatibility: image builder options (e.g. GC config), etc.
    - Java system properties and Environment variables compatibility
    - access compatibility: no additional unsafe and field accesses are allowed

   In case of incompatibility an error message is printed and the build process is aborted.
   More information about compatibility checking can be found [below](#compatibility-rules)

### Compatibility rules

Layer build compatibility checks are performed to ensure the consistency of _image builder arguments_ and _classpath/modulepath entries_.
These will be covered in the following subsections.

#### Image builder arguments compatibility

The list below gives a few examples of checks that are already implemented.

- Module system options `--add-exports`, `--add-opens`, `--add-reads` that were passed in the previous image build also need to be passed in the current image build.
  Note that additional module system options not found in the previous image build are allowed to be used in the current image build.
- Builder options of the form `-H:NeverInline=<pattern>` follow the same logic as the module system options above.
- If debug option `-g` was passed in the previous image build it must also be passed in the current image build at the same position.
- Other options like `-H:EntryPointNamePrefix=...`, `-H:APIFunctionPrefix=...`, ... follow the same logic as the `-g` option.
- Environment variables provided using `-E` to the previous image build must be passed to the current image build, with their values remaining unchanged. Additional environment variables may be supplied to the current build if needed.

#### Classpath & modulepath compatibility

The classpath/modulepath entries used in the previous image layer build must also be included in the current image layer build.
These entries must retain the same content. If any of the shared entries are modified (.e.g, updated jar files), the previous image layer must be rebuilt with the updated versions.

For example, assume the previous layer build used the classpath: `/path/to/foo.jar:/path/to/bar.jar`.
Then the current layer build must include both `/path/to/foo.jar` and `/path/to/bar.jar`, possibly alongside additional entries: `path/to/foo.jar:/path/to/bar.jar:/path/to/extra.jar`.
Additionally, the contents of `foo.jar` and `bar.jar` should remain unchanged between the two builds.

**Exception**: Classpath or modulepath entries that include a `native-image.properties` file specifying the `--layer-create` option with the `digest-ignore` suboption are exempt from this rule.
These entries should be _excluded_ from subsequent layer builds.

### Limitations

- Layers are platform dependent. A layer created with `--layer-create` on a specific OS/architecture
  cannot be loaded by `--layer-use` on a different OS/architecture.
- Each layer can only depend on a previous layer. We explicitly make it impossible to depend on more than one layer to
  avoid any potential issues that can stem from _multiple inheritance_.
- A shared layer uses the platform-native shared-library format, such as _.so_ on Linux, _.dylib_ on macOS, and _.dll_
  on Windows. It is not a standard shared library file and cannot be used with other applications.

### Class Initialization

With Native Image Layers class initialization needs to be coherent between layers.
To achieve this we enforce that the initialization state of types in shared layers stays exactly the same in the
subsequent dependent layers.
More concretely if a class `A` is initialized at build time in a base layer, then it will be automatically
initialized at build time in the extension layers. The same holds for run time initialization.
In the future we plan to relax this restriction and allow run-time initialized types in base layers to be promoted
into build-time initialized types in the extension layers.

## Packaging Native Image Layers

At build time a shared layer is stored in a layer archive that contains the following artifacts:

```shell
[shared-layer.nil]                   # shared layer archive file
  ├── shared-layer.lsb               # snapshot of the shared layer metadata; used by subsequent build processes
  ├── shared-layer.big               # serialized shared layer compiler graphs; used by subsequent build processes
  ├── shared-layer.<lib>             # shared library of the shared layer; used by subsequent build processes and at run time
  └── shared-layer.properties        # contains info about layer input data
```

The layer snapshot file will be consumed by subsequent build processes that depend on this layer.
It contains Native Image metadata, such as the analysis universe and available image singletons.
Sharing compiler graphs between layers enables cross-layer optimizations such as inlining.
The shared library file will be used at build time for symbol resolution, and at run time for application execution.
The layer properties file contains metadata that uniquely identifies this layer: the options used to create the
layer, all the input files and their checksum.
Subsequent layer builds use the properties file to validate the layers they depend on: the JAR files that the build
depends on must exactly match those that were used to build the previous layers.
