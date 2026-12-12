package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import xdl.data.ParseResult
import xdl.data.Parser

/**
 * The effective view of [EffectiveViewRenderer] (`docs/specs/effective-view.md` §3 and §4):
 *
 * - the round-trip gate of §3.7, which evaluates a configuration with a hand-built [DefaultsEnvironment] and compares
 *   its trees through [normalize];
 * - the spans. A composed element or entry has its [ProvenanceSpan.Element] or [ProvenanceSpan.Entry], with its
 *   origin and its op. An omitted poison has its [ProvenanceSpan.Poison], and a clipped window its
 *   [ProvenanceSpan.Window]. The offsets of each span slice out the text it is about;
 * - the provenance that the span of a property reports, and its source range;
 * - the activation provenance of an extension.
 *
 * These tests do not cover the formatter-canonical gate of §3.7, since `:xdl-format` is not on the test classpath of
 * this module.
 */
class EffectiveViewRendererSpec : FunSpec({

    // region Round-trip fixture
    val schema = """
        root Host with Buildable {
          host {
            scalar: Int = 1
            items: [String]
            deps: [String: Dep]
          }
        }

        trait Buildable

        extension Toolchain for Buildable {
          toolchain {
            vendor: String = "adoptium"
          }
        }

        record Dep {
          jdk: JdkVendor
          tags: [String]
        }

        type JdkVendor = Corretto | Zulu

        record Corretto {
          version: String
        }

        record Zulu {
          edition: String
        }
    """.trimIndent()

    val registry = run {
        val build = SchemaRegistry.build(listOf(NamedSchema("schema.xdls", schema)))
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }
    val host = registry.resolveRoot("host")!!
    val depType = (host.rootProperties.first { it.name == "deps" }.type as ResolvedMap).value as ResolvedRecord

    fun strLit(s: String) = EffectivePrimitive(PrimitiveValue.Str(s), ResolvedPrimitive(PrimitiveKind.String), -1, -1)

    fun pluginOrigin(doc: String, loc: Int = 0) = ContainerOrigin(
        documentName = doc, loc = loc, endLoc = loc, layer = "plugin", label = doc,
        scope = ScopeKey.Root("host"), contributor = "plugin",
    )

    // In `items`, a plugin appends `"alpha"`, and config appends `"beta"` and removes `"alpha"`. The fold has a
    // composed list element and a removed one.
    val itemsDescriptors = listOf(ListDescriptor(append = listOf(strLit("alpha"))))
    val itemsCell = ListComposedCell(
        origins = listOf(pluginOrigin("plugin.xdl")),
        descriptors = itemsDescriptors,
        fold = foldList(itemsDescriptors),
        cellPoison = null,
    )

    // In `deps`, a plugin appends to the `tags` of the key `"core"`. Config writes `"core"`, with its `jdk` and an
    // append to its `tags`, and a key `"other"` that no plugin writes. The fold has composed map entries, a composed
    // list in a merged record, and a plain list.
    val depsDescriptors = listOf(
        MapDescriptor(
            put = listOf(
                strLit("core") to MapValueContribution.NestedRecord(
                    depType,
                    listOf(RecordLeafContribution("tags", MapValueContribution.NestedList(ListDescriptor(append = listOf(strLit("base")))))),
                ),
            ),
        ),
    )
    val depsCell = MapComposedCell(
        origins = listOf(pluginOrigin("plugin.xdl")),
        descriptors = depsDescriptors,
        fold = foldMap(depsDescriptors),
        cellPoison = null,
    )

    val defaults = DefaultsEnvironment.of(mapOf(host to mapOf("items" to itemsCell, "deps" to depsCell)), errors = emptyList())

    val configText = """
        host {
          scalar 2
          items { append ["beta"] remove ["alpha"] }
          deps [
            "core": { jdk Corretto { version "17" } tags { append ["extra"] } },
            "other": { jdk Zulu { edition "8" } tags ["only"] },
          ]
          toolchain {
          }
        }
    """.trimIndent()

    fun originalResult(): EvaluationResult {
        val parsed = Parser.parse("config", configText)
        check(parsed is ParseResult.Valid) { "config parse failed: $parsed" }
        return Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, defaults)
    }
    // endregion

    test("round-trip: rendering the effective view and re-evaluating it (no defaults) reproduces the tree") {
        val original = originalResult()
        original.errors shouldBe emptyList()
        val definition = original.definition!!

        val rendered = EffectiveViewRenderer.render(definition)

        val reparsed = Parser.parse("config", rendered.text)
        check(reparsed is ParseResult.Valid) { "rendered text failed to parse:\n${rendered.text}\n\nparse result: $reparsed" }
        val replayed = Evaluator.evaluate(registry, reparsed.file, reparsed.sourceMap, DefaultsEnvironment.EMPTY)

        replayed.errors shouldBe emptyList()
        normalize(definition.record) shouldBe normalize(replayed.definition!!.record)
    }

    test("round-trip: a composed Bool-keyed and Float-keyed map re-parses past its first entry") {
        // A `[Bool: String]` and a `[Float: String]` map, each with two entries, of which a plugin writes one and
        // config the other. The renderer writes a Bool or a Float key at the second entry of each (root `README.md`,
        // "Map Types").
        val keyedSchema = """
            root Flags {
              flags {
                switches: [Bool: String]
                ratios: [Float: String]
              }
            }
        """.trimIndent()
        val keyedBuild = SchemaRegistry.build(listOf(NamedSchema("schema.xdls", keyedSchema)))
        check(keyedBuild is RegistryBuildResult.Built) { "registry build failed: $keyedBuild" }
        val keyedRegistry = keyedBuild.registry
        val flags = keyedRegistry.resolveRoot("flags")!!

        fun boolKey(b: Boolean) = EffectivePrimitive(PrimitiveValue.Bool(b), ResolvedPrimitive(PrimitiveKind.Bool), -1, -1)
        fun floatKey(d: Double) = EffectivePrimitive(PrimitiveValue.Float(d), ResolvedPrimitive(PrimitiveKind.Float), -1, -1)

        fun flagsOrigin() = ContainerOrigin(
            documentName = "plugin.xdl", loc = 0, endLoc = 0, layer = "plugin", label = "plugin.xdl",
            scope = ScopeKey.Root("flags"), contributor = "plugin",
        )

        val switchDescriptors = listOf(MapDescriptor(put = listOf(boolKey(true) to MapValueContribution.Scalar(strLit("on")))))
        val ratioDescriptors = listOf(MapDescriptor(put = listOf(floatKey(0.5) to MapValueContribution.Scalar(strLit("half")))))
        val keyedDefaults = DefaultsEnvironment.of(
            mapOf(
                flags to mapOf(
                    "switches" to MapComposedCell(
                        origins = listOf(flagsOrigin()),
                        descriptors = switchDescriptors,
                        fold = foldMap(switchDescriptors),
                        cellPoison = null,
                    ),
                    "ratios" to MapComposedCell(
                        origins = listOf(flagsOrigin()),
                        descriptors = ratioDescriptors,
                        fold = foldMap(ratioDescriptors),
                        cellPoison = null,
                    ),
                ),
            ),
            errors = emptyList(),
        )

        // Config writes the second key of each map.
        val text = "flags {\n  switches [false: \"off\"]\n  ratios [1.5: \"more\"]\n}\n"
        val parsed = Parser.parse("config", text)
        check(parsed is ParseResult.Valid) { "config parse failed: $parsed" }
        val original = Evaluator.evaluate(keyedRegistry, parsed.file, parsed.sourceMap, keyedDefaults)
        original.errors shouldBe emptyList()

        val rendered = EffectiveViewRenderer.render(original.definition!!)
        val reparsed = Parser.parse("config", rendered.text)
        check(reparsed is ParseResult.Valid) { "rendered text failed to parse:\n${rendered.text}\n\nparse result: $reparsed" }
        val replayed = Evaluator.evaluate(keyedRegistry, reparsed.file, reparsed.sourceMap, DefaultsEnvironment.EMPTY)

        replayed.errors shouldBe emptyList()
        normalize(original.definition.record) shouldBe normalize(replayed.definition!!.record)
    }

    /** The [CompositionOrigin.Contribution] in the tree for the [ContainerOrigin] of `pluginOrigin` for [doc]. */
    fun contributionFor(doc: String) = CompositionOrigin.Contribution(
        documentName = doc, layer = "plugin", rank = 0, scope = ScopeKey.Root("host"), loc = 0, endLoc = 0,
    )

    test("round-trip: the rendered text for the fixture (spot check)") {
        val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
        // `items` holds only `"beta"` after the fold, which would fit in one line; see `writeComposedListLiteral`.
        rendered.text.lines().take(5) shouldBe
            listOf("host {", "  scalar 2", "  items [", "    \"beta\",", "  ]")
    }

    context("span coverage") {
        test("a head spelling other than the block name leads the view and shifts every span with it") {
            // The head `p.host`, a qualified block name (`docs/specs/effective-view.md` §3.1), two characters longer
            // than `host`.
            val definition = originalResult().definition!!
            val bare = EffectiveViewRenderer.render(definition)

            val qualified = EffectiveViewRenderer.render(definition, head = "p.host")

            qualified.text shouldBe "p." + bare.text
            qualified.spans.map { it.start to it.end } shouldBe bare.spans.map { it.start + 2 to it.end + 2 }
        }

        test("span coverage: a composed list element gets an Element span sliceable to its exact value") {
            val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
            val elementSpans = rendered.spans.filterIsInstance<ProvenanceSpan.Element>()
            val beta = elementSpans.single { rendered.text.substring(it.start, it.end) == "\"beta\"" }
            beta.origin shouldBe CompositionOrigin.Config
            beta.op shouldBe CompositionOp.APPEND
        }

        test("span coverage: a composed list's remove yields a Removed span at the container's '['") {
            val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
            val itemsOpenBracket = rendered.text.indexOf("items [") + "items ".length
            val removed = rendered.spans.filterIsInstance<ProvenanceSpan.Removed>().single { it.start == itemsOpenBracket }
            rendered.text.substring(removed.start, removed.end) shouldBe "["
            removed.items.single().display shouldBe "\"alpha\""
            removed.items.single().removedBy shouldBe CompositionOrigin.Config
            removed.items.single().addedBy shouldBe contributionFor("plugin.xdl")
        }

        test("span coverage: a merged record's composed 'tags' leaf gets two Element spans (plugin + config)") {
            val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
            val elementSpans = rendered.spans.filterIsInstance<ProvenanceSpan.Element>()
            val base = elementSpans.single { rendered.text.substring(it.start, it.end) == "\"base\"" }
            val extra = elementSpans.single { rendered.text.substring(it.start, it.end) == "\"extra\"" }
            base.origin shouldBe contributionFor("plugin.xdl")
            base.op shouldBe CompositionOp.APPEND
            extra.origin shouldBe CompositionOrigin.Config
            extra.op shouldBe CompositionOp.APPEND
        }

        test("span coverage: the composed 'deps' map's entries get Entry spans") {
            val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
            val entrySpans = rendered.spans.filterIsInstance<ProvenanceSpan.Entry>()
            // `"core"` and `"other"`, two merged records; see `buildCleanMapEntry` in `ContainerProjection.kt`.
            entrySpans.size shouldBe 2
            entrySpans.forEach { it.op shouldBe CompositionOp.PUT }
        }

        test("span coverage: every top-level property (config / composed / schema-default) gets a Property span at its name") {
            val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
            fun spanFor(name: String) = rendered.spans.filterIsInstance<ProvenanceSpan.Property>()
                .single { rendered.text.substring(it.start, it.end) == name }
            spanFor("scalar").provenance shouldBe Provenance.Config
            spanFor("vendor").provenance shouldBe Provenance.SchemaDefault
            spanFor("items").provenance shouldBe Provenance.Composed
            spanFor("deps").provenance shouldBe Provenance.Composed
        }
    }

    context("item 2: `— config` navigates") {
        test("item 2: a Config-provenance top-level property's span carries a real source range into the ORIGINAL config text") {
            val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
            val scalarSpan = rendered.spans.filterIsInstance<ProvenanceSpan.Property>()
                .single { rendered.text.substring(it.start, it.end) == "scalar" }
            scalarSpan.sourceLoc shouldNotBe -1
            scalarSpan.sourceEndLoc shouldNotBe -1
            configText.substring(scalarSpan.sourceLoc, scalarSpan.sourceEndLoc) shouldBe "scalar"
        }

        test("item 2: a schema-default / composed property's span carries no source range (-1, -1)") {
            val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
            fun spanFor(name: String) = rendered.spans.filterIsInstance<ProvenanceSpan.Property>()
                .single { rendered.text.substring(it.start, it.end) == name }
            spanFor("vendor").sourceLoc shouldBe -1 // SchemaDefault
            spanFor("items").sourceLoc shouldBe -1 // Composed
            spanFor("deps").sourceLoc shouldBe -1 // Composed
        }

        test("item 2: a config-origin composed element carries a real source range into the config text; a Contribution-origin one does not") {
            val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
            val elementSpans = rendered.spans.filterIsInstance<ProvenanceSpan.Element>()
            // `"beta"`, which config appends.
            val beta = elementSpans.single { rendered.text.substring(it.start, it.end) == "\"beta\"" }
            beta.sourceLoc shouldNotBe -1
            configText.substring(beta.sourceLoc, beta.sourceEndLoc) shouldBe "\"beta\""

            // `"base"`, which the plugin appends; see `sourceElementOffsets`.
            val base = elementSpans.single { rendered.text.substring(it.start, it.end) == "\"base\"" }
            base.sourceLoc shouldBe -1
            base.sourceEndLoc shouldBe -1
        }

        test("item 2: a RecordMerge composed map entry carries NO source range, even though its own origin is Config") {
            // The plugin mentions `"core"` first; see `sourceEntryOffsets`.
            val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
            val entrySpans = rendered.spans.filterIsInstance<ProvenanceSpan.Entry>()
            entrySpans.size shouldBe 2
            entrySpans.forEach { entry ->
                entry.origin shouldBe CompositionOrigin.Config
                entry.sourceLoc shouldBe -1
                entry.sourceEndLoc shouldBe -1
            }
        }
    }

    test("span coverage: a union-typed record property's Property span carries the resolved branch") {
        val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
        val jdkUnion = depType.properties.first { it.name == "jdk" }.type as ResolvedUnion
        val corretto = jdkUnion.branches.first { it is ResolvedRecord && it.qname.last == "Corretto" }
        val zulu = jdkUnion.branches.first { it is ResolvedRecord && it.qname.last == "Zulu" }
        val jdkBranches = rendered.spans.filterIsInstance<ProvenanceSpan.Property>()
            .filter { rendered.text.substring(it.start, it.end) == "jdk" }
            .map { it.branch }
        jdkBranches.toSet() shouldBe setOf(renderTypeName(corretto), renderTypeName(zulu))
    }

    context("ambient provenance (bug 1)") {
        // The provenance that `ambientProvenance` gives to the properties of a record element of a composed list.
        // `ruleDepElement` builds the rule's element by hand, as `Evaluator.bodyEvaluator` evaluates the body of a
        // rule. Its written `name` is config's, relative to the rule's body, and its `version` is the schema default.

        val recordElementRegistry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "recordelement.xdls",
                        """
                        root Host5 {
                          host5 {
                            deps: [Dep5]
                          }
                        }

                        record Dep5 {
                          name: String
                          version: String = "1.0"
                        }
                        """.trimIndent(),
                    ),
                ),
            )
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            build.registry
        }
        val host5 = recordElementRegistry.resolveRoot("host5")!!
        val dep5Type = (host5.rootProperties.first { it.name == "deps" }.type as ResolvedList).element as ResolvedRecord

        /** The record `{ name "<nameValue>" }` that a rule's body gives for `Dep5`, as this context describes it. */
        fun ruleDepElement(nameValue: String): EffectiveRecord {
            val nameProp = dep5Type.properties.first { it.name == "name" }
            val versionProp = dep5Type.properties.first { it.name == "version" }
            return EffectiveRecord(
                properties = listOf(
                    EffectiveProperty("name", nameProp.type, strLit(nameValue), Provenance.Config, nameLoc = 10, nameEndLoc = 14),
                    EffectiveProperty("version", versionProp.type, strLit("1.0"), Provenance.SchemaDefault, nameLoc = -1, nameEndLoc = -1),
                ),
                activeExtensions = emptyList(),
                type = dep5Type,
                nameLoc = -1, nameEndLoc = -1, loc = 5, endLoc = 25,
            )
        }

        /** A [ContainerOrigin] with the scope of `host5`, from which `ambientProvenance` builds a user default. */
        fun settingsScopeOrigin(doc: String, loc: Int, endLoc: Int) = ContainerOrigin(
            documentName = doc, loc = loc, endLoc = endLoc, layer = "settings", label = doc,
            scope = ScopeKey.Root("host5"), contributor = "settings",
        )

        fun recordElementResult(): EvaluationResult {
            val depsDescriptor = ListDescriptor(prepend = listOf(ruleDepElement("settings-lib")))
            val cell = ListComposedCell(
                origins = listOf(settingsScopeOrigin("settings.gradle.xdl", loc = 40, endLoc = 75)),
                descriptors = listOf(depsDescriptor),
                fold = foldList(listOf(depsDescriptor)),
                cellPoison = null,
            )
            val env = DefaultsEnvironment.of(mapOf(host5 to mapOf("deps" to cell)), errors = emptyList())
            val configText = "host5 {\n  deps { append [{ name \"app-lib\" }] }\n}\n"
            val parsed = Parser.parse("config", configText)
            check(parsed is ParseResult.Valid) { "config parse failed: $parsed" }
            return Evaluator.evaluate(recordElementRegistry, parsed.file, parsed.sourceMap, env)
        }

        test("bug 1: a settings-contributed record element's inner property is reframed to the settings origin, not config") {
            val result = recordElementResult()
            result.errors shouldBe emptyList()
            val rendered = EffectiveViewRenderer.render(result.definition!!)

            rendered.text.indexOf("settings-lib") shouldNotBe -1
            rendered.text.indexOf("settings-lib") shouldBeLessThan rendered.text.indexOf("app-lib")

            val propertySpans = rendered.spans.filterIsInstance<ProvenanceSpan.Property>()
            val nameSpans = propertySpans.filter { rendered.text.substring(it.start, it.end) == "name" }
            nameSpans.size shouldBe 2
            val pluginNameSpan = nameSpans.single { rendered.text.substring(it.end, it.end + 20).contains("settings-lib") }
            val configNameSpan = nameSpans.single { rendered.text.substring(it.end, it.end + 20).contains("app-lib") }

            pluginNameSpan.provenance shouldBe Provenance.UserDefault(
                source = ScopeKey.Root("host5"),
                documentName = "settings.gradle.xdl",
                loc = 40,
                endLoc = 75,
                layer = "settings",
            )
            configNameSpan.provenance shouldBe Provenance.Config

            val versionSpans = propertySpans.filter { rendered.text.substring(it.start, it.end) == "version" }
            versionSpans.size shouldBe 2
            versionSpans.forEach { it.provenance shouldBe Provenance.SchemaDefault }
        }

        test("item 2: the ambient-reframed inner property (Contribution ambient) keeps -1; the genuinely config-written one gets a real source range") {
            val result = recordElementResult()
            val rendered = EffectiveViewRenderer.render(result.definition!!)
            val propertySpans = rendered.spans.filterIsInstance<ProvenanceSpan.Property>()
            val nameSpans = propertySpans.filter { rendered.text.substring(it.start, it.end) == "name" }
            val pluginNameSpan = nameSpans.single { rendered.text.substring(it.end, it.end + 20).contains("settings-lib") }
            val configNameSpan = nameSpans.single { rendered.text.substring(it.end, it.end + 20).contains("app-lib") }

            // The offsets of the rule's element are in the rule's document; see `sourcePropertyOffsets`.
            pluginNameSpan.sourceLoc shouldBe -1
            pluginNameSpan.sourceEndLoc shouldBe -1

            configNameSpan.sourceLoc shouldNotBe -1
            configNameSpan.sourceEndLoc shouldNotBe -1
        }

        test("bug 1: the element inlay's own Element span is unaffected (it was already correct)") {
            val rendered = EffectiveViewRenderer.render(recordElementResult().definition!!)
            val elementSpans = rendered.spans.filterIsInstance<ProvenanceSpan.Element>()
            val pluginElement = elementSpans.single { it.op == CompositionOp.PREPEND }
            pluginElement.origin shouldBe CompositionOrigin.Contribution(
                documentName = "settings.gradle.xdl", layer = "settings", rank = 0,
                scope = ScopeKey.Root("host5"), loc = 40, endLoc = 75,
            )
            val configElement = elementSpans.single { it.op == CompositionOp.APPEND }
            configElement.origin shouldBe CompositionOrigin.Config
        }

        val leafOriginRegistry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "leaforigin.xdls",
                        """
                        root Host6 {
                          host6 {
                            deps: [String: Dep6]
                          }
                        }
                        record Dep6 {
                          name: String
                          version: String
                        }
                        """.trimIndent(),
                    ),
                ),
            )
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            build.registry
        }
        val host6 = leafOriginRegistry.resolveRoot("host6")!!
        val dep6Type = (host6.rootProperties.first { it.name == "deps" }.type as ResolvedMap).value as ResolvedRecord

        test("span coverage: a deep-merged [K: Record] leaf keeps its own faithful origin, unaffected by the entry's ambient") {
            // See `recordLeafProvenance` in `ContainerProjection.kt`, and `ambientProvenance`.
            val settingsOrigin = ContainerOrigin(
                documentName = "settings.gradle.xdl", loc = 5, endLoc = 30, layer = "settings", label = "settings.gradle.xdl",
                scope = ScopeKey.Root("host6"), contributor = "settings",
            )
            val nameContribution = RecordLeafContribution("name", MapValueContribution.Scalar(strLit("shared")))
            val depsDescriptor = MapDescriptor(put = listOf(strLit("core") to MapValueContribution.NestedRecord(dep6Type, listOf(nameContribution))))
            val cell = MapComposedCell(
                origins = listOf(settingsOrigin),
                descriptors = listOf(depsDescriptor),
                fold = foldMap(listOf(depsDescriptor)),
                cellPoison = null,
            )
            val env = DefaultsEnvironment.of(mapOf(host6 to mapOf("deps" to cell)), errors = emptyList())
            val configText = "host6 {\n  deps [\n    \"core\": { version \"2.0\" },\n  ]\n}\n"
            val parsed = Parser.parse("config", configText)
            check(parsed is ParseResult.Valid) { "config parse failed: $parsed" }
            val result = Evaluator.evaluate(leafOriginRegistry, parsed.file, parsed.sourceMap, env)
            result.errors shouldBe emptyList()

            val rendered = EffectiveViewRenderer.render(result.definition!!)
            val propertySpans = rendered.spans.filterIsInstance<ProvenanceSpan.Property>()
            val nameSpan = propertySpans.single { rendered.text.substring(it.start, it.end) == "name" }
            val versionSpan = propertySpans.single { rendered.text.substring(it.start, it.end) == "version" }

            nameSpan.provenance shouldBe Provenance.UserDefault(
                source = ScopeKey.Root("host6"), documentName = "settings.gradle.xdl", loc = 5, endLoc = 30, layer = "settings",
            )
            versionSpan.provenance shouldBe Provenance.Config
        }
    }

    context("poison fixture") {
        // A `[String: String]` map whose key `"groovy"` two incomparable plugins put with two values. The tree keeps
        // this poison of one key as a `PoisonedMapEntry` (`docs/specs/composable-defaults-spec.md` §6.4). It
        // is apart from the round-trip fixture, since the view omits a poisoned entry.
        val poisonRegistry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "poison.xdls",
                        """
                        root Host3 {
                          host3 {
                            deps: [String: String]
                          }
                        }
                        """.trimIndent(),
                    ),
                ),
            )
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            build.registry
        }
        val host3 = poisonRegistry.resolveRoot("host3")!!

        fun poisonedMapEnvironment(): DefaultsEnvironment {
            val groovyKey = strLit("groovy")
            fun descriptor(v: String) = MapDescriptor(put = listOf(groovyKey to MapValueContribution.Scalar(strLit(v))))
            val descriptors = listOf(descriptor("from-a"), descriptor("from-b"))
            val poison = ContainerPoison(
                contributors = listOf(
                    PoisonContributor("plugin-a = \"from-a\"", documentName = "a.xdl", loc = 0, endLoc = 5),
                    PoisonContributor("plugin-b = \"from-b\"", documentName = "b.xdl", loc = 10, endLoc = 15),
                ),
                detail = "incomparable — neither depends on the other",
                anchorDocumentName = "b.xdl",
                anchorLoc = 10,
                anchorEndLoc = 15,
            )
            val cell = MapComposedCell(
                origins = listOf(pluginOrigin("a.xdl"), pluginOrigin("b.xdl")),
                descriptors = descriptors,
                fold = foldMap(descriptors),
                cellPoison = null,
                leafPoisons = listOf(LeafPoison(listOf(PoisonPathStep.Key(groovyKey)), poison)),
            )
            return DefaultsEnvironment.of(mapOf(host3 to mapOf("deps" to cell)), errors = emptyList())
        }

        test("span coverage: a materialized per-key poison is omitted from text and yields a Poison span naming it") {
            val parsed = Parser.parse("config", "host3 {\n}\n")
            check(parsed is ParseResult.Valid)
            val result = Evaluator.evaluate(poisonRegistry, parsed.file, parsed.sourceMap, poisonedMapEnvironment())
            result.errors.size shouldBe 1 // a located `C-DEFAULT-CONFLICT-LEAF` error
            val definition = result.definition!!

            val rendered = EffectiveViewRenderer.render(definition)
            rendered.text shouldBe "host3 {\n  deps [:]\n}\n"
            val poison = rendered.spans.filterIsInstance<ProvenanceSpan.Poison>().single()
            poison.omitted shouldBe "\"groovy\""
            poison.contributors.map { it.label } shouldBe listOf("plugin-a = \"from-a\"", "plugin-b = \"from-b\"")
            val depsOpenBracket = rendered.text.indexOf("deps [")
            rendered.text.substring(poison.start, poison.end) shouldBe "["
            poison.start shouldBe depsOpenBracket + "deps ".length
        }

        test("item 2: a SCALAR config-origin composed map entry carries a real source range; a plugin-origin one does not") {
            val pluginDescriptor = MapDescriptor(put = listOf(strLit("fromPlugin") to MapValueContribution.Scalar(strLit("p"))))
            val cell = MapComposedCell(
                origins = listOf(pluginOrigin("plugin.xdl")),
                descriptors = listOf(pluginDescriptor),
                fold = foldMap(listOf(pluginDescriptor)),
                cellPoison = null,
            )
            val env = DefaultsEnvironment.of(mapOf(host3 to mapOf("deps" to cell)), errors = emptyList())
            val configText2 = "host3 {\n  deps [\n    \"fromConfig\": \"c\",\n  ]\n}\n"
            val parsed = Parser.parse("config", configText2)
            check(parsed is ParseResult.Valid)
            val result = Evaluator.evaluate(poisonRegistry, parsed.file, parsed.sourceMap, env)
            result.errors shouldBe emptyList()

            val rendered = EffectiveViewRenderer.render(result.definition!!)
            val entrySpans = rendered.spans.filterIsInstance<ProvenanceSpan.Entry>()
            entrySpans.size shouldBe 2

            val configEntry = entrySpans.single { it.origin == CompositionOrigin.Config }
            configEntry.sourceLoc shouldNotBe -1
            configText2.substring(configEntry.sourceLoc, configEntry.sourceEndLoc) shouldBe "\"c\""

            val pluginEntry = entrySpans.single { it.origin is CompositionOrigin.Contribution }
            pluginEntry.sourceLoc shouldBe -1
            pluginEntry.sourceEndLoc shouldBe -1
        }
    }

    context("window fixture") {
        val windowRegistry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "window.xdls",
                        """
                        root Host2 {
                          host2 {
                            items: [String]
                          }
                        }
                        """.trimIndent(),
                    ),
                ),
            )
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            build.registry
        }
        val host2 = windowRegistry.resolveRoot("host2")!!

        test("span coverage: a config reset that floors defaults contributions yields a Window span") {
            val d1 = ListDescriptor(append = listOf(strLit("a")))
            val d2 = ListDescriptor(append = listOf(strLit("b")))
            val env = DefaultsEnvironment.of(
                mapOf(
                    host2 to mapOf(
                        "items" to ListComposedCell(
                            origins = listOf(pluginOrigin("a.xdl"), pluginOrigin("b.xdl")),
                            descriptors = listOf(d1, d2),
                            fold = foldList(listOf(d1, d2)),
                            cellPoison = null,
                        ),
                    ),
                ),
                errors = emptyList(),
            )
            val parsed = Parser.parse("config", "host2 {\n  items { reset [\"only\"] }\n}\n")
            check(parsed is ParseResult.Valid)
            val result = Evaluator.evaluate(windowRegistry, parsed.file, parsed.sourceMap, env)
            result.errors shouldBe emptyList()

            val rendered = EffectiveViewRenderer.render(result.definition!!)
            val window = rendered.spans.filterIsInstance<ProvenanceSpan.Window>().single()
            window.clip shouldBe WindowClip(floorOrigin = CompositionOrigin.Config, unobservedBelow = 2, lockOrigin = null, unobservedAbove = 0)
            rendered.text.substring(window.start, window.end) shouldBe "["
        }
    }

    context("activation provenance") {
        // The `ProvenanceSpan.Extension` of an activated extension (`docs/specs/effective-view.md` §3.2).

        test("activation provenance: a config-written activation's Extension span carries its own site and no rule activators") {
            val rendered = EffectiveViewRenderer.render(originalResult().definition!!)
            val extSpan = rendered.spans.filterIsInstance<ProvenanceSpan.Extension>().single()
            rendered.text.substring(extSpan.start, extSpan.end) shouldBe "toolchain"
            extSpan.configLoc shouldNotBe -1
            configText.substring(extSpan.configLoc, extSpan.configEndLoc) shouldBe "toolchain"
            extSpan.activators shouldBe emptyList()

            val ext = originalResult().definition!!.record.activeExtensions.single { it.blockName == "toolchain" }
            ext.nameLoc shouldNotBe -1
            ext.activationOrigins shouldBe emptyList()
        }

        val activationRegistry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "activation.xdls",
                        """
                        root Host4 with Buildable4 {
                          host4 {
                          }
                        }
                        trait Buildable4
                        extension Toolchain4 for Buildable4 {
                          toolchain4 {
                            vendor: String = "adoptium"
                          }
                        }
                        """.trimIndent(),
                    ),
                ),
            )
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            build.registry
        }
        val host4 = activationRegistry.resolveRoot("host4")!!
        val toolchain4Ext = activationRegistry.findExtensionsByBlockName("toolchain4").single()

        /**
         * An environment that holds only [origins], at the path of the activation of `toolchain4` in `host4`
         * (`docs/specs/composable-defaults-spec.md` §7.2), with no cell.
         */
        fun activationEnv(origins: List<ActivationOrigin>): DefaultsEnvironment = DefaultsEnvironment.ofPaths(
            cells = emptyMap(),
            errors = emptyList(),
            activationOrigins = mapOf(
                ActivationPath.of(host4) + Step(toolchain4Ext.blockName, toolchain4Ext) to origins,
            ),
        )

        test("activation provenance: a defaults-only activation (no config) carries its rule origin and no config site") {
            val origin = ActivationOrigin("settings.gradle.xdl", loc = 10, endLoc = 30, layer = "settings")
            val parsed = Parser.parse("config", "host4 {\n}\n")
            check(parsed is ParseResult.Valid)
            val result = Evaluator.evaluate(activationRegistry, parsed.file, parsed.sourceMap, activationEnv(listOf(origin)))
            result.errors shouldBe emptyList()
            val definition = result.definition!!

            val ext = definition.record.activeExtensions.single()
            ext.nameLoc shouldBe -1
            ext.activationOrigins shouldBe listOf(origin)

            val rendered = EffectiveViewRenderer.render(definition)
            val extSpan = rendered.spans.filterIsInstance<ProvenanceSpan.Extension>().single()
            extSpan.configLoc shouldBe -1
            extSpan.configEndLoc shouldBe -1
            extSpan.activators shouldBe listOf(origin)
        }

        test("activation provenance: multiple rules activating the same extension are all retained, in order") {
            val originA = ActivationOrigin("plugin-a.xdl", loc = 1, endLoc = 5, layer = "plugin")
            val originB = ActivationOrigin("plugin-b.xdl", loc = 2, endLoc = 6, layer = "plugin")
            val parsed = Parser.parse("config", "host4 {\n}\n")
            check(parsed is ParseResult.Valid)
            val result = Evaluator.evaluate(activationRegistry, parsed.file, parsed.sourceMap, activationEnv(listOf(originA, originB)))
            result.errors shouldBe emptyList()
            val definition = result.definition!!

            val ext = definition.record.activeExtensions.single()
            ext.activationOrigins shouldBe listOf(originA, originB)

            val rendered = EffectiveViewRenderer.render(definition)
            val extSpan = rendered.spans.filterIsInstance<ProvenanceSpan.Extension>().single()
            extSpan.activators shouldBe listOf(originA, originB)
        }

        test("activation provenance: config activation alongside rule activators keeps both") {
            val origin = ActivationOrigin("settings.gradle.xdl", loc = 10, endLoc = 30, layer = "settings")
            val configText4 = "host4 {\n  toolchain4 {\n  }\n}\n"
            val parsed = Parser.parse("config", configText4)
            check(parsed is ParseResult.Valid)
            val result = Evaluator.evaluate(activationRegistry, parsed.file, parsed.sourceMap, activationEnv(listOf(origin)))
            result.errors shouldBe emptyList()
            val definition = result.definition!!

            val ext = definition.record.activeExtensions.single()
            ext.nameLoc shouldNotBe -1
            configText4.substring(ext.nameLoc, ext.nameEndLoc) shouldBe "toolchain4"
            ext.activationOrigins shouldBe listOf(origin)

            val rendered = EffectiveViewRenderer.render(definition)
            val extSpan = rendered.spans.filterIsInstance<ProvenanceSpan.Extension>().single()
            extSpan.configLoc shouldNotBe -1
            extSpan.activators shouldBe listOf(origin)
        }
    }
})

