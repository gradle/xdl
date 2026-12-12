package xdl.treesitter

/**
 * A node of the S-expression that a translator writes into a [corpus block][CorpusWriter], which `tree-sitter test`
 * compares with the S-expression of the grammar's parse. A [Sexp] is a named node, since that S-expression has no
 * anonymous node, such as the `{` of a block.
 */
data class Sexp(
    val name: String,
    val field: String? = null,
    val children: List<Sexp> = emptyList(),
)

/** The text of [node] in the S-expression format of a corpus block. */
fun format(node: Sexp): String = buildString { formatInto(this, node, 0) }

private fun formatInto(sb: StringBuilder, node: Sexp, depth: Int) {
    if (node.field != null) sb.append(node.field).append(": ")
    sb.append('(').append(node.name)
    for (child in node.children) {
        sb.append('\n')
        sb.append("  ".repeat(depth + 1))
        formatInto(sb, child, depth + 1)
    }
    sb.append(')')
}

internal fun identifier(field: String? = null) = Sexp("identifier", field = field)

/**
 * The node name of the string literal at [loc] in [source]. Each grammar has a node for a raw and for a regular string
 * literal, where the AST has one for both, [xdl.schema.ast.StringLiteral] and [xdl.data.ast.StringValue].
 */
internal fun stringLiteralNodeName(source: String, loc: Int): String =
    if (source.startsWith("r\"", loc)) "raw_string_literal" else "string_literal"

/**
 * One `(doc_comment)` for each line of [text], the text of a `///` run, which the AST holds as one
 * [xdl.schema.ast.DocComment] or [xdl.data.ast.DocComment]. Each grammar has a `doc_comment` token for each line, for
 * the reason at `doc_comment` in `tree-sitter/tree-sitter-xdls/grammar.js`.
 *
 * TODO: Give a run with `\r\n` line endings one node for each of its lines. Today such a run gets one node more than
 * its lines. [text] keeps the `\r` of each line, and `lines()` reads the `\r` at the end of [text] as a line break.
 */
internal fun docCommentLines(text: String): List<Sexp> = text.lines().map { Sexp("doc_comment") }
