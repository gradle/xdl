# xdl-playground-app-bundle

The published bundle of the browser playground: the editor app of `:playground-app` as one script,
`xdl-playground-app.js`, with its source map, in one zip, published as `org.gradle.xdl:xdl-playground-app-bundle`.
The project has no code. This README is for a maintainer of the module.

## Where the facts are

| Fact | Home |
|---|---|
| What the bundle is | the `description` of `build.gradle.kts` |
| Where its two files come from, the variant `playgroundAppBundleFilesElements` of `:playground-app` | `ToolingDistribution.playgroundAppBundleFiles` in `buildSrc`, and `bundleName` in `js/playground-app/build.gradle.kts` |
| What the zip holds | the task `bundleArchive` of `build.gradle.kts` |
| The variant of the zip and its usage | `playgroundAppBundleElements` in `build.gradle.kts`, with `ToolingDistribution.PLAYGROUND_APP_BUNDLE_USAGE` |
| How a module with no code is published, as the only variant of an ad-hoc component | `publishVariant` in `buildSrc/src/main/kotlin/VariantPublication.kt` |
| The check of the zip against the files of the production executable of `:playground-app` | `BundleArchiveSpec` of `:playground-app`, run by `./gradlew :playground-app:test` |
