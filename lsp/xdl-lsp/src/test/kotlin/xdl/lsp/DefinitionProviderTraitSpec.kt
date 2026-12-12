package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.lsp.support.buildIndex
import xdl.lsp.support.buildRegistry
import xdl.lsp.support.LspDoc
import xdl.lsp.support.positionToOffset

/**
 * Goto definition through the parse, by [DefinitionProvider], on a property that a trait contributes. In
 * `DefinitionMappingSpec`, the cached tree answers these cursors before the parse is read.
 */
class DefinitionProviderTraitSpec : FunSpec({

    fun gotoLive(xdls: List<LspDoc>, configUri: String, configText: String, line: Int, character: Int): Location? {
        val registry = buildRegistry(xdls)
        val index = buildIndex(xdls)
        val parsed = DataParser.parse(configUri, configText)
        check(parsed is DataParseResult.Valid)
        val offset = positionToOffset(configText, line, character)
        val element = NamedElementFinder.find(parsed.file, offset, parsed.sourceMap, RuleSlots.of(parsed.file, registry, role = null))
            ?: return null
        return DefinitionProvider.compute(element, registry, index)
    }

    test("live goto-def on a root property contributed by a trait lands on the trait's PropertyDecl") {
        val xdls = listOf(
            LspDoc(
                "file:///s.xdls",
                """
                root JavaLibrary with Versioned {
                  javaLib {
                    name: String
                  }
                }

                trait Versioned {
                  version: Int
                }
                """.trimIndent(),
            ),
        )
        val config = """
            javaLib {
              name "x"
              version 17
            }
        """.trimIndent()

        gotoLive(xdls, "file:///app.xdl", config, line = 2, character = 5) shouldBe
            Location("file:///s.xdls", Range(Position(7, 2), Position(7, 9)))
    }

    test("live goto-def on a record property contributed by a trait lands on the trait's PropertyDecl") {
        val xdls = listOf(
            LspDoc(
                "file:///s.xdls",
                """
                root T {
                  t {
                    lib: Library
                  }
                }

                record Library with Versioned {
                  name: String
                }

                trait Versioned {
                  version: Int
                }
                """.trimIndent(),
            ),
        )
        val config = """
            t {
              lib Library {
                name "x"
                version 17
              }
            }
        """.trimIndent()

        gotoLive(xdls, "file:///app.xdl", config, line = 3, character = 6) shouldBe
            Location("file:///s.xdls", Range(Position(11, 2), Position(11, 9)))
    }
})
