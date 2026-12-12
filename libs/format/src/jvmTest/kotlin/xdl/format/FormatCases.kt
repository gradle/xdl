package xdl.format

import org.yaml.snakeyaml.Yaml
import java.io.InputStreamReader

/** A format scenario of a file of one language. */
internal data class FormatCase(val name: String, val input: String, val expected: String)

/** The scenarios of the YAML resource [resource], a list under `cases`. */
internal fun loadCases(resource: String): List<FormatCase> = loadCaseMaps(resource).map { m ->
    FormatCase(
        name = m["name"] as String,
        input = m["input"] as String,
        expected = m["output"] as String,
    )
}

/** A format scenario of a file of both languages. */
internal data class LanguageCase(
    val name: String,
    val language: Formatter.Language,
    val input: String,
    val expected: String,
)

internal fun loadLanguageCases(resource: String): List<LanguageCase> = loadCaseMaps(resource).map { m ->
    val lang = when (val s = m["lang"] as String) {
        "xdls" -> Formatter.Language.Xdls
        "xdl" -> Formatter.Language.Xdl
        else -> error("unknown lang: $s")
    }
    LanguageCase(
        name = m["name"] as String,
        language = lang,
        input = m["input"] as String,
        expected = m["output"] as String,
    )
}

private fun loadCaseMaps(resource: String): List<Map<String, Any?>> {
    val stream = checkNotNull(FormatCase::class.java.getResourceAsStream(resource)) {
        "missing resource: $resource"
    }
    val root = stream.use { Yaml().load<Map<String, Any?>>(InputStreamReader(it)) }
    // SnakeYAML gives the value under `cases` untyped. Each scenario file holds a list of maps there.
    @Suppress("UNCHECKED_CAST")
    val raw = root["cases"] as List<Map<String, Any?>>
    return raw
}
