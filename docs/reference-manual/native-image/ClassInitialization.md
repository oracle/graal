---
layout: docs
toc_group: optimizations-and-performance
link_title: Class Initialization
permalink: /reference-manual/native-image/optimizations-and-performance/ClassInitialization/
redirect_from: /reference-manual/native-image/ClassInitialization/
---

# Class Initialization in Native Image

The semantics of Java requires that a class is initialized the first time it is accessed at runtime.
Class initialization has negative consequences for compiling Java applications ahead-of-time for the following two reasons:

* It significantly degrades the performance of a native executable: every access to a class (via a field or method) requires a check to ensure the class is already initialized. Without optimization, this can reduce performance by more than twofold.
* It increases the amount of computation&mdash;and time&mdash;to start up an application. For example, the simple "Hello, World!" application requires more than 300 classes to be initialized.

To reduce the negative impact of class initialization, Native Image supports class initialization at build time: it can initialize classes when it builds an executable, making runtime initialization and checks unnecessary.
All the static state from initialized classes is stored in the executable.
Access to a class's static fields that were initialized at build time is transparent to the application and works as if the class was initialized at runtime.

> Note: Native Image removes the stack trace from a `Throwable` stored in the image heap, including frames assigned with `Throwable.setStackTrace()` at build time.
> If your application needs those frames, call `setStackTrace()` at run time, for example, by initializing the class that holds the `Throwable` at run time.

However, Java class initialization semantics impose several constraints that complicate class initialization policies, such as:

* When a class is initialized, all its superclasses and superinterfaces with default methods must also be initialized.
Interfaces without default methods, however, are not initialized.
To accommodate this requirement, a short-term "relevant supertype" is used, as well as a "relevant subtype" for subtypes of classes and interfaces with default methods.
* Relevant supertypes of types initialized at build time must also be initialized at build time.
* Relevant subtypes of types initialized at runtime must also be initialized at runtime.
* No instances of classes that are initialized at runtime must be present in the executable.
* With `--future-defaults=predictable-build-time-initialization`, a class initialized at build time must not reference instances of run-time initialized classes, directly or indirectly, through its static fields,
  even if reachability analysis does not mark those instances as reachable.

To enjoy the complete out-of-the-box experience of Native Image and still get the benefits of build-time initialization, Native Image does two things:
* [Build-Time Initialization](#build-time-initialization)
* [Automatic Initialization of Safe Classes](#automatic-initialization-of-safe-classes)

To track which classes were initialized and why, pass the command-line option `-H:+PrintClassInitialization` to the `native-image` tool.
This option helps you configure the `native image` builder to work as required.
The goal is to have as many classes as possible initialized at build time, yet keep the correct semantics of the application.

## Build-Time Initialization

Native Image initializes most JDK classes at build time, including the garbage collector, important JDK classes, and the deoptimizer.
For all of the classes that are initialized at build time, Native Image gives proper support so that the semantics remain consistent despite class initialization occurring at build time.
If you discover an issue with a JDK class behaving incorrectly because of class initialization at build time, please [report an issue](https://github.com/oracle/graal/issues/new).

### Verification of Objects Referenced by Static Fields

By default, Native Image verifies that objects included in the executable's image heap are instances of build-time initialized classes and are allowed in the image heap.

With `--future-defaults=predictable-build-time-initialization`, this verification extends to any object referenced directly
or indirectly by static fields of build-time initialized classes that could become part of the image heap.
This makes reporting of class initialization violations more reliable, as these errors are no longer masked by reachability.
If an object is found to be an instance of a run-time initialized class, the build fails with an error showing a path from a
build-time initialized class to the offending object and suggesting how to resolve the violation.
This option also enables `--future-defaults=run-time-initialize-xml`.

This example shows the difference in behavior.
The build-time initialized class `Root` holds a single static field that is not deemed reachable by static analysis.
The field references, through a `Wrapper`, an instance of a run-time initialized class `UnreachableValue`.

```java
class Root { // --initialize-at-build-time
    static final Wrapper unreachable = new Wrapper(new UnreachableValue());
}

class Wrapper { // --initialize-at-build-time
    final Object value;

    Wrapper(Object value) {
        this.value = value;
    }
}

class UnreachableValue { // --initialize-at-run-time
}
```

Previously, this program built successfully.
However, an unrelated code change could make the field reachable and cause the build to fail.

With `--future-defaults=predictable-build-time-initialization`, the build fails predictably even while the field remains unreachable.
The diagnostic identifies the run-time initialized type `UnreachableValue`, the root class `Root`, and the path `Root.unreachable.value` from the root to the violating object.

The safer resolution is to initialize `Root` at run time, which prevents the root's static state from being persisted in the image heap:

```shell
native-image --initialize-at-run-time=Root ...
```

Alternatively, if objects of type `UnreachableValue` are intended to be persisted in the image heap, initialize that class at build time:

```shell
native-image --initialize-at-build-time=UnreachableValue ...
```

This feature does not change the contents of the executable: checking a field does not cause its contents to be included.

## Automatic Initialization of Safe Classes

For application classes, Native Image tries to find classes that can be safely initialized at build time.
A class is considered safe if all of its relevant supertypes are safe and if the class initializer does not call any unsafe methods or initialize other unsafe classes.

A method is considered unsafe if:

* It transitively calls into native code (such as `System.out.println`): native code is not analyzed so Native Image cannot know if illegal actions are performed.
* It calls a method that cannot be reduced to a single target (a virtual method).
This restriction avoids the explosion of search space for the safety analysis of static initializers.
* It is substituted by Native Image. Running initializers of substituted methods would yield different results in the hosting Java Virtual Machine (JVM) than in the produced executable.
As a result, the safety analysis would consider some methods safe but calling them would lead to illegal states.

The list of all classes that are proven safe is output to a file via the `-H:+PrintClassInitialization` command-line option to the `native-image` tool.

> Note: You can also [Specify Class Initialization Explicitly](guides/specify-class-initialization.md).

### Related Documentation

- [Native Image Basics](NativeImageBasics.md#image-build-time-vs-image-run-time)
- [Native Image Compatibility Guide](Compatibility.md)
- [Specify Class Initialization Explicitly](guides/specify-class-initialization.md)
