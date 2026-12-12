package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TypeHierarchyPrepareParams
import org.eclipse.lsp4j.TypeHierarchySubtypesParams
import org.eclipse.lsp4j.TypeHierarchySupertypesParams
import xdl.lsp.support.ServerFixture
import java.util.concurrent.TimeUnit

/**
 * The type hierarchy over an LSP connection, where the `data` of an item comes back from the client as a gson
 * object, not as the `Map` that the server sent ([TypeHierarchyProvider]). [TypeHierarchySpec] checks the relation.
 */
class TypeHierarchyServerSpec : FunSpec({

    val schemaUri = "file:///hierarchy.xdls"
    val schemaText = """
        trait Named {
          name: String
        }

        root Server with Named {
          server {
            port: Int
          }
        }
    """.trimIndent() + "\n"

    test("prepare then supertypes then subtypes round-trips through the wire") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(schemaUri, "xdls", 1, schemaText))
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            // Cursor on `Server` in `root Server with Named {` (line 4, columns 5 to 11).
            val prepared = fx.serverProxy.textDocumentService.prepareTypeHierarchy(
                TypeHierarchyPrepareParams(TextDocumentIdentifier(schemaUri), Position(4, 10))
            ).get(5, TimeUnit.SECONDS)
            prepared.size shouldBe 1
            val server = prepared.single()
            server.name shouldBe "Server"
            server.kind shouldBe SymbolKind.Class
            server.uri shouldBe schemaUri

            // An item that came back over the connection, as a client sends it.
            val supertypes = fx.serverProxy.textDocumentService.typeHierarchySupertypes(
                TypeHierarchySupertypesParams(server)
            ).get(5, TimeUnit.SECONDS)
            supertypes.map { it.name } shouldBe listOf("Named")
            supertypes.single().kind shouldBe SymbolKind.Interface

            fx.serverProxy.textDocumentService.typeHierarchySubtypes(
                TypeHierarchySubtypesParams(server)
            ).get(5, TimeUnit.SECONDS).shouldBeEmpty()

            // An item that the server built from such an item.
            val subtypes = fx.serverProxy.textDocumentService.typeHierarchySubtypes(
                TypeHierarchySubtypesParams(supertypes.single())
            ).get(5, TimeUnit.SECONDS)
            subtypes.map { it.name } shouldBe listOf("Server")
        }
    }

    test("a .xdl configuration prepares no type hierarchy") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(schemaUri, "xdls", 1, schemaText))
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val configUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(configUri, "xdl", 1, "server {\n  name \"a\"\n  port 1\n}\n")
                )
            )
            fx.client.awaitPublishCount(configUri, 1) shouldBe emptyList()

            fx.serverProxy.textDocumentService.prepareTypeHierarchy(
                TypeHierarchyPrepareParams(TextDocumentIdentifier(configUri), Position(0, 2))
            ).get(5, TimeUnit.SECONDS).shouldBeEmpty()
        }
    }
})
