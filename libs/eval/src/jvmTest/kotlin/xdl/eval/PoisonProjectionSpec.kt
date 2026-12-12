package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.data.ParseResult
import xdl.data.Parser

/**
 * The errors that the evaluator reports for the poisons of a hand-built [DefaultsEnvironment]
 * (`docs/specs/composable-defaults-spec.md` §2), with their codes and their data. It also checks the warning of an
 * empty seed and the window of a composed list.
 */
class PoisonProjectionSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    root Host {
                      host {
                        flag: Bool?
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }
    val host = registry.resolveRoot("host")!!

    fun poisonedRegistry() = DefaultsEnvironment.of(
        mapOf(
            host to mapOf(
                "flag" to PoisonedCell(
                    property = "flag",
                    contributors = listOf(
                        PoisonContributor("trait A", documentName = "a.xdl", loc = 10, endLoc = 20, valueLiteral = "\"a\""),
                        PoisonContributor("trait B", documentName = "b.xdl", loc = 30, endLoc = 40, valueLiteral = "\"b\""),
                    ),
                    detail = "(incomparable — neither depends on the other)",
                )
            )
        ),
        errors = emptyList(),
    )

    test("reaching a poisoned OPTIONAL property without supplying it is a hard error (optionality does not dissolve)") {
        val parsed = Parser.parse("config", "host {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, poisonedRegistry())

        result.errors.size shouldBe 1
        result.errors[0].message shouldContain "conflicting defaults for property 'flag' on 'host'"
        result.errors[0].message shouldContain "trait A and trait B"
        result.errors[0].code shouldBe DiagnosticCodes.C_DEFAULT_CONFLICT
        // The tree omits the poisoned property, as it omits a missing required one.
        result.definition!!.record.properties.any { it.name == "flag" } shouldBe false

        result.errors[0].related shouldBe listOf(
            RelatedLocation("a.xdl", 10, 20, "conflicting default 'trait A'"),
            RelatedLocation("b.xdl", 30, 40, "conflicting default 'trait B'"),
        )

        // The region "Path of an omitted property" tests the path, the contributors and the detail.
        result.errors[0].data shouldBe DiagnosticData.ConflictingDefaults(
            "flag", listOf("\"a\"", "\"b\""),
            path = listOf("host", "flag"),
            contributors = listOf(
                PoisonContributor("trait A", documentName = "a.xdl", loc = 10, endLoc = 20, valueLiteral = "\"a\""),
                PoisonContributor("trait B", documentName = "b.xdl", loc = 30, endLoc = 40, valueLiteral = "\"b\""),
            ),
            detail = "incomparable — neither depends on the other",
        )
    }

    test("config supplying the property dissolves the poison (no error)") {
        val parsed = Parser.parse("config", "host {\n  flag true\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, poisonedRegistry())

        result.errors shouldBe emptyList()
        val flag = result.definition!!.record.properties.single { it.name == "flag" }
        flag.provenance shouldBe Provenance.Config
    }

    // region Warning of an empty seed
    /** A registry that the later regions read too. */
    val containerRegistry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s2.xdls",
                    """
                    root Host2 {
                      host2 {
                        items: [String]
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }
    val host2 = containerRegistry.resolveRoot("host2")!!

    /**
     * A list cell with an `append` of a plugin, a sticky op that survives the empty seed of config
     * (`docs/specs/composable-defaults-spec.md` §4).
     *
     * Deliberate: the op of the plugin is not a `seed`, which would lose to that of config and leave no element for the
     * warning.
     */
    fun contributingListRegistry(): DefaultsEnvironment {
        val descriptor = ListDescriptor(
            append = listOf(EffectivePrimitive(PrimitiveValue.Str("from-plugin"), ResolvedPrimitive(PrimitiveKind.String), -1, -1)),
        )
        val origin = ContainerOrigin(
            documentName = "plugin.xdl", loc = 0, endLoc = 0, layer = "plugin", label = "plugin",
            scope = ScopeKey.Root("host2"), contributor = "plugin",
        )
        val cell = ListComposedCell(
            origins = listOf(origin),
            descriptors = listOf(descriptor),
            fold = foldList(listOf(descriptor)),
            cellPoison = null,
        )
        return DefaultsEnvironment.of(mapOf(host2 to mapOf("items" to cell)), errors = emptyList())
    }

    test("a bare config '[]' over a contributing list default carries the empty-seed warning's code") {
        val parsed = Parser.parse("config", "host2 {\n  items []\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(containerRegistry, parsed.file, parsed.sourceMap, contributingListRegistry())

        result.errors shouldBe emptyList()
        result.warnings.size shouldBe 1
        result.warnings[0].message shouldContain "W-COMPOSE-NONEMPTY-EMPTY-SEED"
        result.warnings[0].code shouldBe DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED
    }
    // endregion

    // region Literals of a whole-cell poison
    /**
     * A list cell that two plugins poison. Each contributor has the value literal of a lone seed
     * ([PoisonContributor.valueLiteral]).
     */
    fun poisonedContainerRegistry(): DefaultsEnvironment {
        val poison = ContainerPoison(
            contributors = listOf(
                PoisonContributor("plugin-a", documentName = "a.xdl", loc = 0, endLoc = 10, valueLiteral = "[\"x\", \"y\"]"),
                PoisonContributor("plugin-b", documentName = "b.xdl", loc = 20, endLoc = 30, valueLiteral = "[\"z\"]"),
            ),
            detail = "incomparable — neither depends on the other",
            anchorDocumentName = "b.xdl",
            anchorLoc = 20,
            anchorEndLoc = 30,
        )
        val cell = ListComposedCell(
            origins = emptyList(),
            descriptors = emptyList(),
            fold = ListFoldResult.POISONED,
            cellPoison = poison,
        )
        return DefaultsEnvironment.of(mapOf(host2 to mapOf("items" to cell)), errors = emptyList())
    }

    test("a container whole-cell poison's use-site error carries each pure-seed contributor's literal") {
        val parsed = Parser.parse("config", "host2 {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(containerRegistry, parsed.file, parsed.sourceMap, poisonedContainerRegistry())

        result.errors.size shouldBe 1
        result.errors[0].code shouldBe DiagnosticCodes.C_DEFAULT_CONFLICT
        result.errors[0].data shouldBe DiagnosticData.ConflictingDefaults(
            "items", listOf("[\"x\", \"y\"]", "[\"z\"]"),
            path = listOf("host2", "items"),
            contributors = listOf(
                PoisonContributor("plugin-a", documentName = "a.xdl", loc = 0, endLoc = 10, valueLiteral = "[\"x\", \"y\"]"),
                PoisonContributor("plugin-b", documentName = "b.xdl", loc = 20, endLoc = 30, valueLiteral = "[\"z\"]"),
            ),
            detail = "incomparable — neither depends on the other",
        )
    }
    // endregion

    // region Escapes of a whole-cell poison
    /**
     * The poisoned list cell of `poisonedContainerRegistry`, with the [ContainerPoison.escapes] that its
     * [ContainerPoison.detail] names.
     */
    fun poisonedContainerRegistryWithEscapes(): DefaultsEnvironment {
        val poison = ContainerPoison(
            contributors = listOf(
                PoisonContributor("plugin-a", documentName = "a.xdl", loc = 0, endLoc = 10, valueLiteral = "[\"x\"]"),
                PoisonContributor("plugin-b", documentName = "b.xdl", loc = 20, endLoc = 30, valueLiteral = "[\"y\"]"),
            ),
            detail = "incomparable — neither depends on the other; escapes: a reset at a strictly higher " +
                "point, or an authority edge between them",
            anchorDocumentName = "b.xdl",
            anchorLoc = 20,
            anchorEndLoc = 30,
            escapes = listOf(DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE),
        )
        val cell = ListComposedCell(
            origins = emptyList(),
            descriptors = emptyList(),
            fold = ListFoldResult.POISONED,
            cellPoison = poison,
        )
        return DefaultsEnvironment.of(mapOf(host2 to mapOf("items" to cell)), errors = emptyList())
    }

    test("a container whole-cell poison's escapes ride the use-site error's Diagnostic.data structurally") {
        val parsed = Parser.parse("config", "host2 {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(containerRegistry, parsed.file, parsed.sourceMap, poisonedContainerRegistryWithEscapes())

        result.errors.size shouldBe 1
        result.errors[0].data shouldBe DiagnosticData.ConflictingDefaults(
            "items",
            listOf("[\"x\"]", "[\"y\"]"),
            escapes = listOf(DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE),
            path = listOf("host2", "items"),
            contributors = listOf(
                PoisonContributor("plugin-a", documentName = "a.xdl", loc = 0, endLoc = 10, valueLiteral = "[\"x\"]"),
                PoisonContributor("plugin-b", documentName = "b.xdl", loc = 20, endLoc = 30, valueLiteral = "[\"y\"]"),
            ),
            detail = "incomparable — neither depends on the other; escapes: a reset at a strictly higher " +
                "point, or an authority edge between them",
        )
    }

    test("a SCALAR poisoned cell's use-site error carries no escapes") {
        // The first test of this spec asserts the same only through the default value of `escapes`.
        val parsed = Parser.parse("config", "host {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, poisonedRegistry())

        result.errors.size shouldBe 1
        (result.errors[0].data as DiagnosticData.ConflictingDefaults).escapes shouldBe emptyList()
    }
    // endregion

    // region Escapes of a poison of a key
    /** A registry that the last region reads too. */
    val mapRegistry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s3.xdls",
                    """
                    root Host3 {
                      host3 {
                        deps: [String: String]
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }
    val host3 = mapRegistry.resolveRoot("host3")!!

    fun strLit(s: String) = EffectivePrimitive(PrimitiveValue.Str(s), ResolvedPrimitive(PrimitiveKind.String), -1, -1)

    /** A map cell whose key `groovy` two plugins poison, with the escapes of the poison. */
    fun leafPoisonedMapEnvironment(): DefaultsEnvironment {
        val groovyKey = strLit("groovy")
        fun descriptor(v: String) = MapDescriptor(put = listOf(groovyKey to MapValueContribution.Scalar(strLit(v))))
        val descriptors = listOf(descriptor("from-a"), descriptor("from-b"))
        val poison = ContainerPoison(
            contributors = listOf(
                PoisonContributor("plugin-a = \"from-a\"", documentName = "a.xdl", loc = 0, endLoc = 5),
                PoisonContributor("plugin-b = \"from-b\"", documentName = "b.xdl", loc = 10, endLoc = 15),
            ),
            detail = "incomparable — neither depends on the other; escapes: a reset at a strictly higher " +
                "point, or an authority edge between them",
            anchorDocumentName = "b.xdl",
            anchorLoc = 10,
            anchorEndLoc = 15,
            escapes = listOf(DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE),
        )
        val cell = MapComposedCell(
            origins = listOf(
                ContainerOrigin(
                    documentName = "a.xdl", loc = 0, endLoc = 5, layer = "plugin", label = "plugin-a",
                    scope = ScopeKey.Root("host3"), contributor = "plugin-a",
                ),
                ContainerOrigin(
                    documentName = "b.xdl", loc = 10, endLoc = 15, layer = "plugin", label = "plugin-b",
                    scope = ScopeKey.Root("host3"), contributor = "plugin-b",
                ),
            ),
            descriptors = descriptors,
            fold = foldMap(descriptors),
            cellPoison = null,
            leafPoisons = listOf(LeafPoison(listOf(PoisonPathStep.Key(groovyKey)), poison)),
        )
        return DefaultsEnvironment.of(mapOf(host3 to mapOf("deps" to cell)), errors = emptyList())
    }

    test("a per-(key,leaf) materialized poison's escapes ride the use-site error's Diagnostic.data structurally") {
        val parsed = Parser.parse("config", "host3 {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(mapRegistry, parsed.file, parsed.sourceMap, leafPoisonedMapEnvironment())

        result.errors.size shouldBe 1
        result.errors[0].code shouldBe DiagnosticCodes.C_DEFAULT_CONFLICT_LEAF
        (result.errors[0].data as DiagnosticData.ConflictingDefaults).escapes shouldBe
            listOf(DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE)
    }
    // endregion

    // region Window of a composed list
    fun pluginOrigin(doc: String) = ContainerOrigin(
        documentName = doc, loc = 0, endLoc = 5, layer = "plugin", label = doc,
        scope = ScopeKey.Root("host2"), contributor = doc,
    )

    fun windowCellEnvironment(descriptors: List<ListDescriptor>, origins: List<ContainerOrigin>): DefaultsEnvironment =
        DefaultsEnvironment.of(
            mapOf(host2 to mapOf("items" to ListComposedCell(origins = origins, descriptors = descriptors, fold = foldList(descriptors), cellPoison = null))),
            errors = emptyList(),
        )

    test("config's own reset floors two defaults contributions — windowClip attributes the floor to Config") {
        val d1 = ListDescriptor(append = listOf(strLit("a")))
        val d2 = ListDescriptor(append = listOf(strLit("b")))
        val env = windowCellEnvironment(listOf(d1, d2), listOf(pluginOrigin("a.xdl"), pluginOrigin("b.xdl")))

        val parsed = Parser.parse("config", "host2 {\n  items { reset [\"only\"] }\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(containerRegistry, parsed.file, parsed.sourceMap, env)

        result.errors shouldBe emptyList()
        val items = result.definition!!.record.properties.single { it.name == "items" }.value as EffectiveComposedList
        items.windowClip shouldBe WindowClip(floorOrigin = CompositionOrigin.Config, unobservedBelow = 2, lockOrigin = null, unobservedAbove = 0)
    }

    test("a defaults-side reset floors defaults contributions below it — windowClip attributes the floor to the rule") {
        val below = ListDescriptor(append = listOf(strLit("below")))
        val floor = ListDescriptor(seed = SeedOp.RESET, seedElements = listOf(strLit("floor")))
        val env = windowCellEnvironment(listOf(below, floor), listOf(pluginOrigin("a.xdl"), pluginOrigin("b.xdl")))

        val parsed = Parser.parse("config", "host2 {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(containerRegistry, parsed.file, parsed.sourceMap, env)

        result.errors shouldBe emptyList()
        val items = result.definition!!.record.properties.single { it.name == "items" }.value as EffectiveComposedList
        items.windowClip shouldBe WindowClip(
            floorOrigin = CompositionOrigin.Contribution("b.xdl", "plugin", 0, ScopeKey.Root("host2"), 0, 5),
            unobservedBelow = 1,
            lockOrigin = null,
            unobservedAbove = 0,
        )
    }

    test("an unclipped compose (no seal anywhere) yields a null windowClip") {
        val d1 = ListDescriptor(append = listOf(strLit("a")))
        val d2 = ListDescriptor(append = listOf(strLit("b")))
        val env = windowCellEnvironment(listOf(d1, d2), listOf(pluginOrigin("a.xdl"), pluginOrigin("b.xdl")))

        val parsed = Parser.parse("config", "host2 {\n  items { append [\"c\"] }\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(containerRegistry, parsed.file, parsed.sourceMap, env)

        result.errors shouldBe emptyList()
        val items = result.definition!!.record.properties.single { it.name == "items" }.value as EffectiveComposedList
        items.windowClip shouldBe null
    }
    // endregion

    // region Path of an omitted property
    // The path, the contributors and the detail in the data of each kind of poison (see
    // `DiagnosticData.ConflictingDefaults.path`).

    test("a ROOT-level scalar poison's data carries the two-segment path + contributors + bare detail") {
        val parsed = Parser.parse("config", "host {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, poisonedRegistry())

        result.errors.size shouldBe 1
        val data = result.errors[0].data as DiagnosticData.ConflictingDefaults
        data.path shouldBe listOf("host", "flag")
        data.contributors shouldBe listOf(
            PoisonContributor("trait A", documentName = "a.xdl", loc = 10, endLoc = 20, valueLiteral = "\"a\""),
            PoisonContributor("trait B", documentName = "b.xdl", loc = 30, endLoc = 40, valueLiteral = "\"b\""),
        )
        // The detail of the cell with no parentheses (see `DiagnosticData.ConflictingDefaults.detail`).
        data.detail shouldBe "incomparable — neither depends on the other"
    }

    val nestedRegistry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s4.xdls",
                    """
                    root Host4 {
                      host4 {
                        name: String
                        toolchain: Toolchain
                      }
                    }
                    record Toolchain {
                      version: Int?
                      vendor: String = "adoptium"
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }
    val host4 = nestedRegistry.resolveRoot("host4")!!
    val toolchainRecord = host4.rootProperties.first { it.name == "toolchain" }.type as ResolvedRecord

    fun nestedPoisonEnvironment(): DefaultsEnvironment = DefaultsEnvironment.of(
        mapOf(
            toolchainRecord to mapOf(
                "version" to PoisonedCell(
                    property = "version",
                    contributors = listOf(
                        PoisonContributor("plugin-a = 17", documentName = "a.xdl", loc = 0, endLoc = 5, valueLiteral = "17"),
                        PoisonContributor("plugin-b = 21", documentName = "b.xdl", loc = 10, endLoc = 15, valueLiteral = "21"),
                    ),
                    detail = "(incomparable — neither depends on the other)",
                )
            )
        ),
        errors = emptyList(),
    )

    test("a nested record leaf's scalar poison carries the full owner-scope path") {
        val parsed = Parser.parse("config", "host4 {\n  name \"app\"\n  toolchain {\n  }\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(nestedRegistry, parsed.file, parsed.sourceMap, nestedPoisonEnvironment())

        result.errors.size shouldBe 1
        result.errors[0].code shouldBe DiagnosticCodes.C_DEFAULT_CONFLICT
        val data = result.errors[0].data as DiagnosticData.ConflictingDefaults
        data.path shouldBe listOf("host4", "toolchain", "version")
    }

    val elementRegistry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s5.xdls",
                    """
                    root Host5 {
                      host5 {
                        items: [Item]
                      }
                    }
                    record Item {
                      x: Int?
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }
    val host5 = elementRegistry.resolveRoot("host5")!!
    val itemRecord = ((host5.rootProperties.first { it.name == "items" }.type as ResolvedList).element) as ResolvedRecord

    fun elementPoisonEnvironment(): DefaultsEnvironment = DefaultsEnvironment.of(
        mapOf(
            itemRecord to mapOf(
                "x" to PoisonedCell(
                    property = "x",
                    contributors = listOf(
                        PoisonContributor("plugin-a = 1", documentName = "a.xdl", loc = 0, endLoc = 5, valueLiteral = "1"),
                        PoisonContributor("plugin-b = 2", documentName = "b.xdl", loc = 10, endLoc = 15, valueLiteral = "2"),
                    ),
                    detail = "(incomparable — neither depends on the other)",
                )
            )
        ),
        errors = emptyList(),
    )

    test("a poison reached through a list-element scope carries an EMPTY path (no name step exists)") {
        val parsed = Parser.parse("config", "host5 {\n  items [{}]\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(elementRegistry, parsed.file, parsed.sourceMap, elementPoisonEnvironment())

        result.errors.size shouldBe 1
        result.errors[0].code shouldBe DiagnosticCodes.C_DEFAULT_CONFLICT
        (result.errors[0].data as DiagnosticData.ConflictingDefaults).path shouldBe emptyList()
    }

    test("a container whole-cell poison's data carries path + contributors + detail like the scalar site") {
        val parsed = Parser.parse("config", "host2 {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(containerRegistry, parsed.file, parsed.sourceMap, poisonedContainerRegistry())

        result.errors.size shouldBe 1
        val data = result.errors[0].data as DiagnosticData.ConflictingDefaults
        data.path shouldBe listOf("host2", "items")
        data.contributors.map { it.label } shouldBe listOf("plugin-a", "plugin-b")
        // The detail of the container poison, which has no parentheses, unchanged (see
        // `DiagnosticData.ConflictingDefaults.detail`).
        data.detail shouldBe "incomparable — neither depends on the other"
    }

    test("a per-(key,leaf) materialized poison stays PATH-LESS (its poison is a rendered tree node)") {
        val parsed = Parser.parse("config", "host3 {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(mapRegistry, parsed.file, parsed.sourceMap, leafPoisonedMapEnvironment())

        result.errors.size shouldBe 1
        result.errors[0].code shouldBe DiagnosticCodes.C_DEFAULT_CONFLICT_LEAF
        (result.errors[0].data as DiagnosticData.ConflictingDefaults).path shouldBe emptyList()
    }
    // endregion
})
