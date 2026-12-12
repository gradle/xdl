# The multiverse manifest: the disk format between the sync and the language server

Status: normative, implemented.

This document specifies the files that the sync of a Gradle build writes and the language server
reads. The producer is the Gradle integration of gradle/gradle. The build action of `xdl-sync`
writes the universe files in the Gradle daemon, and the `sync` command of `xdl-gradle-sync` writes
the manifest. The consumers are `:xdl-lsp` and the `show` and `gc` commands of `xdl-gradle-sync`.

The module `:xdl-lsp-manifest` implements the format. It depends on `:xdl-json` only, and is published as
`org.gradle.xdl:xdl-lsp-manifest`. This document states the
format for a reader outside the code, with the reasons for its shape. For a rule the module
enforces, it states the rule and names the declaration that holds its details. Where the code does
not meet a rule today, the rule's section says so and points at the place in the code.

The language server owns the format, and the Gradle integration is its first producer. The reader
depends on the bytes and not on their producer, so the files of another tool would be read the same
way. The vocabulary names Gradle's concepts, such as build paths and the `settings.gradle.xdl` and
`build.gradle.xdl` scripts, and the reader's warnings name `xdl-gradle-sync`.

The architecture of the sync and the behaviour of its command line are in
`platforms/dsl/docs/xdl/xdl-gradle-sync.md`. This document covers the format only.

## 0. Ownership map

| Concern | Declaration in `:xdl-lsp-manifest` |
|---|---|
| The vocabulary and the single `FORMAT_VERSION` | `Vocabulary.kt` |
| The model | `Universe`, `Selector`, `Member` and `PluginDefault` (`Universe.kt`) |
| The keys of the universe JSON, shared by the writer and the reader | `UniverseKeys.kt` (internal) |
| The JSON codec | not in this module: `xdl.json.Json` in `:xdl-json`, an `implementation` dependency for the reason the module's `build.gradle.kts` gives |
| The content address | `sha256Hex` (`Hashing.kt`) and `CONTENT_ADDRESS_LENGTH` (`UniverseFiles.kt`) |
| The write of the universe files | `UniverseFiles` |
| The names of the directories and files, and the manifest versions | `ManifestLayout` |
| The write of a manifest | `ManifestWriter` |
| The read of the manifest and the universe files, with the version gate and the decode | `MultiverseRead`, which returns a `Multiverse` |
| The confinement of a path read from a universe file | `PathContainment` |

`MultiverseRead` is the only reader of the manifests and the universe files. `:xdl-lsp`'s
`MultiverseLoader` maps the decoded `Universe`s onto its routing model and reads no JSON. The `show`
and `gc` commands render and prune the decoded values. The code does not meet this today, since
`Gc.run` in `xdl-sync` reads the lines of the kept manifests itself.

## 1. Disk layout

The files are under the `.gradle/xdl/` directory of the root build:

```
<build-dir>/.gradle/xdl/
  universes/<address>.json       one universe per file, named by its content address (§3)
  lsp/multiverse-v<N>.manifest   one generation: content addresses, one per line (§2)
  bootstrap/<file>               a bootstrap schema, written to disk
  derived/<file>                 a schema or a descriptor of a binary jar, written to disk
```

`<build-dir>` is the directory of the root build. The universes of every build the producer models
are written under it: the root build, its included builds and its `buildSrc`. The code does not meet
this today when the `sync` command is given a directory below the root build's, such as a
subproject's. Gradle runs the root build, and the build action writes the universe files under the
root build's directory. The command writes the manifest under the directory it is given, and looks
for the universe files there. Under isolated projects, the retry for the missing files then fails
the sync (§2). Otherwise, the manifest lists files that a reader of that directory does not find.
The `TODO` in the doc comment of `performSync` in `xdl-sync` states the work.

