plugins {
    id("xdl.kotlin-module")
    application
    id("xdl.published-library")
}

description = "xdl-fmt, the program that formats XDL schema and configuration files into their canonical form."

application {
    mainClass = "xdl.fmt.cli.MainKt"
    applicationName = "xdl-fmt"
}

dependencies {
    implementation(project(":xdl-format"))

    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

tasks.test {
    // No test of this module runs the `bin/xdl-fmt` start script that `installDist` writes.
    dependsOn("installDist")

    // `ReadmeUsageSpec` compares the usage block of this module's `README.md` with `USAGE`. The README is an input
    // of this task, since a README edit changes no class file.
    val repoRoot = projectDir.parentFile.parentFile
    systemProperty("repoRoot", repoRoot.absolutePath)
    inputs.file(file("README.md")).withPropertyName("readme").withPathSensitivity(PathSensitivity.RELATIVE)
}
