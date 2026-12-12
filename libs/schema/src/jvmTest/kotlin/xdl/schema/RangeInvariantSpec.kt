package xdl.schema

import io.kotest.core.spec.style.FunSpec
import xdl.schema.ast.BodyBlock
import xdl.schema.ast.BoolLiteral
import xdl.schema.ast.ComparisonPredicate
import xdl.schema.ast.DocComment
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.FloatLiteral
import xdl.schema.ast.Identifier
import xdl.schema.ast.ImportDecl
import xdl.schema.ast.IntLiteral
import xdl.schema.ast.ListType
import xdl.schema.ast.MapType
import xdl.schema.ast.MatchesPredicate
import xdl.schema.ast.PackageDecl
import xdl.schema.ast.PrimitiveType
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.QualifiedName
import xdl.schema.ast.RangeMembershipPredicate
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.RefinedType
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.SchemaNode
import xdl.schema.ast.SetMembershipPredicate
import xdl.schema.ast.StringLiteral
import xdl.schema.ast.SymbolLiteral
import xdl.schema.ast.RootDecl
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionBranch
import xdl.schema.ast.UnionType

/**
 * The ranges of the AST of each valid golden scenario. The range of each node lies in the source,
 * `0 <= loc <= endLoc <= sourceLength`, and in the range of its parent. The test checks a [`///` run][DocComment]
 * against the source only ([docsOf]).
 */
class RangeInvariantSpec : FunSpec({
    ScenarioLoader.loadAll()
        .filter { it.expected is Scenario.Ast }
        .forEach { scenario ->
            test("${scenario.file}: ${scenario.name}") {
                val parsed = Parser.parse(scenario.file, scenario.schema)
                check(parsed is ParseResult.Valid) {
                    "scenario was tagged Ast but parser returned $parsed"
                }
                val sourceLength = scenario.schema.length
                walk(parsed.file, sourceLength, parent = null, isDocChild = false, scenario)
            }
        }
})

private fun walk(
    node: SchemaNode,
    sourceLength: Int,
    parent: SchemaNode?,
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
    docsOf(node).forEach { doc ->
        walk(doc, sourceLength, node, isDocChild = true, scenario)
    }
    children(node).forEach { child ->
        walk(child, sourceLength, node, isDocChild = false, scenario)
    }
}

/**
 * The [`///` runs][DocComment] of [node], which the test does not check against its range. For where a run lies, see
 * [TopLevelDecl], [PropertyDecl] and [UnionBranch].
 */
private fun docsOf(node: SchemaNode): List<DocComment> = when (node) {
    is TopLevelDecl -> node.docs
    is PropertyDecl -> node.docs
    is UnionBranch -> node.docs
    else -> emptyList()
}

/** The child nodes of [node], except its [`///` runs][DocComment] ([docsOf]). */
private fun children(node: SchemaNode): List<SchemaNode> = when (node) {
    is SchemaFile -> buildList {
        node.pkg?.let { add(it) }
        addAll(node.imports)
        addAll(node.decls)
    }
    is PackageDecl -> listOf(node.name)
    is ImportDecl -> listOf(node.name)
    is RootDecl -> buildList {
        add(node.name)
        addAll(node.traits)
        add(node.root)
    }
    is RecordDecl -> buildList {
        add(node.name)
        addAll(node.traits)
        addAll(node.properties)
    }
    is TraitDecl -> buildList {
        add(node.name)
        addAll(node.properties)
    }
    is ExtensionDecl -> buildList {
        add(node.name)
        addAll(node.traits)
        addAll(node.targetTraits)
        add(node.root)
    }
    is TypeAliasDecl -> listOf(node.name, node.type)
    is BodyBlock -> buildList {
        add(node.blockName)
        addAll(node.properties)
    }
    is PropertyDecl -> buildList {
        add(node.name)
        add(node.type)
        node.default?.let { add(it) }
    }
    is QualifiedName -> node.parts
    is TypeRef -> listOf(node.name)
    is ListType -> listOf(node.element)
    is MapType -> listOf(node.key, node.value)
    is UnionType -> node.branches
    is UnionBranch -> listOf(node.type)
    is RefinedType -> listOf(node.base, node.predicate)
    is ComparisonPredicate -> listOf(node.value)
    is RangeMembershipPredicate -> listOf(node.lo, node.hi)
    is SetMembershipPredicate -> node.values
    is MatchesPredicate -> listOf(node.pattern)
    is Identifier,
    is DocComment,
    is PrimitiveType,
    is BoolLiteral,
    is IntLiteral,
    is FloatLiteral,
    is StringLiteral,
    is SymbolLiteral,
    -> emptyList()
}
