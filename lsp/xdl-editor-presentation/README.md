# xdl-editor-presentation

The presentation rules of the visual editor over the editor model, as pure functions free of any
platform. They compute which rows of a model show and in which order, what each row shows besides
its control, which operations it offers, the control that edits a value and the `.xdl` literal that
the control writes, what a text field takes and how its draft is kept, where Go to Declaration
starts, the width of the name column, and the keys of the tree. A client of the visual editor lays
out the rows and draws the controls, and takes these decisions from the module, so that the clients
can share one implementation of them. Which client reads which part is
[`docs/specs/visual-editor-ux.md`](../../docs/specs/visual-editor-ux.md) §9. This README is for a
maintainer of the module. The rules are specified in that spec, over the model of
[`docs/specs/visual-editor-model.md`](../../docs/specs/visual-editor-model.md) and the edits of
[`docs/specs/visual-editor-edits.md`](../../docs/specs/visual-editor-edits.md).

Production dependencies: `:xdl-editor-model`, as an `api` dependency, for the reason the comment in
`build.gradle.kts` gives, and nothing else but the compile-only `:xdl-annotations` of the
`xdl.published-library` convention. The module has a `jvm` and a `js` target compiled from the same
`commonMain` sources. The module is published as `org.gradle.xdl:xdl-editor-presentation`, by the
`xdl.published-library` convention.

## Where the facts are

Each declaration's role, its interactions and the reasons for its shape are in its doc comment, in
`src/commonMain/kotlin/xdl/editor/presentation/`. A rule that a spec states is cited there by its
section.

| Fact | Home |
|---|---|
| The rows of a model: their order, the add slots, the identity of a row, the filters and speed search, and the keys of the tree | `ModelRows`, its regions "Rows", "Filters and search" and "Tree keys"; `docs/specs/visual-editor-ux.md` §3, §3a and §4 |
| What a row shows: its title and code name, its icons, its source column, its value, a rule's target, its docs line and tooltip, its warnings and its errors | `ModelRows`, its regions "Titles and names", "Icons", "Source column", "Values and styles", "Rule heads", "Docs and tooltip", "Warnings" and "Errors"; `docs/specs/visual-editor-ux.md` §1, §4 and §5 |
| The rows that are read-only, and the note of each | `ModelRows`, its region "Read-only rows"; `docs/specs/visual-editor-ux.md` §4 and §5, and `docs/specs/visual-editor-model.md` §10 and §13 |
| The rows that flash after a refresh, and the row of a caret | `ModelRows.changedIds` and `ModelRows.nodeAt`; `docs/specs/visual-editor-ux.md` §2 |
| The width of the name column, and the compact layout | `ModelRows`, its region "Name cells", and `NameColumn`; `docs/specs/visual-editor-ux.md` §11 |
| The operations that a row offers, and what Delete and Enter do | `NodeEdits`, its regions "Actions" and "Map keys"; `docs/specs/visual-editor-ux.md` §3a and §6, and `docs/specs/visual-editor-edits.md` §7 and §8 |
| The pickers of a preset and of a union branch, and the checkbox of an extension | `NodeEdits`, its regions "Pickers" and "Activation and detach"; `docs/specs/visual-editor-ux.md` §5 |
| The control that edits a value, the range hint of a number, and the literal that a control writes | `NodeEdits`, its regions "Containers", "Value controls", "Numbers" and "Literals"; `docs/specs/visual-editor-ux.md` §5, and `docs/specs/visual-editor-edits.md` §2 |
| The phases of a text field's draft, and their transitions | `FieldPhase` and `FieldState`; `docs/specs/visual-editor-ux.md` §4 |
| The characters that a text field takes | `FieldInputKind` and `FieldInput`; `docs/specs/visual-editor-ux.md` §4 |
| The keys of the drafts, and how they follow their nodes | `FieldKeys`; `docs/specs/visual-editor-ux.md` §4 |
| Where Go to Declaration starts from a row | `NodeNavigation`; `docs/specs/visual-editor-ux.md` §3a |
| Which client reads which part of the module | `docs/specs/visual-editor-ux.md` §9 |
| Why the module depends on `:xdl-editor-model` as `api` | `build.gradle.kts` |
| The places where the code does not meet the rules | the `TODO`s at `ModelRows.changedIds`, `ModelRows.filtered` and `FieldKeys.translate`; `docs/specs/visual-editor-ux.md` §2 and §4 |
| The questions open for the team: the fix of a conflict warning, the leaves of an inherited record entry, and the rename of an entry that overrides an inherited one | `docs/specs/visual-editor-ux.md` §4 and §5, and `docs/specs/visual-editor-edits.md` §6.2 and §7.5 |

## Build and test

`./gradlew :xdl-editor-presentation:test` runs the tests; `test` is the alias that the
multiplatform convention registers for `jvmTest`. The tests are JVM-only, as in every multiplatform
module of the build. What each test class checks is in its doc comment, in
`src/jvmTest/kotlin/xdl/editor/presentation/`. `./gradlew :xdl-editor-presentation:compileKotlinJs`
compiles the JS target, and no test runs it.
