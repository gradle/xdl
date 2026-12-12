package xdl.skills

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import xdl.json.Json
import java.io.File

/**
 * The conformance of each plugin's root `plugin.json` to the Agent Plugins 1.0.0 standard, and its
 * agreement with the Claude manifest `.claude-plugin/plugin.json` it mirrors. A plugin directory
 * keeps both manifests and one `skills/` tree, so the two carry the same metadata.
 *
 * It reads the manifests of every plugin that `marketplace.json` lists.
 *
 * Deliberate: it parses a manifest with [Json] and not a JSON-Schema validator. The Agent Plugins
 * 1.0.0 `plugin.schema.json` is small, and a validator would add a dependency.
 */
class AgentPluginManifestSpec : FunSpec({

    val SCHEMA_URL = "https://agent-plugins.org/schemas/1.0.0/plugin.schema.json"
    // The `name` rule of the Agent Plugins 1.0.0 `plugin.schema.json`, its `pattern`, `minLength` and `maxLength`.
    val NAME_REGEX = Regex("^(?!.*(?:--|\\.\\.))[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\$")
    val NAME_LENGTH = 1..64
    // The `properties` the Agent Plugins 1.0.0 schema allows, a closed set (`additionalProperties` is false).
    // The 1.1.0 schema also allows `displayName`, which these manifests do not set.
    val ALLOWED_FIELDS = setOf(
        "\$schema", "name", "version", "description", "author",
        "homepage", "repository", "license", "keywords", "extensions",
    )
    // The version each plugin declares, which both its manifests must match.
    val EXPECTED_VERSION = mapOf("xdl-lang" to "0.3.0")

    val skillsRoot = Galleries.skillsRoot

    fun obj(f: File): Json.Obj =
        (Json.parse(f.readText()).let { it as? Json.Obj })
            ?: error("${f.relativeTo(skillsRoot)} is not a JSON object")

    // Each plugin's name and directory, from `plugins[]` in `marketplace.json`.
    val marketplace = obj(skillsRoot.resolve(".claude-plugin/marketplace.json"))
    val marketplacePlugins: List<Pair<String, File>> =
        ((marketplace["plugins"] as? Json.Arr)?.items ?: error("marketplace.json has no plugins[]"))
            .map { it as Json.Obj }
            .map { p ->
                val name = p["name"]?.stringOrNull() ?: error("a marketplace plugin has no name")
                val source = p["source"]?.stringOrNull() ?: error("plugin $name has no source")
                name to skillsRoot.resolve(source).normalize()
            }

    test("inventory: marketplace plugins == dirs carrying a Claude manifest") {
        val fromMarketplace = marketplacePlugins.map { it.second.name }.sorted()
        val fromDisk = (skillsRoot.listFiles() ?: emptyArray())
            .filter { it.resolve(".claude-plugin/plugin.json").isFile }
            .map { it.name }.sorted()
        println("agent-plugin manifest inventory: $fromMarketplace")
        // A plugin in only the marketplace, or only the directory tree, fails this assertion.
        // Every plugin appears in both.
        fromDisk shouldContainExactly fromMarketplace
    }

    marketplacePlugins.forEach { (name, dir) ->
        context("plugin '$name'") {
            val claude = obj(dir.resolve(".claude-plugin/plugin.json"))
            val rootFile = dir.resolve("plugin.json")

            test("has a root (agent-plugins) plugin.json") {
                withClue("expected an agent-plugins manifest at ${rootFile.relativeTo(skillsRoot)}") {
                    rootFile.isFile shouldBe true
                }
            }

            if (rootFile.isFile) {
                val root = obj(rootFile)

                test("\$schema targets agent-plugins v1.0.0") {
                    root["\$schema"]?.stringOrNull() shouldBe SCHEMA_URL
                }

                test("name equals the directory and the Claude name, and matches the schema rule") {
                    val n = root["name"]?.stringOrNull()
                    n.shouldNotBeNull()
                    n shouldBe dir.name
                    n shouldBe claude["name"]?.stringOrNull()
                    withClue("name '$n' must match the published plugin.schema.json pattern") {
                        NAME_REGEX.matches(n) shouldBe true
                    }
                    n.length shouldBeGreaterThanOrEqual NAME_LENGTH.first
                    (n.length <= NAME_LENGTH.last) shouldBe true
                }

                test("version is the intended value in BOTH manifests (lockstep + value guard)") {
                    val expected = EXPECTED_VERSION[name]
                        ?: error("no EXPECTED_VERSION pinned for plugin '$name'")
                    root["version"]?.stringOrNull() shouldBe expected
                    claude["version"]?.stringOrNull() shouldBe expected
                }

                test("description/keywords/author mirror the Claude manifest (anti-drift)") {
                    for (field in listOf("description", "keywords", "author")) {
                        withClue("field '$field' must match .claude-plugin/plugin.json") {
                            root[field]?.render() shouldBe claude[field]?.render()
                        }
                    }
                }

                test("manifest is closed: keys ⊆ allowed, \$schema present, no dependencies") {
                    val keys = root.entries.map { it.first }.toSet()
                    withClue("unexpected top-level key(s): ${keys - ALLOWED_FIELDS}") {
                        (keys - ALLOWED_FIELDS).isEmpty() shouldBe true
                    }
                    ("\$schema" in keys) shouldBe true
                    // `dependencies` belongs to the Claude manifest only, so the root manifest must not carry it.
                    ("dependencies" in keys) shouldBe false
                }
            }
        }
    }
})
