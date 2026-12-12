/**
 * The operating system of the agent of a build, with the text that the agent parameter `teamcity.agent.jvm.os.name`
 * contains on that system.
 *
 * Deliberate: the constants have the lowercase names of `Os` in `.teamcity/src/main/kotlin/Os.kt` of
 * gradle/gradle-profiler, and not the `LINUX` or `Linux` that the Kotlin coding conventions allow.
 */
enum class Os(val requirementName: String) {
    linux("Linux"),
    windows("Windows")
}

/**
 * The architecture of the agent of a build, with the text that the agent parameter `teamcity.agent.jvm.os.arch`
 * contains on a Linux or a Windows agent.
 *
 * Deliberate: the constant has the uppercase name of `Arch` in `.teamcity/src/main/kotlin/Os.kt` of
 * gradle/gradle-profiler, and not a lowercase name as the constants of [Os] have.
 */
enum class Arch(val requirementName: String) {
    AMD64("amd64")
}
