package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import xdl.eval.QName
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildRegistry
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser
import xdl.schema.ast.ExtensionDecl

/**
 * The `applies to` line of an extension's hover ([SchemaDecls.formatExtensionHover]) with no registry, with a
 * registry that does not hold the extension, with one that holds it, and for an extension that applies to no body.
 * The hover scenarios build a registry that holds each declaration of the scenario, so they reach only the last two.
 *
 * The hover leaves the line out in the first two cases. There, `applies to: nothing` would state that the extension
 * applies to no body, and the registry of another universe would describe a schema that the author is not editing.
 */
class SchemaDeclsSpec : FunSpec({

    val source = """
        trait Hooked

        root Web with Hooked {
          webApp {
          }
        }

        extension Audit for Hooked {
          audit {
          }
        }
    """.trimIndent() + "\n"

    fun auditDecl(): ExtensionDecl {
        val parsed = SchemaParser.parse("file:///s.xdls", source)
        check(parsed is SchemaParseResult.Valid) { "fixture schema must parse cleanly" }
        return parsed.file.decls.filterIsInstance<ExtensionDecl>().single()
    }

    val qname = QName(listOf("Audit"))

    test("a null registry omits the applies-to line but keeps the clause as written") {
        val hover = SchemaDecls.formatDeclHover(qname, auditDecl(), registry = null)
        hover shouldBe "**Audit** (extension)\n\n- for `Hooked`"
    }

    test("a registry that does not know the extension omits the applies-to line") {
        // A stand-in for the registry of a universe whose build failed, which holds no declaration.
        val foreign = buildRegistry(listOf(LspDoc("file:///other.xdls", "trait Elsewhere\n")))
        val hover = SchemaDecls.formatDeclHover(qname, auditDecl(), foreign)
        hover shouldBe "**Audit** (extension)\n\n- for `Hooked`"
    }

    test("the matching registry supplies the applies-to line") {
        val registry = buildRegistry(listOf(LspDoc("file:///s.xdls", source)))
        val hover = SchemaDecls.formatDeclHover(qname, auditDecl(), registry)
        hover shouldBe "**Audit** (extension)\n\n- for `Hooked`\n- applies to: `webApp`"
    }

    test("an extension no non-closed body carries renders applies to nothing, not an omission") {
        val dead = """
            trait Hooked

            extension Audit for Hooked {
              audit {
              }
            }
        """.trimIndent() + "\n"
        val parsed = SchemaParser.parse("file:///dead.xdls", dead)
        check(parsed is SchemaParseResult.Valid) { "fixture schema must parse cleanly" }
        val decl = parsed.file.decls.filterIsInstance<ExtensionDecl>().single()
        val hover = SchemaDecls.formatDeclHover(qname, decl, buildRegistry(listOf(LspDoc("file:///dead.xdls", dead))))
        hover shouldContain "- applies to: nothing"
        hover shouldNotContain "- applies to: `"
    }
})
