package xdl.playground

// The surface tokens of a schema and of a configuration (`lexTokens` of `:xdl-schema` and of `:xdl-data`), as JSON.

import xdl.json.Json
import xdl.text.TextToken

fun tokenizeSchemaToJson(source: String): String = renderTokens(xdl.schema.lexTokens(source))

fun tokenizeConfigToJson(source: String): String = renderTokens(xdl.data.lexTokens(source))

private fun renderTokens(tokens: List<TextToken>): String =
    Json.Obj(
        listOf(
            "tokens" to Json.Arr(
                tokens.map { t ->
                    Json.Obj(
                        listOf(
                            "kind" to Json.Str(t.kind.name),
                            "start" to Json.Num(t.loc.toLong()),
                            "end" to Json.Num((t.loc + t.length).toLong()),
                        ),
                    )
                },
            ),
        ),
    ).render()
