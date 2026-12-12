package xdl.lsp.protocol

// The actuals of the protocol types on the JVM, each the LSP4J type of its name. The file comment of
// `lsp/xdl-lsp-core/src/commonMain/kotlin/xdl/lsp/protocol/Protocol.kt` says why.

actual typealias CompletionItemKind = org.eclipse.lsp4j.CompletionItemKind

actual typealias InsertTextFormat = org.eclipse.lsp4j.InsertTextFormat

actual typealias SymbolKind = org.eclipse.lsp4j.SymbolKind

actual typealias Position = org.eclipse.lsp4j.Position

actual typealias Range = org.eclipse.lsp4j.Range

actual typealias TextEdit = org.eclipse.lsp4j.TextEdit

actual typealias InsertReplaceEdit = org.eclipse.lsp4j.InsertReplaceEdit

actual typealias Location = org.eclipse.lsp4j.Location

actual typealias MarkupContent = org.eclipse.lsp4j.MarkupContent

actual typealias Hover = org.eclipse.lsp4j.Hover

actual typealias Command = org.eclipse.lsp4j.Command

actual typealias CompletionItemLabelDetails = org.eclipse.lsp4j.CompletionItemLabelDetails

actual typealias CompletionItem = org.eclipse.lsp4j.CompletionItem

actual typealias Either<L, R> = org.eclipse.lsp4j.jsonrpc.messages.Either<L, R>

actual fun <L, R> eitherForLeft(value: L): Either<L, R> =
    org.eclipse.lsp4j.jsonrpc.messages.Either.forLeft(value)

actual fun <L, R> eitherForRight(value: R): Either<L, R> =
    org.eclipse.lsp4j.jsonrpc.messages.Either.forRight(value)
