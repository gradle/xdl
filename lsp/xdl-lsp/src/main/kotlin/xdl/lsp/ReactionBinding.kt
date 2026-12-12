package xdl.lsp

import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.data.ParseResult
import xdl.data.ast.ConfigFile
import xdl.data.ast.ListValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.eval.ResolvedRoot
import xdl.eval.SchemaRegistry
import xdl.lsp.internal.Uris
import xdl.text.SourceMap
import java.nio.file.Files
import java.nio.file.Path

/**
 * The binding of a reaction to a plugin, for the "Add Reaction" action ([AddReactionAction]). A reaction is bound by
 * its `ClassRef` symbol, such as `:a.b.FooReaction`, in the `reactions` list of a plugin descriptor
 * `src/main/xdl/<plugin-id>.xdl`. That list is the `reactions: [ReactionClassRef]?` property of the bootstrap
 * `PluginDescriptor` root, from which codegen writes the `@BindReaction` annotations of the plugin's carrier
 * (`platforms/dsl/docs/xdl/gradle-scripting-language.md` §9.3c).
 *
 * It also holds the names of a descriptor's shape (region "Descriptor vocabulary").
 */
internal object ReactionBinding {

    /** A parsed plugin descriptor. */
    data class Descriptor(
        val uri: String,
        val pluginId: String,
        val content: String,
        val sourceMap: SourceMap,
        val plugin: NamedBlock,
        /** The version of the open buffer that [content] was read from, or null. */
        val version: Int? = null,
    )

    /** The open buffer of a descriptor, with the URI under which the client opened it. */
    data class OpenBuffer(val uri: String, val text: String, val version: Int)

    /** The simple name of the reaction class of the declaration [typeName], such as `FooReaction`. */
    fun reactionClassName(typeName: String): String = "${typeName}Reaction"

    /** The `ClassRef` symbol of the reaction class of [typeName] in [packageParts], such as `:a.b.FooReaction`. */
    fun classRefFor(packageParts: List<String>, typeName: String): String =
        ":" + (packageParts + reactionClassName(typeName)).joinToString(".")

    // region Descriptor vocabulary
    // The names of a descriptor's shape, for every reader of a descriptor in this module.

    /** The block name of the bootstrap `PluginDescriptor` root. */
    const val PLUGIN_BLOCK_NAME = "plugin"

    /**
     * [PLUGIN_BLOCK_NAME] qualified by the package of the bootstrap schema. It names the descriptor root where another
     * root shares the block name (`docs/specs/root-block-names.md` §1.3).
     *
     * Deliberate: the package is spelled here, and not read from `BootstrapSchemas.PACKAGE` in `xdl-runtime`. The
     * language server depends on no module of the Gradle integration.
     */
    const val QUALIFIED_PLUGIN_BLOCK_NAME = "xdl.gradle.bootstrap.plugin"

    /**
     * The first top-level body of [file] headed by [PLUGIN_BLOCK_NAME] or [QUALIFIED_PLUGIN_BLOCK_NAME], or null. A
     * compound head has no `soleName`, and a `plugin` head qualified by another package is neither spelling.
     */
    fun pluginBody(file: ConfigFile): NamedBlock? =
        file.bodies.firstOrNull { it.soleName?.text.let { head -> head == PLUGIN_BLOCK_NAME || head == QUALIFIED_PLUGIN_BLOCK_NAME } }

    // `role` is a proof that this function takes and does not read; see `DescriptorRole`.
    /**
     * The root against which a plugin descriptor's `defaults` and `presets` slots are read, or null when the universe
     * has no bootstrap `PluginDescriptor`. It is that root, found by [QUALIFIED_PLUGIN_BLOCK_NAME] whatever is written
     * in the descriptor's head. A descriptor then keeps its rules when another root shares the block name `plugin`,
     * and so does the qualified re-host of a binary plugin's defaults.
     *
     * Deliberate: a live descriptor is read in place against this root, and not re-hosted under the qualified head. A
     * prefix to its text would move every range in it.
     */
    fun descriptorHost(@Suppress("UNUSED_PARAMETER") role: DescriptorRole, registry: SchemaRegistry): ResolvedRoot? =
        registry.rootAtTopLevel(QUALIFIED_PLUGIN_BLOCK_NAME)

    private const val REACTIONS_PROPERTY = "reactions"
    private const val IMPLEMENTATION_CLASS_PROPERTY = "implementationClass"

    const val PLUGINS_PROPERTY = "plugins"

    /** The `reactions` property of the `plugin` body [plugin], or null. Its value is not always a list. */
    fun reactionsProperty(plugin: NamedBlock): PropertyAssignment? =
        plugin.properties.firstOrNull { it.name.name == REACTIONS_PROPERTY }

    /**
     * The `implementationClass` property of the `plugin` body [plugin], or null. Its value is not always a symbol. With
     * `reactions`, it is one of the two properties of `PluginDescriptor` typed by a `ClassRef`.
     */
    fun implementationClassProperty(plugin: NamedBlock): PropertyAssignment? =
        plugin.properties.firstOrNull { it.name.name == IMPLEMENTATION_CLASS_PROPERTY }

    /** The `plugins` property of [body], or null. Its value is not always a list. */
    fun pluginsProperty(body: NamedBlock): PropertyAssignment? =
        body.properties.firstOrNull { it.name.name == PLUGINS_PROPERTY }

    /** Whether [name], a file name or a URI, names a plugin descriptor `<plugin-id>.xdl`, not a build script. */
    fun isDescriptorName(name: String): Boolean =
        name.endsWith(".xdl") && !name.endsWith(FileSelector.ConfigScripts.SUFFIX)

    fun pluginIdOfFileName(fileName: String): String = fileName.removeSuffix(".xdl")
    // endregion

