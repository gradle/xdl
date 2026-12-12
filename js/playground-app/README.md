# playground-app

The editor app of the playground, written in Kotlin/JS: a page that edits a schema and a
configuration, with highlighting, completion and snippets, diagnostics, formatting, the effective
view and the Visual pane of the visual editor. It calls the typed facade of
`:playground` as plain Kotlin, with no JSON in between. The module also holds a small JDK server
that serves the built page. This README is for a maintainer of the module.

Production dependencies: `:playground` and `:xdl-editor-presentation`, both `implementation`. What
the module takes from each is in the comments of `build.gradle.kts`. The module has a `jvm` and a
`js` target: `commonMain` holds the logic that uses no DOM, `jsMain` the DOM wiring and the page
`index.html`, and `jvmMain` the server. The module is not published. Its production bundle and
the source map are shared as the variant `playgroundAppBundleFilesElements`, and published as a zip
by `:xdl-playground-app-bundle`.

## Where the facts are

Each declaration's role and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/playground/app/` and `src/jsMain/kotlin/xdl/playground/app/`, and the role
of a file, where no declaration states it, in its file comment. A rule that a spec states is cited there by its section.

| Fact | Home |
|---|---|
| The two pages that run the app, the elements each gives it, and the classes it renders with | `App` and `PageDom` in `Main.kt` |
| The entry points of the bundle, and why it has no `main` | `initApp` and `initSite`, and the file comment of `Entry.kt` |
| The texts and the layout that a page opens with, and `window.xdlPlaygroundPreset` | `PagePreset`, `openingPanes` and `pageLayout` in `PagePreset.kt`, and `pagePreset` in `Entry.kt` |
| The name of the bundle and of its browser global, and how the bundle loads | the comment at `bundleName` in `build.gradle.kts`, and `umdJsBundle` in `buildSrc` |
| The sample pair that the app's own page opens with | `Samples.kt` |
| Validation, completion, snippet sessions, formatting and the effective view of a page | the regions of `App` in `Main.kt` |
| Which items the completion popup shows, in which order, and what accepting one replaces | `filterAndSort`, `replaceStart` and `replaceEnd` in `EditorText.kt` |
| The snippets that the app expands, and their tab stops | `parseSnippet` and `expandSnippet` in `Snippets.kt`, and `SnippetSession` |
| How the text of a pane is highlighted and marked | `highlightSegments` and `TextMark` in `Highlight.kt` |
| How a format keeps the caret | `spliceCaret` in `EditorText.kt` |
| The Markdown of the docs, and why it is never set as HTML | `parseDocMarkdown` in `DocMarkdown.kt`, and `renderDocs` in `Main.kt` |
| The lines and the chips of the effective view | `effectiveLines` in `EffectiveChips.kt`; `docs/specs/effective-view.md` §5 |
| The Visual pane: its rows, controls, actions and keys | `VisualPane` and its regions; `docs/specs/visual-editor-ux.md`, over `docs/specs/visual-editor-model.md` and `docs/specs/visual-editor-edits.md` |
| The rules of the Visual pane that are the browser's own: its keys, its layout numbers, the line breaks of a field and the text marks | `VisualKeys`, `VisualLayout`, `LineBreaks` and `TextMarks` in `VisualTree.kt`; `docs/specs/visual-editor-ux.md` §11 |
| How a plan is written into the configuration pane, where the caret goes after it, and the question before a lossy edit | `App.applyPlan` in `Main.kt`, and `coveringReplacement`, `writtenAfter` and `confirmText` in `VisualTree.kt`; `docs/specs/visual-editor-ux.md` §2 and §7 |
| The state of the Visual pane between its edits: the new map entry, the drafts of the fields and the focus after an edit | `NewEntries`, `FieldDrafts` and `FocusRequest` in `VisualItems.kt`; `docs/specs/visual-editor-ux.md` §4 and §6 |
| The start page of an empty file | `StartPage`; `docs/specs/visual-editor-ux.md` §2 |
| Which rules the Visual pane takes from `:xdl-editor-presentation`, and where it differs from the IntelliJ plugin's Visual tab | `docs/specs/visual-editor-ux.md` §9 |
| The styles, colors and icons of the page | the regions of `src/jsMain/resources/index.html` |
| What `serve` serves, at which port, and how a change reaches the page | `main` in `src/jvmMain/kotlin/xdl/playground/app/Serve.kt` |
| Why the module has each dependency | `build.gradle.kts` |
| The places where the code does not do what it should | the `TODO`s at `parseSnippet` in `Snippets.kt`, and at `unionControl` and `newEntryRow` in `VisualPane`; `docs/specs/visual-editor-ux.md` §4 |

## Build, serve and test

```bash
./gradlew :playground-app:appDist   # build the page into build/app
./gradlew :playground-app:serve     # build it and serve it at http://localhost:8080/
./gradlew :playground-app:serve -Pport=8081
./gradlew :playground-app:test      # the tests
```

`appDist` builds the production bundle, `xdl-playground-app.js` with its source map, and puts it
next to `index.html` in `build/app`. `serve` runs the server of `Serve.kt` over that directory, at
the port of the Gradle property `port`. After a change, run `appDist` again from another terminal,
with `serve` still running, and reload the page. The build needs no Node.

`test` is the alias that the multiplatform convention registers for `jvmTest`. The tests are
JVM-only, as in every multiplatform module of the build, and run the logic of `commonMain`, but for
`BundleArchiveSpec`, by which the zip of `:xdl-playground-app-bundle` is checked. For it, the
production bundle is linked and zipped before the tests run. What each test class checks is in its
doc comment, in `src/jvmTest/kotlin/xdl/playground/app/`.
`./gradlew :playground-app:compileKotlinJs` compiles the JS target, and no test runs it. No test
drives the DOM wiring of `jsMain`.
