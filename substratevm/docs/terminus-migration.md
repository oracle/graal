# Project Terminus Migration Guide

This guide is for Native Image developers migrating build-time code toward Terminus-safe guest-context APIs.

For the broader design, see [Project Terminus](project-terminus.md).
For context and lifecycle terms, see [Project Terminus Terminology](terminus-terminology.md).

## Core Migration Rules

The primary API for working with the guest context is `GuestAccess`.

When migrating code for Terminus, prefer JVMCI- and `VMAccess`-based APIs over Java core reflection whenever the code interacts with guest-loaded types, methods, fields, modules, or invocation paths.

### Module Structure

The core guest modules are as follows:

| Java module | `mx` distribution | Role |
| --- | --- | --- |
| `org.graalvm.nativeimage.shared` | `SVM_SHARED` | APIs and utilities intended for use in both contexts. Sharing a type does not mean sharing its instances. |
| `org.graalvm.nativeimage.guest.staging` | `SVM_GUEST_STAGING` | A transitional home for code being moved to the guest. Both contexts load this module during migration. |
| `org.graalvm.nativeimage.guest` | `SVM_GUEST` | Guest-context components that the builder does not need to access directly. |

For use cases that need `JVMCI` in the guest, the following modules may be used:

| Java module | `mx` distribution | Role |
| --- | --- | --- |
| `org.graalvm.nativeimage.jvmci.shared` | `SVM_JVMCI_SHARED` | JVMCI contracts used by both builder and guest code. |
| `org.graalvm.nativeimage.jvmci.guest.staging` | `SVM_JVMCI_GUEST_STAGING` | Transitional home for code that depends on JVMCI and is being moved to the guest. |
| `org.graalvm.nativeimage.jvmci.guest` | `SVM_JVMCI_GUEST` | Guest-context components that depend on JVMCI. |

### Choose APIs by Context Ownership

Before replacing reflection with JVMCI, identify which VM context owns the element being queried.

Use core reflection for same-context queries:

- builder-context code inspecting builder-owned elements;
- guest-context code inspecting guest-owned elements.

Use JVMCI, `GuestAccess`, and `VMAccess` for builder-to-guest queries.

As a rule of thumb:

- core reflection means "query an element owned by the current VM context";
- JVMCI / `GuestAccess` means "query a guest-owned element from the builder context".

`Cross-context` is the general term for communication across the builder/guest boundary, but the
metadata and reflection migration APIs described here are directional: they support
builder-to-guest queries. Guest-to-builder reflection is not a corresponding general-purpose
operation. Exceptional communication in that direction must use an explicit host proxy, callback,
or service boundary.

Do not route hosted-only or builder-owned elements through `GuestAccess` just to get JVMCI-shaped metadata. Such elements may not exist in the guest context, and the lookup can fail or report false negatives.

### Naming Conventions

The core rules are as follows:

- Use the `Guest` prefix for builder-side facades that call into the guest, such as [`GuestOptionKey`](../src/com.oracle.svm.core/src/com/oracle/svm/core/option/GuestOptionKey.java).
- Use the `Builder` prefix for guest-side facades that call into the builder, such as [`BuilderImageLayerBuildingSupport`](../src/com.oracle.svm.guest.staging/src/com/oracle/svm/guest/staging/BuilderImageLayerBuildingSupport.java).
- Types from the `org.graalvm.nativeimage.shared` module typically need no prefix.

A type from the shared module can serve as a singleton key in both contexts without sharing an instance.
Use this pattern in either of the following cases:

- A stateless or immutable singleton can have a separate instance in each context if the instances behave equivalently without depending on live state in the other context.
  For example, [`setupObjectLayout()`](../src/com.oracle.svm.hosted/src/com/oracle/svm/hosted/GuestImageGeneratorSupport.java) constructs the guest's `ObjectLayout` from the builder-selected values.
- One context owns the state, and the implementation in the other context delegates to it, as with [`BuildPhaseProvider`](../src/com.oracle.svm.core/src/com/oracle/svm/core/BuildPhaseProviderImpl.java).

### Choose Annotation APIs By Ownership

Choose the annotation API according to the context that owns the queried element. This API choice
does not depend on whether the build is isolated:

| Query direction | API |
| --- | --- |
| Builder to builder | `AnnotationAccess` |
| Builder to guest | `GuestAnnotationAccess` |
| Guest to guest | `AnnotationAccess` |

Isolation only changes the implementation behind these APIs:

| Mode | Builder `AnnotationAccess` | Builder `GuestAnnotationAccess` | Guest `AnnotationAccess` |
| --- | --- | --- | --- |
| Non-isolated | `SubstrateAnnotationExtractor` | The same `SubstrateAnnotationExtractor` | `SubstrateAnnotationExtractor` |
| Fully isolated | `HostAnnotationExtractor` | `GuestAnnotationBackend` | Host proxy to `GuestAnnotationAccess`, backed by `GuestAnnotationBackend` |

`AnnotationExtractor` is the low-level same-VM service behind `AnnotationAccess`. It may be used
directly only during early bootstrap, before the context-local `AnnotationExtractor` singleton is
available. Normal annotation-query consumers must not use concrete extractor implementations.

The fully isolated host backend uses core reflection for builder-owned metadata. Consequently, its
annotation type enumeration can materialize annotations and initialize their interfaces. This is an
accepted builder-only exception; non-isolated and guest metadata paths preserve the reduced class
initialization behavior of `AnnotationAccess`.

`GuestAnnotationAccess` is primarily a build-time builder-to-guest API. Existing Crema and Ristretto
compiler paths are narrow runtime exceptions and do not make it a general runtime annotation API.
Class-based convenience overloads require annotation classes shared by both contexts; use JVMCI
types for guest-only annotations. Guest-to-guest `AnnotationAccess` remains a same-context API even
when its fully isolated implementation delegates through a host proxy.

## Reflection And Metadata Replacements

