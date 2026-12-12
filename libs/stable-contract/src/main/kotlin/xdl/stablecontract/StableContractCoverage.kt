package xdl.stablecontract

import java.io.File

/** The class directories and the source directories of the source set [sourceSet] of the consumer [project]. */
internal class ConsumerInput(val project: String, val sourceSet: String, val classes: List<File>, val sources: List<File>)

/**
 * The jars or class directories of a provider [module], which the caller of [StableContractFiles.analyzeCoverage]
 * marks as [published] or not (`docs/specs/stable-contract.md` §3.2).
 */
internal class ProviderInput(val module: String, val published: Boolean, val files: List<File>)

/**
 * The kinds of a [Declaration], with the [label] that the failure message and the report write. [MEMBER] is a JVM
 * member that the index folds into no Kotlin declaration (`fallback` of [ProviderIndex]).
 */
internal enum class DeclarationKind(val label: String) {
    TYPE("type"), FUNCTION("fun"), PROPERTY("prop"), CONSTRUCTOR("ctor"), TYPE_ALIAS("typealias"), MEMBER("raw"),
}

/** A declaration that the consumers reference, with its coverage and the columns of its row of the report. */
internal class ReferencedDeclaration(
    val declaration: Declaration,
    /** Whether it is covered, by the rule of `docs/specs/stable-contract.md` §3.2. */
    val covered: Boolean,
    /** `main` when a `main` source set references it, and `test-only` otherwise. */
    val mainOrTestOnly: String,
    val refKinds: Set<String>,
    /** Whether a reference of a kind outside [ReferenceScanner.WEAK_KINDS] exists. */
    val strong: Boolean,
    val consumerProjects: Set<String>,
    /** The number of consumer files with a strong reference. */
    val consumerFiles: Int,
    /** The reference that the failure message names, a strong one when there is one, from a `main` source set first. */
    val example: Reference,
    /** For a type, the number of its public and protected members, null for a member. */
    val publicMembers: Int?,
    /** For a type, the number of its members that the consumers reference, null for a member. */
    val referencedMembers: Int?,
    /** For a type, the provider types among its supertypes, at any depth. */
    val providerSupertypes: List<String>,
)

/**
 * A class that no published module holds, with one consumer that references it. [module] is the module that is not
 * published, or empty when no module holds the class.
 */
internal class UnpublishedReference(
    val className: String,
    val module: String,
    val project: String,
    val sourceSet: String,
    val consumer: String,
)

/**
 * The result of the coverage check: each referenced declaration, the dead annotations, and the references to classes
 * that no published module holds (`docs/specs/stable-contract.md` §3.2).
 */
