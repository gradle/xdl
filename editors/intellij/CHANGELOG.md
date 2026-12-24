# Changelog

## Unreleased

- After a Gradle sync, the plugin runs `xdl-gradle-sync` for the build, and restarts the language
  server when the build's Gradle gives another one. Tools | XDL | Sync Schemas runs it on demand.
- When the language server reports that an edit can make the schemas stale, such as one of
  `settings.gradle.xdl`, the IDE offers to load the changes of the build, in place of a warning.
- The advanced setting "Sync schemas when the language server reports that they may be stale" makes
  the plugin run `xdl-gradle-sync` by itself when the edited file is saved, in place of that offer.
  It is off by default.
- A new tab of the IDE terminal has the XDL tools of the project's Gradle distribution on its
  `PATH`, and `XDL_TOOLS_DIR`.
- A Gradle distribution whose XDL start scripts are not executable no longer gives the bundled
  server: the plugin asks the build's wrapper, which sets the permission.

## 0.1.0

Initial release.
