package xdl.stablecontract

import kotlin.metadata.ClassKind
import kotlin.metadata.KmClass
import kotlin.metadata.KmClassifier
import kotlin.metadata.KmPackage
import kotlin.metadata.KmProperty
import kotlin.metadata.KmType
import kotlin.metadata.KmValueParameter
import kotlin.metadata.MemberKind
import kotlin.metadata.Modality
import kotlin.metadata.Visibility
import kotlin.metadata.isConst
import kotlin.metadata.isData
import kotlin.metadata.isFunInterface
import kotlin.metadata.isInline
import kotlin.metadata.isNullable
import kotlin.metadata.isValue
import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.jvm.fieldSignature
import kotlin.metadata.jvm.getterSignature
import kotlin.metadata.jvm.setterSignature
import kotlin.metadata.jvm.signature
import kotlin.metadata.jvm.syntheticMethodForAnnotations
import kotlin.metadata.jvm.syntheticMethodForDelegate
import kotlin.metadata.kind
import kotlin.metadata.modality
import kotlin.metadata.visibility
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

/**
 * A declaration of a published module, the unit that the coverage check reports and that an annotation covers
 * (`docs/specs/stable-contract.md` §3.2). [ProviderIndex] makes one for each type, function, property, constructor and
 * type alias, and folds the JVM members of each into it.
 *
 * [key] is its identity in [ProviderIndex.declarations], such as `fun|<class>|<name><descriptor>` or
 * `type|<qualified name>`. [display] is its text in the failure message and in the report.
 */
internal class Declaration(
    val key: String,
    val kind: DeclarationKind,
    val module: String,
    /**
     * The qualified name of its declaring type, with a companion object folded into its outer type, or
     * `<package> [<file>]` for a declaration at the top level of a file. A type has its own name.
     */
    val ownerType: String,
    val display: String,
    /** The internal name of the class file that declares it. */
    val jvmOwner: String,
) {
    /**
     * A name of `VISIBILITY_ORDER`, narrowed for a member to the visibility of the classes around it. A member that the
     * index folds into no Kotlin declaration has `?`.
     */
    var visibility = "public"
    /** For a type, its kind in the words of the report, such as `sealed interface` or `java class`. */
    var typeKind = ""
    /** Whether it is at the top level of a file, where no type covers it (`docs/specs/stable-contract.md` §2.3). */
    var topLevel = false
    /**
     * Whether it is an inline function or a property with an inline getter. The bytecode of a consumer shows a call of
     * it only by a `$i$f$` marker (`docs/specs/stable-contract.md` §7).
     */
    var inline = false
    var isConst = false
    /** Whether it carries the annotation itself, and not through its type. */
    var annotated = false
    /** The path of its source file under its source root ([JvmClass.sourcePath]). */
    var sourcePath: String? = null
    /** The first line of the code of its method, its getter or its constructor, null for a type or an abstract member. */
    var line: Int? = null
    /** The name that the source pass finds in the consumer sources, `<init>` for a constructor. */
    var simpleName = ""

    val location: String get() = (sourcePath ?: jvmOwner) + (line?.let { ":$it" } ?: "")
}

/**
 * The index of the classes of the published modules by their [Declaration]s. It folds each JVM member of a class into
 * its Kotlin declaration, by the Kotlin metadata of the class (`docs/specs/stable-contract.md` §3.2). A reference to a
 * getter, a `$default` bridge or a `DefaultImpls` method is then a reference to its declaration.
 *
 * The index grows after its build. [resolveMember] folds a member that the metadata does not name when a reference
 * reaches it, and adds a [DeclarationKind.MEMBER] declaration for a member that it cannot fold.
 */
internal class ProviderIndex(providers: List<ProviderInput>) {
    val classes = HashMap<String, JvmClass>()
    private val moduleOf = HashMap<String, String>()
    /**
     * The declaration of each JVM member, by the internal name of its class, then by the key of the member. The key is
     * the name and the descriptor of a method, and `F:<name>:<descriptor>` for a field.
     */
    private val memberMap = HashMap<String, HashMap<String, Declaration>>()
    /** The memo of [typeDeclOf], which holds null for a class that declares no type. */
    private val typeDecl = HashMap<String, Declaration?>()
    val declarations = LinkedHashMap<String, Declaration>()
    val inlineDeclarations = mutableListOf<Declaration>()
    val constDeclarations = mutableListOf<Declaration>()
    /** The type aliases, by their qualified name as the Kotlin metadata spells it, such as `xdl/eval/Alias`. */
    val typeAliases = LinkedHashMap<String, Declaration>()

