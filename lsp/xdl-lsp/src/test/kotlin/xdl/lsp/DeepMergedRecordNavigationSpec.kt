package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.lsp.support.crossFileFixture

/**
 * The cursor in a merged record value of a `[K: Record]` map whose leaves come from several contributions
 * (`docs/specs/composable-defaults-spec.md` §7). The tree locates a leaf written in the configuration at its value,
 * and a leaf of a rule is a ghost ([xdl.eval.EffectiveProperty.nameLoc]). A cursor resolves the first, and not the
 * second, whose value is in the rule's document.
 */
class DeepMergedRecordNavigationSpec : FunSpec({

    val schema = """
        package demo
        record Lib { module: String?  ref: String? }
        root T {
          t {
            libs: [String: Lib]?
          }
        }
        root Host {
          host {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    /** A document other than `app.xdl`, whose defaults rule contributes the leaf `ref`. */
    val settingsDoc = """
        host {
          defaults [
            t { libs { put [groovy: { ref "1.0" }] } }
          ]
        }
    """.trimIndent() + "\n"

    /** The configuration, whose leaf `module` of the same key merges with `ref`. */
    val config = """
        t {
          libs { put [groovy: { module "x" }] }
        }
    """.trimIndent() + "\n"

    fun found(cursor: Int) =
        crossFileFixture(
            "file:///s.xdls" to schema,
            "file:///settings.xdl" to settingsDoc,
            "file:///app.xdl" to config,
            withDefaults = true,
        ).effectiveDefinitions.getValue("file:///app.xdl")
            .let { EffectiveValueFinder.find(it, cursor) }

    test("a config-written leaf's VALUE inside a deep-merged [K:Record] entry resolves") {
        val cursor = config.indexOf("\"x\"") + 1
        val primitive = found(cursor).shouldBeInstanceOf<FoundNode.PrimitiveBody>().primitive
        primitive.value.toString() shouldBe "Str(v=x)"
    }

    test("a defaults-contributed sibling leaf in the SAME merged entry stays unreachable (foreign document)") {
        // A cursor at the offset of the value of `ref` in `settingsDoc`.
        val cursor = settingsDoc.indexOf("\"1.0\"") + 1
        found(cursor).shouldBeNull()
    }
})
