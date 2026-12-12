# conventions

The module of the rules that layers built apart must compute identically. What a convention is,
the layers that compute one, the admission test, the non-members that calibrate it and how the
module grows are `docs/specs/conventions-charter.md`.

Production dependencies: none but the compile-only `:xdl-annotations` of the `xdl.published-library`
convention; the reason is the `Deliberate:` in `build.gradle.kts`, which points at
`conventions-charter.md` §2.

## Members

| Declaration | Spec |
|---|---|
| `JavaNames.javaName`, with `isLegalPackageSegment` beside it | `conventions-charter.md` §3.1 |
| `JavaNames.classRefProblem` | `conventions-charter.md` §3.2 |
| `UnionBranchLabels.LIST` and `UnionBranchLabels.MAP` | `conventions-charter.md` §3.3 |

A member's rule, and the reasons for its shape, are in its doc comment in
`src/commonMain/kotlin/xdl/conventions/`.

## Build and test

`./gradlew :xdl-conventions:test` runs the tests; `test` is the alias the multiplatform convention
registers for `jvmTest`. The module has a `jvm` and a `js` target compiled from the same
`commonMain` sources, and its tests are JVM-only, as in every multiplatform module of the build.
Each member has a law test: `JavaNamesSpec` and `JavaClassNamesSpec` (two classes in
`src/jvmTest/kotlin/xdl/conventions/JavaNamesSpec.kt`) and `UnionBranchLabelsSpec`. The laws they
check are stated in their doc comments.