    init {
        for (provider in providers) {
            for (c in ClassFiles.read(provider.files)) {
                if (classes.putIfAbsent(c.name, c) == null) moduleOf[c.name] = provider.module
            }
        }
        val sorted = classes.values.sortedBy { it.name }
        sorted.forEach(::indexClass)
        sorted.forEach(::indexCompanionStatics)
        sorted.forEach { typeDeclOf(it) }
    }

    fun moduleOf(className: String): String? = moduleOf[className]

    private fun newDecl(key: String, kind: DeclarationKind, ownerType: String, display: String, owner: JvmClass): Declaration =
        declarations.getOrPut(key) {
            Declaration(key, kind, moduleOf.getValue(owner.name), ownerType, display, owner.name).also {
                it.sourcePath = owner.sourcePath
            }
        }

    /**
     * The declaration of the type of [c]. A companion object has that of its outer type, and a synthetic class, such
     * as a lambda or a `DefaultImpls`, that of the class it belongs to. It is null for a file facade, and for a class
     * whose Kotlin metadata is of a kind that `KotlinClassMetadata` does not know.
     */
    fun typeDeclOf(c: JvmClass): Declaration? {
        if (c.name in typeDecl) return typeDecl[c.name]
        var d: Declaration? = null
        val meta = c.metadata
        if (meta is KotlinClassMetadata.Class) {
            val k = meta.kmClass
            val outer = c.outerName?.let(classes::get)
            if (k.kind == ClassKind.COMPANION_OBJECT && outer != null) {
                d = typeDeclOf(outer)
            } else {
                val tn = kname(k.name)
                d = newDecl("type|$tn", DeclarationKind.TYPE, tn, tn, c).also {
                    it.visibility = effectiveVisibility(c)
                    it.typeKind = typeKindOf(k)
                    it.annotated = STABLE_CONTRACT_DESCRIPTOR in c.annotations
                    it.simpleName = simple(tn)
                }
            }
        } else if (meta is KotlinClassMetadata.SyntheticClass) {
            val host = c.outerName ?: enclosingByName(c.name)
            if (host != null) classes[host]?.let { d = typeDeclOf(it) }
        } else if (meta == null) {
            val tn = javaName(c)
            d = newDecl("type|$tn", DeclarationKind.TYPE, tn, tn, c).also {
                it.visibility = if (c.access and Opcodes.ACC_PUBLIC != 0) "public" else "package"
                it.typeKind = if (c.access and Opcodes.ACC_INTERFACE != 0) "java interface" else "java class"
                it.annotated = STABLE_CONTRACT_DESCRIPTOR in c.annotations
                it.simpleName = simple(tn)
            }
        }
        typeDecl[c.name] = d
        return d
    }

    private fun javaName(c: JvmClass): String {
        if (c.outerName != null && c.innerName != null) {
            val outer = classes[c.outerName]
            return (outer?.let(::javaName) ?: c.outerName.replace('/', '.')) + "." + c.innerName
        }
        return c.name.replace('/', '.')
    }

    fun isCompanion(c: JvmClass): Boolean =
        (c.metadata as? KotlinClassMetadata.Class)?.kmClass?.kind == ClassKind.COMPANION_OBJECT && c.outerName in classes

    private fun effectiveVisibility(c: JvmClass): String {
        val own = ownVisibility(c)
        if (own != "public" && own != "protected") return own
        val outer = c.outerName?.let(classes::get) ?: return own
        val o = effectiveVisibility(outer)
        return if (o != "public" && o != "protected") o else own
    }

    private fun ownVisibility(c: JvmClass): String {
        val meta = c.metadata
        if (meta is KotlinClassMetadata.Class) return vis(meta.kmClass.visibility)
        if (meta == null) return if (c.access and Opcodes.ACC_PUBLIC != 0) "public" else "package"
        return "synthetic"
    }

