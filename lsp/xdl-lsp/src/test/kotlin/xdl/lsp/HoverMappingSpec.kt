package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.DefaultsEnvironment
import xdl.lsp.support.ExpectedHover
import xdl.lsp.support.LspScenarioLoader
import xdl.lsp.support.buildIndex
import xdl.lsp.support.buildRegistry
import xdl.eval.XdlsDocResolver
import xdl.lsp.support.cacheFirstXdl
import xdl.lsp.support.positionToOffset
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser

/**
 * The hover at the cursor of each golden scenario of the language server (`lsp-scenarios/`) that has an expected
 * hover. In a configuration, the hover reads the cached tree first, as the server does.
 */
class HoverMappingSpec : FunSpec({
    LspScenarioLoader.loadAll()
        .filter { it.expectedHover != null && it.cursor != null }
        .forEach { scenario ->
            test("${scenario.file}: ${scenario.name}") {
                val xdlsDocs = scenario.docs.filter { it.uri.endsWith(".xdls") }
                val registry = buildRegistry(xdlsDocs)
                val index = buildIndex(xdlsDocs)
                val cursor = scenario.cursor!!
                val cursorDoc = scenario.docs.first { it.uri == cursor.uri }
                val cursorOffset = positionToOffset(cursorDoc.text, cursor.position.line, cursor.position.character)
                val hover = if (cursor.uri.endsWith(".xdls")) {
                    val parsed = SchemaParser.parse(cursorDoc.uri, cursorDoc.text)
                    check(parsed is SchemaParseResult.Valid) { "test doc must parse cleanly for hover" }
                    val docRefs = XdlsDocResolver(registry).resolveDocument(cursorDoc.uri, parsed.file, parsed.sourceMap)
                    val element =
                        SchemaNamedElementFinder.find(parsed.file, cursorOffset, parsed.sourceMap, docRefs)
                    element?.let { SchemaHoverProvider.compute(it, parsed.file, index, registry) }
                } else {
                    val parsed = DataParser.parse(cursorDoc.uri, cursorDoc.text)
                    check(parsed is DataParseResult.Valid) { "test doc must parse cleanly for hover" }
                    cacheFirstXdl(
                        registry, index, parsed, cursorOffset,
                        // The hover of an extension activation reads its `applies to` line from the registry, which the
                        // server passes too.
                        fromCache = { found, sm, idx -> EffectiveValueHover.compute(found, sm, idx, DefaultsEnvironment.EMPTY, registry) },
                        fromLive = { element, idx -> HoverProvider.compute(element, registry, idx) },
                    )
                }

                when (val expected = scenario.expectedHover!!) {
                    ExpectedHover.None -> hover.shouldBeNull()
                    is ExpectedHover.Some -> {
                        hover shouldBe org.eclipse.lsp4j.Hover(
                            org.eclipse.lsp4j.MarkupContent(org.eclipse.lsp4j.MarkupKind.MARKDOWN, expected.contents),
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
