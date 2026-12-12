package xdl.lsp.protocol

// The actuals of the protocol types on JS, Kotlin classes that implement the members of their expects. The file comment
// of `lsp/xdl-lsp-core/src/commonMain/kotlin/xdl/lsp/protocol/Protocol.kt` says why the members are accessor functions.

actual enum class CompletionItemKind {
    Text, Method, Function, Constructor, Field, Variable, Class, Interface, Module,
    Property, Unit, Value, Enum, Keyword, Snippet, Color, File, Reference, Folder,
    EnumMember, Constant, Struct, Event, Operator, TypeParameter,
}

actual enum class InsertTextFormat { PlainText, Snippet }

actual enum class SymbolKind {
    File, Module, Namespace, Package, Class, Method, Property, Field, Constructor, Enum,
    Interface, Function, Variable, Constant, String, Number, Boolean, Array, Object, Key,
    Null, EnumMember, Struct, Event, Operator, TypeParameter,
}

actual class Position actual constructor() {
    private var lineValue = 0
    private var characterValue = 0

    actual constructor(line: Int, character: Int) : this() {
        lineValue = line
        characterValue = character
    }

    actual fun getLine(): Int = lineValue
    actual fun setLine(line: Int) { lineValue = line }
    actual fun getCharacter(): Int = characterValue
    actual fun setCharacter(character: Int) { characterValue = character }
}

actual class Range actual constructor() {
    private var startValue = Position()
    private var endValue = Position()

    actual constructor(start: Position, end: Position) : this() {
        startValue = start
        endValue = end
    }

    actual fun getStart(): Position = startValue
    actual fun setStart(start: Position) { startValue = start }
    actual fun getEnd(): Position = endValue
    actual fun setEnd(end: Position) { endValue = end }
}

actual class TextEdit actual constructor() {
    private var rangeValue = Range()
    private var newTextValue = ""

    actual constructor(range: Range, newText: String) : this() {
        rangeValue = range
        newTextValue = newText
    }

    actual fun getRange(): Range = rangeValue
    actual fun setRange(range: Range) { rangeValue = range }
    actual fun getNewText(): String = newTextValue
    actual fun setNewText(newText: String) { newTextValue = newText }
}

actual class InsertReplaceEdit

actual class Location actual constructor() {
    private var uriValue = ""
    private var rangeValue = Range()

    actual constructor(uri: String, range: Range) : this() {
        uriValue = uri
        rangeValue = range
    }

    actual fun getUri(): String = uriValue
    actual fun setUri(uri: String) { uriValue = uri }
    actual fun getRange(): Range = rangeValue
    actual fun setRange(range: Range) { rangeValue = range }
}

actual class MarkupContent actual constructor() {
    private var kindValue = ""
    private var valueValue = ""

    actual constructor(kind: String, value: String) : this() {
        kindValue = kind
        valueValue = value
    }

    actual fun getKind(): String = kindValue
    actual fun setKind(kind: String) { kindValue = kind }
    actual fun getValue(): String = valueValue
    actual fun setValue(value: String) { valueValue = value }
}

actual class Hover actual constructor(contents: MarkupContent, range: Range) {
    val contents: MarkupContent = contents
    val range: Range = range
}

actual class Command actual constructor() {
    private var titleValue = ""
    private var commandValue = ""

    actual constructor(title: String, command: String) : this() {
        titleValue = title
        commandValue = command
    }

    actual fun getTitle(): String = titleValue
    actual fun setTitle(title: String) { titleValue = title }
    actual fun getCommand(): String = commandValue
    actual fun setCommand(command: String) { commandValue = command }
}

actual class CompletionItemLabelDetails actual constructor() {
    private var detailValue: String? = null
    private var descriptionValue: String? = null

    actual fun getDetail(): String? = detailValue
    actual fun setDetail(detail: String?) { detailValue = detail }
    actual fun getDescription(): String? = descriptionValue
    actual fun setDescription(description: String?) { descriptionValue = description }
}

actual class CompletionItem actual constructor() {
    private var labelValue = ""
    private var kindValue: CompletionItemKind? = null
    private var detailValue: String? = null
    private var labelDetailsValue: CompletionItemLabelDetails? = null
    private var insertTextValue: String? = null
    private var insertTextFormatValue: InsertTextFormat? = null
    private var textEditValue: Either<TextEdit, InsertReplaceEdit>? = null
    private var filterTextValue: String? = null
    private var sortTextValue: String? = null
    private var additionalTextEditsValue: List<TextEdit>? = null
    private var documentationValue: Either<String, MarkupContent>? = null
    private var commandValue: Command? = null

    actual constructor(label: String) : this() {
        labelValue = label
    }

    actual fun getLabel(): String = labelValue
    actual fun setLabel(label: String) { labelValue = label }
    actual fun getKind(): CompletionItemKind? = kindValue
    actual fun setKind(kind: CompletionItemKind?) { kindValue = kind }
    actual fun getDetail(): String? = detailValue
    actual fun setDetail(detail: String?) { detailValue = detail }
    actual fun getLabelDetails(): CompletionItemLabelDetails? = labelDetailsValue
    actual fun setLabelDetails(labelDetails: CompletionItemLabelDetails?) { labelDetailsValue = labelDetails }
    actual fun getInsertText(): String? = insertTextValue
    actual fun setInsertText(insertText: String?) { insertTextValue = insertText }
    actual fun getInsertTextFormat(): InsertTextFormat? = insertTextFormatValue
    actual fun setInsertTextFormat(insertTextFormat: InsertTextFormat?) { insertTextFormatValue = insertTextFormat }
    actual fun getTextEdit(): Either<TextEdit, InsertReplaceEdit>? = textEditValue
    actual fun setTextEdit(textEdit: Either<TextEdit, InsertReplaceEdit>?) { textEditValue = textEdit }
    actual fun getFilterText(): String? = filterTextValue
    actual fun setFilterText(filterText: String?) { filterTextValue = filterText }
    actual fun getSortText(): String? = sortTextValue
    actual fun setSortText(sortText: String?) { sortTextValue = sortText }
    actual fun getAdditionalTextEdits(): List<TextEdit>? = additionalTextEditsValue
    actual fun setAdditionalTextEdits(additionalTextEdits: List<TextEdit>?) { additionalTextEditsValue = additionalTextEdits }
    actual fun getDocumentation(): Either<String, MarkupContent>? = documentationValue
    actual fun setDocumentation(documentation: Either<String, MarkupContent>?) { documentationValue = documentation }
    actual fun getCommand(): Command? = commandValue
    actual fun setCommand(command: Command?) { commandValue = command }
}

actual class Either<L, R> private constructor(
    private val l: L?,
    private val r: R?,
) {
    // `l` holds the `L` of a left, or null on a right, where this getter returns null as LSP4J's `getLeft` does.
    @Suppress("UNCHECKED_CAST")
    actual fun getLeft(): L = l as L

    // `r` holds the `R` of a right, or null on a left, where this getter returns null as LSP4J's `getRight` does.
    @Suppress("UNCHECKED_CAST")
    actual fun getRight(): R = r as R

    actual fun isLeft(): Boolean = l != null
    actual fun isRight(): Boolean = r != null

    companion object {
        fun <L, R> forLeft(value: L): Either<L, R> = Either(value, null)
        fun <L, R> forRight(value: R): Either<L, R> = Either(null, value)
    }
}

actual fun <L, R> eitherForLeft(value: L): Either<L, R> = Either.forLeft(value)

actual fun <L, R> eitherForRight(value: R): Either<L, R> = Either.forRight(value)
