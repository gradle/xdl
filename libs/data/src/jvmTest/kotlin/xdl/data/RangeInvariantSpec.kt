package xdl.data

import io.kotest.core.spec.style.FunSpec
import xdl.data.ast.AnonymousBlock
import xdl.data.ast.BoolValue
import xdl.data.ast.ConfigFile
import xdl.data.ast.ConfigNode
import xdl.data.ast.DocComment
import xdl.data.ast.FloatValue
import xdl.data.ast.Identifier
import xdl.data.ast.IdentifierValue
import xdl.data.ast.IntValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapEntry
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.QualifiedName
import xdl.data.ast.StringValue
import xdl.data.ast.SymbolValue
import xdl.data.ast.Value

/**
 * The ranges of the AST of each valid golden scenario. The range of each node lies in the source,
 * `0 <= loc <= endLoc <= sourceLength`, and in the range of its parent. The test checks a [`///` run][DocComment]
 * against the source only ([docOf]).
 */
class RangeInvariantSpec : FunSpec({
    ScenarioLoader.loadAll()
        .filter { it.expected is Scenario.Ast }
        .forEach { scenario ->
            test("${scenario.file}: ${scenario.name}") {
                val parsed = Parser.parse(scenario.file, scenario.source)
                check(parsed is ParseResult.Valid) {
                    "scenario was tagged Ast but parser returned $parsed"
                }
                val sourceLength = scenario.source.length
                walk(parsed.file, sourceLength, parent = null, isDocChild = false, scenario)
            }
        }
})

private fun walk(
    node: ConfigNode,
    sourceLength: Int,
    parent: ConfigNode?,
    isDocChild: Boolean,
    scenario: Scenario,
) {
    val ctx = "${scenario.file}: ${scenario.name}: ${node::class.simpleName}@${node.loc}"
    require(node.loc >= 0) { "$ctx — loc < 0" }
    require(node.loc <= node.endLoc) { "$ctx — loc (${node.loc}) > endLoc (${node.endLoc})" }
    require(node.endLoc <= sourceLength) {
        "$ctx — endLoc (${node.endLoc}) > sourceLength ($sourceLength)"
    }
    if (parent != null && !isDocChild) {
        require(parent.loc <= node.loc) {
            "$ctx — parent.loc (${parent.loc}) > child.loc (${node.loc})"
        }
        require(node.endLoc <= parent.endLoc) {
            "$ctx — child.endLoc (${node.endLoc}) > parent.endLoc (${parent.endLoc})"
        }
    }
    docOf(node)?.let { walk(it, sourceLength, node, isDocChild = true, scenario) }
    children(node).forEach { walk(it, sourceLength, node, isDocChild = false, scenario) }
}

/** The `///` run of [node], which the test does not check against its range; see [DocComment] for where it lies. */
private fun docOf(node: ConfigNode): DocComment? = when (node) {
    is Value -> node.docComment
    is PropertyAssignment -> node.docComment
    is MapEntry -> node.docComment
    is ConfigFile,
    is QualifiedName,
    is Identifier,
    is DocComment,
    -> null
}

/** The child nodes of [node], except its `///` run ([docOf]). */
private fun children(node: ConfigNode): List<ConfigNode> = when (node) {
    is ConfigFile -> node.bodies
    is QualifiedName -> node.parts
    is NamedBlock -> node.head + node.properties
    is AnonymousBlock -> node.properties
    is PropertyAssignment -> listOf(node.name, node.value)
    is ListValue -> node.elements
    is MapValue -> node.entries
    is MapEntry -> listOf(node.key, node.value)
    is BoolValue,
    is IntValue,
    is FloatValue,
    is StringValue,
    is SymbolValue,
    is IdentifierValue,
    is Identifier,
    is DocComment,
    -> emptyList()
}
