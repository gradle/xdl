package xdl.lsp.protocol

// The protocol types: the LSP types of the results of this module, declared in common code. On the JVM, each actual is
// the LSP4J type of its name, so that the server sends the results with no conversion. On JS, each actual is a Kotlin
// class with the members of its expect.
//
// Deliberate: an expect class declares the accessor functions of its LSP4J Java bean, such as `getLine` and
// `setLine`, and not properties. The compiler accepts no Java getter and setter as the actual of an expect property,
// and prohibits a Java field as its actual. The region "Property syntax over the accessor functions" gives common code
// the property syntax.

// region Protocol types
expect enum class CompletionItemKind {
    Text, Method, Function, Constructor, Field, Variable, Class, Interface, Module,
    Property, Unit, Value, Enum, Keyword, Snippet, Color, File, Reference, Folder,
    EnumMember, Constant, Struct, Event, Operator, TypeParameter,
}

expect enum class InsertTextFormat { PlainText, Snippet }

expect enum class SymbolKind {
    File, Module, Namespace, Package, Class, Method, Property, Field, Constructor, Enum,
    Interface, Function, Variable, Constant, String, Number, Boolean, Array, Object, Key,
    Null, EnumMember, Struct, Event, Operator, TypeParameter,
}

expect class Position() {
    constructor(line: Int, character: Int)

    fun getLine(): Int
    fun setLine(line: Int)
    fun getCharacter(): Int
    fun setCharacter(character: Int)
}

expect class Range() {
    constructor(start: Position, end: Position)

    fun getStart(): Position
    fun setStart(start: Position)
    fun getEnd(): Position
    fun setEnd(end: Position)
}

expect class TextEdit() {
    constructor(range: Range, newText: String)

    fun getRange(): Range
    fun setRange(range: Range)
    fun getNewText(): String
    fun setNewText(newText: String)
}

/**
 * The other arm of the `textEdit` of a [CompletionItem]. This module declares it because LSP4J types that property as
 * `Either<TextEdit, InsertReplaceEdit>`, and an expect member has the signature of its actual. It has no members, since
 * a completion item of this module holds only a [TextEdit] there.
 */
expect class InsertReplaceEdit

expect class Location() {
    constructor(uri: String, range: Range)

    fun getUri(): String
    fun setUri(uri: String)
    fun getRange(): Range
    fun setRange(range: Range)
}

expect class MarkupContent() {
    constructor(kind: String, value: String)

    fun getKind(): String
    fun setKind(kind: String)
    fun getValue(): String
    fun setValue(value: String)
}

/** A hover, with only the constructor that common code calls, and no member, since common code reads no hover. */
expect class Hover(contents: MarkupContent, range: Range)

/** A command that the client runs after it applies a completion item ([xdl.lsp.ClientCommands]). */
expect class Command() {
    constructor(title: String, command: String)

    fun getTitle(): String
    fun setTitle(title: String)
    fun getCommand(): String
    fun setCommand(command: String)
}

expect class CompletionItemLabelDetails() {
    fun getDetail(): String?
    fun setDetail(detail: String?)
    fun getDescription(): String?
    fun setDescription(description: String?)
}

expect class CompletionItem() {
    constructor(label: String)

    fun getLabel(): String
    fun setLabel(label: String)
    fun getKind(): CompletionItemKind?
    fun setKind(kind: CompletionItemKind?)
    fun getDetail(): String?
    fun setDetail(detail: String?)
    fun getLabelDetails(): CompletionItemLabelDetails?
    fun setLabelDetails(labelDetails: CompletionItemLabelDetails?)
    fun getInsertText(): String?
    fun setInsertText(insertText: String?)
    fun getInsertTextFormat(): InsertTextFormat?
    fun setInsertTextFormat(insertTextFormat: InsertTextFormat?)
    fun getTextEdit(): Either<TextEdit, InsertReplaceEdit>?
    fun setTextEdit(textEdit: Either<TextEdit, InsertReplaceEdit>?)
    fun getFilterText(): String?
    fun setFilterText(filterText: String?)
    fun getSortText(): String?
    fun setSortText(sortText: String?)
    fun getAdditionalTextEdits(): List<TextEdit>?
    fun setAdditionalTextEdits(additionalTextEdits: List<TextEdit>?)
    fun getDocumentation(): Either<String, MarkupContent>?
    fun setDocumentation(documentation: Either<String, MarkupContent>?)
    fun getCommand(): Command?
    fun setCommand(command: Command?)
}

