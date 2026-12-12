package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser

/**
 * [ConfigMentions] on a qualified head, which mentions its last segment only, since a package qualifier names a package
 * and not the declaration.
 */
class ConfigMentionsSpec : FunSpec({

    fun mentions(text: String, name: String): Boolean {
        val parsed = Parser.parse("file:///app.xdl", text)
        check(parsed is ParseResult.Valid) { "test source must parse cleanly: $parsed" }
        return ConfigMentions.mentions(parsed.file, name)
    }

    test("a qualified head mentions its last segment, never its package or its dotted form") {
        // A head at each position, a top-level body, a typed-record value and a compound rule element, each with names
        // that no other position spells.
        val text = "a.b.Dep {\n  p c.Rec { x 1 }\n  defaults [\n    d.T & e.U { }\n  ]\n}\n"
        val names = listOf("Dep", "Rec", "T", "U", "p", "a", "b", "c", "d", "e", "a.b.Dep")

        names.associateWith { mentions(text, it) } shouldBe
            names.associateWith { it in setOf("Dep", "Rec", "T", "U", "p") }
    }

    test("a bare head and a map key still match as they always did") {
        val text = "foo {\n  m [\n    groovy-core: \"v\"\n  ]\n  p Dep { x 1 }\n}\n"

        mentions(text, "Dep") shouldBe true
        mentions(text, "groovy-core") shouldBe true
        mentions(text, "nothing") shouldBe false
    }
})