`ManifestLayout` holds every name of the format in this tree: the directories, the
`materializedDirs` that `gc` prunes, and the manifest name of §2. A directory added to
`materializedDirs` is pruned by `gc` with no change to `gc`. With the names in one place, a
directory is renamed with one edit. The code does not meet this today. Some of the names are also
spelled in `XdlLanguageServer`, `Coordinator` and `ScratchArea` (`:xdl-lsp`), and in `Sync.kt`
and `Gc.kt` (`xdl-sync`).

The language server keeps scratch directories of its own under `lsp/`, such as
`lsp/plugin-defaults/` (`ScratchArea` in `:xdl-lsp`). They are not part of the format.

`bootstrap/` and `derived/` exist because a member always reaches a consumer as a path, which the
consumer can open, hover and navigate. The producer writes the text of a text-carried member to one
of them before it builds the `Member` (`MultiverseAssembler.Materializer`, in the daemon). The file
name is the `documentName` with each `/` and `!` replaced by `_`, and it is a valid file name on
every platform. Identical text under one file name is written once in a sync. When two members of
different text map to one file name, the later one gets a hash of its content before the extension.
The code does not meet these rules today. `Materializer` hashes the `documentName` and not the text,
so a third member with the same `documentName` and other text overwrites the file of the second. On
Windows, the file of a `documentName` that holds a `:` cannot be written. Such a name arises only
when two jars of one classpath have one file name. An owner appended to the name of a schema can hold
one, as `@group:name:version` does (§4.3), and a jar path appended to the name of a descriptor holds
one. The `TODO`s at `MultiverseAssembler.assemble` in `xdl-sync` state the work.

`gc` deletes a materialized file that no decoded universe of a kept manifest references. It does not
touch a live source directory.

## 2. The manifest

- Name: `multiverse-v<N>.manifest`, where `<N>` is a positive integer with no leading zero. The name
  is written and read only through `ManifestLayout`. The code does not meet this today.
  `ManifestLayout.versionOf` reads `v0` as 0 and `v007` as 7, and an `<N>` beyond `Int`'s range
  throws `NumberFormatException` from every function that lists the manifests.
  `ManifestLayout.nextVersion` wraps past `Int.MAX_VALUE` to a negative version. The `TODO`s at the
  two functions state the work.
- `<N>` counts syncs, not shapes. It is one more than the highest existing `<N>`, or `1` when there
  is no manifest. The version of the shape is `FORMAT_VERSION`, inside each universe document (§6).
  The two numbers are unrelated.
- Content: one content address per line, in UTF-8, with a final newline and no header. A reader
  trims each line and ignores an empty one. It skips with a warning a line that is not a content
  address (§3), because a crafted line could name a file outside `universes/`
  (`MultiverseRead.entriesFrom`).
- The latest generation wins. A reader loads the manifest of the highest `<N>` and ignores the
  others. The older manifests are kept until `gc` prunes them.
- Atomicity: the manifest is written to a temporary file in the same directory, then moved into
  place with `ATOMIC_MOVE`. With the atomic move, a reader of the highest manifest never reads a
  partly written file. Where the filesystem refuses one, a plain move replaces the target
  (`ManifestWriter`).
- Ordering: the manifest is the last write of a sync, after the universe files it lists exist.
  `UniverseFiles` writes every universe file at each run of the build action, also when the file
  is there. A configuration cache hit returns the addresses of the cached run without running the
  action, so no universe file is written. When a listed file is then missing, the `sync` command has
  the action run again, so that it writes the file (`performSync` in `xdl-sync`). The code
  does not meet this today. Gradle serves a model from the configuration cache only when isolated
  projects are on. The command asks for the new run with `--no-configuration-cache`, which Gradle
  refuses in that mode. The sync then fails with exit 1 and writes no manifest. The `TODO` at the
  retry in `performSync` states the work.
- A manifest is written at every sync, also when no universe changed. A new manifest is the signal
  to a consumer that a sync has run.

## 3. Content addressing

The name of a universe file is the first 16 hex digits of the SHA-256 of its bytes, in lowercase,
then `.json`. The bytes are the UTF-8 bytes written, final newline included (`UniverseFiles`). The
consequences:

