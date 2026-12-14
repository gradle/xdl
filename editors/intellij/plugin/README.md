# XDL IntelliJ plugin: the build

This directory builds the XDL plugin for IntelliJ IDEA, whose user documentation is
`../README.md`. The plugin starts the `xdl-lsp` language server of the project's Gradle
distribution, or the one that it bundles with the server extension of the visual editor (spec
§4.2). It depends on LSP4IJ, and registers the file mappings, the initialization options and the
actions of the server, with editor features of its own. Its design is `docs/specs/intellij-lsp4ij-plugin.md`,
and the design of its Visual tab is `docs/specs/visual-editor-ux.md`.

The build is standalone, with a `settings.gradle.kts` of its own, and the repository's root build
does not include it. The reason is the `Deliberate:` of `settings.gradle.kts`, and the alternatives
are in the spec, §4.1. The build includes the root build, from which it takes the server, its
extension and the two modules of the visual editor, each by a substitution in
`settings.gradle.kts`. It names no project of the Gradle integration.

## Requirements

- JDK 25 and JDK 17, installed. The plugin compiles for Java 25, the Java of IntelliJ IDEA 2026.2,
  and the included root build for Java 17. Neither build downloads a toolchain (spec §6,
  "Toolchain").
- The first build downloads IntelliJ IDEA 2026.2.3 and LSP4IJ 0.21.0 into the Gradle cache, about
  1 GB. The versions are in `gradle/libs.versions.toml`, which belongs to this build alone.

## Tasks

Run the tasks from the repository root, with `-p`:

```sh
./gradlew -p editors/intellij/plugin buildPlugin   # build/distributions/xdl-intellij-<version>.zip
./gradlew -p editors/intellij/plugin test          # the plugin's tests, in a headless IDE and plain JUnit
./gradlew -p editors/intellij/plugin runIde        # a sandbox IntelliJ IDEA 2026.2 with the plugin and LSP4IJ
./gradlew -p editors/intellij/plugin verifyPlugin  # binary compatibility with the recommended IDEs (slow, downloads IDEs)
```

`check` does not run `verifyPlugin`, for the reason of the `Deliberate:` at `pluginVerification` in
`build.gradle.kts`.

Two properties change `runIde`:

- `-PxdlRunIdeProject=<dir>` opens the project at `<dir>` in the sandbox IDE. A relative `<dir>` is
  read from `editors/intellij/plugin`, not from the repository root. The property can also be set in
  `~/.gradle/gradle.properties`.
- `-PxdlTiming` turns on the timing trace of the Visual tab (`docs/specs/visual-editor-ux.md` §12).

`captureScreenshots` takes the screenshots of a release. It starts a sandbox IDE on a project, and writes
`text-editor.png` and `visual-editor.png`, each a picture of the IDE window alone, to `build/screenshots`:

```sh
./gradlew -p editors/intellij/plugin captureScreenshots \
    -PxdlScreenshotsProject=<dir> -PxdlScreenshotsFile=<path of an .xdl file under the project>
```

On macOS, it also writes each picture with the shadow of the window, as `<name>-shadow.png`. The other properties
of the task, such as the size of the window and the zoom of the IDE, are at the task in `build.gradle.kts`. The
workflow `intellij-plugin-screenshots.yml` runs the task on a macOS runner.

## What the build makes

The zip installs as the plugin directory `xdl-intellij`:

- `lib/` holds the plugin's jar and its dependencies, the two modules of the visual editor
  (`:xdl-editor-model` and `:xdl-editor-presentation`) with the `:xdl-json` module that the model
  depends on. The platform provides the Kotlin stdlib,
  Compose and Jewel, and the plugin ships none of them.
- `lib/server/` holds the bundled server: the `lib` of the install image of `:xdl-lsp`, and the
  jars of the server extension `:xdl-lsp-editor`, which the regular `xdl-lsp` package leaves out. It
  holds no server extension of the Gradle integration, which a Gradle distribution with XDL support
  carries in its own server. Why the server is under `lib/server/` and not `lib/` is spec §4.2.

The version of the plugin is `xdlIntellijPluginVersion` in `gradle.properties`, whose comment says
when it changes. The plugin is self-published on GitHub releases, with no Marketplace listing and
no signing (spec §1). Its changes are in `../CHANGELOG.md`.

CI builds and tests the plugin in the `intellij-plugin` job of `.github/workflows/test.yml`, and
uploads the zip as the workflow artifact `xdl-intellij-plugin`. The workflow
`.github/workflows/release-intellij-plugin.yml` builds the zip of a release and attaches it to a
draft release, by the procedure of `contributing/releasing-editors.md`.

## Layout

| Path under `src/` | What it holds |
|---|---|
| `main/java/org/xdl/ide/` | The wiring of LSP4IJ: `XdlLanguageServerFactory`, `XdlServerConnectionProvider` with the discovery of the server (`XdlServerDiscovery`, `GradleToolsQuery` and the extension point `LinkedGradleBuilds`), `XdlSettingsContributor`, the client features `XdlClientFeatures`, `XdlCompletionFeature` and `XdlFormattingFeature` with `LineWidth`, the gates of the features that the server announces (`XdlServerFeatures` and `XdlServerState`), and `XdlLanguageClient` |
| `main/java/org/xdl/ide/gradle/` | The Gradle homes of the linked builds, from the Gradle plugin of the IDE |
| `main/java/org/xdl/ide/actions/` | The two actions that run a command of the server |
| `main/kotlin/org/xdl/ide/` | The line comments, the symbol literals and their completion popup, and the file types |
| `main/kotlin/org/xdl/ide/classref/` | The classes of a `ClassRef` slot, with the lookup of the Java plugin in `java/` |
| `main/kotlin/org/xdl/ide/visual/` | The Visual tab of an `.xdl` file, from `XdlVisualEditorProvider` |
| `main/resources/META-INF/` | `plugin.xml`, `xdl-java.xml`, which registers what uses the Java plugin, and `xdl-gradle.xml`, which registers what uses the Gradle plugin |
| `main/resources/messages/` | `XdlBundle.properties`, the texts of the advanced setting |
| `main/resources/icons/xdl/` | The icons of the file types (`files/`) and of the Visual tab (`visual/`) |
| `screenshots/` | The helper plugin of `captureScreenshots`, which only the sandbox of that task loads: `ScreenshotRun` drives the IDE, and `WindowCapture` takes the pictures |
| `test/java/org/xdl/ide/` | `XdlPluginRegistrationTest`, in a headless IDE, `XdlSettingsContributorTest`, `XdlServerDiscoveryTest`, over shell scripts in place of `gradlew`, and `XdlServerFeaturesTest` |
| `test/kotlin/org/xdl/ide/` | The tests of the Kotlin sources, in the same packages |

Each declaration's role, and the reasons for its shape, are in its doc comment.
