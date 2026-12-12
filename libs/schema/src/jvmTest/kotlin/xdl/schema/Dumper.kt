package xdl.schema

import xdl.text.Loc
import xdl.text.SourceMap
import xdl.schema.ast.BodyBlock
import xdl.schema.ast.BoolLiteral
import xdl.schema.ast.ComparisonOp
import xdl.schema.ast.ComparisonPredicate
import xdl.schema.ast.DocComment
import xdl.schema.ast.ExtensionDecl
import xdl.schema.ast.FloatLiteral
import xdl.schema.ast.ImportDecl
import xdl.schema.ast.IntLiteral
import xdl.schema.ast.ListType
import xdl.schema.ast.LiteralValue
import xdl.schema.ast.MapType
import xdl.schema.ast.MatchesPredicate
import xdl.schema.ast.PackageDecl
import xdl.schema.ast.Predicate
import xdl.schema.ast.PredicateSubject
import xdl.schema.ast.PrimitiveType
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.QualifiedName
import xdl.schema.ast.RangeMembershipPredicate
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.RefinedType
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.SetMembershipPredicate
import xdl.schema.ast.StringLiteral
import xdl.schema.ast.SymbolLiteral
import xdl.schema.ast.RootDecl
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TraitDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeExpr
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionBranch
import xdl.schema.ast.UnionType

/**
 * The text form of a [SchemaFile] that a valid golden scenario holds under `ast:`, in the YAML files of
 * `libs/schema-fixtures/src/main/resources/schema-scenarios/`. [GoldenSpec] compares it with the scenario, and
 * [SnapshotRefinements] prints it for a new scenario. The format:
 * - one node per line, `<NodeKind> [fields] @line:column`, indented by two spaces per level;
 * - a `closed` declaration with the modifier before its kind, as in `closed Root "Foo" @1:1`;
 * - the text of a [`///` run][DocComment] as one line per line of the run, each after a `|`;
 * - a string in `"…"`, with Kotlin's escapes;
 * - no section for an empty list, such as the docs or the traits. A new list property of an AST node then changes
 *   only the dumps where the list is not empty.
 */
object Dumper {
    fun dump(file: SchemaFile, sourceMap: SourceMap): String {
        val out = StringBuilder()
        val w = Writer(out, sourceMap)
        w.line("SchemaFile", emptyList(), file.loc)
        w.indent {
            file.pkg?.let { dumpPackage(w, it) }
            file.imports.forEach { dumpImport(w, it) }
            file.decls.forEach { dumpTopLevel(w, it) }
        }
        return out.toString()
    }

    private fun dumpPackage(w: Writer, pkg: PackageDecl) {
        w.line("Package", listOf(quote(qnameText(pkg.name))), pkg.loc)
    }

    private fun dumpImport(w: Writer, imp: ImportDecl) {
        w.line("Import", listOf(quote(qnameText(imp.name))), imp.loc)
    }

    private fun dumpTopLevel(w: Writer, decl: TopLevelDecl) {
        when (decl) {
            is RootDecl -> {
                w.line(closedPrefix(decl.closed) + "Root", listOf(quote(decl.name.name)), decl.loc)
                w.indent {
                    dumpDocs(w, decl.docs)
                    dumpTraits(w, decl.traits)
                    dumpBody(w, decl.root)
                }
            }
            is RecordDecl -> {
                w.line(closedPrefix(decl.closed) + "Record", listOf(quote(decl.name.name)), decl.loc)
                w.indent {
                    dumpDocs(w, decl.docs)
                    dumpTraits(w, decl.traits)
                    decl.properties.forEach { dumpProperty(w, it) }
                }
            }
            is TraitDecl -> {
                w.line(closedPrefix(decl.closed) + "Trait", listOf(quote(decl.name.name)), decl.loc)
                w.indent {
                    dumpDocs(w, decl.docs)
                    decl.properties.forEach { dumpProperty(w, it) }
                }
            }
            is ExtensionDecl -> {
                w.line(closedPrefix(decl.closed) + "Extension", listOf(quote(decl.name.name)), decl.loc)
                w.indent {
                    dumpDocs(w, decl.docs)
                    dumpTraits(w, decl.traits)
                    w.section("targetTraits") {
                        decl.targetTraits.forEach { dumpType(w, it) }
                    }
                    dumpBody(w, decl.root)
                }
            }
            is TypeAliasDecl -> {
                w.line("TypeAlias", listOf(quote(decl.name.name)), decl.loc)
                w.indent {
                    dumpDocs(w, decl.docs)
                    dumpType(w, decl.type)
                }
            }
        }
    }

    private fun closedPrefix(closed: Boolean): String = if (closed) "closed " else ""

    private fun dumpTraits(w: Writer, traits: List<TypeRef>) {
        if (traits.isEmpty()) return
        w.section("traits") {
            traits.forEach { dumpType(w, it) }
        }
    }

    private fun dumpBody(w: Writer, body: BodyBlock) {
        w.line("Body", listOf(quote(body.blockName.name)), body.loc)
        w.indent {
            body.properties.forEach { dumpProperty(w, it) }
        }
    }