- The address is the identity. Two universes of identical bytes are one file. A consumer keys its
  state on the address. `:xdl-lsp` keys its routing contexts by it, so a sync that changes no
  universe leaves the contexts of the server as they are. For this reason `MultiverseRead` returns
  the address with each decoded universe (`Multiverse.Entry`).
- A change of any byte is a change of identity. The field order, the sort orders, the indentation
  and the conditional fields (§5) are part of the format.
- A live directory does not change the address. A universe gives its live directories as selectors,
  and only the documents the build resolved are members. So a schema added under a selector, or
  removed from it, changes no universe file and no address. `:xdl-lsp` routes the files of a
  `source` selector by its glob as they appear. It lists the directory of a `library` selector when
  it maps the manifest.

## 4. The universe document (version 9)

A universe file holds one JSON object. Its `kind` is one of two universe kinds:

- `build-scripts`, one for each build the producer can model, which routes the `*.gradle.xdl`
  scripts of the build;
- `plugin-sources`, one for each project with an `xdlCodegen` task, which `xdl-gradle-plugin`
  registers, and an existing schema directory. It holds the schemas and descriptors of the project.

```json
{
  "formatVersion": 9,
  "kind": "build-scripts",
  "build": {
    "path": ":",
    "rootDir": "/abs/root"
  },
  "project": null,
  "selectors": [
    {
      "kind": "config-scripts",
      "root": "/abs/root",
      "glob": [
        "**/*.gradle.xdl"
      ],
      "role": "config",
      "paths": [
        "/abs/root/settings.gradle.xdl",
        "/abs/root/sub/build.gradle.xdl"
      ]
    },
    {
      "kind": "config-scripts",
      "root": "/abs/root",
      "glob": [
        "build.gradle.xdl"
      ],
      "role": "defaults",
      "layer": "project"
    },
    {
      "kind": "config-scripts",
      "root": "/abs/root",
      "glob": [
        "settings.gradle.xdl"
      ],
      "role": "defaults",
      "layer": "settings"
    }
  ],
  "members": [
    {
      "documentName": "settings-bootstrap.xdls",
      "path": "/abs/root/.gradle/xdl/bootstrap/settings-bootstrap.xdls",
      "role": "library",
      "readOnly": true,
      "owner": "gradle-bootstrap"
    }
  ],
  "pluginDefaults": [
    {
      "pluginId": "com.example.base",
      "defaults": "defaults [\n  …\n]",
      "dependsOn": [
        "com.example.core"
      ]
    }
  ]
}
```

### 4.1 Top level

| Field | Emitted | Meaning |
|---|---|---|
| `formatVersion` | always, first | `FORMAT_VERSION` (§6) |
| `kind` | always | `"build-scripts"` or `"plugin-sources"` |
| `build.path` | always | the path of the build that owns the universe: `":"` for the root build, `":build-logic"` for an included one |
| `build.rootDir` | always | the root directory of that build |
| `project` | always, `null` when absent | the project path of a `plugin-sources` universe; `null` for a `build-scripts` universe |
| `selectors` | always, possibly `[]` | §4.2 |
| `members` | always, possibly `[]` | §4.3 |
| `pluginDefaults` | only when not empty | §4.4 |

### 4.2 Selectors

A selector is a rule over a live directory: the files under `root` that match `glob`, read as
`role` says. A selector gives a directory and not its files, but for the `paths` of a `config`
selector, so a schema added or removed there changes no universe file (§3).

