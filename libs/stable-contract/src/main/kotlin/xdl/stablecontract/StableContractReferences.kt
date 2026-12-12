package xdl.stablecontract

import kotlin.metadata.KmClass
import kotlin.metadata.KmClassifier
import kotlin.metadata.KmDeclarationContainer
import kotlin.metadata.KmFunction
import kotlin.metadata.KmProperty
import kotlin.metadata.KmType
import kotlin.metadata.KmValueParameter
import kotlin.metadata.jvm.KotlinClassMetadata
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.signature.SignatureReader
import org.objectweb.asm.signature.SignatureVisitor

/** A class of a consumer, with the name of the consumer and the name of its source set. */
internal class ConsumerClass(val project: String, val sourceSet: String, val cls: JvmClass) {
    val file: String get() = cls.sourcePath ?: cls.name
}

/**
 * A reference of a consumer to the provider [declaration]. [consumer] is the internal name of the class that holds the
 * reference, or the path of the source file for a reference of the source pass. [kind] names what makes the
 * reference, such as `call`, `supertype` or `source:const`.
 */
internal class Reference(
    val project: String,
    val sourceSet: String,
    val consumer: String,
    val consumerFile: String,
    val declaration: Declaration,
    val kind: String,
)

/**
 * A reference of a consumer to [className], a class of [module], which is not published. [module] is empty for a class
 * of the checked package that no module holds.
 */
internal class UnpublishedHit(val className: String, val module: String, val project: String, val sourceSet: String, val consumer: String)

/**
 * The scanner of the consumer classes for their references to the classes of [index], by the rules of
 * `docs/specs/stable-contract.md` §3.2. It records no reference to a class of a consumer.
 *
 * [unpublishedOwners] maps each class of a module that is not published to the name of the module. [checkedPackage],
 * an internal name prefix such as `xdl/`, is the package in which a class that no module holds is a failure.
 */
