# xdl-annotations

The annotation `xdl.annotations.StableContract`, the mark of a declaration of a published module that is consumed by
the Gradle integration of gradle/gradle. This README is for a maintainer of the module.

## Where the facts are

| Fact | Home |
|---|---|
| Why the annotation exists, what it means on a type and on a member, and how a marked declaration is changed | `docs/specs/stable-contract.md` §1, §2 and §5, cited by the doc comment of `StableContract` |
| Its retention, its targets, and where it is found in the class files of a published jar | `StableContract`, and `docs/specs/stable-contract.md` §2.1 |
| The two checks by which the marked set is held to the code | `docs/specs/stable-contract.md` §3 |
| Why the module is multiplatform | the `Deliberate:` of `build.gradle.kts` |
| Why the module is not published, and how it is taken by each published module | the comment above the dependencies on `:xdl-annotations` in `buildSrc/src/main/kotlin/xdl.published-library.gradle.kts` |