    private fun members(cls: String): HashMap<String, Declaration> = memberMap.getOrPut(cls) { HashMap() }

    private fun indexClass(c: JvmClass) {
        val td = typeDeclOf(c)
        when (val meta = c.metadata) {
            is KotlinClassMetadata.Class -> if (td != null) indexKotlinClass(c, meta.kmClass, td)
            is KotlinClassMetadata.FileFacade -> indexPackage(c, meta.kmPackage)
            is KotlinClassMetadata.MultiFileClassPart -> indexPackage(c, meta.kmPackage)
            null -> if (td != null) indexJavaClass(c, td)
            else -> {}
        }
    }

    /**
     * Indexes the members of the Kotlin class [c], whose type is [td], by their JVM names. A synthesized member, a
     * member of `Any`, and a member that the compiler writes for an enum, a data or a value class fold into [td]. The
     * declaration of a function of an interface is also that of its static method in `DefaultImpls`, whose first
     * parameter is the interface.
     */
    private fun indexKotlinClass(c: JvmClass, k: KmClass, td: Declaration) {
        val ck = k.kind
        val companion = ck == ClassKind.COMPANION_OBJECT && c.outerName in classes
        val ownerName = if (companion) td.ownerType + "." + simple(k.name) else kname(k.name)
        val classVis = effectiveVisibility(c)
        val mm = members(c.name)
        for (f in k.functions) {
            val sig = f.signature ?: continue
            val jk = sig.name + sig.descriptor
            val d = if (f.kind == MemberKind.SYNTHESIZED || jk in ANY_MEMBERS) td else {
                val recv = f.receiverParameterType?.let { " on " + renderType(it) } ?: ""
                newDecl("fun|${c.name}|$jk", DeclarationKind.FUNCTION, td.ownerType,
                    "$ownerName.${f.name}${renderParams(f.valueParameters)}$recv", c).also {
                    it.visibility = narrower(classVis, vis(f.visibility))
                    it.inline = f.isInline
                    if (it.inline) inlineDeclarations += it
                    val method = c.method(sig.name, sig.descriptor)
                    it.annotated = method?.annotations?.contains(STABLE_CONTRACT_DESCRIPTOR) == true
                    it.line = method?.firstLine
                    it.simpleName = f.name
                    if (ck == ClassKind.INTERFACE) {
                        members("${c.name}\$DefaultImpls")[sig.name + "(L${c.name};" + sig.descriptor.substring(1)] = it
                    }
                }
            }
            mm[jk] = d
        }
        for (p in k.properties) {
            if (p.kind == MemberKind.SYNTHESIZED) continue
            val recvPrefix = p.receiverParameterType?.let { renderType(it) + "." } ?: ""
            val recv = p.receiverParameterType?.let { " on " + renderType(it) } ?: ""
            val d = newDecl("prop|${c.name}|$recvPrefix${p.name}", DeclarationKind.PROPERTY, td.ownerType,
                "$ownerName.${p.name}$recv", c)
            d.visibility = narrower(classVis, vis(p.visibility))
            d.isConst = p.isConst
            if (d.isConst) constDeclarations += d
            if (p.getter.isInline) {
                d.inline = true
                inlineDeclarations += d
            }
            d.annotated = propertyAnnotated(c, p)
            d.line = propertyLine(c, p)
            d.simpleName = p.name
            putProp(c, if (companion) c.outerName else c.name, p, d, mm)
        }
        for (ctor in k.constructors) {
            val sig = ctor.signature ?: continue
            val d = newDecl("ctor|${c.name}|${sig.descriptor}", DeclarationKind.CONSTRUCTOR, td.ownerType,
                kname(k.name) + renderParams(ctor.valueParameters), c)
            d.visibility = narrower(classVis, vis(ctor.visibility))
            val method = c.method("<init>", sig.descriptor)
            d.annotated = method?.annotations?.contains(STABLE_CONTRACT_DESCRIPTOR) == true
            d.line = method?.firstLine
            d.simpleName = "<init>"
            mm[sig.name + sig.descriptor] = d
        }
        for (m in c.methods.keys) {
            if (m in mm) continue
            val n = m.substringBefore('(')
            when {
                ck == ClassKind.ENUM_CLASS && n in setOf("values", "valueOf", "getEntries", "\$values") -> mm[m] = td
                k.isData && (n.startsWith("component") || n == "copy" || n == "copy\$default") -> mm[m] = td
                k.isValue && n in VALUE_CLASS_MEMBERS -> mm[m] = td
                m in ANY_MEMBERS -> mm[m] = td
            }
        }
        val entries = k.kmEnumEntries.map { it.name }.toSet()
        for (f in c.fields.keys) {
            if ("F:$f" in mm) continue
            val n = f.substringBefore(':')
            when {
                n == "INSTANCE" || n == "\$VALUES" || n == "\$ENTRIES" -> mm["F:$f"] = td
                ck == ClassKind.ENUM_CLASS && n in entries -> mm["F:$f"] = td
                k.companionObject != null && n == k.companionObject -> mm["F:$f"] = td
            }
        }
    }

