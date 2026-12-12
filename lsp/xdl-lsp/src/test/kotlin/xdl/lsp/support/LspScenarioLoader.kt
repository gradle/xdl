package xdl.lsp.support

import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.representer.Representer
import xdl.lsp.InlayHintProvider
import java.io.InputStream

/**
 * The loader of the golden scenarios of the language server, the YAML files under `lsp-scenarios/`. A file holds its
 * cases in a list under `cases:`. The loader reads each case into an [LspScenario], whose properties but
 * [LspScenario.file] are the keys of a case.
 */
internal object LspScenarioLoader {

    fun loadAll(): List<LspScenario> {
        val resourceRoot = "/lsp-scenarios/"
        val files = listResourceFiles(resourceRoot)
        require(files.isNotEmpty()) { "No LSP scenario files found under $resourceRoot" }
        return files.flatMap { fileName ->
            val stream = LspScenarioLoader::class.java.getResourceAsStream("$resourceRoot$fileName")
                ?: error("scenario file $fileName not found")
            stream.use { loadFile(fileName, it) }
        }
    }

    private fun listResourceFiles(resourceRoot: String): List<String> {
        val url = LspScenarioLoader::class.java.getResource(resourceRoot)
            ?: error("scenarios directory not found at $resourceRoot")
        return when (url.protocol) {
            "file" -> java.io.File(url.toURI()).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".yaml") }
                ?.map { it.name }
                ?.sorted()
                .orEmpty()
            "jar" -> {
                val prefix = resourceRoot.removePrefix("/").removeSuffix("/") + "/"
                val jarConn = url.openConnection() as java.net.JarURLConnection
                jarConn.jarFile.use { jar ->
                    jar.entries().asSequence()
                        .map { it.name }
                        .filter { it.startsWith(prefix) && it.endsWith(".yaml") && !it.removePrefix(prefix).contains('/') }
                        .map { it.removePrefix(prefix) }
                        .sorted()
                        .toList()
                }
            }
            else -> error("Unsupported scenarios URL protocol: ${url.protocol}")
        }
    }

    fun loadFile(fileName: String, input: InputStream): List<LspScenario> {
        val options = LoaderOptions().apply { isAllowDuplicateKeys = false }
        val yaml = Yaml(SafeConstructor(options), Representer(DumperOptions()), DumperOptions(), options)
        val raw = yaml.load<Any?>(input) ?: return emptyList()
        require(raw is Map<*, *>) { "$fileName: top-level must be a YAML map" }

        val rawCases = raw["cases"] ?: return emptyList()
        require(rawCases is List<*>) { "$fileName: 'cases' must be a list" }

        val scenarios = rawCases.mapIndexed { idx, entry ->
            require(entry is Map<*, *>) { "$fileName: cases[$idx] must be a map" }
            val name = entry["name"] as? String
                ?: error("$fileName: cases[$idx]: missing 'name' string")
            val rawDocs = parseDocs(fileName, name, entry["docs"])
            val (docs, sentinelCursor) = extractCursorSentinel(rawDocs, fileName, name)
            val explicitCursor = parseExplicitCursor(fileName, name, entry["cursor"])
            require(sentinelCursor == null || explicitCursor == null) {
                "$fileName: scenario '$name': cannot use both <CURSOR> sentinel and explicit cursor field"
            }
            val cursor = sentinelCursor ?: explicitCursor

            val expectedDiagnostics =
                parseExpectedDiagnostics(fileName, name, entry["expectedDiagnostics"])
            val expectedCompletions =
                parseExpectedCompletions(fileName, name, entry["expectedCompletions"])
            val expectedHover =
                parseExpectedHover(fileName, name, entry, hadKey = entry.containsKey("expectedHover"))
            val expectedDefinition =
                parseExpectedDefinition(fileName, name, entry, hadKey = entry.containsKey("expectedDefinition"))
            val expectedSemanticTokens =
                parseExpectedSemanticTokens(fileName, name, entry["expectedSemanticTokens"])
            val inlayHints =
                parseInlayHints(fileName, name, entry["inlayHints"])
            val defaults = entry["defaults"] as? String

            LspScenario(
                file = fileName,
                name = name,
                docs = docs,
                expectedDiagnostics = expectedDiagnostics,
                cursor = cursor,
                expectedCompletions = expectedCompletions,
                expectedHover = expectedHover,
                expectedDefinition = expectedDefinition,
                expectedSemanticTokens = expectedSemanticTokens,
                inlayHints = inlayHints,
                defaults = defaults,
            )
        }

        val duplicates = scenarios.groupBy { it.name }.filterValues { it.size > 1 }.keys
        require(duplicates.isEmpty()) { "$fileName: duplicate scenario names: $duplicates" }
        return scenarios
    }

    /** [rawDocs] with the `<CURSOR>` mark removed from its text, and the position of the mark or null. */
    private fun extractCursorSentinel(
        rawDocs: List<LspDoc>,
        fileName: String,
        scenario: String,
    ): Pair<List<LspDoc>, ScenarioCursor?> {
        var found: ScenarioCursor? = null
        val cleaned = rawDocs.map { doc ->
            val idx = doc.text.indexOf(CURSOR_SENTINEL)
            if (idx < 0) return@map doc
            require(found == null) {
                "$fileName: scenario '$scenario': multiple <CURSOR> sentinels found"
            }
            val before = doc.text.substring(0, idx)
            val after = doc.text.substring(idx + CURSOR_SENTINEL.length)
            val cleanedText = before + after
            val (line, character) = offsetToLineChar(before)
            found = ScenarioCursor(doc.uri, Position(line, character))
            LspDoc(doc.uri, cleanedText)
        }
        return cleaned to found
    }

    private fun parseExplicitCursor(
        fileName: String,
        scenario: String,
        raw: Any?,
    ): ScenarioCursor? {
        if (raw == null) return null
        require(raw is Map<*, *>) {
            "$fileName: scenario '$scenario': 'cursor' must be a map { uri, line, character }"
        }
        val uri = raw["uri"] as? String
            ?: error("$fileName: scenario '$scenario': cursor: missing 'uri' string")
        val line = (raw["line"] as? Int)
            ?: error("$fileName: scenario '$scenario': cursor: missing 'line' integer")
        val character = (raw["character"] as? Int)
            ?: error("$fileName: scenario '$scenario': cursor: missing 'character' integer")
        return ScenarioCursor(uri, Position(line, character))
    }

    private fun parseExpectedCompletions(
        fileName: String,
        scenario: String,
        raw: Any?,
    ): List<ExpectedCompletion>? {
        if (raw == null) return null
        require(raw is List<*>) {
            "$fileName: scenario '$scenario': 'expectedCompletions' must be a list"
        }
        return raw.mapIndexed { idx, item ->
            require(item is Map<*, *>) {
                "$fileName: scenario '$scenario': expectedCompletions[$idx] must be a map"
            }
            val label = item["label"] as? String
                ?: error("$fileName: scenario '$scenario': expectedCompletions[$idx]: missing 'label'")
            val kindStr = item["kind"] as? String
                ?: error("$fileName: scenario '$scenario': expectedCompletions[$idx]: missing 'kind'")
            val kind = parseCompletionKind(fileName, scenario, idx, kindStr)
            val detail = item["detail"] as? String
            val insertText = item["insertText"] as? String
            val insertTextFormat = (item["insertTextFormat"] as? String)
                ?.let { parseInsertTextFormat(fileName, scenario, idx, it) }
            val documentation = item["documentation"] as? String
            val noDocumentation = item["noDocumentation"] as? Boolean ?: false
            require(!(noDocumentation && documentation != null)) {
                "$fileName: scenario '$scenario': expectedCompletions[$idx]: " +
                    "'noDocumentation' and 'documentation' are mutually exclusive"
            }
            val sortText = item["sortText"] as? String
            val labelDetails = item["labelDetails"] as? Map<*, *>
            val labelDetailsDetail = labelDetails?.get("detail") as? String
            val labelDetailsDescription = labelDetails?.get("description") as? String
            val importEdit = item["importEdit"] as? String
            val noImport = item["noImport"] as? Boolean ?: false
            val command = item["command"] as? String
            val noCommand = item["noCommand"] as? Boolean ?: false
            require(!(noCommand && command != null)) {
                "$fileName: scenario '$scenario': expectedCompletions[$idx]: " +
                    "'noCommand' and 'command' are mutually exclusive"
            }
            ExpectedCompletion(
                label, kind, detail, insertText, insertTextFormat, documentation, noDocumentation,
                sortText, labelDetailsDetail, labelDetailsDescription, importEdit, noImport,
                command, noCommand,
            )
        }
    }

    private fun parseInsertTextFormat(
        fileName: String,
        scenario: String,
        idx: Int,
        s: String,
    ): org.eclipse.lsp4j.InsertTextFormat = when (s) {
        "PlainText" -> org.eclipse.lsp4j.InsertTextFormat.PlainText
        "Snippet" -> org.eclipse.lsp4j.InsertTextFormat.Snippet
        else -> error("$fileName: scenario '$scenario': expectedCompletions[$idx]: unknown insertTextFormat '$s'")
    }

    private fun parseExpectedHover(
        fileName: String,
        scenario: String,
        entry: Map<*, *>,
        hadKey: Boolean,
    ): ExpectedHover? {
        if (!hadKey) return null
        val raw = entry["expectedHover"]
        if (raw == null) return ExpectedHover.None
        require(raw is Map<*, *>) {
            "$fileName: scenario '$scenario': 'expectedHover' must be a map { contents, range } or null"
        }
        val contents = raw["contents"] as? String
            ?: error("$fileName: scenario '$scenario': expectedHover: missing 'contents' string")
        val rangeRaw = raw["range"] as? List<*>
            ?: error("$fileName: scenario '$scenario': expectedHover: missing 'range' list")
        require(rangeRaw.size == 4) {
            "$fileName: scenario '$scenario': expectedHover.range must be a 4-element list"
        }
        val range = rangeRaw.map {
            (it as? Int) ?: error(
                "$fileName: scenario '$scenario': expectedHover.range elements must be integers"
            )
        }
        return ExpectedHover.Some(contents, range)
    }

    private fun parseExpectedDefinition(
        fileName: String,
        scenario: String,
        entry: Map<*, *>,
        hadKey: Boolean,
    ): ExpectedDefinition? {
        if (!hadKey) return null
        val raw = entry["expectedDefinition"]
        if (raw == null) return ExpectedDefinition.None
        require(raw is Map<*, *>) {
            "$fileName: scenario '$scenario': 'expectedDefinition' must be a map { uri, range } or null"
        }
        val uri = raw["uri"] as? String
            ?: error("$fileName: scenario '$scenario': expectedDefinition: missing 'uri' string")
        val rangeRaw = raw["range"] as? List<*>
            ?: error("$fileName: scenario '$scenario': expectedDefinition: missing 'range' list")
        require(rangeRaw.size == 4) {
            "$fileName: scenario '$scenario': expectedDefinition.range must be a 4-element list"
        }
        val range = rangeRaw.map {
            (it as? Int) ?: error(
                "$fileName: scenario '$scenario': expectedDefinition.range elements must be integers"
            )
        }
        return ExpectedDefinition.Some(uri, range)
    }

    private fun parseExpectedSemanticTokens(
        fileName: String,
        scenario: String,
        raw: Any?,
    ): List<ExpectedSemanticToken>? {
        if (raw == null) return null
        require(raw is List<*>) {
            "$fileName: scenario '$scenario': 'expectedSemanticTokens' must be a list"
        }
        return raw.mapIndexed { idx, item ->
            require(item is Map<*, *>) {
                "$fileName: scenario '$scenario': expectedSemanticTokens[$idx] must be a map"
            }
            val line = (item["line"] as? Int)
                ?: error("$fileName: scenario '$scenario': expectedSemanticTokens[$idx]: missing 'line' int")
            val character = (item["character"] as? Int)
                ?: error("$fileName: scenario '$scenario': expectedSemanticTokens[$idx]: missing 'character' int")
            val length = (item["length"] as? Int)
                ?: error("$fileName: scenario '$scenario': expectedSemanticTokens[$idx]: missing 'length' int")
            val type = item["type"] as? String
                ?: error("$fileName: scenario '$scenario': expectedSemanticTokens[$idx]: missing 'type' string")
            val rawMods = item["modifiers"]
            val modifiers: List<String> = when (rawMods) {
                null -> emptyList()
                is List<*> -> rawMods.map { it as? String ?: error("$fileName: scenario '$scenario': expectedSemanticTokens[$idx]: modifiers must be strings") }
                else -> error("$fileName: scenario '$scenario': expectedSemanticTokens[$idx]: 'modifiers' must be a list of strings")
            }
            ExpectedSemanticToken(line, character, length, type, modifiers)
        }
    }

    private fun parseInlayHints(
        fileName: String,
        scenario: String,
        raw: Any?,
    ): ExpectedInlayHints? {
        if (raw == null) return null
        require(raw is Map<*, *>) {
            "$fileName: scenario '$scenario': 'inlayHints' must be a map"
        }
        val rawClasses = raw["classes"]
        require(rawClasses is List<*>) {
            "$fileName: scenario '$scenario': 'inlayHints.classes' must be a list of strings"
        }
        val classes = rawClasses.mapIndexed { idx, c ->
            val s = c as? String
                ?: error("$fileName: scenario '$scenario': inlayHints.classes[$idx] must be a string")
            InlayHintProvider.Class.fromKey(s)
                ?: error("$fileName: scenario '$scenario': inlayHints.classes[$idx]: unknown class '$s'")
        }.toSet()
        val rawExpected = raw["expected"]
        require(rawExpected is List<*>) {
            "$fileName: scenario '$scenario': 'inlayHints.expected' must be a list"
        }
        val expected = rawExpected.mapIndexed { idx, item ->
            require(item is Map<*, *>) {
                "$fileName: scenario '$scenario': inlayHints.expected[$idx] must be a map"
            }
            val uri = item["uri"] as? String
                ?: error("$fileName: scenario '$scenario': inlayHints.expected[$idx]: missing 'uri' string")
            val line = item["line"] as? Int
                ?: error("$fileName: scenario '$scenario': inlayHints.expected[$idx]: missing 'line' int")
            val character = item["character"] as? Int
                ?: error("$fileName: scenario '$scenario': inlayHints.expected[$idx]: missing 'character' int")
            val label = item["label"] as? String
                ?: error("$fileName: scenario '$scenario': inlayHints.expected[$idx]: missing 'label' string")
            val kind = (item["kind"] as? String)?.let { k ->
                when (k) {
                    "Type" -> org.eclipse.lsp4j.InlayHintKind.Type
                    "Parameter" -> org.eclipse.lsp4j.InlayHintKind.Parameter
                    else -> error("$fileName: scenario '$scenario': inlayHints.expected[$idx]: unknown kind '$k'")
                }
            }
            ExpectedInlayHint(uri, line, character, label, kind)
        }
        return ExpectedInlayHints(classes, expected)
    }

    private fun parseCompletionKind(
        fileName: String,
        scenario: String,
        idx: Int,
        s: String,
    ): org.eclipse.lsp4j.CompletionItemKind = when (s) {
        "Property" -> org.eclipse.lsp4j.CompletionItemKind.Property
        "Module" -> org.eclipse.lsp4j.CompletionItemKind.Module
        "Field" -> org.eclipse.lsp4j.CompletionItemKind.Field
        "Snippet" -> org.eclipse.lsp4j.CompletionItemKind.Snippet
        "Value" -> org.eclipse.lsp4j.CompletionItemKind.Value
        "Class" -> org.eclipse.lsp4j.CompletionItemKind.Class
        "Struct" -> org.eclipse.lsp4j.CompletionItemKind.Struct
        "Enum" -> org.eclipse.lsp4j.CompletionItemKind.Enum
        "Interface" -> org.eclipse.lsp4j.CompletionItemKind.Interface
        else -> error("$fileName: scenario '$scenario': expectedCompletions[$idx]: unknown kind '$s'")
    }

    private fun offsetToLineChar(prefix: String): Pair<Int, Int> {
        var line = 0
        var lastNl = -1
        for (i in prefix.indices) {
            if (prefix[i] == '\n') {
                line++
                lastNl = i
            }
        }
        val character = prefix.length - lastNl - 1
        return line to character
    }

    private const val CURSOR_SENTINEL = "<CURSOR>"

    private fun parseDocs(fileName: String, scenario: String, raw: Any?): List<LspDoc> {
        require(raw is List<*>) { "$fileName: scenario '$scenario': 'docs' must be a list" }
        return raw.mapIndexed { idx, entry ->
            require(entry is Map<*, *>) {
                "$fileName: scenario '$scenario': docs[$idx] must be a map"
            }
            val uri = entry["uri"] as? String
                ?: error("$fileName: scenario '$scenario': docs[$idx]: missing 'uri' string")
            val text = entry["text"] as? String
                ?: error("$fileName: scenario '$scenario': docs[$idx]: missing 'text' string")
            LspDoc(uri, text)
        }
    }

    private fun parseExpectedDiagnostics(
        fileName: String,
        scenario: String,
        raw: Any?,
    ): Map<String, List<Diagnostic>> {
        if (raw == null) return emptyMap()
        require(raw is Map<*, *>) {
            "$fileName: scenario '$scenario': 'expectedDiagnostics' must be a map"
        }
        return raw.entries.associate { (k, v) ->
            require(k is String) {
                "$fileName: scenario '$scenario': expectedDiagnostics keys must be strings"
            }
            require(v is List<*>) {
                "$fileName: scenario '$scenario': expectedDiagnostics['$k'] must be a list"
            }
            k to v.mapIndexed { idx, item ->
                require(item is Map<*, *>) {
                    "$fileName: scenario '$scenario': expectedDiagnostics['$k'][$idx] must be a map"
                }
                parseDiagnostic(fileName, scenario, "expectedDiagnostics['$k'][$idx]", item)
            }
        }
    }

    private fun parseDiagnostic(
        fileName: String,
        scenario: String,
        location: String,
        raw: Map<*, *>,
    ): Diagnostic {
        val range = parseRange(fileName, scenario, location, raw["range"])
        val severityStr = raw["severity"] as? String
            ?: error("$fileName: scenario '$scenario': $location: missing 'severity' string")
        val severity = parseSeverity(fileName, scenario, location, severityStr)
        val source = raw["source"] as? String
            ?: error("$fileName: scenario '$scenario': $location: missing 'source' string")
        val message = raw["message"] as? String
            ?: error("$fileName: scenario '$scenario': $location: missing 'message' string")
        return Diagnostic(range, message, severity, source)
    }

    private fun parseRange(fileName: String, scenario: String, location: String, raw: Any?): Range {
        require(raw is List<*> && raw.size == 4) {
            "$fileName: scenario '$scenario': $location: 'range' must be a 4-element list [startLine, startChar, endLine, endChar]"
        }
        val ints = raw.map {
            (it as? Int) ?: error(
                "$fileName: scenario '$scenario': $location: range elements must be integers"
            )
        }
        return Range(Position(ints[0], ints[1]), Position(ints[2], ints[3]))
    }

    private fun parseSeverity(
        fileName: String,
        scenario: String,
        location: String,
        s: String,
    ): DiagnosticSeverity = when (s) {
        "Error" -> DiagnosticSeverity.Error
        "Warning" -> DiagnosticSeverity.Warning
        "Information" -> DiagnosticSeverity.Information
        "Hint" -> DiagnosticSeverity.Hint
        else -> error("$fileName: scenario '$scenario': $location: unknown severity '$s'")
    }
}
