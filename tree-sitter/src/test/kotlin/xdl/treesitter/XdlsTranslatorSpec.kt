package xdl.treesitter

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The S-expressions [XdlsTranslator] writes for short schema sources, checked with no `tree-sitter` CLI.
 * [TreeSitterIntegrationSpec] compares the corpus with the parse of the grammar.
 */
class XdlsTranslatorSpec : FunSpec({
    test("empty source") {
        XdlsTranslator.translate("") shouldBe "(source_file)"
    }

    test("root with empty body") {
        val source = """
            root Foo {
              bar {
              }
            }
        """.trimIndent()
        XdlsTranslator.translate(source) shouldBe """
            (source_file
              (root_decl
                name: (identifier)
                body: (body_block
                  name: (identifier))))
        """.trimIndent()
    }

    test("the closed modifier leaves the S-expression identical to the open form") {
        // See `closedModifier` in `tree-sitter/tree-sitter-xdls/grammar.js`.
        val closed = XdlsTranslator.translate(
            """
            closed root Foo {
              bar {
              }
            }
            """.trimIndent(),
        )
        val open = XdlsTranslator.translate(
            """
            root Foo {
              bar {
              }
            }
            """.trimIndent(),
        )
        closed shouldBe open
        closed shouldBe """
            (source_file
              (root_decl
                name: (identifier)
                body: (body_block
                  name: (identifier))))
        """.trimIndent()
    }

    test("record with two properties") {
        val source = """
            record Pizza {
              name: String
              count: Int
            }
        """.trimIndent()
        XdlsTranslator.translate(source) shouldBe """
            (source_file
              (record_decl
                name: (identifier)
                (property_decl
                  name: (identifier)
                  type: (primitive_type))
                (property_decl
                  name: (identifier)
                  type: (primitive_type))))
        """.trimIndent()
    }

    test("type alias with union of primitives") {
        val source = "type Either = String | Int"
        XdlsTranslator.translate(source) shouldBe """
            (source_file
              (type_alias_decl
                name: (identifier)
                type: (union_type
                  (union_branch
                    (primitive_type))
                  (union_branch
                    (primitive_type)))))
        """.trimIndent()
    }

    test("property with default value") {
        val source = """
            record R {
              x: Int = 42
            }
        """.trimIndent()
        XdlsTranslator.translate(source) shouldBe """
            (source_file
              (record_decl
                name: (identifier)
                (property_decl
                  name: (identifier)
                  type: (primitive_type)
                  default: (int_literal))))
        """.trimIndent()
    }

    test("doc comment on top-level decl appears as sibling of decl") {
        val source = """
            /// A pizza.
            record Pizza {
              name: String
            }
        """.trimIndent()
        // For the position of the `doc_comment`, see `emit(file: SchemaFile)` in `XdlsTranslator`.
        XdlsTranslator.translate(source) shouldBe """
            (source_file
              (doc_comment)
              (record_decl
                name: (identifier)
                (property_decl
                  name: (identifier)
                  type: (primitive_type))))
        """.trimIndent()
    }
})
