# The stable contract (spec)

Status: normative. The dump, its tasks and the tool of both checks are implemented in this repository; the coverage
check that runs the tool over the integration is gradle/gradle's (§8). This document describes `@StableContract`, the
annotation of the declarations of the published modules that the Gradle integration consumes, and the two checks that
keep the annotated set equal to what the integration references and keep a change to it visible in review. The code
is the rule and this document is its prose statement. Where the two disagree, the code wins and this document is the
bug.

## 1. Why the annotation exists

The Gradle integration is in gradle/gradle (`docs/specs/xdl-distribution.md`, "Recommendation"). gradle/gradle takes
the published modules of this build, the group `org.gradle.xdl`, as artifacts at a version it pins. A change to a
declaration that the integration uses can no longer be fixed in the commit that makes it: it reaches Gradle through a
release of XDL and a change of the pinned version.

`@StableContract` marks each declaration of a published module that the integration consumes. A person or an agent
changes one only with a matching change planned on the Gradle side (§5). The set is computed from the references of
the integration, never kept by hand (§6), and the annotation also draws the API boundary that the published modules
otherwise lack, one consumer at a time.

## 2. What the annotation means

### 2.1 The annotation

`xdl.annotations.StableContract`, in `:xdl-annotations` (`libs/annotations`), has binary retention, no parameter, and
the targets class, function, property, constructor and type alias. `xdl.published-library` adds it to every
published module with code, in configurations that no published POM or Gradle Module Metadata names. It is in the class
files of a published jar as `RuntimeInvisibleAnnotations`:

- on the class, the method or the constructor that it annotates;
- for a property, on the synthetic static `get<Name>$annotations()` of the class or the file facade that holds the
  property, a `const val` included;
- for a type alias, on the synthetic `<Alias>$annotations()` of the file facade, and in the Kotlin metadata of the
  alias.

### 2.2 On a type

The type is contract: its name, its kind, its supertypes, for a sealed type the set of its direct subtypes, for an
enum class its entries, for a value class its underlying property. So is every public or protected function, property
and constructor that the type declares, and every one that its companion object declares.

A nested class or object is not covered by its outer type. It carries an annotation of its own.

### 2.3 On a function, a property, a constructor or a type alias

The declaration is contract, and so are the name and the kind of its declaring type, when it has one. A declaration
at the top level of a file has no declaring type that the annotation can cover: the annotation has no file target.

### 2.4 What is fixed

A declaration that is contract keeps its Kotlin signature as the dump of §3.1 renders it. Its body and its behaviour
are not in the dump. A change of behaviour under the same signature is a change for gradle/gradle all the same, and
the rule of §5 applies to it.

## 3. The two checks

The two checks split along the boundary between the two repositories. The dump is a check of this repository, since it
describes the published modules. The coverage check is gradle/gradle's, since its consumers are the projects of the
integration there (§8). The tool of both checks is the module `:xdl-stable-contract` (`libs/stable-contract`), which
this repository publishes as `org.gradle.xdl:xdl-stable-contract`. It depends on ASM and `kotlin-metadata-jvm`, and on
no Gradle API; of this repository, it takes only the compile-only `:xdl-annotations` of every published module (§2.1).
Its two entry points, `renderDump` and `analyzeCoverage` of `xdl.stablecontract.StableContractFiles`, take JDK types
only, and return a JDK type or, for `analyzeCoverage`, a result whose two getters do, so that a caller that loads the module in a class loader of its own (§8) calls them reflectively with no
class of this repository at compile time. They carry no `@StableContract`: such a caller names them in strings, which no
check reads (§7), and an annotation on them would be dead. `StableContractFilesSpec` pins their class, their names, and
their parameter and return types instead (§3.3).

### 3.1 The dump of the annotated declarations

Each published module with code that has an annotated declaration has a checked-in dump of them,
`<module directory>/api/stable-contract.api`. A module with no annotated declaration has no dump file. The file is in
the directory `api/` of the module, where the ABI tools of Kotlin write their dumps, so that a reader who looks for
the API of a module finds it there. It is one file per module, with a section for each set of classes: `main`, and for
`:xdl-lsp` also `testFixtures`.

