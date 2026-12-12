package xdl.conventions

import xdl.annotations.StableContract

/**
 * The XDL to Java identifier escape, with the lexical checks beside it. Every layer that writes a generated Java
 * name follows it, and so does every layer that resolves a schema name to its generated class. Such layers differ in
 * build time, artifact and process, so they share no call. `docs/specs/conventions-charter.md` §3.1 names the layers.
 *
 * Deliberate: the layers share this rule, and do not each write it. With the rule written in each layer, a difference
 * between two layers would be a class that one writes and the other does not find. `docs/specs/conventions-charter.md`
 * §1 says why such layers share a module.
 *
 * The design of the escape is `docs/specs/generated-java-names.md` §2. A facade's class name
 * depends on only its schema name, since the escape is a function of only the name.
 *
 * Deliberate: [RESERVED] is one set for every position of a name. The positions are an
 * accessor, an implementation field or local, an enum constant, and a type with its file. `record` is
 * illegal only as a type name, and `hashCode` only as a zero-argument method with another return type.
 * With one set, an author learns one rule, and the layers compute the same name whatever the position.
 *
 * Deliberate: [javaName] does not escape the Kotlin keywords (`is`, `in`, `fun`, `val`, `object`, `when`, `as`,
 * ...). A Kotlin caller spells them with backticks. An escape would add an underscore to such an accessor for
 * every Java reader, for a Kotlin-only syntax detail.
 *
 * Deliberate: no escape changes a package, and each segment of a package must pass [isLegalPackageSegment]
 * instead. A facade's package is the schema's `package` declaration, an identity the author chose and tooling
 * matches on. A renamed package would be worse than a refused generation.
 */
@StableContract
object JavaNames {

