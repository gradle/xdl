package xdl.stablecontract

import kotlin.metadata.ClassKind
import kotlin.metadata.KmAnnotation
import kotlin.metadata.KmAnnotationArgument
import kotlin.metadata.KmClass
import kotlin.metadata.KmClassifier
import kotlin.metadata.KmConstructor
import kotlin.metadata.KmFunction
import kotlin.metadata.KmPackage
import kotlin.metadata.KmProperty
import kotlin.metadata.KmType
import kotlin.metadata.KmTypeAlias
import kotlin.metadata.KmTypeParameter
import kotlin.metadata.KmTypeProjection
import kotlin.metadata.KmValueParameter
import kotlin.metadata.KmVariance
import kotlin.metadata.Modality
import kotlin.metadata.Visibility
import kotlin.metadata.declaresDefaultValue
import kotlin.metadata.isConst
import kotlin.metadata.isCrossinline
import kotlin.metadata.isData
import kotlin.metadata.isDefinitelyNonNull
import kotlin.metadata.isExternal
import kotlin.metadata.isFunInterface
import kotlin.metadata.isInfix
import kotlin.metadata.isInline
import kotlin.metadata.isInner
import kotlin.metadata.isLateinit
import kotlin.metadata.isNoinline
import kotlin.metadata.isNullable
import kotlin.metadata.isOperator
import kotlin.metadata.isReified
import kotlin.metadata.isSuspend
import kotlin.metadata.isTailrec
import kotlin.metadata.isValue
import kotlin.metadata.isVar
import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.jvm.annotations
import kotlin.metadata.jvm.fieldSignature
import kotlin.metadata.jvm.signature
import kotlin.metadata.jvm.syntheticMethodForAnnotations
import kotlin.metadata.kind
import kotlin.metadata.modality
import kotlin.metadata.visibility
import java.io.File

/**
 * The renderer of the dump of the `@StableContract` declarations of a module, in the format of
 * `docs/specs/stable-contract.md` §3.1, from the Kotlin metadata of its classes.
 */
internal object StableContractDump {

    /**
     * The text of the dump of [sections], each a name and the class directories or jars of its classes. A section with
     * no annotated declaration has no text, and the dump of classes with no annotated declaration is empty.
     */
    fun render(sections: List<Pair<String, List<File>>>): String {
        val rendered = sections.mapNotNull { (name, files) ->
            val blocks = SectionRenderer(ClassFiles.read(files)).blocks()
            if (blocks.isEmpty()) null else name to blocks
        }
        if (rendered.isEmpty()) return ""
        return buildString {
            rendered.forEachIndexed { i, (name, blocks) ->
                if (i > 0) append('\n')
                append(name).append("\n\n")
                blocks.forEachIndexed { j, block ->
                    if (j > 0) append('\n')
                    block.forEach { append(it).append('\n') }
                }
            }
        }
    }

    /**
     * The names of the type parameters in scope at a declaration, its own and those of the declarations around it. A
     * type of the Kotlin metadata names a type parameter by an id, which [name] maps to its name.
     */
    private class Scope(private val names: Map<Int, String>, private val parent: Scope?) {
        constructor(parameters: List<KmTypeParameter>, parent: Scope?) : this(parameters.associate { it.id to it.name }, parent)

        fun name(id: Int): String = names[id] ?: parent?.name(id) ?: "T#$id"
    }

    /**
     * The blocks of one section of the dump (`docs/specs/stable-contract.md` §3.1), from the classes of the section. The
     * block of a class holds the block of its companion object, after the members of the class.
     */
    private class SectionRenderer(classList: List<JvmClass>) {
        private val classes = classList.associateBy { it.name }

        /** The blocks, sorted by the qualified name of their class, or by the header of a file facade. */
        fun blocks(): List<List<String>> {
            val keyed = mutableListOf<Pair<String, List<String>>>()
            for (c in classes.values) {
                when (val meta = c.metadata) {
                    is KotlinClassMetadata.Class -> {
                        val k = meta.kmClass
                        if (k.kind == ClassKind.COMPANION_OBJECT && c.outerName in classes) continue
                        classBlock(c, k)?.let { keyed += kname(k.name) to it }
                    }
                    is KotlinClassMetadata.FileFacade -> fileBlock(c, meta.kmPackage)?.let { keyed += it }
                    is KotlinClassMetadata.MultiFileClassPart -> fileBlock(c, meta.kmPackage)?.let { keyed += it }
                    else -> {}
                }
            }
            return keyed.sortedBy { it.first }.map { it.second }
        }