internal class ReferenceScanner(
    private val index: ProviderIndex,
    private val unpublishedOwners: Map<String, String>,
    private val consumers: List<ConsumerClass>,
    private val checkedPackage: String,
) {
    val references = mutableListOf<Reference>()
    val unpublished = mutableListOf<UnpublishedHit>()
    /** The references to classes of [checkedPackage] that no module holds. */
    val unknown = mutableListOf<UnpublishedHit>()
    private val consumerByName = consumers.associateBy { it.cls.name }

    /** Records the references of the consumer classes, then those that the source pass finds in [sources]. */
    fun scan(sources: List<ConsumerInput>) {
        for (k in consumers) scanClass(k)
        for (input in sources) scanSources(input)
    }

    private fun scanClass(k: ConsumerClass) {
        val typeRef = { internal: String, kind: String -> addTypeRef(k, internal, kind) }
        val cls = k.cls
        cls.superName?.let { typeRef(it, "supertype") }
        cls.interfaces.forEach { typeRef(it, "supertype") }
        ClassReader(cls.bytes).accept(object : ClassVisitor(Opcodes.ASM9) {
            override fun visit(
                version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?,
            ) {
                signature?.let { sig -> signatureTypes(sig).forEach { typeRef(it, "signature") } }
            }

            override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                descriptorTypes(descriptor).forEach { typeRef(it, "annotation") }
                return null
            }

            override fun visitInnerClass(name: String, outerName: String?, innerName: String?, access: Int) {
                typeRef(name, "nesting")
                outerName?.let { typeRef(it, "nesting") }
            }

            override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor {
                descriptorTypes(descriptor).forEach { typeRef(it, "own-descriptor") }
                signature?.let { sig -> signatureTypes(sig).forEach { typeRef(it, "signature") } }
                return object : FieldVisitor(Opcodes.ASM9) {
                    override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                        descriptorTypes(descriptor).forEach { typeRef(it, "annotation") }
                        return null
                    }
                }
            }

            override fun visitMethod(
                access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
            ): MethodVisitor {
                descriptorTypes(descriptor).forEach { typeRef(it, "own-descriptor") }
                signature?.let { sig -> signatureTypes(sig).forEach { typeRef(it, "signature") } }
                exceptions?.forEach { typeRef(it, "throws") }
                return CodeScanner(k)
            }
        }, ClassReader.SKIP_FRAMES)
        overrides(k)
        kotlinMetadataRefs(k)
    }

    /** The visitor of the code of one method of [k], with the annotations of the method and of its parameters. */
    private inner class CodeScanner(private val k: ConsumerClass) : MethodVisitor(Opcodes.ASM9) {
        private val typeRef = { internal: String, kind: String -> addTypeRef(k, internal, kind) }

        override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
            descriptorTypes(descriptor).forEach { typeRef(it, "annotation") }
            return null
        }

        override fun visitParameterAnnotation(parameter: Int, descriptor: String, visible: Boolean): AnnotationVisitor? {
            descriptorTypes(descriptor).forEach { typeRef(it, "annotation") }
            return null
        }

        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
            memberRef(k, owner, name, descriptor, false, "call")
        }

        override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
            memberRef(k, owner, name, descriptor, true, "field")
        }

        override fun visitTypeInsn(opcode: Int, type: String) {
            when (opcode) {
                Opcodes.NEW, Opcodes.ANEWARRAY -> typeRef(type, "new")
                else -> typeRef(type, "cast/instanceof")
            }
        }

        override fun visitMultiANewArrayInsn(descriptor: String, numDimensions: Int) {
            typeRef(descriptor, "new")
        }

        override fun visitLdcInsn(value: Any?) {
            constant(k, value)
        }

        override fun visitInvokeDynamicInsn(name: String, descriptor: String, bsm: Handle, vararg args: Any?) {
            descriptorTypes(descriptor).forEach { typeRef(it, "indy") }
            args.forEach { constant(k, it) }
            if (bsm.owner == "java/lang/invoke/LambdaMetafactory" && args.isNotEmpty()) {
                val sam = args[0] as? Type
                val returned = descriptorTypes(descriptor.substringAfter(')')).firstOrNull()
                if (sam != null && returned != null && returned in index.classes) {
                    index.resolveMember(returned, name, sam.descriptor, false)?.let { record(k, it, "sam-lambda") }
                }
            }
        }

        override fun visitTryCatchBlock(start: Label, end: Label, handler: Label, type: String?) {
            type?.let { typeRef(it, "catch") }
        }

        override fun visitLocalVariable(name: String, descriptor: String, signature: String?, start: Label, end: Label, index: Int) {
            if (name.startsWith("\$i\$f\$")) inlineMarker(k, name.removePrefix("\$i\$f\$"))
            descriptorTypes(descriptor).forEach { typeRef(it, "local-variable") }
            signature?.let { sig -> signatureTypes(sig).forEach { typeRef(it, "local-variable") } }
        }
    }

    private fun constant(k: ConsumerClass, value: Any?) {
        when (value) {
            is Type -> when (value.sort) {
                Type.OBJECT -> addTypeRef(k, value.internalName, "class-literal")
                Type.ARRAY -> addTypeRef(k, value.descriptor, "class-literal")
                Type.METHOD -> descriptorTypes(value.descriptor).forEach { addTypeRef(k, it, "indy") }
            }
            is Handle -> memberRef(
                k, value.owner, value.name, value.desc,
                value.tag in Opcodes.H_GETFIELD..Opcodes.H_PUTSTATIC, "method-handle",
            )
            is ConstantDynamic -> descriptorTypes(value.descriptor).forEach { addTypeRef(k, it, "indy") }
        }
    }

    private fun record(k: ConsumerClass, d: Declaration, kind: String) {
        references += Reference(k.project, k.sourceSet, k.cls.name, k.file, d, kind)
    }

    /**
     * Records a reference of [k] to the type of the class [internal], or of its element class for an array. It adds a
     * class of a module that is not published to [unpublished], and a class of [checkedPackage] that no module holds to
     * [unknown].
     *
     * A `$WhenMappings` class holds the switch table of a `when` over an enum. A reference from it of a kind outside
     * [WEAK_KINDS] has the kind `when-over-enum`.
     */
    private fun addTypeRef(k: ConsumerClass, internal: String, kindIn: String) {
        val kind = if (k.cls.name.endsWith("\$WhenMappings") && kindIn !in WEAK_KINDS) "when-over-enum" else kindIn
        val t = elementType(internal) ?: return
        if (t in consumerByName) return
        val c = index.classes[t]
        if (c == null) {
            noteUnpublished(k, t)
            return
        }
        val d = index.typeDeclOf(c) ?: return
        record(k, d, kind)
    }

    private fun noteUnpublished(k: ConsumerClass, t: String) {
        val module = unpublishedOwners[t]
        val name = t.replace('/', '.').replace('$', '.')
        when {
            module != null -> unpublished += UnpublishedHit(name, module, k.project, k.sourceSet, k.cls.name)
            t.startsWith(checkedPackage) -> unknown += UnpublishedHit(name, "", k.project, k.sourceSet, k.cls.name)
        }
    }

    /**
     * Records a reference of [k] to the member [name] of [owner], with the descriptor [desc], and references to [owner]
     * and to the types of [desc]. For a member that a consumer class inherits and does not declare, it records the
     * provider member that the supertypes of the consumer reach, with the kind `inherited-<kind>`.
     */
    private fun memberRef(k: ConsumerClass, owner: String, name: String, desc: String, field: Boolean, kindIn: String) {
        val kind = if (k.cls.name.endsWith("\$WhenMappings")) "when-over-enum" else kindIn
        val o = elementType(owner) ?: return
        if (o in consumerByName) {
            for (t in descriptorTypes(desc)) addTypeRef(k, t, "ref-descriptor")
            val oc = consumerByName.getValue(o).cls
            if (owner.startsWith("[")) return
            if (if (field) oc.field(name, desc) != null else oc.method(name, desc) != null) return
            resolveThroughConsumers(o, name, desc, field, HashSet())?.let { record(k, it, "inherited-$kind") }
            return
        }
        if (o !in index.classes) {
            noteUnpublished(k, o)
            return
        }
        addTypeRef(k, o, "member-owner")
        for (t in descriptorTypes(desc)) addTypeRef(k, t, "ref-descriptor")
        if (owner.startsWith("[")) return
        val d = index.resolveMember(o, name, desc, field) ?: return
        record(k, d, kind)
    }

    /** Records a reference to each provider method that a method of [k] overrides, through the supertypes of [k]. */
    private fun overrides(k: ConsumerClass) {
        val supers = listOfNotNull(k.cls.superName) + k.cls.interfaces
        if (supers.none { it in index.classes || consumerSuperReachesProvider(it, HashSet()) }) return
        for (m in k.cls.methods.values) {
            if (m.access and Opcodes.ACC_STATIC != 0 || m.access and Opcodes.ACC_PRIVATE != 0) continue
            if (m.name == "<init>" || m.name == "<clinit>") continue
            for (s in supers) {
                val d = resolveThroughConsumers(s, m.name, m.descriptor, false, HashSet())
                if (d != null && d.kind != DeclarationKind.TYPE) {
                    record(k, d, "override")
                    break
                }
            }
        }
    }

    private fun consumerSuperReachesProvider(s: String, seen: MutableSet<String>): Boolean {
        if (!seen.add(s)) return false
        if (s in index.classes) return true
        val c = consumerByName[s]?.cls ?: return false
        return listOfNotNull(c.superName).plus(c.interfaces).any { consumerSuperReachesProvider(it, seen) }
    }

    /**
     * The provider declaration of the member [n], with the descriptor [desc], that the class [s] reaches through the
     * supertypes of the consumer classes on its path, or null when the path reaches no provider class that declares it.
     */
    private fun resolveThroughConsumers(s: String, n: String, desc: String, field: Boolean, seen: MutableSet<String>): Declaration? {
        if (!seen.add(s)) return null
        if (s in index.classes) {
            if (!field) index.member(s, n + desc)?.let { return it }
            return index.resolveMember(s, n, desc, field)
        }
        val c = consumerByName[s]?.cls ?: return null
        c.superName?.let { sup -> resolveThroughConsumers(sup, n, desc, field, seen)?.let { return it } }
        for (i in c.interfaces) resolveThroughConsumers(i, n, desc, field, seen)?.let { return it }
        return null
    }

    /**
     * Records a reference of [k] to each inline declaration named [functionName], the name in a `$i$f$` marker, whose
     * class the source map of [k] lists. The marker of a property with an inline getter names the getter, `get<Name>`.
     */
    private fun inlineMarker(k: ConsumerClass, functionName: String) {
        for (d in index.inlineDeclarations) {
            val n = d.simpleName
            if (n != functionName && "get" + n.replaceFirstChar(Char::uppercaseChar) != functionName) continue
            if (d.jvmOwner in k.cls.smapClasses || "${d.jvmOwner}\$DefaultImpls" in k.cls.smapClasses) record(k, d, "inlined")
        }
    }

    /**
     * Records a reference of [k] to each type alias of the providers that the Kotlin signatures of [k] name. The JVM
     * signature of a declaration holds the expansion of an alias, and only the Kotlin metadata holds the alias.
     */
    private fun kotlinMetadataRefs(k: ConsumerClass) {
        val types = mutableListOf<KmType>()
        fun params(ps: List<KmValueParameter>) = ps.forEach { p -> types += p.type; p.varargElementType?.let { types += it } }
        fun function(f: KmFunction) {
            f.receiverParameterType?.let { types += it }
            types += f.returnType
            params(f.valueParameters)
            f.typeParameters.forEach { types += it.upperBounds }
        }
        fun property(p: KmProperty) {
            p.receiverParameterType?.let { types += it }
            types += p.returnType
            p.setterParameter?.let { params(listOf(it)) }
        }
        fun container(dc: KmDeclarationContainer) {
            dc.functions.forEach(::function)
            dc.properties.forEach(::property)
            dc.typeAliases.forEach { types += it.underlyingType; types += it.expandedType }
        }
        when (val meta = k.cls.metadata) {
            is KotlinClassMetadata.Class -> {
                val c: KmClass = meta.kmClass
                container(c)
                types += c.supertypes
                c.constructors.forEach { params(it.valueParameters) }
                c.typeParameters.forEach { types += it.upperBounds }
                c.inlineClassUnderlyingType?.let { types += it }
            }
            is KotlinClassMetadata.FileFacade -> container(meta.kmPackage)
            is KotlinClassMetadata.MultiFileClassPart -> container(meta.kmPackage)
            is KotlinClassMetadata.SyntheticClass -> meta.kmLambda?.function?.let(::function)
            else -> {}
        }
        val seen = HashSet<String>()
        fun walk(t: KmType?) {
            if (t == null) return
            val alias = t.abbreviatedType?.classifier as? KmClassifier.TypeAlias
            if (alias != null && seen.add(alias.name)) index.typeAliases[alias.name]?.let { record(k, it, "typealias-in-signature") }
            t.arguments.forEach { walk(it.type) }
            walk(t.abbreviatedType)
            walk(t.outerType)
            walk(t.flexibleTypeUpperBound?.type)
        }
        types.forEach(::walk)
    }

    /**
     * Records the references that the source pass finds in the sources of [input], to the public and protected
     * constants, type aliases and inline declarations of the providers (`docs/specs/stable-contract.md` §3.2).
     */
    private fun scanSources(input: ConsumerInput) {
        val candidates = (index.constDeclarations.map { it to "const" } + index.typeAliases.values.map { it to "typealias" } +
            index.inlineDeclarations.map { it to "inline" }).filter { (d, _) -> d.visibility == "public" || d.visibility == "protected" }
        if (candidates.isEmpty()) return
        for (root in input.sources) {
            if (!root.isDirectory) continue
            val files = root.walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }
                .sortedBy { it.relativeTo(root).invariantSeparatorsPath }.toList()
            for (file in files) {
                val code = stripComments(file.readText(), java = file.name.endsWith(".java"))
                val relative = file.relativeTo(root).invariantSeparatorsPath
                val filePackage = PACKAGE.find(code)?.groupValues?.get(1) ?: ""
                val imports = IMPORT.findAll(code).map { it.groupValues[1] }.toList()
                for ((d, kind) in candidates) {
                    if (sourceReferences(d, kind, code, filePackage, imports)) {
                        references += Reference(input.project, input.sourceSet, relative, relative, d, "source:$kind")
                    }
                }
            }
        }
    }

    /**
     * Whether [code], the source of a file of the package [filePackage] with [imports], names [d] by the rule of the
     * source pass (`docs/specs/stable-contract.md` §3.2). The name of an inline function counts only before a `(`, a
     * `{` or a `<`, as at a call. What the rule misses is §7.
     */
    private fun sourceReferences(d: Declaration, kind: String, code: String, filePackage: String, imports: List<String>): Boolean {
        val name = d.simpleName
        val pattern = if (kind == "inline") Regex("\\b" + Regex.escape(name) + "\\s*[({<]") else Regex("\\b" + Regex.escape(name) + "\\b")
        if (!pattern.containsMatchIn(code)) return false
        val packageName = ProviderIndex.pkgOf(d.jvmOwner)
        val ownerSimple = d.jvmOwner.substringAfterLast('/').substringBefore('$')
        val topLevel = d.topLevel || kind == "typealias"
        for (im in imports) {
            if (im == "$packageName.$name" || im == "$packageName.*") return true
            if (!topLevel && (im == "$packageName.$ownerSimple" || im.startsWith("$packageName.$ownerSimple."))) return true
        }
        if (filePackage == packageName) return true
        return Regex(Regex.escape("$packageName.") + "(\\w+\\.)*" + Regex.escape(name) + "\\b").containsMatchIn(code)
    }

    companion object {
        /**
         * The kinds of a reference that is not strong ([ReferencedDeclaration.strong]), such as the descriptor of a
         * referenced member and an entry of an `InnerClasses` attribute.
         */
        val WEAK_KINDS = setOf("ref-descriptor", "nesting")
        private val PACKAGE = Regex("(?m)^\\s*package\\s+([\\w.]+)")
        private val IMPORT = Regex("(?m)^\\s*import\\s+([\\w.*]+)")
        private val DESCRIPTOR_CLASS = Regex("L([^;<]+)[;<]")

        /**
         * The frames of [stripComments] for an open string literal and an open raw string literal. A frame that is zero
         * or more is the depth of the braces inside a `${}` template of a Kotlin string.
         */
        private const val STRING = -1
        private const val RAW_STRING = -2

        /**
         * [raw] with its block comments and its line comments taken out. It skips the string literals and the
         * character literals, so that the start of a comment inside one, such as the `//` of a URL, starts none. The
         * source is Kotlin unless [java] is set: a Java block comment does not nest, and a Java string has no template.
         */
        fun stripComments(raw: String, java: Boolean = false): String {
            val out = StringBuilder(raw.length)
            val frames = ArrayDeque<Int>()
            val n = raw.length
            var i = 0
            fun copyTo(end: Int) {
                val j = minOf(end, n)
                out.append(raw, i, j)
                i = j
            }
            while (i < n) {
                val c = raw[i]
                val top = frames.lastOrNull()
                if (top == STRING || top == RAW_STRING) {
                    when {
                        top == RAW_STRING && raw.startsWith("\"\"\"", i) -> {
                            var j = i + 3
                            if (!java) while (j < n && raw[j] == '"') j++
                            copyTo(j)
                            frames.removeLast()
                        }
                        top == STRING && c == '"' -> {
                            copyTo(i + 1)
                            frames.removeLast()
                        }
                        c == '\\' && (top == STRING || java) -> copyTo(i + 2)
                        !java && raw.startsWith("\${", i) -> {
                            copyTo(i + 2)
                            frames.addLast(0)
                        }
                        else -> copyTo(i + 1)
                    }
                    continue
                }
                when {
                    raw.startsWith("//", i) -> while (i < n && raw[i] != '\n' && raw[i] != '\r') i++
                    raw.startsWith("/*", i) -> {
                        var depth = 0
                        while (i < n) {
                            when {
                                raw.startsWith("/*", i) && (depth == 0 || !java) -> {
                                    depth++
                                    i += 2
                                }
                                raw.startsWith("*/", i) -> {
                                    depth--
                                    i += 2
                                    if (depth == 0) break
                                }
                                else -> i++
                            }
                        }
                        out.append(' ')
                    }
                    raw.startsWith("\"\"\"", i) -> {
                        copyTo(i + 3)
                        frames.addLast(RAW_STRING)
                    }
                    c == '"' -> {
                        copyTo(i + 1)
                        frames.addLast(STRING)
                    }
                    c == '\'' || (c == '`' && !java) -> {
                        var j = i + 1
                        while (j < n && raw[j] != c && raw[j] != '\n') j += if (raw[j] == '\\' && c == '\'') 2 else 1
                        copyTo(if (j < n && raw[j] == c) j + 1 else j)
                    }
                    top != null && c == '{' -> {
                        frames[frames.lastIndex] = top + 1
                        copyTo(i + 1)
                    }
                    top != null && c == '}' -> {
                        if (top == 0) frames.removeLast() else frames[frames.lastIndex] = top - 1
                        copyTo(i + 1)
                    }
                    else -> copyTo(i + 1)
                }
            }
            return out.toString()
        }

        fun descriptorTypes(desc: String): List<String> = DESCRIPTOR_CLASS.findAll(desc).map { it.groupValues[1] }.toList()

        /** The class [internal], or the element class of the array descriptor [internal], null for primitive elements. */
        fun elementType(internal: String): String? =
            if (internal.startsWith("[")) DESCRIPTOR_CLASS.find(internal)?.groupValues?.get(1) else internal

        /**
         * The internal names of the class types of the generic [signature]. The name of an inner class type is that of
         * its outer class type, `$` and its own name.
         */
        fun signatureTypes(signature: String): List<String> {
            val out = mutableListOf<String>()
            SignatureReader(signature).accept(object : SignatureVisitor(Opcodes.ASM9) {
                private val open = ArrayDeque<String>()

                override fun visitClassType(name: String) {
                    open.addLast(name)
                    out += name
                }

                override fun visitInnerClassType(name: String) {
                    val inner = open.removeLast() + "$" + name
                    open.addLast(inner)
                    out += inner
                }

                override fun visitEnd() {
                    open.removeLastOrNull()
                }
            })
            return out
        }
    }
}

internal fun consumerClasses(inputs: List<ConsumerInput>): List<ConsumerClass> =
    inputs.flatMap { input -> ClassFiles.read(input.classes).map { ConsumerClass(input.project, input.sourceSet, it) } }