| Field | Emitted | Meaning |
|---|---|---|
| `kind` | always | `"config-scripts"` or `"plugin-sources"`. It is the discriminator a consumer switches on first, and `role` refines it. The value `plugin-sources` is also a universe kind, but the two are separate concepts. A `plugin-sources` selector can be in a `build-scripts` universe, as a `library` selector. |
| `root` | always | the directory |
| `glob` | always, an array | the patterns of the rule under `root`. It is an array since version 6, so that one `plugin-sources` selector matches both the `*.xdls` schemas and the `<plugin-id>.xdl` descriptor. A selector with one pattern has an array of one element. The order is the producer's and is not sorted. |
| `role` | always | `config`, `source`, `library`, `defaults` or `generated` (below) |
| `owningBuildPath`, `owningProjectPath` | only when not null | for a `library` selector, the build and the project that own the schemas under `root`, whose `source` directory the producer sets as `root` (the role `library` below). `show` reads the pair. |
| `layer` | only when not null | for a `defaults` selector, `"settings"` or `"project"`. `:xdl-lsp` drops a `defaults` selector with no layer, with a warning (§7). |
| `paths` | only when not empty | for a `config` selector, the scripts of the build at the sync. They are the settings script and the build script of each project, where the file exists. The producer reads them from the project tree of the build, so the scripts of a nested build are not listed. |

The roles:

- `config`: routes build scripts and adds no schema. Its `glob` states the routing rule, for
  documentation and for `show`, and `paths` lists the scripts of the build at the sync. Both are
  kept because they answer two questions. A script created after a sync is still routed by the rule,
  but is evaluated with the other closed scripts only after the next sync. `:xdl-lsp` routes build
  scripts by the `.gradle.xdl` suffix and reads `paths` only.
- `source`: the live schema and descriptor directory of the universe's project.
- `library`: the live source directory of another project, whose schemas the universe takes as a
  dependency. Its schemas are inputs of this universe's registry, and its files are routed to the
  universe of the project that owns them. The producer sets `root` to the `source` directory of the
  plugin-sources universe of the owner. The code does not meet this today when the owner has no
  plugin-sources universe. That is the case of a project with no `xdlCodegen` task or no schema
  directory, and of a project whose model the producer could not build. `root` then stays the
  directory into which the build extracted the schemas of the project's jar. The schemas there are
  under `META-INF/xdl/`, where `glob` matches none, so the selector adds no schema. The `TODO` at
  `MultiverseAssembler.assemble` in `xdl-sync` states the work.
- `defaults`: a `config-scripts` selector that names the scripts of the build that can hold
  defaults rules, one for each layer. Its `glob` is the file name of those scripts,
  `settings.gradle.xdl` or `build.gradle.xdl`. It adds no schema and routes nothing. `:xdl-lsp`
  watches these files and reads the defaults rules from them.
- `generated`: a `plugin-sources` selector over the packed copies of the schemas and descriptors of
  a project that applies `xdl-gradle-plugin`. The producer writes one for each directory of copies:
  `<outputDir>/resources/META-INF/xdl`, where the `xdlCodegen` task packs them, and
  `<resourcesDir>/META-INF/xdl`, where `processResources` copies them in a project with a `main`
  source set. It adds no member and routes nothing. A consumer opens a copy read-only, with no
  evaluation, and offers a code lens to the source file in the project's `source` directory.
  `:xdl-lsp` does not meet this today for formatting and code actions, which edit a copy. The
  second `TODO` of `DocClass.editable` states the work.

Neither a `defaults` nor a `generated` selector adds a schema to the universe.

### 4.3 Members

A member is a document that the build resolved, given by its path. It is a bootstrap schema, or a
schema or a descriptor of a binary jar. The producer carries the text of each one and writes it to
disk before it builds the member (§1). A reader sees a path only.

| Field | Emitted | Meaning |
|---|---|---|
| `documentName` | always | the name of the document in diagnostics. A document of a jar is named `<jar>!<entry>`. When two schemas of jars have one name, `@<owner>` is appended to each (`derivedMembers` in `xdl-tooling-builders`). When two jars with descriptors have one file name, `@<jar path>` is appended to the jar name (`ClasspathSchemaLoader.descriptorDocsFromJars` in `xdl-runtime`). |
| `path` | always | the file of the document |
| `role` | always | `"source"`, a document authored in the universe and editable, or `"library"`, a document of a dependency. The producer writes `"library"` for every member. |
| `readOnly` | always | whether the document is read-only in the consumer, independently of `role`. A consumer edits no read-only document (below). |
| `owner` | always, `null` when unknown | the display name of the component that ships the document, such as `"com.example:plugin:1.0"`, or `"gradle-bootstrap"` for a bootstrap schema. It is `null` for a descriptor. |
| `buildPath`, `projectPath` | only when not null | the build and the project of the component that owns the document. No producer writes them today, and no consumer reads them. A member names them `buildPath` and `projectPath`, where a selector names the same concept `owningBuildPath` and `owningProjectPath`; both spellings are part of the format. |
| `kind` | only when not the default | `"schema"`, the default, or `"descriptor"` |
| `pluginId` | only when not null | the plugin id of a `descriptor` member |