/**
 * The part of an effective value that the round-trip gate compares (`docs/specs/effective-view.md` §3.7), which
 * [normalize] builds. [normalize] reduces a composed value to the plain list or map of its children. No node keeps a
 * provenance, an op, a poison or a range. The gate evaluates a tree from the view. That tree has only config
 * provenance, holds no poison, and has its ranges in the text of the view.
 */
private sealed interface NormalizedValue {
    data class Prim(val value: PrimitiveValue) : NormalizedValue
    data class Rec(val type: String, val properties: Map<String, NormalizedValue>, val extensions: Map<String, NormalizedValue>) : NormalizedValue
    data class Lst(val elements: List<NormalizedValue>) : NormalizedValue
    data class Mp(val entries: Map<PrimitiveValue, NormalizedValue>) : NormalizedValue
}

private fun normalize(record: EffectiveRecord): NormalizedValue.Rec = NormalizedValue.Rec(
    type = renderTypeName(record.type),
    properties = record.properties.filter { it.value !is EffectivePoison }.associate { it.name to normalize(it.value) },
    extensions = record.activeExtensions.associate { it.blockName to normalize(it.record) },
)

private fun normalize(value: EffectiveValue): NormalizedValue = when (value) {
    is EffectivePrimitive -> NormalizedValue.Prim(value.value)
    is EffectiveRecord -> normalize(value)
    is EffectiveList -> NormalizedValue.Lst(value.elements.map { normalize(it) })
    is EffectiveMap -> NormalizedValue.Mp(value.entries.associate { (it.key as EffectivePrimitive).value to normalize(it.value) })
    is EffectiveComposedList -> NormalizedValue.Lst(value.elements.map { normalize(it.value) })
    is EffectiveComposedMap -> NormalizedValue.Mp(
        value.entries.filterIsInstance<CleanMapEntry>().associate { (it.key as EffectivePrimitive).value to normalize(it.value) },
    )
    is EffectivePoison -> error("a poisoned value must be filtered out by the caller (see normalize(EffectiveRecord))")
    is EffectiveDefaultsEntry -> error("not exercised by this fixture")
    is EffectiveContainerContribution -> normalize(value.project())
}
