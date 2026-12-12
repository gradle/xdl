plugins {
    base
    id("xdl.published-library")
}

description = "The bundle of the XDL browser playground, xdl-playground-app.js, with its source map: the editor app " +
    "of the playground as one unminified Universal Module Definition (UMD) script."

val bundleFiles = ToolingDistribution.playgroundAppBundleFiles(project, "playgroundAppBundleFiles", ":playground-app")

val bundleArchive = tasks.register<Zip>("bundleArchive") {
    from(bundleFiles)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val playgroundAppBundleElements = configurations.consumable("playgroundAppBundleElements") {
    ToolingDistribution.playgroundAppBundleAttributes(attributes, objects)
    outgoing.artifact(bundleArchive)
}

publishVariant(playgroundAppBundleElements)