A consumer offers no edit of a read-only member, since the document is not the user's to change.
`:xdl-lsp` refuses a rename that would rewrite one. By default, it also publishes none of the
diagnostics of a read-only member that a manifest, and not the scan of a workspace folder, brought
into its pool, since the user cannot fix them (the initialization option
`suppressReadOnlySchemaDiagnostics`). The code does not meet the first rule today for formatting
and code actions, which edit a read-only `.xdls` member. The first `TODO` of `DocClass.editable` in
`:xdl-lsp` states the work.

The file of a member can be missing when a consumer reads the universe, such as when the files that
a sync wrote have been deleted since. `:xdl-lsp` then leaves the member out of the universe, and
reports a warning of its context, which starts `schema '<uri>' declared by '<context>' is missing
on disk`. The warning shows on each build script that the context routes, and in the log. Nothing
in the manifest reports the failed read, so without the warning the universe would lack the member
with no visible cause, and show only later errors, such as an unknown root. A member deleted after
the server read it leaves the universe at the next load of the manifests, with the same warning.

Each member of a universe has a document name of its own. The name of a schema member ends in
`.xdls`, and so does the name of its file (§1). `:xdl-lsp` tells a schema from a configuration by
the extension of its file. The code does not meet these rules today. Two schemas at one entry path
of two jars of one file name, with one owner or none, keep one document name. An appended owner
follows the entry path, as in `p.jar!META-INF/xdl/s.xdls@p.jar`, so the name ends in the owner. The
`TODO`s at `derivedMembers` in `xdl-tooling-builders` state the work.

A `descriptor` member is the packed `<plugin-id>.xdl` descriptor of a plugin in a binary jar, read
from the jar. The producer gives a plugin-sources universe the descriptors of the binary jars of its
project's runtime classpath. A consumer validates the descriptor of a plugin project against the
presets of the plugins it depends on, as the plugin's build does (`docs/specs/presets-spec.md` §15).
The descriptor of a binary dependency is in no live directory of the workspace, so it reaches the
consumer as a member. A consumer must keep a descriptor member out of the inputs of its schema
registry. It is configuration text, and a schema registry would fail the universe on it. A
descriptor member requires its `pluginId`, and a reader drops one without it, with a warning (§7). A
consumer takes the plugin id from that field. The file name is the mangled `documentName` (§1).

A schema member has no `kind` field, and a reader reads an absent `kind` as `"schema"`. So the object
of a schema member is the same as before `kind` was added to the format. This keeps no address
unchanged, since a new `formatVersion` changes the first field of every universe.

### 4.4 `pluginDefaults`

The defaults of the plugins the build applies, on a `build-scripts` universe only. A universe has
one entry for each applied plugin whose carrier is annotated `@PluginDefaults`. The writer leaves the
field out when there is no entry. A `build-scripts` universe always carries a `config` selector
whose `root` is the root directory of the build (§4.2), so a consumer that writes a file for an
entry, named after its plugin id, finds the build under which to write it.

| Field | Emitted | Meaning |
|---|---|---|
| `pluginId` | always | the id of the plugin |
| `defaults` | always | the plugin's `defaults [ … ]` text, normalized, which a consumer resolves against its own registry |
| `dependsOn` | always, possibly `[]` | the ids of the plugins this plugin depends on. Its defaults have authority over theirs. |

