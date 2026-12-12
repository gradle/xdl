// The parts that several builds of the project share. The file follows `.teamcity/src/main/kotlin/extensions.kt` of
// gradle/gradle-profiler.
import jetbrains.buildServer.configs.kotlin.AbsoluteId
import jetbrains.buildServer.configs.kotlin.BuildFeatures
import jetbrains.buildServer.configs.kotlin.BuildType
import jetbrains.buildServer.configs.kotlin.CheckoutMode
import jetbrains.buildServer.configs.kotlin.buildFeatures.PullRequests
import jetbrains.buildServer.configs.kotlin.buildFeatures.pullRequests

/**
 * Requires an agent of [os] and [arch]. A caller passes a pair for which `jdks.yaml` lists a JDK, since the build takes
 * its JDK from that file.
 */
fun BuildType.agentRequirement(os: Os, arch: Arch) {
    requirements {
        contains("teamcity.agent.jvm.os.name", os.requirementName)
        contains("teamcity.agent.jvm.os.arch", arch.requirementName)
    }
}

/**
 * The Gradle options that make the JDK of the environment variable of [javaVersion], such as `JDK17`, the only
 * toolchain besides the JVM that runs Gradle. The JDK provider plugin sets that variable from `jdks.yaml`.
 *
 * Deliberate: the options name only the JDK of [javaVersion], so that a check build compiles and tests with the JDK of
 * its version. `toolchainConfiguration` of gradle/gradle-profiler names four JDKs.
 */
fun toolchainConfiguration(javaVersion: JavaVersion): String {
    return listOf(
        "-Dorg.gradle.java.installations.auto-detect=false",
        "-Dorg.gradle.java.installations.auto-download=false",
        "-Dorg.gradle.java.installations.fromEnv=JDK${javaVersion.majorVersion}",
    ).joinToString(" ")
}

/** The version of Java that a check build compiles and tests with; see [toolchainConfiguration]. */
enum class JavaVersion(val majorVersion: String) {
    OPENJDK_17("17")
}

fun BuildType.xdlVcs() {
    vcs {
        // Deliberate: the build names the root by its external id and turns on the clean checkout, as
        // `.teamcity/Project.kt` of gradle/configuration-cache-report does. `gradleProfilerVcs` of
        // gradle/gradle-profiler names `DslContext.settingsRoot`, with no clean checkout.
        root(AbsoluteId("Gradle_Xdl"))

        checkoutMode = CheckoutMode.ON_AGENT
        cleanCheckout = true
    }
}

fun BuildFeatures.discoverPullRequests() {
    pullRequests {
        vcsRootExtId = "Gradle_Xdl"
        provider = github {
            authType = vcsRoot()
            // Deliberate: the feature takes only the pull requests of members of the organization, so that it fetches
            // no branch of an outside author. `discoverPullRequests` of gradle/gradle-profiler takes those of every
            // author. The trigger of `XdlCheckTrigger` takes the same pull requests, by `github_role=MEMBER`.
            filterAuthorRole = PullRequests.GitHubRoleFilter.MEMBER
            ignoreDrafts = false
        }
    }
}