internal class CoverageResult(
    val references: List<ReferencedDeclaration>,
    val dead: List<Declaration>,
    val unpublished: List<UnpublishedReference>,
    val unknown: List<UnpublishedReference>,
) {
    val uncovered: List<ReferencedDeclaration> get() = references.filter { !it.covered }

    /**
     * The failure message of `docs/specs/stable-contract.md` §3.2, with [closingLine] as its last line, or null when
     * the check passes.
     */
    fun failureMessage(closingLine: String): String? {
        if (uncovered.isEmpty() && dead.isEmpty() && unpublished.isEmpty() && unknown.isEmpty()) return null
        return buildString {
            if (uncovered.isNotEmpty()) {
                appendLine(
                    "Declarations of the published modules that the consumers reference, with no @StableContract on them or on " +
                        "their declaring type (${uncovered.size}). Annotate each, or its declaring type (docs/specs/stable-contract.md):"
                )
                for (r in uncovered) {
                    val d = r.declaration
                    appendLine("  ${d.module}  ${d.kind.label} ${d.display}  (${d.location})  referenced by ${consumerOf(r.example)}")
                }
            }
            if (dead.isNotEmpty()) {
                appendLine("Declarations with @StableContract that no consumer references, nor a member of them (${dead.size}). Remove the annotation:")
                for (d in dead) appendLine("  ${d.module}  ${d.kind.label} ${d.display}  (${d.location})")
            }
            if (unpublished.isNotEmpty()) {
                appendLine("Classes of modules that are not published, which the consumers reference (${unpublished.size}):")
                for (u in unpublished) {
                    appendLine("  ${u.module}  ${u.className}  referenced by ${u.project} ${consumerName(u.consumer)} (${u.sourceSet})")
                }
            }
            if (unknown.isNotEmpty()) {
                appendLine("Classes that the consumers reference and that no module of the check holds (${unknown.size}):")
                for (u in unknown) {
                    appendLine("  ${u.className}  referenced by ${u.project} ${consumerName(u.consumer)} (${u.sourceSet})")
                }
            }
            appendLine(closingLine)
        }
    }

    private fun consumerOf(r: Reference) = "${r.project} ${consumerName(r.consumer)} (${r.sourceSet})"

    private fun consumerName(consumer: String) =
        if (consumer.endsWith(".kt") || consumer.endsWith(".java")) consumer else consumer.replace('/', '.')

    /**
     * The report of `docs/specs/stable-contract.md` §3.2, a table separated by tabs, with a row for each declaration of
     * [references] under the header [COLUMNS].
     */
    fun report(): String = buildString {
        appendLine(COLUMNS.joinToString("\t"))
        for (r in references) {
            val d = r.declaration
            appendLine(
                listOf(
                    d.module, d.ownerType, d.kind.label, d.display, d.typeKind, d.visibility, r.mainOrTestOnly,
                    r.strong.toString(), r.consumerProjects.sorted().joinToString(","), r.consumerFiles.toString(),
                    r.refKinds.sorted().joinToString(","), d.annotated.toString(), r.covered.toString(), d.sourcePath ?: "",
                    d.line?.toString() ?: "", consumerOf(r.example), r.publicMembers?.toString() ?: "",
                    r.referencedMembers?.toString() ?: "", r.providerSupertypes.joinToString(","), d.key,
                ).joinToString("\t")
            )
        }
    }

    companion object {
        val COLUMNS = listOf(
            "provider_project", "provider_type", "decl_kind", "declaration", "type_kind", "visibility", "main_or_test_only",
            "strong", "consumer_projects", "n_consumer_files", "ref_kinds", "annotated", "covered", "source_file", "line",
            "example_consumer", "public_members", "referenced_members", "provider_supertypes", "key",
        )
    }
}