    /**
     * Whether [p] carries the annotation, which the compiler writes on the synthetic `$annotations` method of the
     * property (`docs/specs/stable-contract.md` §2.1).
     */
    private fun propertyAnnotated(c: JvmClass, p: KmProperty): Boolean {
        val sig = p.syntheticMethodForAnnotations ?: return false
        val holders = listOfNotNull(c, classes["${c.name}\$DefaultImpls"], c.outerName?.let(classes::get))
        return holders.any { it.method(sig.name, sig.descriptor)?.annotations?.contains(STABLE_CONTRACT_DESCRIPTOR) == true }
    }

    private fun propertyLine(c: JvmClass, p: KmProperty): Int? =
        listOfNotNull(p.getterSignature, p.setterSignature).firstNotNullOfOrNull { c.method(it.name, it.descriptor)?.firstLine }

    private fun indexJavaClass(c: JvmClass, td: Declaration) {
        val mm = members(c.name)
        for (m in c.methods.values) {
            if (m.access and Opcodes.ACC_SYNTHETIC != 0) continue
            val d = if (m.name == "<init>") {
                newDecl("ctor|${c.name}|${m.descriptor}", DeclarationKind.CONSTRUCTOR, td.ownerType, "${td.ownerType}(${m.descriptor})", c)
            } else {
                newDecl("fun|${c.name}|${m.name}${m.descriptor}", DeclarationKind.FUNCTION, td.ownerType,
                    "${td.ownerType}.${m.name}${m.descriptor}", c)
            }
            d.visibility = when {
                m.access and Opcodes.ACC_PUBLIC != 0 -> "public"
                m.access and Opcodes.ACC_PROTECTED != 0 -> "protected"
                else -> "package"
            }
            d.annotated = STABLE_CONTRACT_DESCRIPTOR in m.annotations
            d.line = m.firstLine
            d.simpleName = m.name
            mm[m.name + m.descriptor] = d
        }
        for (f in c.fields.values) {
            val d = newDecl("field|${c.name}|${f.name}", DeclarationKind.PROPERTY, td.ownerType, "${td.ownerType}.${f.name}", c)
            d.annotated = STABLE_CONTRACT_DESCRIPTOR in f.annotations
            d.simpleName = f.name
            mm["F:${f.name}:${f.descriptor}"] = d
        }
    }

