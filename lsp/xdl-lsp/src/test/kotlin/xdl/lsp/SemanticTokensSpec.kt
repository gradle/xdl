package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.eval.XdlsDocResolver
import xdl.lsp.support.ExpectedSemanticToken
import xdl.lsp.support.buildRegistry
import xdl.lsp.support.decodeSemanticTokens
import xdl.lsp.support.LspScenarioLoader
import xdl.text.SourceMap

/**
 * The semantic tokens of each scenario that holds `expectedSemanticTokens`, before their encoding, and their round
 * trip through [SemanticTokens.encode]. The other tests check the encoding, and the split of a token that spans lines.
 */
class SemanticTokensSpec : FunSpec({

    LspScenarioLoader.loadAll()
        .filter { it.expectedSemanticTokens != null }
        .forEach { scenario ->
            test("${scenario.file}: ${scenario.name}") {
                val doc = scenario.docs.single()
                val sm = SourceMap.build(doc.text)
                val tokens = if (doc.uri.endsWith(".xdls")) {
                    val parsed = xdl.schema.Parser.parse(doc.uri, doc.text) as? xdl.schema.ParseResult.Valid
                    // The test resolves the doc references against the registry of the document's universe, here the
                    // document only, as `Coordinator.computeSemanticTokens` does.
                    val docRefs = parsed?.let {
                        XdlsDocResolver(buildRegistry(listOf(doc))).resolveDocument(doc.uri, it.file, it.sourceMap)
                    }.orEmpty()
                    SemanticTokens.forXdls(doc.text, sm, parsed, docRefs)
                } else {
                    val parsed = xdl.data.Parser.parse(doc.uri, doc.text)
                    SemanticTokens.forXdl(doc.text, sm, parsed as? xdl.data.ParseResult.Valid)
                }

                val actual = tokens.map { tok ->
                    ExpectedSemanticToken(
                        line = tok.line,
                        character = tok.character,
                        length = tok.length,
                        type = SemanticTokensLegend.tokenTypes[tok.type],
                        modifiers = decodeModifiers(tok.modifiers),
                    )
                }
                actual shouldBe scenario.expectedSemanticTokens

                val encoded = SemanticTokens.encode(tokens)
                val decoded = decodeSemanticTokens(encoded)
                decoded shouldBe tokens
            }
        }

    test("E6: a multi-line ///-run and a multi-line raw string split into one token per line") {
        // See `splitAcrossLines` in `SemanticTokens.kt`.
        val text = "/// line one\n/// line two\n/// line three\n" +
            "t {\n  text r\"raw A\nraw B\nraw C\"\n}\n"
        val sm = SourceMap.build(text)
        val parsed = xdl.data.Parser.parse("app.xdl", text)
        require(parsed is xdl.data.ParseResult.Valid) { "expected a clean parse; got $parsed" }
        val tokens = SemanticTokens.forXdl(text, sm, parsed)

        val decoded = decodeSemanticTokens(SemanticTokens.encode(tokens))
        decoded shouldBe tokens

        // Each token has a length, and its text, read at its position, holds no line break.
        for (tok in tokens) {
            (tok.length > 0) shouldBe true
            val start = sm.offsetOf(tok.line + 1, tok.character + 1)
            text.substring(start, start + tok.length).contains('\n') shouldBe false
        }

        // One `comment` token per line of the `///` run, with the whole text of its line.
        val commentTokens = tokens.filter { SemanticTokensLegend.tokenTypes[it.type] == "comment" }
        commentTokens.map { it.line } shouldBe listOf(0, 1, 2)
        commentTokens.map { it.character } shouldBe listOf(0, 0, 0)
        commentTokens.map { tok ->
            val start = sm.offsetOf(tok.line + 1, tok.character + 1)
            text.substring(start, start + tok.length)
        } shouldBe listOf("/// line one", "/// line two", "/// line three")

        // One `string` token per line that the raw string spans, each with the text of the string on its line.
        val stringTokens = tokens.filter { SemanticTokensLegend.tokenTypes[it.type] == "string" }
        stringTokens.map { it.line } shouldBe listOf(4, 5, 6)
        stringTokens.map { tok ->
            val start = sm.offsetOf(tok.line + 1, tok.character + 1)
            text.substring(start, start + tok.length)
        } shouldBe listOf("r\"raw A", "raw B", "raw C\"")
    }

    test("CRLF: no emitted token piece includes the carriage return") {
        // Lines that end in `\r\n`, in a `///` run and in a raw string (see `splitAcrossLines` in `SemanticTokens.kt`).
        val text = "/// line one\r\n/// line two\r\nt {\r\n  text r\"raw A\r\nraw B\"\r\n}\r\n"
        val sm = SourceMap.build(text)
        val parsed = xdl.data.Parser.parse("app.xdl", text)
        require(parsed is xdl.data.ParseResult.Valid) { "expected a clean parse; got $parsed" }
        val tokens = SemanticTokens.forXdl(text, sm, parsed)

        // No piece covers either character of a line break.
        for (tok in tokens) {
            (tok.length > 0) shouldBe true
            val start = sm.offsetOf(tok.line + 1, tok.character + 1)
            val covered = text.substring(start, start + tok.length)
            covered.contains('\n') shouldBe false
            covered.contains('\r') shouldBe false
        }

        // One piece per line of the `///` run, with the length of the text of its line.
        val commentTokens = tokens.filter { SemanticTokensLegend.tokenTypes[it.type] == "comment" }
        commentTokens.map { it.line } shouldBe listOf(0, 1)
        commentTokens.map { it.length } shouldBe listOf("/// line one".length, "/// line two".length)

        // The first piece of the raw string ends at a line break, and the last at the closing quote.
        val stringTokens = tokens.filter { SemanticTokensLegend.tokenTypes[it.type] == "string" }
        stringTokens.map { it.line } shouldBe listOf(3, 4)
        stringTokens.map { it.length } shouldBe listOf("r\"raw A".length, "raw B\"".length)
    }

    test("encoder yields empty array for empty input") {
        SemanticTokens.encode(emptyList()).toList() shouldBe emptyList()
    }

    test("encoder relative-encodes consecutive same-line tokens") {
        // Two tokens on line 0: at character 0 (length 4, type 0) and character 8 (length 3, type 1).
        val encoded = SemanticTokens.encode(listOf(
            SemanticToken(0, 0, 4, 0),
            SemanticToken(0, 8, 3, 1),
        )).toList()
        encoded shouldBe listOf(0, 0, 4, 0, 0,   // the first token
                                 0, 8, 3, 1, 0)  // the start relative to character 0
    }

    test("encoder relative-encodes line jumps with absolute deltaStart") {
        val encoded = SemanticTokens.encode(listOf(
            SemanticToken(0, 5, 2, 0),
            SemanticToken(2, 4, 3, 1),
        )).toList()
        encoded shouldBe listOf(0, 5, 2, 0, 0,
                                 2, 4, 3, 1, 0)  // a line delta of 2, and the start 4 as an absolute value
    }
})

private fun decodeModifiers(bitmask: Int): List<String> {
    val out = ArrayList<String>()
    for ((i, mod) in SemanticTokensLegend.tokenModifiers.withIndex()) {
        if ((bitmask shr i) and 1 == 1) out.add(mod)
    }
    return out
}