The writer emits the three fields on every entry. A reader requires `pluginId` only, and reads an
absent `defaults` as an empty text and an absent `dependsOn` as an empty list. A reader drops with a
warning an entry whose `pluginId` is not a Gradle plugin id (`PLUGIN_ID` in `MultiverseRead.kt`). A
consumer can write a file named after the id, and an id with a `/` could name a file outside its
directory.

An entry carries the `defaults` rules of a plugin and not its `presets`. So the presets of an applied
binary plugin do not reach a consumer through this field. Whether the format should carry them, a
change of the format, is an open question.

## 5. Byte determinism

The address is a hash of the bytes, so the writer writes the same text for the same universe.
`UniverseFiles` fixes the order of the fields and of the lists. `Json.render` in `:xdl-json` fixes the
text, and `JsonSpec` in `:xdl-json` asserts its bytes.

The writer sorts every list but the `glob` of a selector, whose order is the producer's:

| List | Order |
|---|---|
| the universes, as written and as their addresses are returned | `kind`, then `build.path`, then `project` (`null` as `""`) |
| `selectors` | `kind`, then `root`, then `glob` joined with `,`, then `role` |
| the `glob` of a selector | not sorted |
| the `paths` of a selector | by path |
| `members` | by `documentName` |
| `pluginDefaults` | by `pluginId` |
| the `dependsOn` of a `pluginDefaults` entry | in string order |

A sort is stable, so elements that are equal in every sort key keep the producer's order.

The fields of an object are in the order of the tables of §4.1 to §4.4. A conditional field, when
present, is at its place in that order.

The text:

- each nesting level is indented by two spaces;
- each field and each element is on a line of its own, a field written as `"key": value`;
- an empty array is written `[]`, and an empty object `{}`;
- there is no comma after the last field or element;
- `UniverseFiles` appends one newline at the end of the document.

A string escapes `\` as `\\`, `"` as `\"`, and newline, carriage return and tab as `\n`, `\r` and
`\t`. Every other character below U+0020 is written as `\u00xx`, in lowercase hex. Every other
character is written as it is, non-ASCII included.

