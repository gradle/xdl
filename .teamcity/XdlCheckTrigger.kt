import jetbrains.buildServer.configs.kotlin.BuildType
import jetbrains.buildServer.configs.kotlin.FailureAction
import jetbrains.buildServer.configs.kotlin.RelativeId
import jetbrains.buildServer.configs.kotlin.ReuseBuilds
import jetbrains.buildServer.configs.kotlin.triggers.vcs

/**
 * The composite build that triggers [checkBuilds].
 *
 * Deliberate: each check build publishes its commit status, and this build publishes none, like
 * `GradleProfilerTestTrigger` of gradle/gradle-profiler.
 */
class XdlCheckTrigger(checkBuilds: List<BuildType>) : BuildType({
    id = RelativeId("CheckTrigger")
    uuid = "Gradle_Xdl_CheckTrigger"
    name = "Checks (Trigger)"
    description = "Run the check builds on Linux and on Windows, on the default branch and on the pull requests of " +
        "members"
    type = Type.COMPOSITE

    xdlVcs()
    triggers {
        vcs {
            branchFilter = """
                +:<default>
                -:dependabot/*
                +pr: github_role=MEMBER
                -pr: source=dependabot/*
            """.trimIndent()
        }
    }

    features {
        discoverPullRequests()
    }

    dependencies {
        checkBuilds.forEach {
            snapshot(it) {
                reuseBuilds = ReuseBuilds.SUCCESSFUL
                onDependencyCancel = FailureAction.CANCEL
                onDependencyFailure = FailureAction.ADD_PROBLEM
            }
        }
    }
})