The dump is rendered from the Kotlin metadata of the module's JVM classes (`kotlin-metadata-jvm`, at the Kotlin
version of the catalog), with the class files read by ASM. For a multiplatform module these are the classes of its
`jvm` target, which hold its common code. An `expect` declaration has no class of its own, and the dump shows its
`actual`.

- A section starts with its name. It holds blocks, one for each class and one for each file facade that holds an
  annotated declaration, sorted by name, each block with its header at column 0 and its members indented. A diff of
  the file then shows the header of its block as the context of each hunk.
- The header of an annotated type is the full Kotlin header: `@StableContract`, the visibility, the modality and the
  kind modifiers, the qualified name, the type parameters with their bounds, and the supertypes. Below it, a line
  lists the sealed subclasses, the enum entries or the underlying property, where the type has them, then every
  public or protected member, then the block of the companion object with its members.
- The header of a type that is not annotated is its kind and its qualified name, and the block lists only the members
  that carry the annotation. The block of a file facade is headed `package <name> (<file>)`.
- A member line is the Kotlin signature with fully qualified types: nullability, type arguments with their variance,
  type parameters with their bounds and `reified`, the receiver, the context parameters, `suspend`, `inline`,
  `infix`, `operator`, `tailrec`, `external`, `const` with its value, `lateinit`, `vararg`, `noinline`,
  `crossinline`, `= ...` for a parameter with a default value, the visibility of a setter that differs from its
  property's, and for a type alias its underlying type. A line starts with `@StableContract` where the declaration
  carries the annotation itself.
- The order of the blocks and of the lines does not depend on the order of the class files, so the file is the same
  on every machine and at every run.

`xdl.published-library` registers two tasks in every module that applies the Kotlin JVM or the Kotlin multiplatform
plugin, with no list of modules: `checkStableContract`, which `check` runs, renders the dump of the compiled classes
and fails when it differs from the checked-in file, or when one of the two is absent and the other is not. It names
the lines that differ, or, when the two hold the same lines, the first line at which their order differs;
`updateStableContract` writes the file, or deletes it when the module has no annotated declaration. `./gradlew updateStableContract` writes the dumps of every module.
In `:xdl-stable-contract`, `StableContractDump.kt` renders and `StableContractClasses.kt` reads class files;
`renderDump` takes the sections, each a `java.util.Map.Entry` of its name and its class directories or jars, in their
order, and returns the text of the dump. `StableContractTasks.kt` in `buildSrc` holds the task classes and their
registration. `buildSrc` builds before the projects of the build and cannot depend on one, so a task loads the tool in a
class loader of its own, a `java.net.URLClassLoader` over the runtime classpath of `:xdl-stable-contract`, which
`xdl.published-library` resolves in each module, with the platform class loader as its parent, and calls `renderDump`
reflectively. The tool then reads with the `kotlin-metadata-jvm` and the `kotlin-stdlib` of that classpath, at the
Kotlin version of the catalog. A class loader below the one of the build logic, such as that of a Gradle worker with
classloader isolation, would find first the copies that the running Gradle embeds, at its Kotlin version.

A class whose Kotlin metadata is present and cannot be read fails both checks, with the name of the class and the
cause, since a class that a check skipped would leave the set with no message.

The ABI validation of the Kotlin Gradle plugin is not the dump. Its erased JVM signatures miss nullability, type
arguments and type aliases, and it requires a klib dump with filter rules of its own.

### 3.2 The coverage check

The coverage check computes what its consumers, the projects of the integration, reference in its providers, the
published modules, and applies two rules:

- **Coverage.** A referenced member is covered when it, or its declaring type, carries the annotation; for a member of
  a companion object, the companion's outer type counts, and so does the companion when it carries the annotation
  itself. A referenced type is covered when it carries the annotation, or one of its members does, or its companion
  object does.
- **No dead annotation.** An annotated member that nothing in the integration references fails. An annotated type
  fails when the integration references neither it nor any member of it.

It also fails on a reference to a class of a provider that its caller marks as not published, and on a reference to a
class of the package `xdl` that no provider holds.

**What the tool takes.** `analyzeCoverage` takes three arguments and returns the report and the failure message:

- the consumers, a list of maps, one for each source set of a consumer, with the keys `name`, the name of the consumer,
  `sourceSet`, the name of the source set, `classes`, its class directories, and `sources`, its source directories,
  the last two as lists of `java.io.File`. A source set named `main` is main code, and any other test code;
