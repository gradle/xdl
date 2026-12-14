import jetbrains.buildServer.configs.kotlin.BuildType
import jetbrains.buildServer.configs.kotlin.ParameterDisplay
import jetbrains.buildServer.configs.kotlin.Project
import jetbrains.buildServer.configs.kotlin.RelativeId
import jetbrains.buildServer.configs.kotlin.buildSteps.gradle


/**
 * The TeamCity project of XDL. Its settings follow `.teamcity/Project.kt` of gradle/configuration-cache-report, with
 * `Gradle_Xdl` in place of `Gradle_ConfigurationCacheReport` in their ids. The parameters that they reference and do
 * not define have the names of that file, so that the projects share their secrets. The token of the commit status
 * publishers is the exception; see [XdlCheck]. The check builds and their trigger, and the operating system, the
 * architecture and the JDK of every build, follow `.teamcity/` of gradle/gradle-profiler instead.
 */
object Project : Project({
    val checkBuilds = listOf(LinuxJava17, WindowsJava17)
    checkBuilds.forEach(this::buildType)
    buildType(XdlCheckTrigger(checkBuilds))
    buildType(Publish)
    params {
        // In each build on an agent, the JDK provider plugin of the TeamCity server of Gradle sets the parameters that
        // `jdks.yaml` lists for that agent.
        //
        // Deliberate: a text parameter, as `.teamcity/src/main/kotlin/root-project.kt` of gradle/gradle-profiler
        // declares it, and not a `param`, as the settings declare their other plain parameters.
        text("JdkProviderEnabled", "true")
    }
})

/**
 * The build that publishes every published module to the repository `remote`, which `xdl.published-library` declares
 * from the environment that this build sets.
 */
object Publish : BuildType({
    id = RelativeId("Publish")
    uuid = "Gradle_Xdl_Publish"
    name = "Publish XDL to the internal repository"
    description = "Publish the signed org.gradle.xdl modules to the repository of GRADLE_INTERNAL_REPO_URL"

    xdlVcs()

    params {
        param("env.PGP_SIGNING_KEY_ID", "%pgpSigningKeyId%")
        param("env.PGP_SIGNING_KEY", "%pgpSigningKey%")
        param("env.PGP_SIGNING_KEY_PASSPHRASE", "%pgpSigningPassphrase%")
        param("env.GRADLE_INTERNAL_REPO_URL", "%gradle.internal.repository.url%")
        password("env.ORG_GRADLE_PROJECT_artifactoryToken", "%gradle.internal.repository.build-tool.publish.token%")
        text(
            "extraGradleArguments",
            "",
            label = "Extra Gradle arguments",
            description = "Appended to the Gradle command line, and empty for a release. A trial passes " +
                "-PxdlVersion=<version>-SNAPSHOT, which publishes to libs-snapshots-local and not to libs-releases-local.",
            display = ParameterDisplay.NORMAL,
            allowEmpty = true,
        )
    }

    steps {
        gradle {
            useGradleWrapper = true
            // Deliberate: the build runs this task and not `publish`, since `publish` also writes the repository
            // `staging`.
            tasks = "publishAllPublicationsToRemoteRepository"
            // Deliberate: this step runs Gradle with the configuration cache off, and not with the cache that
            // `gradle.properties` turns on. Gradle stores no cache entry when it runs a task that publishes to
            // `remote`; see the credentials of `remote` in `xdl.published-library`. The checks of the cache stay on for
            // that run. In each published multiplatform module, the report of the cache counts a problem of
            // `BuildKotlinToolingMetadataTask` of the Kotlin plugin, which does not fail the run.
            //
            // Deliberate: this step turns isolated projects off too, and does not pass only `--no-configuration-cache`,
            // which Gradle refuses while isolated projects are on.
            //
            // Deliberate: this step runs Gradle with the build cache off, and not with the build cache that
            // `gradle.properties` turns on. With the build cache on, a task could load its outputs from an entry that
            // another build wrote, and this build would publish them.
            //
            // Deliberate: this step passes none of the options of `toolchainConfiguration`, which a check build passes.
            gradleParams = "--no-isolated-projects --no-configuration-cache --no-build-cache %extraGradleArguments%"
        }
    }

    agentRequirement(Os.linux, Arch.AMD64)
})
