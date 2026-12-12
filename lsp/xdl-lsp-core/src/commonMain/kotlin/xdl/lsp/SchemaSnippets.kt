package xdl.lsp

import xdl.lsp.protocol.*

/**
 * The snippets of the declarations of a `.xdls` document, with `package`, `import` and a `///` doc comment, which
 * completion offers at its top level ([SchemaCompletionContext.TopLevel]). A client filters them by the prefix that the
 * author has typed.
 */
object SchemaSnippets {

    val all: List<CompletionItem> = listOf(
        snippet("///", "/// \${0:doc}", "doc comment (markdown)"),
        // A snippet with the `closed` modifier for each declaration that takes it (`docs/specs/extension-targets.md`
        // §4.1). A `type` takes none.
        snippet("closed-extension",
            "closed extension \${1:Name} for \${2:Target} {\n  \${3:blockName} {\n    \$0\n  }\n}",
            "closed extension — no extension applies to its body"),
        snippet("closed-record",
            "closed record \${1:Name} {\n  \$0\n}",
            "closed record — no extension applies to its body"),
        snippet("closed-root",
            "closed root \${1:Name} {\n  \${2:blockName} {\n    \$0\n  }\n}",
            "closed root — no extension applies to its body"),
        snippet("closed-trait", "closed trait \${1:Name}", "closed trait — not a legal extension target"),
        snippet("extension",
            "extension \${1:Name} for \${2:Target} {\n  \${3:blockName} {\n    \$0\n  }\n}",
            "extension spliced into a trait's carriers, a root, an extension or a record"),
        snippet("import", "import \${1:org.example.module}", "import another schema package"),
        snippet("package", "package \${1:org.example}", "package declaration"),
        snippet("record", "record \${1:Name} {\n  \$0\n}", "structural record type"),
        snippet("root",
            "root \${1:Name} {\n  \${2:blockName} {\n    \$0\n  }\n}",
            "top-level root definition"),
        snippet("root-with",
            "root \${1:Name} with \${2:Trait} {\n  \${3:blockName} {\n    \$0\n  }\n}",
            "root with a trait constraint"),
        snippet("trait", "trait \${1:Name}", "capability marker trait"),
        snippet("type", "type \${1:Alias} = \${2:String}", "type alias / union"),
        snippet("type-comparison",
            "type \${1:Name} = \${2:Int} where it \${3|>,>=,<,<=,==,!=|} \${4:0}",
            "refinement type with comparison predicate"),
        snippet("type-length",
            "type \${1:Name} = String where length in \${2:1}..\${3:32}",
            "refinement type with length range (string only)"),
        snippet("type-matches",
            "type \${1:Name} = String where it matches r\"\${2:[a-z]+}\"",
            "refinement type with regex pattern (string only)"),
        snippet("type-range",
            "type \${1:Name} = \${2:Int} where it in \${3:1}..\${4:10}",
            "refinement type with range membership"),
        snippet("type-set",
            "type \${1:Name} = Symbol where it in [\${2::on}, \${3::off}]",
            "refinement type with set membership over symbols"),
    )

    private fun snippet(label: String, insert: String, gloss: String): CompletionItem =
        CompletionItem(label).apply {
            kind = CompletionItemKind.Snippet
            insertTextFormat = InsertTextFormat.Snippet
            insertText = insert
            detail = gloss
        }
}