        private fun annotated(c: JvmClass) = STABLE_CONTRACT_DESCRIPTOR in c.annotations

        private fun annotated(c: JvmClass, f: KmFunction) =
            f.signature?.let { c.method(it.name, it.descriptor) }?.annotations?.contains(STABLE_CONTRACT_DESCRIPTOR) == true

        private fun annotated(c: JvmClass, k: KmConstructor) =
            k.signature?.let { c.method(it.name, it.descriptor) }?.annotations?.contains(STABLE_CONTRACT_DESCRIPTOR) == true

        /**
         * Whether [p] carries the annotation, which the compiler writes on the synthetic `$annotations` method of the
         * property (`docs/specs/stable-contract.md` §2.1).
         */
        private fun annotated(c: JvmClass, p: KmProperty): Boolean {
            val sig = p.syntheticMethodForAnnotations ?: return false
            return listOfNotNull(c, classes["${c.name}\$DefaultImpls"], c.outerName?.let(classes::get))
                .any { it.method(sig.name, sig.descriptor)?.annotations?.contains(STABLE_CONTRACT_DESCRIPTOR) == true }
        }

        private fun annotated(t: KmTypeAlias) = t.annotations.any { it.className == STABLE_CONTRACT_CLASS }

        private fun visible(v: Visibility) = v == Visibility.PUBLIC || v == Visibility.PROTECTED

        /**
         * The block of the class [c] of metadata [k], or null when [c] is not annotated and declares no annotated
         * member, in its body or in its companion object.
         */
        private fun classBlock(c: JvmClass, k: KmClass): List<String>? {
            val all = annotated(c)
            val scope = classScope(c, k)
            val lines = mutableListOf<String>()
            if (all) {
                if (k.sealedSubclasses.isNotEmpty()) {
                    lines += "  sealed subclasses: " + k.sealedSubclasses.map(::kname).sorted().joinToString(", ")
                }
                if (k.kmEnumEntries.isNotEmpty()) lines += "  enum entries: " + k.kmEnumEntries.joinToString(", ") { it.name }
                val underlying = k.inlineClassUnderlyingType
                if (k.inlineClassUnderlyingPropertyName != null && underlying != null) {
                    lines += "  underlying property: ${k.inlineClassUnderlyingPropertyName}: ${type(underlying, scope)}"
                }
            }
            lines += memberLines(c, k, all, scope, "  ")
            val companionName = k.companionObject
            val companion = companionName?.let { classes["${c.name}$$it"] }
            val companionKm = (companion?.metadata as? KotlinClassMetadata.Class)?.kmClass
            if (companion != null && companionKm != null) {
                val companionAnnotated = annotated(companion)
                val companionScope = Scope(companionKm.typeParameters, null)
                val companionLines = memberLines(companion, companionKm, all || companionAnnotated, companionScope, "    ")
                if (companionLines.isNotEmpty() || companionAnnotated) {
                    lines += "  " + when {
                        companionAnnotated -> "@StableContract " + header(companionKm, companionScope, companionName)
                        all -> header(companionKm, companionScope, companionName)
                        else -> "companion object $companionName"
                    }
                    lines += companionLines
                }
            }
            if (!all && lines.isEmpty()) return null
            val head = if (all) "@StableContract " + header(k, scope, kname(k.name)) else kindWord(k) + " " + kname(k.name)
            return listOf(head) + lines
        }

        private fun classScope(c: JvmClass, k: KmClass): Scope {
            val outer = c.outerName?.let(classes::get)
            val outerKm = (outer?.metadata as? KotlinClassMetadata.Class)?.kmClass
            val parent = if (k.isInner && outer != null && outerKm != null) classScope(outer, outerKm) else null
            return Scope(k.typeParameters, parent)
        }

        /**
         * The member lines of [k], its public and protected members when [all] and its annotated members otherwise.
         * They come sorted by kind, constructors first, then properties and then functions, and by name and text.
         */
        private fun memberLines(c: JvmClass, k: KmClass, all: Boolean, scope: Scope, indent: String): List<String> {
            val out = mutableListOf<Triple<Int, String, String>>()
            for (ctor in k.constructors) {
                val a = annotated(c, ctor)
                if (a || (all && visible(ctor.visibility))) {
                    out += Triple(0, "", indent + mark(a) + vis(ctor.visibility) + " constructor(" + params(ctor.valueParameters, scope) + ")")
                }
            }
            for (p in k.properties) {
                val a = annotated(c, p)
                if (a || (all && visible(p.visibility))) out += Triple(1, p.name, indent + mark(a) + property(c, p, scope, member = true))
            }
            for (f in k.functions) {
                val a = annotated(c, f)
                if (a || (all && visible(f.visibility))) out += Triple(2, f.name, indent + mark(a) + function(f, scope, member = true))
            }
            return out.sortedWith(compareBy({ it.first }, { it.second }, { it.third })).map { it.third }
        }