expect class Either<L, R> {
    fun getLeft(): L
    fun getRight(): R
    fun isLeft(): Boolean
    fun isRight(): Boolean
}

expect fun <L, R> eitherForLeft(value: L): Either<L, R>

expect fun <L, R> eitherForRight(value: R): Either<L, R>

/**
 * The values of the `kind` of a [MarkupContent].
 *
 * Deliberate: a common object, and not an expect class, since LSP4J's `MarkupKind` holds only string constants.
 */
object MarkupKind {
    const val PLAINTEXT: String = "plaintext"
    const val MARKDOWN: String = "markdown"
}
// endregion

// region Property syntax over the accessor functions
var Position.line: Int
    get() = getLine()
    set(value) = setLine(value)
var Position.character: Int
    get() = getCharacter()
    set(value) = setCharacter(value)

var Range.start: Position
    get() = getStart()
    set(value) = setStart(value)
var Range.end: Position
    get() = getEnd()
    set(value) = setEnd(value)

var TextEdit.range: Range
    get() = getRange()
    set(value) = setRange(value)
var TextEdit.newText: String
    get() = getNewText()
    set(value) = setNewText(value)

var Location.uri: String
    get() = getUri()
    set(value) = setUri(value)
var Location.range: Range
    get() = getRange()
    set(value) = setRange(value)

var MarkupContent.kind: String
    get() = getKind()
    set(value) = setKind(value)
var MarkupContent.value: String
    get() = getValue()
    set(value) = setValue(value)

var CompletionItemLabelDetails.detail: String?
    get() = getDetail()
    set(value) = setDetail(value)
var CompletionItemLabelDetails.description: String?
    get() = getDescription()
    set(value) = setDescription(value)

var CompletionItem.label: String
    get() = getLabel()
    set(value) = setLabel(value)
var CompletionItem.kind: CompletionItemKind?
    get() = getKind()
    set(value) = setKind(value)
var CompletionItem.detail: String?
    get() = getDetail()
    set(value) = setDetail(value)
var CompletionItem.labelDetails: CompletionItemLabelDetails?
    get() = getLabelDetails()
    set(value) = setLabelDetails(value)
var CompletionItem.insertText: String?
    get() = getInsertText()
    set(value) = setInsertText(value)
var CompletionItem.insertTextFormat: InsertTextFormat?
    get() = getInsertTextFormat()
    set(value) = setInsertTextFormat(value)
var CompletionItem.textEdit: Either<TextEdit, InsertReplaceEdit>?
    get() = getTextEdit()
    set(value) = setTextEdit(value)
var CompletionItem.filterText: String?
    get() = getFilterText()
    set(value) = setFilterText(value)
var CompletionItem.sortText: String?
    get() = getSortText()
    set(value) = setSortText(value)
var CompletionItem.additionalTextEdits: List<TextEdit>?
    get() = getAdditionalTextEdits()
    set(value) = setAdditionalTextEdits(value)
var CompletionItem.documentation: Either<String, MarkupContent>?
    get() = getDocumentation()
    set(value) = setDocumentation(value)
var CompletionItem.command: Command?
    get() = getCommand()
    set(value) = setCommand(value)

var Command.title: String
    get() = getTitle()
    set(value) = setTitle(value)
// Deliberate: the id is `commandId`, not `command`, which already names the `Command` of `CompletionItem.command`
// above. `command` would compile here too, since the receivers differ.
var Command.commandId: String
    get() = getCommand()
    set(value) = setCommand(value)

val <L, R> Either<L, R>.left: L get() = getLeft()
val <L, R> Either<L, R>.right: R get() = getRight()
// endregion
