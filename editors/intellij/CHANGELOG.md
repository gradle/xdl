# Changelog

## Unreleased

- After a Gradle sync, the plugin runs `xdl-gradle-sync` for the build, and restarts the language
  server when the build's Gradle gives another one. Tools | XDL | Sync Schemas runs it on demand.
- When the language server reports that an edit can make the schemas stale, such as one of
  `settings.gradle.xdl`, the IDE offers to load the changes of the build, in place of a warning.
- The setting "Sync schemas automatically", under Settings | Languages & Frameworks | XDL, makes
  the plugin save the edited file and run `xdl-gradle-sync` by itself after a pause in typing, in
  place of that offer. It is off by default.
- Tools | XDL | Sync Schemas saves the open documents before it runs, so that the sync reads an
  edit that is not saved yet.
- A Gradle build that is linked from a directory below the project's own, as in a project opened
  at the parent of the build, gets its schemas. The language server did not load them before.
- A new tab of the IDE terminal has the XDL tools of the project's Gradle distribution on its
  `PATH`, and `XDL_TOOLS_DIR`.
- A Gradle distribution whose XDL start scripts are not executable no longer gives the bundled
  server: the plugin asks the build's wrapper, which sets the permission.

## 0.1.0

Initial release.