        /** The header and the block of the file facade [c], or null when it holds no annotated declaration. */
        private fun fileBlock(c: JvmClass, pkg: KmPackage): Pair<String, List<String>>? {
            val out = mutableListOf<Triple<Int, String, String>>()
            val scope = Scope(emptyMap(), null)
            for (p in pkg.properties) if (annotated(c, p)) out += Triple(1, p.name, "  @StableContract " + property(c, p, scope, member = false))
            for (f in pkg.functions) if (annotated(c, f)) out += Triple(2, f.name, "  @StableContract " + function(f, scope, member = false))
            for (t in pkg.typeAliases) if (annotated(t)) out += Triple(0, t.name, "  @StableContract " + typeAlias(t))
            if (out.isEmpty()) return null
            val head = "package ${c.packageName} (${c.sourceFile ?: c.name.substringAfterLast('/')})"
            return head to (listOf(head) + out.sortedWith(compareBy({ it.first }, { it.second }, { it.third })).map { it.third })
        }

        private fun mark(annotated: Boolean) = if (annotated) "@StableContract " else ""

        private fun kindWord(k: KmClass) = when (k.kind) {
            ClassKind.CLASS -> "class"
            ClassKind.INTERFACE -> "interface"
            ClassKind.ENUM_CLASS -> "enum class"
            ClassKind.ENUM_ENTRY -> "enum entry"
            ClassKind.ANNOTATION_CLASS -> "annotation class"
            ClassKind.OBJECT -> "object"
            ClassKind.COMPANION_OBJECT -> "companion object"
        }

        /**
         * The Kotlin header of [k] with no annotation. [name] is the qualified name of a class, or the simple name of a
         * companion object.
         */
        private fun header(k: KmClass, scope: Scope, name: String): String {
            val modifiers = when (k.kind) {
                ClassKind.CLASS -> listOfNotNull(
                    modality(k.modality), "inner".takeIf { k.isInner }, "data".takeIf { k.isData }, "value".takeIf { k.isValue },
                )
                ClassKind.INTERFACE -> listOfNotNull("sealed".takeIf { k.modality == Modality.SEALED }, "fun".takeIf { k.isFunInterface })
                ClassKind.OBJECT -> listOfNotNull("data".takeIf { k.isData })
                else -> emptyList()
            }
            val (typeParameters, where) = typeParameters(k.typeParameters, scope)
            val supertypes = k.supertypes.map { type(it, scope) }.takeUnless { it == listOf("kotlin.Any") }.orEmpty()
            return (listOf(vis(k.visibility)) + modifiers + kindWord(k)).joinToString(" ") + " " + name + typeParameters +
                (if (supertypes.isEmpty()) "" else " : " + supertypes.joinToString(", ")) + where
        }

        @OptIn(ExperimentalContextParameters::class) // `KmFunction.contextParameters` is experimental.
        private fun function(f: KmFunction, outer: Scope, member: Boolean): String {
            val scope = Scope(f.typeParameters, outer)
            val modifiers = listOfNotNull(
                vis(f.visibility), if (member) modality(f.modality) else null, "external".takeIf { f.isExternal },
                "tailrec".takeIf { f.isTailrec }, "suspend".takeIf { f.isSuspend }, "inline".takeIf { f.isInline },
                "infix".takeIf { f.isInfix }, "operator".takeIf { f.isOperator },
            )
            val context = if (f.contextParameters.isEmpty()) "" else "context(" + params(f.contextParameters, scope) + ") "
            val (typeParameters, where) = typeParameters(f.typeParameters, scope)
            return context + modifiers.joinToString(" ") + " fun " + (if (typeParameters.isEmpty()) "" else "$typeParameters ") +
                receiver(f.receiverParameterType, scope) + f.name + "(" + params(f.valueParameters, scope) + "): " +
                type(f.returnType, scope) + where
        }