    /** The reserved keywords of JLS 3.9, `goto` and `const` included though Java gives them no use. */
    private val KEYWORDS: Set<String> = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
        "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
        "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
        "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
        "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
        "volatile", "while",
        // A keyword since Java 9, and a legal identifier of the schema language.
        "_",
    )

    /** The literals whose spelling no identifier can have (JLS 3.8), though they are not keywords. */
    private val LITERALS: Set<String> = setOf("true", "false", "null")

    /**
     * The restricted type identifiers, the five identifiers JLS 3.8 excludes from `TypeIdentifier`. They
     * are legal as a variable or a package segment and illegal as a type name.
     */
    internal val RESTRICTED_TYPE_IDENTIFIERS: Set<String> = setOf("var", "yield", "record", "sealed", "permits")

    /**
     * The zero-argument methods of `java.lang.Object`. A facade accessor is a zero-argument method of an
     * interface. Each of these but `clone` would then clash with the `Object` method on its return type,
     * or no interface can declare it at all. The latter holds for `getClass`, `notify`, `notifyAll` and `wait`,
     * which are final. A `clone()` with a reference return type is a legal covariant override; it is in the
     * set under the one-set rule of [JavaNames].
     */
    private val OBJECT_METHODS: Set<String> = setOf(
        "hashCode", "toString", "getClass", "wait", "notify", "notifyAll", "clone", "finalize",
    )

    /**
     * The names of the wrapper records a union facade nests for the branches whose label the language
     * fixes. There is one per primitive kind, and one each for the list and the map shape. They are in
     * [RESERVED] because a nested type shadows a top-level type of the same name throughout the declaring
     * body (JLS 6.3 and 6.4.1). Unescaped, a reference to a user `record IntValue` from inside a union body
     * would resolve to the union's wrapper record. Escaped, the user record declares `interface IntValue_`,
     * and no layer checks these names for a collision.
     *
     * The set holds the names that depend on no schema, the only names a function of the name can escape.
     * The wrapper record for a branch a union cannot permit takes its name from the branch's label
     * (`<Label>Value`), a name that depends on the schema.
     *
     * Deliberate: the implementation class a facade nests is not in the set. A wrapper record is API, the
     * shape a reaction matches on, so it keeps a plain name and is in [RESERVED]. The implementation class
     * is not API, so its name is `Impl$`, a name no identifier of the schema language can spell. A schema type
     * named `Impl` keeps its name.
     */
    internal val GENERATED_NESTED_NAMES: Set<String> = setOf(
        "BoolValue", "IntValue", "FloatValue", "StringValue", "SymbolValue",
        "ListValue", "MapValue",
    )

    /** The names [javaName] escapes, one set for every position; see [JavaNames]. */
    internal val RESERVED: Set<String> =
        KEYWORDS + LITERALS + RESTRICTED_TYPE_IDENTIFIERS + OBJECT_METHODS + GENERATED_NESTED_NAMES

    private val RESERVED_PACKAGE_SEGMENTS: Set<String> = KEYWORDS + LITERALS

    private const val ESCAPE_SUFFIX = "_"

    /**
     * The Java identifier for the schema name [name]. Escaping a name that already ends with [ESCAPE_SUFFIX] is
     * what makes the function injective (`for` becomes `for_`, a declared `for_` becomes `for__`). Over the
     * identifier space of the schema language (`README.md`, "Names And Keywords"), the result is a legal Java
     * identifier that is not in [RESERVED].
     */
    fun javaName(name: String): String =
        if (name in RESERVED || name.endsWith(ESCAPE_SUFFIX)) name + ESCAPE_SUFFIX else name

    /**
     * Whether [segment] can be a segment of a Java package name. Such a segment is an ASCII Java identifier
     * that is not a keyword, a literal or `_`. A restricted type identifier (`var`, `record`, ...) or an
     * `Object` method name is an ordinary identifier here. No escape changes a package, whose segments this check
     * validates; see [JavaNames].
     */
    fun isLegalPackageSegment(segment: String): Boolean =
        isJavaIdentifier(segment) && segment !in RESERVED_PACKAGE_SEGMENTS

    /**
     * The problem with [fqn] as a `ClassRef`, as the sentence of the diagnostic, or null when [fqn] is
     * legal. [fqn] is the payload of the `Symbol`, without its leading `:`. The sentence quotes the XDL
     * spelling with the `:`, since that is what the author typed.
     *
     * The sentence is the diagnostic of every layer that reports the mistake. Such a layer holds the `SymbolValue`
     * and adds only its range.
     *
     * Deliberate: the layers share the sentence, not only the grammar. With only the grammar shared, the texts
     * of two layers could differ with nothing to report it.
     *
     * A `ClassRef` is a class's fully qualified name as written in Java source, its canonical name
     * (JLS 6.7). Tooling maps the name and never searches for it, so the spelling is the contract. The
     * validation is therefore lexical.
     *
     * A legal name is a non-empty, `.`-separated sequence of ASCII Java identifiers. Refuses `-`, which a
     * `Symbol` payload also admits. Also refuses `$`, since the binary name `Outer$Inner` (JLS 13.1) is not a
     * canonical name. No segment is a keyword, a literal or `_` ([isLegalPackageSegment], the rule for a
     * segment of a schema's `package`). The last segment, which names the type, is not a
     * restricted type identifier either.
     *
     * Deliberate: this is javac's rule on reserved words and not the one-set rule of [javaName]. An escape
     * may over-approximate, since it only adds an underscore. Nobody can escape a `ClassRef` on the
     * author's behalf, and rejecting a name javac accepts (`var.x.Foo`, `a.b.hashCode`) would be wrong.
     * It does not check the `Object` method names, which are reserved for accessors.
     *
     * Deliberate: it does not check nesting. `a.b.Outer.Inner` is a legal canonical name. Whether a nested
     * class is bindable or loadable depends on where the reference stands, not on the spelling.
     */
    fun classRefProblem(fqn: String): String? = classNameProblem(fqn)?.let { problem ->
        "class reference ':$fqn' is not a valid Java class name: $problem; " +
            "a ClassRef is a class's fully-qualified name as written in Java source"
    }

    /**
     * The reason in [classRefProblem]'s sentence, a fragment naming the first offending segment, or null
     * when [fqn] is legal. It is a separate member so that a test can assert each fact ("segment 'for' is a
     * reserved Java name") without the prose.
     *
     * Deliberate: it is internal, because the fragment by itself is not a diagnostic. A caller wording another
     * sentence around it would be the difference that one sentence rules out.
     */
    internal fun classNameProblem(fqn: String): String? {
        if (fqn.isEmpty()) return "it is empty"
        val segments = fqn.split('.')
        for ((i, segment) in segments.withIndex()) {
            if (segment.isEmpty()) return "it has an empty segment"
            if (!isJavaIdentifier(segment)) return "segment '$segment' is not a Java identifier"
            if (!isLegalPackageSegment(segment)) return "segment '$segment' is a reserved Java name"
            if (i == segments.lastIndex && segment in RESTRICTED_TYPE_IDENTIFIERS) {
                return "segment '$segment' cannot name a Java type"
            }
        }
        return null
    }

    /**
     * Whether [segment] is an ASCII Java identifier, `[A-Za-z_][A-Za-z0-9_]*`. Every string that reaches it
     * is a schema `package` segment or a segment of a `Symbol` payload, both ASCII (`README.md`,
     * "Names And Keywords" and "Symbol").
     *
     * Deliberate: it spells out the class by hand because common Kotlin has no `Char.isJavaIdentifierStart`,
     * and this module is multiplatform.
     */
    private fun isJavaIdentifier(segment: String): Boolean {
        if (segment.isEmpty() || !isIdentifierStart(segment[0])) return false
        for (i in 1..segment.lastIndex) if (!isIdentifierPart(segment[i])) return false
        return true
    }

    private fun isIdentifierStart(c: Char): Boolean = c == '_' || c in 'a'..'z' || c in 'A'..'Z'

    private fun isIdentifierPart(c: Char): Boolean = isIdentifierStart(c) || c in '0'..'9'
}