    private fun dumpProperty(w: Writer, prop: PropertyDecl) {
        val fields = buildList {
            add(quote(prop.name.name))
            if (prop.optional) add("optional")
        }
        w.line("Property", fields, prop.loc)
        w.indent {
            dumpDocs(w, prop.docs)
            dumpType(w, prop.type)
            prop.default?.let {
                w.section("default") { dumpLiteral(w, it) }
            }
        }
    }

    private fun dumpType(w: Writer, type: TypeExpr) {
        when (type) {
            is PrimitiveType -> w.line("Primitive", listOf(type.kind.name), type.loc)
            is TypeRef -> w.line("Ref", listOf(quote(qnameText(type.name))), type.loc)
            is ListType -> {
                w.line("List", emptyList(), type.loc)
                w.indent { dumpType(w, type.element) }
            }
            is MapType -> {
                w.line("Map", emptyList(), type.loc)
                w.indent {
                    w.section("key") { dumpType(w, type.key) }
                    w.section("value") { dumpType(w, type.value) }
                }
            }
            is UnionType -> {
                w.line("Union", emptyList(), type.loc)
                w.indent { type.branches.forEach { dumpBranch(w, it) } }
            }
            is RefinedType -> {
                w.line("Refinement", emptyList(), type.loc)
                w.indent {
                    dumpType(w, type.base)
                    dumpPredicate(w, type.predicate)
                }
            }
        }
    }

    private fun dumpPredicate(w: Writer, p: Predicate) {
        when (p) {
            is ComparisonPredicate -> {
                val subj = subjectText(p.subject)
                val opText = comparisonOpText(p.op)
                w.line("Comparison", listOf(subj, opText), p.loc)
                w.indent { dumpLiteral(w, p.value) }
            }
            is RangeMembershipPredicate -> {
                val subj = subjectText(p.subject)
                w.line("RangeMembership", listOf(subj), p.loc)
                w.indent {
                    w.section("lo") { dumpLiteral(w, p.lo) }
                    w.section("hi") { dumpLiteral(w, p.hi) }
                }
            }
            is SetMembershipPredicate -> {
                w.line("SetMembership", emptyList(), p.loc)
                w.indent { p.values.forEach { dumpLiteral(w, it) } }
            }
            is MatchesPredicate -> {
                w.line("Matches", listOf(quote(p.pattern.value)), p.loc)
            }
        }
    }

    private fun subjectText(subject: PredicateSubject): String = when (subject) {
        PredicateSubject.Value -> RefinementKeyword.IT
        PredicateSubject.Length -> RefinementKeyword.LENGTH
    }

    private fun comparisonOpText(op: ComparisonOp): String = when (op) {
        ComparisonOp.EQ -> "=="
        ComparisonOp.NEQ -> "!="
        ComparisonOp.LT -> "<"
        ComparisonOp.LE -> "<="
        ComparisonOp.GT -> ">"
        ComparisonOp.GE -> ">="
    }

    private fun dumpBranch(w: Writer, branch: UnionBranch) {
        w.line("Branch", emptyList(), branch.loc)
        w.indent {
            dumpDocs(w, branch.docs)
            dumpType(w, branch.type)
        }
    }

    private fun dumpLiteral(w: Writer, lit: LiteralValue) {
        when (lit) {
            is BoolLiteral -> w.line("BoolLiteral", listOf(lit.value.toString()), lit.loc)
            is IntLiteral -> w.line("IntLiteral", listOf(lit.value.toString()), lit.loc)
            is FloatLiteral -> w.line("FloatLiteral", listOf(lit.value.toString()), lit.loc)
            is StringLiteral -> w.line("StringLiteral", listOf(quote(lit.value)), lit.loc)
            is SymbolLiteral -> w.line("SymbolLiteral", listOf(":" + lit.value), lit.loc)
        }
    }

    private fun dumpDocs(w: Writer, docs: List<DocComment>) {
        if (docs.isEmpty()) return
        w.section("docs") {
            docs.forEach { doc ->
                w.line("Doc", emptyList(), doc.loc)
                w.indent {
                    doc.text.split('\n').forEach { piece ->
                        w.rawLine("| $piece")
                    }
                }
            }
        }
    }

    private fun qnameText(qn: QualifiedName): String =
        qn.parts.joinToString(".") { it.name }

    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
        append('"')
    }

    private class Writer(private val out: StringBuilder, private val sourceMap: SourceMap) {
        private var depth = 0

        fun indent(block: () -> Unit) {
            depth++
            try {
                block()
            } finally {
                depth--
            }
        }

        fun section(name: String, block: () -> Unit) {
            rawLine("$name:")
            indent(block)
        }

        fun line(kind: String, fields: List<String>, loc: Loc) {
            val sb = StringBuilder()
            sb.append(kind)
            for (f in fields) {
                sb.append(' ').append(f)
            }
            sb.append(" @").append(formatLoc(loc))
            rawLine(sb.toString())
        }

        fun rawLine(content: String) {
            repeat(depth) { out.append("  ") }
            out.append(content)
            out.append('\n')
        }

        private fun formatLoc(loc: Loc): String {
            val resolved = sourceMap.resolve(loc)
            return "${resolved.line}:${resolved.column}"
        }
    }
}
