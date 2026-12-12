package xdl.schema.ast

import xdl.annotations.StableContract
import xdl.text.Loc
import xdl.text.Located

/**
 * A node of the AST of a `.xdls` source, as [xdl.schema.Parser] returns it to a module that reads a schema, with
 * its source span ([Located]).
 */
sealed interface SchemaNode : Located

/** The top node of the AST of one source, whose span is the source. */
data class SchemaFile(
    @StableContract
    val pkg: PackageDecl?,
    val imports: List<ImportDecl>,
    @StableContract
    val decls: List<TopLevelDecl>,
    override val loc: Loc,
    override val endLoc: Loc,
) : SchemaNode

/**
 * A name of one segment, as written. A [structural keyword][xdl.schema.isStructuralKeyword] in a name position is an
 * identifier too.
 */
@StableContract
data class Identifier(val name: String, override val loc: Loc, override val endLoc: Loc) : SchemaNode

/** A dotted name as written, of a `package`, an `import` or a type reference. It may have a single segment. */
data class QualifiedName(@StableContract val parts: List<Identifier>, override val loc: Loc, override val endLoc: Loc) : SchemaNode

/**
 * A `///` run: consecutive `///` lines, which the lexer reads as one token. [text] is the content of its lines,
 * which [xdl.text.LiteralScanners.scanDocComment] joins with `\n`. A run documents the declaration, the property or
 * the union branch after it (`README.md`, "Documentation").
 */
data class DocComment(@StableContract val text: String, override val loc: Loc, override val endLoc: Loc) : SchemaNode

data class PackageDecl(@StableContract val name: QualifiedName, override val loc: Loc, override val endLoc: Loc) : SchemaNode

/** An `import` declaration (`README.md`, "Packages"). */
data class ImportDecl(val name: QualifiedName, override val loc: Loc, override val endLoc: Loc) : SchemaNode

/**
 * A declaration at the top level of a file: a root, a record, a trait, an extension or a type alias. All but a type
 * alias may have the `closed` modifier (`README.md`, "Nested Extensibility").
 *
 * The range of a declaration starts at its `closed` modifier when it has one, else at its keyword. Its
 * [`///` run][DocComment] comes before the range.
 */
@StableContract
sealed interface TopLevelDecl : SchemaNode {
    val docs: List<DocComment>
    /**
     * The declared name. For `root JavaLibrary { javaLib { … } }`, it is `JavaLibrary`, not the block name
     * `javaLib`.
     */
    val name: Identifier
}

/** A `root` declaration (`README.md`, "Root"). */
@StableContract
data class RootDecl(
    override val docs: List<DocComment>,
    override val name: Identifier,
    val traits: List<TypeRef>,
    val root: BodyBlock,
    override val loc: Loc,
    override val endLoc: Loc,
    val closed: Boolean = false,
) : TopLevelDecl

/** A `record` declaration (`README.md`, "Record Types"). */
@StableContract
data class RecordDecl(
    override val docs: List<DocComment>,
    override val name: Identifier,
    val traits: List<TypeRef>,
    val properties: List<PropertyDecl>,
    override val loc: Loc,
    override val endLoc: Loc,
    val closed: Boolean = false,
) : TopLevelDecl

/**
 * A `trait` declaration (`README.md`, "Traits"). A trait with no body has no properties, and its range ends at its
 * name.
 */
@StableContract
data class TraitDecl(
    override val docs: List<DocComment>,
    override val name: Identifier,
    val properties: List<PropertyDecl>,
    override val loc: Loc,
    override val endLoc: Loc,
    val closed: Boolean = false,
) : TopLevelDecl

/** An `extension` declaration (`README.md`, "Extensions"). */
@StableContract
data class ExtensionDecl(
    override val docs: List<DocComment>,
    override val name: Identifier,
    val traits: List<TypeRef>,
    /**
     * The targets of the `for` clause, which may be traits, roots, extensions or records (`README.md`, "Nested
     * Extensibility").
     */
    val targetTraits: List<TypeRef>,
    val root: BodyBlock,
    override val loc: Loc,
    override val endLoc: Loc,
    val closed: Boolean = false,
) : TopLevelDecl

/** A `type` declaration, a name for a type expression (`README.md`, "Type Aliases"). */
@StableContract
data class TypeAliasDecl(
    override val docs: List<DocComment>,
    override val name: Identifier,
    val type: TypeExpr,
    override val loc: Loc,
    override val endLoc: Loc,
) : TopLevelDecl

/**
 * The body block of a root or an extension, whose name is the block name written in a configuration, such as `javaLib`
 * in `javaLib { … }`. Its range starts at the block name.
 */
data class BodyBlock(
    @StableContract
    val blockName: Identifier,
    @StableContract
    val properties: List<PropertyDecl>,
    override val loc: Loc,
    override val endLoc: Loc,
) : SchemaNode

/**
 * A property declaration (`README.md`, "Properties"). Its range starts at its name, after its [`///` run][DocComment].
 * An optional property has no default, since the parser rejects one with both (`README.md`, "Optional Property").
 */
@StableContract
data class PropertyDecl(
    val docs: List<DocComment>,
    val name: Identifier,
    val type: TypeExpr,
    val optional: Boolean,
    val default: LiteralValue?,
    override val loc: Loc,
    override val endLoc: Loc,
) : SchemaNode

/**
 * A type expression. A union and a refinement stand only as the type of a type alias, never inside another type. The
 * other forms stand wherever a type does.
 */
@StableContract
sealed interface TypeExpr : SchemaNode

