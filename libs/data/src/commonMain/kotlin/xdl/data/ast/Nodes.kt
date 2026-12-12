package xdl.data.ast

import xdl.annotations.StableContract
import xdl.text.Loc
import xdl.text.Located

/**
 * A node of the AST of a `.xdl` source, as [xdl.data.Parser] returns it to a module that reads a configuration, with
 * its source span ([Located]).
 */
sealed interface ConfigNode : Located

/** The top node of the AST of one source, whose span is the source. */
@StableContract
data class ConfigFile(
    val bodies: List<NamedBlock>,
    override val loc: Loc,
    override val endLoc: Loc,
) : ConfigNode

/** A name of one segment, as written: a property name, or a segment of a block head. */
data class Identifier(@StableContract val name: String, override val loc: Loc, override val endLoc: Loc) : ConfigNode

/**
 * A component of a block head, a dotted name as written, such as `Dep`, `a.Dep` or `a.b.Dep`
 * (`docs/specs/defaults-as-typed-data.md` §3.1). The type system, not the grammar, resolves a qualified component. It
 * rejects one at a position that does not accept it, as it rejects a compound head ([NamedBlock]).
 *
 * It has the name and the fields of `xdl.schema.ast.QualifiedName`.
 */
data class QualifiedName(
    /** The segments. The parser always builds at least one. */
    val parts: List<Identifier>,
    override val loc: Loc,
    override val endLoc: Loc,
) : ConfigNode {
    val text: String get() = if (parts.size == 1) parts[0].name else parts.joinToString(".") { it.name }

    val isQualified: Boolean get() = parts.size > 1

    /**
     * The last segment, the name without its package, which is a declared name or a block name. The segments before it
     * name a package, not a declaration.
     */
    val last: Identifier get() = parts[parts.size - 1]
}

/**
 * A block head as written, with ` & ` between its components, each in the spelling of [QualifiedName.text]. It is the
 * shared spelling of a head, so that one head reads the same wherever a module writes it.
 *
 * Deliberate: it extends the list, and is not a member of [NamedBlock]. Other modules hold a head as a list of
 * components, with no [NamedBlock] around it.
 */
fun List<QualifiedName>.headText(): String = joinToString(" & ") { it.text }

/**
 * A `///` run: consecutive `///` lines, which the lexer reads as one token. [text] is the Markdown content of its
 * lines, which [xdl.text.LiteralScanners.scanDocComment] joins with `\n`. A run documents the item after it
 * (`docs/specs/xdl-doc-comments.md` §3), and lies before the range of that item.
 */
data class DocComment(val text: String, override val loc: Loc, override val endLoc: Loc) : ConfigNode

/** A block, a braced list of property assignments, with a head ([NamedBlock]) or without one ([AnonymousBlock]). */
sealed interface Block : ConfigNode {
    val properties: List<PropertyAssignment>
}

/**
 * A block with a head: a top-level body, or a typed record at a value position, such as `Dep { … }`. The head is a
 * scope expression, one or more components joined by `&`, such as `A & B { … }`. A compound head parses wherever a
 * [NamedBlock] does. The type system, not the grammar, rejects one at a position that does not accept it.
 *
 * Deliberate: there is no `name` accessor, nor an accessor that reads the first component as the head. `head.first()`
 * compiles, and reads `A & B` as `A` with no error. A consumer of one component reads [simpleName] or [soleName], and
 * handles null.
 */
@StableContract
data class NamedBlock(
    /**
     * The components in source order (`A & B` is two). The parser always builds at least one. The parser keeps the
     * order and any repeated component as written, for the modules that print or show a head as written. That `&` is
     * commutative is a fact of the scope a head resolves to, where a repeated component is an error, not of this node.
     */
    val head: List<QualifiedName>,
    override val properties: List<PropertyAssignment>,
    override val loc: Loc,
    override val endLoc: Loc,
    override val docComment: DocComment? = null,
) : Block, Value {
    /**
     * The head as one bare identifier, or null when the head is compound (`A & B`) or qualified (`a.Dep`).
     *
     * Deliberate: a qualified head gives null, not its last segment, so that no reader reads it as a preset name or a
     * preset reference. Neither is ever qualified, since a preset name is an identifier
     * (`docs/specs/presets-spec.md` §4). A top-level head may qualify a block name, such as `a.javaLib` (`README.md`,
     * "Packages"). Its readers take [soleName], and handle a qualified one themselves. Readers also take [soleName] to
     * match a record at a value position, and for the range of the head.
     */
    val simpleName: Identifier? get() = head.singleOrNull()?.parts?.singleOrNull()

    val soleName: QualifiedName? get() = head.singleOrNull()
}