A path separates its names with `/` on every platform, as `File.invariantSeparatorsPath` spells it:
`build.rootDir`, the `root` and the `paths` of a selector, and the `path` of a member. A path on
Windows keeps its drive, as in `C:/work/build`. The sorts by `root` and by path then compare the
same separator on every platform; `\` would sort after the capital letters, where `/` sorts before
them. A reader on Windows also takes a path written with `\`, since `File` and `Path` read both.

The only number of the format is `formatVersion`, an integer. The codec also models a fractional
number, but the format never writes one. The reader reads the version with an accessor of integers
only, so a fractional version reads as absent and is not truncated.

## 6. Version policy

`FORMAT_VERSION` is one constant of `Vocabulary.kt`, read by the producer and by the consumers, so
no two copies of it can be raised apart. It is the first field of every universe document. It is
raised for every change of the shape that a reader of the previous version could misread. The
writer goldens are written again with it, since they are what fails when the shape changes (§8).

A reader decodes a universe only when its `formatVersion` is `FORMAT_VERSION`. It skips every other
universe with a warning: an older version, a newer one, an absent one, or one that is not an
integer. There is no decode across versions and no compatibility shim. A version mismatch is a skew
to detect, since a decode across it would read one shape as another. The gate and its warnings are
in `MultiverseRead`.

- The warning for an integer version names the side to fix. An older `xdl-gradle-sync` wrote a lower
  version, and the warning advises a new sync. For a higher version, it advises an upgrade of the
  reader.
- A version that is not an integer gives no direction. The warning says that the universe is
  malformed or older than the version field, and advises a new sync.
- A universe is skipped alone, so one file of another version leaves the rest of the manifest
  readable.

The code does not meet the exact gate today. An integer outside `Int`'s range is cut to its low 32
bits before the comparison, so `4294967305` passes as version 9. The `TODO` in
`MultiverseRead.decodeAt` states the work.

## 7. Decode policy

The reader fails at two granularities. A gap in the structure of a universe skips the universe with
a warning. A missing `kind` is a gap, and so is a selector whose `glob` is not an array. The file is
then not what it claims to be. A required field missing on one member or one `pluginDefaults` entry
drops that element with a warning, and its siblings are kept. That is a writer bug on one element,
not a change of the shape. Every other field is optional, and an absent one reads as null, as an
empty list or as its default. The doc comment of `MultiverseRead` lists the fields of the structure
and the required fields of an element.

A universe file that is missing, unreadable or not JSON is skipped with a warning too. A file that
is not JSON fails `Json.parse` in `:xdl-json` with a `JsonParseException` and no other exception; see
its doc comment. A file the producer wrote can still be corrupt or truncated on disk.

The reader checks the shape of the format, not its meaning. A requirement of a role is checked by
the consumer. For example, a `defaults` selector with no `layer` decodes, and `:xdl-lsp`'s
`MultiverseLoader` drops it with a warning and keeps the rest of the universe.

Nothing is dropped silently. Every skipped universe and every dropped element is passed to the
`warn` callback of the caller. The code does not meet this today. Some values are dropped with no
warning, such as a non-string item of a `glob`; the `TODO` in `MultiverseRead.decode` lists them.

A warning of the reader has no tool prefix. Each consumer adds its own where it receives the
warnings: `multiverse: ` in `:xdl-lsp` (`MultiverseLoader.loadUniverses`), and `xdl-gradle-sync: ` in
the commands of `xdl-gradle-sync`.

### Path containment

A repository can hold a `.gradle/xdl/` that no sync wrote, so every path of a universe file is
untrusted. The reader resolves each path within the build directory whose `.gradle/xdl/` holds the
file. A selector, a member or a config path that escapes it is dropped with a warning, and the rest
of the universe is kept. A path escapes when it is absolute and outside, when a `..` leads outside,
or when a symlink's target is outside. `build.rootDir` is not confined. The rule is in
`PathContainment`, and `:xdl-lsp` applies it again to the paths it derives, such as the host file of
a `defaults` selector.

The producer writes every member path under the root build's `.gradle/xdl/`. It writes a selector
root or a config path outside the root build's directory when the build puts a directory outside
it, such as:

- an included build;
- a project directory or a build directory;
- the `schemasDir` or the `outputDir` of the `xdlCodegen` task.

Today the reader drops such a path like any escape. Whether the reader should accept it is an open
question.

## 8. What enforces this

The tests of `:xdl-lsp-manifest`, under `lsp/xdl-lsp-manifest/src/test/`:

- `UniverseFileFormatSpec` compares the bytes the writer writes with the committed goldens in
  `src/test/resources/universe-golden/`: the field order, the sort orders and the conditional fields.
  A failure is a change of the shape, for which the golden is written again and `FORMAT_VERSION`
  raised (§6). Only on Windows do the goldens check the separator of a path (§5), since a path that
  the test builds has no `\` elsewhere.
- `UniverseRoundTripSpec` checks over generated universes that a universe read back equals the
  universe written, with its lists sorted as the writer sorts them. It writes real files, the
  manifest included. So it asserts what the goldens cannot, that every field written is read back,
  for any combination of fields it generates.
- `MultiverseReadSpec` checks the version gate (older, newer, absent and fractional, each with its
  warning), the two granularities of the decode, malformed and missing files, the choice of the
  manifest, and the confinement of member paths, selector roots and manifest lines.
- `PathContainmentSpec` checks that `PathContainment` accepts an in-tree path, also when the tree
  or the path is spelled through a symlinked ancestor, and refuses each escape.

The contract of the codec, its bytes, the edges of its parser and its numbers, is checked by the
tests of `:xdl-json`.

Two tests of gradle/gradle read the output of a real sync, in the distribution under test.
`XdlToolsIntegrationTest` in `xdl-integ-tests` reads it through `xdl-lsp-client` and the `xdl-lsp`
server that the client starts. `SyncGoldenSpec` in `xdl-sync` compares the decoded universes of a
real build with its expected ones.