- the providers, a list of maps, one for each module, with the keys `module`, its name, `published`, a
  `java.lang.Boolean` that says whether it is published, and `jars`, a list of its jars or class directories;
- the closing line of the failure message, which says what to do once the annotations change.

Its result has `getReport()`, the text of the report, and `getFailureMessage()`, the failure message, null when the
check passes. A map that lacks a key, or holds a value of another type at it, fails the call with an
`IllegalArgumentException` that names the key. Which projects and source sets are the consumers, which jars are the
providers, and where the report goes are the caller's.

**The references** are read from the bytecode of the consumers: supertypes, signatures, descriptors, annotations, the
instructions of each method body (calls, field accesses, `new`, casts, class literals, method handles, `invokedynamic`
with the SAM of a lambda converted to a provider interface, exception handlers), local variables, the methods that
override a provider method, the type aliases of the consumers' Kotlin signatures, and the `$i$f$` markers of an
inlined provider function. Each JVM member folds into its Kotlin declaration: the getter, the setter, the field and the
`$annotations` method of a property, the `$default` bridge of a function and the synthetic constructor of default
values, each into the overload whose parameters it carries, the static twin of a companion member, the
`DefaultImpls` method of an interface, the mangled name of a value class member, and the synthesized members of a data,
enum or value class, which fold into the type. Each referenced member also references its declaring type. A source
pass adds what bytecode cannot show: a `const val`, a type alias or an inline function of a provider whose name is in a
consumer source together with an import of it, of its owner, of its package, the same package, or its qualified name.
The pass reads a source with its comments taken out, and its string literals kept.

**The failure message** is the maintenance interface, since the set is not kept by hand. For each uncovered reference
it names the declaration, its module, its source file and, where the class file has one, its line, and one consumer
that references it, a class, or a source file where only the source pass found the reference. For each dead annotation it names the declaration and its file. For each class of a module
that is not published it names the module and one consumer. It ends with the closing line that the caller passes.

**The report**, which the caller writes to a file of its own, holds the whole computed set, one row per
referenced declaration: the provider module, the declaring type, the kind, the declaration, the kind of a type, the
visibility, `main` or `test-only`, whether a strong reference exists, which is any reference but the descriptor of a
referenced member and a nesting entry, the consumer projects, the number of consumer files that hold a strong
reference, the kinds of reference, whether it is annotated and covered, its source file
and line, one consumer, for a type the number of its public members and of its referenced members and its provider
supertypes, and the key of the declaration.

In `:xdl-stable-contract`, `StableContractIndex.kt` folds the provider classes, `StableContractReferences.kt` scans
the consumers, and `StableContractCoverage.kt` applies the rules and writes the message and the report. Nothing there
names a project or a path of the integration.

### 3.3 The tests of the tool

`./gradlew :xdl-stable-contract:test`, which `./gradlew test` runs, runs `StableContractDumpSpec` and
`StableContractCoverageSpec` on small compiled fixtures, the source sets `contract*` of the module: a provider, which
takes `:xdl-annotations` compile-only as a published module does, a changed copy of one of its files, a module that is
not published, and a consumer with a test source set. They also run the pure functions of the tool on texts, and the
class reader on a class written for the test. `StableContractFilesSpec` pins the reflective shape of the two entry
points, and calls them as a reflective caller does.

`./gradlew :buildSrc:test` runs `StableContractDumpCheckSpec`, on the lines that the failure of `checkStableContract`
names when a rendered dump differs from the checked-in one. `./gradlew test` does not run it, since Gradle runs the
tests of `buildSrc` only when a task of `buildSrc` is named.

## 4. The grain of the first set

The first set was computed by the check of §3.2 on the tree before any annotation: 559 referenced declarations, 187
types and 372 members, 132 of them referenced only from test code. Its annotations were written by a script from the
report, with this policy, applied in order to each referenced type:

1. annotate the type when the integration extends or implements it, a lambda converted to it included, or when it is
   a sealed type or an enum class; then annotate each referenced subtype of an annotated sealed type too;
2. annotate the type when the integration references it and no member of it;
3. annotate the type when the integration references at least half of its public and protected members;
4. otherwise, annotate each referenced member.