| Core reflection / hosted API                                                                 | Terminus-safe replacement                                                                                | Notes |
| -------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------- | --- |
| `RuntimeReflection`                                                                          | `JVMCIRuntimeReflection`                                                                                 | Use Terminus-safe registration paths instead of host reflection state. |
| `RuntimeJNIAccess`                                                                           | `JVMCIRuntimeJNIAccess`                                                                                  | Prefer guest-aware access paths. |
| `RuntimeProxyCreation`                                                                       | `JVMCIRuntimeProxyCreation`                                                                              | Avoid assuming host reflection ownership. |
| `JNIAccess`                                                                                  | `JVMCIJNIAccess`                                                                                         | Same class name pattern with `JVMCI` prefix. |
| `AccessCondition`                                                                            | `JVMCIAccessCondition`                                                                                   | Use the JVMCI-aware variant. |
| `FeatureAccess.findClassByName()`                                                            | `InternalFeatureAccess.findTypeByName()`                                                                 | Use type lookup instead of host `Class<?>` lookup. |
| `Class.getDeclaredMethod()`                                                                  | `JVMCIReflectionUtil.getDeclaredMethod(...)` or `JVMCIReflectionUtil.getUniqueDeclaredMethod(...)`        | Use `getDeclaredMethod(...)` with an explicit return type when covariant-return bridge methods can share a name and parameter types. Use `getUniqueDeclaredMethod(...)` when name and parameter types must identify exactly one method. |
| `Class.getDeclaredConstructor()`                                                             | `JVMCIReflectionUtil.getDeclaredConstructor(...)`                                                        | Same uniqueness caveat as method lookup. |
| `Class.getConstructors()`                                                                    | `JVMCIReflectionUtil.getConstructors(...)`                                                               | Keep lookup in JVMCI space. |
| `Class.getDeclaredMethods()`                                                                 | `ResolvedJavaType.getDeclaredMethods(true)`                                                              | The `true` value for `forceLink` is important so methods with bytecodes have non-null `ResolvedJavaMethod.getCode()`. |
| `Class.getDeclaredFields()`                                                                  | `JVMCIReflectionUtil.getAllFields(ResolvedJavaType)`                                                     | JVMCI includes internal fields (`ResolvedJavaField.isInternal()`), unlike core reflection. |
| `Class.getTypeName()`                                                                        | `JVMCIReflectionUtil.getTypeName(ResolvedJavaType)`                                                      | Direct type-name replacement. |
| `Class.getModifiers()`                                                                       | `JVMCIReflectionUtil.getJavaLanguageModifiers(ResolvedJavaType)`                                         | Use when member-class modifiers from the `InnerClasses` attribute, such as `static`, are required. Prefer `ResolvedJavaType.getModifiers()` when class access flags are sufficient. |
| `Class.getDeclaringClass()`                                                                  | `JVMCIReflectionUtil.getDeclaringType(ResolvedJavaType)`                                                 | Unlike `ResolvedJavaType.getEnclosingType()`, returns `null` for local and anonymous types. |
| `Class.getCanonicalName()`                                                                   | No direct replacement                                                                                    | Usually only needed for reporting; prefer suitable `JavaType` / `ResolvedJavaType` naming helpers. |
| `Class.getSimpleName()`                                                                      | `JVMCIReflectionUtil.getSimpleName(ResolvedJavaType)`                                                    | Preserves simple-name semantics for arrays, top-level, member, local, and anonymous classes. |
| `Module`, `ModuleLayer`, `Package`                                                           | `ResolvedJavaModule`, `ResolvedJavaModuleLayer`, `ResolvedJavaPackage`                                   | These are the JVMCI-side equivalents used during Terminus migration. |
| `ModuleLayer.boot()`                                                                         | `JVMCIReflectionUtil.bootModuleLayer()`                                                                  | Use the JVMCI boot layer view. |
| `ModuleLayer.boot().findModule(moduleName)`                                                  | `JVMCIReflectionUtil.bootModuleLayer().findModule(moduleName)`                                           | Common in `afterRegistration`; transitional and expected to become less important after migration. |
| `clazz.getProtectionDomain().getCodeSource().getLocation()`                                  | `JVMCIReflectionUtil.getOrigin(type)`                                                                    | Use JVMCI type origin lookup. |
| `Class.isAssignableFrom(Class)`                                                              | `ResolvedJavaType.isAssignableFrom(ResolvedJavaType)` or `ReflectionUtil.isAssignableFrom(Class, Class)` | Use `ResolvedJavaType` for runtime or guest types; `ReflectionUtil` is acceptable for known hosted literals when satisfying `VerifyReflectionUsage`. |
| `ReflectionUtil.invokeMethod(...)`, `Method.invoke(...)`, and ordinary reflective invocation | `GuestAccess.get().invoke(...)`                                                                          | Preferred invocation path for guest methods. |

## Moving Code From Host/Core To Guest Or Shared Modules

When moving runtime code from host/core modules into `com.oracle.svm.shared`,
`com.oracle.svm.guest.staging`, or `com.oracle.svm.guest`, adapt APIs and comments that
were only valid because the code previously lived with hosted or compiler dependencies.

### Split Large Migrations Into Steps