    private fun indexPackage(c: JvmClass, pkg: KmPackage) {
        val file = c.sourceFile ?: simple(c.name)
        val container = pkgOf(c.name) + " [" + file + "]"
        val mm = members(c.name)
        for (f in pkg.functions) {
            val sig = f.signature ?: continue
            val recv = f.receiverParameterType?.let { " on " + renderType(it) } ?: ""
            val d = newDecl("fun|${c.name}|${sig.name}${sig.descriptor}", DeclarationKind.FUNCTION, container,
                pkgOf(c.name) + "." + f.name + renderParams(f.valueParameters) + recv + "  [" + file + "]", c)
            d.topLevel = true
            d.visibility = vis(f.visibility)
            d.inline = f.isInline
            if (d.inline) inlineDeclarations += d
            val method = c.method(sig.name, sig.descriptor)
            d.annotated = method?.annotations?.contains(STABLE_CONTRACT_DESCRIPTOR) == true
            d.line = method?.firstLine
            d.simpleName = f.name
            mm[sig.name + sig.descriptor] = d
        }
        for (p in pkg.properties) {
            val recv = p.receiverParameterType?.let { renderType(it) + "." } ?: ""
            val d = newDecl("prop|${c.name}|$recv${p.name}", DeclarationKind.PROPERTY, container,
                pkgOf(c.name) + "." + p.name + (if (recv.isEmpty()) "" else " on " + recv.dropLast(1)) + "  [" + file + "]", c)
            d.topLevel = true
            d.visibility = vis(p.visibility)
            d.isConst = p.isConst
            if (d.isConst) constDeclarations += d
            if (p.getter.isInline) {
                d.inline = true
                inlineDeclarations += d
            }
            d.annotated = propertyAnnotated(c, p)
            d.line = propertyLine(c, p)
            d.simpleName = p.name
            putProp(c, c.name, p, d, mm)
        }
        for (ta in pkg.typeAliases) {
            val qn = c.name.substringBeforeLast('/', "").let { if (it.isEmpty()) ta.name else "$it/${ta.name}" }
            val d = newDecl("typealias|$qn", DeclarationKind.TYPE_ALIAS, container,
                kname(qn) + " = " + renderType(ta.expandedType) + "  [" + file + "]", c)
            d.topLevel = true
            d.visibility = vis(ta.visibility)
            d.annotated = ta.annotations.any { it.className == STABLE_CONTRACT_CLASS }
            d.simpleName = ta.name
            typeAliases[qn] = d
        }
    }

    /**
     * Folds the JVM members of [p] into [d]: its accessors, its `$annotations` and `$delegate` methods and its field.
     * [fieldHolder] is the class that holds the field, the outer class for a property of a companion object.
     */
    private fun putProp(c: JvmClass, fieldHolder: String?, p: KmProperty, d: Declaration, mm: HashMap<String, Declaration>) {
        for (m in listOfNotNull(p.getterSignature, p.setterSignature, p.syntheticMethodForAnnotations, p.syntheticMethodForDelegate)) {
            mm[m.name + m.descriptor] = d
        }
        val f = p.fieldSignature ?: return
        val fk = "F:${f.name}:${f.descriptor}"
        if (fieldHolder != null) members(fieldHolder)[fk] = d
        mm[fk] = d
    }

    /**
     * Folds the static twin of each method of the companion object [c], which `@JvmStatic` writes in the outer class,
     * into the declaration of the method.
     */
    private fun indexCompanionStatics(c: JvmClass) {
        if (!isCompanion(c)) return
        val outer = classes.getValue(c.outerName!!)
        val om = members(outer.name)
        for ((k, v) in members(c.name)) {
            if (!k.startsWith("F:") && k in outer.methods) om.putIfAbsent(k, v)
        }
    }

    /**
     * The declaration that a reference to the JVM member [name] of [owner], with the descriptor [desc], reaches. It is
     * null when no provider class on the path declares the member. When [owner] does not declare it, the lookup goes on
     * in the superclass of [owner], then in its interfaces. A member of [owner] that the index has not folded takes its
     * declaration from `fallback`.
     */
    fun resolveMember(owner: String, name: String, desc: String, field: Boolean): Declaration? =
        resolveMember(owner, name, desc, field, HashSet())

    private fun resolveMember(owner: String, name: String, desc: String, field: Boolean, seen: MutableSet<String>): Declaration? {
        if (!seen.add(owner)) return null
        val c = classes[owner] ?: return null
        val key = if (field) "F:$name:$desc" else name + desc
        members(owner)[key]?.let { return it }
        val declared = if (field) c.field(name, desc) != null else c.method(name, desc) != null
        if (declared) return fallback(c, name, desc, field)
        c.superName?.let { s -> resolveMember(s, name, desc, field, seen)?.let { return it } }
        for (i in c.interfaces) resolveMember(i, name, desc, field, seen)?.let { return it }
        return null
    }

    /** The declaration of the member [key] of [cls], keyed as in [memberMap], with no fold and no lookup in supertypes. */
    fun member(cls: String, key: String): Declaration? = memberMap[cls]?.get(key)

