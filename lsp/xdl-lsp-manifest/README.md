# xdl-lsp-manifest

The library of the disk format between the sync of a Gradle build and the language server. It
holds the model of a universe and its JSON encoding, the writers of the universe files and of the
manifest, and their reader. This README is for a maintainer of the module and of the modules that
write and read the format. The format is specified for a reader outside the code in
[`docs/specs/multiverse-manifest.md`](../../docs/specs/multiverse-manifest.md).

Production dependencies: `:xdl-json`, the JSON codec, and nothing else but the compile-only
`:xdl-annotations` of the `xdl.published-library` convention. Why the module depends on no module of
the Gradle integration, and why `:xdl-json` is an `implementation` dependency, are the two `Deliberate:`
comments in `build.gradle.kts`. The module is published as `org.gradle.xdl:xdl-lsp-manifest`, by the
`xdl.published-library` convention, and gradle/gradle takes it as a library of `xdl-sync` and of the
server in the `tools/` directory of its distribution.

## Role in the build

The format is written and read in three processes, and the module runs in each:

- in the Gradle daemon of the synced build, where the build action of gradle/gradle's `xdl-sync`
  writes the universe files. The daemon loads the action, with this module and `:xdl-json`, from the
  classpath of `xdl-gradle-sync` (`platforms/dsl/docs/xdl/xdl-gradle-sync.md` §2);
- in `xdl-gradle-sync`, whose `sync` command writes the manifest, and whose `show` and `gc` commands
  read the format back;
- in the language server, `:xdl-lsp`, which reads the format.

Other modules also take the hash and the layout of the format from the module.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/main/kotlin/xdl/lsp/manifest/`. The spec states the format and points at these declarations
for the rules they enforce. It also names each place where the code does not meet the format today.

| Fact | Home |
|---|---|
| The layout, the manifest, the content address, the universe document, the byte determinism, the version policy and the decode policy | `docs/specs/multiverse-manifest.md` §1 to §7 |
| Why the module depends on no module of the Gradle integration, and why `:xdl-json` is `implementation` and not `api` | `build.gradle.kts` |
| The version of the format | `FORMAT_VERSION` in `Vocabulary.kt` |
| The universe kinds, selector kinds, roles, member kinds and layers, the bootstrap owner and the two script names | `Vocabulary.kt` |
| What each field of the model holds | `docs/specs/multiverse-manifest.md` §4.1 to §4.4, which the field docs in `Universe.kt` point at |
| The keys of the JSON, shared by the writer and the reader | `UniverseKeys` and its siblings in `UniverseKeys.kt` |
| The write of the universe files, their order, and the length of an address | `UniverseFiles` and `CONTENT_ADDRESS_LENGTH` in `UniverseFiles.kt` |
| The names under `.gradle/xdl/`, the places outside the module that spell some of them, and the versions of the manifests | `ManifestLayout`, with the `TODO`s at `versionOf` and `nextVersion` |
| The write of a manifest, and when a sync writes one | `ManifestWriter` |
| The version gate, the fields the decode requires, and the values it drops with no warning | `MultiverseRead`, with its `TODO`s |
| The check of the plugin id of a `pluginDefaults` entry | `PLUGIN_ID` in `MultiverseRead.kt` |
| The confinement of a path to the build directory, and the paths of a valid build it refuses | `PathContainment` |
| The hash | `sha256Hex` in `Hashing.kt` |

## Build and test

`./gradlew :xdl-lsp-manifest:test` runs the tests, in `src/test/kotlin/xdl/lsp/manifest/`:
`UniverseFileFormatSpec`, against the goldens in `src/test/resources/universe-golden/`,
`UniverseRoundTripSpec`, `MultiverseReadSpec` and `PathContainmentSpec`. What each checks is in its
doc comment. The goldens are edited by hand; no flag writes them again. A failure of
`UniverseFileFormatSpec` is a change of the format, and the spec's §6 says what goes with it. The
tests in other modules that read the output of a real sync are named in the spec's §8.
