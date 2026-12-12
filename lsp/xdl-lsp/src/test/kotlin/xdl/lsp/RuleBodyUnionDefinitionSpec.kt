package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Range
import xdl.lsp.support.crossFileFixture
import xdl.lsp.support.offsetToPosition

/**
 * The definition of a value in a `[default]` rule body ([EffectiveValueDefinition]). A union-typed value goes to the
 * declaration of the branch it resolves to, by structural inference or by a typed record head, as in a configuration.
 * The rule head goes to the declaration it names, and a trait intersection to the trait of the component under the
 * cursor.
 */
class RuleBodyUnionDefinitionSpec : FunSpec({

    val schemaUri = "file:///s.xdls"
    val configUri = "file:///app.xdl"

    val schema = """
        package demo

        record Library {
          group: String
          name: String
          version: VersionNotation?
        }

        type LibraryNotation = String | Library

        record VersionRef {
          ref: String
        }

        type VersionNotation = String | VersionRef

        record Dependency {
          on: Symbol
        }

        type DependencyNotation = Symbol | Dependency

        trait Component
        trait Testable

        root VersionCatalog with Component & Testable {
          versionCatalog {
            notation: LibraryNotation?
            dep: DependencyNotation?
          }
        }

        root Host {
          host {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    // The tests find each cursor by a search of this text, its indentation included.
    val config = """
        host {
          defaults [
            versionCatalog {
              notation {
                group "org.codehaus.groovy"
              }
            }
            versionCatalog {
              notation {
                version { ref "groovy" }
              }
            }
            versionCatalog {
              dep Dependency { on :foo }
            }
            Component & Testable {
            }
          ]
        }
    """.trimIndent() + "\n"

    fun fixture() = crossFileFixture(schemaUri to schema, configUri to config, withDefaults = true)

    fun definitionAt(cursor: Int): Pair<FoundNode?, Location?> {
        val fx = fixture()
        val definition = fx.effectiveDefinitions.getValue(configUri)
        val found = EffectiveValueFinder.find(definition, cursor)
        return found to found?.let { EffectiveValueDefinition.compute(it, fx.index) }
    }

    /**
     * The location of [name] in the declaration that [keyword] opens, such as `record Library`. The search includes
     * the keyword, so that an earlier mention of the name, such as a branch of a union, does not match.
     */
    fun declLocation(keyword: String, name: String): Location {
        val idx = schema.indexOf("$keyword $name")
        check(idx >= 0) { "'$keyword $name' not found in schema" }
        val nameIdx = idx + keyword.length + 1
        return Location(schemaUri, Range(offsetToPosition(schema, nameIdx), offsetToPosition(schema, nameIdx + name.length)))
    }

    /**
     * The location of the name of the property declaration [name], at the indentation of two spaces, the depth of
     * every record body in [schema].
     */
    fun propLocation(name: String): Location {
        val idx = schema.indexOf("\n  $name:")
        check(idx >= 0) { "property '$name' not found in schema" }
        val nameIdx = idx + 3
        return Location(schemaUri, Range(offsetToPosition(schema, nameIdx), offsetToPosition(schema, nameIdx + name.length)))
    }

    test("a typed-record head inside a rule body resolves via RecordName to the record's declaration") {
        val cursor = config.indexOf("Dependency { on") + 1
        val (found, location) = definitionAt(cursor)
        found.shouldBeInstanceOf<FoundNode.RecordName>()
        location shouldBe declLocation("record", "Dependency")
    }

    test("an anonymous record resolved by structural inference navigates via its opening brace (RecordOpening)") {
        // An anonymous record, whose branch structural inference selects.
        val cursor = config.indexOf("notation {\n        group") + "notation ".length
        val (found, location) = definitionAt(cursor)
        found.shouldBeInstanceOf<FoundNode.RecordOpening>()
        location shouldBe declLocation("record", "Library")
    }

    test("a property inside that structurally-inferred rule-body record still resolves (pre-existing path)") {
        val cursor = config.indexOf("group \"org.codehaus.groovy\"") + 1
        val (found, location) = definitionAt(cursor)
        found.shouldBeInstanceOf<FoundNode.Property>().property.name shouldBe "group"
        location shouldBe propLocation("group")
    }

    test("a union value nested deeper inside the rule body resolves via structural inference too") {
        val cursor = config.indexOf("version { ref") + "version ".length
        val (found, location) = definitionAt(cursor)
        found.shouldBeInstanceOf<FoundNode.RecordOpening>()
        location shouldBe declLocation("record", "VersionRef")
    }

    test("a property inside the deeply nested structurally-inferred record still resolves") {
        val cursor = config.indexOf("ref \"groovy\"") + 1
        val (found, location) = definitionAt(cursor)
        found.shouldBeInstanceOf<FoundNode.Property>().property.name shouldBe "ref"
        location shouldBe propLocation("ref")
    }

    test("the rule head (single identifier) navigates to the root's declaration") {
        val cursor = config.indexOf("versionCatalog {\n      dep") + 1
        val (found, location) = definitionAt(cursor)
        found.shouldBeInstanceOf<FoundNode.DefaultsEntryHead>()
        location shouldBe declLocation("root", "VersionCatalog")
    }

    test("the rule head (trait intersection) navigates to the trait of the component under the cursor") {
        val first = config.indexOf("Component & Testable") + 1
        definitionAt(first).let { (found, location) ->
            found.shouldBeInstanceOf<FoundNode.DefaultsEntryHead>()
            location shouldBe declLocation("trait", "Component")
        }
        val second = config.indexOf("Testable {") + 1
        definitionAt(second).let { (found, location) ->
            found.shouldBeInstanceOf<FoundNode.DefaultsEntryHead>()
            location shouldBe declLocation("trait", "Testable")
        }
    }
})