    /**
     * The declaration of a JVM member of [c] that the metadata does not name, folded by its JVM name:
     *
     * - the bridge of default values of a constructor, or the `$default` bridge of a function, into the overload whose
     *   parameters make its descriptor, after the receiver of a member function and before the masks of the default
     *   values and the marker or the handler;
     * - any other synthetic constructor or `$default` bridge, an `-impl` method or a mangled name, into a constructor or
     *   a function of the same base name whose parameters start its descriptor, with [c] as an added first parameter or
     *   not, else into the only one of that name;
     * - an accessor `get`, `set` or `is`, into its property;
     * - a method named as a member of an enum class, such as `values`, and the field `INSTANCE` or `Companion`, into
     *   the type.
     *
     * Any other member gets a [DeclarationKind.MEMBER] declaration of its own. When the parameters of several overloads
     * start the descriptor, it takes the one with the most parameters, and of those the first by its key.
     */
    private fun fallback(c: JvmClass, name: String, desc: String, field: Boolean): Declaration {
        val mm = members(c.name)
        val td = typeDeclOf(c)
        if (!field) {
            var base = name.removeSuffix("\$default").removeSuffix("-impl")
            val dash = base.indexOf('-')
            if (dash > 0) base = base.substring(0, dash)
            val b = base
            val candidates = mm.entries.filter { !it.key.startsWith("F:") }
                .filter { val n = it.key.substringBefore('('); n == b || n.startsWith("$b-") }
                .map { it.value }.distinct()
            if (candidates.isNotEmpty()) {
                overload(c, mm, name, b, desc)?.let { return it }
                if (candidates.size == 1) return candidates.single()
            }
            for (pre in listOf("get", "set", "is")) {
                if (base.startsWith(pre) && base.length > pre.length) {
                    val pn = base[pre.length].lowercaseChar() + base.substring(pre.length + 1)
                    mm.values.firstOrNull { it.kind == DeclarationKind.PROPERTY && (it.key.endsWith("|$pn") || it.key.endsWith("|$base")) }
                        ?.let { return it }
                }
            }
            if (name in setOf("values", "valueOf", "getEntries", "ordinal", "name") && td != null) return td
        }
        if (field && td != null && (name == "INSTANCE" || name == "Companion")) return td
        val tn = td?.ownerType ?: (pkgOf(c.name) + " [" + c.sourceFile + "]")
        val d = newDecl("raw|${c.name}|${if (field) "F:" else ""}$name$desc", DeclarationKind.MEMBER, tn, "$tn#$name$desc", c)
        d.visibility = "?"
        d.simpleName = name
        mm[if (field) "F:$name:$desc" else name + desc] = d
        return d
    }

    /**
     * The declaration among the overloads of [mm] that the bridge [name] with the descriptor [desc] belongs to, or null
     * when no overload fits. The bridge of default values, a `$default` method or a synthetic constructor, takes the
     * overload that [isBridgeOf] accepts. Any other bridge, and one that no overload accepts, takes the overload named
     * [base] with the most parameters among those whose parameters start the descriptor, after [c] as a first
     * parameter or not, and the first of them by key when several have that many.
     */
    private fun overload(c: JvmClass, mm: Map<String, Declaration>, name: String, base: String, desc: String): Declaration? {
        fun named(n: String) = mm.entries.filter { !it.key.startsWith("F:") && it.key.substringBefore('(') == n }.sortedBy { it.key }
        fun params(key: String) = Type.getArgumentTypes(key.substring(key.indexOf('('))).map { it.descriptor }
        val bridge = Type.getArgumentTypes(desc).map { it.descriptor }
        val constructor = name == "<init>"
        if (constructor || name.endsWith("\$default")) {
            named(name.removeSuffix("\$default")).firstOrNull { isBridgeOf(c, it.key, params(it.key), bridge, constructor) }
                ?.let { return it.value }
        }
        val receiver = "L${c.name};"
        fun starts(list: List<String>, prefix: List<String>) = list.size >= prefix.size && list.subList(0, prefix.size) == prefix
        return named(base)
            .filter { val p = params(it.key); starts(bridge, p) || (bridge.firstOrNull() == receiver && starts(bridge.drop(1), p)) }
            .maxByOrNull { params(it.key).size }?.value
    }

