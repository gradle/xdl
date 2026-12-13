// The install image of an `application` project, the output of `installDist`, as a consumable variant.
// A consumer then depends on the built distribution with no `build/install/…` path and no cross-project
// `dependsOn`, and stays compatible with isolated projects. It is Gradle's way to share an output between projects;
// see https://docs.gradle.org/9.9.4/userguide/how_to_share_outputs_between_projects.html. The
// attributes and the consumer half are in `ToolingDistribution`.
plugins.withType<ApplicationPlugin> {
    val installDistTask = tasks.named<Sync>("installDist")
    configurations.consumable("toolingDistribution") {
        ToolingDistribution.installImageAttributes(attributes, objects)
        // The type is explicit because a directory has no extension to infer it from.
        //
        // Deliberate: Gradle reads the task dependency from the mapped provider, and `builtBy` repeats
        // it, so that the dependency is visible here.
        outgoing.artifact(installDistTask.map { it.destinationDir }) {
            type = ToolingDistribution.ARTIFACT_TYPE
            builtBy(installDistTask)
        }
    }
}
