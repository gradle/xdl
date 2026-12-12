plugins {
    base
    id("xdl.published-library")
}

description = "xdl-lang, the Claude Code plugin of the XDL languages: the skill xdl-authoring, with its reference of " +
    "the schema and configuration languages and the hooks that start the XDL language server."

val pluginArchive = tasks.register<Zip>("pluginArchive") {
    // Deliberate: the archive holds `.claude-plugin/plugin.json` as it is, and the build does not write the version of
    // the build into the file. A marketplace install of Claude Code reads the file as it is in the plugin directory.
    // The plugin has a version of its own, not the version of the build (`contributing/releasing.md`, step 2).
    from("xdl-lang") {
        // Deliberate: the archive leaves out the `evals/` of each skill, which a marketplace install copies. They hold
        // the expected answers of the behavior evals. The behavior harness installs a skill without them too
        // (`install_skills` in `agents/skills/evals-harness/run_evals.py`).
        //
        // Deliberate: the pattern names only the `evals/` of a skill, and not an `evals` directory at any depth, as
        // `**/evals` would. An `evals` directory at another place is then in the archive, where a test of the archive
        // fails on it.
        exclude("skills/*/evals")
        into("xdl-lang")
        // By default, Gradle writes each file of an archive with mode 644, which drops the executable bit of the hook
        // scripts.
        //
        // Deliberate: the archive gives mode 755 to a file that is executable on disk, and does not take the modes of
        // the file system (`useFileSystemPermissions()`). The modes of a checkout depend on the umask, and the bytes
        // of the archive would too.
        eachFile {
            if (file.canExecute()) permissions { unix("755") }
        }
    }
    from(rootDir.resolve("LICENSE")) {
        into("xdl-lang")
    }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val skillPluginElements = configurations.consumable("skillPluginElements") {
    ToolingDistribution.skillPluginAttributes(attributes, objects)
    outgoing.artifact(pluginArchive)
}

publishVariant(skillPluginElements)
