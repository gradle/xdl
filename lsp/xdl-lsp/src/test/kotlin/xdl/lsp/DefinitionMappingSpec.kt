package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.lsp.support.ExpectedDefinition
import xdl.lsp.support.LspScenarioLoader
import xdl.lsp.support.buildIndex
import xdl.lsp.support.buildRegistry
import xdl.eval.XdlsDocResolver
import xdl.lsp.support.cacheFirstXdl
import xdl.lsp.support.positionToOffset
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser

/**
 * The definition at the cursor of each scenario of `lsp-scenarios/` that has `expectedDefinition:`. In a `.xdl`, the
 * evaluated tree answers before the parse ([cacheFirstXdl]).
 */
class DefinitionMappingSpec : FunSpec({
    LspScenarioLoader.loadAll()
        .filter { it.expectedDefinition != null && it.cursor != null }
        .forEach { scenario ->
            test("${scenario.file}: ${scenario.name}") {
                val xdlsDocs = scenario.docs.filter { it.uri.endsWith(".xdls") }
                val registry = buildRegistry(xdlsDocs)
                val index = buildIndex(xdlsDocs)
                val cursor = scenario.cursor!!
                val cursorDoc = scenario.docs.first { it.uri == cursor.uri }
                val cursorOffset = positionToOffset(cursorDoc.text, cursor.position.line, cursor.position.character)
                val location = if (cursor.uri.endsWith(".xdls")) {
                    val parsed = SchemaParser.parse(cursorDoc.uri, cursorDoc.text)
                    check(parsed is SchemaParseResult.Valid)
                    val docRefs = XdlsDocResolver(registry).resolveDocument(cursorDoc.uri, parsed.file, parsed.sourceMap)
                    val element =
                        SchemaNamedElementFinder.find(parsed.file, cursorOffset, parsed.sourceMap, docRefs)
                    element?.let { SchemaDefinitionProvider.compute(it, parsed.file, index) }
                } else {
                    val parsed = DataParser.parse(cursorDoc.uri, cursorDoc.text)
                    check(parsed is DataParseResult.Valid)
                    cacheFirstXdl(
                        registry, index, parsed, cursorOffset,
                        fromCache = { found, _, idx -> EffectiveValueDefinition.compute(found, idx) },
                        fromLive = { element, idx -> DefinitionProvider.compute(element, registry, idx) },
                    )
                }

                when (val expected = scenario.expectedDefinition!!) {
                    ExpectedDefinition.None -> location.shouldBeNull()
                    is ExpectedDefinition.Some -> {
                        location shouldBe org.eclipse.lsp4j.Location(
                            expected.uri,
                            org.eclipse.lsp4j.Range(
                                org.eclipse.lsp4j.Position(expected.range[0], expected.range[1]),
                                org.eclipse.lsp4j.Position(expected.range[2], expected.range[3]),
                            )
                        )
                    }
                }
            }
        }
})