/** A block with no head, `{ … }`, at a value position, whose reading depends on the type of that position. */
data class AnonymousBlock(
    override val properties: List<PropertyAssignment>,
    override val loc: Loc,
    override val endLoc: Loc,
    override val docComment: DocComment? = null,
) : Block, Value

/**
 * A property assignment, `name value` (`README.md`, "Properties"). Its range starts at its name, after its
 * [docComment].
 */
@StableContract
data class PropertyAssignment(
    val name: Identifier,
    val value: Value,
    override val loc: Loc,
    override val endLoc: Loc,
    val docComment: DocComment? = null,
) : ConfigNode

/**
 * A value: a literal, a list, a map, a block or a bare map key ([IdentifierValue]). A top-level body is one too, as a
 * [NamedBlock].
 *
 * The parser sets [docComment] on a list element, which has no node but its value, and on a top-level body. It leaves
 * it null elsewhere (`docs/specs/xdl-doc-comments.md` §3). The [`///` run][DocComment] of a property or of a map entry
 * is on its [PropertyAssignment] or its [MapEntry].
 */
@StableContract
sealed interface Value : ConfigNode {
    val docComment: DocComment?
}

data class BoolValue(val value: Boolean, override val loc: Loc, override val endLoc: Loc, override val docComment: DocComment? = null) : Value
data class IntValue(val value: Long, override val loc: Loc, override val endLoc: Loc, override val docComment: DocComment? = null) : Value
data class FloatValue(val value: Double, override val loc: Loc, override val endLoc: Loc, override val docComment: DocComment? = null) : Value
/**
 * A string literal, regular or raw (`README.md`, "Raw Strings"). [value] is its body, with the escapes of a regular one
 * decoded.
 */
@StableContract
data class StringValue(val value: String, override val loc: Loc, override val endLoc: Loc, override val docComment: DocComment? = null) : Value
/** A symbol literal, such as `:info`; [value] is the text after the colon (`README.md`, "Symbol"). */
@StableContract
data class SymbolValue(val value: String, override val loc: Loc, override val endLoc: Loc, override val docComment: DocComment? = null) : Value

/**
 * A bare identifier as a map key, such as `baz` in `[baz: 1]`, which stands for the string of its spelling
 * (`README.md`, "Map Types"). The parser builds one only at a key position.
 *
 * Deliberate: it is a node of its own and not a [StringValue], so that the AST records that the author writes the key
 * bare. Other modules read the bare spelling. They write the key back as written, and report a bare key where the key
 * type is neither `String` nor a refinement of it.
 */
data class IdentifierValue(val name: String, override val loc: Loc, override val endLoc: Loc, override val docComment: DocComment? = null) : Value

/** A list literal, such as `[1, 2]`, of which `[]` is the empty one (`README.md`, "Map Types"). */
@StableContract
data class ListValue(val elements: List<Value>, override val loc: Loc, override val endLoc: Loc, override val docComment: DocComment? = null) : Value
/** A map literal, such as `[a: 1]`, of which `[:]` is the empty one (`README.md`, "Map Types"). */
@StableContract
data class MapValue(val entries: List<MapEntry>, override val loc: Loc, override val endLoc: Loc, override val docComment: DocComment? = null) : Value

/** An entry of a [MapValue], `key: value`. Its range starts at its key, after its [docComment]. */
data class MapEntry(
    /** See `README.md`, "Map Types". */
    val key: Value,
    val value: Value,
    override val loc: Loc,
    override val endLoc: Loc,
    val docComment: DocComment? = null,
) : ConfigNode
