package xdl.treesitter

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The S-expressions [XdlTranslator] writes for short configuration sources, checked with no `tree-sitter` CLI.
 * [TreeSitterIntegrationSpec] compares the corpus with the parse of the grammar.
 */
class XdlTranslatorSpec : FunSpec({
    test("empty source") {
        XdlTranslator.translate("") shouldBe "(source_file)"
    }

    test("body with a single primitive property") {
        val source = """
            javaLib {
              version 8
            }
        """.trimIndent()
        XdlTranslator.translate(source) shouldBe """
            (source_file
              (named_block
                name: (scope_expr
                  (identifier))
                (property_assignment
                  name: (identifier)
                  value: (int_literal))))
        """.trimIndent()
    }

    test("map with bare identifier keys") {
        val source = """
            foo {
              m [a: 1, b: 2]
            }
        """.trimIndent()
        XdlTranslator.translate(source) shouldBe """
            (source_file
              (named_block
                name: (scope_expr
                  (identifier))
                (property_assignment
                  name: (identifier)
                  value: (map_value
                    (map_entry
                      key: (identifier_value
                        (identifier))
                      value: (int_literal))
                    (map_entry
                      key: (identifier_value
                        (identifier))
                      value: (int_literal))))))
        """.trimIndent()
    }

    test("typed record at value position renders as named_block") {
        val source = """
            foo {
              v This {id :one}
            }
        """.trimIndent()
        XdlTranslator.translate(source) shouldBe """
            (source_file
              (named_block
                name: (scope_expr
                  (identifier))
                (property_assignment
                  name: (identifier)
                  value: (named_block
                    name: (scope_expr
                      (identifier))
                    (property_assignment
                      name: (identifier)
                      value: (symbol_literal))))))
        """.trimIndent()
    }

    test("line comment between properties is interleaved as named_block child") {
        val source = """
            foo {
              a 1
              // a comment
              b 2
            }
        """.trimIndent()
        XdlTranslator.translate(source) shouldBe """
            (source_file
              (named_block
                name: (scope_expr
                  (identifier))
                (property_assignment
                  name: (identifier)
                  value: (int_literal))
                (line_comment)
                (property_assignment
                  name: (identifier)
                  value: (int_literal))))
        """.trimIndent()
    }

    test("line comment between top-level bodies stays at source_file level") {
        val source = """
            a {
            }
            // dividing comment
            b {
            }
        """.trimIndent()
        // See `computeBracketMatches` in `XdlTranslator`.
        XdlTranslator.translate(source) shouldBe """
            (source_file
              (named_block
                name: (scope_expr
                  (identifier)))
              (line_comment)
              (named_block
                name: (scope_expr
                  (identifier))))
        """.trimIndent()
    }
})