        @OptIn(ExperimentalContextParameters::class) // `KmProperty.contextParameters` is experimental.
        private fun property(c: JvmClass, p: KmProperty, outer: Scope, member: Boolean): String {
            val scope = Scope(p.typeParameters, outer)
            val modifiers = listOfNotNull(
                vis(p.visibility), if (member) modality(p.modality) else null, "external".takeIf { p.isExternal },
                "const".takeIf { p.isConst }, "lateinit".takeIf { p.isLateinit },
            )
            val context = if (p.contextParameters.isEmpty()) "" else "context(" + params(p.contextParameters, scope) + ") "
            val (typeParameters, where) = typeParameters(p.typeParameters, scope)
            val value = if (p.isConst) constantValue(c, p)?.let { " = $it" } ?: "" else ""
            val setter = p.setter
            val setterVisibility = if (p.isVar && setter != null && setter.visibility != p.visibility) "; ${vis(setter.visibility)} set" else ""
            return context + modifiers.joinToString(" ") + (if (p.isVar) " var " else " val ") +
                (if (typeParameters.isEmpty()) "" else "$typeParameters ") + receiver(p.receiverParameterType, scope) + p.name + ": " +
                type(p.returnType, scope) + where + value + setterVisibility
        }

        private fun typeAlias(t: KmTypeAlias): String {
            val scope = Scope(t.typeParameters, null)
            val (typeParameters, where) = typeParameters(t.typeParameters, scope)
            return vis(t.visibility) + " typealias " + t.name + typeParameters + where + " = " + type(t.underlyingType, scope)
        }

        /**
         * The value of the `const val` [p] as Kotlin source, from the `ConstantValue` of its field. The outer class of
         * a companion object holds the field of a constant of the companion.
         */
        private fun constantValue(c: JvmClass, p: KmProperty): String? {
            val f = p.fieldSignature ?: return null
            val field = listOfNotNull(c, c.outerName?.let(classes::get)).firstNotNullOfOrNull { it.field(f.name, f.descriptor) }
            val value = field?.value ?: return null
            return when (f.descriptor) {
                "Ljava/lang/String;" -> quote(value as String)
                "Z" -> (value != 0).toString()
                "C" -> "'" + escape((value as Int).toChar().toString(), '\'') + "'"
                "J" -> "${value}L"
                "F" -> "${value}F"
                else -> value.toString()
            }
        }

        private fun receiver(t: KmType?, scope: Scope): String {
            if (t == null) return ""
            val rendered = type(t, scope)
            return (if ("->" in rendered) "($rendered)" else rendered) + "."
        }

        private fun params(ps: List<KmValueParameter>, scope: Scope) = ps.joinToString(", ") { p ->
            val vararg = p.varargElementType
            listOfNotNull("noinline".takeIf { p.isNoinline }, "crossinline".takeIf { p.isCrossinline }, "vararg".takeIf { vararg != null })
                .joinToString("") { "$it " } + p.name + ": " + type(vararg ?: p.type, scope) + if (p.declaresDefaultValue) " = ..." else ""
        }

        /**
         * The type parameter list of [ps] and its `where` clause. When a parameter has several bounds, every bound
         * goes in the `where` clause, the only place where Kotlin writes several bounds.
         */
        private fun typeParameters(ps: List<KmTypeParameter>, scope: Scope): Pair<String, String> {
            if (ps.isEmpty()) return "" to ""
            val multiple = ps.any { it.upperBounds.size > 1 }
            val inline = ps.joinToString(", ", "<", ">") { p ->
                val variance = when (p.variance) {
                    KmVariance.IN -> "in "
                    KmVariance.OUT -> "out "
                    KmVariance.INVARIANT -> ""
                }
                (if (p.isReified) "reified " else "") + variance + p.name +
                    if (!multiple && p.upperBounds.size == 1) " : " + type(p.upperBounds.single(), scope) else ""
            }
            val where = if (!multiple) "" else " where " + ps.flatMap { p -> p.upperBounds.map { "${p.name} : ${type(it, scope)}" } }.joinToString(", ")
            return inline to where
        }

        /**
         * The text of [t], with the type alias that the source names in place of its expansion, and a flexible type
         * of Java as `T!` or `(L..U)`.
         */
        private fun type(t: KmType, scope: Scope): String {
            t.abbreviatedType?.let { return type(it, scope) }
            val upper = t.flexibleTypeUpperBound?.type
            if (upper != null) {
                val lower = plainType(t, scope)
                val up = type(upper, scope)
                return if (up == "$lower?") "$lower!" else "($lower..$up)"
            }
            return plainType(t, scope)
        }