- **Move independent prerequisites first.** Before adding a bridge, check whether the dependency can be removed or reversed. For example, moving the reference-map format constants to the [`InstanceReferenceMapDecoder`](../src/com.oracle.svm.guest.staging/src/com/oracle/svm/guest/staging/core/heap/InstanceReferenceMapDecoder.java) lets the decoder move without the encoder. Move tightly coupled types together when splitting them would introduce a boundary with no lasting purpose.
- **Split along an ownership boundary.** Move the runtime data or behavior that belongs in the guest; leave builder-only setup in the builder. For example, the guest needs the hub offsets, but [`DynamicHubOffsetsFeature`](../src/com.oracle.svm.hosted/src/com/oracle/svm/hosted/meta/DynamicHubOffsetsFeature.java) still discovers and initializes them during the build.
- **Move the contract without every part of its API.** If one operation exposes a type that cannot move yet, keep that operation on a separate interface. [`ImageCodeInfoProvider`](../src/com.oracle.svm.core/src/com/oracle/svm/core/code/ImageCodeInfoProvider.java) lets `SharedMethod` move without `ImageCodeInfo`; its accessor keeps the cast in one place and documents why it is valid.
- **Make temporary workarounds easy to remove.** If an operation cannot move yet, [bridge only that operation](#builder-to-guest-api-adaptations). If only a declaration type is inaccessible and the value already has the intended type, record it with [`@ShouldBe`](#document-temporary-declaration-types). State what will make the workaround unnecessary. When that condition is met, remove the bridge, restore the precise type, or fold the extracted code back into its owner.

**Structure the PR for review.** Put dependency changes before the move, and keep import-only updates separate from changes that introduce casts, alter initialization, or change where an operation runs. In the PR description, tell reviewers what made the move possible, what remains on the other side, and which temporary adaptations the move eliminates. Validate the final tree as a whole.

### Package And Dependency Shape

| Host/core pattern | Guest/shared adaptation | Notes |
| --- | --- | --- |
| Moving `com.oracle.svm.core...` code to guest staging | Insert `guest.staging` after `com.oracle.svm`, e.g., `com.oracle.svm.core.memory` to `com.oracle.svm.guest.staging.core.memory` | Preserve the original package suffix so moves stay mechanical and match prior Terminus refactorings. |
| Javadoc `{@link ...}` to a target that is no longer visible after the move | Use `{@code ...}` | Preserve the referenced name in Javadoc without adding guest/shared dependencies only to keep documentation links resolvable. |

Preserve existing platform-specific `mx` project boundaries when moving code into guest staging or the guest.
For example, move POSIX and Windows code into separate guest projects even if both projects ship in the same distribution and Java module.
Keep the `@Platforms` annotations on the moved types and their exact packages: target-platform filtering does not replace project-level dependency checks.
Discuss any consolidation separately and agree on it case by case rather than merging projects as a side effect of a Terminus migration.

### Add Guest Modules

Guest visibility alone does not make a module part of the Native Image runtime.
When adding a module to the guest, check three things:

- **Packaging.** For a shipped JAR, add it to guest `jar_distributions` and keep it in `builder_jar_distributions` if the builder also needs it.
  Qualify internal package exports and update the affected distribution structure manifests.
- **Initialization.** Check whether the existing build-time initialization rule for `com.oracle.svm` applies and is appropriate.
  Registering a guest module does not change its initialization policy.
- **Linking and core types.** Register always-present Native Image runtime modules in [`HostedModuleSupport.STANDARD_GUEST_MODULES`](../src/com.oracle.svm.util/src/com/oracle/svm/util/HostedModuleSupport.java); keep optional modules conditional.
  Registration gives the module default link-at-build-time treatment in fully isolated builds and includes it in core-type classification, which affects runtime class loaders and open-world and layered-image analysis.

Verify module resolution and the intended policies under both non-isolated Host and fully isolated Espresso VMAccess.

### Builder-To-Guest API Adaptations

Moving code from the builder into guest staging is not only a package rename.
Code must stop depending on builder-only helpers and compiler-only annotations unless those dependencies are valid in the new module.

| Builder/core pattern | Guest/shared adaptation | Notes |
| --- | --- | --- |
| `jdk.graal.compiler.api.replacements.Fold` | `com.oracle.svm.shared.meta.GuestFold` | Use for Fold-like constants in runtime/guest-side code without adding a `jdk.graal.compiler` dependency. Folding is performed in the guest context. |
| `@AutomaticallyRegisteredImageSingleton` on a class moved to guest staging | Manual guest singleton installation | Do not use the annotation for guest/staging classes for now; install the guest singleton manually. GR-76880 tracks evidence for whether automatic registration support is worth implementing, so this guidance might change later. |
| Code moved to the guest still needs builder-owned state or functionality. | Expose a shared interface and have the guest call the builder through a [host proxy](terminus-terminology.md#host-proxy). Use a guest-side helper where useful. | [`BuilderImageLayerBuildingSupport`](../src/com.oracle.svm.guest.staging/src/com/oracle/svm/guest/staging/BuilderImageLayerBuildingSupport.java) queries the builder's layer state; guest `UserError.abort(...)` asks the builder to report an error. |
| Builder code still needs state or functionality that moved to the guest. | Use a builder-side facade that calls into the guest through `GuestAccess`. | `GuestOptionKey` reads the current value of a guest runtime option; [`GuestImageHeapCollectionSupport`](../src/com.oracle.svm.hosted/src/com/oracle/svm/hosted/heap/GuestImageHeapCollectionSupport.java) asks the guest to update or verify its collections. |
| Both contexts need a service that is stateless or immutable by the time it is used. | Put the type in the shared module and provide equivalent context-local singletons. | [`setupObjectLayout()`](../src/com.oracle.svm.hosted/src/com/oracle/svm/hosted/GuestImageGeneratorSupport.java) constructs the guest's `ObjectLayout` from the builder-selected settings. Subsequent layout queries are local. |
| A service needs to move to guest staging before all its dependencies can move with it. | If moving a dependency would pull in a larger set of changes, delegate the needed operation through [`GuestStagingDependencyBridge`](../src/com.oracle.svm.guest.staging/src/com/oracle/svm/guest/staging/GuestStagingDependencyBridge.java). | For example, [`HeapSizeVerifier`](../src/com.oracle.svm.guest.staging/src/com/oracle/svm/guest/staging/HeapSizeVerifier.java) uses the bridge for heap-layout queries. Document when each bridge method can be removed. |
| `jdk.vm.ci.meta.JavaKind` | `com.oracle.svm.espresso.classfile.JavaKind` | Use the shaded `ESPRESSO_SVM` enum. Convert JVMCI kinds in the builder, as in [`ObjectLayoutCompilerSupport`](../src/com.oracle.svm.core/src/com/oracle/svm/core/config/ObjectLayoutCompilerSupport.java). |

### Document Extracted Support Classes And Bridges

When you extract functionality into a support class or bridge during migration, document its architectural role in the class Javadoc:

- Explain who calls the class, what it provides or adapts, and which dependency constraint requires the separation.
- Use the established [context and lifecycle terminology](terminus-terminology.md).
  Describe builder-side or guest-side roles rather than inventing architectural labels such as "core-side" from package names.
- Record the verified origin of extracted functionality and why it remains separate from the migrated code.
  Preserve relevant rationale so future changes can reassess the boundary without reconstructing its history.
- Describe known conditions for reconsidering the split without promising removal.
  Call the class temporary only when that lifecycle is established; otherwise explain that it may remain a builder/guest bridge.

### Document Guest-to-Builder Proxy Contracts

[`@GuestInvoked`](../src/com.oracle.svm.util/src/com/oracle/svm/util/GuestInvoked.java) marks a builder-side method called by the guest through a host proxy.
Use [`@GuestType`](../src/com.oracle.svm.util/src/com/oracle/svm/util/GuestType.java) on guest values represented by builder-side parameters or return values when the expected type is useful.
`@GuestType` is informational and also applies outside proxy callbacks.

If a class literal becomes inaccessible, use `typeName` rather than adding a dependency just for the hint, for example `@GuestType(typeName = "com.example.guest.Node[]")`.
Use `Class.getTypeName()` format: dots for packages, `$` for nested classes, and `[]` for arrays.

### Document Temporary Declaration Types

Use [`@ShouldBe`](../src/com.oracle.svm.shared/src/com/oracle/svm/shared/ShouldBe.java) when a declaration temporarily uses a less precise Java type because its intended type is not visible from the migrated module.
Specify `typeName` using `Class.getTypeName()` format, for example `@ShouldBe(typeName = "com.example.runtime.Node") Object node`, and keep the migration condition and tracking issue nearby.
Unlike `@GuestType`, which describes the guest type represented by a builder-side value, `@ShouldBe` describes the future source type of the annotated declaration.

Use `@ShouldBe` only when the current value is still an instance of the intended type.
Do not use it when a temporary API changes the value representation, such as replacing an object with an offset, or combines multiple eventual types or overloads; preserve a precise migration comment instead.

### Preserve Guest Module Encapsulation

Never add an `opens` edge from `SVM_GUEST` or `SVM_GUEST_STAGING` to `org.graalvm.nativeimage.builder`.
If builder code appears to require reflective access to a guest or guest-staging package, treat that requirement as a boundary-design red flag.
Keep the operation in the guest context and expose a narrow guest-aware API or bridge instead.

## Practical Guidance

### Prefer Guest-Context APIs Over Host Reflection

Under Terminus, code frequently operates on guest-loaded types that do not have a reliable or meaningful host `Class<?>` counterpart.
That means reflection-based code is often either incorrect or only accidentally correct while running in host mode.

Use:

- `GuestAccess.get()` for guest-context operations
- `JVMCIReflectionUtil` for reflection-like helpers
- `ResolvedJavaType`, `ResolvedJavaMethod`, and `ResolvedJavaField` for type and member reasoning
- `VMAccess` and constant-reflection APIs when translating guest objects into build-time metadata

Do not cache references to guest values in builder static fields: those references become invalid when the guest context is discarded.

### Use JVMCI Feature Access Methods Through Access Implementations

When migrating an `InternalFeature`, keep the lifecycle method signatures typed with the normal `Feature.*Access` interfaces for now.
If the feature needs a JVMCI-based operation, cast the access object to the matching `FeatureImpl.*AccessImpl` class and call the method provided by the corresponding `JVMCIFeatureAccess.*Access` interface.

For example, prefer:

```java
@Override
public void beforeAnalysis(BeforeAnalysisAccess access) {
    FeatureImpl.BeforeAnalysisAccessImpl accessImpl = (FeatureImpl.BeforeAnalysisAccessImpl) access;
    ResolvedJavaType type = accessImpl.findTypeByName("com.example.Foo");
    accessImpl.registerAsInHeap(type);
}
```

over changing the feature method signature to use `JVMCIFeatureAccess.BeforeAnalysisAccess` directly.

The `FeatureImpl.*AccessImpl` classes implement both the public `Feature.*Access` interface and the matching `JVMCIFeatureAccess.*Access` interface.
This lets internal features gradually replace reflection types such as `Class<?>`, `Field`, `Method`, and `Constructor` with JVMCI types such as `ResolvedJavaType`, `ResolvedJavaField`, and `ResolvedJavaMethod`, while migrated and non-migrated features keep the same lifecycle shape.

Once the migration is complete and `InternalFeature` no longer extends the core-reflection-based `Feature` interface, most casts to `FeatureImpl.*AccessImpl` should become cleanup work.

### Be Careful With Lookup Semantics

Several JVMCI replacements are intentionally stricter than reflection lookups.
For example, unique-declaration helpers can return `null` if a method name and parameter list do not resolve unambiguously.
Migration work should handle that explicitly rather than assuming reflective lookup semantics.

### Migrate Module Access

The migration guide treats module and package APIs as part of the same transition.
If code currently reasons in terms of `Module`, `ModuleLayer`, or `Package`, move it toward:

- `ResolvedJavaModule`
- `ResolvedJavaModuleLayer`
- `ResolvedJavaPackage`
- `JVMCIReflectionUtil.bootModuleLayer()`

### Keep Invocation Guest-Aware

If existing hosted code uses `Method.invoke(...)` or helper wrappers around core reflection, replace that with `GuestAccess.get().invoke(...)` so the invocation stays within the intended guest-context model.
Use [`@BuilderInvoked`](../src/com.oracle.svm.shared/src/com/oracle/svm/shared/BuilderInvoked.java) to mark the guest-side entry point of a builder-to-guest callback.

## Migration Checklist

- Identify whether each query is same-context or builder-to-guest.
- Keep same-context queries on core reflection.
- Use `JVMCIFeatureAccess.*Access` methods through the matching `FeatureImpl.*AccessImpl` cast when migrating feature access operations.
- Replace builder-to-guest core reflection lookups with `JVMCIReflectionUtil` or JVMCI metadata APIs.
- Replace builder-to-guest class-based assignability checks with `ResolvedJavaType.isAssignableFrom(...)`.
- Replace builder-to-guest reflective invocation with `GuestAccess.get().invoke(...)`.
- Replace builder-to-guest module-layer queries with JVMCI module-layer APIs.
- Use explicit host proxies, callbacks, or services for exceptional guest-to-builder communication; do not reflect over builder classes from the guest.
- Document and handle cases where JVMCI helpers can return `null` instead of assuming reflection-style success.
- Confirm that guest and guest-staging packages are not open to the builder; redesign the boundary instead of adding an `opens` edge.
