# json

The JSON codec of the repository, `xdl.json.Json`: a value, its reader `parse` and its writer
`render`. What the modules that depend on it use it for, and the two designs it carries, the byte
determinism of `render` and the two number types `Num` and `Real`, are in the doc comment of `Json`
in `src/commonMain/kotlin/xdl/json/Json.kt`.

Production dependencies: none but the compile-only `:xdl-annotations` of the `xdl.published-library`
convention; the reason is the `Deliberate:` in `build.gradle.kts`. The module is published as
`org.gradle.xdl:xdl-json`, by the `xdl.published-library` convention.

The public surface is `Json` and `JsonParseException`; every other declaration of the file is
private.

## Where the facts are

| Fact | Home |
|---|---|
| What the modules that depend on it use it for, the byte determinism of `render`, the two number types and the strictness of the accessors | the doc comment of `Json` |
| The order of an object's entries and the reading of a duplicate key | `Json.Obj` |
| The grammar `parse` accepts, with no extension, and its failure contract | `Json.parse`; for the offset in the message, `JsonParseException` |
| The nesting limit | `MAX_DEPTH` |
| The text of a `Real`, whole-valued or not | `formatReal` |
| The escaping of a string and the control-character boundary | `escape` and `isControl` |
| The whitespace accepted between tokens | `JsonParser.skipWs` |
| The content addressing of the universe files on the bytes of `render` | `docs/specs/multiverse-manifest.md` §3 and §5 |

A change to the bytes of `render` changes every stored content address of the universe files
(`multiverse-manifest.md` §3). A difference between the JVM and Kotlin/JS in those bytes fails the
playground's comparison of its golden cases (`js/playground/golden/diff-all.sh`). `JsonSpec` pins the
bytes as literal text, so that such a change fails in this module first.

## Build and test

`./gradlew :xdl-json:test` runs the tests; `test` is the alias the multiplatform convention registers
for `jvmTest`. The module has a `jvm` and a `js` target compiled from the same `commonMain`
sources, and its tests are JVM-only, as in every multiplatform module of the build. `JsonSpec` is
the contract by example and `JsonRoundTripSpec` the two laws over generated values; what each
checks is in its doc comment, in `src/jvmTest/kotlin/xdl/json/`.