A declaration at the top level of a file, a type alias included, takes its own annotation. That first set was 250
annotations, 147 on types and 103 on members, in 54 files of 13 modules. `@StableContract` is on a line of its own
directly above the declaration, after any KDoc and before the other annotations and the modifiers, except where a declaration cannot
take a line of its own: a property of a primary constructor whose parameters are on one line takes it before `val`,
and a primary constructor takes it as `@StableContract constructor` in the header of its class.

A new annotation follows the same policy, so that the grain stays the same across the modules.

## 5. Changing an annotated declaration

An annotated declaration, or a member of an annotated type, changes only with a matching change planned on the Gradle
side: the change that gradle/gradle needs at its next version of XDL, written down before the XDL change merges.

1. Plan the Gradle side of the change.
2. Make the change, and run `./gradlew updateStableContract`.
3. Commit the dump with the change. The diff of `api/stable-contract.api` is what a reviewer sees of the contract;
   `checkStableContract` fails until the dump is written again.

A change to the body of an annotated declaration that keeps its signature leaves the dump unchanged, and is still a
change of the contract when it changes what the integration observes.

## 6. How the set grows and shrinks

The set follows the references of the integration, through the failure message of §3.2:

- a new reference from the integration fails until the declaration, or its declaring type by the policy of §4, carries
  the annotation; then `./gradlew updateStableContract` writes the dumps again;
- a reference that the integration drops leaves an annotation dead, which fails until the annotation is removed and the
  dumps are written again.

## 7. What the checks can miss

- **Inlined code.** The body of a provider inline function is copied into the consumer. The check sees the call of the
  inline function only through its `$i$f$` marker in the consumer's bytecode and through the source pass, and it sees
  the declarations that the inlined body calls as references of the consumer.
- **Names in the source pass.** The pass matches a name with an import or a package, not a resolved symbol. A name that
  collides with another declaration in the same file counts, and so does the name on its import line alone, so an
  unused import keeps an annotation alive. A use through a scope function whose owner is written with its qualified
  name and not imported, such as `with(pkg.Owner)`, does not count.
- **Strings and reflection.** A class or a member named in a string, by `Class.forName`, in a `META-INF/services` file
  or by Kotlin reflection, is no reference in the bytecode. The source pass keeps the string literals, so the name of
  a `const val`, a type alias or an inline function inside one counts, with the import or the package that the pass
  requires.
- **JVM-only facts.** The dump renders Kotlin signatures. `@JvmName`, `@JvmStatic`, `@JvmOverloads`, `@JvmField` and the
  name of a file facade are not in it, and a Java consumer depends on them.
- **Behaviour.** The dump fixes signatures, not what a declaration does (§2.4).
- **The JS target.** Only the JVM classes are read. The klib of the JS target, which the integration does not use, is
  not dumped.
- **A module that the caller does not pass.** The providers are the jars that the caller of `analyzeCoverage` passes.
  A published module whose jar is not among them is not read, and the check fails only if a consumer references a
  class of the package `xdl` in it.

## 8. The checks across the two repositories

This repository keeps the dump, `checkStableContract` and `updateStableContract`, and publishes the tool of both checks.
It runs no coverage check. Two coverage checks over two sets of consumers cannot hold one set of annotations, and the
consumers are the projects of the integration in gradle/gradle, so the coverage check is gradle/gradle's.

The tool serves a caller in another build. The caller loads the jars of `org.gradle.xdl:xdl-stable-contract` and of its
dependencies in a class loader whose parent is the platform class loader, as the dump tasks do (§3.1), and calls
`analyzeCoverage` reflectively with the arguments of §3.2. A caller that loads the tool under a class loader that
already holds `kotlin.*`, as that of a Gradle worker with classloader isolation does, gives the tool the
`kotlin-metadata-jvm` reader and the standard library of that class loader in place of its own. With the consumers of
gradle/gradle, its projects of the integration, and its providers, the `org.gradle.xdl` jars that it resolves from a
repository or builds from a checkout of this repository that it includes, the rule on modules that are not published has nothing to check, and the rule on dead annotations sees only
the modules that it passes.

An annotation follows what gradle/gradle references. It is written or removed in this repository, from the message of
gradle/gradle's check, with the dumps written again, and reaches gradle/gradle with a release of XDL and a change of the
pinned version (§5).