    /**
     * The plugin descriptors in [sourceDir], sorted by plugin id: each `*.xdl` file that is not a build script, parses,
     * and has a `plugin` body ([pluginBody]). A descriptor is read from the open buffer that [openBuffer] gives, and
     * from disk when it has none. An edit computed from an unsaved descriptor then matches the offsets of its buffer.
     */
    fun discover(sourceDir: Path, openBuffer: (uri: String) -> OpenBuffer?): List<Descriptor> {
        val paths = runCatching {
            Files.newDirectoryStream(sourceDir, "*.xdl").use { it.toList() }
        }.getOrElse { return emptyList() }
        return paths
            // Deliberate: the filter tests only the suffix of a build script, and not `isDescriptorName`. On Windows,
            // the glob of `newDirectoryStream` ignores case and lists a `Foo.XDL`, which `isDescriptorName` would drop.
            .filter { !it.fileName.toString().endsWith(FileSelector.ConfigScripts.SUFFIX) }
            .mapNotNull { path ->
                val open = openBuffer(Uris.toUri(path))
                if (open != null) return@mapNotNull parse(open.uri, open.text, open.version)
                val content = runCatching { Files.readString(path) }.getOrNull() ?: return@mapNotNull null
                parse(Uris.toUri(path), content)
            }
            .sortedBy { it.pluginId }
    }

    /** [content] read as a plugin descriptor, or null when it does not parse or has no `plugin` body. */
    fun parse(uri: String, content: String, version: Int? = null): Descriptor? {
        val parsed = xdl.data.Parser.parse(uri, content) as? ParseResult.Valid ?: return null
        val plugin = pluginBody(parsed.file) ?: return null
        return Descriptor(uri, pluginIdOf(uri), content, parsed.sourceMap, plugin, version)
    }

    /** The plugin id of the descriptor at [uri], such as `com.example.lib` for `…/com.example.lib.xdl`. */
    fun pluginIdOf(uri: String): String =
        Uris.toPath(uri)?.fileName?.toString()?.let(::pluginIdOfFileName) ?: uri

    /**
     * The edit that adds [classRef] to the `reactions` list of [descriptor], or null. It is null when the list holds
     * [classRef] already, when `reactions` is not a list, and when a body with properties is on one line. The edit
     * appends to a list in its layout, one element per line or separated by commas, expands an empty `[]`, or adds the
     * property.
     */
    fun appendEdit(descriptor: Descriptor, classRef: String): TextEdit? {
        val content = descriptor.content
        val sourceMap = descriptor.sourceMap
        val reactions = reactionsProperty(descriptor.plugin)
        val list = reactions?.value as? ListValue
        return when {
            reactions != null && list == null -> null
            list != null -> appendToList(reactions, list, classRef, content, sourceMap)
            else -> addReactionsProperty(descriptor.plugin, classRef, content, sourceMap)
        }
    }

    private fun appendToList(
        reactions: PropertyAssignment,
        list: ListValue,
        classRef: String,
        content: String,
        sourceMap: SourceMap,
    ): TextEdit? {
        if (list.elements.any { it is xdl.data.ast.SymbolValue && it.value == classRef.removePrefix(":") }) return null
        if (list.elements.isEmpty()) {
            // An empty `[]` becomes a list of one element per line, at the indentation of the property.
            val indent = indentOf(content, reactions.loc)
            return replace(list.loc, list.endLoc, "[\n$indent  $classRef\n$indent]", sourceMap)
        }
        val last = list.elements.last()
        val multiline = content.substring(list.loc, list.endLoc.coerceAtMost(content.length)).contains('\n')
        val insertion = if (multiline) "\n${indentOf(content, last.loc)}$classRef" else ", $classRef"
        return insert(last.endLoc, insertion, sourceMap)
    }

    private fun addReactionsProperty(
        plugin: NamedBlock,
        classRef: String,
        content: String,
        sourceMap: SourceMap,
    ): TextEdit? {
        val closeBrace = plugin.endLoc - 1
        if (closeBrace !in content.indices || content[closeBrace] != '}') return null
        val bodyIndent = indentOf(content, closeBrace)
        val propIndent = "$bodyIndent  "
        val block = "$propIndent$REACTIONS_PROPERTY [\n$propIndent  $classRef\n$propIndent]"
        if (plugin.properties.isEmpty()) {
            // An empty body is replaced with its braces, also when it is on one line.
            val openBrace = content.indexOf('{', plugin.head.last().endLoc).takeIf { it in 0..<plugin.endLoc } ?: return null
            return replace(openBrace, closeBrace + 1, "{\n$block\n$bodyIndent}", sourceMap)
        }
        // A body with properties gets the property on lines of its own, above the closing brace.
        val lineStart = lineStartOf(content, closeBrace)
        if (content.substring(lineStart, closeBrace).any { it != ' ' && it != '\t' }) return null // a body on one line
        return insert(lineStart, "$block\n", sourceMap)
    }

    private fun lineStartOf(content: String, offset: Int): Int =
        (content.lastIndexOf('\n', offset - 1) + 1).coerceAtLeast(0)

    private fun indentOf(content: String, offset: Int): String {
        val ls = lineStartOf(content, offset)
        return content.substring(ls, offset).takeWhile { it == ' ' || it == '\t' }
    }

    private fun insert(offset: Int, text: String, sourceMap: SourceMap): TextEdit =
        replace(offset, offset, text, sourceMap)

    private fun replace(startOffset: Int, endOffset: Int, text: String, sourceMap: SourceMap): TextEdit {
        val start = Positions.toLspPosition(sourceMap.resolve(startOffset))
        val end = Positions.toLspPosition(sourceMap.resolve(endOffset))
        return TextEdit(Range(start, end), text)
    }
}
