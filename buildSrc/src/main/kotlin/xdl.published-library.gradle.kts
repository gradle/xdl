// The publication of a module that this build publishes: its coordinates (`applyXdlCoordinates`), its Maven
// publications with the sources of their main code, and its repositories. The convention fills the Project Object
// Model (POM) of each publication. It signs each file when the environment holds a signing key.
// `./gradlew publishAllPublicationsToStagingRepository` writes every published module to the repository `staging`,
// `build/staging-repo/` of the root project. When the environment names the URL of the internal repository of Gradle,
// `./gradlew publishAllPublicationsToRemoteRepository` uploads every published module to it, as the repository
// `remote`. The convention also gives the code of the module the annotation `StableContract`, and registers the tasks
// of the dump of its annotated declarations (`docs/specs/stable-contract.md` §3.1).
//
// A published module depends only on published modules and third-party libraries, except for a dependency named in
// neither its POM nor its Gradle Module Metadata. Each dependency named there is resolved by a consumer of the
// module. `:xdl-annotations` is such a dependency (below).
//
// TODO: Fail the build when a module that is not published is named in the POM or the Gradle Module Metadata of a
// published module.
import org.gradle.api.credentials.HttpHeaderCredentials
import org.gradle.authentication.http.HttpHeaderAuthentication
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

plugins {
    `maven-publish`
    signing
}

applyXdlCoordinates()

// A plain-JVM module publishes its `java` component, which holds the jar, its dependencies, the sources jar and the
// variants of its test fixtures when it has some. For a multiplatform module, the Kotlin plugin creates the
// publication of the root module and one for each target, each with its sources jar. A module with no code registers
// its publication with `publishVariant`, and has no sources jar.
//
// Deliberate: a program, a module that applies `application`, publishes its jar and not the archives of its
// distribution. The build that ships the program writes its start scripts.
plugins.withId("org.jetbrains.kotlin.jvm") {
    // TODO: Publish a sources jar for the test fixtures of a module that has some. Today `withSourcesJar` adds one to
    // the main feature only, and the variants of the test fixtures are published with no sources.
    the<JavaPluginExtension>().withSourcesJar()
    val maven = publishing.publications.register<MavenPublication>("maven") {
        from(components["java"])
    }
    plugins.withId("java-test-fixtures") {
        maven.configure {
            // A POM cannot state the capability of a variant of the test fixtures, which the Gradle Module Metadata of
            // the module states. The warning of each variant then holds nothing that a maintainer can act on.
            suppressPomMetadataWarningsFor("testFixturesApiElements")
            suppressPomMetadataWarningsFor("testFixturesRuntimeElements")
        }
    }
}

// `:xdl-annotations` is not published. The main code and the test fixtures take it `compileOnly`, so that no Project
// Object Model or Gradle Module Metadata names it (`docs/specs/stable-contract.md` §2.1). It is left out of the
// dependencies listed in the README of a module, unless it is named there.
//
// `jsMain` also takes it as `api`, since the Kotlin plugin warns about a `compileOnly` dependency of a non-JVM target
// with no matching `api` dependency.
plugins.withId("org.jetbrains.kotlin.jvm") {
    dependencies {
        "compileOnly"(project(":xdl-annotations"))
    }
    plugins.withId("java-test-fixtures") {
        dependencies {
            "testFixturesCompileOnly"(project(":xdl-annotations"))
        }
    }
}
plugins.withId("org.jetbrains.kotlin.multiplatform") {
    the<KotlinMultiplatformExtension>().sourceSets.configureEach {
        when (name) {
            "commonMain" -> dependencies {
                compileOnly(project(":xdl-annotations")) {
                    because(
                        "Not published. The kotlin-project-structure-metadata.json of the root module still lists it " +
                            "under commonMain, which is harmless: that list is read only to filter the dependencies " +
                            "that the Gradle Module Metadata names, and none is named there."
                    )
                }
            }
            "jsMain" -> dependencies { api(project(":xdl-annotations")) }
        }
    }
}

// The dump tasks of `docs/specs/stable-contract.md` §3.1, over the JVM classes of the module.
plugins.withId("org.jetbrains.kotlin.jvm") {
    val stableContract = StableContractTasks.register(project)
    val sourceSets = the<SourceSetContainer>()
    stableContract.main(sourceSets.named("main").map { it.output.classesDirs })
    plugins.withId("java-test-fixtures") {
        stableContract.testFixtures(sourceSets.named("testFixtures").map { it.output.classesDirs })
    }
}
plugins.withId("org.jetbrains.kotlin.multiplatform") {
    val stableContract = StableContractTasks.register(project)
    the<KotlinMultiplatformExtension>().targets.matching { it.name == "jvm" }.configureEach {
        compilations.matching { it.name == "main" }.configureEach { stableContract.main(output.classesDirs) }
    }
}

// Deliberate: the JS target of a multiplatform module is not published, and neither is its signature. Only the
// modules of this repository read its klib. The root module is published, since its Gradle Module Metadata leads a
// consumer of the bare coordinates to the JVM variant.
tasks.withType<AbstractPublishToMaven>().configureEach {
    val unpublished = name.contains("JsPublication")
    onlyIf("the JS target is not published") { !unpublished }
}

