# Releasing the editor packages

In this file we collect the procedure of a release of the IntelliJ plugin and of the VS Code extension. A release of
an editor package is apart from a release of the published modules, which is `contributing/releasing.md`: each editor
package has its own version, its own changelog and its own GitHub releases, and no release waits for another.

## What a release is

Each release is a draft GitHub release, created by a workflow and published by a maintainer.

| Editor | Version | Changelog | Workflow | Tag | Asset |
|---|---|---|---|---|---|
| IntelliJ plugin | `xdlIntellijPluginVersion` in `editors/intellij/plugin/gradle.properties` | `editors/intellij/CHANGELOG.md` | `release-intellij-plugin.yml` | `intellij-plugin-v<version>` | `xdl-intellij-<version>.zip`, `text-editor.png`, `visual-editor.png` |
| VS Code extension | `version` in `editors/code/package.json` | `editors/code/CHANGELOG.md` | `release-vscode-extension.yml` | `vscode-extension-v<version>` | `xdl-vscode-<version>.vsix` |

## The version and the changelog

- A version is `x.y.z`. A release raises `y`, a fix release cut from a release tag raises `z`, and 1.0 raises `x`.
- Between two releases, the file holds the next version with `-SNAPSHOT`, such as `0.2.0-SNAPSHOT`, so that every
  build that is not a release says so. In the order of IntelliJ, `0.2.0-SNAPSHOT` is lower than `0.2.0`, and
  `0.2.0-dev` would be higher.
- The version of the IntelliJ plugin is edited in its `gradle.properties`. The version of the VS Code extension is set
  with npm, in `editors/code`, which writes it to `package.json` and to `package-lock.json`:

  ```bash
  npm version <version> --no-git-tag-version
  ```

  The flag keeps npm from making a commit and a tag.
- The changelog holds the changes between releases, under `## Unreleased` until the release. It states each change
  that can break something for a user, such as a higher minimum IDE or VS Code version, a newer feature version
  required of the server, or a removed or renamed setting or command.

## The steps

For an editor at the version `0.2.0`, where `<editor>` is `intellij-plugin` or `vscode-extension`:

1. Cut the branch `release/<editor>-0.2.0` from `main`. For a fix release, cut it from the tag of the release that it
   fixes.
2. On the branch, commit the version without `-SNAPSHOT`, and rename the section `## Unreleased` of the changelog to
   `## 0.2.0`. The commit message is `chore(<editor>): release 0.2.0`, with no body.
3. Push the branch, and run the workflow of the editor on it:

   ```bash
   gh workflow run release-<editor>.yml --ref release/<editor>-0.2.0
   ```

   The run is stopped when the version has a qualifier, when the tag or a release or a draft of it exists, when the
   tags of origin cannot be listed, or when the first section of the changelog is not a `## 0.2.0` with content. Then
   the checks of CI are run, the asset is built, `SHA256SUMS` is written, the provenance of the asset is attested, and
   a draft release is created on the commit of the run, with the section of the changelog as its notes.
   For the IntelliJ plugin, the workflow `intellij-plugin-screenshots.yml` first takes two screenshots of the XDL
   editor on a macOS runner, and they are assets of the draft. They are the pictures for the page of the plugin.
   To see the pictures of a branch with no release, run that workflow on the branch from the Actions tab. They are the
   artifact `intellij-plugin-screenshots` of the run.
4. Review the draft on the releases page, and publish it. The tag is created at publication, on the commit of the run.
5. On the branch, commit the next version, `0.3.0-SNAPSHOT`, with a new `## Unreleased` section in the changelog. The
   commit message is `chore(<editor>): begin 0.3.0-SNAPSHOT`, with no body.
6. Open a pull request from the branch to `main`, and merge it with a merge commit, so that the commit of the tag stays
   in the history of `main`. The title of the pull request is `chore(<editor>): release 0.2.0`, and its body is the
   link to the release, `https://github.com/gradle/xdl/releases/tag/<editor>-v0.2.0`. It has the label `a:chore`, and
   it is assigned to the person who opens it.

Step 4 can come before or after steps 5 and 6. For a fix release, only the fix and its changelog entry go back to
`main`, and not the version. Its branch is merged as in step 6, and the merge conflicts on the version: keep the
version of `main`, and put the section of the fix release in the changelog right above the section of the release that
it fixes.
