package xdl.lsp

import com.google.gson.JsonParser
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TypeHierarchyItem
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.eval.XdlsDocResolver
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildIndex
import xdl.lsp.support.positionToOffset
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser

/**
 * The relation that [TypeHierarchyProvider] reports, over schemas of several packages: the item at a cursor
 * ([TypeHierarchyProvider.prepare]), and the supertypes and subtypes that a `with` clause and the branches of a union
 * give. The `for` target of an extension is in no expectation, in either direction, whatever kind it names
 * (`docs/specs/extension-targets.md` §6).
 */
class TypeHierarchySpec : FunSpec({

    val baseUri = "file:///base.xdls"
    val appUri = "file:///app.xdls"
    val farUri = "file:///far.xdls"
    val dispatchUri = "file:///dispatch.xdls"

    // The tests assert lines and characters of these documents, and their comments name the lines. An edit of a
    // document changes both.
    val baseText = """
        package com.acme.base

        trait Named {
          name: String
        }

        trait Tagged {
          tag: String
        }

        record BaseRecord with Named {
          base: Int
        }

        record FarRecord {
          far: Int
        }
    """.trimIndent() + "\n"

    val appText = """
        package com.acme.app

        import com.acme.base

        /// A server.
        root Server with Named & Tagged {
          server {
            port: Port
            shape: Shape
          }
        }

        record Endpoint with Named {
          path: String
        }

        extension Metrics with Tagged for Named {
          metrics {
            enabled: Bool
          }
        }

        type Port = Int where it > 0

        type Shape = Endpoint | Port | String | [Int]

        type Plain = Int

        record Alpha { a: Int }
        record Beta { b: Int }
        record Gamma { c: Int }

        type First = Alpha | Beta

        type Second = Alpha | Gamma

        type Merged = First | Second
    """.trimIndent() + "\n"

    // A union whose branch another package declares. The hierarchy reports the branch whatever form the generated
    // Java gives it (see `TypeHierarchyProvider`).
    val farText = """
        package com.acme.far

        import com.acme.base

        type Far = FarRecord | Int
    """.trimIndent() + "\n"

    // Extensions whose `for` targets name an extension and a record. The document imports no package, so `Named`
    // resolves to its extension and not to `com.acme.base.Named` (`docs/specs/schema-registry.md` §4.1).
    val dispatchText = """
        package com.acme.dispatch

        trait Anchor

        extension Named for Anchor {
          named {
            n: String
          }
        }

        extension M for Named {
          m {
            v: Int
          }
        }

        record Slot { s: Int }

        extension Onto for Slot {
          onto {
            w: Int
          }
        }
    """.trimIndent() + "\n"

    val docs = listOf(
        LspDoc(baseUri, baseText),
        LspDoc(appUri, appText),
        LspDoc(farUri, farText),
        LspDoc(dispatchUri, dispatchText),
    )

    val registry = when (val r = SchemaRegistry.build(docs.map { NamedSchema(it.uri, it.text) })) {
        is RegistryBuildResult.Built -> r.registry
        is RegistryBuildResult.Errors -> error("fixture schemas must build: ${r.errors}")
    }
    val index = buildIndex(docs)

    fun prepareAt(uri: String, line: Int, character: Int): List<TypeHierarchyItem> {
        val doc = docs.first { it.uri == uri }
        val parsed = SchemaParser.parse(doc.uri, doc.text)
        check(parsed is SchemaParseResult.Valid) { "fixture must parse: $uri" }
        val cursor = positionToOffset(doc.text, line, character)
        val refs = XdlsDocResolver(registry).resolveAt(uri, parsed.file, parsed.sourceMap, cursor)
        val element = SchemaNamedElementFinder.find(parsed.file, cursor, parsed.sourceMap, refs)
        return TypeHierarchyProvider.prepare(element, cursor, parsed.file, index)
    }

    fun single(uri: String, line: Int, character: Int): TypeHierarchyItem =
        prepareAt(uri, line, character).also { it.size shouldBe 1 }.single()

    fun names(items: List<TypeHierarchyItem>): List<String> = items.map { it.name }

    context("prepare") {
        test("the declared name of a root prepares to that root, fully populated") {
            // app.xdls line 5: `root Server with Named & Tagged {`, `Server` at columns 5 to 11.
            val item = single(appUri, 5, 10)
            item.name shouldBe "Server"
            item.detail shouldBe "root (com.acme.app)"
            item.kind shouldBe SymbolKind.Class
            item.uri shouldBe appUri
            // The declaration from its keyword to its closing brace (lines 5 to 10), without the `///` run before it.
            item.range shouldBe Range(Position(5, 0), Position(10, 1))
            item.selectionRange shouldBe Range(Position(5, 5), Position(5, 11))
            item.data shouldBe mapOf("qname" to "com.acme.app.Server", "kind" to "Root")
        }

        test("the declaration KEYWORD prepares to the declaration it opens (the hover-only landing zone)") {
            single(appUri, 5, 2).name shouldBe "Server"
        }

        test("a with-clause type ref prepares to the trait it names, across packages") {
            // `with Named`, `Named` at columns 17 to 22 on line 5.
            val item = single(appUri, 5, 22)
            item.name shouldBe "Named"
            item.detail shouldBe "trait (com.acme.base)"
            item.kind shouldBe SymbolKind.Interface
            item.uri shouldBe baseUri
            item.range shouldBe Range(Position(2, 0), Position(4, 1))
            item.selectionRange shouldBe Range(Position(2, 6), Position(2, 11))
            item.data shouldBe mapOf("qname" to "com.acme.base.Named", "kind" to "Trait")
        }

        test("a body block name prepares to its owning root") {
            single(appUri, 6, 4).name shouldBe "Server"
        }

        test("a property name prepares to its owning declaration, not to the property") {
            single(appUri, 7, 6).name shouldBe "Server"
        }

        test("whitespace inside a body falls back to the enclosing declaration") {
            single(appUri, 9, 1).name shouldBe "Server"
        }

        test("a cursor outside every declaration prepares nothing") {
            prepareAt(appUri, 3, 0).shouldBeEmpty()
        }

        test("a record, an extension and each alias kind all prepare to themselves") {
            single(appUri, 12, 9).name shouldBe "Endpoint"
            single(appUri, 16, 12).let {
                it.name shouldBe "Metrics"
                it.detail shouldBe "extension (com.acme.app)"
                it.kind shouldBe SymbolKind.Class
            }
            single(appUri, 22, 6).let {
                it.name shouldBe "Port"
                it.detail shouldBe "type alias (com.acme.app)"
                it.kind shouldBe SymbolKind.TypeParameter
            }
            single(appUri, 24, 6).name shouldBe "Shape"
            single(appUri, 26, 6).name shouldBe "Plain"
        }

        test("prepare looks a declaration up by its EXACT kind, not by qname across kinds") {
            // A qname that two kinds declare, which the registry rejects and a buffer being edited can hold. The
            // index holds both, and `findAnyByQName` gives the record whatever the cursor is on. `prepare` reads only
            // the index, so the test builds no registry.
            val collidingUri = "file:///colliding.xdls"
            val collidingText = "record Both {\n  a: Int\n}\n\nroot Both {\n  both {\n    b: Int\n  }\n}\n"
            val collidingIndex = buildIndex(listOf(LspDoc(collidingUri, collidingText)))
            val parsed = SchemaParser.parse(collidingUri, collidingText)
            check(parsed is SchemaParseResult.Valid)

            fun prepareIn(line: Int, character: Int): TypeHierarchyItem {
                val cursor = positionToOffset(collidingText, line, character)
                val element = SchemaNamedElementFinder.find(parsed.file, cursor, parsed.sourceMap, emptyList())
                return TypeHierarchyProvider.prepare(element, cursor, parsed.file, collidingIndex).single()
            }

            prepareIn(0, 8).let { // the `record Both` name
                it.kind shouldBe SymbolKind.Struct
                it.data shouldBe mapOf("qname" to "Both", "kind" to "Record")
                it.detail shouldBe "record"
            }
            prepareIn(4, 10).let { // the `{` in the header of `root Both`
                it.kind shouldBe SymbolKind.Class
                it.data shouldBe mapOf("qname" to "Both", "kind" to "Root")
                it.detail shouldBe "root"
            }
        }
    }

    context("supertypes") {
        test("a root's supertypes are its with-clause traits, sorted by qname") {
            val server = single(appUri, 5, 10)
            names(TypeHierarchyProvider.supertypes(server, registry, index)) shouldBe listOf("Named", "Tagged")
        }

        test("a record's supertypes are its traits, then every union alias that admits it") {
            val endpoint = single(appUri, 12, 9)
            names(TypeHierarchyProvider.supertypes(endpoint, registry, index)) shouldBe listOf("Named", "Shape")
        }

        test("a record in no union has only its traits") {
            val baseRecord = single(baseUri, 10, 9)
            baseRecord.name shouldBe "BaseRecord"
            names(TypeHierarchyProvider.supertypes(baseRecord, registry, index)) shouldBe listOf("Named")
        }

        test("an extension's supertypes are its with-clause traits only — the for target is invisible") {
            val metrics = single(appUri, 16, 12)
            // `extension Metrics with Tagged for Named`.
            names(TypeHierarchyProvider.supertypes(metrics, registry, index)) shouldBe listOf("Tagged")
        }

        test("an EXTENSION named as a for target is no supertype of the extension targeting it") {
            // `extension M for Named`, where `Named` is an extension.
            val m = single(dispatchUri, 10, 10)
            m.name shouldBe "M"
            TypeHierarchyProvider.supertypes(m, registry, index).shouldBeEmpty()
        }

        test("a RECORD named as a for target is no supertype of the extension targeting it") {
            val onto = single(dispatchUri, 18, 12)
            onto.name shouldBe "Onto"
            TypeHierarchyProvider.supertypes(onto, registry, index).shouldBeEmpty()
        }

        test("a trait has no supertypes") {
            val named = single(appUri, 5, 22)
            TypeHierarchyProvider.supertypes(named, registry, index).shouldBeEmpty()
        }

        test("a refinement alias's supertypes are the union aliases that admit it") {
            val port = single(appUri, 22, 6)
            names(TypeHierarchyProvider.supertypes(port, registry, index)) shouldBe listOf("Shape")
        }

        test("a union alias and a transparent alias have no supertypes") {
            TypeHierarchyProvider.supertypes(single(appUri, 24, 6), registry, index).shouldBeEmpty()
            TypeHierarchyProvider.supertypes(single(appUri, 26, 6), registry, index).shouldBeEmpty()
        }
    }

    context("subtypes") {
        test("a trait's subtypes are roots, then records, then extensions that carry it") {
            val named = single(appUri, 5, 22)
            // `Metrics` targets `Named`, and carries `Tagged`.
            names(TypeHierarchyProvider.subtypes(named, registry, index)) shouldBe
                listOf("Server", "Endpoint", "BaseRecord")
        }

        test("a trait carried by an extension lists it after the roots and records") {
            // The root `Server` and the extension `Metrics` carry `Tagged`.
            val tagged = single(baseUri, 6, 8)
            tagged.name shouldBe "Tagged"
            names(TypeHierarchyProvider.subtypes(tagged, registry, index)) shouldBe listOf("Server", "Metrics")
        }

        test("an extension targeted by another extension lists no subtype — a `for` is dispatch") {
            // `extension M for Named`, where `Named` is an extension.
            val named = single(dispatchUri, 4, 12)
            named.name shouldBe "Named"
            TypeHierarchyProvider.subtypes(named, registry, index).shouldBeEmpty()
        }

        test("a record targeted by an extension lists no subtype") {
            val slot = single(dispatchUri, 16, 8)
            slot.name shouldBe "Slot"
            TypeHierarchyProvider.subtypes(slot, registry, index).shouldBeEmpty()
        }

        test("a union alias's subtypes are its NAMED branches in resolved order; primitives and containers are skipped") {
            val shape = single(appUri, 24, 6)
            // `Endpoint | Port | String | [Int]`, whose `String` and `[Int]` branches name no declaration.
            names(TypeHierarchyProvider.subtypes(shape, registry, index)) shouldBe listOf("Endpoint", "Port")
        }

        test("roots, records, extensions, refinements and transparent aliases have no subtypes") {
            TypeHierarchyProvider.subtypes(single(appUri, 5, 10), registry, index).shouldBeEmpty()
            TypeHierarchyProvider.subtypes(single(appUri, 12, 9), registry, index).shouldBeEmpty()
            TypeHierarchyProvider.subtypes(single(appUri, 16, 12), registry, index).shouldBeEmpty()
            TypeHierarchyProvider.subtypes(single(appUri, 22, 6), registry, index).shouldBeEmpty()
            TypeHierarchyProvider.subtypes(single(appUri, 26, 6), registry, index).shouldBeEmpty()
        }
    }

    context("a union and a branch in different packages") {
        // A relation of the schema, whatever package declares the branch (see `TypeHierarchyProvider`).
        test("a record's supertypes include a union in another package that admits it") {
            // base.xdls line 14: `record FarRecord {`, `FarRecord` at columns 7 to 16.
            val farRecord = single(baseUri, 14, 9)
            farRecord.name shouldBe "FarRecord"
            val supertypes = TypeHierarchyProvider.supertypes(farRecord, registry, index)
            names(supertypes) shouldBe listOf("Far")
            supertypes.single().uri shouldBe farUri
            supertypes.single().detail shouldBe "type alias (com.acme.far)"
        }

        test("a union alias's subtypes reach a branch declared in another package") {
            // far.xdls line 4: `type Far = FarRecord | Int`, `Far` at columns 5 to 8.
            val far = single(farUri, 4, 6)
            far.name shouldBe "Far"
            val subtypes = TypeHierarchyProvider.subtypes(far, registry, index)
            names(subtypes) shouldBe listOf("FarRecord")
            subtypes.single().uri shouldBe baseUri
        }
    }

    context("composed unions") {
        // The branches of a union after the flattening and the merge (`docs/specs/union-branches.md` §1.1 and §1.2).
        test("a union composed of unions lists each branch once, in resolved order") {
            // app.xdls line 36: `type Merged = First | Second`, `Merged` at columns 5 to 11.
            val merged = single(appUri, 36, 6)
            merged.name shouldBe "Merged"
            // `First = Alpha | Beta` and `Second = Alpha | Gamma`, which share `Alpha`.
            names(TypeHierarchyProvider.subtypes(merged, registry, index)) shouldBe
                listOf("Alpha", "Beta", "Gamma")
        }

        test("a record shared by two composed unions lists every alias admitting it") {
            // app.xdls line 28: `record Alpha { a: Int }`, `Alpha` at columns 7 to 12.
            val alpha = single(appUri, 28, 9)
            alpha.name shouldBe "Alpha"
            names(TypeHierarchyProvider.supertypes(alpha, registry, index)) shouldBe
                listOf("First", "Merged", "Second")
        }
    }

    context("`closed`") {
        test("a closed root is still a subtype of the trait it carries, and the trait still lists it") {
            // A closed body still carries its traits (`docs/specs/extension-targets.md` §3.3). The fixture is a
            // universe of its own, since the tests above assert the lines of the shared documents.
            val closedUri = "file:///closed.xdls"
            val closedText = """
                trait Marker {
                  m: Int
                }

                closed root Shut with Marker {
                  shut {
                    a: Int
                  }
                }
            """.trimIndent() + "\n"
            val closedDocs = listOf(LspDoc(closedUri, closedText))
            val closedRegistry =
                when (val r = SchemaRegistry.build(closedDocs.map { NamedSchema(it.uri, it.text) })) {
                    is RegistryBuildResult.Built -> r.registry
                    is RegistryBuildResult.Errors -> error("fixture schemas must build: ${r.errors}")
                }
            val closedIndex = buildIndex(closedDocs)
            val parsed = SchemaParser.parse(closedUri, closedText)
            check(parsed is SchemaParseResult.Valid)

            fun prepareIn(line: Int, character: Int): TypeHierarchyItem {
                val cursor = positionToOffset(closedText, line, character)
                val element = SchemaNamedElementFinder.find(parsed.file, cursor, parsed.sourceMap, emptyList())
                return TypeHierarchyProvider.prepare(element, cursor, parsed.file, closedIndex).single()
            }

            // line 4: `closed root Shut with Marker {`, `Shut` at columns 12 to 16, `Marker` at 22 to 28.
            val shut = prepareIn(4, 17)
            shut.name shouldBe "Shut"
            shut.detail shouldBe "root"
            names(TypeHierarchyProvider.supertypes(shut, closedRegistry, closedIndex)) shouldBe listOf("Marker")

            val marker = prepareIn(4, 27)
            marker.name shouldBe "Marker"
            names(TypeHierarchyProvider.subtypes(marker, closedRegistry, closedIndex)) shouldBe listOf("Shut")
        }
    }

    test("a root sharing another's block name keeps its place in the hierarchy") {
        // A root whose block name another root declares keeps a qname of its own (`docs/specs/root-block-names.md`
        // §2.3), from which its item resolves. The fixture is a universe of its own, as for the closed root.
        val aUri = "file:///a.xdls"
        val aText = """
            package a

            trait Marker {
              m: Int
            }

            root App with Marker {
              app {
                fromA: Int
              }
            }
        """.trimIndent() + "\n"
        val bUri = "file:///b.xdls"
        val bText = """
            package b

            root App {
              app {
                fromB: Int
              }
            }
        """.trimIndent() + "\n"
        val sharedDocs = listOf(LspDoc(aUri, aText), LspDoc(bUri, bText))
        val sharedRegistry =
            when (val r = SchemaRegistry.build(sharedDocs.map { NamedSchema(it.uri, it.text) })) {
                is RegistryBuildResult.Built -> r.registry
                is RegistryBuildResult.Errors -> error("fixture schemas must build: ${r.errors}")
            }
        val sharedIndex = buildIndex(sharedDocs)
        val parsed = SchemaParser.parse(aUri, aText)
        check(parsed is SchemaParseResult.Valid)

        fun prepareIn(line: Int, character: Int): TypeHierarchyItem {
            val cursor = positionToOffset(aText, line, character)
            val element = SchemaNamedElementFinder.find(parsed.file, cursor, parsed.sourceMap, emptyList())
            return TypeHierarchyProvider.prepare(element, cursor, parsed.file, sharedIndex).single()
        }

        // line 6: `root App with Marker {`, `App` at columns 5 to 8, `Marker` at 14 to 20.
        val app = prepareIn(6, 10)
        app.name shouldBe "App"
        app.detail shouldBe "root (a)"
        names(TypeHierarchyProvider.supertypes(app, sharedRegistry, sharedIndex)) shouldBe listOf("Marker")

        val marker = prepareIn(6, 19)
        marker.name shouldBe "Marker"
        names(TypeHierarchyProvider.subtypes(marker, sharedRegistry, sharedIndex)) shouldBe listOf("App")
    }

    context("the `data` round trip") {
        test("an item resolves from a gson JsonObject data payload, the shape a wire round trip delivers") {
            val server = single(appUri, 5, 10)
            val onTheWire = TypeHierarchyItem(
                server.name, server.kind, server.uri, server.range, server.selectionRange, server.detail,
            ).apply {
                data = JsonParser.parseString("""{"qname": "com.acme.app.Server", "kind": "Root"}""")
            }
            names(TypeHierarchyProvider.supertypes(onTheWire, registry, index)) shouldBe listOf("Named", "Tagged")
        }

        test("an item with no, malformed, or unknown data resolves to nothing rather than throwing") {
            val server = single(appUri, 5, 10)
            fun withData(payload: Any?): TypeHierarchyItem = TypeHierarchyItem(
                server.name, server.kind, server.uri, server.range, server.selectionRange, server.detail,
            ).apply { data = payload }

            TypeHierarchyProvider.supertypes(withData(null), registry, index).shouldBeEmpty()
            TypeHierarchyProvider.supertypes(withData("com.acme.app.Server"), registry, index).shouldBeEmpty()
            TypeHierarchyProvider.supertypes(withData(mapOf("qname" to "com.acme.app.Server")), registry, index)
                .shouldBeEmpty()
            TypeHierarchyProvider.supertypes(
                withData(mapOf("qname" to "com.acme.app.Server", "kind" to "Gadget")), registry, index,
            ).shouldBeEmpty()
            // A well-formed payload naming a declaration the universe doesn't hold.
            TypeHierarchyProvider.supertypes(
                withData(mapOf("qname" to "com.acme.app.Nope", "kind" to "Root")), registry, index,
            ).shouldBeEmpty()
            // The right qname with another kind, which the lookup by exact kind does not resolve.
            TypeHierarchyProvider.subtypes(
                withData(mapOf("qname" to "com.acme.app.Server", "kind" to "Trait")), registry, index,
            ).shouldBeEmpty()
        }
    }
})
