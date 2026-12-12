package xdl.eval

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.schema.ParseResult
import xdl.schema.Parser
import xdl.text.DocReferenceScanner

/**
 * The resolution of doc references by [XdlsDocResolver] (`docs/specs/xdls-doc-references.md` §2 and §3): what a
 * reference names, and its message when it names nothing or several declarations. `render` writes a resolution as one
 * line, so that an expected value reads as the fact it asserts.
 */
class XdlsDocResolverSpec : FunSpec({

    fun registryOf(vararg schemas: Pair<String, String>): SchemaRegistry =
        when (val built = SchemaRegistry.build(schemas.map { NamedSchema(it.first, it.second.trimIndent()) })) {
            is RegistryBuildResult.Built -> built.registry
            is RegistryBuildResult.Errors -> error("registry build failed: ${built.errors.map { it.message }}")
        }

    fun render(resolution: DocResolution): String = when (resolution) {
        is DocResolution.Resolved -> when (val t = resolution.target) {
            is DocTarget.Decl -> "${t.kind} ${t.qname}"
            is DocTarget.Property ->
                "property ${t.ownerQName}.${t.name}" + (t.declaringTrait?.let { " via $it" } ?: "")
            is DocTarget.Branch -> "branch ${t.unionQName}[${t.index}] ${renderTypeName(t.branchType)}"
        }
        is DocResolution.Ambiguous -> "AMBIGUOUS ${resolution.message}"
        is DocResolution.Unresolved -> "UNRESOLVED ${resolution.message}"
    }

    fun resolve(registry: SchemaRegistry, doc: String, scope: DocScope): String =
        render(XdlsDocResolver(registry).resolve(DocReferenceScanner.scan(doc).single(), scope))

    fun scopeOf(pkg: String, imports: List<String> = emptyList(), enclosing: String? = null) =
        DocScope(
            packageParts = if (pkg.isEmpty()) emptyList() else pkg.split("."),
            imports = imports.map { it.split(".") },
            enclosingDecl = enclosing?.let { QName(it.split(".")) },
        )

    context("declaration names") {
        val registry = registryOf(
            "a.xdls" to """
                package a
                record Shared { x: Int }
                record OnlyA { x: Int }
            """,
            "b.xdls" to """
                package b
                record Shared { y: Int }
                record OnlyB { y: Int }
            """,
            "own.xdls" to """
                package own
                import a
                import b
                record Shared { z: Int }
                trait Hooked { hook: Bool }
                root App with Hooked { app { name: String } }
                extension Audit for Hooked { audit { on: Bool } }
                type Alias = Int
                type Port = Int where it in 1..65535
                type Choice = Int | OnlyA
            """,
        )
        val own = scopeOf("own", listOf("a", "b"))

        test("the own package wins outright over every import") {
            resolve(registry, "[Shared]", own) shouldBe "Record own.Shared"
        }

        test("a single import supplies what the own package does not") {
            resolve(registry, "[OnlyA]", own) shouldBe "Record a.OnlyA"
            resolve(registry, "[OnlyB]", own) shouldBe "Record b.OnlyB"
        }

        test("a name in two imported packages is ambiguous, R5-shaped") {
            resolve(registry, "[Shared]", scopeOf("elsewhere", listOf("a", "b"))) shouldBe
                "AMBIGUOUS ambiguous doc reference 'Shared'; defined in 'a', 'b'"
        }

        test("two import lines reaching one declaration are redundant, not ambiguous") {
            resolve(registry, "[OnlyA]", scopeOf("elsewhere", listOf("a", "a"))) shouldBe "Record a.OnlyA"
        }

        test("a multi-part name resolves absolutely, imports or no imports") {
            resolve(registry, "[a.Shared]", scopeOf("elsewhere")) shouldBe "Record a.Shared"
            resolve(registry, "[b.Shared]", own) shouldBe "Record b.Shared"
        }

        test("every declaration kind is one namespace") {
            resolve(registry, "[App]", own) shouldBe "Root own.App"
            resolve(registry, "[Audit]", own) shouldBe "Extension own.Audit"
            resolve(registry, "[Hooked]", own) shouldBe "Trait own.Hooked"
            resolve(registry, "[Choice]", own) shouldBe "Union own.Choice"
            resolve(registry, "[Port]", own) shouldBe "Refinement own.Port"
        }

        test("a transparent alias resolves as itself — it has a name, just nothing behind it") {
            resolve(registry, "[Alias]", own) shouldBe "TransparentAlias own.Alias"
        }

        test("a name nothing declares is unresolved, with a did-you-mean from the scope") {
            resolve(registry, "[OnlyAA]", own) shouldBe
                "UNRESOLVED unresolved doc reference 'OnlyAA'; did you mean one of 'OnlyA', 'OnlyB'?"
            resolve(registry, "[Zzzzzz]", own) shouldBe "UNRESOLVED unresolved doc reference 'Zzzzzz'"
        }

        test("a resolver that does not suggest leaves an unresolved name with no did-you-mean") {
            val site = DocReferenceScanner.scan("[OnlyAA]").single()
            render(XdlsDocResolver(registry, suggest = false).resolve(site, own)) shouldBe
                "UNRESOLVED unresolved doc reference 'OnlyAA'"
        }
    }

    context("members") {
        val registry = registryOf(
            "s.xdls" to """
                package s
                trait Hooked { hook: Bool }
                record Bar with Hooked { baz: String, count: Int }
                trait Named { name: String }
                root App with Named { app { version: Int, defaults: [default] } }
                extension Audit for Named { audit { level: Int } }
            """,
        )
        val inBar = scopeOf("s", enclosing = "s.Bar")

        test("a dotted member resolves on its declaration") {
            resolve(registry, "[Bar.baz]", scopeOf("s")) shouldBe "property s.Bar.baz"
            resolve(registry, "[s.Bar.count]", scopeOf("")) shouldBe "property s.Bar.count"
        }

        test("a bare member resolves against the enclosing declaration") {
            resolve(registry, "[baz]", inBar) shouldBe "property s.Bar.baz"
        }

        test("a bare member outside any declaration resolves to nothing") {
            // The pool of the did-you-mean is in `docs/specs/xdls-doc-references.md` §3.
            resolve(registry, "[baz]", scopeOf("s")) shouldBe
                "UNRESOLVED unresolved doc reference 'baz'; did you mean 'Bar'?"
        }

        test("a trait-supplied property resolves through the owner and names its trait") {
            resolve(registry, "[Bar.hook]", scopeOf("s")) shouldBe "property s.Bar.hook via s.Hooked"
            resolve(registry, "[hook]", inBar) shouldBe "property s.Bar.hook via s.Hooked"
            // On the trait that declares it.
            resolve(registry, "[Hooked.hook]", scopeOf("s")) shouldBe "property s.Hooked.hook"
        }

        test("a root's root-block property and an extension's are members too") {
            resolve(registry, "[App.version]", scopeOf("s")) shouldBe "property s.App.version"
            resolve(registry, "[App.name]", scopeOf("s")) shouldBe "property s.App.name via s.Named"
            resolve(registry, "[Audit.level]", scopeOf("s")) shouldBe "property s.Audit.level"
        }

        test("a quotation-typed property is a plain property reference (§8 Q2)") {
            resolve(registry, "[App.defaults]", scopeOf("s")) shouldBe "property s.App.defaults"
        }

        test("an unknown member suggests the declaration's own members") {
            resolve(registry, "[Bar.bazz]", scopeOf("s")) shouldBe
                "UNRESOLVED unresolved doc reference 'Bar.bazz'; did you mean 'baz'?"
        }

        test("more than one member segment does not resolve, and says why") {
            resolve(registry, "[Bar.baz.length]", scopeOf("s")) shouldBe
                "UNRESOLVED unresolved doc reference 'Bar.baz.length'; a doc reference names at " +
                "most one member after the declaration — name the property's type instead"
        }
    }

    context("member-versus-declaration precedence") {
        val registry = registryOf(
            "s.xdls" to """
                package s
                record colour { r: Int }
                record Holder { colour: Int, other: Bool }
            """,
            "a.xdls" to """
                package a
                record b { x: Int }
            """,
            "t.xdls" to """
                package t
                import a
                record a { b: Int }
            """,
        )

        test("a bare name that is both a member and a declaration is the member") {
            // See `docs/specs/xdls-doc-references.md` §3.
            resolve(registry, "[colour]", scopeOf("s", enclosing = "s.Holder")) shouldBe
                "property s.Holder.colour"
            resolve(registry, "[colour]", scopeOf("s")) shouldBe "Record s.colour"
        }

        test("the qualified form reaches the declaration a member shadows") {
            resolve(registry, "[s.colour]", scopeOf("s", enclosing = "s.Holder")) shouldBe "Record s.colour"
        }

        test("a dotted name is read declaration-first: the package beats the member") {
            // See `docs/specs/xdls-doc-references.md` §2.
            resolve(registry, "[a.b]", scopeOf("t", listOf("a"), enclosing = "t.a")) shouldBe "Record a.b"
        }
    }

    context("kind prefixes") {
        val registry = registryOf(
            "s.xdls" to """
                package s
                trait Hooked { hook: Bool }
                trait Other { other: Bool }
                root JavaLibrary { javaLib { version: Int } }
                record Host with Hooked { h: Int }
                record Guest with Other { g: Int }
                extension HotReload for Hooked { fast { on: Bool } }
                extension QuickReload for Other { fast { on: Bool } }
                extension Solo for Hooked { solo { on: Bool } }
            """,
        )
        val s = scopeOf("s")

        test("a root resolves by declared name and by block name") {
            resolve(registry, "[root:JavaLibrary]", s) shouldBe "Root s.JavaLibrary"
            resolve(registry, "[root:javaLib]", s) shouldBe "Root s.JavaLibrary"
            resolve(registry, "[root:s.JavaLibrary]", scopeOf("")) shouldBe "Root s.JavaLibrary"
        }

        test("an extension resolves by declared name and by a block name only one extension carries") {
            resolve(registry, "[extension:HotReload]", s) shouldBe "Extension s.HotReload"
            resolve(registry, "[extension:solo]", s) shouldBe "Extension s.Solo"
        }

        test("a block name two extensions share across scopes is ambiguous, and the message says how to fix it") {
            resolve(registry, "[extension:fast]", s) shouldBe
                "AMBIGUOUS ambiguous doc reference 'extension:fast'; the block name is declared by " +
                "'s.HotReload', 's.QuickReload'"
        }

        test("a bare name never consults block names") {
            resolve(registry, "[javaLib]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'javaLib'"
            // `solo` is the block name of `Solo`.
            resolve(registry, "[solo]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'solo'; did you mean 'Solo'?"
        }

        test("a prefix resolves in that kind's namespace only") {
            resolve(registry, "[root:HotReload]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'root:HotReload'"
            resolve(registry, "[extension:JavaLibrary]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'extension:JavaLibrary'"
        }

        test("an unresolved prefixed name suggests from that kind's names and block names") {
            resolve(registry, "[root:javaLibrary]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'root:javaLibrary'; " +
                "did you mean one of 'javaLib', 'JavaLibrary'?"
        }
    }

    context("a block name two roots share") {
        // See `docs/specs/root-block-names.md` §1.2 and `docs/specs/xdls-doc-references.md` §3.
        val registry = registryOf(
            "a.xdls" to """
                package a
                root App { app { fromA: Int? } }
            """,
            "b.xdls" to """
                package b
                root App { app { fromB: Int? } }
            """,
        )

        test("each declarer resolves by its declared name") {
            resolve(registry, "[App]", scopeOf("a")) shouldBe "Root a.App"
            resolve(registry, "[a.App]", scopeOf("")) shouldBe "Root a.App"
            resolve(registry, "[root:a.App]", scopeOf("")) shouldBe "Root a.App"
            resolve(registry, "[b.App]", scopeOf("")) shouldBe "Root b.App"
        }

        test("the prefixed block name is ambiguous and offered nowhere") {
            resolve(registry, "[root:app]", scopeOf("a")) shouldBe
                "AMBIGUOUS ambiguous doc reference 'root:app'; the block name is declared by 'a.App', 'b.App'"
            XdlsDocResolver(registry).prefixedCandidates(DocDeclKind.Root, scopeOf("a"))
                .map { (label, decl) -> "$label -> ${decl.qname}" } shouldBe listOf("App -> a.App")
        }
    }

    context("union branches") {
        val registry = registryOf(
            "a.xdls" to """
                package a
                record Twin { x: Int }
            """,
            "b.xdls" to """
                package b
                record Twin { y: Int }
            """,
            "s.xdls" to """
                package s
                record Rec { x: Int }
                type Port = Int where it in 1..65535
                type Choice = String | Rec | Port | [Int]
                type Pairs = Int | [String: Int]
                type Deps = [String]
                type Aliased = Int | Deps
            """,
        )
        val s = scopeOf("s")

        test("a primitive, a record and a refinement branch are all addressable by simple name") {
            resolve(registry, "[Choice.String]", s) shouldBe "branch s.Choice[0] String"
            resolve(registry, "[Choice.Rec]", s) shouldBe "branch s.Choice[1] Rec"
            resolve(registry, "[Choice.Port]", s) shouldBe "branch s.Choice[2] Port"
        }

        test("a branch resolves from inside the alias's own docs, bare") {
            resolve(registry, "[Rec]", scopeOf("s", enclosing = "s.Choice")) shouldBe "branch s.Choice[1] Rec"
        }

        test("the list branch is addressed by its SHAPE, having no name of its own") {
            // See `docs/specs/xdls-doc-references.md` §7.11.
            resolve(registry, "[Choice.[]]", s) shouldBe "branch s.Choice[3] [Int]"
            resolve(registry, "[the elements][Choice.[]]", s) shouldBe "branch s.Choice[3] [Int]"
        }

        test("the map branch likewise, and a shape the union has not is unresolved") {
            resolve(registry, "[Pairs.[:]]", s) shouldBe "branch s.Pairs[1] [String: Int]"
            resolve(registry, "[Choice.[:]]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'Choice.[:]'; did you mean '[]'?"
        }

        test("a shape resolves bare from inside the alias's own docs") {
            resolve(registry, "[[]]", scopeOf("s", enclosing = "s.Choice")) shouldBe
                "branch s.Choice[3] [Int]"
        }

        test("a shape on a non-union owner names nothing") {
            // The pool of the did-you-mean is in `docs/specs/xdls-doc-references.md` §3.
            resolve(registry, "[Rec.[]]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'Rec.[]'; did you mean 'x'?"
            resolve(registry, "[[]]", scopeOf("s", enclosing = "s.Rec")) shouldBe
                "UNRESOLVED unresolved doc reference '[]'; did you mean 'x'?"
        }

        test("a kind prefix cannot reach a branch — a root has none") {
            resolve(registry, "[root:Choice.[]]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'root:Choice.[]'"
        }

        test("a transparent alias to a container is the shape too — the alias name is gone") {
            // `Deps` is a transparent alias of a list type; see `docs/specs/xdls-doc-references.md` §3.
            resolve(registry, "[Aliased.[]]", s) shouldBe "branch s.Aliased[1] [String]"
            resolve(registry, "[Aliased.Deps]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'Aliased.Deps'"
        }

        test("the element type is not addressable through the shape") {
            resolve(registry, "[Choice.Int]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'Choice.Int'"
        }

        test("two branches whose types share a simple name cannot be declared in the first place") {
            // A union of two records named `Twin`, for which `[Both.Twin]` would be ambiguous (`branchIn` in
            // `XdlsDocResolver.kt`); see `docs/specs/union-branches.md` §2.2.
            val built = SchemaRegistry.build(
                listOf(
                    NamedSchema("a.xdls", "package a\nrecord Twin { x: Int }"),
                    NamedSchema("b.xdls", "package b\nrecord Twin { y: Int }"),
                    NamedSchema("amb.xdls", "package amb\nimport a\nimport b\ntype Both = a.Twin | b.Twin"),
                )
            )
            (built as RegistryBuildResult.Errors).errors.map { it.message } shouldBe listOf(
                "union branch 'b.Twin' collides with branch 'a.Twin': both are named 'Twin'; " +
                    "a union's named branches must have distinct names — a value selects its branch by name"
            )
        }

        test("an unknown branch suggests the alias's own branch names") {
            resolve(registry, "[Choice.Recc]", s) shouldBe
                "UNRESOLVED unresolved doc reference 'Choice.Recc'; did you mean 'Rec'?"
        }
    }

    context("resolveDocument") {
        val source = """
            package s

            /// The [Widget] root.
            /// Its [size] property, and a [missing] one.
            root App {
              app {
                /// How big, per [Widget].
                size: Int
              }
            }

            /// A [Widget] record.
            record Widget {
              /// Points back at [App].
              w: Int
            }

            trait Hooked {
              /// A hook on [Widget].
              hook: Bool
            }

            extension Audit for Hooked {
              audit {
                /// Audits [Widget].
                level: Int
              }
            }

            /// The [Widget] choice.
            type Choice =
              /// The [App] branch is not one — a root is not a branch.
              Widget
              | Int
        """.trimIndent()

        val registry = registryOf("s.xdls" to source)
        val refs = parse(source).let { XdlsDocResolver(registry).resolveDocument("s.xdls", it.file, it.sourceMap) }

        test("every doc position in the grammar is visited") {
            refs.map { it.site.name } shouldBe listOf(
                "Widget", "size", "missing", "Widget", "Widget", "App", "Widget", "Widget", "Widget", "App",
            )
        }

        test("each reference carries a source range that slices its own text back out") {
            for (ref in refs) {
                withClue(ref.site.name) {
                    source.substring(ref.loc, ref.endLoc) shouldBe "[${ref.site.name}]"
                    ref.segments.map { source.substring(it.start, it.end) } shouldBe
                        ref.site.segments.map { it.text }
                }
            }
        }

        test("a reference on the second line of a run resolves against the enclosing declaration") {
            val size = refs.single { it.site.name == "size" }
            render(size.resolution) shouldBe "property s.App.size"
        }

        test("the union branch's own doc resolves inside the alias") {
            // The last reference, `[App]`, is on the doc of a branch.
            val onBranch = refs.last()
            render(onBranch.resolution) shouldBe "Root s.App"
        }

        test("only the unresolved and ambiguous sites become warnings") {
            val warnings = XdlsDocResolver(registry).warnings(refs)
            warnings.map { it.message } shouldBe listOf("unresolved doc reference 'missing'")
            warnings.single().code shouldBe DiagnosticCodes.W_DOC_UNRESOLVED_REFERENCE
            warnings.single().documentName shouldBe "s.xdls"
            source.substring(warnings.single().loc, warnings.single().endLoc) shouldBe "[missing]"
        }
    }

    context("source ranges through a multi-line run") {
        val source = """
            package s

            record Holder {
              /// A first line with no reference.
              ///   An indented second naming [Holder],
              /// and a third naming [Holder.value] too.
              value: Int
            }
        """.trimIndent()

        val registry = registryOf("s.xdls" to source)
        val refs = parse(source).let { XdlsDocResolver(registry).resolveDocument("s.xdls", it.file, it.sourceMap) }

        test("a reference on the second and third lines lands on its own source text") {
            refs.map { source.substring(it.loc, it.endLoc) } shouldBe listOf("[Holder]", "[Holder.value]")
            refs.map { render(it.resolution) } shouldBe listOf("Record s.Holder", "property s.Holder.value")
        }
    }

    context("ambiguity codes") {
        val source = """
            package own
            import a
            import b
            /// Names the [Shared] one.
            record R { x: Int }
        """.trimIndent()
        val registry = registryOf(
            "a.xdls" to "package a\nrecord Shared { x: Int }",
            "b.xdls" to "package b\nrecord Shared { y: Int }",
            "own.xdls" to source,
        )

        test("an ambiguous reference warns under its own code") {
            val resolver = XdlsDocResolver(registry)
            val warning = parse(source).let { resolver.warningsFor("own.xdls", it.file, it.sourceMap) }.single()
            warning.message shouldBe "ambiguous doc reference 'Shared'; defined in 'a', 'b'"
            warning.code shouldBe DiagnosticCodes.W_DOC_AMBIGUOUS_REFERENCE
        }
    }
})

private fun parse(source: String): ParseResult.Valid =
    when (val result = Parser.parse("s.xdls", source)) {
        is ParseResult.Valid -> result
        is ParseResult.Invalid -> error("parse failed: ${result.errors.map { it.message }}")
    }