/**
 * The five primitive types (`README.md`, "Primitive Types"), in the order of that section. Each constant has the name
 * written in a schema for its type. The names and their order are stable. Other modules read the name of a constant as
 * the name of its type, and declare the same names in the same order (`docs/specs/union-branches.md` §5).
 */
@StableContract
enum class PrimitiveKind { Bool, Int, Float, String, Symbol }

@StableContract
data class PrimitiveType(val kind: PrimitiveKind, override val loc: Loc, override val endLoc: Loc) : TypeExpr

/** A reference to a declaration by its name as written, which the parser does not resolve. */
@StableContract
data class TypeRef(val name: QualifiedName, override val loc: Loc, override val endLoc: Loc) : TypeExpr

/** A list type, `[Element]` (`README.md`, "List Types"). */
@StableContract
data class ListType(val element: TypeExpr, override val loc: Loc, override val endLoc: Loc) : TypeExpr

/**
 * A map type, `[Key: Value]` (`README.md`, "Map Types"). The parser accepts any key type, also one that the section
 * does not allow.
 */
@StableContract
data class MapType(val key: TypeExpr, val value: TypeExpr, override val loc: Loc, override val endLoc: Loc) : TypeExpr

/**
 * A union type (`README.md`, "Union Types"). Several branches make a union, and so does a single branch with a
 * [`///` run][DocComment] before it or a trailing `|` after it. A single branch with neither is not a union. Its type
 * is then the type of the alias, or the base of a [RefinedType] when a refinement clause follows.
 */
@StableContract
data class UnionType(val branches: List<UnionBranch>, override val loc: Loc, override val endLoc: Loc) : TypeExpr

/**
 * A branch of a [UnionType]. Its range starts at its [`///` run][DocComment], unlike the range of a declaration or a
 * property.
 */
data class UnionBranch(
    val docs: List<DocComment>,
    @StableContract
    val type: TypeExpr,
    override val loc: Loc,
    override val endLoc: Loc,
) : SchemaNode

/** A refinement type, a base type and a predicate its values satisfy (`README.md`, "Refinement Types"). */
@StableContract
data class RefinedType(
    /**
     * The base type, which must resolve to a primitive. The parser rejects a refinement clause after a [UnionType], and
     * accepts any other base.
     */
    val base: TypeExpr,
    val predicate: Predicate,
    /**
     * The offset of `where`. The AST carries the offset of each [refinement keyword][xdl.schema.RefinementKeyword]
     * because the lexer reads one as an identifier.
     */
    val whereLoc: Loc,
    override val loc: Loc,
    override val endLoc: Loc,
) : TypeExpr

/**
 * The subject of a refinement predicate: the value, `it`, or its length, `length`, which the language allows on a
 * `String` base only (`README.md`, "Refinement Types").
 */
enum class PredicateSubject { Value, Length }

enum class ComparisonOp { EQ, NEQ, LT, LE, GT, GE }

/** The predicate of a [RefinedType], whose range starts at its subject. */
@StableContract
sealed interface Predicate : SchemaNode

/** A comparison of the subject with a literal, such as `it > 0` or `length <= 32`. */
data class ComparisonPredicate(
    val subject: PredicateSubject,
    val op: ComparisonOp,
    val value: LiteralValue,
    override val loc: Loc,
    override val endLoc: Loc,
) : Predicate

/**
 * A range test with inclusive bounds (`README.md`, "Refinement Types"), such as `it in 1..65535` or
 * `length in 1..64`.
 */
data class RangeMembershipPredicate(
    val subject: PredicateSubject,
    val lo: LiteralValue,
    val hi: LiteralValue,
    /** See [RefinedType.whereLoc]. */
    val inLoc: Loc,
    override val loc: Loc,
    override val endLoc: Loc,
) : Predicate

/**
 * A set test, such as `it in [:on, :off]`. Its subject is the value, because the parser rejects a set after
 * `length`.
 */
@StableContract
data class SetMembershipPredicate(
    /** The members of the set, never empty, because the parser rejects an empty set. */
    val values: List<LiteralValue>,
    /** See [RefinedType.whereLoc]. */
    val inLoc: Loc,
    override val loc: Loc,
    override val endLoc: Loc,
) : Predicate

/**
 * A regular expression test, such as `it matches r"[a-z]+"`. Its subject is the value, because the parser rejects
 * `matches` after `length`.
 */
data class MatchesPredicate(
    val pattern: StringLiteral,
    /** See [RefinedType.whereLoc]. */
    val matchesLoc: Loc,
    override val loc: Loc,
    override val endLoc: Loc,
) : Predicate

/** A literal: the default value of a property, or a value in a refinement predicate. */
@StableContract
sealed interface LiteralValue : SchemaNode

data class BoolLiteral(val value: Boolean, override val loc: Loc, override val endLoc: Loc) : LiteralValue
data class IntLiteral(val value: Long, override val loc: Loc, override val endLoc: Loc) : LiteralValue
data class FloatLiteral(val value: Double, override val loc: Loc, override val endLoc: Loc) : LiteralValue
/**
 * A string literal, regular or raw (`README.md`, "Raw Strings"). [value] is its body, with the escapes of a regular
 * one decoded.
 */
data class StringLiteral(val value: String, override val loc: Loc, override val endLoc: Loc) : LiteralValue
/** A symbol literal, such as `:info`; [value] is the text after the colon (`README.md`, "Symbol"). */
@StableContract
data class SymbolLiteral(val value: String, override val loc: Loc, override val endLoc: Loc) : LiteralValue