        /**
         * The text of [t] with no alias and no flexible bound. A `kotlin.FunctionN` with all its type arguments is a
         * function type.
         */
        private fun plainType(t: KmType, scope: Scope): String {
            val annotations = t.annotations
            val classifier = t.classifier
            val functionArity = (classifier as? KmClassifier.Class)?.name?.let { FUNCTION_CLASS.matchEntire(it) }?.groupValues?.get(1)?.toInt()
            val base = if (functionArity != null && t.arguments.size == functionArity + 1 && t.arguments.all { it.type != null }) {
                functionType(t, annotations, scope)
            } else {
                val name = when (classifier) {
                    is KmClassifier.Class -> t.outerType?.let { plainType(it, scope) + "." + classifier.name.substringAfterLast('.') }
                        ?: kname(classifier.name)
                    is KmClassifier.TypeAlias -> kname(classifier.name)
                    is KmClassifier.TypeParameter -> scope.name(classifier.id)
                }
                annotations.filter { it.className != PARAMETER_NAME }.joinToString("") { annotation(it) + " " } + name +
                    arguments(t.arguments, scope)
            }
            val nullable = t.isNullable
            val wrapped = if (nullable && functionArity != null && base.contains("->")) "($base)" else base
            return wrapped + (if (nullable) "?" else "") + if (t.isDefinitelyNonNull) " & Any" else ""
        }

        /**
         * The function type of [t], with the receiver that `ExtensionFunctionType` marks and the parameter names of
         * `ParameterName`.
         */
        private fun functionType(t: KmType, annotations: List<KmAnnotation>, scope: Scope): String {
            val args = t.arguments.map { it.type!! }
            val extension = annotations.any { it.className == "kotlin/ExtensionFunctionType" }
            val others = annotations.filter { it.className != "kotlin/ExtensionFunctionType" }
            val parameters = args.dropLast(1)
            val receiver = if (extension) parameters.first() else null
            val rest = if (extension) parameters.drop(1) else parameters
            val list = rest.joinToString(", ", "(", ")") { p ->
                val name = p.annotations.firstOrNull { it.className == PARAMETER_NAME }
                    ?.arguments?.get("name")?.let { (it as? KmAnnotationArgument.StringValue)?.value }
                (name?.let { "$it: " } ?: "") + type(p, scope)
            }
            return others.joinToString("") { annotation(it) + " " } + (if (t.isSuspend) "suspend " else "") +
                (receiver?.let { receiver(it, scope) } ?: "") + list + " -> " + type(args.last(), scope)
        }

        private fun arguments(args: List<KmTypeProjection>, scope: Scope): String {
            if (args.isEmpty()) return ""
            return args.joinToString(", ", "<", ">") { a ->
                val ty = a.type ?: return@joinToString "*"
                when (a.variance) {
                    KmVariance.IN -> "in "
                    KmVariance.OUT -> "out "
                    else -> ""
                } + type(ty, scope)
            }
        }

        private fun annotation(a: KmAnnotation): String {
            val args = a.arguments.entries.sortedBy { it.key }.joinToString(", ") { (k, v) -> "$k = ${argument(v)}" }
            return "@" + kname(a.className) + if (args.isEmpty()) "" else "($args)"
        }

        private fun argument(v: KmAnnotationArgument): String = when (v) {
            is KmAnnotationArgument.StringValue -> quote(v.value)
            is KmAnnotationArgument.EnumValue -> kname(v.enumClassName) + "." + v.enumEntryName
            is KmAnnotationArgument.KClassValue -> kname(v.className) + "::class"
            is KmAnnotationArgument.ArrayValue -> v.elements.joinToString(", ", "[", "]") { argument(it) }
            is KmAnnotationArgument.AnnotationValue -> annotation(v.annotation)
            is KmAnnotationArgument.LiteralValue<*> -> v.value.toString()
            else -> v.toString()
        }

        private fun modality(m: Modality) = m.name.lowercase()

        private fun vis(v: Visibility) = when (v) {
            Visibility.PRIVATE_TO_THIS -> "private"
            else -> v.name.lowercase()
        }

        private fun quote(s: String) = "\"" + escape(s, '"') + "\""

        private fun escape(s: String, quote: Char) = buildString {
            for (ch in s) {
                when {
                    ch == '\\' -> append("\\\\")
                    ch == quote -> append('\\').append(ch)
                    ch == '$' && quote == '"' -> append("\\$")
                    ch == '\n' -> append("\\n")
                    ch == '\r' -> append("\\r")
                    ch == '\t' -> append("\\t")
                    ch < ' ' -> append("\\u%04x".format(ch.code))
                    else -> append(ch)
                }
            }
        }

        private fun kname(name: String) = name.replace('/', '.')
    }

    private val FUNCTION_CLASS = Regex("kotlin/Function(\\d+)")
    private const val PARAMETER_NAME = "kotlin/ParameterName"
}
