package xdl.lsp

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import xdl.eval.QName
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.schema.ParseResult
import xdl.schema.Parser

/**
 * The resolution of a simple name in the document in which it is written ([SchemaIndex.resolveFromFile]), for a simple
 * name that two packages declare. It also covers the edits of a rename that reads it.
 */
class R5ResolutionSpec : FunSpec({

    fun parse(uri: String, text: String): ParsedSchema {
        val valid = Parser.parse(uri, text) as ParseResult.Valid
        return ParsedSchema(uri, valid.file, valid.sourceMap)
    }

    // The tests pass no configuration, and their schemas hold no `///` doc reference. An empty registry and its doc
    // index stand in for the registry of a configuration and for the doc references.
    val noConfigsRegistry = (SchemaRegistry.build(emptyList()) as RegistryBuildResult.Built).registry
    val noDocRefs = DocReferenceIndex.of(noConfigsRegistry)

    val pkgA = parse(
        "file:///a.xdls",
        "package com.a\n\nrecord Cache {\n  size: Int\n}\n\nrecord HolderA {\n  cache: Cache\n}\n",
    )
    val pkgB = parse(
        "file:///b.xdls",
        "package com.b\n\nrecord Cache {\n  ttl: Int\n}\n",
    )
    val importer = parse(
        "file:///imp.xdls",
        "package com.c\n\nimport com.b\n\nrecord HolderC {\n  cache: Cache\n}\n",
    )

    test("own package wins over a cross-package collision; imports resolve next") {
        val index = SchemaIndex.build(listOf(pkgA, pkgB, importer))

        index.findRecordBySimpleName("Cache") shouldBe null
        index.resolveFromFile(listOf("Cache"), pkgA.file)!!.qname shouldBe QName(listOf("com", "a", "Cache"))
        index.resolveFromFile(listOf("Cache"), importer.file)!!.qname shouldBe QName(listOf("com", "b", "Cache"))
        // A qualified name resolves by its qname, whatever the document.
        index.resolveFromFile(listOf("com", "a", "Cache"), importer.file)!!.qname shouldBe
            QName(listOf("com", "a", "Cache"))
    }

    test("duplicate import lines resolving to the same decl are not an R5 ambiguity") {
        // A package imported twice, which the registry reads once (`docs/specs/schema-registry.md` §4.2).
        val dup = parse(
            "file:///dup.xdls",
            "package com.e\n\nimport com.a\nimport com.a\n\nrecord HolderE {\n  cache: Cache\n}\n",
        )
        val index = SchemaIndex.build(listOf(pkgA, pkgB, dup))

        index.resolveFromFile(listOf("Cache"), dup.file)!!.qname shouldBe QName(listOf("com", "a", "Cache"))
    }

    test("rename of a collided record renames own-package TypeRefs and leaves the other package intact") {
        val schemas = listOf(pkgA, pkgB, importer)
        val index = SchemaIndex.build(schemas)
        val info = RenameInfo(
            cursorRange = org.eclipse.lsp4j.Range(org.eclipse.lsp4j.Position(2, 7), org.eclipse.lsp4j.Position(2, 12)),
            currentName = "Cache",
            target = RefTarget.Decl(QName(listOf("com", "a", "Cache")), DeclKind.Record),
        )
        val edit = Rename.computeEdits(info, "Store", schemas, emptyList(), emptyMap(), { noConfigsRegistry }, noDocRefs) { index }
        // The edits are the declaration and the reference of its own package. The `Cache` of `imp.xdls` names
        // `com.b.Cache`.
        edit.changes.keys shouldBe setOf("file:///a.xdls")
        edit.changes.getValue("file:///a.xdls").size shouldBe 2
    }

    test("rename refuses a no-import cross-package TypeRef even when globally unique — strict R5, no fallback") {
        // `com.n` writes `Token` with no import, and only `com.u` declares it. The registry resolves nothing there,
        // while the lookup across packages of `resolveFromFile` would resolve `com.u.Token`. The rename refuses,
        // naming the document.
        val pkgU = parse("file:///u.xdls", "package com.u\n\nrecord Token {\n  v: Int\n}\n")
        val noImport = parse("file:///ni.xdls", "package com.n\n\nrecord HolderN {\n  tok: Token\n}\n")
        val schemas = listOf(pkgU, noImport)
        val index = SchemaIndex.build(schemas)
        val info = RenameInfo(
            cursorRange = org.eclipse.lsp4j.Range(org.eclipse.lsp4j.Position(2, 7), org.eclipse.lsp4j.Position(2, 12)),
            currentName = "Token",
            target = RefTarget.Decl(QName(listOf("com", "u", "Token")), DeclKind.Record),
        )
        val thrown = shouldThrow<ResponseErrorException> {
            Rename.computeEdits(info, "Key", schemas, emptyList(), emptyMap(), { noConfigsRegistry }, noDocRefs) { index }
        }
        thrown.responseError.message.contains("ni.xdls") shouldBe true
    }

    test("rename refuses when a textually-matching single-part TypeRef cannot be resolved at all") {
        // A document that imports both packages declaring `Cache`, and declares none.
        val ambiguous = parse(
            "file:///amb.xdls",
            "package com.d\n\nimport com.a\nimport com.b\n\nrecord HolderD {\n  cache: Cache\n}\n",
        )
        val schemas = listOf(pkgA, pkgB, ambiguous)
        val index = SchemaIndex.build(schemas)
        val info = RenameInfo(
            cursorRange = org.eclipse.lsp4j.Range(org.eclipse.lsp4j.Position(2, 7), org.eclipse.lsp4j.Position(2, 12)),
            currentName = "Cache",
            target = RefTarget.Decl(QName(listOf("com", "a", "Cache")), DeclKind.Record),
        )
        val thrown = shouldThrow<ResponseErrorException> {
            Rename.computeEdits(info, "Store", schemas, emptyList(), emptyMap(), { noConfigsRegistry }, noDocRefs) { index }
        }
        thrown.responseError.message.contains("amb.xdls") shouldBe true
    }
})
