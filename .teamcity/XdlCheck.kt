import jetbrains.buildServer.configs.kotlin.BuildType
import jetbrains.buildServer.configs.kotlin.RelativeId
import jetbrains.buildServer.configs.kotlin.buildFeatures.commitStatusPublisher
import jetbrains.buildServer.configs.kotlin.buildSteps.gradle

/**
 * A build that runs `check` and the tests of `buildSrc` on an agent of [os] and [arch]. Like the job `test` of
 * `.github/workflows/test.yml`, it runs the tests and `checkStableContract`. Its toolchain is the JDK of [javaVersion].
 * [XdlCheckTrigger] triggers it.
 *
 * Deliberate: it has no failure condition on the text of `%unmaskedFakeCredentials%`, as `GradleProfilerTest` of
 * gradle/gradle-profiler has. These settings do not define that parameter, and whether a parent project defines it is
 * not known.
 */
open class XdlCheck(os: Os, javaVersion: JavaVersion, arch: Arch) : BuildType({
    xdlVcs()

    steps {
        gradle {
            useGradleWrapper = true
            tasks = "check :buildSrc:test"
            // Deliberate: the step passes `--continue`, so that a run reports each task that fails, and not only the
            // first.
            gradleParams = "--continue ${toolchainConfiguration(javaVersion)}"
        }
    }

    features {
        // Deliberate: the publisher reads `github.bot-gradle.token`, and not the `github.bot-teamcity.token` of
        // gradle/configuration-cache-report and of gradle/gradle-profiler. It is the token that
        // `publishBuildStatusToGithub` in
        // `.teamcity/src/main/kotlin/configurations/GradleBuildConfigurationDefaults.kt` of gradle/gradle reads.
        commitStatusPublisher {
            vcsRootExtId = "Gradle_Xdl"
            publisher = github {
                githubUrl = "https://api.github.com"
                authType = personalToken {
                    token = "%github.bot-gradle.token%"
                }
            }
        }

        discoverPullRequests()
    }

    agentRequirement(os, arch)
}) {
    constructor(os: Os, javaVersion: JavaVersion, arch: Arch, init: XdlCheck.() -> Unit) : this(os, javaVersion, arch) {
        init()
    }
}

object LinuxJava17 : XdlCheck(Os.linux, JavaVersion.OPENJDK_17, Arch.AMD64, {
    id = RelativeId("LinuxJava17")
    uuid = "Gradle_Xdl_LinuxJava17"
    name = "Linux - Java 17"
    description = "Run the tests, the tests of buildSrc and checkStableContract on Linux with Java 17, as the test " +
        "job of GitHub Actions does"
})

object WindowsJava17 : XdlCheck(Os.windows, JavaVersion.OPENJDK_17, Arch.AMD64, {
    id = RelativeId("WindowsJava17")
    uuid = "Gradle_Xdl_WindowsJava17"
    name = "Windows - Java 17"
    description = "Run the tests, the tests of buildSrc and checkStableContract on Windows with Java 17, as the test " +
        "job of GitHub Actions does on Linux"
})