    /**
     * Whether the parameters [bridge] are those of the bridge of default values of the overload [key], whose
     * parameters are [params]: the receiver [c] for a member that is not static, then [params], then the `int` masks,
     * one for each 32 parameters, then the marker, `DefaultConstructorMarker` for a constructor and an `Object` for a
     * function. A constructor may have no mask: the constructor that takes only the marker is the synthetic one of a
     * sealed class or of a private constructor.
     */
    private fun isBridgeOf(c: JvmClass, key: String, params: List<String>, bridge: List<String>, constructor: Boolean): Boolean {
        if (bridge.lastOrNull() != if (constructor) DEFAULT_CONSTRUCTOR_MARKER else "Ljava/lang/Object;") return false
        val member = !constructor && c.methods[key]?.let { it.access and Opcodes.ACC_STATIC == 0 } == true
        val head = (if (member) listOf("L${c.name};") else emptyList()) + params
        val masks = bridge.size - 1 - head.size
        return masks in (if (constructor) 0 else 1)..maxOf(1, (params.size + 31) / 32) &&
            bridge.subList(0, head.size) == head && bridge.subList(head.size, bridge.size - 1).all { it == "I" }
    }

    companion object {
        /** The descriptor of the last parameter of a synthetic constructor. */
        private const val DEFAULT_CONSTRUCTOR_MARKER = "Lkotlin/jvm/internal/DefaultConstructorMarker;"

        /** The JVM members of `Any` that a class overrides, which fold into its type. */
        val ANY_MEMBERS = setOf("toString()Ljava/lang/String;", "hashCode()I", "equals(Ljava/lang/Object;)Z")
        /** The names of the methods that the compiler writes for a value class, which fold into its type. */
        private val VALUE_CLASS_MEMBERS =
            setOf("box-impl", "unbox-impl", "constructor-impl", "equals-impl", "equals-impl0", "hashCode-impl", "toString-impl")
        /** The visibilities of a [Declaration], from the widest to the narrowest, the order of [narrower]. */
        private val VISIBILITY_ORDER =
            listOf("public", "protected", "internal", "package", "private", "private_to_this", "local", "synthetic", "?")

        fun kname(kmName: String) = kmName.replace('/', '.')

        fun pkgOf(internal: String) = internal.substringBeforeLast('/', "").replace('/', '.')

        fun simple(s: String) = s.substring(maxOf(s.lastIndexOf('/'), s.lastIndexOf('.')) + 1)

        fun enclosingByName(n: String): String? = n.lastIndexOf('$').takeIf { it >= 0 }?.let { n.substring(0, it) }

        fun vis(v: Visibility): String = v.name.lowercase()

        fun narrower(a: String, b: String): String =
            if (VISIBILITY_ORDER.indexOf(a) >= VISIBILITY_ORDER.indexOf(b)) a else b

        /**
         * The short form of [t] in a [Declaration.display], the simple name of its class or its alias, or `T` for a
         * type parameter, with no type argument.
         */
        fun renderType(t: KmType?): String {
            if (t == null) return "?"
            t.abbreviatedType?.let { return renderType(it) }
            val s = when (val cl = t.classifier) {
                is KmClassifier.Class -> simple(cl.name)
                is KmClassifier.TypeAlias -> simple(cl.name)
                is KmClassifier.TypeParameter -> "T"
            }
            return s + if (t.isNullable) "?" else ""
        }

        fun renderParams(ps: List<KmValueParameter>) = ps.joinToString(", ", "(", ")") { renderType(it.type) }

        fun typeKindOf(k: KmClass): String {
            var base = when (k.kind) {
                ClassKind.CLASS -> "class"
                ClassKind.INTERFACE -> if (k.isFunInterface) "fun interface" else "interface"
                ClassKind.ENUM_CLASS -> "enum class"
                ClassKind.ENUM_ENTRY -> "enum entry"
                ClassKind.ANNOTATION_CLASS -> "annotation class"
                ClassKind.OBJECT -> "object"
                ClassKind.COMPANION_OBJECT -> "companion object"
            }
            if (k.isData) base = "data $base"
            if (k.isValue) base = "value $base"
            if (k.modality == Modality.SEALED) base = "sealed $base"
            return base
        }
    }
}