// The description of the module, which each POM states. Every published module sets `description` in its build
// script. The value is read when a POM is generated, after the build script has run.
val moduleDescription = provider {
    project.description ?: throw GradleException(
        "The published module ${project.path} has no description. Set `description` in its build script; the POM of " +
            "each of its publications states it."
    )
}

publishing {
    repositories {
        // Another build reads the published modules from this directory as a Maven repository.
        maven {
            name = "staging"
            url = uri(rootDir.resolve("build/staging-repo"))
        }
    }
    publications.withType<MavenPublication>().configureEach {
        val publication = this
        pom {
            // The artifact id is read when the POM is generated, after the Kotlin plugin sets it.
            name.set(provider { publication.artifactId })
            description.set(moduleDescription)
            url.set("https://github.com/gradle/xdl")
            licenses {
                license {
                    name.set("Apache-2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0")
                }
            }
            developers {
                developer {
                    name.set("The Gradle team")
                    organization.set("Gradle Technologies")
                    organizationUrl.set("https://gradle.org")
                }
            }
            scm {
                connection.set("scm:git:https://github.com/gradle/xdl.git")
                developerConnection.set("scm:git:ssh://git@github.com/gradle/xdl.git")
                url.set("https://github.com/gradle/xdl")
            }
        }
    }
}

// A signature for each file of each published publication, with the in-memory key of the environment. A run with no
// key, such as a local run, signs nothing and publishes unsigned files to `staging` only.
val signingKey = providers.environmentVariable("PGP_SIGNING_KEY").orNull
if (!signingKey.isNullOrEmpty()) {
    signing {
        // The key id is required when the key is a subkey.
        useInMemoryPgpKeys(
            providers.environmentVariable("PGP_SIGNING_KEY_ID").orNull,
            signingKey,
            providers.environmentVariable("PGP_SIGNING_KEY_PASSPHRASE").orNull,
        )
        sign(publishing.publications.matching { it.name != "js" })
    }
}

// The repository `remote` follows the publication of the Configuration Cache Report (`docs/specs/xdl-distribution.md`,
// "Configuration Cache Report"). Its environment variable and its Gradle property have the names of that publication.
val internalRepositoryUrl = providers.environmentVariable("GRADLE_INTERNAL_REPO_URL").orNull
if (!internalRepositoryUrl.isNullOrEmpty()) {
    val artifactoryToken = providers.gradleProperty("artifactoryToken").orNull
    // A `-SNAPSHOT` version, given with `-PxdlVersion`, is for a trial of the publication; see the `Deliberate:` at
    // `xdlVersion` in `gradle.properties`.
    val libsType = if (version.toString().endsWith("-SNAPSHOT")) "snapshots" else "releases"
    publishing {
        repositories {
            maven {
                name = "remote"
                url = uri("$internalRepositoryUrl/libs-$libsType-local")
                // Deliberate: the credentials are explicit and read at configuration time, as in the publication of the
                // Configuration Cache Report. Gradle then stores no entry of the configuration cache for a build that
                // publishes to `remote` (gradle/gradle#24040).
                // `credentials(HttpHeaderCredentials::class)` with no block keeps the cache, but it reads the Gradle
                // properties `remoteAuthHeaderName` and `remoteAuthHeaderValue` in place of `artifactoryToken`. A
                // cache entry would then hold the token.
                credentials(HttpHeaderCredentials::class) {
                    name = "Authorization"
                    value = "Bearer ${artifactoryToken.orEmpty()}"
                }
                authentication {
                    create<HttpHeaderAuthentication>("header")
                }
            }
        }
    }
    // Deliberate: a task that publishes to `remote` fails before it uploads a file when the build has no signing key or
    // no token. The publication of the Configuration Cache Report checks neither. gradle/gradle trusts the keys of
    // Gradle for `org.gradle` and every group under it (`gradle/verification-metadata.xml` of gradle/gradle). A
    // published version does not change.
    val missing = buildList {
        if (signingKey.isNullOrEmpty()) {
            add(
                "The environment gives no signing key: set the environment variable PGP_SIGNING_KEY to the " +
                    "ASCII-armored secret key, PGP_SIGNING_KEY_PASSPHRASE to its passphrase, and PGP_SIGNING_KEY_ID " +
                    "to the id of the key when it is a subkey."
            )
        }
        if (artifactoryToken.isNullOrEmpty()) {
            add(
                "The build has no token for the repository: set the Gradle property artifactoryToken, such as with " +
                    "the environment variable ORG_GRADLE_PROJECT_artifactoryToken."
            )
        }
    }
    if (missing.isNotEmpty()) {
        val refusal = "Nothing is uploaded to the repository 'remote', which takes signed files only, with a token. " +
            missing.joinToString(" ") + " The repository 'staging' needs neither."
        // Deliberate: the refusal fails each task that publishes to `remote` when the task runs, and not the
        // configuration of the build. Every other task of a build whose environment names the URL still runs.
        tasks.withType<PublishToMavenRepository>().configureEach {
            if (name.endsWith("ToRemoteRepository")) {
                doFirst { throw GradleException(refusal) }
            }
        }
    }
}
