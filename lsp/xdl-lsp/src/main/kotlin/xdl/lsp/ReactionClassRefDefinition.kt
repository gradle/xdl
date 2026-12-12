package xdl.lsp

import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import xdl.data.ast.ConfigFile
import xdl.data.ast.ListValue
import xdl.data.ast.SymbolValue
import xdl.lsp.internal.Uris
import xdl.text.SourceMap
import java.nio.file.Files
import java.nio.file.Path

/**
 * The definition of a reaction's `ClassRef` in a plugin descriptor, the declaration of the class in its JVM source
 * file. For example, in a `plugin { reactions [ … ] }` body, `:a.b.FooReaction` leads to the class `FooReaction`.
 *
 * The server finds the file itself, since a definition is a location that the server resolves. LSP has no request that
 * hands a name to the client's JVM support. The client opens the file, and its JVM support takes over there. The file
 * is where [AddReactionAction.reactionSourceFile] puts a reaction class, beside the descriptor's `src/main/xdl`, under
 * `src/main/java` or `src/main/kotlin`. A class in another layout has no definition.
 */
internal object ReactionClassRefDefinition {

    /**
     * The definition of the reaction `ClassRef` at [cursor] in the descriptor [file] at [docUri], or null. It is null
     * when the cursor is not on one, or the class has no source file.
     *
     * TODO: Give the definition of every `ClassRef` of a descriptor, `implementationClass` included. Today only an
     * element of the `reactions` list of a `plugin` body has one.
     */
    fun compute(file: ConfigFile, cursor: Int, docUri: String): Location? {
        val descriptorDir = Uris.toPath(docUri)?.parent ?: return null
        val symbol = reactionClassRefAt(file, cursor) ?: return null
        val target = resolveSource(descriptorDir, symbol.value) ?: return null
        return Location(Uris.toUri(target), declarationRange(target, symbol.value.substringAfterLast('.')))
    }

    /** The element of the `reactions` list of [file]'s `plugin` body under [cursor], or null. */
    private fun reactionClassRefAt(file: ConfigFile, cursor: Int): SymbolValue? {
        val plugin = ReactionBinding.pluginBody(file) ?: return null
        val reactions = ReactionBinding.reactionsProperty(plugin)?.value as? ListValue ?: return null
        return reactions.elements.filterIsInstance<SymbolValue>().firstOrNull { cursor in it.loc..it.endLoc }
    }

    /** The source file of the reaction class [fqn] in a source root beside [descriptorDir], or null. */
    private fun resolveSource(descriptorDir: Path, fqn: String): Path? {
        val parts = fqn.split('.')
        val simpleName = parts.last()
        val packageParts = parts.dropLast(1)
        // The first file that exists wins, and a `.kt` file under `src/main/java` counts too.
        val candidates = listOf("java" to "$simpleName.java", "kotlin" to "$simpleName.kt", "java" to "$simpleName.kt")
        for ((root, fileName) in candidates) {
            val target = AddReactionAction.reactionSourceFile(descriptorDir, root, packageParts, fileName)
            if (Files.isRegularFile(target)) return target
        }
        return null
    }

    /**
     * The range of the name in the declaration of [simpleName] in [target], or the start of the file when there is
     * none. The declaration is a `class`, `interface`, `record`, `enum` or `object`.
     *
     * Deliberate: a regular expression finds the declaration, and not a parser of Java or Kotlin. The client's JVM
     * support takes over when the file is open.
     */
    private fun declarationRange(target: Path, simpleName: String): Range {
        val text = runCatching { Files.readString(target) }.getOrNull() ?: return ZERO
        val match = Regex("""\b(?:class|interface|record|enum|object)\s+(${Regex.escape(simpleName)})\b""").find(text)
            ?: return ZERO
        val nameStart = match.groups[1]!!.range.first
        val line = text.substring(0, nameStart).count { it == '\n' }
        val col = nameStart - (text.lastIndexOf('\n', nameStart - 1) + 1)
        return Range(Position(line, col), Position(line, col + simpleName.length))
    }

    private val ZERO = Range(Position(0, 0), Position(0, 0))
}