/** The coverage check of `docs/specs/stable-contract.md` §3.2. */
internal object StableContractCoverage {
    /**
     * The result of the check of [consumers] against [providers], by the rules of `docs/specs/stable-contract.md` §3.2.
     * A class of [checkedPackage], an internal name prefix, that no module holds is a failure.
     */
    fun analyze(consumers: List<ConsumerInput>, providers: List<ProviderInput>, checkedPackage: String = "xdl/"): CoverageResult {
        val index = ProviderIndex(providers.filter { it.published })
        val unpublishedOwners = LinkedHashMap<String, String>()
        for (p in providers.filter { !it.published }) {
            for (name in ClassFiles.classNames(p.files)) if (name !in index.classes) unpublishedOwners.putIfAbsent(name, p.module)
        }
        val scanner = ReferenceScanner(index, unpublishedOwners, consumerClasses(consumers), checkedPackage)
        scanner.scan(consumers)

        // Each referenced member also references its declaring type.
        val byDeclaration = LinkedHashMap<Declaration, MutableList<Reference>>()
        for (r in scanner.references) byDeclaration.getOrPut(r.declaration) { mutableListOf() } += r
        for ((d, refs) in byDeclaration.entries.toList()) {
            if (d.kind == DeclarationKind.TYPE || d.topLevel) continue
            val type = index.declarations["type|${d.ownerType}"] ?: continue
            val typeRefs = byDeclaration.getOrPut(type) { mutableListOf() }
            for (r in refs) typeRefs += Reference(r.project, r.sourceSet, r.consumer, r.consumerFile, type, "owner-of-member")
        }

        // Coverage
        val members = index.declarations.values.filter { it.kind != DeclarationKind.TYPE && !it.topLevel }.groupBy { it.ownerType }
        fun typeOf(d: Declaration) = index.declarations["type|${d.ownerType}"]
        val annotatedCompanions = index.classes.values.filter { index.isCompanion(it) && STABLE_CONTRACT_DESCRIPTOR in it.annotations }
        val annotatedCompanionOwners = annotatedCompanions.mapNotNullTo(HashSet()) { it.outerName }
        // The annotation of a companion object, the class of `Declaration.jvmOwner`, also covers a member of it.
        fun covered(d: Declaration): Boolean = when {
            d.annotated -> true
            d.kind == DeclarationKind.TYPE -> members[d.ownerType].orEmpty().any { it.annotated } || d.jvmOwner in annotatedCompanionOwners
            d.topLevel -> false
            else -> typeOf(d)?.annotated == true ||
                index.classes[d.jvmOwner]?.annotations?.contains(STABLE_CONTRACT_DESCRIPTOR) == true
        }

        val referenced = byDeclaration.map { (d, refs) ->
            val strongRefs = refs.filter { it.kind !in ReferenceScanner.WEAK_KINDS }
            val example = (strongRefs.ifEmpty { refs }).sortedWith(
                compareBy<Reference>({ it.sourceSet != "main" }, { it.project }, { it.consumer })
            ).first()
            val isType = d.kind == DeclarationKind.TYPE
            ReferencedDeclaration(
                declaration = d,
                covered = covered(d),
                mainOrTestOnly = if (refs.any { it.sourceSet == "main" }) "main" else "test-only",
                refKinds = refs.mapTo(sortedSetOf()) { it.kind },
                strong = strongRefs.isNotEmpty(),
                consumerProjects = refs.mapTo(sortedSetOf()) { it.project },
                consumerFiles = strongRefs.map { Triple(it.project, it.sourceSet, it.consumerFile) }.distinct().size,
                example = example,
                publicMembers = if (isType) members[d.ownerType].orEmpty().count {
                    it.kind != DeclarationKind.MEMBER && (it.visibility == "public" || it.visibility == "protected")
                } else null,
                referencedMembers = if (isType) byDeclaration.keys.count { it.kind != DeclarationKind.TYPE && it.ownerType == d.ownerType } else null,
                providerSupertypes = if (isType) providerSupertypes(index, d) else emptyList(),
            )
        }.sortedWith(compareBy({ it.declaration.module }, { it.declaration.ownerType }, { it.declaration.kind != DeclarationKind.TYPE },
            { it.declaration.display }))

        // No dead annotation
        val referencedSet = byDeclaration.keys
        val dead = index.declarations.values.filter { it.annotated && it !in referencedSet }.toMutableList()
        // An annotated companion object has no declaration of its own, since the index folds it into its outer type.
        for (c in annotatedCompanions) {
            if (referencedSet.none { it.jvmOwner == c.name }) {
                val outer = index.typeDeclOf(c)!!
                dead += Declaration("type|${c.name}", DeclarationKind.TYPE, outer.module, outer.ownerType,
                    outer.ownerType + "." + (c.innerName ?: "Companion"), c.name).also { it.sourcePath = c.sourcePath }
            }
        }
        dead.sortWith(compareBy({ it.module }, { it.display }))

        // The classes that no published module holds, each with its first consumer.
        fun firstByClass(hits: List<UnpublishedHit>) =
            hits.sortedWith(compareBy({ it.className }, { it.sourceSet != "main" }, { it.project }, { it.consumer }))
                .distinctBy { it.className }
                .map { UnpublishedReference(it.className, it.module, it.project, it.sourceSet, it.consumer) }
        return CoverageResult(referenced, dead, firstByClass(scanner.unpublished), firstByClass(scanner.unknown))
    }

    private fun providerSupertypes(index: ProviderIndex, type: Declaration): List<String> {
        val start = index.classes[type.jvmOwner] ?: return emptyList()
        val out = sortedSetOf<String>()
        val todo = ArrayDeque(listOfNotNull(start.superName) + start.interfaces)
        val seen = HashSet<String>()
        while (todo.isNotEmpty()) {
            val n = todo.removeFirst()
            if (!seen.add(n)) continue
            val c = index.classes[n] ?: continue
            index.typeDeclOf(c)?.let { out += it.ownerType }
            todo += listOfNotNull(c.superName) + c.interfaces
        }
        return out.toList()
    }
}
