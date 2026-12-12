// The annotation `@JsExport`, on each function of the file, requires the opt-in `ExperimentalJsExport`.
@file:OptIn(ExperimentalJsExport::class)

package xdl.playground

// The JS API of the bundle, the functions that it exports under the names of their `@JsName`.

@JsExport
@JsName("validate")
fun validateJs(schemaSource: String, configSource: String): String =
    validateToJson(schemaSource, configSource)

@JsExport
@JsName("completeSchema")
fun completeSchemaJs(schemaSource: String, cursor: Int): String =
    completeSchemaToJson(schemaSource, cursor)

@JsExport
@JsName("completeConfig")
fun completeConfigJs(schemaSource: String, configSource: String, cursor: Int): String =
    completeConfigToJson(schemaSource, configSource, cursor)

@JsExport
@JsName("tokenizeSchema")
fun tokenizeSchemaJs(schemaSource: String): String = tokenizeSchemaToJson(schemaSource)

@JsExport
@JsName("tokenizeConfig")
fun tokenizeConfigJs(configSource: String): String = tokenizeConfigToJson(configSource)

@JsExport
@JsName("semanticSchema")
fun semanticSchemaJs(schemaSource: String): String = semanticSchemaToJson(schemaSource)

@JsExport
@JsName("semanticConfig")
fun semanticConfigJs(configSource: String): String = semanticConfigToJson(configSource)

@JsExport
@JsName("formatSchema")
fun formatSchemaJs(schemaSource: String): String = formatSchemaText(schemaSource)

@JsExport
@JsName("formatConfig")
fun formatConfigJs(configSource: String): String = formatConfigText(configSource)

@JsExport
@JsName("editorModel")
fun editorModelJs(schemaSource: String, configSource: String): String =
    editorModelToJson(schemaSource, configSource)

@JsExport
@JsName("planEdit")
fun planEditJs(schemaSource: String, configSource: String, opJson: String): String =
    planEditToJson(schemaSource, configSource, opJson)

@JsExport
@JsName("registryCacheStats")
fun registryCacheStatsJs(): String = registryCacheStatsJson()

@JsExport
@JsName("resetSession")
fun resetSessionJs() { resetSession() }
